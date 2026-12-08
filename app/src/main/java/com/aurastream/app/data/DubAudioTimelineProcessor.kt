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
        val durationMs: Long,
        var cachedPcm24k: ShortArray? = null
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

    internal data class CueAcousticHint(
        val estimatedGender: String,      // "F", "M", or "U"
        val energyRatio: Float,           // Relative RMS loudness vs episode baseline (~1.0f = normal)
        val medianF0Hz: Double = 0.0,     // Fundamental vocal pitch in Hz when voiced
        val spectralBrightnessHz: Double = 0.0 // Zero-crossing vocal brightness estimate for same-gender separation
    )

    internal data class SeriesVoiceProfile(
        val videoId: Int,
        val roleCentroidsHz: Map<String, Double>,
        val updatedAtMs: Long = System.currentTimeMillis()
    )

    private val seriesVoiceProfiles = java.util.concurrent.ConcurrentHashMap<Int, SeriesVoiceProfile>()

    internal fun getSeriesVoiceProfile(videoId: Int): SeriesVoiceProfile? {
        if (videoId <= 0) return null
        return seriesVoiceProfiles[videoId]
    }

    internal fun clearSeriesVoiceProfilesForTesting() {
        seriesVoiceProfiles.clear()
    }

    internal fun removeSeriesVoiceProfile(videoId: Int, mediaDir: File? = null) {
        if (videoId > 0) {
            seriesVoiceProfiles.remove(videoId)
            if (mediaDir != null && mediaDir.exists()) {
                runCatching { File(mediaDir, "series_voice_profile_$videoId.json").delete() }
            }
        }
    }

    internal fun clearAllSeriesVoiceProfiles(mediaDir: File? = null) {
        seriesVoiceProfiles.clear()
        if (mediaDir != null && mediaDir.exists()) {
            runCatching {
                mediaDir.listFiles { f ->
                    f.isFile && f.name.startsWith("series_voice_profile_") && f.name.endsWith(".json")
                }?.forEach { it.delete() }
            }
        }
    }

    /**
     * Resolves a character-consistent speaker ID (`F1`, `F2`, `M1`, `M2`, `M3`) across episodes
     * of the same drama series (`videoId`) by snapping voiced fundamental pitch (`medianF0Hz`)
     * to the series' learned character pitch centroids when within 28 Hz.
     */
    internal fun resolveCharacterConsistentSpeaker(
        videoId: Int,
        gender: String,
        medianF0Hz: Double,
        energyRatio: Float,
        fallbackSpeaker: String
    ): String {
        val profile = if (videoId > 0) seriesVoiceProfiles[videoId] else null
        if (profile != null && medianF0Hz in 72.0..320.0) {
            val candidateRoles = if (gender == "F") {
                listOf("F1", "F2", "F3")
            } else {
                listOf("M1", "M2", "M3")
            }
            var bestRole: String? = null
            var bestDist = Double.MAX_VALUE
            for (role in candidateRoles) {
                val centroid = profile.roleCentroidsHz[role] ?: continue
                val dist = abs(medianF0Hz - centroid)
                if (dist < bestDist) {
                    bestDist = dist
                    bestRole = role
                }
            }
            if (bestRole != null && bestDist <= 28.0) {
                return bestRole
            }
        }
        return fallbackSpeaker
    }

    /**
     * Updates the learned fundamental pitch centroids (`F1`, `F2`, `M1`, `M2`, `M3`) for a drama
     * series (`videoId`) using an exponential moving average (70% existing series memory + 30%
     * new episode median) and optionally persists `series_voice_profile_<videoId>.json` in `mediaDir`.
     */
    internal fun updateSeriesVoiceProfile(
        videoId: Int,
        rolePitchSamplesHz: Map<String, List<Double>>,
        mediaDir: File? = null
    ): SeriesVoiceProfile? {
        if (videoId <= 0 || rolePitchSamplesHz.isEmpty()) return seriesVoiceProfiles[videoId]
        val existing = seriesVoiceProfiles[videoId]?.roleCentroidsHz.orEmpty()
        val merged = LinkedHashMap<String, Double>()
        for ((role, oldHz) in existing) {
            if (oldHz in 72.0..320.0) merged[role] = oldHz
        }
        for ((role, samples) in rolePitchSamplesHz) {
            val valid = samples.filter { it in 72.0..320.0 }.sorted()
            if (valid.isEmpty()) continue
            val episodeMedian = valid[valid.size / 2]
            val prev = merged[role]
            merged[role] = if (prev != null) {
                (prev * 0.70) + (episodeMedian * 0.30)
            } else {
                episodeMedian
            }
        }
        if (merged.isEmpty()) return null
        val updated = SeriesVoiceProfile(
            videoId = videoId,
            roleCentroidsHz = merged,
            updatedAtMs = System.currentTimeMillis()
        )
        seriesVoiceProfiles[videoId] = updated
        if (mediaDir != null) {
            saveSeriesVoiceProfileToDisk(mediaDir, updated)
        }
        return updated
    }

    internal fun loadSeriesVoiceProfileFromDisk(mediaDir: File?, videoId: Int): SeriesVoiceProfile? {
        if (videoId <= 0) return null
        seriesVoiceProfiles[videoId]?.let { return it }
        if (mediaDir == null || !mediaDir.exists()) return null
        val file = File(mediaDir, "series_voice_profile_$videoId.json")
        if (!file.exists() || file.length() <= 4L) return null
        return runCatching {
            val raw = file.readText()
            val map = LinkedHashMap<String, Double>()
            val roleRegex = Regex(""""(F1|F2|F3|M1|M2|M3)"\s*:\s*([0-9]+(?:\.[0-9]+)?)""")
            for (m in roleRegex.findAll(raw)) {
                val role = m.groupValues[1]
                val hz = m.groupValues[2].toDoubleOrNull() ?: continue
                if (hz in 72.0..320.0) {
                    map[role] = hz
                }
            }
            if (map.isNotEmpty()) {
                SeriesVoiceProfile(videoId = videoId, roleCentroidsHz = map).also {
                    seriesVoiceProfiles[videoId] = it
                }
            } else null
        }.getOrNull()
    }

    private fun saveSeriesVoiceProfileToDisk(mediaDir: File, profile: SeriesVoiceProfile) {
        runCatching {
            if (!mediaDir.exists()) mediaDir.mkdirs()
            val file = File(mediaDir, "series_voice_profile_${profile.videoId}.json")
            val entries = profile.roleCentroidsHz.entries.joinToString(",") { (k, v) ->
                "\"$k\":${((v * 100.0).roundToInt() / 100.0)}"
            }
            file.writeText("""{"videoId":${profile.videoId},"updatedAtMs":${profile.updatedAtMs},"roles":{$entries}}""")
        }
    }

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
                    ?: extractChunkedWavViaMediaCodec(combinedMp4, tempDir)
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
        // with automatic MediaCodec 16kHz WAV fallback for non-ADTS (LATM/AC-3/unusual PMT) streams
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
            } else {
                // Decode concatenated TS group via MediaCodec to universal 16kHz mono WAV before giving up
                val concatTs = File(tempDir, "hls_raw_$chunkIdx.ts")
                val hasConcatTs = concatFiles(currentGroup, concatTs, MAX_INLINE_AUDIO_BYTES * 3) && concatTs.length() > 0L
                val decodedWav = if (hasConcatTs) {
                    val groupWavDir = File(tempDir, "hls_wav_$chunkIdx").apply { mkdirs() }
                    extractChunkedWavViaMediaCodec(concatTs, groupWavDir)
                } else {
                    null
                }
                if (decodedWav != null && decodedWav.chunks.isNotEmpty()) {
                    for (wavChunk in decodedWav.chunks) {
                        chunks.add(
                            wavChunk.copy(startMs = chunkStartMs + wavChunk.startMs)
                        )
                    }
                    runCatching { concatTs.delete() }
                } else if (allowRawTsFallback && hasConcatTs && concatTs.length() <= MAX_INLINE_AUDIO_BYTES) {
                    chunks.add(
                        TimelineAudioChunk(
                            file = concatTs,
                            mimeType = "video/mp2t",
                            startMs = chunkStartMs,
                            durationMs = effectiveDurMs
                        )
                    )
                } else {
                    runCatching { concatTs.delete() }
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
                val finalMime = if (audioStreamType == 0x03 || audioStreamType == 0x04) "audio/mp3" else detectedMime
                if (finalMime == "audio/aac") {
                    trimLeadingBytesToAdtsSync(outputFile)
                }
                val finalBytes = outputFile.length()
                if (finalBytes < 64L) {
                    outputFile.delete()
                    null
                } else {
                    val durMs = if (maxPts90k > minPts90k && minPts90k != Long.MAX_VALUE) {
                        ((maxPts90k - minPts90k) / 90L).coerceAtLeast(500L)
                    } else {
                        0L
                    }
                    DemuxedTsAudio(
                        mimeType = finalMime,
                        bytesWritten = finalBytes,
                        durationMs = durMs
                    )
                }
            }
        }.onFailure {
            Log.w(TAG, "MPEG-TS audio demux failed: ${it.message}")
            runCatching { outputFile.delete() }
        }.getOrNull()
    }

    /**
     * Aligns a raw ADTS AAC file so byte 0 starts cleanly on an ISO/IEC 13818-7 ADTS sync word
     * (`0xFFFx`) instead of partial garbage from a mid-frame TS boundary.
     */
    internal fun trimLeadingBytesToAdtsSync(aacFile: File) {
        runCatching {
            val len = aacFile.length()
            if (len < 16L || len > MAX_INLINE_AUDIO_BYTES) return
            val bytes = aacFile.readBytes()
            if (bytes.size < 16) return
            // If byte 0 already starts with an ADTS sync word (0xFFFx), do not trim anything
            if ((bytes[0].toInt() and 0xFF) == 0xFF && (bytes[1].toInt() and 0xF6) == 0xF0) {
                return
            }
            val scanLimit = min(bytes.size - 9, 4096)
            var syncPos = -1
            for (i in 1 until scanLimit) {
                val b0 = bytes[i].toInt() and 0xFF
                val b1 = bytes[i + 1].toInt() and 0xFF
                if (b0 == 0xFF && (b1 and 0xF6) == 0xF0) {
                    val frameLen = (((bytes[i + 3].toInt() and 0x03) shl 11) or
                        ((bytes[i + 4].toInt() and 0xFF) shl 3) or
                        ((bytes[i + 5].toInt() and 0xE0) shr 5))
                    if (frameLen in 7..8192) {
                        val next = i + frameLen
                        if (next + 1 < bytes.size &&
                            (bytes[next].toInt() and 0xFF) == 0xFF &&
                            (bytes[next + 1].toInt() and 0xF6) == 0xF0
                        ) {
                            syncPos = i
                            break
                        }
                    }
                }
            }
            if (syncPos > 0 && bytes.size - syncPos >= 16) {
                val aligned = bytes.copyOfRange(syncPos, bytes.size)
                aacFile.writeBytes(aligned)
            }
        }
    }

    /**
     * Decodes a compressed audio chunk (`.aac`, `.m4a`, `.mp3`, `.mp4`, `.ts`) into a clean
     * 16kHz mono 16-bit PCM RIFF/WAVE file universally accepted by Gemini REST & Firebase AI models.
     */
    internal fun transcodeAudioFileToWav16k(
        inputFile: File,
        tempDir: File
    ): File? {
        if (!inputFile.exists() || inputFile.length() < 64L) return null
        val subDir = File(tempDir, "wav_retry_${System.nanoTime()}").apply { mkdirs() }
        val decoded = extractChunkedWavViaMediaCodec(inputFile, subDir) ?: return null
        val firstChunk = decoded.chunks.firstOrNull()?.file
        if (decoded.chunks.size == 1 && firstChunk != null && firstChunk.exists() && firstChunk.length() > 44L) {
            return firstChunk
        }
        // If input exceeded one WAV chunk, merge decoded PCM payloads into one compact 16kHz WAV <= MAX_INLINE_AUDIO_BYTES
        val mergedPcm = ByteArrayOutputStream()
        for (c in decoded.chunks) {
            val raw = runCatching { c.file.readBytes() }.getOrNull() ?: continue
            if (raw.size > 44) {
                val avail = raw.size - 44
                val room = (MAX_INLINE_AUDIO_BYTES.toInt() - 44 - mergedPcm.size()).coerceAtLeast(0)
                val toCopy = min(avail, room)
                if (toCopy > 0) mergedPcm.write(raw, 44, toCopy)
            }
            runCatching { c.file.delete() }
        }
        val pcmBytes = mergedPcm.toByteArray()
        if (pcmBytes.size < 320) return null
        val outWav = File(subDir, "merged_16k.wav")
        val hdr = ByteBuffer.allocate(44).order(ByteOrder.LITTLE_ENDIAN)
        hdr.put("RIFF".toByteArray(Charsets.US_ASCII))
        hdr.putInt(36 + pcmBytes.size)
        hdr.put("WAVE".toByteArray(Charsets.US_ASCII))
        hdr.put("fmt ".toByteArray(Charsets.US_ASCII))
        hdr.putInt(16)
        hdr.putShort(1)
        hdr.putShort(1)
        hdr.putInt(16_000)
        hdr.putInt(32_000)
        hdr.putShort(2)
        hdr.putShort(16)
        hdr.put("data".toByteArray(Charsets.US_ASCII))
        hdr.putInt(pcmBytes.size)
        FileOutputStream(outWav).use { fos ->
            fos.write(hdr.array())
            fos.write(pcmBytes)
        }
        return outWav.takeIf { it.exists() && it.length() > 44L }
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

            while (!sawOutputEos && iterations++ < 120_000) {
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
     * Studio Vocal Presence, Warmth & Soft-Knee Mastering DSP.
     * - Removes sub-85 Hz DC offset and low rumble (`high-pass @ 85 Hz`).
     * - Adds warm chest resonance for male speakers (`M1`..`M3`) and silky vocal presence (`2.6 kHz`)
     *   while gently de-harshing digital TTS sibilance.
     * - Applies a smooth soft-knee saturation curve above 78% peak so emotional lines never sound harsh.
     */
    internal fun enhanceVocalClarityAndWarmth(
        pcm: ShortArray,
        speaker: String = "F1",
        sampleRate: Int = OUTPUT_SAMPLE_RATE
    ): ShortArray {
        if (pcm.size < 32) return normalizeSpeechLevel(pcm)
        val isMale = speaker.uppercase().startsWith("M")
        val hpAlpha = if (sampleRate >= 20_000) 0.978f else 0.965f
        val lowPassAlpha = if (isMale) 0.18f else 0.14f
        val warmthGain = if (isMale) 0.16f else 0.09f
        val presenceGain = if (isMale) 0.12f else 0.15f

        val filtered = FloatArray(pcm.size)
        var prevIn = pcm[0].toFloat()
        var hpState = 0f
        var lpWarmth = 0f
        var lpPresence = 0f
        var maxAbs = 1f

        for (i in pcm.indices) {
            val x = pcm[i].toFloat()
            // 1. Sub-85Hz DC & rumble blocker
            hpState = hpAlpha * (hpState + x - prevIn)
            prevIn = x

            // 2. Warm chest-body filter (~220Hz low-mid envelope) + vocal presence band (~2.6kHz)
            lpWarmth += lowPassAlpha * (hpState - lpWarmth)
            lpPresence += 0.46f * (hpState - lpPresence)
            val presenceBand = lpPresence - lpWarmth
            val highTransient = hpState - lpPresence

            // Gently de-harsh upper digital sibilance (0.88x) while boosting warm body + mid presence
            var shaped = (hpState * 0.92f) +
                (lpWarmth * warmthGain) +
                (presenceBand * presenceGain) -
                (highTransient * 0.08f)

            // 3. Soft-knee studio vocal limiter above 20,000 amplitude
            val absVal = abs(shaped)
            if (absVal > 20_000f) {
                val sign = if (shaped >= 0f) 1f else -1f
                val excess = (absVal - 20_000f) / 12_767f
                val compressed = 20_000f + 10_500f * (excess / (1f + excess * 0.85f))
                shaped = sign * compressed
            }
            filtered[i] = shaped
            val a = abs(shaped)
            if (a > maxAbs) maxAbs = a
        }

        if (maxAbs < 200f) return pcm
        val targetPeak = 22_000f
        val gain = (targetPeak / maxAbs).coerceIn(0.45f, 3.8f)
        return ShortArray(pcm.size) { i ->
            (filtered[i] * gain).roundToInt().coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt()).toShort()
        }
    }

    /**
     * Bidirectional pitch-preserving WSOLA (Waveform Similarity Overlap-Add) time-scaling.
     * Supports both time-compression (`speedFactor > 1.02`, up to `1.85x`) for long English lines
     * and gentle time-expansion (`speedFactor in 0.78..0.98`) for short English lines so the
     * synthesized voice aligns cleanly with the actor's mouth-movement duration without pitch shift.
     */
    internal fun timeScaleWsola(
        pcm: ShortArray,
        speedFactor: Double,
        sampleRate: Int = OUTPUT_SAMPLE_RATE
    ): ShortArray {
        if (pcm.isEmpty() || (speedFactor in 0.98..1.02)) return pcm
        val factor = speedFactor.coerceIn(0.78, 1.85)
        val frameSize = ((sampleRate * 32) / 1000).coerceAtLeast(256) // 32ms Hann-like window
        val overlap = frameSize / 2
        val synthesisHop = frameSize - overlap
        val analysisHop = (synthesisHop * factor).roundToInt().coerceAtLeast(16)
        val searchRadius = ((sampleRate * 6) / 1000).coerceAtLeast(16)

        val expectedOutLen = (pcm.size / factor).roundToInt().coerceAtLeast(frameSize)
        if (pcm.size <= frameSize + analysisHop) return pcm

        val out = FloatArray(expectedOutLen + frameSize * 2)
        val norm = FloatArray(expectedOutLen + frameSize * 2)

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
                    k += 4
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
            val normalized = enhanceVocalClarityAndWarmth(trimmed, line.speaker, OUTPUT_SAMPLE_RATE)

            val nextStartMs = lines.getOrNull(idx + 1)?.startMs ?: safeTotalMs
            val lineWindowMs = (line.endMs - line.startMs).coerceAtLeast(450L)
            val gapBeforeNextMs = if (idx < lines.lastIndex) {
                val rawGap = nextStartMs - line.startMs - 25L
                if (rawGap >= 120L) rawGap else (nextStartMs - line.startMs).coerceAtLeast(120L)
            } else {
                Long.MAX_VALUE
            }
            val naturalGraceMs = maxOf(lineWindowMs + 260L, (lineWindowMs * 1.18).roundToLong())
            val maxAllowedMs = if (idx < lines.lastIndex) {
                minOf(gapBeforeNextMs, naturalGraceMs)
                    .coerceAtLeast(minOf(gapBeforeNextMs, 350L).coerceAtLeast(120L))
            } else {
                maxOf(naturalGraceMs, lineWindowMs + 500L)
            }

            val clipDurationMs = (normalized.size * 1000L) / OUTPUT_SAMPLE_RATE
            val targetStretchMs = minOf((lineWindowMs * 0.92).roundToLong(), gapBeforeNextMs)
            val scaled = when {
                clipDurationMs > maxAllowedMs && maxAllowedMs > 0L -> {
                    val speed = (clipDurationMs.toDouble() / maxAllowedMs.toDouble()).coerceIn(1.03, 1.85)
                    timeScaleWsola(normalized, speed, OUTPUT_SAMPLE_RATE)
                }
                lineWindowMs in 950L..5_200L &&
                    clipDurationMs in 350L..((lineWindowMs * 0.78).roundToLong()) &&
                    targetStretchMs > clipDurationMs + 120L -> {
                    val expandSpeed = (clipDurationMs.toDouble() / targetStretchMs.toDouble()).coerceIn(0.80, 0.96)
                    timeScaleWsola(normalized, expandSpeed, OUTPUT_SAMPLE_RATE)
                }
                else -> normalized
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

    /**
     * Quick non-blocking check whether any sidecar subtitle file (`.srt`/`.vtt`), local HLS subtitle
     * entry (`#EXT-X-MEDIA:TYPE=SUBTITLES`), or embedded container subtitle track exists locally.
     */
    internal fun hasLocalSubtitleTrackOrSidecar(sourceFile: File?, epDir: File?): Boolean {
        if (findSidecarSubtitleFile(sourceFile, epDir) != null) return true
        if (sourceFile != null && sourceFile.exists() && sourceFile.isFile) {
            val lower = sourceFile.name.lowercase()
            if (lower.endsWith(".m3u8")) {
                val lines = runCatching { sourceFile.readLines() }.getOrDefault(emptyList())
                val baseDir = sourceFile.parentFile
                for (line in lines) {
                    if (line.startsWith("#EXT-X-MEDIA:") && line.contains("TYPE=SUBTITLES", ignoreCase = true)) {
                        val uri = Regex("""URI="([^"]+)"""").find(line)?.groupValues?.getOrNull(1)
                        val resolved = if (baseDir != null && !uri.isNullOrBlank()) resolveLocalHlsEntry(baseDir, uri) else null
                        if (resolved != null && resolved.exists() && resolved.length() > 0L) return true
                    }
                }
            } else if (lower.endsWith(".mp4") || lower.endsWith(".m4v") || lower.endsWith(".mov") || lower.endsWith(".mkv")) {
                if (hasEmbeddedContainerSubtitleTrack(sourceFile)) return true
            }
        }
        return false
    }

    /**
     * Extracts timed subtitle cues 100% locally from:
     * 1) Sidecar `.srt` / `.vtt` files in [epDir] or next to [sourceFile]
     * 2) Local HLS `#EXT-X-MEDIA:TYPE=SUBTITLES` playlists / `.vtt` files
     * 3) Embedded container subtitle tracks (`tx3g`, `subrip`, `vtt`, `text/`) via `MediaExtractor`.
     */
    internal fun extractLocalSubtitleCues(sourceFile: File?, epDir: File?): List<SubtitleCue> {
        val sidecar = findSidecarSubtitleFile(sourceFile, epDir)
        if (sidecar != null) {
            val parsed = runCatching { parseSrtOrVttContent(sidecar.readText()) }.getOrDefault(emptyList())
            if (parsed.isNotEmpty()) return parsed
        }
        if (sourceFile != null && sourceFile.exists() && sourceFile.isFile) {
            val lower = sourceFile.name.lowercase()
            if (lower.endsWith(".m3u8")) {
                val hlsCues = extractLocalHlsSubtitleCues(sourceFile)
                if (hlsCues.isNotEmpty()) return hlsCues
            } else if (lower.endsWith(".mp4") || lower.endsWith(".m4v") || lower.endsWith(".mov") || lower.endsWith(".mkv")) {
                val embedded = extractEmbeddedContainerSubtitleCues(sourceFile)
                if (embedded.isNotEmpty()) return embedded
            }
        }
        return emptyList()
    }

    private fun findSidecarSubtitleFile(sourceFile: File?, epDir: File?): File? {
        val candidateDirs = listOfNotNull(epDir, sourceFile?.parentFile).distinctBy { it.absolutePath }
        for (dir in candidateDirs) {
            if (!dir.exists() || !dir.isDirectory) continue
            val files = dir.listFiles().orEmpty()
            val match = files
                .filter { it.isFile && it.length() in 10L..(4L * 1024L * 1024L) }
                .sortedBy { it.name.lowercase() }
                .firstOrNull { f ->
                    val name = f.name.lowercase()
                    name.endsWith(".srt") || name.endsWith(".vtt")
                }
            if (match != null) return match
        }
        return null
    }

    private fun extractLocalHlsSubtitleCues(playlistFile: File): List<SubtitleCue> {
        val baseDir = playlistFile.parentFile ?: return emptyList()
        val lines = runCatching { playlistFile.readLines() }.getOrDefault(emptyList())
        for (rawLine in lines) {
            val line = rawLine.trim()
            if (line.startsWith("#EXT-X-MEDIA:") && line.contains("TYPE=SUBTITLES", ignoreCase = true)) {
                val uri = Regex("""URI="([^"]+)"""").find(line)?.groupValues?.getOrNull(1) ?: continue
                val subEntry = resolveLocalHlsEntry(baseDir, uri) ?: continue
                if (!subEntry.exists() || !subEntry.isFile) continue
                val subText = runCatching { subEntry.readText() }.getOrDefault("")
                if (subEntry.name.lowercase().endsWith(".m3u8")) {
                    val subBase = subEntry.parentFile ?: baseDir
                    val combined = buildList {
                        for (subLine in subText.lines()) {
                            val t = subLine.trim()
                            if (t.isNotEmpty() && !t.startsWith("#")) {
                                val seg = resolveLocalHlsEntry(subBase, t)
                                if (seg != null && seg.exists() && seg.length() > 0L) {
                                    addAll(runCatching { parseSrtOrVttContent(seg.readText()) }.getOrDefault(emptyList()))
                                }
                            }
                        }
                    }
                    if (combined.isNotEmpty()) return combined.sortedBy { it.startMs }
                } else {
                    val parsed = parseSrtOrVttContent(subText)
                    if (parsed.isNotEmpty()) return parsed
                }
            }
        }
        return emptyList()
    }

    private fun hasEmbeddedContainerSubtitleTrack(sourceFile: File): Boolean {
        if (sourceFile.length() < 64L) return false
        val extractor = MediaExtractor()
        return try {
            extractor.setDataSource(sourceFile.absolutePath)
            (0 until extractor.trackCount).any { idx ->
                val mime = extractor.getTrackFormat(idx).getString(MediaFormat.KEY_MIME).orEmpty().lowercase()
                isSupportedSubtitleMime(mime)
            }
        } catch (_: Throwable) {
            false
        } finally {
            runCatching { extractor.release() }
        }
    }

    private fun extractEmbeddedContainerSubtitleCues(sourceFile: File): List<SubtitleCue> {
        if (sourceFile.length() < 64L) return emptyList()
        val extractor = MediaExtractor()
        return try {
            extractor.setDataSource(sourceFile.absolutePath)
            var subTrackIdx = -1
            var subMime = ""
            for (idx in 0 until extractor.trackCount) {
                val fmt = extractor.getTrackFormat(idx)
                val mime = fmt.getString(MediaFormat.KEY_MIME).orEmpty().lowercase()
                if (isSupportedSubtitleMime(mime)) {
                    subTrackIdx = idx
                    subMime = mime
                    break
                }
            }
            if (subTrackIdx < 0) return emptyList()

            extractor.selectTrack(subTrackIdx)
            val buf = ByteBuffer.allocate(64 * 1024)
            val rawSamples = mutableListOf<Pair<Long, String>>()
            var iterations = 0
            while (iterations++ < 2_500) {
                buf.clear()
                val sampleSize = extractor.readSampleData(buf, 0)
                if (sampleSize < 0) break
                val startUs = extractor.sampleTime.coerceAtLeast(0L)
                if (sampleSize > 0) {
                    val rawBytes = ByteArray(sampleSize)
                    buf.position(0)
                    buf.get(rawBytes)
                    val decoded = decodeSubtitleSamplePayload(rawBytes, subMime)
                    if (decoded.isNotBlank()) {
                        rawSamples.add((startUs / 1000L) to decoded)
                    }
                }
                if (!extractor.advance()) break
            }
            val sortedSamples = rawSamples.sortedBy { it.first }
            sortedSamples.mapIndexed { idx, (startMs, text) ->
                val nextStartMs = sortedSamples.getOrNull(idx + 1)?.first
                val endMs = if (nextStartMs != null && nextStartMs > startMs + 600L) {
                    (nextStartMs - 40L).coerceIn(startMs + 600L, startMs + 5_000L)
                } else {
                    startMs + 2_200L
                }
                SubtitleCue(startMs = startMs, endMs = endMs, text = text)
            }
        } catch (t: Throwable) {
            Log.w(TAG, "Embedded subtitle extraction skipped: ${t.message}")
            emptyList()
        } finally {
            runCatching { extractor.release() }
        }
    }

    private fun isSupportedSubtitleMime(mime: String): Boolean {
        return mime.startsWith("text/") ||
            mime == "application/x-subrip" ||
            mime == "application/ttml+xml" ||
            mime == "application/tx3g" ||
            mime == "text/vtt"
    }

    private fun decodeSubtitleSamplePayload(bytes: ByteArray, mime: String): String {
        val rawStr = if (mime.contains("tx3g") && bytes.size >= 2) {
            // MP4 3GPP timed-text samples prefix UTF-8 text with a 2-byte big-endian char/byte length
            val len = ((bytes[0].toInt() and 0xFF) shl 8) or (bytes[1].toInt() and 0xFF)
            if (len in 1..(bytes.size - 2)) {
                String(bytes, 2, len, Charsets.UTF_8)
            } else {
                String(bytes, Charsets.UTF_8)
            }
        } else {
            String(bytes, Charsets.UTF_8)
        }
        return cleanSubtitleMarkup(rawStr)
    }

    internal fun parseSrtOrVttContent(raw: String): List<SubtitleCue> {
        if (raw.isBlank()) return emptyList()
        val normalized = raw
            .removePrefix("\uFEFF")
            .replace("\r\n", "\n")
            .replace('\r', '\n')
        val lines = normalized.lines()
        val cues = mutableListOf<SubtitleCue>()
        val timeLineRegex = Regex(
            """^\s*(?:(\d{1,2}):)?(\d{2}):(\d{2})[.,](\d{3})\s*-->\s*(?:(\d{1,2}):)?(\d{2}):(\d{2})[.,](\d{3}).*$"""
        )

        var idx = 0
        while (idx < lines.size) {
            val match = timeLineRegex.matchEntire(lines[idx].trim())
            if (match == null) {
                idx++
                continue
            }
            val startMs = parseTimestampGroupsMs(
                hrs = match.groupValues[1],
                min = match.groupValues[2],
                sec = match.groupValues[3],
                ms = match.groupValues[4]
            )
            val endMs = parseTimestampGroupsMs(
                hrs = match.groupValues[5],
                min = match.groupValues[6],
                sec = match.groupValues[7],
                ms = match.groupValues[8]
            )
            idx++
            val bodyLines = mutableListOf<String>()
            while (idx < lines.size && lines[idx].isNotBlank()) {
                val candidate = lines[idx].trim()
                if (timeLineRegex.matches(candidate)) break
                if (!candidate.startsWith("NOTE ", ignoreCase = true)) {
                    bodyLines.add(candidate)
                }
                idx++
            }
            val cleaned = cleanSubtitleMarkup(bodyLines.joinToString(" "))
            if (cleaned.isNotBlank() && endMs >= 0L && startMs >= 0L) {
                cues.add(
                    SubtitleCue(
                        startMs = startMs,
                        endMs = maxOf(endMs, startMs + 600L),
                        text = cleaned
                    )
                )
            }
        }
        return cues.sortedBy { it.startMs }
    }

    private fun parseTimestampGroupsMs(hrs: String, min: String, sec: String, ms: String): Long {
        val h = hrs.toLongOrNull() ?: 0L
        val m = min.toLongOrNull() ?: 0L
        val s = sec.toLongOrNull() ?: 0L
        val millis = ms.padEnd(3, '0').take(3).toLongOrNull() ?: 0L
        return ((h * 3600L) + (m * 60L) + s) * 1000L + millis
    }

    private fun cleanSubtitleMarkup(raw: String): String {
        return raw
            .replace(Regex("\\{[^}]*\\}"), " ")
            .replace(Regex("<[^>]+>"), " ")
            .replace(Regex("\\s+"), " ")
            .trim()
    }

    /**
     * Decodes a timeline audio chunk into 24kHz mono 16-bit PCM once and caches the result on the
     * chunk so `estimateCueAcoustics`, `synthesizeOfflineTimedScriptFromAudio`, and
     * `snapLinesToAcousticSpeechEnvelope` never re-transcode or re-parse the same audio chunk.
     */
    internal fun getOrDecodeChunkPcm24k(
        chunk: TimelineAudioChunk,
        tempDir: File? = null
    ): ShortArray {
        val cached = chunk.cachedPcm24k
        if (cached != null) return cached
        val decoded = when {
            chunk.mimeType.equals("audio/wav", ignoreCase = true) && chunk.file.exists() && chunk.file.length() > 44L -> {
                runCatching { parseWavToPcm24k(chunk.file.readBytes()) }.getOrDefault(ShortArray(0))
            }
            tempDir != null && chunk.file.exists() && chunk.file.length() > 44L -> {
                val wavFile = runCatching { transcodeAudioFileToWav16k(chunk.file, tempDir) }.getOrNull()
                if (wavFile != null && wavFile.exists() && wavFile.length() > 44L) {
                    runCatching { parseWavToPcm24k(wavFile.readBytes()) }.getOrDefault(ShortArray(0))
                } else {
                    ShortArray(0)
                }
            }
            else -> ShortArray(0)
        }
        if (decoded.isNotEmpty()) {
            chunk.cachedPcm24k = decoded
        }
        return decoded
    }

    /**
     * Computes pure-Kotlin acoustic pitch (female vs male fundamental band) and loudness hints
     * from any available audio chunks produced during audio extraction, reusing cached PCM.
     */
    internal fun estimateCueAcoustics(
        extracted: ExtractedAudioChunks?,
        cues: List<SubtitleCue>,
        tempDir: File? = null
    ): Map<Int, CueAcousticHint> {
        if (extracted == null || cues.isEmpty()) return emptyMap()
        val pcmByChunk = extracted.chunks.mapNotNull { chunk ->
            val samples = getOrDecodeChunkPcm24k(chunk, tempDir)
            if (samples.isNotEmpty()) Triple(chunk.startMs, chunk.durationMs, samples) else null
        }
        if (pcmByChunk.isEmpty()) return emptyMap()

        // Compute episode median RMS for relative loud/soft energy ratio
        val rawSlices = mutableMapOf<Int, ShortArray>()
        val rmsList = mutableListOf<Double>()
        cues.forEachIndexed { idx, cue ->
            val chunkTriple = pcmByChunk.firstOrNull { (cStart, cDur, _) ->
                cue.startMs >= cStart && cue.startMs < cStart + cDur
            } ?: return@forEachIndexed
            val (cStart, _, samples) = chunkTriple
            val relStartSample = (((cue.startMs - cStart).coerceAtLeast(0L) * OUTPUT_SAMPLE_RATE) / 1000L).toInt()
            val relEndSample = (((cue.endMs - cStart).coerceAtLeast(cue.startMs - cStart + 400L) * OUTPUT_SAMPLE_RATE) / 1000L)
                .toInt()
                .coerceAtMost(samples.size)
            if (relEndSample - relStartSample >= OUTPUT_SAMPLE_RATE / 10) {
                val slice = samples.copyOfRange(relStartSample.coerceAtLeast(0), min(relEndSample, relStartSample + OUTPUT_SAMPLE_RATE * 4))
                rawSlices[idx] = slice
                rmsList.add(computeRms(slice))
            }
        }
        if (rawSlices.isEmpty()) return emptyMap()
        val sortedRms = rmsList.sorted()
        val baselineRms = sortedRms[sortedRms.size / 2].coerceAtLeast(150.0)

        val hints = mutableMapOf<Int, CueAcousticHint>()
        for ((idx, slice) in rawSlices) {
            hints[idx] = estimateGenderAndEnergyFromPcm(slice, OUTPUT_SAMPLE_RATE, baselineRms)
        }
        return hints
    }

    internal fun estimateGenderAndEnergyFromPcm(
        samples: ShortArray,
        sampleRate: Int = OUTPUT_SAMPLE_RATE,
        baselineRms: Double = 2_000.0
    ): CueAcousticHint {
        if (samples.size < sampleRate / 12) return CueAcousticHint("U", 1.0f)
        val rms = computeRms(samples)
        val energyRatio = (rms / baselineRms.coerceAtLeast(120.0)).toFloat().coerceIn(0.2f, 3.0f)
        if (rms < 120.0) return CueAcousticHint("U", energyRatio)

        // Autocorrelation pitch estimate across up to 3 voiced 40ms frames (80 Hz .. 310 Hz fundamental range)
        val winSize = ((sampleRate * 40) / 1000).coerceAtMost(samples.size)
        val minLag = (sampleRate / 310).coerceAtLeast(12)
        val maxLag = (sampleRate / 80).coerceAtMost(winSize - 1)
        if (maxLag <= minLag) return CueAcousticHint("U", energyRatio)

        val f0Estimates = mutableListOf<Double>()
        val step = (samples.size / 3).coerceAtLeast(winSize)
        var start = 0
        while (start + winSize <= samples.size && f0Estimates.size < 3) {
            val f0 = estimateFrameF0Hz(samples, start, winSize, minLag, maxLag, sampleRate)
            if (f0 > 0.0) f0Estimates.add(f0)
            start += step
        }

        val medianF0 = if (f0Estimates.isEmpty()) {
            0.0
        } else {
            f0Estimates.sorted()[f0Estimates.size / 2]
        }
        val gender = when {
            medianF0 >= 168.0 -> "F"
            medianF0 in 75.0..158.0 -> "M"
            else -> "U"
        }
        val spectralBrightnessHz = computeZeroCrossingHz(samples, sampleRate)
        return CueAcousticHint(gender, energyRatio, medianF0, spectralBrightnessHz)
    }

    private fun computeZeroCrossingHz(samples: ShortArray, sampleRate: Int): Double {
        if (samples.size < 64) return 0.0
        var crossings = 0
        var prevPositive = samples[0] >= 0
        for (i in 1 until samples.size) {
            val curPositive = samples[i] >= 0
            if (curPositive != prevPositive) {
                crossings++
                prevPositive = curPositive
            }
        }
        val durationSec = samples.size.toDouble() / sampleRate.toDouble()
        return if (durationSec > 0.0) (crossings / 2.0) / durationSec else 0.0
    }

    private fun estimateFrameF0Hz(
        samples: ShortArray,
        start: Int,
        winSize: Int,
        minLag: Int,
        maxLag: Int,
        sampleRate: Int
    ): Double {
        if (start + winSize > samples.size || maxLag <= minLag) return 0.0
        var frameEnergy = 0.0
        for (i in 0 until winSize) {
            val s = samples[start + i].toDouble()
            frameEnergy += s * s
        }
        if (frameEnergy <= 1e6) return 0.0
        var bestLag = -1
        var bestCorr = 0.0
        for (lag in minLag..maxLag) {
            var num = 0.0
            var denA = 0.0
            var denB = 0.0
            val limit = winSize - lag
            var i = 0
            while (i < limit) {
                val a = samples[start + i].toDouble()
                val b = samples[start + i + lag].toDouble()
                num += a * b
                denA += a * a
                denB += b * b
                i += 2
            }
            val denom = kotlin.math.sqrt(denA * denB)
            if (denom > 1.0) {
                val normCorr = num / denom
                if (normCorr > bestCorr) {
                    bestCorr = normCorr
                    bestLag = lag
                }
            }
        }
        return if (bestLag > 0 && bestCorr >= 0.42) sampleRate.toDouble() / bestLag.toDouble() else 0.0
    }

    private fun computeRms(samples: ShortArray): Double {
        if (samples.isEmpty()) return 0.0
        var sumSq = 0.0
        for (s in samples) {
            val d = s.toDouble()
            sumSq += d * d
        }
        return kotlin.math.sqrt(sumSq / samples.size.toDouble())
    }

    internal data class OfflineSpeechSegment(
        val startMs: Long,
        val endMs: Long,
        val speaker: String,
        val emotion: String,
        val syllableCount: Int = 5,
        val pitchContour: String = "statement"
    )

    /**
     * Snaps dialogue line `startMs` and `endMs` timestamps to the actor's true acoustic vocal
     * onset and offset detected in `10ms` energy frames from the original episode audio track.
     * Reuses cached chunk PCM so zero duplicate transcoding or disk reading occurs.
     */
    internal fun snapLinesToAcousticSpeechEnvelope(
        lines: List<DubLine>,
        extracted: ExtractedAudioChunks?,
        tempDir: File? = null
    ): List<DubLine> {
        if (lines.isEmpty() || extracted == null) return lines

        // Build 10ms RMS energy envelope per audio chunk (using cached 24kHz PCM)
        data class ChunkEnvelope(
            val chunkStartMs: Long,
            val chunkDurationMs: Long,
            val frameRms: FloatArray,
            val voiceThreshold: Float
        )

        val envelopes = extracted.chunks.mapNotNull { chunk ->
            val pcm = getOrDecodeChunkPcm24k(chunk, tempDir)
            if (pcm.size < OUTPUT_SAMPLE_RATE / 5) return@mapNotNull null
            val frameSamples = (OUTPUT_SAMPLE_RATE * 10) / 1000 // 10ms = 240 samples at 24kHz
            val numFrames = pcm.size / frameSamples
            if (numFrames < 10) return@mapNotNull null
            val rmsArr = FloatArray(numFrames)
            for (f in 0 until numFrames) {
                val base = f * frameSamples
                var sumSq = 0.0
                for (i in 0 until frameSamples) {
                    val v = pcm[base + i].toDouble()
                    sumSq += v * v
                }
                rmsArr[f] = kotlin.math.sqrt(sumSq / frameSamples).toFloat()
            }
            val sorted = rmsArr.sorted()
            val noiseFloor = sorted[(sorted.size * 0.25).toInt().coerceIn(0, sorted.lastIndex)]
            val peakEnergy = sorted[(sorted.size * 0.90).toInt().coerceIn(0, sorted.lastIndex)]
            if (peakEnergy - noiseFloor < 180f) return@mapNotNull null
            val threshold = (noiseFloor + (peakEnergy - noiseFloor) * 0.24f).coerceAtLeast(220f)
            ChunkEnvelope(
                chunkStartMs = chunk.startMs,
                chunkDurationMs = (numFrames * 10L),
                frameRms = rmsArr,
                voiceThreshold = threshold
            )
        }
        if (envelopes.isEmpty()) return lines

        val snapped = ArrayList<DubLine>(lines.size)
        for (idx in lines.indices) {
            val line = lines[idx]
            val env = envelopes.firstOrNull {
                line.startMs >= it.chunkStartMs - 200L &&
                    line.startMs <= it.chunkStartMs + it.chunkDurationMs + 200L
            }
            if (env == null) {
                snapped.add(line)
                continue
            }

            val prevEndFloorMs = if (idx > 0) snapped[idx - 1].endMs + 30L else 0L
            val nextStartCeilMs = if (idx < lines.lastIndex) lines[idx + 1].startMs - 30L else Long.MAX_VALUE

            // Search [-320ms .. +340ms] around line.startMs for the first sustained (20ms) vocal onset
            val nominalStartFrame = (((line.startMs - env.chunkStartMs) / 10L).toInt()).coerceIn(0, env.frameRms.lastIndex)
            val minStartFrame = ((nominalStartFrame - 32).coerceAtLeast(0))
            val maxStartFrame = ((nominalStartFrame + 34).coerceAtMost(env.frameRms.lastIndex - 1))
            var onsetFrame = nominalStartFrame
            for (f in minStartFrame..maxStartFrame) {
                if (env.frameRms[f] >= env.voiceThreshold && env.frameRms[f + 1] >= env.voiceThreshold * 0.85f) {
                    onsetFrame = f
                    break
                }
            }
            val candidateStartMs = (env.chunkStartMs + onsetFrame * 10L)
                .coerceIn(maxOf(0L, prevEndFloorMs), maxOf(prevEndFloorMs, line.endMs - 350L))

            // Search [-300ms .. +380ms] around line.endMs for the last sustained vocal offset
            val nominalEndFrame = (((line.endMs - env.chunkStartMs) / 10L).toInt()).coerceIn(onsetFrame + 4, env.frameRms.lastIndex)
            val minEndFrame = (nominalEndFrame - 30).coerceAtLeast(onsetFrame + 4)
            val maxEndFrame = (nominalEndFrame + 38).coerceAtMost(env.frameRms.lastIndex)
            var offsetFrame = nominalEndFrame
            for (f in maxEndFrame downTo minEndFrame) {
                if (env.frameRms[f] >= env.voiceThreshold * 0.85f) {
                    offsetFrame = f
                    break
                }
            }
            val candidateEndMs = (env.chunkStartMs + (offsetFrame + 1) * 10L)
                .coerceIn(candidateStartMs + 420L, maxOf(candidateStartMs + 420L, nextStartCeilMs))

            snapped.add(
                line.copy(
                    startMs = candidateStartMs,
                    endMs = candidateEndMs
                )
            )
        }
        return snapped
    }

    /**
     * Aligns transcribed or translated `DubLine` entries with the drama series' learned character
     * pitch centroids (`SeriesVoiceProfile`) using the extracted episode audio track, and updates
     * the series voice profile on disk so cloud-transcribed episodes also maintain cross-episode
     * character voice consistency.
     */
    internal fun alignLinesWithSeriesVoiceProfile(
        lines: List<DubLine>,
        extracted: ExtractedAudioChunks?,
        tempDir: File? = null,
        videoId: Int = 0,
        mediaDir: File? = null
    ): List<DubLine> {
        if (lines.isEmpty() || extracted == null || videoId <= 0) return lines
        val chunkPcms = extracted.chunks.mapNotNull { chunk ->
            val pcm = chunk.cachedPcm24k ?: if (chunk.mimeType.equals("audio/wav", ignoreCase = true) && chunk.file.exists() && chunk.file.length() > 44L) {
                runCatching { parseWavToPcm24k(chunk.file.readBytes()) }.getOrDefault(ShortArray(0)).also {
                    if (it.isNotEmpty()) chunk.cachedPcm24k = it
                }
            } else {
                ShortArray(0)
            }
            if (pcm.isEmpty()) null else (chunk to pcm)
        }
        if (chunkPcms.isEmpty()) return lines

        val rolePitchSamples = LinkedHashMap<String, MutableList<Double>>()
        val aligned = lines.map { line ->
            val match = chunkPcms.firstOrNull { (chunk, _) ->
                line.startMs >= chunk.startMs - 200L && line.startMs <= chunk.startMs + chunk.durationMs + 200L
            } ?: return@map line
            val (chunk, pcm) = match
            val relStartMs = (line.startMs - chunk.startMs).coerceAtLeast(0L)
            val relEndMs = (line.endMs - chunk.startMs).coerceAtLeast(relStartMs + 350L)
            val startSample = ((relStartMs * OUTPUT_SAMPLE_RATE) / 1000L).toInt().coerceIn(0, pcm.size - 1)
            val endSample = ((relEndMs * OUTPUT_SAMPLE_RATE) / 1000L).toInt().coerceIn(startSample + 1, pcm.size)
            if (endSample - startSample < OUTPUT_SAMPLE_RATE / 5) return@map line

            val slice = pcm.copyOfRange(startSample, endSample)
            val hint = estimateGenderAndEnergyFromPcm(slice, OUTPUT_SAMPLE_RATE, 900.0)
            val normalizedSpeaker = line.speaker.trim().uppercase()
            val inferredGender = when {
                hint.estimatedGender == "F" || hint.estimatedGender == "M" -> hint.estimatedGender
                normalizedSpeaker.startsWith("M") -> "M"
                else -> "F"
            }
            val fallbackSpeaker = when {
                inferredGender == "F" && normalizedSpeaker in setOf("F1", "F2", "F3") -> normalizedSpeaker
                inferredGender == "M" && normalizedSpeaker in setOf("M1", "M2", "M3") -> normalizedSpeaker
                inferredGender == "F" -> when {
                    hint.medianF0Hz >= 245.0 || hint.spectralBrightnessHz >= 2150.0 -> "F3"
                    hint.medianF0Hz >= 220.0 || hint.energyRatio > 1.32f -> "F2"
                    else -> "F1"
                }
                else -> when {
                    hint.medianF0Hz in 75.0..112.0 -> "M3"
                    hint.medianF0Hz >= 136.0 || hint.energyRatio > 1.32f -> "M2"
                    else -> "M1"
                }
            }
            val consistentSpeaker = resolveCharacterConsistentSpeaker(
                videoId = videoId,
                gender = inferredGender,
                medianF0Hz = hint.medianF0Hz,
                energyRatio = hint.energyRatio,
                fallbackSpeaker = fallbackSpeaker
            )
            if (hint.medianF0Hz in 72.0..320.0) {
                rolePitchSamples.getOrPut(consistentSpeaker) { mutableListOf() }.add(hint.medianF0Hz)
            }
            if (consistentSpeaker != line.speaker) {
                line.copy(speaker = consistentSpeaker)
            } else {
                line
            }
        }
        if (rolePitchSamples.isNotEmpty()) {
            updateSeriesVoiceProfile(videoId = videoId, rolePitchSamplesHz = rolePitchSamples, mediaDir = mediaDir)
        }
        return aligned
    }

    /**
     * Pure-Kotlin on-device Voice Activity Detection (VAD) + F0 Pitch Speaker Diarization +
     * Syllable Nuclei Peak Counter + Intonation Contour Classifier.
     * Segments 24kHz mono PCM audio into natural speech windows (440ms..4,600ms) and classifies
     * speaker (`F1`, `F2`, `M1`, `M2`), vocal emotion (`angry`, `excited`, `sad`, `whisper`, `calm`, `neutral`),
     * articulated syllable count, and terminal intonation (`question`, `exclamation`, `confession`, `statement`).
     */
    internal fun detectSpeechSegmentsFromPcm(
        samples: ShortArray,
        sampleRate: Int = OUTPUT_SAMPLE_RATE,
        chunkStartMs: Long = 0L,
        videoId: Int = 0,
        mediaDir: File? = null
    ): List<OfflineSpeechSegment> {
        val frameMs = 20
        val frameSamples = ((sampleRate * frameMs) / 1000).coerceAtLeast(160)
        val numFrames = samples.size / frameSamples
        if (numFrames < 15) return emptyList()

        val frameRms = DoubleArray(numFrames)
        for (f in 0 until numFrames) {
            val base = f * frameSamples
            var sumSq = 0.0
            for (i in 0 until frameSamples) {
                val s = samples[base + i].toDouble()
                sumSq += s * s
            }
            frameRms[f] = kotlin.math.sqrt(sumSq / frameSamples)
        }

        val sortedRms = frameRms.sorted()
        val noiseFloor = sortedRms[(sortedRms.size * 0.20).toInt().coerceIn(0, sortedRms.lastIndex)]
        val highEnergy = sortedRms[(sortedRms.size * 0.88).toInt().coerceIn(0, sortedRms.lastIndex)]
        val medianVoicedRms = sortedRms[(sortedRms.size * 0.60).toInt().coerceIn(0, sortedRms.lastIndex)].coerceAtLeast(250.0)
        if (highEnergy - noiseFloor < 160.0) return emptyList()

        val activeThreshold = (noiseFloor + (highEnergy - noiseFloor) * 0.25).coerceAtLeast(220.0)
        val rawWindows = mutableListOf<IntRange>()
        var inSpeech = false
        var segStart = 0
        var silenceCount = 0
        val hangOverFrames = 11 // 220ms bridge across micro-pauses inside a sentence
        val maxFramesPerSegment = 215 // ~4.3s max before splitting at lowest breath valley

        for (f in 0 until numFrames) {
            val voiced = frameRms[f] >= activeThreshold
            if (voiced) {
                if (!inSpeech) {
                    inSpeech = true
                    segStart = f
                }
                silenceCount = 0
                if (f - segStart >= maxFramesPerSegment) {
                    // Split long continuous utterances at the lowest energy valley in the last 360ms
                    var splitFrame = f
                    var minValleyRms = Double.MAX_VALUE
                    val searchStart = (f - 18).coerceAtLeast(segStart + 22)
                    for (cand in searchStart..f) {
                        if (frameRms[cand] < minValleyRms) {
                            minValleyRms = frameRms[cand]
                            splitFrame = cand
                        }
                    }
                    rawWindows.add(segStart..splitFrame)
                    segStart = (splitFrame + 1).coerceAtMost(f)
                    inSpeech = segStart < f
                }
            } else if (inSpeech) {
                silenceCount++
                if (silenceCount >= hangOverFrames) {
                    val segEnd = (f - silenceCount + 1).coerceAtLeast(segStart)
                    if (segEnd - segStart >= 22) { // >= 440ms spoken burst
                        rawWindows.add(segStart..segEnd)
                    }
                    inSpeech = false
                    silenceCount = 0
                }
            }
        }
        if (inSpeech && (numFrames - 1 - segStart) >= 22) {
            rawWindows.add(segStart until numFrames)
        }

        if (rawWindows.isEmpty()) return emptyList()

        val winSize40ms = ((sampleRate * 40) / 1000).coerceAtLeast(160)
        val minLag = (sampleRate / 310).coerceAtLeast(12)
        val maxLag = (sampleRate / 80).coerceAtMost(winSize40ms - 1)

        var femaleIdx = 0
        var maleIdx = 0
        var lastGender = "F"
        val rolePitchSamples = LinkedHashMap<String, MutableList<Double>>()
        val segments = rawWindows.map { frameRange ->
            val startSample = (frameRange.first * frameSamples).coerceIn(0, samples.size - 1)
            val endSample = ((frameRange.last + 1) * frameSamples).coerceIn(startSample + 1, samples.size)
            val slice = samples.copyOfRange(startSample, endSample)
            val hint = estimateGenderAndEnergyFromPcm(slice, sampleRate, medianVoicedRms)
            val resolvedGender = when (hint.estimatedGender) {
                "F", "M" -> {
                    lastGender = hint.estimatedGender
                    hint.estimatedGender
                }
                else -> lastGender
            }
            val heuristicSpeaker = if (resolvedGender == "F") {
                when {
                    hint.medianF0Hz >= 224.0 || hint.energyRatio > 1.32f || (femaleIdx++ % 3 == 2) -> "F2"
                    else -> "F1"
                }
            } else {
                when {
                    hint.medianF0Hz in 75.0..112.0 -> "M3"
                    hint.medianF0Hz >= 136.0 || hint.energyRatio > 1.32f || (maleIdx++ % 3 == 2) -> "M2"
                    else -> "M1"
                }
            }
            val speakerId = resolveCharacterConsistentSpeaker(
                videoId = videoId,
                gender = resolvedGender,
                medianF0Hz = hint.medianF0Hz,
                energyRatio = hint.energyRatio,
                fallbackSpeaker = heuristicSpeaker
            )
            if (hint.medianF0Hz in 72.0..320.0) {
                rolePitchSamples.getOrPut(speakerId) { mutableListOf() }.add(hint.medianF0Hz)
            }
            val emotion = when {
                hint.energyRatio >= 1.52f -> "angry"
                hint.energyRatio >= 1.25f -> "excited"
                hint.energyRatio <= 0.58f -> "whisper"
                hint.energyRatio <= 0.78f -> "sad"
                else -> "neutral"
            }

            // Count distinct vowel-nucleus syllable peaks (spaced >= 120ms = 6 frames apart)
            val syllableThreshold = activeThreshold * 1.08
            var syllablePeaks = 0
            var lastPeakFrame = -10
            for (f in (frameRange.first + 1) until frameRange.last) {
                val prev = frameRms[f - 1]
                val curr = frameRms[f]
                val next = frameRms[f + 1]
                if (curr >= syllableThreshold && curr >= prev && curr >= next && (f - lastPeakFrame) >= 6) {
                    syllablePeaks++
                    lastPeakFrame = f
                }
            }
            val durationMs = ((frameRange.last - frameRange.first + 1) * frameMs).toLong().coerceAtLeast(450L)
            val durationSyllableEstimate = ((durationMs * 4.2) / 1000.0).roundToInt().coerceIn(2, 18)
            val resolvedSyllables = if (syllablePeaks >= 2) {
                ((syllablePeaks * 2 + durationSyllableEstimate) / 3).coerceIn(2, 18)
            } else {
                durationSyllableEstimate
            }

            // Compare initial vs terminal F0 pitch to classify interrogative (?) vs imperative (!) vs statement (.)
            val headF0 = if (slice.size >= winSize40ms * 2) {
                estimateFrameF0Hz(slice, (slice.size * 0.12).toInt(), winSize40ms, minLag, maxLag, sampleRate)
            } else 0.0
            val tailF0 = if (slice.size >= winSize40ms * 2) {
                estimateFrameF0Hz(slice, (slice.size * 0.68).toInt().coerceAtMost(slice.size - winSize40ms), winSize40ms, minLag, maxLag, sampleRate)
            } else 0.0
            val pitchContour = when {
                headF0 > 0.0 && tailF0 > headF0 * 1.11 -> "question"
                emotion == "angry" || emotion == "excited" || (headF0 > 0.0 && tailF0 > 0.0 && tailF0 < headF0 * 0.85 && hint.energyRatio > 1.15f) -> "exclamation"
                emotion == "sad" || emotion == "whisper" -> "confession"
                else -> "statement"
            }

            OfflineSpeechSegment(
                startMs = chunkStartMs + frameRange.first * frameMs.toLong(),
                endMs = chunkStartMs + (frameRange.last + 1) * frameMs.toLong(),
                speaker = speakerId,
                emotion = emotion,
                syllableCount = resolvedSyllables,
                pitchContour = pitchContour
            )
        }
        if (videoId > 0 && rolePitchSamples.isNotEmpty()) {
            updateSeriesVoiceProfile(videoId = videoId, rolePitchSamplesHz = rolePitchSamples, mediaDir = mediaDir)
        }
        return segments
    }
}
