package com.aurastream.app.data

import android.content.Context
import android.util.Log
import androidx.annotation.OptIn
import androidx.core.net.toUri
import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import androidx.media3.database.StandaloneDatabaseProvider
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.datasource.cache.CacheDataSource
import androidx.media3.datasource.cache.CacheWriter
import androidx.media3.datasource.cache.LeastRecentlyUsedCacheEvictor
import androidx.media3.datasource.cache.SimpleCache
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.io.File
import java.net.URI
import java.util.Collections
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger

data class HlsPrebufferPlan(
    val variantPlaylistUrl: String? = null,
    val assetUrls: List<String> = emptyList()
)

/**
 * Bounded Media3 SimpleCache & silent next-episode pre-buffering engine.
 * Keeps temporary streaming pre-buffer strictly inside cacheDir/aura_video_prebuffer,
 * completely isolated from filesDir/offline_media so offline downloads are never touched.
 * This App Created by AAA. All rights reserved.
 */
@OptIn(UnstableApi::class)
object EpisodePrebufferManager {

    private const val TAG = "EpisodePrebuffer"
    private const val CACHE_DIR_NAME = "aura_video_prebuffer"
    private const val LOW_RAM_CACHE_BYTES = 160L * 1024L * 1024L
    private const val STANDARD_CACHE_BYTES = 640L * 1024L * 1024L
    private const val LOW_RAM_MP4_PREBUFFER_BYTES = 1024L * 1024L // 1.0 MB
    private const val STANDARD_MP4_PREBUFFER_BYTES = 2_048L * 1024L // 2.0 MB for instant scrubbing & zero startup stall
    private const val TURBO_MP4_PREBUFFER_BYTES = 3_072L * 1024L // 3.0 MB under Wi-Fi Turbo Mode
    private const val MAX_SINGLE_HLS_SEGMENT_BYTES = 6L * 1024L * 1024L // 6.0 MB cap per segment
    private const val MAX_FULL_EPISODE_CACHE_BYTES = 160L * 1024L * 1024L // 160 MB cap per 2-10 min episode
    internal const val MAX_FULL_HLS_SEGMENTS = 300
    private const val MAX_PLAYLIST_BYTES = 512 * 1024 // 512 KB playlist safety limit
    private const val MAX_TRACKED_URLS = 32

    private const val DEFAULT_USER_AGENT =
        "Mozilla/5.0 (Linux; Android 15; Pixel 9) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Mobile Safari/537.36"

    private val HLS_BANDWIDTH_REGEX = Regex("""(?<![A-Z-])BANDWIDTH=(\d+)""", RegexOption.IGNORE_CASE)
    private val HLS_URI_ATTR_REGEX = Regex("""URI=(?:"([^"]+)"|'([^']+)'|([^,\s]+))""", RegexOption.IGNORE_CASE)

    private val cacheLock = Any()
    @Volatile
    private var simpleCache: SimpleCache? = null
    @Volatile
    private var activeCacheDirPath: String? = null
    private class InFlightCacheTask(
        val deferred: Deferred<Boolean>,
        val waiters: AtomicInteger = AtomicInteger(1),
        val progressListeners: CopyOnWriteArrayList<(Float) -> Unit> = CopyOnWriteArrayList()
    ) {
        fun tryAcquireWaiter(): Boolean {
            while (true) {
                val cur = waiters.get()
                if (cur <= 0) return false
                if (waiters.compareAndSet(cur, cur + 1)) return true
            }
        }
    }

    private val prebufferedUrls: MutableSet<String> = Collections.synchronizedSet(LinkedHashSet())
    private val fullyCachedUrls: MutableSet<String> = Collections.synchronizedSet(LinkedHashSet())
    private val prebufferedCacheKeys: MutableMap<String, List<String>> = HashMap()
    private val cachedHlsVariants: MutableMap<String, String> = HashMap()
    private val inFlightPrebuffers = ConcurrentHashMap<String, InFlightCacheTask>()
    private val inFlightFullCaches = ConcurrentHashMap<String, InFlightCacheTask>()

    private val warmupScope = CoroutineScope(
        SupervisorJob() + Dispatchers.IO + kotlinx.coroutines.CoroutineExceptionHandler { _, _ -> }
    )

    internal fun cancelAllInFlightForOffline() {
        cancelAllInFlightCacheTasks("Offline-Only Mode")
    }

    private fun cancelAllInFlightCacheTasks(reason: String) {
        val prebuffers = inFlightPrebuffers.values.toList()
        inFlightPrebuffers.clear()
        val fullCaches = inFlightFullCaches.values.toList()
        inFlightFullCaches.clear()
        prebuffers.forEach { it.deferred.cancel(CancellationException(reason)) }
        fullCaches.forEach { it.deferred.cancel(CancellationException(reason)) }
    }

    private suspend fun coalesceCacheTask(
        registry: ConcurrentHashMap<String, InFlightCacheTask>,
        key: String,
        onProgress: ((Float) -> Unit)? = null,
        block: suspend (emitProgress: (Float) -> Unit) -> Boolean
    ): Boolean {
        while (true) {
            currentCoroutineContext().ensureActive()
            val existing = registry[key]
            if (existing != null && !existing.deferred.isCompleted && !existing.deferred.isCancelled && existing.tryAcquireWaiter()) {
                if (onProgress != null) existing.progressListeners.add(onProgress)
                var released = false
                return try {
                    existing.deferred.start()
                    existing.deferred.await()
                } catch (ce: CancellationException) {
                    released = true
                    if (existing.waiters.decrementAndGet() <= 0) {
                        existing.deferred.cancel(ce)
                        registry.remove(key, existing)
                    }
                    if (!currentCoroutineContext().isActive) throw ce
                    false
                } finally {
                    if (onProgress != null) existing.progressListeners.remove(onProgress)
                    if (!released) {
                        existing.waiters.decrementAndGet()
                    }
                }
            }
            lateinit var task: InFlightCacheTask
            val createdDeferred = warmupScope.async(start = CoroutineStart.LAZY) {
                try {
                    block { progress ->
                        task.progressListeners.forEach { listener ->
                            runCatching { listener(progress) }
                        }
                    }
                } finally {
                    registry.remove(key, task)
                }
            }
            task = InFlightCacheTask(createdDeferred)
            if (onProgress != null) task.progressListeners.add(onProgress)
            val prev = registry.putIfAbsent(key, task)
            if (prev == null) {
                createdDeferred.start()
                var released = false
                return try {
                    createdDeferred.await()
                } catch (ce: CancellationException) {
                    released = true
                    if (task.waiters.decrementAndGet() <= 0) {
                        createdDeferred.cancel(ce)
                        registry.remove(key, task)
                    }
                    if (!currentCoroutineContext().isActive) throw ce
                    false
                } finally {
                    if (onProgress != null) task.progressListeners.remove(onProgress)
                    if (!released) {
                        task.waiters.decrementAndGet()
                    }
                }
            } else {
                createdDeferred.cancel()
                if (prev.deferred.isCompleted || prev.deferred.isCancelled) {
                    registry.remove(key, prev)
                } else {
                    kotlinx.coroutines.yield()
                }
            }
        }
    }

