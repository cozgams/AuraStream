package com.aurastream.app.data

import android.content.Context
import android.content.SharedPreferences
import android.util.Log
import androidx.core.content.edit
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import org.json.JSONObject
import java.util.Locale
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
 * Local Offline Drama Translation Cache & Deterministic Search Trope Expander.
 * Combines:
 * 1. Persistent disk + memory cache (instant O(1) hits across restarts & offline)
 * 2. Curated deterministic English <-> Chinese trope search expansion and reverse cache lookup
 *
 * Strictly zero Firebase, ML Kit, or cloud AI dependencies.
 * Created by AAA.
 */
object HybridDramaTranslator {

    private const val TAG = "HybridDramaTranslator"
    private const val PREFS_NAME = "aurastream_translation_cache_v1"
    private const val KEY_CACHE_JSON = "entries_json_v1"
    private const val MAX_CACHE_ENTRIES = 2500
    private const val MAX_SEARCH_EXPANSION_ENTRIES = 128
    private const val MAX_BATCH_SIZE = 24
    private const val BATCH_DEBOUNCE_MS = 120L

    private const val TIER_LOCAL = 1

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

    private val scope = CoroutineScope(
        SupervisorJob() + Dispatchers.IO + kotlinx.coroutines.CoroutineExceptionHandler { _, _ -> }
    )
    private val initialized = AtomicBoolean(false)
    private val cache = ConcurrentHashMap<String, CachedTranslation>()
    private val pendingQueue = ConcurrentHashMap<String, PendingEntry>()
    private val inFlightKeys = ConcurrentHashMap.newKeySet<String>()
    private val inFlightFallbacks = ConcurrentHashMap<String, MutableSet<String>>()

    @Volatile
    private var prefs: SharedPreferences? = null

    private val batchSchedulerLock = Any()
    private var scheduledBatchJob: Job? = null
    private var scheduledPersistJob: Job? = null
    private val dirtyPersistRequested = AtomicBoolean(false)

    private val versionCounter = AtomicLong(0L)
    private val _translationVersion = MutableStateFlow(0L)
    val translationVersion: StateFlow<Long> = _translationVersion.asStateFlow()

    private val _translationUpdates = MutableSharedFlow<TranslationBatchDelta>(
        replay = 0,
        extraBufferCapacity = 32
    )
    val translationUpdates: SharedFlow<TranslationBatchDelta> = _translationUpdates.asSharedFlow()

    @Volatile
    internal var testBatchTranslatorOverride: (suspend (List<Pair<String, String>>) -> Map<String, String>)? = null

    @Volatile
    internal var testSearchExpanderOverride: (suspend (String) -> List<String>)? = null

    private val searchExpansionCache = ConcurrentHashMap<String, List<String>>()

    fun init(context: Context) {
        val appCtx = context.applicationContext
        if (!initialized.compareAndSet(false, true)) return
        prefs = runCatching {
            appCtx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        }.getOrNull()
        scope.launch {
            loadCacheFromDisk()
        }
    }

    fun getCached(kind: TranslationFieldKind, rawText: String): String? {
        val key = buildCacheKey(kind, rawText)
        return cache[key]?.text?.takeIf { it.isNotBlank() }
    }

