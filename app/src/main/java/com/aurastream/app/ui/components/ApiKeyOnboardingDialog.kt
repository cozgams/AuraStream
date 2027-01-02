package com.aurastream.app.ui.components

import android.app.Activity
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import androidx.core.net.toUri
import androidx.browser.customtabs.CustomTabsIntent
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.HelpOutline
import androidx.compose.material.icons.automirrored.filled.OpenInNew
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.CloudDone
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.ContentPaste
import androidx.compose.material.icons.filled.ErrorOutline
import androidx.compose.material.icons.filled.Key
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.Person
import androidx.compose.material.icons.filled.VerifiedUser
import androidx.compose.material.icons.filled.Visibility
import androidx.compose.material.icons.filled.VisibilityOff
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.DialogWindowProvider
import android.view.WindowManager
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.aurastream.app.R
import com.aurastream.app.data.AiKeyProvider
import com.aurastream.app.data.ApiKeyEntry
import com.aurastream.app.data.ApiKeyHealthStatus
import com.aurastream.app.data.ApiKeyPoolSnapshot
import com.aurastream.app.data.AuthMode
import com.aurastream.app.data.GeminiApiKeyPool
import com.aurastream.app.ui.theme.GoogleBrandColors
import com.aurastream.app.ui.theme.JetBrainsMono
import com.aurastream.app.ui.theme.LocalAuraColors
import kotlinx.coroutines.delay

/**
 * First-time opening onboarding guide for adding free Gemini (`AIza...` / `AQ....`) or Groq Whisper (`gsk_...`)
 * API keys with direct provider console links, live verification feedback, and Google cloud sync prompt.
 *
 * This App Created by AAA. All rights reserved.
 */