    fun cacheDir(context: Context): File =
        File(context.applicationContext.cacheDir, CACHE_DIR_NAME)

    /**
     * Initializes SimpleCache + StandaloneDatabaseProvider off the main thread during app startup
     * so first-time ExoPlayer creation never blocks the UI thread on SQLite or disk scans.
     */
    fun warmUpCacheAsync(context: Context) {
        if (simpleCache != null) return
        val appCtx = context.applicationContext
        warmupScope.launch {
            getOrCreateCache(appCtx)
        }
    }

    fun maxCacheBytes(context: Context): Long {
        val budget = DeviceMemoryProfile.detect(context.applicationContext)
        return if (budget.isLowRamDevice) LOW_RAM_CACHE_BYTES else STANDARD_CACHE_BYTES
    }

    /**
     * Adaptive battery & network checks so background pre-buffering automatically conserves
     * battery and cellular data when Android Battery Saver or metered cellular is active.
     */
    fun isBatterySaverActive(context: Context?): Boolean {
        if (context == null) return false
        return runCatching {
            val pm = context.applicationContext.getSystemService(Context.POWER_SERVICE) as? android.os.PowerManager
            pm?.isPowerSaveMode == true
        }.getOrDefault(false)
    }

    fun isMeteredCellular(context: Context?): Boolean {
        if (context == null) return false
        return runCatching {
            val cm = context.applicationContext.getSystemService(Context.CONNECTIVITY_SERVICE) as? android.net.ConnectivityManager
                ?: return@runCatching false
            val net = cm.activeNetwork ?: return@runCatching false
            val caps = cm.getNetworkCapabilities(net) ?: return@runCatching false
            val onCellular = caps.hasTransport(android.net.NetworkCapabilities.TRANSPORT_CELLULAR) &&
                !caps.hasTransport(android.net.NetworkCapabilities.TRANSPORT_WIFI) &&
                !caps.hasTransport(android.net.NetworkCapabilities.TRANSPORT_ETHERNET)
            onCellular || (cm.isActiveNetworkMetered && !caps.hasTransport(android.net.NetworkCapabilities.TRANSPORT_WIFI))
        }.getOrDefault(false)
    }

    fun isStorageLowForPrebuffer(context: Context?, fullEpisode: Boolean = false): Boolean {
        if (context == null) return false
        val freeBytes = AuraRepository.queryAllocatableFreeBytesOrNull(context, cacheDir(context)) ?: return false
        val threshold = if (fullEpisode) {
            AuraRepository.MIN_FREE_STORAGE_RESERVE_BYTES * 2L // 100 MB floor for full-episode background cache
        } else {
            AuraRepository.MIN_FREE_STORAGE_RESERVE_BYTES // 50 MB floor for short opening prebuffer
        }
        return freeBytes < threshold
    }

    fun shouldConserveResources(
        context: Context?,
        isLowRam: Boolean = context?.let { DeviceMemoryProfile.detect(it.applicationContext).isLowRamDevice } ?: false
    ): Boolean {
        if (isLowRam) return true
        if (isBatterySaverActive(context)) return true
        if (isMeteredCellular(context) && !AuraApiClient.wifiTurboMode) return true
        if (isStorageLowForPrebuffer(context, fullEpisode = true)) return true
        return false
    }

    fun getOrCreateCache(context: Context): SimpleCache? {
        val appCtx = context.applicationContext
        val dir = cacheDir(appCtx)
        val dirPath = runCatching { dir.canonicalPath }.getOrDefault(dir.absolutePath)
        val existing = simpleCache
        if (existing != null && activeCacheDirPath == dirPath && dir.exists()) return existing
        return synchronized(cacheLock) {
            val locked = simpleCache
            if (locked != null && activeCacheDirPath == dirPath && dir.exists()) return locked
            if (locked != null) {
                runCatching { locked.release() }
                simpleCache = null
                activeCacheDirPath = null
            }
            runCatching {
                if (dir.exists() && !dir.isDirectory) {
                    runCatching { dir.delete() }
                }
                if (!dir.exists()) dir.mkdirs()
                val evictor = LeastRecentlyUsedCacheEvictor(maxCacheBytes(appCtx))
                val dbProvider = StandaloneDatabaseProvider(appCtx)
                SimpleCache(dir, evictor, dbProvider).also { created ->
                    simpleCache = created
                    activeCacheDirPath = dirPath
                }
            }.onFailure { err ->
                Log.w(TAG, "Unable to initialize SimpleCache; continuing without disk video cache", err)
            }.getOrNull()
        }
    }

    fun releaseCache() {
        cancelAllInFlightCacheTasks("SimpleCache released")
        synchronized(prebufferedUrls) {
            prebufferedUrls.clear()
            fullyCachedUrls.clear()
            prebufferedCacheKeys.clear()
            cachedHlsVariants.clear()
        }
        synchronized(cacheLock) {
            runCatching { simpleCache?.release() }
            simpleCache = null
            activeCacheDirPath = null
        }
    }

