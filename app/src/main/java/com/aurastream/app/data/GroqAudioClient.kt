package com.aurastream.app.data

import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.MultipartBody
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.util.Locale
import kotlin.math.roundToLong

/**
 * Stateless HTTP client helpers for Groq Whisper (`whisper-large-v3` direct translation,
 * `whisper-large-v3-turbo` high-speed separate-quota transcription, and Groq LLM segment
 * translation fallback when turbo transcribes non-English speech), plus Groq rate-limit
 * reset header parsing (`1h2m3.5s`, `45s`, `500ms`).
 *
 * This App Created by AAA. All rights reserved.
 */
internal object GroqAudioClient {

    const val GROQ_TRANSCRIPTIONS_URL = "https://api.groq.com/openai/v1/audio/transcriptions"
    const val GROQ_CHAT_COMPLETIONS_URL = "https://api.groq.com/openai/v1/chat/completions"
    const val GROQ_WHISPER_TURBO_MODEL = "whisper-large-v3-turbo"
    val GROQ_TRANSLATION_LLM_CASCADE = listOf(
        "llama-3.3-70b-versatile",
        "llama-3.1-8b-instant"
    )

    private val DURATION_PART_REGEX = Regex("""(\d+(?:\.\d+)?)(ms|h|m|s)""", RegexOption.IGNORE_CASE)

    /**
     * Parses Groq `x-ratelimit-reset-requests` / `x-ratelimit-reset-tokens` duration strings
     * (e.g. `"2m15.5s"`, `"45s"`, `"1h3m"`, `"500ms"`) into milliseconds clamped to `5s..15m`.
     */
    fun parseRateLimitResetDurationMs(rawHeader: String?): Long? {
        val trimmed = rawHeader?.trim().orEmpty()
        if (trimmed.isEmpty()) return null
        val matches = DURATION_PART_REGEX.findAll(trimmed).toList()
        if (matches.isEmpty()) return null
        var totalMs = 0.0
        for (match in matches) {
            val value = match.groupValues[1].toDoubleOrNull()?.takeIf { it.isFinite() && it >= 0.0 } ?: continue
            val unit = match.groupValues[2].lowercase(Locale.US)
            totalMs += when (unit) {
                "h" -> value * 3_600_000.0
                "m" -> value * 60_000.0
                "s" -> value * 1_000.0
                "ms" -> value
                else -> 0.0
            }
        }
        if (totalMs <= 0.0) return null
        return totalMs.roundToLong().coerceIn(5_000L, 15 * 60_000L)
    }

    fun resolveRetryAfterMs(
        retryAfterHeader: String?,
        resetRequestsHeader: String?,
        resetTokensHeader: String?
    ): Long? {
        GeminiApiKeyPool.parseRetryAfterHeaderMs(retryAfterHeader)?.let { return it }
        parseRateLimitResetDurationMs(resetRequestsHeader)?.let { return it }
        return parseRateLimitResetDurationMs(resetTokensHeader)
    }

    fun isEnglishLanguageName(rawLang: String): Boolean {
        val lower = rawLang.trim().lowercase(Locale.US)
        return lower == "en" || lower == "eng" || lower == "english"
    }

