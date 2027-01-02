package com.aurastream.app.data

import android.content.Context
import android.os.Process
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.firstOrNull
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Process-scoped background download continuation engine.
 *
 * When MainActivity / AuraViewModel is destroyed (e.g., user closes or swipes AuraStream from
 * Recents while offline downloads are running), AuraViewModel hands active unpaused downloads off
 * to this singleton runner instead of killing workers or stopping DownloadForegroundService.
 *
 * Runs with full unthrottled parallelism (isLivePlaybackActive = false), full Storage-Full Guard,
 * interactive Pause / Resume / Cancel notification command handling, and durable vault commits on
 * every completed episode. When the user reopens AuraStream, AuraViewModel reclaims the queue
 * seamlessly with zero lost progress.
 *
 * This App Created by AAA. All rights reserved.
 */
data class ReclaimedDownloadState(
    val activeDownloads: Map<String, ActiveDownload>,
    val qualities: Map<String, DownloadQuality>,
    val playInfoCache: Map<String, PlayInfo>,
    val queuePaused: Boolean,
    val recentlyCompleted: List<OfflineEpisode> = emptyList()
)

object BackgroundDownloadRunner {

    private const val MAX_PARALLEL_BACKGROUND_DOWNLOADS = 2
    private const val NOTIFICATION_THROTTLE_MS = 900L

    private val runnerScope = CoroutineScope(
        SupervisorJob() +
            Dispatchers.IO +
            kotlinx.coroutines.CoroutineExceptionHandler { _, t ->
                android.util.Log.w("BackgroundDownloadRunner", "Background download worker failed: ${t.message}")
            }
    )
    private val stateLock = Any()
    private val vaultMutex = Mutex()
    private val runnerEpoch = java.util.concurrent.atomic.AtomicLong(0L)
    private val cancelEpoch = java.util.concurrent.atomic.AtomicLong(0L)
    private val pendingCompletedByAccount = HashMap<String, MutableList<OfflineEpisode>>()
    private val networkWakeFlow = MutableSharedFlow<Unit>(extraBufferCapacity = 8)

    @Volatile
    private var appContext: Context? = null

    @Volatile
    private var activeAccountKey: String = "default"

    @Volatile
    private var wifiOnly: Boolean = false

    @Volatile
    private var defaultQuality: DownloadQuality = DownloadQuality.HEVC

    @Volatile
    private var queuePaused: Boolean = false

    @Volatile
    private var commandCollectorJob: Job? = null

    @Volatile
    private var networkObserverJob: Job? = null

    @Volatile
    private var lastNotificationSyncMs: Long = 0L

    private val activeItems = ConcurrentHashMap<String, ActiveDownload>()
    private val qualityByKey = ConcurrentHashMap<String, DownloadQuality>()
    private val cachedPlayInfoByKey = ConcurrentHashMap<String, PlayInfo>()
    private val workerJobs = ConcurrentHashMap<String, Job>()
    private val isTakingOver = AtomicBoolean(false)

    fun hasActiveTasks(): Boolean {
        synchronized(stateLock) {
            return activeItems.values.any { !it.paused && it.failedReason == null } && !queuePaused
        }
    }

    /**
     * Returns true whenever BackgroundDownloadRunner holds any queued, active, paused, or failed
     * download items (e.g., so tapping Resume/Retry on a paused notification wakes the runner).
     */
    fun hasManagedTasks(): Boolean {
        synchronized(stateLock) {
            return activeItems.isNotEmpty()
        }
    }

    fun isRunningForAccount(accountKey: String): Boolean {
        synchronized(stateLock) {
            return activeAccountKey == accountKey && activeItems.isNotEmpty()
        }
    }

    internal fun activeSnapshotForTesting(): Map<String, ActiveDownload> = HashMap(activeItems)

    /**
     * Takes over active unpaused downloads when AuraViewModel is cleared so exiting or swiping
     * the app away from Recents never stops or throttles active offline downloads.
     */
    fun takeOver(
        context: Context,
        accountKey: String,
        downloads: Map<String, ActiveDownload>,
        qualities: Map<String, DownloadQuality>,
        playInfoCache: Map<String, PlayInfo>,
        wifiOnlyDownload: Boolean,
        fallbackQuality: DownloadQuality
    ): Boolean {
        val runnable = downloads.filterValues {
            !it.paused &&
                it.failedReason == null &&
                it.waitingReason?.startsWith("Offline-Only", ignoreCase = true) != true
        }
        if (runnable.isEmpty()) return false

        val ctx = context.applicationContext
        val previousJobs: List<Job>
        synchronized(stateLock) {
            runnerEpoch.incrementAndGet()
            previousJobs = workerJobs.values.toList()
            workerJobs.clear()
            activeItems.clear()
            qualityByKey.clear()
            cachedPlayInfoByKey.clear()

            appContext = ctx
            activeAccountKey = accountKey
            wifiOnly = wifiOnlyDownload
            defaultQuality = fallbackQuality
            queuePaused = false
            lastNotificationSyncMs = 0L

            downloads.forEach { (k, v) ->
                activeItems[k] = v.copy(isActivelyDownloading = false, speedBytesPerSec = 0L)
            }
            qualities.forEach { (k, q) -> qualityByKey[k] = q }
            playInfoCache.forEach { (k, info) ->
                if (downloads.containsKey(k)) {
                    cachedPlayInfoByKey[k] = info
                }
            }
        }
        previousJobs.forEach { it.cancel() }

        // Background downloads are no longer competing with foreground video playback:
        // unlock full HLS worker permits (8) and parallel MP4 range parts (6).
        AuraApiClient.isLivePlaybackActive = false
        isTakingOver.set(true)
        DownloadForegroundService.clearForegroundStartCooldown()
        ensureCommandCollector()
        ensureNetworkObserver(ctx)
        syncNotification(force = true)
        scheduleNextWorkers()
        return true
    }

