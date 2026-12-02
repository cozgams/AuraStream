package com.aurastream.app.data

import android.content.Context
import android.content.SharedPreferences
import android.util.Log
import com.google.firebase.Firebase
import com.google.firebase.FirebaseApp
import com.google.firebase.ai.GenerativeModel
import com.google.firebase.ai.ai
import com.google.firebase.ai.type.QuotaExceededException
import com.google.firebase.ai.type.RequestTimeoutException
import com.google.firebase.ai.type.Schema
import com.google.firebase.ai.type.ServerException
import com.google.firebase.ai.type.ThinkingLevel
import com.google.firebase.ai.type.generationConfig
import com.google.firebase.ai.type.thinkingConfig
import com.google.mlkit.common.model.DownloadConditions
import com.google.mlkit.nl.translate.TranslateLanguage
import com.google.mlkit.nl.translate.Translation
import com.google.mlkit.nl.translate.Translator
import com.google.mlkit.nl.translate.TranslatorOptions
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.tasks.await
import kotlinx.coroutines.withTimeout
import org.json.JSONObject
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong

enum class TranslationFieldKind(val prefix: String, val promptHint: String) {
    TITLE("t", "short drama title (concise Title Case English)"),
    TAG("g", "short genre or category tag (1-3 words Title Case)"),
    AUTHOR("a", "creator handle/studio name (concise English handle, no spaces)"),
    DESC("d", "short drama synopsis (natural concise English sentence)"),
    COMMENT("c", "viewer comment (natural casual English)")
}

data class TranslationBatchDelta(
    val fallbackToTranslated: Map<String, String>,
    val rawToTranslated: Map<String, String>
)

/**
 * Hybrid Neural Translation Engine combining:
 * 1. Persistent disk + memory cache (instant O(1) hits across restarts & offline)
 * 2. Firebase AI Logic Gemini batch translation (idiomatic English drama titles/synopses)
 * 3. Google ML Kit On-Device Zh->En neural translation (offline/fast neural fallback)
 *
 * Created by AAA.
 */
object HybridDramaTranslator {

    private const val TAG = "HybridDramaTranslator"
    private const val PREFS_NAME = "aurastream_translation_cache_v1"
    private const val KEY_CACHE_JSON = "entries_json_v1"
    private const val MAX_CACHE_ENTRIES = 2500
    private const val MAX_GEMINI_BATCH_SIZE = 24
    private const val BATCH_DEBOUNCE_MS = 220L
    private const val GEMINI_PRIMARY_TIMEOUT_MS = 25_000L
    private const val GEMINI_FALLBACK_TIMEOUT_MS = 35_000L
    private const val GEMINI_COOLDOWN_AFTER_FAIL_MS = 45_000L

    private val TRANSIENT_HTTP_STATUS_REGEX = Regex("\\b(?:429|503|504)\\b")
    private val NON_TRANSIENT_HTTP_STATUS_REGEX = Regex("\\b(?:400|401|403)\\b")
    private val TRANSIENT_SERVER_ERROR_PHRASES = listOf(
        "unavailable",
        "overloaded",
        "high demand",
        "resource exhausted",
        "resource_exhausted",
        "quota",
        "rate limit",
        "too many requests",
        "deadline exceeded"
    )

    private const val TIER_MLKIT = 1
    private const val TIER_GEMINI = 2

    private data class CachedTranslation(
        val text: String,
        val tier: Int,
        val updatedAt: Long
    )

    private data class PendingEntry(
        val cacheKey: String,
        val kind: TranslationFieldKind,
        val rawText: String,
        val fallbackTexts: MutableSet<String> = mutableSetOf()
    )

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val initialized = AtomicBoolean(false)
    private val cache = ConcurrentHashMap<String, CachedTranslation>()
    private val pendingQueue = ConcurrentHashMap<String, PendingEntry>()
    private val inFlightKeys = ConcurrentHashMap.newKeySet<String>()

    @Volatile
    private var appContext: Context? = null

    @Volatile
    private var prefs: SharedPreferences? = null

    @Volatile
    private var mlKitTranslator: Translator? = null

    @Volatile
    private var mlKitModelReady: Boolean = false

    @Volatile
    private var geminiCooldownUntilMs: Long = 0L

