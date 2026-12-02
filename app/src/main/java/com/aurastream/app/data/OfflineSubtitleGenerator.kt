package com.aurastream.app.data

import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMuxer
import android.util.Base64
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
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.nio.ByteBuffer
import java.util.Locale
import javax.crypto.Cipher
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.SecretKeySpec

/**
 * Offline Voice-to-English Closed Caption (CC) Generator.
 *
 * Works exclusively on downloaded local episodes so live streams are never stalled.
 * Supports direct MP4 (`episode.mp4` / `video.mp4`), unencrypted HLS (`.ts` / `.m4s`),
 * and AES-128 encrypted HLS (`index.m3u8` + `key_*.key` / `data:` URI).
 * Extracts a compact AAC/M4A audio track, transcribes & translates speech to timestamped
 * English captions via Firebase AI Logic (`gemini-4-hydrogen` with automatic
 * `gemini-3.5-flash-lite` failover), and persists both `subtitles_en.json` and
 * `subtitles_en.vtt` inside the episode's offline directory.
 *
 * Created by AAA.
 */
object OfflineSubtitleGenerator {

    private const val TAG = "OfflineSubtitleGen"
    private const val SUBTITLE_JSON_FILENAME = "subtitles_en.json"
    private const val SUBTITLE_VTT_FILENAME = "subtitles_en.vtt"
    private const val MAX_INLINE_AUDIO_BYTES = 12 * 1024 * 1024 // 12 MB inline cap (< 20 MB limit)
    private const val MAX_INLINE_RAW_MEDIA_BYTES = 18 * 1024 * 1024
    private const val PRIMARY_TIMEOUT_MS = 35_000L
    private const val FALLBACK_TIMEOUT_MS = 45_000L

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

    @Volatile
    internal var testTranscriberOverride: (suspend (File, String) -> List<SubtitleCue>)? = null

    private val subtitleResponseSchema by lazy {
        Schema.obj(
            properties = mapOf(
                "cues" to Schema.array(
                    items = Schema.obj(
                        properties = mapOf(
                            "startMs" to Schema.integer(description = "Start time in milliseconds from the beginning of the video"),
                            "endMs" to Schema.integer(description = "End time in milliseconds (must be greater than startMs)"),
                            "text" to Schema.string(description = "Concise natural English subtitle line with zero emojis and zero Chinese characters")
                        )
                    ),
                    description = "Chronological English subtitle cues matching spoken dialogue"
                )
            )
        )
    }

    private fun subtitleGenerationConfig(level: ThinkingLevel) = generationConfig {
        temperature = 0.2f
        responseMimeType = "application/json"
        responseSchema = subtitleResponseSchema
        maxOutputTokens = 8192
        thinkingConfig = thinkingConfig {
            thinkingLevel = level
        }
    }

    private val primaryModel by lazy {
        Firebase.ai.generativeModel(
            modelName = "gemini-4-hydrogen",
            generationConfig = subtitleGenerationConfig(ThinkingLevel.LOW)
        )
    }

    private val fallbackModel by lazy {
        Firebase.ai.generativeModel(
            modelName = "gemini-3.5-flash-lite",
            generationConfig = subtitleGenerationConfig(ThinkingLevel.MINIMAL)
        )
    }

    fun resolveEpisodeDir(mediaDir: File, videoId: Int, epNum: Int): File {
        val primary = File(mediaDir, "${videoId}_ep$epNum")
        if (primary.exists()) return primary
        val legacy = File(mediaDir, "${videoId}_$epNum")
        if (legacy.exists()) return legacy
        return primary
    }

    fun hasSavedSubtitles(mediaDir: File, videoId: Int, epNum: Int): Boolean {
        val dir = resolveEpisodeDir(mediaDir, videoId, epNum)
        val jsonFile = File(dir, SUBTITLE_JSON_FILENAME)
        return jsonFile.exists() && jsonFile.length() > 10L
    }

