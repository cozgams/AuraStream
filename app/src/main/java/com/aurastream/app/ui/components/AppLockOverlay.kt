package com.aurastream.app.ui.components

import android.app.Activity
import android.content.Intent
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.animateColorAsState
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Backspace
import androidx.compose.material.icons.filled.Fingerprint
import androidx.compose.material.icons.filled.Key
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.fragment.app.FragmentActivity
import com.aurastream.app.R
import com.aurastream.app.data.AppLockConfig
import com.aurastream.app.data.AppLockManager
import com.aurastream.app.data.AppUpdater
import com.aurastream.app.data.PhoneSecurityStatus
import com.aurastream.app.data.PinVerifyResult
import com.aurastream.app.ui.theme.LocalAuraColors
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Full-screen hardware Passkey, Phone Biometric & PIN Lock overlay.
 * Adapts cleanly to portrait phones, compact landscape screens, and tablets.
 * Zero emojis. This App Created by AAA. All rights reserved.
 */
@Composable
fun AppLockOverlay(
    lockManager: AppLockManager,
    lockSessionNonce: Int,
    onUnlocked: () -> Unit,
    onExternalAuthActiveChanged: (Boolean) -> Unit = {}
) {
    val auraColors = LocalAuraColors.current
    val context = LocalContext.current
    val haptic = LocalHapticFeedback.current
    val scope = rememberCoroutineScope()
    val hostActivity = remember(context) { AppUpdater.findActivity(context) as? FragmentActivity }

    var config by remember(lockSessionNonce) { mutableStateOf(lockManager.loadConfig()) }
    var phoneStatus by remember(lockSessionNonce) { mutableStateOf(lockManager.sensePhoneSecurityStatus()) }
    var enteredPin by remember(lockSessionNonce) { mutableStateOf("") }
    var errorMessage by remember(lockSessionNonce) { mutableStateOf<String?>(null) }
    var cooldownSeconds by remember(lockSessionNonce) { mutableIntStateOf(0) }
    var autoPromptedForNonce by remember(lockSessionNonce) { mutableStateOf(false) }
    var isVerifyingPin by remember(lockSessionNonce) { mutableStateOf(false) }
    var isPromptLaunching by remember(lockSessionNonce) { mutableStateOf(false) }

    val latestOnUnlocked by rememberUpdatedState(onUnlocked)
    val latestOnExternalAuthActiveChanged by rememberUpdatedState(onExternalAuthActiveChanged)
    val lifecycleOwner = androidx.lifecycle.compose.LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner, lockManager) {
        val observer = androidx.lifecycle.LifecycleEventObserver { _, event ->
            if (event == androidx.lifecycle.Lifecycle.Event.ON_RESUME) {
                val freshConfig = lockManager.loadConfig()
                val freshPhone = lockManager.sensePhoneSecurityStatus()
                config = freshConfig
                phoneStatus = freshPhone
                cooldownSeconds = lockManager.remainingPinLockoutSeconds()
                if (!freshConfig.isEnabled || !freshConfig.canUnlockWithPhoneOrPin(freshPhone)) {
                    latestOnExternalAuthActiveChanged(false)
                    latestOnUnlocked()
                }
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
            latestOnExternalAuthActiveChanged(false)
        }
    }

    val legacyCredentialLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.StartActivityForResult()
    ) { result ->
        isPromptLaunching = false
        latestOnExternalAuthActiveChanged(false)
        if (result.resultCode == Activity.RESULT_OK) {
            lockManager.verifyDevicePasskeyChallenge()
            lockManager.clearFailedAttemptState()
            latestOnUnlocked()
        } else {
            errorMessage = "Phone lock verification canceled"
        }
    }

    LaunchedEffect(lockSessionNonce, config.lockoutUntilMs) {
        cooldownSeconds = lockManager.remainingPinLockoutSeconds()
    }

    LaunchedEffect(cooldownSeconds) {
        while (cooldownSeconds > 0) {
            delay(1_000L)
            cooldownSeconds = lockManager.remainingPinLockoutSeconds()
            if (cooldownSeconds == 0) {
                errorMessage = null
            }
        }
    }

    fun triggerPhonePasskeyUnlock() {
        val act = hostActivity ?: return
        if (isPromptLaunching) return
        isPromptLaunching = true
        errorMessage = null
        latestOnExternalAuthActiveChanged(true)
        lockManager.launchPhonePasskeyPrompt(
            activity = act,
            title = "Unlock AuraStream",
            subtitle = "Use your phone passkey, biometric, or screen lock",
            allowAppPinFallback = config.hasPinConfigured,
            onLegacyCredentialIntent = { credIntent: Intent ->
                runCatching { legacyCredentialLauncher.launch(credIntent) }
                    .onFailure {
                        isPromptLaunching = false
                        latestOnExternalAuthActiveChanged(false)
                        errorMessage = "Unable to open phone lock"
                    }
            },
            onSuccess = {
                isPromptLaunching = false
                latestOnExternalAuthActiveChanged(false)
                latestOnUnlocked()
            },
            onUseAppPin = {
                isPromptLaunching = false
                latestOnExternalAuthActiveChanged(false)
            },
            onCanceled = {
                isPromptLaunching = false
                latestOnExternalAuthActiveChanged(false)
            },
            onError = { msg ->
                isPromptLaunching = false
                latestOnExternalAuthActiveChanged(false)
                errorMessage = msg
            }
        )
    }

    val canUsePhonePasskey = config.syncWithPhoneLock && phoneStatus.isPhoneProtected && hostActivity != null

    LaunchedEffect(lockSessionNonce, canUsePhonePasskey) {
        if (canUsePhonePasskey && !autoPromptedForNonce) {
            autoPromptedForNonce = true
            delay(120L)
            triggerPhonePasskeyUnlock()
        }
    }

    // Prevent Back button from bypassing the lock screen
    BackHandler(enabled = true) {
        AppUpdater.findActivity(context)?.moveTaskToBack(true)
    }

    fun handleDigit(digit: String) {
        if (!config.hasPinConfigured || cooldownSeconds > 0 || isVerifyingPin) return
        if (enteredPin.length >= config.pinLength) return
        haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
        errorMessage = null
        val updated = enteredPin + digit
        enteredPin = updated
        if (updated.length == config.pinLength) {
            isVerifyingPin = true
            scope.launch {
                try {
                    val res = withContext(Dispatchers.Default) {
                        lockManager.verifyPin(updated)
                    }
                    when (res) {
                        is PinVerifyResult.Success -> {
                            latestOnUnlocked()
                        }
                        is PinVerifyResult.WrongPin -> {
                            haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                            enteredPin = ""
                            config = lockManager.loadConfig()
                            errorMessage = "Incorrect PIN (${res.remainingAttempts} tries before pause)"
                        }
                        is PinVerifyResult.LockedOut -> {
                            haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                            enteredPin = ""
                            config = lockManager.loadConfig()
                            cooldownSeconds = res.remainingSeconds
                            errorMessage = "Too many attempts · Wait ${res.remainingSeconds}s"
                        }
                        is PinVerifyResult.NotConfigured -> {
                            enteredPin = ""
                            errorMessage = "No App PIN set · Use Phone Passkey"
                        }
                    }
                } finally {
                    isVerifyingPin = false
                }
            }
        }
    }

    fun handleBackspace() {
        if (enteredPin.isNotEmpty() && cooldownSeconds <= 0 && !isVerifyingPin) {
            haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
            enteredPin = enteredPin.dropLast(1)
            errorMessage = null
        }
    }

    val bgBrush = remember(auraColors.isDark, auraColors.topGlow, auraColors.background, auraColors.canvas) {
        Brush.verticalGradient(
            if (auraColors.isDark) {
                listOf(auraColors.topGlow, auraColors.background, auraColors.canvas)
            } else {
                listOf(Color(0xFFEAF2FF), Color(0xFFF6F9FF), Color(0xFFFFFFFF))
            }
        )
    }

    BoxWithConstraints(
        modifier = Modifier
            .fillMaxSize()
            .background(bgBrush)
            .pointerInput(Unit) {
                awaitPointerEventScope {
                    while (true) {
                        val event = awaitPointerEvent()
                        event.changes.forEach { it.consume() }
                    }
                }
            }
            .statusBarsPadding()
            .navigationBarsPadding()
            .testTag("app_lock_overlay")
    ) {
        val isCompactLandscape = maxWidth >= 560.dp && maxHeight < 520.dp
        val isCompactKeypadHeight = maxHeight < 640.dp

        if (isCompactLandscape && config.hasPinConfigured) {
            Row(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(horizontal = 24.dp, vertical = 14.dp),
                horizontalArrangement = Arrangement.spacedBy(24.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(
                    modifier = Modifier
                        .weight(1f)
                        .verticalScroll(rememberScrollState()),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    LockIdentityHeader(
                        config = config,
                        phoneStatus = phoneStatus,
                        compact = true
                    )
                    PinDotsRow(
                        pinLength = config.pinLength,
                        filledCount = enteredPin.length,
                        hasError = !errorMessage.isNullOrBlank() || cooldownSeconds > 0
                    )
                    LockStatusBanner(
                        errorMessage = errorMessage,
                        cooldownSeconds = cooldownSeconds
                    )
                    if (canUsePhonePasskey) {
                        PhonePasskeyActionButton(
                            phoneStatus = phoneStatus,
                            onClick = { triggerPhonePasskeyUnlock() }
                        )
                    }
                }

                Box(
                    modifier = Modifier
                        .weight(1f)
                        .verticalScroll(rememberScrollState()),
                    contentAlignment = Alignment.Center
                ) {
                    PinNumericKeypad(
                        compact = true,
                        enabled = cooldownSeconds <= 0 && !isVerifyingPin,
                        isDimmed = cooldownSeconds > 0,
                        showPasskeyCornerKey = canUsePhonePasskey,
                        onDigit = ::handleDigit,
                        onBackspace = ::handleBackspace,
                        onPasskey = { triggerPhonePasskeyUnlock() }
                    )
                }
            }
        } else {
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 24.dp, vertical = 20.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.SpaceBetween
            ) {
                Spacer(modifier = Modifier.height(8.dp))

                Column(
                    modifier = Modifier.widthIn(max = 360.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(14.dp)
                ) {
                    LockIdentityHeader(
                        config = config,
                        phoneStatus = phoneStatus,
                        compact = false
                    )
                    if (config.hasPinConfigured) {
                        Spacer(modifier = Modifier.height(4.dp))
                        PinDotsRow(
                            pinLength = config.pinLength,
                            filledCount = enteredPin.length,
                            hasError = !errorMessage.isNullOrBlank() || cooldownSeconds > 0
                        )
                    }
                    LockStatusBanner(
                        errorMessage = errorMessage,
                        cooldownSeconds = cooldownSeconds
                    )
                }

                if (config.hasPinConfigured) {
                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        PinNumericKeypad(
                            compact = isCompactKeypadHeight,
                            enabled = cooldownSeconds <= 0 && !isVerifyingPin,
                            isDimmed = cooldownSeconds > 0,
                            showPasskeyCornerKey = canUsePhonePasskey,
                            onDigit = ::handleDigit,
                            onBackspace = ::handleBackspace,
                            onPasskey = { triggerPhonePasskeyUnlock() }
                        )
                        if (canUsePhonePasskey) {
                            PhonePasskeyActionButton(
                                phoneStatus = phoneStatus,
                                onClick = { triggerPhonePasskeyUnlock() }
                            )
                        }
                    }
                } else {
                    Column(
                        modifier = Modifier.widthIn(max = 320.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        Button(
                            onClick = { triggerPhonePasskeyUnlock() },
                            shape = RoundedCornerShape(16.dp),
                            colors = ButtonDefaults.buttonColors(
                                containerColor = auraColors.accent,
                                contentColor = auraColors.onAccent
                            ),
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(54.dp)
                                .testTag("app_lock_passkey_button")
                        ) {
                            Icon(
                                imageVector = Icons.Default.Fingerprint,
                                contentDescription = null,
                                modifier = Modifier.size(22.dp)
                            )
                            Spacer(modifier = Modifier.width(10.dp))
                            Text(
                                text = "Unlock with Phone Passkey",
                                style = MaterialTheme.typography.titleSmall,
                                fontWeight = FontWeight.Bold
                            )
                        }
                    }
                }

                Text(
                    text = stringResource(R.string.brand_attribution),
                    style = MaterialTheme.typography.labelSmall,
                    color = auraColors.textMuted,
                    textAlign = TextAlign.Center
                )
            }
        }
    }
}