    private val batchSchedulerLock = Any()
    private var scheduledBatchJob: Job? = null
    private var scheduledPersistJob: Job? = null

    private val versionCounter = AtomicLong(0L)
    private val _translationVersion = MutableStateFlow(0L)
    val translationVersion: StateFlow<Long> = _translationVersion.asStateFlow()

    private val _translationUpdates = MutableSharedFlow<TranslationBatchDelta>(
        replay = 0,
        extraBufferCapacity = 32
    )
    val translationUpdates: SharedFlow<TranslationBatchDelta> = _translationUpdates.asSharedFlow()

    private val _lastAiError = MutableStateFlow<String?>(null)
    val lastAiError: StateFlow<String?> = _lastAiError.asStateFlow()

    // Test hook allowing deterministic JVM/Robolectric tests without network or Play Services
    @Volatile
    internal var testBatchTranslatorOverride: (suspend (List<Pair<String, String>>) -> Map<String, String>)? = null

    @Volatile
    internal var testMlKitTranslatorOverride: (suspend (String) -> String?)? = null

    private val batchResponseSchema by lazy {
        Schema.obj(
            properties = mapOf(
                "items" to Schema.array(
                    items = Schema.obj(
                        properties = mapOf(
                            "id" to Schema.string(description = "Exact input item id"),
                            "en" to Schema.string(description = "Natural English translation with zero emojis and zero Chinese characters")
                        )
                    ),
                    description = "Translated items matching each input id"
                )
            )
        )
    }

    private fun translationConfig(level: ThinkingLevel) = generationConfig {
        temperature = 0.2f
        responseMimeType = "application/json"
        responseSchema = batchResponseSchema
        maxOutputTokens = 4096
        thinkingConfig = thinkingConfig {
            thinkingLevel = level
        }
    }

    private val primaryGeminiModel by lazy {
        Firebase.ai.generativeModel(
            modelName = "gemini-4-hydrogen",
            generationConfig = translationConfig(ThinkingLevel.LOW)
        )
    }

    private val fallbackGeminiModel by lazy {
        Firebase.ai.generativeModel(
            modelName = "gemini-3.5-flash-lite",
            generationConfig = translationConfig(ThinkingLevel.MINIMAL)
        )
    }

    fun init(context: Context) {
        val appCtx = context.applicationContext
        appContext = appCtx
        if (!initialized.compareAndSet(false, true)) return
        prefs = runCatching {
            appCtx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        }.getOrNull()
        loadCacheFromDisk()
        initMlKitModelInBackground()
    }

    fun getCached(kind: TranslationFieldKind, rawText: String): String? {
        val key = buildCacheKey(kind, rawText)
        return cache[key]?.text?.takeIf { it.isNotBlank() }
    }

    fun enqueue(kind: TranslationFieldKind, rawText: String, fallbackText: String) {
        val cleanRaw = rawText.trim()
        if (cleanRaw.isEmpty() || !DramaTranslator.containsCjk(cleanRaw)) return
        // Skip only if we already have a Gemini-tier cached result
        val cacheKey = buildCacheKey(kind, cleanRaw)
        val existing = cache[cacheKey]
        if (existing != null && existing.tier >= TIER_GEMINI) return
        if (inFlightKeys.contains(cacheKey)) {
            pendingQueue[cacheKey]?.let { entry ->
                if (fallbackText.isNotBlank()) synchronized(entry.fallbackTexts) { entry.fallbackTexts.add(fallbackText) }
            }
            return
        }
        val entry = pendingQueue.computeIfAbsent(cacheKey) {
            PendingEntry(cacheKey = cacheKey, kind = kind, rawText = cleanRaw)
        }
        if (fallbackText.isNotBlank()) {
            synchronized(entry.fallbackTexts) { entry.fallbackTexts.add(fallbackText) }
        }
        scheduleBatchFlush()
    }

