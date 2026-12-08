package com.aurastream.app.ui

import android.content.Context
import android.util.Log
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.aurastream.app.BuildConfig
import com.aurastream.app.data.*
import com.google.firebase.firestore.FirebaseFirestoreException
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
    val audioSyncOffsetMs: Int = 0,
    val useEnglishDubAudio: Boolean = true,
    val autoDubOfflineVideos: Boolean = true,
    val dubBackgroundMixLevel: DubBackgroundMixLevel = DubBackgroundMixLevel.SOFT,
    val dubVoiceStyle: DubVoiceStyle = DubVoiceStyle.CINEMATIC_US,
    val dubbedAudioPathsByKey: Map<String, String> = emptyMap(),
    val dubMetaSummaryByKey: Map<String, String> = emptyMap(),
    val dubVersionByKey: Map<String, Long> = emptyMap(),
    val dubbingKeys: Set<String> = emptySet(),
    val dubbingStatusByKey: Map<String, String> = emptyMap(),
    val dubbingErrorByKey: Map<String, String> = emptyMap(),
    val isBatchDubbing: Boolean = false,
    val batchDubProgress: String? = null,
    val isPreviewingVoiceStyle: Boolean = false,
    val systemHealthReport: SystemHealthReport? = null,
    val isRunningSystemHealthCheck: Boolean = false,
    val storyRecapByVideo: Map<Int, String> = emptyMap(),
    val storyRecapEpisodeByVideo: Map<Int, Int> = emptyMap(),
    val isGeneratingRecapByVideo: Set<Int> = emptySet(),
    val userProfile: UserProfile? = null,
    val authMode: AuthMode = AuthMode.GOOGLE,
    val accountEmail: String? = null,
    val cloudSynced: Boolean = false,
    val isSyncingCloud: Boolean = false,
    val lastCloudSyncAtMs: Long = 0L,
    val cloudSyncError: String? = null,
    val baseLineUrl: String = AuraApiClient.DEFAULT_BASE_URL,
    val lineProbes: List<LineProbeResult> = emptyList(),
    val isProbingLines: Boolean = false,
    val netDiagReport: NetDiagReport? = null,
    val isRunningDiag: Boolean = false,
    val ramCacheFreedMb: Float = 0f,
    val cacheBreakdown: CacheBreakdown = CacheBreakdown(),
    val isDownloadQueuePaused: Boolean = false,
    val manualDownloadRequestCount: Int = 0,
    val appUpdateState: AppUpdateState = AppUpdateState(),
    val userGeminiApiKey: String = "",
    val userGeminiApiKeys: List<String> = emptyList(),
    val apiKeyPromptDismissed: Boolean = false,
    val showApiKeySetupModal: Boolean = false,
    val toastMessage: String? = null
)

data class CacheBreakdown(
    val videoPrebufferBytes: Long = 0L,
    val videoPrebufferCapBytes: Long = 150L * 1024L * 1024L,
    val coverImageBytes: Long = 0L,
    val apiCacheEntries: Int = 0,
    val offlineDownloadsBytes: Long = 0L,
    val freeStorageBytes: Long = -1L
)

