package com.aurastream.app.ui.screens

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.media.AudioManager
import android.os.Build
import android.os.Environment
import android.os.StatFs
import android.provider.Settings
import android.view.TextureView
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.awaitVerticalTouchSlopOrCancellation
import androidx.compose.foundation.gestures.waitForUpOrCancellation
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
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
import androidx.compose.material.icons.automirrored.filled.VolumeOff
import androidx.compose.material.icons.automirrored.filled.VolumeUp
import androidx.compose.material.icons.filled.*
import androidx.compose.material.icons.outlined.FavoriteBorder
import androidx.compose.material.icons.outlined.StarBorder
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shadow
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.changedToUpIgnoreConsumed
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChange
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalInspectionMode
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import android.net.Uri
import androidx.annotation.OptIn as AndroidOptIn
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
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
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Stable
private class PlaybackTimelineState(
    initialPosSec: Int,
    initialDurationSec: Int
) {
    var positionSec by mutableIntStateOf(initialPosSec)
    var bufferedSec by mutableIntStateOf(0)
    var durationSec by mutableIntStateOf(initialDurationSec)
    var isScrubbing by mutableStateOf(false)
    var scrubPreviewSec by mutableIntStateOf(0)
}

private fun Context.findActivity(): Activity? {
    var current: Context? = this
    while (current is ContextWrapper) {
        if (current is Activity) return current
        current = current.baseContext
    }
    return null
}

