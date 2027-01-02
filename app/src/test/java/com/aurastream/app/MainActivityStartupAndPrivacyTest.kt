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
    fun manifest_hasZeroAdTrackingPermissionsAndZeroAnalyticsTelemetry() {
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
        assertFalse("AD_ID tracking permission must be absent", requested.contains("com.google.android.gms.permission.AD_ID"))
        assertFalse("ACCESS_ADSERVICES_AD_ID must be absent", requested.contains("android.permission.ACCESS_ADSERVICES_AD_ID"))
        assertFalse("ACCESS_ADSERVICES_ATTRIBUTION must be absent", requested.contains("android.permission.ACCESS_ADSERVICES_ATTRIBUTION"))
        assertFalse("ACCESS_ADSERVICES_TOPICS must be absent", requested.contains("android.permission.ACCESS_ADSERVICES_TOPICS"))
        assertFalse(
            "MobileAdsInitProvider must not be present in either edition",
            providerNames.any { it.contains("MobileAdsInitProvider") }
        )
        assertFalse(
            "Firebase Analytics and Google Measurement providers must remain absent",
            providerNames.any {
                it.contains("FirebaseAnalytics", ignoreCase = true) ||
                    it.contains("Measurement", ignoreCase = true)
            }
        )
        assertTrue(
            "MainActivity should declare launcher intent",
            pm.getLaunchIntentForPackage(context.packageName) != null
        )
    }

    @Test
    fun appLockManager_preservesBackgroundTimestampDuringPipAndLocksAfterPipExit() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val prefs = context.getSharedPreferences("app_lock_pip_test_${System.nanoTime()}", Context.MODE_PRIVATE)
        val lockManager = com.aurastream.app.data.AppLockManager(context = context, prefs = prefs)
        assertTrue(lockManager.setCustomPin("2580"))
        lockManager.setLockEnabled(true)
        lockManager.setLockTimeout(com.aurastream.app.data.AppLockTimeout.IMMEDIATE)

        lockManager.onAppBackgrounded(nowMs = 10_000L)
        // Screen wakes into PiP first: must NOT lock in PiP AND must NOT discard the background timestamp.
        assertFalse(lockManager.shouldLockOnForegroundResume(nowMs = 12_000L, isInPip = true))
        // Expanding from PiP to full-screen must now see the preserved timestamp and enforce App Lock.
        assertTrue(lockManager.shouldLockOnForegroundResume(nowMs = 15_000L, isInPip = false))
        // Second call has consumed the timestamp cleanly.
        assertFalse(lockManager.shouldLockOnForegroundResume(nowMs = 16_000L, isInPip = false))
    }

    @Test
    fun externalKeySetupTracker_tracksFlowStateAndPrepareForExternalLaunch() {
        com.aurastream.app.ui.components.ExternalKeySetupTracker.resetForTesting()
        try {
            val context = ApplicationProvider.getApplicationContext<Context>()
            assertFalse(com.aurastream.app.ui.components.ExternalKeySetupTracker.isFlowActiveFlow.value)
            com.aurastream.app.ui.components.ExternalKeySetupTracker.prepareForExternalLaunch(context, nowMs = 1_000L)
            assertTrue(com.aurastream.app.ui.components.ExternalKeySetupTracker.isFlowActiveFlow.value)
            assertTrue(com.aurastream.app.ui.components.ExternalKeySetupTracker.isFlowActive(nowMs = 2_000L))
            // Expiration clears flow state cleanly
            assertFalse(com.aurastream.app.ui.components.ExternalKeySetupTracker.isFlowActive(nowMs = 1_000L + 11L * 60_000L))
            assertFalse(com.aurastream.app.ui.components.ExternalKeySetupTracker.isFlowActiveFlow.value)

            com.aurastream.app.ui.components.ExternalKeySetupTracker.prepareForExternalLaunch(context, nowMs = 5_000L)
            assertTrue(com.aurastream.app.ui.components.ExternalKeySetupTracker.consumeIfActive(nowMs = 6_000L))
            assertFalse(com.aurastream.app.ui.components.ExternalKeySetupTracker.isFlowActiveFlow.value)
        } finally {
            com.aurastream.app.ui.components.ExternalKeySetupTracker.resetForTesting()
        }
    }

    @Test
    fun manifest_declaresAdjustResizeOnMainActivityAndEditionIsolatedBackupFilename() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val pm = context.packageManager
        val activityInfo = pm.getActivityInfo(
            android.content.ComponentName(context, MainActivity::class.java),
            0
        )
        val adjustMode = activityInfo.softInputMode and android.view.WindowManager.LayoutParams.SOFT_INPUT_MASK_ADJUST
        assertTrue(
            "MainActivity must declare adjustResize so Compose imePadding works on API 24-29",
            adjustMode == android.view.WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE
        )

        val expectedBackupName = if (com.aurastream.app.data.AuraSecurityGuard.isPublicRestrictedUi) {
            com.aurastream.app.data.PersonalCcBackupManager.PUBLIC_AUTO_BACKUP_ZIP_FILENAME
        } else {
            com.aurastream.app.data.PersonalCcBackupManager.AUTO_BACKUP_ZIP_FILENAME
        }
        org.junit.Assert.assertEquals(
            expectedBackupName,
            com.aurastream.app.data.PersonalCcBackupManager.publicDownloadsBackupFilename()
        )
    }
}
