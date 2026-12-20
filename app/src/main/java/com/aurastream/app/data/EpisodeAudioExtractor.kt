package com.aurastream.app.data

import android.content.Context
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMuxer
import android.util.Log
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.isActive
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.ByteBuffer
import javax.crypto.Cipher
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.SecretKeySpec

internal data class ExtractedAudioChunk(
    val index: Int,
    val totalChunks: Int,
    val offsetMs: Long,
    val durationMs: Long,
    val mimeType: String,
    val bytes: ByteArray
)

internal data class HlsMediaSegment(
    val uri: String,
    val startMs: Long,
    val durationMs: Long,
    val sequenceNumber: Long,
    val keyUri: String? = null,
    val keyIvHex: String? = null,
    val initMapUri: String? = null
)

/**
 * Extracts compressed audio tracks in tightly anchored ~45-second chunks from local or cached
 * MP4 and HLS (.m3u8 / MPEG-TS / fMP4) episodes without re-encoding or native FFmpeg bloat.
 * This App Created by AAA. All rights reserved.
 */
object EpisodeAudioExtractor {

    private const val TAG = "EpisodeAudioExtractor"
    internal const val FIRST_CHUNK_DURATION_MS = 15_000L
    internal const val TARGET_CHUNK_DURATION_MS = 30_000L
    private const val MAX_CHUNK_BYTES = 12 * 1024 * 1024 // Well below Gemini 20 MB inline limit
    private const val MAX_EPISODE_DURATION_MS = 20L * 60L * 1000L // Safety ceiling (20 min)

    private val EXTINF_REGEX = Regex("""#EXTINF:\s*([0-9]+(?:\.[0-9]+)?)""", RegexOption.IGNORE_CASE)
    private val MEDIA_SEQ_REGEX = Regex("""#EXT-X-MEDIA-SEQUENCE:\s*(\d+)""", RegexOption.IGNORE_CASE)
    private val URI_ATTR_REGEX = Regex("""URI=(?:"([^"]+)"|'([^']+)'|([^,\s]+))""", RegexOption.IGNORE_CASE)
    private val IV_ATTR_REGEX = Regex("""IV=(?:0x)?([0-9a-fA-F]+)""", RegexOption.IGNORE_CASE)
    private const val AUDIO_TMP_DIR_NAME = "aura_audio_tmp"
    private const val BASE_PTS_NORMALIZE_THRESHOLD_US = 10_000_000L // >10s initial container PTS is a remux offset

    /**
     * Removes any orphaned temporary MP4/M4A files left in aura_audio_tmp if a prior process
     * was killed mid-extraction. Safe to invoke at startup or during cache purge.
     */
    fun cleanupStaleTempFiles(context: Context, maxAgeMs: Long = 10L * 60L * 1000L): Long {
        val dir = File(context.applicationContext.cacheDir, AUDIO_TMP_DIR_NAME)
        if (!dir.isDirectory) return 0L
        val now = System.currentTimeMillis()
        var freed = 0L
        dir.listFiles()?.forEach { file ->
            if (file.isFile) {
                val age = now - file.lastModified()
                if (maxAgeMs <= 0L || age >= maxAgeMs || age < -60_000L) {
                    val len = file.length()
                    if (file.delete()) freed += len
                }
            }
        }
        return freed
    }

    internal fun normalizeContainerBasePtsUs(firstSamplePtsUs: Long): Long {
        return if (firstSamplePtsUs > BASE_PTS_NORMALIZE_THRESHOLD_US) firstSamplePtsUs else 0L
    }

    internal fun resolveSafeLocalHlsFile(parentDir: File, ref: String): File? {
        val clean = ref.trim().removePrefix("file://").substringBefore('?').substringBefore('#')
        if (clean.isBlank() || clean.startsWith("http://", true) || clean.startsWith("https://", true)) {
            return null
        }
        val parentCanonical = runCatching { parentDir.canonicalPath }.getOrNull() ?: return null
        val candidate = if (clean.startsWith("/")) File(clean) else File(parentDir, clean)
        val candCanonical = runCatching { candidate.canonicalPath }.getOrNull() ?: return null
        if (!candCanonical.startsWith("$parentCanonical${File.separator}")) return null
        return candidate.takeIf { it.exists() && it.isFile }
    }

    /**
     * Extracts audio chunks sequentially from either an offline file:// path or an online
     * HTTP/HTTPS URL (reading straight from Media3 SimpleCache whenever cached).
     */
    internal suspend fun extractChunks(
        context: Context,
        mediaUrl: String,
        headers: Map<String, String> = emptyMap(),
        onChunkReady: suspend (ExtractedAudioChunk) -> Unit
    ): Int = withContext(Dispatchers.IO) {
        val cleanUrl = mediaUrl.trim()
        if (cleanUrl.isBlank()) return@withContext 0

        if (cleanUrl.startsWith("file://")) {
            val localFile = File(cleanUrl.removePrefix("file://"))
            if (!localFile.exists() || !localFile.isFile) return@withContext 0
            return@withContext if (localFile.name.endsWith(".m3u8", ignoreCase = true)) {
                extractFromLocalHls(context, localFile, onChunkReady)
            } else {
                extractFromLocalMp4File(context, localFile, onChunkReady)
            }
        }

        if (EpisodePrebufferManager.isHlsUrl(cleanUrl)) {
            extractFromOnlineHls(context, cleanUrl, headers, onChunkReady)
        } else {
            extractFromOnlineMp4(context, cleanUrl, headers, onChunkReady)
        }
    }