    /**
     * Wraps the HTTP upstream with a bounded Media3 CacheDataSource while preserving
     * DefaultDataSource routing so local file:// offline episodes bypass SimpleCache directly.
     */
    fun buildPlaybackDataSourceFactory(
        context: Context,
        upstreamHttpFactory: DataSource.Factory
    ): DataSource.Factory {
        val appCtx = context.applicationContext
        val lazyCacheFactory = DataSource.Factory {
            val cache = simpleCache ?: getOrCreateCache(appCtx)
            if (cache == null) {
                upstreamHttpFactory.createDataSource()
            } else {
                CacheDataSource.Factory()
                    .setCache(cache)
                    .setUpstreamDataSourceFactory(upstreamHttpFactory)
                    .setFlags(CacheDataSource.FLAG_IGNORE_CACHE_ON_ERROR)
                    .createDataSource()
            }
        }
        return DefaultDataSource.Factory(appCtx, lazyCacheFactory)
    }

    /**
     * Silently pre-buffers the opening seconds of an upcoming episode (HLS playlist + key + init + first segments,
     * or opening 1-1.5 MB of an MP4) into the shared SimpleCache so switching episodes starts instantaneously.
     */
    suspend fun prebufferEpisode(
        context: Context,
        streamUrl: String,
        headers: Map<String, String> = emptyMap(),
        isLowRam: Boolean = DeviceMemoryProfile.detect(context.applicationContext).isLowRamDevice
    ): Boolean = withContext(Dispatchers.IO) {
        if (AuraApiClient.offlineOnlyMode) {
            return@withContext false
        }
        val cleanUrl = streamUrl.trim()
        if (cleanUrl.isBlank() || cleanUrl.startsWith("file://") || !cleanUrl.startsWith("http")) {
            return@withContext false
        }
        val appCtx = context.applicationContext
        if (isStorageLowForPrebuffer(appCtx, fullEpisode = false)) {
            return@withContext false
        }
        val cache = getOrCreateCache(appCtx) ?: return@withContext false
        if (isTrackedAndStillCached(cache, cleanUrl)) {
            return@withContext true
        }
        coalesceCacheTask(inFlightPrebuffers, cleanUrl) { _ ->
            prebufferEpisodeInternal(appCtx, cache, cleanUrl, headers, isLowRam)
        }
    }

    private suspend fun prebufferEpisodeInternal(
        context: Context,
        cache: SimpleCache,
        cleanUrl: String,
        headers: Map<String, String>,
        isLowRam: Boolean
    ): Boolean {
        if (isTrackedAndStillCached(cache, cleanUrl)) return true
        val sourceBundle = buildPrebufferCacheDataSource(cache, headers)

        val conserve = shouldConserveResources(context, isLowRam)
        val turboActive = AuraApiClient.wifiTurboMode && !conserve
        return try {
            if (isHlsUrl(cleanUrl)) {
                val primaryPlaylistText = fetchAndCachePlaylist(sourceBundle, cleanUrl)
                    ?: return false
                val maxSegments = when {
                    conserve -> 1
                    turboActive -> 3
                    else -> 2
                }
                var plan = parseHlsPrebufferPlan(cleanUrl, primaryPlaylistText, maxSegments = maxSegments, preferLowerBandwidth = conserve)
                val variantUrl = plan.variantPlaylistUrl
                if (!variantUrl.isNullOrBlank()) {
                    if (!currentCoroutineContext().isActive) return false
                    val variantText = fetchAndCachePlaylist(sourceBundle, variantUrl)
                        ?: return false
                    synchronized(prebufferedUrls) {
                        cachedHlsVariants[cleanUrl] = variantUrl
                    }
                    plan = parseHlsPrebufferPlan(variantUrl, variantText, maxSegments = maxSegments, preferLowerBandwidth = conserve)
                }
                val warmedKeys = Collections.synchronizedList(mutableListOf<String>())
                if (plan.assetUrls.size <= 1 || conserve) {
                    for (assetUrl in plan.assetUrls) {
                        if (!currentCoroutineContext().isActive) throw CancellationException("Prebuffer cancelled")
                        val cached = cacheWholeAssetWithCap(
                            sourceBundle = sourceBundle,
                            url = assetUrl,
                            maxBytes = MAX_SINGLE_HLS_SEGMENT_BYTES
                        )
                        if (cached) warmedKeys.add(assetUrl)
                    }
                } else {
                    // Pipeline up to 3 HLS assets concurrently under Wi-Fi Turbo (2 standard)
                    val concurrencyGate = Semaphore(permits = if (turboActive) 3 else 2)
                    coroutineScope {
                        plan.assetUrls.map { assetUrl ->
                            async(Dispatchers.IO) {
                                concurrencyGate.withPermit {
                                    if (!currentCoroutineContext().isActive) throw CancellationException("Prebuffer cancelled")
                                    val assetSourceBundle = buildPrebufferCacheDataSource(cache, headers)
                                    val cached = cacheWholeAssetWithCap(
                                        sourceBundle = assetSourceBundle,
                                        url = assetUrl,
                                        maxBytes = MAX_SINGLE_HLS_SEGMENT_BYTES
                                    )
                                    if (cached) warmedKeys.add(assetUrl)
                                }
                            }
                        }.awaitAll()
                    }
                }
                if (warmedKeys.isNotEmpty() || plan.assetUrls.isEmpty()) {
                    val trackedKeys = synchronized(warmedKeys) {
                        if (warmedKeys.isNotEmpty()) {
                            warmedKeys.toList()
                        } else {
                            listOfNotNull(variantUrl?.takeIf { it.isNotBlank() }, cleanUrl)
                        }
                    }
                    rememberPrebufferedUrl(cleanUrl, trackedKeys)
                    if (!variantUrl.isNullOrBlank()) {
                        synchronized(prebufferedUrls) {
                            cachedHlsVariants[cleanUrl] = variantUrl
                        }
                    }
                    return true
                }
                false
            } else {
                val targetBytes = when {
                    conserve -> LOW_RAM_MP4_PREBUFFER_BYTES
                    turboActive -> TURBO_MP4_PREBUFFER_BYTES
                    else -> STANDARD_MP4_PREBUFFER_BYTES
                }
                val cached = cacheRangeIntoSimpleCache(
                    sourceBundle = sourceBundle,
                    url = cleanUrl,
                    maxBytes = targetBytes
                ) || cacheWholeAssetWithCap(
                    sourceBundle = sourceBundle,
                    url = cleanUrl,
                    maxBytes = targetBytes
                )
                if (cached) {
                    rememberPrebufferedUrl(cleanUrl, listOf(cleanUrl))
                }
                cached
            }
        } catch (ce: CancellationException) {
            throw ce
        } catch (e: Exception) {
            val safeUrl = AuraSecurityGuard.maskSecretDomains(cleanUrl)
            val safeMsg = AuraSecurityGuard.maskSecretDomains(e.message)
            Log.d(TAG, "Prebuffer skipped for $safeUrl: $safeMsg")
            false
        }
    }

