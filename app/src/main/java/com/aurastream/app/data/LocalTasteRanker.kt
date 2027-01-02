package com.aurastream.app.data

import java.util.Locale

/**
 * Pure on-device recommendation ranker that boosts catalog items matching the user's real
 * favorites, likes, and completed watch-history genres without any external tracking.
 * This App Created by AAA. All rights reserved.
 */
object LocalTasteRanker {

    fun computeTagAffinities(
        favIds: Set<Int>,
        likeIds: Set<Int>,
        history: List<WatchProgress>,
        knownVideos: Map<Int, VideoCard>,
        watchLaterIds: Set<Int> = emptySet(),
        remindedVideoIds: Set<Int> = emptySet()
    ): Map<String, Double> {
        val weights = mutableMapOf<String, Double>()

        fun addTagWeight(rawTag: String, delta: Double) {
            val normalized = rawTag.trim().lowercase(Locale.ROOT)
            if (normalized.isEmpty()) return
            weights[normalized] = (weights[normalized] ?: 0.0) + delta
        }

        remindedVideoIds.forEach { id ->
            knownVideos[id]?.tags?.forEach { addTagWeight(it, 3.6) }
        }
        favIds.forEach { id ->
            knownVideos[id]?.tags?.forEach { addTagWeight(it, 3.2) }
        }
        likeIds.forEach { id ->
            knownVideos[id]?.tags?.forEach { addTagWeight(it, 2.2) }
        }
        watchLaterIds.forEach { id ->
            knownVideos[id]?.tags?.forEach { addTagWeight(it, 2.5) }
        }
        history.take(35).forEachIndexed { idx, progress ->
            val recencyDecay = (1.0 - (idx * 0.022)).coerceAtLeast(0.25)
            val completionRatio = if (progress.dur > 0) {
                (progress.t.toDouble() / progress.dur.toDouble()).coerceIn(0.15, 1.0)
            } else 0.45
            val rewatchBonus = if (progress.ep > 1) 1.25 else 1.0
            val signal = 2.2 * recencyDecay * completionRatio * rewatchBonus
            val tags = progress.tags.ifEmpty { knownVideos[progress.id]?.tags.orEmpty() }
            tags.forEach { addTagWeight(it, signal) }
        }

        return weights
    }

    private val GENERIC_AUTHOR_NAMES = setOf(
        "creator",
        "unknown",
        "aurastream studio",
        "short drama"
    )

    internal fun computeAuthorAffinities(
        favIds: Set<Int>,
        likeIds: Set<Int>,
        history: List<WatchProgress>,
        knownVideos: Map<Int, VideoCard>,
        remindedVideoIds: Set<Int> = emptySet()
    ): Map<String, Double> {
        val weights = mutableMapOf<String, Double>()
        fun addAuthor(author: Author?, delta: Double) {
            val norm = author?.name?.trim()?.lowercase(Locale.ROOT).orEmpty()
            if (norm.isNotEmpty() && norm !in GENERIC_AUTHOR_NAMES) {
                weights[norm] = (weights[norm] ?: 0.0) + delta
            }
        }
        remindedVideoIds.forEach { id -> addAuthor(knownVideos[id]?.author, 2.2) }
        favIds.forEach { id -> addAuthor(knownVideos[id]?.author, 2.0) }
        likeIds.forEach { id -> addAuthor(knownVideos[id]?.author, 1.4) }
        history.take(25).forEachIndexed { idx, progress ->
            val decay = (1.0 - idx * 0.03).coerceAtLeast(0.3)
            addAuthor(knownVideos[progress.id]?.author, 1.2 * decay)
        }
        return weights
    }

