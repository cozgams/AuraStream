package com.aurastream.app.data

import android.content.Context
import android.os.Process
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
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
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.Request
import okhttp3.ResponseBody
import java.io.BufferedOutputStream
import java.io.File
import java.io.FileOutputStream
import java.net.URI
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

/**
 * Offline episode MP4 (single & parallel HTTP Range) and HLS (.m3u8 + AES key + EXT-X-MAP + segments)
 * downloader engine extracted from AuraApiClient for modularity and maintainability.
 * This App Created by AAA. All rights reserved.
 */
private val HLS_DOWNLOAD_URI_ATTR_REGEX = Regex("""URI=(?:"([^"]+)"|'([^']+)'|([^,\s]+))""", RegexOption.IGNORE_CASE)
private val HLS_DOWNLOAD_BYTERANGE_ATTR_REGEX = Regex(""",?\s*BYTERANGE=["']([^"']+)["']""", RegexOption.IGNORE_CASE)
private val HLS_DOWNLOAD_BANDWIDTH_REGEX = Regex("""(?<![A-Z-])BANDWIDTH=(\d+)""", RegexOption.IGNORE_CASE)
private val episodeDirMutexStripes: Array<Mutex> = Array(32) { Mutex() }
private fun episodeDirMutexFor(dirLockKey: String): Mutex =
    episodeDirMutexStripes[(dirLockKey.hashCode() and 0x7FFFFFFF) % episodeDirMutexStripes.size]
private const val MAX_HLS_PLAYLIST_BYTES = 4L * 1024L * 1024L

private fun readBoundedBytes(body: ResponseBody, maxBytes: Long = MAX_HLS_PLAYLIST_BYTES): ByteArray {
    val contentLen = body.contentLength()
    if (contentLen > maxBytes) {
        throw java.io.IOException("HLS playlist exceeds ${maxBytes / (1024L * 1024L)} MB limit")
    }
    val out = java.io.ByteArrayOutputStream(minOf(maxBytes, maxOf(contentLen, 16L * 1024L)).toInt())
    val buf = ByteArray(16 * 1024)
    var total = 0L
    body.byteStream().use { ins ->
        while (true) {
            val read = ins.read(buf)
            if (read == -1) break
            total += read
            if (total > maxBytes) {
                throw java.io.IOException("HLS playlist exceeds ${maxBytes / (1024L * 1024L)} MB limit")
            }
            out.write(buf, 0, read)
        }
    }
    return out.toByteArray()
}

internal fun resolveHlsRelativeUrl(baseUrl: String, ref: String): String {
    val clean = ref.trim()
    if (clean.isEmpty()) return ""
    return EpisodePrebufferManager.resolveUrl(baseUrl, clean).ifBlank { clean }
}

@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
internal fun resolveByteRangeSlicePlan(
    httpCode: Int,
    byteRange: Pair<Long, Long>?,
    contentRangeHeader: String?
): Pair<Long, Long>? {
    if (byteRange == null) return null
    val start = byteRange.first.coerceAtLeast(0L)
    if (byteRange.second < start) {
        throw java.io.IOException("Invalid byte range $start-${byteRange.second}")
    }
    val expectedLen = if (byteRange.second - start == Long.MAX_VALUE) {
        Long.MAX_VALUE
    } else {
        byteRange.second - start + 1L
    }
    return when (httpCode) {
        200 -> start to expectedLen
        206 -> {
            val serverStart = AuraOkHttpDataSource.parseContentRangeStartOffset(contentRangeHeader)
            when {
                serverStart > start -> throw java.io.IOException(
                    "Unexpected Content-Range start $serverStart for requested byte range $start"
                )
                serverStart in 0L until start -> (start - serverStart) to expectedLen
                else -> 0L to expectedLen
            }
        }
        else -> null
    }
}

