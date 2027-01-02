package com.aurastream.app.ui

import androidx.lifecycle.viewModelScope
import com.aurastream.app.data.AesImageDecryptor
import com.aurastream.app.data.AuraApiClient
import com.aurastream.app.data.DramaCollection
import com.aurastream.app.data.DramaTranslator
import com.aurastream.app.data.HybridDramaTranslator
import com.aurastream.app.data.OfflineEpisode
import com.aurastream.app.data.PostItem
import com.aurastream.app.data.VideoCard
import com.aurastream.app.data.WatchProgress
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.util.Locale
import java.util.UUID

/**
 * Custom Drama Collections, Offline-Only Binge Tools, Watched Cleanup, and
 * Community Auto-Translation helpers extracted from AuraViewModel.
 *
 * This App Created by AAA. All rights reserved.
 */

internal fun AuraViewModel.createDramaCollectionImpl(
    rawName: String,
    initialVideo: VideoCard? = null
): DramaCollection? {
    val cleanName = rawName.trim().replace(Regex("\\s+"), " ").take(40)
    if (cleanName.isBlank()) {
        showToast("Enter a collection name")
        return null
    }
    val existing = _uiState.value.customCollections.firstOrNull {
        it.name.equals(cleanName, ignoreCase = true)
    }
    if (existing != null) {
        if (initialVideo != null && !existing.videoIds.contains(initialVideo.id)) {
            toggleVideoInCollectionImpl(existing.id, initialVideo)
        } else {
            showToast("Collection \"$cleanName\" already exists")
        }
        return existing
    }
    if (initialVideo != null) {
        indexVideos(listOf(initialVideo))
    }
    val now = System.currentTimeMillis()
    val created = DramaCollection(
        id = "col_${UUID.randomUUID().toString().replace("-", "").take(12)}",
        name = cleanName,
        videoIds = listOfNotNull(initialVideo?.id?.takeIf { it > 0 }),
        createdAt = now,
        updatedAt = now
    )
    _uiState.update { st ->
        val updated = (listOf(created) + st.customCollections).take(40)
        st.copy(customCollections = updated)
    }
    saveLocalOnly()
    scheduleCloudLibrarySyncImpl()
    showToast(
        if (initialVideo != null) "Created \"$cleanName\" & saved drama" else "Created \"$cleanName\""
    )
    return created
}

internal fun AuraViewModel.renameDramaCollectionImpl(collectionId: String, rawName: String) {
    val cleanName = rawName.trim().replace(Regex("\\s+"), " ").take(40)
    if (cleanName.isBlank()) {
        showToast("Enter a collection name")
        return
    }
    val current = _uiState.value.customCollections
    if (current.none { it.id == collectionId }) return
    if (current.any { it.id != collectionId && it.name.equals(cleanName, ignoreCase = true) }) {
        showToast("Another collection already uses that name")
        return
    }
    val now = System.currentTimeMillis()
    _uiState.update { st ->
        st.copy(
            customCollections = st.customCollections.map { col ->
                if (col.id == collectionId) col.copy(name = cleanName, updatedAt = now) else col
            }
        )
    }
    saveLocalOnly()
    scheduleCloudLibrarySyncImpl()
    showToast("Renamed collection to \"$cleanName\"")
}

internal fun AuraViewModel.deleteDramaCollectionImpl(collectionId: String) {
    val target = _uiState.value.customCollections.firstOrNull { it.id == collectionId } ?: return
    _uiState.update { st ->
        st.copy(
            customCollections = st.customCollections.filterNot { it.id == collectionId }
        )
    }
    saveLocalOnly()
    scheduleCloudLibrarySyncImpl()
    showToast("Deleted \"${target.name}\"")
}

internal fun AuraViewModel.toggleVideoInCollectionImpl(collectionId: String, video: VideoCard) {
    if (video.id <= 0) return
    indexVideos(listOf(video))
    val target = _uiState.value.customCollections.firstOrNull { it.id == collectionId } ?: return
    val exists = target.videoIds.contains(video.id)
    val now = System.currentTimeMillis()
    _uiState.update { st ->
        st.copy(
            customCollections = st.customCollections.map { col ->
                if (col.id == collectionId) {
                    val nextIds = if (exists) {
                        col.videoIds.filterNot { it == video.id }
                    } else {
                        (listOf(video.id) + col.videoIds).distinct().take(200)
                    }
                    col.copy(videoIds = nextIds, updatedAt = now)
                } else {
                    col
                }
            }
        )
    }
    saveLocalOnly()
    scheduleCloudLibrarySyncImpl()
    showToast(
        if (exists) "Removed from \"${target.name}\"" else "Saved to \"${target.name}\""
    )
}

