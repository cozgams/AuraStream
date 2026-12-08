package com.aurastream.app.data

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import java.io.IOException
import java.util.Base64
import java.util.Locale
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import kotlin.coroutines.coroutineContext

enum class GeminiKeyStatus {
    ACTIVE_GREEN,
    COOLDOWN_AMBER,
    INVALID_RED,
    CHECKING,
    UNCHECKED
}

data class GeminiKeySlot(
    val rawKey: String,
    val maskedKey: String,
    val status: GeminiKeyStatus = GeminiKeyStatus.UNCHECKED,
    val latencyMs: Long = 0L,
    val statusMessage: String = "Ready to verify",
    val requestsServed: Int = 0,
    val cooldownUntilMs: Long = 0L,
    val lastVerifiedAtMs: Long = 0L
) {
    fun isCurrentlyCoolingDown(nowMs: Long = System.currentTimeMillis()): Boolean =
        cooldownUntilMs > nowMs

    fun effectiveStatus(nowMs: Long = System.currentTimeMillis()): GeminiKeyStatus {
        return when {
            status == GeminiKeyStatus.CHECKING -> GeminiKeyStatus.CHECKING
            status == GeminiKeyStatus.INVALID_RED -> GeminiKeyStatus.INVALID_RED
            isCurrentlyCoolingDown(nowMs) -> GeminiKeyStatus.COOLDOWN_AMBER
            status == GeminiKeyStatus.COOLDOWN_AMBER -> {
                if (lastVerifiedAtMs > 0L) GeminiKeyStatus.ACTIVE_GREEN else GeminiKeyStatus.UNCHECKED
            }
            else -> status
        }
    }

    fun isUsableForRotation(nowMs: Long = System.currentTimeMillis()): Boolean =
        status != GeminiKeyStatus.INVALID_RED && !isCurrentlyCoolingDown(nowMs)
}

data class GeminiKeyPoolState(
    val slots: List<GeminiKeySlot> = emptyList(),
    val isCheckingAll: Boolean = false,
    val lastCheckSummary: String = ""
) {
    val hasAnyKey: Boolean
        get() = slots.isNotEmpty()

    fun activeGreenCountAt(nowMs: Long = System.currentTimeMillis()): Int =
        slots.count { it.effectiveStatus(nowMs) == GeminiKeyStatus.ACTIVE_GREEN }

    val activeGreenCount: Int
        get() = activeGreenCountAt()

    val usableKeyCount: Int
        get() {
            val now = System.currentTimeMillis()
            return slots.count { it.isUsableForRotation(now) }
        }

    fun overallStatusAt(nowMs: Long = System.currentTimeMillis()): GeminiKeyStatus {
        return when {
            slots.isEmpty() -> GeminiKeyStatus.INVALID_RED
            slots.any { it.effectiveStatus(nowMs) == GeminiKeyStatus.CHECKING } -> GeminiKeyStatus.CHECKING
            slots.any { it.effectiveStatus(nowMs) == GeminiKeyStatus.ACTIVE_GREEN } ->
                GeminiKeyStatus.ACTIVE_GREEN
            slots.any { it.effectiveStatus(nowMs) == GeminiKeyStatus.COOLDOWN_AMBER } ->
                GeminiKeyStatus.COOLDOWN_AMBER
            slots.any { it.effectiveStatus(nowMs) == GeminiKeyStatus.UNCHECKED } ->
                GeminiKeyStatus.UNCHECKED
            else -> GeminiKeyStatus.INVALID_RED
        }
    }

    val overallStatus: GeminiKeyStatus
        get() = overallStatusAt()

    val overallHeadline: String
        get() = when (overallStatus) {
            GeminiKeyStatus.ACTIVE_GREEN -> {
                val green = activeGreenCount.coerceAtLeast(1)
                "ACTIVE ($green/${slots.size} KEYS READY) - AUTO-ROTATION ON"
            }
            GeminiKeyStatus.COOLDOWN_AMBER ->
                "RATE-LIMIT COOLDOWN - AUTO-ROTATING POOL"
            GeminiKeyStatus.CHECKING ->
                "VERIFYING GOOGLE AI STUDIO KEYS..."
            GeminiKeyStatus.UNCHECKED ->
                "${slots.size} KEY(S) LOADED - TAP CHECK TO VERIFY"
            GeminiKeyStatus.INVALID_RED ->
                if (slots.isEmpty()) "NO API KEY ADDED - ADD FREE GOOGLE AI STUDIO KEY"
                else "ALL KEYS INVALID OR EXPIRED - CHECK KEYS"
        }
}

class GeminiKeyHttpException(
    val httpCode: Int,
    override val message: String
) : Exception(message)

/**
 * Multi-API-Key Pool Manager, Live Health Checker, and Proxy-Style Rate-Limit Rotation Engine.
 *
 * - Public Edition (`AuraAdsManager.isAdsEnabled == true`):
 *   Firebase AI Logic (`Firebase.ai`) is strictly disabled so public users never consume the owner's
 *   Firebase AI quota. All AI translation, search expansion, and English voice dubbing run through
 *   the user's own Google AI Studio API Key Pool (`https://aistudio.google.com/apikey`).
 * - Personal Edition (`AuraAdsManager.isAdsEnabled == false`):
 *   Keeps Firebase AI Logic active by default, while also allowing an optional Multi-Key Pool override.
 *
 * This App Created by AAA. All rights reserved.
 */
object AuraGeminiKeyManager {

    const val GOOGLE_AI_STUDIO_KEY_URL = "https://aistudio.google.com/apikey"
    const val MAX_KEY_POOL_SIZE = 20
    const val RATE_LIMIT_COOLDOWN_MS = 60_000L

    const val MODEL_PRIMARY = "gemini-4-hydrogen"
    const val MODEL_FAST_LITE = "gemini-3.5-flash-lite"
    const val MODEL_TTS = "gemini-3.1-flash-tts-preview"
    const val MODEL_FALLBACK_FLASH = "gemini-2.5-flash"
    const val MODEL_FALLBACK_FLASH_LITE = "gemini-2.5-flash-lite"
    const val MODEL_FALLBACK_TTS = "gemini-2.5-flash-preview-tts"

