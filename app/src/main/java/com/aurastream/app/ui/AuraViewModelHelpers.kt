package com.aurastream.app.ui

import com.aurastream.app.data.AuraSecurityGuard
import com.aurastream.app.data.VideoCard
import com.aurastream.app.data.extractSeasonBaseTitle
import java.util.Locale

/**
 * Pure feed deduplication, download progress reconciliation, error formatting,
 * and cloud-sync deferral helpers extracted from AuraViewModel.kt.
 *
 * This App Created by AAA. All rights reserved.
 */
internal object AuraViewModelHelpers {
    const val INBOUND_CLOUD_DEFER_WINDOW_MS: Long = 1_500L

    private val SERIES_KEY_STRIP_REGEX = Regex("""[^\p{L}\p{N}]+""")

    fun isGenericDramaTitle(title: String?): Boolean {
        val lower = title.orEmpty().trim().lowercase(Locale.ROOT)
        return lower.isEmpty() || lower == "short drama" || lower == "short dramas"
    }

    fun normalizeSeriesKey(title: String): String {
        val base = extractSeasonBaseTitle(title) ?: title.trim()
        return base.lowercase(Locale.ROOT).replace(SERIES_KEY_STRIP_REGEX, "")
    }

    /**
     * Merges an incoming VideoCard into an existing knownVideos entry without losing
     * better display titles, cover metadata, or original raw CJK keys needed for live translation.
     */
    fun mergeVideoCardForIndex(existing: VideoCard?, incoming: VideoCard): VideoCard {
        if (existing == null) return incoming
        val resolvedTitle = when {
            incoming.title.isNotBlank() && !isGenericDramaTitle(incoming.title) -> incoming.title
            existing.title.isNotBlank() && !isGenericDramaTitle(existing.title) -> existing.title
            else -> incoming.title.ifBlank { existing.title }
        }
        val resolvedAuthor = if (incoming.author.name.isNotBlank() || incoming.author.id > 0) {
            incoming.author
        } else {
            existing.author
        }
        return incoming.copy(
            title = resolvedTitle,
            rawTitle = incoming.rawTitle.ifBlank { existing.rawTitle },
            cover = incoming.cover.ifBlank { existing.cover },
            description = incoming.description.ifBlank { existing.description },
            rawDescription = incoming.rawDescription.ifBlank { existing.rawDescription },
            tags = incoming.tags.ifEmpty { existing.tags },
            rawTags = incoming.rawTags.ifEmpty { existing.rawTags },
            author = resolvedAuthor,
            score = if (incoming.score > 0.0) incoming.score else existing.score,
            episodeCount = maxOf(incoming.episodeCount, existing.episodeCount),
            totalEpisodes = maxOf(incoming.totalEpisodes, existing.totalEpisodes),
            isFinished = incoming.isFinished || existing.isFinished
        )
    }

    /**
     * Ensures the Home vertical feed shows one representative entry per drama franchise
     * so scrolling always moves to a distinct series.
     */
    fun dedupeHomeFeedSeries(
        candidates: List<VideoCard>,
        existing: List<VideoCard> = emptyList()
    ): List<VideoCard> {
        if (candidates.isEmpty()) return emptyList()
        val seenIds = existing.map { it.id }.toMutableSet()
        val seenSeriesKeys = existing.mapNotNull { card ->
            normalizeSeriesKey(card.title).takeIf { it.length >= 3 }
        }.toMutableSet()
        val result = ArrayList<VideoCard>(candidates.size)
        for (card in candidates) {
            if (!seenIds.add(card.id)) continue
            val key = normalizeSeriesKey(card.title)
            if (key.length >= 3 && !seenSeriesKeys.add(key)) {
                continue
            }
            result.add(card)
        }
        if (result.isEmpty() && existing.isEmpty()) {
            return candidates.distinctBy { it.id }
        }
        return result
    }

    /**
     * Ensures downloadedBytes, totalBytes, and progressPercent remain mathematically consistent
     * across active ticks, HLS/MP4 resumes, retries, and failures.
     */
    fun reconcileDownloadProgress(
        downloadedBytes: Long,
        totalBytes: Long,
        reportedPercent: Int
    ): Triple<Long, Long, Int> {
        val safeDownloaded = downloadedBytes.coerceAtLeast(0L)
        val safeTotal = if (totalBytes > 0L) maxOf(totalBytes, safeDownloaded) else 0L
        val safePercent = when {
            reportedPercent >= 100 && (safeTotal == 0L || safeDownloaded >= safeTotal) -> 100
            safeTotal > 0L && safeDownloaded >= safeTotal -> 99
            safeTotal > 0L && safeDownloaded > 0L -> ((safeDownloaded * 100L) / safeTotal).toInt().coerceIn(1, 99)
            else -> reportedPercent.coerceIn(0, 99)
        }
        return Triple(safeDownloaded, safeTotal, safePercent)
    }

    fun formatFriendlyDownloadError(raw: String?): String {
        val cleaned = AuraSecurityGuard.maskSecretDomains(raw).trim()
        if (cleaned.isEmpty()) return "Stream unavailable"
        val lower = cleaned.lowercase(Locale.ROOT)
        return when {
            lower.contains("storage full") -> cleaned.substringBefore("—").trim().take(48)
            lower.contains("low phone storage") -> cleaned.take(48)
            lower.contains("enospc") || lower.contains("no space left") || lower.contains("disk full") -> "Storage full · Free up space"
            lower.contains("http 401") || lower.contains("http 403") || lower.contains("link expired") -> "Link expired"
            lower.contains("http 404") || lower.contains("http 410") || lower.contains("episode unavailable") -> "Episode unavailable"
            lower.contains("http 429") || lower.contains("http 503") || lower.contains("server busy") -> "Server busy"
            lower.contains("http 5") || lower.contains("server error") -> "Server error"
            lower.contains("timed out") || lower.contains("timeout") -> "Connection timed out"
            lower.contains("unable to resolve host") || lower.contains("unknownhost") || lower.contains("no address") || lower.contains("no internet") -> "No internet"
            lower.contains("truncated") || lower.contains("incomplete") || lower.contains("eof") ||
                lower.contains("reset") || lower.contains("closed") || lower.contains("broken pipe") ||
                lower.contains("connection dropped") -> "Connection dropped"
            lower.contains("upstream returned") || lower.contains("valid hls playlist") ||
                lower.contains("empty body") || lower.contains("source error") -> "Source error"
            lower.contains("unable to resolve stream url") -> "Stream unavailable"
            lower.contains("local playback verification") || lower.contains("failed verification") -> "File verification failed"
            else -> cleaned.take(44)
        }
    }

    fun shouldDeferInboundCloudSettings(
        nowMs: Long,
        uploadActive: Boolean,
        lastLocalEditMs: Long,
        windowMs: Long = INBOUND_CLOUD_DEFER_WINDOW_MS
    ): Boolean {
        if (uploadActive) return true
        if (lastLocalEditMs <= 0L) return false
        val elapsedMs = nowMs - lastLocalEditMs
        return elapsedMs in 0L until windowMs
    }
}