    suspend fun executeWhisperMultipartRest(
        httpClient: OkHttpClient,
        url: String,
        modelName: String,
        apiKey: String,
        audioBytes: ByteArray,
        mimeType: String,
        contextHint: String
    ): GeminiApiKeyPool.RestCallResult {
        if (AuraApiClient.offlineOnlyMode) {
            return GeminiApiKeyPool.RestCallResult(
                httpCode = 0,
                responseText = "",
                errorBody = "Offline-Only Mode is active"
            )
        }
        val startMs = System.currentTimeMillis()
        val lowerMime = mimeType.lowercase(Locale.US)
        val (fileExt, uploadMime) = when {
            "mp4" in lowerMime -> "m4a" to "audio/mp4"
            "aac" in lowerMime -> "aac" to "audio/aac"
            "mpeg" in lowerMime || "mp3" in lowerMime -> "mp3" to "audio/mpeg"
            "wav" in lowerMime -> "wav" to "audio/wav"
            "ogg" in lowerMime -> "ogg" to "audio/ogg"
            "webm" in lowerMime -> "webm" to "audio/webm"
            else -> "m4a" to "audio/mp4"
        }
        val audioBody = audioBytes.toRequestBody(uploadMime.toMediaType())

        val multipartBuilder = MultipartBody.Builder()
            .setType(MultipartBody.FORM)
            .addFormDataPart("file", "audio.$fileExt", audioBody)
            .addFormDataPart("model", modelName)
            .addFormDataPart("response_format", "verbose_json")
            .addFormDataPart("temperature", "0")
        val cleanHint = contextHint.trim().take(160)
        if (cleanHint.isNotEmpty()) {
            multipartBuilder.addFormDataPart("prompt", cleanHint)
        }

        val req = Request.Builder()
            .url(url)
            .header("Authorization", "Bearer $apiKey")
            .post(multipartBuilder.build())
            .build()

        val call = httpClient.newCall(req)
        val cancelHandle = currentCoroutineContext()[Job]?.invokeOnCompletion { cause ->
            if (cause != null) call.cancel()
        }
        try {
            currentCoroutineContext().ensureActive()
            call.execute().use { resp ->
                val bodyStr = resp.body?.readUtf8Bounded(2L * 1024L * 1024L).orEmpty()
                val latency = (System.currentTimeMillis() - startMs).coerceAtLeast(1L)
                if (!resp.isSuccessful) {
                    return GeminiApiKeyPool.RestCallResult(
                        httpCode = resp.code,
                        responseText = "",
                        errorBody = GeminiApiKeyPool.redactSecrets(bodyStr),
                        latencyMs = latency,
                        retryAfterMs = resolveRetryAfterMs(
                            resp.header("Retry-After"),
                            resp.header("x-ratelimit-reset-requests"),
                            resp.header("x-ratelimit-reset-tokens")
                        )
                    )
                }
                return GeminiApiKeyPool.RestCallResult(
                    httpCode = resp.code,
                    responseText = bodyStr,
                    latencyMs = latency
                )
            }
        } catch (t: Throwable) {
            currentCoroutineContext().ensureActive()
            throw t
        } finally {
            cancelHandle?.dispose()
        }
    }

