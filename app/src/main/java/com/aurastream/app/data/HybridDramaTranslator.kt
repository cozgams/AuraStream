package com.aurastream.app.data

import android.content.Context
import android.content.SharedPreferences
import android.util.Log
import androidx.core.content.edit
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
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
import okhttp3.FormBody
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject
import java.net.URLEncoder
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
 * Hybrid Drama Translation Engine & Persistent Cache.
 * Combines:
 * 1. Persistent disk + memory cache (instant O(1) hits across restarts & offline)
 * 2. Zero-API-key, zero-Firebase-quota batched online machine translation
 *    (Google Translate public endpoint with automatic MyMemory fallback & backoff)
 * 3. Curated deterministic English <-> Chinese trope search expansion and reverse cache lookup
 *
 * Strictly zero Firebase, ML Kit, or paid cloud AI quota usage.
 * This App Created by AAA. All rights reserved.
 */
object HybridDramaTranslator {

    private const val TAG = "HybridDramaTranslator"
    private const val PREFS_NAME = "aurastream_translation_cache_v1"
    private const val KEY_CACHE_JSON = "entries_json_v1"
    private const val MAX_CACHE_ENTRIES = 2500
    private const val MAX_SEARCH_EXPANSION_ENTRIES = 128
    private const val MAX_FAILED_COOLDOWN_ENTRIES = 512
    private const val MAX_BATCH_SIZE = 12
    private const val MAX_BATCH_CHARS = 2800
    private const val BATCH_DEBOUNCE_MS = 120L
    private const val KEY_FAILURE_COOLDOWN_MS = 90_000L
    private const val PROVIDER_COOLDOWN_MS = 120_000L
    private const val MYMEMORY_CHUNK_MAX_CHARS = 420
    private const val BATCH_SEP_TOKEN = "<<<AURA_SEP>>>"
    private const val BATCH_SEP = "\n$BATCH_SEP_TOKEN\n"

    private const val TIER_LOCAL = 1
    private const val TIER_ONLINE = 2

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
    private val resetGeneration = AtomicLong(0L)
    private val cache = ConcurrentHashMap<String, CachedTranslation>()
    private val pendingQueue = ConcurrentHashMap<String, PendingEntry>()
    private val inFlightKeys = ConcurrentHashMap.newKeySet<String>()
    private val inFlightFallbacks = ConcurrentHashMap<String, MutableSet<String>>()
    private val failedCooldownUntilMs = ConcurrentHashMap<String, Long>()

    @Volatile
    private var prefs: SharedPreferences? = null

    @Volatile
    internal var onlineTranslationEnabled: Boolean = false

    @Volatile
    internal var offlinePaused: Boolean = false

    fun setOfflinePaused(paused: Boolean) {
        if (offlinePaused == paused) return
        offlinePaused = paused
        if (paused) {
            synchronized(batchSchedulerLock) {
                scheduledBatchJob?.cancel()
                scheduledBatchJob = null
            }
            pendingQueue.clear()
        } else {
            clearCooldown()
            _translationVersion.value = versionCounter.incrementAndGet()
        }
    }

    @Volatile
    private var googleAtCooldownUntilMs: Long = 0L

    @Volatile
    private var googleGtxCooldownUntilMs: Long = 0L

    @Volatile
    private var myMemoryCooldownUntilMs: Long = 0L

    private fun translatorHttpClient(): OkHttpClient = AuraApiClient.buildHttpClient(10L)

