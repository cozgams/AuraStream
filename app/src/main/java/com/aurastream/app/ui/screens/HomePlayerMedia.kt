package com.aurastream.app.ui.screens

import android.content.Context
import android.net.Uri
import android.os.Build
import android.view.TextureView
import androidx.annotation.OptIn as AndroidOptIn
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.FileDataSource
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.SeekParameters
import androidx.media3.exoplayer.hls.HlsMediaSource
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.exoplayer.source.MediaSource
import androidx.media3.exoplayer.source.ProgressiveMediaSource
import androidx.media3.exoplayer.trackselection.DefaultTrackSelector
import androidx.media3.exoplayer.upstream.DefaultLoadErrorHandlingPolicy
import com.aurastream.app.data.AuraApiClient
import com.aurastream.app.data.AuraOkHttpDataSource
import com.aurastream.app.data.AuraRepository
import com.aurastream.app.data.DeviceMemoryProfile
import com.aurastream.app.data.EpisodePrebufferManager
import com.aurastream.app.data.VideoScaleMode
import java.io.File
import java.util.Locale
import java.util.concurrent.atomic.AtomicReference

/**
 * Video TextureView framing, baked-letterbox detection, and ExoPlayer media pipeline
 * extracted from HomeFeedScreen.
 *
 * This App Created by AAA. All rights reserved.
 */

internal class VideoTextureHolder(
    val textureView: TextureView,
    var attachedPlayer: ExoPlayer? = null,
    var videoAspectRatio: Float = 9f / 16f,
    var scaleMode: VideoScaleMode = VideoScaleMode.FIT,
    var bakedLetterboxZoom: Float = 1f,
    var userPinchZoom: Float = 1f,
    var userPanX: Float = 0f,
    var userPanY: Float = 0f
) {
    private var lastW: Int = -1
    private var lastH: Int = -1
    private var lastAspect: Float = Float.NaN
    private var lastScaleMode: VideoScaleMode? = null
    private var lastLetterboxZoom: Float = Float.NaN
    private var lastPinchZoom: Float = Float.NaN
    private var lastPanX: Float = Float.NaN
    private var lastPanY: Float = Float.NaN

    fun applyTransformIfNeeded(viewWidth: Int, viewHeight: Int) {
        if (viewWidth <= 0 || viewHeight <= 0) return
        if (lastW == viewWidth &&
            lastH == viewHeight &&
            lastAspect == videoAspectRatio &&
            lastScaleMode == scaleMode &&
            lastLetterboxZoom == bakedLetterboxZoom &&
            lastPinchZoom == userPinchZoom &&
            lastPanX == userPanX &&
            lastPanY == userPanY
        ) {
            return
        }
        lastW = viewWidth
        lastH = viewHeight
        lastAspect = videoAspectRatio
        lastScaleMode = scaleMode
        lastLetterboxZoom = bakedLetterboxZoom
        lastPinchZoom = userPinchZoom
        lastPanX = userPanX
        lastPanY = userPanY
        applyVideoTextureTransform(
            textureView = textureView,
            viewWidth = viewWidth,
            viewHeight = viewHeight,
            rawVideoAspectRatio = videoAspectRatio,
            scaleMode = scaleMode,
            bakedLetterboxZoom = bakedLetterboxZoom,
            userPinchZoom = userPinchZoom,
            userPanX = userPanX,
            userPanY = userPanY
        )
    }
}

internal fun computeVideoFillZoomMultiplier(
    viewWidth: Int,
    viewHeight: Int,
    rawVideoAspectRatio: Float
): Float {
    if (viewWidth <= 0 || viewHeight <= 0) return 1f
    val videoAspect = if (rawVideoAspectRatio.isFinite() && rawVideoAspectRatio > 0.08f) {
        rawVideoAspectRatio
    } else {
        return 1f
    }
    val viewAspect = viewWidth.toFloat() / viewHeight.toFloat()
    val fitScaleX = if (videoAspect > viewAspect) 1f else videoAspect / viewAspect
    val fitScaleY = if (videoAspect > viewAspect) viewAspect / videoAspect else 1f
    if (fitScaleX <= 0f || fitScaleY <= 0f) return 1f
    return maxOf(1f / fitScaleX, 1f / fitScaleY).coerceIn(1f, 2.5f)
}

