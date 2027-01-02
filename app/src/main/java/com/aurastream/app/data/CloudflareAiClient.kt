package com.aurastream.app.data

import android.util.Log
import com.aurastream.app.BuildConfig
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.IOException
import java.util.Locale
import java.util.concurrent.TimeUnit

/**
 * Raised when Cloudflare Workers AI returns daily neuron quota exhaustion (HTTP 429 / 4006)
 * so the subtitle engine fails over immediately to Firebase AI / Gemini / Groq without retrying.
 */
internal class CloudflareQuotaExhaustedException(message: String) : IOException(message)

internal data class CloudflareAiStatusSnapshot(
    val isCoolingDown: Boolean = false,
    val cooldownRemainingSec: Long = 0L,
    val successCount: Int = 0,
    val quotaExhaustedCount: Int = 0,
    val errorCount: Int = 0,
    val lastLatencyMs: Long? = null,
    val lastError: String? = null
)

/**
 * Personal-Edition-only Cloudflare Workers AI client for free closed-caption generation
 * backed by Whisper (`@cf/openai/whisper-large-v3-turbo`) + LLM English subtitle translation.
 * Public Edition strictly blocks Cloudflare AI and never calls this endpoint.
 *
 * This App Created by AAA. All rights reserved.
 */
internal object CloudflareAiClient {

    const val CLOUDFLARE_AI_TRANSCRIBE_URL =
        "https://aurastream-cf-ai.aaateam2.workers.dev/v1/transcribe-cc"

    private const val TAG = "CloudflareAiClient"
    private const val MAX_ATTEMPTS = 2
    private const val MAX_UPLOAD_BYTES = 10 * 1024 * 1024
    private const val QUOTA_COOLDOWN_MS = 15 * 60_000L

    @Volatile
    internal var testEndpointOverride: (suspend (ExtractedAudioChunk, String, String) -> String)? = null

    @Volatile
    private var quotaCooldownUntilMs: Long = 0L

    private val successCountAtomic = java.util.concurrent.atomic.AtomicInteger(0)
    private val quotaExhaustedCountAtomic = java.util.concurrent.atomic.AtomicInteger(0)
    private val errorCountAtomic = java.util.concurrent.atomic.AtomicInteger(0)

    @Volatile
    private var lastLatencyMsVal: Long? = null

    @Volatile
    private var lastErrorMsg: String? = null

    private val workerConcurrencyGate = Semaphore(permits = 1)

    fun isCoolingDown(nowMs: Long = System.currentTimeMillis()): Boolean {
        val rem = quotaCooldownUntilMs - nowMs
        if (rem <= 0L) return false
        if (rem > QUOTA_COOLDOWN_MS) {
            // Backward wall-clock jump — do not freeze AI calls indefinitely.
            quotaCooldownUntilMs = 0L
            return false
        }
        return true
    }

    internal fun clearCooldownForTesting() {
        quotaCooldownUntilMs = 0L
        lastErrorMsg = null
    }

    internal fun clearAllCooldowns() {
        quotaCooldownUntilMs = 0L
        lastErrorMsg = null
    }

    internal fun getStatusSnapshot(nowMs: Long = System.currentTimeMillis()): CloudflareAiStatusSnapshot {
        val remMs = (quotaCooldownUntilMs - nowMs).coerceAtLeast(0L)
        return CloudflareAiStatusSnapshot(
            isCoolingDown = remMs > 0L,
            cooldownRemainingSec = (remMs + 999L) / 1000L,
            successCount = successCountAtomic.get(),
            quotaExhaustedCount = quotaExhaustedCountAtomic.get(),
            errorCount = errorCountAtomic.get(),
            lastLatencyMs = lastLatencyMsVal,
            lastError = lastErrorMsg
        )
    }

    private val CODE_4006_REGEX = Regex("""\b4006\b""")

    internal fun isQuotaExhaustedError(statusCode: Int, responseBody: String): Boolean {
        val lower = responseBody.lowercase(Locale.US)
        return statusCode == 429 ||
            CODE_4006_REGEX.containsMatchIn(lower) ||
            "daily free allocation" in lower ||
            "neurons" in lower ||
            "quotaexhausted" in lower ||
            "rate limit" in lower
    }

    private val httpClient: OkHttpClient
        get() = AuraApiClient.getDerivedHttpClient("cloudflare_ai") {
            dispatcher(okhttp3.Dispatcher().apply {
                maxRequests = 8
                maxRequestsPerHost = 4
            })
            pingInterval(0L, TimeUnit.SECONDS)
            connectTimeout(15L, TimeUnit.SECONDS)
            writeTimeout(30L, TimeUnit.SECONDS)
            readTimeout(60L, TimeUnit.SECONDS)
            callTimeout(70L, TimeUnit.SECONDS)
        }