    private suspend fun extractFromOnlineMp4(
        context: Context,
        streamUrl: String,
        headers: Map<String, String>,
        onChunkReady: suspend (ExtractedAudioChunk) -> Unit
    ): Int {
        // Fast path 1: if the episode is not already fully cached in SimpleCache, stream audio
        // directly via HTTP Range requests so chunk 0 (15s) emits immediately without waiting for
        // a 30-160 MB full MP4 download to finish.
        if (!EpisodePrebufferManager.isEpisodeFullyCached(context, streamUrl)) {
            val streamedChunks = extractFromRemoteMp4Stream(context, streamUrl, headers, onChunkReady)
            if (streamedChunks > 0) return streamedChunks
        }

        // Fast path 2 / fallback: read from SimpleCache (instant when cached) or copy to temp file.
        val tempDir = File(context.applicationContext.cacheDir, "aura_audio_tmp").apply { mkdirs() }
        val tempVideo = File(tempDir, "ep_${System.nanoTime()}.mp4")
        try {
            val copied = EpisodePrebufferManager.copyStreamFromCacheOrNetworkToFile(
                context = context,
                url = streamUrl,
                headers = headers,
                destFile = tempVideo
            )
            if (!copied || !tempVideo.exists() || tempVideo.length() < 4096L) return 0
            return extractFromLocalMp4File(context, tempVideo, onChunkReady)
        } finally {
            runCatching { tempVideo.delete() }
        }
    }

    private suspend fun extractFromRemoteMp4Stream(
        context: Context,
        streamUrl: String,
        headers: Map<String, String>,
        onChunkReady: suspend (ExtractedAudioChunk) -> Unit
    ): Int = withContext(Dispatchers.IO) {
        val extractor = MediaExtractor()
        try {
            withTimeout(12_000L) {
                extractor.setDataSource(streamUrl, headers)
            }
            extractFromConfiguredMediaExtractor(context, extractor, onChunkReady)
        } catch (ce: CancellationException) {
            if (ce is kotlinx.coroutines.TimeoutCancellationException) {
                Log.d(TAG, "Direct HTTP range MP4 audio stream timed out, falling back to cached copy")
                0
            } else {
                throw ce
            }
        } catch (t: Throwable) {
            Log.d(TAG, "Direct HTTP range MP4 audio stream unavailable, falling back to cached copy: ${t.message}")
            0
        } finally {
            runCatching { extractor.release() }
        }
    }

    /**
     * Splits an MP4/M4A file's compressed audio track directly into a fast 15-second opening chunk
     * followed by tightly anchored 30-second standalone .m4a chunks (no re-encoding, exact PTS sync).
     */
    internal suspend fun extractFromLocalMp4File(
        context: Context,
        mp4File: File,
        onChunkReady: suspend (ExtractedAudioChunk) -> Unit
    ): Int = withContext(Dispatchers.IO) {
        val extractor = MediaExtractor()
        try {
            extractor.setDataSource(mp4File.absolutePath)
            extractFromConfiguredMediaExtractor(context, extractor, onChunkReady)
        } catch (ce: CancellationException) {
            throw ce
        } catch (t: Throwable) {
            Log.w(TAG, "MP4 audio extraction failed: ${t.message}")
            0
        } finally {
            runCatching { extractor.release() }
        }
    }

