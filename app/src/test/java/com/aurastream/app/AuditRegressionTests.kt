package com.aurastream.app

import android.content.ComponentCallbacks2
import com.aurastream.app.data.AdProvider
import com.aurastream.app.data.AppUpdater
import com.aurastream.app.data.AuraAdsManager
import com.aurastream.app.data.GeminiKeyPoolState
import com.aurastream.app.data.GeminiKeySlot
import com.aurastream.app.data.GeminiKeyStatus
import com.aurastream.app.data.LocalAccountStore
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Regression tests for v0.1.154 system & logic audit fixes.
 * This App Created by AAA. All rights reserved.
 */
class AuditRegressionTests {

    @After
    fun tearDown() {
        AuraAdsManager.resetForTesting()
    }

    @Test
    @Suppress("DEPRECATION")
    fun trimMemoryAction_distinguishesUiHiddenGentleTrimFromFullClear() {
        // Switching apps / minimizing triggers TRIM_MEMORY_UI_HIDDEN (20) — must gently trim, NOT wipe all caches.
        assertEquals(
            TrimMemoryAction.GENTLE_TRIM,
            resolveTrimMemoryAction(ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN)
        )
        assertEquals(
            TrimMemoryAction.GENTLE_TRIM,
            resolveTrimMemoryAction(ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW)
        )
        assertEquals(
            TrimMemoryAction.FULL_CLEAR,
            resolveTrimMemoryAction(ComponentCallbacks2.TRIM_MEMORY_RUNNING_CRITICAL)
        )
        assertEquals(
            TrimMemoryAction.FULL_CLEAR,
            resolveTrimMemoryAction(ComponentCallbacks2.TRIM_MEMORY_BACKGROUND)
        )
        assertEquals(
            TrimMemoryAction.FULL_CLEAR,
            resolveTrimMemoryAction(ComponentCallbacks2.TRIM_MEMORY_COMPLETE)
        )
        assertEquals(
            TrimMemoryAction.NONE,
            resolveTrimMemoryAction(ComponentCallbacks2.TRIM_MEMORY_RUNNING_MODERATE)
        )
    }

    @Test
    fun appUpdater_rejectsPublicR2ManifestForPersonalEdition_acceptsForPublicEdition() {
        val r2PublicJson = """
            {
              "version": "9.9.9",
              "channel": "public",
              "filename": "AuraStream_v9.9.9_public_ads_release.apk",
              "size_bytes": 29800000
            }
        """.trimIndent()

        val forPersonal = AppUpdater.parseLatestReleaseJson(
            jsonText = r2PublicJson,
            currentVersion = "0.1.154",
            isPublicEdition = false
        )
        assertNull("Personal Edition must never download a Public-channel R2 APK", forPersonal)

        val forPublic = AppUpdater.parseLatestReleaseJson(
            jsonText = r2PublicJson,
            currentVersion = "0.1.154",
            isPublicEdition = true
        )
        assertNotNull("Public Edition should accept Public-channel R2 manifest", forPublic)
        assertEquals(AppUpdater.CLOUDFLARE_R2_FALLBACK_APK_URL, forPublic?.downloadUrl)
    }

    @Test
    fun appUpdater_rejectsPersonalOnlyManifestForPublicEdition() {
        val personalOnlyJson = """
            {
              "version": "9.9.9",
              "channel": "personal",
              "filename": "AuraStream_v9.9.9_personal_release.apk",
              "download_url": "https://example.com/AuraStream_v9.9.9_personal_release.apk"
            }
        """.trimIndent()

        val forPublic = AppUpdater.parseLatestReleaseJson(
            jsonText = personalOnlyJson,
            currentVersion = "0.1.154",
            isPublicEdition = true
        )
        assertNull("Public Edition must never download a Personal-only APK manifest", forPublic)

        val forPersonal = AppUpdater.parseLatestReleaseJson(
            jsonText = personalOnlyJson,
            currentVersion = "0.1.154",
            isPublicEdition = false
        )
        assertNotNull(forPersonal)
    }

