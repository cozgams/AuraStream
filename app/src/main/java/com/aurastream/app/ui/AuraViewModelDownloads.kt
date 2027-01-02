package com.aurastream.app.ui

import androidx.lifecycle.viewModelScope
import com.aurastream.app.data.ActiveDownload
import com.aurastream.app.data.AesImageDecryptor
import com.aurastream.app.data.AuraAdsManager
import com.aurastream.app.data.AuraApiClient
import com.aurastream.app.data.AuraRepository
import com.aurastream.app.data.DeviceMemoryProfile
import com.aurastream.app.data.DownloadQuality
import com.aurastream.app.data.OfflineEpisode
import com.aurastream.app.data.OfflineMediaPipeline
import com.aurastream.app.data.PlayInfo
import com.aurastream.app.data.PostItem
import com.aurastream.app.data.StorageFullException
import com.aurastream.app.data.VideoCard
import com.aurastream.app.data.VoiceSubtitleEngine
import com.aurastream.app.data.runSuspendCatching
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.firstOrNull
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import java.io.File

internal class CorruptOfflineDownloadException(message: String) : IllegalStateException(message)

internal fun AuraViewModel.downloadAllWatchLaterImpl() {
    val state = _uiState.value
    val byId = buildKnownAndOfflinePool(state).associateBy { it.id }
    val targets = state.watchLater.map { vid ->
        byId[vid] ?: VideoCard(id = vid, title = "Drama #$vid", cover = "")
    }
    if (targets.isEmpty()) {
        showToast("Watch Later list is empty")
        return
    }
    if (state.wifiOnlyDownload && !repository.isOnWifi()) {
        showToast("Wi-Fi Only Downloads enabled · Connect to Wi-Fi or disable in Settings")
        return
    }
    if (state.offlineOnlyMode) {
        showToast("Offline-Only Mode is active · Turn it off to download")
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
        val existingQueueItem = _uiState.value.activeDownloads[key]
        val needsEnqueueOrResume = existingQueueItem == null ||
            existingQueueItem.failedReason != null ||
            existingQueueItem.paused ||
            pausedDownloadKeys.contains(key)
        if (!alreadyPlayable && needsEnqueueOrResume) {
            if (enqueueEpisodeDownload(card, epNum, silentQueue = true, resumeQueue = true)) {
                queuedCount++
            }
        }
    }
    if (queuedCount > 0) {
        _uiState.update { it.copy(manualDownloadRequestCount = it.manualDownloadRequestCount + 1) }
        AuraAdsManager.onDownloadTriggered()
        showToast("Queued $queuedCount Watch Later series for offline download")
    } else {
        showToast("Watch Later episodes are already downloaded or queued")
    }
}

internal fun AuraViewModel.deleteOfflineEpisodesImpl(keys: Set<Pair<Int, Int>>) {
    if (keys.isEmpty()) return
    val removedStrKeys = keys.map { (vId, ep) -> "$vId:$ep" }.toSet()
    removedStrKeys.forEach { k ->
        autoQueuedNextKeys.remove(k)
    }
    OfflineMediaPipeline.cancelForKeys(removedStrKeys)
    val cancelledBatchJob = batchOfflineCcJob?.also { it.cancel() }
    batchOfflineCcJob = null
    val cancelledCcJobs = cancelOfflineSubtitleJobsImpl(removedStrKeys)
    keys.forEach { (vId, ep) ->
        VoiceSubtitleEngine.cancelInFlightGeneration(vId, ep, "Offline episode deleted")
        VoiceSubtitleEngine.evictFromMemory(vId, ep)
    }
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
            cancelledBatchJob?.join()
            cancelledCcJobs.forEach { it.join() }
        }
        keys.forEach { (videoId, epNum) ->
            if (!isEpisodeActiveOrSavedImpl(videoId, epNum) &&
                !repository.isEpisodeReferencedByOtherAccounts(videoId, epNum)
            ) {
                runCatching { File(baseDir, "${videoId}_ep${epNum}").deleteRecursively() }
            }
        }
        if (appCtx != null) computeAndPublishCacheBreakdown(appCtx)
    }
    saveLocalOnly()
    val label = if (keys.size == 1) "episode" else "episodes"
    showToast("Deleted ${keys.size} offline $label")
}

