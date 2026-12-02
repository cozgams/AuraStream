package com.aurastream.app.data

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.LruCache
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import okhttp3.Request
import java.io.File
import java.net.URI
import java.security.MessageDigest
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

    private val IMG_KEY = "f5d965df75336270".toByteArray(Charsets.UTF_8)
    private val IMG_IV = "97b60394abc2fbe1".toByteArray(Charsets.UTF_8)

    private const val USER_AGENT =
        "Mozilla/5.0 (Linux; Android 15; Pixel 9) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Mobile Safari/537.36"

    @Volatile
    private var maxDecodeDimensionPx: Int = 640

    @Volatile
    private var diskCacheDir: File? = null

    @Volatile
    private var maxDiskCacheBytes: Long = 24L * 1024L * 1024L

    @OptIn(ExperimentalCoroutinesApi::class)
    private val fetchDispatcher = Dispatchers.IO.limitedParallelism(6)
    private val fetchScope = CoroutineScope(SupervisorJob() + fetchDispatcher)
    private val decodeSemaphore = Semaphore(permits = 4)
    private val sha256Local = ThreadLocal<MessageDigest>()
    private val HEX_CHARS = "0123456789abcdef".toCharArray()
    private val cacheLock = Any()
    private var bitmapCache: LruCache<String, Bitmap> = createLruCache(12 * 1024 * 1024)
    private val inFlight = ConcurrentHashMap<String, Deferred<Bitmap?>>()
    private val failedUrlUntilMs = ConcurrentHashMap<String, Long>()
    private val diskWriteCounter = java.util.concurrent.atomic.AtomicInteger(0)

    @Volatile
    private var cachedProxySignature: String = ""

    @Volatile
    private var sharedCoverClient: okhttp3.OkHttpClient? = null

    private fun getSharedCoverClient(): okhttp3.OkHttpClient {
        val signature = "${AuraApiClient.proxyMode.name}|${AuraApiClient.customProxyUrl}|${AuraApiClient.wifiTurboMode}"
        val existing = sharedCoverClient
        if (existing != null && cachedProxySignature == signature) return existing
        return synchronized(this) {
            val recheck = sharedCoverClient
            if (recheck != null && cachedProxySignature == signature) {
                recheck
            } else {
                AuraApiClient.buildHttpClient(10L).also {
                    sharedCoverClient = it
                    cachedProxySignature = signature
                }
            }
        }
    }

    private fun createLruCache(maxBytes: Int): LruCache<String, Bitmap> {
        return object : LruCache<String, Bitmap>(maxBytes.coerceAtLeast(4 * 1024 * 1024)) {
            override fun sizeOf(key: String, value: Bitmap): Int {
                return value.allocationByteCount.coerceAtLeast(1024)
            }
        }
    }

    fun configureForMemory(budget: MemoryBudget, cacheRootDir: File? = null) {
        maxDecodeDimensionPx = budget.coverMaxDimensionPx
        maxDiskCacheBytes = if (budget.isLowRamDevice) 12L * 1024L * 1024L else 28L * 1024L * 1024L
        if (cacheRootDir != null) {
            val dir = File(cacheRootDir, "aura_cover_cache")
            if (!dir.exists()) runCatching { dir.mkdirs() }
            if (dir.isDirectory) {
                diskCacheDir = dir
            }
        }
        synchronized(cacheLock) {
            if (bitmapCache.maxSize() != budget.coverCacheBytes) {
                bitmapCache.evictAll()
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
        return synchronized(cacheLock) { bitmapCache.get(resolved) }
    }

    fun clearFailedUrls() {
        failedUrlUntilMs.clear()
    }

    fun clearCache(): Int {
        val count: Int
        synchronized(cacheLock) {
            count = bitmapCache.putCount()
            bitmapCache.evictAll()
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
        return false
    }

    fun decryptCoverBytes(raw: ByteArray): ByteArray {
        if (raw.isEmpty() || isStandardImageHeader(raw)) return raw
        val pkcs5Result = try {
            val cipher = Cipher.getInstance("AES/CBC/PKCS5Padding")
            cipher.init(Cipher.DECRYPT_MODE, SecretKeySpec(IMG_KEY, "AES"), IvParameterSpec(IMG_IV))
            cipher.doFinal(raw)
        } catch (_: Exception) {
            null
        }
        if (pkcs5Result != null && isStandardImageHeader(pkcs5Result)) {
            return pkcs5Result
        }
        val noPadResult = try {
            if (raw.size % 16 != 0) null
            else {
                val cipher = Cipher.getInstance("AES/CBC/NoPadding")
                cipher.init(Cipher.DECRYPT_MODE, SecretKeySpec(IMG_KEY, "AES"), IvParameterSpec(IMG_IV))
                stripPkcs7Padding(cipher.doFinal(raw))
            }
        } catch (_: Exception) {
            null
        }
        if (noPadResult != null && isStandardImageHeader(noPadResult)) {
            return noPadResult
        }
        return pkcs5Result ?: noPadResult ?: raw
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
        requestedMaxDimPx: Int = maxDecodeDimensionPx
    ): Bitmap? {
        val resolved = AuraApiClient.resolveMediaUrl(url)
        if (resolved.isBlank() || !resolved.startsWith("http")) return null
        val targetDim = requestedMaxDimPx.coerceIn(120, maxDecodeDimensionPx)
        val cached = getCachedBitmap(resolved)
        if (cached != null) {
            val cachedMaxSide = maxOf(cached.width, cached.height)
            if (targetDim <= 240 || cachedMaxSide * 2 >= targetDim) {
                return cached
            }
            // Only re-decode if disk bytes exist; otherwise keep cached to avoid redundant network hits on tiny images
            val diskBytes = readDiskCache(resolved)
            if (diskBytes != null) {
                val upgraded = decodeScaledBitmap(diskBytes, targetDim)
                if (upgraded != null && maxOf(upgraded.width, upgraded.height) > cachedMaxSide) {
                    putInMemoryCache(resolved, upgraded)
                    return upgraded
                }
            }
            return cached
        }

        val existingDeferred = inFlight[resolved]
        if (existingDeferred != null && !existingDeferred.isCancelled) {
            return existingDeferred.await()
        }

        // Run shared decode/download on a supervised scope so scrolling one card off-screen
        // never cancels cover loading for other visible cards awaiting the same URL.
        val candidate = fetchScope.async(start = CoroutineStart.LAZY) {
            decodeSemaphore.withPermit {
                try {
                    // 1. Fast local disk cache hit
                    readDiskCache(resolved)?.let { diskBytes ->
                        val decoded = decodeScaledBitmap(diskBytes, targetDim)
                        if (decoded != null) {
                            putInMemoryCache(resolved, decoded)
                            return@async decoded
                        }
                    }

                    // Skip repeating failing HTTP mirror probes for 45 seconds during rapid scrolling
                    val now = System.currentTimeMillis()
                    val blockedUntil = failedUrlUntilMs[resolved] ?: 0L
                    if (blockedUntil > now) {
                        return@async null
                    }

                    // 2. Network download with smart referer & mirror host failover
                    val rawBytes = downloadWithFallback(resolved, refererBase)
                    if (rawBytes == null) {
                        failedUrlUntilMs[resolved] = now + 45_000L
                        return@async null
                    }
                    val plain = decryptCoverBytes(rawBytes)
                    val bitmap = decodeScaledBitmap(plain, targetDim)
                        ?: if (plain !== rawBytes) decodeScaledBitmap(rawBytes, targetDim) else null

                    if (bitmap != null) {
                        failedUrlUntilMs.remove(resolved)
                        putInMemoryCache(resolved, bitmap)
                        val bytesToStore = if (isStandardImageHeader(plain)) plain else rawBytes
                        writeDiskCache(resolved, bytesToStore)
                    } else {
                        failedUrlUntilMs[resolved] = now + 45_000L
                    }
                    bitmap
                } catch (_: Exception) {
                    null
                }
            }
        }

        val activeDeferred = inFlight.putIfAbsent(resolved, candidate) ?: candidate
        if (activeDeferred === candidate) {
            candidate.invokeOnCompletion {
                inFlight.remove(resolved, candidate)
            }
            candidate.start()
        } else {
            candidate.cancel()
        }
        return activeDeferred.await()
    }

    private fun putInMemoryCache(key: String, bitmap: Bitmap) {
        synchronized(cacheLock) {
            bitmapCache.put(key, bitmap)
        }
    }

    private fun downloadWithFallback(resolvedUrl: String, refererBase: String): ByteArray? {
        val candidateUrls = buildCandidateCoverUrls(resolvedUrl)
        for (targetUrl in candidateUrls) {
            val withRef = downloadBytes(targetUrl, refererBase)
            if (withRef != null && withRef.size >= 32) return withRef

            val withoutRef = downloadBytes(targetUrl, null)
            if (withoutRef != null && withoutRef.size >= 32) return withoutRef
        }
        return null
    }

    private fun buildCandidateCoverUrls(resolvedUrl: String): List<String> {
        val out = linkedSetOf(resolvedUrl)
        val parsed = runCatching { URI(resolvedUrl) }.getOrNull() ?: return out.toList()
        val host = parsed.host?.lowercase().orEmpty()
        val path = parsed.rawPath.orEmpty() + (parsed.rawQuery?.let { "?$it" }.orEmpty())
        val mirrorHosts = AuraApiClient.availableLines()
            .mapNotNull { runCatching { URI(it.url).host?.lowercase() }.getOrNull() }
            .distinct()
        if (host in mirrorHosts && path.isNotBlank()) {
            mirrorHosts.filter { it != host }.take(2).forEach { altHost ->
                out.add("https://$altHost$path")
            }
        }
        return out.toList()
    }

    private fun downloadBytes(url: String, refererBase: String?): ByteArray? {
        return try {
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
            client.newCall(builder.build()).execute().use { resp ->
                if (!resp.isSuccessful) return null
                val bytes = resp.body?.bytes() ?: return null
                // Guard against HTML error pages returned with 200 OK
                if (bytes.size >= 15) {
                    val head = String(bytes, 0, minOf(bytes.size, 32), Charsets.US_ASCII).trimStart().lowercase()
                    if (head.startsWith("<!doctype") || head.startsWith("<html")) return null
                }
                bytes
            }
        } catch (_: Exception) {
            null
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
        val file = cacheFileFor(url) ?: return
        runCatching {
            val writeSeq = diskWriteCounter.incrementAndGet()
            val tmp = File(dir, "${file.name}.$writeSeq.tmp")
            try {
                tmp.writeBytes(bytes)
                if (file.exists()) file.delete()
                if (!tmp.renameTo(file)) {
                    file.writeBytes(bytes)
                    tmp.delete()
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

    private fun pruneDiskCacheIfNeeded(dir: File) {
        val files = dir.listFiles()?.filter { it.isFile } ?: return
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
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size, rgbOpts)
                ?: BitmapFactory.decodeByteArray(
                    bytes,
                    0,
                    bytes.size,
                    BitmapFactory.Options().apply { inSampleSize = sampleSize }
                )
        } catch (_: OutOfMemoryError) {
            trimCache(0.25f)
            null
        }
    }

    fun clearMemoryCache(): Int {
        val count: Int
        synchronized(cacheLock) {
            count = bitmapCache.putCount()
            bitmapCache.evictAll()
        }
        return count
    }
    fun isPlainImageHeader(bytes: ByteArray): Boolean = isStandardImageHeader(bytes)
    fun decryptIfNeeded(raw: ByteArray): ByteArray = decryptCoverBytes(raw)
    suspend fun loadBitmap(
        url: String,
        requestedMaxDimPx: Int = maxDecodeDimensionPx
    ): Bitmap? = fetchAndDecodeBitmap(url, requestedMaxDimPx = requestedMaxDimPx)
}