    @Test
    fun geminiKeyPoolState_autoRecoversExpiredCooldownSlot() {
        val now = 2_000_000L
        val expiredVerifiedSlot = GeminiKeySlot(
            rawKey = "AIzaTestKey1234567890123456789012345",
            maskedKey = "AIza...2345",
            status = GeminiKeyStatus.COOLDOWN_AMBER,
            cooldownUntilMs = now - 5_000L,
            lastVerifiedAtMs = now - 60_000L
        )
        val activeCoolingSlot = GeminiKeySlot(
            rawKey = "AIzaTestKey9999999999999999999999999",
            maskedKey = "AIza...9999",
            status = GeminiKeyStatus.COOLDOWN_AMBER,
            cooldownUntilMs = now + 30_000L,
            lastVerifiedAtMs = now - 60_000L
        )

        assertEquals(GeminiKeyStatus.ACTIVE_GREEN, expiredVerifiedSlot.effectiveStatus(now))
        assertEquals(GeminiKeyStatus.COOLDOWN_AMBER, activeCoolingSlot.effectiveStatus(now))

        val recoveredPool = GeminiKeyPoolState(slots = listOf(expiredVerifiedSlot))
        assertEquals(GeminiKeyStatus.ACTIVE_GREEN, recoveredPool.overallStatusAt(now))
        assertEquals(1, recoveredPool.activeGreenCountAt(now))

        val coolingPool = GeminiKeyPoolState(slots = listOf(activeCoolingSlot))
        assertEquals(GeminiKeyStatus.COOLDOWN_AMBER, coolingPool.overallStatusAt(now))
        assertEquals(0, coolingPool.activeGreenCountAt(now))
    }

    @Test
    fun adsManager_rollsBackDebounceOnFailedLaunchAndHandlesClockSkew() {
        AuraAdsManager.testAdsEnabledOverride = true
        AuraAdsManager.testAdsterraSmartlinkUrlOverride = "https://primary.example.com/offer"
        AuraAdsManager.testAdsterraBackupSmartlinkUrlOverride = "https://backup.example.com/offer"

        val attempted = mutableListOf<String>()
        AuraAdsManager.testExternalBrowserLauncherOverride = { url ->
            attempted.add(url)
            url.contains("backup.example.com")
        }

        val launched = AuraAdsManager.openNextSmartlinkWithFailover(context = null, nowMs = 10_000L)
        assertTrue("Failover must immediately succeed on backup URL without being debounced", launched)
        assertEquals(2, attempted.size)

        // Backwards clock skew must clear stale provider cooldown rather than locking it out forever.
        AuraAdsManager.recordProviderFailure(AdProvider.ADSTERRA_BANNER, nowMs = 500_000L)
        assertTrue(AuraAdsManager.isProviderCoolingDown(AdProvider.ADSTERRA_BANNER, nowMs = 505_000L))
        assertFalse(
            "Backwards clock jump should clear stale future failure timestamp",
            AuraAdsManager.isProviderCoolingDown(AdProvider.ADSTERRA_BANNER, nowMs = 100_000L)
        )
    }

    @Test
    fun localAccountStore_normalizeEmailIsCaseInsensitive() {
        assertEquals("viewer@example.com", LocalAccountStore.normalizeEmail("  Viewer@Example.COM "))
        assertTrue(LocalAccountStore.isValidEmail("Viewer@Example.COM"))
    }

    @Test
    fun hybridDramaTranslator_stripsHangulAndKanaAndAppliesSmartTitleCase() {
        val cleanedTitle = com.aurastream.app.data.HybridDramaTranslator.sanitizeOutput(
            com.aurastream.app.data.TranslationFieldKind.TITLE,
            "secret marriage with the CEO总裁 사랑 ドラマ"
        )
        assertEquals("Secret Marriage with the CEO", cleanedTitle)

        val cleanedTag = com.aurastream.app.data.HybridDramaTranslator.sanitizeOutput(
            com.aurastream.app.data.TranslationFieldKind.TAG,
            "revenge and romance 复仇"
        )
        assertEquals("Revenge and Romance", cleanedTag)
    }

    @Test
    fun hybridDramaTranslator_expandsEnglishSearchToChineseKeywordsOffline() {
        val keywords = com.aurastream.app.data.HybridDramaTranslator.expandEnglishSearchLocally(
            "flash marriage billionaire",
            limit = 3
        )
        assertTrue("Expected offline Chinese keywords for flash marriage billionaire", keywords.isNotEmpty())
        assertTrue(keywords.any { it in setOf("总裁", "霸总", "首富", "闪婚", "先婚后爱") })
    }

