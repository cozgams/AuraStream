package com.aurastream.app.data

import kotlinx.serialization.Serializable

@Serializable
data class Author(
    val id: Int,
    val name: String,
    val avatar: String = "",
    val followers: Int = 0,
    val isFollowing: Boolean = false
)

@Serializable
data class VideoCard(
    val id: Int,
    val title: String,
    val cover: String,
    val description: String = "",
    val tags: List<String> = emptyList(),
    val score: Double = 0.0,
    val episodeCount: Int = 1,
    val totalEpisodes: Int = 1,
    val duration: String = "",
    val hot: Int = 0,
    val likeCount: Int = 0,
    val collectCount: Int = 0,
    val commentCount: Int = 0,
    val isFinished: Boolean = true,
    val isOriginal: Int = 1,
    val cate: String = "ai-duanju",
    val author: Author = Author(0, "", "", 0),
    val rawTitle: String = "",
    val rawDescription: String = "",
    val rawTags: List<String> = emptyList()
)

@Serializable
data class Episode(
    val epNum: Int,
    val title: String,
    val duration: Int = 0,
    val status: Int = 1,
    val videoUrl: String = "",
    val videoUrlHevc: String = ""
)

@Serializable
data class Detail(
    val id: Int,
    val title: String,
    val description: String,
    val cover: String,
    val tags: List<String>,
    val score: Double,
    val episodeCount: Int,
    val totalEpisodes: Int,
    val episodes: List<Episode>,
    val likeCount: Int,
    val collectCount: Int,
    val commentCount: Int,
    val hotCount: Int,
    val author: Author,
    val videoUrl: String,
    val videoUrlHevc: String = "",
    val isFinished: Boolean = true,
    val isOriginal: Int = 1,
    val rawTitle: String = "",
    val rawDescription: String = "",
    val rawTags: List<String> = emptyList()
)

@Serializable
data class PlayInfo(
    val id: Int,
    val epNum: Int,
    val duration: Int,
    val title: String,
    val videoUrl: String,
    val videoUrlHevc: String = "",
    val fallbackVideoUrl: String = "",
    val subtitles: List<SubtitleCue> = emptyList(),
    val headers: Map<String, String> = emptyMap()
)

@Serializable
data class SubtitleCue(
    val startSec: Double,
    val endSec: Double,
    val text: String
) {
    val startMs: Long get() = Math.round(startSec * 1000.0)
    val endMs: Long get() = Math.round(endSec * 1000.0)

    constructor(startSec: Float, endSec: Float, text: String) : this(
        startSec = startSec.toDouble(),
        endSec = endSec.toDouble(),
        text = text
    )

    constructor(startMs: Long, endMs: Long, text: String) : this(
        startSec = startMs / 1000.0,
        endSec = endMs / 1000.0,
        text = text
    )
}

@Serializable
data class RankItem(
    val rank: Int,
    val videoId: Int,
    val title: String,
    val cover: String,
    val tags: List<String>,
    val score: Double,
    val cateName: String,
    val episodeCount: Int,
    val isFinished: Boolean,
    val metricLabel: String,
    val metricValue: Int,
    val playCount: Int,
    val likeCount: Int,
    val commentCount: Int,
    val collectCount: Int,
    val rawTitle: String = "",
    val rawTags: List<String> = emptyList()
)

@Serializable
data class CommentItem(
    val id: Int,
    val userId: Int,
    val nickname: String,
    val avatarColor: String,
    val text: String,
    val time: String,
    val likeCount: Int,
    val liked: Boolean = false,
    val replyCount: Int = 0,
    val isPinned: Boolean = false,
    val ipRegion: String = "Global"
)

@Serializable
data class PostItem(
    val id: Int,
    val title: String,
    val desc: String,
    val content: String,
    val cover: String,
    val tags: List<String>,
    val hot: Int,
    val videoUrl: String = "",
    val videoId: Int = 0,
    val author: Author = Author(0, "", "", 0),
    val likeCount: Int = 0,
    val commentCount: Int = 0,
    val collectCount: Int = 0,
    val createdAt: String = "",
    val images: List<String> = emptyList(),
    val rawTitle: String = "",
    val rawDesc: String = "",
    val rawContent: String = ""
) {
    val hasVideo: Boolean
        get() = videoUrl.isNotBlank() || videoId > 0

    val galleryImages: List<String>
        get() = (listOf(cover) + images)
            .map { it.trim() }
            .filter { it.isNotBlank() }
            .distinct()
}

@Serializable
data class TopicCard(
    val id: Int,
    val title: String,
    val slug: String,
    val cover: String,
    val intro: String,
    val videoCount: Int
)

@Serializable
data class TagItem(
    val id: Int,
    val name: String,
    val slug: String,
    val hotScore: Int = 0,
    val isHot: Boolean = false,
    val rawName: String = ""
)

internal fun TagItem.scrollKey(): String = slug.ifBlank { rawName.ifBlank { name } }

@Serializable
data class TagGroup(
    val id: Int,
    val name: String,
    val tags: List<TagItem>
)

@Serializable
data class HotSearchVideo(
    val videoId: Int,
    val title: String,
    val plays: String,
    val rawTitle: String = "",
    val tags: List<String> = emptyList(),
    val rawTags: List<String> = emptyList()
)

@Serializable
data class UserProfile(
    val id: Int,
    val username: String,
    val nickname: String,
    val avatar: String = "",
    val avatarColor: String = "#1A73E8",
    val sign: String = "AuraStream Viewer",
    val desc: String = "",
    val userType: String = "local",
    val userId: String = ""
)