    /**
     * Called by AuraViewModel during initialization when the user reopens the app.
     * Atomically captures live background progress/qualities/PlayInfo and invalidates the
     * background runner epoch so no delayed async persist can overwrite newer ViewModel state.
     */
    fun reclaimForViewModel(accountKey: String): ReclaimedDownloadState? {
        val jobsToCancel: List<Job>
        val collectorToCancel: Job?
        val netObserverToCancel: Job?
        val reclaimed: ReclaimedDownloadState?
        val switchedFromOtherAccount: Boolean
        synchronized(stateLock) {
            val pendingCompleted = pendingCompletedByAccount[accountKey]?.toList().orEmpty()
            switchedFromOtherAccount = activeAccountKey != accountKey &&
                (activeItems.isNotEmpty() || workerJobs.isNotEmpty())
            if (activeAccountKey != accountKey && activeItems.isEmpty() && workerJobs.isEmpty() && pendingCompleted.isEmpty()) {
                return null
            }
            runnerEpoch.incrementAndGet()
            reclaimed = if ((activeAccountKey == accountKey && activeItems.isNotEmpty()) || pendingCompleted.isNotEmpty()) {
                ReclaimedDownloadState(
                    activeDownloads = if (activeAccountKey == accountKey) {
                        activeItems.mapValues { (_, v) ->
                            v.copy(isActivelyDownloading = false, speedBytesPerSec = 0L)
                        }
                    } else {
                        emptyMap()
                    },
                    qualities = if (activeAccountKey == accountKey) HashMap(qualityByKey) else emptyMap(),
                    playInfoCache = if (activeAccountKey == accountKey) HashMap(cachedPlayInfoByKey) else emptyMap(),
                    queuePaused = queuePaused,
                    recentlyCompleted = pendingCompleted
                )
            } else {
                null
            }
            jobsToCancel = workerJobs.values.toList()
            workerJobs.clear()
            activeItems.clear()
            qualityByKey.clear()
            cachedPlayInfoByKey.clear()
            pendingCompletedByAccount.remove(accountKey)
            queuePaused = false
            collectorToCancel = commandCollectorJob
            commandCollectorJob = null
            netObserverToCancel = networkObserverJob
            networkObserverJob = null
        }
        isTakingOver.set(false)
        collectorToCancel?.cancel()
        netObserverToCancel?.cancel()
        jobsToCancel.forEach { it.cancel() }
        if (switchedFromOtherAccount) {
            appContext?.let { DownloadForegroundService.sync(it, emptyMap()) }
        }
        return reclaimed
    }

    /**
     * Stops all background continuation downloads (e.g., on explicit sign-out or notification Cancel).
     */
    fun stopAll(context: Context? = null): List<Job> {
        val ctx = context?.applicationContext ?: appContext
        val jobsToCancel: List<Job>
        val collectorToCancel: Job?
        val netObserverToCancel: Job?
        synchronized(stateLock) {
            runnerEpoch.incrementAndGet()
            cancelEpoch.incrementAndGet()
            jobsToCancel = workerJobs.values.toList()
            workerJobs.clear()
            activeItems.clear()
            qualityByKey.clear()
            cachedPlayInfoByKey.clear()
            pendingCompletedByAccount.clear()
            queuePaused = false
            collectorToCancel = commandCollectorJob
            commandCollectorJob = null
            netObserverToCancel = networkObserverJob
            networkObserverJob = null
        }
        isTakingOver.set(false)
        collectorToCancel?.cancel()
        netObserverToCancel?.cancel()
        jobsToCancel.forEach { it.cancel() }
        if (ctx != null) {
            DownloadForegroundService.sync(ctx, emptyMap())
        }
        return jobsToCancel
    }

    private fun ensureCommandCollector() {
        synchronized(stateLock) {
            if (commandCollectorJob?.isActive == true) return
            commandCollectorJob = runnerScope.launch {
                DownloadForegroundService.commands.collect { command ->
                    if (!isTakingOver.get()) return@collect
                    when (command) {
                        DownloadNotificationCommand.PAUSE_ALL -> pauseAllFromNotification()
                        DownloadNotificationCommand.RESUME_ALL -> resumeAllFromNotification()
                        DownloadNotificationCommand.CANCEL_ALL -> cancelAllFromNotification()
                    }
                }
            }
        }
    }