    @Test
    fun offlineVoiceDubber_condensesVerboseEnglishLineToFitActorLipWindow() {
        val verbose = "I am going to tell you that you cannot do not hide what is happening at this very moment!"
        val condensed = com.aurastream.app.data.OfflineVoiceDubber.condenseEnglishLineForDubWindow(
            text = verbose,
            windowMs = 1_500L
        )
        assertTrue("Condensed dub line should be shorter than verbose original", condensed.length < verbose.length)
        assertTrue(condensed.contains("I'll") && condensed.contains("can't") && condensed.contains("right now"))
    }

    @Test
    fun localTasteRanker_appliesCreatorAffinityAndDiversifiesConsecutiveGenreStreaks() {
        val cards = listOf(
            com.aurastream.app.data.VideoCard(id = 1, title = "CEO 1", cover = "", author = com.aurastream.app.data.Author(1, "StudioA"), tags = listOf("CEO")),
            com.aurastream.app.data.VideoCard(id = 2, title = "CEO 2", cover = "", author = com.aurastream.app.data.Author(1, "StudioA"), tags = listOf("CEO")),
            com.aurastream.app.data.VideoCard(id = 3, title = "CEO 3", cover = "", author = com.aurastream.app.data.Author(2, "StudioB"), tags = listOf("CEO")),
            com.aurastream.app.data.VideoCard(id = 4, title = "Revenge 1", cover = "", author = com.aurastream.app.data.Author(1, "StudioA"), tags = listOf("Revenge"))
        )
        val known = cards.associateBy { it.id }
        val ranked = com.aurastream.app.data.LocalTasteRanker.rankForYou(
            catalog = cards,
            favIds = setOf(1),
            likeIds = emptySet(),
            history = emptyList(),
            knownVideos = known,
            watchLaterIds = setOf(4)
        )
        assertEquals(4, ranked.size)
        val firstThreePrimaryTags = ranked.take(3).mapNotNull { it.tags.firstOrNull() }
        assertTrue(
            "Top 3 recommendations should include genre diversity when available",
            firstThreePrimaryTags.distinct().size >= 2
        )
    }

    @Test
    fun dubAudioTimelineProcessor_seriesVoiceProfileMaintainsConsistentCharacterRolesAcrossEpisodes() {
        com.aurastream.app.data.DubAudioTimelineProcessor.clearSeriesVoiceProfilesForTesting()
        val tempDir = kotlin.io.path.createTempDirectory("aura_voice_profile_test").toFile()
        try {
            val videoId = 777
            // Episode 1 learns that F1 is around 192 Hz, F2 is around 242 Hz, M1 is around 118 Hz, M3 is around 94 Hz
            val saved = com.aurastream.app.data.DubAudioTimelineProcessor.updateSeriesVoiceProfile(
                videoId = videoId,
                rolePitchSamplesHz = mapOf(
                    "F1" to listOf(190.0, 192.0, 194.0),
                    "F2" to listOf(240.0, 242.0, 245.0),
                    "M1" to listOf(116.0, 118.0, 120.0),
                    "M3" to listOf(92.0, 94.0, 96.0)
                ),
                mediaDir = tempDir
            )
            assertNotNull(saved)

            // Episode 2 female lead speaking at 196 Hz must snap to F1 even if heuristic fallback suggested F2
            val resolvedFemaleLead = com.aurastream.app.data.DubAudioTimelineProcessor.resolveCharacterConsistentSpeaker(
                videoId = videoId,
                gender = "F",
                medianF0Hz = 196.0,
                energyRatio = 1.35f,
                fallbackSpeaker = "F2"
            )
            assertEquals("F1", resolvedFemaleLead)

            // Episode 2 deep-voiced male character at 96 Hz must snap to M3 even if fallback suggested M1
            val resolvedMaleElder = com.aurastream.app.data.DubAudioTimelineProcessor.resolveCharacterConsistentSpeaker(
                videoId = videoId,
                gender = "M",
                medianF0Hz = 96.0,
                energyRatio = 1.0f,
                fallbackSpeaker = "M1"
            )
            assertEquals("M3", resolvedMaleElder)

            // Verify disk persistence & reload across sessions
            com.aurastream.app.data.DubAudioTimelineProcessor.clearSeriesVoiceProfilesForTesting()
            assertNull(com.aurastream.app.data.DubAudioTimelineProcessor.getSeriesVoiceProfile(videoId))
            val reloaded = com.aurastream.app.data.DubAudioTimelineProcessor.loadSeriesVoiceProfileFromDisk(tempDir, videoId)
            assertNotNull(reloaded)
            assertEquals(192.0, reloaded!!.roleCentroidsHz["F1"] ?: 0.0, 1.0)
        } finally {
            runCatching { tempDir.deleteRecursively() }
            com.aurastream.app.data.DubAudioTimelineProcessor.clearSeriesVoiceProfilesForTesting()
        }
    }

