package com.aurastream.app.ui

import androidx.compose.runtime.Immutable
import com.aurastream.app.data.*

/**
 * Core navigation, screen state, and cache breakdown models extracted from AuraViewModel.
 *
 * This App Created by AAA. All rights reserved.
 */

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
    data class CcLayoutEditor(
        val previewVideoId: Int? = null,
        val previewEpNum: Int = 1,
        val previewStreamUrl: String? = null,
        val previewCoverUrl: String? = null,
        val previewTitle: String? = null,
        val previewHeaders: Map<String, String> = emptyMap(),
        val initialPositionMs: Long = 0L
    ) : SubScreen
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

@Immutable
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
    val isLoadingRankings: Boolean = false,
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
    val authMode: AuthMode = AuthMode.EMAIL,
    val accountEmail: String? = null,
    val userId: String = "",
    val firebaseUid: String? = null,
    val isManualCloudSyncing: Boolean = false,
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
    val aiCcEnabled: Boolean = true,
    val autoSyncR2CcPack: Boolean = !com.aurastream.app.BuildConfig.ADS_ENABLED,
    val ccTextSize: CcTextSize = CcTextSize.MEDIUM,
    val ccStyle: CcStyle = CcStyle.STUDIO,
    val ccPosX: Float = VoiceSubtitleEngine.DEFAULT_CC_POS_X,
    val ccPosY: Float = VoiceSubtitleEngine.DEFAULT_CC_POS_Y,
    val ccTextScale: Float = VoiceSubtitleEngine.DEFAULT_CC_TEXT_SCALE,
    val ccBgOpacity: Float = com.aurastream.app.ui.screens.DEFAULT_CC_BG_OPACITY,
    val ccPosXLandscape: Float = com.aurastream.app.ui.screens.DEFAULT_CC_LANDSCAPE_POS_X,
    val ccPosYLandscape: Float = com.aurastream.app.ui.screens.DEFAULT_CC_LANDSCAPE_POS_Y,
    val subtitleTracks: Map<String, EpisodeSubtitleTrack> = emptyMap(),
    val subtitleOffsetMsByKey: Map<String, Long> = emptyMap(),
    val fullCachedEpisodeKeys: Set<String> = emptySet(),
    val isCheckingEpisodeReminders: Boolean = false,
    val lastEpisodeReminderCheckAt: Long = 0L,
    val reminderOptInRequestCount: Int = 0,
    val isTransferringCcPack: Boolean = false,
    val personalBackupSnapshot: PersonalBackupSnapshot = PersonalBackupSnapshot(),
    val isRestoringPersonalLibrary: Boolean = false,
    val r2PackSyncState: R2PackSyncState = R2PackSyncState(),
    val showApiKeyOnboardingSheet: Boolean = false,
    val isVerifyingNewApiKeys: Boolean = false,
    val lastApiKeyVerifyError: String? = null,
    val isCloudSyncActive: Boolean = false,
    val customCollections: List<DramaCollection> = emptyList(),
    val offlineOnlyMode: Boolean = false,
    val libraryUpdatedAtMs: Long = 0L,
    val settingsUpdatedAtMs: Long = 0L,
    val settingsDirtyForCloud: Boolean = false,
    val appUpdateState: AppUpdateState = AppUpdateState(),
    val blContentMode: BlContentMode = BlContentMode.HIDE,
    val hiddenTags: Set<String> = emptySet(),
    val dismissedVideoIds: Set<Int> = emptySet(),
    val dislikedTagWeights: Map<String, Double> = emptyMap(),
    val needsAdditiveCloudMerge: Boolean = false,
    val toastMessage: String? = null
)

@Immutable
data class R2PackSyncState(
    val syncedEpisodes: Int = 0,
    val totalR2Episodes: Int = 0,
    val totalR2Series: Int = 0,
    val packBytes: Long = 0L,
    val isSyncing: Boolean = false,
    val progressPercent: Int = 0,
    val lastSyncedAtMs: Long = 0L,
    val updatedAtTag: String = ""
)

@Immutable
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