    /**
     * Automatically caches the ENTIRE online episode (2-10 minute MP4 or HLS stream) into the
     * bounded Media3 SimpleCache while the user watches, enabling instant scrubbing/replay and
     * zero-extra-bandwidth audio extraction for synced English CC generation.
     */
    suspend fun cacheFullEpisode(
        context: Context,
        streamUrl: String,
        headers: Map<String, String> = emptyMap(),
        onProgress: ((Float) -> Unit)? = null
    ): Boolean = withContext(Dispatchers.IO) {
        if (AuraApiClient.offlineOnlyMode) {
            return@withContext false
        }
        val cleanUrl = streamUrl.trim()
        if (cleanUrl.isBlank()) return@withContext false
        if (cleanUrl.startsWith("file://")) {
            onProgress?.invoke(1f)
            return@withContext true
        }
        if (!cleanUrl.startsWith("http")) return@withContext false
        val appCtx = context.applicationContext
        if (isStorageLowForPrebuffer(appCtx, fullEpisode = true)) {
            return@withContext false
        }
        val cache = getOrCreateCache(appCtx) ?: return@withContext false
        if (isTrackedFullyCached(cache, cleanUrl)) {
            onProgress?.invoke(1f)
            return@withContext true
        }
        coalesceCacheTask(inFlightFullCaches, cleanUrl, onProgress = onProgress) { emitProgress ->
            cacheFullEpisodeInternal(appCtx, cache, cleanUrl, headers, emitProgress)
        }
    }

    private suspend fun cacheFullEpisodeInternal(
        context: Context,
        cache: SimpleCache,
        cleanUrl: String,
        headers: Map<String, String>,
        emitProgress: (Float) -> Unit
    ): Boolean {
        if (isTrackedFullyCached(cache, cleanUrl)) {
            emitProgress(1f)
            return true
        }

        val conserve = shouldConserveResources(context)
        val sourceBundle = buildPrebufferCacheDataSource(cache, headers)
        return try {
            if (isHlsUrl(cleanUrl)) {
                val primaryPlaylistText = fetchAndCachePlaylist(sourceBundle, cleanUrl)
                    ?: return false
                val audioRenditionUrl = EpisodeAudioExtractor.extractPreferredAudioRenditionUrl(
                    playlistUrl = cleanUrl,
                    playlistText = primaryPlaylistText
                )
                var plan = parseHlsPrebufferPlan(
                    playlistUrl = cleanUrl,
                    playlistText = primaryPlaylistText,
                    maxSegments = MAX_FULL_HLS_SEGMENTS,
                    preferLowerBandwidth = conserve
                )
                val variantUrl = plan.variantPlaylistUrl
                if (!variantUrl.isNullOrBlank()) {
                    if (!currentCoroutineContext().isActive) throw CancellationException("Full cache cancelled")
                    val variantText = fetchAndCachePlaylist(sourceBundle, variantUrl)
                        ?: return false
                    synchronized(prebufferedUrls) {
                        cachedHlsVariants[cleanUrl] = variantUrl
                    }
                    plan = parseHlsPrebufferPlan(
                        playlistUrl = variantUrl,
                        playlistText = variantText,
                        maxSegments = MAX_FULL_HLS_SEGMENTS,
                        preferLowerBandwidth = conserve
                    )
                }
                val audioAssets = if (!audioRenditionUrl.isNullOrBlank() && audioRenditionUrl != variantUrl) {
                    if (!currentCoroutineContext().isActive) throw CancellationException("Full cache cancelled")
                    val audioPlaylistText = fetchAndCachePlaylist(sourceBundle, audioRenditionUrl)
                    if (!audioPlaylistText.isNullOrBlank()) {
                        parseHlsPrebufferPlan(
                            playlistUrl = audioRenditionUrl,
                            playlistText = audioPlaylistText,
                            maxSegments = MAX_FULL_HLS_SEGMENTS,
                            preferLowerBandwidth = conserve
                        ).assetUrls
                    } else {
                        emptyList()
                    }
                } else {
                    emptyList()
                }
                val assets = (plan.assetUrls + audioAssets).distinct()
                if (assets.isEmpty()) {
                    emitProgress(1f)
                    return false
                }
                val warmedKeys = Collections.synchronizedList(mutableListOf<String>())
                val completedCount = AtomicInteger(0)
                val totalCount = assets.size.coerceAtLeast(1)
                val permits = when {
                    conserve -> 1
                    AuraApiClient.wifiTurboMode -> 4
                    else -> 3
                }
                val gate = Semaphore(permits = permits)
                coroutineScope {
                    assets.map { assetUrl ->
                        async(Dispatchers.IO) {
                            gate.withPermit {
                                if (!currentCoroutineContext().isActive) {
                                    throw CancellationException("Full cache cancelled")
                                }
                                val assetSourceBundle = buildPrebufferCacheDataSource(cache, headers)
                                val ok = cacheWholeAssetWithCap(
                                    sourceBundle = assetSourceBundle,
                                    url = assetUrl,
                                    maxBytes = MAX_SINGLE_HLS_SEGMENT_BYTES
                                )
                                if (ok) warmedKeys.add(assetUrl)
                                val done = completedCount.incrementAndGet()
                                emitProgress((done.toFloat() / totalCount.toFloat()).coerceIn(0f, 1f))
                            }
                        }
                    }.awaitAll()
                }
                val allOk = warmedKeys.size >= assets.size
                if (warmedKeys.isNotEmpty()) {
                    val tracked = synchronized(warmedKeys) {
                        buildList {
                            add(cleanUrl)
                            if (!variantUrl.isNullOrBlank()) add(variantUrl)
                            if (!audioRenditionUrl.isNullOrBlank()) add(audioRenditionUrl)
                            addAll(warmedKeys)
                        }
                    }
                    rememberPrebufferedUrl(cleanUrl, tracked)
                    synchronized(prebufferedUrls) {
                        if (!variantUrl.isNullOrBlank()) {
                            cachedHlsVariants[cleanUrl] = variantUrl
                        }
                        if (allOk) {
                            fullyCachedUrls.add(cleanUrl)
                        }
                    }
                }
                allOk
            } else {
                var reachedSizeCap = false
                val ok = cacheWholeAssetWithCap(
                    sourceBundle = sourceBundle,
                    url = cleanUrl,
                    maxBytes = MAX_FULL_EPISODE_CACHE_BYTES,
                    onBytesProgress = { reqLen, bytesCached ->
                        if (bytesCached >= MAX_FULL_EPISODE_CACHE_BYTES) {
                            reachedSizeCap = true
                        }
                        if (reqLen > 0L) {
                            emitProgress((bytesCached.toFloat() / reqLen.toFloat()).coerceIn(0f, 1f))
                        }
                    }
                )
                if (ok) {
                    rememberPrebufferedUrl(cleanUrl, listOf(cleanUrl))
                    if (!reachedSizeCap) {
                        synchronized(prebufferedUrls) { fullyCachedUrls.add(cleanUrl) }
                        emitProgress(1f)
                    }
                }
                ok && !reachedSizeCap
            }
        } catch (ce: CancellationException) {
            throw ce
        } catch (e: Exception) {
            val safeUrl = AuraSecurityGuard.maskSecretDomains(cleanUrl)
            val safeMsg = AuraSecurityGuard.maskSecretDomains(e.message)
            Log.d(TAG, "Full episode cache skipped for $safeUrl: $safeMsg")
            false
        }
    }