    fun loadSavedSubtitles(mediaDir: File, videoId: Int, epNum: Int): List<SubtitleCue> {
        val dir = resolveEpisodeDir(mediaDir, videoId, epNum)
        val jsonFile = File(dir, SUBTITLE_JSON_FILENAME)
        if (!jsonFile.exists() || jsonFile.length() <= 2L) return emptyList()
        return runCatching {
            parseSubtitleCuesJson(jsonFile.readText())
        }.getOrDefault(emptyList())
    }

    fun deleteSavedSubtitles(mediaDir: File, videoId: Int, epNum: Int) {
        val dir = resolveEpisodeDir(mediaDir, videoId, epNum)
        runCatching { File(dir, SUBTITLE_JSON_FILENAME).delete() }
        runCatching { File(dir, SUBTITLE_VTT_FILENAME).delete() }
    }

    fun saveSubtitles(
        mediaDir: File,
        videoId: Int,
        epNum: Int,
        cues: List<SubtitleCue>
    ): File {
        val dir = resolveEpisodeDir(mediaDir, videoId, epNum).apply { mkdirs() }
        val sanitized = normalizeCues(cues)
        val jsonFile = File(dir, SUBTITLE_JSON_FILENAME)
        val arr = JSONArray()
        for (cue in sanitized) {
            val obj = JSONObject()
            obj.put("startMs", cue.startMs)
            obj.put("endMs", cue.endMs)
            obj.put("text", cue.text)
            arr.put(obj)
        }
        val root = JSONObject().put("cues", arr)
        jsonFile.writeText(root.toString())

        val vttFile = File(dir, SUBTITLE_VTT_FILENAME)
        vttFile.writeText(buildWebVtt(sanitized))
        return jsonFile
    }

