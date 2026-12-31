package com.aurastream.app.ui.screens

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.automirrored.filled.Sort
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.aurastream.app.R
import com.aurastream.app.data.ActiveDownload
import com.aurastream.app.data.AuraRepository
import com.aurastream.app.data.DownloadQuality
import com.aurastream.app.data.OfflineEpisode
import com.aurastream.app.data.OfflineMediaPipeline
import com.aurastream.app.data.VideoCard
import com.aurastream.app.ui.AuraUiState
import com.aurastream.app.ui.AuraViewModel
import com.aurastream.app.ui.PrimaryTab
import com.aurastream.app.ui.findWatchedOfflineEpisodeKeys
import com.aurastream.app.ui.components.DecryptingCoverImage
import com.aurastream.app.ui.components.EmptyStateBox
import com.aurastream.app.ui.components.LocalAuraScrollStates
import com.aurastream.app.ui.components.formatBytes
import com.aurastream.app.ui.components.formatCountLabel
import com.aurastream.app.ui.components.rememberPreservedLazyListState
import com.aurastream.app.ui.theme.JetBrainsMono
import com.aurastream.app.ui.theme.LocalAuraColors
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.util.Locale


private fun isGenericFolderTitle(title: String): Boolean {
    val trimmed = title.trim()
    return trimmed.isEmpty() ||
        trimmed.equals("Short Drama", ignoreCase = true) ||
        trimmed.equals("Short Dramas", ignoreCase = true) ||
        trimmed.equals("Untitled", ignoreCase = true)
}

internal fun formatDownloadEtaLabel(remainingBytes: Long, speedBytesPerSec: Long): String {
    if (remainingBytes <= 0L || speedBytesPerSec <= 0L) return ""
    val etaSec = (remainingBytes / speedBytesPerSec + if (remainingBytes % speedBytesPerSec > 0L) 1L else 0L)
        .coerceIn(1L, 86_400L)
    return when {
        etaSec < 60L -> "ETA ${etaSec}s"
        etaSec < 3600L -> {
            val mins = etaSec / 60L
            val secs = etaSec % 60L
            if (secs == 0L) "ETA ${mins}m" else "ETA ${mins}m ${secs}s"
        }
        else -> {
            val hrs = etaSec / 3600L
            val mins = (etaSec % 3600L) / 60L
            "ETA ${hrs}h ${mins}m"
        }
    }
}