internal fun applyTwoFingerZoomStep(
    currentZoom: Float,
    pressedCount: Int,
    gestureSawThreePlusFingers: Boolean,
    stepZoom: Float,
    minZoom: Float = 1f,
    maxZoom: Float = 2.5f
): Float {
    val safeCur = if (currentZoom.isFinite()) currentZoom.coerceIn(minZoom, maxZoom) else minZoom
    if (pressedCount != 2 || gestureSawThreePlusFingers || !stepZoom.isFinite() || stepZoom <= 0f) {
        return safeCur
    }
    val rawNext = (safeCur * stepZoom).coerceIn(minZoom, maxZoom)
    return if (stepZoom < 1f && rawNext < 1.02f) minZoom else rawNext
}

internal fun clampVideoPanOffset(
    panX: Float,
    panY: Float,
    viewWidth: Int,
    viewHeight: Int,
    rawVideoAspectRatio: Float,
    scaleMode: VideoScaleMode = VideoScaleMode.FIT,
    bakedLetterboxZoom: Float = 1f,
    userPinchZoom: Float = 1f
): Pair<Float, Float> {
    if (viewWidth <= 0 || viewHeight <= 0) return 0f to 0f
    val safePinchZoom = if (userPinchZoom.isFinite()) userPinchZoom.coerceIn(1f, 2.5f) else 1f
    if (safePinchZoom <= 1.01f) return 0f to 0f
    val videoAspect = if (rawVideoAspectRatio.isFinite() && rawVideoAspectRatio > 0.08f) {
        rawVideoAspectRatio
    } else {
        9f / 16f
    }
    val viewAspect = viewWidth.toFloat() / viewHeight.toFloat()
    val fitScaleX = if (videoAspect > viewAspect) 1f else videoAspect / viewAspect
    val fitScaleY = if (videoAspect > viewAspect) viewAspect / videoAspect else 1f
    val safeLetterboxZoom = bakedLetterboxZoom.coerceIn(1f, 1.85f)
    val zoomMultiplier: Float = when (scaleMode) {
        VideoScaleMode.FIT -> 1f
        VideoScaleMode.FILL -> maxOf(1f / fitScaleX, 1f / fitScaleY) * safeLetterboxZoom
        VideoScaleMode.SHORTS -> {
            val fillMultiplier = maxOf(1f / fitScaleX, 1f / fitScaleY)
            when {
                videoAspect <= 0.85f -> minOf(fillMultiplier, 1.08f) * safeLetterboxZoom
                videoAspect <= 1.15f -> minOf(fillMultiplier, 1.32f) * safeLetterboxZoom
                else -> minOf(fillMultiplier, 1.28f) * safeLetterboxZoom
            }
        }
    }
    val finalScaleX = fitScaleX * zoomMultiplier * safePinchZoom
    val finalScaleY = fitScaleY * zoomMultiplier * safePinchZoom
    val maxPanX = (((finalScaleX - 1f) * viewWidth) / 2f).coerceAtLeast(0f)
    val maxPanY = (((finalScaleY - 1f) * viewHeight) / 2f).coerceAtLeast(0f)
    val safePanX = if (panX.isFinite()) panX.coerceIn(-maxPanX, maxPanX) else 0f
    val safePanY = if (panY.isFinite()) panY.coerceIn(-maxPanY, maxPanY) else 0f
    return safePanX to safePanY
}

