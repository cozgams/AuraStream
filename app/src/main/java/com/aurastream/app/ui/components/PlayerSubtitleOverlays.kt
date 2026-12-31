package com.aurastream.app.ui.components

import android.os.SystemClock
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.SizeTransform
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.displayCutoutPadding
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ClosedCaption
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.BiasAlignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shadow
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChanged
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.text.PlatformTextStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.aurastream.app.data.CcStyle
import com.aurastream.app.data.EpisodeSubtitleTrack
import com.aurastream.app.data.VoiceSubtitleEngine
import com.aurastream.app.ui.theme.JetBrainsMono
import com.aurastream.app.ui.theme.LocalAuraColors
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.roundToInt

internal const val PORTRAIT_METADATA_SAFE_MAX_Y = 0.57f

internal fun resolveSubtitleOverlayY(
    displayY: Float,
    isPortraitWithMetadata: Boolean,
    isTransforming: Boolean,
    isStatusOnly: Boolean,
    cleanViewMode: Boolean
): Float {
    if (isTransforming) return displayY
    if (isStatusOnly && !cleanViewMode) return displayY.coerceAtMost(PORTRAIT_METADATA_SAFE_MAX_Y)
    if (isPortraitWithMetadata) return displayY.coerceAtMost(PORTRAIT_METADATA_SAFE_MAX_Y)
    return displayY
}

/**
 * Direct-touch broadcast-grade closed-caption overlay.
 * Supports simultaneous pinch-to-zoom resizing, free drag positioning with magnetic snap guides,
 * and double-tap reset directly on the live subtitle with zero modal edit mode.
 * This App Created by AAA. All rights reserved.
 */
