package com.aurastream.app.ui.screens

import android.content.Context
import android.os.Environment
import android.os.StatFs
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.ArrowForward
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.zIndex
import com.aurastream.app.BuildConfig
import com.aurastream.app.R
import com.aurastream.app.data.AuraAdsManager
import com.aurastream.app.data.AuraRepository
import com.aurastream.app.data.AuthMode
import com.aurastream.app.data.DownloadQuality
import com.aurastream.app.data.VideoCard
import com.aurastream.app.ui.AuraUiState
import com.aurastream.app.ui.AuraViewModel
import com.aurastream.app.ui.PrimaryTab
import com.aurastream.app.ui.SubScreen
import com.aurastream.app.ui.components.AuraBannerAd
import com.aurastream.app.ui.components.DecryptingCoverImage
import com.aurastream.app.ui.components.DramaPosterCard
import com.aurastream.app.ui.components.EmptyStateBox
import com.aurastream.app.ui.components.formatBytes
import com.aurastream.app.ui.components.rememberPreservedLazyListState
import com.aurastream.app.ui.theme.JetBrainsMono
import com.aurastream.app.ui.theme.LocalAuraColors
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private data class ProfileDeviceStorageStats(
    val totalBytes: Long,
    val freeBytes: Long,
    val usedBytes: Long
)

private fun readProfileDeviceStorage(context: Context): ProfileDeviceStorageStats? {
    return runCatching {
        val targetPath = context.filesDir?.path ?: Environment.getDataDirectory().path
        val stat = StatFs(targetPath)
        val total = stat.totalBytes.coerceAtLeast(1L)
        val free = stat.availableBytes.coerceIn(0L, total)
        ProfileDeviceStorageStats(
            totalBytes = total,
            freeBytes = free,
            usedBytes = (total - free).coerceAtLeast(0L)
        )
    }.getOrNull()
}

private fun isPlaceholderDramaTitle(title: String?): Boolean {
    val l = title.orEmpty().trim().lowercase()
    return l.isEmpty() || l == "short drama" || l == "short dramas" || l == "untitled"
}

private fun resolveProfileKnownCards(uiState: AuraUiState): List<VideoCard> {
    val histCards = uiState.history.map { prog ->
        VideoCard(
            id = prog.id,
            title = prog.title,
            cover = prog.cover,
            tags = prog.tags,
            episodeCount = prog.episodeCount.coerceAtLeast(prog.ep),
            totalEpisodes = prog.episodeCount.coerceAtLeast(prog.ep),
            isFinished = prog.isFinished
        )
    }
    val offlineCards = uiState.offlineEpisodes.groupBy { it.videoId }.mapNotNull { (vid, eps) ->
        val first = eps.firstOrNull() ?: return@mapNotNull null
        val maxEp = eps.maxOf { it.epNum }.coerceAtLeast(1)
        val catalogMatch = uiState.knownVideos[vid]
            ?: uiState.homeCatalog.firstOrNull { it.id == vid }
            ?: uiState.shortDramas.firstOrNull { it.id == vid }
            ?: uiState.animeDramas.firstOrNull { it.id == vid }
        val bestCover = sequenceOf(
            eps.firstOrNull { it.cover.isNotBlank() }?.cover,
            catalogMatch?.cover
        ).filterNotNull().firstOrNull { it.isNotBlank() }.orEmpty()
        val bestTitle = sequenceOf(
            catalogMatch?.title,
            eps.firstOrNull { !isPlaceholderDramaTitle(it.title) }?.title,
            first.title
        ).filterNotNull().firstOrNull { !isPlaceholderDramaTitle(it) }
            ?: first.title.ifBlank { "Drama #$vid" }
        VideoCard(
            id = vid,
            title = bestTitle,
            cover = bestCover,
            episodeCount = maxOf(catalogMatch?.episodeCount ?: 0, maxEp),
            totalEpisodes = maxOf(catalogMatch?.totalEpisodes ?: 0, maxEp)
        )
    }
    return (uiState.knownVideos.values + uiState.homeCatalog + uiState.shortDramas + uiState.animeDramas + histCards + offlineCards)
        .distinctBy { it.id }
}

private fun findFirstCoverForIds(uiState: AuraUiState, ids: Set<Int>): String? {
    if (ids.isEmpty()) return null
    for (id in ids) {
        uiState.knownVideos[id]?.cover?.takeIf { it.isNotBlank() }?.let { return it }
    }
    uiState.homeCatalog.firstOrNull { ids.contains(it.id) && it.cover.isNotBlank() }?.cover?.let { return it }
    uiState.shortDramas.firstOrNull { ids.contains(it.id) && it.cover.isNotBlank() }?.cover?.let { return it }
    uiState.animeDramas.firstOrNull { ids.contains(it.id) && it.cover.isNotBlank() }?.cover?.let { return it }
    uiState.history.firstOrNull { ids.contains(it.id) && it.cover.isNotBlank() }?.cover?.let { return it }
    uiState.offlineEpisodes.firstOrNull { ids.contains(it.videoId) && it.cover.isNotBlank() }?.cover?.let { return it }
    return null
}