    fun putCached(
        kind: TranslationFieldKind,
        rawText: String,
        translated: String,
        tier: Int = TIER_GEMINI,
        fallbackAliases: Set<String> = emptySet()
    ) {
        val cleanRaw = rawText.trim()
        val sanitized = sanitizeOutput(kind, translated)
        if (cleanRaw.isEmpty() || sanitized.isEmpty()) return
        val key = buildCacheKey(kind, cleanRaw)
        val existing = cache[key]
        if (existing != null && existing.tier > tier) return
        cache[key] = CachedTranslation(sanitized, tier, System.currentTimeMillis())
        schedulePersistToDisk()
        val fallbackMap = linkedMapOf<String, String>()
        fallbackAliases.forEach { alias ->
            if (alias.isNotBlank() && alias != sanitized) {
                fallbackMap[alias] = sanitized
            }
        }
        val rawMap = mapOf(cleanRaw to sanitized)
        emitDelta(TranslationBatchDelta(fallbackMap, rawMap))
    }

    fun reverseLookupChineseTerms(englishQuery: String, limit: Int = 3): List<String> {
        val q = englishQuery.trim().lowercase()
        if (q.length < 2) return emptyList()
        val results = linkedSetOf<String>()
        for ((k, cached) in cache) {
            if (!k.startsWith("t:") && !k.startsWith("g:")) continue
            val enLower = cached.text.lowercase()
            if (enLower.contains(q) || q.contains(enLower)) {
                val raw = k.substringAfter(':')
                if (raw.isNotBlank() && DramaTranslator.containsCjk(raw)) {
                    results.add(raw)
                    if (results.size >= limit) break
                }
            }
        }
        return results.toList()
    }

    fun cachedEntryCount(): Int = cache.size

    fun isMlKitModelReady(): Boolean = mlKitModelReady

    internal fun resetForTesting() {
        cache.clear()
        pendingQueue.clear()
        inFlightKeys.clear()
        geminiCooldownUntilMs = 0L
        mlKitModelReady = false
        _lastAiError.value = null
        testBatchTranslatorOverride = null
        testMlKitTranslatorOverride = null
        prefs?.edit()?.clear()?.commit()
    }

    private fun buildCacheKey(kind: TranslationFieldKind, rawText: String): String {
        return "${kind.prefix}:${rawText.trim()}"
    }

    private fun initMlKitModelInBackground() {
        scope.launch {
            try {
                val options = TranslatorOptions.Builder()
                    .setSourceLanguage(TranslateLanguage.CHINESE)
                    .setTargetLanguage(TranslateLanguage.ENGLISH)
                    .build()
                val client = Translation.getClient(options)
                mlKitTranslator = client
                val conditions = DownloadConditions.Builder().build()
                client.downloadModelIfNeeded(conditions).await()
                mlKitModelReady = true
                Log.d(TAG, "ML Kit Chinese->English on-device model is ready.")
                if (pendingQueue.isNotEmpty()) {
                    scheduleBatchFlush()
                }
            } catch (ce: CancellationException) {
                throw ce
            } catch (t: Throwable) {
                // Expected in JVM/Robolectric unit tests or devices without Play Services
                Log.w(TAG, "ML Kit on-device model unavailable: ${t.message}")
            }
        }
    }

    private fun scheduleBatchFlush() {
        synchronized(batchSchedulerLock) {
            if (scheduledBatchJob?.isActive == true) return
            scheduledBatchJob = scope.launch {
                delay(BATCH_DEBOUNCE_MS)
                processPendingBatches()
            }
        }
    }

    private suspend fun processPendingBatches() {
        while (pendingQueue.isNotEmpty()) {
            val batch = ArrayList<PendingEntry>(MAX_GEMINI_BATCH_SIZE)
            val iter = pendingQueue.entries.iterator()
            while (iter.hasNext() && batch.size < MAX_GEMINI_BATCH_SIZE) {
                val (key, entry) = iter.next()
                if (inFlightKeys.add(key)) {
                    iter.remove()
                    batch.add(entry)
                }
            }
            if (batch.isEmpty()) break

            try {
                translateBatchHybrid(batch)
            } finally {
                batch.forEach { inFlightKeys.remove(it.cacheKey) }
            }
        }
    }

