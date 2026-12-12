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
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.io.File
import java.net.URI
import java.util.Collections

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
    private const val LOW_RAM_CACHE_BYTES = 64L * 1024L * 1024L
    private const val STANDARD_CACHE_BYTES = 150L * 1024L * 1024L
    private const val LOW_RAM_MP4_PREBUFFER_BYTES = 1024L * 1024L // 1.0 MB
    private const val STANDARD_MP4_PREBUFFER_BYTES = 1_536L * 1024L // 1.5 MB
    private const val TURBO_MP4_PREBUFFER_BYTES = 2_560L * 1024L // 2.5 MB under Wi-Fi Turbo Mode
    private const val MAX_SINGLE_HLS_SEGMENT_BYTES = 3L * 1024L * 1024L // 3.0 MB cap per segment
    private const val MAX_PLAYLIST_BYTES = 512 * 1024 // 512 KB playlist safety limit
    private const val MAX_TRACKED_URLS = 18

    private const val DEFAULT_USER_AGENT =
        "Mozilla/5.0 (Linux; Android 15; Pixel 9) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Mobile Safari/537.36"

    private val HLS_BANDWIDTH_REGEX = Regex("""(?<![A-Z-])BANDWIDTH=(\d+)""", RegexOption.IGNORE_CASE)
    private val HLS_URI_ATTR_REGEX = Regex("""URI=(?:"([^"]+)"|'([^']+)'|([^,\s]+))""", RegexOption.IGNORE_CASE)

    private val cacheLock = Any()
    @Volatile
    private var simpleCache: SimpleCache? = null
    @Volatile
    private var activeCacheDirPath: String? = null
    private val prebufferedUrls: MutableSet<String> = Collections.synchronizedSet(LinkedHashSet())
    private val prebufferedCacheKeys: MutableMap<String, List<String>> = HashMap()

    private val warmupScope = CoroutineScope(
        SupervisorJob() + Dispatchers.IO + kotlinx.coroutines.CoroutineExceptionHandler { _, _ -> }
    )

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

    fun shouldConserveResources(
        context: Context?,
        isLowRam: Boolean = context?.let { DeviceMemoryProfile.detect(it.applicationContext).isLowRamDevice } ?: false
    ): Boolean {
        if (isLowRam) return true
        if (isBatterySaverActive(context)) return true
        if (isMeteredCellular(context) && !AuraApiClient.wifiTurboMode) return true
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
        synchronized(prebufferedUrls) {
            prebufferedUrls.clear()
            prebufferedCacheKeys.clear()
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
        val cache = getOrCreateCache(context)
        if (cache == null) {
            return DefaultDataSource.Factory(context.applicationContext, upstreamHttpFactory)
        }
        val cacheDataSourceFactory = CacheDataSource.Factory()
            .setCache(cache)
            .setUpstreamDataSourceFactory(upstreamHttpFactory)
            .setFlags(CacheDataSource.FLAG_IGNORE_CACHE_ON_ERROR)
        return DefaultDataSource.Factory(context.applicationContext, cacheDataSourceFactory)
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
        val cleanUrl = streamUrl.trim()
        if (cleanUrl.isBlank() || cleanUrl.startsWith("file://") || !cleanUrl.startsWith("http")) {
            return@withContext false
        }
        val cache = getOrCreateCache(context) ?: return@withContext false
        if (isTrackedAndStillCached(cache, cleanUrl)) {
            return@withContext true
        }
        val sourceBundle = buildPrebufferCacheDataSource(cache, headers)

        val conserve = shouldConserveResources(context, isLowRam)
        val turboActive = AuraApiClient.wifiTurboMode && !conserve
        try {
            if (isHlsUrl(cleanUrl)) {
                val primaryPlaylistText = fetchAndCachePlaylist(sourceBundle, cleanUrl)
                    ?: return@withContext false
                val maxSegments = when {
                    conserve -> 1
                    turboActive -> 3
                    else -> 2
                }
                var plan = parseHlsPrebufferPlan(cleanUrl, primaryPlaylistText, maxSegments = maxSegments, preferLowerBandwidth = conserve)
                val variantUrl = plan.variantPlaylistUrl
                if (!variantUrl.isNullOrBlank()) {
                    if (!currentCoroutineContext().isActive) return@withContext false
                    val variantText = fetchAndCachePlaylist(sourceBundle, variantUrl)
                        ?: return@withContext false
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
                    // Pipeline up to 2 HLS assets concurrently (each with its own CacheDataSource instance)
                    val concurrencyGate = Semaphore(permits = 2)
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
                    return@withContext true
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
        val dir = cacheDir(context)
        val dirPath = runCatching { dir.canonicalPath }.getOrDefault(dir.absolutePath)
        val beforeBytes = cacheSizeBytes(context)
        synchronized(prebufferedUrls) {
            prebufferedUrls.clear()
            prebufferedCacheKeys.clear()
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
                prebufferedCacheKeys.remove(url)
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
                    prebufferedCacheKeys.remove(evicted)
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
    }

    private fun buildPrebufferCacheDataSource(
        cache: SimpleCache,
        headers: Map<String, String>
    ): PrebufferDataSourceBundle {
        val props = HashMap<String, String>(headers.size + 3).apply {
            put("Referer", "${AuraApiClient.currentBase}/")
            put("Origin", AuraApiClient.currentBase)
            put("Accept", "*/*")
            putAll(headers)
        }
        val upstreamDataSource = AuraOkHttpDataSource.Factory { AuraApiClient.mediaStreamingHttpClient() }
            .setUserAgent(DEFAULT_USER_AGENT)
            .setDefaultRequestProperties(props)
            .createDataSource()
        val cacheDataSource = CacheDataSource.Factory()
            .setCache(cache)
            .setUpstreamDataSourceFactory { upstreamDataSource }
            .setFlags(CacheDataSource.FLAG_IGNORE_CACHE_ON_ERROR)
            .createDataSource()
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
        }
    }

    /**
     * Caches a full HLS asset (AES key, init segment, or TS/fMP4 chunk) using C.LENGTH_UNSET
     * so no HTTP Range header is sent on small keys/segments and cache metadata matches HlsMediaSource 1:1.
     */
    private suspend fun cacheWholeAssetWithCap(
        sourceBundle: PrebufferDataSourceBundle,
        url: String,
        maxBytes: Long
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
        val progressListener = CacheWriter.ProgressListener { _, bytesCached, _ ->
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
        }
    }

    internal fun isHlsUrl(url: String): Boolean {
        val lower = url.lowercase()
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
        val assets = LinkedHashSet<String>()
        fun extractUriAttr(line: String): String? {
            val match = HLS_URI_ATTR_REGEX.find(line) ?: return null
            return match.groupValues.drop(1).firstOrNull { it.isNotBlank() }
        }
        var segmentsAdded = 0
        val limit = maxSegments.coerceIn(1, 3)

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
