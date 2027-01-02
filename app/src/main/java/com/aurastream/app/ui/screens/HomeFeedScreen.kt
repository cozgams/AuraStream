package com.aurastream.app.ui.screens

import android.app.Activity
import android.content.Context
import androidx.compose.ui.res.stringResource
import com.aurastream.app.R
import android.content.ContextWrapper
import android.content.Intent
import android.media.AudioManager
import android.os.Build
import android.os.Environment
import android.os.StatFs
import android.provider.Settings
import android.view.Gravity
import android.view.TextureView
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import androidx.activity.compose.BackHandler
import com.aurastream.app.data.runSuspendCatching
import com.aurastream.app.ui.components.InteractiveSubtitleOverlay
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateDpAsState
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
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.awaitVerticalTouchSlopOrCancellation
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.waitForUpOrCancellation
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.pager.VerticalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.Comment
import androidx.compose.material.icons.automirrored.filled.FormatListBulleted
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowLeft
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.automirrored.filled.VolumeOff
import androidx.compose.material.icons.automirrored.filled.VolumeUp
import androidx.compose.material.icons.filled.*
import androidx.compose.material.icons.outlined.FavoriteBorder
import androidx.compose.material.icons.outlined.StarBorder
import androidx.compose.material3.*
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.material3.pulltorefresh.PullToRefreshDefaults
import androidx.compose.material3.pulltorefresh.rememberPullToRefreshState
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.BiasAlignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shadow
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.input.pointer.pointerInput
import java.util.Locale
import androidx.compose.ui.input.pointer.positionChange
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalInspectionMode
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.PlatformTextStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.zIndex
import android.net.Uri
import androidx.annotation.OptIn as AndroidOptIn
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackException
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.Player
import androidx.media3.common.VideoSize
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DefaultDataSource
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
import androidx.media3.ui.AspectRatioFrameLayout
import java.io.File
import java.util.concurrent.atomic.AtomicReference
import com.aurastream.app.MainActivity
import com.aurastream.app.data.*
import com.aurastream.app.ui.AuraUiState
import com.aurastream.app.ui.AuraViewModel
import com.aurastream.app.ui.HomeFeedFilter
import com.aurastream.app.ui.SubScreen
import com.aurastream.app.ui.components.DecryptingCoverImage
import com.aurastream.app.ui.components.formatBytes
import com.aurastream.app.ui.components.formatDurationSec
import com.aurastream.app.ui.theme.JetBrainsMono
import com.aurastream.app.ui.theme.LocalAuraColors
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Immutable
internal data class DramaPlayerPageState(
    val detail: Detail?,
    val isFav: Boolean,
    val commentsCount: Int,
    val offlineEpsForVideo: List<Int>,
    val verifiedOfflineUrl: String?,
    val hasAnyOfflineEpisodes: Boolean,
    val activeEpisodeDownload: ActiveDownload?,
    val isDownloadQueuePaused: Boolean,
    val playError: String?,
    val isMuted: Boolean,
    val playbackSpeed: Float,
    val playbackLocked: Boolean,
    val streamQualityMode: StreamQualityMode,
    val stopAfterOneEp: Boolean,
    val loopSingleEpisode: Boolean,
    val preferHevc: Boolean,
    val nextEpisodePreload: Boolean,
    val autoSkipIntroSec: Int,
    val wifiTurboMode: Boolean,
    val sleepTimerTriggeredCount: Int,
    val isProbingLines: Boolean,
    val ccEnabled: Boolean = true,
    val aiCcEnabled: Boolean = true,
    val fullEpisodePreCache: Boolean = true,
    val subtitleTrack: EpisodeSubtitleTrack? = null,
    val isFullyCached: Boolean = false,
    val isAppLocked: Boolean = false,
    val isHostForeground: Boolean = true,
    val offlineOnlyMode: Boolean = false
)

@Stable
internal class PlaybackTimelineState(
    initialPosSec: Int,
    initialDurationSec: Int
) {
    var positionSec by mutableIntStateOf(initialPosSec)
    var positionMs by mutableLongStateOf(initialPosSec * 1000L)
    var bufferedSec by mutableIntStateOf(0)
    var durationSec by mutableIntStateOf(initialDurationSec)
    var isScrubbing by mutableStateOf(false)
    var scrubPreviewSec by mutableIntStateOf(0)
}

@Stable
internal class ActivePlayerBridge(
    val videoId: Int,
    val epNum: Int,
    val timelineState: PlaybackTimelineState
) {
    val isPlayingState = mutableStateOf(true)
    val isBufferingState = mutableStateOf(false)
    val showBufferingSpinnerState = mutableStateOf(false)
    val isHolding2xState = mutableStateOf(false)
    val descExpandedState = mutableStateOf(false)
    val userInteractionTickState = mutableIntStateOf(0)
    val isOverlayAutoDimmedState = mutableStateOf(false)
    val episodeSwitchBannerState = mutableStateOf<String?>(null)
    val brightnessHudValueState = mutableStateOf<Float?>(null)
    val volumeHudValueState = mutableStateOf<Float?>(null)
    val seekStepFeedbackState = mutableStateOf<String?>(null)
    val seekStepTimeRangeState = mutableStateOf<String?>(null)
    val seekStepSideState = mutableIntStateOf(0)
    val isInteractingWithCcState = mutableStateOf(false)
    val videoPinchZoomState = mutableFloatStateOf(1f)
    val videoZoomHudVisibleState = mutableStateOf(false)
    val videoAspectRatioState = mutableFloatStateOf(9f / 16f)
    var onResetVideoZoom: () -> Unit = { videoPinchZoomState.floatValue = 1f }
    var hasFatalStreamError by mutableStateOf(false)
    var offlineEpisodeMissing by mutableStateOf(false)
    var isPlayingOfflineFile by mutableStateOf(false)
    var fallbackOfflineEp by mutableStateOf<Int?>(null)
    var activeStreamUrl: String? = null
    var activeStreamHeaders: Map<String, String> = emptyMap()
    var onSeekTo: (Int) -> Unit = {}
    var onSeekBySeconds: (Int, Int) -> Unit = { _, _ -> }
    var onTogglePlayPause: () -> Unit = { isPlayingState.value = !isPlayingState.value }
    var onSetPlaying: (Boolean) -> Unit = { isPlayingState.value = it }
    var onRetryStream: () -> Unit = {}
    var onSwitchMirror: () -> Unit = {}
    var onResume: () -> Unit = { isPlayingState.value = true }
}

internal fun Context.findActivity(): Activity? {
    var current: Context? = this
    while (current is ContextWrapper) {
        if (current is Activity) return current
        current = current.baseContext
    }
    return null
}

