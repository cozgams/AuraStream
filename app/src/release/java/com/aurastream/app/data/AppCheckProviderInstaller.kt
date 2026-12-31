package com.aurastream.app.data

import android.content.Context
import android.content.Intent
import android.util.Log
import com.aurastream.app.BuildConfig
import com.aurastream.app.R
import com.google.firebase.FirebaseApp
import com.google.firebase.appcheck.FirebaseAppCheck
import com.google.firebase.appcheck.recaptcha.RecaptchaAppCheckProviderFactory

private const val TAG = "AppCheckInit"
private const val RECAPTCHA_SITE_KEY_RES = "recaptcha_site_key"
private const val RECAPTCHA_PUBLIC_SITE_KEY_RES = "recaptcha_site_key_public"

/**
 * Release-only App Check installer using reCAPTCHA Enterprise.
 * Keeps debug App Check code completely out of release APKs, enables token auto-refresh,
 * and pre-warms the reCAPTCHA Enterprise handshake asynchronously at launch so Firebase AI
 * calls do not race with cold-start attestation.
 * This App Created by AAA. All rights reserved.
 */
internal fun installPlatformAppCheckProvider(
    context: Context,
    app: FirebaseApp,
    @Suppress("UNUSED_PARAMETER") intent: Intent?
): Boolean {
    val preferredResName = if (BuildConfig.ADS_ENABLED) RECAPTCHA_PUBLIC_SITE_KEY_RES else RECAPTCHA_SITE_KEY_RES
    val resId = context.resources.getIdentifier(preferredResName, "string", context.packageName)
    val siteKey = runCatching {
        when {
            resId != 0 -> context.getString(resId)
            BuildConfig.ADS_ENABLED -> context.getString(R.string.recaptcha_site_key_public)
            else -> context.getString(R.string.recaptcha_site_key)
        }
    }.getOrDefault("").trim()
    if (siteKey.isEmpty()) {
        recordAppCheckInitError("Missing recaptcha_site_key")
        Log.e(TAG, "recaptcha_site_key resource string is missing or blank.")
        return false
    }
    val appCheck = FirebaseAppCheck.getInstance(app)
    appCheck.installAppCheckProviderFactory(
        RecaptchaAppCheckProviderFactory.getInstance(siteKey)
    )
    appCheck.setTokenAutoRefreshEnabled(true)
    // Pre-warm reCAPTCHA Enterprise token asynchronously off the UI thread so the first
    // Firebase AI Logic Voice CC call already has a valid attestation client ready.
    if (!AuraRepository.isActiveAccountOfflineOnly(context)) {
        runCatching {
            appCheck.getAppCheckToken(false)
                .addOnSuccessListener { result ->
                    if (!result?.token.isNullOrBlank()) {
                        clearAppCheckInitError()
                    }
                }
                .addOnFailureListener { err ->
                    val reason = err.message?.takeIf { it.isNotBlank() } ?: err::class.java.simpleName
                    recordAppCheckInitError(reason)
                    Log.w(TAG, "Pre-warm App Check token deferred: $reason")
                }
        }
    }
    Log.d(TAG, "RecaptchaAppCheckProviderFactory installed and pre-warming.")
    return true
}