    /**
     * Transcribes and translates [chunk] into English subtitle JSON (`{"detectedLanguage":...,"cues":[...]}`)
     * using Cloudflare Workers AI. Strictly gated to Personal Edition (`!isPublicEdition`).
     */
    suspend fun transcribeAudioChunk(
        chunk: ExtractedAudioChunk,
        langHint: String = "",
        contextHint: String = ""
    ): String {
        if (GeminiApiKeyPool.currentIsPublicEdition()) {
            throw ApiKeyPoolExhaustedException(
                "Cloudflare AI CC is disabled on Public Edition."
            )
        }
        if (AuraApiClient.offlineOnlyMode) {
            throw IOException("Offline-Only Mode is active")
        }
        testEndpointOverride?.let { override ->
            return override(chunk, langHint, contextHint)
        }
        if (isCoolingDown()) {
            throw CloudflareQuotaExhaustedException(
                "Cloudflare AI daily neuron quota cooling down; failing over immediately."
            )
        }
        if (chunk.bytes.size < 32) {
            throw IllegalArgumentException("Audio chunk is too small for Cloudflare AI transcription.")
        }
        if (chunk.bytes.size > MAX_UPLOAD_BYTES) {
            throw IllegalArgumentException("Audio chunk exceeds Cloudflare AI 10 MB limit.")
        }

        val mime = normalizeAudioMime(chunk.mimeType)
        val urlBuilder = CLOUDFLARE_AI_TRANSCRIBE_URL.toHttpUrl().newBuilder()
            .addQueryParameter("durationMs", chunk.durationMs.coerceAtLeast(0L).toString())
        val cleanLang = langHint.trim().take(48)
        if (cleanLang.isNotEmpty()) {
            urlBuilder.addQueryParameter("langHint", cleanLang)
        }
        val cleanCtx = contextHint.trim().take(160)
        if (cleanCtx.isNotEmpty()) {
            urlBuilder.addQueryParameter("contextHint", cleanCtx)
        }
        val url = urlBuilder.build()
        return workerConcurrencyGate.withPermit {
            if (isCoolingDown()) {
                throw CloudflareQuotaExhaustedException(
                    "Cloudflare AI daily neuron quota cooling down; failing over immediately."
                )
            }
            kotlinx.coroutines.withTimeout(75_000L) {
                kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                    executeTranscribeRequest(url = url, bytes = chunk.bytes, mime = mime)
                }
            }
        }
    }

    private class NonRetryableCloudflareException(message: String) : IOException(message)

    private suspend fun executeTranscribeRequest(
        url: okhttp3.HttpUrl,
        bytes: ByteArray,
        mime: String
    ): String {
        var lastError: Throwable? = null
        for (attempt in 1..MAX_ATTEMPTS) {
            currentCoroutineContext()[Job]?.let { job ->
                if (!job.isActive) throw CancellationException("Cloudflare AI request cancelled")
            }
            val req = Request.Builder()
                .url(url)
                .header("X-AuraStream-Edition", "personal")
                .header("X-AuraStream-Version", BuildConfig.VERSION_NAME)
                .header("User-Agent", "AuraStream-Android/${BuildConfig.VERSION_NAME}")
                .post(bytes.toRequestBody(mime.toMediaType()))
                .build()

            val startMs = System.currentTimeMillis()
            val call = httpClient.newCall(req)
            val cancelHandle = currentCoroutineContext()[Job]?.invokeOnCompletion { cause ->
                if (cause != null) call.cancel()
            }
            try {
                call.execute().use { resp ->
                    val bodyStr = resp.body?.readUtf8Bounded(2L * 1024L * 1024L).orEmpty().trim()
                    if (resp.isSuccessful && bodyStr.isNotEmpty()) {
                        successCountAtomic.incrementAndGet()
                        lastLatencyMsVal = (System.currentTimeMillis() - startMs).coerceAtLeast(1L)
                        lastErrorMsg = null
                        return bodyStr
                    }
                    val code = resp.code
                    if (isQuotaExhaustedError(code, bodyStr)) {
                        quotaCooldownUntilMs = System.currentTimeMillis() + QUOTA_COOLDOWN_MS
                        quotaExhaustedCountAtomic.incrementAndGet()
                        lastErrorMsg = "Daily neuron quota cooling down (HTTP $code)"
                        throw CloudflareQuotaExhaustedException(
                            "Cloudflare AI quota exhausted (HTTP $code): ${bodyStr.take(180)}"
                        )
                    }
                    val msg = "Cloudflare AI HTTP $code: ${bodyStr.take(180).ifBlank { resp.message }}"
                    errorCountAtomic.incrementAndGet()
                    lastErrorMsg = msg.take(120)
                    if (code in 400..499 && code != 408 && code != 429) {
                        throw NonRetryableCloudflareException(msg)
                    }
                    val err = IOException(msg)
                    lastError = err
                    if (attempt >= MAX_ATTEMPTS) {
                        throw err
                    }
                }
            } catch (ce: CancellationException) {
                call.cancel()
                throw ce
            } catch (qe: CloudflareQuotaExhaustedException) {
                throw qe
            } catch (nre: NonRetryableCloudflareException) {
                throw nre
            } catch (e: Throwable) {
                currentCoroutineContext().ensureActive()
                lastError = e
                errorCountAtomic.incrementAndGet()
                lastErrorMsg = (e.message ?: e::class.java.simpleName).take(120)
                Log.w(TAG, "Attempt $attempt/$MAX_ATTEMPTS failed: ${e::class.java.simpleName}: ${e.message}")
                if (attempt >= MAX_ATTEMPTS) throw e
            } finally {
                cancelHandle?.dispose()
            }
            delay(450L * attempt)
        }
        throw (lastError ?: IOException("Cloudflare AI transcription failed"))
    }

    private fun normalizeAudioMime(rawMime: String): String {
        val lower = rawMime.trim().lowercase(Locale.US)
        return when {
            "wav" in lower -> "audio/wav"
            "aac" in lower -> "audio/aac"
            "mpeg" in lower || "mp3" in lower -> "audio/mpeg"
            "ogg" in lower -> "audio/ogg"
            "webm" in lower -> "audio/webm"
            else -> "audio/mp4"
        }
    }
}