    private const val GEMINI_API_BASE = "https://generativelanguage.googleapis.com/v1beta/models"
    private const val VERTEX_EXPRESS_API_BASE = "https://aiplatform.googleapis.com/v1beta1/publishers/google/models"
    private val JSON_MEDIA_TYPE = "application/json; charset=utf-8".toMediaType()
    private val KEY_PREFIX_CLASSIC = "AI" + "za"
    private val KEY_PREFIX_MODERN = "A" + "Q."
    private val KEY_PREFIX_MODERN_ESCAPED = "A" + "Q\\."
    private val KEY_FORMAT_REGEX = Regex(
        "^(?:${KEY_PREFIX_CLASSIC}[0-9A-Za-z_-]{31,64}|${KEY_PREFIX_MODERN_ESCAPED}[0-9A-Za-z_.-]{24,128})$"
    )
    private val KEY_EXTRACT_REGEX = Regex(
        "(?:${KEY_PREFIX_CLASSIC}[0-9A-Za-z_-]{31,64}|${KEY_PREFIX_MODERN_ESCAPED}[0-9A-Za-z_.-]{24,128})"
    )
    private val KEY_QUERY_REDACT_REGEX = Regex(
        "(key=)(?:${KEY_PREFIX_CLASSIC}[0-9A-Za-z_-]+|${KEY_PREFIX_MODERN_ESCAPED}[0-9A-Za-z_.-]+)",
        RegexOption.IGNORE_CASE
    )
    private val BARE_CLASSIC_KEY_REDACT_REGEX = Regex("${KEY_PREFIX_CLASSIC}[0-9A-Za-z_-]{20,}")
    private val BARE_MODERN_KEY_REDACT_REGEX = Regex("${KEY_PREFIX_MODERN_ESCAPED}[0-9A-Za-z_.-]{20,}")

    private const val REST_MODEL_404_TTL_MS = 10 * 60 * 1000L
    private val unavailableRestModelUntilMs = java.util.concurrent.ConcurrentHashMap<String, Long>()

    private fun isRestModelTemporarilyUnavailable(modelName: String, nowMs: Long = System.currentTimeMillis()): Boolean {
        val until = unavailableRestModelUntilMs[modelName] ?: return false
        if (nowMs >= until) {
            unavailableRestModelUntilMs.remove(modelName)
            return false
        }
        return true
    }

    private fun markRestModelUnavailable(modelName: String, nowMs: Long = System.currentTimeMillis()) {
        unavailableRestModelUntilMs[modelName] = nowMs + REST_MODEL_404_TTL_MS
    }

    internal fun thinkingLevelForModel(modelName: String): String? = when (modelName.trim().lowercase(Locale.US)) {
        MODEL_PRIMARY -> "LOW"
        MODEL_FAST_LITE -> "MINIMAL"
        else -> null
    }

    internal fun sanitizeSensitiveKeyInfo(raw: String?): String {
        if (raw.isNullOrBlank()) return ""
        return raw
            .replace(KEY_QUERY_REDACT_REGEX, "$1***")
            .replace(BARE_CLASSIC_KEY_REDACT_REGEX, "$KEY_PREFIX_CLASSIC***")
            .replace(BARE_MODERN_KEY_REDACT_REGEX, "${KEY_PREFIX_MODERN}***")
            .trim()
    }

    internal fun isApiKeyRejectionError(httpCode: Int, message: String?): Boolean {
        if (httpCode == 401 || httpCode == 403) return true
        if (httpCode != 400) return false
        val lower = message.orEmpty().lowercase(Locale.US)
        return "api_key_invalid" in lower ||
            "api key not valid" in lower ||
            "invalid api key" in lower ||
            "api key expired" in lower ||
            "key expired" in lower ||
            "api_key_service_blocked" in lower ||
            "permission denied" in lower ||
            "api key is required" in lower
    }

    const val FIREBASE_APP_CHECK_COOLDOWN_MS = 10 * 60_000L
    private val roundRobinCursor = AtomicInteger(0)
    private val poolLock = Any()
    private val firebaseAppCheckBlockedUntilMs = AtomicLong(0L)

    private val _poolState = MutableStateFlow(GeminiKeyPoolState())
    val poolState: StateFlow<GeminiKeyPoolState> = _poolState.asStateFlow()

    /**
     * Optional test verifier override for deterministic unit tests without live network calls.
     * Signature: `(rawKey: String) -> Pair<Int, String>` where `first` is HTTP status (200, 429, 400, etc.)
     * and `second` is response/error body.
     */
    @Volatile
    internal var testKeyVerifierOverride: (suspend (String) -> Pair<Int, String>)? = null

    /**
     * Optional test override for `AuraAdsManager.isAdsEnabled` in unit tests.
     */
    @Volatile
    internal var testAdsEnabledOverride: Boolean? = null

    fun isPublicAdsEdition(): Boolean =
        testAdsEnabledOverride ?: AuraAdsManager.isAdsEnabled

    /**
     * Returns whether Firebase AI Logic (`Firebase.ai`) is allowed.
     * - Public Edition (`isPublicAdsEdition() == true`): NEVER allowed (`false`).
     * - Personal Edition (`isPublicAdsEdition() == false`): Allowed (`true`).
     */
    fun shouldUseFirebaseAiLogic(): Boolean = !isPublicAdsEdition()

    /**
     * Returns true only when `Firebase.ai` is permitted by edition rules AND a default
     * `FirebaseApp` is initialized at runtime (i.e. `google-services.json` was present at build time).
     */
    fun isFirebaseAiAvailable(context: android.content.Context? = null): Boolean {
        if (!shouldUseFirebaseAiLogic()) return false
        return runCatching {
            val apps = if (context != null) {
                com.google.firebase.FirebaseApp.getApps(context)
            } else {
                listOfNotNull(runCatching { com.google.firebase.FirebaseApp.getInstance() }.getOrNull())
            }
            apps.isNotEmpty()
        }.getOrDefault(false)
    }

    fun markFirebaseAppCheckFailed(
        cooldownMs: Long = FIREBASE_APP_CHECK_COOLDOWN_MS,
        nowMs: Long = System.currentTimeMillis()
    ) {
        firebaseAppCheckBlockedUntilMs.set(nowMs + cooldownMs.coerceAtLeast(1_000L))
    }

    fun clearFirebaseAppCheckCooldown() {
        firebaseAppCheckBlockedUntilMs.set(0L)
    }

    fun isFirebaseAppCheckBlocked(nowMs: Long = System.currentTimeMillis()): Boolean =
        firebaseAppCheckBlockedUntilMs.get() > nowMs

    fun canCallFirebaseAiNow(
        context: android.content.Context? = null,
        nowMs: Long = System.currentTimeMillis()
    ): Boolean = isFirebaseAiAvailable(context) && !isFirebaseAppCheckBlocked(nowMs)

    fun hasActiveOrUsableKey(nowMs: Long = System.currentTimeMillis()): Boolean =
        _poolState.value.slots.any { it.isUsableForRotation(nowMs) }

