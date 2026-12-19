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
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean

enum class PrimaryTab {
    HOME,
    SEARCH,
    CATEGORIES,
    PROFILE
}

enum class HomeFeedFilter(val label: String) {
    RECOMMEND("For You"),
    ORIGINAL("Originals"),
    HOT("Trending")
}

sealed interface SubScreen {
    data class Channel(val cate: String, val title: String) : SubScreen
    data class Rankings(val initialType: String = "hot") : SubScreen
    data object Topics : SubScreen
    data class TopicDetail(val topic: TopicCard) : SubScreen
    data object Tags : SubScreen
    data class TagDetail(val tag: TagItem) : SubScreen
    data object CommunityPosts : SubScreen
    data class PostDetail(val post: PostItem) : SubScreen
    data object Settings : SubScreen
    data class Downloads(val initialTab: Int = 0) : SubScreen
    data class ProfileCollection(val section: String) : SubScreen
    data class CreatorProfile(val author: Author) : SubScreen
    data class ContextFeed(
        val title: String,
        val items: List<VideoCard>,
        val initialIndex: Int = 0,
        val initialEpisode: Int = 1,
        val fixedEpisodeNumbers: List<Int>? = null,
        val offlineOnly: Boolean = false,
        val sessionId: String = java.util.UUID.randomUUID().toString()
    ) : SubScreen
}

data class AuraUiState(
    val activeTab: PrimaryTab = PrimaryTab.HOME,
    val subScreenStack: List<SubScreen> = emptyList(),
    val homeFilter: HomeFeedFilter = HomeFeedFilter.RECOMMEND,
    val isLoadingFeed: Boolean = true,
    val isRefreshingHome: Boolean = false,
    val isLoadingMoreFeed: Boolean = false,
    val homePage: Int = 1,
    val hasMoreHome: Boolean = true,
    val homeRefreshNonce: Int = 0,
    val feedError: String? = null,
    val homeLoadMoreError: String? = null,
    val homeCatalog: List<VideoCard> = emptyList(),
    val shortDramas: List<VideoCard> = emptyList(),
    val animeDramas: List<VideoCard> = emptyList(),
    val channelVideos: Map<String, List<VideoCard>> = emptyMap(),
    val channelSortByCate: Map<String, String> = emptyMap(),
    val channelPageByCate: Map<String, Int> = emptyMap(),
    val channelHasMoreByCate: Map<String, Boolean> = emptyMap(),
    val isLoadingChannel: Boolean = false,
    val isLoadingMoreChannel: Boolean = false,
    val topicVideos: Map<String, List<VideoCard>> = emptyMap(),
    val tagVideos: Map<String, List<VideoCard>> = emptyMap(),
    val tagPageBySlug: Map<String, Int> = emptyMap(),
    val tagHasMoreBySlug: Map<String, Boolean> = emptyMap(),
    val isLoadingMoreTag: Boolean = false,
    val creatorVideos: Map<String, List<VideoCard>> = emptyMap(),
    val creatorPosts: Map<String, List<PostItem>> = emptyMap(),
    val isLoadingCreator: Boolean = false,
    val isRefreshingSubScreen: Boolean = false,
    val knownVideos: Map<Int, VideoCard> = emptyMap(),
    val currentHomeIndex: Int = 0,
    val activeEpisodeByVideo: Map<Int, Int> = emptyMap(),
    val detailCache: Map<Int, Detail> = emptyMap(),
    val playInfoCache: Map<String, PlayInfo> = emptyMap(),
    val playErrorByKey: Map<String, String> = emptyMap(),
    val commentsByVideo: Map<Int, List<CommentItem>> = emptyMap(),
    val relatedByVideo: Map<Int, List<VideoCard>> = emptyMap(),
    val loadingRelatedVideoIds: Set<Int> = emptySet(),
    val hotSearches: List<HotSearchVideo> = emptyList(),
    val searchKeywords: List<String> = emptyList(),
    val searchQuery: String = "",
    val searchResults: List<VideoCard> = emptyList(),
    val searchPostResults: List<PostItem> = emptyList(),
    val isSearching: Boolean = false,
    val searchVideoPage: Int = 1,
    val hasMoreSearchVideos: Boolean = false,
    val isLoadingMoreSearchVideos: Boolean = false,
    val searchPostPage: Int = 1,
    val hasMoreSearchPosts: Boolean = false,
    val isLoadingMoreSearchPosts: Boolean = false,
    val rankingType: String = "hot",
    val rankingItems: List<RankItem> = emptyList(),
    val topics: List<TopicCard> = emptyList(),
    val tagGroups: List<TagGroup> = emptyList(),
    val communityPosts: List<PostItem> = emptyList(),
    val postDetailCache: Map<Int, PostItem> = emptyMap(),
    val communityPage: Int = 1,
    val hasMoreCommunity: Boolean = true,
    val isLoadingMoreCommunity: Boolean = false,
    val likes: Set<Int> = emptySet(),
    val favs: Set<Int> = emptySet(),
    val watchLater: Set<Int> = emptySet(),
    val follows: Set<Int> = emptySet(),
    val history: List<WatchProgress> = emptyList(),
    val searchHist: List<String> = emptyList(),
    val offlineEpisodes: List<OfflineEpisode> = emptyList(),
    val verifiedOfflineKeys: Set<Pair<Int, Int>> = emptySet(),
    val activeDownloads: Map<String, ActiveDownload> = emptyMap(),
    val themePreference: ThemePreference = ThemePreference.LIGHT,
    val accentColor: AccentColor = AccentColor.BLUE,
    val muteOnStartup: Boolean = false,
    val isMuted: Boolean = false,
    val playbackSpeed: Float = 1.0f,
    val playbackLocked: Boolean = false,
    val sleepTimerRemainingSec: Int = 0,
    val sleepTimerTriggeredCount: Int = 0,
    val swipeEp: Boolean = true,
    val stopAfterOneEp: Boolean = false,
    val loopSingleEpisode: Boolean = false,
    val preferHevc: Boolean = true,
    val autoLine: Boolean = true,
    val wifiTurboMode: Boolean = true,
    val wifiMetrics: WifiLinkMetrics = WifiLinkMetrics(),
    val strictSecurity: Boolean = false,
    val proxyMode: ProxyMode = ProxyMode.SYSTEM,
    val customProxyUrl: String = "",
    val downloadQuality: DownloadQuality = DownloadQuality.AUTO,
    val streamQualityMode: StreamQualityMode = StreamQualityMode.AUTO,
    val videoScaleMode: VideoScaleMode = VideoScaleMode.SHORTS,
    val isRefreshingCatalog: Boolean = false,
    val isLoadingShortDramas: Boolean = false,
    val isLoadingAnimeDramas: Boolean = false,
    val wifiOnlyDownload: Boolean = false,
    val autoDownloadNext: Boolean = false,
    val autoDeleteWatched: Boolean = false,
    val fullEpisodePreCache: Boolean = true,
    val nextEpisodePreload: Boolean = true,
    val autoSkipIntroSec: Int = 0,
    val systemHealthReport: SystemHealthReport? = null,
    val isRunningSystemHealthCheck: Boolean = false,
    val userProfile: UserProfile? = null,
    val authMode: AuthMode = AuthMode.GUEST,
    val accountEmail: String? = null,
    val baseLineUrl: String = AuraApiClient.DEFAULT_BASE_URL,
    val lineProbes: List<LineProbeResult> = emptyList(),
    val isProbingLines: Boolean = false,
    val netDiagReport: NetDiagReport? = null,
    val isRunningDiag: Boolean = false,
    val ramCacheFreedMb: Float = 0f,
    val cacheBreakdown: CacheBreakdown = CacheBreakdown(),
    val isDownloadQueuePaused: Boolean = false,
    val manualDownloadRequestCount: Int = 0,
    val episodeReminders: List<EpisodeReminder> = emptyList(),
    val episodeReleaseNotificationsEnabled: Boolean = true,
    val pictureInPictureEnabled: Boolean = true,
    val ccEnabled: Boolean = true,
    val ccTextSize: CcTextSize = CcTextSize.MEDIUM,
    val ccStyle: CcStyle = CcStyle.STUDIO,
    val ccPosX: Float = VoiceSubtitleEngine.DEFAULT_CC_POS_X,
    val ccPosY: Float = VoiceSubtitleEngine.DEFAULT_CC_POS_Y,
    val subtitleTracks: Map<String, EpisodeSubtitleTrack> = emptyMap(),
    val fullCachedEpisodeKeys: Set<String> = emptySet(),
    val isCheckingEpisodeReminders: Boolean = false,
    val lastEpisodeReminderCheckAt: Long = 0L,
    val reminderOptInRequestCount: Int = 0,
    val showApiKeyOnboardingSheet: Boolean = false,
    val isVerifyingNewApiKeys: Boolean = false,
    val lastApiKeyVerifyError: String? = null,
    val isCloudSyncActive: Boolean = false,
    val appUpdateState: AppUpdateState = AppUpdateState(),
    val toastMessage: String? = null
)

data class CacheBreakdown(
    val videoPrebufferBytes: Long = 0L,
    val videoPrebufferCapBytes: Long = 512L * 1024L * 1024L,
    val subtitleCacheBytes: Long = 0L,
    val subtitleCacheCount: Int = 0,
    val coverImageBytes: Long = 0L,
    val apiCacheEntries: Int = 0,
    val offlineDownloadsBytes: Long = 0L,
    val freeStorageBytes: Long = -1L
)

