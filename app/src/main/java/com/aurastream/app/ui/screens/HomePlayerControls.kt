package com.aurastream.app.ui.screens

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.res.stringResource
import com.aurastream.app.R
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shadow
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.changedToUp
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.setProgress
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.aurastream.app.ui.components.formatDurationSec
import com.aurastream.app.ui.theme.JetBrainsMono
import kotlinx.coroutines.delay

/**
 * Modularized video player transport, timeline scrubber, and right-rail action
 * controls extracted from HomeFeedScreen.kt.
 *
 * This App Created by AAA. All rights reserved.
 */

@Composable
internal fun PausedTransportOverlay(
    onResume: () -> Unit,
    modifier: Modifier = Modifier
) {
    Box(
        modifier = modifier
            .size(66.dp)
            .clip(CircleShape)
            .background(Color(0x5E000000))
            .border(0.9.dp, Color.White.copy(alpha = 0.24f), CircleShape)
            .clickable(onClick = onResume)
            .testTag("player_center_play_button"),
        contentAlignment = Alignment.Center
    ) {
        Icon(
            imageVector = Icons.Default.PlayArrow,
            contentDescription = stringResource(R.string.player_play_video),
            tint = Color.White,
            modifier = Modifier.size(38.dp)
        )
    }
}

@Composable
internal fun PlayerTimelineOverlay(
    timelineState: PlaybackTimelineState,
    isPaused: Boolean,
    isBuffering: Boolean,
    accentColor: Color,
    onSeekTo: (Int) -> Unit,
    modifier: Modifier = Modifier,
    interactive: Boolean = true
) {
    val durationSec = timelineState.durationSec
    val isScrubbing = interactive && timelineState.isScrubbing
    val shownPosSec = if (isScrubbing) timelineState.scrubPreviewSec else timelineState.positionSec
    val showExpandedTimeline = interactive && (isPaused || isScrubbing)
    val pillBg = Color(0xC80A0D14)
    val timePrimaryFg = Color.White.copy(alpha = 0.92f)
    val timeMutedFg = Color.White.copy(alpha = 0.68f)
    val timeShadow = PLAYER_TIME_SHADOW

    val scrubFraction = if (durationSec > 0) {
        (timelineState.scrubPreviewSec.toFloat() / durationSec.toFloat()).coerceIn(0f, 1f)
    } else {
        0f
    }

    Column(modifier = modifier.fillMaxWidth()) {
        // Floating Thumb-Aligned Scrub Time Bubble (tracks horizontal finger position while dragging)
        AnimatedVisibility(
            visible = isScrubbing && durationSec > 0,
            enter = fadeIn(tween(110)) + scaleIn(initialScale = 0.90f),
            exit = fadeOut(tween(130))
        ) {
            BoxWithConstraints(modifier = Modifier.fillMaxWidth()) {
                val bubbleWidth = if (durationSec >= 3600) 138.dp else 104.dp
                val maxOffset = (maxWidth - bubbleWidth).coerceAtLeast(0.dp)
                val targetOffset = (maxWidth * scrubFraction - bubbleWidth / 2).coerceIn(0.dp, maxOffset)
                Box(
                    modifier = Modifier
                        .offset(x = targetOffset)
                        .width(bubbleWidth)
                        .padding(bottom = 7.dp)
                        .clip(RoundedCornerShape(50))
                        .background(pillBg)
                        .border(0.85.dp, accentColor.copy(alpha = 0.65f), RoundedCornerShape(50))
                        .padding(horizontal = 10.dp, vertical = 4.5.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        text = "${formatDurationSec(timelineState.scrubPreviewSec)} / ${formatDurationSec(durationSec)}",
                        fontFamily = JetBrainsMono,
                        fontSize = 10.5.sp,
                        fontWeight = FontWeight.Bold,
                        color = Color.White,
                        maxLines = 1
                    )
                }
            }
        }

        // Show timestamps only when paused or scrubbing so active playback stays distraction-free
        AnimatedVisibility(
            visible = showExpandedTimeline && (durationSec > 0 || isBuffering),
            enter = fadeIn(),
            exit = fadeOut()
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = if (durationSec > 0) formatDurationSec(shownPosSec) else "--:--",
                    style = TextStyle(
                        fontFamily = JetBrainsMono,
                        fontSize = 10.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = timePrimaryFg,
                        shadow = timeShadow
                    )
                )
                Text(
                    text = when {
                        durationSec > 0 -> formatDurationSec(durationSec)
                        isBuffering -> stringResource(R.string.player_loading)
                        else -> "--:--"
                    },
                    style = TextStyle(
                        fontFamily = JetBrainsMono,
                        fontSize = 10.sp,
                        fontWeight = FontWeight.Medium,
                        color = timeMutedFg,
                        shadow = timeShadow
                    )
                )
            }
        }

        CinemaVideoScrubber(
            positionSec = shownPosSec,
            bufferedSec = timelineState.bufferedSec,
            durationSec = durationSec,
            isScrubbing = isScrubbing,
            isExpanded = showExpandedTimeline,
            interactive = interactive,
            accentColor = accentColor,
            onScrubStart = { targetSec ->
                timelineState.isScrubbing = true
                timelineState.scrubPreviewSec = targetSec
            },
            onScrubChange = { targetSec ->
                timelineState.isScrubbing = true
                timelineState.scrubPreviewSec = targetSec
            },
            onScrubEnd = { targetSec ->
                timelineState.isScrubbing = false
                timelineState.positionSec = targetSec
                timelineState.positionMs = targetSec * 1000L
                onSeekTo(targetSec)
            },
            onScrubCancel = {
                timelineState.isScrubbing = false
            },
            modifier = Modifier
                .fillMaxWidth()
                .testTag("player_seek_slider")
        )
    }
}