    fun getRawKeys(): List<String> =
        _poolState.value.slots.map { it.rawKey }

    fun primaryRawKey(): String =
        _poolState.value.slots.firstOrNull()?.rawKey.orEmpty()

    fun isValidGeminiKeyFormat(rawKey: String): Boolean =
        KEY_FORMAT_REGEX.matches(rawKey.trim())

    fun maskKey(rawKey: String): String {
        val clean = rawKey.trim()
        if (clean.length <= 10) return "$KEY_PREFIX_CLASSIC••••"
        return "${clean.take(6)}••••••${clean.takeLast(4)}"
    }

    /**
     * Extracts one or more Google AI Studio API keys from single or bulk-pasted input
     * (separated by newlines, commas, semicolons, or whitespace).
     */
    fun parseBulkKeys(rawInput: String): List<String> {
        val trimmed = rawInput.trim()
        if (trimmed.isEmpty()) return emptyList()
        val matched = KEY_EXTRACT_REGEX.findAll(trimmed).map { it.value.trim() }.toList()
        if (matched.isNotEmpty()) {
            return matched.distinct().take(MAX_KEY_POOL_SIZE)
        }
        return trimmed
            .split(Regex("[\\s,;\\n\\r]+"))
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .distinct()
            .take(MAX_KEY_POOL_SIZE)
    }

    /**
     * Replaces or merges the in-memory key pool from persisted local storage or Firebase Firestore.
     * Preserves existing verification statuses for keys that are already in the pool.
     */
    fun syncKeysFromStorage(primaryKey: String, keyList: List<String>) {
        val mergedKeys = linkedSetOf<String>()
        keyList.forEach { k ->
            val clean = k.trim()
            if (clean.isNotEmpty()) mergedKeys.add(clean)
        }
        val cleanPrimary = primaryKey.trim()
        if (cleanPrimary.isNotEmpty()) mergedKeys.add(cleanPrimary)

        val finalKeys = mergedKeys.take(MAX_KEY_POOL_SIZE)
        synchronized(poolLock) {
            val currentByKey = _poolState.value.slots.associateBy { it.rawKey }
            val updatedSlots = finalKeys.map { key ->
                val validFmt = isValidGeminiKeyFormat(key)
                val existing = currentByKey[key]
                if (existing != null && (validFmt || existing.status == GeminiKeyStatus.INVALID_RED)) {
                    // Upgrade previously rejected modern AQ. keys from INVALID_RED to UNCHECKED
                    if (validFmt && existing.status == GeminiKeyStatus.INVALID_RED &&
                        existing.statusMessage.startsWith("Invalid", ignoreCase = true)
                    ) {
                        existing.copy(
                            status = GeminiKeyStatus.UNCHECKED,
                            statusMessage = "Saved in vault"
                        )
                    } else {
                        existing
                    }
                } else {
                    GeminiKeySlot(
                        rawKey = key,
                        maskedKey = maskKey(key),
                        status = if (validFmt) GeminiKeyStatus.UNCHECKED else GeminiKeyStatus.INVALID_RED,
                        statusMessage = if (validFmt) {
                            "Saved in vault"
                        } else {
                            "Invalid key format (must start with $KEY_PREFIX_CLASSIC or $KEY_PREFIX_MODERN)"
                        }
                    )
                }
            }
            _poolState.value = _poolState.value.copy(slots = updatedSlots)
        }
    }

    /**
     * Adds one or more keys (single or bulk-pasted) to the pool and immediately verifies them.
     * Returns the updated list of raw keys for persistence.
     */
    suspend fun addAndVerifyKeys(rawInput: String): List<String> {
        val parsed = parseBulkKeys(rawInput)
        if (parsed.isEmpty()) return getRawKeys()

        synchronized(poolLock) {
            val existingByKey = _poolState.value.slots.associateBy { it.rawKey }.toMutableMap()
            for (k in parsed) {
                if (existingByKey.size >= MAX_KEY_POOL_SIZE && !existingByKey.containsKey(k)) continue
                existingByKey[k] = GeminiKeySlot(
                    rawKey = k,
                    maskedKey = maskKey(k),
                    status = GeminiKeyStatus.CHECKING,
                    statusMessage = "Checking with Google AI Studio..."
                )
            }
            _poolState.value = _poolState.value.copy(
                slots = existingByKey.values.toList(),
                isCheckingAll = true
            )
        }

        coroutineScope {
            parsed.map { key ->
                async(Dispatchers.IO) {
                    verifySingleKey(key)
                }
            }.awaitAll()
        }

        synchronized(poolLock) {
            val greenCount = _poolState.value.activeGreenCount
            val total = _poolState.value.slots.size
            _poolState.value = _poolState.value.copy(
                isCheckingAll = false,
                lastCheckSummary = "$greenCount of $total key(s) active"
            )
        }
        return getRawKeys()
    }

    fun removeKey(rawKey: String): List<String> {
        val target = rawKey.trim()
        synchronized(poolLock) {
            val remaining = _poolState.value.slots.filterNot { it.rawKey == target }
            _poolState.value = _poolState.value.copy(
                slots = remaining,
                lastCheckSummary = if (remaining.isEmpty()) "All keys cleared" else "${remaining.size} key(s) in pool"
            )
        }
        return getRawKeys()
    }

    fun clearAllKeys() {
        synchronized(poolLock) {
            _poolState.value = GeminiKeyPoolState()
        }
        roundRobinCursor.set(0)
    }

    /**
     * Verifies all keys currently in the pool in parallel and updates their Green / Amber / Red badges.
     */
    suspend fun verifyAllKeys(): GeminiKeyPoolState {
        val keysToVerify = synchronized(poolLock) {
            val current = _poolState.value.slots
            if (current.isEmpty()) return _poolState.value
            _poolState.value = _poolState.value.copy(
                slots = current.map { it.copy(status = GeminiKeyStatus.CHECKING, statusMessage = "Checking...") },
                isCheckingAll = true
            )
            current.map { it.rawKey }
        }

        coroutineScope {
            keysToVerify.map { key ->
                async(Dispatchers.IO) {
                    verifySingleKey(key)
                }
            }.awaitAll()
        }

        synchronized(poolLock) {
            val green = _poolState.value.activeGreenCount
            val total = _poolState.value.slots.size
            _poolState.value = _poolState.value.copy(
                isCheckingAll = false,
                lastCheckSummary = "Checked $total key(s): $green active"
            )
            return _poolState.value
        }
    }

