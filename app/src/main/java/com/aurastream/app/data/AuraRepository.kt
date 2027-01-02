package com.aurastream.app.data

import android.content.Context
import android.content.SharedPreferences
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.wifi.WifiManager
import android.os.Build
import android.os.Environment
import android.os.StatFs
import android.os.storage.StorageManager
import android.system.ErrnoException
import android.system.OsConstants
import androidx.core.content.edit
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import com.aurastream.app.BuildConfig
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.File
import java.io.IOException
import java.util.Locale

class StorageFullException(
    val freeBytes: Long,
    val requiredBytes: Long = 0L,
    message: String
) : IOException(message)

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
    val loopSingleEpisode: Boolean = false,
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
    val userProfile: UserProfile? = null,
    val customBaseLineUrl: String = AuraApiClient.DEFAULT_BASE_URL,
    val pendingDownloads: List<PendingDownloadTask> = emptyList(),
    val videoScaleMode: String = VideoScaleMode.SHORTS.name,
    val episodeReminders: List<EpisodeReminder> = emptyList(),
    val episodeReleaseNotificationsEnabled: Boolean = true,
    val pictureInPictureEnabled: Boolean = true,
    val ccEnabled: Boolean = true,
    val aiCcEnabled: Boolean = true,
    val autoSyncR2CcPack: Boolean = !BuildConfig.ADS_ENABLED,
    val ccTextSize: String = CcTextSize.MEDIUM.name,
    val ccStyle: String = CcStyle.STUDIO.name,
    val ccPosX: Float = VoiceSubtitleEngine.DEFAULT_CC_POS_X,
    val ccPosY: Float = VoiceSubtitleEngine.DEFAULT_CC_POS_Y,
    val ccTextScale: Float = 0f,
    val ccBgOpacity: Float = 0.80f,
    val ccPosXLandscape: Float = 0.50f,
    val ccPosYLandscape: Float = 0.86f,
    val customCollections: List<DramaCollection> = emptyList(),
    val offlineOnlyMode: Boolean = false,
    val libraryUpdatedAtMs: Long = 0L,
    val settingsUpdatedAtMs: Long = 0L,
    val settingsDirtyForCloud: Boolean = false,
    val playbackSpeed: Float = 1.0f,
    val subtitleOffsetMsByKey: Map<String, Long> = emptyMap(),
    val blContentMode: String = BlContentMode.HIDE.name,
    val hiddenTags: Set<String> = emptySet(),
    val dismissedVideoIds: Set<Int> = emptySet(),
    val dislikedTagWeights: Map<String, Double> = emptyMap(),
    val needsAdditiveCloudMerge: Boolean = false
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
    internal val activeAccountKey: String get() = accountKey

    @Volatile
    private var cachedVerifiedMediaDir: File? = null

    @Volatile
    private var cachedNetworkStatus: NetworkStatus? = null

    @Volatile
    private var cachedNetworkStatusAtNs: Long = 0L

    fun offlineMediaDir(): File {
        val cached = cachedVerifiedMediaDir
        if (cached != null && cached.isDirectory) {
            return cached
        }
        val baseDir = mediaDirOverride
            ?: context?.filesDir?.let { File(it, "offline_media") }
            ?: File(System.getProperty("java.io.tmpdir").orEmpty().ifBlank { "." }, "aurastream_offline_media")
        if (baseDir.exists() && !baseDir.isDirectory) {
            runCatching { baseDir.delete() }
        }
        if (!baseDir.exists()) {
            baseDir.mkdirs()
        }
        if (baseDir.isDirectory) {
            cachedVerifiedMediaDir = baseDir
        }
        return baseDir
    }

    @Volatile
    internal var testAvailableStorageBytesOverride: Long? = null

    fun availableStorageBytes(): Long {
        testAvailableStorageBytesOverride?.let { return it.coerceAtLeast(0L) }
        testAllocatableFreeBytesOverride?.let { return it.coerceAtLeast(0L) }
        return runCatching {
            val dir = offlineMediaDir()
            queryAllocatableFreeBytesOrNull(context, dir) ?: 4L * 1024L * 1024L * 1024L
        }.getOrDefault(4L * 1024L * 1024L * 1024L)
    }

    fun totalStorageBytes(): Long {
        return runCatching {
            val dir = offlineMediaDir()
            val total = StatFs(dir.path).totalBytes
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
        val ctx = context
        val cm = ctx?.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
        fun snapshot(lostNetwork: Network? = null): NetworkStatus {
            val status = if (lostNetwork != null && cm != null && runCatching { cm.activeNetwork == lostNetwork }.getOrDefault(false)) {
                NetworkStatus(isConnected = false, isWifi = false)
            } else {
                NetworkStatus(
                    isConnected = queryNetworkAvailable(),
                    isWifi = queryOnWifi()
                )
            }
            cachedNetworkStatus = status
            cachedNetworkStatusAtNs = System.nanoTime()
            return status
        }
        trySend(snapshot())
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
                trySend(snapshot(lostNetwork = network))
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
        val nowNs = System.nanoTime()
        val elapsedNs = nowNs - cachedNetworkStatusAtNs
        if (cached != null && elapsedNs in 0L..2_500_000_000L) {
            return cached
        }
        val fresh = NetworkStatus(
            isConnected = queryNetworkAvailable(),
            isWifi = queryOnWifi()
        )
        cachedNetworkStatus = fresh
        cachedNetworkStatusAtNs = nowNs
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

    fun refreshNetworkStatusNow(): NetworkStatus {
        val fresh = NetworkStatus(
            isConnected = queryNetworkAvailable(),
            isWifi = queryOnWifi()
        )
        cachedNetworkStatus = fresh
        cachedNetworkStatusAtNs = System.nanoTime()
        return fresh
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

    fun loadVaultState(
        verifyOfflineFiles: Boolean = true,
        applyApiConfig: Boolean = true
    ): PersistedVaultState = synchronized(vaultProcessLock) {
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
                val decodedBase = AuraSecurityGuard.decodeNodeAliasFromStorage(parsed.customBaseLineUrl).trim()
                val targetBase = if (decodedBase.startsWith("https://", ignoreCase = true) ||
                    decodedBase.startsWith("http://", ignoreCase = true)
                ) {
                    decodedBase
                } else {
                    AuraApiClient.DEFAULT_BASE_URL
                }
                if (applyApiConfig) {
                    api.preferHevc = parsed.preferHevc
                    api.strictSecurity = parsed.strictSecurity
                    api.autoLineFailover = parsed.autoLine
                    if (api.wifiTurboMode != parsed.wifiTurboMode) {
                        api.setWifiTurboEnabled(parsed.wifiTurboMode)
                    }
                    val decodedProxy = AuraSecurityGuard.decodeSecretTokenFromStorage(parsed.customProxyUrl).trim()
                    val loadedProxyMode = runCatching { ProxyMode.valueOf(parsed.proxyMode) }.getOrDefault(ProxyMode.SYSTEM)
                    if (api.proxyMode != loadedProxyMode || api.customProxyUrl != decodedProxy) {
                        api.setProxyConfig(loadedProxyMode, decodedProxy)
                    }
                    if (api.currentBase != targetBase) {
                        api.baseLineUrl = targetBase
                    }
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
                val decodedProxyForState = AuraSecurityGuard.decodeSecretTokenFromStorage(parsed.customProxyUrl).trim()
                val cleaned = parsed.copy(
                    offlineEpisodes = validOffline,
                    themePreference = effectiveTheme,
                    customBaseLineUrl = targetBase,
                    customProxyUrl = decodedProxyForState
                )
                val offlinePruned = validOffline.size != parsed.offlineEpisodes.size
                if (shouldMigrateLight) {
                    prefs.edit { putBoolean(lightMigratedKey, true) }
                }
                val proxyNeedsObfuscation = parsed.customProxyUrl.isNotBlank() &&
                    !parsed.customProxyUrl.startsWith("obf1:")
                val needsPersist = shouldMigrateLight ||
                    recoveredFromBackup ||
                    migratingLegacy ||
                    offlinePruned ||
                    targetBase != decodedBase ||
                    proxyNeedsObfuscation
                if (needsPersist) {
                    saveVaultState(cleaned)
                }
                if (migratingLegacy) {
                    prefs.edit { remove("vault_json_v3") }
                }
                return cleaned
            } catch (_: Exception) {
                // Try next candidate (backup or legacy) before falling back to clean state
            }
        }
        val clean = PersistedVaultState()
        prefs.edit { putBoolean("light_theme_migrated_v4_$scopedKey", true) }
        saveVaultState(clean)
        return clean
    }

    fun saveVaultState(state: PersistedVaultState, commitNow: Boolean = false) {
        runCatching {
            val storageSafeState = state.copy(
                customBaseLineUrl = AuraSecurityGuard.encodeNodeAliasForStorage(state.customBaseLineUrl),
                customProxyUrl = AuraSecurityGuard.encodeSecretTokenForStorage(state.customProxyUrl)
            )
            val encoded = json.encodeToString(storageSafeState)
            synchronized(vaultProcessLock) {
                if (commitNow) {
                    val primaryOk = prefs.edit().putString(scopedKey, encoded).commit()
                    if (primaryOk) {
                        prefs.edit().putString(backupKey, encoded).commit()
                    }
                } else {
                    prefs.edit()
                        .putString(scopedKey, encoded)
                        .putString(backupKey, encoded)
                        .apply()
                }
            }
        }
    }

    /**
     * Performs a process-atomic read-modify-write on the account vault so concurrent writers
     * (e.g., BackgroundDownloadRunner committing an episode and OfflineMediaPipeline setting
     * hasOfflineSubtitles) never overwrite each other's updates.
     */
    fun updateVaultStateAtomic(
        verifyOfflineFiles: Boolean = false,
        commitNow: Boolean = false,
        transform: (PersistedVaultState) -> PersistedVaultState
    ): PersistedVaultState = synchronized(vaultProcessLock) {
        val current = loadVaultState(verifyOfflineFiles = verifyOfflineFiles, applyApiConfig = false)
        val updated = transform(current)
        if (updated != current) {
            saveVaultState(updated, commitNow = commitNow)
        }
        updated
    }

    fun collectOfflineAndPendingKeysAcrossAllAccounts(
        excludeCurrentAccount: Boolean = false
    ): Set<String> = synchronized(vaultProcessLock) {
        val keys = LinkedHashSet<String>()
        for ((prefKey, value) in prefs.all.entries) {
            if (!prefKey.startsWith("vault_json_v3") || prefKey.endsWith("_backup")) continue
            if (excludeCurrentAccount && prefKey == scopedKey) continue
            val raw = value as? String ?: continue
            val parsed = runCatching {
                json.decodeFromString<PersistedVaultState>(raw)
            }.getOrNull() ?: continue
            parsed.offlineEpisodes.forEach { ep ->
                keys.add("${ep.videoId}:${ep.epNum}")
            }
            parsed.pendingDownloads.forEach { task ->
                keys.add("${task.videoId}:${task.epNum}")
            }
        }
        keys
    }

    fun isEpisodeReferencedByOtherAccounts(videoId: Int, epNum: Int): Boolean =
        "$videoId:$epNum" in collectOfflineAndPendingKeysAcrossAllAccounts(excludeCurrentAccount = true)

    fun isSeriesReferencedByOtherAccounts(videoId: Int): Boolean {
        val prefix = "$videoId:"
        return collectOfflineAndPendingKeysAcrossAllAccounts(excludeCurrentAccount = true)
            .any { it.startsWith(prefix) }
    }

    fun hasAnyOtherAccountOfflineEpisodes(): Boolean =
        collectOfflineAndPendingKeysAcrossAllAccounts(excludeCurrentAccount = true).isNotEmpty()

    fun mergeFromAccount(sourceAccountKey: String): PersistedVaultState? = synchronized(vaultProcessLock) {
        if (sourceAccountKey.isBlank() || sourceAccountKey == accountKey) return null
        val sourcePrimaryKeyName = if (sourceAccountKey == "default") "vault_json_v3" else "vault_json_v3_$sourceAccountKey"
        val sourceBackupKeyName = "${sourcePrimaryKeyName}_backup"
        val source = listOfNotNull(
            prefs.getString(sourcePrimaryKeyName, null),
            prefs.getString(sourceBackupKeyName, null)
        ).firstNotNullOfOrNull { raw ->
            runCatching { json.decodeFromString<PersistedVaultState>(raw) }.getOrNull()
        } ?: return null
        val target = loadVaultState(applyApiConfig = false)
        val mergedHistory = (target.history + source.history)
            .sortedByDescending { it.at }
            .distinctBy { it.id }
            .take(40)
        val mergedOffline = (target.offlineEpisodes + source.offlineEpisodes)
            .filter { isOfflineMediaPlayable(it.videoUrl) }
            .distinctBy { "${it.videoId}:${it.epNum}" }
        val mergedReminders = (target.episodeReminders + source.episodeReminders)
            .groupBy { it.videoId }
            .values
            .map { entries ->
                val primary = entries.first()
                entries.drop(1).fold(primary) { acc, item ->
                    val maxKnown = maxOf(acc.lastKnownEpisodeCount, item.lastKnownEpisodeCount, 1)
                    val maxSeen = maxOf(acc.latestSeenEpisodeCount, item.latestSeenEpisodeCount, 0).coerceAtMost(maxKnown)
                    acc.copy(
                        title = acc.title.ifBlank { item.title },
                        cover = acc.cover.ifBlank { item.cover },
                        lastKnownEpisodeCount = maxKnown,
                        latestSeenEpisodeCount = maxSeen,
                        isFinished = acc.isFinished || item.isFinished,
                        addedAt = minOf(acc.addedAt, item.addedAt),
                        lastCheckedAt = maxOf(acc.lastCheckedAt, item.lastCheckedAt),
                        lastNewEpisodeAt = maxOf(acc.lastNewEpisodeAt, item.lastNewEpisodeAt)
                    )
                }
            }
            .sortedWith(
                compareByDescending<EpisodeReminder> { it.hasNewEpisodes }
                    .thenByDescending { it.lastNewEpisodeAt }
                    .thenByDescending { it.addedAt }
            )
            .take(80)
        val mergedCollections = (target.customCollections + source.customCollections)
            .groupBy { it.id }
            .values
            .map { entries ->
                entries.reduce { acc, item ->
                    val useItemMeta = item.updatedAt > acc.updatedAt
                    DramaCollection(
                        id = acc.id,
                        name = if (useItemMeta && item.name.isNotBlank()) item.name else acc.name.ifBlank { item.name },
                        videoIds = (acc.videoIds + item.videoIds).distinct().take(200),
                        createdAt = minOf(acc.createdAt, item.createdAt),
                        updatedAt = maxOf(acc.updatedAt, item.updatedAt)
                    )
                }
            }
            .sortedByDescending { it.updatedAt }
            .take(40)
        val mergedLikes = target.likes + source.likes
        val mergedFavs = target.favs + source.favs
        val mergedWatchLater = target.watchLater + source.watchLater
        val mergedFollows = target.follows + source.follows
        val libraryChanged = mergedLikes != target.likes ||
            mergedFavs != target.favs ||
            mergedWatchLater != target.watchLater ||
            mergedFollows != target.follows ||
            mergedHistory != target.history ||
            mergedReminders != target.episodeReminders ||
            mergedCollections != target.customCollections
        // Advance libraryUpdatedAtMs cleanly on local merge AND flag needsAdditiveCloudMerge for Google
        // accounts so the first cloud sync performs a lossless additive union with other devices' edits.
        val mergedLibraryUpdatedAtMs = if (target.libraryUpdatedAtMs <= 0L) {
            0L
        } else if (libraryChanged) {
            maxOf(target.libraryUpdatedAtMs, source.libraryUpdatedAtMs, System.currentTimeMillis())
        } else {
            target.libraryUpdatedAtMs
        }
        val mergedNeedsAdditiveCloudMerge = target.needsAdditiveCloudMerge ||
            (libraryChanged && accountKey.startsWith("google_"))
        val mergedHiddenTags = (target.hiddenTags + source.hiddenTags)
            .map { FeedContentFilter.canonicalTagKey(it) }
            .filter { it.isNotEmpty() }
            .take(FeedContentFilter.MAX_HIDDEN_TAGS)
            .toSet()
        val mergedDismissedIds = (target.dismissedVideoIds + source.dismissedVideoIds)
            .filter { it > 0 }
            .take(FeedContentFilter.MAX_DISMISSED_VIDEO_IDS)
            .toSet()
        val mergedDislikedWeights = linkedMapOf<String, Double>().apply {
            target.dislikedTagWeights.forEach { (k, v) ->
                if (k.isNotBlank() && v.isFinite() && v > 0.0) put(k, v)
            }
            source.dislikedTagWeights.forEach { (k, v) ->
                if (k.isNotBlank() && v.isFinite() && v > 0.0) {
                    put(k, maxOf(this[k] ?: 0.0, v))
                }
            }
        }.entries.sortedByDescending { it.value }.take(FeedContentFilter.MAX_DISLIKED_TAGS).associate { it.key to it.value }
        val mergedBlContentMode = if (target.blContentMode == BlContentMode.HIDE.name && source.blContentMode != BlContentMode.HIDE.name) {
            source.blContentMode
        } else {
            target.blContentMode
        }
        val completedOfflineKeys = mergedOffline.map { "${it.videoId}:${it.epNum}" }.toSet()
        val mergedPendingDownloads = (target.pendingDownloads + source.pendingDownloads)
            .distinctBy { "${it.videoId}:${it.epNum}" }
            .filterNot { "${it.videoId}:${it.epNum}" in completedOfflineKeys }
        val targetUsesDefaultCcPos = target.ccPosX == VoiceSubtitleEngine.DEFAULT_CC_POS_X &&
            target.ccPosY == VoiceSubtitleEngine.DEFAULT_CC_POS_Y
        val targetUsesDefaultCcScale = target.ccTextScale <= 0f ||
            kotlin.math.abs(target.ccTextScale - VoiceSubtitleEngine.DEFAULT_CC_TEXT_SCALE) < 0.005f
        val targetUsesDefaultCcLandscapePos = target.ccPosXLandscape == 0.50f &&
            target.ccPosYLandscape == 0.86f
        val targetUsesDefaultCcBgOpacity = kotlin.math.abs(target.ccBgOpacity - 0.80f) < 0.008f
        val mergedSubtitleOffsets = linkedMapOf<String, Long>().apply {
            target.subtitleOffsetMsByKey.forEach { (k, v) ->
                if (k.isNotBlank() && v != 0L) put(k, v)
            }
            source.subtitleOffsetMsByKey.forEach { (k, v) ->
                if (k.isNotBlank() && v != 0L && !containsKey(k)) put(k, v)
            }
        }.entries.take(48).associate { it.key to it.value }
        val merged = target.copy(
            likes = mergedLikes,
            favs = mergedFavs,
            watchLater = mergedWatchLater,
            follows = mergedFollows,
            history = mergedHistory,
            searchHist = (target.searchHist + source.searchHist)
                .map { it.trim() }
                .filter { it.isNotEmpty() }
                .distinctBy { it.lowercase(Locale.ROOT) }
                .take(20),
            offlineEpisodes = mergedOffline,
            pendingDownloads = mergedPendingDownloads,
            episodeReminders = mergedReminders,
            customCollections = mergedCollections,
            libraryUpdatedAtMs = mergedLibraryUpdatedAtMs,
            ccEnabled = target.ccEnabled || source.ccEnabled,
            ccStyle = if (target.ccStyle == CcStyle.STUDIO.name) source.ccStyle else target.ccStyle,
            ccTextSize = if (target.ccTextSize == CcTextSize.MEDIUM.name) source.ccTextSize else target.ccTextSize,
            ccPosX = if (targetUsesDefaultCcPos) source.ccPosX else target.ccPosX,
            ccPosY = if (targetUsesDefaultCcPos) source.ccPosY else target.ccPosY,
            ccTextScale = if (targetUsesDefaultCcScale && source.ccTextScale > 0f) source.ccTextScale else target.ccTextScale,
            ccBgOpacity = if (targetUsesDefaultCcBgOpacity) source.ccBgOpacity else target.ccBgOpacity,
            ccPosXLandscape = if (targetUsesDefaultCcLandscapePos) source.ccPosXLandscape else target.ccPosXLandscape,
            ccPosYLandscape = if (targetUsesDefaultCcLandscapePos) source.ccPosYLandscape else target.ccPosYLandscape,
            subtitleOffsetMsByKey = mergedSubtitleOffsets,
            blContentMode = mergedBlContentMode,
            hiddenTags = mergedHiddenTags,
            dismissedVideoIds = mergedDismissedIds,
            dislikedTagWeights = mergedDislikedWeights,
            needsAdditiveCloudMerge = mergedNeedsAdditiveCloudMerge
        )
        saveVaultState(merged)
        return merged
    }

    fun syncDownloadNotification(activeDownloads: Map<String, ActiveDownload>) {
        val ctx = context ?: return
        DownloadForegroundService.sync(
            context = ctx,
            activeDownloads = activeDownloads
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
        private val vaultProcessLock = Any()
        private val deleteVaultJson = Json {
            ignoreUnknownKeys = true
            encodeDefaults = true
        }

        fun isActiveAccountOfflineOnly(context: Context, accountKeyOverride: String? = null): Boolean = runCatching {
            val appCtx = context.applicationContext ?: context
            val accountKey = accountKeyOverride?.takeIf { it.isNotBlank() }
                ?: LocalAccountStore(appCtx).loadActiveSession()?.accountKey?.ifBlank { "default" }
                ?: "default"
            val key = if (accountKey.isBlank() || accountKey == "default") "vault_json_v3" else "vault_json_v3_$accountKey"
            val prefs = appCtx.getSharedPreferences("aurastream_state_v3", Context.MODE_PRIVATE)
            val raw = prefs.getString(key, null) ?: prefs.getString("${key}_backup", null) ?: return@runCatching false
            deleteVaultJson.decodeFromString<PersistedVaultState>(raw).offlineOnlyMode
        }.getOrDefault(false)

        /**
         * Returns true if a legacy `guest_local` vault still exists on disk with saved user data
         * that should be migrated when the user signs into a real Google or Email account.
         */
        fun hasLegacyGuestVaultData(context: Context): Boolean = runCatching {
            val appCtx = context.applicationContext ?: context
            val prefs = appCtx.getSharedPreferences("aurastream_state_v3", Context.MODE_PRIVATE)
            val targetKey = "vault_json_v3_${LocalAccountStore.GUEST_ACCOUNT_KEY}"
            val raw = prefs.getString(targetKey, null)
                ?: prefs.getString("${targetKey}_backup", null)
                ?: return@runCatching false
            val parsed = deleteVaultJson.decodeFromString<PersistedVaultState>(raw)
            parsed.likes.isNotEmpty() ||
                parsed.favs.isNotEmpty() ||
                parsed.watchLater.isNotEmpty() ||
                parsed.follows.isNotEmpty() ||
                parsed.history.isNotEmpty() ||
                parsed.offlineEpisodes.isNotEmpty() ||
                parsed.pendingDownloads.isNotEmpty() ||
                parsed.episodeReminders.isNotEmpty() ||
                parsed.customCollections.isNotEmpty()
        }.getOrDefault(false)

        /**
         * Permanently removes all legacy `guest_local` vault entries from local preferences and
         * deletes unreferenced guest-only offline media.
         */
        fun purgeGuestVault(context: Context) {
            val appCtx = context.applicationContext ?: context
            deleteAccountVault(appCtx, LocalAccountStore.GUEST_ACCOUNT_KEY)
            runCatching {
                val prefs = appCtx.getSharedPreferences("aurastream_state_v3", Context.MODE_PRIVATE)
                val targetKey = "vault_json_v3_${LocalAccountStore.GUEST_ACCOUNT_KEY}"
                prefs.edit()
                    .remove(targetKey)
                    .remove("${targetKey}_backup")
                    .remove("light_theme_migrated_v4_$targetKey")
                    .apply()
            }
        }

        fun deleteAccountVault(context: Context, accountKey: String) {
            if (accountKey.isBlank() || accountKey == "default") return
            val appCtx = context.applicationContext
            synchronized(vaultProcessLock) {
                val prefs = appCtx.getSharedPreferences("aurastream_state_v3", Context.MODE_PRIVATE)
                val targetKey = "vault_json_v3_$accountKey"
                val backupKey = "${targetKey}_backup"
                val migratedKey = "light_theme_migrated_v4_$targetKey"
                val removedKeys = LinkedHashSet<String>()
                val removedVideoIds = LinkedHashSet<Int>()
                listOfNotNull(
                    prefs.getString(targetKey, null),
                    prefs.getString(backupKey, null)
                ).forEach { raw ->
                    val parsed = runCatching {
                        deleteVaultJson.decodeFromString<PersistedVaultState>(raw)
                    }.getOrNull() ?: return@forEach
                    parsed.offlineEpisodes.forEach { ep ->
                        removedKeys.add("${ep.videoId}:${ep.epNum}")
                        removedVideoIds.add(ep.videoId)
                    }
                    parsed.pendingDownloads.forEach { task ->
                        removedKeys.add("${task.videoId}:${task.epNum}")
                        removedVideoIds.add(task.videoId)
                    }
                }
                prefs.edit()
                    .remove(targetKey)
                    .remove(backupKey)
                    .remove(migratedKey)
                    .commit()
                runCatching { GeminiApiKeyPool.deleteAccountVault(appCtx, accountKey) }
                runCatching {
                    appCtx.getSharedPreferences(
                        com.aurastream.app.ui.AuraViewModel.ONBOARDING_PREFS,
                        Context.MODE_PRIVATE
                    ).edit().remove("onboarding_seen_$accountKey").apply()
                }
                runCatching {
                    com.aurastream.app.ui.components.pruneUnusedAvatarFiles(appCtx, accountKey, keepAvatarSpec = null)
                }
                if (removedKeys.isNotEmpty()) {
                    val tempRepo = AuraRepository(appCtx)
                    val stillReferenced = tempRepo.collectOfflineAndPendingKeysAcrossAllAccounts(
                        excludeCurrentAccount = false
                    )
                    val mediaRoot = tempRepo.offlineMediaDir()
                    removedKeys.forEach { key ->
                        if (key !in stillReferenced) {
                            val parts = key.split(":")
                            val vid = parts.getOrNull(0)?.toIntOrNull()
                            val ep = parts.getOrNull(1)?.toIntOrNull()
                            if (vid != null && ep != null) {
                                runCatching { File(mediaRoot, "${vid}_ep$ep").deleteRecursively() }
                            }
                        }
                    }
                    removedVideoIds.forEach { vid ->
                        val prefix = "$vid:"
                        if (stillReferenced.none { it.startsWith(prefix) }) {
                            runCatching { OfflineMediaPipeline.deleteSeriesCover(mediaRoot, vid) }
                        }
                    }
                }
            }
        }
        const val MIN_FREE_STORAGE_RESERVE_BYTES: Long = 50L * 1024L * 1024L // 50 MB safety reserve
        const val DEFAULT_HEVC_EPISODE_BYTES: Long = 14L * 1024L * 1024L // ~14 MB per short drama episode (H.265)
        const val DEFAULT_STANDARD_EPISODE_BYTES: Long = 24L * 1024L * 1024L // ~24 MB per short drama episode (H.264)

        private val FILE_SCHEME_SLASHES_REGEX = Regex("^file://", RegexOption.IGNORE_CASE)
        private val FILE_SCHEME_REGEX = Regex("^file:", RegexOption.IGNORE_CASE)
        private val HLS_URI_ATTR_REGEX = Regex("""URI=(?:"([^"]+)"|'([^']+)'|([^,\s]+))""", RegexOption.IGNORE_CASE)

        data class DeviceStorageInfo(
            val totalBytes: Long,
            val freeBytes: Long,
            val usedBytes: Long
        )

        @Volatile
        internal var testAllocatableFreeBytesOverride: Long? = null

        fun isStorageFullException(t: Throwable?): Boolean {
            var cur = t
            var depth = 0
            while (cur != null && depth < 8) {
                if (cur is StorageFullException) return true
                if (cur is ErrnoException && cur.errno == OsConstants.ENOSPC) return true
                val msg = cur.message.orEmpty().lowercase(Locale.ROOT)
                if (msg.contains("enospc") ||
                    msg.contains("no space left on device") ||
                    msg.contains("low phone storage") ||
                    msg.contains("storage full") ||
                    msg.contains("disk full") ||
                    msg.contains("not enough free phone storage")
                ) {
                    return true
                }
                cur = cur.cause
                depth++
            }
            return false
        }

        /**
         * Returns measurable free/allocatable bytes (including 0L when a real mounted partition is truly full),
         * or null ONLY when StatFs, StorageManager, and File.totalSpace all report no mounted partition.
         */
        fun queryAllocatableFreeBytesOrNull(context: Context?, targetDir: File): Long? {
            testAllocatableFreeBytesOverride?.let { return it.coerceAtLeast(0L) }
            val existingDir = targetDir.takeIf { it.exists() }
                ?: targetDir.parentFile?.takeIf { it.exists() }
                ?: context?.filesDir
                ?: Environment.getDataDirectory()
            val statAvailable: Long? = runCatching {
                val stat = StatFs(existingDir.path)
                // Only trust StatFs (including genuine 0L free!) when the partition reports totalBytes > 0.
                if (stat.totalBytes > 0L) stat.availableBytes.coerceAtLeast(0L) else null
            }.getOrNull()
            val allocatable: Long? = if (context != null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                runCatching {
                    val sm = context.getSystemService(Context.STORAGE_SERVICE) as? StorageManager
                    if (sm != null) {
                        val uuid = sm.getUuidForPath(existingDir)
                        val bytes = sm.getAllocatableBytes(uuid).coerceAtLeast(0L)
                        // Trust 0L from StorageManager only when StatFs confirmed a real mounted partition.
                        if (bytes > 0L || statAvailable != null) bytes else null
                    } else {
                        null
                    }
                }.getOrNull()
            } else {
                null
            }
            val directUsable: Long? = if (statAvailable == null && allocatable == null) {
                runCatching {
                    if (existingDir.totalSpace > 0L) existingDir.usableSpace.coerceAtLeast(0L) else null
                }.getOrNull()
            } else {
                null
            }
            return when {
                allocatable != null && statAvailable != null -> maxOf(allocatable, statAvailable)
                allocatable != null -> allocatable
                statAvailable != null -> statAvailable
                directUsable != null -> directUsable
                else -> null
            }
        }

        fun queryAllocatableFreeBytes(context: Context?, targetDir: File): Long {
            return queryAllocatableFreeBytesOrNull(context, targetDir) ?: 0L
        }

        fun queryDeviceStorageInfo(context: Context, targetDir: File? = null): DeviceStorageInfo? {
            return runCatching {
                val resolvedDir = targetDir ?: context.filesDir ?: Environment.getDataDirectory()
                val existingDir = resolvedDir.takeIf { it.exists() }
                    ?: context.filesDir
                    ?: Environment.getDataDirectory()
                val stat = StatFs(existingDir.path)
                val total = stat.totalBytes.coerceAtLeast(1L)
                val free = queryAllocatableFreeBytes(context, existingDir).coerceIn(0L, total)
                DeviceStorageInfo(
                    totalBytes = total,
                    freeBytes = free,
                    usedBytes = (total - free).coerceAtLeast(0L)
                )
            }.getOrNull()
        }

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
                .replaceFirst(FILE_SCHEME_SLASHES_REGEX, "")
                .replaceFirst(FILE_SCHEME_REGEX, "")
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
            val prefix = raw.trimStart().lowercase(Locale.ROOT)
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

        fun isOfflineMediaPlayable(videoUrl: String): Boolean = isOfflineMediaPlayableInternal(videoUrl, depth = 0)

        private fun isOfflineMediaPlayableInternal(videoUrl: String, depth: Int): Boolean {
            if (videoUrl.isBlank() || depth > 2) return false
            if (!videoUrl.startsWith("file://")) return false
            val file = resolveLocalFile(videoUrl) ?: return false
            if (!file.exists() || !file.isFile || file.length() <= 0L) return false
            if (file.name.endsWith(".m3u8", ignoreCase = true)) {
                val parent = file.parentFile ?: return false
                val text = runCatching { file.readText() }.getOrNull().orEmpty()
                if (!text.contains("#EXTM3U")) return false
                fun extractUriAttr(line: String): String? {
                    val m = HLS_URI_ATTR_REGEX.find(line) ?: return null
                    return (1..3).firstNotNullOfOrNull { idx -> m.groupValues.getOrNull(idx)?.takeIf { it.isNotBlank() } }
                }
                val parentCanonicalPrefix = runCatching { parent.canonicalPath + File.separator }.getOrNull()
                fun resolveLocalEntry(ref: String): File? {
                    if (ref.startsWith("http://", ignoreCase = true) || ref.startsWith("https://", ignoreCase = true)) {
                        return null
                    }
                    val resolved = if (ref.startsWith("file://")) {
                        resolveLocalFile(ref)
                    } else {
                        File(parent, ref)
                    } ?: return null
                    if (parentCanonicalPrefix != null) {
                        val entryCanonical = runCatching { resolved.canonicalPath }.getOrNull() ?: return null
                        if (!entryCanonical.startsWith(parentCanonicalPrefix)) return null
                    }
                    return resolved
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
                        val isAes128 = trimmed.contains("METHOD=AES-128", ignoreCase = true)
                        val uriRef = extractUriAttr(trimmed)
                        if (!uriRef.isNullOrBlank()) {
                            if (uriRef.startsWith("data:", ignoreCase = true)) continue
                            val keyFile = resolveLocalEntry(uriRef) ?: return false
                            if (!keyFile.exists() || !keyFile.isFile || keyFile.length() <= 0L) return false
                            if (isAes128 && keyFile.length() != 16L) return false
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
                            if (auxFile.name.endsWith(".m3u8", ignoreCase = true) &&
                                !isOfflineMediaPlayableInternal("file://${auxFile.absolutePath}", depth + 1)
                            ) {
                                return false
                            }
                        } else if (trimmed.startsWith("#EXT-X-MAP", ignoreCase = true)) {
                            return false
                        }
                        continue
                    }
                    if (!trimmed.startsWith("#")) {
                        val segFile = resolveLocalEntry(trimmed) ?: return false
                        if (!segFile.exists() || !segFile.isFile || segFile.length() <= 0L) return false
                        if (segFile.name.endsWith(".m3u8", ignoreCase = true)) {
                            if (!isOfflineMediaPlayableInternal("file://${segFile.absolutePath}", depth + 1)) {
                                return false
                            }
                        } else if (segFile.length() < 512L && looksLikeTextErrorPayload(segFile)) {
                            return false
                        }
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
