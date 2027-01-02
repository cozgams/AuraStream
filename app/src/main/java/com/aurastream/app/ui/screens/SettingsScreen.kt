package com.aurastream.app.ui.screens

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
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
import androidx.compose.material.icons.automirrored.filled.HelpOutline
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.automirrored.filled.VolumeOff
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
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
import com.aurastream.app.ui.components.formatCountLabel
import com.aurastream.app.ui.components.rememberPreservedLazyListState
import com.aurastream.app.ui.theme.JetBrainsMono
import com.aurastream.app.ui.theme.LocalAuraColors

import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.Locale

@Composable
fun SettingsScreen(
    uiState: AuraUiState,
    viewModel: AuraViewModel,
    onBack: () -> Unit,
    onLockAppNow: () -> Unit = {}
) {
    val auraColors = LocalAuraColors.current
    val context = LocalContext.current
    var showAboutDialog by remember { mutableStateOf(false) }
    var showUpdateDialog by remember { mutableStateOf(false) }
    var showHealthDialog by remember { mutableStateOf(false) }
    var showApiKeySheet by remember { mutableStateOf(false) }
    var showCcHubSheet by remember { mutableStateOf(false) }
    var showFeedPrefsSheet by remember { mutableStateOf(false) }
    var showAdvancedSettings by remember { mutableStateOf(false) }
    var openDialogAfterManualCheck by remember { mutableStateOf(false) }
    val apiKeyPool by viewModel.apiKeyPoolState.collectAsStateWithLifecycle()

    val lockManager = remember(context) { AppLockManager(context) }
    var lockConfig by remember(lockManager) { mutableStateOf(lockManager.loadConfig()) }
    var phoneSecurity by remember(lockManager) { mutableStateOf(lockManager.sensePhoneSecurityStatus()) }
    var showPinDialog by rememberSaveable { mutableStateOf(false) }
    var pinDraftNew by rememberSaveable { mutableStateOf("") }
    var pinDraftConfirm by rememberSaveable { mutableStateOf("") }
    var pinDraftTargetLen by rememberSaveable { mutableIntStateOf(if (lockConfig.pinLength == 6) 6 else 4) }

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
                lockConfig = lockManager.loadConfig()
                phoneSecurity = lockManager.sensePhoneSecurityStatus()
                viewModel.refreshInstallPermissionState(context)
                viewModel.refreshCacheBreakdown(context)
                viewModel.refreshWifiLinkMetrics()
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    val backgroundBrush = remember(auraColors.topGlow, auraColors.background, auraColors.canvas) {
        Brush.verticalGradient(
            listOf(auraColors.topGlow, auraColors.background, auraColors.canvas)
        )
    }

    val isPublicUi = com.aurastream.app.data.AuraSecurityGuard.isPublicRestrictedUi
    val networkHeroLabel = when {
        uiState.isRunningSystemHealthCheck -> "Testing..."
        isPublicUi -> "Public"
        uiState.wifiTurboMode -> "Turbo CDN"
        else -> "Auto CDN"
    }
    val networkDotColor = if (uiState.isRunningSystemHealthCheck) auraColors.accent else auraColors.success

    val breakdown = uiState.cacheBreakdown
    val totalTempCacheBytes = breakdown.videoPrebufferBytes + breakdown.subtitleCacheBytes + breakdown.coverImageBytes
    val totalUsedBytes = breakdown.offlineDownloadsBytes + totalTempCacheBytes
    val updateState = uiState.appUpdateState
    val availableUpdate = updateState.availableUpdate

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(backgroundBrush)
            .statusBarsPadding()
            .displayCutoutPadding()
            .navigationBarsPadding()
            .testTag("settings_screen_root")
    ) {
        SubScreenTopBar(
            title = stringResource(R.string.settings_title),
            subtitle = "Customize appearance, playback & storage",
            onBack = onBack
        )

        HorizontalDivider(color = auraColors.borderAlpha(0.65f), thickness = 0.6.dp)

        Box(
            modifier = Modifier.fillMaxSize(),
            contentAlignment = Alignment.TopCenter
        ) {
            val settingsListState = rememberPreservedLazyListState("sub:settings")
            LazyColumn(
                state = settingsListState,
                modifier = Modifier
                    .widthIn(max = 640.dp)
                    .fillMaxSize()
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

                // 0. Member Account & Cloud Sync
                val settingsMemberId = uiState.userId.ifBlank { uiState.userProfile?.userId.orEmpty() }
                if (settingsMemberId.isNotBlank() || uiState.authMode == com.aurastream.app.data.AuthMode.GOOGLE) {
                    item(key = "settings_account_identity") {
                        SettingsSectionContainer(
                            title = "Account & Cloud Sync",
                            subtitle = if (uiState.authMode == com.aurastream.app.data.AuthMode.GOOGLE) {
                                "Member ID and cross-device Firestore backup"
                            } else {
                                "Member ID for your local device vault"
                            }
                        ) {
                            if (settingsMemberId.isNotBlank()) {
                                SettingsNavigationRow(
                                    icon = Icons.Default.Badge,
                                    title = "AuraStream User ID",
                                    subtitle = "Tap to copy your permanent member ID",
                                    trailingText = settingsMemberId,
                                    trailingColor = auraColors.accent,
                                    iconTint = auraColors.accent,
                                    testTag = "settings_copy_user_id_row",
                                    onClick = {
                                        runCatching {
                                            val cm = context.getSystemService(android.content.Context.CLIPBOARD_SERVICE) as? android.content.ClipboardManager
                                            cm?.setPrimaryClip(android.content.ClipData.newPlainText("User ID", settingsMemberId))
                                        }
                                        viewModel.showToast("User ID copied: $settingsMemberId")
                                    }
                                )
                            }
                            if (uiState.authMode == com.aurastream.app.data.AuthMode.GOOGLE) {
                                if (settingsMemberId.isNotBlank()) SettingsDivider()
                                SettingsNavigationRow(
                                    icon = Icons.Default.CloudDone,
                                    title = "Cloud Sync",
                                    subtitle = if (uiState.isCloudSyncActive) {
                                        "Settings, feed filters, library & keys synced"
                                    } else {
                                        "Tap to sync settings and library now"
                                    },
                                    trailingText = if (uiState.isManualCloudSyncing) "Syncing..." else "Sync Now",
                                    trailingColor = if (uiState.isCloudSyncActive) auraColors.success else auraColors.accent,
                                    statusDotColor = if (uiState.isCloudSyncActive) auraColors.success else auraColors.warning,
                                    iconTint = auraColors.success,
                                    testTag = "settings_cloud_sync_now_row",
                                    onClick = { viewModel.triggerManualCloudSync() }
                                )
                            }
                        }
                    }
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
                                    Surface(
                                        onClick = { viewModel.setThemePreference(pref) },
                                        shape = RoundedCornerShape(10.dp),
                                        color = if (selected) {
                                            if (auraColors.isDark) auraColors.accent else Color.White
                                        } else {
                                            Color.Transparent
                                        },
                                        shadowElevation = if (selected && !auraColors.isDark) 1.5.dp else 0.dp,
                                        modifier = Modifier
                                            .weight(1f)
                                            .heightIn(min = 48.dp)
                                            .testTag("theme_pref_${pref.name.lowercase(Locale.ROOT)}")
                                    ) {
                                        Box(
                                            contentAlignment = Alignment.Center,
                                            modifier = Modifier.padding(horizontal = 6.dp, vertical = 8.dp)
                                        ) {
                                            Row(
                                                verticalAlignment = Alignment.CenterVertically,
                                                horizontalArrangement = Arrangement.spacedBy(5.dp)
                                            ) {
                                                Icon(
                                                    imageVector = prefIcon,
                                                    contentDescription = null,
                                                    tint = when {
                                                        selected && auraColors.isDark -> auraColors.onAccent
                                                        selected -> auraColors.accent
                                                        else -> auraColors.textSecondary
                                                    },
                                                    modifier = Modifier.size(15.dp)
                                                )
                                                Text(
                                                    text = pref.label,
                                                    style = MaterialTheme.typography.labelLarge,
                                                    fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                                                    color = when {
                                                        selected && auraColors.isDark -> auraColors.onAccent
                                                        selected -> auraColors.accent
                                                        else -> auraColors.textSecondary
                                                    },
                                                    maxLines = 1
                                                )
                                            }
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
                                                .size(42.dp)
                                                .clip(CircleShape)
                                                .border(
                                                    width = if (isSelected) 2.dp else 0.dp,
                                                    color = if (isSelected) swatchColor else Color.Transparent,
                                                    shape = CircleShape
                                                )
                                                .padding(3.5.dp)
                                                .clip(CircleShape)
                                                .background(swatchColor)
                                                .border(
                                                    width = if (isSelected) 0.dp else 0.8.dp,
                                                    color = if (isSelected) Color.Transparent else auraColors.borderAlpha(0.9f),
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

                // 2. Feed Preferences
                item(key = "settings_feed_preferences") {
                    val mutedCount = uiState.hiddenTags.size
                    val dismissedCount = uiState.dismissedVideoIds.size
                    val hiddenSummarySubtitle = when {
                        mutedCount > 0 && dismissedCount > 0 ->
                            "$mutedCount muted ${if (mutedCount == 1) "tag" else "tags"} · $dismissedCount hidden ${if (dismissedCount == 1) "video" else "videos"}"
                        mutedCount > 0 ->
                            uiState.hiddenTags
                                .take(3)
                                .joinToString(", ") { FeedContentFilter.displayLabelForCanonicalTag(it) }
                                .let { preview -> if (mutedCount > 3) "$preview +${mutedCount - 3}" else "Muted: $preview" }
                        dismissedCount > 0 ->
                            "$dismissedCount hidden via Not Interested · Tap to manage"
                        else ->
                            "Mute tags & manage hidden videos"
                    }
                    val hiddenTrailing = when {
                        mutedCount > 0 -> "$mutedCount Muted"
                        dismissedCount > 0 -> "$dismissedCount Hidden"
                        else -> "Manage"
                    }
                    SettingsSectionContainer(
                        title = "Feed Preferences",
                        subtitle = "Control genre visibility, muted tags & recommendations"
                    ) {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 14.dp, vertical = 14.dp),
                            verticalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(
                                    text = "Boys' Love (BL) Visibility",
                                    style = MaterialTheme.typography.titleSmall,
                                    fontWeight = FontWeight.SemiBold,
                                    color = auraColors.textPrimary
                                )
                                Surface(
                                    shape = RoundedCornerShape(50),
                                    color = if (uiState.blContentMode == BlContentMode.OFF) auraColors.surface2 else auraColors.accentSoft
                                ) {
                                    Text(
                                        text = uiState.blContentMode.label,
                                        style = MaterialTheme.typography.labelSmall,
                                        fontWeight = FontWeight.Bold,
                                        color = if (uiState.blContentMode == BlContentMode.OFF) auraColors.textMuted else auraColors.accent,
                                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp)
                                    )
                                }
                            }
                            BlVisibilitySegmentedControl(
                                selectedMode = uiState.blContentMode,
                                onSelectMode = { viewModel.setBlContentMode(it) }
                            )
                            Text(
                                text = blModeSummaryDescription(uiState.blContentMode),
                                style = MaterialTheme.typography.bodySmall,
                                color = auraColors.textSecondary,
                                lineHeight = 17.sp
                            )
                        }
                        SettingsDivider()
                        SettingsNavigationRow(
                            icon = Icons.Default.FilterList,
                            title = "Hidden Genres & Signals",
                            subtitle = hiddenSummarySubtitle,
                            trailingText = hiddenTrailing,
                            trailingColor = if (mutedCount > 0 || dismissedCount > 0) auraColors.accent else auraColors.textMuted,
                            iconTint = Color(0xFFF59E0B),
                            testTag = "settings_feed_preferences_manage_row",
                            onClick = { showFeedPrefsSheet = true }
                        )
                    }
                }

                // 3. Playback & Diagnostics
                item(key = "settings_playback") {
                    SettingsSectionContainer(
                        title = "Playback & Diagnostics",
                        subtitle = "Feed behavior, instant start preferences & health check"
                    ) {
                        SettingsToggleRow(
                            icon = Icons.Default.ClosedCaption,
                            title = "English Closed Captions (CC)",
                            subtitle = "Auto-detect spoken language & sync English captions",
                            checked = uiState.ccEnabled,
                            iconTint = Color(0xFF06B6D4),
                            testTag = "settings_cc_switch",
                            onCheckedChange = { viewModel.setCcEnabled(it) }
                        )
                        if (uiState.ccEnabled) {
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(start = 16.dp, end = 16.dp, bottom = 14.dp),
                                verticalArrangement = Arrangement.spacedBy(10.dp)
                            ) {
                                // Live caption preview matching the exact broadcast player renderer (tap to open CC Layout Studio)
                                Box(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clip(RoundedCornerShape(14.dp))
                                        .background(
                                            Brush.linearGradient(
                                                listOf(Color(0xFF121826), Color(0xFF1E293B), Color(0xFF0F172A))
                                            )
                                        )
                                        .border(0.8.dp, auraColors.borderSubtle, RoundedCornerShape(14.dp))
                                        .clickable { viewModel.openCcLayoutEditor() }
                                        .padding(horizontal = 14.dp, vertical = 14.dp)
                                        .testTag("settings_cc_live_preview"),
                                    contentAlignment = Alignment.Center
                                ) {
                                    com.aurastream.app.ui.components.SubtitleCueSurface(
                                        text = "Stay right here.\nI will be back soon.",
                                        ccTextScale = uiState.ccTextScale,
                                        ccStyle = uiState.ccStyle,
                                        ccBgOpacity = uiState.ccBgOpacity,
                                        cinemaShadow = androidx.compose.ui.graphics.Shadow(
                                            color = Color(0xCC000000),
                                            offset = androidx.compose.ui.geometry.Offset(0f, 1.5f),
                                            blurRadius = 5f
                                        ),
                                        maxLines = 2
                                    )
                                }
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
                                            .background(auraColors.surface2)
                                            .padding(3.dp),
                                        horizontalArrangement = Arrangement.spacedBy(3.dp)
                                    ) {
                                        CcStyle.entries.forEach { styleOption ->
                                            val selected = uiState.ccStyle == styleOption
                                            Surface(
                                                onClick = { viewModel.setCcStyle(styleOption) },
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
                                                    .testTag("settings_cc_style_${styleOption.name.lowercase(Locale.ROOT)}")
                                            ) {
                                                Box(contentAlignment = Alignment.Center) {
                                                    Text(
                                                        text = styleOption.label,
                                                        fontSize = 12.sp,
                                                        fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                                                        color = when {
                                                            selected && auraColors.isDark -> auraColors.onAccent
                                                            selected -> auraColors.accent
                                                            else -> auraColors.textSecondary
                                                        },
                                                        maxLines = 1
                                                    )
                                                }
                                            }
                                        }
                                    }
                                }
                                val isCustomCcLayout = com.aurastream.app.ui.AuraCcAndPlaybackSupport.isCustomCcLayout(uiState)
                                Surface(
                                    shape = RoundedCornerShape(14.dp),
                                    color = auraColors.accentSoft,
                                    border = androidx.compose.foundation.BorderStroke(
                                        0.8.dp,
                                        auraColors.accent.copy(alpha = 0.35f)
                                    ),
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .heightIn(min = 52.dp)
                                ) {
                                    Row(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .padding(start = 14.dp, end = if (isCustomCcLayout) 4.dp else 14.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(4.dp)
                                    ) {
                                        Row(
                                            modifier = Modifier
                                                .weight(1f)
                                                .heightIn(min = 52.dp)
                                                .clickable { viewModel.openCcLayoutEditor() }
                                                .padding(vertical = 10.dp)
                                                .testTag("settings_cc_edit_layout"),
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.spacedBy(10.dp)
                                        ) {
                                            Icon(
                                                imageVector = Icons.Default.Tune,
                                                contentDescription = androidx.compose.ui.res.stringResource(com.aurastream.app.R.string.cc_edit_layout),
                                                tint = auraColors.accent,
                                                modifier = Modifier.size(20.dp)
                                            )
                                            Column(modifier = Modifier.weight(1f)) {
                                                Text(
                                                    text = androidx.compose.ui.res.stringResource(com.aurastream.app.R.string.cc_edit_layout),
                                                    fontSize = 13.5.sp,
                                                    fontWeight = FontWeight.Bold,
                                                    color = auraColors.textPrimary,
                                                    maxLines = 1,
                                                    overflow = TextOverflow.Ellipsis
                                                )
                                                Text(
                                                    text = if (isCustomCcLayout) {
                                                        com.aurastream.app.ui.AuraCcAndPlaybackSupport.formatCcSummary(uiState, includeCoords = true)
                                                    } else {
                                                        androidx.compose.ui.res.stringResource(com.aurastream.app.R.string.cc_edit_layout_subtitle)
                                                    },
                                                    fontSize = 11.5.sp,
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
                                                    modifier = Modifier.size(20.dp)
                                                )
                                            }
                                        }
                                        if (isCustomCcLayout) {
                                            TextButton(
                                                onClick = { viewModel.resetCcTransform() },
                                                modifier = Modifier
                                                    .heightIn(min = 48.dp)
                                                    .testTag("settings_cc_reset_position")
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

                                val backupSnap = uiState.personalBackupSnapshot
                                val r2Sync = uiState.r2PackSyncState
                                val isPublicApp = com.aurastream.app.data.AuraSecurityGuard.isPublicRestrictedUi
                                val ccHubSubtitle = when {
                                    isPublicApp && uiState.aiCcEnabled ->
                                        "Live AI On · ${backupSnap.episodeCount} backed up"
                                    isPublicApp ->
                                        "Live AI Off · ${backupSnap.episodeCount} backed up"
                                    r2Sync.isSyncing ->
                                        "Syncing R2 CC library (${r2Sync.progressPercent}%)"
                                    r2Sync.syncedEpisodes > 0 ->
                                        "${r2Sync.syncedEpisodes} offline · ${backupSnap.favCount} favs"
                                    else ->
                                        "Auto R2 sync · ${if (uiState.aiCcEnabled) "AI On" else "AI Off"} · Drive/TG backup"
                                }
                                val ccHubTrailing = when {
                                    r2Sync.isSyncing -> "${r2Sync.progressPercent}%"
                                    !isPublicApp && r2Sync.syncedEpisodes > 0 -> "${r2Sync.syncedEpisodes} CCs"
                                    backupSnap.episodeCount > 0 -> "${backupSnap.episodeCount} Zip"
                                    else -> "Manage"
                                }
                                SettingsNavigationRow(
                                    icon = Icons.Default.CloudDone,
                                    title = "CC Sync, AI & Backup",
                                    subtitle = ccHubSubtitle,
                                    trailingText = ccHubTrailing,
                                    trailingColor = if (!isPublicApp && r2Sync.syncedEpisodes > 0) auraColors.success else auraColors.accent,
                                    iconTint = Color(0xFF10B981),
                                    testTag = "settings_cc_hub_row",
                                    onClick = { showCcHubSheet = true }
                                )
                            }
                        }
                        SettingsDivider()
                        val publicMissingLiveKey = apiKeyPool.isPublicEdition && !apiKeyPool.hasMandatoryLiveKeyForPublic
                        val apiKeySubtitle = when {
                            publicMissingLiveKey && apiKeyPool.keys.isEmpty() ->
                                "Public Edition · Live verified Gemini or Groq key required"
                            publicMissingLiveKey ->
                                "Live key required · Replace revoked or invalid key"
                            apiKeyPool.isPublicEdition ->
                                "Public keys · ${apiKeyPool.activeHealthyCount}/${apiKeyPool.enabledCount} ready"
                            apiKeyPool.effectiveCloudflarePrimary() && apiKeyPool.enabledCount == 0 ->
                                "Cloudflare AI · Primary"
                            apiKeyPool.effectiveCloudflarePrimary() ->
                                "Cloudflare AI · ${apiKeyPool.activeHealthyCount}/${apiKeyPool.enabledCount} keys"
                            apiKeyPool.keys.isEmpty() ->
                                "Built-in AI · Add backup keys"
                            apiKeyPool.effectiveApiKeysPrimary() ->
                                "API key pool · ${apiKeyPool.activeHealthyCount}/${apiKeyPool.enabledCount} ready"
                            else ->
                                "Built-in AI · ${apiKeyPool.activeHealthyCount}/${apiKeyPool.enabledCount} keys ready"
                        }
                        SettingsNavigationRow(
                            icon = Icons.Default.Key,
                            title = "AI Quota & API Keys",
                            subtitle = apiKeySubtitle,
                            trailingText = when {
                                publicMissingLiveKey -> "Required"
                                apiKeyPool.keys.isEmpty() -> "Add Keys"
                                else -> "${apiKeyPool.keys.size} Keys"
                            },
                            trailingColor = when {
                                publicMissingLiveKey -> auraColors.danger
                                apiKeyPool.activeHealthyCount > 0 -> auraColors.success
                                else -> auraColors.accent
                            },
                            iconTint = Color(0xFF0EA5E9),
                            testTag = "settings_api_keys_row",
                            onClick = {
                                viewModel.clearApiKeyVerifyError()
                                showApiKeySheet = true
                            }
                        )
                        SettingsDivider()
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
                            subtitle = if (AuraAdsManager.isAdsEnabled) {
                                "Float video & ad breaks when switching apps"
                            } else {
                                "Float video when switching apps"
                            },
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
                            subtitle = if (AuraSecurityGuard.isPublicRestrictedUi) {
                                "Check network & storage"
                            } else {
                                "Check CDN, mirrors & storage"
                            },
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
                                "Protected · ~$estCapacityEps eps free"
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
                                        "${formatBytes(totalTempCacheBytes)} temp cache"
                                    } else if (uiState.ramCacheFreedMb > 0f) {
                                        String.format(java.util.Locale.US, "Cleared %.1f MB cache", uiState.ramCacheFreedMb)
                                    } else {
                                        "Clear temporary cache"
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
                                        "Tap to hide network & cache tools"
                                    } else {
                                        "Wi-Fi routing, downloads & cache"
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

                        androidx.compose.animation.AnimatedVisibility(visible = showAdvancedSettings) {
                            Column(modifier = Modifier.fillMaxWidth()) {
                            SettingsDivider()
                            SettingsToggleRow(
                                icon = Icons.Default.OfflineBolt,
                                title = "Auto-Cache Full Episodes",
                                subtitle = "Cache full online videos for smoother replay",
                                checked = uiState.fullEpisodePreCache,
                                iconTint = Color(0xFF10B981),
                                testTag = "settings_full_cache_switch",
                                onCheckedChange = { viewModel.setFullEpisodePreCache(it) }
                            )
                            SettingsDivider()
                            SettingsNavigationRow(
                                icon = Icons.AutoMirrored.Filled.HelpOutline,
                                title = "API Key Setup Guide",
                                subtitle = if (uiState.authMode == AuthMode.GOOGLE) {
                                    "Free Gemini / Groq keys · Synced to Google Cloud"
                                } else {
                                    "Step-by-step free Gemini & Groq setup links"
                                },
                                trailingText = "Guide",
                                trailingColor = auraColors.accent,
                                iconTint = Color(0xFFF97316),
                                testTag = "settings_api_key_guide_row",
                                onClick = { viewModel.openApiKeyOnboarding() }
                            )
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
                            }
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
                                icon = Icons.Default.ClosedCaption,
                                title = stringResource(R.string.settings_cc_cache_title),
                                subtitle = stringResource(R.string.settings_cc_cache_subtitle),
                                sizeLabel = if (breakdown.subtitleCacheCount > 0) {
                                    "${breakdown.subtitleCacheCount} eps · ${formatBytes(breakdown.subtitleCacheBytes)}"
                                } else {
                                    formatBytes(breakdown.subtitleCacheBytes)
                                },
                                actionLabel = "Clear",
                                testTag = "clear_subtitle_cache_button",
                                onAction = { viewModel.clearSubtitleCache(context) }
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
                                sizeLabel = formatCountLabel(breakdown.apiCacheEntries, "item"),
                                actionLabel = "Clear",
                                testTag = "clear_api_cache_button",
                                onAction = { viewModel.clearApiMetadataCache(context) }
                            )
                            }
                        }
                    }
                }

                // 5. Security & App Lock (Simple Phone Passkey & PIN Lock)
                item(key = "settings_security_lock") {
                    SettingsSectionContainer(
                        title = "App Lock",
                        subtitle = "Optional phone passkey or PIN lock"
                    ) {
                        SettingsToggleRow(
                            icon = Icons.Default.Lock,
                            title = "App Lock",
                            subtitle = if (lockConfig.isEnabled) {
                                "On · Locks ${lockConfig.lockTimeout.label.lowercase(Locale.ROOT)}"
                            } else {
                                "Unlock AuraStream with phone lock or PIN"
                            },
                            checked = lockConfig.isEnabled,
                            iconTint = auraColors.accent,
                            testTag = "settings_app_lock_switch",
                            onCheckedChange = { enable ->
                                if (!enable) {
                                    lockManager.setLockEnabled(false)
                                    lockConfig = lockManager.loadConfig()
                                    phoneSecurity = lockManager.sensePhoneSecurityStatus()
                                    viewModel.showToast("App lock off")
                                } else {
                                    val canEnableDirect = lockConfig.hasPinConfigured ||
                                        (lockConfig.syncWithPhoneLock && phoneSecurity.isPhoneProtected)
                                    if (canEnableDirect) {
                                        lockManager.setLockEnabled(true)
                                        lockConfig = lockManager.loadConfig()
                                        phoneSecurity = lockManager.sensePhoneSecurityStatus()
                                        viewModel.showToast("App lock on")
                                    } else {
                                        showPinDialog = true
                                    }
                                }
                            }
                        )
                        SettingsDivider()
                        SettingsToggleRow(
                            icon = Icons.Default.Fingerprint,
                            title = "Sync with Phone Passkey",
                            subtitle = if (phoneSecurity.isPhoneProtected) {
                                phoneSecurity.summaryLabel()
                            } else {
                                "Set a phone screen lock or fingerprint in Phone Settings"
                            },
                            checked = lockConfig.syncWithPhoneLock && phoneSecurity.isPhoneProtected,
                            iconTint = Color(0xFF10B981),
                            testTag = "settings_passkey_sync_switch",
                            onCheckedChange = { sync ->
                                if (sync && !phoneSecurity.isPhoneProtected) {
                                    openDeviceSecuritySettings(context)
                                    viewModel.showToast("Set a phone lock or biometric in Phone Settings")
                                } else {
                                    lockManager.setSyncWithPhoneLock(sync)
                                    lockConfig = lockManager.loadConfig()
                                    phoneSecurity = lockManager.sensePhoneSecurityStatus()
                                    viewModel.showToast(
                                        if (sync) "Phone passkey sync on" else "Phone passkey sync off"
                                    )
                                }
                            }
                        )
                        SettingsDivider()
                        SettingsNavigationRow(
                            icon = Icons.Default.Pin,
                            title = "App PIN Lock",
                            subtitle = if (lockConfig.hasPinConfigured) {
                                "${lockConfig.pinLength}-digit PIN configured"
                            } else {
                                "Set a 4 or 6-digit backup PIN"
                            },
                            trailingText = if (lockConfig.hasPinConfigured) "Change" else "Set PIN",
                            trailingColor = auraColors.accent,
                            iconTint = Color(0xFF8B5CF6),
                            testTag = "settings_app_pin_button",
                            onClick = { showPinDialog = true }
                        )

                        if (lockConfig.isEnabled) {
                            SettingsDivider()
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 14.dp, vertical = 12.dp),
                                verticalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                Text(
                                    text = "Auto-Lock Timing",
                                    style = MaterialTheme.typography.titleSmall,
                                    fontWeight = FontWeight.SemiBold,
                                    color = auraColors.textPrimary
                                )
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clip(RoundedCornerShape(12.dp))
                                        .background(auraColors.surface2)
                                        .padding(4.dp),
                                    horizontalArrangement = Arrangement.spacedBy(4.dp)
                                ) {
                                    AppLockTimeout.entries.forEach { timeoutOpt ->
                                        val selected = lockConfig.lockTimeout == timeoutOpt
                                        Surface(
                                            onClick = {
                                                lockManager.setLockTimeout(timeoutOpt)
                                                lockConfig = lockManager.loadConfig()
                                            },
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
                                                .testTag("lock_timeout_${timeoutOpt.name.lowercase(Locale.ROOT)}")
                                        ) {
                                            Box(
                                                contentAlignment = Alignment.Center,
                                                modifier = Modifier.padding(horizontal = 6.dp, vertical = 8.dp)
                                            ) {
                                                Text(
                                                    text = timeoutOpt.label,
                                                    style = MaterialTheme.typography.labelMedium,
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
                            }
                            SettingsDivider()
                            SettingsNavigationRow(
                                icon = Icons.Default.Key,
                                title = "Lock AuraStream Now",
                                subtitle = "Test passkey & PIN lock screen immediately",
                                trailingText = "Lock",
                                trailingColor = auraColors.accent,
                                iconTint = Color(0xFFF59E0B),
                                testTag = "settings_lock_now_button",
                                onClick = onLockAppNow
                            )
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

    if (!com.aurastream.app.ui.components.LocalSuppressModalOverlays.current) {
    if (showPinDialog) {
        SettingsAppPinDialog(
            lockManager = lockManager,
            hasExistingPin = lockConfig.hasPinConfigured,
            currentPinLength = lockConfig.pinLength,
            newPin = pinDraftNew,
            onNewPinChange = { pinDraftNew = it },
            confirmPin = pinDraftConfirm,
            onConfirmPinChange = { pinDraftConfirm = it },
            targetLen = pinDraftTargetLen,
            onTargetLenChange = { pinDraftTargetLen = it },
            onUpdated = { message ->
                lockConfig = lockManager.loadConfig()
                phoneSecurity = lockManager.sensePhoneSecurityStatus()
                pinDraftNew = ""
                pinDraftConfirm = ""
                showPinDialog = false
                viewModel.showToast(message)
            },
            onDismiss = {
                pinDraftNew = ""
                pinDraftConfirm = ""
                showPinDialog = false
            }
        )
    }

    if (showApiKeySheet) {
        com.aurastream.app.ui.components.ApiKeyManagerSheet(
            snapshot = apiKeyPool,
            authMode = uiState.authMode,
            isVerifyingNewKeys = uiState.isVerifyingNewApiKeys,
            verifyFeedbackError = uiState.lastApiKeyVerifyError,
            onClearVerifyError = { viewModel.clearApiKeyVerifyError() },
            onOpenSetupGuide = {
                showApiKeySheet = false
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
            onDismiss = {
                viewModel.clearApiKeyVerifyError()
                showApiKeySheet = false
            }
        )
    }

    if (showCcHubSheet) {
        CcSyncAndBackupModalSheet(
            context = context,
            uiState = uiState,
            viewModel = viewModel,
            onDismiss = { showCcHubSheet = false }
        )
    }

    if (showFeedPrefsSheet) {
        FeedPreferencesModalSheet(
            uiState = uiState,
            viewModel = viewModel,
            onDismiss = { showFeedPrefsSheet = false }
        )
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
                            val healthProbeText = if (AuraSecurityGuard.isPublicRestrictedUi) {
                                "Running network, local storage & caption probes..."
                            } else {
                                "Running live CDN speed, mirror & local storage probes..."
                            }
                            Text(
                                text = healthProbeText,
                                style = MaterialTheme.typography.bodySmall,
                                color = auraColors.textSecondary
                            )
                        }
                    } else {
                        val items = uiState.systemHealthReport?.items.orEmpty()
                        if (items.isEmpty()) {
                            Text(
                                text = if (AuraSecurityGuard.isPublicRestrictedUi) {
                                    "No diagnostic results yet. Tap Re-test to check network and storage."
                                } else {
                                    "No diagnostic results yet. Tap Re-test to probe mirrors and storage."
                                },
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
                    Text(stringResource(R.string.action_retest), color = auraColors.accent, fontWeight = FontWeight.Bold)
                }
            },
            dismissButton = {
                TextButton(
                    onClick = { showHealthDialog = false },
                    modifier = Modifier.testTag("close_system_health_button")
                ) {
                    Text(stringResource(R.string.action_close), color = auraColors.textSecondary)
                }
            }
        )
    }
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
    val heroBannerBrush = remember(auraColors.accent) {
        val deeperEdge = androidx.compose.ui.graphics.lerp(auraColors.accent, Color(0xFF0B1220), 0.28f)
        Brush.linearGradient(colors = listOf(auraColors.accent, deeperEdge))
    }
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
                    .background(heroBannerBrush)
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
                    label = "App Data",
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
    com.aurastream.app.ui.components.ExternalKeySetupTracker.prepareForExternalLaunch(launchCtx)
    val launched = runCatching { launchCtx.startActivity(primaryIntent); true }
        .getOrElse { runCatching { launchCtx.startActivity(detailsIntent); true }.getOrDefault(false) }
    if (!launched) {
        com.aurastream.app.ui.components.ExternalKeySetupTracker.consumeIfActive()
    }
}

private fun openDeviceSecuritySettings(context: android.content.Context) {
    val liveActivity = AppUpdater.findActivity(context)?.takeIf { !it.isFinishing && !it.isDestroyed }
    val launchCtx = liveActivity ?: context.applicationContext
    val needsNewTask = liveActivity == null
    val secIntent = Intent(Settings.ACTION_SECURITY_SETTINGS).apply {
        if (needsNewTask) addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    }
    val fallbackIntent = Intent(Settings.ACTION_SETTINGS).apply {
        if (needsNewTask) addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    }
    com.aurastream.app.ui.components.ExternalKeySetupTracker.prepareForExternalLaunch(launchCtx)
    val launched = runCatching { launchCtx.startActivity(secIntent); true }
        .getOrElse { runCatching { launchCtx.startActivity(fallbackIntent); true }.getOrDefault(false) }
    if (!launched) {
        com.aurastream.app.ui.components.ExternalKeySetupTracker.consumeIfActive()
    }
}

@Composable
private fun SettingsAppPinDialog(
    lockManager: AppLockManager,
    hasExistingPin: Boolean,
    currentPinLength: Int = 4,
    newPin: String,
    onNewPinChange: (String) -> Unit,
    confirmPin: String,
    onConfirmPinChange: (String) -> Unit,
    targetLen: Int,
    onTargetLenChange: (Int) -> Unit,
    onUpdated: (String) -> Unit,
    onDismiss: () -> Unit
) {
    val auraColors = LocalAuraColors.current
    val scope = rememberCoroutineScope()
    val focusManager = androidx.compose.ui.platform.LocalFocusManager.current
    var pinVisible by remember { mutableStateOf(false) }
    var errorText by remember { mutableStateOf<String?>(null) }
    var isBusy by remember { mutableStateOf(false) }

    AlertDialog(
        onDismissRequest = { if (!isBusy) onDismiss() },
        containerColor = auraColors.surface1,
        titleContentColor = auraColors.textPrimary,
        textContentColor = auraColors.textSecondary,
        title = {
            Text(
                text = if (hasExistingPin) "Change App PIN" else "Set App PIN",
                fontWeight = FontWeight.Bold
            )
        },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Text(
                    text = "Choose a 4 or 6-digit PIN as a quick unlock option alongside your phone lock.",
                    style = MaterialTheme.typography.bodySmall,
                    color = auraColors.textSecondary
                )

                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(12.dp))
                        .background(auraColors.surface2)
                        .padding(4.dp),
                    horizontalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    listOf(4, 6).forEach { len ->
                        val selected = targetLen == len
                        Surface(
                            onClick = {
                                onTargetLenChange(len)
                                onNewPinChange(newPin.take(len))
                                onConfirmPinChange(confirmPin.take(len))
                                errorText = null
                            },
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
                                .testTag("pin_length_$len")
                        ) {
                            Box(contentAlignment = Alignment.Center) {
                                Text(
                                    text = "$len-Digit PIN",
                                    style = MaterialTheme.typography.labelMedium,
                                    fontWeight = FontWeight.Bold,
                                    color = when {
                                        selected && auraColors.isDark -> auraColors.onAccent
                                        selected -> auraColors.accent
                                        else -> auraColors.textSecondary
                                    }
                                )
                            }
                        }
                    }
                }

                OutlinedTextField(
                    value = newPin,
                    onValueChange = { raw ->
                        onNewPinChange(raw.filter { it.isDigit() }.take(targetLen))
                        errorText = null
                    },
                    label = { Text(stringResource(R.string.pin_new_label, targetLen)) },
                    singleLine = true,
                    visualTransformation = if (pinVisible) VisualTransformation.None else PasswordVisualTransformation(),
                    keyboardOptions = KeyboardOptions(
                        keyboardType = KeyboardType.NumberPassword,
                        imeAction = androidx.compose.ui.text.input.ImeAction.Next
                    ),
                    keyboardActions = androidx.compose.foundation.text.KeyboardActions(
                        onNext = { focusManager.moveFocus(androidx.compose.ui.focus.FocusDirection.Down) }
                    ),
                    trailingIcon = {
                        IconButton(onClick = { pinVisible = !pinVisible }) {
                            Icon(
                                imageVector = if (pinVisible) Icons.Default.VisibilityOff else Icons.Default.Visibility,
                                contentDescription = if (pinVisible) "Hide PIN" else "Show PIN"
                            )
                        }
                    },
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("pin_dialog_new_input")
                )

                OutlinedTextField(
                    value = confirmPin,
                    onValueChange = { raw ->
                        onConfirmPinChange(raw.filter { it.isDigit() }.take(targetLen))
                        errorText = null
                    },
                    label = { Text(stringResource(R.string.pin_confirm_label)) },
                    singleLine = true,
                    visualTransformation = if (pinVisible) VisualTransformation.None else PasswordVisualTransformation(),
                    keyboardOptions = KeyboardOptions(
                        keyboardType = KeyboardType.NumberPassword,
                        imeAction = androidx.compose.ui.text.input.ImeAction.Done
                    ),
                    keyboardActions = androidx.compose.foundation.text.KeyboardActions(
                        onDone = { focusManager.clearFocus() }
                    ),
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("pin_dialog_confirm_input")
                )

                if (!errorText.isNullOrBlank()) {
                    Text(
                        text = errorText.orEmpty(),
                        style = MaterialTheme.typography.labelMedium,
                        color = auraColors.danger
                    )
                }

                if (hasExistingPin) {
                    TextButton(
                        enabled = !isBusy,
                        onClick = {
                            if (isBusy) return@TextButton
                            isBusy = true
                            scope.launch {
                                try {
                                    withContext(Dispatchers.IO) { lockManager.clearCustomPin() }
                                    onUpdated("App PIN removed")
                                } finally {
                                    isBusy = false
                                }
                            }
                        },
                        modifier = Modifier.testTag("pin_dialog_remove_button")
                    ) {
                        Text(
                            text = "Remove App PIN",
                            color = auraColors.danger,
                            fontWeight = FontWeight.SemiBold
                        )
                    }
                }
            }
        },
        confirmButton = {
            TextButton(
                enabled = !isBusy,
                onClick = {
                    if (isBusy) return@TextButton
                    if (newPin.length != targetLen) {
                        errorText = "Enter a $targetLen-digit PIN"
                        return@TextButton
                    }
                    if (newPin != confirmPin) {
                        errorText = "PIN entries do not match"
                        return@TextButton
                    }
                    isBusy = true
                    val nextInput = newPin
                    val expectedLen = targetLen
                    scope.launch {
                        try {
                            val saved = withContext(Dispatchers.Default) {
                                lockManager.setCustomPin(nextInput)
                            }
                            if (saved) {
                                onUpdated(if (hasExistingPin) "App PIN updated" else "App PIN saved")
                            } else {
                                errorText = "PIN must be $expectedLen digits"
                            }
                        } finally {
                            isBusy = false
                        }
                    }
                },
                modifier = Modifier.testTag("pin_dialog_save_button")
            ) {
                Text(
                    text = if (isBusy) "Saving..." else "Save PIN",
                    color = auraColors.accent,
                    fontWeight = FontWeight.Bold
                )
            }
        },
        dismissButton = {
            TextButton(enabled = !isBusy, onClick = onDismiss) {
                Text(stringResource(R.string.action_cancel), color = auraColors.textSecondary)
            }
        }
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun CcSyncAndBackupModalSheet(
    context: android.content.Context,
    uiState: AuraUiState,
    viewModel: AuraViewModel,
    onDismiss: () -> Unit
) {
    val auraColors = LocalAuraColors.current
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val isPublicApp = com.aurastream.app.data.AuraSecurityGuard.isPublicRestrictedUi
    val r2Sync = uiState.r2PackSyncState
    val backupSnap = uiState.personalBackupSnapshot
    val backupBusy = uiState.isTransferringCcPack || uiState.isRestoringPersonalLibrary

    val ccPackImportLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { pickedUri ->
        if (pickedUri != null) viewModel.importSubtitlePack(pickedUri)
    }
    val ccPackExportLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.CreateDocument("application/zip")
    ) { savedUri ->
        if (savedUri != null) viewModel.exportSubtitlePack(savedUri)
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
                .displayCutoutPadding()
                .verticalScroll(rememberScrollState())
                .navigationBarsPadding()
                .padding(horizontal = 18.dp)
                .padding(bottom = 24.dp)
                .testTag("settings_cc_hub_sheet"),
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "CC Sync, AI & Backup",
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold,
                        color = auraColors.textPrimary
                    )
                    Text(
                        text = if (isPublicApp) "AI mode, local cache & library restore" else "R2 full library sync, AI toggle & backup",
                        style = MaterialTheme.typography.bodySmall,
                        color = auraColors.textSecondary
                    )
                }
                IconButton(onClick = onDismiss) {
                    Icon(Icons.Default.Close, contentDescription = "Close", tint = auraColors.textMuted)
                }
            }

            // Live AI Fallback On/Off Toggle
            Surface(
                shape = RoundedCornerShape(16.dp),
                color = auraColors.surface2,
                border = BorderStroke(0.8.dp, auraColors.borderSubtle),
                modifier = Modifier.fillMaxWidth()
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 14.dp, vertical = 10.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f).padding(end = 10.dp)) {
                        Text(
                            text = "AI Auto-Generate Missing CC",
                            style = MaterialTheme.typography.labelLarge,
                            fontWeight = FontWeight.Bold,
                            color = auraColors.textPrimary
                        )
                        Text(
                            text = when {
                                uiState.aiCcEnabled -> "On · Fills missing episodes with AI automatically"
                                isPublicApp -> "Off · Plays saved & imported CCs only (fastest decode)"
                                else -> "Off · Plays curated & saved CCs only (fastest decode)"
                            },
                            style = MaterialTheme.typography.bodySmall,
                            fontSize = 11.5.sp,
                            color = auraColors.textSecondary
                        )
                    }
                    Switch(
                        checked = uiState.aiCcEnabled,
                        onCheckedChange = { viewModel.setAiCcEnabled(it) },
                        modifier = Modifier.testTag("settings_ai_cc_switch")
                    )
                }
            }

            // Personal Edition Only: Auto-Sync All Curated R2 Subtitles (~14,366 CCs)
            if (!isPublicApp) {
                Surface(
                    shape = RoundedCornerShape(16.dp),
                    color = auraColors.surface2,
                    border = BorderStroke(0.8.dp, auraColors.borderSubtle),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(
                        modifier = Modifier.padding(14.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Column(modifier = Modifier.weight(1f).padding(end = 10.dp)) {
                                Text(
                                    text = "Auto-Sync Full R2 CC Pack",
                                    style = MaterialTheme.typography.labelLarge,
                                    fontWeight = FontWeight.Bold,
                                    color = auraColors.textPrimary
                                )
                                Text(
                                    text = when {
                                        r2Sync.isSyncing -> "Downloading curated CCs (${r2Sync.progressPercent}%)..."
                                        r2Sync.syncedEpisodes > 0 -> {
                                            val mb = String.format(Locale.US, "%.1f MB", r2Sync.packBytes / (1024.0 * 1024.0))
                                            "${r2Sync.syncedEpisodes} curated episodes offline ($mb)"
                                        }
                                        else -> "Downloads all pre-generated R2 CCs cleanly"
                                    },
                                    style = MaterialTheme.typography.bodySmall,
                                    fontSize = 11.5.sp,
                                    color = auraColors.textSecondary
                                )
                            }
                            Switch(
                                checked = uiState.autoSyncR2CcPack,
                                onCheckedChange = { viewModel.setAutoSyncR2CcPack(it) },
                                modifier = Modifier.testTag("settings_auto_r2_sync_switch")
                            )
                        }
                        if (r2Sync.isSyncing) {
                            LinearProgressIndicator(
                                progress = { (r2Sync.progressPercent.coerceIn(0, 100) / 100f) },
                                color = auraColors.accent,
                                trackColor = auraColors.surface1,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(5.dp)
                                    .clip(RoundedCornerShape(50))
                            )
                        }
                        Button(
                            onClick = { viewModel.syncAllR2SubtitlesNow(forceSync = true) },
                            enabled = !r2Sync.isSyncing,
                            shape = RoundedCornerShape(12.dp),
                            colors = ButtonDefaults.buttonColors(
                                containerColor = auraColors.accentSoft,
                                contentColor = auraColors.accent
                            ),
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(min = 48.dp)
                                .testTag("cc_hub_sync_r2_now")
                        ) {
                            Icon(
                                imageVector = Icons.Default.Refresh,
                                contentDescription = null,
                                modifier = Modifier.size(16.dp)
                            )
                            Spacer(modifier = Modifier.width(6.dp))
                            Text(
                                text = if (r2Sync.isSyncing) "Syncing (${r2Sync.progressPercent}%)..." else "Sync All R2 CCs Now",
                                fontSize = 12.5.sp,
                                fontWeight = FontWeight.Bold
                            )
                        }
                    }
                }
            }

            // Portable CC & Library Backup Card (aurastream-cc-pack.zip + Favorites & History)
            Surface(
                shape = RoundedCornerShape(16.dp),
                color = auraColors.surface2,
                border = BorderStroke(0.8.dp, auraColors.borderSubtle),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(
                    modifier = Modifier.padding(14.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = "CC & Favorites Backup",
                            style = MaterialTheme.typography.labelLarge,
                            fontWeight = FontWeight.Bold,
                            color = auraColors.textPrimary
                        )
                        Text(
                            text = if (backupSnap.hasBackupZip) {
                                "${backupSnap.episodeCount} CCs · ${backupSnap.favCount} favs"
                            } else {
                                "Not backed up yet"
                            },
                            fontFamily = JetBrainsMono,
                            fontSize = 11.sp,
                            color = auraColors.textMuted
                        )
                    }
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Surface(
                            onClick = {
                                viewModel.oneTapRestorePersonalLibrary(
                                    onNeedZipPicker = {
                                        com.aurastream.app.ui.components.ExternalKeySetupTracker.prepareForExternalLaunch(context)
                                        runCatching {
                                            ccPackImportLauncher.launch(
                                                arrayOf("application/zip", "application/x-zip-compressed", "application/octet-stream", "*/*")
                                            )
                                        }.onFailure {
                                            com.aurastream.app.ui.components.ExternalKeySetupTracker.consumeIfActive()
                                            viewModel.showToast("No file picker available on this device")
                                        }
                                    }
                                )
                            },
                            enabled = !backupBusy,
                            shape = RoundedCornerShape(12.dp),
                            color = auraColors.accentSoft,
                            border = BorderStroke(0.85.dp, auraColors.accent.copy(alpha = 0.35f)),
                            modifier = Modifier
                                .weight(1f)
                                .heightIn(min = 48.dp)
                                .testTag("settings_cc_one_tap_restore")
                        ) {
                            Row(
                                modifier = Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 10.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.Center
                            ) {
                                Icon(
                                    Icons.Default.Refresh,
                                    contentDescription = if (AuraSecurityGuard.isPublicRestrictedUi) "Restore CC library" else "Restore personal CC library",
                                    tint = auraColors.accent,
                                    modifier = Modifier.size(16.dp)
                                )
                                Spacer(modifier = Modifier.width(6.dp))
                                Text(stringResource(R.string.cc_backup_restore_action), fontSize = 12.sp, fontWeight = FontWeight.Bold, color = auraColors.accent, maxLines = 1)
                            }
                        }
                        Surface(
                            onClick = { viewModel.refreshPersonalBackupNow(showSuccessToast = true) },
                            enabled = !backupBusy,
                            shape = RoundedCornerShape(12.dp),
                            color = auraColors.surface1,
                            border = BorderStroke(0.8.dp, auraColors.borderSubtle),
                            modifier = Modifier
                                .weight(1f)
                                .heightIn(min = 48.dp)
                                .testTag("settings_cc_backup_now")
                        ) {
                            Row(
                                modifier = Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 10.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.Center
                            ) {
                                Icon(Icons.Default.CloudDone, contentDescription = "Back up now", tint = auraColors.accent, modifier = Modifier.size(16.dp))
                                Spacer(modifier = Modifier.width(6.dp))
                                Text(stringResource(R.string.cc_backup_now_action), fontSize = 12.sp, fontWeight = FontWeight.SemiBold, color = auraColors.textPrimary, maxLines = 1)
                            }
                        }
                    }
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Surface(
                            onClick = {
                                viewModel.sharePersonalCcPack(context, BackupShareTarget.GOOGLE_DRIVE)
                            },
                            enabled = !backupBusy,
                            shape = RoundedCornerShape(12.dp),
                            color = auraColors.surface1,
                            border = BorderStroke(0.8.dp, auraColors.borderSubtle),
                            modifier = Modifier
                                .weight(1f)
                                .heightIn(min = 48.dp)
                                .testTag("settings_cc_share_drive")
                        ) {
                            Row(
                                modifier = Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 10.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.Center
                            ) {
                                Icon(Icons.Default.Share, contentDescription = "Save CC pack to Google Drive", tint = auraColors.accent, modifier = Modifier.size(15.dp))
                                Spacer(modifier = Modifier.width(6.dp))
                                Text(stringResource(R.string.cc_backup_drive_action), fontSize = 12.sp, fontWeight = FontWeight.SemiBold, color = auraColors.textPrimary, maxLines = 1)
                            }
                        }
                        Surface(
                            onClick = {
                                viewModel.sharePersonalCcPack(context, BackupShareTarget.TELEGRAM)
                            },
                            enabled = !backupBusy,
                            shape = RoundedCornerShape(12.dp),
                            color = auraColors.surface1,
                            border = BorderStroke(0.8.dp, auraColors.borderSubtle),
                            modifier = Modifier
                                .weight(1f)
                                .heightIn(min = 48.dp)
                                .testTag("settings_cc_share_telegram")
                        ) {
                            Row(
                                modifier = Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 10.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.Center
                            ) {
                                Icon(Icons.Default.Share, contentDescription = "Send CC pack to Telegram", tint = auraColors.accent, modifier = Modifier.size(15.dp))
                                Spacer(modifier = Modifier.width(6.dp))
                                Text(stringResource(R.string.cc_backup_telegram_action), fontSize = 12.sp, fontWeight = FontWeight.SemiBold, color = auraColors.textPrimary, maxLines = 1)
                            }
                        }
                    }
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Surface(
                            onClick = {
                                com.aurastream.app.ui.components.ExternalKeySetupTracker.prepareForExternalLaunch(context)
                                runCatching {
                                    ccPackImportLauncher.launch(
                                        arrayOf("application/zip", "application/x-zip-compressed", "application/octet-stream", "*/*")
                                    )
                                }.onFailure {
                                    com.aurastream.app.ui.components.ExternalKeySetupTracker.consumeIfActive()
                                    viewModel.showToast("No file picker available on this device")
                                }
                            },
                            enabled = !backupBusy,
                            shape = RoundedCornerShape(12.dp),
                            color = auraColors.surface1,
                            border = BorderStroke(0.8.dp, auraColors.borderSubtle),
                            modifier = Modifier
                                .weight(1f)
                                .heightIn(min = 48.dp)
                                .testTag("settings_cc_import_pack")
                        ) {
                            Row(
                                modifier = Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 10.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.Center
                            ) {
                                Icon(Icons.Default.UploadFile, contentDescription = "Import CC pack", tint = auraColors.accent, modifier = Modifier.size(16.dp))
                                Spacer(modifier = Modifier.width(6.dp))
                                Text(stringResource(R.string.cc_import_pack_action), fontSize = 12.sp, fontWeight = FontWeight.SemiBold, color = auraColors.textPrimary, maxLines = 1)
                            }
                        }
                        Surface(
                            onClick = {
                                com.aurastream.app.ui.components.ExternalKeySetupTracker.prepareForExternalLaunch(context)
                                runCatching { ccPackExportLauncher.launch("aurastream-cc-pack.zip") }.onFailure {
                                    com.aurastream.app.ui.components.ExternalKeySetupTracker.consumeIfActive()
                                    viewModel.showToast("No file saver available on this device")
                                }
                            },
                            enabled = !backupBusy,
                            shape = RoundedCornerShape(12.dp),
                            color = auraColors.surface1,
                            border = BorderStroke(0.8.dp, auraColors.borderSubtle),
                            modifier = Modifier
                                .weight(1f)
                                .heightIn(min = 48.dp)
                                .testTag("settings_cc_export_pack")
                        ) {
                            Row(
                                modifier = Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 10.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.Center
                            ) {
                                Icon(Icons.Default.Download, contentDescription = "Export CC pack", tint = auraColors.accent, modifier = Modifier.size(16.dp))
                                Spacer(modifier = Modifier.width(6.dp))
                                Text(stringResource(R.string.cc_export_pack_action), fontSize = 12.sp, fontWeight = FontWeight.SemiBold, color = auraColors.textPrimary, maxLines = 1)
                            }
                        }
                    }
                }
            }
        }
    }
}
