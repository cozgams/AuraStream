package com.aurastream.app.ui.screens

import android.content.Context
import android.media.AudioManager
import android.provider.Settings
import android.view.Gravity
import android.view.TextureView
import android.view.ViewGroup
import android.widget.FrameLayout
import androidx.annotation.OptIn as AndroidOptIn
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.awaitVerticalTouchSlopOrCancellation
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.gestures.waitForUpOrCancellation
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChange
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalInspectionMode
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.zIndex
import androidx.media3.common.C
import androidx.media3.common.PlaybackException
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.Player
import androidx.media3.common.VideoSize
import androidx.media3.common.util.UnstableApi
import com.aurastream.app.data.AuraApiClient
import com.aurastream.app.data.DeviceMemoryProfile
import com.aurastream.app.data.PlayInfo
import com.aurastream.app.data.StreamQualityMode
import com.aurastream.app.data.VideoCard
import com.aurastream.app.data.VideoScaleMode
import com.aurastream.app.data.WifiTurboController
import com.aurastream.app.data.runSuspendCatching
import com.aurastream.app.ui.AuraViewModel
import com.aurastream.app.ui.components.DecryptingCoverImage
import com.aurastream.app.ui.components.formatDurationSec
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import java.util.concurrent.atomic.AtomicReference

/**
 * Individual vertical drama player page managing ExoPlayer playback binding,
 * GPU TextureView framing, automatic letterbox detection, and full touch gestures.
 * Extracted from HomeFeedScreen for modularity and maintainability.
 * This App Created by AAA. All rights reserved.
 */
