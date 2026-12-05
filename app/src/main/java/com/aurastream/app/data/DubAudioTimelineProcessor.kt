package com.aurastream.app.data

import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMuxer
import android.util.Log
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import javax.crypto.Cipher
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.SecretKeySpec
import kotlin.math.abs
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.roundToLong

/**
 * Pure-Kotlin audio extraction (MPEG-TS demuxer + MP4/HLS timeline chunker) and
 * 24kHz mono 16-bit PCM DSP processor (silence trim, peak normalize, pitch-preserving
 * WSOLA time-scale, and sample-accurate WAV assembly) for OfflineVoiceDubber.
 */
object DubAudioTimelineProcessor {
    private const val TAG = "DubAudioProcessor"
    const val OUTPUT_SAMPLE_RATE = 24_000
    const val CHUNK_TARGET_MS = 45_000L
    const val MAX_INLINE_AUDIO_BYTES = 8 * 1024 * 1024L

    internal data class TimelineAudioChunk(
        val file: File,
        val mimeType: String,
        val startMs: Long,
        val durationMs: Long
    )

    internal data class ExtractedAudioChunks(
        val chunks: List<TimelineAudioChunk>,
        val totalDurationMs: Long
    )

    internal data class DemuxedTsAudio(
        val mimeType: String,
        val bytesWritten: Long,
        val durationMs: Long
    )

    private data class HlsSegmentEntry(
        val file: File,
        val durationMs: Long,
        val keyFile: File?,
        val ivBytes: ByteArray?,
        val mediaSequence: Long
    )

    internal fun prepareTimelineAudioChunks(
        sourceFile: File,
        tempDir: File,
        allowRawTsFallback: Boolean = false
    ): ExtractedAudioChunks? {
        val lowerName = sourceFile.name.lowercase()
        return when {
            lowerName.endsWith(".m3u8") -> prepareHlsTimelineChunks(sourceFile, tempDir, allowRawTsFallback)
            lowerName.endsWith(".mp4") || lowerName.endsWith(".m4v") || lowerName.endsWith(".mov") -> {
                val extracted = extractChunkedAudioTracksToM4a(sourceFile, tempDir)
                    ?: extractChunkedWavViaMediaCodec(sourceFile, tempDir)
                if (extracted != null && extracted.chunks.isNotEmpty()) {
                    extracted
                } else {
                    val durMs = probeMediaDurationMs(sourceFile)
                    if (sourceFile.length() in 1L..(16L * 1024L * 1024L)) {
                        ExtractedAudioChunks(
                            chunks = listOf(TimelineAudioChunk(sourceFile, "video/mp4", 0L, durMs)),
                            totalDurationMs = durMs
                        )
                    } else null
                }
            }
            lowerName.endsWith(".ts") -> {
                val demuxFile = File(tempDir, "ts_chunk_0.aac")
                val demuxed = extractRawAudioFromTsFiles(listOf(sourceFile), demuxFile, MAX_INLINE_AUDIO_BYTES)
                if (demuxed != null && demuxFile.length() > 256L) {
                    val durMs = demuxed.durationMs.coerceAtLeast(1_000L)
                    ExtractedAudioChunks(
                        chunks = listOf(TimelineAudioChunk(demuxFile, demuxed.mimeType, 0L, durMs)),
                        totalDurationMs = durMs
                    )
                } else {
                    val decodedWav = extractChunkedWavViaMediaCodec(sourceFile, tempDir)
                    if (decodedWav != null && decodedWav.chunks.isNotEmpty()) {
                        decodedWav
                    } else if (allowRawTsFallback && sourceFile.length() in 1L..MAX_INLINE_AUDIO_BYTES) {
                        ExtractedAudioChunks(
                            chunks = listOf(TimelineAudioChunk(sourceFile, "video/mp2t", 0L, 60_000L)),
                            totalDurationMs = 60_000L
                        )
                    } else null
                }
            }
            else -> extractChunkedAudioTracksToM4a(sourceFile, tempDir)
                ?: extractChunkedWavViaMediaCodec(sourceFile, tempDir)
        }
    }

