package com.aurastream.app.ui.components

import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.HelpOutline
import androidx.compose.material.icons.automirrored.filled.OpenInNew
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.aurastream.app.data.AuraGeminiKeyManager
import com.aurastream.app.data.GeminiKeyPoolState
import com.aurastream.app.data.GeminiKeySlot
import com.aurastream.app.data.GeminiKeyStatus
import com.aurastream.app.ui.AuraUiState
import com.aurastream.app.ui.AuraViewModel
import com.aurastream.app.ui.theme.JetBrainsMono
import com.aurastream.app.ui.theme.LocalAuraColors

private val EmeraldGreen = Color(0xFF10B981)
private val AmberCooldown = Color(0xFFF59E0B)
private val CrimsonRed = Color(0xFFEF4444)

@Composable
fun AuraFirstLaunchApiKeyDialog(
    uiState: AuraUiState,
    viewModel: AuraViewModel
) {
    val poolState by AuraGeminiKeyManager.poolState.collectAsStateWithLifecycle()
    val isPublicEdition = AuraGeminiKeyManager.isPublicAdsEdition()

    val shouldShowAutoFirstLaunch = isPublicEdition &&
        !uiState.isLoadingFeed &&
        !uiState.apiKeyPromptDismissed &&
        !poolState.hasAnyKey

    val visible = uiState.showApiKeySetupModal || shouldShowAutoFirstLaunch
    if (!visible) return

    val auraColors = LocalAuraColors.current

    Dialog(
        onDismissRequest = { viewModel.closeApiKeySetupModal(markDismissed = true) },
        properties = DialogProperties(usePlatformDefaultWidth = false)
    ) {
        Surface(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 20.dp)
                .widthIn(max = 560.dp)
                .testTag("first_launch_api_key_dialog"),
            shape = RoundedCornerShape(22.dp),
            color = auraColors.surface1,
            tonalElevation = 10.dp
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState())
                    .padding(18.dp),
                verticalArrangement = Arrangement.spacedBy(14.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                        modifier = Modifier.weight(1f)
                    ) {
                        Box(
                            modifier = Modifier
                                .size(38.dp)
                                .clip(RoundedCornerShape(11.dp))
                                .background(auraColors.accentSoft),
                            contentAlignment = Alignment.Center
                        ) {
                            Icon(
                                imageVector = Icons.Default.Key,
                                contentDescription = null,
                                tint = auraColors.accent,
                                modifier = Modifier.size(20.dp)
                            )
                        }
                        Column {
                            Text(
                                text = "Google AI Studio Key Pool",
                                style = MaterialTheme.typography.titleMedium,
                                fontWeight = FontWeight.Bold,
                                color = auraColors.textPrimary
                            )
                            Text(
                                text = "Enable AI English Voice Dubbing & Neural Translation",
                                style = MaterialTheme.typography.bodySmall,
                                color = auraColors.textSecondary
                            )
                        }
                    }
                    IconButton(
                        onClick = { viewModel.closeApiKeySetupModal(markDismissed = true) },
                        modifier = Modifier
                            .size(48.dp)
                            .testTag("close_api_key_dialog_button")
                    ) {
                        Icon(
                            imageVector = Icons.Default.Close,
                            contentDescription = "Close API Key Setup",
                            tint = auraColors.textSecondary
                        )
                    }
                }

                AuraGeminiKeyPoolContent(
                    uiState = uiState,
                    poolState = poolState,
                    viewModel = viewModel,
                    alwaysExpandGuide = true
                )

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    if (poolState.activeGreenCount > 0) {
                        Button(
                            onClick = { viewModel.closeApiKeySetupModal(markDismissed = true) },
                            colors = ButtonDefaults.buttonColors(containerColor = EmeraldGreen),
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(min = 48.dp)
                                .testTag("finish_api_key_setup_button")
                        ) {
                            Icon(
                                imageVector = Icons.Default.CheckCircle,
                                contentDescription = null,
                                modifier = Modifier.size(18.dp)
                            )
                            Spacer(modifier = Modifier.width(8.dp))
                            Text(
                                text = "Continue with ${poolState.activeGreenCount} Active Key(s)",
                                fontWeight = FontWeight.Bold
                            )
                        }
                    } else {
                        OutlinedButton(
                            onClick = { viewModel.closeApiKeySetupModal(markDismissed = true) },
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(min = 48.dp)
                                .testTag("skip_api_key_setup_button")
                        ) {
                            Text(
                                text = "Skip for Now (Use Built-In Offline Dictionary)",
                                fontSize = 12.sp,
                                fontWeight = FontWeight.SemiBold,
                                color = auraColors.textSecondary
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
fun AuraGeminiKeyPoolSection(
    uiState: AuraUiState,
    viewModel: AuraViewModel
) {
    val poolState by AuraGeminiKeyManager.poolState.collectAsStateWithLifecycle()
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 14.dp, vertical = 12.dp)
            .testTag("settings_gemini_key_pool_section"),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        AuraGeminiKeyPoolContent(
            uiState = uiState,
            poolState = poolState,
            viewModel = viewModel,
            alwaysExpandGuide = !poolState.hasAnyKey
        )
    }
}

@Composable
private fun AuraGeminiKeyPoolContent(
    uiState: AuraUiState,
    poolState: GeminiKeyPoolState,
    viewModel: AuraViewModel,
    alwaysExpandGuide: Boolean
) {
    val auraColors = LocalAuraColors.current
    val context = LocalContext.current
    val isPublicEdition = AuraGeminiKeyManager.isPublicAdsEdition()

    var keyInputText by remember { mutableStateOf("") }
    var showGuide by remember(alwaysExpandGuide) { mutableStateOf(alwaysExpandGuide) }

    val statusColor = when {
        poolState.overallStatus == GeminiKeyStatus.ACTIVE_GREEN -> EmeraldGreen
        poolState.overallStatus == GeminiKeyStatus.COOLDOWN_AMBER -> AmberCooldown
        poolState.overallStatus == GeminiKeyStatus.CHECKING -> auraColors.accent
        !isPublicEdition && !poolState.hasAnyKey -> EmeraldGreen
        else -> CrimsonRed
    }

    val statusTitle = when {
        !isPublicEdition && !poolState.hasAnyKey ->
            "PERSONAL EDITION: FIREBASE AI ACTIVE (OPTIONAL KEY POOL)"
        else -> poolState.overallHeadline
    }

    // 1. Live Green / Amber / Red Health Banner
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(14.dp))
            .background(statusColor.copy(alpha = 0.12f))
            .border(1.dp, statusColor.copy(alpha = 0.50f), RoundedCornerShape(14.dp))
            .padding(12.dp)
            .testTag("gemini_key_health_banner"),
        verticalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier.weight(1f)
            ) {
                Box(
                    modifier = Modifier
                        .size(11.dp)
                        .clip(CircleShape)
                        .background(statusColor)
                )
                Text(
                    text = statusTitle,
                    fontFamily = JetBrainsMono,
                    fontSize = 11.sp,
                    fontWeight = FontWeight.Bold,
                    color = statusColor
                )
            }
            if (uiState.cloudSynced) {
                Surface(
                    shape = RoundedCornerShape(6.dp),
                    color = auraColors.surface2
                ) {
                    Text(
                        text = "CLOUD SYNCED",
                        fontFamily = JetBrainsMono,
                        fontSize = 9.5.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = auraColors.accent,
                        modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                    )
                }
            }
        }
        Text(
            text = if (poolState.hasAnyKey) {
                "Proxy-style rotation distributes AI translation & English voice dubbing across ${poolState.slots.size} key(s) and auto-switches on rate limits. Synced to your Firebase vault."
            } else {
                "Add 1 or multiple free Google AI Studio API keys. Keys rotate automatically to prevent rate limits and sync to your Firebase account so you only add them once."
            },
            style = MaterialTheme.typography.bodySmall,
            fontSize = 11.5.sp,
            color = auraColors.textSecondary
        )
        Text(
            text = "Models: ${AuraGeminiKeyManager.MODEL_PRIMARY} + ${AuraGeminiKeyManager.MODEL_FAST_LITE} + ${AuraGeminiKeyManager.MODEL_TTS}",
            fontFamily = JetBrainsMono,
            fontSize = 10.sp,
            fontWeight = FontWeight.Medium,
            color = auraColors.textMuted
        )
    }

    // 2. Step-by-Step Google AI Studio Guide + One-Tap Launcher
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(14.dp))
            .background(auraColors.surface2.copy(alpha = 0.65f))
            .border(0.75.dp, auraColors.borderSubtle, RoundedCornerShape(14.dp))
            .padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clickable { showGuide = !showGuide },
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Icon(
                    imageVector = Icons.AutoMirrored.Filled.HelpOutline,
                    contentDescription = null,
                    tint = auraColors.accent,
                    modifier = Modifier.size(17.dp)
                )
                Text(
                    text = "How to Get Free Google AI Studio API Keys",
                    style = MaterialTheme.typography.labelLarge,
                    fontWeight = FontWeight.SemiBold,
                    color = auraColors.textPrimary
                )
            }
            Icon(
                imageVector = if (showGuide) Icons.Default.ExpandLess else Icons.Default.ExpandMore,
                contentDescription = if (showGuide) "Hide guide" else "Show guide",
                tint = auraColors.textMuted,
                modifier = Modifier.size(18.dp)
            )
        }

        AnimatedVisibility(visible = showGuide) {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    text = "Step 1: Tap 'Open Google AI Studio' below and sign in with any Google account.\n" +
                        "Step 2: Tap 'Create API key' and copy the key.\n" +
                        "Step 3: Paste 1 or multiple keys below (from different Google projects) and tap 'Verify & Add'. AuraStream automatically rotates keys when one hits a rate limit.",
                    style = MaterialTheme.typography.bodySmall,
                    fontSize = 11.5.sp,
                    color = auraColors.textSecondary
                )
            }
        }

        FilledTonalButton(
            onClick = {
                runCatching {
                    val intent = Intent(
                        Intent.ACTION_VIEW,
                        Uri.parse(AuraGeminiKeyManager.GOOGLE_AI_STUDIO_KEY_URL)
                    ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    context.startActivity(intent)
                }
            },
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 48.dp)
                .testTag("open_google_ai_studio_button")
        ) {
            Icon(
                imageVector = Icons.AutoMirrored.Filled.OpenInNew,
                contentDescription = null,
                modifier = Modifier.size(16.dp)
            )
            Spacer(modifier = Modifier.width(8.dp))
            Text(
                text = "Open Google AI Studio (aistudio.google.com/apikey)",
                fontSize = 12.sp,
                fontWeight = FontWeight.Bold
            )
        }
    }

    // 3. Multi-Key Input & Live Verification Controls
    OutlinedTextField(
        value = keyInputText,
        onValueChange = { keyInputText = it },
        label = { Text("Paste 1 or multiple Google AI Studio API keys") },
        placeholder = { Text("Paste API key(s) here (separate multiple keys with newline or comma)") },
        minLines = 2,
        maxLines = 4,
        modifier = Modifier
            .fillMaxWidth()
            .testTag("gemini_key_input_field")
    )

    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        OutlinedButton(
            onClick = {
                val clip = readClipboardText(context)
                if (clip.isNotBlank()) {
                    keyInputText = if (keyInputText.isBlank()) clip else "$keyInputText\n$clip"
                } else {
                    viewModel.showToast("Clipboard is empty")
                }
            },
            modifier = Modifier
                .heightIn(min = 48.dp)
                .testTag("paste_gemini_key_button")
        ) {
            Icon(
                imageVector = Icons.Default.ContentPaste,
                contentDescription = "Paste API Key",
                modifier = Modifier.size(16.dp)
            )
            Spacer(modifier = Modifier.width(6.dp))
            Text("Paste", fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
        }

        Button(
            onClick = {
                val raw = keyInputText.trim()
                viewModel.addAndVerifyGeminiKeys(raw)
                if (AuraGeminiKeyManager.parseBulkKeys(raw).isNotEmpty()) {
                    keyInputText = ""
                }
            },
            enabled = !poolState.isCheckingAll && keyInputText.isNotBlank(),
            colors = ButtonDefaults.buttonColors(containerColor = auraColors.accent),
            modifier = Modifier
                .weight(1f)
                .heightIn(min = 48.dp)
                .testTag("verify_add_gemini_key_button")
        ) {
            if (poolState.isCheckingAll) {
                CircularProgressIndicator(
                    color = Color.White,
                    strokeWidth = 2.dp,
                    modifier = Modifier.size(15.dp)
                )
                Spacer(modifier = Modifier.width(8.dp))
                Text("Checking...", fontSize = 12.sp, fontWeight = FontWeight.Bold)
            } else {
                Icon(
                    imageVector = Icons.Default.VerifiedUser,
                    contentDescription = null,
                    modifier = Modifier.size(16.dp)
                )
                Spacer(modifier = Modifier.width(6.dp))
                Text("Verify & Add Key(s)", fontSize = 12.sp, fontWeight = FontWeight.Bold)
            }
        }
    }

    // 4. Active Rotation Pool List & Per-Key Health Checker
    if (poolState.slots.isNotEmpty()) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = "KEY ROTATION POOL (${poolState.slots.size}/${AuraGeminiKeyManager.MAX_KEY_POOL_SIZE})",
                fontFamily = JetBrainsMono,
                fontSize = 11.sp,
                fontWeight = FontWeight.Bold,
                color = auraColors.textSecondary
            )
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                TextButton(
                    onClick = { viewModel.verifyAllGeminiKeys() },
                    enabled = !poolState.isCheckingAll,
                    modifier = Modifier
                        .heightIn(min = 48.dp)
                        .testTag("recheck_all_gemini_keys_button")
                ) {
                    Icon(
                        imageVector = Icons.Default.Refresh,
                        contentDescription = "Check All Keys",
                        modifier = Modifier.size(15.dp)
                    )
                    Spacer(modifier = Modifier.width(4.dp))
                    Text("Check All", fontSize = 11.5.sp, fontWeight = FontWeight.SemiBold)
                }
                if (poolState.slots.size > 1) {
                    TextButton(
                        onClick = { viewModel.clearAllGeminiKeys() },
                        modifier = Modifier
                            .heightIn(min = 48.dp)
                            .testTag("clear_all_gemini_keys_button")
                    ) {
                        Text(
                            text = "Clear All",
                            fontSize = 11.5.sp,
                            color = auraColors.danger
                        )
                    }
                }
            }
        }

        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            poolState.slots.forEachIndexed { index, slot ->
                GeminiKeySlotRow(
                    index = index + 1,
                    slot = slot,
                    onRecheck = { viewModel.verifySingleGeminiKey(slot.rawKey) },
                    onRemove = { viewModel.removeGeminiKey(slot.rawKey) }
                )
            }
        }
    }
}

