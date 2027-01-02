package com.aurastream.app.ui.screens

import android.os.SystemClock
import android.view.ViewGroup
import androidx.activity.compose.BackHandler
import androidx.annotation.OptIn as AndroidOptIn
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.zIndex
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowLeft
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.automirrored.filled.Redo
import androidx.compose.material.icons.automirrored.filled.Undo
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.CenterFocusStrong
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.FormatSize
import androidx.compose.material.icons.filled.GridOn
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material.icons.filled.Layers
import androidx.compose.material.icons.filled.OpenInFull
import androidx.compose.material.icons.filled.OpenWith
import androidx.compose.material.icons.filled.Palette
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Remove
import androidx.compose.material.icons.filled.RestartAlt
import androidx.compose.material3.*
import kotlinx.coroutines.delay
import java.util.Locale
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.BiasAlignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.Shadow
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChanged
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.media3.common.PlaybackException
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.ui.PlayerView
import com.aurastream.app.R
import com.aurastream.app.data.CcStyle
import com.aurastream.app.data.VoiceSubtitleEngine
import com.aurastream.app.ui.AuraUiState
import com.aurastream.app.ui.AuraViewModel
import com.aurastream.app.ui.SubScreen
import com.aurastream.app.ui.components.DecryptingCoverImage
import com.aurastream.app.ui.components.SubtitleCueSurface
import com.aurastream.app.ui.theme.JetBrainsMono
import com.aurastream.app.ui.theme.LocalAuraColors
import java.util.concurrent.atomic.AtomicReference
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.roundToInt

private val CC_EDITOR_SHADOW = Shadow(
    color = Color(0xD9000000),
    offset = Offset(0f, 1.5f),
    blurRadius = 5f
)

private const val CC_SCALE_STEP = 0.05f
private const val CC_NUDGE_STEP = 0.025f

internal data class EditorToolbarSizing(
    val isCompact: Boolean,
    val buttonSizeDp: Float,
    val groupSpacingDp: Float,
    val saveMinWidthDp: Float
)

internal fun resolveEditorToolbarSizing(availableWidthDp: Float): EditorToolbarSizing {
    val isCompact = availableWidthDp < 390f
    return EditorToolbarSizing(
        isCompact = isCompact,
        buttonSizeDp = if (isCompact) 40f else 48f,
        groupSpacingDp = if (isCompact) 3f else 4f,
        saveMinWidthDp = if (isCompact) 62f else 68f
    )
}

internal fun resolveEditorSafeBottomPaddingDp(orientation: CcOrientationProfile): Float {
    return when (orientation) {
        CcOrientationProfile.PORTRAIT -> 12f
        CcOrientationProfile.LANDSCAPE -> 16f
    }
}

internal fun shouldShowEditorVideoScrubber(
    hasPlayableVideo: Boolean,
    activeTab: CcEditorTab?
): Boolean {
    return hasPlayableVideo && activeTab == null
}

internal fun shouldAutoFlipDockToTop(
    draftY: Float,
    userPinnedDock: Boolean
): Boolean {
    return !userPinnedDock && draftY > 0.72f
}

internal fun shouldRenderEditorCoverBackdrop(firstFrameReady: Boolean, hasVideoError: Boolean): Boolean {
    return !firstFrameReady || hasVideoError
}

internal fun resolveCcPreviewCueText(
    cues: List<com.aurastream.app.data.SubtitleCue>,
    videoPositionMs: Long,
    subtitleOffsetMs: Long,
    fallbackText: String
): String {
    if (cues.isEmpty()) return fallbackText
    val lookupMs = videoPositionMs - subtitleOffsetMs
    if (lookupMs < 0L) return fallbackText
    return VoiceSubtitleEngine.findActiveCue(cues, lookupMs)?.text
        ?: cues.firstOrNull { it.startMs >= lookupMs }?.text
        ?: cues.first().text
}

/**
 * Full-screen Free Fire Custom HUD-style CC Layout Studio.
 * Supports live muted video preview, toggleable ghost player outlines, quick layout presets,
 * separate Portrait/Landscape positions, background opacity slider, Undo/Redo history, and
 * unsaved-changes confirmation on Cancel or Back.
 *
 * This App Created by AAA. All rights reserved.
 */