    private val batchSchedulerLock = Any()
    private var scheduledBatchJob: Job? = null
    private var scheduledPersistJob: Job? = null
    private val dirtyPersistRequested = AtomicBoolean(false)
    private val diskCacheLoaded = AtomicBoolean(false)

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
        onlineTranslationEnabled = true
        if (!initialized.compareAndSet(false, true)) return
        prefs = runCatching {
            appCtx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        }.getOrNull()
        scope.launch {
            loadCacheFromDisk()
            reconcilePendingAgainstDiskCache()
            if (dirtyPersistRequested.get()) {
                schedulePersistToDisk()
            }
        }
    }

    fun getCached(kind: TranslationFieldKind, rawText: String): String? {
        val key = buildCacheKey(kind, rawText)
        return cache[key]?.text?.takeIf { it.isNotBlank() }
    }

    fun isPendingOrInFlight(kind: TranslationFieldKind, rawText: String): Boolean {
        val cleanRaw = rawText.trim()
        if (cleanRaw.isEmpty() || !DramaTranslator.containsCjk(cleanRaw)) return false
        val key = buildCacheKey(kind, cleanRaw)
        if (cache.containsKey(key)) return false
        return pendingQueue.containsKey(key) || inFlightKeys.contains(key)
    }

    fun retryTranslation(kind: TranslationFieldKind, rawText: String, fallbackText: String = "") {
        val cleanRaw = rawText.trim()
        if (cleanRaw.isEmpty() || !DramaTranslator.containsCjk(cleanRaw)) return
        val key = buildCacheKey(kind, cleanRaw)
        failedCooldownUntilMs.remove(key)
        clearCooldown()
        enqueue(kind, cleanRaw, fallbackText)
    }

    private fun isGenericFallbackAlias(alias: String): Boolean {
        val trimmed = alias.trim()
        if (trimmed.isEmpty()) return true
        return trimmed == DramaTranslator.UNTRANSLATED_ARTICLE_NOTICE ||
            trimmed.equals("Short Drama", ignoreCase = true) ||
            trimmed.equals("Drama", ignoreCase = true)
    }

    fun enqueue(kind: TranslationFieldKind, rawText: String, fallbackText: String) {
        val cleanRaw = rawText.trim()
        if (cleanRaw.isEmpty() || !DramaTranslator.containsCjk(cleanRaw)) return
        val cacheKey = buildCacheKey(kind, cleanRaw)
        if (cache.containsKey(cacheKey)) return
        if (testBatchTranslatorOverride == null && (!onlineTranslationEnabled || offlinePaused)) return

        val now = System.currentTimeMillis()
        val cooldownUntil = failedCooldownUntilMs[cacheKey]
        if (cooldownUntil != null && now < cooldownUntil && testBatchTranslatorOverride == null) {
            return
        }

        val safeFallback = if (isGenericFallbackAlias(fallbackText)) "" else fallbackText
        if (inFlightKeys.contains(cacheKey)) {
            val activeFallbacks = pendingQueue[cacheKey]?.fallbackTexts ?: inFlightFallbacks[cacheKey]
            if (activeFallbacks != null && safeFallback.isNotBlank()) {
                synchronized(activeFallbacks) { activeFallbacks.add(safeFallback) }
            }
            return
        }
        val entry = pendingQueue.computeIfAbsent(cacheKey) {
            PendingEntry(cacheKey = cacheKey, kind = kind, rawText = cleanRaw)
        }
        if (safeFallback.isNotBlank()) {
            synchronized(entry.fallbackTexts) { entry.fallbackTexts.add(safeFallback) }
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
        failedCooldownUntilMs.remove(key)
        schedulePersistToDisk()
        val fallbackMap = linkedMapOf<String, String>()
        fallbackAliases.forEach { alias ->
            if (!isGenericFallbackAlias(alias) && alias != sanitized) {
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

    fun clearCooldown() {
        googleAtCooldownUntilMs = 0L
        googleGtxCooldownUntilMs = 0L
        myMemoryCooldownUntilMs = 0L
        failedCooldownUntilMs.clear()
    }

    /**
     * Clears transient offline/provider cooldowns when connectivity returns and bumps
     * [translationVersion] so active Compose screens can immediately re-enqueue untranslated text.
     */
    fun onNetworkRestored() {
        clearCooldown()
        _translationVersion.value = versionCounter.incrementAndGet()
    }

    private fun recordFailedCooldown(cacheKey: String, nowMs: Long) {
        if (failedCooldownUntilMs.size >= MAX_FAILED_COOLDOWN_ENTRIES && !failedCooldownUntilMs.containsKey(cacheKey)) {
            val expiredIter = failedCooldownUntilMs.entries.iterator()
            while (expiredIter.hasNext()) {
                if (expiredIter.next().value <= nowMs) {
                    expiredIter.remove()
                }
            }
            if (failedCooldownUntilMs.size >= MAX_FAILED_COOLDOWN_ENTRIES) {
                val oldestKeys = failedCooldownUntilMs.entries
                    .sortedBy { it.value }
                    .take((MAX_FAILED_COOLDOWN_ENTRIES / 4).coerceAtLeast(1))
                    .map { it.key }
                oldestKeys.forEach { failedCooldownUntilMs.remove(it) }
            }
        }
        failedCooldownUntilMs[cacheKey] = nowMs + KEY_FAILURE_COOLDOWN_MS
    }

    internal fun failedCooldownCount(): Int = failedCooldownUntilMs.size

    internal fun recordFailedCooldownForTesting(kind: TranslationFieldKind, rawText: String, nowMs: Long) {
        recordFailedCooldown(buildCacheKey(kind, rawText), nowMs)
    }

    internal fun resetForTesting() {
        resetGeneration.incrementAndGet()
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
        clearCooldown()
        onlineTranslationEnabled = false
        offlinePaused = false
        testBatchTranslatorOverride = null
        testSearchExpanderOverride = null
        prefs?.edit(commit = true) { clear() }
    }

    private fun buildCacheKey(kind: TranslationFieldKind, rawText: String): String {
        return "${kind.prefix}:${rawText.trim()}"
    }

    private fun reconcilePendingAgainstDiskCache() {
        if (pendingQueue.isEmpty()) return
        val fallbackDelta = linkedMapOf<String, String>()
        val rawDelta = linkedMapOf<String, String>()
        val iter = pendingQueue.entries.iterator()
        while (iter.hasNext()) {
            val (key, entry) = iter.next()
            val cached = cache[key]?.text?.takeIf { it.isNotBlank() } ?: continue
            iter.remove()
            rawDelta[entry.rawText] = cached
            val fbSnapshot = synchronized(entry.fallbackTexts) { entry.fallbackTexts.toList() }
            fbSnapshot.forEach { fb ->
                if (!isGenericFallbackAlias(fb) && fb != cached) fallbackDelta[fb] = cached
            }
        }
        if (rawDelta.isNotEmpty()) {
            emitDelta(TranslationBatchDelta(fallbackDelta, rawDelta))
        }
    }

    private fun scheduleBatchFlush() {
        val gen = resetGeneration.get()
        var jobToStart: Job? = null
        synchronized(batchSchedulerLock) {
            if (scheduledBatchJob?.isActive == true) return
            val job = scope.launch(start = CoroutineStart.LAZY) {
                val selfJob = currentCoroutineContext()[Job]
                var completedNormally = false
                try {
                    delay(BATCH_DEBOUNCE_MS)
                    if (resetGeneration.get() != gen) return@launch
                    processPendingBatches(gen)
                    completedNormally = resetGeneration.get() == gen
                } finally {
                    synchronized(batchSchedulerLock) {
                        if (resetGeneration.get() == gen && scheduledBatchJob === selfJob) {
                            scheduledBatchJob = null
                            if (completedNormally && pendingQueue.isNotEmpty() &&
                                (testBatchTranslatorOverride != null || (onlineTranslationEnabled && !offlinePaused))
                            ) {
                                scheduleBatchFlush()
                            }
                        }
                    }
                }
            }
            scheduledBatchJob = job
            jobToStart = job
        }
        jobToStart?.start()
    }

    private suspend fun processPendingBatches(gen: Long = resetGeneration.get()) {
        val override = testBatchTranslatorOverride
        if (override == null && (!onlineTranslationEnabled || offlinePaused)) {
            pendingQueue.clear()
            return
        }
        while (pendingQueue.isNotEmpty()) {
            if (resetGeneration.get() != gen) return
            val batch = ArrayList<PendingEntry>(MAX_BATCH_SIZE)
            var batchChars = 0
            val iter = pendingQueue.entries.iterator()
            while (iter.hasNext() && batch.size < MAX_BATCH_SIZE) {
                val (key, entry) = iter.next()
                val alreadyCached = cache[key]?.text?.takeIf { it.isNotBlank() }
                if (alreadyCached != null) {
                    iter.remove()
                    val fbDelta = linkedMapOf<String, String>()
                    synchronized(entry.fallbackTexts) { entry.fallbackTexts.toList() }.forEach { fb ->
                        if (!isGenericFallbackAlias(fb) && fb != alreadyCached) fbDelta[fb] = alreadyCached
                    }
                    emitDelta(TranslationBatchDelta(fbDelta, mapOf(entry.rawText to alreadyCached)))
                    continue
                }
                val nextLen = entry.rawText.length
                if (batch.isNotEmpty() && batchChars + nextLen > MAX_BATCH_CHARS) {
                    break
                }
                if (inFlightKeys.add(key)) {
                    iter.remove()
                    inFlightFallbacks[entry.cacheKey] = entry.fallbackTexts
                    batch.add(entry)
                    batchChars += nextLen
                }
            }
            if (batch.isEmpty()) break
            try {
                val results = try {
                    if (override != null) {
                        override(batch.map { it.cacheKey to it.rawText })
                    } else {
                        translateBatchOnline(batch)
                    }
                } catch (ce: CancellationException) {
                    throw ce
                } catch (e: Exception) {
                    Log.w(TAG, "Batch translation error: ${e.message}")
                    emptyMap()
                }
                if (resetGeneration.get() != gen) return
                val now = System.currentTimeMillis()
                val fallbackDelta = linkedMapOf<String, String>()
                val rawDelta = linkedMapOf<String, String>()
                val tier = if (override != null) TIER_LOCAL else TIER_ONLINE
                for (entry in batch) {
                    val text = results[entry.cacheKey]
                    val clean = if (!text.isNullOrBlank()) sanitizeOutput(entry.kind, text) else ""
                    if (clean.isNotBlank()) {
                        cache[entry.cacheKey] = CachedTranslation(clean, tier, now)
                        failedCooldownUntilMs.remove(entry.cacheKey)
                        rawDelta[entry.rawText] = clean
                        val fbSnapshot = synchronized(entry.fallbackTexts) { entry.fallbackTexts.toList() }
                        fbSnapshot.forEach { fb ->
                            if (!isGenericFallbackAlias(fb) && fb != clean) fallbackDelta[fb] = clean
                        }
                    } else if (override == null) {
                        recordFailedCooldown(entry.cacheKey, now)
                    }
                }
                if (rawDelta.isNotEmpty()) {
                    schedulePersistToDisk()
                    emitDelta(TranslationBatchDelta(fallbackDelta, rawDelta))
                } else {
                    _translationVersion.value = versionCounter.incrementAndGet()
                }
            } finally {
                if (resetGeneration.get() == gen) {
                    batch.forEach {
                        inFlightKeys.remove(it.cacheKey)
                        inFlightFallbacks.remove(it.cacheKey)
                    }
                }
            }
        }
    }

    internal fun detectSourceLanguage(text: String): String {
        for (ch in text) {
            if (ch in '\uAC00'..'\uD7AF') return "ko"
        }
        for (ch in text) {
            if (ch in '\u3040'..'\u30FF') return "ja"
        }
        return "zh-CN"
    }

    private suspend fun translateBatchOnline(batch: List<PendingEntry>): Map<String, String> {
        if (batch.isEmpty()) return emptyMap()
        val results = linkedMapOf<String, String>()
        val byLang = batch.groupBy { detectSourceLanguage(it.rawText) }

        for ((srcLang, langBatch) in byLang) {
            val now = System.currentTimeMillis()

            // 1. Primary: Google Translate mobile endpoint (POST form body, handles batched & multi-paragraph cleanly)
            if (now >= googleAtCooldownUntilMs) {
                val googleAt = translateViaGoogleBatch(
                    endpointUrl = "https://translate.google.com/translate_a/single?client=at&dt=t&sl=$srcLang&tl=en",
                    userAgent = "AndroidTranslate/5.3.0.RC02.130475354-53000263 5.1 phone TRANSLATE_OPM5_TEST_1",
                    batch = langBatch,
                    onRateLimited = { googleAtCooldownUntilMs = System.currentTimeMillis() + PROVIDER_COOLDOWN_MS }
                )
                results.putAll(googleAt)
            }

            // 2. Secondary: Google Translate gtx endpoint for any untranslated items
            val afterAt = langBatch.filter { !results.containsKey(it.cacheKey) }
            if (afterAt.isNotEmpty() && System.currentTimeMillis() >= googleGtxCooldownUntilMs) {
                val googleGtx = translateViaGoogleBatch(
                    endpointUrl = "https://translate.googleapis.com/translate_a/single?client=gtx&dt=t&sl=$srcLang&tl=en",
                    userAgent = AuraApiClient.USER_AGENT,
                    batch = afterAt,
                    onRateLimited = { googleGtxCooldownUntilMs = System.currentTimeMillis() + PROVIDER_COOLDOWN_MS }
                )
                results.putAll(googleGtx)
            }

            // 3. Tertiary: MyMemory public REST endpoint (reliable fallback when Google rate-limits shared IPs)
            val remaining = langBatch.filter { !results.containsKey(it.cacheKey) }
            if (remaining.isNotEmpty() && System.currentTimeMillis() >= myMemoryCooldownUntilMs) {
                for (entry in remaining) {
                    if (System.currentTimeMillis() < myMemoryCooldownUntilMs) break
                    val translated = translateViaMyMemory(entry.rawText, srcLang)
                    if (!translated.isNullOrBlank()) {
                        results[entry.cacheKey] = translated
                    }
                }
            }
        }
        return results
    }

    private suspend fun translateViaGoogleBatch(
        endpointUrl: String,
        userAgent: String,
        batch: List<PendingEntry>,
        onRateLimited: () -> Unit
    ): Map<String, String> {
        if (batch.isEmpty()) return emptyMap()
        val combined = batch.joinToString(BATCH_SEP) { it.rawText }
        val translatedFull = executeGoogleTranslatePost(endpointUrl, userAgent, combined, onRateLimited)
            ?: return emptyMap()

        if (batch.size == 1) {
            return mapOf(batch[0].cacheKey to translatedFull.trim())
        }

        val splitParts = splitBatchResponse(translatedFull, batch.size)
        if (splitParts != null && splitParts.size == batch.size) {
            val mapped = linkedMapOf<String, String>()
            for (i in batch.indices) {
                val part = splitParts[i].trim()
                if (part.isNotEmpty()) {
                    mapped[batch[i].cacheKey] = part
                }
            }
            return mapped
        }

        // Fallback if separator was mangled: translate every item in batch individually
        val mapped = linkedMapOf<String, String>()
        for (entry in batch) {
            val single = executeGoogleTranslatePost(endpointUrl, userAgent, entry.rawText, onRateLimited)
                ?: break
            if (single.isNotBlank()) {
                mapped[entry.cacheKey] = single.trim()
            }
        }
        return mapped
    }

    private suspend fun executeGoogleTranslatePost(
        endpointUrl: String,
        userAgent: String,
        sourceText: String,
        onRateLimited: () -> Unit
    ): String? {
        if (offlinePaused || AuraApiClient.offlineOnlyMode) return null
        val body = FormBody.Builder()
            .add("q", sourceText)
            .build()
        val req = Request.Builder()
            .url(endpointUrl)
            .header("User-Agent", userAgent)
            .header("Accept", "application/json, text/plain, */*")
            .post(body)
            .build()
        val call = translatorHttpClient().newCall(req)
        val cancelHandle = currentCoroutineContext()[Job]?.invokeOnCompletion { cause ->
            if (cause != null) call.cancel()
        }
        return try {
            call.execute().use { resp ->
                if (resp.code == 429 || resp.code == 403 || resp.code == 503) {
                    onRateLimited()
                    return null
                }
                if (!resp.isSuccessful) return null
                val rawBody = resp.body?.readUtf8Bounded(1L * 1024L * 1024L)?.trim().orEmpty()
                if (rawBody.isEmpty()) return null
                parseGoogleTranslateJson(rawBody)
            }
        } catch (ce: CancellationException) {
            call.cancel()
            throw ce
        } catch (_: Exception) {
            currentCoroutineContext().ensureActive()
            null
        } finally {
            cancelHandle?.dispose()
        }
    }

    internal fun parseGoogleTranslateJson(rawJson: String): String? {
        return runCatching {
            val root = JSONArray(rawJson)
            val segments = root.optJSONArray(0) ?: return null
            val sb = StringBuilder()
            for (i in 0 until segments.length()) {
                val seg = segments.optJSONArray(i) ?: continue
                val piece = seg.optString(0, "")
                if (piece.isNotEmpty() && piece != "null") {
                    sb.append(piece)
                }
            }
            sb.toString().trim().takeIf { it.isNotEmpty() }
        }.getOrNull()
    }

    internal fun splitBatchResponse(translatedCombined: String, expectedCount: Int): List<String>? {
        if (expectedCount <= 1) return listOf(translatedCombined.trim())
        val exact = translatedCombined.split(BATCH_SEP_TOKEN)
        if (exact.size == expectedCount) return exact.map { it.trim() }
        val flexible = translatedCombined.split(FLEXIBLE_BATCH_SEP_REGEX)
        if (flexible.size == expectedCount) return flexible.map { it.trim() }
        return null
    }

    private val FLEXIBLE_BATCH_SEP_REGEX = Regex("""<<<\s*AURA[\s_]*SEP\s*>>>""", RegexOption.IGNORE_CASE)

    private suspend fun translateViaMyMemory(rawText: String, srcLang: String = "zh-CN"): String? {
        if (offlinePaused || AuraApiClient.offlineOnlyMode) return null
        val chunks = chunkTextForMyMemory(rawText)
        if (chunks.isEmpty()) return null
        val translatedChunks = ArrayList<String>(chunks.size)
        for (chunk in chunks) {
            val encoded = URLEncoder.encode(chunk, "UTF-8")
            val url = "https://api.mymemory.translated.net/get?q=$encoded&langpair=$srcLang|en"
            val req = Request.Builder()
                .url(url)
                .header("User-Agent", AuraApiClient.USER_AGENT)
                .get()
                .build()
            val call = translatorHttpClient().newCall(req)
            val cancelHandle = currentCoroutineContext()[Job]?.invokeOnCompletion { cause ->
                if (cause != null) call.cancel()
            }
            val result = try {
                call.execute().use { resp ->
                    if (resp.code == 429 || resp.code == 403) {
                        myMemoryCooldownUntilMs = System.currentTimeMillis() + PROVIDER_COOLDOWN_MS
                        return null
                    }
                    if (!resp.isSuccessful) return null
                    val rawBody = resp.body?.readUtf8Bounded(1L * 1024L * 1024L)?.trim().orEmpty()
                    if (rawBody.isEmpty()) return null
                    parseMyMemoryJson(rawBody)
                }
            } catch (ce: CancellationException) {
                call.cancel()
                throw ce
            } catch (_: Exception) {
                currentCoroutineContext().ensureActive()
                null
            } finally {
                cancelHandle?.dispose()
            } ?: return null
            if (result.equals("__QUOTA_EXCEEDED__")) {
                myMemoryCooldownUntilMs = System.currentTimeMillis() + PROVIDER_COOLDOWN_MS
                return null
            }
            translatedChunks.add(result)
        }
        return translatedChunks.joinToString("\n\n").trim().takeIf { it.isNotEmpty() }
    }

    internal fun parseMyMemoryJson(rawJson: String): String? {
        return runCatching {
            val root = JSONObject(rawJson)
            if (root.optBoolean("quotaFinished", false)) return "__QUOTA_EXCEEDED__"
            val status = root.optInt("responseStatus", 200)
            if (status == 429) return "__QUOTA_EXCEEDED__"
            val translated = root.optJSONObject("responseData")?.optString("translatedText", "")?.trim().orEmpty()
            if (translated.isEmpty() || translated.startsWith("MYMEMORY WARNING:", ignoreCase = true)) {
                return if (translated.contains("LIMIT", ignoreCase = true)) "__QUOTA_EXCEEDED__" else null
            }
            translated
        }.getOrNull()
    }

    internal fun chunkTextForMyMemory(text: String): List<String> {
        val cleaned = text.trim()
        if (cleaned.isEmpty()) return emptyList()
        if (cleaned.length <= MYMEMORY_CHUNK_MAX_CHARS) return listOf(cleaned)
        val out = mutableListOf<String>()
        val paragraphs = cleaned.split(Regex("\\n{2,}")).map { it.trim() }.filter { it.isNotEmpty() }
        val buf = StringBuilder()
        for (para in paragraphs) {
            if (para.length <= MYMEMORY_CHUNK_MAX_CHARS) {
                if (buf.isNotEmpty() && buf.length + para.length + 2 > MYMEMORY_CHUNK_MAX_CHARS) {
                    out.add(buf.toString())
                    buf.clear()
                }
                if (buf.isNotEmpty()) buf.append("\n\n")
                buf.append(para)
            } else {
                if (buf.isNotEmpty()) {
                    out.add(buf.toString())
                    buf.clear()
                }
                var idx = 0
                while (idx < para.length && out.size < 8) {
                    val end = (idx + MYMEMORY_CHUNK_MAX_CHARS).coerceAtMost(para.length)
                    var splitAt = end
                    if (end < para.length) {
                        val punct = para.lastIndexOfAny(charArrayOf('。', '！', '？', '.', '!', '?', '\n'), end)
                        if (punct > idx + 80) splitAt = punct + 1
                    }
                    out.add(para.substring(idx, splitAt).trim())
                    idx = splitAt
                }
            }
            if (out.size >= 8) break
        }
        if (buf.isNotEmpty() && out.size < 8) {
            out.add(buf.toString())
        }
        return out
    }

    private val TITLE_LOWERCASE_STOPWORDS = setOf(
        "a", "an", "the", "and", "but", "or", "nor", "for", "of", "in", "on", "to", "at", "by", "with", "from"
    )

    private fun toDramaTitleCase(input: String): String {
        val words = input.split(' ').filter { it.isNotBlank() }
        if (words.isEmpty()) return ""
        return words.mapIndexed { idx, word ->
            val lower = word.lowercase(Locale.ROOT)
            if (word.length >= 2 && word.all { it.isUpperCase() } && word in setOf("CEO", "VIP", "DNA", "TV", "MD", "AI", "NTR", "BL", "GL")) {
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
    private val SANITIZE_HORIZONTAL_WS_REGEX = Regex("[ \\t]+")
    private val SANITIZE_EXCESS_NEWLINES_REGEX = Regex("\\n{3,}")
    private val SANITIZE_AUTHOR_REGEX = Regex("[^A-Za-z0-9._-]")

    internal fun sanitizeOutput(kind: TranslationFieldKind, rawOutput: String): String {
        val base = DramaTranslator.stripEmojis(rawOutput)
            .replace(SANITIZE_NON_LATIN_REGEX, " ")
            .replace(SANITIZE_BRACKETS_REGEX, "")
        if (kind == TranslationFieldKind.DESC) {
            val multiPara = base
                .replace("\r\n", "\n")
                .replace('\r', '\n')
                .split('\n')
                .map { line ->
                    val trimmedLine = line.replace(SANITIZE_HORIZONTAL_WS_REGEX, " ").trim()
                    if (trimmedLine.isNotEmpty()) {
                        trimmedLine.replaceFirstChar { if (it.isLowerCase()) it.titlecase(Locale.ROOT) else it.toString() }
                    } else {
                        ""
                    }
                }
                .joinToString("\n")
                .replace(SANITIZE_EXCESS_NEWLINES_REGEX, "\n\n")
                .trim(' ', '\n', '"', '\'', ':', ',', ';', '-', '#')
            if (multiPara.isEmpty()) return ""
            return multiPara.take(1800)
        }
        val cleaned = base
            .replace(SANITIZE_WHITESPACE_REGEX, " ")
            .trim(' ', '"', '\'', ':', '.', ',', ';', '-', '#', '(', ')')
        if (cleaned.isEmpty()) return ""
        return when (kind) {
            TranslationFieldKind.AUTHOR -> cleaned.replace(SANITIZE_AUTHOR_REGEX, "").take(28)
            TranslationFieldKind.TAG -> toDramaTitleCase(cleaned).take(36)
            TranslationFieldKind.TITLE -> toDramaTitleCase(cleaned).take(140)
            TranslationFieldKind.DESC -> cleaned.take(1800)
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
        val p = prefs ?: run {
            diskCacheLoaded.set(true)
            return
        }
        try {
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
                        val diskEntry = CachedTranslation(text, tier, at)
                        cache.compute(k) { _, existing ->
                            if (existing == null) {
                                diskEntry
                            } else if (existing.tier > diskEntry.tier ||
                                (existing.tier == diskEntry.tier && existing.updatedAt >= diskEntry.updatedAt)
                            ) {
                                existing
                            } else {
                                diskEntry
                            }
                        }
                    }
                }
            }.onFailure { e ->
                Log.w(TAG, "Failed to load translation cache from disk: ${e.message}")
            }
        } finally {
            diskCacheLoaded.set(true)
        }
    }

    private fun schedulePersistToDisk() {
        if (prefs == null) return
        dirtyPersistRequested.set(true)
        var jobToStart: Job? = null
        synchronized(batchSchedulerLock) {
            if (scheduledPersistJob?.isActive == true) return
            val job = scope.launch(start = CoroutineStart.LAZY) {
                val selfJob = currentCoroutineContext()[Job]
                var completedNormally = false
                try {
                    delay(1_200L)
                    dirtyPersistRequested.set(false)
                    persistCacheNow()
                    completedNormally = true
                } finally {
                    synchronized(batchSchedulerLock) {
                        if (scheduledPersistJob === selfJob) {
                            scheduledPersistJob = null
                            if (completedNormally && dirtyPersistRequested.get()) {
                                schedulePersistToDisk()
                            }
                        }
                    }
                }
            }
            scheduledPersistJob = job
            jobToStart = job
        }
        jobToStart?.start()
    }

    private fun persistCacheNow() {
        val p = prefs ?: return
        if (!diskCacheLoaded.get()) {
            dirtyPersistRequested.set(true)
            return
        }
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
