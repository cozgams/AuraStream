package com.aurastream.app.ui

import android.content.Context
import android.util.Log
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.aurastream.app.BuildConfig
import com.aurastream.app.data.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.firstOrNull
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.File
import java.lang.ref.WeakReference
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean

class AuraViewModel(
    internal val repository: AuraRepository,
    internal val authMode: AuthMode = AuthMode.EMAIL,
    internal val accountDisplayName: String = "",
    internal val accountEmail: String? = null,
    internal val onLocalDisplayNameUpdated: ((String) -> Unit)? = null,
    private val firebaseUid: String? = null,
    internal val accountUserId: String = ""
) : ViewModel() {

    internal val api get() = repository.api

    internal val _uiState = MutableStateFlow(AuraUiState())
    val uiState: StateFlow<AuraUiState> = _uiState.asStateFlow()

    internal val downloadSchedulerLock = Any()
    internal val downloadJobs = ConcurrentHashMap<String, Job>()
    internal val pausedDownloadKeys: MutableSet<String> = ConcurrentHashMap.newKeySet()
    internal val pendingQualityByKey: MutableMap<String, DownloadQuality> = ConcurrentHashMap()
    internal val autoQueuedNextKeys: MutableSet<String> = ConcurrentHashMap.newKeySet()
    internal val retryAttemptByKey = ConcurrentHashMap<String, Int>()
    internal val retryCooldownUntilMs = ConcurrentHashMap<String, Long>()
    internal val retryWakeJobs = ConcurrentHashMap<String, Job>()
    internal val lastWorkerProgressMs = ConcurrentHashMap<String, Pair<Long, Long>>()
    private val monotonicOriginNs: Long = System.nanoTime()
    internal fun monotonicClockMs(): Long =
        ((System.nanoTime() - monotonicOriginNs) / 1_000_000L).coerceAtLeast(0L) + 1L
    internal val prefetchingPlayInfoKeys: MutableSet<String> = ConcurrentHashMap.newKeySet()
    private val playFetchJobs = ConcurrentHashMap<String, Job>()
    private val fetchingDetailIds: MutableSet<Int> = ConcurrentHashMap.newKeySet()
    private val fetchingCoverMetaIds: MutableSet<Int> = ConcurrentHashMap.newKeySet()

    internal fun isOnlineRequestsAllowed(state: AuraUiState = _uiState.value): Boolean =
        !state.offlineOnlyMode && repository.isNetworkAvailable()
    internal val networkWakeFlow = MutableSharedFlow<Unit>(extraBufferCapacity = 16)
    private var lastProgressSyncMs = 0L
    private var lastProgressSyncKey = ""
    internal var sleepTimerJob: Job? = null
    private var toastJob: Job? = null
    private var localSaveJob: Job? = null
    private val localSaveLock = Any()
    private val localSaveRevision = java.util.concurrent.atomic.AtomicLong(0L)
    private val localPersistMutex = Mutex()
    internal var searchJob: Job? = null
    internal var searchLoadMoreJob: Job? = null
    internal var searchPostLoadMoreJob: Job? = null
    private var channelLoadJob: Job? = null
    private var channelLoadMoreJob: Job? = null
    private var tagLoadJob: Job? = null
    private var activeTagLoadKey: String? = null
    private var tagLoadMoreJob: Job? = null
    private var topicLoadJob: Job? = null
    private var activeTopicLoadSlug: String? = null
    internal var creatorLoadJob: Job? = null
    private var communityRefreshJob: Job? = null
    private var communityLoadMoreJob: Job? = null
    internal var rankingJob: Job? = null
    internal var systemHealthJob: Job? = null
    private var homeFeedJob: Job? = null
    private var homeLoadMoreJob: Job? = null
    internal var appUpdateCheckJob: Job? = null
    internal var appUpdateDownloadJob: Job? = null
    internal var prebufferJob: Job? = null
    internal var fullCacheJob: Job? = null
    internal var batchOfflineCcJob: Job? = null
    internal var nextEpisodeCcPreGenJob: Job? = null
    internal var localCcBackfillJob: Job? = null
    internal var personalBackupRefreshJob: Job? = null
    internal var personalLibraryCcSyncJob: Job? = null
    internal var r2PackSyncJob: Job? = null
    internal val prefetchingSubtitleKeys: MutableSet<String> = ConcurrentHashMap.newKeySet()
    internal val autoRecoveredPartialSubtitleKeys: MutableSet<String> = ConcurrentHashMap.newKeySet()
    internal val subtitleJobsLock = Any()
    internal val subtitleJobs = ConcurrentHashMap<String, Job>()
    internal val subtitleJobUrls = ConcurrentHashMap<String, String>()
    private var networkObserverJob: Job? = null
    internal var downloadWatchdogJob: Job? = null
    internal var episodeReminderCheckJob: Job? = null
    internal var lastAutoReminderCheckMs: Long = 0L
    private var userExplicitlyChangedThemeInSession: Boolean = false
    private val recentlyShownHomeIdsLock = Any()
    private val recentlyShownHomeIds = LinkedHashSet<Int>()
    private var homeConsecutiveEmptyPages = 0
    private var homeFallbackCursor = 0
    private val channelConsecutiveEmptyByCate = ConcurrentHashMap<String, Int>()
    private var communityConsecutiveEmpty = 0
    private val tagConsecutiveEmptyBySlug = ConcurrentHashMap<String, Int>()
    private var lastRandomDiscoveryPage = 1
    private val sessionRng = kotlin.random.Random(System.currentTimeMillis())
    internal var cloudSyncRepo: CloudUserSyncRepository? = null
    internal var cloudSyncInitJob: Job? = null
    internal var cloudSettingsJob: Job? = null
    internal var cloudApiKeysJob: Job? = null
    internal var cloudSettingsUploadJob: Job? = null
    internal var cloudLibraryJob: Job? = null
    internal var cloudLibraryUploadJob: Job? = null
    internal var deferredCloudLibraryReplayJob: Job? = null
    internal var deferredCloudSettingsReplayJob: Job? = null
    internal var pendingSignOutCloudFlushJob: Job? = null
    @Volatile
    internal var lastLocalSettingsEditMs: Long = 0L
    @Volatile
    internal var lastLocalLibraryEditMs: Long = 0L
    @Volatile
    internal var hasUnsyncedCloudLibrary: Boolean = false
    @Volatile
    internal var hasUnsyncedCloudSettings: Boolean = false
    @Volatile
    internal var cloudSettingsEditRevision: Long = 0L
    @Volatile
    internal var cloudLibraryEditRevision: Long = 0L
    @Volatile
    internal var deferredCloudLibrary: CloudUserLibrary? = null
    @Volatile
    internal var deferredCloudSettings: CloudUserSettings? = null
    @Volatile
    private var lastProgressCloudSyncMs: Long = 0L
    @Volatile
    private var lastProgressCloudSyncEpKey: String = ""
    @Volatile
    internal var activeFirebaseUid: String? = firebaseUid?.takeIf { it.isNotBlank() }
    @Volatile
    internal var suppressCloudUpload: Boolean = false
    @Volatile
    internal var onboardingCompletedLocal: Boolean = true
    internal val onboardingSeenKey: String
        get() = "onboarding_seen_${repository.activeAccountKey.ifBlank { "default" }}"

    @Volatile
    private var isSigningOutForClear: Boolean = false

    init {
        val reclaimedBg = BackgroundDownloadRunner.reclaimForViewModel(repository.activeAccountKey)
        val vault = runCatching { repository.loadVaultState(verifyOfflineFiles = false) }
            .getOrElse { com.aurastream.app.data.PersistedVaultState() }
        HybridDramaTranslator.setOfflinePaused(vault.offlineOnlyMode)
        com.aurastream.app.data.CloudSubtitleRepository.setOfflinePaused(vault.offlineOnlyMode)
        com.aurastream.app.data.AuraAdsManager.isOfflineOnlyMode = vault.offlineOnlyMode
        AuraApiClient.setOfflineOnlyMode(vault.offlineOnlyMode)
        AesImageDecryptor.setOfflinePaused(vault.offlineOnlyMode)
        com.aurastream.app.data.OfflineMediaPipeline.setAiCcGenerationAllowed(vault.ccEnabled && vault.aiCcEnabled)
        hasUnsyncedCloudSettings = vault.settingsDirtyForCloud
        if (!vault.offlineOnlyMode) {
            repository.appContext?.let { appCtx ->
                viewModelScope.launch(Dispatchers.IO) {
                    runCatching { com.aurastream.app.data.AuraAdsManager.initialize(appCtx) }
                }
            }
        }
        val defaultLabel = when (authMode) {
            AuthMode.GOOGLE -> accountEmail?.substringBefore("@")?.ifBlank { null } ?: "Google Member"
            AuthMode.EMAIL -> accountEmail?.substringBefore("@")?.ifBlank { null } ?: "Email Member"
            AuthMode.GUEST -> "AuraStream Member"
        }
        val resolvedName = accountDisplayName.ifBlank {
            vault.userProfile?.nickname?.ifBlank { null } ?: defaultLabel
        }
        val resolvedSign = when (authMode) {
            AuthMode.GOOGLE -> "Google Account · Auto Cloud Sync"
            AuthMode.EMAIL -> "Email Account · Signed In on Device"
            AuthMode.GUEST -> "AuraStream Member"
        }
        val resolvedUserId = accountUserId.trim()
            .takeIf { it.isNotEmpty() && !LocalAccountStore.isGuestAccountKey(it) }
            ?: LocalAccountStore.computePublicUserId(repository.activeAccountKey)
                .takeIf { it.isNotEmpty() }
            ?: vault.userProfile?.userId?.trim()
                ?.takeIf { it.isNotEmpty() && !LocalAccountStore.isGuestAccountKey(it) }
            ?: ""
        val savedDesc = vault.userProfile?.desc?.trim().orEmpty()
        val initialBio = if (savedDesc.isNotBlank() && !savedDesc.equals(accountEmail.orEmpty().trim(), ignoreCase = true)) {
            savedDesc
        } else {
            ""
        }
        val savedAvatar = vault.userProfile?.avatar?.trim().orEmpty()
        val savedAvatarColor = vault.userProfile?.avatarColor?.trim().orEmpty()
            .takeIf { it.startsWith("#") && !it.equals("#4E5568", ignoreCase = true) }
            ?: when (authMode) {
                AuthMode.GOOGLE -> "#0EA5E9"
                AuthMode.EMAIL -> "#059669"
                AuthMode.GUEST -> "#2563EB"
            }
        val initialProfile = UserProfile(
            id = ((resolvedUserId.ifBlank { accountEmail ?: authMode.name }).hashCode() and 0x7FFFFFFF),
            username = accountEmail?.substringBefore("@") ?: vault.userProfile?.username ?: authMode.name.lowercase(Locale.ROOT),
            nickname = resolvedName,
            avatar = savedAvatar,
            avatarColor = savedAvatarColor,
            sign = resolvedSign,
            desc = initialBio,
            userType = authMode.name.lowercase(Locale.ROOT),
            userId = resolvedUserId
        )
        api.autoLineFailover = vault.autoLine
        if (api.wifiTurboMode != vault.wifiTurboMode) {
            api.setWifiTurboEnabled(vault.wifiTurboMode)
        }
        repository.appContext?.let { appCtx ->
            GeminiApiKeyPool.setActiveAccount(appCtx, repository.activeAccountKey)
            val onbPrefs = appCtx.applicationContext.getSharedPreferences(ONBOARDING_PREFS, Context.MODE_PRIVATE)
            val alreadySeen = onbPrefs.getBoolean(onboardingSeenKey, false)
            onboardingCompletedLocal = alreadySeen
            val isSyntheticKey = repository.activeAccountKey.startsWith("test_") ||
                repository.activeAccountKey.startsWith("cc_") ||
                repository.activeAccountKey == "default"
            val isPublicNow = GeminiApiKeyPool.currentIsPublicEdition()
            val poolSnapNow = GeminiApiKeyPool.stateFlow.value
            if (!isSyntheticKey) {
                if (!vault.offlineOnlyMode && !isPublicNow && CloudSubtitleRepository.isCloudCcEnabledForCurrentEdition()) {
                    CloudSubtitleRepository.ensureManifestLoadedAsync(appCtx)
                }
                if (!vault.offlineOnlyMode && isPublicNow && !poolSnapNow.hasMandatoryLiveKeyForPublic) {
                    _uiState.update { it.copy(showApiKeyOnboardingSheet = true) }
                } else if (!isPublicNow && !alreadySeen && poolSnapNow.keys.isEmpty()) {
                    _uiState.update { it.copy(showApiKeyOnboardingSheet = true) }
                }
                if (!vault.offlineOnlyMode && isPublicNow && poolSnapNow.enabledCount > 0 && repository.isNetworkAvailable()) {
                    viewModelScope.launch(Dispatchers.IO) {
                        com.aurastream.app.data.runSuspendCatching { GeminiApiKeyPool.testAllKeys() }
                        enforcePublicMandatoryApiKeyGateIfNeeded(
                            "Your saved API key is dead or revoked. Add a live Gemini or Groq key to continue."
                        )
                    }
                }
            }
            val initialUid = activeFirebaseUid
            if (!vault.offlineOnlyMode && authMode == AuthMode.GOOGLE && !initialUid.isNullOrBlank()) {
                startCloudSyncIfAuthenticated(appCtx, initialUid)
            }
        }
        viewModelScope.launch(Dispatchers.Default) {
            DramaTranslator.translationUpdates.collect { delta ->
                applyTranslationDelta(delta)
            }
        }

        val validOffline = (vault.offlineEpisodes + reclaimedBg?.recentlyCompleted.orEmpty())
            .distinctBy { it.videoId to it.epNum }
            .map { ep ->
                val normalized = DramaTranslator.formatDramaTitle(ep.title).ifBlank { ep.title }
                if (normalized == ep.title) ep else ep.copy(title = normalized)
            }
        val normalizedHistory = vault.history
            .distinctBy { h -> h.id }
            .map { h ->
                val normalized = DramaTranslator.formatDramaTitle(h.title).ifBlank { h.title }
                if (normalized == h.title) h else h.copy(title = normalized)
            }
        val completedKeys = validOffline.map { "${it.videoId}:${it.epNum}" }.toSet()
        val restoredActive = LinkedHashMap<String, ActiveDownload>()
        vault.pendingDownloads.forEach { task ->
            val taskKey = "${task.videoId}:${task.epNum}"
            if (!completedKeys.contains(taskKey) && !restoredActive.containsKey(taskKey)) {
                val quality = runCatching { DownloadQuality.valueOf(task.qualityName) }.getOrDefault(DownloadQuality.AUTO)
                pendingQualityByKey[taskKey] = quality
                val isFailedTask = !task.failedReason.isNullOrBlank()
                val isUserPausedTask = !isFailedTask && task.userPaused
                if (isUserPausedTask) {
                    pausedDownloadKeys.add(taskKey)
                }
                val (safeDown, safeTotal, safePct) = reconcileDownloadProgress(
                    downloadedBytes = task.downloadedBytes,
                    totalBytes = task.totalBytes,
                    reportedPercent = 0
                )
                val cleanTitle = DramaTranslator.formatDramaTitle(task.title).ifBlank { task.title }
                val restoredItem = ActiveDownload(
                    key = taskKey,
                    videoId = task.videoId,
                    epNum = task.epNum,
                    title = "$cleanTitle - EP ${task.epNum}",
                    cover = task.cover,
                    progressPercent = safePct,
                    speedBytesPerSec = 0L,
                    totalBytes = safeTotal,
                    downloadedBytes = safeDown,
                    paused = isUserPausedTask,
                    waitingReason = if (!isUserPausedTask && !isFailedTask) {
                        if (vault.offlineOnlyMode) "Offline-Only Mode" else downloadNetworkWaitReason()
                    } else null,
                    failedReason = task.failedReason,
                    isActivelyDownloading = false
                )
                restoredActive[taskKey] = restoredItem
            }
        }
        if (reclaimedBg != null) {
            reclaimedBg.qualities.forEach { (k, q) -> pendingQualityByKey[k] = q }
            reclaimedBg.activeDownloads.forEach { (k, liveDl) ->
                if (!completedKeys.contains(k)) {
                    val isFailed = !liveDl.failedReason.isNullOrBlank()
                    val isPaused = !isFailed && (liveDl.paused || reclaimedBg.queuePaused)
                    if (isPaused) pausedDownloadKeys.add(k) else pausedDownloadKeys.remove(k)
                    val waitReason = if (!isPaused && !isFailed) {
                        if (vault.offlineOnlyMode) "Offline-Only Mode" else liveDl.waitingReason ?: downloadNetworkWaitReason()
                    } else null
                    restoredActive[k] = liveDl.copy(
                        paused = isPaused,
                        waitingReason = waitReason,
                        isActivelyDownloading = false,
                        speedBytesPerSec = 0L
                    )
                }
            }
        }

        _uiState.update {
            it.copy(
                likes = vault.likes,
                favs = vault.favs,
                watchLater = vault.watchLater,
                follows = vault.follows,
                history = normalizedHistory,
                searchHist = vault.searchHist.distinctBy { q -> q.lowercase(Locale.ROOT) },
                offlineEpisodes = validOffline,
                verifiedOfflineKeys = validOffline.map { ep -> ep.videoId to ep.epNum }.toSet(),
                activeDownloads = restoredActive,
                playInfoCache = if (reclaimedBg != null && reclaimedBg.playInfoCache.isNotEmpty()) {
                    it.playInfoCache + reclaimedBg.playInfoCache
                } else {
                    it.playInfoCache
                },
                isDownloadQueuePaused = restoredActive.isNotEmpty() && restoredActive.values.all { d -> d.paused },
                themePreference = runCatching { ThemePreference.valueOf(vault.themePreference) }.getOrDefault(ThemePreference.LIGHT),
                accentColor = runCatching { AccentColor.valueOf(vault.accentColor) }.getOrDefault(AccentColor.BLUE),
                muteOnStartup = vault.muteOnStartup,
                isMuted = vault.muteOnStartup,
                swipeEp = vault.swipeEp,
                stopAfterOneEp = vault.stopAfterOneEp,
                loopSingleEpisode = vault.loopSingleEpisode,
                preferHevc = vault.preferHevc,
                autoLine = vault.autoLine,
                wifiTurboMode = vault.wifiTurboMode,
                strictSecurity = vault.strictSecurity,
                proxyMode = runCatching { ProxyMode.valueOf(vault.proxyMode) }.getOrDefault(ProxyMode.SYSTEM),
                customProxyUrl = vault.customProxyUrl,
                downloadQuality = runCatching { DownloadQuality.valueOf(vault.downloadQuality) }.getOrDefault(DownloadQuality.AUTO),
                streamQualityMode = runCatching { StreamQualityMode.valueOf(vault.streamQualityMode) }.getOrDefault(StreamQualityMode.AUTO),
                videoScaleMode = runCatching { VideoScaleMode.valueOf(vault.videoScaleMode) }.getOrDefault(VideoScaleMode.SHORTS),
                wifiOnlyDownload = vault.wifiOnlyDownload,
                autoDownloadNext = vault.autoDownloadNext,
                autoDeleteWatched = vault.autoDeleteWatched,
                fullEpisodePreCache = vault.fullEpisodePreCache,
                nextEpisodePreload = vault.nextEpisodePreload,
                autoSkipIntroSec = vault.autoSkipIntroSec,
                userProfile = initialProfile,
                authMode = authMode,
                accountEmail = accountEmail,
                userId = resolvedUserId,
                firebaseUid = firebaseUid?.takeIf { it.isNotBlank() && !CloudUserSyncRepository.isDisallowedGuestUid(it) },
                baseLineUrl = api.currentBase,
                episodeReminders = sortEpisodeReminders(vault.episodeReminders),
                episodeReleaseNotificationsEnabled = vault.episodeReleaseNotificationsEnabled,
                pictureInPictureEnabled = vault.pictureInPictureEnabled,
                ccEnabled = vault.ccEnabled,
                aiCcEnabled = vault.aiCcEnabled,
                autoSyncR2CcPack = if (BuildConfig.ADS_ENABLED) false else vault.autoSyncR2CcPack,
                ccTextSize = runCatching { CcTextSize.valueOf(vault.ccTextSize) }.getOrDefault(CcTextSize.MEDIUM),
                ccStyle = runCatching { CcStyle.valueOf(vault.ccStyle) }.getOrDefault(CcStyle.STUDIO),
                ccPosX = VoiceSubtitleEngine.clampCcPosition(vault.ccPosX, vault.ccPosY).first,
                ccPosY = VoiceSubtitleEngine.clampCcPosition(vault.ccPosX, vault.ccPosY).second,
                ccTextScale = if (vault.ccTextScale > 0f) {
                    VoiceSubtitleEngine.clampCcTextScale(vault.ccTextScale)
                } else {
                    val legacySize = runCatching { CcTextSize.valueOf(vault.ccTextSize) }.getOrDefault(CcTextSize.MEDIUM)
                    VoiceSubtitleEngine.ccTextScaleFromLegacySize(legacySize)
                },
                ccBgOpacity = com.aurastream.app.ui.screens.clampCcBgOpacity(vault.ccBgOpacity),
                ccPosXLandscape = VoiceSubtitleEngine.clampCcPosition(vault.ccPosXLandscape, vault.ccPosYLandscape).first,
                ccPosYLandscape = VoiceSubtitleEngine.clampCcPosition(vault.ccPosXLandscape, vault.ccPosYLandscape).second,
                customCollections = vault.customCollections.distinctBy { c -> c.id }.take(40),
                offlineOnlyMode = vault.offlineOnlyMode,
                libraryUpdatedAtMs = vault.libraryUpdatedAtMs.coerceAtLeast(0L),
                settingsUpdatedAtMs = vault.settingsUpdatedAtMs.coerceAtLeast(0L),
                settingsDirtyForCloud = vault.settingsDirtyForCloud,
                playbackSpeed = vault.playbackSpeed.takeIf { it.isFinite() }?.coerceIn(0.5f, 3.0f) ?: 1.0f,
                subtitleOffsetMsByKey = vault.subtitleOffsetMsByKey.entries
                    .take(48)
                    .associate { (k, v) -> k to VoiceSubtitleEngine.clampSubtitleOffsetMs(v) }
                    .filterValues { it != 0L },
                blContentMode = FeedContentFilter.parseBlContentMode(vault.blContentMode),
                hiddenTags = vault.hiddenTags
                    .map { FeedContentFilter.canonicalTagKey(it) }
                    .filter { it.isNotEmpty() }
                    .take(FeedContentFilter.MAX_HIDDEN_TAGS)
                    .toSet(),
                dismissedVideoIds = vault.dismissedVideoIds
                    .filter { it > 0 }
                    .take(FeedContentFilter.MAX_DISMISSED_VIDEO_IDS)
                    .toSet(),
                dislikedTagWeights = vault.dislikedTagWeights.entries
                    .filter { (k, v) -> k.isNotBlank() && v.isFinite() && v > 0.0 }
                    .take(FeedContentFilter.MAX_DISLIKED_TAGS)
                    .associate { (k, v) -> k.trim().lowercase(Locale.ROOT) to v.coerceIn(0.1, 9.0) },
                needsAdditiveCloudMerge = vault.needsAdditiveCloudMerge
            )
        }

        if (restoredActive.isNotEmpty()) {
            syncBackgroundServiceNotification(_uiState.value)
        }
        observeNotificationCommands()
        observeNetworkChanges()
        if (restoredActive.values.any { !it.paused && it.failedReason == null }) {
            scheduleDownloadWorkers()
            ensureDownloadWatchdogRunning()
        }

        // Measure restored partial downloads, read Wi-Fi link metrics, sweep orphaned dirs & verify offline files off Main Thread
        val initialActiveKeys = completedKeys + restoredActive.keys
        val pendingSnapshot = vault.pendingDownloads
        viewModelScope.launch(Dispatchers.IO) {
            val mediaRoot = repository.offlineMediaDir()
            val initialWifiMetrics = repository.readWifiLinkMetrics()
            val measuredPartialByKey = HashMap<String, Triple<Long, Long, Int>>()
            if (restoredActive.isNotEmpty()) {
                pendingSnapshot.forEach { task ->
                    val k = "${task.videoId}:${task.epNum}"
                    if (restoredActive.containsKey(k)) {
                        val partialBytes = repository.measureDirectoryBytes(File(mediaRoot, "${task.videoId}_ep${task.epNum}"))
                        if (partialBytes > 0L) {
                            val estTotal = maxOf(partialBytes + 1024L * 1024L, AuraRepository.DEFAULT_HEVC_EPISODE_BYTES)
                            val pct = ((partialBytes * 100L) / estTotal).toInt().coerceIn(1, 95)
                            measuredPartialByKey[k] = Triple(partialBytes, estTotal, pct)
                        }
                    }
                }
            }
            _uiState.update { state ->
                val hydratedDownloads = if (measuredPartialByKey.isEmpty()) {
                    state.activeDownloads
                } else {
                    state.activeDownloads.mapValues { (k, item) ->
                        val measured = measuredPartialByKey[k]
                        if (measured != null && item.downloadedBytes == 0L) {
                            item.copy(
                                downloadedBytes = measured.first,
                                totalBytes = measured.second,
                                progressPercent = measured.third
                            )
                        } else {
                            item
                        }
                    }
                }
                state.copy(
                    wifiMetrics = initialWifiMetrics,
                    activeDownloads = hydratedDownloads
                )
            }
            runCatching {
                val regex = Regex("""^(\d+)_ep(\d+)$""")
                val liveState = _uiState.value
                val otherAccountKeys = repository.collectOfflineAndPendingKeysAcrossAllAccounts(
                    excludeCurrentAccount = true
                )
                val liveKeys = initialActiveKeys +
                    liveState.offlineEpisodes.map { "${it.videoId}:${it.epNum}" } +
                    liveState.activeDownloads.keys +
                    otherAccountKeys
                val nowMs = System.currentTimeMillis()
                mediaRoot.listFiles()?.forEach { child ->
                    if (child.isDirectory) {
                        val m = regex.matchEntire(child.name) ?: return@forEach
                        val folderKey = "${m.groupValues[1]}:${m.groupValues[2]}"
                        val ageMs = (nowMs - child.lastModified()).coerceAtLeast(0L)
                        if (!liveKeys.contains(folderKey) && ageMs > 60_000L) {
                            runCatching { child.deleteRecursively() }
                        }
                    }
                }
            }
            repository.appContext?.let { appCtx ->
                EpisodeAudioExtractor.cleanupStaleTempFiles(appCtx)
                val backupSnap = PersonalCcBackupManager.readBackupSnapshot(appCtx, repository.activeAccountKey)
                val r2Status = CloudSubtitleRepository.readSavedR2PackSyncStatus(appCtx)
                _uiState.update {
                    it.copy(
                        personalBackupSnapshot = backupSnap,
                        r2PackSyncState = R2PackSyncState(
                            syncedEpisodes = r2Status.syncedEpisodes,
                            totalR2Episodes = r2Status.totalR2Episodes,
                            totalR2Series = r2Status.totalR2Series,
                            packBytes = r2Status.packBytes,
                            lastSyncedAtMs = r2Status.lastSyncedAtMs,
                            updatedAtTag = r2Status.updatedAtTag
                        )
                    )
                }
                val liveNow = _uiState.value
                val isLoopback = api.currentBase.contains("127.0.0.1") || api.currentBase.contains("localhost")
                if (!BuildConfig.ADS_ENABLED && !liveNow.offlineOnlyMode) {
                    if (repository.isNetworkAvailable() && !isLoopback) {
                        CloudSubtitleRepository.scheduleAutoBackupAllLocalIfPersonal(appCtx, initialDelayMs = 6_000L)
                        schedulePersonalLibraryCcPreSyncImpl(initialDelayMs = 5_000L)
                        if (liveNow.autoSyncR2CcPack) {
                            scheduleR2FullPackSyncImpl(initialDelayMs = 3_500L)
                        }
                    }
                    val hasLocalDataToBackup = liveNow.favs.isNotEmpty() ||
                        liveNow.history.isNotEmpty() ||
                        liveNow.likes.isNotEmpty() ||
                        liveNow.watchLater.isNotEmpty() ||
                        liveNow.customCollections.isNotEmpty() ||
                        liveNow.offlineEpisodes.isNotEmpty()
                    if (hasLocalDataToBackup &&
                        (!backupSnap.hasBackupZip ||
                            backupSnap.favCount != liveNow.favs.size ||
                            backupSnap.historyCount != liveNow.history.size)
                    ) {
                        schedulePersonalAutoBackupImpl(delayMs = 4_000L)
                    }
                }
            }
            val offlineToVerify = _uiState.value.offlineEpisodes
            if (offlineToVerify.isNotEmpty()) {
                val verified = offlineToVerify
                    .filter { ep -> AuraRepository.isOfflineMediaPlayable(ep.videoUrl) }
                    .map { ep -> ep.videoId to ep.epNum }
                    .toSet()
                val subtitleFlagsByKey = offlineToVerify.associate { ep ->
                    val epDir = resolveOfflineEpisodeDir(ep.videoId, ep.epNum, ep.videoUrl)
                    val hasCc = epDir != null && VoiceSubtitleEngine.offlineSubtitleFile(epDir).let {
                        it.exists() && it.length() > 12L
                    }
                    (ep.videoId to ep.epNum) to hasCc
                }
                val startupKeys = offlineToVerify.map { ep -> ep.videoId to ep.epNum }.toSet()
                val startupCcFlagsByKey = offlineToVerify.associate { ep ->
                    (ep.videoId to ep.epNum) to ep.hasOfflineSubtitles
                }
                val prunedAny = verified.size < startupKeys.size
                var ccFlagUpdated = false
                _uiState.update { state ->
                    ccFlagUpdated = false
                    // Preserve any episodes newly completed since startup while pruning broken ones
                    val newlyAdded = state.offlineEpisodes
                        .filter { ep -> (ep.videoId to ep.epNum) !in startupKeys }
                        .map { ep -> ep.videoId to ep.epNum }
                        .toSet()
                    val filtered = if (prunedAny) {
                        state.offlineEpisodes.filter { ep ->
                            val k = ep.videoId to ep.epNum
                            k in verified || k in newlyAdded
                        }
                    } else {
                        state.offlineEpisodes
                    }
                    val syncedEpisodes = filtered.map { ep ->
                        val k = ep.videoId to ep.epNum
                        val actualCc = subtitleFlagsByKey[k]
                        val changedSinceStartup = startupCcFlagsByKey[k]?.let { it != ep.hasOfflineSubtitles } ?: false
                        if (actualCc != null && actualCc != ep.hasOfflineSubtitles && (actualCc || !changedSinceStartup)) {
                            ccFlagUpdated = true
                            ep.copy(hasOfflineSubtitles = actualCc)
                        } else {
                            ep
                        }
                    }
                    state.copy(
                        offlineEpisodes = syncedEpisodes,
                        verifiedOfflineKeys = verified + newlyAdded
                    )
                }
                if (prunedAny || ccFlagUpdated) {
                    saveLocalOnly()
                }
                backfillOfflineMediaIfNeeded()
            }
        }

        observeParallelOfflineCcCompletions()
        bootstrapUpstreamData()
    }

    private fun observeParallelOfflineCcCompletions() {
        viewModelScope.launch {
            com.aurastream.app.data.OfflineMediaPipeline.ccCompletedEvents.collect { event ->
                if (event.accountKey.isNotEmpty() && event.accountKey != repository.activeAccountKey) return@collect
                val key = VoiceSubtitleEngine.cacheKey(event.videoId, event.epNum)
                var updatedOfflineFlag = false
                _uiState.update { st ->
                    updatedOfflineFlag = false
                    val nextOffline = st.offlineEpisodes.map { ep ->
                        if (ep.videoId == event.videoId && ep.epNum == event.epNum && !ep.hasOfflineSubtitles) {
                            updatedOfflineFlag = true
                            ep.copy(hasOfflineSubtitles = true)
                        } else {
                            ep
                        }
                    }
                    val nextTracks = if (event.track != null && event.track.cues.isNotEmpty()) {
                        boundedMapPut(st.subtitleTracks, key, event.track, 24)
                    } else {
                        st.subtitleTracks
                    }
                    if (updatedOfflineFlag || nextTracks !== st.subtitleTracks) {
                        st.copy(offlineEpisodes = nextOffline, subtitleTracks = nextTracks)
                    } else {
                        st
                    }
                }
                if (updatedOfflineFlag) {
                    saveLocalOnly()
                }
                if (event.track != null && event.track.cues.isNotEmpty() && !BuildConfig.ADS_ENABLED) {
                    schedulePersonalAutoBackupImpl(delayMs = 3_500L)
                }
            }
        }
    }

    fun offlineMediaRootDir(): File = repository.offlineMediaDir()

    fun backfillOfflineMediaIfNeeded() {
        val appCtx = repository.appContext ?: return
        val snap = _uiState.value
        val episodes = snap.offlineEpisodes
        if (episodes.isEmpty()) return
        val isOnline = repository.isNetworkAvailable()
        val allowNet = isOnline && !snap.offlineOnlyMode
        val canUseNetForCc = allowNet && (!snap.wifiOnlyDownload || repository.isOnWifi())
        val allowAiNow = canUseNetForCc && snap.aiCcEnabled && (!GeminiApiKeyPool.currentIsPublicEdition() || GeminiApiKeyPool.hasVerifiedLiveKeys())
        com.aurastream.app.data.OfflineMediaPipeline.backfillOfflineEpisodes(
            context = appCtx,
            accountKey = repository.activeAccountKey,
            offlineMediaRoot = repository.offlineMediaDir(),
            episodes = episodes,
            allowNetworkForCovers = allowNet,
            allowParallelCc = true,
            allowAiGeneration = allowAiNow,
            allowNetworkForCc = canUseNetForCc,
            history = snap.history
        )
    }

    private fun observeNetworkChanges() {
        networkObserverJob?.cancel()
        networkObserverJob = viewModelScope.launch(Dispatchers.IO) {
            var previous: AuraRepository.NetworkStatus? = null
            repository.observeNetworkConnectivity().collect { current ->
                networkWakeFlow.tryEmit(Unit)
                val metrics = repository.readWifiLinkMetrics()
                _uiState.update { it.copy(wifiMetrics = metrics) }
                val prev = previous
                previous = current
                if (prev != null && !_uiState.value.offlineOnlyMode) {
                    val internetReturned = !prev.isConnected && current.isConnected
                    val wifiReturnedForWifiOnly = !prev.isWifi && current.isWifi && _uiState.value.wifiOnlyDownload
                    if (internetReturned || wifiReturnedForWifiOnly) {
                        autoRetryFailedDownloadsOnNetworkRestore()
                        val snapNow = _uiState.value
                        if (snapNow.offlineEpisodes.isNotEmpty()) {
                            backfillOfflineMediaIfNeeded()
                        }
                    }
                    if (internetReturned) {
                        AesImageDecryptor.clearFailedUrls()
                        HybridDramaTranslator.onNetworkRestored()
                        val snap = _uiState.value
                        snap.communityPosts.take(20).forEach { post ->
                            val rawT = post.rawTitle.trim()
                            if (rawT.isNotEmpty() && DramaTranslator.containsCjk(rawT)) {
                                HybridDramaTranslator.enqueue(TranslationFieldKind.TITLE, rawT, post.title)
                            }
                            val rawC = post.rawContent.trim()
                            if (rawC.isNotEmpty() && DramaTranslator.containsCjk(rawC)) {
                                HybridDramaTranslator.enqueue(TranslationFieldKind.DESC, rawC, post.content)
                            }
                        }
                        snap.homeCatalog.take(12).forEach { card ->
                            val rawT = card.rawTitle.trim()
                            if (rawT.isNotEmpty() && DramaTranslator.containsCjk(rawT)) {
                                HybridDramaTranslator.enqueue(TranslationFieldKind.TITLE, rawT, card.title)
                            }
                        }
                        if (snap.playErrorByKey.isNotEmpty()) {
                            _uiState.update { it.copy(playErrorByKey = emptyMap()) }
                        }
                        if ((snap.homeCatalog.isEmpty() || snap.feedError != null) && !snap.isLoadingFeed) {
                            refreshHomeFeed()
                        }
                        if (snap.episodeReminders.isNotEmpty()) {
                            checkEpisodeReminders(manual = false)
                        }
                    }
                }
            }
        }
    }

    private fun observeNotificationCommands() {
        viewModelScope.launch {
            DownloadForegroundService.commands.collect { command ->
                when (command) {
                    DownloadNotificationCommand.PAUSE_ALL -> {
                        if (!_uiState.value.isDownloadQueuePaused && _uiState.value.activeDownloads.isNotEmpty()) {
                            togglePauseAllDownloads()
                        }
                    }
                    DownloadNotificationCommand.RESUME_ALL -> {
                        if (_uiState.value.activeDownloads.isNotEmpty()) {
                            resumeQueueFromNotification()
                        }
                    }
                    DownloadNotificationCommand.CANCEL_ALL -> {
                        if (_uiState.value.activeDownloads.isNotEmpty()) {
                            cancelAllActiveDownloads()
                        }
                    }
                }
            }
        }
    }

    internal fun syncBackgroundServiceNotification(state: AuraUiState = _uiState.value) {
        val hasRunnable = !state.offlineOnlyMode && !state.isDownloadQueuePaused && state.activeDownloads.values.any {
            !it.paused && !pausedDownloadKeys.contains(it.key) && it.failedReason == null
        }
        hasActiveOrQueuedDownloads.set(hasRunnable)
        repository.syncDownloadNotification(state.activeDownloads)
        if (hasRunnable) {
            ensureDownloadWatchdogRunning()
        }
    }

    private fun ensureDownloadWatchdogRunning() {
        if (_uiState.value.offlineOnlyMode) return
        val watchdogJob = synchronized(downloadSchedulerLock) {
            if (downloadWatchdogJob?.isActive == true) return
            viewModelScope.launch(Dispatchers.IO, start = CoroutineStart.LAZY) {
                try {
                    while (true) {
                        delay(5_000L)
                        val snap = _uiState.value
                        val unpausedItems = if (snap.isDownloadQueuePaused) {
                            emptyList()
                        } else {
                            snap.activeDownloads.values.filter { item ->
                                !item.paused && !pausedDownloadKeys.contains(item.key) && item.failedReason == null
                            }
                        }
                        if (unpausedItems.isEmpty()) {
                            hasActiveOrQueuedDownloads.set(false)
                            break
                        }
                        hasActiveOrQueuedDownloads.set(true)

                        // Re-probe fresh OS network state in case ConnectivityManager callback was delayed in background
                        repository.refreshNetworkStatusNow()
                        val netUsable = canUseDownloadNetwork()
                        val nowMs = monotonicClockMs()

                        // Wake workers waiting on connectivity once OS network is ready again
                        if (netUsable) {
                            val staleWaitingKeys = unpausedItems.filter { item ->
                                item.waitingReason?.startsWith("Waiting", ignoreCase = true) == true
                            }.map { it.key }
                            if (staleWaitingKeys.isNotEmpty()) {
                                staleWaitingKeys.forEach { k ->
                                    retryCooldownUntilMs.remove(k)
                                    updateActiveDownloadItem(k) { cur ->
                                        if (cur.waitingReason?.startsWith("Waiting", ignoreCase = true) == true) {
                                            cur.copy(waitingReason = null)
                                        } else cur
                                    }
                                }
                            }
                            networkWakeFlow.tryEmit(Unit)
                        }

                        // Clear expired retry cooldowns and stale Retry labels in case coroutine delay() stretched during Doze
                        val expiredRetryKeys = retryCooldownUntilMs.entries
                            .filter { (_, untilMs) -> untilMs <= nowMs }
                            .map { it.key }
                        if (expiredRetryKeys.isNotEmpty()) {
                            expiredRetryKeys.forEach { k ->
                                retryCooldownUntilMs.remove(k)
                                updateActiveDownloadItem(k) { cur ->
                                    if (cur.waitingReason?.startsWith("Retry", ignoreCase = true) == true) {
                                        cur.copy(waitingReason = null)
                                    } else cur
                                }
                            }
                        }

                        // Detect sockets that silently froze without bytes or IOException for >45s in background
                        if (netUsable) {
                            val stalledJobs = mutableListOf<Job>()
                            val stalledKeys = mutableListOf<String>()
                            for (item in unpausedItems) {
                                val isRetryStatus = item.waitingReason?.startsWith("Retry", ignoreCase = true) == true
                                val isDownloading = item.isActivelyDownloading && (item.waitingReason == null || isRetryStatus)
                                if (!isDownloading) {
                                    lastWorkerProgressMs.remove(item.key)
                                    continue
                                }
                                val prev = lastWorkerProgressMs[item.key]
                                if (prev == null || item.downloadedBytes > prev.first) {
                                    lastWorkerProgressMs[item.key] = item.downloadedBytes to nowMs
                                } else if ((nowMs - prev.second) >= 45_000L) {
                                    lastWorkerProgressMs.remove(item.key)
                                    synchronized(downloadSchedulerLock) {
                                        downloadJobs.remove(item.key)
                                    }?.let { job ->
                                        val nextAttempt = (retryAttemptByKey[item.key] ?: 0) + 1
                                        if (nextAttempt > MAX_AUTO_DOWNLOAD_RETRIES) {
                                            retryAttemptByKey.remove(item.key)
                                            retryCooldownUntilMs.remove(item.key)
                                            retryWakeJobs.remove(item.key)?.cancel()
                                            markDownloadFailedImpl(
                                                key = item.key,
                                                partialBytes = item.downloadedBytes,
                                                reason = "Download stalled",
                                                silentQueue = true
                                            )
                                        } else {
                                            val backoffSec = when (nextAttempt) {
                                                1 -> 3L
                                                2 -> 6L
                                                3 -> 10L
                                                4 -> 16L
                                                else -> 25L
                                            }
                                            retryAttemptByKey[item.key] = nextAttempt
                                            retryCooldownUntilMs[item.key] = nowMs + backoffSec * 1000L
                                            updateActiveDownloadItem(item.key) { cur ->
                                                cur.copy(
                                                    isActivelyDownloading = false,
                                                    speedBytesPerSec = 0L,
                                                    retryCount = nextAttempt,
                                                    maxRetries = MAX_AUTO_DOWNLOAD_RETRIES,
                                                    waitingReason = "Retry $nextAttempt/$MAX_AUTO_DOWNLOAD_RETRIES in ${backoffSec}s"
                                                )
                                            }
                                            val stalledKey = item.key
                                            retryWakeJobs.remove(stalledKey)?.cancel()
                                            retryWakeJobs[stalledKey] = viewModelScope.launch(Dispatchers.IO) {
                                                val selfWake = currentCoroutineContext()[Job]
                                                try {
                                                    delay(backoffSec * 1000L)
                                                    if (!_uiState.value.offlineOnlyMode &&
                                                        !_uiState.value.isDownloadQueuePaused &&
                                                        !pausedDownloadKeys.contains(stalledKey) &&
                                                        _uiState.value.activeDownloads.containsKey(stalledKey)
                                                    ) {
                                                        retryCooldownUntilMs.remove(stalledKey)
                                                        updateActiveDownloadItem(stalledKey) { cur ->
                                                            if (cur.waitingReason?.startsWith("Retry", ignoreCase = true) == true) {
                                                                cur.copy(waitingReason = null)
                                                            } else cur
                                                        }
                                                        scheduleDownloadWorkers()
                                                    }
                                                } finally {
                                                    if (selfWake != null) {
                                                        retryWakeJobs.remove(stalledKey, selfWake)
                                                    }
                                                }
                                            }
                                            stalledKeys.add(item.key)
                                        }
                                        stalledJobs.add(job)
                                    }
                                }
                            }
                            if (stalledKeys.isNotEmpty()) {
                                _uiState.update { state ->
                                    if (stalledKeys.any { state.playInfoCache.containsKey(it) }) {
                                        state.copy(playInfoCache = state.playInfoCache - stalledKeys.toSet())
                                    } else {
                                        state
                                    }
                                }
                            }
                            stalledJobs.forEach { it.cancel() }
                        }

                        // Keep foreground service, notification progress & locks synchronized across background transitions
                        repository.syncDownloadNotification(_uiState.value.activeDownloads)

                        // Refill any empty worker slots cleanly
                        val activeCount = synchronized(downloadSchedulerLock) {
                            downloadJobs.entries.removeAll { it.value.isCompleted || it.value.isCancelled }
                            downloadJobs.size
                        }
                        if (activeCount < MAX_PARALLEL_DOWNLOADS && netUsable) {
                            scheduleDownloadWorkers()
                        }
                    }
                } finally {
                    val selfJob = coroutineContext[Job]
                    synchronized(downloadSchedulerLock) {
                        if (downloadWatchdogJob === selfJob) {
                            downloadWatchdogJob = null
                        }
                    }
                }
            }.also { downloadWatchdogJob = it }
        }
        watchdogJob.start()
    }

    fun hasActiveUnpausedDownloads(): Boolean {
        val snap = _uiState.value
        return !snap.offlineOnlyMode && !snap.isDownloadQueuePaused && snap.activeDownloads.values.any {
            !it.paused && !pausedDownloadKeys.contains(it.key) && it.failedReason == null
        }
    }

    internal fun cancelAllOnlineBrowseJobs() {
        homeFeedJob?.cancel()
        homeFeedJob = null
        homeLoadMoreJob?.cancel()
        homeLoadMoreJob = null
        searchJob?.cancel()
        searchJob = null
        searchLoadMoreJob?.cancel()
        searchLoadMoreJob = null
        searchPostLoadMoreJob?.cancel()
        searchPostLoadMoreJob = null
        channelLoadJob?.cancel()
        channelLoadJob = null
        channelLoadMoreJob?.cancel()
        channelLoadMoreJob = null
        tagLoadJob?.cancel()
        tagLoadJob = null
        tagLoadMoreJob?.cancel()
        tagLoadMoreJob = null
        topicLoadJob?.cancel()
        topicLoadJob = null
        creatorLoadJob?.cancel()
        creatorLoadJob = null
        communityRefreshJob?.cancel()
        communityRefreshJob = null
        communityLoadMoreJob?.cancel()
        communityLoadMoreJob = null
        rankingJob?.cancel()
        rankingJob = null
        playFetchJobs.values.toList().forEach { it.cancel() }
        playFetchJobs.clear()
    }

    fun onAppEnteringBackground(isInPipMode: Boolean = false) {
        if (!isInPipMode) {
            // Leaving foreground video playback: unlock full parallel download workers (8 HLS / 6 MP4)
            // instead of staying throttled to 2 background workers.
            AuraApiClient.isLivePlaybackActive = false
        }
        val snap = _uiState.value
        val hasRunnable = hasActiveUnpausedDownloads()
        hasActiveOrQueuedDownloads.set(hasRunnable)
        val hasPendingSave = synchronized(localSaveLock) { localSaveJob?.isActive == true }
        if (hasPendingSave || hasRunnable || snap.activeDownloads.isNotEmpty()) {
            flushLocalSaveImmediately()
        }
        if (hasRunnable || snap.activeDownloads.isNotEmpty()) {
            DownloadForegroundService.clearForegroundStartCooldown()
            repository.syncDownloadNotification(snap.activeDownloads)
            if (hasRunnable) {
                ensureDownloadWatchdogRunning()
                scheduleDownloadWorkers()
            }
        }
    }

    fun onAppReturnedToForeground() {
        DownloadForegroundService.clearForegroundStartCooldown()
        viewModelScope.launch(Dispatchers.IO) {
            repository.refreshNetworkStatusNow()
            val metrics = repository.readWifiLinkMetrics()
            _uiState.update { it.copy(wifiMetrics = metrics) }
            networkWakeFlow.tryEmit(Unit)
            val snap = _uiState.value
            if (isOnlineRequestsAllowed(snap)) {
                AesImageDecryptor.clearFailedUrls()
                if (snap.playErrorByKey.isNotEmpty()) {
                    _uiState.update { it.copy(playErrorByKey = emptyMap()) }
                }
                if ((snap.homeCatalog.isEmpty() || snap.feedError != null) && !snap.isLoadingFeed) {
                    refreshHomeFeed()
                }
            }
            if (snap.activeDownloads.isNotEmpty()) {
                val nowMs = monotonicClockMs()
                retryCooldownUntilMs.entries.removeIf { (_, untilMs) -> untilMs <= nowMs }
                if (canUseDownloadNetwork()) {
                    snap.activeDownloads.values.forEach { item ->
                        if (!item.paused && item.failedReason == null &&
                            item.waitingReason?.startsWith("Waiting", ignoreCase = true) == true
                        ) {
                            updateActiveDownloadItem(item.key) { cur -> cur.copy(waitingReason = null) }
                        }
                    }
                }
                syncBackgroundServiceNotification(_uiState.value)
                scheduleDownloadWorkers()
            }
        }
    }

    fun onNotificationPermissionResult(granted: Boolean) {
        if (granted && _uiState.value.activeDownloads.isNotEmpty()) {
            DownloadForegroundService.clearForegroundStartCooldown()
            syncBackgroundServiceNotification(_uiState.value)
        }
    }

    internal fun bootstrapUpstreamData() {
        if (_uiState.value.offlineOnlyMode) return
        // Start Home feed and discovery metadata immediately so carousels never swap cards after startup
        refreshHomeFeed()
        loadDiscoveryMetadata()
        val isLoopback = api.currentBase.contains("127.0.0.1") || api.currentBase.contains("localhost")
        if (!isLoopback) {
            viewModelScope.launch(Dispatchers.IO) {
                launch { api.discoverMirrors() }
                delay(2000)
                if (isOnlineRequestsAllowed()) {
                    launch { checkForAppUpdate(manual = false) }
                    if (_uiState.value.episodeReminders.isNotEmpty()) {
                        launch { checkEpisodeReminders(manual = false) }
                    }
                }
            }
        }
    }

    suspend fun awaitSignOutCloudFlush(timeoutMs: Long = 2_500L) {
        val job = pendingSignOutCloudFlushJob ?: return
        kotlinx.coroutines.withTimeoutOrNull(timeoutMs) { job.join() }
        if (pendingSignOutCloudFlushJob === job) pendingSignOutCloudFlushJob = null
    }

    fun prepareForSignOut() {
        pendingSignOutCloudFlushJob = flushPendingCloudUploadsForSignOutImpl()
        isSigningOutForClear = true
        BackgroundDownloadRunner.stopAll(repository.appContext)
        com.aurastream.app.data.OfflineMediaPipeline.cancelAll()
        cloudSyncInitJob?.cancel()
        cloudSyncInitJob = null
        cloudSettingsJob?.cancel()
        cloudSettingsJob = null
        cloudApiKeysJob?.cancel()
        cloudApiKeysJob = null
        cloudSettingsUploadJob?.cancel()
        cloudSettingsUploadJob = null
        cloudLibraryJob?.cancel()
        cloudLibraryJob = null
        cloudLibraryUploadJob?.cancel()
        cloudLibraryUploadJob = null
        deferredCloudLibraryReplayJob?.cancel()
        deferredCloudLibraryReplayJob = null
        deferredCloudSettingsReplayJob?.cancel()
        deferredCloudSettingsReplayJob = null
        deferredCloudLibrary = null
        deferredCloudSettings = null
        localCcBackfillJob?.cancel()
        localCcBackfillJob = null
        personalBackupRefreshJob?.cancel()
        personalBackupRefreshJob = null
        personalLibraryCcSyncJob?.cancel()
        personalLibraryCcSyncJob = null
        r2PackSyncJob?.cancel()
        r2PackSyncJob = null
        downloadWatchdogJob?.cancel()
        downloadWatchdogJob = null
        synchronized(localSaveLock) {
            localSaveRevision.incrementAndGet()
            localSaveJob?.cancel()
            localSaveJob = null
        }
        sleepTimerJob?.cancel()
        toastJob?.cancel()
        searchJob?.cancel()
        searchLoadMoreJob?.cancel()
        searchPostLoadMoreJob?.cancel()
        channelLoadJob?.cancel()
        channelLoadMoreJob?.cancel()
        tagLoadJob?.cancel()
        tagLoadMoreJob?.cancel()
        topicLoadJob?.cancel()
        creatorLoadJob?.cancel()
        communityRefreshJob?.cancel()
        communityLoadMoreJob?.cancel()
        rankingJob?.cancel()
        homeFeedJob?.cancel()
        homeLoadMoreJob?.cancel()
        networkObserverJob?.cancel()
        lastWorkerProgressMs.clear()
        val jobsToCancel = synchronized(downloadSchedulerLock) {
            downloadJobs.values.toList().also { downloadJobs.clear() }
        }
        jobsToCancel.forEach { it.cancel() }
        retryWakeJobs.values.forEach { it.cancel() }
        retryWakeJobs.clear()
        val activeSubtitleJobs = synchronized(subtitleJobsLock) {
            subtitleJobUrls.clear()
            subtitleJobs.values.toList().also { subtitleJobs.clear() }
        }
        activeSubtitleJobs.forEach { it.cancel() }
        prefetchingSubtitleKeys.clear()
        batchOfflineCcJob?.cancel()
        batchOfflineCcJob = null
        nextEpisodeCcPreGenJob?.cancel()
        nextEpisodeCcPreGenJob = null
        prebufferJob?.cancel()
        prebufferJob = null
        fullCacheJob?.cancel()
        fullCacheJob = null
        appUpdateCheckJob?.cancel()
        appUpdateCheckJob = null
        appUpdateDownloadJob?.cancel()
        appUpdateDownloadJob = null
        episodeReminderCheckJob?.cancel()
        episodeReminderCheckJob = null
        systemHealthJob?.cancel()
        systemHealthJob = null
        HybridDramaTranslator.setOfflinePaused(false)
        com.aurastream.app.data.CloudSubtitleRepository.setOfflinePaused(false)
        com.aurastream.app.data.CloudSubtitleRepository.cancelPendingBackups()
        AuraApiClient.setOfflineOnlyMode(false)
        AesImageDecryptor.setOfflinePaused(false)
        lastLocalSettingsEditMs = 0L
        lastLocalLibraryEditMs = 0L
        activeFirebaseUid = null
        cloudSyncRepo = null
        AuraApiClient.isLivePlaybackActive = false
        runCatching { WifiTurboController.release() }
        hasActiveOrQueuedDownloads.set(false)
        runCatching { repository.syncDownloadNotification(emptyMap()) }
        runCatching { com.aurastream.app.data.EpisodeReleaseNotifier.cancel(repository.appContext) }
        _uiState.update { it.copy(isCloudSyncActive = false) }
        runCatching { repository.saveVaultState(buildPersistedState(), commitNow = true) }
    }

    override fun onCleared() {
        super.onCleared()
        val snap = _uiState.value
        val appCtx = repository.appContext
        val hasRunnableDownloads = !isSigningOutForClear &&
            !snap.offlineOnlyMode &&
            !snap.isDownloadQueuePaused &&
            snap.activeDownloads.values.any {
                !it.paused &&
                    !pausedDownloadKeys.contains(it.key) &&
                    it.failedReason == null &&
                    it.waitingReason?.startsWith("Offline-Only", ignoreCase = true) != true
            }
        if (!isSigningOutForClear) {
            runCatching { flushPendingCloudUploadsForSignOutImpl() }
        }
        cloudSyncInitJob?.cancel()
        cloudSyncInitJob = null
        cloudSettingsJob?.cancel()
        cloudSettingsJob = null
        cloudApiKeysJob?.cancel()
        cloudApiKeysJob = null
        cloudSettingsUploadJob?.cancel()
        cloudSettingsUploadJob = null
        cloudLibraryJob?.cancel()
        cloudLibraryJob = null
        cloudLibraryUploadJob?.cancel()
        cloudLibraryUploadJob = null
        deferredCloudLibraryReplayJob?.cancel()
        deferredCloudLibraryReplayJob = null
        deferredCloudSettingsReplayJob?.cancel()
        deferredCloudSettingsReplayJob = null
        deferredCloudLibrary = null
        deferredCloudSettings = null
        localCcBackfillJob?.cancel()
        localCcBackfillJob = null
        personalBackupRefreshJob?.cancel()
        personalBackupRefreshJob = null
        personalLibraryCcSyncJob?.cancel()
        personalLibraryCcSyncJob = null
        r2PackSyncJob?.cancel()
        r2PackSyncJob = null
        com.aurastream.app.data.CloudSubtitleRepository.cancelPendingBackups()
        lastLocalSettingsEditMs = 0L
        lastLocalLibraryEditMs = 0L
        cloudSyncRepo = null
        downloadWatchdogJob?.cancel()
        downloadWatchdogJob = null
        lastWorkerProgressMs.clear()
        synchronized(localSaveLock) {
            localSaveRevision.incrementAndGet()
            localSaveJob?.cancel()
            localSaveJob = null
        }
        sleepTimerJob?.cancel()
        toastJob?.cancel()
        searchJob?.cancel()
        searchLoadMoreJob?.cancel()
        searchPostLoadMoreJob?.cancel()
        channelLoadJob?.cancel()
        channelLoadMoreJob?.cancel()
        tagLoadJob?.cancel()
        tagLoadMoreJob?.cancel()
        topicLoadJob?.cancel()
        creatorLoadJob?.cancel()
        communityRefreshJob?.cancel()
        communityLoadMoreJob?.cancel()
        rankingJob?.cancel()
        homeFeedJob?.cancel()
        homeLoadMoreJob?.cancel()
        networkObserverJob?.cancel()
        if (!isSigningOutForClear) {
            runCatching { repository.saveVaultState(buildPersistedState(), commitNow = true) }
            AuraApiClient.isLivePlaybackActive = false
            runCatching { WifiTurboController.release() }
        }
        val jobsToCancel = synchronized(downloadSchedulerLock) {
            downloadJobs.values.toList().also { downloadJobs.clear() }
        }
        jobsToCancel.forEach { it.cancel() }
        retryWakeJobs.values.forEach { it.cancel() }
        retryWakeJobs.clear()
        val handedOff = if (hasRunnableDownloads && appCtx != null) {
            BackgroundDownloadRunner.takeOver(
                context = appCtx,
                accountKey = repository.activeAccountKey,
                downloads = snap.activeDownloads,
                qualities = HashMap(pendingQualityByKey),
                playInfoCache = snap.playInfoCache,
                wifiOnlyDownload = snap.wifiOnlyDownload,
                fallbackQuality = snap.downloadQuality
            )
        } else {
            false
        }
        val missingCcEpisodes = if (!isSigningOutForClear && appCtx != null && !snap.offlineOnlyMode) {
            snap.offlineEpisodes.filter { !it.hasOfflineSubtitles }
        } else {
            emptyList()
        }
        if (missingCcEpisodes.isNotEmpty() &&
            appCtx != null &&
            !com.aurastream.app.data.OfflineMediaPipeline.isPausedByUser.value
        ) {
        val isOnline = isOnlineRequestsAllowed(snap)
        val canUseNetForCc = isOnline && (!snap.wifiOnlyDownload || repository.isOnWifi())
        val allowAiNow = canUseNetForCc && snap.aiCcEnabled && (!GeminiApiKeyPool.currentIsPublicEdition() || GeminiApiKeyPool.hasVerifiedLiveKeys())
        com.aurastream.app.data.OfflineMediaPipeline.backfillOfflineEpisodes(
            context = appCtx,
            accountKey = repository.activeAccountKey,
            offlineMediaRoot = repository.offlineMediaDir(),
            episodes = missingCcEpisodes,
            allowNetworkForCovers = isOnline,
            allowParallelCc = true,
            allowAiGeneration = allowAiNow,
            allowNetworkForCc = canUseNetForCc,
            history = snap.history
        )
        }
        if (!isSigningOutForClear) {
            if (handedOff) {
                hasActiveOrQueuedDownloads.set(true)
            } else {
                hasActiveOrQueuedDownloads.set(false)
                runCatching { repository.syncDownloadNotification(emptyMap()) }
            }
        }
        sleepTimerJob?.cancel()
        toastJob?.cancel()
        searchJob?.cancel()
        searchLoadMoreJob?.cancel()
        searchPostLoadMoreJob?.cancel()
        channelLoadJob?.cancel()
        channelLoadMoreJob?.cancel()
        tagLoadJob?.cancel()
        tagLoadMoreJob?.cancel()
        topicLoadJob?.cancel()
        creatorLoadJob?.cancel()
        communityRefreshJob?.cancel()
        communityLoadMoreJob?.cancel()
        rankingJob?.cancel()
        homeFeedJob?.cancel()
        homeLoadMoreJob?.cancel()
        appUpdateCheckJob?.cancel()
        appUpdateDownloadJob?.cancel()
        prebufferJob?.cancel()
        fullCacheJob?.cancel()
        batchOfflineCcJob?.cancel()
        nextEpisodeCcPreGenJob?.cancel()
        subtitleJobs.values.forEach { it.cancel() }
        subtitleJobs.clear()
        subtitleJobUrls.clear()
        networkObserverJob?.cancel()
        episodeReminderCheckJob?.cancel()
        systemHealthJob?.cancel()
        systemHealthJob = null
    }

    private fun buildPersistedState(): PersistedVaultState {
        val s = _uiState.value
        val pendingList = s.activeDownloads.values.map { item ->
            val cleanTitle = item.title.substringBefore(" - EP").ifBlank { item.title }
            val qName = (pendingQualityByKey[item.key] ?: s.downloadQuality).name
            val isUserPaused = item.failedReason == null &&
                (item.paused || s.isDownloadQueuePaused || pausedDownloadKeys.contains(item.key))
            PendingDownloadTask(
                videoId = item.videoId,
                epNum = item.epNum,
                title = cleanTitle,
                cover = item.cover,
                qualityName = qName,
                paused = isUserPaused,
                userPaused = isUserPaused,
                failedReason = item.failedReason,
                downloadedBytes = item.downloadedBytes,
                totalBytes = item.totalBytes
            )
        }
        return PersistedVaultState(
            likes = s.likes,
            favs = s.favs,
            watchLater = s.watchLater,
            follows = s.follows,
            history = s.history,
            searchHist = s.searchHist,
            offlineEpisodes = s.offlineEpisodes,
            themePreference = s.themePreference.name,
            accentColor = s.accentColor.name,
            muteOnStartup = s.muteOnStartup,
            swipeEp = s.swipeEp,
            stopAfterOneEp = s.stopAfterOneEp,
            loopSingleEpisode = s.loopSingleEpisode,
            preferHevc = s.preferHevc,
            autoLine = s.autoLine,
            wifiTurboMode = s.wifiTurboMode,
            strictSecurity = s.strictSecurity,
            proxyMode = s.proxyMode.name,
            customProxyUrl = s.customProxyUrl,
            downloadQuality = s.downloadQuality.name,
            streamQualityMode = s.streamQualityMode.name,
            wifiOnlyDownload = s.wifiOnlyDownload,
            autoDownloadNext = s.autoDownloadNext,
            autoDeleteWatched = s.autoDeleteWatched,
            fullEpisodePreCache = s.fullEpisodePreCache,
            nextEpisodePreload = s.nextEpisodePreload,
            autoSkipIntroSec = s.autoSkipIntroSec,
            userProfile = s.userProfile,
            customBaseLineUrl = s.baseLineUrl,
            pendingDownloads = pendingList,
            videoScaleMode = s.videoScaleMode.name,
            episodeReminders = s.episodeReminders,
            episodeReleaseNotificationsEnabled = s.episodeReleaseNotificationsEnabled,
            pictureInPictureEnabled = s.pictureInPictureEnabled,
            ccEnabled = s.ccEnabled,
            aiCcEnabled = s.aiCcEnabled,
            autoSyncR2CcPack = s.autoSyncR2CcPack,
            ccTextSize = s.ccTextSize.name,
            ccStyle = s.ccStyle.name,
            ccPosX = s.ccPosX,
            ccPosY = s.ccPosY,
            ccTextScale = VoiceSubtitleEngine.clampCcTextScale(s.ccTextScale),
            ccBgOpacity = com.aurastream.app.ui.screens.clampCcBgOpacity(s.ccBgOpacity),
            ccPosXLandscape = s.ccPosXLandscape,
            ccPosYLandscape = s.ccPosYLandscape,
            customCollections = s.customCollections.distinctBy { it.id }.take(40),
            offlineOnlyMode = s.offlineOnlyMode,
            libraryUpdatedAtMs = s.libraryUpdatedAtMs.coerceAtLeast(0L),
            settingsUpdatedAtMs = s.settingsUpdatedAtMs.coerceAtLeast(0L),
            settingsDirtyForCloud = s.settingsDirtyForCloud,
            playbackSpeed = s.playbackSpeed.takeIf { it.isFinite() }?.coerceIn(0.5f, 3.0f) ?: 1.0f,
            subtitleOffsetMsByKey = s.subtitleOffsetMsByKey.filterValues { it != 0L },
            blContentMode = s.blContentMode.name,
            hiddenTags = s.hiddenTags.take(FeedContentFilter.MAX_HIDDEN_TAGS).toSet(),
            dismissedVideoIds = s.dismissedVideoIds.take(FeedContentFilter.MAX_DISMISSED_VIDEO_IDS).toSet(),
            dislikedTagWeights = s.dislikedTagWeights.entries
                .take(FeedContentFilter.MAX_DISLIKED_TAGS)
                .associate { it.key to it.value },
            needsAdditiveCloudMerge = s.needsAdditiveCloudMerge
        )
    }

    internal fun saveLocalOnly() {
        val autoLineNow = _uiState.value.autoLine
        api.autoLineFailover = autoLineNow
        synchronized(localSaveLock) {
            val rev = localSaveRevision.incrementAndGet()
            localSaveJob?.cancel()
            val job = viewModelScope.launch(context = Dispatchers.IO, start = CoroutineStart.LAZY) {
                delay(80)
                localPersistMutex.withLock {
                    if (rev != localSaveRevision.get()) return@withLock
                    currentCoroutineContext().ensureActive()
                    val persisted = buildPersistedState()
                    if (rev != localSaveRevision.get()) return@withLock
                    runCatching { repository.saveVaultState(persisted) }
                }
            }
            localSaveJob = job
            job.start()
        }
    }

    private fun flushLocalSaveImmediately() {
        val autoLineNow = _uiState.value.autoLine
        api.autoLineFailover = autoLineNow
        synchronized(localSaveLock) {
            val rev = localSaveRevision.incrementAndGet()
            localSaveJob?.cancel()
            val job = viewModelScope.launch(context = Dispatchers.IO, start = CoroutineStart.LAZY) {
                localPersistMutex.withLock {
                    if (rev != localSaveRevision.get()) return@withLock
                    val persisted = buildPersistedState()
                    if (rev != localSaveRevision.get()) return@withLock
                    runCatching { repository.saveVaultState(persisted, commitNow = true) }
                }
            }
            localSaveJob = job
            job.start()
        }
    }

    internal fun persistVault() {
        saveLocalOnly()
    }

    internal fun markOnboardingSeenLocally(appCtx: Context) = markOnboardingSeenLocallyImpl(appCtx)

    fun openApiKeyOnboarding() {
        _uiState.update { it.copy(showApiKeyOnboardingSheet = true, lastApiKeyVerifyError = null) }
    }

    fun clearApiKeyVerifyError() {
        _uiState.update { if (it.lastApiKeyVerifyError != null) it.copy(lastApiKeyVerifyError = null) else it }
    }

    fun dismissApiKeyOnboarding() {
        val snap = GeminiApiKeyPool.stateFlow.value
        if (snap.isPublicEdition && !snap.hasMandatoryLiveKeyForPublic) {
            _uiState.update {
                it.copy(
                    showApiKeyOnboardingSheet = true,
                    lastApiKeyVerifyError = "A live verified Gemini or Groq API key is mandatory on AuraStream Public."
                )
            }
            return
        }
        repository.appContext?.let { markOnboardingSeenLocally(it) }
        _uiState.update { it.copy(showApiKeyOnboardingSheet = false, lastApiKeyVerifyError = null) }
        scheduleCloudSettingsSync()
    }

    internal fun enforcePublicMandatoryApiKeyGateIfNeeded(reason: String? = null) {
        if (_uiState.value.offlineOnlyMode) return
        val snap = GeminiApiKeyPool.stateFlow.value
        if (snap.isPublicEdition && !snap.hasMandatoryLiveKeyForPublic) {
            _uiState.update {
                it.copy(
                    showApiKeyOnboardingSheet = true,
                    lastApiKeyVerifyError = reason ?: it.lastApiKeyVerifyError
                        ?: "A live verified Gemini or Groq API key is required on AuraStream Public."
                )
            }
        }
    }

    internal fun buildCloudSettingsSnapshot(uid: String): CloudUserSettings = buildCloudSettingsSnapshotImpl(uid)

    fun attachFirebaseUidIfNeeded(uid: String) = attachFirebaseUidIfNeededImpl(uid)

    internal fun scheduleCloudSettingsSync() = scheduleCloudSettingsSyncImpl()

    internal fun applyCloudUserSettings(appCtx: Context, cloud: CloudUserSettings) =
        applyCloudUserSettingsImpl(appCtx, cloud)

    internal fun startCloudSyncIfAuthenticated(appCtx: Context, uid: String) =
        startCloudSyncIfAuthenticatedImpl(appCtx, uid)

    internal fun syncAllLocalKeysToCloudIfSignedIn() = syncAllLocalKeysToCloudIfSignedInImpl()

    internal fun indexVideos(videos: List<VideoCard>) {
        if (videos.isEmpty()) return
        _uiState.update { state ->
            var changed = false
            val merged = LinkedHashMap<Int, VideoCard>(state.knownVideos.size + videos.size)
            merged.putAll(state.knownVideos)
            videos.forEach { card ->
                val existing = merged[card.id]
                if (existing != card) {
                    val resolvedCard = AuraViewModelHelpers.mergeVideoCardForIndex(existing, card)
                    if (existing != resolvedCard) {
                        merged.remove(card.id)
                        merged[card.id] = resolvedCard
                        changed = true
                    }
                }
            }
            if (!changed) return@update state
            val maxKnown = 300
            if (merged.size > maxKnown) {
                val pinned = HashSet<Int>(
                    state.favs.size +
                        state.watchLater.size +
                        state.history.size +
                        state.offlineEpisodes.size +
                        state.episodeReminders.size +
                        state.customCollections.sumOf { it.videoIds.size } +
                        32
                )
                pinned.addAll(state.favs)
                pinned.addAll(state.watchLater)
                state.history.forEach { pinned.add(it.id) }
                state.offlineEpisodes.forEach { pinned.add(it.videoId) }
                state.episodeReminders.forEach { pinned.add(it.videoId) }
                state.homeCatalog.forEach { pinned.add(it.id) }
                state.customCollections.forEach { col -> col.videoIds.forEach { pinned.add(it) } }
                val iter = merged.entries.iterator()
                while (merged.size > maxKnown && iter.hasNext()) {
                    val entry = iter.next()
                    if (!pinned.contains(entry.key)) {
                        iter.remove()
                    }
                }
            }
            state.copy(knownVideos = merged)
        }
        val currentReminders = _uiState.value.episodeReminders
        if (currentReminders.isNotEmpty()) {
            val remindedIds = currentReminders.map { it.videoId }.toSet()
            val matching = videos.filter { it.id in remindedIds }.map { card ->
                ReminderMetaUpdate(
                    videoId = card.id,
                    title = card.title,
                    cover = card.cover,
                    episodeCount = maxOf(card.episodeCount, card.totalEpisodes, 1),
                    isFinished = card.isFinished
                )
            }
            if (matching.isNotEmpty()) {
                reconcileRemindersWithUpdates(matching, notifyIfNew = true)
            }
        }
    }

    fun showToast(message: String) {
        toastJob?.cancel()
        _uiState.update { it.copy(toastMessage = message) }
        toastJob = viewModelScope.launch {
            delay(2600)
            _uiState.update { it.copy(toastMessage = null) }
        }
    }

    fun selectTab(tab: PrimaryTab) {
        _uiState.update {
            it.copy(
                activeTab = tab,
                subScreenStack = emptyList()
            )
        }
    }

    fun pushSubScreen(screen: SubScreen) {
        _uiState.update {
            it.copy(subScreenStack = it.subScreenStack + screen)
        }
        when (screen) {
            is SubScreen.Channel -> {
                val cur = _uiState.value
                val targetSort = cur.channelSortByCate[screen.cate] ?: "hot"
                if (cur.channelVideos[screen.cate].isNullOrEmpty()) {
                    loadChannelVideos(screen.cate, sort = targetSort)
                }
                com.aurastream.app.data.AuraAdsManager.onBrowseActionTriggered()
            }
            is SubScreen.TopicDetail -> {
                loadTopicVideos(screen.topic.slug)
                com.aurastream.app.data.AuraAdsManager.onBrowseActionTriggered()
            }
            is SubScreen.TagDetail -> {
                loadTagVideos(
                    slug = screen.tag.slug,
                    tagName = screen.tag.name,
                    tagId = screen.tag.id,
                    rawTagName = screen.tag.rawName
                )
                com.aurastream.app.data.AuraAdsManager.onBrowseActionTriggered()
            }
            is SubScreen.Rankings -> {
                setRankingType(screen.initialType)
                com.aurastream.app.data.AuraAdsManager.onBrowseActionTriggered()
            }
            is SubScreen.CreatorProfile -> {
                loadCreatorContent(screen.author)
                com.aurastream.app.data.AuraAdsManager.onBrowseActionTriggered()
            }
            is SubScreen.Topics, is SubScreen.Tags, is SubScreen.CommunityPosts, is SubScreen.PostDetail -> {
                com.aurastream.app.data.AuraAdsManager.onBrowseActionTriggered()
            }
            else -> Unit
        }
    }

    fun popSubScreen(): Boolean {
        val current = _uiState.value.subScreenStack
        if (current.isEmpty()) return false
        _uiState.update {
            it.copy(subScreenStack = current.dropLast(1))
        }
        return true
    }

    fun openDramaInFeed(card: VideoCard, listContext: List<VideoCard> = listOf(card), epNum: Int = 1) {
        val safeEp = epNum.coerceAtLeast(1)
        indexVideos(listContext + card)
        val snapshot = _uiState.value
        val enrichedCard = snapshot.knownVideos[card.id] ?: card
        val offlineEpsForDrama = snapshot.offlineEpisodes.filter { it.videoId == enrichedCard.id }
        val playableOfflineEps = playableOfflineEpisodesForVideo(enrichedCard.id)
        if (!isOnlineRequestsAllowed(snapshot) && listContext.size <= 1 && playableOfflineEps.isNotEmpty()) {
            openOfflineFolderFeed(enrichedCard, offlineEpsForDrama, safeEp)
            return
        }
        val hasVerifiedOffline = snapshot.verifiedOfflineKeys.contains(enrichedCard.id to safeEp)
        val baseContext = listContext
            .map { item ->
                if (item.id == enrichedCard.id) enrichedCard else (snapshot.knownVideos[item.id] ?: item)
            }
            .distinctBy { it.id }
        val feedItems = if (baseContext.any { it.id == enrichedCard.id }) {
            baseContext
        } else {
            listOf(enrichedCard) + baseContext
        }
        val resolvedInitialIndex = feedItems.indexOfFirst { it.id == enrichedCard.id }.coerceAtLeast(0)
        _uiState.update { state ->
            state.copy(
                activeEpisodeByVideo = state.activeEpisodeByVideo + (enrichedCard.id to safeEp),
                subScreenStack = state.subScreenStack + SubScreen.ContextFeed(
                    title = enrichedCard.title,
                    items = feedItems,
                    initialIndex = resolvedInitialIndex,
                    initialEpisode = safeEp
                )
            )
        }
        if (!hasVerifiedOffline && isOnlineRequestsAllowed(snapshot)) {
            ensureVideoDetailLoaded(enrichedCard.id, safeEp)
        }
        if (!hasVerifiedOffline && !snapshot.offlineOnlyMode) {
            com.aurastream.app.data.AuraAdsManager.onVideoWatchRequested()
        }
    }

    /**
     * Opens a downloaded drama inside the vertical player strictly scoped to that series'
     * verified offline episodes (Ep N -> Ep N+1 on vertical scroll, never mixing unrelated or
     * non-downloaded dramas into the swipe queue).
     */
    fun openOfflineFolderFeed(video: VideoCard, episodes: List<OfflineEpisode>, startEpNum: Int) {
        indexVideos(listOf(video))
        val validEps = episodes
            .filter { ep ->
                ep.videoId == video.id &&
                    AuraRepository.isOfflineMediaPlayable(ep.videoUrl)
            }
            .distinctBy { it.epNum }
            .sortedBy { it.epNum }

        if (validEps.isEmpty()) {
            showToast("Downloaded files could not be verified on device. Please re-download.")
            return
        }

        val epNumbers = validEps.map { it.epNum }
        val startIndex = epNumbers.indexOf(startEpNum)
            .takeIf { it >= 0 }
            ?: epNumbers.indexOfFirst { it >= startEpNum }.takeIf { it >= 0 }
            ?: 0
        val resolvedStartEp = epNumbers[startIndex]
        val feedItems = List(validEps.size) { video }
        val verifiedKeys = validEps.map { it.videoId to it.epNum }.toSet()

        _uiState.update { state ->
            state.copy(
                activeEpisodeByVideo = state.activeEpisodeByVideo + (video.id to resolvedStartEp),
                verifiedOfflineKeys = state.verifiedOfflineKeys + verifiedKeys,
                subScreenStack = state.subScreenStack + SubScreen.ContextFeed(
                    title = video.title,
                    items = feedItems,
                    initialIndex = startIndex,
                    initialEpisode = resolvedStartEp,
                    fixedEpisodeNumbers = epNumbers,
                    offlineOnly = true
                )
            )
        }
    }

    fun setCurrentHomeIndex(index: Int) {
        val safe = index.coerceAtLeast(0)
        if (_uiState.value.currentHomeIndex != safe) {
            _uiState.update { it.copy(currentHomeIndex = safe) }
        }
    }

    fun setHomeFilter(filter: HomeFeedFilter) {
        if (_uiState.value.homeFilter == filter && _uiState.value.homeCatalog.isNotEmpty()) return
        _uiState.update { it.copy(homeFilter = filter, currentHomeIndex = 0) }
        com.aurastream.app.data.AuraAdsManager.onBrowseActionTriggered()
        refreshHomeFeed(randomized = (filter == HomeFeedFilter.RECOMMEND), userInitiatedRefresh = true)
    }

    private suspend fun fetchHomePageItems(
        filter: HomeFeedFilter,
        page: Int,
        forceRefresh: Boolean = false
    ): List<VideoCard> {
        return when (filter) {
            HomeFeedFilter.RECOMMEND -> api.fetchFeedList(page = page, size = 20, forceRefresh = forceRefresh)
            HomeFeedFilter.ORIGINAL -> api.fetchFeedList(page = page, size = 20, isOriginal = 1, forceRefresh = forceRefresh)
            HomeFeedFilter.HOT -> api.fetchFeedList(page = page, size = 20, sort = "hot_window", forceRefresh = forceRefresh)
        }
    }

    internal fun currentFeedPrefs(state: AuraUiState = _uiState.value): FeedContentPreferences =
        FeedContentPreferences(
            blContentMode = state.blContentMode,
            hiddenTags = state.hiddenTags,
            dismissedVideoIds = state.dismissedVideoIds,
            dislikedTagWeights = state.dislikedTagWeights
        )

    internal fun applyFeedPrefsToInMemoryCatalog(prefs: FeedContentPreferences) {
        _uiState.update { state ->
            val filteredHome = FeedContentFilter.applyToVideos(state.homeCatalog, prefs)
            val filteredShort = FeedContentFilter.applyToVideos(state.shortDramas, prefs)
            val filteredAnime = FeedContentFilter.applyToVideos(state.animeDramas, prefs)
            val filteredChannels = state.channelVideos.mapValues { (_, list) ->
                FeedContentFilter.applyToVideos(list, prefs)
            }
            val filteredTopics = state.topicVideos.mapValues { (_, list) ->
                FeedContentFilter.applyToVideos(list, prefs)
            }
            val filteredTags = state.tagVideos.mapValues { (slugKey, list) ->
                val tagCanon = FeedContentFilter.canonicalTagKey(slugKey)
                val allowBlForTag = FeedContentFilter.isBlTag(slugKey)
                FeedContentFilter.applyToVideos(
                    videos = list,
                    prefs = prefs,
                    ignoredHiddenTags = if (tagCanon.isNotEmpty()) setOf(tagCanon) else emptySet(),
                    allowBl = allowBlForTag
                )
            }
            val filteredCreator = state.creatorVideos.mapValues { (_, list) ->
                FeedContentFilter.applyToVideos(list, prefs)
            }
            val filteredRelated = state.relatedByVideo.mapValues { (_, list) ->
                FeedContentFilter.applyToVideos(list, prefs)
            }
            val filteredSearch = if (state.searchQuery.isNotBlank() && state.searchResults.isNotEmpty()) {
                FeedContentFilter.applyToSearchResults(state.searchResults, state.searchQuery, prefs)
            } else {
                state.searchResults
            }
            val filteredStack = state.subScreenStack.mapNotNull { screen ->
                if (screen is SubScreen.ContextFeed && !screen.offlineOnly) {
                    filterContextFeedPreservingEpisodes(screen, prefs)
                } else {
                    screen
                }
            }
            val filteredRankings = FeedContentFilter.applyToRankings(state.rankingItems, prefs)
            val filteredCommunity = FeedContentFilter.applyToPosts(state.communityPosts, prefs, state.knownVideos)
            val filteredCreatorPosts = state.creatorPosts.mapValues { (_, list) ->
                FeedContentFilter.applyToPosts(list, prefs, state.knownVideos)
            }
            val filteredSearchPosts = if (state.searchQuery.isNotBlank() && state.searchPostResults.isNotEmpty()) {
                FeedContentFilter.applyToPosts(state.searchPostResults, prefs, state.knownVideos, query = state.searchQuery)
            } else {
                state.searchPostResults
            }
            val filteredKeywords = FeedContentFilter.applyToTagGroups(state.tagGroups, prefs)
                .flatMap { it.tags }
                .map { it.name.trim() }
                .filter { it.isNotEmpty() }
                .distinctBy { it.lowercase(Locale.ROOT) }
                .take(12)
            val safeHomeIdx = if (filteredHome.isEmpty()) 0 else state.currentHomeIndex.coerceIn(0, filteredHome.lastIndex)
            state.copy(
                homeCatalog = filteredHome,
                currentHomeIndex = safeHomeIdx,
                shortDramas = filteredShort,
                animeDramas = filteredAnime,
                channelVideos = filteredChannels,
                tagVideos = filteredTags,
                topicVideos = filteredTopics,
                creatorVideos = filteredCreator,
                creatorPosts = filteredCreatorPosts,
                relatedByVideo = filteredRelated,
                searchResults = filteredSearch,
                searchPostResults = filteredSearchPosts,
                communityPosts = filteredCommunity,
                subScreenStack = filteredStack,
                rankingItems = filteredRankings,
                searchKeywords = if (state.tagGroups.isNotEmpty()) filteredKeywords else state.searchKeywords
            )
        }
    }

    private fun clearBrowseCachesForFilterRelaxation() {
        _uiState.update { state ->
            state.copy(
                channelVideos = emptyMap(),
                channelPageByCate = emptyMap(),
                channelHasMoreByCate = emptyMap(),
                tagVideos = emptyMap(),
                tagPageBySlug = emptyMap(),
                tagHasMoreBySlug = emptyMap(),
                topicVideos = emptyMap(),
                relatedByVideo = emptyMap()
            )
        }
    }

    fun setBlContentMode(mode: BlContentMode) {
        val prev = _uiState.value.blContentMode
        if (prev == mode) return
        _uiState.update { it.copy(blContentMode = mode) }
        val prefs = currentFeedPrefs()
        val becameLessRestrictive = mode.ordinal < prev.ordinal
        if (becameLessRestrictive) {
            clearBrowseCachesForFilterRelaxation()
        }
        applyFeedPrefsToInMemoryCatalog(prefs)
        persistVault()
        scheduleCloudSettingsSync()
        val homeTooSmall = _uiState.value.homeCatalog.size < 6
        if (isOnlineRequestsAllowed() && (becameLessRestrictive || homeTooSmall)) {
            refreshHomeFeed(randomized = false, userInitiatedRefresh = false)
            refreshDiscoveryCatalog()
        }
        val msg = when (mode) {
            BlContentMode.HIDE -> "Boys' Love hidden from feeds & categories"
            BlContentMode.SHOW_LESS -> "Boys' Love set to Show Less"
            BlContentMode.OFF -> "Showing all genres in feeds"
        }
        showToast(msg)
    }

    fun toggleHiddenTag(tag: String) {
        val canonical = FeedContentFilter.canonicalTagKey(tag)
        if (canonical.isEmpty()) return
        if (canonical == "男同") {
            val nextMode = if (_uiState.value.blContentMode == BlContentMode.HIDE) BlContentMode.OFF else BlContentMode.HIDE
            setBlContentMode(nextMode)
            return
        }
        val currentlyHidden = _uiState.value.hiddenTags.contains(canonical)
        if (!currentlyHidden && _uiState.value.hiddenTags.size >= FeedContentFilter.MAX_HIDDEN_TAGS) {
            showToast("Up to ${FeedContentFilter.MAX_HIDDEN_TAGS} muted tags supported · Unmute one first")
            return
        }
        var added = false
        _uiState.update { state ->
            val exists = state.hiddenTags.contains(canonical)
            val next = if (exists) {
                added = false
                state.hiddenTags - canonical
            } else {
                added = true
                state.hiddenTags + canonical
            }
            state.copy(hiddenTags = next)
        }
        val prefs = currentFeedPrefs()
        if (!added) {
            clearBrowseCachesForFilterRelaxation()
        }
        applyFeedPrefsToInMemoryCatalog(prefs)
        persistVault()
        scheduleCloudSettingsSync()
        if (isOnlineRequestsAllowed() && (!added || _uiState.value.homeCatalog.size < 6)) {
            refreshHomeFeed(randomized = false, userInitiatedRefresh = false)
            refreshDiscoveryCatalog()
        }
        val label = FeedContentFilter.displayLabelForCanonicalTag(canonical)
        showToast(if (added) "Muted #$label in feeds" else "Restored #$label in feeds")
    }

    fun markVideoNotInterested(video: VideoCard) {
        if (video.id <= 0) return
        _uiState.update { state ->
            val nextDismissed = (listOf(video.id) + state.dismissedVideoIds.filterNot { it == video.id })
                .take(FeedContentFilter.MAX_DISMISSED_VIDEO_IDS)
                .toSet()
            val nextDisliked = FeedContentFilter.recordNotInterestedTagWeights(state.dislikedTagWeights, video)
            val nextStack = state.subScreenStack.mapNotNull { screen ->
                if (screen is SubScreen.ContextFeed && !screen.offlineOnly) {
                    filterContextFeedPreservingEpisodes(screen, currentFeedPrefs(state), excludeVideoId = video.id)
                } else {
                    screen
                }
            }
            state.copy(
                dismissedVideoIds = nextDismissed,
                dislikedTagWeights = nextDisliked,
                subScreenStack = nextStack
            )
        }
        applyFeedPrefsToInMemoryCatalog(currentFeedPrefs())
        persistVault()
        scheduleCloudSettingsSync()
        if (_uiState.value.homeCatalog.size < 5 && isOnlineRequestsAllowed()) {
            loadMoreHomeFeed()
        }
        showToast("Hidden · We will show less like this")
    }

    fun clearDismissedVideos() {
        if (_uiState.value.dismissedVideoIds.isEmpty() && _uiState.value.dislikedTagWeights.isEmpty()) {
            showToast("No hidden videos to restore")
            return
        }
        _uiState.update {
            it.copy(
                dismissedVideoIds = emptySet(),
                dislikedTagWeights = emptyMap()
            )
        }
        clearBrowseCachesForFilterRelaxation()
        applyFeedPrefsToInMemoryCatalog(currentFeedPrefs())
        persistVault()
        scheduleCloudSettingsSync()
        if (isOnlineRequestsAllowed()) {
            refreshHomeFeed(randomized = false, userInitiatedRefresh = false)
            refreshDiscoveryCatalog()
        }
        showToast("Restored hidden videos & taste signals")
    }

    fun resetFeedPreferences() {
        _uiState.update {
            it.copy(
                blContentMode = BlContentMode.OFF,
                hiddenTags = emptySet(),
                dismissedVideoIds = emptySet(),
                dislikedTagWeights = emptyMap()
            )
        }
        clearBrowseCachesForFilterRelaxation()
        applyFeedPrefsToInMemoryCatalog(currentFeedPrefs())
        persistVault()
        scheduleCloudSettingsSync()
        if (isOnlineRequestsAllowed()) {
            refreshHomeFeed(randomized = false, userInitiatedRefresh = false)
            refreshDiscoveryCatalog()
        }
        showToast("Feed preferences reset to Show All")
    }

    private fun mixHomeDiscoveryOrder(
        candidates: List<VideoCard>,
        snap: AuraUiState,
        filter: HomeFeedFilter,
        shufflePool: Boolean
    ): List<VideoCard> {
        val prefs = currentFeedPrefs(snap)
        val filtered = FeedContentFilter.applyToVideos(candidates.distinctBy { it.id }, prefs)
        if (filtered.isEmpty()) return emptyList()
        val unique = filtered
        val remindedIds = snap.episodeReminders.map { it.videoId }.toSet()
        val hasPersonalHistory = snap.favs.isNotEmpty() ||
            snap.likes.isNotEmpty() ||
            snap.history.isNotEmpty() ||
            snap.watchLater.isNotEmpty() ||
            remindedIds.isNotEmpty() ||
            snap.dislikedTagWeights.isNotEmpty() ||
            snap.blContentMode == BlContentMode.SHOW_LESS
        val ranked = if (filter == HomeFeedFilter.RECOMMEND && hasPersonalHistory) {
            LocalTasteRanker.rankForYou(
                catalog = unique,
                favIds = snap.favs,
                likeIds = snap.likes,
                history = snap.history,
                knownVideos = snap.knownVideos,
                watchLaterIds = snap.watchLater,
                remindedVideoIds = remindedIds,
                dislikedTagWeights = snap.dislikedTagWeights,
                blContentMode = snap.blContentMode,
                hiddenTags = snap.hiddenTags
            )
        } else {
            unique
        }
        val (demotedBl, nonDemoted) = if (prefs.blContentMode == BlContentMode.SHOW_LESS) {
            ranked.partition { FeedContentFilter.isDemoted(it, prefs) }
        } else {
            emptyList<VideoCard>() to ranked
        }
        val recentIds = synchronized(recentlyShownHomeIdsLock) { recentlyShownHomeIds.toSet() }
        val (alreadyFeatured, freshPool) = nonDemoted.partition { recentIds.contains(it.id) }
        val combinedPool = if (freshPool.size >= 4) freshPool + alreadyFeatured else nonDemoted
        if (!shufflePool || combinedPool.size <= 2) {
            return (combinedPool + demotedBl).distinctBy { it.id }
        }
        // Keep personalized or freshly rotated items varied every session & pull-to-refresh
        val topSlice = combinedPool.take(14).toMutableList()
        val restSlice = combinedPool.drop(14).toMutableList()
        if (filter == HomeFeedFilter.RECOMMEND && hasPersonalHistory) {
            // Keep #1 personal pick at index 0 half the time, otherwise randomize across top tier so Feed feels alive
            val anchor = if (topSlice.size > 4 && sessionRng.nextBoolean()) topSlice.removeAt(0) else null
            topSlice.shuffle(sessionRng)
            if (anchor != null) topSlice.add(0, anchor)
        } else {
            topSlice.shuffle(sessionRng)
        }
        restSlice.shuffle(sessionRng)
        return (topSlice + restSlice + demotedBl).distinctBy { it.id }
    }

    fun refreshHomeFeed(randomized: Boolean = true, userInitiatedRefresh: Boolean = false) {
        if (_uiState.value.offlineOnlyMode) {
            _uiState.update { it.copy(isLoadingFeed = false, isRefreshingHome = false, isLoadingMoreFeed = false) }
            if (userInitiatedRefresh) {
                showToast("Offline-Only Mode is active · Turn it off to refresh feed")
            }
            return
        }
        homeLoadMoreJob?.cancel()
        homeFeedJob?.cancel()
        val filter = _uiState.value.homeFilter
        val previousLeadId = _uiState.value.homeCatalog.firstOrNull()?.id
        homeConsecutiveEmptyPages = 0
        if (userInitiatedRefresh) {
            AesImageDecryptor.clearFailedUrls()
        }
        val job = viewModelScope.launch(start = CoroutineStart.LAZY) {
            val isPullRefresh = userInitiatedRefresh && _uiState.value.homeCatalog.isNotEmpty()
            _uiState.update {
                it.copy(
                    isLoadingFeed = !isPullRefresh,
                    isRefreshingHome = isPullRefresh,
                    isLoadingMoreFeed = false,
                    homePage = 1,
                    hasMoreHome = true,
                    feedError = null,
                    homeLoadMoreError = null,
                    currentHomeIndex = if (userInitiatedRefresh) 0 else it.currentHomeIndex
                )
            }
            try {
                val isColdStart = !isPullRefresh && _uiState.value.homeCatalog.isEmpty()
                val primaryTimeoutMs = if (isColdStart) 16_000L else 28_000L
                var rawItems = withTimeoutOrNull(primaryTimeoutMs) {
                    var fetched = fetchHomePageItems(filter, page = 1, forceRefresh = userInitiatedRefresh)
                    if (fetched.isEmpty() && repository.isNetworkAvailable()) {
                        if (api.lastNetworkError != null) {
                            delay(450)
                        }
                        fetched = fetchHomePageItems(filter, page = 1, forceRefresh = true)
                    }
                    if (fetched.isEmpty() && repository.isNetworkAvailable()) {
                        fetched = fetchFallbackHomeDiscovery(filter, emptySet())
                    }
                    fetched
                }.orEmpty()
                if (rawItems.isEmpty()) {
                    val existingFallback = _uiState.value
                    rawItems = (existingFallback.shortDramas + existingFallback.animeDramas + existingFallback.knownVideos.values)
                        .distinctBy { it.id }
                }
                if (_uiState.value.homeFilter != filter) return@launch

                val candidatePool = ArrayList<VideoCard>(maxOf(rawItems.size * 2, 16))
                candidatePool.addAll(rawItems)

                // On cold start, render Page 1 immediately without waiting 3s for extra blend pages;
                // only blend synchronously on explicit pull-to-refresh.
                val shouldBlendInBackground = isColdStart && !isPullRefresh && randomized && rawItems.isNotEmpty() && repository.isNetworkAvailable()
                if (randomized && !shouldBlendInBackground && rawItems.isNotEmpty() && repository.isNetworkAvailable()) {
                    val previousError = api.lastNetworkError
                    val pageChoices = (2..6).filter { it != lastRandomDiscoveryPage }
                    val randomPage = pageChoices.randomOrNull(sessionRng) ?: 2
                    lastRandomDiscoveryPage = randomPage
                    withTimeoutOrNull(3_500L) {
                        coroutineScope {
                            val extraDeferred = async {
                                runSuspendCatching {
                                    fetchHomePageItems(filter, page = randomPage, forceRefresh = userInitiatedRefresh)
                                }.getOrDefault(emptyList())
                            }
                            val bonusDeferred = async {
                                if (filter == HomeFeedFilter.RECOMMEND && rawItems.size >= 10) {
                                    val altCate = if (sessionRng.nextBoolean()) "ai-duanju" else "ai-manju"
                                    val altPage = sessionRng.nextInt(1, 4)
                                    runSuspendCatching {
                                        api.fetchCategory(altCate, sort = if (sessionRng.nextBoolean()) "hot" else "latest", page = altPage)
                                    }.getOrDefault(emptyList())
                                } else {
                                    emptyList()
                                }
                            }
                            val extraItems = extraDeferred.await()
                            val bonusItems = bonusDeferred.await()
                            val activePrefs = currentFeedPrefs()
                            if (extraItems.isNotEmpty()) candidatePool.addAll(extraItems)
                            // Never let the random Short/Anime Latest blend inject BL items when BL is Hidden or Show Less
                            val filteredBonus = if (activePrefs.blContentMode != BlContentMode.OFF) {
                                bonusItems.filterNot { FeedContentFilter.isBlContent(it) }
                            } else {
                                bonusItems
                            }
                            if (filteredBonus.isNotEmpty()) candidatePool.addAll(filteredBonus)
                        }
                    }
                    if (candidatePool.isNotEmpty() && previousError == null) {
                        api.clearLastNetworkError()
                    }
                }

                indexVideos(candidatePool)
                val items = withContext(Dispatchers.Default) {
                    val snap = _uiState.value
                    val mixed = mixHomeDiscoveryOrder(
                        candidates = candidatePool,
                        snap = snap,
                        filter = filter,
                        shufflePool = randomized
                    )
                    val dedupedItems = dedupeHomeFeedSeries(mixed)
                    if (randomized && previousLeadId != null && dedupedItems.size > 1 && dedupedItems.first().id == previousLeadId) {
                        val swapIdx = dedupedItems.indexOfFirst { it.id != previousLeadId }
                        if (swapIdx > 0) {
                            val mutable = dedupedItems.toMutableList()
                            val picked = mutable.removeAt(swapIdx)
                            mutable.add(0, picked)
                            mutable
                        } else {
                            dedupedItems
                        }
                    } else {
                        dedupedItems
                    }
                }
                val snap = _uiState.value
                if (items.isNotEmpty()) {
                    synchronized(recentlyShownHomeIdsLock) {
                        if (recentlyShownHomeIds.size > 120) {
                            val keepRecent = recentlyShownHomeIds.toList().takeLast(40)
                            recentlyShownHomeIds.clear()
                            recentlyShownHomeIds.addAll(keepRecent)
                        }
                        items.take(8).forEach { recentlyShownHomeIds.add(it.id) }
                    }
                }
                _uiState.update {
                    val keepExistingOnFailedPull = isPullRefresh && items.isEmpty() && it.homeCatalog.isNotEmpty()
                    it.copy(
                        homeCatalog = if (keepExistingOnFailedPull) it.homeCatalog else items,
                        homePage = 1,
                        hasMoreHome = if (keepExistingOnFailedPull) it.hasMoreHome else rawItems.isNotEmpty() || items.size >= 10,
                        homeRefreshNonce = if (userInitiatedRefresh) it.homeRefreshNonce + 1 else it.homeRefreshNonce,
                        isLoadingMoreFeed = false,
                        isRefreshingHome = false,
                        baseLineUrl = api.currentBase,
                        isLoadingFeed = false,
                        feedError = if (items.isEmpty() && !keepExistingOnFailedPull) {
                            if (snap.offlineEpisodes.isNotEmpty()) {
                                "Offline mode or catalog unavailable · ${snap.offlineEpisodes.size} downloaded episodes ready in Download Folder."
                            } else {
                                com.aurastream.app.data.AuraSecurityGuard.maskSecretDomains(
                                    api.lastNetworkError
                                        ?: "No live series returned from ${com.aurastream.app.data.AuraSecurityGuard.publicSafeNodeName(api.currentBase)}. Check your network or switch streaming node in Settings."
                                )
                            }
                        } else null
                    )
                }
                if (isPullRefresh && items.isEmpty()) {
                    showToast("Unable to refresh right now. Keeping current feed.")
                } else if (isPullRefresh) {
                    showToast("Loaded fresh dramas")
                }
                items.firstOrNull()?.let { first ->
                    ensureVideoDetailLoaded(first.id, getActiveEpisode(first.id))
                }
                AesImageDecryptor.prefetchCovers(
                    urls = items.take(8).map { it.cover },
                    requestedMaxDimPx = 480,
                    refererBase = api.currentBase
                )
                if (shouldBlendInBackground) {
                    viewModelScope.launch {
                        val pageChoices = (2..6).filter { it != lastRandomDiscoveryPage }
                        val randomPage = pageChoices.randomOrNull(sessionRng) ?: 2
                        lastRandomDiscoveryPage = randomPage
                        val extraItems = runSuspendCatching {
                            withTimeoutOrNull(4_000L) {
                                fetchHomePageItems(filter, page = randomPage, forceRefresh = false)
                            }.orEmpty()
                        }.getOrDefault(emptyList())
                        if (extraItems.isNotEmpty() && _uiState.value.homeFilter == filter) {
                            indexVideos(extraItems)
                            _uiState.update { cur ->
                                if (cur.homeFilter != filter) return@update cur
                                val filteredExtra = FeedContentFilter.applyToVideos(extraItems, currentFeedPrefs(cur))
                                val additions = dedupeHomeFeedSeries(filteredExtra, existing = cur.homeCatalog)
                                if (additions.isEmpty()) cur
                                else cur.copy(homeCatalog = (cur.homeCatalog + additions).distinctBy { it.id })
                            }
                        }
                    }
                }
            } catch (ce: CancellationException) {
                throw ce
            } catch (_: Throwable) {
                _uiState.update { state ->
                    if (isPullRefresh && state.homeCatalog.isNotEmpty()) {
                        state.copy(isLoadingFeed = false, isRefreshingHome = false, isLoadingMoreFeed = false)
                    } else {
                        state.copy(
                            isLoadingFeed = false,
                            isRefreshingHome = false,
                            isLoadingMoreFeed = false,
                            feedError = if (state.homeCatalog.isEmpty()) {
                                com.aurastream.app.data.AuraSecurityGuard.maskSecretDomains(
                                    api.lastNetworkError ?: "Unable to load feed right now. Pull down or tap Retry."
                                )
                            } else state.feedError
                        )
                    }
                }
            } finally {
                val selfJob = coroutineContext[Job]
                if (homeFeedJob === selfJob) {
                    _uiState.update {
                        it.copy(isLoadingFeed = false, isRefreshingHome = false, isLoadingMoreFeed = false)
                    }
                }
            }
        }
        homeFeedJob = job
        job.start()
    }

    private suspend fun fetchFallbackHomeDiscovery(filter: HomeFeedFilter, existingIds: Set<Int>): List<VideoCard> {
        val pageNum = (homeFallbackCursor / 4) + 1
        val probes = if (filter == HomeFeedFilter.ORIGINAL) {
            listOf(
                suspend { api.fetchFeedList(page = pageNum, size = 20, isOriginal = 1) },
                suspend { api.fetchFeedList(page = pageNum + 1, size = 20, isOriginal = 1) }
            )
        } else {
            listOf(
                suspend { api.fetchFeedList(page = pageNum, size = 20, sort = "hot_window") },
                suspend { api.fetchCategory("ai-duanju", "latest", page = pageNum) },
                suspend { api.fetchCategory("ai-manju", "latest", page = pageNum) },
                suspend { api.fetchFeedList(page = pageNum, size = 20, isOriginal = 1) }
            )
        }
        repeat(2) {
            val probe = probes[homeFallbackCursor % probes.size]
            homeFallbackCursor++
            val batch = runSuspendCatching { probe() }.getOrDefault(emptyList())
            val fresh = batch.filterNot { existingIds.contains(it.id) }
            if (fresh.isNotEmpty()) return fresh
        }
        return emptyList()
    }

    fun loadMoreHomeFeed() {
        val state = _uiState.value
        if (state.isLoadingFeed || state.isRefreshingHome || state.isLoadingMoreFeed || !state.hasMoreHome) {
            return
        }
        if (!isOnlineRequestsAllowed(state)) {
            val msg = if (state.offlineOnlyMode) {
                "Offline-Only Mode · Turn it off to load more dramas"
            } else {
                "Offline · Connect to load more dramas"
            }
            _uiState.update { it.copy(homeLoadMoreError = msg) }
            return
        }
        val filter = state.homeFilter
        homeLoadMoreJob?.cancel()
        val job = viewModelScope.launch(start = CoroutineStart.LAZY) {
            val currentJob = coroutineContext[Job]
            _uiState.update { it.copy(isLoadingMoreFeed = true, homeLoadMoreError = null) }
            try {
                val existingIds = _uiState.value.homeCatalog.map { it.id }.toSet()
                var currentProbePage = state.homePage + 1
                var rawItems = fetchHomePageItems(filter, page = currentProbePage)
                if (rawItems.isEmpty() && api.lastNetworkError != null && repository.isNetworkAvailable()) {
                    delay(450)
                    rawItems = fetchHomePageItems(filter, page = currentProbePage, forceRefresh = true)
                }
                if (_uiState.value.homeFilter != filter) {
                    return@launch
                }
                val activePrefs = currentFeedPrefs()
                var unseenRaw = FeedContentFilter.applyToVideos(
                    rawItems.filterNot { existingIds.contains(it.id) },
                    activePrefs
                )

                // If the probe page returned series already in catalog or filtered out, probe forward up to 3 pages
                var probeAttempts = 0
                while (unseenRaw.isEmpty() && probeAttempts < 3 && rawItems.isNotEmpty()) {
                    currentProbePage++
                    probeAttempts++
                    val nextBatch = fetchHomePageItems(filter, page = currentProbePage)
                    if (nextBatch.isEmpty()) break
                    rawItems = nextBatch
                    unseenRaw = FeedContentFilter.applyToVideos(
                        rawItems.filterNot { existingIds.contains(it.id) },
                        activePrefs
                    )
                }

                if (unseenRaw.isEmpty() && repository.isNetworkAvailable()) {
                    val fallback = FeedContentFilter.applyToVideos(
                        fetchFallbackHomeDiscovery(filter, existingIds),
                        activePrefs
                    )
                    if (fallback.isNotEmpty()) {
                        unseenRaw = fallback
                    }
                }
                indexVideos(rawItems + unseenRaw)
                val snap = _uiState.value
                val rankedAdditions = if (filter == HomeFeedFilter.RECOMMEND) {
                    LocalTasteRanker.rankForYou(
                        catalog = unseenRaw,
                        favIds = snap.favs,
                        likeIds = snap.likes,
                        history = snap.history,
                        knownVideos = snap.knownVideos,
                        watchLaterIds = snap.watchLater,
                        remindedVideoIds = snap.episodeReminders.map { it.videoId }.toSet(),
                        dislikedTagWeights = snap.dislikedTagWeights,
                        blContentMode = snap.blContentMode,
                        hiddenTags = snap.hiddenTags
                    )
                } else {
                    unseenRaw.distinctBy { it.id }
                }
                _uiState.update { cur ->
                    if (cur.homeFilter != filter) {
                        return@update cur.copy(isLoadingMoreFeed = false)
                    }
                    val commitFiltered = FeedContentFilter.applyToVideos(rankedAdditions, currentFeedPrefs(cur))
                    val uniqueAdditions = dedupeHomeFeedSeries(commitFiltered, existing = cur.homeCatalog)
                    if (uniqueAdditions.isEmpty()) {
                        homeConsecutiveEmptyPages++
                    } else {
                        homeConsecutiveEmptyPages = 0
                    }
                    val merged = (cur.homeCatalog + uniqueAdditions).distinctBy { it.id }
                    val advancedPage = if (rawItems.isNotEmpty()) currentProbePage else cur.homePage
                    val canContinue = (rawItems.isNotEmpty() || uniqueAdditions.isNotEmpty() || repository.isNetworkAvailable()) && homeConsecutiveEmptyPages < 8
                    val errMsg = if (uniqueAdditions.isEmpty() && rawItems.isEmpty() && !canContinue && api.lastNetworkError != null) {
                        "Couldn't load more right now · Tap to retry"
                    } else null
                    cur.copy(
                        homeCatalog = merged,
                        homePage = advancedPage,
                        hasMoreHome = canContinue,
                        homeLoadMoreError = errMsg,
                        isLoadingMoreFeed = false,
                        baseLineUrl = api.currentBase
                    )
                }
            } catch (ce: CancellationException) {
                throw ce
            } catch (_: Throwable) {
                _uiState.update { it.copy(homeLoadMoreError = "Couldn't load more right now · Tap to retry") }
            } finally {
                if (homeLoadMoreJob === currentJob) {
                    _uiState.update { it.copy(isLoadingMoreFeed = false) }
                }
            }
        }
        homeLoadMoreJob = job
        job.start()
    }

    fun refreshDiscoveryCatalog() {
        if (_uiState.value.offlineOnlyMode) return
        if (_uiState.value.isRefreshingCatalog) return
        AesImageDecryptor.clearFailedUrls()
        viewModelScope.launch {
            _uiState.update { it.copy(isRefreshingCatalog = true) }
            try {
                val shortJob = async { api.fetchCategory("ai-duanju", "latest") }
                val animeJob = async { api.fetchCategory("ai-manju", "latest") }
                val topicsJob = async { api.fetchTopics() }
                val ranksJob = async { api.fetchRankings(_uiState.value.rankingType) }
                val hotJob = async { api.fetchHotSearches() }
                val tagsJob = async { api.fetchTagGroups() }
                val prefs = currentFeedPrefs()
                val shortListRaw = shortJob.await()
                val animeListRaw = animeJob.await()
                val shortList = FeedContentFilter.applyToVideos(shortListRaw, prefs)
                val animeList = FeedContentFilter.applyToVideos(animeListRaw, prefs)
                val topics = topicsJob.await()
                val ranks = FeedContentFilter.applyToRankings(ranksJob.await(), prefs)
                val hot = hotJob.await()
                val tagGroups = tagsJob.await()
                val keywords = FeedContentFilter.applyToTagGroups(tagGroups, prefs)
                    .flatMap { it.tags }
                    .map { it.name.trim() }
                    .filter { it.isNotEmpty() }
                    .distinctBy { it.lowercase(Locale.ROOT) }
                    .take(12)
                indexVideos(shortListRaw)
                indexVideos(animeListRaw)
                AesImageDecryptor.prefetchCovers(
                    urls = (shortList.take(4) + animeList.take(4)).map { it.cover },
                    requestedMaxDimPx = 360,
                    refererBase = api.currentBase
                )
                _uiState.update { state ->
                    val seedShort = shortList.isNotEmpty() && state.channelVideos["ai-duanju"].isNullOrEmpty()
                    val seedAnime = animeList.isNotEmpty() && state.channelVideos["ai-manju"].isNullOrEmpty()
                    val fallbackHome = if (state.homeCatalog.isEmpty() && !state.isLoadingFeed) {
                        (shortList + animeList).distinctBy { it.id }
                    } else {
                        state.homeCatalog
                    }
                    state.copy(
                        homeCatalog = fallbackHome,
                        feedError = if (fallbackHome.isNotEmpty()) null else state.feedError,
                        hasMoreHome = if (fallbackHome.isNotEmpty()) true else state.hasMoreHome,
                        shortDramas = shortList.ifEmpty { state.shortDramas },
                        animeDramas = animeList.ifEmpty { state.animeDramas },
                        topics = topics.ifEmpty { state.topics },
                        rankingItems = ranks.ifEmpty { state.rankingItems },
                        hotSearches = hot.ifEmpty { state.hotSearches },
                        tagGroups = tagGroups.ifEmpty { state.tagGroups },
                        searchKeywords = keywords.ifEmpty { state.searchKeywords },
                        channelVideos = state.channelVideos +
                            (if (seedShort) mapOf("ai-duanju" to shortList) else emptyMap()) +
                            (if (seedAnime) mapOf("ai-manju" to animeList) else emptyMap()),
                        channelSortByCate = state.channelSortByCate +
                            (if (seedShort) mapOf("ai-duanju" to "latest") else emptyMap()) +
                            (if (seedAnime) mapOf("ai-manju" to "latest") else emptyMap()),
                        channelPageByCate = state.channelPageByCate +
                            (if (seedShort) mapOf("ai-duanju" to 1) else emptyMap()) +
                            (if (seedAnime) mapOf("ai-manju" to 1) else emptyMap()),
                        channelHasMoreByCate = state.channelHasMoreByCate +
                            (if (seedShort) mapOf("ai-duanju" to (shortListRaw.size >= 8)) else emptyMap()) +
                            (if (seedAnime) mapOf("ai-manju" to (animeListRaw.size >= 8)) else emptyMap()),
                        baseLineUrl = api.currentBase,
                        isRefreshingCatalog = false
                    )
                }
            } catch (ce: CancellationException) {
                throw ce
            } catch (_: Throwable) {
            } finally {
                _uiState.update { it.copy(isRefreshingCatalog = false) }
            }
        }
    }

    fun refreshTrendingSearches(silent: Boolean = false) {
        if (!isOnlineRequestsAllowed()) {
            if (!silent) {
                showToast(
                    if (_uiState.value.offlineOnlyMode) "Offline-Only Mode is active" else "Connect to internet to refresh searches"
                )
            }
            return
        }
        viewModelScope.launch {
            try {
                val hotJob = async { api.fetchHotSearches() }
                val tagsJob = async { api.fetchTagGroups() }
                val hot = hotJob.await()
                val tagGroups = tagsJob.await()
                val keywords = FeedContentFilter.applyToTagGroups(tagGroups, currentFeedPrefs())
                    .flatMap { it.tags }
                    .map { it.name.trim() }
                    .filter { it.isNotEmpty() }
                    .distinctBy { it.lowercase(Locale.ROOT) }
                    .take(12)
                _uiState.update { state ->
                    state.copy(
                        hotSearches = hot.ifEmpty { state.hotSearches },
                        tagGroups = tagGroups.ifEmpty { state.tagGroups },
                        searchKeywords = keywords.ifEmpty { state.searchKeywords }
                    )
                }
                if (!silent) {
                    showToast(if (hot.isNotEmpty() || keywords.isNotEmpty()) "Trending searches refreshed" else "Unable to refresh trending searches")
                }
            } catch (ce: CancellationException) {
                throw ce
            } catch (_: Throwable) {
                if (!silent) {
                    showToast("Unable to refresh trending searches")
                }
            }
        }
    }

    internal fun loadDiscoveryMetadata() {
        if (_uiState.value.offlineOnlyMode) return
        _uiState.update {
            it.copy(
                isLoadingShortDramas = it.shortDramas.isEmpty(),
                isLoadingAnimeDramas = it.animeDramas.isEmpty()
            )
        }
        viewModelScope.launch {
            try {
                var shortListRaw = api.fetchCategory("ai-duanju", "latest")
                val isLoopback = api.currentBase.contains("127.0.0.1") || api.currentBase.contains("localhost")
                if (shortListRaw.isEmpty() && !isLoopback) {
                    api.discoverMirrors()
                    shortListRaw = api.fetchCategory("ai-duanju", "latest", forceRefresh = true)
                }
                indexVideos(shortListRaw)
                val shortList = FeedContentFilter.applyToVideos(shortListRaw, currentFeedPrefs())
                _uiState.update {
                    val shouldSeed = it.channelVideos["ai-duanju"].isNullOrEmpty() &&
                        it.channelSortByCate["ai-duanju"] == null &&
                        !it.isLoadingChannel &&
                        shortList.isNotEmpty()
                    val fallbackHome = if (it.homeCatalog.isEmpty() && !it.isLoadingFeed && shortList.isNotEmpty()) {
                        shortList.distinctBy { card -> card.id }
                    } else {
                        it.homeCatalog
                    }
                    it.copy(
                        homeCatalog = fallbackHome,
                        feedError = if (fallbackHome.isNotEmpty()) null else it.feedError,
                        hasMoreHome = if (fallbackHome.isNotEmpty()) true else it.hasMoreHome,
                        shortDramas = shortList,
                        isLoadingShortDramas = false,
                        channelVideos = if (shouldSeed) it.channelVideos + ("ai-duanju" to shortList) else it.channelVideos,
                        channelSortByCate = if (shouldSeed) it.channelSortByCate + ("ai-duanju" to "latest") else it.channelSortByCate,
                        channelPageByCate = if (shouldSeed) it.channelPageByCate + ("ai-duanju" to 1) else it.channelPageByCate,
                        channelHasMoreByCate = if (shouldSeed) it.channelHasMoreByCate + ("ai-duanju" to (shortListRaw.size >= 8)) else it.channelHasMoreByCate,
                        baseLineUrl = api.currentBase
                    )
                }
                shortList.take(3).forEach { card ->
                    if (card.cover.isNotBlank()) {
                        viewModelScope.launch { AesImageDecryptor.loadBitmap(card.cover) }
                    }
                }
            } catch (ce: CancellationException) {
                throw ce
            } catch (_: Throwable) {
            } finally {
                _uiState.update { it.copy(isLoadingShortDramas = false) }
            }
        }
        viewModelScope.launch {
            try {
                var animeListRaw = api.fetchCategory("ai-manju", "latest")
                val isLoopback = api.currentBase.contains("127.0.0.1") || api.currentBase.contains("localhost")
                if (animeListRaw.isEmpty() && !isLoopback) {
                    api.discoverMirrors()
                    animeListRaw = api.fetchCategory("ai-manju", "latest", forceRefresh = true)
                }
                indexVideos(animeListRaw)
                val animeList = FeedContentFilter.applyToVideos(animeListRaw, currentFeedPrefs())
                _uiState.update {
                    val shouldSeed = it.channelVideos["ai-manju"].isNullOrEmpty() &&
                        it.channelSortByCate["ai-manju"] == null &&
                        !it.isLoadingChannel &&
                        animeList.isNotEmpty()
                    val fallbackHome = if (it.homeCatalog.isEmpty() && !it.isLoadingFeed && animeList.isNotEmpty()) {
                        animeList.distinctBy { card -> card.id }
                    } else {
                        it.homeCatalog
                    }
                    it.copy(
                        homeCatalog = fallbackHome,
                        feedError = if (fallbackHome.isNotEmpty()) null else it.feedError,
                        hasMoreHome = if (fallbackHome.isNotEmpty()) true else it.hasMoreHome,
                        animeDramas = animeList,
                        isLoadingAnimeDramas = false,
                        channelVideos = if (shouldSeed) it.channelVideos + ("ai-manju" to animeList) else it.channelVideos,
                        channelSortByCate = if (shouldSeed) it.channelSortByCate + ("ai-manju" to "latest") else it.channelSortByCate,
                        channelPageByCate = if (shouldSeed) it.channelPageByCate + ("ai-manju" to 1) else it.channelPageByCate,
                        channelHasMoreByCate = if (shouldSeed) it.channelHasMoreByCate + ("ai-manju" to (animeListRaw.size >= 8)) else it.channelHasMoreByCate,
                        baseLineUrl = api.currentBase
                    )
                }
                animeList.take(3).forEach { card ->
                    if (card.cover.isNotBlank()) {
                        viewModelScope.launch { AesImageDecryptor.loadBitmap(card.cover) }
                    }
                }
            } catch (ce: CancellationException) {
                throw ce
            } catch (_: Throwable) {
            } finally {
                _uiState.update { it.copy(isLoadingAnimeDramas = false) }
            }
        }
        // Coalesce secondary discovery fetches concurrently and commit in a single state update to avoid recomposition storms
        viewModelScope.launch {
            coroutineScope {
                val rankType = _uiState.value.rankingType
                val hotDef = async { api.fetchHotSearches() }
                val topicsDef = async { api.fetchTopics() }
                val tagsDef = async { api.fetchTagGroups() }
                val postsDef = async { api.fetchCommunityPosts(page = 1) }
                val ranksDef = async { api.fetchRankings(rankType) }

                val prefs = currentFeedPrefs()
                val hot = hotDef.await()
                val topics = topicsDef.await()
                val tagGroups = tagsDef.await()
                val rawPosts = postsDef.await()
                val posts = FeedContentFilter.applyToPosts(rawPosts, prefs, _uiState.value.knownVideos)
                val ranks = FeedContentFilter.applyToRankings(ranksDef.await(), prefs)
                val keywords = FeedContentFilter.applyToTagGroups(tagGroups, prefs)
                    .flatMap { it.tags }
                    .map { it.name.trim() }
                    .filter { it.isNotEmpty() }
                    .distinctBy { it.lowercase(Locale.ROOT) }
                    .take(12)

                _uiState.update { state ->
                    state.copy(
                        hotSearches = hot.ifEmpty { state.hotSearches },
                        topics = topics.ifEmpty { state.topics },
                        tagGroups = tagGroups.ifEmpty { state.tagGroups },
                        searchKeywords = keywords.ifEmpty { state.searchKeywords },
                        communityPosts = posts.ifEmpty { state.communityPosts },
                        communityPage = 1,
                        hasMoreCommunity = if (rawPosts.isNotEmpty()) rawPosts.size >= 10 else state.hasMoreCommunity,
                        rankingItems = ranks.ifEmpty { state.rankingItems },
                        baseLineUrl = api.currentBase
                    )
                }
            }
        }
    }

    fun refreshCommunityPosts() {
        if (!isOnlineRequestsAllowed()) {
            _uiState.update { it.copy(isRefreshingSubScreen = false, isLoadingMoreCommunity = false) }
            return
        }
        communityRefreshJob?.cancel()
        communityLoadMoreJob?.cancel()
        communityLoadMoreJob = null
        val job = viewModelScope.launch(start = CoroutineStart.LAZY) {
            val currentJob = coroutineContext[Job]
            _uiState.update { it.copy(isRefreshingSubScreen = true, isLoadingMoreCommunity = false) }
            try {
                communityConsecutiveEmpty = 0
                val rawPosts = api.fetchCommunityPosts(page = 1, forceRefresh = true)
                _uiState.update { cur ->
                    val filteredPosts = FeedContentFilter.applyToPosts(rawPosts, currentFeedPrefs(cur), cur.knownVideos)
                    cur.copy(
                        communityPosts = if (rawPosts.isNotEmpty()) filteredPosts else cur.communityPosts,
                        communityPage = 1,
                        hasMoreCommunity = rawPosts.size >= 10,
                        isRefreshingSubScreen = false
                    )
                }
            } catch (ce: CancellationException) {
                throw ce
            } catch (_: Throwable) {
            } finally {
                if (communityRefreshJob === currentJob) {
                    _uiState.update { it.copy(isRefreshingSubScreen = false) }
                }
            }
        }
        communityRefreshJob = job
        job.start()
    }

    fun loadMoreCommunityPosts() {
        val state = _uiState.value
        if (state.isLoadingMoreCommunity || !state.hasMoreCommunity || !isOnlineRequestsAllowed(state)) return
        val nextPage = state.communityPage + 1
        communityLoadMoreJob?.cancel()
        val job = viewModelScope.launch(start = CoroutineStart.LAZY) {
            val currentJob = coroutineContext[Job]
            _uiState.update { it.copy(isLoadingMoreCommunity = true) }
            try {
                val nextPosts = api.fetchCommunityPosts(page = nextPage)
                _uiState.update { cur ->
                    val existingIds = cur.communityPosts.map { it.id }.toSet()
                    val filteredNext = FeedContentFilter.applyToPosts(nextPosts, currentFeedPrefs(cur), cur.knownVideos)
                    val fresh = filteredNext.filterNot { existingIds.contains(it.id) }
                    if (fresh.isEmpty()) {
                        communityConsecutiveEmpty++
                    } else {
                        communityConsecutiveEmpty = 0
                    }
                    cur.copy(
                        communityPosts = (cur.communityPosts + fresh).distinctBy { it.id },
                        communityPage = if (nextPosts.isNotEmpty()) nextPage else cur.communityPage,
                        hasMoreCommunity = nextPosts.isNotEmpty() && communityConsecutiveEmpty < 2,
                        isLoadingMoreCommunity = false
                    )
                }
            } catch (ce: CancellationException) {
                throw ce
            } catch (_: Throwable) {
            } finally {
                if (communityLoadMoreJob === currentJob) {
                    _uiState.update { it.copy(isLoadingMoreCommunity = false) }
                }
            }
        }
        communityLoadMoreJob = job
        job.start()
    }

    private fun mapChannelSortToApi(sort: String): String = when (sort) {
        "episodes", "latest" -> "latest"
        "score", "hot" -> "hot"
        else -> sort
    }

    private fun orderChannelPageChunk(items: List<VideoCard>, sort: String): List<VideoCard> = when (sort) {
        "episodes" -> items.sortedByDescending { it.episodeCount }
        "score" -> items.sortedWith(compareByDescending<VideoCard> { it.score }.thenByDescending { it.hot })
        else -> items
    }

    fun loadChannelVideos(cate: String, sort: String = "latest", forceRefresh: Boolean = false) {
        if (!isOnlineRequestsAllowed()) {
            _uiState.update { it.copy(isLoadingChannel = false, isRefreshingSubScreen = false) }
            return
        }
        channelLoadJob?.cancel()
        channelLoadMoreJob?.cancel()
        val switchingSort = _uiState.value.channelSortByCate[cate] != sort
        if (switchingSort || forceRefresh) {
            com.aurastream.app.data.AuraAdsManager.onBrowseActionTriggered()
        }
        val job = viewModelScope.launch(start = CoroutineStart.LAZY) {
            val currentJob = coroutineContext[Job]
            _uiState.update { cur ->
                cur.copy(
                    channelVideos = if (switchingSort && !forceRefresh) cur.channelVideos - cate else cur.channelVideos,
                    channelSortByCate = cur.channelSortByCate + (cate to sort),
                    isLoadingChannel = true,
                    isLoadingMoreChannel = false,
                    isRefreshingSubScreen = forceRefresh
                )
            }
            try {
                channelConsecutiveEmptyByCate[cate] = 0
                val apiCate = if (cate == "originals") "original" else cate
                val apiSort = mapChannelSortToApi(sort)
                val prefs = currentFeedPrefs()
                var fetchedPage = 1
                val rawItems = api.fetchCategory(apiCate, apiSort, page = 1, forceRefresh = forceRefresh)
                indexVideos(rawItems)
                var filteredItems = FeedContentFilter.applyToVideos(rawItems.distinctBy { it.id }, prefs)
                // Auto top-up with Page 2 when filtering leaves a sparse initial grid
                if (rawItems.size >= 12 && filteredItems.size < 10) {
                    val page2 = runSuspendCatching {
                        api.fetchCategory(apiCate, apiSort, page = 2, forceRefresh = forceRefresh)
                    }.getOrDefault(emptyList())
                    if (page2.isNotEmpty()) {
                        fetchedPage = 2
                        indexVideos(page2)
                        filteredItems = FeedContentFilter.applyToVideos(
                            (rawItems + page2).distinctBy { it.id },
                            prefs
                        )
                    }
                }
                val orderedItems = orderChannelPageChunk(filteredItems, sort)
                AesImageDecryptor.prefetchCovers(
                    urls = orderedItems.take(8).map { it.cover },
                    requestedMaxDimPx = 360,
                    refererBase = api.currentBase
                )
                _uiState.update { cur ->
                    if (cur.channelSortByCate[cate] != sort) {
                        return@update cur.copy(isLoadingChannel = false, isRefreshingSubScreen = false)
                    }
                    cur.copy(
                        channelVideos = if (orderedItems.isNotEmpty() || !forceRefresh) {
                            cur.channelVideos + (cate to orderedItems)
                        } else {
                            cur.channelVideos
                        },
                        channelSortByCate = cur.channelSortByCate + (cate to sort),
                        channelPageByCate = cur.channelPageByCate + (cate to fetchedPage),
                        channelHasMoreByCate = cur.channelHasMoreByCate + (cate to (rawItems.size >= 8)),
                        isLoadingChannel = false,
                        isRefreshingSubScreen = false
                    )
                }
            } catch (ce: CancellationException) {
                throw ce
            } catch (_: Throwable) {
            } finally {
                if (channelLoadJob === currentJob) {
                    _uiState.update { it.copy(isLoadingChannel = false, isRefreshingSubScreen = false) }
                }
            }
        }
        channelLoadJob = job
        job.start()
    }

    fun loadMoreChannelVideos(cate: String, sort: String = "latest") {
        val state = _uiState.value
        val activeSort = state.channelSortByCate[cate]
        if (activeSort != null && activeSort != sort) {
            loadChannelVideos(cate, sort = sort, forceRefresh = false)
            return
        }
        val hasMore = state.channelHasMoreByCate[cate] ?: true
        if (state.isLoadingChannel || state.isLoadingMoreChannel || !hasMore || !isOnlineRequestsAllowed(state)) return
        val nextPage = (state.channelPageByCate[cate] ?: 1) + 1
        channelLoadMoreJob?.cancel()
        val job = viewModelScope.launch(start = CoroutineStart.LAZY) {
            val currentJob = coroutineContext[Job]
            _uiState.update { it.copy(isLoadingMoreChannel = true) }
            try {
                val apiCate = if (cate == "originals") "original" else cate
                val apiSort = mapChannelSortToApi(sort)
                val prefs = currentFeedPrefs()
                var probePage = nextPage
                var nextItems = api.fetchCategory(apiCate, apiSort, page = probePage)
                indexVideos(nextItems)
                var filteredNext = FeedContentFilter.applyToVideos(nextItems.distinctBy { it.id }, prefs)
                var probeTries = 0
                while (filteredNext.isEmpty() && nextItems.isNotEmpty() && probeTries < 2) {
                    probePage++
                    probeTries++
                    val extra = api.fetchCategory(apiCate, apiSort, page = probePage)
                    if (extra.isEmpty()) break
                    nextItems = extra
                    indexVideos(extra)
                    filteredNext = FeedContentFilter.applyToVideos(extra.distinctBy { it.id }, prefs)
                }
                _uiState.update { cur ->
                    val committedSort = cur.channelSortByCate[cate]
                    if (committedSort != null && committedSort != sort) {
                        return@update cur.copy(isLoadingMoreChannel = false)
                    }
                    val existing = cur.channelVideos[cate].orEmpty()
                    val existingIds = existing.map { it.id }.toSet()
                    val fresh = orderChannelPageChunk(
                        filteredNext.filterNot { existingIds.contains(it.id) }.distinctBy { it.id },
                        sort
                    )
                    val emptyCount = if (fresh.isEmpty()) {
                        (channelConsecutiveEmptyByCate[cate] ?: 0) + 1
                    } else {
                        0
                    }
                    channelConsecutiveEmptyByCate[cate] = emptyCount
                    cur.copy(
                        channelVideos = cur.channelVideos + (cate to (existing + fresh)),
                        channelPageByCate = cur.channelPageByCate + (cate to if (nextItems.isNotEmpty()) probePage else (cur.channelPageByCate[cate] ?: 1)),
                        channelHasMoreByCate = cur.channelHasMoreByCate + (cate to (nextItems.isNotEmpty() && emptyCount < 2)),
                        isLoadingMoreChannel = false
                    )
                }
            } catch (ce: CancellationException) {
                throw ce
            } catch (_: Throwable) {
                showToast("Could not load more episodes. Scroll up slightly or retry.")
            } finally {
                if (channelLoadMoreJob === currentJob) {
                    _uiState.update { it.copy(isLoadingMoreChannel = false) }
                }
            }
        }
        channelLoadMoreJob = job
        job.start()
    }

    fun loadTopicVideos(slug: String, pullRefresh: Boolean = false) {
        if (!isOnlineRequestsAllowed()) {
            _uiState.update { it.copy(isRefreshingSubScreen = false) }
            return
        }
        if (!pullRefresh && topicLoadJob?.isActive == true && activeTopicLoadSlug == slug) {
            return
        }
        topicLoadJob?.cancel()
        activeTopicLoadSlug = slug
        val job = viewModelScope.launch(start = CoroutineStart.LAZY) {
            val currentJob = coroutineContext[Job]
            if (pullRefresh) {
                _uiState.update { it.copy(isRefreshingSubScreen = true) }
            }
            try {
                val rawTopicItems = api.fetchTopicVideos(slug, forceRefresh = pullRefresh)
                indexVideos(rawTopicItems)
                val items = FeedContentFilter.applyToVideos(rawTopicItems, currentFeedPrefs())
                AesImageDecryptor.prefetchCovers(
                    urls = items.take(8).map { it.cover },
                    requestedMaxDimPx = 360,
                    refererBase = api.currentBase
                )
                _uiState.update {
                    it.copy(
                        topicVideos = it.topicVideos + (slug to items),
                        isRefreshingSubScreen = false
                    )
                }
            } catch (ce: CancellationException) {
                throw ce
            } catch (_: Throwable) {
                _uiState.update { cur ->
                    if (cur.topicVideos[slug] == null) {
                        cur.copy(topicVideos = cur.topicVideos + (slug to emptyList()))
                    } else cur
                }
            } finally {
                if (topicLoadJob === currentJob) {
                    activeTopicLoadSlug = null
                    _uiState.update { it.copy(isRefreshingSubScreen = false) }
                }
            }
        }
        topicLoadJob = job
        job.start()
    }

    private fun resolveUpstreamTagMeta(
        slug: String,
        tagName: String,
        tagId: Int,
        rawTagName: String
    ): Pair<String, Int> {
        if (rawTagName.isNotBlank()) return rawTagName.trim() to tagId
        val cleanSlug = slug.trim()
        val cleanName = tagName.trim()
        val normalizedName = DramaTranslator.formatDramaTag(cleanName)
        val matched = _uiState.value.tagGroups
            .asSequence()
            .flatMap { it.tags.asSequence() }
            .firstOrNull { t ->
                val tDisplay = DramaTranslator.formatDramaTag(t.name)
                (tagId > 0 && t.id == tagId) ||
                    (cleanSlug.isNotEmpty() && (t.slug.equals(cleanSlug, ignoreCase = true) || t.rawName.equals(cleanSlug, ignoreCase = true))) ||
                    (cleanName.isNotEmpty() && (
                        t.name.equals(cleanName, ignoreCase = true) ||
                            t.rawName.equals(cleanName, ignoreCase = true) ||
                            tDisplay.equals(cleanName, ignoreCase = true) ||
                            (normalizedName.isNotEmpty() && tDisplay.equals(normalizedName, ignoreCase = true))
                        ))
            }
        val resolvedRaw = matched?.rawName?.trim().orEmpty()
        val resolvedId = if (tagId > 0) tagId else (matched?.id ?: 0)
        return resolvedRaw to resolvedId
    }

    fun resolveTagItem(tagLabel: String): TagItem {
        val clean = tagLabel.trim()
        val formatted = DramaTranslator.formatDramaTag(clean).ifBlank { clean }
        val matched = _uiState.value.tagGroups
            .asSequence()
            .flatMap { it.tags.asSequence() }
            .firstOrNull { t ->
                val tDisplay = DramaTranslator.formatDramaTag(t.name)
                t.name.equals(clean, ignoreCase = true) ||
                    t.name.equals(formatted, ignoreCase = true) ||
                    tDisplay.equals(formatted, ignoreCase = true) ||
                    t.slug.equals(clean, ignoreCase = true) ||
                    t.rawName.equals(clean, ignoreCase = true)
            }
        if (matched != null) {
            return matched.copy(name = formatted.ifBlank { matched.name })
        }
        val reversedRaw = DramaTranslator.reverseTagLookup(formatted)
            ?: DramaTranslator.reverseTagLookup(clean)
            ?: ""
        return TagItem(
            id = 0,
            name = formatted,
            slug = clean,
            rawName = reversedRaw
        )
    }

    fun loadTagVideos(
        slug: String,
        pullRefresh: Boolean = false,
        tagName: String = "",
        tagId: Int = 0,
        rawTagName: String = ""
    ) {
        if (!isOnlineRequestsAllowed()) {
            _uiState.update { it.copy(isRefreshingSubScreen = false) }
            return
        }
        val stateKey = slug.ifBlank { rawTagName.ifBlank { tagName } }
        if (!pullRefresh && tagLoadJob?.isActive == true && activeTagLoadKey == stateKey) {
            return
        }
        tagLoadJob?.cancel()
        activeTagLoadKey = stateKey
        tagLoadMoreJob?.cancel()
        val job = viewModelScope.launch(start = CoroutineStart.LAZY) {
            val currentJob = coroutineContext[Job]
            if (pullRefresh) {
                _uiState.update { it.copy(isRefreshingSubScreen = true) }
            }
            try {
                tagConsecutiveEmptyBySlug[stateKey] = 0
                val (resolvedRawName, resolvedId) = resolveUpstreamTagMeta(slug, tagName, tagId, rawTagName)
                val rawTagItems = api.fetchTagVideos(
                    tagSlug = slug,
                    page = 1,
                    tagName = tagName,
                    tagId = resolvedId,
                    rawTagName = resolvedRawName,
                    forceRefresh = pullRefresh
                )
                indexVideos(rawTagItems)
                val tagCanon = FeedContentFilter.canonicalTagKey(resolvedRawName.ifBlank { tagName.ifBlank { slug } })
                val allowBlForTag = FeedContentFilter.isBlTag(resolvedRawName) ||
                    FeedContentFilter.isBlTag(tagName) ||
                    FeedContentFilter.isBlTag(slug)
                val items = FeedContentFilter.applyToVideos(
                    videos = rawTagItems,
                    prefs = currentFeedPrefs(),
                    ignoredHiddenTags = if (tagCanon.isNotEmpty()) setOf(tagCanon) else emptySet(),
                    allowBl = allowBlForTag
                )
                AesImageDecryptor.prefetchCovers(
                    urls = items.take(8).map { it.cover },
                    requestedMaxDimPx = 360,
                    refererBase = api.currentBase
                )
                _uiState.update {
                    it.copy(
                        tagVideos = it.tagVideos + (stateKey to items),
                        tagPageBySlug = it.tagPageBySlug + (stateKey to 1),
                        tagHasMoreBySlug = it.tagHasMoreBySlug + (stateKey to (rawTagItems.size >= 8)),
                        isRefreshingSubScreen = false
                    )
                }
            } catch (ce: CancellationException) {
                throw ce
            } catch (_: Throwable) {
                _uiState.update { cur ->
                    if (cur.tagVideos[stateKey] == null) {
                        cur.copy(
                            tagVideos = cur.tagVideos + (stateKey to emptyList()),
                            tagHasMoreBySlug = cur.tagHasMoreBySlug + (stateKey to false)
                        )
                    } else cur
                }
            } finally {
                if (tagLoadJob === currentJob) {
                    activeTagLoadKey = null
                    _uiState.update { it.copy(isRefreshingSubScreen = false) }
                }
            }
        }
        tagLoadJob = job
        job.start()
    }

    fun loadMoreTagVideos(
        slug: String,
        tagName: String = "",
        tagId: Int = 0,
        rawTagName: String = ""
    ) {
        val stateKey = slug.ifBlank { rawTagName.ifBlank { tagName } }
        val state = _uiState.value
        val hasMore = state.tagHasMoreBySlug[stateKey] ?: true
        if (state.isLoadingMoreTag || !hasMore || !isOnlineRequestsAllowed(state)) return
        val nextPage = (state.tagPageBySlug[stateKey] ?: 1) + 1
        tagLoadMoreJob?.cancel()
        val job = viewModelScope.launch(start = CoroutineStart.LAZY) {
            val currentJob = coroutineContext[Job]
            _uiState.update { it.copy(isLoadingMoreTag = true) }
            try {
                val (resolvedRawName, resolvedId) = resolveUpstreamTagMeta(slug, tagName, tagId, rawTagName)
                val rawNextItems = api.fetchTagVideos(
                    tagSlug = slug,
                    page = nextPage,
                    tagName = tagName,
                    tagId = resolvedId,
                    rawTagName = resolvedRawName
                )
                indexVideos(rawNextItems)
                val tagCanon = FeedContentFilter.canonicalTagKey(resolvedRawName.ifBlank { tagName.ifBlank { slug } })
                val allowBlForTag = FeedContentFilter.isBlTag(resolvedRawName) ||
                    FeedContentFilter.isBlTag(tagName) ||
                    FeedContentFilter.isBlTag(slug)
                val nextItems = FeedContentFilter.applyToVideos(
                    videos = rawNextItems,
                    prefs = currentFeedPrefs(),
                    ignoredHiddenTags = if (tagCanon.isNotEmpty()) setOf(tagCanon) else emptySet(),
                    allowBl = allowBlForTag
                )
                AesImageDecryptor.prefetchCovers(
                    urls = nextItems.take(8).map { it.cover },
                    requestedMaxDimPx = 360,
                    refererBase = api.currentBase
                )
                _uiState.update { cur ->
                    val existing = cur.tagVideos[stateKey].orEmpty()
                    val existingIds = existing.map { it.id }.toSet()
                    val fresh = nextItems.filterNot { existingIds.contains(it.id) }
                    val emptyCount = if (fresh.isEmpty()) {
                        (tagConsecutiveEmptyBySlug[stateKey] ?: 0) + 1
                    } else {
                        0
                    }
                    tagConsecutiveEmptyBySlug[stateKey] = emptyCount
                    cur.copy(
                        tagVideos = cur.tagVideos + (stateKey to (existing + fresh).distinctBy { it.id }),
                        tagPageBySlug = cur.tagPageBySlug + (stateKey to if (rawNextItems.isNotEmpty()) nextPage else (cur.tagPageBySlug[stateKey] ?: 1)),
                        tagHasMoreBySlug = cur.tagHasMoreBySlug + (stateKey to (rawNextItems.isNotEmpty() && emptyCount < 2)),
                        isLoadingMoreTag = false
                    )
                }
            } catch (ce: CancellationException) {
                throw ce
            } catch (_: Throwable) {
                showToast("Could not load more tag titles. Check connection and retry.")
            } finally {
                if (tagLoadMoreJob === currentJob) {
                    _uiState.update { it.copy(isLoadingMoreTag = false) }
                }
            }
        }
        tagLoadMoreJob = job
        job.start()
    }

    fun getActiveEpisode(videoId: Int): Int {
        val snap = _uiState.value
        val explicit = snap.activeEpisodeByVideo[videoId]
        if (explicit != null) return explicit
        val histEp = snap.history.firstOrNull { it.id == videoId }?.ep
        if (!isOnlineRequestsAllowed(snap)) {
            val offlineEps = playableOfflineEpisodesForVideo(videoId)
            if (offlineEps.isNotEmpty()) {
                if (histEp != null && offlineEps.contains(histEp)) return histEp
                return offlineEps.first()
            }
        }
        return histEp ?: 1
    }

    fun isNetworkAvailable(): Boolean = repository.isNetworkAvailable()

    fun playableOfflineEpisodesForVideo(videoId: Int): List<Int> {
        val snap = _uiState.value
        return snap.offlineEpisodes
            .filter {
                it.videoId == videoId &&
                    snap.verifiedOfflineKeys.contains(it.videoId to it.epNum)
            }
            .map { it.epNum }
            .distinct()
            .sorted()
    }

    fun invalidateOfflineEpisodeVerification(videoId: Int, epNum: Int) {
        val key = videoId to epNum
        _uiState.update { state ->
            state.copy(verifiedOfflineKeys = state.verifiedOfflineKeys - key)
        }
    }

    fun nextOfflineEpisode(videoId: Int, afterEpNum: Int): Int? {
        return playableOfflineEpisodesForVideo(videoId).firstOrNull { it > afterEpNum }
    }

    fun preloadDramaPlayback(video: VideoCard) {
        val state = _uiState.value
        val epNum = getActiveEpisode(video.id)
        if (state.ccEnabled) {
            prefetchSubtitleFromLocalOrCloud(video.id, epNum)
        }
        if (!state.nextEpisodePreload || !isOnlineRequestsAllowed(state)) return
        val playKey = "${video.id}:$epNum"
        if (video.cover.isNotBlank() && AesImageDecryptor.getCachedBitmap(video.cover) == null) {
            viewModelScope.launch {
                AesImageDecryptor.loadBitmap(video.cover)
            }
        }
        val hasVerifiedOffline = state.verifiedOfflineKeys.contains(video.id to epNum)
        if (hasVerifiedOffline || state.playInfoCache[playKey] != null) return

        viewModelScope.launch {
            val playInfo = api.fetchPlayInfo(video.id, epNum, forceRefresh = false) ?: return@launch
            val maxEntries = DeviceMemoryProfile.current().maxVideoCacheEntries
            _uiState.update { cur ->
                if (cur.playInfoCache[playKey] != null) {
                    cur
                } else {
                    cur.copy(
                        playInfoCache = boundedMapPut(cur.playInfoCache, playKey, playInfo, maxEntries),
                        playErrorByKey = cur.playErrorByKey - playKey
                    )
                }
            }
        }
    }

    /**
     * Silently pre-buffers the opening seconds of the upcoming episode (or next Home drama in 1-EP mode)
     * into the bounded Media3 SimpleCache after the active video has rendered its first frame.
     */
    fun prebufferUpcomingPlayback(
        context: Context,
        currentVideo: VideoCard,
        currentEp: Int,
        totalEpisodes: Int,
        nextFeedVideo: VideoCard?,
        isContextFeed: Boolean
    ) {
        val state = _uiState.value
        if (state.offlineOnlyMode || !state.nextEpisodePreload || !repository.isNetworkAvailable()) return

        val (targetVideoId, targetEp) = when {
            state.stopAfterOneEp && !isContextFeed && nextFeedVideo != null ->
                nextFeedVideo.id to getActiveEpisode(nextFeedVideo.id)
            currentEp < totalEpisodes ->
                currentVideo.id to (currentEp + 1)
            nextFeedVideo != null ->
                nextFeedVideo.id to getActiveEpisode(nextFeedVideo.id)
            else -> return
        }
        if (targetVideoId <= 0 || targetEp <= 0) return
        if (state.verifiedOfflineKeys.contains(targetVideoId to targetEp)) return

        val appCtx = context.applicationContext
        val preferHevc = state.preferHevc
        val playKey = "$targetVideoId:$targetEp"

        prebufferJob?.cancel()
        prebufferJob = viewModelScope.launch(Dispatchers.IO) {
            val cachedPlay = _uiState.value.playInfoCache[playKey]
            val playInfo = cachedPlay ?: api.fetchPlayInfo(targetVideoId, targetEp, forceRefresh = false)
                ?: return@launch
            if (cachedPlay == null) {
                val maxEntries = DeviceMemoryProfile.current().maxVideoCacheEntries
                _uiState.update { cur ->
                    if (cur.playInfoCache[playKey] != null) cur
                    else cur.copy(
                        playInfoCache = boundedMapPut(cur.playInfoCache, playKey, playInfo, maxEntries),
                        playErrorByKey = cur.playErrorByKey - playKey
                    )
                }
            }
            val streamUrl = if (preferHevc && playInfo.videoUrlHevc.isNotBlank()) {
                playInfo.videoUrlHevc
            } else {
                playInfo.videoUrl.ifBlank { playInfo.videoUrlHevc }
            }
            if (streamUrl.isBlank() || streamUrl.startsWith("file://")) return@launch
            if (state.ccEnabled && state.subtitleTracks[playKey] == null) {
                prefetchSubtitleFromLocalOrCloud(targetVideoId, targetEp)
            }
            EpisodePrebufferManager.prebufferEpisode(
                context = appCtx,
                streamUrl = streamUrl,
                headers = playInfo.headers
            )
        }
    }

    fun ensureVideoDetailLoaded(videoId: Int, epNum: Int = getActiveEpisode(videoId), forceRefreshPlay: Boolean = false) {
        val playKey = "$videoId:$epNum"
        val snapshot = _uiState.value
        val hasVerifiedOffline = snapshot.verifiedOfflineKeys.contains(videoId to epNum)
        val maxEntries = DeviceMemoryProfile.current().maxVideoCacheEntries

        // Pure local playback for verified downloaded episodes: zero network requests unless explicitly forced.
        if ((hasVerifiedOffline && !forceRefreshPlay) || !isOnlineRequestsAllowed(snapshot)) {
            if (hasVerifiedOffline) {
                _uiState.update { it.copy(playErrorByKey = it.playErrorByKey - playKey) }
            } else if (snapshot.playInfoCache[playKey] == null) {
                val offlineMsg = if (snapshot.offlineOnlyMode) {
                    "Offline-Only Mode — episode not downloaded"
                } else {
                    "Offline — episode not downloaded"
                }
                _uiState.update {
                    it.copy(playErrorByKey = it.playErrorByKey + (playKey to offlineMsg))
                }
            }
            return
        }

        // 1. Playback stream resolution runs independently and emits immediately (never waits on detail or comments)
        val existingPlayJob = playFetchJobs[playKey]
        val shouldStartPlayFetch = if (forceRefreshPlay) {
            existingPlayJob?.cancel()
            true
        } else {
            snapshot.playInfoCache[playKey] == null && (existingPlayJob == null || !existingPlayJob.isActive)
        }
        if (shouldStartPlayFetch) {
            if (forceRefreshPlay) {
                _uiState.update { it.copy(playErrorByKey = it.playErrorByKey - playKey) }
            }
            lateinit var launchedJob: Job
            launchedJob = viewModelScope.launch(start = CoroutineStart.LAZY) {
                try {
                    var thrownErr: String? = null
                    var playInfo: PlayInfo? = try {
                        api.fetchPlayInfo(videoId, epNum, forceRefresh = forceRefreshPlay)
                    } catch (ce: CancellationException) {
                        throw ce
                    } catch (t: Throwable) {
                        thrownErr = t.message
                        null
                    }
                    if (playInfo == null && (api.lastNetworkError != null || thrownErr != null) && isOnlineRequestsAllowed()) {
                        delay(600)
                        playInfo = try {
                            api.fetchPlayInfo(videoId, epNum, forceRefresh = true)
                        } catch (ce: CancellationException) {
                            throw ce
                        } catch (t: Throwable) {
                            thrownErr = t.message ?: thrownErr
                            null
                        }
                    }
                    _uiState.update { state ->
                        if (playInfo != null) {
                            state.copy(
                                playInfoCache = boundedMapPut(state.playInfoCache, playKey, playInfo, maxEntries),
                                playErrorByKey = state.playErrorByKey - playKey
                            )
                        } else {
                            val existing = state.playInfoCache[playKey]
                            if (existing != null && !forceRefreshPlay) {
                                state
                            } else {
                                state.copy(
                                    playErrorByKey = state.playErrorByKey + (
                                        playKey to (api.lastNetworkError ?: thrownErr ?: "No playable stream returned for Episode $epNum")
                                    )
                                )
                            }
                        }
                    }
                } finally {
                    playFetchJobs.remove(playKey, launchedJob)
                }
            }
            playFetchJobs[playKey] = launchedJob
            launchedJob.start()
        }

        // 2. Detail metadata loads concurrently to enrich drama cards, episodes, and cached offline metadata
        // (Stream resolution is handled exclusively by Step 1's fetchPlayInfo so authenticated CDN headers are never bypassed)
        if (snapshot.detailCache[videoId] == null && fetchingDetailIds.add(videoId)) {
            viewModelScope.launch {
                try {
                    val detail = api.fetchDetail(videoId) ?: return@launch
                    var offlineMetadataUpdated = false
                    _uiState.update { state ->
                        offlineMetadataUpdated = false
                        val nextDetail = boundedMapPut(state.detailCache, videoId, detail, maxEntries)
                        fun enrichCard(existing: VideoCard): VideoCard {
                            val resolvedEps = maxOf(existing.episodeCount, detail.episodeCount, detail.episodes.size, 1)
                            val resolvedTotal = maxOf(existing.totalEpisodes, detail.totalEpisodes, resolvedEps)
                            return existing.copy(
                                title = detail.title.ifBlank { existing.title },
                                cover = detail.cover.ifBlank { existing.cover },
                                description = detail.description.ifBlank { existing.description },
                                score = if (detail.score > 0.0) detail.score else existing.score,
                                episodeCount = resolvedEps,
                                totalEpisodes = resolvedTotal,
                                isFinished = existing.isFinished || detail.isFinished,
                                tags = detail.tags.ifEmpty { existing.tags },
                                rawTags = detail.rawTags.ifEmpty { existing.rawTags },
                                rawTitle = detail.rawTitle.ifBlank { existing.rawTitle },
                                rawDescription = detail.rawDescription.ifBlank { existing.rawDescription },
                                author = if (detail.author.name.isNotBlank() || detail.author.id > 0) detail.author else existing.author,
                                likeCount = maxOf(existing.likeCount, detail.likeCount),
                                collectCount = maxOf(existing.collectCount, detail.collectCount),
                                commentCount = maxOf(existing.commentCount, detail.commentCount),
                                hot = maxOf(existing.hot, detail.hotCount)
                            )
                        }
                        val updatedKnown = state.knownVideos[videoId]?.let { existing ->
                            state.knownVideos + (videoId to enrichCard(existing))
                        } ?: run {
                            val resolvedEps = maxOf(detail.episodeCount, detail.episodes.size, 1)
                            state.knownVideos + (
                                videoId to VideoCard(
                                    id = videoId,
                                    title = detail.title.ifBlank { "Drama #$videoId" },
                                    cover = detail.cover,
                                    description = detail.description,
                                    score = detail.score,
                                    episodeCount = resolvedEps,
                                    totalEpisodes = maxOf(detail.totalEpisodes, resolvedEps),
                                    isFinished = detail.isFinished,
                                    tags = detail.tags,
                                    rawTags = detail.rawTags,
                                    rawTitle = detail.rawTitle,
                                    rawDescription = detail.rawDescription,
                                    author = detail.author,
                                    likeCount = detail.likeCount,
                                    collectCount = detail.collectCount,
                                    commentCount = detail.commentCount,
                                    hot = detail.hotCount
                                )
                            )
                        }
                    val updatedHome = if (state.homeCatalog.any { it.id == videoId }) {
                        state.homeCatalog.map { if (it.id == videoId) enrichCard(it) else it }
                    } else {
                        state.homeCatalog
                    }
                    val updatedShort = if (state.shortDramas.any { it.id == videoId }) {
                        state.shortDramas.map { if (it.id == videoId) enrichCard(it) else it }
                    } else {
                        state.shortDramas
                    }
                    val updatedAnime = if (state.animeDramas.any { it.id == videoId }) {
                        state.animeDramas.map { if (it.id == videoId) enrichCard(it) else it }
                    } else {
                        state.animeDramas
                    }
                    val detailCover = detail.cover.trim()
                    val detailTitle = detail.title.trim()
                    fun isGenericTitle(t: String): Boolean {
                        val lower = t.trim().lowercase(Locale.ROOT)
                        return lower.isEmpty() || lower == "short drama" || lower == "short dramas"
                    }
                    val updatedOffline = if (state.offlineEpisodes.any { it.videoId == videoId && (it.cover.isBlank() || isGenericTitle(it.title)) }) {
                        state.offlineEpisodes.map { ep ->
                            if (ep.videoId == videoId) {
                                val nextCover = if (ep.cover.isBlank() && detailCover.isNotBlank()) detailCover else ep.cover
                                val nextTitle = if (isGenericTitle(ep.title) && !isGenericTitle(detailTitle)) detailTitle else ep.title
                                if (nextCover != ep.cover || nextTitle != ep.title) {
                                    offlineMetadataUpdated = true
                                    ep.copy(cover = nextCover, title = nextTitle)
                                } else ep
                            } else ep
                        }
                    } else {
                        state.offlineEpisodes
                    }
                    val updatedActive = if (state.activeDownloads.values.any { it.videoId == videoId && (it.cover.isBlank() || isGenericTitle(it.title.substringBefore(" - EP"))) }) {
                        state.activeDownloads.mapValues { (_, active) ->
                            if (active.videoId == videoId) {
                                val baseTitle = active.title.substringBefore(" - EP")
                                val nextCover = if (active.cover.isBlank() && detailCover.isNotBlank()) detailCover else active.cover
                                val nextTitle = if (isGenericTitle(baseTitle) && !isGenericTitle(detailTitle)) "$detailTitle - EP ${active.epNum}" else active.title
                                active.copy(cover = nextCover, title = nextTitle)
                            } else active
                        }
                    } else {
                        state.activeDownloads
                    }
                    state.copy(
                        knownVideos = updatedKnown,
                        homeCatalog = updatedHome,
                        shortDramas = updatedShort,
                        animeDramas = updatedAnime,
                        offlineEpisodes = updatedOffline,
                        activeDownloads = updatedActive,
                        detailCache = nextDetail
                    )
                }
                if (offlineMetadataUpdated) {
                    saveLocalOnly()
                }
                if (_uiState.value.episodeReminders.any { it.videoId == videoId }) {
                    reconcileRemindersWithUpdates(
                        updates = listOf(
                            ReminderMetaUpdate(
                                videoId = videoId,
                                title = detail.title,
                                cover = detail.cover,
                                episodeCount = maxOf(detail.episodeCount, detail.totalEpisodes, detail.episodes.size, 1),
                                isFinished = detail.isFinished
                            )
                        ),
                        notifyIfNew = true
                    )
                }
                } finally {
                    fetchingDetailIds.remove(videoId)
                }
            }
        }

        // 3. Comments load lazily in the background without ever delaying playback
        if (snapshot.commentsByVideo[videoId] == null) {
            viewModelScope.launch {
                val comments = api.fetchComments(videoId, epNum)
                _uiState.update { state ->
                    state.copy(
                        commentsByVideo = boundedMapPut(state.commentsByVideo, videoId, comments, maxEntries)
                    )
                }
            }
        }
    }

    /**
     * Explicit on-demand loader for Episodes / Comments sheets when the user opens them
     * during offline episode playback while online.
     */
    fun loadDramaSheetsMetadataIfOnline(videoId: Int, epNum: Int) {
        if (videoId <= 0 || !isOnlineRequestsAllowed()) return
        val snap = _uiState.value
        val maxEntries = DeviceMemoryProfile.current().maxVideoCacheEntries
        if (snap.detailCache[videoId] == null) {
            ensureVideoCoverMetadata(videoId)
        }
        if (snap.commentsByVideo[videoId] == null) {
            viewModelScope.launch {
                val comments = api.fetchComments(videoId, epNum)
                _uiState.update { state ->
                    state.copy(
                        commentsByVideo = boundedMapPut(state.commentsByVideo, videoId, comments, maxEntries)
                    )
                }
            }
        }
    }

    /**
     * Lightweight deduplicated metadata enrichment for Download Folder / Queue items missing cover art or real title,
     * without triggering redundant play-stream requests for every queued episode.
     */
    fun ensureVideoCoverMetadata(videoId: Int) {
        if (videoId <= 0) return
        if (_uiState.value.detailCache[videoId] != null) return
        if (!isOnlineRequestsAllowed()) return
        if (!fetchingCoverMetaIds.add(videoId)) return
        val maxEntries = DeviceMemoryProfile.current().maxVideoCacheEntries
        viewModelScope.launch {
            try {
                val detail = api.fetchDetail(videoId) ?: return@launch
                val detailCover = detail.cover.trim()
                val detailTitle = detail.title.trim()
                var updatedAnyPersisted = false
                _uiState.update { state ->
                    updatedAnyPersisted = false
                    val updatedOffline = if (state.offlineEpisodes.any { it.videoId == videoId && (it.cover.isBlank() || isGenericDramaTitle(it.title)) }) {
                        state.offlineEpisodes.map { ep ->
                            if (ep.videoId == videoId) {
                                val nextCover = if (ep.cover.isBlank() && detailCover.isNotBlank()) detailCover else ep.cover
                                val nextTitle = if (isGenericDramaTitle(ep.title) && !isGenericDramaTitle(detailTitle)) detailTitle else ep.title
                                if (nextCover != ep.cover || nextTitle != ep.title) {
                                    updatedAnyPersisted = true
                                    ep.copy(cover = nextCover, title = nextTitle)
                                } else ep
                            } else ep
                        }
                    } else state.offlineEpisodes
                    val updatedActive = if (state.activeDownloads.values.any { it.videoId == videoId && (it.cover.isBlank() || isGenericDramaTitle(it.title.substringBefore(" - EP"))) }) {
                        state.activeDownloads.mapValues { (_, active) ->
                            if (active.videoId == videoId) {
                                val baseTitle = active.title.substringBefore(" - EP")
                                val nextCover = if (active.cover.isBlank() && detailCover.isNotBlank()) detailCover else active.cover
                                val nextTitle = if (isGenericDramaTitle(baseTitle) && !isGenericDramaTitle(detailTitle)) "$detailTitle - EP ${active.epNum}" else active.title
                                if (nextCover != active.cover || nextTitle != active.title) {
                                    updatedAnyPersisted = true
                                    active.copy(cover = nextCover, title = nextTitle)
                                } else active
                            } else active
                        }
                    } else state.activeDownloads
                    val updatedKnown = state.knownVideos[videoId]?.let { existing ->
                        val nextTitle = if (isGenericDramaTitle(existing.title) && !isGenericDramaTitle(detailTitle)) detailTitle else existing.title
                        val nextCover = existing.cover.ifBlank { detailCover }
                        val resolvedEps = maxOf(existing.episodeCount, detail.episodeCount, detail.episodes.size, 1)
                        val resolvedTotal = maxOf(existing.totalEpisodes, detail.totalEpisodes, resolvedEps)
                        state.knownVideos + (
                            videoId to existing.copy(
                                title = nextTitle,
                                cover = nextCover,
                                rawTitle = detail.rawTitle.ifBlank { existing.rawTitle },
                                rawDescription = detail.rawDescription.ifBlank { existing.rawDescription },
                                tags = detail.tags.ifEmpty { existing.tags },
                                rawTags = detail.rawTags.ifEmpty { existing.rawTags },
                                author = if (detail.author.name.isNotBlank() || detail.author.id > 0) detail.author else existing.author,
                                episodeCount = resolvedEps,
                                totalEpisodes = resolvedTotal,
                                isFinished = existing.isFinished || detail.isFinished
                            )
                            )
                    } ?: run {
                        val resolvedEps = maxOf(detail.episodeCount, detail.episodes.size, 1)
                        state.knownVideos + (
                            videoId to VideoCard(
                                id = videoId,
                                title = detailTitle.ifBlank { "Drama #$videoId" },
                                cover = detailCover,
                                description = detail.description,
                                score = detail.score,
                                episodeCount = resolvedEps,
                                totalEpisodes = maxOf(detail.totalEpisodes, resolvedEps),
                                isFinished = detail.isFinished,
                                tags = detail.tags,
                                likeCount = detail.likeCount,
                                collectCount = detail.collectCount,
                                commentCount = detail.commentCount,
                                hot = detail.hotCount
                            )
                        )
                    }
                    state.copy(
                        knownVideos = updatedKnown,
                        detailCache = boundedMapPut(state.detailCache, videoId, detail, maxEntries),
                        offlineEpisodes = updatedOffline,
                        activeDownloads = updatedActive
                    )
                }
                if (updatedAnyPersisted) {
                    saveLocalOnly()
                }
                if (_uiState.value.episodeReminders.any { it.videoId == videoId }) {
                    reconcileRemindersWithUpdates(
                        updates = listOf(
                            ReminderMetaUpdate(
                                videoId = videoId,
                                title = detail.title,
                                cover = detail.cover,
                                episodeCount = maxOf(detail.episodeCount, detail.totalEpisodes, detail.episodes.size, 1),
                                isFinished = detail.isFinished
                            )
                        ),
                        notifyIfNew = true
                    )
                }
            } finally {
                fetchingCoverMetaIds.remove(videoId)
            }
        }
    }

    fun loadRelatedAndSeasons(video: VideoCard, forceRefresh: Boolean = false) {
        if (!isOnlineRequestsAllowed()) return
        val snap = _uiState.value
        if (!forceRefresh && (snap.relatedByVideo.containsKey(video.id) || snap.loadingRelatedVideoIds.contains(video.id))) {
            return
        }
        val maxEntries = DeviceMemoryProfile.current().maxVideoCacheEntries
        _uiState.update { it.copy(loadingRelatedVideoIds = it.loadingRelatedVideoIds + video.id) }
        viewModelScope.launch {
            try {
                val remoteRelated = api.fetchRelatedVideos(video.id, video.title)
                if (remoteRelated.isNotEmpty()) {
                    indexVideos(remoteRelated)
                }
                val baseTitle = extractSeasonBaseTitle(video.title)?.lowercase(Locale.ROOT)
                val localSiblingSeasons = if (!baseTitle.isNullOrBlank()) {
                    _uiState.value.knownVideos.values.filter { candidate ->
                        candidate.id != video.id &&
                            (candidate.title.lowercase(Locale.ROOT).contains(baseTitle) ||
                                extractSeasonBaseTitle(candidate.title)?.lowercase(Locale.ROOT) == baseTitle)
                    }
                } else {
                    emptyList()
                }
                val merged = FeedContentFilter.applyToVideos(
                    videos = (localSiblingSeasons + remoteRelated)
                        .filter { it.id != video.id }
                        .distinctBy { it.id },
                    prefs = currentFeedPrefs()
                ).take(24)
                _uiState.update { state ->
                    state.copy(
                        relatedByVideo = boundedMapPut(state.relatedByVideo, video.id, merged, maxEntries),
                        loadingRelatedVideoIds = state.loadingRelatedVideoIds - video.id
                    )
                }
                val appCtx = repository.appContext
                if (appCtx != null && CloudSubtitleRepository.isCloudCcEnabledForCurrentEdition() &&
                    !_uiState.value.offlineOnlyMode && repository.isNetworkAvailable()
                ) {
                    val siblingCandidates = if (!baseTitle.isNullOrBlank()) {
                        merged.filter { candidate ->
                            candidate.title.lowercase(Locale.ROOT).contains(baseTitle) ||
                                extractSeasonBaseTitle(candidate.title)?.lowercase(Locale.ROOT) == baseTitle
                        }.take(3)
                    } else {
                        emptyList()
                    }
                    if (siblingCandidates.isNotEmpty()) {
                        viewModelScope.launch(Dispatchers.IO) {
                            runSuspendCatching { CloudSubtitleRepository.ensureManifestLoaded(appCtx) }
                            for (season in siblingCandidates) {
                                currentCoroutineContext().ensureActive()
                                if (CloudSubtitleRepository.hasSeriesInManifest(season.id)) {
                                    runSuspendCatching {
                                        CloudSubtitleRepository.prefetchSeriesIfPersonal(appCtx, season.id)
                                    }
                                }
                            }
                        }
                    }
                }
            } catch (t: Throwable) {
                _uiState.update { state ->
                    state.copy(loadingRelatedVideoIds = state.loadingRelatedVideoIds - video.id)
                }
                if (t is CancellationException) throw t
            }
        }
    }

    internal fun <K, V> boundedMapPut(source: Map<K, V>, key: K, value: V, maxSize: Int): Map<K, V> {
        val next = LinkedHashMap<K, V>(source.size + 1)
        source.forEach { (k, v) -> if (k != key) next[k] = v }
        next[key] = value
        while (next.size > maxSize && next.isNotEmpty()) {
            val oldest = next.keys.first()
            next.remove(oldest)
        }
        return next
    }

    fun selectEpisode(video: VideoCard, epNum: Int, completedPreviousEp: Boolean = false) {
        val prevActiveEp = getActiveEpisode(video.id)
        val detail = _uiState.value.detailCache[video.id]
        val detailTotal = maxOf(detail?.episodeCount ?: 0, detail?.episodes?.size ?: 0)
        val knownTotal = _uiState.value.knownVideos[video.id]?.episodeCount ?: 0
        val total = maxOf(video.episodeCount, detailTotal, knownTotal, epNum).coerceAtLeast(1)
        val clamped = epNum.coerceIn(1, total)
        _uiState.update { state ->
            state.copy(
                activeEpisodeByVideo = state.activeEpisodeByVideo + (video.id to clamped)
            )
        }
        if (_uiState.value.episodeReminders.any { it.videoId == video.id && clamped > it.latestSeenEpisodeCount }) {
            markReminderEpisodesSeen(video.id, upToEpisode = clamped, silent = true)
        }
        val isTargetOffline = _uiState.value.verifiedOfflineKeys.contains(video.id to clamped)
        if (!isTargetOffline && isOnlineRequestsAllowed()) {
            ensureVideoDetailLoaded(video.id, clamped)
        }
        if (prevActiveEp != clamped && !isTargetOffline && !_uiState.value.playbackLocked && !_uiState.value.offlineOnlyMode) {
            com.aurastream.app.data.AuraAdsManager.onEpisodeTransition()
        }
        val prevHist = if (_uiState.value.autoDeleteWatched && prevActiveEp != clamped) {
            _uiState.value.history.firstOrNull { it.id == video.id && it.ep == prevActiveEp }
        } else {
            null
        }
        val knownDur = _uiState.value.detailCache[video.id]?.episodes?.firstOrNull { it.epNum == clamped }?.duration
            ?: _uiState.value.playInfoCache["${video.id}:$clamped"]?.duration
            ?: 0
        val existingResumeSec = getResumePositionSec(video.id, clamped)
        if (knownDur > 0 && existingResumeSec <= 0) {
            recordWatchProgress(video, clamped, 0, knownDur)
        }
        if (!isTargetOffline && _uiState.value.nextEpisodePreload && clamped < total && isOnlineRequestsAllowed()) {
            ensureVideoDetailLoaded(video.id, clamped + 1)
        }
        if (_uiState.value.autoDeleteWatched && prevActiveEp != clamped) {
            val watchedPrevNearEnd = prevHist != null && prevHist.dur > 0 &&
                (prevHist.t.toFloat() / prevHist.dur.toFloat()) >= 0.85f
            val shouldDeletePrev = completedPreviousEp || (clamped == prevActiveEp + 1 && watchedPrevNearEnd)
            if (shouldDeletePrev) {
                val existed = _uiState.value.offlineEpisodes.any { it.videoId == video.id && it.epNum == prevActiveEp }
                if (existed) {
                    deleteOfflineEpisode(video.id, prevActiveEp, silent = true)
                }
            }
        }
    }

    fun getResumePositionSec(videoId: Int, epNum: Int): Int {
        val item = _uiState.value.history.firstOrNull { it.id == videoId && it.ep == epNum }
            ?: return 0
        if (item.dur > 10 && item.t >= item.dur - 5) return 0
        return item.t.coerceAtLeast(0)
    }

    fun preloadEpisodeStream(video: VideoCard, epNum: Int) {
        if (epNum < 1) return
        if (!isOnlineRequestsAllowed()) return
        val playKey = "${video.id}:$epNum"
        val snapshot = _uiState.value
        if (snapshot.ccEnabled) {
            prefetchSubtitleFromLocalOrCloud(video.id, epNum)
        }
        if (snapshot.playInfoCache[playKey] != null) return
        if (snapshot.verifiedOfflineKeys.contains(video.id to epNum)) return
        val maxEntries = DeviceMemoryProfile.current().maxVideoCacheEntries
        viewModelScope.launch {
            val playInfo = api.fetchPlayInfo(video.id, epNum) ?: return@launch
            _uiState.update { state ->
                state.copy(
                    playInfoCache = boundedMapPut(state.playInfoCache, playKey, playInfo, maxEntries),
                    playErrorByKey = state.playErrorByKey - playKey
                )
            }
        }
    }

    fun onPlaybackProgress(
        video: VideoCard,
        epNum: Int,
        positionSec: Int,
        durationSec: Int,
        isOfflinePlayback: Boolean = false
    ) {
        if (durationSec <= 0 || positionSec < 0) return
        val now = monotonicClockMs()
        val progressKey = "${video.id}:$epNum"
        val keyChanged = progressKey != lastProgressSyncKey
        val nearEnd = positionSec >= durationSec - 3
        if (keyChanged || lastProgressSyncMs == 0L || now - lastProgressSyncMs >= 15_000L || (nearEnd && now - lastProgressSyncMs >= 3_500L)) {
            lastProgressSyncMs = now
            lastProgressSyncKey = progressKey
            recordWatchProgress(video, epNum, positionSec, durationSec)
        }
        // Downloaded offline playback and Offline-Only Mode must never fire background network preloads or auto-downloads
        val state = _uiState.value
        if (isOfflinePlayback || state.offlineOnlyMode || !repository.isNetworkAvailable()) return
        val ratio = positionSec.toFloat() / durationSec.toFloat()
        val remainingSec = (durationSec - positionSec).coerceAtLeast(0)
        val maxEp = state.detailCache[video.id]?.episodeCount?.coerceAtLeast(video.episodeCount) ?: video.episodeCount
        val nextEp = epNum + 1

        // Pre-resolve next episode stream during final 18s (or >72% watched) for instant transition
        if (state.nextEpisodePreload && nextEp <= maxEp && (remainingSec <= 18 || ratio >= 0.72f)) {
            preloadEpisodeStream(video, nextEp)
        }

        // Smart Wi-Fi Auto-Download queue for upcoming episodes (check eligibility before querying connectivity)
        if (state.autoDownloadNext && !state.isDownloadQueuePaused && ratio >= 0.45f && nextEp <= maxEp) {
            fun needsAutoQueue(targetEp: Int): Boolean {
                if (targetEp > maxEp) return false
                val autoKey = "${video.id}:$targetEp"
                return !autoQueuedNextKeys.contains(autoKey) &&
                    state.offlineEpisodes.none { it.videoId == video.id && it.epNum == targetEp } &&
                    !state.activeDownloads.containsKey(autoKey)
            }
            val needsNext1 = needsAutoQueue(nextEp)
            val ep2 = epNum + 2
            val needsNext2 = ratio >= 0.75f && !DeviceMemoryProfile.current().isLowRamDevice && needsAutoQueue(ep2)
            if ((needsNext1 || needsNext2) &&
                repository.isOnWifi() &&
                repository.hasEnoughStorageForDownload(AuraRepository.DEFAULT_HEVC_EPISODE_BYTES)
            ) {
                if (needsNext1 && enqueueEpisodeDownload(video, nextEp, silentQueue = true)) {
                    autoQueuedNextKeys.add("${video.id}:$nextEp")
                }
                if (needsNext2 &&
                    repository.hasEnoughStorageForDownload(AuraRepository.DEFAULT_HEVC_EPISODE_BYTES * 2L) &&
                    enqueueEpisodeDownload(video, ep2, silentQueue = true)
                ) {
                    autoQueuedNextKeys.add("${video.id}:$ep2")
                }
            }
        }
    }

    fun onOfflineEpisodeCompletedAndAdvanced(videoId: Int, completedEpNum: Int) {
        val state = _uiState.value
        if (!state.autoDeleteWatched) return
        if (state.offlineEpisodes.any { it.videoId == videoId && it.epNum == completedEpNum }) {
            deleteOfflineEpisode(videoId, completedEpNum, silent = true)
        }
    }

    fun recordWatchProgress(
        video: VideoCard,
        epNum: Int,
        positionSec: Int,
        durationSec: Int
    ) {
        val safeEp = epNum.coerceAtLeast(1)
        _uiState.update { state ->
            val prevHist = state.history.firstOrNull { it.id == video.id }
            val known = state.knownVideos[video.id]
            val detail = state.detailCache[video.id]
            val bestTitle = sequenceOf(
                video.title,
                detail?.title,
                known?.title,
                prevHist?.title
            ).filterNotNull().firstOrNull { it.isNotBlank() && !isGenericDramaTitle(it) }
                ?: video.title.ifBlank { prevHist?.title.orEmpty() }
            val bestCover = sequenceOf(
                video.cover,
                detail?.cover,
                known?.cover,
                prevHist?.cover
            ).filterNotNull().firstOrNull { it.isNotBlank() }.orEmpty()
            val bestTags = video.tags.ifEmpty {
                detail?.tags?.takeIf { it.isNotEmpty() }
                    ?: known?.tags?.takeIf { it.isNotEmpty() }
                    ?: prevHist?.tags.orEmpty()
            }
            val bestEpCount = maxOf(
                video.episodeCount,
                video.totalEpisodes,
                detail?.episodeCount ?: 0,
                detail?.episodes?.size ?: 0,
                known?.episodeCount ?: 0,
                prevHist?.episodeCount ?: 0,
                safeEp,
                1
            )
            val bestFinished = video.isFinished ||
                (detail?.isFinished == true) ||
                (known?.isFinished == true) ||
                (prevHist?.isFinished == true)
            val entry = WatchProgress(
                id = video.id,
                ep = safeEp,
                t = positionSec.coerceAtLeast(0),
                dur = durationSec.coerceAtLeast(1),
                at = System.currentTimeMillis(),
                title = bestTitle,
                cover = bestCover,
                tags = bestTags,
                episodeCount = bestEpCount,
                isFinished = bestFinished
            )
            val updatedReminders = if (state.episodeReminders.any { it.videoId == video.id && safeEp > it.latestSeenEpisodeCount }) {
                sortEpisodeReminders(
                    state.episodeReminders.map { rem ->
                        if (rem.videoId == video.id) {
                            val nextKnown = maxOf(rem.lastKnownEpisodeCount, bestEpCount, safeEp)
                            val nextSeen = maxOf(rem.latestSeenEpisodeCount, safeEp).coerceAtMost(nextKnown)
                            rem.copy(
                                title = bestTitle.ifBlank { rem.title },
                                cover = bestCover.ifBlank { rem.cover },
                                lastKnownEpisodeCount = nextKnown,
                                latestSeenEpisodeCount = nextSeen,
                                isFinished = rem.isFinished || bestFinished
                            )
                        } else {
                            rem
                        }
                    }
                )
            } else {
                state.episodeReminders
            }
            val updated = listOf(entry) + state.history.filterNot { it.id == video.id }
            val nowWallMs = System.currentTimeMillis()
            state.copy(
                history = updated.take(40),
                episodeReminders = updatedReminders,
                libraryUpdatedAtMs = maxOf(state.libraryUpdatedAtMs, nowWallMs)
            )
        }
        hasUnsyncedCloudLibrary = true
        cloudLibraryEditRevision++
        val epKey = "${video.id}:$safeEp"
        val nowMonoMs = monotonicClockMs()
        val isNearEnd = durationSec > 0 && positionSec >= (durationSec - 15).coerceAtLeast(1)
        val shouldSyncCloud = epKey != lastProgressCloudSyncEpKey ||
            isNearEnd ||
            lastProgressCloudSyncMs == 0L ||
            (nowMonoMs - lastProgressCloudSyncMs) >= 60_000L
        if (shouldSyncCloud) {
            lastProgressCloudSyncEpKey = epKey
            lastProgressCloudSyncMs = nowMonoMs
            scheduleCloudLibrarySyncImpl(delayMs = 2500L)
        } else {
            saveLocalOnly()
        }
    }

    fun clearWatchHistory() {
        _uiState.update { it.copy(history = emptyList()) }
        saveLocalOnly()
        scheduleCloudLibrarySyncImpl()
        showToast("Watch history cleared")
    }

    fun removeWatchHistoryItem(videoId: Int) {
        val existed = _uiState.value.history.any { it.id == videoId }
        if (!existed) return
        _uiState.update { state ->
            state.copy(history = state.history.filterNot { it.id == videoId })
        }
        saveLocalOnly()
        scheduleCloudLibrarySyncImpl()
        showToast("Removed from watch history")
    }

    fun toggleLike(videoId: Int) {
        _uiState.update { state ->
            val next = if (state.likes.contains(videoId)) state.likes - videoId else state.likes + videoId
            state.copy(likes = next)
        }
        persistVault()
        scheduleCloudLibrarySyncImpl()
    }

    fun ensureLiked(videoId: Int) {
        if (!_uiState.value.likes.contains(videoId)) {
            _uiState.update { it.copy(likes = it.likes + videoId) }
            persistVault()
            scheduleCloudLibrarySyncImpl()
        }
    }

    fun toggleFavorite(video: VideoCard) {
        indexVideos(listOf(video))
        _uiState.update { state ->
            val exists = state.favs.contains(video.id)
            val next = if (exists) state.favs - video.id else state.favs + video.id
            state.copy(favs = next)
        }
        persistVault()
        scheduleCloudLibrarySyncImpl()
        showToast(if (_uiState.value.favs.contains(video.id)) "Saved to Favorites" else "Removed from Favorites")
    }

    fun toggleWatchLater(video: VideoCard) {
        indexVideos(listOf(video))
        _uiState.update { state ->
            val exists = state.watchLater.contains(video.id)
            val next = if (exists) state.watchLater - video.id else state.watchLater + video.id
            state.copy(watchLater = next)
        }
        persistVault()
        scheduleCloudLibrarySyncImpl()
        showToast(if (_uiState.value.watchLater.contains(video.id)) "Added to Watch Later" else "Removed from Watch Later")
    }

    fun clearFavorites() {
        _uiState.update { it.copy(favs = emptySet()) }
        persistVault()
        scheduleCloudLibrarySyncImpl()
        showToast("Favorites cleared")
    }

    fun clearWatchLater() {
        _uiState.update { it.copy(watchLater = emptySet()) }
        persistVault()
        scheduleCloudLibrarySyncImpl()
        showToast("Watch Later cleared")
    }

    fun createDramaCollection(name: String, initialVideo: VideoCard? = null): DramaCollection? =
        createDramaCollectionImpl(name, initialVideo)

    fun renameDramaCollection(collectionId: String, name: String) =
        renameDramaCollectionImpl(collectionId, name)

    fun deleteDramaCollection(collectionId: String) =
        deleteDramaCollectionImpl(collectionId)

    fun toggleVideoInCollection(collectionId: String, video: VideoCard) =
        toggleVideoInCollectionImpl(collectionId, video)

    fun removeVideoFromCollection(collectionId: String, videoId: Int) =
        removeVideoFromCollectionImpl(collectionId, videoId)

    fun setOfflineOnlyMode(enabled: Boolean) = setOfflineOnlyModeImpl(enabled)

    fun toggleOfflineOnlyMode() = setOfflineOnlyModeImpl(!_uiState.value.offlineOnlyMode)

    fun toggleParallelCcPaused(): Boolean {
        val paused = com.aurastream.app.data.OfflineMediaPipeline.togglePausedByUser()
        if (!paused) {
            backfillOfflineMediaIfNeeded()
        }
        showToast(if (paused) "Background English CC paused" else "Background English CC resumed")
        return paused
    }

    fun resumeParallelCcAndBackfill() {
        val snap = _uiState.value
        val appCtx = repository.appContext
        if (appCtx != null && snap.offlineEpisodes.isEmpty()) {
            showToast("No downloaded episodes to sync CC")
            return
        }
        com.aurastream.app.data.OfflineMediaPipeline.setPausedByUser(false)
        when {
            snap.offlineOnlyMode -> {
                showToast("Offline-Only Mode is active · Turn it off to sync missing CC")
            }
            !repository.isNetworkAvailable() -> {
                showToast("Connect to internet to sync missing offline CC")
            }
            snap.wifiOnlyDownload && !repository.isOnWifi() -> {
                showToast("Wi-Fi only downloads enabled · Connect to Wi-Fi to sync CC")
            }
            com.aurastream.app.data.GeminiApiKeyPool.currentIsPublicEdition() &&
                com.aurastream.app.data.VoiceSubtitleEngine.testChunkTranscriberOverride == null &&
                !com.aurastream.app.data.GeminiApiKeyPool.hasVerifiedLiveKeys() -> {
                showToast("Public Edition needs a live verified Gemini or Groq API key")
            }
            else -> {
                showToast("Syncing missing offline English CC...")
            }
        }
        backfillOfflineMediaIfNeeded()
    }

    fun cleanWatchedOfflineEpisodes(videoIdFilter: Int? = null): Int =
        cleanWatchedOfflineEpisodesImpl(videoIdFilter)

    fun startOfflineBingeFeed(): Boolean = startOfflineBingeFeedImpl()

    fun ensureCommunityPostsTranslated(posts: List<PostItem>) =
        ensureCommunityPostsTranslatedImpl(posts)

    internal fun scheduleCloudLibrarySync(delayMs: Long = 900L) =
        scheduleCloudLibrarySyncImpl(delayMs)

    internal fun sortEpisodeReminders(items: List<EpisodeReminder>): List<EpisodeReminder> =
        sortEpisodeRemindersImpl(items)

    fun isEpisodeReminderEnabled(videoId: Int): Boolean {
        return _uiState.value.episodeReminders.any { it.videoId == videoId }
    }

    fun toggleEpisodeReminder(video: VideoCard, detailOverride: Detail? = null) =
        toggleEpisodeReminderImpl(video, detailOverride)

    fun removeEpisodeReminder(videoId: Int) = removeEpisodeReminderImpl(videoId)

    fun clearEpisodeReminders() = clearEpisodeRemindersImpl()

    fun markReminderEpisodesSeen(videoId: Int, upToEpisode: Int? = null, silent: Boolean = false) =
        markReminderEpisodesSeenImpl(videoId, upToEpisode, silent)

    fun markAllReminderEpisodesSeen() = markAllReminderEpisodesSeenImpl()

    fun setEpisodeReleaseNotificationsEnabled(enabled: Boolean) =
        setEpisodeReleaseNotificationsEnabledImpl(enabled)

    fun openRemindedDrama(reminder: EpisodeReminder) = openRemindedDramaImpl(reminder)

    fun openRemindedDramaById(videoId: Int) = openRemindedDramaByIdImpl(videoId)

    internal fun reconcileRemindersWithUpdates(
        updates: List<ReminderMetaUpdate>,
        notifyIfNew: Boolean
    ): List<EpisodeReminder> = reconcileRemindersWithUpdatesImpl(updates, notifyIfNew)

    fun checkEpisodeReminders(manual: Boolean = false) = checkEpisodeRemindersImpl(manual)

    internal fun buildKnownAndOfflinePool(state: AuraUiState): List<VideoCard> =
        buildKnownAndOfflinePoolImpl(state)

    fun downloadAllWatchLater() = downloadAllWatchLaterImpl()

    fun deleteOfflineEpisodes(keys: Set<Pair<Int, Int>>) = deleteOfflineEpisodesImpl(keys)

    fun resolveAuthorId(author: Author): Int {
        if (author.id > 0) return author.id
        val cleanName = com.aurastream.app.data.AuraSecurityGuard.sanitizeAuthorDisplayName(author.name)
            .trim().ifBlank { "AuraStream Studio" }.lowercase(Locale.ROOT)
        return (cleanName.hashCode() and 0x7FFFFFFF).coerceAtLeast(1)
    }

    fun creatorKey(author: Author): String {
        val cleanName = com.aurastream.app.data.AuraSecurityGuard.sanitizeAuthorDisplayName(author.name)
            .trim().ifBlank { "AuraStream Studio" }.lowercase(Locale.ROOT)
        return "${resolveAuthorId(author)}:$cleanName"
    }

    fun loadCreatorContent(author: Author, pullRefresh: Boolean = false) =
        loadCreatorContentImpl(author, pullRefresh)

    fun toggleFollowAuthor(authorId: Int, authorName: String) =
        toggleFollowAuthorImpl(authorId, authorName)

    fun postComment(videoId: Int, text: String) = postCommentImpl(videoId, text)

    fun toggleCommentLike(videoId: Int, commentId: Int) = toggleCommentLikeImpl(videoId, commentId)

    fun updateSearchQuery(query: String) = updateSearchQueryImpl(query)

    fun submitSearch(query: String = _uiState.value.searchQuery, forceRefresh: Boolean = false) =
        submitSearchImpl(query, forceRefresh)

    fun loadMoreSearchVideos() = loadMoreSearchVideosImpl()

    fun loadMoreSearchPosts() = loadMoreSearchPostsImpl()

    fun removeSearchHistoryItem(term: String) {
        _uiState.update { state ->
            state.copy(searchHist = state.searchHist.filterNot { it.equals(term, ignoreCase = true) })
        }
        persistVault()
    }

    fun clearSearchHistory() {
        _uiState.update { it.copy(searchHist = emptyList()) }
        persistVault()
    }

    fun resolveFollowedCreators(state: AuraUiState = _uiState.value): List<Author> =
        resolveFollowedCreatorsImpl(state)

    fun setRankingType(type: String) = setRankingTypeImpl(type)

    fun runSystemHealthDiagnostics() = runSystemHealthDiagnosticsImpl()

    fun toggleMute() {
        _uiState.update { it.copy(isMuted = !it.isMuted) }
    }

    fun setMuted(muted: Boolean) {
        if (_uiState.value.isMuted == muted) return
        _uiState.update { it.copy(isMuted = muted) }
    }

    fun setPlaybackSpeed(speed: Float) {
        _uiState.update { it.copy(playbackSpeed = speed.takeIf { v -> v.isFinite() }?.coerceIn(0.5f, 3.0f) ?: 1.0f) }
        saveLocalOnly()
        scheduleCloudSettingsSync()
    }

    fun togglePlaybackLock() {
        setPlaybackLocked(!_uiState.value.playbackLocked, silent = false)
    }

    fun setPlaybackLocked(locked: Boolean, silent: Boolean = false) {
        if (_uiState.value.playbackLocked == locked) return
        _uiState.update { it.copy(playbackLocked = locked) }
        if (!silent) {
            showToast(if (locked) "Clean View ON" else "Clean View OFF")
        }
    }

    internal fun applyTranslationDelta(delta: TranslationBatchDelta) = applyTranslationDeltaImpl(delta)

    fun toggleStopAfterOneEp() {
        setStopAfterOneEp(!_uiState.value.stopAfterOneEp)
    }

    fun setStopAfterOneEp(enabled: Boolean) {
        if (_uiState.value.stopAfterOneEp == enabled) return
        _uiState.update { it.copy(stopAfterOneEp = enabled) }
        persistVault()
        scheduleCloudSettingsSync()
        showToast(
            if (enabled) "1-Ep Stop ON · Moves to next drama after 1 episode"
            else "1-Ep Stop OFF · Continues next episode"
        )
    }

    fun toggleLoopSingleEpisode() {
        setLoopSingleEpisode(!_uiState.value.loopSingleEpisode)
    }

    fun setLoopSingleEpisode(enabled: Boolean) {
        if (_uiState.value.loopSingleEpisode == enabled) return
        _uiState.update { it.copy(loopSingleEpisode = enabled) }
        persistVault()
        scheduleCloudSettingsSync()
        showToast(
            if (enabled) "Loop Episode ON · Repeating current episode"
            else "Loop Episode OFF · Auto-advancing episodes"
        )
    }

    fun setAutoSkipIntro(seconds: Int) {
        _uiState.update { it.copy(autoSkipIntroSec = seconds.coerceIn(0, 90)) }
        persistVault()
        scheduleCloudSettingsSync()
        showToast(if (seconds == 0) "Auto-Skip Intro disabled" else "Auto-Skip Intro set to ${seconds}s")
    }

    fun setStreamQualityMode(mode: StreamQualityMode) {
        val currentState = _uiState.value
        val preferHevcNow = AuraCcAndPlaybackSupport.resolvePreferHevcForQualityMode(
            mode = mode,
            currentPreferHevc = currentState.preferHevc
        )
        val shouldClearPlayCache = preferHevcNow != currentState.preferHevc || mode != currentState.streamQualityMode
        api.preferHevc = preferHevcNow
        _uiState.update {
            it.copy(
                streamQualityMode = mode,
                preferHevc = preferHevcNow,
                playInfoCache = if (shouldClearPlayCache) emptyMap() else it.playInfoCache
            )
        }
        persistVault()
        scheduleCloudSettingsSync()
        showToast("Stream quality: ${mode.label}")
    }

    fun setVideoScaleMode(mode: VideoScaleMode) {
        if (_uiState.value.videoScaleMode == mode) return
        _uiState.update { it.copy(videoScaleMode = mode) }
        persistVault()
        scheduleCloudSettingsSync()
        showToast(AuraCcAndPlaybackSupport.videoScaleToastLabel(mode))
    }

    fun startSleepTimer(minutes: Int) = startSleepTimerImpl(minutes)

    fun resolveCommunityPostVideoId(post: PostItem): Int {
        val merged = _uiState.value.postDetailCache[post.id] ?: post
        return if (merged.videoId > 0) merged.videoId else (COMMUNITY_POST_VIDEO_ID_OFFSET + merged.id)
    }

    fun loadPostDetail(post: PostItem) = loadPostDetailImpl(post)

    fun retryPostTranslation(post: PostItem) = retryPostTranslationImpl(post)

    fun watchCommunityPostVideo(post: PostItem) = watchCommunityPostVideoImpl(post)

    fun downloadCommunityPostVideo(post: PostItem) = downloadCommunityPostVideoImpl(post)

    fun downloadEpisodeOffline(
        video: VideoCard,
        epNum: Int,
        qualityOverride: DownloadQuality? = null,
        silentQueue: Boolean = false,
        resumeQueue: Boolean = !silentQueue
    ) {
        enqueueEpisodeDownload(
            video = video,
            epNum = epNum,
            qualityOverride = qualityOverride,
            silentQueue = silentQueue,
            resumeQueue = resumeQueue
        )
    }

    internal fun enqueueEpisodeDownload(
        video: VideoCard,
        epNum: Int,
        qualityOverride: DownloadQuality? = null,
        silentQueue: Boolean = false,
        resumeQueue: Boolean = !silentQueue
    ): Boolean = enqueueEpisodeDownloadImpl(video, epNum, qualityOverride, silentQueue, resumeQueue)

    internal fun canUseDownloadNetwork(): Boolean = canUseDownloadNetworkImpl()

    internal fun downloadNetworkWaitReason(): String? = downloadNetworkWaitReasonImpl()

    internal fun updateActiveDownloadItem(key: String, transform: (ActiveDownload) -> ActiveDownload) =
        updateActiveDownloadItemImpl(key, transform)

    internal fun scheduleDownloadWorkers() = scheduleDownloadWorkersImpl()

    fun retryDownload(key: String, silent: Boolean = false) = retryDownloadImpl(key, silent)

    fun retryAllFailedDownloads(silent: Boolean = false) = retryAllFailedDownloadsImpl(silent)

    internal fun autoRetryFailedDownloadsOnNetworkRestore() = autoRetryFailedDownloadsOnNetworkRestoreImpl()

    fun batchDownloadEpisodes(video: VideoCard, episodes: List<Int>, qualityOverride: DownloadQuality? = null) =
        batchDownloadEpisodesImpl(video, episodes, qualityOverride)

    internal fun resumeQueueFromNotification() = resumeQueueFromNotificationImpl()

    fun togglePauseAllDownloads() = togglePauseAllDownloadsImpl()

    fun togglePauseDownload(key: String) = togglePauseDownloadImpl(key)

    fun cancelActiveDownload(key: String) = cancelActiveDownloadImpl(key)

    fun cancelAllActiveDownloads() = cancelAllActiveDownloadsImpl()

    fun deleteOfflineEpisode(videoId: Int, epNum: Int, silent: Boolean = false) =
        deleteOfflineEpisodeImpl(videoId, epNum, silent)

    fun deleteOfflineSeries(videoId: Int) = deleteOfflineSeriesImpl(videoId)

    fun clearAllOfflineDownloads() = clearAllOfflineDownloadsImpl()

    // Theme & App Settings
    fun setThemePreference(pref: ThemePreference) {
        userExplicitlyChangedThemeInSession = true
        _uiState.update { it.copy(themePreference = pref) }
        persistVault()
        scheduleCloudSettingsSync()
    }

    fun setAccentColor(accent: AccentColor) {
        _uiState.update { it.copy(accentColor = accent) }
        persistVault()
        scheduleCloudSettingsSync()
    }

    fun setMuteOnStartup(enabled: Boolean) {
        _uiState.update { it.copy(muteOnStartup = enabled) }
        persistVault()
        scheduleCloudSettingsSync()
    }

    fun setPictureInPictureEnabled(enabled: Boolean) {
        _uiState.update { it.copy(pictureInPictureEnabled = enabled) }
        persistVault()
        scheduleCloudSettingsSync()
        showToast(if (enabled) "Picture-in-Picture enabled" else "Picture-in-Picture turned off")
    }

    fun setSwipeEp(enabled: Boolean) {
        _uiState.update { it.copy(swipeEp = enabled) }
        saveLocalOnly()
    }

    fun setPreferHevc(enabled: Boolean) {
        api.preferHevc = enabled
        _uiState.update { it.copy(preferHevc = enabled, playInfoCache = emptyMap()) }
        persistVault()
    }

    fun setAutoLine(enabled: Boolean) {
        api.autoLineFailover = enabled
        _uiState.update { it.copy(autoLine = enabled) }
        persistVault()
    }

    fun setWifiTurboMode(enabled: Boolean) {
        api.setWifiTurboEnabled(enabled)
        if (!enabled) {
            WifiTurboController.release()
        }
        _uiState.update { it.copy(wifiTurboMode = enabled) }
        viewModelScope.launch(Dispatchers.IO) {
            val metrics = repository.readWifiLinkMetrics()
            _uiState.update { it.copy(wifiMetrics = metrics) }
        }
        saveLocalOnly()
        showToast(
            if (enabled) "Wi-Fi Max Speed Mode enabled (HTTP/2 + multi-connection)"
            else "Wi-Fi Max Speed Mode disabled (standard power-saving)"
        )
    }

    fun refreshWifiLinkMetrics() {
        viewModelScope.launch(Dispatchers.IO) {
            val metrics = repository.readWifiLinkMetrics()
            _uiState.update { it.copy(wifiMetrics = metrics) }
        }
    }

    fun setStrictSecurity(enabled: Boolean) {
        api.setStrictSecurityEnabled(enabled)
        _uiState.update {
            it.copy(
                strictSecurity = enabled,
                baseLineUrl = api.currentBase
            )
        }
        saveLocalOnly()
    }

    fun setProxyConfig(mode: ProxyMode, customUrl: String) {
        api.setProxyConfig(mode, customUrl)
        AesImageDecryptor.clearFailedUrls()
        _uiState.update {
            it.copy(
                proxyMode = mode,
                customProxyUrl = customUrl.trim(),
                playInfoCache = emptyMap(),
                playErrorByKey = emptyMap()
            )
        }
        saveLocalOnly()
        showToast("Proxy configuration saved (${mode.label})")
        refreshHomeFeed()
    }

    fun setDownloadQuality(quality: DownloadQuality) {
        _uiState.update { it.copy(downloadQuality = quality) }
        persistVault()
        scheduleCloudSettingsSync()
    }

    fun setWifiOnlyDownload(enabled: Boolean) {
        if (enabled && !repository.isOnWifi()) {
            fullCacheJob?.cancel()
            fullCacheJob = null
        }
        _uiState.update { it.copy(wifiOnlyDownload = enabled) }
        saveLocalOnly()
        scheduleCloudSettingsSync()
        networkWakeFlow.tryEmit(Unit)
        if (!enabled) {
            autoRetryFailedDownloadsOnNetworkRestore()
        }
    }

    fun setAutoDownloadNext(enabled: Boolean) {
        _uiState.update { it.copy(autoDownloadNext = enabled) }
        saveLocalOnly()
        scheduleCloudSettingsSync()
    }

    fun setAutoDeleteWatched(enabled: Boolean) {
        _uiState.update { it.copy(autoDeleteWatched = enabled) }
        saveLocalOnly()
        scheduleCloudSettingsSync()
    }

    fun setFullEpisodePreCache(enabled: Boolean) {
        if (!enabled) {
            fullCacheJob?.cancel()
            fullCacheJob = null
        }
        _uiState.update { it.copy(fullEpisodePreCache = enabled) }
        saveLocalOnly()
        scheduleCloudSettingsSync()
    }

    fun setCcEnabled(enabled: Boolean) {
        _uiState.update { it.copy(ccEnabled = enabled) }
        com.aurastream.app.data.OfflineMediaPipeline.setAiCcGenerationAllowed(enabled && _uiState.value.aiCcEnabled)
        if (enabled) {
            clearErrorOnlySubtitleTracks()
            if (!_uiState.value.offlineOnlyMode) {
                backfillOfflineMediaIfNeeded()
            }
        } else {
            val activeJobs = synchronized(subtitleJobsLock) {
                subtitleJobs.values.toList()
            }
            activeJobs.forEach { it.cancel() }
            nextEpisodeCcPreGenJob?.cancel()
            nextEpisodeCcPreGenJob = null
        }
        saveLocalOnly()
        scheduleCloudSettingsSync()
        if (enabled && _uiState.value.aiCcEnabled && GeminiApiKeyPool.currentIsPublicEdition() && !GeminiApiKeyPool.hasVerifiedLiveKeys()) {
            showToast("Add a live Gemini or Groq API key for AI CC, or turn Live AI OFF")
        }
    }

    fun setAiCcEnabled(enabled: Boolean) {
        if (_uiState.value.aiCcEnabled == enabled) return
        _uiState.update { st ->
            val updatedTracks = if (enabled) {
                st.subtitleTracks.filterValues { tr ->
                    !(tr.cues.isEmpty() && tr.sourceLabel == "Curated CC Only")
                }
            } else {
                st.subtitleTracks
            }
            st.copy(aiCcEnabled = enabled, subtitleTracks = updatedTracks)
        }
        com.aurastream.app.data.OfflineMediaPipeline.setAiCcGenerationAllowed(enabled && _uiState.value.ccEnabled)
        if (enabled) {
            clearErrorOnlySubtitleTracks()
            if (!_uiState.value.offlineOnlyMode) {
                backfillOfflineMediaIfNeeded()
            }
        } else {
            // Cancel active jobs without clearing subtitleJobs first so ensureEpisodeSubtitlesImpl's
            // finally block retains ownership and cleanly resets isGenerating = false.
            val activeJobs = synchronized(subtitleJobsLock) {
                subtitleJobs.values.toList()
            }
            activeJobs.forEach { it.cancel() }
            nextEpisodeCcPreGenJob?.cancel()
            nextEpisodeCcPreGenJob = null
        }
        saveLocalOnly()
        scheduleCloudSettingsSync()
        showToast(
            if (enabled) "Live AI CC enabled (fills missing episodes)"
            else "Live AI CC turned off (playing curated & saved CCs only)"
        )
    }

    fun setAutoSyncR2CcPack(enabled: Boolean) {
        val effective = if (BuildConfig.ADS_ENABLED) false else enabled
        _uiState.update { it.copy(autoSyncR2CcPack = effective) }
        saveLocalOnly()
        if (effective && !_uiState.value.offlineOnlyMode && repository.isNetworkAvailable()) {
            scheduleR2FullPackSyncImpl(initialDelayMs = 200L)
        }
    }

    fun syncAllR2SubtitlesNow(forceSync: Boolean = true) =
        syncAllR2SubtitlesNowImpl(forceSync)

    fun setCcTextSize(size: CcTextSize) {
        val nextScale = VoiceSubtitleEngine.ccTextScaleFromLegacySize(size)
        if (_uiState.value.ccTextSize == size && kotlin.math.abs(_uiState.value.ccTextScale - nextScale) < 0.005f) return
        _uiState.update { it.copy(ccTextSize = size, ccTextScale = nextScale) }
        saveLocalOnly()
        scheduleCloudSettingsSync()
    }

    fun setCcTextScale(scale: Float) {
        val cur = _uiState.value
        setCcTransform(x = cur.ccPosX, y = cur.ccPosY, scale = scale, persist = true)
    }

    fun setCcStyle(style: CcStyle) {
        if (_uiState.value.ccStyle == style) return
        _uiState.update { it.copy(ccStyle = style) }
        saveLocalOnly()
        scheduleCloudSettingsSync()
    }

    fun setCcPosition(x: Float, y: Float) {
        val (safeX, safeY) = VoiceSubtitleEngine.clampCcPosition(x, y)
        val cur = _uiState.value
        if (kotlin.math.abs(cur.ccPosX - safeX) < 0.001f && kotlin.math.abs(cur.ccPosY - safeY) < 0.001f) return
        _uiState.update { it.copy(ccPosX = safeX, ccPosY = safeY) }
        saveLocalOnly()
        scheduleCloudSettingsSync()
    }

    fun setCcTransform(x: Float, y: Float, scale: Float, persist: Boolean = true) {
        var changed = false
        _uiState.update { cur ->
            val (next, didChange) = AuraCcAndPlaybackSupport.applyCcTransformToState(cur, x, y, scale)
            changed = didChange
            if (didChange) next else cur
        }
        if (changed && persist) {
            saveLocalOnly()
            scheduleCloudSettingsSync()
        }
    }

    fun setCcLandscapeTransform(x: Float, y: Float, scale: Float) {
        val (safeLx, safeLy) = VoiceSubtitleEngine.clampCcPosition(x, y)
        val safeScale = VoiceSubtitleEngine.clampCcTextScale(scale)
        val derivedSize = VoiceSubtitleEngine.nearestCcTextSize(safeScale)
        var changed = false
        _uiState.update { cur ->
            val didChange = kotlin.math.abs(cur.ccPosXLandscape - safeLx) >= 0.001f ||
                kotlin.math.abs(cur.ccPosYLandscape - safeLy) >= 0.001f ||
                kotlin.math.abs(cur.ccTextScale - safeScale) >= 0.003f ||
                cur.ccTextSize != derivedSize
            changed = didChange
            if (didChange) {
                cur.copy(
                    ccPosXLandscape = safeLx,
                    ccPosYLandscape = safeLy,
                    ccTextScale = safeScale,
                    ccTextSize = derivedSize
                )
            } else {
                cur
            }
        }
        if (changed) {
            saveLocalOnly()
            scheduleCloudSettingsSync()
        }
    }

    fun resetCcPosition() {
        var changed = false
        _uiState.update { cur ->
            val didChange = kotlin.math.abs(cur.ccPosX - VoiceSubtitleEngine.DEFAULT_CC_POS_X) >= 0.001f ||
                kotlin.math.abs(cur.ccPosY - VoiceSubtitleEngine.DEFAULT_CC_POS_Y) >= 0.001f
            changed = didChange
            if (didChange) {
                cur.copy(
                    ccPosX = VoiceSubtitleEngine.DEFAULT_CC_POS_X,
                    ccPosY = VoiceSubtitleEngine.DEFAULT_CC_POS_Y
                )
            } else {
                cur
            }
        }
        if (changed) {
            saveLocalOnly()
            scheduleCloudSettingsSync()
        }
        showToast("Caption position reset")
    }

    fun resetCcTransform(showFeedback: Boolean = true) {
        var changed = false
        _uiState.update { cur ->
            val (next, didChange) = AuraCcAndPlaybackSupport.resetCcTransformState(cur)
            changed = didChange
            if (didChange) next else cur
        }
        if (changed) {
            saveLocalOnly()
            scheduleCloudSettingsSync()
        }
        if (showFeedback) {
            showToast("Captions reset to default")
        }
    }

    fun resetCcOrientationTransform(isLandscape: Boolean, showFeedback: Boolean = false) {
        var changed = false
        _uiState.update { cur ->
            val (next, didChange) = AuraCcAndPlaybackSupport.resetCcOrientationTransformState(
                cur = cur,
                isLandscape = isLandscape
            )
            changed = didChange
            if (didChange) next else cur
        }
        if (changed) {
            saveLocalOnly()
            scheduleCloudSettingsSync()
        }
        if (showFeedback) {
            showToast(if (isLandscape) "Landscape captions reset" else "Portrait captions reset")
        }
    }

    fun applyCcEditorDraft(
        style: CcStyle,
        x: Float,
        y: Float,
        scale: Float,
        bgOpacity: Float? = null,
        landscapeX: Float? = null,
        landscapeY: Float? = null
    ) {
        var changed = false
        _uiState.update { cur ->
            val (next, didChange) = AuraCcAndPlaybackSupport.applyCcEditorDraftToState(
                cur = cur,
                style = style,
                x = x,
                y = y,
                scale = scale,
                bgOpacity = bgOpacity ?: cur.ccBgOpacity,
                landscapeX = landscapeX ?: cur.ccPosXLandscape,
                landscapeY = landscapeY ?: cur.ccPosYLandscape
            )
            changed = didChange
            if (didChange) next else cur
        }
        if (changed) {
            saveLocalOnly()
            scheduleCloudSettingsSync()
        }
        showToast("CC layout saved")
    }

    fun openCcLayoutEditor(
        previewVideoId: Int? = null,
        previewEpNum: Int = 1,
        previewStreamUrl: String? = null,
        previewCoverUrl: String? = null,
        previewTitle: String? = null,
        previewHeaders: Map<String, String> = emptyMap(),
        initialPositionMs: Long = 0L
    ) = openCcLayoutEditorImpl(
        previewVideoId = previewVideoId,
        previewEpNum = previewEpNum,
        previewStreamUrl = previewStreamUrl,
        previewCoverUrl = previewCoverUrl,
        previewTitle = previewTitle,
        previewHeaders = previewHeaders,
        initialPositionMs = initialPositionMs
    )

    val apiKeyPoolState: StateFlow<ApiKeyPoolSnapshot> = GeminiApiKeyPool.stateFlow

    fun addGeminiApiKeys(rawInput: String, label: String = "") = addGeminiApiKeysImpl(rawInput, label)

    fun removeGeminiApiKey(keyId: String) = removeGeminiApiKeyImpl(keyId)

    fun setGeminiApiKeyEnabled(keyId: String, enabled: Boolean) = setGeminiApiKeyEnabledImpl(keyId, enabled)

    fun setApiKeyRoutingMode(mode: ApiKeyRoutingMode) = setApiKeyRoutingModeImpl(mode)

    fun testGeminiApiKey(keyId: String) = testGeminiApiKeyImpl(keyId)

    fun testAllGeminiApiKeys() = testAllGeminiApiKeysImpl()

    fun clearGeminiApiKeyCooldowns() = clearGeminiApiKeyCooldownsImpl()

    fun removeInvalidGeminiApiKeys() = removeInvalidGeminiApiKeysImpl()

    fun renameGeminiApiKey(keyId: String, newLabel: String) = renameGeminiApiKeyImpl(keyId, newLabel)

    internal fun shouldAllowFullEpisodeCache(
        fullCacheEnabled: Boolean = _uiState.value.fullEpisodePreCache,
        wifiOnly: Boolean = _uiState.value.wifiOnlyDownload,
        onWifi: Boolean = repository.isOnWifi(),
        offlineOnly: Boolean = _uiState.value.offlineOnlyMode
    ): Boolean = !offlineOnly && fullCacheEnabled && (!wifiOnly || onWifi)

    fun cacheFullOnlineEpisode(
        videoId: Int,
        epNum: Int,
        streamUrl: String,
        headers: Map<String, String> = emptyMap()
    ) = cacheFullOnlineEpisodeImpl(videoId, epNum, streamUrl, headers)

    internal fun resolveOfflineEpisodeDir(
        videoId: Int,
        epNum: Int,
        offlineVideoUrl: String? = null
    ): File? = resolveOfflineEpisodeDirImpl(videoId, epNum, offlineVideoUrl)

    internal fun clearErrorOnlySubtitleTracks() = clearErrorOnlySubtitleTracksImpl()

    fun ensureEpisodeSubtitles(
        videoId: Int,
        epNum: Int,
        mediaUrl: String,
        headers: Map<String, String> = emptyMap(),
        forceRegenerate: Boolean = false,
        retryMissingOnly: Boolean = false
    ) = ensureEpisodeSubtitlesImpl(videoId, epNum, mediaUrl, headers, forceRegenerate, retryMissingOnly)

    fun onBuiltInEnglishCcDetected(videoId: Int, epNum: Int) =
        onBuiltInEnglishCcDetectedImpl(videoId, epNum)

    fun generateOfflineSubtitlesForEpisode(episode: OfflineEpisode) =
        generateOfflineSubtitlesForEpisodeImpl(episode)

    fun generateMissingOfflineSubtitlesForSeries(videoId: Int) =
        generateMissingOfflineSubtitlesForSeriesImpl(videoId)

    fun prefetchSubtitleFromLocalOrCloud(videoId: Int, epNum: Int) =
        prefetchSubtitleFromLocalOrCloudImpl(videoId, epNum)

    fun setNextEpisodePreload(enabled: Boolean) {
        if (!enabled) {
            prebufferJob?.cancel()
            prebufferJob = null
        }
        _uiState.update { it.copy(nextEpisodePreload = enabled) }
        saveLocalOnly()
        scheduleCloudSettingsSync()
    }

    fun updateDisplayName(nickname: String) {
        updateUserProfile(nickname = nickname, bio = _uiState.value.userProfile?.desc.orEmpty())
    }

    fun updateUserProfile(
        nickname: String,
        bio: String,
        avatar: String? = null,
        avatarColor: String? = null
    ) {
        val cleanName = nickname.trim().take(60)
        val cleanBio = bio.trim().take(80)
        val cleanAvatar = avatar?.trim()
        val cleanAvatarColor = avatarColor?.trim()?.takeIf { it.startsWith("#") }
        _uiState.update { state ->
            val current = state.userProfile ?: UserProfile(0, "viewer", cleanName.ifBlank { "AuraStream Viewer" })
            val finalName = cleanName.ifBlank { current.nickname }
            state.copy(
                userProfile = current.copy(
                    nickname = finalName,
                    desc = cleanBio,
                    avatar = cleanAvatar ?: current.avatar,
                    avatarColor = cleanAvatarColor ?: current.avatarColor
                )
            )
        }
        if (cleanName.isNotEmpty()) {
            onLocalDisplayNameUpdated?.invoke(cleanName)
        }
        persistVault()
        scheduleCloudSettingsSync()
        showToast("Profile updated")
    }

    fun triggerManualCloudSync() = triggerManualCloudSyncImpl()

    fun deleteCloudSyncData(onDeleted: () -> Unit = {}) = deleteCloudSyncDataImpl(onDeleted)

    fun checkAppAndMirrorStatus() = checkAppAndMirrorStatusImpl()

    fun checkForAppUpdate(manual: Boolean = true): Boolean = checkForAppUpdateImpl(manual)

    fun downloadAndInstallAppUpdate(context: Context) = downloadAndInstallAppUpdateImpl(context)

    fun refreshInstallPermissionState(context: Context) = refreshInstallPermissionStateImpl(context)

    fun retryInstallDownloadedApk(context: Context) = retryInstallDownloadedApkImpl(context)

    fun cancelAppUpdateDownload() = cancelAppUpdateDownloadImpl()

    fun dismissAppUpdateBanner() {
        _uiState.update { cur ->
            cur.copy(appUpdateState = cur.appUpdateState.copy(dismissedBanner = true))
        }
    }

    internal fun computeAndPublishCacheBreakdown(appCtx: Context) = computeAndPublishCacheBreakdownImpl(appCtx)

    fun refreshCacheBreakdown(context: Context) {
        val appCtx = context.applicationContext
        viewModelScope.launch(Dispatchers.IO) {
            computeAndPublishCacheBreakdown(appCtx)
        }
    }

    fun clearVideoPrebufferCache(context: Context) = clearVideoPrebufferCacheImpl(context)

    fun clearSubtitleCache(context: Context) = clearSubtitleCacheImpl(context)

    fun importSubtitleFile(videoId: Int, epNum: Int, uri: android.net.Uri) =
        importSubtitleFileImpl(videoId, epNum, uri)

    fun setSubtitleTimingOffset(videoId: Int, epNum: Int, offsetMs: Long, persist: Boolean = true) =
        setSubtitleTimingOffsetImpl(videoId, epNum, offsetMs, persist)

    fun saveEditedSubtitles(
        videoId: Int,
        epNum: Int,
        editedTextsByIndex: Map<Int, String>,
        offsetMs: Long,
        onSaved: (() -> Unit)? = null
    ) = saveEditedSubtitlesImpl(videoId, epNum, editedTextsByIndex, offsetMs, onSaved)

    fun exportSubtitleFile(videoId: Int, epNum: Int, uri: android.net.Uri, asSrt: Boolean = false) =
        exportSubtitleFileImpl(
            videoId = videoId,
            epNum = epNum,
            uri = uri,
            format = if (asSrt) VoiceSubtitleEngine.SubtitleExportFormat.SRT else VoiceSubtitleEngine.SubtitleExportFormat.VTT
        )

    fun exportSubtitleFile(
        videoId: Int,
        epNum: Int,
        uri: android.net.Uri,
        format: VoiceSubtitleEngine.SubtitleExportFormat
    ) = exportSubtitleFileImpl(videoId, epNum, uri, format)

    fun shareEpisodeSubtitle(
        context: Context,
        videoId: Int,
        epNum: Int,
        format: VoiceSubtitleEngine.SubtitleExportFormat = VoiceSubtitleEngine.SubtitleExportFormat.ZIP
    ) = shareEpisodeSubtitleImpl(context, videoId, epNum, format)

    fun saveAndShareEditedSubtitles(
        context: Context,
        videoId: Int,
        epNum: Int,
        editedTextsByIndex: Map<Int, String>,
        offsetMs: Long,
        format: VoiceSubtitleEngine.SubtitleExportFormat = VoiceSubtitleEngine.SubtitleExportFormat.ZIP
    ) = saveAndShareEditedSubtitlesImpl(context, videoId, epNum, editedTextsByIndex, offsetMs, format)

    fun importSubtitlePack(uri: android.net.Uri) =
        importSubtitlePackImpl(uri)

    fun exportSubtitlePack(uri: android.net.Uri) =
        exportSubtitlePackImpl(uri)

    fun refreshPersonalBackupNow(showSuccessToast: Boolean = true) =
        refreshPersonalBackupNowImpl(showSuccessToast)

    fun sharePersonalCcPack(
        context: Context,
        target: com.aurastream.app.data.BackupShareTarget
    ) = sharePersonalCcPackImpl(context, target)

    fun oneTapRestorePersonalLibrary(onNeedZipPicker: () -> Unit = {}) =
        oneTapRestorePersonalLibraryImpl(onNeedZipPicker)

    fun clearCoverImageCache(context: Context) = clearCoverImageCacheImpl(context)

    fun clearApiMetadataCache(context: Context) = clearApiMetadataCacheImpl(context)

    fun runRamBoosterAndCachePurge(context: Context? = null) = runRamBoosterAndCachePurgeImpl(context)

    fun autoRecoverAndRefreshFeed() = autoRecoverAndRefreshFeedImpl()

    fun probeStreamingLines() = probeStreamingLinesImpl()

    fun switchToFastestMirror() {
        switchToFastestMirrorAndRetry(videoId = 0, epNum = 0)
    }

    fun switchToFastestMirrorAndRetry(videoId: Int, epNum: Int) =
        switchToFastestMirrorAndRetryImpl(videoId, epNum)

    fun selectBaseLine(url: String, silent: Boolean = false) = selectBaseLineImpl(url, silent)

    fun runNetworkDiagnostics() = runNetworkDiagnosticsImpl()

    companion object {
        private const val TAG = "AuraViewModel"
        internal const val ONBOARDING_PREFS = "aurastream_onboarding_v1"
        internal const val MAX_AUTO_DOWNLOAD_RETRIES = 5
        internal const val MAX_PARALLEL_DOWNLOADS = 2
        const val COMMUNITY_POST_VIDEO_ID_OFFSET = 900_000_000
        val hasActiveOrQueuedDownloads = AtomicBoolean(false)

        internal fun isGenericDramaTitle(title: String?): Boolean =
            AuraViewModelHelpers.isGenericDramaTitle(title)

        internal fun normalizeSeriesKey(title: String): String =
            AuraViewModelHelpers.normalizeSeriesKey(title)

        fun dedupeHomeFeedSeries(
            candidates: List<VideoCard>,
            existing: List<VideoCard> = emptyList()
        ): List<VideoCard> = AuraViewModelHelpers.dedupeHomeFeedSeries(candidates, existing)

        fun reconcileDownloadProgress(
            downloadedBytes: Long,
            totalBytes: Long,
            reportedPercent: Int
        ): Triple<Long, Long, Int> = AuraViewModelHelpers.reconcileDownloadProgress(
            downloadedBytes = downloadedBytes,
            totalBytes = totalBytes,
            reportedPercent = reportedPercent
        )

        internal fun formatFriendlyDownloadError(raw: String?): String =
            AuraViewModelHelpers.formatFriendlyDownloadError(raw)

        internal const val INBOUND_CLOUD_DEFER_WINDOW_MS: Long =
            AuraViewModelHelpers.INBOUND_CLOUD_DEFER_WINDOW_MS

        internal fun shouldDeferInboundCloudSettings(
            nowMs: Long,
            uploadActive: Boolean,
            lastLocalEditMs: Long,
            windowMs: Long = INBOUND_CLOUD_DEFER_WINDOW_MS
        ): Boolean = AuraViewModelHelpers.shouldDeferInboundCloudSettings(
            nowMs = nowMs,
            uploadActive = uploadActive,
            lastLocalEditMs = lastLocalEditMs,
            windowMs = windowMs
        )
    }
}