internal fun AuraViewModel.removeVideoFromCollectionImpl(collectionId: String, videoId: Int) {
    val target = _uiState.value.customCollections.firstOrNull { it.id == collectionId } ?: return
    if (!target.videoIds.contains(videoId)) return
    val now = System.currentTimeMillis()
    _uiState.update { st ->
        st.copy(
            customCollections = st.customCollections.map { col ->
                if (col.id == collectionId) {
                    col.copy(videoIds = col.videoIds.filterNot { it == videoId }, updatedAt = now)
                } else {
                    col
                }
            }
        )
    }
    saveLocalOnly()
    scheduleCloudLibrarySyncImpl()
    showToast("Removed from \"${target.name}\"")
}

internal fun AuraViewModel.setOfflineOnlyModeImpl(enabled: Boolean) {
    if (_uiState.value.offlineOnlyMode == enabled) return
    com.aurastream.app.data.AuraAdsManager.isOfflineOnlyMode = enabled
    AuraApiClient.setOfflineOnlyMode(enabled)
    AesImageDecryptor.setOfflinePaused(enabled)
    if (enabled) {
        cancelAllOnlineBrowseJobs()
        systemHealthJob?.cancel()
        systemHealthJob = null
        downloadWatchdogJob?.cancel()
        downloadWatchdogJob = null
        prebufferJob?.cancel()
        fullCacheJob?.cancel()
        nextEpisodeCcPreGenJob?.cancel()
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
        batchOfflineCcJob?.cancel()
        batchOfflineCcJob = null
        r2PackSyncJob?.cancel()
        r2PackSyncJob = null
        personalLibraryCcSyncJob?.cancel()
        personalLibraryCcSyncJob = null
        appUpdateCheckJob?.cancel()
        appUpdateCheckJob = null
        appUpdateDownloadJob?.cancel()
        appUpdateDownloadJob = null
        episodeReminderCheckJob?.cancel()
        episodeReminderCheckJob = null
        val activeSubtitleJobs = synchronized(subtitleJobsLock) {
            subtitleJobs.values.toList().also {
                subtitleJobs.clear()
                subtitleJobUrls.clear()
            }
        }
        activeSubtitleJobs.forEach { it.cancel() }
        prefetchingSubtitleKeys.clear()
        retryWakeJobs.values.forEach { it.cancel() }
        retryWakeJobs.clear()
        HybridDramaTranslator.setOfflinePaused(true)
        com.aurastream.app.data.CloudSubtitleRepository.setOfflinePaused(true)
        cloudSyncRepo = null
        com.aurastream.app.data.CloudSubtitleRepository.cancelPendingBackups()
        com.aurastream.app.data.EpisodePrebufferManager.cancelAllInFlightForOffline()
        com.aurastream.app.data.OfflineMediaPipeline.cancelAll()
        val jobsToCancel = synchronized(downloadSchedulerLock) {
            downloadJobs.values.toList().also { downloadJobs.clear() }
        }
        jobsToCancel.forEach { it.cancel() }
        _uiState.update { state ->
            val updatedDownloads = if (state.activeDownloads.isEmpty()) {
                state.activeDownloads
            } else {
                state.activeDownloads.mapValues { (_, item) ->
                    if (!item.paused && item.failedReason == null) {
                        item.copy(
                            isActivelyDownloading = false,
                            speedBytesPerSec = 0L,
                            waitingReason = "Offline-Only Mode"
                        )
                    } else {
                        item
                    }
                }
            }
            val updatedSubtitles = if (state.subtitleTracks.values.any { it.isGenerating }) {
                state.subtitleTracks.mapValues { (_, track) ->
                    if (track.isGenerating) track.copy(isGenerating = false) else track
                }
            } else {
                state.subtitleTracks
            }
            state.copy(
                offlineOnlyMode = true,
                isCloudSyncActive = false,
                isLoadingFeed = false,
                isRefreshingHome = false,
                isLoadingMoreFeed = false,
                isLoadingChannel = false,
                isLoadingMoreChannel = false,
                isLoadingMoreTag = false,
                isLoadingCreator = false,
                isRefreshingSubScreen = false,
                isSearching = false,
                isLoadingMoreSearchVideos = false,
                isLoadingMoreSearchPosts = false,
                isLoadingMoreCommunity = false,
                isLoadingRankings = false,
                isLoadingShortDramas = false,
                isLoadingAnimeDramas = false,
                isRefreshingCatalog = false,
                isCheckingEpisodeReminders = false,
                isRunningSystemHealthCheck = false,
                isProbingLines = false,
                isRunningDiag = false,
                r2PackSyncState = state.r2PackSyncState.copy(isSyncing = false),
                appUpdateState = state.appUpdateState.copy(
                    isChecking = false,
                    isDownloading = false,
                    downloadProgressPercent = 0
                ),
                activeDownloads = updatedDownloads,
                subtitleTracks = updatedSubtitles
            )
        }
        syncBackgroundServiceNotification(_uiState.value)
    } else {
        HybridDramaTranslator.setOfflinePaused(false)
        com.aurastream.app.data.CloudSubtitleRepository.setOfflinePaused(false)
        _uiState.update { state ->
            val updatedDownloads = if (state.activeDownloads.isEmpty()) {
                state.activeDownloads
            } else {
                state.activeDownloads.mapValues { (_, item) ->
                    if (item.waitingReason == "Offline-Only Mode") {
                        item.copy(waitingReason = null)
                    } else {
                        item
                    }
                }
            }
            state.copy(offlineOnlyMode = false, activeDownloads = updatedDownloads)
        }
    }
    networkWakeFlow.tryEmit(Unit)
    saveLocalOnly()
    if (!enabled) {
        repository.appContext?.let { appCtx ->
            viewModelScope.launch(Dispatchers.IO) {
                runCatching { com.aurastream.app.data.AuraAdsManager.initialize(appCtx) }
            }
            if (com.aurastream.app.data.CloudSubtitleRepository.isCloudCcEnabledForCurrentEdition() &&
                repository.isNetworkAvailable()
            ) {
                com.aurastream.app.data.CloudSubtitleRepository.ensureManifestLoadedAsync(appCtx)
            }
            val uid = activeFirebaseUid
            if (authMode == com.aurastream.app.data.AuthMode.GOOGLE && !uid.isNullOrBlank()) {
                startCloudSyncIfAuthenticated(appCtx, uid)
            }
        }
        scheduleDownloadWorkers()
        backfillOfflineMediaIfNeeded()
        enforcePublicMandatoryApiKeyGateIfNeeded()
        if (_uiState.value.homeCatalog.isEmpty()) {
            bootstrapUpstreamData()
        }
    }
    showToast(
        if (enabled) {
            "Offline-Only Mode ON · Background network paused"
        } else {
            "Offline-Only Mode OFF · Online streaming enabled"
        }
    )
}