class AuraViewModel(
    private val repository: AuraRepository,
    private val authMode: AuthMode = AuthMode.GUEST,
    private val accountDisplayName: String = "",
    private val accountEmail: String? = null,
    private val onLocalDisplayNameUpdated: ((String) -> Unit)? = null,
    private val firebaseUid: String? = null
) : ViewModel() {

    private val api get() = repository.api

    private val _uiState = MutableStateFlow(AuraUiState())
    val uiState: StateFlow<AuraUiState> = _uiState.asStateFlow()

    private val downloadSchedulerLock = Any()
    private val downloadJobs = ConcurrentHashMap<String, Job>()
    private val pausedDownloadKeys: MutableSet<String> = ConcurrentHashMap.newKeySet()
    private val pendingQualityByKey: MutableMap<String, DownloadQuality> = ConcurrentHashMap()
    private val autoQueuedNextKeys: MutableSet<String> = ConcurrentHashMap.newKeySet()
    private val retryAttemptByKey = ConcurrentHashMap<String, Int>()
    private val retryCooldownUntilMs = ConcurrentHashMap<String, Long>()
    private val retryWakeJobs = ConcurrentHashMap<String, Job>()
    private val lastWorkerProgressMs = ConcurrentHashMap<String, Pair<Long, Long>>()
    private val monotonicOriginNs: Long = System.nanoTime()
    private fun monotonicClockMs(): Long =
        ((System.nanoTime() - monotonicOriginNs) / 1_000_000L).coerceAtLeast(0L) + 1L
    private val prefetchingPlayInfoKeys: MutableSet<String> = ConcurrentHashMap.newKeySet()
    private val fetchingCoverMetaIds: MutableSet<Int> = ConcurrentHashMap.newKeySet()
    private val networkWakeFlow = MutableSharedFlow<Unit>(extraBufferCapacity = 16)
    private var lastProgressSyncMs = 0L
    private var lastProgressSyncKey = ""
    private var sleepTimerJob: Job? = null
    private var toastJob: Job? = null
    private var localSaveJob: Job? = null
    private val localSaveRevision = java.util.concurrent.atomic.AtomicLong(0L)
    private val localPersistMutex = Mutex()
    private var searchJob: Job? = null
    private var searchLoadMoreJob: Job? = null
    private var searchPostLoadMoreJob: Job? = null
    private var channelLoadJob: Job? = null
    private var channelLoadMoreJob: Job? = null
    private var tagLoadJob: Job? = null
    private var tagLoadMoreJob: Job? = null
    private var topicLoadJob: Job? = null
    private var creatorLoadJob: Job? = null
    private var communityRefreshJob: Job? = null
    private var rankingJob: Job? = null
    private var homeFeedJob: Job? = null
    private var homeLoadMoreJob: Job? = null
    private var appUpdateCheckJob: Job? = null
    private var appUpdateDownloadJob: Job? = null
    private var prebufferJob: Job? = null
    private var fullCacheJob: Job? = null
    private var batchOfflineCcJob: Job? = null
    private val subtitleJobs = ConcurrentHashMap<String, Job>()
    private val subtitleJobUrls = ConcurrentHashMap<String, String>()
    private var networkObserverJob: Job? = null
    private var downloadWatchdogJob: Job? = null
    private var episodeReminderCheckJob: Job? = null
    private var lastAutoReminderCheckMs: Long = 0L
    private var userExplicitlyChangedThemeInSession: Boolean = false
    private val recentlyShownHomeIds = LinkedHashSet<Int>()
    private var homeConsecutiveEmptyPages = 0
    private var homeFallbackCursor = 0
    private val channelConsecutiveEmptyByCate = ConcurrentHashMap<String, Int>()
    private var communityConsecutiveEmpty = 0
    private val tagConsecutiveEmptyBySlug = ConcurrentHashMap<String, Int>()
    private var lastRandomDiscoveryPage = 1
    private val sessionRng = kotlin.random.Random(System.currentTimeMillis())
    private var cloudSyncRepo: CloudUserSyncRepository? = null
    private var cloudSyncInitJob: Job? = null
    private var cloudSettingsJob: Job? = null
    private var cloudApiKeysJob: Job? = null
    private var cloudSettingsUploadJob: Job? = null
    @Volatile
    private var activeFirebaseUid: String? = firebaseUid?.takeIf { it.isNotBlank() }
    @Volatile
    private var suppressCloudUpload: Boolean = false
    @Volatile
    private var onboardingCompletedLocal: Boolean = true
    private val onboardingSeenKey: String
        get() = "onboarding_seen_${repository.activeAccountKey.ifBlank { "default" }}"

    init {
        val vault = runCatching { repository.loadVaultState(verifyOfflineFiles = false) }
            .getOrElse { com.aurastream.app.data.PersistedVaultState() }
        val defaultLabel = when (authMode) {
            AuthMode.GOOGLE -> accountEmail?.substringBefore("@")?.ifBlank { null } ?: "Google Member"
            AuthMode.EMAIL -> accountEmail?.substringBefore("@")?.ifBlank { null } ?: "Email Member"
            AuthMode.GUEST -> "Guest Viewer"
        }
        val resolvedName = accountDisplayName.ifBlank {
            vault.userProfile?.nickname?.ifBlank { null } ?: defaultLabel
        }
        val resolvedSign = when (authMode) {
            AuthMode.GOOGLE -> "Google Account · Auto Cloud Sync"
            AuthMode.EMAIL -> "Email Account · Signed In on Device"
            AuthMode.GUEST -> "Guest Mode · Local Only"
        }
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
            id = ((accountEmail ?: authMode.name).hashCode() and 0x7FFFFFFF),
            username = accountEmail?.substringBefore("@") ?: vault.userProfile?.username ?: authMode.name.lowercase(),
            nickname = resolvedName,
            avatar = savedAvatar,
            avatarColor = savedAvatarColor,
            sign = resolvedSign,
            desc = initialBio,
            userType = authMode.name.lowercase()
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
            if (!isSyntheticKey && !alreadySeen && GeminiApiKeyPool.stateFlow.value.keys.isEmpty()) {
                _uiState.update { it.copy(showApiKeyOnboardingSheet = true) }
            }
            val initialUid = activeFirebaseUid
            if (authMode == AuthMode.GOOGLE && !initialUid.isNullOrBlank()) {
                startCloudSyncIfAuthenticated(appCtx, initialUid)
            }
        }
        viewModelScope.launch(Dispatchers.Default) {
            DramaTranslator.translationUpdates.collect { delta ->
                applyTranslationDelta(delta)
            }
        }

        val validOffline = vault.offlineEpisodes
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
                    waitingReason = null,
                    failedReason = task.failedReason,
                    isActivelyDownloading = false
                )
                restoredActive[taskKey] = restoredItem
            }
        }

        _uiState.update {
            it.copy(
                likes = vault.likes,
                favs = vault.favs,
                watchLater = vault.watchLater,
                follows = vault.follows,
                history = normalizedHistory,
                searchHist = vault.searchHist.distinctBy { q -> q.lowercase() },
                offlineEpisodes = validOffline,
                verifiedOfflineKeys = validOffline.map { ep -> ep.videoId to ep.epNum }.toSet(),
                activeDownloads = restoredActive,
                isDownloadQueuePaused = restoredActive.isNotEmpty() && restoredActive.values.all { d -> d.paused },
                themePreference = runCatching { ThemePreference.valueOf(vault.themePreference) }.getOrDefault(ThemePreference.LIGHT),
                accentColor = runCatching { AccentColor.valueOf(vault.accentColor) }.getOrDefault(AccentColor.BLUE),
                muteOnStartup = vault.muteOnStartup,
                isMuted = vault.muteOnStartup,
                swipeEp = vault.swipeEp,
                stopAfterOneEp = vault.stopAfterOneEp,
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
                baseLineUrl = api.currentBase,
                episodeReminders = sortEpisodeReminders(vault.episodeReminders),
                episodeReleaseNotificationsEnabled = vault.episodeReleaseNotificationsEnabled,
                pictureInPictureEnabled = vault.pictureInPictureEnabled,
                ccEnabled = vault.ccEnabled,
                ccTextSize = runCatching { CcTextSize.valueOf(vault.ccTextSize) }.getOrDefault(CcTextSize.MEDIUM),
                ccStyle = runCatching { CcStyle.valueOf(vault.ccStyle) }.getOrDefault(CcStyle.STUDIO),
                ccPosX = VoiceSubtitleEngine.clampCcPosition(vault.ccPosX, vault.ccPosY).first,
                ccPosY = VoiceSubtitleEngine.clampCcPosition(vault.ccPosX, vault.ccPosY).second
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
                val liveKeys = initialActiveKeys +
                    liveState.offlineEpisodes.map { "${it.videoId}:${it.epNum}" } +
                    liveState.activeDownloads.keys
                mediaRoot.listFiles()?.forEach { child ->
                    if (child.isDirectory) {
                        val m = regex.matchEntire(child.name) ?: return@forEach
                        val folderKey = "${m.groupValues[1]}:${m.groupValues[2]}"
                        if (!liveKeys.contains(folderKey)) {
                            child.deleteRecursively()
                        }
                    }
                }
            }
            repository.appContext?.let { appCtx ->
                EpisodeAudioExtractor.cleanupStaleTempFiles(appCtx)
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
                val prunedAny = verified.size < startupKeys.size
                var ccFlagUpdated = false
                _uiState.update { state ->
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
                        val actualCc = subtitleFlagsByKey[ep.videoId to ep.epNum]
                        if (actualCc != null && actualCc != ep.hasOfflineSubtitles) {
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
            }
        }

        bootstrapUpstreamData()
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
                if (prev != null) {
                    val internetReturned = !prev.isConnected && current.isConnected
                    val wifiReturnedForWifiOnly = !prev.isWifi && current.isWifi && _uiState.value.wifiOnlyDownload
                    if (internetReturned || wifiReturnedForWifiOnly) {
                        autoRetryFailedDownloadsOnNetworkRestore()
                    }
                    if (internetReturned) {
                        AesImageDecryptor.clearFailedUrls()
                        val snap = _uiState.value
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

    private fun syncBackgroundServiceNotification(state: AuraUiState = _uiState.value) {
        val hasRunnable = !state.isDownloadQueuePaused && state.activeDownloads.values.any {
            !it.paused && !pausedDownloadKeys.contains(it.key) && it.failedReason == null
        }
        hasActiveOrQueuedDownloads.set(hasRunnable)
        repository.syncDownloadNotification(state.activeDownloads)
        if (hasRunnable) {
            ensureDownloadWatchdogRunning()
        }
    }

    private fun ensureDownloadWatchdogRunning() {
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
                                val isDownloading = item.isActivelyDownloading && item.waitingReason == null
                                if (!isDownloading) {
                                    lastWorkerProgressMs.remove(item.key)
                                    continue
                                }
                                val prev = lastWorkerProgressMs[item.key]
                                if (prev == null || item.downloadedBytes > prev.first) {
                                    lastWorkerProgressMs[item.key] = item.downloadedBytes to nowMs
                                } else if ((nowMs - prev.second) >= 45_000L) {
                                    lastWorkerProgressMs[item.key] = item.downloadedBytes to nowMs
                                    synchronized(downloadSchedulerLock) {
                                        downloadJobs.remove(item.key)
                                    }?.let { job ->
                                        stalledJobs.add(job)
                                        stalledKeys.add(item.key)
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

    fun onAppEnteringBackground() {
        val snap = _uiState.value
        val hasRunnable = !snap.isDownloadQueuePaused && snap.activeDownloads.values.any {
            !it.paused && !pausedDownloadKeys.contains(it.key) && it.failedReason == null
        }
        hasActiveOrQueuedDownloads.set(hasRunnable)
        if (hasRunnable || snap.activeDownloads.isNotEmpty()) {
            saveLocalOnly()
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

    private fun bootstrapUpstreamData() {
        // Start Home feed and discovery metadata immediately so carousels never swap cards after startup
        refreshHomeFeed()
        loadDiscoveryMetadata()
        val isLoopback = api.currentBase.contains("127.0.0.1") || api.currentBase.contains("localhost")
        if (!isLoopback) {
            viewModelScope.launch(Dispatchers.IO) {
                launch { api.discoverMirrors() }
                delay(2000)
                if (repository.isNetworkAvailable()) {
                    launch { checkForAppUpdate(manual = false) }
                    if (_uiState.value.episodeReminders.isNotEmpty()) {
                        launch { checkEpisodeReminders(manual = false) }
                    }
                }
            }
        }
    }

    fun prepareForSignOut() {
        cloudSyncInitJob?.cancel()
        cloudSyncInitJob = null
        cloudSettingsJob?.cancel()
        cloudSettingsJob = null
        cloudApiKeysJob?.cancel()
        cloudApiKeysJob = null
        cloudSettingsUploadJob?.cancel()
        cloudSettingsUploadJob = null
        cloudSyncRepo = null
        _uiState.update { it.copy(isCloudSyncActive = false) }
        runCatching { repository.saveVaultState(buildPersistedState()) }
    }

    override fun onCleared() {
        super.onCleared()
        hasActiveOrQueuedDownloads.set(false)
        cloudSyncInitJob?.cancel()
        cloudSyncInitJob = null
        cloudSettingsJob?.cancel()
        cloudSettingsJob = null
        cloudApiKeysJob?.cancel()
        cloudApiKeysJob = null
        cloudSettingsUploadJob?.cancel()
        cloudSettingsUploadJob = null
        cloudSyncRepo = null
        downloadWatchdogJob?.cancel()
        downloadWatchdogJob = null
        lastWorkerProgressMs.clear()
        localSaveJob?.cancel()
        localSaveJob = null
        runCatching { repository.saveVaultState(buildPersistedState()) }
        runCatching { repository.syncDownloadNotification(emptyMap()) }
        AuraApiClient.isLivePlaybackActive = false
        runCatching { WifiTurboController.release() }
        val jobsToCancel = synchronized(downloadSchedulerLock) {
            downloadJobs.values.toList().also { downloadJobs.clear() }
        }
        jobsToCancel.forEach { it.cancel() }
        retryWakeJobs.values.forEach { it.cancel() }
        retryWakeJobs.clear()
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
        rankingJob?.cancel()
        homeFeedJob?.cancel()
        homeLoadMoreJob?.cancel()
        appUpdateCheckJob?.cancel()
        appUpdateDownloadJob?.cancel()
        prebufferJob?.cancel()
        fullCacheJob?.cancel()
        batchOfflineCcJob?.cancel()
        subtitleJobs.values.forEach { it.cancel() }
        subtitleJobs.clear()
        subtitleJobUrls.clear()
        networkObserverJob?.cancel()
        episodeReminderCheckJob?.cancel()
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
            ccTextSize = s.ccTextSize.name,
            ccStyle = s.ccStyle.name,
            ccPosX = s.ccPosX,
            ccPosY = s.ccPosY
        )
    }

    private fun saveLocalOnly() {
        val rev = localSaveRevision.incrementAndGet()
        val autoLineNow = _uiState.value.autoLine
        api.autoLineFailover = autoLineNow
        localSaveJob?.cancel()
        localSaveJob = viewModelScope.launch(Dispatchers.IO) {
            delay(80)
            localPersistMutex.withLock {
                if (rev != localSaveRevision.get()) return@withLock
                currentCoroutineContext().ensureActive()
                val persisted = buildPersistedState()
                if (rev != localSaveRevision.get()) return@withLock
                runCatching { repository.saveVaultState(persisted) }
            }
        }
    }

    private fun persistVault() {
        saveLocalOnly()
    }

    private fun markOnboardingSeenLocally(appCtx: Context) {
        onboardingCompletedLocal = true
        runCatching {
            appCtx.applicationContext
                .getSharedPreferences(ONBOARDING_PREFS, Context.MODE_PRIVATE)
                .edit()
                .putBoolean(onboardingSeenKey, true)
                .apply()
        }
    }

    fun openApiKeyOnboarding() {
        _uiState.update { it.copy(showApiKeyOnboardingSheet = true, lastApiKeyVerifyError = null) }
    }

    fun dismissApiKeyOnboarding() {
        repository.appContext?.let { markOnboardingSeenLocally(it) }
        _uiState.update { it.copy(showApiKeyOnboardingSheet = false, lastApiKeyVerifyError = null) }
        scheduleCloudSettingsSync()
    }

    private fun buildCloudSettingsSnapshot(uid: String): CloudUserSettings {
        val st = _uiState.value
        val routing = GeminiApiKeyPool.stateFlow.value.routingMode.name
        return CloudUserSettings(
            uid = uid,
            email = accountEmail.orEmpty(),
            displayName = st.userProfile?.nickname.orEmpty().ifBlank { accountDisplayName },
            routingMode = routing,
            ccEnabled = st.ccEnabled,
            ccTextSize = st.ccTextSize.name,
            ccStyle = st.ccStyle.name,
            ccPosX = st.ccPosX.toDouble(),
            ccPosY = st.ccPosY.toDouble(),
            playbackSpeed = st.playbackSpeed.toDouble(),
            streamQualityMode = st.streamQualityMode.name,
            downloadQuality = st.downloadQuality.name,
            themePreference = st.themePreference.name,
            accentColor = st.accentColor.name,
            autoSkipIntroSec = st.autoSkipIntroSec,
            fullEpisodePreCache = st.fullEpisodePreCache,
            nextEpisodePreload = st.nextEpisodePreload,
            stopAfterOneEp = st.stopAfterOneEp,
            loopSingleEpisode = st.loopSingleEpisode,
            muteOnStartup = st.muteOnStartup,
            pictureInPictureEnabled = st.pictureInPictureEnabled,
            wifiOnlyDownload = st.wifiOnlyDownload,
            autoDownloadNext = st.autoDownloadNext,
            autoDeleteWatched = st.autoDeleteWatched,
            videoScaleMode = st.videoScaleMode.name,
            onboardingCompleted = onboardingCompletedLocal
        )
    }

    fun attachFirebaseUidIfNeeded(uid: String) {
        val cleanUid = uid.trim()
        if (cleanUid.isEmpty() || authMode != AuthMode.GOOGLE) return
        if (activeFirebaseUid == cleanUid && _uiState.value.isCloudSyncActive) return
        activeFirebaseUid = cleanUid
        val appCtx = repository.appContext ?: return
        startCloudSyncIfAuthenticated(appCtx, cleanUid)
    }

    private fun scheduleCloudSettingsSync() {
        if (suppressCloudUpload) return
        val uid = activeFirebaseUid?.takeIf { authMode == AuthMode.GOOGLE && it.isNotBlank() } ?: return
        val repo = cloudSyncRepo ?: return
        cloudSettingsUploadJob?.cancel()
        cloudSettingsUploadJob = viewModelScope.launch {
            delay(450L)
            repo.saveUserSettings(uid, buildCloudSettingsSnapshot(uid))
        }
    }

    private fun applyCloudUserSettings(appCtx: Context, cloud: CloudUserSettings) {
        suppressCloudUpload = true
        try {
            val (safeX, safeY) = VoiceSubtitleEngine.clampCcPosition(
                cloud.ccPosX.toFloat(),
                cloud.ccPosY.toFloat()
            )
            val parsedRouting = runCatching { ApiKeyRoutingMode.valueOf(cloud.routingMode) }.getOrNull()
            if (parsedRouting != null && GeminiApiKeyPool.stateFlow.value.routingMode != parsedRouting) {
                GeminiApiKeyPool.setRoutingMode(appCtx, parsedRouting)
            }
            if (cloud.onboardingCompleted) {
                markOnboardingSeenLocally(appCtx)
            }
            _uiState.update { st ->
                val resolvedSpeed = cloud.playbackSpeed.toFloat().coerceIn(0.5f, 3.0f)
                val resolvedScale = runCatching { VideoScaleMode.valueOf(cloud.videoScaleMode) }
                    .getOrDefault(st.videoScaleMode)
                val resolvedCcSize = runCatching { CcTextSize.valueOf(cloud.ccTextSize) }
                    .getOrDefault(st.ccTextSize)
                val resolvedCcStyle = runCatching { CcStyle.valueOf(cloud.ccStyle) }
                    .getOrDefault(st.ccStyle)
                val resolvedTheme = runCatching { ThemePreference.valueOf(cloud.themePreference) }
                    .getOrDefault(st.themePreference)
                val resolvedAccent = runCatching { AccentColor.valueOf(cloud.accentColor) }
                    .getOrDefault(st.accentColor)
                val resolvedStreamQ = runCatching { StreamQualityMode.valueOf(cloud.streamQualityMode) }
                    .getOrDefault(st.streamQualityMode)
                val resolvedDownQ = runCatching { DownloadQuality.valueOf(cloud.downloadQuality) }
                    .getOrDefault(st.downloadQuality)
                val preferHevcNow = when (resolvedStreamQ) {
                    StreamQualityMode.HIGH -> true
                    StreamQualityMode.DATA_SAVER -> false
                    StreamQualityMode.AUTO -> st.preferHevc
                }
                api.preferHevc = preferHevcNow
                st.copy(
                    ccEnabled = cloud.ccEnabled,
                    ccTextSize = resolvedCcSize,
                    ccStyle = resolvedCcStyle,
                    ccPosX = safeX,
                    ccPosY = safeY,
                    playbackSpeed = resolvedSpeed,
                    streamQualityMode = resolvedStreamQ,
                    preferHevc = preferHevcNow,
                    downloadQuality = resolvedDownQ,
                    themePreference = resolvedTheme,
                    accentColor = resolvedAccent,
                    autoSkipIntroSec = cloud.autoSkipIntroSec.coerceIn(0, 90),
                    fullEpisodePreCache = cloud.fullEpisodePreCache,
                    nextEpisodePreload = cloud.nextEpisodePreload,
                    stopAfterOneEp = cloud.stopAfterOneEp,
                    loopSingleEpisode = cloud.loopSingleEpisode,
                    muteOnStartup = cloud.muteOnStartup,
                    pictureInPictureEnabled = cloud.pictureInPictureEnabled,
                    wifiOnlyDownload = cloud.wifiOnlyDownload,
                    autoDownloadNext = cloud.autoDownloadNext,
                    autoDeleteWatched = cloud.autoDeleteWatched,
                    videoScaleMode = resolvedScale,
                    showApiKeyOnboardingSheet = if (cloud.onboardingCompleted) false else st.showApiKeyOnboardingSheet
                )
            }
            saveLocalOnly()
        } finally {
            suppressCloudUpload = false
        }
    }

    private fun startCloudSyncIfAuthenticated(appCtx: Context, uid: String) {
        cloudSyncInitJob?.cancel()
        cloudSettingsJob?.cancel()
        cloudApiKeysJob?.cancel()
        cloudSyncInitJob = viewModelScope.launch(Dispatchers.IO) {
            val repo = runCatching { CloudUserSyncRepository(appCtx) }.getOrNull() ?: return@launch
            if (activeFirebaseUid != uid || authMode != AuthMode.GOOGLE) return@launch
            cloudSyncRepo = repo
            _uiState.update { it.copy(isCloudSyncActive = true) }

            var cloudReportedOnboardingDone = false
            cloudSettingsJob?.cancel()
            cloudSettingsJob = viewModelScope.launch {
            var seededInitial = false
            repo.observeUserSettings(uid).collect { result ->
                result.onSuccess { cloud ->
                    if (!_uiState.value.isCloudSyncActive) {
                        _uiState.update { it.copy(isCloudSyncActive = true) }
                    }
                    if (cloud == null) {
                        if (!seededInitial) {
                            seededInitial = true
                            repo.saveUserSettings(uid, buildCloudSettingsSnapshot(uid))
                        }
                    } else {
                        seededInitial = true
                        cloudReportedOnboardingDone = cloud.onboardingCompleted
                        applyCloudUserSettings(appCtx, cloud)
                    }
                }.onFailure { err ->
                    val code = (err as? com.google.firebase.firestore.FirebaseFirestoreException)?.code
                    if (code == com.google.firebase.firestore.FirebaseFirestoreException.Code.PERMISSION_DENIED ||
                        code == com.google.firebase.firestore.FirebaseFirestoreException.Code.UNAUTHENTICATED
                    ) {
                        _uiState.update { it.copy(isCloudSyncActive = false) }
                    }
                }
            }
        }

        cloudApiKeysJob?.cancel()
        cloudApiKeysJob = viewModelScope.launch {
            var uploadedLocalOnConnect = false
            repo.observeSyncedApiKeys(uid).collect { result ->
                result.onSuccess { restoredKeys ->
                    if (restoredKeys.isNotEmpty()) {
                        val importedCount = withContext(Dispatchers.IO) {
                            GeminiApiKeyPool.importKeysFromCloud(appCtx, restoredKeys)
                        }
                        val markedNewlyCompleted = !onboardingCompletedLocal
                        if (markedNewlyCompleted) {
                            markOnboardingSeenLocally(appCtx)
                        }
                        if (markedNewlyCompleted || !cloudReportedOnboardingDone) {
                            scheduleCloudSettingsSync()
                        }
                        if (_uiState.value.showApiKeyOnboardingSheet) {
                            _uiState.update { it.copy(showApiKeyOnboardingSheet = false, lastApiKeyVerifyError = null) }
                        }
                        if (importedCount > 0) {
                            clearErrorOnlySubtitleTracks()
                            showToast("Restored $importedCount API ${if (importedCount == 1) "key" else "keys"} from cloud")
                            withContext(Dispatchers.IO) {
                                GeminiApiKeyPool.testAllKeys()
                            }
                        }
                    }
                    if (!uploadedLocalOnConnect) {
                        uploadedLocalOnConnect = true
                        val cloudFingerprints = restoredKeys.map { it.keyFingerprint }.toSet()
                        val localExport = withContext(Dispatchers.IO) {
                            GeminiApiKeyPool.exportKeysForCloudSync()
                        }
                        localExport.filterNot { it.keyFingerprint in cloudFingerprints }.forEach { localKey ->
                            repo.upsertSyncedApiKey(uid, localKey)
                        }
                    }
                }
            }
        }
        }
    }

    private fun syncAllLocalKeysToCloudIfSignedIn() {
        val uid = activeFirebaseUid?.takeIf { authMode == AuthMode.GOOGLE && it.isNotBlank() } ?: return
        val repo = cloudSyncRepo ?: return
        viewModelScope.launch {
            val exported = withContext(Dispatchers.IO) {
                GeminiApiKeyPool.exportKeysForCloudSync()
            }
            exported.forEach { item ->
                repo.upsertSyncedApiKey(uid, item)
            }
        }
    }

    private fun indexVideos(videos: List<VideoCard>) {
        if (videos.isEmpty()) return
        _uiState.update { state ->
            var changed = false
            val merged = LinkedHashMap<Int, VideoCard>(state.knownVideos.size + videos.size)
            merged.putAll(state.knownVideos)
            videos.forEach { card ->
                val existing = merged[card.id]
                if (existing != card) {
                    val resolvedCard = if (existing != null) {
                        val resolvedTitle = when {
                            card.title.isNotBlank() && !isGenericDramaTitle(card.title) -> card.title
                            existing.title.isNotBlank() && !isGenericDramaTitle(existing.title) -> existing.title
                            else -> card.title.ifBlank { existing.title }
                        }
                        card.copy(
                            title = resolvedTitle,
                            cover = card.cover.ifBlank { existing.cover },
                            description = card.description.ifBlank { existing.description },
                            tags = card.tags.ifEmpty { existing.tags },
                            score = if (card.score > 0.0) card.score else existing.score,
                            episodeCount = maxOf(card.episodeCount, existing.episodeCount),
                            totalEpisodes = maxOf(card.totalEpisodes, existing.totalEpisodes),
                            isFinished = card.isFinished || existing.isFinished
                        )
                    } else {
                        card
                    }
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
                        32
                )
                pinned.addAll(state.favs)
                pinned.addAll(state.watchLater)
                state.history.forEach { pinned.add(it.id) }
                state.offlineEpisodes.forEach { pinned.add(it.videoId) }
                state.episodeReminders.forEach { pinned.add(it.videoId) }
                state.homeCatalog.forEach { pinned.add(it.id) }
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
                loadTagVideos(screen.tag.slug)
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
        if (!repository.isNetworkAvailable() && listContext.size <= 1 && playableOfflineEps.isNotEmpty()) {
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
        if (!hasVerifiedOffline && repository.isNetworkAvailable()) {
            ensureVideoDetailLoaded(enrichedCard.id, safeEp)
        }
        com.aurastream.app.data.AuraAdsManager.onVideoWatchRequested()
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

    private fun mixHomeDiscoveryOrder(
        candidates: List<VideoCard>,
        snap: AuraUiState,
        filter: HomeFeedFilter,
        shufflePool: Boolean
    ): List<VideoCard> {
        val unique = candidates.distinctBy { it.id }
        if (unique.isEmpty()) return emptyList()
        val remindedIds = snap.episodeReminders.map { it.videoId }.toSet()
        val hasPersonalHistory = snap.favs.isNotEmpty() ||
            snap.likes.isNotEmpty() ||
            snap.history.isNotEmpty() ||
            snap.watchLater.isNotEmpty() ||
            remindedIds.isNotEmpty()
        val ranked = if (filter == HomeFeedFilter.RECOMMEND && hasPersonalHistory) {
            LocalTasteRanker.rankForYou(
                catalog = unique,
                favIds = snap.favs,
                likeIds = snap.likes,
                history = snap.history,
                knownVideos = snap.knownVideos,
                watchLaterIds = snap.watchLater,
                remindedVideoIds = remindedIds
            )
        } else {
            unique
        }
        val (alreadyFeatured, freshPool) = ranked.partition { recentlyShownHomeIds.contains(it.id) }
        val combinedPool = if (freshPool.size >= 4) freshPool + alreadyFeatured else ranked
        if (!shufflePool || combinedPool.size <= 2) {
            return combinedPool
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
        return (topSlice + restSlice).distinctBy { it.id }
    }

    fun refreshHomeFeed(randomized: Boolean = true, userInitiatedRefresh: Boolean = false) {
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

                // Opportunistically blend a varied discovery page on boot/pull-to-refresh without stalling startup preloader
                if (randomized && rawItems.isNotEmpty() && repository.isNetworkAvailable()) {
                    val previousError = api.lastNetworkError
                    val pageChoices = (2..6).filter { it != lastRandomDiscoveryPage }
                    val randomPage = pageChoices.randomOrNull(sessionRng) ?: 2
                    lastRandomDiscoveryPage = randomPage
                    val blendTimeoutMs = if (isColdStart) 3_000L else 4_500L
                    withTimeoutOrNull(blendTimeoutMs) {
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
                            if (extraItems.isNotEmpty()) candidatePool.addAll(extraItems)
                            if (bonusItems.isNotEmpty()) candidatePool.addAll(bonusItems)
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
                    if (recentlyShownHomeIds.size > 120) {
                        val keepRecent = recentlyShownHomeIds.toList().takeLast(40)
                        recentlyShownHomeIds.clear()
                        recentlyShownHomeIds.addAll(keepRecent)
                    }
                    items.take(8).forEach { recentlyShownHomeIds.add(it.id) }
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
                items.take(3).forEach { card ->
                    if (card.cover.isNotBlank()) {
                        viewModelScope.launch { AesImageDecryptor.loadBitmap(card.cover) }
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
                                api.lastNetworkError ?: "Unable to load feed right now. Pull down or tap Retry."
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
        val probes = listOf(
            suspend { api.fetchFeedList(page = (homeFallbackCursor / 4) + 1, size = 20, sort = "hot_window") },
            suspend { api.fetchCategory("ai-duanju", "latest", page = (homeFallbackCursor / 4) + 1) },
            suspend { api.fetchCategory("ai-manju", "latest", page = (homeFallbackCursor / 4) + 1) },
            suspend { api.fetchFeedList(page = (homeFallbackCursor / 4) + 1, size = 20, isOriginal = 1) }
        )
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
        if (!repository.isNetworkAvailable()) {
            _uiState.update { it.copy(homeLoadMoreError = "Offline · Connect to load more dramas") }
            return
        }
        val filter = state.homeFilter
        homeLoadMoreJob?.cancel()
        homeLoadMoreJob = viewModelScope.launch {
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
                var unseenRaw = rawItems.filterNot { existingIds.contains(it.id) }

                // If the probe page returned series already in catalog, probe forward up to 2 pages
                var probeAttempts = 0
                while (unseenRaw.isEmpty() && probeAttempts < 2 && rawItems.isNotEmpty()) {
                    currentProbePage++
                    probeAttempts++
                    val nextBatch = fetchHomePageItems(filter, page = currentProbePage)
                    if (nextBatch.isEmpty()) break
                    rawItems = nextBatch
                    unseenRaw = rawItems.filterNot { existingIds.contains(it.id) }
                }

                if (unseenRaw.isEmpty() && repository.isNetworkAvailable()) {
                    val fallback = fetchFallbackHomeDiscovery(filter, existingIds)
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
                        remindedVideoIds = snap.episodeReminders.map { it.videoId }.toSet()
                    )
                } else {
                    unseenRaw.distinctBy { it.id }
                }
                _uiState.update { cur ->
                    val uniqueAdditions = dedupeHomeFeedSeries(rankedAdditions, existing = cur.homeCatalog)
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
                _uiState.update { it.copy(isLoadingMoreFeed = false) }
            }
        }
    }

    fun refreshDiscoveryCatalog() {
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
                val shortList = shortJob.await()
                val animeList = animeJob.await()
                val topics = topicsJob.await()
                val ranks = ranksJob.await()
                val hot = hotJob.await()
                val tagGroups = tagsJob.await()
                val keywords = tagGroups.flatMap { it.tags }
                    .map { it.name.trim() }
                    .filter { it.isNotEmpty() }
                    .distinctBy { it.lowercase() }
                    .take(12)
                indexVideos(shortList)
                indexVideos(animeList)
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
                            (if (seedShort) mapOf("ai-duanju" to (shortList.size >= 8)) else emptyMap()) +
                            (if (seedAnime) mapOf("ai-manju" to (animeList.size >= 8)) else emptyMap()),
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
        viewModelScope.launch {
            try {
                val hotJob = async { api.fetchHotSearches() }
                val tagsJob = async { api.fetchTagGroups() }
                val hot = hotJob.await()
                val tagGroups = tagsJob.await()
                val keywords = tagGroups.flatMap { it.tags }
                    .map { it.name.trim() }
                    .filter { it.isNotEmpty() }
                    .distinctBy { it.lowercase() }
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

    private fun loadDiscoveryMetadata() {
        _uiState.update {
            it.copy(
                isLoadingShortDramas = it.shortDramas.isEmpty(),
                isLoadingAnimeDramas = it.animeDramas.isEmpty()
            )
        }
        viewModelScope.launch {
            try {
                var shortList = api.fetchCategory("ai-duanju", "latest")
                val isLoopback = api.currentBase.contains("127.0.0.1") || api.currentBase.contains("localhost")
                if (shortList.isEmpty() && !isLoopback) {
                    api.discoverMirrors()
                    shortList = api.fetchCategory("ai-duanju", "latest", forceRefresh = true)
                }
                indexVideos(shortList)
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
                        channelHasMoreByCate = if (shouldSeed) it.channelHasMoreByCate + ("ai-duanju" to (shortList.size >= 8)) else it.channelHasMoreByCate,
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
                var animeList = api.fetchCategory("ai-manju", "latest")
                val isLoopback = api.currentBase.contains("127.0.0.1") || api.currentBase.contains("localhost")
                if (animeList.isEmpty() && !isLoopback) {
                    api.discoverMirrors()
                    animeList = api.fetchCategory("ai-manju", "latest", forceRefresh = true)
                }
                indexVideos(animeList)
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
                        channelHasMoreByCate = if (shouldSeed) it.channelHasMoreByCate + ("ai-manju" to (animeList.size >= 8)) else it.channelHasMoreByCate,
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

                val hot = hotDef.await()
                val topics = topicsDef.await()
                val tagGroups = tagsDef.await()
                val posts = postsDef.await()
                val ranks = ranksDef.await()
                val keywords = tagGroups.flatMap { it.tags }
                    .map { it.name.trim() }
                    .filter { it.isNotEmpty() }
                    .distinctBy { it.lowercase() }
                    .take(12)

                _uiState.update { state ->
                    state.copy(
                        hotSearches = hot.ifEmpty { state.hotSearches },
                        topics = topics.ifEmpty { state.topics },
                        tagGroups = tagGroups.ifEmpty { state.tagGroups },
                        searchKeywords = keywords.ifEmpty { state.searchKeywords },
                        communityPosts = posts.ifEmpty { state.communityPosts },
                        communityPage = 1,
                        hasMoreCommunity = if (posts.isNotEmpty()) posts.size >= 10 else state.hasMoreCommunity,
                        rankingItems = ranks.ifEmpty { state.rankingItems },
                        baseLineUrl = api.currentBase
                    )
                }
            }
        }
    }

    fun refreshCommunityPosts() {
        communityRefreshJob?.cancel()
        communityRefreshJob = viewModelScope.launch {
            _uiState.update { it.copy(isRefreshingSubScreen = true) }
            try {
                communityConsecutiveEmpty = 0
                val posts = api.fetchCommunityPosts(page = 1, forceRefresh = true)
                _uiState.update {
                    it.copy(
                        communityPosts = if (posts.isNotEmpty()) posts else it.communityPosts,
                        communityPage = 1,
                        hasMoreCommunity = posts.size >= 10,
                        isRefreshingSubScreen = false
                    )
                }
            } catch (ce: CancellationException) {
                throw ce
            } catch (_: Throwable) {
            } finally {
                _uiState.update { it.copy(isRefreshingSubScreen = false) }
            }
        }
    }

    fun loadMoreCommunityPosts() {
        val state = _uiState.value
        if (state.isLoadingMoreCommunity || !state.hasMoreCommunity || !repository.isNetworkAvailable()) return
        val nextPage = state.communityPage + 1
        viewModelScope.launch {
            _uiState.update { it.copy(isLoadingMoreCommunity = true) }
            try {
                val nextPosts = api.fetchCommunityPosts(page = nextPage)
                _uiState.update { cur ->
                    val existingIds = cur.communityPosts.map { it.id }.toSet()
                    val fresh = nextPosts.filterNot { existingIds.contains(it.id) }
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
                _uiState.update { it.copy(isLoadingMoreCommunity = false) }
            }
        }
    }

    private fun mapChannelSortToApi(sort: String): String = when (sort) {
        "episodes", "latest" -> "latest"
        "score" -> "score"
        "hot" -> "hot"
        else -> sort
    }

    private fun orderChannelPageChunk(items: List<VideoCard>, sort: String): List<VideoCard> = when (sort) {
        "episodes" -> items.sortedByDescending { it.episodeCount }
        else -> items
    }

    fun loadChannelVideos(cate: String, sort: String = "latest", forceRefresh: Boolean = false) {
        channelLoadJob?.cancel()
        channelLoadMoreJob?.cancel()
        val switchingSort = _uiState.value.channelSortByCate[cate] != sort
        if (switchingSort || forceRefresh) {
            com.aurastream.app.data.AuraAdsManager.onBrowseActionTriggered()
        }
        channelLoadJob = viewModelScope.launch {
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
                val rawItems = api.fetchCategory(apiCate, apiSort, page = 1, forceRefresh = forceRefresh)
                val orderedItems = orderChannelPageChunk(rawItems.distinctBy { it.id }, sort)
                indexVideos(orderedItems)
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
                        channelPageByCate = cur.channelPageByCate + (cate to 1),
                        channelHasMoreByCate = cur.channelHasMoreByCate + (cate to (orderedItems.size >= 8)),
                        isLoadingChannel = false,
                        isRefreshingSubScreen = false
                    )
                }
            } catch (ce: CancellationException) {
                throw ce
            } catch (_: Throwable) {
            } finally {
                _uiState.update { it.copy(isLoadingChannel = false, isRefreshingSubScreen = false) }
            }
        }
    }

    fun loadMoreChannelVideos(cate: String, sort: String = "latest") {
        val state = _uiState.value
        val activeSort = state.channelSortByCate[cate]
        if (activeSort != null && activeSort != sort) {
            loadChannelVideos(cate, sort = sort, forceRefresh = false)
            return
        }
        val hasMore = state.channelHasMoreByCate[cate] ?: true
        if (state.isLoadingChannel || state.isLoadingMoreChannel || !hasMore || !repository.isNetworkAvailable()) return
        val nextPage = (state.channelPageByCate[cate] ?: 1) + 1
        channelLoadMoreJob?.cancel()
        channelLoadMoreJob = viewModelScope.launch {
            _uiState.update { it.copy(isLoadingMoreChannel = true) }
            try {
                val apiCate = if (cate == "originals") "original" else cate
                val apiSort = mapChannelSortToApi(sort)
                val nextItems = api.fetchCategory(apiCate, apiSort, page = nextPage)
                indexVideos(nextItems)
                _uiState.update { cur ->
                    val committedSort = cur.channelSortByCate[cate]
                    if (committedSort != null && committedSort != sort) {
                        return@update cur.copy(isLoadingMoreChannel = false)
                    }
                    val existing = cur.channelVideos[cate].orEmpty()
                    val existingIds = existing.map { it.id }.toSet()
                    val fresh = orderChannelPageChunk(
                        nextItems.filterNot { existingIds.contains(it.id) }.distinctBy { it.id },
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
                        channelPageByCate = cur.channelPageByCate + (cate to if (nextItems.isNotEmpty()) nextPage else (cur.channelPageByCate[cate] ?: 1)),
                        channelHasMoreByCate = cur.channelHasMoreByCate + (cate to (nextItems.isNotEmpty() && emptyCount < 2)),
                        isLoadingMoreChannel = false
                    )
                }
            } catch (ce: CancellationException) {
                throw ce
            } catch (_: Throwable) {
            } finally {
                _uiState.update { it.copy(isLoadingMoreChannel = false) }
            }
        }
    }

    fun loadTopicVideos(slug: String, pullRefresh: Boolean = false) {
        topicLoadJob?.cancel()
        topicLoadJob = viewModelScope.launch {
            if (pullRefresh) {
                _uiState.update { it.copy(isRefreshingSubScreen = true) }
            }
            try {
                val items = api.fetchTopicVideos(slug)
                indexVideos(items)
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
                _uiState.update { it.copy(isRefreshingSubScreen = false) }
            }
        }
    }

    fun loadTagVideos(slug: String, pullRefresh: Boolean = false) {
        tagLoadJob?.cancel()
        tagLoadMoreJob?.cancel()
        tagLoadJob = viewModelScope.launch {
            if (pullRefresh) {
                _uiState.update { it.copy(isRefreshingSubScreen = true) }
            }
            try {
                tagConsecutiveEmptyBySlug[slug] = 0
                val items = api.fetchTagVideos(slug, page = 1)
                indexVideos(items)
                _uiState.update {
                    it.copy(
                        tagVideos = it.tagVideos + (slug to items),
                        tagPageBySlug = it.tagPageBySlug + (slug to 1),
                        tagHasMoreBySlug = it.tagHasMoreBySlug + (slug to (items.size >= 8)),
                        isRefreshingSubScreen = false
                    )
                }
            } catch (ce: CancellationException) {
                throw ce
            } catch (_: Throwable) {
                _uiState.update { cur ->
                    if (cur.tagVideos[slug] == null) {
                        cur.copy(
                            tagVideos = cur.tagVideos + (slug to emptyList()),
                            tagHasMoreBySlug = cur.tagHasMoreBySlug + (slug to false)
                        )
                    } else cur
                }
            } finally {
                _uiState.update { it.copy(isRefreshingSubScreen = false) }
            }
        }
    }

    fun loadMoreTagVideos(slug: String) {
        val state = _uiState.value
        val hasMore = state.tagHasMoreBySlug[slug] ?: true
        if (state.isLoadingMoreTag || !hasMore || !repository.isNetworkAvailable()) return
        val nextPage = (state.tagPageBySlug[slug] ?: 1) + 1
        tagLoadMoreJob?.cancel()
        tagLoadMoreJob = viewModelScope.launch {
            _uiState.update { it.copy(isLoadingMoreTag = true) }
            try {
                val nextItems = api.fetchTagVideos(slug, page = nextPage)
                indexVideos(nextItems)
                _uiState.update { cur ->
                    val existing = cur.tagVideos[slug].orEmpty()
                    val existingIds = existing.map { it.id }.toSet()
                    val fresh = nextItems.filterNot { existingIds.contains(it.id) }
                    val emptyCount = if (fresh.isEmpty()) {
                        (tagConsecutiveEmptyBySlug[slug] ?: 0) + 1
                    } else {
                        0
                    }
                    tagConsecutiveEmptyBySlug[slug] = emptyCount
                    cur.copy(
                        tagVideos = cur.tagVideos + (slug to (existing + fresh).distinctBy { it.id }),
                        tagPageBySlug = cur.tagPageBySlug + (slug to if (nextItems.isNotEmpty()) nextPage else (cur.tagPageBySlug[slug] ?: 1)),
                        tagHasMoreBySlug = cur.tagHasMoreBySlug + (slug to (nextItems.isNotEmpty() && emptyCount < 2)),
                        isLoadingMoreTag = false
                    )
                }
            } catch (ce: CancellationException) {
                throw ce
            } catch (_: Throwable) {
            } finally {
                _uiState.update { it.copy(isLoadingMoreTag = false) }
            }
        }
    }

    fun getActiveEpisode(videoId: Int): Int {
        val snap = _uiState.value
        val explicit = snap.activeEpisodeByVideo[videoId]
        if (explicit != null) return explicit
        val histEp = snap.history.firstOrNull { it.id == videoId }?.ep
        if (!repository.isNetworkAvailable()) {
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
        if (!state.nextEpisodePreload || !repository.isNetworkAvailable()) return
        val epNum = getActiveEpisode(video.id)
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
        if (!state.nextEpisodePreload || !repository.isNetworkAvailable()) return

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
                val cachedSub = VoiceSubtitleEngine.loadCachedSubtitles(
                    context = appCtx,
                    videoId = targetVideoId,
                    epNum = targetEp,
                    offlineEpisodeDir = resolveOfflineEpisodeDir(targetVideoId, targetEp, null)
                )
                if (cachedSub != null && cachedSub.cues.isNotEmpty()) {
                    _uiState.update { cur ->
                        if (cur.subtitleTracks[playKey] != null) cur
                        else cur.copy(subtitleTracks = boundedMapPut(cur.subtitleTracks, playKey, cachedSub, 24))
                    }
                }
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
        if ((hasVerifiedOffline && !forceRefreshPlay) || !repository.isNetworkAvailable()) {
            if (hasVerifiedOffline) {
                _uiState.update { it.copy(playErrorByKey = it.playErrorByKey - playKey) }
            }
            return
        }

        // 1. Playback stream resolution runs independently and emits immediately (never waits on detail or comments)
        if (forceRefreshPlay || snapshot.playInfoCache[playKey] == null) {
            if (forceRefreshPlay) {
                _uiState.update { it.copy(playErrorByKey = it.playErrorByKey - playKey) }
            }
            viewModelScope.launch {
                var thrownErr: String? = null
                var playInfo: PlayInfo? = try {
                    api.fetchPlayInfo(videoId, epNum, forceRefresh = forceRefreshPlay)
                } catch (ce: CancellationException) {
                    throw ce
                } catch (t: Throwable) {
                    thrownErr = t.message
                    null
                }
                if (playInfo == null && (api.lastNetworkError != null || thrownErr != null) && repository.isNetworkAvailable()) {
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
            }
        }

        // 2. Detail metadata loads concurrently to enrich drama cards, episodes, and cached offline metadata
        // (Stream resolution is handled exclusively by Step 1's fetchPlayInfo so authenticated CDN headers are never bypassed)
        if (snapshot.detailCache[videoId] == null) {
            viewModelScope.launch {
                val detail = api.fetchDetail(videoId) ?: return@launch
                var offlineMetadataUpdated = false
                _uiState.update { state ->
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
                            likeCount = maxOf(existing.likeCount, detail.likeCount),
                            collectCount = maxOf(existing.collectCount, detail.collectCount),
                            commentCount = maxOf(existing.commentCount, detail.commentCount),
                            hot = maxOf(existing.hot, detail.hotCount)
                        )
                    }
                    val updatedKnown = state.knownVideos[videoId]?.let { existing ->
                        state.knownVideos + (videoId to enrichCard(existing))
                    } ?: state.knownVideos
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
                        val lower = t.trim().lowercase()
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
        if (videoId <= 0 || !repository.isNetworkAvailable()) return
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
        if (!repository.isNetworkAvailable()) return
        if (!fetchingCoverMetaIds.add(videoId)) return
        val maxEntries = DeviceMemoryProfile.current().maxVideoCacheEntries
        viewModelScope.launch {
            try {
                val detail = api.fetchDetail(videoId) ?: return@launch
                val detailCover = detail.cover.trim()
                val detailTitle = detail.title.trim()
                var updatedAnyPersisted = false
                _uiState.update { state ->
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
                                episodeCount = resolvedEps,
                                totalEpisodes = resolvedTotal,
                                isFinished = existing.isFinished || detail.isFinished
                            )
                            )
                    } ?: state.knownVideos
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
        if (!repository.isNetworkAvailable()) return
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
                val baseTitle = extractSeasonBaseTitle(video.title)?.lowercase()
                val localSiblingSeasons = if (!baseTitle.isNullOrBlank()) {
                    _uiState.value.knownVideos.values.filter { candidate ->
                        candidate.id != video.id &&
                            (candidate.title.lowercase().contains(baseTitle) ||
                                extractSeasonBaseTitle(candidate.title)?.lowercase() == baseTitle)
                    }
                } else {
                    emptyList()
                }
                val merged = (localSiblingSeasons + remoteRelated)
                    .filter { it.id != video.id }
                    .distinctBy { it.id }
                    .take(24)
                _uiState.update { state ->
                    state.copy(
                        relatedByVideo = boundedMapPut(state.relatedByVideo, video.id, merged, maxEntries),
                        loadingRelatedVideoIds = state.loadingRelatedVideoIds - video.id
                    )
                }
            } catch (t: Throwable) {
                _uiState.update { state ->
                    state.copy(loadingRelatedVideoIds = state.loadingRelatedVideoIds - video.id)
                }
                if (t is CancellationException) throw t
            }
        }
    }

    private fun <K, V> boundedMapPut(source: Map<K, V>, key: K, value: V, maxSize: Int): Map<K, V> {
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
        val prevActiveEp = _uiState.value.activeEpisodeByVideo[video.id] ?: 1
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
        if (!isTargetOffline && repository.isNetworkAvailable()) {
            ensureVideoDetailLoaded(video.id, clamped)
        }
        if (prevActiveEp != clamped && !isTargetOffline && !_uiState.value.playbackLocked) {
            com.aurastream.app.data.AuraAdsManager.onEpisodeTransition()
        }
        val knownDur = _uiState.value.detailCache[video.id]?.episodes?.firstOrNull { it.epNum == clamped }?.duration
            ?: _uiState.value.playInfoCache["${video.id}:$clamped"]?.duration
            ?: 0
        val existingResumeSec = getResumePositionSec(video.id, clamped)
        if (knownDur > 0 && existingResumeSec <= 0) {
            recordWatchProgress(video, clamped, 0, knownDur)
        }
        if (!isTargetOffline && _uiState.value.nextEpisodePreload && clamped < total && repository.isNetworkAvailable()) {
            ensureVideoDetailLoaded(video.id, clamped + 1)
        }
        if (_uiState.value.autoDeleteWatched && prevActiveEp != clamped) {
            val prevHist = _uiState.value.history.firstOrNull { it.id == video.id && it.ep == prevActiveEp }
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
        if (!repository.isNetworkAvailable()) return
        val playKey = "${video.id}:$epNum"
        val snapshot = _uiState.value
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
        // Downloaded offline playback must never fire background network preloads or auto-downloads
        if (isOfflinePlayback || !repository.isNetworkAvailable()) return
        val state = _uiState.value
        val ratio = positionSec.toFloat() / durationSec.toFloat()
        val remainingSec = (durationSec - positionSec).coerceAtLeast(0)
        val maxEp = state.detailCache[video.id]?.episodeCount?.coerceAtLeast(video.episodeCount) ?: video.episodeCount
        val nextEp = epNum + 1

        // Pre-resolve next episode stream during final 18s (or >72% watched) for instant transition
        if (state.nextEpisodePreload && nextEp <= maxEp && (remainingSec <= 18 || ratio >= 0.72f)) {
            preloadEpisodeStream(video, nextEp)
        }

        // Smart Wi-Fi Auto-Download queue for upcoming episodes (check eligibility before querying connectivity)
        if (state.autoDownloadNext && ratio >= 0.45f && nextEp <= maxEp) {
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
            if ((needsNext1 || needsNext2) && repository.isOnWifi()) {
                if (needsNext1 && enqueueEpisodeDownload(video, nextEp, silentQueue = true)) {
                    autoQueuedNextKeys.add("${video.id}:$nextEp")
                }
                if (needsNext2 && enqueueEpisodeDownload(video, ep2, silentQueue = true)) {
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
            state.copy(
                history = updated.take(40),
                episodeReminders = updatedReminders
            )
        }
        saveLocalOnly()
    }

    fun clearWatchHistory() {
        _uiState.update { it.copy(history = emptyList()) }
        saveLocalOnly()
        showToast("Watch history cleared")
    }

    fun removeWatchHistoryItem(videoId: Int) {
        val existed = _uiState.value.history.any { it.id == videoId }
        if (!existed) return
        _uiState.update { state ->
            state.copy(history = state.history.filterNot { it.id == videoId })
        }
        saveLocalOnly()
        showToast("Removed from watch history")
    }

    fun toggleLike(videoId: Int) {
        _uiState.update { state ->
            val next = if (state.likes.contains(videoId)) state.likes - videoId else state.likes + videoId
            state.copy(likes = next)
        }
        persistVault()
    }

    fun ensureLiked(videoId: Int) {
        if (!_uiState.value.likes.contains(videoId)) {
            _uiState.update { it.copy(likes = it.likes + videoId) }
            persistVault()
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
        showToast(if (_uiState.value.watchLater.contains(video.id)) "Added to Watch Later" else "Removed from Watch Later")
    }

    fun clearFavorites() {
        _uiState.update { it.copy(favs = emptySet()) }
        persistVault()
        showToast("Favorites cleared")
    }

    fun clearWatchLater() {
        _uiState.update { it.copy(watchLater = emptySet()) }
        persistVault()
        showToast("Watch Later cleared")
    }

    private data class ReminderMetaUpdate(
        val videoId: Int,
        val title: String = "",
        val cover: String = "",
        val episodeCount: Int = 1,
        val isFinished: Boolean = false
    )

    private fun sortEpisodeReminders(items: List<EpisodeReminder>): List<EpisodeReminder> {
        return items
            .distinctBy { it.videoId }
            .sortedWith(
                compareByDescending<EpisodeReminder> { it.hasNewEpisodes }
                    .thenByDescending { it.lastNewEpisodeAt }
                    .thenByDescending { it.addedAt }
            )
            .take(80)
    }

    fun isEpisodeReminderEnabled(videoId: Int): Boolean {
        return _uiState.value.episodeReminders.any { it.videoId == videoId }
    }

    fun toggleEpisodeReminder(video: VideoCard, detailOverride: Detail? = null) {
        indexVideos(listOf(video))
        val snap = _uiState.value
        val existing = snap.episodeReminders.firstOrNull { it.videoId == video.id }
        if (existing != null) {
            removeEpisodeReminder(video.id)
            return
        }
        val detail = detailOverride ?: snap.detailCache[video.id]
        val known = snap.knownVideos[video.id]
        val hist = snap.history.firstOrNull { it.id == video.id }
        val activeEp = snap.activeEpisodeByVideo[video.id] ?: hist?.ep ?: 1
        val latestKnown = maxOf(
            video.episodeCount,
            video.totalEpisodes,
            detail?.episodeCount ?: 0,
            detail?.totalEpisodes ?: 0,
            detail?.episodes?.size ?: 0,
            known?.episodeCount ?: 0,
            known?.totalEpisodes ?: 0,
            activeEp,
            1
        )
        val isFinished = video.isFinished || (detail?.isFinished == true) || (known?.isFinished == true)
        val bestTitle = sequenceOf(
            video.title,
            detail?.title,
            known?.title,
            hist?.title
        ).filterNotNull().firstOrNull { it.isNotBlank() && !isGenericDramaTitle(it) }
            ?: video.title.ifBlank { "Drama #${video.id}" }
        val bestCover = sequenceOf(
            video.cover,
            detail?.cover,
            known?.cover,
            hist?.cover
        ).filterNotNull().firstOrNull { it.isNotBlank() }.orEmpty()
        val now = System.currentTimeMillis()
        val reminder = EpisodeReminder(
            videoId = video.id,
            title = bestTitle,
            cover = bestCover,
            lastKnownEpisodeCount = latestKnown,
            latestSeenEpisodeCount = latestKnown,
            isFinished = isFinished,
            addedAt = now,
            lastCheckedAt = now,
            lastNewEpisodeAt = 0L
        )
        _uiState.update { state ->
            state.copy(
                episodeReminders = sortEpisodeReminders(listOf(reminder) + state.episodeReminders.filterNot { it.videoId == video.id }),
                reminderOptInRequestCount = state.reminderOptInRequestCount + 1
            )
        }
        persistVault()
        val statusMsg = if (isFinished) {
            "Reminder saved · All $latestKnown episodes available"
        } else {
            "Release reminder on · Alerting after Ep $latestKnown"
        }
        showToast(statusMsg)
    }

    fun removeEpisodeReminder(videoId: Int) {
        val existed = _uiState.value.episodeReminders.any { it.videoId == videoId }
        if (!existed) return
        _uiState.update { state ->
            state.copy(episodeReminders = state.episodeReminders.filterNot { it.videoId == videoId })
        }
        persistVault()
        if (_uiState.value.episodeReminders.none { it.hasNewEpisodes }) {
            EpisodeReleaseNotifier.cancel(repository.appContext)
        }
        showToast("Release reminder removed")
    }

    fun clearEpisodeReminders() {
        if (_uiState.value.episodeReminders.isEmpty()) return
        _uiState.update { it.copy(episodeReminders = emptyList()) }
        persistVault()
        EpisodeReleaseNotifier.cancel(repository.appContext)
        showToast("Release reminders cleared")
    }

    fun markReminderEpisodesSeen(videoId: Int, upToEpisode: Int? = null, silent: Boolean = false) {
        var didChange = false
        _uiState.update { state ->
            didChange = false
            val existing = state.episodeReminders.firstOrNull { it.videoId == videoId } ?: return@update state
            val requestedCap = upToEpisode ?: existing.lastKnownEpisodeCount
            val targetKnown = maxOf(existing.lastKnownEpisodeCount, requestedCap, 1)
            val targetSeen = requestedCap.coerceIn(existing.latestSeenEpisodeCount, targetKnown)
            if (targetSeen == existing.latestSeenEpisodeCount && targetKnown == existing.lastKnownEpisodeCount) {
                return@update state
            }
            didChange = true
            val updated = state.episodeReminders.map { rem ->
                if (rem.videoId == videoId) {
                    rem.copy(
                        lastKnownEpisodeCount = targetKnown,
                        latestSeenEpisodeCount = targetSeen
                    )
                } else {
                    rem
                }
            }
            state.copy(episodeReminders = sortEpisodeReminders(updated))
        }
        if (!didChange) return
        persistVault()
        if (_uiState.value.episodeReminders.none { it.hasNewEpisodes }) {
            EpisodeReleaseNotifier.cancel(repository.appContext)
        }
        if (!silent) {
            showToast("Marked episodes as seen")
        }
    }

    fun markAllReminderEpisodesSeen() {
        val hasAnyNew = _uiState.value.episodeReminders.any { it.hasNewEpisodes }
        if (!hasAnyNew) return
        _uiState.update { state ->
            val updated = state.episodeReminders.map { rem ->
                rem.copy(latestSeenEpisodeCount = rem.lastKnownEpisodeCount)
            }
            state.copy(episodeReminders = sortEpisodeReminders(updated))
        }
        persistVault()
        EpisodeReleaseNotifier.cancel(repository.appContext)
        showToast("All release alerts marked seen")
    }

    fun setEpisodeReleaseNotificationsEnabled(enabled: Boolean) {
        _uiState.update { state ->
            state.copy(
                episodeReleaseNotificationsEnabled = enabled,
                reminderOptInRequestCount = if (enabled) state.reminderOptInRequestCount + 1 else state.reminderOptInRequestCount
            )
        }
        persistVault()
        if (!enabled) {
            EpisodeReleaseNotifier.cancel(repository.appContext)
        }
        showToast(if (enabled) "Episode release notifications enabled" else "Episode release notifications muted")
    }

    fun openRemindedDrama(reminder: EpisodeReminder) {
        val snap = _uiState.value
        val baseCard = snap.knownVideos[reminder.videoId]
            ?: snap.homeCatalog.firstOrNull { it.id == reminder.videoId }
            ?: VideoCard(
                id = reminder.videoId,
                title = reminder.title,
                cover = reminder.cover,
                episodeCount = reminder.lastKnownEpisodeCount.coerceAtLeast(1),
                totalEpisodes = reminder.lastKnownEpisodeCount.coerceAtLeast(1),
                isFinished = reminder.isFinished
            )
        val mergedEpisodes = maxOf(baseCard.episodeCount, reminder.lastKnownEpisodeCount, 1)
        val mergedTotal = maxOf(baseCard.totalEpisodes, mergedEpisodes)
        val card = baseCard.copy(
            title = if (baseCard.title.isNotBlank() && !isGenericDramaTitle(baseCard.title)) baseCard.title else reminder.title.ifBlank { baseCard.title },
            cover = baseCard.cover.ifBlank { reminder.cover },
            episodeCount = mergedEpisodes,
            totalEpisodes = mergedTotal,
            isFinished = baseCard.isFinished || reminder.isFinished
        )
        val targetEp = if (reminder.hasNewEpisodes) {
            (reminder.latestSeenEpisodeCount + 1).coerceIn(1, mergedEpisodes)
        } else {
            getActiveEpisode(reminder.videoId).coerceIn(1, mergedEpisodes)
        }
        markReminderEpisodesSeen(reminder.videoId, upToEpisode = reminder.lastKnownEpisodeCount, silent = true)
        val feedContext = if (snap.homeCatalog.any { it.id == card.id }) {
            snap.homeCatalog.map { if (it.id == card.id) card else it }
        } else {
            listOf(card) + snap.homeCatalog
        }
        openDramaInFeed(card, feedContext, targetEp)
    }

    fun openRemindedDramaById(videoId: Int) {
        if (videoId <= 0) return
        val snap = _uiState.value
        val reminder = snap.episodeReminders.firstOrNull { it.videoId == videoId }
        if (reminder != null) {
            openRemindedDrama(reminder)
            return
        }
        val fallback = snap.knownVideos[videoId]
            ?: buildKnownAndOfflinePool(snap).firstOrNull { it.id == videoId }
            ?: VideoCard(id = videoId, title = "Short Drama", cover = "")
        val targetEp = getActiveEpisode(videoId)
        ensureVideoDetailLoaded(videoId, targetEp)
        openDramaInFeed(fallback, listOf(fallback) + snap.homeCatalog, targetEp)
    }

    private fun reconcileRemindersWithUpdates(
        updates: List<ReminderMetaUpdate>,
        notifyIfNew: Boolean
    ): List<EpisodeReminder> {
        if (updates.isEmpty()) return emptyList()
        val updateById = updates.associateBy { it.videoId }
        val now = System.currentTimeMillis()
        var changed = false
        val newlyReleased = mutableListOf<EpisodeReminder>()
        _uiState.update { state ->
            changed = false
            newlyReleased.clear()
            if (state.episodeReminders.isEmpty()) return@update state
            val updatedList = state.episodeReminders.map { rem ->
                val incoming = updateById[rem.videoId] ?: return@map rem
                val incomingCount = incoming.episodeCount.coerceAtLeast(1)
                val nextKnown = maxOf(rem.lastKnownEpisodeCount, incomingCount)
                val nextTitle = if (incoming.title.isNotBlank() && !isGenericDramaTitle(incoming.title)) {
                    incoming.title
                } else {
                    rem.title
                }
                val nextCover = incoming.cover.ifBlank { rem.cover }
                val nextFinished = rem.isFinished || incoming.isFinished
                val discoveredNewEps = nextKnown > rem.lastKnownEpisodeCount
                val nextLastNewAt = if (discoveredNewEps) now else rem.lastNewEpisodeAt
                val nextRem = rem.copy(
                    title = nextTitle,
                    cover = nextCover,
                    lastKnownEpisodeCount = nextKnown,
                    isFinished = nextFinished,
                    lastCheckedAt = now,
                    lastNewEpisodeAt = nextLastNewAt
                )
                if (nextRem != rem) {
                    changed = true
                }
                if (discoveredNewEps && nextRem.hasNewEpisodes) {
                    newlyReleased.add(nextRem)
                }
                nextRem
            }
            if (!changed) state else state.copy(episodeReminders = sortEpisodeReminders(updatedList))
        }
        if (changed) {
            persistVault()
        }
        if (notifyIfNew && newlyReleased.isNotEmpty() && _uiState.value.episodeReleaseNotificationsEnabled) {
            val allWithNew = _uiState.value.episodeReminders.filter { it.hasNewEpisodes }
            EpisodeReleaseNotifier.notifyNewEpisodes(repository.appContext, allWithNew)
        }
        return newlyReleased
    }

    fun checkEpisodeReminders(manual: Boolean = false) {
        val snap = _uiState.value
        val currentReminders = snap.episodeReminders
        if (currentReminders.isEmpty()) {
            if (manual) showToast("No episode reminders set yet")
            return
        }
        if (!repository.isNetworkAvailable()) {
            if (manual) showToast("Offline · Connect to check new episodes")
            return
        }
        val now = monotonicClockMs()
        if (!manual && lastAutoReminderCheckMs > 0L && now - lastAutoReminderCheckMs < 10L * 60_000L) {
            return
        }
        if (episodeReminderCheckJob?.isActive == true) {
            return
        }
        lastAutoReminderCheckMs = now
        val candidates = currentReminders.filter { !it.isFinished || manual }.take(20)
        if (candidates.isEmpty()) {
            if (manual) showToast("All reminded dramas are already completed")
            return
        }
        episodeReminderCheckJob = viewModelScope.launch {
            _uiState.update { it.copy(isCheckingEpisodeReminders = true) }
            try {
                val semaphore = Semaphore(3)
                val maxEntries = DeviceMemoryProfile.current().maxVideoCacheEntries
                val fetchedDetails = coroutineScope {
                    candidates.map { rem ->
                        async(Dispatchers.IO) {
                            semaphore.withPermit {
                                val detail = runSuspendCatching {
                                    api.fetchDetail(rem.videoId, forceRefresh = manual)
                                }.getOrNull()
                                rem.videoId to detail
                            }
                        }
                    }.mapNotNull { deferred ->
                        val (vid, detail) = deferred.await()
                        if (detail != null) vid to detail else null
                    }
                }
                val checkedAt = System.currentTimeMillis()
                if (fetchedDetails.isNotEmpty()) {
                    _uiState.update { state ->
                        var nextDetails = state.detailCache
                        var nextKnown = state.knownVideos
                        fetchedDetails.forEach { (vid, detail) ->
                            nextDetails = boundedMapPut(nextDetails, vid, detail, maxEntries)
                            val existing = nextKnown[vid]
                            val resolvedEps = maxOf(existing?.episodeCount ?: 0, detail.episodeCount, detail.episodes.size, 1)
                            val resolvedTotal = maxOf(existing?.totalEpisodes ?: 0, detail.totalEpisodes, resolvedEps)
                            val cleanDetailTitle = detail.title.takeIf { it.isNotBlank() && !isGenericDramaTitle(it) }
                            val updatedCard = if (existing != null) {
                                existing.copy(
                                    title = cleanDetailTitle ?: existing.title,
                                    cover = detail.cover.ifBlank { existing.cover },
                                    episodeCount = resolvedEps,
                                    totalEpisodes = resolvedTotal,
                                    isFinished = existing.isFinished || detail.isFinished
                                )
                            } else {
                                VideoCard(
                                    id = vid,
                                    title = cleanDetailTitle ?: detail.title.ifBlank { "Drama #$vid" },
                                    cover = detail.cover,
                                    episodeCount = resolvedEps,
                                    totalEpisodes = resolvedTotal,
                                    isFinished = detail.isFinished
                                )
                            }
                            nextKnown = boundedMapPut(nextKnown, vid, updatedCard, maxEntries)
                        }
                        state.copy(
                            detailCache = nextDetails,
                            knownVideos = nextKnown,
                            lastEpisodeReminderCheckAt = checkedAt
                        )
                    }
                    val updates = fetchedDetails.map { (vid, detail) ->
                        ReminderMetaUpdate(
                            videoId = vid,
                            title = detail.title,
                            cover = detail.cover,
                            episodeCount = maxOf(detail.episodeCount, detail.totalEpisodes, detail.episodes.size, 1),
                            isFinished = detail.isFinished
                        )
                    }
                    val newlyReleased = reconcileRemindersWithUpdates(updates, notifyIfNew = true)
                    if (manual) {
                        val totalNewEps = newlyReleased.sumOf { it.newEpisodeCount }
                        if (totalNewEps > 0) {
                            showToast(
                                if (totalNewEps == 1) "1 new episode released"
                                else "$totalNewEps new episodes released"
                            )
                        } else {
                            val existingUnseen = _uiState.value.episodeReminders.sumOf { it.newEpisodeCount }
                            if (existingUnseen > 0) {
                                showToast("$existingUnseen unseen ${if (existingUnseen == 1) "episode" else "episodes"} waiting")
                            } else {
                                showToast("All reminded dramas are up to date")
                            }
                        }
                    }
                } else {
                    if (!manual) {
                        // Allow automatic retry once mirrors/network recover
                        lastAutoReminderCheckMs = 0L
                    }
                    _uiState.update { it.copy(lastEpisodeReminderCheckAt = checkedAt) }
                    if (manual) {
                        showToast("Could not reach server · Try again shortly")
                    }
                }
            } finally {
                _uiState.update { it.copy(isCheckingEpisodeReminders = false) }
            }
        }
    }

    private fun buildKnownAndOfflinePool(state: AuraUiState): List<VideoCard> {
        val historyCards = state.history.map { prog ->
            VideoCard(
                id = prog.id,
                title = prog.title,
                cover = prog.cover,
                tags = prog.tags,
                episodeCount = prog.episodeCount.coerceAtLeast(prog.ep),
                totalEpisodes = prog.episodeCount.coerceAtLeast(prog.ep),
                isFinished = prog.isFinished
            )
        }
        val rankingCards = state.rankingItems.map { rank ->
            VideoCard(
                id = rank.videoId,
                title = rank.title,
                cover = rank.cover,
                score = rank.score,
                hot = rank.playCount,
                tags = rank.tags,
                episodeCount = rank.episodeCount,
                totalEpisodes = rank.episodeCount,
                isFinished = rank.isFinished
            )
        }
        val offlineCards = state.offlineEpisodes.groupBy { it.videoId }.mapNotNull { (vid, eps) ->
            val first = eps.firstOrNull() ?: return@mapNotNull null
            val maxEp = eps.maxOf { it.epNum }.coerceAtLeast(1)
            VideoCard(
                id = vid,
                title = first.title,
                cover = first.cover,
                episodeCount = maxOf(state.detailCache[vid]?.episodeCount ?: 0, maxEp),
                totalEpisodes = maxOf(state.detailCache[vid]?.totalEpisodes ?: 0, maxEp)
            )
        }
        return (state.knownVideos.values + state.homeCatalog + state.shortDramas + state.animeDramas + rankingCards + historyCards + offlineCards)
            .distinctBy { it.id }
    }

    fun downloadAllWatchLater() {
        val state = _uiState.value
        val targets = buildKnownAndOfflinePool(state).filter { state.watchLater.contains(it.id) }
        if (targets.isEmpty()) {
            showToast("Watch Later list is empty")
            return
        }
        if (state.wifiOnlyDownload && !repository.isOnWifi()) {
            showToast("Wi-Fi Only Downloads enabled · Connect to Wi-Fi or disable in Settings")
            return
        }
        if (!repository.isNetworkAvailable()) {
            showToast("Offline · Connect to the internet to download Watch Later series")
            return
        }
        if (!repository.hasEnoughStorageForDownload()) {
            val freeText = api.formatBytes(repository.availableStorageBytes())
            showToast("Low phone storage ($freeText free) · Clear space before downloading")
            return
        }
        var queuedCount = 0
        targets.forEach { card ->
            val epNum = getActiveEpisode(card.id)
            val key = "${card.id}:$epNum"
            val existing = _uiState.value.offlineEpisodes.firstOrNull { it.videoId == card.id && it.epNum == epNum }
            val alreadyPlayable = existing != null && AuraRepository.isOfflineMediaPlayable(existing.videoUrl)
            val alreadyQueued = _uiState.value.activeDownloads.containsKey(key)
            if (!alreadyPlayable && !alreadyQueued) {
                downloadEpisodeOffline(card, epNum, silentQueue = true)
                queuedCount++
            }
        }
        if (queuedCount > 0) {
            com.aurastream.app.data.AuraAdsManager.onDownloadTriggered()
            showToast("Queued $queuedCount Watch Later series for offline download")
        } else {
            showToast("Watch Later episodes are already downloaded or queued")
        }
    }

    fun deleteOfflineEpisodes(keys: Set<Pair<Int, Int>>) {
        if (keys.isEmpty()) return
        val removedStrKeys = keys.map { (vId, ep) -> "$vId:$ep" }.toSet()
        removedStrKeys.forEach { k ->
            autoQueuedNextKeys.remove(k)
        }
        val cancelledCcJobs = cancelOfflineSubtitleJobs(removedStrKeys)
        keys.forEach { (vId, ep) -> VoiceSubtitleEngine.evictFromMemory(vId, ep) }
        _uiState.update { state ->
            state.copy(
                offlineEpisodes = state.offlineEpisodes.filterNot {
                    keys.contains(it.videoId to it.epNum)
                },
                verifiedOfflineKeys = state.verifiedOfflineKeys - keys,
                subtitleTracks = state.subtitleTracks.filterNot { (k, track) ->
                    k in removedStrKeys && (track.isFromOfflineBundle || track.isGenerating)
                }
            )
        }
        val baseDir = repository.offlineMediaDir()
        val appCtx = repository.appContext
        viewModelScope.launch(Dispatchers.IO) {
            withTimeoutOrNull(800L) {
                cancelledCcJobs.forEach { it.join() }
            }
            keys.forEach { (videoId, epNum) ->
                if (!isEpisodeActiveOrSaved(videoId, epNum)) {
                    runCatching { File(baseDir, "${videoId}_ep${epNum}").deleteRecursively() }
                }
            }
            if (appCtx != null) computeAndPublishCacheBreakdown(appCtx)
        }
        saveLocalOnly()
        val label = if (keys.size == 1) "episode" else "episodes"
        showToast("Deleted ${keys.size} offline $label")
    }

    fun resolveAuthorId(author: Author): Int {
        if (author.id > 0) return author.id
        val cleanName = author.name.trim().ifBlank { "AuraStream Studio" }.lowercase()
        return (cleanName.hashCode() and 0x7FFFFFFF).coerceAtLeast(1)
    }

    fun creatorKey(author: Author): String {
        val cleanName = author.name.trim().ifBlank { "AuraStream Studio" }.lowercase()
        return "${resolveAuthorId(author)}:$cleanName"
    }

    fun loadCreatorContent(author: Author, pullRefresh: Boolean = false) {
        val key = creatorKey(author)
        val cleanName = author.name.trim().ifBlank { "AuraStream Studio" }
        val resolvedId = resolveAuthorId(author)
        val snap = _uiState.value
        val pool = buildKnownAndOfflinePool(snap)

        fun matchesAuthor(candidateAuthor: Author, detailAuthor: Author? = null): Boolean {
            if (author.id > 0 && (candidateAuthor.id == author.id || detailAuthor?.id == author.id)) {
                return true
            }
            if (resolveAuthorId(candidateAuthor) == resolvedId) return true
            if (detailAuthor != null && resolveAuthorId(detailAuthor) == resolvedId) return true
            return candidateAuthor.name.equals(cleanName, ignoreCase = true) ||
                detailAuthor?.name?.equals(cleanName, ignoreCase = true) == true
        }

        val matchedPostsLocal = snap.communityPosts.filter { post ->
            matchesAuthor(post.author)
        }
        val postLinkedVideos = matchedPostsLocal.mapNotNull { post ->
            if (post.videoId > 0) pool.firstOrNull { it.id == post.videoId } else null
        }

        val matchedVideosLocal = (pool.filter { card ->
            matchesAuthor(card.author, snap.detailCache[card.id]?.author)
        } + postLinkedVideos).distinctBy { it.id }

        val online = repository.isNetworkAvailable()
        creatorLoadJob?.cancel()
        _uiState.update { state ->
            state.copy(
                creatorVideos = state.creatorVideos + (key to matchedVideosLocal),
                creatorPosts = state.creatorPosts + (key to matchedPostsLocal),
                isLoadingCreator = online && !pullRefresh,
                isRefreshingSubScreen = pullRefresh && online
            )
        }

        if (!online) return

        creatorLoadJob = viewModelScope.launch {
            try {
                val remoteVideosDeferred = async { runSuspendCatching { api.searchVideos(cleanName) }.getOrDefault(emptyList()) }
                val remotePostsDeferred = async { runSuspendCatching { api.searchPosts(cleanName) }.getOrDefault(emptyList()) }
                val remoteVideos = remoteVideosDeferred.await()
                val remotePosts = remotePostsDeferred.await()
                val matchingRemoteVideos = remoteVideos.filter { card ->
                    matchesAuthor(card.author)
                }
                val matchingRemotePosts = remotePosts.filter { post ->
                    matchesAuthor(post.author)
                }
                if (matchingRemoteVideos.isNotEmpty()) {
                    indexVideos(matchingRemoteVideos)
                }
                _uiState.update { cur ->
                    val curPool = buildKnownAndOfflinePool(cur)
                    val mergedPosts = (matchedPostsLocal + matchingRemotePosts).distinctBy { it.id }
                    val linkedFromPosts = mergedPosts.mapNotNull { post ->
                        if (post.videoId > 0) curPool.firstOrNull { it.id == post.videoId } else null
                    }
                    val finalVideos = (matchedVideosLocal + matchingRemoteVideos + linkedFromPosts).distinctBy { it.id }
                    cur.copy(
                        creatorVideos = cur.creatorVideos + (key to finalVideos),
                        creatorPosts = cur.creatorPosts + (key to mergedPosts),
                        isLoadingCreator = false,
                        isRefreshingSubScreen = false
                    )
                }
            } catch (ce: CancellationException) {
                throw ce
            } catch (_: Throwable) {
            } finally {
                _uiState.update { it.copy(isLoadingCreator = false, isRefreshingSubScreen = false) }
            }
        }
    }

    fun toggleFollowAuthor(authorId: Int, authorName: String) {
        val safeId = if (authorId > 0) authorId else resolveAuthorId(Author(id = 0, name = authorName))
        _uiState.update { state ->
            val exists = state.follows.contains(safeId)
            val next = if (exists) state.follows - safeId else state.follows + safeId
            state.copy(follows = next)
        }
        persistVault()
        showToast(
            if (_uiState.value.follows.contains(safeId)) "Following $authorName"
            else "Unfollowed $authorName"
        )
    }

    fun postComment(videoId: Int, text: String) {
        val trimmed = text.trim()
        if (trimmed.isEmpty()) return
        val nick = _uiState.value.userProfile?.nickname ?: "Viewer"
        val existing = _uiState.value.commentsByVideo[videoId].orEmpty()
        val existingIds = existing.map { it.id }.toSet()
        var localId = -((System.currentTimeMillis() % 900_000L).toInt() + 1)
        while (localId in existingIds) {
            localId--
        }
        val newComment = CommentItem(
            id = localId,
            userId = _uiState.value.userProfile?.id ?: 0,
            nickname = nick,
            avatarColor = "#0068E6",
            text = trimmed,
            time = "Just now",
            likeCount = 0,
            liked = false,
            replyCount = 0,
            isPinned = false,
            ipRegion = ""
        )
        _uiState.update { state ->
            val current = state.commentsByVideo[videoId].orEmpty()
            state.copy(
                commentsByVideo = state.commentsByVideo + (videoId to (listOf(newComment) + current))
            )
        }
        showToast("Comment posted")
    }

    fun toggleCommentLike(videoId: Int, commentId: Int) {
        _uiState.update { state ->
            val list = state.commentsByVideo[videoId].orEmpty().map { c ->
                if (c.id == commentId) {
                    val liked = !c.liked
                    c.copy(
                        liked = liked,
                        likeCount = (c.likeCount + if (liked) 1 else -1).coerceAtLeast(0)
                    )
                } else c
            }
            state.copy(commentsByVideo = state.commentsByVideo + (videoId to list))
        }
    }

    private fun filterLocalPoolForQuery(state: AuraUiState, query: String): List<VideoCard> {
        val trimmed = query.trim()
        if (trimmed.isEmpty()) return emptyList()
        val reverseTerms = DramaTranslator.reverseSearchKeywords(trimmed)
        return buildKnownAndOfflinePool(state).filter { card ->
            val detailAuthorName = state.detailCache[card.id]?.author?.name.orEmpty()
            card.title.contains(trimmed, ignoreCase = true) ||
                card.author.name.contains(trimmed, ignoreCase = true) ||
                detailAuthorName.contains(trimmed, ignoreCase = true) ||
                card.tags.any { tag -> tag.contains(trimmed, ignoreCase = true) } ||
                card.description.contains(trimmed, ignoreCase = true) ||
                reverseTerms.any { cn ->
                    card.title.contains(cn, ignoreCase = true) ||
                        card.author.name.contains(cn, ignoreCase = true) ||
                        card.tags.any { t -> t.contains(cn, ignoreCase = true) }
                }
        }
    }

    private fun filterLocalPostsForQuery(state: AuraUiState, trimmed: String): List<PostItem> {
        if (trimmed.isEmpty()) return emptyList()
        val reverseTerms = DramaTranslator.reverseSearchKeywords(trimmed)
        return state.communityPosts.filter { post ->
            post.title.contains(trimmed, ignoreCase = true) ||
                post.desc.contains(trimmed, ignoreCase = true) ||
                post.content.contains(trimmed, ignoreCase = true) ||
                post.author.name.contains(trimmed, ignoreCase = true) ||
                post.tags.any { tag -> tag.contains(trimmed, ignoreCase = true) } ||
                reverseTerms.any { cn ->
                    post.title.contains(cn, ignoreCase = true) ||
                        post.desc.contains(cn, ignoreCase = true) ||
                        post.tags.any { t -> t.contains(cn, ignoreCase = true) }
                }
        }
    }

    private suspend fun executeUpstreamSearch(cleaned: String, page: Int = 1): Pair<List<VideoCard>, List<PostItem>> = kotlinx.coroutines.coroutineScope {
        val videoDeferred = async { api.searchVideos(cleaned, page = page) }
        val postDeferred = async { api.searchPosts(cleaned, page = page) }
        var videoResults = videoDeferred.await()
        var postResults = postDeferred.await()

        val cnTerms = DramaTranslator.reverseSearchKeywords(cleaned)
        if (postResults.isEmpty() && cnTerms.isNotEmpty()) {
            for (cn in cnTerms) {
                val extraPosts = api.searchPosts(cn, page = page)
                if (extraPosts.isNotEmpty()) {
                    postResults = extraPosts
                    break
                }
            }
        }

        if (videoResults.isNotEmpty()) {
            return@coroutineScope videoResults to postResults
        }
        val stateSnap = _uiState.value
        val matchingTag = stateSnap.tagGroups
            .flatMap { it.tags }
            .firstOrNull {
                it.name.equals(cleaned, ignoreCase = true) ||
                    it.slug.equals(cleaned, ignoreCase = true) ||
                    it.name.contains(cleaned, ignoreCase = true)
            }
        val tagVideos = if (matchingTag != null) {
            api.fetchTagVideos(matchingTag.slug, page = page)
        } else {
            emptyList()
        }
        if (tagVideos.isNotEmpty()) {
            return@coroutineScope tagVideos to postResults
        }
        for (cn in cnTerms) {
            val extraVideos = api.searchVideos(cn, page = page)
            if (extraVideos.isNotEmpty()) {
                videoResults = extraVideos
                break
            }
        }
        if (videoResults.isEmpty()) {
            val aiExpandedTerms = HybridDramaTranslator.expandEnglishSearchToChineseKeywords(cleaned, limit = 3)
                .filterNot { it in cnTerms }
            for (aiCn in aiExpandedTerms) {
                val aiVideos = api.searchVideos(aiCn, page = page)
                if (aiVideos.isNotEmpty()) {
                    videoResults = aiVideos
                    break
                }
            }
            if (postResults.isEmpty()) {
                for (aiCn in aiExpandedTerms) {
                    val aiPosts = api.searchPosts(aiCn, page = page)
                    if (aiPosts.isNotEmpty()) {
                        postResults = aiPosts
                        break
                    }
                }
            }
        }
        videoResults to postResults
    }

    // Search & Rankings
    fun updateSearchQuery(query: String) {
        searchJob?.cancel()
        searchLoadMoreJob?.cancel()
        searchPostLoadMoreJob?.cancel()
        val trimmed = query.trim()
        if (trimmed.isEmpty()) {
            _uiState.update {
                it.copy(
                    searchQuery = query,
                    searchResults = emptyList(),
                    searchPostResults = emptyList(),
                    isSearching = false,
                    searchVideoPage = 1,
                    hasMoreSearchVideos = false,
                    isLoadingMoreSearchVideos = false,
                    searchPostPage = 1,
                    hasMoreSearchPosts = false,
                    isLoadingMoreSearchPosts = false
                )
            }
            return
        }
        val online = repository.isNetworkAvailable()
        val snap = _uiState.value
        val localPool = if (!online) filterLocalPoolForQuery(snap, trimmed) else emptyList()
        val localPosts = if (!online) filterLocalPostsForQuery(snap, trimmed) else emptyList()
        _uiState.update {
            it.copy(
                searchQuery = query,
                searchResults = localPool,
                searchPostResults = localPosts,
                isSearching = online,
                searchVideoPage = 1,
                hasMoreSearchVideos = online,
                isLoadingMoreSearchVideos = false,
                searchPostPage = 1,
                hasMoreSearchPosts = online,
                isLoadingMoreSearchPosts = false
            )
        }
        if (!online) return
        searchJob = viewModelScope.launch {
            try {
                delay(260)
                val (videoResults, postResults) = executeUpstreamSearch(trimmed, page = 1)
                indexVideos(videoResults)
                _uiState.update { cur ->
                    if (cur.searchQuery.trim() != trimmed) return@update cur
                    val refreshedLocal = filterLocalPoolForQuery(cur, trimmed)
                    val refreshedLocalPosts = filterLocalPostsForQuery(cur, trimmed)
                    val mergedVideos = if (videoResults.isNotEmpty()) {
                        videoResults.distinctBy { it.id }
                    } else {
                        refreshedLocal.distinctBy { it.id }
                    }
                    val mergedPosts = if (postResults.isNotEmpty()) {
                        postResults.distinctBy { it.id }
                    } else {
                        refreshedLocalPosts.distinctBy { it.id }
                    }
                    cur.copy(
                        searchResults = mergedVideos,
                        searchPostResults = mergedPosts,
                        isSearching = false,
                        searchVideoPage = 1,
                        hasMoreSearchVideos = videoResults.size >= 10,
                        searchPostPage = 1,
                        hasMoreSearchPosts = postResults.size >= 10
                    )
                }
            } catch (ce: CancellationException) {
                throw ce
            } catch (_: Throwable) {
            } finally {
                _uiState.update { cur ->
                    if (cur.searchQuery.trim() == trimmed) cur.copy(isSearching = false) else cur
                }
            }
        }
    }

    fun submitSearch(query: String = _uiState.value.searchQuery, forceRefresh: Boolean = false) {
        val cleaned = query.trim()
        if (cleaned.isEmpty()) return
        com.aurastream.app.data.AuraAdsManager.onBrowseActionTriggered()
        searchJob?.cancel()
        searchLoadMoreJob?.cancel()
        searchPostLoadMoreJob?.cancel()
        val online = repository.isNetworkAvailable()
        val snap = _uiState.value
        val localPool = if (!online) filterLocalPoolForQuery(snap, cleaned) else emptyList()
        val localPosts = if (!online) filterLocalPostsForQuery(snap, cleaned) else emptyList()
        _uiState.update { state ->
            val updatedHist = (listOf(cleaned) + state.searchHist.filterNot { it.equals(cleaned, ignoreCase = true) }).take(20)
            state.copy(
                searchQuery = cleaned,
                searchHist = updatedHist,
                searchResults = if (forceRefresh && state.searchResults.isNotEmpty()) state.searchResults else localPool,
                searchPostResults = if (forceRefresh && state.searchPostResults.isNotEmpty()) state.searchPostResults else localPosts,
                isSearching = online,
                searchVideoPage = 1,
                hasMoreSearchVideos = online,
                isLoadingMoreSearchVideos = false,
                searchPostPage = 1,
                hasMoreSearchPosts = online,
                isLoadingMoreSearchPosts = false
            )
        }
        persistVault()
        if (!online) return
        searchJob = viewModelScope.launch {
            try {
                val (videoResults, postResults) = executeUpstreamSearch(cleaned, page = 1)
                indexVideos(videoResults)
                _uiState.update { cur ->
                    if (cur.searchQuery.trim() != cleaned) return@update cur
                    val refreshedLocal = filterLocalPoolForQuery(cur, cleaned)
                    val refreshedLocalPosts = filterLocalPostsForQuery(cur, cleaned)
                    val mergedVideos = if (videoResults.isNotEmpty()) {
                        videoResults.distinctBy { it.id }
                    } else {
                        refreshedLocal.distinctBy { it.id }
                    }
                    val mergedPosts = if (postResults.isNotEmpty()) {
                        postResults.distinctBy { it.id }
                    } else {
                        refreshedLocalPosts.distinctBy { it.id }
                    }
                    cur.copy(
                        searchResults = mergedVideos,
                        searchPostResults = mergedPosts,
                        isSearching = false,
                        searchVideoPage = 1,
                        hasMoreSearchVideos = videoResults.size >= 10,
                        searchPostPage = 1,
                        hasMoreSearchPosts = postResults.size >= 10
                    )
                }
            } catch (ce: CancellationException) {
                throw ce
            } catch (_: Throwable) {
            } finally {
                _uiState.update { it.copy(isSearching = false) }
            }
        }
    }

    fun loadMoreSearchVideos() {
        val state = _uiState.value
        val q = state.searchQuery.trim()
        if (q.isEmpty() || state.isSearching || state.isLoadingMoreSearchVideos || !state.hasMoreSearchVideos || !repository.isNetworkAvailable()) {
            return
        }
        val nextPage = state.searchVideoPage + 1
        searchLoadMoreJob?.cancel()
        searchLoadMoreJob = viewModelScope.launch {
            _uiState.update { it.copy(isLoadingMoreSearchVideos = true) }
            try {
                val (videoResults, _) = executeUpstreamSearch(q, page = nextPage)
                indexVideos(videoResults)
                _uiState.update { cur ->
                    if (cur.searchQuery.trim() != q) {
                        cur.copy(isLoadingMoreSearchVideos = false)
                    } else {
                        val existingIds = cur.searchResults.map { it.id }.toSet()
                        val fresh = videoResults.filterNot { existingIds.contains(it.id) }
                        cur.copy(
                            searchResults = (cur.searchResults + fresh).distinctBy { it.id },
                            searchVideoPage = if (fresh.isNotEmpty()) nextPage else cur.searchVideoPage,
                            hasMoreSearchVideos = videoResults.isNotEmpty() && fresh.isNotEmpty(),
                            isLoadingMoreSearchVideos = false
                        )
                    }
                }
            } catch (ce: CancellationException) {
                throw ce
            } catch (_: Throwable) {
            } finally {
                _uiState.update { it.copy(isLoadingMoreSearchVideos = false) }
            }
        }
    }

    fun loadMoreSearchPosts() {
        val state = _uiState.value
        val q = state.searchQuery.trim()
        if (q.isEmpty() || state.isSearching || state.isLoadingMoreSearchPosts || !state.hasMoreSearchPosts || !repository.isNetworkAvailable()) {
            return
        }
        val nextPage = state.searchPostPage + 1
        searchPostLoadMoreJob?.cancel()
        searchPostLoadMoreJob = viewModelScope.launch {
            _uiState.update { it.copy(isLoadingMoreSearchPosts = true) }
            try {
                val (_, postResults) = executeUpstreamSearch(q, page = nextPage)
                _uiState.update { cur ->
                    if (cur.searchQuery.trim() != q) {
                        cur.copy(isLoadingMoreSearchPosts = false)
                    } else {
                        val existingIds = cur.searchPostResults.map { it.id }.toSet()
                        val fresh = postResults.filterNot { existingIds.contains(it.id) }
                        cur.copy(
                            searchPostResults = (cur.searchPostResults + fresh).distinctBy { it.id },
                            searchPostPage = if (fresh.isNotEmpty()) nextPage else cur.searchPostPage,
                            hasMoreSearchPosts = postResults.isNotEmpty() && fresh.isNotEmpty(),
                            isLoadingMoreSearchPosts = false
                        )
                    }
                }
            } catch (ce: CancellationException) {
                throw ce
            } catch (_: Throwable) {
            } finally {
                _uiState.update { it.copy(isLoadingMoreSearchPosts = false) }
            }
        }
    }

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

    fun resolveFollowedCreators(state: AuraUiState = _uiState.value): List<Author> {
        if (state.follows.isEmpty()) return emptyList()
        val byId = LinkedHashMap<Int, Author>()
        val candidates = buildList {
            state.detailCache.values.forEach { add(it.author) }
            state.communityPosts.forEach { add(it.author) }
            state.searchPostResults.forEach { add(it.author) }
            state.knownVideos.values.forEach { add(it.author) }
            state.homeCatalog.forEach { add(it.author) }
            state.shortDramas.forEach { add(it.author) }
            state.animeDramas.forEach { add(it.author) }
        }
        candidates.forEach { author ->
            if (author.name.isNotBlank() || author.id > 0) {
                val resolvedId = resolveAuthorId(author)
                if (state.follows.contains(resolvedId)) {
                    val existing = byId[resolvedId]
                    val displayName = author.name.ifBlank { existing?.name ?: "Creator #$resolvedId" }
                    val avatar = author.avatar.ifBlank { existing?.avatar.orEmpty() }
                    val followers = maxOf(author.followers, existing?.followers ?: 0)
                    byId[resolvedId] = Author(
                        id = resolvedId,
                        name = displayName,
                        avatar = avatar,
                        followers = followers,
                        isFollowing = true
                    )
                }
            }
        }
        state.follows.forEach { followId ->
            if (!byId.containsKey(followId)) {
                byId[followId] = Author(
                    id = followId,
                    name = if (followId == resolveAuthorId(Author(0, "AuraStream Studio"))) {
                        "AuraStream Studio"
                    } else {
                        "Creator Studio"
                    },
                    isFollowing = true
                )
            }
        }
        return byId.values.toList()
    }

    fun setRankingType(type: String) {
        val switching = _uiState.value.rankingType != type
        if (switching) {
            com.aurastream.app.data.AuraAdsManager.onBrowseActionTriggered()
        }
        rankingJob?.cancel()
        _uiState.update { it.copy(rankingType = type) }
        rankingJob = viewModelScope.launch {
            val items = api.fetchRankings(type)
            _uiState.update { cur ->
                if (cur.rankingType != type) return@update cur
                if (items.isNotEmpty() || switching) {
                    cur.copy(rankingItems = items)
                } else {
                    cur
                }
            }
        }
    }

    fun runSystemHealthDiagnostics() {
        val appCtx = repository.appContext ?: return
        if (_uiState.value.isRunningSystemHealthCheck) return
        viewModelScope.launch(Dispatchers.IO) {
            _uiState.update { it.copy(isRunningSystemHealthCheck = true) }
            try {
                val report = SystemHealthChecker.runDiagnostics(appCtx)
                _uiState.update { it.copy(systemHealthReport = report, isRunningSystemHealthCheck = false) }
            } catch (ce: CancellationException) {
                throw ce
            } catch (t: Throwable) {
                _uiState.update { it.copy(isRunningSystemHealthCheck = false) }
                showToast("Health check failed: ${t.message?.take(60) ?: "unknown error"}")
            }
        }
    }



    fun toggleMute() {
        _uiState.update { it.copy(isMuted = !it.isMuted) }
    }

    fun setMuted(muted: Boolean) {
        if (_uiState.value.isMuted == muted) return
        _uiState.update { it.copy(isMuted = muted) }
    }

    fun setPlaybackSpeed(speed: Float) {
        _uiState.update { it.copy(playbackSpeed = speed) }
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

    internal fun applyTranslationDelta(delta: TranslationBatchDelta) {
        if (delta.fallbackToTranslated.isEmpty() && delta.rawToTranslated.isEmpty()) return
        fun resolveText(current: String): String {
            if (current.isBlank()) return current
            delta.fallbackToTranslated[current]?.let { return it }
            delta.rawToTranslated[current]?.let { return it }
            return current
        }
        fun patchCard(card: VideoCard): VideoCard {
            val newTitle = resolveText(card.title)
            val newDesc = resolveText(card.description)
            val newAuthorName = resolveText(card.author.name)
            var tagsChanged = false
            val newTags = card.tags.map { tag ->
                val mapped = resolveText(tag)
                if (mapped != tag) tagsChanged = true
                mapped
            }
            if (newTitle == card.title && newDesc == card.description && newAuthorName == card.author.name && !tagsChanged) {
                return card
            }
            return card.copy(
                title = newTitle,
                description = newDesc,
                tags = if (tagsChanged) newTags else card.tags,
                author = if (newAuthorName != card.author.name) card.author.copy(name = newAuthorName) else card.author
            )
        }
        fun patchDetail(detail: Detail): Detail {
            val newTitle = resolveText(detail.title)
            val newDesc = resolveText(detail.description)
            val newAuthorName = resolveText(detail.author.name)
            var tagsChanged = false
            val newTags = detail.tags.map { tag ->
                val mapped = resolveText(tag)
                if (mapped != tag) tagsChanged = true
                mapped
            }
            var episodesChanged = false
            val newEpisodes = detail.episodes.map { ep ->
                val mappedTitle = resolveText(ep.title)
                if (mappedTitle != ep.title) {
                    episodesChanged = true
                    ep.copy(title = mappedTitle)
                } else {
                    ep
                }
            }
            if (newTitle == detail.title && newDesc == detail.description && newAuthorName == detail.author.name && !tagsChanged && !episodesChanged) {
                return detail
            }
            return detail.copy(
                title = newTitle,
                description = newDesc,
                tags = if (tagsChanged) newTags else detail.tags,
                episodes = if (episodesChanged) newEpisodes else detail.episodes,
                author = if (newAuthorName != detail.author.name) detail.author.copy(name = newAuthorName) else detail.author
            )
        }
        fun patchPost(post: PostItem): PostItem {
            val newTitle = resolveText(post.title)
            val newDesc = resolveText(post.desc)
            val newContent = resolveText(post.content)
            val newAuthorName = resolveText(post.author.name)
            var tagsChanged = false
            val newTags = post.tags.map { tag ->
                val mapped = resolveText(tag)
                if (mapped != tag) tagsChanged = true
                mapped
            }
            if (newTitle == post.title && newDesc == post.desc && newContent == post.content && newAuthorName == post.author.name && !tagsChanged) {
                return post
            }
            return post.copy(
                title = newTitle,
                desc = newDesc,
                content = newContent,
                tags = if (tagsChanged) newTags else post.tags,
                author = if (newAuthorName != post.author.name) post.author.copy(name = newAuthorName) else post.author
            )
        }
        _uiState.update { st ->
            st.copy(
                homeCatalog = st.homeCatalog.map(::patchCard),
                shortDramas = st.shortDramas.map(::patchCard),
                animeDramas = st.animeDramas.map(::patchCard),
                knownVideos = st.knownVideos.mapValues { (_, c) -> patchCard(c) },
                detailCache = st.detailCache.mapValues { (_, d) -> patchDetail(d) },
                playInfoCache = st.playInfoCache.mapValues { (_, info) ->
                    val newTitle = resolveText(info.title)
                    var cuesChanged = false
                    val newSubtitles = info.subtitles.map { cue ->
                        val mapped = resolveText(cue.text)
                        if (mapped != cue.text) {
                            cuesChanged = true
                            cue.copy(text = mapped)
                        } else {
                            cue
                        }
                    }
                    if (newTitle == info.title && !cuesChanged) info
                    else info.copy(
                        title = newTitle,
                        subtitles = if (cuesChanged) newSubtitles else info.subtitles
                    )
                },
                channelVideos = st.channelVideos.mapValues { (_, list) -> list.map(::patchCard) },
                tagVideos = st.tagVideos.mapValues { (_, list) -> list.map(::patchCard) },
                topicVideos = st.topicVideos.mapValues { (_, list) -> list.map(::patchCard) },
                searchResults = st.searchResults.map(::patchCard),
                searchKeywords = st.searchKeywords.map(::resolveText),
                rankingItems = st.rankingItems.map { r ->
                    val newTitle = resolveText(r.title)
                    val newCateName = resolveText(r.cateName)
                    val newTags = r.tags.map(::resolveText)
                    if (newTitle == r.title && newCateName == r.cateName && newTags == r.tags) r
                    else r.copy(title = newTitle, cateName = newCateName, tags = newTags)
                },
                hotSearches = st.hotSearches.map { h ->
                    val newTitle = resolveText(h.title)
                    if (newTitle == h.title) h else h.copy(title = newTitle)
                },
                relatedByVideo = st.relatedByVideo.mapValues { (_, list) -> list.map(::patchCard) },
                creatorVideos = st.creatorVideos.mapValues { (_, list) -> list.map(::patchCard) },
                creatorPosts = st.creatorPosts.mapValues { (_, list) -> list.map(::patchPost) },
                topics = st.topics.map { t ->
                    val newTitle = resolveText(t.title)
                    val newIntro = resolveText(t.intro)
                    if (newTitle == t.title && newIntro == t.intro) t else t.copy(title = newTitle, intro = newIntro)
                },
                tagGroups = st.tagGroups.map { group ->
                    val newGroupName = resolveText(group.name)
                    var tagsChanged = false
                    val newGroupTags = group.tags.map { tag ->
                        val newTagName = resolveText(tag.name)
                        if (newTagName != tag.name) {
                            tagsChanged = true
                            tag.copy(name = newTagName)
                        } else tag
                    }
                    if (newGroupName == group.name && !tagsChanged) group
                    else group.copy(
                        name = newGroupName,
                        tags = if (tagsChanged) newGroupTags else group.tags
                    )
                },
                communityPosts = st.communityPosts.map(::patchPost),
                searchPostResults = st.searchPostResults.map(::patchPost),
                postDetailCache = st.postDetailCache.mapValues { (_, p) -> patchPost(p) },
                commentsByVideo = st.commentsByVideo.mapValues { (_, list) ->
                    list.map { c ->
                        val newText = resolveText(c.text)
                        val newNick = resolveText(c.nickname)
                        if (newText == c.text && newNick == c.nickname) c else c.copy(text = newText, nickname = newNick)
                    }
                },
                history = st.history.map { h ->
                    val newTitle = resolveText(h.title)
                    if (newTitle == h.title) h else h.copy(title = newTitle)
                },
                offlineEpisodes = st.offlineEpisodes.map { ep ->
                    val newTitle = resolveText(ep.title)
                    if (newTitle == ep.title) ep else ep.copy(title = newTitle)
                },
                activeDownloads = st.activeDownloads.mapValues { (_, dl) ->
                    val base = dl.title.substringBefore(" - EP")
                    val suffix = dl.title.removePrefix(base)
                    val mappedBase = resolveText(base)
                    if (mappedBase == base) dl else dl.copy(title = "$mappedBase$suffix")
                },
                subScreenStack = st.subScreenStack.map { sub ->
                    when (sub) {
                        is SubScreen.ContextFeed -> sub.copy(
                            title = resolveText(sub.title),
                            items = sub.items.map(::patchCard)
                        )
                        is SubScreen.PostDetail -> sub.copy(post = patchPost(sub.post))
                        else -> sub
                    }
                }
            )
        }
    }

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
        val preferHevcNow = when (mode) {
            StreamQualityMode.HIGH -> true
            StreamQualityMode.DATA_SAVER -> false
            StreamQualityMode.AUTO -> currentState.preferHevc
        }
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
        saveLocalOnly()
        scheduleCloudSettingsSync()
        val toastText = when (mode) {
            VideoScaleMode.SHORTS -> "Screen Fit: Shorts"
            VideoScaleMode.FILL -> "Screen Fit: Fill Full Screen"
            VideoScaleMode.FIT -> "Screen Fit: Original Fit"
        }
        showToast(toastText)
    }

    fun startSleepTimer(minutes: Int) {
        sleepTimerJob?.cancel()
        if (minutes <= 0) {
            _uiState.update { it.copy(sleepTimerRemainingSec = 0) }
            showToast("Sleep timer off")
            return
        }
        val totalSec = minutes * 60
        val deadlineNano = System.nanoTime() + totalSec * 1_000_000_000L
        _uiState.update { it.copy(sleepTimerRemainingSec = totalSec) }
        showToast("Sleep timer set for $minutes min")
        sleepTimerJob = viewModelScope.launch {
            var remaining = totalSec
            while (remaining > 0) {
                currentCoroutineContext().ensureActive()
                delay(1000)
                currentCoroutineContext().ensureActive()
                val leftNano = (deadlineNano - System.nanoTime()).coerceAtLeast(0L)
                remaining = ((leftNano + 999_999_999L) / 1_000_000_000L).toInt().coerceAtMost(remaining - 1).coerceAtLeast(0)
                _uiState.update { it.copy(sleepTimerRemainingSec = remaining) }
            }
            currentCoroutineContext().ensureActive()
            _uiState.update {
                it.copy(
                    sleepTimerRemainingSec = 0,
                    sleepTimerTriggeredCount = it.sleepTimerTriggeredCount + 1
                )
            }
            showToast("Sleep timer reached · Playback paused")
        }
    }

    fun resolveCommunityPostVideoId(post: PostItem): Int {
        val merged = _uiState.value.postDetailCache[post.id] ?: post
        return if (merged.videoId > 0) merged.videoId else (COMMUNITY_POST_VIDEO_ID_OFFSET + merged.id)
    }

    private fun mergePostDetails(base: PostItem, remote: PostItem): PostItem {
        return base.copy(
            title = remote.title.ifBlank { base.title },
            desc = remote.desc.ifBlank { base.desc },
            content = remote.content.ifBlank { base.content },
            cover = remote.cover.ifBlank { base.cover },
            tags = remote.tags.ifEmpty { base.tags },
            hot = maxOf(base.hot, remote.hot),
            videoUrl = remote.videoUrl.ifBlank { base.videoUrl },
            videoId = if (remote.videoId > 0) remote.videoId else base.videoId,
            author = if (remote.author.name.isNotBlank()) remote.author else base.author,
            likeCount = maxOf(base.likeCount, remote.likeCount),
            commentCount = maxOf(base.commentCount, remote.commentCount),
            collectCount = maxOf(base.collectCount, remote.collectCount),
            createdAt = remote.createdAt.ifBlank { base.createdAt }
        )
    }

    private fun buildCommunityVideoCard(post: PostItem, videoId: Int): VideoCard {
        val existing = _uiState.value.knownVideos[videoId]
        if (existing != null) return existing
        return VideoCard(
            id = videoId,
            title = post.title,
            cover = post.cover,
            description = post.content.ifBlank { post.desc },
            tags = post.tags,
            episodeCount = 1,
            totalEpisodes = 1,
            hot = post.hot,
            likeCount = post.likeCount,
            collectCount = post.collectCount,
            commentCount = post.commentCount,
            author = post.author
        )
    }

    fun loadPostDetail(post: PostItem) {
        if (post.id <= 0) return
        viewModelScope.launch {
            val remote = runSuspendCatching { api.fetchPostDetail(post.id) }.getOrNull()
            val merged = if (remote != null) mergePostDetails(post, remote) else post
            _uiState.update { state ->
                state.copy(postDetailCache = state.postDetailCache + (post.id to merged))
            }
            if (merged.videoId > 0) {
                ensureVideoDetailLoaded(merged.videoId, 1)
            }
        }
    }

    private suspend fun resolveCommunityPostTarget(post: PostItem): Pair<VideoCard, PlayInfo?>? {
        val cached = _uiState.value.postDetailCache[post.id] ?: post
        var resolved = cached
        if (resolved.videoUrl.isBlank() && resolved.videoId <= 0) {
            val remote = runSuspendCatching { api.fetchPostDetail(post.id) }.getOrNull()
            if (remote != null) {
                resolved = mergePostDetails(resolved, remote)
                _uiState.update { state ->
                    state.copy(postDetailCache = state.postDetailCache + (post.id to resolved))
                }
            }
        }
        val targetVideoId = if (resolved.videoId > 0) resolved.videoId else (COMMUNITY_POST_VIDEO_ID_OFFSET + resolved.id)

        // 1. Direct video URL attached to thread
        if (resolved.videoUrl.isNotBlank()) {
            val card = buildCommunityVideoCard(resolved, targetVideoId)
            val info = PlayInfo(
                id = targetVideoId,
                epNum = 1,
                duration = 0,
                title = resolved.title,
                videoUrl = resolved.videoUrl
            )
            return card to info
        }
        // 2. Linked drama videoId
        if (resolved.videoId > 0) {
            val card = buildCommunityVideoCard(resolved, resolved.videoId)
            return card to null
        }
        // 3. Fallback: strictly match a drama whose normalized title matches the post title (never use post.id as a videoId)
        val cleanTitle = resolved.title.trim()
        if (cleanTitle.length >= 2) {
            val normalizedTarget = cleanTitle.lowercase()
            val candidates = runSuspendCatching { api.searchVideos(cleanTitle) }.getOrDefault(emptyList())
            val matched = candidates.firstOrNull { candidate ->
                val candidateNorm = candidate.title.trim().lowercase()
                candidateNorm == normalizedTarget ||
                    (normalizedTarget.length >= 4 && (candidateNorm.contains(normalizedTarget) || normalizedTarget.contains(candidateNorm)))
            }
            if (matched != null) {
                val updated = resolved.copy(videoId = matched.id)
                _uiState.update { state ->
                    state.copy(
                        postDetailCache = state.postDetailCache + (post.id to updated),
                        knownVideos = state.knownVideos + (matched.id to matched)
                    )
                }
                return matched to null
            }
        }
        return null
    }

    fun watchCommunityPostVideo(post: PostItem) {
        val resolved = _uiState.value.postDetailCache[post.id] ?: post
        val targetVideoId = resolveCommunityPostVideoId(resolved)
        // Instant offline playback if already saved
        val offlineSaved = _uiState.value.offlineEpisodes.firstOrNull {
            it.videoId == targetVideoId && it.epNum == 1
        }
        if (offlineSaved != null && _uiState.value.verifiedOfflineKeys.contains(targetVideoId to 1)) {
            val card = buildCommunityVideoCard(resolved, targetVideoId)
            openDramaInFeed(card, listOf(card), epNum = 1)
            return
        }
        viewModelScope.launch {
            val target = resolveCommunityPostTarget(resolved)
            if (target == null) {
                showToast("No playable video attached to this thread")
                return@launch
            }
            val (card, directPlayInfo) = target
            if (directPlayInfo != null) {
                _uiState.update { state ->
                    state.copy(
                        playInfoCache = state.playInfoCache + ("${card.id}:1" to directPlayInfo),
                        knownVideos = state.knownVideos + (card.id to card)
                    )
                }
            }
            openDramaInFeed(card, listOf(card), epNum = 1)
        }
    }

    fun downloadCommunityPostVideo(post: PostItem) {
        val resolved = _uiState.value.postDetailCache[post.id] ?: post
        val targetVideoId = resolveCommunityPostVideoId(resolved)
        val key = "$targetVideoId:1"

        // If already saved offline, open it cleanly or notify user
        val existingOffline = _uiState.value.offlineEpisodes.firstOrNull {
            it.videoId == targetVideoId && it.epNum == 1
        }
        if (existingOffline != null && _uiState.value.verifiedOfflineKeys.contains(targetVideoId to 1)) {
            showToast("Saved offline · Opening Download Folder")
            pushSubScreen(SubScreen.Downloads(0))
            return
        }

        // If already in active downloads queue, toggle pause/resume cleanly
        if (_uiState.value.activeDownloads.containsKey(key)) {
            togglePauseDownload(key)
            return
        }

        // Fast-path when videoUrl or videoId is already known
        if (resolved.videoUrl.isNotBlank()) {
            val card = buildCommunityVideoCard(resolved, targetVideoId)
            val info = PlayInfo(
                id = targetVideoId,
                epNum = 1,
                duration = 0,
                title = resolved.title,
                videoUrl = resolved.videoUrl
            )
            _uiState.update { state ->
                state.copy(
                    playInfoCache = state.playInfoCache + ("${card.id}:1" to info),
                    knownVideos = state.knownVideos + (card.id to card)
                )
            }
            downloadEpisodeOffline(card, epNum = 1)
            return
        }
        if (resolved.videoId > 0) {
            val card = buildCommunityVideoCard(resolved, resolved.videoId)
            downloadEpisodeOffline(card, epNum = 1)
            return
        }

        // Resolve asynchronously from post detail / linked video
        if (!repository.isNetworkAvailable()) {
            showToast("Offline · Connect to the internet to download this thread video")
            return
        }
        showToast("Resolving thread video for download...")
        viewModelScope.launch {
            val target = resolveCommunityPostTarget(resolved)
            if (target == null) {
                showToast("No downloadable video attached to this thread")
                return@launch
            }
            val (card, directPlayInfo) = target
            if (directPlayInfo != null) {
                _uiState.update { state ->
                    state.copy(
                        playInfoCache = state.playInfoCache + ("${card.id}:1" to directPlayInfo),
                        knownVideos = state.knownVideos + (card.id to card)
                    )
                }
            }
            downloadEpisodeOffline(card, epNum = 1)
        }
    }

    // Real Offline Media Downloads (MP4 Range-resume & parallel HLS .m3u8 + keys + EXT-X-MAP + segments)
    fun downloadEpisodeOffline(
        video: VideoCard,
        epNum: Int,
        qualityOverride: DownloadQuality? = null,
        silentQueue: Boolean = false
    ) {
        enqueueEpisodeDownload(video = video, epNum = epNum, qualityOverride = qualityOverride, silentQueue = silentQueue)
    }

    private fun enqueueEpisodeDownload(
        video: VideoCard,
        epNum: Int,
        qualityOverride: DownloadQuality? = null,
        silentQueue: Boolean = false
    ): Boolean {
        val key = "${video.id}:$epNum"
        val existingOffline = _uiState.value.offlineEpisodes.firstOrNull { it.videoId == video.id && it.epNum == epNum }
        if (existingOffline != null) {
            if (AuraRepository.isOfflineMediaPlayable(existingOffline.videoUrl)) {
                if (!silentQueue) showToast("Episode $epNum is already saved offline")
                return true
            } else {
                // Drop corrupted/incomplete offline metadata before re-queueing
                _uiState.update { state ->
                    state.copy(
                        offlineEpisodes = state.offlineEpisodes.filterNot {
                            it.videoId == video.id && it.epNum == epNum
                        },
                        verifiedOfflineKeys = state.verifiedOfflineKeys - (video.id to epNum)
                    )
                }
                saveLocalOnly()
            }
        }
        val existingQueueItem = _uiState.value.activeDownloads[key]
        if (existingQueueItem != null) {
            if (existingQueueItem.failedReason != null) {
                retryDownload(key, silent = silentQueue)
                return true
            }
            val isPausedItem = _uiState.value.isDownloadQueuePaused ||
                pausedDownloadKeys.contains(key) ||
                existingQueueItem.paused
            if (isPausedItem) {
                if (!silentQueue) {
                    togglePauseDownload(key)
                }
                return true
            }
            if (!silentQueue) {
                showToast(
                    if (existingQueueItem.isActivelyDownloading) "Episode $epNum is already downloading"
                    else "Episode $epNum is already in download queue"
                )
            }
            return true
        }
        if (!repository.hasEnoughStorageForDownload()) {
            val freeText = api.formatBytes(repository.availableStorageBytes())
            if (!silentQueue) showToast("Low phone storage ($freeText free) · Free space to download")
            return false
        }
        val initialWaitReason = downloadNetworkWaitReason()
        if (!silentQueue && initialWaitReason != null) {
            showToast("Queued EP $epNum · $initialWaitReason")
        }
        val chosenQuality = qualityOverride ?: _uiState.value.downloadQuality
        pendingQualityByKey[key] = chosenQuality
        retryAttemptByKey.remove(key)
        retryCooldownUntilMs.remove(key)
        retryWakeJobs.remove(key)?.cancel()

        // A direct user download request starts immediately even if older queue items were paused at startup
        if (!silentQueue) {
            if (_uiState.value.isDownloadQueuePaused) {
                _uiState.value.activeDownloads.keys
                    .filter { it != key }
                    .forEach { pausedDownloadKeys.add(it) }
            }
            pausedDownloadKeys.remove(key)
        }

        indexVideos(listOf(video))
        _uiState.update { state ->
            val prev = state.activeDownloads[key]
            val knownMeta = state.knownVideos[video.id]
            val detailMeta = state.detailCache[video.id]
            val bestTitle = sequenceOf(
                video.title,
                knownMeta?.title,
                detailMeta?.title,
                prev?.title?.substringBefore(" - EP")
            ).firstOrNull { !it.isNullOrBlank() && !isGenericDramaTitle(it) }
                ?: video.title.ifBlank { knownMeta?.title.orEmpty() }.ifBlank { "Short Drama" }
            val bestCover = sequenceOf(
                video.cover,
                knownMeta?.cover,
                detailMeta?.cover,
                prev?.cover
            ).firstOrNull { !it.isNullOrBlank() }.orEmpty()
            val queuePausedNow = if (!silentQueue) false else state.isDownloadQueuePaused
            val itemPausedNow = queuePausedNow || pausedDownloadKeys.contains(key)
            val newItem = ActiveDownload(
                key = key,
                videoId = video.id,
                epNum = epNum,
                title = "$bestTitle - EP $epNum",
                cover = bestCover,
                progressPercent = prev?.progressPercent ?: 0,
                speedBytesPerSec = 0L,
                totalBytes = prev?.totalBytes ?: 0L,
                downloadedBytes = prev?.downloadedBytes ?: 0L,
                paused = itemPausedNow,
                waitingReason = if (itemPausedNow) null else initialWaitReason,
                retryCount = 0,
                maxRetries = MAX_AUTO_DOWNLOAD_RETRIES,
                failedReason = null,
                isActivelyDownloading = false
            )
            val baseMap = state.activeDownloads.mapValues { (existingKey, existingItem) ->
                if (!silentQueue && state.isDownloadQueuePaused && existingKey != key) {
                    existingItem.copy(paused = true, speedBytesPerSec = 0L, isActivelyDownloading = false)
                } else {
                    existingItem
                }
            }
            // Place explicit single-episode downloads ahead of unstarted batch items while preserving active items
            val nextActive = if (!silentQueue) {
                LinkedHashMap<String, ActiveDownload>(baseMap.size + 1).apply {
                    baseMap.filterValues { it.isActivelyDownloading }.forEach { (k, v) -> put(k, v) }
                    put(key, newItem)
                    baseMap.forEach { (k, v) -> if (k != key && !v.isActivelyDownloading) put(k, v) }
                }
            } else {
                baseMap + (key to newItem)
            }
            state.copy(
                isDownloadQueuePaused = queuePausedNow,
                manualDownloadRequestCount = if (!silentQueue) state.manualDownloadRequestCount + 1 else state.manualDownloadRequestCount,
                activeDownloads = nextActive
            )
        }
        if (!silentQueue) {
            com.aurastream.app.data.AuraAdsManager.onDownloadTriggered()
        }
        syncBackgroundServiceNotification(_uiState.value)
        saveLocalOnly()
        scheduleDownloadWorkers()
        return true
    }

    private fun resolveDownloadStreamUrl(playInfo: PlayInfo?, chosenQuality: DownloadQuality): String {
        return when {
            chosenQuality == DownloadQuality.HEVC && playInfo?.videoUrlHevc?.startsWith("http") == true -> playInfo.videoUrlHevc
            chosenQuality == DownloadQuality.STANDARD &&
                playInfo?.fallbackVideoUrl?.startsWith("http") == true &&
                playInfo.videoUrl == playInfo.videoUrlHevc -> playInfo.fallbackVideoUrl
            playInfo?.videoUrl?.startsWith("http") == true -> playInfo.videoUrl
            playInfo?.videoUrlHevc?.startsWith("http") == true -> playInfo.videoUrlHevc
            playInfo?.fallbackVideoUrl?.startsWith("http") == true -> playInfo.fallbackVideoUrl
            else -> ""
        }
    }

    private class CorruptOfflineDownloadException(message: String) : IllegalStateException(message)

    private fun resolveAlternateDownloadStreamUrls(playInfo: PlayInfo?, excludeUrls: Set<String>): List<String> {
        if (playInfo == null) return emptyList()
        return listOf(playInfo.videoUrl, playInfo.fallbackVideoUrl, playInfo.videoUrlHevc)
            .filter { it.startsWith("http", ignoreCase = true) && !excludeUrls.contains(it) }
            .distinct()
    }

    private fun canUseDownloadNetwork(): Boolean {
        return repository.isNetworkAvailable() && (!_uiState.value.wifiOnlyDownload || repository.isOnWifi())
    }

    private fun downloadNetworkWaitReason(): String? {
        return when {
            !repository.isNetworkAvailable() -> "Waiting for internet"
            _uiState.value.wifiOnlyDownload && !repository.isOnWifi() -> "Waiting for Wi-Fi"
            else -> null
        }
    }

    private fun updateActiveDownloadItem(key: String, transform: (ActiveDownload) -> ActiveDownload) {
        _uiState.update { state ->
            val cur = state.activeDownloads[key] ?: return@update state
            state.copy(
                activeDownloads = state.activeDownloads + (key to transform(cur))
            )
        }
    }

    private suspend fun awaitDownloadNetworkOrPause(key: String) {
        while (!canUseDownloadNetwork()) {
            if (_uiState.value.isDownloadQueuePaused || pausedDownloadKeys.contains(key)) {
                return
            }
            if (!_uiState.value.activeDownloads.containsKey(key)) {
                return
            }
            withTimeoutOrNull(1000L) {
                networkWakeFlow.firstOrNull()
            }
        }
    }

    private fun markDownloadFailed(
        key: String,
        partialBytes: Long,
        reason: String,
        silentQueue: Boolean,
        expectedJob: Job? = null
    ) {
        synchronized(downloadSchedulerLock) {
            if (expectedJob != null) {
                downloadJobs.remove(key, expectedJob)
            } else {
                downloadJobs.remove(key)
            }
        }
        pausedDownloadKeys.remove(key)
        retryAttemptByKey.remove(key)
        retryCooldownUntilMs.remove(key)
        retryWakeJobs.remove(key)?.cancel()
        val friendlyReason = formatFriendlyDownloadError(reason)
        updateActiveDownloadItem(key) { cur ->
            val mergedBytes = maxOf(cur.downloadedBytes, partialBytes)
            val (safeDown, safeTotal, safePct) = reconcileDownloadProgress(
                downloadedBytes = mergedBytes,
                totalBytes = cur.totalBytes,
                reportedPercent = cur.progressPercent
            )
            cur.copy(
                paused = false,
                isActivelyDownloading = false,
                speedBytesPerSec = 0L,
                downloadedBytes = safeDown,
                totalBytes = safeTotal,
                progressPercent = safePct,
                failedReason = friendlyReason,
                waitingReason = null
            )
        }
        _uiState.update { state ->
            state.copy(playInfoCache = state.playInfoCache - key)
        }
        syncBackgroundServiceNotification(_uiState.value)
        saveLocalOnly()
        if (!silentQueue) {
            showToast("Download failed: $friendlyReason")
        }
    }

    /**
     * Picks up to MAX_PARALLEL_DOWNLOADS (2) items strictly in drama-session order so the active drama
     * finishes completely (2 episodes at once) instead of jumping randomly between videos.
     */
    private fun pickNextRunnableDownloadsLocked(
        state: AuraUiState,
        maxToPick: Int,
        nowMs: Long
    ): List<ActiveDownload> {
        if (maxToPick <= 0 || state.isDownloadQueuePaused) return emptyList()
        val runnable = state.activeDownloads.values.filter { item ->
            !pausedDownloadKeys.contains(item.key) &&
                !item.paused &&
                item.failedReason == null &&
                !downloadJobs.containsKey(item.key) &&
                (retryCooldownUntilMs[item.key] ?: 0L) <= nowMs
        }
        if (runnable.isEmpty()) return emptyList()

        val activeVideoIds = state.activeDownloads.values
            .filter { downloadJobs.containsKey(it.key) || it.isActivelyDownloading }
            .map { it.videoId }
            .toMutableSet()

        val remaining = runnable.toMutableList()
        val chosen = ArrayList<ActiveDownload>(maxToPick)

        while (chosen.size < maxToPick && remaining.isNotEmpty()) {
            // 1. Finish partial episodes or episodes belonging to an already-active drama session first
            val sameActiveDrama = if (activeVideoIds.isNotEmpty()) {
                remaining.filter { it.videoId in activeVideoIds }
            } else {
                emptyList()
            }
            val nextPick = if (sameActiveDrama.isNotEmpty()) {
                sameActiveDrama.sortedWith(
                    compareByDescending<ActiveDownload> { it.downloadedBytes > 0L }
                        .thenByDescending { it.progressPercent }
                        .thenBy { it.epNum }
                ).first()
            } else {
                // 2. Otherwise pick the drama of the highest-progress partial episode on disk (completing interrupted dramas first)
                val bestPartial = remaining
                    .filter { it.downloadedBytes > 0L }
                    .maxWithOrNull(compareBy<ActiveDownload> { it.progressPercent }.thenBy { -it.epNum })
                val targetVideoId = bestPartial?.videoId ?: remaining.first().videoId
                remaining
                    .filter { it.videoId == targetVideoId }
                    .sortedWith(
                        compareByDescending<ActiveDownload> { it.downloadedBytes > 0L }
                            .thenByDescending { it.progressPercent }
                            .thenBy { it.epNum }
                    )
                    .first()
            }
            chosen.add(nextPick)
            activeVideoIds.add(nextPick.videoId)
            remaining.removeAll { it.key == nextPick.key }
        }
        return chosen
    }

    private fun scheduleDownloadWorkers() {
        val toLaunch = mutableListOf<Pair<ActiveDownload, Job>>()
        synchronized(downloadSchedulerLock) {
            // Only prune completed/cancelled jobs — never prune CoroutineStart.LAZY jobs still awaiting .start()
            downloadJobs.entries.removeAll { it.value.isCompleted || it.value.isCancelled }
            val availableSlots = (MAX_PARALLEL_DOWNLOADS - downloadJobs.size).coerceAtLeast(0)
            if (availableSlots <= 0) return

            val state = _uiState.value
            val now = monotonicClockMs()
            val picks = pickNextRunnableDownloadsLocked(state, availableSlots, now)
            if (picks.isEmpty()) return

            for (item in picks) {
                val job = createDownloadWorkerJob(item)
                downloadJobs[item.key] = job
                toLaunch.add(item to job)
            }
        }
        if (toLaunch.isNotEmpty()) {
            val nowLaunchMs = monotonicClockMs()
            val launchByKey = toLaunch.associate { (item, job) -> item.key to job }
            toLaunch.forEach { (item, _) ->
                lastWorkerProgressMs[item.key] = item.downloadedBytes to nowLaunchMs
            }
            _uiState.update { state ->
                if (state.isDownloadQueuePaused) return@update state
                state.copy(
                    activeDownloads = state.activeDownloads.mapValues { (k, cur) ->
                        val job = launchByKey[k]
                        if (job != null && !job.isCancelled && !pausedDownloadKeys.contains(k) && !cur.paused) {
                            val retryAttempt = retryAttemptByKey[k] ?: 0
                            val retryMax = cur.maxRetries.coerceAtLeast(1)
                            cur.copy(
                                isActivelyDownloading = true,
                                paused = false,
                                failedReason = null,
                                retryCount = retryAttempt,
                                waitingReason = if (retryAttempt > 0) "Retry $retryAttempt/$retryMax" else null
                            )
                        } else cur
                    }
                )
            }
            syncBackgroundServiceNotification(_uiState.value)
            toLaunch.forEach { (item, job) ->
                if (!_uiState.value.isDownloadQueuePaused && !pausedDownloadKeys.contains(item.key) && !job.isCancelled) {
                    job.start()
                } else {
                    lastWorkerProgressMs.remove(item.key)
                    synchronized(downloadSchedulerLock) {
                        downloadJobs.remove(item.key, job)
                    }
                    job.cancel()
                }
            }
            prefetchNextQueuedPlayInfo(_uiState.value)
        }
    }

    /**
     * Proactively resolves stream metadata for up to MAX_PARALLEL_DOWNLOADS (2) next waiting episodes
     * in the download queue while current episodes are transferring, eliminating the inter-episode API gap.
     */
    private fun prefetchNextQueuedPlayInfo(state: AuraUiState) {
        if (state.isDownloadQueuePaused || !canUseDownloadNetwork()) return
        val nextItems = synchronized(downloadSchedulerLock) {
            pickNextRunnableDownloadsLocked(
                state = state,
                maxToPick = MAX_PARALLEL_DOWNLOADS,
                nowMs = monotonicClockMs()
            )
        }
        for (nextItem in nextItems) {
            val nextKey = nextItem.key
            val existingCached = state.playInfoCache[nextKey]
            val existingUrl = resolveDownloadStreamUrl(existingCached, pendingQualityByKey[nextKey] ?: state.downloadQuality)
            if (existingCached != null && existingUrl.isNotBlank() && !api.isSignedUrlLikelyExpired(existingUrl)) {
                continue
            }
            if (!prefetchingPlayInfoKeys.add(nextKey)) continue
            viewModelScope.launch(Dispatchers.IO) {
                try {
                    if (_uiState.value.isDownloadQueuePaused || pausedDownloadKeys.contains(nextKey) || !canUseDownloadNetwork()) {
                        return@launch
                    }
                    val forceRefresh = existingCached != null
                    val fetched = runSuspendCatching {
                        api.fetchPlayInfo(nextItem.videoId, nextItem.epNum, forceRefresh = forceRefresh)
                    }.getOrNull()
                    if (fetched != null) {
                        _uiState.update { st ->
                            st.copy(
                                playInfoCache = boundedMapPut(
                                    st.playInfoCache,
                                    nextKey,
                                    fetched,
                                    DeviceMemoryProfile.current().maxVideoCacheEntries
                                )
                            )
                        }
                    }
                } finally {
                    prefetchingPlayInfoKeys.remove(nextKey)
                }
            }
        }
    }

    private fun resolveVideoCardForItem(item: ActiveDownload): VideoCard {
        val cleanTitle = item.title.substringBefore(" - EP").ifBlank { item.title }
        val snap = _uiState.value
        val matched = snap.knownVideos[item.videoId]
            ?: snap.homeCatalog.firstOrNull { it.id == item.videoId }
            ?: snap.shortDramas.firstOrNull { it.id == item.videoId }
            ?: snap.animeDramas.firstOrNull { it.id == item.videoId }
        return if (matched != null) {
            val bestTitle = if (isGenericDramaTitle(matched.title) && !isGenericDramaTitle(cleanTitle)) cleanTitle else matched.title
            matched.copy(
                title = bestTitle,
                cover = matched.cover.ifBlank { item.cover }
            )
        } else {
            VideoCard(
                id = item.videoId,
                title = cleanTitle,
                cover = item.cover,
                episodeCount = maxOf(item.epNum, 1),
                totalEpisodes = maxOf(item.epNum, 1)
            )
        }
    }

    private fun createDownloadWorkerJob(itemSnapshot: ActiveDownload): Job {
        val key = itemSnapshot.key
        val epNum = itemSnapshot.epNum
        val chosenQuality = pendingQualityByKey[key] ?: _uiState.value.downloadQuality
        val silentQueue = true
        val qualityLabel = when (chosenQuality) {
            DownloadQuality.HEVC -> "HEVC HD"
            DownloadQuality.STANDARD -> "Standard HD"
            DownloadQuality.AUTO -> if (api.preferHevc) "Auto (HEVC)" else "Auto HD"
        }

        return viewModelScope.launch(Dispatchers.IO, start = CoroutineStart.LAZY) {
            val selfJob = currentCoroutineContext()[Job]
            val video = resolveVideoCardForItem(itemSnapshot)
            val autoRetryAttempt = retryAttemptByKey[key] ?: 0
            try {
                if (_uiState.value.isDownloadQueuePaused || pausedDownloadKeys.contains(key)) {
                    throw AuraApiClient.DownloadSlotYieldedException()
                }
                if (!canUseDownloadNetwork()) {
                    val waitMsg = downloadNetworkWaitReason() ?: "Waiting for internet"
                    updateActiveDownloadItem(key) { cur ->
                        cur.copy(
                            isActivelyDownloading = false,
                            paused = false,
                            failedReason = null,
                            speedBytesPerSec = 0L,
                            waitingReason = waitMsg
                        )
                    }
                    syncBackgroundServiceNotification(_uiState.value)
                    awaitDownloadNetworkOrPause(key)
                    if (_uiState.value.isDownloadQueuePaused || pausedDownloadKeys.contains(key) ||
                        !_uiState.value.activeDownloads.containsKey(key)
                    ) {
                        return@launch
                    }
                    updateActiveDownloadItem(key) { cur ->
                        cur.copy(isActivelyDownloading = true, waitingReason = null)
                    }
                    syncBackgroundServiceNotification(_uiState.value)
                }
                if (!repository.hasEnoughStorageForDownload()) {
                    val freeText = api.formatBytes(repository.availableStorageBytes())
                    val partial = repository.measureDirectoryBytes(File(repository.offlineMediaDir(), "${video.id}_ep$epNum"))
                    markDownloadFailed(key, partial, "Low phone storage ($freeText free)", silentQueue, selfJob)
                    return@launch
                }

                val cachedPlayInfo = _uiState.value.playInfoCache[key]
                var playInfo = if (autoRetryAttempt == 0 && cachedPlayInfo != null) {
                    cachedPlayInfo
                } else {
                    api.fetchPlayInfo(video.id, epNum, forceRefresh = autoRetryAttempt > 0)?.also { fetched ->
                        _uiState.update { st ->
                            st.copy(
                                playInfoCache = boundedMapPut(
                                    st.playInfoCache,
                                    key,
                                    fetched,
                                    DeviceMemoryProfile.current().maxVideoCacheEntries
                                )
                            )
                        }
                    }
                }
                var streamUrl = resolveDownloadStreamUrl(playInfo, chosenQuality)
                if ((streamUrl.isBlank() || api.isSignedUrlLikelyExpired(streamUrl)) &&
                    cachedPlayInfo != null &&
                    autoRetryAttempt == 0
                ) {
                    playInfo = api.fetchPlayInfo(video.id, epNum, forceRefresh = true)?.also { fetched ->
                        _uiState.update { st ->
                            st.copy(
                                playInfoCache = boundedMapPut(
                                    st.playInfoCache,
                                    key,
                                    fetched,
                                    DeviceMemoryProfile.current().maxVideoCacheEntries
                                )
                            )
                        }
                    }
                    streamUrl = resolveDownloadStreamUrl(playInfo, chosenQuality)
                }
                if (streamUrl.isBlank()) {
                    throw IllegalStateException(
                        api.lastNetworkError ?: "Unable to resolve stream URL for EP $epNum"
                    )
                }

                val targetDir = File(repository.offlineMediaDir(), "${video.id}_ep${epNum}")

                suspend fun runDownloadAttempt(url: String, headers: Map<String, String>): Pair<File, Long> {
                    var lastUiProgressEmitMs = 0L
                    var lastEmittedPaused = false
                    return api.downloadEpisodeMedia(
                        streamUrl = url,
                        headers = headers,
                        targetDir = targetDir,
                        appContext = repository.appContext,
                        isPaused = { _uiState.value.isDownloadQueuePaused || pausedDownloadKeys.contains(key) },
                        shouldYieldSlot = {
                            _uiState.value.isDownloadQueuePaused || pausedDownloadKeys.contains(key)
                        },
                        canUseNetwork = { canUseDownloadNetwork() },
                        networkWaitReason = { downloadNetworkWaitReason() },
                        waitSignal = networkWakeFlow,
                        onWaitingChanged = { reason ->
                            updateActiveDownloadItem(key) { cur ->
                                cur.copy(
                                    waitingReason = reason,
                                    isActivelyDownloading = reason == null && !cur.paused && cur.failedReason == null,
                                    speedBytesPerSec = if (reason != null) 0L else cur.speedBytesPerSec
                                )
                            }
                            syncBackgroundServiceNotification(_uiState.value)
                        }
                    ) { downloaded, estTotal, pct, speed ->
                        val isPausedNow = _uiState.value.isDownloadQueuePaused || pausedDownloadKeys.contains(key)
                        val now = monotonicClockMs()
                        val shouldEmit = pct >= 100 ||
                            lastUiProgressEmitMs == 0L ||
                            isPausedNow != lastEmittedPaused ||
                            (now - lastUiProgressEmitMs >= 350L)
                        if (shouldEmit) {
                            lastUiProgressEmitMs = now
                            lastEmittedPaused = isPausedNow
                            val (safeDown, safeTotal, safePct) = reconcileDownloadProgress(
                                downloadedBytes = downloaded,
                                totalBytes = estTotal,
                                reportedPercent = pct
                            )
                            lastWorkerProgressMs[key] = safeDown to now
                            _uiState.update { state ->
                                val prev = state.activeDownloads[key] ?: return@update state
                                val preservedWait = prev.waitingReason?.takeUnless { w ->
                                    w.startsWith("Retry", ignoreCase = true) ||
                                        w.startsWith("Retrying", ignoreCase = true) ||
                                        w == "Resuming..."
                                }
                                state.copy(
                                    activeDownloads = state.activeDownloads + (
                                        key to prev.copy(
                                            progressPercent = safePct.coerceIn(1, 100),
                                            speedBytesPerSec = if (isPausedNow) 0L else speed,
                                            totalBytes = safeTotal,
                                            downloadedBytes = safeDown,
                                            paused = isPausedNow,
                                            waitingReason = if (isPausedNow) null else preservedWait,
                                            retryCount = autoRetryAttempt,
                                            maxRetries = MAX_AUTO_DOWNLOAD_RETRIES,
                                            failedReason = null,
                                            isActivelyDownloading = !isPausedNow && preservedWait == null
                                        )
                                        )
                                )
                            }
                            syncBackgroundServiceNotification(_uiState.value)
                        }
                    }
                }

                val initialHeaders = playInfo?.headers.orEmpty()
                val (savedFile, totalBytes) = try {
                    runDownloadAttempt(streamUrl, initialHeaders)
                } catch (primaryErr: Exception) {
                    if (primaryErr is CancellationException || primaryErr is AuraApiClient.DownloadSlotYieldedException) {
                        throw primaryErr
                    }
                    val msg = primaryErr.message.orEmpty()
                    if (msg.contains("Low phone storage", ignoreCase = true)) {
                        throw primaryErr
                    }
                    val isAuthOrLinkErr = cachedPlayInfo != null ||
                        autoRetryAttempt > 0 ||
                        msg.contains("HTTP 403") ||
                        msg.contains("HTTP 410") ||
                        msg.contains("HTTP 401") ||
                        msg.contains("HTTP 404") ||
                        msg.contains("HTTP 400") ||
                        msg.contains("Upstream returned", ignoreCase = true) ||
                        msg.contains("valid HLS playlist", ignoreCase = true) ||
                        msg.contains("Empty body", ignoreCase = true)
                    val triedUrls = linkedSetOf(streamUrl)
                    var lastErr: Exception = primaryErr
                    var recovered: Pair<File, Long>? = null

                    if (canUseDownloadNetwork()) {
                        val refreshedInfo = api.fetchPlayInfo(video.id, epNum, forceRefresh = true)
                        if (refreshedInfo != null) {
                            playInfo = refreshedInfo
                            _uiState.update { st ->
                                st.copy(
                                    playInfoCache = boundedMapPut(
                                        st.playInfoCache,
                                        key,
                                        refreshedInfo,
                                        DeviceMemoryProfile.current().maxVideoCacheEntries
                                    )
                                )
                            }
                            val refreshedUrl = resolveDownloadStreamUrl(refreshedInfo, chosenQuality)
                            val headersChanged = refreshedInfo.headers != initialHeaders
                            if (refreshedUrl.isNotBlank() && (refreshedUrl !in triedUrls || headersChanged || isAuthOrLinkErr)) {
                                streamUrl = refreshedUrl
                                triedUrls.add(refreshedUrl)
                                recovered = try {
                                    runDownloadAttempt(refreshedUrl, refreshedInfo.headers)
                                } catch (e: Exception) {
                                    if (e is CancellationException || e is AuraApiClient.DownloadSlotYieldedException) throw e
                                    lastErr = e
                                    null
                                }
                            }
                        }
                    }
                    if (recovered == null && canUseDownloadNetwork()) {
                        val alternates = resolveAlternateDownloadStreamUrls(playInfo, triedUrls)
                        for (altUrl in alternates) {
                            triedUrls.add(altUrl)
                            recovered = try {
                                runDownloadAttempt(altUrl, playInfo?.headers.orEmpty())
                            } catch (e: Exception) {
                                if (e is CancellationException || e is AuraApiClient.DownloadSlotYieldedException) throw e
                                lastErr = e
                                null
                            }
                            if (recovered != null) break
                        }
                    }
                    recovered ?: throw lastErr
                }

                val localUrl = "file://${savedFile.absolutePath}"
                if (!AuraRepository.isOfflineMediaPlayable(localUrl)) {
                    runCatching { targetDir.deleteRecursively() }
                    throw CorruptOfflineDownloadException("Downloaded file failed local playback verification")
                }

                // Automatically bundle synced English CC (.vtt) right inside the offline episode directory
                var hasBundledOfflineCc = false
                val appCtxForCc = repository.appContext
                if (appCtxForCc != null) {
                    hasBundledOfflineCc = VoiceSubtitleEngine.copyCachedSubtitleToOfflineDir(
                        context = appCtxForCc,
                        videoId = video.id,
                        epNum = epNum,
                        offlineEpisodeDir = targetDir
                    )
                    if (!hasBundledOfflineCc && canUseDownloadNetwork()) {
                        updateActiveDownloadItem(key) { cur ->
                            cur.copy(
                                progressPercent = 99,
                                waitingReason = "Generating English CC...",
                                speedBytesPerSec = 0L,
                                isActivelyDownloading = true
                            )
                        }
                        syncBackgroundServiceNotification(_uiState.value)
                        try {
                            val generatedTrack = VoiceSubtitleEngine.generateEpisodeSubtitles(
                                context = appCtxForCc,
                                videoId = video.id,
                                epNum = epNum,
                                mediaUrl = localUrl,
                                offlineEpisodeDir = targetDir,
                                forceRegenerate = false
                            ) { progressTrack ->
                                if (progressTrack.cues.isNotEmpty()) {
                                    _uiState.update { st ->
                                        st.copy(
                                            subtitleTracks = boundedMapPut(
                                                st.subtitleTracks,
                                                key,
                                                progressTrack,
                                                24
                                            )
                                        )
                                    }
                                }
                            }
                            hasBundledOfflineCc = generatedTrack.cues.isNotEmpty() &&
                                VoiceSubtitleEngine.offlineSubtitleFile(targetDir).exists()
                        } catch (ce: CancellationException) {
                            throw ce
                        } catch (_: Exception) {
                            // Never fail the offline video download if CC generation encounters a transient error
                            hasBundledOfflineCc = VoiceSubtitleEngine.offlineSubtitleFile(targetDir).exists()
                        }
                    }
                }

                val snapAfter = _uiState.value
                val latestMeta = snapAfter.activeDownloads[key]
                val finalTitle = sequenceOf(
                    latestMeta?.title?.substringBefore(" - EP"),
                    snapAfter.knownVideos[video.id]?.title,
                    snapAfter.detailCache[video.id]?.title,
                    video.title
                ).firstOrNull { !it.isNullOrBlank() && !isGenericDramaTitle(it) }
                    ?: latestMeta?.title?.substringBefore(" - EP")?.ifBlank { video.title }
                    ?: video.title
                val finalCover = sequenceOf(
                    latestMeta?.cover,
                    snapAfter.knownVideos[video.id]?.cover,
                    snapAfter.detailCache[video.id]?.cover,
                    video.cover
                ).firstOrNull { !it.isNullOrBlank() }.orEmpty()
                val completed = OfflineEpisode(
                    videoId = video.id,
                    epNum = epNum,
                    title = finalTitle,
                    epTitle = "Episode $epNum",
                    cover = finalCover,
                    videoUrl = localUrl,
                    sizeBytes = totalBytes,
                    quality = qualityLabel,
                    downloadedAt = System.currentTimeMillis(),
                    hasOfflineSubtitles = hasBundledOfflineCc
                )
                _uiState.update { state ->
                    state.copy(
                        activeDownloads = state.activeDownloads - key,
                        offlineEpisodes = listOf(completed) + state.offlineEpisodes.filterNot {
                            it.videoId == video.id && it.epNum == epNum
                        },
                        verifiedOfflineKeys = state.verifiedOfflineKeys + (video.id to epNum)
                    )
                }
                pausedDownloadKeys.remove(key)
                pendingQualityByKey.remove(key)
                retryAttemptByKey.remove(key)
                retryCooldownUntilMs.remove(key)
                retryWakeJobs.remove(key)?.cancel()
                lastWorkerProgressMs.remove(key)
                syncBackgroundServiceNotification(_uiState.value)
                saveLocalOnly()
                if (finalCover.isNotBlank() && repository.isNetworkAvailable() && AesImageDecryptor.getCachedBitmap(finalCover) == null) {
                    viewModelScope.launch(Dispatchers.IO) {
                        AesImageDecryptor.loadBitmap(finalCover, requestedMaxDimPx = 480)
                    }
                }
                showToast("Downloaded $finalTitle EP $epNum (${api.formatBytes(totalBytes)})")
            } catch (_: AuraApiClient.DownloadSlotYieldedException) {
                val isItemPaused = _uiState.value.isDownloadQueuePaused || pausedDownloadKeys.contains(key)
                updateActiveDownloadItem(key) { cur ->
                    cur.copy(
                        isActivelyDownloading = false,
                        paused = isItemPaused,
                        speedBytesPerSec = 0L,
                        waitingReason = null
                    )
                }
                syncBackgroundServiceNotification(_uiState.value)
                saveLocalOnly()
            } catch (e: CancellationException) {
                val supersededByNewerJob = synchronized(downloadSchedulerLock) {
                    val active = downloadJobs[key]
                    active != null && active !== selfJob
                }
                if (!supersededByNewerJob) {
                    updateActiveDownloadItem(key) { cur ->
                        cur.copy(isActivelyDownloading = false, speedBytesPerSec = 0L)
                    }
                    syncBackgroundServiceNotification(_uiState.value)
                }
                throw e
            } catch (e: Exception) {
                val targetDir = File(repository.offlineMediaDir(), "${video.id}_ep${epNum}")
                val isCorrupt = e is CorruptOfflineDownloadException
                if (isCorrupt) {
                    runCatching { targetDir.deleteRecursively() }
                }
                val partialBytes = if (isCorrupt) 0L else repository.measureDirectoryBytes(targetDir)
                val errMsg = e.message.orEmpty()
                val isStorageErr = errMsg.contains("Low phone storage", ignoreCase = true)
                val isPermanentMiss = errMsg.contains("HTTP 404", ignoreCase = true) ||
                    errMsg.contains("HTTP 410", ignoreCase = true) ||
                    errMsg.contains("Upstream returned error", ignoreCase = true)
                val allowedRetries = if (isCorrupt || isPermanentMiss) 2 else MAX_AUTO_DOWNLOAD_RETRIES
                val nextAttempt = autoRetryAttempt + 1

                if (!isStorageErr && nextAttempt <= allowedRetries) {
                    retryAttemptByKey[key] = nextAttempt
                    if (!canUseDownloadNetwork()) {
                        val waitMsg = downloadNetworkWaitReason() ?: "Waiting for internet"
                        updateActiveDownloadItem(key) { cur ->
                            val mergedBytes = if (partialBytes > 0L) partialBytes else cur.downloadedBytes
                            val (safeDown, safeTotal, safePct) = reconcileDownloadProgress(
                                downloadedBytes = mergedBytes,
                                totalBytes = cur.totalBytes,
                                reportedPercent = cur.progressPercent
                            )
                            cur.copy(
                                isActivelyDownloading = false,
                                paused = false,
                                failedReason = null,
                                retryCount = nextAttempt,
                                maxRetries = allowedRetries,
                                downloadedBytes = safeDown,
                                totalBytes = safeTotal,
                                progressPercent = safePct,
                                speedBytesPerSec = 0L,
                                waitingReason = waitMsg
                            )
                        }
                        syncBackgroundServiceNotification(_uiState.value)
                        saveLocalOnly()
                    } else {
                        val backoffSec = when (nextAttempt) {
                            1 -> 3
                            2 -> 6
                            3 -> 10
                            4 -> 16
                            else -> 25
                        }
                        retryCooldownUntilMs[key] = monotonicClockMs() + backoffSec * 1000L
                        updateActiveDownloadItem(key) { cur ->
                            val mergedBytes = if (partialBytes > 0L) partialBytes else cur.downloadedBytes
                            val (safeDown, safeTotal, safePct) = reconcileDownloadProgress(
                                downloadedBytes = mergedBytes,
                                totalBytes = cur.totalBytes,
                                reportedPercent = cur.progressPercent
                            )
                            cur.copy(
                                isActivelyDownloading = false,
                                paused = false,
                                failedReason = null,
                                retryCount = nextAttempt,
                                maxRetries = allowedRetries,
                                downloadedBytes = safeDown,
                                totalBytes = safeTotal,
                                progressPercent = safePct,
                                speedBytesPerSec = 0L,
                                waitingReason = "Retry $nextAttempt/$allowedRetries in ${backoffSec}s"
                            )
                        }
                        syncBackgroundServiceNotification(_uiState.value)
                        saveLocalOnly()
                        // Schedule slot wake timer without blocking a healthy queued episode from downloading now
                        retryWakeJobs.remove(key)?.cancel()
                        retryWakeJobs[key] = viewModelScope.launch(Dispatchers.IO) {
                            delay(backoffSec * 1000L)
                            retryCooldownUntilMs.remove(key)
                            updateActiveDownloadItem(key) { cur ->
                                if (cur.waitingReason?.startsWith("Retry", ignoreCase = true) == true) {
                                    cur.copy(waitingReason = null)
                                } else cur
                            }
                            scheduleDownloadWorkers()
                        }
                    }
                } else {
                    val reason = e.message?.take(80)?.ifBlank { null } ?: "Stream unavailable"
                    markDownloadFailed(key, partialBytes, reason, silentQueue, selfJob)
                }
            } finally {
                val supersededByNewerJob = synchronized(downloadSchedulerLock) {
                    val active = downloadJobs[key]
                    if (selfJob != null) {
                        downloadJobs.remove(key, selfJob)
                        active != null && active !== selfJob
                    } else {
                        downloadJobs.remove(key)
                        false
                    }
                }
                if (!supersededByNewerJob) {
                    updateActiveDownloadItem(key) { cur ->
                        if (cur.isActivelyDownloading) cur.copy(isActivelyDownloading = false, speedBytesPerSec = 0L) else cur
                    }
                }
                scheduleDownloadWorkers()
            }
        }
    }

    fun retryDownload(key: String, silent: Boolean = false) {
        val item = _uiState.value.activeDownloads[key] ?: return
        val netWait = downloadNetworkWaitReason()
        if (netWait != null && !silent) {
            showToast("Queued EP ${item.epNum} · $netWait")
        }
        pausedDownloadKeys.remove(key)
        retryAttemptByKey.remove(key)
        retryCooldownUntilMs.remove(key)
        retryWakeJobs.remove(key)?.cancel()
        synchronized(downloadSchedulerLock) {
            downloadJobs.remove(key)
        }?.cancel()
        updateActiveDownloadItem(key) { cur ->
            val (safeDown, safeTotal, safePct) = reconcileDownloadProgress(
                downloadedBytes = cur.downloadedBytes,
                totalBytes = cur.totalBytes,
                reportedPercent = cur.progressPercent
            )
            cur.copy(
                isActivelyDownloading = false,
                paused = false,
                failedReason = null,
                retryCount = 0,
                downloadedBytes = safeDown,
                totalBytes = safeTotal,
                progressPercent = safePct,
                speedBytesPerSec = 0L,
                waitingReason = netWait
            )
        }
        _uiState.update {
            it.copy(
                isDownloadQueuePaused = false,
                playInfoCache = it.playInfoCache - key
            )
        }
        syncBackgroundServiceNotification(_uiState.value)
        saveLocalOnly()
        scheduleDownloadWorkers()
    }

    fun retryAllFailedDownloads(silent: Boolean = false) {
        val retryableKeys = _uiState.value.activeDownloads.values
            .filter { item ->
                !pausedDownloadKeys.contains(item.key) && (
                    item.failedReason != null ||
                        item.waitingReason?.startsWith("Retry", ignoreCase = true) == true ||
                        item.waitingReason?.startsWith("Retrying", ignoreCase = true) == true
                    )
            }
            .map { it.key }
        if (retryableKeys.isEmpty()) return
        retryableKeys.forEach { k ->
            pausedDownloadKeys.remove(k)
            retryAttemptByKey.remove(k)
            retryCooldownUntilMs.remove(k)
            retryWakeJobs.remove(k)?.cancel()
            synchronized(downloadSchedulerLock) {
                downloadJobs.remove(k)
            }?.cancel()
        }
        val netWait = downloadNetworkWaitReason()
        _uiState.update { state ->
            state.copy(
                isDownloadQueuePaused = false,
                playInfoCache = state.playInfoCache - retryableKeys.toSet(),
                activeDownloads = state.activeDownloads.mapValues { (k, cur) ->
                    if (k in retryableKeys) {
                        val (safeDown, safeTotal, safePct) = reconcileDownloadProgress(
                            downloadedBytes = cur.downloadedBytes,
                            totalBytes = cur.totalBytes,
                            reportedPercent = cur.progressPercent
                        )
                        cur.copy(
                            isActivelyDownloading = false,
                            paused = false,
                            failedReason = null,
                            retryCount = 0,
                            downloadedBytes = safeDown,
                            totalBytes = safeTotal,
                            progressPercent = safePct,
                            speedBytesPerSec = 0L,
                            waitingReason = netWait
                        )
                    } else cur
                }
            )
        }
        networkWakeFlow.tryEmit(Unit)
        syncBackgroundServiceNotification(_uiState.value)
        saveLocalOnly()
        scheduleDownloadWorkers()
        if (!silent) {
            showToast("Retrying ${retryableKeys.size} download${if (retryableKeys.size > 1) "s" else ""}")
        }
    }

    private fun autoRetryFailedDownloadsOnNetworkRestore() {
        val failedOrWaitingKeys = _uiState.value.activeDownloads.values
            .filter { item ->
                !pausedDownloadKeys.contains(item.key) &&
                    !_uiState.value.isDownloadQueuePaused &&
                    (item.failedReason != null ||
                        item.waitingReason?.startsWith("Waiting", ignoreCase = true) == true ||
                        item.waitingReason?.startsWith("Retry", ignoreCase = true) == true)
            }
            .map { it.key }
        if (failedOrWaitingKeys.isEmpty()) {
            scheduleDownloadWorkers()
            return
        }
        failedOrWaitingKeys.forEach { k ->
            retryAttemptByKey.remove(k)
            retryCooldownUntilMs.remove(k)
            retryWakeJobs.remove(k)?.cancel()
        }
        _uiState.update { state ->
            state.copy(
                activeDownloads = state.activeDownloads.mapValues { (k, cur) ->
                    if (k in failedOrWaitingKeys) {
                        cur.copy(failedReason = null, retryCount = 0, waitingReason = null)
                    } else cur
                }
            )
        }
        syncBackgroundServiceNotification(_uiState.value)
        saveLocalOnly()
        scheduleDownloadWorkers()
    }

    fun batchDownloadEpisodes(video: VideoCard, episodes: List<Int>, qualityOverride: DownloadQuality? = null) {
        if (!repository.hasEnoughStorageForDownload()) {
            val freeText = api.formatBytes(repository.availableStorageBytes())
            showToast("Low phone storage ($freeText free) · Clear space before downloading")
            return
        }
        val pending = episodes.distinct().sorted().filter { ep ->
            val key = "${video.id}:$ep"
            val existing = _uiState.value.offlineEpisodes.firstOrNull { it.videoId == video.id && it.epNum == ep }
            val activeItem = _uiState.value.activeDownloads[key]
            val alreadyQueuedAndUnpaused = activeItem != null &&
                activeItem.failedReason == null &&
                !activeItem.paused &&
                !pausedDownloadKeys.contains(key) &&
                !_uiState.value.isDownloadQueuePaused
            val alreadySaved = existing != null &&
                (_uiState.value.verifiedOfflineKeys.contains(video.id to ep) ||
                    AuraRepository.isOfflineMediaPlayable(existing.videoUrl))
            !alreadyQueuedAndUnpaused && !alreadySaved
        }
        if (pending.isEmpty()) {
            showToast("Selected episodes are already downloaded or queued")
            return
        }
        val chosenQuality = qualityOverride ?: _uiState.value.downloadQuality
        val maxCapacity = repository.estimateDownloadableEpisodeCount(
            quality = chosenQuality,
            existingEpisodes = _uiState.value.offlineEpisodes
        )
        val toQueue = when {
            maxCapacity <= 0 -> emptyList()
            maxCapacity < pending.size -> pending.take(maxCapacity)
            else -> pending
        }
        if (toQueue.isEmpty()) {
            val freeText = api.formatBytes(repository.availableStorageBytes())
            showToast("Not enough free phone storage ($freeText free) for queued episodes")
            return
        }
        val initialWaitReason = downloadNetworkWaitReason()
        val batchKeys = toQueue.map { "${video.id}:$it" }.toSet()
        if (_uiState.value.isDownloadQueuePaused) {
            _uiState.value.activeDownloads.keys
                .filterNot { batchKeys.contains(it) }
                .forEach { pausedDownloadKeys.add(it) }
        }
        batchKeys.forEach { key ->
            pausedDownloadKeys.remove(key)
            retryAttemptByKey.remove(key)
            retryCooldownUntilMs.remove(key)
            retryWakeJobs.remove(key)?.cancel()
        }
        toQueue.forEach { epNum ->
            pendingQualityByKey["${video.id}:$epNum"] = chosenQuality
        }
        val toDropCorruptKeys = toQueue.filter { epNum ->
            _uiState.value.offlineEpisodes.any { it.videoId == video.id && it.epNum == epNum }
        }.map { video.id to it }.toSet()

        indexVideos(listOf(video))
        _uiState.update { state ->
            val knownMeta = state.knownVideos[video.id]
            val detailMeta = state.detailCache[video.id]
            val updatedActive = LinkedHashMap<String, ActiveDownload>(state.activeDownloads.size + toQueue.size)
            state.activeDownloads.forEach { (k, item) ->
                updatedActive[k] = when {
                    batchKeys.contains(k) -> item.copy(paused = false, failedReason = null, waitingReason = initialWaitReason)
                    pausedDownloadKeys.contains(k) -> item.copy(paused = true, speedBytesPerSec = 0L, isActivelyDownloading = false)
                    else -> item
                }
            }
            toQueue.forEach { epNum ->
                val key = "${video.id}:$epNum"
                val prev = updatedActive[key]
                val bestTitle = sequenceOf(
                    video.title,
                    knownMeta?.title,
                    detailMeta?.title,
                    prev?.title?.substringBefore(" - EP")
                ).firstOrNull { !it.isNullOrBlank() && !isGenericDramaTitle(it) }
                    ?: video.title.ifBlank { knownMeta?.title.orEmpty() }.ifBlank { "Short Drama" }
                val bestCover = sequenceOf(
                    video.cover,
                    knownMeta?.cover,
                    detailMeta?.cover,
                    prev?.cover
                ).firstOrNull { !it.isNullOrBlank() }.orEmpty()
                updatedActive[key] = ActiveDownload(
                    key = key,
                    videoId = video.id,
                    epNum = epNum,
                    title = "$bestTitle - EP $epNum",
                    cover = bestCover,
                    progressPercent = prev?.progressPercent ?: 0,
                    speedBytesPerSec = 0L,
                    totalBytes = prev?.totalBytes ?: 0L,
                    downloadedBytes = prev?.downloadedBytes ?: 0L,
                    paused = false,
                    waitingReason = initialWaitReason,
                    retryCount = 0,
                    maxRetries = MAX_AUTO_DOWNLOAD_RETRIES,
                    failedReason = null,
                    isActivelyDownloading = prev?.isActivelyDownloading == true &&
                        synchronized(downloadSchedulerLock) { downloadJobs.containsKey(key) }
                )
            }
            state.copy(
                offlineEpisodes = if (toDropCorruptKeys.isEmpty()) {
                    state.offlineEpisodes
                } else {
                    state.offlineEpisodes.filterNot { toDropCorruptKeys.contains(it.videoId to it.epNum) }
                },
                verifiedOfflineKeys = state.verifiedOfflineKeys - toDropCorruptKeys,
                isDownloadQueuePaused = false,
                manualDownloadRequestCount = state.manualDownloadRequestCount + 1,
                activeDownloads = updatedActive
            )
        }
        com.aurastream.app.data.AuraAdsManager.onDownloadTriggered()
        syncBackgroundServiceNotification(_uiState.value)
        saveLocalOnly()

        if (initialWaitReason != null) {
            showToast("Queued ${toQueue.size} episodes · $initialWaitReason")
        } else if (toQueue.size < pending.size) {
            showToast("Phone storage fits ${toQueue.size} of ${pending.size} selected · Queued ${toQueue.size}")
        } else {
            showToast("Queued ${toQueue.size} episodes (2 parallel downloads)")
        }
        scheduleDownloadWorkers()
    }

    private fun resumeQueueFromNotification() {
        pausedDownloadKeys.clear()
        retryCooldownUntilMs.clear()
        retryWakeJobs.values.forEach { it.cancel() }
        retryWakeJobs.clear()
        _uiState.update { state ->
            state.copy(
                isDownloadQueuePaused = false,
                activeDownloads = state.activeDownloads.mapValues { (_, item) ->
                    item.copy(
                        paused = false,
                        failedReason = null,
                        retryCount = 0,
                        waitingReason = downloadNetworkWaitReason()
                    )
                }
            )
        }
        networkWakeFlow.tryEmit(Unit)
        syncBackgroundServiceNotification(_uiState.value)
        saveLocalOnly()
        scheduleDownloadWorkers()
    }

    fun togglePauseAllDownloads() {
        val nextPaused = !_uiState.value.isDownloadQueuePaused
        if (nextPaused) {
            val runningJobs = synchronized(downloadSchedulerLock) {
                downloadJobs.values.toList().also { downloadJobs.clear() }
            }
            runningJobs.forEach { it.cancel() }
            retryWakeJobs.values.forEach { it.cancel() }
            retryWakeJobs.clear()
        } else {
            pausedDownloadKeys.clear()
            retryAttemptByKey.clear()
            retryCooldownUntilMs.clear()
            retryWakeJobs.values.forEach { it.cancel() }
            retryWakeJobs.clear()
        }
        _uiState.update { state ->
            state.copy(
                isDownloadQueuePaused = nextPaused,
                activeDownloads = state.activeDownloads.mapValues { (k, item) ->
                    val paused = nextPaused || pausedDownloadKeys.contains(k)
                    item.copy(
                        paused = paused,
                        isActivelyDownloading = if (paused) false else item.isActivelyDownloading,
                        failedReason = if (!paused) null else item.failedReason,
                        retryCount = if (!paused) 0 else item.retryCount,
                        speedBytesPerSec = if (paused) 0L else item.speedBytesPerSec,
                        waitingReason = if (paused) null else downloadNetworkWaitReason()
                    )
                }
            )
        }
        networkWakeFlow.tryEmit(Unit)
        syncBackgroundServiceNotification(_uiState.value)
        saveLocalOnly()
        if (!nextPaused) {
            scheduleDownloadWorkers()
        }
        showToast(if (nextPaused) "Download queue paused" else "Download queue resumed")
    }

    fun togglePauseDownload(key: String) {
        val existingItem = _uiState.value.activeDownloads[key] ?: return
        if (existingItem.failedReason != null) {
            retryDownload(key)
            return
        }
        val wasGloballyPaused = _uiState.value.isDownloadQueuePaused
        val currentlyPaused = pausedDownloadKeys.contains(key) || wasGloballyPaused || existingItem.paused
        if (currentlyPaused) {
            if (wasGloballyPaused) {
                _uiState.value.activeDownloads.keys
                    .filter { it != key }
                    .forEach { pausedDownloadKeys.add(it) }
            }
            pausedDownloadKeys.remove(key)
            retryAttemptByKey.remove(key)
            retryCooldownUntilMs.remove(key)
            retryWakeJobs.remove(key)?.cancel()
            _uiState.update { state ->
                if (!state.activeDownloads.containsKey(key)) return@update state
                state.copy(
                    isDownloadQueuePaused = false,
                    activeDownloads = state.activeDownloads.mapValues { (k, item) ->
                        val itemPaused = pausedDownloadKeys.contains(k)
                        item.copy(
                            paused = itemPaused,
                            isActivelyDownloading = if (itemPaused) false else item.isActivelyDownloading,
                            retryCount = if (k == key && !itemPaused) 0 else item.retryCount,
                            speedBytesPerSec = if (itemPaused) 0L else item.speedBytesPerSec,
                            waitingReason = if (k == key) downloadNetworkWaitReason() else item.waitingReason
                        )
                    }
                )
            }
            networkWakeFlow.tryEmit(Unit)
            syncBackgroundServiceNotification(_uiState.value)
            saveLocalOnly()
            scheduleDownloadWorkers()
            showToast("Resumed download")
        } else {
            pausedDownloadKeys.add(key)
            retryWakeJobs.remove(key)?.cancel()
            retryCooldownUntilMs.remove(key)
            val activeJob = synchronized(downloadSchedulerLock) {
                downloadJobs.remove(key)
            }
            activeJob?.cancel()
            _uiState.update { state ->
                val item = state.activeDownloads[key] ?: return@update state
                state.copy(
                    activeDownloads = state.activeDownloads + (
                        key to item.copy(
                            paused = true,
                            isActivelyDownloading = false,
                            speedBytesPerSec = 0L,
                            waitingReason = null
                        )
                        )
                )
            }
            syncBackgroundServiceNotification(_uiState.value)
            saveLocalOnly()
            scheduleDownloadWorkers()
            showToast("Paused download")
        }
    }

    fun cancelActiveDownload(key: String) {
        val activeItem = _uiState.value.activeDownloads[key]
        val cancelledJob = synchronized(downloadSchedulerLock) { downloadJobs.remove(key) }?.also { it.cancel() }
        pausedDownloadKeys.remove(key)
        pendingQualityByKey.remove(key)
        autoQueuedNextKeys.remove(key)
        retryAttemptByKey.remove(key)
        retryCooldownUntilMs.remove(key)
        retryWakeJobs.remove(key)?.cancel()
        _uiState.update { state ->
            state.copy(activeDownloads = state.activeDownloads - key)
        }
        syncBackgroundServiceNotification(_uiState.value)
        saveLocalOnly()
        scheduleDownloadWorkers()
        if (activeItem != null) {
            val alreadySaved = _uiState.value.offlineEpisodes.any {
                it.videoId == activeItem.videoId && it.epNum == activeItem.epNum
            }
            if (!alreadySaved) {
                val targetDir = File(repository.offlineMediaDir(), "${activeItem.videoId}_ep${activeItem.epNum}")
                viewModelScope.launch(Dispatchers.IO) {
                    withTimeoutOrNull(1_500L) { cancelledJob?.join() }
                    val stillActiveOrSaved = _uiState.value.activeDownloads.containsKey(key) ||
                        _uiState.value.offlineEpisodes.any {
                            it.videoId == activeItem.videoId && it.epNum == activeItem.epNum
                        }
                    if (!stillActiveOrSaved) {
                        runCatching { targetDir.deleteRecursively() }
                    }
                }
            }
        }
        showToast("Download cancelled")
    }

    fun cancelAllActiveDownloads() {
        val activeItems = _uiState.value.activeDownloads.values.toList()
        val savedKeys = _uiState.value.offlineEpisodes.map { it.videoId to it.epNum }.toSet()
        val cancelledJobs = synchronized(downloadSchedulerLock) {
            downloadJobs.values.toList().also { downloadJobs.clear() }
        }
        cancelledJobs.forEach { it.cancel() }
        pausedDownloadKeys.clear()
        pendingQualityByKey.clear()
        retryAttemptByKey.clear()
        retryCooldownUntilMs.clear()
        retryWakeJobs.values.forEach { it.cancel() }
        retryWakeJobs.clear()
        activeItems.forEach { autoQueuedNextKeys.remove(it.key) }
        _uiState.update { state ->
            state.copy(
                activeDownloads = emptyMap(),
                isDownloadQueuePaused = false
            )
        }
        syncBackgroundServiceNotification(_uiState.value)
        saveLocalOnly()
        val baseDir = repository.offlineMediaDir()
        viewModelScope.launch(Dispatchers.IO) {
            withTimeoutOrNull(1_500L) {
                cancelledJobs.forEach { it.join() }
            }
            activeItems.forEach { item ->
                val stillActiveOrSaved = _uiState.value.activeDownloads.containsKey(item.key) ||
                    savedKeys.contains(item.videoId to item.epNum) ||
                    _uiState.value.offlineEpisodes.any {
                        it.videoId == item.videoId && it.epNum == item.epNum
                    }
                if (!stillActiveOrSaved) {
                    runCatching {
                        File(baseDir, "${item.videoId}_ep${item.epNum}").deleteRecursively()
                    }
                }
            }
        }
        showToast("All queued downloads cancelled")
    }

    private fun isEpisodeActiveOrSaved(videoId: Int, epNum: Int): Boolean {
        val state = _uiState.value
        val key = "$videoId:$epNum"
        return state.activeDownloads.containsKey(key) ||
            synchronized(downloadSchedulerLock) { downloadJobs.containsKey(key) } ||
            state.offlineEpisodes.any { it.videoId == videoId && it.epNum == epNum }
    }

    private fun cancelOfflineSubtitleJobs(keys: Set<String>): List<Job> {
        val cancelled = mutableListOf<Job>()
        keys.forEach { key ->
            val url = subtitleJobUrls[key]
            if (url == null || url.startsWith("file://")) {
                subtitleJobUrls.remove(key)
                subtitleJobs.remove(key)?.let { job ->
                    job.cancel()
                    cancelled.add(job)
                }
            }
        }
        return cancelled
    }

    fun deleteOfflineEpisode(videoId: Int, epNum: Int, silent: Boolean = false) {
        val strKey = "$videoId:$epNum"
        autoQueuedNextKeys.remove(strKey)
        val cancelledCcJobs = cancelOfflineSubtitleJobs(setOf(strKey))
        VoiceSubtitleEngine.evictFromMemory(videoId, epNum)
        _uiState.update { state ->
            state.copy(
                offlineEpisodes = state.offlineEpisodes.filterNot {
                    it.videoId == videoId && it.epNum == epNum
                },
                verifiedOfflineKeys = state.verifiedOfflineKeys - (videoId to epNum),
                subtitleTracks = state.subtitleTracks.filterNot { (k, track) ->
                    k == strKey && (track.isFromOfflineBundle || track.isGenerating)
                }
            )
        }
        val targetDir = File(repository.offlineMediaDir(), "${videoId}_ep${epNum}")
        val appCtx = repository.appContext
        viewModelScope.launch(Dispatchers.IO) {
            withTimeoutOrNull(800L) {
                cancelledCcJobs.forEach { it.join() }
            }
            if (!isEpisodeActiveOrSaved(videoId, epNum)) {
                runCatching { targetDir.deleteRecursively() }
            }
            if (appCtx != null) computeAndPublishCacheBreakdown(appCtx)
        }
        saveLocalOnly()
        if (!silent) {
            showToast("Removed Episode $epNum from download folder")
        }
    }

    fun deleteOfflineSeries(videoId: Int) {
        val matchingActiveKeys = _uiState.value.activeDownloads
            .filterValues { it.videoId == videoId }
            .keys
            .toList()
        val cancelledJobs = synchronized(downloadSchedulerLock) {
            matchingActiveKeys.mapNotNull { key ->
                pausedDownloadKeys.remove(key)
                pendingQualityByKey.remove(key)
                retryAttemptByKey.remove(key)
                retryCooldownUntilMs.remove(key)
                retryWakeJobs.remove(key)?.cancel()
                downloadJobs.remove(key)?.also { it.cancel() }
            }
        }
        val toDeleteEps = (
            _uiState.value.offlineEpisodes.filter { it.videoId == videoId }.map { it.epNum } +
                _uiState.value.activeDownloads.values.filter { it.videoId == videoId }.map { it.epNum }
            ).distinct()
        val toDeleteKeys = toDeleteEps.map { epNum -> "$videoId:$epNum" }.toSet()
        toDeleteKeys.forEach { key ->
            autoQueuedNextKeys.remove(key)
        }
        val cancelledCcJobs = cancelOfflineSubtitleJobs(toDeleteKeys)
        toDeleteEps.forEach { epNum -> VoiceSubtitleEngine.evictFromMemory(videoId, epNum) }
        _uiState.update { state ->
            state.copy(
                activeDownloads = state.activeDownloads - matchingActiveKeys.toSet(),
                offlineEpisodes = state.offlineEpisodes.filterNot { it.videoId == videoId },
                verifiedOfflineKeys = state.verifiedOfflineKeys.filterNot { it.first == videoId }.toSet(),
                subtitleTracks = state.subtitleTracks.filterNot { (k, track) ->
                    k in toDeleteKeys && (track.isFromOfflineBundle || track.isGenerating)
                }
            )
        }
        val baseDir = repository.offlineMediaDir()
        val appCtx = repository.appContext
        viewModelScope.launch(Dispatchers.IO) {
            withTimeoutOrNull(1_500L) {
                cancelledJobs.forEach { it.join() }
                cancelledCcJobs.forEach { it.join() }
            }
            toDeleteEps.forEach { epNum ->
                if (!isEpisodeActiveOrSaved(videoId, epNum)) {
                    runCatching { File(baseDir, "${videoId}_ep$epNum").deleteRecursively() }
                }
            }
            if (appCtx != null) computeAndPublishCacheBreakdown(appCtx)
        }
        syncBackgroundServiceNotification(_uiState.value)
        saveLocalOnly()
        scheduleDownloadWorkers()
        showToast("Series deleted from offline storage")
    }

    fun clearAllOfflineDownloads() {
        val cancelledJobs = synchronized(downloadSchedulerLock) {
            downloadJobs.values.toList().also { downloadJobs.clear() }
        }
        cancelledJobs.forEach { it.cancel() }
        val activeBatchCcJob = batchOfflineCcJob
        batchOfflineCcJob = null
        activeBatchCcJob?.cancel()
        val currentSnap = _uiState.value
        val offlineSnapshot = currentSnap.offlineEpisodes
        val offlineBundleTracks = currentSnap.subtitleTracks.values.filter { it.isFromOfflineBundle }
        val offlineKeys = (
            offlineSnapshot.map { "${it.videoId}:${it.epNum}" } +
                offlineBundleTracks.map { "${it.videoId}:${it.epNum}" }
            ).toSet()
        val cancelledCcJobs = cancelOfflineSubtitleJobs(offlineKeys)
        offlineSnapshot.forEach { ep -> VoiceSubtitleEngine.evictFromMemory(ep.videoId, ep.epNum) }
        offlineBundleTracks.forEach { track -> VoiceSubtitleEngine.evictFromMemory(track.videoId, track.epNum) }
        pausedDownloadKeys.clear()
        pendingQualityByKey.clear()
        autoQueuedNextKeys.clear()
        retryAttemptByKey.clear()
        retryCooldownUntilMs.clear()
        retryWakeJobs.values.forEach { it.cancel() }
        retryWakeJobs.clear()
        _uiState.update {
            it.copy(
                activeDownloads = emptyMap(),
                offlineEpisodes = emptyList(),
                verifiedOfflineKeys = emptySet(),
                isDownloadQueuePaused = false,
                subtitleTracks = it.subtitleTracks.filterNot { (k, track) ->
                    track.isFromOfflineBundle || (k in offlineKeys && track.isGenerating)
                }
            )
        }
        val baseDir = repository.offlineMediaDir()
        val appCtx = repository.appContext
        viewModelScope.launch(Dispatchers.IO) {
            withTimeoutOrNull(1_500L) {
                cancelledJobs.forEach { it.join() }
                activeBatchCcJob?.join()
                cancelledCcJobs.forEach { it.join() }
            }
            runCatching {
                baseDir.listFiles()?.forEach { entry ->
                    val parts = entry.name.split("_ep")
                    val vId = parts.getOrNull(0)?.toIntOrNull()
                    val epNum = parts.getOrNull(1)?.toIntOrNull()
                    val preserve = vId != null && epNum != null && isEpisodeActiveOrSaved(vId, epNum)
                    if (!preserve) {
                        entry.deleteRecursively()
                    }
                }
            }
            if (appCtx != null) computeAndPublishCacheBreakdown(appCtx)
        }
        syncBackgroundServiceNotification(_uiState.value)
        saveLocalOnly()
        showToast("All offline downloads cleared")
    }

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
        saveLocalOnly()
        scheduleCloudSettingsSync()
        if (enabled && GeminiApiKeyPool.currentIsPublicEdition() && !GeminiApiKeyPool.hasVerifiedLiveKeys()) {
            showToast("Add a live Gemini or Groq API key to use AI Closed Captions")
        }
    }

    fun setCcTextSize(size: CcTextSize) {
        if (_uiState.value.ccTextSize == size) return
        _uiState.update { it.copy(ccTextSize = size) }
        saveLocalOnly()
        scheduleCloudSettingsSync()
    }

    fun setCcStyle(style: CcStyle) {
        if (_uiState.value.ccStyle == style) return
        _uiState.update { it.copy(ccStyle = style) }
        saveLocalOnly()
    }

    fun setCcPosition(x: Float, y: Float) {
        val (safeX, safeY) = VoiceSubtitleEngine.clampCcPosition(x, y)
        val cur = _uiState.value
        if (kotlin.math.abs(cur.ccPosX - safeX) < 0.001f && kotlin.math.abs(cur.ccPosY - safeY) < 0.001f) return
        _uiState.update { it.copy(ccPosX = safeX, ccPosY = safeY) }
        saveLocalOnly()
        scheduleCloudSettingsSync()
    }

    fun resetCcPosition() {
        _uiState.update {
            it.copy(
                ccPosX = VoiceSubtitleEngine.DEFAULT_CC_POS_X,
                ccPosY = VoiceSubtitleEngine.DEFAULT_CC_POS_Y
            )
        }
        saveLocalOnly()
        scheduleCloudSettingsSync()
        showToast("Caption position reset")
    }

    val apiKeyPoolState: StateFlow<ApiKeyPoolSnapshot> = GeminiApiKeyPool.stateFlow

    fun addGeminiApiKeys(rawInput: String, label: String = "") {
        val ctx = repository.appContext ?: return
        if (_uiState.value.isVerifyingNewApiKeys) return
        viewModelScope.launch {
            _uiState.update { it.copy(isVerifyingNewApiKeys = true, lastApiKeyVerifyError = null) }
            try {
                val rejectDead = GeminiApiKeyPool.currentIsPublicEdition()
                val res = withContext(Dispatchers.IO) {
                    GeminiApiKeyPool.addAndVerifyKeys(
                        context = ctx,
                        rawInput = rawInput,
                        customLabel = label,
                        rejectDeadKeys = rejectDead
                    )
                }
                val totalAdded = res.addedLiveCount + res.addedPendingCount
                if (totalAdded > 0) {
                    markOnboardingSeenLocally(ctx)
                    clearErrorOnlySubtitleTracks()
                    syncAllLocalKeysToCloudIfSignedIn()
                    scheduleCloudSettingsSync()
                }
                val unsupportedHint = if (totalAdded == 0 && res.rejectedDeadCount == 0 && !res.capReached && res.duplicateCount == 0) {
                    GeminiApiKeyPool.classifyUnsupportedKeyPrefix(rawInput)
                } else {
                    null
                }
                val verifyError = when {
                    totalAdded == 0 && res.rejectedDeadCount > 0 ->
                        res.lastErrorMessage?.takeIf { it.isNotBlank() }
                            ?: "Dead or invalid API key rejected. Provide a live Gemini or Groq key."
                    totalAdded == 0 && res.capReached -> "Maximum 30 API keys reached"
                    totalAdded == 0 && res.duplicateCount > 0 -> "API key already exists in your pool"
                    !unsupportedHint.isNullOrBlank() -> unsupportedHint
                    totalAdded == 0 -> "Enter a valid Gemini (AIza... / AQ....) or Groq (gsk_...) key (20+ chars)"
                    else -> null
                }
                _uiState.update { it.copy(lastApiKeyVerifyError = verifyError) }
                val msg = when {
                    res.addedLiveCount > 0 && res.rejectedDeadCount > 0 ->
                        "Verified ${res.addedLiveCount} live key(s) · Rejected ${res.rejectedDeadCount} dead key(s)"
                    res.addedLiveCount > 0 ->
                        "Verified & saved ${res.addedLiveCount} live API ${if (res.addedLiveCount == 1) "key" else "keys"}"
                    res.addedPendingCount > 0 ->
                        "Saved ${res.addedPendingCount} backup API ${if (res.addedPendingCount == 1) "key" else "keys"}"
                    else -> verifyError ?: "Could not verify API key"
                }
                showToast(msg)
            } finally {
                _uiState.update { it.copy(isVerifyingNewApiKeys = false) }
            }
        }
    }

    fun removeGeminiApiKey(keyId: String) {
        val ctx = repository.appContext ?: return
        GeminiApiKeyPool.removeKey(ctx, keyId)
        val uid = activeFirebaseUid?.takeIf { authMode == AuthMode.GOOGLE && it.isNotBlank() }
        val repo = cloudSyncRepo
        if (uid != null && repo != null) {
            viewModelScope.launch {
                repo.deleteSyncedApiKey(uid, keyId)
            }
        }
        showToast("API key removed")
    }

    fun setGeminiApiKeyEnabled(keyId: String, enabled: Boolean) {
        val ctx = repository.appContext ?: return
        GeminiApiKeyPool.setKeyEnabled(ctx, keyId, enabled)
        if (enabled) clearErrorOnlySubtitleTracks()
        syncAllLocalKeysToCloudIfSignedIn()
    }

    fun setApiKeyRoutingMode(mode: ApiKeyRoutingMode) {
        val ctx = repository.appContext ?: return
        GeminiApiKeyPool.setRoutingMode(ctx, mode)
        scheduleCloudSettingsSync()
        showToast("AI routing set to ${mode.label}")
    }

    fun testGeminiApiKey(keyId: String) {
        viewModelScope.launch(Dispatchers.IO) {
            try {
                val entry = GeminiApiKeyPool.testSingleKey(keyId) ?: return@launch
                if (entry.status == ApiKeyHealthStatus.ACTIVE) {
                    clearErrorOnlySubtitleTracks()
                }
                val msg = when (entry.status) {
                    ApiKeyHealthStatus.ACTIVE -> "${entry.label} working (${entry.lastLatencyMs ?: 0}ms · ${entry.lastModel})"
                    ApiKeyHealthStatus.RATE_LIMITED -> "${entry.label} rate limited (429)"
                    ApiKeyHealthStatus.INVALID -> "${entry.label} is invalid or unauthorized"
                    else -> "${entry.label}: ${entry.lastError ?: "Test failed"}"
                }
                showToast(msg)
            } catch (ce: CancellationException) {
                throw ce
            } catch (_: Throwable) {
                showToast("Live API key test failed")
            }
        }
    }

    fun testAllGeminiApiKeys() {
        viewModelScope.launch(Dispatchers.IO) {
            try {
                GeminiApiKeyPool.testAllKeys()
                val snap = GeminiApiKeyPool.stateFlow.value
                if (snap.verifiedLiveCount > 0) {
                    clearErrorOnlySubtitleTracks()
                }
                showToast("Live test complete: ${snap.activeHealthyCount}/${snap.enabledCount} keys ready")
            } catch (ce: CancellationException) {
                throw ce
            } catch (_: Throwable) {
                showToast("Live API key test failed")
            }
        }
    }

    fun clearGeminiApiKeyCooldowns() {
        GeminiApiKeyPool.clearAllCooldowns()
        clearErrorOnlySubtitleTracks()
        showToast("Cleared API key cooldowns")
    }

    fun removeInvalidGeminiApiKeys() {
        val ctx = repository.appContext ?: return
        val beforeIds = GeminiApiKeyPool.stateFlow.value.keys.map { it.id }.toSet()
        val removed = GeminiApiKeyPool.removeInvalidKeys(ctx)
        if (removed > 0) {
            val afterIds = GeminiApiKeyPool.stateFlow.value.keys.map { it.id }.toSet()
            val deletedIds = beforeIds - afterIds
            val uid = activeFirebaseUid?.takeIf { authMode == AuthMode.GOOGLE && it.isNotBlank() }
            val repo = cloudSyncRepo
            if (uid != null && repo != null && deletedIds.isNotEmpty()) {
                viewModelScope.launch {
                    deletedIds.forEach { repo.deleteSyncedApiKey(uid, it) }
                }
            }
            showToast("Removed $removed invalid API ${if (removed == 1) "key" else "keys"}")
        } else {
            showToast("No invalid keys to remove")
        }
    }

    fun renameGeminiApiKey(keyId: String, newLabel: String) {
        val ctx = repository.appContext ?: return
        if (GeminiApiKeyPool.renameKey(ctx, keyId, newLabel)) {
            syncAllLocalKeysToCloudIfSignedIn()
            showToast("API key label updated")
        }
    }

    internal fun shouldAllowFullEpisodeCache(
        fullCacheEnabled: Boolean = _uiState.value.fullEpisodePreCache,
        wifiOnly: Boolean = _uiState.value.wifiOnlyDownload,
        onWifi: Boolean = repository.isOnWifi()
    ): Boolean = fullCacheEnabled && (!wifiOnly || onWifi)

    /**
     * Automatically caches the entire active online episode (2-10 min video) in the background
     * into Media3's bounded SimpleCache for smooth replay/scrubbing and instant voice CC extraction.
     * Respects Wi-Fi Only mode so metered cellular plans are protected from large full-file caches.
     */
    fun cacheFullOnlineEpisode(
        videoId: Int,
        epNum: Int,
        streamUrl: String,
        headers: Map<String, String> = emptyMap()
    ) {
        val appCtx = repository.appContext ?: return
        if (!shouldAllowFullEpisodeCache()) return
        val cleanUrl = streamUrl.trim()
        if (cleanUrl.isBlank() || cleanUrl.startsWith("file://") || !cleanUrl.startsWith("http")) return
        val key = "$videoId:$epNum"
        if (_uiState.value.fullCachedEpisodeKeys.contains(key) &&
            EpisodePrebufferManager.isEpisodeFullyCached(appCtx, cleanUrl)
        ) {
            return
        }
        fullCacheJob?.cancel()
        fullCacheJob = viewModelScope.launch(Dispatchers.IO) {
            try {
                val cached = EpisodePrebufferManager.cacheFullEpisode(
                    context = appCtx,
                    streamUrl = cleanUrl,
                    headers = headers
                )
                if (cached) {
                    _uiState.update { st ->
                        st.copy(fullCachedEpisodeKeys = (st.fullCachedEpisodeKeys + key).toList().takeLast(32).toSet())
                    }
                }
            } catch (ce: CancellationException) {
                throw ce
            } catch (_: Throwable) {
                // Background full-episode caching must never crash playback
            }
        }
    }

    private fun resolveOfflineEpisodeDir(
        videoId: Int,
        epNum: Int,
        offlineVideoUrl: String? = null
    ): File? {
        val rawUrl = offlineVideoUrl
            ?: _uiState.value.offlineEpisodes.firstOrNull { it.videoId == videoId && it.epNum == epNum }?.videoUrl
        if (!rawUrl.isNullOrBlank() && rawUrl.startsWith("file://")) {
            val fromFile = File(rawUrl.removePrefix("file://")).parentFile
            if (fromFile != null && fromFile.isDirectory) return fromFile
        }
        return File(repository.offlineMediaDir(), "${videoId}_ep${epNum}").takeIf { it.isDirectory }
    }

    private fun clearErrorOnlySubtitleTracks() {
        _uiState.update { st ->
            val cleaned = st.subtitleTracks.filterValues { track ->
                track.cues.isNotEmpty() || track.isGenerating || track.errorMessage.isNullOrBlank()
            }
            if (cleaned.size == st.subtitleTracks.size) st else st.copy(subtitleTracks = cleaned)
        }
    }

    /**
     * Loads cached/offline WebVTT English CC immediately or generates real synced English CC
     * directly from the episode's voice audio track with automatic spoken-language detection.
     */
    fun ensureEpisodeSubtitles(
        videoId: Int,
        epNum: Int,
        mediaUrl: String,
        headers: Map<String, String> = emptyMap(),
        forceRegenerate: Boolean = false,
        retryMissingOnly: Boolean = false
    ) {
        val appCtx = repository.appContext ?: return
        val cleanUrl = mediaUrl.trim()
        if (cleanUrl.isBlank()) return
        val key = VoiceSubtitleEngine.cacheKey(videoId, epNum)
        val offlineDir = resolveOfflineEpisodeDir(videoId, epNum, if (cleanUrl.startsWith("file://")) cleanUrl else null)

        // 1. Instant non-blocking path: reuse complete in-state or memory-cached track
        if (!forceRegenerate) {
            val existingState = _uiState.value.subtitleTracks[key]
            val hasSufficientPartialCues = existingState != null &&
                existingState.isPartial &&
                existingState.cues.isNotEmpty() &&
                existingState.totalChunks > 0 &&
                existingState.completedChunks * 2 >= existingState.totalChunks
            if (existingState != null && existingState.cues.isNotEmpty() && !existingState.isGenerating &&
                (!existingState.isPartial || hasSufficientPartialCues)
            ) {
                if (offlineDir != null && !existingState.isFromOfflineBundle && !existingState.isPartial) {
                    viewModelScope.launch(Dispatchers.IO) {
                        val copied = VoiceSubtitleEngine.copyCachedSubtitleToOfflineDir(appCtx, videoId, epNum, offlineDir)
                        if (copied) {
                            markOfflineEpisodeHasSubtitles(videoId, epNum)
                        }
                    }
                }
                return
            }
            val memTrack = VoiceSubtitleEngine.loadCachedSubtitlesFromMemory(
                videoId = videoId,
                epNum = epNum,
                requireOfflineBacked = offlineDir != null
            )
            if (memTrack != null) {
                _uiState.update { st ->
                    st.copy(subtitleTracks = boundedMapPut(st.subtitleTracks, key, memTrack, 24))
                }
                return
            }
        }

        // 1b. Personal Edition uses built-in Firebase AI Logic without requiring sign-in;
        // Public Edition proceeds directly to the live verified API key gate below.

        // 2. Avoid duplicate in-flight AI voice jobs for the same URL; cancel stale URL jobs on CDN failover
        val activeJob = subtitleJobs[key]
        val activeUrl = subtitleJobUrls[key]
        if (!forceRegenerate && activeJob != null && activeJob.isActive && activeUrl == cleanUrl) return
        if (activeJob != null && activeJob.isActive) {
            activeJob.cancel()
        }

        // 3. Avoid blocking main thread: check disk VTT cache on Dispatchers.IO before checking network
        var jobRef: Job? = null
        val job = viewModelScope.launch(Dispatchers.IO, start = CoroutineStart.LAZY) {
            try {
                // Check disk VTT cache off the main thread before invoking AI/network
                if (!forceRegenerate) {
                    val cachedTrack = VoiceSubtitleEngine.loadCachedSubtitles(
                        context = appCtx,
                        videoId = videoId,
                        epNum = epNum,
                        offlineEpisodeDir = offlineDir
                    )
                    if (cachedTrack != null && cachedTrack.cues.isNotEmpty()) {
                        if (offlineDir != null && !cachedTrack.isFromOfflineBundle) {
                            val copied = VoiceSubtitleEngine.copyCachedSubtitleToOfflineDir(appCtx, videoId, epNum, offlineDir)
                            if (copied) {
                                markOfflineEpisodeHasSubtitles(videoId, epNum)
                            }
                        }
                        _uiState.update { st ->
                            st.copy(subtitleTracks = boundedMapPut(st.subtitleTracks, key, cachedTrack, 24))
                        }
                        return@launch
                    }
                }
                // Offline without bundled CC and no internet: show clear message instead of hanging
                if (!repository.isNetworkAvailable()) {
                    val offlineErr = EpisodeSubtitleTrack(
                        videoId = videoId,
                        epNum = epNum,
                        isGenerating = false,
                        errorMessage = "Connect to internet to generate English CC for this episode."
                    )
                    _uiState.update { st ->
                        st.copy(subtitleTracks = boundedMapPut(st.subtitleTracks, key, offlineErr, 24))
                    }
                    return@launch
                }
                // 3b. Public Edition Live-Key Gate: strictly requires a live verified Gemini or Groq key.
                if (GeminiApiKeyPool.currentIsPublicEdition() && VoiceSubtitleEngine.testChunkTranscriberOverride == null) {
                    if (!GeminiApiKeyPool.hasVerifiedLiveKeys()) {
                        val hasUntested = GeminiApiKeyPool.stateFlow.value.keys.any {
                            it.enabled && it.status == ApiKeyHealthStatus.UNTESTED
                        }
                        if (hasUntested) {
                            GeminiApiKeyPool.testAllKeys()
                        }
                    }
                    if (!GeminiApiKeyPool.hasVerifiedLiveKeys()) {
                        val publicKeyErr = EpisodeSubtitleTrack(
                            videoId = videoId,
                            epNum = epNum,
                            isGenerating = false,
                            errorMessage = "Public Edition needs a live verified Gemini or Groq API key. Open Guide or AI API Keys."
                        )
                        _uiState.update { st ->
                            st.copy(subtitleTracks = boundedMapPut(st.subtitleTracks, key, publicKeyErr, 24))
                        }
                        return@launch
                    }
                }
                val resultTrack = VoiceSubtitleEngine.generateEpisodeSubtitles(
                    context = appCtx,
                    videoId = videoId,
                    epNum = epNum,
                    mediaUrl = cleanUrl,
                    headers = headers,
                    offlineEpisodeDir = offlineDir,
                    forceRegenerate = forceRegenerate,
                    retryMissingOnly = retryMissingOnly
                ) { progressTrack ->
                    _uiState.update { st ->
                        st.copy(subtitleTracks = boundedMapPut(st.subtitleTracks, key, progressTrack, 24))
                    }
                }
                if (offlineDir != null &&
                    resultTrack.cues.isNotEmpty() &&
                    VoiceSubtitleEngine.offlineSubtitleFile(offlineDir).let { it.exists() && it.length() > 12L }
                ) {
                    markOfflineEpisodeHasSubtitles(videoId, epNum)
                }
            } catch (ce: CancellationException) {
                throw ce
            } catch (t: Throwable) {
                val errTrack = EpisodeSubtitleTrack(
                    videoId = videoId,
                    epNum = epNum,
                    isGenerating = false,
                    isPartial = false,
                    errorMessage = VoiceSubtitleEngine.formatUserFacingError(t)
                )
                _uiState.update { st ->
                    val existing = st.subtitleTracks[key]
                    val merged = if (existing != null && existing.cues.isNotEmpty()) {
                        existing.copy(isGenerating = false, isPartial = true)
                    } else {
                        errTrack
                    }
                    st.copy(subtitleTracks = boundedMapPut(st.subtitleTracks, key, merged, 24))
                }
            } finally {
                val isStillOwner = jobRef != null && subtitleJobs[key] === jobRef
                if (isStillOwner) {
                    subtitleJobs.remove(key)
                    subtitleJobUrls.remove(key)
                    // Never leave UI stuck in isGenerating=true if this job exited or was cancelled mid-way
                    _uiState.update { st ->
                        val cur = st.subtitleTracks[key]
                        if (cur != null && cur.isGenerating) {
                            st.copy(
                                subtitleTracks = boundedMapPut(
                                    st.subtitleTracks,
                                    key,
                                    cur.copy(isGenerating = false, isPartial = true),
                                    24
                                )
                            )
                        } else {
                            st
                        }
                    }
                }
            }
        }
        jobRef = job
        subtitleJobs[key] = job
        subtitleJobUrls[key] = cleanUrl
        job.start()
    }

    private fun markOfflineEpisodeHasSubtitles(videoId: Int, epNum: Int) {
        var updatedFlag = false
        _uiState.update { st ->
            val nextOffline = st.offlineEpisodes.map { ep ->
                if (ep.videoId == videoId && ep.epNum == epNum && !ep.hasOfflineSubtitles) {
                    updatedFlag = true
                    ep.copy(hasOfflineSubtitles = true)
                } else {
                    ep
                }
            }
            if (updatedFlag) st.copy(offlineEpisodes = nextOffline) else st
        }
        if (updatedFlag) saveLocalOnly()
    }

    /**
     * Retroactively generates or bundles offline English CC for a previously downloaded episode
     * that does not yet have a local subtitles_en.vtt file.
     */
    fun generateOfflineSubtitlesForEpisode(episode: OfflineEpisode) {
        val appCtx = repository.appContext ?: return
        val offlineDir = resolveOfflineEpisodeDir(episode.videoId, episode.epNum, episode.videoUrl)
        if (offlineDir == null) {
            showToast("Offline video folder not found for EP ${episode.epNum}")
            return
        }
        val existingOfflineFile = VoiceSubtitleEngine.offlineSubtitleFile(offlineDir)
        if (existingOfflineFile.exists() && existingOfflineFile.length() > 12L) {
            markOfflineEpisodeHasSubtitles(episode.videoId, episode.epNum)
            showToast("Offline English CC already saved for EP ${episode.epNum}")
            return
        }
        val copiedOnline = VoiceSubtitleEngine.copyCachedSubtitleToOfflineDir(
            context = appCtx,
            videoId = episode.videoId,
            epNum = episode.epNum,
            offlineEpisodeDir = offlineDir
        )
        if (copiedOnline) {
            markOfflineEpisodeHasSubtitles(episode.videoId, episode.epNum)
            VoiceSubtitleEngine.loadCachedSubtitles(appCtx, episode.videoId, episode.epNum, offlineDir)?.let { loaded ->
                val key = VoiceSubtitleEngine.cacheKey(episode.videoId, episode.epNum)
                _uiState.update { st ->
                    st.copy(subtitleTracks = boundedMapPut(st.subtitleTracks, key, loaded, 24))
                }
            }
            showToast("Saved offline English CC for EP ${episode.epNum}")
            return
        }
        if (!repository.isNetworkAvailable()) {
            showToast("Connect to internet to generate offline CC")
            return
        }
        showToast("Generating offline English CC for EP ${episode.epNum}...")
        ensureEpisodeSubtitles(
            videoId = episode.videoId,
            epNum = episode.epNum,
            mediaUrl = episode.videoUrl,
            forceRegenerate = false
        )
    }

    /**
     * Sequentially bundles or generates offline English CC for all downloaded episodes of a series
     * that do not yet have a local subtitles_en.vtt track.
     */
    fun generateMissingOfflineSubtitlesForSeries(videoId: Int) {
        val appCtx = repository.appContext ?: return
        val missingEps = _uiState.value.offlineEpisodes
            .filter { it.videoId == videoId && !it.hasOfflineSubtitles }
            .sortedBy { it.epNum }
        if (missingEps.isEmpty()) {
            showToast("All downloaded episodes already have offline English CC")
            return
        }
        batchOfflineCcJob?.cancel()
        batchOfflineCcJob = viewModelScope.launch(Dispatchers.IO) {
            var copiedFromCache = 0
            val needGeneration = mutableListOf<Pair<OfflineEpisode, File>>()
            for (ep in missingEps) {
                currentCoroutineContext().ensureActive()
                val dir = resolveOfflineEpisodeDir(ep.videoId, ep.epNum, ep.videoUrl) ?: continue
                val existingOffline = VoiceSubtitleEngine.offlineSubtitleFile(dir)
                if (existingOffline.exists() && existingOffline.length() > 12L) {
                    markOfflineEpisodeHasSubtitles(ep.videoId, ep.epNum)
                    copiedFromCache++
                } else if (VoiceSubtitleEngine.copyCachedSubtitleToOfflineDir(appCtx, ep.videoId, ep.epNum, dir)) {
                    markOfflineEpisodeHasSubtitles(ep.videoId, ep.epNum)
                    copiedFromCache++
                } else {
                    needGeneration.add(ep to dir)
                }
            }

            if (needGeneration.isEmpty()) {
                computeAndPublishCacheBreakdown(appCtx)
                showToast("Saved offline English CC for $copiedFromCache ${if (copiedFromCache == 1) "episode" else "episodes"}")
                return@launch
            }

            if (!repository.isNetworkAvailable()) {
                val msg = if (copiedFromCache > 0) {
                    "Saved $copiedFromCache cached CC · Connect to internet for remaining ${needGeneration.size}"
                } else {
                    "Connect to internet to generate offline CC"
                }
                showToast(msg)
                return@launch
            }

            // Personal Edition uses built-in Firebase AI Logic without requiring sign-in;
            // Public Edition is enforced by the live API key gate right below.

            if (GeminiApiKeyPool.currentIsPublicEdition() &&
                VoiceSubtitleEngine.testChunkTranscriberOverride == null &&
                !GeminiApiKeyPool.hasVerifiedLiveKeys()
            ) {
                showToast("Public Edition needs a live verified Gemini or Groq API key")
                return@launch
            }

            showToast("Generating offline English CC for ${needGeneration.size} ${if (needGeneration.size == 1) "episode" else "episodes"}...")
            var generatedCount = 0
            for ((ep, dir) in needGeneration) {
                currentCoroutineContext().ensureActive()
                // Skip if the user deleted this offline episode while the batch was running
                val stillSaved = _uiState.value.offlineEpisodes.any { it.videoId == ep.videoId && it.epNum == ep.epNum }
                if (!stillSaved || !dir.isDirectory) continue
                val key = VoiceSubtitleEngine.cacheKey(ep.videoId, ep.epNum)
                try {
                    val track = VoiceSubtitleEngine.generateEpisodeSubtitles(
                        context = appCtx,
                        videoId = ep.videoId,
                        epNum = ep.epNum,
                        mediaUrl = ep.videoUrl,
                        offlineEpisodeDir = dir,
                        forceRegenerate = false
                    ) { progressTrack ->
                        _uiState.update { st ->
                            st.copy(subtitleTracks = boundedMapPut(st.subtitleTracks, key, progressTrack, 24))
                        }
                    }
                    if (track.cues.isNotEmpty() &&
                        VoiceSubtitleEngine.offlineSubtitleFile(dir).let { it.exists() && it.length() > 12L }
                    ) {
                        markOfflineEpisodeHasSubtitles(ep.videoId, ep.epNum)
                        generatedCount++
                    }
                } catch (ce: CancellationException) {
                    throw ce
                } catch (_: Throwable) {
                    // Continue remaining episodes if one fails transiently or hits a runtime/codec error
                }
            }
            computeAndPublishCacheBreakdown(appCtx)
            val totalSaved = copiedFromCache + generatedCount
            if (totalSaved > 0) {
                showToast("Saved offline English CC for $totalSaved ${if (totalSaved == 1) "episode" else "episodes"}")
            } else {
                showToast("Could not generate offline CC right now")
            }
        }
    }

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
        showToast("Profile updated")
    }

    fun checkAppAndMirrorStatus() {
        viewModelScope.launch {
            val budget = DeviceMemoryProfile.current()
            val modeTag = if (budget.isLowRamDevice) "Low-RAM Optimized" else "Standard Mode"
            val results = api.probeAllLines()
            val onlineCount = results.count { it.ok }
            _uiState.update { it.copy(lineProbes = results) }
            showToast("AuraStream v${BuildConfig.VERSION_NAME} · $modeTag · $onlineCount/${results.size} mirrors online")
        }
    }

    // In-App GitHub Release APK Auto-Updater
    fun checkForAppUpdate(manual: Boolean = true): Boolean {
        if (_uiState.value.appUpdateState.isChecking || _uiState.value.appUpdateState.isDownloading) {
            return false
        }
        if (!repository.isNetworkAvailable()) {
            if (manual) {
                _uiState.update {
                    it.copy(
                        appUpdateState = it.appUpdateState.copy(
                            isChecking = false,
                            errorMessage = "No internet connection"
                        )
                    )
                }
                showToast("Connect to the internet to check for updates")
            }
            return false
        }
        appUpdateCheckJob?.cancel()
        appUpdateCheckJob = viewModelScope.launch {
            _uiState.update {
                it.copy(
                    appUpdateState = it.appUpdateState.copy(
                        isChecking = true,
                        errorMessage = null,
                        isUpToDate = false
                    )
                )
            }
            try {
                val result = AppUpdater.checkForUpdate(BuildConfig.VERSION_NAME)
                result.onSuccess { update ->
                    _uiState.update { state ->
                        val prev = state.appUpdateState
                        val sameVersion = prev.availableUpdate?.versionName == update?.versionName
                        state.copy(
                            appUpdateState = prev.copy(
                                isChecking = false,
                                availableUpdate = update,
                                isUpToDate = update == null,
                                dismissedBanner = if (manual) false else (sameVersion && prev.dismissedBanner),
                                downloadedApkPath = if (sameVersion) prev.downloadedApkPath else null,
                                needsInstallPermission = if (sameVersion) prev.needsInstallPermission else false,
                                errorMessage = null,
                                lastCheckedAtMs = System.currentTimeMillis()
                            )
                        )
                    }
                    if (manual) {
                        if (update != null) {
                            showToast("Update v${update.versionName} is available")
                        } else {
                            showToast("AuraStream v${BuildConfig.VERSION_NAME} is up to date")
                        }
                    }
                }.onFailure { err ->
                    val msg = err.localizedMessage?.takeIf { it.isNotBlank() } ?: "Could not check for updates"
                    _uiState.update { state ->
                        state.copy(
                            appUpdateState = state.appUpdateState.copy(
                                isChecking = false,
                                errorMessage = if (manual) msg else null,
                                lastCheckedAtMs = System.currentTimeMillis()
                            )
                        )
                    }
                    if (manual) {
                        showToast(msg)
                    }
                }
            } finally {
                _uiState.update { state ->
                    if (state.appUpdateState.isChecking) {
                        state.copy(appUpdateState = state.appUpdateState.copy(isChecking = false))
                    } else state
                }
            }
        }
        return true
    }

    fun downloadAndInstallAppUpdate(context: Context) {
        val state = _uiState.value.appUpdateState
        val update = state.availableUpdate ?: return
        if (state.isDownloading) return

        // If already downloaded & valid on disk, launch installer immediately
        val cachedPath = state.downloadedApkPath
        if (!cachedPath.isNullOrBlank()) {
            val cachedFile = File(cachedPath)
            if (AppUpdater.verifyInstallableApkArchive(cachedFile)) {
                launchVerifiedUpdateInstaller(context, cachedFile)
                return
            } else {
                runCatching { cachedFile.delete() }
                _uiState.update { cur ->
                    cur.copy(appUpdateState = cur.appUpdateState.copy(downloadedApkPath = null))
                }
            }
        }

        val appCtx = context.applicationContext
        val activityRef = WeakReference(AppUpdater.findActivity(context))
        appUpdateDownloadJob?.cancel()
        appUpdateDownloadJob = viewModelScope.launch {
            _uiState.update { cur ->
                cur.copy(
                    appUpdateState = cur.appUpdateState.copy(
                        isDownloading = true,
                        downloadProgressPercent = 0,
                        downloadedBytes = 0L,
                        totalBytes = update.sizeBytes,
                        errorMessage = null,
                        needsInstallPermission = false,
                        dismissedBanner = false
                    )
                )
            }
            try {
                val downloadResult = AppUpdater.downloadApk(appCtx, update) { downloaded, total, pct ->
                    _uiState.update { cur ->
                        cur.copy(
                            appUpdateState = cur.appUpdateState.copy(
                                isDownloading = true,
                                downloadedBytes = downloaded,
                                totalBytes = total,
                                downloadProgressPercent = pct
                            )
                        )
                    }
                }
                downloadResult.onSuccess { apkFile ->
                    _uiState.update { cur ->
                        cur.copy(
                            appUpdateState = cur.appUpdateState.copy(
                                isDownloading = false,
                                downloadProgressPercent = 100,
                                downloadedBytes = apkFile.length(),
                                totalBytes = apkFile.length(),
                                downloadedApkPath = apkFile.absolutePath,
                                errorMessage = null
                            )
                        )
                    }
                    val launchCtx: Context = activityRef.get()
                        ?.takeUnless { it.isFinishing || it.isDestroyed }
                        ?: appCtx
                    launchVerifiedUpdateInstaller(launchCtx, apkFile)
                }.onFailure { err ->
                    val msg = err.localizedMessage?.takeIf { it.isNotBlank() } ?: "Update download failed"
                    _uiState.update { cur ->
                        cur.copy(
                            appUpdateState = cur.appUpdateState.copy(
                                isDownloading = false,
                                errorMessage = msg
                            )
                        )
                    }
                    showToast(msg)
                }
            } catch (ce: CancellationException) {
                _uiState.update { cur ->
                    cur.copy(
                        appUpdateState = cur.appUpdateState.copy(
                            isDownloading = false,
                            downloadProgressPercent = 0,
                            errorMessage = null
                        )
                    )
                }
                throw ce
            }
        }
    }

    fun refreshInstallPermissionState(context: Context) {
        val currentState = _uiState.value.appUpdateState
        val cachedPath = currentState.downloadedApkPath
        val cachedStillValid = cachedPath.isNullOrBlank() || AppUpdater.verifyInstallableApkArchive(File(cachedPath))
        if (!cachedPath.isNullOrBlank() && !cachedStillValid) {
            runCatching { File(cachedPath).delete() }
        }
        val permissionGrantedNow = android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.O &&
            currentState.needsInstallPermission &&
            context.packageManager.canRequestPackageInstalls()
        if (permissionGrantedNow || !cachedStillValid) {
            _uiState.update { cur ->
                cur.copy(
                    appUpdateState = cur.appUpdateState.copy(
                        needsInstallPermission = if (permissionGrantedNow) false else cur.appUpdateState.needsInstallPermission,
                        downloadedApkPath = if (cachedStillValid) cur.appUpdateState.downloadedApkPath else null,
                        errorMessage = if (permissionGrantedNow) null else cur.appUpdateState.errorMessage
                    )
                )
            }
        }
    }

    fun retryInstallDownloadedApk(context: Context) {
        val path = _uiState.value.appUpdateState.downloadedApkPath ?: return
        val file = File(path)
        if (AppUpdater.verifyInstallableApkArchive(file)) {
            val launchCtx: Context = AppUpdater.findActivity(context)
                ?.takeUnless { it.isFinishing || it.isDestroyed }
                ?: context.applicationContext
            launchVerifiedUpdateInstaller(launchCtx, file)
        } else {
            runCatching { file.delete() }
            _uiState.update { cur ->
                cur.copy(appUpdateState = cur.appUpdateState.copy(downloadedApkPath = null))
            }
            downloadAndInstallAppUpdate(context)
        }
    }

    private fun launchVerifiedUpdateInstaller(context: Context, apkFile: File) {
        when (AppUpdater.launchApkInstaller(context, apkFile)) {
            InstallLaunchResult.LAUNCHED -> {
                _uiState.update { cur ->
                    cur.copy(appUpdateState = cur.appUpdateState.copy(needsInstallPermission = false, errorMessage = null))
                }
            }
            InstallLaunchResult.NEEDS_UNKNOWN_SOURCES_PERMISSION -> {
                _uiState.update { cur ->
                    cur.copy(appUpdateState = cur.appUpdateState.copy(needsInstallPermission = true))
                }
                showToast("Allow 'Install unknown apps' for AuraStream, then tap Install Update")
            }
            InstallLaunchResult.FILE_INVALID -> {
                runCatching { apkFile.delete() }
                _uiState.update { cur ->
                    cur.copy(
                        appUpdateState = cur.appUpdateState.copy(
                            downloadedApkPath = null,
                            errorMessage = "Downloaded package was invalid. Tap to retry."
                        )
                    )
                }
                showToast("Downloaded APK could not be verified. Please retry.")
            }
            InstallLaunchResult.FAILED -> {
                _uiState.update { cur ->
                    cur.copy(
                        appUpdateState = cur.appUpdateState.copy(
                            errorMessage = "Could not open Android package installer"
                        )
                    )
                }
                showToast("Unable to open installer on this device")
            }
        }
    }

    fun cancelAppUpdateDownload() {
        appUpdateDownloadJob?.cancel()
        appUpdateDownloadJob = null
        _uiState.update { cur ->
            cur.copy(
                appUpdateState = cur.appUpdateState.copy(
                    isDownloading = false,
                    downloadProgressPercent = 0,
                    errorMessage = null
                )
            )
        }
        showToast("Update download cancelled")
    }

    fun dismissAppUpdateBanner() {
        _uiState.update { cur ->
            cur.copy(appUpdateState = cur.appUpdateState.copy(dismissedBanner = true))
        }
    }

    private fun computeAndPublishCacheBreakdown(appCtx: Context) {
        val videoBytes = EpisodePrebufferManager.cacheSizeBytes(appCtx)
        val videoCapBytes = EpisodePrebufferManager.maxCacheBytes(appCtx)
        val (subtitleBytes, subtitleCount) = VoiceSubtitleEngine.cacheStats(appCtx)
        val coverBytes = AesImageDecryptor.cacheSizeBytes()
        val apiEntries = api.apiCacheEntryCount() + _uiState.value.playInfoCache.size
        val offlineBytes = repository.offlineDownloadsTotalBytes()
        val freeBytes = repository.availableStorageBytes()
        _uiState.update { state ->
            state.copy(
                cacheBreakdown = CacheBreakdown(
                    videoPrebufferBytes = videoBytes,
                    videoPrebufferCapBytes = videoCapBytes,
                    subtitleCacheBytes = subtitleBytes,
                    subtitleCacheCount = subtitleCount,
                    coverImageBytes = coverBytes,
                    apiCacheEntries = apiEntries,
                    offlineDownloadsBytes = offlineBytes,
                    freeStorageBytes = freeBytes
                )
            )
        }
    }

    fun refreshCacheBreakdown(context: Context) {
        val appCtx = context.applicationContext
        viewModelScope.launch(Dispatchers.IO) {
            computeAndPublishCacheBreakdown(appCtx)
        }
    }

    fun clearVideoPrebufferCache(context: Context) {
        val appCtx = context.applicationContext
        prebufferJob?.cancel()
        prebufferJob = null
        fullCacheJob?.cancel()
        fullCacheJob = null
        viewModelScope.launch(Dispatchers.IO) {
            val freedBytes = EpisodePrebufferManager.clearCache(appCtx)
            val freedMb = freedBytes.toFloat() / (1024f * 1024f)
            _uiState.update {
                it.copy(
                    ramCacheFreedMb = freedMb,
                    fullCachedEpisodeKeys = emptySet()
                )
            }
            computeAndPublishCacheBreakdown(appCtx)
            showToast(String.format(java.util.Locale.US, "Cleared %.1f MB of video pre-buffer cache", freedMb))
        }
    }

    fun clearSubtitleCache(context: Context) {
        val appCtx = context.applicationContext
        viewModelScope.launch(Dispatchers.IO) {
            val freedBytes = VoiceSubtitleEngine.clearOnlineCache(appCtx)
            val freedKb = freedBytes.toFloat() / 1024f
            _uiState.update { st ->
                st.copy(
                    subtitleTracks = st.subtitleTracks.filterValues { it.isGenerating || it.isFromOfflineBundle }
                )
            }
            computeAndPublishCacheBreakdown(appCtx)
            if (freedBytes >= 1024L * 1024L) {
                showToast(
                    String.format(
                        java.util.Locale.US,
                        "Cleared %.1f MB of online voice CC cache",
                        freedBytes.toFloat() / (1024f * 1024f)
                    )
                )
            } else {
                showToast(String.format(java.util.Locale.US, "Cleared %.0f KB of online voice CC cache", freedKb))
            }
        }
    }

    fun clearCoverImageCache(context: Context) {
        val appCtx = context.applicationContext
        viewModelScope.launch(Dispatchers.IO) {
            val before = AesImageDecryptor.cacheSizeBytes()
            AesImageDecryptor.clearCache()
            val freedMb = before.toFloat() / (1024f * 1024f)
            _uiState.update { it.copy(ramCacheFreedMb = freedMb) }
            computeAndPublishCacheBreakdown(appCtx)
            showToast(String.format(java.util.Locale.US, "Cleared %.1f MB of cover image cache", freedMb))
        }
    }

    fun clearApiMetadataCache(context: Context) {
        val appCtx = context.applicationContext
        viewModelScope.launch(Dispatchers.IO) {
            val cleared = api.clearApiCache() + _uiState.value.playInfoCache.size
            _uiState.update { it.copy(playInfoCache = emptyMap()) }
            computeAndPublishCacheBreakdown(appCtx)
            showToast("Cleared $cleared cached API entries")
        }
    }

    fun runRamBoosterAndCachePurge(context: Context? = null) {
        prebufferJob?.cancel()
        prebufferJob = null
        fullCacheJob?.cancel()
        fullCacheJob = null
        val appCtx = context?.applicationContext
        val isDownloadingUpdate = _uiState.value.appUpdateState.isDownloading
        viewModelScope.launch(Dispatchers.IO) {
            val videoBytes = if (appCtx != null) EpisodePrebufferManager.clearCache(appCtx) else 0L
            val subtitleBytes = if (appCtx != null) VoiceSubtitleEngine.clearOnlineCache(appCtx) else 0L
            val audioTmpBytes = if (appCtx != null && subtitleJobs.isEmpty()) {
                EpisodeAudioExtractor.cleanupStaleTempFiles(appCtx, maxAgeMs = 0L)
            } else 0L
            val imageBytes = AesImageDecryptor.cacheSizeBytes()
            AesImageDecryptor.clearCache()
            api.clearApiCache()
            val updateApkBytes = if (appCtx != null && !isDownloadingUpdate) {
                listOf(File(appCtx.cacheDir, "updates"), File(appCtx.cacheDir, "app_updates")).sumOf { dir ->
                    runCatching {
                        if (dir.exists()) {
                            val size = dir.walkTopDown().filter { it.isFile }.sumOf { it.length() }
                            dir.deleteRecursively()
                            size
                        } else 0L
                    }.getOrDefault(0L)
                }
            } else 0L
            val totalFreedBytes = videoBytes + subtitleBytes + audioTmpBytes + imageBytes + updateApkBytes
            val freedMb = totalFreedBytes.toFloat() / (1024f * 1024f)
            _uiState.update { state ->
                state.copy(
                    playInfoCache = emptyMap(),
                    fullCachedEpisodeKeys = emptySet(),
                    subtitleTracks = state.subtitleTracks.filterValues { it.isFromOfflineBundle || it.isGenerating },
                    ramCacheFreedMb = freedMb,
                    appUpdateState = if (!isDownloadingUpdate && updateApkBytes > 0L) {
                        state.appUpdateState.copy(downloadedApkPath = null)
                    } else {
                        state.appUpdateState
                    }
                )
            }
            if (appCtx != null) {
                computeAndPublishCacheBreakdown(appCtx)
            }
            showToast(
                String.format(
                    java.util.Locale.US,
                    "Cleared %.1f MB of temp cache (offline downloads protected)",
                    freedMb
                )
            )
        }
    }

    fun autoRecoverAndRefreshFeed() {
        viewModelScope.launch {
            _uiState.update { it.copy(isLoadingFeed = true, feedError = null) }
            try {
                val results = api.probeAllLines()
                val fastest = results.filter { it.ok }.minByOrNull { it.ms }
                if (fastest != null) {
                    val lineChanged = api.currentBase != fastest.url
                    api.baseLineUrl = fastest.url
                    if (lineChanged) {
                        AesImageDecryptor.clearFailedUrls()
                    }
                    _uiState.update {
                        it.copy(
                            lineProbes = results,
                            baseLineUrl = fastest.url,
                            playInfoCache = if (lineChanged) emptyMap() else it.playInfoCache,
                            playErrorByKey = if (lineChanged) emptyMap() else it.playErrorByKey
                        )
                    }
                    persistVault()
                } else {
                    _uiState.update { it.copy(lineProbes = results) }
                }
                refreshHomeFeed()
                loadDiscoveryMetadata()
            } catch (ce: CancellationException) {
                throw ce
            } catch (_: Throwable) {
                _uiState.update {
                    it.copy(
                        isLoadingFeed = false,
                        feedError = api.lastNetworkError ?: "Unable to recover streaming line. Tap Retry."
                    )
                }
            }
        }
    }

    // Streaming Source Line Probing & Switching
    fun probeStreamingLines() {
        viewModelScope.launch {
            _uiState.update { it.copy(isProbingLines = true) }
            try {
                val results = api.probeAllLines()
                _uiState.update {
                    it.copy(
                        lineProbes = results,
                        isProbingLines = false
                    )
                }
                if (_uiState.value.autoLine) {
                    val fastest = results.filter { it.ok }.minByOrNull { it.ms }
                    if (fastest != null &&
                        !fastest.url.trim().trimEnd('/').equals(api.currentBase.trim().trimEnd('/'), ignoreCase = true)
                    ) {
                        selectBaseLine(fastest.url, silent = true)
                    }
                }
            } finally {
                _uiState.update { it.copy(isProbingLines = false) }
            }
        }
    }

    fun switchToFastestMirror() {
        switchToFastestMirrorAndRetry(videoId = 0, epNum = 0)
    }

    fun switchToFastestMirrorAndRetry(videoId: Int, epNum: Int) {
        if (_uiState.value.isProbingLines) return
        viewModelScope.launch {
            _uiState.update { it.copy(isProbingLines = true) }
            try {
                val results = api.probeAllLines()
                val fastest = results.filter { it.ok }.minByOrNull { it.ms }
                val metrics = withContext(Dispatchers.IO) { repository.readWifiLinkMetrics() }
                if (fastest != null) {
                    val lineChanged = api.currentBase != fastest.url
                    api.baseLineUrl = fastest.url
                    AesImageDecryptor.clearFailedUrls()
                    _uiState.update {
                        it.copy(
                            lineProbes = results,
                            baseLineUrl = fastest.url,
                            playInfoCache = if (lineChanged) emptyMap() else it.playInfoCache,
                            playErrorByKey = emptyMap(),
                            isProbingLines = false,
                            wifiMetrics = metrics
                        )
                    }
                    saveLocalOnly()
                    val displayNode = if (com.aurastream.app.data.AuraSecurityGuard.isPublicRestrictedUi) {
                        com.aurastream.app.data.AuraSecurityGuard.publicSafeNodeName(fastest.url)
                    } else {
                        fastest.name
                    }
                    showToast("Switched to fastest mirror ($displayNode, ${fastest.ms} ms)")
                    if (videoId > 0 && epNum > 0) {
                        ensureVideoDetailLoaded(videoId, epNum, forceRefreshPlay = true)
                    }
                } else {
                    _uiState.update {
                        it.copy(
                            lineProbes = results,
                            isProbingLines = false,
                            wifiMetrics = metrics
                        )
                    }
                    showToast("Could not reach any mirror right now")
                }
            } finally {
                _uiState.update { it.copy(isProbingLines = false) }
            }
        }
    }

    fun selectBaseLine(url: String, silent: Boolean = false) {
        val cleaned = url.trim().trimEnd('/')
        if (cleaned.isEmpty()) return
        val lineChanged = api.currentBase != cleaned
        api.baseLineUrl = cleaned
        AesImageDecryptor.clearFailedUrls()
        _uiState.update {
            it.copy(
                baseLineUrl = cleaned,
                playInfoCache = if (lineChanged) emptyMap() else it.playInfoCache,
                playErrorByKey = emptyMap()
            )
        }
        persistVault()
        if (!silent) {
            val safeNode = com.aurastream.app.data.AuraSecurityGuard.publicSafeNodeName(cleaned)
            showToast("Switched active streaming node to $safeNode")
        }
        refreshHomeFeed()
        loadDiscoveryMetadata()
    }

    // Network Diagnostics
    fun runNetworkDiagnostics() {
        viewModelScope.launch {
            _uiState.update { it.copy(isRunningDiag = true) }
            try {
                val report = api.runNetworkDiagnostics()
                _uiState.update {
                    it.copy(
                        netDiagReport = report,
                        isRunningDiag = false
                    )
                }
            } finally {
                _uiState.update { it.copy(isRunningDiag = false) }
            }
        }
    }

    companion object {
        private const val TAG = "AuraViewModel"
        private const val ONBOARDING_PREFS = "aurastream_onboarding_v1"
        private const val MAX_AUTO_DOWNLOAD_RETRIES = 5
        private const val MAX_PARALLEL_DOWNLOADS = 2
        const val COMMUNITY_POST_VIDEO_ID_OFFSET = 900_000_000
        val hasActiveOrQueuedDownloads = AtomicBoolean(false)

        private fun isGenericDramaTitle(title: String?): Boolean {
            val lower = title.orEmpty().trim().lowercase()
            return lower.isEmpty() || lower == "short drama" || lower == "short dramas"
        }

        private val SERIES_KEY_STRIP_REGEX = Regex("""[^\p{L}\p{N}]+""")

        internal fun normalizeSeriesKey(title: String): String {
            val base = extractSeasonBaseTitle(title) ?: title.trim()
            return base.lowercase().replace(SERIES_KEY_STRIP_REGEX, "")
        }

        /**
         * Ensures the Home vertical feed shows one representative entry per drama franchise
         * so scrolling always moves to a distinct series (other seasons remain accessible in Episodes & Seasons).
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
         * Ensures downloadedBytes, totalBytes, and progressPercent are always mathematically consistent
         * across active ticks, HLS/MP4 resumes, retries, and failures so the UI never displays
         * mismatched percentages (e.g. 24.8 MB / 70.1 MB showing 3%).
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

        internal fun formatFriendlyDownloadError(raw: String?): String {
            val cleaned = raw.orEmpty().trim()
            if (cleaned.isEmpty()) return "Stream unavailable"
            val lower = cleaned.lowercase()
            return when {
                lower.contains("low phone storage") -> cleaned.take(48)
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
                lower.contains("local playback verification") -> "File verification failed"
                else -> cleaned.take(44)
            }
        }
    }
}