    private fun prepareHlsTimelineChunks(
        playlistFile: File,
        tempDir: File,
        allowRawTsFallback: Boolean
    ): ExtractedAudioChunks? {
        val baseDir = playlistFile.parentFile ?: return null
        val lines = runCatching { playlistFile.readLines() }.getOrElse { return null }
        var mapInitFile: File? = null
        var currentKeyFile: File? = null
        var currentKeyIvHex: String? = null
        var mediaSequence = 0L
        var segmentIndexInPlaylist = 0L
        var pendingExtinfMs = 4_000L
        val segments = mutableListOf<HlsSegmentEntry>()

        for (rawLine in lines) {
            val line = rawLine.trim()
            if (line.isEmpty()) continue
            when {
                line.startsWith("#EXT-X-MEDIA-SEQUENCE:") -> {
                    mediaSequence = line.substringAfter(":").trim().toLongOrNull() ?: 0L
                }
                line.startsWith("#EXTINF:") -> {
                    val secStr = line.substringAfter(":").substringBefore(",").trim()
                    val sec = secStr.toDoubleOrNull()
                    if (sec != null && sec > 0.05) {
                        pendingExtinfMs = (sec * 1000.0).roundToLong()
                    }
                }
                line.startsWith("#EXT-X-MAP:") -> {
                    val uri = Regex("""URI="([^"]+)"""").find(line)?.groupValues?.getOrNull(1)
                    if (!uri.isNullOrBlank()) {
                        mapInitFile = resolveLocalHlsEntry(baseDir, uri)
                    }
                }
                line.startsWith("#EXT-X-KEY:") -> {
                    val method = Regex("""METHOD=([A-Z0-9-]+)""").find(line)?.groupValues?.getOrNull(1).orEmpty()
                    if (method.equals("AES-128", ignoreCase = true)) {
                        val keyUri = Regex("""URI="([^"]+)"""").find(line)?.groupValues?.getOrNull(1)
                        currentKeyFile = keyUri?.let { resolveLocalHlsEntry(baseDir, it) }
                        currentKeyIvHex = Regex("""IV=0x([0-9a-fA-F]+)""").find(line)?.groupValues?.getOrNull(1)
                    } else if (method.equals("NONE", ignoreCase = true)) {
                        currentKeyFile = null
                        currentKeyIvHex = null
                    }
                }
                !line.startsWith("#") -> {
                    val seq = mediaSequence + segmentIndexInPlaylist
                    segmentIndexInPlaylist++
                    val segFile = resolveLocalHlsEntry(baseDir, line)
                    if (segFile != null && segFile.exists() && segFile.length() > 0L) {
                        val iv = currentKeyIvHex?.let { hexTo16ByteIv(it) } ?: sequenceToIv(seq)
                        segments.add(
                            HlsSegmentEntry(
                                file = segFile,
                                durationMs = pendingExtinfMs,
                                keyFile = currentKeyFile,
                                ivBytes = iv,
                                mediaSequence = seq
                            )
                        )
                    }
                }
            }
        }
        if (segments.isEmpty()) return null

        val preparedFiles = mutableListOf<Pair<File, Long>>()
        segments.forEachIndexed { idx, seg ->
            val plainFile = if (seg.keyFile != null && seg.keyFile.exists() && seg.keyFile.length() == 16L) {
                val decOut = File(tempDir, "dec_$idx.seg")
                val ok = runCatching {
                    val cipher = Cipher.getInstance("AES/CBC/PKCS5Padding")
                    cipher.init(
                        Cipher.DECRYPT_MODE,
                        SecretKeySpec(seg.keyFile.readBytes(), "AES"),
                        IvParameterSpec(seg.ivBytes ?: sequenceToIv(seg.mediaSequence))
                    )
                    decOut.writeBytes(cipher.doFinal(seg.file.readBytes()))
                    true
                }.getOrDefault(false)
                if (ok && decOut.length() > 0L) decOut else seg.file
            } else {
                seg.file
            }
            preparedFiles.add(plainFile to seg.durationMs)
        }

        val totalDurationMs = preparedFiles.sumOf { it.second }.coerceAtLeast(1_000L)

        // fMP4 HLS (init.mp4 + .m4s segments)
        if (mapInitFile != null && mapInitFile.exists()) {
            val combinedMp4 = File(tempDir, "combined_fmp4.mp4")
            val ok = concatFiles(
                listOf(mapInitFile) + preparedFiles.map { it.first },
                combinedMp4,
                MAX_INLINE_AUDIO_BYTES * 3
            )
            if (ok && combinedMp4.length() > 0L) {
                val extracted = extractChunkedAudioTracksToM4a(combinedMp4, tempDir)
                if (extracted != null && extracted.chunks.isNotEmpty()) {
                    return extracted.copy(totalDurationMs = maxOf(extracted.totalDurationMs, totalDurationMs))
                }
                if (combinedMp4.length() <= MAX_INLINE_AUDIO_BYTES) {
                    return ExtractedAudioChunks(
                        chunks = listOf(TimelineAudioChunk(combinedMp4, "video/mp4", 0L, totalDurationMs)),
                        totalDurationMs = totalDurationMs
                    )
                }
            }
            return null
        }

        // MPEG-TS HLS: group segments into ~45s timeline-anchored chunks and demux raw AAC/MP3
        val chunks = mutableListOf<TimelineAudioChunk>()
        val currentGroup = mutableListOf<File>()
        var chunkStartMs = 0L
        var chunkDurMs = 0L
        var chunkIdx = 0

        fun flushGroup() {
            if (currentGroup.isEmpty()) return
            val rawAudioOut = File(tempDir, "hls_chunk_$chunkIdx.aac")
            val demuxed = extractRawAudioFromTsFiles(currentGroup, rawAudioOut, MAX_INLINE_AUDIO_BYTES)
            val effectiveDurMs = if (chunkDurMs > 0L) chunkDurMs else (demuxed?.durationMs ?: 10_000L)
            if (demuxed != null && rawAudioOut.length() > 256L) {
                chunks.add(
                    TimelineAudioChunk(
                        file = rawAudioOut,
                        mimeType = demuxed.mimeType,
                        startMs = chunkStartMs,
                        durationMs = effectiveDurMs
                    )
                )
            } else if (allowRawTsFallback) {
                val concatTs = File(tempDir, "hls_raw_$chunkIdx.ts")
                if (concatFiles(currentGroup, concatTs, MAX_INLINE_AUDIO_BYTES) && concatTs.length() > 0L) {
                    chunks.add(
                        TimelineAudioChunk(
                            file = concatTs,
                            mimeType = "video/mp2t",
                            startMs = chunkStartMs,
                            durationMs = effectiveDurMs
                        )
                    )
                }
            }
            chunkStartMs += effectiveDurMs
            chunkDurMs = 0L
            currentGroup.clear()
            chunkIdx++
        }

        for ((file, durMs) in preparedFiles) {
            currentGroup.add(file)
            chunkDurMs += durMs
            if (chunkDurMs >= CHUNK_TARGET_MS) {
                flushGroup()
            }
        }
        flushGroup()

        return if (chunks.isNotEmpty()) {
            ExtractedAudioChunks(chunks = chunks, totalDurationMs = totalDurationMs)
        } else null
    }

    /**
     * Pure-Kotlin ISO/IEC 13818-1 MPEG-TS Audio Demuxer.
     * Parses 188-byte TS packets, locates the audio elementary stream via PAT -> PMT
     * (0x0F = ADTS AAC, 0x03/0x04 = MPEG Audio MP3, with PES 0xC0..0xDF auto-fallback),
     * strips TS + PES headers, and writes clean raw audio playable & accepted by Gemini.
     */
    internal fun extractRawAudioFromTsFiles(
        tsFiles: List<File>,
        outputFile: File,
        maxBytes: Long = MAX_INLINE_AUDIO_BYTES
    ): DemuxedTsAudio? {
        var pmtPid = -1
        var audioPid = -1
        var audioStreamType = -1
        var detectedMime = "audio/aac"
        var minPts90k = Long.MAX_VALUE
        var maxPts90k = Long.MIN_VALUE
        var totalWritten = 0L
        val packet = ByteArray(188)

        return runCatching {
            BufferedOutputStream(FileOutputStream(outputFile), 64 * 1024).use { out ->
                for (tsFile in tsFiles) {
                    if (totalWritten >= maxBytes) break
                    if (!tsFile.exists() || tsFile.length() < 188L) continue
                    BufferedInputStream(FileInputStream(tsFile), 64 * 1024).use { input ->
                        while (totalWritten < maxBytes) {
                            val first = input.read()
                            if (first < 0) break
                            if (first != 0x47) continue
                            packet[0] = 0x47
                            var read = 1
                            while (read < 188) {
                                val r = input.read(packet, read, 188 - read)
                                if (r <= 0) break
                                read += r
                            }
                            if (read < 188) break

                            val pusi = (packet[1].toInt() and 0x40) != 0
                            val pid = ((packet[1].toInt() and 0x1F) shl 8) or (packet[2].toInt() and 0xFF)
                            val afc = (packet[3].toInt() shr 4) and 0x03
                            if (afc == 0 || afc == 2) continue
                            var payloadOffset = 4
                            if (afc == 3) {
                                val adaptLen = packet[4].toInt() and 0xFF
                                payloadOffset = 5 + adaptLen
                            }
                            if (payloadOffset >= 188) continue

                            // Parse PAT (PID 0) to discover PMT PID
                            if (pid == 0 && pusi && pmtPid < 0) {
                                var pos = payloadOffset + 1 + (packet[payloadOffset].toInt() and 0xFF)
                                if (pos + 12 <= 188 && (packet[pos].toInt() and 0xFF) == 0x00) {
                                    val sectionLen = ((packet[pos + 1].toInt() and 0x0F) shl 8) or
                                        (packet[pos + 2].toInt() and 0xFF)
                                    val end = min(188, pos + 3 + sectionLen - 4)
                                    pos += 8
                                    while (pos + 4 <= end) {
                                        val progNum = ((packet[pos].toInt() and 0xFF) shl 8) or
                                            (packet[pos + 1].toInt() and 0xFF)
                                        val candidatePid = ((packet[pos + 2].toInt() and 0x1F) shl 8) or
                                            (packet[pos + 3].toInt() and 0xFF)
                                        if (progNum != 0 && candidatePid > 0) {
                                            pmtPid = candidatePid
                                            break
                                        }
                                        pos += 4
                                    }
                                }
                                continue
                            }

                            // Parse PMT to discover Audio PID + codec type
                            if (pid == pmtPid && pusi && audioPid < 0) {
                                var pos = payloadOffset + 1 + (packet[payloadOffset].toInt() and 0xFF)
                                if (pos + 12 <= 188 && (packet[pos].toInt() and 0xFF) == 0x02) {
                                    val sectionLen = ((packet[pos + 1].toInt() and 0x0F) shl 8) or
                                        (packet[pos + 2].toInt() and 0xFF)
                                    val progInfoLen = ((packet[pos + 10].toInt() and 0x0F) shl 8) or
                                        (packet[pos + 11].toInt() and 0xFF)
                                    val end = min(188, pos + 3 + sectionLen - 4)
                                    pos += 12 + progInfoLen
                                    while (pos + 5 <= end) {
                                        val sType = packet[pos].toInt() and 0xFF
                                        val elemPid = ((packet[pos + 1].toInt() and 0x1F) shl 8) or
                                            (packet[pos + 2].toInt() and 0xFF)
                                        val esInfoLen = ((packet[pos + 3].toInt() and 0x0F) shl 8) or
                                            (packet[pos + 4].toInt() and 0xFF)
                                        if (sType == 0x0F || sType == 0x11 || sType == 0x03 || sType == 0x04) {
                                            audioPid = elemPid
                                            audioStreamType = sType
                                            detectedMime = if (sType == 0x0F || sType == 0x11) "audio/aac" else "audio/mp3"
                                            break
                                        }
                                        pos += 5 + esInfoLen
                                    }
                                }
                                continue
                            }

                            // Fallback: auto-detect audio PID directly from PES stream_id 0xC0..0xDF
                            if (audioPid < 0 && pusi && payloadOffset + 9 <= 188) {
                                if ((packet[payloadOffset].toInt() and 0xFF) == 0x00 &&
                                    (packet[payloadOffset + 1].toInt() and 0xFF) == 0x00 &&
                                    (packet[payloadOffset + 2].toInt() and 0xFF) == 0x01
                                ) {
                                    val streamId = packet[payloadOffset + 3].toInt() and 0xFF
                                    if (streamId in 0xC0..0xDF) {
                                        audioPid = pid
                                        val pesHdrLen = packet[payloadOffset + 8].toInt() and 0xFF
                                        val dataStart = payloadOffset + 9 + pesHdrLen
                                        if (dataStart + 2 <= 188) {
                                            val b0 = packet[dataStart].toInt() and 0xFF
                                            val b1 = packet[dataStart + 1].toInt() and 0xFF
                                            detectedMime = if (b0 == 0xFF && (b1 and 0xF6) == 0xF0) "audio/aac" else "audio/mp3"
                                        }
                                    }
                                }
                            }

                            if (pid != audioPid || audioPid < 0) continue

                            var dataStart = payloadOffset
                            if (pusi && payloadOffset + 9 <= 188 &&
                                (packet[payloadOffset].toInt() and 0xFF) == 0x00 &&
                                (packet[payloadOffset + 1].toInt() and 0xFF) == 0x00 &&
                                (packet[payloadOffset + 2].toInt() and 0xFF) == 0x01
                            ) {
                                val ptsFlags = (packet[payloadOffset + 7].toInt() and 0xC0) shr 6
                                val pesHeaderDataLen = packet[payloadOffset + 8].toInt() and 0xFF
                                if ((ptsFlags == 2 || ptsFlags == 3) && payloadOffset + 14 <= 188) {
                                    val p0 = packet[payloadOffset + 9].toLong() and 0x0EL
                                    val p1 = packet[payloadOffset + 10].toLong() and 0xFFL
                                    val p2 = packet[payloadOffset + 11].toLong() and 0xFEL
                                    val p3 = packet[payloadOffset + 12].toLong() and 0xFFL
                                    val p4 = packet[payloadOffset + 13].toLong() and 0xFEL
                                    val pts = (p0 shl 29) or (p1 shl 22) or (p2 shl 14) or (p3 shl 7) or (p4 shr 1)
                                    if (pts < minPts90k) minPts90k = pts
                                    if (pts > maxPts90k) maxPts90k = pts
                                }
                                dataStart = payloadOffset + 9 + pesHeaderDataLen
                            }

                            if (dataStart < 188) {
                                val avail = 188 - dataStart
                                val toWrite = min(avail.toLong(), maxBytes - totalWritten).toInt()
                                if (toWrite > 0) {
                                    out.write(packet, dataStart, toWrite)
                                    totalWritten += toWrite
                                }
                            }
                        }
                    }
                }
            }

            if (totalWritten < 64L) {
                outputFile.delete()
                null
            } else {
                val durMs = if (maxPts90k > minPts90k && minPts90k != Long.MAX_VALUE) {
                    ((maxPts90k - minPts90k) / 90L).coerceAtLeast(500L)
                } else {
                    0L
                }
                DemuxedTsAudio(
                    mimeType = if (audioStreamType == 0x03 || audioStreamType == 0x04) "audio/mp3" else detectedMime,
                    bytesWritten = totalWritten,
                    durationMs = durMs
                )
            }
        }.onFailure {
            Log.w(TAG, "MPEG-TS audio demux failed: ${it.message}")
            runCatching { outputFile.delete() }
        }.getOrNull()
    }

    private fun extractChunkedAudioTracksToM4a(
        inputFile: File,
        tempDir: File
    ): ExtractedAudioChunks? {
        val extractor = MediaExtractor()
        val chunks = mutableListOf<TimelineAudioChunk>()
        var muxer: MediaMuxer? = null
        var muxerStarted = false
        var currentOutFile: File? = null
        return try {
            extractor.setDataSource(inputFile.absolutePath)
            var audioTrackIndex = -1
            var videoTrackIndex = -1
            var audioFormat: MediaFormat? = null
            var durationUs = 0L

            for (i in 0 until extractor.trackCount) {
                val fmt = extractor.getTrackFormat(i)
                val mime = fmt.getString(MediaFormat.KEY_MIME).orEmpty()
                if (fmt.containsKey(MediaFormat.KEY_DURATION)) {
                    durationUs = maxOf(durationUs, fmt.getLong(MediaFormat.KEY_DURATION))
                }
                if (mime.startsWith("audio/") && audioTrackIndex < 0) {
                    audioTrackIndex = i
                    audioFormat = fmt
                } else if (mime.startsWith("video/") && videoTrackIndex < 0) {
                    videoTrackIndex = i
                }
            }
            if (audioTrackIndex < 0 || audioFormat == null) return null

            // Measure video t=0 so intro silence before first audio sample is preserved
            var videoFirstPtsUs = 0L
            if (videoTrackIndex >= 0) {
                extractor.selectTrack(videoTrackIndex)
                val vPts = extractor.sampleTime
                if (vPts >= 0L) videoFirstPtsUs = vPts
                extractor.unselectTrack(videoTrackIndex)
            }

            extractor.selectTrack(audioTrackIndex)
            val audioFirstPtsUs = extractor.sampleTime.coerceAtLeast(0L)
            val timelineOriginUs = minOf(videoFirstPtsUs, audioFirstPtsUs)
            val maxBufSize = runCatching { audioFormat.getInteger(MediaFormat.KEY_MAX_INPUT_SIZE) }
                .getOrDefault(256 * 1024).coerceIn(64 * 1024, 2 * 1024 * 1024)
            val buffer = ByteBuffer.allocate(maxBufSize)
            val info = MediaCodec.BufferInfo()

            val chunkTargetUs = CHUNK_TARGET_MS * 1000L
            var chunkIdx = 0
            var muxTrack = -1
            var chunkFirstPtsUs = -1L
            var chunkLastPtsUs = -1L
            var chunkBytes = 0L

            fun closeCurrentChunk() {
                val m = muxer ?: return
                val outF = currentOutFile
                val wasStarted = muxerStarted
                muxer = null
                muxerStarted = false
                currentOutFile = null
                muxTrack = -1
                if (wasStarted) {
                    runCatching { m.stop() }
                }
                runCatching { m.release() }
                if (outF != null && outF.exists() && outF.length() > 512L && chunkFirstPtsUs >= 0L) {
                    val startMs = ((chunkFirstPtsUs - timelineOriginUs).coerceAtLeast(0L)) / 1000L
                    val durMs = ((chunkLastPtsUs - chunkFirstPtsUs).coerceAtLeast(1_000_000L)) / 1000L
                    chunks.add(TimelineAudioChunk(outF, "audio/mp4", startMs, durMs))
                } else {
                    runCatching { outF?.delete() }
                }
                chunkFirstPtsUs = -1L
                chunkLastPtsUs = -1L
                chunkBytes = 0L
                chunkIdx++
            }

            while (true) {
                val sampleSize = extractor.readSampleData(buffer, 0)
                if (sampleSize < 0) break
                val ptsUs = extractor.sampleTime.coerceAtLeast(0L)

                if (muxer != null && chunkFirstPtsUs >= 0L &&
                    ((ptsUs - chunkFirstPtsUs) >= chunkTargetUs || chunkBytes + sampleSize >= MAX_INLINE_AUDIO_BYTES)
                ) {
                    closeCurrentChunk()
                }
                if (muxer == null) {
                    val f = File(tempDir, "mp4_audio_chunk_$chunkIdx.m4a")
                    currentOutFile = f
                    val m = MediaMuxer(f.absolutePath, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
                    muxer = m
                    muxTrack = m.addTrack(audioFormat)
                    m.start()
                    muxerStarted = true
                    chunkFirstPtsUs = ptsUs
                }

                info.offset = 0
                info.size = sampleSize
                info.presentationTimeUs = (ptsUs - chunkFirstPtsUs).coerceAtLeast(0L)
                info.flags = if ((extractor.sampleFlags and MediaExtractor.SAMPLE_FLAG_SYNC) != 0) {
                    MediaCodec.BUFFER_FLAG_KEY_FRAME
                } else 0
                muxer?.writeSampleData(muxTrack, buffer, info)
                chunkLastPtsUs = ptsUs
                chunkBytes += sampleSize
                extractor.advance()
            }
            closeCurrentChunk()

            val totalMs = maxOf(
                durationUs / 1000L,
                chunks.lastOrNull()?.let { it.startMs + it.durationMs } ?: 0L
            ).coerceAtLeast(1_000L)
            if (chunks.isEmpty()) null else ExtractedAudioChunks(chunks, totalMs)
        } catch (t: Throwable) {
            Log.w(TAG, "Chunked MP4 audio extraction failed: ${t.message}")
            chunks.forEach { runCatching { it.file.delete() } }
            null
        } finally {
            val activeMuxer = muxer
            if (activeMuxer != null) {
                if (muxerStarted) {
                    runCatching { activeMuxer.stop() }
                }
                runCatching { activeMuxer.release() }
                muxer = null
                muxerStarted = false
            }
            val danglingFile = currentOutFile
            if (danglingFile != null && chunks.none { it.file == danglingFile }) {
                runCatching { danglingFile.delete() }
            }
            currentOutFile = null
            runCatching { extractor.release() }
        }
    }

    private fun extractChunkedWavViaMediaCodec(
        inputFile: File,
        tempDir: File
    ): ExtractedAudioChunks? {
        val extractor = MediaExtractor()
        var codec: MediaCodec? = null
        val chunks = mutableListOf<TimelineAudioChunk>()
        val pcmChunkTargetRate = 16_000
        val maxSamplesPerChunk = ((CHUNK_TARGET_MS * pcmChunkTargetRate) / 1000L).toInt()
        val maxBytesPerChunk = maxSamplesPerChunk * 2
        val chunkPcm = ByteArrayOutputStream(maxBytesPerChunk.coerceAtMost(2 * 1024 * 1024))
        var chunkIdx = 0
        var chunkStartMs = 0L

        fun writeWavChunk(rawPcm16Mono: ByteArray, startMs: Long): File? {
            if (rawPcm16Mono.size < 320) return null
            val wavOut = File(tempDir, "decoded_audio_chunk_${chunkIdx++}.wav")
            val dataLen = rawPcm16Mono.size
            val hdr = ByteBuffer.allocate(44).order(ByteOrder.LITTLE_ENDIAN)
            hdr.put("RIFF".toByteArray(Charsets.US_ASCII))
            hdr.putInt(36 + dataLen)
            hdr.put("WAVE".toByteArray(Charsets.US_ASCII))
            hdr.put("fmt ".toByteArray(Charsets.US_ASCII))
            hdr.putInt(16)
            hdr.putShort(1)
            hdr.putShort(1)
            hdr.putInt(pcmChunkTargetRate)
            hdr.putInt(pcmChunkTargetRate * 2)
            hdr.putShort(2)
            hdr.putShort(16)
            hdr.put("data".toByteArray(Charsets.US_ASCII))
            hdr.putInt(dataLen)
            FileOutputStream(wavOut).use { fos ->
                fos.write(hdr.array())
                fos.write(rawPcm16Mono)
            }
            val durMs = ((rawPcm16Mono.size / 2L) * 1000L / pcmChunkTargetRate).coerceAtLeast(500L)
            chunks.add(TimelineAudioChunk(wavOut, "audio/wav", startMs, durMs))
            return wavOut
        }

        return try {
            extractor.setDataSource(inputFile.absolutePath)
            var audioTrackIndex = -1
            var videoTrackIndex = -1
            var audioFormat: MediaFormat? = null
            var durationUs = 0L

            for (i in 0 until extractor.trackCount) {
                val fmt = extractor.getTrackFormat(i)
                val mime = fmt.getString(MediaFormat.KEY_MIME).orEmpty()
                if (fmt.containsKey(MediaFormat.KEY_DURATION)) {
                    durationUs = maxOf(durationUs, fmt.getLong(MediaFormat.KEY_DURATION))
                }
                if (mime.startsWith("audio/") && audioTrackIndex < 0) {
                    audioTrackIndex = i
                    audioFormat = fmt
                } else if (mime.startsWith("video/") && videoTrackIndex < 0) {
                    videoTrackIndex = i
                }
            }
            if (audioTrackIndex < 0 || audioFormat == null) return null

            var videoFirstPtsUs = 0L
            if (videoTrackIndex >= 0) {
                extractor.selectTrack(videoTrackIndex)
                val vPts = extractor.sampleTime
                if (vPts >= 0L) videoFirstPtsUs = vPts
                extractor.unselectTrack(videoTrackIndex)
            }

            extractor.selectTrack(audioTrackIndex)
            val audioFirstPtsUs = extractor.sampleTime.coerceAtLeast(0L)
            val leadingSilenceMs = ((audioFirstPtsUs - videoFirstPtsUs).coerceIn(0L, 15_000_000L)) / 1000L
            chunkStartMs = leadingSilenceMs
            val mime = audioFormat.getString(MediaFormat.KEY_MIME) ?: return null
            var srcRate = runCatching { audioFormat.getInteger(MediaFormat.KEY_SAMPLE_RATE) }.getOrDefault(44_100)
            var srcChannels = runCatching { audioFormat.getInteger(MediaFormat.KEY_CHANNEL_COUNT) }.getOrDefault(1).coerceIn(1, 8)

            codec = MediaCodec.createDecoderByType(mime)
            codec.configure(audioFormat, null, null, 0)
            codec.start()

            val info = MediaCodec.BufferInfo()
            var sawInputEos = false
            var sawOutputEos = false
            var iterations = 0

            while (!sawOutputEos && iterations++ < 40_000) {
                if (!sawInputEos) {
                    val inIdx = codec.dequeueInputBuffer(5_000L)
                    if (inIdx >= 0) {
                        val inBuf = codec.getInputBuffer(inIdx)
                        if (inBuf != null) {
                            val size = extractor.readSampleData(inBuf, 0)
                            if (size < 0) {
                                codec.queueInputBuffer(inIdx, 0, 0, 0L, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                                sawInputEos = true
                            } else {
                                codec.queueInputBuffer(inIdx, 0, size, extractor.sampleTime.coerceAtLeast(0L), 0)
                                extractor.advance()
                            }
                        }
                    }
                }
                val outIdx = codec.dequeueOutputBuffer(info, 5_000L)
                when {
                    outIdx >= 0 -> {
                        val outBuf = codec.getOutputBuffer(outIdx)
                        if (outBuf != null && info.size > 0) {
                            val raw = ByteArray(info.size)
                            outBuf.position(info.offset)
                            outBuf.get(raw)
                            val frames = raw.size / (2 * srcChannels)
                            if (frames > 0) {
                                val bb = ByteBuffer.wrap(raw).order(ByteOrder.LITTLE_ENDIAN)
                                val mono = ShortArray(frames)
                                for (i in 0 until frames) {
                                    var sum = 0
                                    for (c in 0 until srcChannels) {
                                        sum += bb.short.toInt()
                                    }
                                    mono[i] = (sum / srcChannels).toShort()
                                }
                                val resampled = resampleMonoPcm(mono, srcRate, pcmChunkTargetRate)
                                for (s in resampled) {
                                    chunkPcm.write(s.toInt() and 0xFF)
                                    chunkPcm.write((s.toInt() shr 8) and 0xFF)
                                    if (chunkPcm.size() >= maxBytesPerChunk) {
                                        val bytes = chunkPcm.toByteArray()
                                        writeWavChunk(bytes, chunkStartMs)
                                        chunkStartMs += (bytes.size / 2L) * 1000L / pcmChunkTargetRate
                                        chunkPcm.reset()
                                    }
                                }
                            }
                        }
                        codec.releaseOutputBuffer(outIdx, false)
                        if ((info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) {
                            sawOutputEos = true
                        }
                    }
                    outIdx == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                        val outFmt = codec.outputFormat
                        srcRate = runCatching { outFmt.getInteger(MediaFormat.KEY_SAMPLE_RATE) }.getOrDefault(srcRate)
                        srcChannels = runCatching { outFmt.getInteger(MediaFormat.KEY_CHANNEL_COUNT) }
                            .getOrDefault(srcChannels).coerceIn(1, 8)
                    }
                }
            }

            if (chunkPcm.size() >= 320) {
                writeWavChunk(chunkPcm.toByteArray(), chunkStartMs)
            }
            val totalMs = maxOf(
                durationUs / 1000L,
                chunks.lastOrNull()?.let { it.startMs + it.durationMs } ?: 0L
            ).coerceAtLeast(1_000L)
            if (chunks.isEmpty()) null else ExtractedAudioChunks(chunks, totalMs)
        } catch (t: Throwable) {
            Log.w(TAG, "MediaCodec WAV chunk extraction failed: ${t.message}")
            chunks.forEach { runCatching { it.file.delete() } }
            null
        } finally {
            runCatching { codec?.stop() }
            runCatching { codec?.release() }
            runCatching { extractor.release() }
        }
    }

    private fun probeMediaDurationMs(file: File): Long {
        val extractor = MediaExtractor()
        return try {
            extractor.setDataSource(file.absolutePath)
            var maxDurUs = 0L
            for (i in 0 until extractor.trackCount) {
                val fmt = extractor.getTrackFormat(i)
                if (fmt.containsKey(MediaFormat.KEY_DURATION)) {
                    maxDurUs = maxOf(maxDurUs, fmt.getLong(MediaFormat.KEY_DURATION))
                }
            }
            (maxDurUs / 1000L).coerceAtLeast(1_000L)
        } catch (_: Throwable) {
            60_000L
        } finally {
            runCatching { extractor.release() }
        }
    }

    /**
     * Decodes raw PCM (`audio/L16;rate=24000`, `audio/pcm`), RIFF/WAV, or compressed audio
     * bytes into 24kHz mono signed 16-bit PCM samples.
     */
    internal fun decodeAudioBytesToPcm24k(
        bytes: ByteArray,
        mimeType: String,
        tempDir: File? = null
    ): ShortArray {
        if (bytes.isEmpty()) return ShortArray(0)
        val lower = mimeType.lowercase()

        // 1. Check RIFF/WAVE header regardless of declared mimeType
        if (bytes.size > 44 &&
            bytes[0] == 'R'.code.toByte() && bytes[1] == 'I'.code.toByte() &&
            bytes[2] == 'F'.code.toByte() && bytes[3] == 'F'.code.toByte() &&
            bytes[8] == 'W'.code.toByte() && bytes[9] == 'A'.code.toByte() &&
            bytes[10] == 'V'.code.toByte() && bytes[11] == 'E'.code.toByte()
        ) {
            return parseWavToPcm24k(bytes)
        }

        // 2. Raw PCM L16 (Gemini TTS standard output: audio/L16;codec=pcm;rate=24000)
        if (lower.contains("l16") || lower.contains("pcm") || lower.contains("raw")) {
            val rate = Regex("""rate=(\d+)""").find(lower)?.groupValues?.getOrNull(1)?.toIntOrNull()
                ?.coerceIn(8_000, 96_000)
                ?: OUTPUT_SAMPLE_RATE
            val channels = Regex("""channels=(\d+)""").find(lower)?.groupValues?.getOrNull(1)?.toIntOrNull()
                ?.coerceIn(1, 8)
                ?: 1
            val isBigEndian = lower.contains("be") && !lower.contains("le")
            val frameCount = bytes.size / (2 * channels)
            if (frameCount <= 0) return ShortArray(0)
            val mono = ShortArray(frameCount)
            val bb = ByteBuffer.wrap(bytes).order(
                if (isBigEndian) ByteOrder.BIG_ENDIAN else ByteOrder.LITTLE_ENDIAN
            )
            for (i in 0 until frameCount) {
                if (channels == 1) {
                    mono[i] = bb.short
                } else {
                    var sum = 0
                    for (c in 0 until channels) {
                        sum += bb.short.toInt()
                    }
                    mono[i] = (sum / channels).coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt()).toShort()
                }
            }
            return resampleMonoPcm(mono, rate, OUTPUT_SAMPLE_RATE)
        }

        // 3. Fallback: decode compressed audio (MP3/AAC/OGG/M4A) via Android MediaExtractor + MediaCodec
        if (tempDir != null) {
            val decoded = decodeCompressedAudioWithMediaCodec(bytes, lower, tempDir)
            if (decoded.isNotEmpty()) return decoded
        }
        return ShortArray(0)
    }

    internal fun parseWavToPcm24k(wavBytes: ByteArray): ShortArray {
        if (wavBytes.size < 44) return ShortArray(0)
        val bb = ByteBuffer.wrap(wavBytes).order(ByteOrder.LITTLE_ENDIAN)
        var offset = 12
        var audioFormat = 1
        var channels = 1
        var sampleRate = OUTPUT_SAMPLE_RATE
        var bitsPerSample = 16
        var dataOffset = -1
        var dataSize = 0

        while (offset + 8 <= wavBytes.size) {
            val id = String(wavBytes, offset, 4, Charsets.US_ASCII)
            val rawChunkSize = bb.getInt(offset + 4).toLong() and 0xFFFF_FFFFL
            val bodyStart = offset + 8
            val remainingBytes = (wavBytes.size - bodyStart).coerceAtLeast(0).toLong()
            if (id == "fmt " && bodyStart + 16 <= wavBytes.size) {
                audioFormat = bb.getShort(bodyStart).toInt() and 0xFFFF
                channels = bb.getShort(bodyStart + 2).toInt().coerceIn(1, 8)
                sampleRate = bb.getInt(bodyStart + 4).coerceIn(8_000, 96_000)
                bitsPerSample = bb.getShort(bodyStart + 14).toInt().coerceAtLeast(8)
            } else if (id == "data") {
                dataOffset = bodyStart
                // Handle streaming/unknown WAV data chunk sizes (0 or 0xFFFFFFFF / > remaining) safely
                dataSize = if (rawChunkSize == 0L || rawChunkSize >= 0xFFFF_FFFFL || rawChunkSize > remainingBytes) {
                    remainingBytes.toInt()
                } else {
                    rawChunkSize.toInt()
                }
                break
            }
            if (rawChunkSize > remainingBytes) break
            val paddedSize = rawChunkSize + (rawChunkSize and 1L)
            val nextOffset = bodyStart.toLong() + paddedSize
            if (nextOffset <= offset.toLong() || nextOffset > wavBytes.size.toLong()) break
            offset = nextOffset.toInt()
        }
        val bytesPerSample = bitsPerSample / 8
        if (dataOffset < 0 || dataSize <= 0 || bytesPerSample <= 0) return ShortArray(0)

        val availBytes = (wavBytes.size - dataOffset).coerceAtLeast(0)
        val safeDataBytes = min(dataSize, availBytes)
        val frameCount = safeDataBytes / (bytesPerSample * channels)
        if (frameCount <= 0) return ShortArray(0)
        val mono = ShortArray(frameCount)
        var pos = dataOffset
        when {
            audioFormat == 3 && bitsPerSample == 32 -> {
                for (i in 0 until frameCount) {
                    var sum = 0.0
                    for (c in 0 until channels) {
                        sum += bb.getFloat(pos).toDouble()
                        pos += 4
                    }
                    val scaled = ((sum / channels).coerceIn(-1.0, 1.0) * Short.MAX_VALUE.toDouble()).roundToInt()
                    mono[i] = scaled.coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt()).toShort()
                }
            }
            bitsPerSample == 24 -> {
                for (i in 0 until frameCount) {
                    var sum = 0
                    for (c in 0 until channels) {
                        val b0 = wavBytes[pos].toInt() and 0xFF
                        val b1 = wavBytes[pos + 1].toInt() and 0xFF
                        val b2 = wavBytes[pos + 2].toInt()
                        val sample24 = (b2 shl 16) or (b1 shl 8) or b0
                        sum += (sample24 shr 8)
                        pos += 3
                    }
                    mono[i] = (sum / channels).coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt()).toShort()
                }
            }
            bitsPerSample == 16 -> {
                for (i in 0 until frameCount) {
                    var sum = 0
                    for (c in 0 until channels) {
                        sum += bb.getShort(pos).toInt()
                        pos += 2
                    }
                    mono[i] = (sum / channels).coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt()).toShort()
                }
            }
            else -> return ShortArray(0)
        }
        return resampleMonoPcm(mono, sampleRate, OUTPUT_SAMPLE_RATE)
    }

