package com.aurastream.app.ui.screens

import android.content.Context
import android.content.Intent
import android.os.Environment
import android.os.StatFs
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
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
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.aurastream.app.data.ActiveDownload
import com.aurastream.app.data.AuraRepository
import com.aurastream.app.data.DownloadQuality
import com.aurastream.app.data.OfflineEpisode
import com.aurastream.app.data.VideoCard
import com.aurastream.app.ui.AuraUiState
import com.aurastream.app.ui.AuraViewModel
import com.aurastream.app.ui.PrimaryTab
import com.aurastream.app.ui.components.DecryptingCoverImage
import com.aurastream.app.ui.components.EmptyStateBox
import com.aurastream.app.ui.components.LocalAuraScrollStates
import com.aurastream.app.ui.components.formatBytes
import com.aurastream.app.ui.components.rememberPreservedLazyListState
import com.aurastream.app.ui.theme.JetBrainsMono
import com.aurastream.app.ui.theme.LocalAuraColors
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

private data class DeviceStorageStats(
    val totalBytes: Long,
    val freeBytes: Long,
    val usedBytes: Long
)

private fun readRealDeviceStorage(context: Context): DeviceStorageStats? {
    return runCatching {
        val targetPath = context.filesDir?.path ?: Environment.getDataDirectory().path
        val stat = StatFs(targetPath)
        val total = stat.totalBytes.coerceAtLeast(1L)
        val free = stat.availableBytes.coerceIn(0L, total)
        DeviceStorageStats(totalBytes = total, freeBytes = free, usedBytes = (total - free).coerceAtLeast(0L))
    }.getOrNull()
}

private fun isGenericFolderTitle(title: String): Boolean {
    val trimmed = title.trim()
    return trimmed.isEmpty() ||
        trimmed.equals("Short Drama", ignoreCase = true) ||
        trimmed.equals("Short Dramas", ignoreCase = true) ||
        trimmed.equals("Untitled", ignoreCase = true)
}