    fun rankForYou(
        catalog: List<VideoCard>,
        favIds: Set<Int>,
        likeIds: Set<Int>,
        history: List<WatchProgress>,
        knownVideos: Map<Int, VideoCard>,
        watchLaterIds: Set<Int> = emptySet(),
        remindedVideoIds: Set<Int> = emptySet(),
        dislikedTagWeights: Map<String, Double> = emptyMap(),
        blContentMode: BlContentMode = BlContentMode.OFF,
        hiddenTags: Set<String> = emptySet()
    ): List<VideoCard> {
        val deduped = catalog.distinctBy { it.id }
        if (deduped.size <= 2) return deduped

        val affinities = computeTagAffinities(favIds, likeIds, history, knownVideos, watchLaterIds, remindedVideoIds)
            .filterKeys { key ->
                val canon = FeedContentFilter.canonicalTagKey(key)
                if (blContentMode != BlContentMode.OFF && FeedContentFilter.isBlTag(key)) return@filterKeys false
                if (hiddenTags.isNotEmpty() && canon in hiddenTags.map { FeedContentFilter.canonicalTagKey(it) }) {
                    return@filterKeys false
                }
                true
            }
        val authorAffinities = computeAuthorAffinities(favIds, likeIds, history, knownVideos, remindedVideoIds)
        val hasNegativeSignals = dislikedTagWeights.isNotEmpty() || blContentMode == BlContentMode.SHOW_LESS
        if (affinities.isEmpty() &&
            authorAffinities.isEmpty() &&
            watchLaterIds.isEmpty() &&
            remindedVideoIds.isEmpty() &&
            history.isEmpty() &&
            !hasNegativeSignals
        ) {
            return deduped
        }

        val maxAuthorAffinity = authorAffinities.values.maxOrNull()?.coerceAtLeast(1.0) ?: 1.0
        val recentlyWatchedIds = history.take(12).map { it.id }.toSet()
        val maxAffinity = affinities.values.maxOrNull()?.coerceAtLeast(1.0) ?: 1.0
        val maxDislikeWeight = dislikedTagWeights.values.maxOrNull()?.coerceAtLeast(1.0) ?: 1.0

        val scored = deduped.mapIndexed { index, card ->
            val rawTagScore = card.tags.sumOf { tag ->
                (affinities[tag.trim().lowercase(Locale.ROOT)] ?: 0.0) / maxAffinity
            }
            // Normalize by sqrt(tagCount) so tag-stuffed dramas cannot crowd out focused matches
            val tagScore = if (rawTagScore > 0.0) {
                rawTagScore / kotlin.math.sqrt(card.tags.size.coerceAtLeast(1).toDouble())
            } else {
                0.0
            }
            val canonicalCardTags = (card.rawTags + card.tags)
                .map { FeedContentFilter.canonicalTagKey(it) }
                .filter { it.isNotEmpty() }
                .distinct()
            val rawDislikeScore = canonicalCardTags.sumOf { canon ->
                val direct = dislikedTagWeights[canon] ?: 0.0
                val display = FeedContentFilter.displayLabelForCanonicalTag(canon).lowercase(Locale.ROOT)
                val legacy = dislikedTagWeights[display] ?: 0.0
                maxOf(direct, legacy) / maxDislikeWeight
            }
            val dislikePenalty = if (rawDislikeScore > 0.0) {
                (rawDislikeScore / kotlin.math.sqrt(canonicalCardTags.size.coerceAtLeast(1).toDouble())) * 1.35
            } else {
                0.0
            }
            val blDemotionPenalty = if (blContentMode == BlContentMode.SHOW_LESS && FeedContentFilter.isBlContent(card)) {
                3.5
            } else {
                0.0
            }
            val authorKey = card.author?.name?.trim()?.lowercase(Locale.ROOT).orEmpty()
            val authorScore = if (authorKey.isNotEmpty() && authorKey !in GENERIC_AUTHOR_NAMES) {
                (authorAffinities[authorKey] ?: 0.0) / maxAuthorAffinity
            } else {
                0.0
            }
            val savedUnwatchedBonus = if (card.id in watchLaterIds && card.id !in recentlyWatchedIds) 0.45 else 0.0
            val remindedOngoingBonus = if (card.id in remindedVideoIds && !card.isFinished) 0.50 else 0.0
            val freshnessBonus = if (card.id !in recentlyWatchedIds) 0.55 else -0.35
            val originalOrderWeight = (deduped.size - index).toDouble() / deduped.size.toDouble() * 0.65
            val qualityBonus = if (card.score > 0.0) (card.score / 10.0) * 0.35 else 0.0
            val totalScore = tagScore * 1.45 +
                authorScore * 0.40 +
                savedUnwatchedBonus +
                remindedOngoingBonus +
                freshnessBonus +
                originalOrderWeight +
                qualityBonus -
                dislikePenalty -
                blDemotionPenalty
            card to totalScore
        }.sortedByDescending { it.second }

        // Diversity pass: prevent 3+ consecutive items with the exact same primary tag at the top of For You
        val remaining = scored.toMutableList()
        val diversified = ArrayList<VideoCard>(scored.size)
        var lastPrimaryTag = ""
        var sameTagStreak = 0
        while (remaining.isNotEmpty()) {
            val pickIdx = if (sameTagStreak >= 2 && lastPrimaryTag.isNotEmpty()) {
                val altIdx = remaining.indexOfFirst { (card, _) ->
                    val notDemotedBl = blContentMode != BlContentMode.SHOW_LESS || !FeedContentFilter.isBlContent(card)
                    notDemotedBl && card.tags.firstOrNull()?.trim()?.lowercase(Locale.ROOT).orEmpty() != lastPrimaryTag
                }
                if (altIdx in 0..4) altIdx else 0
            } else {
                0
            }
            val chosen = remaining.removeAt(pickIdx).first
            val primaryTag = chosen.tags.firstOrNull()?.trim()?.lowercase(Locale.ROOT).orEmpty()
            if (primaryTag.isNotEmpty() && primaryTag == lastPrimaryTag) {
                sameTagStreak++
            } else {
                lastPrimaryTag = primaryTag
                sameTagStreak = 1
            }
            diversified.add(chosen)
        }
        return diversified
    }
}
