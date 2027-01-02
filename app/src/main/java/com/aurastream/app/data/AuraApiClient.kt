package com.aurastream.app.data

import android.content.Context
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
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.withContext
import okhttp3.ConnectionPool
import okhttp3.Dispatcher
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Proxy
import java.net.Socket
import java.net.URI
import java.net.URLEncoder
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit

/**
 * Real AuraStream Upstream API Client with dynamic edge mirror failover.
 * Supports direct REST, /api/edge/request envelope, and dx150-edge-v1 (ECDH P-256 + HKDF-SHA256 + AES-GCM).
 * Contains zero mock catalogs, zero placeholder covers, and zero sample videos.
 * This App Created by AAA. All rights reserved.
 */
object AuraApiClient {

    val DEFAULT_BASE: String
        get() = AuraSecurityGuard.resolveUpstreamNode1Url()
    val DEFAULT_BASE_URL: String
        get() = DEFAULT_BASE
    private val PUBLISH_PAGE_URL: String
        get() = AuraSecurityGuard.resolvePublishJsUrl()
    private val PUBLISH_HTML_URL: String
        get() = AuraSecurityGuard.resolvePublishHtmlUrl()
    internal const val USER_AGENT =
        "Mozilla/5.0 (Linux; Android 15; Pixel 9) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Mobile Safari/537.36"

    val FIXED_LINES: List<LineItem> by lazy {
        listOf(
            LineItem("Aura Cloud Node Alpha", AuraSecurityGuard.resolveUpstreamNode1Url(), "Aura Cloud Node Alpha", "main"),
            LineItem("Aura Cloud Node Beta", AuraSecurityGuard.resolveUpstreamNode2Url(), "Aura Cloud Node Beta", "main"),
            LineItem("Aura Cloud Node Gamma", AuraSecurityGuard.resolveUpstreamNode3Url(), "Aura Cloud Node Gamma", "main")
        )
    }

    val BUILTIN_LINES: List<LineItem>
        get() = availableLines()

    @Volatile
    private var discoveredLines: List<LineItem> = emptyList()

    @Volatile
    private var lastMirrorDiscoveryMonoMs: Long? = null

    @Volatile
    var currentBase: String = DEFAULT_BASE
        private set

    @Volatile
    var isCustomLine: Boolean = false
        private set

    private val lineEpoch = java.util.concurrent.atomic.AtomicInteger(0)

    @Volatile
    var proxyMode: ProxyMode = ProxyMode.SYSTEM

    @Volatile
    var customProxyUrl: String = ""

    @Volatile
    var strictSecurity: Boolean = false

    @Volatile
    var preferHevc: Boolean = true

    @Volatile
    var autoLineFailover: Boolean = true

    @Volatile
    var wifiTurboMode: Boolean = true

    @Volatile
    var isLivePlaybackActive: Boolean = false

    @Volatile
    var offlineOnlyMode: Boolean = false
        private set

    fun setOfflineOnlyMode(enabled: Boolean) {
        if (offlineOnlyMode == enabled) return
        offlineOnlyMode = enabled
        if (enabled) {
            cancelAndClearInFlightRequests(includeBackgroundClients = true)
        }
    }

    internal fun isKnownLineUrl(url: String): Boolean =
        FIXED_LINES.any { it.url == url } || discoveredLines.any { it.url == url }

    @Volatile
    var lastNetworkError: String? = null
        private set

    fun clearLastNetworkError() {
        lastNetworkError = null
    }

    var baseLineUrl: String
        get() = currentBase
        set(value) {
            setLine(value, custom = !isKnownLineUrl(value))
        }

    private val memoryCache = ConcurrentHashMap<String, Pair<Long, Any>>()
    private val inFlightRequests = ConcurrentHashMap<String, Deferred<Any?>>()
    private val inFlightScope = CoroutineScope(
        SupervisorJob() + Dispatchers.IO + kotlinx.coroutines.CoroutineExceptionHandler { _, _ -> }
    )
    internal val dxSessions = ConcurrentHashMap<String, Dx150Session>()
    internal val dxHandshakeLocks = ConcurrentHashMap<String, Mutex>()
    private val hostCooldownUntilMs = ConcurrentHashMap<String, Long>()
    private val edgeEnvelopeDisabledHosts = ConcurrentHashMap.newKeySet<String>()
    internal val parallelRangeDisabledHosts = ConcurrentHashMap.newKeySet<String>()
    private val parallelRangeDisabledHostLock = Any()

    internal fun recordParallelRangeDisabledHost(host: String) {
        val clean = host.trim()
        if (clean.isEmpty()) return
        synchronized(parallelRangeDisabledHostLock) {
            if (parallelRangeDisabledHosts.size >= 64 && !parallelRangeDisabledHosts.contains(clean)) {
                parallelRangeDisabledHosts.clear()
            }
            parallelRangeDisabledHosts.add(clean)
        }
    }

    internal fun getOrCreateDxHandshakeLock(base: String): Mutex {
        return synchronized(dxHandshakeLocks) {
            val lock = dxHandshakeLocks.computeIfAbsent(base) { Mutex() }
            if (dxHandshakeLocks.size > 32) {
                pruneDxHandshakeLocksLocked(keepKey = base, maxEntries = 32)
            }
            lock
        }
    }

    internal fun pruneDxHandshakeLocks(keepKey: String? = null, maxEntries: Int = 32) {
        synchronized(dxHandshakeLocks) {
            pruneDxHandshakeLocksLocked(keepKey = keepKey, maxEntries = maxEntries)
        }
    }

    private fun pruneDxHandshakeLocksLocked(keepKey: String? = null, maxEntries: Int = 32) {
        if (dxHandshakeLocks.size <= maxEntries) return
        val iterator = dxHandshakeLocks.entries.iterator()
        while (dxHandshakeLocks.size > maxEntries && iterator.hasNext()) {
            val entry = iterator.next()
            if (entry.key != keepKey && !entry.value.isLocked) {
                iterator.remove()
            }
        }
    }

    private val monotonicOriginNs: Long = System.nanoTime()
    internal fun monotonicMs(): Long =
        ((System.nanoTime() - monotonicOriginNs) / 1_000_000L).coerceAtLeast(0L) + 1L

    private fun isCacheEntryValid(expiresAtMonoMs: Long, nowMonoMs: Long = monotonicMs()): Boolean =
        (expiresAtMonoMs - nowMonoMs) > 0L

    @Suppress("UNCHECKED_CAST")
    private fun <T> getValidMemoryCache(key: String): T? {
        val cached = memoryCache[key] ?: return null
        return if (isCacheEntryValid(cached.first)) cached.second as? T else null
    }

    /**
     * Coalesces concurrent identical network fetches onto a single supervised coroutine so
     * parallel UI/preload/prebuffer requests never duplicate HTTP or ECDH handshakes.
     */
    @Suppress("UNCHECKED_CAST")
    internal suspend fun <T> coalesceInFlight(
        key: String,
        forceRefresh: Boolean = false,
        block: suspend () -> T
    ): T {
        if (forceRefresh) {
            return withContext(Dispatchers.IO) { block() }
        }
        var cancelledRetries = 0
        while (true) {
            currentCoroutineContext().ensureActive()
            val existing = inFlightRequests[key]
            if (existing != null) {
                if (!existing.isCompleted && !existing.isCancelled) {
                    existing.start()
                    try {
                        return existing.await() as T
                    } catch (ce: CancellationException) {
                        currentCoroutineContext().ensureActive()
                        inFlightRequests.remove(key, existing)
                        if (cancelledRetries++ < 1) continue
                        throw ce
                    }
                }
                // Evict stale completed/failed/cancelled deferred before starting a fresh request
                inFlightRequests.remove(key, existing)
            }
            lateinit var candidate: Deferred<Any?>
            candidate = inFlightScope.async(start = CoroutineStart.LAZY) {
                try {
                    block() as Any?
                } finally {
                    inFlightRequests.remove(key, candidate)
                }
            }
            val raced = inFlightRequests.putIfAbsent(key, candidate)
            if (raced == null) {
                candidate.invokeOnCompletion {
                    inFlightRequests.remove(key, candidate)
                }
                candidate.start()
                try {
                    return candidate.await() as T
                } catch (ce: CancellationException) {
                    currentCoroutineContext().ensureActive()
                    inFlightRequests.remove(key, candidate)
                    if (cancelledRetries++ < 1) continue
                    throw ce
                }
            } else {
                candidate.cancel()
                if (!raced.isCompleted && !raced.isCancelled) {
                    raced.start()
                    try {
                        return raced.await() as T
                    } catch (ce: CancellationException) {
                        currentCoroutineContext().ensureActive()
                        inFlightRequests.remove(key, raced)
                        if (cancelledRetries++ < 1) continue
                        throw ce
                    }
                }
                inFlightRequests.remove(key, raced)
            }
        }
    }

    // JSON parsing helpers and Dx150Session live in AuraApiParsers.kt and AuraApiDx150Tunnel.kt.

    fun availableLines(): List<LineItem> {
        val merged = linkedMapOf<String, LineItem>()
        if (isCustomLine &&
            !isKnownLineUrl(currentBase) &&
            (currentBase.startsWith("https://") || (!strictSecurity && currentBase.startsWith("http://")))
        ) {
            val host = runCatching { URI(currentBase).host ?: currentBase }.getOrDefault(currentBase)
            merged[currentBase] = LineItem("Custom Line", currentBase, host, "custom")
        }
        FIXED_LINES.forEach { merged.putIfAbsent(it.url, it) }
        discoveredLines.forEach { merged.putIfAbsent(it.url, it) }
        return merged.values.toList()
    }

    @Volatile
    private var sharedBaseClient: OkHttpClient = createBaseHttpClient()
    @Volatile
    private var sharedStreamingClient: OkHttpClient? = null
    @Volatile
    private var sharedDownloadClient: OkHttpClient? = null
    private val timeoutClients = ConcurrentHashMap<Long, OkHttpClient>()
    private val derivedClients = ConcurrentHashMap<String, OkHttpClient>()

    private fun applyProxyConfig(builder: OkHttpClient.Builder): OkHttpClient.Builder {
        when (proxyMode) {
            ProxyMode.OFF -> builder.proxy(Proxy.NO_PROXY)
            ProxyMode.CUSTOM -> {
                parseProxy(customProxyUrl)?.let { builder.proxy(it) }
                parseProxyCredentials(customProxyUrl)?.let { (user, pass) ->
                    val basic = okhttp3.Credentials.basic(user, pass)
                    builder.proxyAuthenticator { _, response ->
                        if (response.request.header("Proxy-Authorization") != null) {
                            null
                        } else {
                            response.request.newBuilder()
                                .header("Proxy-Authorization", basic)
                                .build()
                        }
                    }
                }
            }
            ProxyMode.SYSTEM -> Unit
        }
        return builder
    }

    internal fun getDerivedHttpClient(
        key: String,
        configure: OkHttpClient.Builder.() -> Unit
    ): OkHttpClient {
        val signature = "${proxyMode.name}|$customProxyUrl|$wifiTurboMode|$key"
        derivedClients[signature]?.let { return it }
        return synchronized(this) {
            derivedClients[signature]?.let { return@synchronized it }
            if (derivedClients.size >= 16) {
                val oldestKey = derivedClients.keys.firstOrNull()
                val evicted = if (oldestKey != null) derivedClients.remove(oldestKey) else null
                if (evicted != null) {
                    runCatching { evicted.connectionPool.evictAll() }
                    if (evicted.dispatcher !== sharedBaseClient.dispatcher) {
                        runCatching { evicted.dispatcher.executorService.shutdown() }
                    }
                }
            }
            sharedBaseClient.newBuilder()
                .apply(configure)
                .build()
                .also { derivedClients[signature] = it }
        }
    }

