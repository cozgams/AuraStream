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
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateZoom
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
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.GridOn
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Remove
import androidx.compose.material.icons.filled.RestartAlt
import androidx.compose.material3.*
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shadow
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChanged
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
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
    var activeOrientation by remember(config) { mutableStateOf(CcOrientationProfile.PORTRAIT) }
    var showPlayerGuides by remember { mutableStateOf(true) }
    var isPanelExpanded by remember { mutableStateOf(false) }
    var isDraggingCc by remember { mutableStateOf(false) }
    var showDiscardDialog by remember { mutableStateOf(false) }
    var selectedSample by remember { mutableStateOf(CcEditorSample.TWO_LINE) }
    var cueBoxSize by remember { mutableStateOf(IntSize.Zero) }
    var lastTapUpMs by remember { mutableLongStateOf(0L) }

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
    val previewKey = previewVideoId?.let { "${it}_$previewEpNum" }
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
            buildLowRamExoPlayer(context.applicationContext, sharedHeaders)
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

    DisposableEffect(exoPlayer) {
        if (exoPlayer == null) return@DisposableEffect onDispose {}
        val listener = object : Player.Listener {
            override fun onRenderedFirstFrame() {
                firstFrameReady = true
                hasVideoError = false
            }

            override fun onPlayerError(error: PlaybackException) {
                hasVideoError = true
                firstFrameReady = false
            }
        }
        exoPlayer.addListener(listener)
        onDispose {
            runCatching {
                exoPlayer.removeListener(listener)
                exoPlayer.release()
            }
        }
    }

    LaunchedEffect(exoPlayer, resolvedStreamUrl, resolvedHeaders) {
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
            player.setMediaSource(mediaSource, 0L)
            player.prepare()
            player.playWhenReady = latestIsVideoPlaying
        }.onFailure {
            hasVideoError = true
        }
    }

    LaunchedEffect(exoPlayer, isVideoPlaying) {
        exoPlayer?.let { p ->
            runCatching { p.playWhenReady = isVideoPlaying }
        }
    }

    DisposableEffect(lifecycleOwner, exoPlayer) {
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_PAUSE -> runCatching { exoPlayer?.pause() }
                Lifecycle.Event.ON_RESUME -> if (latestIsVideoPlaying) runCatching { exoPlayer?.play() }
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
        val expandedDockMaxHeight = (maxHeight - 156.dp).coerceIn(140.dp, 380.dp)
        // Layer 1: Cover fallback + live muted looping video preview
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

        val targetResizeMode = resolveEditorResizeMode(uiState.videoScaleMode)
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
                modifier = Modifier
                    .fillMaxSize()
                    .alpha(if (firstFrameReady && !hasVideoError) 1f else 0f)
                    .testTag("cc_editor_video_surface")
            )
        }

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

        // Layer 2: Toggleable Ghost Player Chrome Outlines
        if (showPlayerGuides) {
            PlayerGhostChromeGuides(
                isLandscape = activeOrientation == CcOrientationProfile.LANDSCAPE,
                modifier = Modifier.fillMaxSize()
            )
        }

        // Layer 3: Full-screen interactive CC safe area
        val bottomDockInset = if (activeOrientation == CcOrientationProfile.LANDSCAPE) 24.dp else 56.dp
        BoxWithConstraints(
            modifier = Modifier
                .fillMaxSize()
                .statusBarsPadding()
                .navigationBarsPadding()
                .padding(
                    start = 14.dp,
                    end = 14.dp,
                    top = 12.dp,
                    bottom = bottomDockInset + 12.dp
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

            Canvas(modifier = Modifier.fillMaxSize()) {
                val midX = size.width * defaultPosX
                val defY = size.height * defaultPosY
                if (isDraggingCc || snappedCenterX) {
                    drawLine(
                        color = if (snappedCenterX) auraColors.accent.copy(alpha = 0.9f) else Color.White.copy(alpha = 0.24f),
                        start = Offset(midX, 0f),
                        end = Offset(midX, size.height),
                        strokeWidth = if (snappedCenterX) 1.6.dp.toPx() else 0.8.dp.toPx(),
                        cap = StrokeCap.Round
                    )
                }
                if (isDraggingCc || snappedDefaultY) {
                    drawLine(
                        color = if (snappedDefaultY) auraColors.accent.copy(alpha = 0.82f) else Color.White.copy(alpha = 0.20f),
                        start = Offset(0f, defY),
                        end = Offset(size.width, defY),
                        strokeWidth = if (snappedDefaultY) 1.5.dp.toPx() else 0.8.dp.toPx(),
                        cap = StrokeCap.Round
                    )
                }
            }

            val currentAlignment = BiasAlignment(
                horizontalBias = (draftX * 2f - 1f).coerceIn(-1f, 1f),
                verticalBias = (draftY * 2f - 1f).coerceIn(-1f, 1f)
            )
            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(6.dp),
                modifier = Modifier
                    .align(currentAlignment)
                    .pointerInput(Unit) {
                        val touchSlop = viewConfiguration.touchSlop * 0.4f
                        awaitEachGesture {
                            val firstDown = awaitFirstDown(requireUnconsumed = true)
                            firstDown.consume()

                            val orientation = latestActiveOrientation
                            val defX = latestDefaultPosX
                            val defY = latestDefaultPosY
                            val startDraft = latestActiveDraft
                            var (rawX, rawY) = startDraft.positionFor(orientation)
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
                                val (sy, snapY) = VoiceSubtitleEngine.snapCcAxis(rawY, defY, threshold = 0.022f)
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
                val pct = (activeDraft.scale * 100f).roundToInt()
                val posXPct = (draftX * 100f).roundToInt()
                val posYPct = (draftY * 100f).roundToInt()
                val profileTag = if (activeOrientation == CcOrientationProfile.PORTRAIT) "P" else "L"
                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(50))
                        .background(Color(0xD9070B14))
                        .border(
                            0.8.dp,
                            if (snappedCenterX || isDraggingCc) auraColors.accent.copy(alpha = 0.9f)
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
                        color = if (snappedCenterX || isDraggingCc) auraColors.accent else Color.White,
                        maxLines = 1
                    )
                }

                val frameColor = if (isDraggingCc || snappedCenterX) auraColors.accent else Color.White
                Box(
                    modifier = Modifier
                        .drawBehind {
                            val stroke = 1.dp.toPx()
                            val bracket = 11.dp.toPx().coerceAtMost(size.minDimension * 0.45f)
                            val w = size.width
                            val h = size.height
                            drawRoundRect(
                                color = frameColor.copy(alpha = if (isDraggingCc) 0.55f else 0.36f),
                                cornerRadius = CornerRadius(9.dp.toPx()),
                                style = Stroke(width = stroke)
                            )
                            val bStroke = 2.4.dp.toPx()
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
                        text = selectedSample.text,
                        ccTextScale = activeDraft.scale,
                        ccStyle = activeDraft.style,
                        ccBgOpacity = activeDraft.bgOpacity,
                        cinemaShadow = CC_EDITOR_SHADOW,
                        maxLines = 3,
                        modifier = Modifier.widthIn(max = adaptiveMaxWidth)
                    )
                }
            }
        }

        // Layer 4: Floating Top Toolbar (Cancel | Guides | Play/Pause | Undo | Redo | Save)
        Row(
            modifier = Modifier
                .align(Alignment.TopCenter)
                .zIndex(3f)
                .fillMaxWidth()
                .statusBarsPadding()
                .padding(horizontal = 8.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(2.dp)
            ) {
                EditorCircleButton(
                    icon = Icons.Default.Close,
                    contentDescription = stringResource(R.string.action_cancel),
                    testTag = "cc_editor_cancel",
                    onClick = ::requestExit
                )
                EditorCircleButton(
                    icon = Icons.Default.GridOn,
                    contentDescription = stringResource(R.string.cc_editor_toggle_guides),
                    testTag = "cc_editor_guides_toggle",
                    active = showPlayerGuides,
                    tint = if (showPlayerGuides) auraColors.accent else Color.White,
                    onClick = { showPlayerGuides = !showPlayerGuides }
                )
                if (exoPlayer != null && firstFrameReady && !hasVideoError) {
                    EditorCircleButton(
                        icon = if (isVideoPlaying) Icons.Default.Pause else Icons.Default.PlayArrow,
                        contentDescription = stringResource(
                            if (isVideoPlaying) R.string.cc_editor_pause_preview else R.string.cc_editor_play_preview
                        ),
                        testTag = "cc_editor_play_pause",
                        onClick = { isVideoPlaying = !isVideoPlaying }
                    )
                }
            }

            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(2.dp)
            ) {
                EditorCircleButton(
                    icon = Icons.AutoMirrored.Filled.Undo,
                    contentDescription = stringResource(R.string.action_undo),
                    testTag = "cc_editor_undo",
                    enabled = history.canUndo,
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
                        .heightIn(min = 48.dp)
                        .testTag("cc_editor_save")
                ) {
                    Box(
                        modifier = Modifier.padding(horizontal = 16.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        Text(
                            text = stringResource(R.string.action_save),
                            fontSize = 13.sp,
                            fontWeight = FontWeight.Bold,
                            color = auraColors.onAccent,
                            maxLines = 1
                        )
                    }
                }
            }
        }

        // Layer 5: Collapsible Free Fire Custom HUD Inspector Dock
        Surface(
            shape = RoundedCornerShape(22.dp),
            color = Color(0xEC0A0F1A),
            border = BorderStroke(0.9.dp, Color.White.copy(alpha = 0.16f)),
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .zIndex(2f)
                .navigationBarsPadding()
                .padding(horizontal = 12.dp, vertical = 10.dp)
                .widthIn(max = 540.dp)
                .fillMaxWidth()
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp, vertical = 6.dp)
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 48.dp)
                        .clickable { isPanelExpanded = !isPanelExpanded }
                        .testTag("cc_editor_panel_toggle"),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = stringResource(R.string.cc_editor_title),
                            fontSize = 13.sp,
                            fontWeight = FontWeight.Bold,
                            color = Color.White,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        Text(
                            text = if (isPanelExpanded && !isDraggingCc) {
                                stringResource(R.string.cc_editor_subtitle_expanded)
                            } else {
                                "${activeDraft.style.label} · ${(activeDraft.scale * 100f).roundToInt()}% · Bg ${(activeDraft.bgOpacity * 100f).roundToInt()}%"
                            },
                            fontSize = 10.5.sp,
                            color = Color.White.copy(alpha = 0.68f),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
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
                    Icon(
                        imageVector = if (isPanelExpanded && !isDraggingCc) Icons.Default.ExpandMore else Icons.Default.ExpandLess,
                        contentDescription = stringResource(
                            if (isPanelExpanded) R.string.cc_editor_collapse_controls else R.string.cc_editor_expand_controls
                        ),
                        tint = Color.White.copy(alpha = 0.85f),
                        modifier = Modifier.size(22.dp)
                    )
                }

                AnimatedVisibility(
                    visible = isPanelExpanded && !isDraggingCc,
                    enter = fadeIn(tween(140)) + slideInVertically { it / 4 },
                    exit = fadeOut(tween(120)) + slideOutVertically { it / 4 }
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(max = expandedDockMaxHeight)
                            .verticalScroll(rememberScrollState())
                            .padding(top = 4.dp, bottom = 6.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        // Orientation profile switcher (Portrait / Landscape)
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(12.dp))
                                .background(Color.White.copy(alpha = 0.08f))
                                .padding(3.dp),
                            horizontalArrangement = Arrangement.spacedBy(3.dp)
                        ) {
                            listOf(
                                CcOrientationProfile.PORTRAIT to stringResource(R.string.cc_editor_orientation_portrait),
                                CcOrientationProfile.LANDSCAPE to stringResource(R.string.cc_editor_orientation_landscape)
                            ).forEach { (profile, label) ->
                                val selected = activeOrientation == profile
                                Surface(
                                    onClick = { activeOrientation = profile },
                                    shape = RoundedCornerShape(9.dp),
                                    color = if (selected) auraColors.accent else Color.Transparent,
                                    modifier = Modifier
                                        .weight(1f)
                                        .heightIn(min = 48.dp)
                                        .testTag("cc_editor_orientation_${profile.name.lowercase()}")
                                ) {
                                    Box(contentAlignment = Alignment.Center) {
                                        Text(
                                            text = label,
                                            fontSize = 11.5.sp,
                                            fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                                            color = if (selected) auraColors.onAccent else Color.White.copy(alpha = 0.84f),
                                            maxLines = 1
                                        )
                                    }
                                }
                            }
                        }

                        // Quick Layout Presets (scrollable cleanly on 320dp phones)
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Text(
                                text = stringResource(R.string.cc_editor_label_preset),
                                fontSize = 11.5.sp,
                                fontWeight = FontWeight.Medium,
                                color = Color.White.copy(alpha = 0.72f),
                                maxLines = 1,
                                modifier = Modifier.width(38.dp)
                            )
                            Row(
                                modifier = Modifier
                                    .weight(1f)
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
                                            if (selected) auraColors.accent else Color.White.copy(alpha = 0.14f)
                                        ),
                                        modifier = Modifier
                                            .heightIn(min = 48.dp)
                                            .testTag("cc_editor_preset_${preset.name.lowercase()}")
                                    ) {
                                        Box(
                                            modifier = Modifier.padding(horizontal = 12.dp),
                                            contentAlignment = Alignment.Center
                                        ) {
                                            Text(
                                                text = presetLabel,
                                                fontSize = 11.5.sp,
                                                fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                                                color = if (selected) auraColors.accent else Color.White.copy(alpha = 0.88f),
                                                maxLines = 1
                                            )
                                        }
                                    }
                                }
                            }
                        }

                        // Style selector
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Text(
                                text = stringResource(R.string.cc_editor_label_style),
                                fontSize = 11.5.sp,
                                fontWeight = FontWeight.Medium,
                                color = Color.White.copy(alpha = 0.72f),
                                modifier = Modifier.width(38.dp)
                            )
                            Row(
                                modifier = Modifier
                                    .weight(1f)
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
                                            .testTag("cc_editor_style_${option.name.lowercase()}")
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
                        }

                        // Size slider + fine -/+ steppers
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(4.dp)
                        ) {
                            Text(
                                text = stringResource(R.string.cc_editor_label_size),
                                fontSize = 11.5.sp,
                                fontWeight = FontWeight.Medium,
                                color = Color.White.copy(alpha = 0.72f),
                                maxLines = 1,
                                modifier = Modifier.width(30.dp)
                            )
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
                                    thumbColor = auraColors.accent,
                                    activeTrackColor = auraColors.accent,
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
                                fontSize = 11.sp,
                                fontWeight = FontWeight.SemiBold,
                                color = Color.White,
                                maxLines = 1,
                                softWrap = false,
                                modifier = Modifier.widthIn(min = 38.dp)
                            )
                        }

                        // Background Opacity slider (applies live to Studio and High Contrast styles)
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
                                modifier = Modifier.width(30.dp)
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
                                    thumbColor = auraColors.accent,
                                    activeTrackColor = auraColors.accent,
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

                        // Precision Nudge D-pad (full 48.dp touch targets for every 320dp+ phone width)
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
                                tint = if (snappedCenterX) auraColors.accent else Color.White,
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

                        // Sample text length selector
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Text(
                                text = stringResource(R.string.cc_editor_label_text),
                                fontSize = 11.5.sp,
                                fontWeight = FontWeight.Medium,
                                color = Color.White.copy(alpha = 0.72f),
                                modifier = Modifier.width(38.dp)
                            )
                            Row(
                                modifier = Modifier
                                    .weight(1f)
                                    .clip(RoundedCornerShape(12.dp))
                                    .background(Color.White.copy(alpha = 0.08f))
                                    .padding(3.dp),
                                horizontalArrangement = Arrangement.spacedBy(3.dp)
                            ) {
                                CcEditorSample.entries.forEach { sampleOption ->
                                    val selected = selectedSample == sampleOption
                                    Surface(
                                        onClick = { selectedSample = sampleOption },
                                        shape = RoundedCornerShape(9.dp),
                                        color = if (selected) Color.White.copy(alpha = 0.22f) else Color.Transparent,
                                        modifier = Modifier
                                            .weight(1f)
                                            .heightIn(min = 48.dp)
                                            .testTag("cc_editor_sample_${sampleOption.name.lowercase()}")
                                    ) {
                                        Box(contentAlignment = Alignment.Center) {
                                            Text(
                                                text = sampleOption.label,
                                                fontSize = 11.5.sp,
                                                fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                                                color = if (selected) Color.White else Color.White.copy(alpha = 0.72f),
                                                maxLines = 1
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    if (showDiscardDialog) {
        AlertDialog(
            onDismissRequest = { showDiscardDialog = false },
            title = { Text(stringResource(R.string.cc_editor_discard_title)) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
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
    onClick: () -> Unit
) {
    val auraColors = LocalAuraColors.current
    Surface(
        onClick = onClick,
        enabled = enabled,
        shape = CircleShape,
        color = if (active) auraColors.accent.copy(alpha = 0.28f) else Color(0xBD090D16),
        border = BorderStroke(
            0.8.dp,
            if (active) auraColors.accent.copy(alpha = 0.85f) else Color.White.copy(alpha = if (enabled) 0.2f else 0.08f)
        ),
        modifier = Modifier
            .size(48.dp)
            .testTag(testTag)
    ) {
        Box(contentAlignment = Alignment.Center) {
            Icon(
                imageVector = icon,
                contentDescription = contentDescription,
                tint = tint.copy(alpha = if (enabled) 1f else 0.35f),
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
    modifier: Modifier = Modifier
) {
    val ghostBorder = BorderStroke(0.8.dp, Color.White.copy(alpha = 0.28f))
    val ghostFill = Color.White.copy(alpha = 0.05f)
    Box(
        modifier = modifier
            .statusBarsPadding()
            .navigationBarsPadding()
    ) {
        if (!isLandscape) {
            Column(
                modifier = Modifier
                    .align(Alignment.BottomEnd)
                    .padding(end = 10.dp, bottom = 128.dp),
                verticalArrangement = Arrangement.spacedBy(14.dp),
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                listOf("Fav", "Chat", "Save", "More").forEach { label ->
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        Box(
                            modifier = Modifier
                                .size(34.dp)
                                .clip(CircleShape)
                                .background(ghostFill)
                                .border(ghostBorder, CircleShape)
                        )
                        Text(
                            text = label,
                            fontSize = 9.sp,
                            color = Color.White.copy(alpha = 0.42f)
                        )
                    }
                }
            }
        }

        Column(
            modifier = Modifier
                .align(Alignment.BottomStart)
                .padding(start = 14.dp, bottom = if (isLandscape) 42.dp else 76.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            Box(
                modifier = Modifier
                    .width(96.dp)
                    .height(12.dp)
                    .clip(RoundedCornerShape(4.dp))
                    .background(ghostFill)
                    .border(ghostBorder, RoundedCornerShape(4.dp))
            )
            Box(
                modifier = Modifier
                    .width(190.dp)
                    .height(16.dp)
                    .clip(RoundedCornerShape(4.dp))
                    .background(ghostFill)
                    .border(ghostBorder, RoundedCornerShape(4.dp))
            )
            Box(
                modifier = Modifier
                    .width(142.dp)
                    .height(26.dp)
                    .clip(RoundedCornerShape(50))
                    .background(ghostFill)
                    .border(ghostBorder, RoundedCornerShape(50))
            )
        }
    }
}