@AndroidOptIn(UnstableApi::class)
@Composable
fun CcLayoutEditorScreen(
    config: SubScreen.CcLayoutEditor,
    uiState: AuraUiState,
    viewModel: AuraViewModel,
    onClose: () -> Unit
) {
    val context = LocalContext.current
    val auraColors = LocalAuraColors.current
    val dockAccent = remember(auraColors.accent) {
        androidx.compose.ui.graphics.lerp(auraColors.accent, Color.White, 0.44f)
    }
    val configuration = androidx.compose.ui.platform.LocalConfiguration.current
    val initialLandscape = configuration.orientation ==
        android.content.res.Configuration.ORIENTATION_LANDSCAPE
    val isCompactEditorViewport = configuration.screenHeightDp < 500
    val density = LocalDensity.current
    val haptic = LocalHapticFeedback.current
    val lifecycleOwner = LocalLifecycleOwner.current

    val initialDraft = remember(config) {
        CcLayoutDraft.normalized(
            style = uiState.ccStyle,
            scale = uiState.ccTextScale,
            bgOpacity = uiState.ccBgOpacity,
            portraitX = uiState.ccPosX,
            portraitY = uiState.ccPosY,
            landscapeX = uiState.ccPosXLandscape,
            landscapeY = uiState.ccPosYLandscape
        )
    }
    var history by remember(config) { mutableStateOf(CcLayoutHistory(current = initialDraft)) }
    var activeDraft by remember(config) { mutableStateOf(initialDraft) }
    var activeOrientation by remember(config) {
        mutableStateOf(
            if (initialLandscape) CcOrientationProfile.LANDSCAPE else CcOrientationProfile.PORTRAIT
        )
    }
    LaunchedEffect(initialLandscape) {
        activeOrientation = if (initialLandscape) CcOrientationProfile.LANDSCAPE else CcOrientationProfile.PORTRAIT
    }
    var showPlayerGuides by remember { mutableStateOf(true) }
    var activeTab by remember { mutableStateOf<CcEditorTab?>(null) }
    var userPinnedDock by remember { mutableStateOf(false) }
    var dockAtTop by remember {
        mutableStateOf(
            initialDraft.positionFor(
                if (initialLandscape) CcOrientationProfile.LANDSCAPE else CcOrientationProfile.PORTRAIT
            ).second > 0.72f
        )
    }
    var isDraggingCc by remember { mutableStateOf(false) }
    var isResizingCc by remember { mutableStateOf(false) }
    var showDiscardDialog by remember { mutableStateOf(false) }
    val liveEpisodeCues = remember(config.previewVideoId, config.previewEpNum, uiState.subtitleTracks) {
        val vid = config.previewVideoId ?: return@remember emptyList()
        val key = VoiceSubtitleEngine.cacheKey(vid, config.previewEpNum.coerceAtLeast(1))
        uiState.subtitleTracks[key]?.cues.orEmpty()
    }
    var useLiveEpisodeText by remember(liveEpisodeCues.isNotEmpty()) { mutableStateOf(liveEpisodeCues.isNotEmpty()) }
    var selectedSample by remember { mutableStateOf(CcEditorSample.TWO_LINE) }
    var cueBoxSize by remember { mutableStateOf(IntSize.Zero) }
    var lastTapUpMs by remember { mutableLongStateOf(0L) }
    val initialPreviewPosMs = remember(config) { config.initialPositionMs.coerceAtLeast(0L) }
    var videoPositionMs by remember(config) { mutableLongStateOf(initialPreviewPosMs) }
    var videoDurationMs by remember { mutableLongStateOf(0L) }
    var isScrubbingVideo by remember { mutableStateOf(false) }
    val isInteractingWithCc = isDraggingCc || isResizingCc

    val isDirty = remember(activeDraft, initialDraft) { activeDraft.differsFrom(initialDraft) }
    val (draftX, draftY) = activeDraft.positionFor(activeOrientation)
    val defaultPosX = if (activeOrientation == CcOrientationProfile.PORTRAIT) {
        VoiceSubtitleEngine.DEFAULT_CC_POS_X
    } else {
        DEFAULT_CC_LANDSCAPE_POS_X
    }
    val defaultPosY = if (activeOrientation == CcOrientationProfile.PORTRAIT) {
        VoiceSubtitleEngine.DEFAULT_CC_POS_Y
    } else {
        DEFAULT_CC_LANDSCAPE_POS_Y
    }
    val snappedCenterX = abs(draftX - defaultPosX) < 0.008f
    val snappedDefaultY = abs(draftY - defaultPosY) < 0.008f
    LaunchedEffect(draftY, userPinnedDock) {
        if (!userPinnedDock) {
            if (shouldAutoFlipDockToTop(draftY = draftY, userPinnedDock = false) && !dockAtTop) {
                dockAtTop = true
            } else if (draftY < 0.34f && dockAtTop) {
                dockAtTop = false
            }
        }
    }

    fun commitDraft(next: CcLayoutDraft) {
        activeDraft = next
        history = history.commit(next)
    }

    fun saveAndExit() {
        viewModel.applyCcEditorDraft(
            style = activeDraft.style,
            x = activeDraft.portraitX,
            y = activeDraft.portraitY,
            scale = activeDraft.scale,
            bgOpacity = activeDraft.bgOpacity,
            landscapeX = activeDraft.landscapeX,
            landscapeY = activeDraft.landscapeY
        )
        onClose()
    }

    fun requestExit() {
        if (isDirty) {
            showDiscardDialog = true
        } else {
            onClose()
        }
    }

    BackHandler(onBack = ::requestExit)

    val latestActiveOrientation by rememberUpdatedState(activeOrientation)
    val latestActiveDraft by rememberUpdatedState(activeDraft)
    val latestDefaultPosX by rememberUpdatedState(defaultPosX)
    val latestDefaultPosY by rememberUpdatedState(defaultPosY)

    // Resolve preview video metadata
    val previewVideoId = config.previewVideoId
    val previewEpNum = config.previewEpNum.coerceAtLeast(1)
    val previewKey = ccPreviewPlayCacheKey(previewVideoId, previewEpNum)
    val previewSubtitleOffsetMs = previewKey?.let { uiState.subtitleOffsetMsByKey[it] } ?: 0L
    val cachedPlayInfo = previewKey?.let { uiState.playInfoCache[it] }
    val resolvedOfflineUrl = remember(previewVideoId, previewEpNum, uiState.offlineEpisodes) {
        if (previewVideoId == null) null
        else uiState.offlineEpisodes.firstOrNull {
            it.videoId == previewVideoId && it.epNum == previewEpNum
        }?.videoUrl?.takeIf { it.isNotBlank() }
    }
    val resolvedCoverUrl = remember(config.previewCoverUrl, previewVideoId, uiState.knownVideos) {
        config.previewCoverUrl?.takeIf { it.isNotBlank() }
            ?: previewVideoId?.let { uiState.knownVideos[it]?.cover }?.takeIf { it.isNotBlank() }
    }
    val resolvedTitle = config.previewTitle?.takeIf { it.isNotBlank() }
        ?: previewVideoId?.let { uiState.knownVideos[it]?.title }.orEmpty()
    val resolvedStreamUrl = remember(
        config.previewStreamUrl,
        resolvedOfflineUrl,
        cachedPlayInfo,
        uiState.preferHevc
    ) {
        resolvedOfflineUrl
            ?: config.previewStreamUrl?.takeIf { it.isNotBlank() }
            ?: cachedPlayInfo?.videoUrlHevc?.takeIf { it.isNotBlank() && uiState.preferHevc }
            ?: cachedPlayInfo?.videoUrl?.takeIf { it.isNotBlank() }
            ?: cachedPlayInfo?.fallbackVideoUrl?.takeIf { it.isNotBlank() }
    }
    val resolvedHeaders = remember(config.previewHeaders, cachedPlayInfo) {
        if (config.previewHeaders.isNotEmpty()) config.previewHeaders
        else cachedPlayInfo?.headers.orEmpty()
    }

    LaunchedEffect(previewVideoId, previewEpNum, resolvedStreamUrl) {
        if (previewVideoId != null && resolvedStreamUrl.isNullOrBlank()) {
            viewModel.ensureVideoDetailLoaded(previewVideoId, previewEpNum)
        }
    }

    val sharedHeaders = remember { AtomicReference<Map<String, String>>(emptyMap()) }
    val playerBundle = remember(context) {
        if (resolvedStreamUrl != null || previewVideoId != null) {
            buildLowRamExoPlayer(context.applicationContext, sharedHeaders, handleAudioFocus = false)
        } else {
            null
        }
    }
    val exoPlayer = playerBundle?.player
    var isVideoPlaying by remember { mutableStateOf(true) }
    val latestIsVideoPlaying by rememberUpdatedState(isVideoPlaying)
    var firstFrameReady by remember { mutableStateOf(false) }
    var hasVideoError by remember { mutableStateOf(false) }
    var preparedUrl by remember { mutableStateOf<String?>(null) }
    var previewCodecRecoveryCount by remember { mutableIntStateOf(0) }

    DisposableEffect(exoPlayer) {
        if (exoPlayer == null) return@DisposableEffect onDispose {}
        val listener = object : Player.Listener {
            override fun onRenderedFirstFrame() {
                firstFrameReady = true
                hasVideoError = false
                previewCodecRecoveryCount = 0
            }

            override fun onPlayerError(error: PlaybackException) {
                if (isRecoverableMediaCodecError(error.errorCode, collectThrowableMessageChain(error)) &&
                    previewCodecRecoveryCount < 2
                ) {
                    previewCodecRecoveryCount++
                    runCatching {
                        val pos = exoPlayer.currentPosition.coerceAtLeast(0L)
                        exoPlayer.stop()
                        if (pos > 0L) exoPlayer.seekTo(pos)
                        exoPlayer.prepare()
                        exoPlayer.playWhenReady = latestIsVideoPlaying
                    }.onFailure {
                        hasVideoError = true
                        firstFrameReady = false
                    }
                    return
                }
                hasVideoError = true
                firstFrameReady = false
            }
        }
        exoPlayer.addListener(listener)
        onDispose {
            runCatching {
                exoPlayer.removeListener(listener)
                exoPlayer.stop()
                exoPlayer.clearMediaItems()
                exoPlayer.release()
            }
        }
    }

    var isEditorForeground by remember { mutableStateOf(true) }
    val isOverlaySuppressed = com.aurastream.app.ui.components.LocalSuppressModalOverlays.current
    val latestIsOverlaySuppressed by rememberUpdatedState(isOverlaySuppressed)
    val effectiveForeground = isEditorForeground && !isOverlaySuppressed
    var sharedResumePosMs by remember(exoPlayer) { mutableLongStateOf(0L) }

    LaunchedEffect(isOverlaySuppressed, exoPlayer) {
        val p = exoPlayer ?: return@LaunchedEffect
        if (isOverlaySuppressed) {
            runCatching {
                if (p.mediaItemCount > 0 && p.playbackState != Player.STATE_IDLE) {
                    sharedResumePosMs = p.currentPosition.coerceAtLeast(0L)
                    p.pause()
                    p.stop()
                }
            }
        } else if (isEditorForeground) {
            runCatching {
                if (p.mediaItemCount > 0 && p.playbackState == Player.STATE_IDLE) {
                    if (sharedResumePosMs > 0L) p.seekTo(sharedResumePosMs)
                    p.prepare()
                }
                if (latestIsVideoPlaying && p.mediaItemCount > 0) p.play()
            }
        }
    }

    LaunchedEffect(exoPlayer, resolvedStreamUrl, resolvedHeaders, effectiveForeground) {
        if (!effectiveForeground) return@LaunchedEffect
        val player = exoPlayer ?: return@LaunchedEffect
        val bundle = playerBundle ?: return@LaunchedEffect
        val url = resolvedStreamUrl ?: return@LaunchedEffect
        if (url == preparedUrl) return@LaunchedEffect
        preparedUrl = url
        firstFrameReady = false
        hasVideoError = false
        sharedHeaders.set(resolvedHeaders)
        runCatching {
            val mediaSource = buildAuraMediaSource(url, bundle)
            player.volume = 0f
            player.repeatMode = Player.REPEAT_MODE_ONE
            player.playbackParameters = PlaybackParameters(1.0f)
            player.setMediaSource(mediaSource, initialPreviewPosMs)
            player.prepare()
            player.playWhenReady = latestIsVideoPlaying && effectiveForeground
        }.onFailure {
            hasVideoError = true
        }
    }

    LaunchedEffect(exoPlayer, isVideoPlaying, effectiveForeground) {
        exoPlayer?.let { p ->
            runCatching { p.playWhenReady = isVideoPlaying && effectiveForeground }
        }
    }

    LaunchedEffect(exoPlayer, firstFrameReady, isScrubbingVideo, effectiveForeground) {
        val player = exoPlayer ?: return@LaunchedEffect
        if (!effectiveForeground) return@LaunchedEffect
        while (effectiveForeground) {
            if (!isScrubbingVideo) {
                val state = runCatching { player.playbackState }.getOrDefault(Player.STATE_IDLE)
                if (state != Player.STATE_IDLE) {
                    val pos = runCatching { player.currentPosition }.getOrDefault(0L).coerceAtLeast(0L)
                    val dur = runCatching { player.duration }.getOrDefault(0L).let { if (it > 0L) it else 0L }
                    videoPositionMs = pos
                    if (dur > 0L) videoDurationMs = dur
                }
            }
            delay(200L)
        }
    }

    DisposableEffect(lifecycleOwner, exoPlayer) {
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_PAUSE -> {
                    isEditorForeground = false
                    runCatching { exoPlayer?.pause() }
                }
                Lifecycle.Event.ON_STOP -> {
                    isEditorForeground = false
                    runCatching {
                        val p = exoPlayer ?: return@runCatching
                        if (p.mediaItemCount > 0 && p.playbackState != Player.STATE_IDLE) {
                            sharedResumePosMs = p.currentPosition.coerceAtLeast(0L)
                            p.pause()
                            p.stop()
                        }
                    }
                }
                Lifecycle.Event.ON_RESUME -> {
                    isEditorForeground = true
                    if (!latestIsOverlaySuppressed) {
                        runCatching {
                            val p = exoPlayer ?: return@runCatching
                            if (p.mediaItemCount > 0 && p.playbackState == Player.STATE_IDLE) {
                                if (sharedResumePosMs > 0L) p.seekTo(sharedResumePosMs)
                                p.prepare()
                            }
                            if (latestIsVideoPlaying && p.mediaItemCount > 0) p.play()
                        }
                    }
                }
                else -> Unit
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    BoxWithConstraints(
        modifier = Modifier
            .fillMaxSize()
            .background(Color(0xFF05070B))
            .testTag("cc_layout_editor_screen")
    ) {
        // Layer 1: Cover fallback ONLY while video first frame is loading or errored (solid black pillarbox once playing)
        val showCoverFallback = shouldRenderEditorCoverBackdrop(firstFrameReady, hasVideoError)
        if (showCoverFallback) {
            if (!resolvedCoverUrl.isNullOrBlank()) {
                DecryptingCoverImage(
                    coverUrl = resolvedCoverUrl,
                    title = resolvedTitle,
                    seedId = previewVideoId ?: 0,
                    modifier = Modifier.fillMaxSize()
                )
            } else {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .background(
                            Brush.verticalGradient(
                                listOf(Color(0xFF0E1729), Color(0xFF151C2C), Color(0xFF070A12))
                            )
                        )
                )
            }
        }

        val targetResizeMode = androidx.media3.ui.AspectRatioFrameLayout.RESIZE_MODE_FIT
        if (exoPlayer != null && !resolvedStreamUrl.isNullOrBlank()) {
            AndroidView(
                factory = { ctx ->
                    PlayerView(ctx).apply {
                        useController = false
                        resizeMode = targetResizeMode
                        layoutParams = ViewGroup.LayoutParams(
                            ViewGroup.LayoutParams.MATCH_PARENT,
                            ViewGroup.LayoutParams.MATCH_PARENT
                        )
                        player = exoPlayer
                    }
                },
                update = { view ->
                    if (view.player !== exoPlayer) {
                        view.player = exoPlayer
                    }
                    if (view.resizeMode != targetResizeMode) {
                        view.resizeMode = targetResizeMode
                    }
                },
                onReset = { view ->
                    view.player = null
                },
                onRelease = { view ->
                    view.player = null
                },
                modifier = Modifier
                    .fillMaxSize()
                    .alpha(if (firstFrameReady && !hasVideoError) 1f else 0f)
                    .testTag("cc_editor_video_surface")
            )
        }

        if (showCoverFallback) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(
                        Brush.verticalGradient(
                            0.0f to Color(0x9905070B),
                            0.20f to Color(0x2805070B),
                            0.65f to Color(0x2805070B),
                            1.0f to Color(0xCC05070B)
                        )
                    )
            )
        }

        // Layer 2: Non-colliding Ghost Player Chrome Outlines & Portrait Metadata Safe Line
        val safeBottomPaddingDp = resolveEditorSafeBottomPaddingDp(activeOrientation).dp
        if (showPlayerGuides) {
            PlayerGhostChromeGuides(
                isLandscape = activeOrientation == CcOrientationProfile.LANDSCAPE,
                bottomSafePadding = safeBottomPaddingDp,
                modifier = Modifier.fillMaxSize()
            )
        }

        // Dismiss open inspector tab cleanly when tapping the preview stage outside Layer 3/4/5
        if (activeTab != null) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .zIndex(1.2f)
                    .clickable(
                        interactionSource = remember { MutableInteractionSource() },
                        indication = null
                    ) { activeTab = null }
            )
        }

        // Layer 3: Full-screen interactive CC safe area matching PlayerSubtitleOverlays bounds 1:1
        BoxWithConstraints(
            modifier = Modifier
                .fillMaxSize()
                .zIndex(2f)
                .statusBarsPadding()
                .displayCutoutPadding()
                .navigationBarsPadding()
                .padding(
                    start = 14.dp,
                    end = 14.dp,
                    top = 12.dp,
                    bottom = safeBottomPaddingDp
                )
        ) {
            val containerWidthPx = with(density) { maxWidth.toPx() }.coerceAtLeast(1f)
            val containerHeightPx = with(density) { maxHeight.toPx() }.coerceAtLeast(1f)
            val latestContainerWidthPx by rememberUpdatedState(containerWidthPx)
            val latestContainerHeightPx by rememberUpdatedState(containerHeightPx)
            val adaptiveMaxWidth = remember(maxWidth, activeDraft.scale) {
                val baseRatio = 0.86f
                val scaleExpand = ((activeDraft.scale - 1f) * 0.14f).coerceIn(0f, 0.10f)
                val ratio = (baseRatio + scaleExpand).coerceAtMost(0.96f)
                (maxWidth * ratio).coerceIn(220.dp, 540.dp)
            }
            val effectivePreviewDefaultY = defaultPosY

            Canvas(modifier = Modifier.fillMaxSize()) {
                val midX = size.width * defaultPosX
                val defY = size.height * effectivePreviewDefaultY
                // Show snap guide lines ONLY while actively dragging or resizing so the idle preview stays clean
                if (isInteractingWithCc) {
                    drawLine(
                        color = if (snappedCenterX) auraColors.accent.copy(alpha = 0.9f) else Color.White.copy(alpha = 0.24f),
                        start = Offset(midX, 0f),
                        end = Offset(midX, size.height),
                        strokeWidth = if (snappedCenterX) 1.6.dp.toPx() else 0.8.dp.toPx(),
                        cap = StrokeCap.Round
                    )
                    drawLine(
                        color = if (snappedDefaultY) auraColors.accent.copy(alpha = 0.82f) else Color.White.copy(alpha = 0.20f),
                        start = Offset(0f, defY),
                        end = Offset(size.width, defY),
                        strokeWidth = if (snappedDefaultY) 1.5.dp.toPx() else 0.8.dp.toPx(),
                        cap = StrokeCap.Round
                    )
                }
            }

            val pct = (activeDraft.scale * 100f).roundToInt()
            val posXPct = (draftX * 100f).roundToInt()
            val posYPct = (draftY * 100f).roundToInt()
            val profileTag = if (activeOrientation == CcOrientationProfile.PORTRAIT) "P" else "L"
            // Auto-hide coordinate badge kept opposite to the inspector dock so it never overlaps controls
            AnimatedVisibility(
                visible = isInteractingWithCc,
                enter = fadeIn(tween(110)),
                exit = fadeOut(tween(180)),
                modifier = Modifier
                    .align(if (dockAtTop) Alignment.BottomCenter else Alignment.TopCenter)
                    .padding(
                        top = if (dockAtTop) 0.dp else 56.dp,
                        bottom = if (dockAtTop) 12.dp else 0.dp
                    )
            ) {
                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(50))
                        .background(Color(0xE0070B14))
                        .border(
                            0.8.dp,
                            if (snappedCenterX || isInteractingWithCc) dockAccent.copy(alpha = 0.9f)
                            else Color.White.copy(alpha = 0.28f),
                            RoundedCornerShape(50)
                        )
                        .padding(horizontal = 9.dp, vertical = 2.5.dp)
                ) {
                    Text(
                        text = "$profileTag  $pct%  X:$posXPct  Y:$posYPct",
                        fontFamily = JetBrainsMono,
                        fontSize = 10.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = if (snappedCenterX || isInteractingWithCc) dockAccent else Color.White,
                        maxLines = 1
                    )
                }
            }

            val resolvedPreviewY = com.aurastream.app.ui.components.resolveSubtitleOverlayY(
                displayY = draftY,
                isPortraitWithMetadata = (activeOrientation == CcOrientationProfile.PORTRAIT && showPlayerGuides),
                isTransforming = isInteractingWithCc,
                isStatusOnly = false,
                cleanViewMode = !showPlayerGuides
            )
            val latestResolvedPreviewY by rememberUpdatedState(resolvedPreviewY)
            val latestEffectiveDefaultPosY by rememberUpdatedState(effectivePreviewDefaultY)
            val currentAlignment = BiasAlignment(
                horizontalBias = (draftX * 2f - 1f).coerceIn(-1f, 1f),
                verticalBias = (resolvedPreviewY * 2f - 1f).coerceIn(-1f, 1f)
            )
            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(6.dp),
                modifier = Modifier
                    .align(currentAlignment)
                    .pointerInput(config) {
                        val touchSlop = viewConfiguration.touchSlop * 0.4f
                        awaitEachGesture {
                            val firstDown = awaitFirstDown(requireUnconsumed = true)
                            if (isResizingCc) return@awaitEachGesture

                            val orientation = latestActiveOrientation
                            val defX = latestDefaultPosX
                            val defY = latestEffectiveDefaultPosY
                            val startDraft = latestActiveDraft
                            var rawX = startDraft.positionFor(orientation).first
                            var rawY = latestResolvedPreviewY
                            var rawScale = startDraft.scale
                            var gestureEngaged = false
                            var sawMultiTouch = false
                            var prevPressedCount = 1
                            var totalPanX = 0f
                            var totalPanY = 0f
                            var wasSnappedX = abs(rawX - defX) < 0.008f
                            var wasSnappedY = abs(rawY - defY) < 0.008f
                            var wasSnappedScale = abs(rawScale - VoiceSubtitleEngine.DEFAULT_CC_TEXT_SCALE) < 0.008f
                            var hitScaleBoundary = false

                            fun applyPan(pan: Offset) {
                                if (pan == Offset.Zero) return
                                val availW = (latestContainerWidthPx - cueBoxSize.width).coerceAtLeast(1f)
                                val availH = (latestContainerHeightPx - cueBoxSize.height).coerceAtLeast(1f)
                                val (clampedRawX, clampedRawY) = VoiceSubtitleEngine.clampCcPosition(
                                    rawX + pan.x / availW,
                                    rawY + pan.y / availH
                                )
                                rawX = clampedRawX
                                rawY = clampedRawY
                                val (sx, snapX) = VoiceSubtitleEngine.snapCcAxis(rawX, defX)
                                val (sy, snapY) = VoiceSubtitleEngine.snapCcAxis(rawY, latestEffectiveDefaultPosY, threshold = 0.022f)
                                if ((snapX && !wasSnappedX) || (snapY && !wasSnappedY)) {
                                    haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                }
                                wasSnappedX = snapX
                                wasSnappedY = snapY
                                activeDraft = activeDraft.withPosition(orientation, sx, sy)
                            }

                            var completedNormally = false
                            try {
                                do {
                                    val event = awaitPointerEvent()
                                    if (isResizingCc) break
                                    if (event.changes.any { it.isConsumed }) {
                                        if (!gestureEngaged) break
                                    }
                                    val pressedCount = event.changes.count { it.pressed }
                                    if (pressedCount == 0) break

                                    val countChanged = pressedCount != prevPressedCount
                                    prevPressedCount = pressedCount
                                    val zoom = event.calculateZoom()
                                    val pan = if (countChanged) Offset.Zero else event.calculatePan()

                                    if (pressedCount >= 2) {
                                        sawMultiTouch = true
                                        lastTapUpMs = 0L
                                        if (!gestureEngaged) {
                                            gestureEngaged = true
                                            isDraggingCc = true
                                        }
                                        if (zoom.isFinite() && zoom > 0f && abs(zoom - 1f) > 0.001f) {
                                            val unclamped = rawScale * zoom
                                            rawScale = VoiceSubtitleEngine.clampCcTextScale(unclamped)
                                            val (snappedScale, isAtDefault) = VoiceSubtitleEngine.snapCcScaleWithDetent(rawScale)
                                            val atBoundary = unclamped <= VoiceSubtitleEngine.MIN_CC_TEXT_SCALE ||
                                                unclamped >= VoiceSubtitleEngine.MAX_CC_TEXT_SCALE
                                            if ((isAtDefault && !wasSnappedScale) || (atBoundary && !hitScaleBoundary)) {
                                                haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                            }
                                            wasSnappedScale = isAtDefault
                                            hitScaleBoundary = atBoundary
                                            activeDraft = activeDraft.copy(scale = snappedScale)
                                        }
                                        applyPan(pan)
                                        event.changes.forEach { if (it.pressed) it.consume() }
                                    } else {
                                        if (pan != Offset.Zero) {
                                            totalPanX += pan.x
                                            totalPanY += pan.y
                                        }
                                        if (!gestureEngaged && hypot(totalPanX, totalPanY) > touchSlop) {
                                            gestureEngaged = true
                                            lastTapUpMs = 0L
                                            isDraggingCc = true
                                        }
                                        if (gestureEngaged) {
                                            applyPan(pan)
                                        }
                                        event.changes.forEach {
                                            if (it.pressed && (gestureEngaged || it.positionChanged())) {
                                                it.consume()
                                            }
                                        }
                                    }
                                } while (event.changes.any { it.pressed })
                                completedNormally = true
                            } finally {
                                isDraggingCc = false
                                if (completedNormally && gestureEngaged) {
                                    history = history.commit(activeDraft)
                                } else if (completedNormally && !gestureEngaged && !sawMultiTouch) {
                                    val nowMs = SystemClock.uptimeMillis()
                                    if (lastTapUpMs > 0L && nowMs - lastTapUpMs <= 300L) {
                                        lastTapUpMs = 0L
                                        commitDraft(
                                            activeDraft
                                                .withPosition(orientation, defX, defY)
                                                .copy(scale = VoiceSubtitleEngine.DEFAULT_CC_TEXT_SCALE)
                                        )
                                        haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                                    } else {
                                        lastTapUpMs = nowMs
                                    }
                                }
                            }
                        }
                    }
                    .onSizeChanged { cueBoxSize = it }
                    .testTag("cc_editor_draggable_box")
            ) {
                val activePreviewText = remember(useLiveEpisodeText, liveEpisodeCues, videoPositionMs, previewSubtitleOffsetMs, selectedSample) {
                    if (useLiveEpisodeText && liveEpisodeCues.isNotEmpty()) {
                        resolveCcPreviewCueText(
                            cues = liveEpisodeCues,
                            videoPositionMs = videoPositionMs,
                            subtitleOffsetMs = previewSubtitleOffsetMs,
                            fallbackText = selectedSample.text
                        )
                    } else {
                        selectedSample.text
                    }
                }
                val frameColor = if (isInteractingWithCc) auraColors.accent else Color.White.copy(alpha = 0.65f)
                Box(contentAlignment = Alignment.Center) {
                    Box(
                        modifier = Modifier
                            .padding(18.dp)
                            .drawBehind {
                                val stroke = 1.dp.toPx()
                                val bracket = 11.dp.toPx().coerceAtMost(size.minDimension * 0.45f)
                                val w = size.width
                                val h = size.height
                                drawRoundRect(
                                    color = frameColor.copy(alpha = if (isInteractingWithCc) 0.55f else 0.24f),
                                    cornerRadius = CornerRadius(9.dp.toPx()),
                                    style = Stroke(width = stroke)
                                )
                                val bStroke = 2.2.dp.toPx()
                                drawLine(frameColor, Offset(0f, bracket), Offset(0f, 0f), bStroke, StrokeCap.Round)
                                drawLine(frameColor, Offset(0f, 0f), Offset(bracket, 0f), bStroke, StrokeCap.Round)
                                drawLine(frameColor, Offset(w - bracket, 0f), Offset(w, 0f), bStroke, StrokeCap.Round)
                                drawLine(frameColor, Offset(w, 0f), Offset(w, bracket), bStroke, StrokeCap.Round)
                                drawLine(frameColor, Offset(0f, h - bracket), Offset(0f, h), bStroke, StrokeCap.Round)
                                drawLine(frameColor, Offset(0f, h), Offset(bracket, h), bStroke, StrokeCap.Round)
                                drawLine(frameColor, Offset(w - bracket, h), Offset(w, h), bStroke, StrokeCap.Round)
                                drawLine(frameColor, Offset(w, h - bracket), Offset(w, h), bStroke, StrokeCap.Round)
                            }
                            .padding(horizontal = 8.dp, vertical = 6.dp)
                    ) {
                        SubtitleCueSurface(
                            text = activePreviewText,
                            ccTextScale = activeDraft.scale,
                            ccStyle = activeDraft.style,
                            ccBgOpacity = activeDraft.bgOpacity,
                            cinemaShadow = CC_EDITOR_SHADOW,
                            maxLines = 3,
                            modifier = Modifier.widthIn(max = adaptiveMaxWidth)
                        )
                    }

                    // One-thumb bottom-right corner resize handle tracked in root coordinates so caption reflow never oscillates
                    var resizeHandleCoords by remember { mutableStateOf<LayoutCoordinates?>(null) }
                    Box(
                        contentAlignment = Alignment.Center,
                        modifier = Modifier
                            .align(Alignment.BottomEnd)
                            .size(48.dp)
                            .onGloballyPositioned { resizeHandleCoords = it }
                            .pointerInput(config) {
                                awaitEachGesture {
                                    val down = awaitFirstDown(requireUnconsumed = false)
                                    down.consume()
                                    isResizingCc = true
                                    val startDraft = latestActiveDraft
                                    val startScale = startDraft.scale
                                    var currentDraft = startDraft
                                    var wasAtDefault = abs(startScale - VoiceSubtitleEngine.DEFAULT_CC_TEXT_SCALE) < 0.008f
                                    val startRootPos = resizeHandleCoords?.takeIf { it.isAttached }?.localToRoot(down.position)
                                        ?: down.position
                                    try {
                                        while (true) {
                                            val event = awaitPointerEvent()
                                            val change = event.changes.firstOrNull { it.id == down.id }
                                                ?: event.changes.firstOrNull()
                                                ?: break
                                            if (!change.pressed) {
                                                change.consume()
                                                break
                                            }
                                            change.consume()
                                            val curRootPos = resizeHandleCoords?.takeIf { it.isAttached }?.localToRoot(change.position)
                                                ?: change.position
                                            val totalDelta = curRootPos - startRootPos
                                            val deltaScale = ((totalDelta.x + totalDelta.y) * 0.5f) / 220f
                                            val raw = VoiceSubtitleEngine.clampCcTextScale(startScale + deltaScale)
                                            val (snapped, atDefault) = VoiceSubtitleEngine.snapCcScaleWithDetent(raw)
                                            if (atDefault && !wasAtDefault) {
                                                haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                            }
                                            wasAtDefault = atDefault
                                            currentDraft = currentDraft.copy(scale = snapped)
                                            activeDraft = currentDraft
                                        }
                                    } finally {
                                        isResizingCc = false
                                        history = history.commit(currentDraft)
                                    }
                                }
                            }
                            .testTag("cc_editor_resize_handle")
                    ) {
                        Box(
                            contentAlignment = Alignment.Center,
                            modifier = Modifier
                                .size(24.dp)
                                .clip(CircleShape)
                                .background(if (isResizingCc) auraColors.accent else Color(0xEB0B1222))
                                .border(
                                    1.2.dp,
                                    if (isResizingCc) Color.White else auraColors.accent.copy(alpha = 0.9f),
                                    CircleShape
                                )
                        ) {
                            Icon(
                                imageVector = Icons.Default.OpenInFull,
                                contentDescription = stringResource(R.string.cc_editor_resize_handle),
                                tint = if (isResizingCc) auraColors.onAccent else Color.White,
                                modifier = Modifier.size(13.dp)
                            )
                        }
                    }
                }
            }
        }

        // Layer 4: Floating Top Toolbar (Cancel | Guides | Play/Pause | Flip Dock | Undo | Redo | Save)
        BoxWithConstraints(
            modifier = Modifier
                .align(Alignment.TopCenter)
                .zIndex(3f)
                .fillMaxWidth()
                .statusBarsPadding()
                .displayCutoutPadding()
                .windowInsetsPadding(WindowInsets.navigationBars.only(WindowInsetsSides.Horizontal))
                .padding(horizontal = 6.dp, vertical = 8.dp)
        ) {
            val toolbarSizing = remember(maxWidth) { resolveEditorToolbarSizing(maxWidth.value) }
            val isCompactToolbar = toolbarSizing.isCompact
            val buttonSize = toolbarSizing.buttonSizeDp.dp
            val groupSpacing = toolbarSizing.groupSpacingDp.dp
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(groupSpacing)
                ) {
                    EditorCircleButton(
                        icon = Icons.Default.Close,
                        contentDescription = stringResource(R.string.action_cancel),
                        testTag = "cc_editor_cancel",
                        buttonSize = buttonSize,
                        onClick = ::requestExit
                    )
                    EditorCircleButton(
                        icon = Icons.Default.GridOn,
                        contentDescription = stringResource(R.string.cc_editor_toggle_guides),
                        testTag = "cc_editor_guides_toggle",
                        active = showPlayerGuides,
                        buttonSize = buttonSize,
                        onClick = { showPlayerGuides = !showPlayerGuides }
                    )
                    if (exoPlayer != null && firstFrameReady && !hasVideoError) {
                        EditorCircleButton(
                            icon = if (isVideoPlaying) Icons.Default.Pause else Icons.Default.PlayArrow,
                            contentDescription = stringResource(
                                if (isVideoPlaying) R.string.cc_editor_pause_preview else R.string.cc_editor_play_preview
                            ),
                            testTag = "cc_editor_play_pause",
                            buttonSize = buttonSize,
                            onClick = { isVideoPlaying = !isVideoPlaying }
                        )
                    }
                    EditorCircleButton(
                        icon = if (dockAtTop) Icons.Default.KeyboardArrowDown else Icons.Default.KeyboardArrowUp,
                        contentDescription = if (dockAtTop) "Move inspector dock to bottom" else "Move inspector dock to top",
                        testTag = "cc_editor_flip_dock",
                        active = dockAtTop,
                        buttonSize = buttonSize,
                        onClick = {
                            userPinnedDock = true
                            dockAtTop = !dockAtTop
                        }
                    )
                }

                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(groupSpacing)
                ) {
                    EditorCircleButton(
                        icon = Icons.AutoMirrored.Filled.Undo,
                        contentDescription = stringResource(R.string.action_undo),
                        testTag = "cc_editor_undo",
                        enabled = history.canUndo,
                        buttonSize = buttonSize,
                        onClick = {
                            history = history.undo()
                            activeDraft = history.current
                        }
                    )
                    EditorCircleButton(
                        icon = Icons.AutoMirrored.Filled.Redo,
                        contentDescription = stringResource(R.string.action_redo),
                        testTag = "cc_editor_redo",
                        enabled = history.canRedo,
                        buttonSize = buttonSize,
                        onClick = {
                            history = history.redo()
                            activeDraft = history.current
                        }
                    )
                    Surface(
                        onClick = ::saveAndExit,
                        shape = RoundedCornerShape(50),
                        color = auraColors.accent,
                        modifier = Modifier
                            .padding(start = 2.dp)
                            .heightIn(min = buttonSize)
                            .widthIn(min = toolbarSizing.saveMinWidthDp.dp)
                            .testTag("cc_editor_save")
                    ) {
                        Box(
                            modifier = Modifier.padding(horizontal = if (isCompactToolbar) 14.dp else 16.dp),
                            contentAlignment = Alignment.Center
                        ) {
                            Text(
                                text = stringResource(R.string.action_save),
                                fontSize = 13.sp,
                                fontWeight = FontWeight.Bold,
                                color = auraColors.onAccent,
                                maxLines = 1,
                                softWrap = false
                            )
                        }
                    }
                }
            }
        }

        // Layer 5: Compact Non-Blocking Tabbed Inspector Dock (auto-flips opposite to CC so bottom placement is always unobstructed)
        Surface(
            shape = RoundedCornerShape(22.dp),
            color = Color(0xEB0A0F1A),
            border = BorderStroke(0.9.dp, Color.White.copy(alpha = 0.16f)),
            modifier = Modifier
                .align(if (dockAtTop) Alignment.TopCenter else Alignment.BottomCenter)
                .zIndex(if (!isInteractingWithCc) 3.5f else 1.5f)
                .graphicsLayer { alpha = if (isInteractingWithCc) 0.14f else 1f }
                .then(
                    if (dockAtTop) {
                        Modifier
                            .statusBarsPadding()
                            .displayCutoutPadding()
                            .padding(start = 12.dp, end = 12.dp, top = 62.dp, bottom = 6.dp)
                    } else {
                        Modifier
                            .displayCutoutPadding()
                            .navigationBarsPadding()
                            .padding(horizontal = 12.dp, vertical = 8.dp)
                    }
                )
                .widthIn(max = 540.dp)
                .fillMaxWidth()
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 10.dp, vertical = 6.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                // Slim live preview video scrubber (auto-hides whenever an inspector tab is open so caption box stays unobstructed)
                val hasPlayablePreview = exoPlayer != null && firstFrameReady && !hasVideoError && videoDurationMs > 0L
                if (shouldShowEditorVideoScrubber(hasPlayablePreview, activeTab)) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Text(
                            text = formatEditorTimeMs(videoPositionMs),
                            fontFamily = JetBrainsMono,
                            fontSize = 10.sp,
                            color = Color.White.copy(alpha = 0.72f),
                            maxLines = 1
                        )
                        Slider(
                            value = (videoPositionMs.toFloat() / videoDurationMs.toFloat()).coerceIn(0f, 1f),
                            onValueChange = { frac ->
                                isScrubbingVideo = true
                                val targetMs = (frac * videoDurationMs).toLong().coerceIn(0L, videoDurationMs)
                                videoPositionMs = targetMs
                                runCatching { exoPlayer?.seekTo(targetMs) }
                            },
                            onValueChangeFinished = {
                                isScrubbingVideo = false
                            },
                            colors = SliderDefaults.colors(
                                thumbColor = dockAccent,
                                activeTrackColor = dockAccent,
                                inactiveTrackColor = Color.White.copy(alpha = 0.22f)
                            ),
                            modifier = Modifier
                                .weight(1f)
                                .heightIn(min = 48.dp)
                                .testTag("cc_editor_video_scrubber")
                        )
                        Text(
                            text = formatEditorTimeMs(videoDurationMs),
                            fontFamily = JetBrainsMono,
                            fontSize = 10.sp,
                            color = Color.White.copy(alpha = 0.56f),
                            maxLines = 1
                        )
                    }
                }

                // Single active tab strip (opens ONLY one slim panel at a time; bounded & scrollable on compact landscape)
                AnimatedVisibility(
                    visible = activeTab != null && !isInteractingWithCc,
                    enter = fadeIn(tween(130)) + slideInVertically { it / 3 },
                    exit = fadeOut(tween(110)) + slideOutVertically { it / 3 }
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(max = if (isCompactEditorViewport) 168.dp else 280.dp)
                            .verticalScroll(rememberScrollState())
                            .padding(horizontal = 2.dp, vertical = 4.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        when (activeTab) {
                            CcEditorTab.STYLE -> {
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clip(RoundedCornerShape(12.dp))
                                        .background(Color.White.copy(alpha = 0.08f))
                                        .padding(3.dp),
                                    horizontalArrangement = Arrangement.spacedBy(3.dp)
                                ) {
                                    CcStyle.entries.forEach { option ->
                                        val selected = activeDraft.style == option
                                        Surface(
                                            onClick = { commitDraft(activeDraft.copy(style = option)) },
                                            shape = RoundedCornerShape(9.dp),
                                            color = if (selected) auraColors.accent else Color.Transparent,
                                            modifier = Modifier
                                                .weight(1f)
                                                .heightIn(min = 48.dp)
                                                .testTag("cc_editor_style_${option.name.lowercase(Locale.ROOT)}")
                                        ) {
                                            Box(contentAlignment = Alignment.Center) {
                                                Text(
                                                    text = option.label,
                                                    fontSize = 11.5.sp,
                                                    fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                                                    color = if (selected) auraColors.onAccent else Color.White.copy(alpha = 0.85f),
                                                    maxLines = 1
                                                )
                                            }
                                        }
                                    }
                                }
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clip(RoundedCornerShape(12.dp))
                                        .background(Color.White.copy(alpha = 0.06f))
                                        .padding(3.dp),
                                    horizontalArrangement = Arrangement.spacedBy(3.dp)
                                ) {
                                    if (liveEpisodeCues.isNotEmpty()) {
                                        Surface(
                                            onClick = { useLiveEpisodeText = true },
                                            shape = RoundedCornerShape(9.dp),
                                            color = if (useLiveEpisodeText) auraColors.accent.copy(alpha = 0.28f) else Color.Transparent,
                                            modifier = Modifier
                                                .weight(1f)
                                                .heightIn(min = 48.dp)
                                                .testTag("cc_editor_sample_live")
                                        ) {
                                            Box(contentAlignment = Alignment.Center) {
                                                Text(
                                                    text = stringResource(R.string.cc_editor_sample_live),
                                                    fontSize = 11.sp,
                                                    fontWeight = if (useLiveEpisodeText) FontWeight.Bold else FontWeight.Medium,
                                                    color = if (useLiveEpisodeText) dockAccent else Color.White.copy(alpha = 0.72f),
                                                    maxLines = 1
                                                )
                                            }
                                        }
                                    }
                                    CcEditorSample.entries.forEach { sampleOption ->
                                        val selected = !useLiveEpisodeText && selectedSample == sampleOption
                                        Surface(
                                            onClick = {
                                                useLiveEpisodeText = false
                                                selectedSample = sampleOption
                                            },
                                            shape = RoundedCornerShape(9.dp),
                                            color = if (selected) Color.White.copy(alpha = 0.22f) else Color.Transparent,
                                            modifier = Modifier
                                                .weight(1f)
                                                .heightIn(min = 48.dp)
                                                .testTag("cc_editor_sample_${sampleOption.name.lowercase(Locale.ROOT)}")
                                        ) {
                                            Box(contentAlignment = Alignment.Center) {
                                                Text(
                                                    text = sampleOption.label,
                                                    fontSize = 11.sp,
                                                    fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                                                    color = if (selected) Color.White else Color.White.copy(alpha = 0.72f),
                                                    maxLines = 1
                                                )
                                            }
                                        }
                                    }
                                }
                            }
                            CcEditorTab.SIZE -> {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(4.dp)
                                ) {
                                    IconButton(
                                        onClick = {
                                            commitDraft(
                                                activeDraft.copy(
                                                    scale = VoiceSubtitleEngine.clampCcTextScale(activeDraft.scale - CC_SCALE_STEP)
                                                )
                                            )
                                        },
                                        modifier = Modifier.testTag("cc_editor_size_minus")
                                    ) {
                                        Icon(
                                            imageVector = Icons.Default.Remove,
                                            contentDescription = stringResource(R.string.cc_editor_size_decrease),
                                            tint = Color.White,
                                            modifier = Modifier.size(18.dp)
                                        )
                                    }
                                    Slider(
                                        value = activeDraft.scale,
                                        onValueChange = {
                                            activeDraft = activeDraft.copy(scale = VoiceSubtitleEngine.clampCcTextScale(it))
                                        },
                                        onValueChangeFinished = {
                                            history = history.commit(activeDraft)
                                        },
                                        valueRange = VoiceSubtitleEngine.MIN_CC_TEXT_SCALE..VoiceSubtitleEngine.MAX_CC_TEXT_SCALE,
                                        colors = SliderDefaults.colors(
                                            thumbColor = dockAccent,
                                            activeTrackColor = dockAccent,
                                            inactiveTrackColor = Color.White.copy(alpha = 0.2f)
                                        ),
                                        modifier = Modifier
                                            .weight(1f)
                                            .testTag("cc_editor_size_slider")
                                    )
                                    IconButton(
                                        onClick = {
                                            commitDraft(
                                                activeDraft.copy(
                                                    scale = VoiceSubtitleEngine.clampCcTextScale(activeDraft.scale + CC_SCALE_STEP)
                                                )
                                            )
                                        },
                                        modifier = Modifier.testTag("cc_editor_size_plus")
                                    ) {
                                        Icon(
                                            imageVector = Icons.Default.Add,
                                            contentDescription = stringResource(R.string.cc_editor_size_increase),
                                            tint = Color.White,
                                            modifier = Modifier.size(18.dp)
                                        )
                                    }
                                    Text(
                                        text = "${(activeDraft.scale * 100f).roundToInt()}%",
                                        fontFamily = JetBrainsMono,
                                        fontSize = 11.5.sp,
                                        fontWeight = FontWeight.SemiBold,
                                        color = Color.White,
                                        maxLines = 1,
                                        softWrap = false,
                                        modifier = Modifier.widthIn(min = 42.dp)
                                    )
                                }
                            }
                            CcEditorTab.BACKDROP -> {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                                ) {
                                    val coverOn = activeDraft.isCoverHardsubsActive
                                    Surface(
                                        onClick = {
                                            commitDraft(activeDraft.withCoverHardsubsToggle(activeOrientation))
                                            haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                        },
                                        shape = RoundedCornerShape(12.dp),
                                        color = if (coverOn) auraColors.accent else Color.White.copy(alpha = 0.10f),
                                        border = BorderStroke(
                                            0.9.dp,
                                            if (coverOn) auraColors.accent else Color.White.copy(alpha = 0.20f)
                                        ),
                                        modifier = Modifier
                                            .heightIn(min = 48.dp)
                                            .testTag("cc_editor_cover_hardsubs")
                                    ) {
                                        Box(
                                            modifier = Modifier.padding(horizontal = 14.dp),
                                            contentAlignment = Alignment.Center
                                        ) {
                                            Text(
                                                text = stringResource(
                                                    if (coverOn) R.string.cc_editor_cover_hardsubs_active
                                                    else R.string.cc_editor_cover_hardsubs
                                                ),
                                                fontSize = 11.5.sp,
                                                fontWeight = FontWeight.Bold,
                                                color = if (coverOn) auraColors.onAccent else Color.White,
                                                maxLines = 1
                                            )
                                        }
                                    }
                                    Text(
                                        text = stringResource(R.string.cc_editor_cover_hardsubs_hint),
                                        fontSize = 10.5.sp,
                                        color = Color.White.copy(alpha = 0.68f),
                                        maxLines = 2,
                                        overflow = TextOverflow.Ellipsis,
                                        modifier = Modifier.weight(1f)
                                    )
                                }
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                                ) {
                                    Text(
                                        text = stringResource(R.string.cc_editor_label_opacity),
                                        fontSize = 11.5.sp,
                                        fontWeight = FontWeight.Medium,
                                        color = Color.White.copy(alpha = 0.72f),
                                        maxLines = 1,
                                        modifier = Modifier.width(28.dp)
                                    )
                                    Slider(
                                        value = activeDraft.bgOpacity,
                                        onValueChange = {
                                            activeDraft = activeDraft.copy(bgOpacity = clampCcBgOpacity(it))
                                        },
                                        onValueChangeFinished = {
                                            history = history.commit(activeDraft)
                                        },
                                        valueRange = MIN_CC_BG_OPACITY..MAX_CC_BG_OPACITY,
                                        enabled = activeDraft.style != CcStyle.CINEMA,
                                        colors = SliderDefaults.colors(
                                            thumbColor = dockAccent,
                                            activeTrackColor = dockAccent,
                                            inactiveTrackColor = Color.White.copy(alpha = 0.2f)
                                        ),
                                        modifier = Modifier
                                            .weight(1f)
                                            .testTag("cc_editor_opacity_slider")
                                    )
                                    Text(
                                        text = "${(activeDraft.bgOpacity * 100f).roundToInt()}%",
                                        fontFamily = JetBrainsMono,
                                        fontSize = 11.sp,
                                        fontWeight = FontWeight.SemiBold,
                                        color = if (activeDraft.style == CcStyle.CINEMA) Color.White.copy(alpha = 0.4f) else Color.White,
                                        maxLines = 1,
                                        softWrap = false,
                                        modifier = Modifier.widthIn(min = 38.dp)
                                    )
                                }
                            }
                            CcEditorTab.POSITION -> {
                                // Clean 2-pill Orientation selector (zero horizontal label clipping)
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clip(RoundedCornerShape(12.dp))
                                        .background(Color.White.copy(alpha = 0.06f))
                                        .padding(3.dp),
                                    horizontalArrangement = Arrangement.spacedBy(4.dp)
                                ) {
                                    listOf(
                                        CcOrientationProfile.PORTRAIT to stringResource(R.string.cc_editor_orientation_portrait),
                                        CcOrientationProfile.LANDSCAPE to stringResource(R.string.cc_editor_orientation_landscape)
                                    ).forEach { (profile, label) ->
                                        val selected = activeOrientation == profile
                                        Surface(
                                            onClick = { activeOrientation = profile },
                                            shape = RoundedCornerShape(9.dp),
                                            color = if (selected) dockAccent.copy(alpha = 0.24f) else Color.Transparent,
                                            border = if (selected) BorderStroke(0.8.dp, dockAccent) else null,
                                            modifier = Modifier
                                                .weight(1f)
                                                .heightIn(min = 42.dp)
                                                .testTag("cc_editor_orientation_${profile.name.lowercase(Locale.ROOT)}")
                                        ) {
                                            Box(contentAlignment = Alignment.Center) {
                                                Text(
                                                    text = label,
                                                    fontSize = 11.5.sp,
                                                    fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                                                    color = if (selected) dockAccent else Color.White.copy(alpha = 0.80f),
                                                    maxLines = 1
                                                )
                                            }
                                        }
                                    }
                                }
                                // Dedicated Position Presets row (Default lower-third | Bottom edge | Above Title | Upper)
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .horizontalScroll(rememberScrollState()),
                                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                                ) {
                                    CcLayoutPreset.entries.forEach { preset ->
                                        val selected = activeDraft.matchesPreset(preset, activeOrientation)
                                        val presetLabel = when (preset) {
                                            CcLayoutPreset.DEFAULT -> stringResource(R.string.cc_editor_preset_default)
                                            CcLayoutPreset.BOTTOM_SAFE -> stringResource(R.string.cc_editor_preset_bottom)
                                            CcLayoutPreset.ABOVE_TITLE -> stringResource(R.string.cc_editor_preset_above_title)
                                            CcLayoutPreset.UPPER_THIRD -> stringResource(R.string.cc_editor_preset_upper)
                                        }
                                        Surface(
                                            onClick = {
                                                commitDraft(activeDraft.withPreset(preset, activeOrientation))
                                                haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                            },
                                            shape = RoundedCornerShape(10.dp),
                                            color = if (selected) auraColors.accent.copy(alpha = 0.25f) else Color.White.copy(alpha = 0.08f),
                                            border = BorderStroke(
                                                0.8.dp,
                                                if (selected) dockAccent else Color.White.copy(alpha = 0.14f)
                                            ),
                                            modifier = Modifier
                                                .heightIn(min = 48.dp)
                                                .testTag("cc_editor_preset_${preset.name.lowercase(Locale.ROOT)}")
                                        ) {
                                            Box(
                                                modifier = Modifier.padding(horizontal = 13.dp),
                                                contentAlignment = Alignment.Center
                                            ) {
                                                Text(
                                                    text = presetLabel,
                                                    fontSize = 11.5.sp,
                                                    fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                                                    color = if (selected) dockAccent else Color.White.copy(alpha = 0.88f),
                                                    maxLines = 1
                                                )
                                            }
                                        }
                                    }
                                }
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(4.dp, Alignment.CenterHorizontally)
                                ) {
                                    NudgeButton(
                                        icon = Icons.AutoMirrored.Filled.KeyboardArrowLeft,
                                        contentDescription = stringResource(R.string.cc_editor_nudge_left),
                                        testTag = "cc_editor_nudge_left"
                                    ) {
                                        val (nx, ny) = nudgeCcPosition(draftX, draftY, -CC_NUDGE_STEP, 0f)
                                        commitDraft(activeDraft.withPosition(activeOrientation, nx, ny))
                                    }
                                    NudgeButton(
                                        icon = Icons.Default.KeyboardArrowUp,
                                        contentDescription = stringResource(R.string.cc_editor_nudge_up),
                                        testTag = "cc_editor_nudge_up"
                                    ) {
                                        val (nx, ny) = nudgeCcPosition(draftX, draftY, 0f, -CC_NUDGE_STEP)
                                        commitDraft(activeDraft.withPosition(activeOrientation, nx, ny))
                                    }
                                    NudgeButton(
                                        icon = Icons.Default.CenterFocusStrong,
                                        contentDescription = stringResource(R.string.cc_editor_nudge_center),
                                        tint = if (snappedCenterX) dockAccent else Color.White,
                                        testTag = "cc_editor_nudge_center"
                                    ) {
                                        commitDraft(activeDraft.withPosition(activeOrientation, defaultPosX, draftY))
                                        haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                    }
                                    NudgeButton(
                                        icon = Icons.Default.KeyboardArrowDown,
                                        contentDescription = stringResource(R.string.cc_editor_nudge_down),
                                        testTag = "cc_editor_nudge_down"
                                    ) {
                                        val (nx, ny) = nudgeCcPosition(draftX, draftY, 0f, CC_NUDGE_STEP)
                                        commitDraft(activeDraft.withPosition(activeOrientation, nx, ny))
                                    }
                                    NudgeButton(
                                        icon = Icons.AutoMirrored.Filled.KeyboardArrowRight,
                                        contentDescription = stringResource(R.string.cc_editor_nudge_right),
                                        testTag = "cc_editor_nudge_right"
                                    ) {
                                        val (nx, ny) = nudgeCcPosition(draftX, draftY, CC_NUDGE_STEP, 0f)
                                        commitDraft(activeDraft.withPosition(activeOrientation, nx, ny))
                                    }
                                }
                            }
                            null -> Unit
                        }
                    }
                }

                // Always-visible sleek 1-row tab bar (Style | Size | Cover | Move | Reset)
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("cc_editor_panel_toggle"),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    val tabs = listOf(
                        Triple(CcEditorTab.STYLE, Icons.Default.Palette, stringResource(R.string.cc_editor_tab_style)),
                        Triple(CcEditorTab.SIZE, Icons.Default.FormatSize, stringResource(R.string.cc_editor_tab_size)),
                        Triple(CcEditorTab.BACKDROP, Icons.Default.Layers, stringResource(R.string.cc_editor_tab_backdrop)),
                        Triple(CcEditorTab.POSITION, Icons.Default.OpenWith, stringResource(R.string.cc_editor_tab_position))
                    )
                    tabs.forEach { (tab, icon, label) ->
                        val selected = activeTab == tab
                        val highlightCover = tab == CcEditorTab.BACKDROP && activeDraft.isCoverHardsubsActive
                        Surface(
                            onClick = { activeTab = if (activeTab == tab) null else tab },
                            shape = RoundedCornerShape(14.dp),
                            color = when {
                                selected -> auraColors.accent
                                highlightCover -> auraColors.accent.copy(alpha = 0.22f)
                                else -> Color.White.copy(alpha = 0.07f)
                            },
                            modifier = Modifier
                                .weight(1f)
                                .heightIn(min = 48.dp)
                                .testTag("cc_editor_tab_${tab.name.lowercase(Locale.ROOT)}")
                        ) {
                            Column(
                                modifier = Modifier.padding(horizontal = 4.dp, vertical = 4.dp),
                                horizontalAlignment = Alignment.CenterHorizontally,
                                verticalArrangement = Arrangement.Center
                            ) {
                                Icon(
                                    imageVector = icon,
                                    contentDescription = label,
                                    tint = when {
                                        selected -> auraColors.onAccent
                                        highlightCover -> dockAccent
                                        else -> Color.White.copy(alpha = 0.88f)
                                    },
                                    modifier = Modifier.size(16.dp)
                                )
                                Text(
                                    text = label,
                                    fontSize = 10.sp,
                                    fontWeight = if (selected || highlightCover) FontWeight.Bold else FontWeight.Medium,
                                    color = when {
                                        selected -> auraColors.onAccent
                                        highlightCover -> dockAccent
                                        else -> Color.White.copy(alpha = 0.80f)
                                    },
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                        }
                    }
                    EditorCircleButton(
                        icon = Icons.Default.RestartAlt,
                        contentDescription = stringResource(R.string.cc_editor_reset_layout),
                        testTag = "cc_editor_reset",
                        onClick = {
                            commitDraft(CcLayoutDraft())
                            haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                        }
                    )
                }
            }
        }
    }

    if (showDiscardDialog && !com.aurastream.app.ui.components.LocalSuppressModalOverlays.current) {
        AlertDialog(
            onDismissRequest = { showDiscardDialog = false },
            containerColor = auraColors.surface1,
            titleContentColor = auraColors.textPrimary,
            textContentColor = auraColors.textSecondary,
            title = { Text(stringResource(R.string.cc_editor_discard_title)) },
            text = {
                Column(
                    modifier = Modifier.verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Text(stringResource(R.string.cc_editor_discard_message))
                    Spacer(modifier = Modifier.height(4.dp))
                    Button(
                        onClick = {
                            showDiscardDialog = false
                            saveAndExit()
                        },
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 48.dp)
                            .testTag("cc_editor_dialog_save_exit")
                    ) {
                        Text(stringResource(R.string.action_save_and_exit), maxLines = 1)
                    }
                    OutlinedButton(
                        onClick = { showDiscardDialog = false },
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 48.dp)
                            .testTag("cc_editor_dialog_keep")
                    ) {
                        Text(stringResource(R.string.action_keep_editing), maxLines = 1)
                    }
                    TextButton(
                        onClick = {
                            showDiscardDialog = false
                            onClose()
                        },
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 48.dp)
                            .testTag("cc_editor_dialog_discard")
                    ) {
                        Text(
                            text = stringResource(R.string.action_discard),
                            color = MaterialTheme.colorScheme.error,
                            maxLines = 1
                        )
                    }
                }
            },
            confirmButton = {}
        )
    }
}