    private fun createBaseHttpClient(): OkHttpClient {
        val turbo = wifiTurboMode
        val builder = OkHttpClient.Builder()
            .dispatcher(Dispatcher().apply {
                maxRequests = if (turbo) 64 else 32
                maxRequestsPerHost = if (turbo) 20 else 10
            })
            .connectionPool(
                ConnectionPool(
                    if (turbo) 20 else 10,
                    if (turbo) 60L else 45L,
                    TimeUnit.SECONDS
                )
            )
            .connectTimeout(if (turbo) 10L else 12L, TimeUnit.SECONDS)
            .readTimeout(15, TimeUnit.SECONDS)
            .writeTimeout(12, TimeUnit.SECONDS)
            .pingInterval(20, TimeUnit.SECONDS)
            .retryOnConnectionFailure(true)
            .followRedirects(true)
            .followSslRedirects(true)

        return applyProxyConfig(builder).build()
    }

    private fun createDownloadHttpClient(): OkHttpClient {
        val turbo = wifiTurboMode
        val isLowRam = DeviceMemoryProfile.current().isLowRamDevice
        val maxReqs = when {
            isLowRam -> 48
            turbo -> 96
            else -> 64
        }
        val maxPerHost = when {
            isLowRam -> 16
            turbo -> 32
            else -> 20
        }
        val builder = OkHttpClient.Builder()
            .dispatcher(Dispatcher().apply {
                maxRequests = maxReqs
                maxRequestsPerHost = maxPerHost
            })
            .connectionPool(
                ConnectionPool(
                    if (isLowRam) 16 else 32,
                    120L,
                    TimeUnit.SECONDS
                )
            )
            .connectTimeout(12L, TimeUnit.SECONDS)
            .readTimeout(30L, TimeUnit.SECONDS)
            .writeTimeout(20L, TimeUnit.SECONDS)
            .pingInterval(15L, TimeUnit.SECONDS)
            .retryOnConnectionFailure(true)
            .followRedirects(true)
            .followSslRedirects(true)

        return applyProxyConfig(builder).build()
    }

    fun buildHttpClient(timeoutSec: Long = 10L): OkHttpClient {
        val safeTimeoutSec = timeoutSec.coerceIn(1L, 120L)
        synchronized(this) {
            timeoutClients[safeTimeoutSec]?.let { return it }
            if (timeoutClients.size >= 16) {
                val oldestKey = timeoutClients.keys.firstOrNull()
                if (oldestKey != null) {
                    timeoutClients.remove(oldestKey)
                }
            }
            return sharedBaseClient.newBuilder()
                .connectTimeout(safeTimeoutSec, TimeUnit.SECONDS)
                .readTimeout(safeTimeoutSec, TimeUnit.SECONDS)
                .writeTimeout(safeTimeoutSec, TimeUnit.SECONDS)
                .callTimeout(safeTimeoutSec + 10L, TimeUnit.SECONDS)
                .build()
                .also { timeoutClients[safeTimeoutSec] = it }
        }
    }

    private fun createStreamingHttpClient(): OkHttpClient {
        val turbo = wifiTurboMode
        val isLowRam = DeviceMemoryProfile.current().isLowRamDevice
        val builder = OkHttpClient.Builder()
            .dispatcher(Dispatcher().apply {
                maxRequests = if (turbo) 64 else if (isLowRam) 24 else 40
                maxRequestsPerHost = if (turbo) 24 else if (isLowRam) 10 else 16
            })
            .connectionPool(
                ConnectionPool(
                    if (turbo) 24 else if (isLowRam) 10 else 16,
                    90L,
                    TimeUnit.SECONDS
                )
            )
            .connectTimeout(6L, TimeUnit.SECONDS)
            .readTimeout(15L, TimeUnit.SECONDS)
            .writeTimeout(12L, TimeUnit.SECONDS)
            .pingInterval(15L, TimeUnit.SECONDS)
            .retryOnConnectionFailure(true)
            .followRedirects(true)
            .followSslRedirects(true)

        return applyProxyConfig(builder).build()
    }

    /**
     * Dedicated HTTP client for thumbnail/poster fetching so cover bursts keep warm CDN sockets
     * without evicting API JSON or video streaming connections.
     */
    fun createCoverHttpClient(): OkHttpClient {
        val turbo = wifiTurboMode
        val isLowRam = DeviceMemoryProfile.current().isLowRamDevice
        val builder = OkHttpClient.Builder()
            .dispatcher(Dispatcher().apply {
                maxRequests = if (turbo) 64 else if (isLowRam) 24 else 48
                maxRequestsPerHost = if (turbo) 20 else if (isLowRam) 10 else 16
            })
            .connectionPool(
                ConnectionPool(
                    if (turbo) 20 else if (isLowRam) 10 else 16,
                    90L,
                    TimeUnit.SECONDS
                )
            )
            .connectTimeout(6L, TimeUnit.SECONDS)
            .readTimeout(8L, TimeUnit.SECONDS)
            .writeTimeout(8L, TimeUnit.SECONDS)
            .retryOnConnectionFailure(true)
            .followRedirects(true)
            .followSslRedirects(true)

        return applyProxyConfig(builder).build()
    }

    fun mediaStreamingHttpClient(): OkHttpClient {
        sharedStreamingClient?.let { return it }
        return synchronized(this) {
            sharedStreamingClient ?: createStreamingHttpClient().also { sharedStreamingClient = it }
        }
    }

    /**
     * Dedicated high-throughput HTTP client for background/offline episode downloads.
     * Isolated Dispatcher + ConnectionPool prevents API, cover-art, and player traffic
     * from starving concurrent segment/range downloads and keeps CDN sockets warm.
     */
    fun downloadHttpClient(): OkHttpClient {
        sharedDownloadClient?.let { return it }
        return synchronized(this) {
            sharedDownloadClient ?: createDownloadHttpClient().also { sharedDownloadClient = it }
        }
    }

    internal fun resolveHlsWorkerPermits(isLowRam: Boolean, turbo: Boolean): Int = when {
        isLivePlaybackActive -> 2
        isLowRam -> 4
        turbo -> 8
        else -> 6
    }

    internal fun resolveMp4ParallelParts(totalBytes: Long, isLowRam: Boolean, turbo: Boolean): Int = when {
        isLivePlaybackActive -> 2
        isLowRam -> if (totalBytes >= 8L * 1024L * 1024L) 3 else 2
        turbo -> if (totalBytes >= 6L * 1024L * 1024L) 6 else 4
        else -> if (totalBytes >= 6L * 1024L * 1024L) 4 else 3
    }

    internal fun resolveDownloadReadBufferBytes(isLowRam: Boolean, turbo: Boolean): Int = when {
        isLowRam -> 32 * 1024
        turbo -> 128 * 1024
        else -> 64 * 1024
    }

    internal fun resolveDownloadWriteBufferBytes(isLowRam: Boolean, turbo: Boolean): Int = when {
        isLowRam -> 64 * 1024
        turbo -> 256 * 1024
        else -> 128 * 1024
    }

    internal fun parseProxy(raw: String): Proxy? {
        if (raw.isBlank()) return null
        return try {
            val normalized = if (raw.contains("://")) raw else "http://$raw"
            val uri = URI(normalized)
            val host = uri.host ?: return null
            val port = if (uri.port > 0) uri.port else 8080
            val type = if (uri.scheme?.startsWith("socks", ignoreCase = true) == true) {
                Proxy.Type.SOCKS
            } else {
                Proxy.Type.HTTP
            }
            Proxy(type, InetSocketAddress.createUnresolved(host, port))
        } catch (_: Exception) {
            null
        }
    }

    internal fun parseProxyCredentials(raw: String): Pair<String, String>? {
        if (raw.isBlank()) return null
        return try {
            val normalized = if (raw.contains("://")) raw else "http://$raw"
            val userInfo = URI(normalized).rawUserInfo?.takeIf { it.isNotEmpty() } ?: return null
            val sep = userInfo.indexOf(':')
            if (sep <= 0) return null
            val user = java.net.URLDecoder.decode(userInfo.substring(0, sep), "UTF-8")
            val pass = java.net.URLDecoder.decode(userInfo.substring(sep + 1), "UTF-8")
            if (user.isEmpty()) null else user to pass
        } catch (_: Exception) {
            null
        }
    }

    fun setLine(url: String, custom: Boolean = false) {
        val cleaned = url.trim().trimEnd('/')
        if (cleaned.startsWith("https://") || (!strictSecurity && cleaned.startsWith("http://"))) {
            val changed = currentBase != cleaned || isCustomLine != custom
            currentBase = cleaned
            isCustomLine = custom
            if (changed) {
                lineEpoch.incrementAndGet()
                memoryCache.clear()
                hostCooldownUntilMs.clear()
                edgeEnvelopeDisabledHosts.clear()
                cancelAndClearInFlightRequests()
            }
        }
    }

    fun resetLine() {
        currentBase = DEFAULT_BASE
        isCustomLine = false
        lineEpoch.incrementAndGet()
        memoryCache.clear()
        dxSessions.clear()
        hostCooldownUntilMs.clear()
        edgeEnvelopeDisabledHosts.clear()
        discoveredLines = emptyList()
        lastMirrorDiscoveryMonoMs = null
        lastNetworkError = null
        cancelAndClearInFlightRequests()
    }

    private fun cancelAndClearInFlightRequests(includeBackgroundClients: Boolean = false) {
        val keys = inFlightRequests.keys.toList()
        for (k in keys) {
            inFlightRequests.remove(k)?.cancel()
        }
        runCatching { sharedBaseClient.dispatcher.cancelAll() }
        runCatching { sharedStreamingClient?.dispatcher?.cancelAll() }
        timeoutClients.values.forEach { client ->
            runCatching { client.dispatcher.cancelAll() }
        }
        if (includeBackgroundClients) {
            runCatching { sharedDownloadClient?.dispatcher?.cancelAll() }
            derivedClients.values.forEach { client ->
                runCatching { client.dispatcher.cancelAll() }
            }
        }
    }

    fun setStrictSecurityEnabled(enabled: Boolean) {
        strictSecurity = enabled
        if (enabled && currentBase.startsWith("http://", ignoreCase = true)) {
            currentBase = DEFAULT_BASE
            isCustomLine = false
            lineEpoch.incrementAndGet()
            memoryCache.clear()
            dxSessions.clear()
            hostCooldownUntilMs.clear()
        }
    }

    private fun retireOkHttpClients(
        oldBase: OkHttpClient?,
        oldStreaming: OkHttpClient?,
        oldDownload: OkHttpClient?,
        oldTimeouts: List<OkHttpClient>,
        cancelActiveCalls: Boolean
    ) {
        if (cancelActiveCalls) {
            oldTimeouts.forEach { client -> runCatching { client.dispatcher.cancelAll() } }
            runCatching { oldStreaming?.dispatcher?.cancelAll() }
            runCatching { oldDownload?.dispatcher?.cancelAll() }
            runCatching { oldBase?.dispatcher?.cancelAll() }
        }
        oldTimeouts.forEach { client -> runCatching { client.connectionPool.evictAll() } }
        runCatching { oldStreaming?.connectionPool?.evictAll() }
        runCatching { oldDownload?.connectionPool?.evictAll() }
        runCatching { oldBase?.connectionPool?.evictAll() }
        // Shut down distinct dedicated Dispatchers owned by retired base, streaming, download,
        // and derived clients so their idle worker thread pools exit cleanly once calls drain.
        val distinctDispatchers = java.util.Collections.newSetFromMap(
            java.util.IdentityHashMap<Dispatcher, Boolean>()
        )
        oldTimeouts.forEach { distinctDispatchers.add(it.dispatcher) }
        oldStreaming?.let { distinctDispatchers.add(it.dispatcher) }
        oldDownload?.let { distinctDispatchers.add(it.dispatcher) }
        oldBase?.let { distinctDispatchers.add(it.dispatcher) }
        distinctDispatchers.forEach { disp ->
            runCatching { disp.executorService.shutdown() }
        }
    }

