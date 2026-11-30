package com.aurastream.app.data

import android.content.Context
import android.content.SharedPreferences
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.File

@Serializable
data class PersistedVaultState(
    val likes: Set<Int> = emptySet(),
    val favs: Set<Int> = emptySet(),
    val watchLater: Set<Int> = emptySet(),
    val follows: Set<Int> = emptySet(),
    val history: List<WatchProgress> = emptyList(),
    val searchHist: List<String> = emptyList(),
    val offlineEpisodes: List<OfflineEpisode> = emptyList(),
    val themePreference: String = ThemePreference.LIGHT.name,
    val accentColor: String = AccentColor.BLUE.name,
    val muteOnStartup: Boolean = false,
    val swipeEp: Boolean = true,
    val stopAfterOneEp: Boolean = false,
    val preferHevc: Boolean = true,
    val autoLine: Boolean = true,
    val strictSecurity: Boolean = false,
    val proxyMode: String = ProxyMode.SYSTEM.name,
    val customProxyUrl: String = "",
    val downloadQuality: String = DownloadQuality.AUTO.name,
    val streamQualityMode: String = StreamQualityMode.AUTO.name,
    val wifiOnlyDownload: Boolean = false,
    val autoDownloadNext: Boolean = false,
    val autoDeleteWatched: Boolean = false,
    val fullEpisodePreCache: Boolean = true,
    val nextEpisodePreload: Boolean = true,
    val autoSkipIntroSec: Int = 0,
    val audioSyncOffsetMs: Int = 0,
    val subtitleSettings: SubtitleSettings = SubtitleSettings(),
    val userProfile: UserProfile? = null,
    val customBaseLineUrl: String = AuraApiClient.DEFAULT_BASE_URL,
    val pendingDownloads: List<PendingDownloadTask> = emptyList()
)

