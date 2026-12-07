package com.aurastream.app.ui.screens

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.os.SystemClock
import android.util.Log
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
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
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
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
import androidx.credentials.ClearCredentialStateRequest
import androidx.credentials.CredentialManager
import androidx.credentials.CustomCredential
import androidx.credentials.GetCredentialRequest
import androidx.credentials.exceptions.GetCredentialCancellationException
import androidx.credentials.exceptions.GetCredentialException
import androidx.credentials.exceptions.GetCredentialProviderConfigurationException
import androidx.credentials.exceptions.GetCredentialUnsupportedException
import androidx.credentials.exceptions.NoCredentialException
import com.aurastream.app.R
import com.aurastream.app.data.LocalAccountStore
import com.aurastream.app.data.LocalSession
import com.aurastream.app.ui.theme.LocalAuraColors
import com.google.android.gms.common.ConnectionResult
import com.google.android.gms.common.GoogleApiAvailability
import com.google.android.gms.common.api.ApiException
import com.google.android.libraries.identity.googleid.GetGoogleIdOption
import com.google.android.libraries.identity.googleid.GetSignInWithGoogleOption
import com.google.android.libraries.identity.googleid.GoogleIdTokenCredential
import com.google.firebase.Firebase
import com.google.firebase.auth.FirebaseAuthException
import com.google.firebase.auth.GoogleAuthProvider
import com.google.firebase.auth.auth
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.tasks.await
import kotlinx.coroutines.withContext

private tailrec fun Context.findActivityOrNull(): Activity? = when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext.findActivityOrNull()
    else -> null
}

suspend fun signOutFromFirebase(
    context: Context,
    beforeSignOut: suspend () -> Unit = {}
) {
    withContext(NonCancellable) {
        try {
            beforeSignOut()
        } catch (e: Exception) {
            Log.w("Auth", "Pre-sign-out teardown failed: ${e.message}")
        }
        try {
            val uiCtx = context.findActivityOrNull() ?: context
            CredentialManager.create(uiCtx).clearCredentialState(ClearCredentialStateRequest())
        } catch (e: Exception) {
            Log.w("Auth", "Credential clear failed: ${e.message}")
        }
        runCatching { Firebase.auth.signOut() }
    }
}

internal data class VerifiedGoogleCredentialInfo(
    val idToken: String,
    val email: String,
    val displayName: String,
    val googleSub: String
)

internal fun parseGoogleJwtClaims(idToken: String): Triple<String, String, String> {
    if (idToken.isBlank()) return Triple("", "", "")
    return runCatching {
        val parts = idToken.split('.')
        if (parts.size < 2) return@runCatching Triple("", "", "")
        val payloadBytes = android.util.Base64.decode(
            parts[1],
            android.util.Base64.URL_SAFE or android.util.Base64.NO_WRAP or android.util.Base64.NO_PADDING
        )
        val obj = org.json.JSONObject(String(payloadBytes, Charsets.UTF_8))
        val email = obj.optString("email", "").trim()
        val name = obj.optString("name", "").trim()
            .ifBlank { obj.optString("given_name", "").trim() }
        val sub = obj.optString("sub", "").trim()
        Triple(email, name, sub)
    }.getOrDefault(Triple("", "", ""))
}

private fun extractVerifiedGoogleCredential(cred: GoogleIdTokenCredential): VerifiedGoogleCredentialInfo {
    val token = cred.idToken
    val (jwtEmail, jwtName, jwtSub) = parseGoogleJwtClaims(token)
    val rawId = runCatching { cred.id.trim() }.getOrDefault("")
    val resolvedEmail = when {
        rawId.contains("@") -> rawId
        jwtEmail.contains("@") -> jwtEmail
        else -> rawId.ifBlank { jwtEmail }
    }
    val rawDisplayName = runCatching { cred.displayName?.trim().orEmpty() }.getOrDefault("")
    val resolvedName = rawDisplayName
        .ifBlank { jwtName }
        .ifBlank { resolvedEmail.substringBefore("@") }
        .ifBlank { "Google Account" }
    val resolvedSub = jwtSub.ifBlank { resolvedEmail }.ifBlank { "google_user" }
    return VerifiedGoogleCredentialInfo(
        idToken = token,
        email = resolvedEmail,
        displayName = resolvedName,
        googleSub = resolvedSub
    )
}