    private fun ensureNetworkObserver(ctx: Context) {
        synchronized(stateLock) {
            if (networkObserverJob?.isActive == true) return
            val repo = AuraRepository(ctx.applicationContext, accountKey = activeAccountKey)
            networkObserverJob = runnerScope.launch {
                repo.observeNetworkConnectivity().collect { status ->
                    if (!isTakingOver.get()) return@collect
                    if (status.isConnected && (!wifiOnly || status.isWifi)) {
                        var revivedAny = false
                        synchronized(stateLock) {
                            if (!queuePaused) {
                                activeItems.keys.toList().forEach { k ->
                                    activeItems[k]?.let { cur ->
                                        val failed = cur.failedReason
                                        if (failed != null && !failed.contains("Storage full", ignoreCase = true)) {
                                            activeItems[k] = cur.copy(failedReason = null, waitingReason = null)
                                            revivedAny = true
                                        }
                                    }
                                }
                            }
                        }
                        networkWakeFlow.tryEmit(Unit)
                        if (revivedAny) {
                            persistQueueStateAsync(completedEpisode = null)
                            syncNotification(force = true)
                            scheduleNextWorkers()
                        }
                    }
                }
            }
        }
    }

    private fun pauseAllFromNotification() {
        val jobsToCancel: List<Job>
        synchronized(stateLock) {
            queuePaused = true
            jobsToCancel = workerJobs.values.toList()
            workerJobs.clear()
            activeItems.keys.toList().forEach { k ->
                activeItems[k]?.let { cur ->
                    activeItems[k] = cur.copy(
                        paused = true,
                        isActivelyDownloading = false,
                        speedBytesPerSec = 0L,
                        waitingReason = null
                    )
                }
            }
        }
        jobsToCancel.forEach { it.cancel() }
        persistQueueStateAsync(completedEpisode = null)
        syncNotification(force = true)
    }

    private fun resumeAllFromNotification() {
        val ctx = appContext ?: return
        if (AuraApiClient.offlineOnlyMode || AuraRepository.isActiveAccountOfflineOnly(ctx, activeAccountKey)) {
            DownloadForegroundService.detachIfIdle(ctx)
            syncNotification(force = true)
            return
        }
        val repo = AuraRepository(ctx, accountKey = activeAccountKey)
        if (!repo.hasEnoughStorageForDownload()) {
            DownloadForegroundService.detachIfIdle(ctx)
            syncNotification(force = true)
            return
        }
        synchronized(stateLock) {
            queuePaused = false
            activeItems.keys.toList().forEach { k ->
                activeItems[k]?.let { cur ->
                    activeItems[k] = cur.copy(
                        paused = false,
                        failedReason = null,
                        waitingReason = null
                    )
                }
            }
        }
        persistQueueStateAsync(completedEpisode = null)
        syncNotification(force = true)
        scheduleNextWorkers()
    }

    private fun cancelAllFromNotification() {
        val ctx = appContext
        val account = activeAccountKey
        val itemsToDelete = synchronized(stateLock) { activeItems.values.toList() }
        val cancelledJobs = stopAll(ctx)
        val stopEpoch = runnerEpoch.get()
        if (ctx != null) {
            runnerScope.launch {
                withTimeoutOrNull(1_500L) {
                    cancelledJobs.forEach { it.join() }
                }
                vaultMutex.withLock {
                    runCatching {
                        val repo = AuraRepository(ctx, accountKey = account)
                        val baseDir = repo.offlineMediaDir()
                        val vault = repo.loadVaultState(verifyOfflineFiles = false, applyApiConfig = false)
                        val savedKeys = vault.offlineEpisodes.map { it.videoId to it.epNum }.toSet()
                        val activeKeysNow = synchronized(stateLock) {
                            activeItems.values.map { it.videoId to it.epNum }.toSet()
                        }
                        val cancelledEpKeys = itemsToDelete.map { it.videoId to it.epNum }.toSet()
                        itemsToDelete.forEach { item ->
                            val epKey = item.videoId to item.epNum
                            if (epKey !in savedKeys &&
                                epKey !in activeKeysNow &&
                                !repo.isEpisodeReferencedByOtherAccounts(item.videoId, item.epNum)
                            ) {
                                runCatching { File(baseDir, "${item.videoId}_ep${item.epNum}").deleteRecursively() }
                            }
                        }
                        if (runnerEpoch.get() == stopEpoch) {
                            repo.updateVaultStateAtomic(verifyOfflineFiles = false, commitNow = true) { current ->
                                current.copy(
                                    pendingDownloads = current.pendingDownloads.filterNot {
                                        (it.videoId to it.epNum) in cancelledEpKeys
                                    }
                                )
                            }
                        }
                    }
                }
            }
        }
    }