    suspend fun generateEnglishSubtitlesForDownload(
        mediaDir: File,
        videoId: Int,
        epNum: Int,
        forceRegenerate: Boolean = false,
        onStatus: (String) -> Unit = {}
    ): Result<List<SubtitleCue>> = withContext(Dispatchers.IO) {
        if (!forceRegenerate && hasSavedSubtitles(mediaDir, videoId, epNum)) {
            val cached = loadSavedSubtitles(mediaDir, videoId, epNum)
            if (cached.isNotEmpty()) {
                return@withContext Result.success(cached)
            }
        }

        val episodeDir = resolveEpisodeDir(mediaDir, videoId, epNum)
        if (!episodeDir.exists()) {
            return@withContext Result.failure(
                IllegalStateException("Downloaded episode folder not found. Please download the episode first.")
            )
        }

        val tempFiles = mutableListOf<File>()
        try {
            onStatus("Extracting audio track...")
            val (payloadFile, mimeType) = prepareCompactMediaPayload(episodeDir, tempFiles)
                ?: return@withContext Result.failure(
                    IllegalStateException("Downloaded media file is missing or unreadable.")
                )

            testTranscriberOverride?.let { override ->
                onStatus("Transcribing voice to English CC...")
                val overrideCues = normalizeCues(override(payloadFile, mimeType))
                if (overrideCues.isEmpty()) {
                    return@withContext Result.failure(IllegalStateException("No spoken dialogue detected in this episode."))
                }
                saveSubtitles(mediaDir, videoId, epNum, overrideCues)
                return@withContext Result.success(overrideCues)
            }

            if (payloadFile.length() <= 0L) {
                return@withContext Result.failure(IllegalStateException("Extracted audio payload was empty."))
            }
            if (payloadFile.length() > MAX_INLINE_RAW_MEDIA_BYTES && mimeType == "video/mp4") {
                return@withContext Result.failure(
                    IllegalStateException("Episode audio extraction was unavailable and video exceeds 18 MB inline cap.")
                )
            }

            val bytes = readBoundedPayloadBytes(payloadFile, mimeType)
            if (bytes.isEmpty()) {
                return@withContext Result.failure(IllegalStateException("Extracted audio payload was empty."))
            }

            onStatus("Translating voice to English CC...")
            val promptText = buildString {
                appendLine("Listen carefully to the spoken dialogue in this short-drama episode and generate accurate, timestamped English closed captions (subtitles).")
                appendLine("Strict rules:")
                appendLine("1. Translate all spoken Chinese or foreign dialogue into natural, idiomatic English.")
                appendLine("2. Synchronize startMs and endMs (in milliseconds from 0) accurately with each spoken line.")
                appendLine("3. Keep each caption concise (1 to 2 short lines, max 75 characters per cue).")
                appendLine("4. Strictly ZERO emojis and ZERO Chinese characters in the output text.")
                appendLine("5. Do not invent dialogue during silent or music-only passages.")
            }

            val requestContent = content {
                inlineData(bytes, mimeType)
                text(promptText)
            }

            val rawJson = runWithFallback { model ->
                val buffer = StringBuilder()
                model.generateContentStream(requestContent).collect { chunk ->
                    chunk.text?.let { delta -> buffer.append(delta) }
                }
                buffer.toString().trim()
            }
            if (rawJson.isEmpty()) {
                return@withContext Result.failure(IllegalStateException("Voice transcription returned an empty response."))
            }

            val parsed = normalizeCues(parseSubtitleCuesJson(rawJson))
            if (parsed.isEmpty()) {
                return@withContext Result.failure(IllegalStateException("No spoken dialogue cues were detected in this episode."))
            }

            saveSubtitles(mediaDir, videoId, epNum, parsed)
            onStatus("English CC ready (${parsed.size} lines)")
            Result.success(parsed)
        } catch (ce: CancellationException) {
            throw ce
        } catch (te: TimeoutCancellationException) {
            Log.e(TAG, "Voice CC generation timed out", te)
            Result.failure(IllegalStateException("Voice CC generation timed out. Please try again on a stable connection."))
        } catch (e: Exception) {
            Log.e(TAG, "Voice CC generation failed", e)
            Result.failure(IllegalStateException(e.localizedMessage ?: "Failed to generate English CC."))
        } finally {
            tempFiles.forEach { tmp -> runCatching { tmp.delete() } }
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

    private suspend fun <T> runWithFallback(block: suspend (GenerativeModel) -> T): T {
        try {
            return withTimeout(PRIMARY_TIMEOUT_MS) { block(primaryModel) }
        } catch (e: TimeoutCancellationException) {
            currentCoroutineContext().ensureActive()
            Log.w(TAG, "Primary CC model timed out after ${PRIMARY_TIMEOUT_MS}ms; failing over", e)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            if (!isTransientAiFailure(e)) {
                throw e
            }
            Log.w(TAG, "Primary CC model hit transient failure; failing over", e)
        }
        return withTimeout(FALLBACK_TIMEOUT_MS) { block(fallbackModel) }
    }

    private fun readBoundedPayloadBytes(payloadFile: File, mimeType: String): ByteArray {
        val raw = payloadFile.readBytes()
        if (raw.size <= MAX_INLINE_AUDIO_BYTES) return raw
        return when (mimeType) {
            // MPEG-TS uses fixed 188-byte transport packets, so aligning cut to 188 bytes stays valid
            "video/mp2t" -> raw.copyOf((MAX_INLINE_AUDIO_BYTES / 188) * 188)
            else -> if (raw.size <= MAX_INLINE_RAW_MEDIA_BYTES) raw else raw.copyOf(MAX_INLINE_RAW_MEDIA_BYTES)
        }
    }

    internal fun parseSubtitleCuesJson(jsonText: String): List<SubtitleCue> {
        val result = mutableListOf<SubtitleCue>()
        val root = JSONObject(jsonText)
        val arr = root.optJSONArray("cues") ?: return emptyList()
        for (i in 0 until arr.length()) {
            val obj = arr.optJSONObject(i) ?: continue
            val startMs = obj.optLong("startMs", -1L)
            val endMs = obj.optLong("endMs", -1L)
            val rawText = obj.optString("text", "")
            val cleanText = DramaTranslator.stripEmojis(rawText)
                .replace(Regex("[\\u4E00-\\u9FFF]+"), "")
                .replace(Regex("\\s+"), " ")
                .trim()
            if (startMs >= 0L && endMs > startMs && cleanText.isNotBlank()) {
                result.add(
                    SubtitleCue(
                        startMs = startMs,
                        endMs = endMs,
                        text = cleanText
                    )
                )
            }
        }
        return normalizeCues(result)
    }

    internal fun normalizeCues(cues: List<SubtitleCue>): List<SubtitleCue> {
        if (cues.isEmpty()) return emptyList()
        val sorted = cues
            .mapNotNull { cue ->
                val clean = DramaTranslator.stripEmojis(cue.text)
                    .replace(Regex("[\\u4E00-\\u9FFF]+"), "")
                    .replace(Regex("\\s+"), " ")
                    .trim()
                if (clean.isBlank()) null
                else {
                    val safeStart = cue.startMs.coerceAtLeast(0L)
                    val safeEnd = cue.endMs.coerceAtLeast(safeStart + 600L)
                    SubtitleCue(startMs = safeStart, endMs = safeEnd, text = clean)
                }
            }
            .sortedBy { it.startMs }

        val deduplicated = mutableListOf<SubtitleCue>()
        for (cue in sorted) {
            val prev = deduplicated.lastOrNull()
            if (prev != null && prev.text.equals(cue.text, ignoreCase = true) && cue.startMs <= prev.endMs + 400L) {
                deduplicated[deduplicated.lastIndex] = SubtitleCue(
                    startMs = prev.startMs,
                    endMs = maxOf(prev.endMs, cue.endMs),
                    text = prev.text
                )
            } else {
                deduplicated.add(cue)
            }
        }
        return deduplicated
    }

    internal fun buildWebVtt(cues: List<SubtitleCue>): String {
        val sb = StringBuilder("WEBVTT\n\n")
        cues.forEachIndexed { idx, cue ->
            sb.append(idx + 1).append('\n')
            sb.append(formatVttTimestamp(cue.startMs))
                .append(" --> ")
                .append(formatVttTimestamp(cue.endMs))
                .append('\n')
            sb.append(cue.text).append("\n\n")
        }
        return sb.toString()
    }

    private fun formatVttTimestamp(ms: Long): String {
        val totalMs = ms.coerceAtLeast(0L)
        val hours = totalMs / 3_600_000L
        val minutes = (totalMs % 3_600_000L) / 60_000L
        val seconds = (totalMs % 60_000L) / 1_000L
        val millis = totalMs % 1_000L
        return String.format(Locale.US, "%02d:%02d:%02d.%03d", hours, minutes, seconds, millis)
    }

    private fun prepareCompactMediaPayload(
        episodeDir: File,
        tempFiles: MutableList<File>
    ): Pair<File, String>? {
        val tempAudioOut = File(episodeDir, "temp_cc_extract.m4a").also { tempFiles.add(it) }

        // 1. Direct MP4 downloads (`episode.mp4` from AuraApiClient or legacy `video.mp4`)
        val mp4File = listOf("episode.mp4", "video.mp4")
            .map { File(episodeDir, it) }
            .firstOrNull { it.exists() && it.isFile && it.length() > 512L }
        if (mp4File != null) {
            val extracted = runCatching {
                extractAudioTrackToM4a(listOf(mp4File), tempAudioOut)
            }.getOrDefault(false)
            if (extracted && tempAudioOut.exists() && tempAudioOut.length() > 256L) {
                return tempAudioOut to "audio/mp4"
            }
            return mp4File to "video/mp4"
        }

        // 2. Local VOD HLS (`index.m3u8` + segments, supporting both unencrypted and AES-128 encrypted + fMP4)
        val localIndex = File(episodeDir, "index.m3u8")
        if (localIndex.exists() && localIndex.isFile && localIndex.length() > 16L) {
            prepareHlsPayload(episodeDir, localIndex, tempAudioOut, tempFiles)?.let { return it }
        }

        // 3. Fallback scan for raw unencrypted .ts segments
        val tsSegments = episodeDir.listFiles { f ->
            f.isFile && f.name.endsWith(".ts", ignoreCase = true) && !f.name.startsWith("temp_cc_") && f.length() > 256L
        }?.sortedBy { file ->
            Regex("(\\d+)").find(file.name)?.groupValues?.getOrNull(1)?.toIntOrNull() ?: Int.MAX_VALUE
        }.orEmpty()

        if (tsSegments.isNotEmpty()) {
            val concatTs = File(episodeDir, "temp_cc_concat.ts").also { tempFiles.add(it) }
            if (concatFiles(tsSegments, concatTs, maxBytes = 48L * 1024L * 1024L)) {
                val extracted = runCatching {
                    extractAudioTrackToM4a(listOf(concatTs), tempAudioOut)
                }.getOrDefault(false)
                if (extracted && tempAudioOut.exists() && tempAudioOut.length() > 256L) {
                    return tempAudioOut to "audio/mp4"
                }
                return concatTs to "video/mp2t"
            }
        }

        // 4. Any other local media file
        val anyMedia = episodeDir.listFiles()?.firstOrNull { f ->
            f.isFile && f.length() > 512L &&
                !f.name.startsWith("temp_cc_") &&
                !f.name.endsWith(".json") &&
                !f.name.endsWith(".vtt") &&
                !f.name.endsWith(".m3u8") &&
                !f.name.endsWith(".key") &&
                !f.name.endsWith(".tmp")
        }
        return anyMedia?.let { it to "video/mp4" }
    }

    private fun prepareHlsPayload(
        episodeDir: File,
        indexFile: File,
        tempAudioOut: File,
        tempFiles: MutableList<File>
    ): Pair<File, String>? {
        val text = runCatching { indexFile.readText() }.getOrNull().orEmpty()
        if (!text.contains("#EXTM3U")) return null

        val uriAttrRegex = Regex("""URI=(?:"([^"]+)"|'([^']+)'|([^,\s]+))""", RegexOption.IGNORE_CASE)
        val methodRegex = Regex("""METHOD=([A-Z0-9-]+)""", RegexOption.IGNORE_CASE)
        val ivRegex = Regex("""IV=0x([0-9a-fA-F]+)""", RegexOption.IGNORE_CASE)

        var mediaSequence = 0L
        var activeMethod = "NONE"
        var activeKeyBytes: ByteArray? = null
        var activeIvSpec: ByteArray? = null
        var initMapFile: File? = null
        val preparedSegments = mutableListOf<File>()
        var segCounter = 0

        for (rawLine in text.lineSequence()) {
            val line = rawLine.trim()
            if (line.isEmpty()) continue
            if (line.startsWith("#EXT-X-MEDIA-SEQUENCE:", ignoreCase = true)) {
                mediaSequence = line.substringAfter(":").trim().toLongOrNull() ?: 0L
                continue
            }
            if (line.startsWith("#EXT-X-MAP", ignoreCase = true)) {
                val m = uriAttrRegex.find(line)
                val uri = m?.let { mr -> (1..3).firstNotNullOfOrNull { idx -> mr.groupValues.getOrNull(idx)?.takeIf { s -> s.isNotBlank() } } }
                if (!uri.isNullOrBlank()) {
                    val mapFile = File(episodeDir, uri)
                    if (mapFile.exists() && mapFile.isFile) {
                        initMapFile = mapFile
                    }
                }
                continue
            }
            if (line.startsWith("#EXT-X-KEY", ignoreCase = true)) {
                activeMethod = methodRegex.find(line)?.groupValues?.getOrNull(1)?.uppercase(Locale.US) ?: "NONE"
                activeKeyBytes = if (activeMethod == "AES-128") {
                    val m = uriAttrRegex.find(line)
                    val uri = m?.let { mr -> (1..3).firstNotNullOfOrNull { idx -> mr.groupValues.getOrNull(idx)?.takeIf { s -> s.isNotBlank() } } }
                    loadAesKeyBytes(episodeDir, uri)
                } else {
                    null
                }
                val ivHex = ivRegex.find(line)?.groupValues?.getOrNull(1)
                activeIvSpec = if (!ivHex.isNullOrBlank()) hexTo16ByteIv(ivHex) else null
                continue
            }
            if (line.startsWith("#")) continue

            val segFile = File(episodeDir, line)
            if (!segFile.exists() || !segFile.isFile || segFile.length() <= 0L) continue
            val currentSeq = mediaSequence + segCounter
            segCounter++

            val keyBytes = activeKeyBytes
            if (activeMethod == "AES-128" && keyBytes != null && keyBytes.size == 16) {
                val iv = activeIvSpec ?: sequenceToIv(currentSeq)
                val decOut = File(episodeDir, "temp_cc_dec_${segCounter}_${segFile.name}").also { tempFiles.add(it) }
                val ok = decryptAes128Segment(segFile, decOut, keyBytes, iv)
                if (ok && decOut.exists() && decOut.length() > 0L) {
                    preparedSegments.add(decOut)
                }
            } else {
                preparedSegments.add(segFile)
            }
        }

        if (preparedSegments.isEmpty()) return null

        val isFmp4 = initMapFile != null || preparedSegments.first().name.endsWith(".m4s", ignoreCase = true)
        if (isFmp4) {
            val allParts = buildList {
                initMapFile?.let { add(it) }
                addAll(preparedSegments)
            }
            val concatMp4 = File(episodeDir, "temp_cc_fmp4.mp4").also { tempFiles.add(it) }
            if (concatFiles(allParts, concatMp4, maxBytes = 48L * 1024L * 1024L)) {
                val extracted = runCatching {
                    extractAudioTrackToM4a(listOf(concatMp4), tempAudioOut)
                }.getOrDefault(false)
                if (extracted && tempAudioOut.exists() && tempAudioOut.length() > 256L) {
                    return tempAudioOut to "audio/mp4"
                }
                return concatMp4 to "video/mp4"
            }
        } else {
            val concatTs = File(episodeDir, "temp_cc_concat.ts").also { tempFiles.add(it) }
            if (concatFiles(preparedSegments, concatTs, maxBytes = 48L * 1024L * 1024L)) {
                val extracted = runCatching {
                    extractAudioTrackToM4a(listOf(concatTs), tempAudioOut)
                }.getOrDefault(false)
                if (extracted && tempAudioOut.exists() && tempAudioOut.length() > 256L) {
                    return tempAudioOut to "audio/mp4"
                }
                return concatTs to "video/mp2t"
            }
        }
        return null
    }

    internal fun loadAesKeyBytes(episodeDir: File, keyUri: String?): ByteArray? {
        if (keyUri.isNullOrBlank()) return null
        if (keyUri.startsWith("data:", ignoreCase = true)) {
            val base64Part = keyUri.substringAfter(",", "")
            if (base64Part.isBlank()) return null
            return runCatching {
                val decoded = Base64.decode(base64Part.trim(), Base64.DEFAULT)
                if (decoded.size == 16) decoded else null
            }.getOrNull()
        }
        val keyFile = File(episodeDir, keyUri)
        if (!keyFile.exists() || !keyFile.isFile) return null
        val bytes = runCatching { keyFile.readBytes() }.getOrNull() ?: return null
        return if (bytes.size == 16) bytes else null
    }

    internal fun hexTo16ByteIv(hexRaw: String): ByteArray {
        val clean = hexRaw.removePrefix("0x").removePrefix("0X").padStart(32, '0').takeLast(32)
        val out = ByteArray(16)
        for (i in 0 until 16) {
            out[i] = clean.substring(i * 2, i * 2 + 2).toInt(16).toByte()
        }
        return out
    }

    internal fun sequenceToIv(seq: Long): ByteArray {
        val iv = ByteArray(16)
        for (i in 0 until 8) {
            iv[8 + i] = ((seq ushr ((7 - i) * 8)) and 0xFFL).toByte()
        }
        return iv
    }

    internal fun decryptAes128Segment(
        encryptedFile: File,
        outFile: File,
        keyBytes: ByteArray,
        ivBytes: ByteArray
    ): Boolean {
        val cipherBytes = runCatching { encryptedFile.readBytes() }.getOrNull() ?: return false
        if (cipherBytes.isEmpty()) return false
        val keySpec = SecretKeySpec(keyBytes, "AES")
        val ivSpec = IvParameterSpec(ivBytes)
        val plain = runCatching {
            val cipher = Cipher.getInstance("AES/CBC/PKCS5Padding")
            cipher.init(Cipher.DECRYPT_MODE, keySpec, ivSpec)
            cipher.doFinal(cipherBytes)
        }.getOrElse {
            runCatching {
                val alignedLen = (cipherBytes.size / 16) * 16
                if (alignedLen <= 0) return false
                val cipher = Cipher.getInstance("AES/CBC/NoPadding")
                cipher.init(Cipher.DECRYPT_MODE, keySpec, ivSpec)
                cipher.doFinal(cipherBytes, 0, alignedLen)
            }.getOrNull() ?: return false
        }
        if (plain.isEmpty()) return false
        outFile.writeBytes(plain)
        return true
    }

    private fun concatFiles(files: List<File>, outFile: File, maxBytes: Long): Boolean {
        return runCatching {
            outFile.outputStream().buffered().use { out ->
                val buf = ByteArray(64 * 1024)
                var written = 0L
                for (file in files) {
                    if (written >= maxBytes && written > 0L) break
                    file.inputStream().use { ins ->
                        while (true) {
                            val r = ins.read(buf)
                            if (r == -1) break
                            out.write(buf, 0, r)
                            written += r
                        }
                    }
                }
            }
            outFile.exists() && outFile.length() > 256L
        }.getOrDefault(false)
    }

    private fun extractAudioTrackToM4a(sourceFiles: List<File>, outputFile: File): Boolean {
        if (sourceFiles.isEmpty()) return false
        runCatching { if (outputFile.exists()) outputFile.delete() }

        var muxer: MediaMuxer? = null
        var muxerTrackIndex = -1
        var muxerStarted = false
        var cumulativePtsUs = 0L
        val buffer = ByteBuffer.allocate(256 * 1024)
        val bufferInfo = MediaCodec.BufferInfo()

        try {
            for (file in sourceFiles) {
                val extractor = MediaExtractor()
                try {
                    extractor.setDataSource(file.absolutePath)
                    var audioTrackIdx = -1
                    var audioFormat: MediaFormat? = null
                    for (i in 0 until extractor.trackCount) {
                        val format = extractor.getTrackFormat(i)
                        val mime = format.getString(MediaFormat.KEY_MIME).orEmpty()
                        if (mime.startsWith("audio/")) {
                            audioTrackIdx = i
                            audioFormat = format
                            break
                        }
                    }
                    if (audioTrackIdx < 0 || audioFormat == null) continue
                    extractor.selectTrack(audioTrackIdx)

                    if (muxer == null) {
                        muxer = MediaMuxer(outputFile.absolutePath, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
                        muxerTrackIndex = muxer.addTrack(audioFormat)
                        muxer.start()
                        muxerStarted = true
                    }

                    var firstPtsInFile = -1L
                    var lastPtsInFile = 0L
                    while (true) {
                        buffer.clear()
                        val sampleSize = extractor.readSampleData(buffer, 0)
                        if (sampleSize < 0) break
                        val rawPts = extractor.sampleTime
                        if (firstPtsInFile < 0L) {
                            firstPtsInFile = rawPts.coerceAtLeast(0L)
                        }
                        val normalizedPts = (rawPts - firstPtsInFile).coerceAtLeast(0L) + cumulativePtsUs
                        lastPtsInFile = maxOf(lastPtsInFile, normalizedPts)
                        bufferInfo.offset = 0
                        bufferInfo.size = sampleSize
                        bufferInfo.presentationTimeUs = normalizedPts
                        bufferInfo.flags = extractor.sampleFlags
                        muxer.writeSampleData(muxerTrackIndex, buffer, bufferInfo)
                        extractor.advance()
                        if (outputFile.length() >= MAX_INLINE_AUDIO_BYTES) break
                    }
                    cumulativePtsUs = lastPtsInFile + 23_000L
                    if (outputFile.length() >= MAX_INLINE_AUDIO_BYTES) break
                } finally {
                    runCatching { extractor.release() }
                }
            }
            return muxerStarted && outputFile.exists() && outputFile.length() > 256L
        } finally {
            if (muxer != null) {
                if (muxerStarted) {
                    runCatching { muxer.stop() }
                }
                runCatching { muxer.release() }
            }
        }
    }
}