internal enum class ActivePlayerSheet {
    NONE,
    EPISODES,
    COMMENTS,
    DOWNLOAD,
    MORE,
    API_KEYS,
    COLLECTIONS
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun HomeFeedScreen(
    uiState: AuraUiState,
    viewModel: AuraViewModel,
    contextItems: List<VideoCard>? = null,
    contextEpisodeNumbers: List<Int>? = null,
    isOfflineOnlyFeed: Boolean = false,
    contextTitle: String? = null,
    contextSessionId: String? = null,
    initialIndex: Int = 0,
    isAppLocked: Boolean = false,
    hasBottomNavBar: Boolean = true,
    isLandscapeMode: Boolean = false,
    isCompactLandscape: Boolean = false,
    onToggleRotate: (() -> Unit)? = null,
    onVideoAspectRatioChanged: ((Float) -> Unit)? = null,
    onBackFromContext: (() -> Unit)? = null,
    onSheetVisibilityChanged: (Boolean) -> Unit = {},
    onCleanViewChanged: (Boolean) -> Unit = {},
    onPlaybackPipEligibleChanged: (Boolean) -> Unit = {}
) {
    val feedItems = contextItems ?: uiState.homeCatalog
    val auraColors = LocalAuraColors.current

    if (feedItems.isEmpty()) {
        if (uiState.isLoadingFeed) {
            com.aurastream.app.ui.components.AuraCinemaStartupPreloader()
            return
        }
        val emptyFeedBackdropBrush = remember(auraColors.topGlow, auraColors.background, auraColors.canvas) {
            Brush.verticalGradient(listOf(auraColors.topGlow, auraColors.background, auraColors.canvas))
        }
        val emptyFeedIconBrush = remember(auraColors.accent) {
            Brush.linearGradient(
                listOf(auraColors.accent.copy(alpha = 0.16f), Color(0xFF0EA5E9).copy(alpha = 0.20f))
            )
        }
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(emptyFeedBackdropBrush)
                .statusBarsPadding()
                .displayCutoutPadding()
                .navigationBarsPadding()
                .verticalScroll(rememberScrollState())
                .padding(start = 24.dp, end = 24.dp, top = 16.dp, bottom = if (hasBottomNavBar) 84.dp else 24.dp),
            contentAlignment = Alignment.Center
        ) {
            Surface(
                shape = RoundedCornerShape(26.dp),
                color = auraColors.surface1,
                shadowElevation = if (auraColors.isDark) 2.dp else 8.dp,
                border = BorderStroke(1.dp, auraColors.accent.copy(alpha = 0.22f)),
                modifier = Modifier
                    .widthIn(max = 380.dp)
                    .fillMaxWidth()
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(24.dp),
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {
                    Box(
                        modifier = Modifier
                            .size(64.dp)
                            .clip(CircleShape)
                            .background(emptyFeedIconBrush),
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(
                            imageVector = Icons.Default.WifiOff,
                            contentDescription = "Upstream unreachable",
                            tint = auraColors.accent,
                            modifier = Modifier.size(30.dp)
                        )
                    }
                    Spacer(modifier = Modifier.height(14.dp))
                    Text(
                        text = if (uiState.offlineOnlyMode) "Offline-Only Mode Active" else "Unable to Load Feed",
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.ExtraBold,
                        color = auraColors.textPrimary,
                        textAlign = TextAlign.Center
                    )
                    Spacer(modifier = Modifier.height(6.dp))
                    Text(
                        text = when {
                            uiState.offlineOnlyMode && uiState.offlineEpisodes.isNotEmpty() -> {
                                val count = uiState.offlineEpisodes.size
                                val epLabel = if (count == 1) "1 downloaded episode" else "$count downloaded episodes"
                                "Online catalog loading is paused. Watch your $epLabel offline or turn off Offline-Only Mode to browse."
                            }
                            uiState.offlineOnlyMode -> {
                                "Online catalog loading is paused. Turn off Offline-Only Mode to browse live dramas."
                            }
                            uiState.offlineEpisodes.isNotEmpty() -> {
                                val count = uiState.offlineEpisodes.size
                                val epLabel = if (count == 1) "1 downloaded episode" else "$count downloaded episodes"
                                "Check your internet connection to refresh the live feed, or watch your $epLabel offline."
                            }
                            else -> {
                                "Check your internet connection and tap Retry or Auto-Recover."
                            }
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = auraColors.textSecondary,
                        textAlign = TextAlign.Center,
                        lineHeight = 18.sp
                    )
                    Spacer(modifier = Modifier.height(18.dp))
                    if (uiState.offlineEpisodes.isNotEmpty()) {
                        Button(
                            onClick = { viewModel.pushSubScreen(SubScreen.Downloads(0)) },
                            colors = ButtonDefaults.buttonColors(containerColor = auraColors.accent),
                            shape = RoundedCornerShape(14.dp),
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(min = 48.dp)
                                .testTag("offline_open_downloads_button")
                        ) {
                            Icon(
                                imageVector = Icons.Default.FolderOpen,
                                contentDescription = null,
                                modifier = Modifier.size(18.dp)
                            )
                            Spacer(modifier = Modifier.width(8.dp))
                            Text(stringResource(R.string.downloads_folder_ep_count, uiState.offlineEpisodes.size), fontWeight = FontWeight.Bold)
                        }
                        Spacer(modifier = Modifier.height(10.dp))
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        if (uiState.offlineOnlyMode) {
                            Button(
                                onClick = { viewModel.setOfflineOnlyMode(false) },
                                colors = ButtonDefaults.buttonColors(containerColor = auraColors.accent),
                                shape = RoundedCornerShape(12.dp),
                                modifier = Modifier.testTag("disable_offline_only_feed_button")
                            ) {
                                Text("Turn Off Offline Mode", fontWeight = FontWeight.Bold)
                            }
                        } else {
                            Button(
                                onClick = { viewModel.refreshHomeFeed() },
                                colors = ButtonDefaults.buttonColors(containerColor = auraColors.accent),
                                shape = RoundedCornerShape(12.dp),
                                modifier = Modifier.testTag("retry_feed_button")
                            ) {
                                Text(stringResource(R.string.action_retry), fontWeight = FontWeight.Bold)
                            }
                            if (contextItems == null && uiState.homeFilter != HomeFeedFilter.RECOMMEND) {
                                OutlinedButton(
                                    onClick = { viewModel.setHomeFilter(HomeFeedFilter.RECOMMEND) },
                                    modifier = Modifier.testTag("back_to_for_you_button")
                                ) {
                                    Text(stringResource(R.string.action_for_you))
                                }
                            } else {
                                OutlinedButton(
                                    onClick = { viewModel.autoRecoverAndRefreshFeed() },
                                    modifier = Modifier.testTag("auto_recover_feed_button")
                                ) {
                                    Text(stringResource(R.string.action_auto_recover))
                                }
                            }
                        }
                    }
                }
            }
        }
        return
    }

    val context = LocalContext.current
    val isInPreviewOrRobolectric = LocalInspectionMode.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val coroutineScope = rememberCoroutineScope()

    val sharedHeaders = remember { AtomicReference<Map<String, String>>(emptyMap()) }
    val playerBundle = remember(context, isInPreviewOrRobolectric) {
        if (isInPreviewOrRobolectric) null else buildLowRamExoPlayer(context, sharedHeaders)
    }
    val sharedExoPlayer = playerBundle?.player

    val activityForBrightness = remember(context) { context.findActivity() }
    DisposableEffect(activityForBrightness) {
        val win = activityForBrightness?.window
        val originalBrightness = runCatching { win?.attributes?.screenBrightness ?: -1f }.getOrDefault(-1f)
        onDispose {
            if (win != null &&
                activityForBrightness?.isFinishing != true &&
                activityForBrightness?.isDestroyed != true
            ) {
                runCatching {
                    val lp = win.attributes
                    if (lp.screenBrightness != originalBrightness) {
                        lp.screenBrightness = originalBrightness
                        win.attributes = lp
                    }
                }
            }
        }
    }

    DisposableEffect(sharedExoPlayer, context) {
        val appContext = context.applicationContext
        onDispose {
            AuraApiClient.isLivePlaybackActive = false
            runCatching { WifiTurboController.setPlaybackTurboActive(appContext, false) }
            runCatching {
                sharedExoPlayer?.stop()
                sharedExoPlayer?.clearMediaItems()
                sharedExoPlayer?.release()
            }
        }
    }

    var wasPlayingBeforeBackground by remember { mutableStateOf(false) }

    val safeInitial = initialIndex.coerceIn(0, (feedItems.size - 1).coerceAtLeast(0))
    val pagerState = rememberPagerState(
        initialPage = safeInitial,
        pageCount = { feedItems.size }
    )

    val contextSessionKey = contextItems?.let { items ->
        contextSessionId ?: "legacy:${items.firstOrNull()?.id}:$safeInitial"
    }
    var appliedContextSessionKey by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(contextSessionKey) {
        if (contextSessionKey != null && appliedContextSessionKey != contextSessionKey) {
            appliedContextSessionKey = contextSessionKey
            if (pagerState.currentPage != safeInitial && safeInitial in 0 until pagerState.pageCount) {
                try {
                    pagerState.scrollToPage(safeInitial)
                } catch (ce: kotlinx.coroutines.CancellationException) {
                    throw ce
                } catch (_: Throwable) {
                    // Guard against concurrent feed mutation or detach
                }
            }
        }
    }

    LaunchedEffect(uiState.homeRefreshNonce, contextItems) {
        if (contextItems == null && uiState.homeRefreshNonce > 0 && pagerState.pageCount > 0) {
            try {
                pagerState.scrollToPage(0)
            } catch (ce: kotlinx.coroutines.CancellationException) {
                throw ce
            } catch (_: Throwable) {
                // Guard against concurrent feed mutation or detach
            }
        }
    }

    val feedHaptic = LocalHapticFeedback.current
    var lastHapticPage by remember { mutableIntStateOf(safeInitial) }
    LaunchedEffect(pagerState.settledPage, contextItems) {
        if (contextItems == null) {
            viewModel.setCurrentHomeIndex(pagerState.settledPage)
        }
        if (pagerState.settledPage != lastHapticPage) {
            lastHapticPage = pagerState.settledPage
            feedHaptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
            val settledVideo = feedItems.getOrNull(pagerState.settledPage)
            val settledEp = if (settledVideo != null) {
                contextEpisodeNumbers?.getOrNull(pagerState.settledPage)
                    ?: viewModel.getActiveEpisode(settledVideo.id)
            } else 1
            val settledOffline = settledVideo != null &&
                uiState.verifiedOfflineKeys.contains(settledVideo.id to settledEp)
            if (!isOfflineOnlyFeed && !uiState.offlineOnlyMode && !settledOffline && !uiState.playbackLocked && !isAppLocked && !com.aurastream.app.data.AuraAdsManager.isPlaybackPausedByAdFlow.value) {
                com.aurastream.app.data.AuraAdsManager.onEpisodeTransition(context = context)
            }
        }
    }

    var lastObservedFilter by remember { mutableStateOf(uiState.homeFilter) }
    LaunchedEffect(uiState.homeFilter, contextItems) {
        if (contextItems == null && lastObservedFilter != uiState.homeFilter) {
            lastObservedFilter = uiState.homeFilter
            if (pagerState.pageCount > 0 && pagerState.currentPage != 0) {
                try {
                    pagerState.scrollToPage(0)
                } catch (ce: kotlinx.coroutines.CancellationException) {
                    throw ce
                } catch (_: Throwable) {
                    // Guard against concurrent feed mutation or detach
                }
            }
        }
    }

    val safeCurrentPage by remember(feedItems.size) {
        derivedStateOf { pagerState.currentPage.coerceIn(0, (feedItems.size - 1).coerceAtLeast(0)) }
    }

    LaunchedEffect(safeCurrentPage, feedItems.size, contextItems, uiState.hasMoreHome) {
        if (contextItems == null && feedItems.isNotEmpty() && safeCurrentPage >= (feedItems.size - 5).coerceAtLeast(0)) {
            viewModel.loadMoreHomeFeed()
        }
    }

    val currentVideo = feedItems[safeCurrentPage]
    val currentEp = contextEpisodeNumbers?.getOrNull(safeCurrentPage)
        ?: viewModel.getActiveEpisode(currentVideo.id)
    val currentOffline = remember(currentVideo.id, currentEp, uiState.verifiedOfflineKeys) {
        uiState.verifiedOfflineKeys.contains(currentVideo.id to currentEp)
    }

    val currentPlayInfoMissing = uiState.playInfoCache["${currentVideo.id}:$currentEp"] == null
    LaunchedEffect(
        currentVideo.id,
        currentEp,
        uiState.ccEnabled,
        isOfflineOnlyFeed,
        currentOffline,
        currentPlayInfoMissing
    ) {
        if (uiState.ccEnabled) {
            viewModel.prefetchSubtitleFromLocalOrCloud(currentVideo.id, currentEp)
        }
        if (!isOfflineOnlyFeed && !currentOffline) {
            viewModel.ensureVideoDetailLoaded(currentVideo.id, currentEp)
        }
    }

    val nextVideoForPreload = feedItems.getOrNull(safeCurrentPage + 1)
    val nextNextVideoForPreload = feedItems.getOrNull(safeCurrentPage + 2)
    val nextEpForPreload = contextEpisodeNumbers?.getOrNull(safeCurrentPage + 1)
    val nextNextEpForPreload = contextEpisodeNumbers?.getOrNull(safeCurrentPage + 2)
    LaunchedEffect(
        nextVideoForPreload?.id,
        nextNextVideoForPreload?.id,
        nextEpForPreload,
        nextNextEpForPreload,
        uiState.ccEnabled,
        isOfflineOnlyFeed,
        currentOffline
    ) {
        if (!isOfflineOnlyFeed && !currentOffline) {
            nextVideoForPreload?.let { viewModel.preloadDramaPlayback(it) }
            nextNextVideoForPreload?.let { viewModel.preloadDramaPlayback(it) }
        } else if (uiState.ccEnabled) {
            nextVideoForPreload?.let {
                viewModel.prefetchSubtitleFromLocalOrCloud(it.id, nextEpForPreload ?: viewModel.getActiveEpisode(it.id))
            }
            nextNextVideoForPreload?.let {
                viewModel.prefetchSubtitleFromLocalOrCloud(it.id, nextNextEpForPreload ?: viewModel.getActiveEpisode(it.id))
            }
        }
    }

    var activeSheet by remember { mutableStateOf(ActivePlayerSheet.NONE) }
    var commentDraftByVideo by rememberSaveable { mutableStateOf("") }
    var commentDraftVideoId by rememberSaveable { mutableIntStateOf(currentVideo.id) }
    LaunchedEffect(currentVideo.id) {
        if (commentDraftVideoId != currentVideo.id) {
            commentDraftVideoId = currentVideo.id
            commentDraftByVideo = ""
        }
    }
    val videoScaleMode = uiState.videoScaleMode

    // Pressing Back when in Clean View / Lock restores normal player controls instead of exiting the screen
    BackHandler(enabled = uiState.playbackLocked) {
        viewModel.setPlaybackLocked(false, silent = false)
    }

    val latestOnSheetVisibilityChanged by rememberUpdatedState(onSheetVisibilityChanged)
    val latestOnCleanViewChanged by rememberUpdatedState(onCleanViewChanged)
    LaunchedEffect(activeSheet) {
        latestOnSheetVisibilityChanged(activeSheet != ActivePlayerSheet.NONE)
    }
    LaunchedEffect(uiState.playbackLocked) {
        latestOnCleanViewChanged(uiState.playbackLocked)
    }
    DisposableEffect(Unit) {
        onDispose {
            latestOnSheetVisibilityChanged(false)
            latestOnCleanViewChanged(false)
            if (onBackFromContext != null) {
                viewModel.setPlaybackLocked(false, silent = true)
            }
        }
    }

    val currentDetail = uiState.detailCache[currentVideo.id]
    val currentTotalEps = maxOf(
        currentDetail?.episodeCount ?: 0,
        currentDetail?.totalEpisodes ?: 0,
        currentDetail?.episodes?.size ?: 0,
        currentVideo.episodeCount,
        currentVideo.totalEpisodes,
        1
    )
    val currentPlayKey = "${currentVideo.id}:$currentEp"
    val currentPlayInfo = uiState.playInfoCache[currentPlayKey]
    val activeBridge = remember(currentVideo.id, currentEp) {
        val resumeSec = viewModel.getResumePositionSec(currentVideo.id, currentEp)
        val knownDur = (currentPlayInfo?.duration ?: 0).coerceAtLeast(0)
        val safeIntro = if (knownDur > uiState.autoSkipIntroSec + 6) uiState.autoSkipIntroSec else 0
        val clampedResume = if (knownDur > 3) resumeSec.coerceAtMost(knownDur - 3) else resumeSec
        ActivePlayerBridge(
            videoId = currentVideo.id,
            epNum = currentEp,
            timelineState = PlaybackTimelineState(
                initialPosSec = maxOf(clampedResume, safeIntro).coerceAtLeast(0),
                initialDurationSec = knownDur
            )
        )
    }
    val hostMainActivity = remember(activityForBrightness) { activityForBrightness as? MainActivity }
    val latestActiveBridge by rememberUpdatedState(activeBridge)
    val isInPipMode by com.aurastream.app.data.AuraAdsManager.isInPipModeFlow.collectAsStateWithLifecycle()
    LaunchedEffect(isInPipMode) {
        if (isInPipMode && activeSheet != ActivePlayerSheet.NONE) {
            activeSheet = ActivePlayerSheet.NONE
        }
    }

    LaunchedEffect(activeBridge.isPlayingState.value) {
        if (!activeBridge.isPlayingState.value) {
            wasPlayingBeforeBackground = false
        }
    }
    val latestOnPlaybackPipEligibleChanged by rememberUpdatedState(onPlaybackPipEligibleChanged)
    val isPipPlaybackEligible = activeBridge.isPlayingState.value &&
        !activeBridge.hasFatalStreamError &&
        !activeBridge.offlineEpisodeMissing
    LaunchedEffect(isPipPlaybackEligible) {
        latestOnPlaybackPipEligibleChanged(isPipPlaybackEligible)
    }
    DisposableEffect(Unit) {
        onDispose { latestOnPlaybackPipEligibleChanged(false) }
    }
    val isPausedByForcedAd by com.aurastream.app.data.AuraAdsManager.isPlaybackPausedByAdFlow.collectAsStateWithLifecycle()
    val isPlaybackBlocked = isAppLocked || isPausedByForcedAd
    val latestIsAppLocked by rememberUpdatedState(isPlaybackBlocked)
    val latestCurrentPlayKey by rememberUpdatedState(currentPlayKey)
    var isActivityStarted by remember { mutableStateOf(true) }
    var isLifecycleActive by remember { mutableStateOf(true) }
    var stoppedForCodecHygiene by remember { mutableStateOf(false) }
    var resumePosAfterStopMs by remember { mutableLongStateOf(0L) }
    var resumeKeyAfterStop by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(currentPlayKey) {
        resumePosAfterStopMs = 0L
        resumeKeyAfterStop = null
    }
    val isHostForeground = isActivityStarted && (isLifecycleActive || (isInPipMode && !isPlaybackBlocked))
    val latestIsHostForeground by rememberUpdatedState(isHostForeground)

    fun suspendPlayerCodecsForBackground(releaseCodecs: Boolean) {
        runCatching {
            val player = sharedExoPlayer
            if (player != null) {
                if (latestActiveBridge.isPlayingState.value) {
                    wasPlayingBeforeBackground = true
                }
                if (releaseCodecs && player.mediaItemCount > 0 && player.playbackState != Player.STATE_IDLE) {
                    val pos = player.currentPosition.coerceAtLeast(0L)
                    resumePosAfterStopMs = pos
                    resumeKeyAfterStop = latestCurrentPlayKey
                    player.pause()
                    player.stop()
                    stoppedForCodecHygiene = true
                } else {
                    player.pause()
                }
            }
            AuraApiClient.isLivePlaybackActive = false
            WifiTurboController.setPlaybackTurboActive(context.applicationContext, false)
        }
    }

    fun resumePlayerCodecsIfNeeded() {
        runCatching {
            val player = sharedExoPlayer ?: return
            val needsPrepare = stoppedForCodecHygiene || player.playbackState == Player.STATE_IDLE
            if (needsPrepare && player.mediaItemCount > 0) {
                stoppedForCodecHygiene = false
                val targetPos = resolveScopedResumePositionMs(
                    savedKey = resumeKeyAfterStop,
                    currentKey = latestCurrentPlayKey,
                    savedPosMs = resumePosAfterStopMs
                )
                resumePosAfterStopMs = 0L
                resumeKeyAfterStop = null
                if (targetPos > 0L) {
                    player.seekTo(targetPos)
                }
                player.prepare()
            } else {
                stoppedForCodecHygiene = false
            }
            if (wasPlayingBeforeBackground && !latestIsAppLocked) {
                wasPlayingBeforeBackground = false
                if (latestActiveBridge.isPlayingState.value && player.mediaItemCount > 0) {
                    player.play()
                }
            }
            val activeNow = !latestIsAppLocked &&
                player.mediaItemCount > 0 &&
                (player.playWhenReady || latestActiveBridge.isPlayingState.value)
            if (activeNow && !latestActiveBridge.isPlayingOfflineFile) {
                AuraApiClient.isLivePlaybackActive = true
                if (uiState.wifiTurboMode) {
                    WifiTurboController.setPlaybackTurboActive(context.applicationContext, true)
                }
            }
        }
    }

    LaunchedEffect(isPlaybackBlocked, sharedExoPlayer) {
        if (isPlaybackBlocked) {
            suspendPlayerCodecsForBackground(releaseCodecs = true)
        } else if (latestIsHostForeground) {
            resumePlayerCodecsIfNeeded()
        }
    }
    LaunchedEffect(isInPipMode, sharedExoPlayer, isPlaybackBlocked) {
        if (isInPipMode && !isPlaybackBlocked) {
            resumePlayerCodecsIfNeeded()
        }
    }
    DisposableEffect(lifecycleOwner, sharedExoPlayer, playerBundle, hostMainActivity) {
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_PAUSE -> {
                    val inPipNow = hostMainActivity?.isInPictureInPictureMode == true ||
                        com.aurastream.app.data.AuraAdsManager.isInPipModeFlow.value
                    if (!inPipNow || latestIsAppLocked) {
                        isLifecycleActive = false
                        suspendPlayerCodecsForBackground(releaseCodecs = false)
                    }
                }
                Lifecycle.Event.ON_STOP -> {
                    isActivityStarted = false
                    isLifecycleActive = false
                    // Release hardware MediaCodec decoders cleanly when backgrounded or when PiP is closed/screen turns off
                    // so Android's MediaResourceManager never forcibly reclaims idle codecs.
                    suspendPlayerCodecsForBackground(releaseCodecs = true)
                }
                Lifecycle.Event.ON_START -> {
                    isActivityStarted = true
                    val inPipNow = hostMainActivity?.isInPictureInPictureMode == true ||
                        com.aurastream.app.data.AuraAdsManager.isInPipModeFlow.value
                    if (inPipNow && !latestIsAppLocked) {
                        resumePlayerCodecsIfNeeded()
                    }
                }
                Lifecycle.Event.ON_RESUME -> {
                    isActivityStarted = true
                    isLifecycleActive = true
                    if (!latestIsAppLocked) {
                        resumePlayerCodecsIfNeeded()
                    }
                }
                else -> Unit
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
        }
    }
    DisposableEffect(hostMainActivity, sharedExoPlayer) {
        val host = hostMainActivity
        if (host == null) {
            onDispose { }
        } else {
            val callback: (Int) -> Unit = { keyAction ->
                if (!latestIsAppLocked) {
                    when (keyAction) {
                        MainActivity.MEDIA_KEY_PLAY_PAUSE -> latestActiveBridge.onTogglePlayPause()
                        MainActivity.MEDIA_KEY_PLAY -> latestActiveBridge.onSetPlaying(true)
                        MainActivity.MEDIA_KEY_PAUSE -> latestActiveBridge.onSetPlaying(false)
                        MainActivity.MEDIA_KEY_REWIND_10 -> latestActiveBridge.onSeekBySeconds(-10, -1)
                        MainActivity.MEDIA_KEY_FORWARD_10 -> latestActiveBridge.onSeekBySeconds(10, 1)
                    }
                }
            }
            host.onMediaKeyAction = callback
            onDispose {
                if (host.onMediaKeyAction === callback) {
                    host.onMediaKeyAction = null
                }
            }
        }
    }
    val currentVerifiedOfflineUrl = remember(uiState.offlineEpisodes, uiState.verifiedOfflineKeys, currentVideo.id, currentEp) {
        val raw = uiState.offlineEpisodes.firstOrNull {
            it.videoId == currentVideo.id && it.epNum == currentEp
        }?.videoUrl.orEmpty()
        if (raw.isNotBlank() && uiState.verifiedOfflineKeys.contains(currentVideo.id to currentEp)) raw else null
    }
    val pagerOverlayAlphaProvider = remember(isInPipMode, pagerState) {
        {
            if (isInPipMode) {
                0f
            } else {
                (1f - kotlin.math.abs(pagerState.currentPageOffsetFraction) * 2.2f).coerceIn(0f, 1f)
            }
        }
    }
    val isPagerSettled by remember {
        derivedStateOf {
            !pagerState.isScrollInProgress &&
                kotlin.math.abs(pagerState.currentPageOffsetFraction) < 0.02f
        }
    }

