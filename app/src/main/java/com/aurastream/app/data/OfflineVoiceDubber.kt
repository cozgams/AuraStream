package com.aurastream.app.data

import android.content.Context
import android.os.Bundle
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import android.util.Log
import com.google.firebase.Firebase
import com.google.firebase.ai.GenerativeModel
import com.google.firebase.ai.ai
import com.google.firebase.appcheck.FirebaseAppCheck
import kotlinx.coroutines.tasks.await
import com.google.firebase.ai.type.InlineDataPart
import com.google.firebase.ai.type.PublicPreviewAPI
import com.google.firebase.ai.type.QuotaExceededException
import com.google.firebase.ai.type.RequestTimeoutException
import com.google.firebase.ai.type.ResponseModality
import com.google.firebase.ai.type.Schema
import com.google.firebase.ai.type.ServerException
import com.google.firebase.ai.type.SpeechConfig
import com.google.firebase.ai.type.ThinkingLevel
import com.google.firebase.ai.type.Voice
import com.google.firebase.ai.type.content
import com.google.firebase.ai.type.generationConfig
import com.google.firebase.ai.type.thinkingConfig
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.longOrNull
import java.io.File
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import kotlin.coroutines.resume

@Serializable
data class DubLine(
    val startMs: Long,
    val endMs: Long,
    val text: String,
    val speaker: String = "F1",
    val emotion: String = "neutral"
)

@Serializable
data class DubMeta(
    val videoId: Int,
    val epNum: Int,
    val durationMs: Long,
    val lineCount: Int,
    val speakerCount: Int,
    val voiceEngine: String,
    val createdAtMs: Long
)

data class DubResult(
    val wavFile: File,
    val lineCount: Int,
    val speakerCount: Int,
    val durationMs: Long,
    val voiceEngine: String
)

/**
 * Full AI English Voice Dubbing engine for downloaded non-English (Chinese, Japanese, Korean, etc.)
 * episodes. Uses Firebase AI Logic:
 * 1. `gemini-4-hydrogen` (`ThinkingLevel.LOW`) + `gemini-3.5-flash-lite` (`ThinkingLevel.MINIMAL`)
 *    fallback to transcribe & adapt foreign dialogue into dub-length, time-synced English lines with
 *    speaker identity (`F1`, `F2`, `M1`, `M2`, `M3`) and emotion.
 * 2. `gemini-3.1-flash-tts-preview` (`ResponseModality.AUDIO`) with distinct male/female voices
 *    (`Kore`, `Aoede`, `Charon`, `Puck`, `Fenrir`) and automatic on-device Android TTS fallback.
 * 3. Sample-accurate 24kHz WAV timeline assembly played via ExoPlayer MergingMediaSource with the
 *    original audio track completely silenced so ONLY English voices play in exact sync with video.
 */
object OfflineVoiceDubber {
    private const val TAG = "OfflineVoiceDubber"
    private const val SCRIPT_PRIMARY_TIMEOUT_MS = 45_000L
    private const val SCRIPT_FALLBACK_TIMEOUT_MS = 50_000L
    private const val TTS_CALL_TIMEOUT_MS = 28_000L
    private const val MAX_TTS_CONCURRENCY = 2
    private const val DUB_WAV_NAME = "dub_en.wav"
    private const val DUB_META_NAME = "dub_en_meta.json"
    private const val SUBTITLE_CUES_NAME = "subtitle_cues.json"

    private val metaJson = Json { ignoreUnknownKeys = true; encodeDefaults = true }