@Composable
private fun GeminiKeySlotRow(
    index: Int,
    slot: GeminiKeySlot,
    onRecheck: () -> Unit,
    onRemove: () -> Unit
) {
    val auraColors = LocalAuraColors.current
    val badgeColor = when (slot.status) {
        GeminiKeyStatus.ACTIVE_GREEN -> EmeraldGreen
        GeminiKeyStatus.COOLDOWN_AMBER -> AmberCooldown
        GeminiKeyStatus.CHECKING -> auraColors.accent
        GeminiKeyStatus.UNCHECKED -> auraColors.textMuted
        GeminiKeyStatus.INVALID_RED -> CrimsonRed
    }
    val badgeLabel = when (slot.status) {
        GeminiKeyStatus.ACTIVE_GREEN -> "ACTIVE"
        GeminiKeyStatus.COOLDOWN_AMBER -> "COOLDOWN"
        GeminiKeyStatus.CHECKING -> "CHECKING"
        GeminiKeyStatus.UNCHECKED -> "SAVED"
        GeminiKeyStatus.INVALID_RED -> "INACTIVE"
    }

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .background(auraColors.surface2)
            .border(0.75.dp, badgeColor.copy(alpha = 0.45f), RoundedCornerShape(12.dp))
            .padding(horizontal = 12.dp, vertical = 8.dp)
            .testTag("gemini_key_slot_$index"),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(3.dp)
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Box(
                    modifier = Modifier
                        .size(9.dp)
                        .clip(CircleShape)
                        .background(badgeColor)
                )
                Text(
                    text = "#$index • ${slot.maskedKey}",
                    fontFamily = JetBrainsMono,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.Bold,
                    color = auraColors.textPrimary,
                    maxLines = 1,
                    softWrap = false,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f, fill = false)
                )
                Surface(
                    shape = RoundedCornerShape(5.dp),
                    color = badgeColor.copy(alpha = 0.16f)
                ) {
                    Text(
                        text = badgeLabel,
                        fontFamily = JetBrainsMono,
                        fontSize = 9.5.sp,
                        fontWeight = FontWeight.Bold,
                        color = badgeColor,
                        maxLines = 1,
                        softWrap = false,
                        modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                    )
                }
            }
            Text(
                text = "${slot.statusMessage} • ${slot.requestsServed} reqs served",
                style = MaterialTheme.typography.bodySmall,
                fontSize = 11.sp,
                color = auraColors.textSecondary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }

        Row(verticalAlignment = Alignment.CenterVertically) {
            IconButton(
                onClick = onRecheck,
                modifier = Modifier
                    .size(48.dp)
                    .testTag("recheck_gemini_key_$index")
            ) {
                Icon(
                    imageVector = Icons.Default.Refresh,
                    contentDescription = "Check Key #$index",
                    tint = auraColors.textSecondary,
                    modifier = Modifier.size(18.dp)
                )
            }
            IconButton(
                onClick = onRemove,
                modifier = Modifier
                    .size(48.dp)
                    .testTag("remove_gemini_key_$index")
            ) {
                Icon(
                    imageVector = Icons.Default.DeleteOutline,
                    contentDescription = "Remove Key #$index",
                    tint = auraColors.danger,
                    modifier = Modifier.size(18.dp)
                )
            }
        }
    }
}

private fun readClipboardText(context: Context): String {
    return runCatching {
        val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
        cm?.primaryClip?.getItemAt(0)?.coerceToText(context)?.toString()?.trim().orEmpty()
    }.getOrDefault("")
}