internal fun applyVideoTextureTransform(
    textureView: TextureView,
    viewWidth: Int,
    viewHeight: Int,
    rawVideoAspectRatio: Float,
    scaleMode: VideoScaleMode,
    bakedLetterboxZoom: Float = 1f,
    userPinchZoom: Float = 1f,
    userPanX: Float = 0f,
    userPanY: Float = 0f
) {
    if (viewWidth <= 0 || viewHeight <= 0) return
    val videoAspect = if (rawVideoAspectRatio.isFinite() && rawVideoAspectRatio > 0.08f) {
        rawVideoAspectRatio
    } else {
        9f / 16f
    }
    val viewAspect = viewWidth.toFloat() / viewHeight.toFloat()

    // Base matrix to restore unstretched native video aspect ratio inside the full-screen TextureView
    val fitScaleX: Float
    val fitScaleY: Float
    if (videoAspect > viewAspect) {
        fitScaleX = 1f
        fitScaleY = viewAspect / videoAspect
    } else {
        fitScaleX = videoAspect / viewAspect
        fitScaleY = 1f
    }

    val safeLetterboxZoom = bakedLetterboxZoom.coerceIn(1f, 1.85f)
    val zoomMultiplier: Float = when (scaleMode) {
        VideoScaleMode.FIT -> 1f
        VideoScaleMode.FILL -> maxOf(1f / fitScaleX, 1f / fitScaleY) * safeLetterboxZoom
        VideoScaleMode.SHORTS -> {
            // Balanced adaptive framing:
            // - Portrait / vertical videos (<= 0.85 aspect): keep full width visibility with at most a gentle 1.08x fill so faces, logos, and captions stay unchopped.
            // - Square / 4:3 / 16:9 wide videos (> 0.85 aspect): moderate 1.28x cinema stage boost without harsh horizontal crop.
            val fillMultiplier = maxOf(1f / fitScaleX, 1f / fitScaleY)
            when {
                videoAspect <= 0.85f -> minOf(fillMultiplier, 1.08f) * safeLetterboxZoom
                videoAspect <= 1.15f -> minOf(fillMultiplier, 1.32f) * safeLetterboxZoom
                else -> minOf(fillMultiplier, 1.28f) * safeLetterboxZoom
            }
        }
    }

    val safePinchZoom = if (userPinchZoom.isFinite()) userPinchZoom.coerceIn(1f, 2.5f) else 1f
    val finalScaleX = fitScaleX * zoomMultiplier * safePinchZoom
    val finalScaleY = fitScaleY * zoomMultiplier * safePinchZoom
    if (!finalScaleX.isFinite() || !finalScaleY.isFinite() || finalScaleX <= 0f || finalScaleY <= 0f) return
    val pivotX = viewWidth / 2f
    val pivotY = viewHeight / 2f
    val (clampedPanX, clampedPanY) = clampVideoPanOffset(
        panX = userPanX,
        panY = userPanY,
        viewWidth = viewWidth,
        viewHeight = viewHeight,
        rawVideoAspectRatio = videoAspect,
        scaleMode = scaleMode,
        bakedLetterboxZoom = safeLetterboxZoom,
        userPinchZoom = safePinchZoom
    )

    runCatching {
        val matrix = android.graphics.Matrix()
        matrix.setScale(finalScaleX, finalScaleY, pivotX, pivotY)
        if (clampedPanX != 0f || clampedPanY != 0f) {
            matrix.postTranslate(clampedPanX, clampedPanY)
        }
        textureView.setTransform(matrix)
        textureView.invalidate()
    }
}