class AuraViewModel(
    private val repository: AuraRepository,
    private val cloudRepository: AuraCloudSyncRepository? = null,
    val currentUserId: String = "",
    private val authMode: AuthMode = if (currentUserId.isNotBlank()) AuthMode.GOOGLE else AuthMode.GUEST,
    private val accountDisplayName: String = "",
    private val accountEmail: String? = null,
    private val onLocalDisplayNameUpdated: ((String) -> Unit)? = null,
    private val pendingMergeAccountKey: String? = null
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
    private val prefetchingPlayInfoKeys: MutableSet<String> = ConcurrentHashMap.newKeySet()
    private val dubJobs = ConcurrentHashMap<String, Job>()
    private val dubPipelineMutex = Mutex()
    private var batchDubJob: Job? = null
    private val fetchingCoverMetaIds: MutableSet<Int> = ConcurrentHashMap.newKeySet()
    private val networkWakeFlow = MutableSharedFlow<Unit>(extraBufferCapacity = 16)
    private var lastProgressSyncMs = 0L
    private var lastProgressSyncKey = ""
    private var sleepTimerJob: Job? = null
    private var toastJob: Job? = null
    private var cloudVaultJob: Job? = null
    private var cloudHistoryJob: Job? = null
    private var cloudSyncPushJob: Job? = null
    private val inFlightCloudVaultPushes = java.util.concurrent.atomic.AtomicInteger(0)
    @Volatile
    private var lastLocalVaultMutationAtMs: Long = 0L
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
    private var networkObserverJob: Job? = null
    private var userExplicitlyChangedThemeInSession: Boolean = false
    private val recentlyShownHomeIds = LinkedHashSet<Int>()
    private var homeConsecutiveEmptyPages = 0
    private var homeFallbackCursor = 0
    private val channelConsecutiveEmptyByCate = ConcurrentHashMap<String, Int>()
    private var communityConsecutiveEmpty = 0
    private val tagConsecutiveEmptyBySlug = ConcurrentHashMap<String, Int>()
    private var lastRandomDiscoveryPage = 1
    private val sessionRng = kotlin.random.Random(System.currentTimeMillis())

    init {
        val vault = repository.loadVaultState(verifyOfflineFiles = false)
        val defaultLabel = when (authMode) {
            AuthMode.GOOGLE -> "AuraStream Viewer"
            AuthMode.EMAIL -> accountEmail?.substringBefore("@")?.ifBlank { null } ?: "Email Member"
            AuthMode.GUEST -> "Guest Viewer"
        }
        val resolvedName = accountDisplayName.ifBlank {
            vault.userProfile?.nickname?.ifBlank { null } ?: defaultLabel
        }
        val resolvedSign = when (authMode) {
            AuthMode.GOOGLE -> "Google Cloud Sync Active"
            AuthMode.EMAIL -> "Email Account · Signed In on Device"
            AuthMode.GUEST -> "Guest Mode · Local Only"
        }
        val savedDesc = vault.userProfile?.desc?.trim().orEmpty()
        val initialBio = if (savedDesc.isNotBlank() && !savedDesc.equals(accountEmail.orEmpty().trim(), ignoreCase = true)) {
            savedDesc
        } else {
            ""
        }
        val initialProfile = UserProfile(
            id = ((currentUserId.ifBlank { accountEmail ?: authMode.name }).hashCode() and 0x7FFFFFFF),
            username = accountEmail?.substringBefore("@") ?: vault.userProfile?.username ?: authMode.name.lowercase(),
            nickname = resolvedName,
            avatarColor = when (authMode) {
                AuthMode.GOOGLE -> "#0068E6"
                AuthMode.EMAIL -> "#2E7D32"
                AuthMode.GUEST -> "#4E5568"
            },
            sign = resolvedSign,
            desc = initialBio,
            userType = authMode.name.lowercase()
        )
        api.autoLineFailover = vault.autoLine
        if (api.wifiTurboMode != vault.wifiTurboMode) {
            api.setWifiTurboEnabled(vault.wifiTurboMode)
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
                audioSyncOffsetMs = vault.audioSyncOffsetMs,
                useEnglishDubAudio = vault.useEnglishDubAudio,
                autoDubOfflineVideos = vault.autoDubOfflineVideos,
                dubBackgroundMixLevel = runCatching { DubBackgroundMixLevel.valueOf(vault.dubBackgroundMixLevel) }
                    .getOrDefault(DubBackgroundMixLevel.SOFT),
                dubVoiceStyle = runCatching { DubVoiceStyle.valueOf(vault.dubVoiceStyle) }
                    .getOrDefault(DubVoiceStyle.CINEMATIC_US),
                userProfile = initialProfile,
                authMode = authMode,
                accountEmail = accountEmail,
                baseLineUrl = api.currentBase,
                userGeminiApiKey = vault.userGeminiApiKey,
                userGeminiApiKeys = vault.userGeminiApiKeys,
                apiKeyPromptDismissed = vault.apiKeyPromptDismissed
            )
        }
        EdgeNeuralTtsClient.activeVoiceStyle = _uiState.value.dubVoiceStyle
        AuraGeminiKeyManager.syncKeysFromStorage(vault.userGeminiApiKey, vault.userGeminiApiKeys)
        if (AuraGeminiKeyManager.getRawKeys().isNotEmpty()) {
            viewModelScope.launch(Dispatchers.IO) {
                runCatching { AuraGeminiKeyManager.verifyAllKeys() }
            }
        }

        if (restoredActive.isNotEmpty()) {
            repository.syncDownloadNotification(_uiState.value.activeDownloads)
        }
        observeNotificationCommands()
        observeNetworkChanges()
        if (restoredActive.values.any { !it.paused && it.failedReason == null }) {
            scheduleDownloadWorkers()
        }

        // Run pending account merge, measure restored partial downloads, read Wi-Fi link metrics, sweep orphaned dirs & verify offline files off Main Thread
        val initialActiveKeys = completedKeys + restoredActive.keys
        val pendingSnapshot = vault.pendingDownloads
        viewModelScope.launch(Dispatchers.IO) {
            val mergedVault = if (!pendingMergeAccountKey.isNullOrBlank()) {
                runCatching { repository.mergeFromAccount(pendingMergeAccountKey) }.getOrNull()
            } else {
                null
            }
            if (mergedVault != null) {
                val normalizedMergedOffline = mergedVault.offlineEpisodes.map { ep ->
                    val normalized = DramaTranslator.formatDramaTitle(ep.title).ifBlank { ep.title }
                    if (normalized == ep.title) ep else ep.copy(title = normalized)
                }
                val normalizedMergedHistory = mergedVault.history.map { h ->
                    val normalized = DramaTranslator.formatDramaTitle(h.title).ifBlank { h.title }
                    if (normalized == h.title) h else h.copy(title = normalized)
                }
                val mergedKeys = normalizedMergedOffline.map { it.videoId to it.epNum }.toSet()
                val mergedApiKeys = (
                    _uiState.value.userGeminiApiKeys +
                        mergedVault.userGeminiApiKeys +
                        listOf(_uiState.value.userGeminiApiKey, mergedVault.userGeminiApiKey)
                    ).map { it.trim() }.filter { it.isNotEmpty() }.distinct().take(AuraGeminiKeyManager.MAX_KEY_POOL_SIZE)
                val mergedPrimaryApiKey = mergedApiKeys.firstOrNull().orEmpty()
                if (mergedApiKeys.isNotEmpty()) {
                    AuraGeminiKeyManager.syncKeysFromStorage(mergedPrimaryApiKey, mergedApiKeys)
                    viewModelScope.launch(Dispatchers.IO) {
                        runCatching { AuraGeminiKeyManager.verifyAllKeys() }
                    }
                }
                _uiState.update { state ->
                    val combinedOffline = (state.offlineEpisodes + normalizedMergedOffline)
                        .distinctBy { it.videoId to it.epNum }
                    val combinedHistory = (state.history + normalizedMergedHistory)
                        .sortedByDescending { it.at }
                        .distinctBy { it.id }
                        .take(40)
                    state.copy(
                        likes = state.likes + mergedVault.likes,
                        favs = state.favs + mergedVault.favs,
                        watchLater = state.watchLater + mergedVault.watchLater,
                        follows = state.follows + mergedVault.follows,
                        history = combinedHistory,
                        searchHist = (state.searchHist + mergedVault.searchHist)
                            .map { it.trim() }
                            .filter { it.isNotEmpty() }
                            .distinctBy { it.lowercase() }
                            .take(20),
                        offlineEpisodes = combinedOffline,
                        verifiedOfflineKeys = state.verifiedOfflineKeys + mergedKeys,
                        userGeminiApiKey = mergedPrimaryApiKey,
                        userGeminiApiKeys = mergedApiKeys,
                        apiKeyPromptDismissed = state.apiKeyPromptDismissed || mergedVault.apiKeyPromptDismissed || mergedApiKeys.isNotEmpty()
                    )
                }
                if (cloudRepository != null && authMode == AuthMode.GOOGLE && currentUserId.isNotBlank()) {
                    pushVaultToCloud(immediate = false)
                    if (normalizedMergedHistory.isNotEmpty()) {
                        runCatching { cloudRepository.syncWatchHistoryBatch(currentUserId, normalizedMergedHistory) }
                    }
                }
            }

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
                        if (child.name.startsWith("dub_tmp_")) {
                            child.deleteRecursively()
                            return@forEach
                        }
                        val m = regex.matchEntire(child.name) ?: return@forEach
                        val folderKey = "${m.groupValues[1]}:${m.groupValues[2]}"
                        val hasSavedDub = File(child, "dub_en.wav").let { it.exists() && it.length() > 44L }
                        if (!liveKeys.contains(folderKey) && !hasSavedDub) {
                            child.deleteRecursively()
                        } else {
                            // Sweep any interrupted dub_tmp_* scratch folders left inside live episode folders
                            child.listFiles()?.forEach { nested ->
                                if (nested.isDirectory && nested.name.startsWith("dub_tmp_")) {
                                    nested.deleteRecursively()
                                }
                            }
                        }
                    }
                }
            }
            val offlineToVerify = _uiState.value.offlineEpisodes
            if (offlineToVerify.isNotEmpty()) {
                val verified = offlineToVerify
                    .filter { ep -> AuraRepository.isOfflineMediaPlayable(ep.videoUrl) }
                    .map { ep -> ep.videoId to ep.epNum }
                    .toSet()
                val startupKeys = offlineToVerify.map { ep -> ep.videoId to ep.epNum }.toSet()
                val prunedAny = verified.size < startupKeys.size
                _uiState.update { state ->
                    // Preserve any episodes newly completed since startup while pruning broken ones
                    val newlyAdded = state.offlineEpisodes
                        .filter { ep -> (ep.videoId to ep.epNum) !in startupKeys }
                        .map { ep -> ep.videoId to ep.epNum }
                        .toSet()
                    val keptEpisodes = if (prunedAny) {
                        state.offlineEpisodes.filter { ep ->
                            val k = ep.videoId to ep.epNum
                            k in verified || k in newlyAdded
                        }
                    } else {
                        state.offlineEpisodes
                    }
                    state.copy(
                        offlineEpisodes = keptEpisodes,
                        verifiedOfflineKeys = verified + newlyAdded
                    )
                }
                if (prunedAny) {
                    saveLocalOnly()
                }
            }
            val savedDubs = HashMap<String, String>()
            val savedDubVersions = HashMap<String, Long>()
            val savedDubBadges = HashMap<String, String>()
            val epFolderRegex = Regex("""^(\d+)_ep(\d+)$""")
            mediaRoot.listFiles()?.forEach { child ->
                if (!child.isDirectory) return@forEach
                val m = epFolderRegex.matchEntire(child.name) ?: return@forEach
                val vId = m.groupValues[1].toIntOrNull() ?: return@forEach
                val eNum = m.groupValues[2].toIntOrNull() ?: return@forEach
                val dubPath = OfflineVoiceDubber.findSavedDubPath(mediaRoot, vId, eNum)
                if (!dubPath.isNullOrBlank()) {
                    val key = "$vId:$eNum"
                    savedDubs[key] = dubPath
                    savedDubVersions[key] = File(dubPath).lastModified().coerceAtLeast(1L)
                    val meta = OfflineVoiceDubber.loadSavedDubMeta(mediaRoot, vId, eNum)
                    val badge = OfflineVoiceDubber.formatDubMetaBadge(meta)
                    if (badge.isNotBlank()) savedDubBadges[key] = badge
                }
            }
            if (savedDubs.isNotEmpty()) {
                _uiState.update { state ->
                    state.copy(
                        dubbedAudioPathsByKey = state.dubbedAudioPathsByKey + savedDubs,
                        dubMetaSummaryByKey = state.dubMetaSummaryByKey + savedDubBadges,
                        dubVersionByKey = state.dubVersionByKey + savedDubVersions
                    )
                }
            }
        }

        if (authMode == AuthMode.GOOGLE && currentUserId.isNotBlank()) {
            if (cloudRepository != null) {
                startCloudSync()
            } else {
                _uiState.update {
                    it.copy(
                        cloudSynced = false,
                        isSyncingCloud = false,
                        cloudSyncError = "Cloud sync unavailable on this build"
                    )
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
                        if (_uiState.value.isBatchDubbing || _uiState.value.dubbingKeys.isNotEmpty()) {
                            cancelAllActiveDubbing()
                        }
                    }
                }
            }
        }
    }

    private fun syncBackgroundServiceNotification(state: AuraUiState = _uiState.value) {
        val activeDubCount = state.dubbingKeys.size.coerceAtLeast(if (state.isBatchDubbing) 1 else 0)
        val firstDubKey = state.dubbingKeys.firstOrNull()
        val dubTitle = if (firstDubKey != null) {
            val parts = firstDubKey.split(":")
            val vId = parts.getOrNull(0)?.toIntOrNull()
            val ep = parts.getOrNull(1)?.toIntOrNull()
            val seriesTitle = (vId?.let { id ->
                state.knownVideos[id]?.title
                    ?: state.offlineEpisodes.firstOrNull { it.videoId == id }?.title
            }).orEmpty().ifBlank { "English AI Voice Dub" }
            if (ep != null) "$seriesTitle - EP $ep" else seriesTitle
        } else if (state.isBatchDubbing) {
            "English AI Voice Dubbing"
        } else {
            ""
        }
        val dubStatus = state.batchDubProgress?.takeIf { it.isNotBlank() }
            ?: firstDubKey?.let { state.dubbingStatusByKey[it] }.orEmpty()
        repository.syncDownloadNotification(
            activeDownloads = state.activeDownloads,
            activeDubbingCount = activeDubCount,
            activeDubbingTitle = dubTitle,
            activeDubbingStatus = dubStatus
        )
    }

    private fun cancelAllActiveDubbing() {
        batchDubJob?.cancel()
        batchDubJob = null
        val runningDubs = dubJobs.values.toList()
        dubJobs.clear()
        runningDubs.forEach { it.cancel() }
        _uiState.update { st ->
            st.copy(
                isBatchDubbing = false,
                batchDubProgress = null,
                dubbingKeys = emptySet(),
                dubbingStatusByKey = emptyMap()
            )
        }
        syncBackgroundServiceNotification()
    }

    private fun bootstrapUpstreamData() {
        // Start Home feed and discovery metadata immediately so carousels never swap cards after startup
        refreshHomeFeed()
        loadDiscoveryMetadata()
        val isLoopback = api.currentBase.contains("127.0.0.1") || api.currentBase.contains("localhost")
        if (!isLoopback) {
            viewModelScope.launch {
                launch { api.discoverMirrors() }
                delay(2000)
                if (repository.isNetworkAvailable()) {
                    checkForAppUpdate(manual = false)
                }
            }
        }
    }

    private fun startCloudSync() {
        val cloud = cloudRepository
        if (cloud == null) {
            if (currentUserId.isNotBlank()) {
                _uiState.update {
                    it.copy(
                        cloudSynced = false,
                        isSyncingCloud = false,
                        cloudSyncError = "Cloud sync unavailable on this build"
                    )
                }
            }
            return
        }
        if (currentUserId.isBlank()) return
        stopCloudSync()

        var initialVaultMerged = false
        cloudVaultJob = viewModelScope.launch {
            val handshakeWatchdog = launch {
                delay(12_000L)
                val st = _uiState.value
                if (!initialVaultMerged && !st.cloudSynced && st.cloudSyncError == null) {
                    _uiState.update {
                        it.copy(
                            isSyncingCloud = false,
                            cloudSyncError = if (repository.isNetworkAvailable()) {
                                "Cloud sync waiting · Tap Sync to retry"
                            } else {
                                "Offline · Cloud sync will resume online"
                            }
                        )
                    }
                }
            }
            try {
            cloud.observeUserVault(currentUserId)
                .catch { error ->
                    handshakeWatchdog.cancel()
                    val firestoreError = generateSequence(error) { it.cause }
                        .filterIsInstance<FirebaseFirestoreException>()
                        .firstOrNull()
                    if (firestoreError == null && error is CancellationException) throw error
                    val root = firestoreError ?: error
                    Log.w(TAG, "Cloud vault listener error", root)
                    _uiState.update {
                        it.copy(
                            cloudSynced = false,
                            isSyncingCloud = false,
                            cloudSyncError = root.localizedMessage ?: "Cloud sync unavailable"
                        )
                    }
                }
                .collect { remote ->
                    handshakeWatchdog.cancel()
                    if (remote == null) {
                        // First time user signed in: initialize their cloud vault and upload any local watch history
                        initialVaultMerged = true
                        pushVaultToCloud(immediate = true)
                        val localHistory = _uiState.value.history
                        if (localHistory.isNotEmpty()) {
                            viewModelScope.launch {
                                cloud.syncWatchHistoryBatch(currentUserId, localHistory)
                            }
                        }
                    } else {
                        val curSnapshot = _uiState.value
                        val hasPendingLocalPush = initialVaultMerged && (
                            inFlightCloudVaultPushes.get() > 0 ||
                                cloudSyncPushJob?.isActive == true ||
                                (System.currentTimeMillis() - lastLocalVaultMutationAtMs) in 0L..5_000L
                            )
                        val remoteLikes = remote.likes.map { it.toInt() }.toSet()
                        val remoteFavs = remote.favs.map { it.toInt() }.toSet()
                        val remoteWatchLater = remote.watchLater.map { it.toInt() }.toSet()
                        val remoteFollows = remote.follows.map { it.toInt() }.toSet()
                        val mergedLikes = when {
                            !initialVaultMerged -> (remoteLikes + curSnapshot.likes)
                            hasPendingLocalPush -> curSnapshot.likes
                            else -> remoteLikes
                        }
                        val mergedFavs = when {
                            !initialVaultMerged -> (remoteFavs + curSnapshot.favs)
                            hasPendingLocalPush -> curSnapshot.favs
                            else -> remoteFavs
                        }
                        val mergedWatchLater = when {
                            !initialVaultMerged -> (remoteWatchLater + curSnapshot.watchLater)
                            hasPendingLocalPush -> curSnapshot.watchLater
                            else -> remoteWatchLater
                        }
                        val mergedFollows = when {
                            !initialVaultMerged -> (remoteFollows + curSnapshot.follows)
                            hasPendingLocalPush -> curSnapshot.follows
                            else -> remoteFollows
                        }
                        val mergedSearchHist = when {
                            !initialVaultMerged -> (remote.searchHist + curSnapshot.searchHist).distinctBy { it.lowercase() }.take(20)
                            hasPendingLocalPush -> curSnapshot.searchHist
                            else -> remote.searchHist
                        }
                        val remoteKeyPool = (remote.userGeminiApiKeys + listOf(remote.userGeminiApiKey))
                            .map { it.trim() }
                            .filter { it.isNotEmpty() }
                            .distinct()
                        val localKeyPool = (curSnapshot.userGeminiApiKeys + listOf(curSnapshot.userGeminiApiKey))
                            .map { it.trim() }
                            .filter { it.isNotEmpty() }
                            .distinct()
                        val mergedApiKeys = when {
                            !initialVaultMerged -> (localKeyPool + remoteKeyPool).distinct().take(AuraGeminiKeyManager.MAX_KEY_POOL_SIZE)
                            hasPendingLocalPush -> localKeyPool.take(AuraGeminiKeyManager.MAX_KEY_POOL_SIZE)
                            remoteKeyPool.isEmpty() && localKeyPool.isNotEmpty() -> localKeyPool.take(AuraGeminiKeyManager.MAX_KEY_POOL_SIZE)
                            else -> (remoteKeyPool + localKeyPool).distinct().take(AuraGeminiKeyManager.MAX_KEY_POOL_SIZE)
                        }
                        val mergedPrimaryApiKey = mergedApiKeys.firstOrNull().orEmpty()
                        val mergedApiKeyPromptDismissed =
                            curSnapshot.apiKeyPromptDismissed || remote.apiKeyPromptDismissed || mergedApiKeys.isNotEmpty()

                        if (mergedApiKeys != AuraGeminiKeyManager.getRawKeys()) {
                            AuraGeminiKeyManager.syncKeysFromStorage(mergedPrimaryApiKey, mergedApiKeys)
                            if (mergedApiKeys.isNotEmpty()) {
                                viewModelScope.launch(Dispatchers.IO) {
                                    runCatching { AuraGeminiKeyManager.verifyAllKeys() }
                                }
                            }
                        }

                        val remoteTheme = runCatching { ThemePreference.valueOf(remote.themePreference) }
                            .getOrDefault(ThemePreference.LIGHT)
                        val resolvedTheme = if ((!initialVaultMerged && userExplicitlyChangedThemeInSession) || hasPendingLocalPush) {
                            curSnapshot.themePreference
                        } else {
                            remoteTheme
                        }

                        val needsCloudPushBack = (!initialVaultMerged && (
                            mergedLikes.size > remoteLikes.size ||
                                mergedFavs.size > remoteFavs.size ||
                                mergedWatchLater.size > remoteWatchLater.size ||
                                mergedFollows.size > remoteFollows.size ||
                                mergedSearchHist.size > remote.searchHist.size ||
                                mergedApiKeys.size > remoteKeyPool.size ||
                                resolvedTheme.name != remote.themePreference
                            )) || (!hasPendingLocalPush && mergedApiKeys.size > remoteKeyPool.size)
                        initialVaultMerged = true

                        if (!hasPendingLocalPush) {
                            api.preferHevc = remote.preferHevc
                            api.autoLineFailover = remote.autoLine
                            val syncedBaseUrl = remote.baseLineUrl.trim().trimEnd('/')
                            val isKnownOrCustomAllowed = !remote.autoLine ||
                                AuraApiClient.FIXED_LINES.any { it.url == syncedBaseUrl }
                            val allowSyncedBase = isKnownOrCustomAllowed && (
                                syncedBaseUrl.startsWith("https://", ignoreCase = true) ||
                                    (!api.strictSecurity && syncedBaseUrl.startsWith("http://", ignoreCase = true))
                                )
                            if (allowSyncedBase && api.currentBase != syncedBaseUrl) {
                                api.baseLineUrl = syncedBaseUrl
                            }
                        }
                        _uiState.update { cur ->
                            val existingBio = cur.userProfile?.desc?.trim().orEmpty()
                            val cleanBio = if (existingBio.isNotBlank() &&
                                !existingBio.equals(cur.accountEmail.orEmpty().trim(), ignoreCase = true) &&
                                !existingBio.equals(remote.email.trim(), ignoreCase = true)
                            ) {
                                existingBio
                            } else {
                                ""
                            }
                            val updatedProfile = cur.userProfile?.copy(
                                nickname = remote.displayName.ifBlank { cur.userProfile.nickname },
                                desc = cleanBio
                            )
                            if (hasPendingLocalPush) {
                                cur.copy(
                                    likes = mergedLikes,
                                    favs = mergedFavs,
                                    watchLater = mergedWatchLater,
                                    follows = mergedFollows,
                                    searchHist = mergedSearchHist,
                                    themePreference = resolvedTheme,
                                    userProfile = updatedProfile,
                                    userGeminiApiKey = mergedPrimaryApiKey,
                                    userGeminiApiKeys = mergedApiKeys,
                                    apiKeyPromptDismissed = mergedApiKeyPromptDismissed,
                                    cloudSynced = true,
                                    lastCloudSyncAtMs = System.currentTimeMillis(),
                                    cloudSyncError = null
                                )
                            } else {
                                cur.copy(
                                    likes = mergedLikes,
                                    favs = mergedFavs,
                                    watchLater = mergedWatchLater,
                                    follows = mergedFollows,
                                    searchHist = mergedSearchHist,
                                    themePreference = resolvedTheme,
                                    accentColor = runCatching { AccentColor.valueOf(remote.accentColor) }
                                        .getOrDefault(cur.accentColor),
                                    downloadQuality = runCatching { DownloadQuality.valueOf(remote.downloadQuality) }
                                        .getOrDefault(cur.downloadQuality),
                                    streamQualityMode = runCatching { StreamQualityMode.valueOf(remote.streamQualityMode) }
                                        .getOrDefault(cur.streamQualityMode),
                                    baseLineUrl = api.currentBase,
                                    autoSkipIntroSec = remote.autoSkipIntroSec.toInt().coerceIn(0, 90),
                                    audioSyncOffsetMs = remote.audioSyncOffsetMs.toInt().coerceIn(-500, 500),
                                    muteOnStartup = remote.muteOnStartup,
                                    preferHevc = remote.preferHevc,
                                    autoLine = remote.autoLine,
                                    stopAfterOneEp = remote.stopAfterOneEp,
                                    userProfile = updatedProfile,
                                    userGeminiApiKey = mergedPrimaryApiKey,
                                    userGeminiApiKeys = mergedApiKeys,
                                    apiKeyPromptDismissed = mergedApiKeyPromptDismissed,
                                    cloudSynced = true,
                                    lastCloudSyncAtMs = System.currentTimeMillis(),
                                    cloudSyncError = null
                                )
                            }
                        }
                        saveLocalOnly()
                        if (needsCloudPushBack) {
                            pushVaultToCloud(immediate = true)
                        }
                    }
                }
            } finally {
                handshakeWatchdog.cancel()
            }
        }

        var initialHistoryMerged = false
        cloudHistoryJob = viewModelScope.launch {
            cloud.observeWatchHistory(currentUserId)
                .catch { error ->
                    val firestoreError = generateSequence(error) { it.cause }
                        .filterIsInstance<FirebaseFirestoreException>()
                        .firstOrNull()
                    if (firestoreError == null && error is CancellationException) throw error
                    val root = firestoreError ?: error
                    Log.w(TAG, "Cloud history listener error", root)
                    _uiState.update {
                        it.copy(cloudSyncError = root.localizedMessage ?: "Watch history sync failed")
                    }
                }
                .collect { remoteHistory ->
                    val normalizedRemoteHistory = remoteHistory.map { h ->
                        val normalized = DramaTranslator.formatDramaTitle(h.title).ifBlank { h.title }
                        if (normalized == h.title) h else h.copy(title = normalized)
                    }
                    val localHistory = _uiState.value.history
                    val remoteIds = normalizedRemoteHistory.map { it.id }.toSet()
                    val localOnlyEntries = if (!initialHistoryMerged) {
                        localHistory.filter { it.id !in remoteIds }
                    } else {
                        emptyList()
                    }
                    initialHistoryMerged = true
                    val mergedHistory = (normalizedRemoteHistory + localOnlyEntries)
                        .distinctBy { it.id }
                        .sortedByDescending { it.at }
                        .take(40)
                    _uiState.update { cur ->
                        cur.copy(
                            history = mergedHistory,
                            cloudSynced = true,
                            lastCloudSyncAtMs = System.currentTimeMillis(),
                            cloudSyncError = null
                        )
                    }
                    saveLocalOnly()
                    if (localOnlyEntries.isNotEmpty()) {
                        viewModelScope.launch {
                            cloud.syncWatchHistoryBatch(currentUserId, localOnlyEntries)
                        }
                    }
                }
        }
    }

    fun stopCloudSync() {
        cloudVaultJob?.cancel()
        cloudVaultJob = null
        cloudHistoryJob?.cancel()
        cloudHistoryJob = null
        cloudSyncPushJob?.cancel()
        cloudSyncPushJob = null
    }

    override fun onCleared() {
        super.onCleared()
        localSaveJob?.cancel()
        localSaveJob = null
        runCatching { repository.saveVaultState(buildPersistedState()) }
        runCatching { repository.syncDownloadNotification(emptyMap()) }
        runCatching { WifiTurboController.release() }
        stopCloudSync()
        val jobsToCancel = synchronized(downloadSchedulerLock) {
            downloadJobs.values.toList().also { downloadJobs.clear() }
        }
        jobsToCancel.forEach { it.cancel() }
        batchDubJob?.cancel()
        dubJobs.values.forEach { it.cancel() }
        dubJobs.clear()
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
        networkObserverJob?.cancel()
    }

    private fun buildPersistedState(): PersistedVaultState {
        val s = _uiState.value
        val activePoolKeys = s.userGeminiApiKeys
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .distinct()
            .take(AuraGeminiKeyManager.MAX_KEY_POOL_SIZE)
        val primaryApiKey = activePoolKeys.firstOrNull().orEmpty()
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
            audioSyncOffsetMs = s.audioSyncOffsetMs,
            useEnglishDubAudio = s.useEnglishDubAudio,
            autoDubOfflineVideos = s.autoDubOfflineVideos,
            dubBackgroundMixLevel = s.dubBackgroundMixLevel.name,
            dubVoiceStyle = s.dubVoiceStyle.name,
            userProfile = s.userProfile,
            customBaseLineUrl = s.baseLineUrl,
            pendingDownloads = pendingList,
            videoScaleMode = s.videoScaleMode.name,
            userGeminiApiKey = primaryApiKey,
            userGeminiApiKeys = activePoolKeys,
            apiKeyPromptDismissed = s.apiKeyPromptDismissed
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
        lastLocalVaultMutationAtMs = System.currentTimeMillis()
        saveLocalOnly()
        pushVaultToCloud(immediate = false)
    }

    private fun pushVaultToCloud(immediate: Boolean) {
        val cloud = cloudRepository ?: return
        if (currentUserId.isBlank()) return
        cloudSyncPushJob?.cancel()
        cloudSyncPushJob = viewModelScope.launch(Dispatchers.IO) {
            if (!immediate) delay(350)
            inFlightCloudVaultPushes.incrementAndGet()
            try {
                val s = _uiState.value
                val result = cloud.saveUserVault(
                    userId = currentUserId,
                    displayName = s.userProfile?.nickname ?: accountDisplayName,
                    email = s.accountEmail ?: accountEmail,
                    state = buildPersistedState()
                )
                result.onSuccess {
                    _uiState.update {
                        it.copy(
                            cloudSynced = true,
                            lastCloudSyncAtMs = System.currentTimeMillis(),
                            cloudSyncError = null
                        )
                    }
                }.onFailure { err ->
                    _uiState.update {
                        it.copy(cloudSyncError = err.localizedMessage ?: "Cloud save failed")
                    }
                }
            } finally {
                inFlightCloudVaultPushes.decrementAndGet()
            }
        }
    }

    fun forceCloudSyncNow() {
        val cloud = cloudRepository
        if (cloud == null || currentUserId.isBlank() || _uiState.value.authMode != AuthMode.GOOGLE) {
            showToast("Connect Google Sign-In to enable Firebase Cloud Sync")
            return
        }
        if (_uiState.value.isSyncingCloud) return
        _uiState.update { it.copy(isSyncingCloud = true, cloudSyncError = null) }
        viewModelScope.launch(Dispatchers.IO) {
            inFlightCloudVaultPushes.incrementAndGet()
            try {
                val s = _uiState.value
                val vaultRes = cloud.saveUserVault(
                    userId = currentUserId,
                    displayName = s.userProfile?.nickname ?: accountDisplayName,
                    email = s.accountEmail ?: accountEmail,
                    state = buildPersistedState()
                )
                val histRes = cloud.syncWatchHistoryBatch(currentUserId, s.history)
                val err = vaultRes.exceptionOrNull() ?: histRes.exceptionOrNull()
                if (err == null) {
                    _uiState.update {
                        it.copy(
                            isSyncingCloud = false,
                            cloudSynced = true,
                            lastCloudSyncAtMs = System.currentTimeMillis(),
                            cloudSyncError = null
                        )
                    }
                    showToast("Synced library, watch history & settings to Firebase Cloud")
                } else {
                    _uiState.update {
                        it.copy(
                            isSyncingCloud = false,
                            cloudSyncError = err.localizedMessage ?: "Cloud sync failed"
                        )
                    }
                    showToast("Cloud sync error: ${err.localizedMessage ?: "Check connection"}")
                }
            } finally {
                inFlightCloudVaultPushes.decrementAndGet()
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
                            totalEpisodes = maxOf(card.totalEpisodes, existing.totalEpisodes)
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
                val pinned = HashSet<Int>(state.favs.size + state.watchLater.size + state.history.size + state.offlineEpisodes.size + 32)
                pinned.addAll(state.favs)
                pinned.addAll(state.watchLater)
                state.history.forEach { pinned.add(it.id) }
                state.offlineEpisodes.forEach { pinned.add(it.videoId) }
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
            }
            is SubScreen.TopicDetail -> loadTopicVideos(screen.topic.slug)
            is SubScreen.TagDetail -> loadTagVideos(screen.tag.slug)
            is SubScreen.Rankings -> setRankingType(screen.initialType)
            is SubScreen.CreatorProfile -> loadCreatorContent(screen.author)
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
        val hasPersonalHistory = snap.favs.isNotEmpty() || snap.likes.isNotEmpty() || snap.history.isNotEmpty()
        val ranked = if (filter == HomeFeedFilter.RECOMMEND && hasPersonalHistory) {
            LocalTasteRanker.rankForYou(
                catalog = unique,
                favIds = snap.favs,
                likeIds = snap.likes,
                history = snap.history,
                knownVideos = snap.knownVideos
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
                var rawItems = fetchHomePageItems(filter, page = 1, forceRefresh = userInitiatedRefresh)
                if (rawItems.isEmpty() && repository.isNetworkAvailable()) {
                    if (api.lastNetworkError != null) {
                        delay(450)
                    }
                    rawItems = fetchHomePageItems(filter, page = 1, forceRefresh = true)
                }
                if (rawItems.isEmpty() && repository.isNetworkAvailable()) {
                    rawItems = fetchFallbackHomeDiscovery(filter, emptySet())
                }
                if (rawItems.isEmpty()) {
                    val existingFallback = _uiState.value
                    rawItems = (existingFallback.shortDramas + existingFallback.animeDramas + existingFallback.knownVideos.values)
                        .distinctBy { it.id }
                }
                if (_uiState.value.homeFilter != filter) return@launch

                val candidatePool = ArrayList<VideoCard>(maxOf(rawItems.size * 2, 16))
                candidatePool.addAll(rawItems)

                // Opportunistically blend a varied discovery page on boot/pull-to-refresh so Home stays fresh & randomized
                if (randomized && rawItems.isNotEmpty() && repository.isNetworkAvailable()) {
                    val previousError = api.lastNetworkError
                    val pageChoices = (2..6).filter { it != lastRandomDiscoveryPage }
                    val randomPage = pageChoices.randomOrNull(sessionRng) ?: 2
                    lastRandomDiscoveryPage = randomPage
                    coroutineScope {
                        val extraDeferred = async {
                            runCatching {
                                fetchHomePageItems(filter, page = randomPage, forceRefresh = userInitiatedRefresh)
                            }.getOrDefault(emptyList())
                        }
                        val bonusDeferred = async {
                            if (filter == HomeFeedFilter.RECOMMEND && rawItems.size >= 10) {
                                val altCate = if (sessionRng.nextBoolean()) "ai-duanju" else "ai-manju"
                                val altPage = sessionRng.nextInt(1, 4)
                                runCatching {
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
            val batch = runCatching { probe() }.getOrDefault(emptyList())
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
                        knownVideos = snap.knownVideos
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
        channelLoadJob = viewModelScope.launch {
            val switchingSort = _uiState.value.channelSortByCate[cate] != sort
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
                        state.knownVideos + (videoId to existing.copy(title = nextTitle, cover = nextCover))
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
            recordWatchProgress(video, clamped, 0, knownDur, syncToCloud = !isTargetOffline)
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
        val now = System.currentTimeMillis()
        val progressKey = "${video.id}:$epNum"
        val keyChanged = progressKey != lastProgressSyncKey
        val nearEnd = positionSec >= durationSec - 3
        if (keyChanged || now - lastProgressSyncMs >= 15_000L || (nearEnd && now - lastProgressSyncMs >= 3_500L)) {
            lastProgressSyncMs = now
            lastProgressSyncKey = progressKey
            recordWatchProgress(video, epNum, positionSec, durationSec, syncToCloud = !isOfflinePlayback)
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

        // Pre-buffer next episode's English AI dub track in the background once current episode reaches >=58%
        if (state.nextEpisodePreload &&
            state.useEnglishDubAudio &&
            state.autoDubOfflineVideos &&
            nextEp <= maxEp &&
            (remainingSec <= 24 || ratio >= 0.58f)
        ) {
            prebufferNextEpisodeDubIfEligible(video.id, nextEp)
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

    internal fun prebufferNextEpisodeDubIfEligible(videoId: Int, nextEp: Int): Boolean {
        if (videoId <= 0 || nextEp <= 0) return false
        val state = _uiState.value
        if (!state.nextEpisodePreload || !state.useEnglishDubAudio) return false
        if (!EpisodePrebufferManager.allowBackgroundNextEpDub(repository.appContext)) return false
        val nextKey = "$videoId:$nextEp"
        if (state.dubbingKeys.isNotEmpty() || state.dubbedAudioPathsByKey.containsKey(nextKey)) return false
        val mediaRoot = repository.offlineMediaDir()
        if (OfflineVoiceDubber.findSavedDubPath(mediaRoot, videoId, nextEp) != null) return false
        dubOfflineEpisodeToEnglishVoice(
            videoId = videoId,
            epNum = nextEp,
            forceRegenerate = false,
            silent = true
        )
        return true
    }

    fun requestStorySoFarRecap(video: VideoCard, currentEp: Int, forceRefresh: Boolean = false) {
        val vId = video.id
        if (vId <= 0) return
        val currentState = _uiState.value
        if (currentState.isGeneratingRecapByVideo.contains(vId)) return
        val cachedRecap = currentState.storyRecapByVideo[vId]
        val cachedForEp = currentState.storyRecapEpisodeByVideo[vId]
        if (!forceRefresh && !cachedRecap.isNullOrBlank() && cachedForEp == currentEp) return

        _uiState.update { st ->
            st.copy(isGeneratingRecapByVideo = st.isGeneratingRecapByVideo + vId)
        }
        viewModelScope.launch(Dispatchers.IO) {
            try {
                val stateSnap = _uiState.value
                val detail = stateSnap.detailCache[vId]
                val totalEps = maxOf(
                    detail?.episodeCount ?: 0,
                    detail?.totalEpisodes ?: 0,
                    video.episodeCount,
                    video.totalEpisodes,
                    currentEp,
                    1
                )
                val watchedEps = stateSnap.history
                    .filter { it.id == vId && it.t > 0 }
                    .map { it.ep }
                    .distinct()
                    .sorted()
                val mediaRoot = repository.offlineMediaDir()
                val priorEp = (currentEp - 1).coerceAtLeast(1)
                val savedCues = OfflineVoiceDubber.loadSavedSubtitleCues(mediaRoot, vId, priorEp)
                    .ifEmpty { OfflineVoiceDubber.loadSavedSubtitleCues(mediaRoot, vId, currentEp) }
                val dialogueSample = savedCues
                    .take(6)
                    .joinToString(" ") { it.text }
                    .take(240)
                val recap = HybridDramaTranslator.generateStorySoFarRecap(
                    videoId = vId,
                    title = detail?.title?.takeIf { it.isNotBlank() } ?: video.title,
                    description = detail?.description?.takeIf { it.isNotBlank() } ?: video.description,
                    tags = (detail?.tags.orEmpty() + video.tags).distinct(),
                    currentEp = currentEp,
                    totalEpisodes = totalEps,
                    watchedEpisodes = watchedEps,
                    dialogueSample = dialogueSample
                )
                _uiState.update { st ->
                    st.copy(
                        storyRecapByVideo = st.storyRecapByVideo + (vId to recap),
                        storyRecapEpisodeByVideo = st.storyRecapEpisodeByVideo + (vId to currentEp),
                        isGeneratingRecapByVideo = st.isGeneratingRecapByVideo - vId
                    )
                }
            } catch (_: Throwable) {
                _uiState.update { st ->
                    st.copy(isGeneratingRecapByVideo = st.isGeneratingRecapByVideo - vId)
                }
            }
        }
    }

    fun cacheNextEpisodesOfflineWithDub(video: VideoCard, fromEp: Int, count: Int = 3) {
        val state = _uiState.value
        val detail = state.detailCache[video.id]
        val total = maxOf(
            detail?.episodeCount ?: 0,
            detail?.totalEpisodes ?: 0,
            video.episodeCount,
            video.totalEpisodes,
            fromEp,
            1
        )
        val windowEndEp = minOf(total, fromEp + count.coerceIn(1, 10) - 1)
        val windowEpisodes = (fromEp..windowEndEp).toList()
        val candidates = windowEpisodes.filter { ep ->
            val existing = state.offlineEpisodes.firstOrNull { it.videoId == video.id && it.epNum == ep }
            val alreadyPlayable = existing != null &&
                (state.verifiedOfflineKeys.contains(video.id to ep) ||
                    AuraRepository.isOfflineMediaPlayable(existing.videoUrl))
            !alreadyPlayable
        }
        if (!state.autoDubOfflineVideos) {
            _uiState.update { it.copy(autoDubOfflineVideos = true) }
            saveLocalOnly()
        }
        // Also queue English AI dubs for any episode in the window that is already downloaded offline
        val alreadyDownloadedMissingDubEps = windowEpisodes.filter { ep ->
            !candidates.contains(ep) && run {
                val key = "${video.id}:$ep"
                !state.dubbedAudioPathsByKey.containsKey(key) && !state.dubbingKeys.contains(key)
            }
        }
        if (candidates.isEmpty()) {
            if (alreadyDownloadedMissingDubEps.isNotEmpty()) {
                alreadyDownloadedMissingDubEps.forEachIndexed { idx, ep ->
                    dubOfflineEpisodeToEnglishVoice(
                        videoId = video.id,
                        epNum = ep,
                        forceRegenerate = false,
                        silent = idx > 0
                    )
                }
            } else {
                showToast("Upcoming episodes and English AI dubs are already cached offline")
            }
            return
        }
        alreadyDownloadedMissingDubEps.forEach { ep ->
            dubOfflineEpisodeToEnglishVoice(
                videoId = video.id,
                epNum = ep,
                forceRegenerate = false,
                silent = true
            )
        }
        batchDownloadEpisodes(video = video, episodes = candidates)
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
        durationSec: Int,
        syncToCloud: Boolean = true
    ) {
        val entry = WatchProgress(
            id = video.id,
            ep = epNum.coerceAtLeast(1),
            t = positionSec.coerceAtLeast(0),
            dur = durationSec.coerceAtLeast(1),
            at = System.currentTimeMillis(),
            title = video.title,
            cover = video.cover,
            tags = video.tags,
            episodeCount = video.episodeCount.coerceAtLeast(1),
            isFinished = video.isFinished
        )
        _uiState.update { state ->
            val updated = listOf(entry) + state.history.filterNot { it.id == video.id }
            state.copy(history = updated.take(40))
        }
        saveLocalOnly()
        val cloud = cloudRepository
        if (syncToCloud && cloud != null && currentUserId.isNotBlank() && repository.isNetworkAvailable()) {
            viewModelScope.launch {
                cloud.upsertWatchHistory(currentUserId, entry)
            }
        }
    }

    fun clearWatchHistory() {
        _uiState.update { it.copy(history = emptyList()) }
        saveLocalOnly()
        val cloud = cloudRepository
        if (cloud != null && currentUserId.isNotBlank()) {
            viewModelScope.launch {
                cloud.clearWatchHistory(currentUserId)
            }
        }
        showToast("Watch history cleared")
    }

    fun removeWatchHistoryItem(videoId: Int) {
        val existed = _uiState.value.history.any { it.id == videoId }
        if (!existed) return
        _uiState.update { state ->
            state.copy(history = state.history.filterNot { it.id == videoId })
        }
        saveLocalOnly()
        val cloud = cloudRepository
        if (cloud != null && currentUserId.isNotBlank()) {
            viewModelScope.launch {
                cloud.deleteWatchHistoryItem(currentUserId, videoId)
            }
        }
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
            dubJobs.remove(k)?.cancel()
        }
        _uiState.update { state ->
            state.copy(
                offlineEpisodes = state.offlineEpisodes.filterNot {
                    keys.contains(it.videoId to it.epNum)
                },
                verifiedOfflineKeys = state.verifiedOfflineKeys - keys,
                dubbedAudioPathsByKey = state.dubbedAudioPathsByKey - removedStrKeys,
                dubVersionByKey = state.dubVersionByKey - removedStrKeys,
                dubbingKeys = state.dubbingKeys - removedStrKeys,
                dubbingStatusByKey = state.dubbingStatusByKey - removedStrKeys,
                dubbingErrorByKey = state.dubbingErrorByKey - removedStrKeys
            )
        }
        val baseDir = repository.offlineMediaDir()
        viewModelScope.launch(Dispatchers.IO) {
            keys.forEach { (videoId, epNum) ->
                if (!isEpisodeActiveOrSaved(videoId, epNum)) {
                    runCatching { File(baseDir, "${videoId}_ep${epNum}").deleteRecursively() }
                }
            }
        }
        saveLocalOnly()
        showToast("Deleted ${keys.size} offline episodes")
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
                val remoteVideosDeferred = async { runCatching { api.searchVideos(cleanName) }.getOrDefault(emptyList()) }
                val remotePostsDeferred = async { runCatching { api.searchPosts(cleanName) }.getOrDefault(emptyList()) }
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

    // English AI Voice Dubbing & Playback Audio Settings
    fun setUseEnglishDubAudio(enabled: Boolean) {
        _uiState.update { it.copy(useEnglishDubAudio = enabled) }
        saveLocalOnly()
        showToast(
            if (enabled) "English Voice Dub active (${_uiState.value.dubBackgroundMixLevel.label} background mix)"
            else "Switched to original audio"
        )
    }

    fun setDubBackgroundMixLevel(level: DubBackgroundMixLevel) {
        _uiState.update { it.copy(dubBackgroundMixLevel = level) }
        saveLocalOnly()
        showToast("Background audio mix set to ${level.label}")
    }

    fun setDubVoiceStyle(style: DubVoiceStyle) {
        EdgeNeuralTtsClient.activeVoiceStyle = style
        _uiState.update { it.copy(dubVoiceStyle = style) }
        saveLocalOnly()
        showToast("Voice cast style set to ${style.label}")
    }

    fun previewDubVoiceStyle(style: DubVoiceStyle) {
        val appCtx = repository.appContext ?: return
        if (_uiState.value.isPreviewingVoiceStyle) return
        viewModelScope.launch(Dispatchers.IO) {
            _uiState.update { it.copy(isPreviewingVoiceStyle = true) }
            try {
                val mp3 = EdgeNeuralTtsClient.synthesizePreviewMp3(
                    style = style,
                    speaker = "F1",
                    cacheDir = File(appCtx.cacheDir, "voice_previews")
                )
                if (mp3 != null && mp3.exists()) {
                    val mediaPlayer = android.media.MediaPlayer()
                    runCatching {
                        mediaPlayer.setDataSource(mp3.absolutePath)
                        mediaPlayer.prepare()
                        mediaPlayer.start()
                        val waitMs = mediaPlayer.duration.toLong().coerceIn(1_200L, 6_000L)
                        delay(waitMs + 150L)
                    }
                    runCatching { mediaPlayer.release() }
                } else {
                    showToast("Preview unavailable right now (check internet connection)")
                }
            } finally {
                _uiState.update { it.copy(isPreviewingVoiceStyle = false) }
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

    fun setAutoDubOfflineVideos(enabled: Boolean) {
        _uiState.update { it.copy(autoDubOfflineVideos = enabled) }
        saveLocalOnly()
        showToast(
            if (enabled) "Auto-Dub to English Voice enabled for new downloads"
            else "Auto-Dub set to manual on-demand"
        )
    }

    // Google AI Studio Multi-API-Key Pool & Health Checker Actions
    fun openApiKeySetupModal() {
        _uiState.update { it.copy(showApiKeySetupModal = true) }
    }

    fun closeApiKeySetupModal(markDismissed: Boolean = true) {
        _uiState.update { st ->
            st.copy(
                showApiKeySetupModal = false,
                apiKeyPromptDismissed = if (markDismissed) true else st.apiKeyPromptDismissed
            )
        }
        if (markDismissed) {
            persistVault()
        }
    }

    fun addAndVerifyGeminiKeys(rawInput: String) {
        val parsed = AuraGeminiKeyManager.parseBulkKeys(rawInput)
        if (parsed.isEmpty()) {
            showToast("Paste one or more Google AI Studio API keys (AIza or AQ.)")
            return
        }
        viewModelScope.launch(Dispatchers.IO) {
            val updatedKeys = AuraGeminiKeyManager.addAndVerifyKeys(rawInput)
            val primaryKey = updatedKeys.firstOrNull().orEmpty()
            val poolSnapshot = AuraGeminiKeyManager.poolState.value
            val activeCount = poolSnapshot.activeGreenCount
            _uiState.update { st ->
                st.copy(
                    userGeminiApiKey = primaryKey,
                    userGeminiApiKeys = updatedKeys,
                    apiKeyPromptDismissed = st.apiKeyPromptDismissed || activeCount > 0,
                    dubbingErrorByKey = if (activeCount > 0) emptyMap() else st.dubbingErrorByKey
                )
            }
            persistVault()
            if (activeCount > 0) {
                HybridDramaTranslator.clearCooldown()
                showToast("Verified $activeCount active Google AI Studio key(s) — auto-rotation enabled")
            } else {
                showToast("Key check completed — verify key status badge in pool")
            }
        }
    }

    fun verifySingleGeminiKey(rawKey: String) {
        viewModelScope.launch(Dispatchers.IO) {
            val slot = AuraGeminiKeyManager.verifySingleKey(rawKey)
            if (slot.status == GeminiKeyStatus.ACTIVE_GREEN) {
                HybridDramaTranslator.clearCooldown()
                _uiState.update { st ->
                    if (st.dubbingErrorByKey.isNotEmpty()) st.copy(dubbingErrorByKey = emptyMap()) else st
                }
            }
            val msg = when (slot.status) {
                GeminiKeyStatus.ACTIVE_GREEN -> "Key ${slot.maskedKey} is ACTIVE (${slot.latencyMs}ms)"
                GeminiKeyStatus.COOLDOWN_AMBER -> "Key ${slot.maskedKey} is valid (rate-limit cooldown)"
                else -> "Key ${slot.maskedKey} is inactive or invalid"
            }
            showToast(msg)
        }
    }

    fun verifyAllGeminiKeys() {
        if (AuraGeminiKeyManager.getRawKeys().isEmpty()) {
            showToast("No API keys in pool yet — add a key from Google AI Studio")
            return
        }
        viewModelScope.launch(Dispatchers.IO) {
            val state = AuraGeminiKeyManager.verifyAllKeys()
            if (state.activeGreenCount > 0) {
                HybridDramaTranslator.clearCooldown()
                _uiState.update { st ->
                    if (st.dubbingErrorByKey.isNotEmpty()) st.copy(dubbingErrorByKey = emptyMap()) else st
                }
            }
            showToast("Health check complete: ${state.activeGreenCount}/${state.slots.size} key(s) active")
        }
    }

    fun removeGeminiKey(rawKey: String) {
        val updatedKeys = AuraGeminiKeyManager.removeKey(rawKey)
        val primaryKey = updatedKeys.firstOrNull().orEmpty()
        repository.setGlobalGeminiKeys(updatedKeys)
        _uiState.update { st ->
            st.copy(
                userGeminiApiKey = primaryKey,
                userGeminiApiKeys = updatedKeys
            )
        }
        persistVault()
        showToast("Removed API key from rotation pool (${updatedKeys.size} remaining)")
    }

    fun clearAllGeminiKeys() {
        AuraGeminiKeyManager.clearAllKeys()
        repository.setGlobalGeminiKeys(emptyList())
        _uiState.update { st ->
            st.copy(
                userGeminiApiKey = "",
                userGeminiApiKeys = emptyList()
            )
        }
        persistVault()
        showToast("Cleared all Google AI Studio API keys from pool")
    }

    fun saveAndVerifyGroqKey(rawKey: String) {
        val added = com.aurastream.app.data.GroqWhisperTranslator.addKeys(repository.appContext, rawKey)
        if (added <= 0) {
            showToast("Enter one or more valid Groq API keys from console.groq.com")
            return
        }
        viewModelScope.launch(Dispatchers.IO) {
            val verified = com.aurastream.app.data.GroqWhisperTranslator.verifyAllKeys(repository.appContext)
            showToast(
                if (verified > 0) "$verified Groq Whisper key(s) verified and ready"
                else "Groq key(s) saved (check status in panel)"
            )
        }
    }

    fun verifyAllGroqKeys() {
        viewModelScope.launch(Dispatchers.IO) {
            val verified = com.aurastream.app.data.GroqWhisperTranslator.verifyAllKeys(repository.appContext)
            showToast(
                if (verified > 0) "$verified Groq key(s) active"
                else "No active Groq keys found"
            )
        }
    }

    fun removeGroqKey(rawKey: String) {
        com.aurastream.app.data.GroqWhisperTranslator.removeKey(repository.appContext, rawKey)
        showToast("Removed Groq Whisper key")
    }

    fun clearGroqKey() {
        com.aurastream.app.data.GroqWhisperTranslator.clearKey(repository.appContext)
        showToast("Cleared all Groq Whisper API keys")
    }

    fun dubOfflineEpisodeToEnglishVoice(
        videoId: Int,
        epNum: Int,
        forceRegenerate: Boolean = false,
        silent: Boolean = false
    ) {
        val key = "$videoId:$epNum"
        if (_uiState.value.dubbingKeys.contains(key)) {
            if (!silent) showToast("English voice dub is already generating for Episode $epNum")
            return
        }

        val offlineEp = _uiState.value.offlineEpisodes.firstOrNull { it.videoId == videoId && it.epNum == epNum }
        val mediaRoot = repository.offlineMediaDir()
        val epDir = OfflineVoiceDubber.resolveEpisodeDir(mediaRoot, videoId, epNum)
        val localPath: String? = offlineEp?.videoUrl?.takeIf { it.isNotBlank() }
            ?: listOf(File(epDir, "index.m3u8"), File(epDir, "episode.mp4"), File(epDir, "video.mp4"))
                .firstOrNull { it.exists() && it.length() > 0L }?.absolutePath
        val localSourceFile = localPath?.let { path ->
            AuraRepository.resolveLocalFile(path)
                ?: File(path.removePrefix("file://")).takeIf { it.exists() && it.isFile }
        }
        val startedFromOfflineDownload = !localPath.isNullOrBlank()
        val cachedPlayInfo = _uiState.value.playInfoCache[key]
        val cachedStreamUrl = cachedPlayInfo?.let { info ->
            if (_uiState.value.preferHevc && info.videoUrlHevc.isNotBlank()) info.videoUrlHevc
            else info.videoUrl.ifBlank { info.fallbackVideoUrl }
        }.orEmpty()

        val hasTestOverrides = OfflineVoiceDubber.testScriptTranscriberOverride != null ||
            OfflineVoiceDubber.testVoiceSynthesizerOverride != null ||
            com.aurastream.app.data.VideoSubtitleOcrExtractor.testOcrExtractorOverride != null ||
            com.aurastream.app.data.GroqWhisperTranslator.testTranslatorOverride != null ||
            com.aurastream.app.data.EdgeNeuralTtsClient.testSynthesizerOverride != null
        val hasSavedOrLocalSubtitles = !cachedPlayInfo?.subtitles.isNullOrEmpty() ||
            OfflineVoiceDubber.loadSavedSubtitleCues(mediaRoot, videoId, epNum).isNotEmpty() ||
            com.aurastream.app.data.DubAudioTimelineProcessor.hasLocalSubtitleTrackOrSidecar(localSourceFile, epDir)
        val hasVideoForBurnedInCcOcr = (localSourceFile != null && localSourceFile.exists()) ||
            cachedStreamUrl.startsWith("http", ignoreCase = true)
        val hasGroqKey = com.aurastream.app.data.GroqWhisperTranslator.hasUsableKey(repository.appContext)
        if (!hasTestOverrides &&
            !AuraGeminiKeyManager.canCallFirebaseAiNow(repository.appContext) &&
            !AuraGeminiKeyManager.hasActiveOrUsableKey() &&
            !hasGroqKey &&
            !hasSavedOrLocalSubtitles &&
            !hasVideoForBurnedInCcOcr
        ) {
            if (!silent) {
                _uiState.update { it.copy(showApiKeySetupModal = true) }
                showToast("Add a free Google AI Studio or Groq Whisper key to dub Episode $epNum")
            }
            return
        }

        dubJobs.remove(key)?.cancel()
        val job = viewModelScope.launch(Dispatchers.IO) {
            _uiState.update { st ->
                st.copy(
                    dubbingKeys = st.dubbingKeys + key,
                    dubbingStatusByKey = st.dubbingStatusByKey + (key to "Queued for English voice..."),
                    dubbingErrorByKey = st.dubbingErrorByKey - key
                )
            }
            syncBackgroundServiceNotification()
            if (!silent) {
                showToast("Dubbing Episode $epNum to English voice...")
            }
            try {
                dubPipelineMutex.withLock {
                    if (startedFromOfflineDownload) {
                        val stillPresent = _uiState.value.offlineEpisodes.any { it.videoId == videoId && it.epNum == epNum } ||
                            File(localPath.orEmpty().removePrefix("file://")).exists()
                        if (!stillPresent) return@withLock
                    }

                    val mediaRoot = repository.offlineMediaDir()
                    var activePlayInfo = _uiState.value.playInfoCache[key]
                    if (!startedFromOfflineDownload) {
                        val existingUrl = activePlayInfo?.let { info ->
                            if (_uiState.value.preferHevc && info.videoUrlHevc.isNotBlank()) info.videoUrlHevc
                            else info.videoUrl.ifBlank { info.fallbackVideoUrl }
                        }.orEmpty()
                        if (activePlayInfo == null || existingUrl.isBlank()) {
                            val fetched = runCatching {
                                api.fetchPlayInfo(videoId, epNum, forceRefresh = existingUrl.isBlank())
                            }.getOrNull()
                            if (fetched != null) {
                                activePlayInfo = fetched
                                _uiState.update { st -> st.copy(playInfoCache = st.playInfoCache + (key to fetched)) }
                            }
                        }
                    }
                    var streamUrl = activePlayInfo?.let { info ->
                        if (_uiState.value.preferHevc && info.videoUrlHevc.isNotBlank()) info.videoUrlHevc
                        else info.videoUrl.ifBlank { info.fallbackVideoUrl }
                    }.orEmpty()
                    var streamHeaders = activePlayInfo?.headers.orEmpty()
                    var subtitleCues = activePlayInfo?.subtitles.orEmpty()
                        .ifEmpty { OfflineVoiceDubber.loadSavedSubtitleCues(mediaRoot, videoId, epNum) }
                    val episodeTitle = _uiState.value.knownVideos[videoId]?.title
                        ?: offlineEp?.title
                        ?: activePlayInfo?.title.orEmpty()

                    _uiState.update { st ->
                        st.copy(
                            dubbingStatusByKey = st.dubbingStatusByKey + (
                                key to if (startedFromOfflineDownload) "Extracting audio track..." else "Preparing live stream audio..."
                            )
                        )
                    }
                    var res = OfflineVoiceDubber.dubDownloadedEpisode(
                        context = repository.appContext,
                        mediaDir = mediaRoot,
                        videoId = videoId,
                        epNum = epNum,
                        localPath = localPath.orEmpty(),
                        forceRegenerate = forceRegenerate,
                        streamUrl = streamUrl,
                        streamHeaders = streamHeaders,
                        subtitleCues = subtitleCues,
                        episodeTitle = episodeTitle,
                        onProgress = { statusText ->
                            _uiState.update { st ->
                                st.copy(dubbingStatusByKey = st.dubbingStatusByKey + (key to statusText))
                            }
                            syncBackgroundServiceNotification()
                        }
                    )
                    val hasTestOverrides = OfflineVoiceDubber.testScriptTranscriberOverride != null ||
                        OfflineVoiceDubber.testVoiceSynthesizerOverride != null
                    if (res.isFailure && !hasTestOverrides && !OfflineVoiceDubber.wasCancelledFailure(res.exceptionOrNull())) {
                        if (!startedFromOfflineDownload || (subtitleCues.isEmpty() && repository.isNetworkAvailable())) {
                            val refreshed = runCatching {
                                api.fetchPlayInfo(videoId, epNum, forceRefresh = !startedFromOfflineDownload)
                            }.getOrNull()
                            if (refreshed != null) {
                                _uiState.update { st -> st.copy(playInfoCache = st.playInfoCache + (key to refreshed)) }
                                if (startedFromOfflineDownload && refreshed.subtitles.isNotEmpty()) {
                                    OfflineVoiceDubber.saveSubtitleCues(mediaRoot, videoId, epNum, refreshed.subtitles)
                                }
                                val refreshedUrl = if (_uiState.value.preferHevc && refreshed.videoUrlHevc.isNotBlank()) {
                                    refreshed.videoUrlHevc
                                } else {
                                    refreshed.videoUrl.ifBlank { refreshed.fallbackVideoUrl }
                                }
                                val shouldRetry = if (startedFromOfflineDownload) {
                                    refreshed.subtitles.isNotEmpty()
                                } else {
                                    refreshedUrl != streamUrl || refreshed.subtitles.size > subtitleCues.size
                                }
                                if (shouldRetry) {
                                    if (!startedFromOfflineDownload) {
                                        streamUrl = refreshedUrl
                                        streamHeaders = refreshed.headers
                                    }
                                    subtitleCues = refreshed.subtitles
                                    res = OfflineVoiceDubber.dubDownloadedEpisode(
                                        context = repository.appContext,
                                        mediaDir = mediaRoot,
                                        videoId = videoId,
                                        epNum = epNum,
                                        localPath = localPath.orEmpty(),
                                        forceRegenerate = forceRegenerate,
                                        streamUrl = streamUrl,
                                        streamHeaders = streamHeaders,
                                        subtitleCues = subtitleCues,
                                        episodeTitle = episodeTitle,
                                        onProgress = { statusText ->
                                            _uiState.update { st ->
                                                st.copy(dubbingStatusByKey = st.dubbingStatusByKey + (key to statusText))
                                            }
                                        }
                                    )
                                }
                            }
                        }
                    }
                    res.fold(
                        onSuccess = { dub ->
                            if (startedFromOfflineDownload) {
                                val episodeStillExists = _uiState.value.offlineEpisodes.any { it.videoId == videoId && it.epNum == epNum } ||
                                    File(localPath.orEmpty().removePrefix("file://")).exists()
                                if (!episodeStillExists) {
                                    OfflineVoiceDubber.deleteSavedDub(mediaRoot, videoId, epNum)
                                    val epDir = OfflineVoiceDubber.resolveEpisodeDir(mediaRoot, videoId, epNum)
                                    if (epDir.exists() && epDir.listFiles().isNullOrEmpty()) {
                                        runCatching { epDir.delete() }
                                    }
                                    _uiState.update { st ->
                                        st.copy(
                                            dubbedAudioPathsByKey = st.dubbedAudioPathsByKey - key,
                                            dubVersionByKey = st.dubVersionByKey - key,
                                            dubbingKeys = st.dubbingKeys - key,
                                            dubbingStatusByKey = st.dubbingStatusByKey - key,
                                            dubbingErrorByKey = st.dubbingErrorByKey - key
                                        )
                                    }
                                    return@fold
                                }
                            }
                            var switchedAudioPreference = false
                            val dubBadge = OfflineVoiceDubber.formatDubMetaBadge(
                                OfflineVoiceDubber.loadSavedDubMeta(mediaRoot, videoId, epNum)
                            )
                            _uiState.update { st ->
                                val prevVer = st.dubVersionByKey[key] ?: 0L
                                val nextVer = maxOf(dub.wavFile.lastModified(), prevVer + 1L)
                                val enableDubNow = if (!silent) {
                                    if (!st.useEnglishDubAudio) switchedAudioPreference = true
                                    true
                                } else {
                                    st.useEnglishDubAudio
                                }
                                st.copy(
                                    dubbedAudioPathsByKey = st.dubbedAudioPathsByKey + (key to dub.wavFile.absolutePath),
                                    dubMetaSummaryByKey = if (dubBadge.isNotBlank()) st.dubMetaSummaryByKey + (key to dubBadge) else st.dubMetaSummaryByKey,
                                    dubVersionByKey = st.dubVersionByKey + (key to nextVer),
                                    dubbingKeys = st.dubbingKeys - key,
                                    dubbingStatusByKey = st.dubbingStatusByKey + (key to "English voice ready (${dub.lineCount} lines)"),
                                    dubbingErrorByKey = st.dubbingErrorByKey - key,
                                    useEnglishDubAudio = enableDubNow
                                )
                            }
                            if (switchedAudioPreference) {
                                saveLocalOnly()
                            }
                            if (!silent) {
                                val summarySuffix = if (dubBadge.isNotBlank()) " · $dubBadge" else ""
                                showToast("English voice ready for EP $epNum$summarySuffix")
                            }
                        },
                        onFailure = { err ->
                            val msg = err.localizedMessage ?: "Failed to dub English voice"
                            val needsKeyForNoCc = !silent && msg.contains("No burned-in English CC", ignoreCase = true)
                            _uiState.update { st ->
                                st.copy(
                                    dubbingKeys = st.dubbingKeys - key,
                                    dubbingStatusByKey = st.dubbingStatusByKey - key,
                                    dubbingErrorByKey = st.dubbingErrorByKey + (key to msg),
                                    showApiKeySetupModal = if (needsKeyForNoCc) true else st.showApiKeySetupModal
                                )
                            }
                            if (!silent) {
                                showToast(msg)
                            }
                        }
                    )
                }
            } catch (ce: CancellationException) {
                _uiState.update { st ->
                    st.copy(
                        dubbingKeys = st.dubbingKeys - key,
                        dubbingStatusByKey = st.dubbingStatusByKey - key
                    )
                }
                throw ce
            } finally {
                dubJobs.remove(key)
                _uiState.update { st ->
                    if (st.dubbingKeys.contains(key)) st.copy(dubbingKeys = st.dubbingKeys - key) else st
                }
                syncBackgroundServiceNotification()
            }
        }
        dubJobs[key] = job
    }

    fun dubAllDownloadedEpisodes(forceRegenerate: Boolean = false) {
        if (_uiState.value.isBatchDubbing) {
            showToast("English voice dubbing is already running")
            return
        }
        val targets = _uiState.value.offlineEpisodes.filter { ep ->
            val key = "${ep.videoId}:${ep.epNum}"
            !dubJobs.containsKey(key) &&
                (forceRegenerate || _uiState.value.dubbedAudioPathsByKey[key].isNullOrBlank())
        }
        if (targets.isEmpty()) {
            showToast("All downloaded episodes already have English voice dubs")
            return
        }
        val mediaRoot = repository.offlineMediaDir()
        val hasAnyTargetSubtitlesOrLocalVideo = targets.any { ep ->
            val key = "${ep.videoId}:${ep.epNum}"
            val epDir = OfflineVoiceDubber.resolveEpisodeDir(mediaRoot, ep.videoId, ep.epNum)
            val src = AuraRepository.resolveLocalFile(ep.videoUrl)
                ?: File(ep.videoUrl.removePrefix("file://")).takeIf { it.exists() && it.isFile }
            (src != null && src.exists()) ||
                !_uiState.value.playInfoCache[key]?.subtitles.isNullOrEmpty() ||
                OfflineVoiceDubber.loadSavedSubtitleCues(mediaRoot, ep.videoId, ep.epNum).isNotEmpty() ||
                com.aurastream.app.data.DubAudioTimelineProcessor.hasLocalSubtitleTrackOrSidecar(src, epDir)
        }
        val hasTestOverrides = OfflineVoiceDubber.testScriptTranscriberOverride != null ||
            OfflineVoiceDubber.testVoiceSynthesizerOverride != null ||
            com.aurastream.app.data.VideoSubtitleOcrExtractor.testOcrExtractorOverride != null ||
            com.aurastream.app.data.GroqWhisperTranslator.testTranslatorOverride != null ||
            com.aurastream.app.data.EdgeNeuralTtsClient.testSynthesizerOverride != null
        val hasGroqKey = com.aurastream.app.data.GroqWhisperTranslator.hasUsableKey(repository.appContext)
        if (!hasTestOverrides &&
            !AuraGeminiKeyManager.canCallFirebaseAiNow(repository.appContext) &&
            !AuraGeminiKeyManager.hasActiveOrUsableKey() &&
            !hasGroqKey &&
            !hasAnyTargetSubtitlesOrLocalVideo
        ) {
            _uiState.update { it.copy(showApiKeySetupModal = true) }
            showToast("Add a free Google AI Studio or Groq Whisper key to dub episodes")
            return
        }

        batchDubJob?.cancel()
        batchDubJob = viewModelScope.launch(Dispatchers.IO) {
            val total = targets.size
            var succeeded = 0
            var failed = 0
            _uiState.update {
                it.copy(
                    isBatchDubbing = true,
                    batchDubProgress = "Dubbing 0/$total episodes..."
                )
            }
            showToast("Dubbing $total downloaded episode${if (total == 1) "" else "s"} to English voice...")
            try {
                val mediaRoot = repository.offlineMediaDir()
                targets.forEachIndexed { idx, ep ->
                    val key = "${ep.videoId}:${ep.epNum}"
                    val currentNum = idx + 1
                    dubPipelineMutex.withLock {
                        // Skip if deleted or already dubbed while waiting in batch queue
                        val stillPresent = _uiState.value.offlineEpisodes.any { it.videoId == ep.videoId && it.epNum == ep.epNum }
                        if (!stillPresent) return@withLock
                        if (!forceRegenerate && !_uiState.value.dubbedAudioPathsByKey[key].isNullOrBlank()) {
                            succeeded++
                            return@withLock
                        }
                        _uiState.update { st ->
                            st.copy(
                                batchDubProgress = "Dubbing $currentNum/$total (EP ${ep.epNum})...",
                                dubbingKeys = st.dubbingKeys + key,
                                dubbingStatusByKey = st.dubbingStatusByKey + (key to "Extracting audio track..."),
                                dubbingErrorByKey = st.dubbingErrorByKey - key
                            )
                        }
                        val batchSubtitles = _uiState.value.playInfoCache[key]?.subtitles.orEmpty()
                            .ifEmpty { OfflineVoiceDubber.loadSavedSubtitleCues(mediaRoot, ep.videoId, ep.epNum) }
                        val batchEpisodeTitle = _uiState.value.knownVideos[ep.videoId]?.title
                            ?.takeIf { it.isNotBlank() }
                            ?: ep.title
                        val res = OfflineVoiceDubber.dubDownloadedEpisode(
                            context = repository.appContext,
                            mediaDir = mediaRoot,
                            videoId = ep.videoId,
                            epNum = ep.epNum,
                            localPath = ep.videoUrl,
                            forceRegenerate = forceRegenerate,
                            subtitleCues = batchSubtitles,
                            episodeTitle = batchEpisodeTitle,
                            onProgress = { step ->
                                _uiState.update { st ->
                                    st.copy(
                                        batchDubProgress = "$currentNum/$total · EP ${ep.epNum}: $step",
                                        dubbingStatusByKey = st.dubbingStatusByKey + (key to step)
                                    )
                                }
                                syncBackgroundServiceNotification()
                            }
                        )
                        res.fold(
                            onSuccess = { dub ->
                                val stillExistsNow = _uiState.value.offlineEpisodes.any { it.videoId == ep.videoId && it.epNum == ep.epNum }
                                if (!stillExistsNow) {
                                    OfflineVoiceDubber.deleteSavedDub(mediaRoot, ep.videoId, ep.epNum)
                                    val epDir = OfflineVoiceDubber.resolveEpisodeDir(mediaRoot, ep.videoId, ep.epNum)
                                    if (epDir.exists() && epDir.listFiles().isNullOrEmpty()) {
                                        runCatching { epDir.delete() }
                                    }
                                    _uiState.update { st ->
                                        st.copy(
                                            dubbedAudioPathsByKey = st.dubbedAudioPathsByKey - key,
                                            dubVersionByKey = st.dubVersionByKey - key,
                                            dubbingKeys = st.dubbingKeys - key,
                                            dubbingStatusByKey = st.dubbingStatusByKey - key,
                                            dubbingErrorByKey = st.dubbingErrorByKey - key
                                        )
                                    }
                                    return@fold
                                }
                                succeeded++
                                var switchedAudioPreference = false
                                val batchDubBadge = OfflineVoiceDubber.formatDubMetaBadge(
                                    OfflineVoiceDubber.loadSavedDubMeta(mediaRoot, ep.videoId, ep.epNum)
                                )
                                _uiState.update { st ->
                                    val prevVer = st.dubVersionByKey[key] ?: 0L
                                    val nextVer = maxOf(dub.wavFile.lastModified(), prevVer + 1L)
                                    if (!st.useEnglishDubAudio) switchedAudioPreference = true
                                    st.copy(
                                        dubbedAudioPathsByKey = st.dubbedAudioPathsByKey + (key to dub.wavFile.absolutePath),
                                        dubMetaSummaryByKey = if (batchDubBadge.isNotBlank()) st.dubMetaSummaryByKey + (key to batchDubBadge) else st.dubMetaSummaryByKey,
                                        dubVersionByKey = st.dubVersionByKey + (key to nextVer),
                                        dubbingKeys = st.dubbingKeys - key,
                                        dubbingStatusByKey = st.dubbingStatusByKey + (key to "English voice ready (${dub.lineCount} lines)"),
                                        dubbingErrorByKey = st.dubbingErrorByKey - key,
                                        useEnglishDubAudio = true
                                    )
                                }
                                if (switchedAudioPreference) {
                                    saveLocalOnly()
                                }
                            },
                            onFailure = { err ->
                                failed++
                                val msg = err.localizedMessage ?: "Failed to dub English voice"
                                _uiState.update { st ->
                                    st.copy(
                                        dubbingKeys = st.dubbingKeys - key,
                                        dubbingStatusByKey = st.dubbingStatusByKey - key,
                                        dubbingErrorByKey = st.dubbingErrorByKey + (key to msg)
                                    )
                                }
                            }
                        )
                    }
                }
                showToast(
                    when {
                        failed == 0 -> "English voice dub ready for $succeeded episode${if (succeeded == 1) "" else "s"}"
                        succeeded > 0 -> "Dubbed $succeeded/$total episodes ($failed failed — tap Retry)"
                        else -> "English voice dubbing failed. Check connection and retry."
                    }
                )
            } catch (ce: CancellationException) {
                showToast("English voice dubbing stopped")
                throw ce
            } finally {
                _uiState.update { st ->
                    st.copy(
                        isBatchDubbing = false,
                        batchDubProgress = null,
                        dubbingKeys = st.dubbingKeys.filter { k -> dubJobs.containsKey(k) }.toSet()
                    )
                }
                syncBackgroundServiceNotification()
            }
        }
    }

    fun cancelEpisodeDub(videoId: Int, epNum: Int) {
        val key = "$videoId:$epNum"
        dubJobs.remove(key)?.cancel()
        _uiState.update { st ->
            st.copy(
                dubbingKeys = st.dubbingKeys - key,
                dubbingStatusByKey = st.dubbingStatusByKey - key,
                dubbingErrorByKey = st.dubbingErrorByKey - key
            )
        }
        syncBackgroundServiceNotification()
        showToast("Cancelled English voice dubbing for Episode $epNum")
    }

    fun cancelBatchDubbing() {
        batchDubJob?.cancel()
        batchDubJob = null
        _uiState.update { it.copy(isBatchDubbing = false, batchDubProgress = null) }
        syncBackgroundServiceNotification()
    }

    fun toggleMute() {
        _uiState.update { it.copy(isMuted = !it.isMuted) }
    }

    fun setPlaybackSpeed(speed: Float) {
        _uiState.update { it.copy(playbackSpeed = speed) }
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
        showToast(
            if (enabled) "Loop Episode ON · Repeating current episode"
            else "Loop Episode OFF · Auto-advancing episodes"
        )
    }

    fun setAutoSkipIntro(seconds: Int) {
        _uiState.update { it.copy(autoSkipIntroSec = seconds.coerceIn(0, 90)) }
        persistVault()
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
        showToast("Stream quality: ${mode.label}")
    }

    fun setVideoScaleMode(mode: VideoScaleMode) {
        if (_uiState.value.videoScaleMode == mode) return
        _uiState.update { it.copy(videoScaleMode = mode) }
        saveLocalOnly()
        val toastText = when (mode) {
            VideoScaleMode.SHORTS -> "Screen Fit: Shorts"
            VideoScaleMode.FILL -> "Screen Fit: Fill Full Screen"
            VideoScaleMode.FIT -> "Screen Fit: Original Fit"
        }
        showToast(toastText)
    }

    fun setAudioSyncOffset(offsetMs: Int) {
        _uiState.update { it.copy(audioSyncOffsetMs = offsetMs.coerceIn(-500, 500)) }
        persistVault()
    }

    fun startSleepTimer(minutes: Int) {
        sleepTimerJob?.cancel()
        if (minutes <= 0) {
            _uiState.update { it.copy(sleepTimerRemainingSec = 0) }
            showToast("Sleep timer off")
            return
        }
        val totalSec = minutes * 60
        _uiState.update { it.copy(sleepTimerRemainingSec = totalSec) }
        showToast("Sleep timer set for $minutes min")
        sleepTimerJob = viewModelScope.launch {
            var remaining = totalSec
            while (remaining > 0) {
                currentCoroutineContext().ensureActive()
                delay(1000)
                currentCoroutineContext().ensureActive()
                remaining = (remaining - 1).coerceAtLeast(0)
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
            val remote = runCatching { api.fetchPostDetail(post.id) }.getOrNull()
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
            val remote = runCatching { api.fetchPostDetail(post.id) }.getOrNull()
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
            val candidates = runCatching { api.searchVideos(cleanTitle) }.getOrDefault(emptyList())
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
        repository.syncDownloadNotification(_uiState.value.activeDownloads)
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
        repository.syncDownloadNotification(_uiState.value.activeDownloads)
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
            val now = System.currentTimeMillis()
            val picks = pickNextRunnableDownloadsLocked(state, availableSlots, now)
            if (picks.isEmpty()) return

            for (item in picks) {
                val job = createDownloadWorkerJob(item)
                downloadJobs[item.key] = job
                toLaunch.add(item to job)
            }
        }
        if (toLaunch.isNotEmpty()) {
            val launchByKey = toLaunch.associate { (item, job) -> item.key to job }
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
            repository.syncDownloadNotification(_uiState.value.activeDownloads)
            toLaunch.forEach { (item, job) ->
                if (!_uiState.value.isDownloadQueuePaused && !pausedDownloadKeys.contains(item.key) && !job.isCancelled) {
                    job.start()
                } else {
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
                nowMs = System.currentTimeMillis()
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
                    val fetched = runCatching {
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
                    repository.syncDownloadNotification(_uiState.value.activeDownloads)
                    awaitDownloadNetworkOrPause(key)
                    if (_uiState.value.isDownloadQueuePaused || pausedDownloadKeys.contains(key) ||
                        !_uiState.value.activeDownloads.containsKey(key)
                    ) {
                        return@launch
                    }
                    updateActiveDownloadItem(key) { cur ->
                        cur.copy(isActivelyDownloading = true, waitingReason = null)
                    }
                    repository.syncDownloadNotification(_uiState.value.activeDownloads)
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
                            repository.syncDownloadNotification(_uiState.value.activeDownloads)
                        }
                    ) { downloaded, estTotal, pct, speed ->
                        val isPausedNow = _uiState.value.isDownloadQueuePaused || pausedDownloadKeys.contains(key)
                        val now = System.currentTimeMillis()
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
                            repository.syncDownloadNotification(_uiState.value.activeDownloads)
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
                    downloadedAt = System.currentTimeMillis()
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
                val downloadedSubtitles = (playInfo?.subtitles ?: _uiState.value.playInfoCache[key]?.subtitles).orEmpty()
                if (downloadedSubtitles.isNotEmpty()) {
                    OfflineVoiceDubber.saveSubtitleCues(
                        mediaDir = repository.offlineMediaDir(),
                        videoId = video.id,
                        epNum = epNum,
                        cues = downloadedSubtitles
                    )
                }
                repository.syncDownloadNotification(_uiState.value.activeDownloads)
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
                repository.syncDownloadNotification(_uiState.value.activeDownloads)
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
                    repository.syncDownloadNotification(_uiState.value.activeDownloads)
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
                        repository.syncDownloadNotification(_uiState.value.activeDownloads)
                        saveLocalOnly()
                    } else {
                        val backoffSec = when (nextAttempt) {
                            1 -> 3
                            2 -> 6
                            3 -> 10
                            4 -> 16
                            else -> 25
                        }
                        retryCooldownUntilMs[key] = System.currentTimeMillis() + backoffSec * 1000L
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
                        repository.syncDownloadNotification(_uiState.value.activeDownloads)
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
        repository.syncDownloadNotification(_uiState.value.activeDownloads)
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
        repository.syncDownloadNotification(_uiState.value.activeDownloads)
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
        repository.syncDownloadNotification(_uiState.value.activeDownloads)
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
        repository.syncDownloadNotification(_uiState.value.activeDownloads)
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
        repository.syncDownloadNotification(_uiState.value.activeDownloads)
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
        repository.syncDownloadNotification(_uiState.value.activeDownloads)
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
            repository.syncDownloadNotification(_uiState.value.activeDownloads)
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
            repository.syncDownloadNotification(_uiState.value.activeDownloads)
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
        repository.syncDownloadNotification(_uiState.value.activeDownloads)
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
        repository.syncDownloadNotification(emptyMap())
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

    fun deleteOfflineEpisode(videoId: Int, epNum: Int, silent: Boolean = false) {
        val strKey = "$videoId:$epNum"
        autoQueuedNextKeys.remove(strKey)
        dubJobs.remove(strKey)?.cancel()
        _uiState.update { state ->
            state.copy(
                offlineEpisodes = state.offlineEpisodes.filterNot {
                    it.videoId == videoId && it.epNum == epNum
                },
                verifiedOfflineKeys = state.verifiedOfflineKeys - (videoId to epNum),
                dubbedAudioPathsByKey = state.dubbedAudioPathsByKey - strKey,
                dubVersionByKey = state.dubVersionByKey - strKey,
                dubbingKeys = state.dubbingKeys - strKey,
                dubbingStatusByKey = state.dubbingStatusByKey - strKey,
                dubbingErrorByKey = state.dubbingErrorByKey - strKey
            )
        }
        val targetDir = File(repository.offlineMediaDir(), "${videoId}_ep${epNum}")
        viewModelScope.launch(Dispatchers.IO) {
            if (!isEpisodeActiveOrSaved(videoId, epNum)) {
                runCatching { targetDir.deleteRecursively() }
            }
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
            dubJobs.remove(key)?.cancel()
        }
        _uiState.update { state ->
            state.copy(
                activeDownloads = state.activeDownloads - matchingActiveKeys.toSet(),
                offlineEpisodes = state.offlineEpisodes.filterNot { it.videoId == videoId },
                verifiedOfflineKeys = state.verifiedOfflineKeys.filterNot { it.first == videoId }.toSet(),
                dubbedAudioPathsByKey = state.dubbedAudioPathsByKey - toDeleteKeys,
                dubVersionByKey = state.dubVersionByKey - toDeleteKeys,
                dubbingKeys = state.dubbingKeys - toDeleteKeys,
                dubbingStatusByKey = state.dubbingStatusByKey - toDeleteKeys,
                dubbingErrorByKey = state.dubbingErrorByKey - toDeleteKeys,
                storyRecapByVideo = state.storyRecapByVideo - videoId,
                storyRecapEpisodeByVideo = state.storyRecapEpisodeByVideo - videoId
            )
        }
        val baseDir = repository.offlineMediaDir()
        com.aurastream.app.data.DubAudioTimelineProcessor.removeSeriesVoiceProfile(videoId, baseDir)
        viewModelScope.launch(Dispatchers.IO) {
            withTimeoutOrNull(1_500L) {
                cancelledJobs.forEach { it.join() }
            }
            toDeleteEps.forEach { epNum ->
                if (!isEpisodeActiveOrSaved(videoId, epNum)) {
                    runCatching { File(baseDir, "${videoId}_ep$epNum").deleteRecursively() }
                }
            }
        }
        repository.syncDownloadNotification(_uiState.value.activeDownloads)
        saveLocalOnly()
        scheduleDownloadWorkers()
        showToast("Series deleted from offline storage")
    }

    fun clearAllOfflineDownloads() {
        val cancelledJobs = synchronized(downloadSchedulerLock) {
            downloadJobs.values.toList().also { downloadJobs.clear() }
        }
        cancelledJobs.forEach { it.cancel() }
        batchDubJob?.cancel()
        batchDubJob = null
        dubJobs.values.forEach { it.cancel() }
        dubJobs.clear()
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
                dubbedAudioPathsByKey = emptyMap(),
                dubVersionByKey = emptyMap(),
                dubbingKeys = emptySet(),
                dubbingStatusByKey = emptyMap(),
                dubbingErrorByKey = emptyMap(),
                isBatchDubbing = false,
                batchDubProgress = null,
                isDownloadQueuePaused = false
            )
        }
        val baseDir = repository.offlineMediaDir()
        com.aurastream.app.data.DubAudioTimelineProcessor.clearAllSeriesVoiceProfiles(baseDir)
        viewModelScope.launch(Dispatchers.IO) {
            withTimeoutOrNull(1_500L) {
                cancelledJobs.forEach { it.join() }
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
        }
        repository.syncDownloadNotification(emptyMap())
        saveLocalOnly()
        showToast("All offline downloads cleared")
    }

    // Theme & App Settings
    fun setThemePreference(pref: ThemePreference) {
        userExplicitlyChangedThemeInSession = true
        _uiState.update { it.copy(themePreference = pref) }
        persistVault()
    }

    fun setAccentColor(accent: AccentColor) {
        _uiState.update { it.copy(accentColor = accent) }
        persistVault()
    }

    fun setMuteOnStartup(enabled: Boolean) {
        _uiState.update { it.copy(muteOnStartup = enabled) }
        persistVault()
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
    }

    fun setWifiOnlyDownload(enabled: Boolean) {
        _uiState.update { it.copy(wifiOnlyDownload = enabled) }
        saveLocalOnly()
        networkWakeFlow.tryEmit(Unit)
        if (!enabled) {
            autoRetryFailedDownloadsOnNetworkRestore()
        }
    }

    fun setAutoDownloadNext(enabled: Boolean) {
        _uiState.update { it.copy(autoDownloadNext = enabled) }
        saveLocalOnly()
    }

    fun setAutoDeleteWatched(enabled: Boolean) {
        _uiState.update { it.copy(autoDeleteWatched = enabled) }
        saveLocalOnly()
    }

    fun setFullEpisodePreCache(enabled: Boolean) {
        _uiState.update { it.copy(fullEpisodePreCache = enabled) }
        saveLocalOnly()
    }

    fun setNextEpisodePreload(enabled: Boolean) {
        if (!enabled) {
            prebufferJob?.cancel()
            prebufferJob = null
        }
        _uiState.update { it.copy(nextEpisodePreload = enabled) }
        saveLocalOnly()
    }

    fun updateDisplayName(nickname: String) {
        updateUserProfile(nickname = nickname, bio = _uiState.value.userProfile?.desc.orEmpty())
    }

    fun updateUserProfile(nickname: String, bio: String) {
        val cleanName = nickname.trim().take(60)
        val cleanBio = bio.trim().take(80)
        _uiState.update { state ->
            val current = state.userProfile ?: UserProfile(0, "viewer", cleanName.ifBlank { "AuraStream Viewer" })
            val finalName = cleanName.ifBlank { current.nickname }
            state.copy(
                userProfile = current.copy(
                    nickname = finalName,
                    desc = cleanBio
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
        val coverBytes = AesImageDecryptor.cacheSizeBytes()
        val apiEntries = api.apiCacheEntryCount() + _uiState.value.playInfoCache.size
        val offlineBytes = repository.offlineDownloadsTotalBytes()
        val freeBytes = repository.availableStorageBytes()
        _uiState.update { state ->
            state.copy(
                cacheBreakdown = CacheBreakdown(
                    videoPrebufferBytes = videoBytes,
                    videoPrebufferCapBytes = videoCapBytes,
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
        viewModelScope.launch(Dispatchers.IO) {
            val freedBytes = EpisodePrebufferManager.clearCache(appCtx)
            val freedMb = freedBytes.toFloat() / (1024f * 1024f)
            _uiState.update { it.copy(ramCacheFreedMb = freedMb) }
            computeAndPublishCacheBreakdown(appCtx)
            showToast(String.format(java.util.Locale.US, "Cleared %.1f MB of video pre-buffer cache", freedMb))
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
        val appCtx = context?.applicationContext
        val isDownloadingUpdate = _uiState.value.appUpdateState.isDownloading
        viewModelScope.launch(Dispatchers.IO) {
            val videoBytes = if (appCtx != null) EpisodePrebufferManager.clearCache(appCtx) else 0L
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
            val totalFreedBytes = videoBytes + imageBytes + updateApkBytes
            val freedMb = totalFreedBytes.toFloat() / (1024f * 1024f)
            _uiState.update { state ->
                state.copy(
                    playInfoCache = emptyMap(),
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
                    if (fastest != null) {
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
                    showToast("Switched to fastest mirror (${fastest.name}, ${fastest.ms} ms)")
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
        private const val MAX_AUTO_DOWNLOAD_RETRIES = 5
        private const val MAX_PARALLEL_DOWNLOADS = 2
        const val COMMUNITY_POST_VIDEO_ID_OFFSET = 900_000_000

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
