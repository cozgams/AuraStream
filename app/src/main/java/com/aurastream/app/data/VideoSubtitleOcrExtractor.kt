package com.aurastream.app.data

import android.graphics.Bitmap
import android.media.MediaMetadataRetriever
import android.util.Log
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.latin.TextRecognizerOptions
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.tasks.await
import kotlinx.coroutines.withContext
import java.io.File
import java.util.Locale
import javax.crypto.Cipher
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.SecretKeySpec
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToLong

/**
 * Free on-device burned-in English Closed Caption (CC) extractor powered by Google ML Kit
 * Latin Text Recognition.
 *
 * Key capabilities:
 * - Supports local MP4, plain HLS `.m3u8`, AND AES-128 encrypted HLS downloads (decrypting
 *   each segment into a temporary buffer and deleting it immediately after scanning).
 * - Multi-point smart probe across 15%, 30%, 50%, 65%, and 80% of the episode so videos
 *   with silent intros are never falsely skipped while raw no-CC videos abort in ~1 second.
 * - Adaptive caption band cropping for both vertical portrait dramas (mid-lower band) and
 *   widescreen landscape episodes (bottom band).
 * - Perceptual 16x8 luminance frame fingerprinting to skip redundant OCR on unchanged captions.
 *
 * This App Created by AAA. All rights reserved.
 */
object VideoSubtitleOcrExtractor {

    private const val TAG = "VideoSubtitleOcr"
    private const val PORTRAIT_BAND_TOP_RATIO = 0.54f
    private const val PORTRAIT_BAND_BOTTOM_RATIO = 0.955f
    private const val LANDSCAPE_BAND_TOP_RATIO = 0.64f
    private const val LANDSCAPE_BAND_BOTTOM_RATIO = 0.985f
    private const val SUBTITLE_BAND_SIDE_MARGIN = 0.03f
    private const val MAX_SAMPLED_FRAMES = 480
    private const val MIN_VALID_CUES_REQUIRED = 2
    private const val DUPLICATE_FRAME_DIFF_THRESHOLD = 9.0f

    private val WATERMARK_OR_NOISE_REGEX = Regex(
        "^(?:https?://\\S+|www\\.\\S+|@[A-Za-z0-9_.-]+|ep(?:isode)?\\s*\\d+|part\\s*\\d+|\\d{1,2}:\\d{2}(?::\\d{2})?|hd|fhd|uhd|4k|1080p|720p|480p|vip|sub|cc|eng|raw|iqiyi|wetv|youku|tencent|bilibili|douyin|tiktok|dramabox|reelshort|shortmax|aurastream)$",
        RegexOption.IGNORE_CASE
    )
    private val MULTI_SPACE_REGEX = Regex("\\s+")
    private val ALLOWED_CHARS_REGEX = Regex("[^A-Za-z0-9'\",.?!:;\\-() ]")

    internal data class OcrFrameSample(
        val timeMs: Long,
        val text: String
    )

    internal data class LocalMediaSampleTarget(
        val file: File,
        val timelineOffsetMs: Long,
        val durationMs: Long,
        val keyFile: File? = null,
        val ivBytes: ByteArray? = null
    )

    /** Deterministic test hook for JVM / Robolectric unit tests (never set in production). */
    internal var testOcrExtractorOverride: (suspend (File, Long) -> List<SubtitleCue>)? = null

