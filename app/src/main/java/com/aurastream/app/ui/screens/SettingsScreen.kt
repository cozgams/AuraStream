package com.aurastream.app.ui.screens

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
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
import androidx.core.content.ContextCompat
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
        mutableStateOf(
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                ContextCompat.checkSelfPermission(
                    context,
                    Manifest.permission.POST_NOTIFICATIONS
                ) == PackageManager.PERMISSION_GRANTED
            } else {
                true
            }
        )
    }
    LaunchedEffect(context, uiState.offlineEpisodes.size) {
        viewModel.refreshCacheBreakdown(context)
        viewModel.refreshWifiLinkMetrics()
    }

    DisposableEffect(lifecycleOwner, context) {
        val observer = androidx.lifecycle.LifecycleEventObserver { _, event ->
            if (event == androidx.lifecycle.Lifecycle.Event.ON_RESUME) {
                notificationsGranted = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    ContextCompat.checkSelfPermission(
                        context,
                        Manifest.permission.POST_NOTIFICATIONS
                    ) == PackageManager.PERMISSION_GRANTED
                } else {
                    true
                }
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

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(backgroundBrush)
            .statusBarsPadding()
            .navigationBarsPadding()
            .testTag("settings_screen_root")
    ) {
        SubScreenTopBar(
            title = "Settings",
            subtitle = "Appearance, downloads & storage",
            onBack = onBack
        )

        HorizontalDivider(color = auraColors.borderSubtle, thickness = 0.6.dp)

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
            verticalArrangement = Arrangement.spacedBy(18.dp)
        ) {
            // Section 1: Appearance
            item {
                SettingsGroupCard(icon = Icons.Default.Palette, header = "APPEARANCE") {
                    Column(modifier = Modifier.padding(horizontal = 14.dp, vertical = 12.dp)) {
                        Text(
                            text = "Theme",
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.SemiBold,
                            color = auraColors.textPrimary
                        )
                        Spacer(modifier = Modifier.height(8.dp))
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(10.dp))
                                .background(auraColors.surface2)
                                .padding(3.dp),
                            horizontalArrangement = Arrangement.spacedBy(4.dp)
                        ) {
                            ThemePreference.entries.forEach { pref ->
                                val selected = uiState.themePreference == pref
                                Box(
                                    modifier = Modifier
                                        .weight(1f)
                                        .heightIn(min = 48.dp)
                                        .clip(RoundedCornerShape(8.dp))
                                        .background(if (selected) auraColors.accent else Color.Transparent)
                                        .clickable { viewModel.setThemePreference(pref) }
                                        .padding(vertical = 8.dp)
                                        .testTag("theme_pref_${pref.name.lowercase()}"),
                                    contentAlignment = Alignment.Center
                                ) {
                                    Text(
                                        text = pref.label,
                                        style = MaterialTheme.typography.labelLarge,
                                        fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                                        color = if (selected) Color.White else auraColors.textSecondary
                                    )
                                }
                            }
                        }
                    }

                    GroupDivider()

                    Column(modifier = Modifier.padding(horizontal = 14.dp, vertical = 12.dp)) {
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
                            Text(
                                text = uiState.accentColor.label,
                                style = MaterialTheme.typography.bodySmall,
                                color = auraColors.textMuted
                            )
                        }
                        Spacer(modifier = Modifier.height(10.dp))
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween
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
                                        .clickable { viewModel.setAccentColor(accent) }
                                        .testTag("accent_swatch_${accent.id}"),
                                    contentAlignment = Alignment.Center
                                ) {
                                    Box(
                                        modifier = Modifier
                                            .size(36.dp)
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

            // Section 2: Playback & Downloads
            item {
                SettingsGroupCard(icon = Icons.Default.PlayCircleOutline, header = "PLAYBACK & DOWNLOADS") {
                    SettingsSwitchRow(
                        title = "Instant Episode Pre-Buffering",
                        subtitle = "Pre-buffer opening seconds of the next episode for instant start",
                        checked = uiState.nextEpisodePreload,
                        testTag = "settings_prebuffer_switch",
                        onCheckedChange = { viewModel.setNextEpisodePreload(it) }
                    )
                    GroupDivider()
                    SettingsSwitchRow(
                        title = "1-Episode Home Mode",
                        subtitle = "Stop after 1 episode per drama on Home and advance to the next series",
                        checked = uiState.stopAfterOneEp,
                        testTag = "settings_stop_one_ep_switch",
                        onCheckedChange = { viewModel.setStopAfterOneEp(it) }
                    )
                    GroupDivider()
                    SettingsSwitchRow(
                        title = "Mute on Startup",
                        subtitle = "Start feed playback muted",
                        checked = uiState.muteOnStartup,
                        onCheckedChange = { viewModel.setMuteOnStartup(it) }
                    )
                    GroupDivider()
                    SettingsSwitchRow(
                        title = "Auto-Download Next Episode",
                        subtitle = "Save the next episode automatically on Wi-Fi",
                        checked = uiState.autoDownloadNext,
                        onCheckedChange = { viewModel.setAutoDownloadNext(it) }
                    )
                    GroupDivider()
                    SettingsSwitchRow(
                        title = "Wi-Fi Only Downloads",
                        subtitle = "Pause downloads when mobile data is active",
                        checked = uiState.wifiOnlyDownload,
                        onCheckedChange = { viewModel.setWifiOnlyDownload(it) }
                    )
                    GroupDivider()
                    SettingsSwitchRow(
                        title = "Auto-Dub Downloads to English Voice",
                        subtitle = "Automatically replace foreign audio with synced multi-voice English dubbing after each download",
                        checked = uiState.autoDubOfflineVideos,
                        testTag = "settings_auto_dub_switch",
                        onCheckedChange = { viewModel.setAutoDubOfflineVideos(it) }
                    )
                }
            }

            // Section 2.2: Google AI Studio API Key Pool & Live Health Checker
            item {
                SettingsGroupCard(icon = Icons.Default.Key, header = "GOOGLE AI STUDIO API KEY POOL") {
                    com.aurastream.app.ui.components.AuraGeminiKeyPoolSection(
                        uiState = uiState,
                        viewModel = viewModel
                    )
                }
            }

            // Section 2.5: Network & Wi-Fi Speed (Personal Edition only — hidden from Public Edition)
            if (!com.aurastream.app.data.AuraSecurityGuard.isPublicRestrictedUi) {
                item {
                    val metrics = uiState.wifiMetrics
                    val activeBaseHost = remember(uiState.baseLineUrl) {
                        com.aurastream.app.data.AuraSecurityGuard.publicSafeNodeName(uiState.baseLineUrl)
                    }
                    val fastestProbe = remember(uiState.lineProbes, uiState.baseLineUrl) {
                        uiState.lineProbes.firstOrNull { it.ok && it.url == uiState.baseLineUrl }
                    }
                    val linkBadgeText = remember(metrics) {
                        buildString {
                            append(metrics.transportLabel)
                            if (metrics.frequencyLabel.isNotBlank()) {
                                append(" · ")
                                append(metrics.frequencyLabel)
                            }
                            if (metrics.linkSpeedMbps > 0) {
                                append(" · ")
                                append("${metrics.linkSpeedMbps} Mbps link")
                            } else if (metrics.downstreamCapMbps > 0) {
                                append(" · ")
                                append("~${metrics.downstreamCapMbps} Mbps cap")
                            }
                        }
                    }
                    val signalQualityLabel = remember(metrics) {
                        when {
                            !metrics.isConnected -> "Offline"
                            !metrics.isWifi -> if (metrics.turboLockHeld) "Turbo Pool Active" else "Standard"
                            metrics.signalBars >= 4 -> "Excellent signal"
                            metrics.signalBars == 3 -> "Strong signal"
                            metrics.signalBars == 2 -> "Fair signal"
                            metrics.signalBars == 1 -> "Weak signal"
                            else -> "Signal active"
                        }
                    }
                    SettingsGroupCard(icon = Icons.Default.Wifi, header = "NETWORK & WI-FI SPEED") {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 14.dp, vertical = 12.dp)
                                .testTag("settings_wifi_status_row")
                        ) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(
                                    text = "Live Network Link",
                                    style = MaterialTheme.typography.titleSmall,
                                    fontWeight = FontWeight.SemiBold,
                                    color = auraColors.textPrimary
                                )
                                Text(
                                    text = when {
                                        metrics.turboLockHeld -> "Low-Latency Active"
                                        uiState.wifiTurboMode -> "Turbo Ready"
                                        else -> "Power Saving"
                                    },
                                    fontFamily = JetBrainsMono,
                                    fontSize = 11.sp,
                                    fontWeight = FontWeight.Bold,
                                    color = if (metrics.turboLockHeld || uiState.wifiTurboMode) auraColors.accent else auraColors.textMuted
                                )
                            }
                            Spacer(modifier = Modifier.height(4.dp))
                            Text(
                                text = "$linkBadgeText · $signalQualityLabel",
                                style = MaterialTheme.typography.bodySmall,
                                fontWeight = FontWeight.Medium,
                                color = auraColors.textPrimary
                            )
                            Spacer(modifier = Modifier.height(3.dp))
                            Text(
                                text = "Saturates available Wi-Fi with HTTP/2 multiplexing, low-latency radio lock, and multi-stream downloads. Router/ISP speed caps remain external.",
                                style = MaterialTheme.typography.bodySmall,
                                color = auraColors.textMuted
                            )
                        }
                        GroupDivider()
                        SettingsSwitchRow(
                            title = "Wi-Fi Max Speed Mode",
                            subtitle = "Low-latency Wi-Fi lock, shared HTTP/2 pool, 4-part downloads & deeper pre-buffer",
                            checked = uiState.wifiTurboMode,
                            testTag = "settings_wifi_turbo_switch",
                            onCheckedChange = { viewModel.setWifiTurboMode(it) }
                        )
                        GroupDivider()
                        SettingsSwitchRow(
                            title = "Auto-Select Fastest Mirror",
                            subtitle = "Automatically fail over to the lowest-latency streaming server",
                            checked = uiState.autoLine,
                            testTag = "settings_auto_line_switch",
                            onCheckedChange = { viewModel.setAutoLine(it) }
                        )
                        GroupDivider()
                        SettingsDisclosureRow(
                            title = "Switch to Fastest Mirror",
                            value = when {
                                uiState.isProbingLines -> "Testing mirrors..."
                                fastestProbe != null -> "${fastestProbe.name} (${fastestProbe.ms} ms)"
                                else -> activeBaseHost
                            },
                            testTag = "settings_fastest_mirror_button",
                            onClick = { viewModel.switchToFastestMirror() }
                        )
                    }
                }
            }

            // Section 3: Storage & Cache Manager
            item {
                val breakdown = uiState.cacheBreakdown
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
                val totalTempCacheBytes = breakdown.videoPrebufferBytes + breakdown.coverImageBytes

                SettingsGroupCard(icon = Icons.Default.Storage, header = "STORAGE & CACHE MANAGER") {
                    SettingsDisclosureRow(
                        title = "Download Notifications",
                        value = if (notificationsGranted) "Allowed" else "Off",
                        testTag = "settings_notification_perm_button",
                        onClick = {
                            val detailsIntent = Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS).apply {
                                data = Uri.fromParts("package", context.packageName, null)
                                if (context !is android.app.Activity) addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                            }
                            val primaryIntent = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                                Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).apply {
                                    putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName)
                                    if (context !is android.app.Activity) addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                                }
                            } else {
                                detailsIntent
                            }
                            runCatching { context.startActivity(primaryIntent) }
                                .onFailure { runCatching { context.startActivity(detailsIntent) } }
                        }
                    )
                    GroupDivider()
                    val capacitySuffix = if (hasMeasuredStorage && estCapacityEps != null) {
                        "~$estCapacityEps free"
                    } else {
                        "Checking..."
                    }
                    SettingsDisclosureRow(
                        title = "Download Folder (Protected)",
                        value = "${formatBytes(breakdown.offlineDownloadsBytes)} · ${uiState.offlineEpisodes.size} eps · $capacitySuffix",
                        testTag = "settings_storage_capacity_button",
                        onClick = { viewModel.pushSubScreen(SubScreen.Downloads(0)) }
                    )
                    if (!com.aurastream.app.data.AuraSecurityGuard.isPublicRestrictedUi) {
                        GroupDivider()
                        CacheBucketRow(
                            title = "Video Pre-Buffer Cache",
                            subtitle = "Bounded cap: ${formatBytes(breakdown.videoPrebufferCapBytes)} · Instant episode startup",
                            sizeLabel = formatBytes(breakdown.videoPrebufferBytes),
                            actionLabel = "Clear",
                            testTag = "clear_video_prebuffer_button",
                            onAction = { viewModel.clearVideoPrebufferCache(context) }
                        )
                        GroupDivider()
                        CacheBucketRow(
                            title = "Cover Image Cache",
                            subtitle = "Decrypted drama posters stored for smooth scrolling",
                            sizeLabel = formatBytes(breakdown.coverImageBytes),
                            actionLabel = "Clear",
                            testTag = "clear_cover_cache_button",
                            onAction = { viewModel.clearCoverImageCache(context) }
                        )
                        GroupDivider()
                        CacheBucketRow(
                            title = "API Metadata Cache",
                            subtitle = "Cached feed lists and stream lookup responses",
                            sizeLabel = "${breakdown.apiCacheEntries} entries",
                            actionLabel = "Clear",
                            testTag = "clear_api_cache_button",
                            onAction = { viewModel.clearApiMetadataCache(context) }
                        )
                    }
                    GroupDivider()
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 48.dp)
                            .clickable { viewModel.runRamBoosterAndCachePurge(context) }
                            .padding(horizontal = 14.dp, vertical = 13.dp)
                            .testTag("clear_cache_button"),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = "Clear All Temp Cache",
                                style = MaterialTheme.typography.titleSmall,
                                fontWeight = FontWeight.SemiBold,
                                color = auraColors.textPrimary
                            )
                            Text(
                                text = if (totalTempCacheBytes > 0L) {
                                    "${formatBytes(totalTempCacheBytes)} temporary cache · Offline downloads stay safe"
                                } else if (uiState.ramCacheFreedMb > 0f) {
                                    String.format(java.util.Locale.US, "Last cleared %.1f MB · Offline downloads stay safe", uiState.ramCacheFreedMb)
                                } else {
                                    "Clears temporary cache · Offline downloads stay safe"
                                },
                                style = MaterialTheme.typography.bodySmall,
                                color = auraColors.textMuted
                            )
                        }
                        Spacer(modifier = Modifier.width(10.dp))
                        Box(
                            modifier = Modifier
                                .clip(RoundedCornerShape(50))
                                .background(auraColors.accent)
                                .padding(horizontal = 14.dp, vertical = 7.dp)
                        ) {
                            Text(
                                text = "Clean All",
                                style = MaterialTheme.typography.labelLarge,
                                fontWeight = FontWeight.Bold,
                                color = Color.White
                            )
                        }
                    }
                }
            }

            // Section 4: About & Updates
            item {
                val updateState = uiState.appUpdateState
                val availableUpdate = updateState.availableUpdate
                val updateValueLabel = when {
                    updateState.isDownloading -> "Downloading ${updateState.downloadProgressPercent}%"
                    updateState.isChecking -> "Checking..."
                    availableUpdate != null && !updateState.downloadedApkPath.isNullOrBlank() -> "v${availableUpdate.versionName} ready"
                    availableUpdate != null -> "v${availableUpdate.versionName} available"
                    updateState.isUpToDate -> "Up to date · v${BuildConfig.VERSION_NAME}"
                    else -> "v${BuildConfig.VERSION_NAME}"
                }
                SettingsGroupCard(icon = Icons.Default.Info, header = "ABOUT") {
                    SettingsDisclosureRow(
                        title = "App Updates",
                        value = updateValueLabel,
                        testTag = "check_updates_button",
                        onClick = {
                            if (availableUpdate != null) {
                                showUpdateDialog = true
                            } else {
                                openDialogAfterManualCheck = viewModel.checkForAppUpdate(manual = true)
                            }
                        }
                    )
                    GroupDivider()
                    SettingsDisclosureRow(
                        title = "Official Download Page",
                        value = "aurastream-app-store.pages.dev/download/",
                        testTag = "official_store_button",
                        onClick = {
                            if (!com.aurastream.app.data.AppUpdater.openOfficialDownloadPage(context)) {
                                viewModel.showToast("Could not open browser")
                            }
                        }
                    )
                    GroupDivider()
                    SettingsDisclosureRow(
                        title = "Share AuraStream",
                        value = "Send official store link",
                        testTag = "share_app_store_button",
                        onClick = {
                            if (!com.aurastream.app.data.AppUpdater.shareOfficialAppStoreLink(context)) {
                                viewModel.showToast("No share app available")
                            }
                        }
                    )
                    GroupDivider()
                    SettingsDisclosureRow(
                        title = "About AuraStream",
                        value = if (com.aurastream.app.data.AuraSecurityGuard.isPublicRestrictedUi) {
                            "v${BuildConfig.VERSION_NAME}"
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

            item {
                Text(
                    text = "This App Created by AAA. All rights reserved.",
                    style = MaterialTheme.typography.bodySmall,
                    color = auraColors.textMuted,
                    textAlign = TextAlign.Center,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(top = 6.dp)
                )
            }
        }
        }
    }

    if (showAboutDialog) {
        AlertDialog(
            onDismissRequest = { showAboutDialog = false },
            title = {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Image(
                        painter = painterResource(id = R.drawable.aura_logo),
                        contentDescription = "AuraStream",
                        modifier = Modifier
                            .size(34.dp)
                            .clip(RoundedCornerShape(8.dp))
                    )
                    Spacer(modifier = Modifier.width(10.dp))
                    Text("AuraStream")
                }
            },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        text = "AuraStream v${BuildConfig.VERSION_NAME} · Created by AAA",
                        style = MaterialTheme.typography.titleSmall,
                        color = auraColors.accent
                    )
                    Text(
                        text = "${AuraAdsManager.editionBadgeLabel()} · ${BuildConfig.APPLICATION_ID}",
                        style = MaterialTheme.typography.labelMedium,
                        color = auraColors.textSecondary
                    )
                    Text(
                        text = "Official Download: ${com.aurastream.app.data.AppUpdater.OFFICIAL_DOWNLOAD_PAGE_URL}",
                        style = MaterialTheme.typography.labelSmall,
                        color = auraColors.textMuted
                    )
                    if (AuraAdsManager.isAdsEnabled) {
                        Text(
                            text = "Ad Status: ${AuraAdsManager.adMobDiagnosticsSummary()}",
                            style = MaterialTheme.typography.labelSmall,
                            color = auraColors.textMuted
                        )
                    }
                    Text(
                        text = "This App Created by AAA. All rights reserved.",
                        style = MaterialTheme.typography.bodySmall
                    )
                }
            },
            confirmButton = {
                Button(onClick = { showAboutDialog = false }) { Text("OK") }
            },
            dismissButton = {
                TextButton(
                    onClick = {
                        showAboutDialog = false
                        com.aurastream.app.data.AppUpdater.openOfficialDownloadPage(context)
                    },
                    modifier = Modifier
                        .heightIn(min = 48.dp)
                        .testTag("about_visit_store_button")
                ) {
                    Text("Visit Store")
                }
            }
        )
    }

    val dialogUpdate = uiState.appUpdateState.availableUpdate
    if (showUpdateDialog && dialogUpdate != null) {
        val updateState = uiState.appUpdateState
        val isReadyToInstall = !updateState.downloadedApkPath.isNullOrBlank() && !updateState.isDownloading
        AlertDialog(
            onDismissRequest = { if (!updateState.isDownloading) showUpdateDialog = false },
            title = {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(
                        imageVector = Icons.Default.SystemUpdate,
                        contentDescription = null,
                        tint = auraColors.accent,
                        modifier = Modifier.size(22.dp)
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Text("AuraStream v${dialogUpdate.versionName}")
                }
            },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text(
                        text = buildString {
                            append("Current: v${BuildConfig.VERSION_NAME}")
                            if (dialogUpdate.sizeBytes > 0L) {
                                append(" · Size: ${formatBytes(dialogUpdate.sizeBytes)}")
                            }
                        },
                        style = MaterialTheme.typography.labelMedium,
                        color = auraColors.textMuted
                    )
                    Text(
                        text = dialogUpdate.releaseNotes,
                        style = MaterialTheme.typography.bodySmall,
                        color = auraColors.textPrimary
                    )
                    if (updateState.isDownloading) {
                        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            LinearProgressIndicator(
                                progress = { (updateState.downloadProgressPercent / 100f).coerceIn(0f, 1f) },
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(6.dp)
                                    .clip(RoundedCornerShape(50)),
                                color = auraColors.accent,
                                trackColor = auraColors.surface3
                            )
                            Text(
                                text = "Downloading ${updateState.downloadProgressPercent}% (${formatBytes(updateState.downloadedBytes)})",
                                style = MaterialTheme.typography.labelSmall,
                                color = auraColors.textMuted
                            )
                        }
                    } else if (updateState.needsInstallPermission) {
                        Text(
                            text = "Enable 'Install unknown apps' for AuraStream, then tap Install Update.",
                            style = MaterialTheme.typography.bodySmall,
                            color = auraColors.accent
                        )
                    } else if (!updateState.errorMessage.isNullOrBlank()) {
                        Text(
                            text = updateState.errorMessage,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.error
                        )
                    }
                }
            },
            confirmButton = {
                if (updateState.isDownloading) {
                    OutlinedButton(
                        onClick = { viewModel.cancelAppUpdateDownload() },
                        modifier = Modifier
                            .heightIn(min = 48.dp)
                            .testTag("settings_update_cancel_button")
                    ) {
                        Text("Cancel")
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
                        modifier = Modifier
                            .heightIn(min = 48.dp)
                            .testTag("settings_update_install_button")
                    ) {
                        Text(if (isReadyToInstall) "Install Update" else "Download & Install")
                    }
                }
            },
            dismissButton = {
                if (!updateState.isDownloading) {
                    Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                        TextButton(
                            onClick = {
                                com.aurastream.app.data.AppUpdater.openOfficialDownloadPage(context)
                            },
                            modifier = Modifier
                                .heightIn(min = 48.dp)
                                .testTag("settings_update_store_button")
                        ) {
                            Text("Store Page")
                        }
                        TextButton(
                            onClick = { showUpdateDialog = false },
                            modifier = Modifier.heightIn(min = 48.dp)
                        ) {
                            Text("Later")
                        }
                    }
                }
            }
        )
    }
}

