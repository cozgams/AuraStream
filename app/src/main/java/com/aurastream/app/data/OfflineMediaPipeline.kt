package com.aurastream.app.data

import android.content.Context
import android.graphics.Bitmap
import android.media.MediaMetadataRetriever
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong

/**
 * Emitted whenever a background parallel offline CC task completes so AuraViewModel
 * updates UI badges and preloaded subtitle tracks immediately.
 */
data class OfflineCcCompletedEvent(
    val videoId: Int,
    val epNum: Int,
    val track: EpisodeSubtitleTrack?,
    val accountKey: String = ""
)

internal data class PendingOfflineCcTask(
    val key: String,
    val accountKey: String,
    val videoId: Int,
    val epNum: Int,
    val localVideoUrl: String,
    val offlineEpisodeDir: File,
    val episodeLabel: String,
    val allowAiGeneration: Boolean,
    val allowNetwork: Boolean = allowAiGeneration,
    val downloadedAt: Long,
    val enqueuedSeq: Long
)

/**
 * Process-scoped adaptive parallel post-download & offline media backfill engine.
 *
 * Runs completely decoupled from video download worker slots so:
 * 1. Downloading episode N+1 and generating offline English CC for episode N run in TRUE PARALLEL
 *    (both in foreground AuraViewModel and background BackgroundDownloadRunner).
 * 2. Every downloaded series and episode receives permanent local offline thumbnails
 *    (`offline_media/covers/series_<id>.img` + `<epDir>/thumb.jpg` sampled past shared drama
 *    intro bumpers via MediaMetadataRetriever) that render instantaneously even in Airplane Mode.
 * 3. Offline English CC scales dynamically (1x..4x workers) with healthy API keys, prioritizes
 *    most-recent series and Resume EP first, automatically yields to active foreground player CC,
 *    backs off cleanly on 429 limits, and supports instant Pause/Resume from Downloads.
 *
 * This App Created by AAA. All rights reserved.
 */
object OfflineMediaPipeline {

    private const val COVERS_DIR_NAME = "covers"
    private const val EPISODE_THUMB_FILE_NAME = "thumb.jpg"
    private const val MIN_VALID_IMAGE_BYTES = 128L
    private const val MAX_PARALLEL_CC_ATTEMPTS = 2
    private const val MAX_PARALLEL_CC_WORKERS = 4
    private const val DEFAULT_RATE_LIMIT_BACKOFF_MS = 25_000L
    private const val DEFAULT_NETWORK_WAIT_BACKOFF_MS = 15_000L
    private const val FOREGROUND_YIELD_POLL_MS = 1_500L

    @OptIn(ExperimentalCoroutinesApi::class)
    private val thumbScope = CoroutineScope(
        SupervisorJob() + Dispatchers.IO.limitedParallelism(2) + kotlinx.coroutines.CoroutineExceptionHandler { _, _ -> }
    )
    @OptIn(ExperimentalCoroutinesApi::class)
    private val ccScope = CoroutineScope(
        SupervisorJob() + Dispatchers.IO.limitedParallelism(MAX_PARALLEL_CC_WORKERS) + kotlinx.coroutines.CoroutineExceptionHandler { _, _ -> }
    )
    private val schedulerScope = CoroutineScope(
        SupervisorJob() + Dispatchers.IO + kotlinx.coroutines.CoroutineExceptionHandler { _, _ -> }
    )

    private val thumbSemaphore = Semaphore(permits = 2)
    private val queueLock = Any()
    private val enqueueSeqCounter = AtomicLong(0L)

    private val inFlightThumbJobs = ConcurrentHashMap<String, Job>()
    private val inFlightCcJobs = ConcurrentHashMap<String, Job>()
    private val inFlightCcAllowAi = ConcurrentHashMap<String, Boolean>()
    private val pendingCcTasks = LinkedHashMap<String, PendingOfflineCcTask>()
    private val activeCcLabels = ConcurrentHashMap<String, String>()
    private var historyByVideoSnapshot: Map<Int, WatchProgress> = emptyMap()
    private var schedulerWakeJob: Job? = null

    @Volatile
    private var rateLimitBackoffUntilMs: Long = 0L

    @Volatile
    private var networkWaitBackoffUntilMs: Long = 0L

    @Volatile
    private var lastAppContext: Context? = null

    @Volatile
    private var aiCcGenerationAllowed: Boolean = true

    internal fun isAiCcGenerationAllowed(): Boolean = aiCcGenerationAllowed

    fun setAiCcGenerationAllowed(allowed: Boolean) {
        val prev = aiCcGenerationAllowed
        aiCcGenerationAllowed = allowed
        if (prev == allowed) return
        val jobsToCancel = mutableListOf<Job>()
        val ctx: Context?
        synchronized(queueLock) {
            ctx = lastAppContext
            if (!allowed) {
                val aiKeys = inFlightCcAllowAi.entries
                    .filter { it.value }
                    .map { it.key }
                for (key in aiKeys) {
                    inFlightCcJobs.remove(key)?.let { jobsToCancel.add(it) }
                    inFlightCcAllowAi.remove(key)
                    activeCcLabels.remove(key)
                }
                // Keep queued tasks' allowAiGeneration intact so toggling AI CC back ON resumes them cleanly;
                // pumpCcScheduler gates execution on aiCcGenerationAllowed while OFF.
            }
        }
        jobsToCancel.forEach { it.cancel() }
        refreshActiveCcKeysAndNotification(ctx)
        if (allowed) {
            pumpCcScheduler()
        }
    }

    private val _thumbnailVersion = MutableStateFlow(0)
    val thumbnailVersion: StateFlow<Int> = _thumbnailVersion.asStateFlow()