    @Test
    fun hybridDramaTranslator_generatesStorySoFarRecapWithAiHookAndDeterministicOfflineFallback() = kotlinx.coroutines.runBlocking {
        com.aurastream.app.data.HybridDramaTranslator.clearStoryRecapCacheForTesting()
        try {
            // 1. Offline deterministic recap when no cloud hook is active
            com.aurastream.app.data.HybridDramaTranslator.testStoryRecapOverride = null
            val offlineRecap = com.aurastream.app.data.HybridDramaTranslator.generateStorySoFarRecap(
                videoId = 501,
                title = "Secret Billionaire Bride",
                description = "A hidden heiress conceal her identity after a contract marriage.",
                tags = listOf("Romance", "CEO"),
                currentEp = 8,
                totalEpisodes = 24,
                watchedEpisodes = listOf(1, 2, 3, 4, 5, 6, 7),
                dialogueSample = "You never knew who signed that contract."
            )
            assertTrue("Offline recap should mention Episode 8", offlineRecap.contains("Episode 8"))
            assertFalse("Offline recap must contain zero CJK characters", com.aurastream.app.data.DramaTranslator.containsCjk(offlineRecap))

            // 2. Cloud/AI override hook with automatic CJK & emoji sanitization
            com.aurastream.app.data.HybridDramaTranslator.clearStoryRecapCacheForTesting()
            com.aurastream.app.data.HybridDramaTranslator.testStoryRecapOverride = { _, title, ep ->
                "Entering Episode $ep of $title, the hidden contract is finally exposed 霸总."
            }
            val aiRecap = com.aurastream.app.data.HybridDramaTranslator.generateStorySoFarRecap(
                videoId = 502,
                title = "Flash Marriage CEO",
                description = "",
                tags = listOf("CEO"),
                currentEp = 5,
                totalEpisodes = 20,
                watchedEpisodes = listOf(1, 2, 3, 4)
            )
            assertTrue(aiRecap.contains("Entering Episode 5 of Flash Marriage CEO"))
            assertFalse(com.aurastream.app.data.DramaTranslator.containsCjk(aiRecap))
        } finally {
            com.aurastream.app.data.HybridDramaTranslator.testStoryRecapOverride = null
            com.aurastream.app.data.HybridDramaTranslator.clearStoryRecapCacheForTesting()
        }
    }

    @Test
    fun episodePrebufferManager_scalesTtsConcurrencyAndBackgroundDubForBatteryAndNetwork() {
        val prevTurbo = com.aurastream.app.data.AuraApiClient.wifiTurboMode
        try {
            com.aurastream.app.data.AuraApiClient.wifiTurboMode = true
            // Battery saver active -> concurrency scales down to 1 and background next-EP dub is paused
            assertEquals(
                1,
                com.aurastream.app.data.EpisodePrebufferManager.recommendedTtsConcurrency(
                    context = null,
                    isLowRam = false,
                    batterySaverOverride = true,
                    meteredCellularOverride = false
                )
            )
            assertFalse(
                com.aurastream.app.data.EpisodePrebufferManager.allowBackgroundNextEpDub(
                    context = null,
                    batterySaverOverride = true
                )
            )

            // Unmetered Wi-Fi + Wi-Fi Turbo + normal RAM + Battery Saver off -> concurrency scales up to 3
            assertEquals(
                3,
                com.aurastream.app.data.EpisodePrebufferManager.recommendedTtsConcurrency(
                    context = null,
                    isLowRam = false,
                    batterySaverOverride = false,
                    meteredCellularOverride = false
                )
            )
            assertTrue(
                com.aurastream.app.data.EpisodePrebufferManager.allowBackgroundNextEpDub(
                    context = null,
                    batterySaverOverride = false
                )
            )

            // Metered cellular -> concurrency stays at balanced 2
            assertEquals(
                2,
                com.aurastream.app.data.EpisodePrebufferManager.recommendedTtsConcurrency(
                    context = null,
                    isLowRam = false,
                    batterySaverOverride = false,
                    meteredCellularOverride = true
                )
            )
        } finally {
            com.aurastream.app.data.AuraApiClient.wifiTurboMode = prevTurbo
        }
    }
}