@Composable
private fun SettingsGroupCard(
    icon: ImageVector,
    header: String,
    content: @Composable ColumnScope.() -> Unit
) {
    val auraColors = LocalAuraColors.current
    Column(modifier = Modifier.fillMaxWidth()) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.padding(start = 6.dp, bottom = 8.dp)
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = auraColors.accent,
                modifier = Modifier.size(14.dp)
            )
            Spacer(modifier = Modifier.width(6.dp))
            Text(
                text = header,
                style = MaterialTheme.typography.labelLarge,
                fontSize = 11.5.sp,
                fontWeight = FontWeight.Bold,
                letterSpacing = 0.8.sp,
                color = auraColors.textMuted
            )
        }
        Surface(
            shape = RoundedCornerShape(18.dp),
            color = auraColors.surface1,
            shadowElevation = if (auraColors.isDark) 0.dp else 2.dp,
            border = androidx.compose.foundation.BorderStroke(0.8.dp, auraColors.borderSubtle),
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(modifier = Modifier.fillMaxWidth()) {
                content()
            }
        }
    }
}

@Composable
private fun GroupDivider() {
    val auraColors = LocalAuraColors.current
    HorizontalDivider(
        modifier = Modifier.padding(start = 14.dp),
        color = auraColors.borderSubtle,
        thickness = 0.6.dp
    )
}

