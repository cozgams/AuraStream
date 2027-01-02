package com.aurastream.app.data

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import android.media.MediaMetadataRetriever
import android.util.Log
import androidx.core.content.edit
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.TextRecognizer
import com.google.mlkit.vision.text.latin.TextRecognizerOptions
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import java.io.File
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import kotlin.coroutines.resume

/**
 * Zero-quota, offline, on-device burned-in English subtitle detector powered by bundled Google
 * ML Kit Text Recognition (Latin). Automatically detects baked/letterbox black bars so both
 * full-screen 9:16 videos and letterboxed 16:9-in-9:16 videos crop strictly to the lower-center
 * active subtitle band, while requiring changing multi-word English lines across multiple frames
 * so logos, episode labels, and floating domain watermarks are never misclassified as captions.
 *
 * This App Created by AAA. All rights reserved.
 */
object BuiltInSubtitleDetector {

    private const val TAG = "BuiltInSubtitleDetector"
    private const val PREFS_NAME = "aura_builtin_cc_cache"
    private const val KEY_PREFIX = "verdict_"
    private const val VERDICT_HAS_CC = 1
    private const val VERDICT_NO_CC = 2
    private const val MAX_MEMORY_ENTRIES = 1_500

    private val SAMPLE_FRACTIONS = doubleArrayOf(0.12, 0.28, 0.46, 0.64, 0.80)
    private const val MIN_FRAMES_REQUIRED_FOR_CC = 2
    private const val MIN_DISTINCT_LINES_FOR_CC = 2
    private const val CROP_TOP_WITHIN_VIDEO_FRACTION = 0.66f
    private const val CROP_HORIZONTAL_MARGIN_FRACTION = 0.06f
    private const val LETTERBOX_LUMA_THRESHOLD = 18
    private const val REMOTE_PROBE_BUDGET_MS = 6_500L

    private val URL_OR_HANDLE_REGEX = Regex(
        """(?:https?://|www\.|\.[a-z]{2,5}\b|@[a-z0-9_]{2,})""",
        RegexOption.IGNORE_CASE
    )
    private val EPISODE_LABEL_REGEX = Regex(
        """^(?:ep|episode|part|season|ch|chapter)\s*\d+(?:\s*/\s*\d+)?$""",
        RegexOption.IGNORE_CASE
    )
    private val WATERMARK_NOISE_TOKENS: Set<String> by lazy {
        val stem = AuraSecurityGuard.resolveUpstreamHost1()
            .lowercase(Locale.US)
            .substringBefore('.')
        buildSet {
            if (stem.isNotEmpty()) {
                add(stem)
                val root = stem.removeSuffix("ac")
                if (root.isNotEmpty() && root != stem) add(root)
            }
            addAll(
                listOf(
                    "watermark", "copyright", "official",
                    "subscribe", "telegram", "discord", "domain", "backup", "permanent"
                )
            )
        }
    }
    private val ASCII_WORD_REGEX = Regex("""[A-Za-z][A-Za-z']*""")
    private val WHITESPACE_REGEX = Regex("""\s+""")
    private val NON_ALNUM_REGEX = Regex("""[^a-z0-9 ]+""")

    private const val KEY_FORCE_PREFIX = "force_override_"

    private val memoryVerdicts = ConcurrentHashMap<String, Boolean>()
    private val userForceOverrides = ConcurrentHashMap.newKeySet<String>()

    private fun isForceOverriddenInStorage(context: Context?, key: String): Boolean {
        if (key in userForceOverrides) return true
        val appCtx = context?.applicationContext ?: return false
        val persisted = runCatching {
            appCtx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                .getBoolean(KEY_FORCE_PREFIX + key, false)
        }.getOrDefault(false)
        if (persisted) userForceOverrides.add(key)
        return persisted
    }

    @Volatile
    private var recognizerRef: TextRecognizer? = null

    /**
     * Deterministic JVM test hook: return `true` (has built-in EN CC), `false` (no EN CC),
     * or `null` (inconclusive / fall through).
     */
    internal var testDetectorOverride: ((videoId: Int, epNum: Int, mediaUrl: String) -> Boolean?)? = null