    private fun scheduleNextWorkers() {
        val ctx = appContext ?: return
        val repo = AuraRepository(ctx, accountKey = activeAccountKey)
        val toStart = mutableListOf<Pair<ActiveDownload, Job>>()
        synchronized(stateLock) {
            if (queuePaused) return
            workerJobs.entries.removeAll { it.value.isCompleted || it.value.isCancelled }
            val slots = (MAX_PARALLEL_BACKGROUND_DOWNLOADS - workerJobs.size).coerceAtLeast(0)
            if (slots <= 0) return

            val candidates = activeItems.values
                .filter {
                    !it.paused &&
                        it.failedReason == null &&
                        it.waitingReason?.startsWith("Offline-Only", ignoreCase = true) != true &&
                        !workerJobs.containsKey(it.key)
                }
                .sortedWith(compareBy<ActiveDownload> { it.videoId }.thenBy { it.epNum })
                .take(slots)

            if (candidates.isEmpty()) {
                return
            }

            if (!repo.hasEnoughStorageForDownload()) {
                queuePaused = true
                val freeText = AuraApiClient.formatBytes(repo.availableStorageBytes())
                val firstKey = candidates.first().key
                activeItems.keys.toList().forEach { k ->
                    activeItems[k]?.let { cur ->
                        activeItems[k] = cur.copy(
                            paused = true,
                            isActivelyDownloading = false,
                            speedBytesPerSec = 0L,
                            failedReason = if (k == firstKey) "Storage full ($freeText free)" else cur.failedReason,
                            waitingReason = null
                        )
                    }
                }
                persistQueueStateAsync(completedEpisode = null)
                syncNotification(force = true)
                return
            }

            for (item in candidates) {
                val job = launchWorkerLocked(ctx, repo, item)
                workerJobs[item.key] = job
                activeItems[item.key]?.let { cur ->
                    activeItems[item.key] = cur.copy(
                        isActivelyDownloading = true,
                        paused = false,
                        failedReason = null,
                        waitingReason = null
                    )
                }
                toStart.add(item to job)
            }
        }

        if (toStart.isNotEmpty()) {
            syncNotification(force = true)
            toStart.forEach { (_, job) -> job.start() }
        }
    }