enum class ProfileCollectionTab(val label: String) {
    FAVORITES("Favorites"),
    WATCH_LATER("Watch Later"),
    HISTORY("History"),
    DOWNLOADS("Downloads")
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ProfileScreen(
    uiState: AuraUiState,
    viewModel: AuraViewModel,
    initialTab: ProfileCollectionTab = ProfileCollectionTab.FAVORITES,
    onSheetVisibilityChanged: (Boolean) -> Unit = {},
    onSignOutSession: () -> Unit = {}
) {
    val auraColors = LocalAuraColors.current
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var showAccountSheet by remember { mutableStateOf(false) }
    var isLinkingGoogle by remember { mutableStateOf(false) }

    val lifecycleOwner = androidx.lifecycle.compose.LocalLifecycleOwner.current
    LaunchedEffect(showAccountSheet) {
        onSheetVisibilityChanged(showAccountSheet)
    }
    DisposableEffect(lifecycleOwner, context) {
        val observer = androidx.lifecycle.LifecycleEventObserver { _, event ->
            if (event == androidx.lifecycle.Lifecycle.Event.ON_RESUME) {
                viewModel.refreshInstallPermissionState(context)
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
            onSheetVisibilityChanged(false)
        }
    }

    val favoriteCount = uiState.favs.size
    val watchLaterCount = uiState.watchLater.size
    val watchedCount = uiState.history.size
    val downloadsCount = uiState.offlineEpisodes.size
    val downloadedSeriesCount = remember(uiState.offlineEpisodes) {
        uiState.offlineEpisodes.map { it.videoId }.distinct().size
    }
    val totalOfflineBytes = remember(uiState.offlineEpisodes) {
        uiState.offlineEpisodes.sumOf { it.sizeBytes.coerceAtLeast(0L) }
    }
    val activeList = remember(uiState.activeDownloads) { uiState.activeDownloads.values.toList() }
    val activeWorkers = remember(activeList, uiState.isDownloadQueuePaused) {
        activeList.filter {
            !uiState.isDownloadQueuePaused &&
                it.isActivelyDownloading &&
                it.failedReason == null &&
                !it.paused &&
                it.waitingReason == null
        }
    }
    val failedQueueCount = remember(activeList) { activeList.count { it.failedReason != null } }

    var deviceStorage by remember { mutableStateOf<ProfileDeviceStorageStats?>(null) }
    LaunchedEffect(context, uiState.offlineEpisodes.size) {
        deviceStorage = withContext(Dispatchers.IO) { readProfileDeviceStorage(context) }
    }
    val freeDeviceBytes = deviceStorage?.freeBytes ?: 0L
    val totalDeviceBytes = deviceStorage?.totalBytes ?: 0L
    val capacityHevc = remember(freeDeviceBytes, uiState.offlineEpisodes) {
        AuraRepository.calculateDownloadableEpisodeCount(freeDeviceBytes, DownloadQuality.HEVC, uiState.offlineEpisodes)
    }

    val downloadedSeriesPreviews = remember(
        uiState.offlineEpisodes,
        uiState.knownVideos,
        uiState.homeCatalog,
        uiState.shortDramas,
        uiState.animeDramas
    ) {
        uiState.offlineEpisodes
            .groupBy { it.videoId }
            .entries
            .sortedByDescending { (_, eps) -> eps.maxOfOrNull { it.downloadedAt } ?: 0L }
            .take(4)
            .map { (vid, eps) ->
                val catalogMatch = uiState.knownVideos[vid]
                    ?: uiState.homeCatalog.firstOrNull { it.id == vid }
                    ?: uiState.shortDramas.firstOrNull { it.id == vid }
                    ?: uiState.animeDramas.firstOrNull { it.id == vid }
                val cover = sequenceOf(
                    eps.firstOrNull { it.cover.isNotBlank() }?.cover,
                    catalogMatch?.cover
                ).filterNotNull().firstOrNull { it.isNotBlank() }.orEmpty()
                val title = sequenceOf(
                    catalogMatch?.title,
                    eps.firstOrNull { !isPlaceholderDramaTitle(it.title) }?.title,
                    eps.firstOrNull()?.title
                ).filterNotNull().firstOrNull { !isPlaceholderDramaTitle(it) }
                    ?: "Drama #$vid"
                Triple(vid, title, cover)
            }
    }

    val favPreviewCover = remember(
        uiState.favs,
        uiState.knownVideos,
        uiState.homeCatalog,
        uiState.shortDramas,
        uiState.animeDramas,
        uiState.history,
        uiState.offlineEpisodes
    ) {
        findFirstCoverForIds(uiState, uiState.favs)
    }
    val watchLaterPreviewCover = remember(
        uiState.watchLater,
        uiState.knownVideos,
        uiState.homeCatalog,
        uiState.shortDramas,
        uiState.animeDramas,
        uiState.history,
        uiState.offlineEpisodes
    ) {
        findFirstCoverForIds(uiState, uiState.watchLater)
    }

    val backgroundBrush = remember(auraColors) {
        Brush.verticalGradient(
            listOf(auraColors.topGlow, auraColors.background, auraColors.canvas)
        )
    }
    val navBottomPadding = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()
    val profileListState = rememberPreservedLazyListState("tab:profile")

    PullToRefreshBox(
        isRefreshing = uiState.isRefreshingCatalog || uiState.isSyncingCloud,
        onRefresh = {
            viewModel.refreshDiscoveryCatalog()
            if (uiState.authMode == AuthMode.GOOGLE) {
                viewModel.forceCloudSyncNow()
            }
        },
        modifier = Modifier
            .fillMaxSize()
            .background(backgroundBrush)
            .statusBarsPadding()
            .testTag("profile_screen_root")
    ) {
        Box(
            modifier = Modifier.fillMaxSize(),
            contentAlignment = Alignment.TopCenter
        ) {
            LazyColumn(
                state = profileListState,
                modifier = Modifier
                    .fillMaxSize()
                    .widthIn(max = 640.dp),
                contentPadding = PaddingValues(
                    start = 16.dp,
                    end = 16.dp,
                    top = 10.dp,
                    bottom = navBottomPadding + 104.dp
                ),
                verticalArrangement = Arrangement.spacedBy(14.dp)
            ) {
                // 1. Minimal Editorial Top Bar
                item(key = "profile_header") {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            Image(
                                painter = painterResource(id = R.drawable.aura_logo),
                                contentDescription = "AuraStream Logo",
                                modifier = Modifier
                                    .size(34.dp)
                                    .clip(RoundedCornerShape(10.dp))
                                    .border(0.75.dp, auraColors.borderSubtle, RoundedCornerShape(10.dp))
                            )
                            Text(
                                text = "Profile",
                                style = MaterialTheme.typography.headlineMedium,
                                fontWeight = FontWeight.ExtraBold,
                                color = auraColors.textPrimary
                            )
                        }

                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            if (activeList.isNotEmpty()) {
                                val badgeColor = when {
                                    failedQueueCount > 0 && activeWorkers.isEmpty() -> auraColors.danger
                                    uiState.isDownloadQueuePaused -> auraColors.warning
                                    else -> auraColors.accent
                                }
                                Surface(
                                    onClick = { viewModel.pushSubScreen(SubScreen.Downloads(1)) },
                                    shape = RoundedCornerShape(50),
                                    color = badgeColor.copy(alpha = 0.13f),
                                    border = BorderStroke(0.8.dp, badgeColor.copy(alpha = 0.34f)),
                                    modifier = Modifier.heightIn(min = 48.dp)
                                ) {
                                    Row(
                                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                                    ) {
                                        Box(
                                            modifier = Modifier
                                                .size(7.dp)
                                                .clip(CircleShape)
                                                .background(badgeColor)
                                        )
                                        Text(
                                            text = if (failedQueueCount > 0 && activeWorkers.isEmpty()) {
                                                "$failedQueueCount Failed"
                                            } else if (uiState.isDownloadQueuePaused) {
                                                "Paused"
                                            } else {
                                                "${activeList.size} Queue"
                                            },
                                            fontFamily = JetBrainsMono,
                                            fontSize = 11.sp,
                                            fontWeight = FontWeight.Bold,
                                            color = badgeColor,
                                            maxLines = 1,
                                            softWrap = false
                                        )
                                    }
                                }
                            }

                            Surface(
                                onClick = { viewModel.pushSubScreen(SubScreen.Settings) },
                                shape = CircleShape,
                                color = auraColors.surface1,
                                shadowElevation = if (auraColors.isDark) 0.dp else 1.5.dp,
                                border = BorderStroke(0.8.dp, auraColors.borderSubtle),
                                modifier = Modifier
                                    .size(48.dp)
                                    .testTag("open_settings_button")
                            ) {
                                Box(contentAlignment = Alignment.Center) {
                                    Icon(
                                        imageVector = Icons.Default.Settings,
                                        contentDescription = "Settings",
                                        tint = auraColors.textPrimary,
                                        modifier = Modifier.size(20.dp)
                                    )
                                }
                            }
                        }
                    }
                }

                // 2. Unified Studio Identity & Cloud Sync Card
                item(key = "profile_identity_card") {
                    val profile = uiState.userProfile
                    val displayName = profile?.nickname?.ifBlank { null } ?: when (uiState.authMode) {
                        AuthMode.GOOGLE -> "AuraStream Viewer"
                        AuthMode.EMAIL -> "Email Member"
                        AuthMode.GUEST -> "Guest Viewer"
                    }
                    val avatarGradient = when (uiState.authMode) {
                        AuthMode.GOOGLE -> listOf(auraColors.accent, auraColors.accent.copy(alpha = 0.72f))
                        AuthMode.EMAIL -> listOf(Color(0xFF16A34A), Color(0xFF15803D))
                        AuthMode.GUEST -> if (auraColors.isDark) {
                            listOf(Color(0xFF334155), Color(0xFF1E293B))
                        } else {
                            listOf(Color(0xFF1E293B), Color(0xFF334155))
                        }
                    }
                    val statusDotColor = when (uiState.authMode) {
                        AuthMode.GOOGLE -> when {
                            uiState.cloudSyncError != null -> auraColors.warning
                            uiState.cloudSynced -> auraColors.success
                            else -> auraColors.accent
                        }
                        AuthMode.EMAIL -> auraColors.accent
                        AuthMode.GUEST -> auraColors.textMuted
                    }
                    val rawBio = profile?.desc?.trim().orEmpty()
                    val customBio = rawBio.takeIf {
                        it.isNotBlank() && !it.equals(uiState.accountEmail.orEmpty().trim(), ignoreCase = true)
                    }
                    val syncRecency = remember(uiState.lastCloudSyncAtMs) {
                        val at = uiState.lastCloudSyncAtMs
                        if (at <= 0L) "" else {
                            val deltaSec = ((System.currentTimeMillis() - at) / 1000L).coerceAtLeast(0L)
                            when {
                                deltaSec < 60L -> "Just now"
                                deltaSec < 3600L -> "${deltaSec / 60L}m ago"
                                else -> "${deltaSec / 3600L}h ago"
                            }
                        }
                    }
                    val subtitleText = customBio ?: when (uiState.authMode) {
                        AuthMode.GOOGLE -> uiState.accountEmail?.ifBlank { null } ?: "Signed in with Google"
                        AuthMode.EMAIL -> uiState.accountEmail?.ifBlank { null } ?: "Local email profile"
                        AuthMode.GUEST -> "Local session · Tap to edit profile"
                    }
                    val glowTint = auraColors.accent.copy(alpha = if (auraColors.isDark) 0.14f else 0.08f)

                    Surface(
                        shape = RoundedCornerShape(24.dp),
                        color = auraColors.surface1,
                        shadowElevation = if (auraColors.isDark) 0.dp else 3.dp,
                        border = BorderStroke(0.9.dp, auraColors.borderSubtle),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .drawBehind {
                                    drawCircle(
                                        brush = Brush.radialGradient(
                                            colors = listOf(glowTint, Color.Transparent),
                                            center = Offset(size.width * 0.92f, size.height * 0.12f),
                                            radius = size.width * 0.62f
                                        ),
                                        radius = size.width * 0.62f,
                                        center = Offset(size.width * 0.92f, size.height * 0.12f)
                                    )
                                }
                        ) {
                            // Top Profile Row (tappable to open Account Sheet)
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clickable { showAccountSheet = true }
                                    .padding(horizontal = 16.dp, vertical = 16.dp)
                                    .testTag("open_login_button"),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Box(modifier = Modifier.size(56.dp)) {
                                    Box(
                                        modifier = Modifier
                                            .size(54.dp)
                                            .clip(CircleShape)
                                            .background(Brush.linearGradient(avatarGradient))
                                            .border(1.5.dp, Color.White.copy(alpha = 0.24f), CircleShape),
                                        contentAlignment = Alignment.Center
                                    ) {
                                        if (uiState.authMode == AuthMode.GUEST) {
                                            Icon(
                                                imageVector = Icons.Default.PersonOutline,
                                                contentDescription = "Guest avatar",
                                                tint = Color.White,
                                                modifier = Modifier.size(26.dp)
                                            )
                                        } else {
                                            Text(
                                                text = displayName.take(1).uppercase(),
                                                style = MaterialTheme.typography.titleLarge,
                                                fontWeight = FontWeight.ExtraBold,
                                                color = Color.White
                                            )
                                        }
                                    }
                                    Box(
                                        modifier = Modifier
                                            .align(Alignment.BottomEnd)
                                            .size(16.dp)
                                            .clip(CircleShape)
                                            .background(auraColors.surface1)
                                            .padding(2.5.dp)
                                    ) {
                                        Box(
                                            modifier = Modifier
                                                .fillMaxSize()
                                                .clip(CircleShape)
                                                .background(statusDotColor)
                                        )
                                    }
                                }

                                Spacer(modifier = Modifier.width(14.dp))

                                Column(modifier = Modifier.weight(1f)) {
                                    Row(
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                                    ) {
                                        Text(
                                            text = displayName,
                                            style = MaterialTheme.typography.titleLarge,
                                            fontWeight = FontWeight.ExtraBold,
                                            color = auraColors.textPrimary,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                            modifier = Modifier.weight(1f, fill = false)
                                        )
                                        Box(
                                            modifier = Modifier
                                                .clip(RoundedCornerShape(6.dp))
                                                .background(
                                                    if (uiState.authMode == AuthMode.GOOGLE) auraColors.accentSoft
                                                    else auraColors.surface2
                                                )
                                                .padding(horizontal = 7.dp, vertical = 2.dp)
                                        ) {
                                            Text(
                                                text = uiState.authMode.label.uppercase(),
                                                fontFamily = JetBrainsMono,
                                                fontSize = 9.sp,
                                                fontWeight = FontWeight.Bold,
                                                color = if (uiState.authMode == AuthMode.GOOGLE) auraColors.accent else auraColors.textSecondary
                                            )
                                        }
                                    }
                                    Spacer(modifier = Modifier.height(3.dp))
                                    Text(
                                        text = subtitleText,
                                        style = MaterialTheme.typography.bodySmall,
                                        color = auraColors.textSecondary,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }

                                Spacer(modifier = Modifier.width(8.dp))

                                Box(
                                    modifier = Modifier
                                        .size(36.dp)
                                        .clip(CircleShape)
                                        .background(auraColors.surface2)
                                        .border(0.75.dp, auraColors.borderSubtle, CircleShape),
                                    contentAlignment = Alignment.Center
                                ) {
                                    Icon(
                                        imageVector = Icons.Default.Edit,
                                        contentDescription = "Edit profile",
                                        tint = auraColors.textSecondary,
                                        modifier = Modifier.size(16.dp)
                                    )
                                }
                            }

                            HorizontalDivider(
                                color = auraColors.borderSubtle,
                                thickness = 0.7.dp,
                                modifier = Modifier.padding(horizontal = 16.dp)
                            )

                            // Integrated Cloud Sync Footer Strip
                            if (uiState.authMode == AuthMode.GOOGLE) {
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(horizontal = 16.dp, vertical = 10.dp),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Icon(
                                        imageVector = Icons.Default.CloudDone,
                                        contentDescription = null,
                                        tint = if (uiState.cloudSyncError != null) auraColors.warning else auraColors.success,
                                        modifier = Modifier.size(16.dp)
                                    )
                                    Spacer(modifier = Modifier.width(8.dp))
                                    Text(
                                        text = when {
                                            uiState.isSyncingCloud -> "Syncing library to cloud..."
                                            uiState.cloudSyncError != null -> uiState.cloudSyncError
                                            syncRecency.isNotBlank() -> "Cloud synced · $syncRecency"
                                            uiState.cloudSynced -> "Google Cloud sync active"
                                            else -> "Connecting cloud sync..."
                                        },
                                        style = MaterialTheme.typography.bodySmall,
                                        color = if (uiState.cloudSyncError != null) auraColors.warning else auraColors.textSecondary,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                        modifier = Modifier.weight(1f)
                                    )
                                    Spacer(modifier = Modifier.width(8.dp))
                                    Box(
                                        modifier = Modifier
                                            .heightIn(min = 48.dp)
                                            .clip(RoundedCornerShape(50))
                                            .background(auraColors.accentSoft)
                                            .clickable(enabled = !uiState.isSyncingCloud) {
                                                viewModel.forceCloudSyncNow()
                                            }
                                            .padding(horizontal = 14.dp, vertical = 10.dp)
                                            .testTag("profile_sync_now_button"),
                                        contentAlignment = Alignment.Center
                                    ) {
                                        Row(
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.spacedBy(5.dp)
                                        ) {
                                            if (uiState.isSyncingCloud) {
                                                CircularProgressIndicator(
                                                    color = auraColors.accent,
                                                    strokeWidth = 2.dp,
                                                    modifier = Modifier.size(12.dp)
                                                )
                                            } else {
                                                Icon(
                                                    imageVector = Icons.Default.Sync,
                                                    contentDescription = "Sync now",
                                                    tint = auraColors.accent,
                                                    modifier = Modifier.size(13.dp)
                                                )
                                            }
                                            Text(
                                                text = if (uiState.isSyncingCloud) "Syncing" else "Sync",
                                                style = MaterialTheme.typography.labelMedium,
                                                fontWeight = FontWeight.Bold,
                                                color = auraColors.accent
                                            )
                                        }
                                    }
                                }
                            } else if (isGoogleCloudAuthAvailable(context)) {
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .heightIn(min = 48.dp)
                                        .clickable {
                                            if (!isLinkingGoogle) {
                                                isLinkingGoogle = true
                                                scope.launch {
                                                    val err = performInteractiveGoogleSignIn(context)
                                                    isLinkingGoogle = false
                                                    if (!err.isNullOrBlank()) {
                                                        viewModel.showToast(err)
                                                    }
                                                }
                                            }
                                        }
                                        .padding(horizontal = 16.dp, vertical = 11.dp)
                                        .testTag("upgrade_google_sync_banner"),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    if (isLinkingGoogle) {
                                        CircularProgressIndicator(
                                            color = auraColors.accent,
                                            strokeWidth = 2.dp,
                                            modifier = Modifier.size(15.dp)
                                        )
                                    } else {
                                        Icon(
                                            imageVector = Icons.Default.CloudUpload,
                                            contentDescription = null,
                                            tint = auraColors.accent,
                                            modifier = Modifier.size(16.dp)
                                        )
                                    }
                                    Spacer(modifier = Modifier.width(8.dp))
                                    Text(
                                        text = "Back up favorites & history with Google",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = auraColors.textSecondary,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                        modifier = Modifier.weight(1f)
                                    )
                                    Spacer(modifier = Modifier.width(8.dp))
                                    Text(
                                        text = if (isLinkingGoogle) "Linking..." else "Connect",
                                        style = MaterialTheme.typography.labelMedium,
                                        fontWeight = FontWeight.Bold,
                                        color = auraColors.accent
                                    )
                                }
                            }
                        }
                    }
                }

                // 3. Precision 4-Column Quick Vault Metrics Dock
                item(key = "profile_metrics_dock") {
                    Surface(
                        shape = RoundedCornerShape(20.dp),
                        color = auraColors.surface1,
                        shadowElevation = if (auraColors.isDark) 0.dp else 1.5.dp,
                        border = BorderStroke(0.85.dp, auraColors.borderSubtle),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(vertical = 8.dp, horizontal = 6.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            HeroMetricItem(
                                count = watchedCount,
                                label = "Watched",
                                dotColor = auraColors.accent,
                                onClick = { viewModel.pushSubScreen(SubScreen.ProfileCollection("history")) },
                                modifier = Modifier
                                    .weight(1f)
                                    .testTag("vault_tab_history")
                            )
                            MetricVerticalDivider()
                            HeroMetricItem(
                                count = favoriteCount,
                                label = "Favorites",
                                dotColor = Color(0xFFD97706),
                                onClick = { viewModel.pushSubScreen(SubScreen.ProfileCollection("favorites")) },
                                modifier = Modifier
                                    .weight(1f)
                                    .testTag("vault_tab_favorites")
                            )
                            MetricVerticalDivider()
                            HeroMetricItem(
                                count = watchLaterCount,
                                label = "Later",
                                dotColor = auraColors.accent,
                                onClick = { viewModel.pushSubScreen(SubScreen.ProfileCollection("watch_later")) },
                                modifier = Modifier
                                    .weight(1f)
                                    .testTag("vault_tab_watch_later")
                            )
                            MetricVerticalDivider()
                            HeroMetricItem(
                                count = downloadsCount,
                                label = "Offline",
                                dotColor = auraColors.success,
                                onClick = { viewModel.pushSubScreen(SubScreen.Downloads(0)) },
                                modifier = Modifier
                                    .weight(1f)
                                    .testTag("vault_tab_downloads")
                            )
                        }
                    }
                }

                // 4. Optional In-App One-Tap Update Banner
                val updateState = uiState.appUpdateState
                val availableUpdate = updateState.availableUpdate
                if (availableUpdate != null && (!updateState.dismissedBanner || updateState.isDownloading)) {
                    item(key = "profile_update_banner") {
                        val isReadyToInstall = !updateState.downloadedApkPath.isNullOrBlank() && !updateState.isDownloading
                        Surface(
                            shape = RoundedCornerShape(20.dp),
                            color = auraColors.surface1,
                            border = BorderStroke(1.dp, auraColors.accent.copy(alpha = 0.40f)),
                            shadowElevation = if (auraColors.isDark) 0.dp else 2.dp,
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("profile_update_banner")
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
                                            .background(auraColors.accentSoft),
                                        contentAlignment = Alignment.Center
                                    ) {
                                        Icon(
                                            imageVector = Icons.Default.SystemUpdate,
                                            contentDescription = "Update available",
                                            tint = auraColors.accent,
                                            modifier = Modifier.size(20.dp)
                                        )
                                    }
                                    Spacer(modifier = Modifier.width(12.dp))
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text(
                                            text = "Update v${availableUpdate.versionName}",
                                            style = MaterialTheme.typography.titleSmall,
                                            fontWeight = FontWeight.ExtraBold,
                                            color = auraColors.textPrimary,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                        val subtitle = when {
                                            updateState.isDownloading -> {
                                                val downloadedLabel = formatBytes(updateState.downloadedBytes)
                                                val totalLabel = if (updateState.totalBytes > 0L) formatBytes(updateState.totalBytes) else ""
                                                if (totalLabel.isNotBlank()) "Downloading $downloadedLabel / $totalLabel (${updateState.downloadProgressPercent}%)"
                                                else "Downloading update (${updateState.downloadProgressPercent}%)"
                                            }
                                            updateState.needsInstallPermission -> "Allow installs, then tap Install Update"
                                            isReadyToInstall -> "Verified APK ready to install"
                                            availableUpdate.sizeBytes > 0L -> "${formatBytes(availableUpdate.sizeBytes)} · Latest build available"
                                            else -> "New build ready for install"
                                        }
                                        Text(
                                            text = subtitle,
                                            style = MaterialTheme.typography.bodySmall,
                                            color = auraColors.textMuted,
                                            maxLines = 2,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                    }
                                    if (!updateState.isDownloading) {
                                        IconButton(
                                            onClick = { viewModel.dismissAppUpdateBanner() },
                                            modifier = Modifier
                                                .size(48.dp)
                                                .testTag("profile_update_dismiss_button")
                                        ) {
                                            Icon(
                                                imageVector = Icons.Default.Close,
                                                contentDescription = "Dismiss update banner",
                                                tint = auraColors.textMuted,
                                                modifier = Modifier.size(18.dp)
                                            )
                                        }
                                    }
                                }

                                if (updateState.isDownloading) {
                                    LinearProgressIndicator(
                                        progress = { (updateState.downloadProgressPercent / 100f).coerceIn(0f, 1f) },
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .height(5.dp)
                                            .clip(RoundedCornerShape(50)),
                                        color = auraColors.accent,
                                        trackColor = auraColors.surface3
                                    )
                                    OutlinedButton(
                                        onClick = { viewModel.cancelAppUpdateDownload() },
                                        shape = RoundedCornerShape(12.dp),
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .heightIn(min = 48.dp)
                                            .testTag("profile_update_cancel_button")
                                    ) {
                                        Text("Cancel Download", fontWeight = FontWeight.SemiBold)
                                    }
                                } else {
                                    Button(
                                        onClick = {
                                            if (isReadyToInstall) {
                                                viewModel.retryInstallDownloadedApk(context)
                                            } else {
                                                viewModel.downloadAndInstallAppUpdate(context)
                                            }
                                        },
                                        shape = RoundedCornerShape(12.dp),
                                        colors = ButtonDefaults.buttonColors(
                                            containerColor = auraColors.accent,
                                            contentColor = Color.White
                                        ),
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .heightIn(min = 48.dp)
                                            .testTag("profile_update_download_button")
                                    ) {
                                        Icon(
                                            imageVector = if (isReadyToInstall) Icons.Default.InstallMobile else Icons.Default.Download,
                                            contentDescription = null,
                                            modifier = Modifier.size(18.dp)
                                        )
                                        Spacer(modifier = Modifier.width(8.dp))
                                        Text(
                                            text = if (isReadyToInstall) "Install Update" else "Download & Install",
                                            fontWeight = FontWeight.Bold
                                        )
                                    }
                                }
                            }
                        }
                    }
                }

                // 5. Continue Watching Cinema Rail
                item(key = "profile_continue_watching") {
                    Column {
                        ProfileSectionHeader(
                            title = "Continue Watching",
                            count = watchedCount,
                            actionLabel = "See all",
                            onAction = { viewModel.pushSubScreen(SubScreen.ProfileCollection("history")) }
                        )

                        Spacer(modifier = Modifier.height(8.dp))

                        if (uiState.history.isEmpty()) {
                            Surface(
                                onClick = { viewModel.selectTab(PrimaryTab.HOME) },
                                shape = RoundedCornerShape(20.dp),
                                color = auraColors.surface1,
                                shadowElevation = if (auraColors.isDark) 0.dp else 1.5.dp,
                                border = BorderStroke(0.85.dp, auraColors.borderSubtle),
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(horizontal = 14.dp, vertical = 14.dp),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Box(
                                        modifier = Modifier
                                            .size(40.dp)
                                            .clip(RoundedCornerShape(12.dp))
                                            .background(auraColors.accentSoft),
                                        contentAlignment = Alignment.Center
                                    ) {
                                        Icon(
                                            imageVector = Icons.Default.PlayArrow,
                                            contentDescription = null,
                                            tint = auraColors.accent,
                                            modifier = Modifier.size(21.dp)
                                        )
                                    }
                                    Spacer(modifier = Modifier.width(12.dp))
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text(
                                            text = "Pick up where you left off",
                                            style = MaterialTheme.typography.titleSmall,
                                            fontWeight = FontWeight.Bold,
                                            color = auraColors.textPrimary
                                        )
                                        Text(
                                            text = "Watched episodes save automatically for instant resume.",
                                            style = MaterialTheme.typography.bodySmall,
                                            color = auraColors.textMuted,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                    }
                                    Icon(
                                        imageVector = Icons.Default.ChevronRight,
                                        contentDescription = null,
                                        tint = auraColors.textMuted,
                                        modifier = Modifier.size(18.dp)
                                    )
                                }
                            }
                        } else {
                            LazyRow(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                                items(uiState.history.take(10), key = { it.id }) { item ->
                                    val progressFraction = if (item.dur > 0) {
                                        (item.t.toFloat() / item.dur.toFloat()).coerceIn(0.05f, 1f)
                                    } else 0.14f
                                    val progressPct = (progressFraction * 100f).toInt().coerceIn(1, 100)

                                    Surface(
                                        onClick = {
                                            val card = uiState.knownVideos[item.id]
                                                ?: uiState.homeCatalog.firstOrNull { it.id == item.id }
                                                ?: VideoCard(
                                                    id = item.id,
                                                    title = item.title,
                                                    cover = item.cover,
                                                    tags = item.tags,
                                                    episodeCount = item.episodeCount.coerceAtLeast(item.ep),
                                                    totalEpisodes = item.episodeCount.coerceAtLeast(item.ep),
                                                    isFinished = item.isFinished
                                                )
                                            val feedContext = if (uiState.homeCatalog.any { it.id == card.id }) {
                                                uiState.homeCatalog
                                            } else {
                                                listOf(card) + uiState.homeCatalog
                                            }
                                            viewModel.openDramaInFeed(card, feedContext, item.ep)
                                        },
                                        shape = RoundedCornerShape(16.dp),
                                        color = auraColors.surface1,
                                        shadowElevation = if (auraColors.isDark) 0.dp else 2.dp,
                                        border = BorderStroke(0.8.dp, auraColors.borderSubtle),
                                        modifier = Modifier.width(156.dp)
                                    ) {
                                        Column(modifier = Modifier.fillMaxWidth()) {
                                            Box(
                                                modifier = Modifier
                                                    .fillMaxWidth()
                                                    .aspectRatio(1.56f)
                                            ) {
                                                DecryptingCoverImage(
                                                    coverUrl = item.cover,
                                                    title = item.title,
                                                    seedId = item.id,
                                                    maxDecodeDimensionPx = 320,
                                                    modifier = Modifier.fillMaxSize()
                                                )
                                                Box(
                                                    modifier = Modifier
                                                        .align(Alignment.BottomCenter)
                                                        .fillMaxWidth()
                                                        .height(44.dp)
                                                        .background(
                                                            Brush.verticalGradient(
                                                                listOf(Color.Transparent, Color.Black.copy(alpha = 0.72f))
                                                            )
                                                        )
                                                )
                                                Box(
                                                    modifier = Modifier
                                                        .align(Alignment.TopStart)
                                                        .padding(7.dp)
                                                        .clip(RoundedCornerShape(6.dp))
                                                        .background(Color(0xCC090D16))
                                                        .padding(horizontal = 6.dp, vertical = 2.dp)
                                                ) {
                                                    Text(
                                                        text = "EP ${item.ep}",
                                                        fontFamily = JetBrainsMono,
                                                        fontSize = 9.sp,
                                                        fontWeight = FontWeight.Bold,
                                                        color = Color.White
                                                    )
                                                }
                                                Box(
                                                    modifier = Modifier
                                                        .align(Alignment.BottomEnd)
                                                        .padding(end = 7.dp, bottom = 8.dp)
                                                        .size(26.dp)
                                                        .clip(CircleShape)
                                                        .background(Color(0xCC090D16)),
                                                    contentAlignment = Alignment.Center
                                                ) {
                                                    Icon(
                                                        imageVector = Icons.Default.PlayArrow,
                                                        contentDescription = "Resume",
                                                        tint = Color.White,
                                                        modifier = Modifier.size(15.dp)
                                                    )
                                                }
                                                Box(
                                                    modifier = Modifier
                                                        .align(Alignment.BottomStart)
                                                        .fillMaxWidth()
                                                        .height(3.dp)
                                                        .background(Color.White.copy(alpha = 0.28f))
                                                ) {
                                                    Box(
                                                        modifier = Modifier
                                                            .fillMaxHeight()
                                                            .fillMaxWidth(progressFraction)
                                                            .background(auraColors.accent)
                                                    )
                                                }
                                            }
                                            Column(
                                                modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp)
                                            ) {
                                                Text(
                                                    text = item.title,
                                                    style = MaterialTheme.typography.titleSmall,
                                                    fontWeight = FontWeight.Bold,
                                                    color = auraColors.textPrimary,
                                                    maxLines = 1,
                                                    overflow = TextOverflow.Ellipsis
                                                )
                                                Spacer(modifier = Modifier.height(2.dp))
                                                Text(
                                                    text = "Ep ${item.ep} · $progressPct% watched",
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

                // 6. My Library: Offline Vault Spotlight + Collection Bento Pair
                item(key = "profile_library_section") {
                    val activeFirst = activeWorkers.firstOrNull()
                        ?: activeList.firstOrNull { !it.paused && it.failedReason == null }
                        ?: activeList.firstOrNull()
                    val totalSpeed = activeWorkers.sumOf { it.speedBytesPerSec.coerceAtLeast(0L) }
                    val activePercent = if (activeList.isNotEmpty()) {
                        (activeList.sumOf {
                            AuraViewModel.reconcileDownloadProgress(
                                it.downloadedBytes,
                                it.totalBytes,
                                it.progressPercent
                            ).third
                        } / activeList.size).coerceIn(0, 100)
                    } else 0
                    val hasOnlyFailed = activeList.isNotEmpty() && failedQueueCount == activeList.size
                    val vaultAccent = if (hasOnlyFailed) auraColors.danger else auraColors.accent

                    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                        ProfileSectionHeader(
                            title = "My Library",
                            count = null,
                            actionLabel = "Downloads",
                            onAction = { viewModel.pushSubScreen(SubScreen.Downloads(0)) }
                        )

                        // Executive Offline Vault Card
                        Surface(
                            onClick = {
                                viewModel.pushSubScreen(
                                    SubScreen.Downloads(if (activeList.isNotEmpty() && downloadsCount == 0) 1 else 0)
                                )
                            },
                            shape = RoundedCornerShape(22.dp),
                            color = auraColors.surface1,
                            shadowElevation = if (auraColors.isDark) 0.dp else 3.dp,
                            border = BorderStroke(
                                width = 1.dp,
                                color = when {
                                    hasOnlyFailed -> auraColors.danger.copy(alpha = 0.45f)
                                    activeList.isNotEmpty() -> auraColors.accent.copy(alpha = 0.50f)
                                    downloadsCount > 0 -> auraColors.accent.copy(alpha = 0.25f)
                                    else -> auraColors.borderSubtle
                                }
                            ),
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("profile_downloads_card")
                        ) {
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(16.dp),
                                verticalArrangement = Arrangement.spacedBy(14.dp)
                            ) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Box(
                                        modifier = Modifier
                                            .size(46.dp)
                                            .clip(RoundedCornerShape(14.dp))
                                            .background(vaultAccent.copy(alpha = 0.14f))
                                            .border(0.8.dp, vaultAccent.copy(alpha = 0.30f), RoundedCornerShape(14.dp)),
                                        contentAlignment = Alignment.Center
                                    ) {
                                        Icon(
                                            imageVector = when {
                                                hasOnlyFailed -> Icons.Default.ErrorOutline
                                                activeWorkers.isNotEmpty() -> Icons.Default.Downloading
                                                else -> Icons.Default.FolderCopy
                                            },
                                            contentDescription = "Download Folder",
                                            tint = vaultAccent,
                                            modifier = Modifier.size(22.dp)
                                        )
                                    }
                                    Spacer(modifier = Modifier.width(12.dp))
                                    Column(modifier = Modifier.weight(1f)) {
                                        Row(
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.spacedBy(7.dp)
                                        ) {
                                            Text(
                                                text = "Download Folder",
                                                style = MaterialTheme.typography.titleMedium,
                                                fontWeight = FontWeight.ExtraBold,
                                                color = auraColors.textPrimary
                                            )
                                            if (totalOfflineBytes > 0L || activeList.isNotEmpty()) {
                                                Box(
                                                    modifier = Modifier
                                                        .clip(RoundedCornerShape(50))
                                                        .background(vaultAccent.copy(alpha = 0.13f))
                                                        .padding(horizontal = 7.dp, vertical = 2.dp)
                                                ) {
                                                    Text(
                                                        text = when {
                                                            hasOnlyFailed -> "$failedQueueCount FAILED"
                                                            activeWorkers.isNotEmpty() -> "$activePercent%"
                                                            else -> formatBytes(totalOfflineBytes)
                                                        },
                                                        fontFamily = JetBrainsMono,
                                                        fontSize = 9.5.sp,
                                                        fontWeight = FontWeight.Bold,
                                                        color = vaultAccent
                                                    )
                                                }
                                            }
                                        }
                                        Spacer(modifier = Modifier.height(2.dp))
                                        Text(
                                            text = when {
                                                hasOnlyFailed -> "$failedQueueCount failed · Tap to retry"
                                                activeWorkers.isNotEmpty() && totalSpeed > 0L ->
                                                    "${activeWorkers.size} downloading · ${formatBytes(totalSpeed)}/s"
                                                activeList.isNotEmpty() && uiState.isDownloadQueuePaused ->
                                                    "Queue paused · ${activeList.size} pending"
                                                activeList.isNotEmpty() ->
                                                    "${activeList.size} queued in download manager"
                                                downloadsCount > 0 ->
                                                    "$downloadedSeriesCount ${if (downloadedSeriesCount == 1) "folder" else "folders"} · $downloadsCount ${if (downloadsCount == 1) "episode" else "episodes"} ready offline"
                                                else ->
                                                    "Save episodes for zero-data offline viewing"
                                            },
                                            style = MaterialTheme.typography.bodySmall,
                                            color = if (activeList.isNotEmpty()) vaultAccent else auraColors.textSecondary,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                    }
                                    Spacer(modifier = Modifier.width(8.dp))
                                    Icon(
                                        imageVector = Icons.Default.ChevronRight,
                                        contentDescription = "Open Download Folder",
                                        tint = auraColors.textMuted,
                                        modifier = Modifier.size(20.dp)
                                    )
                                }

                                // Live Queue Progress OR Compact Storage Bar
                                if (activeFirst != null && !hasOnlyFailed) {
                                    Column(verticalArrangement = Arrangement.spacedBy(5.dp)) {
                                        LinearProgressIndicator(
                                            progress = { (activePercent / 100f).coerceIn(0f, 1f) },
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .height(5.dp)
                                                .clip(RoundedCornerShape(50)),
                                            color = auraColors.accent,
                                            trackColor = auraColors.surface2
                                        )
                                        Row(
                                            modifier = Modifier.fillMaxWidth(),
                                            horizontalArrangement = Arrangement.SpaceBetween,
                                            verticalAlignment = Alignment.CenterVertically
                                        ) {
                                            Text(
                                                text = activeFirst.title.substringBefore(" - EP").ifBlank { "Episode ${activeFirst.epNum}" },
                                                style = MaterialTheme.typography.labelSmall,
                                                color = auraColors.textSecondary,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis,
                                                modifier = Modifier.weight(1f)
                                            )
                                            Spacer(modifier = Modifier.width(8.dp))
                                            Text(
                                                text = "EP ${activeFirst.epNum} · $activePercent%",
                                                fontFamily = JetBrainsMono,
                                                fontSize = 10.sp,
                                                fontWeight = FontWeight.Bold,
                                                color = auraColors.accent
                                            )
                                        }
                                    }
                                } else if (deviceStorage != null) {
                                    val offlineFrac = if (totalOfflineBytes > 0L) {
                                        (totalOfflineBytes.toFloat() / totalDeviceBytes.toFloat()).coerceIn(0.02f, 0.70f)
                                    } else 0f
                                    val freeFrac = (freeDeviceBytes.toFloat() / totalDeviceBytes.toFloat()).coerceIn(0.05f, 0.90f)
                                    val systemFrac = (1f - offlineFrac - freeFrac).coerceAtLeast(0.05f)
                                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                        Row(
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .height(5.dp)
                                                .clip(RoundedCornerShape(50))
                                                .background(auraColors.surface2),
                                            horizontalArrangement = Arrangement.spacedBy(2.dp)
                                        ) {
                                            if (offlineFrac > 0f) {
                                                Box(
                                                    modifier = Modifier
                                                        .weight(offlineFrac)
                                                        .fillMaxHeight()
                                                        .background(auraColors.accent)
                                                )
                                            }
                                            Box(
                                                modifier = Modifier
                                                    .weight(systemFrac)
                                                    .fillMaxHeight()
                                                    .background(if (auraColors.isDark) Color(0xFF394357) else Color(0xFFD6DFEC))
                                            )
                                            Box(
                                                modifier = Modifier
                                                    .weight(freeFrac)
                                                    .fillMaxHeight()
                                                    .background(auraColors.success)
                                            )
                                        }
                                        Row(
                                            modifier = Modifier.fillMaxWidth(),
                                            horizontalArrangement = Arrangement.SpaceBetween,
                                            verticalAlignment = Alignment.CenterVertically
                                        ) {
                                            Text(
                                                text = if (totalOfflineBytes > 0L) {
                                                    "${formatBytes(totalOfflineBytes)} saved"
                                                } else {
                                                    "~$capacityHevc HEVC eps fit free space"
                                                },
                                                fontFamily = JetBrainsMono,
                                                fontSize = 10.sp,
                                                color = auraColors.textSecondary,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis
                                            )
                                            Text(
                                                text = "${formatBytes(freeDeviceBytes)} free",
                                                fontFamily = JetBrainsMono,
                                                fontSize = 10.sp,
                                                fontWeight = FontWeight.SemiBold,
                                                color = auraColors.success
                                            )
                                        }
                                    }
                                }

                                // Overlapping Stacked Cover Deck + Open CTA
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    if (downloadedSeriesPreviews.isNotEmpty()) {
                                        Row(
                                            verticalAlignment = Alignment.CenterVertically,
                                            modifier = Modifier.weight(1f)
                                        ) {
                                            Box(
                                                modifier = Modifier
                                                    .height(42.dp)
                                                    .width((32 + (downloadedSeriesPreviews.size - 1) * 24).dp)
                                            ) {
                                                downloadedSeriesPreviews.forEachIndexed { idx, (vid, title, cover) ->
                                                    Box(
                                                        modifier = Modifier
                                                            .offset(x = (idx * 24).dp)
                                                            .zIndex((downloadedSeriesPreviews.size - idx).toFloat())
                                                            .width(32.dp)
                                                            .height(42.dp)
                                                            .clip(RoundedCornerShape(8.dp))
                                                            .background(auraColors.surface2)
                                                            .border(1.5.dp, auraColors.surface1, RoundedCornerShape(8.dp))
                                                    ) {
                                                        DecryptingCoverImage(
                                                            coverUrl = cover,
                                                            title = title,
                                                            seedId = vid,
                                                            maxDecodeDimensionPx = 140,
                                                            modifier = Modifier.fillMaxSize()
                                                        )
                                                    }
                                                }
                                            }
                                            if (downloadedSeriesCount > downloadedSeriesPreviews.size) {
                                                Spacer(modifier = Modifier.width(8.dp))
                                                Text(
                                                    text = "+${downloadedSeriesCount - downloadedSeriesPreviews.size}",
                                                    fontFamily = JetBrainsMono,
                                                    fontSize = 11.sp,
                                                    fontWeight = FontWeight.Bold,
                                                    color = auraColors.textMuted
                                                )
                                            }
                                        }
                                    } else {
                                        Row(
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                                            modifier = Modifier.weight(1f)
                                        ) {
                                            Icon(
                                                imageVector = Icons.Default.SdStorage,
                                                contentDescription = null,
                                                tint = auraColors.textMuted,
                                                modifier = Modifier.size(15.dp)
                                            )
                                            Text(
                                                text = "Batch & single-episode vault",
                                                style = MaterialTheme.typography.labelMedium,
                                                color = auraColors.textMuted,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis
                                            )
                                        }
                                    }

                                    Spacer(modifier = Modifier.width(10.dp))

                                    Row(
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(5.dp),
                                        modifier = Modifier
                                            .clip(RoundedCornerShape(50))
                                            .background(vaultAccent.copy(alpha = 0.13f))
                                            .padding(horizontal = 13.dp, vertical = 7.dp)
                                    ) {
                                        Text(
                                            text = when {
                                                hasOnlyFailed -> "Review Failed"
                                                activeList.isNotEmpty() && downloadsCount == 0 -> "View Queue"
                                                downloadsCount > 0 -> "Open Folder"
                                                else -> "Open Vault"
                                            },
                                            style = MaterialTheme.typography.labelMedium,
                                            fontWeight = FontWeight.Bold,
                                            color = vaultAccent
                                        )
                                        Icon(
                                            imageVector = Icons.AutoMirrored.Filled.ArrowForward,
                                            contentDescription = null,
                                            tint = vaultAccent,
                                            modifier = Modifier.size(13.dp)
                                        )
                                    }
                                }
                            }
                        }

                        // Symmetrical Phone-Proportioned Bento Pair
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(12.dp)
                        ) {
                            CinemaCollectionCard(
                                title = "Favorites",
                                subtitle = if (favoriteCount > 0) "$favoriteCount saved" else "Starred dramas",
                                count = favoriteCount,
                                previewCover = favPreviewCover,
                                icon = Icons.Default.Star,
                                accentTint = Color(0xFFD97706),
                                onClick = { viewModel.pushSubScreen(SubScreen.ProfileCollection("favorites")) },
                                modifier = Modifier.weight(1f)
                            )
                            CinemaCollectionCard(
                                title = "Watch Later",
                                subtitle = if (watchLaterCount > 0) "$watchLaterCount queued" else "Saved queue",
                                count = watchLaterCount,
                                previewCover = watchLaterPreviewCover,
                                icon = Icons.Default.Schedule,
                                accentTint = auraColors.accent,
                                onClick = { viewModel.pushSubScreen(SubScreen.ProfileCollection("watch_later")) },
                                modifier = Modifier.weight(1f)
                            )
                        }
                    }
                }

                // 7. Following Creators Rail
                if (uiState.follows.isNotEmpty()) {
                    item(key = "profile_following_creators") {
                        val followedCreators = remember(
                            uiState.follows,
                            uiState.detailCache,
                            uiState.communityPosts,
                            uiState.knownVideos,
                            uiState.homeCatalog
                        ) {
                            viewModel.resolveFollowedCreators(uiState)
                        }
                        Column {
                            ProfileSectionHeader(
                                title = "Following Creators",
                                count = followedCreators.size,
                                actionLabel = "Community",
                                onAction = { viewModel.pushSubScreen(SubScreen.CommunityPosts) }
                            )
                            Spacer(modifier = Modifier.height(8.dp))
                            LazyRow(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                                items(followedCreators, key = { it.id }) { creator ->
                                    Surface(
                                        onClick = { viewModel.pushSubScreen(SubScreen.CreatorProfile(creator)) },
                                        shape = RoundedCornerShape(16.dp),
                                        color = auraColors.surface1,
                                        border = BorderStroke(0.8.dp, auraColors.borderSubtle),
                                        modifier = Modifier.testTag("profile_followed_creator_${creator.id}")
                                    ) {
                                        Row(
                                            verticalAlignment = Alignment.CenterVertically,
                                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp)
                                        ) {
                                            Box(
                                                modifier = Modifier
                                                    .size(34.dp)
                                                    .clip(CircleShape)
                                                    .background(auraColors.accentSoft),
                                                contentAlignment = Alignment.Center
                                            ) {
                                                Text(
                                                    text = creator.name.take(2).uppercase(),
                                                    fontFamily = JetBrainsMono,
                                                    fontWeight = FontWeight.Bold,
                                                    fontSize = 11.5.sp,
                                                    color = auraColors.accent
                                                )
                                            }
                                            Spacer(modifier = Modifier.width(10.dp))
                                            Column {
                                                Text(
                                                    text = creator.name,
                                                    style = MaterialTheme.typography.titleSmall,
                                                    fontWeight = FontWeight.Bold,
                                                    color = auraColors.textPrimary,
                                                    maxLines = 1,
                                                    overflow = TextOverflow.Ellipsis
                                                )
                                                Text(
                                                    text = "Creator Studio",
                                                    style = MaterialTheme.typography.labelSmall,
                                                    color = auraColors.textMuted
                                                )
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }
                }

                if (AuraAdsManager.isAdsEnabled) {
                    item(key = "profile_banner_ad") {
                        AuraBannerAd(placementKey = "profile")
                    }
                }

                // 8. Clean AAA Footer Branding
                item(key = "profile_footer") {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(top = 6.dp, bottom = 4.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(2.dp)
                    ) {
                        Text(
                            text = if (com.aurastream.app.data.AuraSecurityGuard.isPublicRestrictedUi) {
                                "AuraStream v${BuildConfig.VERSION_NAME}"
                            } else {
                                "AuraStream v${BuildConfig.VERSION_NAME} · ${AuraAdsManager.editionShortLabel()}"
                            },
                            fontFamily = JetBrainsMono,
                            fontSize = 10.5.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = auraColors.textMuted,
                            textAlign = TextAlign.Center
                        )
                        Text(
                            text = "This App Created by AAA. All rights reserved.",
                            style = MaterialTheme.typography.bodySmall,
                            color = auraColors.textMuted,
                            textAlign = TextAlign.Center
                        )
                    }
                }
            }
        }
    }

    // Polished Phone-First Account & Profile Bottom Sheet
    if (showAccountSheet) {
        val currentName = uiState.userProfile?.nickname.orEmpty()
        val initialBioText = uiState.userProfile?.desc?.trim()
            ?.takeIf { !it.equals(uiState.accountEmail.orEmpty().trim(), ignoreCase = true) }
            .orEmpty()
        var nickname by remember(showAccountSheet) { mutableStateOf(currentName) }
        var bioText by remember(showAccountSheet) { mutableStateOf(initialBioText) }
        var isSigningOut by remember { mutableStateOf(false) }

        val dialogDisplayName = nickname.trim().ifBlank {
            currentName.ifBlank { uiState.authMode.label }
        }
        val dialogAvatarGradient = when (uiState.authMode) {
            AuthMode.GOOGLE -> listOf(auraColors.accent, auraColors.accent.copy(alpha = 0.72f))
            AuthMode.EMAIL -> listOf(Color(0xFF16A34A), Color(0xFF15803D))
            AuthMode.GUEST -> listOf(Color(0xFF475569), Color(0xFF1E293B))
        }
        val googleAuthAvailable = remember(context) { isGoogleCloudAuthAvailable(context) }
        val syncSummaryText = when (uiState.authMode) {
            AuthMode.GOOGLE -> when {
                uiState.cloudSyncError != null -> "Sync issue: ${uiState.cloudSyncError}"
                uiState.cloudSynced && uiState.lastCloudSyncAtMs > 0L -> {
                    val deltaSec = ((System.currentTimeMillis() - uiState.lastCloudSyncAtMs) / 1000L).coerceAtLeast(0L)
                    val ago = when {
                        deltaSec < 60L -> "just now"
                        deltaSec < 3600L -> "${deltaSec / 60L}m ago"
                        else -> "${deltaSec / 3600L}h ago"
                    }
                    "Cloud backup active · Synced $ago"
                }
                uiState.cloudSynced -> "Favorites, Watch Later, History & Settings synced to Cloud"
                else -> "Connecting to Cloud sync..."
            }
            AuthMode.EMAIL -> if (googleAuthAvailable) {
                "Saved on this device. Connect Google anytime for cloud backup."
            } else {
                "Saved locally in your private on-device vault."
            }
            AuthMode.GUEST -> if (googleAuthAvailable) {
                "Guest session stays on this device. Connect Google for cloud sync."
            } else {
                "Guest session saved locally on this device."
            }
        }

        ModalBottomSheet(
            onDismissRequest = { if (!isSigningOut && !isLinkingGoogle) showAccountSheet = false },
            containerColor = auraColors.surface1,
            contentColor = auraColors.textPrimary,
            shape = RoundedCornerShape(topStart = 26.dp, topEnd = 26.dp),
            dragHandle = { BottomSheetDefaults.DragHandle(color = auraColors.borderSubtle) }
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .navigationBarsPadding()
                    .verticalScroll(rememberScrollState())
                    .padding(start = 20.dp, end = 20.dp, bottom = 24.dp),
                verticalArrangement = Arrangement.spacedBy(14.dp)
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    Box(
                        modifier = Modifier
                            .size(48.dp)
                            .clip(CircleShape)
                            .background(Brush.linearGradient(dialogAvatarGradient)),
                        contentAlignment = Alignment.Center
                    ) {
                        if (uiState.authMode == AuthMode.GUEST) {
                            Icon(
                                imageVector = Icons.Default.PersonOutline,
                                contentDescription = null,
                                tint = Color.White,
                                modifier = Modifier.size(24.dp)
                            )
                        } else {
                            Text(
                                text = dialogDisplayName.take(1).uppercase(),
                                style = MaterialTheme.typography.titleLarge,
                                fontWeight = FontWeight.ExtraBold,
                                color = Color.White
                            )
                        }
                    }
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = when (uiState.authMode) {
                                AuthMode.GOOGLE -> "Google Cloud Account"
                                AuthMode.EMAIL -> "Email Account"
                                AuthMode.GUEST -> "Guest Session"
                            },
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.ExtraBold,
                            color = auraColors.textPrimary
                        )
                        Text(
                            text = when (uiState.authMode) {
                                AuthMode.GOOGLE -> uiState.accountEmail?.ifBlank { null } ?: "Signed in with Google"
                                AuthMode.EMAIL -> uiState.accountEmail?.ifBlank { null } ?: "Local Email Account"
                                AuthMode.GUEST -> "Local Device Vault"
                            },
                            style = MaterialTheme.typography.bodySmall,
                            color = auraColors.accent,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }

                // Compact Stats Row
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(16.dp))
                        .background(auraColors.surface2)
                        .border(0.7.dp, auraColors.borderSubtle, RoundedCornerShape(16.dp))
                        .padding(horizontal = 10.dp, vertical = 10.dp),
                    horizontalArrangement = Arrangement.SpaceEvenly
                ) {
                    SheetStatMini(watchedCount.toString(), "Watched", auraColors.textPrimary)
                    SheetStatMini(favoriteCount.toString(), "Favs", Color(0xFFD97706))
                    SheetStatMini(watchLaterCount.toString(), "Later", auraColors.accent)
                    SheetStatMini(
                        if (totalOfflineBytes > 0L) "$downloadsCount (${formatBytes(totalOfflineBytes)})" else downloadsCount.toString(),
                        "Offline",
                        auraColors.success
                    )
                }

                Text(
                    text = syncSummaryText,
                    style = MaterialTheme.typography.bodySmall,
                    color = auraColors.textSecondary
                )

                OutlinedTextField(
                    value = nickname,
                    onValueChange = { nickname = it.take(60) },
                    label = { Text("Display Name") },
                    singleLine = true,
                    shape = RoundedCornerShape(14.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("login_nickname_input")
                )

                OutlinedTextField(
                    value = bioText,
                    onValueChange = { bioText = it.take(80) },
                    label = { Text("Profile Tagline (Optional)") },
                    placeholder = { Text("Favorite drama genre or note") },
                    singleLine = true,
                    shape = RoundedCornerShape(14.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("login_bio_input")
                )

                if (uiState.authMode == AuthMode.GOOGLE) {
                    OutlinedButton(
                        enabled = !isSigningOut && !uiState.isSyncingCloud,
                        onClick = { viewModel.forceCloudSyncNow() },
                        shape = RoundedCornerShape(14.dp),
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 48.dp)
                            .testTag("dialog_sync_now_button")
                    ) {
                        Icon(
                            imageVector = Icons.Default.Sync,
                            contentDescription = null,
                            modifier = Modifier.size(17.dp)
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        Text(if (uiState.isSyncingCloud) "Syncing Library..." else "Sync Library Now")
                    }
                } else if (googleAuthAvailable) {
                    OutlinedButton(
                        enabled = !isSigningOut && !isLinkingGoogle,
                        onClick = {
                            isLinkingGoogle = true
                            scope.launch {
                                val err = performInteractiveGoogleSignIn(context)
                                isLinkingGoogle = false
                                val hasCurrentUser = runCatching {
                                    com.google.firebase.auth.FirebaseAuth.getInstance().currentUser != null
                                }.getOrDefault(false)
                                if (!err.isNullOrBlank()) {
                                    viewModel.showToast(err)
                                } else if (hasCurrentUser) {
                                    showAccountSheet = false
                                }
                            }
                        },
                        shape = RoundedCornerShape(14.dp),
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 48.dp)
                            .testTag("dialog_connect_google_button")
                    ) {
                        Icon(
                            imageVector = Icons.Default.CloudDone,
                            contentDescription = null,
                            modifier = Modifier.size(17.dp)
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        Text(if (isLinkingGoogle) "Connecting Google..." else "Connect Google Cloud Sync")
                    }
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    OutlinedButton(
                        enabled = !isSigningOut && !isLinkingGoogle,
                        onClick = {
                            isSigningOut = true
                            scope.launch {
                                if (uiState.authMode == AuthMode.GOOGLE) {
                                    signOutFromFirebase(context) {
                                        viewModel.stopCloudSync()
                                    }
                                }
                                onSignOutSession()
                                isSigningOut = false
                                showAccountSheet = false
                            }
                        },
                        shape = RoundedCornerShape(14.dp),
                        border = BorderStroke(1.dp, auraColors.danger.copy(alpha = 0.45f)),
                        modifier = Modifier
                            .weight(1f)
                            .heightIn(min = 48.dp)
                            .testTag("sign_out_button")
                    ) {
                        Text(
                            text = if (isSigningOut) {
                                "Signing Out..."
                            } else if (uiState.authMode == AuthMode.GUEST) {
                                "Switch Account"
                            } else {
                                "Sign Out"
                            },
                            color = auraColors.danger,
                            fontWeight = FontWeight.SemiBold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }

                    Button(
                        enabled = !isSigningOut && !isLinkingGoogle,
                        onClick = {
                            viewModel.updateUserProfile(nickname, bioText)
                            showAccountSheet = false
                        },
                        shape = RoundedCornerShape(14.dp),
                        colors = ButtonDefaults.buttonColors(
                            containerColor = auraColors.accent,
                            contentColor = Color.White
                        ),
                        modifier = Modifier
                            .weight(1f)
                            .heightIn(min = 48.dp)
                            .testTag("confirm_login_button")
                    ) {
                        Text("Save", fontWeight = FontWeight.Bold)
                    }
                }
            }
        }
    }
}

@Composable
private fun SheetStatMini(
    value: String,
    label: String,
    valueColor: Color
) {
    val auraColors = LocalAuraColors.current
    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        Text(
            text = value,
            fontFamily = JetBrainsMono,
            fontWeight = FontWeight.Bold,
            fontSize = 12.5.sp,
            color = valueColor,
            maxLines = 1
        )
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            color = auraColors.textMuted
        )
    }
}

