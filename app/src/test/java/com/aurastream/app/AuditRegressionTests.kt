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

            // OfflineVoicePackManager must also honor and persist SeriesVoiceProfile when videoId + mediaDir are provided
            val offlineLines = com.aurastream.app.data.OfflineVoicePackManager.synthesizeOfflineTimedScriptFromAudio(
                extracted = extracted,
                episodeTitle = "Secret Heir",
                tempDir = tempDir,
                videoId = videoId,
                mediaDir = tempDir
            )
            assertTrue(offlineLines.isNotEmpty())
            assertEquals("F1", offlineLines.first().speaker)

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
    fun offlineVoicePack_classifiesAnimeFantasyThemeAndThrottlesDownloadWorkersDuringLivePlayback() {
        assertEquals(
            com.aurastream.app.data.OfflineVoicePackManager.DramaTheme.ANIME_FANTASY,
            com.aurastream.app.data.OfflineVoicePackManager.classifyDramaTheme("Redo of Healer - EP 1")
        )
        assertEquals(
            "ja-JP",
            com.aurastream.app.data.OfflineVoicePackManager.inferAsrLocaleTag("Redo of Healer - EP 1")
        )
        val animeLine = com.aurastream.app.data.OfflineVoicePackManager.selectSyllableMatchedEnglishLine(
            segmentIndex = 0,
            durationMs = 3_200L,
            speaker = "M1",
            emotion = "neutral",
            episodeTitle = "Redo of Healer - EP 1",
            syllableCount = 14
        )
        assertTrue(animeLine.isNotBlank())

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

        // 3. Offline ASR locale fallback chain + full-episode (>2 min) VAD-empty fallback coverage
        assertEquals(
            listOf("ja-JP", "zh-CN", "en-US"),
            com.aurastream.app.data.OfflineVoicePackManager.buildAsrLocaleFallbackChain("ja-JP")
        )
        assertEquals(
            listOf("zh-CN", "en-US"),
            com.aurastream.app.data.OfflineVoicePackManager.buildAsrLocaleFallbackChain("zh-CN")
        )
        val tempDir = java.io.File(System.getProperty("java.io.tmpdir"), "aura_v158_long_${System.nanoTime()}").apply { mkdirs() }
        try {
            val extractedLong = com.aurastream.app.data.DubAudioTimelineProcessor.ExtractedAudioChunks(
                chunks = emptyList(),
                totalDurationMs = 900_000L // 15-minute anime episode
            )
            val lines = com.aurastream.app.data.OfflineVoicePackManager.synthesizeOfflineTimedScriptFromAudio(
                extracted = extractedLong,
                episodeTitle = "Redo of Healer - EP 1",
                tempDir = tempDir
            )
            assertTrue("Long episode fallback should cover past 2 minutes", lines.last().endMs > 500_000L)
            assertTrue("Long episode fallback should generate more than 16 turns", lines.size > 40)
        } finally {
            runCatching { tempDir.deleteRecursively() }
        }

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
}



