package com.aurastream.app.data

import android.app.Activity
import android.content.Context
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.Modifier

/**
 * Zero-dependency no-op AdMob bridge compiled exclusively into the Personal Edition
 * (`com.aurastream.app`). Keeps the Personal APK 100% Ad-Free and free of the Google
 * Mobile Ads SDK, MobileAdsInitProvider, and advertising tracking dependencies.
 *
 * This App Created by AAA. All rights reserved.
 */
object AuraAdMobBridge {
    const val isSdkAvailable: Boolean = false

    fun initialize(context: Context, appId: String) {
        // No-op in Personal Edition (Ad-Free).
    }

    fun preloadInterstitial(context: Context, unitId: String) {
        // No-op in Personal Edition (Ad-Free).
    }

    fun hasReadyInterstitial(): Boolean = false

    fun diagnosticsSummary(): String = "Personal Edition (Ad-Free)"

    fun showInterstitialIfReady(
        activity: Activity,
        unitId: String,
        onDismissed: () -> Unit = {}
    ): Boolean = false

    @Composable
    fun AdMobAdaptiveBanner(
        placementKey: String,
        unitId: String,
        modifier: Modifier = Modifier,
        onAdLoaded: () -> Unit = {},
        onAdFailed: () -> Unit = {}
    ) {
        LaunchedEffect(placementKey, unitId) {
            onAdFailed()
        }
    }

    @Composable
    fun AdMobNativeAdvancedCard(
        placementKey: String,
        unitId: String,
        modifier: Modifier = Modifier,
        onAdLoaded: () -> Unit = {},
        onAdFailed: () -> Unit = {}
    ) {
        LaunchedEffect(placementKey, unitId) {
            onAdFailed()
        }
    }
}
