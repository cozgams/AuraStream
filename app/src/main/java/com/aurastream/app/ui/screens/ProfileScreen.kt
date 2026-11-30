package com.aurastream.app.ui.screens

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
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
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
import com.aurastream.app.data.AuthMode
import com.aurastream.app.data.VideoCard
import com.aurastream.app.ui.AuraUiState
import com.aurastream.app.ui.AuraViewModel
import com.aurastream.app.ui.PrimaryTab
import com.aurastream.app.ui.SubScreen
import com.aurastream.app.ui.components.DecryptingCoverImage
import com.aurastream.app.ui.components.DramaPosterCard
import com.aurastream.app.ui.components.EmptyStateBox
import com.aurastream.app.ui.components.formatBytes
import com.aurastream.app.ui.theme.JetBrainsMono
import com.aurastream.app.ui.theme.LocalAuraColors
import kotlinx.coroutines.launch

enum class ProfileCollectionTab(val label: String) {
    FAVORITES("Favorites"),
    WATCH_LATER("Watch Later"),
    HISTORY("History"),
    DOWNLOADS("Downloads")
}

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

    val allKnownCards = remember(
        uiState.knownVideos,
        uiState.homeCatalog,
        uiState.shortDramas,
        uiState.animeDramas,
        uiState.history,
        uiState.offlineEpisodes
    ) {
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
            val bestCover = eps.firstOrNull { it.cover.isNotBlank() }?.cover.orEmpty()
            val bestTitle = eps.firstOrNull { t ->
                val l = t.title.trim().lowercase()
                l.isNotEmpty() && l != "short drama" && l != "short dramas"
            }?.title ?: first.title
            VideoCard(
                id = vid,
                title = bestTitle,
                cover = bestCover,
                episodeCount = maxEp,
                totalEpisodes = maxEp
            )
        }
        (uiState.knownVideos.values + uiState.homeCatalog + uiState.shortDramas + uiState.animeDramas + histCards + offlineCards)
            .distinctBy { it.id }
    }
    val favPreviewCover = remember(uiState.favs, allKnownCards) {
        allKnownCards.firstOrNull { uiState.favs.contains(it.id) }?.cover
    }
    val watchLaterPreviewCover = remember(uiState.watchLater, allKnownCards) {
        allKnownCards.firstOrNull { uiState.watchLater.contains(it.id) }?.cover
    }

    val backgroundBrush = Brush.verticalGradient(
        listOf(auraColors.topGlow, auraColors.background, auraColors.canvas)
    )

    val navBottomPadding = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()
    LazyColumn(
        modifier = Modifier
            .fillMaxSize()
            .background(backgroundBrush)
            .statusBarsPadding()
            .testTag("profile_screen_root"),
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
                            .size(38.dp)
                            .clip(RoundedCornerShape(11.dp))
                    )
                    Column {
                        Text(
                            text = "Profile",
                            style = MaterialTheme.typography.headlineLarge,
                            fontWeight = FontWeight.ExtraBold,
                            color = auraColors.textPrimary
                        )
                        Text(
                            text = "My Library & Downloads",
                            style = MaterialTheme.typography.bodySmall,
                            color = auraColors.textMuted
                        )
                    }
                }

                Surface(
                    onClick = { viewModel.pushSubScreen(SubScreen.Settings) },
                    shape = CircleShape,
                    color = auraColors.surface1,
                    shadowElevation = if (auraColors.isDark) 0.dp else 2.dp,
                    modifier = Modifier
                        .size(48.dp)
                        .border(0.8.dp, auraColors.borderSubtle, CircleShape)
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

        // Elevated Identity Hero Card
        item {
            val profile = uiState.userProfile
            val displayName = profile?.nickname?.ifBlank { null } ?: when (uiState.authMode) {
                AuthMode.GOOGLE -> "AuraStream Viewer"
                AuthMode.EMAIL -> "Email Member"
                AuthMode.GUEST -> "Guest Viewer"
            }
            val avatarGradient = when (uiState.authMode) {
                AuthMode.GOOGLE -> listOf(auraColors.accent, Color(0xFF3E6FE0))
                AuthMode.EMAIL -> listOf(Color(0xFF1F9D6B), Color(0xFF146C4B))
                AuthMode.GUEST -> if (auraColors.isDark) {
                    listOf(Color(0xFF4B556B), Color(0xFF2F3646))
                } else {
                    listOf(auraColors.accent, auraColors.accent.copy(alpha = 0.72f))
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
            val statusLabel = when (uiState.authMode) {
                AuthMode.GOOGLE -> when {
                    uiState.cloudSyncError != null -> "Sync paused · Tap to manage"
                    uiState.cloudSynced -> "Cloud Sync Active$syncRecency"
                    else -> "Connecting Cloud Sync..."
                }
                AuthMode.EMAIL -> "Local Email Account"
                AuthMode.GUEST -> "Local Guest Session"
            }
            val subtitleText = customBio ?: when (uiState.authMode) {
                AuthMode.GOOGLE -> uiState.accountEmail?.ifBlank { null } ?: "Signed in with Google"
                AuthMode.EMAIL -> uiState.accountEmail?.ifBlank { null } ?: "Local email profile"
                AuthMode.GUEST -> "Tap to edit profile or connect Google Sync"
            }

            val heroSurfaceBrush = if (auraColors.isDark) {
                Brush.linearGradient(
                    listOf(
                        Color(0xFF151E30),
                        Color(0xFF101624),
                        auraColors.surface1
                    )
                )
            } else {
                Brush.linearGradient(
                    listOf(
                        Color(0xFFFFFFFF),
                        Color(0xFFF4F8FF)
                    )
                )
            }

            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(24.dp))
                        .background(heroSurfaceBrush)
                        .border(
                            width = 0.9.dp,
                            color = if (auraColors.isDark) Color.White.copy(alpha = 0.10f) else auraColors.borderSubtle,
                            shape = RoundedCornerShape(24.dp)
                        )
                        .clickable { showLoginDialog = true }
                        .padding(16.dp)
                        .testTag("open_login_button")
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Box(modifier = Modifier.size(60.dp)) {
                            Box(
                                modifier = Modifier
                                    .size(58.dp)
                                    .clip(CircleShape)
                                    .background(Brush.linearGradient(avatarGradient))
                                    .border(1.5.dp, Color.White.copy(alpha = 0.28f), CircleShape),
                                contentAlignment = Alignment.Center
                            ) {
                                if (uiState.authMode == AuthMode.GUEST) {
                                    Icon(
                                        imageVector = Icons.Default.PersonOutline,
                                        contentDescription = "Guest avatar",
                                        tint = Color.White,
                                        modifier = Modifier.size(28.dp)
                                    )
                                } else {
                                    Text(
                                        text = displayName.take(1).uppercase(),
                                        style = MaterialTheme.typography.headlineSmall,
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
                                    .background(if (auraColors.isDark) Color(0xFF111827) else Color.White)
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
                                    style = MaterialTheme.typography.titleLarge,
                                    fontWeight = FontWeight.ExtraBold,
                                    color = auraColors.textPrimary,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.weight(1f, fill = false)
                                )
                                Box(
                                    modifier = Modifier
                                        .clip(RoundedCornerShape(50))
                                        .background(auraColors.accent.copy(alpha = 0.16f))
                                        .border(0.6.dp, auraColors.accent.copy(alpha = 0.35f), RoundedCornerShape(50))
                                        .padding(horizontal = 8.dp, vertical = 2.dp)
                                ) {
                                    Text(
                                        text = uiState.authMode.label,
                                        style = MaterialTheme.typography.labelSmall,
                                        fontWeight = FontWeight.Bold,
                                        color = auraColors.accent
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
                            Spacer(modifier = Modifier.height(6.dp))
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                Box(
                                    modifier = Modifier
                                        .size(6.5.dp)
                                        .clip(CircleShape)
                                        .background(statusColor)
                                )
                                Text(
                                    text = statusLabel,
                                    style = MaterialTheme.typography.labelMedium,
                                    fontWeight = FontWeight.SemiBold,
                                    color = statusColor
                                )
                            }
                        }

                        Spacer(modifier = Modifier.width(8.dp))

                        Box(
                            modifier = Modifier
                                .clip(RoundedCornerShape(50))
                                .background(auraColors.surface2)
                                .border(0.7.dp, auraColors.borderSubtle, RoundedCornerShape(50))
                                .padding(horizontal = 11.dp, vertical = 6.dp)
                        ) {
                            Text(
                                text = "Edit",
                                style = MaterialTheme.typography.labelMedium,
                                fontWeight = FontWeight.Bold,
                                color = auraColors.textPrimary
                            )
                        }
                    }

                    Spacer(modifier = Modifier.height(14.dp))
                    HorizontalDivider(
                        color = if (auraColors.isDark) Color.White.copy(alpha = 0.08f) else auraColors.borderSubtle,
                        thickness = 0.7.dp
                    )
                    Spacer(modifier = Modifier.height(12.dp))

                    // Unified Precision Metrics Dock inside the Hero Card
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        HeroMetricItem(
                            count = watchedCount,
                            label = "Watched",
                            accent = auraColors.textPrimary,
                            onClick = { viewModel.pushSubScreen(SubScreen.ProfileCollection("history")) },
                            modifier = Modifier
                                .weight(1f)
                                .testTag("vault_tab_history")
                        )
                        MetricVerticalDivider()
                        HeroMetricItem(
                            count = favoriteCount,
                            label = "Favorites",
                            accent = Color(0xFFF5A623),
                            onClick = { viewModel.pushSubScreen(SubScreen.ProfileCollection("favorites")) },
                            modifier = Modifier
                                .weight(1f)
                                .testTag("vault_tab_favorites")
                        )
                        MetricVerticalDivider()
                        HeroMetricItem(
                            count = watchLaterCount,
                            label = "Later",
                            accent = auraColors.accent,
                            onClick = { viewModel.pushSubScreen(SubScreen.ProfileCollection("watch_later")) },
                            modifier = Modifier
                                .weight(1f)
                                .testTag("vault_tab_watch_later")
                        )
                        MetricVerticalDivider()
                        HeroMetricItem(
                            count = downloadsCount,
                            label = "Offline",
                            accent = auraColors.success,
                            onClick = { viewModel.pushSubScreen(SubScreen.Downloads(0)) },
                            modifier = Modifier
                                .weight(1f)
                                .testTag("vault_tab_downloads")
                        )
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
                                        .size(36.dp)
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
                                        .heightIn(min = 42.dp)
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
                                        .heightIn(min = 44.dp)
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

                // Firebase Cloud Sync Status & Manual Sync Strip (Google users) or 1-Tap Upgrade Banner (Guest/Email users)
                if (uiState.authMode == AuthMode.GOOGLE) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(18.dp))
                            .background(auraColors.surface1)
                            .border(0.85.dp, auraColors.borderSubtle, RoundedCornerShape(18.dp))
                            .padding(horizontal = 14.dp, vertical = 11.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Box(
                            modifier = Modifier
                                .size(36.dp)
                                .clip(RoundedCornerShape(11.dp))
                                .background(auraColors.accentSoft),
                            contentAlignment = Alignment.Center
                        ) {
                            Icon(
                                imageVector = Icons.Default.CloudDone,
                                contentDescription = "Firebase Cloud Sync",
                                tint = auraColors.accent,
                                modifier = Modifier.size(19.dp)
                            )
                        }
                        Spacer(modifier = Modifier.width(12.dp))
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = when {
                                    uiState.isSyncingCloud -> "Syncing to Cloud..."
                                    uiState.cloudSyncError != null -> "Cloud Sync Attention"
                                    uiState.cloudSynced -> "Cloud Sync Active"
                                    else -> "Connecting Cloud Sync..."
                                },
                                style = MaterialTheme.typography.titleSmall,
                                fontWeight = FontWeight.Bold,
                                color = auraColors.textPrimary
                            )
                            Text(
                                text = uiState.cloudSyncError
                                    ?: "$favoriteCount favorites · $watchLaterCount later · $watchedCount history synced",
                                style = MaterialTheme.typography.bodySmall,
                                color = if (uiState.cloudSyncError != null) auraColors.warning else auraColors.textSecondary,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                        Spacer(modifier = Modifier.width(8.dp))
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(5.dp),
                            modifier = Modifier
                                .clip(RoundedCornerShape(50))
                                .background(auraColors.accentSoft)
                                .border(0.75.dp, auraColors.accent.copy(alpha = 0.35f), RoundedCornerShape(50))
                                .clickable(enabled = !uiState.isSyncingCloud) {
                                    viewModel.forceCloudSyncNow()
                                }
                                .padding(horizontal = 12.dp, vertical = 7.dp)
                                .testTag("profile_sync_now_button")
                        ) {
                            if (uiState.isSyncingCloud) {
                                CircularProgressIndicator(
                                    color = auraColors.accent,
                                    strokeWidth = 2.dp,
                                    modifier = Modifier.size(13.dp)
                                )
                            } else {
                                Icon(
                                    imageVector = Icons.Default.Sync,
                                    contentDescription = "Sync Now",
                                    tint = auraColors.accent,
                                    modifier = Modifier.size(14.dp)
                                )
                            }
                            Text(
                                text = if (uiState.isSyncingCloud) "Syncing" else "Sync Now",
                                style = MaterialTheme.typography.labelMedium,
                                fontWeight = FontWeight.Bold,
                                color = auraColors.accent
                            )
                        }
                    }
                } else {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(18.dp))
                            .background(auraColors.accentSoft)
                            .border(0.8.dp, auraColors.accent.copy(alpha = 0.28f), RoundedCornerShape(18.dp))
                            .clickable(enabled = !isLinkingGoogle) {
                                isLinkingGoogle = true
                                scope.launch {
                                    val err = performInteractiveGoogleSignIn(context)
                                    isLinkingGoogle = false
                                    if (!err.isNullOrBlank()) {
                                        viewModel.showToast(err)
                                    }
                                }
                            }
                            .padding(horizontal = 14.dp, vertical = 12.dp)
                            .testTag("upgrade_google_sync_banner"),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Box(
                            modifier = Modifier
                                .size(38.dp)
                                .clip(RoundedCornerShape(12.dp))
                                .background(auraColors.accent),
                            contentAlignment = Alignment.Center
                        ) {
                            if (isLinkingGoogle) {
                                CircularProgressIndicator(
                                    color = Color.White,
                                    strokeWidth = 2.dp,
                                    modifier = Modifier.size(16.dp)
                                )
                            } else {
                                Icon(
                                    imageVector = Icons.Default.CloudDone,
                                    contentDescription = "Connect Google Cloud Sync",
                                    tint = Color.White,
                                    modifier = Modifier.size(19.dp)
                                )
                            }
                        }
                        Spacer(modifier = Modifier.width(12.dp))
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = "Enable Google Cloud Sync",
                                style = MaterialTheme.typography.titleSmall,
                                fontWeight = FontWeight.Bold,
                                color = auraColors.textPrimary
                            )
                            Text(
                                text = "Back up your favorites, watch history, and preferences across devices",
                                style = MaterialTheme.typography.bodySmall,
                                color = auraColors.textSecondary
                            )
                        }
                        Icon(
                            imageVector = Icons.Default.ChevronRight,
                            contentDescription = null,
                            tint = auraColors.accent,
                            modifier = Modifier.size(18.dp)
                        )
                    }
                }
            }
        }

        // Offline Vault / Download Folder Quick Card (Clean, no noisy progress bar when idle)
        item {
            val activeFirst = activeList.firstOrNull()
            val totalSpeed = activeList.sumOf { if (it.paused) 0L else it.speedBytesPerSec }
            val activePercent = if (activeList.isNotEmpty()) {
                (activeList.sumOf { it.progressPercent } / activeList.size).coerceIn(0, 100)
            } else 0

            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(22.dp))
                    .background(auraColors.surface1)
                    .border(
                        width = 0.85.dp,
                        color = if (activeFirst != null) auraColors.accent.copy(alpha = 0.45f) else auraColors.borderSubtle,
                        shape = RoundedCornerShape(22.dp)
                    )
                    .clickable { viewModel.pushSubScreen(SubScreen.Downloads(if (activeFirst != null && downloadsCount == 0) 1 else 0)) }
                    .padding(16.dp)
                    .testTag("profile_downloads_card")
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Box(
                        modifier = Modifier
                            .size(46.dp)
                            .clip(RoundedCornerShape(14.dp))
                            .background(
                                Brush.linearGradient(
                                    listOf(
                                        auraColors.accent.copy(alpha = 0.22f),
                                        auraColors.accent.copy(alpha = 0.08f)
                                    )
                                )
                            )
                            .border(0.7.dp, auraColors.accent.copy(alpha = 0.28f), RoundedCornerShape(14.dp)),
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(
                            imageVector = Icons.Default.FolderCopy,
                            contentDescription = "Download Folder",
                            tint = auraColors.accent,
                            modifier = Modifier.size(22.dp)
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
                                fontWeight = FontWeight.Bold,
                                color = auraColors.textPrimary
                            )
                            if (totalOfflineBytes > 0L) {
                                Text(
                                    text = formatBytes(totalOfflineBytes),
                                    fontFamily = JetBrainsMono,
                                    fontSize = 10.5.sp,
                                    fontWeight = FontWeight.Bold,
                                    color = auraColors.accent,
                                    modifier = Modifier
                                        .clip(RoundedCornerShape(50))
                                        .background(auraColors.accentSoft)
                                        .padding(horizontal = 8.dp, vertical = 2.dp)
                                )
                            }
                        }
                        Spacer(modifier = Modifier.height(4.dp))
                        Text(
                            text = when {
                                activeFirst != null && uiState.isDownloadQueuePaused ->
                                    "Queue paused · ${activeList.size} pending"
                                activeFirst != null ->
                                    "Downloading ${activeList.size} · ${formatBytes(totalSpeed)}/s · $activePercent%"
                                downloadsCount > 0 ->
                                    "$downloadedSeriesCount series · $downloadsCount ${if (downloadsCount == 1) "episode" else "episodes"} ready offline"
                                else ->
                                    "Manage saved dramas, batch downloads & storage"
                            },
                            style = MaterialTheme.typography.bodySmall,
                            color = if (activeFirst != null) auraColors.accent else auraColors.textSecondary,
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

                // Show live linear progress bar ONLY when a download is actively in progress
                if (activeFirst != null) {
                    Spacer(modifier = Modifier.height(12.dp))
                    LinearProgressIndicator(
                        progress = { (activePercent / 100f).coerceIn(0f, 1f) },
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(4.dp)
                            .clip(RoundedCornerShape(50)),
                        color = auraColors.accent,
                        trackColor = auraColors.surface2
                    )
                }
            }
        }

        // Continue Watching / History Rail with real progress bar overlay
        item {
            Column {
                ProfileSectionHeader(
                    icon = Icons.Default.History,
                    title = "Continue Watching",
                    count = watchedCount,
                    actionLabel = "View all",
                    onAction = { viewModel.pushSubScreen(SubScreen.ProfileCollection("history")) }
                )

                Spacer(modifier = Modifier.height(12.dp))

                if (uiState.history.isEmpty()) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(18.dp))
                            .background(auraColors.surface1)
                            .border(0.8.dp, auraColors.borderSubtle, RoundedCornerShape(18.dp))
                            .clickable { viewModel.selectTab(PrimaryTab.HOME) }
                            .padding(horizontal = 16.dp, vertical = 14.dp),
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
                                modifier = Modifier.size(20.dp)
                            )
                        }
                        Spacer(modifier = Modifier.width(12.dp))
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = "Start your watch history",
                                style = MaterialTheme.typography.titleSmall,
                                fontWeight = FontWeight.Bold,
                                color = auraColors.textPrimary
                            )
                            Text(
                                text = "Playback positions save automatically for instant resume.",
                                style = MaterialTheme.typography.bodySmall,
                                color = auraColors.textSecondary
                            )
                        }
                    }
                } else {
                    LazyRow(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        items(uiState.history.take(10), key = { it.id }) { item ->
                            val progressFraction = if (item.dur > 0) {
                                (item.t.toFloat() / item.dur.toFloat()).coerceIn(0.04f, 1f)
                            } else 0.12f

                            Column(
                                modifier = Modifier
                                    .width(152.dp)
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
                            ) {
                                Box(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .aspectRatio(1.42f)
                                        .clip(RoundedCornerShape(14.dp))
                                        .border(0.7.dp, auraColors.borderSubtle, RoundedCornerShape(14.dp))
                                ) {
                                    DecryptingCoverImage(
                                        coverUrl = item.cover,
                                        title = item.title,
                                        seedId = item.id,
                                        modifier = Modifier.fillMaxSize()
                                    )
                                    if (auraColors.isDark) {
                                        Box(
                                            modifier = Modifier
                                                .align(Alignment.BottomCenter)
                                                .fillMaxWidth()
                                                .height(48.dp)
                                                .background(
                                                    Brush.verticalGradient(
                                                        listOf(Color.Transparent, Color.Black.copy(alpha = 0.78f))
                                                    )
                                                )
                                        )
                                    }
                                    Box(
                                        modifier = Modifier
                                            .align(Alignment.TopStart)
                                            .padding(7.dp)
                                            .clip(RoundedCornerShape(50))
                                            .background(if (auraColors.isDark) Color(0xC2090C12) else Color(0xF2FFFFFF))
                                            .border(
                                                0.5.dp,
                                                if (auraColors.isDark) Color.White.copy(alpha = 0.18f) else auraColors.borderSubtle,
                                                RoundedCornerShape(50)
                                            )
                                            .padding(horizontal = 7.dp, vertical = 2.dp)
                                    ) {
                                        Text(
                                            text = "EP ${item.ep}",
                                            fontFamily = JetBrainsMono,
                                            fontSize = 9.5.sp,
                                            fontWeight = FontWeight.Bold,
                                            color = if (auraColors.isDark) Color.White else auraColors.textPrimary
                                        )
                                    }
                                    Box(
                                        modifier = Modifier
                                            .align(Alignment.BottomEnd)
                                            .padding(end = 7.dp, bottom = 9.dp)
                                            .size(24.dp)
                                            .clip(CircleShape)
                                            .background(auraColors.accent),
                                        contentAlignment = Alignment.Center
                                    ) {
                                        Icon(
                                            imageVector = Icons.Default.PlayArrow,
                                            contentDescription = "Resume",
                                            tint = Color.White,
                                            modifier = Modifier.size(14.dp)
                                        )
                                    }
                                    // Real playback progress track
                                    Box(
                                        modifier = Modifier
                                            .align(Alignment.BottomStart)
                                            .fillMaxWidth()
                                            .height(3.dp)
                                            .background(
                                                if (auraColors.isDark) Color.White.copy(alpha = 0.25f) else Color.White.copy(alpha = 0.65f)
                                            )
                                    ) {
                                        Box(
                                            modifier = Modifier
                                                .fillMaxHeight()
                                                .fillMaxWidth(progressFraction)
                                                .background(auraColors.accent)
                                        )
                                    }
                                }
                                Spacer(modifier = Modifier.height(7.dp))
                                Text(
                                    text = item.title,
                                    style = MaterialTheme.typography.titleSmall,
                                    fontWeight = FontWeight.Bold,
                                    color = auraColors.textPrimary,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                                Text(
                                    text = "${item.episodeCount.coerceAtLeast(item.ep)} eps · Resume Ep ${item.ep}",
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

        // Collections Grid (Favorites & Watch Later Cinema Cards)
        item {
            Column {
                ProfileSectionHeader(
                    icon = Icons.Default.Bookmarks,
                    title = "Collections",
                    count = null,
                    actionLabel = "Favorites",
                    onAction = { viewModel.pushSubScreen(SubScreen.ProfileCollection("favorites")) }
                )

                Spacer(modifier = Modifier.height(12.dp))

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    CinemaCollectionCard(
                        title = "Favorites",
                        count = favoriteCount,
                        previewCover = favPreviewCover,
                        icon = Icons.Default.Star,
                        accentTint = Color(0xFFD97706),
                        gradientColors = if (auraColors.isDark) {
                            listOf(Color(0xFF2B203B), Color(0xFF452447), Color(0xFF1F162B))
                        } else {
                            listOf(Color(0xFFFFFCF5), Color(0xFFFFF3D8), Color(0xFFFFE8BA))
                        },
                        onClick = { viewModel.pushSubScreen(SubScreen.ProfileCollection("favorites")) },
                        modifier = Modifier.weight(1f)
                    )
                    CinemaCollectionCard(
                        title = "Watch Later",
                        count = watchLaterCount,
                        previewCover = watchLaterPreviewCover,
                        icon = Icons.Default.Schedule,
                        accentTint = auraColors.accent,
                        gradientColors = if (auraColors.isDark) {
                            listOf(Color(0xFF131D32), Color(0xFF1E3256), Color(0xFF0E1626))
                        } else {
                            listOf(Color(0xFFF6FAFF), Color(0xFFE8F1FF), Color(0xFFD7E7FF))
                        },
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
                    Spacer(modifier = Modifier.height(12.dp))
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
                    .padding(top = 12.dp, bottom = 6.dp),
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
                                    } else {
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
    accent: Color,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    val auraColors = LocalAuraColors.current
    Column(
        modifier = modifier
            .clip(RoundedCornerShape(12.dp))
            .clickable(onClick = onClick)
            .padding(vertical = 6.dp, horizontal = 2.dp),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Text(
            text = count.toString(),
            fontFamily = JetBrainsMono,
            fontSize = 18.sp,
            fontWeight = FontWeight.ExtraBold,
            color = accent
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
            .width(0.8.dp)
            .height(28.dp)
            .background(if (auraColors.isDark) Color.White.copy(alpha = 0.09f) else auraColors.borderSubtle)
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
            Box(
                modifier = Modifier
                    .size(28.dp)
                    .clip(RoundedCornerShape(9.dp))
                    .background(auraColors.accentSoft),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    imageVector = icon,
                    contentDescription = null,
                    tint = auraColors.accent,
                    modifier = Modifier.size(15.dp)
                )
            }
            Spacer(modifier = Modifier.width(8.dp))
            Text(
                text = title,
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Bold,
                color = auraColors.textPrimary
            )
            if (count != null) {
                Spacer(modifier = Modifier.width(6.dp))
                Text(
                    text = count.toString(),
                    fontFamily = JetBrainsMono,
                    fontSize = 11.sp,
                    fontWeight = FontWeight.Bold,
                    color = auraColors.textMuted
                )
            }
        }
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier
                .clip(RoundedCornerShape(50))
                .clickable(onClick = onAction)
                .padding(horizontal = 8.dp, vertical = 4.dp)
        ) {
            Text(
                text = actionLabel,
                style = MaterialTheme.typography.labelLarge,
                fontWeight = FontWeight.SemiBold,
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
    count: Int,
    previewCover: String?,
    icon: ImageVector,
    accentTint: Color,
    gradientColors: List<Color>,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    val auraColors = LocalAuraColors.current
    val cardBorder = if (auraColors.isDark) Color.White.copy(alpha = 0.12f) else auraColors.borderSubtle
    val badgeBg = if (auraColors.isDark) Color.Black.copy(alpha = 0.42f) else Color.White.copy(alpha = 0.88f)
    val badgeBorder = if (auraColors.isDark) Color.White.copy(alpha = 0.22f) else auraColors.borderSubtle
    val titleColor = if (auraColors.isDark) Color.White else auraColors.textPrimary
    val subColor = if (auraColors.isDark) Color.White.copy(alpha = 0.76f) else auraColors.textSecondary

    Box(
        modifier = modifier
            .height(118.dp)
            .clip(RoundedCornerShape(20.dp))
            .background(Brush.linearGradient(gradientColors))
            .border(0.85.dp, cardBorder, RoundedCornerShape(20.dp))
            .clickable(onClick = onClick)
    ) {
        if (!previewCover.isNullOrBlank()) {
            DecryptingCoverImage(
                coverUrl = previewCover,
                title = title,
                seedId = title.hashCode(),
                modifier = Modifier.fillMaxSize()
            )
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(
                        Brush.verticalGradient(
                            if (auraColors.isDark) {
                                listOf(
                                    Color.Black.copy(alpha = 0.30f),
                                    Color.Black.copy(alpha = 0.78f)
                                )
                            } else {
                                listOf(
                                    Color.White.copy(alpha = 0.46f),
                                    Color.White.copy(alpha = 0.90f)
                                )
                            }
                        )
                    )
            )
        } else {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = accentTint.copy(alpha = if (auraColors.isDark) 0.16f else 0.18f),
                modifier = Modifier
                    .size(64.dp)
                    .align(Alignment.TopEnd)
                    .padding(top = 8.dp, end = 8.dp)
            )
        }

        Box(
            modifier = Modifier
                .align(Alignment.TopStart)
                .padding(12.dp)
                .size(30.dp)
                .clip(CircleShape)
                .background(badgeBg)
                .border(0.6.dp, badgeBorder, CircleShape),
            contentAlignment = Alignment.Center
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = accentTint,
                modifier = Modifier.size(15.dp)
            )
        }

        Row(
            modifier = Modifier
                .align(Alignment.BottomStart)
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 12.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.Bottom
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = title,
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold,
                    color = titleColor,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Text(
                    text = "$count ${if (count == 1) "drama" else "dramas"}",
                    style = MaterialTheme.typography.labelSmall,
                    color = subColor
                )
            }
            Box(
                modifier = Modifier
                    .clip(RoundedCornerShape(50))
                    .background(badgeBg)
                    .border(0.6.dp, badgeBorder, RoundedCornerShape(50))
                    .padding(horizontal = 8.dp, vertical = 3.dp)
            ) {
                Text(
                    text = count.toString(),
                    fontFamily = JetBrainsMono,
                    fontSize = 11.sp,
                    fontWeight = FontWeight.Bold,
                    color = titleColor
                )
            }
        }
    }
}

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
        uiState.knownVideos,
        uiState.homeCatalog,
        uiState.shortDramas,
        uiState.animeDramas,
        uiState.history,
        uiState.offlineEpisodes
    ) {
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
            val bestCover = eps.firstOrNull { it.cover.isNotBlank() }?.cover.orEmpty()
            val bestTitle = eps.firstOrNull { t ->
                val l = t.title.trim().lowercase()
                l.isNotEmpty() && l != "short drama" && l != "short dramas"
            }?.title ?: first.title
            VideoCard(
                id = vid,
                title = bestTitle,
                cover = bestCover,
                episodeCount = maxEp,
                totalEpisodes = maxEp
            )
        }
        (uiState.knownVideos.values + uiState.homeCatalog + uiState.shortDramas + uiState.animeDramas + histCards + offlineCards)
            .distinctBy { it.id }
    }
    val favoriteCards = remember(uiState.favs, allKnownCards) {
        allKnownCards.filter { uiState.favs.contains(it.id) }
    }
    val watchLaterCards = remember(uiState.watchLater, allKnownCards) {
        allKnownCards.filter { uiState.watchLater.contains(it.id) }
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

        LazyColumn(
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
                                        onToggleSave = { viewModel.toggleWatchLater(card) },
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