internal fun filterContextFeedPreservingEpisodes(
    screen: SubScreen.ContextFeed,
    prefs: FeedContentPreferences,
    excludeVideoId: Int? = null
): SubScreen.ContextFeed? {
    if (screen.offlineOnly) return screen
    val originalEpisodes = screen.fixedEpisodeNumbers
    val episodeQueuesByVideoId = if (originalEpisodes != null) {
        HashMap<Int, ArrayDeque<Int>>().also { map ->
            screen.items.forEachIndexed { idx, video ->
                val ep = originalEpisodes.getOrNull(idx) ?: screen.initialEpisode
                map.getOrPut(video.id) { ArrayDeque() }.addLast(ep)
            }
        }
    } else {
        null
    }
    val candidateVideos = if (excludeVideoId != null) {
        screen.items.filterNot { it.id == excludeVideoId }
    } else {
        screen.items
    }
    val filteredVideos = FeedContentFilter.applyToVideos(candidateVideos, prefs)
    if (filteredVideos.isEmpty()) return null
    val alignedEpisodes = episodeQueuesByVideoId?.let { queues ->
        filteredVideos.map { video ->
            val queue = queues[video.id]
            if (queue != null && queue.isNotEmpty()) queue.removeFirst() else screen.initialEpisode
        }
    }
    return screen.copy(
        items = filteredVideos,
        fixedEpisodeNumbers = alignedEpisodes,
        initialIndex = screen.initialIndex.coerceIn(0, filteredVideos.lastIndex)
    )
}