    // Pause video decoder after actual vertical swipe movement so micro touch jitter never stutters,
    // and resume cleanly ONLY if the user cancels the swipe and snaps back to the exact same page.
    LaunchedEffect(pagerState, sharedExoPlayer, playerBundle) {
        if (sharedExoPlayer == null) return@LaunchedEffect
        var pausedBySwipe = false
        var pausedPage = -1
        snapshotFlow {
            Triple(
                pagerState.isScrollInProgress,
                kotlin.math.abs(pagerState.currentPageOffsetFraction) > 0.05f,
                pagerState.currentPage
            )
        }
            .distinctUntilChanged()
            .collect { (scrolling, pastThreshold, page) ->
                if (scrolling && pastThreshold) {
                    runCatching {
                        if (sharedExoPlayer.isPlaying || sharedExoPlayer.playWhenReady) {
                            pausedBySwipe = true
                            pausedPage = page
                            sharedExoPlayer.pause()
                        }
                    }
                } else if (!scrolling && pausedBySwipe) {
                    val samePage = page == pausedPage
                    pausedBySwipe = false
                    pausedPage = -1
                    if (samePage) {
                        runCatching {
                            if (latestIsHostForeground &&
                                !latestIsAppLocked &&
                                latestActiveBridge.isPlayingState.value &&
                                sharedExoPlayer.playbackState != Player.STATE_IDLE &&
                                !sharedExoPlayer.playWhenReady
                            ) {
                                sharedExoPlayer.play()
                            }
                        }
                    }
                }
            }
    }