@Composable
private fun EditorCircleButton(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    contentDescription: String,
    testTag: String,
    active: Boolean = false,
    enabled: Boolean = true,
    tint: Color = Color.White,
    buttonSize: Dp = 48.dp,
    onClick: () -> Unit
) {
    val auraColors = LocalAuraColors.current
    Surface(
        onClick = onClick,
        enabled = enabled,
        shape = CircleShape,
        color = if (active) auraColors.accent else Color(0xBD090D16),
        border = BorderStroke(
            0.9.dp,
            if (active) Color.White.copy(alpha = 0.35f) else Color.White.copy(alpha = if (enabled) 0.2f else 0.08f)
        ),
        modifier = Modifier
            .size(buttonSize)
            .testTag(testTag)
    ) {
        Box(contentAlignment = Alignment.Center) {
            val resolvedTint = if (active) auraColors.onAccent else tint
            Icon(
                imageVector = icon,
                contentDescription = contentDescription,
                tint = resolvedTint.copy(alpha = if (enabled) 1f else 0.35f),
                modifier = Modifier.size(19.dp)
            )
        }
    }
}

@Composable
private fun NudgeButton(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    contentDescription: String,
    testTag: String,
    tint: Color = Color.White,
    onClick: () -> Unit
) {
    Surface(
        onClick = onClick,
        shape = RoundedCornerShape(10.dp),
        color = Color.White.copy(alpha = 0.08f),
        border = BorderStroke(0.6.dp, Color.White.copy(alpha = 0.14f)),
        modifier = Modifier
            .size(48.dp)
            .testTag(testTag)
    ) {
        Box(contentAlignment = Alignment.Center) {
            Icon(
                imageVector = icon,
                contentDescription = contentDescription,
                tint = tint,
                modifier = Modifier.size(18.dp)
            )
        }
    }
}

