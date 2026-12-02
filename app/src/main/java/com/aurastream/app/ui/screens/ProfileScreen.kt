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
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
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
import com.aurastream.app.BuildConfig
import com.aurastream.app.R
import com.aurastream.app.data.AuraRepository
import com.aurastream.app.data.AuthMode
import com.aurastream.app.data.DownloadQuality
import com.aurastream.app.data.VideoCard
import com.aurastream.app.ui.AuraUiState
import com.aurastream.app.ui.AuraViewModel
import com.aurastream.app.ui.PrimaryTab
import com.aurastream.app.ui.SubScreen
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
            eps.firstOrNull { t ->
                val l = t.title.trim().lowercase()
                l.isNotEmpty() && l != "short drama" && l != "short dramas" && l != "untitled"
            }?.title,
            first.title
        ).filterNotNull().firstOrNull { t ->
            val l = t.trim().lowercase()
            l.isNotEmpty() && l != "short drama" && l != "short dramas" && l != "untitled"
        } ?: first.title.ifBlank { "Drama #$vid" }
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
    var showLoginDialog by remember { mutableStateOf(false) }
    var isLinkingGoogle by remember { mutableStateOf(false) }

    val lifecycleOwner = androidx.lifecycle.compose.LocalLifecycleOwner.current
    LaunchedEffect(showLoginDialog) {
        onSheetVisibilityChanged(showLoginDialog)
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
            .take(3)
            .map { (vid, eps) ->
                val catalogMatch = uiState.knownVideos[vid]
                    ?: uiState.homeCatalog.firstOrNull { it.id == vid }
                    ?: uiState.shortDramas.firstOrNull { it.id == vid }
                    ?: uiState.animeDramas.firstOrNull { it.id == vid }
                val cover = sequenceOf(
                    eps.firstOrNull { it.cover.isNotBlank() }?.cover,
                    catalogMatch?.cover
                ).filterNotNull().firstOrNull { it.isNotBlank() }.orEmpty()
                val title = catalogMatch?.title?.takeIf { it.isNotBlank() }
                    ?: eps.firstOrNull { it.title.isNotBlank() }?.title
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

    val backgroundBrush = Brush.verticalGradient(
        listOf(auraColors.topGlow, auraColors.background, auraColors.canvas)
    )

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
    LazyColumn(
        state = profileListState,
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 12.dp, bottom = navBottomPadding + 98.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp)
    ) {
        // Editorial Top Bar
        item {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    Image(
                        painter = painterResource(id = R.drawable.aura_logo),
                        contentDescription = "AuraStream Official Logo",
                        modifier = Modifier
                            .size(36.dp)
                            .clip(RoundedCornerShape(10.dp))
                            .border(0.75.dp, auraColors.borderSubtle, RoundedCornerShape(10.dp))
                    )
                    Column {
                        Text(
                            text = "Profile",
                            style = MaterialTheme.typography.headlineMedium,
                            fontWeight = FontWeight.ExtraBold,
                            color = auraColors.textPrimary
                        )
                        Text(
                            text = "Account & Personal Library",
                            style = MaterialTheme.typography.bodySmall,
                            color = auraColors.textMuted
                        )
                    }
                }

                Surface(
                    onClick = { viewModel.pushSubScreen(SubScreen.Settings) },
                    shape = CircleShape,
                    color = auraColors.surface1,
                    shadowElevation = if (auraColors.isDark) 0.dp else 1.dp,
                    modifier = Modifier
                        .size(48.dp)
                        .border(0.85.dp, auraColors.borderSubtle, CircleShape)
                        .testTag("open_settings_button")
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        Icon(
                            imageVector = Icons.Default.Settings,
                            contentDescription = "Settings",
                            tint = auraColors.textPrimary,
                            modifier = Modifier.size(21.dp)
                        )
                    }
                }
            }
        }

        // Executive Identity, Metrics & Cloud Sync Card
        item {
            val profile = uiState.userProfile
            val displayName = profile?.nickname?.ifBlank { null } ?: when (uiState.authMode) {
                AuthMode.GOOGLE -> "AuraStream Viewer"
                AuthMode.EMAIL -> "Email Member"
                AuthMode.GUEST -> "Guest Viewer"
            }
            val avatarGradient = when (uiState.authMode) {
                AuthMode.GOOGLE -> listOf(auraColors.accent, Color(0xFF1D4ED8))
                AuthMode.EMAIL -> listOf(Color(0xFF1F9D6B), Color(0xFF146C4B))
                AuthMode.GUEST -> if (auraColors.isDark) {
                    listOf(Color(0xFF334155), Color(0xFF1E293B))
                } else {
                    listOf(Color(0xFF1E293B), Color(0xFF334155))
                }
            }
            val statusColor = when (uiState.authMode) {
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
                        deltaSec < 60L -> " · Synced just now"
                        deltaSec < 3600L -> " · Synced ${deltaSec / 60L}m ago"
                        else -> " · Synced ${deltaSec / 3600L}h ago"
                    }
                }
            }
            val subtitleText = customBio ?: when (uiState.authMode) {
                AuthMode.GOOGLE -> uiState.accountEmail?.ifBlank { null } ?: "Signed in with Google$syncRecency"
                AuthMode.EMAIL -> uiState.accountEmail?.ifBlank { null } ?: "Local email profile"
                AuthMode.GUEST -> "Local session · Tap to customize profile"
            }

            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Surface(
                    onClick = { showLoginDialog = true },
                    shape = RoundedCornerShape(22.dp),
                    color = auraColors.surface1,
                    shadowElevation = if (auraColors.isDark) 0.dp else 2.5.dp,
                    border = BorderStroke(1.dp, auraColors.borderSubtle),
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("open_login_button")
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
                        Box(modifier = Modifier.size(54.dp)) {
                            Box(
                                modifier = Modifier
                                    .size(52.dp)
                                    .clip(CircleShape)
                                    .background(Brush.linearGradient(avatarGradient))
                                    .border(1.2.dp, Color.White.copy(alpha = 0.22f), CircleShape),
                                contentAlignment = Alignment.Center
                            ) {
                                if (uiState.authMode == AuthMode.GUEST) {
                                    Icon(
                                        imageVector = Icons.Default.PersonOutline,
                                        contentDescription = "Guest avatar",
                                        tint = Color.White,
                                        modifier = Modifier.size(25.dp)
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
                                    .size(15.dp)
                                    .clip(CircleShape)
                                    .background(auraColors.surface1)
                                    .padding(2.5.dp)
                            ) {
                                Box(
                                    modifier = Modifier
                                        .fillMaxSize()
                                        .clip(CircleShape)
                                        .background(statusColor)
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
                                    style = MaterialTheme.typography.titleMedium,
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
                                        .border(
                                            0.6.dp,
                                            if (uiState.authMode == AuthMode.GOOGLE) auraColors.accent.copy(alpha = 0.35f)
                                            else auraColors.borderSubtle,
                                            RoundedCornerShape(6.dp)
                                        )
                                        .padding(horizontal = 7.dp, vertical = 2.dp)
                                ) {
                                    Text(
                                        text = uiState.authMode.label.uppercase(),
                                        fontFamily = JetBrainsMono,
                                        fontSize = 9.5.sp,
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

                        Spacer(modifier = Modifier.width(10.dp))

                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(4.dp),
                            modifier = Modifier
                                .clip(RoundedCornerShape(50))
                                .background(auraColors.surface2)
                                .border(0.75.dp, auraColors.borderSubtle, RoundedCornerShape(50))
                                .padding(horizontal = 11.dp, vertical = 6.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Default.Edit,
                                contentDescription = null,
                                tint = auraColors.textSecondary,
                                modifier = Modifier.size(12.dp)
                            )
                            Text(
                                text = "Edit",
                                style = MaterialTheme.typography.labelMedium,
                                fontWeight = FontWeight.SemiBold,
                                color = auraColors.textPrimary
                            )
                        }
                    }

                    Spacer(modifier = Modifier.height(14.dp))

                    // Contained 4-Column Precision Metrics Bar
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(14.dp))
                            .background(auraColors.surface2.copy(alpha = if (auraColors.isDark) 0.55f else 0.72f))
                            .border(0.7.dp, auraColors.borderSubtle, RoundedCornerShape(14.dp))
                            .padding(vertical = 8.dp, horizontal = 4.dp),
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
                            label = "Watch Later",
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

                // In-App One-Tap APK Update Banner (only displayed when a newer GitHub Release exists)
                val updateState = uiState.appUpdateState
                val availableUpdate = updateState.availableUpdate
                if (availableUpdate != null && (!updateState.dismissedBanner || updateState.isDownloading)) {
                    val isReadyToInstall = !updateState.downloadedApkPath.isNullOrBlank() && !updateState.isDownloading
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(18.dp))
                            .background(auraColors.surface1)
                            .border(1.dp, auraColors.accent.copy(alpha = 0.35f), RoundedCornerShape(18.dp))
                            .padding(14.dp)
                            .testTag("profile_update_banner"),
                        verticalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(36.dp)
                                    .clip(RoundedCornerShape(10.dp))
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
                                    text = "Update Available · v${availableUpdate.versionName}",
                                    style = MaterialTheme.typography.titleSmall,
                                    fontWeight = FontWeight.Bold,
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
                                    updateState.needsInstallPermission -> "Permission enabled? Tap Install Update to finish"
                                    isReadyToInstall -> "APK verified and ready to install"
                                    availableUpdate.sizeBytes > 0L -> "${formatBytes(availableUpdate.sizeBytes)} · Tap to install latest release"
                                    else -> "New version ready for one-tap install"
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
                        }

                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            if (updateState.isDownloading) {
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

                // Sleek Single-Row Cloud Sync Bar (subtle surface card instead of a bulky multi-line banner)
                if (uiState.authMode == AuthMode.GOOGLE) {
                    Surface(
                        shape = RoundedCornerShape(18.dp),
                        color = auraColors.surface1,
                        shadowElevation = if (auraColors.isDark) 0.dp else 2.dp,
                        border = BorderStroke(1.dp, auraColors.borderSubtle),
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
                                .size(34.dp)
                                .clip(RoundedCornerShape(10.dp))
                                .background(auraColors.accentSoft),
                            contentAlignment = Alignment.Center
                        ) {
                            Icon(
                                imageVector = Icons.Default.CloudDone,
                                contentDescription = "Firebase Cloud Sync",
                                tint = auraColors.accent,
                                modifier = Modifier.size(18.dp)
                            )
                        }
                        Spacer(modifier = Modifier.width(12.dp))
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = when {
                                    uiState.isSyncingCloud -> "Syncing to Cloud..."
                                    uiState.cloudSyncError != null -> "Cloud Sync Attention"
                                    uiState.cloudSynced -> "Google Cloud Sync Active$syncRecency"
                                    else -> "Connecting Cloud Sync..."
                                },
                                style = MaterialTheme.typography.titleSmall,
                                fontWeight = FontWeight.Bold,
                                color = auraColors.textPrimary,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            Text(
                                text = uiState.cloudSyncError
                                    ?: "$favoriteCount favorites · $watchLaterCount later · $watchedCount history backed up",
                                style = MaterialTheme.typography.bodySmall,
                                color = if (uiState.cloudSyncError != null) auraColors.warning else auraColors.textMuted,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                        Spacer(modifier = Modifier.width(8.dp))
                        Box(
                            modifier = Modifier
                                .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                                .clip(RoundedCornerShape(50))
                                .clickable(enabled = !uiState.isSyncingCloud) {
                                    viewModel.forceCloudSyncNow()
                                }
                                .testTag("profile_sync_now_button"),
                            contentAlignment = Alignment.Center
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(5.dp),
                                modifier = Modifier
                                    .clip(RoundedCornerShape(50))
                                    .background(auraColors.accentSoft)
                                    .border(0.75.dp, auraColors.accent.copy(alpha = 0.35f), RoundedCornerShape(50))
                                    .padding(horizontal = 11.dp, vertical = 6.dp)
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
                                        contentDescription = "Sync Now",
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
                    }
                } else {
                    Surface(
                        onClick = {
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
                        },
                        shape = RoundedCornerShape(18.dp),
                        color = auraColors.surface1,
                        shadowElevation = if (auraColors.isDark) 0.dp else 2.dp,
                        border = BorderStroke(1.dp, auraColors.borderSubtle),
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("upgrade_google_sync_banner")
                    ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 14.dp, vertical = 12.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Box(
                            modifier = Modifier
                                .size(34.dp)
                                .clip(RoundedCornerShape(10.dp))
                                .background(auraColors.accentSoft)
                                .border(0.6.dp, auraColors.accent.copy(alpha = 0.28f), RoundedCornerShape(10.dp)),
                            contentAlignment = Alignment.Center
                        ) {
                            if (isLinkingGoogle) {
                                CircularProgressIndicator(
                                    color = auraColors.accent,
                                    strokeWidth = 2.dp,
                                    modifier = Modifier.size(15.dp)
                                )
                            } else {
                                Icon(
                                    imageVector = Icons.Default.CloudDone,
                                    contentDescription = "Connect Google Cloud Sync",
                                    tint = auraColors.accent,
                                    modifier = Modifier.size(18.dp)
                                )
                            }
                        }
                        Spacer(modifier = Modifier.width(12.dp))
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = "Google Cloud Sync",
                                style = MaterialTheme.typography.titleSmall,
                                fontWeight = FontWeight.Bold,
                                color = auraColors.textPrimary
                            )
                            Text(
                                text = "Back up favorites & watch history across devices",
                                style = MaterialTheme.typography.bodySmall,
                                color = auraColors.textMuted,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                        Spacer(modifier = Modifier.width(8.dp))
                        Box(
                            modifier = Modifier
                                .clip(RoundedCornerShape(50))
                                .background(auraColors.accent)
                                .padding(horizontal = 12.dp, vertical = 5.dp)
                        ) {
                            Text(
                                text = if (isLinkingGoogle) "Linking..." else "Connect",
                                style = MaterialTheme.typography.labelMedium,
                                fontWeight = FontWeight.Bold,
                                color = Color.White
                            )
                        }
                    }
                    }
                }
            }
        }

        // Continue Watching / History Rail with Cinema Progress Overlay
        item {
            Column {
                ProfileSectionHeader(
                    icon = Icons.Default.History,
                    title = "Continue Watching",
                    count = watchedCount,
                    actionLabel = "View all",
                    onAction = { viewModel.pushSubScreen(SubScreen.ProfileCollection("history")) }
                )

                Spacer(modifier = Modifier.height(10.dp))

                if (uiState.history.isEmpty()) {
                    Surface(
                        onClick = { viewModel.selectTab(PrimaryTab.HOME) },
                        shape = RoundedCornerShape(18.dp),
                        color = auraColors.surface1,
                        shadowElevation = if (auraColors.isDark) 0.dp else 2.dp,
                        border = BorderStroke(1.dp, auraColors.borderSubtle),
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
                                .size(38.dp)
                                .clip(RoundedCornerShape(11.dp))
                                .background(auraColors.accentSoft),
                            contentAlignment = Alignment.Center
                        ) {
                            Icon(
                                imageVector = Icons.Default.PlayArrow,
                                contentDescription = null,
                                tint = auraColors.accent,
                                modifier = Modifier.size(20.dp)
                            )
                        }
                        Spacer(modifier = Modifier.width(12.dp))
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = "No recent watch history",
                                style = MaterialTheme.typography.titleSmall,
                                fontWeight = FontWeight.Bold,
                                color = auraColors.textPrimary
                            )
                            Text(
                                text = "Episodes you watch save automatically for instant resume.",
                                style = MaterialTheme.typography.bodySmall,
                                color = auraColors.textMuted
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
                    LazyRow(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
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
                                modifier = Modifier.width(164.dp)
                            ) {
                            Column(
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Box(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .aspectRatio(1.52f)
                                ) {
                                    DecryptingCoverImage(
                                        coverUrl = item.cover,
                                        title = item.title,
                                        seedId = item.id,
                                        modifier = Modifier.fillMaxSize()
                                    )
                                    Box(
                                        modifier = Modifier
                                            .align(Alignment.BottomCenter)
                                            .fillMaxWidth()
                                            .height(52.dp)
                                            .background(
                                                Brush.verticalGradient(
                                                    listOf(Color.Transparent, Color.Black.copy(alpha = 0.76f))
                                                )
                                            )
                                    )
                                    Box(
                                        modifier = Modifier
                                            .align(Alignment.TopStart)
                                            .padding(8.dp)
                                            .clip(RoundedCornerShape(6.dp))
                                            .background(Color(0xCC090D16))
                                            .border(0.5.dp, Color.White.copy(alpha = 0.22f), RoundedCornerShape(6.dp))
                                            .padding(horizontal = 7.dp, vertical = 2.dp)
                                    ) {
                                        Text(
                                            text = "EP ${item.ep}",
                                            fontFamily = JetBrainsMono,
                                            fontSize = 9.5.sp,
                                            fontWeight = FontWeight.Bold,
                                            color = Color.White
                                        )
                                    }
                                    Row(
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                                        modifier = Modifier
                                            .align(Alignment.BottomEnd)
                                            .padding(end = 8.dp, bottom = 9.dp)
                                            .clip(RoundedCornerShape(50))
                                            .background(Color(0xB8090D16))
                                            .border(0.5.dp, Color.White.copy(alpha = 0.20f), RoundedCornerShape(50))
                                            .padding(start = 6.dp, end = 7.dp, top = 2.dp, bottom = 2.dp)
                                    ) {
                                        Icon(
                                            imageVector = Icons.Default.PlayArrow,
                                            contentDescription = "Resume",
                                            tint = Color.White,
                                            modifier = Modifier.size(11.dp)
                                        )
                                        Text(
                                            text = "$progressPct%",
                                            fontFamily = JetBrainsMono,
                                            fontSize = 9.sp,
                                            fontWeight = FontWeight.Bold,
                                            color = Color.White
                                        )
                                    }
                                    // Real playback progress track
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
                                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 9.dp)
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
                                        text = "Resume Ep ${item.ep} · ${item.episodeCount.coerceAtLeast(item.ep)} eps",
                                        style = MaterialTheme.typography.labelSmall,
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

        // Unified My Library Section (Executive Download Folder Card + Substantial Bento Collection Cards)
        item {
            val activeFirst = activeList.firstOrNull()
            val totalSpeed = activeList.sumOf { if (it.paused) 0L else it.speedBytesPerSec }
            val activePercent = if (activeList.isNotEmpty()) {
                (activeList.sumOf { it.progressPercent } / activeList.size).coerceIn(0, 100)
            } else 0
            val cardHeaderBrush = if (auraColors.isDark) {
                Brush.linearGradient(
                    listOf(
                        auraColors.accent.copy(alpha = if (activeFirst != null) 0.18f else 0.11f),
                        auraColors.surface1,
                        auraColors.surface1
                    )
                )
            } else {
                Brush.linearGradient(
                    listOf(
                        auraColors.accentSoft.copy(alpha = if (activeFirst != null) 0.90f else 0.65f),
                        auraColors.surface1,
                        auraColors.surface1
                    )
                )
            }

            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                ProfileSectionHeader(
                    icon = Icons.Default.Bookmarks,
                    title = "My Library",
                    count = null,
                    actionLabel = "Manage",
                    onAction = { viewModel.pushSubScreen(SubScreen.Downloads(0)) }
                )

                // Flagship Download Folder & Offline Storage Card
                Surface(
                    onClick = {
                        viewModel.pushSubScreen(
                            SubScreen.Downloads(if (activeFirst != null && downloadsCount == 0) 1 else 0)
                        )
                    },
                    shape = RoundedCornerShape(22.dp),
                    color = auraColors.surface1,
                    shadowElevation = if (auraColors.isDark) 0.dp else 4.dp,
                    border = BorderStroke(
                        width = 1.1.dp,
                        color = when {
                            activeFirst != null -> auraColors.accent.copy(alpha = 0.60f)
                            downloadsCount > 0 -> auraColors.accent.copy(alpha = 0.32f)
                            else -> auraColors.borderSubtle
                        }
                    ),
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 212.dp)
                        .testTag("profile_downloads_card")
                ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(cardHeaderBrush)
                        .padding(20.dp),
                    verticalArrangement = Arrangement.spacedBy(16.dp)
                ) {
                    // Header Row with Prominent 54dp Icon Badge & Live/Storage Status Pill
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Box(
                            modifier = Modifier
                                .size(54.dp)
                                .clip(RoundedCornerShape(16.dp))
                                .background(
                                    Brush.linearGradient(
                                        listOf(
                                            auraColors.accent.copy(alpha = 0.22f),
                                            auraColors.accentSoft
                                        )
                                    )
                                )
                                .border(0.9.dp, auraColors.accent.copy(alpha = 0.36f), RoundedCornerShape(16.dp)),
                            contentAlignment = Alignment.Center
                        ) {
                            Icon(
                                imageVector = if (activeFirst != null && !uiState.isDownloadQueuePaused) {
                                    Icons.Default.Downloading
                                } else {
                                    Icons.Default.FolderCopy
                                },
                                contentDescription = "Download Folder",
                                tint = auraColors.accent,
                                modifier = Modifier.size(26.dp)
                            )
                        }
                        Spacer(modifier = Modifier.width(14.dp))
                        Column(modifier = Modifier.weight(1f)) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                Text(
                                    text = "Download Folder",
                                    style = MaterialTheme.typography.titleMedium,
                                    fontWeight = FontWeight.ExtraBold,
                                    color = auraColors.textPrimary
                                )
                                val badgeText = when {
                                    activeFirst != null && !uiState.isDownloadQueuePaused -> "$activePercent%"
                                    totalOfflineBytes > 0L -> formatBytes(totalOfflineBytes)
                                    else -> "OFFLINE"
                                }
                                Box(
                                    modifier = Modifier
                                        .clip(RoundedCornerShape(50))
                                        .background(
                                            if (activeFirst != null || totalOfflineBytes > 0L) auraColors.accentSoft
                                            else auraColors.surface2
                                        )
                                        .border(
                                            0.65.dp,
                                            if (activeFirst != null || totalOfflineBytes > 0L) {
                                                auraColors.accent.copy(alpha = 0.35f)
                                            } else {
                                                auraColors.borderSubtle
                                            },
                                            RoundedCornerShape(50)
                                        )
                                        .padding(horizontal = 8.dp, vertical = 2.dp)
                                ) {
                                    Text(
                                        text = badgeText,
                                        fontFamily = JetBrainsMono,
                                        fontSize = 10.sp,
                                        fontWeight = FontWeight.Bold,
                                        color = if (activeFirst != null || totalOfflineBytes > 0L) {
                                            auraColors.accent
                                        } else {
                                            auraColors.textSecondary
                                        }
                                    )
                                }
                            }
                            Spacer(modifier = Modifier.height(3.dp))
                            Text(
                                text = when {
                                    activeFirst != null && uiState.isDownloadQueuePaused ->
                                        "Queue paused · ${activeList.size} pending episodes"
                                    activeFirst != null ->
                                        "Downloading ${activeList.size} · ${formatBytes(totalSpeed)}/s"
                                    downloadsCount > 0 ->
                                        "Ready offline anytime without mobile data"
                                    else ->
                                        "Save series & batch episodes for offline playback"
                                },
                                style = MaterialTheme.typography.bodySmall,
                                color = if (activeFirst != null) auraColors.accent else auraColors.textSecondary,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                        Spacer(modifier = Modifier.width(8.dp))
                        Box(
                            modifier = Modifier
                                .size(34.dp)
                                .clip(CircleShape)
                                .background(auraColors.surface2)
                                .border(0.7.dp, auraColors.borderSubtle, CircleShape),
                            contentAlignment = Alignment.Center
                        ) {
                            Icon(
                                imageVector = Icons.Default.ChevronRight,
                                contentDescription = "Open Download Folder",
                                tint = auraColors.textPrimary,
                                modifier = Modifier.size(18.dp)
                            )
                        }
                    }

                    // 3-Column Offline Metrics Dock
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(14.dp))
                            .background(auraColors.surface2.copy(alpha = if (auraColors.isDark) 0.58f else 0.78f))
                            .border(0.75.dp, auraColors.borderSubtle, RoundedCornerShape(14.dp))
                            .padding(vertical = 10.dp, horizontal = 8.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        DownloadFolderMetricCell(
                            value = downloadedSeriesCount.toString(),
                            label = "Series",
                            valueColor = auraColors.textPrimary,
                            modifier = Modifier.weight(1f)
                        )
                        MetricVerticalDivider()
                        DownloadFolderMetricCell(
                            value = downloadsCount.toString(),
                            label = "Episodes",
                            valueColor = if (downloadsCount > 0) auraColors.accent else auraColors.textPrimary,
                            modifier = Modifier.weight(1f)
                        )
                        MetricVerticalDivider()
                        DownloadFolderMetricCell(
                            value = when {
                                activeList.isNotEmpty() -> "${activeList.size} active"
                                freeDeviceBytes > 0L -> formatBytes(freeDeviceBytes)
                                else -> "--"
                            },
                            label = if (activeList.isNotEmpty()) "Queue" else "Device Free",
                            valueColor = if (activeList.isNotEmpty()) auraColors.accent else auraColors.success,
                            modifier = Modifier.weight(1f)
                        )
                    }

                    // Active Download Progress OR Real StatFs Device Storage Breakdown
                    if (activeFirst != null) {
                        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            LinearProgressIndicator(
                                progress = { (activePercent / 100f).coerceIn(0f, 1f) },
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(6.dp)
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
                                    text = activeFirst.title.ifBlank { "Downloading Episode ${activeFirst.epNum}" },
                                    style = MaterialTheme.typography.labelSmall,
                                    fontWeight = FontWeight.SemiBold,
                                    color = auraColors.textSecondary,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.weight(1f)
                                )
                                Spacer(modifier = Modifier.width(8.dp))
                                Text(
                                    text = "Ep ${activeFirst.epNum} · $activePercent%",
                                    fontFamily = JetBrainsMono,
                                    fontSize = 10.sp,
                                    fontWeight = FontWeight.Bold,
                                    color = auraColors.accent
                                )
                            }
                        }
                    } else if (deviceStorage != null) {
                        val offlineFrac = (totalOfflineBytes.toFloat() / totalDeviceBytes.toFloat()).coerceIn(0.02f, 0.70f)
                        val freeFrac = (freeDeviceBytes.toFloat() / totalDeviceBytes.toFloat()).coerceIn(0.05f, 0.90f)
                        val systemFrac = (1f - offlineFrac - freeFrac).coerceAtLeast(0.05f)
                        Column(verticalArrangement = Arrangement.spacedBy(7.dp)) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(6.dp)
                                    .clip(RoundedCornerShape(50))
                                    .background(auraColors.surface2),
                                horizontalArrangement = Arrangement.spacedBy(2.dp)
                            ) {
                                Box(
                                    modifier = Modifier
                                        .weight(offlineFrac)
                                        .fillMaxHeight()
                                        .background(auraColors.accent)
                                )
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
                                        "Offline: ${formatBytes(totalOfflineBytes)}"
                                    } else {
                                        "~$capacityHevc HEVC eps fit free space"
                                    },
                                    fontFamily = JetBrainsMono,
                                    fontSize = 10.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    color = auraColors.textSecondary,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.weight(1f, fill = false)
                                )
                                Spacer(modifier = Modifier.width(8.dp))
                                Text(
                                    text = "${formatBytes(freeDeviceBytes)} / ${formatBytes(totalDeviceBytes)} free",
                                    fontFamily = JetBrainsMono,
                                    fontSize = 10.sp,
                                    color = auraColors.textMuted
                                )
                            }
                        }
                    }

                    // Downloaded Series Cover Strip + Executive Action Footer
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        if (downloadedSeriesPreviews.isNotEmpty()) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                                modifier = Modifier.weight(1f)
                            ) {
                                downloadedSeriesPreviews.forEach { (vid, title, cover) ->
                                    Box(
                                        modifier = Modifier
                                            .width(34.dp)
                                            .height(44.dp)
                                            .clip(RoundedCornerShape(8.dp))
                                            .background(auraColors.surface2)
                                            .border(0.8.dp, auraColors.borderSubtle, RoundedCornerShape(8.dp))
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
                                if (downloadedSeriesCount > downloadedSeriesPreviews.size) {
                                    Box(
                                        modifier = Modifier
                                            .height(44.dp)
                                            .clip(RoundedCornerShape(8.dp))
                                            .background(auraColors.surface2)
                                            .border(0.7.dp, auraColors.borderSubtle, RoundedCornerShape(8.dp))
                                            .padding(horizontal = 9.dp),
                                        contentAlignment = Alignment.Center
                                    ) {
                                        Text(
                                            text = "+${downloadedSeriesCount - downloadedSeriesPreviews.size}",
                                            fontFamily = JetBrainsMono,
                                            fontSize = 11.sp,
                                            fontWeight = FontWeight.Bold,
                                            color = auraColors.textSecondary
                                        )
                                    }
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
                                .background(auraColors.accentSoft)
                                .border(0.75.dp, auraColors.accent.copy(alpha = 0.35f), RoundedCornerShape(50))
                                .padding(horizontal = 13.dp, vertical = 7.dp)
                        ) {
                            Text(
                                text = when {
                                    activeFirst != null && downloadsCount == 0 -> "View Queue"
                                    downloadsCount > 0 -> "Open Folder"
                                    else -> "Open Vault"
                                },
                                style = MaterialTheme.typography.labelMedium,
                                fontWeight = FontWeight.Bold,
                                color = auraColors.accent
                            )
                            Icon(
                                imageVector = Icons.AutoMirrored.Filled.ArrowForward,
                                contentDescription = null,
                                tint = auraColors.accent,
                                modifier = Modifier.size(13.dp)
                            )
                        }
                    }
                }
                }

                // Side-by-Side Substantial Bento Cards for Favorites & Watch Later
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    CinemaCollectionCard(
                        title = "Favorites",
                        subtitle = if (favoriteCount > 0) "$favoriteCount saved dramas" else "Starred dramas",
                        count = favoriteCount,
                        previewCover = favPreviewCover,
                        icon = Icons.Default.Star,
                        accentTint = Color(0xFFD97706),
                        onClick = { viewModel.pushSubScreen(SubScreen.ProfileCollection("favorites")) },
                        modifier = Modifier.weight(1f)
                    )
                    CinemaCollectionCard(
                        title = "Watch Later",
                        subtitle = if (watchLaterCount > 0) "$watchLaterCount queued dramas" else "Saved queue",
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

        // Following Creators Rail (shown when user follows at least one creator)
        if (uiState.follows.isNotEmpty()) {
            item {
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
                        icon = Icons.Default.People,
                        title = "Following Creators",
                        count = followedCreators.size,
                        actionLabel = "Community",
                        onAction = { viewModel.pushSubScreen(SubScreen.CommunityPosts) }
                    )
                    Spacer(modifier = Modifier.height(10.dp))
                    LazyRow(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        items(followedCreators, key = { it.id }) { creator ->
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                modifier = Modifier
                                    .clip(RoundedCornerShape(16.dp))
                                    .background(auraColors.surface1)
                                    .border(0.8.dp, auraColors.borderSubtle, RoundedCornerShape(16.dp))
                                    .clickable {
                                        viewModel.pushSubScreen(SubScreen.CreatorProfile(creator))
                                    }
                                    .padding(horizontal = 12.dp, vertical = 10.dp)
                                    .testTag("profile_followed_creator_${creator.id}")
                            ) {
                                Box(
                                    modifier = Modifier
                                        .size(36.dp)
                                        .clip(CircleShape)
                                        .background(auraColors.accentSoft),
                                    contentAlignment = Alignment.Center
                                ) {
                                    Text(
                                        text = creator.name.take(2).uppercase(),
                                        fontFamily = JetBrainsMono,
                                        fontWeight = FontWeight.Bold,
                                        fontSize = 12.sp,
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

        // Mandatory AAA Footer Branding (balanced 2-line layout above bottom dock)
        item {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = 8.dp, bottom = 4.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(2.dp)
            ) {
                Text(
                    text = "AuraStream v${BuildConfig.VERSION_NAME}",
                    style = MaterialTheme.typography.labelMedium,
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

    // Unified Account Management Dialog (Google Cloud, Email Account, Guest Mode)
    if (showLoginDialog) {
        val currentName = uiState.userProfile?.nickname.orEmpty()
        val initialBioText = uiState.userProfile?.desc?.trim()
            ?.takeIf { !it.equals(uiState.accountEmail.orEmpty().trim(), ignoreCase = true) }
            .orEmpty()
        var nickname by remember(showLoginDialog) { mutableStateOf(currentName) }
        var bioText by remember(showLoginDialog) { mutableStateOf(initialBioText) }
        var isSigningOut by remember { mutableStateOf(false) }

        val dialogDisplayName = nickname.trim().ifBlank {
            currentName.ifBlank { uiState.authMode.label }
        }
        val dialogAvatarGradient = when (uiState.authMode) {
            AuthMode.GOOGLE -> listOf(auraColors.accent, Color(0xFF3E6FE0))
            AuthMode.EMAIL -> listOf(Color(0xFF1F9D6B), Color(0xFF146C4B))
            AuthMode.GUEST -> listOf(Color(0xFF4B556B), Color(0xFF2F3646))
        }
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
                    "Firebase Firestore synced ($ago)"
                }
                uiState.cloudSynced -> "Favorites, Watch Later, History & Settings synced to Firebase"
                else -> "Connecting to Firebase Firestore cloud sync..."
            }
            AuthMode.EMAIL -> "Saved locally on device. Connect Google anytime for multi-device cloud backup."
            AuthMode.GUEST -> "Guest data stays on this device. Connect Google for cloud sync anytime."
        }

        AlertDialog(
            onDismissRequest = { if (!isSigningOut && !isLinkingGoogle) showLoginDialog = false },
            title = {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    Box(
                        modifier = Modifier
                            .size(44.dp)
                            .clip(CircleShape)
                            .background(Brush.linearGradient(dialogAvatarGradient)),
                        contentAlignment = Alignment.Center
                    ) {
                        if (uiState.authMode == AuthMode.GUEST) {
                            Icon(
                                imageVector = Icons.Default.PersonOutline,
                                contentDescription = null,
                                tint = Color.White,
                                modifier = Modifier.size(22.dp)
                            )
                        } else {
                            Text(
                                text = dialogDisplayName.take(1).uppercase(),
                                style = MaterialTheme.typography.titleMedium,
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
                            fontWeight = FontWeight.Bold
                        )
                        Text(
                            text = when (uiState.authMode) {
                                AuthMode.GOOGLE -> uiState.accountEmail?.ifBlank { null } ?: "Signed in with Google"
                                AuthMode.EMAIL -> uiState.accountEmail?.ifBlank { null } ?: "Local Email Account"
                                AuthMode.GUEST -> "Offline & Local Vault"
                            },
                            style = MaterialTheme.typography.labelMedium,
                            color = auraColors.accent,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
            },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    // Compact Account & Library Snapshot Strip
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(14.dp))
                            .background(auraColors.surface2)
                            .border(0.75.dp, auraColors.borderSubtle, RoundedCornerShape(14.dp))
                            .padding(horizontal = 10.dp, vertical = 8.dp),
                        horizontalArrangement = Arrangement.SpaceEvenly
                    ) {
                        Column(horizontalAlignment = Alignment.CenterHorizontally) {
                            Text(
                                text = watchedCount.toString(),
                                fontFamily = JetBrainsMono,
                                fontWeight = FontWeight.Bold,
                                fontSize = 13.sp,
                                color = auraColors.textPrimary
                            )
                            Text("Watched", style = MaterialTheme.typography.labelSmall, color = auraColors.textMuted)
                        }
                        Column(horizontalAlignment = Alignment.CenterHorizontally) {
                            Text(
                                text = favoriteCount.toString(),
                                fontFamily = JetBrainsMono,
                                fontWeight = FontWeight.Bold,
                                fontSize = 13.sp,
                                color = Color(0xFFF5A623)
                            )
                            Text("Favs", style = MaterialTheme.typography.labelSmall, color = auraColors.textMuted)
                        }
                        Column(horizontalAlignment = Alignment.CenterHorizontally) {
                            Text(
                                text = watchLaterCount.toString(),
                                fontFamily = JetBrainsMono,
                                fontWeight = FontWeight.Bold,
                                fontSize = 13.sp,
                                color = auraColors.accent
                            )
                            Text("Later", style = MaterialTheme.typography.labelSmall, color = auraColors.textMuted)
                        }
                        Column(horizontalAlignment = Alignment.CenterHorizontally) {
                            Text(
                                text = if (totalOfflineBytes > 0L) "${downloadsCount} (${formatBytes(totalOfflineBytes)})" else downloadsCount.toString(),
                                fontFamily = JetBrainsMono,
                                fontWeight = FontWeight.Bold,
                                fontSize = 12.sp,
                                color = auraColors.success
                            )
                            Text("Offline", style = MaterialTheme.typography.labelSmall, color = auraColors.textMuted)
                        }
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
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("login_bio_input")
                    )

                    if (uiState.authMode == AuthMode.GOOGLE) {
                        OutlinedButton(
                            enabled = !isSigningOut && !uiState.isSyncingCloud,
                            onClick = { viewModel.forceCloudSyncNow() },
                            shape = RoundedCornerShape(12.dp),
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("dialog_sync_now_button")
                        ) {
                            Icon(
                                imageVector = Icons.Default.Sync,
                                contentDescription = null,
                                modifier = Modifier.size(17.dp)
                            )
                            Spacer(modifier = Modifier.width(8.dp))
                            Text(if (uiState.isSyncingCloud) "Syncing to Firebase..." else "Sync Library to Firebase Now")
                        }
                    } else {
                        OutlinedButton(
                            enabled = !isSigningOut && !isLinkingGoogle,
                            onClick = {
                                isLinkingGoogle = true
                                scope.launch {
                                    val err = performInteractiveGoogleSignIn(context)
                                    isLinkingGoogle = false
                                    if (!err.isNullOrBlank()) {
                                        viewModel.showToast(err)
                                    } else if (com.google.firebase.auth.FirebaseAuth.getInstance().currentUser != null) {
                                        showLoginDialog = false
                                    }
                                }
                            },
                            shape = RoundedCornerShape(12.dp),
                            modifier = Modifier
                                .fillMaxWidth()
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
                }
            },
            confirmButton = {
                Button(
                    enabled = !isSigningOut && !isLinkingGoogle,
                    onClick = {
                        viewModel.updateUserProfile(nickname, bioText)
                        showLoginDialog = false
                    },
                    modifier = Modifier.testTag("confirm_login_button")
                ) {
                    Text("Save")
                }
            },
            dismissButton = {
                TextButton(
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
                            showLoginDialog = false
                        }
                    },
                    modifier = Modifier.testTag("sign_out_button")
                ) {
                    Text(
                        text = if (isSigningOut) {
                            "Signing Out..."
                        } else if (uiState.authMode == AuthMode.GUEST) {
                            "Switch Account"
                        } else {
                            "Sign Out"
                        },
                        color = auraColors.danger
                    )
                }
            }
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
            .heightIn(min = 48.dp)
            .clip(RoundedCornerShape(10.dp))
            .clickable(onClick = onClick)
            .padding(vertical = 6.dp, horizontal = 2.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center
    ) {
        Text(
            text = count.toString(),
            fontFamily = JetBrainsMono,
            fontSize = 16.sp,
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
private fun DownloadFolderMetricCell(
    value: String,
    label: String,
    valueColor: Color,
    modifier: Modifier = Modifier
) {
    val auraColors = LocalAuraColors.current
    Column(
        modifier = modifier.padding(horizontal = 4.dp, vertical = 2.dp),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Text(
            text = value,
            fontFamily = JetBrainsMono,
            fontSize = 14.sp,
            fontWeight = FontWeight.ExtraBold,
            color = valueColor,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
        Spacer(modifier = Modifier.height(2.dp))
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            color = auraColors.textMuted,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
    }
}

@Composable
private fun MetricVerticalDivider() {
    val auraColors = LocalAuraColors.current
    Box(
        modifier = Modifier
            .width(0.75.dp)
            .height(24.dp)
            .background(auraColors.borderSubtle)
    )
}

@Composable
private fun ProfileSectionHeader(
    icon: ImageVector,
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
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = auraColors.accent,
                modifier = Modifier.size(17.dp)
            )
            Spacer(modifier = Modifier.width(7.dp))
            Text(
                text = title,
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.ExtraBold,
                color = auraColors.textPrimary
            )
            if (count != null && count > 0) {
                Spacer(modifier = Modifier.width(7.dp))
                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(50))
                        .background(auraColors.surface2)
                        .border(0.6.dp, auraColors.borderSubtle, RoundedCornerShape(50))
                        .padding(horizontal = 7.dp, vertical = 1.dp)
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
                fontWeight = FontWeight.SemiBold,
                color = auraColors.accent
            )
            Icon(
                imageVector = Icons.Default.ChevronRight,
                contentDescription = null,
                tint = auraColors.accent,
                modifier = Modifier.size(15.dp)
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
        shadowElevation = if (auraColors.isDark) 0.dp else 2.5.dp,
        border = BorderStroke(1.dp, auraColors.borderSubtle),
        modifier = modifier.heightIn(min = 148.dp)
    ) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(16.dp),
        verticalArrangement = Arrangement.SpaceBetween
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Box(
                modifier = Modifier
                    .size(42.dp)
                    .clip(RoundedCornerShape(12.dp))
                    .background(accentTint.copy(alpha = 0.14f))
                    .border(0.7.dp, accentTint.copy(alpha = 0.30f), RoundedCornerShape(12.dp)),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    imageVector = icon,
                    contentDescription = null,
                    tint = accentTint,
                    modifier = Modifier.size(20.dp)
                )
            }

            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                if (!previewCover.isNullOrBlank()) {
                    Box(
                        modifier = Modifier
                            .size(32.dp)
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
                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(50))
                        .background(auraColors.surface2)
                        .border(0.65.dp, auraColors.borderSubtle, RoundedCornerShape(50))
                        .padding(horizontal = 9.dp, vertical = 3.dp)
                ) {
                    Text(
                        text = count.toString(),
                        fontFamily = JetBrainsMono,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.Bold,
                        color = if (count > 0) auraColors.textPrimary else auraColors.textMuted
                    )
                }
            }
        }

        Spacer(modifier = Modifier.height(16.dp))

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
                Spacer(modifier = Modifier.height(2.dp))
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
            IconButton(onClick = onBack) {
                Icon(
                    imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                    contentDescription = "Back",
                    tint = auraColors.textPrimary
                )
            }
            Text(
                text = title,
                style = MaterialTheme.typography.headlineSmall,
                fontWeight = FontWeight.ExtraBold,
                color = auraColors.textPrimary,
                modifier = Modifier.weight(1f)
            )
            when (section) {
                "favorites" -> if (favoriteCards.isNotEmpty()) {
                    TextButton(onClick = { confirmClearSection = "favorites" }) {
                        Text("Clear", color = auraColors.danger)
                    }
                }
                "watch_later" -> if (watchLaterCards.isNotEmpty()) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        TextButton(onClick = { viewModel.downloadAllWatchLater() }) {
                            Text("Download All", color = auraColors.accent)
                        }
                        TextButton(onClick = { confirmClearSection = "watch_later" }) {
                            Text("Clear", color = auraColors.danger)
                        }
                    }
                }
                else -> if (uiState.history.isNotEmpty()) {
                    TextButton(onClick = { confirmClearSection = "history" }) {
                        Text("Clear", color = auraColors.danger)
                    }
                }
            }
        }

        HorizontalDivider(color = auraColors.borderSubtle, thickness = 0.6.dp)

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
                        items(favoriteCards.chunked(2), key = { row -> row.first().id }) { rowCards ->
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
                        items(watchLaterCards.chunked(2), key = { row -> row.first().id }) { rowCards ->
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
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(18.dp))
                                    .background(auraColors.surface1)
                                    .border(0.8.dp, auraColors.borderSubtle, RoundedCornerShape(18.dp))
                                    .clickable {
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
                                    }
                                    .padding(12.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Box(
                                    modifier = Modifier
                                        .width(82.dp)
                                        .height(58.dp)
                                        .clip(RoundedCornerShape(11.dp))
                                ) {
                                    DecryptingCoverImage(
                                        coverUrl = item.cover,
                                        title = item.title,
                                        seedId = item.id,
                                        modifier = Modifier.fillMaxSize()
                                    )
                                    Box(
                                        modifier = Modifier
                                            .align(Alignment.BottomStart)
                                            .fillMaxWidth()
                                            .height(3.dp)
                                            .background(Color.White.copy(alpha = 0.25f))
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
                                    Spacer(modifier = Modifier.height(3.dp))
                                    Text(
                                        text = "${item.episodeCount.coerceAtLeast(item.ep)} eps · Ep. ${item.ep}",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = auraColors.textMuted
                                    )
                                }
                                Box(
                                    modifier = Modifier
                                        .size(38.dp)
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