@Composable
private fun LockIdentityHeader(
    config: AppLockConfig,
    phoneStatus: PhoneSecurityStatus,
    compact: Boolean
) {
    val auraColors = LocalAuraColors.current
    val subtitle = when {
        config.syncWithPhoneLock && phoneStatus.isPhoneProtected && config.hasPinConfigured ->
            "Use Phone Passkey or enter your ${config.pinLength}-digit PIN"
        config.syncWithPhoneLock && phoneStatus.isPhoneProtected ->
            "Synced with phone passkey and screen lock"
        else ->
            "Enter your ${config.pinLength}-digit App PIN"
    }

    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(if (compact) 6.dp else 10.dp)
    ) {
        Box(contentAlignment = Alignment.BottomEnd) {
            Surface(
                shape = RoundedCornerShape(18.dp),
                color = auraColors.surface1,
                border = BorderStroke(1.dp, auraColors.accent.copy(alpha = 0.28f)),
                shadowElevation = if (auraColors.isDark) 2.dp else 8.dp,
                modifier = Modifier.size(if (compact) 52.dp else 64.dp)
            ) {
                Image(
                    painter = painterResource(id = R.drawable.aura_logo),
                    contentDescription = "AuraStream",
                    modifier = Modifier
                        .fillMaxSize()
                        .clip(RoundedCornerShape(18.dp))
                )
            }
            Surface(
                shape = CircleShape,
                color = auraColors.accent,
                border = BorderStroke(2.dp, auraColors.surface1),
                modifier = Modifier
                    .offset(x = 5.dp, y = 5.dp)
                    .size(24.dp)
            ) {
                Box(contentAlignment = Alignment.Center) {
                    Icon(
                        imageVector = if (config.syncWithPhoneLock) Icons.Default.Key else Icons.Default.Lock,
                        contentDescription = null,
                        tint = auraColors.onAccent,
                        modifier = Modifier.size(13.dp)
                    )
                }
            }
        }

        Text(
            text = "AuraStream Locked",
            style = if (compact) MaterialTheme.typography.titleMedium else MaterialTheme.typography.headlineSmall,
            fontWeight = FontWeight.ExtraBold,
            color = auraColors.textPrimary,
            textAlign = TextAlign.Center
        )
        Text(
            text = subtitle,
            style = MaterialTheme.typography.bodySmall,
            color = auraColors.textSecondary,
            textAlign = TextAlign.Center
        )
    }
}

