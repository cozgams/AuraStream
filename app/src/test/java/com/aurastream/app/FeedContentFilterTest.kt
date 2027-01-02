package com.aurastream.app

import com.aurastream.app.data.ApiKeyEntry
import com.aurastream.app.data.ApiKeyHealthStatus
import com.aurastream.app.data.ApiKeyPoolExhaustedException
import com.aurastream.app.data.ApiKeyPoolSnapshot
import com.aurastream.app.data.AuraApiClient
import com.aurastream.app.data.AuraRepository
import com.aurastream.app.data.Author
import com.aurastream.app.data.BlContentMode
import com.aurastream.app.data.CloudUserSettings
import com.aurastream.app.data.CloudUserSyncRepository
import com.aurastream.app.data.DecodedUserLibrary
import com.aurastream.app.data.DramaTranslator
import com.aurastream.app.data.EpisodeAudioExtractor
import com.aurastream.app.data.FeedContentFilter
import com.aurastream.app.data.FeedContentPreferences
import com.aurastream.app.data.GeminiApiKeyPool
import com.aurastream.app.data.HealthCheckStatus
import com.aurastream.app.data.HotSearchVideo
import com.aurastream.app.data.LocalTasteRanker
import com.aurastream.app.data.OfflineEpisode
import com.aurastream.app.data.OfflineMediaPipeline
import com.aurastream.app.data.PersistedVaultState
import com.aurastream.app.data.PersonalCcBackupManager
import com.aurastream.app.data.RankItem
import com.aurastream.app.data.StartupWarmupManager
import com.aurastream.app.data.SystemHealthChecker
import com.aurastream.app.data.TagGroup
import com.aurastream.app.data.TagItem
import com.aurastream.app.data.VideoCard
import com.aurastream.app.data.VoiceSubtitleEngine
import com.aurastream.app.data.WatchProgress
import com.aurastream.app.data.parseVideoCards
import com.aurastream.app.ui.AuraViewModel
import com.aurastream.app.ui.AuraViewModelHelpers
import com.aurastream.app.ui.SubScreen
import com.aurastream.app.ui.filterContextFeedPreservingEpisodes
import androidx.test.core.app.ApplicationProvider
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Unit tests for Feed Preferences (Boys' Love visibility modes, custom hidden tags,
 * Not Interested signals, raw tag preservation, and LocalTasteRanker negative weighting).
 * This App Created by AAA. All rights reserved.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class FeedContentFilterTest {

    private fun card(
        id: Int,
        title: String,
        tags: List<String> = emptyList(),
        rawTags: List<String> = emptyList(),
        rawTitle: String = "",
        rawDesc: String = "",
        desc: String = ""
    ) = VideoCard(
        id = id,
        title = title,
        cover = "",
        description = desc,
        tags = tags,
        rawTitle = rawTitle,
        rawDescription = rawDesc,
        rawTags = rawTags
    )

    @Test
    fun dramaTranslatorMapsNanTongAndNvTongCleanlyWithoutLordFallback() {
        assertEquals("Boys' Love", DramaTranslator.formatDramaTag("男同"))
        assertEquals("Girls' Love", DramaTranslator.formatDramaTag("女同"))
        assertEquals("Boys' Love", DramaTranslator.formatDramaTag("nantong"))
        assertEquals("Girls' Love", DramaTranslator.formatDramaTag("nvtong"))
    }

    @Test
    fun parseVideoCardsPreservesRawTagsAlongsideTranslatedTags() {
        val item = JSONObject().apply {
            put("id", 3806)
            put("title", "直男室友的恶堕")
            put("tags", JSONArray(listOf("都市", "校园", "男同", "同学")))
        }
        val payload = JSONObject().apply {
            put("items", JSONArray(listOf(item)))
        }
        val cards = AuraApiClient.parseVideoCards(payload)
        assertEquals(1, cards.size)
        val parsed = cards.first()
        assertTrue(parsed.rawTags.contains("男同"))
        assertTrue(parsed.tags.contains("Boys' Love"))
        assertTrue(FeedContentFilter.isBlContent(parsed))
    }

    @Test
    fun blDetectionAvoidsChineseSubstringFalsePositives() {
        val maleClassmate = card(
            id = 1994,
            title = "Teacher Story",
            tags = listOf("Modern", "Campus"),
            rawTags = listOf("现代", "校园"),
            rawTitle = "校园秘密",
            rawDesc = "几个坏男同学和男同事在教室里恶作剧，她弯腰捡起书本后深受感动。"
        )
        val otakuBoyfriend = card(
            id = 632,
            title = "My Otaku Boyfriend",
            tags = listOf("Modern", "Urban", "Sweet Romance"),
            rawTags = listOf("现代", "都市", "甜宠"),
            rawTitle = "我的宅男男友",
            rawDesc = "宅男男友天天只知道打游戏，女友穿水手服逗他开心。"
        )
        val explicitBlByRawTag = card(
            id = 4120,
            title = "Chaoyun",
            tags = listOf("Male Lead", "Ancient Style"),
            rawTags = listOf("大男主", "古风", "男同")
        )
        val untaggedBlByTitle = card(
            id = 9001,
            title = "Rival Athletes",
            tags = listOf("Campus"),
            rawTags = listOf("校园"),
            rawTitle = "运动员湿身互攻"
        )
        val untaggedBlByDesc = card(
            id = 9002,
            title = "Dorm Story",
            tags = listOf("Campus"),
            rawTags = listOf("校园"),
            rawDesc = "直男室友在男寝里被一步步掰弯的禁忌故事"
        )

        assertFalse("男同学/男同事 must not false-positive as BL", FeedContentFilter.isBlContent(maleClassmate))
        assertFalse("宅男男友 must not false-positive as BL", FeedContentFilter.isBlContent(otakuBoyfriend))
        assertTrue("Exact 男同 raw tag must match BL", FeedContentFilter.isBlContent(explicitBlByRawTag))
        assertTrue("互攻 must match BL", FeedContentFilter.isBlContent(untaggedBlByTitle))
        assertTrue("直男室友/掰弯 must match BL", FeedContentFilter.isBlContent(untaggedBlByDesc))
    }

    @Test
    fun blModesHideShowLessAndOffBehaveCorrectly() {
        val bl1 = card(1, "BL 1", tags = listOf("Urban", "Boys' Love"), rawTags = listOf("都市", "男同"))
        val normal1 = card(2, "Normal 1", tags = listOf("Urban"), rawTags = listOf("都市"))
        val bl2 = card(3, "BL 2", tags = listOf("Campus", "Gay"), rawTags = listOf("校园", "男同"))
        val normal2 = card(4, "Normal 2", tags = listOf("Fantasy"), rawTags = listOf("奇幻"))
        val list = listOf(bl1, normal1, bl2, normal2)

        val hidden = FeedContentFilter.applyToVideos(list, FeedContentPreferences(blContentMode = BlContentMode.HIDE))
        assertEquals(listOf(2, 4), hidden.map { it.id })

        val showLess = FeedContentFilter.applyToVideos(list, FeedContentPreferences(blContentMode = BlContentMode.SHOW_LESS))
        assertEquals(listOf(2, 4, 1, 3), showLess.map { it.id })

        val showAll = FeedContentFilter.applyToVideos(list, FeedContentPreferences(blContentMode = BlContentMode.OFF))
        assertEquals(listOf(1, 2, 3, 4), showAll.map { it.id })
    }

    @Test
    fun customHiddenTagsAndTagGroupFilteringWorkAcrossRawAndDisplayLabels() {
        val genderSwap = card(10, "Swap", tags = listOf("Gender Swap"), rawTags = listOf("性转"))
        val horror = card(11, "Ghost", tags = listOf("Horror"), rawTags = listOf("恐怖"))
        val romance = card(12, "Love", tags = listOf("Sweet Romance"), rawTags = listOf("甜宠"))

        val prefs = FeedContentPreferences(
            blContentMode = BlContentMode.HIDE,
            hiddenTags = setOf(FeedContentFilter.canonicalTagKey("Gender Swap"), FeedContentFilter.canonicalTagKey("恐怖"))
        )
        val filtered = FeedContentFilter.applyToVideos(listOf(genderSwap, horror, romance), prefs)
        assertEquals(listOf(12), filtered.map { it.id })

        val groups = listOf(
            TagGroup(
                id = 1,
                name = "Themes",
                tags = listOf(
                    TagItem(id = 1, name = "Gay", slug = "nantong", rawName = "男同"),
                    TagItem(id = 2, name = "Gender Swap", slug = "xingzhuan", rawName = "性转"),
                    TagItem(id = 3, name = "Sweet Romance", slug = "tianchong", rawName = "甜宠")
                )
            )
        )
        val visibleGroups = FeedContentFilter.applyToTagGroups(groups, prefs)
        assertEquals(1, visibleGroups.size)
        assertEquals(listOf("Sweet Romance"), visibleGroups.first().tags.map { it.name })
    }

    @Test
    fun smartSearchFiltersGeneralQueriesButAllowsExplicitGenreQueries() {
        val blCard = card(100, "Dorm", tags = listOf("Campus", "Boys' Love"), rawTags = listOf("校园", "男同"))
        val swapCard = card(101, "Swap", tags = listOf("Campus", "Gender Swap"), rawTags = listOf("校园", "性转"))
        val normalCard = card(102, "Campus Romance", tags = listOf("Campus", "Sweet Romance"), rawTags = listOf("校园", "甜宠"))
        val prefs = FeedContentPreferences(
            blContentMode = BlContentMode.HIDE,
            hiddenTags = setOf("性转")
        )

        val general = FeedContentFilter.applyToSearchResults(listOf(blCard, swapCard, normalCard), "Campus", prefs)
        assertEquals(listOf(102), general.map { it.id })

        val explicitBl = FeedContentFilter.applyToSearchResults(listOf(blCard, normalCard), "BL", prefs)
        assertEquals(listOf(100, 102), explicitBl.map { it.id })

        val explicitSwap = FeedContentFilter.applyToSearchResults(listOf(swapCard, normalCard), "Gender Swap", prefs)
        assertEquals(listOf(101, 102), explicitSwap.map { it.id })
    }

    @Test
    fun rankingsFilterRemovesHiddenAndDemotesShowLess() {
        val blRank = RankItem(
            rank = 1, videoId = 50, title = "BL Rank", cover = "",
            tags = listOf("Boys' Love"), score = 9.0, cateName = "Short Dramas",
            episodeCount = 10, isFinished = true, metricLabel = "Heat",
            metricValue = 1000, playCount = 1000, likeCount = 10, commentCount = 1, collectCount = 5,
            rawTags = listOf("男同")
        )
        val okRank = blRank.copy(rank = 2, videoId = 51, title = "Action Rank", tags = listOf("Action"), rawTags = listOf("逆袭"))

        val hidden = FeedContentFilter.applyToRankings(listOf(blRank, okRank), FeedContentPreferences(blContentMode = BlContentMode.HIDE))
        assertEquals(listOf(51), hidden.map { it.videoId })

        val demoted = FeedContentFilter.applyToRankings(listOf(blRank, okRank), FeedContentPreferences(blContentMode = BlContentMode.SHOW_LESS))
        assertEquals(listOf(51, 50), demoted.map { it.videoId })
    }

    @Test
    fun notInterestedRecordsCanonicalDislikedTagsWithoutDoubleCountingAndRankerPreservesShowLessOrder() {
        val dismissed = card(
            id = 200,
            title = "Horror Story",
            tags = listOf("Modern", "Urban", "Modern Romance", "Horror", "Zombie"),
            rawTags = listOf("现代", "都市", "现代言情", "恐怖", "丧尸")
        )
        val weights = FeedContentFilter.recordNotInterestedTagWeights(emptyMap(), dismissed)
        // Broad generic tags (including Modern Romance) must not be penalized
        assertFalse(weights.containsKey("modern"))
        assertFalse(weights.containsKey("urban"))
        assertFalse(weights.containsKey("现代"))
        assertFalse(weights.containsKey("现代言情"))
        assertFalse(weights.containsKey("modern romance"))
        // CJK + English pair collapses to a single canonical key (2 tags total, not 4)
        assertEquals(2, weights.size)
        assertTrue((weights[FeedContentFilter.canonicalTagKey("Horror")] ?: 0.0) > 0.0)
        assertTrue((weights[FeedContentFilter.canonicalTagKey("Zombie")] ?: 0.0) > 0.0)

        val similarHorror = card(201, "Another Zombie", tags = listOf("Horror", "Zombie"), rawTags = listOf("恐怖", "丧尸"))
        val blCard = card(202, "BL Drama", tags = listOf("Boys' Love", "Campus"), rawTags = listOf("男同", "校园"))
        val rom1 = card(203, "Romance 1", tags = listOf("Sweet Romance"), rawTags = listOf("甜宠"))
        val rom2 = card(204, "Romance 2", tags = listOf("Sweet Romance"), rawTags = listOf("甜宠"))
        val rom3 = card(205, "Romance 3", tags = listOf("Sweet Romance"), rawTags = listOf("甜宠"))

        val ranked = LocalTasteRanker.rankForYou(
            catalog = listOf(blCard, similarHorror, rom1, rom2, rom3),
            favIds = emptySet(),
            likeIds = emptySet(),
            history = listOf(
                WatchProgress(id = 202, ep = 1, t = 15, dur = 120, at = 1000L, title = "BL Drama", cover = "", tags = listOf("Boys' Love"))
            ),
            knownVideos = mapOf(202 to blCard),
            dislikedTagWeights = weights,
            blContentMode = BlContentMode.SHOW_LESS
        )
        assertTrue("Fresh Romance should rank above penalized horror and demoted BL", ranked.first().id in setOf(203, 204, 205))
        assertEquals("Diversity pass must never promote demoted BL ahead of normal dramas", 202, ranked.last().id)
    }

    @Test
    fun searchWordBoundariesPreventSubstringUnmutingOfShortTags() {
        val ntrCard = card(301, "Contract Story", tags = listOf("NTR"), rawTags = listOf("ntr"))
        val smCard = card(302, "Smart Move", tags = listOf("SM"), rawTags = listOf("sm"))
        val horrorCard = card(303, "Horror House", tags = listOf("Horror"), rawTags = listOf("恐怖"))
        val glCard = card(304, "Sisters", tags = listOf("Girls' Love"), rawTags = listOf("女同"))
        val normalCard = card(305, "Contract Marriage", tags = listOf("Sweet Romance"), rawTags = listOf("甜宠"))

        val prefs = FeedContentPreferences(
            blContentMode = BlContentMode.HIDE,
            hiddenTags = setOf("ntr", "sm", "恐怖", "女同")
        )
        // "Contract" contains "ntr", "Smart" contains "sm", "or" is inside "horror" — none should unmute
        assertEquals(listOf(305), FeedContentFilter.applyToSearchResults(listOf(ntrCard, normalCard), "Contract Marriage", prefs).map { it.id })
        assertEquals(listOf(305), FeedContentFilter.applyToSearchResults(listOf(smCard, normalCard), "Smart", prefs).map { it.id })
        assertEquals(listOf(305), FeedContentFilter.applyToSearchResults(listOf(horrorCard, normalCard), "or", prefs).map { it.id })
        // Explicit whole-word queries & preset aliases MUST unmute
        assertEquals(listOf(301, 305), FeedContentFilter.applyToSearchResults(listOf(ntrCard, normalCard), "NTR drama", prefs).map { it.id })
        assertEquals(listOf(304, 305), FeedContentFilter.applyToSearchResults(listOf(glCard, normalCard), "lesbian drama", prefs).map { it.id })
    }

    @Test
    fun hotSearchesFilterHidesAndDemotesBlAndMutedTags() {
        val blHot = HotSearchVideo(videoId = 1, title = "Chaoyun", plays = "2M", rawTags = listOf("男同"))
        val mutedHot = HotSearchVideo(videoId = 2, title = "Swap", plays = "1M", rawTags = listOf("性转"))
        val okHot = HotSearchVideo(videoId = 3, title = "Hero Returns", plays = "3M", rawTags = listOf("逆袭"))

        val hidePrefs = FeedContentPreferences(blContentMode = BlContentMode.HIDE, hiddenTags = setOf("性转"))
        assertEquals(listOf(3), FeedContentFilter.applyToHotSearches(listOf(blHot, mutedHot, okHot), emptyMap(), hidePrefs).map { it.videoId })

        val lessPrefs = FeedContentPreferences(blContentMode = BlContentMode.SHOW_LESS)
        assertEquals(listOf(2, 3, 1), FeedContentFilter.applyToHotSearches(listOf(blHot, mutedHot, okHot), emptyMap(), lessPrefs).map { it.videoId })
    }

    @Test
    fun cloudSettingsSanitizeFixesIeee754MinCcTextScaleAndGeminiZeroQuotaClassification() {
        // 0.65f.toDouble() == 0.6499999761581421 < 0.65 which failed firestore.rules >= 0.65
        val raw = CloudUserSettings(
            uid = "u1",
            ccTextScale = 0.65f.toDouble(),
            ccPosX = 0.50f.toDouble(),
            ccPosY = 0.86f.toDouble()
        )
        val sanitized = CloudUserSyncRepository.sanitizeSettings("u1", raw)
        assertTrue("ccTextScale must stay >= 0.65 after sanitization", (sanitized.ccTextScale ?: 0.0) >= 0.65)
        assertEquals(0.65, sanitized.ccTextScale ?: 0.0, 0.0001)

        assertTrue(
            "Model-scoped limit: 0 must be detected for model fallback",
            GeminiApiKeyPool.isModelScopedZeroQuota429(
                429,
                """{"error":{"message":"Quota exceeded for metric free_tier_requests, limit: 0, model: gemini-4-hydrogen"}}"""
            )
        )
        assertFalse(
            "Account-wide billing disabled must not be treated as model-scoped",
            GeminiApiKeyPool.isModelScopedZeroQuota429(
                429,
                """{"error":{"message":"Billing not enabled, limit: 0"}}"""
            )
        )
    }

    @Test
    fun mergeVideoCardForIndexPreservesRawTagsAndAuthorAndHtmlTitleNormalizationMatches() {
        val rich = VideoCard(
            id = 42,
            title = "Chaoyun",
            cover = "https://example.com/c.jpg",
            tags = listOf("Boys' Love"),
            rawTitle = "朝云",
            rawTags = listOf("男同", "古风"),
            author = Author(id = 7, name = "StarStudio")
        )
        val stripped = VideoCard(id = 42, title = "Chaoyun", cover = "")
        val merged = AuraViewModelHelpers.mergeVideoCardForIndex(rich, stripped)
        assertEquals(listOf("男同", "古风"), merged.rawTags)
        assertEquals("StarStudio", merged.author.name)
        assertEquals(7, merged.author.id)

        assertEquals("Love & Peace", DramaTranslator.formatDramaTitle("Love &amp; Peace"))
        val kw = DramaTranslator.reverseSearchKeywords("sweet romance")
        assertTrue("Broad tag keyword should be prioritized in reverseSearchKeywords", kw.contains("甜宠"))
    }

    @Test
    fun accountMergePreservesFeedPreferencesAndResetsGoogleLibraryTimestampForAdditiveSync() {
        val ctx = ApplicationProvider.getApplicationContext<android.content.Context>()
        val guestRepo = AuraRepository(ctx, accountKey = "guest_test_378")
        val googleRepo = AuraRepository(ctx, accountKey = "google_test_378")
        guestRepo.saveVaultState(
            PersistedVaultState(
                favs = setOf(101),
                blContentMode = BlContentMode.SHOW_LESS.name,
                hiddenTags = setOf("性转"),
                dismissedVideoIds = setOf(999),
                dislikedTagWeights = mapOf("恐怖" to 3.0)
            )
        )
        googleRepo.saveVaultState(
            PersistedVaultState(
                favs = setOf(202),
                libraryUpdatedAtMs = 1_700_000_000_000L
            )
        )
        val merged = googleRepo.mergeFromAccount("guest_test_378")
        org.junit.Assert.assertNotNull(merged)
        val mergedNonNull = merged!!
        assertEquals(setOf(101, 202), mergedNonNull.favs)
        assertTrue(mergedNonNull.libraryUpdatedAtMs > 1_700_000_000_000L)
        assertTrue("Google account merge must flag additive cloud merge", mergedNonNull.needsAdditiveCloudMerge)
        assertEquals(BlContentMode.SHOW_LESS.name, mergedNonNull.blContentMode)
        assertEquals(setOf("性转"), mergedNonNull.hiddenTags)
        assertEquals(setOf(999), mergedNonNull.dismissedVideoIds)
        assertEquals(3.0, mergedNonNull.dislikedTagWeights["恐怖"] ?: 0.0, 0.001)

        // Empty auto-backup must not overwrite a valid existing backup or create an empty zip
        val emptySnap = PersonalCcBackupManager.refreshAutoBackupPack(
            context = ctx,
            offlineEpisodeDirs = emptyList(),
            inMemoryTracks = emptyList(),
            librarySnapshot = DecodedUserLibrary(),
            mirrorToPublicDownloads = false,
            accountKey = "fresh_empty_acct_378"
        )
        assertFalse("Empty library + 0 CCs must not produce a shadowing backup zip", emptySnap.hasBackupZip)
    }

    @Test
    fun persistedVaultStateBackwardCompatibleJsonDefaultsToHideBl() {
        val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }
        val legacyJson = """{"themePreference":"LIGHT","ccEnabled":true}"""
        val decodedLegacy = json.decodeFromString<PersistedVaultState>(legacyJson)
        assertEquals(BlContentMode.HIDE.name, decodedLegacy.blContentMode)
        assertTrue(decodedLegacy.hiddenTags.isEmpty())
        assertTrue(decodedLegacy.dismissedVideoIds.isEmpty())

        val customized = PersistedVaultState(
            blContentMode = BlContentMode.SHOW_LESS.name,
            hiddenTags = setOf("性转", "ntr"),
            dismissedVideoIds = setOf(10, 20),
            dislikedTagWeights = mapOf("horror" to 1.5)
        )
        val roundTripped = json.decodeFromString<PersistedVaultState>(json.encodeToString(customized))
        assertEquals(BlContentMode.SHOW_LESS.name, roundTripped.blContentMode)
        assertEquals(setOf("性转", "ntr"), roundTripped.hiddenTags)
        assertEquals(setOf(10, 20), roundTripped.dismissedVideoIds)
        assertEquals(1.5, roundTripped.dislikedTagWeights["horror"] ?: 0.0, 0.001)
    }

    @Test
    fun geminiKeyPoolFinishesBestModelsOnCurrentKeyBeforeSwitchingApiKeyOnRateLimit() = kotlinx.coroutines.runBlocking {
        val ctx = ApplicationProvider.getApplicationContext<android.content.Context>()
        GeminiApiKeyPool.resetForTesting(ctx)
        try {
            val k1 = "AIzaSyPrimaryStudioKey00000000000001"
            val k2 = "AIzaSyBackupStudioKey000000000000002"
            GeminiApiKeyPool.addKeys(ctx, "$k1\n$k2", "StudioKey")

            val calls = mutableListOf<Pair<String, String>>()
            // 1. Key 1 primary model hits 429, Key 1 second-best model succeeds -> Key 2 must NOT be called yet
            GeminiApiKeyPool.testHttpExecutorOverride = { apiKey, model, _ ->
                calls.add(apiKey to model)
                if (apiKey == k1 && model == "gemini-4-hydrogen") {
                    GeminiApiKeyPool.RestCallResult(429, "", "RESOURCE_EXHAUSTED rate limit", 20L)
                } else {
                    GeminiApiKeyPool.RestCallResult(
                        200,
                        """{"detectedLanguage":"Chinese","cues":[{"startMs":0,"endMs":1500,"text":"From $model"}]}""",
                        "",
                        20L
                    )
                }
            }
            val (_, used1) = GeminiApiKeyPool.transcribeAudioChunkViaKeyPool(
                audioBytes = byteArrayOf(1, 2, 3, 4),
                mimeType = "audio/wav",
                systemInstruction = "Sys",
                promptText = "Prompt"
            )
            assertEquals("StudioKey #1", used1)
            assertEquals(
                listOf(k1 to "gemini-4-hydrogen", k1 to "gemini-3.5-flash-lite"),
                calls
            )

            // 2. Subsequent chunk stays sticky on Key 1's next best non-cooling model (gemini-3.5-flash-lite), still not touching Key 2
            calls.clear()
            val (_, used2) = GeminiApiKeyPool.transcribeAudioChunkViaKeyPool(
                audioBytes = byteArrayOf(1, 2, 3, 4),
                mimeType = "audio/wav",
                systemInstruction = "Sys",
                promptText = "Prompt"
            )
            assertEquals("StudioKey #1", used2)
            assertEquals(listOf(k1 to "gemini-3.5-flash-lite"), calls)

            // 3. Once ALL remaining models on Key 1 hit 429, pool rotates cleanly to Key 2 starting at Key 2's best model
            calls.clear()
            GeminiApiKeyPool.testHttpExecutorOverride = { apiKey, model, _ ->
                calls.add(apiKey to model)
                if (apiKey == k1) {
                    GeminiApiKeyPool.RestCallResult(429, "", "RESOURCE_EXHAUSTED rate limit", 20L)
                } else {
                    GeminiApiKeyPool.RestCallResult(
                        200,
                        """{"detectedLanguage":"Chinese","cues":[{"startMs":0,"endMs":1500,"text":"From Key 2 $model"}]}""",
                        "",
                        20L
                    )
                }
            }
            val (_, used3) = GeminiApiKeyPool.transcribeAudioChunkViaKeyPool(
                audioBytes = byteArrayOf(1, 2, 3, 4),
                mimeType = "audio/wav",
                systemInstruction = "Sys",
                promptText = "Prompt"
            )
            assertEquals("StudioKey #2", used3)
            assertEquals(k2 to "gemini-4-hydrogen", calls.last())
            assertTrue(
                "All remaining models on Key 1 must be tried before switching to Key 2",
                calls.count { it.first == k1 } == GeminiApiKeyPool.MODEL_CASCADE.size - 1
            )
        } finally {
            GeminiApiKeyPool.resetForTesting(ctx)
        }
    }

    @Test
    fun setCcEnabledPreservesDisabledAiCcPreference() {
        val ctx = ApplicationProvider.getApplicationContext<android.content.Context>()
        val repo = AuraRepository(ctx, accountKey = "test_aicc_toggle_${System.nanoTime()}")
        repo.saveVaultState(PersistedVaultState(ccEnabled = true, aiCcEnabled = true))
        val vm = AuraViewModel(repository = repo)
        try {
            vm.setAiCcEnabled(false)
            assertFalse(vm.uiState.value.aiCcEnabled)
            assertFalse(OfflineMediaPipeline.isAiCcGenerationAllowed())

            vm.setCcEnabled(false)
            assertFalse(vm.uiState.value.ccEnabled)
            assertFalse(OfflineMediaPipeline.isAiCcGenerationAllowed())

            vm.setCcEnabled(true)
            assertTrue(vm.uiState.value.ccEnabled)
            assertFalse("Re-enabling CC must keep AI CC disabled when user turned AI CC off", vm.uiState.value.aiCcEnabled)
            assertFalse(
                "Re-enabling CC must not allow AI CC generation when aiCcEnabled is false",
                OfflineMediaPipeline.isAiCcGenerationAllowed()
            )
        } finally {
            OfflineMediaPipeline.setAiCcGenerationAllowed(true)
            vm.prepareForSignOut()
        }
    }

    @Test
    fun geminiEmptyResponseDoesNotMarkHealthyKeyAsErrorAndTracksReadyModels() = kotlinx.coroutines.runBlocking {
        val ctx = ApplicationProvider.getApplicationContext<android.content.Context>()
        GeminiApiKeyPool.resetForTesting(ctx)
        try {
            val k1 = "AIzaSyEmptyRespHealthyKey0000000001"
            GeminiApiKeyPool.addKeys(ctx, k1, "EmptyRespKey")

            GeminiApiKeyPool.testHttpExecutorOverride = { _, _, _ ->
                GeminiApiKeyPool.RestCallResult(200, "", "", 15L)
            }
            var threwExhausted = false
            try {
                GeminiApiKeyPool.transcribeAudioChunkViaKeyPool(
                    audioBytes = byteArrayOf(1, 2, 3, 4),
                    mimeType = "audio/wav",
                    systemInstruction = "Sys",
                    promptText = "Prompt"
                )
            } catch (_: ApiKeyPoolExhaustedException) {
                threwExhausted = true
            }
            assertTrue("Expected ApiKeyPoolExhaustedException when all models return empty 200", threwExhausted)
            val entry = GeminiApiKeyPool.stateFlow.value.keys.first()
            assertTrue(
                "Empty/filtered 200 responses must not mark healthy key as ERROR",
                entry.status != ApiKeyHealthStatus.ERROR
            )
            assertEquals("Empty/filtered 200 responses must not apply cooldown", 0L, entry.cooldownUntilMs)
            assertEquals(GeminiApiKeyPool.MODEL_CASCADE.size, entry.totalModelCount)
            assertEquals(GeminiApiKeyPool.MODEL_CASCADE.size, entry.readyModelCount)
        } finally {
            GeminiApiKeyPool.resetForTesting(ctx)
        }
    }

    @Test
    fun geminiModelQuotaCooldownUpdatesReadyModelCountOnEntry() = kotlinx.coroutines.runBlocking {
        val ctx = ApplicationProvider.getApplicationContext<android.content.Context>()
        GeminiApiKeyPool.resetForTesting(ctx)
        try {
            val k1 = "AIzaSyQuotaTelemetryKey000000000001"
            GeminiApiKeyPool.addKeys(ctx, k1, "QuotaKey")

            GeminiApiKeyPool.testHttpExecutorOverride = { _, model, _ ->
                if (model == GeminiApiKeyPool.MODEL_CASCADE.first().modelName) {
                    GeminiApiKeyPool.RestCallResult(429, "", "RESOURCE_EXHAUSTED rate limit", 20L)
                } else {
                    GeminiApiKeyPool.RestCallResult(
                        200,
                        """{"detectedLanguage":"Chinese","cues":[{"startMs":0,"endMs":1500,"text":"Ready from $model"}]}""",
                        "",
                        20L
                    )
                }
            }
            GeminiApiKeyPool.transcribeAudioChunkViaKeyPool(
                audioBytes = byteArrayOf(1, 2, 3, 4),
                mimeType = "audio/wav",
                systemInstruction = "Sys",
                promptText = "Prompt"
            )
            val entry = GeminiApiKeyPool.stateFlow.value.keys.first()
            assertEquals(GeminiApiKeyPool.MODEL_CASCADE.size, entry.totalModelCount)
            assertEquals(GeminiApiKeyPool.MODEL_CASCADE.size - 1, entry.readyModelCount)
        } finally {
            GeminiApiKeyPool.resetForTesting(ctx)
        }
    }

    @Test
    fun contextFeedFilterPreservesFixedEpisodeNumbersInLockstep() {
        val straightA = card(id = 1, title = "Contract Bride", tags = listOf("Romance"))
        val blMiddle = card(id = 2, title = "Hidden Secret", tags = listOf("Boys' Love"), rawTags = listOf("男同"))
        val straightB = card(id = 3, title = "CEO Returns", tags = listOf("Modern"))

        // 1. BL Hide removes the middle item and keeps fixedEpisodeNumbers aligned [1, 9]
        val feed = SubScreen.ContextFeed(
            title = "Series Queue",
            items = listOf(straightA, blMiddle, straightB),
            initialIndex = 2,
            fixedEpisodeNumbers = listOf(1, 5, 9),
            offlineOnly = false
        )
        val filteredByBl = filterContextFeedPreservingEpisodes(
            screen = feed,
            prefs = FeedContentPreferences(blContentMode = BlContentMode.HIDE)
        )
        org.junit.Assert.assertNotNull(filteredByBl)
        assertEquals(listOf(1, 3), filteredByBl!!.items.map { it.id })
        assertEquals(listOf(1, 9), filteredByBl.fixedEpisodeNumbers)
        assertEquals(1, filteredByBl.initialIndex)

        // 2. excludeVideoId with duplicate videoId (multi-episode binge feed) keeps FIFO episode order
        val bingeFeed = SubScreen.ContextFeed(
            title = "Binge Queue",
            items = listOf(straightA, straightB, straightA),
            initialIndex = 2,
            fixedEpisodeNumbers = listOf(2, 7, 3),
            offlineOnly = false
        )
        val filteredByExclude = filterContextFeedPreservingEpisodes(
            screen = bingeFeed,
            prefs = FeedContentPreferences(blContentMode = BlContentMode.OFF),
            excludeVideoId = 3
        )
        org.junit.Assert.assertNotNull(filteredByExclude)
        assertEquals(listOf(1, 1), filteredByExclude!!.items.map { it.id })
        assertEquals(listOf(2, 3), filteredByExclude.fixedEpisodeNumbers)
        assertEquals(1, filteredByExclude.initialIndex)
    }

    @Test
    fun batchOfflineCcRespectsDisabledAiCcPreference() = kotlinx.coroutines.runBlocking {
        val ctx = ApplicationProvider.getApplicationContext<android.content.Context>()
        val repo = AuraRepository(ctx, accountKey = "test_batch_aicc_off_${System.nanoTime()}")
        val epDir = java.io.File(repo.offlineMediaDir(), "7771_ep1").apply { mkdirs() }
        val dummyMp4 = java.io.File(epDir, "episode.mp4").apply { writeBytes(ByteArray(1024) { 1 }) }
        repo.saveVaultState(
            PersistedVaultState(
                ccEnabled = true,
                aiCcEnabled = false,
                offlineOnlyMode = false,
                offlineEpisodes = listOf(
                    OfflineEpisode(
                        videoId = 7771,
                        epNum = 1,
                        title = "Offline Test Series",
                        epTitle = "EP 1",
                        cover = "",
                        videoUrl = "file://${dummyMp4.absolutePath}",
                        sizeBytes = dummyMp4.length(),
                        hasOfflineSubtitles = false
                    )
                )
            )
        )
        val vm = AuraViewModel(repository = repo)
        val prevOverride = VoiceSubtitleEngine.testChunkTranscriberOverride
        var transcriberCalls = 0
        VoiceSubtitleEngine.testChunkTranscriberOverride = { _ ->
            transcriberCalls++
            "English" to emptyList()
        }
        try {
            vm.generateMissingOfflineSubtitlesForSeries(7771)
            vm.batchOfflineCcJob?.join()
            assertEquals("Batch offline CC must not invoke AI transcriber when aiCcEnabled is false", 0, transcriberCalls)
        } finally {
            VoiceSubtitleEngine.testChunkTranscriberOverride = prevOverride
            vm.prepareForSignOut()
            epDir.deleteRecursively()
        }
    }

    @Test
    fun publicEditionAiHealthRecognizesColdStartVerifiedKeyAndCooldown() {
        val now = System.currentTimeMillis()
        val coldStartVerified = ApiKeyEntry(
            id = "k1",
            label = "Studio",
            maskedKey = "AIza...0001",
            enabled = true,
            status = ApiKeyHealthStatus.UNTESTED,
            lastVerifiedLiveAtMs = now - 60_000L
        )
        val coldStartHealth = SystemHealthChecker.evaluateAiCaptionHealth(
            snap = ApiKeyPoolSnapshot(keys = listOf(coldStartVerified), isPublicEdition = true),
            appCheckConfigured = false,
            appCheckError = null
        )
        assertEquals(
            "Cold-start previously verified Public Edition key must PASS System Health",
            HealthCheckStatus.PASS,
            coldStartHealth.status
        )

        val coolingDownKey = coldStartVerified.copy(
            status = ApiKeyHealthStatus.RATE_LIMITED,
            cooldownUntilMs = now + 60_000L
        )
        val cooldownHealth = SystemHealthChecker.evaluateAiCaptionHealth(
            snap = ApiKeyPoolSnapshot(keys = listOf(coolingDownKey), isPublicEdition = true),
            appCheckConfigured = false,
            appCheckError = null
        )
        assertEquals(HealthCheckStatus.WARN, cooldownHealth.status)
        assertTrue(
            "Cooldown warning must distinguish rate-limit cooldown from missing key",
            cooldownHealth.detail.contains("cooling down", ignoreCase = true)
        )

        val noKeysHealth = SystemHealthChecker.evaluateAiCaptionHealth(
            snap = ApiKeyPoolSnapshot(keys = emptyList(), isPublicEdition = true),
            appCheckConfigured = false,
            appCheckError = null
        )
        assertEquals(HealthCheckStatus.WARN, noKeysHealth.status)
        assertTrue(noKeysHealth.detail.contains("requires a live verified", ignoreCase = true))
    }

    @Test
    fun startupWarmupFilterAndAdtsBufferSizingBehaveSafely() {
        val blCard = card(901, "Hidden BL", tags = listOf("Boys' Love"), rawTags = listOf("男同"))
        val dismissedCard = card(902, "Dismissed Show", tags = listOf("Sweet Romance"), rawTags = listOf("甜宠"))
        val visibleCard = card(903, "Visible Lead", tags = listOf("Sweet Romance"), rawTags = listOf("甜宠"))

        val prefs = FeedContentPreferences(
            blContentMode = BlContentMode.HIDE,
            dismissedVideoIds = setOf(902)
        )
        val filtered = StartupWarmupManager.filterWarmupVideos(listOf(blCard, dismissedCard, visibleCard), prefs)
        assertEquals(listOf(903), filtered.map { it.id })

        // Small maxBytes < 4096 must not throw IllegalArgumentException; huge >2GB file must not overflow Int
        assertEquals(4096, EpisodeAudioExtractor.computeInitialAdtsBufferBytes(0L, 1024))
        assertEquals(4096, EpisodeAudioExtractor.computeInitialAdtsBufferBytes(5_000L, 16_000_000))
        assertEquals(2_000_000, EpisodeAudioExtractor.computeInitialAdtsBufferBytes(12_000_000L, 16_000_000))
        assertEquals(16_000_000, EpisodeAudioExtractor.computeInitialAdtsBufferBytes(3_000_000_000L, 16_000_000))
    }

    @Test
    fun communityPostsFilterRespectsBlMutedTagsDismissedVideoAndSearchQuery() {
        val blPost = com.aurastream.app.data.PostItem(
            id = 1, title = "BL Review", desc = "Discussion", content = "", cover = "",
            tags = listOf("Boys' Love"), hot = 500, rawTitle = "男同推荐"
        )
        val mutedPost = com.aurastream.app.data.PostItem(
            id = 2, title = "Swap Review", desc = "Discussion", content = "", cover = "",
            tags = listOf("Gender Swap"), hot = 300
        )
        val dismissedLinkedPost = com.aurastream.app.data.PostItem(
            id = 3, title = "Episode Breakdown", desc = "Discussion", content = "", cover = "",
            tags = listOf("Sweet Romance"), hot = 400, videoId = 777
        )
        val cleanPost = com.aurastream.app.data.PostItem(
            id = 4, title = "CEO Drama Review", desc = "Great plot", content = "", cover = "",
            tags = listOf("Sweet Romance"), hot = 800
        )
        val all = listOf(blPost, mutedPost, dismissedLinkedPost, cleanPost)
        val prefs = FeedContentPreferences(
            blContentMode = BlContentMode.HIDE,
            hiddenTags = setOf("性转"),
            dismissedVideoIds = setOf(777)
        )
        assertEquals(listOf(4), FeedContentFilter.applyToPosts(all, prefs).map { it.id })
        assertEquals(
            listOf(1, 4),
            FeedContentFilter.applyToPosts(all, prefs, query = "BL").map { it.id }
        )
        val showLess = FeedContentPreferences(blContentMode = BlContentMode.SHOW_LESS)
        assertEquals(listOf(2, 3, 4, 1), FeedContentFilter.applyToPosts(all, showLess).map { it.id })
    }

    @Test
    fun permanentUserIdGenerationGuestBlockingAndCloudSettingsSanitization() {
        val ctx = ApplicationProvider.getApplicationContext<android.content.Context>()
        val store = com.aurastream.app.data.LocalAccountStore(ctx)
        val googleKey = com.aurastream.app.data.LocalAccountStore.computeGoogleAccountKey("real_google_uid_01")
        val memberId = com.aurastream.app.data.LocalAccountStore.computePublicUserId(googleKey)
        assertTrue("Member ID must match AS-XXXXXXXX", memberId.matches(Regex("^AS-[A-Z0-9]{8}$")))
        assertEquals(memberId, com.aurastream.app.data.LocalAccountStore.computePublicUserId(googleKey))
        assertEquals("", com.aurastream.app.data.LocalAccountStore.computePublicUserId("guest_local"))
        assertTrue(com.aurastream.app.data.LocalAccountStore.isGuestAccountKey("guest_local"))
        assertTrue(com.aurastream.app.data.LocalAccountStore.isGuestAccountKey("Guest_99"))
        assertFalse(com.aurastream.app.data.LocalAccountStore.isGuestAccountKey(googleKey))

        assertTrue(CloudUserSyncRepository.isDisallowedGuestUid("guest_local"))
        assertTrue(CloudUserSyncRepository.isDisallowedGuestUid("anon_uid_1"))
        assertFalse(CloudUserSyncRepository.isDisallowedGuestUid("real_google_uid_01"))

        val sanitized = CloudUserSyncRepository.sanitizeSettings(
            "real_google_uid_01",
            CloudUserSettings(
                uid = "real_google_uid_01",
                aiCcEnabled = false,
                blContentMode = "HIDE",
                hiddenTags = listOf("ntr", "  "),
                dismissedVideoIds = listOf(101L, -5L, 0L, 202L),
                avatar = "file:///data/user/0/local_photo.jpg",
                avatarColor = "#0EA5E9",
                bio = "Clean drama viewer"
            )
        )
        assertEquals("real_google_uid_01", sanitized.userId)
        assertTrue(sanitized.memberId?.matches(Regex("^AS-[A-Z0-9]{8}$")) == true)
        assertEquals(false, sanitized.aiCcEnabled)
        assertEquals("HIDE", sanitized.blContentMode)
        assertEquals(listOf("ntr"), sanitized.hiddenTags)
        assertEquals(listOf(101L, 202L), sanitized.dismissedVideoIds)
        assertEquals("Local file avatar paths must be stripped before cloud upload", null, sanitized.avatar)
        assertEquals("#0EA5E9", sanitized.avatarColor)

        val extendedMap = CloudUserSyncRepository.toUpdateSettingsMap(sanitized)
        val legacyMap = CloudUserSyncRepository.toLegacyUpdateSettingsMap(sanitized)
        assertTrue(extendedMap.containsKey("memberId"))
        assertTrue(extendedMap.containsKey("userId"))
        assertFalse("Legacy fallback map must stay strictly compatible with baseline rules", legacyMap.containsKey("memberId"))

        // Guest purge cleans local guest vault & account metadata cleanly
        val guestRepo = AuraRepository(ctx, accountKey = com.aurastream.app.data.LocalAccountStore.GUEST_ACCOUNT_KEY)
        guestRepo.saveVaultState(PersistedVaultState(favs = setOf(555)))
        assertTrue(AuraRepository.hasLegacyGuestVaultData(ctx))
        AuraRepository.purgeGuestVault(ctx)
        store.purgeLegacyGuestSessionMetadata()
        assertFalse(AuraRepository.hasLegacyGuestVaultData(ctx))
    }

    @Test
    fun maxHiddenTagsMatchesFirestoreRulesCapOf40() {
        assertEquals(40, FeedContentFilter.MAX_HIDDEN_TAGS)
        val manyTags = (1..55).map { "customtag$it" }
        val sanitized = CloudUserSyncRepository.sanitizeSettings(
            "real_google_uid_02",
            CloudUserSettings(
                uid = "real_google_uid_02",
                hiddenTags = manyTags
            )
        )
        assertEquals(40, sanitized.hiddenTags?.size)
    }

    @Test
    fun legacyGuestApiKeyExportIsSideEffectFreeAndPurgeClearsIt() {
        val ctx = ApplicationProvider.getApplicationContext<android.content.Context>()
        GeminiApiKeyPool.resetForTesting(ctx)
        try {
            val guestKey = com.aurastream.app.data.LocalAccountStore.GUEST_ACCOUNT_KEY
            val memberKey = com.aurastream.app.data.LocalAccountStore.computeEmailAccountKey("member.mig@aurastream.test")
            GeminiApiKeyPool.setActiveAccount(ctx, guestKey)
            GeminiApiKeyPool.addKeys(ctx, "AIzaSyLegacyGuestMigrationKey00000001", "LegacyKey")
            assertTrue(GeminiApiKeyPool.hasLegacyGuestKeys(ctx))

            GeminiApiKeyPool.setActiveAccount(ctx, memberKey)
            assertEquals(memberKey, GeminiApiKeyPool.stateFlow.value.activeAccountKey)

            val exported = GeminiApiKeyPool.exportLegacyGuestKeysForMigration(ctx)
            assertEquals(1, exported.size)
            assertEquals("AIzaSyLegacyGuestMigrationKey00000001", exported.first().plainKey)
            assertEquals(
                "Exporting legacy guest keys must not mutate activeAccountKey",
                memberKey,
                GeminiApiKeyPool.stateFlow.value.activeAccountKey
            )

            GeminiApiKeyPool.purgeGuestAccountVault(ctx)
            assertFalse(GeminiApiKeyPool.hasLegacyGuestKeys(ctx))
        } finally {
            GeminiApiKeyPool.resetForTesting(ctx)
        }
    }

    @Test
    fun deleteAccountVaultCleansOrphanedAvatarsAndPerAccountOfflineOnlyCheckWorks() {
        val ctx = ApplicationProvider.getApplicationContext<android.content.Context>()
        val targetKey = "email_avatar_cleanup_target"
        val otherKey = "email_avatar_cleanup_other"
        val avatarsDir = java.io.File(ctx.filesDir, "avatars").apply { mkdirs() }
        val targetAvatar = java.io.File(avatarsDir, "avatar_${targetKey}_test.jpg").apply {
            writeBytes(byteArrayOf(1, 2, 3))
        }
        val otherAvatar = java.io.File(avatarsDir, "avatar_${otherKey}_keep.jpg").apply {
            writeBytes(byteArrayOf(4, 5, 6))
        }
        try {
            val targetRepo = AuraRepository(ctx, accountKey = targetKey)
            targetRepo.saveVaultState(PersistedVaultState(offlineOnlyMode = true))
            val otherRepo = AuraRepository(ctx, accountKey = otherKey)
            otherRepo.saveVaultState(PersistedVaultState(offlineOnlyMode = false))

            assertTrue(AuraRepository.isActiveAccountOfflineOnly(ctx, targetKey))
            assertFalse(AuraRepository.isActiveAccountOfflineOnly(ctx, otherKey))

            AuraRepository.deleteAccountVault(ctx, targetKey)
            assertFalse("Deleted account avatar must be cleaned up", targetAvatar.exists())
            assertTrue("Other account avatar must remain untouched", otherAvatar.exists())
            assertFalse(AuraRepository.isActiveAccountOfflineOnly(ctx, targetKey))
        } finally {
            targetAvatar.delete()
            otherAvatar.delete()
            AuraRepository.deleteAccountVault(ctx, otherKey)
        }
    }
}