internal fun detectBakedLetterboxZoom(bitmap: android.graphics.Bitmap): Float {
    if (bitmap.isRecycled) return 1f
    val w = bitmap.width
    val h = bitmap.height
    if (w < 16 || h < 32) return 1f

    // Single batch JNI copy into IntArray instead of hundreds of per-pixel bitmap.getPixel(x, y) calls
    val pixels = runCatching {
        IntArray(w * h).also { bitmap.getPixels(it, 0, w, 0, 0, w, h) }
    }.getOrNull() ?: return 1f

    fun isRowBlack(y: Int): Boolean {
        var darkPixels = 0
        var totalSamples = 0
        val startX = (w * 0.12f).toInt().coerceAtLeast(0)
        val endX = (w * 0.88f).toInt().coerceAtMost(w - 1)
        val stepX = ((endX - startX) / 10).coerceAtLeast(1)
        val rowOffset = y * w
        var x = startX
        while (x <= endX) {
            val pixel = pixels[rowOffset + x]
            val r = (pixel shr 16) and 0xFF
            val g = (pixel shr 8) and 0xFF
            val b = pixel and 0xFF
            val luma = 0.299f * r + 0.587f * g + 0.114f * b
            val chroma = maxOf(r, g, b) - minOf(r, g, b)
            // Tolerates MPEG/TV-range black (Y=16..28) and dark compression macroblocks
            if (luma <= 28f && chroma <= 16) {
                darkPixels++
            }
            totalSamples++
            x += stepX
        }
        return totalSamples > 0 && darkPixels.toFloat() / totalSamples.toFloat() >= 0.78f
    }

    // Verify center of the frame actually has visible non-black content first
    val midY = h / 2
    if (isRowBlack(midY) && isRowBlack((h * 0.42f).toInt()) && isRowBlack((h * 0.58f).toInt())) {
        return 1f
    }

    val maxScanRows = (h * 0.36f).toInt()
    var topBlackRows = 0
    for (y in 0 until maxScanRows) {
        if (isRowBlack(y)) topBlackRows++ else break
    }
    var bottomBlackRows = 0
    var skippedCaptionRows = 0
    for (y in (h - 1) downTo (h - maxScanRows)) {
        if (isRowBlack(y)) {
            bottomBlackRows++
        } else if (skippedCaptionRows < 2 && bottomBlackRows >= 2) {
            // Tolerate a thin subtitle/watermark line inside the bottom black bar
            skippedCaptionRows++
        } else {
            break
        }
    }

    val topFrac = topBlackRows.toFloat() / h.toFloat()
    val bottomFrac = bottomBlackRows.toFloat() / h.toFloat()
    val hasSymmetricBars = topFrac >= 0.07f && bottomFrac >= 0.06f
    val hasStrongTopWithDarkBottom = topFrac >= 0.16f && bottomFrac >= 0.03f
    if (!hasSymmetricBars && !hasStrongTopWithDarkBottom) return 1f
    val effectiveBarsFrac = if (hasSymmetricBars) {
        topFrac + bottomFrac
    } else {
        minOf(topFrac, bottomFrac * 2f) * 2f
    }
    val activeHeightFrac = (1f - effectiveBarsFrac).coerceIn(0.45f, 0.88f)
    // Cap automatic letterbox zoom at 1.65x so burned-in subtitles stay safely visible
    return (1f / activeHeightFrac).coerceIn(1.08f, 1.65f)
}


internal fun formatCount(count: Int): String {
    return when {
        count >= 1_000_000 -> String.format(java.util.Locale.US, "%.1fM", count / 1_000_000.0)
        count >= 1_000 -> String.format(java.util.Locale.US, "%.1fK", count / 1_000.0)
        else -> count.toString()
    }
}

@AndroidOptIn(UnstableApi::class)
internal class AuraPlayerBundle(
    val player: ExoPlayer,
    val hlsFactory: HlsMediaSource.Factory,
    val progressiveFactory: ProgressiveMediaSource.Factory,
    val defaultFactory: DefaultMediaSourceFactory,
    val localHlsFactory: HlsMediaSource.Factory,
    val localProgressiveFactory: ProgressiveMediaSource.Factory,
    val localDefaultFactory: DefaultMediaSourceFactory
)