@Composable
private fun PlayerGhostChromeGuides(
    isLandscape: Boolean,
    bottomSafePadding: Dp,
    modifier: Modifier = Modifier
) {
    val ghostBorder = BorderStroke(0.8.dp, Color.White.copy(alpha = 0.24f))
    val ghostFill = Color.White.copy(alpha = 0.04f)
    Box(
        modifier = modifier
            .statusBarsPadding()
            .displayCutoutPadding()
            .navigationBarsPadding()
    ) {
        if (!isLandscape) {
            // Dashed horizontal hairline showing the portrait Player UI safe ceiling (0.78f inside safe box)
            BoxWithConstraints(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(start = 14.dp, end = 14.dp, top = 12.dp, bottom = bottomSafePadding)
            ) {
                val safeBoxHeight = maxHeight
                val homeDockClearance = (56.dp - bottomSafePadding).coerceAtLeast(0.dp)
                val safeYLine = safeBoxHeight * com.aurastream.app.ui.components.PORTRAIT_METADATA_SAFE_MAX_Y
                val showHomeDockGuide = homeDockClearance > 0.dp &&
                    (safeBoxHeight - homeDockClearance) > safeYLine + 12.dp
                Canvas(modifier = Modifier.fillMaxSize()) {
                    val safeY = size.height * com.aurastream.app.ui.components.PORTRAIT_METADATA_SAFE_MAX_Y
                    drawLine(
                        color = Color.White.copy(alpha = 0.28f),
                        start = Offset(0f, safeY),
                        end = Offset(size.width, safeY),
                        strokeWidth = 1.dp.toPx(),
                        pathEffect = PathEffect.dashPathEffect(floatArrayOf(10f, 8f), 0f)
                    )
                    // Subtle guide showing where the Home tab bottom bar sits (56.dp above nav bar)
                    if (showHomeDockGuide) {
                        val homeDockY = size.height - homeDockClearance.toPx()
                        drawLine(
                            color = Color(0xFF60A5FA).copy(alpha = 0.34f),
                            start = Offset(0f, homeDockY),
                            end = Offset(size.width, homeDockY),
                            strokeWidth = 1.dp.toPx(),
                            pathEffect = PathEffect.dashPathEffect(floatArrayOf(6f, 6f), 0f)
                        )
                    }
                }
                if (showHomeDockGuide) {
                    Text(
                        text = "Home Nav",
                        fontSize = 8.sp,
                        color = Color(0xFF93C5FD).copy(alpha = 0.65f),
                        modifier = Modifier
                            .align(Alignment.BottomStart)
                            .padding(start = 2.dp, bottom = homeDockClearance + 3.dp)
                    )
                }
            }

            Column(
                modifier = Modifier
                    .align(Alignment.BottomEnd)
                    .padding(end = 10.dp, bottom = 112.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                listOf("Fav", "Chat", "Save", "More").forEach { label ->
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        Box(
                            modifier = Modifier
                                .size(28.dp)
                                .clip(CircleShape)
                                .background(ghostFill)
                                .border(ghostBorder, CircleShape)
                        )
                        Text(
                            text = label,
                            fontSize = 8.5.sp,
                            color = Color.White.copy(alpha = 0.42f)
                        )
                    }
                }
            }
        }
    }
}

private fun formatEditorTimeMs(ms: Long): String {
    val totalSec = (ms.coerceAtLeast(0L) / 1000L).toInt()
    val minutes = totalSec / 60
    val seconds = totalSec % 60
    return "$minutes:${seconds.toString().padStart(2, '0')}"
}

internal fun ccPreviewPlayCacheKey(videoId: Int?, epNum: Int): String? =
    videoId?.let { "${it}:${epNum.coerceAtLeast(1)}" }