    private val _activeCcKeys = MutableStateFlow<Set<String>>(emptySet())
    val activeCcKeys: StateFlow<Set<String>> = _activeCcKeys.asStateFlow()

    private val _failedCcErrors = MutableStateFlow<Map<String, String>>(emptyMap())
    val failedCcErrors: StateFlow<Map<String, String>> = _failedCcErrors.asStateFlow()

    private val _ccCompletedEvents = MutableSharedFlow<OfflineCcCompletedEvent>(extraBufferCapacity = 64)
    val ccCompletedEvents: SharedFlow<OfflineCcCompletedEvent> = _ccCompletedEvents.asSharedFlow()

    private val _isPausedByUser = MutableStateFlow(false)
    val isPausedByUser: StateFlow<Boolean> = _isPausedByUser.asStateFlow()

    private val _isYieldingToForeground = MutableStateFlow(false)
    val isYieldingToForeground: StateFlow<Boolean> = _isYieldingToForeground.asStateFlow()

    private val _recommendedParallelCcWorkers = MutableStateFlow(
        GeminiApiKeyPool.computeRecommendedParallelCcWorkers()
    )
    val recommendedParallelCcWorkers: StateFlow<Int> = _recommendedParallelCcWorkers.asStateFlow()

    fun hasActiveCcTasks(): Boolean = synchronized(queueLock) {
        inFlightCcJobs.values.any { it.isActive } || (!_isPausedByUser.value && pendingCcTasks.isNotEmpty())
    }

    fun togglePausedByUser(): Boolean {
        val next = !_isPausedByUser.value
        setPausedByUser(next)
        return next
    }

    fun setPausedByUser(paused: Boolean) {
        _isPausedByUser.value = paused
        if (paused) {
            _isYieldingToForeground.value = false
        }
        pumpCcScheduler()
    }

    fun recordRateLimitBackoff(durationMs: Long = DEFAULT_RATE_LIMIT_BACKOFF_MS) {
        val targetUntil = System.currentTimeMillis() + durationMs.coerceIn(5_000L, 60_000L)
        synchronized(queueLock) {
            if (targetUntil > rateLimitBackoffUntilMs) {
                rateLimitBackoffUntilMs = targetUntil
            }
        }
        notifySchedulerStateChanged()
    }

    fun clearRateLimitBackoff() {
        rateLimitBackoffUntilMs = 0L
        notifySchedulerStateChanged()
    }

    fun recordNetworkWaitBackoff(durationMs: Long = DEFAULT_NETWORK_WAIT_BACKOFF_MS) {
        val targetUntil = System.currentTimeMillis() + durationMs.coerceIn(3_000L, 60_000L)
        synchronized(queueLock) {
            if (targetUntil > networkWaitBackoffUntilMs) {
                networkWaitBackoffUntilMs = targetUntil
            }
        }
    }

    fun clearNetworkWaitBackoff() {
        networkWaitBackoffUntilMs = 0L
        notifySchedulerStateChanged()
    }

    internal fun isNetworkWaitBackoffActive(nowMs: Long = System.currentTimeMillis()): Boolean =
        nowMs < networkWaitBackoffUntilMs

    fun notifySchedulerStateChanged() {
        if (networkWaitBackoffUntilMs > 0L) {
            val ctx = lastAppContext
            if (ctx != null && runCatching { AuraRepository(ctx).isNetworkAvailable() }.getOrDefault(false)) {
                networkWaitBackoffUntilMs = 0L
            }
        }
        pumpCcScheduler()
    }

    fun coversDir(offlineMediaRoot: File): File = File(offlineMediaRoot, COVERS_DIR_NAME)

    fun seriesCoverFile(offlineMediaRoot: File, videoId: Int): File =
        File(coversDir(offlineMediaRoot), "series_$videoId.img")

    fun episodeThumbFile(offlineEpisodeDir: File): File =
        File(offlineEpisodeDir, EPISODE_THUMB_FILE_NAME)

    fun resolveEpisodeDir(offlineMediaRoot: File, videoId: Int, epNum: Int, videoUrl: String? = null): File? {
        if (!videoUrl.isNullOrBlank() && videoUrl.startsWith("file://")) {
            val localFile = AuraRepository.resolveLocalFile(videoUrl) ?: File(videoUrl.removePrefix("file://"))
            val parent = localFile.parentFile
            if (parent != null && parent.isDirectory) return parent
        }
        val standardDir = File(offlineMediaRoot, "${videoId}_ep$epNum")
        return if (standardDir.isDirectory) standardDir else null
    }

    /**
     * Resolves the highest-reliability thumbnail for a downloaded series folder:
     * 1. Permanent local series cover (`offline_media/covers/series_<videoId>.img`)
     * 2. Any downloaded episode's extracted frame thumbnail (`<epDir>/thumb.jpg`)
     * 3. Remote cover URL fallback
     */
    fun resolveBestOfflineFolderCover(
        offlineMediaRoot: File?,
        videoId: Int,
        episodes: List<OfflineEpisode>,
        remoteCover: String
    ): String {
        if (offlineMediaRoot != null) {
            val localSeries = seriesCoverFile(offlineMediaRoot, videoId)
            if (localSeries.isFile && localSeries.length() >= MIN_VALID_IMAGE_BYTES) {
                return "file://${localSeries.absolutePath}"
            }
            for (ep in episodes) {
                val epDir = resolveEpisodeDir(offlineMediaRoot, ep.videoId, ep.epNum, ep.videoUrl) ?: continue
                val epThumb = episodeThumbFile(epDir)
                if (epThumb.isFile && epThumb.length() >= MIN_VALID_IMAGE_BYTES) {
                    return "file://${epThumb.absolutePath}"
                }
            }
        }
        return remoteCover
    }

