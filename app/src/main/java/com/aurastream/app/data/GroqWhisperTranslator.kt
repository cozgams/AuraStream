package com.aurastream.app.data

import android.content.Context
import android.content.SharedPreferences
import android.util.Log
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.MultipartBody
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.asRequestBody
import java.io.File
import java.util.Locale
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlin.math.roundToLong

enum class GroqSlotStatus {
    UNCHECKED,
    ACTIVE,
    COOLDOWN,
    INVALID
}

data class GroqKeySlot(
    val rawKey: String,
    val maskedKey: String,
    val status: GroqSlotStatus = GroqSlotStatus.UNCHECKED,
    val statusMessage: String = "Saved",
    val cooldownUntilMs: Long = 0L,
    val requestsServed: Int = 0
)

data class GroqKeyState(
    val hasKey: Boolean = false,
    val maskedKey: String = "",
    val isVerified: Boolean = false,
    val isChecking: Boolean = false,
    val statusMessage: String = "Optional free keys for fast no-CC audio translation",
    val slots: List<GroqKeySlot> = emptyList()
) {
    val activeCount: Int get() = slots.count { it.status == GroqSlotStatus.ACTIVE }
}

/**
 * Free Groq Whisper (`whisper-large-v3-turbo`) audio-to-English speech translator with
 * Multi-Key Pool & Automatic 429 Rotation (up to 6 free Groq keys).
 *
 * When a video has NO burned-in English CC and no soft subtitles, Groq translates foreign
 * audio chunks directly into timestamped English dialogue in a few seconds
 * (`POST /openai/v1/audio/translations`), which is then diarized across speakers
 * (`F1`/`F2`/`F3`/`M1`/`M2`/`M3`) using the original episode audio track.
 *
 * Keys are entered by the user at runtime (`https://console.groq.com/keys`), stored encoded via
 * [AuraSecurityGuard], and never hardcoded in source code.
 *
 * This App Created by AAA. All rights reserved.
 */
object GroqWhisperTranslator {

    private const val TAG = "GroqWhisperTranslator"
    const val GROQ_CONSOLE_URL = "https://console.groq.com/keys"
    const val MAX_KEY_POOL_SIZE = 6
    private const val GROQ_TRANSLATIONS_URL = "https://api.groq.com/openai/v1/audio/translations"
    private const val GROQ_MODELS_URL = "https://api.groq.com/openai/v1/models"
    private const val MODEL_WHISPER = "whisper-large-v3-turbo"
    private const val PREFS_NAME = "aura_groq_key_prefs"
    private const val KEY_ENCODED_TOKEN = "groq_api_key_encoded"
    private const val KEY_ENCODED_POOL = "groq_api_key_pool_encoded"
    private const val COOLDOWN_MS = 65_000L
    private val GROQ_KEY_PREFIX = "gsk" + "_"
    private val GROQ_KEY_REGEX = Regex("^${GROQ_KEY_PREFIX}[A-Za-z0-9_-]{24,128}$")

    private val jsonParser = Json { ignoreUnknownKeys = true }