@AndroidOptIn(UnstableApi::class)
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun DramaPlayerPage(
    video: VideoCard,
    nextFeedVideo: VideoCard?,
    epNum: Int,
    playInfo: PlayInfo?,
    isActivePage: Boolean,
    isPagerSettled: Boolean,
    isContextFeed: Boolean,
    isOfflineOnlyFeed: Boolean,
    isInPipMode: Boolean,
    videoScaleMode: VideoScaleMode,
    onSetVideoScaleMode: (VideoScaleMode) -> Unit,
    playerBundle: AuraPlayerBundle?,
    sharedHeaders: AtomicReference<Map<String, String>>,
    pageState: DramaPlayerPageState,
    activeBridge: ActivePlayerBridge?,
    viewModel: AuraViewModel,
    onAdvanceToNextSeries: (() -> Unit)?
) {
    val context = LocalContext.current
    val activity = remember(context) { context.findActivity() }
    val isInPreviewOrRobolectric = LocalInspectionMode.current

    val detail = pageState.detail
    val totalEpisodes = maxOf(
        detail?.episodeCount ?: 0,
        detail?.totalEpisodes ?: 0,
        detail?.episodes?.size ?: 0,
        video.episodeCount,
        video.totalEpisodes,
        1
    )

    val fallbackBridge = remember(video.id, epNum) {
        val resumeSec = viewModel.getResumePositionSec(video.id, epNum)
        val knownDur = (playInfo?.duration ?: 0).coerceAtLeast(0)
        val safeIntro = if (knownDur > pageState.autoSkipIntroSec + 6) pageState.autoSkipIntroSec else 0
        val clampedResume = if (knownDur > 3) resumeSec.coerceAtMost(knownDur - 3) else resumeSec
        ActivePlayerBridge(
            videoId = video.id,
            epNum = epNum,
            timelineState = PlaybackTimelineState(
                initialPosSec = maxOf(clampedResume, safeIntro).coerceAtLeast(0),
                initialDurationSec = knownDur
            )
        )
    }
    val bridge = activeBridge ?: fallbackBridge

    var isPlaying by bridge.isPlayingState
    var isHolding2x by bridge.isHolding2xState
    var descExpanded by bridge.descExpandedState
    var firstFrameRendered by remember(video.id, epNum) { mutableStateOf(false) }
    var videoAspectRatio by remember(video.id, epNum) { mutableFloatStateOf(9f / 16f) }
    val bakedLetterboxZoom = 1f
    var userPinchZoom by remember(video.id, epNum) { mutableFloatStateOf(1f) }
    var userPanX by remember(video.id, epNum) { mutableFloatStateOf(0f) }
    var userPanY by remember(video.id, epNum) { mutableFloatStateOf(0f) }
    var zoomHudTick by remember(video.id, epNum) { mutableIntStateOf(0) }
    LaunchedEffect(activeBridge, videoAspectRatio) {
        activeBridge?.videoAspectRatioState?.floatValue = videoAspectRatio
    }
    LaunchedEffect(activeBridge, userPinchZoom) {
        activeBridge?.videoPinchZoomState?.floatValue = userPinchZoom
    }
    LaunchedEffect(activeBridge, zoomHudTick) {
        if (zoomHudTick > 0) {
            delay(1_200L)
            activeBridge?.videoZoomHudVisibleState?.value = false
        }
    }
    LaunchedEffect(activeBridge, video.id, epNum) {
        activeBridge?.onResetVideoZoom = {
            userPinchZoom = 1f
            userPanX = 0f
            userPanY = 0f
            activeBridge?.videoZoomHudVisibleState?.value = true
            zoomHudTick++
        }
    }
    val currentOrientation = androidx.compose.ui.platform.LocalConfiguration.current.orientation
    var lastZoomOrientation by remember(video.id, epNum) { mutableIntStateOf(currentOrientation) }
    LaunchedEffect(currentOrientation) {
        if (lastZoomOrientation != currentOrientation) {
            lastZoomOrientation = currentOrientation
            if (userPinchZoom != 1f || userPanX != 0f || userPanY != 0f) {
                userPinchZoom = 1f
                userPanX = 0f
                userPanY = 0f
                activeBridge?.videoPinchZoomState?.floatValue = 1f
                activeBridge?.videoZoomHudVisibleState?.value = false
            }
        }
    }
    var activeTextureViewRef by remember(video.id) { mutableStateOf<TextureView?>(null) }
    var lastPreparedUrl by remember(video.id, epNum) { mutableStateOf<String?>(null) }
    var prepareRetryNonce by remember(video.id, epNum) { mutableIntStateOf(0) }

    // Isolated timeline holder so 500ms playback updates NEVER recompose DramaPlayerPage or AndroidView
    val timelineState = bridge.timelineState
    var appliedIntroSkip by remember(video.id, epNum) { mutableStateOf(false) }

    var seekStepFeedback by bridge.seekStepFeedbackState
    var seekStepTimeRange by bridge.seekStepTimeRangeState
    var seekOriginSec by remember(video.id, epNum) { mutableIntStateOf(0) }
    var seekStepSide by bridge.seekStepSideState // -1 left, 0 center, +1 right
    var seekAccumulatorSec by remember(video.id, epNum) { mutableIntStateOf(0) }
    var brightnessHudValue by bridge.brightnessHudValueState
    var volumeHudValue by bridge.volumeHudValueState
    var userInteractionTick by bridge.userInteractionTickState
    var isOverlayAutoDimmed by bridge.isOverlayAutoDimmedState

    val offlineEpsForVideo = pageState.offlineEpsForVideo
    val nextOfflineEp = remember(offlineEpsForVideo, epNum) {
        offlineEpsForVideo.firstOrNull { it > epNum }
    }
    val verifiedOfflineUrl = pageState.verifiedOfflineUrl
    val playError = pageState.playError
    val candidateStreams = remember(
        isOfflineOnlyFeed,
        verifiedOfflineUrl,
        playInfo?.videoUrl,
        playInfo?.videoUrlHevc,
        playInfo?.fallbackVideoUrl,
        pageState.preferHevc
    ) {
        if (isOfflineOnlyFeed) {
            listOfNotNull(verifiedOfflineUrl)
        } else {
            val onlinePrimary = if (pageState.preferHevc && !playInfo?.videoUrlHevc.isNullOrBlank()) {
                playInfo?.videoUrlHevc
            } else {
                playInfo?.videoUrl
            }
            val onlineSecondary = if (onlinePrimary == playInfo?.videoUrlHevc) {
                playInfo?.videoUrl
            } else {
                playInfo?.videoUrlHevc
            }
            listOfNotNull(
                verifiedOfflineUrl,
                onlinePrimary?.takeIf { it.isNotBlank() },
                onlineSecondary?.takeIf { it.isNotBlank() },
                playInfo?.fallbackVideoUrl?.takeIf { it.isNotBlank() }
            ).distinct()
        }
    }
    var fallbackIndex by remember(video.id, epNum) { mutableIntStateOf(0) }
    var streamExhausted by remember(video.id, epNum) { mutableStateOf(false) }
    var autoRefreshedToken by remember(video.id, epNum) { mutableStateOf(false) }
    var autoPlayerRetryCount by remember(video.id, epNum) { mutableIntStateOf(0) }
    var pendingAutoPlayerRetry by remember(video.id, epNum) { mutableStateOf(false) }
    var codecRecoveryCount by remember(video.id, epNum) { mutableIntStateOf(0) }
    var pendingCodecRecovery by remember(video.id, epNum) { mutableStateOf(false) }
    var waitingForPlayRefresh by remember(video.id, epNum) { mutableStateOf(false) }
    var preRefreshUrlKey by remember(video.id, epNum) { mutableStateOf<String?>(null) }
    var preRefreshPlayInfo by remember(video.id, epNum) { mutableStateOf<Any?>(null) }
    val offlineEpisodeMissing = isOfflineOnlyFeed && verifiedOfflineUrl.isNullOrBlank()
    val safeFallbackIndex = fallbackIndex.coerceIn(0, (candidateStreams.size - 1).coerceAtLeast(0))
    val activeStreamUrl = candidateStreams.getOrNull(safeFallbackIndex)
    val isPlayingOfflineFile = activeStreamUrl?.startsWith("file://") == true
    val hasPlayFetchError = activeStreamUrl.isNullOrBlank() && !playError.isNullOrBlank()
    var isBuffering by bridge.isBufferingState
    LaunchedEffect(video.id, epNum, bridge) {
        isBuffering = candidateStreams.isEmpty() && !offlineEpisodeMissing && !hasPlayFetchError
    }
    LaunchedEffect(playInfo?.duration, bridge) {
        val infoDur = (playInfo?.duration ?: 0).coerceAtLeast(0)
        if (infoDur > 0 && bridge.timelineState.durationSec <= 0) {
            bridge.timelineState.durationSec = infoDur
        }
    }

    LaunchedEffect(offlineEpisodeMissing, hasPlayFetchError, streamExhausted, bridge) {
        if (offlineEpisodeMissing || hasPlayFetchError || streamExhausted) {
            isBuffering = false
        }
    }

    val latestPlayInfo by rememberUpdatedState(playInfo)
    val latestPlayError by rememberUpdatedState(playError)
    val latestCandidateStreams by rememberUpdatedState(candidateStreams)
    val latestIsProbingLines by rememberUpdatedState(pageState.isProbingLines)

    LaunchedEffect(waitingForPlayRefresh, playInfo, playInfo?.videoUrl, playInfo?.videoUrlHevc, playError, pageState.isProbingLines, video.id, epNum) {
        if (!waitingForPlayRefresh) return@LaunchedEffect
        val latestUrlKey = "${playInfo?.videoUrl.orEmpty()}|${playInfo?.videoUrlHevc.orEmpty()}"
        val hasFreshPlayInfo = playInfo != null && preRefreshPlayInfo != null && playInfo !== preRefreshPlayInfo
        if ((latestUrlKey != preRefreshUrlKey || hasFreshPlayInfo) && latestUrlKey != "|") {
            waitingForPlayRefresh = false
            preRefreshUrlKey = null
            preRefreshPlayInfo = null
            lastPreparedUrl = null
            prepareRetryNonce++
            fallbackIndex = 0
            isBuffering = true
            isPlaying = true
        } else if (playError != null && !pageState.isProbingLines) {
            waitingForPlayRefresh = false
            preRefreshUrlKey = null
            preRefreshPlayInfo = null
            isBuffering = false
            streamExhausted = true
        }
    }

    LaunchedEffect(waitingForPlayRefresh, pageState.isProbingLines, video.id, epNum) {
        if (!waitingForPlayRefresh || pageState.isProbingLines) return@LaunchedEffect
        delay(4_500L)
        if (waitingForPlayRefresh && !latestIsProbingLines) {
            waitingForPlayRefresh = false
            val curUrlKey = "${latestPlayInfo?.videoUrl.orEmpty()}|${latestPlayInfo?.videoUrlHevc.orEmpty()}"
            val hasFreshPlayInfo = latestPlayInfo != null && preRefreshPlayInfo != null && latestPlayInfo !== preRefreshPlayInfo
            val hasNewUrl = (curUrlKey != preRefreshUrlKey || hasFreshPlayInfo) && curUrlKey != "|"
            preRefreshUrlKey = null
            preRefreshPlayInfo = null
            if (hasNewUrl || (latestPlayError == null && latestCandidateStreams.isNotEmpty())) {
                lastPreparedUrl = null
                prepareRetryNonce++
                fallbackIndex = 0
                isBuffering = true
            } else {
                isBuffering = false
                streamExhausted = true
            }
        }
    }

    LaunchedEffect(pendingAutoPlayerRetry, video.id, epNum) {
        if (pendingAutoPlayerRetry) {
            delay(if (autoPlayerRetryCount <= 1) 900L else 2200L)
            pendingAutoPlayerRetry = false
            preRefreshUrlKey = "${latestPlayInfo?.videoUrl.orEmpty()}|${latestPlayInfo?.videoUrlHevc.orEmpty()}"
            preRefreshPlayInfo = latestPlayInfo
            waitingForPlayRefresh = true
            fallbackIndex = 0
            isBuffering = true
            isPlaying = true
            viewModel.ensureVideoDetailLoaded(video.id, epNum, forceRefreshPlay = true)
        }
    }

    LaunchedEffect(pendingCodecRecovery, video.id, epNum, playerBundle, isActivePage, pageState.isHostForeground) {
        if (pendingCodecRecovery && pageState.isHostForeground) {
            delay(350L)
            pendingCodecRecovery = false
            val activePlayer = if (isActivePage) playerBundle?.player else null
            if (activePlayer != null) {
                val resumeMs = timelineState.positionMs.coerceAtLeast(0L)
                val recoveredInPlace = runCatching {
                    activePlayer.stop()
                    if (activePlayer.mediaItemCount > 0) {
                        if (resumeMs > 0L) activePlayer.seekTo(resumeMs)
                        activePlayer.prepare()
                        activePlayer.playWhenReady = shouldPlayPlayerNow(isPlaying, pageState.isHostForeground, pageState.isAppLocked)
                        true
                    } else {
                        false
                    }
                }.getOrDefault(false)
                if (!recoveredInPlace) {
                    lastPreparedUrl = null
                    prepareRetryNonce++
                }
            } else {
                lastPreparedUrl = null
                prepareRetryNonce++
            }
        }
    }

    LaunchedEffect(playInfo?.videoUrl, playInfo?.videoUrlHevc, playError, candidateStreams.size) {
        if (streamExhausted && playError == null && candidateStreams.isNotEmpty() && !isPlayingOfflineFile) {
            streamExhausted = false
            autoRefreshedToken = false
            autoPlayerRetryCount = 0
            pendingAutoPlayerRetry = false
            codecRecoveryCount = 0
            pendingCodecRecovery = false
            lastPreparedUrl = null
            prepareRetryNonce++
            fallbackIndex = 0
            isBuffering = true
            isPlaying = true
        }
    }

    val haptic = LocalHapticFeedback.current
    var showBufferingSpinner by bridge.showBufferingSpinnerState
    LaunchedEffect(isBuffering, isPlaying, streamExhausted, offlineEpisodeMissing, hasPlayFetchError, isPlayingOfflineFile, bridge) {
        if (isBuffering && isPlaying && !streamExhausted && !offlineEpisodeMissing && !hasPlayFetchError) {
            // Silent grace window so fast streams start cleanly with zero spinner flash
            delay(if (isPlayingOfflineFile) 320L else 420L)
            showBufferingSpinner = true
        } else {
            showBufferingSpinner = false
        }
    }

    // Quiet brief episode transition badge when switching episodes inside the same drama
    var lastShownEpForVideo by remember(video.id) { mutableIntStateOf(epNum) }
    var episodeSwitchBanner by bridge.episodeSwitchBannerState
    LaunchedEffect(video.id, epNum, isActivePage, bridge) {
        if (isActivePage && epNum != lastShownEpForVideo) {
            lastShownEpForVideo = epNum
            episodeSwitchBanner = "Playing EP $epNum..."
            delay(1500L)
            episodeSwitchBanner = null
        }
    }

    // Auto-dimming cinema overlay after 3 seconds of uninterrupted active playback
    val isCurrentlyScrubbing = timelineState.isScrubbing
    LaunchedEffect(
        isActivePage,
        isPlaying,
        isBuffering,
        isCurrentlyScrubbing,
        descExpanded,
        seekStepFeedback,
        brightnessHudValue,
        volumeHudValue,
        userInteractionTick,
        bridge
    ) {
        if (isActivePage &&
            isPlaying &&
            !isBuffering &&
            !isCurrentlyScrubbing &&
            !descExpanded &&
            seekStepFeedback == null &&
            brightnessHudValue == null &&
            volumeHudValue == null
        ) {
            isOverlayAutoDimmed = false
            delay(3000L)
            isOverlayAutoDimmed = true
        } else {
            isOverlayAutoDimmed = false
        }
    }

    val exoPlayer = if (isActivePage) playerBundle?.player else null

    val latestTotalEpisodes by rememberUpdatedState(totalEpisodes)
    val latestNextOfflineEp by rememberUpdatedState(nextOfflineEp)
    val latestIsPlayingOfflineFile by rememberUpdatedState(isPlayingOfflineFile)
    val latestStopAfterOneEp by rememberUpdatedState(pageState.stopAfterOneEp)
    val latestLoopSingleEpisode by rememberUpdatedState(pageState.loopSingleEpisode)
    val latestIsContextFeed by rememberUpdatedState(isContextFeed)
    val latestIsOfflineOnlyFeed by rememberUpdatedState(isOfflineOnlyFeed)
    val latestHasNextFeedVideo by rememberUpdatedState(nextFeedVideo != null)
    val latestOnAdvanceToNextSeries by rememberUpdatedState(onAdvanceToNextSeries)
    val latestPlayHeaders by rememberUpdatedState(playInfo?.headers)
    val latestAutoSkipIntroSec by rememberUpdatedState(pageState.autoSkipIntroSec)
    val latestVideoScaleMode by rememberUpdatedState(videoScaleMode)
    val latestOnSetVideoScaleMode by rememberUpdatedState(onSetVideoScaleMode)
    val latestIsMuted by rememberUpdatedState(pageState.isMuted)
    val latestEffectiveSpeed by rememberUpdatedState(if (isHolding2x) 2.0f else pageState.playbackSpeed)

    val latestActiveStreamUrl by rememberUpdatedState(activeStreamUrl)
    val activeExpectedMediaUri = remember(activeStreamUrl) {
        resolveExpectedMediaUri(activeStreamUrl)
    }
    val latestActiveExpectedMediaUri by rememberUpdatedState(activeExpectedMediaUri)

    // Keep Player.Listener registered cleanly across 1Hz timeline ticks so onRenderedFirstFrame() is never dropped
    DisposableEffect(exoPlayer, isActivePage, video.id, epNum, bridge) {
        if (exoPlayer == null || !isActivePage) {
            onDispose { }
        } else {
            fun isPreparedForActiveStream(): Boolean {
                val expectedUri = latestActiveExpectedMediaUri
                if (expectedUri.isNullOrBlank()) return false
                val curUri = runCatching {
                    exoPlayer.currentMediaItem?.localConfiguration?.uri?.toString()
                }.getOrNull()
                return curUri == expectedUri
            }

            fun syncReadyFrameAndAspect(size: VideoSize) {
                if (!isPreparedForActiveStream()) return
                if (size.width > 0 && size.height > 0) {
                    val ratio = (size.width.toFloat() * size.pixelWidthHeightRatio) / size.height.toFloat()
                    if (ratio.isFinite() && ratio > 0.1f) {
                        videoAspectRatio = ratio
                    }
                    if (runCatching { exoPlayer.playbackState }.getOrDefault(Player.STATE_IDLE) == Player.STATE_READY) {
                        firstFrameRendered = true
                        isBuffering = false
                    }
                }
            }
            if (isPreparedForActiveStream()) {
                runCatching {
                    syncReadyFrameAndAspect(exoPlayer.videoSize)
                    if (exoPlayer.playbackState == Player.STATE_READY && exoPlayer.isPlaying) {
                        firstFrameRendered = true
                        isBuffering = false
                    }
                }
            }

            val listener = object : Player.Listener {
                override fun onVideoSizeChanged(videoSize: VideoSize) {
                    syncReadyFrameAndAspect(videoSize)
                }

                override fun onIsPlayingChanged(playingNow: Boolean) {
                    if (!isPreparedForActiveStream()) return
                    val readyPlaying = playingNow &&
                        runCatching { exoPlayer.playbackState == Player.STATE_READY }.getOrDefault(false)
                    if (readyPlaying) {
                        isBuffering = false
                        val vSize = runCatching { exoPlayer.videoSize }.getOrNull()
                        if (vSize != null && vSize.width > 0 && vSize.height > 0) {
                            firstFrameRendered = true
                        }
                    }
                }

                override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) {
                    if (!isPreparedForActiveStream()) return
                    val isExternalSystemChange =
                        reason == Player.PLAY_WHEN_READY_CHANGE_REASON_AUDIO_BECOMING_NOISY ||
                            reason == Player.PLAY_WHEN_READY_CHANGE_REASON_AUDIO_FOCUS_LOSS ||
                            reason == Player.PLAY_WHEN_READY_CHANGE_REASON_REMOTE
                    if (isExternalSystemChange && isPlaying != playWhenReady) {
                        isPlaying = playWhenReady
                    }
                }

                override fun onPlaybackStateChanged(playbackState: Int) {
                    if (!isPreparedForActiveStream()) return
                    isBuffering = playbackState == Player.STATE_BUFFERING
                    if (playbackState == Player.STATE_READY) {
                        isBuffering = false
                        runCatching { syncReadyFrameAndAspect(exoPlayer.videoSize) }
                        val dur = runCatching { (exoPlayer.duration.coerceAtLeast(0L) / 1000L).toInt() }.getOrDefault(0)
                        if (dur > 0) {
                            timelineState.durationSec = dur
                            val skipSec = latestAutoSkipIntroSec
                            val currentPosMs = runCatching { exoPlayer.currentPosition }.getOrDefault(Long.MAX_VALUE)
                            if (!appliedIntroSkip &&
                                skipSec > 0 &&
                                viewModel.getResumePositionSec(video.id, epNum) == 0 &&
                                dur > skipSec + 6 &&
                                currentPosMs < 2_500L
                            ) {
                                appliedIntroSkip = true
                                runCatching {
                                    val skipMs = skipSec * 1000L
                                    exoPlayer.seekTo(skipMs)
                                    timelineState.positionSec = skipSec
                                    timelineState.positionMs = skipMs
                                }
                            } else {
                                appliedIntroSkip = true
                            }
                        }
                    } else if (playbackState == Player.STATE_ENDED) {
                        if (!isPreparedForActiveStream()) return
                        val loopSyncReset = {
                            runCatching {
                                exoPlayer.seekTo(0L)
                                exoPlayer.playWhenReady = true
                            }
                        }
                        if (latestLoopSingleEpisode) {
                            loopSyncReset()
                        } else if (latestIsOfflineOnlyFeed) {
                            val advance = latestOnAdvanceToNextSeries
                            if (latestHasNextFeedVideo && advance != null) {
                                advance.invoke()
                            } else {
                                loopSyncReset()
                            }
                        } else if (latestStopAfterOneEp && !latestIsContextFeed) {
                            // 1-Episode Mode: stop advancing episodes of this drama and move cleanly to the next series when available
                            isPlaying = false
                            runCatching {
                                exoPlayer.pause()
                            }
                            if (latestHasNextFeedVideo) {
                                latestOnAdvanceToNextSeries?.invoke()
                            }
                        } else {
                            val onlineNow = viewModel.isOnlineRequestsAllowed()
                            val offlineNext = latestNextOfflineEp
                            val targetNextEp = when {
                                latestIsContextFeed && latestIsPlayingOfflineFile && offlineNext != null -> offlineNext
                                onlineNow && epNum < latestTotalEpisodes -> epNum + 1
                                !onlineNow -> offlineNext
                                else -> null
                            }
                            if (targetNextEp != null) {
                                viewModel.selectEpisode(video, targetNextEp, completedPreviousEp = true)
                            } else {
                                loopSyncReset()
                            }
                        }
                    }
                }

                override fun onRenderedFirstFrame() {
                    if (!isPreparedForActiveStream()) return
                    firstFrameRendered = true
                    waitingForPlayRefresh = false
                    isBuffering = false
                    codecRecoveryCount = 0
                    pendingAutoPlayerRetry = false
                    autoPlayerRetryCount = 0
                }

                override fun onPlayerError(error: PlaybackException) {
                    if (!isPreparedForActiveStream()) return
                    isBuffering = false
                    val isCodecReclaim = isRecoverableMediaCodecError(
                        errorCode = error.errorCode,
                        messageChain = collectThrowableMessageChain(error)
                    )
                    if (isCodecReclaim && codecRecoveryCount < 2) {
                        // Recover MediaCodec resource-manager evictions in-place without
                        // invalidating verified offline files or exhausting active streams.
                        codecRecoveryCount++
                        isBuffering = true
                        pendingCodecRecovery = true
                        return
                    }
                    val streams = latestCandidateStreams
                    val currentFallback = fallbackIndex.coerceIn(0, (streams.size - 1).coerceAtLeast(0))
                    val nextIndex = currentFallback + 1
                    val currentUrl = streams.getOrNull(currentFallback)
                    val currentlyOffline = currentUrl?.startsWith("file://") == true
                    if (currentlyOffline && !latestIsOfflineOnlyFeed && viewModel.isOnlineRequestsAllowed()) {
                        // Offline file failed while online: invalidate broken local verification and wait for refreshed online stream
                        viewModel.invalidateOfflineEpisodeVerification(video.id, epNum)
                        preRefreshUrlKey = "${latestPlayInfo?.videoUrl.orEmpty()}|${latestPlayInfo?.videoUrlHevc.orEmpty()}"
                        preRefreshPlayInfo = latestPlayInfo
                        waitingForPlayRefresh = true
                        fallbackIndex = 0
                        isBuffering = true
                        viewModel.ensureVideoDetailLoaded(video.id, epNum, forceRefreshPlay = true)
                    } else if (nextIndex < streams.size) {
                        lastPreparedUrl = null
                        prepareRetryNonce++
                        fallbackIndex = nextIndex
                    } else if (!autoRefreshedToken && !currentlyOffline && !latestIsOfflineOnlyFeed && viewModel.isOnlineRequestsAllowed()) {
                        autoRefreshedToken = true
                        autoPlayerRetryCount = (autoPlayerRetryCount + 1).coerceAtLeast(1)
                        preRefreshUrlKey = "${latestPlayInfo?.videoUrl.orEmpty()}|${latestPlayInfo?.videoUrlHevc.orEmpty()}"
                        preRefreshPlayInfo = latestPlayInfo
                        waitingForPlayRefresh = true
                        fallbackIndex = 0
                        isBuffering = true
                        runCatching { exoPlayer.pause() }
                        viewModel.ensureVideoDetailLoaded(video.id, epNum, forceRefreshPlay = true)
                    } else if (autoPlayerRetryCount < 2 && !currentlyOffline && !latestIsOfflineOnlyFeed && viewModel.isOnlineRequestsAllowed()) {
                        autoPlayerRetryCount++
                        isBuffering = true
                        pendingAutoPlayerRetry = true
                    } else {
                        pendingAutoPlayerRetry = false
                        streamExhausted = true
                        runCatching {
                            exoPlayer.stop()
                            exoPlayer.clearMediaItems()
                        }
                    }
                }
            }
            runCatching { exoPlayer.addListener(listener) }
            onDispose {
                runCatching { exoPlayer.removeListener(listener) }
            }
        }
    }

    // Apply dynamic streaming quality constraints and disable unused text track parsing
    val deviceMemoryBudget = remember(context) { DeviceMemoryProfile.detect(context) }
    LaunchedEffect(pageState.streamQualityMode, exoPlayer, isActivePage, isPlayingOfflineFile) {
        if (exoPlayer != null && isActivePage) {
            runCatching {
                val budget = deviceMemoryBudget
                val params = exoPlayer.trackSelectionParameters.buildUpon()
                    .setTrackTypeDisabled(C.TRACK_TYPE_TEXT, true)
                if (isPlayingOfflineFile) {
                    params.clearVideoSizeConstraints()
                        .setMaxVideoBitrate(Int.MAX_VALUE)
                        .setMaxVideoFrameRate(60)
                } else {
                    when (pageState.streamQualityMode) {
                        StreamQualityMode.DATA_SAVER -> {
                            params.setMaxVideoSize(540, 960)
                                .setMaxVideoBitrate(1_200_000)
                                .setMaxVideoFrameRate(30)
                        }
                        StreamQualityMode.HIGH -> {
                            params.clearVideoSizeConstraints()
                                .setMaxVideoBitrate(Int.MAX_VALUE)
                                .setMaxVideoFrameRate(60)
                        }
                        StreamQualityMode.AUTO -> {
                            if (budget.isLowRamDevice) {
                                params.setMaxVideoSize(1280, 1920)
                                    .setMaxVideoBitrate(Int.MAX_VALUE)
                                    .setMaxVideoFrameRate(30)
                            } else {
                                params.clearVideoSizeConstraints()
                                    .setMaxVideoBitrate(Int.MAX_VALUE)
                                    .setMaxVideoFrameRate(60)
                            }
                        }
                    }
                }
                exoPlayer.trackSelectionParameters = params.build()
            }
        }
    }

    // Keep repeatMode synced without cancelling/re-preparing active playback when detailCache updates
    LaunchedEffect(
        exoPlayer,
        isActivePage,
        epNum,
        totalEpisodes,
        nextOfflineEp,
        nextFeedVideo?.id,
        pageState.stopAfterOneEp,
        pageState.loopSingleEpisode,
        isContextFeed,
        isOfflineOnlyFeed,
        pageState.offlineOnlyMode
    ) {
        if (exoPlayer != null && isActivePage) {
            val stopOneEpActive = pageState.stopAfterOneEp && !isContextFeed
            val hasOfflineFolderNext = isOfflineOnlyFeed && nextFeedVideo != null
            val hasNextAdvance = !pageState.loopSingleEpisode && (
                stopOneEpActive ||
                    hasOfflineFolderNext ||
                    (!isOfflineOnlyFeed && viewModel.isOnlineRequestsAllowed() && epNum < totalEpisodes) ||
                    (!isOfflineOnlyFeed && nextOfflineEp != null)
                )
            runCatching {
                exoPlayer.repeatMode = if (hasNextAdvance) Player.REPEAT_MODE_OFF else Player.REPEAT_MODE_ONE
            }
        }
    }

    // Defer TextureView inflation and ExoPlayer codec setup/teardown until VerticalPager settles,
    // while keeping the TextureView attached across episode transitions within the same drama.
    var surfaceActivated by remember(video.id) {
        mutableStateOf(isActivePage && isPagerSettled && exoPlayer != null)
    }
    LaunchedEffect(isActivePage, isPagerSettled, exoPlayer) {
        if (!isActivePage || exoPlayer == null) {
            surfaceActivated = false
        } else if (isPagerSettled) {
            surfaceActivated = true
        }
    }

    LaunchedEffect(
        video.id,
        activeStreamUrl,
        isActivePage,
        isPagerSettled,
        pageState.isHostForeground,
        pageState.isAppLocked,
        streamExhausted,
        playerBundle,
        epNum,
        prepareRetryNonce
    ) {
        val activeBundle = playerBundle
        val expectedMediaUri = activeExpectedMediaUri
        if (exoPlayer != null && isActivePage) {
            val loadedUri = runCatching {
                exoPlayer.currentMediaItem?.localConfiguration?.uri?.toString()
            }.getOrNull()
            if (loadedUri != null && loadedUri != expectedMediaUri) {
                firstFrameRendered = false
                lastPreparedUrl = null
                runCatching {
                    if (exoPlayer.isPlaying) {
                        exoPlayer.pause()
                    }
                    if (isPagerSettled && (streamExhausted || activeStreamUrl.isNullOrBlank())) {
                        exoPlayer.clearMediaItems()
                    }
                }
            }
        }
        if (exoPlayer != null && activeBundle != null &&
            shouldPreparePlayerStream(
                isActivePage = isActivePage,
                isPagerSettled = isPagerSettled,
                isHostForeground = pageState.isHostForeground,
                streamExhausted = streamExhausted,
                activeStreamUrl = activeStreamUrl,
                isPlaybackBlocked = pageState.isAppLocked
            )
        ) {
            val streamUrlNow = activeStreamUrl.orEmpty()
            val nextHeaders = LinkedHashMap<String, String>(8).apply {
                put("Referer", "${AuraApiClient.currentBase}/")
                put("Origin", AuraApiClient.currentBase)
                put("Accept", "*/*")
                latestPlayHeaders?.forEach { (k, v) -> put(k, v) }
            }
            sharedHeaders.set(nextHeaders)

            val loadedUri = runCatching {
                exoPlayer.currentMediaItem?.localConfiguration?.uri?.toString()
            }.getOrNull()
            val effectiveSpeedNow = (if (isHolding2x) 2.0f else pageState.playbackSpeed).coerceIn(0.25f, 4.0f)

            val shouldPlayNow = shouldPlayPlayerNow(isPlaying, pageState.isHostForeground, pageState.isAppLocked)
            val videoAlreadyPrepared = lastPreparedUrl == streamUrlNow &&
                loadedUri == expectedMediaUri &&
                runCatching { exoPlayer.playbackState != Player.STATE_IDLE }.getOrDefault(false)
            val resolvedStartPosMs = if (videoAlreadyPrepared) {
                runCatching { exoPlayer.currentPosition.coerceAtLeast(0L) }.getOrDefault(0L)
            } else {
                val savedResumeSec = maxOf(
                    viewModel.getResumePositionSec(video.id, epNum),
                    timelineState.positionSec
                )
                val knownDur = (playInfo?.duration ?: timelineState.durationSec).coerceAtLeast(0)
                val safeIntroSec = if (knownDur > pageState.autoSkipIntroSec + 6) pageState.autoSkipIntroSec else 0
                val clampedResume = if (knownDur > 3) savedResumeSec.coerceAtMost(knownDur - 3) else savedResumeSec
                val initialSeekSec = maxOf(clampedResume, safeIntroSec).coerceAtLeast(0)
                if (initialSeekSec > 0) {
                    initialSeekSec * 1000L
                } else {
                    0L
                }
            }

            val videoVolume = if (pageState.isMuted) 0f else 1f
            if (videoAlreadyPrepared) {
                runCatching {
                    exoPlayer.volume = videoVolume
                    exoPlayer.playbackParameters = PlaybackParameters(effectiveSpeedNow)
                    exoPlayer.playWhenReady = shouldPlayNow
                }
                return@LaunchedEffect
            }

            // Skip debounce for instant local offline playback; brief debounce for network flings
            val isLocalFile = streamUrlNow.startsWith("file://")
            if (!isLocalFile) {
                delay(45)
                val curUriAfterDelay = runCatching {
                    exoPlayer.currentMediaItem?.localConfiguration?.uri?.toString()
                }.getOrNull()
                if (lastPreparedUrl == streamUrlNow &&
                    curUriAfterDelay == expectedMediaUri &&
                    runCatching { exoPlayer.playbackState != Player.STATE_IDLE }.getOrDefault(false)
                ) {
                    runCatching {
                        exoPlayer.volume = videoVolume
                        exoPlayer.playbackParameters = PlaybackParameters(effectiveSpeedNow)
                        exoPlayer.playWhenReady = shouldPlayNow
                    }
                    return@LaunchedEffect
                }
            }

            isBuffering = !isLocalFile
            firstFrameRendered = false
            lastPreparedUrl = streamUrlNow
            runCatching {
                val initialSeekSec = (resolvedStartPosMs / 1000L).toInt()
                if (initialSeekSec > 0) {
                    appliedIntroSkip = true
                    timelineState.positionSec = initialSeekSec
                    timelineState.positionMs = resolvedStartPosMs
                }
                val startPosMs = resolvedStartPosMs
                val mediaSource = buildAuraMediaSource(
                    streamUrl = streamUrlNow,
                    bundle = activeBundle
                )
                exoPlayer.setWakeMode(if (isLocalFile) C.WAKE_MODE_LOCAL else C.WAKE_MODE_NETWORK)
                exoPlayer.setMediaSource(mediaSource, startPosMs)
                exoPlayer.prepare()
                exoPlayer.volume = videoVolume
                exoPlayer.playbackParameters = PlaybackParameters(effectiveSpeedNow)
                exoPlayer.playWhenReady = shouldPlayNow
            }.onFailure {
                lastPreparedUrl = null
                val nextIndex = safeFallbackIndex + 1
                if (nextIndex < latestCandidateStreams.size) {
                    fallbackIndex = nextIndex
                } else {
                    streamExhausted = true
                }
            }
        } else if (isActivePage && isPagerSettled && exoPlayer != null && (streamExhausted || activeStreamUrl.isNullOrBlank())) {
            firstFrameRendered = false
            lastPreparedUrl = null
            runCatching {
                exoPlayer.pause()
                exoPlayer.clearMediaItems()
            }
        } else if (!isActivePage) {
            firstFrameRendered = false
            lastPreparedUrl = null
        }
    }

    // Keep active stream URL & headers synced on the bridge for More sheet CC regeneration
    LaunchedEffect(activeBridge, isActivePage, activeStreamUrl, latestPlayHeaders) {
        if (isActivePage && activeBridge != null) {
            activeBridge.activeStreamUrl = activeStreamUrl
            activeBridge.activeStreamHeaders = LinkedHashMap<String, String>(8).apply {
                put("Referer", "${AuraApiClient.currentBase}/")
                put("Origin", AuraApiClient.currentBase)
                put("Accept", "*/*")
                latestPlayHeaders?.forEach { (k, v) -> put(k, v) }
            }
        }
    }

    // Automatically cache the full online episode (2-10 min video) into Media3 SimpleCache
    LaunchedEffect(
        firstFrameRendered,
        isActivePage,
        isPagerSettled,
        video.id,
        epNum,
        activeStreamUrl,
        pageState.fullEpisodePreCache,
        isOfflineOnlyFeed,
        isPlayingOfflineFile
    ) {
        val url = activeStreamUrl
        if (firstFrameRendered &&
            isActivePage &&
            isPagerSettled &&
            pageState.fullEpisodePreCache &&
            !isInPreviewOrRobolectric &&
            !isOfflineOnlyFeed &&
            !isPlayingOfflineFile &&
            !url.isNullOrBlank() &&
            url.startsWith("http")
        ) {
            // Give uncached voice CC a brief bandwidth head-start so the first 15s audio chunk
            // finishes immediately without competing against 3 parallel full-video downloaders.
            if (pageState.ccEnabled && pageState.subtitleTrack?.cues?.isNotEmpty() != true) {
                delay(2_800L)
            }
            val headers = LinkedHashMap<String, String>(8).apply {
                put("Referer", "${AuraApiClient.currentBase}/")
                put("Origin", AuraApiClient.currentBase)
                put("Accept", "*/*")
                latestPlayHeaders?.forEach { (k, v) -> put(k, v) }
            }
            viewModel.cacheFullOnlineEpisode(
                videoId = video.id,
                epNum = epNum,
                streamUrl = url,
                headers = headers
            )
        }
    }

    // Load offline/cached WebVTT English CC immediately or generate voice-synced English CC
    LaunchedEffect(
        isActivePage,
        isPagerSettled,
        video.id,
        epNum,
        activeStreamUrl,
        pageState.ccEnabled,
        pageState.aiCcEnabled
    ) {
        val url = activeStreamUrl
        if (isActivePage &&
            isPagerSettled &&
            pageState.ccEnabled &&
            !isInPreviewOrRobolectric &&
            !url.isNullOrBlank()
        ) {
            val headers = LinkedHashMap<String, String>(8).apply {
                put("Referer", "${AuraApiClient.currentBase}/")
                put("Origin", AuraApiClient.currentBase)
                put("Accept", "*/*")
                latestPlayHeaders?.forEach { (k, v) -> put(k, v) }
            }
            viewModel.ensureEpisodeSubtitles(
                videoId = video.id,
                epNum = epNum,
                mediaUrl = url,
                headers = headers
            )
        }
    }

    // Once the active video renders its first frame, silently pre-buffer the upcoming episode for instant start
    LaunchedEffect(
        firstFrameRendered,
        isActivePage,
        isPagerSettled,
        video.id,
        epNum,
        totalEpisodes,
        nextFeedVideo?.id,
        pageState.nextEpisodePreload,
        pageState.stopAfterOneEp,
        pageState.loopSingleEpisode,
        isContextFeed,
        isOfflineOnlyFeed,
        isPlayingOfflineFile
    ) {
        if (firstFrameRendered &&
            isActivePage &&
            isPagerSettled &&
            pageState.nextEpisodePreload &&
            !pageState.loopSingleEpisode &&
            !isInPreviewOrRobolectric &&
            !isOfflineOnlyFeed &&
            !isPlayingOfflineFile
        ) {
            delay(240L)
            viewModel.prebufferUpcomingPlayback(
                context = context,
                currentVideo = video,
                currentEp = epNum,
                totalEpisodes = totalEpisodes,
                nextFeedVideo = nextFeedVideo,
                isContextFeed = isContextFeed
            )
        }
    }

    LaunchedEffect(isPlaying, pageState.isHostForeground, pageState.isAppLocked, isActivePage, exoPlayer, activeExpectedMediaUri) {
        if (exoPlayer != null && isActivePage) {
            runCatching {
                val loadedUri = exoPlayer.currentMediaItem?.localConfiguration?.uri?.toString()
                val expectedUri = activeExpectedMediaUri
                if (!shouldPlayPlayerNow(isPlaying, pageState.isHostForeground, pageState.isAppLocked)) {
                    exoPlayer.playWhenReady = false
                } else if (!expectedUri.isNullOrBlank() && loadedUri == expectedUri) {
                    exoPlayer.playWhenReady = true
                }
            }
        }
    }

    // Hold low-latency Wi-Fi radio lock only during active online playback when Wi-Fi Max Speed Mode is enabled
    val isLiveStreamPlaying = isActivePage &&
        isPlaying &&
        pageState.isHostForeground &&
        !pageState.isAppLocked &&
        !isPlayingOfflineFile &&
        !activeStreamUrl.isNullOrBlank()
    val shouldHoldWifiTurbo = isLiveStreamPlaying &&
        pageState.wifiTurboMode &&
        !isInPreviewOrRobolectric

    // Only the active page owns global live-playback & Wi-Fi Turbo state so offscreen pager pages never clear them
    LaunchedEffect(isActivePage, isLiveStreamPlaying, shouldHoldWifiTurbo) {
        if (isActivePage) {
            AuraApiClient.isLivePlaybackActive = isLiveStreamPlaying
            WifiTurboController.setPlaybackTurboActive(context.applicationContext, shouldHoldWifiTurbo)
        }
    }

    LaunchedEffect(pageState.isMuted, isActivePage, exoPlayer) {
        if (exoPlayer != null && isActivePage) {
            runCatching {
                exoPlayer.volume = if (pageState.isMuted) 0f else 1f
            }
        }
    }

    val effectiveSpeed = if (isHolding2x) 2.0f else pageState.playbackSpeed
    LaunchedEffect(effectiveSpeed, isActivePage, exoPlayer) {
        if (exoPlayer != null && isActivePage) {
            runCatching {
                exoPlayer.playbackParameters = PlaybackParameters(effectiveSpeed)
            }
        }
    }

    var handledSleepTriggerCount by remember(video.id, epNum) {
        mutableIntStateOf(pageState.sleepTimerTriggeredCount)
    }
    LaunchedEffect(pageState.sleepTimerTriggeredCount) {
        if (pageState.sleepTimerTriggeredCount > handledSleepTriggerCount) {
            handledSleepTriggerCount = pageState.sleepTimerTriggeredCount
            if (isActivePage) {
                isPlaying = false
                runCatching {
                    exoPlayer?.pause()
                }
            }
        }
    }

    var lastManualSeekRealtimeMs by remember(video.id, epNum) { mutableLongStateOf(0L) }
    val latestHighFreqCcSync by rememberUpdatedState(
        pageState.ccEnabled && (pageState.subtitleTrack?.cues?.isNotEmpty() == true)
    )

    // Isolated timeline polling writing ONLY to PlaybackTimelineState (zero DramaPlayerPage recomposition)
    LaunchedEffect(isActivePage, pageState.isHostForeground, pageState.isAppLocked, video.id, epNum, exoPlayer, bridge) {
        var lastPersistedSec = -1
        while (isActivePage && pageState.isHostForeground && !pageState.isAppLocked && exoPlayer != null) {
            if (!bridge.isPlayingState.value) {
                androidx.compose.runtime.snapshotFlow { bridge.isPlayingState.value }.first { it }
                continue
            }
            val pollDelayMs = if (latestHighFreqCcSync) 35L else 500L
            delay(pollDelayMs)
            val playbackState = runCatching { exoPlayer.playbackState }.getOrDefault(Player.STATE_IDLE)
            if (!shouldPollPlayerTimeline(isActivePage, pageState.isHostForeground, pageState.isAppLocked, playbackState)) {
                continue
            }
            val expectedUri = latestActiveExpectedMediaUri
            val currentLoadedUri = runCatching {
                exoPlayer.currentMediaItem?.localConfiguration?.uri?.toString()
            }.getOrNull()
            if (expectedUri.isNullOrBlank() || currentLoadedUri != expectedUri) {
                continue
            }
            val playerDurationMs = runCatching { exoPlayer.duration.coerceAtLeast(0L) }.getOrDefault(0L)
            val playerPosMs = runCatching { exoPlayer.currentPosition.coerceAtLeast(0L) }.getOrDefault(0L)
            val playerBuf = runCatching { (exoPlayer.bufferedPosition.coerceAtLeast(0L)) / 1000L }.getOrDefault(0L)

            val manualSeekCooldownActive =
                lastManualSeekRealtimeMs > 0L &&
                    (android.os.SystemClock.elapsedRealtime() - lastManualSeekRealtimeMs) < 650L
            val seekPendingCatchup = (seekStepFeedback != null || manualSeekCooldownActive) &&
                kotlin.math.abs(playerPosMs - timelineState.positionMs) > 1_200L
            val playerDuration = (playerDurationMs / 1000L).coerceAtMost(Int.MAX_VALUE.toLong())
            if (playerDuration > 0L) {
                val durInt = playerDuration.toInt().coerceAtLeast(1)
                val posInt = (playerPosMs / 1000L).coerceIn(0L, durInt.toLong()).toInt()
                val bufInt = playerBuf.coerceIn(0L, durInt.toLong()).toInt()
                if (durInt != timelineState.durationSec) timelineState.durationSec = durInt
                if (bufInt != timelineState.bufferedSec) timelineState.bufferedSec = bufInt
                if (!timelineState.isScrubbing && !seekPendingCatchup) {
                    timelineState.positionMs = playerPosMs.coerceIn(0L, playerDurationMs)
                    if (posInt != timelineState.positionSec) {
                        timelineState.positionSec = posInt
                    }
                }
                if (isPlaying && posInt != lastPersistedSec && !manualSeekCooldownActive) {
                    lastPersistedSec = posInt
                    viewModel.onPlaybackProgress(
                        video = video,
                        epNum = epNum,
                        positionSec = posInt,
                        durationSec = durInt,
                        isOfflinePlayback = isOfflineOnlyFeed || latestIsPlayingOfflineFile
                    )
                }
            } else if (!timelineState.isScrubbing && !seekPendingCatchup && playerPosMs > 0L) {
                // Keep live CC timestamps advancing even on HLS playlists before duration resolves
                timelineState.positionMs = playerPosMs
                val posInt = (playerPosMs / 1000L).coerceAtMost(Int.MAX_VALUE.toLong()).toInt()
                if (posInt != timelineState.positionSec) {
                    timelineState.positionSec = posInt
                }
            }
        }
    }

    val boundVideo = video
    val boundEpNum = epNum
    val latestEpNum by rememberUpdatedState(epNum)
    val boundTimelineState = timelineState
    val latestHadManualSeek by rememberUpdatedState(lastManualSeekRealtimeMs > 0L)
    DisposableEffect(boundVideo.id, boundEpNum, isActivePage) {
        onDispose {
            if (isActivePage &&
                boundTimelineState.durationSec > 0 &&
                (boundTimelineState.positionSec > 1 || latestHadManualSeek)
            ) {
                viewModel.recordWatchProgress(
                    video = boundVideo,
                    epNum = boundEpNum,
                    positionSec = boundTimelineState.positionSec,
                    durationSec = boundTimelineState.durationSec
                )
            }
        }
    }

    // Buffering stall watchdog: automatically advance candidate stream or refresh play token if stalled > 11s
    LaunchedEffect(isBuffering, isPlaying, pageState.isHostForeground, pageState.isAppLocked, isActivePage, isPagerSettled, activeStreamUrl, streamExhausted, isPlayingOfflineFile) {
        if (exoPlayer != null && isActivePage && pageState.isHostForeground && isPagerSettled && isPlaying && !pageState.isAppLocked && isBuffering && !streamExhausted && !isPlayingOfflineFile && !activeStreamUrl.isNullOrBlank()) {
            val startPos = runCatching { exoPlayer.currentPosition }.getOrDefault(0L)
            delay(11_000L)
            val currentPos = runCatching { exoPlayer.currentPosition }.getOrDefault(0L)
            val stillBuffering = runCatching { exoPlayer.playbackState == Player.STATE_BUFFERING }.getOrDefault(isBuffering)
            if (stillBuffering && currentPos <= startPos + 200L) {
                val nextIndex = safeFallbackIndex + 1
                if (nextIndex < latestCandidateStreams.size) {
                    lastPreparedUrl = null
                    prepareRetryNonce++
                    fallbackIndex = nextIndex
                } else if (!autoRefreshedToken && viewModel.isOnlineRequestsAllowed()) {
                    autoRefreshedToken = true
                    preRefreshUrlKey = "${latestPlayInfo?.videoUrl.orEmpty()}|${latestPlayInfo?.videoUrlHevc.orEmpty()}"
                    preRefreshPlayInfo = latestPlayInfo
                    waitingForPlayRefresh = true
                    fallbackIndex = 0
                    viewModel.ensureVideoDetailLoaded(video.id, epNum, forceRefreshPlay = true)
                }
            }
        }
    }

    var seekFeedbackTick by remember(video.id, epNum) { mutableIntStateOf(0) }
    LaunchedEffect(seekStepFeedback, seekFeedbackTick, bridge) {
        if (seekStepFeedback != null) {
            delay(850)
            seekStepFeedback = null
            seekStepTimeRange = null
            seekAccumulatorSec = 0
            seekStepSide = 0
        }
    }

    var brightnessHudTick by remember(video.id, epNum) { mutableIntStateOf(0) }
    var volumeHudTick by remember(video.id, epNum) { mutableIntStateOf(0) }

    LaunchedEffect(brightnessHudValue, brightnessHudTick, bridge) {
        if (brightnessHudValue != null) {
            delay(900)
            brightnessHudValue = null
        }
    }

    LaunchedEffect(volumeHudValue, volumeHudTick, bridge) {
        if (volumeHudValue != null) {
            delay(900)
            volumeHudValue = null
        }
    }

    val seekBySeconds: (Int, Int) -> Unit = { delta, side ->
        userInteractionTick++
        if (exoPlayer != null) {
            val nowMs = android.os.SystemClock.elapsedRealtime()
            val manualSeekCooldownActive =
                lastManualSeekRealtimeMs > 0L && (nowMs - lastManualSeekRealtimeMs) < 650L
            val liveDurMs = runCatching { exoPlayer.duration }.getOrDefault(0L)
            val liveDurSec = if (liveDurMs > 0L && liveDurMs != C.TIME_UNSET) {
                (liveDurMs / 1000L).toInt()
            } else {
                0
            }
            val dur = maxOf(timelineState.durationSec, liveDurSec, playInfo?.duration ?: 0)
            val livePosSec = runCatching { (exoPlayer.currentPosition.coerceAtLeast(0L) / 1000L).toInt() }
                .getOrDefault(timelineState.positionSec)
            val isContinuingStreak = seekStepFeedback != null && seekStepSide == side
            val basePosSec = if (seekStepFeedback != null || manualSeekCooldownActive) {
                timelineState.positionSec
            } else if (livePosSec > 0) {
                livePosSec
            } else {
                timelineState.positionSec
            }
            if (!isContinuingStreak) {
                seekOriginSec = basePosSec
            }
            val target = if (dur > 0) {
                (basePosSec + delta).coerceIn(0, dur)
            } else {
                (basePosSec + delta).coerceAtLeast(0)
            }
            if (dur > timelineState.durationSec) {
                timelineState.durationSec = dur
            }
            lastManualSeekRealtimeMs = nowMs
            timelineState.positionSec = target
            timelineState.positionMs = target * 1000L
            runCatching {
                exoPlayer.seekTo(target * 1000L)
            }
            val nextAccum = if (isContinuingStreak) {
                seekAccumulatorSec + delta
            } else {
                delta
            }
            seekAccumulatorSec = nextAccum
            seekStepSide = side
            seekStepFeedback = if (nextAccum > 0) "+${nextAccum}s" else "${nextAccum}s"
            seekStepTimeRange = "${formatDurationSec(seekOriginSec)} -> ${formatDurationSec(target)}"
            seekFeedbackTick++
        }
    }

    val latestVideoId by rememberUpdatedState(video.id)
    val latestOfflineEpisodeMissing by rememberUpdatedState(offlineEpisodeMissing)
    val latestStreamExhausted by rememberUpdatedState(streamExhausted)
    val latestIsPlaying by rememberUpdatedState(isPlaying)
    val latestSeekBySeconds by rememberUpdatedState(seekBySeconds)
    val latestSeekStepFeedback by rememberUpdatedState(seekStepFeedback)
    val latestSeekStepSide by rememberUpdatedState(seekStepSide)

    val hasFatalStreamError = streamExhausted || offlineEpisodeMissing || (activeStreamUrl.isNullOrBlank() && !playError.isNullOrBlank())
    val fallbackOfflineEp = nextOfflineEp ?: offlineEpsForVideo.firstOrNull { it != epNum }

    val handleCenterPlayPauseToggle: () -> Unit = {
        userInteractionTick++
        seekStepFeedback = null
        seekStepTimeRange = null
        seekAccumulatorSec = 0
        if (latestStreamExhausted) {
            streamExhausted = false
            autoPlayerRetryCount = 0
            pendingAutoPlayerRetry = false
            codecRecoveryCount = 0
            pendingCodecRecovery = false
            lastPreparedUrl = null
            prepareRetryNonce++
            fallbackIndex = 0
            isPlaying = true
            if (!latestIsOfflineOnlyFeed) {
                viewModel.ensureVideoDetailLoaded(latestVideoId, latestEpNum, forceRefreshPlay = true)
            }
        } else if (!latestOfflineEpisodeMissing) {
            isPlaying = !latestIsPlaying
        }
    }
    val latestHandleCenterPlayPauseToggle by rememberUpdatedState(handleCenterPlayPauseToggle)

    SideEffect {
        if (isActivePage) {
            bridge.hasFatalStreamError = hasFatalStreamError
            bridge.offlineEpisodeMissing = offlineEpisodeMissing
            bridge.isPlayingOfflineFile = isPlayingOfflineFile
            bridge.fallbackOfflineEp = fallbackOfflineEp
            bridge.onSeekTo = { targetSec ->
                userInteractionTick++
                lastManualSeekRealtimeMs = android.os.SystemClock.elapsedRealtime()
                timelineState.positionSec = targetSec.coerceAtLeast(0)
                timelineState.positionMs = targetSec.coerceAtLeast(0) * 1000L
                runCatching {
                    exoPlayer?.seekTo(targetSec.coerceAtLeast(0) * 1000L)
                }
            }
            bridge.onSeekBySeconds = { delta, side ->
                latestSeekBySeconds(delta, side)
            }
            bridge.onTogglePlayPause = {
                latestHandleCenterPlayPauseToggle()
            }
            bridge.onSetPlaying = { playing ->
                userInteractionTick++
                if (!latestOfflineEpisodeMissing) {
                    isPlaying = playing
                }
            }
            bridge.onResume = {
                userInteractionTick++
                isPlaying = true
            }
            bridge.onRetryStream = {
                streamExhausted = false
                autoRefreshedToken = false
                autoPlayerRetryCount = 0
                pendingAutoPlayerRetry = false
                codecRecoveryCount = 0
                pendingCodecRecovery = false
                preRefreshUrlKey = "${playInfo?.videoUrl.orEmpty()}|${playInfo?.videoUrlHevc.orEmpty()}"
                preRefreshPlayInfo = latestPlayInfo
                waitingForPlayRefresh = true
                fallbackIndex = 0
                isBuffering = true
                isPlaying = true
                viewModel.ensureVideoDetailLoaded(video.id, epNum, forceRefreshPlay = true)
            }
            bridge.onSwitchMirror = {
                streamExhausted = false
                autoRefreshedToken = false
                autoPlayerRetryCount = 0
                pendingAutoPlayerRetry = false
                codecRecoveryCount = 0
                pendingCodecRecovery = false
                preRefreshUrlKey = "${playInfo?.videoUrl.orEmpty()}|${playInfo?.videoUrlHevc.orEmpty()}"
                preRefreshPlayInfo = latestPlayInfo
                waitingForPlayRefresh = true
                fallbackIndex = 0
                isBuffering = true
                isPlaying = true
                viewModel.switchToFastestMirrorAndRetry(video.id, epNum)
            }
        }
    }

    var multiTouchGestureActive by remember(bridge) { mutableStateOf(false) }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color(0xFF05070B))
            .pointerInput(bridge) {
                awaitEachGesture {
                    awaitFirstDown(requireUnconsumed = false)
                    var sawThreePlusFingers = false
                    var engagedTwoFingerPinch = false
                    var pinchZoomAccum = userPinchZoom
                    var panXAccum = userPanX
                    var panYAccum = userPanY
                    var wasZoomed = userPinchZoom > 1.02f
                    try {
                        do {
                            val event = awaitPointerEvent()
                            val pressedCount = event.changes.count { it.pressed }
                            if (pressedCount >= 3) {
                                // Ignore 3+ finger system screenshot or palm gestures completely
                                sawThreePlusFingers = true
                                multiTouchGestureActive = true
                            } else if (pressedCount == 2 &&
                                !sawThreePlusFingers &&
                                activeBridge?.isInteractingWithCcState?.value != true
                            ) {
                                multiTouchGestureActive = true
                                val anyConsumed = event.changes.any { it.isConsumed }
                                if (engagedTwoFingerPinch || !anyConsumed) {
                                    engagedTwoFingerPinch = true
                                    val stepZoom = event.calculateZoom()
                                    val stepPan = event.calculatePan()
                                    val nextZoom = applyTwoFingerZoomStep(
                                        currentZoom = pinchZoomAccum,
                                        pressedCount = pressedCount,
                                        gestureSawThreePlusFingers = sawThreePlusFingers,
                                        stepZoom = stepZoom
                                    )
                                    pinchZoomAccum = nextZoom
                                    val (clampedX, clampedY) = clampVideoPanOffset(
                                        panX = if (nextZoom <= 1.01f) 0f else panXAccum + stepPan.x,
                                        panY = if (nextZoom <= 1.01f) 0f else panYAccum + stepPan.y,
                                        viewWidth = size.width,
                                        viewHeight = size.height,
                                        rawVideoAspectRatio = videoAspectRatio,
                                        scaleMode = VideoScaleMode.FIT,
                                        bakedLetterboxZoom = bakedLetterboxZoom,
                                        userPinchZoom = nextZoom
                                    )
                                    panXAccum = clampedX
                                    panYAccum = clampedY
                                    val zoomChanged = kotlin.math.abs(nextZoom - userPinchZoom) > 0.0005f
                                    val panChanged = kotlin.math.abs(clampedX - userPanX) > 0.5f ||
                                        kotlin.math.abs(clampedY - userPanY) > 0.5f
                                    if (zoomChanged || panChanged) {
                                        if (wasZoomed && nextZoom == 1f) {
                                            haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                        }
                                        wasZoomed = nextZoom > 1.02f
                                        userPinchZoom = nextZoom
                                        userPanX = clampedX
                                        userPanY = clampedY
                                        activeBridge?.videoPinchZoomState?.floatValue = nextZoom
                                        activeBridge?.videoZoomHudVisibleState?.value = true
                                        zoomHudTick++
                                        userInteractionTick++
                                    }
                                    // Unconditionally consume 2-finger pinch/pan frames so VerticalPager never steals the gesture
                                    event.changes.forEach { if (it.pressed) it.consume() }
                                }
                            } else if (engagedTwoFingerPinch && pressedCount == 1 && !sawThreePlusFingers) {
                                // Consume trailing single-finger lift after a 2-finger pinch so pager does not swipe
                                event.changes.forEach { if (it.pressed) it.consume() }
                            }
                        } while (event.changes.any { it.pressed })
                    } finally {
                        multiTouchGestureActive = false
                    }
                }
            }
            .pointerInput(bridge) {
                awaitEachGesture {
                    val firstDown = awaitFirstDown(requireUnconsumed = true)
                    if (multiTouchGestureActive ||
                        activeBridge?.isInteractingWithCcState?.value == true ||
                        currentEvent.changes.count { it.pressed } > 1
                    ) {
                        return@awaitEachGesture
                    }

                    val firstUp = withTimeoutOrNull(360L) {
                        waitForUpOrCancellation()
                    }
                    if (multiTouchGestureActive || currentEvent.changes.count { it.pressed } > 1) {
                        return@awaitEachGesture
                    }
                    if (firstUp == null) {
                        // Either pointer dragged (VerticalPager took over) or user is holding for 2.0x speed
                        val pointerStillDown = currentEvent.changes.any { it.id == firstDown.id && it.pressed }
                        val pointerConsumed = currentEvent.changes.any { it.id == firstDown.id && it.isConsumed }
                        if (pointerStillDown && !pointerConsumed && !multiTouchGestureActive && currentEvent.changes.count { it.pressed } == 1) {
                            haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                            isHolding2x = true
                            try {
                                do {
                                    val ev = awaitPointerEvent()
                                    if (multiTouchGestureActive || ev.changes.count { it.pressed } > 1) break
                                    val change = ev.changes.firstOrNull { it.id == firstDown.id }
                                } while (change != null && change.pressed && !change.isConsumed)
                            } finally {
                                isHolding2x = false
                            }
                        }
                        return@awaitEachGesture
                    }

                    val widthPx = size.width.toFloat().coerceAtLeast(1f)
                    val firstFrac = firstUp.position.x / widthPx
                    val isCenterZoneTap = firstFrac in 0.36f..0.64f

                    // Center taps toggle Play/Pause immediately with zero delay
                    if (isCenterZoneTap) {
                        latestHandleCenterPlayPauseToggle()
                        return@awaitEachGesture
                    }

                    // If user is already in a rapid double-tap seek streak on the same side, single subsequent taps continue adding +/-10s like YouTube
                    val firstSide = when {
                        firstFrac < 0.36f -> -1
                        firstFrac > 0.64f -> 1
                        else -> 0
                    }
                    if (latestSeekStepFeedback != null && firstSide != 0 && firstSide == latestSeekStepSide) {
                        haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                        latestSeekBySeconds(if (firstSide < 0) -10 else 10, firstSide)
                        return@awaitEachGesture
                    }

                    val secondDown = withTimeoutOrNull(290L) {
                        awaitFirstDown(requireUnconsumed = true)
                    }
                    if (multiTouchGestureActive || activeBridge?.isInteractingWithCcState?.value == true) {
                        return@awaitEachGesture
                    }
                    if (secondDown == null) {
                        latestHandleCenterPlayPauseToggle()
                    } else {
                        val secondUp = withTimeoutOrNull(220L) {
                            waitForUpOrCancellation()
                        }
                        if (secondUp != null && !multiTouchGestureActive && activeBridge?.isInteractingWithCcState?.value != true) {
                            val travel = (secondUp.position - secondDown.position).getDistance()
                            if (travel < viewConfiguration.touchSlop) {
                                val secondFrac = secondUp.position.x / widthPx
                                val secondSide = when {
                                    secondFrac < 0.36f -> -1
                                    secondFrac > 0.64f -> 1
                                    else -> 0
                                }
                                when {
                                    firstSide != 0 && secondSide == firstSide -> {
                                        haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                        latestSeekBySeconds(if (firstSide < 0) -10 else 10, firstSide)
                                    }
                                    firstSide == 0 && secondSide == 0 -> {
                                        latestHandleCenterPlayPauseToggle()
                                    }
                                }
                            }
                        }
                    }
                }
            }
    ) {
        // Studio black (#05070B) backdrop for native FIT framing across vertical and wide videos

        // Zero-quota on-device burned-in English CC detector for live streams (HLS/MP4).
        // Samples only the lower-center subtitle band from the active TextureView while playing
        // and immediately cancels/skips AI CC if changing multi-word English subtitles are detected.
        val latestSubtitleTrackForOcr by rememberUpdatedState(pageState.subtitleTrack)
        LaunchedEffect(firstFrameRendered, isActivePage, isPagerSettled, video.id, epNum, activeTextureViewRef, pageState.ccEnabled) {
            val tv = activeTextureViewRef
            if (firstFrameRendered && isActivePage && isPagerSettled && pageState.ccEnabled && tv != null && !isInPreviewOrRobolectric) {
                val skipOcr = withContext(Dispatchers.IO) {
                    com.aurastream.app.data.BuiltInSubtitleDetector.isForceOverridden(context, video.id, epNum) ||
                        com.aurastream.app.data.BuiltInSubtitleDetector.getCachedVerdict(context, video.id, epNum) != null
                }
                if (skipOcr) return@LaunchedEffect
                val initialTrack = latestSubtitleTrackForOcr
                if (initialTrack != null && initialTrack.cues.isNotEmpty() && !initialTrack.isGenerating) return@LaunchedEffect

                val collected = mutableListOf<List<String>>()
                var samplesTaken = 0
                var lastSampledPosMs = -2_000L
                val sampleIntervalsMs = longArrayOf(450L, 1200L, 1600L, 2000L, 2400L, 2800L, 3400L)
                var intervalIdx = 0
                var idleChecks = 0
                while (samplesTaken < sampleIntervalsMs.size && idleChecks < 20) {
                    val liveTrackBeforeWait = latestSubtitleTrackForOcr
                    if (liveTrackBeforeWait != null && liveTrackBeforeWait.cues.isNotEmpty() && !liveTrackBeforeWait.isGenerating) {
                        return@LaunchedEffect
                    }
                    val waitMs = if (idleChecks == 0 && samplesTaken < sampleIntervalsMs.size) {
                        sampleIntervalsMs[intervalIdx.coerceAtMost(sampleIntervalsMs.lastIndex)]
                    } else {
                        900L
                    }
                    delay(waitMs)
                    val liveTrackAfterWait = latestSubtitleTrackForOcr
                    if (liveTrackAfterWait != null && liveTrackAfterWait.cues.isNotEmpty() && !liveTrackAfterWait.isGenerating) {
                        return@LaunchedEffect
                    }
                    val player = exoPlayer
                    if (player == null || !player.isPlaying) {
                        idleChecks++
                        continue
                    }
                    val curPosMs = player.currentPosition
                    if (samplesTaken > 0 && kotlin.math.abs(curPosMs - lastSampledPosMs) < 900L) {
                        idleChecks++
                        continue
                    }
                    if (!tv.isAvailable || tv.width < 64 || tv.height < 64) {
                        idleChecks++
                        continue
                    }
                    idleChecks = 0
                    lastSampledPosMs = curPosMs
                    intervalIdx++
                    val fullFrame = runCatching {
                        val safeRatio = videoAspectRatio.coerceIn(0.4f, 2.2f)
                        val targetW = 480
                        val targetH = (targetW / safeRatio).toInt().coerceIn(180, 960)
                        tv.getBitmap(targetW, targetH)
                    }.getOrNull() ?: continue
                    samplesTaken++
                    val lines = try {
                        val crop = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Default) {
                            com.aurastream.app.data.BuiltInSubtitleDetector.cropSubtitleBand(fullFrame)
                        }
                        if (crop != null) {
                            try {
                                com.aurastream.app.data.BuiltInSubtitleDetector.recognizeSubtitleLinesFromCrop(crop)
                            } finally {
                                if (crop !== fullFrame) crop.recycle()
                            }
                        } else {
                            emptyList()
                        }
                    } finally {
                        fullFrame.recycle()
                    }
                    collected.add(lines)
                    val liveTrackBeforeVerdict = latestSubtitleTrackForOcr
                    if (liveTrackBeforeVerdict != null && liveTrackBeforeVerdict.cues.isNotEmpty() && !liveTrackBeforeVerdict.isGenerating) {
                        return@LaunchedEffect
                    }
                    if (com.aurastream.app.data.BuiltInSubtitleDetector.evaluateSampledFrames(collected)) {
                        viewModel.onBuiltInEnglishCcDetected(video.id, epNum)
                        return@LaunchedEffect
                    }
                }
                val finalTrack = latestSubtitleTrackForOcr
                if (samplesTaken >= 6 &&
                    (finalTrack == null || finalTrack.cues.isEmpty())
                ) {
                    withContext(Dispatchers.IO) {
                        if (com.aurastream.app.data.BuiltInSubtitleDetector.getCachedVerdict(context, video.id, epNum) == null) {
                            com.aurastream.app.data.BuiltInSubtitleDetector.markVerdict(context, video.id, epNum, hasBuiltInCc = false)
                        }
                    }
                }
            }
        }

        // Direct GPU Matrix-scaled TextureView inside a full-screen FrameLayout guarantees
        // YouTube Shorts vertical framing on every Android version without AspectRatioFrameLayout glitches.
        if (!isInPreviewOrRobolectric && exoPlayer != null && surfaceActivated) {
            LaunchedEffect(exoPlayer) {
                runCatching {
                    exoPlayer.videoScalingMode = C.VIDEO_SCALING_MODE_SCALE_TO_FIT
                }
            }
            AndroidView(
                factory = { ctx ->
                    val container = FrameLayout(ctx).apply {
                        isClickable = false
                        isFocusable = false
                        isFocusableInTouchMode = false
                        clipChildren = true
                        clipToPadding = true
                        layoutParams = ViewGroup.LayoutParams(
                            ViewGroup.LayoutParams.MATCH_PARENT,
                            ViewGroup.LayoutParams.MATCH_PARENT
                        )
                    }
                    val textureView = TextureView(ctx).apply {
                        isOpaque = false
                        isClickable = false
                        isFocusable = false
                        layoutParams = FrameLayout.LayoutParams(
                            ViewGroup.LayoutParams.MATCH_PARENT,
                            ViewGroup.LayoutParams.MATCH_PARENT,
                            Gravity.CENTER
                        )
                    }
                    val holder = VideoTextureHolder(
                        textureView = textureView,
                        attachedPlayer = exoPlayer,
                        videoAspectRatio = videoAspectRatio,
                        scaleMode = VideoScaleMode.FIT,
                        bakedLetterboxZoom = bakedLetterboxZoom,
                        userPinchZoom = if (isInPipMode) 1f else userPinchZoom,
                        userPanX = if (isInPipMode) 0f else userPanX,
                        userPanY = if (isInPipMode) 0f else userPanY
                    )
                    textureView.addOnLayoutChangeListener { v, left, top, right, bottom, _, _, _, _ ->
                        val w = right - left
                        val h = bottom - top
                        if (w > 0 && h > 0 && v is TextureView) {
                            holder.applyTransformIfNeeded(w, h)
                        }
                    }
                    container.addView(textureView)
                    container.tag = holder
                    runCatching { exoPlayer.setVideoTextureView(textureView) }
                    activeTextureViewRef = textureView
                    container
                },
                update = { container ->
                    val holder = container.tag as? VideoTextureHolder ?: return@AndroidView
                    val textureView = holder.textureView
                    if (holder.attachedPlayer !== exoPlayer) {
                        holder.attachedPlayer = exoPlayer
                        runCatching { exoPlayer.setVideoTextureView(textureView) }
                    }
                    activeTextureViewRef = textureView
                    holder.videoAspectRatio = videoAspectRatio
                    holder.scaleMode = VideoScaleMode.FIT
                    holder.bakedLetterboxZoom = bakedLetterboxZoom
                    holder.userPinchZoom = if (isInPipMode) 1f else userPinchZoom
                    holder.userPanX = if (isInPipMode) 0f else userPanX
                    holder.userPanY = if (isInPipMode) 0f else userPanY
                    holder.applyTransformIfNeeded(
                        viewWidth = textureView.width.takeIf { it > 0 } ?: container.width,
                        viewHeight = textureView.height.takeIf { it > 0 } ?: container.height
                    )
                    val shouldKeepScreenOn = isActivePage && shouldPlayPlayerNow(isPlaying, pageState.isHostForeground, pageState.isAppLocked)
                    if (container.keepScreenOn != shouldKeepScreenOn) {
                        container.keepScreenOn = shouldKeepScreenOn
                    }
                },
                onReset = { container ->
                    val holder = container.tag as? VideoTextureHolder
                    if (holder != null && holder.attachedPlayer != null) {
                        runCatching { holder.attachedPlayer?.clearVideoTextureView(holder.textureView) }
                        holder.attachedPlayer = null
                    }
                    if (activeTextureViewRef === holder?.textureView) {
                        activeTextureViewRef = null
                    }
                    container.keepScreenOn = false
                },
                onRelease = { container ->
                    val holder = container.tag as? VideoTextureHolder
                    if (holder != null && holder.attachedPlayer != null) {
                        runCatching { holder.attachedPlayer?.clearVideoTextureView(holder.textureView) }
                        holder.attachedPlayer = null
                    }
                    if (activeTextureViewRef === holder?.textureView) {
                        activeTextureViewRef = null
                    }
                    container.keepScreenOn = false
                },
                modifier = Modifier
                    .fillMaxSize()
                    .clipToBounds()
                    .graphicsLayer()
                    .zIndex(0f)
            )
        }

        // Smooth zero-flash crossfade from poster backdrop into first rendered video frame
        val posterAlpha by animateFloatAsState(
            targetValue = if (firstFrameRendered && isActivePage) 0f else 1f,
            animationSpec = tween(durationMillis = 190),
            label = "poster_crossfade_alpha"
        )
        if (posterAlpha > 0.01f) {
            DecryptingCoverImage(
                coverUrl = video.cover,
                title = video.title,
                seedId = video.id,
                showPlaceholderOverlay = false,
                allowNetwork = !isOfflineOnlyFeed && !isPlayingOfflineFile && !pageState.offlineOnlyMode,
                modifier = Modifier
                    .fillMaxSize()
                    .zIndex(1f)
                    .graphicsLayer { alpha = posterAlpha }
            )
        }

        val isInPipNow = isInPipMode

        // Narrow Left-Edge Brightness Gesture Strip (disabled in PiP mode)
        if (activity != null && !isInPipNow) {
            val readEffectiveBrightness: () -> Float = {
                val winAttr = activity.window?.attributes?.screenBrightness ?: -1f
                if (winAttr >= 0f) {
                    winAttr.coerceIn(0.05f, 1.0f)
                } else {
                    runCatching {
                        val raw = Settings.System.getInt(context.contentResolver, Settings.System.SCREEN_BRIGHTNESS, 128)
                        normalizeSystemBrightness(raw)
                    }.getOrDefault(0.5f)
                }
            }
            val applyWindowBrightness: (Float) -> Boolean = { updated ->
                if (activity.isFinishing || activity.isDestroyed) {
                    false
                } else {
                    runCatching {
                        val win = activity.window ?: return@runCatching false
                        val lp = win.attributes ?: return@runCatching false
                        lp.screenBrightness = updated
                        win.attributes = lp
                        true
                    }.getOrDefault(false)
                }
            }
            Box(
                modifier = Modifier
                    .align(Alignment.CenterStart)
                    .zIndex(1.5f)
                    .width(26.dp)
                    .height(200.dp)
                    .pointerInput(activity, bridge) {
                        awaitEachGesture {
                            val down = awaitFirstDown(requireUnconsumed = true)
                            if (multiTouchGestureActive ||
                                activeBridge?.isInteractingWithCcState?.value == true ||
                                currentEvent.changes.count { it.pressed } > 1
                            ) {
                                return@awaitEachGesture
                            }
                            val drag = awaitVerticalTouchSlopOrCancellation(down.id) { change, overSlop ->
                                change.consume()
                                val current = readEffectiveBrightness()
                                val updated = (current - overSlop / 480f).coerceIn(0.05f, 1.0f)
                                if (applyWindowBrightness(updated)) {
                                    brightnessHudValue = updated
                                    brightnessHudTick++
                                    userInteractionTick++
                                }
                            }
                            if (drag != null) {
                                var pointerId = drag.id
                                while (true) {
                                    val event = awaitPointerEvent()
                                    if (multiTouchGestureActive ||
                                        activeBridge?.isInteractingWithCcState?.value == true ||
                                        event.changes.count { it.pressed } > 1
                                    ) break
                                    val change = event.changes.firstOrNull { it.id == pointerId } ?: break
                                    if (!change.pressed) break
                                    val dy = change.positionChange().y
                                    if (dy != 0f) {
                                        change.consume()
                                        val current = readEffectiveBrightness()
                                        val updated = (current - dy / 480f).coerceIn(0.05f, 1.0f)
                                        if (!applyWindowBrightness(updated)) break
                                        brightnessHudValue = updated
                                        brightnessHudTick++
                                        userInteractionTick++
                                    }
                                    pointerId = change.id
                                }
                            }
                        }
                    }
            )
        }

        // Narrow Right-Edge Volume Gesture Strip (disabled in PiP mode)
        val audioManager = remember(context) {
            context.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
        }
        if (audioManager != null && !isInPipNow) {
            Box(
                modifier = Modifier
                    .align(Alignment.CenterEnd)
                    .zIndex(1.5f)
                    .width(26.dp)
                    .height(200.dp)
                    .pointerInput(audioManager, bridge) {
                        awaitEachGesture {
                            var dragFraction = -1f
                            val down = awaitFirstDown(requireUnconsumed = true)
                            if (multiTouchGestureActive ||
                                activeBridge?.isInteractingWithCcState?.value == true ||
                                currentEvent.changes.count { it.pressed } > 1
                            ) {
                                return@awaitEachGesture
                            }
                            val maxVol = audioManager.getStreamMaxVolume(AudioManager.STREAM_MUSIC).coerceAtLeast(1)
                            val drag = awaitVerticalTouchSlopOrCancellation(down.id) { change, overSlop ->
                                change.consume()
                                val curVol = audioManager.getStreamVolume(AudioManager.STREAM_MUSIC)
                                dragFraction = (curVol.toFloat() / maxVol.toFloat()).coerceIn(0f, 1f)
                                dragFraction = (dragFraction - overSlop / 480f).coerceIn(0f, 1f)
                                val targetVol = kotlin.math.round(dragFraction * maxVol).toInt().coerceIn(0, maxVol)
                                runCatching { audioManager.setStreamVolume(AudioManager.STREAM_MUSIC, targetVol, 0) }
                                if (targetVol > 0 && latestIsMuted) {
                                    viewModel.setMuted(false)
                                }
                                volumeHudValue = dragFraction
                                volumeHudTick++
                                userInteractionTick++
                            }
                            if (drag != null) {
                                var pointerId = drag.id
                                while (true) {
                                    val event = awaitPointerEvent()
                                    if (multiTouchGestureActive ||
                                        activeBridge?.isInteractingWithCcState?.value == true ||
                                        event.changes.count { it.pressed } > 1
                                    ) break
                                    val change = event.changes.firstOrNull { it.id == pointerId } ?: break
                                    if (!change.pressed) break
                                    val dy = change.positionChange().y
                                    if (dy != 0f) {
                                        change.consume()
                                        if (dragFraction < 0f) {
                                            dragFraction = audioManager.getStreamVolume(AudioManager.STREAM_MUSIC).toFloat() / maxVol.toFloat()
                                        }
                                        dragFraction = (dragFraction - dy / 480f).coerceIn(0f, 1f)
                                        val targetVol = kotlin.math.round(dragFraction * maxVol).toInt().coerceIn(0, maxVol)
                                        runCatching { audioManager.setStreamVolume(AudioManager.STREAM_MUSIC, targetVol, 0) }
                                        if (targetVol > 0 && latestIsMuted) {
                                            viewModel.setMuted(false)
                                        }
                                        volumeHudValue = dragFraction
                                        volumeHudTick++
                                        userInteractionTick++
                                    }
                                    pointerId = change.id
                                }
                            }
                        }
                    }
            )
        }
    }
}
