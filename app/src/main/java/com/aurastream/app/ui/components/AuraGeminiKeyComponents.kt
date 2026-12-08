package com.aurastream.app.ui.components

import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.BorderStroke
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
import com.aurastream.app.data.GroqWhisperTranslator
import com.aurastream.app.ui.AuraUiState
import com.aurastream.app.ui.AuraViewModel
import com.aurastream.app.ui.theme.JetBrainsMono
import com.aurastream.app.ui.theme.LocalAuraColors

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
            shape = RoundedCornerShape(24.dp),
            color = auraColors.surface1,
            border = BorderStroke(0.8.dp, auraColors.borderSubtle),
            tonalElevation = 8.dp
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
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                        modifier = Modifier.weight(1f)
                    ) {
                        Box(
                            modifier = Modifier
                                .size(40.dp)
                                .clip(RoundedCornerShape(12.dp))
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
                                text = "AI Voice & API Keys",
                                style = MaterialTheme.typography.titleMedium,
                                fontWeight = FontWeight.Bold,
                                color = auraColors.textPrimary
                            )
                            Text(
                                text = "Power English voice dubbing & translation",
                                style = MaterialTheme.typography.bodySmall,
                                color = auraColors.textMuted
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
                    poolState = poolState,
                    viewModel = viewModel,
                    alwaysExpandGuide = true
                )

                if (poolState.activeGreenCount > 0) {
                    Button(
                        onClick = { viewModel.closeApiKeySetupModal(markDismissed = true) },
                        colors = ButtonDefaults.buttonColors(containerColor = auraColors.success),
                        shape = RoundedCornerShape(14.dp),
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
                        shape = RoundedCornerShape(14.dp),
                        border = BorderStroke(0.85.dp, auraColors.borderSubtle),
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 48.dp)
                            .testTag("skip_api_key_setup_button")
                    ) {
                        Text(
                            text = "Skip for Now",
                            style = MaterialTheme.typography.labelLarge,
                            fontWeight = FontWeight.SemiBold,
                            color = auraColors.textSecondary
                        )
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
            .padding(horizontal = 16.dp, vertical = 14.dp)
            .testTag("gemini_key_pool_section"),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        AuraGeminiKeyPoolContent(
            poolState = poolState,
            viewModel = viewModel,
            alwaysExpandGuide = false
        )
    }
}

