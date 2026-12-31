package com.aurastream.app.ui.screens

import android.content.Context
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.semantics.Role
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.SystemUpdate
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.aurastream.app.BuildConfig
import com.aurastream.app.R
import com.aurastream.app.data.AppUpdater
import com.aurastream.app.data.AuraAdsManager
import com.aurastream.app.data.AuraSecurityGuard
import com.aurastream.app.ui.AuraUiState
import com.aurastream.app.ui.AuraViewModel
import com.aurastream.app.ui.components.formatBytes
import com.aurastream.app.ui.theme.JetBrainsMono
import com.aurastream.app.ui.theme.LocalAuraColors

@Composable
internal fun SettingsSectionContainer(
    title: String,
    subtitle: String? = null,
    content: @Composable ColumnScope.() -> Unit
) {
    val auraColors = LocalAuraColors.current
    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Column(modifier = Modifier.padding(horizontal = 4.dp)) {
            Text(
                text = title,
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Bold,
                color = auraColors.textPrimary
            )
            if (!subtitle.isNullOrBlank()) {
                Text(
                    text = subtitle,
                    style = MaterialTheme.typography.bodySmall,
                    color = auraColors.textMuted
                )
            }
        }
        Surface(
            shape = RoundedCornerShape(22.dp),
            color = auraColors.surface1,
            shadowElevation = if (auraColors.isDark) 0.dp else 1.5.dp,
            border = BorderStroke(0.8.dp, auraColors.borderSubtle),
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(modifier = Modifier.fillMaxWidth()) {
                content()
            }
        }
    }
}

@Composable
internal fun SettingsDivider() {
    val auraColors = LocalAuraColors.current
    HorizontalDivider(
        modifier = Modifier.padding(start = 60.dp, end = 16.dp),
        color = auraColors.borderSubtle.copy(alpha = 0.65f),
        thickness = 0.6.dp
    )
}

@Composable
internal fun SettingsFullDivider() {
    val auraColors = LocalAuraColors.current
    HorizontalDivider(
        modifier = Modifier.padding(horizontal = 16.dp),
        color = auraColors.borderSubtle.copy(alpha = 0.65f),
        thickness = 0.6.dp
    )
}

@Composable
internal fun SettingsIconBadge(
    icon: ImageVector,
    tint: Color,
    containerColor: Color
) {
    Box(
        modifier = Modifier
            .size(36.dp)
            .clip(RoundedCornerShape(11.dp))
            .background(containerColor),
        contentAlignment = Alignment.Center
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            tint = tint,
            modifier = Modifier.size(18.dp)
        )
    }
}

