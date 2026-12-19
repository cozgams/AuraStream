package com.aurastream.app.ui.components

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.ClosedCaption
import androidx.compose.material.icons.filled.OpenWith
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.BiasAlignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shadow
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.testTag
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
import com.aurastream.app.data.CcTextSize
import com.aurastream.app.data.EpisodeSubtitleTrack
import com.aurastream.app.data.VoiceSubtitleEngine
import com.aurastream.app.ui.theme.JetBrainsMono
import com.aurastream.app.ui.theme.LocalAuraColors
import kotlin.math.abs

/**
 * Modular player closed-caption overlay and draggable CC position editor.
 * Extracted from HomeFeedScreen to keep video-player overlays maintainable.
 * This App Created by AAA. All rights reserved.
 */
@Composable
fun YouTubeStyleSubtitleOverlay(
    subtitleTrack: EpisodeSubtitleTrack,
    activePosMs: Long,
    cleanViewMode: Boolean,
    cinemaShadow: Shadow,
    ccTextSize: CcTextSize = CcTextSize.MEDIUM,
    ccStyle: CcStyle = CcStyle.STUDIO,
    modifier: Modifier = Modifier
) {
    val auraColors = LocalAuraColors.current
    val activeCue = remember(subtitleTrack.cues, activePosMs) {
        VoiceSubtitleEngine.findActiveCue(subtitleTrack.cues, activePosMs)
    }

    val captionText: String? = when {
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
    val isStatusOnly = activeCue == null

    AnimatedContent(
        targetState = captionText to isStatusOnly,
        transitionSpec = {
            fadeIn(animationSpec = tween(90)) togetherWith fadeOut(animationSpec = tween(70))
        },
        modifier = modifier,
        label = "youtube_cc_cue_transition"
    ) { (text, statusOnly) ->
        if (!text.isNullOrBlank()) {
            val isDialogueBlock = !statusOnly && text.lines().any { it.trimStart().startsWith("- ") }
            val cueAlignment = if (isDialogueBlock) TextAlign.Start else TextAlign.Center
            val pillBg = when {
                statusOnly -> Color(0xB8090B10)
                ccStyle == CcStyle.CINEMA -> Color.Transparent
                ccStyle == CcStyle.HIGH_CONTRAST -> Color(0xFA000000)
                else -> Color(0xD6090B10)
            }
            val pillBorder = when {
                statusOnly -> BorderStroke(0.6.dp, Color.White.copy(alpha = 0.16f))
                ccStyle == CcStyle.CINEMA -> null
                ccStyle == CcStyle.HIGH_CONTRAST -> BorderStroke(0.9.dp, Color(0x66FACC15))
                else -> BorderStroke(0.6.dp, Color.White.copy(alpha = 0.14f))
            }
            val cueTextColor = when {
                statusOnly -> Color.White.copy(alpha = 0.92f)
                ccStyle == CcStyle.HIGH_CONTRAST -> Color(0xFFFACC15)
                ccStyle == CcStyle.CINEMA -> Color(0xFFFFFDF7)
                else -> Color.White
            }
            val cueShadow = when {
                statusOnly -> cinemaShadow
                ccStyle == CcStyle.CINEMA -> Shadow(
                    color = Color(0xFA000000),
                    offset = Offset(0f, 2f),
                    blurRadius = 10f
                )
                ccStyle == CcStyle.HIGH_CONTRAST -> null
                else -> cinemaShadow
            }
            val cueShape = if (statusOnly) RoundedCornerShape(percent = 50) else RoundedCornerShape(10.dp)
            Box(
                modifier = Modifier
                    .padding(horizontal = 16.dp)
                    .widthIn(max = 360.dp)
                    .clip(cueShape)
                    .background(pillBg)
                    .then(
                        if (pillBorder != null) {
                            Modifier.border(pillBorder, cueShape)
                        } else {
                            Modifier
                        }
                    )
                    .padding(
                        horizontal = if (statusOnly) 11.dp else 13.dp,
                        vertical = if (statusOnly) 5.dp else 6.dp
                    )
                    .testTag("youtube_cc_overlay"),
                contentAlignment = Alignment.Center
            ) {
                if (statusOnly) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Default.ClosedCaption,
                            contentDescription = null,
                            tint = if (subtitleTrack.isGenerating) auraColors.accent else auraColors.warning,
                            modifier = Modifier.size(14.dp)
                        )
                        Text(
                            text = text,
                            style = TextStyle(
                                fontSize = 11.5.sp,
                                lineHeight = 14.5.sp,
                                fontWeight = FontWeight.Medium,
                                color = cueTextColor,
                                platformStyle = PlatformTextStyle(includeFontPadding = false),
                                shadow = cueShadow
                            ),
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.testTag("youtube_cc_status_text")
                        )
                    }
                } else {
                    Text(
                        text = text,
                        style = TextStyle(
                            fontSize = ccTextSize.fontSp.sp,
                            lineHeight = ccTextSize.lineHeightSp.sp,
                            fontWeight = FontWeight.SemiBold,
                            letterSpacing = 0.15.sp,
                            color = cueTextColor,
                            textAlign = cueAlignment,
                            platformStyle = PlatformTextStyle(includeFontPadding = false),
                            shadow = cueShadow
                        ),
                        textAlign = cueAlignment,
                        maxLines = 3,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.testTag("youtube_cc_cue_text")
                    )
                }
            }
        }
    }
}