    /**
     * Resolves the highest-reliability thumbnail for a single downloaded episode card:
     * 1. Episode's own local video-frame thumbnail (`<epDir>/thumb.jpg`)
     * 2. Permanent local series cover (`offline_media/covers/series_<videoId>.img`)
     * 3. Remote cover URL fallback
     */
    fun resolveBestOfflineEpisodeThumb(
        offlineMediaRoot: File?,
        episode: OfflineEpisode,
        fallbackRemoteCover: String
    ): String {
        if (offlineMediaRoot != null) {
            val epDir = resolveEpisodeDir(offlineMediaRoot, episode.videoId, episode.epNum, episode.videoUrl)
            if (epDir != null) {
                val epThumb = episodeThumbFile(epDir)
                if (epThumb.isFile && epThumb.length() >= MIN_VALID_IMAGE_BYTES) {
                    return "file://${epThumb.absolutePath}"
                }
            }
            val localSeries = seriesCoverFile(offlineMediaRoot, episode.videoId)
            if (localSeries.isFile && localSeries.length() >= MIN_VALID_IMAGE_BYTES) {
                return "file://${localSeries.absolutePath}"
            }
        }
        return episode.cover.ifBlank { fallbackRemoteCover }
    }

    /**
     * Prioritizes offline episodes for background CC generation:
     * 1. Most recently watched or downloaded series first (`max(history.at, max(downloadedAt))` desc).
     * 2. Within each series, unwatched/current episodes starting from Resume EP ascending before
     *    already-watched earlier episodes (or ascending from EP 1 when no watch history exists).
     */
    internal fun sortEpisodesForOfflineCc(
        episodes: List<OfflineEpisode>,
        history: List<WatchProgress>
    ): List<OfflineEpisode> {
        if (episodes.size <= 1) return episodes
        val historyByVideo = history.associateBy { it.id }
        val maxDownloadedAtByVideo = HashMap<Int, Long>()
        episodes.forEach { ep ->
            val prev = maxDownloadedAtByVideo[ep.videoId] ?: 0L
            if (ep.downloadedAt > prev) {
                maxDownloadedAtByVideo[ep.videoId] = ep.downloadedAt
            }
        }
        fun seriesRecency(videoId: Int): Long {
            val watchAt = historyByVideo[videoId]?.at ?: 0L
            val dlAt = maxDownloadedAtByVideo[videoId] ?: 0L
            return maxOf(watchAt, dlAt)
        }
        return episodes.sortedWith(
            compareByDescending<OfflineEpisode> { seriesRecency(it.videoId) }
                .thenByDescending { it.videoId }
                .thenBy { ep ->
                    val h = historyByVideo[ep.videoId]
                    if (h == null || h.ep <= 1) 0 else if (ep.epNum >= h.ep) 0 else 1
                }
                .thenBy { it.epNum }
                .thenByDescending { it.downloadedAt }
        )
    }

    /**
     * Launches BOTH permanent local thumbnail capture/extraction AND parallel offline English CC
     * generation right after an episode finishes downloading — completely decoupled from download
     * worker slots so the next episode downloads at full speed simultaneously.
     */
    fun enqueuePostDownload(
        context: Context,
        accountKey: String,
        offlineMediaRoot: File,
        episode: OfflineEpisode,
        offlineEpisodeDir: File,
        allowAiGeneration: Boolean = true,
        allowNetworkForCovers: Boolean = allowAiGeneration
    ) {
        val appCtx = context.applicationContext ?: context
        lastAppContext = appCtx
        enqueueThumbnailTask(
            offlineMediaRoot = offlineMediaRoot,
            videoId = episode.videoId,
            epNum = episode.epNum,
            localVideoUrl = episode.videoUrl,
            offlineEpisodeDir = offlineEpisodeDir,
            remoteCover = episode.cover,
            allowNetwork = allowNetworkForCovers
        )
        if (!episode.hasOfflineSubtitles) {
            enqueueParallelCc(
                context = appCtx,
                accountKey = accountKey,
                videoId = episode.videoId,
                epNum = episode.epNum,
                localVideoUrl = episode.videoUrl,
                offlineEpisodeDir = offlineEpisodeDir,
                episodeLabel = "${episode.title.ifBlank { "Episode" }} EP ${episode.epNum}",
                allowAiGeneration = allowAiGeneration,
                downloadedAt = episode.downloadedAt
            )
        }
    }