    fun setWifiTurboEnabled(enabled: Boolean) {
        var oldBase: OkHttpClient? = null
        var oldStreaming: OkHttpClient? = null
        var oldDownload: OkHttpClient? = null
        var oldTimeouts: List<OkHttpClient> = emptyList()
        synchronized(this) {
            if (wifiTurboMode == enabled) return
            wifiTurboMode = enabled
            oldBase = sharedBaseClient
            oldStreaming = sharedStreamingClient
            oldDownload = sharedDownloadClient
            oldTimeouts = timeoutClients.values.toList() + derivedClients.values.toList()
            sharedBaseClient = createBaseHttpClient()
            sharedStreamingClient = null
            sharedDownloadClient = null
            timeoutClients.clear()
            derivedClients.clear()
        }
        retireOkHttpClients(
            oldBase = oldBase,
            oldStreaming = oldStreaming,
            oldDownload = oldDownload,
            oldTimeouts = oldTimeouts,
            cancelActiveCalls = false
        )
    }

    fun setProxyConfig(mode: ProxyMode, url: String) {
        val cleanedUrl = url.trim()
        var oldBase: OkHttpClient? = null
        var oldStreaming: OkHttpClient? = null
        var oldDownload: OkHttpClient? = null
        var oldTimeouts: List<OkHttpClient> = emptyList()
        synchronized(this) {
            proxyMode = mode
            customProxyUrl = cleanedUrl
            lineEpoch.incrementAndGet()
            oldBase = sharedBaseClient
            oldStreaming = sharedStreamingClient
            oldDownload = sharedDownloadClient
            oldTimeouts = timeoutClients.values.toList() + derivedClients.values.toList()
            sharedBaseClient = createBaseHttpClient()
            sharedStreamingClient = null
            sharedDownloadClient = null
            timeoutClients.clear()
            derivedClients.clear()
            memoryCache.clear()
            dxSessions.clear()
            hostCooldownUntilMs.clear()
            edgeEnvelopeDisabledHosts.clear()
        }
        cancelAndClearInFlightRequests()
        retireOkHttpClients(
            oldBase = oldBase,
            oldStreaming = oldStreaming,
            oldDownload = oldDownload,
            oldTimeouts = oldTimeouts,
            cancelActiveCalls = true
        )
    }

    fun apiCacheEntryCount(): Int = memoryCache.size

    fun clearApiCache(preserveActiveSessions: Boolean = false): Int {
        if (!preserveActiveSessions) {
            val size = memoryCache.size
            memoryCache.clear()
            dxSessions.clear()
            pruneDxHandshakeLocks(maxEntries = 0)
            hostCooldownUntilMs.clear()
            edgeEnvelopeDisabledHosts.clear()
            cancelAndClearInFlightRequests()
            return size
        }
        var removed = 0
        memoryCache.keys.forEach { key ->
            if (!key.startsWith("play:")) {
                if (memoryCache.remove(key) != null) removed++
            }
        }
        return removed
    }

    fun invalidateTranslatedMemoryCache() {
        memoryCache.keys.forEach { key ->
            if (!key.startsWith("play:")) {
                memoryCache.remove(key)
            }
        }
    }

    fun trimMemoryCache(maxEntries: Int = DeviceMemoryProfile.current().maxVideoCacheEntries) {
        val now = monotonicMs()
        memoryCache.entries.removeIf { !isCacheEntryValid(it.value.first, now) }
        if (memoryCache.size <= maxEntries) return
        val oldestKeys = memoryCache.entries
            .sortedWith { a, b ->
                val diff = a.value.first - b.value.first
                when {
                    diff < 0L -> -1
                    diff > 0L -> 1
                    else -> 0
                }
            }
            .take((memoryCache.size - maxEntries).coerceAtLeast(0))
            .map { it.key }
        oldestKeys.forEach { memoryCache.remove(it) }
    }

    internal fun putMemoryCache(
        key: String,
        ttlMs: Long,
        value: Any,
        maxEntries: Int = DeviceMemoryProfile.current().maxVideoCacheEntries
    ) {
        memoryCache[key] = (monotonicMs() + ttlMs) to value
        if (memoryCache.size > maxEntries + 8) {
            trimMemoryCache(maxEntries)
        }
    }

    fun resolveMediaUrl(raw: String?, base: String = currentBase): String {
        val trimmed = raw?.trim().orEmpty()
        if (trimmed.isEmpty() ||
            trimmed.equals("null", ignoreCase = true) ||
            trimmed.equals("undefined", ignoreCase = true)
        ) {
            return ""
        }
        if (trimmed.startsWith("data:image/", ignoreCase = true)) {
            return trimmed
        }
        val cleaned = trimmed.replace("\\/", "/").replace(" ", "%20")
        return when {
            cleaned.startsWith("https://", ignoreCase = true) ||
                cleaned.startsWith("http://", ignoreCase = true) ||
                cleaned.startsWith("file://", ignoreCase = true) -> cleaned
            cleaned.startsWith("//") -> "https:$cleaned"
            cleaned.startsWith("/") -> "${base.trimEnd('/')}$cleaned"
            else -> "${base.trimEnd('/')}/$cleaned"
        }
    }

    /**
     * Dynamically fetches live mirror domains from the encrypted discovery page
     * matching src-tauri/src/lines.rs mirror discovery.
     */
    suspend fun discoverMirrors(force: Boolean = false): List<LineItem> {
        if (offlineOnlyMode) return availableLines()
        val now = monotonicMs()
        val prevDiscovery = lastMirrorDiscoveryMonoMs
        if (!force && prevDiscovery != null && (now - prevDiscovery) < 10 * 60 * 1000L && discoveredLines.isNotEmpty()) {
            return availableLines()
        }
        return withContext(Dispatchers.IO) {
            val found = linkedSetOf<String>()
            val client = buildHttpClient(7L)
            val urlRegex = Regex("""https://[a-zA-Z0-9.-]+\.[a-zA-Z]{2,}(?::\d+)?""")
            val ignoredHosts = setOf(
                AuraSecurityGuard.resolveUpstreamPagesHost(),
                "github.com",
                "api.github.com",
                "w3.org",
                "cloudflare.com",
                "google.com",
                "googleapis.com",
                "gstatic.com",
                "t.me",
                "telegram.org"
            )
            for (sourceUrl in listOf(PUBLISH_PAGE_URL, PUBLISH_HTML_URL)) {
                try {
                    val req = Request.Builder()
                        .url(sourceUrl)
                        .header("User-Agent", USER_AGENT)
                        .header("Accept", "*/*")
                        .build()
                    val call = client.newCall(req)
                    val cancelHandle = currentCoroutineContext()[Job]?.invokeOnCompletion { cause ->
                        if (cause != null) call.cancel()
                    }
                    try {
                        currentCoroutineContext().ensureActive()
                        call.execute().use { resp ->
                        if (resp.isSuccessful) {
                            val respBody = resp.body
                            val contentLen = respBody?.contentLength() ?: -1L
                            if (respBody != null && (contentLen <= 0L || contentLen <= 512L * 1024L)) {
                                val maxBytes = 512 * 1024
                                val out = java.io.ByteArrayOutputStream()
                                val buf = ByteArray(8192)
                                var total = 0
                                respBody.byteStream().use { ins ->
                                    while (total < maxBytes) {
                                        val n = ins.read(buf, 0, minOf(buf.size, maxBytes - total))
                                        if (n <= 0) break
                                        out.write(buf, 0, n)
                                        total += n
                                    }
                                }
                                val body = out.toString(Charsets.UTF_8.name())
                                urlRegex.findAll(body).forEach { match ->
                                    val candidate = match.value.trimEnd('/')
                                    val host = runCatching { URI(candidate).host?.lowercase(java.util.Locale.ROOT) }.getOrNull()
                                    if (host != null &&
                                        ignoredHosts.none { host == it || host.endsWith(".$it") } &&
                                        !host.startsWith("pic.") &&
                                        !host.startsWith("cdn.") &&
                                        !candidate.endsWith(".js") &&
                                        !candidate.endsWith(".css")
                                    ) {
                                        found.add(candidate)
                                    }
                                }
                            }
                        }
                        }
                    } finally {
                        cancelHandle?.dispose()
                    }
                } catch (ce: kotlinx.coroutines.CancellationException) {
                    throw ce
                } catch (_: Exception) {
                    currentCoroutineContext().ensureActive()
                    // Continue with remaining sources
                }
            }
            if (found.isNotEmpty()) {
                lastMirrorDiscoveryMonoMs = monotonicMs()
                val fixedUrls = FIXED_LINES.map { it.url }.toSet()
                var idx = 1
                discoveredLines = found
                    .filterNot { it in fixedUrls }
                    .take(8)
                    .map { url ->
                        val mirrorNum = idx++
                        LineItem("Aura Cloud Mirror $mirrorNum", url, "Aura Cloud Mirror $mirrorNum", "mirror")
                    }
            }
            availableLines()
        }
    }

    // Envelope parsing and dx150-edge-v1 encrypted transport live in AuraApiParsers.kt & AuraApiDx150Tunnel.kt.

