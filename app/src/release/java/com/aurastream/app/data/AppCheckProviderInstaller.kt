package com.aurastream.app.data

import android.content.Context
import android.content.Intent
import android.util.Log
import com.aurastream.app.R
import com.google.firebase.FirebaseApp
import com.google.firebase.appcheck.FirebaseAppCheck
import com.google.firebase.appcheck.recaptcha.RecaptchaAppCheckProviderFactory

private const val TAG = "AppCheckInit"

/**
 * Release-only App Check installer using reCAPTCHA Enterprise.
 * Keeps debug App Check code completely out of release APKs.
 * This App Created by AAA. All rights reserved.
 */
internal fun installPlatformAppCheckProvider(
    context: Context,
    @Suppress("UNUSED_PARAMETER") app: FirebaseApp,
    @Suppress("UNUSED_PARAMETER") intent: Intent?
) {
    val siteKey = context.getString(R.string.recaptcha_site_key)
    if (siteKey.isNotBlank()) {
        FirebaseAppCheck.getInstance().installAppCheckProviderFactory(
            RecaptchaAppCheckProviderFactory.getInstance(siteKey)
        )
        Log.d(TAG, "RecaptchaAppCheckProviderFactory installed.")
    } else {
        Log.e(TAG, "recaptcha_site_key resource string is blank.")
    }
}