    /**
     * Automatically backfills missing local thumbnails (100% offline via video frame extraction
     * or cover copy) and missing offline English CC (adaptive parallel queue) for already-downloaded
     * episodes, prioritizing most recent dramas and Resume EP first.
     */
    fun backfillOfflineEpisodes(
        context: Context,
        accountKey: String,
        offlineMediaRoot: File,
        episodes: List<OfflineEpisode>,
        allowNetworkForCovers: Boolean,
        allowParallelCc: Boolean,
        allowAiGeneration: Boolean = true,
        allowNetworkForCc: Boolean = allowAiGeneration,
        history: List<WatchProgress> = emptyList()
    ) {
        if (episodes.isEmpty()) return
        val appCtx = context.applicationContext ?: context
        lastAppContext = appCtx
        if (history.isNotEmpty()) {
            synchronized(queueLock) {
                historyByVideoSnapshot = history.associateBy { it.id }
            }
        }
        val prioritized = sortEpisodesForOfflineCc(episodes, history)
        prioritized.forEach { ep ->
            val epDir = resolveEpisodeDir(offlineMediaRoot, ep.videoId, ep.epNum, ep.videoUrl) ?: return@forEach
            val needEpThumb = !episodeThumbFile(epDir).let { it.isFile && it.length() >= MIN_VALID_IMAGE_BYTES }
            val needSeriesCover = !seriesCoverFile(offlineMediaRoot, ep.videoId).let { it.isFile && it.length() >= MIN_VALID_IMAGE_BYTES }
            if (needEpThumb || needSeriesCover) {
                enqueueThumbnailTask(
                    offlineMediaRoot = offlineMediaRoot,
                    videoId = ep.videoId,
                    epNum = ep.epNum,
                    localVideoUrl = ep.videoUrl,
                    offlineEpisodeDir = epDir,
                    remoteCover = ep.cover,
                    allowNetwork = allowNetworkForCovers
                )
            }
            if (allowParallelCc && !ep.hasOfflineSubtitles) {
                enqueueParallelCc(
                    context = appCtx,
                    accountKey = accountKey,
                    videoId = ep.videoId,
                    epNum = ep.epNum,
                    localVideoUrl = ep.videoUrl,
                    offlineEpisodeDir = epDir,
                    episodeLabel = "${ep.title.ifBlank { "Episode" }} EP ${ep.epNum}",
                    allowAiGeneration = allowAiGeneration,
                    allowNetwork = allowNetworkForCc,
                    downloadedAt = ep.downloadedAt
                )
            }
        }
    }

    fun enqueueThumbnailTask(
        offlineMediaRoot: File,
        videoId: Int,
        epNum: Int,
        localVideoUrl: String,
        offlineEpisodeDir: File,
        remoteCover: String,
        allowNetwork: Boolean = true
    ) {
        val key = "$videoId:$epNum"
        if (inFlightThumbJobs[key]?.isActive == true) return
        lateinit var job: Job
        job = thumbScope.launch(start = CoroutineStart.LAZY) {
            try {
                thumbSemaphore.withPermit {
                    var changed = false
                    val epThumbFile = episodeThumbFile(offlineEpisodeDir)
                    val seriesFile = seriesCoverFile(offlineMediaRoot, videoId)

                    // 1. Ensure permanent series cover in offline_media/covers/series_<videoId>.img
                    if (!seriesFile.isFile || seriesFile.length() < MIN_VALID_IMAGE_BYTES) {
                        val coverBytes = if (remoteCover.isNotBlank()) {
                            AesImageDecryptor.exportDecryptedCoverBytes(
                                remoteCover,
                                allowNetwork = allowNetwork && !AuraApiClient.offlineOnlyMode
                            )
                        } else {
                            null
                        }
                        if (coverBytes != null && coverBytes.size >= MIN_VALID_IMAGE_BYTES) {
                            if (writeFileAtomically(seriesFile, coverBytes)) {
                                changed = true
                            }
                        }
                    }

                    // 2. Ensure episode-specific frame thumbnail (<epDir>/thumb.jpg) directly from local video
                    if (offlineEpisodeDir.isDirectory && (!epThumbFile.isFile || epThumbFile.length() < MIN_VALID_IMAGE_BYTES)) {
                        val frameBytes = extractVideoFrameJpeg(localVideoUrl, offlineEpisodeDir)
                        if (frameBytes != null && frameBytes.size >= MIN_VALID_IMAGE_BYTES) {
                            if (writeFileAtomically(epThumbFile, frameBytes)) {
                                changed = true
                            }
                        } else if (seriesFile.isFile && seriesFile.length() >= MIN_VALID_IMAGE_BYTES) {
                            // Fallback to series poster if video container cannot yield a frame
                            val seriesBytes = runCatching { seriesFile.readBytes() }.getOrNull()
                            if (seriesBytes != null && seriesBytes.size >= MIN_VALID_IMAGE_BYTES) {
                                if (writeFileAtomically(epThumbFile, seriesBytes)) {
                                    changed = true
                                }
                            }
                        }
                    }

                    // 3. If series poster is still missing (e.g., downloaded offline or remote cover failed),
                    // promote the freshly extracted episode video frame so the folder poster is never blank!
                    if ((!seriesFile.isFile || seriesFile.length() < MIN_VALID_IMAGE_BYTES) &&
                        epThumbFile.isFile && epThumbFile.length() >= MIN_VALID_IMAGE_BYTES
                    ) {
                        val epBytes = runCatching { epThumbFile.readBytes() }.getOrNull()
                        if (epBytes != null && epBytes.size >= MIN_VALID_IMAGE_BYTES) {
                            if (writeFileAtomically(seriesFile, epBytes)) {
                                changed = true
                            }
                        }
                    }

                    if (changed) {
                        _thumbnailVersion.update { it + 1 }
                    }
                }
            } catch (ce: CancellationException) {
                throw ce
            } catch (_: Throwable) {
            } finally {
                inFlightThumbJobs.remove(key, job)
            }
        }
        val prev = inFlightThumbJobs.putIfAbsent(key, job)
        if (prev != null && prev.isActive) {
            job.cancel()
        } else {
            if (prev != null) {
                inFlightThumbJobs.remove(key, prev)
                if (inFlightThumbJobs.putIfAbsent(key, job) != null) {
                    job.cancel()
                    return
                }
            }
            job.start()
        }
    }