@Composable
internal fun CinemaVideoScrubber(
    positionSec: Int,
    bufferedSec: Int,
    durationSec: Int,
    isScrubbing: Boolean,
    isExpanded: Boolean,
    accentColor: Color,
    onScrubStart: (Int) -> Unit,
    onScrubChange: (Int) -> Unit,
    onScrubEnd: (Int) -> Unit,
    modifier: Modifier = Modifier,
    interactive: Boolean = true,
    onScrubCancel: () -> Unit = {}
) {
    val enabled = durationSec > 0
    val canScrub = enabled && interactive
    val safeDuration = durationSec.coerceAtLeast(1)
    val progress = (positionSec.toFloat() / safeDuration.toFloat()).coerceIn(0f, 1f)
    val buffered = (bufferedSec.toFloat() / safeDuration.toFloat()).coerceIn(progress, 1f)

    val trackHeight by animateDpAsState(
        targetValue = when {
            isScrubbing -> 5.dp
            isExpanded -> 3.5.dp
            else -> 2.dp
        },
        animationSpec = spring(stiffness = 500f),
        label = "scrubber_track_height"
    )
    val thumbRadius by animateDpAsState(
        targetValue = when {
            isScrubbing -> 7.dp
            isExpanded -> 5.dp
            else -> 0.dp
        },
        animationSpec = spring(stiffness = 500f),
        label = "scrubber_thumb_radius"
    )

    val latestCanScrub by rememberUpdatedState(canScrub)
    val latestDuration by rememberUpdatedState(safeDuration)
    val latestOnScrubStart by rememberUpdatedState(onScrubStart)
    val latestOnScrubChange by rememberUpdatedState(onScrubChange)
    val latestOnScrubEnd by rememberUpdatedState(onScrubEnd)
    val latestOnScrubCancel by rememberUpdatedState(onScrubCancel)
    val scrubHaptic = LocalHapticFeedback.current

    val inactiveTrackColor = Color.White.copy(alpha = if (enabled) 0.22f else 0.12f)
    val bufferedTrackColor = Color.White.copy(alpha = 0.36f)
    val activeTrackColor = Color.White.copy(alpha = if (isExpanded) 0.96f else 0.88f)

    Box(
        modifier = modifier
            .height(28.dp)
            .semantics {
                progressBarRangeInfo = ProgressBarRangeInfo(
                    current = progress,
                    range = 0f..1f
                )
                setProgress { target ->
                    if (!latestCanScrub) {
                        false
                    } else {
                        val clamped = target.coerceIn(0f, 1f)
                        val targetSec = (clamped * latestDuration).toInt().coerceIn(0, latestDuration)
                        latestOnScrubEnd(targetSec)
                        true
                    }
                }
            }
            .pointerInput(Unit) {
                awaitEachGesture {
                    val down = awaitFirstDown(requireUnconsumed = false)
                    val widthPx = size.width.toFloat()
                    if (!latestCanScrub || widthPx <= 0f) return@awaitEachGesture

                    down.consume()
                    scrubHaptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                    var currentSec = ((down.position.x / widthPx).coerceIn(0f, 1f) * latestDuration)
                        .toInt()
                        .coerceIn(0, latestDuration)
                    latestOnScrubStart(currentSec)

                    var completedNormally = false
                    try {
                        while (true) {
                            val event = awaitPointerEvent()
                            val change = event.changes.firstOrNull { it.id == down.id } ?: break
                            if (!change.pressed) {
                                if (change.changedToUp() && event.type == PointerEventType.Release) {
                                    change.consume()
                                    completedNormally = true
                                }
                                break
                            }
                            change.consume()
                            val nextSec = ((change.position.x / widthPx).coerceIn(0f, 1f) * latestDuration)
                                .toInt()
                                .coerceIn(0, latestDuration)
                            if (nextSec != currentSec) {
                                if (nextSec / 5 != currentSec / 5 || nextSec == 0 || nextSec == latestDuration) {
                                    scrubHaptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                }
                                currentSec = nextSec
                                latestOnScrubChange(nextSec)
                            }
                        }
                    } finally {
                        if (completedNormally) {
                            scrubHaptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                            latestOnScrubEnd(currentSec)
                        } else {
                            latestOnScrubCancel()
                        }
                    }
                }
            },
        contentAlignment = Alignment.Center
    ) {
        Canvas(modifier = Modifier.fillMaxSize()) {
            val trackPx = trackHeight.toPx()
            val radiusPx = trackPx / 2f
            val centerY = size.height * 0.65f
            val trackTop = centerY - radiusPx
            val trackWidth = size.width

            drawRoundRect(
                color = inactiveTrackColor,
                topLeft = Offset(0f, trackTop),
                size = Size(trackWidth, trackPx),
                cornerRadius = CornerRadius(radiusPx, radiusPx)
            )

            if (enabled && buffered > 0f) {
                drawRoundRect(
                    color = bufferedTrackColor,
                    topLeft = Offset(0f, trackTop),
                    size = Size((trackWidth * buffered).coerceAtLeast(trackPx), trackPx),
                    cornerRadius = CornerRadius(radiusPx, radiusPx)
                )
            }

            val activeWidth = (trackWidth * progress).coerceIn(0f, trackWidth)
            if (enabled && activeWidth > 0f) {
                drawRoundRect(
                    color = activeTrackColor,
                    topLeft = Offset(0f, trackTop),
                    size = Size(activeWidth.coerceAtLeast(trackPx), trackPx),
                    cornerRadius = CornerRadius(radiusPx, radiusPx)
                )
            }

            val thumbPx = thumbRadius.toPx()
            if (enabled && thumbPx > 0.5f) {
                val thumbX = activeWidth.coerceIn(thumbPx, (trackWidth - thumbPx).coerceAtLeast(thumbPx))
                if (isScrubbing) {
                    drawCircle(
                        color = accentColor.copy(alpha = 0.28f),
                        radius = thumbPx * 1.8f,
                        center = Offset(thumbX, centerY)
                    )
                }
                drawCircle(
                    color = Color.White,
                    radius = thumbPx,
                    center = Offset(thumbX, centerY)
                )
            }
        }
    }
}