@Composable
fun InteractiveSubtitleOverlay(
    subtitleTrack: EpisodeSubtitleTrack,
    activePosMs: Long,
    cleanViewMode: Boolean,
    cinemaShadow: Shadow,
    ccTextScale: Float,
    ccStyle: CcStyle,
    ccPosX: Float,
    ccPosY: Float,
    ccBgOpacity: Float = 0.80f,
    bottomDockOffset: Dp,
    defaultPosX: Float = VoiceSubtitleEngine.DEFAULT_CC_POS_X,
    defaultPosY: Float = VoiceSubtitleEngine.DEFAULT_CC_POS_Y,
    precomputedActiveCue: com.aurastream.app.data.SubtitleCue? = null,
    usePrecomputedActiveCue: Boolean = false,
    onGestureActiveChanged: (Boolean) -> Unit,
    onCommitTransform: (x: Float, y: Float, scale: Float) -> Unit,
    onResetTransform: () -> Unit,
    modifier: Modifier = Modifier
) {
    val auraColors = LocalAuraColors.current
    val haptic = LocalHapticFeedback.current
    val density = LocalDensity.current
    val scope = rememberCoroutineScope()

    val activeCue = if (usePrecomputedActiveCue) {
        precomputedActiveCue
    } else {
        remember(subtitleTrack.cues, activePosMs) {
            VoiceSubtitleEngine.findActiveCue(subtitleTrack.cues, activePosMs)
        }
    }

    val captionText: String? = when {
        activeCue != null -> activeCue.text
        subtitleTrack.hasBuiltInEnglishCc && subtitleTrack.cues.isEmpty() -> null
        subtitleTrack.isGenerating && subtitleTrack.cues.isEmpty() -> {
            val langPart = subtitleTrack.detectedLanguage.takeIf { it.isNotBlank() }
            val progressSuffix = if (subtitleTrack.totalChunks > 0 && subtitleTrack.completedChunks > 0) {
                " (${subtitleTrack.completedChunks}/${subtitleTrack.totalChunks})"
            } else {
                ""
            }
            if (langPart != null) {
                "Detected $langPart · Translating to English CC$progressSuffix"
            } else {
                "Detecting voice language for English CC$progressSuffix"
            }
        }
        !cleanViewMode && !subtitleTrack.errorMessage.isNullOrBlank() && subtitleTrack.cues.isEmpty() -> {
            subtitleTrack.errorMessage
        }
        else -> null
    }
    val isStatusOnly = activeCue == null

    val (clampedPropX, clampedPropY) = remember(ccPosX, ccPosY) {
        VoiceSubtitleEngine.clampCcPosition(ccPosX, ccPosY)
    }
    val clampedPropScale = remember(ccTextScale) {
        VoiceSubtitleEngine.clampCcTextScale(ccTextScale)
    }

    var isTransforming by remember { mutableStateOf(false) }
    var lastGestureCaptionText by remember { mutableStateOf<String?>(null) }
    if (!isTransforming && !captionText.isNullOrBlank() && !isStatusOnly) {
        lastGestureCaptionText = captionText
    }
    val effectiveCaptionText = if (isTransforming) (captionText ?: lastGestureCaptionText) else captionText
    var showTransformHud by remember { mutableStateOf(false) }
    var resetFlashActive by remember { mutableStateOf(false) }
    var draftX by remember { mutableFloatStateOf(clampedPropX) }
    var draftY by remember { mutableFloatStateOf(clampedPropY) }
    var draftScale by remember { mutableFloatStateOf(clampedPropScale) }
    var snappedCenterX by remember { mutableStateOf(abs(clampedPropX - defaultPosX) < 0.008f) }
    var snappedDefaultY by remember { mutableStateOf(abs(clampedPropY - defaultPosY) < 0.008f) }
    var cueBoxSize by remember { mutableStateOf(IntSize.Zero) }
    var hudHideJob by remember { mutableStateOf<Job?>(null) }
    var lastTapUpMs by remember { mutableLongStateOf(0L) }
    var lastScaleFeedbackBucket by remember { mutableIntStateOf((clampedPropScale * 10f).roundToInt()) }

    val latestOnGestureActiveChanged by rememberUpdatedState(onGestureActiveChanged)
    val latestOnCommitTransform by rememberUpdatedState(onCommitTransform)
    val latestOnResetTransform by rememberUpdatedState(onResetTransform)
    val latestDefaultPosX by rememberUpdatedState(defaultPosX)
    val latestDefaultPosY by rememberUpdatedState(defaultPosY)
    val latestClampedPropX by rememberUpdatedState(clampedPropX)
    val latestClampedPropY by rememberUpdatedState(clampedPropY)
    val latestClampedPropScale by rememberUpdatedState(clampedPropScale)

    LaunchedEffect(clampedPropX, clampedPropY, clampedPropScale, defaultPosX, defaultPosY, isTransforming) {
        if (!isTransforming) {
            draftX = clampedPropX
            draftY = clampedPropY
            draftScale = clampedPropScale
            snappedCenterX = abs(clampedPropX - defaultPosX) < 0.008f
            snappedDefaultY = abs(clampedPropY - defaultPosY) < 0.008f
        }
    }

    DisposableEffect(Unit) {
        onDispose {
            hudHideJob?.cancel()
            latestOnGestureActiveChanged(false)
        }
    }

    fun scheduleHudAutoHide(delayMs: Long = 950L) {
        hudHideJob?.cancel()
        hudHideJob = scope.launch {
            delay(delayMs)
            showTransformHud = false
            resetFlashActive = false
        }
    }

    val displayX = if (isTransforming) draftX else clampedPropX
    val displayY = if (isTransforming) draftY else clampedPropY
    val displayScale = if (isTransforming) draftScale else clampedPropScale

    BoxWithConstraints(
        modifier = modifier
            .fillMaxSize()
            .statusBarsPadding()
            .displayCutoutPadding()
            .navigationBarsPadding()
            .padding(
                start = 14.dp,
                end = 14.dp,
                top = 12.dp,
                bottom = bottomDockOffset + 12.dp
            )
    ) {
        val containerWidthPx = with(density) { maxWidth.toPx() }.coerceAtLeast(1f)
        val containerHeightPx = with(density) { maxHeight.toPx() }.coerceAtLeast(1f)
        val latestContainerWidthPx by rememberUpdatedState(containerWidthPx)
        val latestContainerHeightPx by rememberUpdatedState(containerHeightPx)
        val adaptiveMaxWidth = remember(maxWidth, displayScale, cleanViewMode) {
            val baseRatio = if (cleanViewMode) 0.92f else 0.86f
            val scaleExpand = ((displayScale - 1f) * 0.14f).coerceIn(0f, 0.10f)
            val ratio = (baseRatio + scaleExpand).coerceAtMost(0.96f)
            (maxWidth * ratio).coerceIn(220.dp, 540.dp)
        }

        val isPortraitWithMetadata = !cleanViewMode && maxHeight > maxWidth
        val effectiveDefaultPosY = if (isPortraitWithMetadata) {
            minOf(latestDefaultPosY, PORTRAIT_METADATA_SAFE_MAX_Y)
        } else {
            latestDefaultPosY
        }
        val latestEffectiveDefaultPosY by rememberUpdatedState(effectiveDefaultPosY)

        // Whisper-thin magnetic snap guides visible strictly while dragging or pinching
        if (isTransforming) {
            Canvas(modifier = Modifier.fillMaxSize()) {
                val midX = size.width * latestDefaultPosX
                val defY = size.height * effectiveDefaultPosY
                drawLine(
                    color = if (snappedCenterX) auraColors.accent.copy(alpha = 0.82f) else Color.White.copy(alpha = 0.16f),
                    start = Offset(midX, 0f),
                    end = Offset(midX, size.height),
                    strokeWidth = if (snappedCenterX) 1.6.dp.toPx() else 0.8.dp.toPx(),
                    cap = StrokeCap.Round
                )
                drawLine(
                    color = if (snappedDefaultY) auraColors.accent.copy(alpha = 0.72f) else Color.White.copy(alpha = 0.13f),
                    start = Offset(0f, defY),
                    end = Offset(size.width, defY),
                    strokeWidth = if (snappedDefaultY) 1.5.dp.toPx() else 0.8.dp.toPx(),
                    cap = StrokeCap.Round
                )
            }
        }

        // Auto-fading live numeric badge overlaid at top center so drag/pinch never shifts caption height
        AnimatedVisibility(
            visible = showTransformHud && !isStatusOnly && !effectiveCaptionText.isNullOrBlank(),
            enter = fadeIn(tween(110)),
            exit = fadeOut(tween(240)),
            modifier = Modifier
                .align(Alignment.TopCenter)
                .padding(top = 56.dp)
        ) {
            val pct = (displayScale * 100f).roundToInt()
            val hudText = when {
                resetFlashActive -> "Reset · 100%"
                snappedCenterX && snappedDefaultY -> "$pct% · Default"
                snappedCenterX -> "$pct% · Center"
                else -> "$pct% · Pinch / Drag"
            }
            SurfacePillHud(
                text = hudText,
                accentBorder = snappedCenterX || resetFlashActive,
                accentColor = auraColors.accent
            )
        }

        if (!effectiveCaptionText.isNullOrBlank()) {
            val resolvedX = if (isStatusOnly && !isTransforming && !cleanViewMode) 0.44f else displayX
            val resolvedY = resolveSubtitleOverlayY(
                displayY = displayY,
                isPortraitWithMetadata = isPortraitWithMetadata,
                isTransforming = isTransforming,
                isStatusOnly = isStatusOnly,
                cleanViewMode = cleanViewMode
            )
            val latestResolvedY by rememberUpdatedState(resolvedY)
            val currentAlignment = BiasAlignment(
                horizontalBias = (resolvedX * 2f - 1f).coerceIn(-1f, 1f),
                verticalBias = (resolvedY * 2f - 1f).coerceIn(-1f, 1f)
            )
            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(6.dp),
                modifier = Modifier
                    .align(currentAlignment)
                    .then(
                        if (isStatusOnly && !isTransforming && !cleanViewMode) {
                            Modifier.padding(end = 68.dp)
                        } else {
                            Modifier
                        }
                    )
                    .then(
                        if (!isStatusOnly || isTransforming) {
                            Modifier
                                .pointerInput(Unit) {
                                    val touchSlop = viewConfiguration.touchSlop * 0.55f
                                    awaitEachGesture {
                                        val down = awaitFirstDown(requireUnconsumed = true)
                                        down.consume()
                                        hudHideJob?.cancel()
                                        latestOnGestureActiveChanged(true)

                                        var rawX = draftX
                                        var rawY = latestResolvedY
                                        var rawScale = draftScale
                                        var gestureEngaged = false
                                        var sawMultiTouch = false
                                        var prevPressedCount = 1
                                        var totalPanX = 0f
                                        var totalPanY = 0f
                                        var wasSnappedX = abs(rawX - latestDefaultPosX) < 0.008f
                                        var wasSnappedY = abs(rawY - latestEffectiveDefaultPosY) < 0.008f
                                        var wasSnappedScale = abs(rawScale - VoiceSubtitleEngine.DEFAULT_CC_TEXT_SCALE) < 0.008f
                                        var hitScaleBoundary = false
                                        lastScaleFeedbackBucket = (rawScale * 10f).roundToInt()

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
                                            val (sx, snapX) = VoiceSubtitleEngine.snapCcAxis(
                                                rawX,
                                                latestDefaultPosX
                                            )
                                            val (sy, snapY) = VoiceSubtitleEngine.snapCcAxis(
                                                rawY,
                                                latestEffectiveDefaultPosY,
                                                threshold = 0.022f
                                            )
                                            if ((snapX && !wasSnappedX) || (snapY && !wasSnappedY)) {
                                                haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                            }
                                            wasSnappedX = snapX
                                            wasSnappedY = snapY
                                            snappedCenterX = snapX
                                            snappedDefaultY = snapY
                                            draftX = sx
                                            draftY = sy
                                        }

                                        var completedNormally = false
                                        try {
                                            do {
                                                val event = awaitPointerEvent()
                                                val pressedChanges = event.changes.filter { it.pressed }
                                                val pressedCount = pressedChanges.size
                                                if (pressedCount == 0) {
                                                    event.changes.forEach { it.consume() }
                                                    break
                                                }

                                                val countChanged = pressedCount != prevPressedCount
                                                prevPressedCount = pressedCount
                                                val zoom = event.calculateZoom()
                                                // Skip centroid jump on the single frame a finger lands or lifts
                                                val pan = if (countChanged) Offset.Zero else event.calculatePan()

                                                if (pressedCount >= 2) {
                                                    sawMultiTouch = true
                                                    lastTapUpMs = 0L
                                                    if (!gestureEngaged) {
                                                        gestureEngaged = true
                                                        draftY = rawY
                                                        isTransforming = true
                                                        showTransformHud = true
                                                        resetFlashActive = false
                                                    }
                                                    if (zoom.isFinite() && zoom > 0f && abs(zoom - 1f) > 0.001f) {
                                                        val unclamped = rawScale * zoom
                                                        rawScale = VoiceSubtitleEngine.clampCcTextScale(unclamped)
                                                        val (snappedScale, isAtDefault) = VoiceSubtitleEngine.snapCcScaleWithDetent(rawScale)
                                                        val atBoundary = unclamped <= VoiceSubtitleEngine.MIN_CC_TEXT_SCALE ||
                                                            unclamped >= VoiceSubtitleEngine.MAX_CC_TEXT_SCALE
                                                        val feedbackBucket = (snappedScale * 10f).roundToInt()
                                                        if ((isAtDefault && !wasSnappedScale) || (atBoundary && !hitScaleBoundary)) {
                                                            haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                                        }
                                                        wasSnappedScale = isAtDefault
                                                        hitScaleBoundary = atBoundary
                                                        lastScaleFeedbackBucket = feedbackBucket
                                                        draftScale = snappedScale
                                                    }
                                                    applyPan(pan)
                                                    event.changes.forEach { it.consume() }
                                                } else {
                                                    if (pan != Offset.Zero) {
                                                        totalPanX += pan.x
                                                        totalPanY += pan.y
                                                    }
                                                    if (!gestureEngaged && hypot(totalPanX, totalPanY) > touchSlop) {
                                                        gestureEngaged = true
                                                        lastTapUpMs = 0L
                                                        isTransforming = true
                                                        showTransformHud = true
                                                        resetFlashActive = false
                                                    }
                                                    if (gestureEngaged) {
                                                        applyPan(pan)
                                                    }
                                                    event.changes.forEach { it.consume() }
                                                }
                                            } while (event.changes.any { it.pressed })
                                            completedNormally = true
                                        } finally {
                                            latestOnGestureActiveChanged(false)
                                            if (gestureEngaged) {
                                                if (completedNormally) {
                                                    latestOnCommitTransform(draftX, draftY, draftScale)
                                                    isTransforming = false
                                                    scheduleHudAutoHide(900L)
                                                } else {
                                                    draftX = latestClampedPropX
                                                    draftY = latestClampedPropY
                                                    draftScale = latestClampedPropScale
                                                    isTransforming = false
                                                    showTransformHud = false
                                                    resetFlashActive = false
                                                }
                                            } else if (completedNormally && !sawMultiTouch) {
                                                val nowMs = SystemClock.uptimeMillis()
                                                if (lastTapUpMs > 0L && nowMs - lastTapUpMs <= 300L) {
                                                    lastTapUpMs = 0L
                                                    draftX = latestDefaultPosX
                                                    draftY = latestDefaultPosY
                                                    draftScale = VoiceSubtitleEngine.DEFAULT_CC_TEXT_SCALE
                                                    snappedCenterX = true
                                                    snappedDefaultY = true
                                                    resetFlashActive = true
                                                    showTransformHud = true
                                                    haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                                                    latestOnResetTransform()
                                                    scheduleHudAutoHide(1100L)
                                                } else {
                                                    lastTapUpMs = nowMs
                                                    resetFlashActive = false
                                                    showTransformHud = true
                                                    scheduleHudAutoHide(950L)
                                                }
                                            }
                                        }
                                    }
                                }
                        } else {
                            Modifier
                        }
                    )
                    .onSizeChanged { cueBoxSize = it }
            ) {
                // Invisible grab margin so even compact 65% captions are effortless to pinch with 2 fingers
                Box(
                    modifier = Modifier
                        .then(
                            if (!isStatusOnly && showTransformHud) {
                                val frameColor = if (snappedCenterX || resetFlashActive) {
                                    auraColors.accent
                                } else {
                                    Color.White.copy(alpha = 0.78f)
                                }
                                Modifier
                                    .drawBehind {
                                        val stroke = 1.dp.toPx()
                                        val bracket = 9.dp.toPx().coerceAtMost(size.minDimension * 0.45f)
                                        val w = size.width
                                        val h = size.height
                                        // Subtle precision frame
                                        drawRoundRect(
                                            color = frameColor.copy(alpha = 0.34f),
                                            cornerRadius = androidx.compose.ui.geometry.CornerRadius(8.dp.toPx()),
                                            style = Stroke(width = stroke)
                                        )
                                        val bStroke = 2.dp.toPx()
                                        // 4 crisp corner brackets
                                        drawLine(frameColor, Offset(0f, bracket), Offset(0f, 0f), bStroke, StrokeCap.Round)
                                        drawLine(frameColor, Offset(0f, 0f), Offset(bracket, 0f), bStroke, StrokeCap.Round)
                                        drawLine(frameColor, Offset(w - bracket, 0f), Offset(w, 0f), bStroke, StrokeCap.Round)
                                        drawLine(frameColor, Offset(w, 0f), Offset(w, bracket), bStroke, StrokeCap.Round)
                                        drawLine(frameColor, Offset(0f, h - bracket), Offset(0f, h), bStroke, StrokeCap.Round)
                                        drawLine(frameColor, Offset(0f, h), Offset(bracket, h), bStroke, StrokeCap.Round)
                                        drawLine(frameColor, Offset(w - bracket, h), Offset(w, h), bStroke, StrokeCap.Round)
                                        drawLine(frameColor, Offset(w, h - bracket), Offset(w, h), bStroke, StrokeCap.Round)
                                    }
                                    .padding(horizontal = 6.dp, vertical = 4.dp)
                            } else if (!isStatusOnly) {
                                Modifier.padding(horizontal = 6.dp, vertical = 4.dp)
                            } else {
                                Modifier
                            }
                        )
                        .testTag("cc_interactive_hitbox"),
                    contentAlignment = Alignment.Center
                ) {
                    YouTubeStyleSubtitleOverlay(
                        subtitleTrack = subtitleTrack,
                        activePosMs = activePosMs,
                        cleanViewMode = cleanViewMode,
                        cinemaShadow = cinemaShadow,
                        ccTextScale = displayScale,
                        ccStyle = ccStyle,
                        ccBgOpacity = ccBgOpacity,
                        maxWidthOverride = adaptiveMaxWidth,
                        overrideCaptionText = if (isTransforming) effectiveCaptionText else null,
                        precomputedActiveCue = activeCue,
                        usePrecomputedActiveCue = usePrecomputedActiveCue
                    )
                }
            }
        }
    }
}

