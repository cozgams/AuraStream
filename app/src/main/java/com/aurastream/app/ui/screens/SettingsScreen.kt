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
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import com.aurastream.app.R
import com.aurastream.app.data.*
import com.aurastream.app.ui.AuraUiState
import com.aurastream.app.ui.AuraViewModel
import com.aurastream.app.ui.SubScreen
import com.aurastream.app.ui.components.formatBytes
import com.aurastream.app.ui.theme.JetBrainsMono
import com.aurastream.app.ui.theme.LocalAuraColors
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

@Composable
fun SettingsScreen(
    uiState: AuraUiState,
    viewModel: AuraViewModel,
    onBack: () -> Unit
) {
    val auraColors = LocalAuraColors.current
    val context = LocalContext.current

    var showAboutDialog by remember { mutableStateOf(false) }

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
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    val backgroundBrush = Brush.verticalGradient(
        listOf(auraColors.topGlow, auraColors.background, auraColors.canvas)
    )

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

        LazyColumn(
            modifier = Modifier.fillMaxSize(),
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
                    Column(modifier = Modifier.padding(horizontal = 14.dp, vertical = 12.dp)) {
                        Text(
                            text = "Download Quality",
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
                            listOf(
                                DownloadQuality.AUTO to "Auto",
                                DownloadQuality.HEVC to "HEVC",
                                DownloadQuality.STANDARD to "H.264"
                            ).forEach { (q, label) ->
                                val selected = uiState.downloadQuality == q
                                Box(
                                    modifier = Modifier
                                        .weight(1f)
                                        .clip(RoundedCornerShape(8.dp))
                                        .background(if (selected) auraColors.accent else Color.Transparent)
                                        .clickable { viewModel.setDownloadQuality(q) }
                                        .padding(vertical = 8.dp),
                                    contentAlignment = Alignment.Center
                                ) {
                                    Text(
                                        text = label,
                                        style = MaterialTheme.typography.labelLarge,
                                        fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                                        color = if (selected) Color.White else auraColors.textSecondary
                                    )
                                }
                            }
                        }
                    }
                }
            }

            // Section 3: Storage & Notifications
            item {
                SettingsGroupCard(icon = Icons.Default.Tune, header = "STORAGE & NOTIFICATIONS") {
                    SettingsDisclosureRow(
                        title = "Download Notifications",
                        value = if (notificationsGranted) "Allowed" else "Off",
                        testTag = "settings_notification_perm_button",
                        onClick = {
                            runCatching {
                                val intent = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                                    Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).apply {
                                        putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName)
                                    }
                                } else {
                                    Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS).apply {
                                        data = Uri.fromParts("package", context.packageName, null)
                                    }
                                }
                                context.startActivity(intent)
                            }
                        }
                    )
                    GroupDivider()
                    var freePhoneBytes by remember { mutableLongStateOf(4L * 1024L * 1024L * 1024L) }
                    LaunchedEffect(context, uiState.offlineEpisodes.size) {
                        freePhoneBytes = withContext(Dispatchers.IO) {
                            runCatching {
                                val usable = context.filesDir.usableSpace
                                if (usable > 0L) usable else 4L * 1024L * 1024L * 1024L
                            }.getOrDefault(4L * 1024L * 1024L * 1024L)
                        }
                    }
                    val estCapacityEps = remember(freePhoneBytes, uiState.downloadQuality, uiState.offlineEpisodes) {
                        AuraRepository.calculateDownloadableEpisodeCount(
                            freeBytes = freePhoneBytes,
                            quality = uiState.downloadQuality,
                            existingEpisodes = uiState.offlineEpisodes
                        )
                    }
                    SettingsDisclosureRow(
                        title = "Download Folder",
                        value = "${formatBytes(freePhoneBytes)} free · ~$estCapacityEps eps",
                        testTag = "settings_storage_capacity_button",
                        onClick = { viewModel.pushSubScreen(SubScreen.Downloads(0)) }
                    )
                    GroupDivider()
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable { viewModel.runRamBoosterAndCachePurge() }
                            .padding(horizontal = 14.dp, vertical = 13.dp)
                            .testTag("clear_cache_button"),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = "Clear Cache",
                                style = MaterialTheme.typography.titleSmall,
                                fontWeight = FontWeight.SemiBold,
                                color = auraColors.textPrimary
                            )
                            Text(
                                text = if (uiState.ramCacheFreedMb > 0f) {
                                    String.format(java.util.Locale.US, "Last cleared %.1f MB of buffers", uiState.ramCacheFreedMb)
                                } else {
                                    "Free cached thumbnails and temporary buffers"
                                },
                                style = MaterialTheme.typography.bodySmall,
                                color = auraColors.textMuted
                            )
                        }
                        Box(
                            modifier = Modifier
                                .clip(RoundedCornerShape(50))
                                .background(auraColors.accentSoft)
                                .padding(horizontal = 12.dp, vertical = 6.dp)
                        ) {
                            Text(
                                text = "Clear",
                                style = MaterialTheme.typography.labelLarge,
                                fontWeight = FontWeight.Bold,
                                color = auraColors.accent
                            )
                        }
                    }
                }
            }

            // Section 4: About
            item {
                SettingsGroupCard(icon = Icons.Default.Info, header = "ABOUT") {
                    SettingsDisclosureRow(
                        title = "About AuraStream",
                        value = "v0.1.72 · AAA",
                        testTag = "about_app_button",
                        onClick = { showAboutDialog = true }
                    )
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
                        text = "AuraStream v0.1.72 · Created by AAA",
                        style = MaterialTheme.typography.titleSmall,
                        color = auraColors.accent
                    )
                    Text(
                        text = "This App Created by AAA. All rights reserved.",
                        style = MaterialTheme.typography.bodySmall
                    )
                }
            },
            confirmButton = {
                Button(onClick = { showAboutDialog = false }) { Text("OK") }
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
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(18.dp))
                .background(auraColors.surface1)
                .border(0.8.dp, auraColors.borderSubtle, RoundedCornerShape(18.dp))
        ) {
            content()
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
    onCheckedChange: (Boolean) -> Unit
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
            color = auraColors.textPrimary
        )
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                text = value,
                style = MaterialTheme.typography.bodySmall,
                color = auraColors.textMuted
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
