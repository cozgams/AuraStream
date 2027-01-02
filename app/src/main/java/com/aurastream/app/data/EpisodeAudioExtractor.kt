package com.aurastream.app.data

import android.content.Context
import android.media.AudioFormat
import android.media.MediaCodec
import android.media.MediaCodecList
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
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.Call
import okhttp3.Callback
import okhttp3.Request
import okhttp3.Response
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.Locale
import java.util.concurrent.TimeUnit
import javax.crypto.Cipher
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.SecretKeySpec
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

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
    val initMapUri: String? = null,
    val hasDiscontinuity: Boolean = false,
    val byteRange: Pair<Long, Long>? = null,
    val initMapByteRange: Pair<Long, Long>? = null
)

internal data class Mp4ExtractionResult(
    val emittedCount: Int,
    val completedToEof: Boolean,
    val lastSampleTimeMs: Long,
    val expectedDurationMs: Long
) {
    fun isComplete(): Boolean {
        if (!completedToEof || emittedCount <= 0) return false
        if (expectedDurationMs <= 0L) return true
        // Consider complete if extracted audio reached within 8s of container duration
        // (accounts for trailing silent credits or shorter audio than video track).
        return lastSampleTimeMs >= (expectedDurationMs - 8_000L).coerceAtLeast(0L)
    }
}

internal data class SanitizedAdtsResult(
    val bytes: ByteArray,
    val frameCount: Int,
    val sampleRateHz: Int,
    val channelCount: Int,
    val audioObjectType: Int,
    val durationMs: Long
)

/**
 * Extracts compressed audio tracks in tightly anchored ~20-second chunks (with a fast 12-second
 * opening chunk and 1.5s boundary overlap on MP4) from local or cached MP4 and HLS (.m3u8 / MPEG-TS / fMP4)
 * episodes without re-encoding or native FFmpeg bloat.
 * This App Created by AAA. All rights reserved.
 */
object EpisodeAudioExtractor {

    private const val TAG = "EpisodeAudioExtractor"
    // Serialize background MediaCodec audio decoding so concurrent CC/backfill jobs never stack
    // hardware or software codec instances alongside ExoPlayer's live video/audio decoders.
    private val audioCodecMutex = Mutex()

    /**
     * Masks raw extractor flags so MediaMuxer only ever receives valid sample flags
     * (never BUFFER_FLAG_CODEC_CONFIG or BUFFER_FLAG_END_OF_STREAM).
     */
    @android.annotation.SuppressLint("InlinedApi")
    internal fun sanitizeMuxerSampleFlags(rawFlags: Int): Int {
        return rawFlags and (MediaCodec.BUFFER_FLAG_KEY_FRAME or MediaCodec.BUFFER_FLAG_PARTIAL_FRAME)
    }

    /**
     * Returns true only for non-empty, non-codec-config media samples safe to write to MediaMuxer.
     */
    internal fun shouldWriteMuxerSample(sampleSize: Int, rawFlags: Int): Boolean {
        return sampleSize > 0 && (rawFlags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG) == 0
    }

    /**
     * Orders audio decoder candidates so deterministic software decoders (`c2.android.*`, `omx.google.*`)
     * run FIRST for background Voice CC transcoding, avoiding contention with ExoPlayer's hardware
     * codec budget and preventing `MediaCodec: Released by resource manager` evictions.
     */
    internal fun orderAudioDecoderCandidates(discoveredNames: List<String>): List<String?> {
        val sorted = discoveredNames
            .filter { it.isNotBlank() }
            .distinct()
            .sortedBy { name ->
                val lower = name.lowercase(Locale.ROOT)
                when {
                    lower.startsWith("c2.android.") -> 0
                    lower.startsWith("omx.google.") -> 1
                    else -> 2
                }
            }
        return sorted + listOf<String?>(null)
    }