    private fun refreshActiveCcKeysAndNotification(context: Context?) {
        val ctx = context ?: lastAppContext
        val mergedKeys = synchronized(queueLock) {
            LinkedHashSet<String>(inFlightCcJobs.size + pendingCcTasks.size).apply {
                inFlightCcJobs.keys.forEach { k ->
                    if (inFlightCcAllowAi[k] == true) add(k)
                }
                pendingCcTasks.forEach { (k, task) ->
                    if (task.allowAiGeneration) add(k)
                }
            }
        }
        _activeCcKeys.value = mergedKeys
        if (ctx != null) {
            val activeCount = if (_isPausedByUser.value) 0 else mergedKeys.size
            val label = mergedKeys.firstOrNull()?.let { activeCcLabels[it] }.orEmpty()
            DownloadForegroundService.syncParallelCc(ctx, activeCount, label)
        }
    }

    fun enqueueParallelCc(
        context: Context,
        accountKey: String,
        videoId: Int,
        epNum: Int,
        localVideoUrl: String,
        offlineEpisodeDir: File,
        episodeLabel: String = "Episode $epNum",
        allowAiGeneration: Boolean = true,
        allowNetwork: Boolean = allowAiGeneration,
        downloadedAt: Long = 0L
    ) {
        val key = "$videoId:$epNum"
        val appCtx = context.applicationContext ?: context
        lastAppContext = appCtx
        synchronized(queueLock) {
            if (inFlightCcJobs[key]?.isActive == true && (!allowAiGeneration || inFlightCcAllowAi[key] == true)) {
                return
            }
            val existingPending = pendingCcTasks[key]
            val seq = existingPending?.enqueuedSeq ?: enqueueSeqCounter.incrementAndGet()
            pendingCcTasks[key] = PendingOfflineCcTask(
                key = key,
                accountKey = accountKey,
                videoId = videoId,
                epNum = epNum,
                localVideoUrl = localVideoUrl,
                offlineEpisodeDir = offlineEpisodeDir,
                episodeLabel = episodeLabel,
                allowAiGeneration = allowAiGeneration,
                allowNetwork = allowNetwork,
                downloadedAt = maxOf(downloadedAt, existingPending?.downloadedAt ?: 0L),
                enqueuedSeq = seq
            )
            activeCcLabels[key] = episodeLabel
            _failedCcErrors.update { it - key }
        }
        refreshActiveCcKeysAndNotification(appCtx)
        pumpCcScheduler()
    }

    private fun sortPendingTasksLocked(): List<PendingOfflineCcTask> {
        if (pendingCcTasks.size <= 1) return pendingCcTasks.values.toList()
        val maxDlByVideo = HashMap<Int, Long>()
        pendingCcTasks.values.forEach { t ->
            val prev = maxDlByVideo[t.videoId] ?: 0L
            if (t.downloadedAt > prev) maxDlByVideo[t.videoId] = t.downloadedAt
        }
        fun seriesRecency(videoId: Int): Long {
            val watchAt = historyByVideoSnapshot[videoId]?.at ?: 0L
            val dlAt = maxDlByVideo[videoId] ?: 0L
            return maxOf(watchAt, dlAt)
        }
        return pendingCcTasks.values.sortedWith(
            compareByDescending<PendingOfflineCcTask> { seriesRecency(it.videoId) }
                .thenByDescending { it.videoId }
                .thenBy { task ->
                    val h = historyByVideoSnapshot[task.videoId]
                    if (h == null || h.ep <= 1) 0 else if (task.epNum >= h.ep) 0 else 1
                }
                .thenBy { it.epNum }
                .thenBy { it.enqueuedSeq }
        )
    }

    private fun pumpCcScheduler() {
        val ctx = lastAppContext
        val toStart = mutableListOf<Job>()
        var wakeDelayMs: Long? = null
        var oldWake: Job? = null
        var newWake: Job? = null

        synchronized(queueLock) {
            val now = System.currentTimeMillis()
            val throttling = now < rateLimitBackoffUntilMs
            val waitingForNetwork = now < networkWaitBackoffUntilMs
            val paused = _isPausedByUser.value
            val foregroundActive = VoiceSubtitleEngine.isForegroundCcActive()
            val recommended = GeminiApiKeyPool.computeRecommendedParallelCcWorkers(
                isRateLimitThrottled = throttling
            )
            _recommendedParallelCcWorkers.value = recommended
            val hasWork = pendingCcTasks.isNotEmpty() || inFlightCcJobs.isNotEmpty()
            _isYieldingToForeground.value = !paused && foregroundActive && hasWork

            val targetWorkers = when {
                paused -> 0
                foregroundActive -> 0
                waitingForNetwork -> 0
                else -> recommended
            }

            if (targetWorkers > 0 && pendingCcTasks.isNotEmpty() && inFlightCcJobs.size < targetWorkers) {
                val sorted = sortPendingTasksLocked()
                for (task in sorted) {
                    if (inFlightCcJobs.size >= targetWorkers) break
                    if (inFlightCcJobs[task.key]?.isActive == true) {
                        // Preserve queued AI-enabled upgrade tasks while a non-AI fast-path task finishes.
                        if (!task.allowAiGeneration || inFlightCcAllowAi[task.key] == true) {
                            pendingCcTasks.remove(task.key)
                        }
                        continue
                    }
                    // When Live AI CC is paused, keep AI-dependent queued tasks parked (non-AI R2/cache tasks still run).
                    if (task.allowAiGeneration && !aiCcGenerationAllowed && !CloudSubtitleRepository.isCloudCcEnabledForCurrentEdition()) {
                        continue
                    }
                    pendingCcTasks.remove(task.key)
                    createRegisteredCcJobLocked(task, ctx)?.let { toStart.add(it) }
                }
            }

            if (!paused && pendingCcTasks.isNotEmpty() && toStart.isEmpty()) {
                wakeDelayMs = when {
                    foregroundActive -> FOREGROUND_YIELD_POLL_MS
                    waitingForNetwork -> (networkWaitBackoffUntilMs - now).coerceIn(1_000L, DEFAULT_NETWORK_WAIT_BACKOFF_MS)
                    throttling -> (rateLimitBackoffUntilMs - now).coerceIn(1_000L, 26_000L)
                    else -> null
                }
            }
            oldWake = schedulerWakeJob
            newWake = wakeDelayMs?.let { delayMs ->
                schedulerScope.launch(start = CoroutineStart.LAZY) {
                    delay(delayMs)
                    pumpCcScheduler()
                }
            }
            schedulerWakeJob = newWake
        }

        toStart.forEach { it.start() }
        refreshActiveCcKeysAndNotification(ctx)
        oldWake?.cancel()
        newWake?.start()
    }

