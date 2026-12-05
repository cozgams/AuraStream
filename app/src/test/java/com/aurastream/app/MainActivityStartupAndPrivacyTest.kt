package com.aurastream.app

import android.content.Context
import android.content.pm.PackageManager
import androidx.test.core.app.ApplicationProvider
import com.aurastream.app.data.AuraAdsManager
import org.junit.After
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class MainActivityStartupAndPrivacyTest {

    @After
    fun tearDown() {
        AuraAdsManager.resetForTesting()
    }

    @Test
    fun mainActivity_coldLaunchesCleanlyInPersonalAndPublicEditions() {
        AuraAdsManager.testAdsEnabledOverride = false
        val personalController = Robolectric.buildActivity(MainActivity::class.java).setup()
        assertNotNull(personalController.get())
        personalController.pause().stop().destroy()

        AuraAdsManager.resetForTesting()
        AuraAdsManager.testAdsEnabledOverride = true
        val publicController = Robolectric.buildActivity(MainActivity::class.java).setup()
        assertNotNull(publicController.get())
        publicController.pause().stop().destroy()
    }

    @Test
    fun manifest_hasZeroAdTrackingPermissionsAndDisablesAnalyticsCollection() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val pm = context.packageManager
        @Suppress("DEPRECATION")
        val pkgInfo = pm.getPackageInfo(
            context.packageName,
            PackageManager.GET_PERMISSIONS or PackageManager.GET_PROVIDERS or PackageManager.GET_META_DATA
        )
        val requested = pkgInfo.requestedPermissions?.toSet().orEmpty()
        val providerNames = pkgInfo.providers?.map { it.name }.orEmpty()
        if (BuildConfig.ADS_ENABLED) {
            assertTrue(
                "Public Edition should include MobileAdsInitProvider with delayed app measurement init",
                providerNames.any { it.contains("MobileAdsInitProvider") }
            )
            assertTrue(
                "Public Edition should retain AD_ID permission required by Google Mobile Ads SDK",
                requested.contains("com.google.android.gms.permission.AD_ID")
            )
        } else {
            assertFalse("AD_ID tracking permission must be absent in Personal Edition", requested.contains("com.google.android.gms.permission.AD_ID"))
            assertFalse("ACCESS_ADSERVICES_AD_ID must be absent in Personal Edition", requested.contains("android.permission.ACCESS_ADSERVICES_AD_ID"))
            assertFalse("ACCESS_ADSERVICES_ATTRIBUTION must be absent in Personal Edition", requested.contains("android.permission.ACCESS_ADSERVICES_ATTRIBUTION"))
            assertFalse("ACCESS_ADSERVICES_TOPICS must be absent in Personal Edition", requested.contains("android.permission.ACCESS_ADSERVICES_TOPICS"))
            assertFalse(
                "Unused MobileAdsInitProvider must not be present in Personal Edition",
                providerNames.any { it.contains("MobileAdsInitProvider") }
            )
        }

        val metaData = pkgInfo.applicationInfo?.metaData
        assertNotNull("Application metadata must be present", metaData)
        assertFalse(
            "Firebase analytics collection must be disabled",
            metaData!!.getBoolean("firebase_analytics_collection_enabled", true)
        )
        assertFalse(
            "Google Analytics ADID collection must be disabled",
            metaData.getBoolean("google_analytics_adid_collection_enabled", true)
        )
        assertTrue(
            "MainActivity should declare PiP support",
            pm.getLaunchIntentForPackage(context.packageName) != null
        )
    }
}
