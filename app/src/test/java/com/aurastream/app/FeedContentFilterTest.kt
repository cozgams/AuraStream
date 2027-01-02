package com.aurastream.app

import com.aurastream.app.data.AuraApiClient
import com.aurastream.app.data.BlContentMode
import com.aurastream.app.data.DramaTranslator
import com.aurastream.app.data.FeedContentFilter
import com.aurastream.app.data.FeedContentPreferences
import com.aurastream.app.data.LocalTasteRanker
import com.aurastream.app.data.PersistedVaultState
import com.aurastream.app.data.RankItem
import com.aurastream.app.data.TagGroup
import com.aurastream.app.data.TagItem
import com.aurastream.app.data.VideoCard
import com.aurastream.app.data.WatchProgress
import com.aurastream.app.data.parseVideoCards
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
    fun notInterestedRecordsSpecificDislikedTagsAndLocalTasteRankerDemotesThem() {
        val dismissed = card(
            id = 200,
            title = "Horror Story",
            tags = listOf("Modern", "Urban", "Horror", "Zombie"),
            rawTags = listOf("现代", "都市", "恐怖", "丧尸")
        )
        val weights = FeedContentFilter.recordNotInterestedTagWeights(emptyMap(), dismissed)
        // Broad generic tags must not be penalized
        assertFalse(weights.containsKey("modern"))
        assertFalse(weights.containsKey("urban"))
        assertFalse(weights.containsKey("现代"))
        // Specific tags must be penalized
        assertTrue((weights["horror"] ?: 0.0) > 0.0)
        assertTrue((weights["zombie"] ?: 0.0) > 0.0)

        val similarHorror = card(201, "Another Zombie", tags = listOf("Horror", "Zombie"), rawTags = listOf("恐怖", "丧尸"))
        val blCard = card(202, "BL Drama", tags = listOf("Boys' Love", "Campus"), rawTags = listOf("男同", "校园"))
        val freshRomance = card(203, "Fresh Romance", tags = listOf("Sweet Romance"), rawTags = listOf("甜宠"))

        val ranked = LocalTasteRanker.rankForYou(
            catalog = listOf(blCard, similarHorror, freshRomance),
            favIds = emptySet(),
            likeIds = emptySet(),
            history = listOf(
                WatchProgress(id = 202, ep = 1, t = 15, dur = 120, at = 1000L, title = "BL Drama", cover = "", tags = listOf("Boys' Love"))
            ),
            knownVideos = mapOf(202 to blCard),
            dislikedTagWeights = weights,
            blContentMode = BlContentMode.SHOW_LESS
        )
        assertEquals("Fresh Romance should rank above penalized horror and demoted BL", 203, ranked.first().id)
        assertEquals("BL should be pushed to the bottom in SHOW_LESS mode", 202, ranked.last().id)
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
}