    private fun createRegisteredCcJobLocked(task: PendingOfflineCcTask, context: Context?): Job? {
        val appCtx = context ?: lastAppContext ?: return null
        val key = task.key
        lateinit var job: Job
        job = ccScope.launch(start = CoroutineStart.LAZY) {
            try {
                if (!task.offlineEpisodeDir.isDirectory) return@launch
                val offlineFile = VoiceSubtitleEngine.offlineSubtitleFile(task.offlineEpisodeDir)

                // Fast path 1: Already saved inside offline episode folder (0 network)
                if (offlineFile.isFile && offlineFile.length() > 12L) {
                    val loaded = VoiceSubtitleEngine.loadCachedSubtitles(appCtx, task.videoId, task.epNum, task.offlineEpisodeDir)
                    if (loaded != null && loaded.cues.isNotEmpty()) {
                        persistOfflineCcFlag(appCtx, task.accountKey, task.videoId, task.epNum)
                        _ccCompletedEvents.tryEmit(OfflineCcCompletedEvent(task.videoId, task.epNum, loaded, task.accountKey))
                        return@launch
                    } else {
                        runCatching { offlineFile.delete() }
                    }
                }

                // Fast path 2: Already exists in local app CC cache -> instant offline copy (0 network)
                if (VoiceSubtitleEngine.copyCachedSubtitleToOfflineDir(appCtx, task.videoId, task.epNum, task.offlineEpisodeDir)) {
                    val loaded = VoiceSubtitleEngine.loadCachedSubtitles(appCtx, task.videoId, task.epNum, task.offlineEpisodeDir)
                    persistOfflineCcFlag(appCtx, task.accountKey, task.videoId, task.epNum)
                    _ccCompletedEvents.tryEmit(OfflineCcCompletedEvent(task.videoId, task.epNum, loaded, task.accountKey))
                    return@launch
                }

                // Fast path 3: Personal Edition R2 Cloud CC lookup even if an on-video OCR verdict was cached
                val repo = AuraRepository(appCtx, accountKey = task.accountKey)
                repo.refreshNetworkStatusNow()
                val networkUp = repo.isNetworkAvailable()
                if (task.allowNetwork &&
                    networkUp &&
                    !CloudSubtitleRepository.isOfflinePaused() &&
                    CloudSubtitleRepository.isCloudCcEnabledForCurrentEdition() &&
                    !BuiltInSubtitleDetector.isForceOverridden(appCtx, task.videoId, task.epNum)
                ) {
                    val cloudTrack = runSuspendCatching {
                        CloudSubtitleRepository.tryDownloadIfPersonal(
                            context = appCtx,
                            videoId = task.videoId,
                            epNum = task.epNum,
                            offlineEpisodeDir = task.offlineEpisodeDir
                        )
                    }.getOrNull()
                    if (cloudTrack != null && cloudTrack.cues.isNotEmpty()) {
                        persistOfflineCcFlag(appCtx, task.accountKey, task.videoId, task.epNum)
                        _ccCompletedEvents.tryEmit(OfflineCcCompletedEvent(task.videoId, task.epNum, cloudTrack, task.accountKey))
                        return@launch
                    }
                }

                // Fast path 4: Already verified to have burned-in English CC -> skip network & App Check entirely
                if (BuiltInSubtitleDetector.getCachedVerdict(appCtx, task.videoId, task.epNum) == true) {
                    _failedCcErrors.update { it - key }
                    return@launch
                }

                if (!task.allowAiGeneration || !aiCcGenerationAllowed) return@launch
                if (_isPausedByUser.value || !networkUp) {
                    if (!networkUp) {
                        recordNetworkWaitBackoff()
                    }
                    synchronized(queueLock) {
                        pendingCcTasks.putIfAbsent(key, task)
                    }
                    return@launch
                }

                if (GeminiApiKeyPool.currentIsPublicEdition()) {
                    if (VoiceSubtitleEngine.testChunkTranscriberOverride == null &&
                        !GeminiApiKeyPool.hasVerifiedLiveKeys()
                    ) {
                        return@launch
                    }
                } else {
                    // Ensure Firebase App Check is installed before any Personal background AI subtitle call
                    ensureAppCheckConfigured(appCtx)
                }

                // Full parallel generation directly from the local downloaded video file with
                // bounded retry for transient network / reCAPTCHA / server hiccups.
                var lastErr: String? = null
                var retryPartialOnly = VoiceSubtitleEngine.hasPartialCheckpoint(task.videoId, task.epNum)
                for (attempt in 1..MAX_PARALLEL_CC_ATTEMPTS) {
                    if (!aiCcGenerationAllowed) break
                    val generatedTrack = VoiceSubtitleEngine.generateEpisodeSubtitles(
                        context = appCtx,
                        videoId = task.videoId,
                        epNum = task.epNum,
                        mediaUrl = task.localVideoUrl,
                        offlineEpisodeDir = task.offlineEpisodeDir,
                        forceRegenerate = false,
                        retryMissingOnly = retryPartialOnly,
                        isForegroundPriority = false
                    )
                    if (generatedTrack.hasBuiltInEnglishCc && generatedTrack.cues.isEmpty()) {
                        _failedCcErrors.update { it - key }
                        lastErr = null
                        break
                    }
                    if (generatedTrack.cues.isNotEmpty() &&
                        !generatedTrack.isPartial &&
                        offlineFile.isFile &&
                        offlineFile.length() > 12L
                    ) {
                        persistOfflineCcFlag(appCtx, task.accountKey, task.videoId, task.epNum)
                        _ccCompletedEvents.tryEmit(OfflineCcCompletedEvent(task.videoId, task.epNum, generatedTrack, task.accountKey))
                        lastErr = null
                        break
                    }
                    retryPartialOnly = generatedTrack.isPartial && generatedTrack.missingChunkIndices.isNotEmpty()
                    lastErr = generatedTrack.errorMessage?.takeIf { it.isNotBlank() }
                        ?: if (generatedTrack.isPartial) {
                            "Partial CC generated (${generatedTrack.missingChunkIndices.size} part(s) missing)."
                        } else {
                            null
                        }
                    if (!lastErr.isNullOrBlank() &&
                        (lastErr.contains("429") ||
                            lastErr.contains("quota", ignoreCase = true) ||
                            lastErr.contains("rate limit", ignoreCase = true))
                    ) {
                        recordRateLimitBackoff()
                    }
                    val shouldRetry = attempt < MAX_PARALLEL_CC_ATTEMPTS &&
                        !lastErr.isNullOrBlank() &&
                        !lastErr.contains("Public Edition needs", ignoreCase = true) &&
                        !lastErr.contains("API key is invalid", ignoreCase = true) &&
                        !lastErr.contains("Could not decode this episode's audio", ignoreCase = true) &&
                        !lastErr.contains("Voice CC App Check failed", ignoreCase = true)
                    if (!shouldRetry) break
                    delay(3_500L * attempt)
                }
                if (!lastErr.isNullOrBlank()) {
                    _failedCcErrors.update { it + (key to lastErr) }
                }
            } catch (ce: CancellationException) {
                throw ce
            } catch (t: Throwable) {
                val msg = VoiceSubtitleEngine.formatUserFacingError(t)
                if (msg.isNotBlank()) {
                    _failedCcErrors.update { it + (key to msg) }
                }
            } finally {
                synchronized(queueLock) {
                    val removed = inFlightCcJobs.remove(key, job)
                    if (removed) {
                        inFlightCcAllowAi.remove(key)
                        if (!pendingCcTasks.containsKey(key)) {
                            activeCcLabels.remove(key)
                        }
                    }
                }
                refreshActiveCcKeysAndNotification(appCtx)
                pumpCcScheduler()
            }
        }
        synchronized(queueLock) {
            val prev = inFlightCcJobs.putIfAbsent(key, job)
            if (prev != null && prev.isActive) {
                job.cancel()
                return null
            }
            if (prev != null) {
                inFlightCcJobs.remove(key, prev)
                if (inFlightCcJobs.putIfAbsent(key, job) != null) {
                    job.cancel()
                    return null
                }
            }
            inFlightCcAllowAi[key] = task.allowAiGeneration
        }
        return job
    }

