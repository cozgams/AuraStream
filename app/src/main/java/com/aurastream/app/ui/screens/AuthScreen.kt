package com.aurastream.app.ui.screens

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
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.aurastream.app.R
import com.aurastream.app.data.LocalAccountStore
import com.aurastream.app.data.LocalSession
import com.aurastream.app.ui.theme.LocalAuraColors
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext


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
    onLocalSessionStarted: (LocalSession) -> Unit = {}
) {
    val context = LocalContext.current
    val auraColors = LocalAuraColors.current
    val scope = rememberCoroutineScope()
    val focusManager = LocalFocusManager.current
    val accountStore = remember(context) { LocalAccountStore(context) }

    var isEmailLoading by remember { mutableStateOf(false) }
    var emailTab by remember { mutableStateOf(EmailAuthTab.SIGN_IN) }
    var displayName by remember { mutableStateOf("") }
    var email by remember { mutableStateOf("") }
    var password by remember { mutableStateOf("") }
    var passwordVisible by remember { mutableStateOf(false) }
    var errorMessage by remember { mutableStateOf<String?>(null) }
    var infoMessage by remember { mutableStateOf<String?>(null) }
    var savedAccounts by remember { mutableStateOf(accountStore.listSavedEmailAccounts()) }

    fun submitEmailAuth() {
        if (isEmailLoading) return
        focusManager.clearFocus()
        errorMessage = null
        infoMessage = null
        isEmailLoading = true
        val activeTab = emailTab
        val submittedDisplayName = displayName
        val submittedEmail = email
        val submittedPassword = password
        scope.launch {
            try {
                val result = withContext(Dispatchers.Default) {
                    when (activeTab) {
                        EmailAuthTab.SIGN_IN -> {
                            val signInRes = accountStore.signInEmailAccount(
                                email = submittedEmail,
                                password = submittedPassword
                            )
                            val errMsg = signInRes.exceptionOrNull()?.message.orEmpty()
                            if (signInRes.isFailure &&
                                errMsg.contains("No local email account found", ignoreCase = true) &&
                                submittedPassword.length >= LocalAccountStore.MIN_PASSWORD_LENGTH
                            ) {
                                accountStore.registerEmailAccount(
                                    displayName = submittedDisplayName,
                                    email = submittedEmail,
                                    password = submittedPassword
                                )
                            } else {
                                signInRes
                            }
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
                }
                savedAccounts = accountStore.listSavedEmailAccounts()
                result.onSuccess { session ->
                    onLocalSessionStarted(session)
                }.onFailure { err ->
                    errorMessage = err.message ?: "Unable to complete sign-in."
                }
            } finally {
                isEmailLoading = false
            }
        }
    }

    val bgBrush = Brush.verticalGradient(
        if (auraColors.isDark) {
            listOf(auraColors.topGlow, auraColors.background, auraColors.canvas)
        } else {
            listOf(Color(0xFFEAF2FF), Color(0xFFF4F8FF), Color(0xFFFFFFFF))
        }
    )
    val cardBg = if (auraColors.isDark) auraColors.surface1 else Color.White
    val cardBorder = if (auraColors.isDark) auraColors.borderSubtle else Color(0xFFCBD5E1)
    val fieldBorderUnfocused = if (auraColors.isDark) Color(0xFF475569) else Color(0xFF94A3B8)
    val textFieldColors = OutlinedTextFieldDefaults.colors(
        focusedBorderColor = auraColors.accent,
        unfocusedBorderColor = fieldBorderUnfocused,
        focusedLabelColor = auraColors.accent,
        unfocusedLabelColor = if (auraColors.isDark) auraColors.textMuted else Color(0xFF475569),
        cursorColor = auraColors.accent,
        focusedTextColor = auraColors.textPrimary,
        unfocusedTextColor = auraColors.textPrimary,
        focusedContainerColor = if (auraColors.isDark) auraColors.surface2.copy(alpha = 0.65f) else Color.White,
        unfocusedContainerColor = if (auraColors.isDark) auraColors.surface2.copy(alpha = 0.4f) else Color(0xFFF1F5F9)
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
            .navigationBarsPadding()
            .imePadding()
            .testTag("auth_screen_root"),
        contentAlignment = Alignment.Center
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp, vertical = 20.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .widthIn(max = 420.dp),
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                // Official Brand Header with Cinema Badge
                Surface(
                    shape = RoundedCornerShape(20.dp),
                    color = if (auraColors.isDark) auraColors.surface2 else auraColors.surface1,
                    shadowElevation = if (auraColors.isDark) 6.dp else 10.dp,
                    border = BorderStroke(1.2.dp, auraColors.accent.copy(alpha = 0.35f)),
                    modifier = Modifier.size(68.dp)
                ) {
                    Image(
                        painter = painterResource(id = R.drawable.aura_logo),
                        contentDescription = "AuraStream Official Logo",
                        modifier = Modifier
                            .fillMaxSize()
                            .clip(RoundedCornerShape(20.dp))
                    )
                }

                Spacer(modifier = Modifier.height(14.dp))

                Text(
                    text = "Welcome to AuraStream",
                    style = MaterialTheme.typography.headlineMedium,
                    fontWeight = FontWeight.ExtraBold,
                    color = auraColors.textPrimary,
                    textAlign = TextAlign.Center
                )
                Spacer(modifier = Modifier.height(4.dp))
                Text(
                    text = "Stream short dramas anywhere.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = auraColors.textSecondary,
                    textAlign = TextAlign.Center
                )

                Spacer(modifier = Modifier.height(20.dp))

                // Unified Clean Sign-In Card
                Surface(
                    shape = RoundedCornerShape(24.dp),
                    color = cardBg,
                    shadowElevation = if (auraColors.isDark) 0.dp else 8.dp,
                    border = BorderStroke(1.dp, cardBorder),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(20.dp),
                        verticalArrangement = Arrangement.spacedBy(14.dp)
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
                                    items(savedAccounts.distinctBy { it.email.lowercase() }, key = { it.email.lowercase() }) { acct ->
                                        val isSelectedEmail = email.trim().equals(acct.email, ignoreCase = true)
                                        Row(
                                            modifier = Modifier
                                                .clip(RoundedCornerShape(12.dp))
                                                .background(
                                                    if (isSelectedEmail) auraColors.accentSoft else auraColors.surface2
                                                )
                                                .border(
                                                    1.dp,
                                                    if (isSelectedEmail) auraColors.accent else cardBorder,
                                                    RoundedCornerShape(12.dp)
                                                )
                                                .clickable {
                                                    emailTab = EmailAuthTab.SIGN_IN
                                                    email = acct.email
                                                    displayName = acct.displayName
                                                    errorMessage = null
                                                    infoMessage = "Selected ${acct.displayName} · Enter password to continue."
                                                }
                                                .padding(start = 10.dp, end = 6.dp, top = 6.dp, bottom = 6.dp)
                                                .testTag("saved_email_chip_${acct.email}"),
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.spacedBy(7.dp)
                                        ) {
                                            Box(
                                                modifier = Modifier
                                                    .size(24.dp)
                                                    .clip(CircleShape)
                                                    .background(auraColors.accent),
                                                contentAlignment = Alignment.Center
                                            ) {
                                                Text(
                                                    text = acct.displayName.take(1).uppercase(),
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
                                                onClick = {
                                                    accountStore.removeSavedEmailAccount(acct.email)
                                                    savedAccounts = accountStore.listSavedEmailAccounts()
                                                    if (email.equals(acct.email, ignoreCase = true)) {
                                                        email = ""
                                                        password = ""
                                                    }
                                                },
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

                        // Segmented Sign In / Create Account Switcher
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(12.dp))
                                .background(if (auraColors.isDark) auraColors.surface2 else Color(0xFFF1F5F9))
                                .padding(4.dp),
                            horizontalArrangement = Arrangement.spacedBy(4.dp)
                        ) {
                            listOf(EmailAuthTab.SIGN_IN, EmailAuthTab.CREATE).forEach { tab ->
                                val selected = emailTab == tab || (tab == EmailAuthTab.SIGN_IN && emailTab == EmailAuthTab.RESET)
                                Box(
                                    modifier = Modifier
                                        .weight(1f)
                                        .heightIn(min = 48.dp)
                                        .clip(RoundedCornerShape(9.dp))
                                        .background(
                                            if (selected) {
                                                if (auraColors.isDark) auraColors.surface3 else Color.White
                                            } else {
                                                Color.Transparent
                                            }
                                        )
                                        .then(
                                            if (selected && !auraColors.isDark) {
                                                Modifier.border(0.75.dp, Color(0xFFCBD5E1), RoundedCornerShape(9.dp))
                                            } else {
                                                Modifier
                                            }
                                        )
                                        .clickable {
                                            emailTab = tab
                                            errorMessage = null
                                            infoMessage = null
                                        }
                                        .padding(vertical = 8.dp)
                                        .testTag(if (tab == EmailAuthTab.SIGN_IN) "email_tab_sign_in" else "email_tab_create"),
                                    contentAlignment = Alignment.Center
                                ) {
                                    Text(
                                        text = tab.label,
                                        style = MaterialTheme.typography.labelLarge,
                                        fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                                        color = if (selected) auraColors.textPrimary else auraColors.textSecondary
                                    )
                                }
                            }
                        }

                        if (emailTab == EmailAuthTab.RESET) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(12.dp))
                                    .background(auraColors.accentSoft)
                                    .border(0.8.dp, auraColors.accent.copy(alpha = 0.28f), RoundedCornerShape(12.dp))
                                    .padding(horizontal = 12.dp, vertical = 8.dp),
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
                                        tint = auraColors.accent,
                                        modifier = Modifier.size(16.dp)
                                    )
                                    Text(
                                        text = "Confirm your display name to set a new password",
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
                                        .padding(horizontal = 12.dp, vertical = 10.dp),
                                    contentAlignment = Alignment.Center
                                ) {
                                    Text(
                                        text = "Back",
                                        style = MaterialTheme.typography.labelMedium,
                                        fontWeight = FontWeight.Bold,
                                        color = auraColors.accent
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
                                        else "Your Name"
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
                                shape = RoundedCornerShape(12.dp),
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
                            label = { Text("Email Address") },
                            leadingIcon = {
                                Icon(
                                    imageVector = Icons.Default.Email,
                                    contentDescription = null,
                                    tint = auraColors.textMuted
                                )
                            },
                            singleLine = true,
                            shape = RoundedCornerShape(12.dp),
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
                                        EmailAuthTab.CREATE -> "Password (min 8 chars)"
                                        EmailAuthTab.RESET -> "New Password (min 8 chars)"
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
                            shape = RoundedCornerShape(12.dp),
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
                        } else if (savedAccounts.isNotEmpty() || email.isNotBlank()) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.End
                            ) {
                                Box(
                                    modifier = Modifier
                                        .minimumInteractiveComponentSize()
                                        .clip(RoundedCornerShape(8.dp))
                                        .clickable {
                                            emailTab = EmailAuthTab.RESET
                                            errorMessage = null
                                            infoMessage = null
                                        }
                                        .padding(horizontal = 10.dp, vertical = 10.dp)
                                        .testTag("email_forgot_password_button"),
                                    contentAlignment = Alignment.Center
                                ) {
                                    Text(
                                        text = "Forgot password?",
                                        style = MaterialTheme.typography.labelMedium,
                                        fontWeight = FontWeight.SemiBold,
                                        color = auraColors.accent
                                    )
                                }
                            }
                        }

                        // Primary Email Submit CTA
                        Button(
                            onClick = { submitEmailAuth() },
                            enabled = !isEmailLoading,
                            shape = RoundedCornerShape(14.dp),
                            colors = ButtonDefaults.buttonColors(
                                containerColor = auraColors.accent,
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
                                    .border(0.75.dp, auraColors.accent.copy(alpha = 0.32f), RoundedCornerShape(12.dp))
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
                                    .border(0.8.dp, auraColors.danger.copy(alpha = 0.35f), RoundedCornerShape(12.dp))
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

                        // Quiet Guest Mode Entry
                        OutlinedButton(
                            onClick = {
                                if (!isEmailLoading) {
                                    errorMessage = null
                                    infoMessage = null
                                    val guestSession = accountStore.startGuestSession()
                                    onLocalSessionStarted(guestSession)
                                }
                            },
                            enabled = !isEmailLoading,
                            shape = RoundedCornerShape(14.dp),
                            border = BorderStroke(1.dp, cardBorder),
                            colors = ButtonDefaults.outlinedButtonColors(
                                containerColor = if (auraColors.isDark) auraColors.surface2.copy(alpha = 0.4f) else Color(0xFFF8FAFC),
                                contentColor = auraColors.textPrimary
                            ),
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(48.dp)
                                .testTag("guest_sign_in_button")
                        ) {
                            Icon(
                                imageVector = Icons.Default.PersonOutline,
                                contentDescription = null,
                                tint = auraColors.accent,
                                modifier = Modifier.size(18.dp)
                            )
                            Spacer(modifier = Modifier.width(8.dp))
                            Text(
                                text = "Continue as Guest",
                                style = MaterialTheme.typography.labelLarge,
                                fontWeight = FontWeight.SemiBold
                            )
                        }
                    }
                }

                Spacer(modifier = Modifier.height(16.dp))

                Text(
                    text = "This App Created by AAA. All rights reserved.",
                    style = MaterialTheme.typography.labelSmall,
                    color = auraColors.textMuted,
                    textAlign = TextAlign.Center
                )
            }
        }
    }
}