    private suspend fun translateBatchHybrid(batch: List<PendingEntry>) {
        val fallbackDelta = linkedMapOf<String, String>()
        val rawDelta = linkedMapOf<String, String>()
        val now = System.currentTimeMillis()

        // Step A: If ML Kit on-device model is already downloaded, emit instant offline neural translations
        // for items that have no cache entry yet so users see accurate English immediately.
        val uncached = batch.filter { !cache.containsKey(it.cacheKey) }
        if (uncached.isNotEmpty() && (mlKitModelReady || testMlKitTranslatorOverride != null)) {
            val mlFallbackDelta = linkedMapOf<String, String>()
            val mlRawDelta = linkedMapOf<String, String>()
            for (entry in uncached) {
                val mlResult = translateSingleWithMlKit(entry.rawText)
                val clean = if (!mlResult.isNullOrBlank()) sanitizeOutput(entry.kind, mlResult) else ""
                if (clean.isNotBlank()) {
                    cache[entry.cacheKey] = CachedTranslation(clean, TIER_MLKIT, System.currentTimeMillis())
                    mlRawDelta[entry.rawText] = clean
                    synchronized(entry.fallbackTexts) {
                        entry.fallbackTexts.forEach { fb ->
                            if (fb.isNotBlank() && fb != clean) mlFallbackDelta[fb] = clean
                        }
                        // Also map the ML Kit output itself so if Gemini polishes it next, UI updates smoothly
                        entry.fallbackTexts.add(clean)
                    }
                }
            }
            if (mlRawDelta.isNotEmpty()) {
                schedulePersistToDisk()
                emitDelta(TranslationBatchDelta(mlFallbackDelta, mlRawDelta))
            }
        }

        // Step B: Cloud AI Batch Translation via Firebase AI Logic (Gemini 3.5 Flash-Lite)
        val needsGemini = batch.filter { (cache[it.cacheKey]?.tier ?: 0) < TIER_GEMINI }
        if (needsGemini.isNotEmpty() && (testBatchTranslatorOverride != null || (now >= geminiCooldownUntilMs && isFirebaseInitialized()))) {
            val geminiResults = translateBatchWithGemini(needsGemini)
            if (geminiResults.isNotEmpty()) {
                _lastAiError.value = null
                for (entry in needsGemini) {
                    val aiText = geminiResults[entry.cacheKey] ?: continue
                    val clean = sanitizeOutput(entry.kind, aiText)
                    if (clean.isNotBlank()) {
                        cache[entry.cacheKey] = CachedTranslation(clean, TIER_GEMINI, System.currentTimeMillis())
                        rawDelta[entry.rawText] = clean
                        synchronized(entry.fallbackTexts) {
                            entry.fallbackTexts.forEach { fb ->
                                if (fb.isNotBlank() && fb != clean) fallbackDelta[fb] = clean
                            }
                        }
                    }
                }
            }
        }

        // Step C: If Gemini failed or was skipped/offline, ensure any still-uncached items try ML Kit on-device
        val stillMissing = batch.filter { !cache.containsKey(it.cacheKey) }
        if (stillMissing.isNotEmpty() && (mlKitTranslator != null || testMlKitTranslatorOverride != null)) {
            for (entry in stillMissing) {
                val mlResult = translateSingleWithMlKit(entry.rawText)
                val clean = if (!mlResult.isNullOrBlank()) sanitizeOutput(entry.kind, mlResult) else ""
                if (clean.isNotBlank()) {
                    cache[entry.cacheKey] = CachedTranslation(clean, TIER_MLKIT, System.currentTimeMillis())
                    rawDelta[entry.rawText] = clean
                    synchronized(entry.fallbackTexts) {
                        entry.fallbackTexts.forEach { fb ->
                            if (fb.isNotBlank() && fb != clean) fallbackDelta[fb] = clean
                        }
                    }
                }
            }
        }

        if (rawDelta.isNotEmpty()) {
            schedulePersistToDisk()
            emitDelta(TranslationBatchDelta(fallbackDelta, rawDelta))
        }
    }

    private suspend fun translateSingleWithMlKit(rawText: String): String? {
        testMlKitTranslatorOverride?.let { override ->
            return runCatching { override(rawText) }.getOrNull()
        }
        val client = mlKitTranslator ?: return null
        return try {
            if (!mlKitModelReady) {
                withTimeout(15_000L) {
                    client.downloadModelIfNeeded(DownloadConditions.Builder().build()).await()
                }
                mlKitModelReady = true
            }
            withTimeout(8_000L) {
                client.translate(rawText).await()
            }
        } catch (ce: CancellationException) {
            throw ce
        } catch (e: Exception) {
            Log.w(TAG, "ML Kit translate failed for text: ${e.message}")
            null
        }
    }

