package com.aurastream.app.data

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.Base64
import android.util.LruCache
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import okhttp3.Request
import java.io.File
import java.net.URI
import java.security.MessageDigest
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import javax.crypto.Cipher
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.SecretKeySpec

/**
 * High-reliability, low-RAM media cover decryption & 2-tier caching engine.
 * Supports plaintext (JPEG/PNG/GIF/WebP/BMP/AVIF) and AES-128-CBC encrypted covers,
 * with in-flight deduplication, bounded disk cache, proxy support, and mirror failover.
 * This App Created by AAA. All rights reserved.
 */
object AesImageDecryptor {

    private val IMG_KEY: ByteArray by lazy { AuraSecurityGuard.resolveCoverAesKeyBytes() }
    private val IMG_IV: ByteArray by lazy { AuraSecurityGuard.resolveCoverAesIvBytes() }
    private val AES_KEY_SPEC: SecretKeySpec by lazy { SecretKeySpec(IMG_KEY, "AES") }
    private val AES_IV_SPEC: IvParameterSpec by lazy { IvParameterSpec(IMG_IV) }
    private val pkcs5CipherLocal = ThreadLocal<Cipher>()
    private val noPadCipherLocal = ThreadLocal<Cipher>()

    private const val USER_AGENT =
        "Mozilla/5.0 (Linux; Android 15; Pixel 9) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Mobile Safari/537.36"

    @Volatile
    private var maxDecodeDimensionPx: Int = 640

    @Volatile
    private var diskCacheDir: File? = null

    @Volatile
    private var maxDiskCacheBytes: Long = 64L * 1024L * 1024L

    @OptIn(ExperimentalCoroutinesApi::class)
    private val fetchDispatcher = Dispatchers.IO.limitedParallelism(12)
    private val fetchScope = CoroutineScope(
        SupervisorJob() + fetchDispatcher + kotlinx.coroutines.CoroutineExceptionHandler { _, _ -> }
    )
    @OptIn(ExperimentalCoroutinesApi::class)
    private val diskWriteScope = CoroutineScope(
        SupervisorJob() + Dispatchers.IO.limitedParallelism(2) + kotlinx.coroutines.CoroutineExceptionHandler { _, _ -> }
    )
    private val networkFetchSemaphore = Semaphore(permits = 12)
    private val decodeSemaphore = Semaphore(permits = 6)
    private val sha256Local = ThreadLocal<MessageDigest>()
    private val HEX_CHARS = "0123456789abcdef".toCharArray()
    private val cacheLock = Any()
    private val fastBitmapIndex = ConcurrentHashMap<String, Bitmap>()
    private val lastLruPromoteMs = ConcurrentHashMap<String, Long>()
    @Volatile
    internal var lruPromoteIntervalMs: Long = 2_500L
    private var bitmapCache: LruCache<String, Bitmap> = createLruCache(16 * 1024 * 1024)
    private val inFlight = ConcurrentHashMap<String, Deferred<Bitmap?>>()
    private val inFlightDownloads = ConcurrentHashMap<String, Deferred<ByteArray?>>()
    private val failedUrlUntilMs = ConcurrentHashMap<String, Long>()
    private val diskWriteCounter = java.util.concurrent.atomic.AtomicInteger(0)
    private const val MAX_FAILED_COOLDOWN_ENTRIES = 512
    internal const val STALE_TEMP_FILE_AGE_MS = 5L * 60L * 1000L

    private val _retrySignal = MutableStateFlow(0)
    val retrySignal: StateFlow<Int> = _retrySignal.asStateFlow()

    @Volatile
    private var offlinePaused: Boolean = false

    @Volatile
    private var cachedCoverClient: Pair<String, okhttp3.OkHttpClient>? = null

    fun setOfflinePaused(paused: Boolean) {
        if (offlinePaused == paused) return
        offlinePaused = paused
        if (paused) {
            inFlight.values.toList().forEach { it.cancel() }
            inFlight.clear()
            inFlightDownloads.values.toList().forEach { it.cancel() }
            inFlightDownloads.clear()
            runCatching { cachedCoverClient?.second?.dispatcher?.cancelAll() }
        }
    }

    private fun getSharedCoverClient(): okhttp3.OkHttpClient {
        val signature = "${AuraApiClient.proxyMode.name}|${AuraApiClient.customProxyUrl}|${AuraApiClient.wifiTurboMode}"
        val existing = cachedCoverClient
        if (existing != null && existing.first == signature) return existing.second
        var retiredClient: okhttp3.OkHttpClient? = null
        val activeClient = synchronized(this) {
            val recheck = cachedCoverClient
            if (recheck != null && recheck.first == signature) {
                recheck.second
            } else {
                retiredClient = recheck?.second
                AuraApiClient.createCoverHttpClient().also {
                    cachedCoverClient = signature to it
                }
            }
        }
        retiredClient?.let { old ->
            runCatching { old.connectionPool.evictAll() }
            runCatching { old.dispatcher.executorService.shutdown() }
        }
        return activeClient
    }

    internal fun getSharedCoverClientForTesting(): okhttp3.OkHttpClient = getSharedCoverClient()