    private suspend fun requestUpstream(
        method: String,
        path: String,
        bodyJson: JSONObject? = null,
        preferDx150: Boolean = false
    ): Any? {
        if (offlineOnlyMode) {
            lastNetworkError = "Offline-Only Mode is active"
            return null
        }
        return withContext(Dispatchers.IO) {
            val client = buildHttpClient(7L)
            val startEpoch = lineEpoch.get()
            val startBase = currentBase
            val now = monotonicMs()
            val isLocalLoopback = startBase.contains("127.0.0.1") || startBase.contains("localhost")
            val allCandidates = buildList {
                add(startBase)
                if (autoLineFailover && !isLocalLoopback) {
                    availableLines().forEach { line ->
                        if (line.url != startBase) add(line.url)
                    }
                }
            }.distinct()

            // Try healthy mirrors first; fall back to cooled-down mirrors only if none are healthy
            val healthyCandidates = allCandidates.filter { candidate ->
                val until = hostCooldownUntilMs[candidate]
                until == null || (until - now) <= 0L
            }
            val candidates = healthyCandidates.ifEmpty { allCandidates }

            var lastErr: String? = null
            var deterministicBadRequest = false
            suspend fun tryEdgeIfEnabled(base: String, statusOut: IntArray, transportOut: BooleanArray? = null): Any? {
                if (edgeEnvelopeDisabledHosts.contains(base)) return null
                val edgeStatus = intArrayOf(0)
                val edgeTransport = booleanArrayOf(false)
                val edgeRes = tryEdgeEnvelopeCall(client, base, method, path, bodyJson, edgeStatus, edgeTransport)
                if (edgeRes != null) return edgeRes
                if (edgeStatus[0] == 404 || edgeStatus[0] == 503) {
                    if (edgeEnvelopeDisabledHosts.size >= 64) edgeEnvelopeDisabledHosts.clear()
                    edgeEnvelopeDisabledHosts.add(base)
                }
                if (statusOut[0] == 0 && edgeStatus[0] > 0) {
                    statusOut[0] = edgeStatus[0]
                }
                if (transportOut != null && edgeTransport[0]) {
                    transportOut[0] = true
                }
                return null
            }
            suspend fun tryCandidateBase(base: String, totalCandidates: Int): Any? {
                currentCoroutineContext().ensureActive()
                if (lineEpoch.get() != startEpoch) return null
                try {
                    val lastStatus = intArrayOf(0)
                    val transportFailed = booleanArrayOf(false)
                    val result = if (preferDx150) {
                        val dxRes = tryDx150Call(client, base, method, path, bodyJson, transportFailed)
                        if (dxRes != null) {
                            dxRes
                        } else if (transportFailed[0]) {
                            null
                        } else {
                            val directRes = tryDirectCall(client, base, method, path, bodyJson, lastStatus, transportFailed)
                            if (directRes != null) {
                                directRes
                            } else if (lastStatus[0] == 400) {
                                deterministicBadRequest = true
                                null
                            } else if (transportFailed[0]) {
                                null
                            } else {
                                tryEdgeIfEnabled(base, lastStatus, transportFailed)
                            }
                        }
                    } else {
                        val directRes = tryDirectCall(client, base, method, path, bodyJson, lastStatus, transportFailed)
                        if (directRes != null) {
                            directRes
                        } else if (lastStatus[0] == 400) {
                            deterministicBadRequest = true
                            null
                        } else if (transportFailed[0]) {
                            null
                        } else {
                            val edgeRes = tryEdgeIfEnabled(base, lastStatus, transportFailed)
                            if (edgeRes != null) {
                                edgeRes
                            } else if (transportFailed[0]) {
                                null
                            } else {
                                tryDx150Call(client, base, method, path, bodyJson, transportFailed)
                            }
                        }
                    }
                    if (result != null) {
                        hostCooldownUntilMs.remove(base)
                        if (base != currentBase && lineEpoch.get() == startEpoch) {
                            currentBase = base
                            isCustomLine = !isKnownLineUrl(base)
                        }
                        lastNetworkError = null
                        return result
                    } else {
                        val failedCode = lastStatus[0]
                        if (totalCandidates > 1 && (failedCode == 0 || failedCode >= 500 || failedCode == 403 || failedCode == 429)) {
                            hostCooldownUntilMs[base] = monotonicMs() + 45_000L
                        }
                        val nodeLabel = AuraSecurityGuard.publicSafeNodeName(base)
                        lastErr = if (failedCode >= 400) {
                            "$nodeLabel returned HTTP $failedCode"
                        } else {
                            "$nodeLabel returned an empty catalog response"
                        }
                    }
                } catch (ce: CancellationException) {
                    throw ce
                } catch (e: Exception) {
                    if (totalCandidates > 1) {
                        hostCooldownUntilMs[base] = monotonicMs() + 45_000L
                    }
                    val nodeLabel = AuraSecurityGuard.publicSafeNodeName(base)
                    val safeMsg = AuraSecurityGuard.maskSecretDomains(e.message ?: e.javaClass.simpleName)
                    lastErr = "$nodeLabel: $safeMsg"
                }
                return null
            }

            for (base in candidates) {
                currentCoroutineContext().ensureActive()
                if (lineEpoch.get() != startEpoch) break
                tryCandidateBase(base, candidates.size)?.let { return@withContext it }
                if (deterministicBadRequest) break
            }

            // If all initial candidates failed on real upstream nodes and mirror discovery has not run yet, discover mirrors once and try any new ones
            if (!deterministicBadRequest && lineEpoch.get() == startEpoch && !isLocalLoopback && autoLineFailover && discoveredLines.isEmpty()) {
                currentCoroutineContext().ensureActive()
                val discovered = runSuspendCatching { discoverMirrors(force = true) }.getOrNull().orEmpty()
                val newMirrors = discovered.map { it.url }.filterNot { it in candidates }
                for (base in newMirrors) {
                    currentCoroutineContext().ensureActive()
                    if (lineEpoch.get() != startEpoch) break
                    tryCandidateBase(base, candidates.size + newMirrors.size)?.let { return@withContext it }
                    if (deterministicBadRequest) break
                }
            }

            lastNetworkError = AuraSecurityGuard.maskSecretDomains(
                lastErr ?: "Unable to reach Aura Cloud streaming nodes"
            )
            null
        }
    }

    // Video/tag/author/cover parsing helpers live in AuraApiParsers.kt.

    suspend fun fetchFeedList(
        page: Int = 1,
        size: Int = 20,
        isOriginal: Int? = null,
        sort: String? = null,
        forceRefresh: Boolean = false
    ): List<VideoCard> {
        val cacheKey = "feed:$page:$size:$isOriginal:$sort"
        if (!forceRefresh) {
            getValidMemoryCache<List<VideoCard>>(cacheKey)?.let { return it }
        }
        return coalesceInFlight(cacheKey, forceRefresh) {
            if (!forceRefresh) {
                getValidMemoryCache<List<VideoCard>>(cacheKey)?.let { return@coalesceInFlight it }
            }
            val queryParts = mutableListOf("page=$page", "size=$size")
            if (isOriginal != null) queryParts.add("is_original=$isOriginal")
            val safeSortParam = sort?.takeIf { it.isNotBlank() }?.let {
                java.net.URLEncoder.encode(it, "UTF-8").replace("+", "%20")
            }
            if (safeSortParam != null) queryParts.add("sort=$safeSortParam")
            val path = "/api/videos?${queryParts.joinToString("&")}"
            val remote = requestUpstream("GET", path)
            val parsed = parseVideoCards(remote)
            if (parsed.isNotEmpty()) {
                putMemoryCache(cacheKey, 3 * 60 * 1000L, parsed)
            }
            parsed
        }
    }

    suspend fun fetchCategory(
        cate: String,
        sort: String = "latest",
        page: Int = 1,
        forceRefresh: Boolean = false
    ): List<VideoCard> {
        val cacheKey = "cat:$cate:$sort:$page"
        if (!forceRefresh) {
            getValidMemoryCache<List<VideoCard>>(cacheKey)?.let { return it }
        }
        return coalesceInFlight(cacheKey, forceRefresh) {
            if (!forceRefresh) {
                getValidMemoryCache<List<VideoCard>>(cacheKey)?.let { return@coalesceInFlight it }
            }
            val requestSort = if (sort.equals("score", ignoreCase = true)) "hot" else sort
            val safeCate = URLEncoder.encode(cate, "UTF-8").replace("+", "%20")
            val safeSort = URLEncoder.encode(requestSort, "UTF-8").replace("+", "%20")
            val path = if (cate == "original") {
                "/api/videos?is_original=1&page=$page&size=24&sort=$safeSort"
            } else {
                "/api/videos/category/$safeCate?page=$page&size=24&sort=$safeSort"
            }
            var parsed = parseVideoCards(requestUpstream("GET", path), fallbackCate = cate)
            if (parsed.isEmpty() && cate != "original") {
                parsed = parseVideoCards(
                    requestUpstream("GET", "/api/videos?cate=$safeCate&page=$page&size=24&sort=$safeSort"),
                    fallbackCate = cate
                )
            }
            if (page == 1 && parsed.isEmpty() && cate == "ai-manju") {
                for (altSlug in listOf("manju", "dongman", "anime")) {
                    val alt = parseVideoCards(
                        requestUpstream("GET", "/api/videos/category/$altSlug?page=$page&size=24&sort=$safeSort"),
                        fallbackCate = cate
                    ).ifEmpty {
                        parseVideoCards(
                            requestUpstream("GET", "/api/videos?cate=$altSlug&page=$page&size=24&sort=$safeSort"),
                            fallbackCate = cate
                        )
                    }
                    if (alt.isNotEmpty()) {
                        parsed = alt
                        break
                    }
                }
            }
            if (page == 1 && parsed.isEmpty() && requestSort != "hot") {
                val hotFallbackPath = if (cate == "original") {
                    "/api/videos?is_original=1&page=$page&size=24&sort=hot"
                } else {
                    "/api/videos/category/$safeCate?page=$page&size=24&sort=hot"
                }
                parsed = parseVideoCards(requestUpstream("GET", hotFallbackPath), fallbackCate = cate)
            }
            if (page == 1 && parsed.isEmpty() && (cate == "ai-manju" || cate == "ai-duanju")) {
                val feedFallbackPage = if (cate == "ai-manju") page + 1 else page
                val feedRaw = requestUpstream("GET", "/api/videos?page=$feedFallbackPage&size=24&sort=hot_window")
                    ?: requestUpstream("GET", "/api/videos?page=$page&size=24")
                val feedCards = parseVideoCards(feedRaw, fallbackCate = cate)
                if (feedCards.isNotEmpty()) {
                    parsed = if (cate == "ai-manju") {
                        val animeFiltered = feedCards.filter { card ->
                            card.cate.contains("manju", ignoreCase = true) ||
                                card.tags.any { tag ->
                                    tag.contains("Fantasy", ignoreCase = true) ||
                                        tag.contains("Immortal", ignoreCase = true) ||
                                        tag.contains("Cultivation", ignoreCase = true) ||
                                        tag.contains("Sci-Fi", ignoreCase = true) ||
                                        tag.contains("Superpowers", ignoreCase = true) ||
                                        tag.contains("System", ignoreCase = true) ||
                                        tag.contains("Time Travel", ignoreCase = true)
                                }
                        }
                        (if (animeFiltered.size >= 4) animeFiltered else feedCards).map { it.copy(cate = "ai-manju") }
                    } else {
                        feedCards
                    }
                }
            }
            if (parsed.isNotEmpty() && sort.equals("score", ignoreCase = true)) {
                parsed = parsed.sortedWith(compareByDescending<VideoCard> { it.score }.thenByDescending { it.hot })
            }
            if (parsed.isNotEmpty()) {
                putMemoryCache(cacheKey, 3 * 60 * 1000L, parsed)
            }
            parsed
        }
    }

