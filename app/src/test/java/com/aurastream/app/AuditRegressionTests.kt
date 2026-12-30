package com.aurastream.app

import android.content.ComponentCallbacks2
import com.aurastream.app.data.AdProvider
import com.aurastream.app.data.AppUpdater
import com.aurastream.app.data.AuraAdsManager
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
    fun auraRepository_resetsStaleInvalidBaseLineOnLoad() {
        val prefs = AuraPlatformFeatureTests.InMemorySharedPreferences()
        val guestRepo = com.aurastream.app.data.AuraRepository(
            context = null,
            prefs = prefs,
            mediaDirOverride = null,
            accountKey = "default"
        )
        guestRepo.saveVaultState(
            com.aurastream.app.data.PersistedVaultState(
                autoLine = true,
                customBaseLineUrl = "invalid-non-http-url"
            )
        )
        val loadedGuest = guestRepo.loadVaultState(verifyOfflineFiles = false)
        assertEquals(com.aurastream.app.data.AuraApiClient.DEFAULT_BASE_URL, loadedGuest.customBaseLineUrl)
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
    fun v158Audit_foregroundServiceStartBackoffPreventsRapidRetrySpam() {
        // DownloadForegroundService start backoff prevents 1.1s ForegroundServiceStartNotAllowedException spam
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
    fun v159Audit_smoothExoPlayerBufferBudgetsAndFastStart() {
        // Steady-state ExoPlayer buffer budgets provide smooth headroom while keeping fast <=500ms TTFF
        val lowRam = com.aurastream.app.data.DeviceMemoryProfile.buildBudget(isLowRamFlag = true, totalRamMb = 3072L)
        assertTrue(lowRam.playerMinBufferMs >= 8_000)
        assertTrue(lowRam.playerMaxBufferMs in 16_000..20_000)
        assertEquals(12 * 1024 * 1024, lowRam.playerTargetBufferBytes)
        assertTrue(lowRam.playerBufferForPlaybackMs in 300..500)

        val standard = com.aurastream.app.data.DeviceMemoryProfile.buildBudget(isLowRamFlag = false, totalRamMb = 8192L)
        assertTrue(standard.playerMinBufferMs >= 14_000)
        assertTrue(standard.playerMaxBufferMs >= 36_000)
        assertTrue(standard.playerBufferForPlaybackMs in 300..500)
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
    fun v315Audit_updateVaultStateAtomicDoesNotRevertMirrorOrResetBase() {
        val prefs = AuraPlatformFeatureTests.InMemorySharedPreferences()
        val repo = com.aurastream.app.data.AuraRepository(
            context = null,
            prefs = prefs,
            mediaDirOverride = null,
            accountKey = "v315_mirror"
        )
        repo.saveVaultState(
            com.aurastream.app.data.PersistedVaultState(
                customBaseLineUrl = "https://saved-primary.example.com"
            )
        )
        val prevBase = com.aurastream.app.data.AuraApiClient.currentBase
        try {
            com.aurastream.app.data.AuraApiClient.baseLineUrl = "https://failed-over.example.com"
            val updated = repo.updateVaultStateAtomic { cur ->
                cur.copy(ccEnabled = !cur.ccEnabled)
            }
            assertEquals("https://saved-primary.example.com", updated.customBaseLineUrl)
            assertEquals(
                "https://failed-over.example.com",
                com.aurastream.app.data.AuraApiClient.currentBase
            )
        } finally {
            com.aurastream.app.data.AuraApiClient.baseLineUrl = prevBase
        }
    }

    @Test
    fun v315Audit_extXMapByterangeBeforeUriStripsLeadingComma() {
        val byteRangeAttrRegex = Regex(""",?\s*BYTERANGE=["']([^"']+)["']""", RegexOption.IGNORE_CASE)
        val raw = """#EXT-X-MAP:BYTERANGE="720@0",URI="init.mp4""""
        val uriMatch = Regex("""URI=["']([^"']+)["']""", RegexOption.IGNORE_CASE).find(raw)!!
        val cleaned = raw
            .replace(uriMatch.value, """URI="init_0.mp4"""")
            .replace(byteRangeAttrRegex, "")
            .replace(Regex("""#EXT-X-MAP:\s*,""", RegexOption.IGNORE_CASE), "#EXT-X-MAP:")
        assertEquals("""#EXT-X-MAP:URI="init_0.mp4"""", cleaned)
    }

    @Test
    fun v315Audit_defaultCcPosYMatchesPortraitWysiwygAndSchemaV4() {
        assertEquals(0.68f, com.aurastream.app.data.VoiceSubtitleEngine.DEFAULT_CC_POS_Y, 0.0001f)
        assertEquals(4, com.aurastream.app.data.VoiceSubtitleEngine.CURRENT_CC_CACHE_SCHEMA_VERSION)
    }

    @Test
    fun v315Audit_formatWebVttPreservesVerifiedV2Header() {
        val cues = listOf(
            com.aurastream.app.data.SubtitleCue(
                startMs = 1_000L,
                endMs = 2_500L,
                text = "Hello world."
            )
        )
        val vtt = com.aurastream.app.data.VoiceSubtitleEngine.formatWebVtt(
            detectedLanguage = "Mandarin",
            cues = cues,
            sourceNote = com.aurastream.app.data.VoiceSubtitleEngine.SOURCE_NOTE_CLOUD_CURATED,
            verifiedV2 = true
        )
        assertTrue(vtt.contains("NOTE EngineVersion: 4"))
        assertTrue(vtt.contains("NOTE VerifiedV2: 1"))
        val (_, parsed) = com.aurastream.app.data.VoiceSubtitleEngine.parseLocalCachedWebVtt(vtt)
        assertEquals(1, parsed.size)
        assertEquals("Hello world.", parsed[0].text)
    }

    @Test
    fun v316Audit_archiveSignatureCompatibilityChecksSingleAndMultiSigner() {
        val certA = "a".repeat(64)
        val certB = "b".repeat(64)
        val certRogue = "f".repeat(64)
        assertTrue(
            com.aurastream.app.data.AuraSecurityGuard.isArchiveSignatureCompatible(
                installedCerts = setOf(certA),
                archiveCerts = setOf(certA),
                archiveHasMultipleSigners = false
            )
        )
        assertTrue(
            com.aurastream.app.data.AuraSecurityGuard.isArchiveSignatureCompatible(
                installedCerts = setOf(certA, certB),
                archiveCerts = setOf(certA, certB),
                archiveHasMultipleSigners = true
            )
        )
        assertFalse(
            com.aurastream.app.data.AuraSecurityGuard.isArchiveSignatureCompatible(
                installedCerts = setOf(certA),
                archiveCerts = setOf(certA, certB),
                archiveHasMultipleSigners = true
            )
        )
        assertFalse(
            com.aurastream.app.data.AuraSecurityGuard.isArchiveSignatureCompatible(
                installedCerts = setOf(certA),
                archiveCerts = emptySet(),
                archiveHasMultipleSigners = false
            )
        )
        assertFalse(
            com.aurastream.app.data.AuraSecurityGuard.isArchiveSignatureCompatible(
                installedCerts = emptySet(),
                archiveCerts = setOf(certA),
                archiveHasMultipleSigners = false
            )
        )
        assertFalse(
            com.aurastream.app.data.AuraSecurityGuard.isArchiveSignatureCompatible(
                installedCerts = setOf(certA),
                archiveCerts = setOf(certRogue),
                archiveHasMultipleSigners = false
            )
        )
    }

    @Test
    fun v316Audit_customCollectionVideoIdsDeduplicateBeforeChunking() {
        val collection = com.aurastream.app.data.DramaCollection(
            id = "c1",
            name = "Test",
            videoIds = listOf(10, 20, 10, 20)
        )
        val rows = collection.videoIds.distinct().chunked(2)
        val keys = rows.map { row -> if (row.size > 1) "${row[0]}_${row[1]}" else "${row[0]}" }
        assertEquals(listOf("10_20"), keys)
    }

    @Test
    fun v317Audit_multiAccountOfflineMediaReferencesProtectOtherAccounts() {
        val prefs = AuraPlatformFeatureTests.InMemorySharedPreferences()
        val repoA = com.aurastream.app.data.AuraRepository(
            context = null,
            prefs = prefs,
            mediaDirOverride = null,
            accountKey = "account_a"
        )
        val repoB = com.aurastream.app.data.AuraRepository(
            context = null,
            prefs = prefs,
            mediaDirOverride = null,
            accountKey = "account_b"
        )
        repoA.saveVaultState(
            com.aurastream.app.data.PersistedVaultState(
                offlineEpisodes = listOf(
                    com.aurastream.app.data.OfflineEpisode(
                        videoId = 88001,
                        epNum = 1,
                        title = "Shared Drama",
                        epTitle = "Episode 1",
                        cover = "",
                        videoUrl = "file:///tmp/88001_ep1/episode.mp4",
                        sizeBytes = 4096L
                    )
                ),
                pendingDownloads = listOf(
                    com.aurastream.app.data.PendingDownloadTask(
                        videoId = 88002,
                        epNum = 3,
                        title = "Pending Drama",
                        cover = ""
                    )
                )
            ),
            commitNow = true
        )
        repoB.saveVaultState(com.aurastream.app.data.PersistedVaultState(), commitNow = true)

        val otherKeysForB = repoB.collectOfflineAndPendingKeysAcrossAllAccounts(excludeCurrentAccount = true)
        assertTrue(otherKeysForB.contains("88001:1"))
        assertTrue(otherKeysForB.contains("88002:3"))
        assertTrue(repoB.isEpisodeReferencedByOtherAccounts(88001, 1))
        assertTrue(repoB.isEpisodeReferencedByOtherAccounts(88002, 3))
        assertFalse(repoB.isEpisodeReferencedByOtherAccounts(99999, 1))
        assertTrue(repoB.isSeriesReferencedByOtherAccounts(88001))
        assertTrue(repoB.hasAnyOtherAccountOfflineEpisodes())
        assertFalse(repoA.isEpisodeReferencedByOtherAccounts(88001, 1))
    }

    @Test
    fun v317Audit_hybridTranslatorOfflinePausedBlocksAndResumes() {
        com.aurastream.app.data.HybridDramaTranslator.resetForTesting()
        try {
            com.aurastream.app.data.HybridDramaTranslator.onlineTranslationEnabled = true
            com.aurastream.app.data.HybridDramaTranslator.setOfflinePaused(true)
            assertTrue(com.aurastream.app.data.HybridDramaTranslator.offlinePaused)
            com.aurastream.app.data.HybridDramaTranslator.enqueue(
                kind = com.aurastream.app.data.TranslationFieldKind.TITLE,
                rawText = "霸道总裁爱上我",
                fallbackText = "Drama"
            )
            assertFalse(
                com.aurastream.app.data.HybridDramaTranslator.isPendingOrInFlight(
                    com.aurastream.app.data.TranslationFieldKind.TITLE,
                    "霸道总裁爱上我"
                )
            )
            com.aurastream.app.data.HybridDramaTranslator.setOfflinePaused(false)
            assertFalse(com.aurastream.app.data.HybridDramaTranslator.offlinePaused)
        } finally {
            com.aurastream.app.data.HybridDramaTranslator.resetForTesting()
        }
    }

    @Test
    fun v01318_gemini429BillingDetailsIsRateLimitedNotInvalid() {
        val transient429 = com.aurastream.app.data.GeminiApiKeyPool.classifyHttpFailure(
            code = 429,
            errorBody = """{"error":{"code":429,"message":"You exceeded your current quota, please check your plan and billing details. For more information on this error, head to: https://ai.google.dev/gemini-api/docs/rate-limits."}}""",
            retryAfterMs = 30_000L
        )
        assertEquals(com.aurastream.app.data.ApiKeyHealthStatus.RATE_LIMITED, transient429.first)

        val billingDisabled429 = com.aurastream.app.data.GeminiApiKeyPool.classifyHttpFailure(
            code = 429,
            errorBody = """{"error":{"code":429,"message":"Quota exceeded: billing is not enabled for this project."}}""",
            retryAfterMs = null
        )
        assertEquals(com.aurastream.app.data.ApiKeyHealthStatus.INVALID, billingDisabled429.first)

        val zeroQuota429 = com.aurastream.app.data.GeminiApiKeyPool.classifyHttpFailure(
            code = 429,
            errorBody = """{"error":{"code":429,"message":"limit: 0"}}""",
            retryAfterMs = null
        )
        assertEquals(com.aurastream.app.data.ApiKeyHealthStatus.INVALID, zeroQuota429.first)
    }

    @Test
    fun v01318_extractEmbeddedMediaUrlsDecodesHtmlAmpersands() {
        val videoUrl = com.aurastream.app.data.extractEmbeddedVideoUrlFromHtml(
            """<video src="https://cdn.example.com/v.m3u8?token=abc&amp;exp=1700000000"></video>"""
        )
        assertEquals("https://cdn.example.com/v.m3u8?token=abc&exp=1700000000", videoUrl)

        val images = com.aurastream.app.data.extractEmbeddedImageUrlsFromHtml(
            """<img src="https://cdn.example.com/p.jpg?w=720&amp;sig=xyz&#38;v=2"/>"""
        )
        assertEquals(listOf("https://cdn.example.com/p.jpg?w=720&sig=xyz&v=2"), images)
    }

    @Test
    fun v01318_offlineMediaPlayableRequires16ByteAesKeyAndValidatesSubPlaylists() {
        val dir = java.io.File(System.getProperty("java.io.tmpdir"), "aura_v318_hls_${System.nanoTime()}")
        try {
            dir.mkdirs()
            val badKey = java.io.File(dir, "key_0.key").apply { writeBytes("token expired".toByteArray()) }
            val seg = java.io.File(dir, "seg_0.ts").apply { writeBytes(ByteArray(1024) { 0x47 }) }
            val m3u8 = java.io.File(dir, "video.m3u8").apply {
                writeText(
                    "#EXTM3U\n#EXT-X-KEY:METHOD=AES-128,URI=\"key_0.key\"\n#EXTINF:5.0,\nseg_0.ts\n#EXT-X-ENDLIST\n"
                )
            }
            assertFalse(
                "13-byte error text AES-128 key must be rejected",
                com.aurastream.app.data.AuraRepository.isOfflineMediaPlayable("file://${m3u8.absolutePath}")
            )
            badKey.writeBytes(ByteArray(16) { 0x0A })
            assertTrue(
                "16-byte AES-128 key with valid segment must pass",
                com.aurastream.app.data.AuraRepository.isOfflineMediaPlayable("file://${m3u8.absolutePath}")
            )

            // Multi-track master playlist must recursively validate sub-playlists
            val audioDir = java.io.File(dir, "audio").apply { mkdirs() }
            val audioPlaylist = java.io.File(audioDir, "audio.m3u8").apply {
                writeText("#EXTM3U\n#EXTINF:5.0,\nmissing_audio_seg.aac\n#EXT-X-ENDLIST\n")
            }
            val master = java.io.File(dir, "index.m3u8").apply {
                writeText(
                    "#EXTM3U\n" +
                        "#EXT-X-MEDIA:TYPE=AUDIO,GROUP-ID=\"aud\",NAME=\"Default\",DEFAULT=YES,AUTOSELECT=YES,URI=\"audio/audio.m3u8\"\n" +
                        "#EXT-X-STREAM-INF:BANDWIDTH=2000000,AUDIO=\"aud\"\n" +
                        "video.m3u8\n"
                )
            }
            assertFalse(
                "Master playlist referencing audio sub-playlist with missing segment must fail",
                com.aurastream.app.data.AuraRepository.isOfflineMediaPlayable("file://${master.absolutePath}")
            )
            java.io.File(audioDir, "missing_audio_seg.aac").writeBytes(ByteArray(1024) { 0x01 })
            assertTrue(
                "Master playlist with valid audio and video sub-playlists must pass",
                com.aurastream.app.data.AuraRepository.isOfflineMediaPlayable("file://${master.absolutePath}")
            )
            assertTrue(seg.exists() && audioPlaylist.exists())
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun v01318_dramaTranslatorDetectsKanaHangulAndChunkerDoesNotTruncateFiveParagraphs() {
        assertTrue(com.aurastream.app.data.DramaTranslator.containsCjk("アニメ"))
        assertTrue(com.aurastream.app.data.DramaTranslator.containsCjk("드라마"))
        assertTrue(com.aurastream.app.data.DramaTranslator.containsCjk("霸道总裁"))
        assertFalse(com.aurastream.app.data.DramaTranslator.containsCjk("Pure English Title"))

        val p1 = "A".repeat(250)
        val p2 = "B".repeat(250)
        val p3 = "C".repeat(250)
        val p4 = "D".repeat(250)
        val p5 = "E".repeat(250)
        val fullText = listOf(p1, p2, p3, p4, p5).joinToString("\n\n")
        val chunks = com.aurastream.app.data.HybridDramaTranslator.chunkTextForMyMemory(fullText)
        assertTrue("Expected >= 5 chunks for five 250-char paragraphs, got ${chunks.size}", chunks.size >= 5)
        assertTrue("Paragraph 5 must not be truncated", chunks.joinToString("\n\n").contains(p5))
    }

    @Test
    fun v01319_parseProxyUsesUnresolvedSocketAddressAndExtractsCredentials() {
        val raw = "http://user%40a:p%3Ass@proxy.example.com:8443"
        val proxy = com.aurastream.app.data.AuraApiClient.parseProxy(raw)
        assertNotNull(proxy)
        val addr = proxy!!.address() as java.net.InetSocketAddress
        assertTrue("Proxy InetSocketAddress must remain unresolved on calling thread", addr.isUnresolved)
        assertEquals("proxy.example.com", addr.hostString)
        assertEquals(8443, addr.port)

        val creds = com.aurastream.app.data.AuraApiClient.parseProxyCredentials(raw)
        assertEquals("user@a" to "p:ss", creds)
    }

    @Test
    fun v01319_localTasteRankerIgnoresGenericCreatorPlaceholder() {
        val cards = mapOf(
            1 to com.aurastream.app.data.VideoCard(id = 1, title = "A", cover = "", author = com.aurastream.app.data.Author(1, "Creator")),
            2 to com.aurastream.app.data.VideoCard(id = 2, title = "B", cover = "", author = com.aurastream.app.data.Author(2, "Unknown")),
            3 to com.aurastream.app.data.VideoCard(id = 3, title = "C", cover = "", author = com.aurastream.app.data.Author(3, "AuraStream Studio")),
            4 to com.aurastream.app.data.VideoCard(id = 4, title = "D", cover = "", author = com.aurastream.app.data.Author(4, "Short Drama")),
            5 to com.aurastream.app.data.VideoCard(id = 5, title = "E", cover = "", author = com.aurastream.app.data.Author(5, "Real Studio"))
        )
        val affinities = com.aurastream.app.data.LocalTasteRanker.computeAuthorAffinities(
            favIds = setOf(1, 2, 3, 4, 5),
            likeIds = emptySet(),
            history = emptyList(),
            knownVideos = cards
        )
        assertFalse(affinities.containsKey("creator"))
        assertFalse(affinities.containsKey("unknown"))
        assertFalse(affinities.containsKey("aurastream studio"))
        assertFalse(affinities.containsKey("short drama"))
        assertTrue((affinities["real studio"] ?: 0.0) > 0.0)
    }

    private class DummySessionVm(private val onClear: () -> Unit) : androidx.lifecycle.ViewModel() {
        override fun onCleared() {
            onClear()
            super.onCleared()
        }
    }

    @Test
    fun v01319_sessionStoreHolderClearStoreResetsViewModelInstance() {
        var cleared = false
        val holder = com.aurastream.app.SessionStoreHolderViewModel()
        val store1 = holder.getOrCreateStore("acc_1")
        val provider = androidx.lifecycle.ViewModelProvider(
            store1,
            object : androidx.lifecycle.ViewModelProvider.Factory {
                @Suppress("UNCHECKED_CAST")
                override fun <T : androidx.lifecycle.ViewModel> create(modelClass: Class<T>): T =
                    DummySessionVm { cleared = true } as T
            }
        )
        provider[DummySessionVm::class.java]
        holder.clearStore()
        assertTrue("clearStore() must clear the outgoing ViewModelStore", cleared)
        val store2 = holder.getOrCreateStore("acc_1")
        assertTrue("getOrCreateStore after clearStore must allocate a fresh store", store1 !== store2)
    }
}