    /**
     * Performs a live health check on a single Google AI Studio API key.
     * - HTTP 200 -> `ACTIVE_GREEN` with latency in ms.
     * - HTTP 429 -> `COOLDOWN_AMBER` (valid key currently rate-limited, 60s cooldown).
     * - HTTP 400 / 403 / format failure -> `INVALID_RED`.
     */
    suspend fun verifySingleKey(rawKey: String): GeminiKeySlot = withContext(Dispatchers.IO) {
        val cleanKey = rawKey.trim()
        if (!isValidGeminiKeyFormat(cleanKey)) {
            val invalidSlot = GeminiKeySlot(
                rawKey = cleanKey,
                maskedKey = maskKey(cleanKey),
                status = GeminiKeyStatus.INVALID_RED,
                latencyMs = 0L,
                statusMessage = "Invalid format (must start with $KEY_PREFIX_CLASSIC or $KEY_PREFIX_MODERN)",
                lastVerifiedAtMs = System.currentTimeMillis()
            )
            updateSlotInPool(invalidSlot)
            return@withContext invalidSlot
        }

        updateSlotStatus(cleanKey, GeminiKeyStatus.CHECKING, "Verifying key...")
        val startedAt = System.currentTimeMillis()

        val resultSlot = try {
            val (httpCode, bodyText) = executeVerificationPing(cleanKey)
            val elapsedMs = (System.currentTimeMillis() - startedAt).coerceAtLeast(1L)
            val now = System.currentTimeMillis()
            val previousServed = _poolState.value.slots.firstOrNull { it.rawKey == cleanKey }?.requestsServed ?: 0

            when {
                httpCode in 200..299 -> GeminiKeySlot(
                    rawKey = cleanKey,
                    maskedKey = maskKey(cleanKey),
                    status = GeminiKeyStatus.ACTIVE_GREEN,
                    latencyMs = elapsedMs,
                    statusMessage = "ACTIVE • ${elapsedMs}ms",
                    requestsServed = previousServed,
                    cooldownUntilMs = 0L,
                    lastVerifiedAtMs = now
                )
                httpCode == 429 -> GeminiKeySlot(
                    rawKey = cleanKey,
                    maskedKey = maskKey(cleanKey),
                    status = GeminiKeyStatus.COOLDOWN_AMBER,
                    latencyMs = elapsedMs,
                    statusMessage = "VALID • Rate-limit cooldown (60s)",
                    requestsServed = previousServed,
                    cooldownUntilMs = now + RATE_LIMIT_COOLDOWN_MS,
                    lastVerifiedAtMs = now
                )
                httpCode == 400 || httpCode == 401 || httpCode == 403 -> {
                    val detail = sanitizeSensitiveKeyInfo(extractApiErrorMessage(bodyText))
                        .ifBlank { "Invalid or disabled API key ($httpCode)" }
                    GeminiKeySlot(
                        rawKey = cleanKey,
                        maskedKey = maskKey(cleanKey),
                        status = GeminiKeyStatus.INVALID_RED,
                        latencyMs = elapsedMs,
                        statusMessage = "INACTIVE • ${detail.take(64)}",
                        requestsServed = previousServed,
                        cooldownUntilMs = 0L,
                        lastVerifiedAtMs = now
                    )
                }
                else -> GeminiKeySlot(
                    rawKey = cleanKey,
                    maskedKey = maskKey(cleanKey),
                    status = GeminiKeyStatus.COOLDOWN_AMBER,
                    latencyMs = elapsedMs,
                    statusMessage = "Temporarily unreachable (HTTP $httpCode)",
                    requestsServed = previousServed,
                    cooldownUntilMs = now + 15_000L,
                    lastVerifiedAtMs = now
                )
            }
        } catch (ce: CancellationException) {
            throw ce
        } catch (e: Exception) {
            val elapsedMs = (System.currentTimeMillis() - startedAt).coerceAtLeast(1L)
            val previousServed = _poolState.value.slots.firstOrNull { it.rawKey == cleanKey }?.requestsServed ?: 0
            val safeError = sanitizeSensitiveKeyInfo(e.message).ifBlank { "Check network/proxy" }
            val isNetworkError = e is java.io.IOException
            GeminiKeySlot(
                rawKey = cleanKey,
                maskedKey = maskKey(cleanKey),
                status = if (isNetworkError) GeminiKeyStatus.COOLDOWN_AMBER else GeminiKeyStatus.INVALID_RED,
                latencyMs = elapsedMs,
                statusMessage = if (isNetworkError) {
                    "Network unreachable: ${safeError.take(48)}"
                } else {
                    "Connection failed: ${safeError.take(60)}"
                },
                requestsServed = previousServed,
                cooldownUntilMs = if (isNetworkError) System.currentTimeMillis() + 10_000L else 0L,
                lastVerifiedAtMs = System.currentTimeMillis()
            )
        }

        updateSlotInPool(resultSlot)
        resultSlot
    }

    /**
     * Executes an AI operation across the user's Multi-Key Pool using round-robin load balancing
     * and automatic proxy-style failover on HTTP 429 (QuotaExceeded) or transient 503 errors.
     */
    suspend fun <T> executeWithKeyRotation(
        nowMsProvider: () -> Long = { System.currentTimeMillis() },
        block: suspend (apiKey: String) -> T
    ): T {
        val now = nowMsProvider()
        val orderedCandidates = selectOrderedCandidateKeys(now)
        if (orderedCandidates.isEmpty()) {
            throw IllegalStateException("No usable Google AI Studio API keys in pool.")
        }

        var lastError: Throwable? = null
        for (candidateKey in orderedCandidates) {
            try {
                val result = block(candidateKey)
                markKeyRequestSucceeded(candidateKey, nowMsProvider())
                return result
            } catch (ce: CancellationException) {
                throw ce
            } catch (e: GeminiKeyHttpException) {
                lastError = e
                when {
                    e.httpCode == 429 || e.httpCode == 503 || e.httpCode == 504 -> {
                        markKeyRateLimited(candidateKey, e.httpCode, nowMsProvider())
                        // Continue immediately to the next key in the pool!
                    }
                    isApiKeyRejectionError(e.httpCode, e.message) -> {
                        markKeyInvalid(candidateKey, e.message, nowMsProvider())
                        // Continue immediately to the next key in the pool!
                    }
                    else -> throw e
                }
            } catch (e: Exception) {
                lastError = e
                val safeMsg = sanitizeSensitiveKeyInfo(e.message)
                val msg = safeMsg.lowercase(Locale.US)
                if ("429" in msg || "quota" in msg || "rate limit" in msg || "resource_exhausted" in msg) {
                    markKeyRateLimited(candidateKey, 429, nowMsProvider())
                } else if ("401" in msg || "403" in msg || "api_key_invalid" in msg || "invalid api key" in msg || "api key not valid" in msg) {
                    markKeyInvalid(candidateKey, safeMsg.ifBlank { "Invalid API key" }, nowMsProvider())
                } else {
                    throw e
                }
            }
        }
        throw lastError ?: IllegalStateException("All Google AI Studio API keys in pool are currently rate-limited or invalid.")
    }