    private fun launchWorkerLocked(
        ctx: Context,
        repo: AuraRepository,
        item: ActiveDownload
    ): Job = runnerScope.launch(start = kotlinx.coroutines.CoroutineStart.LAZY) {
        val selfJob = kotlinx.coroutines.currentCoroutineContext()[Job]
        val workerEpoch = runnerEpoch.get()
        val workerCancelEpoch = cancelEpoch.get()
        val workerAccountKey = repo.activeAccountKey
        val key = item.key
        val chosenQuality = qualityByKey[key] ?: defaultQuality
        val qualityLabel = when (chosenQuality) {
            DownloadQuality.HEVC -> "HEVC HD"
            DownloadQuality.STANDARD -> "Standard HD"
            DownloadQuality.AUTO -> if (AuraApiClient.preferHevc) "Auto (HEVC)" else "Auto HD"
        }
        try {
            if (!repo.hasEnoughStorageForDownload()) {
                throw StorageFullException(
                    freeBytes = repo.availableStorageBytes(),
                    requiredBytes = AuraRepository.MIN_FREE_STORAGE_RESERVE_BYTES,
                    message = "Storage full (${AuraApiClient.formatBytes(repo.availableStorageBytes())} free)"
                )
            }
            val targetDir = File(repo.offlineMediaDir(), "${item.videoId}_ep${item.epNum}")
            val canUseNet: () -> Boolean = {
                repo.refreshNetworkStatusNow()
                repo.isNetworkAvailable() && (!wifiOnly || repo.isOnWifi())
            }
            val netWaitReason: () -> String? = {
                repo.refreshNetworkStatusNow()
                when {
                    !repo.isNetworkAvailable() -> "Waiting for internet"
                    wifiOnly && !repo.isOnWifi() -> "Waiting for Wi-Fi"
                    else -> null
                }
            }
            val isRetryAttempt = (activeItems[key]?.retryCount ?: item.retryCount) > 0
            val cached = if (isRetryAttempt) {
                cachedPlayInfoByKey.remove(key)
                null
            } else {
                cachedPlayInfoByKey[key]
            }
            if (cached == null) {
                var lastPostedWaitReason: String? = null
                while (!canUseNet()) {
                    currentCoroutineContext().ensureActive()
                    if (!isTakingOver.get()) throw AuraApiClient.DownloadSlotYieldedException()
                    if (queuePaused || activeItems[key]?.paused == true) {
                        throw CancellationException("Download paused")
                    }
                    val reason = netWaitReason() ?: "Waiting for internet"
                    if (reason != lastPostedWaitReason) {
                        lastPostedWaitReason = reason
                        synchronized(stateLock) {
                            activeItems[key]?.let { cur ->
                                activeItems[key] = cur.copy(
                                    waitingReason = reason,
                                    speedBytesPerSec = 0L,
                                    isActivelyDownloading = false
                                )
                            }
                        }
                        syncNotification(force = true)
                    }
                    withTimeoutOrNull(3_000L) { networkWakeFlow.firstOrNull() }
                }
            }
            var playInfo = cached ?: AuraApiClient.fetchPlayInfo(item.videoId, item.epNum, forceRefresh = isRetryAttempt)
                ?.also { cachedPlayInfoByKey[key] = it }
                ?: throw IllegalStateException("Episode stream unavailable")
            var primaryUrl = resolveStreamUrl(playInfo, chosenQuality)
            if ((primaryUrl.isBlank() || AuraApiClient.isSignedUrlLikelyExpired(primaryUrl)) && cached != null && canUseNet()) {
                cachedPlayInfoByKey.remove(key)
                val refreshed = AuraApiClient.fetchPlayInfo(item.videoId, item.epNum, forceRefresh = true)
                if (refreshed != null) {
                    playInfo = refreshed
                    cachedPlayInfoByKey[key] = refreshed
                    primaryUrl = resolveStreamUrl(refreshed, chosenQuality)
                }
            }
            if (primaryUrl.isBlank()) throw IllegalStateException("Episode stream URL missing")

            suspend fun runBackgroundAttempt(url: String, headers: Map<String, String>): Pair<File, Long> {
                return AuraApiClient.downloadEpisodeMedia(
                    streamUrl = url,
                    headers = headers,
                    targetDir = targetDir,
                    appContext = ctx,
                    isPaused = { queuePaused || activeItems[key]?.paused == true },
                    shouldYieldSlot = { !isTakingOver.get() },
                    canUseNetwork = canUseNet,
                    networkWaitReason = netWaitReason,
                    waitSignal = networkWakeFlow,
                    onWaitingChanged = { reason ->
                        synchronized(stateLock) {
                            activeItems[key]?.let { cur ->
                                activeItems[key] = cur.copy(
                                    waitingReason = reason,
                                    speedBytesPerSec = if (reason != null) 0L else cur.speedBytesPerSec
                                )
                            }
                        }
                        syncNotification(force = true)
                    },
                    onProgress = { downloaded, total, percent, speed ->
                        synchronized(stateLock) {
                            activeItems[key]?.let { cur ->
                                activeItems[key] = cur.copy(
                                    downloadedBytes = downloaded,
                                    totalBytes = total.coerceAtLeast(downloaded),
                                    progressPercent = percent.coerceIn(0, 99),
                                    speedBytesPerSec = speed.coerceAtLeast(0L),
                                    isActivelyDownloading = true,
                                    waitingReason = null
                                )
                            }
                        }
                        syncNotification(force = false)
                    }
                )
            }

            val initialHeaders = playInfo.headers
            val (savedFile, totalBytes) = try {
                runBackgroundAttempt(primaryUrl, initialHeaders)
            } catch (primaryErr: Exception) {
                if (primaryErr is CancellationException ||
                    primaryErr is AuraApiClient.DownloadSlotYieldedException ||
                    AuraRepository.isStorageFullException(primaryErr)
                ) {
                    throw primaryErr
                }
                val triedUrls = linkedSetOf(primaryUrl)
                var lastErr: Exception = primaryErr
                var recovered: Pair<File, Long>? = null
                cachedPlayInfoByKey.remove(key)

                if (canUseNet()) {
                    val refreshedInfo = AuraApiClient.fetchPlayInfo(item.videoId, item.epNum, forceRefresh = true)
                    if (refreshedInfo != null) {
                        playInfo = refreshedInfo
                        cachedPlayInfoByKey[key] = refreshedInfo
                        val refreshedUrl = resolveStreamUrl(refreshedInfo, chosenQuality)
                        if (refreshedUrl.isNotBlank() && (refreshedUrl !in triedUrls || refreshedInfo.headers != initialHeaders)) {
                            triedUrls.add(refreshedUrl)
                            recovered = try {
                                runBackgroundAttempt(refreshedUrl, refreshedInfo.headers)
                            } catch (e: Exception) {
                                if (e is CancellationException ||
                                    e is AuraApiClient.DownloadSlotYieldedException ||
                                    AuraRepository.isStorageFullException(e)
                                ) {
                                    throw e
                                }
                                lastErr = e
                                null
                            }
                        }
                    }
                }
                if (recovered == null && canUseNet()) {
                    val alternates = resolveAlternateStreamUrls(playInfo, triedUrls)
                    for (altUrl in alternates) {
                        triedUrls.add(altUrl)
                        recovered = try {
                            runBackgroundAttempt(altUrl, playInfo.headers)
                        } catch (e: Exception) {
                            if (e is CancellationException ||
                                e is AuraApiClient.DownloadSlotYieldedException ||
                                AuraRepository.isStorageFullException(e)
                            ) {
                                throw e
                            }
                            lastErr = e
                            null
                        }
                        if (recovered != null) break
                    }
                }
                recovered ?: throw lastErr
            }

            val finalUri = "file://${savedFile.absolutePath}"
            if (!AuraRepository.isOfflineMediaPlayable(finalUri)) {
                if (!repo.isEpisodeReferencedByOtherAccounts(item.videoId, item.epNum)) {
                    runCatching { targetDir.deleteRecursively() }
                }
                throw IllegalStateException("Downloaded episode file failed verification")
            }

            val hasInstantCachedCc = runCatching {
                VoiceSubtitleEngine.copyCachedSubtitleToOfflineDir(
                    context = ctx,
                    videoId = item.videoId,
                    epNum = item.epNum,
                    offlineEpisodeDir = targetDir
                ) || VoiceSubtitleEngine.offlineSubtitleFile(targetDir).let { it.isFile && it.length() > 12L }
            }.getOrDefault(false)

            val cleanTitle = item.title.substringBefore(" - EP").ifBlank { item.title }
            val completed = OfflineEpisode(
                videoId = item.videoId,
                epNum = item.epNum,
                title = cleanTitle,
                epTitle = "Episode ${item.epNum}",
                cover = item.cover,
                videoUrl = finalUri,
                sizeBytes = totalBytes.coerceAtLeast(savedFile.length()),
                quality = qualityLabel,
                downloadedAt = System.currentTimeMillis(),
                hasOfflineSubtitles = hasInstantCachedCc
            )
            val completionAccountKey = workerAccountKey
            val abortedByCancel = cancelEpoch.get() != workerCancelEpoch
            if (abortedByCancel) {
                throw CancellationException("Download cancelled before completion commit")
            }
            val stillSameEpochOnComplete = synchronized(stateLock) {
                if (cancelEpoch.get() != workerCancelEpoch) {
                    return@synchronized false
                }
                pendingCompletedByAccount.getOrPut(completionAccountKey) { mutableListOf() }.add(completed)
                val sameEpoch = runnerEpoch.get() == workerEpoch
                if (sameEpoch) {
                    activeItems.remove(key)
                    qualityByKey.remove(key)
                    cachedPlayInfoByKey.remove(key)
                    if (selfJob != null) workerJobs.remove(key, selfJob) else workerJobs.remove(key)
                }
                sameEpoch
            }
            if (!stillSameEpochOnComplete) {
                // ViewModel already reclaimed this session; skip out-of-band disk & post-download commit so we don't race.
                synchronized(stateLock) {
                    val list = pendingCompletedByAccount[completionAccountKey]
                    if (list != null) {
                        list.removeAll { it.videoId == completed.videoId && it.epNum == completed.epNum }
                        if (list.isEmpty()) pendingCompletedByAccount.remove(completionAccountKey)
                    }
                }
                return@launch
            }
            try {
                if (cancelEpoch.get() != workerCancelEpoch) {
                    throw CancellationException("Download cancelled before disk commit")
                }
                kotlinx.coroutines.withContext(kotlinx.coroutines.NonCancellable) {
                    persistQueueStateBlocking(
                        completedEpisode = completed,
                        targetAccountKey = workerAccountKey,
                        expectedEpoch = workerEpoch
                    )
                }
            } finally {
                synchronized(stateLock) {
                    val list = pendingCompletedByAccount[completionAccountKey]
                    if (list != null) {
                        list.removeAll { it.videoId == completed.videoId && it.epNum == completed.epNum }
                        if (list.isEmpty()) pendingCompletedByAccount.remove(completionAccountKey)
                    }
                }
            }
            // Run permanent local thumbnail extraction AND parallel offline English CC generation
            // completely off the download worker slot so the next queued episode starts immediately.
            val persisted = runCatching { repo.loadVaultState(verifyOfflineFiles = false, applyApiConfig = false) }.getOrNull()
            val offlineOnly = persisted?.offlineOnlyMode == true
            val effectiveWifiOnly = persisted?.wifiOnlyDownload ?: wifiOnly
            val isOnline = runCatching {
                repo.refreshNetworkStatusNow()
                repo.isNetworkAvailable()
            }.getOrDefault(false)
            val allowCovers = isOnline && !offlineOnly
            val allowAi = allowCovers && (persisted?.aiCcEnabled != false) && (!effectiveWifiOnly || repo.isOnWifi())
            OfflineMediaPipeline.enqueuePostDownload(
                context = ctx,
                accountKey = workerAccountKey,
                offlineMediaRoot = repo.offlineMediaDir(),
                episode = completed,
                offlineEpisodeDir = targetDir,
                allowAiGeneration = allowAi,
                allowNetworkForCovers = allowCovers
            )
            if (stillSameEpochOnComplete && runnerEpoch.get() == workerEpoch) {
                syncNotification(force = true)
            }
        } catch (ce: CancellationException) {
            throw ce
        } catch (_: AuraApiClient.DownloadSlotYieldedException) {
            synchronized(stateLock) {
                if (selfJob != null) workerJobs.remove(key, selfJob) else workerJobs.remove(key)
                activeItems[key]?.let { cur ->
                    activeItems[key] = cur.copy(isActivelyDownloading = false, speedBytesPerSec = 0L)
                }
            }
            syncNotification(force = true)
        } catch (e: Throwable) {
            if (AuraRepository.isStorageFullException(e)) {
                val free = (e as? StorageFullException)?.freeBytes ?: repo.availableStorageBytes()
                val freeText = AuraApiClient.formatBytes(free)
                val otherJobs: List<Job>? = synchronized(stateLock) {
                    if (runnerEpoch.get() != workerEpoch) {
                        null
                    } else {
                        queuePaused = true
                        val toCancel = workerJobs.filterKeys { it != key }.values.toList()
                        workerJobs.clear()
                        activeItems.keys.toList().forEach { k ->
                            activeItems[k]?.let { cur ->
                                activeItems[k] = cur.copy(
                                    paused = true,
                                    isActivelyDownloading = false,
                                    speedBytesPerSec = 0L,
                                    waitingReason = null,
                                    failedReason = if (k == key) "Storage full ($freeText free)" else cur.failedReason
                                )
                            }
                        }
                        toCancel
                    }
                }
                if (otherJobs != null) {
                    otherJobs.forEach { it.cancel() }
                    persistQueueStateBlocking(
                        completedEpisode = null,
                        targetAccountKey = workerAccountKey,
                        expectedEpoch = workerEpoch
                    )
                    syncNotification(force = true)
                }
            } else {
                val shouldRetry = synchronized(stateLock) {
                    if (runnerEpoch.get() != workerEpoch) {
                        false
                    } else {
                        cachedPlayInfoByKey.remove(key)
                        val nextRetry = (activeItems[key]?.retryCount ?: 0) + 1
                        val maxRetries = (activeItems[key]?.maxRetries ?: 5).coerceAtLeast(1)
                        if (nextRetry <= maxRetries && isTakingOver.get() && !queuePaused) {
                            activeItems[key]?.let { cur ->
                                activeItems[key] = cur.copy(
                                    isActivelyDownloading = false,
                                    speedBytesPerSec = 0L,
                                    retryCount = nextRetry,
                                    waitingReason = "Retry $nextRetry/$maxRetries"
                                )
                            }
                            true
                        } else {
                            false
                        }
                    }
                }
                if (shouldRetry) {
                    val delayAttempt = synchronized(stateLock) {
                        if (runnerEpoch.get() == workerEpoch) activeItems[key]?.retryCount ?: 1 else 0
                    }
                    if (delayAttempt > 0) {
                        syncNotification(force = true)
                        delay(2_000L * delayAttempt)
                    }
                } else if (currentCoroutineContext().isActive && !queuePaused && runnerEpoch.get() == workerEpoch && isTakingOver.get()) {
                    val friendlyReason = com.aurastream.app.ui.AuraViewModel.formatFriendlyDownloadError(e.message)
                    val mutated = synchronized(stateLock) {
                        if (runnerEpoch.get() != workerEpoch) {
                            false
                        } else {
                            if (selfJob != null) workerJobs.remove(key, selfJob) else workerJobs.remove(key)
                            activeItems[key]?.let { cur ->
                                activeItems[key] = cur.copy(
                                    isActivelyDownloading = false,
                                    speedBytesPerSec = 0L,
                                    waitingReason = null,
                                    failedReason = friendlyReason
                                )
                            }
                            true
                        }
                    }
                    if (mutated) {
                        persistQueueStateBlocking(
                            completedEpisode = null,
                            targetAccountKey = workerAccountKey,
                            expectedEpoch = workerEpoch
                        )
                        syncNotification(force = true)
                    }
                }
            }
        } finally {
            val stillOwnerEpoch = synchronized(stateLock) {
                if (selfJob != null) workerJobs.remove(key, selfJob) else workerJobs.remove(key)
                runnerEpoch.get() == workerEpoch
            }
            if (stillOwnerEpoch && isTakingOver.get() && !queuePaused) {
                scheduleNextWorkers()
            }
            val finalizeTuple = synchronized(stateLock) {
                if (runnerEpoch.get() == workerEpoch &&
                    activeItems.isEmpty() &&
                    workerJobs.isEmpty() &&
                    isTakingOver.compareAndSet(true, false)
                ) {
                    val collector = commandCollectorJob
                    commandCollectorJob = null
                    val netObserver = networkObserverJob
                    networkObserverJob = null
                    Triple(appContext, activeAccountKey, Triple(wifiOnly, collector, netObserver))
                } else {
                    null
                }
            }
            if (finalizeTuple != null) {
                val (finishedCtx, finishedAccount, jobsTriple) = finalizeTuple
                val (finishedWifiOnly, collectorToCancel, netObserverToCancel) = jobsTriple
                collectorToCancel?.cancel()
                netObserverToCancel?.cancel()
                if (finishedCtx != null) {
                    runCatching {
                        val repo = AuraRepository(finishedCtx, accountKey = finishedAccount)
                        val persisted = repo.loadVaultState(verifyOfflineFiles = false, applyApiConfig = false)
                        val missingCc = persisted.offlineEpisodes.filter { !it.hasOfflineSubtitles }
                        if (missingCc.isNotEmpty() && !persisted.offlineOnlyMode) {
                            repo.refreshNetworkStatusNow()
                            val isOnline = repo.isNetworkAvailable()
                            val effectiveWifiOnly = persisted.wifiOnlyDownload
                            val allowAi = isOnline && persisted.aiCcEnabled && (!effectiveWifiOnly || repo.isOnWifi())
                            OfflineMediaPipeline.backfillOfflineEpisodes(
                                context = finishedCtx,
                                accountKey = finishedAccount,
                                offlineMediaRoot = repo.offlineMediaDir(),
                                episodes = missingCc,
                                allowNetworkForCovers = isOnline,
                                allowParallelCc = true,
                                allowAiGeneration = allowAi,
                                history = persisted.history
                            )
                        }
                    }
                    DownloadForegroundService.sync(finishedCtx, emptyMap())
                }
            }
        }
    }