    private fun createLruCache(maxBytes: Int): LruCache<String, Bitmap> {
        return object : LruCache<String, Bitmap>(maxBytes.coerceAtLeast(4 * 1024 * 1024)) {
            override fun sizeOf(key: String, value: Bitmap): Int {
                return value.allocationByteCount.coerceAtLeast(1024)
            }

            override fun entryRemoved(evicted: Boolean, key: String, oldValue: Bitmap, newValue: Bitmap?) {
                if (newValue == null) {
                    if (fastBitmapIndex.remove(key, oldValue)) {
                        lastLruPromoteMs.remove(key)
                    }
                } else {
                    fastBitmapIndex[key] = newValue
                }
            }
        }
    }

    fun configureForMemory(budget: MemoryBudget, cacheRootDir: File? = null) {
        maxDecodeDimensionPx = budget.coverMaxDimensionPx
        maxDiskCacheBytes = if (budget.isLowRamDevice) 24L * 1024L * 1024L else 64L * 1024L * 1024L
        if (cacheRootDir != null) {
            val dir = File(cacheRootDir, "aura_cover_cache")
            if (dir.exists() && !dir.isDirectory) runCatching { dir.delete() }
            if (!dir.exists()) runCatching { dir.mkdirs() }
            if (dir.isDirectory) {
                diskCacheDir = dir
            }
        }
        synchronized(cacheLock) {
            if (bitmapCache.maxSize() != budget.coverCacheBytes) {
                bitmapCache.evictAll()
                fastBitmapIndex.clear()
                lastLruPromoteMs.clear()
                bitmapCache = createLruCache(budget.coverCacheBytes)
            }
        }
    }

    fun trimCache(targetFraction: Float = 0.5f) {
        synchronized(cacheLock) {
            val targetBytes = (bitmapCache.size() * targetFraction.coerceIn(0f, 1f)).toInt()
            bitmapCache.trimToSize(targetBytes)
        }
    }

    fun getCachedBitmap(url: String): Bitmap? {
        val resolved = AuraApiClient.resolveMediaUrl(url)
        if (resolved.isBlank()) return null
        // Lock-free fast path avoids stalling the Main thread on cacheLock during rapid scrolls,
        // while throttled LRU promotion preserves true MRU ordering for frequently viewed covers.
        val fast = fastBitmapIndex[resolved]
        if (fast != null && !fast.isRecycled) {
            val now = System.currentTimeMillis()
            val interval = lruPromoteIntervalMs
            val lastPromoted = lastLruPromoteMs[resolved] ?: 0L
            if (interval <= 0L || now < lastPromoted || now - lastPromoted >= interval) {
                synchronized(cacheLock) {
                    if (bitmapCache.get(resolved) != null) {
                        lastLruPromoteMs[resolved] = now
                    } else {
                        lastLruPromoteMs.remove(resolved)
                    }
                }
            }
            return fast
        }
        return synchronized(cacheLock) {
            bitmapCache.get(resolved)?.takeUnless { it.isRecycled }?.also {
                fastBitmapIndex[resolved] = it
                lastLruPromoteMs[resolved] = System.currentTimeMillis()
            }
        }
    }

    fun clearFailedUrls() {
        failedUrlUntilMs.clear()
        _retrySignal.value = _retrySignal.value + 1
    }

    fun clearCache(): Int {
        val count: Int
        synchronized(cacheLock) {
            count = bitmapCache.putCount()
            bitmapCache.evictAll()
            fastBitmapIndex.clear()
            lastLruPromoteMs.clear()
        }
        failedUrlUntilMs.clear()
        runCatching {
            diskCacheDir?.listFiles()?.forEach { it.delete() }
        }
        return count
    }

    fun memoryCacheBytes(): Long {
        return synchronized(cacheLock) { bitmapCache.size().toLong() }
    }

    fun diskCacheBytes(): Long {
        return runCatching {
            diskCacheDir?.listFiles()?.filter { it.isFile }?.sumOf { it.length() } ?: 0L
        }.getOrDefault(0L)
    }

    fun cacheSizeBytes(): Long = memoryCacheBytes() + diskCacheBytes()

    fun isStandardImageHeader(bytes: ByteArray): Boolean {
        if (bytes.size < 12) return false
        // JPEG
        if (bytes[0] == 0xFF.toByte() && bytes[1] == 0xD8.toByte()) return true
        // PNG
        if (bytes[0] == 0x89.toByte() && bytes[1] == 0x50.toByte() &&
            bytes[2] == 0x4E.toByte() && bytes[3] == 0x47.toByte()
        ) return true
        // GIF
        if (bytes[0] == 'G'.code.toByte() && bytes[1] == 'I'.code.toByte() &&
            bytes[2] == 'F'.code.toByte() && bytes[3] == '8'.code.toByte()
        ) return true
        // WEBP
        if (bytes[0] == 'R'.code.toByte() && bytes[1] == 'I'.code.toByte() &&
            bytes[2] == 'F'.code.toByte() && bytes[3] == 'F'.code.toByte() &&
            bytes[8] == 'W'.code.toByte() && bytes[9] == 'E'.code.toByte() &&
            bytes[10] == 'B'.code.toByte() && bytes[11] == 'P'.code.toByte()
        ) return true
        // BMP
        if (bytes[0] == 'B'.code.toByte() && bytes[1] == 'M'.code.toByte()) return true
        // AVIF / HEIF ISO-BMFF ("ftyp")
        if (bytes[4] == 'f'.code.toByte() && bytes[5] == 't'.code.toByte() &&
            bytes[6] == 'y'.code.toByte() && bytes[7] == 'p'.code.toByte()
        ) return true
        // ICO (00 00 01 00)
        if (bytes[0] == 0x00.toByte() && bytes[1] == 0x00.toByte() &&
            bytes[2] == 0x01.toByte() && bytes[3] == 0x00.toByte()
        ) return true
        return false
    }

