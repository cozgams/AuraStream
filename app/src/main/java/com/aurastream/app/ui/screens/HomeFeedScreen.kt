package com.aurastream.app.ui.screens

import android.app.Activity
import android.content.Context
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
import androidx.compose.material3.pulltorefresh.rememberPullToRefreshState
import androidx.compose.runtime.*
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
import androidx.compose.ui.input.pointer.changedToUpIgnoreConsumed
import androidx.compose.ui.input.pointer.pointerInput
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
private data class DramaPlayerPageState(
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
    val fullEpisodePreCache: Boolean = true,
    val subtitleTrack: EpisodeSubtitleTrack? = null,
    val isFullyCached: Boolean = false,
    val isAppLocked: Boolean = false,
    val isHostForeground: Boolean = true
)

@Stable
private class PlaybackTimelineState(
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
private class ActivePlayerBridge(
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
    MORE,
    API_KEYS
}

private class VideoTextureHolder(
    val textureView: TextureView,
    var attachedPlayer: ExoPlayer? = null,
    var videoAspectRatio: Float = 9f / 16f,
    var scaleMode: VideoScaleMode = VideoScaleMode.SHORTS,
    var bakedLetterboxZoom: Float = 1f
)

internal fun applyVideoTextureTransform(
    textureView: TextureView,
    viewWidth: Int,
    viewHeight: Int,
    rawVideoAspectRatio: Float,
    scaleMode: VideoScaleMode,
    bakedLetterboxZoom: Float = 1f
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
            // YouTube Shorts intelligent vertical framing:
            // - Portrait / near-portrait (<= 0.85 aspect): fill vertical viewport edge-to-edge + crop baked letterbox bars.
            // - Square / 4:3 / 16:9 (> 0.85 aspect): punch in cleanly (up to 1.85x) inside ambient vertical Shorts frame
            //   so horizontal/square dramas never look like a tiny thin band.
            val fillMultiplier = maxOf(1f / fitScaleX, 1f / fitScaleY)
            when {
                videoAspect <= 0.85f -> fillMultiplier * safeLetterboxZoom
                videoAspect <= 1.15f -> minOf(fillMultiplier, 1.85f) * safeLetterboxZoom
                else -> minOf(fillMultiplier, 1.80f) * safeLetterboxZoom
            }
        }
    }

    val finalScaleX = fitScaleX * zoomMultiplier
    val finalScaleY = fitScaleY * zoomMultiplier
    if (!finalScaleX.isFinite() || !finalScaleY.isFinite() || finalScaleX <= 0f || finalScaleY <= 0f) return
    val pivotX = viewWidth / 2f
    val pivotY = viewHeight / 2f

    runCatching {
        val matrix = android.graphics.Matrix()
        matrix.setScale(finalScaleX, finalScaleY, pivotX, pivotY)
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
    onBackFromContext: (() -> Unit)? = null,
    onSheetVisibilityChanged: (Boolean) -> Unit = {},
    onCleanViewChanged: (Boolean) -> Unit = {}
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
                .navigationBarsPadding()
                .padding(start = 24.dp, end = 24.dp, bottom = 84.dp),
            contentAlignment = Alignment.Center
        ) {
            Surface(
                shape = RoundedCornerShape(26.dp),
                color = auraColors.surface1,
                shadowElevation = if (auraColors.isDark) 2.dp else 8.dp,
                border = BorderStroke(1.dp, auraColors.accent.copy(alpha = 0.22f)),
                modifier = Modifier
                    .fillMaxWidth()
                    .widthIn(max = 380.dp)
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
                        text = "Unable to Load Feed",
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.ExtraBold,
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
                            Text("Download Folder (${uiState.offlineEpisodes.size} EP)", fontWeight = FontWeight.Bold)
                        }
                        Spacer(modifier = Modifier.height(10.dp))
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        Button(
                            onClick = { viewModel.refreshHomeFeed() },
                            colors = ButtonDefaults.buttonColors(containerColor = auraColors.accent),
                            shape = RoundedCornerShape(12.dp),
                            modifier = Modifier.testTag("retry_feed_button")
                        ) {
                            Text("Retry", fontWeight = FontWeight.Bold)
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
            if (!isOfflineOnlyFeed && !settledOffline && !uiState.playbackLocked && !isAppLocked) {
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
        isOfflineOnlyFeed,
        currentOffline,
        currentPlayInfoMissing
    ) {
        if (!isOfflineOnlyFeed && !currentOffline) {
            viewModel.ensureVideoDetailLoaded(currentVideo.id, currentEp)
        }
    }

    val nextVideoForPreload = feedItems.getOrNull(safeCurrentPage + 1)
    val nextNextVideoForPreload = feedItems.getOrNull(safeCurrentPage + 2)
    LaunchedEffect(
        nextVideoForPreload?.id,
        nextNextVideoForPreload?.id,
        isOfflineOnlyFeed,
        currentOffline
    ) {
        if (!isOfflineOnlyFeed && !currentOffline) {
            nextVideoForPreload?.let { viewModel.preloadDramaPlayback(it) }
            nextNextVideoForPreload?.let { viewModel.preloadDramaPlayback(it) }
        }
    }

    var activeSheet by remember { mutableStateOf(ActivePlayerSheet.NONE) }
    var isEditingCcPosition by remember { mutableStateOf(false) }
    val videoScaleMode = uiState.videoScaleMode

    // Pressing Back when in Clean View / Lock restores normal player controls instead of exiting the screen
    BackHandler(enabled = uiState.playbackLocked && !isEditingCcPosition) {
        viewModel.setPlaybackLocked(false, silent = false)
    }

    val latestOnSheetVisibilityChanged by rememberUpdatedState(onSheetVisibilityChanged)
    val latestOnCleanViewChanged by rememberUpdatedState(onCleanViewChanged)
    LaunchedEffect(activeSheet, isEditingCcPosition) {
        latestOnSheetVisibilityChanged(activeSheet != ActivePlayerSheet.NONE || isEditingCcPosition)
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
        if (isInPipMode && isEditingCcPosition) {
            isEditingCcPosition = false
        }
    }

    LaunchedEffect(activeBridge.isPlayingState.value) {
        if (!activeBridge.isPlayingState.value) {
            wasPlayingBeforeBackground = false
        }
    }
    val latestIsAppLocked by rememberUpdatedState(isAppLocked)
    var isLifecycleActive by remember { mutableStateOf(true) }
    val isHostForeground = isLifecycleActive || (isInPipMode && !isAppLocked)
    LaunchedEffect(isAppLocked, sharedExoPlayer) {
        if (isAppLocked) {
            runCatching {
                if (sharedExoPlayer?.playWhenReady == true && latestActiveBridge.isPlayingState.value) {
                    wasPlayingBeforeBackground = true
                }
                sharedExoPlayer?.pause()
                AuraApiClient.isLivePlaybackActive = false
                WifiTurboController.setPlaybackTurboActive(context.applicationContext, false)
            }
        } else if (wasPlayingBeforeBackground) {
            wasPlayingBeforeBackground = false
            runCatching {
                if (latestActiveBridge.isPlayingState.value &&
                    sharedExoPlayer != null &&
                    sharedExoPlayer.playbackState != Player.STATE_IDLE
                ) {
                    sharedExoPlayer.play()
                }
            }
        }
    }
    LaunchedEffect(isInPipMode, sharedExoPlayer, isAppLocked) {
        if (isInPipMode && wasPlayingBeforeBackground && !isAppLocked) {
            wasPlayingBeforeBackground = false
            runCatching {
                if (latestActiveBridge.isPlayingState.value &&
                    sharedExoPlayer != null &&
                    sharedExoPlayer.playbackState != Player.STATE_IDLE
                ) {
                    sharedExoPlayer.play()
                }
            }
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
                        runCatching {
                            if (sharedExoPlayer?.playWhenReady == true && latestActiveBridge.isPlayingState.value) {
                                wasPlayingBeforeBackground = true
                            }
                            sharedExoPlayer?.pause()
                            AuraApiClient.isLivePlaybackActive = false
                            WifiTurboController.setPlaybackTurboActive(context.applicationContext, false)
                        }
                    }
                }
                Lifecycle.Event.ON_STOP -> {
                    isLifecycleActive = false
                    runCatching {
                        if (sharedExoPlayer?.playWhenReady == true && latestActiveBridge.isPlayingState.value) {
                            wasPlayingBeforeBackground = true
                        }
                        sharedExoPlayer?.pause()
                        AuraApiClient.isLivePlaybackActive = false
                        WifiTurboController.setPlaybackTurboActive(context.applicationContext, false)
                    }
                }
                Lifecycle.Event.ON_RESUME -> {
                    isLifecycleActive = true
                    runCatching {
                        if (wasPlayingBeforeBackground && !latestIsAppLocked) {
                            wasPlayingBeforeBackground = false
                            if (latestActiveBridge.isPlayingState.value &&
                                sharedExoPlayer != null &&
                                sharedExoPlayer.playbackState != Player.STATE_IDLE
                            ) {
                                sharedExoPlayer.play()
                            }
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
    val pagerOverlayAlpha by remember(isInPipMode) {
        derivedStateOf {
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
    // and resume cleanly if the user cancels the swipe and snaps back to the same page.
    LaunchedEffect(pagerState, sharedExoPlayer, playerBundle) {
        if (sharedExoPlayer == null) return@LaunchedEffect
        var pausedBySwipe = false
        snapshotFlow {
            Triple(
                pagerState.isScrollInProgress,
                kotlin.math.abs(pagerState.currentPageOffsetFraction) > 0.05f,
                pagerState.currentPage
            )
        }
            .distinctUntilChanged()
            .collect { (scrolling, pastThreshold, _) ->
                if (scrolling && pastThreshold) {
                    runCatching {
                        if (sharedExoPlayer.isPlaying || sharedExoPlayer.playWhenReady) {
                            pausedBySwipe = true
                            sharedExoPlayer.pause()
                        }
                    }
                } else if (!scrolling && pausedBySwipe) {
                    pausedBySwipe = false
                    runCatching {
                        if (!latestIsAppLocked &&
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
        activeSheet == ActivePlayerSheet.NONE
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
                uiState.fullEpisodePreCache,
                pageSubtitleTrack,
                pageIsFullyCached,
                isAppLocked,
                isHostForeground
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
                    fullEpisodePreCache = uiState.fullEpisodePreCache,
                    subtitleTrack = pageSubtitleTrack,
                    isFullyCached = pageIsFullyCached,
                    isAppLocked = isAppLocked,
                    isHostForeground = isHostForeground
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
            ccTextSize = uiState.ccTextSize,
            ccStyle = uiState.ccStyle,
            ccPosX = uiState.ccPosX,
            ccPosY = uiState.ccPosY,
            isEditingCcPosition = isEditingCcPosition,
            subtitleTrack = uiState.subtitleTracks[currentPlayKey],
            isInPipMode = isInPipMode,
            pagerOverlayAlpha = pagerOverlayAlpha,
            bridge = activeBridge,
            viewModel = viewModel,
            onOpenEpisodes = { activeSheet = ActivePlayerSheet.EPISODES },
            onOpenComments = { activeSheet = ActivePlayerSheet.COMMENTS },
            onOpenDownload = { activeSheet = ActivePlayerSheet.DOWNLOAD },
            onOpenMore = { activeSheet = ActivePlayerSheet.MORE },
            onSelectEpisode = { targetEp ->
                if (isOfflineOnlyFeed && contextEpisodeNumbers != null) {
                    val targetIdx = contextEpisodeNumbers.indexOf(targetEp)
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
                        viewModel.selectEpisode(currentVideo, targetEp)
                    }
                } else {
                    viewModel.selectEpisode(currentVideo, targetEp)
                }
            },
            modifier = Modifier
                .fillMaxSize()
                .zIndex(2f)
        )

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
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .zIndex(3f)
                    .statusBarsPadding()
                    .padding(horizontal = 10.dp, vertical = 6.dp)
                    .height(48.dp)
            ) {
                if (onBackFromContext != null) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier
                            .align(Alignment.CenterStart)
                            .fillMaxWidth()
                            .padding(end = 100.dp)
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
                                    start = if (isNarrowViewport) 8.dp else 96.dp,
                                    end = 96.dp
                                ),
                            contentAlignment = if (isNarrowViewport) Alignment.CenterStart else Alignment.Center
                        ) {
                            Row(
                                modifier = Modifier.horizontalScroll(tabsScrollState),
                                horizontalArrangement = Arrangement.spacedBy(if (isNarrowViewport) 12.dp else 16.dp),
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
                                            .padding(horizontal = 4.dp)
                                            .testTag("home_filter_${filterOption.name.lowercase()}"),
                                        verticalArrangement = Arrangement.Center
                                    ) {
                                        Text(
                                            text = filterOption.label,
                                            style = TextStyle(
                                                fontSize = if (selected) 15.5.sp else 14.5.sp,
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

                // Subtle Top-Right Action Pair: Clean View / Lock icon + Volume / Mute icon
                Row(
                    modifier = Modifier.align(Alignment.CenterEnd),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    IconButton(
                        onClick = { viewModel.togglePlaybackLock() },
                        modifier = Modifier
                            .size(48.dp)
                            .testTag("top_clean_lock_button")
                    ) {
                        Box(contentAlignment = Alignment.Center) {
                            Icon(
                                imageVector = Icons.Default.VisibilityOff,
                                contentDescription = null,
                                tint = Color.Black.copy(alpha = 0.45f),
                                modifier = Modifier
                                    .offset(y = 1.dp)
                                    .size(20.dp)
                            )
                            Icon(
                                imageVector = Icons.Default.VisibilityOff,
                                contentDescription = "Clean View",
                                tint = chromePillFg.copy(alpha = 0.92f),
                                modifier = Modifier.size(20.dp)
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
                                tint = Color.Black.copy(alpha = 0.45f),
                                modifier = Modifier
                                    .offset(y = 1.dp)
                                    .size(21.dp)
                            )
                            Icon(
                                imageVector = muteIcon,
                                contentDescription = if (uiState.isMuted) "Unmute" else "Mute",
                                tint = if (uiState.isMuted) auraColors.danger else chromePillFg.copy(alpha = 0.92f),
                                modifier = Modifier.size(21.dp)
                            )
                        }
                    }
                }
            }
        } else if (!isInPipMode) {
            // Subtle Top-Right Action Pair in Clean View & Lock (Clean View icon + Volume icon at exact same top-right position)
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .zIndex(3f)
                    .statusBarsPadding()
                    .padding(horizontal = 10.dp, vertical = 6.dp)
                    .height(48.dp)
            ) {
                Row(
                    modifier = Modifier.align(Alignment.CenterEnd),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    IconButton(
                        onClick = { viewModel.setPlaybackLocked(false, silent = false) },
                        modifier = Modifier
                            .size(48.dp)
                            .testTag("unlock_playback_button")
                    ) {
                        Box(
                            modifier = Modifier
                                .size(32.dp)
                                .clip(CircleShape)
                                .background(chromePillBg.copy(alpha = 0.62f))
                                .border(0.85.dp, auraColors.accent.copy(alpha = 0.72f), CircleShape),
                            contentAlignment = Alignment.Center
                        ) {
                            Icon(
                                imageVector = Icons.Default.Visibility,
                                contentDescription = "Exit Clean View",
                                tint = auraColors.accent,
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
                                tint = Color.Black.copy(alpha = 0.45f),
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

        // Live Full-Screen Draggable CC Position Editor (launched from More -> English CC -> Edit Position)
        if (isEditingCcPosition && !isInPipMode) {
            val activeSubtitleTrack = uiState.subtitleTracks[currentPlayKey]
            val activeCuePreview = remember(activeSubtitleTrack, activeBridge.timelineState.positionMs) {
                activeSubtitleTrack?.let { tr ->
                    VoiceSubtitleEngine.findActiveCue(tr.cues, activeBridge.timelineState.positionMs)?.text
                }
            }
            CcPositionEditorOverlay(
                initialX = uiState.ccPosX,
                initialY = uiState.ccPosY,
                ccTextSize = uiState.ccTextSize,
                ccStyle = uiState.ccStyle,
                previewText = activeCuePreview,
                bottomDockOffset = if (contextItems != null) 0.dp else 72.dp,
                onSave = { newX, newY ->
                    viewModel.setCcPosition(newX, newY)
                    isEditingCcPosition = false
                    viewModel.showToast("Caption position saved")
                },
                modifier = Modifier
                    .fillMaxSize()
                    .zIndex(6f)
            )
        }

        // Bottom Sheets with safe navigation bar clearance (v0.1.12)
        when (activeSheet) {
            ActivePlayerSheet.EPISODES -> {
                LaunchedEffect(currentVideo.id, currentEp, isOfflineOnlyFeed) {
                    if (!isOfflineOnlyFeed && viewModel.isNetworkAvailable()) {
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
                    isReminded = isCurrentReminded,
                    onToggleReminder = {
                        viewModel.toggleEpisodeReminder(currentVideo, uiState.detailCache[currentVideo.id])
                    },
                    onSelectEpisode = { ep ->
                        val offlineIdx = contextEpisodeNumbers?.indexOf(ep) ?: -1
                        if (isOfflineOnlyFeed && contextEpisodeNumbers != null) {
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
                        val displayName = creator.name.ifBlank { "AuraStream Studio" }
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
                val currentSubtitleTrack = uiState.subtitleTracks[currentPlayKey]
                val currentEpisodeFullyCached = uiState.fullCachedEpisodeKeys.contains(currentPlayKey)
                MoreControlsSheet(
                    video = currentVideo,
                    epNum = currentEp,
                    isOfflineDownloaded = currentOffline || activeBridge.isPlayingOfflineFile,
                    isFullyCached = currentEpisodeFullyCached,
                    subtitleTrack = currentSubtitleTrack,
                    onRetrySubtitles = {
                        val streamUrl = activeBridge.activeStreamUrl ?: currentVerifiedOfflineUrl
                        if (!streamUrl.isNullOrBlank()) {
                            viewModel.setCcEnabled(true)
                            viewModel.ensureEpisodeSubtitles(
                                videoId = currentVideo.id,
                                epNum = currentEp,
                                mediaUrl = streamUrl,
                                headers = activeBridge.activeStreamHeaders,
                                forceRegenerate = true
                            )
                        } else {
                            viewModel.showToast("Wait for episode playback to load before generating CC")
                        }
                    },
                    onEditCcPosition = {
                        activeSheet = ActivePlayerSheet.NONE
                        viewModel.setCcEnabled(true)
                        isEditingCcPosition = true
                    },
                    onOpenApiKeys = {
                        activeSheet = ActivePlayerSheet.API_KEYS
                    },
                    videoScaleMode = videoScaleMode,
                    onSetVideoScaleMode = { mode -> viewModel.setVideoScaleMode(mode) },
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
                        runCatching { launchCtx.startActivity(chooser) }
                            .onFailure { viewModel.showToast("No share app available") }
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
                    onDismiss = { activeSheet = ActivePlayerSheet.NONE }
                )
            }
            ActivePlayerSheet.NONE -> Unit
        }
    }
}

@AndroidOptIn(UnstableApi::class)
@OptIn(ExperimentalLayoutApi::class)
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
    var bakedLetterboxZoom by remember(video.id, epNum) { mutableFloatStateOf(1f) }
    var activeTextureViewRef by remember(video.id) { mutableStateOf<TextureView?>(null) }
    var lastPreparedUrl by remember(video.id, epNum) { mutableStateOf<String?>(null) }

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
    val offlineEpisodeMissing = isOfflineOnlyFeed && verifiedOfflineUrl.isNullOrBlank()
    var isBuffering by bridge.isBufferingState
    LaunchedEffect(video.id, epNum, bridge) {
        isBuffering = candidateStreams.isEmpty() && !offlineEpisodeMissing
    }
    LaunchedEffect(playInfo?.duration, bridge) {
        val infoDur = (playInfo?.duration ?: 0).coerceAtLeast(0)
        if (infoDur > 0 && bridge.timelineState.durationSec <= 0) {
            bridge.timelineState.durationSec = infoDur
        }
    }
    val safeFallbackIndex = fallbackIndex.coerceIn(0, (candidateStreams.size - 1).coerceAtLeast(0))
    val activeStreamUrl = candidateStreams.getOrNull(safeFallbackIndex)
    val isPlayingOfflineFile = activeStreamUrl?.startsWith("file://") == true

    LaunchedEffect(offlineEpisodeMissing, bridge) {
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

    val haptic = LocalHapticFeedback.current
    var showBufferingSpinner by bridge.showBufferingSpinnerState
    LaunchedEffect(isBuffering, isPlaying, streamExhausted, isPlayingOfflineFile, bridge) {
        if (isBuffering && isPlaying && !streamExhausted) {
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

    val latestCandidateStreams by rememberUpdatedState(candidateStreams)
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

    // Keep Player.Listener registered cleanly across 1Hz timeline ticks so onRenderedFirstFrame() is never dropped
    DisposableEffect(exoPlayer, isActivePage, video.id, epNum, bridge) {
        if (exoPlayer == null || !isActivePage) {
            onDispose { }
        } else {
            fun isPreparedForActiveStream(): Boolean {
                val expectedUri = resolveExpectedMediaUri(latestActiveStreamUrl)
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
                            val onlineNow = viewModel.isNetworkAvailable()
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
                    isBuffering = false
                }

                override fun onPlayerError(error: PlaybackException) {
                    if (!isPreparedForActiveStream()) return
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
        isOfflineOnlyFeed
    ) {
        if (exoPlayer != null && isActivePage) {
            val stopOneEpActive = pageState.stopAfterOneEp && !isContextFeed && nextFeedVideo != null
            val hasOfflineFolderNext = isOfflineOnlyFeed && nextFeedVideo != null
            val hasNextAdvance = !pageState.loopSingleEpisode && (
                stopOneEpActive ||
                    hasOfflineFolderNext ||
                    (!isOfflineOnlyFeed && viewModel.isNetworkAvailable() && epNum < totalEpisodes) ||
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
        streamExhausted,
        playerBundle,
        epNum
    ) {
        val activeBundle = playerBundle
        val expectedMediaUri = resolveExpectedMediaUri(activeStreamUrl)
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
        if (exoPlayer != null && activeBundle != null && isActivePage && isPagerSettled && !streamExhausted && !activeStreamUrl.isNullOrBlank()) {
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

            val shouldPlayNow = isPlaying && !pageState.isAppLocked
            val videoAlreadyPrepared = lastPreparedUrl == activeStreamUrl &&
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
            val isLocalFile = activeStreamUrl.startsWith("file://")
            if (!isLocalFile) {
                delay(45)
            }

            isBuffering = !isLocalFile
            firstFrameRendered = false
            lastPreparedUrl = activeStreamUrl
            runCatching {
                val initialSeekSec = (resolvedStartPosMs / 1000L).toInt()
                if (initialSeekSec > 0) {
                    appliedIntroSkip = true
                    timelineState.positionSec = initialSeekSec
                    timelineState.positionMs = resolvedStartPosMs
                }
                val startPosMs = resolvedStartPosMs
                val mediaSource = buildAuraMediaSource(
                    streamUrl = activeStreamUrl,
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
        pageState.ccEnabled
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

    LaunchedEffect(isPlaying, pageState.isAppLocked, isActivePage, exoPlayer, activeStreamUrl) {
        if (exoPlayer != null && isActivePage) {
            runCatching {
                val loadedUri = exoPlayer.currentMediaItem?.localConfiguration?.uri?.toString()
                val expectedUri = resolveExpectedMediaUri(activeStreamUrl)
                if (!isPlaying || pageState.isAppLocked) {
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
    LaunchedEffect(isActivePage, video.id, epNum, exoPlayer, bridge) {
        var lastPersistedSec = -1
        while (isActivePage && exoPlayer != null) {
            val pollDelayMs = when {
                !isPlaying -> 700L
                latestHighFreqCcSync -> 120L
                else -> 500L
            }
            delay(pollDelayMs)
            val expectedUri = resolveExpectedMediaUri(latestActiveStreamUrl)
            val currentLoadedUri = runCatching {
                exoPlayer.currentMediaItem?.localConfiguration?.uri?.toString()
            }.getOrNull()
            if (expectedUri.isNullOrBlank() || currentLoadedUri != expectedUri) {
                continue
            }
            val playerDurationMs = runCatching { exoPlayer.duration.coerceAtLeast(0L) }.getOrDefault(0L)
            val playerPosMs = runCatching { exoPlayer.currentPosition.coerceAtLeast(0L) }.getOrDefault(0L)
            val playerBuf = runCatching { (exoPlayer.bufferedPosition.coerceAtLeast(0L)) / 1000L }.getOrDefault(0L)

            val playerDuration = (playerDurationMs / 1000L).coerceAtMost(Int.MAX_VALUE.toLong())
            if (playerDuration > 0L) {
                val durInt = playerDuration.toInt().coerceAtLeast(1)
                val posInt = (playerPosMs / 1000L).coerceIn(0L, durInt.toLong()).toInt()
                val bufInt = playerBuf.coerceIn(0L, durInt.toLong()).toInt()
                if (durInt != timelineState.durationSec) timelineState.durationSec = durInt
                if (bufInt != timelineState.bufferedSec) timelineState.bufferedSec = bufInt
                val manualSeekCooldownActive =
                    lastManualSeekRealtimeMs > 0L &&
                        (android.os.SystemClock.elapsedRealtime() - lastManualSeekRealtimeMs) < 650L
                if (!timelineState.isScrubbing && seekStepFeedback == null && !manualSeekCooldownActive) {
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
            }
        }
    }

    val latestVideoForSave by rememberUpdatedState(video)
    val latestEpForSave by rememberUpdatedState(epNum)
    val latestHadManualSeek by rememberUpdatedState(lastManualSeekRealtimeMs > 0L)
    DisposableEffect(video.id, epNum, isActivePage) {
        onDispose {
            if (isActivePage && timelineState.durationSec > 0 && (timelineState.positionSec > 1 || latestHadManualSeek)) {
                viewModel.recordWatchProgress(
                    video = latestVideoForSave,
                    epNum = latestEpForSave,
                    positionSec = timelineState.positionSec,
                    durationSec = timelineState.durationSec
                )
            }
        }
    }

    // Buffering stall watchdog: automatically advance candidate stream or refresh play token if stalled > 11s
    LaunchedEffect(isBuffering, isPlaying, pageState.isAppLocked, isActivePage, isPagerSettled, activeStreamUrl, streamExhausted, isPlayingOfflineFile) {
        if (exoPlayer != null && isActivePage && isPagerSettled && isPlaying && !pageState.isAppLocked && isBuffering && !streamExhausted && !isPlayingOfflineFile && !activeStreamUrl.isNullOrBlank()) {
            val startPos = runCatching { exoPlayer.currentPosition }.getOrDefault(0L)
            delay(11_000L)
            val currentPos = runCatching { exoPlayer.currentPosition }.getOrDefault(0L)
            val stillBuffering = runCatching { exoPlayer.playbackState == Player.STATE_BUFFERING }.getOrDefault(isBuffering)
            if (stillBuffering && currentPos <= startPos + 200L) {
                val nextIndex = safeFallbackIndex + 1
                if (nextIndex < latestCandidateStreams.size) {
                    lastPreparedUrl = null
                    fallbackIndex = nextIndex
                } else if (!autoRefreshedToken) {
                    autoRefreshedToken = true
                    lastPreparedUrl = null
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
    val latestEpNum by rememberUpdatedState(epNum)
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
            lastPreparedUrl = null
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
                lastPreparedUrl = null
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
                lastPreparedUrl = null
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
                    var cumulativeZoom = 1f
                    var triggeredModeChange = false
                    try {
                        do {
                            val event = awaitPointerEvent()
                            val pressedCount = event.changes.count { it.pressed }
                            if (pressedCount >= 2) {
                                multiTouchGestureActive = true
                                val stepZoom = event.calculateZoom()
                                if (stepZoom.isFinite() && stepZoom > 0f) {
                                    cumulativeZoom *= stepZoom
                                }
                                if (kotlin.math.abs(cumulativeZoom - 1f) > 0.04f) {
                                    event.changes.forEach { if (it.pressed) it.consume() }
                                }
                                if (!triggeredModeChange) {
                                    val currentMode = latestVideoScaleMode
                                    val nextMode = when {
                                        cumulativeZoom >= 1.18f -> when (currentMode) {
                                            VideoScaleMode.FIT -> VideoScaleMode.SHORTS
                                            VideoScaleMode.SHORTS -> VideoScaleMode.FILL
                                            VideoScaleMode.FILL -> null
                                        }
                                        cumulativeZoom <= 0.84f -> when (currentMode) {
                                            VideoScaleMode.FILL -> VideoScaleMode.SHORTS
                                            VideoScaleMode.SHORTS -> VideoScaleMode.FIT
                                            VideoScaleMode.FIT -> null
                                        }
                                        else -> null
                                    }
                                    if (nextMode != null) {
                                        triggeredModeChange = true
                                        haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                        latestOnSetVideoScaleMode(nextMode)
                                    }
                                }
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
                    if (multiTouchGestureActive || currentEvent.changes.count { it.pressed } > 1) {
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
                    if (secondDown == null) {
                        latestHandleCenterPlayPauseToggle()
                    } else {
                        val secondFrac = secondDown.position.x / widthPx
                        val effectiveSide = when {
                            secondFrac < 0.42f -> -1
                            secondFrac > 0.58f -> 1
                            else -> firstSide
                        }
                        when {
                            effectiveSide < 0 -> {
                                haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                latestSeekBySeconds(-10, -1)
                            }
                            effectiveSide > 0 -> {
                                haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                latestSeekBySeconds(10, 1)
                            }
                            else -> {
                                latestHandleCenterPlayPauseToggle()
                            }
                        }
                        withTimeoutOrNull(300L) {
                            waitForUpOrCancellation()
                        }
                    }
                }
            }
    ) {
        // Clipped FrameLayout + centered AspectRatioFrameLayout + opaque TextureView prevents
        // AndroidViewHolder sizing/overflow/z-order glitches inside VerticalPager on Android 14+.
        // Ambient vertical cover backdrop for wide or letterboxed videos so the canvas always feels like YouTube Shorts
        if (firstFrameRendered && (videoAspectRatio > 0.68f || videoScaleMode == VideoScaleMode.FIT)) {
            DecryptingCoverImage(
                coverUrl = video.cover,
                title = video.title,
                seedId = video.id,
                showPlaceholderOverlay = false,
                allowNetwork = !isOfflineOnlyFeed && !isPlayingOfflineFile,
                modifier = Modifier
                    .fillMaxSize()
                    .graphicsLayer { alpha = 0.34f }
                    .zIndex(0f)
            )
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(Color(0xA605070B))
                    .zIndex(0f)
            )
        }

        // Automatically inspect a tiny 48x96 frame sample from TextureView after playback starts
        // to detect and crop out baked-in top/bottom black letterbox bars in vertical videos.
        LaunchedEffect(firstFrameRendered, isActivePage, video.id, epNum, activeTextureViewRef) {
            val tv = activeTextureViewRef
            if (firstFrameRendered && isActivePage && tv != null && !isInPreviewOrRobolectric) {
                val scanDelays = longArrayOf(280L, 950L, 2200L)
                var zeroBarStreak = 0
                for ((idx, waitMs) in scanDelays.withIndex()) {
                    delay(waitMs)
                    val detected = runCatching {
                        if (tv.isAvailable && tv.width > 0 && tv.height > 0) {
                            val sample = tv.getBitmap(48, 96)
                            if (sample != null) {
                                try {
                                    withContext(Dispatchers.Default) {
                                        detectBakedLetterboxZoom(sample)
                                    }
                                } finally {
                                    sample.recycle()
                                }
                            } else 1f
                        } else 1f
                    }.getOrDefault(1f)
                    if (detected > 1.05f) {
                        zeroBarStreak = 0
                        val prevZoom = bakedLetterboxZoom
                        if (kotlin.math.abs(detected - prevZoom) > 0.03f) {
                            bakedLetterboxZoom = detected
                        }
                        if (idx >= 1 && prevZoom > 1.05f && kotlin.math.abs(detected - prevZoom) <= 0.06f) {
                            break
                        }
                    } else if (idx >= 1 && bakedLetterboxZoom > 1.05f) {
                        zeroBarStreak++
                        if (zeroBarStreak >= 2) {
                            bakedLetterboxZoom = 1f
                            break
                        }
                    }
                }
            }
        }

        // Direct GPU Matrix-scaled TextureView inside a full-screen FrameLayout guarantees
        // YouTube Shorts vertical framing on every Android version without AspectRatioFrameLayout glitches.
        if (!isInPreviewOrRobolectric && exoPlayer != null && surfaceActivated) {
            LaunchedEffect(exoPlayer, videoScaleMode) {
                runCatching {
                    exoPlayer.videoScalingMode = if (videoScaleMode == VideoScaleMode.FIT) {
                        C.VIDEO_SCALING_MODE_SCALE_TO_FIT
                    } else {
                        C.VIDEO_SCALING_MODE_SCALE_TO_FIT_WITH_CROPPING
                    }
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
                        scaleMode = videoScaleMode,
                        bakedLetterboxZoom = bakedLetterboxZoom
                    )
                    textureView.addOnLayoutChangeListener { v, left, top, right, bottom, _, _, _, _ ->
                        val w = right - left
                        val h = bottom - top
                        if (w > 0 && h > 0 && v is TextureView) {
                            applyVideoTextureTransform(
                                textureView = v,
                                viewWidth = w,
                                viewHeight = h,
                                rawVideoAspectRatio = holder.videoAspectRatio,
                                scaleMode = holder.scaleMode,
                                bakedLetterboxZoom = holder.bakedLetterboxZoom
                            )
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
                    holder.scaleMode = videoScaleMode
                    holder.bakedLetterboxZoom = bakedLetterboxZoom
                    applyVideoTextureTransform(
                        textureView = textureView,
                        viewWidth = textureView.width.takeIf { it > 0 } ?: container.width,
                        viewHeight = textureView.height.takeIf { it > 0 } ?: container.height,
                        rawVideoAspectRatio = videoAspectRatio,
                        scaleMode = videoScaleMode,
                        bakedLetterboxZoom = bakedLetterboxZoom
                    )
                    val shouldKeepScreenOn = isActivePage && isPlaying && !pageState.isAppLocked
                    if (container.keepScreenOn != shouldKeepScreenOn) {
                        container.keepScreenOn = shouldKeepScreenOn
                    }
                },
                onReset = { container ->
                    val holder = container.tag as? VideoTextureHolder
                    if (holder != null && holder.attachedPlayer === exoPlayer) {
                        runCatching { exoPlayer.clearVideoTextureView(holder.textureView) }
                        holder.attachedPlayer = null
                    }
                    if (activeTextureViewRef === holder?.textureView) {
                        activeTextureViewRef = null
                    }
                    container.keepScreenOn = false
                },
                onRelease = { container ->
                    val holder = container.tag as? VideoTextureHolder
                    if (holder != null && holder.attachedPlayer === exoPlayer) {
                        runCatching { exoPlayer.clearVideoTextureView(holder.textureView) }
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
                allowNetwork = !isOfflineOnlyFeed && !isPlayingOfflineFile,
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
                            val maxVol = audioManager.getStreamMaxVolume(AudioManager.STREAM_MUSIC).coerceAtLeast(1)
                            val drag = awaitVerticalTouchSlopOrCancellation(down.id) { change, overSlop ->
                                change.consume()
                                val curVol = audioManager.getStreamVolume(AudioManager.STREAM_MUSIC)
                                dragFraction = (curVol.toFloat() / maxVol.toFloat()).coerceIn(0f, 1f)
                                dragFraction = (dragFraction - overSlop / 480f).coerceIn(0f, 1f)
                                val targetVol = kotlin.math.round(dragFraction * maxVol).toInt().coerceIn(0, maxVol)
                                runCatching { audioManager.setStreamVolume(AudioManager.STREAM_MUSIC, targetVol, 0) }
                                viewModel.setMuted(targetVol == 0)
                                volumeHudValue = dragFraction
                                volumeHudTick++
                                userInteractionTick++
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
                                        if (dragFraction < 0f) {
                                            dragFraction = audioManager.getStreamVolume(AudioManager.STREAM_MUSIC).toFloat() / maxVol.toFloat()
                                        }
                                        dragFraction = (dragFraction - dy / 480f).coerceIn(0f, 1f)
                                        val targetVol = kotlin.math.round(dragFraction * maxVol).toInt().coerceIn(0, maxVol)
                                        runCatching { audioManager.setStreamVolume(AudioManager.STREAM_MUSIC, targetVol, 0) }
                                        viewModel.setMuted(targetVol == 0)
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

private val PLAYER_CINEMA_SHADOW = Shadow(
    color = Color(0xB3000000),
    offset = Offset(0f, 1.5f),
    blurRadius = 5f
)

private val PLAYER_TIME_SHADOW = Shadow(
    color = Color(0xAA000000),
    offset = Offset(0f, 1f),
    blurRadius = 4f
)

private val PLAYER_TOP_SCRIM_BRUSH = Brush.verticalGradient(
    0.0f to Color.Black.copy(alpha = 0.42f),
    0.45f to Color.Black.copy(alpha = 0.16f),
    1.0f to Color.Transparent
)

private val PLAYER_BOTTOM_SCRIM_BRUSH = Brush.verticalGradient(
    0.0f to Color.Transparent,
    0.38f to Color.Black.copy(alpha = 0.14f),
    0.72f to Color.Black.copy(alpha = 0.44f),
    1.0f to Color.Black.copy(alpha = 0.74f)
)

@Composable
private fun ActivePlayerOverlayLayer(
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
    ccTextSize: com.aurastream.app.data.CcTextSize,
    ccStyle: com.aurastream.app.data.CcStyle,
    ccPosX: Float,
    ccPosY: Float,
    isEditingCcPosition: Boolean,
    subtitleTrack: EpisodeSubtitleTrack?,
    isInPipMode: Boolean,
    pagerOverlayAlpha: Float,
    bridge: ActivePlayerBridge,
    viewModel: AuraViewModel,
    onOpenEpisodes: () -> Unit,
    onOpenComments: () -> Unit,
    onOpenDownload: () -> Unit,
    onOpenMore: () -> Unit,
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

    Box(modifier = modifier) {
        // Feathered multi-stop cinema scrims keep text razor-sharp without darkening the center scene
        if (!isInPipMode && !cleanViewMode && !playbackLocked) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(132.dp)
                    .align(Alignment.TopCenter)
                    .background(PLAYER_TOP_SCRIM_BRUSH)
            )
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(236.dp)
                    .align(Alignment.BottomCenter)
                    .background(PLAYER_BOTTOM_SCRIM_BRUSH)
            )
        }

        // Floating Brightness HUD Pill
        AnimatedVisibility(
            visible = !isInPipMode && brightnessHudValue != null,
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

        // Floating Volume HUD Pill
        AnimatedVisibility(
            visible = !isInPipMode && volumeHudValue != null && brightnessHudValue == null,
            enter = fadeIn(),
            exit = fadeOut(),
            modifier = Modifier
                .align(Alignment.TopCenter)
                .statusBarsPadding()
                .padding(top = 64.dp)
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
                    tint = if (pct == 0) auraColors.danger else auraColors.accent,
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
            val isOfflineNow = offlineEpisodeMissing || !viewModel.isNetworkAvailable()
            Column(
                modifier = Modifier
                    .align(Alignment.Center)
                    .widthIn(max = 290.dp)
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
                if (fallbackOfflineEp != null || hasAnyOfflineEpisodes || offlineEpisodeMissing || (!isOfflineNow && !isPlayingOfflineFile)) {
                    Spacer(modifier = Modifier.height(12.dp))
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        if (!isOfflineNow && !isPlayingOfflineFile && !offlineEpisodeMissing) {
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

        val railBottomPadding = if (isContextFeed) 62.dp else 114.dp
        val bottomDockOffset = if (isContextFeed || playbackLocked || cleanViewMode) 8.dp else 60.dp
        val isActivelyScrubbing = timelineState.isScrubbing
        val chromeIdleAlpha by animateFloatAsState(
            targetValue = when {
                isActivelyScrubbing -> 0.10f
                isOverlayAutoDimmed && isPlaying -> 0.38f
                else -> 1f
            },
            animationSpec = tween(durationMillis = if (isActivelyScrubbing) 140 else 380),
            label = "player_chrome_idle_alpha"
        )
        val effectiveChromeAlpha = (chromeIdleAlpha * pagerOverlayAlpha).coerceIn(0f, 1f)

        if (!isInPipMode && !playbackLocked && !cleanViewMode) {
            // Minimal Borderless Right Action Rail (Fav, Comments, Download, More)
            val isOfflineSaved = verifiedOfflineUrl != null
            val baseCollect = maxOf(video.collectCount, detail?.collectCount ?: 0)
            val baseLikes = maxOf(video.likeCount, detail?.likeCount ?: 0)
            val favCountVal = baseCollect + baseLikes + if (isFav) 1 else 0
            val commentCountVal = maxOf(commentsCount, detail?.commentCount ?: 0, video.commentCount)

            Column(
                modifier = Modifier
                    .align(Alignment.BottomEnd)
                    .navigationBarsPadding()
                    .padding(end = 10.dp, bottom = railBottomPadding)
                    .graphicsLayer { alpha = effectiveChromeAlpha },
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(16.dp)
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
                    activeEpisodeDownload != null -> auraColors.accent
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

        // Draggable / user-positioned YouTube-style real voice-synced English CC overlay (works in Clean View too)
        if (!isInPipMode && ccEnabled && subtitleTrack != null && !isEditingCcPosition) {
            val (clampedCcX, clampedCcY) = VoiceSubtitleEngine.clampCcPosition(ccPosX, ccPosY)
            val isClean = cleanViewMode || playbackLocked
            Box(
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
            ) {
                YouTubeStyleSubtitleOverlay(
                    subtitleTrack = subtitleTrack,
                    timelineState = timelineState,
                    cleanViewMode = isClean,
                    ccTextSize = ccTextSize,
                    ccStyle = ccStyle,
                    modifier = Modifier.align(
                        BiasAlignment(
                            horizontalBias = (clampedCcX * 2f - 1f).coerceIn(-1f, 1f),
                            verticalBias = (clampedCcY * 2f - 1f).coerceIn(-1f, 1f)
                        )
                    )
                )
            }
        }

        // Clean Bottom Editorial Metadata (hidden in Clean View & Lock) + Hairline Scrubber (always active)
        Column(
            modifier = Modifier
                .align(Alignment.BottomStart)
                .fillMaxWidth()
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
                            .border(0.7.dp, auraColors.accent.copy(alpha = 0.55f), RoundedCornerShape(50))
                            .padding(horizontal = 11.dp, vertical = 4.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Default.PlayArrow,
                            contentDescription = null,
                            tint = auraColors.accent,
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

                if (!isInPipMode && !playbackLocked && !cleanViewMode) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(start = 14.dp, end = 72.dp)
                            .graphicsLayer { alpha = effectiveChromeAlpha }
                    ) {
                        val resolvedAuthor = remember(video.author, detail?.author) {
                            val base = detail?.author?.takeIf { it.name.isNotBlank() } ?: video.author
                            base.copy(name = base.name.trim().ifBlank { "AuraStream Studio" })
                        }
                        Row(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Box(
                                contentAlignment = Alignment.CenterStart,
                                modifier = Modifier
                                    .heightIn(min = 48.dp)
                                    .clickable {
                                        bridge.userInteractionTickState.intValue++
                                        val resolvedId = viewModel.resolveAuthorId(resolvedAuthor)
                                        viewModel.pushSubScreen(
                                            SubScreen.CreatorProfile(resolvedAuthor.copy(id = resolvedId))
                                        )
                                    }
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
                            modifier = Modifier.clickable(enabled = videoDescription.isNotBlank()) {
                                bridge.userInteractionTickState.intValue++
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
                                modifier = Modifier.clickable {
                                    bridge.userInteractionTickState.intValue++
                                    descExpanded = false
                                }
                            )
                        }

                        Spacer(modifier = Modifier.height(8.dp))

                        // Single Clean Episodes Entry Pill with >=48dp accessible hit target
                        Box(
                            contentAlignment = Alignment.CenterStart,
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
                                    .background(Color(0x52090D16))
                                    .border(0.6.dp, Color.White.copy(alpha = 0.16f), RoundedCornerShape(10.dp))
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
                                    text = "EP $epNum / $totalEpisodes · Episodes",
                                    style = MaterialTheme.typography.labelLarge,
                                    fontSize = 12.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    color = overlayFg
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
                            .graphicsLayer { alpha = pagerOverlayAlpha }
                    )
                }
        }
    }
}

@Composable
private fun YouTubeStyleSubtitleOverlay(
    subtitleTrack: EpisodeSubtitleTrack,
    timelineState: PlaybackTimelineState,
    cleanViewMode: Boolean,
    ccTextSize: com.aurastream.app.data.CcTextSize = com.aurastream.app.data.CcTextSize.MEDIUM,
    ccStyle: com.aurastream.app.data.CcStyle = com.aurastream.app.data.CcStyle.STUDIO,
    modifier: Modifier = Modifier
) {
    val auraColors = LocalAuraColors.current
    val activePosMs = if (timelineState.isScrubbing) {
        timelineState.scrubPreviewSec.toLong() * 1000L
    } else {
        timelineState.positionMs
    }
    val activeCue = remember(subtitleTrack.cues, activePosMs) {
        VoiceSubtitleEngine.findActiveCue(subtitleTrack.cues, activePosMs)
    }

    val captionText: String? = when {
        activeCue != null -> activeCue.text
        subtitleTrack.isGenerating && subtitleTrack.cues.isEmpty() -> {
            val langPart = subtitleTrack.detectedLanguage.takeIf { it.isNotBlank() }
            if (langPart != null) {
                "Detected $langPart · Translating to English CC"
            } else {
                "Detecting voice language for English CC"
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
                ccStyle == com.aurastream.app.data.CcStyle.CINEMA -> Color.Transparent
                ccStyle == com.aurastream.app.data.CcStyle.HIGH_CONTRAST -> Color(0xFA000000)
                else -> Color(0xD6090B10)
            }
            val pillBorder = when {
                statusOnly -> BorderStroke(0.6.dp, Color.White.copy(alpha = 0.16f))
                ccStyle == com.aurastream.app.data.CcStyle.CINEMA -> null
                ccStyle == com.aurastream.app.data.CcStyle.HIGH_CONTRAST -> BorderStroke(0.9.dp, Color(0x66FACC15))
                else -> BorderStroke(0.6.dp, Color.White.copy(alpha = 0.14f))
            }
            val cueTextColor = when {
                statusOnly -> Color.White.copy(alpha = 0.92f)
                ccStyle == com.aurastream.app.data.CcStyle.HIGH_CONTRAST -> Color(0xFFFACC15)
                ccStyle == com.aurastream.app.data.CcStyle.CINEMA -> Color(0xFFFFFDF7)
                else -> Color.White
            }
            val cueShadow = when {
                statusOnly -> PLAYER_CINEMA_SHADOW
                ccStyle == com.aurastream.app.data.CcStyle.CINEMA -> Shadow(
                    color = Color(0xFA000000),
                    offset = Offset(0f, 2f),
                    blurRadius = 10f
                )
                ccStyle == com.aurastream.app.data.CcStyle.HIGH_CONTRAST -> null
                else -> PLAYER_CINEMA_SHADOW
            }
            Box(
                modifier = Modifier
                    .widthIn(max = 368.dp)
                    .clip(RoundedCornerShape(if (statusOnly) 50 else 8))
                    .background(pillBg)
                    .then(
                        if (pillBorder != null) {
                            Modifier.border(pillBorder, RoundedCornerShape(if (statusOnly) 50 else 8))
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
private fun CcPositionEditorOverlay(
    initialX: Float,
    initialY: Float,
    ccTextSize: com.aurastream.app.data.CcTextSize,
    ccStyle: com.aurastream.app.data.CcStyle,
    previewText: String?,
    bottomDockOffset: androidx.compose.ui.unit.Dp,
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
    var wasSnappedCenter by remember { mutableStateOf(kotlin.math.abs(clampedInitX - 0.50f) < 0.005f) }
    var previewSize by remember { mutableStateOf(IntSize.Zero) }

    BackHandler {
        onSave(draftX, draftY)
    }

    val isSnappedCenter = kotlin.math.abs(draftX - 0.50f) < 0.005f
    val sampleCaption = previewText?.takeIf { it.isNotBlank() }
        ?: "Drag anywhere to move captions\nRelease to place your English CC"

    Box(
        modifier = modifier
            .background(Color(0x66060912))
            .testTag("cc_pos_editor_overlay")
    ) {
        // Subtle alignment guide crosshair so users can center captions cleanly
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

        // Safe-area interactive drag canvas matching ActivePlayerOverlayLayer's exact caption bounds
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
                            val snapped = kotlin.math.abs(nextRawX - 0.50f) < 0.025f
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
                com.aurastream.app.data.CcStyle.CINEMA -> Color(0x52000000)
                com.aurastream.app.data.CcStyle.HIGH_CONTRAST -> Color(0xFA000000)
                com.aurastream.app.data.CcStyle.STUDIO -> Color(0xE008080A)
            }
            val previewTextColor = when (ccStyle) {
                com.aurastream.app.data.CcStyle.HIGH_CONTRAST -> Color(0xFFFACC15)
                com.aurastream.app.data.CcStyle.CINEMA -> Color(0xFFFFFDF7)
                com.aurastream.app.data.CcStyle.STUDIO -> Color.White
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
                            shadow = if (ccStyle == com.aurastream.app.data.CcStyle.HIGH_CONTRAST) null else PLAYER_CINEMA_SHADOW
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

        // Top Floating Control Bar (Quick Presets + Center, Reset, Done)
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
                    val activePreset = kotlin.math.abs(draftX - px) < 0.03f && kotlin.math.abs(draftY - py) < 0.04f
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

@Composable
private fun PausedTransportOverlay(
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
            contentDescription = "Play video",
            tint = Color.White,
            modifier = Modifier.size(38.dp)
        )
    }
}

@Composable
private fun PlayerTimelineOverlay(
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
    isExpanded: Boolean,
    accentColor: Color,
    onScrubStart: (Int) -> Unit,
    onScrubChange: (Int) -> Unit,
    onScrubEnd: (Int) -> Unit,
    modifier: Modifier = Modifier,
    interactive: Boolean = true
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

    var latestDragSec by remember { mutableIntStateOf(positionSec) }

    val latestCanScrub by rememberUpdatedState(canScrub)
    val latestDuration by rememberUpdatedState(safeDuration)
    val latestOnScrubStart by rememberUpdatedState(onScrubStart)
    val latestOnScrubChange by rememberUpdatedState(onScrubChange)
    val latestOnScrubEnd by rememberUpdatedState(onScrubEnd)
    val scrubHaptic = LocalHapticFeedback.current

    val inactiveTrackColor = Color.White.copy(alpha = if (enabled) 0.22f else 0.12f)
    val bufferedTrackColor = Color.White.copy(alpha = 0.36f)
    val activeTrackColor = Color.White.copy(alpha = if (isExpanded) 0.96f else 0.88f)

    Box(
        modifier = modifier
            .height(48.dp)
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
                    latestDragSec = currentSec
                    latestOnScrubStart(currentSec)

                    try {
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
                                if (nextSec / 5 != currentSec / 5 || nextSec == 0 || nextSec == latestDuration) {
                                    scrubHaptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                }
                                currentSec = nextSec
                                latestDragSec = nextSec
                                latestOnScrubChange(nextSec)
                            }
                        }
                    } finally {
                        scrubHaptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                        latestOnScrubEnd(currentSec)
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

@Composable
private fun CleanRailAction(
    icon: ImageVector,
    label: String,
    tint: Color,
    testTag: String,
    bounceKey: Boolean = false,
    onClick: () -> Unit
) {
    val labelColor = Color.White.copy(alpha = 0.94f)
    val railShadow = Shadow(color = Color(0xC0000000), offset = Offset(0f, 1.5f), blurRadius = 5f)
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
                .size(34.dp)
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
                    .offset(y = 1.5.dp)
                    .size(28.dp)
            )
            Icon(
                imageVector = icon,
                contentDescription = label,
                tint = tint,
                modifier = Modifier.size(28.dp)
            )
        }
        Spacer(modifier = Modifier.height(2.dp))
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

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun EpisodesBottomSheet(
    video: VideoCard,
    currentEp: Int,
    totalEpisodesOverride: Int = 0,
    detail: Detail?,
    offlineEpisodes: List<OfflineEpisode>,
    history: List<WatchProgress> = emptyList(),
    relatedVideos: List<VideoCard> = emptyList(),
    isLoadingRelated: Boolean = false,
    activeDownloadEpisodeSet: Set<Int> = emptySet(),
    isReminded: Boolean = false,
    onToggleReminder: () -> Unit = {},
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
    var reverseOrder by remember(video.id) { mutableStateOf(false) }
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
    val watchedProgressByEp = remember(history, video.id) {
        history
            .filter { it.id == video.id && it.dur > 0 && it.t > 0 }
            .associate { item ->
                item.ep to (item.t.toFloat() / item.dur.toFloat()).coerceIn(0f, 1f)
            }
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
                    val isDramaFinished = video.isFinished || (detail?.isFinished == true)
                    Text(
                        text = buildString {
                            append(if (isDramaFinished) "Completed · All $total Episodes" else "Updating · $total Episodes")
                            if (downloadedEpSet.isNotEmpty()) {
                                append(" · ${downloadedEpSet.size} offline")
                            }
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = auraColors.textMuted
                    )
                    if (onOpenCreator != null) {
                        Spacer(modifier = Modifier.height(2.dp))
                        Box(
                            contentAlignment = Alignment.CenterStart,
                            modifier = Modifier
                                .heightIn(min = 48.dp)
                                .clip(RoundedCornerShape(8.dp))
                                .clickable { onOpenCreator(sheetCreator) }
                                .padding(horizontal = 2.dp, vertical = 4.dp)
                                .testTag("episodes_sheet_creator_link")
                        ) {
                            Text(
                                text = "@${sheetCreator.name} · View Creator Profile",
                                style = MaterialTheme.typography.labelSmall,
                                fontWeight = FontWeight.SemiBold,
                                color = auraColors.accent
                            )
                        }
                    }
                }
                Spacer(modifier = Modifier.width(6.dp))
                Row(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    IconButton(
                        onClick = onToggleReminder,
                        modifier = Modifier
                            .size(48.dp)
                            .clip(CircleShape)
                            .background(if (isReminded) auraColors.accentSoft else auraColors.surface2)
                            .border(
                                width = 0.9.dp,
                                color = if (isReminded) auraColors.accent else auraColors.borderSubtle,
                                shape = CircleShape
                            )
                            .testTag("episodes_sheet_reminder_toggle")
                    ) {
                        Icon(
                            imageVector = if (isReminded) Icons.Default.NotificationsActive else Icons.Default.NotificationsNone,
                            contentDescription = if (isReminded) "Disable episode release reminder" else "Remind me of new episodes",
                            tint = if (isReminded) auraColors.accent else auraColors.textSecondary,
                            modifier = Modifier.size(20.dp)
                        )
                    }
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
                    Surface(
                        onClick = { activeTab = idx },
                        shape = RoundedCornerShape(9.dp),
                        color = if (selected) {
                            if (auraColors.isDark) auraColors.accent else Color.White
                        } else {
                            Color.Transparent
                        },
                        shadowElevation = if (selected && !auraColors.isDark) 1.5.dp else 0.dp,
                        modifier = Modifier
                            .weight(1f)
                            .heightIn(min = 48.dp)
                            .testTag(if (idx == 0) "episodes_tab_episodes" else "episodes_tab_related")
                    ) {
                        Box(
                            contentAlignment = Alignment.Center,
                            modifier = Modifier.padding(horizontal = 6.dp, vertical = 8.dp)
                        ) {
                            Text(
                                text = label,
                                style = MaterialTheme.typography.labelLarge,
                                fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                                color = when {
                                    selected && auraColors.isDark -> auraColors.onAccent
                                    selected -> auraColors.accent
                                    else -> auraColors.textSecondary
                                },
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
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
                                contentAlignment = Alignment.Center,
                                modifier = Modifier
                                    .heightIn(min = 48.dp)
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

                if (chunkCount > 1 || total > 1) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(bottom = 10.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        if (chunkCount > 1) {
                            val chunkIndices = remember(chunkCount, reverseOrder) {
                                if (reverseOrder) (chunkCount - 1 downTo 0).toList()
                                else (0 until chunkCount).toList()
                            }
                            Row(
                                modifier = Modifier
                                    .weight(1f)
                                    .horizontalScroll(rememberScrollState()),
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                chunkIndices.forEach { chunk ->
                                    val startEpChunk = chunk * chunkSize + 1
                                    val endEpChunk = ((chunk + 1) * chunkSize).coerceAtMost(total)
                                    val selected = selectedChunk == chunk
                                    FilterChip(
                                        selected = selected,
                                        onClick = { selectedChunk = chunk },
                                        label = {
                                            Text(
                                                text = if (reverseOrder) "$endEpChunk-$startEpChunk" else "$startEpChunk-$endEpChunk",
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
                        } else {
                            Text(
                                text = if (reverseOrder) "Order: Latest First" else "Order: Episode 1 First",
                                style = MaterialTheme.typography.labelMedium,
                                color = auraColors.textMuted,
                                modifier = Modifier.weight(1f)
                            )
                        }
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(4.dp),
                            modifier = Modifier
                                .heightIn(min = 48.dp)
                                .clip(RoundedCornerShape(10.dp))
                                .background(if (reverseOrder) auraColors.accentSoft else auraColors.surface2)
                                .border(
                                    0.75.dp,
                                    if (reverseOrder) auraColors.accent.copy(alpha = 0.6f) else auraColors.borderSubtle,
                                    RoundedCornerShape(10.dp)
                                )
                                .clickable {
                                    val nextReverse = !reverseOrder
                                    reverseOrder = nextReverse
                                    if (chunkCount > 1) {
                                        selectedChunk = if (nextReverse) {
                                            chunkCount - 1
                                        } else {
                                            ((currentEp - 1) / chunkSize).coerceIn(0, chunkCount - 1)
                                        }
                                    }
                                }
                                .padding(horizontal = 10.dp, vertical = 6.dp)
                                .testTag("episodes_sort_order_button")
                        ) {
                            Icon(
                                imageVector = Icons.Default.SwapVert,
                                contentDescription = if (reverseOrder) "Sort ascending 1 to $total" else "Sort descending $total to 1",
                                tint = if (reverseOrder) auraColors.accent else auraColors.textSecondary,
                                modifier = Modifier.size(16.dp)
                            )
                            Text(
                                text = if (reverseOrder) "$total-1" else "1-$total",
                                fontFamily = JetBrainsMono,
                                fontSize = 11.sp,
                                fontWeight = FontWeight.Bold,
                                color = if (reverseOrder) auraColors.accent else auraColors.textPrimary
                            )
                        }
                    }
                }

                val startEp = selectedChunk * chunkSize + 1
                val endEp = ((selectedChunk + 1) * chunkSize).coerceAtMost(total)
                val episodesInChunk = if (reverseOrder) (endEp downTo startEp).toList() else (startEp..endEp).toList()
                val epGridState = rememberLazyGridState()
                LaunchedEffect(selectedChunk, currentEp, reverseOrder, episodesInChunk.size) {
                    val idx = episodesInChunk.indexOf(currentEp)
                    if (idx >= 0) {
                        epGridState.scrollToItem((idx - 5).coerceAtLeast(0))
                    } else {
                        epGridState.scrollToItem(0)
                    }
                }

                // Clean One-Tap Prev / Next Bar inside Episodes Sheet (keeps the video canvas pure)
                if (total > 1) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(bottom = 10.dp)
                            .clip(RoundedCornerShape(12.dp))
                            .background(auraColors.surface2)
                            .border(0.7.dp, auraColors.borderSubtle, RoundedCornerShape(12.dp))
                            .padding(horizontal = 12.dp, vertical = 8.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = "Now Playing · EP $currentEp / $total",
                            style = MaterialTheme.typography.labelLarge,
                            fontWeight = FontWeight.SemiBold,
                            color = auraColors.textPrimary
                        )
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            val canPrev = currentEp > 1
                            val canNext = currentEp < total
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                modifier = Modifier
                                    .heightIn(min = 48.dp)
                                    .clip(RoundedCornerShape(8.dp))
                                    .background(if (canPrev) auraColors.surface1 else Color.Transparent)
                                    .border(
                                        0.7.dp,
                                        if (canPrev) auraColors.borderSubtle else auraColors.borderSubtle.copy(alpha = 0.4f),
                                        RoundedCornerShape(8.dp)
                                    )
                                    .clickable(enabled = canPrev) { onSelectEpisode(currentEp - 1) }
                                    .padding(horizontal = 12.dp, vertical = 6.dp)
                                    .testTag("episodes_sheet_prev_button")
                            ) {
                                Icon(
                                    imageVector = Icons.Default.SkipPrevious,
                                    contentDescription = "Previous episode",
                                    tint = if (canPrev) auraColors.textPrimary else auraColors.textMuted.copy(alpha = 0.45f),
                                    modifier = Modifier.size(15.dp)
                                )
                                Spacer(modifier = Modifier.width(3.dp))
                                Text(
                                    text = "Prev",
                                    style = MaterialTheme.typography.labelSmall,
                                    fontWeight = FontWeight.SemiBold,
                                    color = if (canPrev) auraColors.textPrimary else auraColors.textMuted.copy(alpha = 0.45f)
                                )
                            }
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                modifier = Modifier
                                    .heightIn(min = 48.dp)
                                    .clip(RoundedCornerShape(8.dp))
                                    .background(if (canNext) auraColors.accent else Color.Transparent)
                                    .border(
                                        0.7.dp,
                                        if (canNext) auraColors.accent else auraColors.borderSubtle.copy(alpha = 0.4f),
                                        RoundedCornerShape(8.dp)
                                    )
                                    .clickable(enabled = canNext) { onSelectEpisode(currentEp + 1) }
                                    .padding(horizontal = 12.dp, vertical = 6.dp)
                                    .testTag("episodes_sheet_next_button")
                            ) {
                                Text(
                                    text = "Next",
                                    style = MaterialTheme.typography.labelSmall,
                                    fontWeight = FontWeight.Bold,
                                    color = if (canNext) auraColors.onAccent else auraColors.textMuted.copy(alpha = 0.45f)
                                )
                                Spacer(modifier = Modifier.width(3.dp))
                                Icon(
                                    imageVector = Icons.Default.SkipNext,
                                    contentDescription = "Next episode",
                                    tint = if (canNext) auraColors.onAccent else auraColors.textMuted.copy(alpha = 0.45f),
                                    modifier = Modifier.size(15.dp)
                                )
                            }
                        }
                    }
                }

                LazyVerticalGrid(
                    columns = GridCells.Fixed(5),
                    state = epGridState,
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(max = 320.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    items(episodesInChunk, key = { it }) { ep ->
                        val isCurrent = ep == currentEp
                        val isDownloaded = downloadedEpSet.contains(ep)
                        val durSec = epDurationByNum[ep] ?: 0
                        val watchedFrac = watchedProgressByEp[ep] ?: 0f
                        val isCompleted = watchedFrac >= 0.90f
                        Box(
                            modifier = Modifier
                                .height(if (durSec > 0) 52.dp else 48.dp)
                                .clip(RoundedCornerShape(10.dp))
                                .background(
                                    when {
                                        isCurrent -> auraColors.accent
                                        isCompleted -> auraColors.surface2.copy(alpha = 0.72f)
                                        else -> auraColors.surface2
                                    }
                                )
                                .border(
                                    width = 1.dp,
                                    color = when {
                                        isCurrent -> auraColors.accent
                                        isDownloaded -> auraColors.success
                                        else -> auraColors.borderSubtle
                                    },
                                    shape = RoundedCornerShape(10.dp)
                                )
                                .clickable { onSelectEpisode(ep) }
                                .testTag("ep_cell_$ep"),
                            contentAlignment = Alignment.Center
                        ) {
                            Column(
                                horizontalAlignment = Alignment.CenterHorizontally,
                                modifier = Modifier.padding(bottom = if (watchedFrac > 0.02f) 3.dp else 0.dp)
                            ) {
                                Text(
                                    text = ep.toString(),
                                    fontFamily = JetBrainsMono,
                                    fontWeight = FontWeight.Bold,
                                    fontSize = 13.sp,
                                    color = when {
                                        isCurrent -> auraColors.onAccent
                                        isCompleted -> auraColors.textMuted
                                        else -> auraColors.textPrimary
                                    }
                                )
                                if (durSec > 0) {
                                    Text(
                                        text = formatDurationSec(durSec),
                                        fontFamily = JetBrainsMono,
                                        fontSize = 9.sp,
                                        color = if (isCurrent) auraColors.onAccent.copy(alpha = 0.85f) else auraColors.textMuted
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
                                        .background(if (isCurrent) auraColors.onAccent else auraColors.success)
                                )
                            }
                            if (watchedFrac > 0.02f) {
                                Box(
                                    modifier = Modifier
                                        .align(Alignment.BottomStart)
                                        .fillMaxWidth()
                                        .height(3.dp)
                                        .background(
                                            if (isCurrent) auraColors.onAccent.copy(alpha = 0.25f)
                                            else auraColors.borderSubtle.copy(alpha = 0.5f)
                                        )
                                ) {
                                    Box(
                                        modifier = Modifier
                                            .fillMaxWidth(watchedFrac.coerceIn(0.08f, 1f))
                                            .fillMaxHeight()
                                            .background(if (isCurrent) auraColors.onAccent else auraColors.accent)
                                    )
                                }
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
                        (siblingSeasons + otherRelated).distinctBy { it.id }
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
    val translationVersion by HybridDramaTranslator.translationVersion.collectAsStateWithLifecycle()
    val dedupedComments = remember(comments) { comments.distinctBy { it.id } }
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
                .imePadding()
                .padding(horizontal = 16.dp)
                .padding(bottom = 24.dp)
        ) {
            Text(
                text = "Comments (${dedupedComments.size})",
                style = MaterialTheme.typography.titleLarge,
                color = auraColors.textPrimary
            )
            Spacer(modifier = Modifier.height(12.dp))

            if (dedupedComments.isEmpty()) {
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
                        .weight(1f, fill = false)
                        .heightIn(max = 320.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                items(dedupedComments, key = { it.id }) { item ->
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(12.dp))
                            .background(auraColors.surface2)
                            .padding(12.dp),
                        verticalAlignment = Alignment.Top
                    ) {
                        val displayNickname = remember(item.nickname, translationVersion) {
                            DramaTranslator.formatDramaAuthor(item.nickname).ifBlank { "Viewer" }
                        }
                        val displayTime = remember(item.time, translationVersion) {
                            DramaTranslator.formatRelativeTime(item.time)
                        }
                        val displayCommentText = remember(item.text, translationVersion) {
                            DramaTranslator.formatCommentText(item.text).ifBlank { item.text }
                        }
                        Box(
                            modifier = Modifier
                                .size(34.dp)
                                .clip(CircleShape)
                                .background(auraColors.accentSoft),
                            contentAlignment = Alignment.Center
                        ) {
                            Text(
                                text = displayNickname.take(2).uppercase(),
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
                                    text = displayNickname,
                                    style = MaterialTheme.typography.labelLarge,
                                    color = auraColors.textPrimary
                                )
                                Text(
                                    text = "· $displayTime",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = auraColors.textMuted
                                )
                            }
                            Spacer(modifier = Modifier.height(4.dp))
                            Text(
                                text = displayCommentText,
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
                    modifier = Modifier
                        .heightIn(min = 48.dp)
                        .testTag("post_comment_button")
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
    val selectedQuality = defaultQuality
    val qualityShortLabel = when (selectedQuality) {
        DownloadQuality.HEVC -> "HEVC Saver"
        DownloadQuality.STANDARD -> "Standard HD"
        DownloadQuality.AUTO -> "Auto HD"
    }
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

    var freeBytes by remember { mutableStateOf<Long?>(null) }
    LaunchedEffect(context, offlineEpisodes.size, activeDownloads.size) {
        freeBytes = withContext(Dispatchers.IO) {
            AuraRepository.queryDeviceStorageInfo(context)?.freeBytes ?: -1L
        }
    }
    val measuredFreeBytes = freeBytes?.takeIf { it >= 0L }
    val capacityCount = remember(measuredFreeBytes, offlineEpisodes, selectedQuality) {
        measuredFreeBytes?.let {
            AuraRepository.calculateDownloadableEpisodeCount(it, selectedQuality, offlineEpisodes)
        }
    }
    val isLowStorage = capacityCount != null && capacityCount <= 0
    val exceedsCapacity = capacityCount != null && validSelected.size > capacityCount && capacityCount > 0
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
                    modifier = Modifier
                        .heightIn(min = 48.dp)
                        .testTag("top_batch_download_button")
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
                    text = when {
                        freeBytes == null -> "Checking phone storage..."
                        measuredFreeBytes == null -> "Phone free: unavailable"
                        else -> "Phone free: ${formatBytes(measuredFreeBytes)} · Fits ~${capacityCount ?: 0} episodes"
                    },
                    style = MaterialTheme.typography.labelLarge,
                    fontWeight = FontWeight.Bold,
                    color = if (isLowStorage) auraColors.danger else auraColors.textPrimary
                )
                Text(
                    text = when {
                        freeBytes == null -> "$qualityShortLabel active · Measuring available phone space"
                        isLowStorage -> "Storage critically low (<50 MB reserve) · Free space to download"
                        exceedsCapacity -> "Selection (${validSelected.size}) exceeds free space · Up to ${capacityCount ?: 0} eps will queue"
                        validSelected.isNotEmpty() -> "$qualityShortLabel active · ${validSelected.size} selected ready to download"
                        else -> "$qualityShortLabel active · ${downloadableEpisodes.size} remaining episodes ready to download"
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
                    val fitCount = capacityCount ?: 0
                    if (fitCount > 0 && downloadableEpisodes.size > fitCount) {
                        TextButton(onClick = { selectedEpisodes = downloadableEpisodes.take(fitCount).toSet() }) {
                            Text("Fits ($fitCount)")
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
                items(initialRange, key = { it }) { ep ->
                    val alreadySaved = offlineEpisodes.any { it.videoId == video.id && it.epNum == ep }
                    val inProgress = activeDownloads.containsKey("${video.id}:$ep")
                    val chosen = validSelected.contains(ep)

                    Box(
                        modifier = Modifier
                            .height(48.dp)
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
                            color = if (chosen && !alreadySaved && !inProgress) auraColors.onAccent else auraColors.textPrimary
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
                        .heightIn(min = 48.dp)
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
                        .heightIn(min = 48.dp)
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
    epNum: Int,
    isOfflineDownloaded: Boolean,
    isFullyCached: Boolean,
    subtitleTrack: EpisodeSubtitleTrack?,
    onRetrySubtitles: () -> Unit,
    onEditCcPosition: () -> Unit,
    onOpenApiKeys: () -> Unit,
    videoScaleMode: VideoScaleMode,
    onSetVideoScaleMode: (VideoScaleMode) -> Unit,
    onEnterCleanView: () -> Unit,
    onShareDrama: () -> Unit,
    uiState: AuraUiState,
    viewModel: AuraViewModel,
    onDismiss: () -> Unit
) {
    val auraColors = LocalAuraColors.current
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val isWatchLater = uiState.watchLater.contains(video.id)
    val isReminded = uiState.episodeReminders.any { it.videoId == video.id }
    val activeSleepMin = (uiState.sleepTimerRemainingSec + 59) / 60
    var showAdvancedOptions by remember {
        mutableStateOf(
            uiState.stopAfterOneEp ||
                uiState.loopSingleEpisode ||
                uiState.autoSkipIntroSec > 0 ||
                uiState.sleepTimerRemainingSec > 0
        )
    }

    val sectionBg = if (auraColors.isDark) auraColors.surface2.copy(alpha = 0.65f) else Color(0xFFF6F7FA)
    val trackBg = if (auraColors.isDark) auraColors.surface1.copy(alpha = 0.85f) else Color(0xFFE9EDF5)
    val subtleDivider = auraColors.borderSubtle.copy(alpha = 0.45f)

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = auraColors.surface1,
        contentColor = auraColors.textPrimary
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .navigationBarsPadding()
                .padding(horizontal = 16.dp)
                .padding(bottom = 22.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            // Sheet Title Bar
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = "Playback Options",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold,
                    color = auraColors.textPrimary
                )
                IconButton(
                    onClick = onDismiss,
                    modifier = Modifier.size(48.dp)
                ) {
                    Icon(
                        imageVector = Icons.Default.Close,
                        contentDescription = "Close",
                        tint = auraColors.textMuted,
                        modifier = Modifier.size(20.dp)
                    )
                }
            }

            // 1. Circular Tonal Quick Actions Row (Clean View, Watch Later, Remind, Share)
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceEvenly
            ) {
                MoreQuickActionTile(
                    icon = if (uiState.playbackLocked) Icons.Default.Visibility else Icons.Default.VisibilityOff,
                    label = if (uiState.playbackLocked) "Exit Clean" else "Clean View",
                    highlighted = uiState.playbackLocked,
                    testTag = "clean_mode_toggle_button",
                    onClick = onEnterCleanView,
                    modifier = Modifier.weight(1f)
                )
                MoreQuickActionTile(
                    icon = if (isWatchLater) Icons.Default.BookmarkAdded else Icons.Default.WatchLater,
                    label = if (isWatchLater) "Saved" else "Watch Later",
                    highlighted = isWatchLater,
                    testTag = "more_watch_later_button",
                    onClick = {
                        viewModel.toggleWatchLater(video)
                        onDismiss()
                    },
                    modifier = Modifier.weight(1f)
                )
                MoreQuickActionTile(
                    icon = if (isReminded) Icons.Default.NotificationsActive else Icons.Default.NotificationsNone,
                    label = if (isReminded) "Reminding" else "Remind",
                    highlighted = isReminded,
                    testTag = "more_episode_reminder_button",
                    onClick = {
                        viewModel.toggleEpisodeReminder(video, uiState.detailCache[video.id])
                        onDismiss()
                    },
                    modifier = Modifier.weight(1f)
                )
                MoreQuickActionTile(
                    icon = Icons.Default.Share,
                    label = "Share",
                    highlighted = false,
                    testTag = "more_share_button",
                    onClick = onShareDrama,
                    modifier = Modifier.weight(1f)
                )
            }

            // 2. Unified Playback & Display Card (single-row segmented tracks — zero orphan wraps)
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(18.dp))
                    .background(sectionBg)
                    .padding(14.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                // Playback Speed (All 6 options fit cleanly on ONE row)
                Column(verticalArrangement = Arrangement.spacedBy(7.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = "Playback Speed",
                            style = MaterialTheme.typography.labelLarge,
                            fontWeight = FontWeight.SemiBold,
                            color = auraColors.textPrimary
                        )
                        Text(
                            text = "${uiState.playbackSpeed}x",
                            fontFamily = JetBrainsMono,
                            fontSize = 11.5.sp,
                            fontWeight = FontWeight.Bold,
                            color = auraColors.accent
                        )
                    }
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(12.dp))
                            .background(trackBg)
                            .padding(3.dp),
                        horizontalArrangement = Arrangement.spacedBy(2.dp)
                    ) {
                        listOf(0.5f, 0.75f, 1.0f, 1.25f, 1.5f, 2.0f).forEach { speed ->
                            val selected = uiState.playbackSpeed == speed
                            val labelText = when (speed) {
                                1.0f -> "1x"
                                2.0f -> "2x"
                                else -> "${speed}x"
                            }
                            MoreSegmentedOption(
                                label = labelText,
                                selected = selected,
                                monospace = true,
                                onClick = { viewModel.setPlaybackSpeed(speed) },
                                modifier = Modifier.weight(1f)
                            )
                        }
                    }
                }

                HorizontalDivider(color = subtleDivider, thickness = 0.6.dp)

                // Quality (Balanced 3-way segmented bar)
                Column(verticalArrangement = Arrangement.spacedBy(7.dp)) {
                    Text(
                        text = "Quality",
                        style = MaterialTheme.typography.labelLarge,
                        fontWeight = FontWeight.SemiBold,
                        color = auraColors.textPrimary
                    )
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(12.dp))
                            .background(trackBg)
                            .padding(3.dp),
                        horizontalArrangement = Arrangement.spacedBy(3.dp)
                    ) {
                        listOf(
                            StreamQualityMode.AUTO to "Auto",
                            StreamQualityMode.HIGH to "HD",
                            StreamQualityMode.DATA_SAVER to "Saver"
                        ).forEach { (mode, label) ->
                            MoreSegmentedOption(
                                label = label,
                                selected = uiState.streamQualityMode == mode,
                                onClick = { viewModel.setStreamQualityMode(mode) },
                                modifier = Modifier
                                    .weight(1f)
                                    .testTag("quality_${mode.name.lowercase()}")
                            )
                        }
                    }
                }

                HorizontalDivider(color = subtleDivider, thickness = 0.6.dp)

                // Screen Fit (Balanced 3-way segmented bar)
                Column(verticalArrangement = Arrangement.spacedBy(7.dp)) {
                    Text(
                        text = "Screen Fit",
                        style = MaterialTheme.typography.labelLarge,
                        fontWeight = FontWeight.SemiBold,
                        color = auraColors.textPrimary
                    )
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(12.dp))
                            .background(trackBg)
                            .padding(3.dp),
                        horizontalArrangement = Arrangement.spacedBy(3.dp)
                    ) {
                        listOf(
                            Triple(VideoScaleMode.SHORTS, "Shorts", "aspect_shorts_chip"),
                            Triple(VideoScaleMode.FILL, "Fill", "aspect_fill_chip"),
                            Triple(VideoScaleMode.FIT, "Fit", "aspect_fit_chip")
                        ).forEach { (mode, label, tag) ->
                            MoreSegmentedOption(
                                label = label,
                                selected = videoScaleMode == mode,
                                onClick = { onSetVideoScaleMode(mode) },
                                modifier = Modifier
                                    .weight(1f)
                                    .testTag(tag)
                            )
                        }
                    }
                }
            }

            // 3. Dedicated English Closed Captions Card (clean segmented Size & Style + crisp utility row)
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(18.dp))
                    .background(sectionBg)
                    .padding(14.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(
                        modifier = Modifier
                            .weight(1f)
                            .padding(end = 10.dp),
                        verticalArrangement = Arrangement.spacedBy(2.dp)
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(7.dp)
                        ) {
                            Text(
                                text = "English CC",
                                style = MaterialTheme.typography.labelLarge,
                                fontWeight = FontWeight.Bold,
                                color = auraColors.textPrimary
                            )
                            val detectedLang = subtitleTrack?.detectedLanguage?.takeIf { it.isNotBlank() }
                            val badgeLabel = when {
                                detectedLang != null -> detectedLang
                                isOfflineDownloaded && subtitleTrack?.isFromOfflineBundle == true -> "Offline"
                                else -> "Voice Auto"
                            }
                            Surface(
                                shape = RoundedCornerShape(6.dp),
                                color = auraColors.accentSoft
                            ) {
                                Text(
                                    text = badgeLabel,
                                    fontFamily = JetBrainsMono,
                                    fontSize = 10.sp,
                                    fontWeight = FontWeight.Bold,
                                    color = auraColors.accent,
                                    modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                                )
                            }
                        }
                        val ccStatusText = when {
                            !uiState.ccEnabled -> "Off · Enable to auto-translate spoken audio"
                            subtitleTrack == null -> "Waiting for audio track..."
                            subtitleTrack.isGenerating -> {
                                val chunkProgress = if (subtitleTrack.totalChunks > 0) {
                                    " (${subtitleTrack.completedChunks}/${subtitleTrack.totalChunks})"
                                } else {
                                    ""
                                }
                                if (subtitleTrack.cues.isNotEmpty()) {
                                    "Syncing live captions$chunkProgress..."
                                } else {
                                    "Listening & translating voice$chunkProgress..."
                                }
                            }
                            !subtitleTrack.errorMessage.isNullOrBlank() && subtitleTrack.cues.isEmpty() -> {
                                subtitleTrack.errorMessage
                            }
                            subtitleTrack.cues.isNotEmpty() -> {
                                val sourceNote = when {
                                    subtitleTrack.isFromOfflineBundle -> "Offline"
                                    subtitleTrack.sourceLabel.startsWith("API Key") -> subtitleTrack.sourceLabel
                                    isFullyCached -> "Cached"
                                    subtitleTrack.sourceLabel.isNotBlank() -> subtitleTrack.sourceLabel
                                    else -> "Synced"
                                }
                                "${subtitleTrack.cues.size} cues · $sourceNote"
                            }
                            else -> "Ready for auto voice translation"
                        }
                        val isCcError = !subtitleTrack?.errorMessage.isNullOrBlank() &&
                            (subtitleTrack?.cues?.isEmpty() != false) &&
                            subtitleTrack?.isGenerating != true
                        Text(
                            text = ccStatusText,
                            style = MaterialTheme.typography.bodySmall,
                            fontSize = 11.5.sp,
                            color = if (isCcError) auraColors.danger else auraColors.textSecondary,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                    Switch(
                        checked = uiState.ccEnabled,
                        onCheckedChange = { enabled -> viewModel.setCcEnabled(enabled) },
                        modifier = Modifier.testTag("more_cc_toggle")
                    )
                }

                if (uiState.ccEnabled) {
                    // Size Segmented Bar
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Text(
                            text = "Size",
                            style = MaterialTheme.typography.labelMedium,
                            color = auraColors.textSecondary,
                            modifier = Modifier.width(38.dp)
                        )
                        Row(
                            modifier = Modifier
                                .weight(1f)
                                .clip(RoundedCornerShape(12.dp))
                                .background(trackBg)
                                .padding(3.dp),
                            horizontalArrangement = Arrangement.spacedBy(3.dp)
                        ) {
                            com.aurastream.app.data.CcTextSize.entries.forEach { sizeOption ->
                                MoreSegmentedOption(
                                    label = sizeOption.label,
                                    selected = uiState.ccTextSize == sizeOption,
                                    onClick = { viewModel.setCcTextSize(sizeOption) },
                                    modifier = Modifier
                                        .weight(1f)
                                        .testTag("more_cc_size_${sizeOption.name.lowercase()}")
                                )
                            }
                        }
                    }

                    // Style Segmented Bar
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Text(
                            text = "Style",
                            style = MaterialTheme.typography.labelMedium,
                            color = auraColors.textSecondary,
                            modifier = Modifier.width(38.dp)
                        )
                        Row(
                            modifier = Modifier
                                .weight(1f)
                                .clip(RoundedCornerShape(12.dp))
                                .background(trackBg)
                                .padding(3.dp),
                            horizontalArrangement = Arrangement.spacedBy(3.dp)
                        ) {
                            com.aurastream.app.data.CcStyle.entries.forEach { styleOption ->
                                MoreSegmentedOption(
                                    label = styleOption.label,
                                    selected = uiState.ccStyle == styleOption,
                                    onClick = { viewModel.setCcStyle(styleOption) },
                                    modifier = Modifier
                                        .weight(1f)
                                        .testTag("more_cc_style_${styleOption.name.lowercase()}")
                                )
                            }
                        }
                    }

                    // Compact Borderless Tonal Utility Actions (Position + Regenerate)
                    val isBusy = subtitleTrack?.isGenerating == true
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Surface(
                            onClick = onEditCcPosition,
                            shape = RoundedCornerShape(12.dp),
                            color = auraColors.surface1,
                            modifier = Modifier
                                .weight(1f)
                                .heightIn(min = 48.dp)
                                .testTag("more_cc_edit_position")
                        ) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 10.dp, vertical = 10.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.Center
                            ) {
                                Icon(
                                    imageVector = Icons.Default.OpenWith,
                                    contentDescription = null,
                                    tint = auraColors.accent,
                                    modifier = Modifier.size(16.dp)
                                )
                                Spacer(modifier = Modifier.width(6.dp))
                                Text(
                                    text = "Position",
                                    fontSize = 12.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    color = auraColors.textPrimary,
                                    maxLines = 1
                                )
                            }
                        }

                        Surface(
                            onClick = onRetrySubtitles,
                            enabled = !isBusy,
                            shape = RoundedCornerShape(12.dp),
                            color = auraColors.surface1,
                            modifier = Modifier
                                .weight(1f)
                                .heightIn(min = 48.dp)
                                .testTag("more_cc_retry")
                        ) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 10.dp, vertical = 10.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.Center
                            ) {
                                if (isBusy) {
                                    CircularProgressIndicator(
                                        color = auraColors.accent,
                                        strokeWidth = 2.dp,
                                        modifier = Modifier.size(14.dp)
                                    )
                                } else {
                                    Icon(
                                        imageVector = Icons.Default.Refresh,
                                        contentDescription = null,
                                        tint = auraColors.accent,
                                        modifier = Modifier.size(16.dp)
                                    )
                                }
                                Spacer(modifier = Modifier.width(6.dp))
                                Text(
                                    text = when {
                                        isBusy -> "Syncing..."
                                        !subtitleTrack?.errorMessage.isNullOrBlank() -> "Retry CC"
                                        else -> "Regenerate"
                                    },
                                    fontSize = 12.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    color = auraColors.textPrimary,
                                    maxLines = 1
                                )
                            }
                        }
                    }

                    HorizontalDivider(color = subtleDivider, thickness = 0.6.dp)

                    // Sleek Settings Row for AI API Keys & Guide (replaces heavy 4th box button)
                    val apiKeyPool by viewModel.apiKeyPoolState.collectAsStateWithLifecycle()
                    val needsPublicLiveKey = apiKeyPool.isPublicEdition && apiKeyPool.verifiedLiveCount == 0
                    val keyNeedsAttention = needsPublicLiveKey || uiState.authMode == AuthMode.GUEST
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 48.dp)
                            .clip(RoundedCornerShape(12.dp))
                            .then(
                                if (keyNeedsAttention) Modifier.background(auraColors.warning.copy(alpha = 0.10f))
                                else Modifier
                            )
                            .clickable(onClick = onOpenApiKeys)
                            .padding(horizontal = 8.dp, vertical = 8.dp)
                            .testTag("more_cc_manage_api_keys"),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            modifier = Modifier.weight(1f)
                        ) {
                            Icon(
                                imageVector = Icons.Default.Key,
                                contentDescription = null,
                                tint = if (keyNeedsAttention) auraColors.warning else auraColors.accent,
                                modifier = Modifier.size(17.dp)
                            )
                            Text(
                                text = when {
                                    uiState.authMode == AuthMode.GUEST -> "Sign in for AI Keys & Guide"
                                    needsPublicLiveKey -> "Add Live Gemini / Groq Key"
                                    else -> "AI API Keys & Guide"
                                },
                                fontSize = 12.5.sp,
                                fontWeight = FontWeight.SemiBold,
                                color = auraColors.textPrimary,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(4.dp)
                        ) {
                            Text(
                                text = when {
                                    needsPublicLiveKey -> "Required"
                                    apiKeyPool.keys.isEmpty() -> "Setup"
                                    else -> "${apiKeyPool.activeHealthyCount}/${apiKeyPool.enabledCount} ready"
                                },
                                fontFamily = JetBrainsMono,
                                fontSize = 10.5.sp,
                                fontWeight = FontWeight.SemiBold,
                                color = if (keyNeedsAttention) auraColors.warning else auraColors.textMuted
                            )
                            Icon(
                                imageVector = Icons.AutoMirrored.Filled.KeyboardArrowRight,
                                contentDescription = null,
                                tint = auraColors.textMuted,
                                modifier = Modifier.size(18.dp)
                            )
                        }
                    }
                }
            }

            // 4. Collapsible Advanced Section
            val activeSummary = remember(
                uiState.stopAfterOneEp,
                uiState.loopSingleEpisode,
                uiState.pictureInPictureEnabled,
                uiState.autoSkipIntroSec,
                activeSleepMin
            ) {
                buildList {
                    if (uiState.loopSingleEpisode) add("Loop")
                    if (uiState.stopAfterOneEp) add("1-EP")
                    if (!uiState.pictureInPictureEnabled) add("No PiP")
                    if (uiState.autoSkipIntroSec > 0) add("Skip ${uiState.autoSkipIntroSec}s")
                    if (activeSleepMin > 0) add("Sleep ${activeSleepMin}m")
                }.joinToString(" · ")
            }

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 48.dp)
                    .clip(RoundedCornerShape(14.dp))
                    .background(sectionBg)
                    .clickable { showAdvancedOptions = !showAdvancedOptions }
                    .padding(horizontal = 14.dp, vertical = 10.dp)
                    .testTag("more_advanced_options_toggle"),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Icon(
                        imageVector = Icons.Default.Tune,
                        contentDescription = null,
                        tint = auraColors.textSecondary,
                        modifier = Modifier.size(16.dp)
                    )
                    Text(
                        text = "Advanced Settings",
                        style = MaterialTheme.typography.labelLarge,
                        fontWeight = FontWeight.SemiBold,
                        color = auraColors.textPrimary
                    )
                }
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    if (activeSummary.isNotBlank()) {
                        Text(
                            text = activeSummary,
                            fontFamily = JetBrainsMono,
                            fontSize = 10.5.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = auraColors.accent
                        )
                    }
                    Icon(
                        imageVector = if (showAdvancedOptions) Icons.Default.ExpandLess else Icons.Default.ExpandMore,
                        contentDescription = if (showAdvancedOptions) "Hide advanced settings" else "Show advanced settings",
                        tint = auraColors.textMuted,
                        modifier = Modifier.size(18.dp)
                    )
                }
            }

            AnimatedVisibility(visible = showAdvancedOptions) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(16.dp))
                        .background(sectionBg)
                        .padding(14.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    // Sleep Timer (Single-row segmented control)
                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text(
                            text = if (activeSleepMin > 0) "Sleep Timer (${activeSleepMin}m left)" else "Sleep Timer",
                            style = MaterialTheme.typography.labelMedium,
                            fontWeight = FontWeight.SemiBold,
                            color = auraColors.textSecondary
                        )
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(12.dp))
                                .background(trackBg)
                                .padding(3.dp),
                            horizontalArrangement = Arrangement.spacedBy(3.dp)
                        ) {
                            listOf(0 to "Off", 15 to "15m", 30 to "30m", 60 to "60m").forEach { (mins, label) ->
                                val selected = (mins == 0 && uiState.sleepTimerRemainingSec == 0) || (mins > 0 && activeSleepMin == mins)
                                MoreSegmentedOption(
                                    label = label,
                                    selected = selected,
                                    onClick = { viewModel.startSleepTimer(mins) },
                                    modifier = Modifier.weight(1f)
                                )
                            }
                        }
                    }

                    // Skip Intro (Single-row segmented control)
                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text(
                            text = "Skip Intro",
                            style = MaterialTheme.typography.labelMedium,
                            fontWeight = FontWeight.SemiBold,
                            color = auraColors.textSecondary
                        )
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(12.dp))
                                .background(trackBg)
                                .padding(3.dp),
                            horizontalArrangement = Arrangement.spacedBy(3.dp)
                        ) {
                            listOf(0 to "Off", 5 to "5s", 10 to "10s", 15 to "15s", 30 to "30s").forEach { (sec, label) ->
                                MoreSegmentedOption(
                                    label = label,
                                    selected = uiState.autoSkipIntroSec == sec,
                                    monospace = sec > 0,
                                    onClick = { viewModel.setAutoSkipIntro(sec) },
                                    modifier = Modifier.weight(1f)
                                )
                            }
                        }
                    }

                    HorizontalDivider(color = subtleDivider, thickness = 0.6.dp)

                    // Loop Current Episode
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 48.dp)
                            .clickable { viewModel.toggleLoopSingleEpisode() },
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Column(modifier = Modifier.weight(1f).padding(end = 10.dp)) {
                            Text(
                                text = "Loop Episode",
                                style = MaterialTheme.typography.labelLarge,
                                fontWeight = FontWeight.SemiBold,
                                color = auraColors.textPrimary
                            )
                            Text(
                                text = "Repeat the active episode continuously",
                                style = MaterialTheme.typography.bodySmall,
                                color = auraColors.textSecondary
                            )
                        }
                        Switch(
                            checked = uiState.loopSingleEpisode,
                            onCheckedChange = { viewModel.setLoopSingleEpisode(it) },
                            modifier = Modifier.testTag("more_loop_ep_switch")
                        )
                    }

                    // 1-Episode Home Mode
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 48.dp)
                            .clickable { viewModel.toggleStopAfterOneEp() },
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Column(modifier = Modifier.weight(1f).padding(end = 10.dp)) {
                            Text(
                                text = "1-Episode Home Mode",
                                style = MaterialTheme.typography.labelLarge,
                                fontWeight = FontWeight.SemiBold,
                                color = auraColors.textPrimary
                            )
                            Text(
                                text = "Advance to next drama after 1 episode",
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

                    // Picture-in-Picture Mode
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 48.dp)
                            .clickable { viewModel.setPictureInPictureEnabled(!uiState.pictureInPictureEnabled) },
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Column(modifier = Modifier.weight(1f).padding(end = 10.dp)) {
                            Text(
                                text = "Picture-in-Picture",
                                style = MaterialTheme.typography.labelLarge,
                                fontWeight = FontWeight.SemiBold,
                                color = auraColors.textPrimary
                            )
                            Text(
                                text = "Float video when leaving app",
                                style = MaterialTheme.typography.bodySmall,
                                color = auraColors.textSecondary
                            )
                        }
                        Switch(
                            checked = uiState.pictureInPictureEnabled,
                            onCheckedChange = { viewModel.setPictureInPictureEnabled(it) },
                            modifier = Modifier.testTag("more_pip_switch")
                        )
                    }

                    // Compact CDN Mirror Switcher (Personal Edition only — hidden from Public Edition)
                    if (!com.aurastream.app.data.AuraSecurityGuard.isPublicRestrictedUi) {
                        HorizontalDivider(color = subtleDivider, thickness = 0.6.dp)
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Column(modifier = Modifier.weight(1f).padding(end = 8.dp)) {
                                Text(
                                    text = "CDN Streaming Line",
                                    style = MaterialTheme.typography.labelLarge,
                                    fontWeight = FontWeight.SemiBold,
                                    color = auraColors.textPrimary
                                )
                                Text(
                                    text = AuraApiClient.currentBase.removePrefix("https://").take(32),
                                    fontFamily = JetBrainsMono,
                                    fontSize = 10.sp,
                                    color = auraColors.textSecondary,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                            FilledTonalButton(
                                onClick = { viewModel.switchToFastestMirror() },
                                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                                modifier = Modifier
                                    .heightIn(min = 48.dp)
                                    .testTag("more_switch_mirror_button")
                            ) {
                                Icon(
                                    imageVector = Icons.Default.SwapCalls,
                                    contentDescription = null,
                                    modifier = Modifier.size(14.dp)
                                )
                                Spacer(modifier = Modifier.width(4.dp))
                                Text(
                                    text = if (uiState.isProbingLines) "Testing..." else "Switch Line",
                                    fontSize = 11.sp,
                                    fontWeight = FontWeight.Bold
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun MoreSegmentedOption(
    label: String,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    monospace: Boolean = false
) {
    val auraColors = LocalAuraColors.current
    Surface(
        onClick = onClick,
        shape = RoundedCornerShape(9.dp),
        color = if (selected) {
            if (auraColors.isDark) auraColors.accent else Color.White
        } else {
            Color.Transparent
        },
        shadowElevation = if (selected && !auraColors.isDark) 1.5.dp else 0.dp,
        modifier = modifier.heightIn(min = 48.dp)
    ) {
        Box(
            contentAlignment = Alignment.Center,
            modifier = Modifier.padding(horizontal = 4.dp, vertical = 8.dp)
        ) {
            Text(
                text = label,
                fontFamily = if (monospace) JetBrainsMono else MaterialTheme.typography.labelMedium.fontFamily,
                fontSize = 11.5.sp,
                fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                color = when {
                    selected && auraColors.isDark -> auraColors.onAccent
                    selected -> auraColors.accent
                    else -> auraColors.textSecondary
                },
                maxLines = 1,
                softWrap = false,
                overflow = TextOverflow.Clip
            )
        }
    }
}

@Composable
private fun MoreQuickActionTile(
    icon: ImageVector,
    label: String,
    highlighted: Boolean,
    testTag: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    val auraColors = LocalAuraColors.current
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
        modifier = modifier
            .minimumInteractiveComponentSize()
            .clip(RoundedCornerShape(14.dp))
            .clickable(onClick = onClick)
            .padding(vertical = 4.dp, horizontal = 2.dp)
            .testTag(testTag)
    ) {
        Box(
            contentAlignment = Alignment.Center,
            modifier = Modifier
                .size(48.dp)
                .clip(CircleShape)
                .background(
                    if (highlighted) auraColors.accentSoft
                    else if (auraColors.isDark) auraColors.surface2 else Color(0xFFF3F5F9)
                )
                .then(
                    if (highlighted) Modifier.border(1.dp, auraColors.accent.copy(alpha = 0.5f), CircleShape)
                    else Modifier
                )
        ) {
            Icon(
                imageVector = icon,
                contentDescription = label,
                tint = if (highlighted) auraColors.accent else auraColors.textPrimary,
                modifier = Modifier.size(20.dp)
            )
        }
        Spacer(modifier = Modifier.height(5.dp))
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            fontSize = 11.sp,
            fontWeight = if (highlighted) FontWeight.Bold else FontWeight.Medium,
            color = if (highlighted) auraColors.accent else auraColors.textSecondary,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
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
    val defaultFactory: DefaultMediaSourceFactory,
    val localHlsFactory: HlsMediaSource.Factory,
    val localProgressiveFactory: ProgressiveMediaSource.Factory,
    val localDefaultFactory: DefaultMediaSourceFactory
)

@AndroidOptIn(UnstableApi::class)
private fun buildAuraMediaSource(
    streamUrl: String,
    bundle: AuraPlayerBundle
): MediaSource {
    val mediaItem = buildAuraMediaItem(streamUrl)
    val mime = mediaItem.localConfiguration?.mimeType
    val lower = streamUrl.lowercase()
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
            .setAudioAttributes(audioAttributes, true)
            .setHandleAudioBecomingNoisy(true)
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