@Composable
private fun SurfacePillHud(
    text: String,
    accentBorder: Boolean,
    accentColor: Color
) {
    val shape = RoundedCornerShape(percent = 50)
    Box(
        modifier = Modifier
            .clip(shape)
            .background(Color(0xD9070B14))
            .border(
                width = 0.8.dp,
                color = if (accentBorder) accentColor.copy(alpha = 0.85f) else Color.White.copy(alpha = 0.22f),
                shape = shape
            )
            .padding(horizontal = 10.dp, vertical = 3.dp)
            .testTag("cc_transform_hud_badge")
    ) {
        Text(
            text = text,
            fontFamily = JetBrainsMono,
            fontSize = 10.sp,
            fontWeight = FontWeight.SemiBold,
            color = if (accentBorder) accentColor else Color.White.copy(alpha = 0.94f),
            maxLines = 1
        )
    }
}

@Composable
fun YouTubeStyleSubtitleOverlay(
    subtitleTrack: EpisodeSubtitleTrack,
    activePosMs: Long,
    cleanViewMode: Boolean,
    cinemaShadow: Shadow,
    ccTextScale: Float = VoiceSubtitleEngine.DEFAULT_CC_TEXT_SCALE,
    ccStyle: CcStyle = CcStyle.STUDIO,
    ccBgOpacity: Float = 0.80f,
    maxWidthOverride: Dp? = null,
    overrideCaptionText: String? = null,
    precomputedActiveCue: com.aurastream.app.data.SubtitleCue? = null,
    usePrecomputedActiveCue: Boolean = false,
    modifier: Modifier = Modifier
) {
    val auraColors = LocalAuraColors.current
    val activeCue = if (usePrecomputedActiveCue) {
        precomputedActiveCue
    } else {
        remember(subtitleTrack.cues, activePosMs) {
            VoiceSubtitleEngine.findActiveCue(subtitleTrack.cues, activePosMs)
        }
    }

    val captionText: String? = when {
        !overrideCaptionText.isNullOrBlank() -> overrideCaptionText
        activeCue != null -> activeCue.text
        subtitleTrack.isGenerating && subtitleTrack.cues.isEmpty() -> {
            val langPart = subtitleTrack.detectedLanguage.takeIf { it.isNotBlank() }
            val progressSuffix = if (subtitleTrack.totalChunks > 0 && subtitleTrack.completedChunks > 0) {
                " (${subtitleTrack.completedChunks}/${subtitleTrack.totalChunks})"
            } else {
                ""
            }
            if (langPart != null) {
                "Detected $langPart · Translating to English CC$progressSuffix"
            } else {
                "Detecting voice language for English CC$progressSuffix"
            }
        }
        !cleanViewMode && !subtitleTrack.errorMessage.isNullOrBlank() && subtitleTrack.cues.isEmpty() -> {
            subtitleTrack.errorMessage
        }
        else -> null
    }
    val isStatusOnly = overrideCaptionText.isNullOrBlank() && activeCue == null

    AnimatedContent(
        targetState = captionText to isStatusOnly,
        contentAlignment = Alignment.BottomCenter,
        transitionSpec = {
            (fadeIn(animationSpec = tween(55)) togetherWith fadeOut(animationSpec = tween(42)))
                .using(SizeTransform(clip = false) { _, _ -> tween(65) })
        },
        modifier = modifier,
        label = "youtube_cc_cue_transition"
    ) { (text, statusOnly) ->
        if (!text.isNullOrBlank()) {
            if (statusOnly) {
                val cueShape = RoundedCornerShape(percent = 50)
                Box(
                    modifier = Modifier
                        .padding(horizontal = if (cleanViewMode) 20.dp else 10.dp)
                        .widthIn(max = if (cleanViewMode) 310.dp else 258.dp)
                        .clip(cueShape)
                        .background(Color(0xB807090F))
                        .border(BorderStroke(0.5.dp, Color.White.copy(alpha = 0.14f)), cueShape)
                        .padding(horizontal = 12.dp, vertical = 5.dp)
                        .testTag("youtube_cc_overlay"),
                    contentAlignment = Alignment.Center
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        val darkPillAccent = androidx.compose.ui.graphics.lerp(auraColors.accent, Color.White, 0.42f)
                        Icon(
                            imageVector = Icons.Default.ClosedCaption,
                            contentDescription = null,
                            tint = if (subtitleTrack.isGenerating) darkPillAccent else Color(0xFFFFB020),
                            modifier = Modifier.size(14.dp)
                        )
                        Text(
                            text = text,
                            style = TextStyle(
                                fontSize = 11.5.sp,
                                lineHeight = 14.5.sp,
                                fontWeight = FontWeight.Medium,
                                color = Color.White.copy(alpha = 0.92f),
                                platformStyle = PlatformTextStyle(includeFontPadding = false),
                                shadow = cinemaShadow
                            ),
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.testTag("youtube_cc_status_text")
                        )
                    }
                }
            } else {
                val maxWidthDp = maxWidthOverride ?: if (cleanViewMode) 340.dp else 306.dp
                val horizontalMargin = if (cleanViewMode) 4.dp else 6.dp
                SubtitleCueSurface(
                    text = text,
                    ccTextScale = ccTextScale,
                    ccStyle = ccStyle,
                    ccBgOpacity = ccBgOpacity,
                    cinemaShadow = cinemaShadow,
                    maxLines = 3,
                    modifier = Modifier
                        .padding(horizontal = horizontalMargin)
                        .widthIn(max = maxWidthDp)
                        .testTag("youtube_cc_overlay"),
                    textModifier = Modifier.testTag("youtube_cc_cue_text")
                )
            }
        }
    }
}