internal fun findWatchedOfflineEpisodeKeys(
    offlineEpisodes: List<OfflineEpisode>,
    history: List<WatchProgress>,
    videoIdFilter: Int? = null
): Set<Pair<Int, Int>> {
    val historyByVideo = history.associateBy { it.id }
    val watched = LinkedHashSet<Pair<Int, Int>>()
    offlineEpisodes.forEach { ep ->
        if (videoIdFilter != null && ep.videoId != videoIdFilter) return@forEach
        val h = historyByVideo[ep.videoId] ?: return@forEach
        val progressRatio = if (h.dur > 0) h.t.toFloat() / h.dur.toFloat() else 0f
        val isWatched = ep.epNum < h.ep || (ep.epNum == h.ep && progressRatio >= 0.85f)
        if (isWatched) {
            watched.add(ep.videoId to ep.epNum)
        }
    }
    return watched
}

internal fun AuraViewModel.cleanWatchedOfflineEpisodesImpl(videoIdFilter: Int? = null): Int {
    val st = _uiState.value
    val keys = findWatchedOfflineEpisodeKeys(
        offlineEpisodes = st.offlineEpisodes,
        history = st.history,
        videoIdFilter = videoIdFilter
    )
    if (keys.isEmpty()) {
        showToast("No watched offline episodes to clean")
        return 0
    }
    val freedBytes = st.offlineEpisodes
        .filter { keys.contains(it.videoId to it.epNum) }
        .sumOf { it.sizeBytes.coerceAtLeast(0L) }
    deleteOfflineEpisodes(keys)
    val freedMb = freedBytes / (1024.0 * 1024.0)
    val label = if (freedMb >= 1.0) String.format(Locale.US, "%.1f MB", freedMb) else "${(freedBytes / 1024L).coerceAtLeast(1L)} KB"
    showToast("Cleaned ${keys.size} watched ${if (keys.size == 1) "episode" else "episodes"} ($label freed)")
    return keys.size
}

internal fun findOfflineFeedEpisodePageIndex(
    feedItems: List<VideoCard>,
    contextEpisodeNumbers: List<Int>?,
    videoId: Int,
    targetEp: Int
): Int {
    if (contextEpisodeNumbers == null) return -1
    val bound = minOf(feedItems.size, contextEpisodeNumbers.size)
    for (i in 0 until bound) {
        if (feedItems[i].id == videoId && contextEpisodeNumbers[i] == targetEp) {
            return i
        }
    }
    return -1
}

