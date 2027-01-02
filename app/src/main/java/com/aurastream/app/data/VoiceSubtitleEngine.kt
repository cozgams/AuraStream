package com.aurastream.app.data

import android.content.Context
import android.util.Log
import com.google.firebase.Firebase
import com.google.firebase.ai.GenerativeModel
import com.google.firebase.ai.ai
import com.google.firebase.ai.type.QuotaExceededException
import com.google.firebase.ai.type.RequestTimeoutException
import com.google.firebase.ai.type.Schema
import com.google.firebase.ai.type.ServerException
import com.google.firebase.ai.type.ThinkingLevel
import com.google.firebase.ai.type.content
import com.google.firebase.ai.type.generationConfig
import com.google.firebase.ai.type.thinkingConfig
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.Locale
import java.util.TreeMap
import java.util.concurrent.ConcurrentHashMap
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlin.math.abs

data class EpisodeSubtitleTrack(
    val videoId: Int,
    val epNum: Int,
    val detectedLanguage: String = "",
    val cues: List<SubtitleCue> = emptyList(),
    val isGenerating: Boolean = false,
    val isPartial: Boolean = false,
    val completedChunks: Int = 0,
    val totalChunks: Int = 0,
    val errorMessage: String? = null,
    val sourceLabel: String = "",
    val isFromOfflineBundle: Boolean = false,
    val missingChunkIndices: Set<Int> = emptySet(),
    val hasBuiltInEnglishCc: Boolean = false
)

internal data class FirebaseAiStatusSnapshot(
    val successCount: Int = 0,
    val failureCount: Int = 0,
    val appCheckIssueCount: Int = 0,
    val lastLatencyMs: Long? = null,
    val lastError: String? = null
)

private data class PartialSubtitleCheckpoint(
    val cuesByChunk: Map<Int, List<SubtitleCue>>,
    val languageCounts: Map<String, Int>,
    val missingChunkIndices: Set<Int>,
    val totalChunks: Int
)

internal data class ParsedChunkResult(
    val detectedLanguage: String,
    val cues: List<SubtitleCue>,
    val wasTruncated: Boolean
)

internal class TruncatedSubtitleChunkException(
    val detectedLanguage: String,
    val salvagedCues: List<SubtitleCue>,
    message: String
) : Exception(message)

/**
 * Real voice-to-English Closed Caption (CC) generator powered by Firebase AI Logic (Gemini).
 * Automatically detects the spoken language in each episode's audio track (Mandarin, Cantonese,
 * Korean, Japanese, Thai, Spanish, English, mixed dialogue, etc.), translates all spoken lines
 * into concise YouTube-style English cues with millisecond timestamps anchored per ~45s audio
 * chunk, and caches standard WebVTT (.vtt) tracks for both online playback and offline downloads.
 * This App Created by AAA. All rights reserved.
 */
object VoiceSubtitleEngine {

    private const val TAG = "VoiceSubtitleEngine"
    internal const val ONLINE_SUBTITLE_CACHE_DIR = "aura_subtitles"
    internal const val OFFLINE_SUBTITLE_FILENAME = "subtitles_en.vtt"
    internal const val SOURCE_NOTE_MANUAL = "manual"
    internal const val SOURCE_NOTE_CLOUD_CURATED = "cloud_curated"
    internal const val SOURCE_NOTE_DEVICE = "device"
    private const val CC_CACHE_MIGRATION_PREFS = "aura_cc_cache_meta"
    private const val KEY_CC_CACHE_SCHEMA_VERSION = "cc_cache_schema_version"
    internal const val CURRENT_CC_CACHE_SCHEMA_VERSION = 4
    private const val MAX_ONLINE_CACHE_FILES = 2_500
    private const val MAX_ONLINE_CACHE_BYTES = 24L * 1024L * 1024L
    private const val DISK_LRU_TOUCH_INTERVAL_MS = 60L * 60_000L
    private const val STALE_TMP_FILE_MAX_AGE_MS = 5L * 60_000L
    private const val PRUNE_CHECK_INTERVAL = 20
    private const val PRIMARY_TIMEOUT_MS = 24_000L
    private const val PRIMARY_FULL_EPISODE_TIMEOUT_MS = 55_000L
    private const val FALLBACK_TIMEOUT_MS = 35_000L
    private const val FALLBACK_FULL_EPISODE_TIMEOUT_MS = 65_000L
    private const val DEFAULT_PARALLEL_TRANSCRIPTION_WORKERS = 3
    private const val MAX_CHUNK_TRANSIENT_ATTEMPTS = 3
    private const val LIVE_STREAM_EMIT_INTERVAL_MS = 120L
    private val localCacheIoScope = kotlinx.coroutines.CoroutineScope(
        kotlinx.coroutines.SupervisorJob() +
            Dispatchers.IO +
            kotlinx.coroutines.CoroutineExceptionHandler { _, t ->
                Log.w(TAG, "Local subtitle cache warmup failed: ${t.message}")
            }
    )
    private val curatedPackLock = Any()
    private val firebaseSuccessCountAtomic = java.util.concurrent.atomic.AtomicInteger(0)
    private val firebaseFailureCountAtomic = java.util.concurrent.atomic.AtomicInteger(0)
    private val firebaseAppCheckIssueCountAtomic = java.util.concurrent.atomic.AtomicInteger(0)
    @Volatile
    private var firebaseLastLatencyMsVal: Long? = null
    @Volatile
    private var firebaseLastErrorMsg: String? = null
    @Volatile
    private var cachedCuratedPackZip: java.util.zip.ZipFile? = null
    @Volatile
    private var cachedCuratedPackMtimeMs: Long = -1L
    @Volatile
    private var cachedCuratedPackSizeBytes: Long = -1L
    private const val CURATED_R2_PACK_DIR = "r2_curated_pack"
    internal const val CURATED_R2_PACK_FILENAME = "aurastream-cc-pack-all.zip"

    internal fun getFirebaseStatusSnapshot(): FirebaseAiStatusSnapshot = FirebaseAiStatusSnapshot(
        successCount = firebaseSuccessCountAtomic.get(),
        failureCount = firebaseFailureCountAtomic.get(),
        appCheckIssueCount = firebaseAppCheckIssueCountAtomic.get(),
        lastLatencyMs = firebaseLastLatencyMsVal,
        lastError = firebaseLastErrorMsg
    )

    internal fun clearFirebaseTelemetry() {
        firebaseSuccessCountAtomic.set(0)
        firebaseFailureCountAtomic.set(0)
        firebaseAppCheckIssueCountAtomic.set(0)
        firebaseLastLatencyMsVal = null
        firebaseLastErrorMsg = null
    }

    internal fun curatedR2PackFile(context: Context): File =
        File(File(context.applicationContext.filesDir, CURATED_R2_PACK_DIR), CURATED_R2_PACK_FILENAME)

    internal fun installCuratedR2PackZipFile(context: Context, sourceTmpZip: File): Int {
        if (!sourceTmpZip.isFile || sourceTmpZip.length() <= 22L) return 0
        var validEntries = 0
        runCatching {
            java.util.zip.ZipFile(sourceTmpZip).use { zf ->
                val entries = zf.entries()
                while (entries.hasMoreElements()) {
                    val e = entries.nextElement()
                    if (!e.isDirectory && e.name.endsWith(".vtt", ignoreCase = true)) {
                        validEntries++
                    }
                }
            }
        }.getOrElse { return 0 }
        if (validEntries <= 0) return 0
        val appCtx = context.applicationContext
        val dst = curatedR2PackFile(appCtx)
        synchronized(curatedPackLock) {
            runCatching { cachedCuratedPackZip?.close() }
            cachedCuratedPackZip = null
            cachedCuratedPackMtimeMs = -1L
            cachedCuratedPackSizeBytes = -1L
            val dstDir = dst.parentFile ?: return 0
            dstDir.mkdirs()
            // Stage inside the same directory before replacing dst so a cross-mount copy failure
            // never destroys the previously installed curated R2 pack.
            val staging = File(dstDir, "${CURATED_R2_PACK_FILENAME}.staging")
            if (staging.exists()) runCatching { staging.delete() }
            val staged = sourceTmpZip.renameTo(staging) || runCatching {
                sourceTmpZip.copyTo(staging, overwrite = true)
                true
            }.getOrDefault(false)
            if (!staged || !staging.isFile || staging.length() <= 22L) {
                if (staging.exists()) runCatching { staging.delete() }
                return 0
            }
            var moved = staging.renameTo(dst)
            if (!moved) {
                val backupDst = if (dst.exists()) File(dstDir, "${CURATED_R2_PACK_FILENAME}.prev") else null
                if (backupDst != null) {
                    if (backupDst.exists()) backupDst.delete()
                    dst.renameTo(backupDst)
                }
                moved = staging.renameTo(dst) || runCatching {
                    staging.copyTo(dst, overwrite = true)
                    true
                }.getOrDefault(false)
                if (!moved && backupDst?.isFile == true && !dst.exists()) {
                    backupDst.renameTo(dst)
                }
                backupDst?.let { if (it.exists()) runCatching { it.delete() } }
                if (staging.exists()) runCatching { staging.delete() }
            }
            if (!moved || !dst.isFile || dst.length() <= 22L) {
                return 0
            }
        }
        synchronized(memoryCacheLock) {
            val iter = memoryCache.entries.iterator()
            while (iter.hasNext()) {
                val track = iter.next().value
                if (track.sourceLabel == "Curated CC" || track.sourceLabel == "Curated CC Only") {
                    iter.remove()
                }
            }
        }
        return validEntries
    }

    internal fun loadFromCuratedR2PackZip(
        context: Context,
        videoId: Int,
        epNum: Int
    ): EpisodeSubtitleTrack? {
        if (videoId <= 0 || epNum <= 0) return null
        val packFile = curatedR2PackFile(context)
        if (!packFile.isFile || packFile.length() <= 22L) return null
        val rawVtt = synchronized(curatedPackLock) {
            val mtime = packFile.lastModified()
            val sz = packFile.length()
            if (cachedCuratedPackZip == null || cachedCuratedPackMtimeMs != mtime || cachedCuratedPackSizeBytes != sz) {
                runCatching { cachedCuratedPackZip?.close() }
                cachedCuratedPackZip = runCatching { java.util.zip.ZipFile(packFile) }.getOrNull()
                cachedCuratedPackMtimeMs = mtime
                cachedCuratedPackSizeBytes = sz
            }
            val zf = cachedCuratedPackZip ?: return@synchronized null
            val entry = zf.getEntry("${videoId}_ep${epNum}_en.vtt")
                ?: zf.getEntry("${videoId}_${epNum}.vtt")
                ?: return@synchronized null
            runCatching {
                zf.getInputStream(entry).use { it.readBytes().toString(Charsets.UTF_8) }
            }.getOrNull()
        } ?: return null
        val parsed = runCatching { parseLocalCachedWebVtt(rawVtt) }.getOrNull() ?: return null
        if (parsed.second.isEmpty()) return null
        return EpisodeSubtitleTrack(
            videoId = videoId,
            epNum = epNum,
            detectedLanguage = parsed.first.ifBlank { "English" },
            cues = parsed.second,
            isGenerating = false,
            isPartial = false,
            sourceLabel = "Curated CC"
        )
    }

    internal fun clearCuratedR2Pack(context: Context) {
        synchronized(curatedPackLock) {
            runCatching { cachedCuratedPackZip?.close() }
            cachedCuratedPackZip = null
            cachedCuratedPackMtimeMs = -1L
            cachedCuratedPackSizeBytes = -1L
            val dst = curatedR2PackFile(context)
            if (dst.exists()) runCatching { dst.delete() }
        }
    }
    internal const val MAX_LINE_CHARS = 34
    internal const val MAX_CUE_CHARS = 54
    private const val MULTI_SENTENCE_SPLIT_THRESHOLD = 40
    private const val MIN_READABLE_CUE_MS = 900L
    private const val TARGET_MS_PER_CHAR = 58L
    private const val BASE_READ_OVERHEAD_MS = 360L
    private const val MAX_READABLE_FLOOR_MS = 3_200L
    private const val MAX_SINGLE_CUE_DURATION_MS = 5_800L
    private val WEAK_LINE_END_WORDS = setOf(
        "a", "an", "the", "to", "of", "in", "on", "at", "for", "with", "from", "by", "as",
        "is", "are", "was", "were", "be", "my", "your", "his", "her", "our", "their", "its",
        "this", "that", "and", "or", "but", "if", "so", "i", "we", "he", "she", "they", "you"
    )
    private val CLAUSE_STARTER_WORDS = setOf(
        "and", "but", "or", "so", "because", "when", "while", "if", "that", "then",
        "before", "after", "until", "though", "although", "since", "yet", "who", "where",
        "unless", "once"
    )
    private val ABBREVIATION_ENDINGS = setOf(
        "mr.", "mrs.", "ms.", "dr.", "st.", "jr.", "sr.", "prof.", "vs.", "etc."
    )
    const val DEFAULT_CC_POS_X = 0.50f
    const val DEFAULT_CC_POS_Y = 0.78f
    const val MIN_CC_POS_Y = 0.08f
    const val MAX_CC_POS_Y = 0.98f
    const val DEFAULT_CC_TEXT_SCALE = 1.00f
    const val MIN_CC_TEXT_SCALE = 0.65f
    const val MAX_CC_TEXT_SCALE = 2.00f
    const val BASE_CC_FONT_SP = 14.5f
    const val BASE_CC_LINE_HEIGHT_RATIO = 1.31f

    fun clampCcPosition(x: Float, y: Float): Pair<Float, Float> {
        val safeX = if (x.isFinite()) x.coerceIn(0.06f, 0.94f) else DEFAULT_CC_POS_X
        val safeY = if (y.isFinite()) y.coerceIn(MIN_CC_POS_Y, MAX_CC_POS_Y) else DEFAULT_CC_POS_Y
        return safeX to safeY
    }

    fun clampCcTextScale(scale: Float): Float {
        return if (scale.isFinite() && scale > 0f) {
            scale.coerceIn(MIN_CC_TEXT_SCALE, MAX_CC_TEXT_SCALE)
        } else {
            DEFAULT_CC_TEXT_SCALE
        }
    }

    fun ccTextScaleFromLegacySize(size: CcTextSize): Float = when (size) {
        CcTextSize.SMALL -> 0.86f
        CcTextSize.MEDIUM -> DEFAULT_CC_TEXT_SCALE
        CcTextSize.LARGE -> 1.17f
    }

    fun nearestCcTextSize(scale: Float): CcTextSize {
        val safe = clampCcTextScale(scale)
        return when {
            safe < 0.92f -> CcTextSize.SMALL
            safe > 1.10f -> CcTextSize.LARGE
            else -> CcTextSize.MEDIUM
        }
    }

    fun computeCcFontMetrics(scale: Float): Pair<Float, Float> {
        val fontSp = BASE_CC_FONT_SP * clampCcTextScale(scale)
        val lineHeightSp = fontSp * BASE_CC_LINE_HEIGHT_RATIO
        return fontSp to lineHeightSp
    }

    fun snapCcAxis(rawValue: Float, target: Float, threshold: Float = 0.028f): Pair<Float, Boolean> {
        if (!rawValue.isFinite()) return target to true
        return if (kotlin.math.abs(rawValue - target) <= threshold) {
            target to true
        } else {
            rawValue to false
        }
    }

    fun snapCcScaleWithDetent(
        rawScale: Float,
        target: Float = DEFAULT_CC_TEXT_SCALE,
        threshold: Float = 0.032f
    ): Pair<Float, Boolean> {
        val clamped = clampCcTextScale(rawScale)
        return if (kotlin.math.abs(clamped - target) <= threshold) {
            target to true
        } else {
            clamped to false
        }
    }

    private val TRANSIENT_HTTP_STATUS_REGEX = Regex("\\b(?:429|500|502|503|504)\\b")
    private val NON_TRANSIENT_HTTP_STATUS_REGEX = Regex("\\b(?:400|401|403)\\b")
    private val HTTP_401_REGEX = Regex("\\b401\\b")
    private val TRANSIENT_SERVER_ERROR_PHRASES = listOf(
        "unavailable",
        "overloaded",
        "high demand",
        "resource exhausted",
        "resource_exhausted",
        "quota",
        "rate limit",
        "too many requests",
        "deadline exceeded",
        "internal",
        "timeout",
        "timed out",
        "connection",
        "socket",
        "broken pipe",
        "reset",
        "something unexpected happened"
    )
    private val VTT_TIMING_REGEX = Regex(
        """^\s*(?:(\d+):)?(\d{1,2}):(\d{2})(?:[.,](\d{1,3}))?\s*-->\s*(?:(\d+):)?(\d{1,2}):(\d{2})(?:[.,](\d{1,3}))?"""
    )
    private val DETECTED_LANG_JSON_REGEX = Regex(""""detectedLanguage"\s*:\s*"([^"]+)"""")
    private val HTML_TAG_REGEX = Regex("</?[a-zA-Z][^>]{0,28}>")
    private val ASS_OVERRIDE_TAG_REGEX = Regex("""\{\\[^}]{1,80}\}""")
    private val LEADING_TIMESTAMP_REGEX = Regex(
        """^(?:\[|\()?\d{1,2}:\d{2}(?::\d{2})?(?:[.,]\d{1,3})?(?:\]|\))?\s*[-–—:]?\s*"""
    )
    private val GENERIC_SPEAKER_LABEL_REGEX = Regex(
        """^(?:speaker\s*\d+|person\s*\d+|man|woman|male|female|voice\s*\d*|narrator|host)\s*:\s*""",
        RegexOption.IGNORE_CASE
    )
    private val INLINE_NON_SPEECH_REGEX = Regex(
        """(?:\[(?:music|bgm|background\s+music|silence|applause|laughter|laughs|laughing|sighs?|crying|sobbing|gasps?|cheering|inaudible|crosstalk|sound\s+effects?|sfx|footsteps|door\s+\w+|phone\s+\w+|no\s+speech)\]|\((?:music|bgm|background\s+music|silence|applause|laughter|laughs|laughing|sighs?|crying|sobbing|gasps?|cheering|inaudible|crosstalk|sound\s+effects?|sfx|no\s+speech)\))""",
        RegexOption.IGNORE_CASE
    )
    private val PURE_NON_SPEECH_LINE_REGEX = Regex(
        """^(?:\[[^\]]+\]|\([^)]+\)|\*[^*]+\*|[♪♫\s.,!?…\-–—]+)$"""
    )
    private val WHISPER_HALLUCINATION_CUE_REGEX = Regex(
        """(?:(?:english\s+)?(?:subtitles?|captions?|translations?)\s+(?:and\s+timing\s+)?(?:by|brought\s+to\s+you|provided\s+by|courtesy|are\s+available\s+in)\b|^(?:translated|transcribed|subtitled|timing|synced?)(?:\s+and\s+\w+)?\s+by\b|\b(?:viki(?:\.com)?|amara\.org|figaro\s+cuisine|hua\s+chenyu|cdramabase|tomb\s+riders\s+team|king'?s\s+beloved\s+volunteer|xiaozhanlovejianguo|nougat1005|mbc\s+news|kbs\s+news|sbs\s+news)\b|中剧独播|中文字幕小组|字幕组|译制|^(?:natural,\s+idiomatic\s+)?english\s+(?:closed\s+captions?|subtitles?)(?:\s+for\b.*)?$|^translator'?s\s+note[.!:\s]*$|^(?:thank\s+you|thanks)(?:\s+very\s+much)?\s+for\s+watching[.!~,\s]*$|(?:thank\s+you|thanks)(?:\s+very\s+much)?\s+for\s+watching\b.*(?:next\s+video|next\s+time|until\s+the\s+end|subscribe|like)|^(?:please\s+)?(?:like|subscribe|comment)(?:\s*(?:,|and)\s*(?:like|subscribe|comment|share))+)""",
        RegexOption.IGNORE_CASE
    )
    private val PIRATE_AD_BUMPER_CUE_REGEX = Regex(
        """(?:\b(?:sos|soso)\d{3,6}\b|\b(?:get|donate|access|check|obtain|find|visit|follow|collect|acquire|scan|add)\s+(?:the\s+)?(?:latest|newest)\s+(?:(?:and|free|fan|online|internet|transfer|translation|anti-?block|year-over-the-wall|\d+-wall|wall|no-?wall|unbreakable|cross-?border|three-?channel|three-?stor(?:ey|y|ied)|most\s+powerful|permanent|backup|official|mirror|direct|working|new|real)\b[\s,/-]*){0,5}address\b|\b(?:the\s+)?(?:latest|newest)[\s,]+(?:(?:and|free|fan|online|internet|transfer|translation|anti-?block|year-over-the-wall|\d+-wall|wall|no-?wall|unbreakable|cross-?border|three-?channel|three-?stor(?:ey|y|ied)|most\s+powerful|permanent|backup)\b[\s,/-]*){1,5}address\b|\b(?:without\s+(?:turning\s+over|climbing|crossing|bypassing|jumping)\s+the\s+wall|latest\s+(?:place|way|link|site|address)\s+to\s+turn(?:\s+over)?\s+the\s+wall)\b|\bshort\s+(?:drama|film)s?\s+of\s+(?:the\s+)?(?:kingdom|yellow\s+(?:fruit|fire))\b)""",
        RegexOption.IGNORE_CASE
    )
    private val UPSTREAM_BRAND_AD_BUMPER_REGEX: Regex? by lazy {
        val stem = AuraSecurityGuard.resolveUpstreamBrandStem()
        if (stem.length < 6) return@lazy null
        val spaced = stem.chunked(5).joinToString("\\s*")
        val prefix = Regex.escape(stem)
        val fuzzy = "(?:$prefix|$spaced)"
        Regex(
            """\b(?:${prefix}duan(?:ju)?|${fuzzy}(?:'s|\s+ai)?\s*(?:short\s*(?:drama|film|tv|play|video|term|clip)s?|duanju|official\s*(?:site|website|address)|secret\s*edition|version|edition|address)|(?:latest|newest)\s+(?:version|edition|three-?storied\s+secret|(?:free|online|internet|transfer)\s+address)\s+(?:of|for)\s+${fuzzy}|(?:get|obtain|find|acquire)\s+(?:the\s+)?address\s+of\s+${fuzzy})\b""",
            RegexOption.IGNORE_CASE
        )
    }

    internal fun isHallucinationOrAdBumperLine(line: String): Boolean {
        if (WHISPER_HALLUCINATION_CUE_REGEX.containsMatchIn(line)) return true
        if (PIRATE_AD_BUMPER_CUE_REGEX.containsMatchIn(line)) return true
        val brandRegex = UPSTREAM_BRAND_AD_BUMPER_REGEX
        if (brandRegex != null && brandRegex.containsMatchIn(line)) return true
        return false
    }
    private val FOREIGN_SCRIPT_CHAR_REGEX = Regex(
        """[\u2E80-\u2FDF\u3040-\u30FF\u3100-\u312F\u31A0-\u31BF\u31F0-\u31FF\u3400-\u4DBF\u4E00-\u9FFF\uAC00-\uD7AF\uF900-\uFAFF\uFF65-\uFF9F]"""
    )
    private val FOREIGN_SCRIPT_RUN_REGEX = Regex(
        """[\u2E80-\u2FDF\u3040-\u30FF\u3100-\u312F\u31A0-\u31BF\u31F0-\u31FF\u3400-\u4DBF\u4E00-\u9FFF\uAC00-\uD7AF\uF900-\uFAFF\uFF65-\uFF9F]+"""
    )
    private val FULLWIDTH_CJK_PUNCT_REGEX = Regex("""[\u3000-\u303F\uFF01-\uFF60]""")
    private val MULTI_SPACE_REGEX = Regex("""\s+""")
    private val EMPTY_BRACKETS_REGEX = Regex("""\(\s*\)|\[\s*]""")
    private val STRAY_BEFORE_TERMINAL_REGEX = Regex("""[,;:]+\s*([.!?])""")
    private val STRAY_EDGE_PUNCT_REGEX = Regex("""(?:\s+([,.;:!?])|([(\[])\s+|\s+([)\]]))""")
    private val HTTP_403_REGEX = Regex("""\b403\b""")
    private val VTT_STYLE_OR_REGION_REGEX = Regex("""^(?:STYLE|REGION)(?:\s|$)""")
    private val VTT_NOTE_BLOCK_REGEX = Regex("""^NOTE(?:\s|$)""")
    private val legacyMigrationLock = Any()

    private val subtitleSchema = Schema.obj(
        properties = mapOf(
            "detectedLanguage" to Schema.string(
                description = "Primary spoken language detected from the voice track (e.g., Mandarin Chinese, Korean, Japanese, Cantonese, Thai, Spanish, English, or Mixed)."
            ),
            "cues" to Schema.array(
                description = "Chronological English subtitle cues synced precisely to spoken utterances in this audio clip.",
                items = Schema.obj(
                    properties = mapOf(
                        "startMs" to Schema.integer(
                            description = "Start time in milliseconds from the beginning of this audio clip (0 to clip duration)."
                        ),
                        "endMs" to Schema.integer(
                            description = "End time in milliseconds from the beginning of this audio clip (must be > startMs)."
                        ),
                        "text" to Schema.string(
                            description = "Concise, natural English subtitle phrase translating a single spoken beat (ideally 3 to 8 words, max ~50 chars, 1 to 2 short lines, never multiple long sentences at once, no timestamps or non-speech tags)."
                        )
                    )
                )
            )
        )
    )

    // Shared broadcast-grade system instruction mirrored identically on Firebase AI Logic and API Key Pool models.
    private const val SUBTITLE_SYSTEM_INSTRUCTION_TEXT =
        "You are a senior Netflix and DramaBox mobile drama subtitle translator and precision audio timer. " +
            "Your job is to listen carefully to the ENTIRE voice audio track from 0 ms to the very end, accurately identify the spoken language(s), " +
            "and produce complete, frame-accurate English closed captions in JSON.\n" +
            "Strict quality rules:\n" +
            "1. Complete verbatim coverage (NEVER skip lines): Translate EVERY SINGLE spoken utterance from 0 ms through clipDurationMs—including short exclamations ('Wait!', 'No!', 'What?', 'Stop!'), rapid back-and-forth replies, whispered/emotional lines, and dialogue spoken over loud background music or sound effects. NEVER summarize, merge away, or omit any speaker's line.\n" +
            "2. Language accuracy: Detect the real spoken language from the voice track (Mandarin Chinese, Cantonese, Korean, Japanese, Thai, Spanish, Vietnamese, Hindi, Indonesian, English, or Mixed). Never guess English unless English is actually spoken.\n" +
            "3. Natural idiomatic English: Translate meaning, emotion, urgency, sarcasm, and relationships into natural conversational English. Preserve character names, titles, and pronoun continuity.\n" +
            "4. Exact video lip-sync timing: Set startMs strictly to the exact millisecond the speaker's voice starts and endMs strictly to the exact millisecond the speaker finishes that phrase (within 0..clipDurationMs). NEVER bunch timestamps near the start or end, NEVER compress/stretch timing, and NEVER drift early or late.\n" +
            "5. Crisp mobile phrasing: Keep each cue concise and easy to read (typically 3 to 9 words, under 54 characters, 1 to 2 short lines). Split multi-sentence speeches at natural spoken pauses into separate sequential cues synced to each spoken phrase. Prefer separate sequential cues for consecutive speakers; use '- ' two-line turns ONLY for simultaneous overlapping speech.\n" +
            "6. Zero hallucinations or clutter: NEVER output timestamps in text, HTML tags, generic speaker labels ('Man:', 'Woman:', 'Speaker 1:'), or sound/music descriptors ('[Music]', '(Silence)', '(Laughs)', '[Applause]', '♪'). Never invent words during pure BGM or silence; return an empty cues array ONLY if zero human speech occurs in the entire clip.\n" +
            "7. Strictly English Latin alphabet only: Every cue's text MUST be 100% translated into natural English using Latin letters only. NEVER output Chinese (Hanzi/Kanji), Japanese (Hiragana/Katakana), or Korean (Hangul) characters anywhere in text—translate names, honorifics, exclamations, and titles into English."

    private val subtitleSystemInstruction = content {
        text(SUBTITLE_SYSTEM_INSTRUCTION_TEXT)
    }

    private fun subtitleGenerationConfig(level: ThinkingLevel) = generationConfig {
        responseMimeType = "application/json"
        responseSchema = subtitleSchema
        temperature = 0.15f
        maxOutputTokens = 8192
        thinkingConfig = thinkingConfig {
            thinkingLevel = level
        }
    }

    // Lazy initialization per Firebase AI Logic contract so Firebase.ai is only evaluated on demand.
    // gemini-4-hydrogen supports ThinkingLevel.LOW/MEDIUM/HIGH (never MINIMAL); fallback uses MINIMAL.
    private val primaryModel: GenerativeModel by lazy {
        Firebase.ai.generativeModel(
            modelName = "gemini-4-hydrogen",
            generationConfig = subtitleGenerationConfig(ThinkingLevel.LOW),
            systemInstruction = subtitleSystemInstruction
        )
    }

    private val fallbackModel: GenerativeModel by lazy {
        Firebase.ai.generativeModel(
            modelName = "gemini-3.5-flash-lite",
            generationConfig = subtitleGenerationConfig(ThinkingLevel.MINIMAL),
            systemInstruction = subtitleSystemInstruction
        )
    }

    private val tertiaryModel: GenerativeModel by lazy {
        Firebase.ai.generativeModel(
            modelName = "gemini-3.8-flash",
            generationConfig = subtitleGenerationConfig(ThinkingLevel.LOW),
            systemInstruction = subtitleSystemInstruction
        )
    }

    private const val MAX_MEMORY_CACHE_ENTRIES = 96
    private const val MAX_PARTIAL_CHECKPOINTS = 16
    private val memoryCacheLock = Any()
    private val memoryCache = object : LinkedHashMap<String, EpisodeSubtitleTrack>(64, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, EpisodeSubtitleTrack>?): Boolean {
            return size > MAX_MEMORY_CACHE_ENTRIES
        }
    }
    private val localDiskIndexLock = Any()
    private val localDiskIndex: MutableSet<String> = ConcurrentHashMap.newKeySet()
    @Volatile
    private var localDiskIndexReady = false
    @Volatile
    private var localDiskIndexDirPath: String? = null
    @Volatile
    private var migrationCheckedForSession = false
    private val savesSinceLastPrune = java.util.concurrent.atomic.AtomicInteger(0)
    private val partialCheckpoints = ConcurrentHashMap<String, PartialSubtitleCheckpoint>()
    private val generationRegistryLock = Any()
    private val inFlightGenerations = ConcurrentHashMap<String, CompletableDeferred<EpisodeSubtitleTrack>>()
    private val inFlightJobs = ConcurrentHashMap<String, Job>()
    private val inFlightProgressListeners = ConcurrentHashMap<String, MutableSet<(EpisodeSubtitleTrack) -> Unit>>()
    private val inFlightLatestTracks = ConcurrentHashMap<String, EpisodeSubtitleTrack>()
    private val _foregroundActiveCount = java.util.concurrent.atomic.AtomicInteger(0)

