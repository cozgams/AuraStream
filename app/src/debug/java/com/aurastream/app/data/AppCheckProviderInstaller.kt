package com.aurastream.app.data

import android.content.Context
import android.content.Intent
import android.util.Log
import com.google.firebase.FirebaseApp
import com.google.firebase.appcheck.FirebaseAppCheck
import com.google.firebase.appcheck.debug.DebugAppCheckProviderFactory

private const val TAG = "AppCheckInit"

// App Check contract keys defined by the Firebase SDK and runtime harness.
private const val DEBUG_TOKEN_EXTRA = "FIREBASE_APPCHECK_DEBUG_TOKEN"
private const val DEBUG_STORE_PREFIX = "com.google.firebase.appcheck.debug.store."
private const val DEBUG_SECRET_KEY = "com.google.firebase.appcheck.debug.DEBUG_SECRET"

/**
 * Debug-only App Check installer using DebugAppCheckProviderFactory.
 * Excluded from release APKs via debugImplementation and src/debug source set.
 * This App Created by AAA. All rights reserved.
 */
internal fun installPlatformAppCheckProvider(
    context: Context,
    app: FirebaseApp,
    intent: Intent?
): Boolean {
    val debugToken = intent?.getStringExtra(DEBUG_TOKEN_EXTRA)
    if (!debugToken.isNullOrEmpty()) {
        val persistenceKey = app.persistenceKey
        val prefs = context.getSharedPreferences(
            "$DEBUG_STORE_PREFIX$persistenceKey",
            Context.MODE_PRIVATE
        )
        // Synchronous commit() is required before installing DebugAppCheckProviderFactory.
        prefs.edit()
            .putString(DEBUG_SECRET_KEY, debugToken)
            .commit()
        Log.d(TAG, "App Check debug secret configured successfully.")
    } else {
        Log.w(TAG, "No debug token found in Intent extra.")
    }

    val appCheck = FirebaseAppCheck.getInstance(app)
    appCheck.installAppCheckProviderFactory(
        DebugAppCheckProviderFactory.getInstance()
    )
    appCheck.setTokenAutoRefreshEnabled(true)
    Log.d(TAG, "DebugAppCheckProviderFactory installed.")
    return true
}
