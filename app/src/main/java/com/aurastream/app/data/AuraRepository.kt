package com.aurastream.app.data

import android.content.Context
import android.content.SharedPreferences
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.wifi.WifiManager
import android.os.Build
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.distinctUntilChanged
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
    val wifiTurboMode: Boolean = true,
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
    val useEnglishDubAudio: Boolean = true,
    val autoDubOfflineVideos: Boolean = true,
    val dubBackgroundMixLevel: String = DubBackgroundMixLevel.SOFT.name,
    val dubVoiceStyle: String = DubVoiceStyle.CINEMATIC_US.name,
    val userProfile: UserProfile? = null,
    val customBaseLineUrl: String = AuraApiClient.DEFAULT_BASE_URL,
    val pendingDownloads: List<PendingDownloadTask> = emptyList(),
    val videoScaleMode: String = VideoScaleMode.SHORTS.name,
    val userGeminiApiKey: String = "",
    val userGeminiApiKeys: List<String> = emptyList(),
    val apiKeyPromptDismissed: Boolean = false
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
    val appContext: Context? get() = context

    @Volatile
    private var cachedVerifiedMediaDir: File? = null

    @Volatile
    private var cachedNetworkStatus: NetworkStatus? = null

    @Volatile
    private var cachedNetworkStatusAtMs: Long = 0L

    fun offlineMediaDir(): File {
        val cached = cachedVerifiedMediaDir
        if (cached != null && cached.isDirectory) {
            return cached
        }
        val dir = mediaDirOverride ?: File(requireNotNull(context).filesDir, "offline_media")
        if (!dir.exists()) {
            dir.mkdirs()
        }
        if (dir.isDirectory) {
            cachedVerifiedMediaDir = dir
        }
        return dir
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

    data class NetworkStatus(
        val isConnected: Boolean,
        val isWifi: Boolean
    )

    fun observeNetworkConnectivity(): Flow<NetworkStatus> = callbackFlow {
        fun snapshot(): NetworkStatus {
            val status = NetworkStatus(
                isConnected = queryNetworkAvailable(),
                isWifi = queryOnWifi()
            )
            cachedNetworkStatus = status
            cachedNetworkStatusAtMs = System.currentTimeMillis()
            return status
        }
        trySend(snapshot())
        val ctx = context
        val cm = ctx?.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
        if (cm == null) {
            awaitClose { }
            return@callbackFlow
        }
        val callback = object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) {
                trySend(snapshot())
            }

            override fun onCapabilitiesChanged(network: Network, networkCapabilities: NetworkCapabilities) {
                trySend(snapshot())
            }

            override fun onLost(network: Network) {
                trySend(snapshot())
            }

            override fun onUnavailable() {
                trySend(snapshot())
            }
        }
        val registered = runCatching {
            cm.registerDefaultNetworkCallback(callback)
            true
        }.getOrDefault(false)
        awaitClose {
            if (registered) {
                runCatching { cm.unregisterNetworkCallback(callback) }
            }
        }
    }.distinctUntilChanged()

    private fun getCachedOrQueryNetworkStatus(): NetworkStatus {
        val cached = cachedNetworkStatus
        val now = System.currentTimeMillis()
        if (cached != null && (now - cachedNetworkStatusAtMs) in 0L..2_500L) {
            return cached
        }
        val fresh = NetworkStatus(
            isConnected = queryNetworkAvailable(),
            isWifi = queryOnWifi()
        )
        cachedNetworkStatus = fresh
        cachedNetworkStatusAtMs = now
        return fresh
    }

    private fun queryOnWifi(): Boolean {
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

    private fun queryNetworkAvailable(): Boolean {
        val ctx = context ?: return true
        return runCatching {
            val cm = ctx.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
                ?: return true
            val network = cm.activeNetwork ?: return false
            val caps = cm.getNetworkCapabilities(network) ?: return false
            caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) ||
                caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) ||
                caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) ||
                caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) ||
                caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN)
        }.getOrDefault(true)
    }

    fun isOnWifi(): Boolean {
        if (context == null) return true
        return getCachedOrQueryNetworkStatus().isWifi
    }

    fun isNetworkAvailable(): Boolean {
        if (context == null) return true
        return getCachedOrQueryNetworkStatus().isConnected
    }

    @Suppress("DEPRECATION")
    fun readWifiLinkMetrics(turboLockHeld: Boolean = WifiTurboController.isPlaybackTurboHeld()): WifiLinkMetrics {
        val ctx = context ?: return WifiLinkMetrics(
            isConnected = true,
            isWifi = false,
            transportLabel = "Unknown",
            turboLockHeld = turboLockHeld
        )
        return runCatching {
            val cm = ctx.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
                ?: return@runCatching WifiLinkMetrics(turboLockHeld = turboLockHeld)
            val network = cm.activeNetwork
                ?: return@runCatching WifiLinkMetrics(
                    isConnected = false,
                    isWifi = false,
                    transportLabel = "Offline",
                    turboLockHeld = false
                )
            val caps = cm.getNetworkCapabilities(network)
                ?: return@runCatching WifiLinkMetrics(
                    isConnected = false,
                    isWifi = false,
                    transportLabel = "Offline",
                    turboLockHeld = false
                )
            val isWifi = caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)
            val isEthernet = caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET)
            val isCellular = caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR)
            val isVpn = caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN)
            val hasInternet = caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) ||
                isWifi || isEthernet || isCellular || isVpn
            val transportLabel = when {
                !hasInternet -> "Offline"
                isWifi && isVpn -> "Wi-Fi + VPN"
                isWifi -> "Wi-Fi"
                isEthernet -> "Ethernet"
                isCellular && isVpn -> "Mobile Data + VPN"
                isCellular -> "Mobile Data"
                isVpn -> "VPN"
                else -> "Connected"
            }
            val downstreamCapMbps = (caps.linkDownstreamBandwidthKbps / 1000).coerceAtLeast(0)
            var linkSpeedMbps = 0
            var signalBars = 0
            var frequencyLabel = ""

            if (isWifi) {
                val wm = ctx.applicationContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager
                val info = wm?.connectionInfo
                if (info != null) {
                    val speed = info.linkSpeed
                    if (speed > 0 && speed < 100_000) {
                        linkSpeedMbps = speed
                    }
                    val freq = info.frequency
                    frequencyLabel = when {
                        freq in 2400..2500 -> "2.4 GHz"
                        freq in 4900..5920 -> "5 GHz"
                        freq in 5925..7125 -> "6 GHz"
                        else -> ""
                    }
                    val rssi = info.rssi
                    if (rssi > -127 && rssi <= 0) {
                        signalBars = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                            val maxLvl = wm.maxSignalLevel.coerceAtLeast(1)
                            val lvl = wm.calculateSignalLevel(rssi).coerceIn(0, maxLvl)
                            ((lvl * 4f) / maxLvl.toFloat()).toInt().coerceIn(0, 4)
                        } else {
                            WifiManager.calculateSignalLevel(rssi, 5).coerceIn(0, 4)
                        }
                    }
                }
            }

            WifiLinkMetrics(
                isConnected = hasInternet,
                isWifi = isWifi,
                transportLabel = transportLabel,
                linkSpeedMbps = linkSpeedMbps,
                downstreamCapMbps = downstreamCapMbps,
                signalBars = signalBars,
                frequencyLabel = frequencyLabel,
                turboLockHeld = turboLockHeld && hasInternet
            )
        }.getOrDefault(WifiLinkMetrics(turboLockHeld = turboLockHeld))
    }

    @Synchronized
    fun loadVaultState(verifyOfflineFiles: Boolean = true): PersistedVaultState {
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
                api.autoLineFailover = parsed.autoLine
                if (api.wifiTurboMode != parsed.wifiTurboMode) {
                    api.setWifiTurboEnabled(parsed.wifiTurboMode)
                }
                val loadedProxyMode = runCatching { ProxyMode.valueOf(parsed.proxyMode) }.getOrDefault(ProxyMode.SYSTEM)
                if (api.proxyMode != loadedProxyMode || api.customProxyUrl != parsed.customProxyUrl.trim()) {
                    api.setProxyConfig(loadedProxyMode, parsed.customProxyUrl)
                }
                val decodedBase = AuraSecurityGuard.decodeNodeAliasFromStorage(parsed.customBaseLineUrl).trim()
                val targetBase = if (decodedBase.startsWith("https://", ignoreCase = true) ||
                    decodedBase.startsWith("http://", ignoreCase = true)
                ) {
                    decodedBase
                } else {
                    AuraApiClient.DEFAULT_BASE_URL
                }
                if (api.currentBase != targetBase) {
                    api.baseLineUrl = targetBase
                }
                val validOffline = if (verifyOfflineFiles) {
                    parsed.offlineEpisodes.filter { ep ->
                        isOfflineMediaPlayable(ep.videoUrl)
                    }
                } else {
                    parsed.offlineEpisodes
                }
                val lightMigratedKey = "light_theme_migrated_v4_$scopedKey"
                val shouldMigrateLight = !prefs.getBoolean(lightMigratedKey, false)
                val effectiveTheme = if (shouldMigrateLight) {
                    ThemePreference.LIGHT.name
                } else {
                    parsed.themePreference
                }
                val decodedPrimaryKey = AuraSecurityGuard.decodeSecretTokenFromStorage(parsed.userGeminiApiKey)
                val accountKeys = (parsed.userGeminiApiKeys.map { AuraSecurityGuard.decodeSecretTokenFromStorage(it) } +
                    listOfNotNull(decodedPrimaryKey.takeIf { it.isNotBlank() }))
                    .map { it.trim() }
                    .filter { it.isNotBlank() }
                    .distinct()
                val globalBackupKeys = loadGlobalGeminiKeys()
                val decodedKeyPool = (accountKeys + globalBackupKeys)
                    .distinct()
                    .take(AuraGeminiKeyManager.MAX_KEY_POOL_SIZE)
                val resolvedPrimaryKey = decodedKeyPool.firstOrNull().orEmpty()
                val cleaned = parsed.copy(
                    offlineEpisodes = validOffline,
                    themePreference = effectiveTheme,
                    customBaseLineUrl = targetBase,
                    userGeminiApiKey = resolvedPrimaryKey,
                    userGeminiApiKeys = decodedKeyPool,
                    apiKeyPromptDismissed = parsed.apiKeyPromptDismissed || decodedKeyPool.isNotEmpty()
                )
                val offlinePruned = validOffline.size != parsed.offlineEpisodes.size
                val keysHydratedFromGlobal = decodedKeyPool.size > accountKeys.size
                if (shouldMigrateLight) {
                    prefs.edit().putBoolean(lightMigratedKey, true).apply()
                }
                val needsPersist = shouldMigrateLight ||
                    recoveredFromBackup ||
                    migratingLegacy ||
                    offlinePruned ||
                    keysHydratedFromGlobal ||
                    targetBase != decodedBase
                if (needsPersist) {
                    saveVaultState(cleaned)
                }
                if (migratingLegacy) {
                    prefs.edit().remove("vault_json_v3").apply()
                }
                return cleaned
            } catch (_: Exception) {
                // Try next candidate (backup or legacy) before falling back to clean state
            }
        }
        val globalBackupKeys = loadGlobalGeminiKeys()
        val clean = PersistedVaultState(
            userGeminiApiKey = globalBackupKeys.firstOrNull().orEmpty(),
            userGeminiApiKeys = globalBackupKeys,
            apiKeyPromptDismissed = globalBackupKeys.isNotEmpty()
        )
        prefs.edit().putBoolean("light_theme_migrated_v4_$scopedKey", true).apply()
        saveVaultState(clean)
        return clean
    }

    @Synchronized
    fun loadGlobalGeminiKeys(): List<String> {
        val raw = prefs.getString(GLOBAL_GEMINI_KEYS_PREF, null).orEmpty()
        if (raw.isBlank()) return emptyList()
        val list = runCatching { json.decodeFromString<List<String>>(raw) }.getOrNull().orEmpty()
        return list
            .map { AuraSecurityGuard.decodeSecretTokenFromStorage(it).trim() }
            .filter { it.isNotBlank() }
            .distinct()
            .take(AuraGeminiKeyManager.MAX_KEY_POOL_SIZE)
    }

    @Synchronized
    fun setGlobalGeminiKeys(rawKeys: List<String>) {
        val cleaned = rawKeys
            .map { AuraSecurityGuard.decodeSecretTokenFromStorage(it).trim() }
            .filter { it.isNotBlank() }
            .distinct()
            .take(AuraGeminiKeyManager.MAX_KEY_POOL_SIZE)
        val encodedList = cleaned.map { AuraSecurityGuard.encodeSecretTokenForStorage(it) }
        val editor = prefs.edit()
        if (encodedList.isEmpty()) {
            editor.remove(GLOBAL_GEMINI_KEYS_PREF)
        } else {
            editor.putString(GLOBAL_GEMINI_KEYS_PREF, json.encodeToString(encodedList))
        }
        val onMainThread = runCatching {
            android.os.Looper.getMainLooper()?.thread === Thread.currentThread()
        }.getOrDefault(false)
        if (onMainThread) editor.apply() else editor.commit()
    }

    @Synchronized
    fun saveVaultState(state: PersistedVaultState) {
        runCatching {
            val cleanPool = (state.userGeminiApiKeys + listOfNotNull(state.userGeminiApiKey.takeIf { it.isNotBlank() }))
                .map { AuraSecurityGuard.decodeSecretTokenFromStorage(it).trim() }
                .filter { it.isNotBlank() }
                .distinct()
                .take(AuraGeminiKeyManager.MAX_KEY_POOL_SIZE)
            val encodedPool = cleanPool.map { AuraSecurityGuard.encodeSecretTokenForStorage(it) }
            val encodedPrimary = encodedPool.firstOrNull().orEmpty()
            val storageSafeState = state.copy(
                customBaseLineUrl = AuraSecurityGuard.encodeNodeAliasForStorage(state.customBaseLineUrl),
                userGeminiApiKey = encodedPrimary,
                userGeminiApiKeys = encodedPool
            )
            val encoded = json.encodeToString(storageSafeState)
            val editor = prefs.edit()
                .putString(scopedKey, encoded)
                .putString(backupKey, encoded)
            if (encodedPool.isNotEmpty()) {
                editor.putString(GLOBAL_GEMINI_KEYS_PREF, json.encodeToString(encodedPool))
            }
            val onMainThread = runCatching {
                android.os.Looper.getMainLooper()?.thread === Thread.currentThread()
            }.getOrDefault(false)
            if (onMainThread) {
                editor.apply()
            } else {
                editor.commit()
            }
        }
    }

    @Synchronized
    fun mergeFromAccount(sourceAccountKey: String): PersistedVaultState? {
        if (sourceAccountKey.isBlank() || sourceAccountKey == accountKey) return null
        val sourcePrimaryKeyName = "vault_json_v3_$sourceAccountKey"
        val sourceBackupKeyName = "${sourcePrimaryKeyName}_backup"
        val source = listOfNotNull(
            prefs.getString(sourcePrimaryKeyName, null),
            prefs.getString(sourceBackupKeyName, null)
        ).firstNotNullOfOrNull { raw ->
            runCatching { json.decodeFromString<PersistedVaultState>(raw) }.getOrNull()
        } ?: return null
        val target = loadVaultState()
        val mergedHistory = (target.history + source.history)
            .sortedByDescending { it.at }
            .distinctBy { it.id }
            .take(40)
        val mergedOffline = (target.offlineEpisodes + source.offlineEpisodes)
            .filter { isOfflineMediaPlayable(it.videoUrl) }
            .distinctBy { "${it.videoId}:${it.epNum}" }
        val sourcePrimaryKey = AuraSecurityGuard.decodeSecretTokenFromStorage(source.userGeminiApiKey)
        val sourceKeys = (source.userGeminiApiKeys.map { AuraSecurityGuard.decodeSecretTokenFromStorage(it) } +
            listOfNotNull(sourcePrimaryKey.takeIf { it.isNotBlank() }))
            .map { it.trim() }
            .filter { it.isNotBlank() }
        val mergedApiKeys = (
            target.userGeminiApiKeys +
                listOfNotNull(target.userGeminiApiKey.takeIf { it.isNotBlank() }) +
                sourceKeys
            )
            .map { AuraSecurityGuard.decodeSecretTokenFromStorage(it).trim() }
            .filter { it.isNotBlank() }
            .distinct()
            .take(AuraGeminiKeyManager.MAX_KEY_POOL_SIZE)
        val mergedPrimaryApiKey = mergedApiKeys.firstOrNull().orEmpty()
        val merged = target.copy(
            likes = target.likes + source.likes,
            favs = target.favs + source.favs,
            watchLater = target.watchLater + source.watchLater,
            follows = target.follows + source.follows,
            history = mergedHistory,
            searchHist = (target.searchHist + source.searchHist)
                .map { it.trim() }
                .filter { it.isNotEmpty() }
                .distinctBy { it.lowercase() }
                .take(20),
            offlineEpisodes = mergedOffline,
            userGeminiApiKey = mergedPrimaryApiKey,
            userGeminiApiKeys = mergedApiKeys,
            apiKeyPromptDismissed = target.apiKeyPromptDismissed || source.apiKeyPromptDismissed || mergedApiKeys.isNotEmpty()
        )
        saveVaultState(merged)
        return merged
    }

    fun syncDownloadNotification(
        activeDownloads: Map<String, ActiveDownload>,
        activeDubbingCount: Int = 0,
        activeDubbingTitle: String = "",
        activeDubbingStatus: String = ""
    ) {
        val ctx = context ?: return
        DownloadForegroundService.sync(
            context = ctx,
            activeDownloads = activeDownloads,
            activeDubbingCount = activeDubbingCount,
            activeDubbingTitle = activeDubbingTitle,
            activeDubbingStatus = activeDubbingStatus
        )
    }

    fun measureDirectoryBytes(dir: File): Long {
        if (!dir.exists()) return 0L
        return runCatching {
            dir.walkTopDown().filter { it.isFile }.sumOf { it.length() }
        }.getOrDefault(0L)
    }

    fun offlineDownloadsTotalBytes(): Long = measureDirectoryBytes(offlineMediaDir())

    companion object {
        private const val GLOBAL_GEMINI_KEYS_PREF = "global_gemini_api_keys_v1"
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
            if (!videoUrl.startsWith("file:", ignoreCase = true)) return null
            runCatching {
                val parsed = java.net.URI(videoUrl)
                if (parsed.scheme.equals("file", ignoreCase = true) && !parsed.path.isNullOrBlank()) {
                    return File(parsed.path)
                }
            }
            val rawPath = videoUrl
                .replaceFirst(Regex("^file://", RegexOption.IGNORE_CASE), "")
                .replaceFirst(Regex("^file:", RegexOption.IGNORE_CASE), "")
            if (rawPath.isBlank()) return null
            return File(rawPath)
        }

        internal fun isLikelyTextErrorBytes(buf: ByteArray, len: Int): Boolean {
            val sampleLen = minOf(len, buf.size, 128)
            if (sampleLen <= 0) return false
            // Binary media & AES-128 ciphertext contain control bytes or invalid UTF-8 sequences;
            // real HTML/XML/JSON/text error responses are printable text in their opening bytes.
            for (i in 0 until sampleLen) {
                val b = buf[i].toInt() and 0xFF
                val isControl = b < 0x20 && b != 0x09 && b != 0x0A && b != 0x0D && b != 0x0C
                if (isControl || b == 0x7F) return false
            }
            val raw = String(buf, 0, sampleLen, Charsets.UTF_8)
            if (raw.indexOf('\uFFFD') >= 0) return false
            val prefix = raw.trimStart().lowercase()
            if (prefix.isEmpty()) return false
            if (prefix.startsWith("<!doc") ||
                prefix.startsWith("<html") ||
                prefix.startsWith("<?xml")
            ) {
                return true
            }
            if (prefix.startsWith("error")) {
                val next = prefix.getOrNull(5)
                if (next == null || next == ':' || next == ' ' || next == '-' || next == '\n' || next == '\r') {
                    return true
                }
            }
            if (prefix.startsWith("{")) {
                val after = prefix.drop(1).trimStart()
                if (after.startsWith("\"") || after.startsWith("}")) return true
            }
            if (prefix.startsWith("[")) {
                val after = prefix.drop(1).trimStart()
                if (after.startsWith("{") || after.startsWith("\"") || after.startsWith("]")) return true
            }
            return false
        }

        private fun looksLikeTextErrorPayload(file: File): Boolean {
            return runCatching {
                val sample = ByteArray(128)
                val read = file.inputStream().use { it.read(sample) }
                if (read <= 0) return true
                isLikelyTextErrorBytes(sample, read)
            }.getOrDefault(true)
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
                val uriAttrRegex = Regex("""URI=(?:"([^"]+)"|'([^']+)'|([^,\s]+))""", RegexOption.IGNORE_CASE)
                fun extractUriAttr(line: String): String? {
                    val m = uriAttrRegex.find(line) ?: return null
                    return (1..3).firstNotNullOfOrNull { idx -> m.groupValues.getOrNull(idx)?.takeIf { it.isNotBlank() } }
                }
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
                    if (trimmed.contains("http://", ignoreCase = true) || trimmed.contains("https://", ignoreCase = true)) {
                        return false
                    }
                    if (trimmed.startsWith("#EXT-X-KEY", ignoreCase = true)) {
                        if (trimmed.contains("METHOD=NONE", ignoreCase = true)) continue
                        val uriRef = extractUriAttr(trimmed)
                        if (!uriRef.isNullOrBlank()) {
                            if (uriRef.startsWith("data:", ignoreCase = true)) continue
                            val keyFile = resolveLocalEntry(uriRef) ?: return false
                            if (!keyFile.exists() || !keyFile.isFile || keyFile.length() <= 0L) return false
                        }
                        continue
                    }
                    if (trimmed.startsWith("#EXT-X-MAP", ignoreCase = true) ||
                        trimmed.startsWith("#EXT-X-MEDIA", ignoreCase = true) ||
                        trimmed.startsWith("#EXT-X-I-FRAME-STREAM-INF", ignoreCase = true) ||
                        trimmed.startsWith("#EXT-X-SESSION-KEY", ignoreCase = true)
                    ) {
                        val uriRef = extractUriAttr(trimmed)
                        if (!uriRef.isNullOrBlank()) {
                            if (trimmed.startsWith("#EXT-X-SESSION-KEY", ignoreCase = true) &&
                                uriRef.startsWith("data:", ignoreCase = true)
                            ) {
                                continue
                            }
                            val auxFile = resolveLocalEntry(uriRef) ?: return false
                            if (!auxFile.exists() || !auxFile.isFile || auxFile.length() <= 0L) return false
                        } else if (trimmed.startsWith("#EXT-X-MAP", ignoreCase = true)) {
                            return false
                        }
                        continue
                    }
                    if (!trimmed.startsWith("#")) {
                        val segFile = resolveLocalEntry(trimmed) ?: return false
                        if (!segFile.exists() || !segFile.isFile || segFile.length() <= 0L) return false
                        if (segFile.length() < 512L && looksLikeTextErrorPayload(segFile)) return false
                        segmentCount++
                    }
                }
                return segmentCount > 0
            }
            if (file.length() < 1024L) return false
            if (looksLikeTextErrorPayload(file)) return false
            return true
        }
    }
}
