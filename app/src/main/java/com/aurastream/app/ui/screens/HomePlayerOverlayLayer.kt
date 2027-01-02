package com.aurastream.app.ui.screens

import android.content.res.Configuration
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.slideInVertically
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.displayCutoutPadding
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Comment
import androidx.compose.material.icons.automirrored.filled.FormatListBulleted
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowLeft
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.automirrored.filled.VolumeOff
import androidx.compose.material.icons.automirrored.filled.VolumeUp
import androidx.compose.material.icons.filled.BrightnessHigh
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.DownloadDone
import androidx.compose.material.icons.filled.Downloading
import androidx.compose.material.icons.filled.FastForward
import androidx.compose.material.icons.filled.FolderOff
import androidx.compose.material.icons.filled.Fullscreen
import androidx.compose.material.icons.filled.FullscreenExit
import androidx.compose.material.icons.filled.MoreHoriz
import androidx.compose.material.icons.filled.OfflinePin
import androidx.compose.material.icons.filled.PauseCircle
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Star
import androidx.compose.material.icons.filled.WifiOff
import androidx.compose.material.icons.outlined.StarBorder
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shadow
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalInspectionMode
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.aurastream.app.data.ActiveDownload
import com.aurastream.app.data.AuraApiClient.formatCount
import com.aurastream.app.data.CcStyle
import com.aurastream.app.data.Detail
import com.aurastream.app.data.EpisodeSubtitleTrack
import com.aurastream.app.data.VideoCard
import com.aurastream.app.ui.AuraViewModel
import com.aurastream.app.ui.SubScreen
import com.aurastream.app.ui.components.InteractiveSubtitleOverlay
import com.aurastream.app.ui.theme.JetBrainsMono
import com.aurastream.app.ui.theme.LocalAuraColors

/**
 * Minimalist cinema overlay layer for the active drama player (scrims, HUD indicators,
 * double-tap seek feedback, right action rail, interactive CC, editorial footer, and scrubber).
 * Extracted from HomeFeedScreen for modularity and maintainability.
 * This App Created by AAA. All rights reserved.
 */
private val PLAYER_CINEMA_SHADOW = Shadow(
    color = Color(0xB3000000),
    offset = Offset(0f, 1.5f),
    blurRadius = 5f
)

internal val PLAYER_TIME_SHADOW = Shadow(
    color = Color(0xAA000000),
    offset = Offset(0f, 1f),
    blurRadius = 4f
)

internal val PLAYER_TOP_SCRIM_BRUSH = Brush.verticalGradient(
    0.0f to Color.Black.copy(alpha = 0.72f),
    0.55f to Color.Black.copy(alpha = 0.30f),
    1.0f to Color.Transparent
)

