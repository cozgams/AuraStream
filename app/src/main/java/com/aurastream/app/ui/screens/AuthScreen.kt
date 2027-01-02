package com.aurastream.app.ui.screens

import android.app.Activity
import android.content.Intent
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Email
import androidx.compose.material.icons.filled.Key
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.Person
import androidx.compose.material.icons.filled.PersonOutline
import androidx.compose.material.icons.filled.Visibility
import androidx.compose.material.icons.filled.VisibilityOff
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.fragment.app.FragmentActivity
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.aurastream.app.R
import com.aurastream.app.data.AppLockManager
import com.aurastream.app.data.AppUpdater
import com.aurastream.app.data.GoogleCredentialAuthHelper
import com.aurastream.app.data.GoogleInteractiveOutcome
import com.aurastream.app.data.LocalAccountStore
import com.aurastream.app.data.LocalSession
import com.aurastream.app.ui.theme.GoogleBrandColors
import com.aurastream.app.ui.theme.LocalAuraColors
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.Locale


private enum class EmailAuthTab(val label: String) {
    SIGN_IN("Sign In"),
    CREATE("Create Account"),
    RESET("Reset Password")
}

private data class PasswordStrengthInfo(
    val score: Int,
    val label: String,
    val fraction: Float
)

private fun evaluatePasswordStrength(raw: String): PasswordStrengthInfo {
    if (raw.isEmpty()) return PasswordStrengthInfo(0, "Minimum 8 characters", 0f)
    if (raw.length < LocalAccountStore.MIN_PASSWORD_LENGTH) {
        return PasswordStrengthInfo(
            score = 1,
            label = "Too short (${raw.length}/${LocalAccountStore.MIN_PASSWORD_LENGTH})",
            fraction = 0.25f
        )
    }
    var points = 1
    if (raw.length >= 12) points++
    if (raw.any { it.isUpperCase() } && raw.any { it.isLowerCase() }) points++
    if (raw.any { it.isDigit() } || raw.any { !it.isLetterOrDigit() }) points++
    return when {
        points >= 4 -> PasswordStrengthInfo(3, "Strong password", 1.0f)
        points >= 2 -> PasswordStrengthInfo(2, "Good password", 0.68f)
        else -> PasswordStrengthInfo(1, "Fair password · Add numbers or capitals", 0.45f)
    }
}