@Serializable
data class WatchProgress(
    val id: Int,
    val ep: Int,
    val t: Int,
    val dur: Int,
    val at: Long,
    val title: String,
    val cover: String,
    val tags: List<String> = emptyList(),
    val episodeCount: Int = 60,
    val isFinished: Boolean = true
)

@Serializable
data class OfflineEpisode(
    val videoId: Int,
    val epNum: Int,
    val title: String,
    val epTitle: String,
    val cover: String,
    val videoUrl: String,
    val sizeBytes: Long,
    val quality: String = "HEVC HD",
    val downloadedAt: Long = System.currentTimeMillis(),
    val hasOfflineSubtitles: Boolean = false
)

data class ActiveDownload(
    val key: String,
    val videoId: Int,
    val epNum: Int,
    val title: String,
    val cover: String,
    val progressPercent: Int,
    val speedBytesPerSec: Long,
    val totalBytes: Long,
    val downloadedBytes: Long,
    val paused: Boolean = false,
    val waitingReason: String? = null,
    val retryCount: Int = 0,
    val maxRetries: Int = 5,
    val failedReason: String? = null,
    val isActivelyDownloading: Boolean = false
)

@Serializable
data class PendingDownloadTask(
    val videoId: Int,
    val epNum: Int,
    val title: String,
    val cover: String,
    val qualityName: String = DownloadQuality.HEVC.name,
    val paused: Boolean = false,
    val userPaused: Boolean = paused,
    val failedReason: String? = null,
    val downloadedBytes: Long = 0L,
    val totalBytes: Long = 0L
)

@Serializable
data class LineItem(
    val name: String,
    val url: String,
    val host: String,
    val tier: String = "main"
)

data class LineProbeResult(
    val url: String,
    val name: String,
    val host: String,
    val ok: Boolean,
    val ms: Long,
    val status: Int?,
    val error: String? = null
)

enum class ThemePreference(val label: String) {
    SYSTEM("System"),
    LIGHT("Light"),
    DARK("Dark")
}

enum class AccentColor(val id: String, val label: String, val darkPrimaryHex: Long, val lightPrimaryHex: Long) {
    BLUE("blue", "Electric Blue", 0xFF2563EB, 0xFF1D4ED8),
    CYAN("cyan", "Cyan", 0xFF0891B2, 0xFF0E7490),
    EMERALD("emerald", "Emerald", 0xFF059669, 0xFF047857),
    ROSE("rose", "Rose", 0xFFE11D48, 0xFFBE123C),
    AMBER("amber", "Amber", 0xFFD97706, 0xFFB45309),
    VIOLET("violet", "Violet", 0xFF7C3AED, 0xFF6D28D9)
}

enum class ProxyMode(val id: String, val label: String) {
    SYSTEM("system", "System Proxy"),
    CUSTOM("custom", "Custom Proxy"),
    OFF("off", "Direct Connection")
}

enum class DownloadQuality(val id: String, val label: String) {
    HEVC("hevc", "Data Saver (HEVC ~40% smaller)"),
    STANDARD("standard", "Standard HD (Universal)"),
    AUTO("auto", "Auto (Best Available)")
}

enum class StreamQualityMode(val id: String, val label: String, val subtitle: String) {
    AUTO("auto", "Auto", "Adaptive"),
    HIGH("high", "High", "HD / HEVC"),
    DATA_SAVER("data_saver", "Data Saver", "540p · Low data")
}

enum class VideoScaleMode(val label: String) {
    SHORTS("Smart"),
    FILL("Fill"),
    FIT("Original")
}

enum class CcTextSize(val label: String, val fontSp: Float, val lineHeightSp: Float) {
    SMALL("Small", 12.5f, 16.5f),
    MEDIUM("Medium", 14.5f, 19f),
    LARGE("Large", 17f, 22f)
}

enum class CcStyle(val label: String) {
    STUDIO("Studio"),
    CINEMA("Cinema"),
    HIGH_CONTRAST("Contrast")
}

data class NetDiagReport(
    val verdict: String,
    val summary: String,
    val advice: String,
    val baseLine: String,
    val dnsOk: Boolean,
    val dnsMs: Long,
    val tcpOk: Boolean,
    val tcpMs: Long,
    val httpStatus: Int,
    val httpMs: Long,
    val proxyMode: String,
    val strictSecurity: Boolean,
    val rawText: String
)

data class WifiLinkMetrics(
    val isConnected: Boolean = true,
    val isWifi: Boolean = false,
    val transportLabel: String = "Checking network...",
    val linkSpeedMbps: Int = 0,
    val downstreamCapMbps: Int = 0,
    val signalBars: Int = 0,
    val frequencyLabel: String = "",
    val turboLockHeld: Boolean = false
)

@Serializable
data class EpisodeReminder(
    val videoId: Int,
    val title: String,
    val cover: String = "",
    val lastKnownEpisodeCount: Int = 1,
    val latestSeenEpisodeCount: Int = 1,
    val isFinished: Boolean = false,
    val addedAt: Long = System.currentTimeMillis(),
    val lastCheckedAt: Long = 0L,
    val lastNewEpisodeAt: Long = 0L
) {
    val newEpisodeCount: Int
        get() = (lastKnownEpisodeCount - latestSeenEpisodeCount).coerceAtLeast(0)

    val hasNewEpisodes: Boolean
        get() = newEpisodeCount > 0
}

@Serializable
data class DramaCollection(
    val id: String,
    val name: String,
    val videoIds: List<Int> = emptyList(),
    val createdAt: Long = System.currentTimeMillis(),
    val updatedAt: Long = System.currentTimeMillis()
)