private val PLAYER_BOTTOM_SCRIM_BRUSH = Brush.verticalGradient(
    0.0f to Color.Transparent,
    0.34f to Color.Black.copy(alpha = 0.24f),
    0.70f to Color.Black.copy(alpha = 0.60f),
    1.0f to Color.Black.copy(alpha = 0.86f)
)

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun ActivePlayerOverlayLayer(
    video: VideoCard,
    epNum: Int,
    totalEpisodes: Int,
    detail: Detail?,
    verifiedOfflineUrl: String?,
    isFav: Boolean,
    commentsCount: Int,
    activeEpisodeDownload: ActiveDownload?,
    isDownloadQueuePaused: Boolean,
    hasAnyOfflineEpisodes: Boolean,
    isProbingLines: Boolean,
    isContextFeed: Boolean,
    playbackLocked: Boolean,
    cleanViewMode: Boolean,
    ccEnabled: Boolean,
    ccTextScale: Float,
    ccStyle: CcStyle,
    ccBgOpacity: Float = DEFAULT_CC_BG_OPACITY,
    ccPosX: Float,
    ccPosY: Float,
    subtitleTrack: EpisodeSubtitleTrack?,
    subtitleOffsetMs: Long = 0L,
    isInPipMode: Boolean,
    pagerOverlayAlpha: Float = 1f,
    pagerOverlayAlphaProvider: (() -> Float)? = null,
    hasBottomNavBar: Boolean = true,
    bridge: ActivePlayerBridge,
    viewModel: AuraViewModel,
    onOpenEpisodes: () -> Unit,
    onOpenComments: () -> Unit,
    onOpenDownload: () -> Unit,
    onOpenMore: () -> Unit,
    onToggleRotate: (() -> Unit)? = null,
    onSelectEpisode: (Int) -> Unit,
    modifier: Modifier = Modifier
) {
    val auraColors = LocalAuraColors.current
    val haptic = LocalHapticFeedback.current
    val isInPreviewOrRobolectric = LocalInspectionMode.current

    val timelineState = bridge.timelineState
    val isPlaying by bridge.isPlayingState
    val isBuffering by bridge.isBufferingState
    val showBufferingSpinner by bridge.showBufferingSpinnerState
    val isHolding2x by bridge.isHolding2xState
    var descExpanded by bridge.descExpandedState
    val isOverlayAutoDimmed by bridge.isOverlayAutoDimmedState
    val episodeSwitchBanner by bridge.episodeSwitchBannerState
    val brightnessHudValue by bridge.brightnessHudValueState
    val volumeHudValue by bridge.volumeHudValueState
    val seekStepFeedback by bridge.seekStepFeedbackState
    val seekStepTimeRange by bridge.seekStepTimeRangeState
    val seekStepSide by bridge.seekStepSideState
    val userPinchZoom by bridge.videoPinchZoomState
    val videoZoomHudVisible by bridge.videoZoomHudVisibleState
    val activeVideoAspectRatio by bridge.videoAspectRatioState

    val hasFatalStreamError = bridge.hasFatalStreamError
    val offlineEpisodeMissing = bridge.offlineEpisodeMissing
    val isPlayingOfflineFile = bridge.isPlayingOfflineFile
    val fallbackOfflineEp = bridge.fallbackOfflineEp
    val playKey = "${video.id}:$epNum"
    val videoDescription = remember(detail?.description, video.description) {
        (detail?.description?.takeIf { it.isNotBlank() } ?: video.description).trim()
    }

    val overlayPillBg = Color(0x6B090D16)
    val overlayPillBorder = Color.White.copy(alpha = 0.18f)
    val overlayFg = Color.White
    val overlaySubFg = Color.White.copy(alpha = 0.80f)
    val cinemaShadow = PLAYER_CINEMA_SHADOW

    BoxWithConstraints(modifier = modifier) {
        val isPortraitViewport = maxHeight >= maxWidth
        val isCompactLandscape = maxWidth > maxHeight && maxHeight < 500.dp
        val hudTopPadding = if (isCompactLandscape && (cleanViewMode || playbackLocked)) 10.dp else if (isCompactLandscape) 56.dp else 64.dp
        val hudAccent = androidx.compose.ui.graphics.lerp(auraColors.accent, Color.White, 0.42f)
        // Feathered multi-stop cinema scrims keep text razor-sharp without darkening the center scene
        if (!isInPipMode && !cleanViewMode && !playbackLocked) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(if (isCompactLandscape) 64.dp else 120.dp)
                    .align(Alignment.TopCenter)
                    .background(PLAYER_TOP_SCRIM_BRUSH)
            )
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(if (isCompactLandscape) 104.dp else 224.dp)
                    .align(Alignment.BottomCenter)
                    .background(PLAYER_BOTTOM_SCRIM_BRUSH)
            )
        }

        // Floating 2-Finger Zoom HUD Pill + Quick Reset
        AnimatedVisibility(
            visible = !isInPipMode &&
                (!cleanViewMode && !playbackLocked || videoZoomHudVisible) &&
                brightnessHudValue == null &&
                volumeHudValue == null &&
                !isHolding2x &&
                (videoZoomHudVisible || userPinchZoom > 1.02f),
            enter = fadeIn(),
            exit = fadeOut(),
            modifier = Modifier
                .align(Alignment.TopCenter)
                .statusBarsPadding()
                .padding(top = hudTopPadding)
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier
                    .clip(RoundedCornerShape(50))
                    .background(overlayPillBg)
                    .border(0.8.dp, overlayPillBorder, RoundedCornerShape(50))
                    .padding(horizontal = 12.dp, vertical = 4.dp)
            ) {
                Text(
                    text = if (userPinchZoom <= 1.02f) "Original 1.0x" else String.format(java.util.Locale.US, "%.2fx", userPinchZoom),
                    fontFamily = JetBrainsMono,
                    fontSize = 11.sp,
                    fontWeight = FontWeight.Bold,
                    color = overlayFg
                )
                if (userPinchZoom > 1.02f) {
                    Text(
                        text = "Reset",
                        fontSize = 11.sp,
                        fontWeight = FontWeight.Bold,
                        color = hudAccent,
                        modifier = Modifier
                            .minimumInteractiveComponentSize()
                            .clip(RoundedCornerShape(50))
                            .clickable {
                                haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                bridge.onResetVideoZoom()
                            }
                            .padding(horizontal = 8.dp, vertical = 4.dp)
                            .testTag("player_zoom_reset_button")
                    )
                }
            }
        }

        // Floating Brightness HUD Pill
        AnimatedVisibility(
            visible = !isInPipMode && brightnessHudValue != null,
            enter = fadeIn(),
            exit = fadeOut(),
            modifier = Modifier
                .align(Alignment.TopCenter)
                .statusBarsPadding()
                .padding(top = hudTopPadding)
        ) {
            val pct = ((brightnessHudValue ?: 0.5f) * 100f).toInt().coerceIn(5, 100)
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier
                    .clip(RoundedCornerShape(50))
                    .background(overlayPillBg)
                    .border(0.8.dp, overlayPillBorder, RoundedCornerShape(50))
                    .padding(horizontal = 14.dp, vertical = 7.dp)
            ) {
                Icon(
                    imageVector = Icons.Default.BrightnessHigh,
                    contentDescription = "Brightness",
                    tint = hudAccent,
                    modifier = Modifier.size(16.dp)
                )
                Text(
                    text = "Brightness $pct%",
                    fontFamily = JetBrainsMono,
                    fontSize = 11.sp,
                    fontWeight = FontWeight.Bold,
                    color = overlayFg
                )
            }
        }

        // Floating Volume HUD Pill
        AnimatedVisibility(
            visible = !isInPipMode && volumeHudValue != null && brightnessHudValue == null,
            enter = fadeIn(),
            exit = fadeOut(),
            modifier = Modifier
                .align(Alignment.TopCenter)
                .statusBarsPadding()
                .padding(top = hudTopPadding)
        ) {
            val pct = ((volumeHudValue ?: 0.5f) * 100f).toInt().coerceIn(0, 100)
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier
                    .clip(RoundedCornerShape(50))
                    .background(overlayPillBg)
                    .border(0.8.dp, overlayPillBorder, RoundedCornerShape(50))
                    .padding(horizontal = 14.dp, vertical = 7.dp)
            ) {
                Icon(
                    imageVector = if (pct == 0) Icons.AutoMirrored.Filled.VolumeOff else Icons.AutoMirrored.Filled.VolumeUp,
                    contentDescription = "Volume",
                    tint = if (pct == 0) auraColors.danger else hudAccent,
                    modifier = Modifier.size(16.dp)
                )
                Text(
                    text = "Volume $pct%",
                    fontFamily = JetBrainsMono,
                    fontSize = 11.sp,
                    fontWeight = FontWeight.Bold,
                    color = overlayFg
                )
            }
        }

        // 2.0x Hold-to-Speed Pill
        AnimatedVisibility(
            visible = !isInPipMode && isHolding2x,
            enter = fadeIn() + scaleIn(initialScale = 0.92f),
            exit = fadeOut() + scaleOut(targetScale = 0.92f),
            modifier = Modifier
                .align(Alignment.TopCenter)
                .statusBarsPadding()
                .padding(top = hudTopPadding)
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(5.dp),
                modifier = Modifier
                    .clip(RoundedCornerShape(50))
                    .background(overlayPillBg)
                    .border(0.8.dp, hudAccent.copy(alpha = 0.7f), RoundedCornerShape(50))
                    .padding(horizontal = 14.dp, vertical = 6.dp)
            ) {
                Icon(
                    imageVector = Icons.Default.FastForward,
                    contentDescription = null,
                    tint = hudAccent,
                    modifier = Modifier.size(14.dp)
                )
                Text(
                    text = "2.0x Speed",
                    fontFamily = JetBrainsMono,
                    fontSize = 11.sp,
                    fontWeight = FontWeight.Bold,
                    color = overlayFg
                )
            }
        }

        // Animated Curved Side-Arc Double-Tap Seek Feedback with Triple-Chevron Ripples & Live Timecode Preview
        AnimatedVisibility(
            visible = !isInPipMode && seekStepFeedback != null && seekStepSide != 0,
            enter = fadeIn(tween(120)),
            exit = fadeOut(tween(220)),
            modifier = Modifier.fillMaxSize()
        ) {
            val isLeftSeek = seekStepSide < 0
            val rippleTransition = rememberInfiniteTransition(label = "seek_arc_ripple")
            val waveProgress by rippleTransition.animateFloat(
                initialValue = 0f,
                targetValue = 1f,
                animationSpec = infiniteRepeatable(
                    animation = tween(durationMillis = 560),
                    repeatMode = RepeatMode.Restart
                ),
                label = "seek_wave_progress"
            )
            Box(modifier = Modifier.fillMaxSize()) {
                Canvas(
                    modifier = Modifier
                        .fillMaxHeight()
                        .fillMaxWidth(0.45f)
                        .align(if (isLeftSeek) Alignment.CenterStart else Alignment.CenterEnd)
                ) {
                    val centerX = if (isLeftSeek) -size.width * 0.24f else size.width * 1.24f
                    val baseRadius = size.height * 0.40f
                    val expandedRadius = baseRadius * (0.94f + 0.12f * waveProgress)
                    if (expandedRadius <= 0f) return@Canvas
                    drawCircle(
                        brush = Brush.radialGradient(
                            colors = listOf(
                                Color.White.copy(alpha = 0.20f * (1f - waveProgress * 0.45f)),
                                Color.White.copy(alpha = 0.08f),
                                Color.Transparent
                            ),
                            center = Offset(centerX, size.height * 0.5f),
                            radius = expandedRadius
                        ),
                        radius = expandedRadius,
                        center = Offset(centerX, size.height * 0.5f)
                    )
                    drawCircle(
                        color = Color.White.copy(alpha = 0.14f * (1f - waveProgress)),
                        radius = baseRadius * (0.76f + 0.26f * waveProgress),
                        center = Offset(centerX, size.height * 0.5f)
                    )
                }
                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(5.dp),
                    modifier = Modifier
                        .align(if (isLeftSeek) Alignment.CenterStart else Alignment.CenterEnd)
                        .padding(horizontal = 32.dp)
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy((-6).dp)
                    ) {
                        val chevronIndices = if (isLeftSeek) listOf(2, 1, 0) else listOf(0, 1, 2)
                        chevronIndices.forEach { idx ->
                            val phase = ((waveProgress * 3f) - idx).coerceIn(0f, 1f)
                            val alpha = 0.30f + 0.70f * kotlin.math.sin(phase * Math.PI).toFloat()
                            Icon(
                                imageVector = if (isLeftSeek) {
                                    Icons.AutoMirrored.Filled.KeyboardArrowLeft
                                } else {
                                    Icons.AutoMirrored.Filled.KeyboardArrowRight
                                },
                                contentDescription = null,
                                tint = overlayFg.copy(alpha = alpha.coerceIn(0.28f, 1f)),
                                modifier = Modifier.size(28.dp)
                            )
                        }
                    }
                    Text(
                        text = seekStepFeedback.orEmpty(),
                        style = TextStyle(
                            fontFamily = JetBrainsMono,
                            fontSize = 14.sp,
                            fontWeight = FontWeight.ExtraBold,
                            color = overlayFg,
                            shadow = cinemaShadow
                        )
                    )
                    if (!seekStepTimeRange.isNullOrBlank()) {
                        Box(
                            modifier = Modifier
                                .clip(RoundedCornerShape(50))
                                .background(Color(0x99090D16))
                                .border(0.6.dp, Color.White.copy(alpha = 0.18f), RoundedCornerShape(50))
                                .padding(horizontal = 9.dp, vertical = 2.5.dp)
                        ) {
                            Text(
                                text = seekStepTimeRange.orEmpty(),
                                fontFamily = JetBrainsMono,
                                fontSize = 10.sp,
                                fontWeight = FontWeight.SemiBold,
                                color = overlayFg.copy(alpha = 0.92f)
                            )
                        }
                    }
                }
            }
        }

        // Center Stream Retry, Smooth Buffering Ring, or Single Centered Play Icon (when paused)
        if (!isInPipMode && hasFatalStreamError) {
            val isOfflineNow = offlineEpisodeMissing || !viewModel.isOnlineRequestsAllowed()
            Column(
                modifier = Modifier
                    .align(Alignment.Center)
                    .widthIn(max = if (isCompactLandscape) 340.dp else 290.dp)
                    .heightIn(max = (maxHeight - 24.dp).coerceAtLeast(160.dp))
                    .clip(RoundedCornerShape(22.dp))
                    .background(overlayPillBg)
                    .border(0.9.dp, overlayPillBorder, RoundedCornerShape(22.dp))
                    .then(
                        if (!offlineEpisodeMissing) {
                            Modifier.clickable { bridge.onRetryStream() }
                        } else {
                            Modifier
                        }
                    )
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 22.dp, vertical = 18.dp),
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                Box(
                    modifier = Modifier
                        .size(44.dp)
                        .clip(CircleShape)
                        .background(hudAccent.copy(alpha = 0.20f)),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        imageVector = when {
                            offlineEpisodeMissing -> Icons.Default.FolderOff
                            isOfflineNow -> Icons.Default.WifiOff
                            else -> Icons.Default.Refresh
                        },
                        contentDescription = if (offlineEpisodeMissing) "Offline episode unavailable" else "Retry stream",
                        tint = hudAccent,
                        modifier = Modifier.size(24.dp)
                    )
                }
                Spacer(modifier = Modifier.height(10.dp))
                Text(
                    text = when {
                        offlineEpisodeMissing -> "Episode $epNum removed or unavailable"
                        isPlayingOfflineFile -> "Offline file could not play"
                        isOfflineNow -> "Episode $epNum not downloaded"
                        else -> "Stream unavailable"
                    },
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.Bold,
                    color = overlayFg,
                    textAlign = TextAlign.Center
                )
                Spacer(modifier = Modifier.height(3.dp))
                Text(
                    text = when {
                        offlineEpisodeMissing -> "Play another saved episode or return to Download Folder."
                        isOfflineNow -> "Connect to the internet or play another saved episode."
                        else -> "Tap to reconnect stream"
                    },
                    style = MaterialTheme.typography.labelMedium,
                    color = overlaySubFg,
                    textAlign = TextAlign.Center
                )
                val showSwitchMirror = !isOfflineNow &&
                    !isPlayingOfflineFile &&
                    !offlineEpisodeMissing &&
                    !com.aurastream.app.data.AuraSecurityGuard.isPublicRestrictedUi
                if (fallbackOfflineEp != null || hasAnyOfflineEpisodes || offlineEpisodeMissing || showSwitchMirror) {
                    Spacer(modifier = Modifier.height(12.dp))
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        if (showSwitchMirror) {
                            Box(
                                modifier = Modifier
                                    .heightIn(min = 48.dp)
                                    .clip(RoundedCornerShape(50))
                                    .background(auraColors.accent)
                                    .clickable { bridge.onSwitchMirror() }
                                    .padding(horizontal = 14.dp, vertical = 10.dp)
                                    .testTag("player_switch_mirror_button"),
                                contentAlignment = Alignment.Center
                            ) {
                                Text(
                                    text = if (isProbingLines) "Switching..." else "Switch Mirror",
                                    style = MaterialTheme.typography.labelMedium,
                                    fontWeight = FontWeight.Bold,
                                    color = auraColors.onAccent
                                )
                            }
                        }
                        if (fallbackOfflineEp != null) {
                            Box(
                                modifier = Modifier
                                    .heightIn(min = 48.dp)
                                    .clip(RoundedCornerShape(50))
                                    .background(auraColors.accent)
                                    .clickable { onSelectEpisode(fallbackOfflineEp) }
                                    .padding(horizontal = 14.dp, vertical = 10.dp)
                                    .testTag("player_fallback_offline_ep_button"),
                                contentAlignment = Alignment.Center
                            ) {
                                Text(
                                    text = "Play Ep $fallbackOfflineEp",
                                    style = MaterialTheme.typography.labelMedium,
                                    fontWeight = FontWeight.Bold,
                                    color = auraColors.onAccent
                                )
                            }
                        }
                        if (hasAnyOfflineEpisodes || offlineEpisodeMissing) {
                            Box(
                                modifier = Modifier
                                    .heightIn(min = 48.dp)
                                    .clip(RoundedCornerShape(50))
                                    .background(Color.White.copy(alpha = 0.14f))
                                    .border(0.75.dp, overlayPillBorder, RoundedCornerShape(50))
                                    .clickable { viewModel.pushSubScreen(SubScreen.Downloads(0)) }
                                    .padding(horizontal = 14.dp, vertical = 10.dp)
                                    .testTag("player_download_folder_button"),
                                contentAlignment = Alignment.Center
                            ) {
                                Text(
                                    text = "Download Folder",
                                    style = MaterialTheme.typography.labelMedium,
                                    fontWeight = FontWeight.SemiBold,
                                    color = overlayFg
                                )
                            }
                        }
                    }
                }
            }
        }

        AnimatedVisibility(
            visible = !hasFatalStreamError && showBufferingSpinner && isBuffering && isPlaying,
            enter = fadeIn(tween(180)),
            exit = fadeOut(tween(140)),
            modifier = Modifier.align(Alignment.Center)
        ) {
            Box(
                modifier = Modifier
                    .size(54.dp)
                    .clip(CircleShape)
                    .background(overlayPillBg)
                    .border(0.8.dp, overlayPillBorder, CircleShape),
                contentAlignment = Alignment.Center
            ) {
                CircularProgressIndicator(
                    color = Color.White,
                    trackColor = Color.White.copy(alpha = 0.18f),
                    strokeWidth = 2.4.dp,
                    modifier = Modifier.size(24.dp)
                )
            }
        }

        AnimatedVisibility(
            visible = !isInPipMode && !hasFatalStreamError && !isPlaying && !isInPreviewOrRobolectric,
            enter = fadeIn(tween(140)) + scaleIn(
                initialScale = 0.86f,
                animationSpec = spring(dampingRatio = 0.72f, stiffness = 500f)
            ),
            exit = fadeOut(tween(120)) + scaleOut(targetScale = 0.90f),
            modifier = Modifier.align(Alignment.Center)
        ) {
            PausedTransportOverlay(
                onResume = { bridge.onResume() }
            )
        }

        val railBottomPadding = if (isContextFeed || !hasBottomNavBar) 44.dp else 86.dp
        val bottomDockOffset = when {
            isCompactLandscape -> 4.dp
            isContextFeed || !hasBottomNavBar || playbackLocked || cleanViewMode -> 8.dp
            else -> 56.dp
        }
        val subtitleBottomDockOffset = if (isCompactLandscape && !playbackLocked && !cleanViewMode) 68.dp else bottomDockOffset
        val isActivelyScrubbing = timelineState.isScrubbing
        val chromeIdleAlpha by animateFloatAsState(
            targetValue = resolvePlayerChromeIdleAlpha(
                isActivelyScrubbing = isActivelyScrubbing,
                isOverlayAutoDimmed = isOverlayAutoDimmed,
                isPlaying = isPlaying,
                isCompactLandscape = isCompactLandscape
            ),
            animationSpec = tween(durationMillis = if (isActivelyScrubbing) 140 else 380),
            label = "player_chrome_idle_alpha"
        )
        val alphaRead: () -> Float = {
            val pagerAlpha = pagerOverlayAlphaProvider?.invoke() ?: pagerOverlayAlpha
            (chromeIdleAlpha * pagerAlpha).coerceIn(0f, 1f)
        }

        if (!isInPipMode && !playbackLocked && !cleanViewMode && !isCompactLandscape) {
            // Minimal Borderless Right Action Rail (Portrait only; compact landscape uses bottom bar)
            val isOfflineSaved = verifiedOfflineUrl != null
            val baseCollect = maxOf(video.collectCount, detail?.collectCount ?: 0)
            val baseLikes = maxOf(video.likeCount, detail?.likeCount ?: 0)
            val favCountVal = baseCollect + baseLikes + if (isFav) 1 else 0
            val commentCountVal = maxOf(commentsCount, detail?.commentCount ?: 0, video.commentCount)

            Column(
                modifier = Modifier
                    .align(Alignment.BottomEnd)
                    .displayCutoutPadding()
                    .navigationBarsPadding()
                    .padding(end = 10.dp, bottom = railBottomPadding)
                    .graphicsLayer { alpha = alphaRead() },
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                CleanRailAction(
                    icon = if (isFav) Icons.Default.Star else Icons.Outlined.StarBorder,
                    label = if (favCountVal > 0) formatCount(favCountVal) else if (isFav) "Saved" else "Fav",
                    tint = if (isFav) Color(0xFFFBBF24) else overlayFg,
                    bounceKey = isFav,
                    testTag = "rail_save_button",
                    onClick = {
                        bridge.userInteractionTickState.intValue++
                        haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                        viewModel.toggleFavorite(video)
                    }
                )

                CleanRailAction(
                    icon = Icons.AutoMirrored.Filled.Comment,
                    label = if (commentCountVal > 0) formatCount(commentCountVal) else "Comment",
                    tint = overlayFg,
                    testTag = "rail_comments_button",
                    onClick = {
                        bridge.userInteractionTickState.intValue++
                        onOpenComments()
                    }
                )

                val isDownloadFailed = !isOfflineSaved && activeEpisodeDownload?.failedReason != null
                val dlIcon = when {
                    isOfflineSaved -> Icons.Default.DownloadDone
                    isDownloadFailed -> Icons.Default.Refresh
                    activeEpisodeDownload?.paused == true || (activeEpisodeDownload != null && isDownloadQueuePaused) -> Icons.Default.PauseCircle
                    activeEpisodeDownload != null -> Icons.Default.Downloading
                    else -> Icons.Default.Download
                }
                val dlLabel = when {
                    isOfflineSaved -> "Saved"
                    isDownloadFailed -> "Retry"
                    activeEpisodeDownload != null && (activeEpisodeDownload.paused || isDownloadQueuePaused) -> "Paused"
                    activeEpisodeDownload != null && activeEpisodeDownload.progressPercent <= 0 && !activeEpisodeDownload.isActivelyDownloading -> "Queued"
                    activeEpisodeDownload != null -> "${activeEpisodeDownload.progressPercent}%"
                    else -> "Save"
                }
                val dlTint = when {
                    isOfflineSaved -> Color(0xFF34D399)
                    isDownloadFailed -> auraColors.danger
                    activeEpisodeDownload != null && (activeEpisodeDownload.paused || isDownloadQueuePaused) -> auraColors.warning
                    activeEpisodeDownload != null -> hudAccent
                    else -> overlayFg
                }
                CleanRailAction(
                    icon = dlIcon,
                    label = dlLabel,
                    tint = dlTint,
                    testTag = "rail_download_button",
                    onClick = {
                        bridge.userInteractionTickState.intValue++
                        if (isDownloadFailed) {
                            viewModel.retryDownload(playKey)
                        } else {
                            onOpenDownload()
                        }
                    }
                )

                CleanRailAction(
                    icon = Icons.Default.MoreHoriz,
                    label = "More",
                    tint = overlayFg,
                    testTag = "top_more_button",
                    onClick = {
                        bridge.userInteractionTickState.intValue++
                        onOpenMore()
                    }
                )
            }
        }

        // Clean Bottom Editorial Metadata (hidden in Clean View & Lock) + Hairline Scrubber (always active)
        Column(
            modifier = Modifier
                .align(Alignment.BottomStart)
                .fillMaxWidth()
                .displayCutoutPadding()
                .navigationBarsPadding()
                .padding(bottom = bottomDockOffset)
        ) {
            // Seamless Bottom-Left Episode Up-Next Indicator (1.5s transition toast)
            AnimatedVisibility(
                visible = !isInPipMode && episodeSwitchBanner != null && !isActivelyScrubbing,
                enter = fadeIn(tween(160)) + slideInVertically(initialOffsetY = { it / 3 }),
                exit = fadeOut(tween(220)),
                modifier = Modifier.padding(start = 14.dp, bottom = 6.dp)
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    modifier = Modifier
                        .clip(RoundedCornerShape(50))
                        .background(Color(0xAA090D16))
                        .border(0.7.dp, hudAccent.copy(alpha = 0.55f), RoundedCornerShape(50))
                        .padding(horizontal = 11.dp, vertical = 4.dp)
                ) {
                    Icon(
                        imageVector = Icons.Default.PlayArrow,
                        contentDescription = null,
                        tint = hudAccent,
                        modifier = Modifier.size(13.dp)
                    )
                    Text(
                        text = episodeSwitchBanner.orEmpty(),
                        fontFamily = JetBrainsMono,
                        fontSize = 10.5.sp,
                        fontWeight = FontWeight.Bold,
                        color = Color.White
                    )
                }
            }

            if (!isInPipMode && !playbackLocked && !cleanViewMode && isCompactLandscape) {
                // Sleek YouTube/Cinema Landscape Action Bar (zero collision with Top Bar or Video Center)
                val isOfflineSaved = verifiedOfflineUrl != null
                val isDownloadFailed = !isOfflineSaved && activeEpisodeDownload?.failedReason != null
                val dlIcon = when {
                    isOfflineSaved -> Icons.Default.DownloadDone
                    isDownloadFailed -> Icons.Default.Refresh
                    activeEpisodeDownload?.paused == true || (activeEpisodeDownload != null && isDownloadQueuePaused) -> Icons.Default.PauseCircle
                    activeEpisodeDownload != null -> Icons.Default.Downloading
                    else -> Icons.Default.Download
                }
                val dlTint = when {
                    isOfflineSaved -> Color(0xFF34D399)
                    isDownloadFailed -> auraColors.danger
                    activeEpisodeDownload != null && (activeEpisodeDownload.paused || isDownloadQueuePaused) -> auraColors.warning
                    activeEpisodeDownload != null -> hudAccent
                    else -> overlayFg
                }
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 14.dp)
                        .graphicsLayer { alpha = alphaRead() },
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Row(
                        modifier = Modifier.weight(1f),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Text(
                            text = video.title,
                            style = TextStyle(
                                fontSize = 14.sp,
                                fontWeight = FontWeight.Bold,
                                color = overlayFg,
                                shadow = cinemaShadow
                            ),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f, fill = false)
                        )
                        Box(
                            contentAlignment = Alignment.Center,
                            modifier = Modifier
                                .heightIn(min = 48.dp)
                                .clickable {
                                    bridge.userInteractionTickState.intValue++
                                    onOpenEpisodes()
                                }
                                .testTag("open_episodes_bar")
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                modifier = Modifier
                                    .clip(RoundedCornerShape(10.dp))
                                    .background(Color(0x8C0A0E18))
                                    .border(0.75.dp, Color.White.copy(alpha = 0.24f), RoundedCornerShape(10.dp))
                                    .padding(horizontal = 9.dp, vertical = 5.dp)
                            ) {
                                Icon(
                                    imageVector = Icons.AutoMirrored.Filled.FormatListBulleted,
                                    contentDescription = null,
                                    tint = overlayFg,
                                    modifier = Modifier.size(13.dp)
                                )
                                Spacer(modifier = Modifier.width(4.dp))
                                Text(
                                    text = "EP $epNum/$totalEpisodes",
                                    fontFamily = JetBrainsMono,
                                    fontSize = 11.sp,
                                    fontWeight = FontWeight.Bold,
                                    color = overlayFg,
                                    maxLines = 1
                                )
                            }
                        }
                    }
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(2.dp)
                    ) {
                        IconButton(
                            onClick = {
                                bridge.userInteractionTickState.intValue++
                                haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                viewModel.toggleFavorite(video)
                            },
                            modifier = Modifier
                                .size(48.dp)
                                .testTag("rail_save_button")
                        ) {
                            Icon(
                                imageVector = if (isFav) Icons.Default.Star else Icons.Outlined.StarBorder,
                                contentDescription = if (isFav) "Saved" else "Fav",
                                tint = if (isFav) Color(0xFFFBBF24) else overlayFg,
                                modifier = Modifier.size(21.dp)
                            )
                        }
                        IconButton(
                            onClick = {
                                bridge.userInteractionTickState.intValue++
                                onOpenComments()
                            },
                            modifier = Modifier
                                .size(48.dp)
                                .testTag("rail_comments_button")
                        ) {
                            Icon(
                                imageVector = Icons.AutoMirrored.Filled.Comment,
                                contentDescription = "Comments",
                                tint = overlayFg,
                                modifier = Modifier.size(20.dp)
                            )
                        }
                        IconButton(
                            onClick = {
                                bridge.userInteractionTickState.intValue++
                                if (isDownloadFailed) viewModel.retryDownload(playKey) else onOpenDownload()
                            },
                            modifier = Modifier
                                .size(48.dp)
                                .testTag("rail_download_button")
                        ) {
                            Icon(
                                imageVector = dlIcon,
                                contentDescription = "Download",
                                tint = dlTint,
                                modifier = Modifier.size(21.dp)
                            )
                        }
                        IconButton(
                            onClick = {
                                bridge.userInteractionTickState.intValue++
                                onOpenMore()
                            },
                            modifier = Modifier
                                .size(48.dp)
                                .testTag("top_more_button")
                        ) {
                            Icon(
                                imageVector = Icons.Default.MoreHoriz,
                                contentDescription = "More",
                                tint = overlayFg,
                                modifier = Modifier.size(22.dp)
                            )
                        }
                        if (onToggleRotate != null) {
                            IconButton(
                                onClick = onToggleRotate,
                                modifier = Modifier
                                    .size(48.dp)
                                    .testTag("landscape_exit_fullscreen_button")
                            ) {
                                Icon(
                                    imageVector = Icons.Default.FullscreenExit,
                                    contentDescription = "Exit Full Screen",
                                    tint = overlayFg,
                                    modifier = Modifier.size(22.dp)
                                )
                            }
                        }
                    }
                }
            } else if (!isInPipMode && !playbackLocked && !cleanViewMode) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(start = 14.dp, end = 72.dp)
                        .graphicsLayer { alpha = alphaRead() }
                ) {
                    val resolvedAuthor = remember(video.author, detail?.author) {
                        val base = detail?.author?.takeIf { it.name.isNotBlank() } ?: video.author
                        base.copy(name = com.aurastream.app.data.AuraSecurityGuard.sanitizeAuthorDisplayName(base.name))
                    }
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Box(
                            contentAlignment = Alignment.CenterStart,
                            modifier = Modifier
                                .clickable {
                                    bridge.userInteractionTickState.intValue++
                                    val resolvedId = viewModel.resolveAuthorId(resolvedAuthor)
                                    viewModel.pushSubScreen(
                                        SubScreen.CreatorProfile(resolvedAuthor.copy(id = resolvedId))
                                    )
                                }
                                .padding(vertical = 2.dp)
                                .testTag("player_creator_pill")
                        ) {
                            Text(
                                text = "@${resolvedAuthor.name}",
                                style = TextStyle(
                                    fontSize = 13.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    color = overlayFg.copy(alpha = 0.90f),
                                    shadow = cinemaShadow
                                ),
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                        if (isPlayingOfflineFile) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(3.dp),
                                modifier = Modifier
                                    .clip(RoundedCornerShape(50))
                                    .background(Color(0x52090D16))
                                    .border(0.7.dp, Color(0x8834D399), RoundedCornerShape(50))
                                    .padding(horizontal = 6.dp, vertical = 1.5.dp)
                            ) {
                                Icon(
                                    imageVector = Icons.Default.OfflinePin,
                                    contentDescription = "Offline video",
                                    tint = Color(0xFF34D399),
                                    modifier = Modifier.size(10.dp)
                                )
                                Text(
                                    text = "OFFLINE",
                                    fontFamily = JetBrainsMono,
                                    fontSize = 8.5.sp,
                                    fontWeight = FontWeight.Bold,
                                    color = overlayFg
                                )
                            }
                        }
                    }

                    Text(
                        text = video.title,
                        style = TextStyle(
                            fontSize = 16.sp,
                            lineHeight = 20.sp,
                            fontWeight = FontWeight.Bold,
                            color = overlayFg,
                            shadow = cinemaShadow
                        ),
                        maxLines = if (descExpanded) 2 else 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier
                            .clickable(enabled = videoDescription.isNotBlank()) {
                                bridge.userInteractionTickState.intValue++
                                descExpanded = !descExpanded
                            }
                            .padding(vertical = 1.dp)
                    )

                    if (videoDescription.isNotBlank() && descExpanded) {
                        Spacer(modifier = Modifier.height(2.dp))
                        Text(
                            text = videoDescription,
                            style = TextStyle(
                                fontSize = 12.sp,
                                lineHeight = 16.sp,
                                color = overlaySubFg,
                                shadow = cinemaShadow
                            ),
                            maxLines = 3,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier
                                .clickable {
                                    bridge.userInteractionTickState.intValue++
                                    descExpanded = false
                                }
                                .padding(vertical = 1.dp)
                        )
                    }

                    Spacer(modifier = Modifier.height(5.dp))

                    // Episodes Pill + optional 1-Tap Full Screen pill for wide/horizontal videos
                    val showWideFullscreenPill = activeVideoAspectRatio > 1.05f && isPortraitViewport && onToggleRotate != null
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Box(
                            contentAlignment = Alignment.CenterStart,
                            modifier = Modifier
                                .weight(1f, fill = false)
                                .heightIn(min = 34.dp)
                                .clickable {
                                    bridge.userInteractionTickState.intValue++
                                    onOpenEpisodes()
                                }
                                .testTag("open_episodes_bar")
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                modifier = Modifier
                                    .clip(RoundedCornerShape(12.dp))
                                    .background(Color(0x8C0A0E18))
                                    .border(0.75.dp, Color.White.copy(alpha = 0.24f), RoundedCornerShape(12.dp))
                                    .padding(horizontal = 10.dp, vertical = 6.dp)
                            ) {
                                Icon(
                                    imageVector = Icons.AutoMirrored.Filled.FormatListBulleted,
                                    contentDescription = null,
                                    tint = overlayFg.copy(alpha = 0.92f),
                                    modifier = Modifier.size(14.dp)
                                )
                                Spacer(modifier = Modifier.width(6.dp))
                                Text(
                                    text = if (showWideFullscreenPill) "EP $epNum/$totalEpisodes" else "EP $epNum / $totalEpisodes · Episodes",
                                    style = MaterialTheme.typography.labelLarge,
                                    fontSize = 12.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    color = overlayFg,
                                    maxLines = 1,
                                    softWrap = false,
                                    overflow = TextOverflow.Ellipsis
                                )
                                Spacer(modifier = Modifier.width(3.dp))
                                Icon(
                                    imageVector = Icons.AutoMirrored.Filled.KeyboardArrowRight,
                                    contentDescription = "Open episodes",
                                    tint = overlaySubFg,
                                    modifier = Modifier.size(16.dp)
                                )
                            }
                        }

                        if (showWideFullscreenPill) {
                            Box(
                                contentAlignment = Alignment.Center,
                                modifier = Modifier
                                    .heightIn(min = 34.dp)
                                    .clickable {
                                        bridge.userInteractionTickState.intValue++
                                        onToggleRotate?.invoke()
                                    }
                                    .testTag("wide_video_fullscreen_button")
                            ) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                                    modifier = Modifier
                                        .clip(RoundedCornerShape(10.dp))
                                        .background(Color(0x7A090D16))
                                        .border(0.75.dp, auraColors.accent.copy(alpha = 0.65f), RoundedCornerShape(10.dp))
                                        .padding(horizontal = 10.dp, vertical = 6.dp)
                                ) {
                                    Icon(
                                        imageVector = Icons.Default.Fullscreen,
                                        contentDescription = "Full Screen",
                                        tint = Color.White,
                                        modifier = Modifier.size(15.dp)
                                    )
                                    Text(
                                        text = "Full Screen",
                                        style = MaterialTheme.typography.labelMedium,
                                        fontSize = 11.5.sp,
                                        fontWeight = FontWeight.SemiBold,
                                        color = Color.White,
                                        maxLines = 1
                                    )
                                }
                            }
                        }
                    }
                }
            }

            if (!isInPipMode) {
                PlayerTimelineOverlay(
                    timelineState = timelineState,
                    isPaused = !isPlaying,
                    isBuffering = isBuffering,
                    interactive = true,
                    accentColor = auraColors.accent,
                    onSeekTo = { targetSec -> bridge.onSeekTo(targetSec) },
                    modifier = Modifier
                        .padding(horizontal = 14.dp)
                        .graphicsLayer { alpha = pagerOverlayAlphaProvider?.invoke() ?: pagerOverlayAlpha }
                )
            }
        }

        // Render interactive English CC layer above bottom scrim/chrome so captions stay sharp & draggable in landscape
        if (!isInPipMode && ccEnabled && subtitleTrack != null) {
            ActivePlayerSubtitleLayer(
                subtitleTrack = subtitleTrack,
                subtitleOffsetMs = subtitleOffsetMs,
                timelineState = timelineState,
                cleanViewMode = cleanViewMode || playbackLocked,
                ccTextScale = ccTextScale,
                ccStyle = ccStyle,
                ccBgOpacity = ccBgOpacity,
                ccPosX = ccPosX,
                ccPosY = ccPosY,
                bottomDockOffset = subtitleBottomDockOffset,
                bridge = bridge,
                viewModel = viewModel
            )
        }
    }
}