    private suspend fun translateBatchWithGemini(entries: List<PendingEntry>): Map<String, String> {
        testBatchTranslatorOverride?.let { override ->
            return try {
                override(entries.map { it.cacheKey to it.rawText })
            } catch (ce: CancellationException) {
                throw ce
            } catch (e: Exception) {
                _lastAiError.value = e.localizedMessage ?: "AI translation failed"
                emptyMap()
            }
        }

        val prompt = buildString {
            appendLine("Translate the following Chinese short-drama metadata items into natural, idiomatic English.")
            appendLine("Rules:")
            appendLine("- Return valid JSON matching the schema with the exact same 'id' for each item.")
            appendLine("- NEVER include any emojis, Chinese characters, or quotes around titles.")
            appendLine("- For titles (kind=t): concise, punchy English drama Title Case.")
            appendLine("- For genre tags (kind=g): 1-3 words Title Case.")
            appendLine("- For creator handles (kind=a): clean English creator name with no spaces.")
            appendLine("- For descriptions (kind=d) and comments (kind=c): fluent natural English.")
            appendLine("Items:")
            entries.forEach { entry ->
                val safeRaw = entry.rawText.replace("\n", " ").take(240)
                appendLine("""{"id":"${escapeJson(entry.cacheKey)}","kind":"${entry.kind.prefix}","text":"${escapeJson(safeRaw)}"}""")
            }
        }

        return try {
            val jsonText = runTranslationWithFallback { model ->
                val buffer = StringBuilder()
                model.generateContentStream(prompt).collect { chunk ->
                    chunk.text?.let { delta -> buffer.append(delta) }
                }
                buffer.toString()
            }
            if (jsonText.isBlank()) {
                _lastAiError.value = "Gemini returned an empty translation batch."
                return emptyMap()
            }
            parseGeminiBatchJson(jsonText)
        } catch (e: TimeoutCancellationException) {
            Log.e(TAG, "Gemini translation batch timed out", e)
            geminiCooldownUntilMs = System.currentTimeMillis() + GEMINI_COOLDOWN_AFTER_FAIL_MS
            _lastAiError.value = "AI translation timed out; using on-device translation."
            emptyMap()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.e(TAG, "Gemini translation batch failed", e)
            geminiCooldownUntilMs = System.currentTimeMillis() + GEMINI_COOLDOWN_AFTER_FAIL_MS
            _lastAiError.value = e.localizedMessage ?: "AI translation unavailable."
            emptyMap()
        }
    }

    private fun isTransientAiFailure(e: Exception): Boolean {
        if (e is RequestTimeoutException || e is QuotaExceededException) {
            return true
        }
        if (e is ServerException) {
            val message = e.message.orEmpty().lowercase()
            if ("app check" in message || NON_TRANSIENT_HTTP_STATUS_REGEX.containsMatchIn(message)) {
                return false
            }
            return TRANSIENT_HTTP_STATUS_REGEX.containsMatchIn(message) ||
                TRANSIENT_SERVER_ERROR_PHRASES.any { phrase -> phrase in message }
        }
        return false
    }

    private suspend fun <T> runTranslationWithFallback(block: suspend (GenerativeModel) -> T): T {
        try {
            return withTimeout(GEMINI_PRIMARY_TIMEOUT_MS) { block(primaryGeminiModel) }
        } catch (e: TimeoutCancellationException) {
            currentCoroutineContext().ensureActive()
            Log.w(TAG, "Primary translation model timed out; falling back", e)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            if (!isTransientAiFailure(e)) {
                throw e
            }
            Log.w(TAG, "Primary translation model hit transient error; falling back", e)
        }
        return withTimeout(GEMINI_FALLBACK_TIMEOUT_MS) { block(fallbackGeminiModel) }
    }