    /**
     * Lazy-start MediaMuxer wrapper that buffers the first valid sample and NEVER instantiates or
     * starts `MediaMuxer` until at least 2 valid samples are ready to write. Strictly tracks
     * started/stopped state so Android's native `MPEG4Writer` never logs
     * `Stop() called but track is not started or stopped` on empty or 1-sample EOF tails.
     */
    private class SafeAudioMuxer(
        val outputFile: File,
        private val trackFormat: MediaFormat
    ) {
        private class PendingSample(
            val bytes: ByteArray,
            val ptsUs: Long,
            val flags: Int
        )

        private var muxer: MediaMuxer? = null
        private var trackIndex: Int = -1
        private var started: Boolean = false
        private var stopped: Boolean = false
        private var pendingFirstSample: PendingSample? = null
        var writtenSamples: Int = 0
            private set
        var startFailed: Boolean = false
            private set
        var startFailure: Throwable? = null
            private set

        fun writeSample(data: ByteBuffer, size: Int, ptsUs: Long, rawFlags: Int, bufferInfo: MediaCodec.BufferInfo): Boolean {
            if (!shouldWriteMuxerSample(size, rawFlags) || startFailed || stopped) return false
            val safePts = ptsUs.coerceAtLeast(0L)
            val cleanFlags = sanitizeMuxerSampleFlags(rawFlags)

            // Hold sample #1 in memory until sample #2 arrives so 0/1-frame EOF tails never start MPEG4Writer.
            if (!started && pendingFirstSample == null) {
                val dup = data.duplicate()
                if (dup.remaining() < size) return false
                val copy = ByteArray(size)
                dup.get(copy, 0, size)
                pendingFirstSample = PendingSample(copy, safePts, cleanFlags)
                return true
            }

            if (!started) {
                val first = pendingFirstSample
                pendingFirstSample = null
                var created: MediaMuxer? = null
                try {
                    created = MediaMuxer(outputFile.absolutePath, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
                    val id = created.addTrack(trackFormat)
                    created.start()
                    muxer = created
                    trackIndex = id
                    started = true
                } catch (t: Throwable) {
                    startFailed = true
                    startFailure = t
                    runCatching { created?.release() }
                    runCatching { outputFile.delete() }
                    return false
                }
                if (first != null) {
                    bufferInfo.offset = 0
                    bufferInfo.size = first.bytes.size
                    bufferInfo.presentationTimeUs = first.ptsUs
                    bufferInfo.flags = first.flags
                    runCatching {
                        muxer?.writeSampleData(trackIndex, ByteBuffer.wrap(first.bytes), bufferInfo)
                        writtenSamples++
                    }
                }
            }
            val active = muxer ?: return false
            if (stopped || trackIndex < 0) return false
            val slice = data.slice()
            if (slice.capacity() < size) return false
            bufferInfo.offset = 0
            bufferInfo.size = size
            bufferInfo.presentationTimeUs = safePts
            bufferInfo.flags = cleanFlags
            return runCatching {
                active.writeSampleData(trackIndex, slice, bufferInfo)
                writtenSamples++
                true
            }.getOrDefault(false)
        }

        fun finish(): Boolean {
            pendingFirstSample = null
            val active = muxer ?: return false
            muxer = null
            var stopOk = false
            if (started && !stopped && writtenSamples > 0) {
                stopped = true
                stopOk = runCatching { active.stop() }.isSuccess
            }
            runCatching { active.release() }
            return stopOk && writtenSamples > 0
        }

        fun abortAndRelease() {
            pendingFirstSample = null
            val active = muxer ?: return
            muxer = null
            if (started && !stopped && writtenSamples > 0) {
                stopped = true
                runCatching { active.stop() }
            }
            runCatching { active.release() }
        }
    }
    internal const val FIRST_CHUNK_DURATION_MS = 12_000L
    internal const val TARGET_CHUNK_DURATION_MS = 20_000L
    internal const val SINGLE_PASS_MAX_DURATION_MS = 75_000L // Single pass for <=75s clips; longer clips use 12s+20s parallel chunks for lip-sync accuracy
    internal const val LONG_EPISODE_CHUNK_DURATION_MS = TARGET_CHUNK_DURATION_MS
    internal const val CHUNK_OVERLAP_MS = 1_500L
    private const val MAX_CHUNK_BYTES = 12 * 1024 * 1024 // Well below Gemini 20 MB inline limit
    private const val MAX_EPISODE_DURATION_MS = 20L * 60L * 1000L // Safety ceiling (20 min)

    // Test hook allowing multi-chunk pipeline tests to exercise chunked extraction deterministically.
    internal var testMaxSinglePassDurationMsOverride: Long? = null

    private val EXTINF_REGEX = Regex("""#EXTINF:\s*([0-9]+(?:\.[0-9]+)?)""", RegexOption.IGNORE_CASE)
    private val MEDIA_SEQ_REGEX = Regex("""#EXT-X-MEDIA-SEQUENCE:\s*(\d+)""", RegexOption.IGNORE_CASE)
    private val URI_ATTR_REGEX = Regex("""URI=(?:"([^"]+)"|'([^']+)'|([^,\s]+))""", RegexOption.IGNORE_CASE)
    private val IV_ATTR_REGEX = Regex("""IV=(?:0x)?([0-9a-fA-F]+)""", RegexOption.IGNORE_CASE)
    private val ADTS_SAMPLE_RATES = intArrayOf(
        96000, 88200, 64000, 48000, 44100, 32000, 24000, 22050, 16000, 12000, 11025, 8000, 7350
    )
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

    /**
     * Computes the true 0ms playback timeline origin matching ExoPlayer:
     * when a video track is present, ExoPlayer aligns timeline 0 to the earliest track sample
     * (`min(audioFirstPts, videoFirstPts)`), eliminating constant 0.5s-9s container edit/remux
     * offsets while preserving genuine audio-after-video intro silence.
     */
    internal fun resolveContainerBasePtsUs(
        audioFirstPtsUs: Long,
        videoFirstPtsUs: Long
    ): Long {
        if (videoFirstPtsUs >= 0L && audioFirstPtsUs >= 0L) {
            return minOf(audioFirstPtsUs, videoFirstPtsUs)
        }
        return normalizeContainerBasePtsUs(audioFirstPtsUs)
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
        onExtractionIncomplete: ((reason: String, droppedChunkIndex: Int?) -> Unit)? = null,
        onChunkReady: suspend (ExtractedAudioChunk) -> Unit
    ): Int = withContext(Dispatchers.IO) {
        val cleanUrl = mediaUrl.trim()
        if (cleanUrl.isBlank()) return@withContext 0

        if (cleanUrl.startsWith("file://")) {
            val localFile = AuraRepository.resolveLocalFile(cleanUrl) ?: File(cleanUrl.removePrefix("file://"))
            if (!localFile.exists() || !localFile.isFile) return@withContext 0
            return@withContext if (localFile.name.endsWith(".m3u8", ignoreCase = true)) {
                extractFromLocalHls(context, localFile, onExtractionIncomplete, onChunkReady)
            } else {
                extractFromLocalMp4File(context, localFile, onExtractionIncomplete, onChunkReady)
            }
        }

        if (EpisodePrebufferManager.isHlsUrl(cleanUrl)) {
            extractFromOnlineHls(context, cleanUrl, headers, onExtractionIncomplete, onChunkReady)
        } else {
            extractFromOnlineMp4(context, cleanUrl, headers, onExtractionIncomplete, onChunkReady)
        }
    }

    private suspend fun extractFromOnlineMp4(
        context: Context,
        streamUrl: String,
        headers: Map<String, String>,
        onExtractionIncomplete: ((String, Int?) -> Unit)? = null,
        onChunkReady: suspend (ExtractedAudioChunk) -> Unit
    ): Int {
        // Fast path 1: if the episode is not already fully cached in SimpleCache, stream audio
        // directly via HTTP Range requests so chunk 0 (12s) emits immediately without waiting for
        // a 30-160 MB full MP4 download to finish.
        var skipContiguousFromStream = 0
        var streamEmittedTotal = 0
        val emittedFromStreamIndices = HashSet<Int>()
        val deferredStreamDrops = mutableListOf<Pair<String, Int?>>()
        if (!EpisodePrebufferManager.isEpisodeFullyCached(context, streamUrl)) {
            val streamResult = extractFromRemoteMp4Stream(
                context = context,
                streamUrl = streamUrl,
                headers = headers,
                onExtractionIncomplete = { msg, idx -> deferredStreamDrops.add(msg to idx) },
                onChunkReady = { chunk ->
                    emittedFromStreamIndices.add(chunk.index)
                    onChunkReady(chunk)
                }
            )
            while (skipContiguousFromStream in emittedFromStreamIndices) {
                skipContiguousFromStream++
            }
            streamEmittedTotal = streamResult.emittedCount
            if (streamResult.isComplete()) {
                for ((msg, idx) in deferredStreamDrops) {
                    onExtractionIncomplete?.invoke(msg, idx)
                }
                return streamEmittedTotal
            }
            if (streamEmittedTotal > 0) {
                Log.w(
                    TAG,
                    "Direct HTTP MP4 stream stopped early after $streamEmittedTotal chunk(s) " +
                        "(contiguous=$skipContiguousFromStream, ${streamResult.lastSampleTimeMs}ms / " +
                        "${streamResult.expectedDurationMs}ms); resuming remaining chunks from cached/local copy"
                )
            }
        }

        // Fast path 2 / fallback: read from SimpleCache (instant when cached) or copy to temp file,
        // skipping only contiguous chunks already emitted cleanly during Fast Path 1 so zero captions
        // are lost (even after a dropped chunk) or duplicated.
        val tempDir = File(context.applicationContext.cacheDir, AUDIO_TMP_DIR_NAME).apply { mkdirs() }
        val tempVideo = File(tempDir, "ep_${System.nanoTime()}.mp4")
        try {
            val copied = EpisodePrebufferManager.copyStreamFromCacheOrNetworkToFile(
                context = context,
                url = streamUrl,
                headers = headers,
                destFile = tempVideo
            )
            if (!copied || !tempVideo.exists() || tempVideo.length() < 4096L) {
                for ((msg, idx) in deferredStreamDrops) {
                    onExtractionIncomplete?.invoke(msg, idx)
                }
                if (streamEmittedTotal > 0) {
                    onExtractionIncomplete?.invoke(
                        "Online MP4 stream interrupted after $streamEmittedTotal chunk(s)",
                        streamEmittedTotal
                    )
                }
                return streamEmittedTotal
            }
            val recoveredLocalIndices = HashSet<Int>()
            val localResult = extractFromLocalMp4FileDetailed(
                context = context,
                mp4File = tempVideo,
                skipBeforeChunkIndex = skipContiguousFromStream,
                onExtractionIncomplete = onExtractionIncomplete,
                onChunkReady = { chunk ->
                    if (emittedFromStreamIndices.add(chunk.index)) {
                        recoveredLocalIndices.add(chunk.index)
                        onChunkReady(chunk)
                    }
                }
            )
            for ((msg, idx) in deferredStreamDrops) {
                if (idx == null || idx !in recoveredLocalIndices) {
                    onExtractionIncomplete?.invoke(msg, idx)
                }
            }
            val totalEmitted = streamEmittedTotal + recoveredLocalIndices.size
            if (totalEmitted > 0 && !localResult.isComplete()) {
                onExtractionIncomplete?.invoke(
                    "MP4 audio extraction ended early (${localResult.lastSampleTimeMs}ms / ${localResult.expectedDurationMs}ms)",
                    totalEmitted
                )
            }
            return totalEmitted
        } finally {
            runCatching { tempVideo.delete() }
        }
    }

    internal suspend fun probeRemoteMp4SupportsRange(
        streamUrl: String,
        headers: Map<String, String> = emptyMap(),
        timeoutMs: Long = 5_000L
    ): Boolean {
        if (AuraApiClient.offlineOnlyMode) return false
        val cleanUrl = streamUrl.trim()
        if (!cleanUrl.startsWith("http://", ignoreCase = true) &&
            !cleanUrl.startsWith("https://", ignoreCase = true)
        ) {
            return false
        }
        return withTimeoutOrNull(timeoutMs) {
            val probeClient = AuraApiClient.mediaStreamingHttpClient()
                .newBuilder()
                .connectTimeout(timeoutMs, TimeUnit.MILLISECONDS)
                .readTimeout(timeoutMs, TimeUnit.MILLISECONDS)
                .callTimeout(timeoutMs, TimeUnit.MILLISECONDS)
                .build()
            val reqBuilder = Request.Builder()
                .url(cleanUrl)
                .get()
            headers.forEach { (k, v) ->
                if (!k.equals("Range", ignoreCase = true)) {
                    reqBuilder.header(k, v)
                }
            }
            reqBuilder.header("Range", "bytes=0-15")
            val call = probeClient.newCall(reqBuilder.build())
            try {
                val response = suspendCancellableCoroutine<Response> { cont ->
                    cont.invokeOnCancellation { call.cancel() }
                    call.enqueue(object : Callback {
                        override fun onFailure(call: Call, e: IOException) {
                            if (cont.isActive) cont.resumeWithException(e)
                        }

                        override fun onResponse(call: Call, response: Response) {
                            if (cont.isActive) {
                                cont.resume(response) { _, value, _ ->
                                    runCatching { value.close() }
                                }
                            } else {
                                runCatching { response.close() }
                            }
                        }
                    })
                }
                response.use { resp ->
                    val contentType = resp.header("Content-Type").orEmpty().lowercase(Locale.ROOT)
                    if (contentType.startsWith("text/") ||
                        contentType.contains("html") ||
                        contentType.contains("json") ||
                        contentType.contains("xml")
                    ) {
                        return@use false
                    }
                    when (resp.code) {
                        206 -> true
                        200 -> resp.header("Accept-Ranges")?.contains("bytes", ignoreCase = true) == true
                        else -> false
                    }
                }
            } catch (ce: CancellationException) {
                call.cancel()
                throw ce
            } catch (_: Throwable) {
                call.cancel()
                false
            }
        } ?: false
    }

    private suspend fun extractFromRemoteMp4Stream(
        context: Context,
        streamUrl: String,
        headers: Map<String, String>,
        onExtractionIncomplete: ((String, Int?) -> Unit)? = null,
        onChunkReady: suspend (ExtractedAudioChunk) -> Unit
    ): Mp4ExtractionResult = withContext(Dispatchers.IO) {
        // MediaExtractor.setDataSource is a blocking JNI call that coroutine timeouts cannot interrupt.
        // Fast-probe with a cancellable OkHttp Range request first so stalled or non-range servers
        // bail out cleanly within seconds and fall back to the cancellable SimpleCache/copy path.
        if (!probeRemoteMp4SupportsRange(streamUrl, headers)) {
            Log.d(TAG, "Direct HTTP range MP4 preflight declined, falling back to cached copy")
            return@withContext Mp4ExtractionResult(
                emittedCount = 0,
                completedToEof = false,
                lastSampleTimeMs = 0L,
                expectedDurationMs = 0L
            )
        }
        val extractor = MediaExtractor()
        try {
            val opened = withTimeoutOrNull(12_000L) {
                extractor.setDataSource(streamUrl, headers)
                true
            } ?: false
            if (!opened) {
                Log.d(TAG, "Direct HTTP range MP4 audio stream timed out, falling back to cached copy")
                return@withContext Mp4ExtractionResult(0, completedToEof = false, lastSampleTimeMs = 0L, expectedDurationMs = 0L)
            }
            extractFromConfiguredMediaExtractor(
                context = context,
                extractor = extractor,
                skipBeforeChunkIndex = 0,
                onExtractionIncomplete = onExtractionIncomplete,
                onChunkReady = onChunkReady
            )
        } catch (ce: CancellationException) {
            throw ce
        } catch (t: Throwable) {
            Log.d(TAG, "Direct HTTP range MP4 audio stream unavailable, falling back to cached copy: ${t.message}")
            Mp4ExtractionResult(0, completedToEof = false, lastSampleTimeMs = 0L, expectedDurationMs = 0L)
        } finally {
            runCatching { extractor.release() }
        }
    }

    /**
     * Splits an MP4/M4A file's compressed audio track directly into a fast 12-second opening chunk
     * followed by tightly anchored 20-second standalone .m4a chunks with 1.5s boundary overlap
     * (no re-encoding, exact video-aligned PTS sync).
     */
    internal suspend fun extractFromLocalMp4File(
        context: Context,
        mp4File: File,
        onExtractionIncomplete: ((String, Int?) -> Unit)? = null,
        onChunkReady: suspend (ExtractedAudioChunk) -> Unit
    ): Int {
        val result = extractFromLocalMp4FileDetailed(
            context = context,
            mp4File = mp4File,
            skipBeforeChunkIndex = 0,
            onExtractionIncomplete = onExtractionIncomplete,
            onChunkReady = onChunkReady
        )
        if (result.emittedCount > 0 && !result.isComplete()) {
            onExtractionIncomplete?.invoke(
                "Local MP4 audio extraction stopped early (${result.lastSampleTimeMs}ms / ${result.expectedDurationMs}ms)",
                result.emittedCount
            )
        }
        return result.emittedCount
    }

    private suspend fun extractFromLocalMp4FileDetailed(
        context: Context,
        mp4File: File,
        skipBeforeChunkIndex: Int,
        onExtractionIncomplete: ((String, Int?) -> Unit)? = null,
        onChunkReady: suspend (ExtractedAudioChunk) -> Unit
    ): Mp4ExtractionResult = withContext(Dispatchers.IO) {
        val extractor = MediaExtractor()
        try {
            extractor.setDataSource(mp4File.absolutePath)
            extractFromConfiguredMediaExtractor(
                context = context,
                extractor = extractor,
                skipBeforeChunkIndex = skipBeforeChunkIndex,
                onExtractionIncomplete = onExtractionIncomplete,
                onChunkReady = onChunkReady
            )
        } catch (ce: CancellationException) {
            throw ce
        } catch (t: Throwable) {
            Log.w(TAG, "MP4 audio extraction failed: ${t.message}")
            Mp4ExtractionResult(0, completedToEof = false, lastSampleTimeMs = 0L, expectedDurationMs = 0L)
        } finally {
            runCatching { extractor.release() }
        }
    }

    private class BufferedAudioSample(
        val data: ByteArray,
        val sampleTimeUs: Long,
        val flags: Int
    )

    private suspend fun extractFromConfiguredMediaExtractor(
        context: Context,
        extractor: MediaExtractor,
        skipBeforeChunkIndex: Int = 0,
        onExtractionIncomplete: ((String, Int?) -> Unit)? = null,
        onChunkReady: suspend (ExtractedAudioChunk) -> Unit
    ): Mp4ExtractionResult {
        val tempDir = File(context.applicationContext.cacheDir, AUDIO_TMP_DIR_NAME).apply { mkdirs() }
        var emitted = 0
        var lastSampleTimeMs = 0L
        var expectedDurationMs = 0L
        return try {
            var audioTrackIndex = -1
            var audioFormat: MediaFormat? = null
            var videoTrackIndex = -1
            for (i in 0 until extractor.trackCount) {
                val fmt = extractor.getTrackFormat(i)
                val mime = fmt.getString(MediaFormat.KEY_MIME).orEmpty()
                if (audioTrackIndex < 0 && mime.startsWith("audio/", ignoreCase = true)) {
                    audioTrackIndex = i
                    audioFormat = fmt
                } else if (videoTrackIndex < 0 && mime.startsWith("video/", ignoreCase = true)) {
                    videoTrackIndex = i
                }
            }
            if (audioTrackIndex < 0 || audioFormat == null) {
                return Mp4ExtractionResult(0, completedToEof = false, lastSampleTimeMs = 0L, expectedDurationMs = 0L)
            }

            // Peek video track's first sample PTS so container edit/remux offsets (e.g. both tracks
            // starting at 1.8s) normalize to ExoPlayer's 0ms origin instead of shifting all CC late.
            val videoFirstPtsUs = if (videoTrackIndex >= 0) {
                runCatching {
                    extractor.selectTrack(videoTrackIndex)
                    val firstVideoTs = extractor.sampleTime
                    extractor.unselectTrack(videoTrackIndex)
                    firstVideoTs
                }.getOrDefault(-1L)
            } else {
                -1L
            }

            extractor.selectTrack(audioTrackIndex)
            runCatching { extractor.seekTo(0L, MediaExtractor.SEEK_TO_PREVIOUS_SYNC) }

            val totalDurationUs = runCatching {
                audioFormat.getLong(MediaFormat.KEY_DURATION)
            }.getOrDefault(0L).coerceAtMost(MAX_EPISODE_DURATION_MS * 1000L)
            val totalDurationMs = totalDurationUs / 1000L
            expectedDurationMs = totalDurationMs
            val singlePassLimitMs = testMaxSinglePassDurationMsOverride ?: SINGLE_PASS_MAX_DURATION_MS
            val useSinglePass = totalDurationMs in 1L..singlePassLimitMs
            val longChunkMs = TARGET_CHUNK_DURATION_MS
            val firstLongChunkMs = FIRST_CHUNK_DURATION_MS
            val estimatedChunks = when {
                totalDurationMs <= 0L -> 1
                useSinglePass -> 1
                totalDurationMs <= firstLongChunkMs -> 1
                else -> 1 + (((totalDurationMs - firstLongChunkMs) + longChunkMs - 1L) / longChunkMs)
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
            var safeMuxer: SafeAudioMuxer? = null
            var basePtsOffsetUs = -1L
            var chunkStartUs = -1L
            var chunkLogicalStartUs = -1L
            var chunkLastUs = 0L
            var lastWrittenPtsUs = -1L
            var chunkSamples = 0
            val overlapUs = CHUNK_OVERLAP_MS * 1000L
            val overlapRing = ArrayDeque<BufferedAudioSample>(96)
            val sourceAudioMime = audioFormat.getString(MediaFormat.KEY_MIME).orEmpty().lowercase(Locale.ROOT)
            val needsDirectWavDecode = !sourceAudioMime.contains("mp4a") && !sourceAudioMime.contains("aac")

            fun writeSampleToActiveMuxer(data: ByteBuffer, size: Int, sampleTimeUs: Long, flags: Int): Boolean {
                val activeMuxer = safeMuxer ?: return false
                if (!shouldWriteMuxerSample(size, flags)) return false
                val relPtsUs = (sampleTimeUs - chunkStartUs).coerceAtLeast(0L)
                val safePtsUs = if (lastWrittenPtsUs >= 0L && relPtsUs <= lastWrittenPtsUs) {
                    lastWrittenPtsUs + 1L
                } else {
                    relPtsUs
                }
                val wrote = activeMuxer.writeSample(data, size, safePtsUs, flags, bufferInfo)
                if (wrote) {
                    lastWrittenPtsUs = safePtsUs
                    chunkLastUs = maxOf(chunkLastUs, sampleTimeUs)
                    chunkSamples++
                }
                return wrote
            }

            suspend fun finishCurrentChunk() {
                val activeMuxer = safeMuxer
                val activeFile = chunkFile
                safeMuxer = null
                chunkFile = null
                val muxStopOk = activeMuxer?.finish() == true
                val finishedIdx = chunkIdx
                val shouldEmit = finishedIdx >= skipBeforeChunkIndex
                if (activeFile != null && activeFile.exists()) {
                    try {
                        if (shouldEmit && muxStopOk && chunkSamples > 0 && activeFile.length() >= 512L) {
                            // Prefer universal audio/wav (16kHz/8kHz mono PCM) first because Gemini/Firebase AI
                            // inline audio officially accepts audio/wav & audio/aac (not audio/mp4), eliminating
                            // HTTP 400 malformed-media failures and stale chunk retranscodes.
                            val wav = decodeMediaFileToWav16kMono(
                                context = context,
                                mediaFile = activeFile,
                                hintMimeType = sourceAudioMime.ifBlank { "audio/mp4" }
                            )
                            val finalPair = if (wav != null && isValidAudioChunkPayload(wav, "audio/wav")) {
                                wav to "audio/wav"
                            } else {
                                val adtsFallback = if (!needsDirectWavDecode) {
                                    extractAdtsAacFromMp4File(activeFile, maxBytes = MAX_CHUNK_BYTES)
                                } else {
                                    null
                                }
                                if (adtsFallback != null && isValidAudioChunkPayload(adtsFallback, "audio/aac")) {
                                    adtsFallback to "audio/aac"
                                } else {
                                    val withinInlineLimit = activeFile.length() <= MAX_CHUNK_BYTES.toLong()
                                    val rawBytes = if (withinInlineLimit) {
                                        runCatching { activeFile.readBytes() }.getOrDefault(ByteArray(0))
                                    } else {
                                        ByteArray(0)
                                    }
                                    if (withinInlineLimit && !needsDirectWavDecode &&
                                        isValidAudioChunkPayload(rawBytes, "audio/mp4")
                                    ) {
                                        rawBytes to "audio/mp4"
                                    } else {
                                        null
                                    }
                                }
                            }
                            if (finalPair != null) {
                                val offsetMs = (chunkStartUs.coerceAtLeast(0L)) / 1000L
                                val durMs = ((chunkLastUs - chunkStartUs).coerceAtLeast(1_000_000L)) / 1000L
                                onChunkReady(
                                    ExtractedAudioChunk(
                                        index = finishedIdx,
                                        totalChunks = maxOf(estimatedChunks, finishedIdx + 1),
                                        offsetMs = offsetMs,
                                        durationMs = durMs,
                                        mimeType = finalPair.second,
                                        bytes = finalPair.first
                                    )
                                )
                                emitted++
                            } else {
                                Log.w(TAG, "Dropped malformed or oversized audio chunk $finishedIdx (${activeFile.length()} bytes)")
                                onExtractionIncomplete?.invoke(
                                    "Dropped malformed or oversized audio chunk $finishedIdx",
                                    finishedIdx
                                )
                            }
                        } else if (shouldEmit && chunkSamples > 0) {
                            Log.w(TAG, "Dropped empty or unfinalized MP4 audio chunk $finishedIdx (${activeFile.length()} bytes)")
                            onExtractionIncomplete?.invoke(
                                "Dropped empty or unfinalized audio chunk $finishedIdx",
                                finishedIdx
                            )
                        }
                    } finally {
                        runCatching { activeFile.delete() }
                    }
                } else if (shouldEmit && chunkSamples > 1) {
                    Log.w(TAG, "Dropped missing MP4 audio chunk $finishedIdx")
                    onExtractionIncomplete?.invoke("Dropped missing audio chunk $finishedIdx", finishedIdx)
                }
                if (chunkSamples > 0 || !shouldEmit) {
                    chunkIdx++
                }
                chunkStartUs = -1L
                chunkLogicalStartUs = -1L
                chunkLastUs = 0L
                lastWrittenPtsUs = -1L
                chunkSamples = 0
            }

            var reachedNaturalEof = false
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
                    if (sampleSize < 0) {
                        reachedNaturalEof = true
                        break
                    }
                    val rawSampleTimeUs = extractor.sampleTime
                    if (rawSampleTimeUs < 0L) {
                        extractor.advance()
                        continue
                    }
                    if (basePtsOffsetUs < 0L) {
                        basePtsOffsetUs = resolveContainerBasePtsUs(rawSampleTimeUs, videoFirstPtsUs)
                    }
                    val sampleTimeUs = (rawSampleTimeUs - basePtsOffsetUs).coerceAtLeast(0L)
                    lastSampleTimeMs = maxOf(lastSampleTimeMs, sampleTimeUs / 1000L)
                    if (sampleTimeUs > MAX_EPISODE_DURATION_MS * 1000L) {
                        reachedNaturalEof = true
                        break
                    }

                    val activeTargetUs = (
                        when {
                            useSinglePass -> singlePassLimitMs + 5_000L
                            chunkIdx == 0 -> firstLongChunkMs
                            else -> longChunkMs
                        }
                    ) * 1000L
                    if (chunkLogicalStartUs >= 0L && (sampleTimeUs - chunkLogicalStartUs) >= activeTargetUs) {
                        finishCurrentChunk()
                    }

                    val shouldWriteThisChunk = chunkIdx >= skipBeforeChunkIndex
                    if (chunkLogicalStartUs < 0L) {
                        chunkLogicalStartUs = sampleTimeUs
                        if (shouldWriteThisChunk) {
                            val outFile = File(tempDir, "chunk_${System.nanoTime()}_$chunkIdx.m4a")
                            chunkFile = outFile
                            safeMuxer = SafeAudioMuxer(outFile, audioFormat)
                            // Seed new chunk with up to 1.5s of prior compressed audio packets so
                            // dialogue crossing the chunk cut boundary is never clipped mid-sentence.
                            val overlapFloorUs = (sampleTimeUs - overlapUs).coerceAtLeast(0L)
                            val seedSamples = if (chunkIdx > 0) {
                                overlapRing.filter { it.sampleTimeUs in overlapFloorUs until sampleTimeUs }
                            } else {
                                emptyList()
                            }
                            chunkStartUs = seedSamples.firstOrNull()?.sampleTimeUs ?: sampleTimeUs
                            chunkLastUs = chunkStartUs
                            for (seed in seedSamples) {
                                writeSampleToActiveMuxer(
                                    data = ByteBuffer.wrap(seed.data),
                                    size = seed.data.size,
                                    sampleTimeUs = seed.sampleTimeUs,
                                    flags = seed.flags
                                )
                            }
                        } else {
                            chunkStartUs = sampleTimeUs
                            chunkLastUs = sampleTimeUs
                        }
                    }

                    val sampleFlags = extractor.sampleFlags
                    if (shouldWriteThisChunk) {
                        sampleBuf.position(0)
                        sampleBuf.limit(sampleSize)
                        writeSampleToActiveMuxer(sampleBuf, sampleSize, sampleTimeUs, sampleFlags)
                        if (safeMuxer?.startFailed == true) {
                            val muxErr = safeMuxer?.startFailure
                            safeMuxer?.abortAndRelease()
                            safeMuxer = null
                            runCatching { chunkFile?.delete() }
                            chunkFile = null
                            if (emitted == 0) {
                                Log.w(TAG, "MediaMuxer rejected container audio ($sourceAudioMime); decoding directly via MediaCodec: ${muxErr?.message}")
                                val rewindRawPtsUs = (basePtsOffsetUs.coerceAtLeast(0L) + chunkStartUs.coerceAtLeast(0L))
                                runCatching {
                                    extractor.seekTo(rewindRawPtsUs, MediaExtractor.SEEK_TO_PREVIOUS_SYNC)
                                }
                                val directEmitted = extractChunksDirectlyViaCodec(
                                    extractor = extractor,
                                    audioFormat = audioFormat,
                                    basePtsOffsetUs = basePtsOffsetUs,
                                    firstSampleTimeUs = chunkStartUs.coerceAtLeast(0L),
                                    skipBeforeChunkIndex = skipBeforeChunkIndex,
                                    initialChunkIdx = chunkIdx,
                                    useSinglePass = useSinglePass,
                                    singlePassLimitMs = singlePassLimitMs,
                                    firstLongChunkMs = firstLongChunkMs,
                                    longChunkMs = longChunkMs,
                                    estimatedChunks = estimatedChunks,
                                    onExtractionIncomplete = onExtractionIncomplete,
                                    onChunkReady = onChunkReady
                                )
                                emitted += directEmitted.emittedCount
                                lastSampleTimeMs = maxOf(lastSampleTimeMs, directEmitted.lastSampleTimeMs)
                                return Mp4ExtractionResult(
                                    emittedCount = emitted,
                                    completedToEof = directEmitted.completedToEof,
                                    lastSampleTimeMs = lastSampleTimeMs,
                                    expectedDurationMs = expectedDurationMs
                                )
                            } else if (muxErr != null) {
                                throw muxErr
                            } else {
                                break
                            }
                        }
                    } else {
                        chunkLastUs = maxOf(chunkLastUs, sampleTimeUs)
                        chunkSamples++
                    }

                    // Retain a tiny rolling 1.5s compressed packet ring buffer (~24 KB at 128kbps)
                    // for smooth boundary overlap into the next chunk.
                    if (sampleSize in 1..(64 * 1024)) {
                        val copy = ByteArray(sampleSize)
                        sampleBuf.position(0)
                        sampleBuf.get(copy, 0, sampleSize)
                        overlapRing.addLast(BufferedAudioSample(copy, sampleTimeUs, sampleFlags))
                        val ringCutoffUs = sampleTimeUs - (overlapUs + 250_000L)
                        while (overlapRing.size > 4 && overlapRing.first().sampleTimeUs < ringCutoffUs) {
                            overlapRing.removeFirst()
                        }
                    }

                    extractor.advance()
                }

                if (!currentCoroutineContext().isActive) {
                    throw CancellationException("Audio extraction cancelled")
                }

                finishCurrentChunk()
                Mp4ExtractionResult(
                    emittedCount = emitted,
                    completedToEof = reachedNaturalEof,
                    lastSampleTimeMs = lastSampleTimeMs,
                    expectedDurationMs = expectedDurationMs
                )
            } finally {
                safeMuxer?.abortAndRelease()
                safeMuxer = null
                runCatching { chunkFile?.delete() }
            }
        } catch (ce: CancellationException) {
            throw ce
        } catch (t: Throwable) {
            Log.w(TAG, "MP4 audio chunking interrupted: ${t.message}")
            Mp4ExtractionResult(
                emittedCount = emitted,
                completedToEof = false,
                lastSampleTimeMs = lastSampleTimeMs,
                expectedDurationMs = expectedDurationMs
            )
        }
    }

