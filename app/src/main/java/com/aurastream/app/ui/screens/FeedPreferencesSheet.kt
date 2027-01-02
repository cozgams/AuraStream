package com.aurastream.app.ui.screens

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.aurastream.app.data.BlContentMode
import com.aurastream.app.data.FeedContentFilter
import com.aurastream.app.ui.AuraUiState
import com.aurastream.app.ui.AuraViewModel
import com.aurastream.app.ui.components.formatGenreTagLabel
import com.aurastream.app.ui.theme.JetBrainsMono
import com.aurastream.app.ui.theme.LocalAuraColors
import java.util.Locale

/**
 * Feed Preferences segmented controls and modal bottom sheet for controlling Boys' Love (BL)
 * visibility, custom muted genre tags, and per-video "Not Interested" signals.
 *
 * Zero emojis. Matches AuraStream's light/dark theme tokens and 48dp touch targets.
 * This App Created by AAA. All rights reserved.
 */
@Composable
internal fun BlVisibilitySegmentedControl(
    selectedMode: BlContentMode,
    onSelectMode: (BlContentMode) -> Unit,
    modifier: Modifier = Modifier
) {
    val auraColors = LocalAuraColors.current
    Row(
        modifier = modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(14.dp))
            .background(auraColors.surface2)
            .padding(4.dp),
        horizontalArrangement = Arrangement.spacedBy(4.dp)
    ) {
        BlContentMode.entries.forEach { mode ->
            val selected = selectedMode == mode
            val icon = when (mode) {
                BlContentMode.OFF -> Icons.Default.Visibility
                BlContentMode.SHOW_LESS -> Icons.Default.RemoveCircleOutline
                BlContentMode.HIDE -> Icons.Default.VisibilityOff
            }
            Surface(
                onClick = { onSelectMode(mode) },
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
                    .testTag("settings_bl_mode_${mode.name.lowercase(Locale.ROOT)}")
            ) {
                Box(
                    contentAlignment = Alignment.Center,
                    modifier = Modifier.padding(horizontal = 3.dp, vertical = 8.dp)
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(3.5.dp)
                    ) {
                        Icon(
                            imageVector = icon,
                            contentDescription = null,
                            tint = when {
                                selected && auraColors.isDark -> auraColors.onAccent
                                selected -> auraColors.accent
                                else -> auraColors.textSecondary
                            },
                            modifier = Modifier.size(13.5.dp)
                        )
                        Text(
                            text = mode.label,
                            fontSize = 12.sp,
                            fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                            color = when {
                                selected && auraColors.isDark -> auraColors.onAccent
                                selected -> auraColors.accent
                                else -> auraColors.textSecondary
                            },
                            maxLines = 1,
                            softWrap = false,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
            }
        }
    }
}

internal fun blModeSummaryDescription(mode: BlContentMode): String = when (mode) {
    BlContentMode.HIDE ->
        "Hidden across Home, Categories, Rankings, Related, and general Search. Direct BL searches still work."
    BlContentMode.SHOW_LESS ->
        "Pushed to the bottom of feeds and excluded from For You discovery blends."
    BlContentMode.OFF ->
        "All catalog genres are shown normally across feeds and categories."
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
internal fun FeedPreferencesModalSheet(
    uiState: AuraUiState,
    viewModel: AuraViewModel,
    onDismiss: () -> Unit
) {
    val auraColors = LocalAuraColors.current
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    var showAllCatalogTags by remember { mutableStateOf(false) }

    LaunchedEffect(uiState.tagGroups.isEmpty(), uiState.offlineOnlyMode) {
        if (uiState.tagGroups.isEmpty() && !uiState.offlineOnlyMode && !uiState.isRefreshingCatalog) {
            viewModel.refreshTrendingSearches(silent = true)
        }
    }

    val presetCanonKeys = remember {
        FeedContentFilter.PRESET_MUTED_TAGS.map { FeedContentFilter.canonicalTagKey(it.rawTag) }.toSet()
    }

    val customMutedTags = remember(uiState.hiddenTags, presetCanonKeys) {
        uiState.hiddenTags
            .asSequence()
            .filter { it.isNotBlank() && it !in presetCanonKeys }
            .sorted()
            .map { canon ->
                val label = formatGenreTagLabel(FeedContentFilter.displayLabelForCanonicalTag(canon)).ifBlank { canon }
                canon to label
            }
            .toList()
    }

    val extraCatalogTags = remember(uiState.tagGroups, presetCanonKeys, customMutedTags) {
        val seen = HashSet<String>(presetCanonKeys)
        customMutedTags.forEach { seen.add(it.first) }
        seen.add("男同")
        uiState.tagGroups
            .asSequence()
            .flatMap { it.tags.asSequence() }
            .sortedByDescending { it.hotScore }
            .mapNotNull { tag ->
                val rawKey = tag.rawName.ifBlank { tag.name }
                val canon = FeedContentFilter.canonicalTagKey(rawKey)
                if (canon.isEmpty() || !seen.add(canon)) return@mapNotNull null
                val label = formatGenreTagLabel(FeedContentFilter.displayLabelForCanonicalTag(canon).ifBlank { tag.name })
                if (label.isBlank()) null else canon to label
            }
            .take(28)
            .toList()
    }

    val hasAnyActiveFilter = uiState.blContentMode != BlContentMode.OFF ||
        uiState.hiddenTags.isNotEmpty() ||
        uiState.dismissedVideoIds.isNotEmpty() ||
        uiState.dislikedTagWeights.isNotEmpty()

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
                .padding(horizontal = 16.dp)
                .padding(bottom = 24.dp)
                .testTag("feed_preferences_sheet"),
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            // Header
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "Feed Preferences",
                        style = MaterialTheme.typography.titleLarge,
                        fontWeight = FontWeight.Bold,
                        color = auraColors.textPrimary
                    )
                    Text(
                        text = "Control genre visibility, muted tags & hidden videos",
                        style = MaterialTheme.typography.bodySmall,
                        color = auraColors.textMuted
                    )
                }
                IconButton(
                    onClick = onDismiss,
                    modifier = Modifier.size(48.dp)
                ) {
                    Icon(
                        imageVector = Icons.Default.Close,
                        contentDescription = "Close",
                        tint = auraColors.textMuted,
                        modifier = Modifier.size(20.dp)
                    )
                }
            }

            // 1. Boys' Love (BL) Visibility Card
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(16.dp))
                    .background(auraColors.surface2.copy(alpha = if (auraColors.isDark) 0.55f else 0.72f))
                    .border(0.75.dp, auraColors.borderAlpha(0.72f), RoundedCornerShape(16.dp))
                    .padding(14.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = "Boys' Love (BL) Content",
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.Bold,
                        color = auraColors.textPrimary
                    )
                    Surface(
                        shape = RoundedCornerShape(50),
                        color = if (uiState.blContentMode == BlContentMode.OFF) auraColors.surface1 else auraColors.accentSoft
                    ) {
                        Text(
                            text = uiState.blContentMode.label,
                            fontFamily = JetBrainsMono,
                            fontSize = 10.5.sp,
                            fontWeight = FontWeight.Bold,
                            color = if (uiState.blContentMode == BlContentMode.OFF) auraColors.textMuted else auraColors.accent,
                            modifier = Modifier.padding(horizontal = 9.dp, vertical = 3.dp)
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

            // 2. Muted Genre & Trope Tags
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(16.dp))
                    .background(auraColors.surface2.copy(alpha = if (auraColors.isDark) 0.55f else 0.72f))
                    .border(0.75.dp, auraColors.borderAlpha(0.72f), RoundedCornerShape(16.dp))
                    .padding(14.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "Hidden Genres & Tags",
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.Bold,
                            color = auraColors.textPrimary
                        )
                        Text(
                            text = "Tap any tag below to mute or restore it in your feeds",
                            style = MaterialTheme.typography.bodySmall,
                            color = auraColors.textMuted
                        )
                    }
                    if (uiState.hiddenTags.isNotEmpty()) {
                        Surface(
                            shape = RoundedCornerShape(50),
                            color = auraColors.danger.copy(alpha = 0.14f)
                        ) {
                            Text(
                                text = "${uiState.hiddenTags.size} muted",
                                fontFamily = JetBrainsMono,
                                fontSize = 10.5.sp,
                                fontWeight = FontWeight.Bold,
                                color = auraColors.danger,
                                modifier = Modifier.padding(horizontal = 9.dp, vertical = 3.dp)
                            )
                        }
                    }
                }

                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    FeedContentFilter.PRESET_MUTED_TAGS.forEach { preset ->
                        val canon = FeedContentFilter.canonicalTagKey(preset.rawTag)
                        val isMuted = uiState.hiddenTags.contains(canon)
                        MutedTagChip(
                            label = preset.displayLabel,
                            muted = isMuted,
                            testTag = "feed_pref_tag_${canon}",
                            onClick = { viewModel.toggleHiddenTag(preset.rawTag) }
                        )
                    }
                    customMutedTags.forEach { (canon, displayLabel) ->
                        MutedTagChip(
                            label = displayLabel,
                            muted = true,
                            testTag = "feed_pref_custom_tag_${canon}",
                            onClick = { viewModel.toggleHiddenTag(canon) }
                        )
                    }
                }

                if (extraCatalogTags.isNotEmpty()) {
                    HorizontalDivider(color = auraColors.borderAlpha(0.45f), thickness = 0.6.dp)
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 48.dp)
                            .clip(RoundedCornerShape(10.dp))
                            .clickable { showAllCatalogTags = !showAllCatalogTags }
                            .padding(vertical = 4.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = if (showAllCatalogTags) "Hide More Catalog Tags" else "More Catalog Tags (${extraCatalogTags.size})",
                            style = MaterialTheme.typography.labelLarge,
                            fontWeight = FontWeight.SemiBold,
                            color = auraColors.accent
                        )
                        Icon(
                            imageVector = if (showAllCatalogTags) Icons.Default.ExpandLess else Icons.Default.ExpandMore,
                            contentDescription = null,
                            tint = auraColors.accent,
                            modifier = Modifier.size(20.dp)
                        )
                    }
                    if (showAllCatalogTags) {
                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            extraCatalogTags.forEach { (canon, displayLabel) ->
                                val isMuted = uiState.hiddenTags.contains(canon)
                                MutedTagChip(
                                    label = displayLabel,
                                    muted = isMuted,
                                    testTag = "feed_pref_extra_tag_$canon",
                                    onClick = { viewModel.toggleHiddenTag(canon) }
                                )
                            }
                        }
                    }
                }
            }

            // 3. Hidden Videos ("Not Interested") & Taste Signals
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(16.dp))
                    .background(auraColors.surface2.copy(alpha = if (auraColors.isDark) 0.55f else 0.72f))
                    .border(0.75.dp, auraColors.borderAlpha(0.72f), RoundedCornerShape(16.dp))
                    .padding(14.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "Not Interested & Taste Signals",
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.Bold,
                            color = auraColors.textPrimary
                        )
                        Text(
                            text = if (uiState.dismissedVideoIds.isEmpty() && uiState.dislikedTagWeights.isEmpty()) {
                                "Use More -> Not Interested on any video to hide it and tune recommendations"
                            } else {
                                "${uiState.dismissedVideoIds.size} hidden ${if (uiState.dismissedVideoIds.size == 1) "video" else "videos"} · ${uiState.dislikedTagWeights.size} down-ranked tag signals"
                            },
                            style = MaterialTheme.typography.bodySmall,
                            color = auraColors.textSecondary
                        )
                    }
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    OutlinedButton(
                        onClick = { viewModel.clearDismissedVideos() },
                        enabled = uiState.dismissedVideoIds.isNotEmpty() || uiState.dislikedTagWeights.isNotEmpty(),
                        shape = RoundedCornerShape(12.dp),
                        modifier = Modifier
                            .weight(1f)
                            .heightIn(min = 48.dp)
                            .testTag("feed_pref_restore_hidden_btn")
                    ) {
                        Text(
                            text = "Restore Hidden",
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                    TextButton(
                        onClick = { viewModel.resetFeedPreferences() },
                        enabled = hasAnyActiveFilter,
                        shape = RoundedCornerShape(12.dp),
                        modifier = Modifier
                            .weight(1f)
                            .heightIn(min = 48.dp)
                            .testTag("feed_pref_reset_all_btn")
                    ) {
                        Text(
                            text = "Reset All",
                            color = if (hasAnyActiveFilter) auraColors.danger else auraColors.textMuted,
                            maxLines = 1
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun MutedTagChip(
    label: String,
    muted: Boolean,
    testTag: String,
    onClick: () -> Unit
) {
    val auraColors = LocalAuraColors.current
    val bgColor = if (muted) {
        auraColors.danger.copy(alpha = if (auraColors.isDark) 0.22f else 0.12f)
    } else {
        auraColors.surface1
    }
    val borderColor = if (muted) {
        auraColors.danger.copy(alpha = 0.55f)
    } else {
        auraColors.borderAlpha(0.8f)
    }
    val contentColor = if (muted) auraColors.danger else auraColors.textPrimary
    Surface(
        onClick = onClick,
        shape = RoundedCornerShape(50),
        color = bgColor,
        border = BorderStroke(if (muted) 1.dp else 0.75.dp, borderColor),
        modifier = Modifier
            .heightIn(min = 40.dp)
            .testTag(testTag)
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(5.dp),
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp)
        ) {
            Icon(
                imageVector = if (muted) Icons.Default.Block else Icons.Default.Add,
                contentDescription = null,
                tint = contentColor,
                modifier = Modifier.size(14.dp)
            )
            Text(
                text = label,
                style = MaterialTheme.typography.labelMedium,
                fontWeight = if (muted) FontWeight.Bold else FontWeight.Medium,
                color = contentColor,
                maxLines = 1
            )
        }
    }
}