class AuraRepository internal constructor(
    private val context: Context?,
    private val prefs: SharedPreferences,
    private val mediaDirOverride: File? = null,
    private val accountKey: String = "default"
) {
    constructor(
        context: Context,
        accountKey: String = "default"
    ) : this(
        context = context.applicationContext,
        prefs = context.applicationContext.getSharedPreferences("aurastream_state_v3", Context.MODE_PRIVATE),
        mediaDirOverride = null,
        accountKey = accountKey
    )

    private val scopedKey: String = if (accountKey.isBlank() || accountKey == "default") {
        "vault_json_v3"
    } else {
        "vault_json_v3_$accountKey"
    }
    private val backupKey: String = "${scopedKey}_backup"

    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }

    val api = AuraApiClient

    fun offlineMediaDir(): File {
        val dir = mediaDirOverride ?: File(requireNotNull(context).filesDir, "offline_media")
        return dir.apply {
            if (!exists()) mkdirs()
        }
    }

    fun availableStorageBytes(): Long {
        return runCatching {
            val dir = offlineMediaDir()
            val usable = dir.usableSpace
            if (usable > 0L) usable else 4L * 1024L * 1024L * 1024L
        }.getOrDefault(4L * 1024L * 1024L * 1024L)
    }

    fun totalStorageBytes(): Long {
        return runCatching {
            val dir = offlineMediaDir()
            val total = dir.totalSpace
            if (total > 0L) total else 32L * 1024L * 1024L * 1024L
        }.getOrDefault(32L * 1024L * 1024L * 1024L)
    }

    fun hasEnoughStorageForDownload(additionalBytes: Long = 0L): Boolean {
        return availableStorageBytes() >= (MIN_FREE_STORAGE_RESERVE_BYTES + additionalBytes.coerceAtLeast(0L))
    }

    fun estimateDownloadableEpisodeCount(
        quality: DownloadQuality,
        existingEpisodes: List<OfflineEpisode> = emptyList()
    ): Int {
        return calculateDownloadableEpisodeCount(
            freeBytes = availableStorageBytes(),
            quality = quality,
            existingEpisodes = existingEpisodes
        )
    }

    fun isOnWifi(): Boolean {
        val ctx = context ?: return true
        return runCatching {
            val cm = ctx.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
                ?: return true
            val network = cm.activeNetwork ?: return false
            val caps = cm.getNetworkCapabilities(network) ?: return false
            caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) ||
                caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET)
        }.getOrDefault(true)
    }

    fun isNetworkAvailable(): Boolean {
        val ctx = context ?: return true
        return runCatching {
            val cm = ctx.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
                ?: return true
            val network = cm.activeNetwork ?: return false
            val caps = cm.getNetworkCapabilities(network) ?: return false
            caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) &&
                (caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) ||
                    caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) ||
                    caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) ||
                    caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN))
        }.getOrDefault(true)
    }

    @Synchronized
    fun loadVaultState(): PersistedVaultState {
        val scopedRaw = prefs.getString(scopedKey, null)
        val backupRaw = prefs.getString(backupKey, null)
        val migratingLegacy = scopedRaw.isNullOrBlank() && backupRaw.isNullOrBlank() && scopedKey != "vault_json_v3"
        val candidates = buildList {
            if (!scopedRaw.isNullOrBlank()) add(scopedRaw to false)
            if (!backupRaw.isNullOrBlank()) add(backupRaw to true)
            if (migratingLegacy) {
                prefs.getString("vault_json_v3", null)?.takeIf { it.isNotBlank() }?.let { add(it to false) }
            }
        }
        for ((raw, recoveredFromBackup) in candidates) {
            try {
                val parsed = json.decodeFromString<PersistedVaultState>(raw)
                api.preferHevc = parsed.preferHevc
                api.strictSecurity = parsed.strictSecurity
                val loadedProxyMode = runCatching { ProxyMode.valueOf(parsed.proxyMode) }.getOrDefault(ProxyMode.SYSTEM)
                if (api.proxyMode != loadedProxyMode || api.customProxyUrl != parsed.customProxyUrl.trim()) {
                    api.setProxyConfig(loadedProxyMode, parsed.customProxyUrl)
                }
                val targetBase = parsed.customBaseLineUrl.ifBlank { AuraApiClient.DEFAULT_BASE_URL }
                if (api.currentBase != targetBase) {
                    api.baseLineUrl = targetBase
                }
                val validOffline = parsed.offlineEpisodes.filter { ep ->
                    isOfflineMediaPlayable(ep.videoUrl)
                }
                val lightMigratedKey = "light_theme_migrated_v4_$scopedKey"
                val shouldMigrateLight = !prefs.getBoolean(lightMigratedKey, false)
                val effectiveTheme = if (shouldMigrateLight) {
                    ThemePreference.LIGHT.name
                } else {
                    parsed.themePreference
                }
                val cleaned = parsed.copy(
                    offlineEpisodes = validOffline,
                    themePreference = effectiveTheme
                )
                val offlinePruned = validOffline.size != parsed.offlineEpisodes.size
                if (shouldMigrateLight) {
                    prefs.edit().putBoolean(lightMigratedKey, true).apply()
                    saveVaultState(cleaned)
                } else if (recoveredFromBackup || (offlinePruned && !migratingLegacy)) {
                    saveVaultState(cleaned)
                }
                if (migratingLegacy) {
                    saveVaultState(cleaned)
                    prefs.edit().remove("vault_json_v3").apply()
                }
                return cleaned
            } catch (_: Exception) {
                // Try next candidate (backup or legacy) before falling back to clean state
            }
        }
        val clean = PersistedVaultState()
        prefs.edit().putBoolean("light_theme_migrated_v4_$scopedKey", true).apply()
        saveVaultState(clean)
        return clean
    }

    @Synchronized
    fun saveVaultState(state: PersistedVaultState) {
        api.preferHevc = state.preferHevc
        api.strictSecurity = state.strictSecurity
        runCatching {
            val encoded = json.encodeToString(state)
            prefs.edit()
                .putString(scopedKey, encoded)
                .putString(backupKey, encoded)
                .apply()
        }
    }

    fun mergeFromAccount(sourceAccountKey: String) {
        if (sourceAccountKey.isBlank() || sourceAccountKey == accountKey) return
        val sourceRaw = prefs.getString("vault_json_v3_$sourceAccountKey", null) ?: return
        val source = runCatching { json.decodeFromString<PersistedVaultState>(sourceRaw) }.getOrNull() ?: return
        val target = loadVaultState()
        val mergedHistory = (target.history + source.history)
            .sortedByDescending { it.at }
            .distinctBy { it.id }
            .take(40)
        val mergedOffline = (target.offlineEpisodes + source.offlineEpisodes)
            .filter { isOfflineMediaPlayable(it.videoUrl) }
            .distinctBy { "${it.videoId}:${it.epNum}" }
        val merged = target.copy(
            likes = target.likes + source.likes,
            favs = target.favs + source.favs,
            watchLater = target.watchLater + source.watchLater,
            follows = target.follows + source.follows,
            history = mergedHistory,
            searchHist = (target.searchHist + source.searchHist).distinct().take(20),
            offlineEpisodes = mergedOffline
        )
        saveVaultState(merged)
    }

    fun syncDownloadNotification(activeDownloads: Map<String, ActiveDownload>) {
        val ctx = context ?: return
        DownloadForegroundService.sync(ctx, activeDownloads)
    }

    fun measureDirectoryBytes(dir: File): Long {
        if (!dir.exists()) return 0L
        return runCatching {
            dir.walkTopDown().filter { it.isFile }.sumOf { it.length() }
        }.getOrDefault(0L)
    }

    fun offlineDownloadsTotalBytes(): Long = measureDirectoryBytes(offlineMediaDir())

    companion object {
        const val MIN_FREE_STORAGE_RESERVE_BYTES: Long = 50L * 1024L * 1024L // 50 MB safety reserve
        const val DEFAULT_HEVC_EPISODE_BYTES: Long = 14L * 1024L * 1024L // ~14 MB per short drama episode (H.265)
        const val DEFAULT_STANDARD_EPISODE_BYTES: Long = 24L * 1024L * 1024L // ~24 MB per short drama episode (H.264)

        fun estimateAverageEpisodeBytes(
            quality: DownloadQuality,
            existingEpisodes: List<OfflineEpisode> = emptyList()
        ): Long {
            val defaultForQuality = if (
                quality == DownloadQuality.HEVC ||
                (quality == DownloadQuality.AUTO && AuraApiClient.preferHevc)
            ) {
                DEFAULT_HEVC_EPISODE_BYTES
            } else {
                DEFAULT_STANDARD_EPISODE_BYTES
            }
            val matching = existingEpisodes.filter { it.sizeBytes >= 256L * 1024L }
            if (matching.isEmpty()) return defaultForQuality
            val avg = matching.sumOf { it.sizeBytes } / matching.size
            return avg.coerceIn(2L * 1024L * 1024L, 120L * 1024L * 1024L)
        }

        fun calculateDownloadableEpisodeCount(
            freeBytes: Long,
            quality: DownloadQuality,
            existingEpisodes: List<OfflineEpisode> = emptyList()
        ): Int {
            val usable = (freeBytes - MIN_FREE_STORAGE_RESERVE_BYTES).coerceAtLeast(0L)
            val perEp = estimateAverageEpisodeBytes(quality, existingEpisodes).coerceAtLeast(1L)
            return (usable / perEp).coerceIn(0L, 99_999L).toInt()
        }

        fun resolveLocalFile(videoUrl: String): File? {
            if (!videoUrl.startsWith("file://")) return null
            val rawPath = videoUrl.removePrefix("file://")
            if (rawPath.isBlank()) return null
            return File(rawPath)
        }

        fun isOfflineMediaPlayable(videoUrl: String): Boolean {
            if (videoUrl.isBlank()) return false
            if (!videoUrl.startsWith("file://")) return false
            val file = resolveLocalFile(videoUrl) ?: return false
            if (!file.exists() || !file.isFile || file.length() <= 0L) return false
            if (file.name.endsWith(".m3u8", ignoreCase = true)) {
                val parent = file.parentFile ?: return false
                val text = runCatching { file.readText() }.getOrNull().orEmpty()
                if (!text.contains("#EXTM3U")) return false
                val uriAttrRegex = Regex("""URI="([^"]+)"""")
                fun resolveLocalEntry(ref: String): File? {
                    if (ref.startsWith("http://", ignoreCase = true) || ref.startsWith("https://", ignoreCase = true)) {
                        return null
                    }
                    return if (ref.startsWith("file://")) {
                        resolveLocalFile(ref)
                    } else {
                        File(parent, ref)
                    }
                }
                var segmentCount = 0
                for (rawLine in text.lineSequence()) {
                    val trimmed = rawLine.trim()
                    if (trimmed.isEmpty()) continue
                    if (trimmed.startsWith("#EXT-X-KEY")) {
                        if (trimmed.contains("METHOD=NONE", ignoreCase = true)) continue
                        val uriRef = uriAttrRegex.find(trimmed)?.groupValues?.getOrNull(1)
                        if (!uriRef.isNullOrBlank()) {
                            val keyFile = resolveLocalEntry(uriRef) ?: return false
                            if (!keyFile.exists() || !keyFile.isFile || keyFile.length() <= 0L) return false
                        }
                        continue
                    }
                    if (trimmed.startsWith("#EXT-X-MAP")) {
                        val uriRef = uriAttrRegex.find(trimmed)?.groupValues?.getOrNull(1) ?: return false
                        val mapFile = resolveLocalEntry(uriRef) ?: return false
                        if (!mapFile.exists() || !mapFile.isFile || mapFile.length() <= 0L) return false
                        continue
                    }
                    if (!trimmed.startsWith("#")) {
                        val segFile = resolveLocalEntry(trimmed) ?: return false
                        if (!segFile.exists() || !segFile.isFile || segFile.length() <= 0L) return false
                        segmentCount++
                    }
                }
                return segmentCount > 0
            }
            return true
        }
    }
}