    /**
     * Calls Google AI Studio REST API (`gemini-4-hydrogen` with `ThinkingLevel.LOW` +
     * `gemini-3.5-flash-lite` with `ThinkingLevel.MINIMAL` automatic failover) across the rotated
     * Multi-Key Pool for text, structured JSON, or multimodal audio transcription.
     */
    suspend fun generateTextOrJsonWithPool(
        prompt: String,
        systemInstruction: String? = null,
        responseMimeType: String = "application/json",
        inlineAudioBytes: ByteArray? = null,
        inlineAudioMimeType: String? = null,
        maxOutputTokens: Int = 4096,
        timeoutSec: Long = 35L,
        preferFastLite: Boolean = false
    ): String = withContext(Dispatchers.IO) {
        val baseModels = if (preferFastLite) {
            listOf(MODEL_FAST_LITE, MODEL_PRIMARY, MODEL_FALLBACK_FLASH_LITE, MODEL_FALLBACK_FLASH)
        } else {
            listOf(MODEL_PRIMARY, MODEL_FAST_LITE, MODEL_FALLBACK_FLASH, MODEL_FALLBACK_FLASH_LITE)
        }
        val filteredModels = baseModels.filterNot { isRestModelTemporarilyUnavailable(it) }
            .ifEmpty { baseModels }
        executeWithKeyRotation { apiKey ->
            var lastModelError: Exception? = null
            for ((idx, modelName) in filteredModels.withIndex()) {
                val hasFallbackModel = idx < filteredModels.lastIndex
                try {
                    return@executeWithKeyRotation callGenerateContentRest(
                        apiKey = apiKey,
                        modelName = modelName,
                        prompt = prompt,
                        systemInstruction = systemInstruction,
                        responseMimeType = responseMimeType,
                        inlineAudioBytes = inlineAudioBytes,
                        inlineAudioMimeType = inlineAudioMimeType,
                        maxOutputTokens = maxOutputTokens,
                        timeoutSec = timeoutSec
                    )
                } catch (e: GeminiKeyHttpException) {
                    lastModelError = e
                    if (e.httpCode == 404 && !isApiKeyRejectionError(e.httpCode, e.message)) {
                        markRestModelUnavailable(modelName)
                    }
                    // Retry alternate model on the same key unless the key/quota itself failed (429 / key rejection)
                    val isKeyOrQuotaErr = e.httpCode == 429 || isApiKeyRejectionError(e.httpCode, e.message)
                    val retryNextModel = hasFallbackModel && !isKeyOrQuotaErr
                    if (!retryNextModel) throw e
                } catch (e: java.net.SocketTimeoutException) {
                    lastModelError = e
                    if (!hasFallbackModel) throw e
                }
            }
            throw lastModelError ?: IllegalStateException("Google AI Studio model call failed.")
        }
    }

    /**
     * Calls Google AI Studio REST API (`gemini-3.1-flash-tts-preview`) across the rotated Multi-Key Pool
     * to synthesize natural spoken English voice audio for a drama dubbing line.
     * Returns `(audioBytes, mimeType)` or throws [GeminiKeyHttpException] on permanent unsupported errors.
     */
    suspend fun synthesizeTtsAudioWithPool(
        promptText: String,
        voiceName: String,
        timeoutSec: Long = 28L
    ): Pair<ByteArray, String>? = withContext(Dispatchers.IO) {
        if (!hasActiveOrUsableKey()) return@withContext null
        try {
            executeWithKeyRotation { apiKey ->
                callTtsGenerateContentRest(
                    apiKey = apiKey,
                    promptText = promptText,
                    voiceName = voiceName,
                    timeoutSec = timeoutSec
                )
            }
        } catch (ce: CancellationException) {
            throw ce
        } catch (_: Throwable) {
            null
        }
    }

    internal suspend fun synthesizeTtsAudioWithPoolOrThrow(
        promptText: String,
        voiceName: String,
        timeoutSec: Long = 28L
    ): Pair<ByteArray, String>? = withContext(Dispatchers.IO) {
        if (!hasActiveOrUsableKey()) return@withContext null
        executeWithKeyRotation { apiKey ->
            callTtsGenerateContentRest(
                apiKey = apiKey,
                promptText = promptText,
                voiceName = voiceName,
                timeoutSec = timeoutSec
            )
        }
    }

    private fun selectOrderedCandidateKeys(nowMs: Long): List<String> {
        synchronized(poolLock) {
            val allSlots = _poolState.value.slots
            if (allSlots.isEmpty()) return emptyList()

            // Refresh any slot whose cooldown window has expired back to ACTIVE_GREEN
            var changed = false
            val refreshed = allSlots.map { slot ->
                if (slot.status == GeminiKeyStatus.COOLDOWN_AMBER && slot.cooldownUntilMs in 1..nowMs) {
                    changed = true
                    slot.copy(
                        status = GeminiKeyStatus.ACTIVE_GREEN,
                        cooldownUntilMs = 0L,
                        statusMessage = "ACTIVE • Cooldown finished"
                    )
                } else {
                    slot
                }
            }
            if (changed) {
                _poolState.value = _poolState.value.copy(slots = refreshed)
            }

            val usable = refreshed.filter { it.isUsableForRotation(nowMs) }
            val poolToRotate = if (usable.isNotEmpty()) {
                usable
            } else {
                // If all non-invalid keys are in cooldown, pick the one whose cooldown expires soonest
                refreshed.filter { it.status != GeminiKeyStatus.INVALID_RED }
                    .sortedBy { it.cooldownUntilMs }
            }
            if (poolToRotate.isEmpty()) return emptyList()

            val startIdx = (roundRobinCursor.getAndIncrement() and Int.MAX_VALUE) % poolToRotate.size
            val rotated = ArrayList<String>(poolToRotate.size)
            for (offset in poolToRotate.indices) {
                val slot = poolToRotate[(startIdx + offset) % poolToRotate.size]
                rotated.add(slot.rawKey)
            }
            return rotated
        }
    }