    val chromePillBg = Color(0x6B090D16)
    val chromePillBorder = Color.White.copy(alpha = 0.18f)
    val chromePillFg = Color.White

    // Allow YouTube-style pull-to-refresh whenever a drag starts while settled at page 0,
    // without flipping to false on the first scroll frame of the pull gesture itself.
    var wasSettledAtPageZero by remember { mutableStateOf(pagerState.currentPage == 0) }
    LaunchedEffect(pagerState) {
        snapshotFlow {
            Triple(
                pagerState.isScrollInProgress,
                pagerState.currentPage,
                pagerState.settledPage == 0 && kotlin.math.abs(pagerState.currentPageOffsetFraction) < 0.02f
            )
        }.collect { (scrolling, currentPage, atZero) ->
            if (!scrolling) {
                wasSettledAtPageZero = atZero
            } else if (currentPage > 0) {
                wasSettledAtPageZero = false
            }
        }
    }
    val canPullToRefreshHome = contextItems == null &&
        activeSheet == ActivePlayerSheet.NONE &&
        !uiState.playbackLocked
    val pullRefreshState = rememberPullToRefreshState()
    val pullGuardConnection = remember(canPullToRefreshHome, pagerState) {
        object : NestedScrollConnection {
            override fun onPostScroll(
                consumed: Offset,
                available: Offset,
                source: NestedScrollSource
            ): Offset {
                if (!canPullToRefreshHome || !wasSettledAtPageZero || pagerState.currentPage != 0) {
                    if (available.y > 0f) return Offset(0f, available.y)
                }
                return Offset.Zero
            }

            override suspend fun onPostFling(
                consumed: androidx.compose.ui.unit.Velocity,
                available: androidx.compose.ui.unit.Velocity
            ): androidx.compose.ui.unit.Velocity {
                if (!canPullToRefreshHome || !wasSettledAtPageZero || pagerState.currentPage != 0) {
                    if (available.y > 0f) return androidx.compose.ui.unit.Velocity(0f, available.y)
                }
                return androidx.compose.ui.unit.Velocity.Zero
            }
        }
    }