    private suspend fun extractFromConfiguredMediaExtractor(
        context: Context,
        extractor: MediaExtractor,
        onChunkReady: suspend (ExtractedAudioChunk) -> Unit
    ): Int {
        val tempDir = File(context.applicationContext.cacheDir, "aura_audio_tmp").apply { mkdirs() }
        var emitted = 0
        return try {
            var audioTrackIndex = -1
            var audioFormat: MediaFormat? = null
            for (i in 0 until extractor.trackCount) {
                val fmt = extractor.getTrackFormat(i)
                val mime = fmt.getString(MediaFormat.KEY_MIME).orEmpty()
                if (mime.startsWith("audio/", ignoreCase = true)) {
                    audioTrackIndex = i
                    audioFormat = fmt
                    break
                }
            }
            if (audioTrackIndex < 0 || audioFormat == null) return 0
            extractor.selectTrack(audioTrackIndex)

            val totalDurationUs = runCatching {
                audioFormat.getLong(MediaFormat.KEY_DURATION)
            }.getOrDefault(0L).coerceAtMost(MAX_EPISODE_DURATION_MS * 1000L)
            val totalDurationMs = totalDurationUs / 1000L
            val estimatedChunks = when {
                totalDurationMs <= 0L -> 1
                totalDurationMs <= FIRST_CHUNK_DURATION_MS -> 1
                else -> 1 + (((totalDurationMs - FIRST_CHUNK_DURATION_MS) + TARGET_CHUNK_DURATION_MS - 1L) / TARGET_CHUNK_DURATION_MS)
                    .toInt()
                    .coerceAtLeast(1)
            }

            val maxInputSize = runCatching {
                audioFormat.getInteger(MediaFormat.KEY_MAX_INPUT_SIZE)
            }.getOrDefault(256 * 1024).coerceIn(64 * 1024, 1024 * 1024)
            var sampleBuf = ByteBuffer.allocate(maxInputSize)
            val bufferInfo = MediaCodec.BufferInfo()

            var chunkIdx = 0
            var chunkFile: File? = null
            var muxer: MediaMuxer? = null
            var muxTrack = -1
            var basePtsOffsetUs = -1L
            var chunkStartUs = -1L
            var chunkLastUs = 0L
            var lastWrittenPtsUs = -1L
            var chunkSamples = 0

            suspend fun finishCurrentChunk() {
                val activeMuxer = muxer
                val activeFile = chunkFile
                muxer = null
                chunkFile = null
                muxTrack = -1
                if (activeMuxer != null) {
                    if (chunkSamples > 0) runCatching { activeMuxer.stop() }
                    runCatching { activeMuxer.release() }
                }
                if (activeFile != null && activeFile.exists()) {
                    try {
                        if (chunkSamples > 0 && activeFile.length() in 512L..MAX_CHUNK_BYTES.toLong()) {
                            val bytes = activeFile.readBytes()
                            val offsetMs = (chunkStartUs.coerceAtLeast(0L)) / 1000L
                            val durMs = ((chunkLastUs - chunkStartUs).coerceAtLeast(1000_000L)) / 1000L
                            onChunkReady(
                                ExtractedAudioChunk(
                                    index = chunkIdx,
                                    totalChunks = maxOf(estimatedChunks, chunkIdx + 1),
                                    offsetMs = offsetMs,
                                    durationMs = durMs,
                                    mimeType = "audio/mp4",
                                    bytes = bytes
                                )
                            )
                            emitted++
                            chunkIdx++
                        }
                    } finally {
                        runCatching { activeFile.delete() }
                    }
                }
                chunkStartUs = -1L
                chunkLastUs = 0L
                lastWrittenPtsUs = -1L
                chunkSamples = 0
            }

            try {
                while (currentCoroutineContext().isActive) {
                    sampleBuf.clear()
                    val sampleSize = try {
                        extractor.readSampleData(sampleBuf, 0)
                    } catch (_: IllegalArgumentException) {
                        if (sampleBuf.capacity() < 2 * 1024 * 1024) {
                            sampleBuf = ByteBuffer.allocate((sampleBuf.capacity() * 2).coerceAtMost(2 * 1024 * 1024))
                            runCatching { extractor.readSampleData(sampleBuf, 0) }.getOrDefault(-1)
                        } else {
                            -1
                        }
                    }
                    if (sampleSize < 0) break
                    val rawSampleTimeUs = extractor.sampleTime
                    if (rawSampleTimeUs < 0L) {
                        extractor.advance()
                        continue
                    }
                    if (basePtsOffsetUs < 0L) {
                        basePtsOffsetUs = normalizeContainerBasePtsUs(rawSampleTimeUs)
                    }
                    val sampleTimeUs = (rawSampleTimeUs - basePtsOffsetUs).coerceAtLeast(0L)
                    if (sampleTimeUs > MAX_EPISODE_DURATION_MS * 1000L) break

                    val activeTargetUs = (if (chunkIdx == 0) FIRST_CHUNK_DURATION_MS else TARGET_CHUNK_DURATION_MS) * 1000L
                    if (chunkStartUs >= 0L && (sampleTimeUs - chunkStartUs) >= activeTargetUs) {
                        finishCurrentChunk()
                    }

                    if (muxer == null) {
                        val outFile = File(tempDir, "chunk_${System.nanoTime()}_$chunkIdx.m4a")
                        var createdMuxer: MediaMuxer? = null
                        try {
                            createdMuxer = MediaMuxer(outFile.absolutePath, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
                            val trackId = createdMuxer.addTrack(audioFormat)
                            createdMuxer.start()
                            chunkFile = outFile
                            muxer = createdMuxer
                            muxTrack = trackId
                            chunkStartUs = sampleTimeUs
                            chunkLastUs = sampleTimeUs
                        } catch (e: Exception) {
                            runCatching { createdMuxer?.release() }
                            runCatching { outFile.delete() }
                            throw e
                        }
                    }

                    val relPtsUs = (sampleTimeUs - chunkStartUs).coerceAtLeast(0L)
                    val safePtsUs = if (lastWrittenPtsUs >= 0L && relPtsUs <= lastWrittenPtsUs) {
                        lastWrittenPtsUs + 1L
                    } else {
                        relPtsUs
                    }
                    bufferInfo.offset = 0
                    bufferInfo.size = sampleSize
                    bufferInfo.presentationTimeUs = safePtsUs
                    bufferInfo.flags = extractor.sampleFlags
                    muxer?.writeSampleData(muxTrack, sampleBuf, bufferInfo)
                    lastWrittenPtsUs = safePtsUs
                    chunkLastUs = maxOf(chunkLastUs, sampleTimeUs)
                    chunkSamples++
                    extractor.advance()
                }

                if (!currentCoroutineContext().isActive) {
                    throw CancellationException("Audio extraction cancelled")
                }

                finishCurrentChunk()
                emitted
            } finally {
                runCatching { muxer?.release() }
                runCatching { chunkFile?.delete() }
            }
        } catch (ce: CancellationException) {
            throw ce
        } catch (t: Throwable) {
            Log.w(TAG, "MP4 audio chunking interrupted: ${t.message}")
            emitted
        }
    }

    private suspend fun extractFromLocalHls(
        context: Context,
        playlistFile: File,
        onChunkReady: suspend (ExtractedAudioChunk) -> Unit
    ): Int {
        val parentDir = playlistFile.parentFile ?: return 0
        val text = runCatching { playlistFile.readText(Charsets.UTF_8) }.getOrNull() ?: return 0
        val segments = parseHlsMediaSegments(playlistUrl = "", playlistText = text)
        if (segments.isEmpty()) return 0
        return extractFromHlsSegments(
            context = context,
            segments = segments,
            readAsset = { ref ->
                val f = resolveSafeLocalHlsFile(parentDir, ref)
                if (f != null) runCatching { f.readBytes() }.getOrNull() else null
            },
            onChunkReady = onChunkReady
        )
    }

    private suspend fun extractFromOnlineHls(
        context: Context,
        playlistUrl: String,
        headers: Map<String, String>,
        onChunkReady: suspend (ExtractedAudioChunk) -> Unit
    ): Int {
        // Always inspect the master/entry playlist first (already cached in SimpleCache) so
        // separate #EXT-X-MEDIA:TYPE=AUDIO renditions are never bypassed by a video-only cached variant.
        var activePlaylistUrl = playlistUrl
        val masterBytes = EpisodePrebufferManager.readAssetBytesFromCacheOrNetwork(
            context = context,
            url = playlistUrl,
            headers = headers,
            maxBytes = 512L * 1024L
        )
        var playlistText = masterBytes?.let { String(it, Charsets.UTF_8) }.orEmpty()
        val audioRenditionUrl = if (playlistText.isNotEmpty()) {
            extractPreferredAudioRenditionUrl(playlistUrl, playlistText)
        } else {
            null
        }
        if (!audioRenditionUrl.isNullOrBlank()) {
            val audioPlaylistBytes = EpisodePrebufferManager.readAssetBytesFromCacheOrNetwork(
                context = context,
                url = audioRenditionUrl,
                headers = headers,
                maxBytes = 512L * 1024L
            )
            if (audioPlaylistBytes != null) {
                activePlaylistUrl = audioRenditionUrl
                playlistText = String(audioPlaylistBytes, Charsets.UTF_8)
            }
        } else {
            val cachedVariant = EpisodePrebufferManager.getCachedHlsVariantUrl(playlistUrl)
            if (!cachedVariant.isNullOrBlank() && cachedVariant != playlistUrl) {
                val cachedBytes = EpisodePrebufferManager.readAssetBytesFromCacheOrNetwork(
                    context = context,
                    url = cachedVariant,
                    headers = headers,
                    maxBytes = 512L * 1024L
                )
                if (cachedBytes != null) {
                    activePlaylistUrl = cachedVariant
                    playlistText = String(cachedBytes, Charsets.UTF_8)
                }
            }
        }
        if (playlistText.isBlank()) return 0
        val masterPlan = EpisodePrebufferManager.parseHlsPrebufferPlan(
            playlistUrl = activePlaylistUrl,
            playlistText = playlistText,
            maxSegments = 1,
            preferLowerBandwidth = true
        )
        if (!masterPlan.variantPlaylistUrl.isNullOrBlank()) {
            val variantBytes = EpisodePrebufferManager.readAssetBytesFromCacheOrNetwork(
                context = context,
                url = masterPlan.variantPlaylistUrl,
                headers = headers,
                maxBytes = 512L * 1024L
            ) ?: return 0
            activePlaylistUrl = masterPlan.variantPlaylistUrl
            playlistText = String(variantBytes, Charsets.UTF_8)
        }
        val segments = parseHlsMediaSegments(playlistUrl = activePlaylistUrl, playlistText = playlistText)
        if (segments.isEmpty()) return 0
        return extractFromHlsSegments(
            context = context,
            segments = segments,
            readAsset = { url ->
                EpisodePrebufferManager.readAssetBytesFromCacheOrNetwork(
                    context = context,
                    url = url,
                    headers = headers
                )
            },
            onChunkReady = onChunkReady
        )
    }

    private suspend fun extractFromHlsSegments(
        context: Context,
        segments: List<HlsMediaSegment>,
        readAsset: suspend (String) -> ByteArray?,
        onChunkReady: suspend (ExtractedAudioChunk) -> Unit
    ): Int {
        val windows = groupSegmentsIntoWindows(
            segments = segments,
            targetWindowMs = TARGET_CHUNK_DURATION_MS,
            firstWindowMs = FIRST_CHUNK_DURATION_MS
        )
        if (windows.isEmpty()) return 0

        val keyCache = java.util.concurrent.ConcurrentHashMap<String, ByteArray>()
        val initMapCache = java.util.concurrent.ConcurrentHashMap<String, ByteArray>()
        val tempDir = File(context.applicationContext.cacheDir, "aura_audio_tmp").apply { mkdirs() }
        var emitted = 0
        var carriedAudioPid = -1
        var carriedAudioStreamType = 0x0F

        for ((windowIdx, window) in windows.withIndex()) {
            if (!currentCoroutineContext().isActive) throw CancellationException("HLS audio extraction cancelled")
            // Fetch unique AES keys for this window once before parallel segment downloads
            for (seg in window) {
                val kUri = seg.keyUri
                if (!kUri.isNullOrBlank() && !keyCache.containsKey(kUri)) {
                    readAsset(kUri)?.let { keyCache[kUri] = it }
                }
            }
            // Fetch all segments in this window concurrently (up to 3 in parallel) while preserving exact order
            val fetchedSegments: List<Pair<HlsMediaSegment, ByteArray?>> = if (window.size <= 1) {
                window.map { seg -> seg to (readAsset(seg.uri) ?: readAsset(seg.uri)) }
            } else {
                val gate = Semaphore(permits = 3)
                coroutineScope {
                    window.map { seg ->
                        async(Dispatchers.IO) {
                            gate.withPermit {
                                if (!currentCoroutineContext().isActive) {
                                    throw CancellationException("HLS audio extraction cancelled")
                                }
                                val bytes = readAsset(seg.uri) ?: if (currentCoroutineContext().isActive) {
                                    readAsset(seg.uri)
                                } else {
                                    null
                                }
                                seg to bytes
                            }
                        }
                    }.awaitAll()
                }
            }

            var firstIncludedStartMs = -1L
            var includedDurationMs = 0L
            val aacOut = ByteArrayOutputStream(256 * 1024)
            var detectedAudioMime = "audio/aac"
            var fmp4FallbackNeeded = false
            // Only keep raw segment payloads in memory if fMP4 fallback is actually required,
            // preventing 15-30 MB of raw MPEG-TS video frames from lingering on the heap.
            var fmp4RawSegments: MutableList<ByteArray>? = null
            var fmp4FirstStartMs = -1L
            var fmp4IncludedDurationMs = 0L
            var subChunkCounter = 0

            suspend fun flushContiguousAacRun() {
                if (fmp4FallbackNeeded || aacOut.size() < 1024) {
                    aacOut.reset()
                    firstIncludedStartMs = -1L
                    includedDurationMs = 0L
                    return
                }
                val effectiveStartMs = if (firstIncludedStartMs >= 0L) firstIncludedStartMs else window.first().startMs
                val effectiveDurationMs = if (includedDurationMs > 0L) {
                    includedDurationMs
                } else {
                    window.sumOf { it.durationMs }.coerceAtLeast(1000L)
                }
                val chunkBytes = aacOut.toByteArray()
                aacOut.reset()
                firstIncludedStartMs = -1L
                includedDurationMs = 0L
                val emittedIdx = if (subChunkCounter == 0) windowIdx else (windows.size + emitted)
                subChunkCounter++
                onChunkReady(
                    ExtractedAudioChunk(
                        index = emittedIdx,
                        totalChunks = maxOf(windows.size, emitted + 1),
                        offsetMs = effectiveStartMs,
                        durationMs = effectiveDurationMs,
                        mimeType = detectedAudioMime,
                        bytes = chunkBytes
                    )
                )
                emitted++
            }

            for ((seg, rawFetched) in fetchedSegments) {
                if (!currentCoroutineContext().isActive) throw CancellationException("HLS audio extraction cancelled")
                var raw = rawFetched
                if (raw == null) {
                    // Missing mid-window segment: flush contiguous audio gathered so far before the gap
                    // so subsequent segments start a fresh chunk anchored at their exact seg.startMs
                    // instead of concatenating across the gap and shifting all later captions early.
                    if (!fmp4FallbackNeeded && aacOut.size() > 0) {
                        flushContiguousAacRun()
                    }
                    continue
                }
                val decrypted = resolveDecryptedHlsSegmentBytes(
                    rawBytes = raw,
                    keyUri = seg.keyUri,
                    keyBytes = seg.keyUri?.let { keyCache[it] },
                    ivHex = seg.keyIvHex,
                    sequenceNumber = seg.sequenceNumber
                )
                if (decrypted == null) {
                    if (!fmp4FallbackNeeded && aacOut.size() > 0) {
                        flushContiguousAacRun()
                    }
                    continue
                }
                raw = decrypted
                if (fmp4FallbackNeeded) {
                    if (fmp4FirstStartMs < 0L) fmp4FirstStartMs = seg.startMs
                    fmp4IncludedDurationMs += seg.durationMs
                    fmp4RawSegments?.add(raw)
                    continue
                }
                if (isMpegTsPacketStream(raw)) {
                    val demuxed = extractAudioFromMpegTs(
                        tsBytes = raw,
                        fallbackAudioPid = carriedAudioPid,
                        fallbackStreamType = carriedAudioStreamType
                    )
                    if (demuxed.audioPid > 0) {
                        carriedAudioPid = demuxed.audioPid
                        carriedAudioStreamType = demuxed.streamType
                    }
                    val alignedAudio = if (demuxed.mimeType == "audio/aac") {
                        trimToFirstAdtsSync(demuxed.bytes)
                    } else {
                        demuxed.bytes
                    }
                    if (alignedAudio.isNotEmpty()) {
                        detectedAudioMime = demuxed.mimeType
                        if (aacOut.size() + alignedAudio.size > MAX_CHUNK_BYTES && aacOut.size() >= 1024) {
                            flushContiguousAacRun()
                        }
                        if (aacOut.size() + alignedAudio.size <= MAX_CHUNK_BYTES) {
                            if (firstIncludedStartMs < 0L) firstIncludedStartMs = seg.startMs
                            includedDurationMs += seg.durationMs
                            aacOut.write(alignedAudio)
                        }
                    } else if (aacOut.size() > 0) {
                        flushContiguousAacRun()
                    }
                } else if (isRawAdtsAac(raw)) {
                    detectedAudioMime = "audio/aac"
                    if (aacOut.size() + raw.size > MAX_CHUNK_BYTES && aacOut.size() >= 1024) {
                        flushContiguousAacRun()
                    }
                    if (aacOut.size() + raw.size <= MAX_CHUNK_BYTES) {
                        if (firstIncludedStartMs < 0L) firstIncludedStartMs = seg.startMs
                        includedDurationMs += seg.durationMs
                        aacOut.write(raw)
                    }
                } else if (aacOut.size() == 0) {
                    // Non-TS / non-ADTS stream (fMP4 HLS): collect raw segments for MP4 audio remux
                    fmp4FallbackNeeded = true
                    fmp4FirstStartMs = seg.startMs
                    fmp4IncludedDurationMs = seg.durationMs
                    fmp4RawSegments = ArrayList<ByteArray>(fetchedSegments.size).apply { add(raw) }
                }
            }

            if (!fmp4FallbackNeeded) {
                if (aacOut.size() >= 1024) {
                    flushContiguousAacRun()
                }
                continue
            }

            // fMP4 HLS segments: reuse already-downloaded & decrypted segments instead of re-fetching
            val rawForFmp4 = fmp4RawSegments ?: continue
            val windowStartMs = if (fmp4FirstStartMs >= 0L) fmp4FirstStartMs else window.first().startMs
            val windowDurationMs = if (fmp4IncludedDurationMs > 0L) {
                fmp4IncludedDurationMs.coerceAtLeast(1000L)
            } else {
                window.sumOf { it.durationMs }.coerceAtLeast(1000L)
            }
            val tempMp4 = File(tempDir, "hls_win_${System.nanoTime()}_$windowIdx.mp4")
            try {
                tempMp4.outputStream().buffered(64 * 1024).use { fos ->
                    val initUri = window.firstNotNullOfOrNull { it.initMapUri }
                    if (!initUri.isNullOrBlank()) {
                        val initBytes = initMapCache[initUri]
                            ?: (readAsset(initUri) ?: ByteArray(0)).also { initMapCache[initUri] = it }
                        if (initBytes.isNotEmpty()) fos.write(initBytes)
                    }
                    for (raw in rawForFmp4) {
                        fos.write(raw)
                    }
                }
                if (tempMp4.exists() && tempMp4.length() > 1024L) {
                    val m4aBytes = muxSingleAudioTrackToBytes(tempDir, tempMp4)
                    if (m4aBytes != null && m4aBytes.size in 512..MAX_CHUNK_BYTES) {
                        onChunkReady(
                            ExtractedAudioChunk(
                                index = windowIdx,
                                totalChunks = windows.size,
                                offsetMs = windowStartMs,
                                durationMs = windowDurationMs,
                                mimeType = "audio/mp4",
                                bytes = m4aBytes
                            )
                        )
                        emitted++
                    }
                }
            } finally {
                runCatching { tempMp4.delete() }
            }
        }
        return emitted
    }

    private fun muxSingleAudioTrackToBytes(tempDir: File, mp4File: File): ByteArray? {
        val extractor = MediaExtractor()
        val outFile = File(tempDir, "fmp4_audio_${System.nanoTime()}.m4a")
        var muxer: MediaMuxer? = null
        return try {
            extractor.setDataSource(mp4File.absolutePath)
            var audioIdx = -1
            var audioFmt: MediaFormat? = null
            for (i in 0 until extractor.trackCount) {
                val fmt = extractor.getTrackFormat(i)
                if (fmt.getString(MediaFormat.KEY_MIME).orEmpty().startsWith("audio/", ignoreCase = true)) {
                    audioIdx = i
                    audioFmt = fmt
                    break
                }
            }
            if (audioIdx < 0 || audioFmt == null) return null
            extractor.selectTrack(audioIdx)
            muxer = MediaMuxer(outFile.absolutePath, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
            val trackId = muxer.addTrack(audioFmt)
            muxer.start()
            var buf = ByteBuffer.allocate(512 * 1024)
            val info = MediaCodec.BufferInfo()
            var baseUs = -1L
            var lastPtsUs = -1L
            var samples = 0
            while (true) {
                buf.clear()
                val size = try {
                    extractor.readSampleData(buf, 0)
                } catch (_: IllegalArgumentException) {
                    if (buf.capacity() < 2 * 1024 * 1024) {
                        buf = ByteBuffer.allocate((buf.capacity() * 2).coerceAtMost(2 * 1024 * 1024))
                        runCatching { extractor.readSampleData(buf, 0) }.getOrDefault(-1)
                    } else {
                        -1
                    }
                }
                if (size < 0) break
                val pts = extractor.sampleTime
                if (pts < 0L) {
                    extractor.advance()
                    continue
                }
                if (baseUs < 0L) baseUs = pts
                val relPts = (pts - baseUs).coerceAtLeast(0L)
                val safePts = if (lastPtsUs >= 0L && relPts <= lastPtsUs) lastPtsUs + 1L else relPts
                info.offset = 0
                info.size = size
                info.presentationTimeUs = safePts
                info.flags = extractor.sampleFlags
                muxer.writeSampleData(trackId, buf, info)
                lastPtsUs = safePts
                samples++
                extractor.advance()
            }
            if (samples > 0) muxer.stop()
            muxer.release()
            muxer = null
            if (samples > 0 && outFile.exists() && outFile.length() > 512L) outFile.readBytes() else null
        } catch (_: Throwable) {
            null
        } finally {
            runCatching { muxer?.release() }
            runCatching { extractor.release() }
            runCatching { outFile.delete() }
        }
    }

    /**
     * Extracts the best separate audio-only HLS rendition URI from #EXT-X-MEDIA:TYPE=AUDIO
     * tags in a master playlist (preferring DEFAULT=YES, then AUTOSELECT=YES, then first URI).
     */
    internal fun extractPreferredAudioRenditionUrl(
        playlistUrl: String,
        playlistText: String
    ): String? {
        if (!playlistText.contains("#EXT-X-MEDIA", ignoreCase = true)) return null
        var bestUrl: String? = null
        var bestScore = -1
        for (rawLine in playlistText.lineSequence()) {
            val line = rawLine.trim()
            if (!line.startsWith("#EXT-X-MEDIA", ignoreCase = true)) continue
            if (!line.contains("TYPE=AUDIO", ignoreCase = true)) continue
            val match = URI_ATTR_REGEX.find(line) ?: continue
            val ref = match.groupValues.drop(1).firstOrNull { it.isNotBlank() } ?: continue
            val resolved = if (playlistUrl.isBlank()) ref.trim() else EpisodePrebufferManager.resolveUrl(playlistUrl, ref)
            if (resolved.isBlank()) continue
            val score = when {
                line.contains("DEFAULT=YES", ignoreCase = true) -> 2
                line.contains("AUTOSELECT=YES", ignoreCase = true) -> 1
                else -> 0
            }
            if (score > bestScore) {
                bestScore = score
                bestUrl = resolved
            }
        }
        return bestUrl
    }

    internal fun parseHlsMediaSegments(
        playlistUrl: String,
        playlistText: String
    ): List<HlsMediaSegment> {
        if (!playlistText.contains("#EXTM3U")) return emptyList()
        val segments = mutableListOf<HlsMediaSegment>()
        var seq = 0L
        var elapsedMs = 0L
        var pendingDurationMs = 4_000L
        var currentKeyUri: String? = null
        var currentKeyIvHex: String? = null
        var currentInitMapUri: String? = null

        fun resolveRef(ref: String): String =
            if (playlistUrl.isBlank()) ref.trim() else EpisodePrebufferManager.resolveUrl(playlistUrl, ref)

        fun extractAttrUri(line: String): String? {
            val m = URI_ATTR_REGEX.find(line) ?: return null
            return m.groupValues.drop(1).firstOrNull { it.isNotBlank() }
        }

        for (rawLine in playlistText.lineSequence()) {
            val line = rawLine.trim()
            if (line.isEmpty()) continue
            when {
                line.startsWith("#EXT-X-MEDIA-SEQUENCE", ignoreCase = true) -> {
                    seq = MEDIA_SEQ_REGEX.find(line)?.groupValues?.getOrNull(1)?.toLongOrNull() ?: seq
                }
                line.startsWith("#EXT-X-KEY", ignoreCase = true) -> {
                    if (line.contains("METHOD=NONE", ignoreCase = true)) {
                        currentKeyUri = null
                        currentKeyIvHex = null
                    } else if (line.contains("METHOD=AES-128", ignoreCase = true)) {
                        val ref = extractAttrUri(line)
                        currentKeyUri = ref?.let { resolveRef(it) }
                        currentKeyIvHex = IV_ATTR_REGEX.find(line)?.groupValues?.getOrNull(1)
                    }
                }
                line.startsWith("#EXT-X-MAP", ignoreCase = true) -> {
                    val ref = extractAttrUri(line)
                    currentInitMapUri = ref?.let { resolveRef(it) }
                }
                line.startsWith("#EXTINF", ignoreCase = true) -> {
                    val sec = EXTINF_REGEX.find(line)?.groupValues?.getOrNull(1)?.toDoubleOrNull() ?: 4.0
                    pendingDurationMs = (sec * 1000.0).toLong().coerceIn(200L, 60_000L)
                }
                !line.startsWith("#") -> {
                    if (elapsedMs >= MAX_EPISODE_DURATION_MS) break
                    val uri = resolveRef(line)
                    if (uri.isNotBlank()) {
                        segments.add(
                            HlsMediaSegment(
                                uri = uri,
                                startMs = elapsedMs,
                                durationMs = pendingDurationMs,
                                sequenceNumber = seq,
                                keyUri = currentKeyUri,
                                keyIvHex = currentKeyIvHex,
                                initMapUri = currentInitMapUri
                            )
                        )
                        elapsedMs += pendingDurationMs
                        seq++
                    }
                }
            }
        }
        return segments
    }

    internal fun groupSegmentsIntoWindows(
        segments: List<HlsMediaSegment>,
        targetWindowMs: Long = TARGET_CHUNK_DURATION_MS,
        firstWindowMs: Long = targetWindowMs
    ): List<List<HlsMediaSegment>> {
        if (segments.isEmpty()) return emptyList()
        val result = mutableListOf<List<HlsMediaSegment>>()
        var current = mutableListOf<HlsMediaSegment>()
        var currentMs = 0L
        for (seg in segments) {
            val activeLimitMs = if (result.isEmpty()) firstWindowMs else targetWindowMs
            if (current.isNotEmpty() && currentMs + seg.durationMs > activeLimitMs && currentMs >= activeLimitMs / 2L) {
                result.add(current)
                current = mutableListOf()
                currentMs = 0L
            }
            current.add(seg)
            currentMs += seg.durationMs
        }
        if (current.isNotEmpty()) result.add(current)
        return result
    }

    internal data class DemuxedAudio(
        val mimeType: String,
        val bytes: ByteArray,
        val audioPid: Int = -1,
        val streamType: Int = 0x0F
    )

    internal fun isMpegTsPacketStream(data: ByteArray): Boolean {
        if (data.size < 376) return false
        return (data[0].toInt() and 0xFF) == 0x47 && (data[188].toInt() and 0xFF) == 0x47
    }

    internal fun isRawAdtsAac(data: ByteArray): Boolean {
        return isValidAdtsHeaderAt(data, 0)
    }

    private fun isValidAdtsHeaderAt(data: ByteArray, offset: Int): Boolean {
        if (offset < 0 || offset + 7 > data.size) return false
        val b0 = data[offset].toInt() and 0xFF
        val b1 = data[offset + 1].toInt() and 0xFF
        // Syncword 0xFFF and MPEG layer bits MUST be 00 ((b1 & 0xF6) == 0xF0)
        if (b0 != 0xFF || (b1 and 0xF6) != 0xF0) return false
        val sampleRateIdx = (data[offset + 2].toInt() ushr 2) and 0x0F
        if (sampleRateIdx == 15) return false // 15 is forbidden in ADTS spec
        val frameLen = ((data[offset + 3].toInt() and 0x03) shl 11) or
            ((data[offset + 4].toInt() and 0xFF) shl 3) or
            ((data[offset + 5].toInt() ushr 5) and 0x07)
        return frameLen in 7..8192
    }

    /**
     * Aligns a demuxed ADTS AAC payload onto the first valid 0xFFF frame header (verifying layer==00,
     * valid frame length, and chained next-frame syncword when present) so audio decoders never
     * false-lock on random compressed bytes or mis-time a partial frame across MPEG-TS boundaries.
     */
    internal fun trimToFirstAdtsSync(data: ByteArray): ByteArray {
        if (data.size < 7) return data
        val limit = minOf(data.size - 7, 2048)
        var firstLooseMatch = -1
        for (i in 0..limit) {
            if (!isValidAdtsHeaderAt(data, i)) continue
            if (firstLooseMatch < 0) firstLooseMatch = i
            val frameLen = ((data[i + 3].toInt() and 0x03) shl 11) or
                ((data[i + 4].toInt() and 0xFF) shl 3) or
                ((data[i + 5].toInt() ushr 5) and 0x07)
            val nextIdx = i + frameLen
            if (nextIdx == data.size || (nextIdx + 7 <= data.size && isValidAdtsHeaderAt(data, nextIdx))) {
                return if (i == 0) data else data.copyOfRange(i, data.size)
            }
        }
        return if (firstLooseMatch > 0) data.copyOfRange(firstLooseMatch, data.size) else data
    }

    /**
     * Pure-Kotlin MPEG-TS (188-byte packet) audio PES extractor supporting ADTS AAC (0x0F),
     * LATM AAC (0x11), and MPEG audio (0x03/0x04). Parses PAT -> PMT -> Audio PID PES payload
     * cleanly, and reuses [fallbackAudioPid] when subsequent HLS segments omit PAT/PMT tables.
     */
    internal fun extractAudioFromMpegTs(
        tsBytes: ByteArray,
        fallbackAudioPid: Int = -1,
        fallbackStreamType: Int = 0x0F
    ): DemuxedAudio {
        if (!isMpegTsPacketStream(tsBytes)) {
            return DemuxedAudio("audio/aac", ByteArray(0), fallbackAudioPid, fallbackStreamType)
        }
        var pmtPid = -1
        var audioPid = fallbackAudioPid
        var audioStreamType = fallbackStreamType
        var discoveredFromPmt = false
        val out = ByteArrayOutputStream(tsBytes.size / 4)

        var pos = 0
        while (pos + 188 <= tsBytes.size) {
            if ((tsBytes[pos].toInt() and 0xFF) != 0x47) {
                // Resync to next 0x47 byte
                pos++
                continue
            }
            val b1 = tsBytes[pos + 1].toInt() and 0xFF
            val b2 = tsBytes[pos + 2].toInt() and 0xFF
            val b3 = tsBytes[pos + 3].toInt() and 0xFF
            val pusi = (b1 and 0x40) != 0
            val pid = ((b1 and 0x1F) shl 8) or b2
            val hasAdaptation = (b3 and 0x20) != 0
            val hasPayload = (b3 and 0x10) != 0

            if (hasPayload) {
                var payloadOffset = pos + 4
                if (hasAdaptation && payloadOffset < pos + 188) {
                    val adaptLen = tsBytes[payloadOffset].toInt() and 0xFF
                    payloadOffset += 1 + adaptLen
                }
                val packetEnd = pos + 188
                if (payloadOffset < packetEnd) {
                    when {
                        pid == 0x0000 && pmtPid < 0 -> {
                            pmtPid = parsePatForPmtPid(tsBytes, payloadOffset, packetEnd, pusi)
                        }
                        pid == pmtPid && pmtPid > 0 && !discoveredFromPmt -> {
                            val parsed = parsePmtForAudioPid(tsBytes, payloadOffset, packetEnd, pusi)
                            if (parsed != null) {
                                audioPid = parsed.first
                                audioStreamType = parsed.second
                                discoveredFromPmt = true
                            }
                        }
                        pid == audioPid && audioPid > 0 -> {
                            var audioStart = payloadOffset
                            if (pusi &&
                                audioStart + 9 <= packetEnd &&
                                (tsBytes[audioStart].toInt() and 0xFF) == 0x00 &&
                                (tsBytes[audioStart + 1].toInt() and 0xFF) == 0x00 &&
                                (tsBytes[audioStart + 2].toInt() and 0xFF) == 0x01
                            ) {
                                val pesHeaderLen = tsBytes[audioStart + 8].toInt() and 0xFF
                                audioStart += 9 + pesHeaderLen
                            }
                            if (audioStart < packetEnd) {
                                out.write(tsBytes, audioStart, packetEnd - audioStart)
                            }
                        }
                    }
                }
            }
            pos += 188
        }

        val mime = if (audioStreamType == 0x03 || audioStreamType == 0x04) "audio/mpeg" else "audio/aac"
        return DemuxedAudio(mime, out.toByteArray(), audioPid, audioStreamType)
    }

    private fun parsePatForPmtPid(buf: ByteArray, start: Int, end: Int, pusi: Boolean): Int {
        var idx = start
        if (pusi && idx < end) {
            val pointer = buf[idx].toInt() and 0xFF
            idx += 1 + pointer
        }
        if (idx + 8 > end) return -1
        if ((buf[idx].toInt() and 0xFF) != 0x00) return -1
        val sectionLen = ((buf[idx + 1].toInt() and 0x0F) shl 8) or (buf[idx + 2].toInt() and 0xFF)
        val sectionEnd = minOf(end, idx + 3 + sectionLen - 4)
        var cursor = idx + 8
        while (cursor + 4 <= sectionEnd) {
            val progNum = ((buf[cursor].toInt() and 0xFF) shl 8) or (buf[cursor + 1].toInt() and 0xFF)
            val pid = ((buf[cursor + 2].toInt() and 0x1F) shl 8) or (buf[cursor + 3].toInt() and 0xFF)
            if (progNum != 0 && pid > 0) return pid
            cursor += 4
        }
        return -1
    }

    private fun parsePmtForAudioPid(buf: ByteArray, start: Int, end: Int, pusi: Boolean): Pair<Int, Int>? {
        var idx = start
        if (pusi && idx < end) {
            val pointer = buf[idx].toInt() and 0xFF
            idx += 1 + pointer
        }
        if (idx + 12 > end) return null
        if ((buf[idx].toInt() and 0xFF) != 0x02) return null
        val sectionLen = ((buf[idx + 1].toInt() and 0x0F) shl 8) or (buf[idx + 2].toInt() and 0xFF)
        val progInfoLen = ((buf[idx + 10].toInt() and 0x0F) shl 8) or (buf[idx + 11].toInt() and 0xFF)
        val sectionEnd = minOf(end, idx + 3 + sectionLen - 4)
        var cursor = idx + 12 + progInfoLen
        while (cursor + 5 <= sectionEnd) {
            val streamType = buf[cursor].toInt() and 0xFF
            val esPid = ((buf[cursor + 1].toInt() and 0x1F) shl 8) or (buf[cursor + 2].toInt() and 0xFF)
            val esInfoLen = ((buf[cursor + 3].toInt() and 0x0F) shl 8) or (buf[cursor + 4].toInt() and 0xFF)
            if (streamType == 0x0F || streamType == 0x11 || streamType == 0x03 || streamType == 0x04) {
                return esPid to streamType
            }
            cursor += 5 + esInfoLen
        }
        return null
    }

    internal fun resolveDecryptedHlsSegmentBytes(
        rawBytes: ByteArray,
        keyUri: String?,
        keyBytes: ByteArray?,
        ivHex: String?,
        sequenceNumber: Long
    ): ByteArray? {
        if (keyUri.isNullOrBlank()) return rawBytes
        if (keyBytes == null || keyBytes.size != 16) return null
        return decryptAes128Cbc(rawBytes, keyBytes, ivHex, sequenceNumber)
    }

    internal fun decryptAes128Cbc(
        encrypted: ByteArray,
        key: ByteArray,
        ivHex: String?,
        sequenceNumber: Long
    ): ByteArray? {
        if (key.size != 16 || encrypted.isEmpty()) return null
        val iv = ByteArray(16)
        val cleanHex = ivHex?.trim()?.removePrefix("0x")?.removePrefix("0X").orEmpty()
        val parsedCustomIv = if (cleanHex.isNotEmpty() && cleanHex.length <= 32) {
            runCatching {
                val padded = cleanHex.padStart(32, '0')
                for (i in 0 until 16) {
                    iv[i] = padded.substring(i * 2, i * 2 + 2).toInt(16).toByte()
                }
                true
            }.getOrDefault(false)
        } else {
            false
        }
        if (!parsedCustomIv) {
            iv.fill(0)
            // RFC 8216 default IV: 16-byte big-endian media sequence number
            for (i in 0 until 8) {
                iv[15 - i] = ((sequenceNumber ushr (i * 8)) and 0xFFL).toByte()
            }
        }
        return runCatching {
            val cipher = Cipher.getInstance("AES/CBC/PKCS5Padding")
            cipher.init(Cipher.DECRYPT_MODE, SecretKeySpec(key, "AES"), IvParameterSpec(iv))
            cipher.doFinal(encrypted)
        }.getOrNull()
    }
}