    /**
     * Extracts timed burned-in English captions from a local downloaded MP4 or HLS `.m3u8` episode
     * (including AES-128 encrypted HLS segments).
     * Returns an empty list cleanly if the video has no burned-in English captions.
     */
    suspend fun extractBurnedInEnglishSubtitles(
        sourceFile: File?,
        totalDurationMs: Long = 0L,
        onProgress: (String) -> Unit = {}
    ): List<SubtitleCue> = withContext(Dispatchers.IO) {
        if (sourceFile == null || !sourceFile.exists() || !sourceFile.isFile) {
            return@withContext emptyList()
        }
        testOcrExtractorOverride?.let { override ->
            return@withContext override(sourceFile, totalDurationMs)
        }
        if ("robolectric" in android.os.Build.FINGERPRINT.lowercase(Locale.US)) {
            return@withContext emptyList()
        }

        val targets = resolveLocalSampleTargets(sourceFile, totalDurationMs)
        if (targets.isEmpty()) return@withContext emptyList()

        val resolvedTotalMs = max(
            totalDurationMs,
            targets.maxOfOrNull { it.timelineOffsetMs + it.durationMs } ?: 0L
        ).coerceAtLeast(1_000L)
        val sampleStepMs = chooseSampleIntervalMs(resolvedTotalMs)
        val estimatedSamples = ((resolvedTotalMs / sampleStepMs).toInt() + 1).coerceIn(1, MAX_SAMPLED_FRAMES)

        val recognizer = runCatching {
            TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS)
        }.getOrNull() ?: return@withContext emptyList()

        val decryptTempDir = File(sourceFile.parentFile ?: File("/tmp"), ".ocr_dec_${System.nanoTime()}")

        try {
            // Fast 5-point smart mid-video probe across 15%, 30%, 50%, 65%, 80% before full scan.
            // Prevents false aborts on silent intros AND aborts no-CC videos in ~1 second.
            onProgress("Checking video for burned-in English captions...")
            val hasCaptions = probeVideoForBurnedInCaptions(
                targets = targets,
                resolvedTotalMs = resolvedTotalMs,
                recognizer = recognizer,
                decryptTempDir = decryptTempDir
            )
            if (!hasCaptions) {
                return@withContext emptyList()
            }

            val samples = mutableListOf<OcrFrameSample>()
            var sampledCount = 0
            var lastReportedPct = -1
            var prevFingerprint: IntArray? = null
            var lastCleanedText = ""

            for ((targetIdx, target) in targets.withIndex()) {
                currentCoroutineContext().ensureActive()
                if (sampledCount >= MAX_SAMPLED_FRAMES) break

                val (mediaFile, tempDecryptedFile) = resolveReadableTargetFile(target, decryptTempDir, targetIdx)
                if (mediaFile == null || !mediaFile.exists()) continue

                val retriever = MediaMetadataRetriever()
                try {
                    retriever.setDataSource(mediaFile.absolutePath)
                    val localDurMs = target.durationMs.takeIf { it > 0L }
                        ?: retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)
                            ?.toLongOrNull()
                            ?.coerceAtLeast(1_000L)
                        ?: 4_000L

                    var localTimeMs = 250L
                    while (localTimeMs < localDurMs && sampledCount < MAX_SAMPLED_FRAMES) {
                        currentCoroutineContext().ensureActive()
                        val globalTimeMs = target.timelineOffsetMs + localTimeMs
                        val rawFrame = runCatching {
                            retriever.getFrameAtTime(
                                localTimeMs * 1_000L,
                                MediaMetadataRetriever.OPTION_CLOSEST
                            ) ?: retriever.getFrameAtTime(
                                localTimeMs * 1_000L,
                                MediaMetadataRetriever.OPTION_CLOSEST_SYNC
                            )
                        }.getOrNull()

                        if (rawFrame != null) {
                            val cropped = cropSubtitleBand(rawFrame)
                            if (cropped !== rawFrame) {
                                runCatching { rawFrame.recycle() }
                            }
                            val fingerprint = computeBandFingerprint(cropped)
                            val isDuplicateFrame = prevFingerprint != null &&
                                fingerprintDistance(prevFingerprint!!, fingerprint) < DUPLICATE_FRAME_DIFF_THRESHOLD

                            val cleaned = if (isDuplicateFrame) {
                                runCatching { cropped.recycle() }
                                lastCleanedText
                            } else {
                                prevFingerprint = fingerprint
                                val extractedText = try {
                                    val visionImage = InputImage.fromBitmap(cropped, 0)
                                    val result = recognizer.process(visionImage).await()
                                    extractSubtitleTextFromBlocks(result.textBlocks.map { block ->
                                        val boxTop = block.boundingBox?.top ?: 0
                                        boxTop to block.text
                                    })
                                } catch (ce: CancellationException) {
                                    throw ce
                                } catch (_: Throwable) {
                                    ""
                                } finally {
                                    runCatching { cropped.recycle() }
                                }
                                cleanBurnedInEnglishText(extractedText).also { lastCleanedText = it }
                            }

                            if (cleaned.isNotEmpty()) {
                                samples.add(OcrFrameSample(timeMs = globalTimeMs, text = cleaned))
                            }
                        }

                        sampledCount++
                        val pct = ((sampledCount * 100) / estimatedSamples).coerceIn(1, 99)
                        if (pct >= lastReportedPct + 8 || sampledCount == 1) {
                            lastReportedPct = pct
                            onProgress("Reading burned-in English captions ($pct%)...")
                        }

                        localTimeMs += sampleStepMs
                    }
                } catch (ce: CancellationException) {
                    throw ce
                } catch (t: Throwable) {
                    Log.w(TAG, "Frame OCR failed for ${target.file.name}: ${t.message}")
                } finally {
                    runCatching { retriever.release() }
                    tempDecryptedFile?.let { runCatching { it.delete() } }
                }
            }