private enum class ActivePlayerSheet {
    NONE,
    EPISODES,
    COMMENTS,
    DOWNLOAD,
    MORE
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
    initialIndex: Int = 0,
    onBackFromContext: (() -> Unit)? = null,
    onSheetVisibilityChanged: (Boolean) -> Unit = {},
    onCleanViewChanged: (Boolean) -> Unit = {}
) {
    val feedItems = contextItems ?: uiState.homeCatalog
    val auraColors = LocalAuraColors.current

    if (feedItems.isEmpty()) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(auraColors.background)
                .statusBarsPadding()
                .padding(horizontal = 24.dp),
            contentAlignment = Alignment.Center
        ) {
            if (uiState.isLoadingFeed) {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    CircularProgressIndicator(color = auraColors.accent)
                    Spacer(modifier = Modifier.height(14.dp))
                    Text(
                        text = "Loading live catalog from ${uiState.baseLineUrl}...",
                        style = MaterialTheme.typography.bodyMedium,
                        color = auraColors.textSecondary,
                        textAlign = TextAlign.Center
                    )
                }
            } else {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .widthIn(max = 380.dp)
                        .clip(RoundedCornerShape(24.dp))
                        .background(auraColors.surface1)
                        .border(0.8.dp, auraColors.borderSubtle, RoundedCornerShape(24.dp))
                        .padding(22.dp),
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {
                    Icon(
                        imageVector = Icons.Default.WifiOff,
                        contentDescription = "Upstream unreachable",
                        tint = auraColors.accent,
                        modifier = Modifier.size(38.dp)
                    )
                    Spacer(modifier = Modifier.height(12.dp))
                    Text(
                        text = "Unable to Load Feed",
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold,
                        color = auraColors.textPrimary,
                        textAlign = TextAlign.Center
                    )
                    Spacer(modifier = Modifier.height(6.dp))
                    Text(
                        text = if (uiState.offlineEpisodes.isNotEmpty()) {
                            "Check your internet connection to refresh the live feed, or watch your ${uiState.offlineEpisodes.size} downloaded episodes offline."
                        } else {
                            "Check your internet connection and tap Retry or Auto-Recover."
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = auraColors.textSecondary,
                        textAlign = TextAlign.Center
                    )
                    Spacer(modifier = Modifier.height(16.dp))
                    if (uiState.offlineEpisodes.isNotEmpty()) {
                        Button(
                            onClick = { viewModel.pushSubScreen(SubScreen.Downloads(0)) },
                            colors = ButtonDefaults.buttonColors(containerColor = auraColors.accent),
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("offline_open_downloads_button")
                        ) {
                            Icon(
                                imageVector = Icons.Default.FolderOpen,
                                contentDescription = null,
                                modifier = Modifier.size(18.dp)
                            )
                            Spacer(modifier = Modifier.width(8.dp))
                            Text("Download Folder (${uiState.offlineEpisodes.size} EP)")
                        }
                        Spacer(modifier = Modifier.height(10.dp))
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        OutlinedButton(
                            onClick = { viewModel.refreshHomeFeed() },
                            modifier = Modifier.testTag("retry_feed_button")
                        ) {
                            Text("Retry")
                        }
                        if (contextItems == null && uiState.homeFilter != HomeFeedFilter.RECOMMEND) {
                            OutlinedButton(
                                onClick = { viewModel.setHomeFilter(HomeFeedFilter.RECOMMEND) },
                                modifier = Modifier.testTag("back_to_for_you_button")
                            ) {
                                Text("For You")
                            }
                        } else {
                            OutlinedButton(
                                onClick = { viewModel.autoRecoverAndRefreshFeed() },
                                modifier = Modifier.testTag("auto_recover_feed_button")
                            ) {
                                Text("Auto-Recover")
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
        val originalBrightness = win?.attributes?.screenBrightness ?: -1f
        onDispose {
            if (win != null) {
                val lp = win.attributes
                if (lp.screenBrightness != originalBrightness) {
                    lp.screenBrightness = originalBrightness
                    win.attributes = lp
                }
            }
        }
    }

    DisposableEffect(sharedExoPlayer) {
        onDispose {
            runCatching {
                sharedExoPlayer?.stop()
                sharedExoPlayer?.clearMediaItems()
                sharedExoPlayer?.release()
            }
        }
    }

    var wasPlayingBeforeBackground by remember { mutableStateOf(false) }
    DisposableEffect(lifecycleOwner, sharedExoPlayer) {
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_PAUSE, Lifecycle.Event.ON_STOP -> {
                    runCatching {
                        if (sharedExoPlayer?.playWhenReady == true) {
                            wasPlayingBeforeBackground = true
                        }
                        sharedExoPlayer?.pause()
                    }
                }
                Lifecycle.Event.ON_RESUME -> {
                    runCatching {
                        if (wasPlayingBeforeBackground) {
                            wasPlayingBeforeBackground = false
                            sharedExoPlayer?.play()
                        }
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

    val safeInitial = initialIndex.coerceIn(0, (feedItems.size - 1).coerceAtLeast(0))
    val pagerState = rememberPagerState(
        initialPage = safeInitial,
        pageCount = { feedItems.size }
    )

    LaunchedEffect(safeInitial, contextTitle, feedItems.size) {
        if (contextItems != null && pagerState.currentPage != safeInitial && safeInitial in feedItems.indices) {
            pagerState.scrollToPage(safeInitial)
        }
    }

    LaunchedEffect(pagerState.settledPage, contextItems) {
        if (contextItems == null) {
            viewModel.setCurrentHomeIndex(pagerState.settledPage)
        }
    }

    LaunchedEffect(uiState.homeFilter, contextItems) {
        if (contextItems == null && feedItems.isNotEmpty() && pagerState.currentPage != 0) {
            pagerState.scrollToPage(0)
        }
    }

    LaunchedEffect(pagerState.currentPage, feedItems.size, contextItems) {
        if (contextItems == null && feedItems.isNotEmpty() && pagerState.currentPage >= (feedItems.size - 4).coerceAtLeast(0)) {
            viewModel.loadMoreHomeFeed()
        }
    }

    val safeCurrentPage = pagerState.currentPage.coerceIn(0, feedItems.size - 1)
    val currentVideo = feedItems[safeCurrentPage]
    val currentEp = contextEpisodeNumbers?.getOrNull(safeCurrentPage)
        ?: viewModel.getActiveEpisode(currentVideo.id)

    LaunchedEffect(currentVideo.id, currentEp, safeCurrentPage, feedItems.size, isOfflineOnlyFeed) {
        if (!isOfflineOnlyFeed) {
            viewModel.ensureVideoDetailLoaded(currentVideo.id, currentEp)
            val nextVideo = feedItems.getOrNull(safeCurrentPage + 1)
            if (nextVideo != null) {
                viewModel.preloadDramaPlayback(nextVideo)
            }
        }
    }

    var activeSheet by remember { mutableStateOf(ActivePlayerSheet.NONE) }
    var fitVideoToScreen by remember { mutableStateOf(false) }
    var cleanViewMode by remember { mutableStateOf(false) }

    // Pressing Back when locked or in Clean View restores the normal player controls instead of exiting the app
    BackHandler(enabled = cleanViewMode || uiState.playbackLocked) {
        if (uiState.playbackLocked) {
            viewModel.togglePlaybackLock()
        } else if (cleanViewMode) {
            cleanViewMode = false
        }
    }

    LaunchedEffect(activeSheet) {
        onSheetVisibilityChanged(activeSheet != ActivePlayerSheet.NONE)
    }
    LaunchedEffect(cleanViewMode) {
        onCleanViewChanged(cleanViewMode)
    }
    DisposableEffect(Unit) {
        onDispose {
            onSheetVisibilityChanged(false)
            onCleanViewChanged(false)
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
    val currentOffline = remember(currentVideo.id, currentEp, uiState.verifiedOfflineKeys) {
        uiState.verifiedOfflineKeys.contains(currentVideo.id to currentEp)
    }
    val isPagerSettled by remember {
        derivedStateOf {
            !pagerState.isScrollInProgress &&
                kotlin.math.abs(pagerState.currentPageOffsetFraction) < 0.02f
        }
    }

    // Pause video decoder only after actual vertical swipe movement so micro touch jitter never causes play/pause stutter
    LaunchedEffect(pagerState, sharedExoPlayer) {
        if (sharedExoPlayer == null) return@LaunchedEffect
        snapshotFlow {
            pagerState.isScrollInProgress &&
                kotlin.math.abs(pagerState.currentPageOffsetFraction) > 0.05f
        }
            .distinctUntilChanged()
            .collect { shouldPause ->
                if (shouldPause) {
                    runCatching {
                        if (sharedExoPlayer.isPlaying) {
                            sharedExoPlayer.pause()
                        }
                    }
                }
            }
    }

    val chromePillBg = Color(0x6B090D16)
    val chromePillBorder = Color.White.copy(alpha = 0.18f)
    val chromePillFg = Color.White

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color(0xFF05070B))
            .testTag("home_feed_root")
    ) {
        VerticalPager(
            state = pagerState,
            key = { idx -> "${feedItems[idx].id}:${contextEpisodeNumbers?.getOrNull(idx) ?: idx}" },
            beyondViewportPageCount = 0,
            modifier = Modifier.fillMaxSize(),
            userScrollEnabled = !uiState.playbackLocked
        ) { pageIndex ->
            val video = feedItems[pageIndex]
            val isCurrentPage = pagerState.currentPage == pageIndex
            val epNum = contextEpisodeNumbers?.getOrNull(pageIndex) ?: viewModel.getActiveEpisode(video.id)
            val playInfo = uiState.playInfoCache["${video.id}:$epNum"]
            val hasNextOfflinePage = isOfflineOnlyFeed && pageIndex + 1 < feedItems.size
            val canAdvancePager = (contextItems == null && pageIndex + 1 < feedItems.size) || hasNextOfflinePage
            val advanceHandler = remember(pageIndex, feedItems.size, contextItems == null, isOfflineOnlyFeed, video.id, epNum) {
                if (canAdvancePager) {
                    {
                        val nextPage = pageIndex + 1
                        if (contextItems == null && nextPage >= (feedItems.size - 3).coerceAtLeast(0)) {
                            viewModel.loadMoreHomeFeed()
                        }
                        if (nextPage < feedItems.size) {
                            coroutineScope.launch {
                                pagerState.animateScrollToPage(nextPage)
                                if (isOfflineOnlyFeed) {
                                    viewModel.onOfflineEpisodeCompletedAndAdvanced(video.id, epNum)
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
                fitVideoToScreen = fitVideoToScreen,
                cleanViewMode = cleanViewMode,
                playerBundle = if (isCurrentPage) playerBundle else null,
                sharedHeaders = sharedHeaders,
                uiState = uiState,
                viewModel = viewModel,
                onAdvanceToNextSeries = advanceHandler,
                onExitCleanView = { cleanViewMode = false },
                onOpenEpisodes = { activeSheet = ActivePlayerSheet.EPISODES },
                onOpenComments = { activeSheet = ActivePlayerSheet.COMMENTS },
                onOpenDownload = { activeSheet = ActivePlayerSheet.DOWNLOAD },
                onOpenMore = { activeSheet = ActivePlayerSheet.MORE }
            )
        }

        // Minimalist Cinema Top Overlay: Single clean row (Episode/Back pill on left, Mute + Clean View on right)
        if (!uiState.playbackLocked && !cleanViewMode) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .statusBarsPadding()
                    .padding(horizontal = 14.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                if (onBackFromContext != null) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier
                            .weight(1f, fill = false)
                            .padding(end = 8.dp)
                            .heightIn(min = 40.dp)
                            .clip(RoundedCornerShape(50))
                            .background(chromePillBg)
                            .border(0.8.dp, chromePillBorder, RoundedCornerShape(50))
                            .clickable(onClick = onBackFromContext)
                            .padding(horizontal = 12.dp, vertical = 8.dp)
                            .testTag("context_feed_back_button")
                    ) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                            contentDescription = "Back",
                            tint = chromePillFg,
                            modifier = Modifier.size(18.dp)
                        )
                        if (currentOffline) {
                            Spacer(modifier = Modifier.width(6.dp))
                            Box(
                                modifier = Modifier
                                    .size(7.dp)
                                    .clip(CircleShape)
                                    .background(auraColors.success)
                            )
                        }
                        Spacer(modifier = Modifier.width(6.dp))
                        Text(
                            text = contextTitle ?: currentVideo.title,
                            style = MaterialTheme.typography.labelLarge,
                            color = chromePillFg,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                } else {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        modifier = Modifier
                            .heightIn(min = 38.dp)
                            .clip(RoundedCornerShape(50))
                            .background(chromePillBg)
                            .border(0.8.dp, chromePillBorder, RoundedCornerShape(50))
                            .clickable { activeSheet = ActivePlayerSheet.EPISODES }
                            .padding(horizontal = 12.dp, vertical = 6.dp)
                            .testTag("top_episode_status_pill")
                    ) {
                        Box(
                            modifier = Modifier
                                .size(6.dp)
                                .clip(CircleShape)
                                .background(if (currentOffline) auraColors.success else auraColors.accent)
                        )
                        Text(
                            text = if (currentOffline) "OFFLINE · EP $currentEp" else "EP $currentEp / $currentTotalEps",
                            fontFamily = JetBrainsMono,
                            fontSize = 10.5.sp,
                            fontWeight = FontWeight.Bold,
                            color = chromePillFg
                        )
                    }
                }

                // Sleek 2-icon Top-Right Control Pill (Mute & Clean View; Aspect Ratio & Lock live in More)
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier
                        .clip(RoundedCornerShape(50))
                        .background(chromePillBg)
                        .border(0.8.dp, chromePillBorder, RoundedCornerShape(50))
                        .padding(horizontal = 4.dp, vertical = 2.dp)
                ) {
                    IconButton(
                        onClick = { viewModel.toggleMute() },
                        modifier = Modifier
                            .size(40.dp)
                            .testTag("mute_toggle_button")
                    ) {
                        Icon(
                            imageVector = if (uiState.isMuted) Icons.AutoMirrored.Filled.VolumeOff else Icons.AutoMirrored.Filled.VolumeUp,
                            contentDescription = if (uiState.isMuted) "Unmute" else "Mute",
                            tint = if (uiState.isMuted) auraColors.danger else chromePillFg,
                            modifier = Modifier.size(19.dp)
                        )
                    }
                    IconButton(
                        onClick = { cleanViewMode = true },
                        modifier = Modifier
                            .size(40.dp)
                            .testTag("clean_mode_toggle_button")
                    ) {
                        Icon(
                            imageVector = Icons.Default.VisibilityOff,
                            contentDescription = "Clean view",
                            tint = chromePillFg,
                            modifier = Modifier.size(18.dp)
                        )
                    }
                }
            }
        } else if (!uiState.playbackLocked && cleanViewMode) {
            // Minimal corner button to exit Clean View without covering the video scene
            Box(
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .statusBarsPadding()
                    .padding(top = 12.dp, end = 14.dp)
                    .size(36.dp)
                    .clip(CircleShape)
                    .background(chromePillBg.copy(alpha = 0.62f))
                    .border(0.8.dp, chromePillBorder, CircleShape)
                    .clickable { cleanViewMode = false }
                    .testTag("exit_clean_mode_button"),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    imageVector = Icons.Default.Visibility,
                    contentDescription = "Show controls",
                    tint = chromePillFg,
                    modifier = Modifier.size(17.dp)
                )
            }
        } else {
            // Compact Top-End Lock Badge (out of the center video scene)
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(5.dp),
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .statusBarsPadding()
                    .padding(top = 12.dp, end = 14.dp)
                    .clip(RoundedCornerShape(50))
                    .background(chromePillBg.copy(alpha = 0.72f))
                    .border(0.85.dp, auraColors.accent.copy(alpha = 0.65f), RoundedCornerShape(50))
                    .clickable { viewModel.togglePlaybackLock() }
                    .padding(horizontal = 11.dp, vertical = 6.dp)
                    .testTag("unlock_playback_button")
            ) {
                Icon(
                    imageVector = Icons.Default.LockOpen,
                    contentDescription = "Unlock screen",
                    tint = auraColors.accent,
                    modifier = Modifier.size(14.dp)
                )
                Text(
                    text = "Unlock",
                    style = MaterialTheme.typography.labelMedium,
                    fontWeight = FontWeight.Bold,
                    color = chromePillFg
                )
            }
        }

        // Bottom Sheets with safe navigation bar clearance (v0.1.12)
        when (activeSheet) {
            ActivePlayerSheet.EPISODES -> {
                LaunchedEffect(currentVideo.id) {
                    viewModel.loadRelatedAndSeasons(currentVideo)
                }
                EpisodesBottomSheet(
                    video = currentVideo,
                    currentEp = currentEp,
                    totalEpisodesOverride = currentTotalEps,
                    detail = uiState.detailCache[currentVideo.id],
                    offlineEpisodes = uiState.offlineEpisodes,
                    relatedVideos = uiState.relatedByVideo[currentVideo.id].orEmpty(),
                    isLoadingRelated = uiState.loadingRelatedVideoIds.contains(currentVideo.id),
                    onSelectEpisode = { ep ->
                        val offlineIdx = contextEpisodeNumbers?.indexOf(ep) ?: -1
                        if (isOfflineOnlyFeed && contextEpisodeNumbers != null) {
                            if (offlineIdx >= 0) {
                                coroutineScope.launch { pagerState.animateScrollToPage(offlineIdx) }
                            } else {
                                viewModel.showToast("Episode $ep is not downloaded for offline viewing")
                            }
                        } else {
                            viewModel.selectEpisode(currentVideo, ep)
                        }
                        activeSheet = ActivePlayerSheet.NONE
                    },
                    onOpenRelatedVideo = { targetVideo, allRelated ->
                        activeSheet = ActivePlayerSheet.NONE
                        val playlist = (listOf(targetVideo) + allRelated.filter { it.id != targetVideo.id }).distinctBy { it.id }
                        viewModel.pushSubScreen(
                            SubScreen.ContextFeed(
                                title = targetVideo.title,
                                items = playlist,
                                initialIndex = 0,
                                initialEpisode = viewModel.getActiveEpisode(targetVideo.id)
                            )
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
                        val displayName = creator.name.ifBlank { "AuraStream Studio" }
                        viewModel.pushSubScreen(
                            SubScreen.CreatorProfile(creator.copy(id = resolvedId, name = displayName))
                        )
                    },
                    onDismiss = { activeSheet = ActivePlayerSheet.NONE }
                )
            }
            ActivePlayerSheet.COMMENTS -> {
                CommentsBottomSheet(
                    video = currentVideo,
                    comments = uiState.commentsByVideo[currentVideo.id] ?: emptyList(),
                    onPostComment = { text -> viewModel.postComment(currentVideo.id, text) },
                    onToggleLike = { commentId -> viewModel.toggleCommentLike(currentVideo.id, commentId) },
                    onDismiss = { activeSheet = ActivePlayerSheet.NONE }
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
                MoreControlsSheet(
                    video = currentVideo,
                    fitVideoToScreen = fitVideoToScreen,
                    onSetFitVideoToScreen = { fit ->
                        fitVideoToScreen = fit
                        viewModel.showToast(if (fit) "Aspect: Fit frame" else "Aspect: Fill screen")
                    },
                    uiState = uiState,
                    viewModel = viewModel,
                    onDismiss = { activeSheet = ActivePlayerSheet.NONE }
                )
            }
            ActivePlayerSheet.NONE -> Unit
        }
    }
}

@AndroidOptIn(UnstableApi::class)
@Composable
private fun DramaPlayerPage(
    video: VideoCard,
    nextFeedVideo: VideoCard?,
    epNum: Int,
    playInfo: PlayInfo?,
    isActivePage: Boolean,
    isPagerSettled: Boolean,
    isContextFeed: Boolean,
    isOfflineOnlyFeed: Boolean,
    fitVideoToScreen: Boolean,
    cleanViewMode: Boolean,
    playerBundle: AuraPlayerBundle?,
    sharedHeaders: AtomicReference<Map<String, String>>,
    uiState: AuraUiState,
    viewModel: AuraViewModel,
    onAdvanceToNextSeries: (() -> Unit)?,
    onExitCleanView: () -> Unit,
    onOpenEpisodes: () -> Unit,
    onOpenComments: () -> Unit,
    onOpenDownload: () -> Unit,
    onOpenMore: () -> Unit
) {
    val context = LocalContext.current
    val activity = remember(context) { context.findActivity() }
    val isInPreviewOrRobolectric = LocalInspectionMode.current
    val auraColors = LocalAuraColors.current

    val detail = uiState.detailCache[video.id]
    val totalEpisodes = maxOf(
        detail?.episodeCount ?: 0,
        detail?.totalEpisodes ?: 0,
        detail?.episodes?.size ?: 0,
        video.episodeCount,
        video.totalEpisodes,
        1
    )
    val videoDescription = remember(detail?.description, video.description) {
        (detail?.description?.takeIf { it.isNotBlank() } ?: video.description).trim()
    }

    var isPlaying by remember(video.id, epNum) { mutableStateOf(true) }
    var isHolding2x by remember { mutableStateOf(false) }
    var showDoubleTapHeart by remember { mutableStateOf(false) }
    var descExpanded by remember(video.id) { mutableStateOf(false) }
    var firstFrameRendered by remember(video.id, epNum) { mutableStateOf(false) }
    var videoAspectRatio by remember(video.id, epNum) { mutableFloatStateOf(9f / 16f) }
    var lastPreparedUrl by remember(video.id, epNum) { mutableStateOf<String?>(null) }

    // Isolated timeline holder so 500ms playback updates NEVER recompose DramaPlayerPage or AndroidView
    val timelineState = remember(video.id, epNum) {
        val resumeSec = viewModel.getResumePositionSec(video.id, epNum)
        val knownDur = (playInfo?.duration ?: 0).coerceAtLeast(0)
        val safeIntro = if (knownDur > uiState.autoSkipIntroSec + 6) uiState.autoSkipIntroSec else 0
        val clampedResume = if (knownDur > 3) resumeSec.coerceAtMost(knownDur - 3) else resumeSec
        PlaybackTimelineState(
            initialPosSec = maxOf(clampedResume, safeIntro).coerceAtLeast(0),
            initialDurationSec = knownDur
        )
    }
    var appliedIntroSkip by remember(video.id, epNum) { mutableStateOf(false) }

    var seekStepFeedback by remember(video.id, epNum) { mutableStateOf<String?>(null) }
    var seekStepSide by remember(video.id, epNum) { mutableIntStateOf(0) } // -1 left, 0 center, +1 right
    var brightnessHudValue by remember { mutableStateOf<Float?>(null) }

    val offlineEpsForVideo = remember(uiState.offlineEpisodes, uiState.verifiedOfflineKeys, video.id) {
        viewModel.playableOfflineEpisodesForVideo(video.id)
    }
    val nextOfflineEp = remember(offlineEpsForVideo, epNum) {
        offlineEpsForVideo.firstOrNull { it > epNum }
    }
    val offlineMatch = remember(uiState.offlineEpisodes, video.id, epNum) {
        uiState.offlineEpisodes.firstOrNull {
            it.videoId == video.id && it.epNum == epNum
        }
    }
    val verifiedOfflineUrl = remember(offlineMatch?.videoUrl, uiState.verifiedOfflineKeys, video.id, epNum) {
        val raw = offlineMatch?.videoUrl.orEmpty()
        if (raw.isNotBlank() && uiState.verifiedOfflineKeys.contains(video.id to epNum)) raw else null
    }
    val playKey = "${video.id}:$epNum"
    val playError = uiState.playErrorByKey[playKey]
    val candidateStreams = remember(
        isOfflineOnlyFeed,
        verifiedOfflineUrl,
        playInfo?.videoUrl,
        playInfo?.videoUrlHevc,
        playInfo?.fallbackVideoUrl,
        uiState.preferHevc
    ) {
        if (isOfflineOnlyFeed) {
            listOfNotNull(verifiedOfflineUrl)
        } else {
            val onlinePrimary = if (uiState.preferHevc && !playInfo?.videoUrlHevc.isNullOrBlank()) {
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
    val offlineEpisodeMissing = isOfflineOnlyFeed && verifiedOfflineUrl.isNullOrBlank()
    var isBuffering by remember(video.id, epNum) { mutableStateOf(candidateStreams.isEmpty() && !offlineEpisodeMissing) }
    val safeFallbackIndex = fallbackIndex.coerceIn(0, (candidateStreams.size - 1).coerceAtLeast(0))
    val activeStreamUrl = candidateStreams.getOrNull(safeFallbackIndex)
    val isPlayingOfflineFile = activeStreamUrl?.startsWith("file://") == true

    LaunchedEffect(offlineEpisodeMissing) {
        if (offlineEpisodeMissing) {
            isBuffering = false
        }
    }

    LaunchedEffect(pendingAutoPlayerRetry, video.id, epNum) {
        if (pendingAutoPlayerRetry) {
            delay(if (autoPlayerRetryCount <= 1) 900L else 2200L)
            pendingAutoPlayerRetry = false
            lastPreparedUrl = null
            fallbackIndex = 0
            isBuffering = true
            isPlaying = true
            viewModel.ensureVideoDetailLoaded(video.id, epNum, forceRefreshPlay = true)
        }
    }

    LaunchedEffect(playInfo?.videoUrl, playInfo?.videoUrlHevc, playError, candidateStreams.size) {
        if (streamExhausted && playError == null && candidateStreams.isNotEmpty() && !isPlayingOfflineFile) {
            streamExhausted = false
            autoRefreshedToken = false
            autoPlayerRetryCount = 0
            pendingAutoPlayerRetry = false
            lastPreparedUrl = null
            fallbackIndex = 0
            isBuffering = true
            isPlaying = true
        }
    }

    var showBufferingSpinner by remember(video.id, epNum) { mutableStateOf(false) }
    LaunchedEffect(isBuffering, isPlaying, streamExhausted, isPlayingOfflineFile) {
        if (isBuffering && isPlaying && !streamExhausted) {
            delay(if (isPlayingOfflineFile) 280L else 220L)
            showBufferingSpinner = true
        } else {
            showBufferingSpinner = false
        }
    }

    val exoPlayer = if (isActivePage) playerBundle?.player else null

    val latestCandidateStreams by rememberUpdatedState(candidateStreams)
    val latestTotalEpisodes by rememberUpdatedState(totalEpisodes)
    val latestNextOfflineEp by rememberUpdatedState(nextOfflineEp)
    val latestIsPlayingOfflineFile by rememberUpdatedState(isPlayingOfflineFile)
    val latestStopAfterOneEp by rememberUpdatedState(uiState.stopAfterOneEp)
    val latestIsContextFeed by rememberUpdatedState(isContextFeed)
    val latestIsOfflineOnlyFeed by rememberUpdatedState(isOfflineOnlyFeed)
    val latestHasNextFeedVideo by rememberUpdatedState(nextFeedVideo != null)
    val latestOnAdvanceToNextSeries by rememberUpdatedState(onAdvanceToNextSeries)
    val latestPlayHeaders by rememberUpdatedState(playInfo?.headers)

    val latestActiveStreamUrl by rememberUpdatedState(activeStreamUrl)

    // Keep Player.Listener registered cleanly across 1Hz timeline ticks so onRenderedFirstFrame() is never dropped
    DisposableEffect(exoPlayer, isActivePage, video.id, epNum) {
        if (exoPlayer == null || !isActivePage) {
            onDispose { }
        } else {
            fun isPreparedForActiveStream(): Boolean {
                val expected = latestActiveStreamUrl
                if (expected.isNullOrBlank()) return false
                val curUri = runCatching {
                    exoPlayer.currentMediaItem?.localConfiguration?.uri?.toString()
                }.getOrNull()
                return curUri == expected
            }

            fun syncReadyFrameAndAspect(size: VideoSize) {
                if (!isPreparedForActiveStream()) return
                if (size.width > 0 && size.height > 0) {
                    val ratio = (size.width.toFloat() * size.pixelWidthHeightRatio) / size.height.toFloat()
                    if (ratio.isFinite() && ratio > 0.1f) {
                        videoAspectRatio = ratio
                    }
                    if (exoPlayer.playbackState == Player.STATE_READY) {
                        firstFrameRendered = true
                        isBuffering = false
                    }
                }
            }
            if (isPreparedForActiveStream()) {
                syncReadyFrameAndAspect(exoPlayer.videoSize)
                if (exoPlayer.playbackState == Player.STATE_READY && exoPlayer.isPlaying) {
                    firstFrameRendered = true
                    isBuffering = false
                }
            }

            val listener = object : Player.Listener {
                override fun onVideoSizeChanged(videoSize: VideoSize) {
                    syncReadyFrameAndAspect(videoSize)
                }

                override fun onIsPlayingChanged(playingNow: Boolean) {
                    if (playingNow && isPreparedForActiveStream() && exoPlayer.playbackState == Player.STATE_READY) {
                        isBuffering = false
                        if (exoPlayer.videoSize.width > 0 && exoPlayer.videoSize.height > 0) {
                            firstFrameRendered = true
                        }
                    }
                }

                override fun onPlaybackStateChanged(playbackState: Int) {
                    isBuffering = playbackState == Player.STATE_BUFFERING
                    if (playbackState == Player.STATE_READY) {
                        if (!isPreparedForActiveStream()) return
                        isBuffering = false
                        syncReadyFrameAndAspect(exoPlayer.videoSize)
                        val dur = runCatching { (exoPlayer.duration.coerceAtLeast(0L) / 1000L).toInt() }.getOrDefault(0)
                        if (dur > 0) {
                            timelineState.durationSec = dur
                            if (!appliedIntroSkip &&
                                uiState.autoSkipIntroSec > 0 &&
                                viewModel.getResumePositionSec(video.id, epNum) == 0 &&
                                dur > uiState.autoSkipIntroSec + 6 &&
                                exoPlayer.currentPosition < 2_500L
                            ) {
                                appliedIntroSkip = true
                                runCatching {
                                    exoPlayer.seekTo(uiState.autoSkipIntroSec * 1000L)
                                    timelineState.positionSec = uiState.autoSkipIntroSec
                                }
                            } else {
                                appliedIntroSkip = true
                            }
                        }
                    } else if (playbackState == Player.STATE_ENDED) {
                        if (!isPreparedForActiveStream()) return
                        if (latestIsOfflineOnlyFeed) {
                            val advance = latestOnAdvanceToNextSeries
                            if (latestHasNextFeedVideo && advance != null) {
                                advance.invoke()
                            } else {
                                runCatching {
                                    exoPlayer.seekTo(0L)
                                    exoPlayer.playWhenReady = true
                                }
                            }
                        } else if (latestStopAfterOneEp && !latestIsContextFeed && latestHasNextFeedVideo && latestOnAdvanceToNextSeries != null) {
                            // 1-Episode Mode: stop advancing episodes of this drama and move cleanly to the next series
                            isPlaying = false
                            runCatching { exoPlayer.pause() }
                            latestOnAdvanceToNextSeries?.invoke()
                        } else {
                            val onlineNow = viewModel.isNetworkAvailable()
                            val offlineNext = latestNextOfflineEp
                            val targetNextEp = when {
                                latestIsContextFeed && latestIsPlayingOfflineFile && offlineNext != null -> offlineNext
                                onlineNow && epNum < latestTotalEpisodes -> epNum + 1
                                !onlineNow -> offlineNext
                                else -> null
                            }
                            if (targetNextEp != null) {
                                viewModel.selectEpisode(video, targetNextEp)
                            } else {
                                runCatching {
                                    exoPlayer.seekTo(0L)
                                    exoPlayer.playWhenReady = true
                                }
                            }
                        }
                    }
                }

                override fun onRenderedFirstFrame() {
                    if (!isPreparedForActiveStream()) return
                    firstFrameRendered = true
                    isBuffering = false
                }

                override fun onPlayerError(error: PlaybackException) {
                    isBuffering = false
                    val streams = latestCandidateStreams
                    val currentFallback = fallbackIndex.coerceIn(0, (streams.size - 1).coerceAtLeast(0))
                    val nextIndex = currentFallback + 1
                    val currentUrl = streams.getOrNull(currentFallback)
                    val currentlyOffline = currentUrl?.startsWith("file://") == true
                    if (currentlyOffline && !latestIsOfflineOnlyFeed && viewModel.isNetworkAvailable()) {
                        // Offline file failed while online: invalidate broken local verification and fall back cleanly to online stream
                        viewModel.invalidateOfflineEpisodeVerification(video.id, epNum)
                        lastPreparedUrl = null
                        fallbackIndex = 0
                        isBuffering = true
                        viewModel.ensureVideoDetailLoaded(video.id, epNum, forceRefreshPlay = true)
                    } else if (nextIndex < streams.size) {
                        lastPreparedUrl = null
                        fallbackIndex = nextIndex
                    } else if (!autoRefreshedToken && !currentlyOffline && !latestIsOfflineOnlyFeed && viewModel.isNetworkAvailable()) {
                        autoRefreshedToken = true
                        autoPlayerRetryCount = (autoPlayerRetryCount + 1).coerceAtLeast(1)
                        lastPreparedUrl = null
                        fallbackIndex = 0
                        isBuffering = true
                        viewModel.ensureVideoDetailLoaded(video.id, epNum, forceRefreshPlay = true)
                    } else if (autoPlayerRetryCount < 2 && !currentlyOffline && !latestIsOfflineOnlyFeed && viewModel.isNetworkAvailable()) {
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
            exoPlayer.addListener(listener)
            onDispose {
                exoPlayer.removeListener(listener)
            }
        }
    }

    // Apply dynamic streaming quality constraints and disable external text track rendering
    LaunchedEffect(uiState.streamQualityMode, exoPlayer, isActivePage) {
        if (exoPlayer != null && isActivePage) {
            runCatching {
                val budget = DeviceMemoryProfile.detect(context)
                val params = exoPlayer.trackSelectionParameters.buildUpon()
                    .setTrackTypeDisabled(C.TRACK_TYPE_TEXT, true)
                when (uiState.streamQualityMode) {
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
        uiState.stopAfterOneEp,
        isContextFeed,
        isOfflineOnlyFeed
    ) {
        if (exoPlayer != null && isActivePage) {
            val stopOneEpActive = uiState.stopAfterOneEp && !isContextFeed && nextFeedVideo != null
            val hasOfflineFolderNext = isOfflineOnlyFeed && nextFeedVideo != null
            val hasNextAdvance = stopOneEpActive ||
                hasOfflineFolderNext ||
                (!isOfflineOnlyFeed && viewModel.isNetworkAvailable() && epNum < totalEpisodes) ||
                (!isOfflineOnlyFeed && nextOfflineEp != null)
            runCatching {
                exoPlayer.repeatMode = if (hasNextAdvance) Player.REPEAT_MODE_OFF else Player.REPEAT_MODE_ONE
            }
        }
    }

    // Defer ExoPlayer codec setup until VerticalPager settles so swipes stay completely hitch-free
    LaunchedEffect(activeStreamUrl, isActivePage, isPagerSettled, streamExhausted, playerBundle, epNum) {
        val activeBundle = playerBundle
        if (exoPlayer != null && activeBundle != null && isActivePage && isPagerSettled && !streamExhausted && !activeStreamUrl.isNullOrBlank()) {
            val nextHeaders = LinkedHashMap<String, String>(8).apply {
                put("Referer", "${AuraApiClient.currentBase}/")
                put("Origin", AuraApiClient.currentBase)
                put("Accept", "*/*")
                latestPlayHeaders?.forEach { (k, v) -> put(k, v) }
            }
            sharedHeaders.set(nextHeaders)

            if (lastPreparedUrl == activeStreamUrl && exoPlayer.playbackState != Player.STATE_IDLE) {
                exoPlayer.playWhenReady = isPlaying
                return@LaunchedEffect
            }

            // Skip debounce for instant local offline playback; brief debounce for network flings
            val isLocalFile = activeStreamUrl.startsWith("file://")
            if (!isLocalFile) {
                delay(45)
            }

            isBuffering = !isLocalFile
            firstFrameRendered = false
            lastPreparedUrl = activeStreamUrl
            runCatching {
                val savedResumeSec = viewModel.getResumePositionSec(video.id, epNum)
                val knownDur = (playInfo?.duration ?: timelineState.durationSec).coerceAtLeast(0)
                val safeIntroSec = if (knownDur > uiState.autoSkipIntroSec + 6) uiState.autoSkipIntroSec else 0
                val clampedResume = if (knownDur > 3) savedResumeSec.coerceAtMost(knownDur - 3) else savedResumeSec
                val initialSeekSec = maxOf(clampedResume, safeIntroSec).coerceAtLeast(0)
                if (initialSeekSec > 0) {
                    appliedIntroSkip = true
                }
                val mediaSource = buildAuraMediaSource(activeStreamUrl, activeBundle)
                exoPlayer.setMediaSource(mediaSource, if (initialSeekSec > 0) initialSeekSec * 1000L else 0L)
                exoPlayer.prepare()
                exoPlayer.volume = if (uiState.isMuted) 0f else 1f
                exoPlayer.playbackParameters = PlaybackParameters(if (isHolding2x) 2.0f else uiState.playbackSpeed)
                exoPlayer.playWhenReady = isPlaying
            }.onFailure {
                lastPreparedUrl = null
                val nextIndex = safeFallbackIndex + 1
                if (nextIndex < latestCandidateStreams.size) {
                    fallbackIndex = nextIndex
                } else {
                    streamExhausted = true
                }
            }
        } else if (isActivePage && exoPlayer != null && (streamExhausted || activeStreamUrl.isNullOrBlank())) {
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

    // Once the active video renders its first frame, silently pre-buffer the upcoming episode for instant start
    LaunchedEffect(
        firstFrameRendered,
        isActivePage,
        isPagerSettled,
        video.id,
        epNum,
        totalEpisodes,
        nextFeedVideo?.id,
        uiState.nextEpisodePreload,
        uiState.stopAfterOneEp,
        isContextFeed,
        isOfflineOnlyFeed
    ) {
        if (firstFrameRendered && isActivePage && isPagerSettled && uiState.nextEpisodePreload && !isInPreviewOrRobolectric && !isOfflineOnlyFeed) {
            delay(450L)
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

    LaunchedEffect(isPlaying, isActivePage, exoPlayer) {
        if (exoPlayer != null && isActivePage) {
            runCatching { exoPlayer.playWhenReady = isPlaying }
        }
    }

    // Hold low-latency Wi-Fi radio lock only during active online playback when Wi-Fi Max Speed Mode is enabled
    val shouldHoldWifiTurbo = isActivePage &&
        isPlaying &&
        !isPlayingOfflineFile &&
        !activeStreamUrl.isNullOrBlank() &&
        uiState.wifiTurboMode &&
        !isInPreviewOrRobolectric

    LaunchedEffect(shouldHoldWifiTurbo) {
        WifiTurboController.setPlaybackTurboActive(context, shouldHoldWifiTurbo)
        viewModel.refreshWifiLinkMetrics()
    }

    DisposableEffect(isActivePage) {
        onDispose {
            if (isActivePage) {
                WifiTurboController.setPlaybackTurboActive(context, false)
            }
        }
    }

    LaunchedEffect(uiState.isMuted, exoPlayer) {
        if (exoPlayer != null && isActivePage) {
            runCatching { exoPlayer.volume = if (uiState.isMuted) 0f else 1f }
        }
    }

    val effectiveSpeed = if (isHolding2x) 2.0f else uiState.playbackSpeed
    LaunchedEffect(effectiveSpeed, exoPlayer) {
        if (exoPlayer != null && isActivePage) {
            runCatching { exoPlayer.playbackParameters = PlaybackParameters(effectiveSpeed) }
        }
    }

    LaunchedEffect(uiState.sleepTimerTriggeredCount) {
        if (uiState.sleepTimerTriggeredCount > 0 && isActivePage) {
            isPlaying = false
            runCatching { exoPlayer?.pause() }
        }
    }

    // Isolated 2Hz timeline polling writing ONLY to PlaybackTimelineState (zero DramaPlayerPage recomposition)
    LaunchedEffect(isActivePage, video.id, epNum, exoPlayer) {
        var lastPersistedSec = -1
        while (isActivePage && exoPlayer != null) {
            delay(if (isPlaying) 500L else 700L)
            val playerDuration = runCatching { (exoPlayer.duration.coerceAtLeast(0L)) / 1000L }.getOrDefault(0L)
            val playerPos = runCatching { (exoPlayer.currentPosition.coerceAtLeast(0L)) / 1000L }.getOrDefault(0L)
            val playerBuf = runCatching { (exoPlayer.bufferedPosition.coerceAtLeast(0L)) / 1000L }.getOrDefault(0L)
            if (playerDuration > 0L) {
                val durInt = playerDuration.toInt()
                val posInt = playerPos.toInt().coerceIn(0, durInt)
                val bufInt = playerBuf.toInt().coerceIn(0, durInt)
                if (durInt != timelineState.durationSec) timelineState.durationSec = durInt
                if (bufInt != timelineState.bufferedSec) timelineState.bufferedSec = bufInt
                if (!timelineState.isScrubbing && posInt != timelineState.positionSec) {
                    timelineState.positionSec = posInt
                }
                if (isPlaying && posInt != lastPersistedSec) {
                    lastPersistedSec = posInt
                    viewModel.onPlaybackProgress(video, epNum, posInt, durInt)
                }
            }
        }
    }

    val latestVideoForSave by rememberUpdatedState(video)
    val latestEpForSave by rememberUpdatedState(epNum)
    DisposableEffect(video.id, epNum, isActivePage) {
        onDispose {
            if (isActivePage && timelineState.durationSec > 0 && timelineState.positionSec > 1) {
                viewModel.recordWatchProgress(
                    latestVideoForSave,
                    latestEpForSave,
                    timelineState.positionSec,
                    timelineState.durationSec
                )
            }
        }
    }

    LaunchedEffect(showDoubleTapHeart) {
        if (showDoubleTapHeart) {
            delay(750)
            showDoubleTapHeart = false
        }
    }

    LaunchedEffect(seekStepFeedback) {
        if (seekStepFeedback != null) {
            delay(650)
            seekStepFeedback = null
        }
    }

    LaunchedEffect(brightnessHudValue) {
        if (brightnessHudValue != null) {
            delay(900)
            brightnessHudValue = null
        }
    }

    val seekBySeconds: (Int, Int) -> Unit = { delta, side ->
        val dur = timelineState.durationSec
        if (dur > 0 && exoPlayer != null) {
            val target = (timelineState.positionSec + delta).coerceIn(0, dur)
            timelineState.positionSec = target
            runCatching { exoPlayer.seekTo(target * 1000L) }
            seekStepSide = side
            seekStepFeedback = if (delta > 0) "+${delta}s" else "${delta}s"
        }
    }

    val latestLocked by rememberUpdatedState(uiState.playbackLocked)
    val latestCleanView by rememberUpdatedState(cleanViewMode)
    val latestOnExitCleanView by rememberUpdatedState(onExitCleanView)
    val latestVideoId by rememberUpdatedState(video.id)
    val latestStreamExhausted by rememberUpdatedState(streamExhausted)
    val latestIsPlaying by rememberUpdatedState(isPlaying)
    val latestSeekBySeconds by rememberUpdatedState(seekBySeconds)

    val overlayPillBg = Color(0x6B090D16)
    val overlayPillBorder = Color.White.copy(alpha = 0.18f)
    val overlayFg = Color.White
    val overlaySubFg = Color.White.copy(alpha = 0.80f)
    val cinemaShadow = Shadow(color = Color(0xB3000000), offset = Offset(0f, 1.5f), blurRadius = 5f)

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color(0xFF05070B))
            .pointerInput(Unit) {
                awaitEachGesture {
                    val firstDown = awaitFirstDown(requireUnconsumed = true)
                    if (latestLocked) return@awaitEachGesture

                    val firstUp = withTimeoutOrNull(360L) {
                        waitForUpOrCancellation()
                    }
                    if (firstUp == null) {
                        // Either pointer dragged (VerticalPager took over) or user is holding for 2.0x speed
                        val pointerStillDown = currentEvent.changes.any { it.id == firstDown.id && it.pressed }
                        val pointerConsumed = currentEvent.changes.any { it.id == firstDown.id && it.isConsumed }
                        if (pointerStillDown && !pointerConsumed && !latestLocked) {
                            isHolding2x = true
                            try {
                                do {
                                    val ev = awaitPointerEvent()
                                    val change = ev.changes.firstOrNull { it.id == firstDown.id }
                                } while (change != null && change.pressed && !change.isConsumed)
                            } finally {
                                isHolding2x = false
                            }
                        }
                        return@awaitEachGesture
                    }

                    // Snappy 175ms double-tap detection (nearly 2x faster response than Android's 300ms default)
                    val secondDown = withTimeoutOrNull(175L) {
                        awaitFirstDown(requireUnconsumed = true)
                    }
                    if (secondDown == null) {
                        if (!latestLocked) {
                            if (latestCleanView) {
                                // Single tap while in Clean View restores the player controls without interrupting the scene
                                latestOnExitCleanView()
                            } else if (latestStreamExhausted) {
                                streamExhausted = false
                                lastPreparedUrl = null
                                fallbackIndex = 0
                                isPlaying = true
                                viewModel.ensureVideoDetailLoaded(video.id, epNum, forceRefreshPlay = true)
                            } else {
                                isPlaying = !latestIsPlaying
                            }
                        }
                    } else {
                        val secondUp = withTimeoutOrNull(220L) {
                            waitForUpOrCancellation()
                        }
                        if (secondUp != null && !latestLocked) {
                            val widthPx = size.width.toFloat().coerceAtLeast(1f)
                            val frac = secondUp.position.x / widthPx
                            when {
                                frac < 0.30f -> latestSeekBySeconds(-10, -1)
                                frac > 0.70f -> latestSeekBySeconds(10, 1)
                                else -> {
                                    viewModel.ensureLiked(latestVideoId)
                                    showDoubleTapHeart = true
                                }
                            }
                        }
                    }
                }
            }
    ) {
        // TextureView + AspectRatioFrameLayout eliminates SurfaceView Z-order hole-punch flicker inside VerticalPager
        if (!isInPreviewOrRobolectric && exoPlayer != null && isActivePage) {
            val targetResizeMode = if (fitVideoToScreen) {
                AspectRatioFrameLayout.RESIZE_MODE_FIT
            } else {
                AspectRatioFrameLayout.RESIZE_MODE_ZOOM
            }
            AndroidView(
                factory = { ctx ->
                    val textureView = TextureView(ctx).apply {
                        isOpaque = false
                        isClickable = false
                        isFocusable = false
                        layoutParams = FrameLayout.LayoutParams(
                            ViewGroup.LayoutParams.MATCH_PARENT,
                            ViewGroup.LayoutParams.MATCH_PARENT
                        )
                    }
                    AspectRatioFrameLayout(ctx).apply {
                        isClickable = false
                        isFocusable = false
                        isFocusableInTouchMode = false
                        setOnTouchListener { _, _ -> false }
                        setAspectRatio(videoAspectRatio)
                        setResizeMode(targetResizeMode)
                        addView(textureView)
                        layoutParams = FrameLayout.LayoutParams(
                            ViewGroup.LayoutParams.MATCH_PARENT,
                            ViewGroup.LayoutParams.MATCH_PARENT
                        )
                        tag = textureView
                        textureView.tag = exoPlayer
                        exoPlayer.setVideoTextureView(textureView)
                    }
                },
                update = { aspectLayout ->
                    val textureView = aspectLayout.tag as? TextureView
                    if (textureView != null && textureView.tag !== exoPlayer) {
                        textureView.tag = exoPlayer
                        exoPlayer.setVideoTextureView(textureView)
                    }
                    aspectLayout.setAspectRatio(videoAspectRatio)
                    aspectLayout.setResizeMode(targetResizeMode)
                    val shouldKeepScreenOn = isActivePage && isPlaying
                    if (aspectLayout.keepScreenOn != shouldKeepScreenOn) {
                        aspectLayout.keepScreenOn = shouldKeepScreenOn
                    }
                },
                onRelease = { aspectLayout ->
                    val textureView = aspectLayout.tag as? TextureView
                    if (textureView != null && textureView.tag === exoPlayer) {
                        runCatching { exoPlayer.clearVideoTextureView(textureView) }
                        textureView.tag = null
                    }
                    aspectLayout.keepScreenOn = false
                },
                modifier = Modifier.fillMaxSize()
            )
        }

        // Poster backdrop dismissed once first video frame renders (placeholder overlay suppressed so center spinner never collides)
        if (!firstFrameRendered || !isActivePage) {
            DecryptingCoverImage(
                coverUrl = video.cover,
                title = video.title,
                seedId = video.id,
                showPlaceholderOverlay = false,
                modifier = Modifier.fillMaxSize()
            )
        }

        // Always apply smooth top/bottom cinema gradient scrims on full-screen video so white typography & icons read cleanly over bright or dark frames
        if (!cleanViewMode && !uiState.playbackLocked) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(126.dp)
                    .align(Alignment.TopCenter)
                    .background(
                        Brush.verticalGradient(
                            listOf(
                                Color.Black.copy(alpha = 0.45f),
                                Color.Transparent
                            )
                        )
                    )
            )
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(220.dp)
                    .align(Alignment.BottomCenter)
                    .background(
                        Brush.verticalGradient(
                            listOf(
                                Color.Transparent,
                                Color.Black.copy(alpha = 0.42f),
                                Color.Black.copy(alpha = 0.78f)
                            )
                        )
                    )
            )
        }

        // Narrow Left-Edge Brightness Gesture Strip (26.dp edge zone so center VerticalPager swipes stay instant)
        if (!uiState.playbackLocked && activity != null) {
            val readEffectiveBrightness: () -> Float = {
                val winAttr = activity.window?.attributes?.screenBrightness ?: -1f
                if (winAttr >= 0f) {
                    winAttr.coerceIn(0.05f, 1.0f)
                } else {
                    runCatching {
                        (Settings.System.getInt(context.contentResolver, Settings.System.SCREEN_BRIGHTNESS, 128) / 255f)
                            .coerceIn(0.05f, 1.0f)
                    }.getOrDefault(0.5f)
                }
            }
            Box(
                modifier = Modifier
                    .align(Alignment.CenterStart)
                    .width(26.dp)
                    .height(200.dp)
                    .pointerInput(activity) {
                        awaitEachGesture {
                            val down = awaitFirstDown(requireUnconsumed = true)
                            val drag = awaitVerticalTouchSlopOrCancellation(down.id) { change, overSlop ->
                                change.consume()
                                val win = activity.window ?: return@awaitVerticalTouchSlopOrCancellation
                                val lp = win.attributes
                                val current = readEffectiveBrightness()
                                val updated = (current - overSlop / 480f).coerceIn(0.05f, 1.0f)
                                lp.screenBrightness = updated
                                win.attributes = lp
                                brightnessHudValue = updated
                            }
                            if (drag != null) {
                                var pointerId = drag.id
                                while (true) {
                                    val event = awaitPointerEvent()
                                    val change = event.changes.firstOrNull { it.id == pointerId } ?: break
                                    if (!change.pressed) break
                                    val dy = change.positionChange().y
                                    if (dy != 0f) {
                                        change.consume()
                                        val win = activity.window ?: break
                                        val lp = win.attributes
                                        val current = readEffectiveBrightness()
                                        val updated = (current - dy / 480f).coerceIn(0.05f, 1.0f)
                                        lp.screenBrightness = updated
                                        win.attributes = lp
                                        brightnessHudValue = updated
                                    }
                                    pointerId = change.id
                                }
                            }
                        }
                    }
            )
        }

        // Floating Brightness HUD Pill
        AnimatedVisibility(
            visible = brightnessHudValue != null,
            enter = fadeIn(),
            exit = fadeOut(),
            modifier = Modifier
                .align(Alignment.TopCenter)
                .statusBarsPadding()
                .padding(top = 64.dp)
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
                    tint = auraColors.accent,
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

        // 2.0x Hold-to-Speed Pill
        AnimatedVisibility(
            visible = isHolding2x,
            enter = fadeIn() + scaleIn(initialScale = 0.92f),
            exit = fadeOut() + scaleOut(targetScale = 0.92f),
            modifier = Modifier
                .align(Alignment.TopCenter)
                .statusBarsPadding()
                .padding(top = 56.dp)
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(5.dp),
                modifier = Modifier
                    .clip(RoundedCornerShape(50))
                    .background(overlayPillBg)
                    .border(0.8.dp, auraColors.accent.copy(alpha = 0.7f), RoundedCornerShape(50))
                    .padding(horizontal = 14.dp, vertical = 6.dp)
            ) {
                Icon(
                    imageVector = Icons.Default.FastForward,
                    contentDescription = null,
                    tint = auraColors.accent,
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

        // Animated Double-Tap / Quick Seek Feedback Badge (Left / Center / Right)
        val seekAlignment = when (seekStepSide) {
            -1 -> Alignment.CenterStart
            1 -> Alignment.CenterEnd
            else -> Alignment.Center
        }
        AnimatedVisibility(
            visible = seekStepFeedback != null,
            enter = fadeIn() + scaleIn(initialScale = 0.88f),
            exit = fadeOut() + scaleOut(targetScale = 0.88f),
            modifier = Modifier
                .align(seekAlignment)
                .padding(horizontal = 36.dp)
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(5.dp),
                modifier = Modifier
                    .clip(RoundedCornerShape(50))
                    .background(overlayPillBg)
                    .border(0.8.dp, overlayPillBorder, RoundedCornerShape(50))
                    .padding(horizontal = 16.dp, vertical = 9.dp)
            ) {
                Icon(
                    imageVector = if (seekStepSide < 0) Icons.Default.Replay10 else Icons.Default.Forward10,
                    contentDescription = null,
                    tint = overlayFg,
                    modifier = Modifier.size(18.dp)
                )
                Text(
                    text = seekStepFeedback.orEmpty(),
                    fontFamily = JetBrainsMono,
                    fontSize = 13.sp,
                    fontWeight = FontWeight.Bold,
                    color = overlayFg
                )
            }
        }

        // Center Stream Retry, Sleek Buffering Ring, or Frosted Transport Cluster (when paused)
        if (streamExhausted || offlineEpisodeMissing || (activeStreamUrl.isNullOrBlank() && !playError.isNullOrBlank())) {
            val isOfflineNow = offlineEpisodeMissing || !viewModel.isNetworkAvailable()
            val fallbackOfflineEp = nextOfflineEp ?: offlineEpsForVideo.firstOrNull { it != epNum }
            Column(
                modifier = Modifier
                    .align(Alignment.Center)
                    .widthIn(max = 290.dp)
                    .clip(RoundedCornerShape(22.dp))
                    .background(overlayPillBg)
                    .border(0.9.dp, overlayPillBorder, RoundedCornerShape(22.dp))
                    .then(
                        if (!offlineEpisodeMissing) {
                            Modifier.clickable {
                                streamExhausted = false
                                autoRefreshedToken = false
                                autoPlayerRetryCount = 0
                                pendingAutoPlayerRetry = false
                                lastPreparedUrl = null
                                fallbackIndex = 0
                                isBuffering = true
                                isPlaying = true
                                viewModel.ensureVideoDetailLoaded(video.id, epNum, forceRefreshPlay = true)
                            }
                        } else {
                            Modifier
                        }
                    )
                    .padding(horizontal = 22.dp, vertical = 18.dp),
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                Box(
                    modifier = Modifier
                        .size(44.dp)
                        .clip(CircleShape)
                        .background(auraColors.accentSoft),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        imageVector = when {
                            offlineEpisodeMissing -> Icons.Default.FolderOff
                            isOfflineNow -> Icons.Default.WifiOff
                            else -> Icons.Default.Refresh
                        },
                        contentDescription = if (offlineEpisodeMissing) "Offline episode unavailable" else "Retry stream",
                        tint = auraColors.accent,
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
                if (fallbackOfflineEp != null || uiState.offlineEpisodes.isNotEmpty() || offlineEpisodeMissing) {
                    Spacer(modifier = Modifier.height(12.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        if (fallbackOfflineEp != null) {
                            Box(
                                modifier = Modifier
                                    .heightIn(min = 38.dp)
                                    .clip(RoundedCornerShape(50))
                                    .background(auraColors.accent)
                                    .clickable {
                                        streamExhausted = false
                                        viewModel.selectEpisode(video, fallbackOfflineEp)
                                    }
                                    .padding(horizontal = 14.dp, vertical = 8.dp)
                                    .testTag("player_fallback_offline_ep_button"),
                                contentAlignment = Alignment.Center
                            ) {
                                Text(
                                    text = "Play Ep $fallbackOfflineEp",
                                    style = MaterialTheme.typography.labelMedium,
                                    fontWeight = FontWeight.Bold,
                                    color = Color.White
                                )
                            }
                        }
                        if (uiState.offlineEpisodes.isNotEmpty() || offlineEpisodeMissing) {
                            Box(
                                modifier = Modifier
                                    .heightIn(min = 38.dp)
                                    .clip(RoundedCornerShape(50))
                                    .background(Color.White.copy(alpha = 0.14f))
                                    .border(0.75.dp, overlayPillBorder, RoundedCornerShape(50))
                                    .clickable { viewModel.pushSubScreen(SubScreen.Downloads(0)) }
                                    .padding(horizontal = 14.dp, vertical = 8.dp)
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
        } else if (showBufferingSpinner && isBuffering && isPlaying) {
            Box(
                modifier = Modifier
                    .align(Alignment.Center)
                    .size(58.dp)
                    .clip(CircleShape)
                    .background(overlayPillBg)
                    .border(0.8.dp, overlayPillBorder, CircleShape),
                contentAlignment = Alignment.Center
            ) {
                CircularProgressIndicator(
                    color = auraColors.accent,
                    trackColor = auraColors.accent.copy(alpha = 0.18f),
                    strokeWidth = 2.6.dp,
                    modifier = Modifier.size(26.dp)
                )
            }
        } else if (!isPlaying && !uiState.playbackLocked && !cleanViewMode) {
            PausedTransportOverlay(
                timelineState = timelineState,
                onSeekDelta = { delta -> seekBySeconds(delta, if (delta < 0) -1 else 1) },
                onResume = { isPlaying = true },
                modifier = Modifier.align(Alignment.Center)
            )
        }

        AnimatedVisibility(
            visible = showDoubleTapHeart,
            enter = fadeIn() + scaleIn(initialScale = 0.65f, animationSpec = spring(dampingRatio = 0.55f)),
            exit = fadeOut() + scaleOut(targetScale = 1.2f),
            modifier = Modifier.align(Alignment.Center)
        ) {
            Icon(
                imageVector = Icons.Default.Favorite,
                contentDescription = "Liked",
                tint = Color(0xFFFF4D5A),
                modifier = Modifier.size(88.dp)
            )
        }

        if (!uiState.playbackLocked && !cleanViewMode) {
            // Compact Right-Side Action Rail (Star, Comments, Save Offline, More) — Share removed to save space
            val isFav = uiState.favs.contains(video.id)
            val isOfflineSaved = verifiedOfflineUrl != null
            val activeEpisodeDownload = uiState.activeDownloads[playKey]
            val commentList = uiState.commentsByVideo[video.id]
            val baseCollect = maxOf(video.collectCount, detail?.collectCount ?: 0)
            val baseLikes = maxOf(video.likeCount, detail?.likeCount ?: 0)
            val favCountVal = baseCollect + baseLikes + if (isFav) 1 else 0
            val commentCountVal = maxOf(commentList?.size ?: 0, detail?.commentCount ?: 0, video.commentCount)

            Column(
                modifier = Modifier
                    .align(Alignment.BottomEnd)
                    .navigationBarsPadding()
                    .padding(end = 12.dp, bottom = 162.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                CleanRailAction(
                    icon = if (isFav) Icons.Default.Star else Icons.Outlined.StarBorder,
                    label = if (favCountVal > 0) formatCount(favCountVal) else if (isFav) "Saved" else "Fav",
                    tint = if (isFav) Color(0xFFFBBF24) else overlayFg,
                    activeHighlight = isFav,
                    testTag = "rail_save_button",
                    onClick = { viewModel.toggleFavorite(video) }
                )

                CleanRailAction(
                    icon = Icons.AutoMirrored.Filled.Comment,
                    label = if (commentCountVal > 0) formatCount(commentCountVal) else "Comment",
                    tint = overlayFg,
                    testTag = "rail_comments_button",
                    onClick = onOpenComments
                )

                val isDownloadFailed = !isOfflineSaved && activeEpisodeDownload?.failedReason != null
                val dlIcon = when {
                    isOfflineSaved -> Icons.Default.DownloadDone
                    isDownloadFailed -> Icons.Default.Refresh
                    activeEpisodeDownload?.paused == true || (activeEpisodeDownload != null && uiState.isDownloadQueuePaused) -> Icons.Default.PauseCircle
                    activeEpisodeDownload != null -> Icons.Default.Downloading
                    else -> Icons.Default.Download
                }
                val dlLabel = when {
                    isOfflineSaved -> "Saved"
                    isDownloadFailed -> "Retry"
                    activeEpisodeDownload != null && (activeEpisodeDownload.paused || uiState.isDownloadQueuePaused) -> "Paused"
                    activeEpisodeDownload != null -> "${activeEpisodeDownload.progressPercent}%"
                    else -> "Download"
                }
                val dlTint = when {
                    isOfflineSaved -> Color(0xFF34D399)
                    isDownloadFailed -> auraColors.danger
                    activeEpisodeDownload != null && (activeEpisodeDownload.paused || uiState.isDownloadQueuePaused) -> auraColors.warning
                    activeEpisodeDownload != null -> auraColors.accent
                    else -> overlayFg
                }
                CleanRailAction(
                    icon = dlIcon,
                    label = dlLabel,
                    tint = dlTint,
                    activeHighlight = isOfflineSaved || activeEpisodeDownload != null,
                    testTag = "rail_download_button",
                    onClick = {
                        if (isDownloadFailed) {
                            viewModel.retryDownload(playKey)
                        } else {
                            onOpenDownload()
                        }
                    }
                )

                CleanRailAction(
                    icon = Icons.Default.Tune,
                    label = "More",
                    tint = overlayFg,
                    testTag = "top_more_button",
                    onClick = onOpenMore
                )
            }

            // Bottom Editorial Metadata Stack + Isolated Precision Scrubber above Floating Dock
            Column(
                modifier = Modifier
                    .align(Alignment.BottomStart)
                    .fillMaxWidth()
                    .navigationBarsPadding()
                    .padding(start = 14.dp, end = 14.dp, bottom = 96.dp)
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(end = 68.dp)
                ) {
                    // Clean editorial Creator handle (and OFFLINE badge only when playing downloaded file)
                    val resolvedAuthor = remember(video.author, detail?.author) {
                        val base = detail?.author?.takeIf { it.name.isNotBlank() } ?: video.author
                        base.copy(name = base.name.trim().ifBlank { "AuraStream Studio" })
                    }
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier.padding(bottom = 3.dp)
                    ) {
                        Text(
                            text = "@${resolvedAuthor.name}",
                            style = TextStyle(
                                fontSize = 12.sp,
                                fontWeight = FontWeight.SemiBold,
                                color = overlayFg.copy(alpha = 0.88f),
                                shadow = cinemaShadow
                            ),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier
                                .clickable {
                                    val resolvedId = viewModel.resolveAuthorId(resolvedAuthor)
                                    viewModel.pushSubScreen(
                                        SubScreen.CreatorProfile(resolvedAuthor.copy(id = resolvedId))
                                    )
                                }
                                .testTag("player_creator_pill")
                        )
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

                    // Clean Cinema Title + Optional Tappable Synopsis directly over bottom gradient scrim
                    Column(modifier = Modifier.fillMaxWidth()) {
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
                            modifier = Modifier.clickable(enabled = videoDescription.isNotBlank()) {
                                descExpanded = !descExpanded
                            }
                        )

                        if (videoDescription.isNotBlank() && descExpanded) {
                            Spacer(modifier = Modifier.height(3.dp))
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
                                modifier = Modifier.clickable { descExpanded = false }
                            )
                        }
                    }

                    Spacer(modifier = Modifier.height(9.dp))

                    // Clean, Focused Action Row: Episodes · 1-Ep Stop Toggle (Home) · Next Ep / Next Drama
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(7.dp),
                        modifier = Modifier.horizontalScroll(rememberScrollState())
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier
                                .clip(RoundedCornerShape(50))
                                .background(overlayPillBg)
                                .border(0.75.dp, overlayPillBorder, RoundedCornerShape(50))
                                .clickable { onOpenEpisodes() }
                                .padding(horizontal = 11.dp, vertical = 6.dp)
                                .testTag("open_episodes_bar")
                        ) {
                            Icon(
                                imageVector = Icons.AutoMirrored.Filled.FormatListBulleted,
                                contentDescription = null,
                                tint = overlayFg,
                                modifier = Modifier.size(13.5.dp)
                            )
                            Spacer(modifier = Modifier.width(5.dp))
                            Text(
                                text = "Episodes · $epNum / $totalEpisodes",
                                style = MaterialTheme.typography.labelLarge,
                                fontSize = 11.5.sp,
                                fontWeight = FontWeight.SemiBold,
                                color = overlayFg
                            )
                            Spacer(modifier = Modifier.width(2.dp))
                            Icon(
                                imageVector = Icons.Default.ChevronRight,
                                contentDescription = "Episodes",
                                tint = overlaySubFg,
                                modifier = Modifier.size(14.dp)
                            )
                        }

                        if (!isContextFeed) {
                            val oneEpActive = uiState.stopAfterOneEp
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(4.dp),
                                modifier = Modifier
                                    .clip(RoundedCornerShape(50))
                                    .background(if (oneEpActive) auraColors.accent.copy(alpha = 0.90f) else overlayPillBg)
                                    .border(
                                        0.75.dp,
                                        if (oneEpActive) auraColors.accent else overlayPillBorder,
                                        RoundedCornerShape(50)
                                    )
                                    .clickable { viewModel.toggleStopAfterOneEp() }
                                    .padding(horizontal = 10.dp, vertical = 6.dp)
                                    .testTag("stop_one_ep_toggle_button")
                            ) {
                                Icon(
                                    imageVector = if (oneEpActive) Icons.Default.StopCircle else Icons.Default.Stop,
                                    contentDescription = if (oneEpActive) "1-Episode Stop enabled" else "Enable 1-Episode Stop",
                                    tint = Color.White,
                                    modifier = Modifier.size(14.dp)
                                )
                                Text(
                                    text = if (oneEpActive) "1 EP · Stop" else "1 EP",
                                    style = MaterialTheme.typography.labelLarge,
                                    fontSize = 11.sp,
                                    fontWeight = FontWeight.Bold,
                                    color = Color.White
                                )
                            }
                        }

                        val nextPillEp = if (isOfflineOnlyFeed) {
                            nextOfflineEp
                        } else {
                            when {
                                viewModel.isNetworkAvailable() && epNum < totalEpisodes -> epNum + 1
                                nextOfflineEp != null -> nextOfflineEp
                                else -> null
                            }
                        }
                        if (uiState.stopAfterOneEp && !isContextFeed && onAdvanceToNextSeries != null) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                modifier = Modifier
                                    .clip(RoundedCornerShape(50))
                                    .background(overlayPillBg)
                                    .border(0.75.dp, overlayPillBorder, RoundedCornerShape(50))
                                    .clickable { onAdvanceToNextSeries() }
                                    .padding(horizontal = 10.dp, vertical = 6.dp)
                                    .testTag("next_series_pill")
                            ) {
                                Text(
                                    text = "Next Drama",
                                    style = MaterialTheme.typography.labelLarge,
                                    fontSize = 11.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    color = overlayFg
                                )
                                Spacer(modifier = Modifier.width(2.dp))
                                Icon(
                                    imageVector = Icons.Default.SkipNext,
                                    contentDescription = "Next drama",
                                    tint = overlayFg,
                                    modifier = Modifier.size(14.dp)
                                )
                            }
                        } else if (nextPillEp != null) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                modifier = Modifier
                                    .clip(RoundedCornerShape(50))
                                    .background(auraColors.accent.copy(alpha = 0.88f))
                                    .clickable {
                                        if (isOfflineOnlyFeed && onAdvanceToNextSeries != null) {
                                            onAdvanceToNextSeries()
                                        } else {
                                            viewModel.selectEpisode(video, nextPillEp)
                                        }
                                    }
                                    .padding(horizontal = 10.dp, vertical = 6.dp)
                                    .testTag("next_episode_pill")
                            ) {
                                Text(
                                    text = if (nextPillEp == epNum + 1) "Next Ep" else "Next Ep $nextPillEp",
                                    style = MaterialTheme.typography.labelLarge,
                                    fontSize = 11.sp,
                                    fontWeight = FontWeight.Bold,
                                    color = Color.White
                                )
                                Spacer(modifier = Modifier.width(2.dp))
                                Icon(
                                    imageVector = Icons.Default.SkipNext,
                                    contentDescription = "Next episode",
                                    tint = Color.White,
                                    modifier = Modifier.size(14.dp)
                                )
                            }
                        }
                    }
                }

                Spacer(modifier = Modifier.height(8.dp))

                PlayerTimelineOverlay(
                    timelineState = timelineState,
                    isBuffering = isBuffering,
                    accentColor = auraColors.accent,
                    onSeekTo = { targetSec ->
                        runCatching { exoPlayer?.seekTo(targetSec * 1000L) }
                    }
                )
            }
        }
    }
}

@Composable
private fun PausedTransportOverlay(
    timelineState: PlaybackTimelineState,
    onSeekDelta: (Int) -> Unit,
    onResume: () -> Unit,
    modifier: Modifier = Modifier
) {
    val btnBg = Color(0x6B090C12)
    val centerBg = Color(0x7D090C12)
    val btnBorder = Color.White.copy(alpha = 0.24f)
    val btnFg = Color.White
    val hasDuration = timelineState.durationSec > 0
    Row(
        modifier = modifier,
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(22.dp)
    ) {
        if (hasDuration) {
            Box(
                modifier = Modifier
                    .size(48.dp)
                    .clip(CircleShape)
                    .background(btnBg)
                    .border(0.8.dp, btnBorder, CircleShape)
                    .clickable { onSeekDelta(-10) }
                    .testTag("player_rewind_10_button"),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    imageVector = Icons.Default.Replay10,
                    contentDescription = "Rewind 10 seconds",
                    tint = btnFg,
                    modifier = Modifier.size(24.dp)
                )
            }
        }

        Box(
            modifier = Modifier
                .size(68.dp)
                .clip(CircleShape)
                .background(centerBg)
                .border(1.2.dp, btnBorder, CircleShape)
                .clickable(onClick = onResume)
                .testTag("player_center_play_button"),
            contentAlignment = Alignment.Center
        ) {
            Icon(
                imageVector = Icons.Default.PlayArrow,
                contentDescription = "Play video",
                tint = btnFg,
                modifier = Modifier.size(38.dp)
            )
        }

        if (hasDuration) {
            Box(
                modifier = Modifier
                    .size(48.dp)
                    .clip(CircleShape)
                    .background(btnBg)
                    .border(0.8.dp, btnBorder, CircleShape)
                    .clickable { onSeekDelta(10) }
                    .testTag("player_forward_10_button"),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    imageVector = Icons.Default.Forward10,
                    contentDescription = "Forward 10 seconds",
                    tint = btnFg,
                    modifier = Modifier.size(24.dp)
                )
            }
        }
    }
}

@Composable
private fun PlayerTimelineOverlay(
    timelineState: PlaybackTimelineState,
    isBuffering: Boolean,
    accentColor: Color,
    onSeekTo: (Int) -> Unit
) {
    val durationSec = timelineState.durationSec
    val isScrubbing = timelineState.isScrubbing
    val shownPosSec = if (isScrubbing) timelineState.scrubPreviewSec else timelineState.positionSec
    val pillBg = Color(0xC00A0D14)
    val pillBorder = Color.White.copy(alpha = 0.22f)
    val timePrimaryFg = Color.White.copy(alpha = 0.90f)
    val timeMutedFg = Color.White.copy(alpha = 0.68f)
    val timeShadow = Shadow(color = Color(0xAA000000), offset = Offset(0f, 1f), blurRadius = 4f)

    Column(modifier = Modifier.fillMaxWidth()) {
        // Floating Scrub Preview Pill (appears cleanly above track only while scrubbing)
        AnimatedVisibility(
            visible = isScrubbing && durationSec > 0,
            enter = fadeIn(),
            exit = fadeOut(),
            modifier = Modifier.align(Alignment.CenterHorizontally)
        ) {
            Box(
                modifier = Modifier
                    .padding(bottom = 6.dp)
                    .clip(RoundedCornerShape(50))
                    .background(pillBg)
                    .border(0.8.dp, pillBorder, RoundedCornerShape(50))
                    .padding(horizontal = 12.dp, vertical = 4.dp)
            ) {
                Text(
                    text = "${formatDurationSec(timelineState.scrubPreviewSec)} / ${formatDurationSec(durationSec)}",
                    fontFamily = JetBrainsMono,
                    fontSize = 11.5.sp,
                    fontWeight = FontWeight.Bold,
                    color = Color.White
                )
            }
        }

        // Precision Custom Scrubber + Clean Shadowed Timecodes directly over bottom scrim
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
                    isBuffering -> "Loading..."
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

        CinemaVideoScrubber(
            positionSec = shownPosSec,
            bufferedSec = timelineState.bufferedSec,
            durationSec = durationSec,
            isScrubbing = isScrubbing,
            accentColor = accentColor,
            isDark = true,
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
                onSeekTo(targetSec)
            },
            modifier = Modifier
                .fillMaxWidth()
                .testTag("player_seek_slider")
        )
    }
}

@Composable
private fun CinemaVideoScrubber(
    positionSec: Int,
    bufferedSec: Int,
    durationSec: Int,
    isScrubbing: Boolean,
    accentColor: Color,
    isDark: Boolean = true,
    onScrubStart: (Int) -> Unit,
    onScrubChange: (Int) -> Unit,
    onScrubEnd: (Int) -> Unit,
    modifier: Modifier = Modifier
) {
    var boxSize by remember { mutableStateOf(IntSize.Zero) }
    val enabled = durationSec > 0
    val safeDuration = durationSec.coerceAtLeast(1)
    val progress = (positionSec.toFloat() / safeDuration.toFloat()).coerceIn(0f, 1f)
    val buffered = (bufferedSec.toFloat() / safeDuration.toFloat()).coerceIn(progress, 1f)

    val trackHeight by animateDpAsState(
        targetValue = if (isScrubbing) 5.5.dp else 3.dp,
        animationSpec = spring(stiffness = 500f),
        label = "scrubber_track_height"
    )
    val thumbRadius by animateDpAsState(
        targetValue = if (isScrubbing) 7.5.dp else 4.5.dp,
        animationSpec = spring(stiffness = 500f),
        label = "scrubber_thumb_radius"
    )

    var latestDragSec by remember { mutableIntStateOf(positionSec) }

    val latestEnabled by rememberUpdatedState(enabled)
    val latestDuration by rememberUpdatedState(safeDuration)
    val latestOnScrubStart by rememberUpdatedState(onScrubStart)
    val latestOnScrubChange by rememberUpdatedState(onScrubChange)
    val latestOnScrubEnd by rememberUpdatedState(onScrubEnd)

    val inactiveTrackColor = if (isDark) {
        Color.White.copy(alpha = if (enabled) 0.22f else 0.14f)
    } else {
        Color.White.copy(alpha = if (enabled) 0.65f else 0.40f)
    }
    val bufferedTrackColor = if (isDark) {
        Color.White.copy(alpha = 0.36f)
    } else {
        Color.White.copy(alpha = 0.85f)
    }
    val activeBrushColors = if (isDark) {
        listOf(Color.White, accentColor.copy(alpha = 0.95f), Color.White)
    } else {
        listOf(accentColor, accentColor.copy(alpha = 0.88f), accentColor)
    }
    val thumbColor = if (isDark) Color.White else accentColor

    Box(
        modifier = modifier
            .height(30.dp)
            .onSizeChanged { boxSize = it }
            .pointerInput(Unit) {
                awaitEachGesture {
                    val down = awaitFirstDown(requireUnconsumed = false)
                    val widthPx = size.width.toFloat()
                    if (!latestEnabled || widthPx <= 0f) return@awaitEachGesture

                    down.consume()
                    var currentSec = ((down.position.x / widthPx).coerceIn(0f, 1f) * latestDuration)
                        .toInt()
                        .coerceIn(0, latestDuration)
                    latestDragSec = currentSec
                    latestOnScrubStart(currentSec)

                    while (true) {
                        val event = awaitPointerEvent()
                        val change = event.changes.firstOrNull { it.id == down.id } ?: break
                        if (change.changedToUpIgnoreConsumed() || !change.pressed) {
                            change.consume()
                            break
                        }
                        change.consume()
                        val nextSec = ((change.position.x / widthPx).coerceIn(0f, 1f) * latestDuration)
                            .toInt()
                            .coerceIn(0, latestDuration)
                        if (nextSec != currentSec) {
                            currentSec = nextSec
                            latestDragSec = nextSec
                            latestOnScrubChange(nextSec)
                        }
                    }
                    latestOnScrubEnd(currentSec)
                }
            },
        contentAlignment = Alignment.Center
    ) {
        Canvas(modifier = Modifier.fillMaxSize()) {
            val trackPx = trackHeight.toPx()
            val radiusPx = trackPx / 2f
            val centerY = size.height / 2f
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
                    brush = Brush.horizontalGradient(activeBrushColors),
                    topLeft = Offset(0f, trackTop),
                    size = Size(activeWidth.coerceAtLeast(trackPx), trackPx),
                    cornerRadius = CornerRadius(radiusPx, radiusPx)
                )
            }

            if (enabled) {
                val thumbX = activeWidth.coerceIn(thumbRadius.toPx(), (trackWidth - thumbRadius.toPx()).coerceAtLeast(thumbRadius.toPx()))
                if (isScrubbing) {
                    drawCircle(
                        color = accentColor.copy(alpha = 0.28f),
                        radius = thumbRadius.toPx() * 1.85f,
                        center = Offset(thumbX, centerY)
                    )
                }
                drawCircle(
                    color = thumbColor,
                    radius = thumbRadius.toPx(),
                    center = Offset(thumbX, centerY)
                )
            }
        }
    }
}

@Composable
private fun CleanRailAction(
    icon: ImageVector,
    label: String,
    tint: Color,
    testTag: String,
    activeHighlight: Boolean = false,
    onClick: () -> Unit
) {
    val labelColor = Color.White.copy(alpha = 0.94f)
    val railShadow = Shadow(color = Color(0xB3000000), offset = Offset(0f, 1.5f), blurRadius = 5f)
    val circleBg = if (activeHighlight) Color(0x52090D16) else Color(0x36090D16)
    val circleBorder = if (activeHighlight) tint.copy(alpha = 0.60f) else Color.White.copy(alpha = 0.16f)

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
                .background(circleBg)
                .border(
                    width = 0.75.dp,
                    color = circleBorder,
                    shape = CircleShape
                ),
            contentAlignment = Alignment.Center
        ) {
            Icon(
                imageVector = icon,
                contentDescription = label,
                tint = tint,
                modifier = Modifier.size(22.dp)
            )
        }
        Spacer(modifier = Modifier.height(3.dp))
        Text(
            text = label,
            style = TextStyle(
                fontSize = 10.5.sp,
                fontWeight = FontWeight.SemiBold,
                color = labelColor,
                shadow = railShadow
            )
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun EpisodesBottomSheet(
    video: VideoCard,
    currentEp: Int,
    totalEpisodesOverride: Int = 0,
    detail: Detail?,
    offlineEpisodes: List<OfflineEpisode>,
    relatedVideos: List<VideoCard> = emptyList(),
    isLoadingRelated: Boolean = false,
    onSelectEpisode: (Int) -> Unit,
    onOpenRelatedVideo: (VideoCard, List<VideoCard>) -> Unit = { _, _ -> },
    onRetryRelated: () -> Unit = {},
    onOpenBatchDownload: () -> Unit,
    onOpenCreator: ((Author) -> Unit)? = null,
    onDismiss: () -> Unit
) {
    val auraColors = LocalAuraColors.current
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val total = maxOf(
        detail?.episodeCount ?: 0,
        detail?.totalEpisodes ?: 0,
        detail?.episodes?.size ?: 0,
        video.episodeCount,
        video.totalEpisodes,
        totalEpisodesOverride,
        currentEp,
        1
    )
    val chunkSize = 30
    val chunkCount = ((total - 1) / chunkSize) + 1
    var selectedChunk by remember(video.id, currentEp, chunkCount) {
        mutableIntStateOf(((currentEp - 1) / chunkSize).coerceIn(0, chunkCount - 1))
    }
    var activeTab by remember(video.id) { mutableIntStateOf(0) } // 0 = Episodes, 1 = Seasons & More
    val sheetCreator = remember(video.author, detail?.author) {
        val base = detail?.author?.takeIf { it.name.isNotBlank() } ?: video.author
        base.copy(name = base.name.trim().ifBlank { "AuraStream Studio" })
    }
    val epDurationByNum = remember(detail?.episodes) {
        detail?.episodes?.associate { it.epNum to it.duration }.orEmpty()
    }
    val downloadedEpSet = remember(offlineEpisodes, video.id) {
        offlineEpisodes.filter { it.videoId == video.id }.map { it.epNum }.toSet()
    }
    val baseSeriesTitle = remember(video.title) {
        extractSeasonBaseTitle(video.title)?.lowercase()
    }
    val siblingSeasons = remember(relatedVideos, baseSeriesTitle, video.id) {
        if (baseSeriesTitle.isNullOrBlank()) {
            emptyList()
        } else {
            relatedVideos.filter { candidate ->
                candidate.id != video.id &&
                    (candidate.title.lowercase().contains(baseSeriesTitle) ||
                        extractSeasonBaseTitle(candidate.title)?.lowercase() == baseSeriesTitle)
            }
        }
    }
    val siblingIds = remember(siblingSeasons) { siblingSeasons.map { it.id }.toSet() }
    val otherRelated = remember(relatedVideos, siblingIds) {
        relatedVideos.filterNot { siblingIds.contains(it.id) }
    }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = auraColors.surface1,
        contentColor = auraColors.textPrimary
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .padding(horizontal = 16.dp)
                .padding(bottom = 24.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = video.title,
                        style = MaterialTheme.typography.titleLarge,
                        fontWeight = FontWeight.Bold,
                        color = auraColors.textPrimary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Text(
                        text = buildString {
                            append(if (video.isFinished) "Completed · All $total Episodes" else "Updating · $total Episodes")
                            if (downloadedEpSet.isNotEmpty()) {
                                append(" · ${downloadedEpSet.size} offline")
                            }
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = auraColors.textMuted
                    )
                    if (onOpenCreator != null) {
                        Spacer(modifier = Modifier.height(4.dp))
                        Text(
                            text = "@${sheetCreator.name} · View Creator Profile",
                            style = MaterialTheme.typography.labelSmall,
                            fontWeight = FontWeight.SemiBold,
                            color = auraColors.accent,
                            modifier = Modifier
                                .clip(RoundedCornerShape(6.dp))
                                .clickable { onOpenCreator(sheetCreator) }
                                .padding(vertical = 2.dp)
                                .testTag("episodes_sheet_creator_link")
                        )
                    }
                }
                Spacer(modifier = Modifier.width(8.dp))
                FilledTonalButton(
                    onClick = onOpenBatchDownload,
                    modifier = Modifier.testTag("episodes_sheet_batch_download")
                ) {
                    Icon(
                        imageVector = Icons.Default.Download,
                        contentDescription = null,
                        modifier = Modifier.size(16.dp)
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                    Text("Download")
                }
            }

            Spacer(modifier = Modifier.height(12.dp))

            // Clean 2-Tab Switcher: Episodes | Seasons & Related
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(12.dp))
                    .background(auraColors.surface2)
                    .padding(3.dp),
                horizontalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                val tabs = listOf(
                    "Episodes ($total)",
                    if (siblingSeasons.isNotEmpty()) "Seasons & Related (${relatedVideos.size})"
                    else if (relatedVideos.isNotEmpty()) "Related (${relatedVideos.size})"
                    else "Seasons & Related"
                )
                tabs.forEachIndexed { idx, label ->
                    val selected = activeTab == idx
                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .clip(RoundedCornerShape(9.dp))
                            .background(if (selected) auraColors.accent else Color.Transparent)
                            .clickable { activeTab = idx }
                            .padding(vertical = 8.dp)
                            .testTag(if (idx == 0) "episodes_tab_episodes" else "episodes_tab_related"),
                        contentAlignment = Alignment.Center
                    ) {
                        Text(
                            text = label,
                            style = MaterialTheme.typography.labelLarge,
                            fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                            color = if (selected) Color.White else auraColors.textSecondary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
            }

            Spacer(modifier = Modifier.height(12.dp))

            if (activeTab == 0) {
                // Inline quick season pills when sibling seasons exist
                if (siblingSeasons.isNotEmpty()) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState())
                            .padding(bottom = 10.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Box(
                            modifier = Modifier
                                .clip(RoundedCornerShape(50))
                                .background(auraColors.accentSoft)
                                .border(1.dp, auraColors.accent, RoundedCornerShape(50))
                                .padding(horizontal = 12.dp, vertical = 6.dp)
                        ) {
                            Text(
                                text = video.title,
                                style = MaterialTheme.typography.labelMedium,
                                fontWeight = FontWeight.Bold,
                                color = auraColors.accent,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                        siblingSeasons.forEach { seasonVideo ->
                            Box(
                                modifier = Modifier
                                    .clip(RoundedCornerShape(50))
                                    .background(auraColors.surface2)
                                    .border(0.8.dp, auraColors.borderSubtle, RoundedCornerShape(50))
                                    .clickable { onOpenRelatedVideo(seasonVideo, relatedVideos) }
                                    .padding(horizontal = 12.dp, vertical = 6.dp)
                                    .testTag("season_chip_${seasonVideo.id}")
                            ) {
                                Text(
                                    text = "${seasonVideo.title} (${seasonVideo.episodeCount} EP)",
                                    style = MaterialTheme.typography.labelMedium,
                                    fontWeight = FontWeight.SemiBold,
                                    color = auraColors.textPrimary,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                        }
                    }
                }

                if (chunkCount > 1) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState())
                            .padding(bottom = 10.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        for (chunk in 0 until chunkCount) {
                            val startEp = chunk * chunkSize + 1
                            val endEp = ((chunk + 1) * chunkSize).coerceAtMost(total)
                            val selected = selectedChunk == chunk
                            FilterChip(
                                selected = selected,
                                onClick = { selectedChunk = chunk },
                                label = {
                                    Text(
                                        text = "$startEp-$endEp",
                                        fontFamily = JetBrainsMono,
                                        fontSize = 11.sp
                                    )
                                },
                                colors = FilterChipDefaults.filterChipColors(
                                    containerColor = auraColors.surface2,
                                    labelColor = auraColors.textSecondary,
                                    selectedContainerColor = auraColors.accent,
                                    selectedLabelColor = auraColors.onAccent
                                ),
                                border = FilterChipDefaults.filterChipBorder(
                                    enabled = true,
                                    selected = selected,
                                    borderColor = auraColors.borderSubtle,
                                    selectedBorderColor = auraColors.accent
                                )
                            )
                        }
                    }
                }

                val startEp = selectedChunk * chunkSize + 1
                val endEp = ((selectedChunk + 1) * chunkSize).coerceAtMost(total)
                val episodesInChunk = (startEp..endEp).toList()

                LazyVerticalGrid(
                    columns = GridCells.Fixed(5),
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(max = 340.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    items(episodesInChunk) { ep ->
                        val isCurrent = ep == currentEp
                        val isDownloaded = downloadedEpSet.contains(ep)
                        val durSec = epDurationByNum[ep] ?: 0
                        Box(
                            modifier = Modifier
                                .height(if (durSec > 0) 50.dp else 44.dp)
                                .clip(RoundedCornerShape(10.dp))
                                .background(if (isCurrent) auraColors.accent else auraColors.surface2)
                                .border(
                                    width = 1.dp,
                                    color = if (isDownloaded) auraColors.success else auraColors.borderSubtle,
                                    shape = RoundedCornerShape(10.dp)
                                )
                                .clickable { onSelectEpisode(ep) }
                                .testTag("ep_cell_$ep"),
                            contentAlignment = Alignment.Center
                        ) {
                            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                                Text(
                                    text = ep.toString(),
                                    fontFamily = JetBrainsMono,
                                    fontWeight = FontWeight.Bold,
                                    fontSize = 13.sp,
                                    color = if (isCurrent) Color.White else auraColors.textPrimary
                                )
                                if (durSec > 0) {
                                    Text(
                                        text = formatDurationSec(durSec),
                                        fontFamily = JetBrainsMono,
                                        fontSize = 9.sp,
                                        color = if (isCurrent) Color.White.copy(alpha = 0.85f) else auraColors.textMuted
                                    )
                                }
                            }
                            if (isDownloaded) {
                                Box(
                                    modifier = Modifier
                                        .align(Alignment.TopEnd)
                                        .padding(4.dp)
                                        .size(6.dp)
                                        .clip(CircleShape)
                                        .background(if (isCurrent) Color.White else auraColors.success)
                                )
                            }
                        }
                    }
                }
            } else {
                // Tab 2: Other Seasons & Related Series
                if (isLoadingRelated && relatedVideos.isEmpty()) {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(200.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        Column(horizontalAlignment = Alignment.CenterHorizontally) {
                            CircularProgressIndicator(color = auraColors.accent, modifier = Modifier.size(28.dp))
                            Spacer(modifier = Modifier.height(10.dp))
                            Text(
                                text = "Loading seasons and related series...",
                                style = MaterialTheme.typography.bodySmall,
                                color = auraColors.textMuted
                            )
                        }
                    }
                } else if (relatedVideos.isEmpty()) {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(14.dp))
                            .background(auraColors.surface2)
                            .padding(20.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            Text(
                                text = "No other seasons or related videos loaded yet.",
                                style = MaterialTheme.typography.bodySmall,
                                color = auraColors.textMuted
                            )
                            OutlinedButton(
                                onClick = onRetryRelated,
                                modifier = Modifier.testTag("episodes_retry_related_button")
                            ) {
                                Text("Refresh")
                            }
                        }
                    }
                } else {
                    val orderedRelated = remember(siblingSeasons, otherRelated) {
                        siblingSeasons + otherRelated
                    }
                    LazyColumn(
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(max = 380.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        if (siblingSeasons.isNotEmpty()) {
                            item {
                                Text(
                                    text = "OTHER SEASONS",
                                    style = MaterialTheme.typography.labelMedium,
                                    fontWeight = FontWeight.Bold,
                                    letterSpacing = 0.8.sp,
                                    color = auraColors.accent
                                )
                            }
                        }
                        items(orderedRelated, key = { it.id }) { item ->
                            val isSeasonMatch = siblingIds.contains(item.id)
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(14.dp))
                                    .background(auraColors.surface2)
                                    .border(
                                        width = if (isSeasonMatch) 1.dp else 0.6.dp,
                                        color = if (isSeasonMatch) auraColors.accent.copy(alpha = 0.55f) else auraColors.borderSubtle,
                                        shape = RoundedCornerShape(14.dp)
                                    )
                                    .clickable { onOpenRelatedVideo(item, orderedRelated) }
                                    .padding(10.dp)
                                    .testTag("related_series_${item.id}"),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                DecryptingCoverImage(
                                    coverUrl = item.cover,
                                    title = item.title,
                                    seedId = item.id,
                                    modifier = Modifier
                                        .width(56.dp)
                                        .height(74.dp)
                                        .clip(RoundedCornerShape(9.dp))
                                )
                                Spacer(modifier = Modifier.width(12.dp))
                                Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                    Text(
                                        text = item.title,
                                        style = MaterialTheme.typography.titleSmall,
                                        fontWeight = FontWeight.Bold,
                                        color = auraColors.textPrimary,
                                        maxLines = 2,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                    Text(
                                        text = buildString {
                                            if (isSeasonMatch) append("Related Season · ")
                                            append("${item.episodeCount} Episodes")
                                            if (item.score > 0.0) {
                                                append(" · ")
                                                append(String.format(java.util.Locale.US, "%.1f", item.score))
                                            }
                                        },
                                        style = MaterialTheme.typography.bodySmall,
                                        color = if (isSeasonMatch) auraColors.accent else auraColors.textMuted,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                    if (item.tags.isNotEmpty()) {
                                        Text(
                                            text = item.tags.take(3).joinToString(" · "),
                                            style = MaterialTheme.typography.labelSmall,
                                            color = auraColors.textMuted,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                    }
                                }
                                Icon(
                                    imageVector = Icons.Default.PlayCircleOutline,
                                    contentDescription = "Play ${item.title}",
                                    tint = auraColors.accent,
                                    modifier = Modifier.size(26.dp)
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun CommentsBottomSheet(
    video: VideoCard,
    comments: List<CommentItem>,
    onPostComment: (String) -> Unit,
    onToggleLike: (Int) -> Unit,
    onDismiss: () -> Unit
) {
    val auraColors = LocalAuraColors.current
    var draft by remember { mutableStateOf("") }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        containerColor = auraColors.surface1,
        contentColor = auraColors.textPrimary
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .padding(horizontal = 16.dp)
                .padding(bottom = 24.dp)
        ) {
            Text(
                text = "Comments (${comments.size})",
                style = MaterialTheme.typography.titleLarge,
                color = auraColors.textPrimary
            )
            Spacer(modifier = Modifier.height(12.dp))

            if (comments.isEmpty()) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(14.dp))
                        .background(auraColors.surface2)
                        .padding(horizontal = 16.dp, vertical = 22.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        text = "No comments yet. Share your thoughts below.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = auraColors.textMuted,
                        textAlign = TextAlign.Center
                    )
                }
            } else {
                LazyColumn(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(max = 320.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                items(comments, key = { it.id }) { item ->
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(12.dp))
                            .background(auraColors.surface2)
                            .padding(12.dp),
                        verticalAlignment = Alignment.Top
                    ) {
                        Box(
                            modifier = Modifier
                                .size(34.dp)
                                .clip(CircleShape)
                                .background(auraColors.accentSoft),
                            contentAlignment = Alignment.Center
                        ) {
                            Text(
                                text = item.nickname.take(2).uppercase(),
                                fontFamily = JetBrainsMono,
                                fontWeight = FontWeight.Bold,
                                fontSize = 12.sp,
                                color = auraColors.accent
                            )
                        }
                        Spacer(modifier = Modifier.width(10.dp))
                        Column(modifier = Modifier.weight(1f)) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                Text(
                                    text = item.nickname,
                                    style = MaterialTheme.typography.labelLarge,
                                    color = auraColors.textPrimary
                                )
                                Text(
                                    text = "· ${item.time}",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = auraColors.textMuted
                                )
                            }
                            Spacer(modifier = Modifier.height(4.dp))
                            Text(
                                text = item.text,
                                style = MaterialTheme.typography.bodyMedium,
                                color = auraColors.textSecondary
                            )
                        }
                        Column(
                            horizontalAlignment = Alignment.CenterHorizontally,
                            modifier = Modifier
                                .minimumInteractiveComponentSize()
                                .clickable { onToggleLike(item.id) }
                                .padding(horizontal = 8.dp, vertical = 4.dp)
                        ) {
                            Icon(
                                imageVector = if (item.liked) Icons.Default.Favorite else Icons.Outlined.FavoriteBorder,
                                contentDescription = "Like comment",
                                tint = if (item.liked) Color(0xFFFF453A) else auraColors.textMuted,
                                modifier = Modifier.size(16.dp)
                            )
                            Text(
                                text = item.likeCount.toString(),
                                fontFamily = JetBrainsMono,
                                fontSize = 10.sp,
                                color = auraColors.textMuted
                            )
                        }
                    }
                }
                }
            }

            Spacer(modifier = Modifier.height(12.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically
            ) {
                OutlinedTextField(
                    value = draft,
                    onValueChange = { draft = it },
                    placeholder = { Text("Write a comment...") },
                    singleLine = true,
                    shape = RoundedCornerShape(12.dp),
                    modifier = Modifier
                        .weight(1f)
                        .testTag("comment_input_field")
                )
                Spacer(modifier = Modifier.width(8.dp))
                Button(
                    onClick = {
                        if (draft.isNotBlank()) {
                            onPostComment(draft)
                            draft = ""
                        }
                    },
                    modifier = Modifier.testTag("post_comment_button")
                ) {
                    Text("Send")
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun DownloadAndBatchSheet(
    video: VideoCard,
    currentEp: Int,
    defaultQuality: DownloadQuality,
    offlineEpisodes: List<OfflineEpisode>,
    activeDownloads: Map<String, ActiveDownload>,
    onDownloadSingle: (Int, DownloadQuality) -> Unit,
    onDownloadBatch: (List<Int>, DownloadQuality) -> Unit,
    onDismiss: () -> Unit,
    totalEpisodesOverride: Int = 0
) {
    val auraColors = LocalAuraColors.current
    val context = LocalContext.current
    val selectedQuality = DownloadQuality.AUTO
    val total = maxOf(video.episodeCount, totalEpisodesOverride, currentEp, 1)
    val initialRange = remember(total) { (1..total).toList() }

    val downloadableEpisodes = remember(initialRange, offlineEpisodes, activeDownloads, video.id) {
        initialRange.filter { ep ->
            val saved = offlineEpisodes.any { it.videoId == video.id && it.epNum == ep }
            val queued = activeDownloads.containsKey("${video.id}:$ep")
            !saved && !queued
        }
    }
    var selectedEpisodes by remember(video.id) {
        val safeCur = currentEp.coerceIn(1, total)
        val curSaved = offlineEpisodes.any { it.videoId == video.id && it.epNum == safeCur }
        val curQueued = activeDownloads.containsKey("${video.id}:$safeCur")
        mutableStateOf(
            when {
                !curSaved && !curQueued -> setOf(safeCur)
                downloadableEpisodes.isNotEmpty() -> setOf(downloadableEpisodes.first())
                else -> emptySet()
            }
        )
    }
    val validSelected = remember(selectedEpisodes, downloadableEpisodes) {
        selectedEpisodes.filter { it in downloadableEpisodes }.toSet()
    }

    var freeBytes by remember { mutableLongStateOf(4L * 1024L * 1024L * 1024L) }
    LaunchedEffect(context, offlineEpisodes.size, activeDownloads.size) {
        freeBytes = withContext(Dispatchers.IO) {
            runCatching {
                val usable = context.filesDir.usableSpace
                if (usable > 0L) usable else StatFs(Environment.getDataDirectory().path).availableBytes
            }.getOrDefault(4L * 1024L * 1024L * 1024L)
        }
    }
    val capacityCount = remember(freeBytes, offlineEpisodes) {
        AuraRepository.calculateDownloadableEpisodeCount(freeBytes, DownloadQuality.AUTO, offlineEpisodes)
    }
    val isLowStorage = capacityCount <= 0
    val exceedsCapacity = validSelected.size > capacityCount && capacityCount >= 0
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)

    val safeCurrentEp = currentEp.coerceIn(1, total)
    val currentSaved = offlineEpisodes.any { it.videoId == video.id && it.epNum == safeCurrentEp }
    val currentQueued = activeDownloads.containsKey("${video.id}:$safeCurrentEp")

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = auraColors.surface1,
        contentColor = auraColors.textPrimary
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .padding(horizontal = 16.dp)
                .padding(bottom = 24.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "Download Episodes",
                        style = MaterialTheme.typography.titleLarge,
                        color = auraColors.textPrimary
                    )
                    Text(
                        text = video.title,
                        style = MaterialTheme.typography.bodySmall,
                        color = auraColors.textMuted,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                Spacer(modifier = Modifier.width(10.dp))
                Button(
                    onClick = { onDownloadBatch(validSelected.sorted(), selectedQuality) },
                    enabled = validSelected.isNotEmpty() && !isLowStorage,
                    modifier = Modifier.testTag("top_batch_download_button")
                ) {
                    Icon(
                        imageVector = Icons.Default.Download,
                        contentDescription = null,
                        modifier = Modifier.size(16.dp)
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                    Text("Download (${validSelected.size})")
                }
            }

            Spacer(modifier = Modifier.height(10.dp))

            // Real Phone Storage Capacity Strip (Auto HD)
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(10.dp))
                    .background(
                        if (isLowStorage || exceedsCapacity) {
                            auraColors.danger.copy(alpha = 0.10f)
                        } else {
                            auraColors.surface2
                        }
                    )
                    .border(
                        0.7.dp,
                        if (isLowStorage || exceedsCapacity) auraColors.danger.copy(alpha = 0.35f) else auraColors.borderSubtle,
                        RoundedCornerShape(10.dp)
                    )
                    .padding(horizontal = 12.dp, vertical = 8.dp)
                    .testTag("batch_sheet_capacity_banner"),
                verticalArrangement = Arrangement.spacedBy(2.dp)
            ) {
                Text(
                    text = "Phone free: ${formatBytes(freeBytes)} · Fits ~$capacityCount episodes",
                    style = MaterialTheme.typography.labelLarge,
                    fontWeight = FontWeight.Bold,
                    color = if (isLowStorage) auraColors.danger else auraColors.textPrimary
                )
                Text(
                    text = when {
                        isLowStorage -> "Storage critically low (<50 MB reserve) · Free space to download"
                        exceedsCapacity -> "Selection (${validSelected.size}) exceeds free space · Up to $capacityCount eps will queue"
                        validSelected.isNotEmpty() -> "Auto quality active · ${validSelected.size} selected fits within free phone storage"
                        else -> "Auto quality active · ${downloadableEpisodes.size} remaining episodes ready to download"
                    },
                    fontFamily = JetBrainsMono,
                    fontSize = 10.sp,
                    color = if (isLowStorage || exceedsCapacity) auraColors.danger else auraColors.textMuted
                )
            }

            Spacer(modifier = Modifier.height(8.dp))

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = "Episodes (${validSelected.size} selected)",
                    style = MaterialTheme.typography.labelLarge,
                    color = auraColors.textPrimary
                )
                Row(horizontalArrangement = Arrangement.spacedBy(2.dp)) {
                    if (downloadableEpisodes.size > capacityCount && capacityCount > 0) {
                        TextButton(onClick = { selectedEpisodes = downloadableEpisodes.take(capacityCount).toSet() }) {
                            Text("Fits ($capacityCount)")
                        }
                    }
                    TextButton(
                        enabled = downloadableEpisodes.isNotEmpty(),
                        onClick = { selectedEpisodes = downloadableEpisodes.toSet() }
                    ) {
                        Text("Select All")
                    }
                    TextButton(
                        enabled = validSelected.isNotEmpty(),
                        onClick = { selectedEpisodes = emptySet() }
                    ) {
                        Text("Clear")
                    }
                }
            }

            LazyVerticalGrid(
                columns = GridCells.Fixed(6),
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 190.dp),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                items(initialRange) { ep ->
                    val alreadySaved = offlineEpisodes.any { it.videoId == video.id && it.epNum == ep }
                    val inProgress = activeDownloads.containsKey("${video.id}:$ep")
                    val chosen = validSelected.contains(ep)

                    Box(
                        modifier = Modifier
                            .height(38.dp)
                            .clip(RoundedCornerShape(8.dp))
                            .background(
                                when {
                                    alreadySaved -> auraColors.success.copy(alpha = 0.22f)
                                    inProgress -> auraColors.warning.copy(alpha = 0.25f)
                                    chosen -> auraColors.accent
                                    else -> auraColors.surface2
                                }
                            )
                            .border(
                                1.dp,
                                when {
                                    alreadySaved -> auraColors.success
                                    inProgress -> auraColors.warning
                                    chosen -> auraColors.accent
                                    else -> auraColors.borderSubtle
                                },
                                RoundedCornerShape(8.dp)
                            )
                            .clickable(enabled = !alreadySaved && !inProgress) {
                                selectedEpisodes = if (chosen) validSelected - ep else validSelected + ep
                            },
                        contentAlignment = Alignment.Center
                    ) {
                        Text(
                            text = when {
                                alreadySaved -> "OK"
                                inProgress -> ".."
                                else -> ep.toString()
                            },
                            fontFamily = JetBrainsMono,
                            fontSize = 11.sp,
                            fontWeight = FontWeight.Bold,
                            color = if (chosen && !alreadySaved && !inProgress) Color.White else auraColors.textPrimary
                        )
                    }
                }
            }

            Spacer(modifier = Modifier.height(14.dp))

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                OutlinedButton(
                    onClick = {
                        onDownloadSingle(safeCurrentEp, selectedQuality)
                        onDismiss()
                    },
                    enabled = !currentSaved && !currentQueued && !isLowStorage,
                    modifier = Modifier
                        .weight(1f)
                        .testTag("download_current_ep_button")
                ) {
                    Text(
                        when {
                            currentSaved -> "Ep $safeCurrentEp Saved"
                            currentQueued -> "Ep $safeCurrentEp Queued"
                            else -> "Download Ep $safeCurrentEp"
                        }
                    )
                }
                Button(
                    onClick = { onDownloadBatch(validSelected.sorted(), selectedQuality) },
                    enabled = validSelected.isNotEmpty() && !isLowStorage,
                    modifier = Modifier
                        .weight(1f)
                        .testTag("confirm_batch_download_button")
                ) {
                    Icon(
                        imageVector = Icons.Default.Download,
                        contentDescription = null,
                        modifier = Modifier.size(16.dp)
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                    Text("Download (${validSelected.size})")
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun MoreControlsSheet(
    video: VideoCard,
    fitVideoToScreen: Boolean,
    onSetFitVideoToScreen: (Boolean) -> Unit,
    uiState: AuraUiState,
    viewModel: AuraViewModel,
    onDismiss: () -> Unit
) {
    val auraColors = LocalAuraColors.current
    val context = LocalContext.current
    val activity = remember(context) { context.findActivity() }
    val audioManager = remember(context) {
        context.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
    }
    val maxVolume = remember(audioManager) {
        (audioManager?.getStreamMaxVolume(AudioManager.STREAM_MUSIC) ?: 15).coerceAtLeast(1)
    }
    var mediaVolumeFraction by remember {
        mutableFloatStateOf(
            ((audioManager?.getStreamVolume(AudioManager.STREAM_MUSIC) ?: 8).toFloat() / maxVolume.toFloat())
                .coerceIn(0f, 1f)
        )
    }
    var brightnessFraction by remember {
        val current = activity?.window?.attributes?.screenBrightness ?: -1f
        val initial = if (current >= 0f) {
            current.coerceIn(0.05f, 1f)
        } else {
            runCatching {
                (Settings.System.getInt(context.contentResolver, Settings.System.SCREEN_BRIGHTNESS, 140) / 255f)
                    .coerceIn(0.05f, 1f)
            }.getOrDefault(0.55f)
        }
        mutableFloatStateOf(initial)
    }
    val isWatchLater = uiState.watchLater.contains(video.id)

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        containerColor = auraColors.surface1,
        contentColor = auraColors.textPrimary
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .navigationBarsPadding()
                .padding(horizontal = 18.dp)
                .padding(bottom = 26.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            Text(
                text = "Playback Options",
                style = MaterialTheme.typography.titleLarge,
                color = auraColors.textPrimary
            )

            val sheetChipColors = FilterChipDefaults.filterChipColors(
                containerColor = auraColors.surface2,
                labelColor = auraColors.textSecondary,
                selectedContainerColor = auraColors.accent,
                selectedLabelColor = auraColors.onAccent
            )
            val sheetSliderColors = SliderDefaults.colors(
                thumbColor = auraColors.accent,
                activeTrackColor = auraColors.accent,
                inactiveTrackColor = auraColors.surface3
            )

            // 1-Episode Auto-Stop Mode on Home Feed
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(14.dp))
                    .background(auraColors.surface2)
                    .border(0.75.dp, auraColors.borderSubtle, RoundedCornerShape(14.dp))
                    .clickable { viewModel.toggleStopAfterOneEp() }
                    .padding(horizontal = 14.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Column(modifier = Modifier.weight(1f).padding(end = 10.dp)) {
                    Text(
                        text = "1-Episode Home Mode",
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.SemiBold,
                        color = auraColors.textPrimary
                    )
                    Text(
                        text = "Stop after 1 episode on Home and move to the next drama",
                        style = MaterialTheme.typography.bodySmall,
                        color = auraColors.textSecondary
                    )
                }
                Switch(
                    checked = uiState.stopAfterOneEp,
                    onCheckedChange = { viewModel.setStopAfterOneEp(it) },
                    modifier = Modifier.testTag("more_stop_one_ep_switch")
                )
            }

            // Video Aspect Ratio (Fill / Fit)
            Column {
                Text(
                    text = "Display Aspect",
                    style = MaterialTheme.typography.labelLarge,
                    color = auraColors.textSecondary
                )
                Spacer(modifier = Modifier.height(6.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    listOf(false to "Fill Screen", true to "Fit Frame").forEach { (fit, label) ->
                        val selected = fitVideoToScreen == fit
                        FilterChip(
                            selected = selected,
                            onClick = { onSetFitVideoToScreen(fit) },
                            label = { Text(label, fontSize = 11.5.sp) },
                            colors = sheetChipColors,
                            border = FilterChipDefaults.filterChipBorder(
                                enabled = true,
                                selected = selected,
                                borderColor = auraColors.borderSubtle,
                                selectedBorderColor = auraColors.accent
                            ),
                            modifier = Modifier.testTag(if (fit) "aspect_fit_chip" else "aspect_fill_chip")
                        )
                    }
                }
            }

            // Stream Quality Selector
            Column {
                Text(
                    text = "Streaming Quality",
                    style = MaterialTheme.typography.labelLarge,
                    color = auraColors.textSecondary
                )
                Spacer(modifier = Modifier.height(6.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    listOf(
                        StreamQualityMode.AUTO to "Auto",
                        StreamQualityMode.HIGH to "High HD",
                        StreamQualityMode.DATA_SAVER to "Data Saver"
                    ).forEach { (mode, label) ->
                        val selected = uiState.streamQualityMode == mode
                        FilterChip(
                            selected = selected,
                            onClick = { viewModel.setStreamQualityMode(mode) },
                            label = { Text(label, fontSize = 11.5.sp) },
                            colors = sheetChipColors,
                            border = FilterChipDefaults.filterChipBorder(
                                enabled = true,
                                selected = selected,
                                borderColor = auraColors.borderSubtle,
                                selectedBorderColor = auraColors.accent
                            ),
                            modifier = Modifier.testTag("quality_${mode.name.lowercase()}")
                        )
                    }
                }
            }

            // Screen Brightness & Media Volume Sliders
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        Icon(
                            imageVector = Icons.Default.BrightnessHigh,
                            contentDescription = null,
                            tint = auraColors.accent,
                            modifier = Modifier.size(16.dp)
                        )
                        Text(
                            text = "Screen Brightness",
                            style = MaterialTheme.typography.labelLarge,
                            color = auraColors.textSecondary
                        )
                    }
                    Text(
                        text = "${(brightnessFraction * 100f).toInt()}%",
                        fontFamily = JetBrainsMono,
                        fontSize = 11.sp,
                        color = auraColors.accent
                    )
                }
                Slider(
                    value = brightnessFraction,
                    onValueChange = { v ->
                        val clamped = v.coerceIn(0.05f, 1.0f)
                        brightnessFraction = clamped
                        activity?.window?.let { win ->
                            val lp = win.attributes
                            lp.screenBrightness = clamped
                            win.attributes = lp
                        }
                    },
                    valueRange = 0.05f..1.0f,
                    colors = sheetSliderColors,
                    modifier = Modifier.testTag("brightness_slider")
                )

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Filled.VolumeUp,
                            contentDescription = null,
                            tint = auraColors.accent,
                            modifier = Modifier.size(16.dp)
                        )
                        Text(
                            text = "Media Volume",
                            style = MaterialTheme.typography.labelLarge,
                            color = auraColors.textSecondary
                        )
                    }
                    Text(
                        text = "${(mediaVolumeFraction * 100f).toInt()}%",
                        fontFamily = JetBrainsMono,
                        fontSize = 11.sp,
                        color = auraColors.accent
                    )
                }
                Slider(
                    value = mediaVolumeFraction,
                    onValueChange = { v ->
                        val clamped = v.coerceIn(0f, 1f)
                        mediaVolumeFraction = clamped
                        val targetStep = (clamped * maxVolume).toInt().coerceIn(0, maxVolume)
                        runCatching {
                            audioManager?.setStreamVolume(AudioManager.STREAM_MUSIC, targetStep, 0)
                        }
                        if (clamped > 0f && uiState.isMuted) {
                            viewModel.toggleMute()
                        }
                    },
                    valueRange = 0f..1f,
                    colors = sheetSliderColors,
                    modifier = Modifier.testTag("volume_slider")
                )
            }

            Column {
                Text(
                    text = "Playback Speed",
                    style = MaterialTheme.typography.labelLarge,
                    color = auraColors.textSecondary
                )
                Spacer(modifier = Modifier.height(6.dp))
                Row(
                    modifier = Modifier.horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    listOf(0.75f, 1.0f, 1.25f, 1.5f, 2.0f).forEach { speed ->
                        val selected = uiState.playbackSpeed == speed
                        FilterChip(
                            selected = selected,
                            onClick = { viewModel.setPlaybackSpeed(speed) },
                            label = {
                                Text(
                                    text = "${speed}x",
                                    fontFamily = JetBrainsMono,
                                    fontSize = 11.sp
                                )
                            },
                            colors = sheetChipColors,
                            border = FilterChipDefaults.filterChipBorder(
                                enabled = true,
                                selected = selected,
                                borderColor = auraColors.borderSubtle,
                                selectedBorderColor = auraColors.accent
                            )
                        )
                    }
                }
            }

            Column {
                Text(
                    text = "Skip Intro",
                    style = MaterialTheme.typography.labelLarge,
                    color = auraColors.textSecondary
                )
                Spacer(modifier = Modifier.height(6.dp))
                Row(
                    modifier = Modifier.horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    listOf(0 to "Off", 5 to "5s", 10 to "10s", 15 to "15s", 30 to "30s").forEach { (sec, label) ->
                        val selected = uiState.autoSkipIntroSec == sec
                        FilterChip(
                            selected = selected,
                            onClick = { viewModel.setAutoSkipIntro(sec) },
                            label = {
                                Text(
                                    text = label,
                                    fontFamily = JetBrainsMono,
                                    fontSize = 11.sp
                                )
                            },
                            colors = sheetChipColors,
                            border = FilterChipDefaults.filterChipBorder(
                                enabled = true,
                                selected = selected,
                                borderColor = auraColors.borderSubtle,
                                selectedBorderColor = auraColors.accent
                            )
                        )
                    }
                }
            }

            Column {
                val activeSleepMin = (uiState.sleepTimerRemainingSec + 59) / 60
                Text(
                    text = if (uiState.sleepTimerRemainingSec > 0) "Sleep Timer ($activeSleepMin min left)" else "Sleep Timer",
                    style = MaterialTheme.typography.labelLarge,
                    color = auraColors.textSecondary
                )
                Spacer(modifier = Modifier.height(6.dp))
                Row(
                    modifier = Modifier.horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    listOf(0 to "Off", 15 to "15m", 30 to "30m", 60 to "60m").forEach { (mins, label) ->
                        val selected = (mins == 0 && uiState.sleepTimerRemainingSec == 0) || (mins > 0 && activeSleepMin == mins)
                        FilterChip(
                            selected = selected,
                            onClick = { viewModel.startSleepTimer(mins) },
                            label = { Text(label, fontSize = 11.sp) },
                            colors = sheetChipColors,
                            border = FilterChipDefaults.filterChipBorder(
                                enabled = true,
                                selected = selected,
                                borderColor = auraColors.borderSubtle,
                                selectedBorderColor = auraColors.accent
                            )
                        )
                    }
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                OutlinedButton(
                    onClick = {
                        viewModel.toggleWatchLater(video)
                        onDismiss()
                    },
                    modifier = Modifier.weight(1f)
                ) {
                    Icon(
                        imageVector = if (isWatchLater) Icons.Default.BookmarkAdded else Icons.Default.WatchLater,
                        contentDescription = null,
                        modifier = Modifier.size(16.dp)
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                    Text(if (isWatchLater) "In Watch Later" else "Watch Later")
                }

                FilledTonalButton(
                    onClick = {
                        viewModel.togglePlaybackLock()
                        onDismiss()
                    },
                    modifier = Modifier.weight(1f)
                ) {
                    Icon(
                        imageVector = Icons.Default.Lock,
                        contentDescription = null,
                        modifier = Modifier.size(16.dp)
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                    Text("Lock Screen")
                }
            }
        }
    }
}

private fun formatCount(count: Int): String {
    return when {
        count >= 1_000_000 -> String.format(java.util.Locale.US, "%.1fM", count / 1_000_000.0)
        count >= 1_000 -> String.format(java.util.Locale.US, "%.1fK", count / 1_000.0)
        else -> count.toString()
    }
}

@AndroidOptIn(UnstableApi::class)
private class AuraPlayerBundle(
    val player: ExoPlayer,
    val hlsFactory: HlsMediaSource.Factory,
    val progressiveFactory: ProgressiveMediaSource.Factory,
    val defaultFactory: DefaultMediaSourceFactory
)

@AndroidOptIn(UnstableApi::class)
private fun buildAuraMediaSource(streamUrl: String, bundle: AuraPlayerBundle): MediaSource {
    val mediaItem = buildAuraMediaItem(streamUrl)
    val mime = mediaItem.localConfiguration?.mimeType
    val lower = streamUrl.lowercase()
    return when {
        mime == MimeTypes.APPLICATION_M3U8 || lower.contains(".m3u8") || lower.contains("/hls/") || lower.contains("format=hls") ->
            bundle.hlsFactory.createMediaSource(mediaItem)
        mime == MimeTypes.VIDEO_MP4 || lower.endsWith(".mp4") || lower.contains(".mp4?") ->
            bundle.progressiveFactory.createMediaSource(mediaItem)
        else ->
            bundle.defaultFactory.createMediaSource(mediaItem)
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
        val lower = streamUrl.lowercase()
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
private fun buildLowRamExoPlayer(
    context: android.content.Context,
    sharedHeaders: AtomicReference<Map<String, String>>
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
                .setForceHighestSupportedBitrate(false)
            if (budget.isLowRamDevice) {
                paramsBuilder.setMaxVideoSize(1280, 1920)
                    .setMaxVideoFrameRate(30)
            }
            setParameters(paramsBuilder)
        }

        val httpFactory = androidx.media3.datasource.DataSource.Factory {
            val snapshot = sharedHeaders.get()
            val dynamicProps = HashMap<String, String>(snapshot.size + 2)
            dynamicProps.putAll(snapshot)
            if (!dynamicProps.containsKey("Referer")) {
                dynamicProps["Referer"] = "${AuraApiClient.currentBase}/"
            }
            if (!dynamicProps.containsKey("Origin")) {
                dynamicProps["Origin"] = AuraApiClient.currentBase
            }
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
            .setLoadErrorHandlingPolicy(retryPolicy)
        val defaultFactory = DefaultMediaSourceFactory(dataSourceFactory)
            .setLoadErrorHandlingPolicy(retryPolicy)

        val audioAttributes = AudioAttributes.Builder()
            .setUsage(C.USAGE_MEDIA)
            .setContentType(C.AUDIO_CONTENT_TYPE_MOVIE)
            .build()

        val player = ExoPlayer.Builder(context, renderersFactory)
            .setLoadControl(loadControl)
            .setTrackSelector(trackSelector)
            .setMediaSourceFactory(defaultFactory)
            .setAudioAttributes(audioAttributes, true)
            .setHandleAudioBecomingNoisy(true)
            .setWakeMode(C.WAKE_MODE_NETWORK)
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
            defaultFactory = defaultFactory
        )
    }.getOrNull()
}