    internal fun resolveLocalHlsMediaPlaylist(
        parentDir: File,
        entryPlaylistFile: File,
        entryPlaylistText: String
    ): Pair<File, String> {
        val childRef = extractPreferredAudioRenditionUrl("", entryPlaylistText)
            ?: if (entryPlaylistText.contains("#EXT-X-STREAM-INF", ignoreCase = true)) {
                var afterStreamInf = false
                var found: String? = null
                for (rawLine in entryPlaylistText.lineSequence()) {
                    val line = rawLine.trim()
                    if (line.isEmpty()) continue
                    if (line.startsWith("#EXT-X-STREAM-INF", ignoreCase = true)) {
                        afterStreamInf = true
                        continue
                    }
                    if (afterStreamInf && !line.startsWith("#")) {
                        found = line
                        break
                    }
                }
                found
            } else {
                null
            }
        if (childRef.isNullOrBlank()) return entryPlaylistFile to entryPlaylistText
        val resolvedChild = resolveSafeLocalHlsFile(parentDir, childRef)
            ?: return entryPlaylistFile to entryPlaylistText
        val childText = runCatching { resolvedChild.readText(Charsets.UTF_8) }.getOrNull()
            ?.takeIf { it.isNotBlank() }
            ?: return entryPlaylistFile to entryPlaylistText
        return resolvedChild to childText
    }

    private suspend fun extractFromLocalHls(
        context: Context,
        playlistFile: File,
        onExtractionIncomplete: ((String, Int?) -> Unit)? = null,
        onChunkReady: suspend (ExtractedAudioChunk) -> Unit
    ): Int {
        val parentDir = playlistFile.parentFile ?: return 0
        val entryText = runCatching { playlistFile.readText(Charsets.UTF_8) }.getOrNull() ?: return 0
        val (activePlaylistFile, activeText) = resolveLocalHlsMediaPlaylist(parentDir, playlistFile, entryText)
        val activeBaseDir = activePlaylistFile.parentFile ?: parentDir
        val parentCanonical = runCatching { parentDir.canonicalPath }.getOrNull() ?: return 0
        val segments = parseHlsMediaSegments(playlistUrl = "", playlistText = activeText)
        if (segments.isEmpty()) return 0
        return extractFromHlsSegments(
            context = context,
            segments = segments,
            readAsset = { ref, byteRange ->
                val relCandidate = resolveSafeLocalHlsFile(activeBaseDir, ref)
                    ?.takeIf { f ->
                        runCatching { f.canonicalPath.startsWith("$parentCanonical${File.separator}") }.getOrDefault(false)
                    }
                val f = relCandidate ?: resolveSafeLocalHlsFile(parentDir, ref)
                if (f != null) {
                    runCatching {
                        if (byteRange != null && byteRange.first >= 0L && byteRange.second >= byteRange.first) {
                            java.io.RandomAccessFile(f, "r").use { raf ->
                                val len = (byteRange.second - byteRange.first + 1L).coerceAtMost(MAX_CHUNK_BYTES.toLong()).toInt()
                                raf.seek(byteRange.first)
                                val buf = ByteArray(len)
                                val read = raf.read(buf)
                                if (read > 0) buf.copyOf(read) else ByteArray(0)
                            }
                        } else {
                            f.readBytes()
                        }
                    }.getOrNull()
                } else null
            },
            onExtractionIncomplete = onExtractionIncomplete,
            onChunkReady = onChunkReady
        )
    }