@Composable
private fun SettingsSwitchRow(
    title: String,
    subtitle: String,
    checked: Boolean,
    testTag: String? = null,
    onCheckedChange: (Boolean) -> Unit
) {
    val auraColors = LocalAuraColors.current
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 48.dp)
            .clickable { onCheckedChange(!checked) }
            .padding(horizontal = 14.dp, vertical = 11.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = title,
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.SemiBold,
                color = auraColors.textPrimary
            )
            Text(
                text = subtitle,
                style = MaterialTheme.typography.bodySmall,
                color = auraColors.textMuted
            )
        }
        Spacer(modifier = Modifier.width(12.dp))
        Switch(
            checked = checked,
            onCheckedChange = onCheckedChange,
            modifier = if (testTag != null) Modifier.testTag(testTag) else Modifier,
            colors = SwitchDefaults.colors(
                checkedThumbColor = Color.White,
                checkedTrackColor = auraColors.accent,
                checkedBorderColor = auraColors.accent,
                uncheckedThumbColor = auraColors.textMuted,
                uncheckedTrackColor = auraColors.surface3,
                uncheckedBorderColor = auraColors.borderSubtle
            )
        )
    }
}

@Composable
private fun CacheBucketRow(
    title: String,
    subtitle: String,
    sizeLabel: String,
    actionLabel: String,
    testTag: String,
    onAction: () -> Unit
) {
    val auraColors = LocalAuraColors.current
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 14.dp, vertical = 11.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Text(
                    text = title,
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold,
                    color = auraColors.textPrimary
                )
                Text(
                    text = sizeLabel,
                    fontFamily = JetBrainsMono,
                    fontSize = 11.sp,
                    fontWeight = FontWeight.Bold,
                    color = auraColors.accent
                )
            }
            Spacer(modifier = Modifier.height(2.dp))
            Text(
                text = subtitle,
                style = MaterialTheme.typography.bodySmall,
                color = auraColors.textMuted
            )
        }
        Spacer(modifier = Modifier.width(10.dp))
        Box(
            modifier = Modifier
                .defaultMinSize(minWidth = 56.dp, minHeight = 48.dp)
                .clip(RoundedCornerShape(50))
                .background(auraColors.accentSoft)
                .clickable(onClick = onAction)
                .padding(horizontal = 14.dp, vertical = 8.dp)
                .testTag(testTag),
            contentAlignment = Alignment.Center
        ) {
            Text(
                text = actionLabel,
                style = MaterialTheme.typography.labelMedium,
                fontWeight = FontWeight.Bold,
                color = auraColors.accent
            )
        }
    }
}

@Composable
private fun SettingsDisclosureRow(
    title: String,
    value: String,
    testTag: String,
    onClick: () -> Unit
) {
    val auraColors = LocalAuraColors.current
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 48.dp)
            .clickable(onClick = onClick)
            .padding(horizontal = 14.dp, vertical = 14.dp)
            .testTag(testTag),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        Text(
            text = title,
            style = MaterialTheme.typography.titleSmall,
            fontWeight = FontWeight.SemiBold,
            color = auraColors.textPrimary,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f)
        )
        Spacer(modifier = Modifier.width(10.dp))
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.widthIn(max = 200.dp)
        ) {
            Text(
                text = value,
                style = MaterialTheme.typography.bodySmall,
                color = auraColors.textMuted,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f, fill = false)
            )
            Spacer(modifier = Modifier.width(4.dp))
            Icon(
                imageVector = Icons.AutoMirrored.Filled.KeyboardArrowRight,
                contentDescription = null,
                tint = auraColors.textMuted,
                modifier = Modifier.size(18.dp)
            )
        }
    }
}