@AndroidOptIn(UnstableApi::class)
internal fun buildAuraMediaSource(
    streamUrl: String,
    bundle: AuraPlayerBundle
): MediaSource {
    val mediaItem = buildAuraMediaItem(streamUrl)
    val mime = mediaItem.localConfiguration?.mimeType
    val lower = streamUrl.lowercase(Locale.ROOT)
    val isLocalFile = streamUrl.startsWith("file://")
    val hls = if (isLocalFile) bundle.localHlsFactory else bundle.hlsFactory
    val prog = if (isLocalFile) bundle.localProgressiveFactory else bundle.progressiveFactory
    val def = if (isLocalFile) bundle.localDefaultFactory else bundle.defaultFactory
    return when {
        mime == MimeTypes.APPLICATION_M3U8 || lower.contains(".m3u8") || lower.contains("/hls/") || lower.contains("format=hls") ->
            hls.createMediaSource(mediaItem)
        mime == MimeTypes.VIDEO_MP4 || lower.endsWith(".mp4") || lower.contains(".mp4?") ->
            prog.createMediaSource(mediaItem)
        else ->
            def.createMediaSource(mediaItem)
    }
}

internal fun resolveExpectedMediaUri(streamUrl: String?): String? {
    if (streamUrl.isNullOrBlank()) return null
    return if (streamUrl.startsWith("file://")) {
        val localFile = AuraRepository.resolveLocalFile(streamUrl) ?: File(streamUrl.removePrefix("file://"))
        Uri.fromFile(localFile).toString()
    } else {
        streamUrl
    }
}

private fun buildAuraMediaItem(streamUrl: String): MediaItem {
    val builder = MediaItem.Builder()
    if (streamUrl.startsWith("file://")) {
        val localFile = AuraRepository.resolveLocalFile(streamUrl) ?: File(streamUrl.removePrefix("file://"))
        builder.setUri(Uri.fromFile(localFile))
        when {
            localFile.name.endsWith(".m3u8", ignoreCase = true) -> builder.setMimeType(MimeTypes.APPLICATION_M3U8)
            localFile.name.endsWith(".mp4", ignoreCase = true) -> builder.setMimeType(MimeTypes.VIDEO_MP4)
        }
    } else {
        builder.setUri(streamUrl)
        val lower = streamUrl.lowercase(Locale.ROOT)
        when {
            lower.contains(".m3u8") || lower.contains("/hls/") || lower.contains("format=hls") ->
                builder.setMimeType(MimeTypes.APPLICATION_M3U8)
            lower.contains(".mp4") ->
                builder.setMimeType(MimeTypes.VIDEO_MP4)
        }
    }
    return builder.build()
}