    fun cancelForKeys(keys: Set<String>) {
        if (keys.isEmpty()) return
        synchronized(queueLock) {
            keys.forEach { key ->
                pendingCcTasks.remove(key)
                inFlightThumbJobs.remove(key)?.cancel()
                inFlightCcJobs.remove(key)?.cancel()
                inFlightCcAllowAi.remove(key)
                activeCcLabels.remove(key)
            }
        }
        _failedCcErrors.update { it - keys }
        refreshActiveCcKeysAndNotification(null)
        pumpCcScheduler()
    }

    fun cancelAll() {
        val thumbJobs = inFlightThumbJobs.values.toList()
        inFlightThumbJobs.clear()
        val ccJobs: List<Job>
        synchronized(queueLock) {
            pendingCcTasks.clear()
            ccJobs = inFlightCcJobs.values.toList()
            inFlightCcJobs.clear()
            inFlightCcAllowAi.clear()
            schedulerWakeJob?.cancel()
            schedulerWakeJob = null
        }
        activeCcLabels.clear()
        thumbJobs.forEach { it.cancel() }
        ccJobs.forEach { it.cancel() }
        _isYieldingToForeground.value = false
        _activeCcKeys.value = emptySet()
        _failedCcErrors.value = emptyMap()
        refreshActiveCcKeysAndNotification(null)
    }

    fun deleteSeriesCover(offlineMediaRoot: File, videoId: Int) {
        val f = seriesCoverFile(offlineMediaRoot, videoId)
        if (f.exists()) {
            runCatching { f.delete() }
            _thumbnailVersion.update { it + 1 }
        }
    }

    fun clearAllCovers(offlineMediaRoot: File) {
        val dir = coversDir(offlineMediaRoot)
        if (dir.exists()) {
            runCatching { dir.deleteRecursively() }
            _thumbnailVersion.update { it + 1 }
        }
    }

    private fun persistOfflineCcFlag(context: Context, accountKey: String, videoId: Int, epNum: Int) {
        runCatching {
            val repo = AuraRepository(context, accountKey = accountKey)
            repo.updateVaultStateAtomic(verifyOfflineFiles = false, commitNow = true) { current ->
                var changed = false
                val updated = current.offlineEpisodes.map { ep ->
                    if (ep.videoId == videoId && ep.epNum == epNum && !ep.hasOfflineSubtitles) {
                        changed = true
                        ep.copy(hasOfflineSubtitles = true)
                    } else {
                        ep
                    }
                }
                if (changed) current.copy(offlineEpisodes = updated) else current
            }
        }
    }