    private val httpClient: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(45, TimeUnit.SECONDS)
            .writeTimeout(30, TimeUnit.SECONDS)
            .build()
    }

    private val _state = MutableStateFlow(GroqKeyState())
    val state: StateFlow<GroqKeyState> = _state.asStateFlow()

    private val poolLock = Any()
    private val mutableSlots = mutableListOf<GroqKeySlot>()
    private val roundRobinCursor = AtomicInteger(0)

    @Volatile
    private var initialized = false

    /** Deterministic test hooks for JVM / Robolectric unit tests (never set in production). */
    internal var testTranslatorOverride: (suspend (File, Long) -> List<SubtitleCue>)? = null
    internal var testKeyVerifierOverride: (suspend (String) -> Pair<Int, String>)? = null

    fun ensureInitialized(context: Context?) {
        if (initialized || context == null) return
        synchronized(poolLock) {
            if (initialized) return
            val prefs = openPrefs(context)
            val loadedKeys = LinkedHashSet<String>()
            val encodedPool = prefs?.getString(KEY_ENCODED_POOL, "").orEmpty()
            if (encodedPool.isNotBlank()) {
                encodedPool.split('\n').forEach { token ->
                    val decoded = AuraSecurityGuard.decodeSecretTokenFromStorage(token.trim()).trim()
                    if (isValidGroqKeyFormat(decoded)) loadedKeys.add(decoded)
                }
            }
            val legacySingle = prefs?.getString(KEY_ENCODED_TOKEN, "").orEmpty()
            if (legacySingle.isNotBlank()) {
                val decoded = AuraSecurityGuard.decodeSecretTokenFromStorage(legacySingle).trim()
                if (isValidGroqKeyFormat(decoded)) loadedKeys.add(decoded)
            }
            mutableSlots.clear()
            loadedKeys.take(MAX_KEY_POOL_SIZE).forEach { key ->
                mutableSlots.add(
                    GroqKeySlot(
                        rawKey = key,
                        maskedKey = maskKey(key),
                        status = GroqSlotStatus.UNCHECKED,
                        statusMessage = "Ready for no-CC audio translation"
                    )
                )
            }
            publishStateLocked()
            initialized = true
        }
    }

    fun isValidGroqKeyFormat(raw: String): Boolean = GROQ_KEY_REGEX.matches(raw.trim())

    fun parseKeyTokens(rawInput: String): List<String> {
        return rawInput
            .split('\n', '\r', ',', ';', ' ', '\t')
            .map { it.trim() }
            .filter { isValidGroqKeyFormat(it) }
            .distinct()
    }

    fun maskKey(raw: String): String {
        val clean = raw.trim()
        if (clean.length <= 10) return "${GROQ_KEY_PREFIX}••••"
        return "${clean.take(7)}••••••${clean.takeLast(4)}"
    }

    fun hasUsableKey(context: Context? = null): Boolean {
        if (!initialized && context != null) ensureInitialized(context)
        val now = System.currentTimeMillis()
        synchronized(poolLock) {
            return mutableSlots.any { slot ->
                slot.status != GroqSlotStatus.INVALID &&
                    (slot.status != GroqSlotStatus.COOLDOWN || slot.cooldownUntilMs <= now)
            }
        }
    }

    /**
     * Adds one or more Groq keys (comma/newline separated) to the rotation pool.
     * Returns true if at least one valid key was accepted.
     */
    fun saveKey(context: Context?, rawKey: String): Boolean = addKeys(context, rawKey) > 0

    fun addKeys(context: Context?, rawInput: String): Int {
        val parsed = parseKeyTokens(rawInput)
        if (parsed.isEmpty()) return 0
        var added = 0
        synchronized(poolLock) {
            for (k in parsed) {
                if (mutableSlots.any { it.rawKey == k }) continue
                if (mutableSlots.size >= MAX_KEY_POOL_SIZE) break
                mutableSlots.add(
                    GroqKeySlot(
                        rawKey = k,
                        maskedKey = maskKey(k),
                        status = GroqSlotStatus.UNCHECKED,
                        statusMessage = "Saved · Ready for no-CC audio translation"
                    )
                )
                added++
            }
            if (added > 0 || mutableSlots.isNotEmpty()) {
                initialized = true
                persistLocked(context)
                publishStateLocked()
            }
        }
        return added.coerceAtLeast(if (parsed.any { k -> synchronized(poolLock) { mutableSlots.any { it.rawKey == k } } }) 1 else 0)
    }

    fun removeKey(context: Context?, rawKey: String) {
        synchronized(poolLock) {
            mutableSlots.removeAll { it.rawKey == rawKey }
            initialized = true
            persistLocked(context)
            publishStateLocked()
        }
    }

    fun clearKey(context: Context?) {
        synchronized(poolLock) {
            mutableSlots.clear()
            initialized = true
            context?.let { ctx ->
                openPrefs(ctx)?.edit()
                    ?.remove(KEY_ENCODED_TOKEN)
                    ?.remove(KEY_ENCODED_POOL)
                    ?.apply()
            }
            publishStateLocked()
        }
    }

    suspend fun verifySavedKey(context: Context? = null): Boolean = verifyAllKeys(context) > 0

    suspend fun verifyAllKeys(context: Context? = null): Int = withContext(Dispatchers.IO) {
        if (!initialized && context != null) ensureInitialized(context)
        val snapshot = synchronized(poolLock) { mutableSlots.toList() }
        if (snapshot.isEmpty()) {
            synchronized(poolLock) { publishStateLocked(isChecking = false) }
            return@withContext 0
        }
        synchronized(poolLock) { publishStateLocked(isChecking = true) }
        var verifiedCount = 0
        for (slot in snapshot) {
            val (status, msg) = verifySingleKeyInternal(slot.rawKey)
            if (status == GroqSlotStatus.ACTIVE) verifiedCount++
            synchronized(poolLock) {
                val idx = mutableSlots.indexOfFirst { it.rawKey == slot.rawKey }
                if (idx >= 0) {
                    mutableSlots[idx] = mutableSlots[idx].copy(
                        status = status,
                        statusMessage = msg,
                        cooldownUntilMs = if (status == GroqSlotStatus.COOLDOWN) System.currentTimeMillis() + COOLDOWN_MS else 0L
                    )
                }
            }
        }
        synchronized(poolLock) { publishStateLocked(isChecking = false) }
        verifiedCount
    }

    private suspend fun verifySingleKeyInternal(key: String): Pair<GroqSlotStatus, String> {
        return try {
            val (code, body) = testKeyVerifierOverride?.invoke(key) ?: run {
                val req = Request.Builder()
                    .url(GROQ_MODELS_URL)
                    .header("Authorization", "Bearer $key")
                    .get()
                    .build()
                httpClient.newCall(req).execute().use { resp ->
                    resp.code to resp.body?.string().orEmpty()
                }
            }
            when {
                code in 200..299 -> GroqSlotStatus.ACTIVE to "Active · Whisper v3 Turbo ready"
                code == 401 || code == 403 -> GroqSlotStatus.INVALID to "Invalid Groq key (HTTP $code)"
                code == 429 -> GroqSlotStatus.COOLDOWN to "Rate limited (HTTP 429 · cooling down)"
                else -> GroqSlotStatus.UNCHECKED to "Check failed (HTTP $code): ${body.take(48)}"
            }
        } catch (ce: CancellationException) {
            throw ce
        } catch (t: Throwable) {
            GroqSlotStatus.UNCHECKED to "Network error: ${t.message?.take(48) ?: "unreachable"}"
        }
    }

    internal fun selectRotationOrder(nowMs: Long = System.currentTimeMillis()): List<GroqKeySlot> {
        synchronized(poolLock) {
            // Auto-recover any expired cooldown slots
            for (i in mutableSlots.indices) {
                val s = mutableSlots[i]
                if (s.status == GroqSlotStatus.COOLDOWN && s.cooldownUntilMs <= nowMs) {
                    mutableSlots[i] = s.copy(status = GroqSlotStatus.ACTIVE, cooldownUntilMs = 0L, statusMessage = "Cooldown cleared")
                }
            }
            val eligible = mutableSlots.filter {
                it.status != GroqSlotStatus.INVALID &&
                    (it.status != GroqSlotStatus.COOLDOWN || it.cooldownUntilMs <= nowMs)
            }
            if (eligible.size <= 1) return eligible
            val start = Math.floorMod(roundRobinCursor.getAndIncrement(), eligible.size)
            return List(eligible.size) { offset -> eligible[(start + offset) % eligible.size] }
        }
    }

    internal fun markSlotCooldown(rawKey: String, cooldownMs: Long = COOLDOWN_MS) {
        synchronized(poolLock) {
            val idx = mutableSlots.indexOfFirst { it.rawKey == rawKey }
            if (idx >= 0) {
                mutableSlots[idx] = mutableSlots[idx].copy(
                    status = GroqSlotStatus.COOLDOWN,
                    cooldownUntilMs = System.currentTimeMillis() + cooldownMs,
                    statusMessage = "Rate limited · auto-rotated"
                )
                publishStateLocked()
            }
        }
    }

    private fun markSlotInvalid(rawKey: String, code: Int) {
        synchronized(poolLock) {
            val idx = mutableSlots.indexOfFirst { it.rawKey == rawKey }
            if (idx >= 0) {
                mutableSlots[idx] = mutableSlots[idx].copy(
                    status = GroqSlotStatus.INVALID,
                    statusMessage = "Rejected (HTTP $code)"
                )
                publishStateLocked()
            }
        }
    }

    private fun markSlotSuccess(rawKey: String) {
        synchronized(poolLock) {
            val idx = mutableSlots.indexOfFirst { it.rawKey == rawKey }
            if (idx >= 0) {
                val cur = mutableSlots[idx]
                mutableSlots[idx] = cur.copy(
                    status = GroqSlotStatus.ACTIVE,
                    cooldownUntilMs = 0L,
                    requestsServed = cur.requestsServed + 1,
                    statusMessage = "Active · ${cur.requestsServed + 1} reqs"
                )
                publishStateLocked()
            }
        }
    }

    /**
     * Translates a foreign audio chunk file (WAV / M4A / MP3 / AAC) into timestamped English
     * [SubtitleCue] segments anchored at [chunkStartMs], automatically rotating across saved
     * Groq keys on HTTP 429 rate limits.
     */
    suspend fun translateAudioChunkToEnglishCues(
        context: Context?,
        audioFile: File,
        chunkStartMs: Long,
        chunkDurationMs: Long
    ): List<SubtitleCue> = withContext(Dispatchers.IO) {
        if (!audioFile.exists() || audioFile.length() <= 64L) return@withContext emptyList()
        testTranslatorOverride?.let { override ->
            return@withContext override(audioFile, chunkStartMs)
        }
        if (!initialized && context != null) ensureInitialized(context)
        val candidates = selectRotationOrder()
        if (candidates.isEmpty()) return@withContext emptyList()

        val ext = audioFile.extension.lowercase(Locale.US).ifBlank { "wav" }
        val mime = when (ext) {
            "wav" -> "audio/wav"
            "m4a", "mp4" -> "audio/mp4"
            "mp3" -> "audio/mpeg"
            "ogg", "opus" -> "audio/ogg"
            else -> "audio/wav"
        }

        for (slot in candidates) {
            val body = MultipartBody.Builder()
                .setType(MultipartBody.FORM)
                .addFormDataPart(
                    "file",
                    "chunk.$ext",
                    audioFile.asRequestBody(mime.toMediaType())
                )
                .addFormDataPart("model", MODEL_WHISPER)
                .addFormDataPart("response_format", "verbose_json")
                .addFormDataPart("temperature", "0")
                .build()

            val request = Request.Builder()
                .url(GROQ_TRANSLATIONS_URL)
                .header("Authorization", "Bearer ${slot.rawKey}")
                .post(body)
                .build()

            try {
                httpClient.newCall(request).execute().use { response ->
                    val rawBody = response.body?.string().orEmpty()
                    when {
                        response.isSuccessful -> {
                            markSlotSuccess(slot.rawKey)
                            return@withContext parseVerboseJsonToCues(rawBody, chunkStartMs, chunkDurationMs)
                        }
                        response.code == 429 -> {
                            Log.w(TAG, "Groq slot ${slot.maskedKey} hit HTTP 429 — rotating to next key")
                            markSlotCooldown(slot.rawKey)
                        }
                        response.code == 401 || response.code == 403 -> {
                            Log.w(TAG, "Groq slot ${slot.maskedKey} rejected (HTTP ${response.code})")
                            markSlotInvalid(slot.rawKey, response.code)
                        }
                        else -> {
                            Log.w(TAG, "Groq Whisper HTTP ${response.code}: ${rawBody.take(180)}")
                        }
                    }
                }
            } catch (ce: CancellationException) {
                throw ce
            } catch (t: Throwable) {
                Log.w(TAG, "Groq Whisper translation failed on ${slot.maskedKey}: ${t.message}")
            }
        }
        emptyList()
    }

    internal fun parseVerboseJsonToCues(
        rawJson: String,
        chunkStartMs: Long,
        chunkDurationMs: Long
    ): List<SubtitleCue> {
        if (rawJson.isBlank()) return emptyList()
        val root = runCatching { jsonParser.parseToJsonElement(rawJson).jsonObject }.getOrNull()
            ?: return emptyList()
        val segments = root["segments"]?.jsonArray
        val upperBoundMs = chunkStartMs + chunkDurationMs.coerceAtLeast(5_000L) + 3_000L
        val cues = mutableListOf<SubtitleCue>()

        if (segments != null && segments.isNotEmpty()) {
            for (el in segments) {
                val obj = runCatching { el.jsonObject }.getOrNull() ?: continue
                val startSec = obj["start"]?.jsonPrimitive?.doubleOrNull ?: continue
                val endSec = obj["end"]?.jsonPrimitive?.doubleOrNull ?: (startSec + 1.5)
                val rawText = obj["text"]?.jsonPrimitive?.content.orEmpty()
                val clean = OfflineVoiceDubber.sanitizeEnglishLine(rawText)
                if (clean.length < 2 || clean.none { it.isLetter() }) continue
                val gStart = (chunkStartMs + (startSec * 1000.0).roundToLong()).coerceIn(chunkStartMs, upperBoundMs)
                val gEnd = maxOf(
                    gStart + 500L,
                    (chunkStartMs + (endSec * 1000.0).roundToLong()).coerceAtMost(upperBoundMs + 1_000L)
                )
                cues.add(SubtitleCue(startMs = gStart, endMs = gEnd, text = clean))
            }
        }
        if (cues.isEmpty()) {
            val wholeText = OfflineVoiceDubber.sanitizeEnglishLine(
                root["text"]?.jsonPrimitive?.content.orEmpty()
            )
            if (wholeText.length >= 2 && wholeText.any { it.isLetter() }) {
                cues.add(
                    SubtitleCue(
                        startMs = chunkStartMs,
                        endMs = chunkStartMs + chunkDurationMs.coerceAtLeast(1_500L),
                        text = wholeText
                    )
                )
            }
        }
        return cues
    }

    internal fun resetForTests() {
        synchronized(poolLock) {
            mutableSlots.clear()
            roundRobinCursor.set(0)
            initialized = false
            testTranslatorOverride = null
            testKeyVerifierOverride = null
            _state.value = GroqKeyState()
        }
    }

    private fun persistLocked(context: Context?) {
        val ctx = context ?: return
        val encodedLines = mutableSlots.joinToString("\n") {
            AuraSecurityGuard.encodeSecretTokenForStorage(it.rawKey)
        }
        openPrefs(ctx)?.edit()
            ?.putString(KEY_ENCODED_POOL, encodedLines)
            ?.remove(KEY_ENCODED_TOKEN)
            ?.apply()
    }

    private fun publishStateLocked(isChecking: Boolean = false) {
        val snap = mutableSlots.toList()
        val activeCnt = snap.count { it.status == GroqSlotStatus.ACTIVE }
        val usableCnt = snap.count { it.status != GroqSlotStatus.INVALID }
        val statusMsg = when {
            isChecking -> "Verifying ${snap.size} Groq Whisper key(s)..."
            snap.isEmpty() -> "Optional free keys for fast no-CC audio translation"
            activeCnt > 0 -> "$activeCnt of ${snap.size} Groq key(s) active · Auto-rotation on"
            usableCnt > 0 -> "${snap.size} Groq key(s) saved · Ready for no-CC translation"
            else -> "All saved Groq keys rejected · Paste a fresh key"
        }
        _state.value = GroqKeyState(
            hasKey = usableCnt > 0,
            maskedKey = snap.firstOrNull()?.maskedKey.orEmpty(),
            isVerified = activeCnt > 0,
            isChecking = isChecking,
            statusMessage = statusMsg,
            slots = snap
        )
    }

    private fun openPrefs(context: Context): SharedPreferences? =
        runCatching { context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE) }.getOrNull()
}
