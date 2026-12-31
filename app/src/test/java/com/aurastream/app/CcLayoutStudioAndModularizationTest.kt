package com.aurastream.app

import android.content.Context
import androidx.media3.common.util.UnstableApi
import androidx.media3.ui.AspectRatioFrameLayout
import androidx.test.core.app.ApplicationProvider
import com.aurastream.app.data.AuraRepository
import com.aurastream.app.data.CcStyle
import com.aurastream.app.data.CcTextSize
import com.aurastream.app.data.CloudUserSettings
import com.aurastream.app.data.CloudUserSyncRepository
import com.aurastream.app.data.PersistedVaultState
import com.aurastream.app.data.StreamQualityMode
import com.aurastream.app.data.VideoScaleMode
import com.aurastream.app.data.VoiceSubtitleEngine
import com.aurastream.app.data.WifiTurboController
import com.aurastream.app.ui.AuraCcAndPlaybackSupport
import com.aurastream.app.ui.AuraUiState
import com.aurastream.app.ui.AuraViewModel
import com.aurastream.app.ui.screens.CcLayoutDraft
import com.aurastream.app.ui.screens.CcLayoutHistory
import com.aurastream.app.ui.screens.CcLayoutPreset
import com.aurastream.app.ui.screens.CcOrientationProfile
import com.aurastream.app.ui.screens.DEFAULT_CC_BG_OPACITY
import com.aurastream.app.ui.screens.DEFAULT_CC_LANDSCAPE_POS_X
import com.aurastream.app.ui.screens.DEFAULT_CC_LANDSCAPE_POS_Y
import com.aurastream.app.ui.screens.clampCcBgOpacity
import com.aurastream.app.ui.screens.formatCount
import com.aurastream.app.ui.screens.normalizeSystemBrightness
import com.aurastream.app.ui.screens.nudgeCcPosition
import com.aurastream.app.ui.screens.resolveEditorResizeMode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class CcLayoutStudioAndModularizationTest {

    @Test
    fun ccLayoutHistory_supportsUndoRedoBranchTruncationAndDirtyCheck() {
        val initial = CcLayoutDraft()
        var history = CcLayoutHistory(current = initial)
        assertFalse(history.canUndo)
        assertFalse(history.canRedo)
        assertFalse(history.current.differsFrom(initial))

        // Identical draft must not pollute undo stack
        history = history.commit(initial.copy())
        assertFalse(history.canUndo)

        // Preset + style + opacity edits
        val above = initial.withPreset(CcLayoutPreset.ABOVE_TITLE, CcOrientationProfile.PORTRAIT)
        history = history.commit(above)
        val highContrast = above.copy(style = CcStyle.HIGH_CONTRAST, bgOpacity = 0.55f)
        history = history.commit(highContrast)
        assertTrue(history.canUndo)
        assertFalse(history.canRedo)
        assertTrue(history.current.differsFrom(initial))

        // Undo returns step-by-step and enables redo
        history = history.undo()
        assertEquals(above, history.current)
        assertTrue(history.canUndo)
        assertTrue(history.canRedo)

        history = history.undo()
        assertEquals(initial, history.current)
        assertFalse(history.canUndo)
        assertTrue(history.canRedo)
        assertFalse(history.current.differsFrom(initial))

        // Redo restores step
        history = history.redo()
        assertEquals(above, history.current)

        // New edit truncates redo branch
        val cinema = above.copy(style = CcStyle.CINEMA)
        history = history.commit(cinema)
        assertFalse(history.canRedo)
        assertEquals(CcStyle.CINEMA, history.current.style)
    }

    @Test
    fun ccLayoutHistory_capsUndoStackAtMaximumDepth() {
        var history = CcLayoutHistory(current = CcLayoutDraft())
        for (i in 1..60) {
            val scale = 0.70f + (i * 0.015f)
            history = history.commit(history.current.copy(scale = scale))
        }
        assertTrue("Undo stack must stay bounded at <= 40 items", history.undoStack.size <= 40)
    }

    @Test
    fun ccLayoutPresets_applyPortraitAndLandscapePositionsIndependently() {
        val base = CcLayoutDraft()
        val upperPortrait = base.withPreset(CcLayoutPreset.UPPER_THIRD, CcOrientationProfile.PORTRAIT)
        assertTrue(upperPortrait.matchesPreset(CcLayoutPreset.UPPER_THIRD, CcOrientationProfile.PORTRAIT))
        assertTrue(upperPortrait.matchesPreset(CcLayoutPreset.DEFAULT, CcOrientationProfile.LANDSCAPE))

        val bottomLandscape = upperPortrait.withPreset(CcLayoutPreset.BOTTOM_SAFE, CcOrientationProfile.LANDSCAPE)
        assertTrue(bottomLandscape.matchesPreset(CcLayoutPreset.UPPER_THIRD, CcOrientationProfile.PORTRAIT))
        assertTrue(bottomLandscape.matchesPreset(CcLayoutPreset.BOTTOM_SAFE, CcOrientationProfile.LANDSCAPE))
    }

    @Test
    fun ccBgOpacity_andLandscapeTransformPersistThroughViewModelAndRepository() {
        assertEquals(DEFAULT_CC_BG_OPACITY, clampCcBgOpacity(Float.NaN), 0.001f)
        assertEquals(0f, clampCcBgOpacity(-0.4f), 0.001f)
        assertEquals(1f, clampCcBgOpacity(1.7f), 0.001f)

        val context = ApplicationProvider.getApplicationContext<Context>()
        val repoKey = "cc_studio_v233_${System.nanoTime()}"
        val repo = AuraRepository(context, accountKey = repoKey)
        repo.saveVaultState(PersistedVaultState())
        val vm = AuraViewModel(repo)

        vm.applyCcEditorDraft(
            style = CcStyle.HIGH_CONTRAST,
            x = 0.42f,
            y = 0.64f,
            scale = 1.30f,
            bgOpacity = 0.45f,
            landscapeX = 0.50f,
            landscapeY = 0.89f
        )
        assertEquals(0.45f, vm.uiState.value.ccBgOpacity, 0.001f)
        assertEquals(0.42f, vm.uiState.value.ccPosX, 0.001f)
        assertEquals(0.64f, vm.uiState.value.ccPosY, 0.001f)
        assertEquals(0.50f, vm.uiState.value.ccPosXLandscape, 0.001f)
        assertEquals(0.89f, vm.uiState.value.ccPosYLandscape, 0.001f)
        assertEquals(CcTextSize.LARGE, vm.uiState.value.ccTextSize)

        // Independent landscape update must leave portrait intact
        vm.setCcLandscapeTransform(0.38f, 0.82f, 1.30f)
        assertEquals(0.42f, vm.uiState.value.ccPosX, 0.001f)
        assertEquals(0.64f, vm.uiState.value.ccPosY, 0.001f)
        assertEquals(0.38f, vm.uiState.value.ccPosXLandscape, 0.001f)
        assertEquals(0.82f, vm.uiState.value.ccPosYLandscape, 0.001f)

        val deadlineMs = System.currentTimeMillis() + 1_500L
        var saved = AuraRepository(context, accountKey = repoKey).loadVaultState()
        while (kotlin.math.abs(saved.ccBgOpacity - 0.45f) > 0.01f && System.currentTimeMillis() < deadlineMs) {
            Thread.sleep(25L)
            saved = AuraRepository(context, accountKey = repoKey).loadVaultState()
        }
        assertEquals(0.45f, saved.ccBgOpacity, 0.005f)
        assertEquals(0.38f, saved.ccPosXLandscape, 0.005f)
        assertEquals(0.82f, saved.ccPosYLandscape, 0.005f)
    }

    @Test
    fun cloudSyncRepository_sanitizesAndWritesDeployedCcLayoutFields() {
        val raw = CloudUserSettings(
            uid = "user_1",
            ccTextScale = 2.9, // exceeds max
            ccBgOpacity = 1.6, // exceeds max
            ccPosXLandscape = -0.3, // below min
            ccPosYLandscape = 1.4 // exceeds max
        )
        val sanitized = CloudUserSyncRepository.sanitizeSettings("user_1", raw)
        assertNotNull(sanitized.ccTextScale)
        assertEquals(VoiceSubtitleEngine.MAX_CC_TEXT_SCALE.toDouble(), sanitized.ccTextScale!!, 0.001)
        assertNotNull(sanitized.ccBgOpacity)
        assertEquals(1.0, sanitized.ccBgOpacity!!, 0.001)
        assertNotNull(sanitized.ccPosXLandscape)
        assertEquals(0.06, sanitized.ccPosXLandscape!!, 0.001)
        assertNotNull(sanitized.ccPosYLandscape)
        assertEquals(VoiceSubtitleEngine.MAX_CC_POS_Y.toDouble(), sanitized.ccPosYLandscape!!, 0.001)

        // Outgoing maps must include all 4 clamped CC Layout Studio fields now that firestore.rules are deployed
        val createMap = CloudUserSyncRepository.toCreateSettingsMap(sanitized)
        val updateMap = CloudUserSyncRepository.toUpdateSettingsMap(sanitized)
        listOf("ccTextScale", "ccBgOpacity", "ccPosXLandscape", "ccPosYLandscape").forEach { field ->
            assertTrue("Create map must include deployed $field", createMap.containsKey(field))
            assertTrue("Update map must include deployed $field", updateMap.containsKey(field))
        }

        val nanSanitized = CloudUserSyncRepository.sanitizeSettings(
            "user_1",
            CloudUserSettings(
                uid = "user_1",
                ccTextScale = Double.NaN,
                ccBgOpacity = Double.POSITIVE_INFINITY,
                ccPosXLandscape = Double.NaN,
                ccPosYLandscape = Double.NEGATIVE_INFINITY
            )
        )
        assertNull(nanSanitized.ccTextScale)
        assertNull(nanSanitized.ccBgOpacity)
        assertNull(nanSanitized.ccPosXLandscape)
        assertNull(nanSanitized.ccPosYLandscape)
        val nanCreateMap = CloudUserSyncRepository.toCreateSettingsMap(nanSanitized)
        val nanUpdateMap = CloudUserSyncRepository.toUpdateSettingsMap(nanSanitized)
        listOf("ccTextScale", "ccBgOpacity", "ccPosXLandscape", "ccPosYLandscape").forEach { field ->
            assertFalse("Create map must omit null $field", nanCreateMap.containsKey(field))
            assertFalse("Update map must omit null $field", nanUpdateMap.containsKey(field))
        }
    }

    @Test
    fun localizedStrings_arePresentForCcLayoutStudioAndCommonActions() {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        val ids = listOf(
            R.string.app_name,
            R.string.brand_attribution,
            R.string.cc_edit_layout,
            R.string.cc_editor_title,
            R.string.cc_editor_preset_bottom,
            R.string.cc_editor_preset_above_title,
            R.string.cc_editor_preset_upper,
            R.string.cc_editor_orientation_portrait,
            R.string.cc_editor_orientation_landscape,
            R.string.cc_editor_discard_title,
            R.string.action_save,
            R.string.action_cancel,
            R.string.action_undo,
            R.string.action_redo,
            R.string.action_discard,
            R.string.action_save_and_exit,
            R.string.action_retest,
            R.string.action_refresh,
            R.string.action_download,
            R.string.action_download_count,
            R.string.action_fits_count,
            R.string.action_select_all,
            R.string.action_clear,
            R.string.action_send,
            R.string.comment_placeholder,
            R.string.pin_new_label,
            R.string.pin_confirm_label,
            R.string.action_delete,
            R.string.action_delete_all,
            R.string.action_remove,
            R.string.action_download_all,
            R.string.action_mark_seen,
            R.string.label_email,
            R.string.downloads_more_episodes,
            R.string.downloads_manage_episodes,
            R.string.downloads_delete_folder,
            R.string.downloads_delete_series_title,
            R.string.downloads_clean_temp_cache,
            R.string.downloads_clear_all_folders,
            R.string.downloads_clear_folder_title,
            R.string.action_later,
            R.string.action_for_you,
            R.string.action_following,
            R.string.action_watch,
            R.string.label_display_name,
            R.string.player_play_video,
            R.string.player_loading,
            R.string.playback_options_title,
            R.string.action_done,
            R.string.action_retry,
            R.string.action_follow,
            R.string.action_auto_recover,
            R.string.action_visit_store,
            R.string.action_store_page,
            R.string.action_cancel_download,
            R.string.action_install_update,
            R.string.action_download_and_install,
            R.string.action_sign_out,
            R.string.action_signing_out,
            R.string.action_switch_account,
            R.string.label_profile_tagline_optional,
            R.string.placeholder_profile_tagline,
            R.string.label_key_label,
            R.string.label_apikey_optional_project,
            R.string.label_apikey_optional_groq,
            R.string.label_apikey_paste_prompt,
            R.string.action_verify_save_key,
            R.string.action_verifying
        )
        ids.forEach { resId ->
            val value = ctx.getString(resId)
            assertTrue("String resource $resId must not be blank", value.isNotBlank())
        }
        assertTrue(ctx.getString(R.string.downloads_delete_series_message, "Demo").contains("Demo"))
        assertEquals("This App Created by AAA. All rights reserved.", ctx.getString(R.string.brand_attribution))
    }

    @androidx.annotation.OptIn(UnstableApi::class)
    @Test
    fun extractedPlayerMediaAndPlaybackSupportHelpers_workDeterministically() {
        assertEquals(AspectRatioFrameLayout.RESIZE_MODE_FIT, resolveEditorResizeMode(VideoScaleMode.FIT))
        assertEquals(AspectRatioFrameLayout.RESIZE_MODE_ZOOM, resolveEditorResizeMode(VideoScaleMode.SHORTS))
        assertEquals(AspectRatioFrameLayout.RESIZE_MODE_FILL, resolveEditorResizeMode(VideoScaleMode.FILL))
        assertEquals("1.5M", formatCount(1_500_000))
        assertEquals("4.2K", formatCount(4_200))
        assertEquals(0.05f, normalizeSystemBrightness(0), 0.001f)
        assertEquals(0.5f, normalizeSystemBrightness(128), 0.02f)
        assertTrue(AuraCcAndPlaybackSupport.resolvePreferHevcForQualityMode(StreamQualityMode.HIGH, false))
        assertFalse(AuraCcAndPlaybackSupport.resolvePreferHevcForQualityMode(StreamQualityMode.DATA_SAVER, true))
        assertTrue(AuraCcAndPlaybackSupport.resolvePreferHevcForQualityMode(StreamQualityMode.AUTO, true))
        val (clampedX, clampedY) = nudgeCcPosition(0.05f, 0.99f, -0.5f, 0.5f)
        assertEquals(0.06f, clampedX, 0.001f)
        assertEquals(0.98f, clampedY, 0.001f)
    }

    @Test
    fun ccLayoutSupport_detectsCustomOpacityAndLandscapeAndResetsPerOrientation() {
        val defaults = AuraUiState()
        assertFalse(AuraCcAndPlaybackSupport.isCustomCcLayout(defaults))

        val customOpacity = defaults.copy(ccBgOpacity = 0.50f)
        assertTrue(AuraCcAndPlaybackSupport.isCustomCcLayout(customOpacity))
        val summaryWithCoords = AuraCcAndPlaybackSupport.formatCcSummary(customOpacity, includeCoords = true)
        assertTrue("Expected opacity in summary: $summaryWithCoords", summaryWithCoords.contains("Bg 50%"))
        assertTrue("Expected coordinates in summary: $summaryWithCoords", summaryWithCoords.contains("("))
        val summaryNoCoords = AuraCcAndPlaybackSupport.formatCcSummary(defaults, includeCoords = false)
        assertFalse("Default opacity should be omitted: $summaryNoCoords", summaryNoCoords.contains("Bg "))
        assertTrue("Compact summary should note custom layout: $summaryNoCoords", summaryNoCoords.contains("Custom layout"))

        val customLandscapeOnly = defaults.copy(ccPosYLandscape = 0.68f)
        assertTrue(AuraCcAndPlaybackSupport.isCustomCcLayout(customLandscapeOnly))

        val customizedBoth = defaults.copy(
            ccPosX = 0.30f,
            ccPosY = 0.55f,
            ccPosXLandscape = 0.72f,
            ccPosYLandscape = 0.66f,
            ccTextScale = 1.35f,
            ccTextSize = CcTextSize.LARGE
        )
        val (afterLandscapeReset, landscapeChanged) = AuraCcAndPlaybackSupport.resetCcOrientationTransformState(
            cur = customizedBoth,
            isLandscape = true
        )
        assertTrue(landscapeChanged)
        assertEquals(DEFAULT_CC_LANDSCAPE_POS_X, afterLandscapeReset.ccPosXLandscape, 0.001f)
        assertEquals(DEFAULT_CC_LANDSCAPE_POS_Y, afterLandscapeReset.ccPosYLandscape, 0.001f)
        assertEquals(VoiceSubtitleEngine.DEFAULT_CC_TEXT_SCALE, afterLandscapeReset.ccTextScale, 0.001f)
        assertEquals(0.30f, afterLandscapeReset.ccPosX, 0.001f)
        assertEquals(0.55f, afterLandscapeReset.ccPosY, 0.001f)

        val (afterPortraitReset, portraitChanged) = AuraCcAndPlaybackSupport.resetCcOrientationTransformState(
            cur = customizedBoth,
            isLandscape = false
        )
        assertTrue(portraitChanged)
        assertEquals(VoiceSubtitleEngine.DEFAULT_CC_POS_X, afterPortraitReset.ccPosX, 0.001f)
        assertEquals(VoiceSubtitleEngine.DEFAULT_CC_POS_Y, afterPortraitReset.ccPosY, 0.001f)
        assertEquals(0.72f, afterPortraitReset.ccPosXLandscape, 0.001f)
        assertEquals(0.66f, afterPortraitReset.ccPosYLandscape, 0.001f)

        val (_, noopLandscape) = AuraCcAndPlaybackSupport.resetCcOrientationTransformState(
            cur = defaults,
            isLandscape = true
        )
        assertFalse(noopLandscape)
    }

    @Test
    fun wifiTurboController_preservesLockDuringConfigChange() {
        assertFalse(WifiTurboController.shouldReleaseOnActivityDestroy(isChangingConfigurations = true))
        assertTrue(WifiTurboController.shouldReleaseOnActivityDestroy(isChangingConfigurations = false))
    }

    @Test
    fun applyCcEditorDraft_omittedOptionalArgsPreserveCurrentAtomicValues() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val repo = AuraRepository(context, accountKey = "cc_atomic_v238_${System.nanoTime()}")
        repo.saveVaultState(PersistedVaultState())
        val vm = AuraViewModel(repo)

        vm.applyCcEditorDraft(
            style = CcStyle.CINEMA,
            x = 0.40f,
            y = 0.70f,
            scale = 1.15f,
            bgOpacity = 0.35f,
            landscapeX = 0.62f,
            landscapeY = 0.84f
        )
        // Updating style/position without optional args must keep existing opacity & landscape values
        vm.applyCcEditorDraft(
            style = CcStyle.HIGH_CONTRAST,
            x = 0.48f,
            y = 0.68f,
            scale = 1.20f
        )
        assertEquals(CcStyle.HIGH_CONTRAST, vm.uiState.value.ccStyle)
        assertEquals(0.48f, vm.uiState.value.ccPosX, 0.001f)
        assertEquals(0.68f, vm.uiState.value.ccPosY, 0.001f)
        assertEquals(0.35f, vm.uiState.value.ccBgOpacity, 0.001f)
        assertEquals(0.62f, vm.uiState.value.ccPosXLandscape, 0.001f)
        assertEquals(0.84f, vm.uiState.value.ccPosYLandscape, 0.001f)
    }

    @Test
    fun externalAdLaunchFlow_tracksLaunchRollbackAndHostResumeForPipSuppression() {
        val ads = com.aurastream.app.data.AuraAdsManager
        ads.resetForTesting()
        try {
            ads.testAdsEnabledOverride = true
            assertFalse(ads.isExternalAdLaunchActiveFlow.value)

            // Failed launch rolls back flow to false
            ads.testExternalBrowserLauncherOverride = { false }
            assertFalse(ads.openExternalAdUrl(rawUrl = "https://example.com/offer", nowMs = 10_000L))
            assertFalse(ads.isExternalAdLaunchActiveFlow.value)

            // Successful launch marks flow true until host resumes
            ads.testExternalBrowserLauncherOverride = { true }
            assertTrue(ads.openExternalAdUrl(rawUrl = "https://example.com/offer", nowMs = 20_000L))
            assertTrue(ads.isExternalAdLaunchActiveFlow.value)

            ads.onHostActivityResumed(activity = null, nowMs = 21_000L)
            // Without an activity or pending forced session, flow remains true until activity resumes or reset
            val activity = org.robolectric.Robolectric.buildActivity(android.app.Activity::class.java).get()
            ads.onHostActivityResumed(activity = activity, nowMs = 22_000L)
            assertFalse(ads.isExternalAdLaunchActiveFlow.value)
        } finally {
            ads.resetForTesting()
        }
    }

    @Test
    fun applyCloudUserSettings_ignoresNonFinitePlaybackSpeed() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val repo = AuraRepository(context, accountKey = "cloud_nan_speed_v240_${System.nanoTime()}")
        repo.saveVaultState(PersistedVaultState())
        val vm = AuraViewModel(repo)
        vm.setPlaybackSpeed(1.5f)
        vm.lastLocalSettingsEditMs = 0L

        vm.applyCloudUserSettings(
            context,
            CloudUserSettings(
                uid = "user_nan",
                playbackSpeed = Double.NaN
            )
        )
        assertTrue("playbackSpeed must stay finite", vm.uiState.value.playbackSpeed.isFinite())
        assertEquals(1.5f, vm.uiState.value.playbackSpeed, 0.001f)
    }
}