    fun isForegroundCcActive(): Boolean = _foregroundActiveCount.get() > 0

    internal fun hasPartialCheckpoint(videoId: Int, epNum: Int): Boolean {
        val cp = partialCheckpoints[cacheKey(videoId, epNum)] ?: return false
        return cp.cuesByChunk.isNotEmpty() && cp.missingChunkIndices.isNotEmpty()
    }

    internal fun resolveTranscriptionWorkerCount(): Int {
        if (testAudioChunksOverride != null || testChunkTranscriberOverride != null) {
            return DEFAULT_PARALLEL_TRANSCRIPTION_WORKERS
        }
        return GeminiApiKeyPool.computeRecommendedChunkWorkers().coerceIn(1, 4)
    }

    private fun registerProgressListener(
        key: String,
        listener: ((EpisodeSubtitleTrack) -> Unit)?
    ) {
        if (listener == null) return
        val set = inFlightProgressListeners.getOrPut(key) { ConcurrentHashMap.newKeySet() }
        set.add(listener)
    }

    private fun unregisterProgressListener(
        key: String,
        listener: ((EpisodeSubtitleTrack) -> Unit)?
    ) {
        if (listener == null) return
        val set = inFlightProgressListeners[key] ?: return
        set.remove(listener)
        if (set.isEmpty()) {
            inFlightProgressListeners.remove(key, set)
        }
    }

    private fun dispatchInFlightProgress(
        key: String,
        track: EpisodeSubtitleTrack,
        owner: CompletableDeferred<EpisodeSubtitleTrack>? = null
    ) {
        if (owner != null && inFlightGenerations[key] !== owner) {
            return
        }
        if (track.isGenerating) {
            inFlightLatestTracks[key] = track
        } else {
            inFlightLatestTracks.remove(key)
        }
        inFlightProgressListeners[key]?.forEach { listener ->
            runCatching { listener.invoke(track) }
        }
    }

    /**
     * Cancels any active coalesced subtitle generation for `(videoId, epNum)` across both
     * foreground playback and background offline/pregen callers.
     */
    fun cancelInFlightGeneration(videoId: Int, epNum: Int, reason: String) {
        val key = cacheKey(videoId, epNum)
        val ce = CancellationException(reason)
        val (job, deferred) = synchronized(generationRegistryLock) {
            val j = inFlightJobs.remove(key)
            val d = inFlightGenerations.remove(key)
            inFlightLatestTracks.remove(key)
            j to d
        }
        job?.cancel(ce)
        deferred?.cancel(ce)
    }

    private fun putPartialCheckpoint(key: String, checkpoint: PartialSubtitleCheckpoint) {
        if (partialCheckpoints.size >= MAX_PARTIAL_CHECKPOINTS && !partialCheckpoints.containsKey(key)) {
            val iter = partialCheckpoints.keys.iterator()
            var removed = 0
            while (iter.hasNext() && partialCheckpoints.size >= MAX_PARTIAL_CHECKPOINTS && removed < 4) {
                iter.next()
                iter.remove()
                removed++
            }
        }
        partialCheckpoints[key] = checkpoint
    }

    internal fun getPartialCheckpointMissingChunks(videoId: Int, epNum: Int): Set<Int> =
        partialCheckpoints[cacheKey(videoId, epNum)]?.missingChunkIndices.orEmpty()

    internal fun putMemoryCache(key: String, track: EpisodeSubtitleTrack) {
        synchronized(memoryCacheLock) {
            memoryCache[key] = track
        }
    }

    // Test hooks allowing deterministic JVM verification without hitting live Firebase endpoints.
    internal var testChunkTranscriberOverride: (suspend (ExtractedAudioChunk) -> Pair<String, List<SubtitleCue>>)? = null
    internal var testLiveChunkTranscriberOverride: (suspend (ExtractedAudioChunk, ((String, List<SubtitleCue>) -> Unit)?) -> Pair<String, List<SubtitleCue>>)? = null
    internal var testFirebaseStreamOverride: (suspend (ExtractedAudioChunk) -> String)? = null
    internal var testPromptedWindowOverride: (suspend (ExtractedAudioChunk, Long, Long, Boolean) -> String)? = null
    internal var testAudioChunksOverride: (suspend () -> List<ExtractedAudioChunk>)? = null
    internal var testAppCheckRefreshOverride: (suspend () -> Boolean)? = null
    internal var testWavTranscodeOverride: ((ExtractedAudioChunk) -> ByteArray?)? = null

    fun cacheKey(videoId: Int, epNum: Int): String = "$videoId:$epNum"

    private fun durableSubtitleDir(context: Context): File =
        File(context.applicationContext.filesDir, ONLINE_SUBTITLE_CACHE_DIR)

    private fun legacyCacheSubtitleDir(context: Context): File =
        File(context.applicationContext.cacheDir, ONLINE_SUBTITLE_CACHE_DIR)

    /**
     * Warms up one-time legacy cache migration and the O(1) local disk subtitle index off the
     * main thread during startup so subsequent lookups incur zero unnecessary filesystem syscalls.
     */
    fun warmUpLocalCacheIndexAsync(context: Context) {
        val appCtx = context.applicationContext
        localCacheIoScope.launch {
            runCatching {
                migrateLegacyOnlineCacheIfNeeded(appCtx)
                ensureLocalDiskIndex(appCtx)
            }
        }
    }

    private fun ensureLocalDiskIndex(context: Context) {
        val dir = durableSubtitleDir(context)
        val dirPath = dir.absolutePath
        if (localDiskIndexReady && localDiskIndexDirPath == dirPath) return
        synchronized(localDiskIndexLock) {
            if (localDiskIndexReady && localDiskIndexDirPath == dirPath) return
            if (localDiskIndexDirPath != dirPath) {
                localDiskIndex.clear()
            }
            val scanned = HashSet<String>()
            if (dir.isDirectory) {
                val now = System.currentTimeMillis()
                dir.listFiles()?.forEach { file ->
                    if (!file.isFile) return@forEach
                    val name = file.name
                    if (name.endsWith(".tmp")) {
                        if (now - file.lastModified() > STALE_TMP_FILE_MAX_AGE_MS) {
                            runCatching { file.delete() }
                        }
                        return@forEach
                    }
                    if (file.length() > 12L && name.endsWith(".vtt")) {
                        val match = LOCAL_SUBTITLE_FILE_REGEX.matchEntire(name) ?: return@forEach
                        val vid = match.groupValues[1].toIntOrNull()?.takeIf { it >= 1 } ?: return@forEach
                        val ep = match.groupValues[2].toIntOrNull()?.takeIf { it in 1..5000 } ?: return@forEach
                        scanned.add(cacheKey(vid, ep))
                    }
                }
            }
            localDiskIndex.addAll(scanned)
            localDiskIndexDirPath = dirPath
            localDiskIndexReady = true
        }
    }

    /**
     * O(1) check indicating whether an episode already has local CC in memory or durable disk index.
     */
    fun hasLocalSubtitleFast(context: Context, videoId: Int, epNum: Int): Boolean {
        val key = cacheKey(videoId, epNum)
        if (loadCachedSubtitlesFromMemory(videoId, epNum) != null) return true
        val dirPath = durableSubtitleDir(context).absolutePath
        return localDiskIndexReady && localDiskIndexDirPath == dirPath && localDiskIndex.contains(key)
    }

    internal fun onlineSubtitleFileReadOnly(context: Context, videoId: Int, epNum: Int): File {
        val fileName = "${videoId}_ep${epNum}_en.vtt"
        val durable = File(durableSubtitleDir(context), fileName)
        if (durable.exists() && durable.length() > 12L) return durable
        if (!migrationCheckedForSession) {
            val legacy = File(legacyCacheSubtitleDir(context), fileName)
            if (legacy.exists() && legacy.length() > 12L) return legacy
        }
        return durable
    }

    fun onlineSubtitleFile(context: Context, videoId: Int, epNum: Int): File {
        val dir = durableSubtitleDir(context)
        if (!dir.exists()) dir.mkdirs()
        return File(dir, "${videoId}_ep${epNum}_en.vtt")
    }

    data class LocalSubtitleFileRef(
        val videoId: Int,
        val epNum: Int,
        val file: File
    )

    private val LOCAL_SUBTITLE_FILE_REGEX = Regex("^([0-9]+)_ep([0-9]+)_en\\.vtt$")

    /**
     * Lists all locally cached WebVTT subtitle files across durable filesDir (and any unmigrated
     * legacy cacheDir entries), deduplicated by (videoId, epNum) and ordered newest-first.
     */
    fun listDurableLocalSubtitles(context: Context): List<LocalSubtitleFileRef> {
        val appCtx = context.applicationContext
        val byKey = LinkedHashMap<Pair<Int, Int>, LocalSubtitleFileRef>()
        val dirs = listOf(durableSubtitleDir(appCtx), legacyCacheSubtitleDir(appCtx))
        for (dir in dirs) {
            if (!dir.isDirectory) continue
            val files = dir.listFiles { f -> f.isFile && f.length() > 12L && f.name.endsWith(".vtt") }
                ?.sortedByDescending { it.lastModified() }
                .orEmpty()
            for (file in files) {
                val match = LOCAL_SUBTITLE_FILE_REGEX.matchEntire(file.name) ?: continue
                val videoId = match.groupValues[1].toIntOrNull()?.takeIf { it >= 1 } ?: continue
                val epNum = match.groupValues[2].toIntOrNull()?.takeIf { it in 1..5000 } ?: continue
                val pair = videoId to epNum
                if (!byKey.containsKey(pair)) {
                    byKey[pair] = LocalSubtitleFileRef(videoId = videoId, epNum = epNum, file = file)
                }
            }
        }
        return byKey.values.sortedByDescending { it.file.lastModified() }
    }

    /**
     * One-time upgrade migration that clears stale pre-v3 online subtitle cache files and
     * migrates valid current files from temporary cacheDir into durable filesDir storage so
     * Android's cache cleaner never wipes generated subtitles.
     * Leaves offline downloaded episode bundles untouched.
     */
    fun migrateLegacyOnlineCacheIfNeeded(context: Context): Int = synchronized(legacyMigrationLock) {
        if (migrationCheckedForSession) return@synchronized 0
        val appCtx = context.applicationContext
        val prefs = appCtx.getSharedPreferences(CC_CACHE_MIGRATION_PREFS, Context.MODE_PRIVATE)
        val storedVersion = prefs.getInt(KEY_CC_CACHE_SCHEMA_VERSION, 1)
        val durableDir = durableSubtitleDir(appCtx)
        val legacyDir = legacyCacheSubtitleDir(appCtx)
        var removedCount = 0
        var copiedCount = 0

        fun isCurrentSchemaVtt(file: File): Boolean = runCatching {
            file.bufferedReader(Charsets.UTF_8).use { reader ->
                var matched = false
                repeat(8) {
                    val line = reader.readLine() ?: return@repeat
                    val trimmed = line.trim()
                    if (trimmed.equals("NOTE Source: $SOURCE_NOTE_MANUAL", ignoreCase = true) ||
                        trimmed.equals("NOTE EngineVersion: $CURRENT_CC_CACHE_SCHEMA_VERSION", ignoreCase = true)
                    ) {
                        matched = true
                    }
                }
                matched
            }
        }.getOrDefault(false)

        // Always migrate any leftover valid v2+ files from legacy cacheDir into durable filesDir
        if (legacyDir.isDirectory) {
            legacyDir.listFiles { f -> f.isFile && f.name.endsWith(".vtt") }?.forEach { file ->
                if (isCurrentSchemaVtt(file)) {
                    runCatching {
                        if (!durableDir.exists()) durableDir.mkdirs()
                        val target = File(durableDir, file.name)
                        if (!target.exists() || target.length() <= 12L) {
                            file.copyTo(target, overwrite = true)
                            copiedCount++
                        }
                        file.delete()
                    }
                } else if (storedVersion < CURRENT_CC_CACHE_SCHEMA_VERSION && file.delete()) {
                    removedCount++
                }
            }
            if (legacyDir.listFiles().isNullOrEmpty()) {
                runCatching { legacyDir.delete() }
            }
        }
        if (storedVersion < CURRENT_CC_CACHE_SCHEMA_VERSION && durableDir.isDirectory) {
            durableDir.listFiles { f -> f.isFile && f.name.endsWith(".vtt") }?.forEach { file ->
                if (!isCurrentSchemaVtt(file) && file.delete()) {
                    removedCount++
                }
            }
        }
        if (removedCount > 0 || copiedCount > 0) {
            if (removedCount > 0) {
                synchronized(memoryCacheLock) {
                    val iter = memoryCache.entries.iterator()
                    while (iter.hasNext()) {
                        if (!iter.next().value.isFromOfflineBundle) iter.remove()
                    }
                }
                partialCheckpoints.clear()
            }
            localDiskIndexReady = false
        }
        if (storedVersion < CURRENT_CC_CACHE_SCHEMA_VERSION) {
            prefs.edit().putInt(KEY_CC_CACHE_SCHEMA_VERSION, CURRENT_CC_CACHE_SCHEMA_VERSION).apply()
        }
        migrationCheckedForSession = true
        removedCount
    }

    fun offlineSubtitleFile(offlineEpisodeDir: File): File =
        File(offlineEpisodeDir, OFFLINE_SUBTITLE_FILENAME)

    /**
     * O(1) non-blocking memory-only lookup safe to invoke on the main thread.
     * Refreshes LRU recency on every hit.
     */
    fun loadCachedSubtitlesFromMemory(
        videoId: Int,
        epNum: Int,
        requireOfflineBacked: Boolean = false
    ): EpisodeSubtitleTrack? {
        val mem = synchronized(memoryCacheLock) {
            memoryCache[cacheKey(videoId, epNum)]
        } ?: return null
        if (mem.cues.isEmpty() || mem.isGenerating || mem.isPartial) return null
        if (requireOfflineBacked && !mem.isFromOfflineBundle) return null
        return mem
    }

    /**
     * Loads the best locally persisted WebVTT track (checking offline episode folder first,
     * then durable online subtitle cache via O(1) index + fast-path v2 VTT reader, then memory).
     * Automatically updates disk LRU recency on hit and self-heals corrupted online VTT files.
     */
    fun loadCachedSubtitles(
        context: Context,
        videoId: Int,
        epNum: Int,
        offlineEpisodeDir: File? = null
    ): EpisodeSubtitleTrack? {
        val key = cacheKey(videoId, epNum)
        val mem = synchronized(memoryCacheLock) { memoryCache[key] }
        // Always prioritize offline bundle when an offlineEpisodeDir is supplied and mem is not already offline-backed
        if (mem != null && mem.cues.isNotEmpty() && !mem.isGenerating && !mem.isPartial &&
            (offlineEpisodeDir == null || mem.isFromOfflineBundle)
        ) {
            return mem
        }
        ensureLocalDiskIndex(context)
        val offlineFile = offlineEpisodeDir?.let { offlineSubtitleFile(it) }
        val onlineFile = onlineSubtitleFileReadOnly(context, videoId, epNum)
        val onlineIsManualOverride = if (offlineFile != null && onlineFile.isFile) {
            readSubtitleFileSourceNote(onlineFile) == SOURCE_NOTE_MANUAL &&
                (!offlineFile.isFile || readSubtitleFileSourceNote(offlineFile) != SOURCE_NOTE_MANUAL)
        } else {
            false
        }
        val candidates = buildList {
            if (onlineIsManualOverride) {
                add(Triple(onlineFile, "Imported", offlineEpisodeDir != null))
            }
            if (offlineFile != null) {
                add(Triple(offlineFile, "Offline CC", true))
            }
            if (!onlineIsManualOverride) {
                val shouldProbeOnline = !migrationCheckedForSession || localDiskIndex.contains(key)
                if (shouldProbeOnline) {
                    add(Triple(onlineFile, "Cached CC", false))
                }
            }
        }
        val nowMs = System.currentTimeMillis()
        for ((file, label, isOffline) in candidates) {
            if (!file.exists() || !file.isFile) {
                if (!isOffline) localDiskIndex.remove(key)
                continue
            }
            if (file.length() <= 12L) {
                if (!isOffline) {
                    runCatching { file.delete() }
                    localDiskIndex.remove(key)
                }
                continue
            }
            val parsed = runCatching { parseLocalCachedWebVtt(file.readText(Charsets.UTF_8)) }.getOrNull()
            if (parsed != null && parsed.second.isNotEmpty()) {
                val note = readSubtitleFileSourceNote(file)
                if (note != SOURCE_NOTE_MANUAL && note != SOURCE_NOTE_CLOUD_CURATED) {
                    val packTrack = loadFromCuratedR2PackZip(context, videoId, epNum)
                    if (packTrack != null) {
                        val upgradedTrack = if (isOffline && !packTrack.isFromOfflineBundle) {
                            packTrack.copy(isFromOfflineBundle = true)
                        } else {
                            packTrack
                        }
                        putMemoryCache(key, upgradedTrack)
                        return upgradedTrack
                    }
                }
                // Touch disk LRU recency (throttled to 1h) so frequently re-watched episodes stay protected
                if (!isOffline && nowMs - file.lastModified() > DISK_LRU_TOUCH_INTERVAL_MS) {
                    runCatching { file.setLastModified(nowMs) }
                }
                val track = EpisodeSubtitleTrack(
                    videoId = videoId,
                    epNum = epNum,
                    detectedLanguage = parsed.first,
                    cues = parsed.second,
                    isGenerating = false,
                    isPartial = false,
                    sourceLabel = label,
                    isFromOfflineBundle = isOffline
                )
                putMemoryCache(key, track)
                return track
            } else if (!isOffline) {
                // Self-heal corrupted or truncated local VTT so fallback to Firebase/AI succeeds immediately
                runCatching { file.delete() }
                localDiskIndex.remove(key)
            }
        }
        return if (mem != null && mem.cues.isNotEmpty() && !mem.isGenerating && !mem.isPartial) {
            mem
        } else {
            val packTrack = loadFromCuratedR2PackZip(context, videoId, epNum)
            if (packTrack != null) {
                putMemoryCache(key, packTrack)
            }
            packTrack
        }
    }

    internal fun readSubtitleFileSourceNote(file: File): String {
        if (!file.exists() || !file.isFile) return ""
        return runCatching {
            file.bufferedReader(Charsets.UTF_8).use { reader ->
                repeat(8) {
                    val line = reader.readLine() ?: return@runCatching ""
                    val trimmed = line.trim()
                    if (trimmed.isEmpty() && it > 0) return@runCatching ""
                    if (trimmed.startsWith("NOTE Source:", ignoreCase = true)) {
                        return@runCatching trimmed.substringAfter(':').trim().lowercase(Locale.ROOT)
                    }
                }
                ""
            }
        }.getOrDefault("")
    }

    internal fun readLocalSubtitleSourceNote(
        context: Context,
        videoId: Int,
        epNum: Int,
        offlineEpisodeDir: File? = null
    ): String {
        val candidateFiles = listOfNotNull(
            offlineEpisodeDir?.let { offlineSubtitleFile(it) }?.takeIf { it.exists() && it.isFile },
            onlineSubtitleFileReadOnly(context, videoId, epNum).takeIf { it.exists() && it.isFile }
        )
        for (file in candidateFiles) {
            val note = readSubtitleFileSourceNote(file)
            if (note.isNotEmpty()) return note
        }
        return ""
    }

    internal fun isManuallyImportedLocalSubtitle(
        context: Context,
        videoId: Int,
        epNum: Int,
        offlineEpisodeDir: File? = null
    ): Boolean {
        val offlineNote = offlineEpisodeDir?.let { readSubtitleFileSourceNote(offlineSubtitleFile(it)) }.orEmpty()
        if (offlineNote == SOURCE_NOTE_MANUAL) return true
        val onlineNote = readSubtitleFileSourceNote(onlineSubtitleFileReadOnly(context, videoId, epNum))
        return onlineNote == SOURCE_NOTE_MANUAL
    }

    internal fun manualSubtitleLastModifiedMs(
        context: Context,
        videoId: Int,
        epNum: Int,
        offlineEpisodeDir: File? = null
    ): Long {
        var latest = 0L
        offlineEpisodeDir?.let { dir ->
            val f = offlineSubtitleFile(dir)
            if (readSubtitleFileSourceNote(f) == SOURCE_NOTE_MANUAL) {
                latest = maxOf(latest, f.lastModified())
            }
        }
        val online = onlineSubtitleFileReadOnly(context, videoId, epNum)
        if (readSubtitleFileSourceNote(online) == SOURCE_NOTE_MANUAL) {
            latest = maxOf(latest, online.lastModified())
        }
        return latest
    }

    internal fun shouldPreserveManualSubtitleAfterGeneration(
        isCompleteTrack: Boolean,
        forceRegenerate: Boolean,
        isManualOnDisk: Boolean,
        manualLastModifiedMs: Long,
        generationStartMs: Long
    ): Boolean {
        if (!isCompleteTrack || !isManualOnDisk) return false
        if (!forceRegenerate) return true
        return manualLastModifiedMs >= generationStartMs
    }

    fun saveSubtitlesToFile(
        file: File,
        detectedLanguage: String,
        cues: List<SubtitleCue>,
        sourceNote: String = "",
        verifiedV2: Boolean = false
    ): Boolean {
        if (cues.isEmpty()) return false
        val parent = file.parentFile ?: return false
        val tmp = File(parent, "${file.name}.${System.nanoTime()}.tmp")
        return try {
            if (!parent.exists()) parent.mkdirs()
            val vtt = formatWebVtt(detectedLanguage, cues, sourceNote = sourceNote, verifiedV2 = verifiedV2)
            tmp.writeText(vtt, Charsets.UTF_8)
            val saved = if (tmp.renameTo(file)) {
                true
            } else {
                // Keep existing file intact while copying over it instead of deleting first
                tmp.copyTo(file, overwrite = true)
                file.exists() && file.length() > 0L
            }
            if (saved && parent.name == ONLINE_SUBTITLE_CACHE_DIR) {
                LOCAL_SUBTITLE_FILE_REGEX.matchEntire(file.name)?.let { match ->
                    val vid = match.groupValues[1].toIntOrNull()
                    val ep = match.groupValues[2].toIntOrNull()
                    if (vid != null && ep != null) {
                        synchronized(localDiskIndexLock) {
                            if (localDiskIndexDirPath.isNullOrEmpty() || localDiskIndexDirPath == parent.absolutePath) {
                                localDiskIndexDirPath = parent.absolutePath
                                localDiskIndex.add(cacheKey(vid, ep))
                            }
                        }
                    }
                }
            }
            saved
        } catch (_: Exception) {
            false
        } finally {
            if (tmp.exists()) runCatching { tmp.delete() }
        }
    }

