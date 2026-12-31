package com.aurastream.app.data

import android.content.Context
import android.content.Intent
import android.util.Log
import com.google.firebase.FirebaseApp
import com.google.firebase.appcheck.FirebaseAppCheck
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.coroutines.resume

private const val TAG = "AppCheckInit"
private const val DEBUG_TOKEN_EXTRA = "FIREBASE_APPCHECK_DEBUG_TOKEN"

private val appCheckInstalled = AtomicBoolean(false)

@Volatile
private var lastAppCheckError: String? = null

/**
 * Configures Firebase App Check before any Compose UI, ViewModel, or Firebase AI Logic call.
 * Delegates provider installation to src/debug (DebugAppCheckProviderFactory) or
 * src/release (RecaptchaAppCheckProviderFactory) so debug App Check stays out of release APKs.
 * Idempotent across Activity recreations and safe to invoke from background services.
 * This App Created by AAA. All rights reserved.
 */
fun configureAppCheck(context: Context, intent: Intent?) {
    val appCtx = context.applicationContext ?: context
    val hasExplicitDebugToken = com.aurastream.app.BuildConfig.DEBUG &&
        !intent?.getStringExtra(DEBUG_TOKEN_EXTRA).isNullOrEmpty()
    if (appCheckInstalled.get() && !hasExplicitDebugToken) {
        return
    }
    try {
        if (FirebaseApp.getApps(appCtx).isEmpty()) {
            FirebaseApp.initializeApp(appCtx)
        }
        val app = FirebaseApp.getApps(appCtx).firstOrNull() ?: return
        val installed = installPlatformAppCheckProvider(appCtx, app, intent)
        if (installed) {
            appCheckInstalled.set(true)
            lastAppCheckError = null
        }
    } catch (t: Throwable) {
        lastAppCheckError = t.message?.takeIf { it.isNotBlank() } ?: t::class.java.simpleName
        Log.e(TAG, "Failed to initialize Firebase App Check", t)
    }
}

/**
 * Ensures Firebase App Check is installed even when background services or offline CC pipelines
 * run in a process started without MainActivity.
 */
fun ensureAppCheckConfigured(context: Context) {
    if (appCheckInstalled.get()) return
    configureAppCheck(context.applicationContext ?: context, intent = null)
}

fun isAppCheckConfigured(): Boolean = appCheckInstalled.get()

fun lastAppCheckInitError(): String? = lastAppCheckError

internal fun recordAppCheckInitError(error: String?) {
    val clean = error?.trim()?.takeIf { it.isNotEmpty() }
    if (clean != null) {
        lastAppCheckError = clean
    }
}

internal fun clearAppCheckInitError() {
    lastAppCheckError = null
}

internal fun resetAppCheckStateForTests() {
    appCheckInstalled.set(false)
    lastAppCheckError = null
}

/**
 * Forces an App Check token refresh (with a bounded timeout) to recover automatically from
 * reCAPTCHA Enterprise cold-start races, network transitions, or stale attestation tokens.
 */
suspend fun forceRefreshAppCheckToken(context: Context, timeoutMs: Long = 5_000L): Boolean {
    if (AuraApiClient.offlineOnlyMode) return false
    val appCtx = context.applicationContext ?: context
    ensureAppCheckConfigured(appCtx)
    val app = runCatching {
        FirebaseApp.getApps(appCtx).firstOrNull() ?: FirebaseApp.initializeApp(appCtx)
    }.getOrNull() ?: return false
    return withTimeoutOrNull(timeoutMs) {
        suspendCancellableCoroutine { cont ->
            try {
                FirebaseAppCheck.getInstance(app)
                    .getAppCheckToken(/* forceRefresh = */ true)
                    .addOnSuccessListener { tokenResult ->
                        val ok = !tokenResult?.token.isNullOrBlank()
                        if (ok) {
                            lastAppCheckError = null
                        }
                        if (cont.isActive) cont.resume(ok)
                    }
                    .addOnFailureListener { err ->
                        lastAppCheckError = err.message?.takeIf { it.isNotBlank() } ?: err::class.java.simpleName
                        Log.w(TAG, "Force App Check token refresh failed: $lastAppCheckError")
                        if (cont.isActive) cont.resume(false)
                    }
                    .addOnCanceledListener {
                        lastAppCheckError = "Cancelled"
                        Log.w(TAG, "Force App Check token refresh cancelled")
                        if (cont.isActive) cont.resume(false)
                    }
            } catch (t: Throwable) {
                lastAppCheckError = t.message?.takeIf { it.isNotBlank() } ?: t::class.java.simpleName
                Log.w(TAG, "Force App Check token refresh threw: $lastAppCheckError")
                if (cont.isActive) cont.resume(false)
            }
        }
    } ?: false
}