    PullToRefreshBox(
        state = pullRefreshState,
        isRefreshing = contextItems == null && uiState.isRefreshingHome,
        onRefresh = {
            if (canPullToRefreshHome) {
                viewModel.refreshHomeFeed(randomized = true, userInitiatedRefresh = true)
            }
        },
        indicator = {
            PullToRefreshDefaults.Indicator(
                state = pullRefreshState,
                isRefreshing = contextItems == null && uiState.isRefreshingHome,
                modifier = Modifier
                    .align(Alignment.TopCenter)
                    .statusBarsPadding()
                    .padding(top = 48.dp)
            )
        },
        modifier = Modifier
            .fillMaxSize()
            .background(Color(0xFF05070B))
            .testTag("home_feed_root")
    ) {
        VerticalPager(
            state = pagerState,
            key = { idx -> "${feedItems.getOrNull(idx)?.id ?: -1}:${contextEpisodeNumbers?.getOrNull(idx) ?: -1}:$idx" },
            beyondViewportPageCount = 0,
            modifier = Modifier
                .fillMaxSize()
                .zIndex(0f)
                .nestedScroll(pullGuardConnection)
        ) { pageIndex ->
            val video = feedItems.getOrNull(pageIndex) ?: return@VerticalPager
            val isCurrentPage = pagerState.currentPage == pageIndex
            val epNum = contextEpisodeNumbers?.getOrNull(pageIndex) ?: viewModel.getActiveEpisode(video.id)
            val playKey = "${video.id}:$epNum"
            val playInfo = uiState.playInfoCache[playKey]
            val pageDetail = uiState.detailCache[video.id]
            val offlineEpsForVideo = remember(uiState.offlineEpisodes, uiState.verifiedOfflineKeys, video.id) {
                viewModel.playableOfflineEpisodesForVideo(video.id)
            }
            val verifiedOfflineUrl = remember(uiState.offlineEpisodes, uiState.verifiedOfflineKeys, video.id, epNum) {
                val raw = uiState.offlineEpisodes.firstOrNull {
                    it.videoId == video.id && it.epNum == epNum
                }?.videoUrl.orEmpty()
                if (raw.isNotBlank() && uiState.verifiedOfflineKeys.contains(video.id to epNum)) raw else null
            }
            val hasAnyOfflineEpisodes = uiState.offlineEpisodes.isNotEmpty()
            val isFav = uiState.favs.contains(video.id)
            val commentsCount = uiState.commentsByVideo[video.id]?.size ?: 0
            val activeEpisodeDownload = uiState.activeDownloads[playKey]
            val playError = uiState.playErrorByKey[playKey]
            val pageSubtitleTrack = uiState.subtitleTracks[playKey]
            val pageIsFullyCached = uiState.fullCachedEpisodeKeys.contains(playKey)
            val pageState = remember(
                pageDetail,
                isFav,
                commentsCount,
                offlineEpsForVideo,
                verifiedOfflineUrl,
                hasAnyOfflineEpisodes,
                activeEpisodeDownload,
                uiState.isDownloadQueuePaused,
                playError,
                uiState.isMuted,
                uiState.playbackSpeed,
                uiState.playbackLocked,
                uiState.streamQualityMode,
                uiState.stopAfterOneEp,
                uiState.loopSingleEpisode,
                uiState.preferHevc,
                uiState.nextEpisodePreload,
                uiState.autoSkipIntroSec,
                uiState.wifiTurboMode,
                uiState.sleepTimerTriggeredCount,
                uiState.isProbingLines,
                uiState.ccEnabled,
                uiState.aiCcEnabled,
                uiState.fullEpisodePreCache,
                pageSubtitleTrack,
                pageIsFullyCached,
                isPlaybackBlocked,
                isHostForeground,
                uiState.offlineOnlyMode
            ) {
                DramaPlayerPageState(
                    detail = pageDetail,
                    isFav = isFav,
                    commentsCount = commentsCount,
                    offlineEpsForVideo = offlineEpsForVideo,
                    verifiedOfflineUrl = verifiedOfflineUrl,
                    hasAnyOfflineEpisodes = hasAnyOfflineEpisodes,
                    activeEpisodeDownload = activeEpisodeDownload,
                    isDownloadQueuePaused = uiState.isDownloadQueuePaused,
                    playError = playError,
                    isMuted = uiState.isMuted,
                    playbackSpeed = uiState.playbackSpeed,
                    playbackLocked = uiState.playbackLocked,
                    streamQualityMode = uiState.streamQualityMode,
                    stopAfterOneEp = uiState.stopAfterOneEp,
                    loopSingleEpisode = uiState.loopSingleEpisode,
                    preferHevc = uiState.preferHevc,
                    nextEpisodePreload = uiState.nextEpisodePreload,
                    autoSkipIntroSec = uiState.autoSkipIntroSec,
                    wifiTurboMode = uiState.wifiTurboMode,
                    sleepTimerTriggeredCount = uiState.sleepTimerTriggeredCount,
                    isProbingLines = uiState.isProbingLines,
                    ccEnabled = uiState.ccEnabled,
                    aiCcEnabled = uiState.aiCcEnabled,
                    fullEpisodePreCache = uiState.fullEpisodePreCache,
                    subtitleTrack = pageSubtitleTrack,
                    isFullyCached = pageIsFullyCached,
                    isAppLocked = isPlaybackBlocked,
                    isHostForeground = isHostForeground,
                    offlineOnlyMode = uiState.offlineOnlyMode
                )
            }
            val hasNextOfflinePage = isOfflineOnlyFeed && pageIndex + 1 < feedItems.size
            val canAdvancePager = (contextItems == null && pageIndex + 1 < feedItems.size) || hasNextOfflinePage
            val advanceHandler = remember(pageIndex, feedItems.size, contextItems == null, isOfflineOnlyFeed, video.id, epNum) {
                if (canAdvancePager) {
                    {
                        val nextPage = pageIndex + 1
                        if (contextItems == null && nextPage >= (feedItems.size - 4).coerceAtLeast(0)) {
                            viewModel.loadMoreHomeFeed()
                        }
                        if (nextPage < feedItems.size) {
                            coroutineScope.launch {
                                if (nextPage < pagerState.pageCount) {
                                    try {
                                        pagerState.animateScrollToPage(nextPage)
                                        if (isOfflineOnlyFeed) {
                                            viewModel.onOfflineEpisodeCompletedAndAdvanced(video.id, epNum)
                                        }
                                    } catch (ce: kotlinx.coroutines.CancellationException) {
                                        throw ce
                                    } catch (_: Throwable) {
                                        // Guard against pager detach or feed shrink mid-scroll
                                    }
                                }
                            }
                        }
                    }
                } else null
            }

            DramaPlayerPage(
                video = video,
                nextFeedVideo = feedItems.getOrNull(pageIndex + 1),
                epNum = epNum,
                playInfo = playInfo,
                isActivePage = isCurrentPage,
                isPagerSettled = isPagerSettled,
                isContextFeed = contextItems != null,
                isOfflineOnlyFeed = isOfflineOnlyFeed,
                isInPipMode = isInPipMode,
                videoScaleMode = videoScaleMode,
                onSetVideoScaleMode = { mode -> viewModel.setVideoScaleMode(mode) },
                playerBundle = if (isCurrentPage) playerBundle else null,
                sharedHeaders = sharedHeaders,
                pageState = pageState,
                activeBridge = if (isCurrentPage && video.id == activeBridge.videoId && epNum == activeBridge.epNum) activeBridge else null,
                viewModel = viewModel,
                onAdvanceToNextSeries = advanceHandler
            )
        }

        // Dedicated Top-Level Player Overlay Layer above VerticalPager so AndroidView/TextureView
        // can NEVER occlude or swallow the action rail, metadata, episodes bar, or scrubber.
        BoxWithConstraints(
            modifier = Modifier
                .fillMaxSize()
                .zIndex(2f)
        ) {
            val latestOnVideoAspectRatioChanged by rememberUpdatedState(onVideoAspectRatioChanged)
            LaunchedEffect(activeBridge.videoAspectRatioState.floatValue) {
                latestOnVideoAspectRatioChanged?.invoke(activeBridge.videoAspectRatioState.floatValue)
            }
            val isLandscapeContainer = maxWidth > maxHeight
            ActivePlayerOverlayLayer(
                video = currentVideo,
                epNum = currentEp,
                totalEpisodes = currentTotalEps,
                detail = currentDetail,
                verifiedOfflineUrl = currentVerifiedOfflineUrl,
                isFav = uiState.favs.contains(currentVideo.id),
                commentsCount = uiState.commentsByVideo[currentVideo.id]?.size ?: 0,
                activeEpisodeDownload = uiState.activeDownloads[currentPlayKey],
                isDownloadQueuePaused = uiState.isDownloadQueuePaused,
                hasAnyOfflineEpisodes = uiState.offlineEpisodes.isNotEmpty(),
                isProbingLines = uiState.isProbingLines,
                isContextFeed = contextItems != null,
                playbackLocked = uiState.playbackLocked,
                cleanViewMode = uiState.playbackLocked,
                ccEnabled = uiState.ccEnabled,
                ccTextScale = uiState.ccTextScale,
                ccStyle = uiState.ccStyle,
                ccBgOpacity = uiState.ccBgOpacity,
                ccPosX = if (isLandscapeContainer) uiState.ccPosXLandscape else uiState.ccPosX,
                ccPosY = if (isLandscapeContainer) uiState.ccPosYLandscape else uiState.ccPosY,
                subtitleTrack = uiState.subtitleTracks[currentPlayKey],
                subtitleOffsetMs = uiState.subtitleOffsetMsByKey[
                    com.aurastream.app.data.VoiceSubtitleEngine.cacheKey(currentVideo.id, currentEp)
                ] ?: 0L,
                isInPipMode = isInPipMode,
                pagerOverlayAlphaProvider = pagerOverlayAlphaProvider,
                hasBottomNavBar = hasBottomNavBar,
                bridge = activeBridge,
                viewModel = viewModel,
                onOpenEpisodes = { activeSheet = ActivePlayerSheet.EPISODES },
                onOpenComments = { activeSheet = ActivePlayerSheet.COMMENTS },
                onOpenDownload = { activeSheet = ActivePlayerSheet.DOWNLOAD },
                onOpenMore = { activeSheet = ActivePlayerSheet.MORE },
                onToggleRotate = onToggleRotate,
                onSelectEpisode = { targetEp ->
                    if (isOfflineOnlyFeed && contextEpisodeNumbers != null) {
                        val targetIdx = com.aurastream.app.ui.findOfflineFeedEpisodePageIndex(
                            feedItems = feedItems,
                            contextEpisodeNumbers = contextEpisodeNumbers,
                            videoId = currentVideo.id,
                            targetEp = targetEp
                        )
                        if (targetIdx in feedItems.indices) {
                            coroutineScope.launch {
                                try {
                                    if (targetIdx in 0 until pagerState.pageCount) {
                                        pagerState.animateScrollToPage(targetIdx)
                                    }
                                } catch (ce: kotlinx.coroutines.CancellationException) {
                                    throw ce
                                } catch (_: Throwable) {
                                }
                            }
                        } else {
                            viewModel.showToast("Episode $targetEp is not downloaded for offline viewing")
                        }
                    } else {
                        viewModel.selectEpisode(currentVideo, targetEp)
                    }
                },
                modifier = Modifier.fillMaxSize()
            )
        }

        // Bottom-most feed load-more indicator or retry banner when user reaches end of loaded pages
        if (!isInPipMode &&
            contextItems == null &&
            !uiState.playbackLocked &&
            safeCurrentPage == feedItems.lastIndex &&
            (uiState.isLoadingMoreFeed || !uiState.homeLoadMoreError.isNullOrBlank())
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier
                    .align(Alignment.TopCenter)
                    .zIndex(3f)
                    .statusBarsPadding()
                    .padding(top = 56.dp)
                    .minimumInteractiveComponentSize()
                    .clip(RoundedCornerShape(50))
                    .background(chromePillBg)
                    .border(0.8.dp, chromePillBorder, RoundedCornerShape(50))
                    .clickable(enabled = !uiState.isLoadingMoreFeed) {
                        viewModel.loadMoreHomeFeed()
                    }
                    .padding(horizontal = 14.dp, vertical = 6.dp)
                    .testTag("home_load_more_status_pill")
            ) {
                if (uiState.isLoadingMoreFeed) {
                    CircularProgressIndicator(
                        color = auraColors.accent,
                        strokeWidth = 2.dp,
                        modifier = Modifier.size(14.dp)
                    )
                    Text(
                        text = "Loading more dramas...",
                        style = MaterialTheme.typography.labelMedium,
                        color = chromePillFg
                    )
                } else {
                    Icon(
                        imageVector = Icons.Default.Refresh,
                        contentDescription = "Retry loading more",
                        tint = auraColors.accent,
                        modifier = Modifier.size(15.dp)
                    )
                    Text(
                        text = uiState.homeLoadMoreError ?: "Tap to load more",
                        style = MaterialTheme.typography.labelMedium,
                        color = chromePillFg
                    )
                }
            }
        }