    private fun tryAesCbcDecrypt(raw: ByteArray): ByteArray? {
        val pkcs5Result = try {
            val cipher = pkcs5CipherLocal.get() ?: Cipher.getInstance("AES/CBC/PKCS5Padding").also {
                pkcs5CipherLocal.set(it)
            }
            cipher.init(Cipher.DECRYPT_MODE, AES_KEY_SPEC, AES_IV_SPEC)
            cipher.doFinal(raw)
        } catch (_: Exception) {
            pkcs5CipherLocal.remove()
            null
        }
        if (pkcs5Result != null && isStandardImageHeader(pkcs5Result)) {
            return pkcs5Result
        }
        val noPadResult = try {
            if (raw.size % 16 != 0) null
            else {
                val cipher = noPadCipherLocal.get() ?: Cipher.getInstance("AES/CBC/NoPadding").also {
                    noPadCipherLocal.set(it)
                }
                cipher.init(Cipher.DECRYPT_MODE, AES_KEY_SPEC, AES_IV_SPEC)
                stripPkcs7Padding(cipher.doFinal(raw))
            }
        } catch (_: Exception) {
            noPadCipherLocal.remove()
            null
        }
        if (noPadResult != null && isStandardImageHeader(noPadResult)) {
            return noPadResult
        }
        return pkcs5Result ?: noPadResult
    }

    fun decryptCoverBytes(raw: ByteArray): ByteArray {
        if (raw.isEmpty() || isStandardImageHeader(raw)) return raw
        val directDecrypted = tryAesCbcDecrypt(raw)
        if (directDecrypted != null && isStandardImageHeader(directDecrypted)) {
            return directDecrypted
        }
        // Fallback: handle trailing ASCII whitespace/newlines or Base64-wrapped payloads
        val trimmedLen = run {
            var end = raw.size
            while (end > 0 && (raw[end - 1] == '\n'.code.toByte() || raw[end - 1] == '\r'.code.toByte() || raw[end - 1] == ' '.code.toByte())) {
                end--
            }
            end
        }
        if (trimmedLen in 16 until raw.size) {
            val trimmed = raw.copyOf(trimmedLen)
            if (isStandardImageHeader(trimmed)) return trimmed
            val trimmedDec = tryAesCbcDecrypt(trimmed)
            if (trimmedDec != null && isStandardImageHeader(trimmedDec)) return trimmedDec
        }
        val looksAscii = raw.size <= 2 * 1024 * 1024 && (0 until minOf(raw.size, 8)).all { idx ->
            val b = raw[idx].toInt() and 0xFF
            b == '\n'.code || b == '\r'.code || b == ' '.code || (b in 0x2B..0x7A && b != '<'.code)
        }
        if (looksAscii) {
            val text = runCatching { String(raw, Charsets.US_ASCII).trim() }.getOrNull()
            if (!text.isNullOrEmpty() && !text.startsWith("<")) {
                val b64Payload = if (text.startsWith("data:image/", ignoreCase = true)) {
                    text.substringAfter("base64,", "")
                } else if (text.length >= 16 && text.all { it.isLetterOrDigit() || it == '+' || it == '/' || it == '=' || it == '\r' || it == '\n' }) {
                    text
                } else {
                    ""
                }
                if (b64Payload.isNotEmpty()) {
                    val decoded = decodeBase64Compat(b64Payload)
                    if (decoded != null && decoded.isNotEmpty()) {
                        if (isStandardImageHeader(decoded)) return decoded
                        val decB64 = tryAesCbcDecrypt(decoded)
                        if (decB64 != null && isStandardImageHeader(decB64)) return decB64
                    }
                }
            }
        }
        return directDecrypted ?: raw
    }

    private fun decodeBase64Compat(input: String): ByteArray? {
        runCatching {
            Base64.decode(input, Base64.DEFAULT)?.takeIf { it.isNotEmpty() }
        }.getOrNull()?.let { return it }
        // Pure-Kotlin RFC-4648 fallback for unit-test JVMs where android.util.Base64 is stubbed
        val cleaned = input.filter { !it.isWhitespace() }
        if (cleaned.length < 4) return null
        val out = java.io.ByteArrayOutputStream((cleaned.length * 3) / 4)
        var acc = 0
        var bits = 0
        for (ch in cleaned) {
            if (ch == '=') break
            val v = when (ch) {
                in 'A'..'Z' -> ch - 'A'
                in 'a'..'z' -> ch - 'a' + 26
                in '0'..'9' -> ch - '0' + 52
                '+', '-' -> 62
                '/', '_' -> 63
                else -> return null
            }
            acc = (acc shl 6) or v
            bits += 6
            if (bits >= 8) {
                bits -= 8
                out.write((acc shr bits) and 0xFF)
            }
        }
        return out.toByteArray().takeIf { it.isNotEmpty() }
    }