@Composable
private fun AuraGeminiKeyPoolContent(
    poolState: GeminiKeyPoolState,
    viewModel: AuraViewModel,
    alwaysExpandGuide: Boolean
) {
    val auraColors = LocalAuraColors.current
    val context = LocalContext.current
    val isPublicEdition = AuraGeminiKeyManager.isPublicAdsEdition()
    val groqState by GroqWhisperTranslator.state.collectAsStateWithLifecycle()
    var keyInput by remember { mutableStateOf("") }
    var groqKeyInput by remember { mutableStateOf("") }
    var showGuide by remember(alwaysExpandGuide) {
        mutableStateOf(alwaysExpandGuide)
    }

    val statusColor = when (poolState.overallStatus) {
        GeminiKeyStatus.ACTIVE_GREEN -> auraColors.success
        GeminiKeyStatus.COOLDOWN_AMBER -> auraColors.warning
        GeminiKeyStatus.CHECKING -> auraColors.accent
        GeminiKeyStatus.UNCHECKED -> auraColors.warning
        GeminiKeyStatus.INVALID_RED -> if (!poolState.hasAnyKey) auraColors.success else auraColors.danger
    }

    val statusTitle = when {
        poolState.activeGreenCount > 0 ->
            "${poolState.activeGreenCount} of ${poolState.slots.size} Key(s) Ready"
        poolState.overallStatus == GeminiKeyStatus.CHECKING ->
            "Verifying API Keys..."
        poolState.overallStatus == GeminiKeyStatus.COOLDOWN_AMBER ->
            "Rate-Limit Cooldown"
        poolState.overallStatus == GeminiKeyStatus.UNCHECKED ->
            "${poolState.slots.size} Key(s) Saved"
        !isPublicEdition && AuraGeminiKeyManager.canCallFirebaseAiNow(context) && !poolState.hasAnyKey ->
            "Built-In AI + Free CC Voices Ready"
        groqState.hasKey && !poolState.hasAnyKey ->
            "Free CC + Groq Whisper Ready"
        poolState.slots.isEmpty() ->
            "Free Burned-In CC + Edge Neural Voices Ready"
        else ->
            "Key Verification Required"
    }

    val statusDescription = when {
        poolState.activeGreenCount > 0 ->
            "Auto-rotation switches keys automatically. Burned-in English CC uses zero quota."
        poolState.overallStatus == GeminiKeyStatus.COOLDOWN_AMBER ->
            "Keys are cooling down briefly. Burned-in CC and Edge Neural Voices remain free."
        !isPublicEdition && AuraGeminiKeyManager.canCallFirebaseAiNow(context) && !poolState.hasAnyKey ->
            "Built-in AI plus free burned-in CC OCR & Edge Neural multi-voices are active."
        groqState.hasKey && !poolState.hasAnyKey ->
            "Groq Whisper translates No-CC audio fast, paired with free Edge Neural voices."
        poolState.slots.isEmpty() ->
            "Episodes with English CC dub free with zero keys. Add a free Studio or Groq key below for No-CC videos."
        else ->
            "Tap Check All or paste a fresh Google AI Studio API key below."
    }

    // 1. Refined Status Card
    Surface(
        shape = RoundedCornerShape(16.dp),
        color = statusColor.copy(alpha = if (auraColors.isDark) 0.12f else 0.08f),
        border = BorderStroke(0.8.dp, statusColor.copy(alpha = 0.35f)),
        modifier = Modifier.fillMaxWidth()
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 14.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Box(
                modifier = Modifier
                    .size(10.dp)
                    .clip(CircleShape)
                    .background(statusColor)
            )
            Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(
                    text = statusTitle,
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.Bold,
                    color = auraColors.textPrimary
                )
                Text(
                    text = statusDescription,
                    style = MaterialTheme.typography.bodySmall,
                    color = auraColors.textSecondary
                )
                if (poolState.lastCheckSummary.isNotBlank()) {
                    Text(
                        text = poolState.lastCheckSummary,
                        style = MaterialTheme.typography.labelSmall,
                        color = statusColor,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
        }
    }

    // 2. Collapsible Setup Guide
    Surface(
        shape = RoundedCornerShape(16.dp),
        color = auraColors.surface2,
        border = BorderStroke(0.7.dp, auraColors.borderSubtle),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(modifier = Modifier.fillMaxWidth()) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 48.dp)
                    .clickable { showGuide = !showGuide }
                    .padding(horizontal = 14.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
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
                        text = "How to get a free key (30 sec)",
                        style = MaterialTheme.typography.labelLarge,
                        fontWeight = FontWeight.SemiBold,
                        color = auraColors.textPrimary
                    )
                }
                Icon(
                    imageVector = if (showGuide) Icons.Default.ExpandLess else Icons.Default.ExpandMore,
                    contentDescription = if (showGuide) "Hide guide" else "Show guide",
                    tint = auraColors.textMuted,
                    modifier = Modifier.size(20.dp)
                )
            }

            AnimatedVisibility(visible = showGuide) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(start = 14.dp, end = 14.dp, bottom = 14.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    GuideStepRow(number = "1", text = "Open Google AI Studio and sign in with Google.")
                    GuideStepRow(number = "2", text = "Tap Create API Key and copy the generated key.")
                    GuideStepRow(number = "3", text = "Paste it below — add multiple keys for automatic rotation.")

                    Spacer(modifier = Modifier.height(2.dp))
                    OutlinedButton(
                        onClick = {
                            runCatching {
                                val intent = Intent(Intent.ACTION_VIEW, Uri.parse(AuraGeminiKeyManager.GOOGLE_AI_STUDIO_KEY_URL)).apply {
                                    if (context !is android.app.Activity) addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                                }
                                context.startActivity(intent)
                            }.onFailure {
                                viewModel.showToast("Open ${AuraGeminiKeyManager.GOOGLE_AI_STUDIO_KEY_URL}")
                            }
                        },
                        shape = RoundedCornerShape(12.dp),
                        border = BorderStroke(0.9.dp, auraColors.accent.copy(alpha = 0.55f)),
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 48.dp)
                            .testTag("open_ai_studio_button")
                    ) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Filled.OpenInNew,
                            contentDescription = null,
                            tint = auraColors.accent,
                            modifier = Modifier.size(16.dp)
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        Text(
                            text = "Open Google AI Studio",
                            style = MaterialTheme.typography.labelLarge,
                            fontWeight = FontWeight.SemiBold,
                            color = auraColors.accent
                        )
                    }
                }
            }
        }
    }

    // 3. Key Entry Input + Actions
    OutlinedTextField(
        value = keyInput,
        onValueChange = { keyInput = it },
        label = { Text("Google AI Studio API Key(s)") },
        placeholder = { Text("Paste one or more keys (comma or new line)") },
        singleLine = false,
        maxLines = 3,
        shape = RoundedCornerShape(14.dp),
        modifier = Modifier
            .fillMaxWidth()
            .testTag("gemini_key_input")
    )

    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        OutlinedButton(
            onClick = {
                val clipText = readClipboardText(context)
                if (clipText.isBlank()) {
                    viewModel.showToast("Clipboard is empty")
                } else {
                    keyInput = if (keyInput.isBlank()) clipText else "$keyInput\n$clipText"
                }
            },
            shape = RoundedCornerShape(14.dp),
            border = BorderStroke(0.85.dp, auraColors.borderSubtle),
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
            Text("Paste", style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.SemiBold)
        }

        Button(
            onClick = {
                val toSubmit = keyInput.trim()
                if (toSubmit.isBlank()) {
                    viewModel.showToast("Paste a Google AI Studio API key first")
                } else {
                    viewModel.addAndVerifyGeminiKeys(toSubmit)
                    keyInput = ""
                }
            },
            enabled = !poolState.isCheckingAll,
            shape = RoundedCornerShape(14.dp),
            colors = ButtonDefaults.buttonColors(containerColor = auraColors.accent),
            modifier = Modifier
                .weight(1f)
                .heightIn(min = 48.dp)
                .testTag("verify_add_gemini_key_button")
        ) {
            if (poolState.isCheckingAll) {
                CircularProgressIndicator(
                    color = auraColors.onAccent,
                    strokeWidth = 2.dp,
                    modifier = Modifier.size(15.dp)
                )
                Spacer(modifier = Modifier.width(8.dp))
                Text("Checking...", style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.Bold)
            } else {
                Icon(
                    imageVector = Icons.Default.VerifiedUser,
                    contentDescription = null,
                    modifier = Modifier.size(16.dp)
                )
                Spacer(modifier = Modifier.width(6.dp))
                Text("Verify & Add", style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.Bold)
            }
        }
    }

    // 4. Saved Key Pool List
    if (poolState.slots.isNotEmpty()) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = "Saved Keys (${poolState.slots.size}/${AuraGeminiKeyManager.MAX_KEY_POOL_SIZE})",
                style = MaterialTheme.typography.labelLarge,
                fontWeight = FontWeight.Bold,
                color = auraColors.textPrimary
            )
            Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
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
                    Text("Check All", style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.SemiBold)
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
                            style = MaterialTheme.typography.labelMedium,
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

    // 5. Optional Free Groq Whisper Key (Fast Audio Translation for Videos Without English CC)
    Surface(
        shape = RoundedCornerShape(16.dp),
        color = auraColors.surface2,
        border = BorderStroke(
            0.75.dp,
            if (groqState.isVerified) auraColors.success.copy(alpha = 0.45f) else auraColors.borderSubtle
        ),
        modifier = Modifier
            .fillMaxWidth()
            .testTag("groq_whisper_key_card")
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier.weight(1f)
                ) {
                    Box(
                        modifier = Modifier
                            .size(8.dp)
                            .clip(CircleShape)
                            .background(
                                when {
                                    groqState.isVerified -> auraColors.success
                                    groqState.hasKey -> auraColors.warning
                                    else -> auraColors.textMuted
                                }
                            )
                    )
                    Column {
                        Text(
                            text = "Groq Whisper (Optional · Fast No-CC)",
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.Bold,
                            color = auraColors.textPrimary
                        )
                        Text(
                            text = groqState.statusMessage,
                            style = MaterialTheme.typography.bodySmall,
                            color = auraColors.textSecondary
                        )
                    }
                }
                TextButton(
                    onClick = {
                        runCatching {
                            val intent = Intent(Intent.ACTION_VIEW, Uri.parse(GroqWhisperTranslator.GROQ_CONSOLE_URL)).apply {
                                if (context !is android.app.Activity) addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                            }
                            context.startActivity(intent)
                        }.onFailure {
                            viewModel.showToast("Open ${GroqWhisperTranslator.GROQ_CONSOLE_URL}")
                        }
                    },
                    modifier = Modifier
                        .heightIn(min = 48.dp)
                        .testTag("open_groq_console_button")
                ) {
                    Text(
                        text = "Get Free Key",
                        style = MaterialTheme.typography.labelMedium,
                        fontWeight = FontWeight.SemiBold,
                        color = auraColors.accent
                    )
                }
            }

            if (groqState.slots.isNotEmpty()) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = "Groq Pool (${groqState.slots.size}/${GroqWhisperTranslator.MAX_KEY_POOL_SIZE})",
                        style = MaterialTheme.typography.labelMedium,
                        fontWeight = FontWeight.Bold,
                        color = auraColors.textPrimary
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                        TextButton(
                            onClick = { viewModel.verifyAllGroqKeys() },
                            enabled = !groqState.isChecking,
                            modifier = Modifier
                                .heightIn(min = 48.dp)
                                .testTag("recheck_groq_keys_button")
                        ) {
                            Text("Check All", style = MaterialTheme.typography.labelMedium)
                        }
                        TextButton(
                            onClick = { viewModel.clearGroqKey() },
                            modifier = Modifier
                                .heightIn(min = 48.dp)
                                .testTag("clear_groq_key_button")
                        ) {
                            Text(
                                text = "Clear",
                                style = MaterialTheme.typography.labelMedium,
                                color = auraColors.danger
                            )
                        }
                    }
                }
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    groqState.slots.forEachIndexed { idx, slot ->
                        val slotColor = when (slot.status) {
                            com.aurastream.app.data.GroqSlotStatus.ACTIVE -> auraColors.success
                            com.aurastream.app.data.GroqSlotStatus.COOLDOWN -> auraColors.warning
                            com.aurastream.app.data.GroqSlotStatus.INVALID -> auraColors.danger
                            com.aurastream.app.data.GroqSlotStatus.UNCHECKED -> auraColors.textMuted
                        }
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(12.dp))
                                .background(auraColors.surface1)
                                .padding(start = 12.dp, end = 4.dp, top = 6.dp, bottom = 6.dp)
                                .testTag("groq_key_slot_${idx + 1}"),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                                ) {
                                    Box(
                                        modifier = Modifier
                                            .size(7.dp)
                                            .clip(CircleShape)
                                            .background(slotColor)
                                    )
                                    Text(
                                        text = "#${idx + 1} · ${slot.maskedKey}",
                                        fontFamily = JetBrainsMono,
                                        fontSize = 11.5.sp,
                                        fontWeight = FontWeight.Bold,
                                        color = auraColors.textPrimary
                                    )
                                }
                                Text(
                                    text = slot.statusMessage,
                                    style = MaterialTheme.typography.bodySmall,
                                    fontSize = 10.5.sp,
                                    color = auraColors.textMuted,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                            IconButton(
                                onClick = { viewModel.removeGroqKey(slot.rawKey) },
                                modifier = Modifier
                                    .size(48.dp)
                                    .testTag("remove_groq_key_${idx + 1}")
                            ) {
                                Icon(
                                    imageVector = Icons.Default.DeleteOutline,
                                    contentDescription = "Remove Groq Key #${idx + 1}",
                                    tint = auraColors.danger,
                                    modifier = Modifier.size(18.dp)
                                )
                            }
                        }
                    }
                }
            }

            OutlinedTextField(
                value = groqKeyInput,
                onValueChange = { groqKeyInput = it },
                label = { Text("Groq Whisper API Key(s)") },
                placeholder = { Text("Paste 1-6 keys (comma or new line) for auto-rotation") },
                singleLine = false,
                maxLines = 2,
                shape = RoundedCornerShape(12.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("groq_key_input")
            )

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                OutlinedButton(
                    onClick = {
                        val clip = readClipboardText(context)
                        if (clip.isBlank()) {
                            viewModel.showToast("Clipboard is empty")
                        } else {
                            groqKeyInput = if (groqKeyInput.isBlank()) clip else "$groqKeyInput\n$clip"
                        }
                    },
                    shape = RoundedCornerShape(12.dp),
                    border = BorderStroke(0.85.dp, auraColors.borderSubtle),
                    modifier = Modifier
                        .heightIn(min = 48.dp)
                        .testTag("paste_groq_key_button")
                ) {
                    Text("Paste", style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.SemiBold)
                }
                Button(
                    onClick = {
                        val toSubmit = groqKeyInput.trim()
                        if (toSubmit.isBlank()) {
                            viewModel.showToast("Paste a Groq API key first")
                        } else {
                            viewModel.saveAndVerifyGroqKey(toSubmit)
                            groqKeyInput = ""
                        }
                    },
                    enabled = !groqState.isChecking,
                    shape = RoundedCornerShape(12.dp),
                    colors = ButtonDefaults.buttonColors(containerColor = auraColors.accent),
                    modifier = Modifier
                        .weight(1f)
                        .heightIn(min = 48.dp)
                        .testTag("save_verify_groq_key_button")
                ) {
                    Text(
                        text = if (groqState.isChecking) "Verifying..." else "Add & Verify Groq Key",
                        style = MaterialTheme.typography.labelLarge,
                        fontWeight = FontWeight.Bold
                    )
                }
            }
        }
    }
}