@Composable
private fun PinDotsRow(
    pinLength: Int,
    filledCount: Int,
    hasError: Boolean
) {
    val auraColors = LocalAuraColors.current
    Row(
        horizontalArrangement = Arrangement.spacedBy(14.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        repeat(pinLength) { idx ->
            val filled = idx < filledCount
            val dotColor by animateColorAsState(
                targetValue = when {
                    hasError -> auraColors.danger
                    filled -> auraColors.accent
                    else -> Color.Transparent
                },
                label = "pin_dot_fill"
            )
            Box(
                modifier = Modifier
                    .size(15.dp)
                    .clip(CircleShape)
                    .background(dotColor)
                    .border(
                        width = 1.6.dp,
                        color = when {
                            hasError -> auraColors.danger
                            filled -> auraColors.accent
                            else -> auraColors.textMuted.copy(alpha = 0.55f)
                        },
                        shape = CircleShape
                    )
            )
        }
    }
}

@Composable
private fun LockStatusBanner(
    errorMessage: String?,
    cooldownSeconds: Int
) {
    val auraColors = LocalAuraColors.current
    val activeText = when {
        cooldownSeconds > 0 -> "PIN paused · Try again in ${cooldownSeconds}s or use Phone Passkey"
        !errorMessage.isNullOrBlank() -> errorMessage
        else -> null
    }
    if (activeText != null) {
        Surface(
            shape = RoundedCornerShape(12.dp),
            color = auraColors.danger.copy(alpha = 0.12f),
            border = BorderStroke(0.8.dp, auraColors.danger.copy(alpha = 0.35f))
        ) {
            Text(
                text = activeText,
                style = MaterialTheme.typography.labelMedium,
                color = auraColors.danger,
                textAlign = TextAlign.Center,
                modifier = Modifier.padding(horizontal = 14.dp, vertical = 7.dp)
            )
        }
    } else {
        Spacer(modifier = Modifier.height(28.dp))
    }
}

@Composable
private fun PhonePasskeyActionButton(
    phoneStatus: PhoneSecurityStatus,
    onClick: () -> Unit
) {
    val auraColors = LocalAuraColors.current
    TextButton(
        onClick = onClick,
        modifier = Modifier
            .heightIn(min = 48.dp)
            .testTag("app_lock_passkey_button")
    ) {
        Icon(
            imageVector = if (phoneStatus.hasBiometricEnrolled) Icons.Default.Fingerprint else Icons.Default.Key,
            contentDescription = null,
            tint = auraColors.accent,
            modifier = Modifier.size(18.dp)
        )
        Spacer(modifier = Modifier.width(8.dp))
        Text(
            text = "Unlock with Phone Passkey",
            style = MaterialTheme.typography.labelLarge,
            fontWeight = FontWeight.Bold,
            color = auraColors.accent
        )
    }
}

@Composable
private fun PinNumericKeypad(
    compact: Boolean,
    enabled: Boolean,
    isDimmed: Boolean = false,
    showPasskeyCornerKey: Boolean,
    onDigit: (String) -> Unit,
    onBackspace: () -> Unit,
    onPasskey: () -> Unit
) {
    val auraColors = LocalAuraColors.current
    val keySize = if (compact) 56.dp else 68.dp
    val rowSpacing = if (compact) 10.dp else 14.dp
    val colSpacing = if (compact) 16.dp else 22.dp

    val rows = listOf(
        listOf("1", "2", "3"),
        listOf("4", "5", "6"),
        listOf("7", "8", "9")
    )

    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(rowSpacing)
    ) {
        rows.forEach { row ->
            Row(horizontalArrangement = Arrangement.spacedBy(colSpacing)) {
                row.forEach { digit ->
                    Surface(
                        onClick = { if (enabled) onDigit(digit) },
                        enabled = enabled,
                        shape = CircleShape,
                        color = auraColors.surface1,
                        border = BorderStroke(0.8.dp, auraColors.borderSubtle),
                        shadowElevation = if (auraColors.isDark) 0.dp else 2.dp,
                        modifier = Modifier
                            .size(keySize)
                            .testTag("app_lock_key_$digit")
                    ) {
                        Box(contentAlignment = Alignment.Center) {
                            Text(
                                text = digit,
                                fontSize = if (compact) 20.sp else 24.sp,
                                fontWeight = FontWeight.Bold,
                                color = if (!isDimmed) auraColors.textPrimary else auraColors.textMuted
                            )
                        }
                    }
                }
            }
        }

        Row(horizontalArrangement = Arrangement.spacedBy(colSpacing)) {
            if (showPasskeyCornerKey) {
                Surface(
                    onClick = onPasskey,
                    shape = CircleShape,
                    color = auraColors.accentSoft,
                    border = BorderStroke(0.8.dp, auraColors.accent.copy(alpha = 0.35f)),
                    modifier = Modifier
                        .size(keySize)
                        .testTag("app_lock_key_passkey")
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        Icon(
                            imageVector = Icons.Default.Fingerprint,
                            contentDescription = "Unlock with Phone Passkey",
                            tint = auraColors.accent,
                            modifier = Modifier.size(if (compact) 24.dp else 28.dp)
                        )
                    }
                }
            } else {
                Spacer(modifier = Modifier.size(keySize))
            }

            Surface(
                onClick = { if (enabled) onDigit("0") },
                enabled = enabled,
                shape = CircleShape,
                color = auraColors.surface1,
                border = BorderStroke(0.8.dp, auraColors.borderSubtle),
                shadowElevation = if (auraColors.isDark) 0.dp else 2.dp,
                modifier = Modifier
                    .size(keySize)
                    .testTag("app_lock_key_0")
            ) {
                Box(contentAlignment = Alignment.Center) {
                    Text(
                        text = "0",
                        fontSize = if (compact) 20.sp else 24.sp,
                        fontWeight = FontWeight.Bold,
                        color = if (!isDimmed) auraColors.textPrimary else auraColors.textMuted
                    )
                }
            }

            Surface(
                onClick = { if (enabled) onBackspace() },
                enabled = enabled,
                shape = CircleShape,
                color = auraColors.surface2,
                border = BorderStroke(0.8.dp, auraColors.borderSubtle),
                modifier = Modifier
                    .size(keySize)
                    .testTag("app_lock_backspace")
            ) {
                Box(contentAlignment = Alignment.Center) {
                    Icon(
                        imageVector = Icons.AutoMirrored.Filled.Backspace,
                        contentDescription = "Delete digit",
                        tint = if (!isDimmed) auraColors.textSecondary else auraColors.textMuted,
                        modifier = Modifier.size(if (compact) 20.dp else 22.dp)
                    )
                }
            }
        }
    }
}