@OptIn(ExperimentalFoundationApi::class, ExperimentalLayoutApi::class, ExperimentalMaterial3Api::class)
@Composable
fun DownloadsStudioScreen(
    initialTab: Int = 0,
    uiState: AuraUiState,
    viewModel: AuraViewModel,
    onBack: () -> Unit,
    onSheetVisibilityChanged: (Boolean) -> Unit = {}
) {
    val auraColors = LocalAuraColors.current
    val focusManager = LocalFocusManager.current
    val scrollStore = LocalAuraScrollStates.current
    val storageContext = LocalContext.current

    var selectedTab by remember(initialTab) {
        val safeInitial = initialTab.coerceIn(0, 1)
        val restored = scrollStore.getString("sub:downloads:tab", safeInitial.toString()).toIntOrNull()?.coerceIn(0, 1)
        mutableIntStateOf(if (safeInitial == 1) 1 else (restored ?: safeInitial))
    } // 0 = Downloaded, 1 = Queue
    val downloadedListState = rememberPreservedLazyListState("sub:downloads:saved")
    val queueListState = rememberPreservedLazyListState("sub:downloads:queue")
    var filterMode by remember { mutableStateOf("all") } // "all" | "multi"
    var sortDescending by remember { mutableStateOf(true) }
    var searchVisible by remember { mutableStateOf(false) }
    var searchQuery by remember { mutableStateOf("") }
    var collapsedSeries by remember { mutableStateOf<Set<Int>>(emptySet()) }
    var batchTargetVideo by remember { mutableStateOf<VideoCard?>(null) }
    var deleteSeriesConfirm by remember { mutableStateOf<Pair<Int, String>?>(null) }
    var deleteEpisodeConfirm by remember { mutableStateOf<OfflineEpisode?>(null) }
    var manageEpisodesVideoId by remember { mutableStateOf<Int?>(null) }
    var showManageSheet by remember { mutableStateOf(false) }
    var showClearAllConfirm by remember { mutableStateOf(false) }
    var showCancelAllConfirm by remember { mutableStateOf(false) }

    val latestOnSheetVisibilityChanged by rememberUpdatedState(onSheetVisibilityChanged)
    LaunchedEffect(
        batchTargetVideo,
        showManageSheet,
        deleteSeriesConfirm,
        deleteEpisodeConfirm,
        manageEpisodesVideoId,
        showClearAllConfirm,
        showCancelAllConfirm
    ) {
        latestOnSheetVisibilityChanged(
            batchTargetVideo != null ||
                showManageSheet ||
                deleteSeriesConfirm != null ||
                deleteEpisodeConfirm != null ||
                manageEpisodesVideoId != null ||
                showClearAllConfirm ||
                showCancelAllConfirm
        )
    }
    DisposableEffect(Unit) {
        onDispose { latestOnSheetVisibilityChanged(false) }
    }
    BackHandler(enabled = searchVisible) {
        searchVisible = false
        searchQuery = ""
    }

    val offlineMediaRoot = remember(viewModel) { viewModel.offlineMediaRootDir() }
    val thumbVersion by OfflineMediaPipeline.thumbnailVersion.collectAsStateWithLifecycle()
    val activeParallelCcKeys by OfflineMediaPipeline.activeCcKeys.collectAsStateWithLifecycle()
    val failedParallelCcErrors by OfflineMediaPipeline.failedCcErrors.collectAsStateWithLifecycle()
    val isCcPausedByUser by OfflineMediaPipeline.isPausedByUser.collectAsStateWithLifecycle()
    val isCcYieldingForeground by OfflineMediaPipeline.isYieldingToForeground.collectAsStateWithLifecycle()
    val parallelCcWorkers by OfflineMediaPipeline.recommendedParallelCcWorkers.collectAsStateWithLifecycle()
    val missingOfflineCcCount = remember(uiState.offlineEpisodes) {
        uiState.offlineEpisodes.count { !it.hasOfflineSubtitles }
    }
    LaunchedEffect(uiState.offlineEpisodes.size, uiState.offlineOnlyMode) {
        if (uiState.offlineEpisodes.isNotEmpty()) {
            viewModel.backfillOfflineMediaIfNeeded()
        }
    }

    var storageStats by remember { mutableStateOf<AuraRepository.Companion.DeviceStorageInfo?>(null) }
    LaunchedEffect(
        storageContext,
        uiState.offlineEpisodes.size,
        uiState.activeDownloads.size,
        uiState.cacheBreakdown.freeStorageBytes
    ) {
        storageStats = withContext(Dispatchers.IO) { AuraRepository.queryDeviceStorageInfo(storageContext) }
    }
    val appBytes = remember(uiState.offlineEpisodes) {
        uiState.offlineEpisodes.sumOf { it.sizeBytes.coerceAtLeast(0L) }
    }
    val freeDeviceBytes = storageStats?.freeBytes ?: 0L
    val capacityHevc = remember(freeDeviceBytes, uiState.offlineEpisodes) {
        AuraRepository.calculateDownloadableEpisodeCount(freeDeviceBytes, DownloadQuality.HEVC, uiState.offlineEpisodes)
    }
    val capacityStd = remember(freeDeviceBytes, uiState.offlineEpisodes) {
        AuraRepository.calculateDownloadableEpisodeCount(freeDeviceBytes, DownloadQuality.STANDARD, uiState.offlineEpisodes)
    }
    val downloadingCountByVideo = remember(uiState.activeDownloads) {
        uiState.activeDownloads.values.groupingBy { it.videoId }.eachCount()
    }
    val activeQueueCount = uiState.activeDownloads.size
    val failedInQueueCount = remember(uiState.activeDownloads) {
        uiState.activeDownloads.values.count { it.failedReason != null }
    }
    val activeWorkersInQueue = remember(uiState.activeDownloads, uiState.isDownloadQueuePaused) {
        uiState.activeDownloads.values.count {
            !uiState.isDownloadQueuePaused &&
                it.isActivelyDownloading &&
                it.failedReason == null &&
                !it.paused &&
                (it.waitingReason == null || it.waitingReason.startsWith("Generating", ignoreCase = true))
        }
    }
    val queueIndicatorColor = when {
        failedInQueueCount > 0 && activeWorkersInQueue == 0 -> auraColors.danger
        uiState.isDownloadQueuePaused -> auraColors.warning
        else -> auraColors.accent
    }

    val activeList = remember(
        uiState.activeDownloads,
        uiState.isDownloadQueuePaused,
        selectedTab,
        searchQuery,
        uiState.knownVideos,
        uiState.detailCache
    ) {
        if (selectedTab == 1) {
            val query = searchQuery.trim()
            uiState.activeDownloads.values
                .filter { item ->
                    if (query.isEmpty()) {
                        true
                    } else {
                        val knownTitle = uiState.knownVideos[item.videoId]?.title.orEmpty()
                        val detailTitle = uiState.detailCache[item.videoId]?.title.orEmpty()
                        item.title.contains(query, ignoreCase = true) ||
                            knownTitle.contains(query, ignoreCase = true) ||
                            detailTitle.contains(query, ignoreCase = true) ||
                            "ep ${item.epNum}".contains(query, ignoreCase = true) ||
                            "ep${item.epNum}".contains(query, ignoreCase = true)
                    }
                }
                .sortedWith(
                    compareBy<ActiveDownload> { item ->
                        val effPaused = item.paused || uiState.isDownloadQueuePaused
                        when {
                            item.failedReason != null -> 4
                            effPaused -> 3
                            item.isActivelyDownloading && item.waitingReason == null -> 0
                            item.waitingReason != null -> 1
                            else -> 2
                        }
                    }
                        .thenBy { it.videoId }
                        .thenBy { it.epNum }
                )
                .distinctBy { it.key }
        } else {
            emptyList()
        }
    }

    val allOfflineGroups = remember(uiState.offlineEpisodes) {
        uiState.offlineEpisodes.groupBy { it.videoId }
    }

    val resolvedCardByVideo = remember(
        allOfflineGroups,
        uiState.knownVideos,
        uiState.homeCatalog,
        uiState.shortDramas,
        uiState.animeDramas,
        uiState.detailCache
    ) {
        allOfflineGroups.mapValues { (vid, eps) ->
            val firstEp = eps.first()
            val catalogCard = uiState.knownVideos[vid]
                ?: uiState.homeCatalog.firstOrNull { it.id == vid }
                ?: uiState.shortDramas.firstOrNull { it.id == vid }
                ?: uiState.animeDramas.firstOrNull { it.id == vid }
            val detail = uiState.detailCache[vid]
            val bestTitle = sequenceOf(
                catalogCard?.title,
                detail?.title,
                eps.firstOrNull { !isGenericFolderTitle(it.title) }?.title,
                firstEp.title
            ).filterNotNull().firstOrNull { !isGenericFolderTitle(it) } ?: firstEp.title.ifBlank { "Drama #$vid" }
            val bestCover = sequenceOf(
                eps.firstOrNull { it.cover.isNotBlank() }?.cover,
                catalogCard?.cover,
                detail?.cover
            ).filterNotNull().firstOrNull { it.isNotBlank() }.orEmpty()
            val maxEp = maxOf(detail?.episodeCount ?: 0, catalogCard?.episodeCount ?: 0, eps.maxOf { it.epNum }, 1)
            catalogCard?.copy(
                title = bestTitle,
                cover = catalogCard.cover.ifBlank { bestCover },
                episodeCount = maxOf(catalogCard.episodeCount, maxEp),
                totalEpisodes = maxOf(catalogCard.totalEpisodes, maxEp)
            ) ?: VideoCard(
                id = vid,
                title = bestTitle,
                cover = bestCover,
                episodeCount = maxEp,
                totalEpisodes = maxEp
            )
        }
    }

    val groupedSeries = remember(allOfflineGroups, resolvedCardByVideo, filterMode, sortDescending, searchQuery) {
        val query = searchQuery.trim()
        val raw = allOfflineGroups.entries
            .filter { (vid, eps) ->
                val matchesFilter = filterMode == "all" || eps.size > 1
                val matchesQuery = query.isEmpty() ||
                    resolvedCardByVideo[vid]?.title?.contains(query, ignoreCase = true) == true ||
                    eps.any { it.title.contains(query, ignoreCase = true) }
                matchesFilter && matchesQuery
            }
        if (sortDescending) {
            raw.sortedByDescending { (_, eps) -> eps.maxOfOrNull { it.downloadedAt } ?: 0L }
        } else {
            raw.sortedBy { (vid, eps) ->
                (resolvedCardByVideo[vid]?.title ?: eps.firstOrNull()?.title.orEmpty()).lowercase(Locale.ROOT)
            }
        }
    }

    val totalSeriesCount = remember(uiState.offlineEpisodes) {
        uiState.offlineEpisodes.map { it.videoId }.distinct().size
    }

    val offlineFeedCards = remember(groupedSeries, resolvedCardByVideo) {
        groupedSeries.mapNotNull { (vid, _) -> resolvedCardByVideo[vid] }
    }

    val backgroundBrush = remember(auraColors.topGlow, auraColors.background, auraColors.canvas) {
        Brush.verticalGradient(
            listOf(auraColors.topGlow, auraColors.background, auraColors.canvas)
        )
    }
    val navBottomPadding = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()

    val isCompactLandscape = LocalConfiguration.current.screenHeightDp < 500
    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(backgroundBrush)
            .statusBarsPadding()
            .displayCutoutPadding()
            .windowInsetsPadding(WindowInsets.navigationBars.only(WindowInsetsSides.Horizontal))
            .testTag("downloads_studio_screen"),
        contentAlignment = Alignment.TopCenter
    ) {
        Column(
            modifier = Modifier
                .widthIn(max = 640.dp)
                .fillMaxSize()
                .imePadding()
        ) {
            // 1. Clean Phone-First Studio Top Bar
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(start = 10.dp, end = 14.dp, top = 8.dp, bottom = 6.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                IconButton(
                    onClick = onBack,
                    modifier = Modifier
                        .size(48.dp)
                        .testTag("downloads_back_button")
                ) {
                    Icon(
                        imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                        contentDescription = "Back",
                        tint = auraColors.textPrimary
                    )
                }
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "Download Folder",
                        style = MaterialTheme.typography.titleLarge,
                        fontWeight = FontWeight.ExtraBold,
                        color = auraColors.textPrimary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Text(
                        text = "$totalSeriesCount ${if (totalSeriesCount == 1) "folder" else "folders"} · ${uiState.offlineEpisodes.size} eps · ${formatBytes(appBytes)}",
                        fontFamily = JetBrainsMono,
                        fontSize = 10.5.sp,
                        color = auraColors.textMuted,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                Surface(
                    onClick = {
                        searchVisible = !searchVisible
                        if (!searchVisible) searchQuery = ""
                    },
                    shape = CircleShape,
                    color = if (searchVisible) auraColors.accentSoft else auraColors.surface1,
                    border = BorderStroke(
                        0.8.dp,
                        if (searchVisible) auraColors.accent.copy(alpha = 0.35f) else auraColors.borderSubtle
                    ),
                    modifier = Modifier
                        .size(48.dp)
                        .testTag("downloads_search_toggle")
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        Icon(
                            imageVector = if (searchVisible) Icons.Default.Close else Icons.Default.Search,
                            contentDescription = "Search downloads",
                            tint = if (searchVisible) auraColors.accent else auraColors.textPrimary,
                            modifier = Modifier.size(19.dp)
                        )
                    }
                }
                Spacer(modifier = Modifier.width(8.dp))
                Surface(
                    onClick = {
                        val target = uiState.homeCatalog.getOrNull(uiState.currentHomeIndex)
                            ?: uiState.homeCatalog.firstOrNull()
                            ?: uiState.knownVideos.values.firstOrNull()
                            ?: offlineFeedCards.firstOrNull()
                        if (target != null) {
                            batchTargetVideo = target
                        } else {
                            viewModel.showToast("Open a drama from Home or Search to batch download")
                        }
                    },
                    shape = CircleShape,
                    color = auraColors.surface1,
                    border = BorderStroke(0.8.dp, auraColors.borderSubtle),
                    modifier = Modifier
                        .size(48.dp)
                        .testTag("downloads_batch_button")
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        Icon(
                            imageVector = Icons.Default.LibraryAdd,
                            contentDescription = "Batch download",
                            tint = auraColors.accent,
                            modifier = Modifier.size(19.dp)
                        )
                    }
                }
            }

            // 2. Expandable Inline Folder Search Bar
            AnimatedVisibility(visible = searchVisible) {
                Surface(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 4.dp),
                    shape = RoundedCornerShape(16.dp),
                    color = auraColors.surface1,
                    border = BorderStroke(0.85.dp, auraColors.borderSubtle)
                ) {
                    TextField(
                        value = searchQuery,
                        onValueChange = { searchQuery = it },
                        placeholder = {
                            Text(
                                text = if (selectedTab == 0) "Search downloaded folders..." else "Search download queue...",
                                color = auraColors.textMuted
                            )
                        },
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                        keyboardActions = KeyboardActions(onSearch = { focusManager.clearFocus() }),
                        leadingIcon = {
                            Icon(
                                imageVector = Icons.Default.Search,
                                contentDescription = null,
                                tint = auraColors.textMuted,
                                modifier = Modifier.size(18.dp)
                            )
                        },
                        trailingIcon = {
                            if (searchQuery.isNotEmpty()) {
                                IconButton(
                                    onClick = { searchQuery = "" },
                                    modifier = Modifier.testTag("downloads_search_clear")
                                ) {
                                    Icon(
                                        imageVector = Icons.Default.Close,
                                        contentDescription = "Clear folder search",
                                        tint = auraColors.textMuted,
                                        modifier = Modifier.size(18.dp)
                                    )
                                }
                            }
                        },
                        colors = TextFieldDefaults.colors(
                            focusedContainerColor = Color.Transparent,
                            unfocusedContainerColor = Color.Transparent,
                            focusedIndicatorColor = Color.Transparent,
                            unfocusedIndicatorColor = Color.Transparent,
                            focusedTextColor = auraColors.textPrimary,
                            unfocusedTextColor = auraColors.textPrimary,
                            cursorColor = auraColors.accent
                        ),
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("downloads_search_input")
                    )
                }
            }

            // 3. Elevated Segmented Capsule Switcher: Downloaded | Queue
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 8.dp)
                    .clip(RoundedCornerShape(16.dp))
                    .background(auraColors.surface2)
                    .border(0.75.dp, auraColors.borderSubtle, RoundedCornerShape(16.dp))
                    .padding(4.dp),
                horizontalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                SegmentedDownloadPill(
                    selected = selectedTab == 0,
                    icon = Icons.Default.Folder,
                    label = "Downloaded",
                    count = uiState.offlineEpisodes.size,
                    indicatorColor = null,
                    onClick = {
                        selectedTab = 0
                        scrollStore.saveString("sub:downloads:tab", "0")
                    },
                    modifier = Modifier
                        .weight(1f)
                        .testTag("downloads_tab_downloaded")
                )
                SegmentedDownloadPill(
                    selected = selectedTab == 1,
                    icon = Icons.Default.Downloading,
                    label = "Queue",
                    count = activeQueueCount,
                    indicatorColor = if (activeQueueCount > 0) queueIndicatorColor else null,
                    onClick = {
                        selectedTab = 1
                        scrollStore.saveString("sub:downloads:tab", "1")
                    },
                    modifier = Modifier
                        .weight(1f)
                        .testTag("downloads_tab_queue")
                )
            }

            if (selectedTab == 0) {
                // DOWNLOADED FOLDERS TAB
                LazyColumn(
                    state = downloadedListState,
                    modifier = Modifier.fillMaxSize(),
                    contentPadding = PaddingValues(
                        start = 16.dp,
                        end = 16.dp,
                        top = 6.dp,
                        bottom = navBottomPadding + 24.dp
                    ),
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    if (activeQueueCount > 0) {
                        item(key = "live_queue_banner") {
                            LiveDownloadBanner(
                                activeDownloads = uiState.activeDownloads,
                                isQueuePaused = uiState.isDownloadQueuePaused,
                                onClick = {
                                    selectedTab = 1
                                    scrollStore.saveString("sub:downloads:tab", "1")
                                }
                            )
                        }
                    }

                    if (com.aurastream.app.data.AuraAdsManager.isAdsEnabled) {
                        item(key = "downloads_partner_banner") {
                            com.aurastream.app.ui.components.AuraBannerAd(placementKey = "downloads")
                        }
                    }

                    // Offline-Only Mode & Binge Quick-Actions Card
                    item(key = "offline_binge_controls_card") {
                        val watchedKeys = remember(uiState.offlineEpisodes, uiState.history) {
                            findWatchedOfflineEpisodeKeys(uiState.offlineEpisodes, uiState.history)
                        }
                        val watchedBytes = remember(watchedKeys, uiState.offlineEpisodes) {
                            if (watchedKeys.isEmpty()) 0L
                            else uiState.offlineEpisodes
                                .filter { watchedKeys.contains(it.videoId to it.epNum) }
                                .sumOf { it.sizeBytes.coerceAtLeast(0L) }
                        }
                        Surface(
                            shape = RoundedCornerShape(20.dp),
                            color = auraColors.surface1,
                            shadowElevation = if (auraColors.isDark) 0.dp else 2.dp,
                            border = BorderStroke(
                                0.85.dp,
                                if (uiState.offlineOnlyMode) auraColors.accent.copy(alpha = 0.55f) else auraColors.borderSubtle
                            ),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(14.dp),
                                verticalArrangement = Arrangement.spacedBy(10.dp)
                            ) {
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clip(RoundedCornerShape(12.dp))
                                        .toggleable(
                                            value = uiState.offlineOnlyMode,
                                            role = androidx.compose.ui.semantics.Role.Switch,
                                            onValueChange = { viewModel.setOfflineOnlyMode(it) }
                                        )
                                        .padding(vertical = 2.dp)
                                        .testTag("downloads_offline_only_toggle"),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Box(
                                        modifier = Modifier
                                            .size(38.dp)
                                            .clip(RoundedCornerShape(11.dp))
                                            .background(
                                                if (uiState.offlineOnlyMode) auraColors.accent.copy(alpha = 0.18f)
                                                else auraColors.surface2
                                            ),
                                        contentAlignment = Alignment.Center
                                    ) {
                                        Icon(
                                            imageVector = if (uiState.offlineOnlyMode) Icons.Default.CloudOff else Icons.Default.Flight,
                                            contentDescription = stringResource(R.string.downloads_offline_only_title),
                                            tint = if (uiState.offlineOnlyMode) auraColors.accent else auraColors.textSecondary,
                                            modifier = Modifier.size(19.dp)
                                        )
                                    }
                                    Spacer(modifier = Modifier.width(12.dp))
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text(
                                            text = stringResource(R.string.downloads_offline_only_title),
                                            style = MaterialTheme.typography.titleSmall,
                                            fontWeight = FontWeight.ExtraBold,
                                            color = auraColors.textPrimary
                                        )
                                        Text(
                                            text = stringResource(R.string.downloads_offline_only_subtitle),
                                            style = MaterialTheme.typography.bodySmall,
                                            fontSize = 11.sp,
                                            color = auraColors.textMuted,
                                            maxLines = 2,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                    }
                                    Spacer(modifier = Modifier.width(8.dp))
                                    Switch(
                                        checked = uiState.offlineOnlyMode,
                                        onCheckedChange = null
                                    )
                                }

                                if (uiState.offlineEpisodes.isNotEmpty()) {
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        Surface(
                                            onClick = { viewModel.startOfflineBingeFeed() },
                                            shape = RoundedCornerShape(50),
                                            color = auraColors.accent,
                                            modifier = Modifier
                                                .weight(1f)
                                                .heightIn(min = 48.dp)
                                                .testTag("downloads_play_all_offline_button")
                                        ) {
                                            Row(
                                                modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
                                                verticalAlignment = Alignment.CenterVertically,
                                                horizontalArrangement = Arrangement.Center
                                            ) {
                                                Icon(
                                                    imageVector = Icons.Default.PlayArrow,
                                                    contentDescription = null,
                                                    tint = auraColors.onAccent,
                                                    modifier = Modifier.size(18.dp)
                                                )
                                                Spacer(modifier = Modifier.width(6.dp))
                                                Text(
                                                    text = stringResource(R.string.downloads_play_all_offline),
                                                    style = MaterialTheme.typography.labelLarge,
                                                    fontWeight = FontWeight.Bold,
                                                    color = auraColors.onAccent,
                                                    maxLines = 1,
                                                    overflow = TextOverflow.Ellipsis
                                                )
                                            }
                                        }
                                        if (watchedKeys.isNotEmpty()) {
                                            Surface(
                                                onClick = { viewModel.cleanWatchedOfflineEpisodes(null) },
                                                shape = RoundedCornerShape(50),
                                                color = auraColors.surface2,
                                                border = BorderStroke(0.8.dp, auraColors.borderSubtle),
                                                modifier = Modifier
                                                    .heightIn(min = 48.dp)
                                                    .testTag("downloads_clean_watched_button")
                                            ) {
                                                Row(
                                                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 10.dp),
                                                    verticalAlignment = Alignment.CenterVertically,
                                                    horizontalArrangement = Arrangement.spacedBy(5.dp)
                                                ) {
                                                    Icon(
                                                        imageVector = Icons.Default.CleaningServices,
                                                        contentDescription = null,
                                                        tint = auraColors.accent,
                                                        modifier = Modifier.size(16.dp)
                                                    )
                                                    Text(
                                                        text = "Clean (${watchedKeys.size})",
                                                        style = MaterialTheme.typography.labelMedium,
                                                        fontWeight = FontWeight.Bold,
                                                        color = auraColors.textPrimary,
                                                        maxLines = 1,
                                                        overflow = TextOverflow.Ellipsis
                                                    )
                                                }
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }

                    // Compact Device Storage Vault Card
                    item(key = "device_storage_card") {
                        val totalBytes = (storageStats?.totalBytes ?: 0L).coerceAtLeast(0L)
                        val freeBytes = (storageStats?.freeBytes ?: 0L).coerceAtLeast(0L)
                        val safeTotal = totalBytes.coerceAtLeast(1L).toFloat()
                        val appFraction = if (totalBytes > 0L && appBytes > 0L) {
                            (appBytes.coerceAtLeast(0L).toFloat() / safeTotal).takeIf { it.isFinite() }?.coerceIn(0.02f, 0.70f) ?: 0.02f
                        } else 0f
                        val freeFraction = if (totalBytes > 0L) {
                            (freeBytes.toFloat() / safeTotal).takeIf { it.isFinite() }?.coerceIn(0.05f, 0.90f) ?: 0.50f
                        } else 0.50f
                        val systemFraction = (1f - appFraction - freeFraction).takeIf { it.isFinite() }?.coerceAtLeast(0.05f) ?: 0.20f
                        val isStorageFull = storageStats != null && freeBytes < AuraRepository.MIN_FREE_STORAGE_RESERVE_BYTES
                        val isLowPhoneSpace = storageStats != null && freeBytes < AuraRepository.MIN_FREE_STORAGE_RESERVE_BYTES * 2L

                        Surface(
                            shape = RoundedCornerShape(20.dp),
                            color = auraColors.surface1,
                            shadowElevation = if (auraColors.isDark) 0.dp else 2.dp,
                            border = BorderStroke(
                                0.85.dp,
                                if (isStorageFull) auraColors.danger.copy(alpha = 0.55f) else auraColors.borderSubtle
                            ),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(14.dp),
                                verticalArrangement = Arrangement.spacedBy(10.dp)
                            ) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Box(
                                        modifier = Modifier
                                            .size(38.dp)
                                            .clip(RoundedCornerShape(11.dp))
                                            .background(if (isStorageFull) auraColors.danger.copy(alpha = 0.14f) else auraColors.accentSoft),
                                        contentAlignment = Alignment.Center
                                    ) {
                                        Icon(
                                            imageVector = if (isStorageFull) Icons.Default.Warning else Icons.Default.Storage,
                                            contentDescription = "Storage",
                                            tint = if (isStorageFull) auraColors.danger else auraColors.accent,
                                            modifier = Modifier.size(19.dp)
                                        )
                                    }
                                    Spacer(modifier = Modifier.width(12.dp))
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text(
                                            text = if (isStorageFull) "Storage Full Guard" else "Device Storage",
                                            style = MaterialTheme.typography.titleSmall,
                                            fontWeight = FontWeight.ExtraBold,
                                            color = if (isStorageFull) auraColors.danger else auraColors.textPrimary
                                        )
                                        Text(
                                            text = if (storageStats != null) {
                                                "${formatBytes(appBytes)} saved · ${formatBytes(freeBytes)} free"
                                            } else {
                                                "${formatBytes(appBytes)} used by downloads"
                                            },
                                            fontFamily = JetBrainsMono,
                                            fontSize = 10.5.sp,
                                            color = if (isLowPhoneSpace) auraColors.danger else auraColors.textMuted,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                    }
                                    Surface(
                                        onClick = { showManageSheet = true },
                                        shape = RoundedCornerShape(50),
                                        color = auraColors.surface2,
                                        border = BorderStroke(0.75.dp, auraColors.borderSubtle),
                                        modifier = Modifier
                                            .heightIn(min = 48.dp)
                                            .testTag("storage_manage_button")
                                    ) {
                                        Box(
                                            modifier = Modifier.padding(horizontal = 13.dp, vertical = 9.dp),
                                            contentAlignment = Alignment.Center
                                        ) {
                                            Text(
                                                text = "Manage",
                                                style = MaterialTheme.typography.labelMedium,
                                                fontWeight = FontWeight.Bold,
                                                color = auraColors.textPrimary
                                            )
                                        }
                                    }
                                }

                                if (storageStats != null) {
                                    Row(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .height(6.dp)
                                            .clip(RoundedCornerShape(50))
                                            .background(auraColors.surface2),
                                        horizontalArrangement = Arrangement.spacedBy(2.dp)
                                    ) {
                                        if (appFraction > 0f) {
                                            Box(
                                                modifier = Modifier
                                                    .weight(appFraction)
                                                    .fillMaxHeight()
                                                    .background(auraColors.accent)
                                            )
                                        }
                                        Box(
                                            modifier = Modifier
                                                .weight(systemFraction)
                                                .fillMaxHeight()
                                                .background(if (auraColors.isDark) Color(0xFF394357) else Color(0xFFD6DFEC))
                                        )
                                        Box(
                                            modifier = Modifier
                                                .weight(freeFraction)
                                                .fillMaxHeight()
                                                .background(if (isStorageFull) auraColors.danger else auraColors.success)
                                        )
                                    }
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.SpaceBetween,
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        Text(
                                            text = if (isStorageFull) {
                                                "Downloads paused to protect device storage"
                                            } else {
                                                "Fits approx. $capacityHevc HEVC eps"
                                            },
                                            fontFamily = JetBrainsMono,
                                            fontSize = 10.sp,
                                            color = if (isStorageFull) auraColors.danger else auraColors.textSecondary,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                            modifier = Modifier.weight(1f, fill = false)
                                        )
                                        Spacer(modifier = Modifier.width(8.dp))
                                        Text(
                                            text = "Total ${formatBytes(totalBytes)}",
                                            fontFamily = JetBrainsMono,
                                            fontSize = 10.sp,
                                            color = auraColors.textMuted
                                        )
                                    }
                                    if (isLowPhoneSpace) {
                                        Surface(
                                            shape = RoundedCornerShape(14.dp),
                                            color = if (isStorageFull) {
                                                auraColors.danger.copy(alpha = 0.11f)
                                            } else {
                                                auraColors.warning.copy(alpha = 0.12f)
                                            },
                                            border = BorderStroke(
                                                0.75.dp,
                                                if (isStorageFull) {
                                                    auraColors.danger.copy(alpha = 0.35f)
                                                } else {
                                                    auraColors.warning.copy(alpha = 0.35f)
                                                }
                                            ),
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .testTag("storage_guard_banner")
                                        ) {
                                            Row(
                                                modifier = Modifier
                                                    .fillMaxWidth()
                                                    .padding(horizontal = 12.dp, vertical = 8.dp),
                                                verticalAlignment = Alignment.CenterVertically,
                                                horizontalArrangement = Arrangement.spacedBy(10.dp)
                                            ) {
                                                Text(
                                                    text = if (isStorageFull) {
                                                        "Below 50 MB safety reserve. Clear cache or remove watched episodes to resume."
                                                    } else {
                                                        "Low space (${formatBytes(freeBytes)} free). Storage guard will pause downloads at 50 MB."
                                                    },
                                                    style = MaterialTheme.typography.labelSmall,
                                                    color = auraColors.textPrimary,
                                                    modifier = Modifier.weight(1f)
                                                )
                                                Surface(
                                                    onClick = { viewModel.clearVideoPrebufferCache(storageContext) },
                                                    shape = RoundedCornerShape(50),
                                                    color = if (isStorageFull) auraColors.danger else auraColors.warning,
                                                    modifier = Modifier
                                                        .heightIn(min = 48.dp)
                                                        .testTag("storage_guard_clear_cache_button")
                                                ) {
                                                    Box(
                                                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                                                        contentAlignment = Alignment.Center
                                                    ) {
                                                        Text(
                                                            text = "Clear Cache",
                                                            style = MaterialTheme.typography.labelSmall,
                                                            fontWeight = FontWeight.Bold,
                                                            color = if (isStorageFull) Color.White else auraColors.onWarning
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

                    if (activeParallelCcKeys.isNotEmpty() || (isCcPausedByUser && missingOfflineCcCount > 0)) {
                        item(key = "parallel_cc_status_bar") {
                            val statusHeadline = when {
                                isCcPausedByUser ->
                                    "Parallel English CC · Paused ($missingOfflineCcCount remaining)"
                                isCcYieldingForeground ->
                                    "Parallel English CC · Yielding to player (${parallelCcWorkers}x)"
                                else ->
                                    "Parallel English CC (${parallelCcWorkers}x) · Syncing ${activeParallelCcKeys.size} offline ${if (activeParallelCcKeys.size == 1) "ep" else "eps"}"
                            }
                            Surface(
                                shape = RoundedCornerShape(14.dp),
                                color = if (isCcPausedByUser) auraColors.surface1 else auraColors.accentSoft,
                                border = BorderStroke(
                                    0.75.dp,
                                    if (isCcPausedByUser) auraColors.borderSubtle else auraColors.accent.copy(alpha = 0.30f)
                                ),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .testTag("downloads_parallel_cc_banner")
                            ) {
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(start = 12.dp, end = 6.dp, top = 6.dp, bottom = 6.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                                ) {
                                    if (isCcPausedByUser) {
                                        Icon(
                                            imageVector = Icons.Default.PauseCircle,
                                            contentDescription = null,
                                            tint = auraColors.textSecondary,
                                            modifier = Modifier.size(16.dp)
                                        )
                                    } else {
                                        CircularProgressIndicator(
                                            modifier = Modifier.size(14.dp),
                                            strokeWidth = 2.dp,
                                            color = auraColors.accent
                                        )
                                    }
                                    Text(
                                        text = statusHeadline,
                                        style = MaterialTheme.typography.labelMedium,
                                        fontWeight = FontWeight.SemiBold,
                                        color = if (isCcPausedByUser) auraColors.textPrimary else auraColors.accent,
                                        maxLines = 2,
                                        overflow = TextOverflow.Ellipsis,
                                        modifier = Modifier.weight(1f)
                                    )
                                    Surface(
                                        onClick = { viewModel.toggleParallelCcPaused() },
                                        shape = RoundedCornerShape(50),
                                        color = if (isCcPausedByUser) auraColors.accent else auraColors.surface1,
                                        border = if (isCcPausedByUser) {
                                            null
                                        } else {
                                            BorderStroke(0.75.dp, auraColors.accent.copy(alpha = 0.35f))
                                        },
                                        modifier = Modifier
                                            .heightIn(min = 48.dp)
                                            .testTag("downloads_parallel_cc_pause_btn")
                                    ) {
                                        Box(
                                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                                            contentAlignment = Alignment.Center
                                        ) {
                                            Text(
                                                text = if (isCcPausedByUser) "Resume" else "Pause",
                                                style = MaterialTheme.typography.labelSmall,
                                                fontWeight = FontWeight.Bold,
                                                color = if (isCcPausedByUser) auraColors.onAccent else auraColors.accent
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    } else if (missingOfflineCcCount > 0 || failedParallelCcErrors.isNotEmpty()) {
                        item(key = "missing_cc_recovery_bar") {
                            val hasError = failedParallelCcErrors.isNotEmpty()
                            val summaryText = if (hasError) {
                                val sampleErr = failedParallelCcErrors.values.firstOrNull().orEmpty()
                                "$missingOfflineCcCount offline ${if (missingOfflineCcCount == 1) "ep" else "eps"} missing CC · ${sampleErr.ifBlank { "Tap Sync CC to retry" }}"
                            } else {
                                "$missingOfflineCcCount offline ${if (missingOfflineCcCount == 1) "episode" else "episodes"} missing English CC"
                            }
                            Surface(
                                shape = RoundedCornerShape(14.dp),
                                color = if (hasError) auraColors.warning.copy(alpha = 0.12f) else auraColors.surface1,
                                border = BorderStroke(
                                    0.75.dp,
                                    if (hasError) auraColors.warning.copy(alpha = 0.35f) else auraColors.borderSubtle
                                ),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .testTag("downloads_missing_cc_banner")
                            ) {
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(start = 12.dp, end = 8.dp, top = 6.dp, bottom = 6.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                                ) {
                                    Icon(
                                        imageVector = Icons.Default.ClosedCaption,
                                        contentDescription = null,
                                        tint = if (hasError) auraColors.warning else auraColors.accent,
                                        modifier = Modifier.size(18.dp)
                                    )
                                    Text(
                                        text = summaryText,
                                        style = MaterialTheme.typography.labelSmall,
                                        color = auraColors.textPrimary,
                                        maxLines = 2,
                                        overflow = TextOverflow.Ellipsis,
                                        modifier = Modifier.weight(1f)
                                    )
                                    Surface(
                                        onClick = {
                                            viewModel.resumeParallelCcAndBackfill()
                                        },
                                        shape = RoundedCornerShape(50),
                                        color = auraColors.accent,
                                        modifier = Modifier
                                            .heightIn(min = 48.dp)
                                            .testTag("downloads_sync_missing_cc_button")
                                    ) {
                                        Box(
                                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                                            contentAlignment = Alignment.Center
                                        ) {
                                            Text(
                                                text = "Sync CC",
                                                style = MaterialTheme.typography.labelSmall,
                                                fontWeight = FontWeight.Bold,
                                                color = auraColors.onAccent
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }

                    // Filter & Sort Toolbar (shown once at least one folder or active filter/search exists)
                    if (allOfflineGroups.isNotEmpty() || searchQuery.isNotBlank() || filterMode != "all") {
                        item(key = "filter_sort_bar") {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    FilterPillChip(
                                        selected = filterMode == "all",
                                        icon = Icons.Default.FolderOpen,
                                        label = "All",
                                        onClick = { filterMode = "all" }
                                    )
                                    FilterPillChip(
                                        selected = filterMode == "multi",
                                        icon = Icons.Default.Layers,
                                        label = "Multi-Ep",
                                        onClick = { filterMode = "multi" }
                                    )
                                }
                                Surface(
                                    onClick = { sortDescending = !sortDescending },
                                    shape = RoundedCornerShape(50),
                                    color = auraColors.surface1,
                                    border = BorderStroke(0.8.dp, auraColors.borderSubtle),
                                    modifier = Modifier.heightIn(min = 48.dp)
                                ) {
                                    Row(
                                        verticalAlignment = Alignment.CenterVertically,
                                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 9.dp)
                                    ) {
                                        Icon(
                                            imageVector = Icons.AutoMirrored.Filled.Sort,
                                            contentDescription = null,
                                            tint = auraColors.textSecondary,
                                            modifier = Modifier.size(15.dp)
                                        )
                                        Spacer(modifier = Modifier.width(5.dp))
                                        Text(
                                            text = if (sortDescending) "Recent" else "A-Z",
                                            style = MaterialTheme.typography.labelMedium,
                                            fontWeight = FontWeight.Bold,
                                            color = auraColors.textPrimary
                                        )
                                    }
                                }
                            }
                        }
                    }

                    if (groupedSeries.isEmpty()) {
                        item {
                            EmptyStateBox(
                                icon = Icons.Default.FolderOff,
                                modifier = Modifier.padding(bottom = 16.dp),
                                title = if (searchQuery.isNotBlank()) "No Matching Folders" else "Download Folder Is Empty",
                                compactVerticalPadding = true,
                                subtitle = if (searchQuery.isNotBlank()) {
                                    "Try a different series title to find saved episodes."
                                } else {
                                    "Save episodes while watching or tap the Library Add icon above to download a full series for offline playback."
                                },
                                ctaLabel = if (searchQuery.isNotBlank()) "Clear Search" else "Batch Download",
                                onCtaClick = {
                                    if (searchQuery.isNotBlank()) {
                                        searchQuery = ""
                                    } else {
                                        val target = uiState.homeCatalog.firstOrNull()
                                            ?: uiState.knownVideos.values.firstOrNull()
                                            ?: offlineFeedCards.firstOrNull()
                                        if (target != null) {
                                            batchTargetVideo = target
                                        } else {
                                            viewModel.selectTab(PrimaryTab.HOME)
                                        }
                                    }
                                }
                            )
                        }
                    } else {
                        items(groupedSeries, key = { it.key }) { (videoId, epList) ->
                            val firstEp = epList.first()
                            val matchingCard = resolvedCardByVideo[videoId] ?: VideoCard(
                                id = videoId,
                                title = firstEp.title,
                                cover = firstEp.cover,
                                episodeCount = epList.maxOf { it.epNum }.coerceAtLeast(1),
                                totalEpisodes = epList.maxOf { it.epNum }.coerceAtLeast(1)
                            )
                            val displayTitle = matchingCard.title
                            val displayCover = matchingCard.cover.ifBlank {
                                epList.firstOrNull { it.cover.isNotBlank() }?.cover.orEmpty()
                            }
                            LaunchedEffect(videoId, displayCover, displayTitle, uiState.offlineOnlyMode) {
                                if ((displayCover.isBlank() || isGenericFolderTitle(displayTitle)) && viewModel.isOnlineRequestsAllowed()) {
                                    viewModel.ensureVideoCoverMetadata(videoId)
                                }
                            }

                            val sortedEps = remember(epList) {
                                epList.sortedByDescending { it.downloadedAt }
                                    .distinctBy { it.epNum }
                                    .sortedBy { it.epNum }
                            }
                            val totalSeriesBytes = remember(sortedEps) {
                                sortedEps.sumOf { it.sizeBytes.coerceAtLeast(0L) }
                            }
                            val seriesHistory = remember(uiState.history, videoId) {
                                uiState.history.firstOrNull { it.id == videoId }
                            }
                            val resumeEpNum = remember(sortedEps, seriesHistory) {
                                val histEp = seriesHistory?.ep
                                if (histEp != null) {
                                    sortedEps.firstOrNull { it.epNum == histEp }?.epNum
                                        ?: sortedEps.firstOrNull { it.epNum > histEp }?.epNum
                                        ?: sortedEps.first().epNum
                                } else {
                                    sortedEps.first().epNum
                                }
                            }
                            val isExpanded = !collapsedSeries.contains(videoId)
                            val downloadingCount = downloadingCountByVideo[videoId] ?: 0
                            var showFolderMenu by remember(videoId) { mutableStateOf(false) }
                            val suppressModalsForFolderMenu = com.aurastream.app.ui.components.LocalSuppressModalOverlays.current
                            LaunchedEffect(suppressModalsForFolderMenu) {
                                if (suppressModalsForFolderMenu && showFolderMenu) {
                                    showFolderMenu = false
                                }
                            }

                            val openSeriesAtEpisode: (Int) -> Unit = { targetEp ->
                                viewModel.openOfflineFolderFeed(matchingCard, sortedEps, targetEp)
                            }

                            Surface(
                                shape = RoundedCornerShape(22.dp),
                                color = auraColors.surface1,
                                shadowElevation = if (auraColors.isDark) 0.dp else 2.dp,
                                border = BorderStroke(0.85.dp, auraColors.borderSubtle),
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Column(modifier = Modifier.fillMaxWidth()) {
                                    // Clean Phone-First Series Folder Header
                                    Row(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .clickable {
                                                collapsedSeries = if (isExpanded) collapsedSeries + videoId else collapsedSeries - videoId
                                            }
                                            .padding(start = 14.dp, end = 6.dp, top = 12.dp, bottom = 12.dp),
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        val resolvedFolderCover = remember(videoId, displayCover, sortedEps.size, thumbVersion) {
                                            OfflineMediaPipeline.resolveBestOfflineFolderCover(
                                                offlineMediaRoot = offlineMediaRoot,
                                                videoId = videoId,
                                                episodes = sortedEps,
                                                remoteCover = displayCover
                                            )
                                        }
                                        Box(
                                            modifier = Modifier
                                                .width(60.dp)
                                                .height(82.dp)
                                                .clip(RoundedCornerShape(12.dp))
                                                .border(0.75.dp, auraColors.borderSubtle, RoundedCornerShape(12.dp))
                                        ) {
                                            DecryptingCoverImage(
                                                coverUrl = resolvedFolderCover,
                                                title = displayTitle,
                                                seedId = videoId,
                                                maxDecodeDimensionPx = 320,
                                                modifier = Modifier.fillMaxSize()
                                            )
                                            Box(
                                                modifier = Modifier
                                                    .align(Alignment.BottomCenter)
                                                    .fillMaxWidth()
                                                    .background(auraColors.accent.copy(alpha = 0.92f))
                                                    .padding(horizontal = 2.dp, vertical = 2.dp),
                                                contentAlignment = Alignment.Center
                                            ) {
                                                Text(
                                                    text = "${sortedEps.size} EP",
                                                    fontFamily = JetBrainsMono,
                                                    fontSize = 8.5.sp,
                                                    fontWeight = FontWeight.Bold,
                                                    color = auraColors.onAccent,
                                                    maxLines = 1,
                                                    softWrap = false
                                                )
                                            }
                                        }

                                        Spacer(modifier = Modifier.width(12.dp))

                                        Column(modifier = Modifier.weight(1f)) {
                                            Text(
                                                text = displayTitle,
                                                style = MaterialTheme.typography.titleMedium,
                                                fontWeight = FontWeight.ExtraBold,
                                                color = auraColors.textPrimary,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis
                                            )
                                            Spacer(modifier = Modifier.height(3.dp))
                                            val ccReadyCount = sortedEps.count { it.hasOfflineSubtitles }
                                            val ccMetaBadge = when {
                                                ccReadyCount == sortedEps.size && sortedEps.isNotEmpty() -> " · EN CC"
                                                ccReadyCount > 0 -> " · $ccReadyCount/${sortedEps.size} CC"
                                                else -> ""
                                            }
                                            Text(
                                                text = formatBytes(totalSeriesBytes) +
                                                    (if (seriesHistory != null) " · Resume Ep $resumeEpNum" else " · Offline Ready") +
                                                    ccMetaBadge,
                                                fontFamily = JetBrainsMono,
                                                fontSize = 10.5.sp,
                                                color = auraColors.textSecondary,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis
                                            )
                                            Spacer(modifier = Modifier.height(5.dp))
                                            Row(
                                                verticalAlignment = Alignment.CenterVertically,
                                                horizontalArrangement = Arrangement.spacedBy(5.dp)
                                            ) {
                                                if (downloadingCount > 0) {
                                                    Box(
                                                        modifier = Modifier
                                                            .size(6.5.dp)
                                                            .clip(CircleShape)
                                                            .background(auraColors.accent)
                                                    )
                                                    Text(
                                                        text = "Downloading · $downloadingCount queued",
                                                        style = MaterialTheme.typography.labelSmall,
                                                        fontWeight = FontWeight.Bold,
                                                        color = auraColors.accent,
                                                        maxLines = 1,
                                                        overflow = TextOverflow.Ellipsis,
                                                        modifier = Modifier.weight(1f, fill = false)
                                                    )
                                                    Spacer(modifier = Modifier.width(2.dp))
                                                    Icon(
                                                        imageVector = if (isExpanded) Icons.Default.ExpandLess else Icons.Default.ExpandMore,
                                                        contentDescription = if (isExpanded) "Collapse" else "Expand",
                                                        tint = auraColors.textMuted,
                                                        modifier = Modifier.size(16.dp)
                                                    )
                                                } else {
                                                    Icon(
                                                        imageVector = Icons.Default.CheckCircle,
                                                        contentDescription = null,
                                                        tint = auraColors.success,
                                                        modifier = Modifier.size(13.dp)
                                                    )
                                                    Text(
                                                        text = "Saved on device",
                                                        style = MaterialTheme.typography.labelSmall,
                                                        fontWeight = FontWeight.SemiBold,
                                                        color = auraColors.success,
                                                        maxLines = 1,
                                                        overflow = TextOverflow.Ellipsis,
                                                        modifier = Modifier.weight(1f, fill = false)
                                                    )
                                                    Spacer(modifier = Modifier.width(2.dp))
                                                    Icon(
                                                        imageVector = if (isExpanded) Icons.Default.ExpandLess else Icons.Default.ExpandMore,
                                                        contentDescription = if (isExpanded) "Collapse" else "Expand",
                                                        tint = auraColors.textMuted,
                                                        modifier = Modifier.size(16.dp)
                                                    )
                                                }
                                            }
                                        }

                                        IconButton(
                                            onClick = { openSeriesAtEpisode(resumeEpNum) },
                                            modifier = Modifier.size(48.dp)
                                        ) {
                                            Box(
                                                modifier = Modifier
                                                    .size(38.dp)
                                                    .clip(CircleShape)
                                                    .background(auraColors.accent),
                                                contentAlignment = Alignment.Center
                                            ) {
                                                Icon(
                                                    imageVector = Icons.Default.PlayArrow,
                                                    contentDescription = "Play $displayTitle",
                                                    tint = auraColors.onAccent,
                                                    modifier = Modifier.size(21.dp)
                                                )
                                            }
                                        }

                                        Box {
                                            IconButton(
                                                onClick = { showFolderMenu = true },
                                                modifier = Modifier.size(48.dp)
                                            ) {
                                                Icon(
                                                    imageVector = Icons.Default.MoreVert,
                                                    contentDescription = "Folder options",
                                                    tint = auraColors.textMuted,
                                                    modifier = Modifier.size(20.dp)
                                                )
                                            }
                                            DropdownMenu(
                                                expanded = showFolderMenu,
                                                onDismissRequest = { showFolderMenu = false },
                                                containerColor = auraColors.surface1
                                            ) {
                                                DropdownMenuItem(
                                                    text = { Text(stringResource(R.string.downloads_more_episodes)) },
                                                    leadingIcon = {
                                                        Icon(Icons.Default.LibraryAdd, contentDescription = null, modifier = Modifier.size(18.dp))
                                                    },
                                                    onClick = {
                                                        showFolderMenu = false
                                                        batchTargetVideo = matchingCard
                                                    }
                                                )
                                                DropdownMenuItem(
                                                    text = { Text(stringResource(R.string.downloads_manage_episodes)) },
                                                    leadingIcon = {
                                                        Icon(Icons.Default.DeleteSweep, contentDescription = null, modifier = Modifier.size(18.dp))
                                                    },
                                                    onClick = {
                                                        showFolderMenu = false
                                                        manageEpisodesVideoId = videoId
                                                    }
                                                )
                                                val missingCcCount = sortedEps.count { !it.hasOfflineSubtitles }
                                                if (missingCcCount > 0) {
                                                    DropdownMenuItem(
                                                        text = { Text(stringResource(R.string.downloads_generate_missing_cc_count, missingCcCount)) },
                                                        leadingIcon = {
                                                            Icon(
                                                                Icons.Default.ClosedCaption,
                                                                contentDescription = null,
                                                                tint = auraColors.accent,
                                                                modifier = Modifier.size(18.dp)
                                                            )
                                                        },
                                                        onClick = {
                                                            showFolderMenu = false
                                                            viewModel.generateMissingOfflineSubtitlesForSeries(videoId)
                                                        }
                                                    )
                                                }
                                                val folderWatchedKeys = findWatchedOfflineEpisodeKeys(
                                                    offlineEpisodes = uiState.offlineEpisodes,
                                                    history = uiState.history,
                                                    videoIdFilter = videoId
                                                )
                                                if (folderWatchedKeys.isNotEmpty()) {
                                                    DropdownMenuItem(
                                                        text = {
                                                            Text(
                                                                stringResource(
                                                                    R.string.downloads_clean_watched_count,
                                                                    folderWatchedKeys.size
                                                                )
                                                            )
                                                        },
                                                        leadingIcon = {
                                                            Icon(
                                                                Icons.Default.CleaningServices,
                                                                contentDescription = null,
                                                                tint = auraColors.accent,
                                                                modifier = Modifier.size(18.dp)
                                                            )
                                                        },
                                                        onClick = {
                                                            showFolderMenu = false
                                                            viewModel.cleanWatchedOfflineEpisodes(videoId)
                                                        }
                                                    )
                                                }
                                                DropdownMenuItem(
                                                    text = { Text(stringResource(R.string.downloads_delete_folder), color = auraColors.danger) },
                                                    leadingIcon = {
                                                        Icon(
                                                            Icons.Default.DeleteOutline,
                                                            contentDescription = null,
                                                            tint = auraColors.danger,
                                                            modifier = Modifier.size(18.dp)
                                                        )
                                                    },
                                                    onClick = {
                                                        showFolderMenu = false
                                                        deleteSeriesConfirm = videoId to displayTitle
                                                    }
                                                )
                                            }
                                        }
                                    }

                                    // Collapsible Episode Shelf
                                    AnimatedVisibility(visible = isExpanded) {
                                        Column(modifier = Modifier.fillMaxWidth()) {
                                            HorizontalDivider(
                                                color = auraColors.borderSubtle,
                                                thickness = 0.6.dp,
                                                modifier = Modifier.padding(horizontal = 14.dp)
                                            )
                                            LazyRow(
                                                modifier = Modifier.fillMaxWidth(),
                                                contentPadding = PaddingValues(start = 14.dp, end = 14.dp, top = 12.dp, bottom = 14.dp),
                                                horizontalArrangement = Arrangement.spacedBy(10.dp)
                                            ) {
                                                items(
                                                    items = sortedEps,
                                                    key = { "${it.videoId}_${it.epNum}" }
                                                ) { epItem ->
                                                    val hist = seriesHistory
                                                    val isResumeEp = hist?.ep == epItem.epNum
                                                    val isWatchedEp = hist != null && (
                                                        epItem.epNum < hist.ep ||
                                                            (isResumeEp && hist.dur > 0 && hist.t * 10 >= hist.dur * 9)
                                                        )
                                                    val progressFraction = when {
                                                        isWatchedEp -> 1f
                                                        hist != null && epItem.epNum == hist.ep && hist.dur > 0 ->
                                                            (hist.t.toFloat() / hist.dur.toFloat()).coerceIn(0.08f, 0.95f)
                                                        isResumeEp -> 0.35f
                                                        else -> 0f
                                                    }
                                                    Column(
                                                        modifier = Modifier
                                                            .width(120.dp)
                                                            .clip(RoundedCornerShape(12.dp))
                                                            .combinedClickable(
                                                                onClick = { openSeriesAtEpisode(epItem.epNum) },
                                                                onLongClick = { deleteEpisodeConfirm = epItem }
                                                            )
                                                            .padding(bottom = 2.dp)
                                                    ) {
                                                        Box(
                                                            modifier = Modifier
                                                                .fillMaxWidth()
                                                                .aspectRatio(1.55f)
                                                                .clip(RoundedCornerShape(10.dp))
                                                                .border(
                                                                    width = if (isResumeEp) 1.3.dp else 0.65.dp,
                                                                    color = if (isResumeEp) auraColors.accent else auraColors.borderSubtle,
                                                                    shape = RoundedCornerShape(10.dp)
                                                                )
                                                        ) {
                                                            val epKey = "${epItem.videoId}:${epItem.epNum}"
                                                            val isGeneratingCc = activeParallelCcKeys.contains(epKey)
                                                            val resolvedEpThumb = remember(epItem.videoId, epItem.epNum, epItem.cover, displayCover, thumbVersion) {
                                                                OfflineMediaPipeline.resolveBestOfflineEpisodeThumb(
                                                                    offlineMediaRoot = offlineMediaRoot,
                                                                    episode = epItem,
                                                                    fallbackRemoteCover = displayCover
                                                                )
                                                            }
                                                            DecryptingCoverImage(
                                                                coverUrl = resolvedEpThumb,
                                                                title = displayTitle,
                                                                seedId = epItem.videoId + epItem.epNum,
                                                                maxDecodeDimensionPx = 320,
                                                                modifier = Modifier.fillMaxSize()
                                                            )
                                                            Box(
                                                                modifier = Modifier
                                                                    .align(Alignment.TopStart)
                                                                    .padding(5.dp)
                                                                    .clip(RoundedCornerShape(5.dp))
                                                                    .background(auraColors.accent.copy(alpha = 0.90f))
                                                                    .padding(horizontal = 5.dp, vertical = 1.5.dp)
                                                            ) {
                                                                Text(
                                                                    text = "EP ${epItem.epNum}",
                                                                    fontFamily = JetBrainsMono,
                                                                    fontSize = 8.5.sp,
                                                                    fontWeight = FontWeight.Bold,
                                                                    color = auraColors.onAccent,
                                                                    maxLines = 1,
                                                                    softWrap = false
                                                                )
                                                            }
                                                            if (isWatchedEp || isResumeEp) {
                                                                Box(
                                                                    modifier = Modifier
                                                                        .align(Alignment.TopEnd)
                                                                        .padding(5.dp)
                                                                        .clip(RoundedCornerShape(5.dp))
                                                                        .background(
                                                                            if (isWatchedEp) Color(0xFF059669) else auraColors.accent
                                                                        )
                                                                        .padding(horizontal = 5.dp, vertical = 1.5.dp)
                                                                ) {
                                                                    Text(
                                                                        text = if (isWatchedEp) "DONE" else "NEXT",
                                                                        fontFamily = JetBrainsMono,
                                                                        fontSize = 8.sp,
                                                                        fontWeight = FontWeight.Bold,
                                                                        color = if (isWatchedEp) Color.White else auraColors.onAccent,
                                                                        maxLines = 1,
                                                                        softWrap = false
                                                                    )
                                                                }
                                                            }
                                                            if (epItem.hasOfflineSubtitles || isGeneratingCc) {
                                                                Box(
                                                                    modifier = Modifier
                                                                        .align(Alignment.BottomEnd)
                                                                        .padding(end = 5.dp, bottom = if (progressFraction > 0f) 6.dp else 5.dp)
                                                                        .clip(RoundedCornerShape(4.dp))
                                                                        .background(
                                                                            if (epItem.hasOfflineSubtitles) {
                                                                                Color(0xFF059669).copy(alpha = 0.92f)
                                                                            } else {
                                                                                Color.Black.copy(alpha = 0.72f)
                                                                            }
                                                                        )
                                                                        .padding(horizontal = 4.dp, vertical = 1.dp)
                                                                ) {
                                                                    Text(
                                                                        text = if (epItem.hasOfflineSubtitles) "CC" else "CC...",
                                                                        fontFamily = JetBrainsMono,
                                                                        fontSize = 7.5.sp,
                                                                        fontWeight = FontWeight.Bold,
                                                                        color = Color.White,
                                                                        maxLines = 1,
                                                                        softWrap = false
                                                                    )
                                                                }
                                                            }
                                                            if (progressFraction > 0f) {
                                                                Box(
                                                                    modifier = Modifier
                                                                        .align(Alignment.BottomStart)
                                                                        .fillMaxWidth()
                                                                        .height(3.dp)
                                                                        .background(Color.Black.copy(alpha = 0.45f))
                                                                ) {
                                                                    Box(
                                                                        modifier = Modifier
                                                                            .fillMaxHeight()
                                                                            .fillMaxWidth(progressFraction)
                                                                            .background(
                                                                                if (isWatchedEp) auraColors.success else auraColors.accent
                                                                            )
                                                                    )
                                                                }
                                                            }
                                                        }
                                                        Spacer(modifier = Modifier.height(6.dp))
                                                        Text(
                                                            text = "Episode ${epItem.epNum}",
                                                            style = MaterialTheme.typography.labelLarge,
                                                            fontWeight = FontWeight.Bold,
                                                            color = if (isResumeEp) auraColors.accent else auraColors.textPrimary,
                                                            maxLines = 1,
                                                            overflow = TextOverflow.Ellipsis
                                                        )
                                                        Text(
                                                            text = formatBytes(epItem.sizeBytes),
                                                            fontFamily = JetBrainsMono,
                                                            fontSize = 10.sp,
                                                            color = auraColors.textMuted,
                                                            maxLines = 1,
                                                            overflow = TextOverflow.Ellipsis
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
            } else {
                // QUEUE TAB — Mission Control
                LazyColumn(
                    state = queueListState,
                    modifier = Modifier.fillMaxSize(),
                    contentPadding = PaddingValues(
                        start = 16.dp,
                        end = 16.dp,
                        top = 6.dp,
                        bottom = navBottomPadding + 24.dp
                    ),
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    if (activeList.isEmpty()) {
                        item(key = "queue_empty") {
                            if (searchQuery.isNotBlank() && activeQueueCount > 0) {
                                EmptyStateBox(
                                    icon = Icons.Default.SearchOff,
                                    title = "No Matching Queue Items",
                                    subtitle = "No queued downloads match \"$searchQuery\".",
                                    ctaLabel = "Clear Search",
                                    onCtaClick = { searchQuery = "" }
                                )
                            } else {
                                EmptyStateBox(
                                    icon = Icons.Default.CheckCircleOutline,
                                    title = "Download Queue Is Clear",
                                    subtitle = "All scheduled episodes have finished downloading. Queue a series anytime for offline viewing.",
                                    ctaLabel = "Queue Series",
                                    onCtaClick = {
                                        val target = uiState.homeCatalog.firstOrNull()
                                            ?: uiState.knownVideos.values.firstOrNull()
                                            ?: offlineFeedCards.firstOrNull()
                                        if (target != null) {
                                            batchTargetVideo = target
                                        } else {
                                            viewModel.selectTab(PrimaryTab.HOME)
                                        }
                                    }
                                )
                            }
                        }
                    } else {
                        item(key = "queue_command_deck") {
                            val failedCount = activeList.count { it.failedReason != null }
                            val pausedCount = activeList.count {
                                (it.paused || uiState.isDownloadQueuePaused) && it.failedReason == null
                            }
                            val retryingCount = activeList.count {
                                !uiState.isDownloadQueuePaused && it.failedReason == null && !it.paused && it.waitingReason != null
                            }
                            val activeWorkers = activeList.filter {
                                !uiState.isDownloadQueuePaused &&
                                    it.isActivelyDownloading &&
                                    it.failedReason == null &&
                                    !it.paused &&
                                    it.waitingReason == null
                            }
                            val activeCount = activeWorkers.size
                            val queuedCount = (activeList.size - failedCount - pausedCount - retryingCount - activeCount)
                                .coerceAtLeast(0)
                            val totalSpeedBytesPerSec = activeWorkers.sumOf { it.speedBytesPerSec.coerceAtLeast(0L) }
                            val summaryParts = buildList {
                                if (activeCount > 0) add("$activeCount ACTIVE")
                                if (queuedCount > 0) add("$queuedCount QUEUED")
                                if (retryingCount > 0) add("$retryingCount WAITING")
                                if (pausedCount > 0) add("$pausedCount PAUSED")
                                if (failedCount > 0) add("$failedCount FAILED")
                                if (isEmpty()) add("0 ACTIVE")
                            }
                            val dotColor = when {
                                failedCount > 0 && activeCount == 0 && retryingCount == 0 -> auraColors.danger
                                uiState.isDownloadQueuePaused || retryingCount > 0 -> auraColors.warning
                                else -> auraColors.accent
                            }
                            val hasPausableOrResumable = activeCount + queuedCount + pausedCount + retryingCount > 0

                            Surface(
                                shape = RoundedCornerShape(20.dp),
                                color = auraColors.surface1,
                                shadowElevation = if (auraColors.isDark) 0.dp else 2.dp,
                                border = BorderStroke(0.85.dp, auraColors.borderSubtle),
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Column(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(14.dp),
                                    verticalArrangement = Arrangement.spacedBy(12.dp)
                                ) {
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.SpaceBetween
                                    ) {
                                        Row(
                                            verticalAlignment = Alignment.CenterVertically,
                                            modifier = Modifier.weight(1f, fill = false)
                                        ) {
                                            Box(
                                                modifier = Modifier
                                                    .size(8.dp)
                                                    .clip(CircleShape)
                                                    .background(dotColor)
                                            )
                                            Spacer(modifier = Modifier.width(8.dp))
                                            Text(
                                                text = summaryParts.joinToString(" · "),
                                                fontFamily = JetBrainsMono,
                                                fontSize = 11.sp,
                                                fontWeight = FontWeight.Bold,
                                                color = auraColors.textPrimary,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis
                                            )
                                        }
                                        if (totalSpeedBytesPerSec > 0L) {
                                            Spacer(modifier = Modifier.width(8.dp))
                                            Text(
                                                text = "${formatBytes(totalSpeedBytesPerSec)}/s",
                                                fontFamily = JetBrainsMono,
                                                fontSize = 11.sp,
                                                fontWeight = FontWeight.Bold,
                                                color = auraColors.accent,
                                                maxLines = 1,
                                                softWrap = false,
                                                modifier = Modifier
                                                    .clip(RoundedCornerShape(50))
                                                    .background(auraColors.accentSoft)
                                                    .padding(horizontal = 9.dp, vertical = 3.dp)
                                            )
                                        }
                                    }

                                    if (activeCount > 0 && !uiState.isDownloadQueuePaused) {
                                        Row(
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .clip(RoundedCornerShape(12.dp))
                                                .background(auraColors.accentSoft)
                                                .border(0.7.dp, auraColors.accent.copy(alpha = 0.28f), RoundedCornerShape(12.dp))
                                                .padding(horizontal = 11.dp, vertical = 7.dp)
                                                .testTag("downloads_background_engine_badge"),
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                                        ) {
                                            Icon(
                                                imageVector = Icons.Default.Bolt,
                                                contentDescription = "Full-speed background downloads active",
                                                tint = auraColors.accent,
                                                modifier = Modifier.size(15.dp)
                                            )
                                            Text(
                                                text = "Full-speed background engine active · Keeps downloading if you exit or minimize",
                                                style = MaterialTheme.typography.labelSmall,
                                                fontWeight = FontWeight.SemiBold,
                                                color = auraColors.textPrimary,
                                                maxLines = 2,
                                                overflow = TextOverflow.Ellipsis
                                            )
                                        }
                                    }

                                    FlowRow(
                                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                                        verticalArrangement = Arrangement.spacedBy(8.dp)
                                    ) {
                                        if (hasPausableOrResumable || uiState.isDownloadQueuePaused) {
                                            QueueCommandPill(
                                                icon = if (uiState.isDownloadQueuePaused) Icons.Default.PlayArrow else Icons.Default.Pause,
                                                label = if (uiState.isDownloadQueuePaused) "Resume All" else "Pause All",
                                                tint = auraColors.accent,
                                                container = auraColors.accentSoft,
                                                onClick = { viewModel.togglePauseAllDownloads() },
                                                modifier = Modifier.testTag("toggle_pause_all_downloads_button")
                                            )
                                        }
                                        if (failedCount > 0 || retryingCount > 0) {
                                            QueueCommandPill(
                                                icon = Icons.Default.Refresh,
                                                label = if (failedCount > 0 && retryingCount == 0) "Retry Failed" else "Retry All",
                                                tint = auraColors.warning,
                                                container = auraColors.warning.copy(alpha = 0.14f),
                                                onClick = { viewModel.retryAllFailedDownloads() },
                                                modifier = Modifier.testTag("retry_failed_downloads_button")
                                            )
                                        }
                                        QueueCommandPill(
                                            icon = Icons.Default.Close,
                                            label = "Cancel All",
                                            tint = auraColors.danger,
                                            container = auraColors.danger.copy(alpha = 0.12f),
                                            onClick = { showCancelAllConfirm = true },
                                            modifier = Modifier.testTag("cancel_all_downloads_button")
                                        )
                                    }
                                }
                            }
                        }

                        items(activeList, key = { it.key }) { item ->
                            val knownMeta = uiState.knownVideos[item.videoId]
                            val detailMeta = uiState.detailCache[item.videoId]
                            val bestTitle = sequenceOf(
                                knownMeta?.title,
                                detailMeta?.title,
                                item.title.substringBefore(" - EP")
                            ).firstOrNull { !it.isNullOrBlank() && !isGenericFolderTitle(it) }
                                ?: item.title.substringBefore(" - EP").ifBlank { item.title }
                            val bestCover = sequenceOf(
                                item.cover,
                                knownMeta?.cover,
                                detailMeta?.cover
                            ).firstOrNull { !it.isNullOrBlank() }.orEmpty()
                            LaunchedEffect(item.videoId, bestCover, bestTitle, uiState.offlineOnlyMode) {
                                if ((bestCover.isBlank() || isGenericFolderTitle(bestTitle)) && viewModel.isOnlineRequestsAllowed()) {
                                    viewModel.ensureVideoCoverMetadata(item.videoId)
                                }
                            }
                            QueueItemCard(
                                item = item,
                                resolvedTitle = bestTitle,
                                resolvedCover = bestCover,
                                isPaused = item.paused || uiState.isDownloadQueuePaused,
                                onTogglePause = { viewModel.togglePauseDownload(item.key) },
                                onRetry = { viewModel.retryDownload(item.key) },
                                onCancel = { viewModel.cancelActiveDownload(item.key) }
                            )
                        }
                    }
                }
            }
        }
    }

    if (!com.aurastream.app.ui.components.LocalSuppressModalOverlays.current) {
    batchTargetVideo?.let { targetVideo ->
        LaunchedEffect(targetVideo.id) {
            viewModel.ensureVideoDetailLoaded(targetVideo.id, 1)
        }
        val detailEps = uiState.detailCache[targetVideo.id]?.episodeCount ?: 0
        val knownEps = uiState.knownVideos[targetVideo.id]?.episodeCount ?: 0
        val resolvedTotalEps = maxOf(targetVideo.episodeCount, detailEps, knownEps, 1)
        DownloadAndBatchSheet(
            video = targetVideo,
            currentEp = 1,
            totalEpisodesOverride = resolvedTotalEps,
            defaultQuality = uiState.downloadQuality,
            offlineEpisodes = uiState.offlineEpisodes,
            activeDownloads = uiState.activeDownloads,
            onDownloadSingle = { ep, q -> viewModel.downloadEpisodeOffline(targetVideo, ep, q) },
            onDownloadBatch = { eps, q ->
                viewModel.batchDownloadEpisodes(targetVideo, eps, q)
                batchTargetVideo = null
                selectedTab = 1
                scrollStore.saveString("sub:downloads:tab", "1")
            },
            onDismiss = { batchTargetVideo = null }
        )
    }

    deleteEpisodeConfirm?.let { epItem ->
        AlertDialog(
            onDismissRequest = { deleteEpisodeConfirm = null },
            containerColor = auraColors.surface1,
            titleContentColor = auraColors.textPrimary,
            textContentColor = auraColors.textSecondary,
            title = { Text(stringResource(R.string.downloads_delete_episode_title, epItem.epNum)) },
            text = {
                Text(stringResource(R.string.downloads_delete_episode_message, epItem.epNum, formatBytes(epItem.sizeBytes)))
            },
            confirmButton = {
                Button(
                    colors = ButtonDefaults.buttonColors(containerColor = auraColors.danger),
                    onClick = {
                        viewModel.deleteOfflineEpisode(epItem.videoId, epItem.epNum)
                        deleteEpisodeConfirm = null
                    }
                ) {
                    Text(stringResource(R.string.action_delete), color = Color.White)
                }
            },
            dismissButton = {
                TextButton(onClick = { deleteEpisodeConfirm = null }) {
                    Text(stringResource(R.string.action_cancel))
                }
            }
        )
    }

    // Phone-First Manage Episodes Bottom Sheet
    manageEpisodesVideoId?.let { vid ->
        val folderCard = resolvedCardByVideo[vid]
        val folderEps = remember(uiState.offlineEpisodes, vid) {
            uiState.offlineEpisodes.filter { it.videoId == vid }.sortedBy { it.epNum }
        }
        val seriesHistory = remember(uiState.history, vid) {
            uiState.history.firstOrNull { it.id == vid }
        }
        var selectedEpNums by remember(vid) { mutableStateOf<Set<Int>>(emptySet()) }
        LaunchedEffect(vid, folderEps) {
            val validNums = folderEps.map { it.epNum }.toSet()
            selectedEpNums = selectedEpNums.intersect(validNums)
            if (folderEps.isEmpty()) manageEpisodesVideoId = null
        }
        val watchedEpNums = remember(folderEps, seriesHistory) {
            if (seriesHistory == null) {
                emptySet()
            } else {
                folderEps.filter { ep ->
                    ep.epNum < seriesHistory.ep ||
                        (ep.epNum == seriesHistory.ep && seriesHistory.dur > 0 && seriesHistory.t * 10 >= seriesHistory.dur * 9)
                }.map { it.epNum }.toSet()
            }
        }
        val selectedBytes = remember(folderEps, selectedEpNums) {
            folderEps.filter { selectedEpNums.contains(it.epNum) }.sumOf { it.sizeBytes.coerceAtLeast(0L) }
        }
        if (folderEps.isNotEmpty()) {
            val manageEpisodesSheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
            ModalBottomSheet(
                onDismissRequest = { manageEpisodesVideoId = null },
                sheetState = manageEpisodesSheetState,
                containerColor = auraColors.surface1,
                contentColor = auraColors.textPrimary,
                shape = RoundedCornerShape(topStart = 26.dp, topEnd = 26.dp),
                dragHandle = { BottomSheetDefaults.DragHandle(color = auraColors.borderSubtle) }
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .displayCutoutPadding()
                        .navigationBarsPadding()
                        .padding(start = 20.dp, end = 20.dp, bottom = 22.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    Column {
                        Text(
                            text = folderCard?.title ?: "Manage Episodes",
                            style = MaterialTheme.typography.titleLarge,
                            fontWeight = FontWeight.ExtraBold,
                            color = auraColors.textPrimary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        Text(
                            text = if (selectedEpNums.isEmpty()) {
                                "${formatCountLabel(folderEps.size, "downloaded episode")} · Select to remove"
                            } else {
                                "${selectedEpNums.size} selected · ${formatBytes(selectedBytes)}"
                            },
                            fontFamily = JetBrainsMono,
                            fontSize = 11.sp,
                            color = if (selectedEpNums.isEmpty()) auraColors.textMuted else auraColors.accent
                        )
                    }

                    val missingCcEps = folderEps.filter { !it.hasOfflineSubtitles }
                    val isBatchGeneratingCc = missingCcEps.any { ep ->
                        val epKey = "${ep.videoId}:${ep.epNum}"
                        uiState.subtitleTracks[epKey]?.isGenerating == true || activeParallelCcKeys.contains(epKey)
                    }
                    LazyRow(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        item(key = "select_all") {
                            val allSelected = selectedEpNums.size == folderEps.size
                            FilterChip(
                                selected = allSelected,
                                onClick = {
                                    selectedEpNums = if (allSelected) emptySet() else folderEps.map { it.epNum }.toSet()
                                },
                                label = { Text(if (allSelected) "Clear All" else "Select All") },
                                modifier = Modifier
                                    .heightIn(min = 48.dp)
                                    .testTag("manage_select_all_chip")
                            )
                        }
                        if (watchedEpNums.isNotEmpty()) {
                            item(key = "watched") {
                                val watchedSelected = selectedEpNums == watchedEpNums
                                FilterChip(
                                    selected = watchedSelected,
                                    onClick = {
                                        selectedEpNums = if (watchedSelected) emptySet() else watchedEpNums
                                    },
                                    label = { Text(stringResource(R.string.downloads_watched_count, watchedEpNums.size)) },
                                    modifier = Modifier
                                        .heightIn(min = 48.dp)
                                        .testTag("manage_select_watched_chip")
                                )
                            }
                        }
                        if (missingCcEps.isNotEmpty()) {
                            item(key = "batch_cc") {
                                AssistChip(
                                    onClick = { viewModel.generateMissingOfflineSubtitlesForSeries(vid) },
                                    enabled = !isBatchGeneratingCc,
                                    leadingIcon = {
                                        if (isBatchGeneratingCc) {
                                            CircularProgressIndicator(
                                                modifier = Modifier.size(14.dp),
                                                strokeWidth = 1.8.dp,
                                                color = auraColors.accent
                                            )
                                        } else {
                                            Icon(
                                                imageVector = Icons.Default.ClosedCaption,
                                                contentDescription = null,
                                                tint = auraColors.accent,
                                                modifier = Modifier.size(16.dp)
                                            )
                                        }
                                    },
                                    label = {
                                        Text(
                                            text = if (isBatchGeneratingCc) "Generating CC..." else "Get CC (${missingCcEps.size})",
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                    },
                                    modifier = Modifier
                                        .heightIn(min = 48.dp)
                                        .testTag("manage_batch_offline_cc_chip")
                                )
                            }
                        }
                    }

                    val dedupedFolderEps = remember(folderEps) { folderEps.distinctBy { it.epNum } }
                    LazyColumn(
                        modifier = Modifier
                            .fillMaxWidth()
                            .weight(1f, fill = false)
                            .heightIn(max = 320.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        items(dedupedFolderEps, key = { it.epNum }) { ep ->
                            val isChecked = selectedEpNums.contains(ep.epNum)
                            val isWatched = watchedEpNums.contains(ep.epNum)
                            val isResume = seriesHistory?.ep == ep.epNum && !isWatched
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(14.dp))
                                    .background(if (isChecked) auraColors.accentSoft else auraColors.surface2)
                                    .border(
                                        width = if (isChecked) 1.dp else 0.dp,
                                        color = if (isChecked) auraColors.accent else Color.Transparent,
                                        shape = RoundedCornerShape(14.dp)
                                    )
                                    .toggleable(
                                        value = isChecked,
                                        role = androidx.compose.ui.semantics.Role.Checkbox,
                                        onValueChange = { checked ->
                                            selectedEpNums = if (checked) selectedEpNums + ep.epNum else selectedEpNums - ep.epNum
                                        }
                                    )
                                    .padding(horizontal = 8.dp, vertical = 4.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Checkbox(
                                    checked = isChecked,
                                    onCheckedChange = null
                                )
                                Column(modifier = Modifier.weight(1f)) {
                                    Row(
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                                    ) {
                                        Text(
                                            text = "Episode ${ep.epNum}",
                                            style = MaterialTheme.typography.titleSmall,
                                            fontWeight = FontWeight.Bold,
                                            color = auraColors.textPrimary
                                        )
                                        if (isWatched || isResume) {
                                            Text(
                                                text = if (isWatched) "WATCHED" else "RESUME",
                                                fontFamily = JetBrainsMono,
                                                fontSize = 9.sp,
                                                fontWeight = FontWeight.Bold,
                                                color = if (isWatched) auraColors.success else auraColors.accent
                                            )
                                        }
                                        if (ep.hasOfflineSubtitles) {
                                            Text(
                                                text = "EN CC",
                                                fontFamily = JetBrainsMono,
                                                fontSize = 9.sp,
                                                fontWeight = FontWeight.Bold,
                                                color = auraColors.textSecondary
                                            )
                                        }
                                    }
                                    Text(
                                        text = "${formatBytes(ep.sizeBytes)} · ${ep.quality.ifBlank { "Auto HD" }}",
                                        fontFamily = JetBrainsMono,
                                        fontSize = 10.5.sp,
                                        color = auraColors.textMuted
                                    )
                                }
                                val epKey = "${ep.videoId}:${ep.epNum}"
                                val epCcTrack = uiState.subtitleTracks[epKey]
                                val isGeneratingEpCc = epCcTrack?.isGenerating == true || activeParallelCcKeys.contains(epKey)
                                if (!ep.hasOfflineSubtitles) {
                                    if (isGeneratingEpCc) {
                                        Box(
                                            modifier = Modifier
                                                .size(48.dp)
                                                .testTag("generating_offline_cc_${ep.videoId}_${ep.epNum}"),
                                            contentAlignment = Alignment.Center
                                        ) {
                                            CircularProgressIndicator(
                                                modifier = Modifier.size(18.dp),
                                                strokeWidth = 2.dp,
                                                color = auraColors.accent
                                            )
                                        }
                                    } else {
                                        IconButton(
                                            onClick = { viewModel.generateOfflineSubtitlesForEpisode(ep) },
                                            modifier = Modifier
                                                .size(48.dp)
                                                .testTag("generate_offline_cc_${ep.videoId}_${ep.epNum}")
                                        ) {
                                            Icon(
                                                imageVector = Icons.Default.ClosedCaption,
                                                contentDescription = "Generate offline English CC for episode ${ep.epNum}",
                                                tint = auraColors.accent
                                            )
                                        }
                                    }
                                }
                                IconButton(
                                    onClick = { deleteEpisodeConfirm = ep },
                                    modifier = Modifier.size(48.dp)
                                ) {
                                    Icon(
                                        imageVector = Icons.Default.DeleteOutline,
                                        contentDescription = "Delete episode ${ep.epNum}",
                                        tint = auraColors.danger
                                    )
                                }
                            }
                        }
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        OutlinedButton(
                            onClick = { manageEpisodesVideoId = null },
                            shape = RoundedCornerShape(14.dp),
                            modifier = Modifier
                                .weight(1f)
                                .heightIn(min = 48.dp)
                        ) {
                            Text(if (selectedEpNums.isNotEmpty()) "Cancel" else "Done", fontWeight = FontWeight.SemiBold)
                        }
                        if (selectedEpNums.isNotEmpty()) {
                            Button(
                                colors = ButtonDefaults.buttonColors(containerColor = auraColors.danger),
                                shape = RoundedCornerShape(14.dp),
                                onClick = {
                                    val keys = selectedEpNums.map { vid to it }.toSet()
                                    viewModel.deleteOfflineEpisodes(keys)
                                    selectedEpNums = emptySet()
                                },
                                modifier = Modifier
                                    .weight(1f)
                                    .heightIn(min = 48.dp)
                                    .testTag("delete_selected_episodes_button")
                            ) {
                                Text(
                                    text = "Delete (${selectedEpNums.size})",
                                    color = Color.White,
                                    fontWeight = FontWeight.Bold
                                )
                            }
                        }
                    }
                }
            }
        }
    }

    deleteSeriesConfirm?.let { (videoId, seriesTitle) ->
        AlertDialog(
            onDismissRequest = { deleteSeriesConfirm = null },
            containerColor = auraColors.surface1,
            titleContentColor = auraColors.textPrimary,
            textContentColor = auraColors.textSecondary,
            title = { Text(stringResource(R.string.downloads_delete_series_title)) },
            text = { Text(stringResource(R.string.downloads_delete_series_message, seriesTitle)) },
            confirmButton = {
                Button(
                    colors = ButtonDefaults.buttonColors(containerColor = auraColors.danger),
                    onClick = {
                        viewModel.deleteOfflineSeries(videoId)
                        deleteSeriesConfirm = null
                    }
                ) {
                    Text(stringResource(R.string.action_delete), color = Color.White)
                }
            },
            dismissButton = {
                TextButton(onClick = { deleteSeriesConfirm = null }) {
                    Text(stringResource(R.string.action_cancel))
                }
            }
        )
    }

    // Phone-First Manage Storage Bottom Sheet
    if (showManageSheet) {
        val freeBytes = storageStats?.freeBytes ?: 0L
        val manageStorageSheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
        ModalBottomSheet(
            onDismissRequest = { showManageSheet = false },
            sheetState = manageStorageSheetState,
            containerColor = auraColors.surface1,
            contentColor = auraColors.textPrimary,
            shape = RoundedCornerShape(topStart = 26.dp, topEnd = 26.dp),
            dragHandle = { BottomSheetDefaults.DragHandle(color = auraColors.borderSubtle) }
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .displayCutoutPadding()
                    .navigationBarsPadding()
                    .verticalScroll(rememberScrollState())
                    .padding(start = 20.dp, end = 20.dp, bottom = 24.dp),
                verticalArrangement = Arrangement.spacedBy(14.dp)
            ) {
                Text(
                    text = "Manage Storage",
                    style = MaterialTheme.typography.titleLarge,
                    fontWeight = FontWeight.ExtraBold,
                    color = auraColors.textPrimary
                )

                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(16.dp))
                        .background(auraColors.surface2)
                        .border(0.75.dp, auraColors.borderSubtle, RoundedCornerShape(16.dp))
                        .padding(14.dp),
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Column {
                        Text(
                            text = formatBytes(appBytes),
                            fontFamily = JetBrainsMono,
                            fontSize = 15.sp,
                            fontWeight = FontWeight.ExtraBold,
                            color = auraColors.accent
                        )
                        Text(
                            text = if (uiState.offlineEpisodes.size == 1) "1 Episode" else "${uiState.offlineEpisodes.size} Episodes",
                            style = MaterialTheme.typography.labelSmall,
                            color = auraColors.textMuted
                        )
                    }
                    Column(horizontalAlignment = Alignment.End) {
                        Text(
                            text = if (storageStats != null) formatBytes(freeBytes) else "--",
                            fontFamily = JetBrainsMono,
                            fontSize = 15.sp,
                            fontWeight = FontWeight.ExtraBold,
                            color = auraColors.success
                        )
                        Text(
                            text = "Device Free",
                            style = MaterialTheme.typography.labelSmall,
                            color = auraColors.textMuted
                        )
                    }
                }

                if (storageStats != null) {
                    Text(
                        text = "Free space fits ~$capacityHevc HEVC episodes or ~$capacityStd Standard HD episodes (${if (uiState.wifiOnlyDownload) "Wi-Fi only" else "All networks"}).",
                        style = MaterialTheme.typography.bodySmall,
                        color = auraColors.textSecondary
                    )
                }

                Button(
                    onClick = {
                        viewModel.runRamBoosterAndCachePurge(storageContext)
                        showManageSheet = false
                    },
                    shape = RoundedCornerShape(14.dp),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = auraColors.accent,
                        contentColor = auraColors.onAccent
                    ),
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 48.dp)
                ) {
                    Icon(Icons.Default.CleaningServices, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(stringResource(R.string.downloads_clean_temp_cache), fontWeight = FontWeight.Bold)
                }

                OutlinedButton(
                    onClick = {
                        showManageSheet = false
                        if (uiState.offlineEpisodes.isNotEmpty() || activeQueueCount > 0) {
                            showClearAllConfirm = true
                        } else {
                            viewModel.showToast("Download folder is already empty")
                        }
                    },
                    shape = RoundedCornerShape(14.dp),
                    border = BorderStroke(1.dp, auraColors.danger.copy(alpha = 0.45f)),
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 48.dp)
                ) {
                    Icon(Icons.Default.DeleteSweep, contentDescription = null, tint = auraColors.danger, modifier = Modifier.size(18.dp))
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(stringResource(R.string.downloads_clear_all_folders), color = auraColors.danger, fontWeight = FontWeight.Bold)
                }
            }
        }
    }

    if (showClearAllConfirm) {
        AlertDialog(
            onDismissRequest = { showClearAllConfirm = false },
            containerColor = auraColors.surface1,
            titleContentColor = auraColors.textPrimary,
            textContentColor = auraColors.textSecondary,
            title = { Text(stringResource(R.string.downloads_clear_folder_title)) },
            text = {
                val count = uiState.offlineEpisodes.size
                val episodeLabel = if (count == 1) "1 downloaded episode" else "all $count downloaded episodes"
                Text(
                    "Delete $episodeLabel (${formatBytes(appBytes)}) and cancel any queued downloads? This cannot be undone."
                )
            },
            confirmButton = {
                Button(
                    colors = ButtonDefaults.buttonColors(containerColor = auraColors.danger),
                    onClick = {
                        viewModel.clearAllOfflineDownloads()
                        showClearAllConfirm = false
                    },
                    modifier = Modifier.testTag("confirm_clear_all_downloads_button")
                ) {
                    Text(stringResource(R.string.action_delete_all), color = Color.White)
                }
            },
            dismissButton = {
                TextButton(onClick = { showClearAllConfirm = false }) {
                    Text(stringResource(R.string.action_cancel))
                }
            }
        )
    }

    if (showCancelAllConfirm) {
        AlertDialog(
            onDismissRequest = { showCancelAllConfirm = false },
            containerColor = auraColors.surface1,
            titleContentColor = auraColors.textPrimary,
            textContentColor = auraColors.textSecondary,
            title = { Text("Cancel all queued downloads?") },
            text = {
                Text("This stops active downloads and removes queued items. Already saved episodes stay untouched.")
            },
            confirmButton = {
                Button(
                    colors = ButtonDefaults.buttonColors(containerColor = auraColors.danger),
                    onClick = {
                        viewModel.cancelAllActiveDownloads()
                        showCancelAllConfirm = false
                    },
                    modifier = Modifier.testTag("confirm_cancel_all_downloads_button")
                ) {
                    Text("Cancel All", color = Color.White, maxLines = 1)
                }
            },
            dismissButton = {
                TextButton(onClick = { showCancelAllConfirm = false }) {
                    Text("Keep Downloading", maxLines = 1)
                }
            }
        )
    }
    }
}

@Composable
private fun QueueCommandPill(
    icon: ImageVector,
    label: String,
    tint: Color,
    container: Color,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    Surface(
        onClick = onClick,
        shape = RoundedCornerShape(50),
        color = container,
        modifier = modifier.heightIn(min = 48.dp)
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(5.dp),
            modifier = Modifier.padding(horizontal = 13.dp, vertical = 10.dp)
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = tint,
                modifier = Modifier.size(15.dp)
            )
            Text(
                text = label,
                style = MaterialTheme.typography.labelLarge,
                fontWeight = FontWeight.Bold,
                color = tint,
                maxLines = 1,
                softWrap = false
            )
        }
    }
}

@Composable
private fun LiveDownloadBanner(
    activeDownloads: Map<String, ActiveDownload>,
    isQueuePaused: Boolean,
    onClick: () -> Unit
) {
    val auraColors = LocalAuraColors.current
    val activeWorkers = activeDownloads.values.filter {
        it.isActivelyDownloading && !it.paused && it.failedReason == null && it.waitingReason == null
    }
    val failedCount = activeDownloads.values.count { it.failedReason != null }
    val primary = activeWorkers.firstOrNull()
        ?: activeDownloads.values.firstOrNull { !it.paused && it.failedReason == null && it.progressPercent > 0 }
        ?: activeDownloads.values.firstOrNull()
        ?: return
    val totalSpeed = activeWorkers.sumOf { it.speedBytesPerSec.coerceAtLeast(0L) }
    val count = activeDownloads.size
    val onlyFailed = failedCount == count
    val bannerTint = when {
        onlyFailed -> auraColors.danger
        isQueuePaused -> auraColors.warning
        else -> auraColors.accent
    }

    Surface(
        onClick = onClick,
        shape = RoundedCornerShape(18.dp),
        color = bannerTint.copy(alpha = if (auraColors.isDark) 0.16f else 0.10f),
        border = BorderStroke(0.9.dp, bannerTint.copy(alpha = 0.35f)),
        modifier = Modifier.fillMaxWidth()
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 14.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Box(
                modifier = Modifier
                    .size(36.dp)
                    .clip(RoundedCornerShape(11.dp))
                    .background(bannerTint),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    imageVector = when {
                        onlyFailed -> Icons.Default.ErrorOutline
                        isQueuePaused -> Icons.Default.Pause
                        else -> Icons.Default.Downloading
                    },
                    contentDescription = null,
                    tint = if (!onlyFailed && isQueuePaused) auraColors.onWarning else Color.White,
                    modifier = Modifier.size(19.dp)
                )
            }
            Spacer(modifier = Modifier.width(12.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = when {
                        onlyFailed -> "$failedCount failed · Tap to retry"
                        isQueuePaused -> "Queue paused · ${formatCountLabel(count, "item")}"
                        activeWorkers.size >= 2 -> "${activeWorkers.size} downloading · ${formatBytes(totalSpeed)}/s"
                        primary.waitingReason != null -> "${primary.waitingReason} · EP ${primary.epNum}"
                        else -> "Downloading EP ${primary.epNum} · ${formatBytes(totalSpeed.coerceAtLeast(primary.speedBytesPerSec))}/s"
                    },
                    style = MaterialTheme.typography.labelLarge,
                    fontWeight = FontWeight.Bold,
                    color = auraColors.textPrimary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                val (_, _, primaryPct) = AuraViewModel.reconcileDownloadProgress(
                    downloadedBytes = primary.downloadedBytes,
                    totalBytes = primary.totalBytes,
                    reportedPercent = primary.progressPercent
                )
                Spacer(modifier = Modifier.height(6.dp))
                LinearProgressIndicator(
                    progress = { primaryPct / 100f },
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(4.dp)
                        .clip(RoundedCornerShape(50)),
                    color = bannerTint,
                    trackColor = bannerTint.copy(alpha = 0.22f)
                )
            }
            Spacer(modifier = Modifier.width(10.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = "Queue ($count)",
                    style = MaterialTheme.typography.labelMedium,
                    fontWeight = FontWeight.Bold,
                    color = bannerTint
                )
                Icon(
                    imageVector = Icons.AutoMirrored.Filled.KeyboardArrowRight,
                    contentDescription = null,
                    tint = bannerTint,
                    modifier = Modifier.size(16.dp)
                )
            }
        }
    }
}

@Composable
private fun SegmentedDownloadPill(
    selected: Boolean,
    icon: ImageVector,
    label: String,
    count: Int,
    indicatorColor: Color?,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    val auraColors = LocalAuraColors.current
    Surface(
        onClick = onClick,
        shape = RoundedCornerShape(12.dp),
        color = if (selected) auraColors.surface1 else Color.Transparent,
        shadowElevation = if (selected && !auraColors.isDark) 1.5.dp else 0.dp,
        border = if (selected) BorderStroke(0.7.dp, auraColors.borderSubtle) else null,
        modifier = modifier.heightIn(min = 48.dp)
    ) {
        Row(
            modifier = Modifier.padding(vertical = 10.dp, horizontal = 6.dp),
            horizontalArrangement = Arrangement.Center,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = if (selected) auraColors.accent else auraColors.textSecondary,
                modifier = Modifier.size(16.dp)
            )
            Spacer(modifier = Modifier.width(4.dp))
            Text(
                text = label,
                style = MaterialTheme.typography.titleSmall,
                fontWeight = if (selected) FontWeight.ExtraBold else FontWeight.SemiBold,
                color = if (selected) auraColors.textPrimary else auraColors.textSecondary,
                maxLines = 1,
                softWrap = false,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f, fill = false)
            )
            Spacer(modifier = Modifier.width(4.dp))
            val badgeBg = when {
                indicatorColor != null && selected -> indicatorColor
                indicatorColor != null -> indicatorColor.copy(alpha = 0.14f)
                selected -> auraColors.accentSoft
                else -> auraColors.surface3.copy(alpha = 0.65f)
            }
            val badgeFg = when {
                indicatorColor != null && selected -> if (indicatorColor == auraColors.warning) auraColors.onWarning else Color.White
                indicatorColor != null -> indicatorColor
                selected -> auraColors.accent
                else -> auraColors.textSecondary
            }
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier
                    .clip(RoundedCornerShape(50))
                    .background(badgeBg)
                    .padding(horizontal = 7.dp, vertical = 2.dp)
            ) {
                if (indicatorColor != null) {
                    Box(
                        modifier = Modifier
                            .size(5.dp)
                            .clip(CircleShape)
                            .background(badgeFg)
                    )
                    Spacer(modifier = Modifier.width(4.dp))
                }
                Text(
                    text = count.toString(),
                    fontFamily = JetBrainsMono,
                    fontSize = 10.5.sp,
                    fontWeight = FontWeight.Bold,
                    color = badgeFg
                )
            }
        }
    }
}

@Composable
private fun FilterPillChip(
    selected: Boolean,
    icon: ImageVector,
    label: String,
    onClick: () -> Unit
) {
    val auraColors = LocalAuraColors.current
    Surface(
        onClick = onClick,
        shape = RoundedCornerShape(50),
        color = if (selected) auraColors.accent else auraColors.surface1,
        border = BorderStroke(
            width = 0.8.dp,
            color = if (selected) auraColors.accent else auraColors.borderSubtle
        ),
        modifier = Modifier.heightIn(min = 48.dp)
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.padding(horizontal = 13.dp, vertical = 9.dp)
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = if (selected) auraColors.onAccent else auraColors.textSecondary,
                modifier = Modifier.size(14.dp)
            )
            Spacer(modifier = Modifier.width(5.dp))
            Text(
                text = label,
                style = MaterialTheme.typography.labelMedium,
                fontWeight = FontWeight.Bold,
                color = if (selected) auraColors.onAccent else auraColors.textPrimary
            )
        }
    }
}

private fun formatCompactSizePair(downloadedBytes: Long, totalBytes: Long): String {
    val safeDown = downloadedBytes.coerceAtLeast(0L)
    val safeTotal = totalBytes.coerceAtLeast(safeDown)
    val gb = 1024.0 * 1024.0 * 1024.0
    val mb = 1024.0 * 1024.0
    return when {
        safeTotal >= 1024L * 1024L * 1024L -> String.format(
            java.util.Locale.US,
            "%.2f / %.2f GB",
            safeDown / gb,
            safeTotal / gb
        )
        safeTotal >= 1024L * 1024L -> String.format(
            java.util.Locale.US,
            "%.1f / %.1f MB",
            safeDown / mb,
            safeTotal / mb
        )
        else -> "${formatBytes(safeDown)} / ${formatBytes(safeTotal)}"
    }
}

@Composable
private fun QueueItemCard(
    item: ActiveDownload,
    resolvedTitle: String,
    resolvedCover: String,
    isPaused: Boolean,
    onTogglePause: () -> Unit,
    onRetry: () -> Unit,
    onCancel: () -> Unit
) {
    val auraColors = LocalAuraColors.current
    val isFailed = item.failedReason != null
    val waiting = item.waitingReason?.takeIf { it.isNotBlank() }
    val isRetrying = !isFailed && !isPaused &&
        (waiting?.startsWith("Retry", ignoreCase = true) == true ||
            waiting?.startsWith("Retrying", ignoreCase = true) == true)
    val (displayDownloaded, displayTotal, displayPercent) = AuraViewModel.reconcileDownloadProgress(
        downloadedBytes = item.downloadedBytes,
        totalBytes = item.totalBytes,
        reportedPercent = item.progressPercent
    )
    val isGeneratingCc = waiting?.startsWith("Generating", ignoreCase = true) == true
    val isActive = item.isActivelyDownloading && !isFailed && !isPaused && (waiting == null || isGeneratingCc)
    val cleanTitle = resolvedTitle.ifBlank { item.title.substringBefore(" - EP").ifBlank { item.title } }
    val etaLabel = if (isActive && item.speedBytesPerSec > 0L && displayTotal > displayDownloaded) {
        formatDownloadEtaLabel(displayTotal - displayDownloaded, item.speedBytesPerSec)
    } else ""
    val borderColor = when {
        isFailed -> auraColors.danger.copy(alpha = 0.34f)
        isActive -> auraColors.accent.copy(alpha = 0.34f)
        else -> auraColors.borderSubtle
    }

    Surface(
        shape = RoundedCornerShape(20.dp),
        color = auraColors.surface1,
        shadowElevation = if (auraColors.isDark) 0.dp else 1.5.dp,
        border = BorderStroke(0.85.dp, borderColor),
        modifier = Modifier
            .fillMaxWidth()
            .clickable(enabled = isPaused || isFailed || isRetrying) {
                if (isFailed || isRetrying) onRetry() else onTogglePause()
            }
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(14.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Box(
                    modifier = Modifier
                        .width(50.dp)
                        .height(68.dp)
                        .clip(RoundedCornerShape(11.dp))
                        .border(0.65.dp, auraColors.borderSubtle, RoundedCornerShape(11.dp))
                ) {
                    DecryptingCoverImage(
                        coverUrl = resolvedCover,
                        title = cleanTitle,
                        seedId = item.videoId,
                        maxDecodeDimensionPx = 280,
                        modifier = Modifier.fillMaxSize()
                    )
                    Box(
                        modifier = Modifier
                            .align(Alignment.BottomCenter)
                            .fillMaxWidth()
                            .background(auraColors.accent.copy(alpha = 0.90f))
                            .padding(vertical = 2.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        Text(
                            text = "EP ${item.epNum}",
                            fontFamily = JetBrainsMono,
                            fontSize = 8.5.sp,
                            fontWeight = FontWeight.Bold,
                            color = auraColors.onAccent
                        )
                    }
                }

                Spacer(modifier = Modifier.width(12.dp))

                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = cleanTitle,
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.ExtraBold,
                        color = auraColors.textPrimary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Spacer(modifier = Modifier.height(3.dp))
                    Text(
                        text = when {
                            isFailed -> "Failed · Tap Retry"
                            isPaused -> "Paused · $displayPercent%"
                            waiting != null -> if (displayPercent > 0) "$waiting · $displayPercent%" else waiting
                            isActive && item.speedBytesPerSec > 0L -> "$displayPercent% · ${formatBytes(item.speedBytesPerSec)}/s"
                            isActive && displayPercent == 0 -> "Starting..."
                            isActive -> "Downloading · $displayPercent%"
                            displayPercent > 0 -> "Queued · $displayPercent% saved"
                            else -> "Waiting in queue..."
                        },
                        fontFamily = JetBrainsMono,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.Bold,
                        color = when {
                            isFailed -> auraColors.danger
                            isActive || isGeneratingCc -> auraColors.accent
                            else -> auraColors.warning
                        },
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Spacer(modifier = Modifier.height(3.dp))
                    val failDetail = item.failedReason?.takeIf {
                        it.isNotBlank() && !it.equals("Failed · Tap Retry", ignoreCase = true)
                    }
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Text(
                            text = when {
                                isFailed && failDetail != null && displayTotal > 0L ->
                                    "${formatCompactSizePair(displayDownloaded, displayTotal)} · $failDetail"
                                isFailed && failDetail != null && displayDownloaded > 0L ->
                                    "${formatBytes(displayDownloaded)} · $failDetail"
                                isFailed && failDetail != null -> failDetail
                                displayTotal > 0L -> formatCompactSizePair(displayDownloaded, displayTotal)
                                displayDownloaded > 0L -> "${formatBytes(displayDownloaded)} saved"
                                else -> "Episode ${item.epNum}"
                            },
                            fontFamily = JetBrainsMono,
                            fontSize = 10.5.sp,
                            color = auraColors.textMuted,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f, fill = false)
                        )
                        if (isActive && etaLabel.isNotEmpty()) {
                            Spacer(modifier = Modifier.width(6.dp))
                            Text(
                                text = etaLabel,
                                fontFamily = JetBrainsMono,
                                fontSize = 10.sp,
                                color = auraColors.textMuted,
                                maxLines = 1,
                                softWrap = false
                            )
                        }
                    }
                }

                Spacer(modifier = Modifier.width(8.dp))

                IconButton(
                    onClick = if (isFailed || isRetrying) onRetry else onTogglePause,
                    modifier = Modifier
                        .size(48.dp)
                        .testTag(if (isFailed || isRetrying) "queue_retry_${item.key}" else "queue_pause_resume_${item.key}")
                ) {
                    Box(
                        modifier = Modifier
                            .size(40.dp)
                            .clip(CircleShape)
                            .background(
                                when {
                                    isFailed -> auraColors.danger.copy(alpha = 0.14f)
                                    isRetrying -> auraColors.warning.copy(alpha = 0.14f)
                                    else -> auraColors.surface2
                                }
                            ),
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(
                            imageVector = when {
                                isFailed || isRetrying -> Icons.Default.Refresh
                                isPaused -> Icons.Default.PlayArrow
                                else -> Icons.Default.Pause
                            },
                            contentDescription = when {
                                isFailed || isRetrying -> "Retry download"
                                isPaused -> "Resume download"
                                else -> "Pause download"
                            },
                            tint = when {
                                isFailed -> auraColors.danger
                                isRetrying -> auraColors.warning
                                else -> auraColors.textPrimary
                            },
                            modifier = Modifier.size(18.dp)
                        )
                    }
                }
                IconButton(
                    onClick = onCancel,
                    modifier = Modifier
                        .size(48.dp)
                        .testTag("queue_cancel_${item.key}")
                ) {
                    Box(
                        modifier = Modifier
                            .size(40.dp)
                            .clip(CircleShape)
                            .background(auraColors.surface2),
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(
                            imageVector = Icons.Default.Close,
                            contentDescription = "Cancel download",
                            tint = auraColors.danger,
                            modifier = Modifier.size(18.dp)
                        )
                    }
                }
            }

            Spacer(modifier = Modifier.height(10.dp))

            LinearProgressIndicator(
                progress = { displayPercent / 100f },
                modifier = Modifier
                    .fillMaxWidth()
                    .height(4.dp)
                    .clip(RoundedCornerShape(50)),
                color = when {
                    isFailed -> auraColors.danger
                    isGeneratingCc -> auraColors.accent
                    isPaused || waiting != null -> auraColors.warning
                    else -> auraColors.accent
                },
                trackColor = auraColors.surface2
            )
        }
    }
}
