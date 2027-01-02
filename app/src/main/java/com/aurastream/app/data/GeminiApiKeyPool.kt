package com.aurastream.app.data

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import android.util.Log
import com.aurastream.app.BuildConfig
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedReader
import java.io.InputStreamReader
import java.nio.charset.StandardCharsets
import java.security.KeyStore
import java.security.MessageDigest
import java.util.Locale
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import kotlin.math.roundToLong

enum class AiKeyProvider(
    val label: String,
    val consoleUrl: String,
    val keyPrefixHint: String
) {
    GEMINI(
        label = "Gemini",
        consoleUrl = "https://aistudio.google.com/apikey",
        keyPrefixHint = "AIza... / AQ...."
    ),
    GROQ(
        label = "Groq Whisper",
        consoleUrl = "https://console.groq.com/keys",
        keyPrefixHint = "gsk_..."
    )
}

/**
 * Controls routing precedence across Personal Edition built-in engines (Firebase AI Logic,
 * Cloudflare Workers AI) and the user's API Key Pool (Gemini / Groq).
 * Public Edition strictly uses the API Key Pool only (never Firebase AI Logic or Cloudflare AI).
 */
enum class ApiKeyRoutingMode(val label: String) {
    AUTO("Auto (Edition)"),
    CLOUDFLARE_FIRST("Cloudflare AI"),
    API_KEYS_FIRST("API Keys Main"),
    FIREBASE_FIRST("Firebase Main")
}

enum class ApiKeyHealthStatus {
    UNTESTED,
    TESTING,
    ACTIVE,
    RATE_LIMITED,
    INVALID,
    ERROR
}

@Serializable
internal data class StoredApiKeyRecord(
    val id: String,
    val label: String,
    val encryptedKey: String,
    val maskedPreview: String,
    val keyFingerprint: String,
    val enabled: Boolean = true,
    val addedAtMs: Long = 0L,
    val provider: String = AiKeyProvider.GEMINI.name,
    val lastVerifiedLiveAtMs: Long = 0L
) {
    fun resolvedProvider(): AiKeyProvider =
        AiKeyProvider.entries.firstOrNull { it.name.equals(provider, ignoreCase = true) }
            ?: AiKeyProvider.GEMINI
}

@Serializable
internal data class StoredApiKeyVault(
    val routingMode: String = ApiKeyRoutingMode.AUTO.name,
    val records: List<StoredApiKeyRecord> = emptyList()
)

/**
 * UI-safe representation of a saved Gemini or Groq API key. Never contains the plaintext key.
 */
data class ApiKeyEntry(
    val id: String,
    val label: String,
    val maskedKey: String,
    val enabled: Boolean,
    val provider: AiKeyProvider = AiKeyProvider.GEMINI,
    val status: ApiKeyHealthStatus = ApiKeyHealthStatus.UNTESTED,
    val lastLatencyMs: Long? = null,
    val lastModel: String = "",
    val lastError: String? = null,
    val cooldownUntilMs: Long = 0L,
    val successCount: Int = 0,
    val failureCount: Int = 0,
    val addedAtMs: Long = 0L,
    val lastVerifiedLiveAtMs: Long = 0L
)

data class ApiKeyPoolSnapshot(
    val keys: List<ApiKeyEntry> = emptyList(),
    val routingMode: ApiKeyRoutingMode = ApiKeyRoutingMode.AUTO,
    val isPublicEdition: Boolean = BuildConfig.ADS_ENABLED,
    val isTestingAll: Boolean = false,
    val totalRoutedRequests: Long = 0L,
    val lastActiveBackendLabel: String = "",
    val activeAccountKey: String = LocalAccountStore.GUEST_ACCOUNT_KEY
) {
    val enabledCount: Int get() = keys.count { it.enabled }
    val verifiedLiveCount: Int
        get() = keys.count { it.enabled && it.status == ApiKeyHealthStatus.ACTIVE }
    val activeHealthyCount: Int
        get() {
            val now = System.currentTimeMillis()
            return keys.count {
                it.enabled &&
                    it.status != ApiKeyHealthStatus.INVALID &&
                    it.cooldownUntilMs <= now
            }
        }
    val coolingDownCount: Int
        get() {
            val now = System.currentTimeMillis()
            return keys.count { it.enabled && it.cooldownUntilMs > now }
        }
    val invalidCount: Int get() = keys.count { it.enabled && it.status == ApiKeyHealthStatus.INVALID }

    /**
     * Public Edition requires at least one enabled, non-revoked API key that passed real live
     * verification (in this session or persisted from a prior verified live check, until live
     * re-verification proves it dead/revoked). Personal Edition always returns true.
     */
    val hasMandatoryLiveKeyForPublic: Boolean
        get() = !isPublicEdition || keys.any { entry ->
            entry.enabled &&
                entry.status != ApiKeyHealthStatus.INVALID &&
                (
                    entry.status == ApiKeyHealthStatus.ACTIVE ||
                        (entry.status == ApiKeyHealthStatus.RATE_LIMITED && (entry.successCount > 0 || entry.lastVerifiedLiveAtMs > 0L)) ||
                        (entry.status == ApiKeyHealthStatus.UNTESTED && entry.lastVerifiedLiveAtMs > 0L) ||
                        (entry.status == ApiKeyHealthStatus.TESTING && entry.lastVerifiedLiveAtMs > 0L) ||
                        (entry.status == ApiKeyHealthStatus.ERROR && entry.lastVerifiedLiveAtMs > 0L)
                    )
        }

    /**
     * Public Edition ALWAYS routes exclusively through the user's API Key Pool (zero Firebase/Cloudflare AI).
     */
    fun effectiveApiKeysPrimary(): Boolean {
        if (isPublicEdition) return true
        val hasCandidate = keys.any { it.enabled && it.status != ApiKeyHealthStatus.INVALID }
        if (!hasCandidate) return false
        return when (routingMode) {
            ApiKeyRoutingMode.AUTO -> false
            ApiKeyRoutingMode.CLOUDFLARE_FIRST -> false
            ApiKeyRoutingMode.API_KEYS_FIRST -> true
            ApiKeyRoutingMode.FIREBASE_FIRST -> false
        }
    }

    /**
     * Returns true strictly on Personal Edition when Cloudflare Workers AI is selected as primary.
     */
    fun effectiveCloudflarePrimary(): Boolean =
        !isPublicEdition && routingMode == ApiKeyRoutingMode.CLOUDFLARE_FIRST
}

data class AddKeysResult(
    val addedCount: Int,
    val duplicateCount: Int,
    val invalidFormatCount: Int,
    val capReached: Boolean,
    val addedIds: List<String> = emptyList()
)

data class AddAndVerifyKeysResult(
    val addedLiveCount: Int,
    val addedPendingCount: Int,
    val rejectedDeadCount: Int,
    val duplicateCount: Int,
    val invalidFormatCount: Int,
    val capReached: Boolean,
    val lastErrorMessage: String? = null
)

class ApiKeyPoolExhaustedException(message: String, cause: Throwable? = null) : Exception(message, cause)

/**
 * Per-account encrypted multi-API-key vault, live key tester, and round-robin failover router
 * supporting both Google Gemini (`AIza...`) and Groq Whisper (`gsk_...`) for AI closed captions.
 *
 * Edition policy:
 * - Personal Edition: Firebase AI Logic (Main) + API Key Pool (Backup), or API Keys Main.
 * - Public Edition: Verified live API Keys ONLY (zero Firebase AI usage; dead keys rejected).
 *
 * This App Created by AAA. All rights reserved.
 */
object GeminiApiKeyPool {

    private const val TAG = "GeminiApiKeyPool"
    private const val LEGACY_PREFS_NAME = "aurastream_ai_keys_vault"
    private const val SCOPED_PREFS_PREFIX = "aurastream_ai_keys_vault_"
    private const val KEY_VAULT_JSON = "vault_json_v1"
    private const val KEY_LEGACY_MIGRATED = "legacy_vault_migrated_v1"
    private const val KEYSTORE_ALIAS = "aurastream_gemini_apikey_aes_v1"
    private const val ENC_PREFIX_GCM = "gcm1:"
    private const val ENC_PREFIX_OBF = "obf1:"
    private const val MAX_KEYS = 30
    private const val RATE_LIMIT_COOLDOWN_MS = 60_000L
    private const val DAILY_QUOTA_COOLDOWN_MS = 15 * 60_000L
    private const val TRANSIENT_ERROR_COOLDOWN_MS = 15_000L
    private const val VERIFIED_TIMESTAMP_PERSIST_INTERVAL_MS = 5 * 60_000L
    private const val REST_BASE_URL = "https://generativelanguage.googleapis.com/v1beta/models"
    private const val GROQ_MODELS_URL = "https://api.groq.com/openai/v1/models"
    private const val GROQ_TRANSLATIONS_URL = "https://api.groq.com/openai/v1/audio/translations"
    const val GROQ_WHISPER_MODEL = "whisper-large-v3"
    private const val LIVE_TEST_TIMEOUT_MS = 22_000L
    internal const val CHUNK_CALL_TIMEOUT_MS = 36_000L
    internal const val LONG_CHUNK_CALL_TIMEOUT_MS = 65_000L
    private const val STREAM_EMIT_INTERVAL_MS = 120L

    internal fun resolveChunkCallTimeoutMs(chunkDurationMs: Long): Long =
        if (chunkDurationMs > 45_000L) LONG_CHUNK_CALL_TIMEOUT_MS else CHUNK_CALL_TIMEOUT_MS

    internal data class KeyPoolTranscriptionResult(
        val responseText: String,
        val keyLabel: String,
        val finishReason: String = ""
    )

    internal data class ModelSpec(
        val modelName: String,
        val thinkingLevel: String?
    )

    internal val MODEL_CASCADE = listOf(
        ModelSpec("gemini-4-hydrogen", "LOW"),
        ModelSpec("gemini-3.5-flash-lite", "MINIMAL"),
        ModelSpec("gemini-3.1-flash-lite", "MINIMAL"),
        ModelSpec("gemini-3.8-flash", "LOW"),
        ModelSpec("gemini-3.6-flash", "LOW"),
        ModelSpec("gemini-flash-latest", null)
    )

    // Probe lightweight low-latency model first for quick key verification on mobile networks.
    private val LIVE_TEST_MODEL_CASCADE = listOf(
        ModelSpec("gemini-3.5-flash-lite", "MINIMAL"),
        ModelSpec("gemini-4-hydrogen", "LOW"),
        ModelSpec("gemini-3.1-flash-lite", "MINIMAL"),
        ModelSpec("gemini-3.8-flash", "LOW"),
        ModelSpec("gemini-3.6-flash", "LOW"),
        ModelSpec("gemini-flash-latest", null)
    )

    internal data class RestCallResult(
        val httpCode: Int,
        val responseText: String,
        val errorBody: String = "",
        val latencyMs: Long = 0L,
        val transportException: Throwable? = null,
        val retryAfterMs: Long? = null,
        val finishReason: String = ""
    )

    private data class RuntimeKeyHealth(
        val status: ApiKeyHealthStatus = ApiKeyHealthStatus.UNTESTED,
        val lastLatencyMs: Long? = null,
        val lastModel: String = "",
        val lastError: String? = null,
        val cooldownUntilMs: Long = 0L,
        val successCount: Int = 0,
        val failureCount: Int = 0
    )

