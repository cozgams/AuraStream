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
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.ui.res.stringResource
import com.aurastream.app.R
import com.aurastream.app.data.runSuspendCatching
import com.aurastream.app.ui.components.InteractiveSubtitleOverlay
import java.util.Locale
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
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.pager.VerticalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.semantics.Role
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.Comment
import androidx.compose.material.icons.automirrored.filled.FormatListBulleted
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowLeft
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.automirrored.filled.PlaylistAdd
import androidx.compose.material.icons.automirrored.filled.VolumeOff
import androidx.compose.material.icons.automirrored.filled.VolumeUp
import androidx.compose.material.icons.filled.*
import androidx.compose.material.icons.outlined.FavoriteBorder
import androidx.compose.material.icons.outlined.StarBorder
import androidx.compose.material3.*
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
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
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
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
import com.aurastream.app.ui.components.formatCountLabel
import com.aurastream.app.ui.components.formatDurationSec
import com.aurastream.app.ui.components.formatEpisodeCountLabel
import com.aurastream.app.ui.components.formatGenreTagLabel
import com.aurastream.app.ui.theme.JetBrainsMono
import com.aurastream.app.ui.theme.LocalAuraColors
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Video player bottom sheets (Episodes, Comments, Downloads, and Playback Options)
 * extracted from HomeFeedScreen.
 *
 * This App Created by AAA. All rights reserved.
 */

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun EpisodesBottomSheet(
    video: VideoCard,
    currentEp: Int,
    totalEpisodesOverride: Int = 0,
    detail: Detail?,
    offlineEpisodes: List<OfflineEpisode>,
    history: List<WatchProgress> = emptyList(),
    relatedVideos: List<VideoCard> = emptyList(),
    isLoadingRelated: Boolean = false,
    activeDownloadEpisodeSet: Set<Int> = emptySet(),
    ccReadyEpSet: Set<Int> = emptySet(),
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
        base.copy(name = com.aurastream.app.data.AuraSecurityGuard.sanitizeAuthorDisplayName(base.name))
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
        extractSeasonBaseTitle(video.title)?.lowercase(Locale.ROOT)
    }
    val siblingSeasons = remember(relatedVideos, baseSeriesTitle, video.id) {
        if (baseSeriesTitle.isNullOrBlank()) {
            emptyList()
        } else {
            relatedVideos.filter { candidate ->
                candidate.id != video.id &&
                    (candidate.title.lowercase(Locale.ROOT).contains(baseSeriesTitle) ||
                        extractSeasonBaseTitle(candidate.title)?.lowercase(Locale.ROOT) == baseSeriesTitle)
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
        val isCompactSheetLandscape = androidx.compose.ui.platform.LocalConfiguration.current.screenHeightDp < 500
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .displayCutoutPadding()
                .navigationBarsPadding()
                .then(if (isCompactSheetLandscape) Modifier.verticalScroll(rememberScrollState()) else Modifier)
                .padding(horizontal = 16.dp)
                .padding(bottom = if (isCompactSheetLandscape) 12.dp else 24.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = video.title,
                        style = if (isCompactSheetLandscape) MaterialTheme.typography.titleMedium else MaterialTheme.typography.titleLarge,
                        fontWeight = FontWeight.Bold,
                        color = auraColors.textPrimary,
                        maxLines = if (isCompactSheetLandscape) 1 else 2,
                        overflow = TextOverflow.Ellipsis
                    )
                    val isDramaFinished = video.isFinished || (detail?.isFinished == true)
                    Text(
                        text = buildString {
                            val epLabel = formatEpisodeCountLabel(total)
                            append(if (isDramaFinished) "Completed · All $epLabel" else "Updating · $epLabel")
                            if (downloadedEpSet.isNotEmpty()) {
                                append(" · ${downloadedEpSet.size} offline")
                            }
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = auraColors.textMuted
                    )
                    if (onOpenCreator != null) {
                        Spacer(modifier = Modifier.height(if (isCompactSheetLandscape) 0.dp else 2.dp))
                        Box(
                            contentAlignment = Alignment.CenterStart,
                            modifier = Modifier
                                .heightIn(min = if (isCompactSheetLandscape) 32.dp else 48.dp)
                                .clip(RoundedCornerShape(8.dp))
                                .clickable { onOpenCreator(sheetCreator) }
                                .padding(horizontal = 2.dp, vertical = if (isCompactSheetLandscape) 2.dp else 4.dp)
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
                        Text(stringResource(R.string.action_download))
                    }
                }
            }

            Spacer(modifier = Modifier.height(if (isCompactSheetLandscape) 6.dp else 12.dp))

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
                                        ),
                                        modifier = Modifier.heightIn(min = 48.dp)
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
                            color = auraColors.textPrimary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier
                                .weight(1f)
                                .padding(end = 8.dp)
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
                                        if (canPrev) auraColors.borderSubtle else auraColors.borderAlpha(0.4f),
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
                                        if (canNext) auraColors.accent else auraColors.borderAlpha(0.4f),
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
                    columns = if (isCompactSheetLandscape) GridCells.Adaptive(minSize = 62.dp) else GridCells.Fixed(5),
                    state = epGridState,
                    modifier = Modifier
                        .fillMaxWidth()
                        .then(
                            if (isCompactSheetLandscape) Modifier.height(180.dp)
                            else Modifier.weight(1f, fill = false).heightIn(max = 320.dp)
                        ),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    items(episodesInChunk, key = { it }) { ep ->
                        val isCurrent = ep == currentEp
                        val isDownloaded = downloadedEpSet.contains(ep)
                        val hasReadyCc = ccReadyEpSet.contains(ep)
                        val durSec = epDurationByNum[ep] ?: 0
                        val watchedFrac = watchedProgressByEp[ep] ?: 0f
                        val isCompleted = watchedFrac >= 0.90f
                        Box(
                            modifier = Modifier
                                .height(52.dp)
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
                            if (hasReadyCc) {
                                Text(
                                    text = "CC",
                                    fontFamily = JetBrainsMono,
                                    fontSize = 7.5.sp,
                                    fontWeight = FontWeight.Bold,
                                    color = if (isCurrent) auraColors.onAccent.copy(alpha = 0.9f) else auraColors.accent,
                                    modifier = Modifier
                                        .align(Alignment.TopStart)
                                        .padding(horizontal = 4.dp, vertical = 2.dp)
                                        .testTag("ep_cell_cc_$ep")
                                )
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
                                            else auraColors.borderAlpha(0.5f)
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
                            .height(if (isCompactSheetLandscape) 120.dp else 200.dp),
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
                                Text(stringResource(R.string.action_refresh))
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
                            .then(
                                if (isCompactSheetLandscape) Modifier.height(180.dp)
                                else Modifier.weight(1f, fill = false).heightIn(max = 380.dp)
                            ),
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
                                            append(formatEpisodeCountLabel(item.episodeCount))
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
                                            text = item.tags.take(3).map { formatGenreTagLabel(it) }.filter { it.isNotBlank() }.joinToString(" · "),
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
internal fun CommentsBottomSheet(
    video: VideoCard,
    comments: List<CommentItem>,
    onPostComment: (String) -> Unit,
    onToggleLike: (Int) -> Unit,
    onDismiss: () -> Unit,
    draft: String? = null,
    onDraftChange: ((String) -> Unit)? = null
) {
    val auraColors = LocalAuraColors.current
    val translationVersion by HybridDramaTranslator.translationVersion.collectAsStateWithLifecycle()
    val dedupedComments = remember(comments) { comments.distinctBy { it.id } }
    var internalDraft by rememberSaveable(video.id) { mutableStateOf("") }
    val currentDraft = draft ?: internalDraft
    val updateDraft: (String) -> Unit = { next ->
        if (onDraftChange != null) onDraftChange(next) else internalDraft = next
    }

    val commentsSheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = commentsSheetState,
        containerColor = auraColors.surface1,
        contentColor = auraColors.textPrimary
    ) {
        val isCompactCommentsLandscape = androidx.compose.ui.platform.LocalConfiguration.current.screenHeightDp < 500
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .displayCutoutPadding()
                .navigationBarsPadding()
                .imePadding()
                .padding(horizontal = 16.dp)
                .padding(bottom = if (isCompactCommentsLandscape) 10.dp else 24.dp)
        ) {
            Text(
                text = "Comments (${dedupedComments.size})",
                style = MaterialTheme.typography.titleLarge,
                color = auraColors.textPrimary
            )
            Spacer(modifier = Modifier.height(if (isCompactCommentsLandscape) 8.dp else 12.dp))

            if (dedupedComments.isEmpty()) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .weight(1f, fill = false)
                        .clip(RoundedCornerShape(14.dp))
                        .background(auraColors.surface2)
                        .padding(horizontal = 16.dp, vertical = if (isCompactCommentsLandscape) 12.dp else 22.dp),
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
                                text = displayNickname.take(2).uppercase(Locale.ROOT),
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
                    value = currentDraft,
                    onValueChange = { updateDraft(it) },
                    placeholder = { Text(stringResource(R.string.comment_placeholder)) },
                    singleLine = true,
                    shape = RoundedCornerShape(12.dp),
                    modifier = Modifier
                        .weight(1f)
                        .testTag("comment_input_field")
                )
                Spacer(modifier = Modifier.width(8.dp))
                Button(
                    onClick = {
                        if (currentDraft.isNotBlank()) {
                            onPostComment(currentDraft)
                            updateDraft("")
                        }
                    },
                    modifier = Modifier
                        .heightIn(min = 48.dp)
                        .testTag("post_comment_button")
                ) {
                    Text(stringResource(R.string.action_send))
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

    val savedEpSet = remember(offlineEpisodes, video.id) {
        offlineEpisodes.asSequence()
            .filter { it.videoId == video.id }
            .map { it.epNum }
            .toHashSet()
    }
    val downloadableEpisodes = remember(initialRange, savedEpSet, activeDownloads, video.id) {
        initialRange.filter { ep ->
            val saved = savedEpSet.contains(ep)
            val queued = activeDownloads.containsKey("${video.id}:$ep")
            !saved && !queued
        }
    }
    var selectedEpisodes by remember(video.id) {
        val safeCur = currentEp.coerceIn(1, total)
        val curSaved = savedEpSet.contains(safeCur)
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
    val currentSaved = savedEpSet.contains(safeCurrentEp)
    val currentQueued = activeDownloads.containsKey("${video.id}:$safeCurrentEp")

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = auraColors.surface1,
        contentColor = auraColors.textPrimary
    ) {
        val isCompactDownloadLandscape = androidx.compose.ui.platform.LocalConfiguration.current.screenHeightDp < 500
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .displayCutoutPadding()
                .navigationBarsPadding()
                .padding(horizontal = 16.dp)
                .padding(bottom = 24.dp)
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f, fill = false)
                    .then(if (isCompactDownloadLandscape) Modifier.verticalScroll(rememberScrollState()) else Modifier)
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
                    Text(stringResource(R.string.action_download_count, validSelected.size))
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
                        else -> "Phone free: ${formatBytes(measuredFreeBytes)} · Fits ~${formatCountLabel(capacityCount ?: 0, "episode")}"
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

            val remainingFromCurrent = remember(downloadableEpisodes, safeCurrentEp) {
                downloadableEpisodes.filter { it >= safeCurrentEp }
            }
            val next10FromCurrent = remember(remainingFromCurrent) {
                remainingFromCurrent.take(10)
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = "Episodes (${validSelected.size} selected)",
                    style = MaterialTheme.typography.labelLarge,
                    color = auraColors.textPrimary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier
                        .weight(1f)
                        .padding(end = 6.dp)
                )
                Row(horizontalArrangement = Arrangement.spacedBy(0.dp)) {
                    val fitCount = capacityCount ?: 0
                    if (fitCount > 0 && downloadableEpisodes.size > fitCount) {
                        TextButton(
                            onClick = { selectedEpisodes = downloadableEpisodes.take(fitCount).toSet() },
                            contentPadding = PaddingValues(horizontal = 6.dp, vertical = 4.dp)
                        ) {
                            Text(stringResource(R.string.action_fits_count, fitCount), maxLines = 1)
                        }
                    }
                    TextButton(
                        enabled = downloadableEpisodes.isNotEmpty(),
                        onClick = { selectedEpisodes = downloadableEpisodes.toSet() },
                        contentPadding = PaddingValues(horizontal = 6.dp, vertical = 4.dp)
                    ) {
                        Text(stringResource(R.string.action_select_all), maxLines = 1)
                    }
                    TextButton(
                        enabled = validSelected.isNotEmpty(),
                        onClick = { selectedEpisodes = emptySet() },
                        contentPadding = PaddingValues(horizontal = 6.dp, vertical = 4.dp)
                    ) {
                        Text(stringResource(R.string.action_clear), maxLines = 1)
                    }
                }
            }

            if (remainingFromCurrent.isNotEmpty()) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState())
                        .padding(bottom = 8.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    val next10Active = next10FromCurrent.isNotEmpty() && validSelected == next10FromCurrent.toSet()
                    val remainingActive = validSelected == remainingFromCurrent.toSet()
                    Surface(
                        onClick = { selectedEpisodes = next10FromCurrent.toSet() },
                        shape = RoundedCornerShape(50),
                        color = if (next10Active) auraColors.accent else auraColors.surface2,
                        border = BorderStroke(
                            0.8.dp,
                            if (next10Active) auraColors.accent else auraColors.borderSubtle
                        ),
                        modifier = Modifier
                            .heightIn(min = 48.dp)
                            .testTag("batch_select_next_10")
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Default.FastForward,
                                contentDescription = null,
                                tint = if (next10Active) auraColors.onAccent else auraColors.accent,
                                modifier = Modifier.size(16.dp)
                            )
                            Text(
                                text = "${stringResource(R.string.action_next_10)} (${next10FromCurrent.size})",
                                style = MaterialTheme.typography.labelMedium,
                                fontWeight = FontWeight.Bold,
                                color = if (next10Active) auraColors.onAccent else auraColors.textPrimary
                            )
                        }
                    }
                    Surface(
                        onClick = { selectedEpisodes = remainingFromCurrent.toSet() },
                        shape = RoundedCornerShape(50),
                        color = if (remainingActive) auraColors.accent else auraColors.surface2,
                        border = BorderStroke(
                            0.8.dp,
                            if (remainingActive) auraColors.accent else auraColors.borderSubtle
                        ),
                        modifier = Modifier
                            .heightIn(min = 48.dp)
                            .testTag("batch_select_remaining")
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            Icon(
                                imageVector = Icons.AutoMirrored.Filled.PlaylistAdd,
                                contentDescription = null,
                                tint = if (remainingActive) auraColors.onAccent else auraColors.accent,
                                modifier = Modifier.size(16.dp)
                            )
                            Text(
                                text = "${stringResource(R.string.action_remaining)} (${remainingFromCurrent.size})",
                                style = MaterialTheme.typography.labelMedium,
                                fontWeight = FontWeight.Bold,
                                color = if (remainingActive) auraColors.onAccent else auraColors.textPrimary
                            )
                        }
                    }
                }
            }

            LazyVerticalGrid(
                columns = GridCells.Adaptive(minSize = 54.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .then(
                        if (isCompactDownloadLandscape) Modifier.height(148.dp)
                        else Modifier.weight(1f, fill = false).heightIn(max = 190.dp)
                    ),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                items(initialRange, key = { it }) { ep ->
                    val alreadySaved = savedEpSet.contains(ep)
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
            }

            Spacer(modifier = Modifier.height(if (isCompactDownloadLandscape) 8.dp else 14.dp))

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
                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 8.dp),
                    modifier = Modifier
                        .weight(1f)
                        .heightIn(min = 48.dp)
                        .testTag("download_current_ep_button")
                ) {
                    Text(
                        text = when {
                            currentSaved -> "Ep $safeCurrentEp Saved"
                            currentQueued -> "Ep $safeCurrentEp Queued"
                            else -> "Download Ep $safeCurrentEp"
                        },
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                Button(
                    onClick = { onDownloadBatch(validSelected.sorted(), selectedQuality) },
                    enabled = validSelected.isNotEmpty() && !isLowStorage,
                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 8.dp),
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
                    Text(
                        text = stringResource(R.string.action_download_count, validSelected.size),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun MoreControlsSheet(
    video: VideoCard,
    epNum: Int,
    currentPositionMsProvider: () -> Long = { 0L },
    isOfflineDownloaded: Boolean,
    isFullyCached: Boolean,
    subtitleTrack: EpisodeSubtitleTrack?,
    onRetrySubtitles: () -> Unit,
    onOpenApiKeys: () -> Unit,
    onOpenCcLayoutEditor: () -> Unit,
    onEnterCleanView: () -> Unit,
    onOpenCollections: () -> Unit = {},
    onNotInterested: () -> Unit = {},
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
    val sectionBorder = auraColors.borderAlpha(if (auraColors.isDark) 0.55f else 0.72f)
    val trackBg = if (auraColors.isDark) auraColors.surface1.copy(alpha = 0.85f) else Color(0xFFE9EDF5)
    val subtleDivider = auraColors.borderAlpha(0.45f)

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = auraColors.surface1,
        contentColor = auraColors.textPrimary
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .displayCutoutPadding()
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
                    text = androidx.compose.ui.res.stringResource(com.aurastream.app.R.string.playback_options_title),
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

            // 1b. Save to Custom Collection Row
            val memberCollectionsCount = remember(uiState.customCollections, video.id) {
                uiState.customCollections.count { it.videoIds.contains(video.id) }
            }
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 52.dp)
                    .clip(RoundedCornerShape(16.dp))
                    .background(sectionBg)
                    .border(0.75.dp, sectionBorder, RoundedCornerShape(16.dp))
                    .clickable(onClick = onOpenCollections)
                    .padding(horizontal = 12.dp, vertical = 9.dp)
                    .testTag("more_save_to_collection_row"),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    modifier = Modifier.weight(1f)
                ) {
                    Box(
                        modifier = Modifier
                            .size(34.dp)
                            .clip(RoundedCornerShape(10.dp))
                            .background(auraColors.accentSoft),
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(
                            imageVector = Icons.Default.CollectionsBookmark,
                            contentDescription = null,
                            tint = auraColors.accent,
                            modifier = Modifier.size(18.dp)
                        )
                    }
                    Text(
                        text = "Save to Collection",
                        style = MaterialTheme.typography.labelLarge,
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
                        text = if (memberCollectionsCount > 0) {
                            "In $memberCollectionsCount ${if (memberCollectionsCount == 1) "list" else "lists"}"
                        } else {
                            "Organize"
                        },
                        fontFamily = JetBrainsMono,
                        fontSize = 10.5.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = if (memberCollectionsCount > 0) auraColors.accent else auraColors.textMuted
                    )
                    Icon(
                        imageVector = Icons.AutoMirrored.Filled.KeyboardArrowRight,
                        contentDescription = "Save to Collection",
                        tint = auraColors.textMuted,
                        modifier = Modifier.size(18.dp)
                    )
                }
            }

            // 1c. Not Interested Row (hide current video & down-rank similar tags)
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 52.dp)
                    .clip(RoundedCornerShape(16.dp))
                    .background(sectionBg)
                    .border(0.75.dp, sectionBorder, RoundedCornerShape(16.dp))
                    .clickable(onClick = onNotInterested)
                    .padding(horizontal = 12.dp, vertical = 9.dp)
                    .testTag("more_not_interested_row"),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    modifier = Modifier.weight(1f)
                ) {
                    Box(
                        modifier = Modifier
                            .size(34.dp)
                            .clip(RoundedCornerShape(10.dp))
                            .background(auraColors.danger.copy(alpha = if (auraColors.isDark) 0.20f else 0.10f)),
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(
                            imageVector = Icons.Default.ThumbDownOffAlt,
                            contentDescription = null,
                            tint = auraColors.danger,
                            modifier = Modifier.size(18.dp)
                        )
                    }
                    Text(
                        text = "Not Interested",
                        style = MaterialTheme.typography.labelLarge,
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
                        text = "Hide & show less",
                        fontFamily = JetBrainsMono,
                        fontSize = 10.5.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = auraColors.textMuted
                    )
                    Icon(
                        imageVector = Icons.AutoMirrored.Filled.KeyboardArrowRight,
                        contentDescription = "Not Interested",
                        tint = auraColors.textMuted,
                        modifier = Modifier.size(18.dp)
                    )
                }
            }

            var selectedMoreTab by rememberSaveable { mutableIntStateOf(0) }
            // Clean 2-Tab More Switcher (Playback | Captions) keeps the player sheet focused and uncluttered
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(14.dp))
                    .background(trackBg)
                    .padding(4.dp),
                horizontalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                MoreSegmentedOption(
                    label = "Playback",
                    selected = selectedMoreTab == 0,
                    onClick = { selectedMoreTab = 0 },
                    modifier = Modifier
                        .weight(1f)
                        .testTag("more_tab_playback")
                )
                MoreSegmentedOption(
                    label = if (uiState.ccEnabled) "Captions · On" else "Captions · Off",
                    selected = selectedMoreTab == 1,
                    onClick = { selectedMoreTab = 1 },
                    modifier = Modifier
                        .weight(1f)
                        .testTag("more_tab_captions")
                )
            }

            if (selectedMoreTab == 0) {
            // 2. Unified Playback & Display Card (single-row segmented tracks — zero orphan wraps)
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(20.dp))
                    .background(sectionBg)
                    .border(0.75.dp, sectionBorder, RoundedCornerShape(20.dp))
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
                        Surface(
                            shape = RoundedCornerShape(50),
                            color = auraColors.accentSoft
                        ) {
                            Text(
                                text = "${uiState.playbackSpeed}x",
                                fontFamily = JetBrainsMono,
                                fontSize = 11.sp,
                                fontWeight = FontWeight.Bold,
                                color = auraColors.accent,
                                modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp)
                            )
                        }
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
                                    .testTag("quality_${mode.name.lowercase(Locale.ROOT)}")
                            )
                        }
                    }
                }
            }
            } else {

            // 3. Dedicated English Closed Captions Card (clean segmented Size & Style + crisp utility row)
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(20.dp))
                    .background(sectionBg)
                    .border(0.75.dp, sectionBorder, RoundedCornerShape(20.dp))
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
                                subtitleTrack?.hasBuiltInEnglishCc == true && subtitleTrack.cues.isEmpty() -> "Built-in CC"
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
                            subtitleTrack.hasBuiltInEnglishCc && subtitleTrack.cues.isEmpty() -> {
                                "On-video English CC detected · AI skipped"
                            }
                            !subtitleTrack.errorMessage.isNullOrBlank() && subtitleTrack.cues.isEmpty() -> {
                                subtitleTrack.errorMessage
                            }
                            !uiState.aiCcEnabled && subtitleTrack.cues.isEmpty() -> {
                                "Live AI Off · No curated CC yet for this EP"
                            }
                            subtitleTrack.cues.isNotEmpty() -> {
                                val cueLabel = formatCountLabel(subtitleTrack.cues.size, "cue")
                                val sourceNote = when {
                                    subtitleTrack.isPartial && subtitleTrack.missingChunkIndices.isNotEmpty() ->
                                        "Partial (${subtitleTrack.missingChunkIndices.size} missing)"
                                    subtitleTrack.isPartial -> "Partial (stream interrupted)"
                                    subtitleTrack.isFromOfflineBundle -> "Offline"
                                    subtitleTrack.sourceLabel.startsWith("API Key") -> subtitleTrack.sourceLabel
                                    isFullyCached -> "Cached"
                                    subtitleTrack.sourceLabel.isNotBlank() -> subtitleTrack.sourceLabel
                                    else -> "Synced"
                                }
                                "$cueLabel · $sourceNote"
                            }
                            else -> "Ready for auto voice translation"
                        }
                        val isCcError = subtitleTrack?.isGenerating != true && (
                            subtitleTrack?.isPartial == true ||
                                (!subtitleTrack?.errorMessage.isNullOrBlank() && subtitleTrack?.cues?.isEmpty() != false)
                            )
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

                // Live AI Auto-Generation Toggle (Run curated R2/saved CCs even with AI switched Off)
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 48.dp)
                        .clip(RoundedCornerShape(12.dp))
                        .background(auraColors.surface2)
                        .border(0.75.dp, auraColors.borderSubtle, RoundedCornerShape(12.dp))
                        .padding(horizontal = 12.dp, vertical = 6.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(
                        modifier = Modifier
                            .weight(1f)
                            .padding(end = 8.dp)
                    ) {
                        Text(
                            text = "Live AI Fallback",
                            fontSize = 12.5.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = auraColors.textPrimary
                        )
                        Text(
                            text = when {
                                uiState.aiCcEnabled -> "On · Generate AI CC when missing"
                                com.aurastream.app.data.AuraSecurityGuard.isPublicRestrictedUi -> "Off · Use saved & imported CC only"
                                else -> "Off · Use curated & saved CC only"
                            },
                            fontSize = 11.sp,
                            color = auraColors.textSecondary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                    Switch(
                        checked = uiState.aiCcEnabled,
                        onCheckedChange = { viewModel.setAiCcEnabled(it) },
                        modifier = Modifier.testTag("more_ai_cc_toggle")
                    )
                }

                if (uiState.ccEnabled) {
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
                                        .testTag("more_cc_style_${styleOption.name.lowercase(Locale.ROOT)}")
                                )
                            }
                        }
                    }

                    // Open Free Fire-style CC Layout Studio directly on this video
                    val isCustomCcLayout = com.aurastream.app.ui.AuraCcAndPlaybackSupport.isCustomCcLayout(uiState)
                    Surface(
                        shape = RoundedCornerShape(12.dp),
                        color = auraColors.accentSoft,
                        border = BorderStroke(0.8.dp, auraColors.accent.copy(alpha = 0.35f)),
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 48.dp)
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(start = 12.dp, end = if (isCustomCcLayout) 4.dp else 12.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(4.dp)
                        ) {
                            Row(
                                modifier = Modifier
                                    .weight(1f)
                                    .heightIn(min = 48.dp)
                                    .clickable(onClick = onOpenCcLayoutEditor)
                                    .padding(vertical = 8.dp)
                                    .testTag("more_cc_edit_layout"),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                Box(
                                    modifier = Modifier
                                        .size(34.dp)
                                        .clip(RoundedCornerShape(10.dp))
                                        .background(auraColors.accent.copy(alpha = 0.14f)),
                                    contentAlignment = Alignment.Center
                                ) {
                                    Icon(
                                        imageVector = Icons.Default.Tune,
                                        contentDescription = androidx.compose.ui.res.stringResource(com.aurastream.app.R.string.cc_edit_layout),
                                        tint = auraColors.accent,
                                        modifier = Modifier.size(18.dp)
                                    )
                                }
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = androidx.compose.ui.res.stringResource(com.aurastream.app.R.string.cc_edit_layout),
                                        fontSize = 12.5.sp,
                                        fontWeight = FontWeight.Bold,
                                        color = auraColors.textPrimary,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                    Text(
                                        text = if (isCustomCcLayout) {
                                            com.aurastream.app.ui.AuraCcAndPlaybackSupport.formatCcSummary(uiState, includeCoords = false)
                                        } else {
                                            androidx.compose.ui.res.stringResource(com.aurastream.app.R.string.cc_edit_layout_subtitle_more)
                                        },
                                        fontSize = 11.sp,
                                        color = auraColors.textSecondary,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                                if (!isCustomCcLayout) {
                                    Icon(
                                        imageVector = Icons.AutoMirrored.Filled.KeyboardArrowRight,
                                        contentDescription = null,
                                        tint = auraColors.accent,
                                        modifier = Modifier.size(18.dp)
                                    )
                                }
                            }
                            if (isCustomCcLayout) {
                                TextButton(
                                    onClick = { viewModel.resetCcTransform() },
                                    modifier = Modifier
                                        .heightIn(min = 48.dp)
                                        .testTag("more_cc_reset_transform")
                                ) {
                                    Text(
                                        text = androidx.compose.ui.res.stringResource(com.aurastream.app.R.string.action_reset),
                                        fontSize = 12.sp,
                                        fontWeight = FontWeight.SemiBold,
                                        color = auraColors.accent,
                                        maxLines = 1
                                    )
                                }
                            }
                        }
                    }

                    // Regenerate / Retry Action
                    val isBusy = subtitleTrack?.isGenerating == true
                    Surface(
                        onClick = onRetrySubtitles,
                        enabled = !isBusy,
                        shape = RoundedCornerShape(12.dp),
                        color = auraColors.surface2,
                        border = BorderStroke(0.85.dp, auraColors.borderSubtle),
                        modifier = Modifier
                            .fillMaxWidth()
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
                                    subtitleTrack?.hasBuiltInEnglishCc == true &&
                                        subtitleTrack.cues.isEmpty() -> "Generate AI CC"
                                    subtitleTrack?.isPartial == true &&
                                        subtitleTrack.missingChunkIndices.isNotEmpty() -> "Retry Missing"
                                    subtitleTrack?.isPartial == true ||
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

                    // Manual .vtt / .srt / .zip Subtitle Import, Export, Timing Sync & Quick Cue Editor
                    val sheetCtx = LocalContext.current
                    val ccKey = com.aurastream.app.data.VoiceSubtitleEngine.cacheKey(video.id, epNum)
                    val activeOffsetMs = uiState.subtitleOffsetMsByKey[ccKey] ?: 0L
                    var showExportFormatDialog by remember(video.id, epNum) { mutableStateOf(false) }
                    var showCueEditorDialog by remember(video.id, epNum) { mutableStateOf(false) }
                    val subtitleImportLauncher = rememberLauncherForActivityResult(
                        contract = ActivityResultContracts.OpenDocument()
                    ) { uri ->
                        if (uri != null) {
                            viewModel.importSubtitleFile(video.id, epNum, uri)
                        }
                    }
                    val subtitleExportVttLauncher = rememberLauncherForActivityResult(
                        contract = ActivityResultContracts.CreateDocument("text/vtt")
                    ) { uri ->
                        if (uri != null) {
                            viewModel.exportSubtitleFile(
                                video.id,
                                epNum,
                                uri,
                                com.aurastream.app.data.VoiceSubtitleEngine.SubtitleExportFormat.VTT
                            )
                        }
                    }
                    val subtitleExportSrtLauncher = rememberLauncherForActivityResult(
                        contract = ActivityResultContracts.CreateDocument("application/x-subrip")
                    ) { uri ->
                        if (uri != null) {
                            viewModel.exportSubtitleFile(
                                video.id,
                                epNum,
                                uri,
                                com.aurastream.app.data.VoiceSubtitleEngine.SubtitleExportFormat.SRT
                            )
                        }
                    }
                    val subtitleExportZipLauncher = rememberLauncherForActivityResult(
                        contract = ActivityResultContracts.CreateDocument("application/zip")
                    ) { uri ->
                        if (uri != null) {
                            viewModel.exportSubtitleFile(
                                video.id,
                                epNum,
                                uri,
                                com.aurastream.app.data.VoiceSubtitleEngine.SubtitleExportFormat.ZIP
                            )
                        }
                    }
                    val offlineDirForEpisode = remember(video.id, epNum, uiState.offlineEpisodes) {
                        uiState.offlineEpisodes
                            .firstOrNull { it.videoId == video.id && it.epNum == epNum }
                            ?.let { ep ->
                                com.aurastream.app.data.AuraRepository.resolveLocalFile(ep.videoUrl)?.parentFile
                            }
                    }
                    val resolvedCcPayload by produceState<Pair<String, List<com.aurastream.app.data.SubtitleCue>>?>(
                        initialValue = subtitleTrack?.takeIf { it.cues.isNotEmpty() }?.let {
                            it.detectedLanguage.ifBlank { "auto" } to it.cues
                        },
                        key1 = video.id,
                        key2 = epNum,
                        key3 = subtitleTrack?.cues
                    ) {
                        value = withContext(Dispatchers.IO) {
                            com.aurastream.app.data.VoiceSubtitleEngine.resolveEpisodeSubtitlePayload(
                                context = sheetCtx,
                                videoId = video.id,
                                epNum = epNum,
                                inMemoryTrack = subtitleTrack,
                                offlineEpisodeDir = offlineDirForEpisode
                            )
                        }
                    }
                    val hasExportableCues = (resolvedCcPayload?.second?.isNotEmpty() == true) ||
                        (subtitleTrack?.cues?.isNotEmpty() == true) ||
                        uiState.offlineEpisodes.any { it.videoId == video.id && it.epNum == epNum && it.hasOfflineSubtitles }
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Surface(
                            onClick = {
                                com.aurastream.app.ui.components.ExternalKeySetupTracker.prepareForExternalLaunch(sheetCtx)
                                runCatching {
                                    subtitleImportLauncher.launch(
                                        arrayOf("text/vtt", "application/x-subrip", "text/plain", "*/*")
                                    )
                                }.onFailure {
                                    com.aurastream.app.ui.components.ExternalKeySetupTracker.consumeIfActive()
                                    viewModel.showToast("No file picker available on this device")
                                }
                            },
                            shape = RoundedCornerShape(12.dp),
                            color = auraColors.surface2,
                            border = BorderStroke(0.85.dp, auraColors.borderSubtle),
                            modifier = Modifier
                                .weight(1f)
                                .heightIn(min = 48.dp)
                                .testTag("more_cc_import_subtitle")
                        ) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 8.dp, vertical = 10.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.Center
                            ) {
                                Icon(
                                    imageVector = Icons.Default.UploadFile,
                                    contentDescription = stringResource(R.string.cc_import_subtitle_cd),
                                    tint = auraColors.accent,
                                    modifier = Modifier.size(16.dp)
                                )
                                Spacer(modifier = Modifier.width(6.dp))
                                Text(
                                    text = stringResource(R.string.cc_import_subtitle_short),
                                    fontSize = 12.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    color = auraColors.textPrimary,
                                    maxLines = 1
                                )
                            }
                        }
                        Surface(
                            onClick = {
                                if (!hasExportableCues) {
                                    viewModel.showToast("Generate or import CC first before exporting")
                                } else {
                                    showExportFormatDialog = true
                                }
                            },
                            shape = RoundedCornerShape(12.dp),
                            color = auraColors.surface2,
                            border = BorderStroke(
                                0.85.dp,
                                if (hasExportableCues) auraColors.borderSubtle else auraColors.borderAlpha(0.5f)
                            ),
                            modifier = Modifier
                                .weight(1f)
                                .heightIn(min = 48.dp)
                                .testTag("more_cc_export_subtitle")
                        ) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 8.dp, vertical = 10.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.Center
                            ) {
                                Icon(
                                    imageVector = Icons.Default.Download,
                                    contentDescription = stringResource(R.string.cc_export_subtitle_cd),
                                    tint = if (hasExportableCues) auraColors.accent else auraColors.textMuted,
                                    modifier = Modifier.size(16.dp)
                                )
                                Spacer(modifier = Modifier.width(6.dp))
                                Text(
                                    text = stringResource(R.string.cc_export_subtitle_action),
                                    fontSize = 12.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    color = if (hasExportableCues) auraColors.textPrimary else auraColors.textMuted,
                                    maxLines = 1
                                )
                            }
                        }
                    }

                    // Timing Offset (- / + ms) + Quick Cue Editor Entry
                    Surface(
                        shape = RoundedCornerShape(12.dp),
                        color = auraColors.surface2,
                        border = BorderStroke(0.85.dp, auraColors.borderSubtle),
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("more_cc_timing_editor_row")
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 8.dp, vertical = 6.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            Surface(
                                onClick = {
                                    if (!hasExportableCues) {
                                        viewModel.showToast("Generate or import CC first")
                                    } else {
                                        viewModel.setSubtitleTimingOffset(video.id, epNum, activeOffsetMs - 250L)
                                    }
                                },
                                shape = RoundedCornerShape(10.dp),
                                color = trackBg,
                                modifier = Modifier
                                    .heightIn(min = 48.dp)
                                    .testTag("more_cc_offset_minus")
                            ) {
                                Box(
                                    contentAlignment = Alignment.Center,
                                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 6.dp)
                                ) {
                                    Text(
                                        text = "-250ms",
                                        fontFamily = JetBrainsMono,
                                        fontSize = 11.sp,
                                        fontWeight = FontWeight.Bold,
                                        color = if (hasExportableCues) auraColors.textPrimary else auraColors.textMuted,
                                        maxLines = 1
                                    )
                                }
                            }
                            Surface(
                                onClick = {
                                    if (resolvedCcPayload?.second.isNullOrEmpty()) {
                                        viewModel.showToast("Generate or import CC first")
                                    } else {
                                        showCueEditorDialog = true
                                    }
                                },
                                shape = RoundedCornerShape(10.dp),
                                color = auraColors.accentSoft,
                                modifier = Modifier
                                    .weight(1f)
                                    .heightIn(min = 48.dp)
                                    .testTag("more_cc_open_cue_editor")
                            ) {
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(horizontal = 8.dp, vertical = 6.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.Center
                                ) {
                                    Icon(
                                        imageVector = Icons.Default.Edit,
                                        contentDescription = stringResource(R.string.cc_edit_cues_action),
                                        tint = auraColors.accent,
                                        modifier = Modifier.size(14.dp)
                                    )
                                    Spacer(modifier = Modifier.width(5.dp))
                                    val offsetTag = when {
                                        activeOffsetMs > 0L -> "+${activeOffsetMs}ms"
                                        activeOffsetMs < 0L -> "${activeOffsetMs}ms"
                                        else -> stringResource(R.string.cc_edit_cues_action)
                                    }
                                    Text(
                                        text = offsetTag,
                                        fontSize = 11.5.sp,
                                        fontWeight = FontWeight.Bold,
                                        color = auraColors.accent,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                            }
                            Surface(
                                onClick = {
                                    if (!hasExportableCues) {
                                        viewModel.showToast("Generate or import CC first")
                                    } else {
                                        viewModel.setSubtitleTimingOffset(video.id, epNum, activeOffsetMs + 250L)
                                    }
                                },
                                shape = RoundedCornerShape(10.dp),
                                color = trackBg,
                                modifier = Modifier
                                    .heightIn(min = 48.dp)
                                    .testTag("more_cc_offset_plus")
                            ) {
                                Box(
                                    contentAlignment = Alignment.Center,
                                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 6.dp)
                                ) {
                                    Text(
                                        text = "+250ms",
                                        fontFamily = JetBrainsMono,
                                        fontSize = 11.sp,
                                        fontWeight = FontWeight.Bold,
                                        color = if (hasExportableCues) auraColors.textPrimary else auraColors.textMuted,
                                        maxLines = 1
                                    )
                                }
                            }
                        }
                    }

                    if (showExportFormatDialog) {
                        AlertDialog(
                            onDismissRequest = { showExportFormatDialog = false },
                            containerColor = auraColors.surface1,
                            titleContentColor = auraColors.textPrimary,
                            textContentColor = auraColors.textSecondary,
                            title = {
                                Text(
                                    text = "Export Episode CC",
                                    fontWeight = FontWeight.Bold
                                )
                            },
                            text = {
                                Column(
                                    modifier = Modifier.verticalScroll(rememberScrollState()),
                                    verticalArrangement = Arrangement.spacedBy(8.dp)
                                ) {
                                    Text(
                                        text = "Save or share EP $epNum captions.",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = auraColors.textSecondary
                                    )
                                    Surface(
                                        onClick = {
                                            showExportFormatDialog = false
                                            com.aurastream.app.ui.components.ExternalKeySetupTracker.prepareForExternalLaunch(sheetCtx)
                                            runCatching {
                                                subtitleExportVttLauncher.launch("aurastream_${video.id}_ep${epNum}.vtt")
                                            }.onFailure {
                                                com.aurastream.app.ui.components.ExternalKeySetupTracker.consumeIfActive()
                                                viewModel.showToast("No file saver available on this device")
                                            }
                                        },
                                        shape = RoundedCornerShape(12.dp),
                                        color = auraColors.surface2,
                                        border = BorderStroke(0.8.dp, auraColors.borderSubtle),
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .heightIn(min = 48.dp)
                                            .testTag("more_cc_export_vtt")
                                    ) {
                                        Row(
                                            modifier = Modifier.padding(horizontal = 14.dp, vertical = 12.dp),
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.SpaceBetween
                                        ) {
                                            Text(
                                                text = "WebVTT (.vtt)",
                                                fontWeight = FontWeight.SemiBold,
                                                color = auraColors.textPrimary
                                            )
                                            Text(
                                                text = "Recommended",
                                                fontSize = 11.sp,
                                                fontWeight = FontWeight.Bold,
                                                color = auraColors.accent
                                            )
                                        }
                                    }
                                    Surface(
                                        onClick = {
                                            showExportFormatDialog = false
                                            com.aurastream.app.ui.components.ExternalKeySetupTracker.prepareForExternalLaunch(sheetCtx)
                                            runCatching {
                                                subtitleExportSrtLauncher.launch("aurastream_${video.id}_ep${epNum}.srt")
                                            }.onFailure {
                                                com.aurastream.app.ui.components.ExternalKeySetupTracker.consumeIfActive()
                                                viewModel.showToast("No file saver available on this device")
                                            }
                                        },
                                        shape = RoundedCornerShape(12.dp),
                                        color = auraColors.surface2,
                                        border = BorderStroke(0.8.dp, auraColors.borderSubtle),
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .heightIn(min = 48.dp)
                                            .testTag("more_cc_export_srt")
                                    ) {
                                        Row(
                                            modifier = Modifier.padding(horizontal = 14.dp, vertical = 12.dp),
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.SpaceBetween
                                        ) {
                                            Text(
                                                text = "SubRip (.srt)",
                                                fontWeight = FontWeight.SemiBold,
                                                color = auraColors.textPrimary
                                            )
                                            Text(
                                                text = "Universal",
                                                fontSize = 11.sp,
                                                color = auraColors.textMuted
                                            )
                                        }
                                    }
                                    Surface(
                                        onClick = {
                                            showExportFormatDialog = false
                                            com.aurastream.app.ui.components.ExternalKeySetupTracker.prepareForExternalLaunch(sheetCtx)
                                            runCatching {
                                                subtitleExportZipLauncher.launch("aurastream_${video.id}_ep${epNum}.zip")
                                            }.onFailure {
                                                com.aurastream.app.ui.components.ExternalKeySetupTracker.consumeIfActive()
                                                viewModel.showToast("No file saver available on this device")
                                            }
                                        },
                                        shape = RoundedCornerShape(12.dp),
                                        color = auraColors.surface2,
                                        border = BorderStroke(0.8.dp, auraColors.borderSubtle),
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .heightIn(min = 48.dp)
                                            .testTag("more_cc_export_zip")
                                    ) {
                                        Row(
                                            modifier = Modifier.padding(horizontal = 14.dp, vertical = 12.dp),
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.SpaceBetween
                                        ) {
                                            Text(
                                                text = "Save ZIP Bundle (.zip)",
                                                fontWeight = FontWeight.SemiBold,
                                                color = auraColors.textPrimary
                                            )
                                            Text(
                                                text = "Portable",
                                                fontSize = 11.sp,
                                                color = auraColors.textMuted
                                            )
                                        }
                                    }
                                    Surface(
                                        onClick = {
                                            showExportFormatDialog = false
                                            viewModel.shareEpisodeSubtitle(
                                                context = sheetCtx,
                                                videoId = video.id,
                                                epNum = epNum,
                                                format = com.aurastream.app.data.VoiceSubtitleEngine.SubtitleExportFormat.ZIP
                                            )
                                        },
                                        shape = RoundedCornerShape(12.dp),
                                        color = auraColors.accentSoft,
                                        border = BorderStroke(0.8.dp, auraColors.accent.copy(alpha = 0.35f)),
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .heightIn(min = 48.dp)
                                            .testTag("more_cc_share_zip")
                                    ) {
                                        Row(
                                            modifier = Modifier.padding(horizontal = 14.dp, vertical = 12.dp),
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.SpaceBetween
                                        ) {
                                            Row(
                                                verticalAlignment = Alignment.CenterVertically,
                                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                                            ) {
                                                Icon(
                                                    imageVector = Icons.Default.Share,
                                                    contentDescription = null,
                                                    tint = auraColors.accent,
                                                    modifier = Modifier.size(16.dp)
                                                )
                                                Text(
                                                    text = "Share .zip to App",
                                                    fontWeight = FontWeight.Bold,
                                                    color = auraColors.textPrimary
                                                )
                                            }
                                            Text(
                                                text = "Drive / TG",
                                                fontSize = 11.sp,
                                                fontWeight = FontWeight.SemiBold,
                                                color = auraColors.accent
                                            )
                                        }
                                    }
                                }
                            },
                            confirmButton = {},
                            dismissButton = {
                                TextButton(onClick = { showExportFormatDialog = false }) {
                                    Text("Cancel")
                                }
                            }
                        )
                    }

                    val cueEditorPayload = resolvedCcPayload
                    if (showCueEditorDialog && cueEditorPayload != null) {
                        val openingPositionMs = remember(epNum, showCueEditorDialog) { currentPositionMsProvider() }
                        val openingOffsetMs = remember(epNum, showCueEditorDialog) { activeOffsetMs }
                        SubtitleTimingAndCueEditorDialog(
                            videoTitle = video.title,
                            epNum = epNum,
                            baseCues = cueEditorPayload.second,
                            initialOffsetMs = openingOffsetMs,
                            currentPositionMs = openingPositionMs,
                            onLiveOffsetChanged = { nextOffsetMs, persist ->
                                viewModel.setSubtitleTimingOffset(video.id, epNum, nextOffsetMs, persist)
                            },
                            onSaveEdited = { editsByIdx, offsetMs ->
                                viewModel.saveEditedSubtitles(video.id, epNum, editsByIdx, offsetMs)
                                showCueEditorDialog = false
                            },
                            onOpenExportFormat = { editsByIdx, offsetMs ->
                                if (editsByIdx.isNotEmpty() || offsetMs != openingOffsetMs) {
                                    viewModel.saveEditedSubtitles(video.id, epNum, editsByIdx, offsetMs) {
                                        showCueEditorDialog = false
                                        showExportFormatDialog = true
                                    }
                                } else {
                                    showCueEditorDialog = false
                                    showExportFormatDialog = true
                                }
                            },
                            onShareZip = { editsByIdx, offsetMs ->
                                showCueEditorDialog = false
                                viewModel.saveAndShareEditedSubtitles(
                                    context = sheetCtx,
                                    videoId = video.id,
                                    epNum = epNum,
                                    editedTextsByIndex = editsByIdx,
                                    offsetMs = offsetMs,
                                    format = com.aurastream.app.data.VoiceSubtitleEngine.SubtitleExportFormat.ZIP
                                )
                            },
                            onDismiss = { showCueEditorDialog = false }
                        )
                    }

                    HorizontalDivider(color = subtleDivider, thickness = 0.6.dp)

                    // Sleek Settings Row for AI API Keys & Guide (replaces heavy 4th box button)
                    val apiKeyPool by viewModel.apiKeyPoolState.collectAsStateWithLifecycle()
                    val needsPublicLiveKey = apiKeyPool.isPublicEdition && !apiKeyPool.hasMandatoryLiveKeyForPublic
                    val keyNeedsAttention = needsPublicLiveKey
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
                            Box(
                                modifier = Modifier
                                    .size(32.dp)
                                    .clip(RoundedCornerShape(9.dp))
                                    .background((if (keyNeedsAttention) auraColors.warning else auraColors.accent).copy(alpha = 0.13f)),
                                contentAlignment = Alignment.Center
                            ) {
                                Icon(
                                    imageVector = Icons.Default.Key,
                                    contentDescription = null,
                                    tint = if (keyNeedsAttention) auraColors.warning else auraColors.accent,
                                    modifier = Modifier.size(16.dp)
                                )
                            }
                            Text(
                                text = when {
                                    needsPublicLiveKey -> "Add Live Gemini / Groq Key"
                                    else -> "AI Quota & API Keys"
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
                            val pillColor = when {
                                keyNeedsAttention -> auraColors.warning
                                apiKeyPool.activeHealthyCount > 0 -> auraColors.success
                                else -> auraColors.textMuted
                            }
                            Surface(
                                shape = RoundedCornerShape(50),
                                color = pillColor.copy(alpha = 0.13f)
                            ) {
                                Text(
                                    text = when {
                                        needsPublicLiveKey -> "Required"
                                        apiKeyPool.keys.isEmpty() -> if (apiKeyPool.isPublicEdition) "Setup" else "Optional"
                                        else -> "${apiKeyPool.activeHealthyCount}/${apiKeyPool.enabledCount} ready"
                                    },
                                    fontFamily = JetBrainsMono,
                                    fontSize = 10.sp,
                                    fontWeight = FontWeight.Bold,
                                    color = pillColor,
                                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp)
                                )
                            }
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
            }

            if (selectedMoreTab == 0) {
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
                    .heightIn(min = 52.dp)
                    .clip(RoundedCornerShape(16.dp))
                    .background(sectionBg)
                    .border(0.75.dp, sectionBorder, RoundedCornerShape(16.dp))
                    .clickable { showAdvancedOptions = !showAdvancedOptions }
                    .padding(horizontal = 12.dp, vertical = 9.dp)
                    .testTag("more_advanced_options_toggle"),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Box(
                        modifier = Modifier
                            .size(32.dp)
                            .clip(RoundedCornerShape(9.dp))
                            .background(auraColors.surface1.copy(alpha = if (auraColors.isDark) 0.7f else 1f)),
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(
                            imageVector = Icons.Default.Tune,
                            contentDescription = null,
                            tint = auraColors.textSecondary,
                            modifier = Modifier.size(16.dp)
                        )
                    }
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
                        .border(0.75.dp, sectionBorder, RoundedCornerShape(16.dp))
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
                                val selected = com.aurastream.app.ui.AuraCcAndPlaybackSupport.isSleepTimerOptionSelected(
                                    optionMinutes = mins,
                                    remainingSec = uiState.sleepTimerRemainingSec
                                )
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
                            .toggleable(
                                value = uiState.loopSingleEpisode,
                                role = Role.Switch,
                                onValueChange = { viewModel.setLoopSingleEpisode(it) }
                            )
                            .testTag("more_loop_ep_switch"),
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
                            onCheckedChange = null
                        )
                    }

                    // 1-Episode Home Mode
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 48.dp)
                            .toggleable(
                                value = uiState.stopAfterOneEp,
                                role = Role.Switch,
                                onValueChange = { viewModel.setStopAfterOneEp(it) }
                            )
                            .testTag("more_stop_one_ep_switch"),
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
                            onCheckedChange = null
                        )
                    }

                    // Picture-in-Picture Mode
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 48.dp)
                            .toggleable(
                                value = uiState.pictureInPictureEnabled,
                                role = Role.Switch,
                                onValueChange = { viewModel.setPictureInPictureEnabled(it) }
                            )
                            .testTag("more_pip_switch"),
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
                            onCheckedChange = null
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
                                    text = com.aurastream.app.data.AuraSecurityGuard.publicSafeNodeName(AuraApiClient.currentBase),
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
        shape = RoundedCornerShape(10.dp),
        color = if (selected) {
            if (auraColors.isDark) auraColors.accent else Color.White
        } else {
            Color.Transparent
        },
        border = if (selected && !auraColors.isDark) {
            BorderStroke(0.6.dp, auraColors.borderAlpha(0.7f))
        } else {
            null
        },
        shadowElevation = if (selected && !auraColors.isDark) 2.dp else 0.dp,
        modifier = modifier.heightIn(min = 48.dp)
    ) {
        Box(
            contentAlignment = Alignment.Center,
            modifier = Modifier.padding(horizontal = if (monospace) 2.dp else 3.dp, vertical = 8.dp)
        ) {
            Text(
                text = label,
                fontFamily = if (monospace) JetBrainsMono else MaterialTheme.typography.labelMedium.fontFamily,
                fontSize = if (monospace && label.length >= 5) 10.sp else if (monospace) 11.sp else 11.5.sp,
                fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                color = when {
                    selected && auraColors.isDark -> auraColors.onAccent
                    selected -> auraColors.accent
                    else -> auraColors.textSecondary
                },
                maxLines = 1,
                softWrap = false,
                overflow = TextOverflow.Ellipsis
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

@Composable
private fun SubtitleTimingAndCueEditorDialog(
    videoTitle: String,
    epNum: Int,
    baseCues: List<SubtitleCue>,
    initialOffsetMs: Long,
    currentPositionMs: Long,
    onLiveOffsetChanged: (offsetMs: Long, persist: Boolean) -> Unit,
    onSaveEdited: (Map<Int, String>, Long) -> Unit,
    onOpenExportFormat: (Map<Int, String>, Long) -> Unit,
    onShareZip: (Map<Int, String>, Long) -> Unit,
    onDismiss: () -> Unit
) {
    val auraColors = LocalAuraColors.current
    val originalOffsetMs = remember(videoTitle, epNum) { initialOffsetMs }
    var draftOffsetMs by remember(videoTitle, epNum) { mutableLongStateOf(originalOffsetMs) }
    val latestDraftOffsetMs by rememberUpdatedState(draftOffsetMs)
    var wasSaved by remember(videoTitle, epNum) { mutableStateOf(false) }
    var isDraggingTimingSlider by remember(videoTitle, epNum) { mutableStateOf(false) }
    val editedTexts = remember(videoTitle, epNum, baseCues.size) { mutableStateMapOf<Int, String>() }
    DisposableEffect(videoTitle, epNum) {
        onDispose {
            if (!wasSaved && latestDraftOffsetMs != originalOffsetMs) {
                onLiveOffsetChanged(originalOffsetMs, false)
            }
        }
    }
    val activeBaseIndex = remember(baseCues, currentPositionMs, draftOffsetMs) {
        resolveCueEditorActiveIndex(
            baseCues = baseCues,
            currentPositionMs = currentPositionMs,
            offsetMs = draftOffsetMs
        )
    }
    val listState = rememberLazyListState(initialFirstVisibleItemIndex = (activeBaseIndex - 1).coerceAtLeast(0))
    LaunchedEffect(activeBaseIndex) {
        if (baseCues.isNotEmpty() && !isDraggingTimingSlider && editedTexts.isEmpty()) {
            listState.animateScrollToItem((activeBaseIndex - 1).coerceAtLeast(0))
        }
    }

    fun dismissWithoutSaving() {
        if (draftOffsetMs != originalOffsetMs) {
            onLiveOffsetChanged(originalOffsetMs, false)
        }
        onDismiss()
    }

    fun updateOffset(nextMs: Long, persist: Boolean = false) {
        val clamped = com.aurastream.app.data.VoiceSubtitleEngine.clampSubtitleOffsetMs(nextMs)
        draftOffsetMs = clamped
        onLiveOffsetChanged(clamped, persist)
    }

    fun formatCompactTs(ms: Long): String {
        val full = com.aurastream.app.data.VoiceSubtitleEngine.formatVttTimestamp(ms)
        return if (full.startsWith("00:")) full.removePrefix("00:") else full
    }

    val isCompactCueLandscape = androidx.compose.ui.platform.LocalConfiguration.current.screenHeightDp < 500
    Dialog(
        onDismissRequest = ::dismissWithoutSaving,
        properties = DialogProperties(usePlatformDefaultWidth = false)
    ) {
        Surface(
            shape = RoundedCornerShape(22.dp),
            color = auraColors.surface1,
            border = BorderStroke(0.9.dp, auraColors.borderSubtle),
            modifier = Modifier
                .widthIn(max = 560.dp)
                .fillMaxWidth()
                .systemBarsPadding()
                .displayCutoutPadding()
                .imePadding()
                .padding(horizontal = 14.dp, vertical = if (isCompactCueLandscape) 8.dp else 24.dp)
                .heightIn(max = 640.dp)
                .testTag("subtitle_cue_editor_dialog")
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .then(if (isCompactCueLandscape) Modifier.verticalScroll(rememberScrollState()) else Modifier)
                    .padding(14.dp),
                verticalArrangement = Arrangement.spacedBy(if (isCompactCueLandscape) 8.dp else 10.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "Sync & Cue Editor · EP $epNum",
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.Bold,
                            color = auraColors.textPrimary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        Text(
                            text = videoTitle.ifBlank { "${baseCues.size} cues" },
                            style = MaterialTheme.typography.bodySmall,
                            fontSize = 11.sp,
                            color = auraColors.textMuted,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                    IconButton(
                        onClick = ::dismissWithoutSaving,
                        modifier = Modifier.size(48.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Default.Close,
                            contentDescription = "Close cue editor",
                            tint = auraColors.textMuted,
                            modifier = Modifier.size(18.dp)
                        )
                    }
                }

                // Timing Offset Controls (-5,000ms .. +5,000ms slider + quick step chips)
                Surface(
                    shape = RoundedCornerShape(14.dp),
                    color = auraColors.surface2,
                    border = BorderStroke(0.75.dp, auraColors.borderSubtle),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                text = "Timing Offset",
                                style = MaterialTheme.typography.labelMedium,
                                fontWeight = FontWeight.SemiBold,
                                color = auraColors.textPrimary
                            )
                            Text(
                                text = when {
                                    draftOffsetMs > 0L -> "+${draftOffsetMs} ms (later)"
                                    draftOffsetMs < 0L -> "${draftOffsetMs} ms (earlier)"
                                    else -> "0 ms (synced)"
                                },
                                fontFamily = JetBrainsMono,
                                fontSize = 11.sp,
                                fontWeight = FontWeight.Bold,
                                color = if (draftOffsetMs != 0L) auraColors.accent else auraColors.textMuted,
                                modifier = Modifier.testTag("cue_editor_offset_label")
                            )
                        }
                        Slider(
                            value = com.aurastream.app.data.VoiceSubtitleEngine
                                .clampSubtitleOffsetMs(draftOffsetMs)
                                .toFloat(),
                            onValueChange = { raw ->
                                isDraggingTimingSlider = true
                                val stepped = (kotlin.math.round(raw / 50f).toLong() * 50L)
                                updateOffset(stepped, persist = false)
                            },
                            onValueChangeFinished = {
                                isDraggingTimingSlider = false
                                updateOffset(draftOffsetMs, persist = false)
                            },
                            valueRange = com.aurastream.app.data.VoiceSubtitleEngine.MIN_SUBTITLE_OFFSET_MS.toFloat()..
                                com.aurastream.app.data.VoiceSubtitleEngine.MAX_SUBTITLE_OFFSET_MS.toFloat(),
                            colors = SliderDefaults.colors(
                                thumbColor = auraColors.accent,
                                activeTrackColor = auraColors.accent
                            ),
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("cue_editor_offset_slider")
                        )
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            listOf(-500L to "-500", -100L to "-100", 0L to "Reset", 100L to "+100", 500L to "+500")
                                .forEach { (delta, label) ->
                                    Surface(
                                        onClick = {
                                            if (delta == 0L) updateOffset(0L)
                                            else updateOffset(draftOffsetMs + delta)
                                        },
                                        shape = RoundedCornerShape(9.dp),
                                        color = if (delta == 0L && draftOffsetMs != 0L) auraColors.accentSoft else auraColors.surface1,
                                        border = BorderStroke(0.7.dp, auraColors.borderSubtle),
                                        modifier = Modifier
                                            .weight(1f)
                                            .heightIn(min = 48.dp)
                                    ) {
                                        Box(contentAlignment = Alignment.Center) {
                                            Text(
                                                text = label,
                                                fontFamily = if (delta == 0L) androidx.compose.ui.text.font.FontFamily.Default else JetBrainsMono,
                                                fontSize = 10.5.sp,
                                                fontWeight = FontWeight.SemiBold,
                                                color = if (delta == 0L && draftOffsetMs != 0L) auraColors.accent else auraColors.textPrimary,
                                                maxLines = 1
                                            )
                                        }
                                    }
                                }
                        }
                    }
                }

                // Editable Cue List (auto-focused on current playhead cue)
                LazyColumn(
                    state = listState,
                    modifier = Modifier
                        .fillMaxWidth()
                        .then(
                            if (isCompactCueLandscape) Modifier.height(140.dp)
                            else Modifier.weight(1f, fill = false).heightIn(min = 180.dp, max = 320.dp)
                        ),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    itemsIndexed(baseCues, key = { idx, c -> "$idx:${c.startMs}" }) { idx, cue ->
                        val shiftedStart = (cue.startMs + draftOffsetMs).coerceAtLeast(0L)
                        val shiftedEnd = maxOf(cue.endMs + draftOffsetMs, shiftedStart + 200L)
                        val isNowCue = idx == activeBaseIndex
                        val curText = editedTexts[idx] ?: cue.text
                        Surface(
                            shape = RoundedCornerShape(12.dp),
                            color = if (isNowCue) auraColors.accentSoft else auraColors.surface2,
                            border = BorderStroke(
                                if (isNowCue) 1.dp else 0.7.dp,
                                if (isNowCue) auraColors.accent.copy(alpha = 0.45f) else auraColors.borderSubtle
                            ),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Column(
                                modifier = Modifier.padding(10.dp),
                                verticalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Text(
                                        text = "#${idx + 1} · ${formatCompactTs(shiftedStart)} -> ${formatCompactTs(shiftedEnd)}",
                                        fontFamily = JetBrainsMono,
                                        fontSize = 10.5.sp,
                                        fontWeight = FontWeight.SemiBold,
                                        color = if (isNowCue) auraColors.accent else auraColors.textMuted
                                    )
                                    if (isNowCue) {
                                        Text(
                                            text = "NOW",
                                            fontFamily = JetBrainsMono,
                                            fontSize = 10.sp,
                                            fontWeight = FontWeight.Bold,
                                            color = auraColors.accent
                                        )
                                    }
                                }
                                OutlinedTextField(
                                    value = curText,
                                    onValueChange = { updated -> editedTexts[idx] = updated },
                                    singleLine = false,
                                    maxLines = 3,
                                    textStyle = MaterialTheme.typography.bodySmall.copy(
                                        color = auraColors.textPrimary,
                                        fontSize = 12.5.sp
                                    ),
                                    placeholder = {
                                        Text(
                                            text = "Leave blank to remove cue",
                                            fontSize = 11.sp,
                                            color = auraColors.textMuted
                                        )
                                    },
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .testTag("cue_editor_input_$idx")
                                )
                            }
                        }
                    }
                }

                // Bottom Save / Export / Share Bar
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Surface(
                        onClick = { onOpenExportFormat(editedTexts.toMap(), draftOffsetMs) },
                        shape = RoundedCornerShape(12.dp),
                        color = auraColors.surface2,
                        border = BorderStroke(0.8.dp, auraColors.borderSubtle),
                        modifier = Modifier
                            .weight(1f)
                            .heightIn(min = 48.dp)
                            .testTag("cue_editor_export_btn")
                    ) {
                        Box(contentAlignment = Alignment.Center) {
                            Text(
                                text = "Export",
                                fontSize = 12.sp,
                                fontWeight = FontWeight.SemiBold,
                                color = auraColors.textPrimary,
                                maxLines = 1
                            )
                        }
                    }
                    Surface(
                        onClick = { onShareZip(editedTexts.toMap(), draftOffsetMs) },
                        shape = RoundedCornerShape(12.dp),
                        color = auraColors.surface2,
                        border = BorderStroke(0.8.dp, auraColors.borderSubtle),
                        modifier = Modifier
                            .weight(1f)
                            .heightIn(min = 48.dp)
                            .testTag("cue_editor_share_zip_btn")
                    ) {
                        Box(contentAlignment = Alignment.Center) {
                            Text(
                                text = "Share .zip",
                                fontSize = 12.sp,
                                fontWeight = FontWeight.SemiBold,
                                color = auraColors.textPrimary,
                                maxLines = 1
                            )
                        }
                    }
                    Button(
                        onClick = {
                            wasSaved = true
                            onSaveEdited(editedTexts.toMap(), draftOffsetMs)
                        },
                        shape = RoundedCornerShape(12.dp),
                        colors = ButtonDefaults.buttonColors(
                            containerColor = auraColors.accent,
                            contentColor = auraColors.onAccent
                        ),
                        modifier = Modifier
                            .weight(1.2f)
                            .heightIn(min = 48.dp)
                            .testTag("cue_editor_save_btn")
                    ) {
                        Text(
                            text = "Save",
                            fontSize = 12.5.sp,
                            fontWeight = FontWeight.Bold,
                            maxLines = 1
                        )
                    }
                }
            }
        }
    }
}

internal fun resolveCueEditorActiveIndex(
    baseCues: List<SubtitleCue>,
    currentPositionMs: Long,
    offsetMs: Long
): Int {
    if (baseCues.isEmpty()) return 0
    val lookupMs = (currentPositionMs - offsetMs).coerceAtLeast(0L)
    val exact = baseCues.indexOfFirst { lookupMs in it.startMs..it.endMs }
    if (exact >= 0) return exact
    val upcoming = baseCues.indexOfFirst { it.endMs >= lookupMs }
    return if (upcoming >= 0) upcoming else baseCues.lastIndex
}