    internal fun resolveStreamUrlForTesting(playInfo: PlayInfo, quality: DownloadQuality): String =
        resolveStreamUrl(playInfo, quality)

    internal fun resolveAlternateStreamUrlsForTesting(playInfo: PlayInfo, excludeUrls: Set<String>): List<String> =
        resolveAlternateStreamUrls(playInfo, excludeUrls)

    private fun resolveStreamUrl(playInfo: PlayInfo, quality: DownloadQuality): String =
        com.aurastream.app.ui.resolveDownloadStreamUrlImpl(playInfo, quality)

    private fun resolveAlternateStreamUrls(playInfo: PlayInfo, excludeUrls: Set<String>): List<String> {
        return listOf(playInfo.videoUrl.trim(), playInfo.fallbackVideoUrl.trim(), playInfo.videoUrlHevc.trim())
            .filter { it.startsWith("http", ignoreCase = true) && !excludeUrls.contains(it) }
            .distinct()
    }

    private fun syncNotification(force: Boolean) {
        val (ctx, snapshot) = synchronized(stateLock) {
            val activeCtx = appContext ?: return
            val now = System.currentTimeMillis()
            if (!force && (now - lastNotificationSyncMs) in 0L until NOTIFICATION_THROTTLE_MS) {
                return
            }
            lastNotificationSyncMs = now
            activeCtx to HashMap(activeItems)
        }
        DownloadForegroundService.sync(ctx, snapshot)
    }