internal fun shouldCompleteWithLocalGoogleFallback(t: Throwable): Boolean {
    if (t is FirebaseAuthException && t.errorCode == "ERROR_USER_DISABLED") {
        return false
    }
    val msg = t.message.orEmpty().lowercase()
    return "api key not valid" in msg ||
        "api_key_invalid" in msg ||
        "invalid api key" in msg ||
        "bad api key" in msg ||
        "please pass a valid api key" in msg ||
        "an internal error has occurred" in msg ||
        "configuration_not_found" in msg ||
        "project not found" in msg ||
        "not configured" in msg ||
        "operation_not_allowed" in msg ||
        "sign_in_provider" in msg ||
        "blocked" in msg ||
        t is com.google.firebase.FirebaseException ||
        t is IllegalStateException
}

private suspend fun exchangeGoogleIdToken(idToken: String) {
    val auth = runCatching { Firebase.auth }.getOrNull()
        ?: throw IllegalStateException("Google Cloud authentication is not configured on this build.")
    val credential = GoogleAuthProvider.getCredential(idToken, null)
    auth.signInWithCredential(credential).await()
}

internal fun formatFirebaseOrGoogleSignInError(t: Throwable): String {
    val msg = t.message.orEmpty()
    val lower = msg.lowercase()
    return when {
        "api key not valid" in lower ||
            "api_key_invalid" in lower ||
            "invalid api" in lower ||
            "api key" in lower ||
            "please pass a valid api key" in lower ||
            "key expired" in lower ||
            "an internal error has occurred" in lower ||
            "configuration_not_found" in lower ->
            "Cloud account sync is temporarily offline. Please sign in with Email or continue as Guest below."
        t is FirebaseAuthException -> when (t.errorCode) {
            "ERROR_NETWORK_REQUEST_FAILED" ->
                "Network error while signing in with Google. Check your internet connection and retry."
            "ERROR_USER_DISABLED" ->
                "This Google account has been disabled in Firebase Authentication."
            "ERROR_INVALID_CREDENTIAL", "ERROR_INVALID_CUSTOM_TOKEN" ->
                "Google Sign-In token could not be verified by Firebase. Please try again."
            "ERROR_OPERATION_NOT_ALLOWED" ->
                "Google Sign-In is not enabled in Firebase Authentication yet."
            else -> t.localizedMessage ?: "Firebase Google Sign-In failed (${t.errorCode})."
        }
        t is ApiException -> when (t.statusCode) {
            10 -> "Google Sign-In configuration mismatch on this device (SHA-1 / package check). Use Email Sign-In or Guest Mode below."
            7 -> "Network error communicating with Google Play Services. Check your connection and retry."
            16, 17, 12501 -> "Google Sign-In could not complete on this device. Please try again or use Email Sign-In."
            else -> t.localizedMessage ?: "Google Play Services Sign-In failed (code ${t.statusCode})."
        }
        "network" in lower || "timeout" in lower || "unable to resolve host" in lower ->
            "Network error while contacting Google Sign-In. Check your connection and retry."
        "cannot find a matching credential" in lower || "no credentials available" in lower ->
            "No Google account found on this device. Add a Google account in Android Settings or sign in with Email below."
        "developer_error" in lower || "10:" in lower || "sha-1" in lower ->
            "Google Sign-In OAuth verification failed for this APK build. Use Email Sign-In or Guest Mode below."
        else -> t.localizedMessage?.takeIf { it.isNotBlank() }
            ?: "Google Sign-In unavailable on this device. You can continue with Email or Guest mode below."
    }
}

private fun resolveWebClientId(context: Context): String {
    return runCatching {
        val resId = context.resources.getIdentifier("default_web_client_id", "string", context.packageName)
        if (resId != 0) context.getString(resId).trim() else ""
    }.getOrDefault("")
}

fun isGoogleCloudAuthAvailable(context: Context): Boolean {
    return runCatching {
        com.google.firebase.FirebaseApp.getApps(context).isNotEmpty() &&
            resolveWebClientId(context).isNotBlank()
    }.getOrDefault(false)
}

private val googleCredentialMutex = Mutex()

