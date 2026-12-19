package com.aurastream.app.data

import android.content.Context
import android.util.Base64
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.firstOrNull
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.intOrNull
import okhttp3.ConnectionPool
import okhttp3.Dispatcher
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedOutputStream
import java.io.File
import java.io.FileOutputStream
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Proxy
import java.net.Socket
import java.net.URI
import java.net.URLEncoder
import java.nio.ByteBuffer
import java.security.KeyFactory
import java.security.KeyPairGenerator
import java.security.SecureRandom
import java.security.interfaces.ECPublicKey
import java.security.spec.ECGenParameterSpec
import java.security.spec.ECPoint
import java.security.spec.ECPublicKeySpec
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import javax.crypto.Cipher
import javax.crypto.KeyAgreement
import javax.crypto.Mac
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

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
    private const val USER_AGENT =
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
    var lastNetworkError: String? = null
        private set

    fun clearLastNetworkError() {
        lastNetworkError = null
    }

    var baseLineUrl: String
        get() = currentBase
        set(value) {
            setLine(value, custom = FIXED_LINES.none { it.url == value })
        }

    private val memoryCache = ConcurrentHashMap<String, Pair<Long, Any>>()
    private val inFlightRequests = ConcurrentHashMap<String, Deferred<Any?>>()
    private val inFlightScope = CoroutineScope(
        SupervisorJob() + Dispatchers.IO + kotlinx.coroutines.CoroutineExceptionHandler { _, _ -> }
    )
    private val dxSessions = ConcurrentHashMap<String, Dx150Session>()
    private val dxHandshakeLocks = ConcurrentHashMap<String, Any>()
    private val hostCooldownUntilMs = ConcurrentHashMap<String, Long>()
    private val parallelRangeDisabledHosts = ConcurrentHashMap.newKeySet<String>()

    private val monotonicOriginNs: Long = System.nanoTime()
    private fun monotonicMs(): Long =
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
        while (true) {
            val existing = inFlightRequests[key]
            if (existing != null) {
                if (!existing.isCompleted && !existing.isCancelled) {
                    existing.start()
                    return existing.await() as T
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
                return candidate.await() as T
            } else {
                candidate.cancel()
                if (!raced.isCompleted && !raced.isCancelled) {
                    raced.start()
                    return raced.await() as T
                }
                inFlightRequests.remove(key, raced)
            }
        }
    }

    private val playbackJsonParser = Json { ignoreUnknownKeys = true; isLenient = true }

    private fun JSONObject?.cleanStr(vararg keys: String): String {
        if (this == null) return ""
        for (key in keys) {
            if (!has(key) || isNull(key)) continue
            val value = opt(key)
            if (value == null || value === JSONObject.NULL || value is JSONObject || value is JSONArray) continue
            val raw = value.toString().trim()
            if (raw.isNotEmpty() && !raw.equals("null", ignoreCase = true) && !raw.equals("undefined", ignoreCase = true)) {
                return raw
            }
        }
        return ""
    }

    private fun JsonObject?.cleanJsonStr(vararg keys: String): String {
        if (this == null) return ""
        for (key in keys) {
            val elem = this[key] ?: continue
            if (elem is JsonNull || elem !is JsonPrimitive) continue
            val raw = elem.content.trim()
            if (raw.isNotEmpty() && !raw.equals("null", ignoreCase = true) && !raw.equals("undefined", ignoreCase = true)) {
                return raw
            }
        }
        return ""
    }

    private fun JsonObject?.cleanJsonInt(vararg keys: String, default: Int = 0): Int {
        if (this == null) return default
        for (key in keys) {
            val elem = this[key] as? JsonPrimitive ?: continue
            if (elem is JsonNull) continue
            elem.intOrNull?.let { return it }
            elem.doubleOrNull?.toInt()?.let { return it }
        }
        return default
    }

    private fun JsonObject?.cleanJsonFloat(vararg keys: String, default: Float = 0f): Float {
        if (this == null) return default
        for (key in keys) {
            val elem = this[key] as? JsonPrimitive ?: continue
            if (elem is JsonNull) continue
            elem.doubleOrNull?.toFloat()?.let { return it }
        }
        return default
    }

    private data class Dx150Session(
        val baseUrl: String,
        val kid: String,
        val sid: String,
        val reqKey: ByteArray,
        val resKey: ByteArray,
        val expiresAtMs: Long,
        val seq: AtomicInteger = AtomicInteger(1)
    )

    fun availableLines(): List<LineItem> {
        val merged = linkedMapOf<String, LineItem>()
        if (isCustomLine && (currentBase.startsWith("https://") || (!strictSecurity && currentBase.startsWith("http://")))) {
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

    private fun applyProxyConfig(builder: OkHttpClient.Builder): OkHttpClient.Builder {
        when (proxyMode) {
            ProxyMode.OFF -> builder.proxy(Proxy.NO_PROXY)
            ProxyMode.CUSTOM -> {
                parseProxy(customProxyUrl)?.let { builder.proxy(it) }
            }
            ProxyMode.SYSTEM -> Unit
        }
        return builder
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
            .connectionPool(sharedBaseClient.connectionPool)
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
        return timeoutClients.getOrPut(timeoutSec) {
            sharedBaseClient.newBuilder()
                .connectTimeout(timeoutSec, TimeUnit.SECONDS)
                .readTimeout(timeoutSec, TimeUnit.SECONDS)
                .writeTimeout(timeoutSec, TimeUnit.SECONDS)
                .build()
        }
    }

    fun mediaStreamingHttpClient(): OkHttpClient {
        sharedStreamingClient?.let { return it }
        return synchronized(this) {
            sharedStreamingClient ?: sharedBaseClient.newBuilder()
                .connectTimeout(8, TimeUnit.SECONDS)
                .readTimeout(15, TimeUnit.SECONDS)
                .writeTimeout(12, TimeUnit.SECONDS)
                .build()
                .also { sharedStreamingClient = it }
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

    private fun parseProxy(raw: String): Proxy? {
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
            Proxy(type, InetSocketAddress(host, port))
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
        discoveredLines = emptyList()
        lastMirrorDiscoveryMonoMs = null
        lastNetworkError = null
        cancelAndClearInFlightRequests()
    }

    private fun cancelAndClearInFlightRequests() {
        val keys = inFlightRequests.keys.toList()
        for (k in keys) {
            inFlightRequests.remove(k)?.cancel()
        }
        runCatching { sharedBaseClient.dispatcher.cancelAll() }
        runCatching { sharedStreamingClient?.dispatcher?.cancelAll() }
        timeoutClients.values.forEach { client ->
            runCatching { client.dispatcher.cancelAll() }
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
            oldTimeouts = timeoutClients.values.toList()
            sharedBaseClient = createBaseHttpClient()
            sharedStreamingClient = null
            sharedDownloadClient = null
            timeoutClients.clear()
        }
        oldTimeouts.forEach { client -> runCatching { client.connectionPool.evictAll() } }
        runCatching { oldStreaming?.connectionPool?.evictAll() }
        runCatching { oldDownload?.connectionPool?.evictAll() }
        runCatching { oldBase?.connectionPool?.evictAll() }
    }

    fun setProxyConfig(mode: ProxyMode, url: String) {
        var oldBase: OkHttpClient? = null
        var oldStreaming: OkHttpClient? = null
        var oldDownload: OkHttpClient? = null
        var oldTimeouts: List<OkHttpClient> = emptyList()
        synchronized(this) {
            proxyMode = mode
            customProxyUrl = url.trim()
            oldBase = sharedBaseClient
            oldStreaming = sharedStreamingClient
            oldDownload = sharedDownloadClient
            oldTimeouts = timeoutClients.values.toList()
            sharedBaseClient = createBaseHttpClient()
            sharedStreamingClient = null
            sharedDownloadClient = null
            timeoutClients.clear()
            memoryCache.clear()
            dxSessions.clear()
            hostCooldownUntilMs.clear()
        }
        oldTimeouts.forEach { client -> runCatching { client.connectionPool.evictAll() } }
        runCatching { oldStreaming?.connectionPool?.evictAll() }
        runCatching { oldDownload?.connectionPool?.evictAll() }
        runCatching { oldBase?.connectionPool?.evictAll() }
    }

    fun apiCacheEntryCount(): Int = memoryCache.size

    fun clearApiCache(preserveActiveSessions: Boolean = false): Int {
        if (!preserveActiveSessions) {
            val size = memoryCache.size
            memoryCache.clear()
            dxSessions.clear()
            hostCooldownUntilMs.clear()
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
            cleaned.startsWith("https://") || cleaned.startsWith("http://") || cleaned.startsWith("file://") -> cleaned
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
                    client.newCall(req).execute().use { resp ->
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
                                    val host = runCatching { URI(candidate).host?.lowercase() }.getOrNull()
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
                } catch (ce: kotlinx.coroutines.CancellationException) {
                    throw ce
                } catch (_: Exception) {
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

    private fun parseEnvelopeData(rawText: String): Any? {
        val trimmed = rawText.trim()
        if (trimmed.isEmpty()) return null
        return try {
            when {
                trimmed.startsWith("[") -> JSONArray(trimmed)
                trimmed.startsWith("{") -> {
                    val obj = JSONObject(trimmed)
                    if (obj.has("status")) {
                        val status = obj.optInt("status", -1)
                        val msg = obj.optString("msg", "")
                        val dataVal = obj.opt("data")
                        val isSuccess = status == 1 ||
                            (status == 0 && (msg.equals("success", ignoreCase = true) || msg.isBlank()) &&
                                dataVal != null && dataVal != JSONObject.NULL)
                        if (isSuccess) {
                            if (dataVal != null && dataVal != JSONObject.NULL) dataVal else obj
                        } else {
                            null
                        }
                    } else if (obj.has("code")) {
                        val code = obj.optInt("code", -1)
                        if (code == 0 || code == 200 || code == 1) {
                            obj.opt("data")?.takeIf { it != JSONObject.NULL } ?: obj
                        } else {
                            null
                        }
                    } else {
                        obj
                    }
                }
                else -> null
            }
        } catch (_: Exception) {
            null
        }
    }

    // --- dx150-edge-v1 Encrypted Tunnel (ECDH P-256 + HKDF-SHA256 + AES-GCM) ---

    private fun base64UrlEncode(bytes: ByteArray): String =
        Base64.encodeToString(bytes, Base64.URL_SAFE or Base64.NO_WRAP or Base64.NO_PADDING)

    private fun base64UrlDecode(text: String): ByteArray =
        Base64.decode(text, Base64.URL_SAFE or Base64.NO_WRAP)

    private fun ecPublicKeyToUncompressedBytes(pubKey: ECPublicKey): ByteArray {
        val x = pubKey.w.affineX.toByteArray()
        val y = pubKey.w.affineY.toByteArray()
        val out = ByteArray(65)
        out[0] = 0x04
        copyCoordinate(x, out, 1)
        copyCoordinate(y, out, 33)
        return out
    }

    private fun copyCoordinate(src: ByteArray, dst: ByteArray, offset: Int) {
        val len = src.size
        if (len >= 32) {
            System.arraycopy(src, len - 32, dst, offset, 32)
        } else {
            System.arraycopy(src, 0, dst, offset + (32 - len), len)
        }
    }

    private fun decodeUncompressedEcPublicKey(raw: ByteArray, params: java.security.spec.ECParameterSpec): ECPublicKey {
        val offset = if (raw.size == 65 && raw[0] == 0x04.toByte()) 1 else 0
        require(raw.size - offset >= 64) { "Invalid P-256 public key length" }
        val xBytes = raw.copyOfRange(offset, offset + 32)
        val yBytes = raw.copyOfRange(offset + 32, offset + 64)
        val point = ECPoint(java.math.BigInteger(1, xBytes), java.math.BigInteger(1, yBytes))
        val keySpec = ECPublicKeySpec(point, params)
        return KeyFactory.getInstance("EC").generatePublic(keySpec) as ECPublicKey
    }

    private fun hkdfSha256(ikm: ByteArray, salt: ByteArray, info: ByteArray, length: Int = 32): ByteArray {
        val effectiveSalt = if (salt.isEmpty()) ByteArray(32) else salt
        val prkMac = Mac.getInstance("HmacSHA256")
        prkMac.init(SecretKeySpec(effectiveSalt, "HmacSHA256"))
        val prk = prkMac.doFinal(ikm)

        val result = ByteArray(length)
        var t = ByteArray(0)
        var offset = 0
        var counter = 1
        while (offset < length) {
            val mac = Mac.getInstance("HmacSHA256")
            mac.init(SecretKeySpec(prk, "HmacSHA256"))
            mac.update(t)
            mac.update(info)
            mac.update(counter.toByte())
            t = mac.doFinal()
            val toCopy = minOf(t.size, length - offset)
            System.arraycopy(t, 0, result, offset, toCopy)
            offset += toCopy
            counter++
        }
        return result
    }

    private fun getOrEstablishDx150Session(client: OkHttpClient, base: String): Dx150Session? {
        val existing = dxSessions[base]
        if (existing != null && existing.expiresAtMs > System.currentTimeMillis() + 15_000L) {
            return existing
        }
        val baseLock = dxHandshakeLocks.computeIfAbsent(base) { Any() }
        synchronized(baseLock) {
            val rechecked = dxSessions[base]
            if (rechecked != null && rechecked.expiresAtMs > System.currentTimeMillis() + 15_000L) {
                return rechecked
            }
            return try {
                val kpg = KeyPairGenerator.getInstance("EC")
                kpg.initialize(ECGenParameterSpec("secp256r1"))
                val kp = kpg.generateKeyPair()
                val ecPub = kp.public as ECPublicKey
                val clientPubB64 = base64UrlEncode(ecPublicKeyToUncompressedBytes(ecPub))

                val helloBody = JSONObject().apply {
                    put("v", 1)
                    put("type", "hello")
                    put("client_pub", clientPubB64)
                }
                val req = Request.Builder()
                    .url("$base/api/playback/request")
                    .header("Accept", "application/json")
                    .header("Origin", base)
                    .header("Referer", "$base/")
                    .header("User-Agent", USER_AGENT)
                    .post(helloBody.toString().toRequestBody("application/json".toMediaType()))
                    .build()

                client.newCall(req).execute().use { resp ->
                    if (!resp.isSuccessful) return null
                    val raw = resp.body?.string()?.trim().orEmpty()
                    if (!raw.startsWith("{")) return null
                    val root = JSONObject(raw)
                    val obj = root.optJSONObject("data") ?: root
                    val serverPubStr = obj.optString("server_pub", "")
                    val saltStr = obj.optString("salt", "")
                    val kid = obj.optString("kid", "")
                    val sid = obj.optString("sid", "")
                    if (serverPubStr.isBlank() || kid.isBlank() || sid.isBlank()) return null

                    val serverPubKey = decodeUncompressedEcPublicKey(base64UrlDecode(serverPubStr), ecPub.params)
                    val ka = KeyAgreement.getInstance("ECDH")
                    ka.init(kp.private)
                    ka.doPhase(serverPubKey, true)
                    val sharedSecret = ka.generateSecret()

                    val saltBytes = if (saltStr.isNotBlank()) {
                        runCatching { base64UrlDecode(saltStr) }.getOrElse { saltStr.toByteArray(Charsets.UTF_8) }
                    } else ByteArray(32)
                    val scope = obj.optString("scope", "playback")
                    val defaultHost = AuraSecurityGuard.resolveUpstreamHost1()
                    val site = obj.optString("site", runCatching { URI(base).host ?: defaultHost }.getOrDefault(defaultHost))

                    val reqInfo = "dx150-edge-v1\n$scope\n$site\n$kid\n$sid\nreq".toByteArray(Charsets.UTF_8)
                    val resInfo = "dx150-edge-v1\n$scope\n$site\n$kid\n$sid\nres".toByteArray(Charsets.UTF_8)
                    val reqKey = hkdfSha256(sharedSecret, saltBytes, reqInfo, 32)
                    val resKey = hkdfSha256(sharedSecret, saltBytes, resInfo, 32)
                    val expiresAtSec = obj.optLong("expires_at", (System.currentTimeMillis() / 1000L) + 300L)
                    val expiresMs = if (expiresAtSec > 10_000_000_000L) expiresAtSec else expiresAtSec * 1000L

                    Dx150Session(
                        baseUrl = base,
                        kid = kid,
                        sid = sid,
                        reqKey = reqKey,
                        resKey = resKey,
                        expiresAtMs = expiresMs
                    ).also { dxSessions[base] = it }
                }
            } catch (_: Exception) {
                null
            }
        }
    }

    private fun tryDx150Call(
        client: OkHttpClient,
        base: String,
        method: String,
        path: String,
        bodyJson: JSONObject?
    ): Any? {
        val session = getOrEstablishDx150Session(client, base) ?: return null
        return try {
            val seq = session.seq.getAndIncrement()
            val ts = System.currentTimeMillis() / 1000L
            val innerPayload = JSONObject().apply {
                put("method", method)
                put("path", path)
                put(
                    "body",
                    if (bodyJson != null) {
                        Base64.encodeToString(bodyJson.toString().toByteArray(Charsets.UTF_8), Base64.NO_WRAP)
                    } else ""
                )
                put("content_type", if (bodyJson != null) "application/json" else "")
            }.toString().toByteArray(Charsets.UTF_8)

            val iv = ByteArray(12).also { SecureRandom().nextBytes(it) }
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.ENCRYPT_MODE, SecretKeySpec(session.reqKey, "AES"), GCMParameterSpec(128, iv))
            val encrypted = cipher.doFinal(innerPayload)

            val callEnvelope = JSONObject().apply {
                put("v", 1)
                put("type", "call")
                put("kid", session.kid)
                put("sid", session.sid)
                put("seq", seq)
                put("ts", ts)
                put("iv", base64UrlEncode(iv))
                put("ciphertext", base64UrlEncode(encrypted))
            }
            val req = Request.Builder()
                .url("$base/api/playback/request")
                .header("Accept", "application/json")
                .header("Origin", base)
                .header("Referer", "$base/")
                .header("User-Agent", USER_AGENT)
                .post(callEnvelope.toString().toRequestBody("application/json".toMediaType()))
                .build()

            client.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) {
                    if (resp.code == 401 || resp.code == 403 || resp.code >= 500) {
                        dxSessions.remove(base)
                    }
                    return null
                }
                val raw = resp.body?.string()?.trim().orEmpty()
                if (!raw.startsWith("{")) {
                    dxSessions.remove(base)
                    return null
                }
                val respObj = JSONObject(raw)
                val ctStr = respObj.optString("ciphertext", "")
                if (ctStr.isBlank()) {
                    val parsed = parseEnvelopeData(raw)
                    if (parsed == null) dxSessions.remove(base)
                    return parsed
                }
                val ivField = respObj.optString("iv", "")
                val ctBytes = base64UrlDecode(ctStr)
                val (resIv, resCipher) = if (ivField.isNotBlank()) {
                    base64UrlDecode(ivField) to ctBytes
                } else {
                    if (ctBytes.size <= 12) {
                        dxSessions.remove(base)
                        return null
                    }
                    ctBytes.copyOfRange(0, 12) to ctBytes.copyOfRange(12, ctBytes.size)
                }
                val dec = Cipher.getInstance("AES/GCM/NoPadding")
                dec.init(Cipher.DECRYPT_MODE, SecretKeySpec(session.resKey, "AES"), GCMParameterSpec(128, resIv))
                val plain = String(dec.doFinal(resCipher), Charsets.UTF_8)
                val parsed = parseEnvelopeData(plain)
                if (parsed == null) dxSessions.remove(base)
                parsed
            }
        } catch (_: Exception) {
            dxSessions.remove(base)
            null
        }
    }

    private fun tryEdgeEnvelopeCall(
        client: OkHttpClient,
        base: String,
        method: String,
        path: String,
        bodyJson: JSONObject?,
        httpStatusOut: IntArray? = null
    ): Any? {
        return try {
            val encodedBody = if (bodyJson != null) {
                Base64.encodeToString(bodyJson.toString().toByteArray(Charsets.UTF_8), Base64.NO_WRAP)
            } else ""
            val envelope = JSONObject().apply {
                put("method", method)
                put("path", path)
                put("body", encodedBody)
                put("content_type", if (bodyJson != null) "application/json" else "")
            }
            val req = Request.Builder()
                .url("$base/api/edge/request")
                .header("Accept", "application/json")
                .header("Origin", base)
                .header("Referer", "$base/")
                .header("User-Agent", USER_AGENT)
                .post(envelope.toString().toRequestBody("application/json".toMediaType()))
                .build()
            client.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) {
                    if (httpStatusOut != null && httpStatusOut.isNotEmpty()) {
                        httpStatusOut[0] = resp.code
                    }
                    return null
                }
                val text = resp.body?.string().orEmpty()
                parseEnvelopeData(text)
            }
        } catch (_: Exception) {
            null
        }
    }

    private fun tryDirectCall(
        client: OkHttpClient,
        base: String,
        method: String,
        path: String,
        bodyJson: JSONObject?,
        httpStatusOut: IntArray? = null
    ): Any? {
        return try {
            val reqBuilder = Request.Builder()
                .url("$base$path")
                .header("Accept", "application/json")
                .header("Origin", base)
                .header("Referer", "$base/")
                .header("User-Agent", USER_AGENT)
            if (method.equals("POST", ignoreCase = true)) {
                val payload = (bodyJson?.toString() ?: "{}").toRequestBody("application/json".toMediaType())
                reqBuilder.post(payload)
            } else {
                reqBuilder.get()
            }
            client.newCall(reqBuilder.build()).execute().use { resp ->
                if (!resp.isSuccessful) {
                    if (httpStatusOut != null && httpStatusOut.isNotEmpty()) {
                        httpStatusOut[0] = resp.code
                    }
                    return null
                }
                val text = resp.body?.string().orEmpty()
                parseEnvelopeData(text)
            }
        } catch (_: Exception) {
            null
        }
    }

    private suspend fun requestUpstream(
        method: String,
        path: String,
        bodyJson: JSONObject? = null,
        preferDx150: Boolean = false
    ): Any? {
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
            fun tryCandidateBase(base: String, totalCandidates: Int): Any? {
                if (lineEpoch.get() != startEpoch) return null
                try {
                    val lastStatus = intArrayOf(0)
                    val result = if (preferDx150) {
                        tryDx150Call(client, base, method, path, bodyJson)
                            ?: tryEdgeEnvelopeCall(client, base, method, path, bodyJson, lastStatus)
                            ?: tryDirectCall(client, base, method, path, bodyJson, lastStatus)
                    } else {
                        tryEdgeEnvelopeCall(client, base, method, path, bodyJson, lastStatus)
                            ?: tryDirectCall(client, base, method, path, bodyJson, lastStatus)
                            ?: tryDx150Call(client, base, method, path, bodyJson)
                    }
                    if (result != null) {
                        hostCooldownUntilMs.remove(base)
                        if (base != currentBase && lineEpoch.get() == startEpoch) {
                            currentBase = base
                            isCustomLine = FIXED_LINES.none { it.url == base }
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
                } catch (ce: kotlinx.coroutines.CancellationException) {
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
                if (lineEpoch.get() != startEpoch) break
                tryCandidateBase(base, candidates.size)?.let { return@withContext it }
            }

            // If all initial candidates failed on real upstream nodes and mirror discovery has not run yet, discover mirrors once and try any new ones
            if (lineEpoch.get() == startEpoch && !isLocalLoopback && autoLineFailover && discoveredLines.isEmpty()) {
                val discovered = runSuspendCatching { discoverMirrors(force = true) }.getOrNull().orEmpty()
                val newMirrors = discovered.map { it.url }.filterNot { it in candidates }
                for (base in newMirrors) {
                    if (lineEpoch.get() != startEpoch) break
                    tryCandidateBase(base, candidates.size + newMirrors.size)?.let { return@withContext it }
                }
            }

            lastNetworkError = AuraSecurityGuard.maskSecretDomains(
                lastErr ?: "Unable to reach Aura Cloud streaming nodes"
            )
            null
        }
    }

    private fun extractArray(payload: Any?): JSONArray? {
        if (payload == null) return null
        if (payload is JSONArray) return payload
        if (payload is JSONObject) {
            for (key in listOf("items", "list", "videos", "records", "rows", "ranks", "topics", "tags", "categories", "groups", "posts", "comments", "hot")) {
                val arr = payload.optJSONArray(key)
                if (arr != null) return arr
            }
            val nested = payload.opt("data")
            if (nested is JSONArray) return nested
            if (nested is JSONObject) return extractArray(nested)
        }
        return null
    }

    private fun extractVideoArray(payload: Any?): JSONArray? {
        if (payload == null) return null
        if (payload is JSONArray) return payload
        if (payload is JSONObject) {
            for (key in listOf("videos", "items", "list", "records", "rows", "ranks")) {
                val arr = payload.optJSONArray(key)
                if (arr != null) return arr
            }
            val nested = payload.opt("data")
            if (nested is JSONArray) return nested
            if (nested is JSONObject) return extractVideoArray(nested)
            val topicObj = payload.optJSONObject("topic") ?: payload.optJSONObject("tag")
            if (topicObj != null) return extractVideoArray(topicObj)
        }
        return null
    }

    private fun resolveVideoEntityId(item: JSONObject): Int {
        val explicitVid = item.optInt("video_id", item.optInt("drama_id", item.optInt("vid", 0)))
        if (explicitVid > 0) return explicitVid
        val nestedVid = item.optJSONObject("video")?.optInt("id", 0) ?: 0
        if (nestedVid > 0) return nestedVid
        return item.optInt("id", 0)
    }

    private fun isNonVideoMetadataObject(item: JSONObject): Boolean {
        val hasVideoSignals = item.has("video_id") ||
            item.has("drama_id") ||
            item.has("episode_count") ||
            item.has("episodes_count") ||
            item.has("total_episodes") ||
            item.has("video_url") ||
            item.has("play_url") ||
            item.has("cate") ||
            item.has("category_slug") ||
            item.has("is_finished") ||
            item.has("video")
        if (hasVideoSignals) return false
        return item.has("video_count") || item.has("hot_score") || item.has("tags") && item.optJSONArray("tags")?.optJSONObject(0)?.has("slug") == true
    }

    private fun parseTags(item: JSONObject): List<String> {
        val out = mutableListOf<String>()
        val tagsArr = item.optJSONArray("tags") ?: item.optJSONArray("tag_list")
        if (tagsArr != null) {
            for (i in 0 until tagsArr.length()) {
                val raw = tagsArr.opt(i)
                val name = when (raw) {
                    is JSONObject -> raw.cleanStr("name", "title")
                    is String -> raw.trim().takeUnless { it.equals("null", ignoreCase = true) }.orEmpty()
                    else -> ""
                }
                if (name.isNotBlank()) out.add(DramaTranslator.formatDramaTag(name))
            }
        } else {
            val tagStr = item.cleanStr("tags")
            if (tagStr.isNotBlank()) {
                tagStr.split(",", "，", "/", " ").map { it.trim() }.filter { it.isNotBlank() }.forEach {
                    out.add(DramaTranslator.formatDramaTag(it))
                }
            }
        }
        return out.map { it.trim() }.filter { it.isNotBlank() }.distinctBy { it.lowercase() }
    }

    private fun parseAuthor(item: JSONObject): Author {
        val authorObj = item.optJSONObject("author") ?: item.optJSONObject("user")
        val rawName = authorObj.cleanStr("name", "nickname")
            .ifBlank { item.cleanStr("author_name", "creator_name") }
        return Author(
            id = authorObj?.optInt("id", item.optInt("author_id", 0)) ?: item.optInt("author_id", 0),
            name = DramaTranslator.formatDramaAuthor(rawName.ifBlank { "Creator" }),
            avatar = resolveMediaUrl(authorObj.cleanStr("avatar", "avatar_url", "head_img")),
            followers = authorObj?.optInt("followers", authorObj.optInt("fans_count", 0)) ?: 0
        )
    }

    private fun extractCoverUrl(item: JSONObject): String {
        val flatRaw = item.cleanStr(
            "cover",
            "cover_url",
            "vertical_cover",
            "poster",
            "poster_url",
            "thumb",
            "thumb_url",
            "thumbnail",
            "cover_img",
            "cover_path",
            "thumb_img",
            "pic",
            "pic_url",
            "vod_pic",
            "litpic",
            "img",
            "img_url",
            "image",
            "image_url",
            "horizontal_cover",
            "banner"
        )
        val raw = if (flatRaw.isNotBlank()) {
            flatRaw
        } else {
            item.optJSONObject("cover")?.cleanStr("url", "src", "path", "img").orEmpty()
                .ifBlank { item.optJSONObject("poster")?.cleanStr("url", "src", "path", "img").orEmpty() }
                .ifBlank { item.optJSONObject("thumb")?.cleanStr("url", "src", "path", "img").orEmpty() }
        }
        return resolveMediaUrl(raw)
    }

    private fun parseVideoCards(payload: Any?, fallbackCate: String = "ai-duanju"): List<VideoCard> {
        val items = extractVideoArray(payload) ?: return emptyList()
        val out = mutableListOf<VideoCard>()
        for (i in 0 until items.length()) {
            val rawItem = items.optJSONObject(i) ?: continue
            if (isNonVideoMetadataObject(rawItem)) continue
            val item = rawItem.optJSONObject("video") ?: rawItem
            val id = resolveVideoEntityId(rawItem)
            val rawTitle = item.cleanStr("title", "name").ifBlank { rawItem.cleanStr("title", "name") }
            if (id <= 0 || rawTitle.isBlank()) continue
            val tags = parseTags(item).ifEmpty { parseTags(rawItem) }
            val epCount = item.optInt(
                "episode_count",
                item.optInt("episodes_count", item.optInt("total_episodes", rawItem.optInt("episode_count", 1)))
            ).coerceAtLeast(1)
            val totalEp = item.optInt("total_episodes", epCount).coerceAtLeast(epCount)
            val scoreVal = item.optDouble("score", item.optDouble("rating", rawItem.optDouble("score", 0.0)))
                .let { if (it.isNaN() || it <= 0.0) 0.0 else it }
            val cateVal = item.cleanStr("cate", "category_slug", "category")
                .ifBlank { rawItem.cleanStr("cate", "category_slug", "category") }
                .ifBlank { fallbackCate }
            val coverUrl = extractCoverUrl(item).ifBlank { extractCoverUrl(rawItem) }
            val titleText = DramaTranslator.formatDramaTitle(rawTitle).ifBlank { rawTitle }
            out.add(
                VideoCard(
                    id = id,
                    title = titleText,
                    cover = coverUrl,
                    description = DramaTranslator.formatDramaDesc(
                        item.cleanStr("description", "intro", "desc", "summary")
                            .ifBlank { rawItem.cleanStr("description", "intro", "desc", "summary") }
                    ),
                    tags = tags,
                    score = scoreVal,
                    episodeCount = epCount,
                    totalEpisodes = totalEp,
                    duration = item.cleanStr("duration"),
                    hot = item.optInt("hot", item.optInt("views", item.optInt("play_count", rawItem.optInt("hot", 0)))),
                    likeCount = item.optInt("like_count", item.optInt("likes", rawItem.optInt("like_count", 0))),
                    collectCount = item.optInt("collect_count", item.optInt("fav_count", rawItem.optInt("collect_count", 0))),
                    commentCount = item.optInt("comment_count", item.optInt("comments", rawItem.optInt("comment_count", 0))),
                    isFinished = item.optBoolean("is_finished", item.optInt("is_finished", 1) == 1),
                    isOriginal = item.optInt("is_original", rawItem.optInt("is_original", 0)),
                    cate = cateVal,
                    author = parseAuthor(item)
                )
            )
        }
        return out.distinctBy { it.id }
    }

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
            if (!sort.isNullOrBlank()) queryParts.add("sort=$sort")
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
            val path = if (cate == "original") {
                "/api/videos?is_original=1&page=$page&size=24&sort=$sort"
            } else {
                "/api/videos/category/$cate?page=$page&size=24&sort=$sort"
            }
            var parsed = parseVideoCards(requestUpstream("GET", path), fallbackCate = cate)
            if (parsed.isEmpty() && cate != "original") {
                parsed = parseVideoCards(
                    requestUpstream("GET", "/api/videos?cate=$cate&page=$page&size=24&sort=$sort"),
                    fallbackCate = cate
                )
            }
            if (parsed.isEmpty() && cate == "ai-manju") {
                for (altSlug in listOf("manju", "dongman", "anime")) {
                    val alt = parseVideoCards(
                        requestUpstream("GET", "/api/videos/category/$altSlug?page=$page&size=24&sort=$sort"),
                        fallbackCate = cate
                    ).ifEmpty {
                        parseVideoCards(
                            requestUpstream("GET", "/api/videos?cate=$altSlug&page=$page&size=24&sort=$sort"),
                            fallbackCate = cate
                        )
                    }
                    if (alt.isNotEmpty()) {
                        parsed = alt
                        break
                    }
                }
            }
            if (parsed.isEmpty() && sort != "hot") {
                val hotFallbackPath = if (cate == "original") {
                    "/api/videos?is_original=1&page=$page&size=24&sort=hot"
                } else {
                    "/api/videos/category/$cate?page=$page&size=24&sort=hot"
                }
                parsed = parseVideoCards(requestUpstream("GET", hotFallbackPath), fallbackCate = cate)
            }
            if (parsed.isEmpty() && (cate == "ai-manju" || cate == "ai-duanju")) {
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
            val detail = Detail(
                id = obj.optInt("id", id),
                title = DramaTranslator.formatDramaTitle(rawTitle).ifBlank { rawTitle.ifBlank { "Series #$id" } },
                description = DramaTranslator.formatDramaDesc(obj.cleanStr("description", "intro", "desc")),
                cover = extractCoverUrl(obj),
                tags = parseTags(obj),
                score = obj.optDouble("score", 0.0).let { if (it.isNaN() || it <= 0.0) 0.0 else it },
                episodeCount = epCount,
                totalEpisodes = totalEp,
                episodes = finalEpisodes,
                likeCount = obj.optInt("like_count", obj.optInt("likes", 0)),
                collectCount = obj.optInt("collect_count", obj.optInt("fav_count", 0)),
                commentCount = obj.optInt("comment_count", obj.optInt("comments", 0)),
                hotCount = obj.optInt("hot", obj.optInt("views", obj.optInt("play_count", 0))),
                author = parseAuthor(obj),
                videoUrl = resolveMediaUrl(obj.cleanStr("video_url", "play_url", "hls", "url")),
                videoUrlHevc = resolveMediaUrl(obj.cleanStr("video_url_hevc", "hevc_url", "hevc")),
                isFinished = obj.optBoolean("is_finished", obj.optInt("is_finished", 1) == 1),
                isOriginal = obj.optInt("is_original", 0)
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
                val normalizedBase = baseTitle.lowercase()
                searched.filter { candidate ->
                    candidate.id != videoId &&
                        (candidate.title.lowercase().contains(normalizedBase) ||
                            extractSeasonBaseTitle(candidate.title)?.lowercase() == normalizedBase)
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

    private fun parseSubtitlesJson(obj: JsonObject): List<SubtitleCue> {
        val arr = (obj["subtitles"] as? JsonArray) ?: (obj["captions"] as? JsonArray) ?: return emptyList()
        val out = mutableListOf<SubtitleCue>()
        for (elem in arr) {
            val cue = elem as? JsonObject ?: continue
            val rawText = cue.cleanJsonStr("text", "content", "caption", "line")
            if (rawText.isBlank()) continue
            val text = DramaTranslator.formatCommentText(rawText)
                .ifBlank { DramaTranslator.stripEmojis(rawText).trim() }
            if (text.isBlank()) continue
            val rawStartSec = cue.cleanJsonFloat("start", "startSec", "start_sec", default = -1f)
            val start = if (rawStartSec >= 0f) {
                rawStartSec
            } else {
                (cue.cleanJsonFloat("startMs", "start_ms", default = 0f) / 1000f).coerceAtLeast(0f)
            }
            val rawEndSec = cue.cleanJsonFloat("end", "endSec", "end_sec", default = -1f)
            val rawEnd = if (rawEndSec >= 0f) {
                rawEndSec
            } else {
                val rawEndMs = cue.cleanJsonFloat("endMs", "end_ms", default = -1f)
                if (rawEndMs >= 0f) rawEndMs / 1000f else start + 3f
            }
            val end = maxOf(rawEnd, start + 0.6f)
            out.add(SubtitleCue(startSec = start, endSec = end, text = text))
        }
        return out
    }

    internal fun parsePlaybackObject(id: Int, epNum: Int, rootObj: JSONObject): PlayInfo? {
        val raw = runCatching { rootObj.toString() }.getOrNull().orEmpty()
        if (raw.isBlank()) return null
        return parsePlaybackJson(id, epNum, raw)
    }

    internal fun parsePlaybackJson(id: Int, epNum: Int, rawJson: String): PlayInfo? {
        val rootObj = runCatching { playbackJsonParser.parseToJsonElement(rawJson) as? JsonObject }.getOrNull()
            ?: return null
        val obj = (rootObj["playback"] as? JsonObject)
            ?: (rootObj["episode"] as? JsonObject)
            ?: rootObj
        val streams = obj["streams"] as? JsonObject
        var mainStream = resolveMediaUrl(
            streams.cleanJsonStr("main", "hls", "m3u8", "default", "hd", "sd", "play_url", "video_url", "url", "mp4")
                .ifBlank { obj.cleanJsonStr("video_url", "play_url", "hls", "m3u8", "url", "src", "mp4") }
        )
        var hevcStream = resolveMediaUrl(
            streams.cleanJsonStr("hevc", "hls_hevc", "h265", "video_url_hevc")
                .ifBlank { obj.cleanJsonStr("video_url_hevc", "hevc_url", "hevc", "h265") }
        )

        // Support array-shaped streams/sources/urls payloads
        if (mainStream.isBlank() || hevcStream.isBlank()) {
            val arr = (obj["streams"] as? JsonArray)
                ?: (obj["sources"] as? JsonArray)
                ?: (obj["urls"] as? JsonArray)
            if (arr != null) {
                for (entry in arr) {
                    when (entry) {
                        is JsonPrimitive -> {
                            if (entry is JsonNull) continue
                            val resolved = resolveMediaUrl(entry.content)
                            if (mainStream.isBlank() && resolved.startsWith("http")) mainStream = resolved
                        }
                        is JsonObject -> {
                            val resolved = resolveMediaUrl(entry.cleanJsonStr("url", "src", "play_url", "hls", "video_url"))
                            if (!resolved.startsWith("http")) continue
                            val codec = entry.cleanJsonStr("codec", "format", "name", "type").lowercase()
                            if ((codec.contains("hevc") || codec.contains("265")) && hevcStream.isBlank()) {
                                hevcStream = resolved
                            } else if (mainStream.isBlank()) {
                                mainStream = resolved
                            }
                        }
                        else -> Unit
                    }
                }
            }
        }

        val chosen = if (preferHevc && hevcStream.startsWith("http")) {
            hevcStream
        } else {
            mainStream.ifBlank { hevcStream }
        }
        if (!chosen.startsWith("http")) return null

        val headers = mutableMapOf<String, String>()
        val cdn = (obj["cdn"] as? JsonObject) ?: (rootObj["cdn"] as? JsonObject)
        if (cdn != null) {
            val authKey = cdn.cleanJsonStr("authKey", "auth_key")
            val authValue = cdn.cleanJsonStr("authValue", "auth_value", "token")
            if (authKey.isNotBlank() && authValue.isNotBlank()) {
                headers[authKey] = authValue
            }
        }
        for (headerObj in listOfNotNull(
            cdn?.get("headers") as? JsonObject,
            obj["headers"] as? JsonObject,
            rootObj["headers"] as? JsonObject
        )) {
            for (k in headerObj.keys) {
                val v = headerObj.cleanJsonStr(k)
                if (v.isNotBlank()) headers[k] = v
            }
        }
        val fallbackStream = when {
            chosen == hevcStream && mainStream.startsWith("http") && mainStream != hevcStream -> mainStream
            chosen == mainStream && hevcStream.startsWith("http") && hevcStream != mainStream -> hevcStream
            else -> ""
        }
        val title = DramaTranslator.formatDramaTitle(obj.cleanJsonStr("title", "name").ifBlank { "Episode $epNum" })
        return PlayInfo(
            id = id,
            epNum = obj.cleanJsonInt("ep_num", default = epNum).coerceAtLeast(1),
            duration = obj.cleanJsonInt("duration", "declaredDuration", default = 0).coerceAtLeast(0),
            title = title,
            videoUrl = chosen,
            videoUrlHevc = hevcStream,
            fallbackVideoUrl = fallbackStream,
            subtitles = parseSubtitlesJson(obj),
            headers = headers
        )
    }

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
                    out.add(
                        RankItem(
                            rank = rawItem.optInt("rank", i + 1),
                            videoId = vid,
                            title = DramaTranslator.formatDramaTitle(rawTitle).ifBlank { rawTitle },
                            cover = extractCoverUrl(item).ifBlank { extractCoverUrl(rawItem) },
                            tags = parseTags(item).ifEmpty { parseTags(rawItem) },
                            score = score,
                            cateName = cateName,
                            episodeCount = item.optInt("episode_count", rawItem.optInt("episode_count", 1)).coerceAtLeast(1),
                            isFinished = item.optBoolean("is_finished", item.optInt("is_finished", 1) == 1),
                            metricLabel = metricLabel,
                            metricValue = rawItem.optInt("metric_value", hotVal),
                            playCount = rawItem.optInt("play_count", item.optInt("play_count", hotVal)),
                            likeCount = item.optInt("like_count", rawItem.optInt("like_count", 0)),
                            commentCount = item.optInt("comment_count", rawItem.optInt("comment_count", 0)),
                            collectCount = item.optInt("collect_count", rawItem.optInt("collect_count", 0))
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

    suspend fun fetchTopicVideos(slug: String): List<VideoCard> = withContext(Dispatchers.IO) {
        val enc = URLEncoder.encode(slug, "UTF-8")
        val direct = parseVideoCards(requestUpstream("GET", "/api/topics/$enc"))
        if (direct.isNotEmpty()) return@withContext direct
        val byQuery = parseVideoCards(requestUpstream("GET", "/api/topics?slug=$enc"))
        if (byQuery.isNotEmpty()) return@withContext byQuery
        parseVideoCards(requestUpstream("GET", "/api/videos?topic=$enc"))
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
                                slug = t.cleanStr("slug").ifBlank { name },
                                hotScore = t.optInt("hot_score", t.optInt("hot", t.optInt("count", 0))),
                                isHot = t.optBoolean("is_hot", t.optInt("is_hot", 0) == 1)
                            )
                        )
                    }
                    val uniqueTags = list.distinctBy { it.slug.lowercase() }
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
                                slug = item.cleanStr("slug").ifBlank { name },
                                hotScore = item.optInt("hot_score", item.optInt("hot", item.optInt("count", 0))),
                                isHot = item.optBoolean("is_hot", item.optInt("is_hot", 0) == 1)
                            )
                        )
                    }
                }
            }
            if (groups.isEmpty() && flatTags.isNotEmpty()) {
                groups.add(TagGroup(id = 1, name = "All Genres", tags = flatTags.distinctBy { it.slug.lowercase() }))
            }
            val uniqueGroups = groups.distinctBy { it.id }
            if (uniqueGroups.isNotEmpty()) {
                putMemoryCache(cacheKey, 5 * 60 * 1000L, uniqueGroups)
            }
            uniqueGroups
        }
    }

    suspend fun fetchTagVideos(tagSlug: String, page: Int = 1): List<VideoCard> = withContext(Dispatchers.IO) {
        val enc = URLEncoder.encode(tagSlug, "UTF-8")
        val remote = requestUpstream("GET", "/api/videos?tag=$enc&page=$page&size=24")
            ?: requestUpstream("GET", "/api/tags/$enc?page=$page&size=24")
        parseVideoCards(remote)
    }

    private fun parsePostItemJson(item: JSONObject): PostItem? {
        val id = item.optInt("id", 0)
        val rawTitle = item.cleanStr("title", "name")
        val title = DramaTranslator.formatDramaTitle(rawTitle).ifBlank { rawTitle }
        if (id <= 0 || title.isBlank()) return null
        val nestedVideo = item.optJSONObject("video") ?: item.optJSONObject("media")
        val nestedArrayVideo = item.optJSONArray("videos")?.optJSONObject(0)
            ?: item.optJSONArray("attachments")?.optJSONObject(0)
            ?: item.optJSONArray("media_list")?.optJSONObject(0)
        val rawVideoUrl = item.cleanStr(
            "video_url", "play_url", "hls_url", "m3u8_url", "m3u8", "mp4_url", "stream_url", "media_url", "video_src", "video_url_hevc"
        )
            .ifBlank { nestedVideo?.cleanStr("video_url", "play_url", "hls_url", "m3u8_url", "m3u8", "mp4_url", "stream_url", "src", "url").orEmpty() }
            .ifBlank { nestedArrayVideo?.cleanStr("video_url", "play_url", "hls_url", "m3u8_url", "m3u8", "mp4_url", "stream_url", "src", "url").orEmpty() }
        val resolvedVideoId = item.optInt(
            "video_id",
            item.optInt("drama_id", item.optInt("vid", nestedVideo?.optInt("id", nestedArrayVideo?.optInt("id", 0) ?: 0) ?: 0))
        )
        return PostItem(
            id = id,
            title = title,
            desc = DramaTranslator.formatDramaDesc(item.cleanStr("desc", "summary")),
            content = DramaTranslator.formatDramaDesc(item.cleanStr("content", "desc", "summary")),
            cover = extractCoverUrl(item).ifBlank { nestedVideo?.let { extractCoverUrl(it) }.orEmpty() },
            tags = parseTags(item),
            hot = item.optInt("hot", item.optInt("views", 0)),
            videoUrl = resolveMediaUrl(rawVideoUrl),
            videoId = resolvedVideoId,
            author = parseAuthor(item),
            likeCount = item.optInt("like_count", item.optInt("likes", 0)),
            commentCount = item.optInt("comment_count", item.optInt("comments", 0)),
            collectCount = item.optInt("collect_count", 0),
            createdAt = DramaTranslator.formatRelativeTime(item.cleanStr("created_at"))
        )
    }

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
            val parsed = parsePostItemJson(obj) ?: return@coalesceInFlight null
            putMemoryCache(cacheKey, 5 * 60 * 1000L, parsed)
            parsed
        }
    }

    suspend fun fetchHotSearches(): List<HotSearchVideo> = withContext(Dispatchers.IO) {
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
                out.add(
                    HotSearchVideo(
                        videoId = vid,
                        title = title,
                        plays = if (plays > 0) formatCount(plays) else ""
                    )
                )
            }
        }
        if (out.isEmpty()) {
            val remote = requestUpstream("GET", "/api/search/hot")
            val arr = extractArray(remote) ?: return@withContext emptyList()
            for (i in 0 until arr.length()) {
                val item = arr.optJSONObject(i) ?: continue
                val vid = item.optInt(
                    "video_id",
                    item.optInt("drama_id", item.optJSONObject("video")?.optInt("id", 0) ?: 0)
                )
                val rawTitle = item.cleanStr("title", "keyword", "word", "name")
                val title = DramaTranslator.formatDramaTag(rawTitle).ifBlank {
                    DramaTranslator.formatDramaTitle(rawTitle).ifBlank { rawTitle }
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
        out.distinctBy { if (it.videoId > 0) "id:${it.videoId}" else "t:${it.title.lowercase()}" }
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
                val key = pair.substring(0, eq).trim().lowercase()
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
    ): Pair<File, Long> = withContext(Dispatchers.IO) {
        if (!targetDir.exists()) targetDir.mkdirs()
        val usable = AuraRepository.queryAllocatableFreeBytes(appContext, targetDir)
        if (usable in 1L until (25L * 1024L * 1024L)) {
            error("Low phone storage (<25 MB free) — free up space to continue downloading")
        }
        val client = downloadHttpClient()
        val isLowRamDevice = DeviceMemoryProfile.current().isLowRamDevice
        val readBufSize = resolveDownloadReadBufferBytes(isLowRamDevice, wifiTurboMode)
        val writeBufSize = resolveDownloadWriteBufferBytes(isLowRamDevice, wifiTurboMode)

        suspend fun <T> executeCancellable(req: Request, block: suspend (okhttp3.Response) -> T): T {
            currentCoroutineContext().ensureActive()
            val call = client.newCall(req)
            val response = suspendCancellableCoroutine<okhttp3.Response> { cont ->
                cont.invokeOnCancellation {
                    call.cancel()
                }
                call.enqueue(object : okhttp3.Callback {
                    override fun onFailure(call: okhttp3.Call, e: java.io.IOException) {
                        if (cont.isActive) {
                            cont.resumeWith(Result.failure(e))
                        }
                    }

                    override fun onResponse(call: okhttp3.Call, response: okhttp3.Response) {
                        if (cont.isActive) {
                            cont.resume(response) { _, value, _ ->
                                runCatching { value.close() }
                            }
                        } else {
                            runCatching { response.close() }
                        }
                    }
                })
            }
            val finished = AtomicBoolean(false)
            val callerJob = currentCoroutineContext()[Job]
            val bodyCancelWatcher = callerJob?.let { parentJob ->
                CoroutineScope(parentJob).launch(
                    context = Dispatchers.Unconfined,
                    start = CoroutineStart.UNDISPATCHED
                ) {
                    try {
                        awaitCancellation()
                    } finally {
                        if (!finished.get()) {
                            call.cancel()
                        }
                    }
                }
            }
            return try {
                response.use { resp ->
                    block(resp)
                }
            } catch (e: Exception) {
                if (e is kotlinx.coroutines.CancellationException || e is DownloadSlotYieldedException) {
                    call.cancel()
                    throw e
                }
                currentCoroutineContext().ensureActive()
                throw e
            } finally {
                finished.set(true)
                bodyCancelWatcher?.cancel()
            }
        }

        fun buildMediaReq(
            url: String,
            rangeStart: Long = 0L,
            rangeEnd: Long? = null,
            includeOriginHeaders: Boolean = true
        ): Request {
            val rb = Request.Builder()
                .url(url)
                .header("User-Agent", USER_AGENT)
                .header("Accept", "*/*")
            if (includeOriginHeaders) {
                rb.header("Referer", "$currentBase/")
                rb.header("Origin", currentBase)
            }
            if (rangeEnd != null && rangeEnd >= rangeStart.coerceAtLeast(0L)) {
                rb.header("Range", "bytes=${rangeStart.coerceAtLeast(0L)}-$rangeEnd")
            } else if (rangeStart > 0L) {
                rb.header("Range", "bytes=$rangeStart-")
            }
            headers.forEach { (k, v) ->
                if (includeOriginHeaders || (!k.equals("Origin", ignoreCase = true) && !k.equals("Referer", ignoreCase = true))) {
                    rb.header(k, v)
                }
            }
            return rb.build()
        }

        fun normalizeSourceSig(rawUrl: String): String {
            return runCatching {
                val uri = URI(rawUrl.trim())
                val ephemeralParams = setOf(
                    "sign", "sig", "token", "auth", "auth_key", "expires", "expire", "exp",
                    "t", "timestamp", "nonce", "hdnts", "policy", "signature", "sign_time",
                    "key-pair-id", "x-amz-signature", "x-amz-credential", "cdn_sign",
                    "x-amz-date", "x-amz-expires", "oss-signature", "accesskeyid",
                    "st", "e", "wssecret", "wstime", "txsecret", "txtime"
                )
                val stableQuery = uri.rawQuery
                    ?.split("&")
                    ?.filter { pair ->
                        val key = pair.substringBefore('=').lowercase()
                        key.isNotEmpty() && !ephemeralParams.contains(key)
                    }
                    ?.sorted()
                    ?.joinToString("&")
                    .orEmpty()
                // Normalize volatile path-embedded hex signatures (>=16 hex chars) or 10-digit unix timestamps
                // so refreshing an expired signed CDN URL preserves downloaded segments while keeping quality paths distinct.
                val normalizedPath = uri.rawPath.orEmpty()
                    .split("/")
                    .joinToString("/") { seg ->
                        val isHexToken = seg.length >= 16 && seg.all { it in '0'..'9' || it in 'a'..'f' || it in 'A'..'F' }
                        val isUnixTs = seg.length == 10 && seg.all { it.isDigit() } && (seg.startsWith("1") || seg.startsWith("2"))
                        if (isHexToken || isUnixTs) "<sig>" else seg
                    }
                val basePart = buildString {
                    append(uri.scheme?.lowercase().orEmpty())
                    append("://")
                    append(uri.host?.lowercase().orEmpty())
                    if (uri.port != -1) append(":${uri.port}")
                    append(normalizedPath)
                    if (stableQuery.isNotEmpty()) append("?$stableQuery")
                }
                basePart
            }.getOrElse { rawUrl.substringBefore('?') }
        }

        fun clearHlsArtifacts(dir: File) {
            dir.listFiles()?.forEach { f ->
                val name = f.name
                if (name == "index.m3u8" || name == "index.m3u8.tmp" || name == ".hls_source_sig" ||
                    name.startsWith("seg_") || name.startsWith("key_") || name.startsWith("init_") ||
                    name.startsWith("media_") || name.endsWith(".part")
                ) {
                    f.delete()
                }
            }
        }

        fun clearMp4Artifacts(dir: File) {
            listOf("episode.mp4", "episode.mp4.tmp", ".mp4_source_sig", ".mp4_parts_meta").forEach { name ->
                File(dir, name).delete()
            }
            dir.listFiles()?.forEach { f ->
                if (f.name.endsWith(".part") || f.name.startsWith("mp4part_")) f.delete()
            }
        }

        suspend fun waitIfPaused() {
            if (shouldYieldSlot()) {
                throw DownloadSlotYieldedException()
            }
            var lastWaitingReason: String? = null
            while (isPaused() || !canUseNetwork()) {
                currentCoroutineContext().ensureActive()
                if (shouldYieldSlot()) {
                    throw DownloadSlotYieldedException()
                }
                val desiredReason = if (!isPaused() && !canUseNetwork()) {
                    networkWaitReason() ?: "Waiting for network"
                } else {
                    null
                }
                if (desiredReason != lastWaitingReason) {
                    lastWaitingReason = desiredReason
                    onWaitingChanged(desiredReason)
                }
                if (waitSignal != null) {
                    withTimeoutOrNull(450L) {
                        waitSignal.firstOrNull()
                    }
                } else {
                    delay(300L)
                }
            }
            if (lastWaitingReason != null) {
                onWaitingChanged(null)
            }
            currentCoroutineContext().ensureActive()
        }

        suspend fun waitIfPausedFast(checkNetworkNow: Boolean) {
            if (shouldYieldSlot()) {
                throw DownloadSlotYieldedException()
            }
            if (isPaused() || (checkNetworkNow && !canUseNetwork())) {
                waitIfPaused()
            } else {
                currentCoroutineContext().ensureActive()
            }
        }

        fun isNonRetryableHttpCode(code: Int): Boolean {
            return code in 400..499 && code != 408 && code != 429 && code != 416
        }

        fun isPermanentHttpErrorMessage(msg: String, stillHasOriginFallback: Boolean): Boolean {
            if (!msg.startsWith("HTTP 4")) return false
            val code = msg.removePrefix("HTTP ").takeWhile { it.isDigit() }.toIntOrNull() ?: return false
            if (!isNonRetryableHttpCode(code)) return false
            if ((code == 400 || code == 403) && stillHasOriginFallback) return false
            return true
        }

        suspend fun backoffOrAwaitNetwork(attempt: Int, rateLimited: Boolean = false, retryAfterMs: Long = 0L) {
            if (isPaused() || !canUseNetwork()) {
                waitIfPaused()
            } else {
                val baseDelay = if (rateLimited) {
                    1200L * (1L shl attempt.coerceAtMost(3))
                } else {
                    500L * (attempt + 1)
                }
                val targetDelay = maxOf(baseDelay, retryAfterMs).coerceAtMost(8_000L)
                delay(targetDelay)
            }
        }

        fun isRejectedTextErrorContentType(rawContentType: String?): Boolean {
            val ct = rawContentType.orEmpty().lowercase()
            return ct.contains("text/html") ||
                ct.contains("application/xhtml") ||
                ct.contains("application/json") ||
                ct.contains("text/xml") ||
                ct.contains("application/xml")
        }

        fun isRejectedErrorBytesPrefix(buf: ByteArray, len: Int): Boolean {
            return AuraRepository.isLikelyTextErrorBytes(buf, len)
        }

        suspend fun fetchBytesWithRetry(url: String, label: String): Pair<ByteArray, String> {
            var lastErr: Exception? = null
            var includeOriginHeaders = true
            repeat(3) { attempt ->
                waitIfPaused()
                try {
                    var fetchedPair: Pair<ByteArray, String>? = null
                    executeCancellable(buildMediaReq(url, includeOriginHeaders = includeOriginHeaders)) { resp ->
                        if (resp.isSuccessful) {
                            val ct = resp.header("Content-Type")
                            if (isRejectedTextErrorContentType(ct)) {
                                throw IllegalStateException("Unexpected ${ct.orEmpty()} response while downloading $label")
                            }
                            val bytes = resp.body?.bytes()
                            if (bytes != null && bytes.isNotEmpty()) {
                                if (isRejectedErrorBytesPrefix(bytes, bytes.size)) {
                                    throw IllegalStateException("Upstream returned error payload while downloading $label")
                                }
                                fetchedPair = bytes to resp.request.url.toString()
                            } else {
                                lastErr = IllegalStateException("Empty body while downloading $label")
                            }
                        } else {
                            if ((resp.code == 403 || resp.code == 400) && includeOriginHeaders) {
                                includeOriginHeaders = false
                            } else if (isNonRetryableHttpCode(resp.code)) {
                                throw IllegalStateException("HTTP ${resp.code} while downloading $label")
                            }
                            lastErr = IllegalStateException("HTTP ${resp.code} while downloading $label")
                        }
                    }
                    fetchedPair?.let { return it }
                } catch (e: Exception) {
                    if (e is kotlinx.coroutines.CancellationException || e is DownloadSlotYieldedException) throw e
                    lastErr = e
                    val msg = e.message.orEmpty()
                    if (msg.startsWith("Unexpected ") || msg.startsWith("Upstream returned") ||
                        isPermanentHttpErrorMessage(msg, includeOriginHeaders)
                    ) {
                        throw e
                    }
                }
                if (attempt < 2) backoffOrAwaitNetwork(attempt)
            }
            throw lastErr ?: IllegalStateException("Failed downloading $label")
        }

        suspend fun streamToFileWithRetry(
            url: String,
            destFile: File,
            label: String,
            byteRange: Pair<Long, Long>? = null,
            checkErrorPrefix: Boolean = true
        ): Pair<Long, Boolean> {
            val expectedRangeLen = byteRange?.let { (it.second - it.first + 1L).coerceAtLeast(1L) }
            if (destFile.exists() && destFile.isFile && destFile.length() > 0L) {
                val rangeMatches = expectedRangeLen == null || destFile.length() == expectedRangeLen
                if (rangeMatches) {
                    return destFile.length() to false
                }
                destFile.delete()
            }
            val partFile = File(destFile.parentFile ?: targetDir, "${destFile.name}.part")
            var lastErr: Exception? = null
            var includeOriginHeaders = true
            val ioBuf = ByteArray(readBufSize)
            val maxAttempts = 5
            repeat(maxAttempts) { attempt ->
                waitIfPaused()
                var rateLimitedAttempt = false
                var retryAfterMs = 0L
                try {
                    val req = if (byteRange != null) {
                        buildMediaReq(
                            url,
                            rangeStart = byteRange.first,
                            rangeEnd = byteRange.second,
                            includeOriginHeaders = includeOriginHeaders
                        )
                    } else {
                        buildMediaReq(url, includeOriginHeaders = includeOriginHeaders)
                    }
                    val streamedResult = executeCancellable(req) { resp ->
                        if (resp.isSuccessful || (byteRange != null && resp.code == 206)) {
                            val ct = resp.header("Content-Type")
                            if (isRejectedTextErrorContentType(ct)) {
                                lastErr = IllegalStateException("Unexpected ${ct.orEmpty()} response while downloading $label")
                                return@executeCancellable null
                            }
                            val body = resp.body
                            if (body != null) {
                                val contentLen = body.contentLength()
                                val expectedBytes = when {
                                    expectedRangeLen != null -> expectedRangeLen
                                    contentLen > 0L -> contentLen
                                    else -> -1L
                                }
                                var written = 0L
                                var checkedPrefix = !checkErrorPrefix
                                val maxRangeBytes = if (byteRange != null && resp.code == 200) {
                                    // Server ignored Range header and sent the full object: slice [first..second] manually
                                    val skipCount = byteRange.first.coerceAtLeast(0L)
                                    val keepCount = (byteRange.second - skipCount + 1L).coerceAtLeast(1L)
                                    skipCount to keepCount
                                } else {
                                    null
                                }
                                var bytesSinceNetCheck = 0L
                                BufferedOutputStream(FileOutputStream(partFile), writeBufSize).use { bos ->
                                    body.byteStream().use { ins ->
                                        if (maxRangeBytes != null) {
                                            var toSkip = maxRangeBytes.first
                                            while (toSkip > 0L) {
                                                val checkNet = bytesSinceNetCheck >= 256L * 1024L
                                                if (checkNet) bytesSinceNetCheck = 0L
                                                waitIfPausedFast(checkNet)
                                                val skipped = ins.read(ioBuf, 0, minOf(ioBuf.size.toLong(), toSkip).toInt())
                                                if (skipped == -1) break
                                                toSkip -= skipped
                                                bytesSinceNetCheck += skipped
                                            }
                                            var remaining = maxRangeBytes.second
                                            while (remaining > 0L) {
                                                val checkNet = bytesSinceNetCheck >= 256L * 1024L
                                                if (checkNet) bytesSinceNetCheck = 0L
                                                waitIfPausedFast(checkNet)
                                                val r = ins.read(ioBuf, 0, minOf(ioBuf.size.toLong(), remaining).toInt())
                                                if (r == -1) break
                                                if (!checkedPrefix) {
                                                    checkedPrefix = true
                                                    if (isRejectedErrorBytesPrefix(ioBuf, r)) {
                                                        throw IllegalStateException("Upstream returned error payload while downloading $label")
                                                    }
                                                }
                                                bos.write(ioBuf, 0, r)
                                                written += r
                                                remaining -= r
                                                bytesSinceNetCheck += r
                                            }
                                        } else {
                                            while (true) {
                                                val checkNet = bytesSinceNetCheck >= 256L * 1024L
                                                if (checkNet) bytesSinceNetCheck = 0L
                                                waitIfPausedFast(checkNet)
                                                val r = ins.read(ioBuf)
                                                if (r == -1) break
                                                if (!checkedPrefix) {
                                                    checkedPrefix = true
                                                    if (isRejectedErrorBytesPrefix(ioBuf, r)) {
                                                        throw IllegalStateException("Upstream returned error payload while downloading $label")
                                                    }
                                                }
                                                bos.write(ioBuf, 0, r)
                                                written += r
                                                bytesSinceNetCheck += r
                                            }
                                        }
                                    }
                                    bos.flush()
                                }
                                if (expectedBytes > 0L && written < expectedBytes) {
                                    partFile.delete()
                                    throw java.io.IOException("Truncated $label ($written / $expectedBytes bytes)")
                                }
                                if (written > 0L) {
                                    if (!partFile.renameTo(destFile)) {
                                        if (destFile.exists()) destFile.delete()
                                        if (!partFile.renameTo(destFile)) {
                                            partFile.copyTo(destFile, overwrite = true)
                                            partFile.delete()
                                        }
                                    }
                                    return@executeCancellable written to true
                                }
                                partFile.delete()
                                lastErr = IllegalStateException("Empty body while downloading $label")
                                null
                            } else {
                                lastErr = IllegalStateException("Empty body while downloading $label")
                                null
                            }
                        } else {
                            if (resp.code == 429 || resp.code == 503) {
                                rateLimitedAttempt = true
                                retryAfterMs = (resp.header("Retry-After")?.trim()?.toLongOrNull() ?: 0L) * 1000L
                            }
                            if ((resp.code == 403 || resp.code == 400) && includeOriginHeaders) {
                                includeOriginHeaders = false
                            } else if (isNonRetryableHttpCode(resp.code)) {
                                throw IllegalStateException("HTTP ${resp.code} while downloading $label")
                            }
                            lastErr = IllegalStateException("HTTP ${resp.code} while downloading $label")
                            null
                        }
                    }
                    if (streamedResult != null) return streamedResult
                } catch (e: Exception) {
                    partFile.delete()
                    if (e is kotlinx.coroutines.CancellationException || e is DownloadSlotYieldedException) throw e
                    lastErr = e
                    val msg = e.message.orEmpty()
                    if (msg.startsWith("Unexpected ") || msg.startsWith("Upstream returned") ||
                        isPermanentHttpErrorMessage(msg, includeOriginHeaders)
                    ) {
                        throw e
                    }
                }
                if (attempt < maxAttempts - 1) {
                    backoffOrAwaitNetwork(attempt, rateLimited = rateLimitedAttempt, retryAfterMs = retryAfterMs)
                }
            }
            throw lastErr ?: IllegalStateException("Failed downloading $label")
        }

        fun resolveRelative(baseUrl: String, ref: String): String {
            val clean = ref.trim()
            if (clean.startsWith("http://") || clean.startsWith("https://")) return clean
            if (clean.startsWith("//")) return "https:$clean"
            return runCatching { URI(baseUrl).resolve(clean).toString() }.getOrDefault(clean)
        }

        fun orderedVariants(masterUrl: String, masterText: String): List<String> {
            val lines = masterText.lines().map { it.trim() }
            val variants = mutableListOf<Pair<Long, String>>()
            var pendingBandwidth = 0L
            for (line in lines) {
                if (line.startsWith("#EXT-X-STREAM-INF", ignoreCase = true)) {
                    val bwMatch = Regex("""(?<![A-Z-])BANDWIDTH=(\d+)""", RegexOption.IGNORE_CASE).find(line)
                    pendingBandwidth = bwMatch?.groupValues?.get(1)?.toLongOrNull() ?: 0L
                } else if (line.isNotEmpty() && !line.startsWith("#")) {
                    val resolved = resolveRelative(masterUrl, line)
                    variants.add(pendingBandwidth to resolved)
                    pendingBandwidth = 0L
                }
            }
            return variants.sortedByDescending { it.first }.map { it.second }.distinct()
        }

        waitIfPaused()
        val started = monotonicMs()
        val lastProgressEmitMs = AtomicLong(started - 1000L)
        // Rolling EWMA speed tracker so live speed and ETA reflect current throughput accurately
        class SpeedSampler {
            private var lastSampleMs = started
            private var lastSampleBytes = 0L
            private var smoothedBps = 0.0

            @Synchronized
            fun sample(totalSessionBytes: Long, nowMs: Long): Long {
                val safeBytes = totalSessionBytes.coerceAtLeast(0L)
                val dtMs = (nowMs - lastSampleMs).coerceAtLeast(1L)
                val dBytes = (safeBytes - lastSampleBytes).coerceAtLeast(0L)
                if (dtMs >= 250L && dBytes > 0L) {
                    val instantBps = (dBytes * 1000.0) / dtMs.toDouble()
                    smoothedBps = if (smoothedBps <= 0.0) instantBps else (smoothedBps * 0.55 + instantBps * 0.45)
                    lastSampleMs = nowMs
                    lastSampleBytes = safeBytes
                } else if (smoothedBps <= 0.0 && safeBytes > 0L) {
                    val elapsedSec = ((nowMs - started).coerceAtLeast(200L)) / 1000.0
                    smoothedBps = safeBytes / elapsedSec
                }
                return smoothedBps.toLong().coerceAtLeast(0L)
            }
        }
        val speedSampler = SpeedSampler()
        var isHls = streamUrl.contains(".m3u8", ignoreCase = true)
        var initialPlaylistText: String? = null
        var initialPlaylistFinalUrl: String? = null

        if (!isHls) {
            val tempFile = File(targetDir, "episode.mp4.tmp")
            val finalFile = File(targetDir, "episode.mp4")
            val mp4SigFile = File(targetDir, ".mp4_source_sig")
            val currentMp4Sig = normalizeSourceSig(streamUrl)

            val savedMp4Sig = if (mp4SigFile.exists()) runCatching { mp4SigFile.readText() }.getOrDefault("") else ""
            if (finalFile.exists() && finalFile.length() >= 1024L) {
                val sigMatches = !mp4SigFile.exists() || savedMp4Sig == currentMp4Sig
                if (sigMatches && AuraRepository.isOfflineMediaPlayable("file://${finalFile.absolutePath}")) {
                    val existingFinal = finalFile.length()
                    onProgress(existingFinal, existingFinal, 100, existingFinal)
                    return@withContext finalFile to existingFinal
                }
                finalFile.delete()
            }
            val partsMetaFile = File(targetDir, ".mp4_parts_meta")
            if (tempFile.exists() && mp4SigFile.exists() && savedMp4Sig != currentMp4Sig) {
                tempFile.delete()
            }
            if (partsMetaFile.exists()) {
                val metaSig = runCatching { partsMetaFile.readText().substringBefore('|') }.getOrDefault("")
                if (metaSig != currentMp4Sig) {
                    targetDir.listFiles()?.forEach { f ->
                        if (f.name.startsWith("mp4part_")) f.delete()
                    }
                    partsMetaFile.delete()
                }
            }
            clearHlsArtifacts(targetDir)
            runCatching { mp4SigFile.writeText(currentMp4Sig) }

            // Multi-connection HTTP Range parallel download whenever CDN supports 206 (both standard & Wi-Fi Turbo)
            val streamHost = runCatching { URI(streamUrl.trim()).host?.lowercase().orEmpty() }.getOrDefault("")
            if (!tempFile.exists() && (streamHost.isEmpty() || !parallelRangeDisabledHosts.contains(streamHost))) {
                val minParallelSize = 2L * 1024L * 1024L
                val existingPartsMeta = runCatching { partsMetaFile.readText() }.getOrNull()
                var parallelTotal = -1L
                var parallelNumParts = 0
                val probeOriginHeaders = AtomicBoolean(true)

                if (!existingPartsMeta.isNullOrBlank()) {
                    val segs = existingPartsMeta.split("|")
                    if (segs.size == 3 && segs[0] == currentMp4Sig) {
                        parallelTotal = segs[1].toLongOrNull() ?: -1L
                        parallelNumParts = segs[2].toIntOrNull() ?: 0
                    }
                }

                if (parallelTotal < minParallelSize || parallelNumParts !in 2..6) {
                    for (probeTry in 0..1) {
                        var retryWithoutOrigin = false
                        try {
                            executeCancellable(
                                buildMediaReq(
                                    streamUrl,
                                    rangeStart = 0L,
                                    rangeEnd = 15L,
                                    includeOriginHeaders = probeOriginHeaders.get()
                                )
                            ) { resp ->
                                if ((resp.code == 403 || resp.code == 400) && probeOriginHeaders.compareAndSet(true, false)) {
                                    retryWithoutOrigin = true
                                    return@executeCancellable
                                }
                                val ct = resp.header("Content-Type").orEmpty().lowercase()
                                if (resp.code == 206 &&
                                    !ct.contains("mpegurl") &&
                                    !ct.contains("m3u8") &&
                                    !isRejectedTextErrorContentType(ct)
                                ) {
                                    val probeBytes = resp.body?.bytes() ?: ByteArray(0)
                                    val probeHead = String(probeBytes, 0, minOf(probeBytes.size, 16), Charsets.UTF_8).trimStart()
                                    val looksLikeHlsOrError = probeHead.startsWith("#EXTM3U") ||
                                        isRejectedErrorBytesPrefix(probeBytes, probeBytes.size)
                                    val contentRange = resp.header("Content-Range").orEmpty()
                                    val totalFromHeader = contentRange.substringAfterLast('/', "").trim().toLongOrNull() ?: -1L
                                    if (!looksLikeHlsOrError && totalFromHeader >= minParallelSize) {
                                        parallelTotal = totalFromHeader
                                        parallelNumParts = resolveMp4ParallelParts(
                                            totalBytes = totalFromHeader,
                                            isLowRam = isLowRamDevice,
                                            turbo = wifiTurboMode
                                        )
                                        runCatching { partsMetaFile.writeText("$currentMp4Sig|$parallelTotal|$parallelNumParts") }
                                    }
                                }
                            }
                        } catch (ce: kotlinx.coroutines.CancellationException) {
                            throw ce
                        } catch (ye: DownloadSlotYieldedException) {
                            throw ye
                        } catch (_: Exception) {
                            // Fall through cleanly to single-stream loop if probe fails
                            break
                        }
                        if (!retryWithoutOrigin || parallelTotal >= minParallelSize) break
                    }
                }

                if (parallelTotal >= minParallelSize && parallelNumParts in 2..6) {
                    data class Mp4PartRange(val index: Int, val start: Long, val end: Long, val file: File)
                    val chunkSize = parallelTotal / parallelNumParts
                    val ranges = (0 until parallelNumParts).map { idx ->
                        val start = idx * chunkSize
                        val end = if (idx == parallelNumParts - 1) parallelTotal - 1L else ((idx + 1) * chunkSize - 1L)
                        Mp4PartRange(idx, start, end, File(targetDir, "mp4part_$idx.part"))
                    }
                    val totalDownloadedParts = AtomicLong(
                        ranges.sumOf { r ->
                            val expected = r.end - r.start + 1L
                            if (r.file.exists() && r.file.length() in 1L..expected) r.file.length() else 0L
                        }
                    )
                    val initialExistingPartBytes = totalDownloadedParts.get()
                    if (initialExistingPartBytes > 0L) {
                        val resumePct = ((initialExistingPartBytes * 100L) / parallelTotal).toInt().coerceIn(1, 99)
                        onProgress(initialExistingPartBytes, parallelTotal, resumePct, 0L)
                    }
                    val newlyDownloadedParts = AtomicLong(0L)
                    val partProgressEmitMs = AtomicLong(monotonicMs() - 1000L)
                    val rejectedByCdn = AtomicBoolean(false)

                    suspend fun downloadMp4Part(part: Mp4PartRange, maxPartAttempts: Int) {
                        val expectedPartLen = part.end - part.start + 1L
                        if (part.file.exists() && part.file.length() > expectedPartLen) {
                            part.file.delete()
                        }
                        var partDone = if (part.file.exists()) part.file.length() else 0L
                        if (partDone == expectedPartLen) return

                        val ioBuf = ByteArray(readBufSize)
                        var partSuccess = false
                        var lastPartErr: Exception? = null
                        var partUseOrigin = probeOriginHeaders.get()
                        for (attempt in 0 until maxPartAttempts) {
                            waitIfPaused()
                            if (part.file.exists() && part.file.length() > expectedPartLen) {
                                val overBytes = part.file.length()
                                part.file.delete()
                                totalDownloadedParts.updateAndGet { (it - overBytes).coerceAtLeast(0L) }
                            }
                            partDone = if (part.file.exists()) part.file.length() else 0L
                            if (partDone == expectedPartLen) {
                                partSuccess = true
                                break
                            }
                            val rangeFrom = part.start + partDone
                            var rateLimited = false
                            var retryWithoutOrigin = false
                            try {
                                executeCancellable(
                                    buildMediaReq(
                                        streamUrl,
                                        rangeStart = rangeFrom,
                                        rangeEnd = part.end,
                                        includeOriginHeaders = partUseOrigin
                                    )
                                ) { resp ->
                                    if ((resp.code == 403 || resp.code == 400) && partUseOrigin) {
                                        partUseOrigin = false
                                        probeOriginHeaders.set(false)
                                        retryWithoutOrigin = true
                                        lastPartErr = IllegalStateException("HTTP ${resp.code} on part ${part.index}")
                                        return@executeCancellable
                                    }
                                    if (resp.code == 429 || resp.code == 503) {
                                        rateLimited = true
                                        rejectedByCdn.set(true)
                                        throw IllegalStateException("CDN rate-limited parallel range (HTTP ${resp.code})")
                                    }
                                    if (resp.code != 206) {
                                        rejectedByCdn.set(true)
                                        throw IllegalStateException("CDN rejected parallel range (HTTP ${resp.code})")
                                    }
                                    val partContentRange = resp.header("Content-Range")
                                    if (!AppUpdater.isMatchingPartialContentRange(partContentRange, rangeFrom)) {
                                        rejectedByCdn.set(true)
                                        throw IllegalStateException("CDN returned mismatched Content-Range for part ${part.index}")
                                    }
                                    val body = resp.body ?: throw IllegalStateException("Empty body on part ${part.index}")
                                    val isAppend = partDone > 0L
                                    var bytesSinceNetCheck = 0L
                                    BufferedOutputStream(FileOutputStream(part.file, isAppend), writeBufSize).use { bos ->
                                        body.byteStream().use { ins ->
                                            while (partDone < expectedPartLen) {
                                                val checkNet = bytesSinceNetCheck >= 256L * 1024L
                                                if (checkNet) bytesSinceNetCheck = 0L
                                                waitIfPausedFast(checkNet)
                                                val maxToRead = minOf(ioBuf.size.toLong(), expectedPartLen - partDone).toInt()
                                                val r = ins.read(ioBuf, 0, maxToRead)
                                                if (r == -1) break
                                                bos.write(ioBuf, 0, r)
                                                partDone += r
                                                bytesSinceNetCheck += r
                                                val agg = totalDownloadedParts.addAndGet(r.toLong())
                                                val fresh = newlyDownloadedParts.addAndGet(r.toLong())
                                                val now = monotonicMs()
                                                val prevEmit = partProgressEmitMs.get()
                                                if (now - prevEmit >= 200L && partProgressEmitMs.compareAndSet(prevEmit, now)) {
                                                    val speed = speedSampler.sample(fresh, now)
                                                    val pct = ((agg * 100L) / parallelTotal).toInt().coerceIn(1, 99)
                                                    onProgress(agg, parallelTotal, pct, speed)
                                                }
                                            }
                                        }
                                        bos.flush()
                                    }
                                    if (partDone == expectedPartLen) {
                                        partSuccess = true
                                    } else {
                                        throw java.io.IOException("Truncated part ${part.index} ($partDone / $expectedPartLen)")
                                    }
                                }
                                if (partSuccess) break
                                if (retryWithoutOrigin) continue
                            } catch (e: Exception) {
                                if (e is kotlinx.coroutines.CancellationException || e is DownloadSlotYieldedException) throw e
                                lastPartErr = e
                                if (rejectedByCdn.get() && !rateLimited) break
                                if (attempt < maxPartAttempts - 1) backoffOrAwaitNetwork(attempt, rateLimited = rateLimited)
                            }
                        }
                        if (!partSuccess) {
                            throw lastPartErr ?: IllegalStateException("Part ${part.index} failed")
                        }
                    }

                    val failedParts = java.util.Collections.synchronizedList(mutableListOf<Mp4PartRange>())
                    val waveFailure = java.util.concurrent.atomic.AtomicReference<Exception?>(null)
                    val parallelSucceeded = try {
                        coroutineScope {
                            ranges.map { part ->
                                async(Dispatchers.IO) {
                                    try {
                                        downloadMp4Part(part, maxPartAttempts = 3)
                                    } catch (e: Exception) {
                                        if (e is kotlinx.coroutines.CancellationException || e is DownloadSlotYieldedException) throw e
                                        failedParts.add(part)
                                        waveFailure.compareAndSet(null, e)
                                    }
                                }
                            }.awaitAll()
                        }
                        // Calm sequential recovery pass for any part dropped under concurrent CDN load
                        if (failedParts.isNotEmpty() && !rejectedByCdn.get()) {
                            for (part in failedParts.sortedBy { it.index }) {
                                waitIfPaused()
                                delay(350L)
                                downloadMp4Part(part, maxPartAttempts = 4)
                            }
                        } else if (failedParts.isNotEmpty()) {
                            throw waveFailure.get() ?: IllegalStateException("Parallel range rejected by CDN")
                        }
                        true
                    } catch (e: Exception) {
                        if (e is kotlinx.coroutines.CancellationException || e is DownloadSlotYieldedException) throw e
                        val savedSoFar = totalDownloadedParts.get()
                        if (rejectedByCdn.get() || savedSoFar < 512L * 1024L) {
                            // CDN rejected parallel range or negligible bytes saved: remember host and fall back cleanly to single-stream MP4
                            if (streamHost.isNotEmpty()) {
                                if (parallelRangeDisabledHosts.size >= 64) {
                                    parallelRangeDisabledHosts.clear()
                                }
                                parallelRangeDisabledHosts.add(streamHost)
                            }
                            ranges.forEach { it.file.delete() }
                            partsMetaFile.delete()
                            false
                        } else {
                            // Keep valid partial chunks on disk so next retry resumes without losing progress
                            throw e
                        }
                    }

                    if (parallelSucceeded && ranges.all { it.file.exists() && it.file.length() == (it.end - it.start + 1L) }) {
                        // Validate chunk 0 doesn't contain HTML/JSON error before assembling
                        val headSample = ByteArray(48)
                        val headRead = runCatching { ranges[0].file.inputStream().use { it.read(headSample) } }.getOrDefault(0)
                        if (!isRejectedErrorBytesPrefix(headSample, headRead)) {
                            val mergeBuf = ByteArray(256 * 1024)
                            BufferedOutputStream(FileOutputStream(tempFile, false), 256 * 1024).use { out ->
                                for (part in ranges) {
                                    part.file.inputStream().use { ins ->
                                        while (true) {
                                            val r = ins.read(mergeBuf)
                                            if (r == -1) break
                                            out.write(mergeBuf, 0, r)
                                        }
                                    }
                                }
                                out.flush()
                            }
                            ranges.forEach { it.file.delete() }
                            partsMetaFile.delete()
                            if (tempFile.exists() && tempFile.length() == parallelTotal) {
                                if (!tempFile.renameTo(finalFile)) {
                                    if (finalFile.exists()) finalFile.delete()
                                    if (!tempFile.renameTo(finalFile)) {
                                        tempFile.copyTo(finalFile, overwrite = true)
                                        tempFile.delete()
                                    }
                                }
                                val elapsedSec = ((monotonicMs() - started).coerceAtLeast(200L)) / 1000.0
                                val finalSpeed = (newlyDownloadedParts.get() / elapsedSec).toLong()
                                onProgress(parallelTotal, parallelTotal, 100, finalSpeed)
                                return@withContext finalFile to parallelTotal
                            } else {
                                tempFile.delete()
                            }
                        } else {
                            if (streamHost.isNotEmpty()) parallelRangeDisabledHosts.add(streamHost)
                            ranges.forEach { it.file.delete() }
                            partsMetaFile.delete()
                            tempFile.delete()
                        }
                    } else if (parallelSucceeded) {
                        ranges.forEach { it.file.delete() }
                        partsMetaFile.delete()
                        tempFile.delete()
                    }
                }
            }

            var sniffedAsHls = false
            val initialExistingBytes = if (tempFile.exists() && tempFile.length() > 0L) tempFile.length() else 0L
            var sessionStartBaselineBytes = initialExistingBytes
            var existingTempBytes = initialExistingBytes
            var downloaded = existingTempBytes
            var includeOriginHeaders = true
            var lastMp4Err: Exception? = null
            var mp4Completed = false
            var rangeResetUsed = false
            val maxStalledMp4Attempts = 4
            val maxTotalMp4Hops = 14
            var stalledMp4Attempts = 0
            var totalMp4Hops = 0

            while (stalledMp4Attempts < maxStalledMp4Attempts && totalMp4Hops < maxTotalMp4Hops) {
                waitIfPaused()
                totalMp4Hops++
                existingTempBytes = if (tempFile.exists() && tempFile.length() > 0L) tempFile.length() else 0L
                val bytesBeforeAttempt = existingTempBytes
                downloaded = existingTempBytes
                try {
                    var shouldRetryImmediately = false
                    executeCancellable(
                        buildMediaReq(
                            streamUrl,
                            rangeStart = existingTempBytes,
                            includeOriginHeaders = includeOriginHeaders
                        )
                    ) { resp ->
                        if ((resp.code == 416 || resp.code == 400 || resp.code == 403) && existingTempBytes > 0L && !rangeResetUsed) {
                            rangeResetUsed = true
                            tempFile.delete()
                            existingTempBytes = 0L
                            sessionStartBaselineBytes = 0L
                            downloaded = 0L
                            shouldRetryImmediately = true
                            return@executeCancellable
                        }
                        if ((resp.code == 403 || resp.code == 400) && includeOriginHeaders) {
                            includeOriginHeaders = false
                            lastMp4Err = IllegalStateException("HTTP ${resp.code} while downloading stream")
                            shouldRetryImmediately = true
                            return@executeCancellable
                        }
                        if (!resp.isSuccessful && resp.code != 206) {
                            throw IllegalStateException("HTTP ${resp.code} while downloading stream")
                        }
                        val contentType = resp.header("Content-Type").orEmpty().lowercase()
                        val body = resp.body ?: throw IllegalStateException("Empty response body")
                        if (contentType.contains("mpegurl") || contentType.contains("m3u8")) {
                            sniffedAsHls = true
                            initialPlaylistFinalUrl = resp.request.url.toString()
                            initialPlaylistText = body.string()
                            mp4Completed = true
                        } else if (isRejectedTextErrorContentType(contentType)) {
                            throw IllegalStateException("Upstream returned error ($contentType) instead of video stream")
                        } else {
                            val singleContentRange = resp.header("Content-Range")
                            if (resp.code == 206 && existingTempBytes > 0L && !AppUpdater.isMatchingPartialContentRange(singleContentRange, existingTempBytes)) {
                                tempFile.delete()
                                existingTempBytes = 0L
                                sessionStartBaselineBytes = 0L
                                downloaded = 0L
                                if (!rangeResetUsed) {
                                    rangeResetUsed = true
                                    shouldRetryImmediately = true
                                    return@executeCancellable
                                }
                                throw IllegalStateException("CDN returned mismatched Content-Range while resuming stream")
                            }
                            val isAppend = (resp.code == 206 && existingTempBytes > 0L)
                            if (!isAppend && existingTempBytes > 0L) {
                                downloaded = 0L
                                sessionStartBaselineBytes = 0L
                            }
                            val remainingLen = body.contentLength()
                            val expectedTotal = when {
                                isAppend && remainingLen > 0L -> existingTempBytes + remainingLen
                                remainingLen > 0L -> remainingLen
                                else -> -1L
                            }
                            val total = expectedTotal.coerceAtLeast(1L)
                            if (expectedTotal > 0L && downloaded > 0L) {
                                val resumePct = ((downloaded * 100L) / total).toInt().coerceIn(1, 99)
                                onProgress(downloaded, maxOf(total, downloaded), resumePct, 0L)
                            }
                            val buf = ByteArray(readBufSize)
                            var checkedPrefix = isAppend
                            var emittedFirstChunk = false
                            var bytesSinceNetCheck = 0L
                            BufferedOutputStream(FileOutputStream(tempFile, isAppend), writeBufSize).use { fos ->
                                body.byteStream().use { ins ->
                                    while (true) {
                                        val checkNet = bytesSinceNetCheck >= 256L * 1024L
                                        if (checkNet) bytesSinceNetCheck = 0L
                                        waitIfPausedFast(checkNet)
                                        val read = ins.read(buf)
                                        if (read == -1) break
                                        if (!checkedPrefix) {
                                            checkedPrefix = true
                                            val prefix = String(buf, 0, minOf(read, 48), Charsets.UTF_8)
                                                .trimStart('\uFEFF', ' ', '\t', '\r', '\n')
                                            if (prefix.startsWith("#EXTM3U")) {
                                                sniffedAsHls = true
                                                initialPlaylistFinalUrl = resp.request.url.toString()
                                                val maxPlaylistBytes = 4 * 1024 * 1024
                                                val out = java.io.ByteArrayOutputStream(minOf(maxPlaylistBytes, maxOf(read, 16 * 1024)))
                                                out.write(buf, 0, read)
                                                var playlistBytesTotal = read
                                                while (playlistBytesTotal < maxPlaylistBytes) {
                                                    val n = ins.read(buf, 0, minOf(buf.size, maxPlaylistBytes - playlistBytesTotal))
                                                    if (n <= 0) break
                                                    out.write(buf, 0, n)
                                                    playlistBytesTotal += n
                                                }
                                                initialPlaylistText = String(out.toByteArray(), Charsets.UTF_8)
                                                break
                                            }
                                            if (isRejectedErrorBytesPrefix(buf, read)) {
                                                throw IllegalStateException("Upstream returned HTML/JSON error instead of playable video")
                                            }
                                        }
                                        fos.write(buf, 0, read)
                                        downloaded += read
                                        bytesSinceNetCheck += read
                                        val now = monotonicMs()
                                        val prevEmit = lastProgressEmitMs.get()
                                        if (!emittedFirstChunk || (now - prevEmit >= 250L && lastProgressEmitMs.compareAndSet(prevEmit, now))) {
                                            emittedFirstChunk = true
                                            lastProgressEmitMs.set(now)
                                            val sessionBytes = (downloaded - sessionStartBaselineBytes).coerceAtLeast(0L)
                                            val speed = speedSampler.sample(sessionBytes, now)
                                            val pct = if (expectedTotal > 0L) {
                                                ((downloaded * 100L) / total).toInt().coerceIn(1, 99)
                                            } else 5
                                            onProgress(downloaded, maxOf(total, downloaded), pct, speed)
                                        }
                                    }
                                }
                                fos.flush()
                            }
                            if (!sniffedAsHls && expectedTotal > 0L && downloaded < expectedTotal) {
                                throw java.io.IOException("Incomplete stream ($downloaded / $expectedTotal bytes)")
                            }
                            mp4Completed = true
                        }
                    }
                    if (mp4Completed) break
                    if (shouldRetryImmediately) continue
                } catch (e: Exception) {
                    if (e is kotlinx.coroutines.CancellationException || e is DownloadSlotYieldedException) throw e
                    lastMp4Err = e
                    val msg = e.message.orEmpty()
                    val isPermanentClientErr = msg.startsWith("Upstream returned") ||
                        isPermanentHttpErrorMessage(msg, includeOriginHeaders)
                    if (isPermanentClientErr) {
                        throw e
                    }
                    val madeProgress = downloaded > bytesBeforeAttempt + 64L * 1024L
                    if (madeProgress) {
                        stalledMp4Attempts = 0
                    } else {
                        stalledMp4Attempts++
                    }
                    if (stalledMp4Attempts < maxStalledMp4Attempts && totalMp4Hops < maxTotalMp4Hops) {
                        backoffOrAwaitNetwork(stalledMp4Attempts)
                    }
                }
            }
            if (!mp4Completed) {
                throw lastMp4Err ?: IllegalStateException("Failed downloading video stream")
            }

            if (sniffedAsHls) {
                tempFile.delete()
                mp4SigFile.delete()
                isHls = true
            } else {
                if (downloaded < 1024L || !tempFile.exists()) {
                    tempFile.delete()
                    error("Downloaded video file was empty or corrupted")
                }
                if (!tempFile.renameTo(finalFile)) {
                    if (finalFile.exists()) finalFile.delete()
                    if (!tempFile.renameTo(finalFile)) {
                        tempFile.copyTo(finalFile, overwrite = true)
                        tempFile.delete()
                    }
                }
                val elapsedSec = ((monotonicMs() - started).coerceAtLeast(200L)) / 1000.0
                val finalSpeed = ((downloaded - sessionStartBaselineBytes).coerceAtLeast(0L) / elapsedSec).toLong()
                onProgress(downloaded, downloaded, 100, finalSpeed)
                return@withContext finalFile to downloaded
            }
        }

        // HLS download: resolve master -> media playlist, validate source signature, stream EXT-X-KEY + EXT-X-MAP + segments to disk, write local VOD index.m3u8
        clearMp4Artifacts(targetDir)
        var mediaPlaylistUrl = initialPlaylistFinalUrl ?: streamUrl
        var playlistText = initialPlaylistText ?: run {
            val (fetchedBytes, finalUrl) = fetchBytesWithRetry(mediaPlaylistUrl, "playlist")
            mediaPlaylistUrl = finalUrl
            String(fetchedBytes, Charsets.UTF_8)
        }
        playlistText = playlistText.trimStart('\uFEFF')
        if (!playlistText.trimStart().startsWith("#EXTM3U")) {
            error("Upstream did not return a valid HLS playlist")
        }
        if (playlistText.contains("#EXT-X-STREAM-INF", ignoreCase = true)) {
            val variants = orderedVariants(mediaPlaylistUrl, playlistText)
            if (variants.isEmpty()) {
                error("HLS master playlist contained no variant streams")
            }
            var resolvedVariantText: String? = null
            var resolvedVariantUrl: String? = null
            var lastVariantErr: Exception? = null
            for (variantUrl in variants) {
                try {
                    val (variantBytes, finalVariantUrl) = fetchBytesWithRetry(variantUrl, "media playlist")
                    val text = String(variantBytes, Charsets.UTF_8).trimStart('\uFEFF')
                    if (text.trimStart().startsWith("#EXTM3U")) {
                        resolvedVariantUrl = finalVariantUrl
                        resolvedVariantText = text
                        break
                    }
                } catch (e: Exception) {
                    if (e is kotlinx.coroutines.CancellationException || e is DownloadSlotYieldedException) throw e
                    lastVariantErr = e
                }
            }
            if (resolvedVariantUrl != null && resolvedVariantText != null) {
                mediaPlaylistUrl = resolvedVariantUrl
                playlistText = resolvedVariantText
            } else {
                throw (lastVariantErr ?: IllegalStateException("All ${variants.size} HLS variant playlists failed validation"))
            }
        }

        val lines = playlistText.lines()
        val segmentLines = lines.map { it.trim() }.filter { it.isNotEmpty() && !it.startsWith("#") }
        if (segmentLines.isEmpty()) error("HLS playlist contained no playable media segments")

        val hlsSig = "${normalizeSourceSig(mediaPlaylistUrl)}|segs=${segmentLines.size}|keys=${lines.count { it.trim().startsWith("#EXT-X-KEY") }}|maps=${lines.count { it.trim().startsWith("#EXT-X-MAP") }}"
        val hlsSigFile = File(targetDir, ".hls_source_sig")
        val hasExistingHlsFiles = targetDir.listFiles()?.any {
            val n = it.name
            n == "index.m3u8" || n.startsWith("seg_") || n.startsWith("key_") ||
                n.startsWith("init_") || n.startsWith("media_") || n.endsWith(".part")
        } == true
        val existingSig = if (hlsSigFile.exists()) {
            runCatching { hlsSigFile.readText().trim() }.getOrNull()
        } else null
        if ((hlsSigFile.exists() && existingSig != hlsSig) || (!hlsSigFile.exists() && hasExistingHlsFiles)) {
            clearHlsArtifacts(targetDir)
        }
        runCatching { hlsSigFile.writeText(hlsSig) }

        val totalDownloaded = AtomicLong(0L)
        val newlyDownloaded = AtomicLong(0L)
        val completedSegs = AtomicInteger(0)
        var keyCount = 0
        var mapCount = 0
        var segCount = 0
        fun extractUriMatch(line: String): Pair<MatchResult, String>? {
            val m = HLS_DOWNLOAD_URI_ATTR_REGEX.find(line) ?: return null
            val uri = (1..3).firstNotNullOfOrNull { idx -> m.groupValues.getOrNull(idx)?.takeIf { it.isNotBlank() } }
                ?: return null
            return m to uri
        }
        val byteRangeAttrRegex = HLS_DOWNLOAD_BYTERANGE_ATTR_REGEX
        val lastByteRangeEndByUrl = HashMap<String, Long>()
        var pendingByteRangeRaw: String? = null
        var audioMediaCount = 0

        fun parseByteRangeSpec(spec: String, resourceUrl: String): Pair<Long, Long>? {
            val parts = spec.trim().split("@")
            val len = parts.getOrNull(0)?.toLongOrNull() ?: return null
            if (len <= 0L) return null
            val offset = parts.getOrNull(1)?.toLongOrNull() ?: lastByteRangeEndByUrl[resourceUrl] ?: 0L
            val end = offset + len - 1L
            lastByteRangeEndByUrl[resourceUrl] = end + 1L
            return offset to end
        }

        data class HlsSegJob(
            val segIndex: Int,
            val url: String,
            val destFile: File,
            val byteRange: Pair<Long, Long>?
        )

        val rewrittenLines = ArrayList<String>(lines.size + 4)
        val segJobs = mutableListOf<HlsSegJob>()
        val hasPlaylistType = lines.any { it.trim().startsWith("#EXT-X-PLAYLIST-TYPE", ignoreCase = true) }

        for (rawLine in lines) {
            waitIfPaused()
            val trimmed = rawLine.trim()
            if (trimmed == "#EXTM3U") {
                rewrittenLines.add(trimmed)
                if (!hasPlaylistType) {
                    rewrittenLines.add("#EXT-X-PLAYLIST-TYPE:VOD")
                }
                continue
            }
            // Strip remote-only HLS metadata directives so offline playback never triggers network traffic
            if (trimmed.startsWith("#EXT-X-I-FRAME-STREAM-INF", ignoreCase = true) ||
                trimmed.startsWith("#EXT-X-SESSION-KEY", ignoreCase = true) ||
                trimmed.startsWith("#EXT-X-SESSION-DATA", ignoreCase = true)
            ) {
                continue
            }
            if (trimmed.startsWith("#EXT-X-BYTERANGE:", ignoreCase = true)) {
                pendingByteRangeRaw = trimmed.substringAfter(":").trim()
                continue
            }
            if (trimmed.startsWith("#EXT-X-KEY", ignoreCase = true)) {
                val extracted = extractUriMatch(trimmed)
                if (extracted != null) {
                    val (match, rawKeyUri) = extracted
                    if (rawKeyUri.startsWith("data:", ignoreCase = true)) {
                        rewrittenLines.add(rawLine)
                        continue
                    }
                    val keyUrl = resolveRelative(mediaPlaylistUrl, rawKeyUri)
                    val keyFile = File(targetDir, "key_${keyCount++}.key")
                    val (bytes, fresh) = streamToFileWithRetry(keyUrl, keyFile, "AES key $keyCount", checkErrorPrefix = false)
                    totalDownloaded.addAndGet(bytes)
                    if (fresh) newlyDownloaded.addAndGet(bytes)
                    rewrittenLines.add(trimmed.replace(match.value, """URI="${keyFile.name}""""))
                    continue
                }
            }
            if (trimmed.startsWith("#EXT-X-MAP", ignoreCase = true)) {
                val extracted = extractUriMatch(trimmed)
                if (extracted != null) {
                    val (match, rawMapUri) = extracted
                    val mapUrl = resolveRelative(mediaPlaylistUrl, rawMapUri)
                    val mapByteRangeSpec = byteRangeAttrRegex.find(trimmed)?.groupValues?.getOrNull(1)
                    val mapRange = mapByteRangeSpec?.let { parseByteRangeSpec(it, mapUrl) }
                    val ext = if (mapUrl.substringBefore('?').endsWith(".mp4", true)) "mp4" else "m4s"
                    val mapFile = File(targetDir, "init_${mapCount++}.$ext")
                    val (bytes, fresh) = streamToFileWithRetry(mapUrl, mapFile, "init segment $mapCount", mapRange)
                    totalDownloaded.addAndGet(bytes)
                    if (fresh) newlyDownloaded.addAndGet(bytes)
                    val cleanedMapLine = trimmed
                        .replace(match.value, """URI="${mapFile.name}"""")
                        .replace(byteRangeAttrRegex, "")
                    rewrittenLines.add(cleanedMapLine)
                    continue
                }
            }
            if (trimmed.startsWith("#EXT-X-MEDIA", ignoreCase = true)) {
                val extracted = extractUriMatch(trimmed)
                if (extracted != null) {
                    val (match, rawMediaUri) = extracted
                    val mediaUrl = resolveRelative(mediaPlaylistUrl, rawMediaUri)
                    if (mediaUrl.contains(".m3u8", ignoreCase = true)) {
                        // Skip optional sub-playlist track references so offline VOD stays self-contained
                        continue
                    }
                    val mediaFile = File(targetDir, "media_${audioMediaCount++}.bin")
                    val auxRes = runSuspendCatching {
                        streamToFileWithRetry(mediaUrl, mediaFile, "aux media $audioMediaCount")
                    }.getOrNull()
                    if (auxRes != null) {
                        val (bytes, fresh) = auxRes
                        totalDownloaded.addAndGet(bytes)
                        if (fresh) newlyDownloaded.addAndGet(bytes)
                        rewrittenLines.add(trimmed.replace(match.value, """URI="${mediaFile.name}""""))
                    }
                    continue
                }
            }
            if (trimmed.isNotEmpty() && !trimmed.startsWith("#")) {
                val segUrl = resolveRelative(mediaPlaylistUrl, trimmed)
                val segRange = pendingByteRangeRaw?.let { parseByteRangeSpec(it, segUrl) }
                pendingByteRangeRaw = null
                val segExt = when {
                    segUrl.substringBefore('?').endsWith(".m4s", true) -> "m4s"
                    segUrl.substringBefore('?').endsWith(".mp4", true) -> "mp4"
                    else -> "ts"
                }
                val segIdx = segCount++
                val segFile = File(targetDir, "seg_${segIdx}.$segExt")
                segJobs.add(HlsSegJob(segIdx, segUrl, segFile, segRange))
                rewrittenLines.add(segFile.name)
            } else if (!trimmed.contains("http://", ignoreCase = true) && !trimmed.contains("https://", ignoreCase = true)) {
                rewrittenLines.add(rawLine)
            }
        }
        if (rewrittenLines.none { it.trim() == "#EXT-X-ENDLIST" }) {
            rewrittenLines.add("#EXT-X-ENDLIST")
        }

        fun emitHlsProgress(force: Boolean) {
            val done = completedSegs.get().coerceAtLeast(1)
            val bytes = totalDownloaded.get()
            val freshBytes = newlyDownloaded.get()
            val now = monotonicMs()
            val prev = lastProgressEmitMs.get()
            if (force || (now - prev >= 200L && lastProgressEmitMs.compareAndSet(prev, now))) {
                val speed = if (freshBytes > 0L) speedSampler.sample(freshBytes, now) else 0L
                val estTotal = maxOf(bytes, (bytes * segmentLines.size) / done)
                val pct = if (estTotal > 0L) {
                    ((bytes * 100L) / estTotal).toInt().coerceIn(1, 99)
                } else {
                    ((done * 100) / segmentLines.size).coerceIn(1, 99)
                }
                onProgress(bytes, estTotal, pct, speed)
            }
        }

        // Pre-count segments already downloaded on disk so resume immediately reports accurate progress
        // and never resets percentage to 1-3% while tens of megabytes are already saved.
        val pendingSegJobs = ArrayList<HlsSegJob>(segJobs.size)
        for (job in segJobs) {
            val expectedRangeLen = job.byteRange?.let { (it.second - it.first + 1L).coerceAtLeast(1L) }
            val existingLen = if (job.destFile.exists() && job.destFile.isFile) job.destFile.length() else 0L
            val validOnDisk = existingLen > 0L && (expectedRangeLen == null || existingLen == expectedRangeLen)
            if (validOnDisk) {
                totalDownloaded.addAndGet(existingLen)
                completedSegs.incrementAndGet()
            } else {
                if (job.destFile.exists()) job.destFile.delete()
                pendingSegJobs.add(job)
            }
        }
        if (completedSegs.get() > 0 && pendingSegJobs.isNotEmpty()) {
            emitHlsProgress(force = true)
        } else if (pendingSegJobs.isNotEmpty()) {
            // Immediately move UI off 0% once playlist parsing succeeds and segment fetching starts
            onProgress(totalDownloaded.get().coerceAtLeast(1L), maxOf(totalDownloaded.get(), 1L), 1, 0L)
        }

        if (pendingSegJobs.size >= 4) {
            val workerPermits = resolveHlsWorkerPermits(isLowRamDevice, wifiTurboMode)
            val sem = Semaphore(workerPermits)
            val deferredRetries = java.util.Collections.synchronizedList(mutableListOf<HlsSegJob>())
            val waveError = java.util.concurrent.atomic.AtomicReference<Exception?>(null)
            val hardAuthMissCount = AtomicInteger(0)
            val rateLimitHits = AtomicInteger(0)
            coroutineScope {
                pendingSegJobs.map { job ->
                    async(Dispatchers.IO) {
                        sem.withPermit {
                            if (rateLimitHits.get() >= 2) {
                                delay(180L)
                            }
                            waitIfPaused()
                            try {
                                val (segBytes, fresh) = streamToFileWithRetry(
                                    job.url,
                                    job.destFile,
                                    "segment ${job.segIndex + 1}/${segmentLines.size}",
                                    job.byteRange
                                )
                                totalDownloaded.addAndGet(segBytes)
                                if (fresh) newlyDownloaded.addAndGet(segBytes)
                                val done = completedSegs.incrementAndGet()
                                emitHlsProgress(force = done == segmentLines.size)
                            } catch (e: Exception) {
                                if (e is kotlinx.coroutines.CancellationException || e is DownloadSlotYieldedException) throw e
                                val msg = e.message.orEmpty()
                                if (msg.contains("HTTP 429") || msg.contains("HTTP 503")) {
                                    rateLimitHits.incrementAndGet()
                                }
                                val isImmediateAbort = msg.startsWith("Unexpected ") ||
                                    msg.startsWith("Upstream returned") ||
                                    msg.contains("HTTP 401") ||
                                    msg.contains("HTTP 410")
                                val isAuthOrMissing = msg.contains("HTTP 403") || msg.contains("HTTP 404")
                                if (isImmediateAbort || (isAuthOrMissing && hardAuthMissCount.incrementAndGet() >= 3)) {
                                    throw e
                                }
                                deferredRetries.add(job)
                                waveError.compareAndSet(null, e)
                            }
                        }
                    }
                }.awaitAll()
            }
            // Calm sequential recovery pass for any transient segment drops so 1 flaky segment never fails the episode
            if (deferredRetries.isNotEmpty()) {
                val sortedRecovery = deferredRetries.sortedBy { it.segIndex }
                for (job in sortedRecovery) {
                    waitIfPaused()
                    delay(450L)
                    val (segBytes, fresh) = streamToFileWithRetry(
                        job.url,
                        job.destFile,
                        "segment ${job.segIndex + 1}/${segmentLines.size}",
                        job.byteRange
                    )
                    totalDownloaded.addAndGet(segBytes)
                    if (fresh) newlyDownloaded.addAndGet(segBytes)
                    val done = completedSegs.incrementAndGet()
                    emitHlsProgress(force = done == segmentLines.size)
                }
            }
        } else {
            for (job in pendingSegJobs) {
                waitIfPaused()
                val (segBytes, fresh) = streamToFileWithRetry(
                    job.url,
                    job.destFile,
                    "segment ${job.segIndex + 1}/${segmentLines.size}",
                    job.byteRange
                )
                totalDownloaded.addAndGet(segBytes)
                if (fresh) newlyDownloaded.addAndGet(segBytes)
                val done = completedSegs.incrementAndGet()
                emitHlsProgress(force = done == segmentLines.size)
            }
        }

        val finalBytes = totalDownloaded.get()
        if (finalBytes <= 0L) error("Downloaded HLS episode had zero bytes")
        val tempIndex = File(targetDir, "index.m3u8.tmp")
        val localIndex = File(targetDir, "index.m3u8")
        tempIndex.writeText(rewrittenLines.joinToString("\n", postfix = "\n"))
        if (!tempIndex.renameTo(localIndex)) {
            if (localIndex.exists()) localIndex.delete()
            if (!tempIndex.renameTo(localIndex)) {
                tempIndex.copyTo(localIndex, overwrite = true)
                tempIndex.delete()
            }
        }
        val elapsedSec = ((monotonicMs() - started).coerceAtLeast(200L)) / 1000.0
        val finalSpeed = (newlyDownloaded.get() / elapsedSec).toLong()
        onProgress(finalBytes, finalBytes, 100, finalSpeed)
        localIndex to finalBytes
    }

    suspend fun probeLine(line: LineItem): LineProbeResult {
        return withContext(Dispatchers.IO) {
            val started = monotonicMs()
            val client = buildHttpClient(5L)
            try {
                val envelope = JSONObject().apply {
                    put("method", "GET")
                    put("path", "/api/videos?page=1&size=1")
                    put("body", "")
                    put("content_type", "")
                }
                val req = Request.Builder()
                    .url("${line.url}/api/edge/request")
                    .header("Accept", "application/json")
                    .header("Origin", line.url)
                    .header("Referer", "${line.url}/")
                    .header("User-Agent", USER_AGENT)
                    .post(envelope.toString().toRequestBody("application/json".toMediaType()))
                    .build()
                val call = client.newCall(req)
                val cancelHandle = coroutineContext[kotlinx.coroutines.Job]?.invokeOnCompletion { cause ->
                    if (cause != null) call.cancel()
                }
                try {
                    call.execute().use { resp ->
                        val elapsed = (monotonicMs() - started).coerceAtLeast(1L)
                        val code = resp.code
                        val body = resp.body?.string().orEmpty()
                        val validJson = parseEnvelopeData(body) != null
                        val ok = resp.isSuccessful && validJson
                        LineProbeResult(
                            url = line.url,
                            name = line.name,
                            host = line.host,
                            ok = ok,
                            ms = elapsed,
                            status = code,
                            error = if (ok) null else if (!resp.isSuccessful) "HTTP $code" else "Non-JSON response"
                        )
                    }
                } finally {
                    cancelHandle?.dispose()
                }
            } catch (ce: kotlinx.coroutines.CancellationException) {
                throw ce
            } catch (e: Exception) {
                val elapsed = (monotonicMs() - started).coerceAtLeast(1L)
                LineProbeResult(
                    url = line.url,
                    name = line.name,
                    host = line.host,
                    ok = false,
                    ms = elapsed,
                    status = null,
                    error = e.message ?: e.javaClass.simpleName
                )
            }
        }
    }

    suspend fun probeAllLines(): List<LineProbeResult> {
        hostCooldownUntilMs.clear()
        discoverMirrors(force = true)
        return coroutineScope {
            availableLines().map { line ->
                async(Dispatchers.IO) { probeLine(line) }
            }.awaitAll()
        }
    }

    suspend fun runNetworkDiagnostics(): NetDiagReport {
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
                false
            }
            val tcpMs = (monotonicMs() - tcpStart).coerceAtLeast(1L)

            val probe = probeLine(LineItem("Current Line", base, host))
            val httpStatus = probe.status ?: 0
            val httpMs = probe.ms

            val verdict = when {
                dnsOk && tcpOk && probe.ok -> "HEALTHY"
                dnsOk && tcpOk -> "DEGRADED"
                else -> "UNREACHABLE"
            }
            val summary = when (verdict) {
                "HEALTHY" -> "All transport layers healthy ($host responded in ${httpMs}ms)"
                "DEGRADED" -> "Host reachable over TCP but API probe returned ${probe.error ?: "HTTP $httpStatus"}"
                else -> "Cannot reach $host (${probe.error ?: "DNS/TCP blocked"}). Switch mirror line or configure proxy."
            }
            val advice = "Active Line: $base | Proxy: ${proxyMode.label} | Strict Security: ${if (strictSecurity) "ON" else "OFF"}"
            val rawReport = buildString {
                appendLine("=== AuraStream Network Diagnostic Report ===")
                appendLine("Version: ${com.aurastream.app.BuildConfig.VERSION_NAME} (Android Native Client)")
                appendLine("Verdict: $verdict")
                appendLine("Summary: $summary")
                appendLine("Active Line: $base (custom=$isCustomLine)")
                appendLine("DNS Lookup ($host): ${if (dnsOk) "OK" else "FAIL"} (${dnsMs}ms)")
                appendLine("TCP Handshake (:$port): ${if (tcpOk) "OK" else "FAIL"} (${tcpMs}ms)")
                appendLine("HTTPS Edge Probe: ${if (probe.ok) "OK" else "FAIL"} (HTTP $httpStatus, ${httpMs}ms)")
                if (!probe.error.isNullOrBlank()) {
                    appendLine("Probe Error: ${probe.error}")
                }
                appendLine("Proxy Mode: ${proxyMode.id} (${customProxyUrl.ifEmpty { "none" }})")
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

private val HLS_DOWNLOAD_URI_ATTR_REGEX = Regex("""URI=(?:"([^"]+)"|'([^']+)'|([^,\s]+))""", RegexOption.IGNORE_CASE)
private val HLS_DOWNLOAD_BYTERANGE_ATTR_REGEX = Regex(""",?\s*BYTERANGE=["']([^"']+)["']""", RegexOption.IGNORE_CASE)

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