    suspend fun fetchDetail(id: Int, forceRefresh: Boolean = false): Detail? {
        val cacheKey = "detail:$id"
        if (!forceRefresh) {
            getValidMemoryCache<Detail>(cacheKey)?.let { return it }
        } else {
            memoryCache.remove(cacheKey)
        }
        return coalesceInFlight(cacheKey, forceRefresh) {
            if (!forceRefresh) {
                getValidMemoryCache<Detail>(cacheKey)?.let { return@coalesceInFlight it }
            }
            val remote = (requestUpstream("GET", "/api/videos/$id")
                ?: requestUpstream("GET", "/api/detail/$id")) as? JSONObject ?: return@coalesceInFlight null

            val obj = remote.optJSONObject("video") ?: remote
            val rawTitle = obj.cleanStr("title", "name")
            val epArray = obj.optJSONArray("episodes") ?: remote.optJSONArray("episodes")
            val episodes = mutableListOf<Episode>()
            if (epArray != null) {
                for (i in 0 until epArray.length()) {
                    val epObj = epArray.optJSONObject(i) ?: continue
                    val num = epObj.optInt("ep_num", epObj.optInt("ep", epObj.optInt("num", i + 1))).coerceAtLeast(1)
                    val rawEpTitle = epObj.cleanStr("title", "name")
                    val translatedEpTitle = if (rawEpTitle.isNotBlank()) {
                        DramaTranslator.formatDramaTitle(rawEpTitle)
                    } else {
                        ""
                    }.ifBlank { "Episode $num" }
                    episodes.add(
                        Episode(
                            epNum = num,
                            title = translatedEpTitle,
                            duration = epObj.optInt("duration", 0),
                            status = epObj.optInt("status", 1),
                            videoUrl = resolveMediaUrl(epObj.cleanStr("video_url", "play_url", "hls", "m3u8", "url", "src")),
                            videoUrlHevc = resolveMediaUrl(epObj.cleanStr("video_url_hevc", "hevc_url", "hevc", "h265"))
                        )
                    )
                }
            }
            val dedupedEpisodes = episodes.distinctBy { it.epNum }.sortedBy { it.epNum }
            val epCount = obj.optInt("episode_count", dedupedEpisodes.size.coerceAtLeast(1))
                .coerceAtLeast(dedupedEpisodes.size.coerceAtLeast(1))
            val totalEp = obj.optInt("total_episodes", epCount).coerceAtLeast(epCount)
            val finalEpisodes = if (dedupedEpisodes.isNotEmpty()) {
                dedupedEpisodes
            } else {
                (1..epCount).map { ep -> Episode(epNum = ep, title = "Episode $ep") }
            }
            val rawDescStr = obj.cleanStr("description", "intro", "desc")
            val countsObj = obj.optJSONObject("counts") ?: remote.optJSONObject("counts")
            val rawTags = parseRawTags(obj).ifEmpty { parseRawTags(remote) }
            val detail = Detail(
                id = obj.optInt("id", id),
                title = DramaTranslator.formatDramaTitle(rawTitle).ifBlank { rawTitle.ifBlank { "Series #$id" } },
                description = DramaTranslator.formatDramaDesc(rawDescStr),
                cover = extractCoverUrl(obj),
                tags = rawTags.map { DramaTranslator.formatDramaTag(it).trim() }.filter { it.isNotBlank() }.distinctBy { it.lowercase(Locale.ROOT) },
                score = obj.optDouble("score", 0.0).let { if (it.isNaN() || it <= 0.0) 0.0 else it },
                episodeCount = epCount,
                totalEpisodes = totalEp,
                episodes = finalEpisodes,
                likeCount = parseCountMetric(obj, remote, countsObj, "like_count", "likes", "like"),
                collectCount = parseCountMetric(obj, remote, countsObj, "collect_count", "fav_count", "collect"),
                commentCount = parseCountMetric(obj, remote, countsObj, "comment_count", "comments", "comment"),
                hotCount = parseCountMetric(obj, remote, countsObj, "hot", "views", "play_count"),
                author = parseAuthor(obj),
                videoUrl = resolveMediaUrl(obj.cleanStr("video_url", "play_url", "hls", "url")),
                videoUrlHevc = resolveMediaUrl(obj.cleanStr("video_url_hevc", "hevc_url", "hevc")),
                isFinished = obj.optBoolean("is_finished", obj.optInt("is_finished", 1) == 1),
                isOriginal = obj.optInt("is_original", 0),
                rawTitle = DramaTranslator.normalizeRawTitleKey(rawTitle),
                rawDescription = DramaTranslator.normalizeRawDescKey(rawDescStr),
                rawTags = rawTags
            )
            putMemoryCache(cacheKey, 5 * 60 * 1000L, detail)
            detail
        }
    }

    suspend fun fetchRelatedVideos(videoId: Int, seriesTitle: String = ""): List<VideoCard> {
        val cacheKey = "related:$videoId"
        getValidMemoryCache<List<VideoCard>>(cacheKey)?.let { return it }
        return coalesceInFlight(cacheKey, forceRefresh = false) {
            val remote = requestUpstream("GET", "/api/videos/$videoId/related")
            val relatedItems = parseVideoCards(remote).filter { it.id != videoId }

            val baseTitle = extractSeasonBaseTitle(seriesTitle)
            val seasonMatches = if (!baseTitle.isNullOrBlank() && baseTitle.length >= 2) {
                val searched = runSuspendCatching { searchVideos(baseTitle) }.getOrDefault(emptyList())
                val normalizedBase = baseTitle.lowercase(Locale.ROOT)
                searched.filter { candidate ->
                    candidate.id != videoId &&
                        (candidate.title.lowercase(Locale.ROOT).contains(normalizedBase) ||
                            extractSeasonBaseTitle(candidate.title)?.lowercase(Locale.ROOT) == normalizedBase)
                }
            } else {
                emptyList()
            }

            val combined = (seasonMatches + relatedItems).distinctBy { it.id }.take(24)
            if (combined.isNotEmpty()) {
                putMemoryCache(cacheKey, 5 * 60 * 1000L, combined)
            }
            combined
        }
    }

    internal fun parsePlaybackObject(id: Int, epNum: Int, rootObj: JSONObject): PlayInfo? {
        val raw = runCatching { rootObj.toString() }.getOrNull().orEmpty()
        if (raw.isBlank()) return null
        return parsePlaybackJson(id, epNum, raw)
    }

    internal fun parsePlaybackJson(id: Int, epNum: Int, rawJson: String): PlayInfo? =
        parsePlaybackJsonImpl(id, epNum, rawJson)

    suspend fun fetchPlayInfo(id: Int, epNum: Int, forceRefresh: Boolean = false): PlayInfo? {
        val cacheKey = "play:$id:$epNum:$preferHevc"
        if (!forceRefresh) {
            getValidMemoryCache<PlayInfo>(cacheKey)?.let { return it }
        } else {
            memoryCache.remove(cacheKey)
        }

        return coalesceInFlight(cacheKey, forceRefresh) {
            if (!forceRefresh) {
                getValidMemoryCache<PlayInfo>(cacheKey)?.let { return@coalesceInFlight it }
            }
            // 1. Modern endpoint (POST /api/videos/{id}/episodes/{ep}/playback)
            val modern = requestUpstream(
                method = "POST",
                path = "/api/videos/$id/episodes/$epNum/playback",
                bodyJson = JSONObject(),
                preferDx150 = true
            ) as? JSONObject
            if (modern != null) {
                parsePlaybackObject(id, epNum, modern)?.let { info ->
                    putMemoryCache(cacheKey, 2 * 60 * 1000L, info)
                    return@coalesceInFlight info
                }
            }

            // 2. Legacy endpoint (GET /api/videos/{id}/play?ep={ep})
            val legacy = requestUpstream(
                method = "GET",
                path = "/api/videos/$id/play?ep=$epNum"
            ) as? JSONObject
            if (legacy != null) {
                parsePlaybackObject(id, epNum, legacy)?.let { info ->
                    putMemoryCache(cacheKey, 2 * 60 * 1000L, info)
                    return@coalesceInFlight info
                }
            }

            // 3. Episode-level stream URL from detail response if present
            val detail = fetchDetail(id, forceRefresh = forceRefresh)
            val epItem = detail?.episodes?.firstOrNull { it.epNum == epNum }
            val fallbackUrl = when {
                preferHevc && epItem?.videoUrlHevc?.startsWith("http") == true -> epItem.videoUrlHevc
                epItem?.videoUrl?.startsWith("http") == true -> epItem.videoUrl
                preferHevc && detail?.videoUrlHevc?.startsWith("http") == true -> detail.videoUrlHevc
                detail?.videoUrl?.startsWith("http") == true -> detail.videoUrl
                else -> ""
            }
            if (fallbackUrl.startsWith("http")) {
                val altStandard = epItem?.videoUrl?.takeIf { it.startsWith("http") }
                    ?: detail?.videoUrl?.takeIf { it.startsWith("http") }
                    ?: ""
                val fallbackInfo = PlayInfo(
                    id = id,
                    epNum = epNum,
                    duration = epItem?.duration ?: 0,
                    title = "${detail?.title ?: "Series #$id"} · Ep. $epNum",
                    videoUrl = fallbackUrl,
                    videoUrlHevc = epItem?.videoUrlHevc ?: detail?.videoUrlHevc.orEmpty(),
                    fallbackVideoUrl = if (altStandard != fallbackUrl) altStandard else ""
                )
                putMemoryCache(cacheKey, 2 * 60 * 1000L, fallbackInfo)
                return@coalesceInFlight fallbackInfo
            }
            null
        }
    }

    suspend fun fetchRankings(kind: String): List<RankItem> {
        val cacheKey = "rank:$kind"
        getValidMemoryCache<List<RankItem>>(cacheKey)?.let { return it }
        return coalesceInFlight(cacheKey, forceRefresh = false) {
            getValidMemoryCache<List<RankItem>>(cacheKey)?.let { return@coalesceInFlight it }
            val remote = requestUpstream("GET", "/api/ranks/$kind?page=1&size=50")
                ?: requestUpstream("GET", "/api/rank/$kind?page=1&size=50")
            val items = extractVideoArray(remote) ?: extractArray(remote)
            val out = mutableListOf<RankItem>()
            if (items != null) {
                for (i in 0 until items.length()) {
                    val rawItem = items.optJSONObject(i) ?: continue
                    val item = rawItem.optJSONObject("video") ?: rawItem
                    val vid = resolveVideoEntityId(rawItem)
                    val rawTitle = item.cleanStr("title", "name").ifBlank { rawItem.cleanStr("title", "name") }
                    if (vid <= 0 || rawTitle.isBlank()) continue
                    val hotVal = rawItem.optInt(
                        "hot",
                        rawItem.optInt("views", rawItem.optInt("play_count", item.optInt("hot", item.optInt("views", item.optInt("play_count", 0)))))
                    )
                    val score = item.optDouble("score", rawItem.optDouble("score", 0.0))
                        .let { if (it.isNaN() || it <= 0.0) 0.0 else it }
                    val metricLabel = when (kind) {
                        "recommend" -> "Score"
                        "potential" -> "Saved"
                        else -> "Heat"
                    }
                    val cateRaw = item.cleanStr("cate_name", "cate")
                        .ifBlank { rawItem.cleanStr("cate_name", "cate") }
                        .ifBlank { "Short Dramas" }
                    val cateName = when (cateRaw) {
                        "ai-manju" -> "Anime Dramas"
                        "original" -> "Originals"
                        "ai-duanju" -> "Short Dramas"
                        else -> DramaTranslator.formatDramaTag(cateRaw).ifBlank { cateRaw }
                    }
                    val rawTags = parseRawTags(item).ifEmpty { parseRawTags(rawItem) }
                    out.add(
                        RankItem(
                            rank = rawItem.optInt("rank", i + 1),
                            videoId = vid,
                            title = DramaTranslator.formatDramaTitle(rawTitle).ifBlank { rawTitle },
                            cover = extractCoverUrl(item).ifBlank { extractCoverUrl(rawItem) },
                            tags = rawTags.map { DramaTranslator.formatDramaTag(it).trim() }.filter { it.isNotBlank() }.distinctBy { it.lowercase(Locale.ROOT) },
                            score = score,
                            cateName = cateName,
                            episodeCount = item.optInt("episode_count", rawItem.optInt("episode_count", 1)).coerceAtLeast(1),
                            isFinished = item.optBoolean("is_finished", item.optInt("is_finished", 1) == 1),
                            metricLabel = metricLabel,
                            metricValue = rawItem.optInt("metric_value", hotVal),
                            playCount = rawItem.optInt("play_count", item.optInt("play_count", hotVal)),
                            likeCount = item.optInt("like_count", rawItem.optInt("like_count", 0)),
                            commentCount = item.optInt("comment_count", rawItem.optInt("comment_count", 0)),
                            collectCount = item.optInt("collect_count", rawItem.optInt("collect_count", 0)),
                            rawTitle = DramaTranslator.normalizeRawTitleKey(rawTitle),
                            rawTags = rawTags
                        )
                    )
                }
            }
            val uniqueOut = out.distinctBy { it.videoId }
            if (uniqueOut.isNotEmpty()) {
                putMemoryCache(cacheKey, 3 * 60 * 1000L, uniqueOut)
            }
            uniqueOut
        }
    }