@Composable
private fun HeroMetricItem(
    count: Int,
    label: String,
    dotColor: Color,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    val auraColors = LocalAuraColors.current
    Column(
        modifier = modifier
            .heightIn(min = 52.dp)
            .clip(RoundedCornerShape(14.dp))
            .clickable(onClick = onClick)
            .padding(vertical = 7.dp, horizontal = 2.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center
    ) {
        Text(
            text = count.toString(),
            fontFamily = JetBrainsMono,
            fontSize = 17.sp,
            fontWeight = FontWeight.ExtraBold,
            color = if (count > 0) auraColors.textPrimary else auraColors.textSecondary
        )
        Spacer(modifier = Modifier.height(2.dp))
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            if (count > 0) {
                Box(
                    modifier = Modifier
                        .size(4.5.dp)
                        .clip(CircleShape)
                        .background(dotColor)
                )
            }
            Text(
                text = label,
                style = MaterialTheme.typography.labelSmall,
                color = auraColors.textMuted,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}

@Composable
private fun MetricVerticalDivider() {
    val auraColors = LocalAuraColors.current
    Box(
        modifier = Modifier
            .width(0.75.dp)
            .height(26.dp)
            .background(auraColors.borderSubtle)
    )
}

@Composable
private fun ProfileSectionHeader(
    title: String,
    count: Int?,
    actionLabel: String,
    onAction: () -> Unit
) {
    val auraColors = LocalAuraColors.current
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                text = title,
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.ExtraBold,
                color = auraColors.textPrimary
            )
            if (count != null && count > 0) {
                Spacer(modifier = Modifier.width(8.dp))
                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(50))
                        .background(auraColors.surface2)
                        .padding(horizontal = 7.dp, vertical = 2.dp)
                ) {
                    Text(
                        text = count.toString(),
                        fontFamily = JetBrainsMono,
                        fontSize = 10.sp,
                        fontWeight = FontWeight.Bold,
                        color = auraColors.textSecondary
                    )
                }
            }
        }
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier
                .heightIn(min = 48.dp)
                .clip(RoundedCornerShape(50))
                .clickable(onClick = onAction)
                .padding(horizontal = 8.dp, vertical = 6.dp)
        ) {
            Text(
                text = actionLabel,
                style = MaterialTheme.typography.labelMedium,
                fontWeight = FontWeight.Bold,
                color = auraColors.accent
            )
            Icon(
                imageVector = Icons.Default.ChevronRight,
                contentDescription = null,
                tint = auraColors.accent,
                modifier = Modifier.size(16.dp)
            )
        }
    }
}