    private fun decodeCompressedAudioWithMediaCodec(
        bytes: ByteArray,
        lowerMime: String,
        tempDir: File
    ): ShortArray {
        val ext = when {
            lowerMime.contains("mpeg") || lowerMime.contains("mp3") -> "mp3"
            lowerMime.contains("ogg") || lowerMime.contains("opus") -> "ogg"
            else -> "m4a"
        }
        val tmp = File(tempDir, "tts_dec_${System.nanoTime()}.$ext")
        val extractor = MediaExtractor()
        var codec: MediaCodec? = null
        return try {
            tmp.writeBytes(bytes)
            extractor.setDataSource(tmp.absolutePath)
            var trackIdx = -1
            var format: MediaFormat? = null
            for (i in 0 until extractor.trackCount) {
                val f = extractor.getTrackFormat(i)
                if (f.getString(MediaFormat.KEY_MIME).orEmpty().startsWith("audio/")) {
                    trackIdx = i
                    format = f
                    break
                }
            }
            if (trackIdx < 0 || format == null) return ShortArray(0)
            extractor.selectTrack(trackIdx)
            val mime = format.getString(MediaFormat.KEY_MIME) ?: return ShortArray(0)
            var sampleRate = runCatching { format.getInteger(MediaFormat.KEY_SAMPLE_RATE) }.getOrDefault(OUTPUT_SAMPLE_RATE)
            var channels = runCatching { format.getInteger(MediaFormat.KEY_CHANNEL_COUNT) }.getOrDefault(1)

            codec = MediaCodec.createDecoderByType(mime)
            codec.configure(format, null, null, 0)
            codec.start()

            val pcmOut = ByteArrayOutputStream()
            val info = MediaCodec.BufferInfo()
            var sawInputEos = false
            var sawOutputEos = false
            var iterations = 0

            while (!sawOutputEos && iterations++ < 4_000) {
                if (!sawInputEos) {
                    val inIdx = codec.dequeueInputBuffer(5_000L)
                    if (inIdx >= 0) {
                        val inBuf = codec.getInputBuffer(inIdx)
                        if (inBuf != null) {
                            val size = extractor.readSampleData(inBuf, 0)
                            if (size < 0) {
                                codec.queueInputBuffer(inIdx, 0, 0, 0L, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                                sawInputEos = true
                            } else {
                                codec.queueInputBuffer(inIdx, 0, size, extractor.sampleTime.coerceAtLeast(0L), 0)
                                extractor.advance()
                            }
                        }
                    }
                }
                val outIdx = codec.dequeueOutputBuffer(info, 5_000L)
                when {
                    outIdx >= 0 -> {
                        val outBuf = codec.getOutputBuffer(outIdx)
                        if (outBuf != null && info.size > 0) {
                            val chunk = ByteArray(info.size)
                            outBuf.position(info.offset)
                            outBuf.get(chunk)
                            pcmOut.write(chunk)
                        }
                        codec.releaseOutputBuffer(outIdx, false)
                        if ((info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) {
                            sawOutputEos = true
                        }
                    }
                    outIdx == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                        val outFmt = codec.outputFormat
                        sampleRate = runCatching { outFmt.getInteger(MediaFormat.KEY_SAMPLE_RATE) }.getOrDefault(sampleRate)
                        channels = runCatching { outFmt.getInteger(MediaFormat.KEY_CHANNEL_COUNT) }.getOrDefault(channels)
                    }
                }
            }

            val rawBytes = pcmOut.toByteArray()
            val frameCount = rawBytes.size / (2 * channels.coerceAtLeast(1))
            val bb = ByteBuffer.wrap(rawBytes).order(ByteOrder.LITTLE_ENDIAN)
            val mono = ShortArray(frameCount)
            var p = 0
            val ch = channels.coerceAtLeast(1)
            for (i in 0 until frameCount) {
                var sum = 0
                for (c in 0 until ch) {
                    sum += bb.getShort(p).toInt()
                    p += 2
                }
                mono[i] = (sum / ch).toShort()
            }
            resampleMonoPcm(mono, sampleRate, OUTPUT_SAMPLE_RATE)
        } catch (t: Throwable) {
            Log.w(TAG, "MediaCodec TTS audio decode failed: ${t.message}")
            ShortArray(0)
        } finally {
            runCatching { codec?.stop() }
            runCatching { codec?.release() }
            runCatching { extractor.release() }
            runCatching { tmp.delete() }
        }
    }

    internal fun resampleMonoPcm(input: ShortArray, srcRate: Int, dstRate: Int): ShortArray {
        if (input.isEmpty() || srcRate <= 0 || srcRate == dstRate) return input
        val ratio = srcRate.toDouble() / dstRate.toDouble()
        val outLen = (input.size / ratio).roundToInt().coerceAtLeast(1)
        val out = ShortArray(outLen)
        val lastIdx = input.size - 1
        for (i in 0 until outLen) {
            val pos = i * ratio
            val idx0 = pos.toInt().coerceIn(0, lastIdx)
            val idx1 = (idx0 + 1).coerceAtMost(lastIdx)
            val frac = pos - idx0
            val sample = input[idx0] * (1.0 - frac) + input[idx1] * frac
            out[i] = sample.roundToInt().coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt()).toShort()
        }
        return out
    }