    fun isEpisodeFullyCached(context: Context, streamUrl: String): Boolean {
        val cleanUrl = streamUrl.trim()
        if (cleanUrl.startsWith("file://")) return true
        val cache = getOrCreateCache(context) ?: return false
        return isTrackedFullyCached(cache, cleanUrl)
    }

    internal fun getCachedHlsVariantUrl(masterPlaylistUrl: String): String? {
        val cleanUrl = masterPlaylistUrl.trim()
        if (cleanUrl.isBlank()) return null
        return synchronized(prebufferedUrls) { cachedHlsVariants[cleanUrl] }
    }

    /**
     * Reads a URL (playlist, key, or HLS segment) directly from Media3's SimpleCache in read-only
     * mode (zero write-lock contention with ExoPlayer or full-episode caching), falling back to
     * the shared OkHttp upstream when not yet cached.
     */
    internal suspend fun readAssetBytesFromCacheOrNetwork(
        context: Context,
        url: String,
        headers: Map<String, String> = emptyMap(),
        maxBytes: Long = MAX_SINGLE_HLS_SEGMENT_BYTES,
        byteRange: Pair<Long, Long>? = null
    ): ByteArray? = withContext(Dispatchers.IO) {
        val cleanUrl = url.trim()
        if (cleanUrl.isBlank() || !cleanUrl.startsWith("http")) return@withContext null
        val cache = getOrCreateCache(context) ?: return@withContext null
        val sourceBundle = buildPrebufferCacheDataSource(cache, headers, readOnlyCache = true)
        val ds = sourceBundle.cacheDataSource
        val ctx = currentCoroutineContext()
        val specBuilder = DataSpec.Builder().setUri(cleanUrl.toUri())
        if (byteRange != null) {
            val (start, end) = byteRange
            if (start >= 0L && end >= start) {
                specBuilder.setPosition(start).setLength(end - start + 1L)
            }
        }
        val spec = specBuilder.build()
        val out = ByteArrayOutputStream(16 * 1024)
        val buf = ByteArray(16 * 1024)
        val cancelHandle = ctx[Job]?.invokeOnCompletion { cause ->
            if (cause != null) sourceBundle.cancelUpstream()
        }
        try {
            if (!ctx.isActive) throw CancellationException("Cache read cancelled")
            ds.open(spec)
            var total = 0L
            while (ctx.isActive) {
                val n = ds.read(buf, 0, buf.size)
                if (n == C.RESULT_END_OF_INPUT || n < 0) break
                if (n > 0) {
                    total += n
                    if (total > maxBytes) return@withContext null
                    out.write(buf, 0, n)
                }
            }
            if (!ctx.isActive) throw CancellationException("Cache read cancelled")
            out.toByteArray()
        } catch (ce: CancellationException) {
            throw ce
        } catch (_: Exception) {
            if (!ctx.isActive) throw CancellationException("Cache read cancelled")
            null
        } finally {
            cancelHandle?.dispose()
            runCatching { ds.close() }
        }
    }