@Composable
fun ApiKeyOnboardingDialog(
    snapshot: ApiKeyPoolSnapshot,
    authMode: AuthMode,
    isMandatory: Boolean = snapshot.isPublicEdition && !snapshot.hasMandatoryLiveKeyForPublic,
    isVerifyingKeys: Boolean,
    verifyFeedbackError: String?,
    hasOfflineDownloads: Boolean = false,
    onUseOfflineMode: (() -> Unit)? = null,
    onClearVerifyError: () -> Unit = {},
    onAddAndVerifyKeys: (rawInput: String, label: String) -> Unit,
    onSignInToUnlock: () -> Unit,
    onDismiss: () -> Unit
) {
    val auraColors = LocalAuraColors.current
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val windowInfo = LocalWindowInfo.current
    var rawKeyInput by remember { mutableStateOf("") }
    var labelInput by remember { mutableStateOf("") }
    var showRawInput by remember { mutableStateOf(false) }
    var pendingClearAfterVerify by remember { mutableStateOf(false) }
    var clipboardDetectedKeys by remember { mutableStateOf<List<String>>(emptyList()) }
    var dismissedClipSignature by remember { mutableStateOf<String?>(null) }

    val latestSnapshotKeys by rememberUpdatedState(snapshot.keys)
    val latestRawKeyInput by rememberUpdatedState(rawKeyInput)

    val scanClipboardNow = remember(context) {
        {
            val found = readClipboardCandidateKeys(context, latestSnapshotKeys)
            val sig = found.joinToString("\n")
            clipboardDetectedKeys = if (found.isNotEmpty() && sig != dismissedClipSignature && latestRawKeyInput.isBlank()) {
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

    val verifiedCount = snapshot.verifiedLiveCount
    val hasAnyReady = snapshot.activeHealthyCount > 0

    LaunchedEffect(isVerifyingKeys, verifyFeedbackError, verifiedCount) {
        if (!isVerifyingKeys && pendingClearAfterVerify) {
            pendingClearAfterVerify = false
            if (verifyFeedbackError.isNullOrBlank()) {
                rawKeyInput = ""
                labelInput = ""
                clipboardDetectedKeys = emptyList()
            }
        }
    }

    val focusManager = androidx.compose.ui.platform.LocalFocusManager.current
    Dialog(
        onDismissRequest = {
            if (!isMandatory) onDismiss()
        },
        properties = DialogProperties(
            dismissOnBackPress = !isMandatory,
            dismissOnClickOutside = !isMandatory,
            usePlatformDefaultWidth = false
        )
    ) {
        androidx.activity.compose.BackHandler(enabled = isMandatory) {
            (context as? Activity)?.moveTaskToBack(true)
        }
        val dialogView = LocalView.current
        SideEffect {
            val dialogWindow = (dialogView.parent as? DialogWindowProvider)?.window
            if (dialogWindow != null) {
                dialogWindow.addFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND)
                dialogWindow.setDimAmount(0.68f)
            }
        }
        val isCompactDialogLandscape = LocalConfiguration.current.screenHeightDp < 500
        Surface(
            shape = RoundedCornerShape(26.dp),
            color = auraColors.surface1,
            contentColor = auraColors.textPrimary,
            border = BorderStroke(1.dp, if (isMandatory) auraColors.accent.copy(alpha = 0.38f) else auraColors.borderSubtle),
            tonalElevation = 8.dp,
            shadowElevation = 12.dp,
            modifier = Modifier
                .widthIn(max = 520.dp)
                .fillMaxWidth()
                .systemBarsPadding()
                .displayCutoutPadding()
                .imePadding()
                .padding(horizontal = 16.dp, vertical = if (isCompactDialogLandscape) 8.dp else 16.dp)
                .heightIn(max = 720.dp)
                .testTag("apikey_onboarding_dialog")
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(
                        Brush.verticalGradient(
                            colors = listOf(
                                auraColors.accent.copy(alpha = if (auraColors.isDark) 0.14f else 0.08f),
                                auraColors.surface1
                            ),
                            endY = 340f
                        )
                    )
            ) {
                Column(
                    modifier = Modifier
                        .weight(1f, fill = false)
                        .fillMaxWidth()
                        .verticalScroll(rememberScrollState())
                        .padding(
                            start = if (isCompactDialogLandscape) 14.dp else 18.dp,
                            end = if (isCompactDialogLandscape) 14.dp else 18.dp,
                            top = if (isCompactDialogLandscape) 14.dp else 18.dp,
                            bottom = if (isCompactDialogLandscape) 8.dp else 12.dp
                        ),
                    verticalArrangement = Arrangement.spacedBy(if (isCompactDialogLandscape) 9.dp else 12.dp)
                ) {
                // Header
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.Top
                ) {
                    Row(
                        modifier = Modifier.weight(1f),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        Box(
                            modifier = Modifier
                                .size(46.dp)
                                .clip(RoundedCornerShape(14.dp))
                                .background(
                                    Brush.linearGradient(
                                        colors = listOf(
                                            auraColors.accent.copy(alpha = 0.22f),
                                            auraColors.accentSoft
                                        )
                                    )
                                )
                                .border(0.8.dp, auraColors.accent.copy(alpha = 0.32f), RoundedCornerShape(14.dp)),
                            contentAlignment = Alignment.Center
                        ) {
                            Icon(
                                imageVector = if (isMandatory) Icons.Default.Lock else Icons.Default.Key,
                                contentDescription = null,
                                tint = auraColors.accent,
                                modifier = Modifier.size(22.dp)
                            )
                        }
                        Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
                            if (isMandatory) {
                                Surface(
                                    shape = RoundedCornerShape(6.dp),
                                    color = auraColors.accent.copy(alpha = 0.16f),
                                    border = BorderStroke(0.75.dp, auraColors.accent.copy(alpha = 0.45f)),
                                    modifier = Modifier.testTag("onboarding_mandatory_badge")
                                ) {
                                    Text(
                                        text = stringResource(R.string.apikey_mandatory_badge),
                                        fontFamily = JetBrainsMono,
                                        fontSize = 9.5.sp,
                                        fontWeight = FontWeight.Bold,
                                        color = auraColors.accent,
                                        modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                                    )
                                }
                            }
                            Text(
                                text = if (isMandatory) {
                                    stringResource(R.string.apikey_mandatory_title)
                                } else {
                                    "Enable English Voice CC"
                                },
                                style = MaterialTheme.typography.titleMedium,
                                fontWeight = FontWeight.ExtraBold,
                                color = auraColors.textPrimary
                            )
                            Text(
                                text = if (snapshot.isPublicEdition) {
                                    stringResource(R.string.apikey_mandatory_subtitle)
                                } else {
                                    "Personal Edition · Add optional backup Gemini / Groq keys"
                                },
                                style = MaterialTheme.typography.labelSmall,
                                color = auraColors.accent,
                                fontWeight = FontWeight.SemiBold
                            )
                        }
                    }

                    if (!isMandatory) {
                        IconButton(
                            onClick = onDismiss,
                            modifier = Modifier.testTag("onboarding_close_btn")
                        ) {
                            Icon(
                                imageVector = Icons.Default.Close,
                                contentDescription = "Skip API Key Setup",
                                tint = auraColors.textMuted,
                                modifier = Modifier.size(20.dp)
                            )
                        }
                    }
                }

                // Edition policy & live-only verification notice
                Surface(
                    shape = RoundedCornerShape(14.dp),
                    color = auraColors.surface2.copy(alpha = 0.72f),
                    border = BorderStroke(0.75.dp, auraColors.borderSubtle),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(
                        modifier = Modifier.padding(12.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Text(
                            text = if (snapshot.isPublicEdition) {
                                stringResource(R.string.apikey_mandatory_policy)
                            } else {
                                "Personal Edition includes built-in AI captions and seamlessly rotates to your backup Gemini or Groq Whisper keys whenever quota limits are reached."
                            },
                            style = MaterialTheme.typography.bodySmall,
                            color = auraColors.textSecondary,
                            lineHeight = 18.sp
                        )
                        if (snapshot.isPublicEdition) {
                            Row(
                                verticalAlignment = Alignment.Top,
                                horizontalArrangement = Arrangement.spacedBy(7.dp),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(10.dp))
                                    .background(auraColors.surface1.copy(alpha = 0.7f))
                                    .padding(horizontal = 10.dp, vertical = 8.dp)
                            ) {
                                Icon(
                                    imageVector = Icons.AutoMirrored.Filled.HelpOutline,
                                    contentDescription = null,
                                    tint = auraColors.accent,
                                    modifier = Modifier
                                        .padding(top = 1.dp)
                                        .size(16.dp)
                                )
                                Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                    Text(
                                        text = stringResource(R.string.apikey_help_title),
                                        style = MaterialTheme.typography.labelSmall,
                                        fontWeight = FontWeight.Bold,
                                        color = auraColors.textPrimary
                                    )
                                    Text(
                                        text = stringResource(R.string.apikey_help_steps),
                                        style = MaterialTheme.typography.labelSmall,
                                        color = auraColors.textSecondary,
                                        lineHeight = 16.sp
                                    )
                                }
                            }
                        }
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            Icon(
                                imageVector = if (authMode == AuthMode.GOOGLE) Icons.Default.CloudDone else Icons.Default.VerifiedUser,
                                contentDescription = null,
                                tint = if (authMode == AuthMode.GOOGLE) auraColors.success else auraColors.accent,
                                modifier = Modifier.size(15.dp)
                            )
                            Text(
                                text = when (authMode) {
                                    AuthMode.GOOGLE -> "Signed in with Google · Verified keys auto-sync to your cloud account."
                                    AuthMode.EMAIL -> if (snapshot.isPublicEdition) {
                                        "Member account · Live key stays encrypted on this device. Connect Google to cloud-sync."
                                    } else {
                                        "Member account · Verified keys stay encrypted on this device."
                                    }
                                    AuthMode.GUEST -> "Sign in with Google to restore or sync encrypted keys across devices."
                                },
                                style = MaterialTheme.typography.labelSmall,
                                color = auraColors.textPrimary
                            )
                        }
                    }
                }

                // Non-Google member CTA banner with official Google Identity styling
                if (authMode != AuthMode.GOOGLE) {
                    val googleBtnBg = if (auraColors.isDark) GoogleBrandColors.ButtonDarkBg else GoogleBrandColors.ButtonLightBg
                    val googleBtnBorder = if (auraColors.isDark) GoogleBrandColors.ButtonDarkBorder else GoogleBrandColors.ButtonLightBorder
                    val googleBtnText = if (auraColors.isDark) GoogleBrandColors.ButtonDarkText else GoogleBrandColors.ButtonLightText
                    Surface(
                        shape = RoundedCornerShape(14.dp),
                        color = auraColors.accentSoft,
                        border = BorderStroke(0.9.dp, auraColors.accent.copy(alpha = 0.4f)),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 12.dp, vertical = 10.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                Icon(
                                    imageVector = Icons.Default.Person,
                                    contentDescription = null,
                                    tint = auraColors.accent,
                                    modifier = Modifier.size(18.dp)
                                )
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = "Connect Google to auto-sync keys",
                                        style = MaterialTheme.typography.labelLarge,
                                        fontWeight = FontWeight.Bold,
                                        color = auraColors.textPrimary
                                    )
                                    Text(
                                        text = "Auto-backs up your API keys and CC settings to the cloud.",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = auraColors.textSecondary
                                    )
                                }
                            }
                            Surface(
                                onClick = onSignInToUnlock,
                                shape = RoundedCornerShape(11.dp),
                                color = googleBtnBg,
                                border = BorderStroke(1.dp, googleBtnBorder),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .heightIn(min = 48.dp)
                                    .testTag("onboarding_sign_in_btn")
                            ) {
                                Row(
                                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.Center
                                ) {
                                    Image(
                                        painter = painterResource(id = R.drawable.ic_google_g),
                                        contentDescription = null,
                                        modifier = Modifier.size(18.dp)
                                    )
                                    Spacer(modifier = Modifier.width(8.dp))
                                    Text(
                                        text = "Connect Google Account",
                                        fontSize = 13.sp,
                                        fontWeight = FontWeight.SemiBold,
                                        color = googleBtnText
                                    )
                                }
                            }
                        }
                    }
                }

                // Step 1: Get Free Key Links
                OnboardingStepRow(stepNumber = 1, title = "Create a free API key (1 minute)")
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    ProviderGuideCard(
                        provider = AiKeyProvider.GEMINI,
                        description = "Free Google AI Studio key for multi-language CC.",
                        buttonLabel = "Get Key",
                        buttonTag = "onboarding_get_gemini_btn",
                        onOpenSite = {
                            launchProviderConsoleCustomTab(context, AiKeyProvider.GEMINI.consoleUrl)
                        }
                    )
                    ProviderGuideCard(
                        provider = AiKeyProvider.GROQ,
                        description = "Free Groq Whisper V3 key for fast English CC.",
                        buttonLabel = "Get Key",
                        buttonTag = "onboarding_get_groq_btn",
                        onOpenSite = {
                            launchProviderConsoleCustomTab(context, AiKeyProvider.GROQ.consoleUrl)
                        }
                    )
                }

                // Step 2: Paste & Verify Live
                OnboardingStepRow(stepNumber = 2, title = "Paste your key below & verify live")

                if (clipboardDetectedKeys.isNotEmpty() && !isVerifyingKeys) {
                    ClipboardDetectedKeysBanner(
                        detectedKeys = clipboardDetectedKeys,
                        bannerTag = "onboarding_clipboard_detected_banner",
                        addButtonTag = "onboarding_clipboard_add_btn",
                        onVerifyAndAdd = {
                            val joined = clipboardDetectedKeys.joinToString("\n")
                            rawKeyInput = joined
                            clipboardDetectedKeys = emptyList()
                            pendingClearAfterVerify = true
                            if (!verifyFeedbackError.isNullOrBlank()) onClearVerifyError()
                            onAddAndVerifyKeys(joined, labelInput.trim())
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
                    label = {
                        Text(
                            text = stringResource(R.string.label_apikey_optional_groq),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(imeAction = androidx.compose.ui.text.input.ImeAction.Next),
                    keyboardActions = androidx.compose.foundation.text.KeyboardActions(
                        onNext = { focusManager.moveFocus(androidx.compose.ui.focus.FocusDirection.Down) }
                    ),
                    shape = RoundedCornerShape(12.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("onboarding_label_input")
                )

                OutlinedTextField(
                    value = rawKeyInput,
                    onValueChange = {
                        rawKeyInput = it
                        if (!verifyFeedbackError.isNullOrBlank()) onClearVerifyError()
                    },
                    label = {
                        Text(
                            text = stringResource(R.string.label_apikey_paste_prompt),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    },
                    placeholder = {
                        Text(
                            text = "AIza... / gsk_...",
                            fontFamily = JetBrainsMono,
                            fontSize = 12.sp,
                            color = auraColors.textMuted,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    },
                    minLines = 1,
                    maxLines = 3,
                    visualTransformation = if (showRawInput || rawKeyInput.contains('\n')) {
                        VisualTransformation.None
                    } else {
                        PasswordVisualTransformation()
                    },
                    keyboardOptions = KeyboardOptions(
                        keyboardType = KeyboardType.Ascii,
                        autoCorrectEnabled = false,
                        imeAction = androidx.compose.ui.text.input.ImeAction.Done
                    ),
                    keyboardActions = androidx.compose.foundation.text.KeyboardActions(
                        onDone = {
                            val cleaned = rawKeyInput.trim()
                            if (cleaned.isNotEmpty() && !isVerifyingKeys) {
                                focusManager.clearFocus()
                                pendingClearAfterVerify = true
                                onAddAndVerifyKeys(cleaned, labelInput.trim())
                            }
                        }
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
                                        rawKeyInput = pasted
                                        if (!verifyFeedbackError.isNullOrBlank()) onClearVerifyError()
                                    } else {
                                        android.widget.Toast.makeText(
                                            context,
                                            "Clipboard is empty",
                                            android.widget.Toast.LENGTH_SHORT
                                        ).show()
                                    }
                                },
                                modifier = Modifier.testTag("onboarding_paste_btn")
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
                        .testTag("onboarding_key_input")
                )

                Text(
                    text = "Tip: Paste a raw key, full cURL/JSON snippet, or multiple keys for auto-failover.",
                    style = MaterialTheme.typography.labelSmall,
                    color = auraColors.textMuted
                )

                if (!verifyFeedbackError.isNullOrBlank()) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(12.dp))
                            .background(auraColors.danger.copy(alpha = 0.12f))
                            .border(0.75.dp, auraColors.danger.copy(alpha = 0.4f), RoundedCornerShape(12.dp))
                            .padding(horizontal = 12.dp, vertical = 9.dp),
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

                if (verifiedCount > 0 || (hasAnyReady && snapshot.keys.isNotEmpty())) {
                    val activeKey = snapshot.keys.firstOrNull { it.enabled && it.status == ApiKeyHealthStatus.ACTIVE }
                        ?: snapshot.keys.firstOrNull { it.enabled }
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(12.dp))
                            .background(auraColors.success.copy(alpha = 0.12f))
                            .border(0.75.dp, auraColors.success.copy(alpha = 0.4f), RoundedCornerShape(12.dp))
                            .padding(horizontal = 12.dp, vertical = 9.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Default.CheckCircle,
                            contentDescription = null,
                            tint = auraColors.success,
                            modifier = Modifier.size(18.dp)
                        )
                        Text(
                            text = if (activeKey != null) {
                                "${activeKey.provider.label} verified live (${activeKey.maskedKey}). Ready for captions."
                            } else {
                                "${snapshot.activeHealthyCount} API key(s) ready for captions."
                            },
                            style = MaterialTheme.typography.bodySmall,
                            color = auraColors.textPrimary,
                            fontWeight = FontWeight.Medium
                        )
                    }
                }
                }

                HorizontalDivider(color = auraColors.borderAlpha(0.7f))

                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(
                            horizontal = if (isCompactDialogLandscape) 14.dp else 18.dp,
                            vertical = if (isCompactDialogLandscape) 10.dp else 12.dp
                        ),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    if (!isMandatory) {
                        OutlinedButton(
                            onClick = onDismiss,
                            shape = RoundedCornerShape(12.dp),
                            border = BorderStroke(0.8.dp, auraColors.borderSubtle),
                            modifier = Modifier
                                .weight(1f)
                                .heightIn(min = 48.dp)
                                .testTag("onboarding_skip_btn")
                        ) {
                            Text(
                                text = if (hasAnyReady) "Done" else "Later",
                                fontWeight = FontWeight.SemiBold,
                                color = auraColors.textSecondary
                            )
                        }
                    } else if (hasOfflineDownloads && onUseOfflineMode != null) {
                        OutlinedButton(
                            onClick = onUseOfflineMode,
                            shape = RoundedCornerShape(12.dp),
                            border = BorderStroke(0.8.dp, auraColors.borderSubtle),
                            modifier = Modifier
                                .weight(0.9f)
                                .heightIn(min = 48.dp)
                                .testTag("onboarding_offline_mode_btn")
                        ) {
                            Text(
                                text = "Offline Mode",
                                fontWeight = FontWeight.SemiBold,
                                fontSize = 12.sp,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                color = auraColors.textSecondary
                            )
                        }
                    }

                    Button(
                        onClick = {
                            val cleaned = rawKeyInput.trim()
                            if (cleaned.isNotEmpty()) {
                                pendingClearAfterVerify = true
                                onAddAndVerifyKeys(cleaned, labelInput.trim())
                            }
                        },
                        enabled = rawKeyInput.isNotBlank() && !isVerifyingKeys,
                        shape = RoundedCornerShape(12.dp),
                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
                        colors = ButtonDefaults.buttonColors(
                            containerColor = auraColors.accent,
                            contentColor = auraColors.onAccent
                        ),
                        modifier = Modifier
                            .weight(if (isMandatory) 1f else 1.5f)
                            .heightIn(min = 48.dp)
                            .testTag("onboarding_verify_save_btn")
                    ) {
                        if (isVerifyingKeys) {
                            CircularProgressIndicator(
                                color = auraColors.onAccent,
                                strokeWidth = 2.dp,
                                modifier = Modifier.size(16.dp)
                            )
                            Spacer(modifier = Modifier.width(8.dp))
                            Text(
                                text = stringResource(R.string.action_verifying),
                                fontWeight = FontWeight.Bold,
                                fontSize = 12.5.sp,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        } else {
                            Icon(
                                imageVector = if (isMandatory) Icons.Default.VerifiedUser else Icons.Default.Add,
                                contentDescription = null,
                                modifier = Modifier.size(17.dp)
                            )
                            Spacer(modifier = Modifier.width(6.dp))
                            Text(
                                text = if (isMandatory) {
                                    stringResource(R.string.apikey_action_verify_unlock)
                                } else {
                                    stringResource(R.string.action_verify_save_key)
                                },
                                fontWeight = FontWeight.Bold,
                                fontSize = 12.5.sp,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun OnboardingStepRow(
    stepNumber: Int,
    title: String
) {
    val auraColors = LocalAuraColors.current
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Box(
            modifier = Modifier
                .size(22.dp)
                .clip(CircleShape)
                .background(auraColors.accent),
            contentAlignment = Alignment.Center
        ) {
            Text(
                text = stepNumber.toString(),
                fontFamily = JetBrainsMono,
                fontSize = 11.sp,
                fontWeight = FontWeight.Bold,
                color = auraColors.onAccent
            )
        }
        Text(
            text = title,
            style = MaterialTheme.typography.labelLarge,
            fontWeight = FontWeight.Bold,
            color = auraColors.textPrimary
        )
    }
}

@Composable
private fun ProviderGuideCard(
    provider: AiKeyProvider,
    description: String,
    buttonLabel: String,
    buttonTag: String,
    onOpenSite: () -> Unit
) {
    val auraColors = LocalAuraColors.current
    val badgeColor = if (provider == AiKeyProvider.GROQ) {
        if (auraColors.isDark) Color(0xFFFB923C) else Color(0xFFC2410C)
    } else {
        auraColors.accent
    }
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(14.dp))
            .background(auraColors.surface2.copy(alpha = 0.65f))
            .border(0.75.dp, auraColors.borderSubtle, RoundedCornerShape(14.dp))
            .padding(horizontal = 12.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                Surface(
                    shape = RoundedCornerShape(6.dp),
                    color = badgeColor.copy(alpha = 0.16f)
                ) {
                    Text(
                        text = provider.label,
                        fontFamily = JetBrainsMono,
                        fontSize = 10.sp,
                        fontWeight = FontWeight.Bold,
                        color = badgeColor,
                        modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                    )
                }
                Text(
                    text = provider.keyPrefixHint,
                    fontFamily = JetBrainsMono,
                    fontSize = 10.sp,
                    color = auraColors.textMuted
                )
            }
            Text(
                text = description,
                style = MaterialTheme.typography.bodySmall,
                color = auraColors.textSecondary,
                maxLines = 3,
                overflow = TextOverflow.Ellipsis,
                lineHeight = 16.sp
            )
        }

        Surface(
            onClick = onOpenSite,
            shape = RoundedCornerShape(10.dp),
            color = badgeColor.copy(alpha = 0.12f),
            border = BorderStroke(0.75.dp, badgeColor.copy(alpha = 0.35f)),
            modifier = Modifier
                .heightIn(min = 48.dp)
                .testTag(buttonTag)
        ) {
            Row(
                modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                Text(
                    text = buttonLabel,
                    fontSize = 11.5.sp,
                    fontWeight = FontWeight.Bold,
                    color = badgeColor
                )
                Icon(
                    imageVector = Icons.AutoMirrored.Filled.OpenInNew,
                    contentDescription = null,
                    tint = badgeColor,
                    modifier = Modifier.size(13.dp)
                )
            }
        }
    }
}

internal object ExternalKeySetupTracker {
    private const val FLOW_TTL_MS = 10L * 60L * 1000L
    private val startedAtMs = java.util.concurrent.atomic.AtomicLong(0L)
    private val _isFlowActiveFlow = MutableStateFlow(false)
    val isFlowActiveFlow: StateFlow<Boolean> = _isFlowActiveFlow.asStateFlow()

    fun markExternalFlowStarted(nowMs: Long = System.currentTimeMillis()) {
        startedAtMs.set(nowMs.coerceAtLeast(1L))
        _isFlowActiveFlow.value = true
    }

    /**
     * Marks an external launch (browser, share chooser, SAF picker, system settings) active AND
     * synchronously disables Auto-PiP on the host MainActivity before startActivity/launch runs.
     */
    fun prepareForExternalLaunch(context: Context?, nowMs: Long = System.currentTimeMillis()) {
        markExternalFlowStarted(nowMs)
        val activity = context?.let { com.aurastream.app.data.AppUpdater.findActivity(it) }
            as? com.aurastream.app.MainActivity
        activity?.syncPipParams(false)
    }

    fun isFlowActive(nowMs: Long = System.currentTimeMillis()): Boolean {
        val started = startedAtMs.get()
        if (started <= 0L) {
            _isFlowActiveFlow.value = false
            return false
        }
        val age = nowMs - started
        if (age in 0L..FLOW_TTL_MS) return true
        if (startedAtMs.compareAndSet(started, 0L)) {
            _isFlowActiveFlow.value = false
        }
        return false
    }

    fun consumeIfActive(nowMs: Long = System.currentTimeMillis()): Boolean {
        val started = startedAtMs.getAndSet(0L)
        _isFlowActiveFlow.value = false
        if (started <= 0L) return false
        val age = nowMs - started
        return age in 0L..FLOW_TTL_MS
    }

    fun resetForTesting() {
        startedAtMs.set(0L)
        _isFlowActiveFlow.value = false
    }
}

internal fun launchProviderConsoleCustomTab(context: Context, url: String) {
    ExternalKeySetupTracker.prepareForExternalLaunch(context)
    val uri = url.toUri()
    val launchedCustomTab = runCatching {
        val customTabsIntent = CustomTabsIntent.Builder()
            .setShowTitle(true)
            .setUrlBarHidingEnabled(false)
            .setShareState(CustomTabsIntent.SHARE_STATE_OFF)
            .build()
        if (context !is Activity) {
            customTabsIntent.intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        customTabsIntent.launchUrl(context, uri)
    }.isSuccess
    if (!launchedCustomTab) {
        val launchedFallback = runCatching {
            val intent = Intent(Intent.ACTION_VIEW, uri).apply {
                if (context !is Activity) addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            context.startActivity(intent)
        }.isSuccess
        if (!launchedFallback) {
            ExternalKeySetupTracker.consumeIfActive()
        }
    }
}

internal fun readClipboardCandidateKeys(
    context: Context,
    existingEntries: List<ApiKeyEntry>
): List<String> {
    return runCatching {
        val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
        val clipText = cm?.primaryClip
            ?.takeIf { it.itemCount > 0 }
            ?.getItemAt(0)
            ?.coerceToText(context)
            ?.toString()
            .orEmpty()
        GeminiApiKeyPool.extractNewCandidateKeysFromText(clipText, existingEntries)
    }.getOrDefault(emptyList())
}

@Composable
internal fun ClipboardDetectedKeysBanner(
    detectedKeys: List<String>,
    bannerTag: String,
    addButtonTag: String,
    onVerifyAndAdd: () -> Unit,
    onDismiss: () -> Unit
) {
    if (detectedKeys.isEmpty()) return
    val auraColors = LocalAuraColors.current
    val firstKey = detectedKeys.first()
    val providerLabel = if (firstKey.startsWith("gsk_")) "Groq" else "Gemini"
    val maskedPreview = GeminiApiKeyPool.maskApiKey(firstKey)
    val titleText = if (detectedKeys.size == 1) {
        "Detected $providerLabel key in clipboard"
    } else {
        "Detected ${detectedKeys.size} API keys in clipboard"
    }
    val subtitleText = if (detectedKeys.size == 1) {
        maskedPreview
    } else {
        "Ready to verify and import automatically"
    }

    Surface(
        shape = RoundedCornerShape(14.dp),
        color = auraColors.accentSoft,
        border = BorderStroke(0.85.dp, auraColors.accent.copy(alpha = 0.4f)),
        modifier = Modifier
            .fillMaxWidth()
            .testTag(bannerTag)
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 12.dp, end = 6.dp, top = 8.dp, bottom = 10.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Box(
                    modifier = Modifier
                        .size(34.dp)
                        .clip(RoundedCornerShape(10.dp))
                        .background(auraColors.accent.copy(alpha = 0.16f)),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        imageVector = Icons.Default.Key,
                        contentDescription = null,
                        tint = auraColors.accent,
                        modifier = Modifier.size(18.dp)
                    )
                }
                Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(1.dp)) {
                    Text(
                        text = titleText,
                        style = MaterialTheme.typography.labelLarge,
                        fontWeight = FontWeight.Bold,
                        color = auraColors.textPrimary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Text(
                        text = subtitleText,
                        fontFamily = if (detectedKeys.size == 1) JetBrainsMono else MaterialTheme.typography.labelSmall.fontFamily,
                        fontSize = 11.sp,
                        color = auraColors.textSecondary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                IconButton(onClick = onDismiss) {
                    Icon(
                        imageVector = Icons.Default.Close,
                        contentDescription = "Dismiss clipboard key",
                        tint = auraColors.textMuted,
                        modifier = Modifier.size(18.dp)
                    )
                }
            }
            Button(
                onClick = onVerifyAndAdd,
                shape = RoundedCornerShape(10.dp),
                colors = ButtonDefaults.buttonColors(
                    containerColor = auraColors.accent,
                    contentColor = auraColors.onAccent
                ),
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(end = 6.dp)
                    .heightIn(min = 48.dp)
                    .testTag(addButtonTag)
            ) {
                Icon(
                    imageVector = Icons.Default.VerifiedUser,
                    contentDescription = null,
                    modifier = Modifier.size(16.dp)
                )
                Spacer(modifier = Modifier.width(6.dp))
                Text(
                    text = if (detectedKeys.size == 1) "Verify & Add Automatically" else "Verify & Add All (${detectedKeys.size})",
                    style = MaterialTheme.typography.labelLarge,
                    fontWeight = FontWeight.Bold,
                    maxLines = 1
                )
            }
        }
    }
}