@Composable
private fun CinemaCollectionCard(
    title: String,
    subtitle: String,
    count: Int,
    previewCover: String?,
    icon: ImageVector,
    accentTint: Color,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    val auraColors = LocalAuraColors.current

    Surface(
        onClick = onClick,
        shape = RoundedCornerShape(20.dp),
        color = auraColors.surface1,
        shadowElevation = if (auraColors.isDark) 0.dp else 2.dp,
        border = BorderStroke(0.85.dp, auraColors.borderSubtle),
        modifier = modifier.heightIn(min = 128.dp)
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .drawBehind {
                    drawCircle(
                        brush = Brush.radialGradient(
                            colors = listOf(accentTint.copy(alpha = if (auraColors.isDark) 0.12f else 0.07f), Color.Transparent),
                            center = Offset(size.width * 0.15f, size.height * 0.15f),
                            radius = size.width * 0.72f
                        ),
                        radius = size.width * 0.72f,
                        center = Offset(size.width * 0.15f, size.height * 0.15f)
                    )
                }
                .padding(14.dp),
            verticalArrangement = Arrangement.SpaceBetween
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Box(
                    modifier = Modifier
                        .size(38.dp)
                        .clip(RoundedCornerShape(11.dp))
                        .background(accentTint.copy(alpha = 0.14f)),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        imageVector = icon,
                        contentDescription = null,
                        tint = accentTint,
                        modifier = Modifier.size(19.dp)
                    )
                }

                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    if (!previewCover.isNullOrBlank()) {
                        Box(
                            modifier = Modifier
                                .size(30.dp)
                                .clip(RoundedCornerShape(8.dp))
                                .border(0.7.dp, auraColors.borderSubtle, RoundedCornerShape(8.dp))
                        ) {
                            DecryptingCoverImage(
                                coverUrl = previewCover,
                                title = title,
                                seedId = title.hashCode(),
                                maxDecodeDimensionPx = 120,
                                modifier = Modifier.fillMaxSize()
                            )
                        }
                    }
                    Text(
                        text = count.toString(),
                        fontFamily = JetBrainsMono,
                        fontSize = 15.sp,
                        fontWeight = FontWeight.ExtraBold,
                        color = if (count > 0) auraColors.textPrimary else auraColors.textMuted
                    )
                }
            }

            Spacer(modifier = Modifier.height(14.dp))

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.Bottom
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = title,
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.ExtraBold,
                        color = auraColors.textPrimary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Text(
                        text = subtitle,
                        style = MaterialTheme.typography.bodySmall,
                        color = auraColors.textMuted,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                Icon(
                    imageVector = Icons.Default.ChevronRight,
                    contentDescription = null,
                    tint = auraColors.textMuted,
                    modifier = Modifier.size(18.dp)
                )
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ProfileCollectionDetailScreen(
    section: String,
    uiState: AuraUiState,
    viewModel: AuraViewModel,
    onBack: () -> Unit
) {
    val auraColors = LocalAuraColors.current
    val title = when (section) {
        "favorites" -> "Favorites"
        "watch_later" -> "Watch Later"
        else -> "Watch History"
    }

    val allKnownCards = remember(
        section,
        uiState.knownVideos,
        uiState.homeCatalog,
        uiState.shortDramas,
        uiState.animeDramas,
        uiState.history,
        uiState.offlineEpisodes
    ) {
        if (section == "favorites" || section == "watch_later") {
            resolveProfileKnownCards(uiState)
        } else {
            emptyList()
        }
    }
    val favoriteCards = remember(uiState.favs, allKnownCards) {
        if (section == "favorites") allKnownCards.filter { uiState.favs.contains(it.id) } else emptyList()
    }
    val watchLaterCards = remember(uiState.watchLater, allKnownCards) {
        if (section == "watch_later") allKnownCards.filter { uiState.watchLater.contains(it.id) } else emptyList()
    }
    val sectionCount = when (section) {
        "favorites" -> favoriteCards.size
        "watch_later" -> watchLaterCards.size
        else -> uiState.history.size
    }

    var confirmClearSection by remember { mutableStateOf<String?>(null) }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(auraColors.background)
            .statusBarsPadding()
            .navigationBarsPadding()
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            IconButton(
                onClick = onBack,
                modifier = Modifier.size(48.dp)
            ) {
                Icon(
                    imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                    contentDescription = "Back",
                    tint = auraColors.textPrimary
                )
            }
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = title,
                    style = MaterialTheme.typography.titleLarge,
                    fontWeight = FontWeight.ExtraBold,
                    color = auraColors.textPrimary
                )
                Text(
                    text = "$sectionCount ${if (sectionCount == 1) "drama" else "dramas"}",
                    fontFamily = JetBrainsMono,
                    fontSize = 11.sp,
                    color = auraColors.textMuted
                )
            }
            when (section) {
                "favorites" -> if (favoriteCards.isNotEmpty()) {
                    TextButton(onClick = { confirmClearSection = "favorites" }) {
                        Text("Clear", color = auraColors.danger, fontWeight = FontWeight.SemiBold)
                    }
                }
                "watch_later" -> if (watchLaterCards.isNotEmpty()) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        TextButton(onClick = { viewModel.downloadAllWatchLater() }) {
                            Text("Download All", color = auraColors.accent, fontWeight = FontWeight.Bold)
                        }
                        TextButton(onClick = { confirmClearSection = "watch_later" }) {
                            Text("Clear", color = auraColors.danger, fontWeight = FontWeight.SemiBold)
                        }
                    }
                }
                else -> if (uiState.history.isNotEmpty()) {
                    TextButton(onClick = { confirmClearSection = "history" }) {
                        Text("Clear", color = auraColors.danger, fontWeight = FontWeight.SemiBold)
                    }
                }
            }
        }

        HorizontalDivider(color = auraColors.borderSubtle, thickness = 0.7.dp)

        val collectionListState = rememberPreservedLazyListState("sub:collection:$section")
        PullToRefreshBox(
            isRefreshing = uiState.isSyncingCloud || uiState.isRefreshingCatalog,
            onRefresh = {
                viewModel.refreshDiscoveryCatalog()
                if (uiState.authMode == AuthMode.GOOGLE) {
                    viewModel.forceCloudSyncNow()
                }
            },
            modifier = Modifier.fillMaxSize()
        ) {
            val favoriteRows = remember(favoriteCards) { favoriteCards.chunked(2) }
            val watchLaterRows = remember(watchLaterCards) { watchLaterCards.chunked(2) }
            LazyColumn(
                state = collectionListState,
                modifier = Modifier.fillMaxSize(),
                contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 12.dp, bottom = 32.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                when (section) {
                    "favorites" -> {
                        if (favoriteCards.isEmpty()) {
                            item {
                                EmptyStateBox(
                                    icon = Icons.Default.StarBorder,
                                    title = "No Favorites Yet",
                                    subtitle = "Star any drama while watching to save it here.",
                                    ctaLabel = "Explore Dramas",
                                    onCtaClick = { viewModel.selectTab(PrimaryTab.CATEGORIES) }
                                )
                            }
                        } else {
                            items(
                                favoriteRows,
                                key = { row -> if (row.size > 1) "${row[0].id}_${row[1].id}" else "${row[0].id}" }
                            ) { rowCards ->
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.spacedBy(12.dp)
                                ) {
                                    rowCards.forEach { card ->
                                        DramaPosterCard(
                                            video = card,
                                            isSaved = true,
                                            onClick = { viewModel.openDramaInFeed(card, favoriteCards) },
                                            onToggleSave = { viewModel.toggleFavorite(card) },
                                            modifier = Modifier.weight(1f)
                                        )
                                    }
                                    if (rowCards.size == 1) Spacer(modifier = Modifier.weight(1f))
                                }
                            }
                        }
                    }
                    "watch_later" -> {
                        if (watchLaterCards.isEmpty()) {
                            item {
                                EmptyStateBox(
                                    icon = Icons.Default.WatchLater,
                                    title = "Watch Later Is Empty",
                                    subtitle = "Add dramas from Playback Options to build your queue.",
                                    ctaLabel = "Explore Dramas",
                                    onCtaClick = { viewModel.selectTab(PrimaryTab.CATEGORIES) }
                                )
                            }
                        } else {
                            items(
                                watchLaterRows,
                                key = { row -> if (row.size > 1) "${row[0].id}_${row[1].id}" else "${row[0].id}" }
                            ) { rowCards ->
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.spacedBy(12.dp)
                                ) {
                                    rowCards.forEach { card ->
                                        DramaPosterCard(
                                            video = card,
                                            isSaved = uiState.favs.contains(card.id),
                                            onClick = { viewModel.openDramaInFeed(card, watchLaterCards) },
                                            onToggleSave = { viewModel.toggleFavorite(card) },
                                            modifier = Modifier.weight(1f)
                                        )
                                    }
                                    if (rowCards.size == 1) Spacer(modifier = Modifier.weight(1f))
                                }
                            }
                        }
                    }
                    else -> {
                        if (uiState.history.isEmpty()) {
                            item {
                                EmptyStateBox(
                                    icon = Icons.Default.History,
                                    title = "No Watch History Yet",
                                    subtitle = "Episodes you watch will appear here for quick resume.",
                                    ctaLabel = "Start Watching",
                                    onCtaClick = { viewModel.selectTab(PrimaryTab.HOME) }
                                )
                            }
                        } else {
                            items(uiState.history, key = { it.id }) { item ->
                                val progress = if (item.dur > 0) {
                                    (item.t.toFloat() / item.dur.toFloat()).coerceIn(0.03f, 1f)
                                } else 0.1f
                                Surface(
                                    onClick = {
                                        val card = uiState.knownVideos[item.id]
                                            ?: uiState.homeCatalog.firstOrNull { it.id == item.id }
                                            ?: VideoCard(
                                                id = item.id,
                                                title = item.title,
                                                cover = item.cover,
                                                tags = item.tags,
                                                episodeCount = item.episodeCount.coerceAtLeast(item.ep),
                                                totalEpisodes = item.episodeCount.coerceAtLeast(item.ep),
                                                isFinished = item.isFinished
                                            )
                                        val feedContext = if (uiState.homeCatalog.any { it.id == card.id }) {
                                            uiState.homeCatalog
                                        } else {
                                            listOf(card) + uiState.homeCatalog
                                        }
                                        viewModel.openDramaInFeed(card, feedContext, item.ep)
                                    },
                                    shape = RoundedCornerShape(18.dp),
                                    color = auraColors.surface1,
                                    border = BorderStroke(0.8.dp, auraColors.borderSubtle),
                                    modifier = Modifier.fillMaxWidth()
                                ) {
                                    Row(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .padding(12.dp),
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        Box(
                                            modifier = Modifier
                                                .width(84.dp)
                                                .height(56.dp)
                                                .clip(RoundedCornerShape(10.dp))
                                        ) {
                                            DecryptingCoverImage(
                                                coverUrl = item.cover,
                                                title = item.title,
                                                seedId = item.id,
                                                maxDecodeDimensionPx = 240,
                                                modifier = Modifier.fillMaxSize()
                                            )
                                            Box(
                                                modifier = Modifier
                                                    .align(Alignment.BottomStart)
                                                    .fillMaxWidth()
                                                    .height(3.dp)
                                                    .background(Color.White.copy(alpha = 0.28f))
                                            ) {
                                                Box(
                                                    modifier = Modifier
                                                        .fillMaxHeight()
                                                        .fillMaxWidth(progress)
                                                        .background(auraColors.accent)
                                                )
                                            }
                                        }
                                        Spacer(modifier = Modifier.width(12.dp))
                                        Column(modifier = Modifier.weight(1f)) {
                                            Text(
                                                text = item.title,
                                                style = MaterialTheme.typography.titleMedium,
                                                fontWeight = FontWeight.Bold,
                                                color = auraColors.textPrimary,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis
                                            )
                                            Spacer(modifier = Modifier.height(2.dp))
                                            Text(
                                                text = "Ep ${item.ep} · ${(progress * 100).toInt()}% watched",
                                                fontFamily = JetBrainsMono,
                                                fontSize = 11.sp,
                                                color = auraColors.textMuted
                                            )
                                        }
                                        Box(
                                            modifier = Modifier
                                                .size(36.dp)
                                                .clip(CircleShape)
                                                .background(auraColors.accentSoft),
                                            contentAlignment = Alignment.Center
                                        ) {
                                            Icon(
                                                imageVector = Icons.Default.PlayArrow,
                                                contentDescription = "Resume",
                                                tint = auraColors.accent,
                                                modifier = Modifier.size(19.dp)
                                            )
                                        }
                                        Spacer(modifier = Modifier.width(2.dp))
                                        IconButton(
                                            onClick = { viewModel.removeWatchHistoryItem(item.id) },
                                            modifier = Modifier
                                                .size(48.dp)
                                                .testTag("remove_history_${item.id}")
                                        ) {
                                            Icon(
                                                imageVector = Icons.Default.Close,
                                                contentDescription = "Remove from watch history",
                                                tint = auraColors.textMuted,
                                                modifier = Modifier.size(18.dp)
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

    confirmClearSection?.let { targetSection ->
        val titleText = when (targetSection) {
            "favorites" -> "Clear Favorites?"
            "watch_later" -> "Clear Watch Later?"
            else -> "Clear Watch History?"
        }
        val bodyText = when (targetSection) {
            "favorites" -> "Remove all ${favoriteCards.size} saved dramas from Favorites?"
            "watch_later" -> "Remove all ${watchLaterCards.size} dramas from Watch Later?"
            else -> "Clear all ${uiState.history.size} dramas from Watch History?"
        }
        AlertDialog(
            onDismissRequest = { confirmClearSection = null },
            title = { Text(titleText) },
            text = { Text(bodyText) },
            confirmButton = {
                Button(
                    colors = ButtonDefaults.buttonColors(containerColor = auraColors.danger),
                    onClick = {
                        when (targetSection) {
                            "favorites" -> viewModel.clearFavorites()
                            "watch_later" -> viewModel.clearWatchLater()
                            else -> viewModel.clearWatchHistory()
                        }
                        confirmClearSection = null
                    }
                ) {
                    Text("Clear", color = Color.White)
                }
            },
            dismissButton = {
                TextButton(onClick = { confirmClearSection = null }) {
                    Text("Cancel")
                }
            }
        )
    }
}