    private fun markKeyRequestSucceeded(rawKey: String, nowMs: Long) {
        synchronized(poolLock) {
            val updated = _poolState.value.slots.map { slot ->
                if (slot.rawKey == rawKey) {
                    slot.copy(
                        status = GeminiKeyStatus.ACTIVE_GREEN,
                        requestsServed = slot.requestsServed + 1,
                        cooldownUntilMs = 0L,
                        statusMessage = if (slot.latencyMs > 0L) "ACTIVE • ${slot.latencyMs}ms" else "ACTIVE",
                        lastVerifiedAtMs = if (slot.lastVerifiedAtMs > 0L) slot.lastVerifiedAtMs else nowMs
                    )
                } else slot
            }
            _poolState.value = _poolState.value.copy(slots = updated)
        }
    }

    private fun markKeyRateLimited(rawKey: String, httpCode: Int, nowMs: Long) {
        synchronized(poolLock) {
            val updated = _poolState.value.slots.map { slot ->
                if (slot.rawKey == rawKey) {
                    slot.copy(
                        status = GeminiKeyStatus.COOLDOWN_AMBER,
                        cooldownUntilMs = nowMs + RATE_LIMIT_COOLDOWN_MS,
                        statusMessage = "COOLDOWN (HTTP $httpCode) • Rotating to next key"
                    )
                } else slot
            }
            _poolState.value = _poolState.value.copy(slots = updated)
        }
    }

    private fun markKeyInvalid(rawKey: String, reason: String, nowMs: Long) {
        val safeReason = sanitizeSensitiveKeyInfo(reason).ifBlank { "Invalid API key" }
        synchronized(poolLock) {
            val updated = _poolState.value.slots.map { slot ->
                if (slot.rawKey == rawKey) {
                    slot.copy(
                        status = GeminiKeyStatus.INVALID_RED,
                        cooldownUntilMs = 0L,
                        statusMessage = "INACTIVE • ${safeReason.take(64)}",
                        lastVerifiedAtMs = nowMs
                    )
                } else slot
            }
            _poolState.value = _poolState.value.copy(slots = updated)
        }
    }

    private fun updateSlotStatus(rawKey: String, status: GeminiKeyStatus, message: String) {
        synchronized(poolLock) {
            val updated = _poolState.value.slots.map { slot ->
                if (slot.rawKey == rawKey) slot.copy(status = status, statusMessage = message) else slot
            }
            _poolState.value = _poolState.value.copy(slots = updated)
        }
    }

    private fun updateSlotInPool(updatedSlot: GeminiKeySlot) {
        synchronized(poolLock) {
            val existing = _poolState.value.slots
            val index = existing.indexOfFirst { it.rawKey == updatedSlot.rawKey }
            val nextList = if (index >= 0) {
                existing.toMutableList().apply { set(index, updatedSlot) }
            } else {
                (existing + updatedSlot).take(MAX_KEY_POOL_SIZE)
            }
            _poolState.value = _poolState.value.copy(slots = nextList)
        }
    }

    private suspend fun executeVerificationPing(rawKey: String): Pair<Int, String> {
        testKeyVerifierOverride?.let { override ->
            return override(rawKey)
        }

        val client = AuraApiClient.buildHttpClient(timeoutSec = 10L)
        val rawProbeModels = listOf(MODEL_FAST_LITE, MODEL_PRIMARY, MODEL_FALLBACK_FLASH_LITE, MODEL_FALLBACK_FLASH)
        val probeModels = rawProbeModels.filterNot { isRestModelTemporarilyUnavailable(it) }.ifEmpty { rawProbeModels }
        val baseUrls = if (rawKey.startsWith(KEY_PREFIX_MODERN)) {
            listOf(GEMINI_API_BASE, VERTEX_EXPRESS_API_BASE)
        } else {
            listOf(GEMINI_API_BASE)
        }
        var lastResult = 503 to ""
        for ((baseIdx, baseUrl) in baseUrls.withIndex()) {
            val hasNextBase = baseIdx < baseUrls.lastIndex
            for ((index, modelName) in probeModels.withIndex()) {
                val level = thinkingLevelForModel(modelName)
                val maxTokens = if (modelName == MODEL_PRIMARY) 256 else 64
                val payload = buildVerificationPayload(maxTokens = maxTokens, thinkingLevel = level)
                val url = "$baseUrl/$modelName:generateContent?key=$rawKey"
                val request = Request.Builder()
                    .url(url)
                    .post(payload.toRequestBody(JSON_MEDIA_TYPE))
                    .header("Accept", "application/json")
                    .header("x-goog-api-key", rawKey)
                    .build()
                executeCancellableCall(client, request).use { response ->
                    val bodyStr = response.body?.string().orEmpty()
                    if (response.code == 400 && level != null && isThinkingConfigRejected(bodyStr)) {
                        val plainPayload = buildVerificationPayload(maxTokens = maxTokens, thinkingLevel = null)
                        val retryReq = Request.Builder()
                            .url(url)
                            .post(plainPayload.toRequestBody(JSON_MEDIA_TYPE))
                            .header("Accept", "application/json")
                            .header("x-goog-api-key", rawKey)
                            .build()
                        executeCancellableCall(client, retryReq).use { retryResp ->
                            val retryBody = retryResp.body?.string().orEmpty()
                            lastResult = retryResp.code to retryBody
                            if (retryResp.code in 200..299 || retryResp.code == 429) return lastResult
                            val keyRejected = retryResp.code == 401 ||
                                retryResp.code == 403 ||
                                isApiKeyRejectionError(retryResp.code, retryBody)
                            if (keyRejected) {
                                if (hasNextBase) break else return lastResult
                            }
                            val shouldTryNextModel = index < probeModels.lastIndex &&
                                (retryResp.code == 404 || retryResp.code == 503 || retryResp.code == 400)
                            if (!shouldTryNextModel && !hasNextBase && retryResp.code != 404) return lastResult
                            if (!shouldTryNextModel) break
                        }
                    } else {
                        lastResult = response.code to bodyStr
                        if (response.code in 200..299 || response.code == 429) return lastResult
                        val keyRejected = response.code == 401 ||
                            response.code == 403 ||
                            isApiKeyRejectionError(response.code, bodyStr)
                        if (keyRejected) {
                            if (hasNextBase) break else return lastResult
                        }
                        val shouldTryNextModel = index < probeModels.lastIndex &&
                            (response.code == 404 || response.code == 503 || response.code == 400)
                        if (!shouldTryNextModel && !hasNextBase && response.code != 404) {
                            return lastResult
                        }
                        if (!shouldTryNextModel) break
                    }
                }
            }
        }
        if (lastResult.first == 404) {
            val listUrl = "$GEMINI_API_BASE?pageSize=1&key=$rawKey"
            val listReq = Request.Builder()
                .url(listUrl)
                .get()
                .header("Accept", "application/json")
                .header("x-goog-api-key", rawKey)
                .build()
            runCatching {
                executeCancellableCall(client, listReq).use { listResp ->
                    val listBody = listResp.body?.string().orEmpty()
                    if (listResp.code in 200..299 || listResp.code in 400..499) {
                        lastResult = listResp.code to listBody
                    }
                }
            }
        }
        return lastResult
    }

