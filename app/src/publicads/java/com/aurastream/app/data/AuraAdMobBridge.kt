package com.aurastream.app.data

import android.app.Activity
import android.content.Context
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.Modifier

/**
 * Zero-dependency Adsterra-only bridge compiled into the Public Edition
 * (`com.aurastream.publicapp`). Google AdMob SDK has been completely removed
 * so Public Edition runs lightweight, fast Adsterra Banner + Smartlink ads
 * with zero MobileAdsInitProvider or AD_ID bloat.
 *
 * This App Created by AAA. All rights reserved.
 */
object AuraAdMobBridge {
    const val isSdkAvailable: Boolean = false

    fun initialize(context: Context, appId: String) {
        // AdMob removed; Public Edition uses Adsterra exclusively.
    }

    fun preloadInterstitial(context: Context, unitId: String) {
        // AdMob removed; Public Edition uses Adsterra Smartlinks exclusively.
    }

    fun hasReadyInterstitial(): Boolean = false

    fun diagnosticsSummary(): String = "Adsterra Active (Primary + Backup Smartlink)"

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
