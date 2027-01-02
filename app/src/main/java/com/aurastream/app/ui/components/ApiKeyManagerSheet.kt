package com.aurastream.app.ui.components

import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.OpenInNew
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.aurastream.app.R
import com.aurastream.app.data.AiKeyProvider
import com.aurastream.app.data.ApiKeyEntry
import com.aurastream.app.data.ApiKeyHealthStatus
import com.aurastream.app.data.ApiKeyPoolSnapshot
import com.aurastream.app.data.ApiKeyRoutingMode
import com.aurastream.app.data.AuthMode
import com.aurastream.app.data.GeminiApiKeyPool
import com.aurastream.app.ui.theme.JetBrainsMono
import com.aurastream.app.ui.theme.LocalAuraColors
import com.aurastream.app.ui.theme.ProviderColors
import java.util.Locale
import kotlinx.coroutines.delay

/**
 * Multi-provider Gemini (`AIza...` / `AQ....`) & Groq Whisper (`gsk_...`) API Key Pool Manager & Live Tester.
 * - Personal Edition: Built-in Firebase AI (no login required) -> API Key Pool (Backup)
 * - Public Edition: Verified Live API Key Pool ONLY (zero Firebase AI resources)
 * - Supports bulk paste, AES encryption, Cloud Firestore sync (Google login), live testing,
 *   and automatic rate-limit/quota cooldown rotation.
 *
 * This App Created by AAA. All rights reserved.
 */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun ApiKeyManagerSheet(
    snapshot: ApiKeyPoolSnapshot,
    authMode: AuthMode = AuthMode.GUEST,
    isVerifyingNewKeys: Boolean = false,
    verifyFeedbackError: String? = null,
    onClearVerifyError: () -> Unit = {},
    onOpenSetupGuide: () -> Unit = {},
    onAddKeys: (rawInput: String, label: String) -> Unit,
    onRemoveKey: (keyId: String) -> Unit,
    onToggleKeyEnabled: (keyId: String, enabled: Boolean) -> Unit,
    onSelectRoutingMode: (ApiKeyRoutingMode) -> Unit,
    onTestSingleKey: (keyId: String) -> Unit,
    onTestAllKeys: () -> Unit,
    onClearCooldowns: () -> Unit,
    onRemoveInvalidKeys: () -> Unit = {},
    onRenameKey: (keyId: String, newLabel: String) -> Unit = { _, _ -> },
    onDismiss: () -> Unit
) {
    val auraColors = LocalAuraColors.current
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val windowInfo = LocalWindowInfo.current
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)

    var labelInput by rememberSaveable { mutableStateOf("") }
    var rawKeysInput by rememberSaveable { mutableStateOf("") }
    var showRawInput by remember { mutableStateOf(false) }
    var renamingEntry by remember { mutableStateOf<ApiKeyEntry?>(null) }
    var renameDraft by remember { mutableStateOf("") }
    var pendingClearAfterVerify by remember { mutableStateOf(false) }
    var clipboardDetectedKeys by remember { mutableStateOf<List<String>>(emptyList()) }
    var dismissedClipSignature by remember { mutableStateOf<String?>(null) }

    val latestSnapshotKeys by rememberUpdatedState(snapshot.keys)
    val latestRawKeysInput by rememberUpdatedState(rawKeysInput)

    val scanClipboardNow = remember(context) {
        {
            val found = readClipboardCandidateKeys(context, latestSnapshotKeys)
            val sig = found.joinToString("\n")
            clipboardDetectedKeys = if (found.isNotEmpty() && sig != dismissedClipSignature && latestRawKeysInput.isBlank()) {
                found
            } else if (found.isEmpty()) {
                emptyList()
            } else {
                clipboardDetectedKeys
            }
        }
    }

    DisposableEffect(lifecycleOwner, snapshot.keys) {
        scanClipboardNow()
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME || event == Lifecycle.Event.ON_START) {
                scanClipboardNow()
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    LaunchedEffect(windowInfo.isWindowFocused, snapshot.keys) {
        if (windowInfo.isWindowFocused) {
            delay(140L)
            scanClipboardNow()
        }
    }

    LaunchedEffect(isVerifyingNewKeys, verifyFeedbackError) {
        if (!isVerifyingNewKeys && pendingClearAfterVerify) {
            pendingClearAfterVerify = false
            if (verifyFeedbackError.isNullOrBlank()) {
                rawKeysInput = ""
                labelInput = ""
                clipboardDetectedKeys = emptyList()
            }
        }
    }

    BackHandler(enabled = renamingEntry != null) {
        renamingEntry = null
    }

    // Tick every second only while at least one key is cooling down
    var nowMs by remember { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(snapshot.keys) {
        nowMs = System.currentTimeMillis()
        while (latestSnapshotKeys.any { it.enabled && it.cooldownUntilMs > nowMs }) {
            delay(1000L)
            nowMs = System.currentTimeMillis()
        }
    }

    val editionLabel = if (snapshot.isPublicEdition) "Public Edition" else "Personal Edition"
    val effectivePrimaryText = when {
        snapshot.isPublicEdition && snapshot.keys.isEmpty() ->
            "Public Edition uses verified Gemini or Groq Whisper keys only (no built-in Firebase quota)."
        snapshot.isPublicEdition ->
            "Main: Verified Gemini / Groq Key Pool (Per-Key Model Cascade)  |  Live Keys Required"
        snapshot.effectiveCloudflarePrimary() ->
            "Main: Cloudflare AI (Free Workers AI)  |  Backup: Firebase AI & API Key Pool"
        snapshot.keys.isEmpty() ->
            "Main: Firebase AI + Cloudflare AI (no login required)  |  Optional backup keys below"
        snapshot.effectiveApiKeysPrimary() ->
            "Main: Gemini / Groq API Key Pool  |  Backup: Cloudflare AI & Firebase AI"
        else -> "Main: Firebase AI + Cloudflare AI  |  Backup: API Key Pool (${snapshot.enabledCount} saved)"
    }

    val totalSuccess = snapshot.keys.sumOf { it.successCount }
    val totalFailures = snapshot.keys.sumOf { it.failureCount }
    val avgKeyLatencyMs = snapshot.keys
        .mapNotNull { it.lastLatencyMs?.takeIf { ms -> ms > 0L } }
        .takeIf { it.isNotEmpty() }
        ?.average()
        ?.toLong()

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
                .imePadding()
                .padding(horizontal = 18.dp)
                .padding(bottom = 26.dp)
                .testTag("apikey_manager_sheet"),
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            // Sheet Header
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "AI Engines & Quota Dashboard",
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold,
                        color = auraColors.textPrimary
                    )
                    Text(
                        text = "$editionLabel · Live engine & key telemetry",
                        style = MaterialTheme.typography.labelSmall,
                        color = auraColors.textSecondary
                    )
                }
                TextButton(
                    onClick = onOpenSetupGuide,
                    modifier = Modifier
                        .heightIn(min = 48.dp)
                        .testTag("apikey_open_guide_btn")
                ) {
                    Text(
                        text = "Guide",
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Bold,
                        color = auraColors.accent
                    )
                }
                IconButton(
                    onClick = onDismiss,
                    modifier = Modifier.testTag("apikey_sheet_close_btn")
                ) {
                    Icon(
                        imageVector = Icons.Default.Close,
                        contentDescription = "Close API Key Manager",
                        tint = auraColors.textMuted,
                        modifier = Modifier.size(20.dp)
                    )
                }
            }

            // 1. Routing & Pool Health Overview Card
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(18.dp))
                    .background(
                        Brush.verticalGradient(
                            colors = listOf(
                                auraColors.accent.copy(alpha = if (auraColors.isDark) 0.16f else 0.09f),
                                auraColors.surface2.copy(alpha = 0.72f)
                            )
                        )
                    )
                    .border(0.8.dp, auraColors.accent.copy(alpha = 0.22f), RoundedCornerShape(18.dp))
                    .padding(14.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = if (snapshot.isPublicEdition) "Public AI Engine" else "Routing Priority",
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.ExtraBold,
                        color = auraColors.textPrimary
                    )
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        if (authMode == AuthMode.GOOGLE) {
                            Surface(
                                shape = RoundedCornerShape(50),
                                color = auraColors.success.copy(alpha = 0.14f),
                                border = BorderStroke(0.7.dp, auraColors.success.copy(alpha = 0.4f))
                            ) {
                                Row(
                                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(4.dp)
                                ) {
                                    Icon(
                                        imageVector = Icons.Default.CloudDone,
                                        contentDescription = null,
                                        tint = auraColors.success,
                                        modifier = Modifier.size(11.dp)
                                    )
                                    Text(
                                        text = "Cloud Synced",
                                        fontFamily = JetBrainsMono,
                                        fontSize = 9.5.sp,
                                        fontWeight = FontWeight.Bold,
                                        color = auraColors.success
                                    )
                                }
                            }
                        }
                        Surface(
                            shape = RoundedCornerShape(50),
                            color = auraColors.accent.copy(alpha = 0.14f),
                            border = BorderStroke(0.7.dp, auraColors.accent.copy(alpha = 0.4f))
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(4.dp)
                            ) {
                                Icon(
                                    imageVector = Icons.Default.VerifiedUser,
                                    contentDescription = null,
                                    tint = auraColors.accent,
                                    modifier = Modifier.size(11.dp)
                                )
                                Text(
                                    text = when {
                                        snapshot.isPublicEdition -> "Live Keys Only"
                                        snapshot.effectiveCloudflarePrimary() -> "Cloudflare AI"
                                        snapshot.effectiveApiKeysPrimary() -> "API Keys Main"
                                        else -> "Firebase + CF AI"
                                    },
                                    fontFamily = JetBrainsMono,
                                    fontSize = 9.5.sp,
                                    fontWeight = FontWeight.Bold,
                                    color = auraColors.accent
                                )
                            }
                        }
                    }
                }

                Text(
                    text = effectivePrimaryText,
                    style = MaterialTheme.typography.bodySmall,
                    color = auraColors.textSecondary,
                    lineHeight = 17.sp
                )

                // Multi-way Routing Mode Selector (Personal Edition only; Public Edition is keys-only)
                if (!snapshot.isPublicEdition) {
                    FlowRow(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                        maxItemsInEachRow = 2
                    ) {
                        ApiKeyRoutingMode.entries.forEach { mode ->
                            val selected = snapshot.routingMode == mode
                            Surface(
                                onClick = { onSelectRoutingMode(mode) },
                                shape = RoundedCornerShape(10.dp),
                                color = if (selected) auraColors.accentSoft else auraColors.surface1.copy(alpha = 0.85f),
                                border = BorderStroke(
                                    width = if (selected) 1.dp else 0.75.dp,
                                    color = if (selected) auraColors.accent else auraColors.borderSubtle
                                ),
                                modifier = Modifier
                                    .weight(1f)
                                    .heightIn(min = 48.dp)
                                    .testTag("apikey_mode_${mode.name.lowercase(Locale.ROOT)}")
                            ) {
                                Box(
                                    contentAlignment = Alignment.Center,
                                    modifier = Modifier.padding(horizontal = 6.dp)
                                ) {
                                    Text(
                                        text = mode.label,
                                        fontSize = 11.5.sp,
                                        fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                                        color = if (selected) auraColors.accent else auraColors.textSecondary,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                            }
                        }
                    }
                }

                // Live Pool Stats Strip
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    PoolStatChip(
                        label = "Ready",
                        value = snapshot.activeHealthyCount.toString(),
                        accentColor = auraColors.success,
                        modifier = Modifier.weight(1f)
                    )
                    PoolStatChip(
                        label = "Cooldown",
                        value = snapshot.coolingDownCount.toString(),
                        accentColor = auraColors.warning,
                        modifier = Modifier.weight(1f)
                    )
                    PoolStatChip(
                        label = "Invalid",
                        value = snapshot.invalidCount.toString(),
                        accentColor = auraColors.danger,
                        modifier = Modifier.weight(1f)
                    )
                    PoolStatChip(
                        label = "Routed",
                        value = snapshot.totalRoutedRequests.toString(),
                        accentColor = auraColors.accent,
                        modifier = Modifier.weight(1f)
                    )
                }

                val recommendedParallelWorkers = GeminiApiKeyPool.computeRecommendedParallelCcWorkers(snapshot)
                val speedColor = if (recommendedParallelWorkers > 1) auraColors.success else auraColors.accent
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(12.dp))
                        .background(auraColors.surface1.copy(alpha = 0.85f))
                        .border(0.7.dp, auraColors.borderSubtle, RoundedCornerShape(12.dp))
                        .padding(horizontal = 12.dp, vertical = 10.dp)
                        .testTag("apikey_parallel_speed_row"),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Box(
                        modifier = Modifier
                            .size(32.dp)
                            .clip(RoundedCornerShape(9.dp))
                            .background(speedColor.copy(alpha = 0.14f)),
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(
                            imageVector = Icons.Default.Bolt,
                            contentDescription = null,
                            tint = speedColor,
                            modifier = Modifier.size(18.dp)
                        )
                    }
                    Column(
                        modifier = Modifier.weight(1f),
                        verticalArrangement = Arrangement.spacedBy(1.dp)
                    ) {
                        Text(
                            text = "Parallel CC Speed",
                            style = MaterialTheme.typography.labelMedium,
                            color = auraColors.textPrimary,
                            fontWeight = FontWeight.Bold,
                            maxLines = 1
                        )
                        Text(
                            text = if (recommendedParallelWorkers > 1) {
                                "$recommendedParallelWorkers concurrent workers active"
                            } else {
                                "Add 2+ keys for parallel sync"
                            },
                            style = MaterialTheme.typography.labelSmall,
                            color = auraColors.textSecondary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                    Surface(
                        shape = RoundedCornerShape(50),
                        color = speedColor.copy(alpha = 0.14f),
                        border = BorderStroke(0.7.dp, speedColor.copy(alpha = 0.4f))
                    ) {
                        Text(
                            text = if (recommendedParallelWorkers > 1) {
                                "${recommendedParallelWorkers}x Fast"
                            } else {
                                "1x Std"
                            },
                            fontFamily = JetBrainsMono,
                            fontSize = 10.5.sp,
                            fontWeight = FontWeight.Bold,
                            color = speedColor,
                            maxLines = 1,
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp)
                        )
                    }
                }

                // Live Quota & Engine Telemetry Breakdown Card
                val cfStatus = remember(snapshot, nowMs) {
                    com.aurastream.app.data.CloudflareAiClient.getStatusSnapshot(nowMs)
                }
                val fbStatus = remember(snapshot, nowMs) {
                    com.aurastream.app.data.VoiceSubtitleEngine.getFirebaseStatusSnapshot()
                }
                LaunchedEffect(cfStatus.isCoolingDown) {
                    if (cfStatus.isCoolingDown) {
                        while (com.aurastream.app.data.CloudflareAiClient.isCoolingDown()) {
                            delay(1000L)
                            nowMs = System.currentTimeMillis()
                        }
                        nowMs = System.currentTimeMillis()
                    }
                }
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(14.dp))
                        .background(auraColors.surface1.copy(alpha = 0.9f))
                        .border(0.75.dp, auraColors.borderSubtle, RoundedCornerShape(14.dp))
                        .padding(12.dp)
                        .testTag("ai_quota_dashboard_card"),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = "Quota & Health Breakdown",
                            style = MaterialTheme.typography.labelLarge,
                            fontWeight = FontWeight.Bold,
                            color = auraColors.textPrimary
                        )
                        Text(
                            text = snapshot.lastActiveBackendLabel.ifBlank {
                                if (snapshot.isPublicEdition) "Keys Pool" else "Auto Cascade"
                            },
                            fontFamily = JetBrainsMono,
                            fontSize = 10.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = auraColors.accent
                        )
                    }
                    if (!snapshot.isPublicEdition) {
                        // Row 1: Firebase AI Telemetry
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                text = "Firebase AI",
                                fontSize = 11.5.sp,
                                fontWeight = FontWeight.SemiBold,
                                color = auraColors.textPrimary
                            )
                            val fbBadge = buildString {
                                append("${fbStatus.successCount} ok")
                                if (fbStatus.failureCount > 0) append(" · ${fbStatus.failureCount} err")
                                fbStatus.lastLatencyMs?.let { append(" · ${it}ms") }
                            }
                            Text(
                                text = fbBadge,
                                fontFamily = JetBrainsMono,
                                fontSize = 10.5.sp,
                                color = if (fbStatus.appCheckIssueCount > 0 && fbStatus.successCount == 0) {
                                    auraColors.warning
                                } else {
                                    auraColors.textSecondary
                                }
                            )
                        }
                        // Row 2: Cloudflare Workers AI Telemetry
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                text = "Cloudflare AI",
                                fontSize = 11.5.sp,
                                fontWeight = FontWeight.SemiBold,
                                color = auraColors.textPrimary
                            )
                            val cfText = when {
                                cfStatus.isCoolingDown -> {
                                    val mins = cfStatus.cooldownRemainingSec / 60L
                                    val secs = cfStatus.cooldownRemainingSec % 60L
                                    "Cooldown ${mins}m ${secs}s · ${cfStatus.quotaExhaustedCount}x 429"
                                }
                                else -> buildString {
                                    append("Ready · ${cfStatus.successCount} ok")
                                    if (cfStatus.quotaExhaustedCount > 0) append(" · ${cfStatus.quotaExhaustedCount}x 429")
                                    cfStatus.lastLatencyMs?.let { append(" · ${it}ms") }
                                }
                            }
                            Text(
                                text = cfText,
                                fontFamily = JetBrainsMono,
                                fontSize = 10.5.sp,
                                color = if (cfStatus.isCoolingDown) auraColors.warning else auraColors.success
                            )
                        }
                    }
                    // Row 3: API Key Pool Telemetry
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = "Gemini / Groq Pool",
                            fontSize = 11.5.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = auraColors.textPrimary
                        )
                        val poolSummary = buildString {
                            append("$totalSuccess ok")
                            if (totalFailures > 0) append(" · $totalFailures err")
                            if (avgKeyLatencyMs != null) append(" · ~${avgKeyLatencyMs}ms")
                        }
                        Text(
                            text = poolSummary,
                            fontFamily = JetBrainsMono,
                            fontSize = 10.5.sp,
                            color = if (snapshot.activeHealthyCount > 0) auraColors.textSecondary else auraColors.textMuted
                        )
                    }
                }

                // Test All, Clear Cooldowns & Remove Invalid Action Bar
                val hasInvalidAny = snapshot.keys.any { it.status == ApiKeyHealthStatus.INVALID }
                val hasResettable = snapshot.coolingDownCount > 0 ||
                    (!snapshot.isPublicEdition && (cfStatus.isCoolingDown || fbStatus.failureCount > 0)) ||
                    snapshot.keys.any { it.status == ApiKeyHealthStatus.ERROR }
                Column(
                    modifier = Modifier.fillMaxWidth(),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Button(
                        onClick = onTestAllKeys,
                        enabled = snapshot.enabledCount > 0 && !snapshot.isTestingAll,
                        shape = RoundedCornerShape(12.dp),
                        colors = ButtonDefaults.buttonColors(
                            containerColor = auraColors.accent,
                            contentColor = auraColors.onAccent
                        ),
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 48.dp)
                            .testTag("apikey_test_all_btn")
                    ) {
                        if (snapshot.isTestingAll) {
                            CircularProgressIndicator(
                                color = auraColors.onAccent,
                                strokeWidth = 2.dp,
                                modifier = Modifier.size(16.dp)
                            )
                            Spacer(modifier = Modifier.width(8.dp))
                            Text(
                                text = "Testing All Keys...",
                                fontSize = 12.5.sp,
                                fontWeight = FontWeight.Bold
                            )
                        } else {
                            Icon(
                                imageVector = Icons.Default.Speed,
                                contentDescription = null,
                                modifier = Modifier.size(16.dp)
                            )
                            Spacer(modifier = Modifier.width(6.dp))
                            Text(
                                text = "Live Test All",
                                fontSize = 12.5.sp,
                                fontWeight = FontWeight.Bold
                            )
                        }
                    }

                    if (hasResettable || hasInvalidAny) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            if (hasResettable) {
                                OutlinedButton(
                                    onClick = {
                                        onClearCooldowns()
                                        nowMs = System.currentTimeMillis()
                                    },
                                    shape = RoundedCornerShape(12.dp),
                                    border = BorderStroke(0.8.dp, auraColors.borderSubtle),
                                    modifier = Modifier
                                        .weight(1f)
                                        .heightIn(min = 48.dp)
                                        .testTag("apikey_clear_cooldowns_btn")
                                ) {
                                    Icon(
                                        imageVector = Icons.Default.RestartAlt,
                                        contentDescription = null,
                                        tint = auraColors.warning,
                                        modifier = Modifier.size(16.dp)
                                    )
                                    Spacer(modifier = Modifier.width(5.dp))
                                    Text(
                                        text = "Reset Cooldowns",
                                        fontSize = 11.5.sp,
                                        fontWeight = FontWeight.SemiBold,
                                        color = auraColors.textPrimary,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                            }

                            if (hasInvalidAny) {
                                OutlinedButton(
                                    onClick = onRemoveInvalidKeys,
                                    shape = RoundedCornerShape(12.dp),
                                    border = BorderStroke(0.8.dp, auraColors.danger.copy(alpha = 0.5f)),
                                    modifier = Modifier
                                        .weight(1f)
                                        .heightIn(min = 48.dp)
                                        .testTag("apikey_remove_invalid_btn")
                                ) {
                                    Icon(
                                        imageVector = Icons.Default.DeleteSweep,
                                        contentDescription = null,
                                        tint = auraColors.danger,
                                        modifier = Modifier.size(16.dp)
                                    )
                                    Spacer(modifier = Modifier.width(5.dp))
                                    Text(
                                        text = "Remove Invalid",
                                        fontSize = 11.5.sp,
                                        fontWeight = FontWeight.SemiBold,
                                        color = auraColors.danger,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                            }
                        }
                    }
                }
            }

            // 2. Add Key(s) Card (supports single or multi-line bulk paste)
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(16.dp))
                    .background(auraColors.surface2.copy(alpha = 0.55f))
                    .border(0.8.dp, auraColors.borderSubtle, RoundedCornerShape(16.dp))
                    .padding(14.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = "Add Gemini or Groq API Key(s)",
                        style = MaterialTheme.typography.labelLarge,
                        fontWeight = FontWeight.Bold,
                        color = auraColors.textPrimary,
                        modifier = Modifier.weight(1f)
                    )
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Surface(
                        onClick = {
                            launchProviderConsoleCustomTab(context, AiKeyProvider.GEMINI.consoleUrl)
                        },
                        shape = RoundedCornerShape(11.dp),
                        color = auraColors.accentSoft,
                        border = BorderStroke(0.75.dp, auraColors.accent.copy(alpha = 0.35f)),
                        modifier = Modifier
                            .weight(1f)
                            .heightIn(min = 48.dp)
                            .testTag("apikey_get_gemini_btn")
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.Center
                        ) {
                            Text(
                                text = "Get Gemini",
                                fontSize = 12.sp,
                                fontWeight = FontWeight.Bold,
                                color = auraColors.accent,
                                maxLines = 1
                            )
                            Spacer(modifier = Modifier.width(5.dp))
                            Icon(
                                imageVector = Icons.AutoMirrored.Filled.OpenInNew,
                                contentDescription = null,
                                tint = auraColors.accent,
                                modifier = Modifier.size(13.dp)
                            )
                        }
                    }
                    val groqLabelColor = com.aurastream.app.ui.theme.ProviderColors.groqLabel(auraColors.isDark)
                    Surface(
                        onClick = {
                            launchProviderConsoleCustomTab(context, AiKeyProvider.GROQ.consoleUrl)
                        },
                        shape = RoundedCornerShape(11.dp),
                        color = ProviderColors.Groq.copy(alpha = 0.12f),
                        border = BorderStroke(0.75.dp, groqLabelColor.copy(alpha = 0.40f)),
                        modifier = Modifier
                            .weight(1f)
                            .heightIn(min = 48.dp)
                            .testTag("apikey_get_groq_btn")
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.Center
                        ) {
                            Text(
                                text = "Get Groq",
                                fontSize = 12.sp,
                                fontWeight = FontWeight.Bold,
                                color = groqLabelColor,
                                maxLines = 1
                            )
                            Spacer(modifier = Modifier.width(5.dp))
                            Icon(
                                imageVector = Icons.AutoMirrored.Filled.OpenInNew,
                                contentDescription = null,
                                tint = groqLabelColor,
                                modifier = Modifier.size(13.dp)
                            )
                        }
                    }
                }

                if (clipboardDetectedKeys.isNotEmpty() && !isVerifyingNewKeys) {
                    ClipboardDetectedKeysBanner(
                        detectedKeys = clipboardDetectedKeys,
                        bannerTag = "apikey_clipboard_detected_banner",
                        addButtonTag = "apikey_clipboard_add_btn",
                        onVerifyAndAdd = {
                            val joined = clipboardDetectedKeys.joinToString("\n")
                            rawKeysInput = joined
                            clipboardDetectedKeys = emptyList()
                            pendingClearAfterVerify = true
                            if (!verifyFeedbackError.isNullOrBlank()) onClearVerifyError()
                            onAddKeys(joined, labelInput.trim())
                        },
                        onDismiss = {
                            dismissedClipSignature = clipboardDetectedKeys.joinToString("\n")
                            clipboardDetectedKeys = emptyList()
                        }
                    )
                }

                OutlinedTextField(
                    value = labelInput,
                    onValueChange = { labelInput = it.take(28) },
                    label = { Text(stringResource(R.string.label_apikey_optional_project)) },
                    singleLine = true,
                    shape = RoundedCornerShape(12.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("apikey_label_input")
                )

                OutlinedTextField(
                    value = rawKeysInput,
                    onValueChange = {
                        rawKeysInput = it
                        if (!verifyFeedbackError.isNullOrBlank()) onClearVerifyError()
                    },
                    label = { Text(stringResource(R.string.label_apikey_paste_prompt), maxLines = 1) },
                    placeholder = {
                        Text(
                            text = "AIza... / AQ.... / gsk_...",
                            fontFamily = JetBrainsMono,
                            fontSize = 12.sp,
                            color = auraColors.textMuted
                        )
                    },
                    minLines = 1,
                    maxLines = 4,
                    visualTransformation = if (showRawInput || rawKeysInput.contains('\n')) {
                        VisualTransformation.None
                    } else {
                        PasswordVisualTransformation()
                    },
                    keyboardOptions = KeyboardOptions(
                        keyboardType = KeyboardType.Ascii,
                        autoCorrectEnabled = false
                    ),
                    trailingIcon = {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            IconButton(
                                onClick = {
                                    val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                                    val pasted = cm?.primaryClip
                                        ?.takeIf { it.itemCount > 0 }
                                        ?.getItemAt(0)
                                        ?.coerceToText(context)
                                        ?.toString()
                                        ?.trim()
                                        .orEmpty()
                                    if (pasted.isNotEmpty()) {
                                        rawKeysInput = pasted
                                        if (!verifyFeedbackError.isNullOrBlank()) onClearVerifyError()
                                    }
                                },
                                modifier = Modifier.testTag("apikey_manager_paste_btn")
                            ) {
                                Icon(
                                    imageVector = Icons.Default.ContentPaste,
                                    contentDescription = stringResource(R.string.apikey_action_paste),
                                    modifier = Modifier.size(20.dp)
                                )
                            }
                            IconButton(onClick = { showRawInput = !showRawInput }) {
                                Icon(
                                    imageVector = if (showRawInput) Icons.Default.VisibilityOff else Icons.Default.Visibility,
                                    contentDescription = if (showRawInput) "Hide API key" else "Show API key",
                                    modifier = Modifier.size(20.dp)
                                )
                            }
                        }
                    },
                    shape = RoundedCornerShape(12.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("apikey_raw_input")
                )

                if (!verifyFeedbackError.isNullOrBlank()) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(12.dp))
                            .background(auraColors.danger.copy(alpha = 0.12f))
                            .border(0.75.dp, auraColors.danger.copy(alpha = 0.4f), RoundedCornerShape(12.dp))
                            .padding(horizontal = 12.dp, vertical = 9.dp)
                            .testTag("apikey_manager_error_banner"),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Default.ErrorOutline,
                            contentDescription = null,
                            tint = auraColors.danger,
                            modifier = Modifier.size(18.dp)
                        )
                        Text(
                            text = verifyFeedbackError,
                            style = MaterialTheme.typography.bodySmall,
                            color = auraColors.danger
                        )
                    }
                }

                Button(
                    onClick = {
                        val trimmed = rawKeysInput.trim()
                        if (trimmed.isNotEmpty()) {
                            pendingClearAfterVerify = true
                            onAddKeys(trimmed, labelInput.trim())
                        }
                    },
                    enabled = rawKeysInput.isNotBlank() && !isVerifyingNewKeys,
                    shape = RoundedCornerShape(12.dp),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = auraColors.accent,
                        contentColor = auraColors.onAccent
                    ),
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 48.dp)
                        .testTag("apikey_add_button")
                ) {
                    if (isVerifyingNewKeys) {
                        CircularProgressIndicator(
                            color = auraColors.onAccent,
                            strokeWidth = 2.dp,
                            modifier = Modifier.size(16.dp)
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        Text(
                            text = "Verifying Key...",
                            fontWeight = FontWeight.Bold,
                            fontSize = 13.sp
                        )
                    } else {
                        Icon(
                            imageVector = Icons.Default.Add,
                            contentDescription = null,
                            modifier = Modifier.size(18.dp)
                        )
                        Spacer(modifier = Modifier.width(6.dp))
                        Text(
                            text = if (snapshot.isPublicEdition) "Verify Live & Save Key" else "Verify & Save to Pool",
                            fontWeight = FontWeight.Bold,
                            fontSize = 13.sp
                        )
                    }
                }

                Text(
                    text = when (authMode) {
                        AuthMode.GOOGLE -> "Encrypted with AES-256 and auto-synced to your Google Cloud account for automatic restore."
                        else -> "Encrypted per account on this device. Sign in with Google to auto-sync API keys across devices."
                    },
                    style = MaterialTheme.typography.labelSmall,
                    color = auraColors.textMuted
                )
            }

            // 3. Saved API Keys List
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = "Saved API Keys (${snapshot.keys.size}/30)",
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.Bold,
                    color = auraColors.textPrimary
                )
                if (snapshot.lastActiveBackendLabel.isNotBlank()) {
                    Surface(
                        shape = RoundedCornerShape(50),
                        color = auraColors.surface2,
                        border = BorderStroke(0.6.dp, auraColors.borderSubtle)
                    ) {
                        Text(
                            text = snapshot.lastActiveBackendLabel,
                            fontFamily = JetBrainsMono,
                            fontSize = 9.5.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = auraColors.textSecondary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp)
                        )
                    }
                }
            }

            if (snapshot.keys.isEmpty()) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(14.dp))
                        .background(auraColors.surface2.copy(alpha = 0.45f))
                        .border(0.75.dp, auraColors.borderSubtle, RoundedCornerShape(14.dp))
                        .padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Text(
                        text = if (snapshot.isPublicEdition) {
                            "No verified live API keys added yet"
                        } else {
                            "No backup API keys added yet"
                        },
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.Bold,
                        color = auraColors.textPrimary
                    )
                    Text(
                        text = if (snapshot.isPublicEdition) {
                            "Add free live Gemini (AIza... / AQ....) or Groq Whisper (gsk_...) keys above so Public Edition auto-rotates across your keys whenever rate limits happen. Dead keys are rejected."
                        } else {
                            "Personal Edition uses built-in Firebase AI by default (no login required). Add backup Gemini or Groq Whisper keys above so captions seamlessly switch to your pool on quota limits."
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = auraColors.textSecondary,
                        lineHeight = 18.sp
                    )
                }
            } else {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    snapshot.keys.forEach { entry ->
                        ApiKeyEntryCard(
                            entry = entry,
                            nowMs = nowMs,
                            onToggleEnabled = { onToggleKeyEnabled(entry.id, it) },
                            onRename = {
                                renamingEntry = entry
                                renameDraft = entry.label
                            },
                            onTest = { onTestSingleKey(entry.id) },
                            onDelete = { onRemoveKey(entry.id) }
                        )
                    }
                }
            }
        }
    }

    val targetToRename = renamingEntry
    if (targetToRename != null) {
        AlertDialog(
            onDismissRequest = { renamingEntry = null },
            containerColor = auraColors.surface1,
            titleContentColor = auraColors.textPrimary,
            textContentColor = auraColors.textSecondary,
            title = {
                Text(
                    text = "Rename API Key",
                    fontWeight = FontWeight.Bold
                )
            },
            text = {
                Column(
                    modifier = Modifier.verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Text(
                        text = targetToRename.maskedKey,
                        fontFamily = JetBrainsMono,
                        fontSize = 12.sp,
                        color = auraColors.textMuted
                    )
                    OutlinedTextField(
                        value = renameDraft,
                        onValueChange = { renameDraft = it.take(28) },
                        label = { Text(stringResource(R.string.label_key_label)) },
                        singleLine = true,
                        shape = RoundedCornerShape(12.dp),
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("apikey_rename_input")
                    )
                }
            },
            confirmButton = {
                TextButton(
                    enabled = renameDraft.trim().isNotEmpty(),
                    onClick = {
                        onRenameKey(targetToRename.id, renameDraft.trim())
                        renamingEntry = null
                    },
                    modifier = Modifier.testTag("apikey_rename_confirm")
                ) {
                    Text(stringResource(R.string.action_save), fontWeight = FontWeight.Bold, color = auraColors.accent)
                }
            },
            dismissButton = {
                TextButton(onClick = { renamingEntry = null }) {
                    Text(stringResource(R.string.action_cancel), color = auraColors.textSecondary)
                }
            }
        )
    }
}

