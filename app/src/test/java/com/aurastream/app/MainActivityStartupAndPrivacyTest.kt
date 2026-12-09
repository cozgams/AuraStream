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
@Config(sdk = [36])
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
    fun manifest_hasZeroAdTrackingPermissionsAndZeroFirebaseOrGoogleSignIn() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val pm = context.packageManager
        @Suppress("DEPRECATION")
        val pkgInfo = pm.getPackageInfo(
            context.packageName,
            PackageManager.GET_PERMISSIONS or
                PackageManager.GET_PROVIDERS or
                PackageManager.GET_ACTIVITIES or
                PackageManager.GET_META_DATA
        )
        val requested = pkgInfo.requestedPermissions?.toSet().orEmpty()
        val providerNames = pkgInfo.providers?.map { it.name }.orEmpty()
        val activityNames = pkgInfo.activities?.map { it.name }.orEmpty()
        assertFalse("AD_ID tracking permission must be absent", requested.contains("com.google.android.gms.permission.AD_ID"))
        assertFalse("ACCESS_ADSERVICES_AD_ID must be absent", requested.contains("android.permission.ACCESS_ADSERVICES_AD_ID"))
        assertFalse("ACCESS_ADSERVICES_ATTRIBUTION must be absent", requested.contains("android.permission.ACCESS_ADSERVICES_ATTRIBUTION"))
        assertFalse("ACCESS_ADSERVICES_TOPICS must be absent", requested.contains("android.permission.ACCESS_ADSERVICES_TOPICS"))
        assertFalse(
            "MobileAdsInitProvider must not be present in either edition",
            providerNames.any { it.contains("MobileAdsInitProvider") }
        )
        assertFalse(
            "FirebaseInitProvider must not be present now that Firebase is completely removed",
            providerNames.any { it.contains("Firebase", ignoreCase = true) }
        )
        assertFalse(
            "Google Sign-In activities must not be present",
            activityNames.any { it.contains("SignIn", ignoreCase = true) || it.contains("Credential", ignoreCase = true) }
        )
        assertTrue(
            "MainActivity should declare launcher intent",
            pm.getLaunchIntentForPackage(context.packageName) != null
        )
    }
}