    internal fun parseGeminiBatchJson(jsonText: String): Map<String, String> {
        val result = linkedMapOf<String, String>()
        runCatching {
            val root = JSONObject(jsonText)
            val arr = root.optJSONArray("items") ?: return result
            for (i in 0 until arr.length()) {
                val obj = arr.optJSONObject(i) ?: continue
                val id = obj.optString("id", "").trim()
                val en = obj.optString("en", "").trim()
                if (id.isNotEmpty() && en.isNotEmpty()) {
                    result[id] = en
                }
            }
        }.onFailure { e ->
            Log.e(TAG, "Failed to parse Gemini translation JSON", e)
        }
        return result
    }

    internal fun sanitizeOutput(kind: TranslationFieldKind, rawOutput: String): String {
        var cleaned = DramaTranslator.stripEmojis(rawOutput)
            .replace(Regex("[\\u4E00-\\u9FFF]+"), " ")
            .replace(Regex("[《》【】\\[\\]]"), "")
            .replace(Regex("\\s+"), " ")
            .trim(' ', '"', '\'', ':', '.', ',', ';', '-', '#', '(', ')')
        if (cleaned.isEmpty()) return ""
        return when (kind) {
            TranslationFieldKind.AUTHOR -> cleaned.replace(Regex("[^A-Za-z0-9._-]"), "").take(28)
            TranslationFieldKind.TAG -> cleaned.take(36)
            TranslationFieldKind.TITLE -> cleaned.take(120)
            TranslationFieldKind.DESC -> cleaned.take(400)
            TranslationFieldKind.COMMENT -> cleaned.take(300)
        }
    }

    private fun isFirebaseInitialized(): Boolean {
        val ctx = appContext ?: return false
        return runCatching { FirebaseApp.getApps(ctx).isNotEmpty() }.getOrDefault(false)
    }

    private fun emitDelta(delta: TranslationBatchDelta) {
        if (delta.rawToTranslated.isEmpty() && delta.fallbackToTranslated.isEmpty()) return
        AuraApiClient.invalidateTranslatedMemoryCache()
        val nextVer = versionCounter.incrementAndGet()
        _translationVersion.value = nextVer
        _translationUpdates.tryEmit(delta)
    }

    private fun loadCacheFromDisk() {
        val p = prefs ?: return
        val rawJson = p.getString(KEY_CACHE_JSON, null) ?: return
        runCatching {
            val root = JSONObject(rawJson)
            val keys = root.keys()
            while (keys.hasNext()) {
                val k = keys.next()
                val obj = root.optJSONObject(k) ?: continue
                val text = obj.optString("v", "").trim()
                val tier = obj.optInt("t", TIER_MLKIT)
                val at = obj.optLong("a", 0L)
                if (text.isNotEmpty() && !DramaTranslator.containsCjk(text)) {
                    cache[k] = CachedTranslation(text, tier, at)
                }
            }
        }.onFailure { e ->
            Log.w(TAG, "Failed to load translation cache from disk: ${e.message}")
        }
    }

    private fun schedulePersistToDisk() {
        if (prefs == null) return
        synchronized(batchSchedulerLock) {
            if (scheduledPersistJob?.isActive == true) return
            scheduledPersistJob = scope.launch {
                delay(1_200L)
                persistCacheNow()
            }
        }
    }

    private fun persistCacheNow() {
        val p = prefs ?: return
        runCatching {
            // Trim oldest entries if above MAX_CACHE_ENTRIES
            val snapshot = cache.entries.toList()
            val trimmed = if (snapshot.size > MAX_CACHE_ENTRIES) {
                snapshot.sortedByDescending { it.value.updatedAt }.take(MAX_CACHE_ENTRIES)
            } else {
                snapshot
            }
            val root = JSONObject()
            for ((k, v) in trimmed) {
                val entryObj = JSONObject()
                entryObj.put("v", v.text)
                entryObj.put("t", v.tier)
                entryObj.put("a", v.updatedAt)
                root.put(k, entryObj)
            }
            p.edit().putString(KEY_CACHE_JSON, root.toString()).apply()
        }.onFailure { e ->
            Log.w(TAG, "Failed to persist translation cache: ${e.message}")
        }
    }

    private fun escapeJson(s: String): String {
        return s.replace("\\", "\\\\")
            .replace("\"", "\\\"")
            .replace("\r", " ")
            .replace("\n", " ")
    }
}