@Composable
private fun PoolStatChip(
    label: String,
    value: String,
    accentColor: Color,
    modifier: Modifier = Modifier
) {
    val auraColors = LocalAuraColors.current
    Column(
        modifier = modifier
            .clip(RoundedCornerShape(12.dp))
            .background(auraColors.surface1.copy(alpha = 0.92f))
            .border(0.65.dp, auraColors.borderSubtle, RoundedCornerShape(12.dp))
            .padding(vertical = 9.dp, horizontal = 6.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(2.dp)
    ) {
        Text(
            text = value,
            fontFamily = JetBrainsMono,
            fontSize = 17.sp,
            fontWeight = FontWeight.ExtraBold,
            color = accentColor
        )
        Text(
            text = label,
            fontSize = 10.sp,
            fontWeight = FontWeight.Medium,
            color = auraColors.textSecondary,
            maxLines = 1
        )
    }
}

@Composable
private fun ApiKeyEntryCard(
    entry: ApiKeyEntry,
    nowMs: Long,
    onToggleEnabled: (Boolean) -> Unit,
    onRename: () -> Unit,
    onTest: () -> Unit,
    onDelete: () -> Unit
) {
    val auraColors = LocalAuraColors.current
    val remainingCooldownSec = ((entry.cooldownUntilMs - nowMs) / 1000L).coerceAtLeast(0L)
    val isCooling = entry.enabled && remainingCooldownSec > 0L

    val (statusText, statusColor) = when {
        !entry.enabled -> "Disabled" to auraColors.textMuted
        entry.status == ApiKeyHealthStatus.TESTING -> "Testing..." to auraColors.accent
        isCooling -> "Cooldown ${remainingCooldownSec}s" to auraColors.warning
        entry.status == ApiKeyHealthStatus.ACTIVE -> {
            val ms = entry.lastLatencyMs?.let { " · ${it}ms" }.orEmpty()
            "Active$ms" to auraColors.success
        }
        entry.status == ApiKeyHealthStatus.RATE_LIMITED -> "Rate Limited" to auraColors.warning
        entry.status == ApiKeyHealthStatus.INVALID -> "Invalid Key" to auraColors.danger
        entry.status == ApiKeyHealthStatus.ERROR -> "Error" to auraColors.danger
        else -> "Untested" to auraColors.textSecondary
    }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(16.dp))
            .background(auraColors.surface2.copy(alpha = if (entry.enabled) 0.72f else 0.35f))
            .border(
                width = 0.75.dp,
                color = auraColors.borderSubtle,
                shape = RoundedCornerShape(16.dp)
            )
            .padding(horizontal = 14.dp, vertical = 12.dp)
            .testTag("apikey_row_${entry.id}"),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(7.dp)
                ) {
                    Box(
                        modifier = Modifier
                            .size(8.dp)
                            .clip(CircleShape)
                            .background(statusColor)
                    )
                    Text(
                        text = entry.label,
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.Bold,
                        color = auraColors.textPrimary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f, fill = false)
                    )
                    val providerColor = if (entry.provider == AiKeyProvider.GROQ) {
                        com.aurastream.app.ui.theme.ProviderColors.groqLabel(auraColors.isDark)
                    } else {
                        auraColors.accent
                    }
                    Surface(
                        shape = RoundedCornerShape(6.dp),
                        color = providerColor.copy(alpha = 0.14f)
                    ) {
                        Text(
                            text = if (entry.provider == AiKeyProvider.GROQ) "Groq" else "Gemini",
                            fontFamily = JetBrainsMono,
                            fontSize = 9.5.sp,
                            fontWeight = FontWeight.Bold,
                            color = providerColor,
                            modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                        )
                    }
                }
                Spacer(modifier = Modifier.height(2.dp))
                Text(
                    text = entry.maskedKey,
                    fontFamily = JetBrainsMono,
                    fontSize = 11.5.sp,
                    color = auraColors.textSecondary
                )
            }

            Surface(
                shape = RoundedCornerShape(50),
                color = statusColor.copy(alpha = 0.14f),
                border = BorderStroke(0.6.dp, statusColor.copy(alpha = 0.45f))
            ) {
                Text(
                    text = statusText,
                    fontFamily = JetBrainsMono,
                    fontSize = 10.sp,
                    fontWeight = FontWeight.Bold,
                    color = statusColor,
                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp)
                )
            }
        }

        val modelQuotaHint = if (entry.enabled && entry.status != ApiKeyHealthStatus.INVALID && entry.totalModelCount > 0) {
            "${entry.readyModelCount}/${entry.totalModelCount} models ready"
        } else {
            ""
        }
        val detailLine = when {
            !entry.lastError.isNullOrBlank() -> entry.lastError
            entry.lastModel.isNotBlank() -> buildString {
                append("Model: ${entry.lastModel}")
                if (entry.successCount > 0) append(" · ${entry.successCount} routed")
                if (modelQuotaHint.isNotEmpty()) append(" · $modelQuotaHint")
            }
            entry.successCount > 0 -> buildString {
                append("${entry.successCount} requests routed")
                if (modelQuotaHint.isNotEmpty()) append(" · $modelQuotaHint")
            }
            modelQuotaHint.isNotEmpty() -> "$modelQuotaHint · Tap Test to verify live latency"
            else -> "Tap Test to verify live quota & latency"
        }
        Text(
            text = detailLine,
            style = MaterialTheme.typography.labelSmall,
            color = if (!entry.lastError.isNullOrBlank()) auraColors.danger else auraColors.textMuted,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis
        )

        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Row(
                modifier = Modifier
                    .weight(1f, fill = false)
                    .padding(end = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                Switch(
                    checked = entry.enabled,
                    onCheckedChange = onToggleEnabled,
                    modifier = Modifier.testTag("apikey_toggle_${entry.id}")
                )
                Text(
                    text = if (entry.enabled) "Enabled" else "Paused",
                    style = MaterialTheme.typography.labelSmall,
                    color = auraColors.textSecondary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }

            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(2.dp)
            ) {
                OutlinedButton(
                    onClick = onTest,
                    enabled = entry.status != ApiKeyHealthStatus.TESTING,
                    shape = RoundedCornerShape(10.dp),
                    border = BorderStroke(0.75.dp, auraColors.accent.copy(alpha = 0.55f)),
                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 6.dp),
                    modifier = Modifier
                        .heightIn(min = 48.dp)
                        .testTag("apikey_test_${entry.id}")
                ) {
                    if (entry.status == ApiKeyHealthStatus.TESTING) {
                        CircularProgressIndicator(
                            color = auraColors.accent,
                            strokeWidth = 2.dp,
                            modifier = Modifier.size(14.dp)
                        )
                    } else {
                        Icon(
                            imageVector = Icons.Default.PlayArrow,
                            contentDescription = null,
                            tint = auraColors.accent,
                            modifier = Modifier.size(15.dp)
                        )
                    }
                    Spacer(modifier = Modifier.width(3.dp))
                    Text(
                        text = if (entry.status == ApiKeyHealthStatus.TESTING) "Testing" else "Live Test",
                        fontSize = 11.5.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = auraColors.textPrimary,
                        maxLines = 1
                    )
                }

                IconButton(
                    onClick = onRename,
                    modifier = Modifier.testTag("apikey_rename_${entry.id}")
                ) {
                    Icon(
                        imageVector = Icons.Default.Edit,
                        contentDescription = "Rename API key ${entry.label}",
                        tint = auraColors.textSecondary,
                        modifier = Modifier.size(19.dp)
                    )
                }

                IconButton(
                    onClick = onDelete,
                    modifier = Modifier.testTag("apikey_delete_${entry.id}")
                ) {
                    Icon(
                        imageVector = Icons.Default.DeleteOutline,
                        contentDescription = "Remove API key ${entry.label}",
                        tint = auraColors.danger,
                        modifier = Modifier.size(20.dp)
                    )
                }
            }
        }
    }
}
