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

/**
 * Emitted whenever a background parallel offline CC task completes so AuraViewModel
 * updates UI badges and preloaded subtitle tracks immediately.
 */
data class OfflineCcCompletedEvent(
    val videoId: Int,
    val epNum: Int,
    val track: EpisodeSubtitleTrack?
)

/**
 * Process-scoped parallel post-download & offline media backfill engine.
 *
 * Runs completely decoupled from video download worker slots so:
 * 1. Downloading episode N+1 and generating offline English CC for episode N run in TRUE PARALLEL
 *    (both in foreground AuraViewModel and background BackgroundDownloadRunner).
 * 2. Every downloaded series and episode receives permanent local offline thumbnails
 *    (`offline_media/covers/series_<id>.img` + `<epDir>/thumb.jpg` extracted directly from the
 *    local video file via MediaMetadataRetriever) that render instantaneously even in Airplane Mode.
 * 3. Any downloaded episode missing English CC is automatically queued for background CC generation
 *    protected by DownloadForegroundService so Android never throttles or kills CC jobs after app exit.
 *
 * This App Created by AAA. All rights reserved.
 */
object OfflineMediaPipeline {

    private const val COVERS_DIR_NAME = "covers"
    private const val EPISODE_THUMB_FILE_NAME = "thumb.jpg"
    private const val MIN_VALID_IMAGE_BYTES = 128L
    private const val MAX_PARALLEL_CC_ATTEMPTS = 2

    @OptIn(ExperimentalCoroutinesApi::class)
    private val thumbScope = CoroutineScope(
        SupervisorJob() + Dispatchers.IO.limitedParallelism(2) + kotlinx.coroutines.CoroutineExceptionHandler { _, _ -> }
    )
    @OptIn(ExperimentalCoroutinesApi::class)
    private val ccScope = CoroutineScope(
        SupervisorJob() + Dispatchers.IO.limitedParallelism(2) + kotlinx.coroutines.CoroutineExceptionHandler { _, _ -> }
    )

    private val thumbSemaphore = Semaphore(permits = 2)
    private val ccSemaphore = Semaphore(permits = 2)

    private val inFlightThumbJobs = ConcurrentHashMap<String, Job>()
    private val inFlightCcJobs = ConcurrentHashMap<String, Job>()
    private val activeCcLabels = ConcurrentHashMap<String, String>()

    @Volatile
    private var lastAppContext: Context? = null

    private val _thumbnailVersion = MutableStateFlow(0)
    val thumbnailVersion: StateFlow<Int> = _thumbnailVersion.asStateFlow()

    private val _activeCcKeys = MutableStateFlow<Set<String>>(emptySet())
    val activeCcKeys: StateFlow<Set<String>> = _activeCcKeys.asStateFlow()

    private val _failedCcErrors = MutableStateFlow<Map<String, String>>(emptyMap())
    val failedCcErrors: StateFlow<Map<String, String>> = _failedCcErrors.asStateFlow()

    private val _ccCompletedEvents = MutableSharedFlow<OfflineCcCompletedEvent>(extraBufferCapacity = 64)
    val ccCompletedEvents: SharedFlow<OfflineCcCompletedEvent> = _ccCompletedEvents.asSharedFlow()