@Composable
fun AuthScreen(
    hasLegacyGuestData: Boolean = false,
    onLocalSessionStarted: (LocalSession) -> Unit = {}
) {
    val context = LocalContext.current
    val auraColors = LocalAuraColors.current
    val scope = rememberCoroutineScope()
    val focusManager = LocalFocusManager.current
    val accountStore = remember(context) { LocalAccountStore(context) }
    val lockManager = remember(context) { AppLockManager(context) }
    var phoneSecurity by remember(lockManager) { mutableStateOf(lockManager.sensePhoneSecurityStatus()) }
    val hostActivity = remember(context) { AppUpdater.findActivity(context) as? FragmentActivity }
    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner, lockManager) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                phoneSecurity = lockManager.sensePhoneSecurityStatus()
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    var isEmailLoading by remember { mutableStateOf(false) }
    var isGoogleLoading by remember { mutableStateOf(false) }
    var emailTab by remember { mutableStateOf(EmailAuthTab.SIGN_IN) }
    var displayName by remember { mutableStateOf("") }
    var email by remember { mutableStateOf("") }
    var password by remember { mutableStateOf("") }
    var passwordVisible by remember { mutableStateOf(false) }
    var errorMessage by remember { mutableStateOf<String?>(null) }
    var infoMessage by remember { mutableStateOf<String?>(null) }
    var savedAccounts by remember { mutableStateOf<List<LocalSession>>(emptyList()) }
    var pendingPasskeyEmail by remember { mutableStateOf<String?>(null) }
    var pendingResetLockVerify by remember { mutableStateOf(false) }
    var pendingResetAction by remember { mutableStateOf<(() -> Unit)?>(null) }
    var pendingRemoveAccount by remember { mutableStateOf<LocalSession?>(null) }
    val latestOnLocalSessionStarted by rememberUpdatedState(onLocalSessionStarted)

    fun triggerGoogleSignIn() {
        if (isEmailLoading || isGoogleLoading) return
        focusManager.clearFocus()
        errorMessage = null
        infoMessage = null
        isGoogleLoading = true
        scope.launch {
            try {
                when (val outcome = GoogleCredentialAuthHelper.launchInteractiveSignIn(context)) {
                    is GoogleInteractiveOutcome.Success -> {
                        val session = accountStore.signInGoogleAccount(
                            uid = outcome.identity.uid,
                            email = outcome.identity.email,
                            displayName = outcome.identity.displayName
                        )
                        latestOnLocalSessionStarted(session)
                    }
                    GoogleInteractiveOutcome.Cancelled -> Unit
                    is GoogleInteractiveOutcome.Error -> {
                        errorMessage = outcome.message
                    }
                }
            } finally {
                isGoogleLoading = false
            }
        }
    }

    val legacyPasskeyLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.StartActivityForResult()
    ) { result ->
        val wasResetVerify = pendingResetLockVerify
        val resetAction = pendingResetAction
        pendingResetLockVerify = false
        pendingResetAction = null
        if (wasResetVerify) {
            if (result.resultCode == Activity.RESULT_OK) {
                resetAction?.invoke()
            } else {
                errorMessage = "Phone lock confirmation was canceled."
            }
            return@rememberLauncherForActivityResult
        }
        val targetEmail = pendingPasskeyEmail
        pendingPasskeyEmail = null
        if (result.resultCode == Activity.RESULT_OK && !targetEmail.isNullOrBlank()) {
            isEmailLoading = true
            scope.launch {
                try {
                    val signResult = withContext(Dispatchers.IO) {
                        lockManager.verifyDevicePasskeyChallenge()
                        accountStore.signInWithPhonePasskeyForSavedAccount(targetEmail)
                    }
                    signResult.onSuccess { session ->
                        latestOnLocalSessionStarted(session)
                    }.onFailure { err ->
                        errorMessage = err.message ?: "Unable to verify phone passkey."
                    }
                } finally {
                    isEmailLoading = false
                }
            }
        } else if (result.resultCode != Activity.RESULT_OK) {
            errorMessage = "Phone lock confirmation was canceled."
        }
    }

    LaunchedEffect(accountStore) {
        savedAccounts = withContext(Dispatchers.IO) {
            accountStore.listSavedEmailAccounts()
        }
    }

    fun triggerPhonePasskeySignIn() {
        if (isEmailLoading || isGoogleLoading || pendingPasskeyEmail != null) return
        val targetAccount = savedAccounts.firstOrNull {
            it.email.equals(email.trim(), ignoreCase = true)
        } ?: savedAccounts.firstOrNull()
        val act = hostActivity
        if (targetAccount == null) {
            errorMessage = "Save or sign in to an email account once before using Phone Passkey."
            return
        }
        if (act == null) {
            errorMessage = "Phone passkey prompt unavailable on this screen."
            return
        }
        focusManager.clearFocus()
        errorMessage = null
        infoMessage = null
        pendingPasskeyEmail = targetAccount.email
        lockManager.launchPhonePasskeyPrompt(
            activity = act,
            title = "Sign in with Phone Passkey",
            subtitle = "Confirm phone lock or biometric for ${targetAccount.displayName}",
            allowAppPinFallback = false,
            onLegacyCredentialIntent = { credIntent: Intent ->
                runCatching { legacyPasskeyLauncher.launch(credIntent) }
                    .onFailure {
                        pendingPasskeyEmail = null
                        errorMessage = "Unable to open device lock confirmation."
                    }
            },
            onSuccess = {
                pendingPasskeyEmail = null
                isEmailLoading = true
                scope.launch {
                    try {
                        val signResult = withContext(Dispatchers.IO) {
                            accountStore.signInWithPhonePasskeyForSavedAccount(targetAccount.email)
                        }
                        signResult.onSuccess { session ->
                            latestOnLocalSessionStarted(session)
                        }.onFailure { err ->
                            errorMessage = err.message ?: "Unable to complete Phone Passkey sign-in."
                        }
                    } finally {
                        isEmailLoading = false
                    }
                }
            },
            onCanceled = {
                pendingPasskeyEmail = null
            },
            onError = { msg ->
                pendingPasskeyEmail = null
                errorMessage = msg
            }
        )
    }

    fun submitEmailAuth() {
        if (isEmailLoading || isGoogleLoading) return
        focusManager.clearFocus()
        errorMessage = null
        infoMessage = null
        val activeTab = emailTab
        val submittedDisplayName = displayName
        val submittedEmail = email
        val submittedPassword = password

        fun runSubmittedAuth() {
            isEmailLoading = true
            scope.launch {
                try {
                    val (result, updatedAccounts) = withContext(Dispatchers.Default) {
                        val authResult = when (activeTab) {
                            EmailAuthTab.SIGN_IN -> {
                                accountStore.signInEmailAccount(
                                    email = submittedEmail,
                                    password = submittedPassword
                                )
                            }
                            EmailAuthTab.CREATE -> {
                                accountStore.registerEmailAccount(
                                    displayName = submittedDisplayName,
                                    email = submittedEmail,
                                    password = submittedPassword
                                )
                            }
                            EmailAuthTab.RESET -> {
                                accountStore.resetPasswordWithDisplayName(
                                    email = submittedEmail,
                                    displayName = submittedDisplayName,
                                    newPassword = submittedPassword
                                )
                            }
                        }
                        authResult to accountStore.listSavedEmailAccounts()
                    }
                    savedAccounts = updatedAccounts
                    result.onSuccess { session ->
                        latestOnLocalSessionStarted(session)
                    }.onFailure { err ->
                        errorMessage = err.message ?: "Unable to complete sign-in."
                    }
                } finally {
                    isEmailLoading = false
                }
            }
        }

        val act = hostActivity
        if (activeTab == EmailAuthTab.RESET && phoneSecurity.isPhoneProtected && act != null) {
            lockManager.launchPhonePasskeyPrompt(
                activity = act,
                title = "Verify identity to reset password",
                subtitle = "Confirm phone lock or biometric before resetting local password",
                allowAppPinFallback = false,
                onLegacyCredentialIntent = { credIntent: Intent ->
                    pendingResetLockVerify = true
                    pendingResetAction = { runSubmittedAuth() }
                    runCatching { legacyPasskeyLauncher.launch(credIntent) }
                        .onFailure {
                            pendingResetLockVerify = false
                            pendingResetAction = null
                            errorMessage = "Unable to open device lock confirmation."
                        }
                },
                onSuccess = { runSubmittedAuth() },
                onCanceled = {},
                onError = { msg -> errorMessage = msg }
            )
            return
        }
        runSubmittedAuth()
    }

    val bgBrush = remember(auraColors.isDark, auraColors.topGlow, auraColors.background, auraColors.canvas) {
        Brush.verticalGradient(
            if (auraColors.isDark) {
                listOf(auraColors.topGlow, auraColors.background, auraColors.canvas)
            } else {
                listOf(Color(0xFFF3F7FE), Color(0xFFF8FAFC), Color(0xFFFFFFFF))
            }
        )
    }
    val cardBg = if (auraColors.isDark) auraColors.surface1 else Color.White
    val subtleDivider = if (auraColors.isDark) auraColors.borderSubtle else Color(0xFFE2E8F0)
    val fieldUnfocusedBg = if (auraColors.isDark) auraColors.surface2.copy(alpha = 0.72f) else Color(0xFFF4F6FA)
    val fieldFocusedBg = if (auraColors.isDark) auraColors.surface2 else Color.White
    val fieldBorderUnfocused = if (auraColors.isDark) Color.White.copy(alpha = 0.08f) else Color(0xFFE2E8F0)
    val textFieldColors = OutlinedTextFieldDefaults.colors(
        focusedBorderColor = GoogleBrandColors.ActionBlue,
        unfocusedBorderColor = fieldBorderUnfocused,
        focusedLabelColor = GoogleBrandColors.ActionBlue,
        unfocusedLabelColor = if (auraColors.isDark) auraColors.textMuted else Color(0xFF64748B),
        cursorColor = GoogleBrandColors.ActionBlue,
        focusedTextColor = auraColors.textPrimary,
        unfocusedTextColor = auraColors.textPrimary,
        focusedContainerColor = fieldFocusedBg,
        unfocusedContainerColor = fieldUnfocusedBg
    )

    val strength = remember(password) { evaluatePasswordStrength(password) }
    val strengthColor = when (strength.score) {
        3 -> auraColors.success
        2 -> auraColors.accent
        1 -> auraColors.warning
        else -> auraColors.textMuted
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(bgBrush)
            .statusBarsPadding()
            .displayCutoutPadding()
            .navigationBarsPadding()
            .imePadding()
            .testTag("auth_screen_root"),
        contentAlignment = Alignment.Center
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 22.dp, vertical = 20.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.SpaceBetween
        ) {
            Spacer(modifier = Modifier.height(4.dp))

            Column(
                modifier = Modifier
                    .widthIn(max = 400.dp)
                    .fillMaxWidth(),
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                // 1. Clean Open-Canvas Brand Hero
                Box(
                    contentAlignment = Alignment.Center,
                    modifier = Modifier.size(76.dp)
                ) {
                    Box(
                        modifier = Modifier
                            .size(76.dp)
                            .clip(CircleShape)
                            .background(
                                Brush.radialGradient(
                                    listOf(
                                        GoogleBrandColors.Blue.copy(alpha = if (auraColors.isDark) 0.24f else 0.14f),
                                        Color.Transparent
                                    )
                                )
                            )
                    )
                    Image(
                        painter = painterResource(id = R.drawable.aura_logo),
                        contentDescription = "AuraStream Official Logo",
                        modifier = Modifier
                            .size(58.dp)
                            .clip(RoundedCornerShape(16.dp))
                    )
                }

                Spacer(modifier = Modifier.height(10.dp))

                Text(
                    text = "Welcome to AuraStream",
                    style = MaterialTheme.typography.headlineSmall,
                    fontWeight = FontWeight.Bold,
                    letterSpacing = (-0.3).sp,
                    color = auraColors.textPrimary,
                    textAlign = TextAlign.Center
                )
                Spacer(modifier = Modifier.height(4.dp))
                Text(
                    text = "Short dramas synced across your devices",
                    style = MaterialTheme.typography.bodyMedium,
                    color = auraColors.textSecondary,
                    textAlign = TextAlign.Center
                )

                Spacer(modifier = Modifier.height(22.dp))

                // 2. Standalone Primary Google Identity Action (no outer wrapper card)
                val googleBtnBg = if (auraColors.isDark) GoogleBrandColors.ButtonDarkBg else GoogleBrandColors.ButtonLightBg
                val googleBtnBorder = if (auraColors.isDark) GoogleBrandColors.ButtonDarkBorder else GoogleBrandColors.ButtonLightBorder
                val googleBtnText = if (auraColors.isDark) GoogleBrandColors.ButtonDarkText else GoogleBrandColors.ButtonLightText
                Surface(
                    onClick = { triggerGoogleSignIn() },
                    enabled = !isEmailLoading && !isGoogleLoading,
                    shape = RoundedCornerShape(26.dp),
                    color = googleBtnBg,
                    border = BorderStroke(1.dp, googleBtnBorder),
                    shadowElevation = if (auraColors.isDark) 0.dp else 2.dp,
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(52.dp)
                        .testTag("google_sign_in_button")
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(horizontal = 20.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.Center
                    ) {
                        if (isGoogleLoading) {
                            CircularProgressIndicator(
                                color = GoogleBrandColors.Blue,
                                strokeWidth = 2.dp,
                                modifier = Modifier.size(18.dp)
                            )
                            Spacer(modifier = Modifier.width(10.dp))
                            Text(
                                text = "Connecting Google...",
                                style = MaterialTheme.typography.titleSmall,
                                fontWeight = FontWeight.SemiBold,
                                color = googleBtnText
                            )
                        } else {
                            Image(
                                painter = painterResource(id = R.drawable.ic_google_g),
                                contentDescription = null,
                                modifier = Modifier.size(20.dp)
                            )
                            Spacer(modifier = Modifier.width(12.dp))
                            Text(
                                text = "Continue with Google",
                                style = MaterialTheme.typography.titleSmall,
                                fontWeight = FontWeight.SemiBold,
                                color = googleBtnText
                            )
                        }
                    }
                }

                Spacer(modifier = Modifier.height(8.dp))

                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.Center
                ) {
                    Icon(
                        imageVector = Icons.Default.CheckCircle,
                        contentDescription = null,
                        tint = GoogleBrandColors.Green,
                        modifier = Modifier.size(13.dp)
                    )
                    Spacer(modifier = Modifier.width(5.dp))
                    Text(
                        text = "Auto-backs up API keys & CC settings",
                        style = MaterialTheme.typography.labelSmall,
                        color = auraColors.textSecondary
                    )
                }

                Spacer(modifier = Modifier.height(18.dp))

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    HorizontalDivider(modifier = Modifier.weight(1f), color = subtleDivider)
                    Text(
                        text = "or with email",
                        style = MaterialTheme.typography.labelSmall,
                        color = auraColors.textMuted
                    )
                    HorizontalDivider(modifier = Modifier.weight(1f), color = subtleDivider)
                }

                Spacer(modifier = Modifier.height(14.dp))

                // 3. Dedicated Airy Email Form Surface
                Surface(
                    shape = RoundedCornerShape(20.dp),
                    color = cardBg,
                    shadowElevation = if (auraColors.isDark) 0.dp else 3.dp,
                    border = BorderStroke(0.8.dp, subtleDivider),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp, vertical = 14.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        // Saved Accounts Quick-Switch Strip (shown only when saved accounts exist)
                        if (savedAccounts.isNotEmpty()) {
                            Column(
                                modifier = Modifier.fillMaxWidth(),
                                verticalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                Text(
                                    text = "Saved Accounts",
                                    style = MaterialTheme.typography.labelMedium,
                                    fontWeight = FontWeight.SemiBold,
                                    color = auraColors.textSecondary
                                )
                                LazyRow(
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                    modifier = Modifier.fillMaxWidth()
                                ) {
                                    items(savedAccounts.distinctBy { it.email.lowercase(Locale.ROOT) }, key = { it.email.lowercase(Locale.ROOT) }) { acct ->
                                        val isSelectedEmail = email.trim().equals(acct.email, ignoreCase = true)
                                        Row(
                                            modifier = Modifier
                                                .heightIn(min = 48.dp)
                                                .clip(RoundedCornerShape(12.dp))
                                                .background(
                                                    if (isSelectedEmail) auraColors.accentSoft else fieldUnfocusedBg
                                                )
                                                .border(
                                                    0.8.dp,
                                                    if (isSelectedEmail) GoogleBrandColors.ActionBlue else subtleDivider,
                                                    RoundedCornerShape(12.dp)
                                                )
                                                .clickable {
                                                    val wasReset = emailTab == EmailAuthTab.RESET
                                                    emailTab = EmailAuthTab.SIGN_IN
                                                    email = acct.email
                                                    if (!wasReset) {
                                                        displayName = ""
                                                    }
                                                    errorMessage = null
                                                    infoMessage = "Selected ${acct.displayName} · Enter password to continue."
                                                }
                                                .padding(start = 10.dp, end = 4.dp, top = 4.dp, bottom = 4.dp)
                                                .testTag("saved_email_chip_${acct.email}"),
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.spacedBy(7.dp)
                                        ) {
                                            Box(
                                                modifier = Modifier
                                                    .size(24.dp)
                                                    .clip(CircleShape)
                                                    .background(GoogleBrandColors.ActionBlue),
                                                contentAlignment = Alignment.Center
                                            ) {
                                                Text(
                                                    text = acct.displayName.take(1).uppercase(Locale.ROOT),
                                                    style = MaterialTheme.typography.labelSmall,
                                                    fontWeight = FontWeight.ExtraBold,
                                                    color = Color.White
                                                )
                                            }
                                            Column(modifier = Modifier.widthIn(max = 150.dp)) {
                                                Text(
                                                    text = acct.displayName,
                                                    style = MaterialTheme.typography.labelMedium,
                                                    fontWeight = FontWeight.Bold,
                                                    color = auraColors.textPrimary,
                                                    maxLines = 1,
                                                    overflow = TextOverflow.Ellipsis
                                                )
                                                Text(
                                                    text = acct.email,
                                                    style = MaterialTheme.typography.labelSmall,
                                                    color = auraColors.textMuted,
                                                    maxLines = 1,
                                                    overflow = TextOverflow.Ellipsis
                                                )
                                            }
                                            IconButton(
                                                onClick = { pendingRemoveAccount = acct },
                                                modifier = Modifier.size(48.dp)
                                            ) {
                                                Icon(
                                                    imageVector = Icons.Default.Close,
                                                    contentDescription = "Remove saved account",
                                                    tint = auraColors.textMuted,
                                                    modifier = Modifier.size(16.dp)
                                                )
                                            }
                                        }
                                    }
                                }
                            }
                        }

                        // Clean Underlined Tab Switcher (eliminates extra nested card box)
                        Column(modifier = Modifier.fillMaxWidth()) {
                            Row(modifier = Modifier.fillMaxWidth()) {
                                listOf(EmailAuthTab.SIGN_IN, EmailAuthTab.CREATE).forEach { tab ->
                                    val selected = emailTab == tab || (tab == EmailAuthTab.SIGN_IN && emailTab == EmailAuthTab.RESET)
                                    Column(
                                        modifier = Modifier
                                            .weight(1f)
                                            .heightIn(min = 48.dp)
                                            .clip(RoundedCornerShape(10.dp))
                                            .clickable {
                                                emailTab = tab
                                                errorMessage = null
                                                infoMessage = null
                                            }
                                            .testTag(if (tab == EmailAuthTab.SIGN_IN) "email_tab_sign_in" else "email_tab_create"),
                                        horizontalAlignment = Alignment.CenterHorizontally,
                                        verticalArrangement = Arrangement.SpaceBetween
                                    ) {
                                        Box(
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .padding(vertical = 12.dp),
                                            contentAlignment = Alignment.Center
                                        ) {
                                            Text(
                                                text = tab.label,
                                                style = MaterialTheme.typography.labelLarge,
                                                fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                                                color = if (selected) GoogleBrandColors.ActionBlue else auraColors.textMuted
                                            )
                                        }
                                        Box(
                                            modifier = Modifier
                                                .fillMaxWidth(if (selected) 0.72f else 1f)
                                                .height(if (selected) 2.5.dp else 1.dp)
                                                .clip(RoundedCornerShape(50))
                                                .background(if (selected) GoogleBrandColors.ActionBlue else subtleDivider)
                                        )
                                    }
                                }
                            }
                        }

                        if (emailTab == EmailAuthTab.RESET) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(12.dp))
                                    .background(auraColors.accentSoft)
                                    .padding(horizontal = 12.dp, vertical = 6.dp),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                                    modifier = Modifier.weight(1f)
                                ) {
                                    Icon(
                                        imageVector = Icons.Default.Key,
                                        contentDescription = null,
                                        tint = GoogleBrandColors.ActionBlue,
                                        modifier = Modifier.size(16.dp)
                                    )
                                    Text(
                                        text = "Confirm your name to reset password",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = auraColors.textPrimary
                                    )
                                }
                                Box(
                                    modifier = Modifier
                                        .minimumInteractiveComponentSize()
                                        .clip(RoundedCornerShape(8.dp))
                                        .clickable {
                                            emailTab = EmailAuthTab.SIGN_IN
                                            errorMessage = null
                                            infoMessage = null
                                        }
                                        .padding(horizontal = 10.dp, vertical = 8.dp),
                                    contentAlignment = Alignment.Center
                                ) {
                                    Text(
                                        text = "Back",
                                        style = MaterialTheme.typography.labelMedium,
                                        fontWeight = FontWeight.Bold,
                                        color = GoogleBrandColors.ActionBlue
                                    )
                                }
                            }
                        }

                        AnimatedVisibility(visible = emailTab == EmailAuthTab.CREATE || emailTab == EmailAuthTab.RESET) {
                            OutlinedTextField(
                                value = displayName,
                                onValueChange = {
                                    displayName = it.take(60)
                                    errorMessage = null
                                },
                                label = {
                                    Text(
                                        if (emailTab == EmailAuthTab.RESET) "Registered Name"
                                        else "Display Name"
                                    )
                                },
                                leadingIcon = {
                                    Icon(
                                        imageVector = Icons.Default.Person,
                                        contentDescription = null,
                                        tint = auraColors.textMuted
                                    )
                                },
                                singleLine = true,
                                shape = RoundedCornerShape(14.dp),
                                colors = textFieldColors,
                                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Next),
                                keyboardActions = KeyboardActions(
                                    onNext = { focusManager.moveFocus(FocusDirection.Down) }
                                ),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .testTag("email_auth_name_input")
                            )
                        }

                        OutlinedTextField(
                            value = email,
                            onValueChange = {
                                email = it.take(200)
                                errorMessage = null
                            },
                            label = { Text(stringResource(R.string.label_email)) },
                            leadingIcon = {
                                Icon(
                                    imageVector = Icons.Default.Email,
                                    contentDescription = null,
                                    tint = auraColors.textMuted
                                )
                            },
                            singleLine = true,
                            shape = RoundedCornerShape(14.dp),
                            colors = textFieldColors,
                            keyboardOptions = KeyboardOptions(
                                keyboardType = KeyboardType.Email,
                                imeAction = ImeAction.Next
                            ),
                            keyboardActions = KeyboardActions(
                                onNext = { focusManager.moveFocus(FocusDirection.Down) }
                            ),
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("email_auth_email_input")
                        )

                        OutlinedTextField(
                            value = password,
                            onValueChange = {
                                password = it.take(128)
                                errorMessage = null
                            },
                            label = {
                                Text(
                                    when (emailTab) {
                                        EmailAuthTab.CREATE -> "Password (8+ chars)"
                                        EmailAuthTab.RESET -> "New Password (8+ chars)"
                                        EmailAuthTab.SIGN_IN -> "Password"
                                    }
                                )
                            },
                            leadingIcon = {
                                Icon(
                                    imageVector = Icons.Default.Lock,
                                    contentDescription = null,
                                    tint = auraColors.textMuted
                                )
                            },
                            trailingIcon = {
                                IconButton(
                                    onClick = { passwordVisible = !passwordVisible },
                                    modifier = Modifier.testTag("email_auth_toggle_password")
                                ) {
                                    Icon(
                                        imageVector = if (passwordVisible) Icons.Default.VisibilityOff else Icons.Default.Visibility,
                                        contentDescription = if (passwordVisible) "Hide password" else "Show password",
                                        tint = auraColors.textMuted
                                    )
                                }
                            },
                            visualTransformation = if (passwordVisible) {
                                VisualTransformation.None
                            } else {
                                PasswordVisualTransformation()
                            },
                            singleLine = true,
                            shape = RoundedCornerShape(14.dp),
                            colors = textFieldColors,
                            keyboardOptions = KeyboardOptions(
                                keyboardType = KeyboardType.Password,
                                imeAction = ImeAction.Done
                            ),
                            keyboardActions = KeyboardActions(onDone = { submitEmailAuth() }),
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("email_auth_password_input")
                        )

                        if (emailTab == EmailAuthTab.CREATE || emailTab == EmailAuthTab.RESET) {
                            Column(
                                modifier = Modifier.fillMaxWidth(),
                                verticalArrangement = Arrangement.spacedBy(4.dp)
                            ) {
                                LinearProgressIndicator(
                                    progress = { strength.fraction },
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .height(4.dp)
                                        .clip(RoundedCornerShape(50)),
                                    color = strengthColor,
                                    trackColor = auraColors.surface2
                                )
                                Text(
                                    text = strength.label,
                                    style = MaterialTheme.typography.labelSmall,
                                    fontWeight = FontWeight.SemiBold,
                                    color = strengthColor
                                )
                            }
                        } else {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.End,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Box(
                                    modifier = Modifier
                                        .minimumInteractiveComponentSize()
                                        .clip(RoundedCornerShape(8.dp))
                                        .clickable {
                                            emailTab = EmailAuthTab.RESET
                                            displayName = ""
                                            errorMessage = null
                                            infoMessage = null
                                        }
                                        .padding(horizontal = 8.dp, vertical = 8.dp)
                                        .testTag("email_forgot_password_button"),
                                    contentAlignment = Alignment.Center
                                ) {
                                    Text(
                                        text = "Forgot password?",
                                        style = MaterialTheme.typography.labelMedium,
                                        fontWeight = FontWeight.SemiBold,
                                        color = GoogleBrandColors.ActionBlue
                                    )
                                }
                            }
                        }

                        // Primary Email Submit CTA
                        Button(
                            onClick = { submitEmailAuth() },
                            enabled = !isEmailLoading && !isGoogleLoading,
                            shape = RoundedCornerShape(14.dp),
                            colors = ButtonDefaults.buttonColors(
                                containerColor = GoogleBrandColors.ActionBlue,
                                contentColor = Color.White
                            ),
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(50.dp)
                                .testTag("email_auth_submit_button")
                        ) {
                            if (isEmailLoading) {
                                CircularProgressIndicator(
                                    color = Color.White,
                                    strokeWidth = 2.2.dp,
                                    modifier = Modifier.size(17.dp)
                                )
                                Spacer(modifier = Modifier.width(8.dp))
                            }
                            Text(
                                text = when (emailTab) {
                                    EmailAuthTab.SIGN_IN -> "Sign In"
                                    EmailAuthTab.CREATE -> "Create Account"
                                    EmailAuthTab.RESET -> "Update Password"
                                },
                                style = MaterialTheme.typography.titleSmall,
                                fontWeight = FontWeight.Bold
                            )
                        }

                        val activeInfo = infoMessage
                        if (!activeInfo.isNullOrBlank() && errorMessage.isNullOrBlank()) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(12.dp))
                                    .background(auraColors.accentSoft)
                                    .padding(horizontal = 12.dp, vertical = 8.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                Icon(
                                    imageVector = Icons.Default.CheckCircle,
                                    contentDescription = null,
                                    tint = auraColors.accent,
                                    modifier = Modifier.size(16.dp)
                                )
                                Text(
                                    text = activeInfo,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = auraColors.textPrimary
                                )
                            }
                        }

                        val activeError = errorMessage
                        if (!activeError.isNullOrBlank()) {
                            Box(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(12.dp))
                                    .background(auraColors.danger.copy(alpha = 0.10f))
                                    .padding(horizontal = 12.dp, vertical = 9.dp)
                            ) {
                                Text(
                                    text = activeError,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = auraColors.danger,
                                    textAlign = TextAlign.Center,
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .testTag("auth_error_text")
                                )
                            }
                        }

                        if (savedAccounts.isNotEmpty() && phoneSecurity.isPhoneProtected && hostActivity != null) {
                            val passkeyAccount = savedAccounts.firstOrNull {
                                it.email.equals(email.trim(), ignoreCase = true)
                            } ?: savedAccounts.first()
                            OutlinedButton(
                                onClick = { triggerPhonePasskeySignIn() },
                                enabled = !isEmailLoading && !isGoogleLoading,
                                shape = RoundedCornerShape(14.dp),
                                border = BorderStroke(1.dp, GoogleBrandColors.ActionBlue.copy(alpha = 0.4f)),
                                colors = ButtonDefaults.outlinedButtonColors(
                                    containerColor = auraColors.accentSoft,
                                    contentColor = auraColors.textPrimary
                                ),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(48.dp)
                                    .testTag("passkey_sign_in_button")
                            ) {
                                Icon(
                                    imageVector = Icons.Default.Key,
                                    contentDescription = null,
                                    tint = GoogleBrandColors.ActionBlue,
                                    modifier = Modifier.size(18.dp)
                                )
                                Spacer(modifier = Modifier.width(8.dp))
                                Text(
                                    text = "Unlock ${passkeyAccount.displayName} with Passkey",
                                    style = MaterialTheme.typography.labelLarge,
                                    fontWeight = FontWeight.Bold,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                        }
                    }
                }

                Spacer(modifier = Modifier.height(10.dp))

                if (hasLegacyGuestData) {
                    Surface(
                        shape = RoundedCornerShape(14.dp),
                        color = auraColors.accentSoft,
                        border = BorderStroke(0.8.dp, auraColors.accent.copy(alpha = 0.35f)),
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("legacy_guest_migration_banner")
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Default.CheckCircle,
                                contentDescription = null,
                                tint = auraColors.accent,
                                modifier = Modifier.size(16.dp)
                            )
                            Text(
                                text = "Local watch history detected. Sign in with Google or Email to migrate it and receive your permanent Member ID.",
                                style = MaterialTheme.typography.bodySmall,
                                color = auraColors.textPrimary
                            )
                        }
                    }
                    Spacer(modifier = Modifier.height(8.dp))
                }
            }

            Spacer(modifier = Modifier.height(8.dp))

            Text(
                text = stringResource(R.string.brand_attribution),
                style = MaterialTheme.typography.labelSmall,
                color = auraColors.textMuted,
                textAlign = TextAlign.Center
            )
        }
    }

    val removeTarget = pendingRemoveAccount
    if (removeTarget != null) {
        AlertDialog(
            onDismissRequest = { pendingRemoveAccount = null },
            containerColor = auraColors.surface1,
            titleContentColor = auraColors.textPrimary,
            textContentColor = auraColors.textSecondary,
            title = {
                Text(
                    text = "Remove Saved Account?",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold
                )
            },
            text = {
                Text(
                    text = "Remove ${removeTarget.displayName} (${removeTarget.email}) from this device? You can create or sign in again anytime.",
                    style = MaterialTheme.typography.bodySmall
                )
            },
            confirmButton = {
                Button(
                    onClick = {
                        val targetEmail = removeTarget.email
                        pendingRemoveAccount = null
                        if (email.equals(targetEmail, ignoreCase = true)) {
                            email = ""
                            displayName = ""
                            password = ""
                        }
                        scope.launch {
                            savedAccounts = withContext(Dispatchers.IO) {
                                val removed = accountStore.removeSavedEmailAccount(targetEmail)
                                if (removed) {
                                    com.aurastream.app.data.AuraRepository.deleteAccountVault(
                                        context,
                                        LocalAccountStore.computeEmailAccountKey(targetEmail)
                                    )
                                }
                                accountStore.listSavedEmailAccounts()
                            }
                        }
                    },
                    colors = ButtonDefaults.buttonColors(
                        containerColor = auraColors.danger,
                        contentColor = Color.White
                    ),
                    modifier = Modifier.heightIn(min = 48.dp)
                ) {
                    Text(stringResource(R.string.action_remove), fontWeight = FontWeight.Bold)
                }
            },
            dismissButton = {
                TextButton(
                    onClick = { pendingRemoveAccount = null },
                    modifier = Modifier.heightIn(min = 48.dp)
                ) {
                    Text(stringResource(R.string.action_cancel), color = auraColors.textSecondary)
                }
            }
        )
    }
}