    internal fun findBestLocalMediaFileForFrame(localVideoUrl: String, offlineEpisodeDir: File): File? {
        val direct = AuraRepository.resolveLocalFile(localVideoUrl)
            ?: File(localVideoUrl.removePrefix("file://"))
        if (direct.isFile && direct.length() > 4096L && !direct.name.endsWith(".m3u8", ignoreCase = true)) {
            return direct
        }
        val candidates = offlineEpisodeDir.listFiles()
            ?.filter { f ->
                f.isFile && f.length() > 4096L && (
                    f.name.endsWith(".mp4", ignoreCase = true) ||
                        f.name.endsWith(".ts", ignoreCase = true) ||
                        f.name.endsWith(".m4s", ignoreCase = true) ||
                        f.name.endsWith(".mkv", ignoreCase = true)
                    )
            }
            ?.sortedBy { it.name }
            .orEmpty()
        // Pick ~25% into the segment list for multi-segment HLS folders so shared opening bumpers never repeat
        if (candidates.size >= 4) {
            val targetIdx = (candidates.size / 4).coerceIn(2, candidates.lastIndex)
            return candidates[targetIdx]
        }
        return candidates.getOrNull(1) ?: candidates.firstOrNull()
    }

    internal fun extractFrameTimestampCandidatesUs(durationMs: Long): List<Long> {
        val list = mutableListOf<Long>()
        if (durationMs > 8_000L) {
            // Sample ~25% into the episode (clamped 5s..18s) to skip shared intro title cards
            val smartMs = (durationMs * 0.25).toLong().coerceIn(5_000L, 18_000L)
            list.add(smartMs * 1_000L)
        }
        list.add(4_500_000L)
        list.add(2_500_000L)
        list.add(500_000L)
        list.add(0L)
        return list.distinct()
    }

    private fun extractVideoFrameJpeg(localVideoUrl: String, offlineEpisodeDir: File): ByteArray? {
        val mediaFile = findBestLocalMediaFileForFrame(localVideoUrl, offlineEpisodeDir) ?: return null
        val retriever = MediaMetadataRetriever()
        return try {
            retriever.setDataSource(mediaFile.absolutePath)
            val durationMs = runCatching {
                retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0L
            }.getOrDefault(0L)
            val candidatesUs = extractFrameTimestampCandidatesUs(durationMs)
            var rawFrame: Bitmap? = null
            for (tsUs in candidatesUs) {
                rawFrame = runCatching {
                    if (tsUs == 0L) retriever.getFrameAtTime(0L)
                    else retriever.getFrameAtTime(tsUs, MediaMetadataRetriever.OPTION_CLOSEST_SYNC)
                }.getOrNull()
                if (rawFrame != null) break
            }
            val bitmap = rawFrame ?: return null
            try {
                val scaled = scaleBitmapDown(bitmap, maxDim = 480)
                try {
                    val out = ByteArrayOutputStream(32 * 1024)
                    if (scaled.compress(Bitmap.CompressFormat.JPEG, 84, out)) {
                        out.toByteArray()
                    } else {
                        null
                    }
                } finally {
                    if (scaled !== bitmap && !scaled.isRecycled) scaled.recycle()
                }
            } finally {
                if (!bitmap.isRecycled) bitmap.recycle()
            }
        } catch (_: Throwable) {
            null
        } finally {
            runCatching { retriever.release() }
        }
    }

    private fun scaleBitmapDown(src: Bitmap, maxDim: Int): Bitmap {
        val w = src.width
        val h = src.height
        val maxSide = maxOf(w, h)
        if (maxSide <= maxDim || w <= 0 || h <= 0) return src
        val ratio = maxDim.toFloat() / maxSide.toFloat()
        val dstW = (w * ratio).toInt().coerceAtLeast(1)
        val dstH = (h * ratio).toInt().coerceAtLeast(1)
        return runCatching { Bitmap.createScaledBitmap(src, dstW, dstH, true) }.getOrDefault(src)
    }

    private fun writeFileAtomically(dest: File, bytes: ByteArray): Boolean {
        return runCatching {
            val parent = dest.parentFile ?: return@runCatching false
            if (!parent.exists()) parent.mkdirs()
            val freeBytes = AuraRepository.queryAllocatableFreeBytesOrNull(null, parent)
            if (freeBytes != null && freeBytes < AuraRepository.MIN_FREE_STORAGE_RESERVE_BYTES) {
                return@runCatching false
            }
            val tmp = File(parent, "${dest.name}.${System.nanoTime()}.tmp")
            try {
                tmp.writeBytes(bytes)
                if (!tmp.renameTo(dest)) {
                    if (dest.exists()) dest.delete()
                    if (!tmp.renameTo(dest)) {
                        dest.writeBytes(bytes)
                        tmp.delete()
                    }
                }
                dest.isFile && dest.length() >= MIN_VALID_IMAGE_BYTES
            } catch (t: Throwable) {
                tmp.delete()
                throw t
            }
        }.getOrDefault(false)
    }

    internal fun resetForTesting() {
        cancelAll()
        synchronized(queueLock) {
            historyByVideoSnapshot = emptyMap()
            rateLimitBackoffUntilMs = 0L
            networkWaitBackoffUntilMs = 0L
        }
        _isPausedByUser.value = false
        _isYieldingToForeground.value = false
        _recommendedParallelCcWorkers.value = GeminiApiKeyPool.computeRecommendedParallelCcWorkers()
    }
}