    suspend fun fetchTopics(): List<TopicCard> {
        val cacheKey = "topics"
        getValidMemoryCache<List<TopicCard>>(cacheKey)?.let { return it }
        return coalesceInFlight(cacheKey, forceRefresh = false) {
            getValidMemoryCache<List<TopicCard>>(cacheKey)?.let { return@coalesceInFlight it }
            val remote = requestUpstream("GET", "/api/topics")
                ?: requestUpstream("GET", "/api/topic")
            val arr = extractArray(remote) ?: return@coalesceInFlight emptyList()
            val out = mutableListOf<TopicCard>()
            for (i in 0 until arr.length()) {
                val item = arr.optJSONObject(i) ?: continue
                val id = item.optInt("id", i + 1)
                val rawTitle = item.cleanStr("title", "name")
                val title = DramaTranslator.formatDramaTitle(rawTitle).ifBlank { rawTitle }
                if (title.isBlank()) continue
                out.add(
                    TopicCard(
                        id = id,
                        title = title,
                        slug = item.cleanStr("slug").ifBlank { id.toString() },
                        cover = extractCoverUrl(item),
                        intro = DramaTranslator.formatDramaDesc(item.cleanStr("intro", "description", "desc")),
                        videoCount = item.optInt("video_count", item.optInt("count", 0))
                    )
                )
            }
            val uniqueTopics = out.distinctBy { it.id }
            if (uniqueTopics.isNotEmpty()) {
                putMemoryCache(cacheKey, 5 * 60 * 1000L, uniqueTopics)
            }
            uniqueTopics
        }
    }

    suspend fun fetchTopicVideos(slug: String, forceRefresh: Boolean = false): List<VideoCard> {
        val cleanSlug = slug.trim()
        if (cleanSlug.isEmpty()) return emptyList()
        val cacheKey = "topic:$cleanSlug"
        if (!forceRefresh) {
            getValidMemoryCache<List<VideoCard>>(cacheKey)?.let { return it }
        }
        return coalesceInFlight(cacheKey, forceRefresh) {
            if (!forceRefresh) {
                getValidMemoryCache<List<VideoCard>>(cacheKey)?.let { return@coalesceInFlight it }
            }
            val pathEnc = URLEncoder.encode(cleanSlug, "UTF-8").replace("+", "%20")
            val queryEnc = URLEncoder.encode(cleanSlug, "UTF-8")
            val direct = parseVideoCards(requestUpstream("GET", "/api/topics/$pathEnc"))
            val resolved = if (direct.isNotEmpty()) {
                direct
            } else {
                parseVideoCards(requestUpstream("GET", "/api/topics?slug=$queryEnc"))
            }
            if (resolved.isNotEmpty()) {
                putMemoryCache(cacheKey, 3 * 60 * 1000L, resolved)
            }
            resolved
        }
    }

    suspend fun fetchTagGroups(): List<TagGroup> {
        val cacheKey = "tags"
        getValidMemoryCache<List<TagGroup>>(cacheKey)?.let { return it }
        return coalesceInFlight(cacheKey, forceRefresh = false) {
            getValidMemoryCache<List<TagGroup>>(cacheKey)?.let { return@coalesceInFlight it }
            val remote = requestUpstream("GET", "/api/tags")
                ?: requestUpstream("GET", "/api/tag")
            val arr = extractArray(remote) ?: return@coalesceInFlight emptyList()
            val groups = mutableListOf<TagGroup>()
            val flatTags = mutableListOf<TagItem>()
            for (i in 0 until arr.length()) {
                val item = arr.optJSONObject(i) ?: continue
                val nestedTags = item.optJSONArray("tags") ?: item.optJSONArray("items")
                if (nestedTags != null) {
                    val list = mutableListOf<TagItem>()
                    for (j in 0 until nestedTags.length()) {
                        val t = nestedTags.optJSONObject(j) ?: continue
                        val rawTag = t.cleanStr("name", "title")
                        val name = DramaTranslator.formatDramaTag(rawTag).ifBlank { rawTag }
                        if (name.isBlank()) continue
                        list.add(
                            TagItem(
                                id = t.optInt("id", j + 1),
                                name = name,
                                slug = t.cleanStr("slug").ifBlank { rawTag.ifBlank { name } },
                                hotScore = t.optInt("hot_score", t.optInt("hot", t.optInt("count", 0))),
                                isHot = t.optBoolean("is_hot", t.optInt("is_hot", 0) == 1),
                                rawName = rawTag
                            )
                        )
                    }
                    val uniqueTags = list.distinctBy { it.slug.lowercase(Locale.ROOT) }
                    if (uniqueTags.isNotEmpty()) {
                        val rawGroupName = item.cleanStr("name", "title")
                        groups.add(
                            TagGroup(
                                id = item.optInt("id", i + 1),
                                name = DramaTranslator.formatDramaTag(rawGroupName).ifBlank { rawGroupName.ifBlank { "Genres" } },
                                tags = uniqueTags
                            )
                        )
                    }
                } else {
                    val rawTag = item.cleanStr("name", "title")
                    val name = DramaTranslator.formatDramaTag(rawTag).ifBlank { rawTag }
                    if (name.isNotBlank()) {
                        flatTags.add(
                            TagItem(
                                id = item.optInt("id", i + 1),
                                name = name,
                                slug = item.cleanStr("slug").ifBlank { rawTag.ifBlank { name } },
                                hotScore = item.optInt("hot_score", item.optInt("hot", item.optInt("count", 0))),
                                isHot = item.optBoolean("is_hot", item.optInt("is_hot", 0) == 1),
                                rawName = rawTag
                            )
                        )
                    }
                }
            }
            if (groups.isEmpty() && flatTags.isNotEmpty()) {
                groups.add(TagGroup(id = 1, name = "All Genres", tags = flatTags.distinctBy { it.slug.lowercase(Locale.ROOT) }))
            }
            val uniqueGroups = groups.distinctBy { it.id }
            if (uniqueGroups.isNotEmpty()) {
                putMemoryCache(cacheKey, 5 * 60 * 1000L, uniqueGroups)
            }
            uniqueGroups
        }
    }

    internal fun buildTagVideoQueryCandidates(
        tagSlug: String,
        tagName: String = "",
        rawTagName: String = ""
    ): List<String> {
        val ordered = linkedSetOf<String>()
        val cleanRaw = rawTagName.trim()
        val cleanName = tagName.trim()
        val cleanSlug = tagSlug.trim()

        // 1. Exact upstream raw tag name first (e.g. "乡村" -> /api/videos/tag/%E4%B9%A1%E6%9D%91)
        if (cleanRaw.isNotEmpty()) ordered.add(cleanRaw)
        // 2. Any already-CJK tag name or slug
        if (cleanName.isNotEmpty() && DramaTranslator.containsCjk(cleanName)) ordered.add(cleanName)
        if (cleanSlug.isNotEmpty() && DramaTranslator.containsCjk(cleanSlug)) ordered.add(cleanSlug)
        // 3. Reverse-translated CJK equivalents for translated English tag labels (e.g. "Village" -> "乡村")
        if (cleanName.isNotEmpty() && !DramaTranslator.containsCjk(cleanName)) {
            DramaTranslator.reverseTagLookupAll(cleanName).forEach { term ->
                val t = term.trim()
                if (t.isNotEmpty()) ordered.add(t)
            }
        }
        if (cleanSlug.isNotEmpty() && !DramaTranslator.containsCjk(cleanSlug)) {
            DramaTranslator.reverseTagLookupAll(cleanSlug).forEach { term ->
                val t = term.trim()
                if (t.isNotEmpty()) ordered.add(t)
            }
        }
        // 4. Direct slug/name fallbacks for non-CJK or English-slugged upstream tags
        if (cleanSlug.isNotEmpty()) ordered.add(cleanSlug)
        if (cleanName.isNotEmpty()) ordered.add(cleanName)
        return ordered.take(6)
    }

    suspend fun fetchTagVideos(
        tagSlug: String,
        page: Int = 1,
        tagName: String = "",
        tagId: Int = 0,
        rawTagName: String = "",
        forceRefresh: Boolean = false
    ): List<VideoCard> {
        val candidates = buildTagVideoQueryCandidates(
            tagSlug = tagSlug,
            tagName = tagName,
            rawTagName = rawTagName
        )
        if (candidates.isEmpty()) return emptyList()
        val cacheKey = "tag_videos:${candidates.first()}:$tagSlug:$page"
        if (!forceRefresh) {
            getValidMemoryCache<List<VideoCard>>(cacheKey)?.let { return it }
        }
        return coalesceInFlight(cacheKey, forceRefresh) {
            if (!forceRefresh) {
                getValidMemoryCache<List<VideoCard>>(cacheKey)?.let { return@coalesceInFlight it }
            }
            // Primary upstream tag endpoint: GET /api/videos/tag/{tagName}?page={page}&size=24
            for (candidate in candidates) {
                val enc = URLEncoder.encode(candidate, "UTF-8").replace("+", "%20")
                val byTagPath = parseVideoCards(
                    requestUpstream("GET", "/api/videos/tag/$enc?page=$page&size=24")
                )
                if (byTagPath.isNotEmpty()) {
                    putMemoryCache(cacheKey, 3 * 60 * 1000L, byTagPath)
                    return@coalesceInFlight byTagPath
                }
            }

            // Secondary fallback on page 1: vector search for community/custom hashtags without a dedicated tag catalog
            if (page == 1) {
                val searchCandidates = candidates.take(2)
                for (searchQuery in searchCandidates) {
                    val searchEnc = URLEncoder.encode(searchQuery, "UTF-8")
                    val bySearch = parseVideoCards(
                        requestUpstream("GET", "/api/search?q=$searchEnc&page=1&size=24&type=video")
                    )
                    if (bySearch.isNotEmpty()) {
                        putMemoryCache(cacheKey, 3 * 60 * 1000L, bySearch)
                        return@coalesceInFlight bySearch
                    }
                }
            }
            emptyList()
        }
    }

    // Post JSON parsing lives in AuraApiParsers.kt.

    suspend fun fetchCommunityPosts(page: Int = 1, forceRefresh: Boolean = false): List<PostItem> {
        val cacheKey = "posts:$page"
        if (!forceRefresh) {
            getValidMemoryCache<List<PostItem>>(cacheKey)?.let { return it }
        }
        return coalesceInFlight(cacheKey, forceRefresh) {
            if (!forceRefresh) {
                getValidMemoryCache<List<PostItem>>(cacheKey)?.let { return@coalesceInFlight it }
            }
            val remote = requestUpstream("GET", "/api/posts?page=$page&size=20")
            val arr = extractArray(remote) ?: return@coalesceInFlight emptyList()
            val out = mutableListOf<PostItem>()
            for (i in 0 until arr.length()) {
                val item = arr.optJSONObject(i) ?: continue
                parsePostItemJson(item)?.let { out.add(it) }
            }
            val uniquePosts = out.distinctBy { it.id }
            if (uniquePosts.isNotEmpty()) {
                putMemoryCache(cacheKey, 3 * 60 * 1000L, uniquePosts)
            }
            uniquePosts
        }
    }

    suspend fun fetchPostDetail(postId: Int): PostItem? {
        if (postId <= 0) return null
        val cacheKey = "post_detail:$postId"
        getValidMemoryCache<PostItem>(cacheKey)?.let { return it }
        return coalesceInFlight(cacheKey, forceRefresh = false) {
            getValidMemoryCache<PostItem>(cacheKey)?.let { return@coalesceInFlight it }
            val remote = requestUpstream("GET", "/api/posts/$postId") as? JSONObject ?: return@coalesceInFlight null
            val obj = remote.optJSONObject("data")
                ?: remote.optJSONObject("post")
                ?: remote.optJSONObject("item")
                ?: remote
            val parsed = parsePostItemJson(obj, fallbackId = postId) ?: return@coalesceInFlight null
            putMemoryCache(cacheKey, 5 * 60 * 1000L, parsed)
            parsed
        }
    }