    /**
     * Copies any existing cached online CC into an offline episode folder immediately,
     * returning true if a valid WebVTT file is now stored alongside the offline media.
     */
    fun copyCachedSubtitleToOfflineDir(
        context: Context,
        videoId: Int,
        epNum: Int,
        offlineEpisodeDir: File,
        overwriteNonManual: Boolean = false
    ): Boolean {
        val offlineFile = offlineSubtitleFile(offlineEpisodeDir)
        if (offlineFile.exists() && offlineFile.length() > 12L) {
            if (!overwriteNonManual) return true
            if (readSubtitleFileSourceNote(offlineFile) == SOURCE_NOTE_MANUAL) return true
        }
        val onlineFile = onlineSubtitleFileReadOnly(context, videoId, epNum)
        if (onlineFile.exists() && onlineFile.length() > 12L) {
            val tmpFile = File(offlineEpisodeDir, "${offlineFile.name}.tmp")
            return try {
                offlineEpisodeDir.mkdirs()
                onlineFile.copyTo(tmpFile, overwrite = true)
                if (tmpFile.length() <= 12L) return false
                if (!tmpFile.renameTo(offlineFile)) {
                    tmpFile.copyTo(offlineFile, overwrite = true)
                }
                evictFromMemory(videoId, epNum)
                true
            } catch (_: Throwable) {
                false
            } finally {
                if (tmpFile.exists()) runCatching { tmpFile.delete() }
            }
        }
        val packTrack = loadFromCuratedR2PackZip(context, videoId, epNum)
        if (packTrack != null && packTrack.cues.isNotEmpty()) {
            val saved = saveSubtitlesToFile(
                file = offlineFile,
                detectedLanguage = packTrack.detectedLanguage,
                cues = packTrack.cues,
                sourceNote = SOURCE_NOTE_CLOUD_CURATED
            )
            if (saved) evictFromMemory(videoId, epNum)
            return saved
        }
        return false
    }

    /**
     * Generates real synced English CC directly from the episode's voice audio track,
     * emitting progressive updates as each audio pass completes so captions appear quickly
     * during playback while remaining tightly synchronized across short and long episodes.
     */
    suspend fun generateEpisodeSubtitles(
        context: Context,
        videoId: Int,
        epNum: Int,
        mediaUrl: String,
        headers: Map<String, String> = emptyMap(),
        offlineEpisodeDir: File? = null,
        forceRegenerate: Boolean = false,
        retryMissingOnly: Boolean = false,
        isForegroundPriority: Boolean = false,
        allowAiGeneration: Boolean = true,
        onProgress: ((EpisodeSubtitleTrack) -> Unit)? = null
    ): EpisodeSubtitleTrack = withContext(Dispatchers.IO) {
        val key = cacheKey(videoId, epNum)
        if (isForegroundPriority) {
            _foregroundActiveCount.incrementAndGet()
            OfflineMediaPipeline.notifySchedulerStateChanged()
        }
        try {
        val checkpointToReuse = if (retryMissingOnly) partialCheckpoints[key] else null
        if (forceRegenerate && !retryMissingOnly) {
            partialCheckpoints.remove(key)
            BuiltInSubtitleDetector.clearVerdictForForceRegenerate(context, videoId, epNum)
        }
        if (!forceRegenerate && checkpointToReuse == null) {
            val cached = loadCachedSubtitles(context, videoId, epNum, offlineEpisodeDir)
            if (cached != null && cached.cues.isNotEmpty()) {
                val returnedTrack = if (offlineEpisodeDir != null) {
                    val copied = copyCachedSubtitleToOfflineDir(context, videoId, epNum, offlineEpisodeDir)
                    val savedOffline = copied || saveSubtitlesToFile(
                        offlineSubtitleFile(offlineEpisodeDir),
                        cached.detectedLanguage,
                        cached.cues
                    )
                    if (savedOffline && !cached.isFromOfflineBundle) {
                        cached.copy(isFromOfflineBundle = true).also { putMemoryCache(key, it) }
                    } else {
                        cached
                    }
                } else {
                    cached
                }
                val isFromCuratedPack = returnedTrack.sourceLabel == "Curated CC"
                if (testChunkTranscriberOverride == null && !isFromCuratedPack) {
                    CloudSubtitleRepository.tryBackupExistingLocalIfPersonalAsync(
                        context = context,
                        videoId = videoId,
                        epNum = epNum,
                        detectedLanguage = returnedTrack.detectedLanguage,
                        cues = returnedTrack.cues
                    )
                }
                onProgress?.invoke(returnedTrack)
                return@withContext returnedTrack
            }
            // Personal Edition only: check shared Cloud CC cache (~150ms) BEFORE running
            // the slower (~6.5s) remote video frame OCR probe so verified shared captions win
            // immediately and never get blocked by a watermark false positive.
            if (testChunkTranscriberOverride == null && CloudSubtitleRepository.isCloudCcEnabledForCurrentEdition()) {
                val cloudTrack = CloudSubtitleRepository.tryDownloadIfPersonal(
                    context = context,
                    videoId = videoId,
                    epNum = epNum,
                    offlineEpisodeDir = offlineEpisodeDir
                )
                if (cloudTrack != null && cloudTrack.cues.isNotEmpty()) {
                    putMemoryCache(key, cloudTrack)
                    onProgress?.invoke(cloudTrack)
                    return@withContext cloudTrack
                }
            }
            if (allowAiGeneration && (testChunkTranscriberOverride == null || BuiltInSubtitleDetector.testDetectorOverride != null)) {
                val hasBuiltIn = BuiltInSubtitleDetector.detectOrGetCached(
                    context = context,
                    videoId = videoId,
                    epNum = epNum,
                    mediaUrl = mediaUrl,
                    headers = headers,
                    offlineEpisodeDir = offlineEpisodeDir
                )
                if (hasBuiltIn == true) {
                    val builtInTrack = EpisodeSubtitleTrack(
                        videoId = videoId,
                        epNum = epNum,
                        detectedLanguage = "English (On-video)",
                        isGenerating = false,
                        isPartial = false,
                        sourceLabel = "On-video English CC",
                        hasBuiltInEnglishCc = true
                    )
                    onProgress?.invoke(builtInTrack)
                    return@withContext builtInTrack
                }
            }
        }
        if (!allowAiGeneration) {
            val noAiTrack = EpisodeSubtitleTrack(
                videoId = videoId,
                epNum = epNum,
                isGenerating = false,
                isPartial = false,
                sourceLabel = "Curated CC Only"
            )
            onProgress?.invoke(noAiTrack)
            return@withContext noAiTrack
        }

        // Coalesce concurrent requests for the same episode (e.g. online playback + offline download)
        // so we never run duplicate audio extraction or duplicate Gemini voice transcription calls.
        val currentJob = currentCoroutineContext()[Job]
        val ownedDeferred: CompletableDeferred<EpisodeSubtitleTrack>
        if (forceRegenerate || retryMissingOnly) {
            // Cancel any stale in-flight transcription for the same episode so forced regeneration
            // or missing-chunk retry never runs concurrently with an old worker and double-spends quota.
            val candidate = CompletableDeferred<EpisodeSubtitleTrack>()
            val (prevJob, prevDeferred) = synchronized(generationRegistryLock) {
                val pj = inFlightJobs.remove(key)
                val pd = inFlightGenerations.remove(key)
                inFlightLatestTracks.remove(key)
                inFlightGenerations[key] = candidate
                if (currentJob != null) {
                    inFlightJobs[key] = currentJob
                }
                pj to pd
            }
            val supersedeCe = CancellationException("Superseded by forced subtitle regeneration")
            prevJob?.cancel(supersedeCe)
            prevDeferred?.cancel(supersedeCe)
            ownedDeferred = candidate
        } else {
            while (true) {
                currentCoroutineContext().ensureActive()
                val candidate = CompletableDeferred<EpisodeSubtitleTrack>()
                val existing = synchronized(generationRegistryLock) {
                    val prev = inFlightGenerations.putIfAbsent(key, candidate)
                    if (prev == null && currentJob != null) {
                        inFlightJobs[key] = currentJob
                    }
                    prev
                }
                if (existing == null) {
                    ownedDeferred = candidate
                    break
                }
                val latestLive = inFlightLatestTracks[key]
                onProgress?.invoke(
                    latestLive ?: EpisodeSubtitleTrack(
                        videoId = videoId,
                        epNum = epNum,
                        isGenerating = true,
                        isPartial = true,
                        sourceLabel = "Syncing voice CC..."
                    )
                )
                registerProgressListener(key, onProgress)
                val sharedResult = try {
                    existing.await()
                } catch (_: CancellationException) {
                    currentCoroutineContext().ensureActive()
                    null
                } catch (_: Throwable) {
                    null
                } finally {
                    unregisterProgressListener(key, onProgress)
                }
                if (sharedResult != null) {
                    if (offlineEpisodeDir != null && sharedResult.cues.isNotEmpty() && !sharedResult.isPartial) {
                        val copied = copyCachedSubtitleToOfflineDir(context, videoId, epNum, offlineEpisodeDir) ||
                            saveSubtitlesToFile(offlineSubtitleFile(offlineEpisodeDir), sharedResult.detectedLanguage, sharedResult.cues)
                        val offlineTrack = if (copied) sharedResult.copy(isFromOfflineBundle = true) else sharedResult
                        onProgress?.invoke(offlineTrack)
                        return@withContext offlineTrack
                    }
                    onProgress?.invoke(sharedResult)
                    return@withContext sharedResult
                }
                // Prior owner was cancelled; prefer real cached captions (local/imported/Cloud CC)
                // before falling back to a cached built-in English CC verdict.
                val cachedAfterAbort = loadCachedSubtitles(context, videoId, epNum, offlineEpisodeDir)
                if (cachedAfterAbort != null && cachedAfterAbort.cues.isNotEmpty()) {
                    if (offlineEpisodeDir != null) {
                        copyCachedSubtitleToOfflineDir(context, videoId, epNum, offlineEpisodeDir)
                    }
                    onProgress?.invoke(cachedAfterAbort)
                    return@withContext cachedAfterAbort
                }
                if (!forceRegenerate && BuiltInSubtitleDetector.getCachedVerdict(context, videoId, epNum) == true) {
                    val builtInTrack = EpisodeSubtitleTrack(
                        videoId = videoId,
                        epNum = epNum,
                        detectedLanguage = "English (On-video)",
                        isGenerating = false,
                        isPartial = false,
                        sourceLabel = "On-video English CC",
                        hasBuiltInEnglishCc = true
                    )
                    onProgress?.invoke(builtInTrack)
                    return@withContext builtInTrack
                }
            }
        }

        registerProgressListener(key, onProgress)
        val generationStartMs = System.currentTimeMillis()
        try {
        val initialState = EpisodeSubtitleTrack(
            videoId = videoId,
            epNum = epNum,
            isGenerating = true,
            isPartial = true,
            sourceLabel = "Analyzing voice..."
        )
        dispatchInFlightProgress(key, initialState, ownedDeferred)

        val stateLock = Any()
        val cuesByChunk = TreeMap<Int, List<SubtitleCue>>()
        val completedChunkIndices = hashSetOf<Int>()
        val languageCounts = LinkedHashMap<String, Int>()
        val failedChunkIndices = linkedSetOf<Int>()
        val pendingSeededMissing = linkedSetOf<Int>()
        val dispatchedChunkIndices = linkedSetOf<Int>()
        val extractorDroppedChunkIndices = linkedSetOf<Int>()
        val seededChunkIndices = if (checkpointToReuse != null) {
            checkpointToReuse.cuesByChunk.keys.toSet()
        } else {
            emptySet()
        }
        var extractedChunkCount = 0
        var maxKnownTotalChunks = 0
        var lastChunkError: String? = null
        var latestContextSnippet = ""
        if (checkpointToReuse != null) {
            cuesByChunk.putAll(checkpointToReuse.cuesByChunk)
            completedChunkIndices.addAll(seededChunkIndices)
            languageCounts.putAll(checkpointToReuse.languageCounts)
            pendingSeededMissing.addAll(checkpointToReuse.missingChunkIndices)
            maxKnownTotalChunks = maxOf(checkpointToReuse.totalChunks, completedChunkIndices.size)
            latestContextSnippet = cuesByChunk.values.lastOrNull()
                ?.takeLast(2)
                ?.joinToString(" | ") { it.text.replace('\n', ' ') }
                ?.take(160)
                .orEmpty()
        }

        fun snapshotMergedCuesLocked(): List<SubtitleCue> {
            val all = ArrayList<SubtitleCue>(cuesByChunk.size * 10)
            cuesByChunk.values.forEach { all.addAll(it) }
            return sanitizeAndSortCues(all)
        }

        fun snapshotCompletedCuesByChunkLocked(): Map<Int, List<SubtitleCue>> {
            val out = LinkedHashMap<Int, List<SubtitleCue>>(completedChunkIndices.size)
            for ((idx, list) in cuesByChunk) {
                if (idx in completedChunkIndices) {
                    out[idx] = list.toList()
                }
            }
            return out
        }

        fun publishProgressSnapshot(isGeneratingNow: Boolean, liveLangFallback: String = "") {
            val partialTrack = synchronized(stateLock) {
                val mergedNow = snapshotMergedCuesLocked()
                val dominantLang = selectDominantLanguage(languageCounts).ifBlank { liveLangFallback }
                val completedNow = completedChunkIndices.size
                EpisodeSubtitleTrack(
                    videoId = videoId,
                    epNum = epNum,
                    detectedLanguage = dominantLang,
                    cues = mergedNow,
                    isGenerating = isGeneratingNow,
                    isPartial = isGeneratingNow,
                    completedChunks = completedNow,
                    totalChunks = maxOf(maxKnownTotalChunks, completedNow),
                    sourceLabel = if (dominantLang.isNotBlank()) "Auto ($dominantLang)" else "Auto English CC"
                )
            }
            dispatchInFlightProgress(key, partialTrack, ownedDeferred)
        }

        fun recordChunkCompletion(chunk: ExtractedAudioChunk, lang: String, chunkCues: List<SubtitleCue>) {
            synchronized(stateLock) {
                if (lang.isNotBlank() &&
                    !lang.equals("Unknown", ignoreCase = true) &&
                    !lang.equals("None", ignoreCase = true)
                ) {
                    val normalizedLang = normalizeLanguageName(lang)
                    languageCounts[normalizedLang] = (languageCounts[normalizedLang] ?: 0) + 1
                }
                cuesByChunk[chunk.index] = chunkCues
                completedChunkIndices.add(chunk.index)
                failedChunkIndices.remove(chunk.index)
                pendingSeededMissing.remove(chunk.index)
                extractorDroppedChunkIndices.remove(chunk.index)
                if (chunkCues.isNotEmpty()) {
                    latestContextSnippet = chunkCues
                        .takeLast(2)
                        .joinToString(" | ") { it.text.replace('\n', ' ') }
                        .take(160)
                }
                maxKnownTotalChunks = maxOf(maxKnownTotalChunks, chunk.totalChunks, chunk.index + 1)
            }
            publishProgressSnapshot(isGeneratingNow = true)
        }

        GeminiApiKeyPool.initialize(context)
        var extractionIncomplete = false
        try {
            coroutineScope {
                    val chunkChannel = Channel<ExtractedAudioChunk>(capacity = 2)
                    var extractionError: Throwable? = null

                    // Producer extracts upcoming audio chunks in parallel while AI transcribes earlier chunks
                    val producerJob: Job = launch {
                        try {
                            val chunkOverride = testAudioChunksOverride
                            val totalExtracted = if (chunkOverride != null) {
                                val chunks = chunkOverride()
                                chunks.forEach { chunk ->
                                    currentCoroutineContext().ensureActive()
                                    synchronized(stateLock) {
                                        maxKnownTotalChunks = maxOf(maxKnownTotalChunks, chunk.totalChunks, chunk.index + 1)
                                    }
                                    chunkChannel.send(chunk)
                                }
                                chunks.size
                            } else {
                                EpisodeAudioExtractor.extractChunks(
                                    context = context,
                                    mediaUrl = mediaUrl,
                                    headers = headers,
                                    onExtractionIncomplete = { reason, droppedChunkIdx ->
                                        synchronized(stateLock) {
                                            extractionIncomplete = true
                                            if (droppedChunkIdx != null && droppedChunkIdx >= 0) {
                                                extractorDroppedChunkIndices.add(droppedChunkIdx)
                                            }
                                            if (lastChunkError.isNullOrBlank()) {
                                                lastChunkError = reason
                                            }
                                        }
                                    }
                                ) { chunk ->
                                    currentCoroutineContext().ensureActive()
                                    synchronized(stateLock) {
                                        maxKnownTotalChunks = maxOf(maxKnownTotalChunks, chunk.totalChunks, chunk.index + 1)
                                    }
                                    chunkChannel.send(chunk)
                                }
                            }
                            synchronized(stateLock) {
                                extractedChunkCount = totalExtracted
                                maxKnownTotalChunks = maxOf(maxKnownTotalChunks, totalExtracted)
                            }
                        } catch (ce: CancellationException) {
                            throw ce
                        } catch (t: Throwable) {
                            extractionError = t
                        } finally {
                            chunkChannel.close()
                        }
                    }

                    // 1) Fast-start Chunk 0 (first ~12s): stream live cues immediately with exponential transient retry
                    // When retrying only missing chunks, reuse already-completed chunks from checkpoint.
                    var openingLanguage = synchronized(stateLock) { selectDominantLanguage(languageCounts) }
                    var openingContext = synchronized(stateLock) { latestContextSnippet }
                    if (seededChunkIndices.isNotEmpty()) {
                        publishProgressSnapshot(isGeneratingNow = true, liveLangFallback = openingLanguage)
                    }
                    val firstChunk = chunkChannel.receiveCatching().getOrNull()
                    if (firstChunk != null && firstChunk.index !in seededChunkIndices) {
                        synchronized(stateLock) {
                            dispatchedChunkIndices.add(firstChunk.index)
                        }
                        currentCoroutineContext().ensureActive()
                        var firstAttempt = 0
                        while (firstAttempt < MAX_CHUNK_TRANSIENT_ATTEMPTS) {
                            try {
                                val (lang, chunkCues) = transcribeAudioChunk(
                                    context = context.applicationContext,
                                    chunk = firstChunk,
                                    knownLanguageHint = "",
                                    openingContext = "",
                                    onLivePartial = { liveLang, liveCues ->
                                        val normalizedLive = if (liveLang.isNotBlank() &&
                                            !liveLang.equals("Unknown", ignoreCase = true) &&
                                            !liveLang.equals("None", ignoreCase = true)
                                        ) {
                                            normalizeLanguageName(liveLang)
                                        } else {
                                            ""
                                        }
                                        synchronized(stateLock) {
                                            if (liveCues.isNotEmpty()) {
                                                cuesByChunk[firstChunk.index] = liveCues
                                            }
                                            maxKnownTotalChunks = maxOf(maxKnownTotalChunks, firstChunk.totalChunks, 1)
                                        }
                                        publishProgressSnapshot(
                                            isGeneratingNow = true,
                                            liveLangFallback = normalizedLive
                                        )
                                    }
                                )
                                if (lang.isNotBlank() &&
                                    !lang.equals("Unknown", ignoreCase = true) &&
                                    !lang.equals("None", ignoreCase = true)
                                ) {
                                    openingLanguage = normalizeLanguageName(lang)
                                }
                                if (chunkCues.isNotEmpty()) {
                                    openingContext = chunkCues
                                        .takeLast(2)
                                        .joinToString(" | ") { it.text.replace('\n', ' ') }
                                        .take(160)
                                }
                                recordChunkCompletion(firstChunk, lang, chunkCues)
                                break
                            } catch (ce: CancellationException) {
                                if (ce !is TimeoutCancellationException) {
                                    producerJob.cancel(ce)
                                    throw ce
                                }
                                currentCoroutineContext().ensureActive()
                                val isTransient = true
                                if (isTransient && firstAttempt + 1 < MAX_CHUNK_TRANSIENT_ATTEMPTS) {
                                    firstAttempt++
                                    delay(if (firstAttempt == 1) 900L else 2_200L)
                                    continue
                                }
                                Log.e(TAG, "Chunk ${firstChunk.index} voice CC generation timed out", ce)
                                synchronized(stateLock) {
                                    failedChunkIndices.add(firstChunk.index)
                                    lastChunkError = formatUserFacingError(ce)
                                    cuesByChunk.remove(firstChunk.index)
                                }
                                publishProgressSnapshot(isGeneratingNow = true)
                                break
                            } catch (truncErr: TruncatedSubtitleChunkException) {
                                Log.w(TAG, "Chunk ${firstChunk.index} truncated after continuation: ${truncErr.message}")
                                synchronized(stateLock) {
                                    failedChunkIndices.add(firstChunk.index)
                                    completedChunkIndices.remove(firstChunk.index)
                                    lastChunkError = truncErr.message ?: "Subtitle stream stopped early. Tap Retry Missing."
                                    if (truncErr.salvagedCues.isNotEmpty()) {
                                        cuesByChunk[firstChunk.index] = truncErr.salvagedCues
                                    } else {
                                        cuesByChunk.remove(firstChunk.index)
                                    }
                                }
                                publishProgressSnapshot(isGeneratingNow = true)
                                break
                            } catch (t: Throwable) {
                                val isTransient = t is TimeoutCancellationException || (t is Exception && isTransientAiFailure(t))
                                if (isTransient && firstAttempt + 1 < MAX_CHUNK_TRANSIENT_ATTEMPTS) {
                                    firstAttempt++
                                    delay(if (firstAttempt == 1) 900L else 2_200L)
                                    continue
                                }
                                Log.e(TAG, "Chunk ${firstChunk.index} voice CC generation failed", t)
                                val clearedStalePartial = synchronized(stateLock) {
                                    failedChunkIndices.add(firstChunk.index)
                                    lastChunkError = formatUserFacingError(t)
                                    cuesByChunk.remove(firstChunk.index) != null
                                }
                                // Surface fatal configuration / auth / App Check / runtime errors immediately on first chunk
                                if (!isTransient) {
                                    producerJob.cancel()
                                    chunkChannel.cancel()
                                    throw t
                                }
                                if (clearedStalePartial) {
                                    publishProgressSnapshot(isGeneratingNow = true)
                                }
                                break
                            }
                        }
                    }

                    // 2) Transcribe remaining chunks concurrently (dynamically scaled 1..4 workers to match
                    // ready API keys and avoid 429 bursts on single-key Public Edition pools)
                    val workerCount = resolveTranscriptionWorkerCount()
                    val workerSemaphore = Semaphore(workerCount)
                    val workerJobs = mutableListOf<Job>()
                    for (chunk in chunkChannel) {
                        currentCoroutineContext().ensureActive()
                        if (chunk.index in seededChunkIndices) continue
                        synchronized(stateLock) {
                            dispatchedChunkIndices.add(chunk.index)
                        }
                        val job = launch {
                            workerSemaphore.withPermit {
                                currentCoroutineContext().ensureActive()
                                var attempt = 0
                                while (attempt < MAX_CHUNK_TRANSIENT_ATTEMPTS) {
                                    try {
                                        val (langHint, ctxHint) = synchronized(stateLock) {
                                            val domLang = selectDominantLanguage(languageCounts).ifBlank { openingLanguage }
                                            val rollingCtx = latestContextSnippet.ifBlank { openingContext }
                                            domLang to rollingCtx
                                        }
                                        val (lang, chunkCues) = transcribeAudioChunk(
                                            context = context.applicationContext,
                                            chunk = chunk,
                                            knownLanguageHint = langHint,
                                            openingContext = ctxHint,
                                            onLivePartial = { liveLang, liveCues ->
                                                val normalizedLive = if (liveLang.isNotBlank() &&
                                                    !liveLang.equals("Unknown", ignoreCase = true) &&
                                                    !liveLang.equals("None", ignoreCase = true)
                                                ) {
                                                    normalizeLanguageName(liveLang)
                                                } else {
                                                    ""
                                                }
                                                synchronized(stateLock) {
                                                    if (liveCues.isNotEmpty()) {
                                                        cuesByChunk[chunk.index] = liveCues
                                                    }
                                                    maxKnownTotalChunks = maxOf(maxKnownTotalChunks, chunk.totalChunks, chunk.index + 1)
                                                }
                                                publishProgressSnapshot(
                                                    isGeneratingNow = true,
                                                    liveLangFallback = normalizedLive
                                                )
                                            }
                                        )
                                        recordChunkCompletion(chunk, lang, chunkCues)
                                        break
                                    } catch (ce: CancellationException) {
                                        if (ce !is TimeoutCancellationException) {
                                            throw ce
                                        }
                                        currentCoroutineContext().ensureActive()
                                        val canRetry = attempt + 1 < MAX_CHUNK_TRANSIENT_ATTEMPTS
                                        if (canRetry) {
                                            attempt++
                                            delay(if (attempt == 1) 900L else 2_200L)
                                        } else {
                                            Log.e(TAG, "Chunk ${chunk.index} voice CC generation timed out", ce)
                                            synchronized(stateLock) {
                                                failedChunkIndices.add(chunk.index)
                                                lastChunkError = formatUserFacingError(ce)
                                                cuesByChunk.remove(chunk.index)
                                            }
                                            publishProgressSnapshot(isGeneratingNow = true)
                                            break
                                        }
                                    } catch (truncErr: TruncatedSubtitleChunkException) {
                                        Log.w(TAG, "Chunk ${chunk.index} truncated after continuation: ${truncErr.message}")
                                        synchronized(stateLock) {
                                            failedChunkIndices.add(chunk.index)
                                            completedChunkIndices.remove(chunk.index)
                                            lastChunkError = truncErr.message ?: "Subtitle stream stopped early. Tap Retry Missing."
                                            if (truncErr.salvagedCues.isNotEmpty()) {
                                                cuesByChunk[chunk.index] = truncErr.salvagedCues
                                            } else {
                                                cuesByChunk.remove(chunk.index)
                                            }
                                        }
                                        publishProgressSnapshot(isGeneratingNow = true)
                                        break
                                    } catch (t: Throwable) {
                                        if (t is CancellationException && t !is TimeoutCancellationException) {
                                            throw t
                                        }
                                        val isRateLimit = t.message?.let { msg ->
                                            msg.contains("429") ||
                                                msg.contains("quota", ignoreCase = true) ||
                                                msg.contains("rate limit", ignoreCase = true) ||
                                                msg.contains("resource_exhausted", ignoreCase = true)
                                        } == true
                                        if (isRateLimit) {
                                            OfflineMediaPipeline.recordRateLimitBackoff()
                                        }
                                        val canRetry = attempt + 1 < MAX_CHUNK_TRANSIENT_ATTEMPTS &&
                                            (t is TimeoutCancellationException || (t is Exception && isTransientAiFailure(t)))
                                        if (canRetry) {
                                            attempt++
                                            val baseDelayMs = if (attempt == 1) 900L else 2_200L
                                            delay(if (isRateLimit && testChunkTranscriberOverride == null) baseDelayMs * 2L else baseDelayMs)
                                        } else {
                                            Log.e(TAG, "Chunk ${chunk.index} voice CC generation failed", t)
                                            val clearedStalePartial = synchronized(stateLock) {
                                                failedChunkIndices.add(chunk.index)
                                                completedChunkIndices.remove(chunk.index)
                                                lastChunkError = formatUserFacingError(t)
                                                cuesByChunk.remove(chunk.index) != null
                                            }
                                            if (clearedStalePartial) {
                                                publishProgressSnapshot(isGeneratingNow = true)
                                            }
                                            break
                                        }
                                    }
                                }
                            }
                        }
                        workerJobs.add(job)
                    }
                    workerJobs.forEach { it.join() }
                    producerJob.join()

                    val prodErr = extractionError
                    if (prodErr != null) {
                        synchronized(stateLock) {
                            extractionIncomplete = true
                        }
                    }
                    synchronized(stateLock) {
                        if (pendingSeededMissing.isNotEmpty()) {
                            failedChunkIndices.addAll(pendingSeededMissing)
                            if (prodErr != null && lastChunkError.isNullOrBlank()) {
                                lastChunkError = formatUserFacingError(prodErr)
                            }
                        } else if (prodErr != null && lastChunkError.isNullOrBlank()) {
                            lastChunkError = formatUserFacingError(prodErr)
                        }
                    }
                    if (prodErr != null && synchronized(stateLock) { cuesByChunk.values.all { it.isEmpty() } }) {
                        throw prodErr
                    }
                }
            } catch (t: Throwable) {
                if (t is CancellationException && t !is TimeoutCancellationException) {
                    ownedDeferred?.cancel(t)
                    throw t
                }
                currentCoroutineContext().ensureActive()
                Log.e(TAG, "Episode voice CC pipeline failed for $key", t)
                val errTrack = synchronized(stateLock) {
                    val cuesNow = snapshotMergedCuesLocked()
                    val langNow = selectDominantLanguage(languageCounts)
                    val undispatchedOrIncomplete = dispatchedChunkIndices.filterTo(linkedSetOf()) { it !in completedChunkIndices }
                    val remainingMissing = (failedChunkIndices + pendingSeededMissing + extractorDroppedChunkIndices + undispatchedOrIncomplete).toSet()
                    val completedNow = completedChunkIndices.size
                    val totalNow = maxOf(maxKnownTotalChunks, completedNow + remainingMissing.size)
                    val hasPartialCues = cuesNow.isNotEmpty()
                    if (hasPartialCues && remainingMissing.isNotEmpty()) {
                        putPartialCheckpoint(
                            key,
                            PartialSubtitleCheckpoint(
                                cuesByChunk = snapshotCompletedCuesByChunkLocked(),
                                languageCounts = LinkedHashMap(languageCounts),
                                missingChunkIndices = remainingMissing,
                                totalChunks = totalNow
                            )
                        )
                    }
                    EpisodeSubtitleTrack(
                        videoId = videoId,
                        epNum = epNum,
                        detectedLanguage = langNow,
                        cues = cuesNow,
                        isGenerating = false,
                        isPartial = hasPartialCues,
                        completedChunks = completedNow,
                        totalChunks = totalNow,
                        errorMessage = formatUserFacingError(t),
                        missingChunkIndices = if (hasPartialCues) remainingMissing else emptySet()
                    )
                }
                ownedDeferred?.complete(errTrack)
                dispatchInFlightProgress(key, errTrack, ownedDeferred)
                return@withContext errTrack
            }

            val (finalCues, detectedLang, finalChunkCount, finalError) = synchronized(stateLock) {
                Quadruple(
                    snapshotMergedCuesLocked(),
                    selectDominantLanguage(languageCounts),
                    maxOf(extractedChunkCount, completedChunkIndices.size, maxKnownTotalChunks),
                    lastChunkError
                )
            }
            val (missingIndicesSnapshot, finalCompletedCount, extractionIncompleteNow) = synchronized(stateLock) {
                val undispatchedOrIncomplete = dispatchedChunkIndices.filterTo(linkedSetOf()) { it !in completedChunkIndices }
                val abortedTail = if (extractionIncomplete) {
                    val expectedTotal = maxOf(extractedChunkCount, maxKnownTotalChunks)
                    (0 until expectedTotal).filterTo(linkedSetOf()) { it !in completedChunkIndices }
                } else {
                    emptySet()
                }
                val baseMissing = ((failedChunkIndices + pendingSeededMissing + extractorDroppedChunkIndices + undispatchedOrIncomplete + abortedTail) - completedChunkIndices).toSet()
                Triple(baseMissing, completedChunkIndices.size, extractionIncomplete)
            }
            val finalFailedCount = missingIndicesSnapshot.size
            if (finalCues.isEmpty()) {
                val errMsg = when {
                    !finalError.isNullOrBlank() -> finalError
                    finalChunkCount == 0 -> "Could not extract audio track from this episode."
                    else -> "No spoken dialogue detected in this episode."
                }
                val emptyTrack = EpisodeSubtitleTrack(
                    videoId = videoId,
                    epNum = epNum,
                    detectedLanguage = detectedLang,
                    cues = emptyList(),
                    isGenerating = false,
                    isPartial = false,
                    errorMessage = errMsg
                )
                ownedDeferred?.complete(emptyTrack)
                dispatchInFlightProgress(key, emptyTrack, ownedDeferred)
                return@withContext emptyTrack
            }

            // Avoid poisoning the persistent VTT cache if any audio chunk failed permanently
            // or if audio extraction aborted mid-episode; still deliver partial cues to the viewer
            // and checkpoint them so Retry Missing only re-transcribes the missing chunks.
            val isCompleteTrack = finalFailedCount == 0 && !extractionIncompleteNow
            val maxMissingIdx = missingIndicesSnapshot.maxOrNull() ?: -1
            val resolvedTotalChunks = maxOf(finalChunkCount, finalCompletedCount + finalFailedCount, maxMissingIdx + 1)
            var savedOfflineBundle = false
            val isManualOnDisk = isManuallyImportedLocalSubtitle(context, videoId, epNum, offlineEpisodeDir)
            val preservedManual = shouldPreserveManualSubtitleAfterGeneration(
                isCompleteTrack = isCompleteTrack,
                forceRegenerate = forceRegenerate,
                isManualOnDisk = isManualOnDisk,
                manualLastModifiedMs = if (isManualOnDisk) manualSubtitleLastModifiedMs(context, videoId, epNum, offlineEpisodeDir) else 0L,
                generationStartMs = generationStartMs
            )
            if (preservedManual) {
                loadCachedSubtitles(context, videoId, epNum, offlineEpisodeDir)?.let { manualTrack ->
                    ownedDeferred.complete(manualTrack)
                    dispatchInFlightProgress(key, manualTrack, ownedDeferred)
                    return@withContext manualTrack
                }
            }
            if (isCompleteTrack) {
                partialCheckpoints.remove(key)
                val onlineFile = onlineSubtitleFile(context, videoId, epNum)
                saveSubtitlesToFile(onlineFile, detectedLang, finalCues)
                maybePruneOnlineSubtitleCache(context)
                if (offlineEpisodeDir != null) {
                    savedOfflineBundle = saveSubtitlesToFile(offlineSubtitleFile(offlineEpisodeDir), detectedLang, finalCues)
                }
                if (testChunkTranscriberOverride == null && finalCues.isNotEmpty()) {
                    CloudSubtitleRepository.tryUploadIfPersonalAsync(
                        context = context,
                        videoId = videoId,
                        epNum = epNum,
                        detectedLanguage = detectedLang,
                        cues = finalCues
                    )
                }
            } else if (missingIndicesSnapshot.isEmpty() || finalCompletedCount == 0) {
                partialCheckpoints.remove(key)
            } else {
                val checkpoint = synchronized(stateLock) {
                    PartialSubtitleCheckpoint(
                        cuesByChunk = snapshotCompletedCuesByChunkLocked(),
                        languageCounts = LinkedHashMap(languageCounts),
                        missingChunkIndices = missingIndicesSnapshot,
                        totalChunks = resolvedTotalChunks
                    )
                }
                putPartialCheckpoint(key, checkpoint)
            }

            val backendTag = GeminiApiKeyPool.stateFlow.value.lastActiveBackendLabel
            val completedTrack = EpisodeSubtitleTrack(
                videoId = videoId,
                epNum = epNum,
                detectedLanguage = detectedLang,
                cues = finalCues,
                isGenerating = false,
                isPartial = !isCompleteTrack,
                completedChunks = finalCompletedCount,
                totalChunks = resolvedTotalChunks,
                errorMessage = if (!isCompleteTrack) (finalError ?: "Some parts of voice CC were missing. Tap Retry CC.") else null,
                sourceLabel = backendTag.ifBlank {
                    if (detectedLang.isNotBlank()) "Auto ($detectedLang)" else "Auto English CC"
                }.let { base -> if (isCompleteTrack) base else "$base (Partial)" },
                isFromOfflineBundle = isCompleteTrack && offlineEpisodeDir != null && savedOfflineBundle,
                missingChunkIndices = missingIndicesSnapshot
            )
            if (isCompleteTrack) {
                putMemoryCache(key, completedTrack)
            }
            ownedDeferred.complete(completedTrack)
            dispatchInFlightProgress(key, completedTrack, ownedDeferred)
            completedTrack
        } finally {
            unregisterProgressListener(key, onProgress)
            if (inFlightGenerations.remove(key, ownedDeferred)) {
                inFlightLatestTracks.remove(key)
            }
            if (!ownedDeferred.isCompleted) {
                ownedDeferred.cancel()
            }
            if (currentJob != null) {
                inFlightJobs.remove(key, currentJob)
            }
        }
        } finally {
            if (isForegroundPriority) {
                if (_foregroundActiveCount.decrementAndGet() <= 0) {
                    _foregroundActiveCount.set(0)
                    OfflineMediaPipeline.notifySchedulerStateChanged()
                }
            }
        }
    }

