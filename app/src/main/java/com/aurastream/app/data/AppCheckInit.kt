package com.aurastream.app.data

import android.content.Context
import android.content.Intent
import android.util.Log
import com.google.firebase.FirebaseApp

private const val TAG = "AppCheckInit"

/**
 * Configures Firebase App Check before any Compose UI, ViewModel, or Firebase AI Logic call.
 * Delegates provider installation to src/debug (DebugAppCheckProviderFactory) or
 * src/release (RecaptchaAppCheckProviderFactory) so debug App Check stays out of release APKs.
 * This App Created by AAA. All rights reserved.
 */
fun configureAppCheck(context: Context, intent: Intent?) {
    try {
        if (FirebaseApp.getApps(context).isEmpty()) {
            FirebaseApp.initializeApp(context)
        }
        val app = FirebaseApp.getApps(context).firstOrNull() ?: return
        installPlatformAppCheckProvider(context, app, intent)
    } catch (t: Throwable) {
        Log.e(TAG, "Failed to initialize Firebase App Check", t)
    }
}