    /**
     * Translates a normalized canonical cue JSON string (`{"detectedLanguage": ..., "cues": [...]}`)
     * into natural concise English cues via Groq Chat Completions while strictly preserving
     * each cue's original `startMs` / `endMs` timing.
     */
    suspend fun executeTranslateCueJsonRest(
        httpClient: OkHttpClient,
        apiKey: String,
        llmModel: String,
        cueJson: String
    ): GeminiApiKeyPool.RestCallResult {
        if (AuraApiClient.offlineOnlyMode) {
            return GeminiApiKeyPool.RestCallResult(
                httpCode = 0,
                responseText = "",
                errorBody = "Offline-Only Mode is active"
            )
        }
        val startMs = System.currentTimeMillis()
        val parsed = runCatching { JSONObject(cueJson) }.getOrNull()
            ?: return GeminiApiKeyPool.RestCallResult(400, "", "Invalid cue JSON for translation")
        val cuesArr = parsed.optJSONArray("cues")
            ?: return GeminiApiKeyPool.RestCallResult(200, cueJson, latencyMs = 1L)
        if (cuesArr.length() == 0) {
            return GeminiApiKeyPool.RestCallResult(200, cueJson, latencyMs = 1L)
        }
        val detectedLang = parsed.optString("detectedLanguage", "Unknown").ifBlank { "Unknown" }

        val linesInput = JSONArray()
        for (i in 0 until cuesArr.length()) {
            val c = cuesArr.optJSONObject(i) ?: continue
            linesInput.put(
                JSONObject().apply {
                    put("i", i)
                    put("text", c.optString("text", ""))
                }
            )
        }

        val payload = JSONObject().apply {
            put("model", llmModel)
            put("temperature", 0.1)
            put("response_format", JSONObject().put("type", "json_object"))
            put(
                "messages",
                JSONArray()
                    .put(
                        JSONObject().apply {
                            put("role", "system")
                            put(
                                "content",
                                "Translate each subtitle line from $detectedLang into natural, concise English drama captions. Return strict JSON: {\"translations\":[{\"i\":0,\"text\":\"...\"}]} with the exact same indices and no extra keys."
                            )
                        }
                    )
                    .put(
                        JSONObject().apply {
                            put("role", "user")
                            put("content", linesInput.toString())
                        }
                    )
            )
        }

        val req = Request.Builder()
            .url(GROQ_CHAT_COMPLETIONS_URL)
            .header("Authorization", "Bearer $apiKey")
            .header("Content-Type", "application/json")
            .post(payload.toString().toRequestBody("application/json; charset=utf-8".toMediaType()))
            .build()

        val call = httpClient.newCall(req)
        val cancelHandle = currentCoroutineContext()[Job]?.invokeOnCompletion { cause ->
            if (cause != null) call.cancel()
        }
        try {
            currentCoroutineContext().ensureActive()
            call.execute().use { resp ->
                val bodyStr = resp.body?.readUtf8Bounded(2L * 1024L * 1024L).orEmpty()
                val latency = (System.currentTimeMillis() - startMs).coerceAtLeast(1L)
                if (!resp.isSuccessful) {
                    return GeminiApiKeyPool.RestCallResult(
                        httpCode = resp.code,
                        responseText = "",
                        errorBody = GeminiApiKeyPool.redactSecrets(bodyStr),
                        latencyMs = latency,
                        retryAfterMs = resolveRetryAfterMs(
                            resp.header("Retry-After"),
                            resp.header("x-ratelimit-reset-requests"),
                            resp.header("x-ratelimit-reset-tokens")
                        )
                    )
                }
                val contentStr = runCatching {
                    JSONObject(bodyStr)
                        .optJSONArray("choices")
                        ?.optJSONObject(0)
                        ?.optJSONObject("message")
                        ?.optString("content", "")
                        .orEmpty()
                }.getOrDefault("")
                val merged = mergeTranslatedLinesIntoCueJson(cueJson, contentStr)
                    ?: return GeminiApiKeyPool.RestCallResult(502, "", "Groq translation JSON malformed", latency)
                return GeminiApiKeyPool.RestCallResult(
                    httpCode = resp.code,
                    responseText = merged,
                    latencyMs = latency
                )
            }
        } catch (t: Throwable) {
            currentCoroutineContext().ensureActive()
            throw t
        } finally {
            cancelHandle?.dispose()
        }
    }

    internal fun mergeTranslatedLinesIntoCueJson(
        originalCueJson: String,
        translatedReplyJson: String
    ): String? {
        val originalObj = runCatching { JSONObject(originalCueJson) }.getOrNull() ?: return null
        val origCues = originalObj.optJSONArray("cues") ?: return originalCueJson
        val cleanedReply = translatedReplyJson.trim()
            .removePrefix("```json")
            .removePrefix("```JSON")
            .removePrefix("```")
            .removeSuffix("```")
            .trim()
        val transObj = runCatching { JSONObject(cleanedReply) }.getOrNull() ?: return null
        val transArr = transObj.optJSONArray("translations") ?: return null
        val byIdx = HashMap<Int, String>(transArr.length())
        for (k in 0 until transArr.length()) {
            val item = transArr.optJSONObject(k) ?: continue
            val idx = item.optInt("i", -1)
            val txt = VoiceSubtitleEngine.stripOrDropForeignScript(item.optString("text", "").trim())
            if (idx >= 0 && txt.isNotEmpty()) {
                byIdx[idx] = txt
            }
        }
        val outCues = JSONArray()
        for (i in 0 until origCues.length()) {
            val c = origCues.optJSONObject(i) ?: continue
            val translated = byIdx[i] ?: continue
            outCues.put(
                JSONObject().apply {
                    put("startMs", c.optLong("startMs", 0L))
                    put("endMs", c.optLong("endMs", 0L))
                    put("text", translated)
                }
            )
        }
        if (origCues.length() > 0 && outCues.length() == 0) return null
        return JSONObject().apply {
            put("detectedLanguage", originalObj.optString("detectedLanguage", ""))
            put("cues", outCues)
        }.toString()
    }
}