    private fun stripPkcs7Padding(buf: ByteArray): ByteArray {
        if (buf.isEmpty()) return buf
        val pad = buf.last().toInt() and 0xFF
        if (pad in 1..16 && buf.size >= pad) {
            val allMatch = (buf.size - pad until buf.size).all { (buf[it].toInt() and 0xFF) == pad }
            if (allMatch) {
                return buf.copyOfRange(0, buf.size - pad)
            }
        }
        return buf
    }

    suspend fun fetchAndDecodeBitmap(
        url: String,
        refererBase: String = AuraApiClient.currentBase,
        requestedMaxDimPx: Int = maxDecodeDimensionPx,
        bypassCooldown: Boolean = false
    ): Bitmap? {
        val resolved = AuraApiClient.resolveMediaUrl(url)
        if (resolved.isBlank()) return null
        val targetDim = requestedMaxDimPx.coerceIn(120, maxDecodeDimensionPx)
        val isDataUri = resolved.startsWith("data:image/", ignoreCase = true)
        val isFileUri = resolved.startsWith("file://", ignoreCase = true)
        if (!isDataUri && !isFileUri && !resolved.startsWith("http")) return null
        if (bypassCooldown) {
            failedUrlUntilMs.remove(resolved)
        }

        val cached = getCachedBitmap(resolved)
        if (cached != null) {
            val cachedMaxSide = maxOf(cached.width, cached.height)
            if (targetDim <= 240 || cachedMaxSide * 2 >= targetDim) {
                return cached
            }
            // Only re-decode if disk bytes exist; otherwise keep cached to avoid redundant network hits on tiny images
            val upgraded = withContext(fetchDispatcher) {
                val diskBytes = if (isFileUri) readLocalFileBytes(resolved) else readDiskCache(resolved)
                if (diskBytes != null) {
                    decodeSemaphore.withPermit {
                        decodeScaledBitmap(diskBytes, targetDim)
                    }
                } else {
                    null
                }
            }
            if (upgraded != null && maxOf(upgraded.width, upgraded.height) > cachedMaxSide) {
                putInMemoryCache(resolved, upgraded)
                return upgraded
            }
            return cached
        }

        if (isFileUri) {
            return withContext(fetchDispatcher) {
                val localBytes = readLocalFileBytes(resolved) ?: return@withContext null
                val plain = if (isStandardImageHeader(localBytes)) localBytes else decryptCoverBytes(localBytes)
                val bitmap = decodeSemaphore.withPermit {
                    decodeScaledBitmap(plain, targetDim)
                        ?: if (plain !== localBytes) decodeScaledBitmap(localBytes, targetDim) else null
                } ?: return@withContext null
                putInMemoryCache(resolved, bitmap)
                bitmap
            }
        }

        if (isDataUri) {
            return withContext(fetchDispatcher) {
                val b64 = resolved.substringAfter("base64,", "")
                if (b64.isBlank()) return@withContext null
                val decodedBytes = decodeBase64Compat(b64) ?: return@withContext null
                val bitmap = decodeSemaphore.withPermit { decodeScaledBitmap(decodedBytes, targetDim) }
                    ?: return@withContext null
                putInMemoryCache(resolved, bitmap)
                bitmap
            }
        }

        val sizeBucket = if (targetDim > 240) "lg" else "sm"
        val inFlightKey = "$sizeBucket:$resolved"
        while (true) {
            val existingDeferred = inFlight[inFlightKey]
            if (existingDeferred != null) {
                if (!existingDeferred.isCompleted && !existingDeferred.isCancelled) {
                    existingDeferred.start()
                    return existingDeferred.await()
                }
                inFlight.remove(inFlightKey, existingDeferred)
            }

            // Run shared decode/download on a supervised scope so scrolling one card off-screen
            // never cancels cover loading for other visible cards awaiting the same URL.
            lateinit var candidate: Deferred<Bitmap?>
            candidate = fetchScope.async(start = CoroutineStart.LAZY) {
                try {
                    // 1. Fast local disk cache hit without waiting on network fetch permits
                    var evictedCorruptDisk = false
                    readDiskCache(resolved)?.let { diskBytes ->
                        val decoded = decodeSemaphore.withPermit {
                            decodeScaledBitmap(diskBytes, targetDim)
                        }
                        if (decoded != null) {
                            putInMemoryCache(resolved, decoded)
                            return@async decoded
                        }
                        evictedCorruptDisk = true
                        runCatching { cacheFileFor(resolved)?.delete() }
                    }

                    // Skip repeating failing HTTP mirror probes briefly (12 seconds) during rapid scrolling,
                    // unless caller explicitly requested a cooldown-bypassing retry.
                    if (!bypassCooldown && isUrlCoolingDown(resolved)) {
                        return@async null
                    }

                    // 2. Coalesced network fetch + decryption shared across sm/lg buckets so the same cover URL
                    // is never downloaded twice concurrently.
                    if (offlinePaused || AuraApiClient.offlineOnlyMode) {
                        return@async null
                    }
                    val plainOrRawBytes = fetchAndDecryptBytesCoalesced(
                        resolved = resolved,
                        refererBase = refererBase,
                        skipDiskCache = evictedCorruptDisk
                    )
                    if (plainOrRawBytes == null) {
                        recordFailedUrlCooldown(resolved)
                        return@async null
                    }

                    val bitmap = decodeSemaphore.withPermit {
                        decodeScaledBitmap(plainOrRawBytes, targetDim)
                    }

                    if (bitmap != null) {
                        failedUrlUntilMs.remove(resolved)
                        putInMemoryCache(resolved, bitmap)
                    } else {
                        runCatching { cacheFileFor(resolved)?.delete() }
                        recordFailedUrlCooldown(resolved)
                    }
                    bitmap
                } catch (ce: CancellationException) {
                    throw ce
                } catch (_: Exception) {
                    null
                } finally {
                    inFlight.remove(inFlightKey, candidate)
                }
            }

            val raced = inFlight.putIfAbsent(inFlightKey, candidate)
            if (raced == null) {
                candidate.invokeOnCompletion {
                    inFlight.remove(inFlightKey, candidate)
                }
                candidate.start()
                return candidate.await()
            } else {
                candidate.cancel()
                if (!raced.isCompleted && !raced.isCancelled) {
                    raced.start()
                    return raced.await()
                }
                inFlight.remove(inFlightKey, raced)
            }
        }
    }