@Composable
private fun GuideStepRow(
    number: String,
    text: String
) {
    val auraColors = LocalAuraColors.current
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        Box(
            modifier = Modifier
                .size(22.dp)
                .clip(CircleShape)
                .background(auraColors.accentSoft),
            contentAlignment = Alignment.Center
        ) {
            Text(
                text = number,
                style = MaterialTheme.typography.labelSmall,
                fontWeight = FontWeight.Bold,
                color = auraColors.accent
            )
        }
        Text(
            text = text,
            style = MaterialTheme.typography.bodySmall,
            color = auraColors.textSecondary
        )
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
        GeminiKeyStatus.ACTIVE_GREEN -> auraColors.success
        GeminiKeyStatus.COOLDOWN_AMBER -> auraColors.warning
        GeminiKeyStatus.CHECKING -> auraColors.accent
        GeminiKeyStatus.UNCHECKED -> auraColors.textMuted
        GeminiKeyStatus.INVALID_RED -> auraColors.danger
    }
    val badgeLabel = when (slot.status) {
        GeminiKeyStatus.ACTIVE_GREEN -> "Ready"
        GeminiKeyStatus.COOLDOWN_AMBER -> "Cooldown"
        GeminiKeyStatus.CHECKING -> "Checking"
        GeminiKeyStatus.UNCHECKED -> "Saved"
        GeminiKeyStatus.INVALID_RED -> "Invalid"
    }

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(14.dp))
            .background(auraColors.surface2)
            .border(0.75.dp, badgeColor.copy(alpha = 0.35f), RoundedCornerShape(14.dp))
            .padding(start = 12.dp, end = 4.dp, top = 8.dp, bottom = 8.dp)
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
                        .size(8.dp)
                        .clip(CircleShape)
                        .background(badgeColor)
                )
                Text(
                    text = "#$index · ${slot.maskedKey}",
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
                    shape = RoundedCornerShape(50),
                    color = badgeColor.copy(alpha = 0.14f)
                ) {
                    Text(
                        text = badgeLabel,
                        style = MaterialTheme.typography.labelSmall,
                        fontSize = 10.sp,
                        fontWeight = FontWeight.Bold,
                        color = badgeColor,
                        maxLines = 1,
                        softWrap = false,
                        modifier = Modifier.padding(horizontal = 7.dp, vertical = 2.dp)
                    )
                }
            }
            Text(
                text = "${slot.statusMessage} · ${slot.requestsServed} reqs",
                style = MaterialTheme.typography.bodySmall,
                fontSize = 11.sp,
                color = auraColors.textMuted,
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