internal fun AuraViewModel.downloadCommunityPostVideoImpl(post: PostItem) {
    val resolved = _uiState.value.postDetailCache[post.id] ?: post
    val targetVideoId = resolveCommunityPostVideoId(resolved)
    val key = "$targetVideoId:1"

    val existingOffline = _uiState.value.offlineEpisodes.firstOrNull {
        it.videoId == targetVideoId && it.epNum == 1
    }
    if (existingOffline != null && _uiState.value.verifiedOfflineKeys.contains(targetVideoId to 1)) {
        showToast("Saved offline · Opening Download Folder")
        pushSubScreen(SubScreen.Downloads(0))
        return
    }

    if (_uiState.value.activeDownloads.containsKey(key)) {
        togglePauseDownload(key)
        return
    }

    if (resolved.videoUrl.isNotBlank()) {
        val card = buildCommunityVideoCardImpl(resolved, targetVideoId)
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
        val card = buildCommunityVideoCardImpl(resolved, resolved.videoId)
        downloadEpisodeOffline(card, epNum = 1)
        return
    }

    if (_uiState.value.offlineOnlyMode) {
        showToast("Offline-Only Mode is active · Turn it off to download")
        return
    }
    if (!repository.isNetworkAvailable()) {
        showToast("Offline · Connect to the internet to download this thread video")
        return
    }
    showToast("Resolving thread video for download...")
    viewModelScope.launch {
        val target = resolveCommunityPostTargetImpl(resolved)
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

internal fun AuraViewModel.enqueueEpisodeDownloadImpl(
    video: VideoCard,
    epNum: Int,
    qualityOverride: DownloadQuality? = null,
    silentQueue: Boolean = false,
    resumeQueue: Boolean = !silentQueue
): Boolean {
    val key = "${video.id}:$epNum"
    val existingOffline = _uiState.value.offlineEpisodes.firstOrNull { it.videoId == video.id && it.epNum == epNum }
    if (existingOffline != null) {
        if (AuraRepository.isOfflineMediaPlayable(existingOffline.videoUrl)) {
            if (!silentQueue) showToast("Episode $epNum is already saved offline")
            return true
        } else {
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
            if (!silentQueue || resumeQueue) {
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

    if (!silentQueue || resumeQueue) {
        // When resuming just this manually enqueued item out of a globally paused queue, record every other
        // active item in pausedDownloadKeys so their paused state stays consistent with ActiveDownload.paused.
        if (!silentQueue && _uiState.value.isDownloadQueuePaused) {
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
        ).firstOrNull { !it.isNullOrBlank() && !AuraViewModel.isGenericDramaTitle(it) }
            ?: video.title.ifBlank { knownMeta?.title.orEmpty() }.ifBlank { "Short Drama" }
        val bestCover = sequenceOf(
            video.cover,
            knownMeta?.cover,
            detailMeta?.cover,
            prev?.cover
        ).firstOrNull { !it.isNullOrBlank() }.orEmpty()
        val queuePausedNow = if (!silentQueue || resumeQueue) false else state.isDownloadQueuePaused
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
            maxRetries = AuraViewModel.MAX_AUTO_DOWNLOAD_RETRIES,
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
        AuraAdsManager.onDownloadTriggered()
    }
    syncBackgroundServiceNotification(_uiState.value)
    saveLocalOnly()
    scheduleDownloadWorkers()
    return true
}

internal fun resolveDownloadStreamUrlImpl(
    playInfo: PlayInfo?,
    chosenQuality: DownloadQuality,
    preferHevc: Boolean = AuraApiClient.preferHevc,
): String {
    if (playInfo == null) return ""
    val hevc = playInfo.videoUrlHevc.trim()
    val std = playInfo.videoUrl.trim()
    val fallback = playInfo.fallbackVideoUrl.trim()
    val wantsHevc = chosenQuality == DownloadQuality.HEVC ||
        (chosenQuality == DownloadQuality.AUTO && preferHevc)
    return when {
        wantsHevc && hevc.startsWith("http", ignoreCase = true) -> hevc
        chosenQuality == DownloadQuality.STANDARD &&
            fallback.startsWith("http", ignoreCase = true) &&
            std == hevc -> fallback
        !wantsHevc &&
            chosenQuality == DownloadQuality.AUTO &&
            fallback.startsWith("http", ignoreCase = true) &&
            std == hevc -> fallback
        std.startsWith("http", ignoreCase = true) -> std
        hevc.startsWith("http", ignoreCase = true) -> hevc
        fallback.startsWith("http", ignoreCase = true) -> fallback
        else -> ""
    }
}

internal fun resolveAlternateDownloadStreamUrlsImpl(playInfo: PlayInfo?, excludeUrls: Set<String>): List<String> {
    if (playInfo == null) return emptyList()
    return listOf(playInfo.videoUrl, playInfo.fallbackVideoUrl, playInfo.videoUrlHevc)
        .filter { it.startsWith("http", ignoreCase = true) && !excludeUrls.contains(it) }
        .distinct()
}

internal fun AuraViewModel.canUseDownloadNetworkImpl(): Boolean {
    return !_uiState.value.offlineOnlyMode &&
        repository.isNetworkAvailable() &&
        (!_uiState.value.wifiOnlyDownload || repository.isOnWifi())
}

internal fun AuraViewModel.downloadNetworkWaitReasonImpl(): String? {
    return when {
        _uiState.value.offlineOnlyMode -> "Offline-Only Mode"
        !repository.isNetworkAvailable() -> "Waiting for internet"
        _uiState.value.wifiOnlyDownload && !repository.isOnWifi() -> "Waiting for Wi-Fi"
        else -> null
    }
}

internal fun AuraViewModel.updateActiveDownloadItemImpl(key: String, transform: (ActiveDownload) -> ActiveDownload) {
    _uiState.update { state ->
        val cur = state.activeDownloads[key] ?: return@update state
        state.copy(
            activeDownloads = state.activeDownloads + (key to transform(cur))
        )
    }
}

internal suspend fun AuraViewModel.awaitDownloadNetworkOrPauseImpl(key: String) {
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

internal fun AuraViewModel.handleStorageFullGuardImpl(
    triggerKey: String?,
    freeBytes: Long,
    partialBytes: Long = 0L,
    selfJob: Job? = null,
    silentToast: Boolean = false
) {
    val safeFree = freeBytes.coerceAtLeast(0L)
    val freeText = api.formatBytes(safeFree)
    val reasonText = "Storage full ($freeText free)"
    val otherJobsToCancel = synchronized(downloadSchedulerLock) {
        val toCancel = mutableListOf<Job>()
        val iter = downloadJobs.entries.iterator()
        while (iter.hasNext()) {
            val (k, job) = iter.next()
            if (k == triggerKey && selfJob != null && job === selfJob) {
                iter.remove()
            } else {
                toCancel.add(job)
                iter.remove()
            }
        }
        toCancel
    }
    otherJobsToCancel.forEach { it.cancel() }
    retryWakeJobs.values.forEach { it.cancel() }
    retryWakeJobs.clear()
    retryCooldownUntilMs.clear()
    if (triggerKey != null) {
        pausedDownloadKeys.remove(triggerKey)
        retryAttemptByKey.remove(triggerKey)
    }
    _uiState.update { state ->
        if (state.activeDownloads.isEmpty()) {
            state.copy(isDownloadQueuePaused = true)
        } else {
            state.copy(
                isDownloadQueuePaused = true,
                playInfoCache = if (triggerKey != null) state.playInfoCache - triggerKey else state.playInfoCache,
                activeDownloads = state.activeDownloads.mapValues { (k, cur) ->
                    if (k == triggerKey) {
                        val mergedBytes = maxOf(cur.downloadedBytes, partialBytes)
                        val (safeDown, safeTotal, safePct) = AuraViewModel.reconcileDownloadProgress(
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
                            failedReason = reasonText,
                            waitingReason = null
                        )
                    } else {
                        cur.copy(
                            paused = true,
                            isActivelyDownloading = false,
                            speedBytesPerSec = 0L,
                            waitingReason = null
                        )
                    }
                }
            )
        }
    }
    syncBackgroundServiceNotification(_uiState.value)
    saveLocalOnly()
    if (!silentToast) {
        showToast("Storage full ($freeText free) · Downloads paused — clear space to resume")
    }
}

internal fun AuraViewModel.markDownloadFailedImpl(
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
    lastWorkerProgressMs.remove(key)
    val friendlyReason = AuraViewModel.formatFriendlyDownloadError(reason)
    updateActiveDownloadItem(key) { cur ->
        val mergedBytes = maxOf(cur.downloadedBytes, partialBytes)
        val (safeDown, safeTotal, safePct) = AuraViewModel.reconcileDownloadProgress(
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

internal fun AuraViewModel.pickNextRunnableDownloadsLockedImpl(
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

internal fun AuraViewModel.scheduleDownloadWorkersImpl() {
    val toLaunch = mutableListOf<Pair<ActiveDownload, Job>>()
    var triggeredStorageGuardKey: String? = null
    synchronized(downloadSchedulerLock) {
        downloadJobs.entries.removeAll { it.value.isCompleted || it.value.isCancelled }
        val availableSlots = (AuraViewModel.MAX_PARALLEL_DOWNLOADS - downloadJobs.size).coerceAtLeast(0)
        if (availableSlots <= 0) return

        val state = _uiState.value
        if (state.offlineOnlyMode) return
        val now = monotonicClockMs()
        val picks = pickNextRunnableDownloadsLockedImpl(state, availableSlots, now)
        if (picks.isEmpty()) return

        if (!repository.hasEnoughStorageForDownload()) {
            triggeredStorageGuardKey = picks.first().key
        } else {
            for (item in picks) {
                val job = createDownloadWorkerJobImpl(item)
                downloadJobs[item.key] = job
                toLaunch.add(item to job)
            }
        }
    }
    if (triggeredStorageGuardKey != null) {
        handleStorageFullGuardImpl(
            triggerKey = triggeredStorageGuardKey,
            freeBytes = repository.availableStorageBytes(),
            partialBytes = 0L,
            selfJob = null
        )
        return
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
        prefetchNextQueuedPlayInfoImpl(_uiState.value)
    }
}

internal fun AuraViewModel.prefetchNextQueuedPlayInfoImpl(state: AuraUiState) {
    if (state.isDownloadQueuePaused || !canUseDownloadNetwork()) return
    val nextItems = synchronized(downloadSchedulerLock) {
        pickNextRunnableDownloadsLockedImpl(
            state = state,
            maxToPick = AuraViewModel.MAX_PARALLEL_DOWNLOADS,
            nowMs = monotonicClockMs()
        )
    }
    for (nextItem in nextItems) {
        val nextKey = nextItem.key
        val existingCached = state.playInfoCache[nextKey]
        val existingUrl = resolveDownloadStreamUrlImpl(existingCached, pendingQualityByKey[nextKey] ?: state.downloadQuality)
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

internal fun AuraViewModel.resolveVideoCardForItemImpl(item: ActiveDownload): VideoCard {
    val cleanTitle = item.title.substringBefore(" - EP").ifBlank { item.title }
    val snap = _uiState.value
    val matched = snap.knownVideos[item.videoId]
        ?: snap.homeCatalog.firstOrNull { it.id == item.videoId }
        ?: snap.shortDramas.firstOrNull { it.id == item.videoId }
        ?: snap.animeDramas.firstOrNull { it.id == item.videoId }
    return if (matched != null) {
        val bestTitle = if (AuraViewModel.isGenericDramaTitle(matched.title) && !AuraViewModel.isGenericDramaTitle(cleanTitle)) {
            cleanTitle
        } else {
            matched.title
        }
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

internal fun AuraViewModel.createDownloadWorkerJobImpl(itemSnapshot: ActiveDownload): Job {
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
        val video = resolveVideoCardForItemImpl(itemSnapshot)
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
                awaitDownloadNetworkOrPauseImpl(key)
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
                val partial = repository.measureDirectoryBytes(File(repository.offlineMediaDir(), "${video.id}_ep$epNum"))
                handleStorageFullGuardImpl(
                    triggerKey = key,
                    freeBytes = repository.availableStorageBytes(),
                    partialBytes = partial,
                    selfJob = selfJob
                )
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
            var streamUrl = resolveDownloadStreamUrlImpl(playInfo, chosenQuality)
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
                streamUrl = resolveDownloadStreamUrlImpl(playInfo, chosenQuality)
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
                        val (safeDown, safeTotal, safePct) = AuraViewModel.reconcileDownloadProgress(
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
                                        maxRetries = AuraViewModel.MAX_AUTO_DOWNLOAD_RETRIES,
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
                if (AuraRepository.isStorageFullException(primaryErr)) {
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
                        val refreshedUrl = resolveDownloadStreamUrlImpl(refreshedInfo, chosenQuality)
                        val headersChanged = refreshedInfo.headers != initialHeaders
                        if (refreshedUrl.isNotBlank() && (refreshedUrl !in triedUrls || headersChanged || isAuthOrLinkErr)) {
                            streamUrl = refreshedUrl
                            triedUrls.add(refreshedUrl)
                            recovered = try {
                                runDownloadAttempt(refreshedUrl, refreshedInfo.headers)
                            } catch (e: Exception) {
                                if (e is CancellationException || e is AuraApiClient.DownloadSlotYieldedException) throw e
                                if (AuraRepository.isStorageFullException(e)) throw e
                                lastErr = e
                                null
                            }
                        }
                    }
                }
                if (recovered == null && canUseDownloadNetwork()) {
                    val alternates = resolveAlternateDownloadStreamUrlsImpl(playInfo, triedUrls)
                    for (altUrl in alternates) {
                        triedUrls.add(altUrl)
                        recovered = try {
                            runDownloadAttempt(altUrl, playInfo?.headers.orEmpty())
                        } catch (e: Exception) {
                            if (e is CancellationException || e is AuraApiClient.DownloadSlotYieldedException) throw e
                            if (AuraRepository.isStorageFullException(e)) throw e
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
                if (!repository.isEpisodeReferencedByOtherAccounts(video.id, epNum)) {
                    runCatching { targetDir.deleteRecursively() }
                }
                throw CorruptOfflineDownloadException("Downloaded file failed local playback verification")
            }

            var hasBundledOfflineCc = false
            val appCtxForCc = repository.appContext
            if (appCtxForCc != null) {
                // Instant (<5ms) offline copy if subtitles are already cached locally; never stall the download slot!
                hasBundledOfflineCc = VoiceSubtitleEngine.copyCachedSubtitleToOfflineDir(
                    context = appCtxForCc,
                    videoId = video.id,
                    epNum = epNum,
                    offlineEpisodeDir = targetDir
                ) || VoiceSubtitleEngine.offlineSubtitleFile(targetDir).let { it.isFile && it.length() > 12L }
            }

            val snapAfter = _uiState.value
            val latestMeta = snapAfter.activeDownloads[key]
            val finalTitle = sequenceOf(
                latestMeta?.title?.substringBefore(" - EP"),
                snapAfter.knownVideos[video.id]?.title,
                snapAfter.detailCache[video.id]?.title,
                video.title
            ).firstOrNull { !it.isNullOrBlank() && !AuraViewModel.isGenericDramaTitle(it) }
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
            currentCoroutineContext().ensureActive()
            var stillOwned = false
            _uiState.update { state ->
                val jobMatches = synchronized(downloadSchedulerLock) { downloadJobs[key] === selfJob }
                if (!jobMatches || !state.activeDownloads.containsKey(key)) {
                    state
                } else {
                    stillOwned = true
                    state.copy(
                        activeDownloads = state.activeDownloads - key,
                        offlineEpisodes = listOf(completed) + state.offlineEpisodes.filterNot {
                            it.videoId == video.id && it.epNum == epNum
                        },
                        verifiedOfflineKeys = state.verifiedOfflineKeys + (video.id to epNum)
                    )
                }
            }
            if (!stillOwned) {
                return@launch
            }
            pausedDownloadKeys.remove(key)
            pendingQualityByKey.remove(key)
            retryAttemptByKey.remove(key)
            retryCooldownUntilMs.remove(key)
            retryWakeJobs.remove(key)?.cancel()
            lastWorkerProgressMs.remove(key)
            syncBackgroundServiceNotification(_uiState.value)
            saveLocalOnly()
            // Launch permanent offline thumbnail capture/frame extraction AND parallel English CC generation
            // decoupled from the download worker slot so the next queued episode downloads at full speed simultaneously.
            if (appCtxForCc != null) {
                val st = _uiState.value
                val isOnline = repository.isNetworkAvailable()
                val allowNetForCovers = isOnline && !st.offlineOnlyMode
                val allowAi = allowNetForCovers && st.aiCcEnabled && (!st.wifiOnlyDownload || repository.isOnWifi())
                OfflineMediaPipeline.enqueuePostDownload(
                    context = appCtxForCc,
                    accountKey = repository.activeAccountKey,
                    offlineMediaRoot = repository.offlineMediaDir(),
                    episode = completed,
                    offlineEpisodeDir = targetDir,
                    allowAiGeneration = allowAi,
                    allowNetworkForCovers = allowNetForCovers
                )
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
            currentCoroutineContext().ensureActive()
            val targetDir = File(repository.offlineMediaDir(), "${video.id}_ep${epNum}")
            val isCorrupt = e is CorruptOfflineDownloadException
            if (isCorrupt && !repository.isEpisodeReferencedByOtherAccounts(video.id, epNum)) {
                runCatching { targetDir.deleteRecursively() }
            }
            val partialBytes = if (isCorrupt) 0L else repository.measureDirectoryBytes(targetDir)
            val errMsg = e.message.orEmpty()
            val isStorageErr = AuraRepository.isStorageFullException(e)
            if (isStorageErr) {
                val reportedFree = (e as? StorageFullException)?.freeBytes ?: repository.availableStorageBytes()
                handleStorageFullGuardImpl(
                    triggerKey = key,
                    freeBytes = reportedFree,
                    partialBytes = partialBytes,
                    selfJob = selfJob
                )
                return@launch
            }
            val stillOwnedAndActive = _uiState.value.activeDownloads.containsKey(key) &&
                !_uiState.value.offlineOnlyMode &&
                !_uiState.value.isDownloadQueuePaused &&
                !pausedDownloadKeys.contains(key) &&
                synchronized(downloadSchedulerLock) { selfJob == null || downloadJobs[key] === selfJob }
            if (!stillOwnedAndActive) {
                return@launch
            }
            val isPermanentMiss = errMsg.contains("HTTP 404", ignoreCase = true) ||
                errMsg.contains("HTTP 410", ignoreCase = true) ||
                errMsg.contains("Upstream returned error", ignoreCase = true)
            val allowedRetries = if (isCorrupt || isPermanentMiss) 2 else AuraViewModel.MAX_AUTO_DOWNLOAD_RETRIES
            val nextAttempt = autoRetryAttempt + 1

            if (nextAttempt <= allowedRetries) {
                retryAttemptByKey[key] = nextAttempt
                if (!canUseDownloadNetwork()) {
                    val waitMsg = downloadNetworkWaitReason() ?: "Waiting for internet"
                    updateActiveDownloadItem(key) { cur ->
                        val mergedBytes = if (partialBytes > 0L) partialBytes else cur.downloadedBytes
                        val (safeDown, safeTotal, safePct) = AuraViewModel.reconcileDownloadProgress(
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
                        val (safeDown, safeTotal, safePct) = AuraViewModel.reconcileDownloadProgress(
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
                    retryWakeJobs.remove(key)?.cancel()
                    val wakeJob = viewModelScope.launch(Dispatchers.IO, start = CoroutineStart.LAZY) {
                        val selfWake = currentCoroutineContext()[Job]
                        try {
                            delay(backoffSec * 1000L)
                            if (!_uiState.value.activeDownloads.containsKey(key) ||
                                _uiState.value.offlineOnlyMode ||
                                _uiState.value.isDownloadQueuePaused ||
                                pausedDownloadKeys.contains(key)
                            ) {
                                return@launch
                            }
                            retryCooldownUntilMs.remove(key)
                            updateActiveDownloadItem(key) { cur ->
                                if (cur.waitingReason?.startsWith("Retry", ignoreCase = true) == true) {
                                    cur.copy(waitingReason = null)
                                } else cur
                            }
                            scheduleDownloadWorkers()
                        } finally {
                            if (selfWake != null) {
                                retryWakeJobs.remove(key, selfWake)
                            }
                        }
                    }
                    retryWakeJobs[key] = wakeJob
                    wakeJob.start()
                }
            } else {
                val reason = e.message?.take(80)?.ifBlank { null } ?: "Stream unavailable"
                markDownloadFailedImpl(key, partialBytes, reason, silentQueue, selfJob)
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

internal fun AuraViewModel.retryDownloadImpl(key: String, silent: Boolean = false) {
    val item = _uiState.value.activeDownloads[key] ?: return
    if (!repository.hasEnoughStorageForDownload()) {
        val freeText = api.formatBytes(repository.availableStorageBytes())
        if (!silent) showToast("Storage full ($freeText free) · Clear cache or delete episodes to resume")
        return
    }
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
        val (safeDown, safeTotal, safePct) = AuraViewModel.reconcileDownloadProgress(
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
    _uiState.update { state ->
        val syncedDownloads = if (state.isDownloadQueuePaused) {
            state.activeDownloads.mapValues { (k, cur) ->
                if (k != key && cur.paused && !pausedDownloadKeys.contains(k)) {
                    cur.copy(paused = false, waitingReason = netWait)
                } else cur
            }
        } else state.activeDownloads
        state.copy(
            isDownloadQueuePaused = false,
            playInfoCache = state.playInfoCache - key,
            activeDownloads = syncedDownloads
        )
    }
    syncBackgroundServiceNotification(_uiState.value)
    saveLocalOnly()
    scheduleDownloadWorkers()
}

internal fun AuraViewModel.retryAllFailedDownloadsImpl(silent: Boolean = false) {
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
    if (!repository.hasEnoughStorageForDownload()) {
        val freeText = api.formatBytes(repository.availableStorageBytes())
        if (!silent) showToast("Storage full ($freeText free) · Clear cache or delete episodes to retry")
        return
    }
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
                    val (safeDown, safeTotal, safePct) = AuraViewModel.reconcileDownloadProgress(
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
                } else if (state.isDownloadQueuePaused && cur.paused && !pausedDownloadKeys.contains(k)) {
                    cur.copy(paused = false, waitingReason = netWait)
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

internal fun AuraViewModel.autoRetryFailedDownloadsOnNetworkRestoreImpl() {
    if (_uiState.value.offlineOnlyMode) return
    if (!repository.hasEnoughStorageForDownload()) return
    val failedOrWaitingKeys = _uiState.value.activeDownloads.values
        .filter { item ->
            val isStorageFail = item.failedReason?.contains("storage", ignoreCase = true) == true
            !pausedDownloadKeys.contains(item.key) &&
                !_uiState.value.isDownloadQueuePaused &&
                !isStorageFail &&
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

internal fun AuraViewModel.batchDownloadEpisodesImpl(
    video: VideoCard,
    episodes: List<Int>,
    qualityOverride: DownloadQuality? = null
) {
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
            ).firstOrNull { !it.isNullOrBlank() && !AuraViewModel.isGenericDramaTitle(it) }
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
                maxRetries = AuraViewModel.MAX_AUTO_DOWNLOAD_RETRIES,
                failedReason = null,
                isActivelyDownloading = prev?.isActivelyDownloading == true &&
                    synchronized(downloadSchedulerLock) { downloadJobs.containsKey(key) }
            )
        }
        val syncedExistingActive = if (state.isDownloadQueuePaused) {
            updatedActive.mapValuesTo(LinkedHashMap()) { (k, cur) ->
                if (cur.paused && !pausedDownloadKeys.contains(k)) {
                    cur.copy(paused = false, waitingReason = initialWaitReason)
                } else cur
            }
        } else {
            updatedActive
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
            activeDownloads = syncedExistingActive
        )
    }
    AuraAdsManager.onDownloadTriggered()
    syncBackgroundServiceNotification(_uiState.value)
    saveLocalOnly()

    val epText = if (toQueue.size == 1) "1 episode" else "${toQueue.size} episodes"
    if (initialWaitReason != null) {
        showToast("Queued $epText · $initialWaitReason")
    } else if (toQueue.size < pending.size) {
        showToast("Phone storage fits ${toQueue.size} of ${pending.size} selected · Queued ${toQueue.size}")
    } else if (toQueue.size == 1) {
        showToast("Queued 1 episode")
    } else {
        showToast("Queued $epText (2 parallel downloads)")
    }
    scheduleDownloadWorkers()
}

internal fun AuraViewModel.resumeQueueFromNotificationImpl() {
    if (!repository.hasEnoughStorageForDownload()) {
        val freeText = api.formatBytes(repository.availableStorageBytes())
        repository.appContext?.let { com.aurastream.app.data.DownloadForegroundService.detachIfIdle(it) }
        showToast("Storage full ($freeText free) · Free up space before resuming")
        return
    }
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

internal fun AuraViewModel.togglePauseAllDownloadsImpl() {
    val nextPaused = !_uiState.value.isDownloadQueuePaused
    if (!nextPaused && !repository.hasEnoughStorageForDownload()) {
        val freeText = api.formatBytes(repository.availableStorageBytes())
        showToast("Storage full ($freeText free) · Clear cache or delete episodes to resume")
        return
    }
    if (nextPaused) {
        val runningJobs = synchronized(downloadSchedulerLock) {
            downloadJobs.values.toList().also { downloadJobs.clear() }
        }
        runningJobs.forEach { it.cancel() }
        retryWakeJobs.values.forEach { it.cancel() }
        retryWakeJobs.clear()
        lastWorkerProgressMs.clear()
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

internal fun AuraViewModel.togglePauseDownloadImpl(key: String) {
    val existingItem = _uiState.value.activeDownloads[key] ?: return
    if (existingItem.failedReason != null) {
        retryDownload(key)
        return
    }
    val wasGloballyPaused = _uiState.value.isDownloadQueuePaused
    val currentlyPaused = pausedDownloadKeys.contains(key) || wasGloballyPaused || existingItem.paused
    if (currentlyPaused) {
        if (!repository.hasEnoughStorageForDownload()) {
            val freeText = api.formatBytes(repository.availableStorageBytes())
            showToast("Storage full ($freeText free) · Clear cache or delete episodes to resume")
            return
        }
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
        lastWorkerProgressMs.remove(key)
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

internal fun AuraViewModel.cancelActiveDownloadImpl(key: String) {
    val activeItem = _uiState.value.activeDownloads[key]
    val cancelledJob = synchronized(downloadSchedulerLock) { downloadJobs.remove(key) }?.also { it.cancel() }
    pausedDownloadKeys.remove(key)
    pendingQualityByKey.remove(key)
    autoQueuedNextKeys.remove(key)
    retryAttemptByKey.remove(key)
    retryCooldownUntilMs.remove(key)
    retryWakeJobs.remove(key)?.cancel()
    lastWorkerProgressMs.remove(key)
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
                if (!stillActiveOrSaved &&
                    !repository.isEpisodeReferencedByOtherAccounts(activeItem.videoId, activeItem.epNum)
                ) {
                    runCatching { targetDir.deleteRecursively() }
                }
            }
        }
    }
    showToast("Download cancelled")
}

internal fun AuraViewModel.cancelAllActiveDownloadsImpl() {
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
    lastWorkerProgressMs.clear()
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
            if (!stillActiveOrSaved &&
                !repository.isEpisodeReferencedByOtherAccounts(item.videoId, item.epNum)
            ) {
                runCatching {
                    File(baseDir, "${item.videoId}_ep${item.epNum}").deleteRecursively()
                }
            }
        }
    }
    showToast("All queued downloads cancelled")
}

internal fun AuraViewModel.isEpisodeActiveOrSavedImpl(videoId: Int, epNum: Int): Boolean {
    val state = _uiState.value
    val key = "$videoId:$epNum"
    return state.activeDownloads.containsKey(key) ||
        synchronized(downloadSchedulerLock) { downloadJobs.containsKey(key) } ||
        state.offlineEpisodes.any { it.videoId == videoId && it.epNum == epNum }
}

internal fun AuraViewModel.cancelOfflineSubtitleJobsImpl(keys: Set<String>): List<Job> {
    val cancelled = mutableListOf<Job>()
    synchronized(subtitleJobsLock) {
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
    }
    return cancelled
}

internal fun AuraViewModel.deleteOfflineEpisodeImpl(videoId: Int, epNum: Int, silent: Boolean = false) {
    val strKey = "$videoId:$epNum"
    autoQueuedNextKeys.remove(strKey)
    val cancelledBatchJob = batchOfflineCcJob
    batchOfflineCcJob = null
    cancelledBatchJob?.cancel()
    OfflineMediaPipeline.cancelForKeys(setOf(strKey))
    VoiceSubtitleEngine.cancelInFlightGeneration(videoId, epNum, "Offline episode deleted")
    val cancelledCcJobs = cancelOfflineSubtitleJobsImpl(setOf(strKey))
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
            cancelledBatchJob?.join()
            cancelledCcJobs.forEach { it.join() }
        }
        if (!isEpisodeActiveOrSavedImpl(videoId, epNum) &&
            !repository.isEpisodeReferencedByOtherAccounts(videoId, epNum)
        ) {
            runCatching { targetDir.deleteRecursively() }
        }
        if (appCtx != null) computeAndPublishCacheBreakdown(appCtx)
    }
    saveLocalOnly()
    if (!silent) {
        showToast("Removed Episode $epNum from download folder")
    }
}

internal fun AuraViewModel.deleteOfflineSeriesImpl(videoId: Int) {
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
            lastWorkerProgressMs.remove(key)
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
    val cancelledBatchJob = batchOfflineCcJob
    batchOfflineCcJob = null
    cancelledBatchJob?.cancel()
    OfflineMediaPipeline.cancelForKeys(toDeleteKeys)
    toDeleteEps.forEach { epNum ->
        VoiceSubtitleEngine.cancelInFlightGeneration(videoId, epNum, "Offline series deleted")
    }
    val cancelledCcJobs = cancelOfflineSubtitleJobsImpl(toDeleteKeys)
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
            cancelledBatchJob?.join()
            cancelledCcJobs.forEach { it.join() }
        }
        toDeleteEps.forEach { epNum ->
            if (!isEpisodeActiveOrSavedImpl(videoId, epNum) &&
                !repository.isEpisodeReferencedByOtherAccounts(videoId, epNum)
            ) {
                runCatching { File(baseDir, "${videoId}_ep$epNum").deleteRecursively() }
            }
        }
        if (!repository.isSeriesReferencedByOtherAccounts(videoId)) {
            OfflineMediaPipeline.deleteSeriesCover(baseDir, videoId)
        }
        if (appCtx != null) computeAndPublishCacheBreakdown(appCtx)
    }
    syncBackgroundServiceNotification(_uiState.value)
    saveLocalOnly()
    scheduleDownloadWorkers()
    showToast("Series deleted from offline storage")
}

internal fun AuraViewModel.clearAllOfflineDownloadsImpl() {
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
    OfflineMediaPipeline.cancelAll()
    val cancelledCcJobs = cancelOfflineSubtitleJobsImpl(offlineKeys)
    offlineSnapshot.forEach { ep ->
        VoiceSubtitleEngine.cancelInFlightGeneration(ep.videoId, ep.epNum, "Offline downloads cleared")
        VoiceSubtitleEngine.evictFromMemory(ep.videoId, ep.epNum)
    }
    offlineBundleTracks.forEach { track ->
        VoiceSubtitleEngine.cancelInFlightGeneration(track.videoId, track.epNum, "Offline downloads cleared")
        VoiceSubtitleEngine.evictFromMemory(track.videoId, track.epNum)
    }
    pausedDownloadKeys.clear()
    pendingQualityByKey.clear()
    autoQueuedNextKeys.clear()
    retryAttemptByKey.clear()
    retryCooldownUntilMs.clear()
    retryWakeJobs.values.forEach { it.cancel() }
    retryWakeJobs.clear()
    lastWorkerProgressMs.clear()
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
        val otherAccountKeys = repository.collectOfflineAndPendingKeysAcrossAllAccounts(
            excludeCurrentAccount = true
        )
        runCatching {
            baseDir.listFiles()?.forEach { entry ->
                if (entry.isDirectory && entry.name == "covers") return@forEach
                val parts = entry.name.split("_ep")
                val vId = parts.getOrNull(0)?.toIntOrNull()
                val epNum = parts.getOrNull(1)?.toIntOrNull()
                val preserve = vId != null && epNum != null && (
                    isEpisodeActiveOrSavedImpl(vId, epNum) ||
                        "$vId:$epNum" in otherAccountKeys
                    )
                if (!preserve) {
                    runCatching { entry.deleteRecursively() }
                }
            }
        }
        if (otherAccountKeys.isEmpty()) {
            OfflineMediaPipeline.clearAllCovers(baseDir)
        }
        if (appCtx != null) computeAndPublishCacheBreakdown(appCtx)
    }
    syncBackgroundServiceNotification(_uiState.value)
    saveLocalOnly()
    showToast("All offline downloads cleared")
}