        // Single-Row Minimal Cinema Top Bar (TikTok / DramaBox style) — hidden in PiP mode
        if (!isInPipMode && !uiState.playbackLocked) {
            val topShadow = Shadow(color = Color(0xB8000000), offset = Offset(0f, 1.5f), blurRadius = 6f)
            val isNarrowTopBar = androidx.compose.ui.platform.LocalConfiguration.current.screenWidthDp < 400
            val showTopBarRotate = onToggleRotate != null && !isCompactLandscape
            val actionSlotWidth = 44.dp
            val actionCount = if (showTopBarRotate) 3 else 2
            val topActionsReservedEnd = actionSlotWidth * actionCount + 10.dp
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .zIndex(3f)
                    .statusBarsPadding()
                    .displayCutoutPadding()
                    .windowInsetsPadding(WindowInsets.navigationBars.only(WindowInsetsSides.Horizontal))
                    .padding(horizontal = if (isNarrowTopBar) 6.dp else 10.dp, vertical = 6.dp)
                    .height(48.dp)
            ) {
                if (onBackFromContext != null) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier
                            .align(Alignment.CenterStart)
                            .fillMaxWidth()
                            .padding(end = topActionsReservedEnd)
                    ) {
                        IconButton(
                            onClick = onBackFromContext,
                            modifier = Modifier
                                .size(48.dp)
                                .testTag("context_feed_back_button")
                        ) {
                            Box(contentAlignment = Alignment.Center) {
                                Icon(
                                    imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                                    contentDescription = null,
                                    tint = Color.Black.copy(alpha = 0.45f),
                                    modifier = Modifier
                                        .offset(y = 1.dp)
                                        .size(24.dp)
                                )
                                Icon(
                                    imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                                    contentDescription = "Back",
                                    tint = chromePillFg,
                                    modifier = Modifier.size(24.dp)
                                )
                            }
                        }
                        if (currentOffline) {
                            Box(
                                modifier = Modifier
                                    .size(7.dp)
                                    .clip(CircleShape)
                                    .background(auraColors.success)
                            )
                            Spacer(modifier = Modifier.width(6.dp))
                        }
                        val resolvedTopTitle = sequenceOf(
                            uiState.knownVideos[currentVideo.id]?.title,
                            currentVideo.title,
                            currentDetail?.title,
                            contextTitle
                        ).firstOrNull {
                            !it.isNullOrBlank() &&
                                !it.equals("Short Drama", ignoreCase = true) &&
                                !it.equals("Drama", ignoreCase = true)
                        }
                            ?: contextTitle
                            ?: currentVideo.title
                        Text(
                            text = resolvedTopTitle,
                            style = TextStyle(
                                fontSize = 15.sp,
                                fontWeight = FontWeight.SemiBold,
                                color = chromePillFg,
                                shadow = topShadow
                            ),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                } else {
                    // Clean Typographic Feed Tabs responsive across 360dp phones and tablets without clipping
                    BoxWithConstraints(
                        modifier = Modifier
                            .align(Alignment.Center)
                            .fillMaxWidth()
                    ) {
                        val isNarrowViewport = maxWidth < 420.dp
                        val tabsScrollState = rememberScrollState()
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(
                                    start = if (isNarrowViewport) 6.dp else topActionsReservedEnd,
                                    end = topActionsReservedEnd
                                ),
                            contentAlignment = if (isNarrowViewport) Alignment.CenterStart else Alignment.Center
                        ) {
                            Row(
                                modifier = Modifier.horizontalScroll(tabsScrollState),
                                horizontalArrangement = Arrangement.spacedBy(if (isNarrowViewport) 8.dp else 16.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                HomeFeedFilter.entries.forEach { filterOption ->
                                    val selected = uiState.homeFilter == filterOption
                                    Column(
                                        horizontalAlignment = Alignment.CenterHorizontally,
                                        modifier = Modifier
                                            .heightIn(min = 48.dp)
                                            .clickable {
                                                if (selected) {
                                                    viewModel.refreshHomeFeed(randomized = true, userInitiatedRefresh = true)
                                                } else {
                                                    viewModel.setHomeFilter(filterOption)
                                                }
                                            }
                                            .padding(horizontal = if (isNarrowViewport) 2.dp else 4.dp)
                                            .testTag("home_filter_${filterOption.name.lowercase(Locale.ROOT)}"),
                                        verticalArrangement = Arrangement.Center
                                    ) {
                                        Text(
                                            text = filterOption.label,
                                            style = TextStyle(
                                                fontSize = when {
                                                    isNarrowViewport && selected -> 14.5.sp
                                                    isNarrowViewport -> 13.5.sp
                                                    selected -> 15.5.sp
                                                    else -> 14.5.sp
                                                },
                                                fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                                                color = if (selected) Color.White else Color.White.copy(alpha = 0.68f),
                                                shadow = topShadow
                                            ),
                                            maxLines = 1,
                                            softWrap = false
                                        )
                                        Spacer(modifier = Modifier.height(3.dp))
                                        Box(
                                            modifier = Modifier
                                                .width(20.dp)
                                                .height(2.5.dp)
                                                .clip(RoundedCornerShape(50))
                                                .background(if (selected) Color.White else Color.Transparent)
                                        )
                                    }
                                }
                            }
                        }
                    }
                }

                // Top-Right Action Group: Rotate (portrait only; landscape exit lives in cinema bottom bar) + Clean View + Volume / Mute
                Row(
                    modifier = Modifier.align(Alignment.CenterEnd),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    if (showTopBarRotate) {
                        val rotateIcon = if (isLandscapeMode) Icons.Default.FullscreenExit else Icons.Default.ScreenRotation
                        IconButton(
                            onClick = onToggleRotate,
                            modifier = Modifier
                                .width(actionSlotWidth)
                                .height(48.dp)
                                .testTag("rotate_video_button")
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(36.dp)
                                    .clip(CircleShape)
                                    .background(Color(0x5A080C16))
                                    .border(0.65.dp, Color.White.copy(alpha = 0.22f), CircleShape),
                                contentAlignment = Alignment.Center
                            ) {
                                Icon(
                                    imageVector = rotateIcon,
                                    contentDescription = null,
                                    tint = Color.Black.copy(alpha = 0.70f),
                                    modifier = Modifier
                                        .offset(y = 1.dp)
                                        .size(19.dp)
                                )
                                Icon(
                                    imageVector = rotateIcon,
                                    contentDescription = if (isLandscapeMode) "Exit Full Screen" else "Rotate Video",
                                    tint = chromePillFg.copy(alpha = 0.94f),
                                    modifier = Modifier.size(19.dp)
                                )
                            }
                        }
                    }
                    IconButton(
                        onClick = { viewModel.togglePlaybackLock() },
                        modifier = Modifier
                            .width(actionSlotWidth)
                            .height(48.dp)
                            .testTag("top_clean_lock_button")
                    ) {
                        Box(
                            modifier = Modifier
                                .size(36.dp)
                                .clip(CircleShape)
                                .background(Color(0x5A080C16))
                                .border(0.65.dp, Color.White.copy(alpha = 0.22f), CircleShape),
                            contentAlignment = Alignment.Center
                        ) {
                            Icon(
                                imageVector = Icons.Default.VisibilityOff,
                                contentDescription = null,
                                tint = Color.Black.copy(alpha = 0.70f),
                                modifier = Modifier
                                    .offset(y = 1.dp)
                                    .size(19.dp)
                            )
                            Icon(
                                imageVector = Icons.Default.VisibilityOff,
                                contentDescription = "Clean View",
                                tint = chromePillFg.copy(alpha = 0.94f),
                                modifier = Modifier.size(19.dp)
                            )
                        }
                    }

                    IconButton(
                        onClick = { viewModel.toggleMute() },
                        modifier = Modifier
                            .width(actionSlotWidth)
                            .height(48.dp)
                            .testTag("mute_toggle_button")
                    ) {
                        val muteIcon = if (uiState.isMuted) {
                            Icons.AutoMirrored.Filled.VolumeOff
                        } else {
                            Icons.AutoMirrored.Filled.VolumeUp
                        }
                        Box(
                            modifier = Modifier
                                .size(36.dp)
                                .clip(CircleShape)
                                .background(Color(0x5A080C16))
                                .border(0.65.dp, Color.White.copy(alpha = 0.22f), CircleShape),
                            contentAlignment = Alignment.Center
                        ) {
                            Icon(
                                imageVector = muteIcon,
                                contentDescription = null,
                                tint = Color.Black.copy(alpha = 0.70f),
                                modifier = Modifier
                                    .offset(y = 1.dp)
                                    .size(20.dp)
                            )
                            Icon(
                                imageVector = muteIcon,
                                contentDescription = if (uiState.isMuted) "Unmute" else "Mute",
                                tint = if (uiState.isMuted) auraColors.danger else chromePillFg.copy(alpha = 0.94f),
                                modifier = Modifier.size(20.dp)
                            )
                        }
                    }
                }
            }
        } else if (!isInPipMode) {
            // Subtle Top-Right Action Group in Clean View & Lock (Rotate + Exit Clean View + Volume)
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .zIndex(3f)
                    .statusBarsPadding()
                    .displayCutoutPadding()
                    .windowInsetsPadding(WindowInsets.navigationBars.only(WindowInsetsSides.Horizontal))
                    .padding(horizontal = 10.dp, vertical = 6.dp)
                    .height(48.dp)
            ) {
                Row(
                    modifier = Modifier.align(Alignment.CenterEnd),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    if (onToggleRotate != null) {
                        IconButton(
                            onClick = onToggleRotate,
                            modifier = Modifier
                                .size(48.dp)
                                .testTag("rotate_video_button")
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(32.dp)
                                    .clip(CircleShape)
                                    .background(chromePillBg.copy(alpha = 0.62f))
                                    .border(0.85.dp, Color.White.copy(alpha = 0.25f), CircleShape),
                                contentAlignment = Alignment.Center
                            ) {
                                Icon(
                                    imageVector = if (isLandscapeMode) Icons.Default.FullscreenExit else Icons.Default.ScreenRotation,
                                    contentDescription = if (isLandscapeMode) "Exit Full Screen" else "Rotate Video",
                                    tint = chromePillFg,
                                    modifier = Modifier.size(18.dp)
                                )
                            }
                        }
                    }
                    IconButton(
                        onClick = { viewModel.setPlaybackLocked(false, silent = false) },
                        modifier = Modifier
                            .size(48.dp)
                            .testTag("unlock_playback_button")
                    ) {
                        val cleanExitAccent = androidx.compose.ui.graphics.lerp(auraColors.accent, Color.White, 0.42f)
                        Box(
                            modifier = Modifier
                                .size(32.dp)
                                .clip(CircleShape)
                                .background(chromePillBg.copy(alpha = 0.62f))
                                .border(0.85.dp, cleanExitAccent.copy(alpha = 0.78f), CircleShape),
                            contentAlignment = Alignment.Center
                        ) {
                            Icon(
                                imageVector = Icons.Default.Visibility,
                                contentDescription = "Exit Clean View",
                                tint = cleanExitAccent,
                                modifier = Modifier.size(18.dp)
                            )
                        }
                    }

                    IconButton(
                        onClick = { viewModel.toggleMute() },
                        modifier = Modifier
                            .size(48.dp)
                            .testTag("mute_toggle_button")
                    ) {
                        val muteIcon = if (uiState.isMuted) {
                            Icons.AutoMirrored.Filled.VolumeOff
                        } else {
                            Icons.AutoMirrored.Filled.VolumeUp
                        }
                        Box(contentAlignment = Alignment.Center) {
                            Icon(
                                imageVector = muteIcon,
                                contentDescription = null,
                                tint = Color.Black.copy(alpha = 0.70f),
                                modifier = Modifier
                                    .offset(y = 1.dp)
                                    .size(21.dp)
                            )
                            Icon(
                                imageVector = muteIcon,
                                contentDescription = if (uiState.isMuted) "Unmute" else "Mute",
                                tint = if (uiState.isMuted) auraColors.danger else chromePillFg.copy(alpha = 0.88f),
                                modifier = Modifier.size(21.dp)
                            )
                        }
                    }
                }
            }
        }

        // Bottom Sheets with safe navigation bar clearance (v0.1.12)
        if (!isInPipMode && !com.aurastream.app.ui.components.LocalSuppressModalOverlays.current) when (activeSheet) {
            ActivePlayerSheet.EPISODES -> {
                LaunchedEffect(currentVideo.id, currentEp, isOfflineOnlyFeed) {
                    if (!isOfflineOnlyFeed && viewModel.isOnlineRequestsAllowed()) {
                        viewModel.loadDramaSheetsMetadataIfOnline(currentVideo.id, currentEp)
                        viewModel.loadRelatedAndSeasons(currentVideo)
                    }
                }
                val currentActiveDownloadEpSet = remember(uiState.activeDownloads, currentVideo.id) {
                    uiState.activeDownloads.values
                        .filter { it.videoId == currentVideo.id }
                        .map { it.epNum }
                        .toSet()
                }
                val currentCcReadyEpSet = remember(
                    currentVideo.id,
                    currentTotalEps,
                    uiState.subtitleTracks,
                    uiState.offlineEpisodes
                ) {
                    val out = LinkedHashSet<Int>()
                    out.addAll(com.aurastream.app.data.CloudSubtitleRepository.knownManifestEpisodesForSeries(currentVideo.id))
                    uiState.offlineEpisodes.forEach { epItem ->
                        if (epItem.videoId == currentVideo.id && epItem.hasOfflineSubtitles) {
                            out.add(epItem.epNum)
                        }
                    }
                    for (ep in 1..currentTotalEps.coerceAtMost(500)) {
                        val key = com.aurastream.app.data.VoiceSubtitleEngine.cacheKey(currentVideo.id, ep)
                        val mem = uiState.subtitleTracks[key]
                        if ((mem != null && mem.cues.isNotEmpty() && !mem.isPartial) ||
                            com.aurastream.app.data.VoiceSubtitleEngine.hasLocalSubtitleFast(context, currentVideo.id, ep)
                        ) {
                            out.add(ep)
                        }
                    }
                    out
                }
                val isCurrentReminded = remember(uiState.episodeReminders, currentVideo.id) {
                    uiState.episodeReminders.any { it.videoId == currentVideo.id }
                }
                EpisodesBottomSheet(
                    video = currentVideo,
                    currentEp = currentEp,
                    totalEpisodesOverride = currentTotalEps,
                    detail = uiState.detailCache[currentVideo.id],
                    offlineEpisodes = uiState.offlineEpisodes,
                    history = uiState.history,
                    relatedVideos = uiState.relatedByVideo[currentVideo.id].orEmpty(),
                    isLoadingRelated = uiState.loadingRelatedVideoIds.contains(currentVideo.id),
                    activeDownloadEpisodeSet = currentActiveDownloadEpSet,
                    ccReadyEpSet = currentCcReadyEpSet,
                    isReminded = isCurrentReminded,
                    onToggleReminder = {
                        viewModel.toggleEpisodeReminder(currentVideo, uiState.detailCache[currentVideo.id])
                    },
                    onSelectEpisode = { ep ->
                        if (isOfflineOnlyFeed && contextEpisodeNumbers != null) {
                            val offlineIdx = com.aurastream.app.ui.findOfflineFeedEpisodePageIndex(
                                feedItems = feedItems,
                                contextEpisodeNumbers = contextEpisodeNumbers,
                                videoId = currentVideo.id,
                                targetEp = ep
                            )
                            if (offlineIdx in feedItems.indices) {
                                coroutineScope.launch {
                                    try {
                                        if (offlineIdx in 0 until pagerState.pageCount) {
                                            pagerState.animateScrollToPage(offlineIdx)
                                        }
                                    } catch (ce: kotlinx.coroutines.CancellationException) {
                                        throw ce
                                    } catch (_: Throwable) {
                                    }
                                }
                            } else {
                                viewModel.showToast("Episode $ep is not downloaded for offline viewing")
                            }
                        } else {
                            viewModel.selectEpisode(currentVideo, ep)
                        }
                        activeSheet = ActivePlayerSheet.NONE
                    },
                    onOpenRelatedVideo = { targetVideo, orderedRelated ->
                        activeSheet = ActivePlayerSheet.NONE
                        viewModel.openDramaInFeed(
                            card = targetVideo,
                            listContext = listOf(targetVideo) + orderedRelated.filter { it.id != targetVideo.id },
                            epNum = viewModel.getActiveEpisode(targetVideo.id)
                        )
                    },
                    onRetryRelated = {
                        viewModel.loadRelatedAndSeasons(currentVideo, forceRefresh = true)
                    },
                    onOpenBatchDownload = {
                        activeSheet = ActivePlayerSheet.DOWNLOAD
                    },
                    onOpenCreator = { creator ->
                        activeSheet = ActivePlayerSheet.NONE
                        val resolvedId = viewModel.resolveAuthorId(creator)
                        val displayName = com.aurastream.app.data.AuraSecurityGuard.sanitizeAuthorDisplayName(creator.name)
                        viewModel.pushSubScreen(
                            SubScreen.CreatorProfile(creator.copy(id = resolvedId, name = displayName))
                        )
                    },
                    onDismiss = { activeSheet = ActivePlayerSheet.NONE }
                )
            }
            ActivePlayerSheet.COMMENTS -> {
                LaunchedEffect(currentVideo.id, currentEp) {
                    viewModel.loadDramaSheetsMetadataIfOnline(currentVideo.id, currentEp)
                }
                CommentsBottomSheet(
                    video = currentVideo,
                    comments = uiState.commentsByVideo[currentVideo.id] ?: emptyList(),
                    onPostComment = { text -> viewModel.postComment(currentVideo.id, text) },
                    onToggleLike = { commentId -> viewModel.toggleCommentLike(currentVideo.id, commentId) },
                    onDismiss = { activeSheet = ActivePlayerSheet.NONE },
                    draft = if (commentDraftVideoId == currentVideo.id) commentDraftByVideo else "",
                    onDraftChange = { next ->
                        commentDraftVideoId = currentVideo.id
                        commentDraftByVideo = next
                    }
                )
            }
            ActivePlayerSheet.DOWNLOAD -> {
                DownloadAndBatchSheet(
                    video = currentVideo,
                    currentEp = currentEp,
                    totalEpisodesOverride = currentTotalEps,
                    defaultQuality = uiState.downloadQuality,
                    offlineEpisodes = uiState.offlineEpisodes,
                    activeDownloads = uiState.activeDownloads,
                    onDownloadSingle = { ep, q ->
                        viewModel.downloadEpisodeOffline(currentVideo, ep, q)
                    },
                    onDownloadBatch = { eps, q ->
                        viewModel.batchDownloadEpisodes(currentVideo, eps, q)
                        activeSheet = ActivePlayerSheet.NONE
                    },
                    onDismiss = { activeSheet = ActivePlayerSheet.NONE }
                )
            }
            ActivePlayerSheet.MORE -> {
                val currentSubtitleTrack = uiState.subtitleTracks[currentPlayKey]
                val currentEpisodeFullyCached = uiState.fullCachedEpisodeKeys.contains(currentPlayKey)
                MoreControlsSheet(
                    video = currentVideo,
                    epNum = currentEp,
                    currentPositionMsProvider = { activeBridge.timelineState.positionMs },
                    isOfflineDownloaded = currentOffline || activeBridge.isPlayingOfflineFile,
                    isFullyCached = currentEpisodeFullyCached,
                    subtitleTrack = currentSubtitleTrack,
                    onRetrySubtitles = {
                        val streamUrl = activeBridge.activeStreamUrl ?: currentVerifiedOfflineUrl
                        if (!streamUrl.isNullOrBlank()) {
                            viewModel.setCcEnabled(true)
                            val retryMissing = currentSubtitleTrack?.isPartial == true &&
                                currentSubtitleTrack.missingChunkIndices.isNotEmpty()
                            viewModel.ensureEpisodeSubtitles(
                                videoId = currentVideo.id,
                                epNum = currentEp,
                                mediaUrl = streamUrl,
                                headers = activeBridge.activeStreamHeaders,
                                forceRegenerate = true,
                                retryMissingOnly = retryMissing
                            )
                        } else {
                            viewModel.showToast("Wait for episode playback to load before generating CC")
                        }
                    },
                    onOpenApiKeys = {
                        viewModel.clearApiKeyVerifyError()
                        activeSheet = ActivePlayerSheet.API_KEYS
                    },
                    onOpenCollections = {
                        activeSheet = ActivePlayerSheet.COLLECTIONS
                    },
                    onNotInterested = {
                        activeSheet = ActivePlayerSheet.NONE
                        viewModel.markVideoNotInterested(currentVideo)
                    },
                    onOpenCcLayoutEditor = {
                        val activeUrl = activeBridge.activeStreamUrl ?: currentVerifiedOfflineUrl
                        activeSheet = ActivePlayerSheet.NONE
                        viewModel.openCcLayoutEditor(
                            previewVideoId = currentVideo.id,
                            previewEpNum = currentEp,
                            previewStreamUrl = activeUrl,
                            previewCoverUrl = currentVideo.cover,
                            previewTitle = currentVideo.title,
                            previewHeaders = activeBridge.activeStreamHeaders,
                            initialPositionMs = activeBridge.timelineState.positionMs.coerceAtLeast(0L)
                        )
                    },
                    onEnterCleanView = {
                        activeSheet = ActivePlayerSheet.NONE
                        viewModel.togglePlaybackLock()
                    },
                    onShareDrama = {
                        activeSheet = ActivePlayerSheet.NONE
                        val shareSummary = buildString {
                            append("Watching \"${currentVideo.title}\"")
                            if (currentTotalEps > 1) {
                                append(" (EP $currentEp / $currentTotalEps)")
                            }
                            val topTags = currentVideo.tags
                                .map { it.trim() }
                                .filter { it.isNotEmpty() }
                                .take(3)
                            if (topTags.isNotEmpty()) {
                                append("\nGenres: ${topTags.joinToString(", ")}")
                            }
                            append("\nShared from AuraStream")
                            append("\nDownload app: ${com.aurastream.app.data.AppUpdater.OFFICIAL_DOWNLOAD_PAGE_URL}")
                        }
                        val sendIntent = Intent(Intent.ACTION_SEND).apply {
                            type = "text/plain"
                            putExtra(Intent.EXTRA_SUBJECT, currentVideo.title)
                            putExtra(Intent.EXTRA_TEXT, shareSummary)
                        }
                        val liveActivity = com.aurastream.app.data.AppUpdater.findActivity(context)
                            ?.takeUnless { it.isFinishing || it.isDestroyed }
                        val launchCtx = liveActivity ?: context.applicationContext
                        val chooser = Intent.createChooser(sendIntent, "Share Drama").apply {
                            if (liveActivity == null) addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                        }
                        com.aurastream.app.ui.components.ExternalKeySetupTracker.prepareForExternalLaunch(launchCtx)
                        runCatching { launchCtx.startActivity(chooser) }
                            .onFailure {
                                com.aurastream.app.ui.components.ExternalKeySetupTracker.consumeIfActive()
                                viewModel.showToast("No share app available")
                            }
                    },
                    uiState = uiState,
                    viewModel = viewModel,
                    onDismiss = { activeSheet = ActivePlayerSheet.NONE }
                )
            }
            ActivePlayerSheet.API_KEYS -> {
                val apiKeyPool by viewModel.apiKeyPoolState.collectAsStateWithLifecycle()
                com.aurastream.app.ui.components.ApiKeyManagerSheet(
                    snapshot = apiKeyPool,
                    authMode = uiState.authMode,
                    isVerifyingNewKeys = uiState.isVerifyingNewApiKeys,
                    verifyFeedbackError = uiState.lastApiKeyVerifyError,
                    onClearVerifyError = { viewModel.clearApiKeyVerifyError() },
                    onOpenSetupGuide = {
                        activeSheet = ActivePlayerSheet.NONE
                        viewModel.openApiKeyOnboarding()
                    },
                    onAddKeys = { raw, label -> viewModel.addGeminiApiKeys(raw, label) },
                    onRemoveKey = { id -> viewModel.removeGeminiApiKey(id) },
                    onToggleKeyEnabled = { id, enabled -> viewModel.setGeminiApiKeyEnabled(id, enabled) },
                    onSelectRoutingMode = { mode -> viewModel.setApiKeyRoutingMode(mode) },
                    onTestSingleKey = { id -> viewModel.testGeminiApiKey(id) },
                    onTestAllKeys = { viewModel.testAllGeminiApiKeys() },
                    onClearCooldowns = { viewModel.clearGeminiApiKeyCooldowns() },
                    onRemoveInvalidKeys = { viewModel.removeInvalidGeminiApiKeys() },
                    onRenameKey = { id, label -> viewModel.renameGeminiApiKey(id, label) },
                    onDismiss = {
                        viewModel.clearApiKeyVerifyError()
                        activeSheet = ActivePlayerSheet.NONE
                    }
                )
            }
            ActivePlayerSheet.COLLECTIONS -> {
                SaveToCollectionSheet(
                    video = currentVideo,
                    collections = uiState.customCollections,
                    onToggleInCollection = { colId ->
                        viewModel.toggleVideoInCollection(colId, currentVideo)
                    },
                    onCreateCollection = { name ->
                        viewModel.createDramaCollection(name, initialVideo = currentVideo)
                    },
                    onDismiss = { activeSheet = ActivePlayerSheet.NONE }
                )
            }
            ActivePlayerSheet.NONE -> Unit
        }
    }
}

// DramaPlayerPage and ActivePlayerOverlayLayer live in HomeDramaPlayerPage.kt and HomePlayerOverlayLayer.kt.