    internal fun isValidDecodableImageBytes(bytes: ByteArray): Boolean {
        if (bytes.size < 16 || !isStandardImageHeader(bytes)) return false
        return runCatching {
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
            bounds.outWidth > 0 && bounds.outHeight > 0
        }.getOrDefault(false)
    }

    private suspend fun fetchAndDecryptBytesCoalesced(
        resolved: String,
        refererBase: String,
        skipDiskCache: Boolean = false
    ): ByteArray? {
        while (true) {
            val existing = inFlightDownloads[resolved]
            if (existing != null) {
                if (!existing.isCompleted && !existing.isCancelled) {
                    existing.start()
                    return existing.await()
                }
                inFlightDownloads.remove(resolved, existing)
            }
            lateinit var candidate: Deferred<ByteArray?>
            candidate = fetchScope.async(start = CoroutineStart.LAZY) {
                try {
                    if (!skipDiskCache) {
                        readDiskCache(resolved)?.let { diskBytes ->
                            if (isStandardImageHeader(diskBytes)) return@async diskBytes
                            runCatching { cacheFileFor(resolved)?.delete() }
                        }
                    }
                    val rawBytes = if (offlinePaused || AuraApiClient.offlineOnlyMode) {
                        return@async null
                    } else {
                        networkFetchSemaphore.withPermit {
                            downloadWithFallback(resolved, refererBase)
                        }
                    } ?: return@async null
                    val decrypted = decryptCoverBytes(rawBytes)
                    val bytesToUse = if (isStandardImageHeader(decrypted)) decrypted else rawBytes
                    if (!isValidDecodableImageBytes(bytesToUse)) return@async null
                    // Persist off the critical UI return path so thumbnails render immediately once decoded
                    diskWriteScope.launch {
                        writeDiskCache(resolved, bytesToUse)
                    }
                    bytesToUse
                } catch (ce: CancellationException) {
                    throw ce
                } catch (_: Exception) {
                    null
                } finally {
                    inFlightDownloads.remove(resolved, candidate)
                }
            }
            val raced = inFlightDownloads.putIfAbsent(resolved, candidate)
            if (raced == null) {
                candidate.invokeOnCompletion { inFlightDownloads.remove(resolved, candidate) }
                candidate.start()
                return candidate.await()
            } else {
                candidate.cancel()
                if (!raced.isCompleted && !raced.isCancelled) {
                    raced.start()
                    return raced.await()
                }
                inFlightDownloads.remove(resolved, raced)
            }
        }
    }

    /**
     * Proactively warms visible and upcoming cover thumbnails into RAM/disk cache off the UI thread
     * so scrolling across Home, Discover, Categories, and Search displays crisp art immediately.
     */
    fun prefetchCovers(
        urls: List<String>,
        requestedMaxDimPx: Int = 360,
        refererBase: String = AuraApiClient.currentBase
    ) {
        if (urls.isEmpty() || offlinePaused || AuraApiClient.offlineOnlyMode) return
        val budget = DeviceMemoryProfile.current()
        val limit = if (budget.isLowRamDevice) 4 else 8
        val targets = urls
            .asSequence()
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .distinct()
            .filter { getCachedBitmap(it) == null }
            .take(limit)
            .toList()
        if (targets.isEmpty()) return
        targets.forEach { coverUrl ->
            fetchScope.launch {
                runCatching {
                    fetchAndDecodeBitmap(
                        url = coverUrl,
                        refererBase = refererBase,
                        requestedMaxDimPx = requestedMaxDimPx
                    )
                }
            }
        }
    }

    internal fun maxDiskCacheBytesForTesting(): Long = maxDiskCacheBytes

    internal fun putInMemoryCache(key: String, bitmap: Bitmap) {
        if (bitmap.isRecycled) return
        synchronized(cacheLock) {
            val existing = bitmapCache.get(key)?.takeUnless { it.isRecycled }
            if (existing != null &&
                maxOf(existing.width, existing.height) > maxOf(bitmap.width, bitmap.height)
            ) {
                // Keep the higher-resolution decoded cover so a trailing thumbnail decode never downgrades it
                fastBitmapIndex[key] = existing
                return
            }
            fastBitmapIndex[key] = bitmap
            bitmapCache.put(key, bitmap)
        }
    }