    private val TRANSIENT_HTTP_STATUS_REGEX = Regex("\\b(?:429|503|504)\\b")
    private val NON_TRANSIENT_HTTP_STATUS_REGEX = Regex("\\b(?:400|401|403)\\b")
    private val TRANSIENT_SERVER_PHRASES = listOf(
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

    private val dubScriptSchema = Schema.obj(
        properties = mapOf(
            "lines" to Schema.array(
                items = Schema.obj(
                    properties = mapOf(
                        "startMs" to Schema.integer(description = "Line start time in milliseconds relative to this audio clip start (0)"),
                        "endMs" to Schema.integer(description = "Line end time in milliseconds relative to this audio clip start"),
                        "speaker" to Schema.enumeration(
                            values = listOf("F1", "F2", "M1", "M2", "M3"),
                            description = "Speaker ID by gender/pitch: F1 lead female, F2 other female, M1 lead male, M2 other male, M3 deeper male"
                        ),
                        "emotion" to Schema.enumeration(
                            values = listOf("neutral", "angry", "sad", "excited", "whisper", "gentle"),
                            description = "Vocal delivery tone"
                        ),
                        "text" to Schema.string(description = "Concise, natural spoken English dub line sized to fit startMs..endMs; ASCII English only")
                    )
                ),
                description = "Chronological English voice-dubbing lines translated from all spoken non-English dialogue"
            )
        )
    )

    private const val SCRIPT_SYSTEM_INSTRUCTION_TEXT =
        "You are a professional TV drama English voice-dubbing director and translator. " +
            "All source videos have spoken Chinese (Mandarin/Cantonese), Japanese, Korean, Thai, or other non-English dialogue. " +
            "Listen carefully to EVERY spoken utterance in the audio clip and translate it into natural, punchy spoken English dubbing dialogue. " +
            "CRITICAL RULES: " +
            "1. Output ONLY valid JSON object {\"lines\":[{\"startMs\":0,\"endMs\":1800,\"speaker\":\"F1\",\"emotion\":\"neutral\",\"text\":\"...\"}]} with English text only (zero Chinese, Japanese, Korean, or emoji characters). " +
            "2. Keep each line concise so a voice actor can naturally speak it within the exact startMs..endMs window (roughly 12-16 English characters per second). " +
            "3. Assign consistent speaker IDs (F1/F2 for female voices, M1/M2/M3 for male voices) and accurate emotion (neutral, angry, sad, excited, whisper, gentle). " +
            "4. Start each startMs right when the voice begins speaking and endMs when the voice finishes. " +
            "5. Skip background music, silence, and sound effects — output only spoken dialogue."

    private val scriptSystemInstruction = content {
        text(SCRIPT_SYSTEM_INSTRUCTION_TEXT)
    }

    private fun scriptConfig(level: ThinkingLevel) = generationConfig {
        responseMimeType = "application/json"
        responseSchema = dubScriptSchema
        maxOutputTokens = 8192
        thinkingConfig = thinkingConfig {
            thinkingLevel = level
        }
    }

    private val primaryScriptModel: GenerativeModel by lazy {
        Firebase.ai.generativeModel(
            modelName = AuraGeminiKeyManager.MODEL_PRIMARY,
            generationConfig = scriptConfig(ThinkingLevel.LOW),
            systemInstruction = scriptSystemInstruction
        )
    }

    private val fallbackScriptModel: GenerativeModel by lazy {
        Firebase.ai.generativeModel(
            modelName = AuraGeminiKeyManager.MODEL_FAST_LITE,
            generationConfig = scriptConfig(ThinkingLevel.MINIMAL),
            systemInstruction = scriptSystemInstruction
        )
    }

    private val ttsModelsByVoice = ConcurrentHashMap<String, GenerativeModel>()

    internal fun voiceNameForSpeaker(speaker: String): String = when (speaker.uppercase(Locale.US)) {
        "F1" -> "Kore"
        "F2" -> "Aoede"
        "M1" -> "Charon"
        "M2" -> "Puck"
        "M3" -> "Fenrir"
        else -> "Kore"
    }

    @OptIn(PublicPreviewAPI::class)
    private fun getOrCreateTtsModel(voiceName: String): GenerativeModel {
        return ttsModelsByVoice.getOrPut(voiceName) {
            Firebase.ai.generativeModel(
                modelName = AuraGeminiKeyManager.MODEL_TTS,
                generationConfig = generationConfig {
                    responseModalities = listOf(ResponseModality.AUDIO)
                    speechConfig = SpeechConfig(voice = Voice(voiceName))
                }
            )
        }
    }

    /** Deterministic hooks for local JVM / Robolectric tests (never set in production). */
    internal var testScriptTranscriberOverride: (suspend (File, String, Long) -> List<DubLine>)? = null
    internal var testVoiceSynthesizerOverride: (suspend (DubLine, String) -> ShortArray)? = null

    fun resolveEpisodeDir(mediaDir: File, videoId: Int, epNum: Int): File =
        File(mediaDir, "${videoId}_ep${epNum}")

    fun dubAudioFile(mediaDir: File, videoId: Int, epNum: Int): File =
        File(resolveEpisodeDir(mediaDir, videoId, epNum), DUB_WAV_NAME)

    fun dubMetaFile(mediaDir: File, videoId: Int, epNum: Int): File =
        File(resolveEpisodeDir(mediaDir, videoId, epNum), DUB_META_NAME)

    fun subtitleCuesFile(mediaDir: File, videoId: Int, epNum: Int): File =
        File(resolveEpisodeDir(mediaDir, videoId, epNum), SUBTITLE_CUES_NAME)

    fun findSavedDubPath(mediaDir: File, videoId: Int, epNum: Int): String? {
        val f = dubAudioFile(mediaDir, videoId, epNum)
        return if (f.exists() && f.isFile && f.length() > 44L) f.absolutePath else null
    }

    fun loadSavedDubMeta(mediaDir: File, videoId: Int, epNum: Int): DubMeta? {
        val f = dubMetaFile(mediaDir, videoId, epNum)
        if (!f.exists() || f.length() <= 0L) return null
        return runCatching { metaJson.decodeFromString<DubMeta>(f.readText()) }.getOrNull()
    }

    fun saveSubtitleCues(mediaDir: File, videoId: Int, epNum: Int, cues: List<SubtitleCue>) {
        if (cues.isEmpty()) return
        runCatching {
            val epDir = resolveEpisodeDir(mediaDir, videoId, epNum)
            if (!epDir.exists()) epDir.mkdirs()
            subtitleCuesFile(mediaDir, videoId, epNum).writeText(metaJson.encodeToString(cues))
        }
    }

    fun loadSavedSubtitleCues(mediaDir: File, videoId: Int, epNum: Int): List<SubtitleCue> {
        val f = subtitleCuesFile(mediaDir, videoId, epNum)
        if (!f.exists() || f.length() <= 0L) return emptyList()
        return runCatching { metaJson.decodeFromString<List<SubtitleCue>>(f.readText()) }
            .getOrDefault(emptyList())
    }

    fun deleteSavedDub(mediaDir: File, videoId: Int, epNum: Int) {
        runCatching { dubAudioFile(mediaDir, videoId, epNum).delete() }
        runCatching { dubMetaFile(mediaDir, videoId, epNum).delete() }
    }

    /**
     * Full 4-stage English Voice Dubbing pipeline supporting BOTH downloaded episodes AND live streaming episodes.
     * Uses the user's Multi-API-Key Pool (`AuraGeminiKeyManager`) with automatic proxy-style rotation on HTTP 429,
     * keeping Firebase AI Logic strictly disabled on the Public Edition and active as a fallback on the Personal Edition.
     */
    suspend fun dubDownloadedEpisode(
        context: Context?,
        mediaDir: File,
        videoId: Int,
        epNum: Int,
        localPath: String,
        forceRegenerate: Boolean = false,
        streamUrl: String = "",
        streamHeaders: Map<String, String> = emptyMap(),
        subtitleCues: List<SubtitleCue> = emptyList(),
        episodeTitle: String = "",
        onProgress: (String) -> Unit = {}
    ): Result<DubResult> = withContext(Dispatchers.IO) {
        val outWav = dubAudioFile(mediaDir, videoId, epNum)
        if (!forceRegenerate && outWav.exists() && outWav.length() > 44L) {
            val meta = loadSavedDubMeta(mediaDir, videoId, epNum)
            return@withContext Result.success(
                DubResult(
                    wavFile = outWav,
                    lineCount = meta?.lineCount ?: 0,
                    speakerCount = meta?.speakerCount ?: 1,
                    durationMs = meta?.durationMs ?: 0L,
                    voiceEngine = meta?.voiceEngine ?: "Gemini Voice"
                )
            )
        }

        val hasTestOverrides = testScriptTranscriberOverride != null || testVoiceSynthesizerOverride != null
        val hasUserKeyPool = AuraGeminiKeyManager.hasActiveOrUsableKey()
        val canUseFirebaseAi = AuraGeminiKeyManager.isFirebaseAiAvailable(context)
        val epDir = resolveEpisodeDir(mediaDir, videoId, epNum)
        val effectiveSubtitleCues = if (subtitleCues.isNotEmpty()) {
            if (epDir.exists()) saveSubtitleCues(mediaDir, videoId, epNum, subtitleCues)
            subtitleCues
        } else {
            loadSavedSubtitleCues(mediaDir, videoId, epNum)
        }

        if (!hasTestOverrides && !hasUserKeyPool && !canUseFirebaseAi && effectiveSubtitleCues.isEmpty()) {
            return@withContext Result.failure(
                IllegalStateException("Add your free Google AI Studio API key in Settings to enable AI Voice Dubbing.")
            )
        }

        val tempDir = File(mediaDir, "dub_tmp_${videoId}_${epNum}_${System.currentTimeMillis()}").apply { mkdirs() }
        var sourceFile = AuraRepository.resolveLocalFile(localPath)
            ?: File(localPath.removePrefix("file://")).takeIf { it.exists() && it.isFile }
            ?: listOf(File(epDir, "index.m3u8"), File(epDir, "episode.mp4"), File(epDir, "video.mp4"))
                .firstOrNull { it.exists() && it.length() > 0L }
        var downloadedLiveStreamToTemp = false
        var liveStreamDownloadError: Throwable? = null

        val androidTtsSession = AndroidTtsFallbackSession(context)
        try {
            // If dubbing a live streaming episode that hasn't been downloaded yet, cache stream media in tempDir so it is auto-cleaned
            if ((sourceFile == null || !sourceFile.exists()) && streamUrl.startsWith("http", ignoreCase = true)) {
                val streamCacheDir = File(tempDir, "stream_cache").apply { mkdirs() }
                onProgress("Caching live stream audio...")
                val downloadedFile = try {
                    AuraApiClient.downloadEpisodeMedia(
                        streamUrl = streamUrl,
                        headers = streamHeaders,
                        targetDir = streamCacheDir,
                        onProgress = { _, _, pct, _ ->
                            onProgress("Caching live stream audio (${pct.coerceIn(0, 99)}%)...")
                        }
                    ).first
                } catch (ce: CancellationException) {
                    throw ce
                } catch (t: Throwable) {
                    currentCoroutineContext().ensureActive()
                    liveStreamDownloadError = t
                    Log.w(TAG, "Live stream audio cache failed for v${videoId}_ep${epNum}: ${t.message}")
                    null
                }
                if (downloadedFile != null && downloadedFile.exists()) {
                    sourceFile = downloadedFile
                    downloadedLiveStreamToTemp = true
                }
            }
            // Stage 1: Extract & chunk audio with exact video timeline anchors (if sourceFile exists)
            val extracted = if (sourceFile != null && sourceFile.exists()) {
                onProgress("Extracting audio track...")
                DubAudioTimelineProcessor.prepareTimelineAudioChunks(
                    sourceFile = sourceFile,
                    tempDir = tempDir,
                    allowRawTsFallback = testScriptTranscriberOverride != null
                )
            } else {
                null
            }

            if (extracted == null && effectiveSubtitleCues.isEmpty()) {
                val liveErr = liveStreamDownloadError
                if (liveErr != null) {
                    return@withContext Result.failure(
                        IllegalStateException(formatFriendlyDubError(liveErr), liveErr)
                    )
                }
                return@withContext Result.failure(
                    IllegalStateException(
                        if (sourceFile == null || !sourceFile.exists()) {
                            "Episode audio stream is not ready yet. Wait for playback to start or download the episode first."
                        } else {
                            "Could not extract an audio track from this episode."
                        }
                    )
                )
            }

            // Stage 2: Transcribe & translate foreign speech -> timed multi-speaker English script
            val allLines = mutableListOf<DubLine>()
            var lastContextLine = ""
            var lastTranscriptionError: Throwable? = null

            if (extracted != null) {
                val totalChunks = extracted.chunks.size
                for ((idx, chunk) in extracted.chunks.withIndex()) {
                    currentCoroutineContext().ensureActive()
                    onProgress(
                        if (totalChunks > 1) "Translating speech (${idx + 1}/$totalChunks)..."
                        else "Translating speech to English..."
                    )
                    val scriptOverride = testScriptTranscriberOverride
                    val localLines = if (scriptOverride != null) {
                        scriptOverride(chunk.file, chunk.mimeType, chunk.startMs)
                    } else {
                        if (chunk.mimeType == "video/mp2t") {
                            lastTranscriptionError = IllegalStateException("Could not decode MPEG-TS audio stream for voice dubbing.")
                            emptyList()
                        } else {
                            val audioBytes = chunk.file.readBytes()
                            if (audioBytes.isEmpty()) {
                                emptyList()
                            } else {
                                val promptText = buildScriptPrompt(
                                    chunkIndex = idx,
                                    totalChunks = totalChunks,
                                    chunkDurationMs = chunk.durationMs,
                                    previousLine = lastContextLine
                                )
                                try {
                                    transcribeAudioChunkWithPoolOrFirebase(
                                        audioBytes = audioBytes,
                                        mimeType = chunk.mimeType,
                                        promptText = promptText
                                    )
                                } catch (ce: CancellationException) {
                                    throw ce
                                } catch (t: Throwable) {
                                    lastTranscriptionError = t
                                    Log.w(TAG, "Chunk $idx audio transcription failed: ${t.message}")
                                    emptyList()
                                }
                            }
                        }
                    }
                    val anchored = anchorChunkLines(localLines, chunk.startMs, chunk.durationMs)
                    if (anchored.isNotEmpty()) {
                        allLines.addAll(anchored)
                        lastContextLine = anchored.last().text
                    }
                }
            }

            if (allLines.isEmpty() && effectiveSubtitleCues.isEmpty() && lastTranscriptionError != null) {
                throw lastTranscriptionError
            }

            // Fallback / Augmentation: If audio transcription returned no lines, build timed lines from subtitleCues
            if (allLines.isEmpty() && effectiveSubtitleCues.isNotEmpty()) {
                onProgress("Translating episode subtitles to English voice script...")
                allLines.addAll(buildDubLinesFromSubtitleCues(effectiveSubtitleCues))
            }

            val normalizedLines = normalizeDubLines(allLines)
            if (normalizedLines.isEmpty()) {
                return@withContext Result.failure(
                    IllegalStateException(
                        if (!AuraGeminiKeyManager.hasActiveOrUsableKey() && !AuraGeminiKeyManager.isFirebaseAiAvailable(context)) {
                            "Add your free Google AI Studio API key in Settings to translate spoken dialogue."
                        } else {
                            "No spoken dialogue detected in this episode."
                        }
                    )
                )
            }

            val totalDurationMs = extracted?.totalDurationMs
                ?: (normalizedLines.maxOfOrNull { it.endMs } ?: 30_000L) + 1_500L

            // Stage 3: Synthesize multi-voice English speech clips (Multi-Key Pool TTS / Firebase TTS + Android TTS fallback)
            val totalLines = normalizedLines.size
            val completedCount = AtomicInteger(0)
            val geminiSuccessCount = AtomicInteger(0)
            val androidFallbackCount = AtomicInteger(0)
            val geminiTtsDisabledForRun = AtomicBoolean(false)
            val semaphore = Semaphore(MAX_TTS_CONCURRENCY)

            onProgress("Generating English voices (0/$totalLines)...")
            val clips: List<ShortArray> = coroutineScope {
                normalizedLines.map { line ->
                    async(Dispatchers.IO) {
                        semaphore.withPermit {
                            currentCoroutineContext().ensureActive()
                            val voiceName = voiceNameForSpeaker(line.speaker)
                            val synthOverride = testVoiceSynthesizerOverride
                            val pcm = if (synthOverride != null) {
                                geminiSuccessCount.incrementAndGet()
                                synthOverride(line, voiceName)
                            } else {
                                val geminiPcm = if (!geminiTtsDisabledForRun.get()) {
                                    synthesizeLineWithGeminiTts(line, voiceName, tempDir, geminiTtsDisabledForRun)
                                } else {
                                    null
                                }
                                if (geminiPcm != null && geminiPcm.isNotEmpty()) {
                                    geminiSuccessCount.incrementAndGet()
                                    geminiPcm
                                } else {
                                    val fallbackPcm = androidTtsSession.synthesize(line, tempDir)
                                    if (fallbackPcm.isNotEmpty()) {
                                        androidFallbackCount.incrementAndGet()
                                    }
                                    fallbackPcm
                                }
                            }
                            val done = completedCount.incrementAndGet()
                            onProgress("Generating English voices ($done/$totalLines)...")
                            pcm
                        }
                    }
                }.awaitAll()
            }

            if (clips.all { it.isEmpty() }) {
                return@withContext Result.failure(
                    IllegalStateException("Voice synthesis failed. Check your API key or connection and try again.")
                )
            }

            // Abort cleanly if the user deleted this downloaded episode while TTS was generating
            if (!downloadedLiveStreamToTemp && sourceFile != null && !sourceFile.exists()) {
                return@withContext Result.failure(
                    IllegalStateException("Downloaded episode was removed before dubbing finished.")
                )
            }

            // Stage 4: Sample-accurate timeline alignment & WAV assembly
            epDir.mkdirs()
            onProgress("Syncing English voice track...")
            val assembledFile = DubAudioTimelineProcessor.assembleSyncedDubWav(
                lines = normalizedLines,
                synthesizedClips = clips,
                totalDurationMs = totalDurationMs,
                outputWavFile = outWav
            )
            val speakerCount = normalizedLines.map { it.speaker }.distinct().size.coerceAtLeast(1)
            val engineLabel = when {
                geminiSuccessCount.get() > 0 && androidFallbackCount.get() == 0 -> "Gemini AI Multi-Voice"
                geminiSuccessCount.get() > 0 -> "Gemini AI + Device Voice"
                else -> "Device English Voice"
            }
            val meta = DubMeta(
                videoId = videoId,
                epNum = epNum,
                durationMs = totalDurationMs,
                lineCount = normalizedLines.size,
                speakerCount = speakerCount,
                voiceEngine = engineLabel,
                createdAtMs = System.currentTimeMillis()
            )
            runCatching {
                dubMetaFile(mediaDir, videoId, epNum).writeText(metaJson.encodeToString(meta))
            }

            Result.success(
                DubResult(
                    wavFile = assembledFile,
                    lineCount = normalizedLines.size,
                    speakerCount = speakerCount,
                    durationMs = totalDurationMs,
                    voiceEngine = engineLabel
                )
            )
        } catch (e: CancellationException) {
            throw e
        } catch (t: Throwable) {
            Log.e(TAG, "Voice dubbing failed for v${videoId}_ep${epNum}: ${t.message}", t)
            Result.failure(Exception(formatFriendlyDubError(t), t))
        } finally {
            androidTtsSession.close()
            runCatching { tempDir.deleteRecursively() }
        }
    }

    private fun isAppCheckOrAuthFailure(t: Throwable): Boolean {
        val msg = t.message.orEmpty().lowercase(Locale.US)
        return "app check" in msg ||
            "appcheck" in msg ||
            "attestation" in msg ||
            "permission denied" in msg ||
            Regex("\\b(?:401|403)\\b").containsMatchIn(msg)
    }

    private suspend fun ensureAppCheckReadyForAi(forceRefresh: Boolean = false) {
        try {
            withTimeout(5_000L) {
                FirebaseAppCheck.getInstance().getAppCheckToken(forceRefresh).await()
            }
        } catch (ce: CancellationException) {
            throw ce
        } catch (t: Throwable) {
            Log.w(TAG, "App Check token prefetch (forceRefresh=$forceRefresh) note: ${t.message}")
        }
    }

    private suspend fun transcribeAudioChunkWithPoolOrFirebase(
        audioBytes: ByteArray,
        mimeType: String,
        promptText: String
    ): List<DubLine> {
        val hasUserKeyPool = AuraGeminiKeyManager.hasActiveOrUsableKey()
        val canUseFirebaseAi = AuraGeminiKeyManager.isFirebaseAiAvailable()

        if (hasUserKeyPool) {
            try {
                val rawJson = AuraGeminiKeyManager.generateTextOrJsonWithPool(
                    prompt = promptText,
                    systemInstruction = SCRIPT_SYSTEM_INSTRUCTION_TEXT,
                    responseMimeType = "application/json",
                    inlineAudioBytes = audioBytes,
                    inlineAudioMimeType = mimeType,
                    maxOutputTokens = 8192,
                    timeoutSec = 45L
                )
                val parsed = parseDubLinesJson(rawJson)
                if (parsed.isNotEmpty()) return parsed
            } catch (ce: CancellationException) {
                throw ce
            } catch (e: Exception) {
                Log.w(TAG, "Key pool audio transcription failed: ${e.message}")
                if (!canUseFirebaseAi) throw e
            }
        }

        if (!canUseFirebaseAi) return emptyList()

        ensureAppCheckReadyForAi(forceRefresh = false)
        val req = content {
            inlineData(audioBytes, mimeType)
            text(promptText)
        }
        suspend fun runFirebaseScript(): String {
            return runScriptWithFallback { model ->
                val sb = StringBuilder()
                model.generateContentStream(req).collect { part ->
                    val delta = part.text
                    if (!delta.isNullOrEmpty()) sb.append(delta)
                }
                sb.toString()
            }
        }
        val rawJson = try {
            runFirebaseScript()
        } catch (ce: CancellationException) {
            throw ce
        } catch (t: Throwable) {
            if (isAppCheckOrAuthFailure(t)) {
                Log.w(TAG, "Firebase AI transcription hit App Check/auth rejection; forcing App Check refresh and retrying once")
                ensureAppCheckReadyForAi(forceRefresh = true)
                runFirebaseScript()
            } else {
                throw t
            }
        }
        var parsed = parseDubLinesJson(rawJson)
        if (parsed.isEmpty() && rawJson.isBlank()) {
            val retryJson = try {
                withTimeout(SCRIPT_FALLBACK_TIMEOUT_MS) {
                    val sb = StringBuilder()
                    fallbackScriptModel.generateContentStream(req).collect { part ->
                        val delta = part.text
                        if (!delta.isNullOrEmpty()) sb.append(delta)
                    }
                    sb.toString()
                }
            } catch (ce: CancellationException) {
                throw ce
            } catch (_: Throwable) {
                ""
            }
            parsed = parseDubLinesJson(retryJson)
        }
        return parsed
    }

    private suspend fun buildDubLinesFromSubtitleCues(cues: List<SubtitleCue>): List<DubLine> {
        if (cues.isEmpty()) return emptyList()
        val speakers = listOf("F1", "M1", "F2", "M2")
        val rawCues = cues.take(120)
        // Batch-translate CJK cues in chunks of 30 via User Multi-Key Pool or Personal Edition Firebase AI Logic
        val translatedByIndex = mutableMapOf<Int, String>()
        val hasUserKeyPool = AuraGeminiKeyManager.hasActiveOrUsableKey()
        val canUseFirebaseAi = AuraGeminiKeyManager.isFirebaseAiAvailable()
        val cjkIndices = rawCues.indices.filter { DramaTranslator.containsCjk(rawCues[it].text) }
        if (cjkIndices.isNotEmpty() && (hasUserKeyPool || canUseFirebaseAi)) {
            if (!hasUserKeyPool && canUseFirebaseAi) {
                ensureAppCheckReadyForAi(forceRefresh = false)
            }
            for (batch in cjkIndices.chunked(30)) {
                currentCoroutineContext().ensureActive()
                val prompt = buildString {
                    appendLine("Translate these drama subtitle lines into concise spoken English dubbing lines.")
                    appendLine("Return JSON: {\"items\":[{\"id\":\"0\",\"en\":\"...\"}]}")
                    for (idx in batch) {
                        val safe = rawCues[idx].text.replace("\"", "'").replace("\n", " ").take(160)
                        appendLine("{\"id\":\"$idx\",\"text\":\"$safe\"}")
                    }
                }
                val rawBatchJson = try {
                    if (hasUserKeyPool) {
                        try {
                            AuraGeminiKeyManager.generateTextOrJsonWithPool(
                                prompt = prompt,
                                responseMimeType = "application/json",
                                maxOutputTokens = 4096,
                                timeoutSec = 25L
                            )
                        } catch (ce: CancellationException) {
                            throw ce
                        } catch (poolErr: Throwable) {
                            if (!canUseFirebaseAi) throw poolErr
                            ensureAppCheckReadyForAi(forceRefresh = false)
                            val sb = StringBuilder()
                            runScriptWithFallback { model ->
                                model.generateContentStream(prompt).collect { part ->
                                    part.text?.let { sb.append(it) }
                                }
                                sb.toString()
                            }
                        }
                    } else {
                        suspend fun callFbSub(): String {
                            val sb = StringBuilder()
                            return runScriptWithFallback { model ->
                                model.generateContentStream(prompt).collect { part ->
                                    part.text?.let { sb.append(it) }
                                }
                                sb.toString()
                            }
                        }
                        try {
                            callFbSub()
                        } catch (ce: CancellationException) {
                            throw ce
                        } catch (fbErr: Throwable) {
                            if (isAppCheckOrAuthFailure(fbErr)) {
                                ensureAppCheckReadyForAi(forceRefresh = true)
                                callFbSub()
                            } else {
                                throw fbErr
                            }
                        }
                    }
                } catch (ce: CancellationException) {
                    throw ce
                } catch (_: Throwable) {
                    ""
                }
                if (rawBatchJson.isNotBlank()) {
                    val parsed = HybridDramaTranslator.parseGeminiBatchJson(rawBatchJson)
                    for ((k, v) in parsed) {
                        k.toIntOrNull()?.let { translatedByIndex[it] = v }
                    }
                }
            }
        }

        return rawCues.mapIndexedNotNull { idx, cue ->
            val translated = translatedByIndex[idx]
                ?: if (DramaTranslator.containsCjk(cue.text)) DramaTranslator.formatCommentText(cue.text) else cue.text
            val clean = sanitizeEnglishLine(translated)
            if (clean.isBlank()) return@mapIndexedNotNull null
            DubLine(
                startMs = cue.startMs.coerceAtLeast(0L),
                endMs = maxOf(cue.endMs, cue.startMs + 1_200L),
                text = clean,
                speaker = speakers[idx % speakers.size],
                emotion = "neutral"
            )
        }
    }

    private suspend fun synthesizeLineWithGeminiTts(
        line: DubLine,
        voiceName: String,
        tempDir: File,
        geminiTtsDisabledForRun: AtomicBoolean
    ): ShortArray? {
        val toneHint = when (line.emotion.lowercase(Locale.US)) {
            "angry" -> "in an intense, firm tone"
            "sad" -> "in an emotional, soft sad tone"
            "excited" -> "in an energetic, expressive tone"
            "whisper" -> "in a quiet, hushed tone"
            "gentle" -> "in a warm, gentle tone"
            else -> "naturally"
        }
        val prompt = "Read this drama dialogue line aloud in natural American English $toneHint. Speak ONLY the dialogue words with no commentary: ${line.text}"

        // 1. Try User's Rotated Google AI Studio Multi-Key Pool first (gemini-3.1-flash-tts-preview)
        if (AuraGeminiKeyManager.hasActiveOrUsableKey()) {
            try {
                val poolAudio = AuraGeminiKeyManager.synthesizeTtsAudioWithPoolOrThrow(
                    promptText = prompt,
                    voiceName = voiceName,
                    timeoutSec = 25L
                )
                if (poolAudio != null && poolAudio.first.isNotEmpty()) {
                    val pcm = DubAudioTimelineProcessor.decodeAudioBytesToPcm24k(
                        bytes = poolAudio.first,
                        mimeType = poolAudio.second,
                        tempDir = tempDir
                    )
                    if (pcm.isNotEmpty()) return pcm
                }
            } catch (ce: CancellationException) {
                throw ce
            } catch (e: GeminiKeyHttpException) {
                // Short-circuit to fast multi-voice Android TTS when key pool TTS is unsupported/rejected and Firebase AI is unavailable
                val permanentPoolTtsFailure = e.httpCode == 404 ||
                    AuraGeminiKeyManager.isApiKeyRejectionError(e.httpCode, e.message) ||
                    e.httpCode == 400
                if (permanentPoolTtsFailure && !AuraGeminiKeyManager.isFirebaseAiAvailable()) {
                    geminiTtsDisabledForRun.set(true)
                }
                Log.w(TAG, "Key pool TTS failed (HTTP ${e.httpCode}): ${AuraGeminiKeyManager.sanitizeSensitiveKeyInfo(e.message)}")
            } catch (e: Exception) {
                if (!AuraGeminiKeyManager.isFirebaseAiAvailable() &&
                    !AuraGeminiKeyManager.hasActiveOrUsableKey()
                ) {
                    geminiTtsDisabledForRun.set(true)
                }
                Log.w(TAG, "Key pool TTS failed: ${AuraGeminiKeyManager.sanitizeSensitiveKeyInfo(e.message)}")
            }
        }

        // 2. When Firebase AI Logic is unavailable (Public Edition or no google-services.json), fall back cleanly to on-device Android TTS
        if (!AuraGeminiKeyManager.isFirebaseAiAvailable()) {
            return null
        }

        // 3. On Personal Edition, use Firebase AI Logic TTS (gemini-3.1-flash-tts-preview)
        ensureAppCheckReadyForAi(forceRefresh = false)
        val model = getOrCreateTtsModel(voiceName)
        for (attempt in 0..1) {
            try {
                val response = withTimeout(TTS_CALL_TIMEOUT_MS) {
                    model.generateContent(prompt)
                }
                val parts = response.candidates.firstOrNull()?.content?.parts.orEmpty()
                val audioPart = parts.filterIsInstance<InlineDataPart>().firstOrNull { part ->
                    part.inlineData.isNotEmpty() &&
                        (part.mimeType.startsWith("audio/", ignoreCase = true) || part.mimeType.isBlank())
                }
                if (audioPart != null) {
                    val pcm = DubAudioTimelineProcessor.decodeAudioBytesToPcm24k(
                        bytes = audioPart.inlineData,
                        mimeType = audioPart.mimeType.ifBlank { "audio/L16;codec=pcm;rate=24000" },
                        tempDir = tempDir
                    )
                    if (pcm.isNotEmpty()) return pcm
                }
                return null
            } catch (e: TimeoutCancellationException) {
                currentCoroutineContext().ensureActive()
                Log.w(TAG, "Gemini TTS attempt ${attempt + 1} timed out for voice=$voiceName")
                if (attempt == 0) delay(900L)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (attempt == 0 && isAppCheckOrAuthFailure(e)) {
                    Log.w(TAG, "Gemini TTS hit App Check/auth error; refreshing App Check token and retrying once")
                    ensureAppCheckReadyForAi(forceRefresh = true)
                } else if (attempt == 0 && isTransientAiFailure(e)) {
                    Log.w(TAG, "Gemini TTS transient error on voice=$voiceName, retrying: ${e.message}")
                    delay(1_200L)
                } else {
                    val msgLower = e.message.orEmpty().lowercase(Locale.US)
                    if ("404" in msgLower ||
                        "not found" in msgLower ||
                        "400" in msgLower ||
                        "401" in msgLower ||
                        "403" in msgLower ||
                        "app check" in msgLower ||
                        "permission" in msgLower
                    ) {
                        geminiTtsDisabledForRun.set(true)
                    }
                    Log.w(TAG, "Gemini TTS failed for voice=$voiceName: ${e.message}")
                    return null
                }
            }
        }
        return null
    }

    /**
     * Reusable lazy Android TextToSpeech session for seamless per-line fallback when Gemini TTS
     * is rate-limited or unreachable, avoiding repeated Binder setup/teardown overhead.
     */
    private class AndroidTtsFallbackSession(private val context: Context?) {
        private val lock = Mutex()
        private val stateLock = Any()
        private val isClosed = AtomicBoolean(false)
        private var engine: TextToSpeech? = null
        private var initAttempted = false

        private fun configureEnglishLocale(instance: TextToSpeech) {
            for (loc in listOf(Locale.US, Locale.UK, Locale.ENGLISH)) {
                val res = runCatching { instance.setLanguage(loc) }.getOrDefault(TextToSpeech.LANG_NOT_SUPPORTED)
                if (res >= TextToSpeech.LANG_AVAILABLE) {
                    return
                }
            }
        }

        private suspend fun getReadyEngine(): TextToSpeech? {
            val appCtx = context?.applicationContext ?: return null
            synchronized(stateLock) {
                if (isClosed.get()) return null
                if (initAttempted) return engine
                initAttempted = true
            }
            val created = runCatching {
                withTimeout(8_000L) {
                    suspendCancellableCoroutine<TextToSpeech?> { cont ->
                        val callbackLock = Any()
                        var ttsRef: TextToSpeech? = null
                        var syncCallbackFired = false
                        var syncStatus = TextToSpeech.ERROR
                        val tts = TextToSpeech(appCtx) { status ->
                            val instance = synchronized(callbackLock) {
                                if (ttsRef == null) {
                                    syncCallbackFired = true
                                    syncStatus = status
                                    null
                                } else {
                                    ttsRef
                                }
                            }
                            if (instance != null) {
                                if (status == TextToSpeech.SUCCESS && !isClosed.get()) {
                                    configureEnglishLocale(instance)
                                    if (cont.isActive) cont.resume(instance)
                                } else {
                                    runCatching { instance.shutdown() }
                                    if (cont.isActive) cont.resume(null)
                                }
                            }
                        }
                        val asyncHandled = synchronized(callbackLock) {
                            ttsRef = tts
                            !syncCallbackFired
                        }
                        if (!asyncHandled) {
                            if (syncStatus == TextToSpeech.SUCCESS && !isClosed.get()) {
                                configureEnglishLocale(tts)
                                if (cont.isActive) cont.resume(tts)
                            } else {
                                runCatching { tts.shutdown() }
                                if (cont.isActive) cont.resume(null)
                            }
                        }
                        cont.invokeOnCancellation { runCatching { tts.shutdown() } }
                    }
                }
            }.getOrNull()
            val shouldShutdown = synchronized(stateLock) {
                if (isClosed.get()) {
                    true
                } else {
                    engine = created
                    false
                }
            }
            if (shouldShutdown) {
                runCatching { created?.stop() }
                runCatching { created?.shutdown() }
                return null
            }
            return created
        }

        suspend fun synthesize(line: DubLine, tempDir: File): ShortArray = lock.withLock {
            if (isClosed.get()) return@withLock ShortArray(0)
            val tts = getReadyEngine() ?: return@withLock ShortArray(0)
            if (isClosed.get()) return@withLock ShortArray(0)
            val outWav = File(tempDir, "android_tts_${System.nanoTime()}.wav")
            val ok = runCatching {
                withTimeout(12_000L) {
                    suspendCancellableCoroutine<Boolean> { cont ->
                        val uttId = "aura_dub_${System.nanoTime()}"
                        cont.invokeOnCancellation { runCatching { tts.stop() } }
                        runCatching {
                            val pitch = when (line.speaker.uppercase(Locale.US)) {
                                "F1" -> 1.12f
                                "F2" -> 1.22f
                                "M1" -> 0.84f
                                "M2" -> 0.94f
                                "M3" -> 0.76f
                                else -> 1.0f
                            }
                            tts.setPitch(pitch)
                            tts.setSpeechRate(computeTtsSpeechRate(line.text, line.endMs - line.startMs))
                            tts.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                                override fun onStart(utteranceId: String?) {}
                                override fun onDone(utteranceId: String?) {
                                    if (utteranceId == uttId && cont.isActive) {
                                        cont.resume(outWav.exists() && outWav.length() > 44L)
                                    }
                                }
                                @Suppress("OVERRIDE_DEPRECATION")
                                override fun onError(utteranceId: String?) {
                                    if (utteranceId == uttId && cont.isActive) {
                                        cont.resume(false)
                                    }
                                }
                                override fun onError(utteranceId: String?, errorCode: Int) {
                                    if (utteranceId == uttId && cont.isActive) {
                                        cont.resume(false)
                                    }
                                }
                            })
                            val res = tts.synthesizeToFile(line.text, Bundle(), outWav, uttId)
                            if (res != TextToSpeech.SUCCESS && cont.isActive) {
                                cont.resume(false)
                            }
                        }.onFailure {
                            if (cont.isActive) cont.resume(false)
                        }
                    }
                }
            }.getOrDefault(false)

            try {
                if (ok && outWav.exists() && outWav.length() > 44L) {
                    DubAudioTimelineProcessor.parseWavToPcm24k(outWav.readBytes())
                } else ShortArray(0)
            } finally {
                runCatching { outWav.delete() }
            }
        }