    private suspend fun extractFromOnlineHls(
        context: Context,
        playlistUrl: String,
        headers: Map<String, String>,
        onExtractionIncomplete: ((String, Int?) -> Unit)? = null,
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
            readAsset = { url, byteRange ->
                EpisodePrebufferManager.readAssetBytesFromCacheOrNetwork(
                    context = context,
                    url = url,
                    headers = headers,
                    byteRange = byteRange
                )
            },
            onExtractionIncomplete = onExtractionIncomplete,
            onChunkReady = onChunkReady
        )
    }

    private suspend fun extractFromHlsSegments(
        context: Context,
        segments: List<HlsMediaSegment>,
        readAsset: suspend (String, Pair<Long, Long>?) -> ByteArray?,
        onExtractionIncomplete: ((String, Int?) -> Unit)? = null,
        onChunkReady: suspend (ExtractedAudioChunk) -> Unit
    ): Int {
        val singlePassLimitMs = testMaxSinglePassDurationMsOverride ?: SINGLE_PASS_MAX_DURATION_MS
        val totalPlaylistMs = segments.sumOf { it.durationMs }
        val windows = if (totalPlaylistMs in 1L..singlePassLimitMs) {
            listOf(segments)
        } else {
            val targetWinMs = TARGET_CHUNK_DURATION_MS
            val firstWinMs = FIRST_CHUNK_DURATION_MS
            groupSegmentsIntoWindows(
                segments = segments,
                targetWindowMs = targetWinMs,
                firstWindowMs = firstWinMs
            )
        }
        if (windows.isEmpty()) return 0

        val keyCache = java.util.concurrent.ConcurrentHashMap<String, ByteArray>()
        val initMapCache = java.util.concurrent.ConcurrentHashMap<String, ByteArray>()
        val tempDir = File(context.applicationContext.cacheDir, AUDIO_TMP_DIR_NAME).apply { mkdirs() }
        var emitted = 0
        var nextEmittedChunkIdx = 0
        var carriedAudioPid = -1
        var carriedAudioStreamType = 0x0F
        // Anchor MPEG-TS PTS timeline to segment 0's earliest PES PTS (reset cleanly on discontinuity)
        var tsPtsOriginMs = -1L
        var tsTimelineAnchorMs = 0L

        suspend fun readAssetWithRetry(
            uri: String,
            maxAttempts: Int = 3,
            byteRange: Pair<Long, Long>? = null
        ): ByteArray? {
            for (attempt in 1..maxAttempts) {
                if (!currentCoroutineContext().isActive) throw CancellationException("HLS audio extraction cancelled")
                val bytes = readAsset(uri, byteRange)
                if (bytes != null && bytes.isNotEmpty()) return bytes
                if (attempt < maxAttempts) {
                    delay(if (attempt == 1) 250L else 650L)
                }
            }
            return null
        }

        for ((windowIdx, window) in windows.withIndex()) {
            if (!currentCoroutineContext().isActive) throw CancellationException("HLS audio extraction cancelled")
            // Fetch unique AES keys for this window with bounded retry before parallel segment downloads
            for (seg in window) {
                val kUri = seg.keyUri
                if (!kUri.isNullOrBlank() && !keyCache.containsKey(kUri)) {
                    val keyBytes = readAssetWithRetry(kUri)
                    if (keyBytes != null) {
                        keyCache[kUri] = keyBytes
                    } else {
                        Log.w(TAG, "HLS AES key download failed in window $windowIdx")
                        onExtractionIncomplete?.invoke("HLS AES key fetch failed in window $windowIdx", windowIdx)
                    }
                }
            }
            // Fetch all segments in this window concurrently (up to 5 in parallel) while preserving exact order.
            // Demux MPEG-TS audio inside each async worker so 15-60 MB of raw video TS bytes never accumulate on heap.
            val fallbackPidSnapshot = carriedAudioPid
            val fallbackStreamTypeSnapshot = carriedAudioStreamType
            class FetchedHlsSegment(
                val seg: HlsMediaSegment,
                val bytes: ByteArray?,
                val alreadyDecrypted: Boolean,
                val preDemuxed: DemuxedAudio?
            )
            fun maybePreDemuxSegment(seg: HlsMediaSegment, rawBytes: ByteArray?): FetchedHlsSegment {
                if (rawBytes == null) return FetchedHlsSegment(seg, null, alreadyDecrypted = false, preDemuxed = null)
                val keyUri = seg.keyUri
                val decryptedNow: Boolean
                val workingBytes = if (keyUri.isNullOrBlank()) {
                    decryptedNow = true
                    rawBytes
                } else {
                    val keyBytes = keyCache[keyUri]
                        ?: return FetchedHlsSegment(seg, rawBytes, alreadyDecrypted = false, preDemuxed = null)
                    val plain = resolveDecryptedHlsSegmentBytes(
                        rawBytes = rawBytes,
                        keyUri = keyUri,
                        keyBytes = keyBytes,
                        ivHex = seg.keyIvHex,
                        sequenceNumber = seg.sequenceNumber
                    ) ?: return FetchedHlsSegment(seg, rawBytes, alreadyDecrypted = false, preDemuxed = null)
                    decryptedNow = true
                    plain
                }
                if (isMpegTsPacketStream(workingBytes)) {
                    val demuxed = extractAudioFromMpegTs(workingBytes, fallbackPidSnapshot, fallbackStreamTypeSnapshot)
                    if (demuxed.bytes.isNotEmpty() && demuxed.streamType != 0x11) {
                        return FetchedHlsSegment(seg, null, alreadyDecrypted = decryptedNow, preDemuxed = demuxed)
                    }
                }
                return FetchedHlsSegment(seg, workingBytes, alreadyDecrypted = decryptedNow, preDemuxed = null)
            }
            val fetchedSegments: MutableList<FetchedHlsSegment?> = if (window.size <= 1) {
                window.mapTo(ArrayList(window.size)) { seg ->
                    val bytes = readAssetWithRetry(seg.uri, byteRange = seg.byteRange)
                    maybePreDemuxSegment(seg, bytes)
                }
            } else {
                val gate = Semaphore(permits = 5)
                coroutineScope {
                    window.map { seg ->
                        async(Dispatchers.IO) {
                            gate.withPermit {
                                val bytes = readAssetWithRetry(seg.uri, byteRange = seg.byteRange)
                                maybePreDemuxSegment(seg, bytes)
                            }
                        }
                    }.awaitAll().toMutableList()
                }
            }

            var firstIncludedStartMs = -1L
            var includedDurationMs = 0L
            val aacOut = ByteArrayOutputStream(256 * 1024)
            var detectedAudioMime = "audio/aac"
            var fmp4FallbackNeeded = false
            // Stream fMP4/LATM fallback segments directly to a temp file on disk so large windows
            // never accumulate 30-100+ MB of raw payloads in heap memory.
            var fmp4TempFile: File? = null
            var fmp4OutStream: java.io.BufferedOutputStream? = null
            var fmp4BytesWritten = 0L
            var fmp4IsRawTsFallback = false
            var fmp4InitMapUri: String? = null
            var fmp4InitMapByteRange: Pair<Long, Long>? = null
            var fmp4FirstStartMs = -1L
            var fmp4IncludedDurationMs = 0L
            var subChunkCounter = 0

            suspend fun startFallbackStream(seg: HlsMediaSegment, rawTsFallback: Boolean, firstBytes: ByteArray) {
                fmp4FallbackNeeded = true
                fmp4IsRawTsFallback = rawTsFallback
                fmp4InitMapUri = if (rawTsFallback) null else seg.initMapUri
                fmp4InitMapByteRange = if (rawTsFallback) null else seg.initMapByteRange
                fmp4FirstStartMs = seg.startMs
                fmp4IncludedDurationMs = seg.durationMs
                fmp4BytesWritten = 0L
                val ext = if (rawTsFallback) "ts" else "mp4"
                val tmp = File(tempDir, "hls_win_${System.nanoTime()}_${windowIdx}_$subChunkCounter.$ext")
                val bos = tmp.outputStream().buffered(64 * 1024)
                fmp4TempFile = tmp
                fmp4OutStream = bos
                val initUri = if (rawTsFallback) null else fmp4InitMapUri?.takeIf { it.isNotBlank() }
                if (initUri != null) {
                    val initRange = fmp4InitMapByteRange
                    val initCacheKey = if (initRange != null) "$initUri#${initRange.first}-${initRange.second}" else initUri
                    val initBytes = initMapCache[initCacheKey]
                        ?: (readAssetWithRetry(initUri, byteRange = initRange) ?: ByteArray(0)).also {
                            if (it.isNotEmpty()) initMapCache[initCacheKey] = it
                        }
                    if (initBytes.isNotEmpty()) {
                        bos.write(initBytes)
                        fmp4BytesWritten += initBytes.size
                    } else {
                        onExtractionIncomplete?.invoke("HLS fMP4 init segment fetch failed in window $windowIdx", windowIdx)
                    }
                }
                if (firstBytes.isNotEmpty()) {
                    bos.write(firstBytes)
                    fmp4BytesWritten += firstBytes.size
                }
            }

            suspend fun flushContiguousAacRun() {
                if (fmp4FallbackNeeded || aacOut.size() < 1024) {
                    aacOut.reset()
                    firstIncludedStartMs = -1L
                    includedDurationMs = 0L
                    return
                }
                val effectiveStartMs = if (firstIncludedStartMs >= 0L) firstIncludedStartMs else window.first().startMs
                val extinfDurMs = if (includedDurationMs > 0L) {
                    includedDurationMs
                } else {
                    window.sumOf { it.durationMs }.coerceAtLeast(1_000L)
                }
                val rawChunkBytes = aacOut.toByteArray()
                val adtsInfo = if (detectedAudioMime == "audio/aac") sanitizeAdtsFrames(rawChunkBytes) else null
                val cleanAdtsInfo = if (adtsInfo != null &&
                    adtsInfo.frameCount >= 2 &&
                    adtsInfo.bytes.size * 2 >= rawChunkBytes.size
                ) {
                    adtsInfo
                } else {
                    null
                }
                // Use exact decoded ADTS frame duration when it closely agrees with #EXTINF (within 25%)
                // to remove cumulative #EXTINF rounding drift without altering synthetic test payloads.
                val effectiveDurationMs = if (cleanAdtsInfo != null && cleanAdtsInfo.durationMs >= 1_000L) {
                    val delta = kotlin.math.abs(cleanAdtsInfo.durationMs - extinfDurMs)
                    if (delta <= (extinfDurMs / 4L).coerceAtLeast(500L)) {
                        cleanAdtsInfo.durationMs
                    } else {
                        extinfDurMs
                    }
                } else {
                    extinfDurMs
                }
                // Decode ADTS/MPEG directly to 16kHz mono PCM WAV first (zero MediaMuxer / MPEG4Writer
                // overhead). Only invoke MediaMuxer M4A wrapping as a last-resort fallback if direct
                // WAV decoding fails.
                val cleanBytesForWav = cleanAdtsInfo?.bytes
                    ?: if (detectedAudioMime == "audio/mpeg" && isValidAudioChunkPayload(rawChunkBytes, "audio/mpeg")) rawChunkBytes else null
                val cleanMimeForWav = if (cleanAdtsInfo != null) "audio/aac" else detectedAudioMime
                val directWavBytes = when {
                    cleanAdtsInfo != null ->
                        decodeRawAdtsBytesToWav16kMono(cleanAdtsInfo.bytes)
                            ?: transcodeAudioChunkToWav16kMono(context, cleanAdtsInfo.bytes, "audio/aac")
                    cleanBytesForWav != null ->
                        transcodeAudioChunkToWav16kMono(context, cleanBytesForWav, cleanMimeForWav)
                    else -> null
                }?.takeIf { isValidAudioChunkPayload(it, "audio/wav") }
                val fallbackM4a = if (directWavBytes == null && cleanAdtsInfo != null &&
                    !isValidAudioChunkPayload(cleanAdtsInfo.bytes, "audio/aac")
                ) {
                    muxCleanAdtsToM4aBytes(tempDir, cleanAdtsInfo)
                        ?.takeIf { isValidAudioChunkPayload(it, "audio/mp4") }
                } else {
                    null
                }
                val wavBytes = directWavBytes
                    ?: fallbackM4a?.let { transcodeAudioChunkToWav16kMono(context, it, "audio/mp4") }
                        ?.takeIf { isValidAudioChunkPayload(it, "audio/wav") }
                val finalPair: Pair<ByteArray, String>? = when {
                    wavBytes != null -> wavBytes to "audio/wav"
                    cleanAdtsInfo != null && isValidAudioChunkPayload(cleanAdtsInfo.bytes, "audio/aac") ->
                        cleanAdtsInfo.bytes to "audio/aac"
                    detectedAudioMime == "audio/mpeg" && isValidAudioChunkPayload(rawChunkBytes, "audio/mpeg") ->
                        rawChunkBytes to "audio/mpeg"
                    fallbackM4a != null -> fallbackM4a to "audio/mp4"
                    else -> null
                }
                aacOut.reset()
                firstIncludedStartMs = -1L
                includedDurationMs = 0L
                if (finalPair == null) {
                    Log.w(TAG, "Skipped invalid HLS audio chunk (mime=$detectedAudioMime, raw=${rawChunkBytes.size} bytes)")
                    onExtractionIncomplete?.invoke("Skipped invalid HLS audio chunk in window $windowIdx", windowIdx)
                    return
                }
                val emittedIdx = nextEmittedChunkIdx++
                subChunkCounter++
                onChunkReady(
                    ExtractedAudioChunk(
                        index = emittedIdx,
                        totalChunks = maxOf(windows.size, nextEmittedChunkIdx),
                        offsetMs = effectiveStartMs,
                        durationMs = effectiveDurationMs,
                        mimeType = finalPair.second,
                        bytes = finalPair.first
                    )
                )
                emitted++
            }

            suspend fun flushContiguousFmp4Run() {
                val tempMp4 = fmp4TempFile
                val outStream = fmp4OutStream
                val hadBytes = fmp4BytesWritten > 0L
                val isRawTs = fmp4IsRawTsFallback
                val windowStartMs = if (fmp4FirstStartMs >= 0L) fmp4FirstStartMs else window.first().startMs
                val windowDurationMs = if (fmp4IncludedDurationMs > 0L) {
                    fmp4IncludedDurationMs.coerceAtLeast(1_000L)
                } else {
                    window.sumOf { it.durationMs }.coerceAtLeast(1_000L)
                }
                fmp4OutStream = null
                fmp4TempFile = null
                fmp4BytesWritten = 0L
                fmp4IsRawTsFallback = false
                fmp4InitMapUri = null
                fmp4InitMapByteRange = null
                fmp4FirstStartMs = -1L
                fmp4IncludedDurationMs = 0L
                fmp4FallbackNeeded = false

                runCatching { outStream?.flush() }
                runCatching { outStream?.close() }
                if (tempMp4 == null || !hadBytes) {
                    tempMp4?.let { runCatching { it.delete() } }
                    return
                }
                try {
                    if (tempMp4.exists() && tempMp4.length() > 1024L) {
                        // Decode fMP4/TS directly to 16kHz mono WAV first without touching MediaMuxer;
                        // only fall back to SafeAudioMuxer if direct WAV & ADTS extraction both fail.
                        val directMime = if (isRawTs) "video/mp2t" else "audio/mp4"
                        val directWav = decodeMediaFileToWav16kMono(context, tempMp4, directMime)
                            ?.takeIf { isValidAudioChunkPayload(it, "audio/wav") }
                        val directAdts = if (directWav == null && !isRawTs) {
                            extractAdtsAacFromMp4File(tempMp4, maxBytes = MAX_CHUNK_BYTES)
                                ?.takeIf { isValidAudioChunkPayload(it, "audio/aac") }
                        } else {
                            null
                        }
                        val m4aBytes = if (directWav == null && directAdts == null && !isRawTs) {
                            muxSingleAudioTrackToBytes(tempDir, tempMp4)
                        } else {
                            null
                        }
                        val wavFromFmp4 = directWav
                            ?: m4aBytes?.let { transcodeAudioChunkToWav16kMono(context, it, "audio/mp4") }
                                ?.takeIf { isValidAudioChunkPayload(it, "audio/wav") }
                        val adtsFromFmp4 = directAdts
                            ?: if (wavFromFmp4 == null) {
                                m4aBytes?.let { transcodeMp4ChunkToAdtsAac(context, it) }
                                    ?.takeIf { isValidAudioChunkPayload(it, "audio/aac") }
                            } else {
                                null
                            }
                        val finalPair: Pair<ByteArray, String>? = when {
                            wavFromFmp4 != null -> wavFromFmp4 to "audio/wav"
                            adtsFromFmp4 != null -> adtsFromFmp4 to "audio/aac"
                            m4aBytes != null && m4aBytes.size in 512..MAX_CHUNK_BYTES ->
                                m4aBytes to "audio/mp4"
                            else -> null
                        }
                        if (finalPair != null) {
                            val emittedIdx = nextEmittedChunkIdx++
                            subChunkCounter++
                            onChunkReady(
                                ExtractedAudioChunk(
                                    index = emittedIdx,
                                    totalChunks = maxOf(windows.size, nextEmittedChunkIdx),
                                    offsetMs = windowStartMs,
                                    durationMs = windowDurationMs,
                                    mimeType = finalPair.second,
                                    bytes = finalPair.first
                                )
                            )
                            emitted++
                        } else {
                            Log.w(TAG, "Dropped undecodable fMP4 HLS chunk $windowIdx (${tempMp4.length()} bytes)")
                            onExtractionIncomplete?.invoke("Dropped undecodable fMP4 HLS chunk $windowIdx", windowIdx)
                        }
                    } else {
                        onExtractionIncomplete?.invoke("Dropped empty fMP4 HLS chunk $windowIdx", windowIdx)
                    }
                } finally {
                    runCatching { tempMp4.delete() }
                }
            }

            try {
            for (segIdx in fetchedSegments.indices) {
                val entry = fetchedSegments[segIdx] ?: continue
                fetchedSegments[segIdx] = null
                val seg = entry.seg
                val rawFetched = entry.bytes
                var segmentAlreadyDecrypted = entry.alreadyDecrypted
                val preDemuxedTs = entry.preDemuxed
                if (!currentCoroutineContext().isActive) throw CancellationException("HLS audio extraction cancelled")
                if (seg.hasDiscontinuity) {
                    if (!fmp4FallbackNeeded && aacOut.size() > 0) {
                        flushContiguousAacRun()
                    } else if (fmp4FallbackNeeded && fmp4BytesWritten > 0L) {
                        flushContiguousFmp4Run()
                    }
                    tsPtsOriginMs = -1L
                    tsTimelineAnchorMs = seg.startMs
                }
                if (rawFetched == null && preDemuxedTs == null) {
                    // Missing mid-window segment: flush contiguous audio gathered so far before the gap
                    // so subsequent segments start a fresh chunk anchored at their exact seg.startMs
                    // instead of concatenating across the gap and shifting all later captions early.
                    onExtractionIncomplete?.invoke("HLS segment #${seg.sequenceNumber} download failed", windowIdx)
                    if (!fmp4FallbackNeeded && aacOut.size() > 0) {
                        flushContiguousAacRun()
                    } else if (fmp4FallbackNeeded && fmp4BytesWritten > 0L) {
                        flushContiguousFmp4Run()
                    }
                    continue
                }
                var raw = rawFetched ?: ByteArray(0)
                if (fmp4FallbackNeeded && preDemuxedTs != null && raw.isEmpty()) {
                    // Prior segment switched this window to LATM/fMP4 fallback after pre-demux discarded raw TS bytes.
                    val refetched = readAssetWithRetry(seg.uri, byteRange = seg.byteRange)
                    if (refetched == null || refetched.isEmpty()) {
                        onExtractionIncomplete?.invoke("HLS segment #${seg.sequenceNumber} refetch failed during fallback", windowIdx)
                        flushContiguousFmp4Run()
                        continue
                    }
                    raw = refetched
                    segmentAlreadyDecrypted = false
                }
                if (!segmentAlreadyDecrypted && (preDemuxedTs == null || (fmp4FallbackNeeded && raw.isNotEmpty()))) {
                    val decrypted = resolveDecryptedHlsSegmentBytes(
                        rawBytes = raw,
                        keyUri = seg.keyUri,
                        keyBytes = seg.keyUri?.let { keyCache[it] },
                        ivHex = seg.keyIvHex,
                        sequenceNumber = seg.sequenceNumber
                    )
                    if (decrypted == null) {
                        onExtractionIncomplete?.invoke("HLS segment #${seg.sequenceNumber} decryption failed", windowIdx)
                        if (!fmp4FallbackNeeded && aacOut.size() > 0) {
                            flushContiguousAacRun()
                        } else if (fmp4FallbackNeeded && fmp4BytesWritten > 0L) {
                            flushContiguousFmp4Run()
                        }
                        continue
                    }
                    raw = decrypted
                }
                if (fmp4FallbackNeeded) {
                    if (fmp4FirstStartMs < 0L) fmp4FirstStartMs = seg.startMs
                    fmp4IncludedDurationMs += seg.durationMs
                    fmp4OutStream?.let { bos ->
                        if (raw.isNotEmpty()) {
                            bos.write(raw)
                            fmp4BytesWritten += raw.size
                        }
                    }
                    continue
                }
                if (preDemuxedTs != null || isMpegTsPacketStream(raw)) {
                    val demuxed = preDemuxedTs ?: extractAudioFromMpegTs(
                        tsBytes = raw,
                        fallbackAudioPid = carriedAudioPid,
                        fallbackStreamType = carriedAudioStreamType
                    )
                    if (demuxed.audioPid > 0) {
                        carriedAudioPid = demuxed.audioPid
                        carriedAudioStreamType = demuxed.streamType
                    }
                    val sanitizedAdts = if (demuxed.mimeType == "audio/aac") {
                        sanitizeAdtsFrames(demuxed.bytes)
                    } else {
                        null
                    }
                    val cleanDemuxedAdts = if (sanitizedAdts != null &&
                        sanitizedAdts.frameCount >= 2 &&
                        sanitizedAdts.bytes.size * 2 >= demuxed.bytes.size
                    ) {
                        sanitizedAdts
                    } else {
                        null
                    }
                    val isLatmStream = demuxed.streamType == 0x11
                    val alignedAudio = when {
                        cleanDemuxedAdts != null -> cleanDemuxedAdts.bytes
                        demuxed.mimeType == "audio/aac" && !isLatmStream ->
                            trimToFirstAdtsSync(demuxed.bytes).takeIf { isValidAdtsHeaderAt(it, 0) } ?: ByteArray(0)
                        demuxed.mimeType == "audio/mpeg" ->
                            demuxed.bytes.takeIf { isValidAudioChunkPayload(it, "audio/mpeg") } ?: ByteArray(0)
                        else -> ByteArray(0)
                    }
                    if (alignedAudio.isNotEmpty()) {
                        detectedAudioMime = demuxed.mimeType
                        val resolvedSegStartMs = resolveHlsSegmentStartMsFromPts(
                            extinfStartMs = seg.startMs,
                            segAudioPtsMs = demuxed.firstAudioPtsMs,
                            segMinMediaPtsMs = demuxed.firstMediaPtsMs,
                            tsPtsOriginMs = tsPtsOriginMs,
                            tsTimelineAnchorMs = tsTimelineAnchorMs
                        ).also { (_, nextOrigin) ->
                            if (tsPtsOriginMs < 0L && nextOrigin >= 0L) {
                                tsPtsOriginMs = nextOrigin
                            }
                        }.first
                        if (aacOut.size() + alignedAudio.size > MAX_CHUNK_BYTES && aacOut.size() >= 1024) {
                            flushContiguousAacRun()
                        }
                        if (aacOut.size() + alignedAudio.size <= MAX_CHUNK_BYTES) {
                            if (firstIncludedStartMs < 0L) firstIncludedStartMs = resolvedSegStartMs
                            includedDurationMs += seg.durationMs
                            aacOut.write(alignedAudio)
                        } else {
                            onExtractionIncomplete?.invoke(
                                "Oversized HLS audio segment #${seg.sequenceNumber} skipped",
                                windowIdx
                            )
                        }
                    } else if (isLatmStream) {
                        // LATM AAC cannot be sent raw as audio/aac — flush any prior AAC run then stream raw TS via temp file
                        if (aacOut.size() > 0) {
                            flushContiguousAacRun()
                        }
                        startFallbackStream(seg = seg, rawTsFallback = true, firstBytes = raw)
                    } else if (aacOut.size() > 0) {
                        flushContiguousAacRun()
                    }
                } else if (isRawAdtsAac(raw)) {
                    detectedAudioMime = "audio/aac"
                    val sanitizedAdts = sanitizeAdtsFrames(raw)
                    val hasCleanRawAdts = sanitizedAdts.frameCount >= 2 && sanitizedAdts.bytes.size * 2 >= raw.size
                    val cleanBytes = if (hasCleanRawAdts) sanitizedAdts.bytes else raw
                    if (aacOut.size() + cleanBytes.size > MAX_CHUNK_BYTES && aacOut.size() >= 1024) {
                        flushContiguousAacRun()
                    }
                    if (aacOut.size() + cleanBytes.size <= MAX_CHUNK_BYTES) {
                        if (firstIncludedStartMs < 0L) firstIncludedStartMs = seg.startMs
                        includedDurationMs += seg.durationMs
                        aacOut.write(cleanBytes)
                    }
                } else {
                    // Non-TS / non-ADTS stream (fMP4 HLS): flush any prior AAC run then stream raw segments to disk
                    if (aacOut.size() > 0) {
                        flushContiguousAacRun()
                    }
                    startFallbackStream(seg = seg, rawTsFallback = false, firstBytes = raw)
                }
            }

            if (!fmp4FallbackNeeded) {
                if (aacOut.size() >= 1024) {
                    flushContiguousAacRun()
                }
                continue
            }

            // fMP4 HLS segments: flush any remaining contiguous fMP4 batch in this window
            flushContiguousFmp4Run()
            } finally {
                if (fmp4OutStream != null || fmp4TempFile != null) {
                    runCatching { fmp4OutStream?.close() }
                    fmp4OutStream = null
                    fmp4TempFile?.let { runCatching { it.delete() } }
                    fmp4TempFile = null
                }
            }
        }
        return emitted
    }

    private fun muxSingleAudioTrackToBytes(tempDir: File, mp4File: File): ByteArray? {
        val extractor = MediaExtractor()
        val outFile = File(tempDir, "fmp4_audio_${System.nanoTime()}.m4a")
        var safeMuxer: SafeAudioMuxer? = null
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
            val mux = SafeAudioMuxer(outFile, audioFmt)
            safeMuxer = mux
            var buf = ByteBuffer.allocate(512 * 1024)
            val info = MediaCodec.BufferInfo()
            var baseUs = -1L
            var lastPtsUs = -1L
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
                if (mux.writeSample(buf, size, safePts, extractor.sampleFlags, info)) {
                    lastPtsUs = safePts
                } else if (mux.startFailed) {
                    break
                }
                extractor.advance()
            }
            val muxStopOk = mux.finish()
            safeMuxer = null
            if (muxStopOk && outFile.exists() && outFile.length() in 512L..MAX_CHUNK_BYTES.toLong()) {
                val bytes = outFile.readBytes()
                if (isValidAudioChunkPayload(bytes, "audio/mp4")) bytes else null
            } else {
                null
            }
        } catch (_: Throwable) {
            null
        } finally {
            safeMuxer?.abortAndRelease()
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
        var currentInitMapByteRange: Pair<Long, Long>? = null
        var pendingByteRangeSpec: String? = null
        val lastByteRangeEndByUrl = HashMap<String, Long>()
        var pendingDiscontinuity = false
        val byteRangeAttrRegex = Regex(""",?\s*BYTERANGE=["']([^"']+)["']""", RegexOption.IGNORE_CASE)

        fun parseByteRangeSpec(spec: String, resourceUrl: String): Pair<Long, Long>? {
            val parts = spec.trim().split("@")
            val len = parts.getOrNull(0)?.toLongOrNull() ?: return null
            if (len <= 0L) return null
            val offset = parts.getOrNull(1)?.toLongOrNull() ?: lastByteRangeEndByUrl[resourceUrl] ?: 0L
            if (offset < 0L || offset > Long.MAX_VALUE - len) return null
            val end = offset + len - 1L
            if (end < Long.MAX_VALUE) {
                lastByteRangeEndByUrl[resourceUrl] = end + 1L
            }
            return offset to end
        }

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
                line.startsWith("#EXT-X-DISCONTINUITY", ignoreCase = true) &&
                    !line.startsWith("#EXT-X-DISCONTINUITY-SEQUENCE", ignoreCase = true) -> {
                    pendingDiscontinuity = true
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
                    val resolvedMap = ref?.let { resolveRef(it) }
                    currentInitMapUri = resolvedMap
                    val mapRangeSpec = byteRangeAttrRegex.find(line)?.groupValues?.getOrNull(1)
                    currentInitMapByteRange = if (resolvedMap != null && !mapRangeSpec.isNullOrBlank()) {
                        parseByteRangeSpec(mapRangeSpec, resolvedMap)
                    } else null
                }
                line.startsWith("#EXT-X-BYTERANGE:", ignoreCase = true) -> {
                    pendingByteRangeSpec = line.substringAfter(":", "").trim().ifBlank { null }
                }
                line.startsWith("#EXTINF", ignoreCase = true) -> {
                    val sec = EXTINF_REGEX.find(line)?.groupValues?.getOrNull(1)?.toDoubleOrNull() ?: 4.0
                    pendingDurationMs = (sec * 1000.0).toLong().coerceIn(200L, 60_000L)
                }
                !line.startsWith("#") -> {
                    if (elapsedMs >= MAX_EPISODE_DURATION_MS) break
                    val uri = resolveRef(line)
                    if (uri.isNotBlank()) {
                        val segByteRange = pendingByteRangeSpec?.let { parseByteRangeSpec(it, uri) }
                        pendingByteRangeSpec = null
                        segments.add(
                            HlsMediaSegment(
                                uri = uri,
                                startMs = elapsedMs,
                                durationMs = pendingDurationMs,
                                sequenceNumber = seq,
                                keyUri = currentKeyUri,
                                keyIvHex = currentKeyIvHex,
                                initMapUri = currentInitMapUri,
                                hasDiscontinuity = pendingDiscontinuity,
                                byteRange = segByteRange,
                                initMapByteRange = currentInitMapByteRange
                            )
                        )
                        pendingDiscontinuity = false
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
        val streamType: Int = 0x0F,
        val firstAudioPtsMs: Long = -1L,
        val firstMediaPtsMs: Long = -1L
    )

    internal fun resolveHlsSegmentStartMsFromPts(
        extinfStartMs: Long,
        segAudioPtsMs: Long,
        segMinMediaPtsMs: Long,
        tsPtsOriginMs: Long,
        tsTimelineAnchorMs: Long
    ): Pair<Long, Long> {
        if (segAudioPtsMs < 0L) return extinfStartMs to tsPtsOriginMs
        val origin = if (tsPtsOriginMs >= 0L) {
            tsPtsOriginMs
        } else {
            val basePts = if (segMinMediaPtsMs in 0L..segAudioPtsMs) segMinMediaPtsMs else segAudioPtsMs
            // If Segment 0 was missing/silent so the first valid audio segment starts at
            // extinfStartMs > tsTimelineAnchorMs, shift origin back by that delta so later
            // segments remain aligned to extinfStartMs instead of shifting early to tsTimelineAnchorMs.
            val missingLeadingMs = (extinfStartMs - tsTimelineAnchorMs).coerceAtLeast(0L)
            basePts - missingLeadingMs
        }
        val ptsBasedStartMs = tsTimelineAnchorMs + (segAudioPtsMs - origin)
        // Guard against 33-bit wraparound or corrupt server PTS by accepting PTS delta when
        // non-negative and within 12s of the #EXTINF cumulative estimate.
        return if (ptsBasedStartMs >= 0L && kotlin.math.abs(ptsBasedStartMs - extinfStartMs) <= 12_000L) {
            ptsBasedStartMs to origin
        } else {
            extinfStartMs to origin
        }
    }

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
        if (sampleRateIdx >= ADTS_SAMPLE_RATES.size) return false
        val frameLen = ((data[offset + 3].toInt() and 0x03) shl 11) or
            ((data[offset + 4].toInt() and 0xFF) shl 3) or
            ((data[offset + 5].toInt() ushr 5) and 0x07)
        return frameLen in 7..8192
    }

    /**
     * Walks complete, valid ADTS AAC frames starting from the first verified syncword, stripping
     * both leading garbage bytes and any truncated trailing partial frame across MPEG-TS boundaries,
     * and computes exact sample rate, channel count, frame count, and true millisecond duration.
     */
    internal fun sanitizeAdtsFrames(data: ByteArray): SanitizedAdtsResult {
        if (data.size < 7) {
            return SanitizedAdtsResult(ByteArray(0), 0, 44100, 2, 2, 0L)
        }
        val aligned = trimToFirstAdtsSync(data)
        if (aligned.size < 7 || !isValidAdtsHeaderAt(aligned, 0)) {
            return SanitizedAdtsResult(ByteArray(0), 0, 44100, 2, 2, 0L)
        }
        val out = ByteArrayOutputStream(aligned.size)
        var pos = 0
        var frames = 0
        var totalRawBlocks = 0L
        var detectedSr = 44100
        var detectedChannels = 2
        var detectedAot = 2

        while (pos + 7 <= aligned.size) {
            if (!isValidAdtsHeaderAt(aligned, pos)) {
                pos++
                continue
            }
            val frameLen = ((aligned[pos + 3].toInt() and 0x03) shl 11) or
                ((aligned[pos + 4].toInt() and 0xFF) shl 3) or
                ((aligned[pos + 5].toInt() ushr 5) and 0x07)
            val headerSize = if ((aligned[pos + 1].toInt() and 0x01) == 0) 9 else 7
            if (frameLen < headerSize || pos + frameLen > aligned.size) {
                // Truncated trailing partial frame — drop cleanly so concatenated segments stay aligned
                break
            }
            if (frames == 0) {
                val b2 = aligned[pos + 2].toInt() and 0xFF
                val b3 = aligned[pos + 3].toInt() and 0xFF
                val profile = (b2 ushr 6) and 0x03
                val srIdx = (b2 ushr 2) and 0x0F
                val ch = ((b2 and 0x01) shl 2) or ((b3 ushr 6) and 0x03)
                detectedAot = (profile + 1).coerceIn(1, 4)
                detectedSr = ADTS_SAMPLE_RATES.getOrElse(srIdx) { 44100 }
                // channel_config == 0 signals PCE; default to stereo (standard for dramas) rather than mono
                detectedChannels = if (ch == 0) 2 else ch.coerceIn(1, 6)
            }
            val rawBlocks = (aligned[pos + 6].toInt() and 0x03) + 1
            totalRawBlocks += rawBlocks.toLong()
            out.write(aligned, pos, frameLen)
            frames++
            pos += frameLen
        }
        val durMs = if (frames > 0 && detectedSr > 0) {
            (totalRawBlocks * 1024L * 1_000L) / detectedSr.toLong()
        } else {
            0L
        }
        return SanitizedAdtsResult(
            bytes = out.toByteArray(),
            frameCount = frames,
            sampleRateHz = detectedSr,
            channelCount = detectedChannels,
            audioObjectType = detectedAot,
            durationMs = durMs
        )
    }

    /**
     * Wraps sanitized ADTS AAC frames into a standard MPEG-4 (.m4a / audio/mp4) container with
     * exact AudioSpecificConfig CSD-0 and per-frame PTS so both Gemini and Groq Whisper decode
     * with exact sample-level timing. Returns null gracefully if MediaMuxer is unavailable (e.g. JVM tests).
     */
    private fun muxCleanAdtsToM4aBytes(tempDir: File, adts: SanitizedAdtsResult): ByteArray? {
        if (adts.frameCount <= 0 || adts.bytes.size < 16 || adts.sampleRateHz <= 0) return null
        val srIdx = ADTS_SAMPLE_RATES.indexOf(adts.sampleRateHz)
        if (srIdx < 0) return null
        val outFile = File(tempDir, "hls_adts_${System.nanoTime()}.m4a")
        var safeMuxer: SafeAudioMuxer? = null
        return try {
            val format = MediaFormat.createAudioFormat(
                MediaFormat.MIMETYPE_AUDIO_AAC,
                adts.sampleRateHz,
                adts.channelCount
            )
            format.setInteger(MediaFormat.KEY_IS_ADTS, 0)
            format.setInteger(MediaFormat.KEY_AAC_PROFILE, adts.audioObjectType)
            // Build 2-byte ISO 14496-3 AudioSpecificConfig: 5-bit AOT | 4-bit srIdx | 4-bit channels | 3-bit 0
            val asc = ((adts.audioObjectType and 0x1F) shl 11) or
                ((srIdx and 0x0F) shl 7) or
                ((adts.channelCount and 0x0F) shl 3)
            val csd0 = ByteBuffer.wrap(byteArrayOf(((asc ushr 8) and 0xFF).toByte(), (asc and 0xFF).toByte()))
            format.setByteBuffer("csd-0", csd0)

            val mux = SafeAudioMuxer(outFile, format)
            safeMuxer = mux

            val data = adts.bytes
            val info = MediaCodec.BufferInfo()
            var pos = 0
            var totalSamples = 0L
            while (pos + 7 <= data.size) {
                if (!isValidAdtsHeaderAt(data, pos)) break
                val frameLen = ((data[pos + 3].toInt() and 0x03) shl 11) or
                    ((data[pos + 4].toInt() and 0xFF) shl 3) or
                    ((data[pos + 5].toInt() ushr 5) and 0x07)
                val headerSize = if ((data[pos + 1].toInt() and 0x01) == 0) 9 else 7
                if (frameLen <= headerSize || pos + frameLen > data.size) break
                val payloadLen = frameLen - headerSize
                val rawBlocks = (data[pos + 6].toInt() and 0x03) + 1
                val ptsUs = (totalSamples * 1_000_000L) / adts.sampleRateHz.toLong()
                val wrote = mux.writeSample(
                    data = ByteBuffer.wrap(data, pos + headerSize, payloadLen).slice(),
                    size = payloadLen,
                    ptsUs = ptsUs,
                    rawFlags = MediaCodec.BUFFER_FLAG_KEY_FRAME,
                    bufferInfo = info
                )
                if (!wrote && mux.startFailed) break
                totalSamples += rawBlocks.toLong() * 1024L
                pos += frameLen
            }
            val muxStopOk = mux.finish()
            safeMuxer = null
            if (muxStopOk && outFile.exists() && outFile.length() in 512L..MAX_CHUNK_BYTES.toLong()) {
                val bytes = outFile.readBytes()
                if (isValidAudioChunkPayload(bytes, "audio/mp4")) bytes else null
            } else {
                null
            }
        } catch (_: Throwable) {
            null
        } finally {
            safeMuxer?.abortAndRelease()
            runCatching { outFile.delete() }
        }
    }

    /**
     * Strictly verifies that an audio chunk payload matches its declared MIME container
     * so empty, truncated, moov-less, or mislabeled bytes are never sent to Gemini/Firebase AI.
     */
    internal fun isValidAudioChunkPayload(bytes: ByteArray, mimeType: String): Boolean {
        val lower = mimeType.lowercase(Locale.ROOT)
        return when {
            lower.contains("wav") -> {
                bytes.size >= 44 + 320 &&
                    bytes[0] == 'R'.code.toByte() &&
                    bytes[1] == 'I'.code.toByte() &&
                    bytes[2] == 'F'.code.toByte() &&
                    bytes[3] == 'F'.code.toByte() &&
                    bytes[8] == 'W'.code.toByte() &&
                    bytes[9] == 'A'.code.toByte() &&
                    bytes[10] == 'V'.code.toByte() &&
                    bytes[11] == 'E'.code.toByte()
            }
            lower.contains("mp4") || lower.contains("m4a") -> {
                if (bytes.size < 512) return false
                if (bytes[4] != 'f'.code.toByte() ||
                    bytes[5] != 't'.code.toByte() ||
                    bytes[6] != 'y'.code.toByte() ||
                    bytes[7] != 'p'.code.toByte()
                ) {
                    return false
                }
                var hasMoov = false
                var hasNonEmptyMdat = false
                var offset = 0
                while (offset + 8 <= bytes.size) {
                    val size32 = ((bytes[offset].toLong() and 0xFFL) shl 24) or
                        ((bytes[offset + 1].toLong() and 0xFFL) shl 16) or
                        ((bytes[offset + 2].toLong() and 0xFFL) shl 8) or
                        (bytes[offset + 3].toLong() and 0xFFL)
                    val boxType = String(bytes, offset + 4, 4, Charsets.US_ASCII)
                    val headerSize: Long
                    val boxSize: Long
                    when (size32) {
                        0L -> {
                            headerSize = 8L
                            boxSize = (bytes.size - offset).toLong()
                        }
                        1L -> {
                            if (offset + 16 > bytes.size) return false
                            var size64 = 0L
                            for (i in 0 until 8) {
                                size64 = (size64 shl 8) or (bytes[offset + 8 + i].toLong() and 0xFFL)
                            }
                            headerSize = 16L
                            boxSize = size64
                        }
                        else -> {
                            headerSize = 8L
                            boxSize = size32
                        }
                    }
                    if (boxSize < headerSize || offset + boxSize > bytes.size.toLong()) {
                        return false
                    }
                    if (boxType == "moov" && boxSize > headerSize + 8L) {
                        hasMoov = true
                    } else if (boxType == "mdat" && boxSize > headerSize + 16L) {
                        hasNonEmptyMdat = true
                    }
                    if (hasMoov && hasNonEmptyMdat) return true
                    offset += boxSize.toInt()
                }
                hasMoov && hasNonEmptyMdat
            }
            lower.contains("aac") -> {
                if (bytes.size < 256) return false
                val check = sanitizeAdtsFrames(bytes)
                check.frameCount >= 2 && check.bytes.size * 2 >= bytes.size
            }
            lower.contains("mpeg") || lower.contains("mp3") -> {
                if (bytes.size < 256) return false
                val isId3 = bytes[0] == 'I'.code.toByte() &&
                    bytes[1] == 'D'.code.toByte() &&
                    bytes[2] == '3'.code.toByte()
                val isMpegSync = (bytes[0].toInt() and 0xFF) == 0xFF &&
                    (bytes[1].toInt() and 0xE0) == 0xE0
                isId3 || isMpegSync
            }
            lower.contains("ogg") -> {
                bytes.size >= 256 &&
                    bytes[0] == 'O'.code.toByte() &&
                    bytes[1] == 'g'.code.toByte() &&
                    bytes[2] == 'g'.code.toByte() &&
                    bytes[3] == 'S'.code.toByte()
            }
            else -> bytes.size >= 512
        }
    }

    /**
     * Wraps 16-bit little-endian signed mono PCM samples into a universally decodable
     * standard RIFF/WAVE header (`audio/wav`) accepted by every Gemini & Groq model.
     */
    internal fun encodePcm16MonoToWav(pcmBytes: ByteArray, sampleRateHz: Int = 16_000): ByteArray {
        val alignedLen = pcmBytes.size and 0x7FFFFFFE.toInt()
        val byteRate = sampleRateHz * 2 // mono * 16-bit (2 bytes/sample)
        val totalDataLen = alignedLen + 36
        val header = ByteArray(44)
        header[0] = 'R'.code.toByte(); header[1] = 'I'.code.toByte(); header[2] = 'F'.code.toByte(); header[3] = 'F'.code.toByte()
        writeIntLe(header, 4, totalDataLen)
        header[8] = 'W'.code.toByte(); header[9] = 'A'.code.toByte(); header[10] = 'V'.code.toByte(); header[11] = 'E'.code.toByte()
        header[12] = 'f'.code.toByte(); header[13] = 'm'.code.toByte(); header[14] = 't'.code.toByte(); header[15] = ' '.code.toByte()
        writeIntLe(header, 16, 16) // PCM fmt chunk size
        writeShortLe(header, 20, 1) // AudioFormat = 1 (PCM)
        writeShortLe(header, 22, 1) // NumChannels = 1 (mono)
        writeIntLe(header, 24, sampleRateHz)
        writeIntLe(header, 28, byteRate)
        writeShortLe(header, 32, 2) // BlockAlign = 2
        writeShortLe(header, 34, 16) // BitsPerSample = 16
        header[36] = 'd'.code.toByte(); header[37] = 'a'.code.toByte(); header[38] = 't'.code.toByte(); header[39] = 'a'.code.toByte()
        writeIntLe(header, 40, alignedLen)
        val wav = ByteArray(44 + alignedLen)
        System.arraycopy(header, 0, wav, 0, 44)
        if (alignedLen > 0) {
            System.arraycopy(pcmBytes, 0, wav, 44, alignedLen)
        }
        return wav
    }

    /**
     * Extracts [startMs..endMs] from an uncompressed RIFF/WAVE PCM byte array into a standalone
     * WAV clip starting at 0ms so continuation retries hear ONLY the remaining tail audio.
     */
    internal fun sliceWavPcmWindow(
        wavBytes: ByteArray,
        startMs: Long,
        endMs: Long
    ): ByteArray? {
        if (wavBytes.size < 44 || endMs <= startMs) return null
        if (wavBytes[0] != 'R'.code.toByte() || wavBytes[1] != 'I'.code.toByte() ||
            wavBytes[2] != 'F'.code.toByte() || wavBytes[3] != 'F'.code.toByte() ||
            wavBytes[8] != 'W'.code.toByte() || wavBytes[9] != 'A'.code.toByte() ||
            wavBytes[10] != 'V'.code.toByte() || wavBytes[11] != 'E'.code.toByte()
        ) {
            return null
        }

        fun readShortLe(pos: Int): Int =
            (wavBytes[pos].toInt() and 0xFF) or ((wavBytes[pos + 1].toInt() and 0xFF) shl 8)

        fun readIntLe(pos: Int): Int =
            (wavBytes[pos].toInt() and 0xFF) or
                ((wavBytes[pos + 1].toInt() and 0xFF) shl 8) or
                ((wavBytes[pos + 2].toInt() and 0xFF) shl 16) or
                ((wavBytes[pos + 3].toInt() and 0xFF) shl 24)

        var audioFormat = 0
        var channels = 0
        var sampleRateHz = 0
        var blockAlign = 0
        var bitsPerSample = 0
        var dataOffset = -1
        var dataSize = 0
        var offset = 12
        while (offset + 8 <= wavBytes.size) {
            val chunkId = String(wavBytes, offset, 4, Charsets.US_ASCII)
            val rawChunkSize = readIntLe(offset + 4).toLong() and 0xFFFFFFFFL
            val chunkDataStart = offset + 8
            val available = (wavBytes.size - chunkDataStart).toLong().coerceAtLeast(0L)
            val safeSize = rawChunkSize.coerceAtMost(available).toInt()
            if (chunkId == "fmt " && safeSize >= 16) {
                audioFormat = readShortLe(chunkDataStart)
                channels = readShortLe(chunkDataStart + 2)
                sampleRateHz = readIntLe(chunkDataStart + 4)
                blockAlign = readShortLe(chunkDataStart + 12)
                bitsPerSample = readShortLe(chunkDataStart + 14)
            } else if (chunkId == "data" && safeSize > 0) {
                dataOffset = chunkDataStart
                dataSize = safeSize
                break
            }
            val paddedAdvance = rawChunkSize + (rawChunkSize and 1L)
            if (paddedAdvance <= 0L || chunkDataStart + paddedAdvance > wavBytes.size.toLong()) break
            offset = (chunkDataStart + paddedAdvance).toInt()
        }
        if (audioFormat != 1 || channels <= 0 || sampleRateHz <= 0 || blockAlign <= 0 || bitsPerSample <= 0 || dataOffset < 0 || dataSize <= 0) {
            return null
        }

        val byteRate = sampleRateHz.toLong() * blockAlign.toLong()
        val rawStartByte = ((startMs.coerceAtLeast(0L) * byteRate) / 1000L)
        val rawEndByte = ((endMs.coerceAtLeast(0L) * byteRate) / 1000L)
        val alignedStart = ((rawStartByte / blockAlign) * blockAlign).toInt().coerceIn(0, dataSize)
        val alignedEnd = (((rawEndByte + blockAlign - 1) / blockAlign) * blockAlign).toInt().coerceIn(alignedStart, dataSize)
        val sliceLen = alignedEnd - alignedStart
        if (sliceLen <= blockAlign) return null

        val header = ByteArray(44)
        header[0] = 'R'.code.toByte(); header[1] = 'I'.code.toByte(); header[2] = 'F'.code.toByte(); header[3] = 'F'.code.toByte()
        writeIntLe(header, 4, sliceLen + 36)
        header[8] = 'W'.code.toByte(); header[9] = 'A'.code.toByte(); header[10] = 'V'.code.toByte(); header[11] = 'E'.code.toByte()
        header[12] = 'f'.code.toByte(); header[13] = 'm'.code.toByte(); header[14] = 't'.code.toByte(); header[15] = ' '.code.toByte()
        writeIntLe(header, 16, 16)
        writeShortLe(header, 20, 1)
        writeShortLe(header, 22, channels)
        writeIntLe(header, 24, sampleRateHz)
        writeIntLe(header, 28, byteRate.toInt())
        writeShortLe(header, 32, blockAlign)
        writeShortLe(header, 34, bitsPerSample)
        header[36] = 'd'.code.toByte(); header[37] = 'a'.code.toByte(); header[38] = 't'.code.toByte(); header[39] = 'a'.code.toByte()
        writeIntLe(header, 40, sliceLen)

        val out = ByteArray(44 + sliceLen)
        System.arraycopy(header, 0, out, 0, 44)
        System.arraycopy(wavBytes, dataOffset + alignedStart, out, 44, sliceLen)
        return out
    }

    private fun writeIntLe(buf: ByteArray, offset: Int, value: Int) {
        buf[offset] = (value and 0xFF).toByte()
        buf[offset + 1] = ((value ushr 8) and 0xFF).toByte()
        buf[offset + 2] = ((value ushr 16) and 0xFF).toByte()
        buf[offset + 3] = ((value ushr 24) and 0xFF).toByte()
    }

    private fun writeShortLe(buf: ByteArray, offset: Int, value: Int) {
        buf[offset] = (value and 0xFF).toByte()
        buf[offset + 1] = ((value ushr 8) and 0xFF).toByte()
    }

    /**
     * Converts any decoded PCM byte layout (Float32, 8-bit unsigned, 24-bit packed LE,
     * 32-bit LE, or 16-bit LE) into normalized 16-bit signed little-endian PCM bytes so
     * hardware/C2 decoders on Android 12-16 that emit ENCODING_PCM_FLOAT never corrupt WAV output.
     */
    internal fun convertDecodedPcmTo16BitSignedLe(bytes: ByteArray, pcmEncoding: Int): ByteArray {
        return when (pcmEncoding) {
            AudioFormat.ENCODING_PCM_FLOAT -> {
                val aligned = bytes.size and 0x7FFFFFFC.toInt()
                if (aligned < 4) return ByteArray(0)
                val samples = aligned / 4
                val out = ByteArray(samples * 2)
                val bb = ByteBuffer.wrap(bytes, 0, aligned).order(ByteOrder.LITTLE_ENDIAN)
                for (i in 0 until samples) {
                    val f = bb.float.let { if (it.isNaN()) 0f else it.coerceIn(-1f, 1f) }
                    val s = (f * 32767f).toInt().coerceIn(-32768, 32767)
                    writeShortLe(out, i * 2, s)
                }
                out
            }
            AudioFormat.ENCODING_PCM_8BIT -> {
                if (bytes.isEmpty()) return ByteArray(0)
                val out = ByteArray(bytes.size * 2)
                for (i in bytes.indices) {
                    val s = (((bytes[i].toInt() and 0xFF) - 128) shl 8).coerceIn(-32768, 32767)
                    writeShortLe(out, i * 2, s)
                }
                out
            }
            21 /* AudioFormat.ENCODING_PCM_24BIT_PACKED */ -> {
                val samples = bytes.size / 3
                if (samples <= 0) return ByteArray(0)
                val out = ByteArray(samples * 2)
                for (i in 0 until samples) {
                    val srcIdx = i * 3
                    out[i * 2] = bytes[srcIdx + 1]
                    out[i * 2 + 1] = bytes[srcIdx + 2]
                }
                out
            }
            22 /* AudioFormat.ENCODING_PCM_32BIT */ -> {
                val samples = bytes.size / 4
                if (samples <= 0) return ByteArray(0)
                val out = ByteArray(samples * 2)
                for (i in 0 until samples) {
                    val srcIdx = i * 4
                    out[i * 2] = bytes[srcIdx + 2]
                    out[i * 2 + 1] = bytes[srcIdx + 3]
                }
                out
            }
            else -> {
                val aligned = bytes.size and 0x7FFFFFFE.toInt()
                if (aligned == bytes.size) bytes else bytes.copyOf(aligned)
            }
        }
    }

    /**
     * Incrementally downmixes and resamples decoded PCM16 buffers into [targetSampleRateHz] mono PCM16
     * on the fly so full 2.5-minute episodes use <5 MB RAM instead of overflowing a 32 MB raw buffer.
     */
    internal class StreamingPcmMonoDownsampler(
        private val targetSampleRateHz: Int = 16_000,
        private val maxOutputBytes: Int = 24 * 1024 * 1024
    ) {
        private val out = ByteArrayOutputStream(256 * 1024)
        private val stepBuf = ByteArray(2)
        private var srcCarry = ByteArray(0)
        private var carryoverFracPos = 0.0
        private var lastChannels = 0
        private var lastRateHz = 0
        private var previousTailSample = 0

        fun appendPcm16(pcm16Bytes: ByteArray, channels: Int, srcSampleRateHz: Int) {
            if (pcm16Bytes.isEmpty() || out.size() >= maxOutputBytes) return
            val safeChannels = channels.coerceAtLeast(1)
            val safeRate = srcSampleRateHz.coerceAtLeast(8_000)
            if (lastChannels != safeChannels || lastRateHz != safeRate) {
                srcCarry = ByteArray(0)
                carryoverFracPos = 0.0
                lastChannels = safeChannels
                lastRateHz = safeRate
            }
            val frameSize = safeChannels * 2
            val combined = if (srcCarry.isEmpty()) pcm16Bytes else (srcCarry + pcm16Bytes)
            val totalFrames = combined.size / frameSize
            val consumedBytes = totalFrames * frameSize
            srcCarry = if (consumedBytes < combined.size) {
                combined.copyOfRange(consumedBytes, combined.size)
            } else {
                ByteArray(0)
            }
            if (totalFrames <= 0) return

            val ratio = safeRate.toDouble() / targetSampleRateHz.toDouble()
            var pos = carryoverFracPos
            while (pos < totalFrames - 1e-6 && out.size() + 2 <= maxOutputBytes) {
                val idx0 = pos.toInt().coerceIn(0, totalFrames - 1)
                val idx1 = (idx0 + 1).coerceAtMost(totalFrames - 1)
                val frac = pos - idx0
                var sum0 = 0
                var sum1 = 0
                val base0 = idx0 * frameSize
                val base1 = idx1 * frameSize
                for (c in 0 until safeChannels) {
                    val o0 = base0 + c * 2
                    val o1 = base1 + c * 2
                    val s0 = ((combined[o0 + 1].toInt() shl 8) or (combined[o0].toInt() and 0xFF)).toShort().toInt()
                    val s1 = ((combined[o1 + 1].toInt() shl 8) or (combined[o1].toInt() and 0xFF)).toShort().toInt()
                    sum0 += s0
                    sum1 += s1
                }
                val mono0 = sum0 / safeChannels
                val mono1 = if (idx1 == idx0 && totalFrames == 1) previousTailSample else (sum1 / safeChannels)
                val interp = (mono0 + (mono1 - mono0) * frac).toInt().coerceIn(-32768, 32767)
                writeShortLe(stepBuf, 0, interp)
                out.write(stepBuf, 0, 2)
                previousTailSample = mono0
                pos += ratio
            }
            carryoverFracPos = (pos - totalFrames.toDouble()).coerceAtLeast(0.0)
        }

        fun toWavBytes(): ByteArray? {
            val monoTarget = out.toByteArray()
            if (monoTarget.size < 320) return null
            val finalWav = if (monoTarget.size + 44 <= MAX_CHUNK_BYTES) {
                encodePcm16MonoToWav(monoTarget, targetSampleRateHz)
            } else {
                val mono8k = resamplePcm16ToMono(monoTarget, 1, targetSampleRateHz, targetSampleRateHz = 8_000)
                if (mono8k.size + 44 <= MAX_CHUNK_BYTES) encodePcm16MonoToWav(mono8k, 8_000) else null
            }
            return finalWav?.takeIf { isValidAudioChunkPayload(it, "audio/wav") }
        }
    }

    /**
     * Downmixes interleaved 16-bit LE PCM to mono and resamples cleanly to [targetSampleRateHz].
     */
    internal fun resamplePcm16ToMono(
        srcPcm: ByteArray,
        channels: Int,
        srcSampleRateHz: Int,
        targetSampleRateHz: Int = 16_000
    ): ByteArray {
        val safeChannels = channels.coerceAtLeast(1)
        val frameSize = safeChannels * 2
        val srcFrames = srcPcm.size / frameSize
        if (srcFrames <= 0 || srcSampleRateHz <= 0 || targetSampleRateHz <= 0) return ByteArray(0)
        val dstFrames = ((srcFrames.toLong() * targetSampleRateHz.toLong()) / srcSampleRateHz.toLong())
            .coerceAtLeast(1L)
            .toInt()
        val out = ByteArray(dstFrames * 2)
        val ratio = srcSampleRateHz.toDouble() / targetSampleRateHz.toDouble()
        for (i in 0 until dstFrames) {
            val srcPos = i * ratio
            val idx0 = srcPos.toInt().coerceIn(0, srcFrames - 1)
            val idx1 = (idx0 + 1).coerceAtMost(srcFrames - 1)
            val frac = srcPos - idx0
            var sum0 = 0
            var sum1 = 0
            val base0 = idx0 * frameSize
            val base1 = idx1 * frameSize
            for (c in 0 until safeChannels) {
                val o0 = base0 + c * 2
                val o1 = base1 + c * 2
                val s0 = ((srcPcm[o0 + 1].toInt() shl 8) or (srcPcm[o0].toInt() and 0xFF)).toShort().toInt()
                val s1 = ((srcPcm[o1 + 1].toInt() shl 8) or (srcPcm[o1].toInt() and 0xFF)).toShort().toInt()
                sum0 += s0
                sum1 += s1
            }
            val mono0 = sum0 / safeChannels
            val mono1 = sum1 / safeChannels
            val interp = (mono0 + (mono1 - mono0) * frac).toInt().coerceIn(-32768, 32767)
            writeShortLe(out, i * 2, interp)
        }
        return out
    }

    private fun buildSanitizedDecoderFormat(srcFormat: MediaFormat, mime: String): MediaFormat {
        val sr = runCatching { srcFormat.getInteger(MediaFormat.KEY_SAMPLE_RATE) }.getOrDefault(44_100)
            .coerceIn(8_000, 192_000)
        val ch = runCatching { srcFormat.getInteger(MediaFormat.KEY_CHANNEL_COUNT) }.getOrDefault(2)
            .coerceIn(1, 8)
        val clean = MediaFormat.createAudioFormat(mime, sr, ch)
        for (csdKey in listOf("csd-0", "csd-1", "csd-2")) {
            val buf = runCatching { srcFormat.getByteBuffer(csdKey) }.getOrNull() ?: continue
            val dup = buf.asReadOnlyBuffer()
            val copy = ByteArray(dup.remaining())
            dup.get(copy)
            clean.setByteBuffer(csdKey, ByteBuffer.wrap(copy))
        }
        val isAdts = runCatching { srcFormat.getInteger(MediaFormat.KEY_IS_ADTS) }.getOrNull()
        if (isAdts != null) clean.setInteger(MediaFormat.KEY_IS_ADTS, isAdts)
        return clean
    }

    private fun findAudioDecoderNames(mime: String): List<String> {
        val infos = runCatching { MediaCodecList(MediaCodecList.ALL_CODECS).codecInfos }.getOrNull()
            ?: return emptyList()
        val matched = infos.filter { info ->
            !info.isEncoder && info.supportedTypes.any { it.equals(mime, ignoreCase = true) }
        }
        // Prefer deterministic Android C2 / Google decoders as explicit fallbacks when OEM decoders fail
        return matched.sortedBy { info ->
            val lower = info.name.lowercase(Locale.ROOT)
            when {
                lower.startsWith("c2.android.") -> 0
                lower.startsWith("omx.google.") -> 1
                else -> 2
            }
        }.map { it.name }
    }

    private suspend fun decodeExtractorTrackToWav(
        extractor: MediaExtractor,
        audioFormat: MediaFormat,
        audioTrackIndex: Int,
        maxEndTimeUs: Long = Long.MAX_VALUE
    ): ByteArray? = audioCodecMutex.withLock {
        val mime = audioFormat.getString(MediaFormat.KEY_MIME) ?: return@withLock null
        val sanitizedFormat = buildSanitizedDecoderFormat(audioFormat, mime)
        val orderedCodecs = orderAudioDecoderCandidates(findAudioDecoderNames(mime))
        val attempts = buildList {
            for (codecName in orderedCodecs) {
                add(codecName to sanitizedFormat)
                if (codecName == null || codecName.startsWith("c2.android.", ignoreCase = true)) {
                    add(codecName to audioFormat)
                }
            }
        }
        for ((codecName, format) in attempts) {
            currentCoroutineContext().ensureActive()
            runCatching { extractor.unselectTrack(audioTrackIndex) }
            extractor.selectTrack(audioTrackIndex)
            runCatching { extractor.seekTo(0L, MediaExtractor.SEEK_TO_PREVIOUS_SYNC) }
            var decoder: MediaCodec? = null
            var codecStarted = false
            try {
                decoder = if (codecName == null) {
                    MediaCodec.createDecoderByType(mime)
                } else {
                    MediaCodec.createByCodecName(codecName)
                }
                decoder.configure(format, null, null, 0)
                decoder.start()
                codecStarted = true

                var sampleRate = runCatching { format.getInteger(MediaFormat.KEY_SAMPLE_RATE) }.getOrDefault(44_100)
                var channelCount = runCatching { format.getInteger(MediaFormat.KEY_CHANNEL_COUNT) }.getOrDefault(2)
                var pcmEncoding = runCatching { format.getInteger(MediaFormat.KEY_PCM_ENCODING) }
                    .getOrDefault(AudioFormat.ENCODING_PCM_16BIT)
                val downsampler = StreamingPcmMonoDownsampler(targetSampleRateHz = 16_000)
                val info = MediaCodec.BufferInfo()
                var inputDone = false
                var outputDone = false
                var idleRetries = 0
                while (!outputDone && idleRetries < 250 && !Thread.currentThread().isInterrupted && currentCoroutineContext().isActive) {
                    var madeProgress = false
                    if (!inputDone) {
                        val inIdx = decoder.dequeueInputBuffer(10_000L)
                        if (inIdx >= 0) {
                            madeProgress = true
                            val inBuf = decoder.getInputBuffer(inIdx)
                            if (inBuf != null) {
                                inBuf.clear()
                                val sampleSize = try {
                                    extractor.readSampleData(inBuf, 0)
                                } catch (_: IllegalArgumentException) {
                                    if (!extractor.advance()) -1 else -2
                                }
                                if (sampleSize == -2) {
                                    decoder.queueInputBuffer(inIdx, 0, 0, 0L, 0)
                                } else if (sampleSize < 0) {
                                    decoder.queueInputBuffer(inIdx, 0, 0, 0L, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                                    inputDone = true
                                } else {
                                    val pts = extractor.sampleTime.coerceAtLeast(0L)
                                    if (pts > maxEndTimeUs) {
                                        decoder.queueInputBuffer(inIdx, 0, 0, 0L, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                                        inputDone = true
                                    } else {
                                        decoder.queueInputBuffer(inIdx, 0, sampleSize, pts, 0)
                                        extractor.advance()
                                    }
                                }
                            }
                        }
                    }
                    val outIdx = decoder.dequeueOutputBuffer(info, 10_000L)
                    when {
                        outIdx >= 0 -> {
                            madeProgress = true
                            val outBuf = decoder.getOutputBuffer(outIdx)
                            if (outBuf != null && info.size > 0) {
                                val chunk = ByteArray(info.size)
                                outBuf.position(info.offset)
                                outBuf.limit(info.offset + info.size)
                                outBuf.get(chunk)
                                val pcm16 = convertDecodedPcmTo16BitSignedLe(chunk, pcmEncoding)
                                downsampler.appendPcm16(pcm16, channelCount, sampleRate)
                            }
                            decoder.releaseOutputBuffer(outIdx, false)
                            if ((info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) {
                                outputDone = true
                            }
                        }
                        outIdx == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                            madeProgress = true
                            val newFmt = decoder.outputFormat
                            sampleRate = runCatching { newFmt.getInteger(MediaFormat.KEY_SAMPLE_RATE) }.getOrDefault(sampleRate)
                            channelCount = runCatching { newFmt.getInteger(MediaFormat.KEY_CHANNEL_COUNT) }.getOrDefault(channelCount)
                            pcmEncoding = runCatching { newFmt.getInteger(MediaFormat.KEY_PCM_ENCODING) }.getOrDefault(pcmEncoding)
                        }
                        outIdx == MediaCodec.INFO_TRY_AGAIN_LATER -> Unit
                    }
                    if (madeProgress) idleRetries = 0 else idleRetries++
                }
                currentCoroutineContext().ensureActive()
                if (outputDone) {
                    val wav = downsampler.toWavBytes()
                    if (wav != null) return@withLock wav
                }
            } catch (ce: CancellationException) {
                throw ce
            } catch (_: Throwable) {
                // Try next software/sanitized decoder candidate cleanly
            } finally {
                if (codecStarted) {
                    runCatching { decoder?.stop() }
                }
                runCatching { decoder?.release() }
            }
        }
        null
    }

    private suspend fun decodeRawAdtsBytesToWav16kMono(adtsInput: ByteArray): ByteArray? = audioCodecMutex.withLock {
        val clean = sanitizeAdtsFrames(adtsInput)
        if (clean.frameCount < 2 || clean.bytes.size < 64) return@withLock null
        val srIdx = ADTS_SAMPLE_RATES.indexOf(clean.sampleRateHz).takeIf { it >= 0 } ?: return@withLock null
        val format = MediaFormat.createAudioFormat(
            MediaFormat.MIMETYPE_AUDIO_AAC,
            clean.sampleRateHz,
            clean.channelCount
        )
        format.setInteger(MediaFormat.KEY_IS_ADTS, 1)
        format.setInteger(MediaFormat.KEY_AAC_PROFILE, clean.audioObjectType)
        val asc = ((clean.audioObjectType and 0x1F) shl 11) or
            ((srIdx and 0x0F) shl 7) or
            ((clean.channelCount and 0x0F) shl 3)
        format.setByteBuffer(
            "csd-0",
            ByteBuffer.wrap(byteArrayOf(((asc ushr 8) and 0xFF).toByte(), (asc and 0xFF).toByte()))
        )

        val codecCandidates = orderAudioDecoderCandidates(findAudioDecoderNames(MediaFormat.MIMETYPE_AUDIO_AAC))
        for (codecName in codecCandidates) {
            currentCoroutineContext().ensureActive()
            var decoder: MediaCodec? = null
            var codecStarted = false
            try {
                decoder = if (codecName == null) {
                    MediaCodec.createDecoderByType(MediaFormat.MIMETYPE_AUDIO_AAC)
                } else {
                    MediaCodec.createByCodecName(codecName)
                }
                decoder.configure(format, null, null, 0)
                decoder.start()
                codecStarted = true

                var sampleRate = clean.sampleRateHz
                var channelCount = clean.channelCount
                var pcmEncoding = AudioFormat.ENCODING_PCM_16BIT
                val downsampler = StreamingPcmMonoDownsampler(targetSampleRateHz = 16_000)
                val info = MediaCodec.BufferInfo()
                var pos = 0
                var totalSamples = 0L
                var inputDone = false
                var outputDone = false
                var idleRetries = 0
                val data = clean.bytes
                while (!outputDone && idleRetries < 250 && !Thread.currentThread().isInterrupted && currentCoroutineContext().isActive) {
                    var madeProgress = false
                    if (!inputDone) {
                        val inIdx = decoder.dequeueInputBuffer(10_000L)
                        if (inIdx >= 0) {
                            madeProgress = true
                            val inBuf = decoder.getInputBuffer(inIdx)
                            if (inBuf != null) {
                                inBuf.clear()
                                while (pos + 7 <= data.size && !isValidAdtsHeaderAt(data, pos)) {
                                    pos++
                                }
                                if (pos + 7 > data.size) {
                                    decoder.queueInputBuffer(inIdx, 0, 0, 0L, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                                    inputDone = true
                                } else {
                                    val frameLen = ((data[pos + 3].toInt() and 0x03) shl 11) or
                                        ((data[pos + 4].toInt() and 0xFF) shl 3) or
                                        ((data[pos + 5].toInt() ushr 5) and 0x07)
                                    if (frameLen < 7 || pos + frameLen > data.size || frameLen > inBuf.capacity()) {
                                        decoder.queueInputBuffer(inIdx, 0, 0, 0L, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                                        inputDone = true
                                    } else {
                                        val ptsUs = (totalSamples * 1_000_000L) / clean.sampleRateHz.toLong()
                                        inBuf.put(data, pos, frameLen)
                                        decoder.queueInputBuffer(inIdx, 0, frameLen, ptsUs, 0)
                                        val rawBlocks = (data[pos + 6].toInt() and 0x03) + 1
                                        totalSamples += rawBlocks.toLong() * 1024L
                                        pos += frameLen
                                    }
                                }
                            }
                        }
                    }
                    val outIdx = decoder.dequeueOutputBuffer(info, 10_000L)
                    when {
                        outIdx >= 0 -> {
                            madeProgress = true
                            val outBuf = decoder.getOutputBuffer(outIdx)
                            if (outBuf != null && info.size > 0) {
                                val chunk = ByteArray(info.size)
                                outBuf.position(info.offset)
                                outBuf.limit(info.offset + info.size)
                                outBuf.get(chunk)
                                val pcm16 = convertDecodedPcmTo16BitSignedLe(chunk, pcmEncoding)
                                downsampler.appendPcm16(pcm16, channelCount, sampleRate)
                            }
                            decoder.releaseOutputBuffer(outIdx, false)
                            if ((info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) {
                                outputDone = true
                            }
                        }
                        outIdx == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                            madeProgress = true
                            val newFmt = decoder.outputFormat
                            sampleRate = runCatching { newFmt.getInteger(MediaFormat.KEY_SAMPLE_RATE) }.getOrDefault(sampleRate)
                            channelCount = runCatching { newFmt.getInteger(MediaFormat.KEY_CHANNEL_COUNT) }.getOrDefault(channelCount)
                            pcmEncoding = runCatching { newFmt.getInteger(MediaFormat.KEY_PCM_ENCODING) }.getOrDefault(pcmEncoding)
                        }
                        outIdx == MediaCodec.INFO_TRY_AGAIN_LATER -> Unit
                    }
                    if (madeProgress) idleRetries = 0 else idleRetries++
                }
                currentCoroutineContext().ensureActive()
                if (outputDone) {
                    val wav = downsampler.toWavBytes()
                    if (wav != null) return@withLock wav
                }
            } catch (ce: CancellationException) {
                throw ce
            } catch (_: Throwable) {
                // Try next decoder candidate
            } finally {
                if (codecStarted) {
                    runCatching { decoder?.stop() }
                }
                runCatching { decoder?.release() }
            }
        }
        null
    }

    /**
     * Fallback chunked direct-MediaCodec extractor used when MediaMuxer rejects a container's audio track
     * format (e.g., MP3, Opus, Vorbis, AC-3, or PCM inside MP4/MKV/WEBM).
     */
    private suspend fun extractChunksDirectlyViaCodec(
        extractor: MediaExtractor,
        audioFormat: MediaFormat,
        basePtsOffsetUs: Long,
        firstSampleTimeUs: Long,
        skipBeforeChunkIndex: Int,
        initialChunkIdx: Int = 0,
        useSinglePass: Boolean,
        singlePassLimitMs: Long,
        firstLongChunkMs: Long,
        longChunkMs: Long,
        estimatedChunks: Int,
        onExtractionIncomplete: ((String, Int?) -> Unit)? = null,
        onChunkReady: suspend (ExtractedAudioChunk) -> Unit
    ): Mp4ExtractionResult {
        val mime = audioFormat.getString(MediaFormat.KEY_MIME) ?: return Mp4ExtractionResult(0, false, 0L, 0L)
        val sanitizedFormat = buildSanitizedDecoderFormat(audioFormat, mime)
        var decoder: MediaCodec? = null
        var codecStarted = false
        var emitted = 0
        var lastSampleTimeMs = 0L
        audioCodecMutex.lock()
        var holdsCodecLock = true
        return try {
            val orderedCodecs = orderAudioDecoderCandidates(findAudioDecoderNames(mime))
            var openedDecoder: MediaCodec? = null
            for (codecName in orderedCodecs) {
                for (candidateFmt in listOf(sanitizedFormat, audioFormat)) {
                    var attemptCodec: MediaCodec? = null
                    val ok = runCatching {
                        val codec = if (codecName == null) {
                            MediaCodec.createDecoderByType(mime)
                        } else {
                            MediaCodec.createByCodecName(codecName)
                        }
                        attemptCodec = codec
                        codec.configure(candidateFmt, null, null, 0)
                        codec.start()
                        true
                    }.getOrDefault(false)
                    if (ok && attemptCodec != null) {
                        openedDecoder = attemptCodec
                        break
                    } else {
                        runCatching { attemptCodec?.release() }
                    }
                }
                if (openedDecoder != null) break
            }
            decoder = openedDecoder ?: return Mp4ExtractionResult(0, false, 0L, 0L)
            codecStarted = true
            var sampleRate = runCatching { audioFormat.getInteger(MediaFormat.KEY_SAMPLE_RATE) }.getOrDefault(44_100)
            var channelCount = runCatching { audioFormat.getInteger(MediaFormat.KEY_CHANNEL_COUNT) }.getOrDefault(2)
            var pcmEncoding = runCatching { audioFormat.getInteger(MediaFormat.KEY_PCM_ENCODING) }
                .getOrDefault(AudioFormat.ENCODING_PCM_16BIT)

            var chunkIdx = initialChunkIdx
            var chunkLogicalStartUs = firstSampleTimeUs.coerceAtLeast(0L)
            var chunkLastUs = chunkLogicalStartUs
            var downsampler = StreamingPcmMonoDownsampler(targetSampleRateHz = 16_000)
            val info = MediaCodec.BufferInfo()
            var inputDone = false
            var outputDone = false
            var idleRetries = 0
            var originOffsetUs = basePtsOffsetUs

            suspend fun flushDirectWavChunk(endUs: Long) {
                val finishedIdx = chunkIdx++
                if (finishedIdx >= skipBeforeChunkIndex) {
                    val wav = downsampler.toWavBytes()
                    if (wav != null) {
                        val offsetMs = chunkLogicalStartUs.coerceAtLeast(0L) / 1000L
                        val durMs = (endUs - chunkLogicalStartUs).coerceAtLeast(1_000_000L) / 1000L
                        val chunkPayload = ExtractedAudioChunk(
                            index = finishedIdx,
                            totalChunks = maxOf(estimatedChunks, finishedIdx + 1),
                            offsetMs = offsetMs,
                            durationMs = durMs,
                            mimeType = "audio/wav",
                            bytes = wav
                        )
                        // Release audioCodecMutex before network-bound channel backpressure so foreground decoding never stalls
                        if (holdsCodecLock) {
                            audioCodecMutex.unlock()
                            holdsCodecLock = false
                        }
                        try {
                            onChunkReady(chunkPayload)
                            emitted++
                        } finally {
                            if (currentCoroutineContext().isActive) {
                                audioCodecMutex.lock()
                                holdsCodecLock = true
                            }
                        }
                    } else if (endUs > chunkLogicalStartUs) {
                        onExtractionIncomplete?.invoke(
                            "Dropped empty direct-decoded PCM audio chunk $finishedIdx",
                            finishedIdx
                        )
                    }
                }
                downsampler = StreamingPcmMonoDownsampler(targetSampleRateHz = 16_000)
            }

            while (!outputDone && idleRetries < 250 && currentCoroutineContext().isActive) {
                var madeProgress = false
                if (!inputDone) {
                    val inIdx = decoder.dequeueInputBuffer(10_000L)
                    if (inIdx >= 0) {
                        madeProgress = true
                        val inBuf = decoder.getInputBuffer(inIdx)
                        if (inBuf != null) {
                            inBuf.clear()
                            val sampleSize = try {
                                extractor.readSampleData(inBuf, 0)
                            } catch (_: IllegalArgumentException) {
                                if (!extractor.advance()) -1 else -2
                            }
                            if (sampleSize == -2) {
                                decoder.queueInputBuffer(inIdx, 0, 0, 0L, 0)
                            } else if (sampleSize < 0) {
                                decoder.queueInputBuffer(inIdx, 0, 0, 0L, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                                inputDone = true
                            } else {
                                val rawPts = extractor.sampleTime.coerceAtLeast(0L)
                                if (originOffsetUs < 0L) originOffsetUs = rawPts
                                val relPts = (rawPts - originOffsetUs).coerceAtLeast(0L)
                                lastSampleTimeMs = maxOf(lastSampleTimeMs, relPts / 1000L)
                                if (relPts > MAX_EPISODE_DURATION_MS * 1000L) {
                                    decoder.queueInputBuffer(inIdx, 0, 0, 0L, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                                    inputDone = true
                                } else {
                                    decoder.queueInputBuffer(inIdx, 0, sampleSize, relPts, 0)
                                    extractor.advance()
                                }
                            }
                        }
                    }
                }
                val outIdx = decoder.dequeueOutputBuffer(info, 10_000L)
                when {
                    outIdx >= 0 -> {
                        madeProgress = true
                        val ptsUs = info.presentationTimeUs.coerceAtLeast(0L)
                        val activeTargetUs = (
                            when {
                                useSinglePass -> singlePassLimitMs + 5_000L
                                chunkIdx == 0 -> firstLongChunkMs
                                else -> longChunkMs
                            }
                        ) * 1000L
                        if (ptsUs - chunkLogicalStartUs >= activeTargetUs && ptsUs > chunkLogicalStartUs) {
                            flushDirectWavChunk(ptsUs)
                            chunkLogicalStartUs = ptsUs
                        }
                        val outBuf = decoder.getOutputBuffer(outIdx)
                        if (outBuf != null && info.size > 0 && chunkIdx >= skipBeforeChunkIndex) {
                            val chunk = ByteArray(info.size)
                            outBuf.position(info.offset)
                            outBuf.limit(info.offset + info.size)
                            outBuf.get(chunk)
                            val pcm16 = convertDecodedPcmTo16BitSignedLe(chunk, pcmEncoding)
                            downsampler.appendPcm16(pcm16, channelCount, sampleRate)
                            chunkLastUs = maxOf(chunkLastUs, ptsUs)
                        }
                        decoder.releaseOutputBuffer(outIdx, false)
                        if ((info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) {
                            outputDone = true
                        }
                    }
                    outIdx == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                        madeProgress = true
                        val newFmt = decoder.outputFormat
                        sampleRate = runCatching { newFmt.getInteger(MediaFormat.KEY_SAMPLE_RATE) }.getOrDefault(sampleRate)
                        channelCount = runCatching { newFmt.getInteger(MediaFormat.KEY_CHANNEL_COUNT) }.getOrDefault(channelCount)
                        pcmEncoding = runCatching { newFmt.getInteger(MediaFormat.KEY_PCM_ENCODING) }.getOrDefault(pcmEncoding)
                    }
                    outIdx == MediaCodec.INFO_TRY_AGAIN_LATER -> Unit
                }
                if (madeProgress) idleRetries = 0 else idleRetries++
            }
            currentCoroutineContext().ensureActive()
            flushDirectWavChunk(chunkLastUs)
            Mp4ExtractionResult(emitted, outputDone, lastSampleTimeMs, 0L)
        } catch (ce: CancellationException) {
            throw ce
        } catch (t: Throwable) {
            Log.w(TAG, "Direct MediaCodec extraction failed: ${t.message}")
            Mp4ExtractionResult(emitted, false, lastSampleTimeMs, 0L)
        } finally {
            if (codecStarted) {
                runCatching { decoder?.stop() }
            }
            runCatching { decoder?.release() }
            if (holdsCodecLock) {
                audioCodecMutex.unlock()
            }
        }
    }

    /**
     * Decodes a local media file directly to a normalized 16kHz (or 8kHz if >10MB) mono 16-bit WAV
     * (`audio/wav`) payload via MediaExtractor + MediaCodec, falling back to sanitized formats,
     * alternate codec implementations, and direct ADTS AAC frame feeding when needed.
     */
    internal suspend fun decodeMediaFileToWav16kMono(
        context: Context,
        mediaFile: File,
        hintMimeType: String = "audio/mp4"
    ): ByteArray? {
        if (!mediaFile.exists() || mediaFile.length() < 256L) return null
        val extractor = MediaExtractor()
        try {
            val sourceSet = runCatching {
                extractor.setDataSource(mediaFile.absolutePath)
                true
            }.getOrElse {
                runCatching {
                    FileInputStream(mediaFile).use { fis ->
                        extractor.setDataSource(fis.fd)
                    }
                    true
                }.getOrDefault(false)
            }
            if (sourceSet) {
                var audioIdx = -1
                var audioFormat: MediaFormat? = null
                for (i in 0 until extractor.trackCount) {
                    val fmt = extractor.getTrackFormat(i)
                    val mime = fmt.getString(MediaFormat.KEY_MIME).orEmpty()
                    if (mime.startsWith("audio/", ignoreCase = true)) {
                        audioIdx = i
                        audioFormat = fmt
                        break
                    }
                }
                if (audioIdx >= 0 && audioFormat != null) {
                    val wav = decodeExtractorTrackToWav(extractor, audioFormat, audioIdx)
                    if (wav != null) return wav
                }
            }
        } catch (ce: CancellationException) {
            throw ce
        } catch (_: Throwable) {
            // Fall through to raw ADTS fallback below when MediaExtractor rejects ADTS files
        } finally {
            runCatching { extractor.release() }
        }

        val lowerHint = hintMimeType.lowercase(Locale.ROOT)
        if ((lowerHint.contains("aac") || mediaFile.extension.equals("aac", ignoreCase = true)) &&
            mediaFile.length() <= 24L * 1024L * 1024L
        ) {
            val bytes = runCatching { mediaFile.readBytes() }.getOrNull() ?: return null
            return decodeRawAdtsBytesToWav16kMono(bytes)
        }
        // If MediaCodec failed directly on an MP4/M4A track, extract standalone ADTS AAC frames
        // and decode through the explicit ADTS decoder path.
        val adtsFromMp4 = extractAdtsAacFromMp4File(mediaFile, maxBytes = 24 * 1024 * 1024)
        if (adtsFromMp4 != null) {
            val wavFromAdts = decodeRawAdtsBytesToWav16kMono(adtsFromMp4)
            if (wavFromAdts != null) return wavFromAdts
        }
        return null
    }

    /**
     * Parses a 2+ byte ISO 14496-3 AudioSpecificConfig (`csd-0`) buffer into
     * `(audioObjectType, sampleRateHz, channelCount)` for ADTS framing.
     */
    internal fun parseAudioSpecificConfig(csd0: ByteArray): Triple<Int, Int, Int>? {
        if (csd0.size < 2) return null
        val b0 = csd0[0].toInt() and 0xFF
        val b1 = csd0[1].toInt() and 0xFF
        val rawAot = (b0 ushr 3) and 0x1F
        val srIdx = ((b0 and 0x07) shl 1) or ((b1 ushr 7) and 0x01)
        val chCfg = (b1 ushr 3) and 0x0F
        if (srIdx !in ADTS_SAMPLE_RATES.indices) return null
        val sampleRate = ADTS_SAMPLE_RATES[srIdx]
        // HE-AAC (SBR=5, PS=29) uses AAC-LC (AOT=2) as its core ADTS profile
        val coreAot = when (rawAot) {
            1, 2, 3, 4 -> rawAot
            5, 29 -> 2
            else -> 2
        }
        val channels = when (chCfg) {
            in 1..6 -> chCfg
            7 -> 8
            else -> 2
        }
        return Triple(coreAot, sampleRate, channels)
    }

    /**
     * Builds a valid 7-byte MPEG-4 ADTS header (`protection_absent = 1`) for a raw AAC frame.
     */
    internal fun buildAdtsHeader(
        aacPayloadLength: Int,
        audioObjectType: Int = 2,
        sampleRateHz: Int = 44_100,
        channelCount: Int = 2
    ): ByteArray? {
        if (aacPayloadLength <= 0) return null
        val frameLen = aacPayloadLength + 7
        if (frameLen > 8191) return null
        val srIdx = ADTS_SAMPLE_RATES.indexOf(sampleRateHz).takeIf { it >= 0 } ?: return null
        val profile = (audioObjectType - 1).coerceIn(0, 3)
        val chCfg = when {
            channelCount >= 8 -> 7
            channelCount in 1..6 -> channelCount
            else -> 2
        }
        return byteArrayOf(
            0xFF.toByte(),
            0xF1.toByte(),
            (((profile and 0x03) shl 6) or ((srIdx and 0x0F) shl 2) or ((chCfg ushr 2) and 0x01)).toByte(),
            (((chCfg and 0x03) shl 6) or ((frameLen ushr 11) and 0x03)).toByte(),
            ((frameLen ushr 3) and 0xFF).toByte(),
            (((frameLen and 0x07) shl 5) or 0x1F).toByte(),
            0xFC.toByte()
        )
    }

    /**
     * Wraps a list of raw AAC access units into a contiguous, sanitized ADTS `audio/aac` stream.
     * Frames that already start with a valid ADTS header are preserved verbatim.
     */
    internal fun wrapRawAacFramesToAdts(
        rawFrames: List<ByteArray>,
        audioObjectType: Int = 2,
        sampleRateHz: Int = 44_100,
        channelCount: Int = 2,
        maxBytes: Int = MAX_CHUNK_BYTES
    ): ByteArray? {
        if (rawFrames.isEmpty()) return null
        val out = ByteArrayOutputStream(rawFrames.sumOf { it.size + 7 }.coerceAtMost(maxBytes))
        var frameCount = 0
        for (frame in rawFrames) {
            if (frame.isEmpty()) continue
            val alreadyAdts = frame.size >= 7 && isValidAdtsHeaderAt(frame, 0)
            if (alreadyAdts) {
                if (out.size() + frame.size > maxBytes) break
                out.write(frame)
                frameCount++
            } else {
                val hdr = buildAdtsHeader(
                    aacPayloadLength = frame.size,
                    audioObjectType = audioObjectType,
                    sampleRateHz = sampleRateHz,
                    channelCount = channelCount
                ) ?: continue
                if (out.size() + hdr.size + frame.size > maxBytes) break
                out.write(hdr)
                out.write(frame)
                frameCount++
            }
        }
        if (frameCount < 2) return null
        val bytes = out.toByteArray()
        return bytes.takeIf { isValidAudioChunkPayload(it, "audio/aac") }
    }

    /**
     * Extracts raw AAC samples from an MP4/M4A file using `MediaExtractor` and wraps them into a
     * standalone ADTS `audio/aac` payload officially accepted by Gemini & Firebase AI inlineData
     * without requiring hardware `MediaCodec` decoding.
     */
    internal fun extractAdtsAacFromMp4File(
        mp4File: File,
        maxBytes: Int = MAX_CHUNK_BYTES
    ): ByteArray? {
        if (!mp4File.exists() || mp4File.length() < 256L) return null
        val extractor = MediaExtractor()
        return try {
            val sourceSet = runCatching {
                extractor.setDataSource(mp4File.absolutePath)
                true
            }.getOrElse {
                runCatching {
                    FileInputStream(mp4File).use { fis -> extractor.setDataSource(fis.fd) }
                    true
                }.getOrDefault(false)
            }
            if (!sourceSet) return null
            var audioIdx = -1
            var audioFmt: MediaFormat? = null
            for (i in 0 until extractor.trackCount) {
                val fmt = extractor.getTrackFormat(i)
                val mime = fmt.getString(MediaFormat.KEY_MIME).orEmpty().lowercase(Locale.ROOT)
                if (mime.contains("mp4a") || mime.contains("aac")) {
                    audioIdx = i
                    audioFmt = fmt
                    break
                }
            }
            if (audioIdx < 0 || audioFmt == null) return null

            val csdParsed = runCatching { audioFmt.getByteBuffer("csd-0") }.getOrNull()?.let { buf ->
                val dup = buf.asReadOnlyBuffer()
                val arr = ByteArray(dup.remaining())
                dup.get(arr)
                parseAudioSpecificConfig(arr)
            }
            val aot = csdParsed?.first
                ?: runCatching { audioFmt.getInteger(MediaFormat.KEY_AAC_PROFILE) }.getOrDefault(2).coerceIn(1, 4)
            val sampleRate = csdParsed?.second
                ?: runCatching { audioFmt.getInteger(MediaFormat.KEY_SAMPLE_RATE) }.getOrDefault(44_100)
            val channels = csdParsed?.third
                ?: runCatching { audioFmt.getInteger(MediaFormat.KEY_CHANNEL_COUNT) }.getOrDefault(2).coerceIn(1, 8)
            val resolvedSr = if (ADTS_SAMPLE_RATES.contains(sampleRate)) {
                sampleRate
            } else {
                ADTS_SAMPLE_RATES.minByOrNull { kotlin.math.abs(it - sampleRate) } ?: 44_100
            }

            extractor.selectTrack(audioIdx)
            val out = ByteArrayOutputStream(computeInitialAdtsBufferBytes(mp4File.length(), maxBytes))
            var buf = ByteBuffer.allocate(64 * 1024)
            var frameCount = 0
            while (true) {
                buf.clear()
                val sampleSize = try {
                    extractor.readSampleData(buf, 0)
                } catch (_: IllegalArgumentException) {
                    if (buf.capacity() < 256 * 1024) {
                        buf = ByteBuffer.allocate(256 * 1024)
                        runCatching { extractor.readSampleData(buf, 0) }.getOrDefault(-1)
                    } else {
                        -1
                    }
                }
                if (sampleSize < 0) break
                val flags = extractor.sampleFlags
                if (sampleSize > 0 && (flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG) == 0) {
                    val sampleBytes = ByteArray(sampleSize)
                    buf.position(0)
                    buf.get(sampleBytes, 0, sampleSize)
                    val alreadyAdts = sampleSize >= 7 && isValidAdtsHeaderAt(sampleBytes, 0)
                    if (alreadyAdts) {
                        if (out.size() + sampleSize > maxBytes) break
                        out.write(sampleBytes)
                        frameCount++
                    } else {
                        val hdr = buildAdtsHeader(sampleSize, aot, resolvedSr, channels)
                        if (hdr != null) {
                            if (out.size() + hdr.size + sampleSize > maxBytes) break
                            out.write(hdr)
                            out.write(sampleBytes)
                            frameCount++
                        }
                    }
                }
                extractor.advance()
            }
            if (frameCount < 2) null
            else out.toByteArray().takeIf { isValidAudioChunkPayload(it, "audio/aac") }
        } catch (_: Throwable) {
            null
        } finally {
            runCatching { extractor.release() }
        }
    }

    /**
     * Converts an in-memory MP4/M4A chunk into standalone ADTS `audio/aac` bytes for direct
     * Gemini/Firebase AI inlineData compatibility when hardware WAV transcoding is unavailable.
     */
    internal fun transcodeMp4ChunkToAdtsAac(
        context: Context,
        inputBytes: ByteArray
    ): ByteArray? {
        if (inputBytes.size < 256) return null
        val tempDir = File(context.applicationContext.cacheDir, AUDIO_TMP_DIR_NAME).apply { mkdirs() }
        val tmpFile = File(tempDir, "adts_src_${System.nanoTime()}.m4a")
        return try {
            tmpFile.writeBytes(inputBytes)
            extractAdtsAacFromMp4File(tmpFile, maxBytes = MAX_CHUNK_BYTES)
        } catch (_: Throwable) {
            null
        } finally {
            runCatching { tmpFile.delete() }
        }
    }

    /**
     * Decodes any Android-supported compressed audio chunk (M4A, AAC, MP3, OGG, etc.) into a
     * guaranteed-decodable 16kHz (or 8kHz if >10MB) mono 16-bit PCM WAV (`audio/wav`) payload
     * using MediaExtractor + MediaCodec. Used automatically as recovery whenever container
     * validation fails or Gemini reports "Unable to process input: empty, corrupted, or malformed".
     */
    internal suspend fun transcodeAudioChunkToWav16kMono(
        context: Context,
        inputBytes: ByteArray,
        inputMimeType: String
    ): ByteArray? {
        if (inputBytes.size < 256) return null
        val lower = inputMimeType.lowercase(Locale.ROOT)
        val ext = when {
            lower.contains("wav") -> return inputBytes.takeIf { isValidAudioChunkPayload(it, "audio/wav") }
            lower.contains("mp4") || lower.contains("m4a") -> "m4a"
            lower.contains("aac") -> "aac"
            lower.contains("mpeg") || lower.contains("mp3") -> "mp3"
            lower.contains("ogg") -> "ogg"
            else -> "m4a"
        }
        // Decode raw ADTS AAC directly in memory first to avoid temp file I/O and MediaExtractor overhead
        if (lower.contains("aac") || isRawAdtsAac(inputBytes)) {
            val directAdtsWav = decodeRawAdtsBytesToWav16kMono(inputBytes)
            if (directAdtsWav != null && isValidAudioChunkPayload(directAdtsWav, "audio/wav")) {
                return directAdtsWav
            }
        }
        val tempDir = File(context.applicationContext.cacheDir, AUDIO_TMP_DIR_NAME).apply { mkdirs() }
        val tmpFile = File(tempDir, "wav_src_${System.nanoTime()}.$ext")
        return try {
            tmpFile.writeBytes(inputBytes)
            decodeMediaFileToWav16kMono(context, tmpFile, inputMimeType)
        } catch (ce: CancellationException) {
            throw ce
        } catch (_: Throwable) {
            null
        } finally {
            runCatching { tmpFile.delete() }
        }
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

    internal fun parsePesPtsMs(buf: ByteArray, pesStart: Int, limit: Int): Long {
        if (pesStart + 14 > limit) return -1L
        val ptsDtsFlags = (buf[pesStart + 7].toInt() ushr 6) and 0x03
        if ((ptsDtsFlags and 0x02) == 0) return -1L
        val pesHeaderLen = buf[pesStart + 8].toInt() and 0xFF
        if (pesHeaderLen < 5) return -1L
        val p0 = buf[pesStart + 9].toLong() and 0xFFL
        val p1 = buf[pesStart + 10].toLong() and 0xFFL
        val p2 = buf[pesStart + 11].toLong() and 0xFFL
        val p3 = buf[pesStart + 12].toLong() and 0xFFL
        val p4 = buf[pesStart + 13].toLong() and 0xFFL
        // Verify MPEG-TS PTS marker bits (p0 bit0 == 1, p2 bit0 == 1, p4 bit0 == 1)
        if ((p0 and 0x01L) == 0L || (p2 and 0x01L) == 0L || (p4 and 0x01L) == 0L) return -1L
        val pts90k = ((p0 and 0x0EL) shl 29) or
            (p1 shl 22) or
            ((p2 and 0xFEL) shl 14) or
            (p3 shl 7) or
            (p4 ushr 1)
        return pts90k / 90L
    }

    /**
     * Pure-Kotlin MPEG-TS (188-byte packet) audio PES extractor supporting ADTS AAC (0x0F),
     * LATM AAC (0x11), and MPEG audio (0x03/0x04). Parses PAT -> PMT -> Audio PID PES payload
     * and extracts exact 90kHz PES PTS for drift-free timeline alignment.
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
        var firstAudioPtsMs = -1L
        var firstMediaPtsMs = -1L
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
                                if (firstAudioPtsMs < 0L) {
                                    val pts = parsePesPtsMs(tsBytes, audioStart, packetEnd)
                                    if (pts >= 0L) {
                                        firstAudioPtsMs = pts
                                        firstMediaPtsMs = if (firstMediaPtsMs < 0L) pts else minOf(firstMediaPtsMs, pts)
                                    }
                                }
                                val pesHeaderLen = tsBytes[audioStart + 8].toInt() and 0xFF
                                audioStart += 9 + pesHeaderLen
                            }
                            if (audioStart < packetEnd) {
                                out.write(tsBytes, audioStart, packetEnd - audioStart)
                            }
                        }
                        pusi &&
                            pid > 0 &&
                            pid != pmtPid &&
                            payloadOffset + 14 <= packetEnd &&
                            (tsBytes[payloadOffset].toInt() and 0xFF) == 0x00 &&
                            (tsBytes[payloadOffset + 1].toInt() and 0xFF) == 0x00 &&
                            (tsBytes[payloadOffset + 2].toInt() and 0xFF) == 0x01 -> {
                            // Capture earliest video/media PES PTS in segment to mirror ExoPlayer's 0ms anchor
                            val streamId = tsBytes[payloadOffset + 3].toInt() and 0xFF
                            if (streamId in 0xE0..0xEF || streamId in 0xC0..0xDF) {
                                val pts = parsePesPtsMs(tsBytes, payloadOffset, packetEnd)
                                if (pts >= 0L) {
                                    firstMediaPtsMs = if (firstMediaPtsMs < 0L) pts else minOf(firstMediaPtsMs, pts)
                                }
                            }
                        }
                    }
                }
            }
            pos += 188
        }

        val mime = if (audioStreamType == 0x03 || audioStreamType == 0x04) "audio/mpeg" else "audio/aac"
        return DemuxedAudio(
            mimeType = mime,
            bytes = out.toByteArray(),
            audioPid = audioPid,
            streamType = audioStreamType,
            firstAudioPtsMs = firstAudioPtsMs,
            firstMediaPtsMs = firstMediaPtsMs
        )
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
        var fallbackLatm: Pair<Int, Int>? = null
        while (cursor + 5 <= sectionEnd) {
            val streamType = buf[cursor].toInt() and 0xFF
            val esPid = ((buf[cursor + 1].toInt() and 0x1F) shl 8) or (buf[cursor + 2].toInt() and 0xFF)
            val esInfoLen = ((buf[cursor + 3].toInt() and 0x0F) shl 8) or (buf[cursor + 4].toInt() and 0xFF)
            // Prefer ADTS AAC (0x0F) and MPEG audio (0x03/0x04) over LATM AAC (0x11)
            if (streamType == 0x0F || streamType == 0x03 || streamType == 0x04) {
                return esPid to streamType
            } else if (streamType == 0x11 && fallbackLatm == null) {
                fallbackLatm = esPid to streamType
            }
            cursor += 5 + esInfoLen
        }
        return fallbackLatm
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

    internal fun computeInitialAdtsBufferBytes(fileLengthBytes: Long, maxBytes: Int): Int {
        val safeMax = maxBytes.coerceAtLeast(4096).toLong()
        val estimatedAudioBytes = fileLengthBytes.coerceAtLeast(0L) / 6L
        return estimatedAudioBytes.coerceIn(4096L, safeMax).toInt()
    }
}