    /**
     * Copies a cached or streaming MP4 from Media3's SimpleCache (read-only cache mode so it never
     * contends for write locks with active playback) to a local temporary file for audio demuxing.
     */
    internal suspend fun copyStreamFromCacheOrNetworkToFile(
        context: Context,
        url: String,
        headers: Map<String, String> = emptyMap(),
        destFile: File,
        maxBytes: Long = MAX_FULL_EPISODE_CACHE_BYTES
    ): Boolean = withContext(Dispatchers.IO) {
        val cleanUrl = url.trim()
        if (cleanUrl.isBlank() || !cleanUrl.startsWith("http")) return@withContext false
        val cache = getOrCreateCache(context) ?: return@withContext false
        val sourceBundle = buildPrebufferCacheDataSource(cache, headers, readOnlyCache = true)
        val ds = sourceBundle.cacheDataSource
        val ctx = currentCoroutineContext()
        val spec = DataSpec.Builder().setUri(cleanUrl.toUri()).build()
        val buf = ByteArray(32 * 1024)
        val cancelHandle = ctx[Job]?.invokeOnCompletion { cause ->
            if (cause != null) sourceBundle.cancelUpstream()
        }
        try {
            if (!ctx.isActive) throw CancellationException("Cache copy cancelled")
            ds.open(spec)
            var total = 0L
            var exceededCap = false
            destFile.outputStream().buffered(64 * 1024).use { fos ->
                while (ctx.isActive) {
                    val n = ds.read(buf, 0, buf.size)
                    if (n == C.RESULT_END_OF_INPUT || n < 0) break
                    if (n > 0) {
                        total += n
                        if (total > maxBytes) {
                            exceededCap = true
                            break
                        }
                        fos.write(buf, 0, n)
                    }
                }
            }
            if (!ctx.isActive) throw CancellationException("Cache copy cancelled")
            if (exceededCap || total <= 4096L) {
                runCatching { destFile.delete() }
                false
            } else {
                true
            }
        } catch (ce: CancellationException) {
            runCatching { destFile.delete() }
            throw ce
        } catch (_: Exception) {
            runCatching { destFile.delete() }
            if (!ctx.isActive) throw CancellationException("Cache copy cancelled")
            false
        } finally {
            cancelHandle?.dispose()
            runCatching { ds.close() }
        }
    }

    fun cacheSizeBytes(context: Context): Long {
        val dir = cacheDir(context)
        val dirPath = runCatching { dir.canonicalPath }.getOrDefault(dir.absolutePath)
        val active = simpleCache
        if (active != null && activeCacheDirPath == dirPath && dir.exists()) {
            return runCatching { active.cacheSpace.coerceAtLeast(0L) }.getOrDefault(0L)
        }
        if (!dir.exists()) return 0L
        return runCatching {
            dir.walkTopDown().filter { it.isFile }.sumOf { it.length() }
        }.getOrDefault(0L)
    }

    /**
     * Safely evicts all cached video chunks without closing the active SimpleCache instance,
     * so ongoing or future ExoPlayer playback continues seamlessly.
     */
    fun clearCache(context: Context): Long {
        cancelAllInFlightCacheTasks("SimpleCache cleared")
        val dir = cacheDir(context)
        val dirPath = runCatching { dir.canonicalPath }.getOrDefault(dir.absolutePath)
        val beforeBytes = cacheSizeBytes(context)
        synchronized(prebufferedUrls) {
            prebufferedUrls.clear()
            fullyCachedUrls.clear()
            prebufferedCacheKeys.clear()
            cachedHlsVariants.clear()
        }
        synchronized(cacheLock) {
            val active = simpleCache
            if (active != null && activeCacheDirPath == dirPath && dir.exists()) {
                runCatching {
                    val keys = ArrayList(active.keys)
                    for (key in keys) {
                        runCatching { active.removeResource(key) }
                    }
                }
            } else {
                runCatching {
                    if (dir.exists()) {
                        dir.listFiles()?.forEach { child ->
                            if (child.isDirectory) child.deleteRecursively() else child.delete()
                        }
                    }
                }
            }
        }
        val afterBytes = cacheSizeBytes(context)
        return (beforeBytes - afterBytes).coerceAtLeast(0L)
    }

    private fun isTrackedFullyCached(cache: SimpleCache, url: String): Boolean {
        val keysToCheck: List<String>? = synchronized(prebufferedUrls) {
            if (!fullyCachedUrls.contains(url)) return false
            prebufferedCacheKeys[url]?.toList() ?: listOf(url)
        }
        if (keysToCheck.isNullOrEmpty()) return false
        val allPresent = keysToCheck.all { key ->
            runCatching {
                val contentLen = androidx.media3.datasource.cache.ContentMetadata.getContentLength(
                    cache.getContentMetadata(key)
                )
                if (contentLen > 0L) {
                    cache.isCached(key, 0L, contentLen)
                } else {
                    cache.getCachedBytes(key, 0L, 1L) > 0L
                }
            }.getOrDefault(false)
        }
        if (!allPresent) {
            synchronized(prebufferedUrls) {
                fullyCachedUrls.remove(url)
            }
        }
        return allPresent
    }

    private fun isTrackedAndStillCached(cache: SimpleCache, url: String): Boolean {
        val keysToCheck: List<String>? = synchronized(prebufferedUrls) {
            if (!prebufferedUrls.contains(url)) return false
            prebufferedCacheKeys[url]?.toList() ?: listOf(url)
        }
        if (keysToCheck.isNullOrEmpty()) return false
        val stillPresent = keysToCheck.any { key ->
            runCatching { cache.getCachedBytes(key, 0L, 1L) > 0L }.getOrDefault(false)
        }
        if (!stillPresent) {
            synchronized(prebufferedUrls) {
                prebufferedUrls.remove(url)
                fullyCachedUrls.remove(url)
                prebufferedCacheKeys.remove(url)
                cachedHlsVariants.remove(url)
            }
        }
        return stillPresent
    }

    private fun rememberPrebufferedUrl(url: String, cacheKeys: List<String> = listOf(url)) {
        val snapshotKeys = cacheKeys.toList()
        synchronized(prebufferedUrls) {
            if (prebufferedUrls.contains(url)) {
                prebufferedUrls.remove(url)
            } else if (prebufferedUrls.size >= MAX_TRACKED_URLS) {
                val iter = prebufferedUrls.iterator()
                if (iter.hasNext()) {
                    val evicted = iter.next()
                    iter.remove()
                    fullyCachedUrls.remove(evicted)
                    prebufferedCacheKeys.remove(evicted)
                    cachedHlsVariants.remove(evicted)
                }
            }
            prebufferedUrls.add(url)
            prebufferedCacheKeys[url] = snapshotKeys
        }
    }

    private class PrebufferDataSourceBundle(
        val cacheDataSource: CacheDataSource,
        private val upstreamDataSource: AuraOkHttpDataSource
    ) {
        fun cancelUpstream() {
            upstreamDataSource.cancelActiveCall()
        }

        fun resetCancellationForReuse() {
            upstreamDataSource.resetForNextRequest()
        }
    }