    private val SECRET_KEY_REGEX = Regex(
        """(?:AIza[0-9A-Za-z_\-]{10,}|AQ\.[0-9A-Za-z._\-]{12,}|gsk_[0-9A-Za-z_\-]{10,}|Bearer\s+[0-9A-Za-z._\-]{10,})""",
        RegexOption.IGNORE_CASE
    )
    private val EMBEDDED_PROVIDER_KEY_REGEX = Regex(
        """(AIza[0-9A-Za-z_\-]{16,}|AQ\.[0-9A-Za-z._\-]{16,}|gsk_[0-9A-Za-z_\-]{16,})"""
    )
    private val SPLIT_DELIMITERS_REGEX = Regex("""[\r\n,;\s]+""")
    private val NOISE_PREFIX_TOKENS = setOf("bearer", "authorization", "authorization:", "token", "key", "apikey", "api_key")
    private val GROQ_HALLUCINATION_PHRASES = listOf(
        "thank you for watching",
        "thanks for watching",
        "please subscribe",
        "subtitles by",
        "amara.org"
    )
    private val SAFE_ACCOUNT_CHARS = Regex("""[^A-Za-z0-9_\-]""")
    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }

    private val httpClient: OkHttpClient
        get() = AuraApiClient.getDerivedHttpClient("gemini_pool") {
            connectTimeout(12, TimeUnit.SECONDS)
            readTimeout(65, TimeUnit.SECONDS)
            writeTimeout(30, TimeUnit.SECONDS)
            callTimeout(75, TimeUnit.SECONDS)
            retryOnConnectionFailure(true)
        }

    private val stateLock = Any()
    private val initialized = AtomicBoolean(false)
    private val roundRobinCursor = AtomicInteger(0)
    private val totalRoutedCounter = AtomicLong(0L)
    private val runtimeHealth = ConcurrentHashMap<String, RuntimeKeyHealth>()
    private val modelCooldowns = ConcurrentHashMap<String, Long>()
    private val GEMINI_MODEL_NAMES: List<String> = MODEL_CASCADE.map { it.modelName }
    private val GROQ_AUDIO_MODEL_NAMES: List<String> = listOf(
        GROQ_WHISPER_MODEL,
        GroqAudioClient.GROQ_WHISPER_TURBO_MODEL
    )
    private var cachedRecords: List<StoredApiKeyRecord> = emptyList()
    private var cachedRoutingMode: ApiKeyRoutingMode = ApiKeyRoutingMode.AUTO
    private var currentAccountKey: String = LocalAccountStore.GUEST_ACCOUNT_KEY
    private val accountEpoch = java.util.concurrent.atomic.AtomicLong(0L)
    private var lastBackendLabel: String = ""
    private var testingAllInProgress: Boolean = false
    private var inFlightTestAllDeferred: CompletableDeferred<Unit>? = null
    @Volatile
    private var appContextRef: Context? = null

    private val _stateFlow = MutableStateFlow(ApiKeyPoolSnapshot())
    val stateFlow: StateFlow<ApiKeyPoolSnapshot> = _stateFlow.asStateFlow()

    // Test hooks for deterministic JVM unit testing without live network calls
    internal var testHttpExecutorOverride: (suspend (apiKey: String, model: String, isLiveTest: Boolean) -> RestCallResult)? = null
    internal var testEditionOverride: Boolean? = null

    internal fun currentIsPublicEdition(): Boolean = testEditionOverride ?: BuildConfig.ADS_ENABLED

    fun detectProviderFromKey(rawKey: String): AiKeyProvider {
        val clean = rawKey.trim()
        return if (clean.startsWith("gsk_", ignoreCase = true)) {
            AiKeyProvider.GROQ
        } else {
            AiKeyProvider.GEMINI
        }
    }

    private fun normalizeAccountKey(accountKey: String): String {
        val sanitized = SAFE_ACCOUNT_CHARS.replace(accountKey.trim(), "_").take(80)
        return sanitized.ifBlank { LocalAccountStore.GUEST_ACCOUNT_KEY }
    }

    private fun prefsNameForAccount(accountKey: String): String =
        SCOPED_PREFS_PREFIX + normalizeAccountKey(accountKey)

    fun initialize(context: Context) {
        val appCtx = context.applicationContext
        appContextRef = appCtx
        synchronized(stateLock) {
            if (initialized.compareAndSet(false, true)) {
                loadFromDiskLocked(appCtx, currentAccountKey)
            }
        }
    }

    /**
     * Switches the active per-account encrypted key vault when signing in or changing accounts.
     */
    fun setActiveAccount(context: Context, accountKey: String) {
        val appCtx = context.applicationContext
        appContextRef = appCtx
        val normalized = normalizeAccountKey(accountKey)
        val prevBatch = synchronized(stateLock) {
            if (initialized.get() && currentAccountKey == normalized) return
            initialized.set(true)
            currentAccountKey = normalized
            accountEpoch.incrementAndGet()
            val batch = inFlightTestAllDeferred
            inFlightTestAllDeferred = null
            testingAllInProgress = false
            runtimeHealth.clear()
            modelCooldowns.clear()
            cachedRecords = emptyList()
            cachedRoutingMode = ApiKeyRoutingMode.AUTO
            lastBackendLabel = ""
            totalRoutedCounter.set(0L)
            loadFromDiskLocked(appCtx, normalized)
            batch
        }
        prevBatch?.cancel(CancellationException("Account switched during API key test"))
    }

    private fun vaultKeyForAccount(accountKey: String): String =
        "${KEY_VAULT_JSON}_${normalizeAccountKey(accountKey)}"

    fun deleteAccountVault(context: Context, accountKey: String) {
        val appCtx = context.applicationContext ?: context
        val normalized = normalizeAccountKey(accountKey)
        if (normalized.isBlank() || normalized == LocalAccountStore.GUEST_ACCOUNT_KEY) return
        val prevBatch = synchronized(stateLock) {
            val vaultPrefs = appCtx.getSharedPreferences(LEGACY_PREFS_NAME, Context.MODE_PRIVATE)
            vaultPrefs.edit().remove(vaultKeyForAccount(normalized)).commit()
            val oldScopedName = prefsNameForAccount(normalized)
            runCatching {
                appCtx.getSharedPreferences(oldScopedName, Context.MODE_PRIVATE).edit().clear().commit()
                appCtx.deleteSharedPreferences(oldScopedName)
            }
            if (currentAccountKey == normalized) {
                accountEpoch.incrementAndGet()
                val batch = inFlightTestAllDeferred
                inFlightTestAllDeferred = null
                testingAllInProgress = false
                cachedRoutingMode = ApiKeyRoutingMode.AUTO
                cachedRecords = emptyList()
                runtimeHealth.clear()
                modelCooldowns.clear()
                lastBackendLabel = ""
                totalRoutedCounter.set(0L)
                roundRobinCursor.set(0)
                publishSnapshotLocked()
                batch
            } else {
                null
            }
        }
        prevBatch?.cancel(CancellationException("Account deleted"))
    }

    private fun loadFromDiskLocked(context: Context, accountKey: String) {
        synchronized(stateLock) {
            // Store every account vault inside LEGACY_PREFS_NAME (aurastream_ai_keys_vault.xml),
            // which is explicitly excluded in backup_rules.xml and data_extraction_rules.xml
            // (Android backup rules do not support wildcard filenames).
            val vaultPrefs = context.getSharedPreferences(LEGACY_PREFS_NAME, Context.MODE_PRIVATE)
            val scopedKey = vaultKeyForAccount(accountKey)
            var raw = vaultPrefs.getString(scopedKey, null)

            // One-time migration from legacy per-account prefs file into the backup-excluded file
            if (raw.isNullOrBlank()) {
                val oldScopedName = prefsNameForAccount(accountKey)
                val oldScopedPrefs = context.getSharedPreferences(oldScopedName, Context.MODE_PRIVATE)
                val oldScopedRaw = oldScopedPrefs.getString(KEY_VAULT_JSON, null)
                if (!oldScopedRaw.isNullOrBlank()) {
                    vaultPrefs.edit().putString(scopedKey, oldScopedRaw).apply()
                    oldScopedPrefs.edit().clear().apply()
                    runCatching { context.deleteSharedPreferences(oldScopedName) }
                    raw = oldScopedRaw
                }
            }

            // One-time migration from legacy unscoped vault into first non-guest account
            if (raw.isNullOrBlank()) {
                val alreadyMigrated = vaultPrefs.getBoolean(KEY_LEGACY_MIGRATED, false)
                val legacyRaw = if (!alreadyMigrated) vaultPrefs.getString(KEY_VAULT_JSON, null) else null
                if (!legacyRaw.isNullOrBlank() && accountKey != LocalAccountStore.GUEST_ACCOUNT_KEY) {
                    vaultPrefs.edit()
                        .putString(scopedKey, legacyRaw)
                        .putBoolean(KEY_LEGACY_MIGRATED, true)
                        .remove(KEY_VAULT_JSON)
                        .apply()
                    raw = legacyRaw
                }
            }

            if (!raw.isNullOrBlank()) {
                val parsed = runCatching { json.decodeFromString<StoredApiKeyVault>(raw) }.getOrNull()
                if (parsed != null) {
                    cachedRoutingMode = runCatching { ApiKeyRoutingMode.valueOf(parsed.routingMode) }
                        .getOrDefault(ApiKeyRoutingMode.AUTO)
                    cachedRecords = parsed.records.take(MAX_KEYS)
                }
            }
            publishSnapshotLocked()
        }
    }

    private fun persistToDiskLocked(context: Context?) {
        val ctx = context ?: appContextRef ?: return
        val vault = StoredApiKeyVault(
            routingMode = cachedRoutingMode.name,
            records = cachedRecords
        )
        val encoded = runCatching { json.encodeToString(vault) }.getOrNull() ?: return
        ctx.getSharedPreferences(LEGACY_PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putString(vaultKeyForAccount(currentAccountKey), encoded)
            .apply()
    }

    private fun publishSnapshotLocked() {
        val entries = cachedRecords.map { rec ->
            val health = runtimeHealth[rec.id] ?: RuntimeKeyHealth()
            ApiKeyEntry(
                id = rec.id,
                label = rec.label,
                maskedKey = rec.maskedPreview,
                enabled = rec.enabled,
                provider = rec.resolvedProvider(),
                status = health.status,
                lastLatencyMs = health.lastLatencyMs,
                lastModel = health.lastModel,
                lastError = health.lastError,
                cooldownUntilMs = health.cooldownUntilMs,
                successCount = health.successCount,
                failureCount = health.failureCount,
                addedAtMs = rec.addedAtMs,
                lastVerifiedLiveAtMs = rec.lastVerifiedLiveAtMs
            )
        }
        _stateFlow.value = ApiKeyPoolSnapshot(
            keys = entries,
            routingMode = cachedRoutingMode,
            isPublicEdition = currentIsPublicEdition(),
            isTestingAll = testingAllInProgress,
            totalRoutedRequests = totalRoutedCounter.get(),
            lastActiveBackendLabel = lastBackendLabel,
            activeAccountKey = currentAccountKey
        )
    }

    fun maskApiKey(rawKey: String): String {
        val trimmed = rawKey.trim()
        if (trimmed.length <= 10) return "••••"
        val prefix = trimmed.take(6)
        val suffix = trimmed.takeLast(4)
        return "$prefix••••$suffix"
    }

    fun redactSecrets(message: String?): String {
        if (message.isNullOrBlank()) return ""
        return SECRET_KEY_REGEX.replace(message, "[REDACTED_KEY]")
    }

    private fun fingerprintKey(rawKey: String): String {
        val digest = MessageDigest.getInstance("SHA-256")
            .digest(rawKey.toByteArray(StandardCharsets.UTF_8))
        return digest.joinToString("") { "%02x".format(Locale.US, it) }.take(24)
    }

    private fun isValidCandidateKey(candidate: String): Boolean {
        if (candidate.length < 20 || candidate.length > 160) return false
        if (candidate.any { it.isWhitespace() }) return false
        return candidate.all { it.code in 33..126 }
    }

    private fun getOrCreateKeystoreKey(): SecretKey? {
        return runCatching {
            val ks = KeyStore.getInstance("AndroidKeyStore")
            ks.load(null)
            val existing = ks.getKey(KEYSTORE_ALIAS, null) as? SecretKey
            if (existing != null) return@runCatching existing
            val keyGenerator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
            val spec = KeyGenParameterSpec.Builder(
                KEYSTORE_ALIAS,
                KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT
            )
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256)
                .build()
            keyGenerator.init(spec)
            keyGenerator.generateKey()
        }.getOrNull()
    }

    private fun encryptKey(plainKey: String): String {
        val secretKey = getOrCreateKeystoreKey()
        if (secretKey != null) {
            val encrypted = runCatching {
                val cipher = Cipher.getInstance("AES/GCM/NoPadding")
                cipher.init(Cipher.ENCRYPT_MODE, secretKey)
                val iv = cipher.iv
                val ct = cipher.doFinal(plainKey.toByteArray(StandardCharsets.UTF_8))
                val combined = ByteArray(1 + iv.size + ct.size)
                combined[0] = iv.size.toByte()
                System.arraycopy(iv, 0, combined, 1, iv.size)
                System.arraycopy(ct, 0, combined, 1 + iv.size, ct.size)
                ENC_PREFIX_GCM + Base64.encodeToString(combined, Base64.NO_WRAP)
            }.getOrNull()
            if (encrypted != null) return encrypted
        }
        val raw = plainKey.toByteArray(StandardCharsets.UTF_8)
        val mask = "AuraStreamKeyVault2026".toByteArray(StandardCharsets.UTF_8)
        val xored = ByteArray(raw.size) { i -> (raw[i].toInt() xor mask[i % mask.size].toInt()).toByte() }
        return ENC_PREFIX_OBF + Base64.encodeToString(xored, Base64.NO_WRAP)
    }

    private fun decryptKey(stored: String): String? {
        if (stored.startsWith(ENC_PREFIX_GCM)) {
            val secretKey = getOrCreateKeystoreKey() ?: return null
            return runCatching {
                val payload = Base64.decode(stored.removePrefix(ENC_PREFIX_GCM), Base64.NO_WRAP)
                if (payload.size < 14) return@runCatching null
                val ivLen = payload[0].toInt() and 0xFF
                if (ivLen < 12 || payload.size <= 1 + ivLen) return@runCatching null
                val iv = payload.copyOfRange(1, 1 + ivLen)
                val ct = payload.copyOfRange(1 + ivLen, payload.size)
                val cipher = Cipher.getInstance("AES/GCM/NoPadding")
                cipher.init(Cipher.DECRYPT_MODE, secretKey, GCMParameterSpec(128, iv))
                String(cipher.doFinal(ct), StandardCharsets.UTF_8)
            }.getOrNull()
        }
        if (stored.startsWith(ENC_PREFIX_OBF)) {
            return runCatching {
                val xored = Base64.decode(stored.removePrefix(ENC_PREFIX_OBF), Base64.NO_WRAP)
                val mask = "AuraStreamKeyVault2026".toByteArray(StandardCharsets.UTF_8)
                val raw = ByteArray(xored.size) { i -> (xored[i].toInt() xor mask[i % mask.size].toInt()).toByte() }
                String(raw, StandardCharsets.UTF_8)
            }.getOrNull()
        }
        return null
    }

    fun classifyUnsupportedKeyPrefix(rawInput: String): String? {
        val trimmed = rawInput.trim()
        if (trimmed.isEmpty()) return null
        val lower = trimmed.lowercase(Locale.US)
        return when {
            lower.contains("github_pat_") || Regex("""(?:^|[\s"'])ghp_[0-9A-Za-z]{8,}""").containsMatchIn(trimmed) ->
                "GitHub tokens are not AI keys. Use a free Gemini (AIza... / AQ....) or Groq (gsk_...) key."
            Regex("""(?:^|[\s"'])sk-[0-9A-Za-z_\-]{8,}""").containsMatchIn(trimmed) ->
                "OpenAI/Anthropic (sk-...) keys are not supported here. Use a free Gemini (AIza... / AQ....) or Groq (gsk_...) key."
            Regex("""(?:^|[\s"'])sk_[0-9A-Za-z_\-]{8,}""").containsMatchIn(trimmed) ->
                "ElevenLabs (sk_...) is voice/TTS only and is not supported for AI CC. Use Gemini (AIza... / AQ....) or Groq (gsk_...)."
            Regex("""(?:^|[\s"'])hf_[0-9A-Za-z_\-]{8,}""").containsMatchIn(trimmed) ->
                "HuggingFace (hf_...) keys are not supported. Use a free Gemini (AIza... / AQ....) or Groq (gsk_...) key."
            else -> null
        }
    }

    private fun normalizeBulkKeyToken(rawToken: String): String {
        val stripped = rawToken.trim().trim('"', '\'', '`', ' ', ',', ';')
        val embeddedMatch = EMBEDDED_PROVIDER_KEY_REGEX.find(stripped)?.value
        if (!embeddedMatch.isNullOrBlank()) return embeddedMatch
        val eqIdx = stripped.indexOf('=')
        if (eqIdx in 1 until (stripped.length - 1)) {
            val rhs = stripped.substring(eqIdx + 1).trim().trim('"', '\'', '`', ' ')
            if (rhs.length >= 20) return rhs
        }
        return stripped
    }

    /**
     * Scans clipboard / snippet text for valid Gemini (`AIza...` / `AQ....`) or Groq (`gsk_...`)
     * keys that are NOT already stored in the pool, returning distinct candidates in appearance order.
     */
    fun extractNewCandidateKeysFromText(
        rawText: String,
        existingEntries: List<ApiKeyEntry> = _stateFlow.value.keys
    ): List<String> {
        val trimmed = rawText.trim()
        if (trimmed.isEmpty()) return emptyList()
        val existingFps = synchronized(stateLock) {
            val fpById = cachedRecords.associate { it.id to it.keyFingerprint }
            val out = HashSet<String>()
            existingEntries.forEach { entry ->
                fpById[entry.id]?.let { out.add(it) }
            }
            if (existingEntries === _stateFlow.value.keys) {
                cachedRecords.forEach { out.add(it.keyFingerprint) }
            }
            out
        }
        val existingMasks = existingEntries.map { it.maskedKey }.toHashSet()
        val seenFps = HashSet<String>()
        val result = mutableListOf<String>()
        EMBEDDED_PROVIDER_KEY_REGEX.findAll(trimmed).forEach { match ->
            val candidate = match.value.trim()
            if (!isValidCandidateKey(candidate)) return@forEach
            val fp = fingerprintKey(candidate)
            if (fp in existingFps) return@forEach
            if (maskApiKey(candidate) in existingMasks && existingFps.isEmpty()) return@forEach
            if (seenFps.add(fp)) {
                result.add(candidate)
            }
        }
        return result
    }

    /**
     * Dynamically scales background parallel CC concurrency (1..4 workers) based on healthy ready keys,
     * dropping back to 1 worker immediately whenever a 429 rate-limit backoff is active.
     */
    fun computeRecommendedParallelCcWorkers(
        snapshot: ApiKeyPoolSnapshot = _stateFlow.value,
        isRateLimitThrottled: Boolean = false
    ): Int {
        if (isRateLimitThrottled) return 1
        val ready = snapshot.activeHealthyCount
        return when {
            ready >= 4 -> 4
            ready == 3 -> 3
            ready == 2 -> 2
            else -> 1
        }
    }

    /**
     * Resolves safe chunk-level concurrency for VoiceSubtitleEngine based on the active backend:
     * - When API Key Pool is primary, scales 1..4 workers to match ready non-cooling keys so a
     *   single key never bursts 3x simultaneous 429s while 4+ keys transcribe at full speed.
     * - When Firebase AI Logic is primary, keeps balanced 3-worker concurrency.
     */
    internal fun computeRecommendedChunkWorkers(
        snapshot: ApiKeyPoolSnapshot = _stateFlow.value,
        isPublicEdition: Boolean = currentIsPublicEdition()
    ): Int {
        val usingPoolPrimary = isPublicEdition || shouldUseApiKeysFirst(isPublicEdition)
        if (!usingPoolPrimary) return 3
        val now = System.currentTimeMillis()
        val verifiedOrUntestedReady = snapshot.keys.count { entry ->
            entry.enabled &&
                entry.status != ApiKeyHealthStatus.INVALID &&
                entry.status != ApiKeyHealthStatus.ERROR &&
                entry.cooldownUntilMs <= now
        }
        val effectiveReady = if (verifiedOrUntestedReady > 0) verifiedOrUntestedReady else snapshot.activeHealthyCount
        return when {
            effectiveReady >= 4 -> 4
            effectiveReady == 3 -> 3
            effectiveReady == 2 -> 2
            else -> 1
        }
    }

    /**
     * Adds one or multiple Gemini (`AIza...` / `AQ....`) or Groq (`gsk_...`) API keys into
     * the per-account encrypted vault, including smart extraction from cURL/JSON/env/URL pastes.
     */
    fun addKeys(context: Context, rawInput: String, customLabel: String = ""): AddKeysResult {
        initialize(context)
        val trimmedInput = rawInput.trim()
        val looksLikeSnippet = trimmedInput.contains('{') ||
            trimmedInput.contains("curl", ignoreCase = true) ||
            trimmedInput.contains("://") ||
            trimmedInput.contains("x-goog-api-key", ignoreCase = true) ||
            trimmedInput.contains("?key=", ignoreCase = true)
        val embeddedMatches = if (looksLikeSnippet) {
            EMBEDDED_PROVIDER_KEY_REGEX.findAll(trimmedInput).map { it.value }.toList()
        } else {
            emptyList()
        }
        val tokens = if (embeddedMatches.isNotEmpty()) {
            embeddedMatches
        } else {
            SPLIT_DELIMITERS_REGEX.split(rawInput)
                .map { normalizeBulkKeyToken(it) }
                .filter { token ->
                    token.isNotEmpty() && token.lowercase(Locale.US) !in NOISE_PREFIX_TOKENS
                }
        }

        var added = 0
        var duplicates = 0
        var invalid = 0
        var capReached = false
        val addedIds = mutableListOf<String>()

        synchronized(stateLock) {
            val existingFingerprints = cachedRecords.map { it.keyFingerprint }.toMutableSet()
            val updated = cachedRecords.toMutableList()
            val cleanBaseLabel = customLabel.trim().take(28)

            for (token in tokens) {
                if (!isValidCandidateKey(token)) {
                    invalid++
                    continue
                }
                val fp = fingerprintKey(token)
                if (!existingFingerprints.add(fp)) {
                    duplicates++
                    continue
                }
                if (updated.size >= MAX_KEYS) {
                    capReached = true
                    break
                }
                val provider = detectProviderFromKey(token)
                val ordinal = updated.size + 1
                val resolvedLabel = when {
                    cleanBaseLabel.isNotBlank() && tokens.size == 1 -> cleanBaseLabel
                    cleanBaseLabel.isNotBlank() -> "$cleanBaseLabel #$ordinal"
                    else -> "${provider.label} Key $ordinal"
                }
                val newId = UUID.randomUUID().toString()
                val rec = StoredApiKeyRecord(
                    id = newId,
                    label = resolvedLabel,
                    encryptedKey = encryptKey(token),
                    maskedPreview = maskApiKey(token),
                    keyFingerprint = fp,
                    enabled = true,
                    addedAtMs = System.currentTimeMillis(),
                    provider = provider.name
                )
                updated.add(rec)
                addedIds.add(newId)
                added++
            }

            if (added > 0) {
                cachedRecords = updated
                persistToDiskLocked(context)
                publishSnapshotLocked()
            }
        }
        if (added > 0) {
            OfflineMediaPipeline.notifySchedulerStateChanged()
        }
        return AddKeysResult(added, duplicates, invalid, capReached, addedIds)
    }

    /**
     * Adds key(s) and runs live verification right away.
     * On Public Edition (`rejectDeadKeys = true`), ONLY keys that pass a genuine live HTTP 200
     * response (`ACTIVE`) are accepted. Dead, revoked, leaked, expired, zero-quota/429, unsupported,
     * or unreachable keys are rejected and immediately removed so only real live keys can unlock the app.
     */
    suspend fun addAndVerifyKeys(
        context: Context,
        rawInput: String,
        customLabel: String = "",
        rejectDeadKeys: Boolean = currentIsPublicEdition()
    ): AddAndVerifyKeysResult {
        val unsupportedHint = classifyUnsupportedKeyPrefix(rawInput)
        val hasEmbeddedSupportedKey = EMBEDDED_PROVIDER_KEY_REGEX.containsMatchIn(rawInput)
        if (!unsupportedHint.isNullOrBlank() && !hasEmbeddedSupportedKey) {
            return AddAndVerifyKeysResult(
                addedLiveCount = 0,
                addedPendingCount = 0,
                rejectedDeadCount = 0,
                duplicateCount = 0,
                invalidFormatCount = 1,
                capReached = false,
                lastErrorMessage = unsupportedHint
            )
        }

        val addRes = addKeys(context, rawInput, customLabel)
        if (addRes.addedIds.isEmpty()) {
            return AddAndVerifyKeysResult(
                addedLiveCount = 0,
                addedPendingCount = 0,
                rejectedDeadCount = 0,
                duplicateCount = addRes.duplicateCount,
                invalidFormatCount = addRes.invalidFormatCount,
                capReached = addRes.capReached
            )
        }

        val startEpoch = accountEpoch.get()
        val testedResults = try {
            coroutineScope {
                val sem = Semaphore(4)
                addRes.addedIds.map { id ->
                    async {
                        sem.withPermit {
                            id to testSingleKey(id)
                        }
                    }
                }.awaitAll()
            }
        } catch (ce: CancellationException) {
            if (rejectDeadKeys) {
                synchronized(stateLock) {
                    if (accountEpoch.get() == startEpoch) {
                        val removeSet = addRes.addedIds.toSet()
                        cachedRecords = cachedRecords.filterNot { it.id in removeSet }
                        addRes.addedIds.forEach {
                            runtimeHealth.remove(it)
                            clearKeyModelCooldowns(it)
                        }
                        persistToDiskLocked(context)
                        publishSnapshotLocked()
                    }
                }
            }
            throw ce
        }

        var liveCount = 0
        var pendingCount = 0
        var rejectedCount = 0
        var lastErr: String? = null
        val idsToRemove = mutableListOf<String>()

        for ((id, entry) in testedResults) {
            val status = entry?.status ?: ApiKeyHealthStatus.ERROR
            // Strict live-only verification on Public Edition: ONLY genuine HTTP 200 ACTIVE passes.
            // Revoked, dead, expired, leaked, rate-limited/zero-quota (429), or unreachable keys are rejected.
            val isVerifiedLive = if (rejectDeadKeys) {
                status == ApiKeyHealthStatus.ACTIVE
            } else {
                status == ApiKeyHealthStatus.ACTIVE || status == ApiKeyHealthStatus.RATE_LIMITED
            }
            if (isVerifiedLive) {
                liveCount++
            } else if (rejectDeadKeys) {
                idsToRemove.add(id)
                rejectedCount++
                val errDetail = entry?.lastError?.takeIf { it.isNotBlank() }
                lastErr = when {
                    status == ApiKeyHealthStatus.RATE_LIMITED ->
                        errDetail ?: "API key quota exhausted or zero-limit (HTTP 429). Only active live keys are accepted."
                    !errDetail.isNullOrBlank() -> errDetail
                    else -> "Dead, revoked, or invalid API key rejected. Only live verified keys are accepted."
                }
            } else {
                pendingCount++
            }
        }

        if (idsToRemove.isNotEmpty() && accountEpoch.get() == startEpoch) {
            synchronized(stateLock) {
                if (accountEpoch.get() == startEpoch) {
                    val removeSet = idsToRemove.toSet()
                    cachedRecords = cachedRecords.filterNot { it.id in removeSet }
                    idsToRemove.forEach {
                        runtimeHealth.remove(it)
                        clearKeyModelCooldowns(it)
                    }
                    persistToDiskLocked(context)
                    publishSnapshotLocked()
                }
            }
        }

        return AddAndVerifyKeysResult(
            addedLiveCount = liveCount,
            addedPendingCount = pendingCount,
            rejectedDeadCount = rejectedCount,
            duplicateCount = addRes.duplicateCount,
            invalidFormatCount = addRes.invalidFormatCount,
            capReached = addRes.capReached,
            lastErrorMessage = lastErr
        )
    }

    fun exportKeysForCloudSync(): List<SyncablePlainApiKey> {
        synchronized(stateLock) {
            return cachedRecords.mapNotNull { rec ->
                val plain = decryptKey(rec.encryptedKey) ?: return@mapNotNull null
                SyncablePlainApiKey(
                    id = rec.id,
                    label = rec.label,
                    providerName = rec.resolvedProvider().name,
                    plainKey = plain,
                    maskedPreview = rec.maskedPreview,
                    keyFingerprint = rec.keyFingerprint,
                    enabled = rec.enabled,
                    addedAtMs = rec.addedAtMs
                )
            }
        }
    }

    /**
     * Merges decrypted API keys restored from Cloud Firestore into the active account's local
     * Android Keystore-encrypted vault without creating fingerprint duplicates.
     * Returns number of newly added or updated keys.
     */
    fun importKeysFromCloud(
        context: Context,
        cloudKeys: List<RestoredCloudApiKey>,
        routingModeFromCloud: ApiKeyRoutingMode? = null
    ): Int {
        initialize(context)
        synchronized(stateLock) {
            var changedCount = 0
            val byFingerprint = cachedRecords.associateBy { it.keyFingerprint }.toMutableMap()
            val orderedIds = cachedRecords.map { it.keyFingerprint }.toMutableList()

            for (ck in cloudKeys) {
                val plain = ck.plainKey.trim()
                if (!isValidCandidateKey(plain)) continue
                val fp = ck.keyFingerprint.ifBlank { fingerprintKey(plain) }
                val provider = if (ck.providerName.equals("GROQ", ignoreCase = true) ||
                    plain.startsWith("gsk_", ignoreCase = true)
                ) {
                    AiKeyProvider.GROQ
                } else {
                    AiKeyProvider.GEMINI
                }
                val existing = byFingerprint[fp]
                if (existing == null) {
                    if (byFingerprint.size >= MAX_KEYS) continue
                    byFingerprint[fp] = StoredApiKeyRecord(
                        id = ck.id.ifBlank { UUID.randomUUID().toString() },
                        label = ck.label.trim().take(28).ifBlank { "${provider.label} Key" },
                        encryptedKey = encryptKey(plain),
                        maskedPreview = maskApiKey(plain),
                        keyFingerprint = fp,
                        enabled = ck.enabled,
                        addedAtMs = ck.addedAtMs,
                        provider = provider.name
                    )
                    orderedIds.add(fp)
                    changedCount++
                } else {
                    val mergedEnabled = ck.enabled
                    val mergedLabel = ck.label.trim().take(28).ifBlank { existing.label }
                    if (existing.enabled != mergedEnabled || existing.label != mergedLabel) {
                        byFingerprint[fp] = existing.copy(
                            enabled = mergedEnabled,
                            label = mergedLabel,
                            provider = provider.name
                        )
                        changedCount++
                    }
                }
            }

            if (routingModeFromCloud != null && cachedRoutingMode != routingModeFromCloud) {
                cachedRoutingMode = routingModeFromCloud
                changedCount++
            }

            if (changedCount > 0) {
                cachedRecords = orderedIds.mapNotNull { byFingerprint[it] }.take(MAX_KEYS)
                persistToDiskLocked(context)
                publishSnapshotLocked()
            }
            return changedCount
        }
    }

    fun removeKey(context: Context, keyId: String) {
        initialize(context)
        synchronized(stateLock) {
            val next = cachedRecords.filterNot { it.id == keyId }
            if (next.size == cachedRecords.size) return
            cachedRecords = next
            runtimeHealth.remove(keyId)
            clearKeyModelCooldowns(keyId)
            persistToDiskLocked(context)
            publishSnapshotLocked()
        }
    }

    fun removeInvalidKeys(context: Context): Int {
        initialize(context)
        synchronized(stateLock) {
            val invalidIds = cachedRecords
                .filter { rec -> runtimeHealth[rec.id]?.status == ApiKeyHealthStatus.INVALID }
                .map { it.id }
                .toSet()
            if (invalidIds.isEmpty()) return 0
            cachedRecords = cachedRecords.filterNot { it.id in invalidIds }
            invalidIds.forEach {
                runtimeHealth.remove(it)
                clearKeyModelCooldowns(it)
            }
            persistToDiskLocked(context)
            publishSnapshotLocked()
            return invalidIds.size
        }
    }

    fun renameKey(context: Context, keyId: String, newLabel: String): Boolean {
        initialize(context)
        val clean = newLabel.trim().take(28)
        if (clean.isEmpty()) return false
        synchronized(stateLock) {
            var changed = false
            cachedRecords = cachedRecords.map { rec ->
                if (rec.id == keyId && rec.label != clean) {
                    changed = true
                    rec.copy(label = clean)
                } else {
                    rec
                }
            }
            if (changed) {
                persistToDiskLocked(context)
                publishSnapshotLocked()
            }
            return changed
        }
    }

    fun setKeyEnabled(context: Context, keyId: String, enabled: Boolean) {
        initialize(context)
        var changed = false
        synchronized(stateLock) {
            cachedRecords = cachedRecords.map { rec ->
                if (rec.id == keyId && rec.enabled != enabled) {
                    changed = true
                    rec.copy(enabled = enabled)
                } else {
                    rec
                }
            }
            if (changed) {
                if (enabled) {
                    clearKeyModelCooldowns(keyId)
                    val prev = runtimeHealth[keyId]
                    if (prev != null && prev.cooldownUntilMs > 0L) {
                        runtimeHealth[keyId] = prev.copy(cooldownUntilMs = 0L)
                    }
                }
                persistToDiskLocked(context)
                publishSnapshotLocked()
            }
        }
        if (changed) {
            OfflineMediaPipeline.notifySchedulerStateChanged()
        }
    }

    fun setRoutingMode(context: Context, mode: ApiKeyRoutingMode) {
        initialize(context)
        synchronized(stateLock) {
            if (cachedRoutingMode == mode) return
            cachedRoutingMode = mode
            persistToDiskLocked(context)
            publishSnapshotLocked()
        }
        OfflineMediaPipeline.notifySchedulerStateChanged()
    }

    fun clearAllCooldowns() {
        synchronized(stateLock) {
            modelCooldowns.clear()
            runtimeHealth.keys.toList().forEach { id ->
                val cur = runtimeHealth[id] ?: return@forEach
                if (cur.cooldownUntilMs > 0L ||
                    cur.status == ApiKeyHealthStatus.RATE_LIMITED ||
                    cur.status == ApiKeyHealthStatus.ERROR
                ) {
                    runtimeHealth[id] = cur.copy(
                        status = if (cur.successCount > 0) ApiKeyHealthStatus.ACTIVE else ApiKeyHealthStatus.UNTESTED,
                        cooldownUntilMs = 0L,
                        lastError = null
                    )
                }
            }
            publishSnapshotLocked()
        }
        OfflineMediaPipeline.clearRateLimitBackoff()
        OfflineMediaPipeline.notifySchedulerStateChanged()
    }

    fun shouldUseApiKeysFirst(isPublicEdition: Boolean = currentIsPublicEdition()): Boolean {
        if (isPublicEdition) return true
        synchronized(stateLock) {
            val hasCandidate = cachedRecords.any { rec ->
                rec.enabled && runtimeHealth[rec.id]?.status != ApiKeyHealthStatus.INVALID
            }
            if (!hasCandidate) return false
            return when (cachedRoutingMode) {
                ApiKeyRoutingMode.AUTO -> false
                ApiKeyRoutingMode.CLOUDFLARE_FIRST -> false
                ApiKeyRoutingMode.API_KEYS_FIRST -> true
                ApiKeyRoutingMode.FIREBASE_FIRST -> false
            }
        }
    }

    fun shouldUseCloudflareFirst(isPublicEdition: Boolean = currentIsPublicEdition()): Boolean {
        if (isPublicEdition) return false
        synchronized(stateLock) {
            return cachedRoutingMode == ApiKeyRoutingMode.CLOUDFLARE_FIRST
        }
    }

    fun hasUsableKeys(nowMs: Long = System.currentTimeMillis()): Boolean {
        synchronized(stateLock) {
            return cachedRecords.any { rec ->
                if (!rec.enabled) return@any false
                val h = runtimeHealth[rec.id]
                h == null || h.status != ApiKeyHealthStatus.INVALID
            }
        }
    }

    fun hasVerifiedLiveKeys(): Boolean {
        synchronized(stateLock) {
            return cachedRecords.any { rec ->
                if (!rec.enabled) return@any false
                val h = runtimeHealth[rec.id]
                val status = h?.status ?: ApiKeyHealthStatus.UNTESTED
                if (status == ApiKeyHealthStatus.INVALID) return@any false
                val previouslyVerified = rec.lastVerifiedLiveAtMs > 0L || (h?.successCount ?: 0) > 0
                status == ApiKeyHealthStatus.ACTIVE || previouslyVerified
            }
        }
    }

    internal fun recordFirebaseBackendUsed() {
        synchronized(stateLock) {
            lastBackendLabel = "Firebase AI Logic"
            publishSnapshotLocked()
        }
    }

    internal fun recordCloudflareBackendUsed() {
        synchronized(stateLock) {
            lastBackendLabel = "Cloudflare AI"
            publishSnapshotLocked()
        }
    }

    private fun modelCooldownKey(keyId: String, modelName: String): String = "$keyId::$modelName"

    internal fun isModelCoolingDown(
        keyId: String,
        modelName: String,
        nowMs: Long = System.currentTimeMillis()
    ): Boolean {
        val until = modelCooldowns[modelCooldownKey(keyId, modelName)] ?: return false
        if (until <= nowMs) {
            modelCooldowns.remove(modelCooldownKey(keyId, modelName), until)
            return false
        }
        return true
    }

    internal fun setModelCooldown(keyId: String, modelName: String, untilMs: Long) {
        if (untilMs <= 0L) return
        val k = modelCooldownKey(keyId, modelName)
        modelCooldowns.merge(k, untilMs) { prev, next -> maxOf(prev, next) }
    }

    internal fun clearModelCooldown(keyId: String, modelName: String) {
        modelCooldowns.remove(modelCooldownKey(keyId, modelName))
    }

    private fun clearKeyModelCooldowns(keyId: String) {
        val prefix = "$keyId::"
        modelCooldowns.keys.removeIf { it.startsWith(prefix) }
    }

    private fun minActiveModelCooldownUntil(
        keyId: String,
        modelNames: List<String>,
        nowMs: Long = System.currentTimeMillis()
    ): Long {
        var minUntil = Long.MAX_VALUE
        for (model in modelNames) {
            val until = modelCooldowns[modelCooldownKey(keyId, model)] ?: return 0L
            if (until <= nowMs) return 0L
            if (until < minUntil) minUntil = until
        }
        return if (minUntil == Long.MAX_VALUE) 0L else minUntil
    }

    private fun buildCandidateOrder(nowMs: Long): List<StoredApiKeyRecord> {
        val enabledNonInvalid = synchronized(stateLock) {
            cachedRecords.filter { rec ->
                rec.enabled && runtimeHealth[rec.id]?.status != ApiKeyHealthStatus.INVALID
            }
        }
        if (enabledNonInvalid.isEmpty()) return emptyList()

        val healthyReady = mutableListOf<StoredApiKeyRecord>()
        val erroredReady = mutableListOf<StoredApiKeyRecord>()
        val cooling = mutableListOf<Pair<StoredApiKeyRecord, Long>>()
        for (rec in enabledNonInvalid) {
            val h = runtimeHealth[rec.id]
            val until = h?.cooldownUntilMs ?: 0L
            if (until <= nowMs) {
                if (h?.status == ApiKeyHealthStatus.ERROR) {
                    erroredReady.add(rec)
                } else {
                    healthyReady.add(rec)
                }
            } else {
                cooling.add(rec to until)
            }
        }

        fun rotateRoundRobin(list: List<StoredApiKeyRecord>): List<StoredApiKeyRecord> {
            if (list.size <= 1) return list
            val start = (roundRobinCursor.getAndIncrement() and Int.MAX_VALUE) % list.size
            return list.drop(start) + list.take(start)
        }

        val orderedHealthy = rotateRoundRobin(healthyReady)
        val orderedErrored = rotateRoundRobin(erroredReady)
        val orderedCooling = cooling.sortedBy { it.second }.map { it.first }
        return orderedHealthy + orderedErrored + orderedCooling
    }

    private fun updateKeyHealth(
        keyId: String,
        backendLabel: String? = null,
        transform: (RuntimeKeyHealth) -> RuntimeKeyHealth
    ) {
        var shouldRecordRateLimitBackoff = false
        synchronized(stateLock) {
            if (cachedRecords.none { it.id == keyId }) return
            val current = runtimeHealth[keyId] ?: RuntimeKeyHealth()
            val updated = transform(current)
            runtimeHealth[keyId] = updated
            if (backendLabel != null) {
                lastBackendLabel = backendLabel
            }
            var recordPersisted = false
            if (updated.status == ApiKeyHealthStatus.ACTIVE) {
                val now = System.currentTimeMillis()
                cachedRecords = cachedRecords.map { rec ->
                    if (rec.id == keyId && (rec.lastVerifiedLiveAtMs == 0L || now - rec.lastVerifiedLiveAtMs >= VERIFIED_TIMESTAMP_PERSIST_INTERVAL_MS)) {
                        recordPersisted = true
                        rec.copy(lastVerifiedLiveAtMs = now)
                    } else {
                        rec
                    }
                }
            } else if (updated.status == ApiKeyHealthStatus.INVALID) {
                cachedRecords = cachedRecords.map { rec ->
                    if (rec.id == keyId && rec.lastVerifiedLiveAtMs != 0L) {
                        recordPersisted = true
                        rec.copy(lastVerifiedLiveAtMs = 0L)
                    } else {
                        rec
                    }
                }
            }
            if (recordPersisted) {
                persistToDiskLocked(null)
            }
            publishSnapshotLocked()
            if (updated.status == ApiKeyHealthStatus.RATE_LIMITED) {
                shouldRecordRateLimitBackoff = true
            }
        }
        if (shouldRecordRateLimitBackoff) {
            OfflineMediaPipeline.recordRateLimitBackoff()
        }
    }

    internal fun parseRetryAfterHeaderMs(rawHeader: String?, nowMs: Long = System.currentTimeMillis()): Long? {
        val trimmed = rawHeader?.trim().orEmpty()
        if (trimmed.isEmpty()) return null
        val secDouble = trimmed.toDoubleOrNull()?.takeIf { it.isFinite() }
        if (secDouble != null) {
            if (secDouble <= 0.0) return null
            val ms = (secDouble * 1000.0).roundToLong()
            return ms.coerceIn(5_000L, DAILY_QUOTA_COOLDOWN_MS)
        }
        val parsedDateMs = runCatching {
            val fmt = java.text.SimpleDateFormat("EEE, dd MMM yyyy HH:mm:ss z", Locale.US)
            fmt.parse(trimmed)?.time
        }.getOrNull() ?: return null
        val deltaMs = parsedDateMs - nowMs
        if (deltaMs <= 0L) return null
        return deltaMs.coerceIn(5_000L, DAILY_QUOTA_COOLDOWN_MS)
    }

    private fun isDailyQuotaErrorBody(errorBody: String): Boolean {
        val lower = errorBody.lowercase(Locale.US)
        return "per day" in lower || "perday" in lower || "daily" in lower || "rpd" in lower
    }

    internal fun isModelScopedZeroQuota429(code: Int, errorBody: String): Boolean {
        if (code != 429) return false
        val lower = errorBody.lowercase(Locale.US)
        val hasZeroLimit = "limit: 0" in lower ||
            "limit\": 0" in lower ||
            "quotavalue\": \"0\"" in lower ||
            "quota_value\": \"0\"" in lower
        if (!hasZeroLimit) return false
        val isBillingWide = "billing not enabled" in lower ||
            "billing is not enabled" in lower ||
            "enable billing" in lower ||
            "billing account not found" in lower ||
            "billing_not_active" in lower ||
            "not enabled" in lower
        return !isBillingWide
    }

    private fun resolveCooldownDurationMs(
        status: ApiKeyHealthStatus,
        errorBody: String,
        retryAfterMs: Long?
    ): Long {
        if (retryAfterMs != null && status == ApiKeyHealthStatus.RATE_LIMITED) {
            return retryAfterMs
        }
        return when (status) {
            ApiKeyHealthStatus.RATE_LIMITED -> {
                if (isDailyQuotaErrorBody(errorBody)) DAILY_QUOTA_COOLDOWN_MS else RATE_LIMIT_COOLDOWN_MS
            }
            ApiKeyHealthStatus.INVALID -> 0L
            else -> TRANSIENT_ERROR_COOLDOWN_MS
        }
    }

    internal fun classifyHttpFailure(
        code: Int,
        errorBody: String,
        retryAfterMs: Long? = null
    ): Pair<ApiKeyHealthStatus, String> {
        val lower = errorBody.lowercase(Locale.US)
        val cleanSnippet = extractApiErrorMessage(errorBody)
        val isRevokedOrLeaked = "revoked" in lower ||
            "leaked" in lower ||
            "suspended" in lower ||
            "deactivated" in lower ||
            "organization_restricted" in lower ||
            "deleted" in lower ||
            "disabled" in lower
        val isExpired = "expired" in lower
        val isZeroQuotaDead = code == 429 && (
            "limit: 0" in lower ||
                "limit\": 0" in lower ||
                "quotavalue\": \"0\"" in lower ||
                "quota_value\": \"0\"" in lower ||
                "billing not enabled" in lower ||
                "billing is not enabled" in lower ||
                "enable billing" in lower ||
                "billing account not found" in lower ||
                "billing_not_active" in lower ||
                "not enabled" in lower
            )
        return when {
            isZeroQuotaDead -> {
                ApiKeyHealthStatus.INVALID to "Zero-quota or billing-disabled API key rejected (HTTP 429). Create an active free-tier key."
            }
            code == 429 || "resource_exhausted" in lower || "quota" in lower || "rate limit" in lower -> {
                val isDaily = isDailyQuotaErrorBody(errorBody)
                val msg = when {
                    isDaily -> "Daily quota reached (rotating to next key)"
                    retryAfterMs != null -> "Rate limited 429 (cooldown ${retryAfterMs / 1000L}s)"
                    else -> "Rate limited 429 (cooldown 60s)"
                }
                ApiKeyHealthStatus.RATE_LIMITED to msg
            }
            code == 401 || code == 403 ||
                (code == 400 && (
                    isRevokedOrLeaked ||
                        isExpired ||
                        "api_key_invalid" in lower ||
                        "api key not valid" in lower ||
                        "invalid api key" in lower ||
                        "invalid_api_key" in lower ||
                        "permission_denied" in lower ||
                        "unauthorized" in lower ||
                        "not active" in lower
                    )) -> {
                val fallbackMsg = when {
                    isRevokedOrLeaked ->
                        "Revoked, leaked, or suspended API key rejected (HTTP $code). Generate a fresh live key."
                    isExpired ->
                        "Expired API key rejected (HTTP $code). Generate a new live key."
                    code == 401 || code == 403 ->
                        "Revoked or unauthorized API key rejected (HTTP $code). Only live keys are accepted."
                    else ->
                        "Dead or invalid API key rejected (HTTP $code)."
                }
                val finalMsg = when {
                    isRevokedOrLeaked -> fallbackMsg
                    isExpired -> fallbackMsg
                    cleanSnippet.isNotBlank() -> cleanSnippet
                    else -> fallbackMsg
                }
                ApiKeyHealthStatus.INVALID to finalMsg
            }
            else -> {
                ApiKeyHealthStatus.ERROR to (
                    cleanSnippet.ifBlank { "HTTP $code error" }
                )
            }
        }
    }

    private fun extractApiErrorMessage(rawBody: String): String {
        val redacted = redactSecrets(rawBody).trim()
        if (redacted.isEmpty()) return ""
        val parsed = runCatching {
            val root = JSONObject(redacted)
            root.optJSONObject("error")?.optString("message").orEmpty()
                .ifBlank { root.optString("message").orEmpty() }
        }.getOrNull()
        val chosen = if (!parsed.isNullOrBlank()) parsed else redacted
        return chosen.replace('\n', ' ').trim().take(120)
    }

    private fun isModelNotFound(code: Int, errorBody: String): Boolean {
        if (code == 404) return true
        val lower = errorBody.lowercase(Locale.US)
        return code == 400 && (
            "not found" in lower ||
                "not supported for generatecontent" in lower ||
                "thinkingconfig" in lower ||
                "thinking_config" in lower ||
                "thinking level" in lower ||
                "unknown name \"thinking" in lower
            )
    }

    private suspend fun invokeGeminiSubtitleModelAttempt(
        plainKey: String,
        spec: ModelSpec,
        audioBase64: String,
        mimeType: String,
        systemInstruction: String,
        promptText: String,
        chunkDurationMs: Long = 20_000L,
        onStreamText: ((String) -> Unit)?
    ): RestCallResult {
        val startMs = System.currentTimeMillis()
        val callTimeoutMs = resolveChunkCallTimeoutMs(chunkDurationMs)
        return try {
            withTimeout(callTimeoutMs) {
                val override = testHttpExecutorOverride
                if (override != null) {
                    override(plainKey, spec.modelName, false)
                } else {
                    executeSubtitleRestStream(
                        apiKey = plainKey,
                        spec = spec,
                        audioBase64 = audioBase64,
                        mimeType = mimeType,
                        systemInstruction = systemInstruction,
                        promptText = promptText,
                        onStreamText = onStreamText
                    )
                }
            }
        } catch (ce: TimeoutCancellationException) {
            currentCoroutineContext().ensureActive()
            RestCallResult(
                httpCode = 408,
                responseText = "",
                errorBody = "Request timed out",
                latencyMs = System.currentTimeMillis() - startMs,
                transportException = ce
            )
        } catch (ce: CancellationException) {
            throw ce
        } catch (t: Throwable) {
            currentCoroutineContext().ensureActive()
            RestCallResult(
                httpCode = 0,
                responseText = "",
                errorBody = redactSecrets(t.message ?: t.javaClass.simpleName),
                latencyMs = System.currentTimeMillis() - startMs,
                transportException = t
            )
        }
    }

    private suspend fun invokeGroqTranslationAttempt(
        plainKey: String,
        audioBytes: ByteArray,
        mimeType: String,
        contextHint: String,
        chunkDurationMs: Long,
        url: String = GROQ_TRANSLATIONS_URL,
        modelName: String = GROQ_WHISPER_MODEL,
        stripForeignScript: Boolean = true
    ): RestCallResult {
        val startMs = System.currentTimeMillis()
        val callTimeoutMs = resolveChunkCallTimeoutMs(chunkDurationMs)
        return try {
            withTimeout(callTimeoutMs) {
                val override = testHttpExecutorOverride
                val rawResult = if (override != null) {
                    override(plainKey, modelName, false)
                } else {
                    GroqAudioClient.executeWhisperMultipartRest(
                        httpClient = httpClient,
                        url = url,
                        modelName = modelName,
                        apiKey = plainKey,
                        audioBytes = audioBytes,
                        mimeType = mimeType,
                        contextHint = contextHint
                    )
                }
                if (rawResult.httpCode in 200..299 && rawResult.responseText.isNotBlank()) {
                    rawResult.copy(
                        responseText = normalizeGroqVerboseResponseToCueJson(
                            rawBody = rawResult.responseText,
                            fallbackDurationMs = chunkDurationMs,
                            stripForeignScript = stripForeignScript
                        )
                    )
                } else {
                    rawResult
                }
            }
        } catch (ce: TimeoutCancellationException) {
            currentCoroutineContext().ensureActive()
            RestCallResult(
                httpCode = 408,
                responseText = "",
                errorBody = "Groq Whisper request timed out",
                latencyMs = System.currentTimeMillis() - startMs,
                transportException = ce
            )
        } catch (ce: CancellationException) {
            throw ce
        } catch (t: Throwable) {
            currentCoroutineContext().ensureActive()
            RestCallResult(
                httpCode = 0,
                responseText = "",
                errorBody = redactSecrets(t.message ?: t.javaClass.simpleName),
                latencyMs = System.currentTimeMillis() - startMs,
                transportException = t
            )
        }
    }

    private suspend fun invokeGroqCueTranslationAttempt(
        plainKey: String,
        llmModel: String,
        cueJson: String
    ): RestCallResult {
        val startMs = System.currentTimeMillis()
        return try {
            withTimeout(CHUNK_CALL_TIMEOUT_MS) {
                val override = testHttpExecutorOverride
                if (override != null) {
                    override(plainKey, llmModel, false)
                } else {
                    GroqAudioClient.executeTranslateCueJsonRest(
                        httpClient = httpClient,
                        apiKey = plainKey,
                        llmModel = llmModel,
                        cueJson = cueJson
                    )
                }
            }
        } catch (ce: TimeoutCancellationException) {
            currentCoroutineContext().ensureActive()
            RestCallResult(408, "", "Groq translation timed out", System.currentTimeMillis() - startMs, ce)
        } catch (ce: CancellationException) {
            throw ce
        } catch (t: Throwable) {
            currentCoroutineContext().ensureActive()
            RestCallResult(0, "", redactSecrets(t.message ?: t.javaClass.simpleName), System.currentTimeMillis() - startMs, t)
        }
    }

    /**
     * Converts Groq Whisper `verbose_json` (`/audio/translations`) response into canonical
     * `{"detectedLanguage": ..., "cues": [{"startMs": ..., "endMs": ..., "text": ...}]}`.
     * Passes through untouched if already formatted with a `"cues"` array.
     */
    internal fun normalizeGroqVerboseResponseToCueJson(
        rawBody: String,
        fallbackDurationMs: Long = 20_000L,
        stripForeignScript: Boolean = true
    ): String {
        val trimmed = rawBody.trim()
        val obj = runCatching { JSONObject(trimmed) }.getOrNull() ?: return trimmed
        if (obj.has("cues")) return trimmed

        val rawLang = obj.optString("language", "").trim()
        val normalizedLang = if (rawLang.isNotBlank()) {
            rawLang.replaceFirstChar { if (it.isLowerCase()) it.titlecase(Locale.US) else it.toString() }
        } else {
            ""
        }
        val cuesArr = JSONArray()
        val segments = obj.optJSONArray("segments")
        if (segments != null && segments.length() > 0) {
            for (i in 0 until segments.length()) {
                val seg = segments.optJSONObject(i) ?: continue
                val segTextRaw = seg.optString("text", "").trim()
                val segText = if (stripForeignScript) VoiceSubtitleEngine.stripOrDropForeignScript(segTextRaw) else segTextRaw
                if (segText.isEmpty()) continue
                val noSpeechProb = seg.optDouble("no_speech_prob", -1.0)
                val avgLogProb = seg.optDouble("avg_logprob", 0.0)
                val compressionRatio = seg.optDouble("compression_ratio", -1.0)
                if (compressionRatio.isFinite() && compressionRatio > 3.2) continue
                if (noSpeechProb.isFinite()) {
                    if (noSpeechProb >= 0.94) continue
                    if (noSpeechProb >= 0.90 && avgLogProb.isFinite() && avgLogProb < -1.35) continue
                    val lowerSeg = segText.lowercase(Locale.US)
                    if (noSpeechProb >= 0.68 && GROQ_HALLUCINATION_PHRASES.any { it in lowerSeg }) continue
                }
                val startSec = seg.optDouble("start", 0.0).let { if (it.isFinite() && it >= 0.0) it else 0.0 }
                val endSecRaw = seg.optDouble("end", startSec + 2.0)
                val endSec = if (endSecRaw.isFinite() && endSecRaw > startSec) endSecRaw else startSec + 2.0
                val startMs = (startSec * 1000.0).roundToLong().coerceAtLeast(0L)
                val endMs = (endSec * 1000.0).roundToLong().coerceAtLeast(startMs + 350L)
                cuesArr.put(
                    JSONObject().apply {
                        put("startMs", startMs)
                        put("endMs", endMs)
                        put("text", segText)
                    }
                )
            }
        } else {
            val fullTextRaw = obj.optString("text", "").trim()
            val fullText = if (stripForeignScript) VoiceSubtitleEngine.stripOrDropForeignScript(fullTextRaw) else fullTextRaw
            if (fullText.isNotEmpty()) {
                val resolvedFallbackEnd = fallbackDurationMs.coerceAtLeast(1_500L)
                cuesArr.put(
                    JSONObject().apply {
                        put("startMs", 0L)
                        put("endMs", resolvedFallbackEnd)
                        put("text", fullText)
                    }
                )
            }
        }

        return JSONObject().apply {
            put("detectedLanguage", normalizedLang)
            put("cues", cuesArr)
        }.toString()
    }

    /**
     * Routes an audio chunk transcription request across all enabled API keys (Gemini + Groq Whisper)
     * with round-robin load balancing and automatic rate-limit/quota failover.
     */
    suspend fun transcribeAudioChunkViaKeyPool(
        audioBytes: ByteArray,
        mimeType: String,
        systemInstruction: String,
        promptText: String,
        chunkDurationMs: Long = 20_000L,
        contextHint: String = "",
        onStreamText: ((String) -> Unit)? = null
    ): Pair<String, String> {
        val detailed = transcribeAudioChunkDetailedViaKeyPool(
            audioBytes = audioBytes,
            mimeType = mimeType,
            systemInstruction = systemInstruction,
            promptText = promptText,
            chunkDurationMs = chunkDurationMs,
            contextHint = contextHint,
            onStreamText = onStreamText
        )
        return detailed.responseText to detailed.keyLabel
    }

    internal suspend fun transcribeAudioChunkDetailedViaKeyPool(
        audioBytes: ByteArray,
        mimeType: String,
        systemInstruction: String,
        promptText: String,
        chunkDurationMs: Long = 20_000L,
        contextHint: String = "",
        geminiOnly: Boolean = false,
        onStreamText: ((String) -> Unit)? = null
    ): KeyPoolTranscriptionResult = withContext(Dispatchers.IO) {
        if (audioBytes.isEmpty()) {
            throw IllegalArgumentException("Audio clip is empty.")
        }
        val allCandidates = buildCandidateOrder(System.currentTimeMillis())
        val candidates = if (geminiOnly) {
            allCandidates.filter { it.resolvedProvider() == AiKeyProvider.GEMINI }
        } else {
            allCandidates
        }
        if (candidates.isEmpty()) {
            throw ApiKeyPoolExhaustedException(
                if (geminiOnly) "No active Gemini API keys available for targeted window verification."
                else "No active Gemini or Groq API keys available in pool."
            )
        }

        var audioBase64Cache: String? = null
        fun getAudioBase64(): String =
            audioBase64Cache ?: Base64.encodeToString(audioBytes, Base64.NO_WRAP).also { audioBase64Cache = it }

        var lastFailureMessage = "All API keys failed."
        var skippedCoolingKeys = 0
        val fallbackEligibleGeminiKeys = mutableListOf<Triple<StoredApiKeyRecord, String, Int>>()
        val fallbackEligibleGroqKeys = mutableListOf<Pair<StoredApiKeyRecord, String>>()

        // Pass 1: Rotate across all ready keys using the first non-cooling model per key.
        // Daily/RPM quota errors cool ONLY that (key, model) pair so alternate models with
        // separate quotas (e.g. gemini-3.5-flash-lite / gemini-3.1-flash-lite / whisper-large-v3-turbo)
        // immediately take over without benching the whole key.
        for (record in candidates) {
            currentCoroutineContext().ensureActive()
            val plainKey = decryptKey(record.encryptedKey)
            if (plainKey.isNullOrBlank()) {
                updateKeyHealth(record.id) {
                    it.copy(
                        status = ApiKeyHealthStatus.INVALID,
                        lastError = "Stored key could not be decrypted; please re-add it.",
                        failureCount = it.failureCount + 1
                    )
                }
                continue
            }

            val provider = record.resolvedProvider()
            if (provider == AiKeyProvider.GROQ) {
                val nowMs = System.currentTimeMillis()
                if (isModelCoolingDown(record.id, GROQ_WHISPER_MODEL, nowMs)) {
                    if (!isModelCoolingDown(record.id, GroqAudioClient.GROQ_WHISPER_TURBO_MODEL, nowMs)) {
                        fallbackEligibleGroqKeys.add(record to plainKey)
                    }
                    continue
                }
                val res = invokeGroqTranslationAttempt(
                    plainKey = plainKey,
                    audioBytes = audioBytes,
                    mimeType = mimeType,
                    contextHint = contextHint,
                    chunkDurationMs = chunkDurationMs,
                    url = GROQ_TRANSLATIONS_URL,
                    modelName = GROQ_WHISPER_MODEL
                )
                if (res.httpCode in 200..299 && res.responseText.isNotBlank()) {
                    clearModelCooldown(record.id, GROQ_WHISPER_MODEL)
                    val latency = res.latencyMs.coerceAtLeast(1L)
                    totalRoutedCounter.incrementAndGet()
                    updateKeyHealth(record.id, backendLabel = "Groq (${record.label})") {
                        it.copy(
                            status = ApiKeyHealthStatus.ACTIVE,
                            lastLatencyMs = latency,
                            lastModel = GROQ_WHISPER_MODEL,
                            lastError = null,
                            cooldownUntilMs = 0L,
                            successCount = it.successCount + 1
                        )
                    }
                    return@withContext KeyPoolTranscriptionResult(
                        responseText = res.responseText,
                        keyLabel = record.label,
                        finishReason = res.finishReason
                    )
                }

                val (status, friendlyErr) = classifyHttpFailure(res.httpCode, res.errorBody, res.retryAfterMs)
                lastFailureMessage = "${record.label}: $friendlyErr"
                val isClientTimeoutOrNet = res.httpCode == 408 || res.httpCode == 0
                val failNow = System.currentTimeMillis()
                val cooldownDurationMs = if (isClientTimeoutOrNet) {
                    0L
                } else {
                    resolveCooldownDurationMs(status, res.errorBody, res.retryAfterMs)
                }
                if (status != ApiKeyHealthStatus.INVALID && cooldownDurationMs > 0L) {
                    setModelCooldown(record.id, GROQ_WHISPER_MODEL, failNow + cooldownDurationMs)
                }
                val wholeKeyCooldown = if (status == ApiKeyHealthStatus.INVALID || isClientTimeoutOrNet) {
                    0L
                } else {
                    minActiveModelCooldownUntil(record.id, GROQ_AUDIO_MODEL_NAMES, failNow)
                }
                val hasTurboAvailable = status != ApiKeyHealthStatus.INVALID &&
                    !isModelCoolingDown(record.id, GroqAudioClient.GROQ_WHISPER_TURBO_MODEL, failNow)
                if (hasTurboAvailable) {
                    fallbackEligibleGroqKeys.add(record to plainKey)
                }
                updateKeyHealth(record.id) {
                    it.copy(
                        status = if (hasTurboAvailable && status == ApiKeyHealthStatus.RATE_LIMITED) {
                            if (it.successCount > 0) ApiKeyHealthStatus.ACTIVE else ApiKeyHealthStatus.UNTESTED
                        } else {
                            status
                        },
                        lastLatencyMs = res.latencyMs.takeIf { l -> l > 0L },
                        lastModel = GROQ_WHISPER_MODEL,
                        lastError = if (hasTurboAvailable) "$friendlyErr (turbo fallback queued)" else friendlyErr,
                        cooldownUntilMs = wholeKeyCooldown,
                        failureCount = it.failureCount + 1
                    )
                }
                Log.w(TAG, "Groq key ${record.maskedPreview} ($GROQ_WHISPER_MODEL) failed [${res.httpCode}]: $friendlyErr")
                continue
            }

            // Gemini path: choose first non-cooling model on this key; skip key cleanly if all models are cooling
            val audioBase64 = getAudioBase64()
            val nowMs = System.currentTimeMillis()
            val startIdx = MODEL_CASCADE.indexOfFirst { !isModelCoolingDown(record.id, it.modelName, nowMs) }
            if (startIdx < 0) {
                skippedCoolingKeys++
                lastFailureMessage = "${record.label}: All Gemini models are cooling down after rate limits."
                continue
            }
            var rotatedEarly = false
            for (idx in startIdx until MODEL_CASCADE.size) {
                currentCoroutineContext().ensureActive()
                val spec = MODEL_CASCADE[idx]
                if (idx != startIdx && isModelCoolingDown(record.id, spec.modelName, System.currentTimeMillis())) {
                    continue
                }
                val result = invokeGeminiSubtitleModelAttempt(
                    plainKey = plainKey,
                    spec = spec,
                    audioBase64 = audioBase64,
                    mimeType = mimeType,
                    systemInstruction = systemInstruction,
                    promptText = promptText,
                    chunkDurationMs = chunkDurationMs,
                    onStreamText = onStreamText
                )

                if (result.httpCode in 200..299 && result.responseText.isNotBlank()) {
                    clearModelCooldown(record.id, spec.modelName)
                    val latency = result.latencyMs.coerceAtLeast(1L)
                    totalRoutedCounter.incrementAndGet()
                    updateKeyHealth(record.id, backendLabel = "Gemini (${record.label})") {
                        it.copy(
                            status = ApiKeyHealthStatus.ACTIVE,
                            lastLatencyMs = latency,
                            lastModel = spec.modelName,
                            lastError = null,
                            cooldownUntilMs = 0L,
                            successCount = it.successCount + 1
                        )
                    }
                    return@withContext KeyPoolTranscriptionResult(
                        responseText = result.responseText,
                        keyLabel = record.label,
                        finishReason = result.finishReason
                    )
                }

                if (result.httpCode in 200..299 && result.responseText.isBlank()) {
                    lastFailureMessage = "${record.label}: AI returned an empty or blocked subtitle stream."
                    updateKeyHealth(record.id) {
                        it.copy(
                            lastLatencyMs = result.latencyMs.takeIf { l -> l > 0L },
                            lastError = "Empty or filtered response on ${spec.modelName}",
                            failureCount = it.failureCount + 1
                        )
                    }
                    continue
                }
                if (isModelNotFound(result.httpCode, result.errorBody)) {
                    setModelCooldown(record.id, spec.modelName, System.currentTimeMillis() + DAILY_QUOTA_COOLDOWN_MS)
                    continue
                }

                val failNow = System.currentTimeMillis()
                val rawClassified = classifyHttpFailure(result.httpCode, result.errorBody, result.retryAfterMs)
                val otherModelsAvailable = MODEL_CASCADE.any {
                    it.modelName != spec.modelName && !isModelCoolingDown(record.id, it.modelName, failNow)
                }
                val isModelScopedZeroQuota = isModelScopedZeroQuota429(result.httpCode, result.errorBody) && otherModelsAvailable
                val status = if (isModelScopedZeroQuota) ApiKeyHealthStatus.RATE_LIMITED else rawClassified.first
                val friendlyErr = if (isModelScopedZeroQuota) {
                    "Zero free-tier quota on ${spec.modelName} (falling back to alternate Gemini model)"
                } else {
                    rawClassified.second
                }
                lastFailureMessage = "${record.label}: $friendlyErr"

                val isClientTimeoutOrNet = result.httpCode == 408 || result.httpCode == 0
                val cooldownDurationMs = when {
                    isClientTimeoutOrNet -> 0L
                    isModelScopedZeroQuota -> DAILY_QUOTA_COOLDOWN_MS
                    else -> resolveCooldownDurationMs(status, result.errorBody, result.retryAfterMs)
                }
                if (status != ApiKeyHealthStatus.INVALID && cooldownDurationMs > 0L) {
                    setModelCooldown(record.id, spec.modelName, failNow + cooldownDurationMs)
                }
                val hasAltModel = status != ApiKeyHealthStatus.INVALID &&
                    MODEL_CASCADE.any { it.modelName != spec.modelName && !isModelCoolingDown(record.id, it.modelName, failNow) }
                val wholeKeyCooldown = if (status == ApiKeyHealthStatus.INVALID || isClientTimeoutOrNet) {
                    0L
                } else {
                    minActiveModelCooldownUntil(record.id, GEMINI_MODEL_NAMES, failNow)
                }

                updateKeyHealth(record.id) {
                    it.copy(
                        status = if (hasAltModel && status == ApiKeyHealthStatus.RATE_LIMITED) {
                            if (it.successCount > 0) ApiKeyHealthStatus.ACTIVE else ApiKeyHealthStatus.UNTESTED
                        } else {
                            status
                        },
                        lastLatencyMs = result.latencyMs.takeIf { l -> l > 0L },
                        lastError = when {
                            result.httpCode == 408 -> "Request timed out — retrying automatically"
                            hasAltModel -> "${spec.modelName}: $friendlyErr (other models still ready)"
                            else -> friendlyErr
                        },
                        cooldownUntilMs = wholeKeyCooldown,
                        failureCount = it.failureCount + 1
                    )
                }
                Log.w(TAG, "Key ${record.maskedPreview} (${spec.modelName}) failed [${result.httpCode}]: $friendlyErr")

                if (hasAltModel) {
                    fallbackEligibleGeminiKeys.add(Triple(record, plainKey, (idx + 1) % MODEL_CASCADE.size))
                }
                rotatedEarly = true
                break
            }

            if (!rotatedEarly) {
                updateKeyHealth(record.id) {
                    it.copy(
                        status = ApiKeyHealthStatus.ERROR,
                        lastError = "No supported Gemini Flash models available on this key.",
                        cooldownUntilMs = System.currentTimeMillis() + TRANSIENT_ERROR_COOLDOWN_MS,
                        failureCount = it.failureCount + 1
                    )
                }
            }
        }

        // Pass 2A: Alternate non-cooling Gemini models on eligible keys (excluding the already-tried
        // model at (startIdx - 1), since offset runs up to size - 2 when MODEL_CASCADE.size > 1).
        val audioBase64 = if (fallbackEligibleGeminiKeys.isNotEmpty()) getAudioBase64() else ""
        for ((record, plainKey, startIdx) in fallbackEligibleGeminiKeys) {
            val altCount = (MODEL_CASCADE.size - 1).coerceAtLeast(1)
            var transientTimeoutAttempts = 0
            for (offset in 0 until altCount) {
                val idx = (startIdx + offset) % MODEL_CASCADE.size
                currentCoroutineContext().ensureActive()
                val spec = MODEL_CASCADE[idx]
                if (isModelCoolingDown(record.id, spec.modelName, System.currentTimeMillis())) {
                    continue
                }
                val result = invokeGeminiSubtitleModelAttempt(
                    plainKey = plainKey,
                    spec = spec,
                    audioBase64 = audioBase64,
                    mimeType = mimeType,
                    systemInstruction = systemInstruction,
                    promptText = promptText,
                    chunkDurationMs = chunkDurationMs,
                    onStreamText = onStreamText
                )
                if (result.httpCode in 200..299 && result.responseText.isNotBlank()) {
                    clearModelCooldown(record.id, spec.modelName)
                    val latency = result.latencyMs.coerceAtLeast(1L)
                    totalRoutedCounter.incrementAndGet()
                    updateKeyHealth(record.id, backendLabel = "Gemini (${record.label})") {
                        it.copy(
                            status = ApiKeyHealthStatus.ACTIVE,
                            lastLatencyMs = latency,
                            lastModel = spec.modelName,
                            lastError = null,
                            cooldownUntilMs = 0L,
                            successCount = it.successCount + 1
                        )
                    }
                    return@withContext KeyPoolTranscriptionResult(
                        responseText = result.responseText,
                        keyLabel = record.label,
                        finishReason = result.finishReason
                    )
                }
                if (result.httpCode in 200..299 && result.responseText.isBlank()) {
                    lastFailureMessage = "${record.label}: AI returned an empty or blocked subtitle stream."
                    updateKeyHealth(record.id) {
                        it.copy(
                            lastLatencyMs = result.latencyMs.takeIf { l -> l > 0L },
                            lastError = "Empty or filtered response on ${spec.modelName}",
                            failureCount = it.failureCount + 1
                        )
                    }
                    continue
                }
                if (isModelNotFound(result.httpCode, result.errorBody)) {
                    setModelCooldown(record.id, spec.modelName, System.currentTimeMillis() + DAILY_QUOTA_COOLDOWN_MS)
                    continue
                }
                val failNow = System.currentTimeMillis()
                val rawClassified = classifyHttpFailure(result.httpCode, result.errorBody, result.retryAfterMs)
                val otherModelsAvailable = MODEL_CASCADE.any {
                    it.modelName != spec.modelName && !isModelCoolingDown(record.id, it.modelName, failNow)
                }
                val isModelScopedZeroQuota = isModelScopedZeroQuota429(result.httpCode, result.errorBody) && otherModelsAvailable
                val status = if (isModelScopedZeroQuota) ApiKeyHealthStatus.RATE_LIMITED else rawClassified.first
                val friendlyErr = if (isModelScopedZeroQuota) {
                    "Zero free-tier quota on ${spec.modelName} (falling back to alternate Gemini model)"
                } else {
                    rawClassified.second
                }
                lastFailureMessage = "${record.label}: $friendlyErr"
                val isClientTimeoutOrNet = result.httpCode == 408 || result.httpCode == 0
                val cooldownDurationMs = when {
                    isClientTimeoutOrNet -> 0L
                    isModelScopedZeroQuota -> DAILY_QUOTA_COOLDOWN_MS
                    else -> resolveCooldownDurationMs(status, result.errorBody, result.retryAfterMs)
                }
                if (status != ApiKeyHealthStatus.INVALID && cooldownDurationMs > 0L) {
                    setModelCooldown(record.id, spec.modelName, failNow + cooldownDurationMs)
                }
                val wholeKeyCooldown = if (status == ApiKeyHealthStatus.INVALID || isClientTimeoutOrNet) {
                    0L
                } else {
                    minActiveModelCooldownUntil(record.id, GEMINI_MODEL_NAMES, failNow)
                }
                val stillHasAltModel = status != ApiKeyHealthStatus.INVALID &&
                    MODEL_CASCADE.any { !isModelCoolingDown(record.id, it.modelName, failNow) }
                updateKeyHealth(record.id) {
                    it.copy(
                        status = if (stillHasAltModel && status == ApiKeyHealthStatus.RATE_LIMITED) {
                            if (it.successCount > 0) ApiKeyHealthStatus.ACTIVE else ApiKeyHealthStatus.UNTESTED
                        } else {
                            status
                        },
                        lastLatencyMs = result.latencyMs.takeIf { l -> l > 0L },
                        lastError = if (result.httpCode == 408) "Request timed out — retrying automatically" else friendlyErr,
                        cooldownUntilMs = wholeKeyCooldown,
                        failureCount = it.failureCount + 1
                    )
                }
                if (status == ApiKeyHealthStatus.INVALID) {
                    break
                }
                // Cap sequential client-timeout/network retries per key so a stall rotates quickly.
                if (isClientTimeoutOrNet && ++transientTimeoutAttempts >= 1) {
                    break
                }
            }
        }

        // Pass 2B: Groq separate-quota fallback via `whisper-large-v3-turbo` (`/audio/transcriptions`).
        // English speech returns directly; non-English speech is translated via Groq Chat Completions
        // (`llama-3.3-70b-versatile` -> `llama-3.1-8b-instant`) with per-(key, llmModel) cooldowns.
        for ((record, plainKey) in fallbackEligibleGroqKeys) {
            currentCoroutineContext().ensureActive()
            val turboNow = System.currentTimeMillis()
            if (isModelCoolingDown(record.id, GroqAudioClient.GROQ_WHISPER_TURBO_MODEL, turboNow)) {
                continue
            }
            val anyGroqLlmReady = GroqAudioClient.GROQ_TRANSLATION_LLM_CASCADE.any {
                !isModelCoolingDown(record.id, it, turboNow)
            }
            if (!anyGroqLlmReady) {
                lastFailureMessage = "${record.label}: Groq translation models are cooling down; skipping Whisper Turbo to preserve audio quota."
                continue
            }
            val turboRes = invokeGroqTranslationAttempt(
                plainKey = plainKey,
                audioBytes = audioBytes,
                mimeType = mimeType,
                contextHint = contextHint,
                chunkDurationMs = chunkDurationMs,
                url = GroqAudioClient.GROQ_TRANSCRIPTIONS_URL,
                modelName = GroqAudioClient.GROQ_WHISPER_TURBO_MODEL,
                stripForeignScript = false
            )
            if (turboRes.httpCode in 200..299 && turboRes.responseText.isNotBlank()) {
                clearModelCooldown(record.id, GroqAudioClient.GROQ_WHISPER_TURBO_MODEL)
                val detectedLang = runCatching {
                    JSONObject(turboRes.responseText).optString("detectedLanguage", "")
                }.getOrDefault("")
                val englishAttemptJson = if (detectedLang.isBlank() || GroqAudioClient.isEnglishLanguageName(detectedLang)) {
                    runCatching {
                        val obj = JSONObject(turboRes.responseText)
                        val arr = obj.optJSONArray("cues")
                        val cleaned = JSONArray()
                        var rawNonEmptyCueCount = 0
                        if (arr != null) {
                            for (i in 0 until arr.length()) {
                                val c = arr.optJSONObject(i) ?: continue
                                val rawText = c.optString("text", "").trim()
                                if (rawText.isNotEmpty()) rawNonEmptyCueCount++
                                val cleanText = VoiceSubtitleEngine.stripOrDropForeignScript(rawText)
                                if (cleanText.isNotEmpty()) {
                                    cleaned.put(
                                        JSONObject().apply {
                                            put("startMs", c.optLong("startMs", 0L))
                                            put("endMs", c.optLong("endMs", 0L))
                                            put("text", cleanText)
                                        }
                                    )
                                }
                            }
                        }
                        if (rawNonEmptyCueCount > 0 && cleaned.length() < rawNonEmptyCueCount) {
                            // Partial or unlabeled non-English speech: escalate whole cue set to LLM translation.
                            null
                        } else {
                            JSONObject().apply {
                                put("detectedLanguage", obj.optString("detectedLanguage", "English"))
                                put("cues", cleaned)
                            }.toString()
                        }
                    }.getOrNull()
                } else {
                    null
                }
                var lastLlmStatus: ApiKeyHealthStatus? = null
                var lastLlmErr: String? = null
                val finalCueJson = if (englishAttemptJson != null) {
                    englishAttemptJson
                } else {
                    var translated: String? = null
                    for (llmModel in GroqAudioClient.GROQ_TRANSLATION_LLM_CASCADE) {
                        currentCoroutineContext().ensureActive()
                        if (isModelCoolingDown(record.id, llmModel, System.currentTimeMillis())) continue
                        val transRes = invokeGroqCueTranslationAttempt(
                            plainKey = plainKey,
                            llmModel = llmModel,
                            cueJson = turboRes.responseText
                        )
                        if (transRes.httpCode in 200..299 && transRes.responseText.isNotBlank()) {
                            clearModelCooldown(record.id, llmModel)
                            translated = transRes.responseText
                            break
                        }
                        val (tStatus, tErr) = classifyHttpFailure(transRes.httpCode, transRes.errorBody, transRes.retryAfterMs)
                        lastLlmStatus = tStatus
                        lastLlmErr = tErr
                        val tCooldownMs = if (transRes.httpCode == 408 || transRes.httpCode == 0) 0L else resolveCooldownDurationMs(tStatus, transRes.errorBody, transRes.retryAfterMs)
                        if (tStatus != ApiKeyHealthStatus.INVALID && tCooldownMs > 0L) {
                            setModelCooldown(record.id, llmModel, System.currentTimeMillis() + tCooldownMs)
                        }
                        lastFailureMessage = "${record.label} ($llmModel): $tErr"
                        if (tStatus == ApiKeyHealthStatus.INVALID) break
                    }
                    translated
                }
                if (!finalCueJson.isNullOrBlank()) {
                    val latency = turboRes.latencyMs.coerceAtLeast(1L)
                    totalRoutedCounter.incrementAndGet()
                    updateKeyHealth(record.id, backendLabel = "Groq Turbo (${record.label})") {
                        it.copy(
                            status = ApiKeyHealthStatus.ACTIVE,
                            lastLatencyMs = latency,
                            lastModel = GroqAudioClient.GROQ_WHISPER_TURBO_MODEL,
                            lastError = null,
                            cooldownUntilMs = 0L,
                            successCount = it.successCount + 1
                        )
                    }
                    return@withContext KeyPoolTranscriptionResult(
                        responseText = finalCueJson,
                        keyLabel = record.label,
                        finishReason = turboRes.finishReason
                    )
                }
                if (lastLlmStatus != null) {
                    val errStatus = lastLlmStatus
                    val failNow = System.currentTimeMillis()
                    updateKeyHealth(record.id) {
                        it.copy(
                            status = if (errStatus == ApiKeyHealthStatus.INVALID) ApiKeyHealthStatus.INVALID else it.status,
                            lastError = lastLlmErr ?: "Groq LLM translation failed",
                            cooldownUntilMs = if (errStatus == ApiKeyHealthStatus.INVALID) 0L else maxOf(
                                it.cooldownUntilMs,
                                minActiveModelCooldownUntil(record.id, GroqAudioClient.GROQ_TRANSLATION_LLM_CASCADE, failNow)
                            ),
                            failureCount = it.failureCount + 1
                        )
                    }
                }
                continue
            }

            val (status, friendlyErr) = classifyHttpFailure(turboRes.httpCode, turboRes.errorBody, turboRes.retryAfterMs)
            lastFailureMessage = "${record.label}: $friendlyErr"
            val failNow = System.currentTimeMillis()
            val isClientTimeoutOrNet = turboRes.httpCode == 408 || turboRes.httpCode == 0
            val cooldownDurationMs = if (isClientTimeoutOrNet) {
                0L
            } else {
                resolveCooldownDurationMs(status, turboRes.errorBody, turboRes.retryAfterMs)
            }
            if (status != ApiKeyHealthStatus.INVALID && cooldownDurationMs > 0L) {
                setModelCooldown(record.id, GroqAudioClient.GROQ_WHISPER_TURBO_MODEL, failNow + cooldownDurationMs)
            }
            val wholeKeyCooldown = if (status == ApiKeyHealthStatus.INVALID || isClientTimeoutOrNet) {
                0L
            } else {
                minActiveModelCooldownUntil(record.id, GROQ_AUDIO_MODEL_NAMES, failNow)
            }
            updateKeyHealth(record.id) {
                it.copy(
                    status = status,
                    lastLatencyMs = turboRes.latencyMs.takeIf { l -> l > 0L },
                    lastModel = GroqAudioClient.GROQ_WHISPER_TURBO_MODEL,
                    lastError = friendlyErr,
                    cooldownUntilMs = wholeKeyCooldown,
                    failureCount = it.failureCount + 1
                )
            }
        }

        throw ApiKeyPoolExhaustedException(lastFailureMessage)
    }

    /**
     * Runs a fast live probe against a single saved API key (Gemini or Groq Whisper),
     * recording real live latency, responding model name, and exact health status.
     */
    suspend fun testSingleKey(keyId: String): ApiKeyEntry? = withContext(Dispatchers.IO) {
        val (probeEpoch, record) = synchronized(stateLock) {
            accountEpoch.get() to cachedRecords.firstOrNull { it.id == keyId }
        }
        if (record == null) return@withContext null
        val plainKey = decryptKey(record.encryptedKey)
        if (plainKey.isNullOrBlank()) {
            if (accountEpoch.get() != probeEpoch) return@withContext null
            updateKeyHealth(record.id) {
                it.copy(
                    status = ApiKeyHealthStatus.INVALID,
                    lastError = "Key could not be decrypted; remove and re-add it."
                )
            }
            return@withContext _stateFlow.value.keys.firstOrNull { it.id == keyId }
        }

        val previousHealth = synchronized(stateLock) {
            if (accountEpoch.get() != probeEpoch) return@withContext null
            runtimeHealth[record.id]?.takeIf { it.status != ApiKeyHealthStatus.TESTING }
        }
        updateKeyHealth(record.id) {
            it.copy(status = ApiKeyHealthStatus.TESTING, lastError = null)
        }

        var completedProbe = false
        try {
            if (record.resolvedProvider() == AiKeyProvider.GROQ) {
                val startMs = System.currentTimeMillis()
                val res = try {
                    withTimeout(LIVE_TEST_TIMEOUT_MS) {
                        val override = testHttpExecutorOverride
                        if (override != null) {
                            override(plainKey, GROQ_WHISPER_MODEL, true)
                        } else {
                            executeGroqLivePingRest(plainKey)
                        }
                    }
                } catch (ce: TimeoutCancellationException) {
                    currentCoroutineContext().ensureActive()
                    RestCallResult(408, "", "Groq live test timed out", System.currentTimeMillis() - startMs, ce)
                } catch (ce: CancellationException) {
                    throw ce
                } catch (t: Throwable) {
                    currentCoroutineContext().ensureActive()
                    RestCallResult(0, "", redactSecrets(t.message ?: t.javaClass.simpleName), System.currentTimeMillis() - startMs, t)
                }

                if (accountEpoch.get() != probeEpoch) return@withContext null
                if (res.httpCode in 200..299 && res.responseText.isNotBlank()) {
                    clearModelCooldown(record.id, GROQ_WHISPER_MODEL)
                    val latency = res.latencyMs.takeIf { it > 0L } ?: (System.currentTimeMillis() - startMs)
                    updateKeyHealth(record.id) {
                        it.copy(
                            status = ApiKeyHealthStatus.ACTIVE,
                            lastLatencyMs = latency,
                            lastModel = GROQ_WHISPER_MODEL,
                            lastError = null,
                            cooldownUntilMs = 0L
                        )
                    }
                } else {
                    val (status, msg) = classifyHttpFailure(res.httpCode, res.errorBody, res.retryAfterMs)
                    val isClientTimeoutOrNet = res.httpCode == 408 || res.httpCode == 0
                    val displayMsg = if (res.httpCode == 408) "Timed out — check connection and tap Test again" else msg
                    val cooldownDurationMs = if (isClientTimeoutOrNet) 0L else resolveCooldownDurationMs(status, res.errorBody, res.retryAfterMs)
                    val cooldownUntil = if (cooldownDurationMs > 0L) System.currentTimeMillis() + cooldownDurationMs else 0L
                    updateKeyHealth(record.id) {
                        it.copy(
                            status = status,
                            lastLatencyMs = res.latencyMs.takeIf { l -> l > 0L },
                            lastModel = GROQ_WHISPER_MODEL,
                            lastError = displayMsg,
                            cooldownUntilMs = cooldownUntil
                        )
                    }
                }
                completedProbe = true
                return@withContext _stateFlow.value.keys.firstOrNull { it.id == keyId }
            }

            // Gemini live probe: start with fastest lightweight model, fall through on 404 or one transient timeout/5xx
            var lastResult: RestCallResult? = null
            var testedModel = ""
            var transientFallbackAttempts = 0
            for (spec in LIVE_TEST_MODEL_CASCADE) {
                currentCoroutineContext().ensureActive()
                if (accountEpoch.get() != probeEpoch) return@withContext null
                testedModel = spec.modelName
                val startMs = System.currentTimeMillis()
                val res = try {
                    withTimeout(LIVE_TEST_TIMEOUT_MS) {
                        val override = testHttpExecutorOverride
                        if (override != null) {
                            override(plainKey, spec.modelName, true)
                        } else {
                            executeLivePingRest(plainKey, spec)
                        }
                    }
                } catch (ce: TimeoutCancellationException) {
                    currentCoroutineContext().ensureActive()
                    RestCallResult(408, "", "Live test timed out", System.currentTimeMillis() - startMs, ce)
                } catch (ce: CancellationException) {
                    throw ce
                } catch (t: Throwable) {
                    currentCoroutineContext().ensureActive()
                    RestCallResult(0, "", redactSecrets(t.message ?: t.javaClass.simpleName), System.currentTimeMillis() - startMs, t)
                }
                lastResult = res

                if (accountEpoch.get() != probeEpoch) return@withContext null
                if (res.httpCode in 200..299 && res.responseText.isNotBlank()) {
                    clearModelCooldown(record.id, spec.modelName)
                    val latency = res.latencyMs.takeIf { it > 0L } ?: (System.currentTimeMillis() - startMs)
                    updateKeyHealth(record.id) {
                        it.copy(
                            status = ApiKeyHealthStatus.ACTIVE,
                            lastLatencyMs = latency,
                            lastModel = spec.modelName,
                            lastError = null,
                            cooldownUntilMs = 0L
                        )
                    }
                    completedProbe = true
                    return@withContext _stateFlow.value.keys.firstOrNull { it.id == keyId }
                }

                if (isModelNotFound(res.httpCode, res.errorBody)) {
                    continue
                }
                val isTransientModelBlip = res.httpCode == 408 || res.httpCode == 500 || res.httpCode == 502 || res.httpCode == 503 || res.httpCode == 504
                if (isTransientModelBlip && transientFallbackAttempts < 1) {
                    transientFallbackAttempts++
                    continue
                }
                break
            }

            if (accountEpoch.get() != probeEpoch) return@withContext null
            val finalRes = lastResult
            if (finalRes != null) {
                val (status, msg) = classifyHttpFailure(finalRes.httpCode, finalRes.errorBody, finalRes.retryAfterMs)
                val isClientTimeoutOrNet = finalRes.httpCode == 408 || finalRes.httpCode == 0
                val displayMsg = if (finalRes.httpCode == 408) {
                    "Timed out — check connection and tap Test again"
                } else {
                    msg
                }
                val cooldownDurationMs = if (isClientTimeoutOrNet) {
                    0L
                } else {
                    resolveCooldownDurationMs(status, finalRes.errorBody, finalRes.retryAfterMs)
                }
                val cooldownUntil = if (cooldownDurationMs > 0L) System.currentTimeMillis() + cooldownDurationMs else 0L
                updateKeyHealth(record.id) {
                    it.copy(
                        status = status,
                        lastLatencyMs = finalRes.latencyMs.takeIf { l -> l > 0L },
                        lastModel = testedModel,
                        lastError = displayMsg,
                        cooldownUntilMs = cooldownUntil
                    )
                }
            }
            completedProbe = true
            _stateFlow.value.keys.firstOrNull { it.id == keyId }
        } finally {
            if (!completedProbe && accountEpoch.get() == probeEpoch) {
                updateKeyHealth(record.id) { current ->
                    if (current.status == ApiKeyHealthStatus.TESTING) {
                        previousHealth ?: RuntimeKeyHealth(status = ApiKeyHealthStatus.UNTESTED)
                    } else {
                        current
                    }
                }
            }
        }
    }

    /**
     * Tests all enabled keys concurrently (max 4 parallel probes) and updates live status pills.
     * Concurrent callers coalesce onto the in-flight batch and await its completion instead of
     * returning early with stale UNTESTED key statuses.
     */
    suspend fun testAllKeys() = withContext(Dispatchers.IO) {
        var existingBatch: CompletableDeferred<Unit>? = null
        var ownedBatch: CompletableDeferred<Unit>? = null
        val targetIds = synchronized(stateLock) {
            val active = inFlightTestAllDeferred
            if (testingAllInProgress && active != null) {
                existingBatch = active
                emptyList()
            } else {
                val ids = cachedRecords.filter { it.enabled }.map { it.id }
                if (ids.isEmpty()) {
                    emptyList()
                } else {
                    val batch = CompletableDeferred<Unit>()
                    ownedBatch = batch
                    inFlightTestAllDeferred = batch
                    testingAllInProgress = true
                    publishSnapshotLocked()
                    ids
                }
            }
        }
        val waitTarget = existingBatch
        if (waitTarget != null) {
            waitTarget.await()
            return@withContext
        }
        if (targetIds.isEmpty()) return@withContext
        var completedNormally = false
        try {
            val sem = Semaphore(4)
            coroutineScope {
                targetIds.map { id ->
                    async {
                        sem.withPermit {
                            testSingleKey(id)
                        }
                    }
                }.awaitAll()
            }
            completedNormally = true
        } finally {
            val batchToComplete = synchronized(stateLock) {
                val done = ownedBatch
                if (inFlightTestAllDeferred === done) {
                    testingAllInProgress = false
                    inFlightTestAllDeferred = null
                }
                publishSnapshotLocked()
                done
            }
            if (completedNormally) {
                batchToComplete?.complete(Unit)
            } else {
                batchToComplete?.cancel(CancellationException("API key live-test batch did not complete"))
            }
        }
    }

    private suspend fun executeGroqLivePingRest(apiKey: String): RestCallResult {
        if (AuraApiClient.offlineOnlyMode) {
            return RestCallResult(httpCode = 0, responseText = "", errorBody = "Offline-Only Mode is active")
        }
        val startMs = System.currentTimeMillis()
        val req = Request.Builder()
            .url(GROQ_MODELS_URL)
            .header("Authorization", "Bearer $apiKey")
            .get()
            .build()
        val call = httpClient.newCall(req)
        val cancelHandle = currentCoroutineContext()[Job]?.invokeOnCompletion { cause ->
            if (cause != null) call.cancel()
        }
        try {
            call.execute().use { resp ->
                val bodyStr = resp.body?.readUtf8Bounded(2L * 1024L * 1024L).orEmpty()
                val latency = (System.currentTimeMillis() - startMs).coerceAtLeast(1L)
                if (!resp.isSuccessful) {
                    return RestCallResult(
                        httpCode = resp.code,
                        responseText = "",
                        errorBody = redactSecrets(bodyStr),
                        latencyMs = latency,
                        retryAfterMs = GroqAudioClient.resolveRetryAfterMs(
                            resp.header("Retry-After"),
                            resp.header("x-ratelimit-reset-requests"),
                            resp.header("x-ratelimit-reset-tokens")
                        )
                    )
                }
                val hasWhisper = runCatching {
                    val dataArr = JSONObject(bodyStr).optJSONArray("data")
                    var found = false
                    if (dataArr != null) {
                        for (i in 0 until dataArr.length()) {
                            val id = dataArr.optJSONObject(i)?.optString("id").orEmpty()
                            if (id.equals(GROQ_WHISPER_MODEL, ignoreCase = true) ||
                                id.equals(GroqAudioClient.GROQ_WHISPER_TURBO_MODEL, ignoreCase = true)
                            ) {
                                found = true
                                break
                            }
                        }
                    }
                    found
                }.getOrDefault(false)
                if (!hasWhisper) {
                    return RestCallResult(
                        httpCode = 403,
                        responseText = "",
                        errorBody = "Groq key does not have access to $GROQ_WHISPER_MODEL or ${GroqAudioClient.GROQ_WHISPER_TURBO_MODEL}",
                        latencyMs = latency
                    )
                }
                return RestCallResult(
                    httpCode = resp.code,
                    responseText = "OK",
                    latencyMs = latency
                )
            }
        } finally {
            cancelHandle?.dispose()
        }
    }

    private suspend fun executeGroqTranslationsRest(
        apiKey: String,
        audioBytes: ByteArray,
        mimeType: String,
        contextHint: String
    ): RestCallResult = GroqAudioClient.executeWhisperMultipartRest(
        httpClient = httpClient,
        url = GROQ_TRANSLATIONS_URL,
        modelName = GROQ_WHISPER_MODEL,
        apiKey = apiKey,
        audioBytes = audioBytes,
        mimeType = mimeType,
        contextHint = contextHint
    )

    private suspend fun executeLivePingRest(apiKey: String, spec: ModelSpec): RestCallResult {
        val startMs = System.currentTimeMillis()
        val payload = JSONObject().apply {
            put(
                "contents",
                JSONArray().put(
                    JSONObject().apply {
                        put("role", "user")
                        put("parts", JSONArray().put(JSONObject().put("text", "Reply with OK.")))
                    }
                )
            )
            put(
                "generationConfig",
                JSONObject().apply {
                    put("maxOutputTokens", 64)
                    if (spec.thinkingLevel != null) {
                        put("thinkingConfig", JSONObject().put("thinkingLevel", spec.thinkingLevel))
                    }
                }
            )
        }

        if (AuraApiClient.offlineOnlyMode) {
            return RestCallResult(httpCode = 0, responseText = "", errorBody = "Offline-Only Mode is active")
        }
        val url = "$REST_BASE_URL/${spec.modelName}:generateContent"
        val req = Request.Builder()
            .url(url)
            .header("x-goog-api-key", apiKey)
            .header("Content-Type", "application/json")
            .post(payload.toString().toRequestBody("application/json; charset=utf-8".toMediaType()))
            .build()

        val call = httpClient.newCall(req)
        val cancelHandle = currentCoroutineContext()[Job]?.invokeOnCompletion { cause ->
            if (cause != null) call.cancel()
        }
        try {
            call.execute().use { resp ->
                val bodyStr = resp.body?.readUtf8Bounded(2L * 1024L * 1024L).orEmpty()
                val latency = (System.currentTimeMillis() - startMs).coerceAtLeast(1L)
                if (!resp.isSuccessful) {
                    return RestCallResult(
                        httpCode = resp.code,
                        responseText = "",
                        errorBody = redactSecrets(bodyStr),
                        latencyMs = latency,
                        retryAfterMs = parseRetryAfterHeaderMs(resp.header("Retry-After"))
                    )
                }
                val hasValidCandidates = runCatching {
                    val arr = JSONObject(bodyStr).optJSONArray("candidates")
                    arr != null && arr.length() > 0
                }.getOrDefault(false)
                if (!hasValidCandidates) {
                    return RestCallResult(
                        httpCode = 502,
                        responseText = "",
                        errorBody = "Unexpected non-Gemini response during live key check.",
                        latencyMs = latency
                    )
                }
                val replyText = extractTextFromCandidateJson(bodyStr)
                return RestCallResult(
                    httpCode = resp.code,
                    responseText = replyText.ifBlank { "OK" },
                    latencyMs = latency
                )
            }
        } finally {
            cancelHandle?.dispose()
        }
    }

    private suspend fun executeSubtitleRestStream(
        apiKey: String,
        spec: ModelSpec,
        audioBase64: String,
        mimeType: String,
        systemInstruction: String,
        promptText: String,
        onStreamText: ((String) -> Unit)?
    ): RestCallResult {
        val startMs = System.currentTimeMillis()
        val responseSchemaJson = JSONObject().apply {
            put("type", "OBJECT")
            put(
                "properties",
                JSONObject().apply {
                    put(
                        "detectedLanguage",
                        JSONObject().apply {
                            put("type", "STRING")
                            put("description", "Primary spoken language detected from the voice track.")
                        }
                    )
                    put(
                        "cues",
                        JSONObject().apply {
                            put("type", "ARRAY")
                            put(
                                "items",
                                JSONObject().apply {
                                    put("type", "OBJECT")
                                    put(
                                        "properties",
                                        JSONObject().apply {
                                            put("startMs", JSONObject().put("type", "INTEGER"))
                                            put("endMs", JSONObject().put("type", "INTEGER"))
                                            put("text", JSONObject().put("type", "STRING"))
                                        }
                                    )
                                    put("required", JSONArray().put("startMs").put("endMs").put("text"))
                                }
                            )
                        }
                    )
                }
            )
            put("required", JSONArray().put("detectedLanguage").put("cues"))
        }

        val payload = JSONObject().apply {
            put(
                "systemInstruction",
                JSONObject().put("parts", JSONArray().put(JSONObject().put("text", systemInstruction)))
            )
            put(
                "contents",
                JSONArray().put(
                    JSONObject().apply {
                        put("role", "user")
                        put(
                            "parts",
                            JSONArray()
                                .put(
                                    JSONObject().put(
                                        "inlineData",
                                        JSONObject()
                                            .put("mimeType", mimeType)
                                            .put("data", audioBase64)
                                    )
                                )
                                .put(JSONObject().put("text", promptText))
                        )
                    }
                )
            )
            put(
                "generationConfig",
                JSONObject().apply {
                    put("responseMimeType", "application/json")
                    put("responseSchema", responseSchemaJson)
                    put("temperature", 0.15)
                    put("maxOutputTokens", 8192)
                    if (spec.thinkingLevel != null) {
                        put("thinkingConfig", JSONObject().put("thinkingLevel", spec.thinkingLevel))
                    }
                }
            )
        }

        if (AuraApiClient.offlineOnlyMode) {
            return RestCallResult(httpCode = 0, responseText = "", errorBody = "Offline-Only Mode is active")
        }
        val url = "$REST_BASE_URL/${spec.modelName}:streamGenerateContent?alt=sse"
        val req = Request.Builder()
            .url(url)
            .header("x-goog-api-key", apiKey)
            .header("Content-Type", "application/json")
            .header("Accept", "text/event-stream")
            .post(payload.toString().toRequestBody("application/json; charset=utf-8".toMediaType()))
            .build()

        val call = httpClient.newCall(req)
        val cancelHandle = currentCoroutineContext()[Job]?.invokeOnCompletion { cause ->
            if (cause != null) call.cancel()
        }
        try {
            call.execute().use { resp ->
                if (!resp.isSuccessful) {
                    val errStr = resp.body?.readUtf8Bounded(2L * 1024L * 1024L).orEmpty()
                    return RestCallResult(
                        httpCode = resp.code,
                        responseText = "",
                        errorBody = redactSecrets(errStr),
                        latencyMs = (System.currentTimeMillis() - startMs).coerceAtLeast(1L),
                        retryAfterMs = parseRetryAfterHeaderMs(resp.header("Retry-After"))
                    )
                }
                val body = resp.body ?: return RestCallResult(resp.code, "", "Empty response stream")
                val accumulated = StringBuilder(2048)
                var lastFinishReason = ""
                var lastEmitAt = 0L
                BufferedReader(InputStreamReader(body.byteStream(), StandardCharsets.UTF_8)).use { reader ->
                    var line: String?
                    while (reader.readLine().also { line = it } != null) {
                        currentCoroutineContext().ensureActive()
                        val trimmed = line?.trim().orEmpty()
                        if (!trimmed.startsWith("data:")) continue
                        val jsonPart = trimmed.removePrefix("data:").trim()
                        if (jsonPart.isEmpty() || jsonPart == "[DONE]") continue
                        val candidateFinish = extractFinishReasonFromCandidateJson(jsonPart)
                        if (candidateFinish.isNotEmpty()) {
                            lastFinishReason = candidateFinish
                        }
                        val delta = extractTextFromCandidateJson(jsonPart)
                        if (delta.isNotEmpty()) {
                            accumulated.append(delta)
                            if (onStreamText != null) {
                                val now = System.currentTimeMillis()
                                if (now - lastEmitAt >= STREAM_EMIT_INTERVAL_MS || delta.indexOf('}') >= 0) {
                                    lastEmitAt = now
                                    onStreamText(accumulated.toString())
                                }
                            }
                        }
                    }
                }
                return RestCallResult(
                    httpCode = resp.code,
                    responseText = accumulated.toString(),
                    latencyMs = (System.currentTimeMillis() - startMs).coerceAtLeast(1L),
                    finishReason = lastFinishReason
                )
            }
        } finally {
            cancelHandle?.dispose()
        }
    }

    private fun extractFinishReasonFromCandidateJson(rawJson: String): String {
        val obj = runCatching { JSONObject(rawJson) }.getOrNull() ?: return ""
        val candidates = obj.optJSONArray("candidates") ?: return ""
        if (candidates.length() == 0) return ""
        val reason = candidates.optJSONObject(0)?.optString("finishReason", "").orEmpty().trim()
        return if (reason.equals("null", ignoreCase = true)) "" else reason
    }

    private fun extractTextFromCandidateJson(rawJson: String): String {
        val obj = runCatching { JSONObject(rawJson) }.getOrNull() ?: return ""
        val candidates = obj.optJSONArray("candidates") ?: return ""
        if (candidates.length() == 0) return ""
        val content = candidates.optJSONObject(0)?.optJSONObject("content") ?: return ""
        val parts = content.optJSONArray("parts") ?: return ""
        val sb = StringBuilder()
        for (i in 0 until parts.length()) {
            val part = parts.optJSONObject(i) ?: continue
            if (part.optBoolean("thought", false)) continue
            val text = part.optString("text", "")
            if (text.isNotEmpty()) sb.append(text)
        }
        return sb.toString()
    }

    internal fun resetForTesting(context: Context? = null) {
        synchronized(stateLock) {
            testHttpExecutorOverride = null
            testEditionOverride = null
            initialized.set(false)
            currentAccountKey = LocalAccountStore.GUEST_ACCOUNT_KEY
            roundRobinCursor.set(0)
            totalRoutedCounter.set(0L)
            runtimeHealth.clear()
            modelCooldowns.clear()
            cachedRecords = emptyList()
            cachedRoutingMode = ApiKeyRoutingMode.AUTO
            lastBackendLabel = ""
            testingAllInProgress = false
            inFlightTestAllDeferred?.complete(Unit)
            inFlightTestAllDeferred = null
            context?.applicationContext?.let { ctx ->
                ctx.getSharedPreferences(LEGACY_PREFS_NAME, Context.MODE_PRIVATE).edit().clear().commit()
                ctx.getSharedPreferences(prefsNameForAccount(LocalAccountStore.GUEST_ACCOUNT_KEY), Context.MODE_PRIVATE)
                    .edit().clear().commit()
            }
            publishSnapshotLocked()
        }
    }
}