/** Isolates 35ms timeline position reads from the full player overlay tree. */
@Composable
private fun ActivePlayerSubtitleLayer(
    subtitleTrack: EpisodeSubtitleTrack,
    subtitleOffsetMs: Long = 0L,
    timelineState: PlaybackTimelineState,
    cleanViewMode: Boolean,
    ccTextScale: Float,
    ccStyle: CcStyle,
    ccBgOpacity: Float,
    ccPosX: Float,
    ccPosY: Float,
    bottomDockOffset: androidx.compose.ui.unit.Dp,
    bridge: ActivePlayerBridge,
    viewModel: AuraViewModel
) {
    val activeCue by remember(subtitleTrack.cues, timelineState, subtitleOffsetMs) {
        derivedStateOf {
            val posMs = if (timelineState.isScrubbing) {
                timelineState.scrubPreviewSec.toLong() * 1000L
            } else {
                timelineState.positionMs
            }
            val shiftedLookupMs = posMs - subtitleOffsetMs
            if (shiftedLookupMs < 0L) null
            else com.aurastream.app.data.VoiceSubtitleEngine.findActiveCue(subtitleTrack.cues, shiftedLookupMs)
        }
    }
    BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
        val isLandscapeNow = maxWidth > maxHeight
        InteractiveSubtitleOverlay(
            subtitleTrack = subtitleTrack,
            activePosMs = 0L,
            precomputedActiveCue = activeCue,
            usePrecomputedActiveCue = true,
            cleanViewMode = cleanViewMode,
            cinemaShadow = PLAYER_CINEMA_SHADOW,
            ccTextScale = ccTextScale,
            ccStyle = ccStyle,
            ccBgOpacity = ccBgOpacity,
            ccPosX = ccPosX,
            ccPosY = ccPosY,
            bottomDockOffset = bottomDockOffset,
            defaultPosX = if (isLandscapeNow) DEFAULT_CC_LANDSCAPE_POS_X else com.aurastream.app.data.VoiceSubtitleEngine.DEFAULT_CC_POS_X,
            defaultPosY = if (isLandscapeNow) DEFAULT_CC_LANDSCAPE_POS_Y else com.aurastream.app.data.VoiceSubtitleEngine.DEFAULT_CC_POS_Y,
            onGestureActiveChanged = { active ->
                bridge.isInteractingWithCcState.value = active
            },
            onCommitTransform = { x, y, scale ->
                if (isLandscapeNow) {
                    viewModel.setCcLandscapeTransform(x, y, scale)
                } else {
                    viewModel.setCcTransform(x, y, scale, persist = true)
                }
            },
            onResetTransform = {
                viewModel.resetCcOrientationTransform(isLandscape = isLandscapeNow, showFeedback = false)
            }
        )
    }
}

internal fun resolvePlayerChromeIdleAlpha(
    isActivelyScrubbing: Boolean,
    isOverlayAutoDimmed: Boolean,
    isPlaying: Boolean,
    isCompactLandscape: Boolean
): Float {
    return when {
        isActivelyScrubbing -> 0.10f
        isOverlayAutoDimmed && isPlaying -> if (isCompactLandscape) 0.72f else 0.56f
        else -> 1f
    }
}