            val cues = mergeOcrSamplesToCues(samples, sampleStepMs, resolvedTotalMs)
            if (cues.size < MIN_VALID_CUES_REQUIRED) {
                return@withContext emptyList()
            }
            cues
        } finally {
            runCatching { recognizer.close() }
            runCatching { if (decryptTempDir.exists()) decryptTempDir.deleteRecursively() }
        }
    }

    internal fun computeSmartProbeTimestampsMs(totalDurationMs: Long): List<Long> {
        val safeDur = totalDurationMs.coerceAtLeast(5_000L)
        return listOf(0.10, 0.20, 0.32, 0.45, 0.58, 0.70, 0.80, 0.90)
            .map { frac -> (safeDur * frac).roundToLong().coerceIn(500L, max(500L, safeDur - 500L)) }
            .distinct()
    }

    private suspend fun probeVideoForBurnedInCaptions(
        targets: List<LocalMediaSampleTarget>,
        resolvedTotalMs: Long,
        recognizer: com.google.mlkit.vision.text.TextRecognizer,
        decryptTempDir: File
    ): Boolean {
        val probePoints = computeSmartProbeTimestampsMs(resolvedTotalMs)
        var hits = 0
        for ((probeIdx, probeMs) in probePoints.withIndex()) {
            currentCoroutineContext().ensureActive()
            val target = targets.firstOrNull { t ->
                probeMs >= t.timelineOffsetMs && probeMs < t.timelineOffsetMs + t.durationMs
            } ?: targets.lastOrNull() ?: continue
            val localMs = (probeMs - target.timelineOffsetMs).coerceIn(200L, max(200L, target.durationMs - 200L))
            val (mediaFile, tempDec) = resolveReadableTargetFile(target, decryptTempDir, 9000 + probeIdx)
            if (mediaFile == null || !mediaFile.exists()) continue
            val retriever = MediaMetadataRetriever()
            try {
                retriever.setDataSource(mediaFile.absolutePath)
                val rawFrame = runCatching {
                    retriever.getFrameAtTime(localMs * 1_000L, MediaMetadataRetriever.OPTION_CLOSEST)
                        ?: retriever.getFrameAtTime(localMs * 1_000L, MediaMetadataRetriever.OPTION_CLOSEST_SYNC)
                }.getOrNull() ?: continue
                val cropped = cropSubtitleBand(rawFrame)
                if (cropped !== rawFrame) runCatching { rawFrame.recycle() }
                val text = try {
                    val result = recognizer.process(InputImage.fromBitmap(cropped, 0)).await()
                    extractSubtitleTextFromBlocks(result.textBlocks.map { (it.boundingBox?.top ?: 0) to it.text })
                } catch (ce: CancellationException) {
                    throw ce
                } catch (_: Throwable) {
                    ""
                } finally {
                    runCatching { cropped.recycle() }
                }
                if (cleanBurnedInEnglishText(text).isNotEmpty()) {
                    hits++
                    if (hits >= 1) return true
                }
            } catch (ce: CancellationException) {
                throw ce
            } catch (_: Throwable) {
                // ignore probe read failure on single segment
            } finally {
                runCatching { retriever.release() }
                tempDec?.let { runCatching { it.delete() } }
            }
        }
        return false
    }

    private fun resolveReadableTargetFile(
        target: LocalMediaSampleTarget,
        decryptTempDir: File,
        index: Int
    ): Pair<File?, File?> {
        val keyFile = target.keyFile
        if (keyFile == null || !keyFile.exists() || keyFile.length() != 16L) {
            return target.file to null
        }
        if (!decryptTempDir.exists()) decryptTempDir.mkdirs()
        val decOut = File(decryptTempDir, "ocr_dec_$index.ts")
        val ok = runCatching {
            val cipher = Cipher.getInstance("AES/CBC/PKCS5Padding")
            val iv = target.ivBytes ?: ByteArray(16)
            cipher.init(
                Cipher.DECRYPT_MODE,
                SecretKeySpec(keyFile.readBytes(), "AES"),
                IvParameterSpec(iv)
            )
            decOut.writeBytes(cipher.doFinal(target.file.readBytes()))
            decOut.length() > 1024L
        }.getOrDefault(false)
        return if (ok) decOut to decOut else null to null
    }

    internal fun chooseSampleIntervalMs(totalDurationMs: Long): Long {
        val safeDur = totalDurationMs.coerceAtLeast(10_000L)
        val desired = when {
            safeDur <= 180_000L -> 750L
            safeDur <= 420_000L -> 950L
            safeDur <= 900_000L -> 1_150L
            else -> 1_450L
        }
        return (safeDur / MAX_SAMPLED_FRAMES.toLong()).coerceAtLeast(desired)
    }

    internal fun resolveLocalSampleTargets(
        sourceFile: File,
        totalDurationMs: Long
    ): List<LocalMediaSampleTarget> {
        val lower = sourceFile.name.lowercase(Locale.US)
        if (!lower.endsWith(".m3u8")) {
            val dur = totalDurationMs.takeIf { it > 0L } ?: probeLocalDurationMs(sourceFile)
            return listOf(LocalMediaSampleTarget(sourceFile, 0L, dur.coerceAtLeast(1_000L)))
        }

        val baseDir = sourceFile.parentFile ?: return emptyList()
        val lines = runCatching { sourceFile.readLines() }.getOrElse { return emptyList() }
        val targets = mutableListOf<LocalMediaSampleTarget>()
        var pendingExtinfMs = 4_000L
        var offsetMs = 0L
        var mediaSequence = 0L
        var segIndex = 0L
        var currentKeyFile: File? = null
        var currentIvHex: String? = null

        for (raw in lines) {
            val line = raw.trim()
            if (line.isEmpty()) continue
            when {
                line.startsWith("#EXT-X-MEDIA-SEQUENCE:") -> {
                    mediaSequence = line.substringAfter(":").trim().toLongOrNull() ?: 0L
                }
                line.startsWith("#EXT-X-KEY:") -> {
                    if (line.contains("METHOD=NONE", ignoreCase = true)) {
                        currentKeyFile = null
                        currentIvHex = null
                    } else if (line.contains("AES-128", ignoreCase = true)) {
                        val uriVal = Regex("""URI="([^"]+)"""").find(line)?.groupValues?.getOrNull(1).orEmpty()
                        currentKeyFile = resolveLocalPath(baseDir, uriVal)
                        currentIvHex = Regex("""IV=0x([0-9a-fA-F]+)""").find(line)?.groupValues?.getOrNull(1)
                    }
                }
                line.startsWith("#EXTINF:") -> {
                    val sec = line.substringAfter(":").substringBefore(",").trim().toDoubleOrNull()
                    if (sec != null && sec > 0.1) {
                        pendingExtinfMs = (sec * 1000.0).roundToLong()
                    }
                }
                !line.startsWith("#") -> {
                    val seq = mediaSequence + segIndex
                    segIndex++
                    val seg = resolveLocalPath(baseDir, line)
                    if (seg != null && seg.exists() && seg.isFile && seg.length() > 1024L &&
                        !seg.name.endsWith(".m4s", ignoreCase = true)
                    ) {
                        val iv = currentIvHex?.let { parseHexIv(it) } ?: sequenceToIvBytes(seq)
                        targets.add(
                            LocalMediaSampleTarget(
                                file = seg,
                                timelineOffsetMs = offsetMs,
                                durationMs = pendingExtinfMs,
                                keyFile = currentKeyFile,
                                ivBytes = if (currentKeyFile != null) iv else null
                            )
                        )
                    }
                    offsetMs += pendingExtinfMs
                }
            }
        }
        return targets
    }

    private fun resolveLocalPath(baseDir: File, ref: String): File? {
        val clean = ref.trim().substringBefore("?").removePrefix("file://")
        if (clean.isBlank() || clean.startsWith("http://") || clean.startsWith("https://")) return null
        val direct = File(clean)
        if (direct.isAbsolute && direct.exists()) return direct
        val relative = File(baseDir, clean)
        if (relative.exists()) return relative
        val byName = File(baseDir, File(clean).name)
        return if (byName.exists()) byName else null
    }

    private fun parseHexIv(hex: String): ByteArray {
        val padded = hex.trim().padStart(32, '0').takeLast(32)
        return ByteArray(16) { idx ->
            padded.substring(idx * 2, idx * 2 + 2).toIntOrNull(16)?.toByte() ?: 0
        }
    }

    private fun sequenceToIvBytes(seq: Long): ByteArray {
        val out = ByteArray(16)
        var v = seq
        for (i in 15 downTo 8) {
            out[i] = (v and 0xFFL).toByte()
            v = v ushr 8
        }
        return out
    }

    private fun probeLocalDurationMs(file: File): Long {
        val retriever = MediaMetadataRetriever()
        return try {
            retriever.setDataSource(file.absolutePath)
            retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)
                ?.toLongOrNull()
                ?.coerceAtLeast(0L)
                ?: 0L
        } catch (_: Throwable) {
            0L
        } finally {
            runCatching { retriever.release() }
        }
    }

    internal fun ensureSoftwareBitmap(bitmap: Bitmap): Bitmap {
        if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.O &&
            bitmap.config == Bitmap.Config.HARDWARE
        ) {
            val copy = runCatching { bitmap.copy(Bitmap.Config.ARGB_8888, false) }.getOrNull()
            if (copy != null) return copy
        }
        return bitmap
    }

    private fun cropSubtitleBand(frame: Bitmap): Bitmap {
        val softwareFrame = ensureSoftwareBitmap(frame)
        val w = softwareFrame.width
        val h = softwareFrame.height
        if (w < 48 || h < 48) return softwareFrame
        val isPortrait = h > w
        val topRatio = if (isPortrait) PORTRAIT_BAND_TOP_RATIO else LANDSCAPE_BAND_TOP_RATIO
        val bottomRatio = if (isPortrait) PORTRAIT_BAND_BOTTOM_RATIO else LANDSCAPE_BAND_BOTTOM_RATIO
        val left = (w * SUBTITLE_BAND_SIDE_MARGIN).toInt().coerceIn(0, w - 16)
        val top = (h * topRatio).toInt().coerceIn(0, h - 16)
        val cropW = (w - (left * 2)).coerceIn(16, w - left)
        val cropH = ((h * bottomRatio).toInt() - top).coerceIn(16, h - top)
        val cropped = runCatching {
            Bitmap.createBitmap(softwareFrame, left, top, cropW, cropH)
        }.getOrDefault(softwareFrame)
        if (softwareFrame !== frame && cropped !== softwareFrame) {
            runCatching { softwareFrame.recycle() }
        }
        return ensureSoftwareBitmap(cropped)
    }

    internal fun computeBandFingerprint(bitmap: Bitmap): IntArray {
        val gridW = 16
        val gridH = 8
        val out = IntArray(gridW * gridH)
        val soft = ensureSoftwareBitmap(bitmap)
        try {
            val w = soft.width.coerceAtLeast(1)
            val h = soft.height.coerceAtLeast(1)
            var idx = 0
            for (gy in 0 until gridH) {
                val y = ((gy + 0.5f) * h / gridH).toInt().coerceIn(0, h - 1)
                for (gx in 0 until gridW) {
                    val x = ((gx + 0.5f) * w / gridW).toInt().coerceIn(0, w - 1)
                    val px = runCatching { soft.getPixel(x, y) }.getOrDefault(0)
                    val r = (px shr 16) and 0xFF
                    val g = (px shr 8) and 0xFF
                    val b = px and 0xFF
                    out[idx++] = (r * 30 + g * 59 + b * 11) / 100
                }
            }
        } finally {
            if (soft !== bitmap) {
                runCatching { soft.recycle() }
            }
        }
        return out
    }

    internal fun fingerprintDistance(a: IntArray, b: IntArray): Float {
        if (a.size != b.size || a.isEmpty()) return 255f
        var sum = 0
        for (i in a.indices) {
            sum += abs(a[i] - b[i])
        }
        return sum.toFloat() / a.size.toFloat()
    }

    internal fun extractSubtitleTextFromBlocks(blocksWithTopY: List<Pair<Int, String>>): String {
        if (blocksWithTopY.isEmpty()) return ""
        return blocksWithTopY
            .sortedBy { it.first }
            .mapNotNull { (_, raw) ->
                val cleaned = cleanBurnedInEnglishText(raw)
                cleaned.takeIf { it.isNotEmpty() }
            }
            .joinToString(" ")
            .trim()
    }

    internal fun cleanBurnedInEnglishText(raw: String): String {
        val singleLine = raw
            .replace('\n', ' ')
            .replace('\r', ' ')
            .replace('|', 'I')
            .replace(MULTI_SPACE_REGEX, " ")
            .trim()
        if (singleLine.length < 2) return ""
        if (WATERMARK_OR_NOISE_REGEX.matches(singleLine)) return ""

        val cleaned = singleLine
            .replace(ALLOWED_CHARS_REGEX, " ")
            .replace(MULTI_SPACE_REGEX, " ")
            .trim()
            .trim('-', '_', ':', ';', '.', ',')
            .trim()
        if (cleaned.length < 2) return ""
        if (WATERMARK_OR_NOISE_REGEX.matches(cleaned)) return ""

        val asciiLetters = cleaned.count { it in 'A'..'Z' || it in 'a'..'z' }
        val nonSpaceChars = cleaned.count { !it.isWhitespace() }.coerceAtLeast(1)
        if (asciiLetters < 2) return ""
        if (asciiLetters.toFloat() / nonSpaceChars.toFloat() < 0.55f) return ""

        val words = cleaned.split(' ').filter { it.any { ch -> ch.isLetter() } }
        if (words.isEmpty()) return ""
        if (words.size == 1 && words[0].length <= 2) {
            val commonShort = setOf(
                "no", "ok", "hi", "go", "me", "us", "oh", "ah", "he", "we", "it", "do", "so",
                "my", "in", "on", "up", "to", "am", "is", "be", "at", "or", "by", "as", "if", "an", "of"
            )
            if (words[0].lowercase(Locale.US) !in commonShort) return ""
        }
        return cleaned.take(180)
    }

    internal fun mergeOcrSamplesToCues(
        samples: List<OcrFrameSample>,
        sampleStepMs: Long,
        totalDurationMs: Long
    ): List<SubtitleCue> {
        if (samples.isEmpty()) return emptyList()
        val sorted = samples.sortedBy { it.timeMs }
        val safeStep = sampleStepMs.coerceIn(400L, 2_500L)
        val preRollMs = min(220L, safeStep / 3L).coerceAtLeast(0L)
        val cues = mutableListOf<SubtitleCue>()

        var curStartMs = (sorted[0].timeMs - preRollMs).coerceAtLeast(0L)
        var curEndMs = sorted[0].timeMs + safeStep
        var bestText = sorted[0].text

        for (i in 1 until sorted.size) {
            val item = sorted[i]
            val gapMs = item.timeMs - curEndMs
            val similar = computeNormalizedSimilarity(bestText, item.text) >= 0.72f
            if (similar && gapMs <= safeStep * 2L) {
                curEndMs = max(curEndMs, item.timeMs + safeStep)
                if (item.text.length > bestText.length && item.text.length <= bestText.length + 14) {
                    bestText = item.text
                }
            } else {
                val nextRawStart = (item.timeMs - preRollMs).coerceAtLeast(0L)
                val clampedEnd = min(curEndMs, nextRawStart.coerceAtLeast(curStartMs + 500L))
                val resolvedPrevEnd = max(clampedEnd, curStartMs + 650L)
                cues.add(
                    SubtitleCue(
                        startMs = curStartMs,
                        endMs = resolvedPrevEnd,
                        text = bestText
                    )
                )
                curStartMs = max(nextRawStart, resolvedPrevEnd + 40L).coerceAtMost(item.timeMs)
                curEndMs = item.timeMs + safeStep
                bestText = item.text
            }
        }
        val finalEnd = min(
            max(curEndMs, curStartMs + 750L),
            max(totalDurationMs, curStartMs + 750L)
        )
        cues.add(SubtitleCue(startMs = curStartMs, endMs = finalEnd, text = bestText))
        return cues
    }

    internal fun computeNormalizedSimilarity(a: String, b: String): Float {
        val na = a.lowercase(Locale.US).filter { it.isLetterOrDigit() || it == ' ' }.trim()
        val nb = b.lowercase(Locale.US).filter { it.isLetterOrDigit() || it == ' ' }.trim()
        if (na == nb) return 1f
        if (na.isEmpty() || nb.isEmpty()) return 0f
        if (na.contains(nb) || nb.contains(na)) {
            return min(na.length, nb.length).toFloat() / max(na.length, nb.length).toFloat()
        }
        val dist = levenshteinDistance(na, nb)
        return (1f - (dist.toFloat() / max(na.length, nb.length).toFloat())).coerceIn(0f, 1f)
    }

    private fun levenshteinDistance(s: String, t: String): Int {
        val n = s.length
        val m = t.length
        var prev = IntArray(m + 1) { it }
        var curr = IntArray(m + 1)
        for (i in 1..n) {
            curr[0] = i
            val sc = s[i - 1]
            for (j in 1..m) {
                val cost = if (sc == t[j - 1]) 0 else 1
                curr[j] = min(min(curr[j - 1] + 1, prev[j] + 1), prev[j - 1] + cost)
            }
            val tmp = prev
            prev = curr
            curr = tmp
        }
        return prev[m]
    }
}