private suspend fun attemptAutoSignIn(
    context: Context,
    onLocalSessionStarted: (LocalSession) -> Unit = {}
): String? {
    if (!isGoogleCloudAuthAvailable(context)) return null
    val webClientId = resolveWebClientId(context)
    if (webClientId.isBlank()) return null
    val uiContext: Context = context.findActivityOrNull() ?: context
    val playStatus = runCatching {
        GoogleApiAvailability.getInstance().isGooglePlayServicesAvailable(uiContext)
    }.getOrDefault(ConnectionResult.SUCCESS)
    if (playStatus == ConnectionResult.SERVICE_MISSING ||
        playStatus == ConnectionResult.SERVICE_DISABLED ||
        playStatus == ConnectionResult.SERVICE_INVALID
    ) {
        return null
    }
    return googleCredentialMutex.withLock {
        val credentialManager = CredentialManager.create(uiContext)
        val googleIdOption = GetGoogleIdOption.Builder()
            .setServerClientId(webClientId)
            .setFilterByAuthorizedAccounts(true)
            .setAutoSelectEnabled(true)
            .build()
        val request = GetCredentialRequest.Builder()
            .addCredentialOption(googleIdOption)
            .build()
        try {
            val result = credentialManager.getCredential(context = uiContext, request = request)
            val cred = result.credential
            if (cred is CustomCredential && cred.type == GoogleIdTokenCredential.TYPE_GOOGLE_ID_TOKEN_CREDENTIAL) {
                val googleCred = GoogleIdTokenCredential.createFrom(cred.data)
                val verified = extractVerifiedGoogleCredential(googleCred)
                try {
                    exchangeGoogleIdToken(verified.idToken)
                } catch (ce: CancellationException) {
                    throw ce
                } catch (exchangeErr: Throwable) {
                    if (shouldCompleteWithLocalGoogleFallback(exchangeErr)) {
                        com.aurastream.app.data.AuraGeminiKeyManager.markFirebaseAppCheckFailed()
                        val session = LocalAccountStore(context).startGoogleFallbackSession(
                            email = verified.email,
                            displayName = verified.displayName,
                            googleUid = verified.googleSub
                        )
                        withContext(Dispatchers.Main) {
                            onLocalSessionStarted(session)
                        }
                    } else {
                        throw exchangeErr
                    }
                }
                null
            } else {
                null
            }
        } catch (e: NoCredentialException) {
            null
        } catch (e: GetCredentialCancellationException) {
            Log.w("Auth", "Auto sign-in cancelled by user")
            null
        } catch (e: CancellationException) {
            throw e
        } catch (t: Throwable) {
            Log.w("Auth", "Auto sign-in skipped: ${t.message}")
            null
        }
    }
}