    private fun buildPrebufferCacheDataSource(
        cache: SimpleCache,
        headers: Map<String, String>,
        readOnlyCache: Boolean = false
    ): PrebufferDataSourceBundle {
        val props = AuraOkHttpDataSource.mergeHeadersCaseInsensitive(
            linkedMapOf(
                "Referer" to "${AuraApiClient.currentBase}/",
                "Origin" to AuraApiClient.currentBase,
                "Accept" to "*/*"
            ),
            headers
        )
        val upstreamDataSource = AuraOkHttpDataSource.Factory { AuraApiClient.mediaStreamingHttpClient() }
            .setUserAgent(DEFAULT_USER_AGENT)
            .setDefaultRequestProperties(props)
            .createDataSource()
        val factory = CacheDataSource.Factory()
            .setCache(cache)
            .setUpstreamDataSourceFactory { upstreamDataSource }
            .setFlags(CacheDataSource.FLAG_IGNORE_CACHE_ON_ERROR)
        if (readOnlyCache) {
            factory.setCacheWriteDataSinkFactory(null)
        }
        val cacheDataSource = factory.createDataSource()
        return PrebufferDataSourceBundle(
            cacheDataSource = cacheDataSource,
            upstreamDataSource = upstreamDataSource
        )
    }

    private suspend fun fetchAndCachePlaylist(
        sourceBundle: PrebufferDataSourceBundle,
        playlistUrl: String
    ): String? {
        val cacheDataSource = sourceBundle.cacheDataSource
        val ctx = currentCoroutineContext()
        val dataSpec = DataSpec.Builder()
            .setUri(playlistUrl.toUri())
            .build()
        val out = ByteArrayOutputStream(8192)
        val buf = ByteArray(8192)
        val cancelHandle = ctx[Job]?.invokeOnCompletion { cause ->
            if (cause != null) {
                sourceBundle.cancelUpstream()
            }
        }
        return try {
            if (!ctx.isActive) throw CancellationException("Prebuffer cancelled")
            cacheDataSource.open(dataSpec)
            var total = 0
            while (ctx.isActive) {
                val read = cacheDataSource.read(buf, 0, buf.size)
                if (read == C.RESULT_END_OF_INPUT || read < 0) break
                if (read > 0) {
                    total += read
                    if (total > MAX_PLAYLIST_BYTES) return null
                    out.write(buf, 0, read)
                }
            }
            if (!ctx.isActive) throw CancellationException("Prebuffer cancelled")
            val text = out.toString(Charsets.UTF_8.name())
            if (text.contains("#EXTM3U")) text else null
        } catch (ce: CancellationException) {
            throw ce
        } catch (_: Exception) {
            if (!ctx.isActive) throw CancellationException("Prebuffer cancelled")
            null
        } finally {
            cancelHandle?.dispose()
            runCatching { cacheDataSource.close() }
            if (hitCap && ctx.isActive) {
                sourceBundle.resetCancellationForReuse()
            }
        }
    }

    /**
     * Caches a full HLS asset (AES key, init segment, or TS/fMP4 chunk) using C.LENGTH_UNSET
     * so no HTTP Range header is sent on small keys/segments and cache metadata matches HlsMediaSource 1:1.
     */
    private suspend fun cacheWholeAssetWithCap(
        sourceBundle: PrebufferDataSourceBundle,
        url: String,
        maxBytes: Long,
        onBytesProgress: ((requestLength: Long, bytesCached: Long) -> Unit)? = null
    ): Boolean {
        val cacheDataSource = sourceBundle.cacheDataSource
        val ctx = currentCoroutineContext()
        val dataSpec = DataSpec.Builder()
            .setUri(url.toUri())
            .setPosition(0L)
            .setLength(C.LENGTH_UNSET.toLong())
            .build()
        var writerRef: CacheWriter? = null
        var hitCap = false
        val progressListener = CacheWriter.ProgressListener { requestLength, bytesCached, _ ->
            onBytesProgress?.invoke(requestLength, bytesCached)
            if (!ctx.isActive || bytesCached >= maxBytes) {
                hitCap = bytesCached >= maxBytes
                writerRef?.cancel()
                sourceBundle.cancelUpstream()
            }
        }
        val writer = CacheWriter(cacheDataSource, dataSpec, null, progressListener)
        writerRef = writer
        val cancelHandle = ctx[Job]?.invokeOnCompletion { cause ->
            if (cause != null) {
                writer.cancel()
                sourceBundle.cancelUpstream()
            }
        }
        return try {
            if (!ctx.isActive) throw CancellationException("Prebuffer cancelled")
            writer.cache()
            true
        } catch (ce: CancellationException) {
            writer.cancel()
            throw ce
        } catch (_: Exception) {
            if (!ctx.isActive) throw CancellationException("Prebuffer cancelled")
            hitCap
        } finally {
            cancelHandle?.dispose()
            runCatching { cacheDataSource.close() }
            if (hitCap && ctx.isActive) {
                sourceBundle.resetCancellationForReuse()
            }
        }
    }

    private suspend fun cacheRangeIntoSimpleCache(
        sourceBundle: PrebufferDataSourceBundle,
        url: String,
        maxBytes: Long
    ): Boolean {
        val cacheDataSource = sourceBundle.cacheDataSource
        val ctx = currentCoroutineContext()
        val dataSpec = DataSpec.Builder()
            .setUri(url.toUri())
            .setPosition(0L)
            .setLength(maxBytes)
            .build()
        var writerRef: CacheWriter? = null
        val progressListener = CacheWriter.ProgressListener { _, _, _ ->
            if (!ctx.isActive) {
                writerRef?.cancel()
                sourceBundle.cancelUpstream()
            }
        }
        val writer = CacheWriter(cacheDataSource, dataSpec, null, progressListener)
        writerRef = writer
        val cancelHandle = ctx[Job]?.invokeOnCompletion { cause ->
            if (cause != null) {
                writer.cancel()
                sourceBundle.cancelUpstream()
            }
        }
        return try {
            if (!ctx.isActive) throw CancellationException("Prebuffer cancelled")
            writer.cache()
            true
        } catch (ce: CancellationException) {
            writer.cancel()
            throw ce
        } catch (_: Exception) {
            if (!ctx.isActive) throw CancellationException("Prebuffer cancelled")
            false
        } finally {
            cancelHandle?.dispose()
            runCatching { cacheDataSource.close() }
            if (hitCap && ctx.isActive) {
                sourceBundle.resetCancellationForReuse()
            }
        }
    }