@Composable
internal fun SettingsToggleRow(
    icon: ImageVector,
    title: String,
    subtitle: String,
    checked: Boolean,
    testTag: String? = null,
    iconTint: Color? = null,
    onCheckedChange: (Boolean) -> Unit
) {
    val auraColors = LocalAuraColors.current
    val effectiveTint = iconTint ?: auraColors.accent
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 60.dp)
            .toggleable(
                value = checked,
                role = Role.Switch,
                onValueChange = onCheckedChange
            )
            .padding(horizontal = 14.dp, vertical = 10.dp)
            .let { if (testTag != null) it.testTag(testTag) else it },
        verticalAlignment = Alignment.CenterVertically
    ) {
        SettingsIconBadge(
            icon = icon,
            tint = effectiveTint,
            containerColor = effectiveTint.copy(alpha = 0.13f)
        )
        Spacer(modifier = Modifier.width(12.dp))
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = title,
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.SemiBold,
                color = auraColors.textPrimary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Spacer(modifier = Modifier.height(1.dp))
            Text(
                text = subtitle,
                style = MaterialTheme.typography.bodySmall,
                color = auraColors.textMuted,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis
            )
        }
        Spacer(modifier = Modifier.width(12.dp))
        Switch(
            checked = checked,
            onCheckedChange = null,
            colors = SwitchDefaults.colors(
                checkedThumbColor = auraColors.onAccent,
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
internal fun SettingsNavigationRow(
    icon: ImageVector,
    title: String,
    subtitle: String? = null,
    trailingText: String? = null,
    trailingColor: Color? = null,
    statusDotColor: Color? = null,
    iconTint: Color? = null,
    testTag: String,
    onClick: () -> Unit
) {
    val auraColors = LocalAuraColors.current
    val effectiveTint = iconTint ?: auraColors.accent
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 58.dp)
            .clickable(onClick = onClick)
            .padding(horizontal = 14.dp, vertical = 10.dp)
            .testTag(testTag),
        verticalAlignment = Alignment.CenterVertically
    ) {
        SettingsIconBadge(
            icon = icon,
            tint = effectiveTint,
            containerColor = effectiveTint.copy(alpha = 0.13f)
        )
        Spacer(modifier = Modifier.width(12.dp))
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = title,
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.SemiBold,
                color = auraColors.textPrimary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            if (!subtitle.isNullOrBlank()) {
                Spacer(modifier = Modifier.height(1.dp))
                Text(
                    text = subtitle,
                    style = MaterialTheme.typography.bodySmall,
                    color = auraColors.textMuted,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }
        Spacer(modifier = Modifier.width(8.dp))
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            modifier = Modifier.widthIn(max = 140.dp)
        ) {
            if (statusDotColor != null) {
                Box(
                    modifier = Modifier
                        .size(8.dp)
                        .clip(CircleShape)
                        .background(statusDotColor)
                )
            }
            if (!trailingText.isNullOrBlank()) {
                Text(
                    text = trailingText,
                    style = MaterialTheme.typography.labelMedium,
                    fontWeight = FontWeight.SemiBold,
                    color = trailingColor ?: auraColors.textSecondary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f, fill = false)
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

@Composable
internal fun SettingsCacheActionRow(
    icon: ImageVector,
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
            .heightIn(min = 58.dp)
            .padding(horizontal = 14.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        SettingsIconBadge(
            icon = icon,
            tint = auraColors.textSecondary,
            containerColor = auraColors.surface2
        )
        Spacer(modifier = Modifier.width(12.dp))
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = title,
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.SemiBold,
                color = auraColors.textPrimary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Spacer(modifier = Modifier.height(1.dp))
            Text(
                text = "$sizeLabel · $subtitle",
                style = MaterialTheme.typography.bodySmall,
                color = auraColors.textMuted,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
        Spacer(modifier = Modifier.width(10.dp))
        Surface(
            onClick = onAction,
            shape = RoundedCornerShape(50),
            color = auraColors.surface2,
            border = BorderStroke(0.75.dp, auraColors.borderSubtle),
            modifier = Modifier
                .defaultMinSize(minWidth = 60.dp, minHeight = 48.dp)
                .testTag(testTag)
        ) {
            Box(
                modifier = Modifier.padding(horizontal = 14.dp, vertical = 8.dp),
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
}

@Composable
internal fun SettingsStorageOverviewBar(
    downloadsBytes: Long,
    tempCacheBytes: Long,
    freeBytes: Long,
    episodeCount: Int
) {
    val auraColors = LocalAuraColors.current
    val safeDownloads = downloadsBytes.coerceAtLeast(0L)
    val safeCache = tempCacheBytes.coerceAtLeast(0L)
    val hasMeasuredFree = freeBytes >= 0L
    val safeFree = if (hasMeasuredFree) freeBytes else 0L
    val totalUsed = (safeDownloads + safeCache).coerceAtLeast(0L)
    val scaleDenom = if (hasMeasuredFree) {
        (totalUsed + safeFree).coerceAtLeast(1L).toFloat()
    } else {
        // While device free storage is still being measured, show app usage as a subtle bar instead of 100% full
        (totalUsed.coerceAtLeast(1L) * 4L).toFloat()
    }
    val rawDownloadsFraction = (safeDownloads.toFloat() / scaleDenom).takeIf { it.isFinite() }?.coerceIn(0f, 1f) ?: 0f
    val rawCacheFraction = (safeCache.toFloat() / scaleDenom).takeIf { it.isFinite() }
        ?.coerceIn(0f, (1f - rawDownloadsFraction).coerceAtLeast(0f)) ?: 0f

    val targetDownloadsWeight = if (safeDownloads > 0L) rawDownloadsFraction.coerceAtLeast(0.03f) else 0f
    val targetCacheWeight = if (safeCache > 0L) rawCacheFraction.coerceAtLeast(0.03f) else 0f
    val animatedDownloadsWeight by animateFloatAsState(
        targetValue = targetDownloadsWeight,
        animationSpec = tween(durationMillis = 360),
        label = "storageDownloadsBarWeight"
    )
    val animatedCacheWeight by animateFloatAsState(
        targetValue = targetCacheWeight,
        animationSpec = tween(durationMillis = 360),
        label = "storageCacheBarWeight"
    )
    val remainingWeight = (1f - animatedDownloadsWeight - animatedCacheWeight).coerceAtLeast(0f)
    val safeEpCount = episodeCount.coerceAtLeast(0)
    val episodeCountLabel = if (safeEpCount == 1) "1 saved ep" else "$safeEpCount saved eps"

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 14.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.Bottom
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = formatBytes(totalUsed),
                    style = MaterialTheme.typography.headlineSmall,
                    fontWeight = FontWeight.ExtraBold,
                    color = auraColors.textPrimary
                )
                Text(
                    text = "App data · $episodeCountLabel",
                    style = MaterialTheme.typography.bodySmall,
                    color = auraColors.textMuted,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
            Spacer(modifier = Modifier.width(8.dp))
            Surface(
                shape = RoundedCornerShape(50),
                color = auraColors.surface2
            ) {
                Text(
                    text = if (hasMeasuredFree) "${formatBytes(safeFree)} free" else "Measuring...",
                    fontFamily = JetBrainsMono,
                    fontSize = 11.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = auraColors.textSecondary,
                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp)
                )
            }
        }

        // Visual segmented storage bar
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .height(8.dp)
                .clip(RoundedCornerShape(50))
                .background(auraColors.surface3)
        ) {
            if (animatedDownloadsWeight > 0.001f) {
                Box(
                    modifier = Modifier
                        .fillMaxHeight()
                        .weight(animatedDownloadsWeight)
                        .background(auraColors.accent)
                )
            }
            if (animatedCacheWeight > 0.001f) {
                Box(
                    modifier = Modifier
                        .fillMaxHeight()
                        .weight(animatedCacheWeight)
                        .background(auraColors.warning)
                )
            }
            if (remainingWeight > 0.001f) {
                Spacer(modifier = Modifier.weight(remainingWeight))
            }
        }

        // Legend row
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(16.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            StorageLegendItem(
                dotColor = auraColors.accent,
                label = "Downloads",
                value = formatBytes(safeDownloads)
            )
            StorageLegendItem(
                dotColor = auraColors.warning,
                label = "Temp Cache",
                value = formatBytes(safeCache)
            )
        }
    }
}

@Composable
private fun StorageLegendItem(
    dotColor: Color,
    label: String,
    value: String
) {
    val auraColors = LocalAuraColors.current
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        Box(
            modifier = Modifier
                .size(8.dp)
                .clip(CircleShape)
                .background(dotColor)
        )
        Text(
            text = "$label · $value",
            style = MaterialTheme.typography.labelSmall,
            color = auraColors.textSecondary
        )
    }
}

@Composable
internal fun SettingsAboutDialog(
    context: Context,
    onDismiss: () -> Unit
) {
    val auraColors = LocalAuraColors.current
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = auraColors.surface1,
        titleContentColor = auraColors.textPrimary,
        textContentColor = auraColors.textSecondary,
        title = {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Image(
                    painter = painterResource(id = R.drawable.aura_logo),
                    contentDescription = "AuraStream",
                    modifier = Modifier
                        .size(36.dp)
                        .clip(RoundedCornerShape(10.dp))
                )
                Spacer(modifier = Modifier.width(10.dp))
                Column {
                    Text(
                        text = stringResource(R.string.app_name),
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold
                    )
                    Text(
                        text = "v${BuildConfig.VERSION_NAME}",
                        style = MaterialTheme.typography.labelSmall,
                        color = auraColors.accent
                    )
                }
            }
        },
        text = {
            Column(
                modifier = Modifier.verticalScroll(androidx.compose.foundation.rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Text(
                    text = if (AuraSecurityGuard.isPublicRestrictedUi) {
                        "AuraStream Public Edition"
                    } else {
                        "${AuraAdsManager.editionBadgeLabel()} · ${BuildConfig.APPLICATION_ID}"
                    },
                    style = MaterialTheme.typography.labelMedium,
                    color = auraColors.textSecondary
                )
                Text(
                    text = "Official Download: ${AppUpdater.OFFICIAL_DOWNLOAD_PAGE_URL}",
                    style = MaterialTheme.typography.labelSmall,
                    color = auraColors.textMuted
                )
                if (AuraAdsManager.isAdsEnabled && !AuraSecurityGuard.isPublicRestrictedUi) {
                    Text(
                        text = "Ad Status: ${AuraAdsManager.adMobDiagnosticsSummary()}",
                        style = MaterialTheme.typography.labelSmall,
                        color = auraColors.textMuted
                    )
                }
                Text(
                    text = stringResource(R.string.brand_attribution),
                    style = MaterialTheme.typography.bodySmall,
                    color = auraColors.textPrimary
                )
            }
        },
        confirmButton = {
            Button(
                onClick = onDismiss,
                colors = ButtonDefaults.buttonColors(
                    containerColor = auraColors.accent,
                    contentColor = auraColors.onAccent
                ),
                modifier = Modifier.heightIn(min = 48.dp)
            ) {
                Text(stringResource(R.string.action_done), fontWeight = FontWeight.Bold)
            }
        },
        dismissButton = {
            TextButton(
                onClick = {
                    onDismiss()
                    AppUpdater.openOfficialDownloadPage(context)
                },
                colors = ButtonDefaults.textButtonColors(contentColor = auraColors.accent),
                modifier = Modifier
                    .heightIn(min = 48.dp)
                    .testTag("about_visit_store_button")
            ) {
                Text(stringResource(R.string.action_visit_store), fontWeight = FontWeight.SemiBold)
            }
        }
    )
}

@Composable
internal fun SettingsUpdateDialog(
    context: Context,
    uiState: AuraUiState,
    viewModel: AuraViewModel,
    onDismiss: () -> Unit
) {
    val auraColors = LocalAuraColors.current
    val updateState = uiState.appUpdateState
    val dialogUpdate = updateState.availableUpdate ?: return
    val isReadyToInstall = !updateState.downloadedApkPath.isNullOrBlank() && !updateState.isDownloading

    AlertDialog(
        onDismissRequest = { if (!updateState.isDownloading) onDismiss() },
        containerColor = auraColors.surface1,
        titleContentColor = auraColors.textPrimary,
        textContentColor = auraColors.textSecondary,
        title = {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(
                    imageVector = Icons.Default.SystemUpdate,
                    contentDescription = null,
                    tint = auraColors.accent,
                    modifier = Modifier.size(22.dp)
                )
                Spacer(modifier = Modifier.width(8.dp))
                Text(stringResource(R.string.update_dialog_version_title, dialogUpdate.versionName))
            }
        },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                val sourceLabel = when {
                    dialogUpdate.downloadUrl.contains("pages.dev", ignoreCase = true) ||
                        dialogUpdate.downloadUrl.contains("r2.dev", ignoreCase = true) -> "Official Store CDN (Free)"
                    else -> "Official Release"
                }
                Text(
                    text = buildString {
                        append("Current: v${BuildConfig.VERSION_NAME}")
                        if (dialogUpdate.sizeBytes > 0L) {
                            append(" · ${formatBytes(dialogUpdate.sizeBytes)}")
                        }
                        append(" · $sourceLabel")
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
                    colors = ButtonDefaults.outlinedButtonColors(contentColor = auraColors.accent),
                    border = BorderStroke(1.dp, auraColors.accent.copy(alpha = 0.5f)),
                    modifier = Modifier
                        .heightIn(min = 48.dp)
                        .testTag("settings_update_cancel_button")
                ) {
                    Text(stringResource(R.string.action_cancel), fontWeight = FontWeight.SemiBold)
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
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = auraColors.accent,
                        contentColor = auraColors.onAccent
                    ),
                    modifier = Modifier
                        .heightIn(min = 48.dp)
                        .testTag("settings_update_install_button")
                ) {
                    Text(
                        text = stringResource(
                            if (isReadyToInstall) R.string.action_install_update
                            else R.string.action_download_and_install
                        ),
                        fontWeight = FontWeight.Bold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
        },
        dismissButton = {
            if (!updateState.isDownloading) {
                Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    TextButton(
                        onClick = { AppUpdater.openOfficialDownloadPage(context) },
                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 8.dp),
                        colors = ButtonDefaults.textButtonColors(contentColor = auraColors.accent),
                        modifier = Modifier
                            .heightIn(min = 48.dp)
                            .testTag("settings_update_store_button")
                    ) {
                        Text(
                            text = stringResource(R.string.action_store_page),
                            fontWeight = FontWeight.SemiBold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                    TextButton(
                        onClick = onDismiss,
                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 8.dp),
                        colors = ButtonDefaults.textButtonColors(contentColor = auraColors.textSecondary),
                        modifier = Modifier.heightIn(min = 48.dp)
                    ) {
                        Text(stringResource(R.string.action_later), maxLines = 1)
                    }
                }
            }
        }
    )
}
