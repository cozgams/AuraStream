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
import com.google.mlkit.common.model.RemoteModelManager
import com.google.mlkit.nl.translate.TranslateLanguage
import com.google.mlkit.nl.translate.TranslateRemoteModel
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
import kotlinx.coroutines.withTimeoutOrNull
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
 * 3. Built-in phrasebook & local fallback translation (offline/fast fallback)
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

    private val TRANSIENT_HTTP_STATUS_REGEX = Regex("\\b(?:404|429|503|504)\\b")
    private val NON_TRANSIENT_HTTP_STATUS_REGEX = Regex("\\b(?:400|401|403)\\b")
    private val TRANSIENT_SERVER_ERROR_PHRASES = listOf(
        "unavailable",
        "service unavailable",
        "overloaded",
        "high demand",
        "resource exhausted",
        "resource_exhausted",
        "quota",
        "rate limit",
        "too many requests",
        "deadline exceeded",
        "not found",
        "model"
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
    private val inFlightFallbacks = ConcurrentHashMap<String, MutableSet<String>>()

    @Volatile
    private var appContext: Context? = null

    @Volatile
    private var prefs: SharedPreferences? = null

    @Volatile
    private var mlKitModelReady: Boolean = false

    @Volatile
    private var downloadedMlKitLanguages: Set<String> = emptySet()

    private val mlKitTranslators = ConcurrentHashMap<String, Translator>()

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

    @Volatile
    internal var testSearchExpanderOverride: (suspend (String) -> List<String>)? = null

    private val searchExpansionCache = ConcurrentHashMap<String, List<String>>()

    private val searchExpansionSchema by lazy {
        Schema.obj(
            properties = mapOf(
                "keywords" to Schema.array(
                    items = Schema.string(description = "Concise 2-4 character Simplified Chinese short-drama search keyword"),
                    description = "Up to 3 native Chinese short-drama search keywords matching the user's English search query"
                )
            )
        )
    }

    private val fastSearchExpansionModel by lazy {
        Firebase.ai.generativeModel(
            modelName = AuraGeminiKeyManager.MODEL_FAST_LITE,
            generationConfig = generationConfig {
                temperature = 0.1f
                responseMimeType = "application/json"
                responseSchema = searchExpansionSchema
                maxOutputTokens = 1024
                thinkingConfig = thinkingConfig {
                    thinkingLevel = ThinkingLevel.MINIMAL
                }
            }
        )
    }

    private val primarySearchExpansionModel by lazy {
        Firebase.ai.generativeModel(
            modelName = AuraGeminiKeyManager.MODEL_PRIMARY,
            generationConfig = generationConfig {
                temperature = 0.1f
                responseMimeType = "application/json"
                responseSchema = searchExpansionSchema
                maxOutputTokens = 2048
                thinkingConfig = thinkingConfig {
                    thinkingLevel = ThinkingLevel.LOW
                }
            }
        )
    }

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
            modelName = AuraGeminiKeyManager.MODEL_PRIMARY,
            generationConfig = translationConfig(ThinkingLevel.LOW)
        )
    }

    private val fallbackGeminiModel by lazy {
        Firebase.ai.generativeModel(
            modelName = AuraGeminiKeyManager.MODEL_FAST_LITE,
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
        scope.launch {
            loadCacheFromDisk()
            refreshMlKitAvailability()
        }
    }

    fun getCached(kind: TranslationFieldKind, rawText: String): String? {
        val key = buildCacheKey(kind, rawText)
        return cache[key]?.text?.takeIf { it.isNotBlank() }
    }

    private fun canRunTranslationPipeline(): Boolean {
        val now = System.currentTimeMillis()
        if (testBatchTranslatorOverride != null || testMlKitTranslatorOverride != null) return true
        if (mlKitModelReady) return true
        if (AuraGeminiKeyManager.hasActiveOrUsableKey()) return true
        return AuraGeminiKeyManager.canCallFirebaseAiNow(appContext, now) &&
            now >= geminiCooldownUntilMs
    }

    fun enqueue(kind: TranslationFieldKind, rawText: String, fallbackText: String) {
        val cleanRaw = rawText.trim()
        if (cleanRaw.isEmpty() || !DramaTranslator.containsCjk(cleanRaw)) return
        // Skip only if we already have a Gemini-tier cached result
        val cacheKey = buildCacheKey(kind, cleanRaw)
        val existing = cache[cacheKey]
        if (existing != null && existing.tier >= TIER_GEMINI) return
        if (!canRunTranslationPipeline()) return
        if (inFlightKeys.contains(cacheKey)) {
            val activeFallbacks = pendingQueue[cacheKey]?.fallbackTexts ?: inFlightFallbacks[cacheKey]
            if (activeFallbacks != null && fallbackText.isNotBlank()) {
                synchronized(activeFallbacks) { activeFallbacks.add(fallbackText) }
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

    /**
     * Expands an open-ended English drama search query (e.g., "flash marriage billionaire",
     * "revenge heiress", "time travel doctor") into up to 3 native Simplified Chinese short-drama
     * search keywords using free-tier Firebase AI Logic (`gemini-3.5-flash-lite` with
     * `ThinkingLevel.MINIMAL` + `gemini-4-hydrogen` with `ThinkingLevel.LOW` failover).
     */
    suspend fun expandEnglishSearchToChineseKeywords(
        englishQuery: String,
        limit: Int = 3
    ): List<String> {
        val cleaned = englishQuery.trim()
        if (cleaned.length < 2 || DramaTranslator.containsCjk(cleaned)) return emptyList()
        val normKey = cleaned.lowercase()
        searchExpansionCache[normKey]?.let { return it.take(limit) }

        val localKeywords = expandEnglishSearchLocally(normKey, limit)

        testSearchExpanderOverride?.let { override ->
            return try {
                val res = override(cleaned).filter { it.isNotBlank() }.distinct().take(limit)
                if (res.isNotEmpty()) searchExpansionCache[normKey] = res
                res
            } catch (ce: CancellationException) {
                throw ce
            } catch (_: Exception) {
                emptyList()
            }
        }

        val now = System.currentTimeMillis()
        val hasUserKeyPool = AuraGeminiKeyManager.hasActiveOrUsableKey()
        val canUseFirebaseAi = AuraGeminiKeyManager.canCallFirebaseAiNow(appContext, now)
        if (!hasUserKeyPool && (!canUseFirebaseAi || now < geminiCooldownUntilMs)) {
            if (localKeywords.isNotEmpty()) searchExpansionCache[normKey] = localKeywords
            return localKeywords
        }

        val prompt = buildString {
            appendLine("Convert this English short-drama search query into 1 to 3 concise Simplified Chinese short-drama keywords used in Chinese vertical drama catalogs (e.g., 总裁, 闪婚, 复仇, 重生, 穿越, 萌宝, 战神, 豪门, 神医).")
            appendLine("Return JSON object: {\"keywords\": [\"...\"]}")
            appendLine("Query: \"${escapeJson(cleaned.take(80))}\"")
        }

        return try {
            val jsonText = if (hasUserKeyPool) {
                try {
                    AuraGeminiKeyManager.generateTextOrJsonWithPool(
                        prompt = prompt,
                        responseMimeType = "application/json",
                        maxOutputTokens = 1024,
                        timeoutSec = 10L,
                        preferFastLite = true
                    )
                } catch (ce: CancellationException) {
                    throw ce
                } catch (poolErr: Exception) {
                    if (!canUseFirebaseAi) throw poolErr
                    runFirebaseSearchExpansion(prompt)
                }
            } else {
                runFirebaseSearchExpansion(prompt)
            }
            val parsed = (parseSearchExpansionJson(jsonText) + localKeywords).distinct().take(limit)
            if (parsed.isNotEmpty()) {
                searchExpansionCache[normKey] = parsed
            }
            parsed
        } catch (ce: CancellationException) {
            throw ce
        } catch (e: Exception) {
            if (!hasUserKeyPool && isAppCheckOrAuthFailure(e)) {
                AuraGeminiKeyManager.markFirebaseAppCheckFailed()
            }
            Log.w(TAG, "AI search query expansion skipped: ${e.message}")
            if (localKeywords.isNotEmpty()) searchExpansionCache[normKey] = localKeywords
            localKeywords
        }
    }

    private val LOCAL_DRAMA_SEARCH_TROPE_MAP: List<Pair<List<String>, List<String>>> = listOf(
        listOf("ceo", "billionaire", "tycoon", "president", "boss", "chairman") to listOf("总裁", "霸总", "首富"),
        listOf("flash marriage", "contract marriage", "married", "wedding", "bride", "wife", "husband") to listOf("闪婚", "先婚后爱", "新娘"),
        listOf("divorce", "ex-wife", "ex-husband", "regret") to listOf("离婚", "追妻", "前妻"),
        listOf("revenge", "payback", "betray", "betrayal", "slap") to listOf("复仇", "打脸", "逆袭"),
        listOf("reborn", "rebirth", "second chance", "time travel", "transmigration") to listOf("重生", "穿越", "穿书"),
        listOf("heiress", "daughter", "rich family", "wealthy", "secret identity", "hidden") to listOf("千金", "豪门", "马甲"),
        listOf("baby", "twins", "triplets", "kids", "child", "mommy", "daddy") to listOf("萌宝", "带球跑", "天才宝宝"),
        listOf("doctor", "miracle doctor", "healer", "medical", "hospital") to listOf("神医", "医圣", "毒医"),
        listOf("war god", "general", "commander", "dragon king", "martial", "cultivation") to listOf("战神", "龙王", "修仙"),
        listOf("emperor", "princess", "prince", "palace", "royal", "ancient", "historical") to listOf("古装", "王爷", "皇上"),
        listOf("love", "romance", "crush", "sweet", "spoiled") to listOf("甜宠", "虐恋", "暗恋")
    )

    internal fun expandEnglishSearchLocally(normalizedQuery: String, limit: Int = 3): List<String> {
        val q = normalizedQuery.trim().lowercase()
        if (q.length < 2) return emptyList()
        val matched = linkedSetOf<String>()
        matched.addAll(reverseLookupChineseTerms(q, limit))
        for ((englishTriggers, chineseKeywords) in LOCAL_DRAMA_SEARCH_TROPE_MAP) {
            if (englishTriggers.any { trigger -> q.contains(trigger) || trigger.contains(q) && q.length >= 4 }) {
                for (kw in chineseKeywords) {
                    matched.add(kw)
                    if (matched.size >= limit) return matched.take(limit)
                }
            }
        }
        return matched.take(limit)
    }

    private suspend fun runFirebaseSearchExpansion(prompt: String): String {
        return try {
            withTimeout(6_500L) {
                val sb = StringBuilder()
                fastSearchExpansionModel.generateContentStream(prompt).collect { chunk ->
                    chunk.text?.let { sb.append(it) }
                }
                sb.toString()
            }
        } catch (e: TimeoutCancellationException) {
            currentCoroutineContext().ensureActive()
            withTimeout(8_500L) {
                val sb = StringBuilder()
                primarySearchExpansionModel.generateContentStream(prompt).collect { chunk ->
                    chunk.text?.let { sb.append(it) }
                }
                sb.toString()
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            if (!isTransientAiFailure(e)) throw e
            withTimeout(8_500L) {
                val sb = StringBuilder()
                primarySearchExpansionModel.generateContentStream(prompt).collect { chunk ->
                    chunk.text?.let { sb.append(it) }
                }
                sb.toString()
            }
        }
    }

    internal fun parseSearchExpansionJson(jsonText: String): List<String> {
        val out = linkedSetOf<String>()
        runCatching {
            val cleaned = jsonText.trim().removePrefix("```json").removePrefix("```").removeSuffix("```").trim()
            val element = kotlinx.serialization.json.Json.parseToJsonElement(cleaned)
            val obj = element as? kotlinx.serialization.json.JsonObject ?: return emptyList()
            val arr = obj["keywords"] as? kotlinx.serialization.json.JsonArray ?: return emptyList()
            for (item in arr) {
                val prim = item as? kotlinx.serialization.json.JsonPrimitive ?: continue
                val kw = DramaTranslator.stripEmojis(prim.content).trim()
                if (kw.isNotEmpty() && DramaTranslator.containsCjk(kw) && kw.length <= 12) {
                    out.add(kw)
                }
            }
        }
        return out.toList()
    }

    fun cachedEntryCount(): Int = cache.size

    fun isMlKitModelReady(): Boolean = mlKitModelReady

    fun getDownloadedMlKitLanguages(): Set<String> = downloadedMlKitLanguages

    suspend fun refreshMlKitAvailability(): Boolean {
        val downloaded = withTimeoutOrNull(4_000L) {
            runCatching {
                RemoteModelManager.getInstance()
                    .getDownloadedModels(TranslateRemoteModel::class.java)
                    .await()
                    .map { it.language }
                    .toSet()
            }.getOrNull()
        }.orEmpty()
        if (downloaded.isNotEmpty()) {
            downloadedMlKitLanguages = downloaded
            mlKitModelReady = TranslateLanguage.CHINESE in downloaded ||
                TranslateLanguage.JAPANESE in downloaded ||
                TranslateLanguage.KOREAN in downloaded
        }
        return mlKitModelReady
    }

    data class OfflineNmtDownloadSummary(
        val success: Boolean,
        val downloadedLanguages: Set<String>,
        val summaryLabel: String
    )

    /**
     * Downloads genuine on-device Neural Machine Translation (ML Kit NMT) weights for
     * Chinese, Japanese, Korean -> English so subtitle and speech-dubbed lines translate
     * completely offline without any API key.
     */
    suspend fun downloadOfflineTranslationModels(
        onProgress: (Int, String) -> Unit = { _, _ -> }
    ): OfflineNmtDownloadSummary {
        val downloaded = linkedSetOf<String>()
        val conditions = DownloadConditions.Builder().build()
        val steps = listOf(
            TranslateLanguage.ENGLISH to 90_000L,
            TranslateLanguage.CHINESE to 120_000L,
            TranslateLanguage.JAPANESE to 45_000L,
            TranslateLanguage.KOREAN to 45_000L
        )
        for ((index, spec) in steps.withIndex()) {
            val (lang, timeoutMs) = spec
            val langLabel = when (lang) {
                TranslateLanguage.CHINESE -> "Chinese"
                TranslateLanguage.JAPANESE -> "Japanese"
                TranslateLanguage.KOREAN -> "Korean"
                else -> "English"
            }
            val pct = 20 + index * 18
            onProgress(pct, "Downloading offline $langLabel neural translation model...")
            val ok = withTimeoutOrNull(timeoutMs) {
                runCatching {
                    val model = TranslateRemoteModel.Builder(lang).build()
                    val manager = RemoteModelManager.getInstance()
                    val already = manager.isModelDownloaded(model).await()
                    if (!already) {
                        manager.download(model, conditions).await()
                    }
                    true
                }.getOrDefault(false)
            } ?: false
            if (ok) {
                downloaded.add(lang)
            }
        }
        if (TranslateLanguage.ENGLISH in downloaded) {
            for (srcLang in listOf(TranslateLanguage.CHINESE, TranslateLanguage.JAPANESE, TranslateLanguage.KOREAN)) {
                if (srcLang in downloaded) {
                    runCatching {
                        val client = getOrCreateMlKitTranslator(srcLang)
                        withTimeoutOrNull(10_000L) {
                            client.downloadModelIfNeeded(conditions).await()
                        }
                    }
                }
            }
        }
        refreshMlKitAvailability()
        val combined = (downloadedMlKitLanguages + downloaded).filter { it.isNotBlank() }.toSet()
        downloadedMlKitLanguages = combined
        val nmtReady = TranslateLanguage.CHINESE in combined ||
            TranslateLanguage.JAPANESE in combined ||
            TranslateLanguage.KOREAN in combined
        if (nmtReady) {
            mlKitModelReady = true
        }
        val activeNames = buildList {
            if (TranslateLanguage.CHINESE in combined) add("Zh")
            if (TranslateLanguage.JAPANESE in combined) add("Ja")
            if (TranslateLanguage.KOREAN in combined) add("Ko")
        }
        val label = if (activeNames.isNotEmpty()) {
            "Neural NMT (${activeNames.joinToString("/")} -> En)"
        } else {
            "On-Device Lexicon + Acoustic VAD"
        }
        return OfflineNmtDownloadSummary(
            success = nmtReady,
            downloadedLanguages = combined,
            summaryLabel = label
        )
    }

    internal fun detectCjkSourceLanguage(text: String): String {
        for (ch in text) {
            if (ch in '\uAC00'..'\uD7AF' || ch in '\u1100'..'\u11FF') {
                return TranslateLanguage.KOREAN
            }
            if (ch in '\u3040'..'\u30FF') {
                return TranslateLanguage.JAPANESE
            }
        }
        return TranslateLanguage.CHINESE
    }

    private fun getOrCreateMlKitTranslator(sourceLang: String): Translator {
        return mlKitTranslators.computeIfAbsent(sourceLang) {
            val options = TranslatorOptions.Builder()
                .setSourceLanguage(sourceLang)
                .setTargetLanguage(TranslateLanguage.ENGLISH)
                .build()
            Translation.getClient(options)
        }
    }

    /**
     * Translates a single CJK line via the on-device ML Kit Neural Translation model when downloaded
     * (or test override in unit tests), preserving terminal punctuation cleanly and caching at ML Kit tier.
     */
    suspend fun translateLineOfflineMlKit(
        rawText: String,
        kind: TranslationFieldKind = TranslationFieldKind.COMMENT
    ): String? {
        val cleanRaw = rawText.trim()
        if (cleanRaw.isEmpty()) return null
        if (!DramaTranslator.containsCjk(cleanRaw)) return cleanRaw
        getCached(kind, cleanRaw)?.let { cached ->
            if (!DramaTranslator.containsCjk(cached)) return cached
        }
        val mlOut = translateSingleWithMlKit(cleanRaw) ?: return null
        val polished = polishMlKitPunctuation(cleanRaw, sanitizeOutput(kind, mlOut))
        if (polished.isBlank() || DramaTranslator.containsCjk(polished)) return null
        putCached(kind = kind, rawText = cleanRaw, translated = polished, tier = TIER_MLKIT)
        return polished
    }

    private fun polishMlKitPunctuation(rawSource: String, translated: String): String {
        if (translated.isBlank()) return ""
        val trimmed = translated.trim()
        if (trimmed.endsWith("?") || trimmed.endsWith("!") || trimmed.endsWith(".")) {
            return trimmed
        }
        return when {
            rawSource.endsWith("？") || rawSource.endsWith("?") -> "$trimmed?"
            rawSource.endsWith("！") || rawSource.endsWith("!") -> "$trimmed!"
            else -> trimmed
        }
    }

    fun clearCooldown() {
        geminiCooldownUntilMs = 0L
        _lastAiError.value = null
    }

    internal fun resetForTesting() {
        synchronized(batchSchedulerLock) {
            scheduledBatchJob?.cancel()
            scheduledBatchJob = null
            scheduledPersistJob?.cancel()
            scheduledPersistJob = null
        }
        cache.clear()
        searchExpansionCache.clear()
        pendingQueue.clear()
        inFlightKeys.clear()
        inFlightFallbacks.clear()
        geminiCooldownUntilMs = 0L
        mlKitModelReady = false
        downloadedMlKitLanguages = emptySet()
        _lastAiError.value = null
        testBatchTranslatorOverride = null
        testMlKitTranslatorOverride = null
        testSearchExpanderOverride = null
        prefs?.edit()?.clear()?.commit()
    }

    private fun buildCacheKey(kind: TranslationFieldKind, rawText: String): String {
        return "${kind.prefix}:${rawText.trim()}"
    }

    private fun scheduleBatchFlush() {
        synchronized(batchSchedulerLock) {
            if (scheduledBatchJob?.isActive == true) return
            scheduledBatchJob = scope.launch {
                try {
                    delay(BATCH_DEBOUNCE_MS)
                    processPendingBatches()
                } finally {
                    synchronized(batchSchedulerLock) {
                        scheduledBatchJob = null
                        if (pendingQueue.isNotEmpty()) {
                            scheduleBatchFlush()
                        }
                    }
                }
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
                    inFlightFallbacks[entry.cacheKey] = entry.fallbackTexts
                    batch.add(entry)
                }
            }
            if (batch.isEmpty()) break

            try {
                translateBatchHybrid(batch)
            } finally {
                batch.forEach {
                    inFlightKeys.remove(it.cacheKey)
                    inFlightFallbacks.remove(it.cacheKey)
                }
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
                    val fbSnapshot = synchronized(entry.fallbackTexts) {
                        val list = entry.fallbackTexts.toList()
                        // Also map the local fallback output itself so if Gemini polishes it next, UI updates smoothly
                        entry.fallbackTexts.add(clean)
                        list
                    }
                    fbSnapshot.forEach { fb ->
                        if (fb.isNotBlank() && fb != clean) mlFallbackDelta[fb] = clean
                    }
                }
            }
            if (mlRawDelta.isNotEmpty()) {
                schedulePersistToDisk()
                emitDelta(TranslationBatchDelta(mlFallbackDelta, mlRawDelta))
            }
        }

        // Step B: Cloud AI Batch Translation via User Multi-Key Pool (Google AI Studio) or Firebase AI Logic (Personal Edition)
        val needsGemini = batch.filter { (cache[it.cacheKey]?.tier ?: 0) < TIER_GEMINI }
        val hasUserKeyPool = AuraGeminiKeyManager.hasActiveOrUsableKey() && now >= geminiCooldownUntilMs
        val canUseFirebaseAi = AuraGeminiKeyManager.canCallFirebaseAiNow(appContext, now) && now >= geminiCooldownUntilMs
        if (needsGemini.isNotEmpty() && (testBatchTranslatorOverride != null || hasUserKeyPool || canUseFirebaseAi)) {
            val geminiResults = translateBatchWithGemini(needsGemini)
            if (geminiResults.isNotEmpty()) {
                _lastAiError.value = null
                for (entry in needsGemini) {
                    val aiText = geminiResults[entry.cacheKey] ?: continue
                    val clean = sanitizeOutput(entry.kind, aiText)
                    if (clean.isNotBlank()) {
                        cache[entry.cacheKey] = CachedTranslation(clean, TIER_GEMINI, System.currentTimeMillis())
                        rawDelta[entry.rawText] = clean
                        val fbSnapshot = synchronized(entry.fallbackTexts) { entry.fallbackTexts.toList() }
                        fbSnapshot.forEach { fb ->
                            if (fb.isNotBlank() && fb != clean) fallbackDelta[fb] = clean
                        }
                    }
                }
            }
        }

        // Step C: If Gemini failed or was skipped/offline, fill missing items via on-device ML Kit NMT if available
        val stillMissing = batch.filter { !cache.containsKey(it.cacheKey) }
        if (stillMissing.isNotEmpty() && (mlKitModelReady || testMlKitTranslatorOverride != null)) {
            for (entry in stillMissing) {
                val mlResult = translateSingleWithMlKit(entry.rawText)
                val clean = if (!mlResult.isNullOrBlank()) sanitizeOutput(entry.kind, mlResult) else ""
                if (clean.isNotBlank()) {
                    cache[entry.cacheKey] = CachedTranslation(clean, TIER_MLKIT, System.currentTimeMillis())
                    rawDelta[entry.rawText] = clean
                    val fbSnapshot = synchronized(entry.fallbackTexts) { entry.fallbackTexts.toList() }
                    fbSnapshot.forEach { fb ->
                        if (fb.isNotBlank() && fb != clean) fallbackDelta[fb] = clean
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
        if (appContext == null) return null
        if (!mlKitModelReady) {
            refreshMlKitAvailability()
        }
        if (!mlKitModelReady) return null
        val srcLang = detectCjkSourceLanguage(rawText)
        if (srcLang !in downloadedMlKitLanguages) {
            refreshMlKitAvailability()
            if (srcLang !in downloadedMlKitLanguages) return null
        }
        return withTimeoutOrNull(4_500L) {
            runCatching {
                val client = getOrCreateMlKitTranslator(srcLang)
                client.translate(rawText).await()
            }.getOrNull()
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
            appendLine("Translate the following East Asian (Chinese, Japanese, Korean) short-drama and anime metadata items into natural, idiomatic English.")
            appendLine("Rules:")
            appendLine("- Return valid JSON object {\"items\":[{\"id\":\"...\",\"en\":\"...\"}]} with the exact same 'id' for each item.")
            appendLine("- NEVER include any emojis, CJK characters, or quotes around titles.")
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

        val hasUserKeyPool = AuraGeminiKeyManager.hasActiveOrUsableKey()
        val canUseFirebaseAi = AuraGeminiKeyManager.canCallFirebaseAiNow(appContext)

        return try {
            val jsonText = if (hasUserKeyPool) {
                try {
                    AuraGeminiKeyManager.generateTextOrJsonWithPool(
                        prompt = prompt,
                        responseMimeType = "application/json",
                        maxOutputTokens = 4096,
                        timeoutSec = 25L
                    )
                } catch (ce: CancellationException) {
                    throw ce
                } catch (poolErr: Exception) {
                    if (!canUseFirebaseAi) throw poolErr
                    runTranslationWithFallback { model ->
                        val buffer = StringBuilder()
                        model.generateContentStream(prompt).collect { chunk ->
                            chunk.text?.let { delta -> buffer.append(delta) }
                        }
                        buffer.toString()
                    }
                }
            } else if (canUseFirebaseAi) {
                runTranslationWithFallback { model ->
                    val buffer = StringBuilder()
                    model.generateContentStream(prompt).collect { chunk ->
                        chunk.text?.let { delta -> buffer.append(delta) }
                    }
                    buffer.toString()
                }
            } else {
                return emptyMap()
            }

            if (jsonText.isBlank()) {
                _lastAiError.value = "Gemini returned an empty translation batch."
                return emptyMap()
            }
            parseGeminiBatchJson(jsonText)
        } catch (e: TimeoutCancellationException) {
            Log.e(TAG, "Gemini translation batch timed out", e)
            geminiCooldownUntilMs = System.currentTimeMillis() + GEMINI_COOLDOWN_AFTER_FAIL_MS
            _lastAiError.value = "AI translation timed out; using built-in translation."
            emptyMap()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.e(TAG, "Gemini translation batch failed", e)
            if (isAppCheckOrAuthFailure(e)) {
                AuraGeminiKeyManager.markFirebaseAppCheckFailed()
            }
            geminiCooldownUntilMs = System.currentTimeMillis() + GEMINI_COOLDOWN_AFTER_FAIL_MS
            _lastAiError.value = AuraGeminiKeyManager.sanitizeSensitiveKeyInfo(e.localizedMessage)
                .ifBlank { "AI translation unavailable." }
            emptyMap()
        }
    }

    private fun isAppCheckOrAuthFailure(t: Throwable): Boolean {
        val msg = t.message.orEmpty().lowercase()
        return "app check" in msg ||
            "appcheck" in msg ||
            "attestation" in msg ||
            "permission denied" in msg ||
            "api key not valid" in msg ||
            "api_key_invalid" in msg ||
            "invalid api key" in msg ||
            "bad api key" in msg ||
            "please pass a valid api key" in msg ||
            "api key expired" in msg ||
            "an internal error has occurred" in msg ||
            "configuration_not_found" in msg ||
            NON_TRANSIENT_HTTP_STATUS_REGEX.containsMatchIn(msg)
    }

    private fun isTransientAiFailure(e: Exception): Boolean {
        if (e is RequestTimeoutException || e is QuotaExceededException || e is java.io.IOException) {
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
            val cleaned = extractJsonBlock(jsonText)
            if (cleaned.isBlank()) return result
            val element = kotlinx.serialization.json.Json.parseToJsonElement(cleaned)
            val arr = when (element) {
                is kotlinx.serialization.json.JsonArray -> element
                is kotlinx.serialization.json.JsonObject ->
                    element["items"] as? kotlinx.serialization.json.JsonArray ?: return result
                else -> return result
            }
            for (item in arr) {
                val obj = item as? kotlinx.serialization.json.JsonObject ?: continue
                val id = (obj["id"] as? kotlinx.serialization.json.JsonPrimitive)?.content?.trim().orEmpty()
                val en = (obj["en"] as? kotlinx.serialization.json.JsonPrimitive)?.content?.trim().orEmpty()
                if (id.isNotEmpty() && en.isNotEmpty()) {
                    result[id] = en
                }
            }
        }.onFailure { e ->
            Log.e(TAG, "Failed to parse Gemini translation JSON", e)
        }
        return result
    }

    private fun extractJsonBlock(raw: String): String {
        var text = raw.trim()
        if (text.startsWith("```")) {
            val firstNl = text.indexOf('\n')
            text = if (firstNl >= 0) text.substring(firstNl + 1) else text.removePrefix("```")
            val lastFence = text.lastIndexOf("```")
            if (lastFence >= 0) text = text.substring(0, lastFence)
            text = text.trim()
        }
        if (text.startsWith("{") || text.startsWith("[")) return text
        val firstObj = text.indexOf('{')
        val firstArr = text.indexOf('[')
        val start = when {
            firstObj >= 0 && firstArr >= 0 -> minOf(firstObj, firstArr)
            firstObj >= 0 -> firstObj
            firstArr >= 0 -> firstArr
            else -> return text
        }
        val endChar = if (text[start] == '{') '}' else ']'
        val end = text.lastIndexOf(endChar)
        return if (end > start) text.substring(start, end + 1).trim() else text
    }

    private val TITLE_LOWERCASE_STOPWORDS = setOf(
        "a", "an", "the", "and", "but", "or", "nor", "for", "of", "in", "on", "to", "at", "by", "with", "from"
    )

    private fun toDramaTitleCase(input: String): String {
        val words = input.split(' ').filter { it.isNotBlank() }
        if (words.isEmpty()) return ""
        return words.mapIndexed { idx, word ->
            val lower = word.lowercase()
            if (word.length >= 2 && word.all { it.isUpperCase() } && word in setOf("CEO", "VIP", "DNA", "AI", "TV", "MD")) {
                word
            } else if (idx > 0 && idx < words.lastIndex && lower in TITLE_LOWERCASE_STOPWORDS) {
                lower
            } else {
                lower.replaceFirstChar { if (it.isLowerCase()) it.titlecase() else it.toString() }
            }
        }.joinToString(" ")
    }

    internal fun sanitizeOutput(kind: TranslationFieldKind, rawOutput: String): String {
        var cleaned = DramaTranslator.stripEmojis(rawOutput)
            .replace(
                Regex("[\\u0E00-\\u0E7F\\u1100-\\u11FF\\u3000-\\u30FF\\u3130-\\u318F\\u3400-\\u4DBF\\u4E00-\\u9FFF\\uAC00-\\uD7AF\\uF900-\\uFAFF\\uFF00-\\uFFEF]+"),
                " "
            )
            .replace(Regex("[《》【】\\[\\]]"), "")
            .replace(Regex("\\s+"), " ")
            .trim(' ', '"', '\'', ':', '.', ',', ';', '-', '#', '(', ')')
        if (cleaned.isEmpty()) return ""
        return when (kind) {
            TranslationFieldKind.AUTHOR -> cleaned.replace(Regex("[^A-Za-z0-9._-]"), "").take(28)
            TranslationFieldKind.TAG -> toDramaTitleCase(cleaned).take(36)
            TranslationFieldKind.TITLE -> toDramaTitleCase(cleaned).take(120)
            TranslationFieldKind.DESC -> cleaned.replaceFirstChar { if (it.isLowerCase()) it.titlecase() else it.toString() }.take(400)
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

    @Volatile
    internal var testStoryRecapOverride: (suspend (Int, String, Int) -> String)? = null

    private val storyRecapCache = ConcurrentHashMap<String, String>()

    internal fun clearStoryRecapCacheForTesting() {
        storyRecapCache.clear()
    }

    /**
     * Generates a concise, spoiler-safe "Story So Far" AI plot recap for a drama series up to
     * [currentEp], combining series synopsis, genre tags, watched episode milestones, and local
     * dialogue cues, with an automatic deterministic on-device summary fallback when offline.
     */
    suspend fun generateStorySoFarRecap(
        videoId: Int,
        title: String,
        description: String,
        tags: List<String>,
        currentEp: Int,
        totalEpisodes: Int,
        watchedEpisodes: List<Int>,
        dialogueSample: String = ""
    ): String {
        val safeEp = currentEp.coerceAtLeast(1)
        val safeTotal = maxOf(totalEpisodes, safeEp, 1)
        val cacheKey = "$videoId:$safeEp:${watchedEpisodes.sorted().takeLast(6).joinToString(",")}"
        storyRecapCache[cacheKey]?.takeIf { it.isNotBlank() }?.let { return it }

        testStoryRecapOverride?.let { hook ->
            val custom = sanitizeOutput(TranslationFieldKind.DESC, hook(videoId, title, safeEp))
            if (custom.isNotBlank()) {
                storyRecapCache[cacheKey] = custom
                return custom
            }
        }

        val cleanTitle = DramaTranslator.translateTitle(title).ifBlank { "This Drama Series" }
        val cleanDesc = DramaTranslator.formatDramaDesc(description)
        val cleanTags = tags
            .map { DramaTranslator.translateTag(it).trim() }
            .filter { it.isNotBlank() }
            .distinct()
            .take(4)
        val cleanSample = sanitizeOutput(TranslationFieldKind.DESC, dialogueSample).take(260)

        val now = System.currentTimeMillis()
        val canTryCloud = AuraGeminiKeyManager.hasActiveOrUsableKey() ||
            (AuraGeminiKeyManager.canCallFirebaseAiNow(appContext, now) && now >= geminiCooldownUntilMs)

        if (canTryCloud) {
            val prompt = buildString {
                append("Write a concise, engaging 2-sentence 'Story So Far' recap in natural English for the short drama \"$cleanTitle\" ")
                append("as the viewer enters Episode $safeEp of $safeTotal. ")
                if (cleanTags.isNotEmpty()) {
                    append("Genres: ${cleanTags.joinToString(", ")}. ")
                }
                if (cleanDesc.isNotBlank()) {
                    append("Series premise: $cleanDesc. ")
                }
                if (watchedEpisodes.isNotEmpty()) {
                    append("Viewer has watched ${watchedEpisodes.size} episode(s) up to Episode ${watchedEpisodes.maxOrNull() ?: safeEp}. ")
                }
                if (cleanSample.isNotBlank()) {
                    append("Recent dialogue context: \"$cleanSample\". ")
                }
                append("Return ONLY JSON matching {\"items\":[{\"id\":\"recap\",\"en\":\"<2 sentences, max 280 chars, zero emojis, zero Chinese characters>\"}]}.")
            }

            val aiRecap = runCatching {
                val jsonText = if (AuraGeminiKeyManager.hasActiveOrUsableKey()) {
                    AuraGeminiKeyManager.generateTextOrJsonWithPool(
                        prompt = prompt,
                        responseMimeType = "application/json",
                        maxOutputTokens = 512,
                        timeoutSec = 14L,
                        preferFastLite = true
                    )
                } else if (AuraGeminiKeyManager.canCallFirebaseAiNow(appContext)) {
                    runTranslationWithFallback { model ->
                        val buffer = StringBuilder()
                        model.generateContentStream(prompt).collect { chunk ->
                            chunk.text?.let { delta -> buffer.append(delta) }
                        }
                        buffer.toString()
                    }
                } else {
                    ""
                }
                parseGeminiBatchJson(jsonText)["recap"]
                    ?.let { sanitizeOutput(TranslationFieldKind.DESC, it) }
                    .orEmpty()
            }.getOrDefault("")

            if (aiRecap.length >= 24) {
                storyRecapCache[cacheKey] = aiRecap
                return aiRecap
            }
        }

        val offlineFallback = buildDeterministicOfflineRecap(
            cleanTitle = cleanTitle,
            cleanDesc = cleanDesc,
            cleanTags = cleanTags,
            currentEp = safeEp,
            totalEpisodes = safeTotal,
            watchedEpisodes = watchedEpisodes,
            cleanSample = cleanSample
        )
        storyRecapCache[cacheKey] = offlineFallback
        return offlineFallback
    }

    private fun buildDeterministicOfflineRecap(
        cleanTitle: String,
        cleanDesc: String,
        cleanTags: List<String>,
        currentEp: Int,
        totalEpisodes: Int,
        watchedEpisodes: List<Int>,
        cleanSample: String
    ): String {
        val arcStage = when {
            currentEp <= 2 -> "the opening chapters establish the central conflict and character motives"
            currentEp * 4 <= totalEpisodes -> "early alliances and hidden tensions are escalating rapidly"
            currentEp * 4 <= totalEpisodes * 3 -> "secrets from the earlier episodes are colliding at a pivotal turning point"
            currentEp < totalEpisodes -> "the confrontation reaches its high-stakes climax heading toward the finale"
            else -> "every storyline converges in the final resolution of the series"
        }
        val genreLead = if (cleanTags.isNotEmpty()) {
            "In this ${cleanTags.take(2).joinToString(" & ").lowercase()} drama, "
        } else {
            "In $cleanTitle, "
        }
        val premiseSentence = if (cleanDesc.isNotBlank() && !cleanDesc.equals(cleanTitle, ignoreCase = true)) {
            cleanDesc.trimEnd('.', '!', '?') + "."
        } else {
            "${genreLead}high-stakes secrets test every loyalty."
        }
        val progressClause = if (watchedEpisodes.size > 1) {
            "Entering Episode $currentEp of $totalEpisodes (${watchedEpisodes.size} episodes watched), $arcStage"
        } else {
            "At Episode $currentEp of $totalEpisodes, $arcStage"
        }
        val sampleSuffix = if (cleanSample.length >= 16) {
            " as recent dialogue highlights: \"${cleanSample.take(90).trimEnd('.', ',')}\"."
        } else {
            "."
        }
        return sanitizeOutput(
            TranslationFieldKind.DESC,
            "$premiseSentence $progressClause$sampleSuffix"
        ).ifBlank {
            "Entering Episode $currentEp of $totalEpisodes in $cleanTitle, $arcStage."
        }
    }
}