@AndroidOptIn(UnstableApi::class)
internal fun buildLowRamExoPlayer(
    context: android.content.Context,
    sharedHeaders: AtomicReference<Map<String, String>>,
    handleAudioFocus: Boolean = true
): AuraPlayerBundle? {
    return runCatching {
        val budget = DeviceMemoryProfile.detect(context)

        val loadControl = DefaultLoadControl.Builder()
            .setBufferDurationsMs(
                budget.playerMinBufferMs,
                budget.playerMaxBufferMs,
                budget.playerBufferForPlaybackMs,
                budget.playerBufferForRebufferMs
            )
            .setTargetBufferBytes(budget.playerTargetBufferBytes)
            .setBackBuffer(budget.playerBackBufferMs, false)
            .setPrioritizeTimeOverSizeThresholds(true)
            .build()

        val renderersFactory = DefaultRenderersFactory(context)
            .setExtensionRendererMode(DefaultRenderersFactory.EXTENSION_RENDERER_MODE_OFF)
            .setEnableDecoderFallback(true)
            .apply {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                    forceEnableMediaCodecAsynchronousQueueing()
                }
            }

        val trackSelector = DefaultTrackSelector(context).apply {
            val paramsBuilder = buildUponParameters()
                .setTunnelingEnabled(false)
                .setExceedVideoConstraintsIfNecessary(true)
                .setExceedRendererCapabilitiesIfNecessary(true)
                .setAllowMultipleAdaptiveSelections(true)
                .setAllowVideoMixedMimeTypeAdaptiveness(true)
                .setAllowVideoNonSeamlessAdaptiveness(true)
                .setForceHighestSupportedBitrate(false)
            if (budget.isLowRamDevice) {
                paramsBuilder.setMaxVideoSize(1280, 1920)
                    .setMaxVideoFrameRate(30)
            }
            setParameters(paramsBuilder)
        }

        val httpFactory = androidx.media3.datasource.DataSource.Factory {
            val snapshot = sharedHeaders.get()
            val defaults = mapOf(
                "Referer" to "${AuraApiClient.currentBase}/",
                "Origin" to AuraApiClient.currentBase
            )
            val dynamicProps = AuraOkHttpDataSource.mergeHeadersCaseInsensitive(defaults, snapshot)
            AuraOkHttpDataSource.Factory { AuraApiClient.mediaStreamingHttpClient() }
                .setUserAgent("Mozilla/5.0 (Linux; Android 15; Pixel 9) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Mobile Safari/537.36")
                .setDefaultRequestProperties(dynamicProps)
                .createDataSource()
        }

        val dataSourceFactory = EpisodePrebufferManager.buildPlaybackDataSourceFactory(context, httpFactory)
        val retryPolicy = DefaultLoadErrorHandlingPolicy(3)
        val hlsFactory = HlsMediaSource.Factory(dataSourceFactory)
            .setAllowChunklessPreparation(true)
            .setLoadErrorHandlingPolicy(retryPolicy)
        val progressiveFactory = ProgressiveMediaSource.Factory(dataSourceFactory)
            .setContinueLoadingCheckIntervalBytes(512 * 1024)
            .setLoadErrorHandlingPolicy(retryPolicy)
        val defaultFactory = DefaultMediaSourceFactory(dataSourceFactory)
            .setLoadErrorHandlingPolicy(retryPolicy)

        // Pure local FileDataSource factories for downloaded offline files (zero cache, zero HTTP, zero retries)
        val localFileFactory = FileDataSource.Factory()
        val localErrorPolicy = DefaultLoadErrorHandlingPolicy(0)
        val localHlsFactory = HlsMediaSource.Factory(localFileFactory)
            .setAllowChunklessPreparation(true)
            .setLoadErrorHandlingPolicy(localErrorPolicy)
        val localProgressiveFactory = ProgressiveMediaSource.Factory(localFileFactory)
            .setLoadErrorHandlingPolicy(localErrorPolicy)
        val localDefaultFactory = DefaultMediaSourceFactory(localFileFactory)
            .setLoadErrorHandlingPolicy(localErrorPolicy)

        val audioAttributes = AudioAttributes.Builder()
            .setUsage(C.USAGE_MEDIA)
            .setContentType(C.AUDIO_CONTENT_TYPE_MOVIE)
            .build()

        val player = ExoPlayer.Builder(context, renderersFactory)
            .setLoadControl(loadControl)
            .setTrackSelector(trackSelector)
            .setMediaSourceFactory(defaultFactory)
            .setUseLazyPreparation(false)
            .setAudioAttributes(audioAttributes, handleAudioFocus)
            .setHandleAudioBecomingNoisy(handleAudioFocus)
            .setWakeMode(C.WAKE_MODE_LOCAL)
            .build()
            .apply {
                repeatMode = Player.REPEAT_MODE_ONE
                videoScalingMode = C.VIDEO_SCALING_MODE_SCALE_TO_FIT
                setSeekParameters(SeekParameters.CLOSEST_SYNC)
                videoChangeFrameRateStrategy = C.VIDEO_CHANGE_FRAME_RATE_STRATEGY_ONLY_IF_SEAMLESS
            }

        AuraPlayerBundle(
            player = player,
            hlsFactory = hlsFactory,
            progressiveFactory = progressiveFactory,
            defaultFactory = defaultFactory,
            localHlsFactory = localHlsFactory,
            localProgressiveFactory = localProgressiveFactory,
            localDefaultFactory = localDefaultFactory
        )
    }.getOrNull()
}