internal suspend fun performInteractiveGoogleSignIn(
    context: Context,
    onLocalSessionStarted: (LocalSession) -> Unit = {}
): String? {
    if (!isGoogleCloudAuthAvailable(context)) {
        return "Google Cloud Sign-In is not configured on this build. Please use Email Sign-In or Guest Mode."
    }
    val webClientId = resolveWebClientId(context)
    if (webClientId.isBlank()) {
        return "Google Sign-In is not configured on this build. Please use Email Sign-In or Guest Mode below."
    }
    val uiContext: Context = context.findActivityOrNull() ?: context
    val playStatus = runCatching {
        GoogleApiAvailability.getInstance().isGooglePlayServicesAvailable(uiContext)
    }.getOrDefault(ConnectionResult.SUCCESS)
    if (playStatus == ConnectionResult.SERVICE_MISSING ||
        playStatus == ConnectionResult.SERVICE_DISABLED ||
        playStatus == ConnectionResult.SERVICE_INVALID
    ) {
        return "Google Play Services is unavailable or disabled on this device. Please use Email Sign-In or Guest Mode below."
    }
    return googleCredentialMutex.withLock {
        val credentialManager = CredentialManager.create(uiContext)

        suspend fun runCredentialFlow(request: GetCredentialRequest): VerifiedGoogleCredentialInfo? {
            val result = credentialManager.getCredential(context = uiContext, request = request)
            val cred = result.credential
            return if (cred is CustomCredential && cred.type == GoogleIdTokenCredential.TYPE_GOOGLE_ID_TOKEN_CREDENTIAL) {
                extractVerifiedGoogleCredential(GoogleIdTokenCredential.createFrom(cred.data))
            } else {
                null
            }
        }

        val primaryRequest = GetCredentialRequest.Builder()
            .addCredentialOption(GetSignInWithGoogleOption.Builder(webClientId).build())
            .build()
        val fallbackRequest = GetCredentialRequest.Builder()
            .addCredentialOption(
                GetGoogleIdOption.Builder()
                    .setServerClientId(webClientId)
                    .setFilterByAuthorizedAccounts(false)
                    .setAutoSelectEnabled(false)
                    .build()
            )
            .build()

        val primaryStartMs = SystemClock.elapsedRealtime()
        var primaryError: Throwable? = null
        val verifiedCredential: VerifiedGoogleCredentialInfo? = try {
            runCredentialFlow(primaryRequest)
        } catch (ce: CancellationException) {
            throw ce
        } catch (t: Throwable) {
            primaryError = t
            val elapsedMs = SystemClock.elapsedRealtime() - primaryStartMs
            val shouldTryGoogleIdFallback = t is NoCredentialException ||
                t is GetCredentialProviderConfigurationException ||
                t is GetCredentialUnsupportedException ||
                (t is GetCredentialCancellationException && elapsedMs < 450L) ||
                t is GetCredentialException
            if (shouldTryGoogleIdFallback) {
                Log.w("Auth", "Primary GetSignInWithGoogleOption failed (${t.javaClass.simpleName}: ${t.message}), trying GetGoogleIdOption fallback")
                val fallbackStartMs = SystemClock.elapsedRealtime()
                try {
                    runCredentialFlow(fallbackRequest)
                } catch (ce2: CancellationException) {
                    throw ce2
                } catch (t2: Throwable) {
                    val fallbackElapsedMs = SystemClock.elapsedRealtime() - fallbackStartMs
                    if (t2 is GetCredentialCancellationException) {
                        return@withLock if (fallbackElapsedMs >= 450L) {
                            Log.w("Auth", "User cancelled Google Sign-In")
                            null
                        } else {
                            Log.w("Auth", "Google Sign-In aborted quickly (${fallbackElapsedMs}ms)", t2)
                            "Google Sign-In could not open the account chooser on this device. Check Google Play Services or Settings > Passwords & autofill, or use Email Sign-In below."
                        }
                    }
                    if (t2 is NoCredentialException) {
                        Log.w("Auth", "Fallback returned NoCredentialException (primary=${t.javaClass.simpleName}: ${t.message})", t2)
                        return@withLock if (t !is NoCredentialException && t !is GetCredentialCancellationException) {
                            formatFirebaseOrGoogleSignInError(t)
                        } else {
                            "No Google account found on this device. Add one in Android Settings > Accounts and ensure Google is enabled under Settings > Passwords & autofill, or use Email or Guest below."
                        }
                    }
                    if (t2 is GetCredentialProviderConfigurationException || t2 is GetCredentialUnsupportedException) {
                        Log.w("Auth", "Credential provider unavailable on device", t2)
                        return@withLock "Google Credential Provider is unavailable on this device. Enable Google in Settings > Passwords & autofill and update Google Play Services, or use Email Sign-In below."
                    }
                    Log.e("Auth", "Fallback Google Sign-In credential error", t2)
                    return@withLock formatFirebaseOrGoogleSignInError(t2)
                }
            } else if (t is GetCredentialCancellationException) {
                Log.w("Auth", "User cancelled Google Sign-In")
                return@withLock null
            } else {
                Log.e("Auth", "Primary Google Sign-In failed", t)
                return@withLock formatFirebaseOrGoogleSignInError(t)
            }
        }

        if (verifiedCredential == null || verifiedCredential.idToken.isBlank()) {
            return@withLock primaryError?.let { formatFirebaseOrGoogleSignInError(it) }
                ?: "Unexpected credential type returned by Google Sign-In."
        }

        try {
            exchangeGoogleIdToken(verifiedCredential.idToken)
            null
        } catch (ce: CancellationException) {
            throw ce
        } catch (t: Throwable) {
            if (shouldCompleteWithLocalGoogleFallback(t)) {
                Log.w("Auth", "Firebase token exchange unavailable (${t.message}); completing verified Google session locally.")
                com.aurastream.app.data.AuraGeminiKeyManager.markFirebaseAppCheckFailed()
                val session = LocalAccountStore(context).startGoogleFallbackSession(
                    email = verifiedCredential.email,
                    displayName = verifiedCredential.displayName,
                    googleUid = verifiedCredential.googleSub
                )
                withContext(Dispatchers.Main) {
                    onLocalSessionStarted(session)
                }
                null
            } else {
                Log.e("Auth", "Firebase Google Sign-In token exchange failed", t)
                formatFirebaseOrGoogleSignInError(t)
            }
        }
    }
}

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

    var isGoogleLoading by remember { mutableStateOf(false) }
    var isEmailLoading by remember { mutableStateOf(false) }
    var emailTab by remember { mutableStateOf(EmailAuthTab.SIGN_IN) }
    var displayName by remember { mutableStateOf("") }
    var email by remember { mutableStateOf("") }
    var password by remember { mutableStateOf("") }
    var passwordVisible by remember { mutableStateOf(false) }
    var errorMessage by remember { mutableStateOf<String?>(null) }
    var infoMessage by remember { mutableStateOf<String?>(null) }
    var savedAccounts by remember { mutableStateOf(accountStore.listSavedEmailAccounts()) }
    val googleAuthAvailable = remember(context) { isGoogleCloudAuthAvailable(context) }
    var autoSignInJob by remember { mutableStateOf<Job?>(null) }

    LaunchedEffect(googleAuthAvailable) {
        if (googleAuthAvailable) {
            autoSignInJob?.cancel()
            autoSignInJob = launch {
                attemptAutoSignIn(context, onLocalSessionStarted)
            }
        }
    }

    fun submitEmailAuth() {
        if (isEmailLoading || isGoogleLoading) return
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
            listOf(Color(0xFFF0F5FF), Color(0xFFF8FAFC), Color(0xFFFFFFFF))
        }
    )
    val cardBg = if (auraColors.isDark) auraColors.surface1 else Color.White
    val cardBorder = if (auraColors.isDark) auraColors.borderSubtle else Color(0xFFDCE3EE)
    val fieldBorderUnfocused = if (auraColors.isDark) Color(0xFF334155) else Color(0xFFCBD5E1)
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
                // Clean Official Brand Header
                Surface(
                    shape = RoundedCornerShape(18.dp),
                    color = Color(0xFF000931),
                    shadowElevation = if (auraColors.isDark) 4.dp else 10.dp,
                    modifier = Modifier.size(64.dp)
                ) {
                    Image(
                        painter = painterResource(id = R.drawable.aura_logo),
                        contentDescription = "AuraStream Official Logo",
                        modifier = Modifier
                            .fillMaxSize()
                            .clip(RoundedCornerShape(18.dp))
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
                    text = "Stream short dramas and keep your watchlist synced.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = auraColors.textSecondary,
                    textAlign = TextAlign.Center
                )

                Spacer(modifier = Modifier.height(20.dp))

                // Unified Clean Sign-In Card
                Surface(
                    shape = RoundedCornerShape(24.dp),
                    color = cardBg,
                    shadowElevation = if (auraColors.isDark) 0.dp else 6.dp,
                    border = BorderStroke(1.dp, cardBorder),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(20.dp),
                        verticalArrangement = Arrangement.spacedBy(14.dp)
                    ) {
                        if (googleAuthAvailable) {
                            // Official-style Google Sign-In Button
                            OutlinedButton(
                                onClick = {
                                    if (!isGoogleLoading && !isEmailLoading) {
                                        val prevAutoJob = autoSignInJob
                                        autoSignInJob = null
                                        isGoogleLoading = true
                                        errorMessage = null
                                        infoMessage = null
                                        scope.launch {
                                            prevAutoJob?.cancelAndJoin()
                                            val err = performInteractiveGoogleSignIn(context, onLocalSessionStarted)
                                            errorMessage = err
                                            isGoogleLoading = false
                                        }
                                    }
                                },
                                enabled = !isGoogleLoading && !isEmailLoading,
                                shape = RoundedCornerShape(14.dp),
                                border = BorderStroke(
                                    1.1.dp,
                                    if (auraColors.isDark) Color.White.copy(alpha = 0.22f) else Color(0xFFCBD5E1)
                                ),
                                colors = ButtonDefaults.outlinedButtonColors(
                                    containerColor = if (auraColors.isDark) Color.White else Color(0xFFFFFFFF),
                                    contentColor = Color(0xFF0F172A)
                                ),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(50.dp)
                                    .testTag("google_sign_in_button")
                            ) {
                                if (isGoogleLoading) {
                                    CircularProgressIndicator(
                                        color = auraColors.accent,
                                        strokeWidth = 2.4.dp,
                                        modifier = Modifier.size(18.dp)
                                    )
                                    Spacer(modifier = Modifier.width(10.dp))
                                    Text(
                                        text = "Signing in...",
                                        style = MaterialTheme.typography.titleSmall,
                                        fontWeight = FontWeight.Bold,
                                        color = Color(0xFF0F172A)
                                    )
                                } else {
                                    GoogleGMark(modifier = Modifier.size(20.dp))
                                    Spacer(modifier = Modifier.width(10.dp))
                                    Text(
                                        text = "Continue with Google",
                                        style = MaterialTheme.typography.titleSmall,
                                        fontWeight = FontWeight.Bold,
                                        color = Color(0xFF0F172A)
                                    )
                                }
                            }

                            // Clean Divider
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                HorizontalDivider(
                                    modifier = Modifier.weight(1f),
                                    color = if (auraColors.isDark) auraColors.borderSubtle else Color(0xFFE2E8F0)
                                )
                                Text(
                                    text = "or with email",
                                    style = MaterialTheme.typography.labelMedium,
                                    color = auraColors.textMuted,
                                    modifier = Modifier.padding(horizontal = 12.dp)
                                )
                                HorizontalDivider(
                                    modifier = Modifier.weight(1f),
                                    color = if (auraColors.isDark) auraColors.borderSubtle else Color(0xFFE2E8F0)
                                )
                            }
                        }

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
                                    items(savedAccounts, key = { it.email }) { acct ->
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
                            enabled = !isGoogleLoading && !isEmailLoading,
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
                                if (!isGoogleLoading && !isEmailLoading) {
                                    errorMessage = null
                                    infoMessage = null
                                    val guestSession = accountStore.startGuestSession()
                                    onLocalSessionStarted(guestSession)
                                }
                            },
                            enabled = !isGoogleLoading && !isEmailLoading,
                            shape = RoundedCornerShape(14.dp),
                            border = BorderStroke(1.dp, cardBorder),
                            colors = ButtonDefaults.outlinedButtonColors(
                                containerColor = if (auraColors.isDark) auraColors.surface2.copy(alpha = 0.4f) else Color(0xFFF8FAFC),
                                contentColor = auraColors.textSecondary
                            ),
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(48.dp)
                                .testTag("guest_sign_in_button")
                        ) {
                            Icon(
                                imageVector = Icons.Default.PersonOutline,
                                contentDescription = null,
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

@Composable
private fun GoogleGMark(modifier: Modifier = Modifier) {
    Canvas(modifier = modifier) {
        val stroke = size.minDimension * 0.21f
        val inset = stroke / 2f
        val arcSize = Size(size.width - stroke, size.height - stroke)
        val topLeft = Offset(inset, inset)

        // Red top-left arc
        drawArc(
            color = Color(0xFFEA4335),
            startAngle = -145f,
            sweepAngle = 100f,
            useCenter = false,
            topLeft = topLeft,
            size = arcSize,
            style = Stroke(width = stroke, cap = StrokeCap.Butt)
        )
        // Yellow bottom-left arc
        drawArc(
            color = Color(0xFFFBBC05),
            startAngle = 140f,
            sweepAngle = 78f,
            useCenter = false,
            topLeft = topLeft,
            size = arcSize,
            style = Stroke(width = stroke, cap = StrokeCap.Butt)
        )
        // Green bottom arc
        drawArc(
            color = Color(0xFF34A853),
            startAngle = 38f,
            sweepAngle = 104f,
            useCenter = false,
            topLeft = topLeft,
            size = arcSize,
            style = Stroke(width = stroke, cap = StrokeCap.Butt)
        )
        // Blue right-side arc
        drawArc(
            color = Color(0xFF4285F4),
            startAngle = -5f,
            sweepAngle = 48f,
            useCenter = false,
            topLeft = topLeft,
            size = arcSize,
            style = Stroke(width = stroke, cap = StrokeCap.Butt)
        )
        // Blue horizontal crossbar
        drawLine(
            color = Color(0xFF4285F4),
            start = Offset(size.width * 0.50f, size.height * 0.50f),
            end = Offset(size.width * 0.94f, size.height * 0.50f),
            strokeWidth = stroke,
            cap = StrokeCap.Butt
        )
    }
}