    private data class Quadruple<A, B, C, D>(val first: A, val second: B, val third: C, val fourth: D)

    private suspend fun transcribeAudioChunk(
        context: Context,
        chunk: ExtractedAudioChunk,
        knownLanguageHint: String = "",
        openingContext: String = "",
        onLivePartial: ((String, List<SubtitleCue>) -> Unit)? = null
    ): Pair<String, List<SubtitleCue>> {
        testLiveChunkTranscriberOverride?.let { override ->
            return override(chunk, onLivePartial)
        }
        testChunkTranscriberOverride?.let { override ->
            return override(chunk)
        }

        fun buildPromptForChunk(
            targetChunk: ExtractedAudioChunk,
            langHint: String = knownLanguageHint,
            contextHint: String = openingContext
        ): String = buildString {
            append("Listen to this entire ")
            append(targetChunk.durationMs)
            append(" ms drama audio clip (segment ")
            append(targetChunk.index + 1)
            if (targetChunk.totalChunks > 0) {
                append(" of ")
                append(targetChunk.totalChunks)
            }
            append(") from 0 ms to ")
            append(targetChunk.durationMs)
            append(" ms and transcribe + translate EVERY spoken line into frame-accurate English closed captions. ")
            append("Do NOT skip short exclamations, quick replies, whispered speech, or dialogue over music. ")
            append("Return exact startMs and endMs relative to the start of THIS clip (0 to ")
            append(targetChunk.durationMs)
            append(" ms), anchored strictly to when each voice begins and ends. ")
            if (langHint.isNotBlank()) {
                append("Earlier dialogue in this episode was in ")
                append(langHint)
                append(" (verify from audio if speakers switch languages). ")
            }
            if (contextHint.isNotBlank()) {
                append("Keep names and tone consistent with earlier context: \"")
                append(contextHint)
                append("\". ")
            }
            append("Break long speeches at natural pauses into short sequential cues (3 to 9 words, under 54 characters each). ")
            append("Return 100% natural English Latin-alphabet dialogue only—no Chinese, Japanese, or Korean characters, no music, silence, or non-speech tags.")
        }
        val promptText = buildPromptForChunk(chunk)

        var activeChunk = chunk
        val hasMockTransport = testFirebaseStreamOverride != null || testChunkTranscriberOverride != null
        val isMp4ContainerMime = activeChunk.mimeType.equals("audio/mp4", ignoreCase = true) ||
            activeChunk.mimeType.equals("audio/m4a", ignoreCase = true)
        val isPayloadValidForDeclaredMime = EpisodeAudioExtractor.isValidAudioChunkPayload(
            activeChunk.bytes,
            activeChunk.mimeType
        )
        val shouldProactivelyConvertToWav = (!hasMockTransport && testWavTranscodeOverride == null && isMp4ContainerMime) ||
            (!hasMockTransport && !activeChunk.mimeType.equals("audio/wav", ignoreCase = true) && !isPayloadValidForDeclaredMime)
        if (shouldProactivelyConvertToWav) {
            val repairedWav = testWavTranscodeOverride?.invoke(activeChunk)
                ?: EpisodeAudioExtractor.transcodeAudioChunkToWav16kMono(context, activeChunk.bytes, activeChunk.mimeType)
            if (repairedWav != null && EpisodeAudioExtractor.isValidAudioChunkPayload(repairedWav, "audio/wav")) {
                Log.w(TAG, "Normalized ${activeChunk.mimeType} chunk ${activeChunk.index} -> audio/wav (${repairedWav.size} bytes)")
                activeChunk = activeChunk.copy(bytes = repairedWav, mimeType = "audio/wav")
            } else {
                val repairedAdts = if (isMp4ContainerMime) {
                    EpisodeAudioExtractor.transcodeMp4ChunkToAdtsAac(context, activeChunk.bytes)
                } else {
                    null
                }
                if (repairedAdts != null && EpisodeAudioExtractor.isValidAudioChunkPayload(repairedAdts, "audio/aac")) {
                    Log.w(TAG, "Normalized ${activeChunk.mimeType} chunk ${activeChunk.index} -> audio/aac (${repairedAdts.size} bytes)")
                    activeChunk = activeChunk.copy(bytes = repairedAdts, mimeType = "audio/aac")
                } else if (!isPayloadValidForDeclaredMime) {
                    throw IllegalArgumentException(
                        "Unable to process input: the file or media data is empty, corrupted, or malformed."
                    )
                }
            }
        }

        fun buildInputContentFor(target: ExtractedAudioChunk, promptOverride: String? = null) = content {
            inlineData(target.bytes, target.mimeType)
            text(promptOverride ?: promptText)
        }

        var lastEmitAtMs = 0L
        var lastEmittedCueCount = 0
        var lastEmittedLang = ""
        fun resetLiveEmitCounters() {
            lastEmitAtMs = 0L
            lastEmittedCueCount = 0
            lastEmittedLang = ""
        }
        fun emitLiveIfAdvanced(currentPrefix: String) {
            if (onLivePartial == null) return
            val now = System.currentTimeMillis()
            if (lastEmittedCueCount == 0 || now - lastEmitAtMs >= LIVE_STREAM_EMIT_INTERVAL_MS) {
                val (liveLang, liveCues) = extractIncrementalStreamState(
                    rawStreamPrefix = currentPrefix,
                    chunkOffsetMs = activeChunk.offsetMs,
                    chunkDurationMs = activeChunk.durationMs
                )
                if (liveCues.size > lastEmittedCueCount ||
                    (liveLang.isNotBlank() && liveLang != lastEmittedLang)
                ) {
                    lastEmitAtMs = now
                    lastEmittedCueCount = liveCues.size
                    lastEmittedLang = liveLang
                    onLivePartial(liveLang, liveCues)
                }
            }
        }

        suspend fun streamFromFirebaseModel(
            model: GenerativeModel,
            targetChunk: ExtractedAudioChunk = activeChunk,
            promptOverride: String? = null
        ): String {
            resetLiveEmitCounters()
            val buffer = StringBuilder(2048)
            val resolvedPrompt = promptOverride ?: if (targetChunk === activeChunk) {
                promptText
            } else {
                buildPromptForChunk(targetChunk)
            }
            model.generateContentStream(buildInputContentFor(targetChunk, resolvedPrompt)).collect { part ->
                val delta = part.text
                if (!delta.isNullOrEmpty()) {
                    buffer.append(delta)
                    if (onLivePartial != null && (delta.indexOf('}') >= 0 || (lastEmittedLang.isEmpty() && delta.indexOf('"') >= 0))) {
                        emitLiveIfAdvanced(buffer.toString())
                    }
                }
            }
            return buffer.toString()
        }

        suspend fun runFirebaseEngine(
            targetChunk: ExtractedAudioChunk = activeChunk,
            promptOverride: String? = null
        ): EngineCallResponse {
            val fbCallStartMs = System.currentTimeMillis()
            ensureAppCheckConfigured(context)
            val fbOverride = testFirebaseStreamOverride
            if (fbOverride != null) {
                val out = try {
                    fbOverride(targetChunk)
                } catch (ce: CancellationException) {
                    throw ce
                } catch (e: Exception) {
                    if (isAppCheckOrAuthFailure(e)) {
                        val refreshed = testAppCheckRefreshOverride?.invoke() ?: forceRefreshAppCheckToken(context)
                        if (refreshed) {
                            fbOverride(targetChunk)
                        } else {
                            throw e
                        }
                    } else {
                        throw e
                    }
                }
                clearAppCheckInitError()
                GeminiApiKeyPool.recordFirebaseBackendUsed()
                return EngineCallResponse(rawJson = out, backend = SubtitleEngineBackend.FIREBASE)
            }
            var usedFallback = false
            val isLongSinglePass = targetChunk.durationMs > 45_000L
            val primaryTimeout = if (isLongSinglePass) PRIMARY_FULL_EPISODE_TIMEOUT_MS else PRIMARY_TIMEOUT_MS
            val fallbackTimeout = if (isLongSinglePass) FALLBACK_FULL_EPISODE_TIMEOUT_MS else FALLBACK_TIMEOUT_MS

            var appCheckRefreshedAndFailed = false
            suspend fun tryModelWithAppCheckRecovery(model: GenerativeModel, timeoutMs: Long): String {
                return try {
                    withTimeout(timeoutMs) { streamFromFirebaseModel(model, targetChunk, promptOverride) }
                } catch (ce: CancellationException) {
                    throw ce
                } catch (e: Exception) {
                    if (!isAppCheckOrAuthFailure(e)) throw e
                    Log.w(TAG, "Firebase AI hit App Check / 403 error; refreshing App Check token and retrying once: ${GeminiApiKeyPool.redactSecrets(e.message)}")
                    val refreshed = runSuspendCatching {
                        testAppCheckRefreshOverride?.invoke() ?: forceRefreshAppCheckToken(context, timeoutMs = 5_000L)
                    }.getOrDefault(false)
                    if (refreshed) {
                        delay(300L)
                    } else {
                        delay(600L)
                    }
                    try {
                        withTimeout(timeoutMs) { streamFromFirebaseModel(model, targetChunk, promptOverride) }
                    } catch (ce: CancellationException) {
                        throw ce
                    } catch (retryErr: Exception) {
                        if (isAppCheckOrAuthFailure(retryErr)) {
                            appCheckRefreshedAndFailed = true
                        }
                        throw retryErr
                    }
                }
            }

            suspend fun runFallbackModels(): String {
                return try {
                    tryModelWithAppCheckRecovery(fallbackModel, fallbackTimeout)
                } catch (timeoutErr: TimeoutCancellationException) {
                    currentCoroutineContext().ensureActive()
                    Log.w(TAG, "Secondary CC model timed out; trying tertiary model", timeoutErr)
                    tryModelWithAppCheckRecovery(tertiaryModel, fallbackTimeout)
                } catch (ce: CancellationException) {
                    throw ce
                } catch (fallbackErr: Exception) {
                    if (shouldFailoverFirebaseModelError(fallbackErr) ||
                        (isAppCheckOrAuthFailure(fallbackErr) && !appCheckRefreshedAndFailed)
                    ) {
                        Log.w(TAG, "Secondary CC model failed; trying tertiary model", fallbackErr)
                        tryModelWithAppCheckRecovery(tertiaryModel, fallbackTimeout)
                    } else {
                        throw fallbackErr
                    }
                }
            }

            val raw = try {
                tryModelWithAppCheckRecovery(primaryModel, primaryTimeout)
            } catch (e: TimeoutCancellationException) {
                currentCoroutineContext().ensureActive()
                usedFallback = true
                Log.w(TAG, "Primary CC model timed out after ${primaryTimeout}ms; falling back", e)
                runCatching { runFallbackModels() }.getOrElse { fbErr ->
                    if (fbErr is CancellationException) throw fbErr
                    firebaseFailureCountAtomic.incrementAndGet()
                    firebaseLastErrorMsg = (fbErr.message ?: fbErr::class.java.simpleName).take(120)
                    throw fbErr
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (isAppCheckOrAuthFailure(e)) firebaseAppCheckIssueCountAtomic.incrementAndGet()
                val canTryFallback = !appCheckRefreshedAndFailed && (
                    shouldFailoverFirebaseModelError(e) ||
                        isAppCheckOrAuthFailure(e)
                    )
                if (!canTryFallback) {
                    firebaseFailureCountAtomic.incrementAndGet()
                    firebaseLastErrorMsg = (e.message ?: e::class.java.simpleName).take(120)
                    throw e
                }
                usedFallback = true
                Log.w(
                    TAG,
                    "Primary CC model failed (${e.javaClass.simpleName}: ${GeminiApiKeyPool.redactSecrets(e.message)}, cause=${e.cause?.javaClass?.simpleName}: ${GeminiApiKeyPool.redactSecrets(e.cause?.message)}); trying fallback models",
                    e
                )
                runCatching { runFallbackModels() }.getOrElse { fbErr ->
                    if (fbErr is CancellationException) throw fbErr
                    if (isAppCheckOrAuthFailure(fbErr)) firebaseAppCheckIssueCountAtomic.incrementAndGet()
                    firebaseFailureCountAtomic.incrementAndGet()
                    firebaseLastErrorMsg = (fbErr.message ?: fbErr::class.java.simpleName).take(120)
                    throw fbErr
                }
            }
            // Only fail over when primary returned 0 cues or unparseable JSON; NEVER discard
            // non-empty primary (gemini-4-hydrogen) cues in favor of weaker lite fallback models.
            val finalRaw = if (!usedFallback && promptOverride == null && targetChunk.durationMs >= 10_000L) {
                val parsedPrimary = runCatching {
                    parseStructuredChunkJsonDetailed(raw, targetChunk.offsetMs, targetChunk.durationMs)
                }.getOrNull()
                if (parsedPrimary == null || parsedPrimary.cues.isEmpty()) {
                    val verifyRaw = runSuspendCatching {
                        withTimeoutOrNull(fallbackTimeout) { streamFromFirebaseModel(fallbackModel, targetChunk) }
                    }.getOrNull()
                    val parsedVerify = verifyRaw?.let {
                        runCatching { parseStructuredChunkJsonDetailed(it, targetChunk.offsetMs, targetChunk.durationMs) }.getOrNull()
                    }
                    when {
                        parsedVerify != null && parsedVerify.cues.isNotEmpty() -> verifyRaw
                        else -> {
                            val tertiaryRaw = runSuspendCatching {
                                withTimeoutOrNull(fallbackTimeout) { streamFromFirebaseModel(tertiaryModel, targetChunk) }
                            }.getOrNull()
                            val parsedTertiary = tertiaryRaw?.let {
                                runCatching { parseStructuredChunkJsonDetailed(it, targetChunk.offsetMs, targetChunk.durationMs) }.getOrNull()
                            }
                            if (parsedTertiary != null && parsedTertiary.cues.isNotEmpty()) tertiaryRaw else raw
                        }
                    }
                } else {
                    raw
                }
            } else {
                raw
            }
            clearAppCheckInitError()
            firebaseSuccessCountAtomic.incrementAndGet()
            firebaseLastLatencyMsVal = (System.currentTimeMillis() - fbCallStartMs).coerceAtLeast(1L)
            firebaseLastErrorMsg = null
            GeminiApiKeyPool.recordFirebaseBackendUsed()
            return EngineCallResponse(rawJson = finalRaw, backend = SubtitleEngineBackend.FIREBASE)
        }

        suspend fun runApiKeyPoolEngine(
            targetChunk: ExtractedAudioChunk = activeChunk,
            promptOverride: String? = null,
            geminiOnly: Boolean = false
        ): EngineCallResponse {
            resetLiveEmitCounters()
            val resolvedPrompt = promptOverride ?: if (targetChunk === activeChunk) {
                promptText
            } else {
                buildPromptForChunk(targetChunk)
            }
            val detailed = GeminiApiKeyPool.transcribeAudioChunkDetailedViaKeyPool(
                audioBytes = targetChunk.bytes,
                mimeType = targetChunk.mimeType,
                systemInstruction = SUBTITLE_SYSTEM_INSTRUCTION_TEXT,
                promptText = resolvedPrompt,
                chunkDurationMs = targetChunk.durationMs,
                contextHint = openingContext,
                geminiOnly = geminiOnly,
                onStreamText = if (promptOverride == null && targetChunk === activeChunk && onLivePartial != null) {
                    { prefix -> emitLiveIfAdvanced(prefix) }
                } else {
                    null
                }
            )
            return EngineCallResponse(
                rawJson = detailed.responseText,
                finishReason = detailed.finishReason,
                backend = SubtitleEngineBackend.API_KEY_POOL
            )
        }

        suspend fun runCloudflareAiEngine(
            targetChunk: ExtractedAudioChunk = activeChunk,
            langHintOverride: String = knownLanguageHint,
            contextHintOverride: String = openingContext
        ): EngineCallResponse {
            resetLiveEmitCounters()
            // Timeout is enforced inside CloudflareAiClient after acquiring workerConcurrencyGate
            // so queued chunks do not starve while waiting for the 1-permit Worker gate.
            val rawJson = CloudflareAiClient.transcribeAudioChunk(
                chunk = targetChunk,
                langHint = langHintOverride,
                contextHint = contextHintOverride
            )
            clearAppCheckInitError()
            GeminiApiKeyPool.recordCloudflareBackendUsed()
            return EngineCallResponse(rawJson = rawJson, backend = SubtitleEngineBackend.CLOUDFLARE_AI)
        }

        val isPublicEdition = GeminiApiKeyPool.currentIsPublicEdition()
        val preferApiKeysFirst = GeminiApiKeyPool.shouldUseApiKeysFirst(isPublicEdition)
        val preferCloudflareFirst = GeminiApiKeyPool.shouldUseCloudflareFirst(isPublicEdition)

        suspend fun runSelectedEngines(): EngineCallResponse {
            if (isPublicEdition) {
                // Public Edition runs strictly on the user's own live Gemini or Groq API keys (zero Firebase/Cloudflare AI).
                if (!GeminiApiKeyPool.hasUsableKeys()) {
                    throw ApiKeyPoolExhaustedException(
                        "Public Edition requires a live verified Gemini or Groq API key. Add one in API Keys Setup."
                    )
                }
                return runApiKeyPoolEngine()
            }

            // Personal Edition: cascade cleanly across Firebase AI, Cloudflare Workers AI, and Gemini/Groq backup keys.
            // If Cloudflare AI hit daily neuron quota exhaustion, temporarily demote it behind Firebase & backup keys.
            val hasBackupKeys = GeminiApiKeyPool.hasUsableKeys()
            val cfCoolingDown = CloudflareAiClient.testEndpointOverride == null && CloudflareAiClient.isCoolingDown()
            val cascade: List<SubtitleEngineBackend> = when {
                preferCloudflareFirst && !cfCoolingDown -> buildList {
                    add(SubtitleEngineBackend.CLOUDFLARE_AI)
                    add(SubtitleEngineBackend.FIREBASE)
                    if (hasBackupKeys) add(SubtitleEngineBackend.API_KEY_POOL)
                }
                preferApiKeysFirst -> buildList {
                    add(SubtitleEngineBackend.API_KEY_POOL)
                    add(SubtitleEngineBackend.FIREBASE)
                    if (!cfCoolingDown) add(SubtitleEngineBackend.CLOUDFLARE_AI)
                }
                else -> buildList {
                    add(SubtitleEngineBackend.FIREBASE)
                    if (!cfCoolingDown || preferCloudflareFirst) add(SubtitleEngineBackend.CLOUDFLARE_AI)
                    if (hasBackupKeys) add(SubtitleEngineBackend.API_KEY_POOL)
                }
            }

            var firstError: Throwable? = null
            for (backend in cascade) {
                try {
                    return when (backend) {
                        SubtitleEngineBackend.FIREBASE -> runFirebaseEngine()
                        SubtitleEngineBackend.CLOUDFLARE_AI -> runCloudflareAiEngine()
                        SubtitleEngineBackend.API_KEY_POOL -> runApiKeyPoolEngine()
                    }
                } catch (ce: CancellationException) {
                    if (ce !is TimeoutCancellationException) throw ce
                    currentCoroutineContext().ensureActive()
                    if (firstError == null) firstError = ce
                    Log.w(
                        TAG,
                        "Personal CC backend $backend timed out; trying next fallback."
                    )
                } catch (err: Throwable) {
                    if (firstError == null) firstError = err
                    val needsWavRepairFirst = backend == SubtitleEngineBackend.FIREBASE &&
                        isMalformedMediaInputError(err) &&
                        !activeChunk.mimeType.equals("audio/wav", ignoreCase = true)
                    if (needsWavRepairFirst) {
                        throw err
                    }
                    Log.w(
                        TAG,
                        "Personal CC backend $backend failed; trying next fallback: ${GeminiApiKeyPool.redactSecrets(err.message)}"
                    )
                }
            }
            throw (firstError ?: IllegalStateException("All Personal AI CC backends failed."))
        }

        val initialResponse = try {
            runSelectedEngines()
        } catch (ce: CancellationException) {
            if (ce !is TimeoutCancellationException) throw ce
            currentCoroutineContext().ensureActive()
            throw ce
        } catch (mediaErr: Throwable) {
            if (!isMalformedMediaInputError(mediaErr) || activeChunk.mimeType.equals("audio/wav", ignoreCase = true)) {
                throw mediaErr
            }
            val repairedWav = testWavTranscodeOverride?.invoke(activeChunk)
                ?: EpisodeAudioExtractor.transcodeAudioChunkToWav16kMono(context, activeChunk.bytes, activeChunk.mimeType)
            val repairedAdts = if (repairedWav == null &&
                (activeChunk.mimeType.equals("audio/mp4", ignoreCase = true) ||
                    activeChunk.mimeType.equals("audio/m4a", ignoreCase = true))
            ) {
                EpisodeAudioExtractor.transcodeMp4ChunkToAdtsAac(context, activeChunk.bytes)
            } else {
                null
            }
            if (repairedWav != null && EpisodeAudioExtractor.isValidAudioChunkPayload(repairedWav, "audio/wav")) {
                Log.w(
                    TAG,
                    "Server rejected ${activeChunk.mimeType} chunk ${activeChunk.index}; retrying as clean audio/wav (${repairedWav.size} bytes)"
                )
                activeChunk = activeChunk.copy(bytes = repairedWav, mimeType = "audio/wav")
                resetLiveEmitCounters()
                runSelectedEngines()
            } else if (repairedAdts != null && EpisodeAudioExtractor.isValidAudioChunkPayload(repairedAdts, "audio/aac")) {
                Log.w(
                    TAG,
                    "Server rejected ${activeChunk.mimeType} chunk ${activeChunk.index}; retrying as clean audio/aac (${repairedAdts.size} bytes)"
                )
                activeChunk = activeChunk.copy(bytes = repairedAdts, mimeType = "audio/aac")
                resetLiveEmitCounters()
                runSelectedEngines()
            } else {
                if (!isPublicEdition && !preferApiKeysFirst) {
                    if (!CloudflareAiClient.isCoolingDown() || CloudflareAiClient.testEndpointOverride != null) {
                        try {
                            runCloudflareAiEngine()
                        } catch (ce: CancellationException) {
                            throw ce
                        } catch (_: Throwable) {
                            if (GeminiApiKeyPool.hasUsableKeys()) {
                                Log.w(TAG, "Local WAV/ADTS repair & Cloudflare unavailable for ${activeChunk.mimeType}; falling back to backup API Key Pool")
                                try {
                                    runApiKeyPoolEngine()
                                } catch (ce2: CancellationException) {
                                    throw ce2
                                } catch (_: Throwable) {
                                    throw mediaErr
                                }
                            } else {
                                throw mediaErr
                            }
                        }
                    } else if (GeminiApiKeyPool.hasUsableKeys()) {
                        Log.w(TAG, "Local WAV/ADTS repair unavailable for ${activeChunk.mimeType}; falling back to backup API Key Pool")
                        try {
                            runApiKeyPoolEngine()
                        } catch (ce: CancellationException) {
                            throw ce
                        } catch (_: Throwable) {
                            throw mediaErr
                        }
                    } else {
                        throw mediaErr
                    }
                } else {
                    throw mediaErr
                }
            }
        }

        if (initialResponse.rawJson.isBlank()) {
            throw IllegalStateException("AI returned an empty subtitle response.")
        }
        val parsedInitial = parseStructuredChunkJsonDetailed(
            rawJson = initialResponse.rawJson,
            chunkOffsetMs = activeChunk.offsetMs,
            chunkDurationMs = activeChunk.durationMs
        )
        var mergedLang = parsedInitial.detectedLanguage
        var mergedCues = parsedInitial.cues
        var isStillTruncated = parsedInitial.wasTruncated ||
            initialResponse.finishReason.equals("MAX_TOKENS", ignoreCase = true)

        suspend fun runContinuationSliceCall(
            subChunk: ExtractedAudioChunk,
            winStartMs: Long,
            winEndMs: Long,
            snippet: String
        ): Pair<EngineCallResponse, ExtractedAudioChunk>? {
            val windowOverride = testPromptedWindowOverride
            if (windowOverride != null) {
                val mockJson = windowOverride(activeChunk, winStartMs, winEndMs, true)
                return EngineCallResponse(rawJson = mockJson, backend = initialResponse.backend) to activeChunk
            }
            val contPrompt = buildPromptForChunk(
                targetChunk = subChunk,
                langHint = mergedLang.ifBlank { knownLanguageHint },
                contextHint = snippet.ifBlank { openingContext }
            )
            val resp = runSuspendCatching {
                when (initialResponse.backend) {
                    SubtitleEngineBackend.FIREBASE -> runFirebaseEngine(targetChunk = subChunk, promptOverride = contPrompt)
                    SubtitleEngineBackend.CLOUDFLARE_AI -> runCloudflareAiEngine(
                        targetChunk = subChunk,
                        langHintOverride = mergedLang.ifBlank { knownLanguageHint },
                        contextHintOverride = snippet.ifBlank { openingContext }
                    )
                    SubtitleEngineBackend.API_KEY_POOL -> {
                        val hasAnyPoolKey = GeminiApiKeyPool.hasUsableKeys()
                        when {
                            hasAnyPoolKey ->
                                runApiKeyPoolEngine(targetChunk = subChunk, promptOverride = contPrompt, geminiOnly = false)
                            !isPublicEdition ->
                                runCloudflareAiEngine(
                                    targetChunk = subChunk,
                                    langHintOverride = mergedLang.ifBlank { knownLanguageHint },
                                    contextHintOverride = snippet.ifBlank { openingContext }
                                )
                            else -> null
                        }
                    }
                }
            }.getOrNull() ?: return null
            return resp to subChunk
        }

        if (isStillTruncated) {
            if (mergedCues.isNotEmpty() && onLivePartial != null) {
                onLivePartial(mergedLang, mergedCues)
            }
            var sliceableWavChunk: ExtractedAudioChunk? = if (activeChunk.mimeType.equals("audio/wav", ignoreCase = true)) {
                activeChunk
            } else {
                null
            }
            var contAttempt = 0
            while (isStillTruncated && contAttempt < 2) {
                currentCoroutineContext().ensureActive()
                val lastLocalEndMs = mergedCues.maxOfOrNull { (it.endMs - activeChunk.offsetMs).coerceAtLeast(0L) } ?: 0L
                val remainingMs = activeChunk.durationMs - lastLocalEndMs
                if (lastLocalEndMs <= 0L) {
                    throw TruncatedSubtitleChunkException(
                        detectedLanguage = mergedLang,
                        salvagedCues = emptyList(),
                        message = "Subtitle chunk hit MAX_TOKENS with zero salvaged cues"
                    )
                }
                if (remainingMs <= 4_000L) {
                    isStillTruncated = false
                    break
                }
                contAttempt++
                val resumeStartMs = (lastLocalEndMs - 1_500L).coerceAtLeast(0L)
                val subDurationMs = (activeChunk.durationMs - resumeStartMs).coerceAtLeast(1_000L)
                val subChunk = if (testPromptedWindowOverride != null) {
                    activeChunk
                } else {
                    if (sliceableWavChunk == null) {
                        val converted = testWavTranscodeOverride?.invoke(activeChunk)
                            ?: EpisodeAudioExtractor.transcodeAudioChunkToWav16kMono(context, activeChunk.bytes, activeChunk.mimeType)
                        if (converted != null && EpisodeAudioExtractor.isValidAudioChunkPayload(converted, "audio/wav")) {
                            sliceableWavChunk = activeChunk.copy(bytes = converted, mimeType = "audio/wav")
                        }
                    }
                    val wavSource = sliceableWavChunk?.bytes ?: break
                    val slicedBytes = EpisodeAudioExtractor.sliceWavPcmWindow(wavSource, resumeStartMs, activeChunk.durationMs)
                        ?: break
                    activeChunk.copy(
                        offsetMs = activeChunk.offsetMs + resumeStartMs,
                        durationMs = subDurationMs,
                        mimeType = "audio/wav",
                        bytes = slicedBytes
                    )
                }
                val snippet = mergedCues.takeLast(2).joinToString(" | ") { it.text.replace('\n', ' ') }.take(160)
                val (contResp, parsedBasis) = runContinuationSliceCall(
                    subChunk = subChunk,
                    winStartMs = resumeStartMs,
                    winEndMs = activeChunk.durationMs,
                    snippet = snippet
                ) ?: break
                val parsedCont = runCatching {
                    parseStructuredChunkJsonDetailed(
                        rawJson = contResp.rawJson,
                        chunkOffsetMs = parsedBasis.offsetMs,
                        chunkDurationMs = parsedBasis.durationMs
                    )
                }.getOrNull() ?: break
                if (mergedLang.isBlank() && parsedCont.detectedLanguage.isNotBlank()) {
                    mergedLang = parsedCont.detectedLanguage
                }
                val minKeepAbsMs = activeChunk.offsetMs + (resumeStartMs - 1_500L).coerceAtLeast(0L)
                val tailCues = parsedCont.cues.filter { it.endMs >= minKeepAbsMs }
                val prevLastAbsEndMs = mergedCues.maxOfOrNull { it.endMs } ?: 0L
                mergedCues = sanitizeAndSortCues(mergedCues + tailCues)
                val newLastAbsEndMs = mergedCues.maxOfOrNull { it.endMs } ?: 0L
                if (mergedCues.isNotEmpty() && onLivePartial != null) {
                    onLivePartial(mergedLang, mergedCues)
                }
                val contTruncated = parsedCont.wasTruncated ||
                    contResp.finishReason.equals("MAX_TOKENS", ignoreCase = true)
                val newLocalEndMs = (newLastAbsEndMs - activeChunk.offsetMs).coerceAtLeast(0L)
                if (!contTruncated || (activeChunk.durationMs - newLocalEndMs) <= 4_000L) {
                    isStillTruncated = false
                    break
                }
                if (newLastAbsEndMs <= prevLastAbsEndMs + 1_000L) {
                    break
                }
            }
            if (isStillTruncated) {
                val lastLocalEndMs = mergedCues.maxOfOrNull { (it.endMs - activeChunk.offsetMs).coerceAtLeast(0L) } ?: 0L
                if ((activeChunk.durationMs - lastLocalEndMs) > 6_000L) {
                    val stopTime = formatVttTimestamp(activeChunk.offsetMs + lastLocalEndMs)
                    throw TruncatedSubtitleChunkException(
                        detectedLanguage = mergedLang,
                        salvagedCues = mergedCues,
                        message = "Subtitle stream stopped early near $stopTime. Tap Retry Missing."
                    )
                }
            }
        }

        return mergedLang to mergedCues
    }

    private enum class SubtitleEngineBackend {
        FIREBASE,
        CLOUDFLARE_AI,
        API_KEY_POOL
    }

    private data class EngineCallResponse(
        val rawJson: String,
        val finishReason: String = "",
        val backend: SubtitleEngineBackend = SubtitleEngineBackend.FIREBASE
    )

    internal fun isMalformedMediaInputError(e: Throwable): Boolean {
        val message = e.message.orEmpty().lowercase(Locale.US)
        val causeMessage = e.cause?.message.orEmpty().lowercase(Locale.US)
        val combined = "$message $causeMessage"
        return "unable to process input" in combined ||
            "empty, corrupted, or malformed" in combined ||
            "file_error_parsing" in combined ||
            "avcodec" in combined ||
            "cannot decode" in combined ||
            "failed to decode" in combined ||
            "invalid media" in combined ||
            ("malformed" in combined && ("media" in combined || "audio" in combined || "file" in combined || "input" in combined)) ||
            ("corrupted" in combined && ("media" in combined || "audio" in combined || "file" in combined || "input" in combined)) ||
            "unsupported mime" in combined ||
            "unsupported audio" in combined
    }

    internal fun isAppCheckOrAuthFailure(e: Throwable): Boolean {
        val message = e.message.orEmpty().lowercase(Locale.US)
        val causeMessage = e.cause?.message.orEmpty().lowercase(Locale.US)
        val combined = "$message $causeMessage"
        return "app check" in combined ||
            "appcheck" in combined ||
            "recaptcha" in combined ||
            "attestation" in combined ||
            "permission_denied" in combined ||
            "unauthenticated" in combined ||
            HTTP_401_REGEX.containsMatchIn(combined) ||
            HTTP_403_REGEX.containsMatchIn(combined)
    }

    /**
     * Determines whether a Firebase AI model call failure should automatically fail over to the
     * secondary/tertiary Gemini model (for example, HTTP 400 schema/thinking mismatches,
     * serialization/empty-stream errors, or transient 429/503 errors) while still letting fatal
     * API-key/auth errors and malformed-media errors take their dedicated recovery paths first.
     */
    internal fun shouldFailoverFirebaseModelError(e: Exception): Boolean {
        if (isTransientAiFailure(e)) return true
        if (isMalformedMediaInputError(e)) return false
        val message = e.message.orEmpty().lowercase(Locale.US)
        if ("api key not valid" in message || "api_key_invalid" in message) return false
        if (isAppCheckOrAuthFailure(e)) return false
        val clsName = e.javaClass.simpleName.lowercase(Locale.US)
        return "serialization" in clsName ||
            "invalidstate" in clsName ||
            "promptblocked" in clsName ||
            "response" in clsName ||
            "schema" in message ||
            "thinking" in message ||
            "model" in message ||
            "400" in message
    }

    private fun isTransientAiFailure(e: Exception): Boolean {
        // Respect API key pool cooldowns immediately instead of amplifying 429 storms.
        if (e is ApiKeyPoolExhaustedException) {
            return false
        }
        if (e is RequestTimeoutException || e is QuotaExceededException) {
            return true
        }
        val clsName = e.javaClass.simpleName.lowercase(Locale.US)
        if ("responsestopped" in clsName || clsName == "unknownexception") {
            return true
        }
        val message = e.message.orEmpty().lowercase(Locale.US)
        if (e is org.json.JSONException || "empty subtitle response" in message) {
            return true
        }
        if ("app check" in message || "api key not valid" in message || "api_key_invalid" in message) {
            return false
        }
        if (e is ServerException) {
            val isThinkingMismatch = "thinkingconfig" in message ||
                "thinking_config" in message ||
                "thinking level" in message
            if (NON_TRANSIENT_HTTP_STATUS_REGEX.containsMatchIn(message) && "404" !in message && !isThinkingMismatch) {
                return false
            }
            return TRANSIENT_HTTP_STATUS_REGEX.containsMatchIn(message) ||
                "404" in message ||
                "not found" in message ||
                "not supported" in message ||
                isThinkingMismatch ||
                TRANSIENT_SERVER_ERROR_PHRASES.any { phrase -> phrase in message }
        }
        return TRANSIENT_HTTP_STATUS_REGEX.containsMatchIn(message) ||
            "404" in message ||
            "not found" in message ||
            "not supported" in message ||
            "thinkingconfig" in message ||
            "thinking_config" in message ||
            "thinking level" in message ||
            TRANSIENT_SERVER_ERROR_PHRASES.any { phrase -> phrase in message }
    }

    private suspend fun <T> runWithFallback(
        block: suspend (GenerativeModel) -> T
    ): T {
        try {
            return withTimeout(PRIMARY_TIMEOUT_MS) { block(primaryModel) }
        } catch (e: TimeoutCancellationException) {
            currentCoroutineContext().ensureActive()
            Log.w(TAG, "Primary CC model timed out after ${PRIMARY_TIMEOUT_MS}ms; falling back", e)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            if (!isTransientAiFailure(e)) {
                throw e
            }
            Log.w(TAG, "Primary CC model hit transient failure; falling back", e)
        }
        return withTimeout(FALLBACK_TIMEOUT_MS) { block(fallbackModel) }
    }

    private data class RawCueDraft(val startVal: Double, val endVal: Double, val text: String)

    internal fun parseStructuredChunkJson(
        rawJson: String,
        chunkOffsetMs: Long,
        chunkDurationMs: Long
    ): Pair<String, List<SubtitleCue>> {
        val detailed = parseStructuredChunkJsonDetailed(rawJson, chunkOffsetMs, chunkDurationMs)
        return detailed.detectedLanguage to detailed.cues
    }

    internal fun parseStructuredChunkJsonDetailed(
        rawJson: String,
        chunkOffsetMs: Long,
        chunkDurationMs: Long
    ): ParsedChunkResult {
        val cleanedJson = extractJsonObjectText(rawJson)
        val parsedObj = runCatching { JSONObject(cleanedJson) }.getOrNull()
        if (parsedObj == null) {
            val (lang, salvaged) = salvageTruncatedChunkJson(cleanedJson, chunkOffsetMs, chunkDurationMs)
            return ParsedChunkResult(
                detectedLanguage = lang,
                cues = salvaged,
                wasTruncated = true
            )
        }
        val detectedLang = parsedObj.optString("detectedLanguage", "").trim()
        val arr = parsedObj.optJSONArray("cues")
            ?: return ParsedChunkResult(detectedLanguage = detectedLang, cues = emptyList(), wasTruncated = false)
        val drafts = ArrayList<RawCueDraft>(arr.length())
        for (i in 0 until arr.length()) {
            val item = arr.optJSONObject(i) ?: continue
            readRawCueDraft(item)?.let { drafts.add(it) }
        }
        return ParsedChunkResult(
            detectedLanguage = detectedLang,
            cues = normalizeDraftCuesForChunk(drafts, chunkOffsetMs, chunkDurationMs),
            wasTruncated = false
        )
    }

    private fun readRawCueDraft(item: JSONObject): RawCueDraft? {
        val text = cleanCueText(item.optString("text", ""))
        if (text.isBlank()) return null
        val rawStart = readJsonTimeValue(item, "startMs")
            .takeIf { it.isFinite() && it >= 0.0 }
            ?: readJsonTimeValue(item, "start_ms")
                .takeIf { it.isFinite() && it >= 0.0 }
            ?: readJsonTimeValue(item, "start")
        val rawEnd = readJsonTimeValue(item, "endMs")
            .takeIf { it.isFinite() && it >= 0.0 }
            ?: readJsonTimeValue(item, "end_ms")
                .takeIf { it.isFinite() && it >= 0.0 }
            ?: readJsonTimeValue(item, "end")
        if (!rawStart.isFinite() || rawStart < 0.0) return null
        return RawCueDraft(rawStart, rawEnd, text)
    }

    /**
     * Auto-corrects the two most common LLM subtitle timestamp bugs before anchoring cues to [chunkOffsetMs]:
     * 1) Seconds returned instead of milliseconds (e.g., 1.5..4.2 for a 15s-30s clip or 155.2 for a 180s clip) -> scales x1000.
     * 2) Episode-absolute ms returned instead of chunk-relative ms -> subtracts chunkOffsetMs.
     */
    private fun normalizeDraftCuesForChunk(
        drafts: List<RawCueDraft>,
        chunkOffsetMs: Long,
        chunkDurationMs: Long
    ): List<SubtitleCue> {
        if (drafts.isEmpty()) return emptyList()
        val maxStartLocalMs = (chunkDurationMs - 150L).coerceAtLeast(0L)
        val maxEndLocalMs = (chunkDurationMs + 350L).coerceAtLeast(1_000L)
        val chunkSecCeil = (chunkDurationMs / 1000.0) + 4.0
        val episodeAbsSecCeil = ((chunkOffsetMs + chunkDurationMs) / 1000.0) + 6.0

        val maxEndVal = drafts.maxOf { maxOf(it.startVal, if (it.endVal.isFinite() && it.endVal > 0.0) it.endVal else it.startVal) }
        val hasSecondScaleCueSpan = drafts.any { d ->
            val span = d.endVal - d.startVal
            d.endVal.isFinite() && span in 0.15..35.0
        }
        val allSpansLookSeconds = drafts.all { d ->
            !d.endVal.isFinite() || d.endVal <= d.startVal || (d.endVal - d.startVal) <= 45.0
        }
        val looksLikeChunkSeconds = chunkDurationMs >= 3_000L &&
            maxEndVal > 0.0 &&
            maxEndVal <= minOf(chunkSecCeil, 260.0) &&
            hasSecondScaleCueSpan &&
            allSpansLookSeconds
        val looksLikeEpisodeAbsSeconds = chunkOffsetMs >= 5_000L &&
            maxEndVal > chunkSecCeil &&
            maxEndVal <= minOf(episodeAbsSecCeil, 1_500.0) &&
            hasSecondScaleCueSpan &&
            allSpansLookSeconds
        val scale = if (looksLikeChunkSeconds || looksLikeEpisodeAbsSeconds) 1000.0 else 1.0

        val scaled = drafts.map { d ->
            val s = kotlin.math.round(d.startVal * scale).toLong()
            val e = if (d.endVal.isFinite() && d.endVal >= 0.0) kotlin.math.round(d.endVal * scale).toLong() else -1L
            Triple(s, e, d.text)
        }

        val maxTimeMs = scaled.maxOf { (s, e, _) -> if (e > s) e else s }
        val minStartMs = scaled.minOf { (s, _, _) -> s }
        val absMatches = scaled.count { (s, _, _) ->
            s in (chunkOffsetMs - 1_500L)..(chunkOffsetMs + chunkDurationMs + 2_500L)
        }
        // Only treat timestamps as episode-absolute when at least one cue clearly exceeds
        // chunkDurationMs AND cues don't start near 0ms of a chunk whose offset < duration
        // (e.g. Chunk 1 with offset=10.5s, duration=21.5s).
        val clearlyBeyondClip = maxTimeMs > chunkDurationMs + 2_000L
        val consistentWithOffsetFloor = chunkOffsetMs >= chunkDurationMs + 2_000L || minStartMs >= chunkOffsetMs - 1_500L
        val looksAlreadyAbsolute = chunkOffsetMs >= 5_000L &&
            clearlyBeyondClip &&
            consistentWithOffsetFloor &&
            (
                (scaled.size < 3 && absMatches == scaled.size) ||
                    (scaled.size >= 3 && absMatches * 3 >= scaled.size * 2)
                )

        return scaled.map { (rawStartMs, rawEndMs, text) ->
            val localStart = if (looksAlreadyAbsolute) rawStartMs - chunkOffsetMs else rawStartMs
            val localEnd = if (looksAlreadyAbsolute && rawEndMs >= 0L) rawEndMs - chunkOffsetMs else rawEndMs
            val clampedStart = localStart.coerceIn(0L, maxStartLocalMs)
            val fallbackEnd = (clampedStart + 2_000L).coerceAtMost(maxEndLocalMs)
            val clampedEnd = (if (localEnd > clampedStart) localEnd else fallbackEnd)
                .coerceIn(clampedStart + 300L, maxOf(clampedStart + 300L, maxEndLocalMs))
            SubtitleCue(
                startMs = chunkOffsetMs + clampedStart,
                endMs = chunkOffsetMs + clampedEnd,
                text = text
            )
        }
    }

    /**
     * Non-throwing incremental parser for streaming JSON tokens: extracts the detected language
     * and every completed cue object received so far so captions appear live before EOF.
     */
    internal fun extractIncrementalStreamState(
        rawStreamPrefix: String,
        chunkOffsetMs: Long,
        chunkDurationMs: Long
    ): Pair<String, List<SubtitleCue>> {
        val cleanedJson = extractJsonObjectText(rawStreamPrefix)
        return scanCompletedCueObjects(cleanedJson, chunkOffsetMs, chunkDurationMs)
    }

    /**
     * Recovers completed cue objects if a dense speech clip hit maxOutputTokens and truncated
     * the outer JSON closing brackets.
     */
    private fun salvageTruncatedChunkJson(
        cleanedJson: String,
        chunkOffsetMs: Long,
        chunkDurationMs: Long
    ): Pair<String, List<SubtitleCue>> {
        val cuesKeyIdx = cleanedJson.indexOf("\"cues\"")
        if (cuesKeyIdx < 0) {
            throw org.json.JSONException("Malformed subtitle JSON response")
        }
        if (cleanedJson.indexOf('[', cuesKeyIdx) < 0) {
            throw org.json.JSONException("Malformed subtitle cues array")
        }
        val (detectedLang, cues) = scanCompletedCueObjects(cleanedJson, chunkOffsetMs, chunkDurationMs)
        if (cues.isEmpty()) {
            throw org.json.JSONException("No salvageable cues in truncated subtitle JSON")
        }
        return detectedLang to cues
    }

    private fun scanCompletedCueObjects(
        cleanedJson: String,
        chunkOffsetMs: Long,
        chunkDurationMs: Long
    ): Pair<String, List<SubtitleCue>> {
        val detectedLang = DETECTED_LANG_JSON_REGEX.find(cleanedJson)
            ?.groupValues
            ?.getOrNull(1)
            ?.trim()
            .orEmpty()
        val cuesKeyIdx = cleanedJson.indexOf("\"cues\"")
        if (cuesKeyIdx < 0) return detectedLang to emptyList()
        val arrStart = cleanedJson.indexOf('[', cuesKeyIdx)
        if (arrStart < 0) return detectedLang to emptyList()
        val drafts = mutableListOf<RawCueDraft>()
        var i = arrStart + 1
        while (i < cleanedJson.length) {
            val objStart = cleanedJson.indexOf('{', i)
            if (objStart < 0) break
            var depth = 0
            var inString = false
            var escaped = false
            var objEnd = -1
            var j = objStart
            while (j < cleanedJson.length) {
                val c = cleanedJson[j]
                if (inString) {
                    if (escaped) {
                        escaped = false
                    } else if (c == '\\') {
                        escaped = true
                    } else if (c == '"') {
                        inString = false
                    }
                } else {
                    when (c) {
                        '"' -> inString = true
                        '{' -> depth++
                        '}' -> {
                            depth--
                            if (depth == 0) {
                                objEnd = j
                                break
                            }
                        }
                    }
                }
                j++
            }
            if (objEnd < 0) break
            val slice = cleanedJson.substring(objStart, objEnd + 1)
            runCatching { JSONObject(slice) }.getOrNull()?.let { obj ->
                readRawCueDraft(obj)?.let { drafts.add(it) }
            }
            i = objEnd + 1
        }
        return detectedLang to normalizeDraftCuesForChunk(drafts, chunkOffsetMs, chunkDurationMs)
    }

    private fun extractJsonObjectText(raw: String): String {
        val trimmed = raw.trim().removePrefix("\uFEFF")
        val unfenced = if (trimmed.startsWith("```")) {
            trimmed.substringAfter('\n', trimmed)
                .substringBeforeLast("```")
                .trim()
        } else {
            trimmed
        }
        val firstBrace = unfenced.indexOf('{')
        val lastBrace = unfenced.lastIndexOf('}')
        return if (firstBrace >= 0 && lastBrace > firstBrace) {
            unfenced.substring(firstBrace, lastBrace + 1)
        } else if (firstBrace >= 0) {
            unfenced.substring(firstBrace)
        } else {
            unfenced
        }
    }

    private val COLON_TIME_REGEX = Regex("""^(?:(\d{1,2}):)?(\d{1,2}):(\d{2})(?:[.,](\d{1,3}))?$""")

    private fun readJsonTimeValue(item: JSONObject, key: String): Double {
        if (!item.has(key) || item.isNull(key)) return -1.0
        val raw = item.opt(key) ?: return -1.0
        return when (raw) {
            is Number -> raw.toDouble().let { if (it.isFinite()) it else -1.0 }
            is String -> {
                val trimmed = raw.trim()
                trimmed.toDoubleOrNull()?.let { if (it.isFinite()) return it }
                val m = COLON_TIME_REGEX.matchEntire(trimmed)
                if (m != null) {
                    val h = m.groupValues[1].toLongOrNull() ?: 0L
                    val min = m.groupValues[2].toLongOrNull() ?: 0L
                    val sec = m.groupValues[3].toLongOrNull() ?: 0L
                    val fracRaw = m.groupValues[4]
                    val ms = when (fracRaw.length) {
                        0 -> 0L
                        1 -> (fracRaw.toLongOrNull() ?: 0L) * 100L
                        2 -> (fracRaw.toLongOrNull() ?: 0L) * 10L
                        else -> fracRaw.take(3).toLongOrNull() ?: 0L
                    }
                    (((h * 3600L) + (min * 60L) + sec) * 1000L + ms).toDouble()
                } else {
                    -1.0
                }
            }
            else -> -1.0
        }
    }

    internal fun sanitizeAndSortCues(rawCues: List<SubtitleCue>): List<SubtitleCue> {
        if (rawCues.isEmpty()) return emptyList()
        val expanded = ArrayList<SubtitleCue>(rawCues.size + 4)
        for (cue in rawCues) {
            val clean = cleanCueText(cue.text)
            if (clean.isBlank()) continue
            val start = cue.startMs.coerceAtLeast(0L)
            val end = cue.endMs.coerceAtLeast(start + 350L)
            expanded.addAll(splitOversizedCueIfNeeded(SubtitleCue(startMs = start, endMs = end, text = clean)))
        }
        if (expanded.isEmpty()) return emptyList()

        val sorted = expanded.sortedWith(compareBy<SubtitleCue> { it.startMs }.thenBy { it.endMs })

        val merged = mutableListOf<SubtitleCue>()
        for (cue in sorted) {
            val prev = merged.lastOrNull()
            if (prev != null) {
                // Deduplicate identical or overlap-boundary-echoed text from the 1.5s chunk overlap
                // without deleting legitimate repeated short exclamations separated in time ("Wait!" ... "Wait!").
                val prevNorm = normalizeForCueDedup(prev.text)
                val cueNorm = normalizeForCueDedup(cue.text)
                val isOverlappingOrTight = cue.startMs <= prev.endMs + 400L
                val exactDedupGapMs = if (prevNorm.contains(' ')) 800L else 250L
                val isSameOrOverlapDuplicate = prevNorm.isNotEmpty() && cueNorm.isNotEmpty() && (
                    (prevNorm == cueNorm && cue.startMs <= prev.endMs + exactDedupGapMs) ||
                        (isOverlappingOrTight && areOverlapDuplicateCues(prevNorm, cueNorm))
                    )
                if (isSameOrOverlapDuplicate) {
                    // Keep the fuller / more complete version of the boundary-crossing sentence
                    if (cueNorm.length > prevNorm.length + 3) {
                        val combinedStart = minOf(prev.startMs, cue.startMs)
                        val combinedEnd = maxOf(prev.endMs, cue.endMs)
                            .coerceAtMost(combinedStart + MAX_SINGLE_CUE_DURATION_MS)
                        merged[merged.lastIndex] = SubtitleCue(
                            startMs = combinedStart,
                            endMs = maxOf(combinedEnd, combinedStart + 350L),
                            text = cue.text
                        )
                    } else if (cue.endMs > prev.endMs && prevNorm == cueNorm) {
                        merged[merged.lastIndex] = SubtitleCue(
                            startMs = prev.startMs,
                            endMs = minOf(cue.endMs, prev.startMs + MAX_SINGLE_CUE_DURATION_MS),
                            text = prev.text
                        )
                    }
                    continue
                }
                // Prevent overlapping cues from flickering on screen
                if (cue.startMs < prev.endMs) {
                    val trimmedPrevEnd = maxOf(prev.startMs + 300L, cue.startMs - 1L)
                    merged[merged.lastIndex] = SubtitleCue(
                        startMs = prev.startMs,
                        endMs = trimmedPrevEnd,
                        text = prev.text
                    )
                }
            }
            val safeStart = merged.lastOrNull()?.endMs?.let { maxOf(cue.startMs, it + 1L) } ?: cue.startMs
            val safeEnd = maxOf(cue.endMs, safeStart + 350L).coerceAtMost(safeStart + MAX_SINGLE_CUE_DURATION_MS)
            merged.add(SubtitleCue(startMs = safeStart, endMs = safeEnd, text = cue.text))
        }

        // Second pass: lip-sync-preserving readability floor, gentle anti-rush slack borrowing
        // ONLY for genuinely rushed cues (< 950ms), and sub-140ms anti-flicker gap bridging.
        for (i in merged.indices) {
            val cue = merged[i]
            val nextCue = if (i + 1 < merged.size) merged[i + 1] else null
            var nextStart = nextCue?.startMs ?: Long.MAX_VALUE
            var endMs = cue.endMs
            val minReadableMs = computeComfortableDurationMs(cue.text)
            if (endMs - cue.startMs < minReadableMs) {
                val targetEnd = (cue.startMs + minReadableMs).coerceAtMost(cue.startMs + MAX_SINGLE_CUE_DURATION_MS)
                endMs = if (nextStart != Long.MAX_VALUE) {
                    minOf(targetEnd, nextStart - 1L).coerceAtLeast(endMs)
                } else {
                    targetEnd
                }
            }
            // If this cue is still genuinely rushed (< 950ms) and the next cue has generous surplus time,
            // borrow a tiny slice (<= 300ms) from the next cue's start so fast dialogue stays readable
            // without noticeably drifting onset away from the speaker.
            if (nextCue != null && (endMs - cue.startMs) < 950L) {
                val nextNeedMs = computeComfortableDurationMs(nextCue.text)
                val nextDurMs = nextCue.endMs - nextCue.startMs
                val nextSurplusMs = nextDurMs - nextNeedMs
                if (nextSurplusMs >= 600L) {
                    val deficitMs = 950L - (endMs - cue.startMs)
                    val borrowMs = minOf(deficitMs, 300L, nextSurplusMs / 3L)
                    if (borrowMs > 0L) {
                        val shiftedNextStart = nextCue.startMs + borrowMs
                        merged[i + 1] = SubtitleCue(
                            startMs = shiftedNextStart,
                            endMs = nextCue.endMs,
                            text = nextCue.text
                        )
                        nextStart = shiftedNextStart
                        endMs = maxOf(endMs, shiftedNextStart - 1L)
                    }
                }
            }
            if (nextStart != Long.MAX_VALUE) {
                val gapMs = nextStart - endMs
                if (gapMs in 2L..220L) {
                    endMs = nextStart - 1L
                }
            }
            if (endMs != cue.endMs) {
                merged[i] = SubtitleCue(startMs = cue.startMs, endMs = endMs, text = cue.text)
            }
        }
        return merged
    }

    private fun normalizeForCueDedup(text: String): String =
        text.replace('\n', ' ')
            .lowercase(Locale.US)
            .replace(Regex("""[^a-z0-9\s]"""), " ")
            .replace(MULTI_SPACE_REGEX, " ")
            .trim()

    private fun areOverlapDuplicateCues(a: String, b: String): Boolean {
        if (a == b) return true
        val shorter = if (a.length <= b.length) a else b
        val longer = if (a.length <= b.length) b else a
        // Catch truncated boundary fragments (e.g. "I told you" vs "I told you never to come back")
        if (shorter.length >= 6 && (longer.startsWith("$shorter ") || longer.endsWith(" $shorter"))) {
            return true
        }
        val wordsA = a.split(' ').filter { it.isNotEmpty() }.toSet()
        val wordsB = b.split(' ').filter { it.isNotEmpty() }.toSet()
        if (wordsA.size < 2 || wordsB.size < 2) return false
        val intersection = wordsA.count { it in wordsB }
        val minSize = minOf(wordsA.size, wordsB.size)
        return intersection * 100 >= minSize * 75
    }

    private fun computeComfortableDurationMs(text: String): Long {
        val charCount = text.replace('\n', ' ').trim().length
        return (charCount * TARGET_MS_PER_CHAR + BASE_READ_OVERHEAD_MS)
            .coerceIn(MIN_READABLE_CUE_MS, MAX_READABLE_FLOOR_MS)
    }

    /**
     * Splits oversized or multi-sentence captions into sequential, balanced portrait-mobile beats
     * (max 2 short lines / <= 54 chars each) and distributes timestamps proportionally by reading weight.
     */
    internal fun splitOversizedCueIfNeeded(
        cue: SubtitleCue,
        maxCueChars: Int = MAX_CUE_CHARS,
        maxLineChars: Int = MAX_LINE_CHARS
    ): List<SubtitleCue> {
        val rawLines = cue.text.lines().map { it.trim() }.filter { it.isNotEmpty() }
        if (rawLines.isEmpty()) return emptyList()

        val isDialogueBlock = rawLines.size >= 2 && rawLines.any { it.startsWith("- ") }
        if (isDialogueBlock) {
            val totalLen = rawLines.sumOf { it.length }
            val fitsCompactly = rawLines.size == 2 &&
                rawLines.all { it.length <= maxLineChars + 6 } &&
                totalLen <= maxCueChars + 4
            if (fitsCompactly) {
                return listOf(cue)
            }
            // Long two-speaker cue: split each turn into sequential single-speaker beats
            val beats = rawLines.flatMap { turn ->
                val cleanTurn = turn.removePrefix("- ").trim()
                splitTextIntoSubtitleBeats(cleanTurn, maxCueChars = maxCueChars)
            }
            return distributeCueBeatsOverTime(cue.startMs, cue.endMs, beats, maxLineChars)
        }

        val single = rawLines.joinToString(" ").replace(MULTI_SPACE_REGEX, " ").trim()
        val beats = splitTextIntoSubtitleBeats(single, maxCueChars = maxCueChars)
        if (beats.size <= 1) {
            val formatted = balanceSubtitleLines(single, maxLineChars = maxLineChars)
            return listOf(SubtitleCue(startMs = cue.startMs, endMs = cue.endMs, text = formatted))
        }
        return distributeCueBeatsOverTime(cue.startMs, cue.endMs, beats, maxLineChars)
    }

    private fun distributeCueBeatsOverTime(
        startMs: Long,
        endMs: Long,
        beats: List<String>,
        maxLineChars: Int
    ): List<SubtitleCue> {
        if (beats.isEmpty()) return emptyList()
        if (beats.size == 1) {
            return listOf(
                SubtitleCue(
                    startMs = startMs,
                    endMs = maxOf(endMs, startMs + 350L),
                    text = balanceSubtitleLines(beats.first(), maxLineChars = maxLineChars)
                )
            )
        }
        val weights = beats.map { beat ->
            val trimmed = beat.trim()
            val pauseBonus = when (trimmed.lastOrNull()) {
                '.', '!', '?', '…' -> 7
                ',', ';', ':', '—', '–' -> 3
                else -> 0
            }
            (trimmed.length + pauseBonus + 5).coerceAtLeast(8)
        }
        val totalWeight = weights.sum().coerceAtLeast(1)
        val rawSpanMs = (endMs - startMs).coerceAtLeast(0L)
        val totalSpanMs = maxOf(rawSpanMs, beats.size * 380L)
        val minBeatMs = minOf(500L, (totalSpanMs / beats.size).coerceAtLeast(350L))
        val out = ArrayList<SubtitleCue>(beats.size)
        var cursorStart = startMs
        var cumulativeWeight = 0
        for (idx in beats.indices) {
            cumulativeWeight += weights[idx]
            val targetEnd = if (idx == beats.lastIndex) {
                startMs + totalSpanMs
            } else {
                val proportionalEnd = startMs + (totalSpanMs * cumulativeWeight) / totalWeight
                val minEnd = cursorStart + minBeatMs
                val remainingBeats = beats.lastIndex - idx
                val maxEnd = (startMs + totalSpanMs) - remainingBeats * minBeatMs
                proportionalEnd.coerceIn(minEnd, maxOf(minEnd, maxEnd))
            }
            val safeEnd = maxOf(targetEnd, cursorStart + 350L)
            out.add(
                SubtitleCue(
                    startMs = cursorStart,
                    endMs = safeEnd,
                    text = balanceSubtitleLines(beats[idx], maxLineChars = maxLineChars)
                )
            )
            cursorStart = safeEnd + 1L
        }
        return out
    }

    private fun isSentenceBoundaryWord(word: String): Boolean {
        val trimmed = word.trim()
        if (trimmed.isEmpty()) return false
        val unquoted = trimmed.trimEnd('"', '\'', '\u201D', '\u2019', ')', ']')
        if (unquoted.isEmpty()) return false
        val last = unquoted.last()
        if (last != '.' && last != '!' && last != '?' && last != '…') return false
        if (last == '.' && unquoted.lowercase(Locale.US) in ABBREVIATION_ENDINGS) return false
        return true
    }

    private fun hasInternalSentenceBreak(single: String): Boolean {
        val words = single.split(' ').filter { it.isNotEmpty() }
        if (words.size < 4) return false
        for (i in 0 until words.lastIndex) {
            if (isSentenceBoundaryWord(words[i])) return true
        }
        return false
    }

    /**
     * Breaks a long or multi-sentence line into balanced, broadcast-length subtitle beats
     * preferring sentence boundaries, clauses, and conjunctions while avoiding orphan words.
     */
    internal fun splitTextIntoSubtitleBeats(
        singleText: String,
        maxCueChars: Int = MAX_CUE_CHARS
    ): List<String> {
        val single = singleText.replace(MULTI_SPACE_REGEX, " ").trim()
        if (single.isEmpty()) return emptyList()
        val needsMultiSentenceSplit = single.length > MULTI_SENTENCE_SPLIT_THRESHOLD &&
            hasInternalSentenceBreak(single)
        if (single.length <= maxCueChars && !needsMultiSentenceSplit) {
            return listOf(single)
        }
        val allWords = single.split(' ').filter { it.isNotEmpty() }
        if (allWords.size <= 2) return listOf(single)

        val estimatedParts = maxOf(
            2,
            kotlin.math.ceil(single.length.toDouble() / (maxCueChars - 10).coerceAtLeast(24)).toInt()
        ).coerceAtMost(8)

        val beats = mutableListOf<String>()
        var startIdx = 0
        var partsLeft = estimatedParts

        while (startIdx < allWords.size) {
            val remWords = allWords.subList(startIdx, allWords.size)
            val remText = remWords.joinToString(" ")
            val remNeedsSentenceSplit = remText.length > MULTI_SENTENCE_SPLIT_THRESHOLD &&
                hasInternalSentenceBreak(remText)
            if (remWords.size <= 2 || (remText.length <= maxCueChars && !remNeedsSentenceSplit)) {
                beats.add(remText)
                break
            }
            val effectiveParts = maxOf(
                partsLeft,
                kotlin.math.ceil(remText.length.toDouble() / maxCueChars.toDouble()).toInt()
            ).coerceAtLeast(2)
            val targetLen = (remText.length / effectiveParts).coerceIn(14, maxCueChars)

            var bestK = -1
            var bestScore = Int.MAX_VALUE
            var leftLen = 0
            for (k in 1 until remWords.size) {
                leftLen += remWords[k - 1].length + if (k > 1) 1 else 0
                val rightLen = remText.length - leftLen - 1
                if (leftLen > maxCueChars && bestK != -1) break

                var score = abs(leftLen - targetLen) * 2
                if (leftLen > maxCueChars) score += (leftLen - maxCueChars) * 14
                if (effectiveParts == 2 && rightLen > maxCueChars) {
                    score += (rightLen - maxCueChars) * 10
                }
                val leftWord = remWords[k - 1]
                val nextWordLower = remWords[k].trimStart('"', '\'', '(', '[').lowercase(Locale.US)
                val leftWordBare = leftWord.trimEnd('.', '!', '?', ',', ';', ':', '"', '\'').lowercase(Locale.US)
                val isSentenceEnd = isSentenceBoundaryWord(leftWord)
                val leftLastCh = leftWord.lastOrNull()
                val isClausePunct = !isSentenceEnd &&
                    (leftLastCh == ',' || leftLastCh == ';' || leftLastCh == ':' || leftLastCh == '—' || leftLastCh == '–')

                when {
                    isSentenceEnd -> score -= 42
                    isClausePunct -> score -= 22
                    nextWordLower in CLAUSE_STARTER_WORDS -> score -= 12
                }
                if (!isSentenceEnd && !isClausePunct && leftWordBare in WEAK_LINE_END_WORDS) {
                    score += 28
                }
                if (k == 1 && !isSentenceEnd) {
                    score += 32
                }
                if (k == remWords.size - 1 && !isSentenceBoundaryWord(remWords[k])) {
                    score += 32
                }
                if (leftLen < 10 && !isSentenceEnd) {
                    score += 18
                }
                if (score < bestScore) {
                    bestScore = score
                    bestK = k
                }
            }
            if (bestK <= 0) {
                beats.add(remText)
                break
            }
            beats.add(remWords.subList(0, bestK).joinToString(" "))
            startIdx += bestK
            partsLeft = (partsLeft - 1).coerceAtLeast(1)
        }
        return beats.filter { it.isNotBlank() }
    }

    /**
     * Binary-searches the active English caption cue at [positionMs] for crisp, zero-jank sync.
     */
    fun findActiveCue(cues: List<SubtitleCue>, positionMs: Long): SubtitleCue? {
        if (cues.isEmpty() || positionMs < 0L) return null
        var low = 0
        var high = cues.lastIndex
        while (low <= high) {
            val mid = (low + high) ushr 1
            val cue = cues[mid]
            when {
                positionMs < cue.startMs -> high = mid - 1
                positionMs > cue.endMs -> low = mid + 1
                else -> return cue
            }
        }
        return null
    }

    internal fun formatWebVtt(
        detectedLanguage: String,
        cues: List<SubtitleCue>,
        sourceNote: String = "",
        verifiedV2: Boolean = false
    ): String {
        val sb = StringBuilder(cues.size * 64 + 112)
        sb.append("WEBVTT\n")
        sb.append("NOTE EngineVersion: ").append(CURRENT_CC_CACHE_SCHEMA_VERSION).append('\n')
        if (sourceNote.isNotBlank()) {
            sb.append("NOTE Source: ").append(sourceNote.replace("\n", " ").trim()).append('\n')
        }
        if (detectedLanguage.isNotBlank()) {
            sb.append("NOTE Language: ").append(detectedLanguage.replace("\n", " ").trim()).append('\n')
        }
        if (verifiedV2) {
            sb.append("NOTE VerifiedV2: 1\n")
        }
        sb.append('\n')
        for ((idx, cue) in cues.withIndex()) {
            sb.append(idx + 1).append('\n')
            sb.append(formatVttTimestamp(cue.startMs))
                .append(" --> ")
                .append(formatVttTimestamp(cue.endMs))
                .append('\n')
            sb.append(cue.text.trim()).append("\n\n")
        }
        return sb.toString()
    }

    /**
     * Fast-path parser for locally persisted v2+ WebVTT files whose cues were already sanitized,
     * balanced, and sorted when written. Skips redundant multi-regex cue sanitization and
     * re-sorting when header + timestamp monotonicity + ASCII/Latin invariants hold, falling back
     * seamlessly to full [parseWebVtt] for legacy or modified files.
     */
    internal fun parseLocalCachedWebVtt(vttText: String): Pair<String, List<SubtitleCue>> {
        if (vttText.isBlank()) return "" to emptyList()
        val lines = vttText.replace("\r\n", "\n").replace('\r', '\n').split('\n')
        var isCurrentSchema = false
        var detectedLanguage = ""
        var headerLinesChecked = 0
        for (rawLine in lines) {
            val trimmed = rawLine.trim()
            if (trimmed.isEmpty() && headerLinesChecked > 0) break
            if (trimmed.startsWith("NOTE EngineVersion:", ignoreCase = true)) {
                val ver = trimmed.substringAfter(':').trim().toIntOrNull() ?: 0
                if (ver >= CURRENT_CC_CACHE_SCHEMA_VERSION) isCurrentSchema = true
            } else if (trimmed.startsWith("NOTE Language:", ignoreCase = true)) {
                detectedLanguage = trimmed.substringAfter(':').trim()
            }
            headerLinesChecked++
            if (headerLinesChecked >= 8) break
        }
        if (!isCurrentSchema) {
            return parseWebVtt(vttText)
        }
        val cues = ArrayList<SubtitleCue>(lines.size / 4 + 4)
        var i = 0
        var prevEndMs = -1L
        var fastPathValid = true
        while (i < lines.size) {
            val line = lines[i].trim()
            val match = VTT_TIMING_REGEX.find(line)
            if (match != null) {
                val startMs = parseVttTimeMatch(match, 1)
                val endMs = parseVttTimeMatch(match, 5)
                i++
                val textBuilder = StringBuilder()
                while (i < lines.size && lines[i].isNotBlank()) {
                    if (textBuilder.isNotEmpty()) textBuilder.append('\n')
                    textBuilder.append(lines[i].trim())
                    i++
                }
                val text = textBuilder.toString()
                if (text.isBlank() || endMs <= startMs || startMs < prevEndMs ||
                    text.indexOf('<') >= 0 || FOREIGN_SCRIPT_CHAR_REGEX.containsMatchIn(text)
                ) {
                    fastPathValid = false
                    break
                }
                cues.add(SubtitleCue(startMs = startMs, endMs = endMs, text = text))
                prevEndMs = endMs
            } else {
                i++
            }
        }
        return if (fastPathValid && cues.isNotEmpty()) {
            detectedLanguage to cues
        } else {
            parseWebVtt(vttText)
        }
    }

    internal fun parseWebVtt(vttText: String): Pair<String, List<SubtitleCue>> {
        if (vttText.isBlank()) return "" to emptyList()
        var detectedLanguage = ""
        val cues = mutableListOf<SubtitleCue>()
        val lines = vttText.replace("\r\n", "\n").replace('\r', '\n').split('\n')
        var i = 0
        while (i < lines.size) {
            val line = lines[i].trim()
            if (VTT_STYLE_OR_REGION_REGEX.containsMatchIn(line)) {
                i++
                while (i < lines.size && lines[i].isNotBlank()) {
                    i++
                }
                continue
            }
            if (line.startsWith("NOTE Language:", ignoreCase = true)) {
                detectedLanguage = line.substringAfter(':').trim()
                i++
                continue
            }
            // Skip multi-line WebVTT NOTE metadata blocks while preserving stacked NOTE Language lines.
            if (VTT_NOTE_BLOCK_REGEX.containsMatchIn(line)) {
                i++
                while (i < lines.size && lines[i].isNotBlank()) {
                    val noteLine = lines[i].trim()
                    if (noteLine.startsWith("NOTE Language:", ignoreCase = true)) {
                        detectedLanguage = noteLine.substringAfter(':').trim()
                    }
                    i++
                }
                continue
            }
            val match = VTT_TIMING_REGEX.find(line)
            if (match != null) {
                val startMs = parseVttTimeMatch(match, 1)
                val endMs = parseVttTimeMatch(match, 5)
                i++
                val textLines = mutableListOf<String>()
                while (i < lines.size && lines[i].isNotBlank()) {
                    textLines.add(lines[i].trim())
                    i++
                }
                val text = cleanCueText(textLines.joinToString("\n"))
                if (text.isNotBlank() && endMs > startMs) {
                    cues.add(SubtitleCue(startMs = startMs, endMs = endMs, text = text))
                }
            } else {
                i++
            }
        }
        return detectedLanguage to sanitizeAndSortCues(cues)
    }

    /**
     * Decodes raw `.vtt` / `.srt` file bytes with automatic UTF-8, UTF-8 BOM, UTF-16LE, and
     * UTF-16BE detection while enforcing [maxBytes].
     */
    internal fun decodeSubtitleBytes(
        bytes: ByteArray,
        maxBytes: Int = MAX_IMPORTED_SUBTITLE_CHARS
    ): String? {
        if (bytes.isEmpty() || bytes.size > maxBytes) return null
        return when {
            bytes.size >= 3 &&
                bytes[0] == 0xEF.toByte() &&
                bytes[1] == 0xBB.toByte() &&
                bytes[2] == 0xBF.toByte() -> String(bytes, 3, bytes.size - 3, Charsets.UTF_8)
            bytes.size >= 2 &&
                bytes[0] == 0xFF.toByte() &&
                bytes[1] == 0xFE.toByte() -> String(bytes, 2, bytes.size - 2, Charsets.UTF_16LE)
            bytes.size >= 2 &&
                bytes[0] == 0xFE.toByte() &&
                bytes[1] == 0xFF.toByte() -> String(bytes, 2, bytes.size - 2, Charsets.UTF_16BE)
            else -> String(bytes, Charsets.UTF_8)
        }
    }

    /**
     * Parses a user-imported `.vtt` (WebVTT) or `.srt` (SubRip) subtitle file safely.
     * Strips UTF-8 BOM, enforces a 512 KB input cap, supports both dot and comma timestamps,
     * and returns normalized English/latin cues ready for instant playback and local caching.
     */
    internal fun parseImportedSubtitleText(rawText: String): Pair<String, List<SubtitleCue>> {
        if (rawText.isBlank() || rawText.length > MAX_IMPORTED_SUBTITLE_CHARS) {
            return "" to emptyList()
        }
        val cleaned = rawText.removePrefix("\uFEFF")
        val (lang, cues) = parseWebVtt(cleaned)
        return lang.ifBlank { "Imported" } to cues
    }

    /**
     * Saves a manually imported subtitle track locally (online cache + optional offline bundle),
     * cancels any in-flight AI generation for that episode, persists the built-in verdict override,
     * and optionally shares it to Cloud CC on Personal Edition only.
     */
    fun cacheImportedSubtitles(
        context: Context,
        videoId: Int,
        epNum: Int,
        detectedLanguage: String,
        cues: List<SubtitleCue>,
        offlineEpisodeDir: File? = null
    ): EpisodeSubtitleTrack? {
        if (videoId <= 0 || epNum <= 0 || cues.isEmpty()) return null
        val key = cacheKey(videoId, epNum)
        cancelInFlightGeneration(videoId, epNum, "Replaced by manual subtitle import")
        partialCheckpoints.remove(key)
        BuiltInSubtitleDetector.clearVerdictForForceRegenerate(context, videoId, epNum)
        BuiltInSubtitleDetector.markVerdict(context, videoId, epNum, hasBuiltInCc = false)

        val safeLang = CloudSubtitleRepository.sanitizeSharedLanguage(detectedLanguage.ifBlank { "Imported" })
        val onlineFile = onlineSubtitleFile(context, videoId, epNum)
        val savedOnline = saveSubtitlesToFile(onlineFile, safeLang, cues, sourceNote = SOURCE_NOTE_MANUAL)
        val savedOffline = if (offlineEpisodeDir != null) {
            saveSubtitlesToFile(offlineSubtitleFile(offlineEpisodeDir), safeLang, cues, sourceNote = SOURCE_NOTE_MANUAL)
        } else {
            false
        }
        if (!savedOnline && !savedOffline) return null
        maybePruneOnlineSubtitleCache(context)

        val track = EpisodeSubtitleTrack(
            videoId = videoId,
            epNum = epNum,
            detectedLanguage = safeLang,
            cues = cues,
            isGenerating = false,
            isPartial = false,
            sourceLabel = "Imported",
            isFromOfflineBundle = savedOffline
        )
        putMemoryCache(key, track)
        CloudSubtitleRepository.tryUploadIfPersonalAsync(
            context = context,
            videoId = videoId,
            epNum = epNum,
            detectedLanguage = safeLang,
            cues = cues
        )
        return track
    }

    data class BulkSubtitleImportResult(
        val importedCount: Int,
        val skippedCount: Int,
        val importedKeys: List<Pair<Int, Int>> = emptyList()
    )

    internal const val MIN_SUBTITLE_OFFSET_MS = -10_000L
    internal const val MAX_SUBTITLE_OFFSET_MS = 10_000L
    internal const val LIBRARY_BACKUP_ENTRY_NAME = "aurastream_library_backup.json"

    internal fun clampSubtitleOffsetMs(offsetMs: Long): Long =
        offsetMs.coerceIn(MIN_SUBTITLE_OFFSET_MS, MAX_SUBTITLE_OFFSET_MS)

    /**
     * Shifts subtitle cue timestamps by [offsetMs] (+ delays captions, - advances captions)
     * while preserving chronological monotonicity and non-overlapping positive durations.
     */
    fun shiftSubtitleCues(
        cues: List<SubtitleCue>,
        offsetMs: Long
    ): List<SubtitleCue> {
        if (offsetMs == 0L || cues.isEmpty()) return cues
        val out = ArrayList<SubtitleCue>(cues.size)
        var prevEndMs = -1L
        for (cue in cues) {
            val shiftedEnd = cue.endMs + offsetMs
            if (shiftedEnd <= 0L) continue
            val baseStart = (cue.startMs + offsetMs).coerceAtLeast(0L)
            val safeStart = if (prevEndMs >= 0L) maxOf(baseStart, prevEndMs + 1L) else baseStart
            val safeEnd = maxOf(shiftedEnd, safeStart + 200L)
            out.add(SubtitleCue(startMs = safeStart, endMs = safeEnd, text = cue.text))
            prevEndMs = safeEnd
        }
        return out
    }

    /**
     * Applies user per-line text fixes (dropping any cue intentionally cleared to blank)
     * combined with [offsetMs] timing shift.
     */
    fun applyCueEditsAndOffset(
        cues: List<SubtitleCue>,
        editedTextsByIndex: Map<Int, String>,
        offsetMs: Long = 0L
    ): List<SubtitleCue> {
        if (cues.isEmpty()) return emptyList()
        val updated = ArrayList<SubtitleCue>(cues.size)
        for ((idx, cue) in cues.withIndex()) {
            val rawOverride = editedTextsByIndex[idx]
            val finalText = if (rawOverride != null) {
                rawOverride
                    .replace("\r\n", "\n")
                    .replace('\r', '\n')
                    .lines()
                    .map { it.trim() }
                    .filter { it.isNotEmpty() }
                    .joinToString("\n")
                    .take(320)
            } else {
                cue.text
            }
            if (finalText.isBlank()) continue
            updated.add(cue.copy(text = finalText))
        }
        return shiftSubtitleCues(updated, offsetMs)
    }

    /**
     * Saves manually synced or line-edited subtitles back to durable storage (and offline bundle
     * when downloaded), updating in-memory cache immediately.
     */
    fun saveEditedEpisodeSubtitles(
        context: Context,
        videoId: Int,
        epNum: Int,
        detectedLanguage: String,
        cues: List<SubtitleCue>,
        offlineEpisodeDir: File? = null
    ): EpisodeSubtitleTrack? {
        if (videoId <= 0 || epNum <= 0 || cues.isEmpty()) return null
        val appCtx = context.applicationContext
        val key = cacheKey(videoId, epNum)
        cancelInFlightGeneration(videoId, epNum, "Saved subtitle edits")
        partialCheckpoints.remove(key)
        BuiltInSubtitleDetector.clearVerdictForForceRegenerate(appCtx, videoId, epNum)
        BuiltInSubtitleDetector.markVerdict(appCtx, videoId, epNum, hasBuiltInCc = false)

        val safeLang = CloudSubtitleRepository.sanitizeSharedLanguage(detectedLanguage.ifBlank { "English" })
        val onlineFile = onlineSubtitleFile(appCtx, videoId, epNum)
        val savedOnline = saveSubtitlesToFile(onlineFile, safeLang, cues, sourceNote = SOURCE_NOTE_MANUAL)
        val savedOffline = if (offlineEpisodeDir != null) {
            saveSubtitlesToFile(offlineSubtitleFile(offlineEpisodeDir), safeLang, cues, sourceNote = SOURCE_NOTE_MANUAL)
        } else {
            false
        }
        if (!savedOnline && !savedOffline) return null
        maybePruneOnlineSubtitleCache(appCtx)

        val track = EpisodeSubtitleTrack(
            videoId = videoId,
            epNum = epNum,
            detectedLanguage = safeLang,
            cues = cues,
            isGenerating = false,
            isPartial = false,
            sourceLabel = "Edited CC",
            isFromOfflineBundle = savedOffline
        )
        putMemoryCache(key, track)
        return track
    }

    enum class SubtitleExportFormat(val extension: String, val mimeType: String) {
        VTT("vtt", "text/vtt"),
        SRT("srt", "application/x-subrip"),
        ZIP("zip", "application/zip")
    }

    data class BulkSubtitleExportResult(
        val exportedCount: Int,
        val seriesCount: Int,
        val totalBytes: Long
    )

    private val ZIP_SUBTITLE_ENTRY_REGEX = Regex(
        """^([1-9][0-9]{0,11})(?:_ep|_)([1-9][0-9]{0,4})(?:_en)?\.(vtt|srt)$""",
        RegexOption.IGNORE_CASE
    )
    private const val MAX_ZIP_IMPORT_ENTRIES = 25_000
    private const val MAX_ZIP_ENTRY_BYTES = 120_000

    /**
     * Imports a bulk offline subtitle ZIP archive from raw bytes.
     * Delegates to [importSubtitlesFromZipInputStream] so parsing is fully streaming.
     */
    fun importSubtitlesFromZipBytes(
        context: Context,
        zipBytes: ByteArray
    ): BulkSubtitleImportResult {
        if (zipBytes.size < 22) return BulkSubtitleImportResult(0, 0)
        return importSubtitlesFromZipInputStream(
            context = context,
            inputStream = java.io.ByteArrayInputStream(zipBytes),
            maxZipBytes = 95L * 1024L * 1024L
        )
    }

    /**
     * Streams and imports a bulk offline subtitle ZIP archive without buffering the full archive
     * into a contiguous heap ByteArray.
     */
    internal fun importSubtitlesFromZipInputStream(
        context: Context,
        inputStream: java.io.InputStream,
        maxZipBytes: Long = 95L * 1024L * 1024L
    ): BulkSubtitleImportResult {
        var imported = 0
        var skipped = 0
        var seenEntries = 0
        val appCtx = context.applicationContext
        val buf = ByteArray(4096)
        val importedPairs = ArrayList<Pair<Int, Int>>()

        val bounded = object : java.io.FilterInputStream(java.io.BufferedInputStream(inputStream, 16 * 1024)) {
            private var bytesReadTotal = 0L
            override fun read(): Int {
                val b = super.read()
                if (b >= 0) {
                    bytesReadTotal++
                    if (bytesReadTotal > maxZipBytes) throw java.io.IOException("ZIP archive exceeds size cap")
                }
                return b
            }
            override fun read(b: ByteArray, off: Int, len: Int): Int {
                val n = super.read(b, off, len)
                if (n > 0) {
                    bytesReadTotal += n
                    if (bytesReadTotal > maxZipBytes) throw java.io.IOException("ZIP archive exceeds size cap")
                }
                return n
            }
        }

        runCatching {
            java.util.zip.ZipInputStream(bounded).use { zis ->
                while (seenEntries < MAX_ZIP_IMPORT_ENTRIES) {
                    val entry = zis.nextEntry ?: break
                    seenEntries++
                    try {
                        if (entry.isDirectory) continue
                        val rawName = entry.name.orEmpty().replace('\\', '/')
                        if (rawName.isBlank() || rawName.startsWith("/") || rawName.contains("..")) {
                            skipped++
                            continue
                        }
                        val baseName = rawName.substringAfterLast('/')
                        if (baseName.equals("manifest.json", ignoreCase = true) ||
                            baseName.equals(LIBRARY_BACKUP_ENTRY_NAME, ignoreCase = true)
                        ) {
                            continue
                        }
                        val match = ZIP_SUBTITLE_ENTRY_REGEX.matchEntire(baseName)
                        if (match == null) {
                            skipped++
                            continue
                        }
                        val videoId = match.groupValues[1].toIntOrNull()
                        val epNum = match.groupValues[2].toIntOrNull()
                        if (videoId == null || epNum == null || videoId <= 0 || epNum <= 0) {
                            skipped++
                            continue
                        }
                        val out = java.io.ByteArrayOutputStream()
                        var total = 0
                        var oversized = false
                        while (true) {
                            val read = zis.read(buf)
                            if (read <= 0) break
                            total += read
                            if (total > MAX_ZIP_ENTRY_BYTES) {
                                oversized = true
                                break
                            }
                            out.write(buf, 0, read)
                        }
                        if (oversized || total == 0) {
                            skipped++
                            continue
                        }
                        val text = decodeSubtitleBytes(out.toByteArray(), MAX_ZIP_ENTRY_BYTES)
                        if (text == null) {
                            skipped++
                            continue
                        }
                        val (lang, cues) = parseImportedSubtitleText(text)
                        if (cues.isEmpty()) {
                            skipped++
                            continue
                        }
                        val safeLang = CloudSubtitleRepository.sanitizeSharedLanguage(lang.ifBlank { "Imported" })
                        val onlineFile = onlineSubtitleFile(appCtx, videoId, epNum)
                        val key = cacheKey(videoId, epNum)
                        cancelInFlightGeneration(videoId, epNum, "Bulk ZIP import")
                        partialCheckpoints.remove(key)
                        if (saveSubtitlesToFile(onlineFile, safeLang, cues, sourceNote = SOURCE_NOTE_MANUAL)) {
                            importedPairs.add(videoId to epNum)
                            putMemoryCache(
                                key,
                                EpisodeSubtitleTrack(
                                    videoId = videoId,
                                    epNum = epNum,
                                    detectedLanguage = safeLang,
                                    cues = cues,
                                    isGenerating = false,
                                    isPartial = false,
                                    sourceLabel = "Imported"
                                )
                            )
                            imported++
                        } else {
                            skipped++
                        }
                    } finally {
                        runCatching { zis.closeEntry() }
                    }
                }
            }
        }
        if (importedPairs.isNotEmpty()) {
            BuiltInSubtitleDetector.clearBatchHasBuiltInVerdicts(appCtx, importedPairs)
        }
        if (imported > 0) {
            maybePruneOnlineSubtitleCache(appCtx)
        }
        return BulkSubtitleImportResult(
            importedCount = imported,
            skippedCount = skipped,
            importedKeys = importedPairs.distinct()
        )
    }

    internal fun formatSubRipTimestamp(totalMs: Long): String {
        val safe = totalMs.coerceAtLeast(0L)
        val hours = safe / 3_600_000L
        val minutes = (safe % 3_600_000L) / 60_000L
        val seconds = (safe % 60_000L) / 1_000L
        val millis = safe % 1_000L
        return String.format(Locale.US, "%02d:%02d:%02d,%03d", hours, minutes, seconds, millis)
    }

    internal fun formatSubRip(cues: List<SubtitleCue>): String {
        val sb = StringBuilder(cues.size * 64 + 32)
        for ((idx, cue) in cues.withIndex()) {
            sb.append(idx + 1).append('\n')
            sb.append(formatSubRipTimestamp(cue.startMs))
                .append(" --> ")
                .append(formatSubRipTimestamp(cue.endMs))
                .append('\n')
            sb.append(cue.text.trim()).append("\n\n")
        }
        return sb.toString()
    }

    fun resolveEpisodeSubtitlePayload(
        context: Context,
        videoId: Int,
        epNum: Int,
        inMemoryTrack: EpisodeSubtitleTrack? = null,
        offlineEpisodeDir: File? = null,
        offsetMs: Long = 0L
    ): Pair<String, List<SubtitleCue>>? {
        if (videoId <= 0 || epNum <= 0) return null
        val safeOffset = clampSubtitleOffsetMs(offsetMs)
        fun withOffset(lang: String, cues: List<SubtitleCue>): Pair<String, List<SubtitleCue>>? {
            val shifted = shiftSubtitleCues(cues, safeOffset)
            return if (shifted.isEmpty()) null else lang to shifted
        }
        if (inMemoryTrack != null && inMemoryTrack.cues.isNotEmpty()) {
            return withOffset(inMemoryTrack.detectedLanguage.ifBlank { "English" }, inMemoryTrack.cues)
        }
        val appCtx = context.applicationContext
        val memKey = cacheKey(videoId, epNum)
        val mem = synchronized(memoryCacheLock) { memoryCache[memKey] }
        if (mem != null && mem.cues.isNotEmpty() && !mem.isGenerating) {
            return withOffset(mem.detectedLanguage.ifBlank { "English" }, mem.cues)
        }
        val candidateFiles = listOfNotNull(
            offlineEpisodeDir?.let { offlineSubtitleFile(it) },
            onlineSubtitleFileReadOnly(appCtx, videoId, epNum),
            File(legacyCacheSubtitleDir(appCtx), "${videoId}_${epNum}.vtt"),
            File(legacyCacheSubtitleDir(appCtx), "${videoId}_ep${epNum}_en.vtt")
        )
        for (file in candidateFiles) {
            if (!file.isFile || file.length() <= 12L) continue
            val parsed = runCatching { parseLocalCachedWebVtt(file.readText(Charsets.UTF_8)) }.getOrNull()
            if (parsed != null && parsed.second.isNotEmpty()) {
                return withOffset(parsed.first.ifBlank { "English" }, parsed.second)
            }
        }
        val packTrack = loadFromCuratedR2PackZip(appCtx, videoId, epNum)
        if (packTrack != null && packTrack.cues.isNotEmpty()) {
            return withOffset(packTrack.detectedLanguage.ifBlank { "English" }, packTrack.cues)
        }
        return null
    }

    private fun writeSingleEpisodeSubtitleBytes(
        lang: String,
        cues: List<SubtitleCue>,
        videoId: Int,
        epNum: Int,
        format: SubtitleExportFormat,
        outputStream: java.io.OutputStream
    ) {
        when (format) {
            SubtitleExportFormat.VTT -> {
                val text = formatWebVtt(detectedLanguage = lang, cues = cues, sourceNote = SOURCE_NOTE_MANUAL)
                outputStream.write(text.toByteArray(Charsets.UTF_8))
                outputStream.flush()
            }
            SubtitleExportFormat.SRT -> {
                val text = formatSubRip(cues)
                outputStream.write(text.toByteArray(Charsets.UTF_8))
                outputStream.flush()
            }
            SubtitleExportFormat.ZIP -> {
                val vttBytes = formatWebVtt(detectedLanguage = lang, cues = cues, sourceNote = SOURCE_NOTE_MANUAL)
                    .toByteArray(Charsets.UTF_8)
                val seriesObj = JSONObject().put(videoId.toString(), JSONArray().put(epNum))
                val manifestJson = JSONObject()
                    .put("v", 2)
                    .put("totalSeries", 1)
                    .put("totalEpisodes", 1)
                    .put("series", seriesObj)
                    .toString()
                ZipOutputStream(java.io.BufferedOutputStream(outputStream, 16 * 1024)).use { zos ->
                    zos.putNextEntry(ZipEntry("${videoId}_ep${epNum}_en.vtt"))
                    zos.write(vttBytes)
                    zos.closeEntry()
                    zos.putNextEntry(ZipEntry("manifest.json"))
                    zos.write(manifestJson.toByteArray(Charsets.UTF_8))
                    zos.closeEntry()
                    zos.finish()
                }
            }
        }
    }

    suspend fun writeEpisodeSubtitleToUri(
        context: Context,
        videoId: Int,
        epNum: Int,
        inMemoryTrack: EpisodeSubtitleTrack? = null,
        offlineEpisodeDir: File? = null,
        uri: android.net.Uri,
        format: SubtitleExportFormat = SubtitleExportFormat.VTT,
        offsetMs: Long = 0L
    ): Int = withContext(Dispatchers.IO) {
        val appCtx = context.applicationContext
        val payload = resolveEpisodeSubtitlePayload(
            context = appCtx,
            videoId = videoId,
            epNum = epNum,
            inMemoryTrack = inMemoryTrack,
            offlineEpisodeDir = offlineEpisodeDir,
            offsetMs = offsetMs
        ) ?: return@withContext 0
        val (lang, cues) = payload
        if (cues.isEmpty()) return@withContext 0
        val ok = runCatching {
            val mode = if (format == SubtitleExportFormat.ZIP) "w" else "wt"
            appCtx.contentResolver.openOutputStream(uri, mode)?.use { out ->
                writeSingleEpisodeSubtitleBytes(lang, cues, videoId, epNum, format, out)
                true
            } ?: false
        }.getOrDefault(false)
        if (ok) cues.size else -1
    }

    /**
     * Writes an episode's resolved subtitle payload (`.vtt`, `.srt`, or `.zip`) into `cacheDir/cc_shares/`
     * so it can be shared directly via [androidx.core.content.FileProvider].
     */
    suspend fun prepareShareableEpisodeSubtitleFile(
        context: Context,
        videoId: Int,
        epNum: Int,
        inMemoryTrack: EpisodeSubtitleTrack? = null,
        offlineEpisodeDir: File? = null,
        format: SubtitleExportFormat = SubtitleExportFormat.ZIP,
        offsetMs: Long = 0L
    ): Pair<File, Int>? = withContext(Dispatchers.IO) {
        val appCtx = context.applicationContext
        val payload = resolveEpisodeSubtitlePayload(
            context = appCtx,
            videoId = videoId,
            epNum = epNum,
            inMemoryTrack = inMemoryTrack,
            offlineEpisodeDir = offlineEpisodeDir,
            offsetMs = offsetMs
        ) ?: return@withContext null
        val (lang, cues) = payload
        if (cues.isEmpty()) return@withContext null
        val shareDir = File(appCtx.cacheDir, "cc_shares").apply { mkdirs() }
        // Keep cc_shares bounded cleanly so repeated shares never accumulate junk files
        shareDir.listFiles()
            ?.filter { it.isFile && System.currentTimeMillis() - it.lastModified() > 30L * 60_000L }
            ?.forEach { runCatching { it.delete() } }
        val fileName = "aurastream_${videoId}_ep${epNum}.${format.extension}"
        val outFile = File(shareDir, fileName)
        val tmpFile = File(shareDir, "$fileName.${System.nanoTime()}.tmp")
        val ok = runCatching {
            tmpFile.outputStream().use { out ->
                writeSingleEpisodeSubtitleBytes(lang, cues, videoId, epNum, format, out)
            }
            if (outFile.exists()) outFile.delete()
            tmpFile.renameTo(outFile) || (tmpFile.copyTo(outFile, overwrite = true).let { true })
        }.getOrDefault(false)
        if (tmpFile.exists()) runCatching { tmpFile.delete() }
        if (ok && outFile.isFile && outFile.length() > 0L) outFile to cues.size else null
    }

    internal fun readLibraryBackupJsonFromZipInputStream(
        inputStream: java.io.InputStream,
        maxZipBytes: Long = 95L * 1024L * 1024L
    ): String? {
        val buf = ByteArray(4096)
        val bounded = object : java.io.FilterInputStream(java.io.BufferedInputStream(inputStream, 16 * 1024)) {
            private var bytesReadTotal = 0L
            override fun read(): Int {
                val b = super.read()
                if (b >= 0 && ++bytesReadTotal > maxZipBytes) throw java.io.IOException("ZIP archive exceeds size cap")
                return b
            }
            override fun read(b: ByteArray, off: Int, len: Int): Int {
                val n = super.read(b, off, len)
                if (n > 0) {
                    bytesReadTotal += n
                    if (bytesReadTotal > maxZipBytes) throw java.io.IOException("ZIP archive exceeds size cap")
                }
                return n
            }
        }
        return runCatching {
            java.util.zip.ZipInputStream(bounded).use { zis ->
                var seen = 0
                while (seen < MAX_ZIP_IMPORT_ENTRIES) {
                    val entry = zis.nextEntry ?: break
                    seen++
                    val base = entry.name.orEmpty().replace('\\', '/').substringAfterLast('/')
                    if (!entry.isDirectory && base.equals(LIBRARY_BACKUP_ENTRY_NAME, ignoreCase = true)) {
                        val out = java.io.ByteArrayOutputStream()
                        var total = 0
                        while (true) {
                            val n = zis.read(buf)
                            if (n <= 0) break
                            total += n
                            if (total > 2 * 1024 * 1024) return@use null
                            out.write(buf, 0, n)
                        }
                        return@use out.toString(Charsets.UTF_8.name())
                    }
                    runCatching { zis.closeEntry() }
                }
                null
            }
        }.getOrNull()
    }

    internal fun exportSubtitlePackToOutputStream(
        context: Context,
        outputStream: java.io.OutputStream,
        offlineEpisodeDirs: List<Triple<Int, Int, File>> = emptyList(),
        inMemoryTracks: Collection<EpisodeSubtitleTrack> = emptyList(),
        extraEntries: Map<String, ByteArray> = emptyMap(),
        priorityVideoIds: Set<Int> = emptySet(),
        maxTotalBytes: Long = Long.MAX_VALUE
    ): BulkSubtitleExportResult {
        val appCtx = context.applicationContext
        val fileByPair = LinkedHashMap<Pair<Int, Int>, File>()
        val memoryByPair = LinkedHashMap<Pair<Int, Int>, EpisodeSubtitleTrack>()

        for ((vid, ep, dir) in offlineEpisodeDirs) {
            if (vid <= 0 || ep <= 0) continue
            val subFile = offlineSubtitleFile(dir)
            if (subFile.isFile && subFile.length() > 12L) {
                fileByPair.putIfAbsent(vid to ep, subFile)
            }
        }
        for (ref in listDurableLocalSubtitles(appCtx)) {
            if (ref.file.isFile && ref.file.length() > 12L) {
                fileByPair.putIfAbsent(ref.videoId to ref.epNum, ref.file)
            }
        }
        for (track in inMemoryTracks) {
            if (track.videoId > 0 && track.epNum > 0 && track.cues.isNotEmpty()) {
                val pair = track.videoId to track.epNum
                if (!fileByPair.containsKey(pair)) {
                    memoryByPair.putIfAbsent(pair, track)
                }
            }
        }
        val allPairs = (fileByPair.keys + memoryByPair.keys)
            .distinct()
            .sortedWith(
                compareByDescending<Pair<Int, Int>> { it.first in priorityVideoIds }
                    .thenBy { it.first }
                    .thenBy { it.second }
            )
        if (allPairs.isEmpty() && extraEntries.isEmpty()) return BulkSubtitleExportResult(0, 0, 0L)

        var countedBytes = 0L
        val countingStream = object : java.io.FilterOutputStream(java.io.BufferedOutputStream(outputStream, 16 * 1024)) {
            override fun write(b: Int) {
                out.write(b)
                countedBytes++
            }
            override fun write(b: ByteArray, off: Int, len: Int) {
                out.write(b, off, len)
                countedBytes += len.toLong()
            }
        }

        val exportedSeries = TreeMap<Int, MutableList<Int>>()
        var exportedCount = 0
        val extraReservedBytes = extraEntries.values.sumOf { it.size.toLong() + 128L } + 8_192L
        ZipOutputStream(countingStream).use { zos ->
            for (pair in allPairs) {
                val (vid, ep) = pair
                val rawBytes: ByteArray? = fileByPair[pair]?.let { f ->
                    runCatching {
                        val txt = f.readText(Charsets.UTF_8)
                        if (txt.isNotBlank()) txt.toByteArray(Charsets.UTF_8) else null
                    }.getOrNull()
                } ?: memoryByPair[pair]?.let { tr ->
                    formatWebVtt(
                        detectedLanguage = tr.detectedLanguage.ifBlank { "English" },
                        cues = tr.cues
                    ).toByteArray(Charsets.UTF_8)
                }
                if (rawBytes == null || rawBytes.size <= 12 || rawBytes.size > MAX_ZIP_ENTRY_BYTES) continue
                if (maxTotalBytes < Long.MAX_VALUE &&
                    exportedCount > 0 &&
                    countedBytes + (rawBytes.size / 2L) + extraReservedBytes >= maxTotalBytes
                ) {
                    break
                }
                zos.putNextEntry(ZipEntry("${vid}_ep${ep}_en.vtt"))
                zos.write(rawBytes)
                zos.closeEntry()
                exportedSeries.getOrPut(vid) { mutableListOf() }.add(ep)
                exportedCount++
            }
            if (exportedCount > 0) {
                val seriesObj = JSONObject()
                for ((vid, eps) in exportedSeries) {
                    val arr = JSONArray()
                    eps.sorted().forEach { arr.put(it) }
                    seriesObj.put(vid.toString(), arr)
                }
                val manifestJson = JSONObject()
                    .put("v", 2)
                    .put("totalSeries", exportedSeries.size)
                    .put("totalEpisodes", exportedCount)
                    .put("series", seriesObj)
                    .toString()
                zos.putNextEntry(ZipEntry("manifest.json"))
                zos.write(manifestJson.toByteArray(Charsets.UTF_8))
                zos.closeEntry()
            }
            for ((entryName, entryBytes) in extraEntries) {
                if (entryName.isBlank() || entryBytes.isEmpty()) continue
                zos.putNextEntry(ZipEntry(entryName))
                zos.write(entryBytes)
                zos.closeEntry()
            }
            zos.finish()
        }
        return BulkSubtitleExportResult(
            exportedCount = exportedCount,
            seriesCount = exportedSeries.size,
            totalBytes = countedBytes
        )
    }

    suspend fun exportSubtitlePackToUri(
        context: Context,
        uri: android.net.Uri,
        offlineEpisodeDirs: List<Triple<Int, Int, File>> = emptyList(),
        inMemoryTracks: Collection<EpisodeSubtitleTrack> = emptyList(),
        extraEntries: Map<String, ByteArray> = emptyMap()
    ): BulkSubtitleExportResult = withContext(Dispatchers.IO) {
        val appCtx = context.applicationContext
        runCatching {
            appCtx.contentResolver.openOutputStream(uri, "w")?.use { out ->
                exportSubtitlePackToOutputStream(
                    context = appCtx,
                    outputStream = out,
                    offlineEpisodeDirs = offlineEpisodeDirs,
                    inMemoryTracks = inMemoryTracks,
                    extraEntries = extraEntries
                )
            } ?: BulkSubtitleExportResult(0, 0, 0L)
        }.getOrDefault(BulkSubtitleExportResult(0, 0, -1L))
    }

    /**
     * Reads and imports a bulk offline subtitle `.zip` archive from a SAF content Uri using streaming I/O.
     */
    suspend fun importSubtitlePackFromUri(
        context: Context,
        uri: android.net.Uri
    ): BulkSubtitleImportResult = withContext(Dispatchers.IO) {
        val appCtx = context.applicationContext
        runCatching {
            appCtx.contentResolver.openInputStream(uri)?.use { input ->
                importSubtitlesFromZipInputStream(appCtx, input, maxZipBytes = 95L * 1024L * 1024L)
            } ?: BulkSubtitleImportResult(0, 0)
        }.getOrDefault(BulkSubtitleImportResult(0, 0))
    }

    internal const val MAX_IMPORTED_SUBTITLE_CHARS = 512 * 1024

    private fun parseVttTimeMatch(match: MatchResult, startGroup: Int): Long {
        val h = match.groupValues[startGroup].toLongOrNull() ?: 0L
        val m = match.groupValues[startGroup + 1].toLongOrNull() ?: 0L
        val s = match.groupValues[startGroup + 2].toLongOrNull() ?: 0L
        val rawMs = match.groupValues[startGroup + 3]
        val ms = if (rawMs.isEmpty()) 0L else rawMs.padEnd(3, '0').toLongOrNull() ?: 0L
        return ((h * 3600L) + (m * 60L) + s) * 1000L + ms
    }

    internal fun formatVttTimestamp(totalMs: Long): String {
        val safe = totalMs.coerceAtLeast(0L)
        val hours = safe / 3_600_000L
        val minutes = (safe % 3_600_000L) / 60_000L
        val seconds = (safe % 60_000L) / 1_000L
        val millis = safe % 1_000L
        return String.format(Locale.US, "%02d:%02d:%02d.%03d", hours, minutes, seconds, millis)
    }

    internal fun cleanCueText(raw: String): String {
        val cleanedLines = raw
            .replace("\r", "")
            .lines()
            .map { line ->
                line
                    .replace(ASS_OVERRIDE_TAG_REGEX, "")
                    .replace(HTML_TAG_REGEX, "")
                    .replace(INLINE_NON_SPEECH_REGEX, " ")
                    .trim()
                    .replace(LEADING_TIMESTAMP_REGEX, "")
                    .replace(GENERIC_SPEAKER_LABEL_REGEX, "")
                    .replace(Regex("""^(?:-\s+){2,}"""), "- ")
                    .replace(Regex("\\s+"), " ")
                    .trim()
            }
            .filter { line ->
                line.isNotEmpty() &&
                    !PURE_NON_SPEECH_LINE_REGEX.matches(line) &&
                    !isHallucinationOrAdBumperLine(line)
            }

        if (cleanedLines.isEmpty()) return ""
        val isDialogueTurns = cleanedLines.size >= 2 && cleanedLines.any { it.startsWith("- ") }
        if (isDialogueTurns) {
            val filteredTurns = cleanedLines
                .mapNotNull { line ->
                    val hasDash = line.startsWith("- ")
                    val body = if (hasDash) line.removePrefix("- ").trim() else line
                    if (isHallucinationOrAdBumperLine(body)) return@mapNotNull null
                    val cleanedBody = stripOrDropForeignScript(body)
                    if (cleanedBody.isEmpty() ||
                        PURE_NON_SPEECH_LINE_REGEX.matches(cleanedBody) ||
                        isHallucinationOrAdBumperLine(cleanedBody)
                    ) {
                        null
                    } else {
                        hasDash to cleanedBody
                    }
                }
            return when (filteredTurns.size) {
                0 -> ""
                1 -> balanceSubtitleLines(filteredTurns.first().second, maxLineChars = MAX_LINE_CHARS)
                else -> filteredTurns.joinToString("\n") { (hasDash, body) ->
                    if (hasDash) "- $body" else body
                }
            }
        }
        var joined = cleanedLines.joinToString(" ").replace(MULTI_SPACE_REGEX, " ").trim()
        if ((joined.startsWith('"') && joined.endsWith('"') && joined.length > 2) ||
            (joined.startsWith('\u201C') && joined.endsWith('\u201D') && joined.length > 2)
        ) {
            joined = joined.substring(1, joined.length - 1).trim()
        }
        if (isHallucinationOrAdBumperLine(joined)) return ""
        joined = stripOrDropForeignScript(joined)
        if (joined.isEmpty() ||
            PURE_NON_SPEECH_LINE_REGEX.matches(joined) ||
            isHallucinationOrAdBumperLine(joined)
        ) return ""
        return balanceSubtitleLines(joined, maxLineChars = MAX_LINE_CHARS)
    }

    private fun normalizeFullwidthCjkPunctuation(input: String): String {
        if (input.isEmpty() || !FULLWIDTH_CJK_PUNCT_REGEX.containsMatchIn(input)) return input
        val sb = StringBuilder(input.length)
        for (ch in input) {
            when (ch) {
                '\u3000' -> sb.append(' ')
                '\u3001', '\uFF0C' -> sb.append(", ")
                '\u3002' -> sb.append(". ")
                '\uFF01' -> sb.append('!')
                '\uFF1F' -> sb.append('?')
                '\uFF1A' -> sb.append(": ")
                '\uFF1B' -> sb.append("; ")
                '\uFF08' -> sb.append('(')
                '\uFF09' -> sb.append(')')
                '\u300C', '\u300D', '\u300E', '\u300F',
                '\u3010', '\u3011', '\u300A', '\u300B' -> sb.append(' ')
                else -> sb.append(ch)
            }
        }
        return sb.toString()
    }

    /**
     * Prevents untranslated Chinese (Hanzi/Kanji/Bopomofo), Japanese (Kana/Halfwidth Kana),
     * or Korean (Hangul) script and fullwidth CJK punctuation from leaking into English CC cues.
     * Drops cues that are predominantly untranslated foreign script, and strips isolated leaked
     * tokens from otherwise English sentences.
     */
    internal fun stripOrDropForeignScript(text: String): String {
        if (text.isEmpty()) return text
        val normalizedPunct = normalizeFullwidthCjkPunctuation(text)
        if (!FOREIGN_SCRIPT_CHAR_REGEX.containsMatchIn(normalizedPunct)) {
            return if (normalizedPunct === text) {
                text
            } else {
                normalizedPunct
                    .replace(MULTI_SPACE_REGEX, " ")
                    .replace(STRAY_EDGE_PUNCT_REGEX) { m ->
                        m.groupValues[1] + m.groupValues[2] + m.groupValues[3]
                    }
                    .replace(EMPTY_BRACKETS_REGEX, "")
                    .replace(STRAY_BEFORE_TERMINAL_REGEX, "$1")
                    .trim(' ', ',', ';', ':', '-', '–', '—')
                    .trim()
            }
        }
        var foreignLetters = 0
        var latinLetters = 0
        for (ch in normalizedPunct) {
            when {
                ch in 'a'..'z' || ch in 'A'..'Z' -> latinLetters++
                isEastAsianScriptChar(ch) -> foreignLetters++
            }
        }
        val totalLetters = foreignLetters + latinLetters
        if (totalLetters == 0 || latinLetters < 2 || foreignLetters * 100 >= totalLetters * 70) {
            return ""
        }
        return normalizedPunct
            .replace(FOREIGN_SCRIPT_RUN_REGEX, " ")
            .replace(MULTI_SPACE_REGEX, " ")
            .replace(STRAY_EDGE_PUNCT_REGEX) { m ->
                m.groupValues[1] + m.groupValues[2] + m.groupValues[3]
            }
            .replace(EMPTY_BRACKETS_REGEX, "")
            .replace(STRAY_BEFORE_TERMINAL_REGEX, "$1")
            .replace(MULTI_SPACE_REGEX, " ")
            .trim(' ', ',', ';', ':', '-', '–', '—')
            .trimStart('?', '!', '.')
            .trim()
    }

    private fun isEastAsianScriptChar(ch: Char): Boolean =
        ch in '\u2E80'..'\u2FDF' ||
            ch in '\u3040'..'\u30FF' ||
            ch in '\u3100'..'\u312F' ||
            ch in '\u31A0'..'\u31BF' ||
            ch in '\u31F0'..'\u31FF' ||
            ch in '\u3400'..'\u4DBF' ||
            ch in '\u4E00'..'\u9FFF' ||
            ch in '\uAC00'..'\uD7AF' ||
            ch in '\uF900'..'\uFAFF' ||
            ch in '\uFF65'..'\uFF9F'

    /**
     * Wraps a single caption into two visually balanced cinema lines (Netflix / DramaBox pyramid style),
     * preferring clause punctuation and conjunction breaks while avoiding weak endings or single-word orphans.
     */
    internal fun balanceSubtitleLines(text: String, maxLineChars: Int = MAX_LINE_CHARS): String {
        val single = text.replace(Regex("\\s+"), " ").trim()
        if (single.length <= maxLineChars) return single
        val words = single.split(' ')
        if (words.size <= 2) return single

        var bestSplit = words.size / 2
        var bestScore = Int.MAX_VALUE
        for (k in 1 until words.size) {
            val leftLen = words.subList(0, k).sumOf { it.length } + (k - 1)
            val rightLen = words.subList(k, words.size).sumOf { it.length } + (words.size - k - 1)
            var score = abs(leftLen - rightLen)
            if (leftLen > maxLineChars) score += (leftLen - maxLineChars) * 7
            if (rightLen > maxLineChars) score += (rightLen - maxLineChars) * 7
            // Slight bottom-heavy pyramid preference (broadcast subtitle standard)
            if (leftLen > rightLen + 4) score += 4
            if (k == 1 || k == words.size - 1) score += 22
            val leftWord = words[k - 1]
            val leftLastChar = leftWord.lastOrNull()
            val leftBare = leftWord.trimEnd('.', '!', '?', ',', ';', ':', '"', '\'').lowercase(Locale.US)
            val nextWordLower = words[k].trimStart('"', '\'', '(', '[').lowercase(Locale.US)
            when (leftLastChar) {
                '.', '?', '!', ';', '—' -> score -= 16
                ',', ':' -> score -= 10
                else -> {
                    if (nextWordLower in CLAUSE_STARTER_WORDS) score -= 6
                    if (leftBare in WEAK_LINE_END_WORDS) score += 16
                }
            }
            if (score < bestScore) {
                bestScore = score
                bestSplit = k
            }
        }
        val left = words.subList(0, bestSplit).joinToString(" ")
        val right = words.subList(bestSplit, words.size).joinToString(" ")
        return "$left\n$right"
    }

    private fun normalizeLanguageName(raw: String): String {
        val cleaned = raw.trim()
        return when {
            cleaned.equals("zh", ignoreCase = true) || cleaned.contains("mandarin", ignoreCase = true) -> "Mandarin"
            cleaned.contains("cantonese", ignoreCase = true) -> "Cantonese"
            cleaned.contains("chinese", ignoreCase = true) -> "Chinese"
            cleaned.equals("ko", ignoreCase = true) || cleaned.contains("korean", ignoreCase = true) -> "Korean"
            cleaned.equals("ja", ignoreCase = true) || cleaned.contains("japanese", ignoreCase = true) -> "Japanese"
            cleaned.equals("th", ignoreCase = true) || cleaned.contains("thai", ignoreCase = true) -> "Thai"
            cleaned.equals("en", ignoreCase = true) || cleaned.contains("english", ignoreCase = true) -> "English"
            cleaned.equals("es", ignoreCase = true) || cleaned.contains("spanish", ignoreCase = true) -> "Spanish"
            cleaned.equals("vi", ignoreCase = true) || cleaned.contains("vietnamese", ignoreCase = true) -> "Vietnamese"
            cleaned.equals("hi", ignoreCase = true) || cleaned.contains("hindi", ignoreCase = true) -> "Hindi"
            cleaned.equals("id", ignoreCase = true) || cleaned.contains("indonesian", ignoreCase = true) -> "Indonesian"
            cleaned.equals("ms", ignoreCase = true) || cleaned.contains("malay", ignoreCase = true) -> "Malay"
            cleaned.equals("fr", ignoreCase = true) || cleaned.contains("french", ignoreCase = true) -> "French"
            cleaned.equals("pt", ignoreCase = true) || cleaned.contains("portuguese", ignoreCase = true) -> "Portuguese"
            cleaned.equals("tl", ignoreCase = true) || cleaned.contains("tagalog", ignoreCase = true) || cleaned.contains("filipino", ignoreCase = true) -> "Filipino"
            cleaned.equals("ru", ignoreCase = true) || cleaned.contains("russian", ignoreCase = true) -> "Russian"
            cleaned.equals("ar", ignoreCase = true) || cleaned.contains("arabic", ignoreCase = true) -> "Arabic"
            cleaned.contains("mixed", ignoreCase = true) -> "Mixed"
            else -> cleaned.take(24)
        }
    }

    private fun selectDominantLanguage(counts: Map<String, Int>): String {
        if (counts.isEmpty()) return ""
        return counts.entries.maxByOrNull { it.value }?.key.orEmpty()
    }

    internal fun formatUserFacingError(e: Throwable): String {
        if (e is TimeoutCancellationException) {
            return "Voice CC timed out. Tap Retry CC in More."
        }
        if (e is OutOfMemoryError) {
            return "Device memory is low for Voice CC. Tap Retry CC in More."
        }
        val isPublic = GeminiApiKeyPool.currentIsPublicEdition()
        if (e is ApiKeyPoolExhaustedException) {
            val detail = GeminiApiKeyPool.redactSecrets(e.message).lowercase(Locale.US)
            return when {
                isPublic && ("rate limit" in detail || "429" in detail || "quota" in detail) ->
                    "Public API keys hit rate limit (429). Add extra keys or reset cooldowns."
                isPublic ->
                    "Public Edition needs a live Gemini or Groq API key. Open API Keys Setup."
                else ->
                    "Backup API keys hit rate limit or error. Check Settings > AI API Keys."
            }
        }
        val rawMsg = GeminiApiKeyPool.redactSecrets(e.localizedMessage.orEmpty())
        val causeMsg = GeminiApiKeyPool.redactSecrets(e.cause?.localizedMessage ?: e.cause?.message.orEmpty())
        val msg = when {
            rawMsg.contains("something unexpected happened", ignoreCase = true) && causeMsg.isNotBlank() -> causeMsg
            rawMsg.isNotBlank() -> rawMsg
            else -> causeMsg
        }
        val isExplicitAppCheck = msg.contains("app check", ignoreCase = true) ||
            msg.contains("appcheck", ignoreCase = true) ||
            msg.contains("recaptcha", ignoreCase = true) ||
            msg.contains("attestation", ignoreCase = true)
        val appCheckHint = GeminiApiKeyPool.redactSecrets(lastAppCheckInitError().orEmpty())
            .trim()
            .take(56)
            .takeIf { it.isNotBlank() }
        return when {
            msg.contains("api key not valid", ignoreCase = true) || msg.contains("api_key_invalid", ignoreCase = true) ->
                "Firebase API key is invalid in this build. Refresh Firebase config or add a backup API key."
            isExplicitAppCheck ->
                if (appCheckHint != null) {
                    "Voice CC App Check failed ($appCheckHint). Tap Retry CC or add a backup Gemini/Groq key in Settings."
                } else {
                    "Voice CC App Check failed. Tap Retry CC or add a free backup Gemini/Groq key in Settings."
                }
            !isPublic && (msg.contains("403") || msg.contains("permission_denied", ignoreCase = true)) ->
                if (appCheckHint != null) {
                    "Voice CC permission denied (403 · $appCheckHint). Tap Retry CC or add a Gemini/Groq key in Settings."
                } else {
                    "Voice CC permission denied (403). Tap Retry CC or add a free Gemini/Groq key in Settings."
                }
            !isPublic && (msg.contains("unauthenticated", ignoreCase = true) || HTTP_401_REGEX.containsMatchIn(msg)) ->
                "Voice CC authentication failed (401). Tap Retry CC or add a free Gemini/Groq key in Settings."
            msg.contains("quota", ignoreCase = true) || msg.contains("429") ->
                "AI quota reached. Add or test Gemini/Groq API keys in Settings."
            msg.contains("timeout", ignoreCase = true) || msg.contains("deadline", ignoreCase = true) ->
                "AI CC timed out on this connection. Tap Retry CC or switch network."
            isMalformedMediaInputError(e) ->
                "Could not decode this episode's audio for Voice CC. Tap Retry CC or try another episode."
            msg.contains("something unexpected happened", ignoreCase = true) ->
                if (appCheckHint != null) {
                    "Voice CC hit an unexpected AI error ($appCheckHint). Tap Retry CC or add a backup Gemini/Groq key."
                } else {
                    "Voice CC hit an unexpected AI error. Tap Retry CC or add a free backup Gemini/Groq key in Settings."
                }
            msg.isNotBlank() -> AuraSecurityGuard.maskSecretDomains(msg).take(120)
            else -> "Unable to generate English CC right now."
        }
    }

    private fun maybePruneOnlineSubtitleCache(context: Context) {
        val count = savesSinceLastPrune.incrementAndGet()
        if (count >= PRUNE_CHECK_INTERVAL || localDiskIndex.size > MAX_ONLINE_CACHE_FILES) {
            savesSinceLastPrune.set(0)
            pruneOnlineSubtitleCache(context)
        }
    }

    internal fun pruneOnlineSubtitleCache(
        context: Context,
        maxFiles: Int = MAX_ONLINE_CACHE_FILES,
        maxBytes: Long = MAX_ONLINE_CACHE_BYTES
    ) {
        runCatching {
            val dir = durableSubtitleDir(context)
            if (!dir.isDirectory) return
            val now = System.currentTimeMillis()
            val vttFiles = mutableListOf<File>()
            var totalBytes = 0L
            dir.listFiles()?.forEach { file ->
                if (!file.isFile) return@forEach
                val name = file.name
                if (name.endsWith(".tmp")) {
                    if (now - file.lastModified() > STALE_TMP_FILE_MAX_AGE_MS) {
                        runCatching { file.delete() }
                    }
                } else if (name.endsWith(".vtt")) {
                    vttFiles.add(file)
                    totalBytes += file.length()
                }
            }
            if (vttFiles.size <= maxFiles && totalBytes <= maxBytes) return
            // Evict non-manual cached VTTs first so user-imported/offline pack subtitles are preserved.
            val manualFiles = mutableListOf<File>()
            val nonManualFiles = mutableListOf<File>()
            for (file in vttFiles) {
                if (readSubtitleFileSourceNote(file) == SOURCE_NOTE_MANUAL) {
                    manualFiles.add(file)
                } else {
                    nonManualFiles.add(file)
                }
            }
            var remainingFiles = vttFiles.size
            for (file in nonManualFiles.sortedBy { it.lastModified() }) {
                if (remainingFiles <= maxFiles && totalBytes <= maxBytes) break
                val len = file.length()
                if (runCatching { file.delete() }.getOrDefault(false)) {
                    remainingFiles--
                    totalBytes -= len
                    LOCAL_SUBTITLE_FILE_REGEX.matchEntire(file.name)?.let { match ->
                        val vid = match.groupValues[1].toIntOrNull()
                        val ep = match.groupValues[2].toIntOrNull()
                        if (vid != null && ep != null) {
                            localDiskIndex.remove(cacheKey(vid, ep))
                        }
                    }
                }
            }
            // Only trim manual/pack entries above a high safety ceiling (25,000 files / 192 MB).
            val manualCeilingFiles = maxOf(maxFiles, MAX_ZIP_IMPORT_ENTRIES)
            val manualCeilingBytes = maxOf(maxBytes, 192L * 1024L * 1024L)
            if (remainingFiles > manualCeilingFiles || totalBytes > manualCeilingBytes) {
                for (file in manualFiles.sortedBy { it.lastModified() }) {
                    if (remainingFiles <= manualCeilingFiles && totalBytes <= manualCeilingBytes) break
                    val len = file.length()
                    if (runCatching { file.delete() }.getOrDefault(false)) {
                        remainingFiles--
                        totalBytes -= len
                        LOCAL_SUBTITLE_FILE_REGEX.matchEntire(file.name)?.let { match ->
                            val vid = match.groupValues[1].toIntOrNull()
                            val ep = match.groupValues[2].toIntOrNull()
                            if (vid != null && ep != null) {
                                localDiskIndex.remove(cacheKey(vid, ep))
                            }
                        }
                    }
                }
            }
        }
    }

    fun cacheStats(context: Context): Pair<Long, Int> {
        var totalBytes = 0L
        var count = 0
        val seenNames = HashSet<String>()
        listOf(durableSubtitleDir(context), legacyCacheSubtitleDir(context)).forEach { dir ->
            if (dir.isDirectory) {
                dir.listFiles()?.forEach { f ->
                    if (f.isFile && f.length() > 12L && f.name.endsWith(".vtt") && seenNames.add(f.name)) {
                        totalBytes += f.length()
                        count++
                    }
                }
            }
        }
        return totalBytes to count
    }

    fun clearOnlineCache(context: Context): Long {
        synchronized(memoryCacheLock) {
            memoryCache.clear()
        }
        partialCheckpoints.clear()
        localDiskIndex.clear()
        localDiskIndexReady = false
        localDiskIndexDirPath = null
        migrationCheckedForSession = false
        savesSinceLastPrune.set(0)
        var freedBytes = 0L
        listOf(durableSubtitleDir(context), legacyCacheSubtitleDir(context)).forEach { dir ->
            if (dir.isDirectory) {
                dir.listFiles()?.forEach { f ->
                    if (f.isFile) {
                        val len = f.length()
                        if (f.delete()) freedBytes += len
                    }
                }
            }
        }
        return freedBytes
    }

    fun evictFromMemory(videoId: Int, epNum: Int) {
        val key = cacheKey(videoId, epNum)
        synchronized(memoryCacheLock) {
            memoryCache.remove(key)
        }
        partialCheckpoints.remove(key)
    }

    fun trimMemoryCache(maxEntries: Int = 0) {
        synchronized(memoryCacheLock) {
            if (maxEntries <= 0) {
                memoryCache.clear()
                return
            }
            val iter = memoryCache.entries.iterator()
            while (iter.hasNext() && memoryCache.size > maxEntries) {
                iter.next()
                iter.remove()
            }
        }
    }

    internal fun resetForTesting() {
        synchronized(memoryCacheLock) {
            memoryCache.clear()
        }
        partialCheckpoints.clear()
        localDiskIndex.clear()
        localDiskIndexReady = false
        localDiskIndexDirPath = null
        migrationCheckedForSession = false
        savesSinceLastPrune.set(0)
        inFlightGenerations.clear()
        inFlightJobs.clear()
        inFlightProgressListeners.clear()
        inFlightLatestTracks.clear()
        _foregroundActiveCount.set(0)
        testChunkTranscriberOverride = null
        testLiveChunkTranscriberOverride = null
        testFirebaseStreamOverride = null
        testPromptedWindowOverride = null
        testAudioChunksOverride = null
        testAppCheckRefreshOverride = null
        testWavTranscodeOverride = null
        CloudflareAiClient.testEndpointOverride = null
        CloudflareAiClient.clearCooldownForTesting()
        clearFirebaseTelemetry()
        CloudSubtitleRepository.clearSessionDedupForTesting()
        EpisodeAudioExtractor.testMaxSinglePassDurationMsOverride = null
    }
}
