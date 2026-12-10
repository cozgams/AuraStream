package com.aurastream.app.ui.screens

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.VolumeOff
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
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.aurastream.app.BuildConfig
import com.aurastream.app.R
import com.aurastream.app.data.*
import com.aurastream.app.ui.AuraUiState
import com.aurastream.app.ui.AuraViewModel
import com.aurastream.app.ui.SubScreen
import com.aurastream.app.ui.components.AuraBannerAd
import com.aurastream.app.ui.components.formatBytes
import com.aurastream.app.ui.theme.JetBrainsMono
import com.aurastream.app.ui.theme.LocalAuraColors

@Composable
fun SettingsScreen(
    uiState: AuraUiState,
    viewModel: AuraViewModel,
    onBack: () -> Unit
) {
    val auraColors = LocalAuraColors.current
    val context = LocalContext.current
    var showAboutDialog by remember { mutableStateOf(false) }
    var showUpdateDialog by remember { mutableStateOf(false) }
    var showHealthDialog by remember { mutableStateOf(false) }
    var showAdvancedSettings by remember { mutableStateOf(false) }
    var openDialogAfterManualCheck by remember { mutableStateOf(false) }

    LaunchedEffect(uiState.appUpdateState.isChecking, uiState.appUpdateState.availableUpdate) {
        if (openDialogAfterManualCheck && !uiState.appUpdateState.isChecking) {
            openDialogAfterManualCheck = false
            if (uiState.appUpdateState.availableUpdate != null) {
                showUpdateDialog = true
            }
        }
    }

    val lifecycleOwner = androidx.lifecycle.compose.LocalLifecycleOwner.current
    var notificationsGranted by remember(context) {
        mutableStateOf(isNotificationsPermissionGranted(context))
    }

    LaunchedEffect(context, uiState.offlineEpisodes.size) {
        viewModel.refreshCacheBreakdown(context)
        viewModel.refreshWifiLinkMetrics()
    }

    DisposableEffect(lifecycleOwner, context) {
        val observer = androidx.lifecycle.LifecycleEventObserver { _, event ->
            if (event == androidx.lifecycle.Lifecycle.Event.ON_RESUME) {
                notificationsGranted = isNotificationsPermissionGranted(context)
                viewModel.refreshInstallPermissionState(context)
                viewModel.refreshCacheBreakdown(context)
                viewModel.refreshWifiLinkMetrics()
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    val backgroundBrush = remember(auraColors) {
        Brush.verticalGradient(
            listOf(auraColors.topGlow, auraColors.background, auraColors.canvas)
        )
    }

    val networkHeroLabel = when {
        uiState.isRunningSystemHealthCheck -> "Testing..."
        uiState.wifiTurboMode -> "Turbo CDN"
        else -> "Auto CDN"
    }
    val networkDotColor = if (uiState.isRunningSystemHealthCheck) auraColors.accent else auraColors.success

    val breakdown = uiState.cacheBreakdown
    val totalTempCacheBytes = breakdown.videoPrebufferBytes + breakdown.coverImageBytes
    val totalUsedBytes = breakdown.offlineDownloadsBytes + totalTempCacheBytes
    val updateState = uiState.appUpdateState
    val availableUpdate = updateState.availableUpdate

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(backgroundBrush)
            .statusBarsPadding()
            .navigationBarsPadding()
            .testTag("settings_screen_root")
    ) {
        SubScreenTopBar(
            title = stringResource(R.string.settings_title),
            subtitle = "Customize appearance, playback & storage",
            onBack = onBack
        )

        HorizontalDivider(color = auraColors.borderSubtle.copy(alpha = 0.7f), thickness = 0.6.dp)

        Box(
            modifier = Modifier.fillMaxSize(),
            contentAlignment = Alignment.TopCenter
        ) {
            LazyColumn(
                modifier = Modifier
                    .fillMaxSize()
                    .widthIn(max = 640.dp)
                    .testTag("settings_list"),
                contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 16.dp, bottom = 36.dp),
                verticalArrangement = Arrangement.spacedBy(20.dp)
            ) {
                // Hero Status Overview Card
                item(key = "settings_hero_card") {
                    SettingsHeroOverviewCard(
                        networkLabel = networkHeroLabel,
                        networkDotColor = networkDotColor,
                        storageLabel = formatBytes(totalUsedBytes),
                        updateLabel = when {
                            updateState.isDownloading -> "${updateState.downloadProgressPercent}%"
                            availableUpdate != null -> "v${availableUpdate.versionName}"
                            else -> "v${BuildConfig.VERSION_NAME}"
                        },
                        hasUpdate = availableUpdate != null,
                        onOpenNetworkCheck = {
                            showHealthDialog = true
                            viewModel.runSystemHealthDiagnostics()
                        },
                        onOpenDownloads = { viewModel.pushSubScreen(SubScreen.Downloads(0)) },
                        onCheckUpdates = {
                            if (availableUpdate != null) {
                                showUpdateDialog = true
                            } else {
                                openDialogAfterManualCheck = viewModel.checkForAppUpdate(manual = true)
                            }
                        }
                    )
                }

                // 1. Appearance
                item(key = "settings_appearance") {
                    SettingsSectionContainer(
                        title = "Appearance",
                        subtitle = "Theme mode and interface accent"
                    ) {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 14.dp, vertical = 14.dp),
                            verticalArrangement = Arrangement.spacedBy(12.dp)
                        ) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(14.dp))
                                    .background(auraColors.surface2)
                                    .padding(4.dp),
                                horizontalArrangement = Arrangement.spacedBy(4.dp)
                            ) {
                                ThemePreference.entries.forEach { pref ->
                                    val selected = uiState.themePreference == pref
                                    val prefIcon = when (pref) {
                                        ThemePreference.SYSTEM -> Icons.Default.BrightnessAuto
                                        ThemePreference.DARK -> Icons.Default.DarkMode
                                        ThemePreference.LIGHT -> Icons.Default.LightMode
                                    }
                                    Box(
                                        modifier = Modifier
                                            .weight(1f)
                                            .heightIn(min = 48.dp)
                                            .clip(RoundedCornerShape(11.dp))
                                            .background(if (selected) auraColors.accent else Color.Transparent)
                                            .clickable { viewModel.setThemePreference(pref) }
                                            .padding(horizontal = 6.dp, vertical = 8.dp)
                                            .testTag("theme_pref_${pref.name.lowercase()}"),
                                        contentAlignment = Alignment.Center
                                    ) {
                                        Row(
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.spacedBy(5.dp)
                                        ) {
                                            Icon(
                                                imageVector = prefIcon,
                                                contentDescription = null,
                                                tint = if (selected) auraColors.onAccent else auraColors.textSecondary,
                                                modifier = Modifier.size(15.dp)
                                            )
                                            Text(
                                                text = pref.label,
                                                style = MaterialTheme.typography.labelLarge,
                                                fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                                                color = if (selected) auraColors.onAccent else auraColors.textSecondary,
                                                maxLines = 1
                                            )
                                        }
                                    }
                                }
                            }

                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(
                                    text = "Accent Color",
                                    style = MaterialTheme.typography.titleSmall,
                                    fontWeight = FontWeight.SemiBold,
                                    color = auraColors.textPrimary
                                )
                                Surface(
                                    shape = RoundedCornerShape(50),
                                    color = auraColors.accentSoft
                                ) {
                                    Text(
                                        text = uiState.accentColor.label,
                                        style = MaterialTheme.typography.labelSmall,
                                        fontWeight = FontWeight.Bold,
                                        color = auraColors.accent,
                                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp)
                                    )
                                }
                            }

                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                AccentColor.entries.forEach { accent ->
                                    val swatchColor = Color(
                                        if (auraColors.isDark) accent.darkPrimaryHex else accent.lightPrimaryHex
                                    )
                                    val isSelected = uiState.accentColor == accent
                                    Box(
                                        modifier = Modifier
                                            .size(48.dp)
                                            .clip(CircleShape)
                                            .semantics {
                                                contentDescription = "${accent.label} accent color${if (isSelected) ", selected" else ""}"
                                            }
                                            .clickable { viewModel.setAccentColor(accent) }
                                            .testTag("accent_swatch_${accent.id}"),
                                        contentAlignment = Alignment.Center
                                    ) {
                                        Box(
                                            modifier = Modifier
                                                .size(if (isSelected) 38.dp else 32.dp)
                                                .clip(CircleShape)
                                                .background(swatchColor)
                                                .border(
                                                    width = if (isSelected) 2.5.dp else 1.dp,
                                                    color = if (isSelected) auraColors.textPrimary else auraColors.borderSubtle,
                                                    shape = CircleShape
                                                ),
                                            contentAlignment = Alignment.Center
                                        ) {
                                            if (isSelected) {
                                                Icon(
                                                    imageVector = Icons.Default.Check,
                                                    contentDescription = accent.label,
                                                    tint = Color.White,
                                                    modifier = Modifier.size(16.dp)
                                                )
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }
                }

                // 2. Playback & Diagnostics
                item(key = "settings_playback") {
                    SettingsSectionContainer(
                        title = "Playback & Diagnostics",
                        subtitle = "Feed behavior, instant start preferences & health check"
                    ) {
                        SettingsToggleRow(
                            icon = Icons.Default.Bolt,
                            title = "Instant Pre-Buffering",
                            subtitle = "Warm up the next episode for zero-wait starts",
                            checked = uiState.nextEpisodePreload,
                            iconTint = Color(0xFFF59E0B),
                            testTag = "settings_prebuffer_switch",
                            onCheckedChange = { viewModel.setNextEpisodePreload(it) }
                        )
                        SettingsDivider()
                        SettingsToggleRow(
                            icon = Icons.Default.SkipNext,
                            title = "1-Episode Home Mode",
                            subtitle = "Advance to the next drama after one episode on Home",
                            checked = uiState.stopAfterOneEp,
                            iconTint = Color(0xFF6366F1),
                            testTag = "settings_stop_one_ep_switch",
                            onCheckedChange = { viewModel.setStopAfterOneEp(it) }
                        )
                        SettingsDivider()
                        SettingsToggleRow(
                            icon = Icons.AutoMirrored.Filled.VolumeOff,
                            title = "Mute on Startup",
                            subtitle = "Begin video playback muted when opening the app",
                            checked = uiState.muteOnStartup,
                            iconTint = Color(0xFFE11D48),
                            onCheckedChange = { viewModel.setMuteOnStartup(it) }
                        )
                        SettingsDivider()
                        SettingsToggleRow(
                            icon = Icons.Default.PictureInPictureAlt,
                            title = "Picture-in-Picture",
                            subtitle = "Float video and ad breaks when switching apps",
                            checked = uiState.pictureInPictureEnabled,
                            iconTint = Color(0xFF0EA5E9),
                            testTag = "settings_pip_switch",
                            onCheckedChange = { viewModel.setPictureInPictureEnabled(it) }
                        )
                        SettingsDivider()
                        SettingsToggleRow(
                            icon = Icons.Default.NotificationsActive,
                            title = "Episode Release Alerts",
                            subtitle = "Notify when reminded dramas drop new episodes",
                            checked = uiState.episodeReleaseNotificationsEnabled,
                            iconTint = Color(0xFF8B5CF6),
                            testTag = "settings_release_alerts_switch",
                            onCheckedChange = { viewModel.setEpisodeReleaseNotificationsEnabled(it) }
                        )
                        SettingsDivider()
                        SettingsNavigationRow(
                            icon = Icons.Default.HealthAndSafety,
                            title = "System Health Check",
                            subtitle = "Test CDN mirror speed, failover nodes & local storage",
                            trailingText = when {
                                uiState.isRunningSystemHealthCheck -> "Testing..."
                                uiState.systemHealthReport?.allHealthy == true -> "All Good"
                                uiState.systemHealthReport != null -> "View"
                                else -> "Run"
                            },
                            trailingColor = if (uiState.systemHealthReport?.allHealthy == true) auraColors.success else auraColors.accent,
                            iconTint = Color(0xFF10B981),
                            testTag = "settings_system_health_button",
                            onClick = {
                                showHealthDialog = true
                                viewModel.runSystemHealthDiagnostics()
                            }
                        )
                    }
                }

                // 4. Storage & Cache (with collapsed Advanced Network & Cache drawer)
                item(key = "settings_storage") {
                    val hasMeasuredStorage = breakdown.freeStorageBytes >= 0L
                    val estCapacityEps = remember(breakdown.freeStorageBytes, uiState.downloadQuality, uiState.offlineEpisodes) {
                        if (breakdown.freeStorageBytes >= 0L) {
                            AuraRepository.calculateDownloadableEpisodeCount(
                                freeBytes = breakdown.freeStorageBytes,
                                quality = uiState.downloadQuality,
                                existingEpisodes = uiState.offlineEpisodes
                            )
                        } else {
                            null
                        }
                    }

                    SettingsSectionContainer(
                        title = "Storage & Cache",
                        subtitle = "Offline downloads remain protected when clearing cache"
                    ) {
                        SettingsStorageOverviewBar(
                            downloadsBytes = breakdown.offlineDownloadsBytes,
                            tempCacheBytes = totalTempCacheBytes,
                            freeBytes = breakdown.freeStorageBytes,
                            episodeCount = uiState.offlineEpisodes.size
                        )
                        SettingsFullDivider()
                        SettingsNavigationRow(
                            icon = Icons.Default.Folder,
                            title = "Saved Downloads",
                            subtitle = if (hasMeasuredStorage && estCapacityEps != null) {
                                "Protected · Room for approx. $estCapacityEps more eps"
                            } else {
                                "Protected offline library"
                            },
                            trailingText = formatBytes(breakdown.offlineDownloadsBytes),
                            testTag = "settings_storage_capacity_button",
                            onClick = { viewModel.pushSubScreen(SubScreen.Downloads(0)) }
                        )
                        SettingsDivider()
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(min = 60.dp)
                                .clickable { viewModel.runRamBoosterAndCachePurge(context) }
                                .padding(horizontal = 14.dp, vertical = 12.dp)
                                .testTag("clear_cache_button"),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            SettingsIconBadge(
                                icon = Icons.Default.CleaningServices,
                                tint = Color(0xFF0D9488),
                                containerColor = Color(0xFF0D9488).copy(alpha = 0.13f)
                            )
                            Spacer(modifier = Modifier.width(12.dp))
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = "Clear All Temp Cache",
                                    style = MaterialTheme.typography.titleSmall,
                                    fontWeight = FontWeight.SemiBold,
                                    color = auraColors.textPrimary
                                )
                                Text(
                                    text = if (totalTempCacheBytes > 0L) {
                                        "${formatBytes(totalTempCacheBytes)} reclaimable · Downloads stay safe"
                                    } else if (uiState.ramCacheFreedMb > 0f) {
                                        String.format(java.util.Locale.US, "Cleared %.1f MB · Downloads stay safe", uiState.ramCacheFreedMb)
                                    } else {
                                        "Frees temporary cache · Downloads stay safe"
                                    },
                                    style = MaterialTheme.typography.bodySmall,
                                    color = auraColors.textMuted,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                            Spacer(modifier = Modifier.width(10.dp))
                            Surface(
                                shape = RoundedCornerShape(50),
                                color = auraColors.accent
                            ) {
                                Text(
                                    text = "Clean All",
                                    style = MaterialTheme.typography.labelMedium,
                                    fontWeight = FontWeight.Bold,
                                    color = auraColors.onAccent,
                                    modifier = Modifier.padding(horizontal = 14.dp, vertical = 8.dp)
                                )
                            }
                        }
                        SettingsFullDivider()
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(min = 54.dp)
                                .clickable { showAdvancedSettings = !showAdvancedSettings }
                                .padding(horizontal = 14.dp, vertical = 10.dp)
                                .testTag("settings_advanced_toggle"),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(12.dp)
                        ) {
                            SettingsIconBadge(
                                icon = Icons.Default.Tune,
                                tint = Color(0xFF6366F1),
                                containerColor = Color(0xFF6366F1).copy(alpha = 0.13f)
                            )
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = "Advanced Network & Cache",
                                    style = MaterialTheme.typography.bodyMedium,
                                    fontWeight = FontWeight.SemiBold,
                                    color = auraColors.textPrimary
                                )
                                Text(
                                    text = if (showAdvancedSettings) {
                                        "Tap to hide network routing, download rules & cache buckets"
                                    } else {
                                        "Download rules, Wi-Fi routing & granular cache buckets"
                                    },
                                    style = MaterialTheme.typography.bodySmall,
                                    color = auraColors.textMuted,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                            Icon(
                                imageVector = if (showAdvancedSettings) Icons.Default.ExpandLess else Icons.Default.ExpandMore,
                                contentDescription = if (showAdvancedSettings) "Hide advanced settings" else "Show advanced settings",
                                tint = auraColors.textMuted,
                                modifier = Modifier.size(20.dp)
                            )
                        }

                        if (showAdvancedSettings) {
                            SettingsDivider()
                            SettingsToggleRow(
                                icon = Icons.Default.DownloadForOffline,
                                title = "Auto-Download Next",
                                subtitle = "Save the upcoming episode automatically on Wi-Fi",
                                checked = uiState.autoDownloadNext,
                                onCheckedChange = { viewModel.setAutoDownloadNext(it) }
                            )
                            SettingsDivider()
                            SettingsToggleRow(
                                icon = Icons.Default.Wifi,
                                title = "Wi-Fi Only Downloads",
                                subtitle = "Pause offline downloads on mobile data",
                                checked = uiState.wifiOnlyDownload,
                                onCheckedChange = { viewModel.setWifiOnlyDownload(it) }
                            )
                            SettingsDivider()
                            SettingsNavigationRow(
                                icon = Icons.Default.Notifications,
                                title = "Download Notifications",
                                subtitle = "Show progress alerts while saving episodes",
                                trailingText = if (notificationsGranted) "Allowed" else "Off",
                                trailingColor = if (notificationsGranted) auraColors.success else auraColors.warning,
                                statusDotColor = if (notificationsGranted) auraColors.success else auraColors.warning,
                                testTag = "settings_notification_perm_button",
                                onClick = { openNotificationSettings(context) }
                            )

                            if (!AuraSecurityGuard.isPublicRestrictedUi) {
                                val metrics = uiState.wifiMetrics
                                val activeBaseHost = remember(uiState.baseLineUrl) {
                                    AuraSecurityGuard.publicSafeNodeName(uiState.baseLineUrl)
                                }
                                val fastestProbe = remember(uiState.lineProbes, uiState.baseLineUrl) {
                                    uiState.lineProbes.firstOrNull { it.ok && it.url == uiState.baseLineUrl }
                                }
                                val linkSummary = remember(metrics) {
                                    buildString {
                                        append(metrics.transportLabel)
                                        if (metrics.frequencyLabel.isNotBlank()) {
                                            append(" · ")
                                            append(metrics.frequencyLabel)
                                        }
                                        if (metrics.linkSpeedMbps > 0) {
                                            append(" · ${metrics.linkSpeedMbps} Mbps")
                                        } else if (metrics.downstreamCapMbps > 0) {
                                            append(" · ~${metrics.downstreamCapMbps} Mbps")
                                        }
                                    }
                                }
                                val signalLabel = remember(metrics) {
                                    when {
                                        !metrics.isConnected -> "Offline"
                                        !metrics.isWifi -> if (metrics.turboLockHeld) "Turbo active" else "Standard"
                                        metrics.signalBars >= 4 -> "Excellent signal"
                                        metrics.signalBars == 3 -> "Strong signal"
                                        metrics.signalBars == 2 -> "Fair signal"
                                        metrics.signalBars == 1 -> "Weak signal"
                                        else -> "Connected"
                                    }
                                }

                                SettingsDivider()
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(horizontal = 14.dp, vertical = 12.dp)
                                        .testTag("settings_wifi_status_row"),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    SettingsIconBadge(
                                        icon = Icons.Default.Speed,
                                        tint = if (metrics.isConnected) auraColors.success else auraColors.textMuted,
                                        containerColor = if (metrics.isConnected) auraColors.success.copy(alpha = 0.13f) else auraColors.surface2
                                    )
                                    Spacer(modifier = Modifier.width(12.dp))
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text(
                                            text = linkSummary,
                                            style = MaterialTheme.typography.titleSmall,
                                            fontWeight = FontWeight.SemiBold,
                                            color = auraColors.textPrimary,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                        Text(
                                            text = signalLabel,
                                            style = MaterialTheme.typography.bodySmall,
                                            color = auraColors.textMuted
                                        )
                                    }
                                    Surface(
                                        shape = RoundedCornerShape(50),
                                        color = if (metrics.turboLockHeld || uiState.wifiTurboMode) auraColors.accentSoft else auraColors.surface2
                                    ) {
                                        Text(
                                            text = when {
                                                metrics.turboLockHeld -> "Turbo On"
                                                uiState.wifiTurboMode -> "Ready"
                                                else -> "Eco"
                                            },
                                            style = MaterialTheme.typography.labelSmall,
                                            fontWeight = FontWeight.Bold,
                                            color = if (metrics.turboLockHeld || uiState.wifiTurboMode) auraColors.accent else auraColors.textMuted,
                                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp)
                                        )
                                    }
                                }
                                SettingsDivider()
                                SettingsToggleRow(
                                    icon = Icons.Default.NetworkCheck,
                                    title = "Wi-Fi Max Speed Mode",
                                    subtitle = "Low-latency Wi-Fi lock, HTTP/2 pool, and multi-part downloads",
                                    checked = uiState.wifiTurboMode,
                                    testTag = "settings_wifi_turbo_switch",
                                    onCheckedChange = { viewModel.setWifiTurboMode(it) }
                                )
                                SettingsDivider()
                                SettingsToggleRow(
                                    icon = Icons.Default.AutoMode,
                                    title = "Auto-Select Fastest Mirror",
                                    subtitle = "Switch automatically to the lowest-latency server",
                                    checked = uiState.autoLine,
                                    testTag = "settings_auto_line_switch",
                                    onCheckedChange = { viewModel.setAutoLine(it) }
                                )
                                SettingsDivider()
                                SettingsNavigationRow(
                                    icon = Icons.Default.Dns,
                                    title = "Switch to Fastest Mirror",
                                    subtitle = "Test mirrors and switch now",
                                    trailingText = when {
                                        uiState.isProbingLines -> "Testing..."
                                        fastestProbe != null -> "${fastestProbe.name} (${fastestProbe.ms} ms)"
                                        else -> activeBaseHost
                                    },
                                    testTag = "settings_fastest_mirror_button",
                                    onClick = { viewModel.switchToFastestMirror() }
                                )
                                SettingsDivider()
                                SettingsCacheActionRow(
                                    icon = Icons.Default.VideoLibrary,
                                    title = "Video Pre-Buffer",
                                    subtitle = "Cap ${formatBytes(breakdown.videoPrebufferCapBytes)} · Instant episode start",
                                    sizeLabel = formatBytes(breakdown.videoPrebufferBytes),
                                    actionLabel = "Clear",
                                    testTag = "clear_video_prebuffer_button",
                                    onAction = { viewModel.clearVideoPrebufferCache(context) }
                                )
                                SettingsDivider()
                                SettingsCacheActionRow(
                                    icon = Icons.Default.Image,
                                    title = "Cover Image Cache",
                                    subtitle = "Cached posters for smooth scrolling",
                                    sizeLabel = formatBytes(breakdown.coverImageBytes),
                                    actionLabel = "Clear",
                                    testTag = "clear_cover_cache_button",
                                    onAction = { viewModel.clearCoverImageCache(context) }
                                )
                                SettingsDivider()
                                SettingsCacheActionRow(
                                    icon = Icons.Default.CloudDone,
                                    title = "API Metadata Cache",
                                    subtitle = "Cached feed lists and stream lookups",
                                    sizeLabel = "${breakdown.apiCacheEntries} items",
                                    actionLabel = "Clear",
                                    testTag = "clear_api_cache_button",
                                    onAction = { viewModel.clearApiMetadataCache(context) }
                                )
                            }
                        }
                    }
                }

                // 6. Updates & About
                item(key = "settings_about") {
                    val updateValueLabel = when {
                        updateState.isDownloading -> "Downloading ${updateState.downloadProgressPercent}%"
                        updateState.isChecking -> "Checking..."
                        availableUpdate != null && !updateState.downloadedApkPath.isNullOrBlank() -> "v${availableUpdate.versionName} ready"
                        availableUpdate != null -> "v${availableUpdate.versionName} available"
                        updateState.isUpToDate -> "Up to date"
                        else -> "v${BuildConfig.VERSION_NAME}"
                    }

                    SettingsSectionContainer(
                        title = "Updates & About",
                        subtitle = "App version, official store, and sharing"
                    ) {
                        SettingsNavigationRow(
                            icon = Icons.Default.SystemUpdate,
                            title = "App Updates",
                            subtitle = "Current version v${BuildConfig.VERSION_NAME}",
                            trailingText = updateValueLabel,
                            trailingColor = if (availableUpdate != null) auraColors.accent else auraColors.textSecondary,
                            statusDotColor = if (availableUpdate != null) auraColors.accent else null,
                            testTag = "check_updates_button",
                            onClick = {
                                if (availableUpdate != null) {
                                    showUpdateDialog = true
                                } else {
                                    openDialogAfterManualCheck = viewModel.checkForAppUpdate(manual = true)
                                }
                            }
                        )
                        SettingsDivider()
                        SettingsNavigationRow(
                            icon = Icons.Default.Public,
                            title = "Official Download Page",
                            subtitle = "aurastream-app-store.pages.dev/download/",
                            testTag = "official_store_button",
                            onClick = {
                                if (!AppUpdater.openOfficialDownloadPage(context)) {
                                    viewModel.showToast("Could not open browser")
                                }
                            }
                        )
                        SettingsDivider()
                        SettingsNavigationRow(
                            icon = Icons.Default.Share,
                            title = "Share AuraStream",
                            subtitle = "Send the official store link to friends",
                            testTag = "share_app_store_button",
                            onClick = {
                                if (!AppUpdater.shareOfficialAppStoreLink(context)) {
                                    viewModel.showToast("No share app available")
                                }
                            }
                        )
                        SettingsDivider()
                        SettingsNavigationRow(
                            icon = Icons.Default.Info,
                            title = "About AuraStream",
                            subtitle = if (AuraSecurityGuard.isPublicRestrictedUi) {
                                "Version ${BuildConfig.VERSION_NAME}"
                            } else {
                                "v${BuildConfig.VERSION_NAME} · ${AuraAdsManager.editionShortLabel()}"
                            },
                            testTag = "about_app_button",
                            onClick = { showAboutDialog = true }
                        )
                    }
                }



                if (AuraAdsManager.isAdsEnabled) {
                    item(key = "settings_banner_ad") {
                        AuraBannerAd(placementKey = "settings")
                    }
                }

                item(key = "settings_footer") {
                    Text(
                        text = stringResource(R.string.brand_attribution),
                        style = MaterialTheme.typography.bodySmall,
                        color = auraColors.textMuted,
                        textAlign = TextAlign.Center,
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(top = 4.dp, bottom = 8.dp)
                    )
                }
            }
        }
    }

    if (showAboutDialog) {
        SettingsAboutDialog(
            context = context,
            onDismiss = { showAboutDialog = false }
        )
    }

    if (showUpdateDialog && availableUpdate != null) {
        SettingsUpdateDialog(
            context = context,
            uiState = uiState,
            viewModel = viewModel,
            onDismiss = { showUpdateDialog = false }
        )
    }

    if (showHealthDialog) {
        AlertDialog(
            onDismissRequest = { showHealthDialog = false },
            containerColor = auraColors.surface1,
            titleContentColor = auraColors.textPrimary,
            textContentColor = auraColors.textSecondary,
            title = {
                Text(
                    text = "System Health Check",
                    fontWeight = FontWeight.Bold
                )
            },
            text = {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .verticalScroll(rememberScrollState())
                        .testTag("system_health_dialog"),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    if (uiState.isRunningSystemHealthCheck) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                            modifier = Modifier.padding(vertical = 8.dp)
                        ) {
                            CircularProgressIndicator(
                                color = auraColors.accent,
                                strokeWidth = 2.5.dp,
                                modifier = Modifier.size(20.dp)
                            )
                            Text(
                                text = "Running live CDN speed, mirror & local storage probes...",
                                style = MaterialTheme.typography.bodySmall,
                                color = auraColors.textSecondary
                            )
                        }
                    } else {
                        val items = uiState.systemHealthReport?.items.orEmpty()
                        if (items.isEmpty()) {
                            Text(
                                text = "No diagnostic results yet. Tap Re-test to probe mirrors and storage.",
                                style = MaterialTheme.typography.bodySmall,
                                color = auraColors.textSecondary,
                                modifier = Modifier.padding(vertical = 6.dp)
                            )
                        } else {
                            items.forEach { item ->
                                val dotColor = when (item.status) {
                                    HealthCheckStatus.PASS -> auraColors.success
                                    HealthCheckStatus.WARN -> auraColors.warning
                                    HealthCheckStatus.FAIL -> auraColors.danger
                                }
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clip(RoundedCornerShape(12.dp))
                                        .background(auraColors.surface2)
                                        .padding(10.dp),
                                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Box(
                                        modifier = Modifier
                                            .size(9.dp)
                                            .clip(CircleShape)
                                            .background(dotColor)
                                    )
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text(
                                            text = item.title,
                                            style = MaterialTheme.typography.labelLarge,
                                            fontWeight = FontWeight.Bold,
                                            color = auraColors.textPrimary
                                        )
                                        Text(
                                            text = item.detail,
                                            style = MaterialTheme.typography.bodySmall,
                                            color = auraColors.textSecondary
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(
                    onClick = { viewModel.runSystemHealthDiagnostics() },
                    enabled = !uiState.isRunningSystemHealthCheck,
                    modifier = Modifier.testTag("rerun_system_health_button")
                ) {
                    Text("Re-test", color = auraColors.accent, fontWeight = FontWeight.Bold)
                }
            },
            dismissButton = {
                TextButton(
                    onClick = { showHealthDialog = false },
                    modifier = Modifier.testTag("close_system_health_button")
                ) {
                    Text("Close", color = auraColors.textSecondary)
                }
            }
        )
    }
}

@Composable
private fun SettingsHeroOverviewCard(
    networkLabel: String,
    networkDotColor: Color,
    storageLabel: String,
    updateLabel: String,
    hasUpdate: Boolean,
    onOpenNetworkCheck: () -> Unit,
    onOpenDownloads: () -> Unit,
    onCheckUpdates: () -> Unit
) {
    val auraColors = LocalAuraColors.current
    Surface(
        shape = RoundedCornerShape(24.dp),
        color = auraColors.surface1,
        border = BorderStroke(1.dp, auraColors.accent.copy(alpha = 0.22f)),
        shadowElevation = if (auraColors.isDark) 0.dp else 4.dp,
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(modifier = Modifier.fillMaxWidth()) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(
                        Brush.linearGradient(
                            colors = listOf(auraColors.accent, Color(0xFF0EA5E9))
                        )
                    )
                    .padding(horizontal = 16.dp, vertical = 14.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                        modifier = Modifier.weight(1f)
                    ) {
                        Surface(
                            shape = RoundedCornerShape(13.dp),
                            color = Color.White,
                            modifier = Modifier.size(44.dp)
                        ) {
                            Image(
                                painter = painterResource(id = R.drawable.aura_logo),
                                contentDescription = "AuraStream",
                                modifier = Modifier
                                    .fillMaxSize()
                                    .clip(RoundedCornerShape(13.dp))
                            )
                        }
                        Column {
                            Text(
                                text = stringResource(R.string.app_name),
                                style = MaterialTheme.typography.titleMedium,
                                fontWeight = FontWeight.ExtraBold,
                                color = Color.White
                            )
                            Text(
                                text = if (AuraSecurityGuard.isPublicRestrictedUi) {
                                    "v${BuildConfig.VERSION_NAME} · Created by AAA"
                                } else {
                                    "v${BuildConfig.VERSION_NAME} · ${AuraAdsManager.editionShortLabel()}"
                                },
                                style = MaterialTheme.typography.bodySmall,
                                color = Color.White.copy(alpha = 0.88f)
                            )
                        }
                    }
                    if (hasUpdate) {
                        Surface(
                            onClick = onCheckUpdates,
                            shape = RoundedCornerShape(50),
                            color = Color.White,
                            modifier = Modifier.heightIn(min = 48.dp)
                        ) {
                            Box(
                                modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
                                contentAlignment = Alignment.Center
                            ) {
                                Text(
                                    text = "Update",
                                    style = MaterialTheme.typography.labelMedium,
                                    fontWeight = FontWeight.ExtraBold,
                                    color = auraColors.accent
                                )
                            }
                        }
                    }
                }
            }

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 14.dp, vertical = 14.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                HeroStatTile(
                    icon = Icons.Default.Speed,
                    label = "Network",
                    value = networkLabel,
                    dotColor = networkDotColor,
                    accentTint = Color(0xFF10B981),
                    onClick = onOpenNetworkCheck,
                    testTag = "settings_hero_network_tile",
                    modifier = Modifier.weight(1f)
                )
                HeroStatTile(
                    icon = Icons.Default.Storage,
                    label = "Storage",
                    value = storageLabel,
                    dotColor = auraColors.accent,
                    accentTint = auraColors.accent,
                    onClick = onOpenDownloads,
                    testTag = "settings_hero_storage_tile",
                    modifier = Modifier.weight(1f)
                )
                HeroStatTile(
                    icon = Icons.Default.SystemUpdate,
                    label = "Version",
                    value = updateLabel,
                    dotColor = if (hasUpdate) auraColors.accent else auraColors.success,
                    accentTint = Color(0xFF6366F1),
                    onClick = onCheckUpdates,
                    testTag = "settings_hero_update_tile",
                    modifier = Modifier.weight(1f)
                )
            }
        }
    }
}