    /**
     * Trims leading and trailing silence while preserving a subtle 15ms breath cushion so
     * spoken lines lock cleanly onto the exact visual mouth-open millisecond.
     */
    internal fun trimSilence(
        pcm: ShortArray,
        sampleRate: Int = OUTPUT_SAMPLE_RATE,
        threshold: Int = 320
    ): ShortArray {
        if (pcm.isEmpty()) return pcm
        var peak = 0
        for (s in pcm) {
            val a = abs(s.toInt())
            if (a > peak) peak = a
        }
        if (peak <= 12) return ShortArray(0)
        val effectiveThreshold = minOf(threshold, maxOf(45, (peak * 0.035f).roundToInt()))
        var first = 0
        while (first < pcm.size && abs(pcm[first].toInt()) < effectiveThreshold) {
            first++
        }
        if (first >= pcm.size) return ShortArray(0)
        var last = pcm.size - 1
        while (last > first && abs(pcm[last].toInt()) < effectiveThreshold) {
            last--
        }
        val pad = (sampleRate * 15) / 1000
        val start = (first - pad).coerceAtLeast(0)
        val end = (last + pad).coerceAtMost(pcm.size - 1)
        return pcm.copyOfRange(start, end + 1)
    }

    /** Normalizes spoken dialogue peak to ~-3 dBFS (22,000) so all speakers sound clear and balanced. */
    internal fun normalizeSpeechLevel(pcm: ShortArray, targetPeak: Int = 22_000): ShortArray {
        if (pcm.isEmpty()) return pcm
        var peak = 0
        for (s in pcm) {
            val a = abs(s.toInt())
            if (a > peak) peak = a
        }
        if (peak < 200) return pcm
        val gain = (targetPeak.toFloat() / peak.toFloat()).coerceIn(0.4f, 4.0f)
        return ShortArray(pcm.size) { i ->
            (pcm[i] * gain).roundToInt().coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt()).toShort()
        }
    }

    /**
     * Pitch-preserving WSOLA (Waveform Similarity Overlap-Add) time-compression.
     * Speeds up slightly long English lines (up to 1.45x) so they fit inside the actor's
     * scene window cleanly without raising vocal pitch or colliding with the next speaker.
     */
    internal fun timeScaleWsola(
        pcm: ShortArray,
        speedFactor: Double,
        sampleRate: Int = OUTPUT_SAMPLE_RATE
    ): ShortArray {
        if (pcm.isEmpty() || speedFactor <= 1.03) return pcm
        val factor = speedFactor.coerceIn(1.0, 1.85)
        val frameSize = ((sampleRate * 32) / 1000).coerceAtLeast(256) // 32ms Hann-like window
        val overlap = frameSize / 2
        val synthesisHop = frameSize - overlap
        val analysisHop = (synthesisHop * factor).roundToInt().coerceAtLeast(synthesisHop + 1)
        val searchRadius = ((sampleRate * 6) / 1000).coerceAtLeast(16)

        val expectedOutLen = (pcm.size / factor).roundToInt().coerceAtLeast(frameSize)
        if (pcm.size <= frameSize + analysisHop) return pcm

        val out = FloatArray(expectedOutLen + frameSize)
        val norm = FloatArray(expectedOutLen + frameSize)

        // Precompute triangular/Hann-like crossfade weights
        val window = FloatArray(frameSize) { i ->
            when {
                i < overlap -> i.toFloat() / overlap.toFloat()
                i >= frameSize - overlap -> (frameSize - 1 - i).toFloat() / overlap.toFloat()
                else -> 1.0f
            }
        }

        // Seed first frame directly
        val initialCopy = min(frameSize, pcm.size)
        for (i in 0 until initialCopy) {
            out[i] = pcm[i].toFloat()
            norm[i] = 1.0f
        }

        var inNominal = analysisHop
        var outPos = synthesisHop
        while (inNominal + frameSize < pcm.size && outPos + frameSize < out.size) {
            // Find best correlation offset near inNominal matching the overlap tail already in `out`
            var bestOffset = inNominal
            var bestScore = Long.MIN_VALUE
            val minSearch = (inNominal - searchRadius).coerceAtLeast(0)
            val maxSearch = (inNominal + searchRadius).coerceAtMost(pcm.size - frameSize)
            var cand = minSearch
            while (cand <= maxSearch) {
                var score = 0L
                var k = 0
                while (k < overlap) {
                    val existing = out[outPos + k].toInt()
                    val candidate = pcm[cand + k].toInt()
                    score += existing.toLong() * candidate.toLong()
                    k += 4 // decimated correlation for fast pure-Kotlin speed
                }
                if (score > bestScore) {
                    bestScore = score
                    bestOffset = cand
                }
                cand += 2
            }

            for (i in 0 until frameSize) {
                val w = window[i]
                out[outPos + i] += pcm[bestOffset + i] * w
                norm[outPos + i] += w
            }
            inNominal += analysisHop
            outPos += synthesisHop
        }

        val finalLen = min(expectedOutLen, outPos + overlap).coerceAtLeast(1)
        return ShortArray(finalLen) { i ->
            val n = norm[i]
            val v = if (n > 0.001f) out[i] / n else out[i]
            v.roundToInt().coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt()).toShort()
        }
    }

    private data class PlacedDubClip(
        val startSample: Long,
        val samples: ShortArray,
        val fadeInSamples: Int,
        val fadeOutSamples: Int
    ) {
        val endSample: Long get() = startSample + samples.size
    }

    /**
     * Assembles all dubbed English voice clips onto a full-duration 24kHz mono 16-bit WAV timeline
     * using a bounded-memory (1-second block, < 256 KB RAM) streaming mixer so even multi-hour
     * videos never cause OutOfMemoryError. Original foreign audio is completely absent (silent)
     * and every English line starts on its exact synced video timestamp.
     */
    internal fun assembleSyncedDubWav(
        lines: List<DubLine>,
        synthesizedClips: List<ShortArray>,
        totalDurationMs: Long,
        outputWavFile: File
    ): File {
        val lastLineEndMs = lines.maxOfOrNull { it.endMs } ?: 0L
        val safeTotalMs = maxOf(totalDurationMs, lastLineEndMs + 300L, 1_500L)
        val fadeInSamples = (OUTPUT_SAMPLE_RATE * 8) / 1000 // 8ms click-free fade-in
        val clippedFadeOutSamples = (OUTPUT_SAMPLE_RATE * 24) / 1000 // 24ms smooth tail when bounded before next speaker

        val placedClips = ArrayList<PlacedDubClip>(lines.size)
        lines.forEachIndexed { idx, line ->
            val rawClip = synthesizedClips.getOrNull(idx) ?: return@forEachIndexed
            val trimmed = trimSilence(rawClip, OUTPUT_SAMPLE_RATE)
            if (trimmed.isEmpty()) return@forEachIndexed
            val normalized = normalizeSpeechLevel(trimmed)

            val nextStartMs = lines.getOrNull(idx + 1)?.startMs ?: safeTotalMs
            val lineWindowMs = (line.endMs - line.startMs).coerceAtLeast(450L)
            val gapBeforeNextMs = if (idx < lines.lastIndex) {
                val rawGap = nextStartMs - line.startMs - 25L
                if (rawGap >= 120L) rawGap else (nextStartMs - line.startMs).coerceAtLeast(120L)
            } else {
                Long.MAX_VALUE
            }
            val naturalGraceMs = maxOf(lineWindowMs + 650L, (lineWindowMs * 1.45).roundToLong())
            val maxAllowedMs = if (idx < lines.lastIndex) {
                minOf(gapBeforeNextMs, naturalGraceMs)
                    .coerceAtLeast(minOf(gapBeforeNextMs, 350L).coerceAtLeast(120L))
            } else {
                maxOf(naturalGraceMs, lineWindowMs + 900L)
            }

            val clipDurationMs = (normalized.size * 1000L) / OUTPUT_SAMPLE_RATE
            val scaled = if (clipDurationMs > maxAllowedMs && maxAllowedMs > 0L) {
                val speed = (clipDurationMs.toDouble() / maxAllowedMs.toDouble()).coerceIn(1.0, 1.85)
                timeScaleWsola(normalized, speed, OUTPUT_SAMPLE_RATE)
            } else {
                normalized
            }
            val hardMaxSamples = if (idx < lines.lastIndex) {
                ((gapBeforeNextMs * OUTPUT_SAMPLE_RATE) / 1000L).toInt().coerceAtLeast(1)
            } else {
                Int.MAX_VALUE
            }
            val wasHardClipped = scaled.size > hardMaxSamples
            val fitted = if (wasHardClipped) {
                scaled.copyOf(hardMaxSamples)
            } else {
                scaled
            }

            val startSample = (line.startMs.coerceAtLeast(0L) * OUTPUT_SAMPLE_RATE) / 1000L
            val safeFadeIn = min(fadeInSamples, fitted.size / 3)
            val safeFadeOut = min(if (wasHardClipped) clippedFadeOutSamples else fadeInSamples, fitted.size / 3)
            placedClips.add(
                PlacedDubClip(
                    startSample = startSample,
                    samples = fitted,
                    fadeInSamples = safeFadeIn,
                    fadeOutSamples = safeFadeOut
                )
            )
        }

        val maxPlacedEndMs = placedClips.maxOfOrNull {
            (it.endSample * 1000L + OUTPUT_SAMPLE_RATE - 1L) / OUTPUT_SAMPLE_RATE
        } ?: 0L
        val finalTotalMs = maxOf(safeTotalMs, maxPlacedEndMs + 120L)
        val totalSamples: Long = ((finalTotalMs * OUTPUT_SAMPLE_RATE) / 1000L).coerceAtLeast(OUTPUT_SAMPLE_RATE.toLong())

        // Write standard 44-byte RIFF/WAVE header + 16-bit LE mono PCM in 1-second streaming blocks
        val parent = outputWavFile.parentFile
        if (parent != null && !parent.exists()) parent.mkdirs()
        val tmpWav = File(outputWavFile.parentFile, "${outputWavFile.name}.tmp")
        val dataByteLen = (totalSamples * 2L).coerceAtMost(Int.MAX_VALUE.toLong() - 36L)
        val clampedTotalSamples = dataByteLen / 2L
        val riffChunkSize = 36L + dataByteLen

        FileOutputStream(tmpWav).use { fos ->
            val header = ByteBuffer.allocate(44).order(ByteOrder.LITTLE_ENDIAN)
            header.put("RIFF".toByteArray(Charsets.US_ASCII))
            header.putInt(riffChunkSize.toInt())
            header.put("WAVE".toByteArray(Charsets.US_ASCII))
            header.put("fmt ".toByteArray(Charsets.US_ASCII))
            header.putInt(16) // PCM fmt chunk size
            header.putShort(1) // PCM format
            header.putShort(1) // Mono
            header.putInt(OUTPUT_SAMPLE_RATE)
            header.putInt(OUTPUT_SAMPLE_RATE * 2) // Byte rate
            header.putShort(2) // Block align
            header.putShort(16) // Bits per sample
            header.put("data".toByteArray(Charsets.US_ASCII))
            header.putInt(dataByteLen.toInt())
            fos.write(header.array())

            val blockSize = OUTPUT_SAMPLE_RATE // 1 second = 24,000 samples (96 KB int buffer)
            val mixBlock = IntArray(blockSize)
            val byteBuf = ByteArray(blockSize * 2)
            var blockStart = 0L

            while (blockStart < clampedTotalSamples) {
                val n = min(blockSize.toLong(), clampedTotalSamples - blockStart).toInt()
                val blockEnd = blockStart + n
                mixBlock.fill(0, 0, n)

                for (clip in placedClips) {
                    if (clip.endSample <= blockStart || clip.startSample >= blockEnd) continue
                    val overlapStart = maxOf(blockStart, clip.startSample)
                    val overlapEnd = minOf(blockEnd, clip.endSample)
                    val clipLen = clip.samples.size
                    val safeFadeIn = clip.fadeInSamples
                    val safeFadeOut = clip.fadeOutSamples
                    var pos = overlapStart
                    while (pos < overlapEnd) {
                        val clipIdx = (pos - clip.startSample).toInt()
                        val blockIdx = (pos - blockStart).toInt()
                        var sample = clip.samples[clipIdx].toFloat()
                        if (safeFadeIn > 0 && clipIdx < safeFadeIn) {
                            sample *= clipIdx.toFloat() / safeFadeIn.toFloat()
                        } else if (safeFadeOut > 0 && clipIdx >= clipLen - safeFadeOut) {
                            sample *= (clipLen - 1 - clipIdx).toFloat() / safeFadeOut.toFloat()
                        }
                        mixBlock[blockIdx] += sample.roundToInt()
                        pos++
                    }
                }

                var b = 0
                for (j in 0 until n) {
                    val clamped = mixBlock[j].coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt())
                    byteBuf[b++] = (clamped and 0xFF).toByte()
                    byteBuf[b++] = ((clamped shr 8) and 0xFF).toByte()
                }
                fos.write(byteBuf, 0, n * 2)
                blockStart += n
            }
        }
        if (outputWavFile.exists()) outputWavFile.delete()
        if (!tmpWav.renameTo(outputWavFile)) {
            tmpWav.copyTo(outputWavFile, overwrite = true)
            tmpWav.delete()
        }
        return outputWavFile
    }

    internal fun concatFiles(files: List<File>, output: File, maxTotalBytes: Long): Boolean {
        return runCatching {
            var written = 0L
            val buf = ByteArray(64 * 1024)
            FileOutputStream(output).use { out ->
                for (file in files) {
                    if (written >= maxTotalBytes) break
                    if (!file.exists() || !file.isFile) continue
                    FileInputStream(file).use { input ->
                        while (written < maxTotalBytes) {
                            val remain = (maxTotalBytes - written).coerceAtMost(buf.size.toLong()).toInt()
                            val n = input.read(buf, 0, remain)
                            if (n <= 0) break
                            out.write(buf, 0, n)
                            written += n
                        }
                    }
                }
            }
            written > 0L
        }.getOrDefault(false)
    }

    internal fun resolveLocalHlsEntry(baseDir: File, rawUri: String): File? {
        val trimmed = rawUri.trim()
        if (trimmed.isEmpty() ||
            trimmed.startsWith("http://", ignoreCase = true) ||
            trimmed.startsWith("https://", ignoreCase = true)
        ) return null
        if (trimmed.startsWith("file:", ignoreCase = true)) {
            val fromUri = runCatching { File(java.net.URI(trimmed)) }.getOrNull()
            if (fromUri != null) return fromUri
            val stripped = trimmed.removePrefix("file://").removePrefix("file:")
            return File(stripped)
        }
        return File(baseDir, trimmed)
    }

    internal fun hexTo16ByteIv(hex: String): ByteArray {
        val clean = hex.trim().removePrefix("0x").removePrefix("0X").padStart(32, '0').takeLast(32)
        return ByteArray(16) { idx ->
            clean.substring(idx * 2, idx * 2 + 2).toIntOrNull(16)?.toByte() ?: 0
        }
    }

    internal fun sequenceToIv(seq: Long): ByteArray {
        val iv = ByteArray(16)
        for (i in 0..7) {
            iv[15 - i] = ((seq ushr (i * 8)) and 0xFF).toByte()
        }
        return iv
    }
}