    private fun persistQueueStateAsync(completedEpisode: OfflineEpisode?) {
        runnerScope.launch {
            persistQueueStateBlocking(completedEpisode)
        }
    }

    private suspend fun persistQueueStateBlocking(
        completedEpisode: OfflineEpisode?,
        targetAccountKey: String? = null,
        expectedEpoch: Long? = null
    ) {
        val epochAtCapture: Long
        val ctx: Context
        val account: String
        val capturedPendingSnapshot: List<PendingDownloadTask>?
        synchronized(stateLock) {
            val activeCtx = appContext ?: return
            val pausedAll = queuePaused
            epochAtCapture = expectedEpoch ?: runnerEpoch.get()
            ctx = activeCtx
            account = targetAccountKey ?: activeAccountKey
            capturedPendingSnapshot = if (runnerEpoch.get() == epochAtCapture) {
                activeItems.values.map { dl ->
                    val isPaused = dl.paused || pausedAll
                    PendingDownloadTask(
                        videoId = dl.videoId,
                        epNum = dl.epNum,
                        title = dl.title.substringBefore(" - EP").ifBlank { dl.title },
                        cover = dl.cover,
                        qualityName = (qualityByKey[dl.key] ?: defaultQuality).name,
                        paused = isPaused,
                        userPaused = isPaused,
                        failedReason = dl.failedReason,
                        downloadedBytes = dl.downloadedBytes,
                        totalBytes = dl.totalBytes
                    )
                }
            } else {
                null
            }
        }
        vaultMutex.withLock {
            // Skip stale background writes if ViewModel already reclaimed or stopped this runner epoch
            // unless we are committing an already-completed offline episode on disk.
            val epochChanged = runnerEpoch.get() != epochAtCapture || capturedPendingSnapshot == null
            if (epochChanged && completedEpisode == null) return@withLock
            runCatching {
                val repo = AuraRepository(ctx, accountKey = account)
                repo.updateVaultStateAtomic(verifyOfflineFiles = false, commitNow = true) { current ->
                    val updatedOffline = if (completedEpisode != null) {
                        (current.offlineEpisodes.filterNot {
                            it.videoId == completedEpisode.videoId && it.epNum == completedEpisode.epNum
                        } + completedEpisode)
                    } else {
                        current.offlineEpisodes
                    }
                    val nextPending = if (epochChanged) {
                        current.pendingDownloads.filterNot {
                            completedEpisode != null && it.videoId == completedEpisode.videoId && it.epNum == completedEpisode.epNum
                        }
                    } else {
                        capturedPendingSnapshot ?: current.pendingDownloads
                    }
                    current.copy(
                        offlineEpisodes = updatedOffline,
                        pendingDownloads = nextPending
                    )
                }
            }
        }
    }
}