    suspend fun fetchHotSearches(): List<HotSearchVideo> {
        val cacheKey = "hot_searches"
        getValidMemoryCache<List<HotSearchVideo>>(cacheKey)?.let { return it }
        return coalesceInFlight(cacheKey, forceRefresh = false) {
            getValidMemoryCache<List<HotSearchVideo>>(cacheKey)?.let { return@coalesceInFlight it }
            val rankRemote = requestUpstream("GET", "/api/ranks/hot?page=1&size=10")
            val rankArr = extractVideoArray(rankRemote) ?: extractArray(rankRemote)
            val out = mutableListOf<HotSearchVideo>()
            if (rankArr != null) {
                for (i in 0 until rankArr.length()) {
                    val rawItem = rankArr.optJSONObject(i) ?: continue
                    val item = rawItem.optJSONObject("video") ?: rawItem
                    val vid = resolveVideoEntityId(rawItem)
                    val rawTitle = item.cleanStr("title", "keyword", "word", "name")
                        .ifBlank { rawItem.cleanStr("title", "keyword", "word", "name") }
                    val title = DramaTranslator.formatDramaTitle(rawTitle).ifBlank { rawTitle }
                    if (title.isBlank()) continue
                    val plays = rawItem.optInt(
                        "play_count",
                        rawItem.optInt("hot", rawItem.optInt("heat", rawItem.optInt("views", item.optInt("hot", 0))))
                    )
                    val hotRawTags = parseRawTags(item).ifEmpty { parseRawTags(rawItem) }
                    val hotTags = hotRawTags
                        .map { DramaTranslator.formatDramaTag(it).trim() }
                        .filter { it.isNotBlank() }
                        .distinctBy { it.lowercase(Locale.ROOT) }
                    out.add(
                        HotSearchVideo(
                            videoId = vid,
                            title = title,
                            plays = if (plays > 0) formatCount(plays) else "",
                            rawTitle = DramaTranslator.normalizeRawTitleKey(rawTitle),
                            tags = hotTags,
                            rawTags = hotRawTags
                        )
                    )
                }
            }
            if (out.isEmpty()) {
                val remote = requestUpstream("GET", "/api/search/hot")
                val arr = extractArray(remote) ?: return@coalesceInFlight emptyList()
                for (i in 0 until arr.length()) {
                    val item = arr.optJSONObject(i) ?: continue
                    val vid = item.optInt(
                        "video_id",
                        item.optInt("drama_id", item.optJSONObject("video")?.optInt("id", 0) ?: 0)
                    )
                    val rawTitle = item.cleanStr("title", "keyword", "word", "name")
                    val title = if (vid > 0) {
                        DramaTranslator.formatDramaTitle(rawTitle).ifBlank { rawTitle }
                    } else {
                        DramaTranslator.formatDramaTag(rawTitle).ifBlank {
                            DramaTranslator.formatDramaTitle(rawTitle).ifBlank { rawTitle }
                        }
                    }
                    if (title.isBlank()) continue
                    val plays = item.optInt("play_count", item.optInt("hot", item.optInt("heat", item.optInt("views", 0))))
                    out.add(
                        HotSearchVideo(
                            videoId = vid,
                            title = title,
                            plays = if (plays > 0) formatCount(plays) else ""
                        )
                    )
                }
            }
            val unique = out.distinctBy { if (it.videoId > 0) "id:${it.videoId}" else "t:${it.title.lowercase(Locale.ROOT)}" }
            if (unique.isNotEmpty()) {
                putMemoryCache(cacheKey, 3 * 60 * 1000L, unique)
            }
            unique
        }
    }

    suspend fun searchVideos(query: String, page: Int = 1): List<VideoCard> = withContext(Dispatchers.IO) {
        val q = query.trim()
        if (q.isEmpty()) return@withContext emptyList()
        val enc = URLEncoder.encode(q, "UTF-8")
        val remote = requestUpstream("GET", "/api/search?q=$enc&page=$page&size=24&type=video")
            ?: requestUpstream("GET", "/api/videos?q=$enc&page=$page&size=24")
        parseVideoCards(remote)
    }

    suspend fun searchPosts(query: String, page: Int = 1): List<PostItem> = withContext(Dispatchers.IO) {
        val q = query.trim()
        if (q.isEmpty()) return@withContext emptyList()
        val enc = URLEncoder.encode(q, "UTF-8")
        val remote = requestUpstream("GET", "/api/search?q=$enc&page=$page&size=20&type=post")
        val arr = extractArray(remote) ?: return@withContext emptyList()
        val out = mutableListOf<PostItem>()
        for (i in 0 until arr.length()) {
            val item = arr.optJSONObject(i) ?: continue
            parsePostItemJson(item)?.let { out.add(it) }
        }
        out.distinctBy { it.id }
    }

    suspend fun fetchComments(videoId: Int, epNum: Int = 1): List<CommentItem> = withContext(Dispatchers.IO) {
        val remote = requestUpstream("GET", "/api/videos/$videoId/comments?ep=$epNum&page=1&size=20")
        val arr = extractArray(remote) ?: return@withContext emptyList()
        val out = mutableListOf<CommentItem>()
        val seenIds = HashSet<Int>(arr.length().coerceAtLeast(4))
        for (i in 0 until arr.length()) {
            val item = arr.optJSONObject(i) ?: continue
            val rawText = item.cleanStr("content", "text")
            val text = DramaTranslator.formatCommentText(rawText).ifBlank { rawText }
            if (text.isBlank()) continue
            val userObj = item.optJSONObject("user")
            val rawNick = userObj.cleanStr("nickname", "name").ifBlank { item.cleanStr("nickname", "author") }
            val nick = DramaTranslator.formatDramaAuthor(rawNick).ifBlank { rawNick.ifBlank { "Viewer" } }
            val rawId = item.optInt("id", 0)
            var commentId = if (rawId > 0) rawId else (i + 1)
            if (!seenIds.add(commentId)) {
                commentId = 1_000_000 + i
                while (!seenIds.add(commentId)) {
                    commentId++
                }
            }
            out.add(
                CommentItem(
                    id = commentId,
                    userId = item.optInt("user_id", userObj?.optInt("id", 0) ?: 0),
                    nickname = nick,
                    avatarColor = "#0068E6",
                    text = text,
                    time = DramaTranslator.formatRelativeTime(item.cleanStr("created_at", "time")),
                    likeCount = item.optInt("like_count", item.optInt("likes", 0)),
                    liked = item.optBoolean("liked", false),
                    replyCount = item.optInt("reply_count", 0),
                    isPinned = item.optBoolean("is_pinned", false),
                    ipRegion = item.cleanStr("ip_region", "region")
                        .let { raw -> DramaTranslator.stripEmojis(raw) }
                        .let { clean ->
                            if (clean.isBlank() || DramaTranslator.containsCjk(clean)) "Global" else clean
                        }
                )
            )
        }
        out
    }

    class DownloadSlotYieldedException : Exception("Download slot yielded while item paused")

    /**
     * Detects whether a signed CDN stream URL contains an explicit expiration timestamp
     * (decimal or 8-char hex in expires/expire/exp/e/validto/wsTime/txTime) that has already expired
     * or will expire within [safetyMarginSec], allowing long download queues to refresh PlayInfo
     * proactively without wasting an HTTP 403 round-trip.
     */
    fun isSignedUrlLikelyExpired(
        rawUrl: String,
        nowEpochSec: Long = System.currentTimeMillis() / 1000L,
        safetyMarginSec: Long = 20L
    ): Boolean {
        if (rawUrl.isBlank()) return false
        return runCatching {
            val uri = URI(rawUrl.trim())
            val expiryKeys = setOf("expires", "expire", "exp", "e", "validto", "wstime", "txtime")
            val queryPairs = uri.rawQuery?.split("&").orEmpty()
            for (pair in queryPairs) {
                val eq = pair.indexOf('=')
                if (eq <= 0) continue
                val key = pair.substring(0, eq).trim().lowercase(java.util.Locale.ROOT)
                if (key !in expiryKeys) continue
                val rawVal = pair.substring(eq + 1).trim()
                val parsedSec = when {
                    rawVal.length in 10..13 && rawVal.all { it.isDigit() } -> {
                        val v = rawVal.toLongOrNull() ?: continue
                        if (rawVal.length == 13) v / 1000L else v
                    }
                    rawVal.length == 8 && rawVal.all { it in '0'..'9' || it in 'a'..'f' || it in 'A'..'F' } -> {
                        rawVal.toLongOrNull(16) ?: continue
                    }
                    else -> continue
                }
                if (parsedSec in 1_600_000_000L..4_102_444_800L) {
                    if (parsedSec <= nowEpochSec + safetyMarginSec) {
                        return@runCatching true
                    }
                }
            }
            false
        }.getOrDefault(false)
    }

    /**
     * Real offline episode downloader: downloads actual MP4 bytes or full HLS (.m3u8 + AES key + EXT-X-MAP + segments)
     * into targetDir with retry resilience, pause/cancel support, resumable segment cache, atomic playlist writes,
     * and real byte/speed telemetry.
     */
    suspend fun downloadEpisodeMedia(
        streamUrl: String,
        headers: Map<String, String>,
        targetDir: File,
        appContext: Context? = null,
        isPaused: () -> Boolean = { false },
        shouldYieldSlot: () -> Boolean = { false },
        canUseNetwork: () -> Boolean = { true },
        networkWaitReason: () -> String? = { if (canUseNetwork()) null else "Waiting for Wi-Fi" },
        waitSignal: Flow<Unit>? = null,
        onWaitingChanged: (String?) -> Unit = {},
        onProgress: (downloadedBytes: Long, totalBytes: Long, percent: Int, speedBytesPerSec: Long) -> Unit
    ): Pair<File, Long> = downloadEpisodeMediaImpl(
        streamUrl = streamUrl,
        headers = headers,
        targetDir = targetDir,
        appContext = appContext,
        isPaused = isPaused,
        shouldYieldSlot = shouldYieldSlot,
        canUseNetwork = canUseNetwork,
        networkWaitReason = networkWaitReason,
        waitSignal = waitSignal,
        onWaitingChanged = onWaitingChanged,
        onProgress = onProgress
    )