    private suspend fun downloadWithFallback(resolvedUrl: String, refererBase: String): ByteArray? {
        val candidateUrls = buildCandidateCoverUrls(resolvedUrl)
        val refHost = runCatching { URI(refererBase).host?.lowercase(Locale.ROOT)?.removePrefix("www.") }.getOrNull().orEmpty()
        for (targetUrl in candidateUrls) {
            currentCoroutineContext().ensureActive()
            val targetParsed = runCatching { URI(targetUrl) }.getOrNull()
            val targetHost = targetParsed?.host?.lowercase(Locale.ROOT)?.removePrefix("www.").orEmpty()
            val targetOrigin = if (targetParsed?.scheme != null && targetParsed.host != null) {
                "${targetParsed.scheme}://${targetParsed.host}"
            } else null

            val firstAttempt = if (refHost.isNotEmpty() && targetHost != refHost) {
                // External or alternate mirror CDN: try no referer / target origin before active line referer
                downloadBytes(targetUrl, null)
                    ?: (targetOrigin?.let { downloadBytes(targetUrl, it) })
                    ?: downloadBytes(targetUrl, refererBase)
            } else {
                downloadBytes(targetUrl, refererBase)
                    ?: downloadBytes(targetUrl, null)
            }
            if (firstAttempt != null && firstAttempt.size >= 32) return firstAttempt
        }
        // Single transient backoff retry on primary URL if startup burst saturated the CDN
        if (currentCoroutineContext().isActive) {
            delay(300L)
            val retryBytes = downloadBytes(resolvedUrl, refererBase) ?: downloadBytes(resolvedUrl, null)
            if (retryBytes != null && retryBytes.size >= 32) return retryBytes
        }
        return null
    }

    private fun buildCandidateCoverUrls(resolvedUrl: String): List<String> {
        val out = linkedSetOf(resolvedUrl)
        val parsed = runCatching { URI(resolvedUrl) }.getOrNull() ?: return out.toList()
        val host = parsed.host?.lowercase(Locale.ROOT).orEmpty()
        val hostNoWww = host.removePrefix("www.")
        val path = parsed.rawPath.orEmpty() + (parsed.rawQuery?.let { "?$it" }.orEmpty())
        if (path.isBlank()) return out.toList()

        val activeHost = runCatching { URI(AuraApiClient.currentBase).host?.lowercase(Locale.ROOT) }.getOrNull()
        val lineHosts = AuraApiClient.availableLines()
            .mapNotNull { runCatching { URI(it.url).host?.lowercase(Locale.ROOT) }.getOrNull() }
            .distinct()
        val normalizedLineHosts = lineHosts.map { it.removePrefix("www.") }.toSet()
        val knownRootPrefix = AuraSecurityGuard.resolveUpstreamHost1()
            .lowercase(Locale.ROOT)
            .removePrefix("www.")
            .substringBefore('.')
        val isKnownSiteHost = hostNoWww in normalizedLineHosts ||
            (knownRootPrefix.length >= 4 && hostNoWww.contains(knownRootPrefix))
        if (isKnownSiteHost) {
            val orderedAlternates = buildList {
                if (!activeHost.isNullOrBlank()) add(activeHost)
                addAll(lineHosts)
            }.distinct()
                .filter { it != host && it.removePrefix("www.") != hostNoWww }
                .take(3)
            orderedAlternates.forEach { altHost ->
                out.add("https://$altHost$path")
            }
        }
        return out.toList()
    }

    internal const val DEFAULT_FAILED_URL_COOLDOWN_MS = 12_000L

    internal fun isUrlCoolingDown(
        url: String,
        nowMs: Long = System.currentTimeMillis(),
        maxCooldownMs: Long = DEFAULT_FAILED_URL_COOLDOWN_MS
    ): Boolean {
        val blockedUntil = failedUrlUntilMs[url] ?: return false
        val remaining = blockedUntil - nowMs
        if (remaining in 1L..maxCooldownMs) {
            return true
        }
        // Expired or invalid due to backward wall-clock jump: self-heal immediately
        failedUrlUntilMs.remove(url, blockedUntil)
        return false
    }

    internal fun recordFailedUrlCooldown(
        url: String,
        nowMs: Long = System.currentTimeMillis(),
        cooldownMs: Long = DEFAULT_FAILED_URL_COOLDOWN_MS
    ) {
        failedUrlUntilMs[url] = nowMs + cooldownMs
        if (failedUrlUntilMs.size > MAX_FAILED_COOLDOWN_ENTRIES) {
            failedUrlUntilMs.entries.removeIf { it.value <= nowMs || (it.value - nowMs) > cooldownMs }
            if (failedUrlUntilMs.size > MAX_FAILED_COOLDOWN_ENTRIES) {
                val overflow = failedUrlUntilMs.size - MAX_FAILED_COOLDOWN_ENTRIES
                failedUrlUntilMs.entries
                    .sortedBy { it.value }
                    .take(overflow)
                    .forEach { failedUrlUntilMs.remove(it.key, it.value) }
            }
        }
    }

    internal fun failedUrlCooldownCountForTesting(): Int = failedUrlUntilMs.size