@OptIn(ExperimentalFoundationApi::class, ExperimentalLayoutApi::class)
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

    var selectedTab by remember(initialTab) {
        val restored = scrollStore.getString("sub:downloads:tab", initialTab.toString()).toIntOrNull()
        mutableIntStateOf(if (initialTab == 1) 1 else (restored ?: initialTab))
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
    var showManageDialog by remember { mutableStateOf(false) }
    var showClearAllConfirm by remember { mutableStateOf(false) }

    LaunchedEffect(
        batchTargetVideo,
        showManageDialog,
        deleteSeriesConfirm,
        deleteEpisodeConfirm,
        manageEpisodesVideoId,
        showClearAllConfirm
    ) {
        onSheetVisibilityChanged(
            batchTargetVideo != null ||
                showManageDialog ||
                deleteSeriesConfirm != null ||
                deleteEpisodeConfirm != null ||
                manageEpisodesVideoId != null ||
                showClearAllConfirm
        )
    }
    DisposableEffect(Unit) {
        onDispose { onSheetVisibilityChanged(false) }
    }

    val storageContext = androidx.compose.ui.platform.LocalContext.current
    var storageStats by remember { mutableStateOf<DeviceStorageStats?>(null) }
    LaunchedEffect(storageContext, uiState.offlineEpisodes.size) {
        storageStats = withContext(Dispatchers.IO) { readRealDeviceStorage(storageContext) }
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
    val activeList = remember(uiState.activeDownloads, selectedTab) {
        if (selectedTab == 1) uiState.activeDownloads.values.toList() else emptyList()
    }

    val groupedSeries = remember(uiState.offlineEpisodes, filterMode, sortDescending, searchQuery) {
        val raw = uiState.offlineEpisodes
            .filter { ep ->
                searchQuery.isBlank() || ep.title.contains(searchQuery, ignoreCase = true)
            }
            .groupBy { it.videoId }
            .entries
            .filter { (_, eps) ->
                filterMode == "all" || eps.size > 1
            }
        if (sortDescending) {
            raw.sortedByDescending { (_, eps) -> eps.maxOfOrNull { it.downloadedAt } ?: 0L }
        } else {
            raw.sortedBy { (_, eps) -> eps.firstOrNull()?.title.orEmpty() }
        }
    }

    val resolvedCardByVideo = remember(
        groupedSeries,
        uiState.knownVideos,
        uiState.homeCatalog,
        uiState.shortDramas,
        uiState.animeDramas,
        uiState.detailCache
    ) {
        groupedSeries.associate { (vid, eps) ->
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
            val card = catalogCard?.copy(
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
            vid to card
        }
    }

    val totalSeriesCount = remember(uiState.offlineEpisodes) {
        uiState.offlineEpisodes.map { it.videoId }.distinct().size
    }

    val offlineFeedCards = remember(groupedSeries, resolvedCardByVideo) {
        groupedSeries.mapNotNull { (vid, _) -> resolvedCardByVideo[vid] }
    }

    val backgroundBrush = Brush.verticalGradient(
        listOf(auraColors.topGlow, auraColors.background, auraColors.canvas)
    )

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(backgroundBrush)
            .statusBarsPadding()
            .testTag("downloads_studio_screen")
    ) {
        // Editorial Top Header ("Offline Vault" + real folder summary + Search + Batch Add)
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            IconButton(
                onClick = onBack,
                modifier = Modifier.testTag("downloads_back_button")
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
                    style = MaterialTheme.typography.headlineSmall,
                    fontWeight = FontWeight.ExtraBold,
                    color = auraColors.textPrimary
                )
                Text(
                    text = "$totalSeriesCount folders · ${uiState.offlineEpisodes.size} episodes · ${formatBytes(appBytes)}",
                    style = MaterialTheme.typography.bodySmall,
                    color = auraColors.textMuted
                )
            }
            IconButton(
                onClick = {
                    searchVisible = !searchVisible
                    if (!searchVisible) searchQuery = ""
                },
                modifier = Modifier
                    .size(48.dp)
                    .clip(CircleShape)
                    .background(if (searchVisible) auraColors.accentSoft else auraColors.surface1)
                    .border(0.7.dp, auraColors.borderSubtle, CircleShape)
                    .testTag("downloads_search_toggle")
            ) {
                Icon(
                    imageVector = if (searchVisible) Icons.Default.Close else Icons.Default.Search,
                    contentDescription = "Search downloads",
                    tint = if (searchVisible) auraColors.accent else auraColors.textPrimary,
                    modifier = Modifier.size(19.dp)
                )
            }
            Spacer(modifier = Modifier.width(8.dp))
            IconButton(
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
                modifier = Modifier
                    .size(48.dp)
                    .clip(CircleShape)
                    .background(auraColors.surface1)
                    .border(0.7.dp, auraColors.borderSubtle, CircleShape)
                    .testTag("downloads_batch_button")
            ) {
                Icon(
                    imageVector = Icons.Default.LibraryAdd,
                    contentDescription = "Batch download",
                    tint = auraColors.accent,
                    modifier = Modifier.size(19.dp)
                )
            }
        }

        // Expandable Inline Folder Search Bar
        AnimatedVisibility(visible = searchVisible) {
            Surface(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 4.dp),
                shape = RoundedCornerShape(16.dp),
                color = auraColors.surface1,
                border = androidx.compose.foundation.BorderStroke(0.8.dp, auraColors.borderSubtle)
            ) {
                TextField(
                    value = searchQuery,
                    onValueChange = { searchQuery = it },
                    placeholder = { Text("Search downloaded folders...", color = auraColors.textMuted) },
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
                        unfocusedIndicatorColor = Color.Transparent
                    ),
                    modifier = Modifier.fillMaxWidth()
                )
            }
        }

        // Segmented Capsule Switcher: Downloaded [N] | Queue [M]
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 8.dp)
                .clip(RoundedCornerShape(16.dp))
                .background(if (auraColors.isDark) auraColors.surface1 else Color(0xFFE4EBF4))
                .border(0.7.dp, auraColors.borderSubtle, RoundedCornerShape(16.dp))
                .padding(4.dp),
            horizontalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            SegmentedDownloadPill(
                selected = selectedTab == 0,
                icon = Icons.Default.Folder,
                label = "Downloaded",
                count = uiState.offlineEpisodes.size,
                showLiveDot = false,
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
                showLiveDot = activeQueueCount > 0,
                onClick = {
                    selectedTab = 1
                    scrollStore.saveString("sub:downloads:tab", "1")
                },
                modifier = Modifier
                    .weight(1f)
                    .testTag("downloads_tab_queue")
            )
        }

        val navBottomPadding = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()
        if (selectedTab == 0) {
            // DOWNLOADED FOLDERS TAB
            LazyColumn(
                state = downloadedListState,
                modifier = Modifier.fillMaxSize(),
                contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 8.dp, bottom = navBottomPadding + 116.dp),
                verticalArrangement = Arrangement.spacedBy(14.dp)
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

                // Compact Device Storage Card (Real StatFs)
                item(key = "device_storage_card") {
                    val totalBytes = storageStats?.totalBytes ?: 0L
                    val freeBytes = storageStats?.freeBytes ?: 0L
                    val appFraction = if (totalBytes > 0L) (appBytes.toFloat() / totalBytes.toFloat()).coerceIn(0.02f, 0.70f) else 0.05f
                    val freeFraction = if (totalBytes > 0L) (freeBytes.toFloat() / totalBytes.toFloat()).coerceIn(0.05f, 0.90f) else 0.50f
                    val systemFraction = (1f - appFraction - freeFraction).coerceAtLeast(0.05f)
                    val isLowPhoneSpace = storageStats != null && freeBytes < AuraRepository.MIN_FREE_STORAGE_RESERVE_BYTES * 2L

                    Surface(
                        shape = RoundedCornerShape(20.dp),
                        color = auraColors.surface1,
                        shadowElevation = if (auraColors.isDark) 0.dp else 2.dp,
                        border = androidx.compose.foundation.BorderStroke(0.8.dp, auraColors.borderSubtle),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(16.dp)
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(38.dp)
                                    .clip(RoundedCornerShape(11.dp))
                                    .background(auraColors.accentSoft),
                                contentAlignment = Alignment.Center
                            ) {
                                Icon(
                                    imageVector = Icons.Default.Storage,
                                    contentDescription = "Storage",
                                    tint = auraColors.accent,
                                    modifier = Modifier.size(19.dp)
                                )
                            }
                            Spacer(modifier = Modifier.width(12.dp))
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = "Device Storage",
                                    style = MaterialTheme.typography.titleSmall,
                                    fontWeight = FontWeight.Bold,
                                    color = auraColors.textPrimary
                                )
                                Text(
                                    text = if (storageStats != null) {
                                        "${formatBytes(appBytes)} AuraStream · ${formatBytes(freeBytes)} free"
                                    } else {
                                        "${formatBytes(appBytes)} used by downloads"
                                    },
                                    style = MaterialTheme.typography.bodySmall,
                                    color = if (isLowPhoneSpace) auraColors.danger else auraColors.textMuted
                                )
                            }
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                modifier = Modifier
                                    .heightIn(min = 48.dp)
                                    .clip(RoundedCornerShape(50))
                                    .clickable { showManageDialog = true }
                                    .padding(vertical = 4.dp)
                                    .clip(RoundedCornerShape(50))
                                    .background(auraColors.surface2)
                                    .border(0.7.dp, auraColors.borderSubtle, RoundedCornerShape(50))
                                    .padding(horizontal = 13.dp, vertical = 8.dp)
                                    .testTag("storage_manage_button")
                            ) {
                                Text(
                                    text = "Manage",
                                    style = MaterialTheme.typography.labelLarge,
                                    fontWeight = FontWeight.SemiBold,
                                    color = auraColors.textPrimary
                                )
                            }
                        }

                        if (storageStats != null) {
                            Spacer(modifier = Modifier.height(12.dp))
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(7.dp)
                                    .clip(RoundedCornerShape(50))
                                    .background(auraColors.surface2),
                                horizontalArrangement = Arrangement.spacedBy(2.dp)
                            ) {
                                Box(
                                    modifier = Modifier
                                        .weight(appFraction)
                                        .fillMaxHeight()
                                        .background(auraColors.accent)
                                )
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
                                        .background(auraColors.success)
                                )
                            }
                            Spacer(modifier = Modifier.height(10.dp))
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Row(
                                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    LegendDot(color = auraColors.accent, text = "Downloads (${formatBytes(appBytes)})")
                                    LegendDot(color = auraColors.success, text = "Free (${formatBytes(freeBytes)})")
                                }
                                Text(
                                    text = "Total ${formatBytes(totalBytes)}",
                                    fontFamily = JetBrainsMono,
                                    fontSize = 10.sp,
                                    color = auraColors.textMuted
                                )
                            }
                        }
                    }
                    }
                }

                // Filter & Sort Toolbar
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
                        Box(
                            modifier = Modifier
                                .heightIn(min = 48.dp)
                                .clickable { sortDescending = !sortDescending },
                            contentAlignment = Alignment.Center
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                modifier = Modifier
                                    .clip(RoundedCornerShape(50))
                                    .background(auraColors.surface1)
                                    .border(0.8.dp, auraColors.borderSubtle, RoundedCornerShape(50))
                                    .padding(horizontal = 13.dp, vertical = 8.dp)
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
                                    style = MaterialTheme.typography.labelLarge,
                                    color = auraColors.textPrimary
                                )
                            }
                        }
                    }
                }

                if (groupedSeries.isEmpty()) {
                    item {
                        EmptyStateBox(
                            icon = Icons.Default.FolderOff,
                            title = if (searchQuery.isNotBlank()) "No Matching Folders" else "Download Folder Is Empty",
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
                        LaunchedEffect(videoId, displayCover, displayTitle) {
                            if ((displayCover.isBlank() || isGenericFolderTitle(displayTitle)) && viewModel.isNetworkAvailable()) {
                                viewModel.ensureVideoDetailLoaded(videoId, firstEp.epNum)
                            }
                        }

                        val totalSeriesBytes = remember(epList) {
                            epList.sumOf { it.sizeBytes.coerceAtLeast(0L) }
                        }
                        val sortedEps = remember(epList) { epList.sortedBy { it.epNum } }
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

                        val openSeriesAtEpisode: (Int) -> Unit = { targetEp ->
                            viewModel.openOfflineFolderFeed(matchingCard, sortedEps, targetEp)
                        }

                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(22.dp))
                                .background(auraColors.surface1)
                                .border(0.85.dp, auraColors.borderSubtle, RoundedCornerShape(22.dp))
                        ) {
                            // Series Folder Header Row matching clean horizontal-shelf folder cards
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clickable {
                                        collapsedSeries = if (isExpanded) collapsedSeries + videoId else collapsedSeries - videoId
                                    }
                                    .padding(start = 4.dp, end = 6.dp, top = 12.dp, bottom = 12.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                IconButton(
                                    onClick = {
                                        collapsedSeries = if (isExpanded) collapsedSeries + videoId else collapsedSeries - videoId
                                    },
                                    modifier = Modifier.size(48.dp)
                                ) {
                                    Icon(
                                        imageVector = if (isExpanded) Icons.Default.KeyboardArrowUp else Icons.Default.KeyboardArrowDown,
                                        contentDescription = if (isExpanded) "Collapse folder" else "Expand folder",
                                        tint = auraColors.textMuted,
                                        modifier = Modifier.size(22.dp)
                                    )
                                }

                                Box(
                                    modifier = Modifier
                                        .width(52.dp)
                                        .height(70.dp)
                                        .clip(RoundedCornerShape(12.dp))
                                        .border(0.7.dp, auraColors.borderSubtle, RoundedCornerShape(12.dp))
                                ) {
                                    DecryptingCoverImage(
                                        coverUrl = displayCover,
                                        title = displayTitle,
                                        seedId = videoId,
                                        maxDecodeDimensionPx = 280,
                                        modifier = Modifier.fillMaxSize()
                                    )
                                }

                                Spacer(modifier = Modifier.width(12.dp))

                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = displayTitle,
                                        style = MaterialTheme.typography.titleMedium,
                                        fontWeight = FontWeight.Bold,
                                        color = auraColors.textPrimary,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                    Spacer(modifier = Modifier.height(3.dp))
                                    Text(
                                        text = "${epList.size} ${if (epList.size == 1) "episode" else "episodes"} · ${formatBytes(totalSeriesBytes)}",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = auraColors.textSecondary,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                    Spacer(modifier = Modifier.height(4.dp))
                                    Row(
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(5.dp)
                                    ) {
                                        if (downloadingCount > 0) {
                                            Box(
                                                modifier = Modifier
                                                    .size(7.dp)
                                                    .clip(CircleShape)
                                                    .background(auraColors.accent)
                                            )
                                            Text(
                                                text = "Downloading · ${epList.size} saved ($downloadingCount queued)",
                                                style = MaterialTheme.typography.labelMedium,
                                                fontWeight = FontWeight.SemiBold,
                                                color = auraColors.accent,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis
                                            )
                                        } else {
                                            Icon(
                                                imageVector = Icons.Default.Check,
                                                contentDescription = null,
                                                tint = auraColors.success,
                                                modifier = Modifier.size(15.dp)
                                            )
                                            Text(
                                                text = "${epList.size} ${if (epList.size == 1) "Episode" else "Episodes"} Saved",
                                                style = MaterialTheme.typography.labelMedium,
                                                fontWeight = FontWeight.SemiBold,
                                                color = auraColors.success,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis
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
                                            .background(auraColors.accentSoft),
                                        contentAlignment = Alignment.Center
                                    ) {
                                        Icon(
                                            imageVector = Icons.Default.PlayArrow,
                                            contentDescription = "Play $displayTitle",
                                            tint = auraColors.accent,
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
                                        onDismissRequest = { showFolderMenu = false }
                                    ) {
                                        DropdownMenuItem(
                                            text = { Text("Download More Episodes") },
                                            leadingIcon = {
                                                Icon(Icons.Default.LibraryAdd, contentDescription = null, modifier = Modifier.size(18.dp))
                                            },
                                            onClick = {
                                                showFolderMenu = false
                                                batchTargetVideo = matchingCard
                                            }
                                        )
                                        DropdownMenuItem(
                                            text = { Text("Manage Episodes") },
                                            leadingIcon = {
                                                Icon(Icons.Default.DeleteSweep, contentDescription = null, modifier = Modifier.size(18.dp))
                                            },
                                            onClick = {
                                                showFolderMenu = false
                                                manageEpisodesVideoId = videoId
                                            }
                                        )
                                        DropdownMenuItem(
                                            text = { Text("Delete Folder", color = auraColors.danger) },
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

                            // Collapsible Horizontal Episode Thumbnail Shelf (recycled via LazyRow for zero lag)
                            AnimatedVisibility(visible = isExpanded) {
                                Column(modifier = Modifier.fillMaxWidth()) {
                                    LazyRow(
                                        modifier = Modifier.fillMaxWidth(),
                                        contentPadding = PaddingValues(start = 14.dp, end = 14.dp, top = 2.dp, bottom = 14.dp),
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
                                                    .width(114.dp)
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
                                                        .aspectRatio(1.5f)
                                                        .clip(RoundedCornerShape(10.dp))
                                                        .border(
                                                            width = if (isResumeEp) 1.2.dp else 0.6.dp,
                                                            color = if (isResumeEp) auraColors.accent else auraColors.borderSubtle,
                                                            shape = RoundedCornerShape(10.dp)
                                                        )
                                                ) {
                                                    DecryptingCoverImage(
                                                        coverUrl = epItem.cover.ifBlank { displayCover },
                                                        title = displayTitle,
                                                        seedId = epItem.videoId + epItem.epNum,
                                                        maxDecodeDimensionPx = 280,
                                                        modifier = Modifier.fillMaxSize()
                                                    )
                                                    if (isWatchedEp || isResumeEp) {
                                                        Box(
                                                            modifier = Modifier
                                                                .align(Alignment.TopEnd)
                                                                .padding(5.dp)
                                                                .clip(RoundedCornerShape(6.dp))
                                                                .background(
                                                                    if (isWatchedEp) Color(0xD9065F46) else auraColors.accent.copy(alpha = 0.92f)
                                                                )
                                                                .padding(horizontal = 5.dp, vertical = 2.dp)
                                                        ) {
                                                            Text(
                                                                text = if (isWatchedEp) "WATCHED" else "RESUME",
                                                                fontFamily = JetBrainsMono,
                                                                fontSize = 8.5.sp,
                                                                fontWeight = FontWeight.Bold,
                                                                color = Color.White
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
                                                    text = "Ep. ${epItem.epNum}",
                                                    style = MaterialTheme.typography.labelLarge,
                                                    fontWeight = FontWeight.Bold,
                                                    color = if (isResumeEp) auraColors.accent else auraColors.textPrimary,
                                                    maxLines = 1,
                                                    overflow = TextOverflow.Ellipsis
                                                )
                                                Text(
                                                    text = formatBytes(epItem.sizeBytes),
                                                    style = MaterialTheme.typography.bodySmall,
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
        } else {
            // QUEUE TAB
            LazyColumn(
                state = queueListState,
                modifier = Modifier.fillMaxSize(),
                contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 8.dp, bottom = navBottomPadding + 116.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                item {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(18.dp))
                            .background(auraColors.surface1)
                            .border(0.8.dp, auraColors.borderSubtle, RoundedCornerShape(18.dp))
                            .padding(14.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        val failedCount = activeList.count { it.failedReason != null }
                        val pausedCount = activeList.count { it.paused && it.failedReason == null }
                        val retryingCount = activeList.count {
                            it.failedReason == null && !it.paused &&
                                (it.waitingReason?.startsWith("Retry", ignoreCase = true) == true ||
                                    it.waitingReason?.startsWith("Retrying", ignoreCase = true) == true ||
                                    it.waitingReason?.startsWith("Waiting", ignoreCase = true) == true ||
                                    it.waitingReason?.startsWith("Resuming", ignoreCase = true) == true)
                        }
                        val activeCount = activeList.count {
                            it.failedReason == null && !it.paused && it.progressPercent > 0 && it.waitingReason == null
                        }
                        val queuedCount = activeList.count {
                            it.failedReason == null && !it.paused && it.progressPercent == 0 && it.waitingReason == null
                        }
                        val summaryParts = buildList {
                            add("$activeCount ACTIVE")
                            if (retryingCount > 0) add("$retryingCount RETRYING")
                            if (pausedCount > 0) add("$pausedCount PAUSED")
                            if (failedCount > 0) add("$failedCount FAILED")
                            if (queuedCount > 0 || (activeCount == 0 && retryingCount == 0 && pausedCount == 0 && failedCount == 0)) {
                                add("$queuedCount QUEUED")
                            }
                        }
                        val dotColor = when {
                            failedCount > 0 && activeCount == 0 && retryingCount == 0 -> auraColors.danger
                            uiState.isDownloadQueuePaused || retryingCount > 0 -> auraColors.warning
                            else -> auraColors.accent
                        }
                        Row(verticalAlignment = Alignment.CenterVertically) {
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
                                color = auraColors.textPrimary
                            )
                        }

                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                                modifier = Modifier
                                    .heightIn(min = 48.dp)
                                    .clip(RoundedCornerShape(50))
                                    .background(auraColors.accentSoft)
                                    .clickable { viewModel.togglePauseAllDownloads() }
                                    .padding(horizontal = 15.dp, vertical = 9.dp)
                                    .testTag("toggle_pause_all_downloads_button")
                            ) {
                                Icon(
                                    imageVector = if (uiState.isDownloadQueuePaused) Icons.Default.PlayArrow else Icons.Default.Pause,
                                    contentDescription = null,
                                    tint = auraColors.accent,
                                    modifier = Modifier.size(15.dp)
                                )
                                Text(
                                    text = if (uiState.isDownloadQueuePaused) "Resume All" else "Pause All",
                                    style = MaterialTheme.typography.labelLarge,
                                    fontWeight = FontWeight.Bold,
                                    color = auraColors.accent
                                )
                            }
                            if (failedCount > 0 || retryingCount > 0) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                                    modifier = Modifier
                                        .heightIn(min = 48.dp)
                                        .clip(RoundedCornerShape(50))
                                        .background(auraColors.warning.copy(alpha = 0.14f))
                                        .clickable { viewModel.retryAllFailedDownloads() }
                                        .padding(horizontal = 15.dp, vertical = 9.dp)
                                        .testTag("retry_failed_downloads_button")
                                ) {
                                    Icon(
                                        imageVector = Icons.Default.Refresh,
                                        contentDescription = null,
                                        tint = auraColors.warning,
                                        modifier = Modifier.size(15.dp)
                                    )
                                    Text(
                                        text = if (failedCount > 0 && retryingCount == 0) "Retry Failed" else "Retry All",
                                        style = MaterialTheme.typography.labelLarge,
                                        fontWeight = FontWeight.Bold,
                                        color = auraColors.warning
                                    )
                                }
                            }
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                                modifier = Modifier
                                    .heightIn(min = 48.dp)
                                    .clip(RoundedCornerShape(50))
                                    .background(auraColors.danger.copy(alpha = 0.12f))
                                    .clickable { viewModel.cancelAllActiveDownloads() }
                                    .padding(horizontal = 15.dp, vertical = 9.dp)
                                    .testTag("cancel_all_downloads_button")
                            ) {
                                Icon(
                                    imageVector = Icons.Default.Close,
                                    contentDescription = null,
                                    tint = auraColors.danger,
                                    modifier = Modifier.size(15.dp)
                                )
                                Text(
                                    text = "Cancel All",
                                    style = MaterialTheme.typography.labelLarge,
                                    fontWeight = FontWeight.Bold,
                                    color = auraColors.danger
                                )
                            }
                        }
                    }
                }

                if (activeList.isEmpty()) {
                    item {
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
                } else {
                    items(activeList, key = { it.key }) { item ->
                        QueueItemCard(
                            item = item,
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
            },
            onDismiss = { batchTargetVideo = null }
        )
    }

    deleteEpisodeConfirm?.let { epItem ->
        AlertDialog(
            onDismissRequest = { deleteEpisodeConfirm = null },
            title = { Text("Delete Episode ${epItem.epNum}?") },
            text = {
                Text("Remove Episode ${epItem.epNum} (${formatBytes(epItem.sizeBytes)}) from your download folder?")
            },
            confirmButton = {
                Button(
                    colors = ButtonDefaults.buttonColors(containerColor = auraColors.danger),
                    onClick = {
                        viewModel.deleteOfflineEpisode(epItem.videoId, epItem.epNum)
                        deleteEpisodeConfirm = null
                    }
                ) {
                    Text("Delete", color = Color.White)
                }
            },
            dismissButton = {
                TextButton(onClick = { deleteEpisodeConfirm = null }) {
                    Text("Cancel")
                }
            }
        )
    }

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
            AlertDialog(
                onDismissRequest = { manageEpisodesVideoId = null },
                title = {
                    Column {
                        Text(
                            text = folderCard?.title ?: "Manage Episodes",
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        Text(
                            text = if (selectedEpNums.isEmpty()) {
                                "${folderEps.size} downloaded episodes · Select to bulk delete"
                            } else {
                                "${selectedEpNums.size} selected · ${formatBytes(selectedBytes)}"
                            },
                            style = MaterialTheme.typography.bodySmall,
                            color = if (selectedEpNums.isEmpty()) auraColors.textMuted else auraColors.accent
                        )
                    }
                },
                text = {
                    Column(
                        modifier = Modifier.fillMaxWidth(),
                        verticalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            val allSelected = selectedEpNums.size == folderEps.size
                            FilterChip(
                                selected = allSelected,
                                onClick = {
                                    selectedEpNums = if (allSelected) emptySet() else folderEps.map { it.epNum }.toSet()
                                },
                                label = { Text(if (allSelected) "Clear All" else "Select All") },
                                modifier = Modifier.testTag("manage_select_all_chip")
                            )
                            if (watchedEpNums.isNotEmpty()) {
                                val watchedSelected = selectedEpNums == watchedEpNums
                                FilterChip(
                                    selected = watchedSelected,
                                    onClick = {
                                        selectedEpNums = if (watchedSelected) emptySet() else watchedEpNums
                                    },
                                    label = { Text("Watched (${watchedEpNums.size})") },
                                    modifier = Modifier.testTag("manage_select_watched_chip")
                                )
                            }
                        }

                        LazyColumn(
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(max = 300.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            items(folderEps, key = { it.epNum }) { ep ->
                                val isChecked = selectedEpNums.contains(ep.epNum)
                                val isWatched = watchedEpNums.contains(ep.epNum)
                                val isResume = seriesHistory?.ep == ep.epNum && !isWatched
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clip(RoundedCornerShape(12.dp))
                                        .background(if (isChecked) auraColors.accentSoft else auraColors.surface2)
                                        .border(
                                            width = if (isChecked) 1.dp else 0.dp,
                                            color = if (isChecked) auraColors.accent else Color.Transparent,
                                            shape = RoundedCornerShape(12.dp)
                                        )
                                        .clickable {
                                            selectedEpNums = if (isChecked) selectedEpNums - ep.epNum else selectedEpNums + ep.epNum
                                        }
                                        .padding(horizontal = 8.dp, vertical = 4.dp),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Checkbox(
                                        checked = isChecked,
                                        onCheckedChange = { checked ->
                                            selectedEpNums = if (checked) selectedEpNums + ep.epNum else selectedEpNums - ep.epNum
                                        }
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
                                        }
                                        Text(
                                            text = "${formatBytes(ep.sizeBytes)} · ${ep.quality.ifBlank { "Auto HD" }}",
                                            style = MaterialTheme.typography.bodySmall,
                                            color = auraColors.textMuted
                                        )
                                    }
                                    IconButton(
                                        onClick = {
                                            viewModel.deleteOfflineEpisode(ep.videoId, ep.epNum)
                                        },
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
                    }
                },
                confirmButton = {
                    if (selectedEpNums.isNotEmpty()) {
                        Button(
                            colors = ButtonDefaults.buttonColors(containerColor = auraColors.danger),
                            onClick = {
                                val keys = selectedEpNums.map { vid to it }.toSet()
                                viewModel.deleteOfflineEpisodes(keys)
                                selectedEpNums = emptySet()
                            },
                            modifier = Modifier.testTag("delete_selected_episodes_button")
                        ) {
                            Text(
                                text = "Delete Selected (${selectedEpNums.size})",
                                color = Color.White
                            )
                        }
                    } else {
                        TextButton(onClick = { manageEpisodesVideoId = null }) {
                            Text("Done")
                        }
                    }
                },
                dismissButton = {
                    if (selectedEpNums.isNotEmpty()) {
                        TextButton(onClick = { manageEpisodesVideoId = null }) {
                            Text("Cancel")
                        }
                    }
                }
            )
        }
    }

    deleteSeriesConfirm?.let { (videoId, seriesTitle) ->
        AlertDialog(
            onDismissRequest = { deleteSeriesConfirm = null },
            title = { Text("Delete Series Folder?") },
            text = { Text("Remove all offline episodes of \"$seriesTitle\" from device storage?") },
            confirmButton = {
                Button(
                    colors = ButtonDefaults.buttonColors(containerColor = auraColors.danger),
                    onClick = {
                        viewModel.deleteOfflineSeries(videoId)
                        deleteSeriesConfirm = null
                    }
                ) {
                    Text("Delete", color = Color.White)
                }
            },
            dismissButton = {
                TextButton(onClick = { deleteSeriesConfirm = null }) {
                    Text("Cancel")
                }
            }
        )
    }

    if (showManageDialog) {
        val dialogContext = androidx.compose.ui.platform.LocalContext.current
        val freeBytes = storageStats?.freeBytes ?: 0L
        AlertDialog(
            onDismissRequest = { showManageDialog = false },
            title = { Text("Manage Download Folder") },
            text = {
                Text(
                    "Your download folder is using ${formatBytes(appBytes)} across ${uiState.offlineEpisodes.size} downloaded episodes. " +
                        if (storageStats != null) {
                            "Phone free space is ${formatBytes(freeBytes)}, with room for ~$capacityHevc more episodes (${if (uiState.wifiOnlyDownload) "Wi-Fi only" else "All networks"}). "
                        } else {
                            ""
                        } +
                        "You can clear cached thumbnails or remove all downloaded folders."
                )
            },
            confirmButton = {
                Button(
                    onClick = {
                        viewModel.runRamBoosterAndCachePurge(dialogContext)
                        showManageDialog = false
                    }
                ) {
                    Text("Clean Cache")
                }
            },
            dismissButton = {
                TextButton(
                    onClick = {
                        showManageDialog = false
                        if (uiState.offlineEpisodes.isNotEmpty() || activeQueueCount > 0) {
                            showClearAllConfirm = true
                        } else {
                            viewModel.showToast("Download folder is already empty")
                        }
                    }
                ) {
                    Text("Clear Folder", color = auraColors.danger)
                }
            }
        )
    }

    if (showClearAllConfirm) {
        AlertDialog(
            onDismissRequest = { showClearAllConfirm = false },
            title = { Text("Clear Download Folder?") },
            text = {
                Text(
                    "Delete all ${uiState.offlineEpisodes.size} downloaded episodes (${formatBytes(appBytes)}) and cancel any queued downloads? This cannot be undone."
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
                    Text("Delete All", color = Color.White)
                }
            },
            dismissButton = {
                TextButton(onClick = { showClearAllConfirm = false }) {
                    Text("Cancel")
                }
            }
        )
    }
}

@Composable
private fun LiveDownloadBanner(
    activeDownloads: Map<String, ActiveDownload>,
    isQueuePaused: Boolean,
    onClick: () -> Unit
) {
    val auraColors = LocalAuraColors.current
    val primary = activeDownloads.values.firstOrNull { !it.paused && it.progressPercent > 0 }
        ?: activeDownloads.values.firstOrNull()
        ?: return
    val count = activeDownloads.size

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(18.dp))
            .background(if (auraColors.isDark) Color(0xFF142136) else Color(0xFFDEEAFD))
            .border(0.9.dp, auraColors.accent.copy(alpha = 0.36f), RoundedCornerShape(18.dp))
            .clickable(onClick = onClick)
            .padding(horizontal = 14.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Box(
            modifier = Modifier
                .size(36.dp)
                .clip(RoundedCornerShape(11.dp))
                .background(auraColors.accent),
            contentAlignment = Alignment.Center
        ) {
            Icon(
                imageVector = Icons.Default.Downloading,
                contentDescription = null,
                tint = Color.White,
                modifier = Modifier.size(19.dp)
            )
        }
        Spacer(modifier = Modifier.width(12.dp))
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = when {
                    isQueuePaused -> "Queue paused · $count items"
                    primary.waitingReason != null -> "${primary.waitingReason} · Ep. ${primary.epNum}"
                    else -> "Downloading Ep. ${primary.epNum} · ${formatBytes(primary.speedBytesPerSec)}/s"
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
                color = auraColors.accent,
                trackColor = auraColors.accent.copy(alpha = 0.20f)
            )
        }
        Spacer(modifier = Modifier.width(10.dp))
        Text(
            text = "View Queue ($count)",
            style = MaterialTheme.typography.labelLarge,
            fontWeight = FontWeight.Bold,
            color = auraColors.accent
        )
    }
}

@Composable
private fun SegmentedDownloadPill(
    selected: Boolean,
    icon: ImageVector,
    label: String,
    count: Int,
    showLiveDot: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    val auraColors = LocalAuraColors.current
    Row(
        modifier = modifier
            .heightIn(min = 48.dp)
            .clip(RoundedCornerShape(12.dp))
            .background(if (selected) auraColors.surface2 else Color.Transparent)
            .clickable(onClick = onClick)
            .padding(vertical = 10.dp, horizontal = 10.dp),
        horizontalArrangement = Arrangement.Center,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            tint = if (selected) auraColors.accent else auraColors.textSecondary,
            modifier = Modifier.size(16.dp)
        )
        Spacer(modifier = Modifier.width(6.dp))
        Text(
            text = label,
            style = MaterialTheme.typography.titleSmall,
            fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
            color = if (selected) auraColors.textPrimary else auraColors.textSecondary
        )
        Spacer(modifier = Modifier.width(6.dp))
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier
                .clip(RoundedCornerShape(50))
                .background(
                    if (showLiveDot && selected) auraColors.accent
                    else auraColors.accentSoft
                )
                .padding(horizontal = 7.dp, vertical = 2.dp)
        ) {
            if (showLiveDot) {
                Box(
                    modifier = Modifier
                        .size(5.dp)
                        .clip(CircleShape)
                        .background(if (selected) Color.White else auraColors.accent)
                )
                Spacer(modifier = Modifier.width(4.dp))
            }
            Text(
                text = count.toString(),
                fontFamily = JetBrainsMono,
                fontSize = 10.5.sp,
                fontWeight = FontWeight.Bold,
                color = if (showLiveDot && selected) Color.White else auraColors.accent
            )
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
    Box(
        modifier = Modifier
            .heightIn(min = 48.dp)
            .clickable(onClick = onClick),
        contentAlignment = Alignment.Center
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier
                .clip(RoundedCornerShape(50))
                .background(if (selected) auraColors.accent else auraColors.surface1)
                .border(
                    width = 0.8.dp,
                    color = if (selected) auraColors.accent else auraColors.borderSubtle,
                    shape = RoundedCornerShape(50)
                )
                .padding(horizontal = 14.dp, vertical = 8.dp)
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = if (selected) Color.White else auraColors.textSecondary,
                modifier = Modifier.size(14.dp)
            )
            Spacer(modifier = Modifier.width(5.dp))
            Text(
                text = label,
                style = MaterialTheme.typography.labelLarge,
                fontWeight = FontWeight.Bold,
                color = if (selected) Color.White else auraColors.textPrimary
            )
        }
    }
}

@Composable
private fun LegendDot(color: Color, text: String) {
    val auraColors = LocalAuraColors.current
    Row(verticalAlignment = Alignment.CenterVertically) {
        Box(
            modifier = Modifier
                .size(7.dp)
                .clip(CircleShape)
                .background(color)
        )
        Spacer(modifier = Modifier.width(5.dp))
        Text(
            text = text,
            style = MaterialTheme.typography.labelSmall,
            color = auraColors.textSecondary
        )
    }
}

@Composable
private fun QueueItemCard(
    item: ActiveDownload,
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
    val isActive = !isFailed && !isPaused && waiting == null && displayPercent > 0
    val cleanTitle = item.title.substringBefore(" - EP").ifBlank { item.title }
    val etaSeconds = if (item.speedBytesPerSec > 0L && displayTotal > displayDownloaded) {
        ((displayTotal - displayDownloaded) / item.speedBytesPerSec).toInt()
    } else 0
    val etaLabel = if (etaSeconds >= 60) "ETA ${etaSeconds / 60}m ${etaSeconds % 60}s" else "ETA ${etaSeconds}s"

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(20.dp))
            .background(auraColors.surface1)
            .border(0.8.dp, auraColors.borderSubtle, RoundedCornerShape(20.dp))
            .clickable(enabled = isPaused || isFailed || isRetrying) {
                if (isFailed || isRetrying) onRetry() else onTogglePause()
            }
            .padding(14.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Box(
                modifier = Modifier
                    .width(52.dp)
                    .height(70.dp)
                    .clip(RoundedCornerShape(11.dp))
            ) {
                DecryptingCoverImage(
                    coverUrl = item.cover,
                    title = cleanTitle,
                    seedId = item.videoId,
                    maxDecodeDimensionPx = 280,
                    modifier = Modifier.fillMaxSize()
                )
                Box(
                    modifier = Modifier
                        .align(Alignment.BottomCenter)
                        .fillMaxWidth()
                        .background(if (auraColors.isDark) Color(0xD90E121A) else auraColors.accent)
                        .padding(vertical = 2.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        text = "EP ${item.epNum}",
                        fontFamily = JetBrainsMono,
                        fontSize = 8.5.sp,
                        fontWeight = FontWeight.Bold,
                        color = Color.White
                    )
                }
            }

            Spacer(modifier = Modifier.width(12.dp))

            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = cleanTitle,
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold,
                    color = auraColors.textPrimary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Spacer(modifier = Modifier.height(3.dp))
                Text(
                    text = when {
                        isFailed -> waiting ?: item.failedReason ?: "Failed · Tap Retry"
                        isPaused -> "Paused · $displayPercent%"
                        waiting != null -> if (displayPercent > 0) "$waiting · $displayPercent%" else waiting
                        isActive && item.speedBytesPerSec > 0L -> "$displayPercent% · ${formatBytes(item.speedBytesPerSec)}/s"
                        isActive -> "Downloading · $displayPercent%"
                        else -> "Waiting in queue..."
                    },
                    fontFamily = JetBrainsMono,
                    fontSize = 11.sp,
                    fontWeight = FontWeight.Bold,
                    color = when {
                        isFailed -> auraColors.danger
                        isActive -> auraColors.accent
                        else -> auraColors.warning
                    },
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Spacer(modifier = Modifier.height(3.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Text(
                        text = when {
                            displayTotal > 0L -> "${formatBytes(displayDownloaded)} / ${formatBytes(displayTotal)}"
                            displayDownloaded > 0L -> "${formatBytes(displayDownloaded)} saved"
                            isFailed && !item.failedReason.isNullOrBlank() -> item.failedReason
                            else -> "Episode ${item.epNum}"
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = auraColors.textMuted,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f, fill = false)
                    )
                    if (isActive && etaSeconds > 0) {
                        Spacer(modifier = Modifier.width(6.dp))
                        Text(
                            text = etaLabel,
                            fontFamily = JetBrainsMono,
                            fontSize = 10.sp,
                            color = auraColors.textMuted
                        )
                    }
                }
            }

            Spacer(modifier = Modifier.width(8.dp))

            IconButton(
                onClick = if (isFailed || isRetrying) onRetry else onTogglePause,
                modifier = Modifier
                    .size(48.dp)
                    .clip(CircleShape)
                    .background(
                        when {
                            isFailed -> auraColors.danger.copy(alpha = 0.14f)
                            isRetrying -> auraColors.warning.copy(alpha = 0.14f)
                            else -> auraColors.surface2
                        }
                    )
                    .testTag(if (isFailed || isRetrying) "queue_retry_${item.key}" else "queue_pause_resume_${item.key}")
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
            Spacer(modifier = Modifier.width(6.dp))
            IconButton(
                onClick = onCancel,
                modifier = Modifier
                    .size(48.dp)
                    .clip(CircleShape)
                    .background(auraColors.surface2)
                    .testTag("queue_cancel_${item.key}")
            ) {
                Icon(
                    imageVector = Icons.Default.Close,
                    contentDescription = "Cancel download",
                    tint = auraColors.danger,
                    modifier = Modifier.size(18.dp)
                )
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
                isPaused || waiting != null -> auraColors.warning
                else -> auraColors.accent
            },
            trackColor = auraColors.surface2
        )
    }
}
