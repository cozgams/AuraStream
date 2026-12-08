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

    @Test
    fun dubAudioTimelineProcessor_alignLinesWithSeriesVoiceProfileAndCleanupWorksAcrossEngines() {
        com.aurastream.app.data.DubAudioTimelineProcessor.clearSeriesVoiceProfilesForTesting()
        val tempDir = kotlin.io.path.createTempDirectory("aura_voice_align_test").toFile()
        try {
            val videoId = 808
            // Pre-seed series voice profile where F1 is 190 Hz and F2 is 250 Hz
            com.aurastream.app.data.DubAudioTimelineProcessor.updateSeriesVoiceProfile(
                videoId = videoId,
                rolePitchSamplesHz = mapOf(
                    "F1" to listOf(190.0),
                    "F2" to listOf(250.0),
                    "M1" to listOf(120.0),
                    "M3" to listOf(92.0)
                ),
                mediaDir = tempDir
            )
            val profileFile = java.io.File(tempDir, "series_voice_profile_$videoId.json")
            assertTrue("Series voice profile JSON must exist on disk", profileFile.exists())

            // Synthesize 2 seconds of 24kHz PCM where 0.2s..1.4s is a 190 Hz harmonic signal (F1 character)
            val sampleRate = com.aurastream.app.data.DubAudioTimelineProcessor.OUTPUT_SAMPLE_RATE
            val pcm = ShortArray(sampleRate * 2)
            val startIdx = (sampleRate * 0.2).toInt()
            val endIdx = (sampleRate * 1.4).toInt()
            for (i in startIdx until endIdx) {
                val t = i.toDouble() / sampleRate.toDouble()
                val s = (kotlin.math.sin(2.0 * Math.PI * 190.0 * t) * 7500.0 +
                    kotlin.math.sin(2.0 * Math.PI * 380.0 * t) * 2800.0).toInt()
                pcm[i] = s.coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt()).toShort()
            }

            val dummyChunkFile = java.io.File(tempDir, "chunk0.wav").apply { writeBytes(ByteArray(64)) }
            val chunk = com.aurastream.app.data.DubAudioTimelineProcessor.TimelineAudioChunk(
                file = dummyChunkFile,
                mimeType = "audio/wav",
                startMs = 0L,
                durationMs = 2_000L,
                cachedPcm24k = pcm
            )
            val extracted = com.aurastream.app.data.DubAudioTimelineProcessor.ExtractedAudioChunks(
                chunks = listOf(chunk),
                totalDurationMs = 2_000L
            )

            // Cloud LLM mistakenly labeled the 190 Hz female lead as F2; alignLinesWithSeriesVoiceProfile must snap it back to F1
            val rawCloudLines = listOf(
                com.aurastream.app.data.DubLine(
                    startMs = 200L,
                    endMs = 1400L,
                    speaker = "F2",
                    emotion = "neutral",
                    text = "I have been waiting for you."
                )
            )
            val aligned = com.aurastream.app.data.DubAudioTimelineProcessor.alignLinesWithSeriesVoiceProfile(
                lines = rawCloudLines,
                extracted = extracted,
                tempDir = tempDir,
                videoId = videoId,
                mediaDir = tempDir
            )
            assertEquals("F1", aligned.first().speaker)

            // Deleting the series must remove both in-memory entry and disk JSON file
            com.aurastream.app.data.DubAudioTimelineProcessor.removeSeriesVoiceProfile(videoId, tempDir)
            assertNull(com.aurastream.app.data.DubAudioTimelineProcessor.getSeriesVoiceProfile(videoId))
            assertFalse("Deleted series profile JSON must be removed from disk", profileFile.exists())
        } finally {
            runCatching { tempDir.deleteRecursively() }
            com.aurastream.app.data.DubAudioTimelineProcessor.clearSeriesVoiceProfilesForTesting()
        }
    }

    @Test
    fun offlineVoiceDubber_anchorChunkLinesScalesSecondsAndShiftsCollidingLinesAcrossFullTimeline() {
        val singleSecLine = listOf(
            com.aurastream.app.data.DubLine(startMs = 12L, endMs = 18L, text = "Stay behind me now.", speaker = "M1", emotion = "neutral")
        )
        val anchoredSingle = com.aurastream.app.data.OfflineVoiceDubber.anchorChunkLines(
            rawLines = singleSecLine,
            chunkStartMs = 45_000L,
            chunkDurationMs = 45_000L
        )
        assertEquals(1, anchoredSingle.size)
        assertEquals(57_000L, anchoredSingle.first().startMs)
        assertEquals(63_000L, anchoredSingle.first().endMs)

        // Even when a model returns endMs = 50 on a 45s chunk in seconds, it must scale by * 1000L
        val multiSecLines = listOf(
            com.aurastream.app.data.DubLine(startMs = 2L, endMs = 6L, text = "First line at two seconds.", speaker = "F1", emotion = "neutral"),
            com.aurastream.app.data.DubLine(startMs = 44L, endMs = 50L, text = "Final line at forty four seconds.", speaker = "M1", emotion = "angry")
        )
        val anchoredMulti = com.aurastream.app.data.OfflineVoiceDubber.anchorChunkLines(
            rawLines = multiSecLines,
            chunkStartMs = 0L,
            chunkDurationMs = 45_000L
        )
        assertEquals(2_000L, anchoredMulti[0].startMs)
        assertEquals(44_000L, anchoredMulti[1].startMs)

        // Colliding timestamps must shift forward sequentially rather than stacking at t=0
        val colliding = listOf(
            com.aurastream.app.data.DubLine(startMs = 100L, endMs = 1_500L, text = "First spoken turn.", speaker = "F1"),
            com.aurastream.app.data.DubLine(startMs = 120L, endMs = 1_600L, text = "Second spoken turn.", speaker = "M1"),
            com.aurastream.app.data.DubLine(startMs = 140L, endMs = 1_700L, text = "Third spoken turn.", speaker = "F1")
        )
        val normalized = com.aurastream.app.data.OfflineVoiceDubber.normalizeDubLines(colliding)
        assertEquals(3, normalized.size)
        assertTrue(normalized[1].startMs > normalized[0].endMs)
        assertTrue(normalized[2].startMs > normalized[1].endMs)
    }

    @Test
    fun auraRepository_preservesGlobalGeminiKeysAcrossAccountSwitchesAndResetsStaleBaseLine() {
        val prefs = AuraPlatformFeatureTests.InMemorySharedPreferences()
        val guestRepo = com.aurastream.app.data.AuraRepository(
            context = null,
            prefs = prefs,
            mediaDirOverride = null,
            accountKey = "default"
        )
        val sampleKey = "AIza" + "SyTestKeyPoolPersistence1234567890"
        guestRepo.saveVaultState(
            com.aurastream.app.data.PersistedVaultState(
                userGeminiApiKey = sampleKey,
                userGeminiApiKeys = listOf(sampleKey),
                autoLine = true,
                customBaseLineUrl = "invalid-non-http-url"
            )
        )
        val loadedGuest = guestRepo.loadVaultState(verifyOfflineFiles = false)
        assertEquals(com.aurastream.app.data.AuraApiClient.DEFAULT_BASE_URL, loadedGuest.customBaseLineUrl)
        assertEquals(listOf(sampleKey), loadedGuest.userGeminiApiKeys)

        // Switching to a brand-new Google account uid must automatically inherit the device's saved API key pool
        val googleAccountRepo = com.aurastream.app.data.AuraRepository(
            context = null,
            prefs = prefs,
            mediaDirOverride = null,
            accountKey = "google_uid_998877"
        )
        val loadedAccount = googleAccountRepo.loadVaultState(verifyOfflineFiles = false)
        assertEquals(sampleKey, loadedAccount.userGeminiApiKey)
        assertEquals(listOf(sampleKey), loadedAccount.userGeminiApiKeys)
        assertTrue(loadedAccount.apiKeyPromptDismissed)

        // Explicit key clear removes global backup
        googleAccountRepo.setGlobalGeminiKeys(emptyList())
        assertTrue(googleAccountRepo.loadGlobalGeminiKeys().isEmpty())
    }

    @Test
    fun dramaTranslator_resolvesRedoOfHealerCleanlyAndThrottlesDownloadWorkersDuringLivePlayback() {
        assertEquals(
            "Redo of Healer",
            com.aurastream.app.data.DramaTranslator.formatDramaTitle("回复术士的重启人生")
        )
        assertEquals(
            "Redo of Healer",
            com.aurastream.app.data.DramaTranslator.formatDramaTitle("回复术士")
        )

        try {
            com.aurastream.app.data.AuraApiClient.isLivePlaybackActive = true
            assertEquals(2, com.aurastream.app.data.AuraApiClient.resolveHlsWorkerPermits(isLowRam = false, turbo = true))
            assertEquals(2, com.aurastream.app.data.AuraApiClient.resolveMp4ParallelParts(12L * 1024L * 1024L, isLowRam = false, turbo = true))
        } finally {
            com.aurastream.app.data.AuraApiClient.isLivePlaybackActive = false
        }
        assertEquals(8, com.aurastream.app.data.AuraApiClient.resolveHlsWorkerPermits(isLowRam = false, turbo = true))
    }

    @Test
    fun v158Audit_ttsCacheRejectsFormant_aqKeyDoesNotPrematurelyBanTts_longEpisodeFallbackAndForegroundBackoff() {
        // 1. Robotic formant fallback PCM must never be cached into ttsPhrasePcmCache
        assertFalse(
            com.aurastream.app.data.OfflineVoiceDubber.shouldCacheOfflineSynthesizedPcm(
                fromRealTtsEngine = false,
                pcm = shortArrayOf(120, -120, 240)
            )
        )
        assertTrue(
            com.aurastream.app.data.OfflineVoiceDubber.shouldCacheOfflineSynthesizedPcm(
                fromRealTtsEngine = true,
                pcm = shortArrayOf(120, -120, 240)
            )
        )
        assertFalse(
            com.aurastream.app.data.OfflineVoiceDubber.shouldCacheOfflineSynthesizedPcm(
                fromRealTtsEngine = true,
                pcm = ShortArray(0)
            )
        )

        // 2. Modern AQ. key 404 on GEMINI_API_BASE must NOT prematurely ban MODEL_TTS before Vertex Express fallback
        val sampleAqKey = "AQ." + "Ab8RN6TestVertexExpressKey123456789"
        val sampleClassicKey = "AIza" + "SyClassicGeminiKey1234567890"
        assertFalse(
            com.aurastream.app.data.AuraGeminiKeyManager.shouldMarkTtsModelUnavailableOnError(
                apiKey = sampleAqKey,
                apiBaseUrl = "https://generativelanguage.googleapis.com/v1beta/models",
                statusCode = 404,
                responseBody = """{"error":{"message":"Model not found"}}"""
            )
        )
        assertTrue(
            com.aurastream.app.data.AuraGeminiKeyManager.shouldMarkTtsModelUnavailableOnError(
                apiKey = sampleAqKey,
                apiBaseUrl = "https://aiplatform.googleapis.com/v1beta1/publishers/google/models",
                statusCode = 404,
                responseBody = """{"error":{"message":"Model not found"}}"""
            )
        )
        assertTrue(
            com.aurastream.app.data.AuraGeminiKeyManager.shouldMarkTtsModelUnavailableOnError(
                apiKey = sampleClassicKey,
                apiBaseUrl = "https://generativelanguage.googleapis.com/v1beta/models",
                statusCode = 404,
                responseBody = """{"error":{"message":"Model not found"}}"""
            )
        )

        // 3. Legacy broken offline dub engine strings must always be rejected
        assertTrue(
            com.aurastream.app.data.OfflineVoiceDubber.isLegacyBrokenOfflineDub(
                com.aurastream.app.data.DubMeta(1, 1, 10_000L, 1, 1, "Offline Neural NMT + Multi-Voice", 1L)
            )
        )
        assertFalse(
            com.aurastream.app.data.OfflineVoiceDubber.isLegacyBrokenOfflineDub(
                com.aurastream.app.data.DubMeta(1, 1, 10_000L, 1, 1, "Gemini AI Multi-Voice", 1L)
            )
        )

        // 4. DownloadForegroundService start backoff prevents 1.1s ForegroundServiceStartNotAllowedException spam
        assertTrue(
            com.aurastream.app.data.DownloadForegroundService.shouldAttemptForegroundStart(
                isServiceRunning = false,
                pendingForegroundStart = false,
                nowMs = 100_000L,
                lastFailureMs = 0L
            )
        )
        assertFalse(
            com.aurastream.app.data.DownloadForegroundService.shouldAttemptForegroundStart(
                isServiceRunning = false,
                pendingForegroundStart = false,
                nowMs = 105_000L,
                lastFailureMs = 100_000L
            )
        )
        assertTrue(
            com.aurastream.app.data.DownloadForegroundService.shouldAttemptForegroundStart(
                isServiceRunning = false,
                pendingForegroundStart = false,
                nowMs = 116_000L,
                lastFailureMs = 100_000L
            )
        )
    }

    @Test
    fun v159Audit_firestoreNotFoundSubtitleCueCapacityAndSmoothBufferBudgets() = kotlinx.coroutines.runBlocking {
        // 1. Firestore NOT_FOUND detector matches NOT_FOUND / missing doc errors and ignores PERMISSION_DENIED
        val notFoundEx = com.google.firebase.firestore.FirebaseFirestoreException(
            "No document to update: users/u1",
            com.google.firebase.firestore.FirebaseFirestoreException.Code.NOT_FOUND
        )
        val permDeniedEx = com.google.firebase.firestore.FirebaseFirestoreException(
            "Missing or insufficient permissions",
            com.google.firebase.firestore.FirebaseFirestoreException.Code.PERMISSION_DENIED
        )
        assertTrue(com.aurastream.app.data.AuraCloudSyncRepository.isFirestoreNotFound(notFoundEx))
        assertTrue(
            com.aurastream.app.data.AuraCloudSyncRepository.isFirestoreNotFound(
                RuntimeException("wrapped", notFoundEx)
            )
        )
        assertFalse(com.aurastream.app.data.AuraCloudSyncRepository.isFirestoreNotFound(permDeniedEx))

        // 2. Subtitle dubbing supports full-length 24-minute anime episodes (> 150 cues, no 120-cue cutoff)
        assertTrue(
            "Subtitle dub cue capacity must support full-length anime episodes",
            com.aurastream.app.data.OfflineVoiceDubber.MAX_SUBTITLE_DUB_CUES >= 400
        )
        val longCues = (1..220).map { idx ->
            com.aurastream.app.data.SubtitleCue(
                startMs = idx * 4_000L,
                endMs = idx * 4_000L + 3_200L,
                text = "Line number $idx continues the full episode dialogue cleanly."
            )
        }
        val dubbedLines = com.aurastream.app.data.OfflineVoiceDubber.buildDubLinesFromSubtitleCues(cues = longCues)
        assertTrue("Dubbed lines should exceed the old 120-cue ceiling", dubbedLines.size >= 200)
        assertTrue("Last dubbed line should extend near the end of the episode", dubbedLines.last().endMs >= 800_000L)

        // 3. Steady-state ExoPlayer buffer budgets provide smooth headroom while keeping 500ms fast start
        val lowRam = com.aurastream.app.data.DeviceMemoryProfile.buildBudget(isLowRamFlag = true, totalRamMb = 3072L)
        assertTrue(lowRam.playerMinBufferMs >= 8_000)
        assertTrue(lowRam.playerMaxBufferMs in 16_000..16_000)
        assertEquals(12 * 1024 * 1024, lowRam.playerTargetBufferBytes)
        assertEquals(500, lowRam.playerBufferForPlaybackMs)

        val standard = com.aurastream.app.data.DeviceMemoryProfile.buildBudget(isLowRamFlag = false, totalRamMb = 8192L)
        assertTrue(standard.playerMinBufferMs >= 12_000)
        assertTrue(standard.playerMaxBufferMs >= 30_000)
        assertEquals(500, standard.playerBufferForPlaybackMs)
    }

    @Test
    fun v160Audit_resetLineClearsTransientState() {
        com.aurastream.app.data.AuraApiClient.strictSecurity = false
        com.aurastream.app.data.AuraApiClient.setLine("http://127.0.0.1:8080", custom = true)
        assertTrue(com.aurastream.app.data.AuraApiClient.isCustomLine)
        com.aurastream.app.data.AuraApiClient.resetLine()
        assertFalse(com.aurastream.app.data.AuraApiClient.isCustomLine)
        assertEquals(com.aurastream.app.data.AuraApiClient.DEFAULT_BASE, com.aurastream.app.data.AuraApiClient.currentBase)
        assertNull(com.aurastream.app.data.AuraApiClient.lastNetworkError)
    }

    @Test
    fun v162FreeDubbing_burnedInOcrCleanerAndCueMergerWorkAccurately() {
        // 1. Watermarks, timestamps, and gibberish are rejected; real English CC passes cleanly
        assertEquals("", com.aurastream.app.data.VideoSubtitleOcrExtractor.cleanBurnedInEnglishText("DramaBox"))
        assertEquals("", com.aurastream.app.data.VideoSubtitleOcrExtractor.cleanBurnedInEnglishText("1080p"))
        assertEquals("", com.aurastream.app.data.VideoSubtitleOcrExtractor.cleanBurnedInEnglishText("12:34"))
        assertEquals("", com.aurastream.app.data.VideoSubtitleOcrExtractor.cleanBurnedInEnglishText("https://example.com"))
        assertEquals(
            "I will never forgive you for this!",
            com.aurastream.app.data.VideoSubtitleOcrExtractor.cleanBurnedInEnglishText("  | will never forgive you for this!  ")
        )

        // 2. Consecutive similar OCR frame samples merge cleanly into crisp timed SubtitleCues
        val samples = listOf(
            com.aurastream.app.data.VideoSubtitleOcrExtractor.OcrFrameSample(1_000L, "Wait, don't leave yet"),
            com.aurastream.app.data.VideoSubtitleOcrExtractor.OcrFrameSample(1_750L, "Wait, don't leave yet!"),
            com.aurastream.app.data.VideoSubtitleOcrExtractor.OcrFrameSample(2_500L, "Wait, don't leave yet!"),
            com.aurastream.app.data.VideoSubtitleOcrExtractor.OcrFrameSample(4_500L, "Everything has changed now."),
            com.aurastream.app.data.VideoSubtitleOcrExtractor.OcrFrameSample(5_250L, "Everything has changed now.")
        )
        val cues = com.aurastream.app.data.VideoSubtitleOcrExtractor.mergeOcrSamplesToCues(
            samples = samples,
            sampleStepMs = 750L,
            totalDurationMs = 10_000L
        )
        assertEquals(2, cues.size)
        assertEquals("Wait, don't leave yet!", cues[0].text)
        assertEquals(780L, cues[0].startMs)
        assertTrue(cues[0].endMs >= 3_200L)
        assertEquals("Everything has changed now.", cues[1].text)
        assertEquals(4_280L, cues[1].startMs)

        // 3. Sampling interval stays bounded cleanly for short dramas and 24-minute episodes
        assertEquals(750L, com.aurastream.app.data.VideoSubtitleOcrExtractor.chooseSampleIntervalMs(120_000L))
        assertTrue(com.aurastream.app.data.VideoSubtitleOcrExtractor.chooseSampleIntervalMs(1_500_000L) >= 1_500L)
    }

    @Test
    fun v162FreeDubbing_edgeNeuralTtsTokenVoicesSsmlAndBinaryFrameExtraction() {
        // 1. Sec-MS-GEC token is deterministic 64-character uppercase hex SHA-256
        val tokenA = com.aurastream.app.data.EdgeNeuralTtsClient.computeSecMsGecToken(1_700_000_010L)
        val tokenB = com.aurastream.app.data.EdgeNeuralTtsClient.computeSecMsGecToken(1_700_000_050L)
        assertEquals(64, tokenA.length)
        assertTrue(tokenA.all { it in '0'..'9' || it in 'A'..'F' })
        assertEquals("Timestamps in the same 5-minute window must produce the same Sec-MS-GEC token", tokenA, tokenB)

        // 2. Six distinct male/female neural voices mapped across speakers
        val voices = listOf("F1", "F2", "F3", "M1", "M2", "M3").map {
            com.aurastream.app.data.EdgeNeuralTtsClient.voiceNameForSpeaker(it)
        }.toSet()
        assertEquals(6, voices.size)

        // 3. SSML properly escapes XML entities and applies emotion prosody
        val line = com.aurastream.app.data.DubLine(
            startMs = 0L,
            endMs = 2_000L,
            speaker = "M1",
            emotion = "angry",
            text = "You & me <now>!"
        )
        val ssml = com.aurastream.app.data.EdgeNeuralTtsClient.buildSsmlPayload(line)
        assertTrue(ssml.contains("en-US-GuyNeural"))
        assertTrue(ssml.contains("You &amp; me &lt;now&gt;!"))
        assertTrue(ssml.contains("+3Hz"))

        // 4. Binary WebSocket frame extractor isolates MP3 audio payload after Path:audio header
        val header = "X-RequestId:abc\r\nContent-Type:audio/mpeg\r\nPath:audio\r\n".toByteArray(Charsets.UTF_8)
        val mp3Payload = byteArrayOf(0xFF.toByte(), 0xFB.toByte(), 0x90.toByte(), 0x44, 0x55)
        val frame = ByteArray(2 + header.size + mp3Payload.size)
        frame[0] = ((header.size shr 8) and 0xFF).toByte()
        frame[1] = (header.size and 0xFF).toByte()
        System.arraycopy(header, 0, frame, 2, header.size)
        System.arraycopy(mp3Payload, 0, frame, 2 + header.size, mp3Payload.size)
        val extracted = com.aurastream.app.data.EdgeNeuralTtsClient.extractAudioBytesFromBinaryFrame(frame)
        assertNotNull(extracted)
        org.junit.Assert.assertArrayEquals(mp3Payload, extracted)
    }

    @Test
    fun v162FreeDubbing_groqWhisperKeyFormatMaskingAndSegmentParsing() {
        val samplePrefix = "gsk" + "_"
        val fakeValidKey = samplePrefix + "ABCDEFGHIJKLMNOPQRSTUVWXYZ1234567890"
        assertTrue(com.aurastream.app.data.GroqWhisperTranslator.isValidGroqKeyFormat(fakeValidKey))
        assertFalse(com.aurastream.app.data.GroqWhisperTranslator.isValidGroqKeyFormat("short_bad_key"))
        val masked = com.aurastream.app.data.GroqWhisperTranslator.maskKey(fakeValidKey)
        assertTrue(masked.startsWith(samplePrefix))
        assertTrue(masked.endsWith("7890"))
        assertFalse(masked.contains("MNOPQ"))

        val verboseJson = """
            {
              "text": "Stop right there. I know your secret.",
              "segments": [
                {"start": 0.4, "end": 2.1, "text": "Stop right there."},
                {"start": 2.5, "end": 4.8, "text": "I know your secret."}
              ]
            }
        """.trimIndent()
        val cues = com.aurastream.app.data.GroqWhisperTranslator.parseVerboseJsonToCues(
            rawJson = verboseJson,
            chunkStartMs = 30_000L,
            chunkDurationMs = 15_000L
        )
        assertEquals(2, cues.size)
        assertTrue(cues[0].startMs in 30_398L..30_402L)
        assertTrue(cues[0].endMs in 32_098L..32_102L)
        assertEquals("Stop right there.", cues[0].text)
        assertTrue(cues[1].startMs in 32_498L..32_502L)
        assertEquals("I know your secret.", cues[1].text)
    }

    @Test
    fun v162FreeDubbing_zeroKeyBurnedInOcrAndEdgeNeuralDubbingEndToEnd() = kotlinx.coroutines.runBlocking {
        val tempRoot = java.nio.file.Files.createTempDirectory("aurastream_v162_ocr_edge_test").toFile()
        try {
            val epDir = java.io.File(tempRoot, "v777_ep1").apply { mkdirs() }
            val fakeVideo = java.io.File(epDir, "episode.mp4").apply {
                writeBytes(ByteArray(2048) { 0x11 })
            }

            // Ensure ZERO Gemini keys and ZERO Groq keys are configured
            com.aurastream.app.data.AuraGeminiKeyManager.syncKeysFromStorage("", emptyList())
            com.aurastream.app.data.GroqWhisperTranslator.resetForTests()
            com.aurastream.app.data.OfflineVoiceDubber.testScriptTranscriberOverride = null
            com.aurastream.app.data.OfflineVoiceDubber.testVoiceSynthesizerOverride = null

            com.aurastream.app.data.VideoSubtitleOcrExtractor.testOcrExtractorOverride = { _, _ ->
                listOf(
                    com.aurastream.app.data.SubtitleCue(1_000L, 2_800L, "Why did you hide the contract from me?"),
                    com.aurastream.app.data.SubtitleCue(3_400L, 5_200L, "Because I was trying to protect you!")
                )
            }
            com.aurastream.app.data.EdgeNeuralTtsClient.testSynthesizerOverride = { _ ->
                // 0.6s synthetic 24kHz PCM tone representing decoded Edge Neural speech
                ShortArray(14_400) { i -> ((kotlin.math.sin(i * 0.08) * 12000.0).toInt()).toShort() }
            }

            val result = com.aurastream.app.data.OfflineVoiceDubber.dubDownloadedEpisode(
                context = null,
                mediaDir = tempRoot,
                videoId = 777,
                epNum = 1,
                localPath = fakeVideo.absolutePath,
                forceRegenerate = true
            )
            assertTrue("Zero-key OCR + Edge Neural dubbing must succeed: ${result.exceptionOrNull()}", result.isSuccess)
            val dub = result.getOrThrow()
            assertEquals("CC OCR + Edge Neural Multi-Voice", dub.voiceEngine)
            assertEquals(2, dub.lineCount)
            assertTrue(dub.wavFile.exists() && dub.wavFile.length() > 44L)

            val meta = com.aurastream.app.data.OfflineVoiceDubber.loadSavedDubMeta(tempRoot, 777, 1)
            assertNotNull(meta)
            assertEquals("CC OCR + Edge Neural Multi-Voice", meta?.voiceEngine)
            assertTrue("Smart background ducking speechWindows must be recorded", (meta?.speechWindows?.size ?: 0) >= 1)
        } finally {
            com.aurastream.app.data.VideoSubtitleOcrExtractor.testOcrExtractorOverride = null
            com.aurastream.app.data.EdgeNeuralTtsClient.testSynthesizerOverride = null
            com.aurastream.app.data.GroqWhisperTranslator.resetForTests()
            tempRoot.deleteRecursively()
        }
    }

    @Test
    fun v163SystemUpgrades_ocrEncryptedHlsTargetsSmartProbeAndFingerprint() {
        val tempDir = java.nio.file.Files.createTempDirectory("aurastream_v163_ocr_hls_test").toFile()
        try {
            val keyFile = java.io.File(tempDir, "enc.key").apply { writeBytes(ByteArray(16) { (it + 1).toByte() }) }
            val seg0 = java.io.File(tempDir, "seg0.ts").apply { writeBytes(ByteArray(2048) { 0x22 }) }
            val seg1 = java.io.File(tempDir, "seg1.ts").apply { writeBytes(ByteArray(2048) { 0x33 }) }
            val m3u8 = java.io.File(tempDir, "index.m3u8").apply {
                writeText(
                    """
                    #EXTM3U
                    #EXT-X-VERSION:3
                    #EXT-X-MEDIA-SEQUENCE:5
                    #EXT-X-KEY:METHOD=AES-128,URI="enc.key",IV=0x0000000000000000000000000000000A
                    #EXTINF:4.500,
                    seg0.ts
                    #EXTINF:5.000,
                    seg1.ts
                    #EXT-X-ENDLIST
                    """.trimIndent()
                )
            }

            val targets = com.aurastream.app.data.VideoSubtitleOcrExtractor.resolveLocalSampleTargets(m3u8, 9_500L)
            assertEquals(2, targets.size)
            assertEquals(seg0.canonicalPath, targets[0].file.canonicalPath)
            assertEquals(keyFile.canonicalPath, targets[0].keyFile?.canonicalPath)
            assertNotNull(targets[0].ivBytes)
            assertEquals(16, targets[0].ivBytes?.size)
            assertEquals(0x0A.toByte(), targets[0].ivBytes?.get(15))
            assertEquals(4_500L, targets[1].timelineOffsetMs)
            assertEquals(seg1.canonicalPath, targets[1].file.canonicalPath)

            // 8-point mid-video smart probe timestamps (10%, 20%, 32%, 45%, 58%, 70%, 80%, 90%)
            val probes = com.aurastream.app.data.VideoSubtitleOcrExtractor.computeSmartProbeTimestampsMs(100_000L)
            assertEquals(listOf(10_000L, 20_000L, 32_000L, 45_000L, 58_000L, 70_000L, 80_000L, 90_000L), probes)

            // Perceptual luminance fingerprint distance
            val fpA = IntArray(128) { 40 }
            val fpB = IntArray(128) { 40 }
            val fpC = IntArray(128) { 120 }
            assertEquals(0f, com.aurastream.app.data.VideoSubtitleOcrExtractor.fingerprintDistance(fpA, fpB), 0.001f)
            assertTrue(com.aurastream.app.data.VideoSubtitleOcrExtractor.fingerprintDistance(fpA, fpC) > 20f)
        } finally {
            tempDir.deleteRecursively()
        }
    }

    @Test
    fun v163SystemUpgrades_groqMultiKeyPoolRotationAndCooldownRecovery() {
        val prefix = "gsk" + "_"
        val key1 = prefix + "FIRSTKEY1111111111111111111111111111"
        val key2 = prefix + "SECONDKEY222222222222222222222222222"
        com.aurastream.app.data.GroqWhisperTranslator.resetForTests()
        try {
            val added = com.aurastream.app.data.GroqWhisperTranslator.addKeys(null, "$key1\n$key2")
            assertEquals(2, added)
            assertEquals(2, com.aurastream.app.data.GroqWhisperTranslator.state.value.slots.size)

            // Round-robin rotates starting key on consecutive calls
            val order1 = com.aurastream.app.data.GroqWhisperTranslator.selectRotationOrder()
            val order2 = com.aurastream.app.data.GroqWhisperTranslator.selectRotationOrder()
            assertEquals(2, order1.size)
            assertEquals(2, order2.size)
            assertTrue(order1[0].rawKey != order2[0].rawKey)

            // Marking key1 in cooldown skips it until cooldown expires
            com.aurastream.app.data.GroqWhisperTranslator.markSlotCooldown(key1, cooldownMs = 60_000L)
            val duringCooldown = com.aurastream.app.data.GroqWhisperTranslator.selectRotationOrder(System.currentTimeMillis())
            assertEquals(1, duringCooldown.size)
            assertEquals(key2, duringCooldown[0].rawKey)

            // Advancing clock past cooldown recovers key1 automatically
            val afterCooldown = com.aurastream.app.data.GroqWhisperTranslator.selectRotationOrder(
                System.currentTimeMillis() + 65_000L
            )
            assertEquals(2, afterCooldown.size)
            assertTrue(afterCooldown.any { it.rawKey == key1 })
        } finally {
            com.aurastream.app.data.GroqWhisperTranslator.resetForTests()
        }
    }

    @Test
    fun v163SystemUpgrades_voiceStylesResumeCacheAndSpectralSpeakerSeparation() = kotlinx.coroutines.runBlocking {
        // 1. All 3 curated DubVoiceStyle casts map 6 distinct neural voices each
        val speakers = listOf("F1", "F2", "F3", "M1", "M2", "M3")
        com.aurastream.app.data.DubVoiceStyle.entries.forEach { style ->
            val mapped = speakers.map { sp ->
                com.aurastream.app.data.EdgeNeuralTtsClient.voiceNameForSpeaker(sp, style)
            }.toSet()
            assertEquals("Style ${style.name} must provide 6 distinct voices", 6, mapped.size)
        }

        // 2. Dub metadata badge formatting
        val meta = com.aurastream.app.data.DubMeta(
            videoId = 10,
            epNum = 2,
            durationMs = 60_000L,
            lineCount = 12,
            speakerCount = 4,
            voiceEngine = "CC OCR + Edge Neural Multi-Voice",
            createdAtMs = 1_000L
        )
        assertEquals("CC OCR + Edge Neural · 4 voices", com.aurastream.app.data.OfflineVoiceDubber.formatDubMetaBadge(meta))

        // 3. Persistent line resume cache round-trip & cleanup
        val tempRoot = java.nio.file.Files.createTempDirectory("aurastream_v163_resume_cache_test").toFile()
        try {
            val cacheDir = com.aurastream.app.data.OfflineVoiceDubber.resumeLineCacheDir(tempRoot, 55, 3)
            val line = com.aurastream.app.data.DubLine(0L, 1_500L, "Do not move a muscle.", "M1", "angry")
            val key = com.aurastream.app.data.OfflineVoiceDubber.computeResumeLineCacheKey(
                line,
                com.aurastream.app.data.DubVoiceStyle.CINEMATIC_US
            )
            val pcm = ShortArray(64) { i -> ((i - 32) * 512).toShort() }
            com.aurastream.app.data.OfflineVoiceDubber.writeCachedResumeLinePcm(cacheDir, key, pcm)
            val loaded = com.aurastream.app.data.OfflineVoiceDubber.readCachedResumeLinePcm(cacheDir, key)
            assertNotNull(loaded)
            org.junit.Assert.assertArrayEquals(pcm, loaded)

            com.aurastream.app.data.OfflineVoiceDubber.clearResumeLineCache(tempRoot, 55, 3)
            assertFalse(cacheDir.exists())
        } finally {
            tempRoot.deleteRecursively()
        }

        // 4. 6-speaker acoustic separation using F0 pitch + spectral brightness across same-gender lines
        val cues = listOf(
            com.aurastream.app.data.SubtitleCue(0L, 1_500L, "I told you to wait outside."),
            com.aurastream.app.data.SubtitleCue(1_700L, 3_200L, "We cannot stay here any longer!"),
            com.aurastream.app.data.SubtitleCue(3_400L, 4_900L, "Both of you, calm down right now.")
        )
        val hints = mapOf(
            0 to com.aurastream.app.data.DubAudioTimelineProcessor.CueAcousticHint(
                estimatedGender = "F",
                energyRatio = 1.0f,
                medianF0Hz = 205.0,
                spectralBrightnessHz = 1200.0
            ),
            1 to com.aurastream.app.data.DubAudioTimelineProcessor.CueAcousticHint(
                estimatedGender = "F",
                energyRatio = 1.2f,
                medianF0Hz = 250.0,
                spectralBrightnessHz = 1850.0
            ),
            2 to com.aurastream.app.data.DubAudioTimelineProcessor.CueAcousticHint(
                estimatedGender = "F",
                energyRatio = 1.0f,
                medianF0Hz = 212.0,
                spectralBrightnessHz = 2400.0
            )
        )
        val dubbed = com.aurastream.app.data.OfflineVoiceDubber.buildDubLinesFromSubtitleCues(
            cues = cues,
            acousticHints = hints
        )
        assertEquals(3, dubbed.size)
        val distinctSpeakers = dubbed.map { it.speaker }.toSet()
        assertTrue(
            "Expected at least 2 distinct female voices from pitch/spectral shift, got ${dubbed.map { it.speaker }}",
            distinctSpeakers.size >= 2
        )
        assertTrue(distinctSpeakers.all { it in setOf("F1", "F2", "F3") })
    }

    @Test
    fun v164BugFixes_seriesProfileF3PersistenceNoFakeDialogueFallbacksAndSchema() = kotlinx.coroutines.runBlocking {
        // 1. SeriesVoiceProfile persists and reloads F3 pitch centroids from disk
        val tempRoot = java.nio.file.Files.createTempDirectory("aurastream_v164_profile_test").toFile()
        try {
            com.aurastream.app.data.DubAudioTimelineProcessor.clearAllSeriesVoiceProfiles(tempRoot)
            val savedProfile = com.aurastream.app.data.DubAudioTimelineProcessor.updateSeriesVoiceProfile(
                videoId = 777,
                rolePitchSamplesHz = mapOf(
                    "F1" to listOf(195.0, 198.0),
                    "F2" to listOf(225.0, 228.0),
                    "F3" to listOf(255.0, 260.0),
                    "M1" to listOf(118.0, 120.0)
                ),
                mediaDir = tempRoot
            )
            assertNotNull(savedProfile)
            assertTrue(savedProfile!!.roleCentroidsHz.containsKey("F3"))

            // Evict in-memory map entry (keeping JSON on disk) and reload from disk
            com.aurastream.app.data.DubAudioTimelineProcessor.removeSeriesVoiceProfile(777, mediaDir = null)
            val reloaded = com.aurastream.app.data.DubAudioTimelineProcessor.loadSeriesVoiceProfileFromDisk(tempRoot, 777)
            assertNotNull("SeriesVoiceProfile must reload from disk", reloaded)
            assertTrue("Reloaded SeriesVoiceProfile must retain F3 pitch centroid", reloaded!!.roleCentroidsHz.containsKey("F3"))
            assertEquals(257.5, reloaded.roleCentroidsHz["F3"] ?: 0.0, 5.0)
        } finally {
            com.aurastream.app.data.DubAudioTimelineProcessor.clearAllSeriesVoiceProfiles(tempRoot)
            tempRoot.deleteRecursively()
        }

        // 2. LocalDialogueTranslator never invents fake "What?" or "Hey!" when a CJK line has zero translated words
        assertEquals("", com.aurastream.app.data.LocalDialogueTranslator.translateSpokenDialogueToEnglish("？？？"))
        assertEquals("", com.aurastream.app.data.LocalDialogueTranslator.translateSpokenDialogueToEnglish("！！！"))
        assertEquals("", com.aurastream.app.data.LocalDialogueTranslator.translateSpokenDialogueToEnglish("龘靐齉？"))
        assertEquals("", com.aurastream.app.data.LocalDialogueTranslator.translateSpokenDialogueToEnglish("龘靐齉！"))

        // 3. OfflineVoiceDubber.buildDubLinesFromSubtitleCues skips untranslatable symbols instead of speaking comment fallbacks
        val untranslatableCues = listOf(
            com.aurastream.app.data.SubtitleCue(0L, 1_200L, "龘靐齉？"),
            com.aurastream.app.data.SubtitleCue(1_500L, 3_000L, "Wait right here.")
        )
        val built = com.aurastream.app.data.OfflineVoiceDubber.buildDubLinesFromSubtitleCues(cues = untranslatableCues)
        assertEquals(1, built.size)
        assertEquals("Wait right here.", built.first().text)
    }

    @Test
    fun v165BugFixes_ocrPreRollTwoLetterWordsHardwareSafeBitmapAndScriptLineCache() {
        // 1. 8 smart probe timestamps cover 10%..90% of short drama episodes
        val probePoints = com.aurastream.app.data.VideoSubtitleOcrExtractor.computeSmartProbeTimestampsMs(60_000L)
        assertEquals(8, probePoints.size)
        assertTrue(probePoints.first() >= 500L)
        assertTrue(probePoints.last() <= 59_500L)

        // 2. Common 2-letter English dialogue lines pass cleanBurnedInEnglishText
        assertEquals("So!", com.aurastream.app.data.VideoSubtitleOcrExtractor.cleanBurnedInEnglishText("So!"))
        assertEquals("My!", com.aurastream.app.data.VideoSubtitleOcrExtractor.cleanBurnedInEnglishText("My!"))
        val cleaned = com.aurastream.app.data.VideoSubtitleOcrExtractor.cleanBurnedInEnglishText("No, do it to me now!")
        assertEquals("No, do it to me now!", cleaned)

        // 3. mergeOcrSamplesToCues applies pre-roll so cues align with actual speech onset before sampled frame
        val samples = listOf(
            com.aurastream.app.data.VideoSubtitleOcrExtractor.OcrFrameSample(900L, "Stop right there!"),
            com.aurastream.app.data.VideoSubtitleOcrExtractor.OcrFrameSample(1_350L, "Stop right there!")
        )
        val cues = com.aurastream.app.data.VideoSubtitleOcrExtractor.mergeOcrSamplesToCues(
            samples = samples,
            sampleStepMs = 450L,
            totalDurationMs = 10_000L
        )
        assertEquals(1, cues.size)
        assertEquals(750L, cues.first().startMs)
        assertTrue(cues.first().endMs > cues.first().startMs)

        // 4. Persistent dub_script_lines.json round-trip for zero-quota Voice Cast switching
        val tempRoot = java.nio.file.Files.createTempDirectory("aurastream_v165_script_cache_test").toFile()
        try {
            val scriptLines = listOf(
                com.aurastream.app.data.DubLine(500L, 2_000L, "Who are you?", "F1", "surprised"),
                com.aurastream.app.data.DubLine(2_300L, 4_100L, "Someone you forgot.", "M1", "calm")
            )
            com.aurastream.app.data.OfflineVoiceDubber.saveDubScriptLines(tempRoot, 888, 1, scriptLines)
            val loaded = com.aurastream.app.data.OfflineVoiceDubber.loadSavedDubScriptLines(tempRoot, 888, 1)
            assertEquals(2, loaded.size)
            assertEquals("Who are you?", loaded[0].text)
            assertEquals("F1", loaded[0].speaker)
            assertEquals("M1", loaded[1].speaker)
        } finally {
            tempRoot.deleteRecursively()
        }
    }
}