internal fun AuraViewModel.startOfflineBingeFeedImpl(): Boolean {
    val st = _uiState.value
    val verified = st.offlineEpisodes
        .filter { ep ->
            if (st.verifiedOfflineKeys.isNotEmpty()) {
                st.verifiedOfflineKeys.contains(ep.videoId to ep.epNum)
            } else {
                com.aurastream.app.data.AuraRepository.isOfflineMediaPlayable(ep.videoUrl)
            }
        }
        .distinctBy { it.videoId to it.epNum }
    if (verified.isEmpty()) {
        showToast("No downloaded episodes ready for offline binge")
        return false
    }
    val historyByVideo = st.history.associateBy { it.id }
    val knownPool = buildKnownAndOfflinePool(st).associateBy { it.id }

    // Order series by most recently watched or downloaded, then episodes ascending starting from unwatched
    val grouped = verified.groupBy { it.videoId }
    val orderedSeriesIds = grouped.keys.sortedByDescending { vid ->
        maxOf(
            historyByVideo[vid]?.at ?: 0L,
            grouped[vid]?.maxOfOrNull { it.downloadedAt } ?: 0L
        )
    }

    val cards = ArrayList<VideoCard>()
    val epNumbers = ArrayList<Int>()
    orderedSeriesIds.forEach { vid ->
        val eps = grouped[vid].orEmpty().sortedBy { it.epNum }
        val firstEp = eps.firstOrNull() ?: return@forEach
        val baseCard = knownPool[vid] ?: VideoCard(
            id = vid,
            title = firstEp.title,
            cover = firstEp.cover,
            episodeCount = eps.maxOf { it.epNum }.coerceAtLeast(1),
            totalEpisodes = eps.maxOf { it.epNum }.coerceAtLeast(1)
        )
        val hist = historyByVideo[vid]
        val startIndex = if (hist != null) {
            val finishedCurrent = hist.dur > 0 && hist.t.toLong() * 100L >= hist.dur.toLong() * 85L
            val targetStartEp = if (finishedCurrent) hist.ep + 1 else hist.ep
            val idx = eps.indexOfFirst { it.epNum >= targetStartEp }
            if (idx >= 0) idx else 0
        } else {
            0
        }
        val rotated = eps.drop(startIndex) + eps.take(startIndex)
        rotated.forEach { ep ->
            cards.add(baseCard)
            epNumbers.add(ep.epNum)
        }
    }
    if (cards.isEmpty()) {
        showToast("No downloaded episodes ready for offline binge")
        return false
    }
    pushSubScreen(
        SubScreen.ContextFeed(
            title = "Offline Binge",
            items = cards,
            initialIndex = 0,
            initialEpisode = epNumbers.first(),
            fixedEpisodeNumbers = epNumbers,
            offlineOnly = true
        )
    )
    return true
}

internal fun isCommunityPlaceholderTitle(title: String): Boolean {
    val t = title.trim()
    return t.startsWith("Chinese Article #", ignoreCase = true) ||
        t.startsWith("Chinese Drama #", ignoreCase = true) ||
        DramaTranslator.containsCjk(t) ||
        DramaTranslator.looksLikeUntranslatedPinyinWall(t)
}

internal fun AuraViewModel.ensureCommunityPostsTranslatedImpl(posts: List<PostItem>) {
    if (posts.isEmpty()) return
    posts.forEach { post ->
        val titleSource = post.rawTitle.ifBlank { post.title }.trim()
        if (titleSource.isNotBlank() &&
            (isCommunityPlaceholderTitle(post.title) || DramaTranslator.containsCjk(titleSource))
        ) {
            val cached = HybridDramaTranslator.getCached(
                com.aurastream.app.data.TranslationFieldKind.TITLE,
                titleSource
            )
            if (cached.isNullOrBlank()) {
                HybridDramaTranslator.enqueue(
                    kind = com.aurastream.app.data.TranslationFieldKind.TITLE,
                    rawText = titleSource,
                    fallbackText = post.title
                )
            }
        }
        val descSource = post.rawDesc.ifBlank { post.desc }.trim()
        if (descSource.isNotBlank() && DramaTranslator.containsCjk(descSource)) {
            val cached = HybridDramaTranslator.getCached(
                com.aurastream.app.data.TranslationFieldKind.DESC,
                descSource
            )
            if (cached.isNullOrBlank()) {
                HybridDramaTranslator.enqueue(
                    kind = com.aurastream.app.data.TranslationFieldKind.DESC,
                    rawText = descSource,
                    fallbackText = post.desc
                )
            }
        }
    }
}