    private suspend fun downloadBytes(url: String, refererBase: String?): ByteArray? {
        val client = getSharedCoverClient()
        val builder = Request.Builder()
            .url(url)
            .header("User-Agent", USER_AGENT)
            .header("Accept", "image/avif,image/webp,image/apng,image/*,*/*;q=0.8")
        if (!refererBase.isNullOrBlank()) {
            val cleanRef = refererBase.trimEnd('/')
            builder.header("Referer", "$cleanRef/")
            builder.header("Origin", cleanRef)
        }
        val call = client.newCall(builder.build())
        val cancelHandle = currentCoroutineContext()[Job]?.invokeOnCompletion { cause ->
            if (cause != null) {
                call.cancel()
            }
        }
        return try {
            currentCoroutineContext().ensureActive()
            call.execute().use { resp ->
                if (!resp.isSuccessful) return null
                val body = resp.body ?: return null
                val maxCoverBytes = 8 * 1024 * 1024
                val contentLength = body.contentLength()
                if (contentLength > maxCoverBytes) return null
                val initialCap = if (contentLength in 64L..maxCoverBytes.toLong()) contentLength.toInt() else 16 * 1024
                val out = java.io.ByteArrayOutputStream(initialCap)
                val buf = ByteArray(8192)
                var total = 0
                body.byteStream().use { ins ->
                    while (true) {
                        val n = ins.read(buf)
                        if (n < 0) break
                        if (n == 0) continue
                        total += n
                        if (total > maxCoverBytes) return null
                        out.write(buf, 0, n)
                    }
                }
                val bytes = out.toByteArray()
                // Guard against HTML error pages returned with 200 OK
                if (bytes.size >= 15) {
                    val head = String(bytes, 0, minOf(bytes.size, 32), Charsets.US_ASCII).trimStart().lowercase(Locale.ROOT)
                    if (head.startsWith("<!doctype") || head.startsWith("<html")) return null
                }
                bytes
            }
        } catch (ce: CancellationException) {
            call.cancel()
            throw ce
        } catch (_: Exception) {
            currentCoroutineContext().ensureActive()
            null
        } finally {
            cancelHandle?.dispose()
        }
    }

    private fun cacheFileFor(url: String): File? {
        val dir = diskCacheDir ?: return null
        val digest = sha256Local.get() ?: MessageDigest.getInstance("SHA-256").also {
            sha256Local.set(it)
        }
        digest.reset()
        val bytes = digest.digest(url.toByteArray(Charsets.UTF_8))
        val hex = CharArray(24)
        for (i in 0 until 12) {
            val v = bytes[i].toInt() and 0xFF
            hex[i * 2] = HEX_CHARS[v ushr 4]
            hex[i * 2 + 1] = HEX_CHARS[v and 0x0F]
        }
        return File(dir, "${String(hex)}.img")
    }

    private fun readDiskCache(url: String): ByteArray? {
        val file = cacheFileFor(url) ?: return null
        if (!file.exists() || !file.isFile || file.length() <= 32L) return null
        return runCatching {
            val now = System.currentTimeMillis()
            if (now - file.lastModified() > 600_000L) {
                file.setLastModified(now)
            }
            file.readBytes()
        }.getOrNull()
    }

    private fun writeDiskCache(url: String, bytes: ByteArray) {
        if (bytes.size < 32 || bytes.size > 4 * 1024 * 1024) return
        val dir = diskCacheDir ?: return
        val freeBytes = AuraRepository.queryAllocatableFreeBytesOrNull(null, dir)
        if (freeBytes != null && freeBytes < AuraRepository.MIN_FREE_STORAGE_RESERVE_BYTES) return
        val file = cacheFileFor(url) ?: return
        runCatching {
            val writeSeq = diskWriteCounter.incrementAndGet()
            val tmp = File(dir, "${file.name}.$writeSeq.tmp")
            try {
                tmp.writeBytes(bytes)
                if (!tmp.renameTo(file)) {
                    if (file.exists()) file.delete()
                    if (!tmp.renameTo(file)) {
                        file.writeBytes(bytes)
                        tmp.delete()
                    }
                }
            } catch (t: Throwable) {
                tmp.delete()
                throw t
            }
            if (writeSeq % 12 == 0) {
                pruneDiskCacheIfNeeded(dir)
            }
        }
    }

    internal fun pruneDiskCacheIfNeeded(dir: File, nowMs: Long = System.currentTimeMillis()) {
        val entries = dir.listFiles() ?: return
        // Clean up orphaned temporary write files left behind if the process exited mid-write
        entries.forEach { f ->
            if (f.isFile && f.name.endsWith(".tmp")) {
                val ageMs = nowMs - f.lastModified()
                if (ageMs >= STALE_TEMP_FILE_AGE_MS || ageMs < -STALE_TEMP_FILE_AGE_MS) {
                    runCatching { f.delete() }
                }
            }
        }
        val files = entries.filter { it.isFile && it.name.endsWith(".img") }
        var total = files.sumOf { it.length() }
        if (total <= maxDiskCacheBytes) return
        val target = (maxDiskCacheBytes * 0.75).toLong()
        for (f in files.sortedBy { it.lastModified() }) {
            if (total <= target) break
            val len = f.length()
            if (f.delete()) {
                total -= len
            }
        }
    }

