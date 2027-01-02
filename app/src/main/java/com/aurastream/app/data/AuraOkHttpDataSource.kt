package com.aurastream.app.data

import android.net.Uri
import androidx.media3.common.C
import androidx.media3.common.PlaybackException
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.BaseDataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.HttpDataSource
import okhttp3.CacheControl
import okhttp3.Call
import okhttp3.MediaType.Companion.toMediaTypeOrNull
import okhttp3.Request
import okhttp3.RequestBody
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import java.io.EOFException
import java.io.IOException
import java.io.InputStream
import java.io.InterruptedIOException
import java.util.Locale
import kotlin.math.min

/**
 * Media3 HttpDataSource backed by AuraStream's shared OkHttpClient so ExoPlayer and
 * EpisodePrebufferManager reuse HTTP/2 multiplexed sockets, the shared ConnectionPool,
 * and custom proxy settings for maximum Wi-Fi throughput.
 * This App Created by AAA. All rights reserved.
 */
@UnstableApi
class AuraOkHttpDataSource private constructor(
    private val callFactory: Call.Factory,
    private val userAgent: String?,
    private val defaultRequestProperties: HttpDataSource.RequestProperties?
) : BaseDataSource(/* isNetwork = */ true), HttpDataSource {

    private val requestProperties = HttpDataSource.RequestProperties()
    @Volatile
    private var dataSpec: DataSpec? = null
    @Volatile
    private var activeCall: Call? = null
    @Volatile
    private var response: Response? = null
    @Volatile
    private var responseByteStream: InputStream? = null
    @Volatile
    private var opened = false
    @Volatile
    private var closed = false
    @Volatile
    private var cancelled = false
    private var bytesToRead: Long = 0L
    private var bytesRead: Long = 0L

    class Factory(
        private val callFactoryProvider: () -> Call.Factory
    ) : HttpDataSource.Factory {

        private val defaultRequestProperties = HttpDataSource.RequestProperties()
        private var userAgent: String? = null

        constructor(callFactory: Call.Factory) : this({ callFactory })

        fun setUserAgent(userAgent: String?): Factory {
            this.userAgent = userAgent
            return this
        }

        override fun setDefaultRequestProperties(defaultRequestProperties: Map<String, String>): Factory {
            this.defaultRequestProperties.clearAndSet(defaultRequestProperties)
            return this
        }

        override fun createDataSource(): AuraOkHttpDataSource {
            return AuraOkHttpDataSource(
                callFactory = callFactoryProvider(),
                userAgent = userAgent,
                defaultRequestProperties = defaultRequestProperties
            )
        }
    }

    /**
     * Thread-safe non-blocking abort that cancels any in-flight OkHttp call or response stream
     * from any thread without racing Media3's non-thread-safe CacheDataSource.close().
     */
    fun cancelActiveCall() {
        cancelled = true
        closed = true
        runCatching { activeCall?.cancel() }
        runCatching { responseByteStream?.close() }
        runCatching { response?.close() }
    }

    internal fun resetForNextRequest() {
        cancelled = false
        closed = false
    }

    override fun getUri(): Uri? {
        return response?.request?.url?.toString()?.let(Uri::parse) ?: dataSpec?.uri
    }

    override fun getResponseCode(): Int {
        val resp = response
        return if (resp != null && resp.code > 0) resp.code else -1
    }

    override fun getResponseHeaders(): Map<String, List<String>> {
        return response?.headers?.toMultimap() ?: emptyMap()
    }

    override fun setRequestProperty(name: String, value: String) {
        requestProperties.set(name, value)
    }

    override fun clearRequestProperty(name: String) {
        requestProperties.remove(name)
    }

    override fun clearAllRequestProperties() {
        requestProperties.clear()
    }

    @Volatile
    private var serverDeclaredBytesToRead: Boolean = false

    @Throws(HttpDataSource.HttpDataSourceException::class)
    override fun open(dataSpec: DataSpec): Long {
        closeConnectionQuietly()
        this.closed = false
        if (this.cancelled) {
            this.closed = true
            throw HttpDataSource.HttpDataSourceException.createForIOException(
                InterruptedIOException("Stream open cancelled"),
                dataSpec,
                HttpDataSource.HttpDataSourceException.TYPE_OPEN
            )
        }
        this.dataSpec = dataSpec
        this.bytesRead = 0L
        this.bytesToRead = 0L
        this.serverDeclaredBytesToRead = false
        if (AuraApiClient.offlineOnlyMode) {
            throw HttpDataSource.HttpDataSourceException.createForIOException(
                InterruptedIOException("Offline-Only Mode is active"),
                dataSpec,
                HttpDataSource.HttpDataSourceException.TYPE_OPEN
            )
        }
        transferInitializing(dataSpec)
        if (dataSpec.length == 0L) {
            opened = true
            transferStarted(dataSpec)
            return 0L
        }

        val request = try {
            buildRequest(dataSpec)
        } catch (e: IllegalArgumentException) {
            val maskedUri = AuraSecurityGuard.maskSecretDomains(dataSpec.uri.toString())
            throw HttpDataSource.HttpDataSourceException(
                IOException("Invalid stream URL: $maskedUri", e),
                dataSpec,
                PlaybackException.ERROR_CODE_IO_UNSPECIFIED,
                HttpDataSource.HttpDataSourceException.TYPE_OPEN
            )
        }
        val call = callFactory.newCall(request)
        activeCall = call
        if (closed || cancelled) {
            if (activeCall === call) activeCall = null
            runCatching { call.cancel() }
            throw HttpDataSource.HttpDataSourceException.createForIOException(
                InterruptedIOException("Stream open cancelled"),
                dataSpec,
                HttpDataSource.HttpDataSourceException.TYPE_OPEN
            )
        }
        val executedResponse = try {
            call.execute()
        } catch (e: IOException) {
            throw HttpDataSource.HttpDataSourceException.createForIOException(
                e,
                dataSpec,
                HttpDataSource.HttpDataSourceException.TYPE_OPEN
            )
        } finally {
            if (activeCall === call) {
                activeCall = null
            }
        }
        response = executedResponse
        if (closed || cancelled || call.isCanceled()) {
            closeConnectionQuietly()
            throw HttpDataSource.HttpDataSourceException.createForIOException(
                InterruptedIOException("Stream open cancelled"),
                dataSpec,
                HttpDataSource.HttpDataSourceException.TYPE_OPEN
            )
        }
        val body = executedResponse.body
        responseByteStream = body?.byteStream()

        val code = executedResponse.code
        if (!executedResponse.isSuccessful) {
            if (code == 416) {
                val contentRange = executedResponse.header("Content-Range")
                val docSize = parseContentRangeDocumentSize(contentRange)
                if (docSize != C.LENGTH_UNSET.toLong() && dataSpec.position == docSize) {
                    closeConnectionQuietly()
                    opened = true
                    transferStarted(dataSpec)
                    return 0L
                }
            }
            val rawBody = runCatching {
                val stream = responseByteStream
                if (stream == null) ByteArray(0)
                else {
                    val maxErrBytes = 8 * 1024
                    val out = java.io.ByteArrayOutputStream()
                    val buf = ByteArray(2048)
                    var total = 0
                    while (total < maxErrBytes) {
                        val n = stream.read(buf, 0, minOf(buf.size, maxErrBytes - total))
                        if (n == -1) break
                        if (n > 0) {
                            out.write(buf, 0, n)
                            total += n
                        }
                    }
                    out.toByteArray()
                }
            }.getOrElse { ByteArray(0) }
            val headers = executedResponse.headers.toMultimap()
            val message = executedResponse.message
            closeConnectionQuietly()
            val cause = if (code == 416) {
                androidx.media3.datasource.DataSourceException(PlaybackException.ERROR_CODE_IO_READ_POSITION_OUT_OF_RANGE)
            } else {
                null
            }
            throw HttpDataSource.InvalidResponseCodeException(
                code,
                message,
                cause,
                headers,
                dataSpec,
                rawBody
            )
        }

        val rawContentLength = body?.contentLength() ?: -1L
        val contentLength = if (rawContentLength != -1L) {
            rawContentLength
        } else if (code == 206) {
            parseContentRangeSpanLength(executedResponse.header("Content-Range"))
        } else {
            -1L
        }
        val bytesToSkip = when {
            code == 200 && contentLength != -1L && dataSpec.position > contentLength -> {
                closeConnectionQuietly()
                throw HttpDataSource.HttpDataSourceException(
                    IOException("Requested position ${dataSpec.position} exceeds content length $contentLength"),
                    dataSpec,
                    PlaybackException.ERROR_CODE_IO_READ_POSITION_OUT_OF_RANGE,
                    HttpDataSource.HttpDataSourceException.TYPE_OPEN
                )
            }
            code == 200 && dataSpec.position != 0L -> dataSpec.position
            code == 206 -> {
                val startOffset = parseContentRangeStartOffset(executedResponse.header("Content-Range"))
                when {
                    startOffset in 0L until dataSpec.position -> dataSpec.position - startOffset
                    startOffset > dataSpec.position -> {
                        closeConnectionQuietly()
                        throw HttpDataSource.HttpDataSourceException(
                            IOException("Unexpected Content-Range start $startOffset for requested position ${dataSpec.position}"),
                            dataSpec,
                            PlaybackException.ERROR_CODE_IO_READ_POSITION_OUT_OF_RANGE,
                            HttpDataSource.HttpDataSourceException.TYPE_OPEN
                        )
                    }
                    else -> 0L
                }
            }
            else -> 0L
        }
        val remainingFromContent = if (contentLength != -1L) {
            (contentLength - bytesToSkip).coerceAtLeast(0L)
        } else {
            C.LENGTH_UNSET.toLong()
        }
        serverDeclaredBytesToRead = remainingFromContent != C.LENGTH_UNSET.toLong()
        bytesToRead = when {
            dataSpec.length != C.LENGTH_UNSET.toLong() && remainingFromContent != C.LENGTH_UNSET.toLong() ->
                minOf(dataSpec.length, remainingFromContent)
            dataSpec.length != C.LENGTH_UNSET.toLong() -> dataSpec.length
            else -> remainingFromContent
        }

        if (bytesToSkip > 0L) {
            try {
                skipFully(bytesToSkip, dataSpec)
            } catch (e: HttpDataSource.HttpDataSourceException) {
                closeConnectionQuietly()
                throw e
            }
        }

        if (closed || cancelled) {
            closeConnectionQuietly()
            throw HttpDataSource.HttpDataSourceException.createForIOException(
                InterruptedIOException("Stream open cancelled"),
                dataSpec,
                HttpDataSource.HttpDataSourceException.TYPE_OPEN
            )
        }
        opened = true
        transferStarted(dataSpec)
        return bytesToRead
    }

    @Throws(HttpDataSource.HttpDataSourceException::class)
    override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
        if (length == 0) return 0
        if (offset < 0 || length < 0 || offset > buffer.size - length) return 0
        val currentDataSpec = dataSpec
        if (cancelled && currentDataSpec != null) {
            throw HttpDataSource.HttpDataSourceException.createForIOException(
                InterruptedIOException("Stream read cancelled"),
                currentDataSpec,
                HttpDataSource.HttpDataSourceException.TYPE_READ
            )
        }
        if (!opened || closed) return C.RESULT_END_OF_INPUT
        if (currentDataSpec == null) return C.RESULT_END_OF_INPUT
        return try {
            readInternal(buffer, offset, length)
        } catch (e: IOException) {
            throw HttpDataSource.HttpDataSourceException.createForIOException(
                e,
                currentDataSpec,
                HttpDataSource.HttpDataSourceException.TYPE_READ
            )
        }
    }

    @Throws(HttpDataSource.HttpDataSourceException::class)
    override fun close() {
        closed = true
        if (opened) {
            opened = false
            transferEnded()
            closeConnectionQuietly()
        } else {
            closeConnectionQuietly()
        }
        dataSpec = null
    }

    private fun buildRequest(dataSpec: DataSpec): Request {
        val builder = Request.Builder().url(dataSpec.uri.toString())
        val mergedHeaders = mergeHeadersCaseInsensitive(
            defaultRequestProperties?.snapshot,
            requestProperties.snapshot,
            dataSpec.httpRequestHeaders
        )

        var hasUserAgent = false
        for ((key, value) in mergedHeaders) {
            val applied = runCatching { builder.header(key, value) }.isSuccess
            if (applied && key.equals("User-Agent", ignoreCase = true)) {
                hasUserAgent = true
            }
        }
        val ua = userAgent
        if (!hasUserAgent && !ua.isNullOrBlank()) {
            runCatching { builder.header("User-Agent", ua) }
        }

        if (dataSpec.position != 0L || dataSpec.length != C.LENGTH_UNSET.toLong()) {
            builder.header("Range", formatRangeHeader(dataSpec.position, dataSpec.length))
        }

        if (!dataSpec.isFlagSet(DataSpec.FLAG_ALLOW_GZIP)) {
            builder.header("Accept-Encoding", "identity")
        }

        val rawBody = dataSpec.httpBody
        val httpBody: RequestBody? = when {
            rawBody != null -> rawBody.toRequestBody(null)
            dataSpec.httpMethod == DataSpec.HTTP_METHOD_POST -> ByteArray(0).toRequestBody("application/octet-stream".toMediaTypeOrNull())
            else -> null
        }
        builder.method(dataSpec.httpMethodString, httpBody)
        return builder.build()
    }

    private fun skipFully(bytesToSkipInput: Long, dataSpec: DataSpec) {
        var remaining = bytesToSkipInput
        if (remaining == 0L) return
        val ins = responseByteStream ?: throw HttpDataSource.HttpDataSourceException(
            IOException("Null response stream while skipping"),
            dataSpec,
            PlaybackException.ERROR_CODE_IO_READ_POSITION_OUT_OF_RANGE,
            HttpDataSource.HttpDataSourceException.TYPE_OPEN
        )
        val skipBuf = ByteArray(8192)
        try {
            while (remaining > 0L) {
                if (closed || cancelled || Thread.currentThread().isInterrupted) {
                    throw InterruptedIOException()
                }
                val read = ins.read(skipBuf, 0, min(remaining, skipBuf.size.toLong()).toInt())
                if (read == -1) {
                    throw HttpDataSource.HttpDataSourceException(
                        IOException("Unexpected end of stream while skipping"),
                        dataSpec,
                        PlaybackException.ERROR_CODE_IO_READ_POSITION_OUT_OF_RANGE,
                        HttpDataSource.HttpDataSourceException.TYPE_OPEN
                    )
                }
                remaining -= read
            }
        } catch (e: HttpDataSource.HttpDataSourceException) {
            throw e
        } catch (e: IOException) {
            throw HttpDataSource.HttpDataSourceException.createForIOException(
                e,
                dataSpec,
                HttpDataSource.HttpDataSourceException.TYPE_OPEN
            )
        }
    }

    private fun readInternal(buffer: ByteArray, offset: Int, lengthInput: Int): Int {
        var length = lengthInput
        if (bytesToRead != C.LENGTH_UNSET.toLong()) {
            val remaining = bytesToRead - bytesRead
            if (remaining <= 0L) return C.RESULT_END_OF_INPUT
            length = min(length.toLong(), remaining).toInt()
        }
        val ins = responseByteStream ?: return if (cancelled) {
            throw InterruptedIOException("Stream read cancelled")
        } else {
            C.RESULT_END_OF_INPUT
        }
        val read = ins.read(buffer, offset, length)
        if (read == -1) {
            if (cancelled) throw InterruptedIOException("Stream read cancelled")
            if (serverDeclaredBytesToRead && bytesToRead != C.LENGTH_UNSET.toLong() && bytesRead < bytesToRead) {
                throw EOFException("Premature end of stream: read $bytesRead of $bytesToRead bytes")
            }
            return C.RESULT_END_OF_INPUT
        }
        bytesRead += read
        bytesTransferred(read)
        return read
    }

    private fun closeConnectionQuietly() {
        val callToCancel = activeCall
        val streamToClose = responseByteStream
        val respToClose = response
        activeCall = null
        responseByteStream = null
        response = null
        runCatching { callToCancel?.cancel() }
        runCatching { streamToClose?.close() }
        runCatching { respToClose?.close() }
    }

    private fun parseContentRangeDocumentSize(header: String?): Long {
        if (header.isNullOrBlank()) return C.LENGTH_UNSET.toLong()
        val slashIdx = header.lastIndexOf('/')
        if (slashIdx < 0 || slashIdx + 1 >= header.length) return C.LENGTH_UNSET.toLong()
        return header.substring(slashIdx + 1).trim().toLongOrNull() ?: C.LENGTH_UNSET.toLong()
    }

    private fun parseContentRangeSpanLength(header: String?): Long {
        if (header.isNullOrBlank()) return -1L
        val trimmed = header.trim()
        val spaceIdx = trimmed.indexOf(' ')
        val rangePart = if (spaceIdx >= 0) trimmed.substring(spaceIdx + 1) else trimmed
        val slashIdx = rangePart.indexOf('/')
        val span = if (slashIdx >= 0) rangePart.substring(0, slashIdx) else rangePart
        val dashIdx = span.indexOf('-')
        if (dashIdx <= 0 || dashIdx + 1 >= span.length) return -1L
        val start = span.substring(0, dashIdx).trim().toLongOrNull() ?: return -1L
        val end = span.substring(dashIdx + 1).trim().toLongOrNull() ?: return -1L
        return if (end >= start) (end - start + 1L) else -1L
    }

    companion object {
        internal fun formatRangeHeader(position: Long, length: Long): String {
            val rangeStart = position.coerceAtLeast(0L)
            return if (length > 0L && rangeStart <= Long.MAX_VALUE - length) {
                val rangeEnd = rangeStart + length - 1L
                "bytes=$rangeStart-$rangeEnd"
            } else {
                "bytes=$rangeStart-"
            }
        }

        internal fun parseContentRangeStartOffset(header: String?): Long {
            if (header.isNullOrBlank()) return -1L
            val trimmed = header.trim()
            val spaceIdx = trimmed.indexOf(' ')
            val rangePart = if (spaceIdx >= 0) {
                val unit = trimmed.substring(0, spaceIdx)
                if (!unit.equals("bytes", ignoreCase = true)) return -1L
                trimmed.substring(spaceIdx + 1).trim()
            } else {
                trimmed
            }
            if (rangePart.startsWith("*")) return -1L
            val slashIdx = rangePart.indexOf('/')
            val span = if (slashIdx >= 0) rangePart.substring(0, slashIdx) else rangePart
            val dashIdx = span.indexOf('-')
            if (dashIdx <= 0 || dashIdx + 1 >= span.length) return -1L
            val start = span.substring(0, dashIdx).trim().toLongOrNull() ?: return -1L
            val end = span.substring(dashIdx + 1).trim().toLongOrNull() ?: return -1L
            return if (start >= 0L && end >= start) start else -1L
        }

        internal fun mergeHeadersCaseInsensitive(vararg sources: Map<String, String>?): LinkedHashMap<String, String> {
            val result = LinkedHashMap<String, String>()
            val canonicalKeyByLower = HashMap<String, String>()
            for (source in sources) {
                if (source.isNullOrEmpty()) continue
                for ((key, value) in source) {
                    val lower = key.lowercase(Locale.ROOT)
                    val existing = canonicalKeyByLower[lower]
                    if (existing != null && existing != key) {
                        result.remove(existing)
                    }
                    canonicalKeyByLower[lower] = key
                    result[key] = value
                }
            }
            return result
        }
    }
}