    internal fun isHlsUrl(url: String): Boolean {
        val lower = url.lowercase(Locale.ROOT)
        return lower.contains(".m3u8") || lower.contains("/hls/") || lower.contains("format=hls")
    }

    internal fun resolveUrl(baseUrl: String, ref: String): String {
        val trimmed = ref.trim()
        if (trimmed.isEmpty()) return ""
        if (trimmed.startsWith("http://", ignoreCase = true) || trimmed.startsWith("https://", ignoreCase = true)) {
            return trimmed
        }
        val cleanBase = baseUrl.trim()
        if (trimmed.startsWith("//")) {
            val scheme = if (cleanBase.startsWith("http://", ignoreCase = true)) "http:" else "https:"
            return "$scheme$trimmed"
        }
        val resolvedViaUri = runCatching {
            URI(cleanBase).resolve(trimmed).toString()
        }.getOrNull()
        if (!resolvedViaUri.isNullOrBlank() &&
            (resolvedViaUri.startsWith("http://", ignoreCase = true) || resolvedViaUri.startsWith("https://", ignoreCase = true))
        ) {
            return resolvedViaUri
        }
        // Fallback for signed CDN URLs whose query string contains unencoded characters (e.g., '|', '[', ']')
        val baseWithoutQuery = cleanBase.substringBefore('#').substringBefore('?')
        if (trimmed.startsWith("/")) {
            val schemeEnd = baseWithoutQuery.indexOf("://")
            if (schemeEnd > 0) {
                val hostEnd = baseWithoutQuery.indexOf('/', startIndex = schemeEnd + 3)
                val origin = if (hostEnd > 0) baseWithoutQuery.substring(0, hostEnd) else baseWithoutQuery
                return "$origin$trimmed"
            }
        }
        val lastSlash = baseWithoutQuery.lastIndexOf('/')
        return if (lastSlash > baseWithoutQuery.indexOf("://") + 2) {
            "${baseWithoutQuery.substring(0, lastSlash + 1)}$trimmed"
        } else {
            trimmed
        }
    }

    /**
     * Pure HLS playlist parser for pre-buffering.
     * - For master playlists: picks a suitable variant playlist URL.
     * - For media playlists: returns AES key URI, init map URI, and the first [maxSegments] segments in order.
     */
    internal fun parseHlsPrebufferPlan(
        playlistUrl: String,
        playlistText: String,
        maxSegments: Int = 2,
        preferLowerBandwidth: Boolean = false
    ): HlsPrebufferPlan {
        if (!playlistText.contains("#EXTM3U") || maxSegments <= 0) return HlsPrebufferPlan()
        val lines = playlistText.lineSequence().map { it.trim() }.filter { it.isNotEmpty() }.toList()

        // 1. Detect master playlist (#EXT-X-STREAM-INF)
        val variants = mutableListOf<Pair<Long, String>>()
        var pendingBandwidth: Long? = null
        for (line in lines) {
            if (line.startsWith("#EXT-X-STREAM-INF", ignoreCase = true)) {
                pendingBandwidth = HLS_BANDWIDTH_REGEX.find(line)?.groupValues?.getOrNull(1)?.toLongOrNull() ?: 0L
            } else if (!line.startsWith("#") && pendingBandwidth != null) {
                val resolved = resolveUrl(playlistUrl, line)
                if (resolved.isNotBlank()) {
                    variants.add(pendingBandwidth to resolved)
                }
                pendingBandwidth = null
            }
        }
        if (variants.isNotEmpty()) {
            val sorted = variants.sortedBy { it.first }
            val chosen = if (preferLowerBandwidth) {
                sorted.first().second
            } else {
                // Pick middle/balanced stream for fast startup + sharp quality
                sorted[sorted.size / 2].second
            }
            return HlsPrebufferPlan(variantPlaylistUrl = chosen)
        }

        // 2. Media playlist: collect key URI, init map URI, and opening N segments
        if (lines.any { it.startsWith("#EXT-X-BYTERANGE", ignoreCase = true) || it.contains("BYTERANGE=", ignoreCase = true) }) {
            return HlsPrebufferPlan(assetUrls = emptyList())
        }
        val assets = LinkedHashSet<String>()
        fun extractUriAttr(line: String): String? {
            val match = HLS_URI_ATTR_REGEX.find(line) ?: return null
            return match.groupValues.drop(1).firstOrNull { it.isNotBlank() }
        }
        var segmentsAdded = 0
        val limit = maxSegments.coerceIn(1, MAX_FULL_HLS_SEGMENTS)

        for (line in lines) {
            when {
                line.startsWith("#EXT-X-KEY", ignoreCase = true) -> {
                    if (!line.contains("METHOD=NONE", ignoreCase = true)) {
                        val ref = extractUriAttr(line)
                        if (!ref.isNullOrBlank()) {
                            val resolved = resolveUrl(playlistUrl, ref)
                            if (resolved.startsWith("http")) assets.add(resolved)
                        }
                    }
                }
                line.startsWith("#EXT-X-MAP", ignoreCase = true) -> {
                    val ref = extractUriAttr(line)
                    if (!ref.isNullOrBlank()) {
                        val resolved = resolveUrl(playlistUrl, ref)
                        if (resolved.startsWith("http")) assets.add(resolved)
                    }
                }
                !line.startsWith("#") -> {
                    if (segmentsAdded < limit) {
                        val resolved = resolveUrl(playlistUrl, line)
                        if (resolved.startsWith("http")) {
                            assets.add(resolved)
                            segmentsAdded++
                        }
                    }
                }
            }
            if (segmentsAdded >= limit) break
        }
        return HlsPrebufferPlan(assetUrls = assets.toList())
    }
}