    private fun keyFor(videoId: Int, epNum: Int): String = "${videoId}_$epNum"

    private fun getOrCreateRecognizer(): TextRecognizer? {
        recognizerRef?.let { return it }
        return synchronized(this) {
            recognizerRef ?: runCatching {
                TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS)
            }.onFailure { err ->
                Log.w(TAG, "ML Kit TextRecognizer init failed: ${err.message}")
            }.getOrNull()?.also { recognizerRef = it }
        }
    }

    fun getCachedVerdict(context: Context, videoId: Int, epNum: Int): Boolean? {
        val k = keyFor(videoId, epNum)
        if (isForceOverriddenInStorage(context, k)) return false
        memoryVerdicts[k]?.let { return it }
        val stored = runCatching {
            context.applicationContext
                .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                .getInt(KEY_PREFIX + k, 0)
        }.getOrDefault(0)
        val resolved = when (stored) {
            VERDICT_HAS_CC -> true
            VERDICT_NO_CC -> false
            else -> null
        }
        if (resolved != null) {
            putMemoryVerdict(k, resolved)
        }
        return resolved
    }

    fun isForceOverridden(videoId: Int, epNum: Int): Boolean =
        keyFor(videoId, epNum) in userForceOverrides

    fun isForceOverridden(context: Context, videoId: Int, epNum: Int): Boolean =
        isForceOverriddenInStorage(context, keyFor(videoId, epNum))

    /**
     * Clears any cached VERDICT_HAS_CC entries in a single SharedPreferences edit batch
     * (used by bulk ZIP import so thousands of entries never enqueue per-item XML flushes).
     */
    fun clearBatchHasBuiltInVerdicts(context: Context, pairs: Collection<Pair<Int, Int>>): Int {
        if (pairs.isEmpty()) return 0
        val appCtx = context.applicationContext
        val prefs = appCtx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val keysToClear = ArrayList<String>()
        for ((vid, ep) in pairs) {
            val k = keyFor(vid, ep)
            if (memoryVerdicts[k] == true || prefs.getInt(KEY_PREFIX + k, 0) == VERDICT_HAS_CC) {
                keysToClear.add(k)
            }
        }
        if (keysToClear.isEmpty()) return 0
        keysToClear.forEach { putMemoryVerdict(it, false) }
        runCatching {
            prefs.edit {
                keysToClear.forEach { k -> putInt(KEY_PREFIX + k, VERDICT_NO_CC) }
            }
        }
        return keysToClear.size
    }

    fun markVerdict(context: Context, videoId: Int, epNum: Int, hasBuiltInCc: Boolean) {
        val k = keyFor(videoId, epNum)
        if (hasBuiltInCc && isForceOverriddenInStorage(context, k)) return
        putMemoryVerdict(k, hasBuiltInCc)
        runCatching {
            val prefs = context.applicationContext
                .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            val allKeys = prefs.all.keys
            val verdictKeys = allKeys.filter { it.startsWith(KEY_PREFIX) }
            prefs.edit {
                if (verdictKeys.size >= MAX_MEMORY_ENTRIES) {
                    val removeCount = (verdictKeys.size - 1_200 + 1).coerceAtLeast(1)
                    var removed = 0
                    for (vk in verdictKeys) {
                        if (removed >= removeCount) break
                        if (vk == KEY_PREFIX + k) continue
                        remove(vk)
                        removed++
                    }
                }
                putInt(KEY_PREFIX + k, if (hasBuiltInCc) VERDICT_HAS_CC else VERDICT_NO_CC)
            }
        }
    }

    fun clearVerdictForForceRegenerate(context: Context, videoId: Int, epNum: Int) {
        val k = keyFor(videoId, epNum)
        userForceOverrides.add(k)
        memoryVerdicts.remove(k)
        runCatching {
            context.applicationContext
                .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                .edit {
                    remove(KEY_PREFIX + k)
                    putBoolean(KEY_FORCE_PREFIX + k, true)
                }
        }
    }

    fun clearAllCache(context: Context) {
        memoryVerdicts.clear()
        userForceOverrides.clear()
        runCatching {
            context.applicationContext
                .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                .edit {
                    clear()
                }
        }
    }

    private fun putMemoryVerdict(key: String, value: Boolean) {
        if (memoryVerdicts.size >= MAX_MEMORY_ENTRIES) {
            val iter = memoryVerdicts.keys.iterator()
            if (iter.hasNext()) {
                iter.next()
                iter.remove()
            }
        }
        memoryVerdicts[key] = value
    }

    /**
     * Checks whether a single OCR line from the lower-center active subtitle crop looks like real
     * English dialogue rather than a logo, episode badge, URL watermark, or CJK/symbol noise.
     */
    internal fun isLikelyEnglishSubtitleLine(
        rawText: String,
        cropWidth: Int = 1000,
        lineCenterX: Float = 500f
    ): Boolean {
        val trimmed = rawText.replace(WHITESPACE_REGEX, " ").trim()
        if (trimmed.length < 6) return false
        if (URL_OR_HANDLE_REGEX.containsMatchIn(trimmed)) return false
        if (EPISODE_LABEL_REGEX.matches(trimmed)) return false

        // Reject lines stuck far to the left/right edges (corner badges or vertical watermarks).
        if (cropWidth > 0) {
            val relX = lineCenterX / cropWidth.toFloat()
            if (relX < 0.11f || relX > 0.89f) return false
        }

        val lower = trimmed.lowercase(Locale.US)
        val tokens = lower.split(' ').filter { it.isNotEmpty() }
        if (tokens.any { tok -> tok.trim('.', ',', '!', '?', ':', ';') in WATERMARK_NOISE_TOKENS }) {
            return false
        }

        var asciiLetters = 0
        var otherLetters = 0
        for (ch in trimmed) {
            when {
                ch in 'A'..'Z' || ch in 'a'..'z' -> asciiLetters++
                ch.isLetter() -> otherLetters++
            }
        }
        val totalLetters = asciiLetters + otherLetters
        if (asciiLetters < 5 || totalLetters == 0) return false
        if (asciiLetters.toFloat() / totalLetters.toFloat() < 0.72f) return false

        val words = ASCII_WORD_REGEX.findAll(trimmed).map { it.value }.toList()
        return words.size >= 2
    }

    private fun normalizeDialogueForDiff(raw: String): String =
        NON_ALNUM_REGEX.replace(raw.lowercase(Locale.US), " ")
            .replace(WHITESPACE_REGEX, " ")
            .trim()

    /**
     * Pure cross-frame classifier: requires real English subtitle text in at least 2 sampled
     * frames with at least 2 distinct dialogue lines (static watermarks repeat identical text).
     */
    internal fun evaluateSampledFrames(frameLines: List<List<String>>): Boolean {
        var matchingFrames = 0
        val distinctLines = HashSet<String>()
        for (lines in frameLines) {
            val validLines = lines.filter { isLikelyEnglishSubtitleLine(it) }
            if (validLines.isNotEmpty()) {
                matchingFrames++
                val joined = normalizeDialogueForDiff(validLines.joinToString(" "))
                if (joined.length >= 5) {
                    distinctLines.add(joined)
                }
            }
        }
        return matchingFrames >= MIN_FRAMES_REQUIRED_FOR_CC &&
            distinctLines.size >= MIN_DISTINCT_LINES_FOR_CC
    }

    /**
     * Pure vertical letterbox detector operating on sampled row-average luminance values (0..255).
     * Returns `(topRow, bottomRowInclusive)` of the active non-black video region. Falls back to
     * full height `(0, rowLuma.lastIndex)` when the image is completely dark or has no valid region.
     */
    internal fun findActiveVideoVerticalBounds(rowLuma: IntArray): Pair<Int, Int> {
        val count = rowLuma.size
        if (count < 8) return 0 to (count - 1).coerceAtLeast(0)
        val half = count / 2
        var top = 0
        while (top < half) {
            val isBright = rowLuma[top] > LETTERBOX_LUMA_THRESHOLD
            val nextBright = (top + 1 < count) && rowLuma[top + 1] > LETTERBOX_LUMA_THRESHOLD
            if (isBright && nextBright) break
            top++
        }
        var bottom = count - 1
        while (bottom > half) {
            val isBright = rowLuma[bottom] > LETTERBOX_LUMA_THRESHOLD
            val prevBright = (bottom - 1 >= 0) && rowLuma[bottom - 1] > LETTERBOX_LUMA_THRESHOLD
            if (isBright && prevBright) break
            bottom--
        }
        val activeHeight = bottom - top + 1
        // Require at least 20% active height; otherwise treat entire frame as active.
        if (activeHeight < (count * 0.20f).toInt().coerceAtLeast(4)) {
            return 0 to (count - 1)
        }
        return top to bottom
    }

    /**
     * Detects active non-black video bounds (handling letterboxed 16:9-in-9:16 portrait frames
     * as well as full-screen 9:16 or landscape frames) and crops the lower-center subtitle band.
     */
    internal fun cropSubtitleBand(frame: Bitmap): Bitmap? {
        if (frame.isRecycled) return null
        val w = frame.width
        val h = frame.height
        if (w < 64 || h < 64) return null

        val isHardware = android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.O &&
            frame.config == Bitmap.Config.HARDWARE
        val readableFrame = if (isHardware) {
            runCatching { frame.copy(Bitmap.Config.ARGB_8888, false) }.getOrNull() ?: return null
        } else {
            frame
        }
        var createdCrop: Bitmap? = null
        try {
            val rowStep = (h / 96).coerceAtLeast(1)
            val colStep = (w / 12).coerceAtLeast(1)
            val sampledRows = (h + rowStep - 1) / rowStep
            val rowLuma = IntArray(sampledRows)
            val startX = w / 8
            val maxX = (w * 7) / 8
            val spanW = (maxX - startX).coerceAtLeast(1)
            val rowPixels = IntArray(spanW)
            var rIdx = 0
            var y = 0
            while (y < h && rIdx < sampledRows) {
                readableFrame.getPixels(rowPixels, 0, spanW, startX, y, spanW, 1)
                var sum = 0
                var samples = 0
                var i = 0
                while (i < spanW) {
                    val px = rowPixels[i]
                    val luma = (Color.red(px) * 3 + Color.green(px) * 6 + Color.blue(px)) / 10
                    sum += luma
                    samples++
                    i += colStep
                }
                rowLuma[rIdx] = if (samples > 0) sum / samples else 0
                rIdx++
                y += rowStep
            }

            val (activeTopSample, activeBottomSample) = findActiveVideoVerticalBounds(rowLuma.copyOf(rIdx))
            val activeTop = (activeTopSample * rowStep).coerceIn(0, h - 32)
            val activeBottom = ((activeBottomSample + 1) * rowStep).coerceIn(activeTop + 32, h)
            val activeHeight = activeBottom - activeTop

            val cropLeft = (w * CROP_HORIZONTAL_MARGIN_FRACTION).toInt().coerceIn(0, ((w - 32) / 2).coerceAtLeast(0))
            val cropWidth = (w - cropLeft * 2).coerceIn(32, (w - cropLeft).coerceAtLeast(32))
            val cropTop = (activeTop + (activeHeight * CROP_TOP_WITHIN_VIDEO_FRACTION).toInt())
                .coerceIn(0, h - 24)
            val cropBottom = activeBottom.coerceIn(cropTop + 24, h)
            val cropHeight = (cropBottom - cropTop).coerceIn(24, (h - cropTop).coerceAtLeast(24))

            createdCrop = runCatching {
                Bitmap.createBitmap(readableFrame, cropLeft, cropTop, cropWidth, cropHeight)
            }.getOrNull()
            return createdCrop
        } finally {
            if (readableFrame !== frame && readableFrame !== createdCrop && !readableFrame.isRecycled) {
                readableFrame.recycle()
            }
        }
    }

    /**
     * Runs bundled ML Kit Latin OCR on a cropped subtitle-band bitmap and returns candidate
     * English subtitle lines that pass horizontal-center and anti-watermark filters.
     */
    suspend fun recognizeSubtitleLinesFromCrop(croppedBitmap: Bitmap): List<String> {
        currentCoroutineContext().ensureActive()
        if (croppedBitmap.isRecycled) return emptyList()
        val recognizer = getOrCreateRecognizer() ?: return emptyList()
        val cropW = croppedBitmap.width
        // Clone into an independent ARGB_8888 bitmap owned strictly by this ML Kit request so callers
        // recycling the source crop immediately after await (or on cancellation) never race native OCR.
        val ownedBitmap = runCatching {
            croppedBitmap.copy(Bitmap.Config.ARGB_8888, false)
        }.getOrNull() ?: return emptyList()
        val inputImage = try {
            InputImage.fromBitmap(ownedBitmap, 0)
        } catch (_: Throwable) {
            if (!ownedBitmap.isRecycled) ownedBitmap.recycle()
            return emptyList()
        }
        return suspendCancellableCoroutine { cont ->
            try {
                recognizer.process(inputImage)
                    .addOnSuccessListener { visionText ->
                        val matched = ArrayList<String>(4)
                        for (block in visionText.textBlocks) {
                            for (line in block.lines) {
                                val box = line.boundingBox
                                val centerX = if (box != null) box.exactCenterX() else cropW * 0.5f
                                val text = line.text
                                if (isLikelyEnglishSubtitleLine(text, cropW, centerX)) {
                                    matched.add(text)
                                }
                            }
                        }
                        if (cont.isActive) cont.resume(matched)
                    }
                    .addOnFailureListener {
                        if (cont.isActive) cont.resume(emptyList())
                    }
                    .addOnCanceledListener {
                        if (cont.isActive) cont.resume(emptyList())
                    }
                    .addOnCompleteListener {
                        if (!ownedBitmap.isRecycled) ownedBitmap.recycle()
                    }
            } catch (_: Throwable) {
                if (!ownedBitmap.isRecycled) ownedBitmap.recycle()
                if (cont.isActive) cont.resume(emptyList())
            }
        }
    }

    /**
     * Checks cached verdict first, otherwise runs fast offline frame sampling + ML Kit OCR on
     * local/offline MP4 files or direct HTTP progressive MP4 streams. HLS (`.m3u8`) streams are
     * handled seamlessly with zero extra bandwidth via `TextureView` sampling during playback.
     */
    suspend fun detectOrGetCached(
        context: Context,
        videoId: Int,
        epNum: Int,
        mediaUrl: String,
        headers: Map<String, String> = emptyMap(),
        offlineEpisodeDir: File? = null
    ): Boolean? = withContext(Dispatchers.IO) {
        val k = keyFor(videoId, epNum)
        if (isForceOverriddenInStorage(context, k)) return@withContext false

        getCachedVerdict(context, videoId, epNum)?.let { return@withContext it }

        testDetectorOverride?.let { override ->
            val testRes = override(videoId, epNum, mediaUrl)
            if (testRes != null) {
                markVerdict(context, videoId, epNum, testRes)
            }
            return@withContext testRes
        }

        val cleanUrl = mediaUrl.trim()
        if (cleanUrl.isEmpty()) return@withContext null

        val lowerUrl = cleanUrl.lowercase(Locale.US)
        val offlineMp4File = offlineEpisodeDir?.let { dir ->
            File(dir, "episode.mp4").takeIf { it.isFile && it.length() > 16_384L }
                ?: File(dir, "video.mp4").takeIf { it.isFile && it.length() > 16_384L }
        }
        val isHls = ".m3u8" in lowerUrl
        // Skip blocking MediaMetadataRetriever on HLS playlists (both remote & local .m3u8 manifests).
        if (isHls && offlineMp4File == null) return@withContext null

        val localPath = when {
            lowerUrl.startsWith("file://") -> AuraRepository.resolveLocalFile(cleanUrl)?.absolutePath
                ?: cleanUrl.substring(7)
            lowerUrl.startsWith("/") -> cleanUrl
            offlineMp4File != null -> offlineMp4File.absolutePath
            else -> null
        }
        if (localPath.isNullOrBlank() && AuraApiClient.offlineOnlyMode) {
            return@withContext null
        }
        if (localPath.isNullOrBlank() && !EpisodeAudioExtractor.probeRemoteMp4SupportsRange(cleanUrl, headers)) {
            Log.d(TAG, "Skipping remote burned-in CC probe (non-range or unreachable): ${videoId}_$epNum")
            return@withContext null
        }

        val retriever = MediaMetadataRetriever()
        var samplesTaken = 0
        val collectedLines = mutableListOf<List<String>>()
        try {
            if (!localPath.isNullOrBlank()) {
                retriever.setDataSource(localPath)
            } else {
                retriever.setDataSource(cleanUrl, headers)
            }
            val durationMs = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)
                ?.toLongOrNull()
                ?.takeIf { it >= 4_000L } ?: return@withContext null
            if (getOrCreateRecognizer() == null) {
                Log.w(TAG, "Skipping burned-in CC probe (ML Kit recognizer unavailable): ${videoId}_$epNum")
                return@withContext null
            }

            val probeStartMs = System.currentTimeMillis()
            val isRemoteHttp = localPath.isNullOrBlank()
            val distinctLines = HashSet<String>()
            var matchingFrames = 0
            for (fraction in SAMPLE_FRACTIONS) {
                currentCoroutineContext().ensureActive()
                if (isRemoteHttp && System.currentTimeMillis() - probeStartMs > REMOTE_PROBE_BUDGET_MS) {
                    Log.d(TAG, "Remote CC probe budget reached for ${videoId}_$epNum after $samplesTaken samples")
                    break
                }
                val tsUs = (durationMs * fraction).toLong() * 1_000L
                val frame = runCatching {
                    if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.O_MR1) {
                        retriever.getScaledFrameAtTime(
                            tsUs,
                            MediaMetadataRetriever.OPTION_CLOSEST_SYNC,
                            480,
                            960
                        ) ?: retriever.getFrameAtTime(tsUs, MediaMetadataRetriever.OPTION_CLOSEST_SYNC)
                    } else {
                        retriever.getFrameAtTime(tsUs, MediaMetadataRetriever.OPTION_CLOSEST_SYNC)
                    }
                }.getOrNull() ?: continue
                samplesTaken++
                try {
                    val crop = cropSubtitleBand(frame) ?: continue
                    try {
                        val lines = recognizeSubtitleLinesFromCrop(crop)
                        collectedLines.add(lines)
                        if (lines.isNotEmpty()) {
                            matchingFrames++
                            val joined = normalizeDialogueForDiff(lines.joinToString(" "))
                            if (joined.length >= 5) distinctLines.add(joined)
                            // Early exit once burned-in English CC is conclusively verified.
                            if (matchingFrames >= MIN_FRAMES_REQUIRED_FOR_CC &&
                                distinctLines.size >= MIN_DISTINCT_LINES_FOR_CC
                            ) {
                                markVerdict(context, videoId, epNum, true)
                                return@withContext true
                            }
                        }
                    } finally {
                        if (crop !== frame) crop.recycle()
                    }
                } finally {
                    frame.recycle()
                }
            }
        } catch (ce: CancellationException) {
            throw ce
        } catch (t: Throwable) {
            Log.d(TAG, "Frame sampling skipped for ${videoId}_$epNum: ${t.message}")
            return@withContext null
        } finally {
            runCatching { retriever.release() }
        }

        if (samplesTaken >= 4) {
            val detected = evaluateSampledFrames(collectedLines)
            markVerdict(context, videoId, epNum, detected)
            return@withContext detected
        }
        return@withContext null
    }

    internal fun clearMemoryCachesForTesting() {
        memoryVerdicts.clear()
        userForceOverrides.clear()
    }

    internal fun resetForTesting(context: Context? = null) {
        testDetectorOverride = null
        memoryVerdicts.clear()
        userForceOverrides.clear()
        context?.applicationContext?.let { ctx ->
            ctx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE).edit(commit = true) {
                clear()
            }
        }
    }
}