    fun enqueue(kind: TranslationFieldKind, rawText: String, fallbackText: String) {
        val cleanRaw = rawText.trim()
        if (cleanRaw.isEmpty() || !DramaTranslator.containsCjk(cleanRaw)) return
        val cacheKey = buildCacheKey(kind, cleanRaw)
        if (cache.containsKey(cacheKey)) return
        if (testBatchTranslatorOverride == null) return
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
        tier: Int = TIER_LOCAL,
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
        val q = englishQuery.trim().lowercase(Locale.ROOT)
        if (q.length < 2) return emptyList()
        val results = linkedSetOf<String>()
        for ((k, cached) in cache) {
            if (!k.startsWith("t:") && !k.startsWith("g:")) continue
            val enLower = cached.text.lowercase(Locale.ROOT)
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
     * Expands an English drama search query (e.g., "flash marriage billionaire",
     * "revenge heiress", "time travel doctor") into up to [limit] native Simplified Chinese
     * short-drama search keywords using deterministic on-device trope mapping and cache lookup.
     */
    suspend fun expandEnglishSearchToChineseKeywords(
        englishQuery: String,
        limit: Int = 3
    ): List<String> {
        val cleaned = englishQuery.trim()
        if (cleaned.length < 2 || DramaTranslator.containsCjk(cleaned)) return emptyList()
        val normKey = cleaned.lowercase(Locale.ROOT)
        searchExpansionCache[normKey]?.let { return it.take(limit) }

        testSearchExpanderOverride?.let { override ->
            return try {
                val res = override(cleaned).filter { it.isNotBlank() }.distinct().take(limit)
                if (res.isNotEmpty()) putSearchExpansion(normKey, res)
                res
            } catch (ce: CancellationException) {
                throw ce
            } catch (_: Exception) {
                emptyList()
            }
        }

        val localKeywords = expandEnglishSearchLocally(normKey, limit)
        if (localKeywords.isNotEmpty()) {
            putSearchExpansion(normKey, localKeywords)
        }
        return localKeywords
    }

    private fun putSearchExpansion(key: String, values: List<String>) {
        if (searchExpansionCache.size >= MAX_SEARCH_EXPANSION_ENTRIES && !searchExpansionCache.containsKey(key)) {
            val iterator = searchExpansionCache.keys.iterator()
            var removed = 0
            while (iterator.hasNext() && removed < MAX_SEARCH_EXPANSION_ENTRIES / 4) {
                iterator.next()
                iterator.remove()
                removed++
            }
        }
        searchExpansionCache[key] = values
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
        val q = normalizedQuery.trim().lowercase(Locale.ROOT)
        if (q.length < 2) return emptyList()
        val matched = linkedSetOf<String>()
        matched.addAll(reverseLookupChineseTerms(q, limit))
        for ((englishTriggers, chineseKeywords) in LOCAL_DRAMA_SEARCH_TROPE_MAP) {
            if (englishTriggers.any { trigger -> q.contains(trigger) || (trigger.contains(q) && q.length >= 4) }) {
                for (kw in chineseKeywords) {
                    matched.add(kw)
                    if (matched.size >= limit) return matched.take(limit)
                }
            }
        }
        return matched.take(limit)
    }

    fun cachedEntryCount(): Int = cache.size

    fun clearCooldown() = Unit

    internal fun resetForTesting() {
        synchronized(batchSchedulerLock) {
            scheduledBatchJob?.cancel()
            scheduledBatchJob = null
            scheduledPersistJob?.cancel()
            scheduledPersistJob = null
            dirtyPersistRequested.set(false)
        }
        cache.clear()
        searchExpansionCache.clear()
        pendingQueue.clear()
        inFlightKeys.clear()
        inFlightFallbacks.clear()
        testBatchTranslatorOverride = null
        testSearchExpanderOverride = null
        prefs?.edit { clear() }
    }

    private fun buildCacheKey(kind: TranslationFieldKind, rawText: String): String {
        return "${kind.prefix}:${rawText.trim()}"
    }

    private fun scheduleBatchFlush() {
        synchronized(batchSchedulerLock) {
            if (scheduledBatchJob?.isActive == true) return
            scheduledBatchJob = scope.launch {
                var completedNormally = false
                try {
                    delay(BATCH_DEBOUNCE_MS)
                    processPendingBatches()
                    completedNormally = true
                } finally {
                    synchronized(batchSchedulerLock) {
                        scheduledBatchJob = null
                        if (completedNormally && pendingQueue.isNotEmpty() && testBatchTranslatorOverride != null) {
                            scheduleBatchFlush()
                        }
                    }
                }
            }
        }
    }

    private suspend fun processPendingBatches() {
        val override = testBatchTranslatorOverride ?: run {
            pendingQueue.clear()
            return
        }
        while (pendingQueue.isNotEmpty()) {
            val batch = ArrayList<PendingEntry>(MAX_BATCH_SIZE)
            val iter = pendingQueue.entries.iterator()
            while (iter.hasNext() && batch.size < MAX_BATCH_SIZE) {
                val (key, entry) = iter.next()
                if (inFlightKeys.add(key)) {
                    iter.remove()
                    inFlightFallbacks[entry.cacheKey] = entry.fallbackTexts
                    batch.add(entry)
                }
            }
            if (batch.isEmpty()) break
            try {
                val results = try {
                    override(batch.map { it.cacheKey to it.rawText })
                } catch (ce: CancellationException) {
                    throw ce
                } catch (_: Exception) {
                    emptyMap()
                }
                if (results.isNotEmpty()) {
                    val fallbackDelta = linkedMapOf<String, String>()
                    val rawDelta = linkedMapOf<String, String>()
                    for (entry in batch) {
                        val text = results[entry.cacheKey] ?: continue
                        val clean = sanitizeOutput(entry.kind, text)
                        if (clean.isNotBlank()) {
                            cache[entry.cacheKey] = CachedTranslation(clean, TIER_LOCAL, System.currentTimeMillis())
                            rawDelta[entry.rawText] = clean
                            val fbSnapshot = synchronized(entry.fallbackTexts) { entry.fallbackTexts.toList() }
                            fbSnapshot.forEach { fb ->
                                if (fb.isNotBlank() && fb != clean) fallbackDelta[fb] = clean
                            }
                        }
                    }
                    if (rawDelta.isNotEmpty()) {
                        schedulePersistToDisk()
                        emitDelta(TranslationBatchDelta(fallbackDelta, rawDelta))
                    }
                }
            } finally {
                batch.forEach {
                    inFlightKeys.remove(it.cacheKey)
                    inFlightFallbacks.remove(it.cacheKey)
                }
            }
        }
    }

    private val TITLE_LOWERCASE_STOPWORDS = setOf(
        "a", "an", "the", "and", "but", "or", "nor", "for", "of", "in", "on", "to", "at", "by", "with", "from"
    )

    private fun toDramaTitleCase(input: String): String {
        val words = input.split(' ').filter { it.isNotBlank() }
        if (words.isEmpty()) return ""
        return words.mapIndexed { idx, word ->
            val lower = word.lowercase(Locale.ROOT)
            if (word.length >= 2 && word.all { it.isUpperCase() } && word in setOf("CEO", "VIP", "DNA", "TV", "MD")) {
                word
            } else if (idx > 0 && idx < words.lastIndex && lower in TITLE_LOWERCASE_STOPWORDS) {
                lower
            } else {
                lower.replaceFirstChar { if (it.isLowerCase()) it.titlecase(Locale.ROOT) else it.toString() }
            }
        }.joinToString(" ")
    }

    private val SANITIZE_NON_LATIN_REGEX =
        Regex("[\\u0E00-\\u0E7F\\u1100-\\u11FF\\u3000-\\u30FF\\u3130-\\u318F\\u3400-\\u4DBF\\u4E00-\\u9FFF\\uAC00-\\uD7AF\\uF900-\\uFAFF\\uFF00-\\uFFEF]+")
    private val SANITIZE_BRACKETS_REGEX = Regex("[《》【】\\[\\]]")
    private val SANITIZE_WHITESPACE_REGEX = Regex("\\s+")
    private val SANITIZE_AUTHOR_REGEX = Regex("[^A-Za-z0-9._-]")

    internal fun sanitizeOutput(kind: TranslationFieldKind, rawOutput: String): String {
        val cleaned = DramaTranslator.stripEmojis(rawOutput)
            .replace(SANITIZE_NON_LATIN_REGEX, " ")
            .replace(SANITIZE_BRACKETS_REGEX, "")
            .replace(SANITIZE_WHITESPACE_REGEX, " ")
            .trim(' ', '"', '\'', ':', '.', ',', ';', '-', '#', '(', ')')
        if (cleaned.isEmpty()) return ""
        return when (kind) {
            TranslationFieldKind.AUTHOR -> cleaned.replace(SANITIZE_AUTHOR_REGEX, "").take(28)
            TranslationFieldKind.TAG -> toDramaTitleCase(cleaned).take(36)
            TranslationFieldKind.TITLE -> toDramaTitleCase(cleaned).take(120)
            TranslationFieldKind.DESC -> cleaned.replaceFirstChar { if (it.isLowerCase()) it.titlecase(Locale.ROOT) else it.toString() }.take(400)
            TranslationFieldKind.COMMENT -> cleaned.take(300)
        }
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
                val tier = obj.optInt("t", TIER_LOCAL)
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
        dirtyPersistRequested.set(true)
        synchronized(batchSchedulerLock) {
            if (scheduledPersistJob?.isActive == true) return
            scheduledPersistJob = scope.launch {
                var completedNormally = false
                try {
                    delay(1_200L)
                    dirtyPersistRequested.set(false)
                    persistCacheNow()
                    completedNormally = true
                } finally {
                    synchronized(batchSchedulerLock) {
                        scheduledPersistJob = null
                        if (completedNormally && dirtyPersistRequested.get()) {
                            schedulePersistToDisk()
                        }
                    }
                }
            }
        }
    }

    private fun persistCacheNow() {
        val p = prefs ?: return
        runCatching {
            val snapshot = cache.entries.toList()
            val trimmed = if (snapshot.size > MAX_CACHE_ENTRIES) {
                val sorted = snapshot.sortedByDescending { it.value.updatedAt }
                sorted.drop(MAX_CACHE_ENTRIES).forEach { cache.remove(it.key, it.value) }
                sorted.take(MAX_CACHE_ENTRIES)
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
            p.edit { putString(KEY_CACHE_JSON, root.toString()) }
        }.onFailure { e ->
            Log.w(TAG, "Failed to persist translation cache: ${e.message}")
        }
    }
}