internal fun normalizeSystemBrightness(rawBrightness: Int): Float {
    if (rawBrightness <= 0) return 0.05f
    val maxScale = when {
        rawBrightness > 4095 -> 65535f
        rawBrightness > 1023 -> 4095f
        rawBrightness > 255 -> 1023f
        else -> 255f
    }
    return (rawBrightness.toFloat() / maxScale).coerceIn(0.05f, 1.0f)
}

internal fun collectThrowableMessageChain(error: Throwable?): String {
    if (error == null) return ""
    val sb = StringBuilder(160)
    var cur: Throwable? = error
    var depth = 0
    while (cur != null && depth < 6) {
        if (sb.isNotEmpty()) sb.append(" | ")
        sb.append(cur::class.java.simpleName)
        val msg = cur.message
        if (!msg.isNullOrBlank()) {
            sb.append(": ").append(msg)
        }
        cur = cur.cause
        depth++
    }
    return sb.toString()
}

/**
 * Returns true when an ExoPlayer PlaybackException was caused by Android's MediaResourceManager
 * reclaiming an idle/background MediaCodec or a transient codec initialization/decoding error
 * that should be recovered in-place without invalidating offline files or exhausting streams.
 */
internal fun isRecoverableMediaCodecError(errorCode: Int, messageChain: String): Boolean {
    if (errorCode == androidx.media3.common.PlaybackException.ERROR_CODE_DECODING_FAILED ||
        errorCode == androidx.media3.common.PlaybackException.ERROR_CODE_DECODER_INIT_FAILED ||
        errorCode == androidx.media3.common.PlaybackException.ERROR_CODE_DECODER_QUERY_FAILED ||
        errorCode == androidx.media3.common.PlaybackException.ERROR_CODE_DECODING_RESOURCES_RECLAIMED
    ) {
        return true
    }
    val lower = messageChain.lowercase(java.util.Locale.ROOT)
    return lower.contains("released by resource manager") ||
        lower.contains("resource_reclaimed") ||
        lower.contains("dead_object") ||
        lower.contains("mediacodecrenderer") ||
        lower.contains("decoderinit") ||
        lower.contains("codec exception") ||
        lower.contains("mediacodec")
}

/**
 * Gates active player timeline polling so backgrounded/locked sessions or stopped (STATE_IDLE)
 * players never burn CPU wakeups or overwrite saved timeline positions with 0.
 */
internal fun shouldPollPlayerTimeline(
    isActivePage: Boolean,
    isHostForeground: Boolean,
    isAppLocked: Boolean,
    playbackState: Int
): Boolean = isActivePage && isHostForeground && !isAppLocked && playbackState != Player.STATE_IDLE

/**
 * Resolves a saved background-stop resume timestamp only when it belongs to the exact currently
 * active episode key, preventing cross-episode seek leaks after switching episodes.
 */
internal fun resolveScopedResumePositionMs(
    savedKey: String?,
    currentKey: String,
    savedPosMs: Long
): Long = if (!savedKey.isNullOrEmpty() && savedKey == currentKey && savedPosMs > 0L) savedPosMs else 0L

/**
 * Returns true only when the player host is active, settled, foreground (or in active PiP),
 * and has a non-blank non-exhausted stream URL, preventing background codec allocations when
 * async stream URLs arrive after ON_STOP.
 */
internal fun shouldPreparePlayerStream(
    isActivePage: Boolean,
    isPagerSettled: Boolean,
    isHostForeground: Boolean,
    streamExhausted: Boolean,
    activeStreamUrl: String?,
    isPlaybackBlocked: Boolean = false
): Boolean = isActivePage && isPagerSettled && isHostForeground && !isPlaybackBlocked && !streamExhausted && !activeStreamUrl.isNullOrBlank()

/**
 * Returns true only when playback is intentionally active, foreground (or active PiP), and unlocked.
 */
internal fun shouldPlayPlayerNow(
    isPlaying: Boolean,
    isHostForeground: Boolean,
    isAppLocked: Boolean
): Boolean = isPlaying && isHostForeground && !isAppLocked