    internal suspend fun executeCancellableCall(client: OkHttpClient, request: Request): Response {
        coroutineContext.ensureActive()
        return suspendCancellableCoroutine { cont ->
            val call = client.newCall(request)
            cont.invokeOnCancellation {
                call.cancel()
            }
            call.enqueue(object : okhttp3.Callback {
                override fun onFailure(call: okhttp3.Call, e: IOException) {
                    if (cont.isCancelled) return
                    cont.resumeWith(
                        Result.failure(
                            if (call.isCanceled()) CancellationException("Gemini HTTP request cancelled", e) else e
                        )
                    )
                }

                override fun onResponse(call: okhttp3.Call, response: Response) {
                    if (cont.isCancelled || !cont.isActive) {
                        runCatching { response.close() }
                        return
                    }
                    cont.resumeWith(Result.success(response))
                }
            })
        }
    }

    private fun buildVerificationPayload(maxTokens: Int, thinkingLevel: String?): String = buildJsonObject {
        put(
            "contents",
            buildJsonArray {
                add(
                    buildJsonObject {
                        put("role", "user")
                        put(
                            "parts",
                            buildJsonArray {
                                add(buildJsonObject { put("text", "Reply OK") })
                            }
                        )
                    }
                )
            }
        )
        put(
            "generationConfig",
            buildJsonObject {
                put("maxOutputTokens", maxTokens)
                put("temperature", 0.0)
                if (!thinkingLevel.isNullOrBlank()) {
                    put(
                        "thinkingConfig",
                        buildJsonObject {
                            put("thinkingLevel", thinkingLevel)
                        }
                    )
                }
            }
        )
    }.toString()

    private fun isThinkingConfigRejected(responseBody: String): Boolean {
        val lower = responseBody.lowercase(Locale.US)
        return "thinkingconfig" in lower ||
            "thinkinglevel" in lower ||
            "thinking_config" in lower ||
            "thinking_level" in lower ||
            "thinking_budget" in lower ||
            ("thinking" in lower && ("unsupported" in lower || "unknown" in lower || "invalid" in lower))
    }

    private suspend fun callGenerateContentRest(
        apiKey: String,
        modelName: String,
        prompt: String,
        systemInstruction: String?,
        responseMimeType: String,
        inlineAudioBytes: ByteArray?,
        inlineAudioMimeType: String?,
        maxOutputTokens: Int,
        timeoutSec: Long,
        includeThinkingConfig: Boolean = true,
        apiBaseUrl: String = GEMINI_API_BASE
    ): String {
        val url = "$apiBaseUrl/$modelName:generateContent?key=$apiKey"
        val level = if (includeThinkingConfig) thinkingLevelForModel(modelName) else null
        val payload = buildJsonObject {
            if (!systemInstruction.isNullOrBlank()) {
                put(
                    "systemInstruction",
                    buildJsonObject {
                        put(
                            "parts",
                            buildJsonArray {
                                add(buildJsonObject { put("text", systemInstruction) })
                            }
                        )
                    }
                )
            }
            put(
                "contents",
                buildJsonArray {
                    add(
                        buildJsonObject {
                            put("role", "user")
                            put(
                                "parts",
                                buildJsonArray {
                                    if (inlineAudioBytes != null && inlineAudioBytes.isNotEmpty()) {
                                        val b64 = Base64.getEncoder().encodeToString(inlineAudioBytes)
                                        add(
                                            buildJsonObject {
                                                put(
                                                    "inlineData",
                                                    buildJsonObject {
                                                        put("mimeType", inlineAudioMimeType ?: "audio/wav")
                                                        put("data", b64)
                                                    }
                                                )
                                            }
                                        )
                                    }
                                    add(buildJsonObject { put("text", prompt) })
                                }
                            )
                        }
                    )
                }
            )
            put(
                "generationConfig",
                buildJsonObject {
                    put("temperature", 0.2)
                    put("maxOutputTokens", maxOutputTokens)
                    if (responseMimeType.isNotBlank()) {
                        put("responseMimeType", responseMimeType)
                    }
                    if (!level.isNullOrBlank()) {
                        put(
                            "thinkingConfig",
                            buildJsonObject {
                                put("thinkingLevel", level)
                            }
                        )
                    }
                }
            )
        }.toString()

        val client = AuraApiClient.buildHttpClient(timeoutSec = timeoutSec)
        val request = Request.Builder()
            .url(url)
            .post(payload.toRequestBody(JSON_MEDIA_TYPE))
            .header("Accept", "application/json")
            .header("x-goog-api-key", apiKey)
            .build()

        executeCancellableCall(client, request).use { response ->
            val bodyStr = response.body?.string().orEmpty()
            if (!response.isSuccessful) {
                if (response.code == 400 && includeThinkingConfig && level != null && isThinkingConfigRejected(bodyStr)) {
                    return callGenerateContentRest(
                        apiKey = apiKey,
                        modelName = modelName,
                        prompt = prompt,
                        systemInstruction = systemInstruction,
                        responseMimeType = responseMimeType,
                        inlineAudioBytes = inlineAudioBytes,
                        inlineAudioMimeType = inlineAudioMimeType,
                        maxOutputTokens = maxOutputTokens,
                        timeoutSec = timeoutSec,
                        includeThinkingConfig = false,
                        apiBaseUrl = apiBaseUrl
                    )
                }
                if (apiKey.startsWith(KEY_PREFIX_MODERN) &&
                    apiBaseUrl == GEMINI_API_BASE &&
                    (response.code == 400 || response.code == 401 || response.code == 403 || response.code == 404)
                ) {
                    return callGenerateContentRest(
                        apiKey = apiKey,
                        modelName = modelName,
                        prompt = prompt,
                        systemInstruction = systemInstruction,
                        responseMimeType = responseMimeType,
                        inlineAudioBytes = inlineAudioBytes,
                        inlineAudioMimeType = inlineAudioMimeType,
                        maxOutputTokens = maxOutputTokens,
                        timeoutSec = timeoutSec,
                        includeThinkingConfig = includeThinkingConfig,
                        apiBaseUrl = VERTEX_EXPRESS_API_BASE
                    )
                }
                val errMsg = sanitizeSensitiveKeyInfo(extractApiErrorMessage(bodyStr))
                    .ifBlank { "HTTP ${response.code}" }
                throw GeminiKeyHttpException(response.code, errMsg)
            }
            return extractCandidateText(bodyStr)
        }
    }