internal suspend fun AuraApiClient.downloadEpisodeMediaImpl(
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
    val dirLockKey = runCatching { targetDir.canonicalPath }.getOrElse { targetDir.absolutePath }
    val dirMutex = episodeDirMutexFor(dirLockKey)
    dirMutex.withLock {
    if (offlineOnlyMode) throw java.io.IOException("Offline-Only Mode is active")
    if (!targetDir.exists()) targetDir.mkdirs()
    val storageCheckIntervalBytes = 2L * 1024L * 1024L
    fun enforceStorageGuard(additionalNeededBytes: Long = 0L) {
        val freeBytes = AuraRepository.queryAllocatableFreeBytesOrNull(appContext, targetDir) ?: return
        val requiredBytes = AuraRepository.MIN_FREE_STORAGE_RESERVE_BYTES + additionalNeededBytes.coerceAtLeast(0L)
        if (freeBytes < requiredBytes) {
            throw StorageFullException(
                freeBytes = freeBytes,
                requiredBytes = requiredBytes,
                message = "Storage full (${formatBytes(freeBytes)} free) — free up space to continue downloading"
            )
        }
    }
    fun rethrowIfStorageFull(e: Exception) {
        if (e is StorageFullException) throw e
        if (AuraRepository.isStorageFullException(e)) {
            val freeBytes = AuraRepository.queryAllocatableFreeBytesOrNull(appContext, targetDir) ?: 0L
            throw StorageFullException(
                freeBytes = freeBytes,
                requiredBytes = AuraRepository.MIN_FREE_STORAGE_RESERVE_BYTES,
                message = "Storage full (${formatBytes(freeBytes)} free) — free up space to continue downloading"
            )
        }
    }
    enforceStorageGuard()
    val isLowRamDevice = DeviceMemoryProfile.current().isLowRamDevice
    val readBufSize = resolveDownloadReadBufferBytes(isLowRamDevice, wifiTurboMode)
    val writeBufSize = resolveDownloadWriteBufferBytes(isLowRamDevice, wifiTurboMode)

    suspend fun <T> executeCancellable(req: Request, block: suspend (okhttp3.Response) -> T): T {
        currentCoroutineContext().ensureActive()
        if (offlineOnlyMode) throw java.io.IOException("Offline-Only Mode is active")
        val (call, response) = run {
            var attempt = 0
            while (true) {
                currentCoroutineContext().ensureActive()
                val activeCall = downloadHttpClient().newCall(req)
                try {
                    val resp = suspendCancellableCoroutine<okhttp3.Response> { cont ->
                        cont.invokeOnCancellation {
                            activeCall.cancel()
                        }
                        activeCall.enqueue(object : okhttp3.Callback {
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
                    return@run activeCall to resp
                } catch (re: java.util.concurrent.RejectedExecutionException) {
                    if (attempt == 0) {
                        attempt++
                        continue
                    }
                    throw java.io.IOException("HTTP dispatcher retired during download", re)
                }
            }
            @Suppress("UNREACHABLE_CODE")
            error("Unreachable")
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
            if (e is kotlinx.coroutines.CancellationException || e is AuraApiClient.DownloadSlotYieldedException) {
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
            .header("User-Agent", AuraApiClient.USER_AGENT)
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
                runCatching { rb.header(k, v) }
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
                    val key = pair.substringBefore('=').lowercase(Locale.ROOT)
                    key.isNotEmpty() && !ephemeralParams.contains(key)
                }
                ?.sorted()
                ?.joinToString("&")
                .orEmpty()
            val normalizedPath = uri.rawPath.orEmpty()
                .split("/")
                .joinToString("/") { seg ->
                    val isHexToken = seg.length >= 16 && seg.all { it in '0'..'9' || it in 'a'..'f' || it in 'A'..'F' }
                    val isUnixTs = seg.length == 10 && seg.all { it.isDigit() } && (seg.startsWith("1") || seg.startsWith("2"))
                    if (isHexToken || isUnixTs) "<sig>" else seg
                }
            buildString {
                append(uri.scheme?.lowercase(Locale.ROOT).orEmpty())
                append("://")
                append(uri.host?.lowercase(Locale.ROOT).orEmpty())
                if (uri.port != -1) append(":${uri.port}")
                append(normalizedPath)
                if (stableQuery.isNotEmpty()) append("?$stableQuery")
            }
        }.getOrElse { rawUrl.substringBefore('?') }
    }

    fun clearHlsArtifacts(dir: File) {
        dir.listFiles()?.forEach { f ->
            val name = f.name
            if (name == "audio" && f.isDirectory) {
                f.deleteRecursively()
            } else if (name == "index.m3u8" || name == "index.m3u8.tmp" ||
                name == "video.m3u8" || name == "video.m3u8.tmp" ||
                name == ".hls_source_sig" ||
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
            throw AuraApiClient.DownloadSlotYieldedException()
        }
        var lastWaitingReason: String? = null
        while (isPaused() || !canUseNetwork()) {
            currentCoroutineContext().ensureActive()
            if (shouldYieldSlot()) {
                throw AuraApiClient.DownloadSlotYieldedException()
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
            throw AuraApiClient.DownloadSlotYieldedException()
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
        val ct = rawContentType.orEmpty().lowercase(Locale.ROOT)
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
                        val bytes = resp.body?.let { readBoundedBytes(it, MAX_HLS_PLAYLIST_BYTES) }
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
                if (e is kotlinx.coroutines.CancellationException || e is AuraApiClient.DownloadSlotYieldedException) throw e
                rethrowIfStorageFull(e)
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
        checkErrorPrefix: Boolean = true,
        requireExactAesKeyBytes: Boolean = false
    ): Pair<Long, Boolean> {
        val expectedRangeLen = byteRange?.let { (it.second - it.first + 1L).coerceAtLeast(1L) }
        if (destFile.exists() && destFile.isFile && destFile.length() > 0L) {
            val rangeMatches = (expectedRangeLen == null || destFile.length() == expectedRangeLen) &&
                (!requireExactAesKeyBytes || destFile.length() == 16L)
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
                        if (isRejectedTextErrorContentType(ct) ||
                            (requireExactAesKeyBytes && ct.orEmpty().lowercase(Locale.ROOT).contains("text/plain"))
                        ) {
                            throw IllegalStateException("Unexpected ${ct.orEmpty()} response while downloading $label")
                        }
                        val body = resp.body
                        if (body != null) {
                            val contentLen = body.contentLength()
                            val expectedBytes = when {
                                expectedRangeLen != null -> expectedRangeLen
                                contentLen > 0L -> contentLen
                                else -> -1L
                            }
                            if (expectedBytes > 0L) {
                                enforceStorageGuard(expectedBytes)
                            }
                            var written = 0L
                            var checkedPrefix = !checkErrorPrefix
                            val maxRangeBytes = resolveByteRangeSlicePlan(
                                httpCode = resp.code,
                                byteRange = byteRange,
                                contentRangeHeader = resp.header("Content-Range")
                            )
                            var bytesSinceNetCheck = 0L
                            var bytesSinceStorageCheck = 0L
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
                                            bytesSinceStorageCheck += r
                                            if (bytesSinceStorageCheck >= storageCheckIntervalBytes) {
                                                bytesSinceStorageCheck = 0L
                                                enforceStorageGuard()
                                            }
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
                                            bytesSinceStorageCheck += r
                                            if (bytesSinceStorageCheck >= storageCheckIntervalBytes) {
                                                bytesSinceStorageCheck = 0L
                                                enforceStorageGuard()
                                            }
                                        }
                                    }
                                }
                                bos.flush()
                            }
                            if (expectedBytes > 0L && written < expectedBytes) {
                                partFile.delete()
                                throw java.io.IOException("Truncated $label ($written / $expectedBytes bytes)")
                            }
                            if (requireExactAesKeyBytes && written != 16L) {
                                partFile.delete()
                                throw IllegalStateException("Invalid AES-128 key length ($written bytes)")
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
                            retryAfterMs = (resp.header("Retry-After")?.trim()?.toLongOrNull() ?: 0L).coerceIn(0L, 60L) * 1000L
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
                if (e is kotlinx.coroutines.CancellationException || e is AuraApiClient.DownloadSlotYieldedException) throw e
                rethrowIfStorageFull(e)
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

    fun resolveRelative(baseUrl: String, ref: String): String =
        resolveHlsRelativeUrl(baseUrl, ref)

    fun orderedVariantEntries(masterUrl: String, masterText: String): List<Pair<String, String?>> {
        val lines = masterText.lines().map { it.trim() }
        val groupRegex = Regex("""AUDIO=(?:"([^"]+)"|'([^']+)'|([^,\s]+))""", RegexOption.IGNORE_CASE)
        val variants = mutableListOf<Triple<Long, String, String?>>()
        var pendingBandwidth = 0L
        var pendingAudioGroup: String? = null
        for (line in lines) {
            if (line.startsWith("#EXT-X-STREAM-INF", ignoreCase = true)) {
                val bwMatch = HLS_DOWNLOAD_BANDWIDTH_REGEX.find(line)
                pendingBandwidth = bwMatch?.groupValues?.get(1)?.toLongOrNull() ?: 0L
                val grpMatch = groupRegex.find(line)
                pendingAudioGroup = grpMatch?.let { m ->
                    (1..3).firstNotNullOfOrNull { idx -> m.groupValues.getOrNull(idx)?.takeIf { it.isNotBlank() } }
                }
            } else if (line.isNotEmpty() && !line.startsWith("#")) {
                val resolved = resolveRelative(masterUrl, line)
                variants.add(Triple(pendingBandwidth, resolved, pendingAudioGroup))
                pendingBandwidth = 0L
                pendingAudioGroup = null
            }
        }
        return variants
            .sortedByDescending { it.first }
            .distinctBy { it.second }
            .map { it.second to it.third }
    }

    fun orderedVariants(masterUrl: String, masterText: String): List<String> =
        orderedVariantEntries(masterUrl, masterText).map { it.first }

    waitIfPaused()
    val started = monotonicMs()
    val lastProgressEmitMs = AtomicLong(started - 1000L)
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
    var isHls = streamUrl.substringBefore('?').substringBefore('#').endsWith(".m3u8", ignoreCase = true)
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

        val streamHost = runCatching { URI(streamUrl.trim()).host?.lowercase(Locale.ROOT).orEmpty() }.getOrDefault("")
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
                            val ct = resp.header("Content-Type").orEmpty().lowercase(Locale.ROOT)
                            if (resp.code == 206 &&
                                !ct.contains("mpegurl") &&
                                !ct.contains("m3u8") &&
                                !isRejectedTextErrorContentType(ct)
                            ) {
                                val probeBuf = ByteArray(64)
                                val probeRead = resp.body?.byteStream()?.use { ins ->
                                    var total = 0
                                    while (total < probeBuf.size) {
                                        val n = ins.read(probeBuf, total, probeBuf.size - total)
                                        if (n <= 0) break
                                        total += n
                                    }
                                    total
                                } ?: 0
                                val probeHead = String(probeBuf, 0, minOf(probeRead, 16), Charsets.UTF_8).trimStart()
                                val looksLikeHlsOrError = probeHead.startsWith("#EXTM3U") ||
                                    isRejectedErrorBytesPrefix(probeBuf, probeRead)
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
                    } catch (ye: AuraApiClient.DownloadSlotYieldedException) {
                        throw ye
                    } catch (_: Exception) {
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
                val remainingParallelBytes = (parallelTotal - initialExistingPartBytes).coerceAtLeast(0L)
                // Always verify disk has room for the episode itself plus safety reserve.
                enforceStorageGuard(remainingParallelBytes)
                // Parallel merge temporarily needs 2x file size (parts + merged episode.mp4.tmp).
                // If storage is tight for 2x merge, gracefully skip parallel mode and use single-stream MP4.
                val freeNow = AuraRepository.queryAllocatableFreeBytesOrNull(appContext, targetDir)
                val canSafelyMergeParallel = freeNow == null ||
                    freeNow >= (AuraRepository.MIN_FREE_STORAGE_RESERVE_BYTES + remainingParallelBytes + parallelTotal)
                if (!canSafelyMergeParallel) {
                    ranges.forEach { it.file.delete() }
                    partsMetaFile.delete()
                }
                if (canSafelyMergeParallel) {
                if (initialExistingPartBytes > 0L) {
                    val resumePct = ((initialExistingPartBytes * 100L) / parallelTotal).toInt().coerceIn(1, 99)
                    onProgress(initialExistingPartBytes, parallelTotal, resumePct, 0L)
                }
                val newlyDownloadedParts = AtomicLong(0L)
                val partProgressEmitMs = AtomicLong(monotonicMs() - 1000L)
                val rejectedByCdn = AtomicBoolean(false)
                val rateLimitedByCdn = AtomicBoolean(false)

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
                        enforceStorageGuard()
                        if (part.file.exists() && part.file.length() > expectedPartLen) {
                            part.file.delete()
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
                                    rateLimitedByCdn.set(true)
                                    throw IllegalStateException("CDN rate-limited parallel range (HTTP ${resp.code})")
                                }
                                if (resp.code != 206) {
                                    // Only permanently disable parallel ranges on genuine range-rejection status codes;
                                    // preserve .part files & host capability across expired signed URLs (401/403/410) and transient 5xx.
                                    if (resp.code == 200 || resp.code == 405 || resp.code == 416 || resp.code == 501) {
                                        rejectedByCdn.set(true)
                                    }
                                    throw IllegalStateException("CDN returned HTTP ${resp.code} on parallel range")
                                }
                                val partContentRange = resp.header("Content-Range")
                                if (!AppUpdater.isMatchingPartialContentRange(partContentRange, rangeFrom)) {
                                    rejectedByCdn.set(true)
                                    throw IllegalStateException("CDN returned mismatched Content-Range for part ${part.index}")
                                }
                                val body = resp.body ?: throw IllegalStateException("Empty body on part ${part.index}")
                                val isAppend = partDone > 0L
                                var bytesSinceNetCheck = 0L
                                var bytesSinceStorageCheck = 0L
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
                                            bytesSinceStorageCheck += r
                                            if (bytesSinceStorageCheck >= storageCheckIntervalBytes) {
                                                bytesSinceStorageCheck = 0L
                                                enforceStorageGuard()
                                            }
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
                            if (e is kotlinx.coroutines.CancellationException || e is AuraApiClient.DownloadSlotYieldedException) throw e
                            rethrowIfStorageFull(e)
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
                                    if (e is kotlinx.coroutines.CancellationException || e is AuraApiClient.DownloadSlotYieldedException) throw e
                                    rethrowIfStorageFull(e)
                                    failedParts.add(part)
                                    waveFailure.compareAndSet(null, e)
                                }
                            }
                        }.awaitAll()
                    }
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
                    if (e is kotlinx.coroutines.CancellationException || e is AuraApiClient.DownloadSlotYieldedException) throw e
                    rethrowIfStorageFull(e)
                    val savedSoFar = totalDownloadedParts.get()
                    if (rateLimitedByCdn.get()) {
                        // Preserve .part files and keep parallel range enabled across transient 429/503 throttling.
                        throw e
                    } else if (rejectedByCdn.get()) {
                        recordParallelRangeDisabledHost(streamHost)
                        ranges.forEach { it.file.delete() }
                        partsMetaFile.delete()
                        false
                    } else {
                        // Preserve partial .part files on expired signed URL (401/403) or transient 5xx so
                        // PlayInfo refresh resumes cleanly instead of discarding downloaded bytes.
                        throw e
                    }
                }

                if (parallelSucceeded && ranges.all { it.file.exists() && it.file.length() == (it.end - it.start + 1L) }) {
                    val headSample = ByteArray(48)
                    val headRead = runCatching { ranges[0].file.inputStream().use { it.read(headSample) } }.getOrDefault(0)
                    if (!isRejectedErrorBytesPrefix(headSample, headRead)) {
                        enforceStorageGuard(parallelTotal)
                        val mergeBuf = ByteArray(256 * 1024)
                        try {
                            BufferedOutputStream(FileOutputStream(tempFile, false), 256 * 1024).use { out ->
                                for (part in ranges) {
                                    part.file.inputStream().use { ins ->
                                        while (true) {
                                            currentCoroutineContext().ensureActive()
                                            val r = ins.read(mergeBuf)
                                            if (r == -1) break
                                            out.write(mergeBuf, 0, r)
                                        }
                                    }
                                }
                                out.flush()
                            }
                        } catch (e: Exception) {
                            tempFile.delete()
                            rethrowIfStorageFull(e)
                            throw e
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
                        recordParallelRangeDisabledHost(streamHost)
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
                    if ((resp.code == 403 || resp.code == 400) && includeOriginHeaders) {
                        includeOriginHeaders = false
                        lastMp4Err = IllegalStateException("HTTP ${resp.code} while downloading stream")
                        shouldRetryImmediately = true
                        return@executeCancellable
                    }
                    // Only reset partial temp file on genuine range rejection (416); NEVER delete on 403
                    // (expired signed URL) so caller's PlayInfo refresh can resume from existingTempBytes.
                    if (resp.code == 416 && existingTempBytes > 0L && !rangeResetUsed) {
                        rangeResetUsed = true
                        tempFile.delete()
                        existingTempBytes = 0L
                        sessionStartBaselineBytes = 0L
                        downloaded = 0L
                        shouldRetryImmediately = true
                        return@executeCancellable
                    }
                    if (!resp.isSuccessful && resp.code != 206) {
                        throw IllegalStateException("HTTP ${resp.code} while downloading stream")
                    }
                    val contentType = resp.header("Content-Type").orEmpty().lowercase(Locale.ROOT)
                    val body = resp.body ?: throw IllegalStateException("Empty response body")
                    if (contentType.contains("mpegurl") || contentType.contains("m3u8")) {
                        sniffedAsHls = true
                        initialPlaylistFinalUrl = resp.request.url.toString()
                        initialPlaylistText = String(readBoundedBytes(body, MAX_HLS_PLAYLIST_BYTES), Charsets.UTF_8)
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
                        if (expectedTotal > 0L) {
                            val remainingNeeded = (expectedTotal - downloaded).coerceAtLeast(0L)
                            enforceStorageGuard(remainingNeeded)
                        } else {
                            enforceStorageGuard()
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
                        var bytesSinceStorageCheck = 0L
                        body.byteStream().use { ins ->
                            var openingBytes: ByteArray? = null
                            var openingLen = 0
                            if (!checkedPrefix) {
                                checkedPrefix = true
                                val probe = ByteArray(64)
                                var pLen = 0
                                while (pLen < probe.size) {
                                    waitIfPausedFast(false)
                                    val r = ins.read(probe, pLen, probe.size - pLen)
                                    if (r == -1) break
                                    pLen += r
                                }
                                if (pLen == 0) {
                                    throw IllegalStateException("Empty stream response body")
                                }
                                val prefix = String(probe, 0, minOf(pLen, 48), Charsets.UTF_8)
                                    .trimStart('\uFEFF', ' ', '\t', '\r', '\n')
                                if (prefix.startsWith("#EXTM3U")) {
                                    sniffedAsHls = true
                                    initialPlaylistFinalUrl = resp.request.url.toString()
                                    val maxPlaylistBytes = MAX_HLS_PLAYLIST_BYTES.toInt()
                                    val out = java.io.ByteArrayOutputStream(minOf(maxPlaylistBytes, maxOf(pLen, 16 * 1024)))
                                    out.write(probe, 0, pLen)
                                    var playlistBytesTotal = pLen
                                    while (playlistBytesTotal < maxPlaylistBytes) {
                                        val n = ins.read(buf, 0, minOf(buf.size, maxPlaylistBytes - playlistBytesTotal))
                                        if (n <= 0) break
                                        out.write(buf, 0, n)
                                        playlistBytesTotal += n
                                    }
                                    initialPlaylistText = String(out.toByteArray(), Charsets.UTF_8)
                                    return@use
                                }
                                if (isRejectedErrorBytesPrefix(probe, pLen)) {
                                    throw IllegalStateException("Upstream returned HTML/JSON error instead of playable video")
                                }
                                openingBytes = probe
                                openingLen = pLen
                            }
                            BufferedOutputStream(FileOutputStream(tempFile, isAppend), writeBufSize).use { fos ->
                                if (openingBytes != null && openingLen > 0) {
                                    fos.write(openingBytes, 0, openingLen)
                                    downloaded += openingLen
                                    bytesSinceNetCheck += openingLen
                                    bytesSinceStorageCheck += openingLen
                                }
                                while (true) {
                                    val checkNet = bytesSinceNetCheck >= 256L * 1024L
                                    if (checkNet) bytesSinceNetCheck = 0L
                                    waitIfPausedFast(checkNet)
                                    val read = ins.read(buf)
                                    if (read == -1) break
                                    fos.write(buf, 0, read)
                                    downloaded += read
                                    bytesSinceNetCheck += read
                                    bytesSinceStorageCheck += read
                                    if (bytesSinceStorageCheck >= storageCheckIntervalBytes) {
                                        bytesSinceStorageCheck = 0L
                                        enforceStorageGuard()
                                    }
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
                                fos.flush()
                            }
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
                if (e is kotlinx.coroutines.CancellationException || e is AuraApiClient.DownloadSlotYieldedException) throw e
                rethrowIfStorageFull(e)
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
    var pendingAudioPlaylistUrl: String? = null
    if (playlistText.contains("#EXT-X-STREAM-INF", ignoreCase = true)) {
        val masterBaseUrl = mediaPlaylistUrl
        val masterRawText = playlistText
        val variantEntries = orderedVariantEntries(masterBaseUrl, masterRawText)
        if (variantEntries.isEmpty()) {
            error("HLS master playlist contained no variant streams")
        }
        val groupIdRegex = Regex("""GROUP-ID=(?:"([^"]+)"|'([^']+)'|([^,\s]+))""", RegexOption.IGNORE_CASE)
        data class AudioRendition(val groupId: String?, val isDefault: Boolean, val uri: String?)
        val audioRenditions = masterRawText.lines()
            .map { it.trim() }
            .filter { it.startsWith("#EXT-X-MEDIA", ignoreCase = true) && it.contains("TYPE=AUDIO", ignoreCase = true) }
            .map { ln ->
                val uriMatch = HLS_DOWNLOAD_URI_ATTR_REGEX.find(ln)
                val rawUri = uriMatch?.let { m ->
                    (1..3).firstNotNullOfOrNull { i -> m.groupValues.getOrNull(i)?.takeIf { it.isNotBlank() } }
                }
                val grpMatch = groupIdRegex.find(ln)
                val groupId = grpMatch?.let { m ->
                    (1..3).firstNotNullOfOrNull { i -> m.groupValues.getOrNull(i)?.takeIf { it.isNotBlank() } }
                }
                val url = rawUri?.let { resolveRelative(masterBaseUrl, it) }
                val isDefault = ln.contains("DEFAULT=YES", ignoreCase = true)
                AudioRendition(groupId = groupId, isDefault = isDefault, uri = url)
            }

        var resolvedVariantText: String? = null
        var resolvedVariantUrl: String? = null
        var resolvedAudioGroupId: String? = null
        var lastVariantErr: Exception? = null
        for ((variantUrl, audioGroupId) in variantEntries) {
            try {
                val (variantBytes, finalVariantUrl) = fetchBytesWithRetry(variantUrl, "media playlist")
                val text = String(variantBytes, Charsets.UTF_8).trimStart('\uFEFF')
                if (text.trimStart().startsWith("#EXTM3U")) {
                    resolvedVariantUrl = finalVariantUrl
                    resolvedVariantText = text
                    resolvedAudioGroupId = audioGroupId
                    break
                }
            } catch (e: Exception) {
                if (e is kotlinx.coroutines.CancellationException || e is AuraApiClient.DownloadSlotYieldedException) throw e
                rethrowIfStorageFull(e)
                lastVariantErr = e
            }
        }
        if (resolvedVariantUrl != null && resolvedVariantText != null) {
            mediaPlaylistUrl = resolvedVariantUrl
            playlistText = resolvedVariantText
            val matchingGroupEntries = if (!resolvedAudioGroupId.isNullOrBlank()) {
                audioRenditions.filter { it.groupId == resolvedAudioGroupId }
            } else {
                audioRenditions
            }
            val chosenRendition = matchingGroupEntries.firstOrNull { it.isDefault } ?: matchingGroupEntries.firstOrNull()
            // Only fetch separate audio playlist when the chosen rendition explicitly declares a URI=.
            val chosenAudioUrl = chosenRendition?.uri
            if (chosenAudioUrl != null && chosenAudioUrl != resolvedVariantUrl) {
                pendingAudioPlaylistUrl = chosenAudioUrl
            }
        } else {
            throw (lastVariantErr ?: IllegalStateException("All ${variantEntries.size} HLS variant playlists failed validation"))
        }
    }

    val lines = playlistText.lines()
    val segmentLines = lines.map { it.trim() }.filter { it.isNotEmpty() && !it.startsWith("#") }
    if (segmentLines.isEmpty()) error("HLS playlist contained no playable media segments")

    val hlsSig = "${normalizeSourceSig(mediaPlaylistUrl)}|segs=${segmentLines.size}|keys=${lines.count { it.trim().startsWith("#EXT-X-KEY") }}|maps=${lines.count { it.trim().startsWith("#EXT-X-MAP") }}|aud=${if (pendingAudioPlaylistUrl != null) 1 else 0}"
    val hlsSigFile = File(targetDir, ".hls_source_sig")
    val hasExistingHlsFiles = targetDir.listFiles()?.any {
        val n = it.name
        n == "index.m3u8" || n == "video.m3u8" || (n == "audio" && it.isDirectory) ||
            n.startsWith("seg_") || n.startsWith("key_") ||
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
    fun extractUriMatch(line: String): Pair<MatchResult, String>? {
        val m = HLS_DOWNLOAD_URI_ATTR_REGEX.find(line) ?: return null
        val uri = (1..3).firstNotNullOfOrNull { idx -> m.groupValues.getOrNull(idx)?.takeIf { it.isNotBlank() } }
            ?: return null
        return m to uri
    }
    val byteRangeAttrRegex = HLS_DOWNLOAD_BYTERANGE_ATTR_REGEX

    data class HlsSegJob(
        val segIndex: Int,
        val url: String,
        val destFile: File,
        val byteRange: Pair<Long, Long>?
    )

    suspend fun materializeHlsTrack(
        trackUrl: String,
        trackText: String,
        trackDir: File,
        manifestFileName: String,
        totalExpectedSegs: Int,
    ): File {
        if (!trackDir.exists()) trackDir.mkdirs()
        val trackLines = trackText.lines()
        val trackSegCount = trackLines.count { val s = it.trim(); s.isNotEmpty() && !s.startsWith("#") }
        if (trackSegCount <= 0) error("HLS playlist contained no playable media segments")
        val lastByteRangeEndByUrl = HashMap<String, Long>()
        var pendingByteRangeRaw: String? = null
        var keyCount = 0
        var mapCount = 0
        var audioMediaCount = 0
        var segCount = 0

        fun parseByteRangeSpec(spec: String, resourceUrl: String): Pair<Long, Long>? {
            val parts = spec.trim().split("@")
            val len = parts.getOrNull(0)?.toLongOrNull() ?: return null
            if (len <= 0L) return null
            val offset = parts.getOrNull(1)?.toLongOrNull() ?: lastByteRangeEndByUrl[resourceUrl] ?: 0L
            if (offset < 0L || offset > Long.MAX_VALUE - len) return null
            val end = offset + len - 1L
            if (end < Long.MAX_VALUE) {
                lastByteRangeEndByUrl[resourceUrl] = end + 1L
            }
            return offset to end
        }

        val rewrittenLines = ArrayList<String>(trackLines.size + 4)
        val segJobs = mutableListOf<HlsSegJob>()
        val hasPlaylistType = trackLines.any { it.trim().startsWith("#EXT-X-PLAYLIST-TYPE", ignoreCase = true) }

        for (rawLine in trackLines) {
            waitIfPaused()
            val trimmed = rawLine.trim()
            if (trimmed == "#EXTM3U") {
                rewrittenLines.add(trimmed)
                if (!hasPlaylistType) {
                    rewrittenLines.add("#EXT-X-PLAYLIST-TYPE:VOD")
                }
                continue
            }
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
                    val keyUrl = resolveRelative(trackUrl, rawKeyUri)
                    val isAes128 = trimmed.contains("METHOD=AES-128", ignoreCase = true)
                    val keyFile = File(trackDir, "key_${keyCount++}.key")
                    val (bytes, fresh) = streamToFileWithRetry(
                        keyUrl,
                        keyFile,
                        "AES key $keyCount",
                        checkErrorPrefix = false,
                        requireExactAesKeyBytes = isAes128
                    )
                    if (isAes128 && (!keyFile.exists() || keyFile.length() != 16L)) {
                        runCatching { keyFile.delete() }
                        throw IllegalStateException("Invalid AES-128 key length")
                    }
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
                    val mapUrl = resolveRelative(trackUrl, rawMapUri)
                    val mapByteRangeSpec = byteRangeAttrRegex.find(trimmed)?.groupValues?.getOrNull(1)
                    val mapRange = mapByteRangeSpec?.let { parseByteRangeSpec(it, mapUrl) }
                    val ext = if (mapUrl.substringBefore('?').endsWith(".mp4", true)) "mp4" else "m4s"
                    val mapFile = File(trackDir, "init_${mapCount++}.$ext")
                    val (bytes, fresh) = streamToFileWithRetry(mapUrl, mapFile, "init segment $mapCount", mapRange)
                    totalDownloaded.addAndGet(bytes)
                    if (fresh) newlyDownloaded.addAndGet(bytes)
                    val cleanedMapLine = trimmed
                        .replace(match.value, """URI="${mapFile.name}"""")
                        .replace(byteRangeAttrRegex, "")
                        .replace(Regex("""#EXT-X-MAP:\s*,""", RegexOption.IGNORE_CASE), "#EXT-X-MAP:")
                    rewrittenLines.add(cleanedMapLine)
                    continue
                }
            }
            if (trimmed.startsWith("#EXT-X-MEDIA", ignoreCase = true)) {
                val extracted = extractUriMatch(trimmed)
                if (extracted != null) {
                    val (match, rawMediaUri) = extracted
                    val mediaUrl = resolveRelative(trackUrl, rawMediaUri)
                    if (mediaUrl.contains(".m3u8", ignoreCase = true)) {
                        continue
                    }
                    val mediaFile = File(trackDir, "media_${audioMediaCount++}.bin")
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
                val segUrl = resolveRelative(trackUrl, trimmed)
                val segRange = pendingByteRangeRaw?.let { parseByteRangeSpec(it, segUrl) }
                pendingByteRangeRaw = null
                val segExt = when {
                    segUrl.substringBefore('?').endsWith(".m4s", true) -> "m4s"
                    segUrl.substringBefore('?').endsWith(".mp4", true) -> "mp4"
                    segUrl.substringBefore('?').endsWith(".aac", true) -> "aac"
                    else -> "ts"
                }
                val segIdx = segCount++
                val segFile = File(trackDir, "seg_${segIdx}.$segExt")
                segJobs.add(HlsSegJob(segIdx, segUrl, segFile, segRange))
                rewrittenLines.add(segFile.name)
            } else if (!trimmed.contains("http://", ignoreCase = true) && !trimmed.contains("https://", ignoreCase = true)) {
                rewrittenLines.add(rawLine)
            }
        }
        if (rewrittenLines.none { it.trim() == "#EXT-X-ENDLIST" }) {
            rewrittenLines.add("#EXT-X-ENDLIST")
        }

        val denom = totalExpectedSegs.coerceAtLeast(trackSegCount)
        fun emitHlsProgress(force: Boolean) {
            val done = completedSegs.get().coerceAtLeast(1)
            val bytes = totalDownloaded.get()
            val freshBytes = newlyDownloaded.get()
            val now = monotonicMs()
            val prev = lastProgressEmitMs.get()
            if (force || (now - prev >= 200L && lastProgressEmitMs.compareAndSet(prev, now))) {
                val speed = if (freshBytes > 0L) speedSampler.sample(freshBytes, now) else 0L
                val estTotal = maxOf(bytes, (bytes * denom) / done)
                val pct = if (estTotal > 0L) {
                    ((bytes * 100L) / estTotal).toInt().coerceIn(1, 99)
                } else {
                    ((done * 100) / denom).coerceIn(1, 99)
                }
                onProgress(bytes, estTotal, pct, speed)
            }
        }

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
                                    "segment ${job.segIndex + 1}/$trackSegCount",
                                    job.byteRange
                                )
                                totalDownloaded.addAndGet(segBytes)
                                if (fresh) newlyDownloaded.addAndGet(segBytes)
                                val done = completedSegs.incrementAndGet()
                                emitHlsProgress(force = done >= denom)
                            } catch (e: Exception) {
                                if (e is kotlinx.coroutines.CancellationException || e is AuraApiClient.DownloadSlotYieldedException) throw e
                                rethrowIfStorageFull(e)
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
            if (deferredRetries.isNotEmpty()) {
                val sortedRecovery = deferredRetries.sortedBy { it.segIndex }
                for (job in sortedRecovery) {
                    waitIfPaused()
                    delay(450L)
                    val (segBytes, fresh) = streamToFileWithRetry(
                        job.url,
                        job.destFile,
                        "segment ${job.segIndex + 1}/$trackSegCount",
                        job.byteRange
                    )
                    totalDownloaded.addAndGet(segBytes)
                    if (fresh) newlyDownloaded.addAndGet(segBytes)
                    val done = completedSegs.incrementAndGet()
                    emitHlsProgress(force = done >= denom)
                }
            }
        } else {
            for (job in pendingSegJobs) {
                waitIfPaused()
                val (segBytes, fresh) = streamToFileWithRetry(
                    job.url,
                    job.destFile,
                    "segment ${job.segIndex + 1}/$trackSegCount",
                    job.byteRange
                )
                totalDownloaded.addAndGet(segBytes)
                if (fresh) newlyDownloaded.addAndGet(segBytes)
                val done = completedSegs.incrementAndGet()
                emitHlsProgress(force = done >= denom)
            }
        }

        val tempManifest = File(trackDir, "$manifestFileName.tmp")
        val targetManifest = File(trackDir, manifestFileName)
        tempManifest.writeText(rewrittenLines.joinToString("\n", postfix = "\n"))
        if (!tempManifest.renameTo(targetManifest)) {
            if (targetManifest.exists()) targetManifest.delete()
            if (!tempManifest.renameTo(targetManifest)) {
                tempManifest.copyTo(targetManifest, overwrite = true)
                tempManifest.delete()
            }
        }
        return targetManifest
    }

    var resolvedAudioUrl: String? = null
    var resolvedAudioText: String? = null
    if (pendingAudioPlaylistUrl != null) {
        val (audBytes, finalAudUrl) = fetchBytesWithRetry(pendingAudioPlaylistUrl, "audio playlist")
        val audText = String(audBytes, Charsets.UTF_8).trimStart('\uFEFF')
        if (!audText.trimStart().startsWith("#EXTM3U") ||
            audText.lines().none { val s = it.trim(); s.isNotEmpty() && !s.startsWith("#") }
        ) {
            throw IllegalStateException("Audio HLS playlist missing or invalid")
        }
        resolvedAudioUrl = finalAudUrl
        resolvedAudioText = audText
    }

    val totalSegEstimate = segmentLines.size + (resolvedAudioText?.lines()?.count {
        val s = it.trim(); s.isNotEmpty() && !s.startsWith("#")
    } ?: 0)

    val localIndex = File(targetDir, "index.m3u8")
    if (resolvedAudioUrl != null && resolvedAudioText != null) {
        materializeHlsTrack(mediaPlaylistUrl, playlistText, targetDir, "video.m3u8", totalSegEstimate)
        materializeHlsTrack(resolvedAudioUrl, resolvedAudioText, File(targetDir, "audio"), "audio.m3u8", totalSegEstimate)
        val masterTemp = File(targetDir, "index.m3u8.tmp")
        masterTemp.writeText(
            "#EXTM3U\n" +
                "#EXT-X-MEDIA:TYPE=AUDIO,GROUP-ID=\"aud\",NAME=\"Default\",DEFAULT=YES,AUTOSELECT=YES,URI=\"audio/audio.m3u8\"\n" +
                "#EXT-X-STREAM-INF:BANDWIDTH=2000000,AUDIO=\"aud\"\n" +
                "video.m3u8\n"
        )
        if (!masterTemp.renameTo(localIndex)) {
            if (localIndex.exists()) localIndex.delete()
            if (!masterTemp.renameTo(localIndex)) {
                masterTemp.copyTo(localIndex, overwrite = true)
                masterTemp.delete()
            }
        }
    } else {
        materializeHlsTrack(mediaPlaylistUrl, playlistText, targetDir, "index.m3u8", totalSegEstimate)
    }

    val finalBytes = totalDownloaded.get()
    if (finalBytes <= 0L) error("Downloaded HLS episode had zero bytes")
    val elapsedSec = ((monotonicMs() - started).coerceAtLeast(200L)) / 1000.0
    val finalSpeed = (newlyDownloaded.get() / elapsedSec).toLong()
    onProgress(finalBytes, finalBytes, 100, finalSpeed)
    localIndex to finalBytes
    }
}