    fun hasActiveCcTasks(): Boolean =
        _activeCcKeys.value.isNotEmpty() || inFlightCcJobs.values.any { it.isActive }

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
        allowAiGeneration: Boolean = true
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
            allowNetwork = true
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
                allowAiGeneration = allowAiGeneration
            )
        }
    }

    /**
     * Automatically backfills missing local thumbnails (100% offline via video frame extraction
     * or cover copy) and missing offline English CC (parallel queue) for already-downloaded episodes.
     * Orders newest-downloaded episodes first so fresh downloads receive CC immediately.
     */
    fun backfillOfflineEpisodes(
        context: Context,
        accountKey: String,
        offlineMediaRoot: File,
        episodes: List<OfflineEpisode>,
        allowNetworkForCovers: Boolean,
        allowParallelCc: Boolean,
        allowAiGeneration: Boolean = true
    ) {
        if (episodes.isEmpty()) return
        val appCtx = context.applicationContext ?: context
        lastAppContext = appCtx
        val prioritized = episodes.sortedByDescending { it.downloadedAt }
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
                    allowAiGeneration = allowAiGeneration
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
                            AesImageDecryptor.exportDecryptedCoverBytes(remoteCover, allowNetwork = allowNetwork)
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

    private fun syncForegroundCcState(context: Context?) {
        val ctx = context ?: lastAppContext ?: return
        val activeKeys = _activeCcKeys.value
        val label = activeKeys.firstOrNull()?.let { activeCcLabels[it] }.orEmpty()
        DownloadForegroundService.syncParallelCc(ctx, activeKeys.size, label)
    }

    fun enqueueParallelCc(
        context: Context,
        accountKey: String,
        videoId: Int,
        epNum: Int,
        localVideoUrl: String,
        offlineEpisodeDir: File,
        episodeLabel: String = "Episode $epNum",
        allowAiGeneration: Boolean = true
    ) {
        val key = "$videoId:$epNum"
        if (inFlightCcJobs[key]?.isActive == true) return
        val appCtx = context.applicationContext ?: context
        lastAppContext = appCtx
        lateinit var job: Job
        job = ccScope.launch(start = CoroutineStart.LAZY) {
            activeCcLabels[key] = episodeLabel
            _activeCcKeys.update { it + key }
            _failedCcErrors.update { it - key }
            syncForegroundCcState(appCtx)
            try {
                ccSemaphore.withPermit {
                    if (!offlineEpisodeDir.isDirectory) return@withPermit
                    val offlineFile = VoiceSubtitleEngine.offlineSubtitleFile(offlineEpisodeDir)

                    // Fast path 1: Already saved inside offline episode folder
                    if (offlineFile.isFile && offlineFile.length() > 12L) {
                        val loaded = VoiceSubtitleEngine.loadCachedSubtitles(appCtx, videoId, epNum, offlineEpisodeDir)
                        persistOfflineCcFlag(appCtx, accountKey, videoId, epNum)
                        _ccCompletedEvents.tryEmit(OfflineCcCompletedEvent(videoId, epNum, loaded))
                        return@withPermit
                    }

                    // Fast path 2: Already exists in local app CC cache -> instant offline copy (0 network)
                    if (VoiceSubtitleEngine.copyCachedSubtitleToOfflineDir(appCtx, videoId, epNum, offlineEpisodeDir)) {
                        val loaded = VoiceSubtitleEngine.loadCachedSubtitles(appCtx, videoId, epNum, offlineEpisodeDir)
                        persistOfflineCcFlag(appCtx, accountKey, videoId, epNum)
                        _ccCompletedEvents.tryEmit(OfflineCcCompletedEvent(videoId, epNum, loaded))
                        return@withPermit
                    }

                    val repo = AuraRepository(appCtx, accountKey = accountKey)
                    repo.refreshNetworkStatusNow()
                    if (!repo.isNetworkAvailable()) return@withPermit

                    // Ensure Firebase App Check is installed before any background cloud/AI subtitle call
                    ensureAppCheckConfigured(appCtx)

                    // Fast path 3: Shared Firebase cloud CC archive (free, zero AI key required)
                    val cloudTrack = try {
                        VoiceSubtitleEngine.tryRestoreFromCloudCache(
                            context = appCtx,
                            videoId = videoId,
                            epNum = epNum,
                            offlineEpisodeDir = offlineEpisodeDir
                        )
                    } catch (ce: CancellationException) {
                        throw ce
                    } catch (_: Throwable) {
                        null
                    }
                    if (cloudTrack != null && cloudTrack.cues.isNotEmpty() && offlineFile.isFile && offlineFile.length() > 12L) {
                        persistOfflineCcFlag(appCtx, accountKey, videoId, epNum)
                        _ccCompletedEvents.tryEmit(OfflineCcCompletedEvent(videoId, epNum, cloudTrack))
                        return@withPermit
                    }

                    if (!allowAiGeneration) return@withPermit
                    if (GeminiApiKeyPool.currentIsPublicEdition() &&
                        VoiceSubtitleEngine.testChunkTranscriberOverride == null &&
                        !GeminiApiKeyPool.hasVerifiedLiveKeys()
                    ) {
                        return@withPermit
                    }

                    // Full parallel generation directly from the local downloaded video file with
                    // bounded retry for transient network / reCAPTCHA / server hiccups.
                    var lastErr: String? = null
                    for (attempt in 1..MAX_PARALLEL_CC_ATTEMPTS) {
                        val generatedTrack = VoiceSubtitleEngine.generateEpisodeSubtitles(
                            context = appCtx,
                            videoId = videoId,
                            epNum = epNum,
                            mediaUrl = localVideoUrl,
                            offlineEpisodeDir = offlineEpisodeDir,
                            forceRegenerate = false
                        )
                        if (generatedTrack.cues.isNotEmpty() && offlineFile.isFile && offlineFile.length() > 12L) {
                            persistOfflineCcFlag(appCtx, accountKey, videoId, epNum)
                            _ccCompletedEvents.tryEmit(OfflineCcCompletedEvent(videoId, epNum, generatedTrack))
                            lastErr = null
                            break
                        }
                        lastErr = generatedTrack.errorMessage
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
                }
            } catch (ce: CancellationException) {
                throw ce
            } catch (t: Throwable) {
                val msg = VoiceSubtitleEngine.formatUserFacingError(t)
                if (msg.isNotBlank()) {
                    _failedCcErrors.update { it + (key to msg) }
                }
            } finally {
                if (inFlightCcJobs.remove(key, job)) {
                    _activeCcKeys.update { it - key }
                    activeCcLabels.remove(key)
                    syncForegroundCcState(appCtx)
                }
            }
        }
        val prev = inFlightCcJobs.putIfAbsent(key, job)
        if (prev != null && prev.isActive) {
            job.cancel()
        } else {
            if (prev != null) {
                inFlightCcJobs.remove(key, prev)
                if (inFlightCcJobs.putIfAbsent(key, job) != null) {
                    job.cancel()
                    return
                }
            }
            job.start()
        }
    }

    fun cancelForKeys(keys: Set<String>) {
        keys.forEach { key ->
            inFlightThumbJobs.remove(key)?.cancel()
            inFlightCcJobs.remove(key)?.cancel()
            activeCcLabels.remove(key)
        }
        if (keys.isNotEmpty()) {
            _activeCcKeys.update { it - keys }
            _failedCcErrors.update { it - keys }
            syncForegroundCcState(null)
        }
    }

    fun cancelAll() {
        val thumbJobs = inFlightThumbJobs.values.toList()
        inFlightThumbJobs.clear()
        val ccJobs = inFlightCcJobs.values.toList()
        inFlightCcJobs.clear()
        activeCcLabels.clear()
        thumbJobs.forEach { it.cancel() }
        ccJobs.forEach { it.cancel() }
        _activeCcKeys.value = emptySet()
        _failedCcErrors.value = emptyMap()
        syncForegroundCcState(null)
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
        // Pick segment #2 when available (segment #0 is often black fade-in / logo bumper)
        return candidates.getOrNull(1) ?: candidates.firstOrNull()
    }

    private fun extractVideoFrameJpeg(localVideoUrl: String, offlineEpisodeDir: File): ByteArray? {
        val mediaFile = findBestLocalMediaFileForFrame(localVideoUrl, offlineEpisodeDir) ?: return null
        val retriever = MediaMetadataRetriever()
        return try {
            retriever.setDataSource(mediaFile.absolutePath)
            val rawFrame = retriever.getFrameAtTime(2_500_000L, MediaMetadataRetriever.OPTION_CLOSEST_SYNC)
                ?: retriever.getFrameAtTime(500_000L, MediaMetadataRetriever.OPTION_CLOSEST_SYNC)
                ?: retriever.getFrameAtTime(0L)
                ?: return null
            try {
                val scaled = scaleBitmapDown(rawFrame, maxDim = 480)
                try {
                    val out = ByteArrayOutputStream(32 * 1024)
                    if (scaled.compress(Bitmap.CompressFormat.JPEG, 84, out)) {
                        out.toByteArray()
                    } else {
                        null
                    }
                } finally {
                    if (scaled !== rawFrame && !scaled.isRecycled) scaled.recycle()
                }
            } finally {
                if (!rawFrame.isRecycled) rawFrame.recycle()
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
}