@Composable
fun CcPositionEditorOverlay(
    initialX: Float,
    initialY: Float,
    ccTextSize: CcTextSize,
    ccStyle: CcStyle,
    cinemaShadow: Shadow,
    previewText: String?,
    bottomDockOffset: Dp,
    onSave: (Float, Float) -> Unit,
    modifier: Modifier = Modifier
) {
    val auraColors = LocalAuraColors.current
    val haptic = LocalHapticFeedback.current
    val (clampedInitX, clampedInitY) = remember(initialX, initialY) {
        VoiceSubtitleEngine.clampCcPosition(initialX, initialY)
    }
    var rawX by remember(clampedInitX) { mutableFloatStateOf(clampedInitX) }
    var rawY by remember(clampedInitY) { mutableFloatStateOf(clampedInitY) }
    var draftX by remember(clampedInitX) { mutableFloatStateOf(clampedInitX) }
    var draftY by remember(clampedInitY) { mutableFloatStateOf(clampedInitY) }
    var wasSnappedCenter by remember(clampedInitX) { mutableStateOf(abs(clampedInitX - 0.50f) < 0.005f) }
    var previewSize by remember { mutableStateOf(IntSize.Zero) }

    BackHandler {
        onSave(draftX, draftY)
    }

    val isSnappedCenter = abs(draftX - 0.50f) < 0.005f
    val sampleCaption = previewText?.takeIf { it.isNotBlank() }
        ?: "Drag anywhere to move captions\nRelease to place your English CC"

    Box(
        modifier = modifier
            .background(Color(0x66060912))
            .testTag("cc_pos_editor_overlay")
    ) {
        Canvas(modifier = Modifier.fillMaxSize()) {
            val midX = size.width * 0.5f
            val midY = size.height * 0.5f
            val vColor = if (isSnappedCenter) auraColors.accent.copy(alpha = 0.72f) else Color.White.copy(alpha = 0.16f)
            val vWidth = if (isSnappedCenter) 2.dp.toPx() else 1.dp.toPx()
            drawLine(
                color = vColor,
                start = Offset(midX, 0f),
                end = Offset(midX, size.height),
                strokeWidth = vWidth
            )
            drawLine(
                color = Color.White.copy(alpha = 0.14f),
                start = Offset(0f, midY),
                end = Offset(size.width, midY),
                strokeWidth = 1.dp.toPx()
            )
        }

        BoxWithConstraints(
            modifier = Modifier
                .fillMaxSize()
                .statusBarsPadding()
                .navigationBarsPadding()
                .padding(
                    start = 14.dp,
                    end = 14.dp,
                    top = 12.dp,
                    bottom = bottomDockOffset + 12.dp
                )
                .pointerInput(Unit) {
                    detectDragGestures(
                        onDragStart = {
                            rawX = draftX
                            rawY = draftY
                        },
                        onDrag = { change, dragAmount ->
                            change.consume()
                            val availW = (size.width - previewSize.width).coerceAtLeast(1).toFloat()
                            val availH = (size.height - previewSize.height).coerceAtLeast(1).toFloat()
                            val (nextRawX, nextRawY) = VoiceSubtitleEngine.clampCcPosition(
                                rawX + dragAmount.x / availW,
                                rawY + dragAmount.y / availH
                            )
                            rawX = nextRawX
                            rawY = nextRawY
                            val snapped = abs(nextRawX - 0.50f) < 0.025f
                            if (snapped && !wasSnappedCenter) {
                                haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                            }
                            wasSnappedCenter = snapped
                            draftX = if (snapped) 0.50f else nextRawX
                            draftY = nextRawY
                        }
                    )
                }
        ) {
            val previewBg = when (ccStyle) {
                CcStyle.CINEMA -> Color(0x52000000)
                CcStyle.HIGH_CONTRAST -> Color(0xFA000000)
                CcStyle.STUDIO -> Color(0xE008080A)
            }
            val previewTextColor = when (ccStyle) {
                CcStyle.HIGH_CONTRAST -> Color(0xFFFACC15)
                CcStyle.CINEMA -> Color(0xFFFFFDF7)
                CcStyle.STUDIO -> Color.White
            }
            Box(
                modifier = Modifier
                    .align(
                        BiasAlignment(
                            horizontalBias = (draftX * 2f - 1f).coerceIn(-1f, 1f),
                            verticalBias = (draftY * 2f - 1f).coerceIn(-1f, 1f)
                        )
                    )
                    .onSizeChanged { previewSize = it }
                    .widthIn(max = 368.dp)
                    .clip(RoundedCornerShape(8.dp))
                    .background(previewBg)
                    .border(
                        width = 1.5.dp,
                        color = if (isSnappedCenter) auraColors.accent else Color.White.copy(alpha = 0.85f),
                        shape = RoundedCornerShape(8.dp)
                    )
                    .padding(horizontal = 13.dp, vertical = 7.dp)
                    .testTag("cc_pos_drag_box"),
                contentAlignment = Alignment.Center
            ) {
                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(3.dp)
                ) {
                    Text(
                        text = sampleCaption,
                        style = TextStyle(
                            fontSize = ccTextSize.fontSp.sp,
                            lineHeight = ccTextSize.lineHeightSp.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = previewTextColor,
                            textAlign = TextAlign.Center,
                            platformStyle = PlatformTextStyle(includeFontPadding = false),
                            shadow = if (ccStyle == CcStyle.HIGH_CONTRAST) null else cinemaShadow
                        ),
                        textAlign = TextAlign.Center,
                        maxLines = 3,
                        overflow = TextOverflow.Ellipsis
                    )
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Default.OpenWith,
                            contentDescription = null,
                            tint = auraColors.accent,
                            modifier = Modifier.size(11.dp)
                        )
                        Text(
                            text = if (isSnappedCenter) "Centered · Drag to move" else "Drag to move",
                            fontFamily = JetBrainsMono,
                            fontSize = 9.5.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = Color.White.copy(alpha = 0.78f)
                        )
                    }
                }
            }
        }

        Column(
            modifier = Modifier
                .align(Alignment.TopCenter)
                .statusBarsPadding()
                .padding(top = 12.dp, start = 14.dp, end = 14.dp)
                .widthIn(max = 420.dp)
                .clip(RoundedCornerShape(18.dp))
                .background(Color(0xEB0B0F19))
                .border(0.9.dp, Color.White.copy(alpha = 0.16f), RoundedCornerShape(18.dp))
                .padding(horizontal = 12.dp, vertical = 10.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = "Caption Position",
                    style = MaterialTheme.typography.labelLarge,
                    fontWeight = FontWeight.Bold,
                    color = Color.White
                )
                Text(
                    text = "X ${(draftX * 100f).toInt()}% · Y ${(draftY * 100f).toInt()}%",
                    fontFamily = JetBrainsMono,
                    fontSize = 11.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = auraColors.accent
                )
            }
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                listOf(
                    Triple("Bottom", 0.50f, VoiceSubtitleEngine.DEFAULT_CC_POS_Y),
                    Triple("Middle", 0.50f, 0.50f),
                    Triple("Upper", 0.50f, 0.18f)
                ).forEach { (presetLabel, px, py) ->
                    val activePreset = abs(draftX - px) < 0.03f && abs(draftY - py) < 0.04f
                    Surface(
                        onClick = {
                            rawX = px
                            rawY = py
                            draftX = px
                            draftY = py
                            wasSnappedCenter = true
                            haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                        },
                        shape = RoundedCornerShape(10.dp),
                        color = if (activePreset) auraColors.accent.copy(alpha = 0.24f) else Color.White.copy(alpha = 0.07f),
                        border = BorderStroke(
                            0.8.dp,
                            if (activePreset) auraColors.accent else Color.White.copy(alpha = 0.16f)
                        ),
                        modifier = Modifier
                            .weight(1f)
                            .heightIn(min = 48.dp)
                            .testTag("cc_pos_preset_${presetLabel.lowercase()}")
                    ) {
                        Box(contentAlignment = Alignment.Center) {
                            Text(
                                text = presetLabel,
                                fontSize = 11.5.sp,
                                fontWeight = if (activePreset) FontWeight.Bold else FontWeight.Medium,
                                color = if (activePreset) Color.White else Color.White.copy(alpha = 0.82f)
                            )
                        }
                    }
                }
            }
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                OutlinedButton(
                    onClick = {
                        rawX = 0.50f
                        draftX = 0.50f
                        wasSnappedCenter = true
                        haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                    },
                    shape = RoundedCornerShape(12.dp),
                    border = BorderStroke(0.8.dp, Color.White.copy(alpha = 0.24f)),
                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 8.dp),
                    modifier = Modifier
                        .weight(1f)
                        .heightIn(min = 48.dp)
                        .testTag("cc_pos_center_btn")
                ) {
                    Text(
                        text = "Center",
                        fontSize = 12.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = Color.White,
                        maxLines = 1
                    )
                }
                OutlinedButton(
                    onClick = {
                        rawX = VoiceSubtitleEngine.DEFAULT_CC_POS_X
                        rawY = VoiceSubtitleEngine.DEFAULT_CC_POS_Y
                        draftX = VoiceSubtitleEngine.DEFAULT_CC_POS_X
                        draftY = VoiceSubtitleEngine.DEFAULT_CC_POS_Y
                        wasSnappedCenter = true
                        haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                    },
                    shape = RoundedCornerShape(12.dp),
                    border = BorderStroke(0.8.dp, Color.White.copy(alpha = 0.24f)),
                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 8.dp),
                    modifier = Modifier
                        .weight(1f)
                        .heightIn(min = 48.dp)
                        .testTag("cc_pos_reset_btn")
                ) {
                    Text(
                        text = "Reset",
                        fontSize = 12.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = Color.White,
                        maxLines = 1
                    )
                }
                Button(
                    onClick = { onSave(draftX, draftY) },
                    shape = RoundedCornerShape(12.dp),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = auraColors.accent,
                        contentColor = auraColors.onAccent
                    ),
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
                    modifier = Modifier
                        .weight(1f)
                        .heightIn(min = 48.dp)
                        .testTag("cc_pos_done_btn")
                ) {
                    Icon(
                        imageVector = Icons.Default.Check,
                        contentDescription = null,
                        modifier = Modifier.size(16.dp)
                    )
                    Spacer(modifier = Modifier.width(4.dp))
                    Text(
                        text = "Done",
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Bold,
                        maxLines = 1
                    )
                }
            }
        }
    }
}