    private fun decodeScaledBitmap(bytes: ByteArray, maxDimension: Int): Bitmap? {
        if (bytes.isEmpty()) return null
        return try {
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
            if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
            var sampleSize = 1
            val maxSide = maxOf(bounds.outWidth, bounds.outHeight)
            if (maxSide > maxDimension) {
                while ((maxSide / sampleSize) > maxDimension) {
                    sampleSize *= 2
                }
            }
            val isOpaqueJpeg = bounds.outMimeType.equals("image/jpeg", ignoreCase = true) ||
                bounds.outMimeType.equals("image/jpg", ignoreCase = true)
            val rgbOpts = BitmapFactory.Options().apply {
                inSampleSize = sampleSize
                inPreferredConfig = if (isOpaqueJpeg) Bitmap.Config.RGB_565 else Bitmap.Config.ARGB_8888
            }
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size, rgbOpts)?.takeUnless { it.isRecycled }
                ?: BitmapFactory.decodeByteArray(
                    bytes,
                    0,
                    bytes.size,
                    BitmapFactory.Options().apply { inSampleSize = sampleSize }
                )?.takeUnless { it.isRecycled }
        } catch (_: OutOfMemoryError) {
            trimCache(0.25f)
            null
        } catch (_: Throwable) {
            null
        }
    }

    fun clearMemoryCache(): Int {
        val count: Int
        synchronized(cacheLock) {
            count = bitmapCache.putCount()
            bitmapCache.evictAll()
            fastBitmapIndex.clear()
            lastLruPromoteMs.clear()
        }
        return count
    }
    fun isPlainImageHeader(bytes: ByteArray): Boolean = isStandardImageHeader(bytes)
    fun decryptIfNeeded(raw: ByteArray): ByteArray = decryptCoverBytes(raw)
    suspend fun loadBitmap(
        url: String,
        requestedMaxDimPx: Int = maxDecodeDimensionPx,
        bypassCooldown: Boolean = false
    ): Bitmap? = fetchAndDecodeBitmap(
        url = url,
        requestedMaxDimPx = requestedMaxDimPx,
        bypassCooldown = bypassCooldown
    )

    private fun readLocalFileBytes(fileUrl: String): ByteArray? {
        val localFile = AuraRepository.resolveLocalFile(fileUrl) ?: File(fileUrl.removePrefix("file://"))
        if (!localFile.isFile || localFile.length() <= 32L || localFile.length() > 8L * 1024L * 1024L) {
            return null
        }
        return runCatching { localFile.readBytes() }.getOrNull()
    }

    /**
     * Returns decrypted cover bytes from local disk cache (or downloads if allowed) so
     * OfflineMediaPipeline can store permanent offline copies inside filesDir/offline_media/covers/.
     */
    suspend fun exportDecryptedCoverBytes(
        url: String,
        allowNetwork: Boolean = true,
        refererBase: String = AuraApiClient.currentBase
    ): ByteArray? {
        val resolved = AuraApiClient.resolveMediaUrl(url)
        if (resolved.isBlank()) return null
        if (resolved.startsWith("file://", ignoreCase = true)) {
            return readLocalFileBytes(resolved)
        }
        if (resolved.startsWith("data:image/", ignoreCase = true)) {
            val b64 = resolved.substringAfter("base64,", "")
            return if (b64.isBlank()) null else decodeBase64Compat(b64)
        }
        if (!resolved.startsWith("http")) return null
        readDiskCache(resolved)?.let { return it }
        if (!allowNetwork) return null
        return fetchAndDecryptBytesCoalesced(resolved, refererBase)
    }

    suspend fun loadBitmapFromCacheOnly(
        url: String,
        requestedMaxDimPx: Int = maxDecodeDimensionPx
    ): Bitmap? {
        val resolved = AuraApiClient.resolveMediaUrl(url)
        if (resolved.isBlank()) return null
        val targetDim = requestedMaxDimPx.coerceIn(120, maxDecodeDimensionPx)
        getCachedBitmap(resolved)?.let { return it }
        return withContext(fetchDispatcher) {
            if (resolved.startsWith("file://", ignoreCase = true)) {
                val localBytes = readLocalFileBytes(resolved) ?: return@withContext null
                val plain = if (isStandardImageHeader(localBytes)) localBytes else decryptCoverBytes(localBytes)
                val bitmap = decodeSemaphore.withPermit {
                    decodeScaledBitmap(plain, targetDim)
                        ?: if (plain !== localBytes) decodeScaledBitmap(localBytes, targetDim) else null
                } ?: return@withContext null
                putInMemoryCache(resolved, bitmap)
                return@withContext bitmap
            }
            if (resolved.startsWith("data:image/", ignoreCase = true)) {
                val b64 = resolved.substringAfter("base64,", "")
                if (b64.isBlank()) return@withContext null
                val decodedBytes = decodeBase64Compat(b64) ?: return@withContext null
                val bitmap = decodeSemaphore.withPermit { decodeScaledBitmap(decodedBytes, targetDim) }
                    ?: return@withContext null
                putInMemoryCache(resolved, bitmap)
                return@withContext bitmap
            }
            val diskBytes = readDiskCache(resolved) ?: return@withContext null
            val decoded = decodeSemaphore.withPermit {
                decodeScaledBitmap(diskBytes, targetDim)
            }
            if (decoded != null) {
                putInMemoryCache(resolved, decoded)
            }
            decoded
        }
    }
}