@Composable
private fun HeroStatTile(
    icon: ImageVector,
    label: String,
    value: String,
    dotColor: Color,
    accentTint: Color,
    onClick: () -> Unit,
    testTag: String,
    modifier: Modifier = Modifier
) {
    val auraColors = LocalAuraColors.current
    Surface(
        onClick = onClick,
        shape = RoundedCornerShape(16.dp),
        color = if (auraColors.isDark) auraColors.surface2 else accentTint.copy(alpha = 0.08f),
        border = BorderStroke(0.75.dp, accentTint.copy(alpha = if (auraColors.isDark) 0.25f else 0.20f)),
        modifier = modifier
            .heightIn(min = 66.dp)
            .testTag(testTag)
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 10.dp, vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(5.dp)
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
                modifier = Modifier.fillMaxWidth()
            ) {
                Icon(
                    imageVector = icon,
                    contentDescription = null,
                    tint = accentTint,
                    modifier = Modifier.size(15.dp)
                )
                Box(
                    modifier = Modifier
                        .size(7.dp)
                        .clip(CircleShape)
                        .background(dotColor)
                )
            }
            Text(
                text = value,
                style = MaterialTheme.typography.labelLarge,
                fontWeight = FontWeight.Bold,
                color = auraColors.textPrimary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Text(
                text = label,
                style = MaterialTheme.typography.labelSmall,
                fontSize = 10.sp,
                color = auraColors.textMuted,
                maxLines = 1
            )
        }
    }
}

private fun isNotificationsPermissionGranted(context: android.content.Context): Boolean {
    return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
        ContextCompat.checkSelfPermission(
            context,
            Manifest.permission.POST_NOTIFICATIONS
        ) == PackageManager.PERMISSION_GRANTED
    } else {
        true
    }
}

private fun openNotificationSettings(context: android.content.Context) {
    val liveActivity = AppUpdater.findActivity(context)?.takeIf { !it.isFinishing && !it.isDestroyed }
    val launchCtx = liveActivity ?: context.applicationContext
    val needsNewTask = liveActivity == null
    val detailsIntent = Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS).apply {
        data = Uri.fromParts("package", launchCtx.packageName, null)
        if (needsNewTask) addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    }
    val primaryIntent = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
        Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).apply {
            putExtra(Settings.EXTRA_APP_PACKAGE, launchCtx.packageName)
            if (needsNewTask) addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
    } else {
        detailsIntent
    }
    runCatching { launchCtx.startActivity(primaryIntent) }
        .onFailure { runCatching { launchCtx.startActivity(detailsIntent) } }
}