    suspend fun probeLine(line: LineItem): LineProbeResult {
        if (offlineOnlyMode) {
            return LineProbeResult(
                url = line.url,
                name = line.name,
                host = line.host,
                ok = false,
                ms = 0L,
                status = null,
                error = "Offline-Only Mode is active"
            )
        }
        return withContext(Dispatchers.IO) {
            val started = monotonicMs()
            val client = buildHttpClient(5L)
            fun executeProbeRequest(req: Request): Triple<Boolean, Int, String?> {
                val call = client.newCall(req)
                val cancelHandle = coroutineContext[kotlinx.coroutines.Job]?.invokeOnCompletion { cause ->
                    if (cause != null) call.cancel()
                }
                return try {
                    if (coroutineContext[kotlinx.coroutines.Job]?.isActive == false) {
                        throw kotlinx.coroutines.CancellationException("Probe cancelled")
                    }
                    call.execute().use { resp ->
                        val code = resp.code
                        val body = resp.peekBody(512L * 1024L).string()
                        val validJson = parseEnvelopeData(body) != null
                        val ok = resp.isSuccessful && validJson
                        val err = if (ok) null else if (!resp.isSuccessful) "HTTP $code" else "Non-JSON response"
                        Triple(ok, code, err)
                    }
                } finally {
                    cancelHandle?.dispose()
                }
            }
            try {
                // Probe direct catalog REST first; fall back to legacy /api/edge/request only if direct fails
                val directReq = Request.Builder()
                    .url("${line.url}/api/videos?page=1&size=1")
                    .header("Accept", "application/json")
                    .header("Origin", line.url)
                    .header("Referer", "${line.url}/")
                    .header("User-Agent", USER_AGENT)
                    .get()
                    .build()
                val (directOk, directCode, directErr) = executeProbeRequest(directReq)
                if (directOk) {
                    val elapsed = (monotonicMs() - started).coerceAtLeast(1L)
                    return@withContext LineProbeResult(
                        url = line.url,
                        name = line.name,
                        host = line.host,
                        ok = true,
                        ms = elapsed,
                        status = directCode,
                        error = null
                    )
                }

                if (!edgeEnvelopeDisabledHosts.contains(line.url)) {
                    val envelope = JSONObject().apply {
                        put("method", "GET")
                        put("path", "/api/videos?page=1&size=1")
                        put("body", "")
                        put("content_type", "")
                    }
                    val edgeReq = Request.Builder()
                        .url("${line.url}/api/edge/request")
                        .header("Accept", "application/json")
                        .header("Origin", line.url)
                        .header("Referer", "${line.url}/")
                        .header("User-Agent", USER_AGENT)
                        .post(envelope.toString().toRequestBody("application/json".toMediaType()))
                        .build()
                    val (edgeOk, edgeCode, edgeErr) = executeProbeRequest(edgeReq)
                    if (edgeOk) {
                        val elapsed = (monotonicMs() - started).coerceAtLeast(1L)
                        return@withContext LineProbeResult(
                            url = line.url,
                            name = line.name,
                            host = line.host,
                            ok = true,
                            ms = elapsed,
                            status = edgeCode,
                            error = null
                        )
                    }
                    if (edgeCode == 404 || edgeCode == 503) {
                        if (edgeEnvelopeDisabledHosts.size >= 64) edgeEnvelopeDisabledHosts.clear()
                        edgeEnvelopeDisabledHosts.add(line.url)
                    }
                    val elapsed = (monotonicMs() - started).coerceAtLeast(1L)
                    return@withContext LineProbeResult(
                        url = line.url,
                        name = line.name,
                        host = line.host,
                        ok = false,
                        ms = elapsed,
                        status = directCode.takeIf { it > 0 } ?: edgeCode,
                        error = directErr ?: edgeErr
                    )
                }

                val elapsed = (monotonicMs() - started).coerceAtLeast(1L)
                LineProbeResult(
                    url = line.url,
                    name = line.name,
                    host = line.host,
                    ok = false,
                    ms = elapsed,
                    status = directCode,
                    error = directErr
                )
            } catch (ce: kotlinx.coroutines.CancellationException) {
                throw ce
            } catch (e: Exception) {
                currentCoroutineContext().ensureActive()
                val elapsed = (monotonicMs() - started).coerceAtLeast(1L)
                LineProbeResult(
                    url = line.url,
                    name = line.name,
                    host = line.host,
                    ok = false,
                    ms = elapsed,
                    status = null,
                    error = AuraSecurityGuard.maskSecretDomains(e.message ?: e.javaClass.simpleName)
                )
            }
        }
    }

    suspend fun probeAllLines(): List<LineProbeResult> {
        if (offlineOnlyMode) return emptyList()
        hostCooldownUntilMs.clear()
        discoverMirrors(force = true)
        return coroutineScope {
            availableLines().map { line ->
                async(Dispatchers.IO) { probeLine(line) }
            }.awaitAll()
        }
    }

    suspend fun runNetworkDiagnostics(): NetDiagReport {
        if (offlineOnlyMode) {
            val base = currentBase
            return NetDiagReport(
                verdict = "OFFLINE",
                summary = "Offline-Only Mode is active · Network diagnostics paused",
                advice = "Disable Offline-Only Mode to run live DNS, TCP, and API checks.",
                baseLine = base,
                dnsOk = false,
                dnsMs = 0L,
                tcpOk = false,
                tcpMs = 0L,
                httpStatus = 0,
                httpMs = 0L,
                proxyMode = proxyMode.label,
                strictSecurity = strictSecurity,
                rawText = "Offline-Only Mode is active · Network diagnostics paused"
            )
        }
        return withContext(Dispatchers.IO) {
            val base = currentBase
            val parsedUri = runCatching { URI(base) }.getOrNull()
            val host = parsedUri?.host ?: AuraSecurityGuard.resolveUpstreamHost1()
            val port = parsedUri?.port?.takeIf { it > 0 }
                ?: if (parsedUri?.scheme.equals("http", ignoreCase = true)) 80 else 443

            val dnsStart = monotonicMs()
            val dnsOk = try {
                InetAddress.getByName(host) != null
            } catch (ce: kotlinx.coroutines.CancellationException) {
                throw ce
            } catch (_: Exception) {
                currentCoroutineContext().ensureActive()
                false
            }
            val dnsMs = (monotonicMs() - dnsStart).coerceAtLeast(1L)

            val tcpStart = monotonicMs()
            val tcpOk = try {
                Socket().use { s ->
                    s.connect(InetSocketAddress(host, port), 3000)
                    true
                }
            } catch (ce: kotlinx.coroutines.CancellationException) {
                throw ce
            } catch (_: Exception) {
                currentCoroutineContext().ensureActive()
                false
            }
            val tcpMs = (monotonicMs() - tcpStart).coerceAtLeast(1L)

            val probe = probeLine(LineItem("Current Line", base, host))
            val httpStatus = probe.status ?: 0
            val httpMs = probe.ms

            val invalidCustomProxy = proxyMode == ProxyMode.CUSTOM &&
                customProxyUrl.isNotBlank() &&
                parseProxy(customProxyUrl) == null
            val verdict = when {
                invalidCustomProxy -> "UNREACHABLE"
                dnsOk && tcpOk && probe.ok -> "HEALTHY"
                dnsOk && tcpOk -> "DEGRADED"
                else -> "UNREACHABLE"
            }
            val maskedHost = AuraSecurityGuard.maskSecretDomains(host)
            val maskedBase = AuraSecurityGuard.maskSecretDomains(base)
            val maskedProxy = customProxyUrl
                .takeIf { it.isNotEmpty() }
                ?.replace(Regex("://[^/@]+@"), "://***@")
                ?.let { AuraSecurityGuard.maskSecretDomains(it) }
                ?: "none"
            val summary = when {
                invalidCustomProxy -> "Invalid custom proxy URL configuration ($maskedProxy). Fix or disable Custom Proxy in Settings."
                verdict == "HEALTHY" -> "All transport layers healthy ($maskedHost responded in ${httpMs}ms)"
                verdict == "DEGRADED" -> "Host reachable over TCP but API probe returned ${probe.error?.let { AuraSecurityGuard.maskSecretDomains(it) } ?: "HTTP $httpStatus"}"
                else -> "Cannot reach $maskedHost (${probe.error?.let { AuraSecurityGuard.maskSecretDomains(it) } ?: "DNS/TCP blocked"}). Switch mirror line or configure proxy."
            }
            val advice = "Active Line: $maskedBase | Proxy: ${proxyMode.label} | Strict Security: ${if (strictSecurity) "ON" else "OFF"}"
            val rawReport = buildString {
                appendLine("=== AuraStream Network Diagnostic Report ===")
                appendLine("Version: ${com.aurastream.app.BuildConfig.VERSION_NAME} (Android Native Client)")
                appendLine("Verdict: $verdict")
                appendLine("Summary: $summary")
                appendLine("Active Line: $maskedBase (custom=$isCustomLine)")
                appendLine("DNS Lookup ($maskedHost): ${if (dnsOk) "OK" else "FAIL"} (${dnsMs}ms)")
                appendLine("TCP Handshake (:$port): ${if (tcpOk) "OK" else "FAIL"} (${tcpMs}ms)")
                appendLine("HTTPS Edge Probe: ${if (probe.ok) "OK" else "FAIL"} (HTTP $httpStatus, ${httpMs}ms)")
                if (!probe.error.isNullOrBlank()) {
                    appendLine("Probe Error: ${AuraSecurityGuard.maskSecretDomains(probe.error)}")
                }
                appendLine("Proxy Mode: ${proxyMode.id} ($maskedProxy)${if (invalidCustomProxy) " [INVALID]" else ""}")
                appendLine("Strict Security Guard: $strictSecurity")
                appendLine("Author: This App Created by AAA. All rights reserved.")
            }

            NetDiagReport(
                verdict = verdict,
                summary = summary,
                advice = advice,
                baseLine = base,
                dnsOk = dnsOk,
                dnsMs = dnsMs,
                tcpOk = tcpOk,
                tcpMs = tcpMs,
                httpStatus = httpStatus,
                httpMs = httpMs,
                proxyMode = proxyMode.label,
                strictSecurity = strictSecurity,
                rawText = rawReport
            )
        }
    }

    fun formatCount(n: Int): String {
        return when {
            n >= 1_000_000 -> String.format(java.util.Locale.US, "%.1fM", n / 1_000_000.0).replace(".0M", "M")
            n >= 1_000 -> String.format(java.util.Locale.US, "%.1fK", n / 1_000.0).replace(".0K", "K")
            else -> n.toString()
        }
    }

    fun formatTime(seconds: Int): String {
        val safe = seconds.coerceAtLeast(0)
        val m = safe / 60
        val s = safe % 60
        return String.format(java.util.Locale.US, "%d:%02d", m, s)
    }

    fun formatBytes(bytes: Long): String {
        if (bytes <= 0L) return "0 MB"
        val mb = bytes.toDouble() / (1024.0 * 1024.0)
        return if (mb >= 1024.0) {
            String.format(java.util.Locale.US, "%.2f GB", mb / 1024.0)
        } else {
            String.format(java.util.Locale.US, "%.1f MB", mb.coerceAtLeast(0.1))
        }
    }
}

// HLS_DOWNLOAD_URI_ATTR_REGEX and HLS_DOWNLOAD_BYTERANGE_ATTR_REGEX live in AuraApiMediaDownloader.kt.

private val SEASON_SUFFIX_REGEX = Regex(
    """(?i)\s*[:：\-–—·]?\s*(?:season\s*\d+|s\d+\b|part\s*\d+|vol\.?\s*\d+|第[一二三四五六七八九十百0-9]+[季部篇])\s*$"""
)

fun extractSeasonBaseTitle(title: String): String? {
    val trimmed = title.trim()
    if (trimmed.isEmpty()) return null
    val match = SEASON_SUFFIX_REGEX.find(trimmed) ?: return null
    val base = trimmed.substring(0, match.range.first).trim().trimEnd(':', '：', '-', '–', '—', '·')
    return base.takeIf { it.length >= 2 }
}

internal fun okhttp3.ResponseBody.readUtf8Bounded(maxBytes: Long = 2L * 1024L * 1024L): String {
    val declared = contentLength()
    if (declared > maxBytes) {
        throw java.io.IOException("Response body exceeds ${maxBytes / (1024L * 1024L)} MB limit")
    }
    val initialCap = if (declared in 1L..maxBytes) declared.toInt() else 16 * 1024
    val out = java.io.ByteArrayOutputStream(minOf(initialCap, 256 * 1024))
    val buf = ByteArray(16 * 1024)
    var total = 0L
    byteStream().use { ins ->
        while (true) {
            val read = ins.read(buf)
            if (read == -1) break
            total += read
            if (total > maxBytes) {
                throw java.io.IOException("Response body exceeds ${maxBytes / (1024L * 1024L)} MB limit")
            }
            out.write(buf, 0, read)
        }
    }
    return out.toString("UTF-8")
}

internal fun isTransportTimeoutOrConnectError(t: Throwable): Boolean =
    t is java.net.SocketTimeoutException ||
        t is java.net.UnknownHostException ||
        t is java.net.ConnectException ||
        t is java.net.NoRouteToHostException ||
        t is java.net.SocketException

