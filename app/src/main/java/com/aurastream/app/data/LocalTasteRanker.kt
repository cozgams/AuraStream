package com.aurastream.app.data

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
        knownVideos: Map<Int, VideoCard>
    ): Map<String, Double> {
        val weights = mutableMapOf<String, Double>()

        fun addTagWeight(rawTag: String, delta: Double) {
            val normalized = rawTag.trim().lowercase()
            if (normalized.isEmpty()) return
            weights[normalized] = (weights[normalized] ?: 0.0) + delta
        }

        favIds.forEach { id ->
            knownVideos[id]?.tags?.forEach { addTagWeight(it, 3.0) }
        }
        likeIds.forEach { id ->
            knownVideos[id]?.tags?.forEach { addTagWeight(it, 2.0) }
        }
        history.take(30).forEachIndexed { idx, progress ->
            val recencyDecay = (1.0 - (idx * 0.025)).coerceAtLeast(0.25)
            val completionRatio = if (progress.dur > 0) {
                (progress.t.toDouble() / progress.dur.toDouble()).coerceIn(0.15, 1.0)
            } else 0.4
            val signal = 2.2 * recencyDecay * completionRatio
            val tags = progress.tags.ifEmpty { knownVideos[progress.id]?.tags.orEmpty() }
            tags.forEach { addTagWeight(it, signal) }
        }

        return weights
    }

    fun rankForYou(
        catalog: List<VideoCard>,
        favIds: Set<Int>,
        likeIds: Set<Int>,
        history: List<WatchProgress>,
        knownVideos: Map<Int, VideoCard>
    ): List<VideoCard> {
        val deduped = catalog.distinctBy { it.id }
        if (deduped.size <= 2) return deduped

        val affinities = computeTagAffinities(favIds, likeIds, history, knownVideos)
        if (affinities.isEmpty()) return deduped

        val recentlyWatchedIds = history.take(12).map { it.id }.toSet()
        val maxAffinity = affinities.values.maxOrNull()?.coerceAtLeast(1.0) ?: 1.0

        return deduped.mapIndexed { index, card ->
            val tagScore = card.tags.sumOf { tag ->
                (affinities[tag.trim().lowercase()] ?: 0.0) / maxAffinity
            }
            val freshnessBonus = if (card.id !in recentlyWatchedIds) 0.55 else -0.35
            val originalOrderWeight = (deduped.size - index).toDouble() / deduped.size.toDouble() * 0.65
            val qualityBonus = if (card.score > 0.0) (card.score / 10.0) * 0.35 else 0.0
            val totalScore = tagScore * 1.45 + freshnessBonus + originalOrderWeight + qualityBonus
            card to totalScore
        }
            .sortedByDescending { it.second }
            .map { it.first }
    }
}