        fun close() {
            isClosed.set(true)
            val instance = synchronized(stateLock) {
                engine.also { engine = null }
            }
            runCatching { instance?.stop() }
            runCatching { instance?.shutdown() }
        }
    }

    private fun buildScriptPrompt(
        chunkIndex: Int,
        totalChunks: Int,
        chunkDurationMs: Long,
        previousLine: String
    ): String = buildString {
        append("This is audio clip ${chunkIndex + 1} of $totalChunks (duration ~${chunkDurationMs}ms). ")
        append("Timestamps startMs and endMs MUST be relative to the START of THIS audio clip (0 to $chunkDurationMs). ")
        append("Translate all spoken Chinese, Japanese, Korean, or other foreign dialogue into natural, concise spoken English dubbing lines with speaker IDs (F1/F2/M1/M2/M3) and emotion.")
        if (previousLine.isNotBlank()) {
            append(" Previous scene line for story continuity (do not repeat): \"$previousLine\"")
        }
    }

    internal fun anchorChunkLines(
        rawLines: List<DubLine>,
        chunkStartMs: Long,
        chunkDurationMs: Long
    ): List<DubLine> {
        if (rawLines.isEmpty()) return emptyList()
        val safeChunkDurMs = chunkDurationMs.coerceAtLeast(5_000L)
        // Only treat timestamps as already global when they start near/after chunkStartMs AND extend beyond local clip duration
        val alreadyGlobal = chunkStartMs >= 10_000L &&
            rawLines.first().startMs >= (chunkStartMs - 2_000L) &&
            rawLines.maxOf { it.endMs } > maxOf(safeChunkDurMs + 2_500L, chunkStartMs + 1_000L)
        val upperBoundMs = chunkStartMs + safeChunkDurMs + 4_000L
        return rawLines.mapNotNull { line ->
            val clean = sanitizeEnglishLine(line.text)
            if (clean.isBlank()) return@mapNotNull null
            val gStart = if (alreadyGlobal) line.startMs else chunkStartMs + line.startMs.coerceAtLeast(0L)
            val rawEnd = if (alreadyGlobal) line.endMs else chunkStartMs + line.endMs.coerceAtLeast(0L)
            val clampedStart = gStart.coerceIn(chunkStartMs, upperBoundMs)
            val clampedEnd = maxOf(rawEnd, clampedStart + 500L).coerceAtMost(upperBoundMs + 1_000L)
            DubLine(
                startMs = clampedStart,
                endMs = clampedEnd,
                text = clean,
                speaker = normalizeSpeakerId(line.speaker),
                emotion = line.emotion.lowercase(Locale.US).ifBlank { "neutral" }
            )
        }
    }

    internal fun parseDubLinesJson(jsonText: String): List<DubLine> {
        val result = mutableListOf<DubLine>()
        runCatching {
            val cleaned = stripMarkdownJsonFence(jsonText)
            if (cleaned.isBlank()) return emptyList()
            val element = metaJson.parseToJsonElement(cleaned)
            val array = when (element) {
                is JsonArray -> element
                is JsonObject ->
                    (element["lines"] as? JsonArray)
                        ?: (element["cues"] as? JsonArray)
                        ?: return emptyList()
                else -> return emptyList()
            }
            for (elem in array) {
                val item = elem as? JsonObject ?: continue
                val startPrim = (item["startMs"] ?: item["start_ms"]) as? JsonPrimitive
                val endPrim = (item["endMs"] ?: item["end_ms"]) as? JsonPrimitive
                val startMs = startPrim?.longOrNull
                    ?: startPrim?.doubleOrNull?.toLong()
                    ?: startPrim?.content?.toLongOrNull()
                    ?: -1L
                val endMs = endPrim?.longOrNull
                    ?: endPrim?.doubleOrNull?.toLong()
                    ?: endPrim?.content?.toLongOrNull()
                    ?: -1L
                val rawText = (item["text"] as? JsonPrimitive)?.content.orEmpty()
                val text = sanitizeEnglishLine(rawText)
                if (startMs >= 0L && text.isNotBlank()) {
                    val safeEnd = if (endMs > startMs) endMs else startMs + 1_800L
                    val speaker = (item["speaker"] as? JsonPrimitive)?.content ?: "F1"
                    val emotion = (item["emotion"] as? JsonPrimitive)?.content ?: "neutral"
                    result.add(
                        DubLine(
                            startMs = startMs,
                            endMs = safeEnd,
                            text = text,
                            speaker = normalizeSpeakerId(speaker),
                            emotion = emotion
                        )
                    )
                }
            }
        }.onFailure {
            Log.w(TAG, "Failed to parse dub script JSON: ${it.message}")
        }
        return result
    }

    internal fun normalizeDubLines(lines: List<DubLine>): List<DubLine> {
        val sorted = lines
            .mapNotNull { line ->
                val clean = sanitizeEnglishLine(line.text)
                if (clean.isBlank()) return@mapNotNull null
                val start = line.startMs.coerceAtLeast(0L)
                val end = maxOf(line.endMs, start + 450L)
                line.copy(startMs = start, endMs = end, text = clean, speaker = normalizeSpeakerId(line.speaker))
            }
            .sortedBy { it.startMs }

        val out = mutableListOf<DubLine>()
        for (line in sorted) {
            val prev = out.lastOrNull()
            if (prev != null && prev.text.equals(line.text, ignoreCase = true) && line.startMs <= prev.endMs + 800L) {
                out[out.lastIndex] = prev.copy(endMs = maxOf(prev.endMs, line.endMs))
            } else {
                if (prev != null && prev.endMs > line.startMs) {
                    val trimmedEnd = (line.startMs - 40L).coerceAtLeast(prev.startMs + 300L)
                    out[out.lastIndex] = prev.copy(endMs = trimmedEnd)
                }
                out.add(line)
            }
        }
        return out
    }

    private fun normalizeSpeakerId(raw: String): String = when (raw.trim().uppercase(Locale.US)) {
        "F1", "FEMALE1", "FEMALE" -> "F1"
        "F2", "FEMALE2" -> "F2"
        "M1", "MALE1", "MALE" -> "M1"
        "M2", "MALE2" -> "M2"
        "M3", "MALE3" -> "M3"
        else -> "F1"
    }

    private fun stripMarkdownJsonFence(raw: String): String {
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

    internal fun computeTtsSpeechRate(text: String, windowMs: Long): Float {
        val charCount = text.trim().length.coerceAtLeast(1)
        val safeWindowSec = windowMs.coerceAtLeast(500L) / 1000f
        val charsPerSecNeeded = charCount / safeWindowSec
        val scaled = 1.04f * (charsPerSecNeeded / 13.5f)
        return scaled.coerceIn(0.96f, 1.45f)
    }

    internal fun sanitizeEnglishLine(raw: String): String {
        val noBrackets = raw.replace(Regex("\\[[^\\]]*]"), " ")
        val noForeign = noBrackets.replace(
            Regex("[\\u0E00-\\u0E7F\\u3000-\\u30FF\\u3400-\\u9FFF\\uAC00-\\uD7AF\\uF900-\\uFAFF\\uFF00-\\uFFEF]+"),
            " "
        )
        val noEmoji = buildString(noForeign.length) {
            for (ch in noForeign) {
                val code = ch.code
                if (!ch.isSurrogate() &&
                    code !in 0x2300..0x23FF &&
                    code !in 0x2600..0x27BF &&
                    code !in 0x2B00..0x2BFF &&
                    code != 0xFE0F &&
                    code != 0x200D
                ) {
                    append(ch)
                }
            }
        }
        return noEmoji.replace(Regex("\\s+"), " ").trim()
    }

    internal fun wasCancelledFailure(t: Throwable?): Boolean {
        var cur = t
        while (cur != null) {
            if (cur is CancellationException) return true
            cur = cur.cause
        }
        return false
    }

    private fun isTransientAiFailure(e: Exception): Boolean {
        if (e is RequestTimeoutException || e is QuotaExceededException || e is java.io.IOException) return true
        val msg = e.message.orEmpty().lowercase(Locale.US)
        if ("app check" in msg || NON_TRANSIENT_HTTP_STATUS_REGEX.containsMatchIn(msg)) return false
        if (e is ServerException || TRANSIENT_HTTP_STATUS_REGEX.containsMatchIn(msg) || "timeout" in msg) {
            return TRANSIENT_HTTP_STATUS_REGEX.containsMatchIn(msg) ||
                "timeout" in msg ||
                TRANSIENT_SERVER_PHRASES.any { it in msg }
        }
        return false
    }

    private suspend fun <T> runScriptWithFallback(block: suspend (GenerativeModel) -> T): T {
        try {
            return withTimeout(SCRIPT_PRIMARY_TIMEOUT_MS) { block(primaryScriptModel) }
        } catch (e: TimeoutCancellationException) {
            currentCoroutineContext().ensureActive()
            Log.w(TAG, "Primary dub script model timed out; falling back to flash-lite", e)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            if (!isTransientAiFailure(e)) throw e
            Log.w(TAG, "Primary dub script model hit transient failure; falling back to flash-lite", e)
        }
        return withTimeout(SCRIPT_FALLBACK_TIMEOUT_MS) { block(fallbackScriptModel) }
    }

    internal fun formatFriendlyDubError(t: Throwable): String {
        val raw = AuraGeminiKeyManager.sanitizeSensitiveKeyInfo(t.message.orEmpty())
        val lower = raw.lowercase(Locale.US)
        val isPublic = AuraGeminiKeyManager.isPublicAdsEdition()
        return when {
            t is TimeoutCancellationException || lower.contains("timeout") ->
                "Voice dubbing timed out. Please try again on a steady connection."
            isPublic && (lower.contains("401") || lower.contains("403") || lower.contains("api_key_invalid") || lower.contains("api key not valid")) ->
                "Your Google AI Studio API key was rejected or disabled. Check your keys in Settings."
            isPublic && (lower.contains("429") || lower.contains("quota") || lower.contains("resource_exhausted")) ->
                "Your Google AI Studio API keys hit their rate limit. Add another free key in Settings for rotation."
            lower.contains("app check") || lower.contains("appcheck") || lower.contains("attestation") || lower.contains("403") ->
                "App Check verification failed on this device. Relaunch with Google Play Services active, or add a free Google AI Studio key in Settings to use AI Voice Dubbing immediately."
            lower.contains("429") || lower.contains("quota") || lower.contains("resource_exhausted") ->
                "AI Voice service is busy right now. Please retry in a moment."
            raw.isNotBlank() ->
                sanitizeEnglishLine(raw).ifBlank { "Voice dubbing failed. Please try again." }
            else -> "Voice dubbing failed. Please try again."
        }
    }
}