/**
 * Shared broadcast-grade caption pill / frameless outlined text renderer used across
 * live playback and Settings preview with continuous vector typography scaling.
 */
@Composable
fun SubtitleCueSurface(
    text: String,
    ccTextScale: Float,
    ccStyle: CcStyle,
    ccBgOpacity: Float = 0.80f,
    cinemaShadow: Shadow,
    maxLines: Int = 2,
    modifier: Modifier = Modifier,
    textModifier: Modifier = Modifier
) {
    val density = LocalDensity.current
    val safeScale = VoiceSubtitleEngine.clampCcTextScale(ccTextScale)
    val safeOpacity = if (ccBgOpacity.isFinite()) ccBgOpacity.coerceIn(0f, 1f) else 0.80f
    val (fontSp, lineHeightSp) = VoiceSubtitleEngine.computeCcFontMetrics(safeScale)
    val isDialogueBlock = text.lines().any { it.trimStart().startsWith("- ") }
    val cueAlignment = if (isDialogueBlock) TextAlign.Start else TextAlign.Center
    val isSolidHardsubMask = ccStyle != CcStyle.CINEMA && safeOpacity >= 0.98f
    val pillBg = when (ccStyle) {
        CcStyle.CINEMA -> Color.Transparent
        CcStyle.HIGH_CONTRAST -> if (isSolidHardsubMask) Color.Black else Color.Black.copy(alpha = (safeOpacity + 0.14f).coerceIn(0f, 1f))
        CcStyle.STUDIO -> if (isSolidHardsubMask) Color(0xFF04060B) else Color(0xFF06080E).copy(alpha = safeOpacity)
    }
    val pillBorder = when (ccStyle) {
        CcStyle.CINEMA -> null
        CcStyle.HIGH_CONTRAST -> if (safeOpacity > 0.05f) BorderStroke(0.75.dp, Color(0x52FDE047)) else null
        CcStyle.STUDIO -> null
    }
    val cueTextColor = when (ccStyle) {
        CcStyle.HIGH_CONTRAST -> Color(0xFFFDE047)
        CcStyle.CINEMA -> Color.White
        CcStyle.STUDIO -> Color.White
    }
    val cueShadow = when (ccStyle) {
        CcStyle.CINEMA -> Shadow(
            color = Color(0xF5000000),
            offset = Offset(0f, 1.8f),
            blurRadius = 7f
        )
        CcStyle.HIGH_CONTRAST -> null
        CcStyle.STUDIO -> Shadow(
            color = Color(0xC2000000),
            offset = Offset(0f, 1f),
            blurRadius = 3f
        )
    }
    val cornerDp = (6f * safeScale.coerceIn(0.85f, 1.35f)).dp
    val padH = ((if (ccStyle == CcStyle.CINEMA) 6f else if (isSolidHardsubMask) 15f else 11f) * safeScale.coerceIn(0.82f, 1.35f)).dp
    val padV = ((if (ccStyle == CcStyle.CINEMA) 2f else if (isSolidHardsubMask) 8f else 5f) * safeScale.coerceIn(0.82f, 1.35f)).dp
    val cueShape = RoundedCornerShape(cornerDp)
    val baseStyle = TextStyle(
        fontSize = fontSp.sp,
        lineHeight = lineHeightSp.sp,
        fontWeight = if (ccStyle == CcStyle.CINEMA) FontWeight.Bold else FontWeight.SemiBold,
        letterSpacing = (0.08f * safeScale.coerceIn(0.85f, 1.25f)).sp,
        color = cueTextColor,
        textAlign = cueAlignment,
        platformStyle = PlatformTextStyle(includeFontPadding = false),
        shadow = cueShadow
    )
    Box(
        modifier = modifier
            .clip(cueShape)
            .background(pillBg)
            .then(
                if (pillBorder != null) {
                    Modifier.border(pillBorder, cueShape)
                } else {
                    Modifier
                }
            )
            .padding(horizontal = padH, vertical = padV),
        contentAlignment = Alignment.Center
    ) {
        if (ccStyle == CcStyle.CINEMA) {
            val strokePx = with(density) { (3.0f * safeScale.coerceIn(0.80f, 1.45f)).dp.toPx() }
            Text(
                text = text,
                style = baseStyle.copy(
                    color = Color(0xF2000000),
                    shadow = null,
                    drawStyle = Stroke(width = strokePx, join = StrokeJoin.Round)
                ),
                textAlign = cueAlignment,
                maxLines = maxLines,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.clearAndSetSemantics { }
            )
        }
        Text(
            text = text,
            style = baseStyle,
            textAlign = cueAlignment,
            maxLines = maxLines,
            overflow = TextOverflow.Ellipsis,
            modifier = textModifier
        )
    }
}