private val RAIL_ACTION_SHADOW = Shadow(color = Color(0xC0000000), offset = Offset(0f, 1.5f), blurRadius = 5f)

@Composable
internal fun CleanRailAction(
    icon: ImageVector,
    label: String,
    tint: Color,
    testTag: String,
    bounceKey: Boolean = false,
    onClick: () -> Unit
) {
    val labelColor = Color.White.copy(alpha = 0.94f)
    val railShadow = RAIL_ACTION_SHADOW
    var pulseTrigger by remember { mutableStateOf(false) }
    LaunchedEffect(bounceKey) {
        if (bounceKey) {
            pulseTrigger = true
            delay(130L)
            pulseTrigger = false
        }
    }
    val iconScale by animateFloatAsState(
        targetValue = if (pulseTrigger) 1.24f else 1f,
        animationSpec = spring(dampingRatio = 0.45f, stiffness = 480f),
        label = "rail_icon_bounce"
    )

    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        modifier = Modifier
            .minimumInteractiveComponentSize()
            .clickable(onClick = onClick)
            .testTag(testTag)
    ) {
        Box(
            modifier = Modifier
                .size(42.dp)
                .clip(CircleShape)
                .background(Color(0x4E080C16))
                .border(0.65.dp, Color.White.copy(alpha = 0.18f), CircleShape)
                .graphicsLayer {
                    scaleX = iconScale
                    scaleY = iconScale
                },
            contentAlignment = Alignment.Center
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = Color.Black.copy(alpha = 0.42f),
                modifier = Modifier
                    .offset(y = 1.dp)
                    .size(24.dp)
            )
            Icon(
                imageVector = icon,
                contentDescription = label,
                tint = tint,
                modifier = Modifier.size(24.dp)
            )
        }
        Spacer(modifier = Modifier.height(4.dp))
        Text(
            text = label,
            style = TextStyle(
                fontSize = 11.sp,
                fontWeight = FontWeight.SemiBold,
                color = labelColor,
                shadow = railShadow
            )
        )
    }
}