    private suspend fun callTtsGenerateContentRest(
        apiKey: String,
        promptText: String,
        voiceName: String,
        timeoutSec: Long,
        modelName: String = if (isRestModelTemporarilyUnavailable(MODEL_TTS)) MODEL_FALLBACK_TTS else MODEL_TTS,
        apiBaseUrl: String = GEMINI_API_BASE
    ): Pair<ByteArray, String> {
        val url = "$apiBaseUrl/$modelName:generateContent?key=$apiKey"
        val payload = buildJsonObject {
            put(
                "contents",
                buildJsonArray {
                    add(
                        buildJsonObject {
                            put("role", "user")
                            put(
                                "parts",
                                buildJsonArray {
                                    add(buildJsonObject { put("text", promptText) })
                                }
                            )
                        }
                    )
                }
            )
            put(
                "generationConfig",
                buildJsonObject {
                    put(
                        "responseModalities",
                        buildJsonArray { add(JsonPrimitive("AUDIO")) }
                    )
                    put(
                        "speechConfig",
                        buildJsonObject {
                            put(
                                "voiceConfig",
                                buildJsonObject {
                                    put(
                                        "prebuiltVoiceConfig",
                                        buildJsonObject {
                                            put("voiceName", voiceName)
                                        }
                                    )
                                }
                            )
                        }
                    )
                }
            )
        }.toString()

        val client = AuraApiClient.buildHttpClient(timeoutSec = timeoutSec)
        val request = Request.Builder()
            .url(url)
            .post(payload.toRequestBody(JSON_MEDIA_TYPE))
            .header("Accept", "application/json")
            .header("x-goog-api-key", apiKey)
            .build()

        executeCancellableCall(client, request).use { response ->
            val bodyStr = response.body?.string().orEmpty()
            if (!response.isSuccessful) {
                if (apiKey.startsWith(KEY_PREFIX_MODERN) &&
                    apiBaseUrl == GEMINI_API_BASE &&
                    (response.code == 400 || response.code == 401 || response.code == 403 || response.code == 404)
                ) {
                    return callTtsGenerateContentRest(
                        apiKey = apiKey,
                        promptText = promptText,
                        voiceName = voiceName,
                        timeoutSec = timeoutSec,
                        modelName = modelName,
                        apiBaseUrl = VERTEX_EXPRESS_API_BASE
                    )
                }
                if (shouldMarkTtsModelUnavailableOnError(apiKey, apiBaseUrl, response.code, bodyStr)) {
                    markRestModelUnavailable(modelName)
                }
                if (modelName == MODEL_TTS &&
                    (response.code == 404 || response.code == 500 || response.code == 503 ||
                        (response.code == 400 && !isApiKeyRejectionError(response.code, bodyStr)))
                ) {
                    return callTtsGenerateContentRest(
                        apiKey = apiKey,
                        promptText = promptText,
                        voiceName = voiceName,
                        timeoutSec = timeoutSec,
                        modelName = MODEL_FALLBACK_TTS,
                        apiBaseUrl = apiBaseUrl
                    )
                }
                val errMsg = sanitizeSensitiveKeyInfo(extractApiErrorMessage(bodyStr))
                    .ifBlank { "HTTP ${response.code}" }
                throw GeminiKeyHttpException(response.code, errMsg)
            }
            return extractCandidateInlineAudio(bodyStr)
                ?: throw IllegalStateException("No audio returned from Google AI Studio TTS")
        }
    }

    internal fun shouldMarkTtsModelUnavailableOnError(
        apiKey: String,
        apiBaseUrl: String,
        statusCode: Int,
        responseBody: String
    ): Boolean {
        if (statusCode != 404 || isApiKeyRejectionError(statusCode, responseBody)) return false
        if (apiKey.startsWith(KEY_PREFIX_MODERN) && apiBaseUrl == GEMINI_API_BASE) return false
        return true
    }

    internal fun extractCandidateText(responseJson: String): String {
        return runCatching {
            val root = Json.parseToJsonElement(responseJson).jsonObject
            val candidates = root["candidates"] as? JsonArray ?: return ""
            val firstCandidate = candidates.firstOrNull()?.jsonObject ?: return ""
            val content = firstCandidate["content"]?.jsonObject ?: return ""
            val parts = content["parts"] as? JsonArray ?: return ""
            val sb = StringBuilder()
            for (partElem in parts) {
                val partObj = partElem as? JsonObject ?: continue
                // Skip internal model thought parts so reasoning never corrupts structured JSON output
                val isThought = (partObj["thought"] as? JsonPrimitive)?.content?.equals("true", ignoreCase = true) == true
                if (isThought) continue
                val textPrim = partObj["text"] as? JsonPrimitive ?: continue
                sb.append(textPrim.content)
            }
            sb.toString()
        }.getOrDefault("")
    }

    internal fun extractCandidateInlineAudio(responseJson: String): Pair<ByteArray, String>? {
        return runCatching {
            val root = Json.parseToJsonElement(responseJson).jsonObject
            val candidates = root["candidates"] as? JsonArray ?: return null
            val firstCandidate = candidates.firstOrNull()?.jsonObject ?: return null
            val content = firstCandidate["content"]?.jsonObject ?: return null
            val parts = content["parts"] as? JsonArray ?: return null
            for (partElem in parts) {
                val partObj = partElem as? JsonObject ?: continue
                val inlineData = partObj["inlineData"]?.jsonObject ?: continue
                val b64 = (inlineData["data"] as? JsonPrimitive)?.content.orEmpty()
                if (b64.isNotBlank()) {
                    val mime = (inlineData["mimeType"] as? JsonPrimitive)?.content
                        .orEmpty()
                        .ifBlank { "audio/L16;codec=pcm;rate=24000" }
                    val decoded = Base64.getDecoder().decode(b64)
                    if (decoded.isNotEmpty()) return decoded to mime
                }
            }
            null
        }.getOrNull()
    }

    internal fun extractApiErrorMessage(responseJson: String): String {
        if (responseJson.isBlank()) return ""
        return runCatching {
            val root = Json.parseToJsonElement(responseJson).jsonObject
            val errObj = root["error"] as? JsonObject ?: return ""
            val msg = (errObj["message"] as? JsonPrimitive)?.content.orEmpty()
            msg.trim()
        }.getOrDefault("")
    }

    internal fun resetForTesting() {
        testKeyVerifierOverride = null
        testAdsEnabledOverride = null
        unavailableRestModelUntilMs.clear()
        clearFirebaseAppCheckCooldown()
        clearAllKeys()
    }
}
