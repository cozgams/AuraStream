package com.aurastream.app.data

import android.content.Context
import android.os.Bundle
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import android.speech.tts.Voice as AndroidTtsVoice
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
    private val fallbackTtsModelsByVoice = ConcurrentHashMap<String, GenerativeModel>()
    private val preferFallbackFirebaseTts = AtomicBoolean(false)

    internal fun voiceNameForSpeaker(speaker: String): String = when (speaker.uppercase(Locale.US)) {
        "F1" -> "Kore"
        "F2" -> "Aoede"
        "F3" -> "Leda"
        "M1" -> "Charon"
        "M2" -> "Puck"
        "M3" -> "Fenrir"
        else -> "Kore"
    }

    internal const val MAX_SUBTITLE_DUB_CUES = 450

    @OptIn(PublicPreviewAPI::class)
    private fun getOrCreateTtsModel(voiceName: String, useFallbackModel: Boolean = false): GenerativeModel {
        val map = if (useFallbackModel) fallbackTtsModelsByVoice else ttsModelsByVoice
        val modelName = if (useFallbackModel) AuraGeminiKeyManager.MODEL_FALLBACK_TTS else AuraGeminiKeyManager.MODEL_TTS
        return map.computeIfAbsent(voiceName) {
            Firebase.ai.generativeModel(
                modelName = modelName,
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
        val epDir = resolveEpisodeDir(mediaDir, videoId, epNum)
        var sourceFile = AuraRepository.resolveLocalFile(localPath)
            ?: File(localPath.removePrefix("file://")).takeIf { it.exists() && it.isFile }
            ?: listOf(File(epDir, "index.m3u8"), File(epDir, "episode.mp4"), File(epDir, "video.mp4"))
                .firstOrNull { it.exists() && it.length() > 0L }

        val effectiveSubtitleCues = if (subtitleCues.isNotEmpty()) {
            if (epDir.exists()) saveSubtitleCues(mediaDir, videoId, epNum, subtitleCues)
            subtitleCues
        } else {
            val saved = loadSavedSubtitleCues(mediaDir, videoId, epNum)
            if (saved.isNotEmpty()) {
                saved
            } else {
                val localExtracted = DubAudioTimelineProcessor.extractLocalSubtitleCues(sourceFile, epDir)
                if (localExtracted.isNotEmpty() && epDir.exists()) {
                    saveSubtitleCues(mediaDir, videoId, epNum, localExtracted)
                }
                localExtracted
            }
        }

        val hasUserKeyPool = AuraGeminiKeyManager.hasActiveOrUsableKey()
        val canUseFirebaseAi = AuraGeminiKeyManager.canCallFirebaseAiNow(context)
        val hasOfflineVoicePack = OfflineVoicePackManager.isOfflinePackReady(context)

        if (!hasTestOverrides && !hasUserKeyPool && !canUseFirebaseAi && effectiveSubtitleCues.isEmpty() && !hasOfflineVoicePack) {
            val blockedByAppCheck = AuraGeminiKeyManager.isFirebaseAiAvailable(context) &&
                AuraGeminiKeyManager.isFirebaseAppCheckBlocked()
            return@withContext Result.failure(
                IllegalStateException(
                    if (blockedByAppCheck) {
                        "App Check verification failed on this device. Relaunch with Google Play Services active, or add a free Google AI Studio key in Settings to use AI Voice Dubbing immediately."
                    } else {
                        "Add your free Google AI Studio API key in Settings to enable AI Voice Dubbing."
                    }
                )
            )
        }

        val tempDir = File(mediaDir, "dub_tmp_${videoId}_${epNum}_${System.currentTimeMillis()}").apply { mkdirs() }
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

            var resolvedSubtitles = effectiveSubtitleCues
            if (resolvedSubtitles.isEmpty() && sourceFile != null && sourceFile.exists()) {
                val postDownloadCues = DubAudioTimelineProcessor.extractLocalSubtitleCues(sourceFile, epDir)
                if (postDownloadCues.isNotEmpty()) {
                    resolvedSubtitles = postDownloadCues
                    if (epDir.exists()) saveSubtitleCues(mediaDir, videoId, epNum, postDownloadCues)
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

            if (extracted == null && resolvedSubtitles.isEmpty()) {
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
            DubAudioTimelineProcessor.loadSeriesVoiceProfileFromDisk(mediaDir, videoId)
            val allLines = mutableListOf<DubLine>()
            var lastContextLine = ""
            var lastTranscriptionError: Throwable? = null
            val isOnline = isDeviceOnline(context)
            val hasCloudTranscription = testScriptTranscriberOverride != null ||
                (isOnline && (AuraGeminiKeyManager.hasActiveOrUsableKey() || AuraGeminiKeyManager.canCallFirebaseAiNow(context)))

            if (extracted != null && (hasCloudTranscription || (resolvedSubtitles.isEmpty() && !hasOfflineVoicePack))) {
                val totalChunks = extracted.chunks.size
                val unfilledChunks = mutableListOf<DubAudioTimelineProcessor.TimelineAudioChunk>()
                for ((idx, chunk) in extracted.chunks.withIndex()) {
                    currentCoroutineContext().ensureActive()
                    onProgress(
                        if (totalChunks > 1) "Translating speech (${idx + 1}/$totalChunks)..."
                        else "Translating speech to English..."
                    )
                    val scriptOverride = testScriptTranscriberOverride
                    var abortCloudLoop = false
                    val localLines = if (scriptOverride != null) {
                        scriptOverride(chunk.file, chunk.mimeType, chunk.startMs)
                    } else {
                        if (chunk.mimeType == "video/mp2t") {
                            lastTranscriptionError = IllegalStateException("Could not decode MPEG-TS audio stream for voice dubbing.")
                            emptyList()
                        } else {
                            // Prefer transcoding raw ADTS AAC chunks to continuous 16kHz WAV first so multi-segment HLS boundaries never truncate early
                            val preTranscodedWav = if (chunk.mimeType.equals("audio/aac", ignoreCase = true)) {
                                DubAudioTimelineProcessor.transcodeAudioFileToWav16k(
                                    inputFile = chunk.file,
                                    tempDir = tempDir
                                )?.takeIf { it.exists() && it.length() > 1024L }
                            } else {
                                null
                            }
                            val primaryFile = preTranscodedWav ?: chunk.file
                            val primaryMime = if (preTranscodedWav != null) "audio/wav" else chunk.mimeType
                            val audioBytes = runCatching { primaryFile.readBytes() }.getOrDefault(ByteArray(0))
                            if (audioBytes.isEmpty()) {
                                emptyList()
                            } else {
                                val promptText = buildScriptPrompt(
                                    chunkIndex = idx,
                                    totalChunks = totalChunks,
                                    chunkDurationMs = chunk.durationMs,
                                    previousLine = lastContextLine,
                                    episodeTitle = episodeTitle
                                )
                                var chunkResult: List<DubLine> = emptyList()
                                var primaryFailed = false
                                var skipWavFormatRetry = false
                                try {
                                    chunkResult = transcribeAudioChunkWithPoolOrFirebase(
                                        audioBytes = audioBytes,
                                        mimeType = primaryMime,
                                        promptText = promptText
                                    )
                                } catch (ce: CancellationException) {
                                    throw ce
                                } catch (t: Throwable) {
                                    primaryFailed = true
                                    lastTranscriptionError = t
                                    val netOrQuotaErr = isNetworkOrQuotaExhaustionError(t)
                                    if (netOrQuotaErr || isAppCheckOrAuthFailure(t)) {
                                        skipWavFormatRetry = true
                                    }
                                    if ((netOrQuotaErr || isAppCheckOrAuthFailure(t)) &&
                                        !AuraGeminiKeyManager.hasActiveOrUsableKey() &&
                                        (resolvedSubtitles.isNotEmpty() || hasOfflineVoicePack)
                                    ) {
                                        abortCloudLoop = true
                                    } else if (!AuraGeminiKeyManager.hasActiveOrUsableKey() && isAppCheckOrAuthFailure(t)) {
                                        abortCloudLoop = true
                                    }
                                    Log.w(TAG, "Chunk $idx audio transcription failed ($primaryMime): ${t.message}")
                                }
                                // If compressed audio (raw ADTS AAC / M4A / MP3) was rejected due to codec/format or produced 0 lines,
                                // transcode locally to universal 16kHz mono RIFF/WAV and retry once.
                                if (chunkResult.isEmpty() &&
                                    !abortCloudLoop &&
                                    !skipWavFormatRetry &&
                                    !primaryMime.equals("audio/wav", ignoreCase = true)
                                ) {
                                    val wavRetryFile = DubAudioTimelineProcessor.transcodeAudioFileToWav16k(
                                        inputFile = chunk.file,
                                        tempDir = tempDir
                                    )
                                    val wavBytes = wavRetryFile?.takeIf { it.exists() && it.length() > 44L }
                                        ?.let { runCatching { it.readBytes() }.getOrNull() }
                                    if (wavBytes != null && wavBytes.isNotEmpty()) {
                                        try {
                                            val retried = transcribeAudioChunkWithPoolOrFirebase(
                                                audioBytes = wavBytes,
                                                mimeType = "audio/wav",
                                                promptText = promptText
                                            )
                                            if (retried.isNotEmpty()) {
                                                chunkResult = retried
                                                if (primaryFailed) lastTranscriptionError = null
                                            }
                                        } catch (ce2: CancellationException) {
                                            throw ce2
                                        } catch (t2: Throwable) {
                                            lastTranscriptionError = t2
                                            if (!AuraGeminiKeyManager.hasActiveOrUsableKey() && isAppCheckOrAuthFailure(t2)) {
                                                abortCloudLoop = true
                                            }
                                            Log.w(TAG, "Chunk $idx universal WAV retry failed: ${t2.message}")
                                        }
                                    }
                                }
                                chunkResult
                            }
                        }
                    }
                    val anchored = anchorChunkLines(localLines, chunk.startMs, chunk.durationMs)
                    if (anchored.isNotEmpty()) {
                        allLines.addAll(anchored)
                        lastContextLine = anchored.last().text
                    } else {
                        unfilledChunks.add(chunk)
                    }
                    if (abortCloudLoop) {
                        if (idx + 1 < extracted.chunks.size) {
                            unfilledChunks.addAll(extracted.chunks.subList(idx + 1, extracted.chunks.size))
                        }
                        break
                    }
                }
                // Fill any failed or skipped chunks so multi-chunk episodes never go silent after the first chunk
                if (allLines.isNotEmpty() && unfilledChunks.isNotEmpty()) {
                    val remainingAfterSubs = mutableListOf<DubAudioTimelineProcessor.TimelineAudioChunk>()
                    for (missingChunk in unfilledChunks) {
                        val winStart = missingChunk.startMs
                        val winEnd = missingChunk.startMs + missingChunk.durationMs.coerceAtLeast(5_000L)
                        val chunkSubCues = resolvedSubtitles.filter { cue ->
                            cue.endMs > winStart + 200L && cue.startMs < winEnd - 200L
                        }
                        if (chunkSubCues.isNotEmpty()) {
                            val chunkExtract = DubAudioTimelineProcessor.ExtractedAudioChunks(
                                chunks = listOf(missingChunk),
                                totalDurationMs = extracted.totalDurationMs
                            )
                            val hints = DubAudioTimelineProcessor.estimateCueAcoustics(chunkExtract, chunkSubCues, tempDir)
                            val subLines = buildDubLinesFromSubtitleCues(
                                cues = chunkSubCues,
                                acousticHints = hints,
                                videoId = videoId,
                                mediaDir = mediaDir
                            )
                            if (subLines.isNotEmpty()) {
                                allLines.addAll(subLines)
                            } else {
                                remainingAfterSubs.add(missingChunk)
                            }
                        } else {
                            remainingAfterSubs.add(missingChunk)
                        }
                    }
                    if (remainingAfterSubs.isNotEmpty() && hasOfflineVoicePack) {
                        val partialExtract = DubAudioTimelineProcessor.ExtractedAudioChunks(
                            chunks = remainingAfterSubs,
                            totalDurationMs = extracted.totalDurationMs
                        )
                        val offlineGapLines = OfflineVoicePackManager.synthesizeSmartOfflineScriptFromAudio(
                            extracted = partialExtract,
                            episodeTitle = episodeTitle,
                            tempDir = tempDir,
                            context = context,
                            videoId = videoId,
                            mediaDir = mediaDir
                        )
                        if (offlineGapLines.isNotEmpty()) {
                            allLines.addAll(offlineGapLines)
                        }
                    }
                }
                if (allLines.isNotEmpty() && videoId > 0) {
                    val aligned = DubAudioTimelineProcessor.alignLinesWithSeriesVoiceProfile(
                        lines = allLines.toList(),
                        extracted = extracted,
                        tempDir = tempDir,
                        videoId = videoId,
                        mediaDir = mediaDir.takeIf { it.exists() }
                    )
                    if (aligned !== allLines) {
                        allLines.clear()
                        allLines.addAll(aligned)
                    }
                }
            }

            // Fallback / Local-First Path: Build timed, acoustically differentiated English lines from subtitle cues
            if (allLines.isEmpty() && resolvedSubtitles.isNotEmpty()) {
                onProgress("Building English voice script from subtitles...")
                val acousticHints = DubAudioTimelineProcessor.estimateCueAcoustics(extracted, resolvedSubtitles, tempDir)
                allLines.addAll(
                    buildDubLinesFromSubtitleCues(
                        cues = resolvedSubtitles,
                        acousticHints = acousticHints,
                        videoId = videoId,
                        mediaDir = mediaDir
                    )
                )
            }

            // 100% Offline AI Voice Pack Path: On-device ASR + ML Kit NMT + Acoustic VAD + F0 Pitch Diarization
            var usedOfflineAcousticPack = false
            if (allLines.isEmpty() && extracted != null && hasOfflineVoicePack) {
                onProgress("Translating speech with Offline AI Neural Engine...")
                val offlineLines = OfflineVoicePackManager.synthesizeSmartOfflineScriptFromAudio(
                    extracted = extracted,
                    episodeTitle = episodeTitle,
                    tempDir = tempDir,
                    context = context,
                    videoId = videoId,
                    mediaDir = mediaDir
                )
                if (offlineLines.isNotEmpty()) {
                    allLines.addAll(offlineLines)
                    usedOfflineAcousticPack = true
                }
            }

            if (allLines.isEmpty() && resolvedSubtitles.isEmpty() && !hasOfflineVoicePack && lastTranscriptionError != null) {
                throw lastTranscriptionError
            }

            val rawNormalizedLines = normalizeDubLines(allLines)
            val normalizedLines = if (usedOfflineAcousticPack) {
                // Offline AI Pack VAD already locked line startMs/endMs directly to the 10ms speech envelope
                rawNormalizedLines
            } else {
                DubAudioTimelineProcessor.snapLinesToAcousticSpeechEnvelope(
                    lines = rawNormalizedLines,
                    extracted = extracted,
                    tempDir = tempDir
                )
            }
            if (normalizedLines.isEmpty()) {
                return@withContext Result.failure(
                    IllegalStateException(
                        if (!hasOfflineVoicePack &&
                            !AuraGeminiKeyManager.hasActiveOrUsableKey() &&
                            !AuraGeminiKeyManager.canCallFirebaseAiNow(context)
                        ) {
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
            val geminiTtsDisabledForRun = AtomicBoolean(!isOnline || (!hasUserKeyPool && !canUseFirebaseAi))
            val dynamicConcurrency = EpisodePrebufferManager.recommendedTtsConcurrency(context).coerceIn(1, 3)
            val semaphore = Semaphore(dynamicConcurrency)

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
                                    val resolvedOfflinePcm = if (fallbackPcm.isNotEmpty()) {
                                        fallbackPcm
                                    } else {
                                        OfflineVoicePackManager.synthesizeFormantSpeechPcm24k(line)
                                    }
                                    if (resolvedOfflinePcm.isNotEmpty()) {
                                        androidFallbackCount.incrementAndGet()
                                    }
                                    resolvedOfflinePcm
                                }
                            }
                            val guaranteedPcm = if (pcm.isNotEmpty()) {
                                pcm
                            } else {
                                OfflineVoicePackManager.synthesizeFormantSpeechPcm24k(line)
                            }
                            val done = completedCount.incrementAndGet()
                            onProgress("Generating English voices ($done/$totalLines)...")
                            guaranteedPcm
                        }
                    }
                }.awaitAll()
            }

            if (clips.all { it.isEmpty() }) {
                return@withContext Result.failure(
                    IllegalStateException("Could not synthesize audio clips for this episode. Please try again.")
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
            val hasMlKitNmt = HybridDramaTranslator.isMlKitModelReady()
            val engineLabel = when {
                geminiSuccessCount.get() > 0 && androidFallbackCount.get() == 0 -> "Gemini AI Multi-Voice"
                geminiSuccessCount.get() > 0 -> "Gemini AI + Device Multi-Voice"
                usedOfflineAcousticPack && hasMlKitNmt -> "Offline Neural NMT + Multi-Voice"
                usedOfflineAcousticPack -> "Offline AI Pack Multi-Voice"
                hasMlKitNmt -> "ML Kit NMT + Device Multi-Voice"
                androidTtsSession.hasDistinctVoices() || speakerCount > 1 -> "Device Multi-Voice"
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
            Result.failure(Exception(formatFriendlyDubError(t, hasOfflinePack = hasOfflineVoicePack), t))
        } finally {
            androidTtsSession.close()
            runCatching { tempDir.deleteRecursively() }
        }
    }

    internal fun isDeviceOnline(context: Context?): Boolean {
        if (context == null) return true
        return runCatching {
            val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? android.net.ConnectivityManager
                ?: return@runCatching true
            val network = cm.activeNetwork ?: return@runCatching false
            val caps = cm.getNetworkCapabilities(network) ?: return@runCatching false
            caps.hasCapability(android.net.NetworkCapabilities.NET_CAPABILITY_INTERNET) ||
                caps.hasTransport(android.net.NetworkCapabilities.TRANSPORT_WIFI) ||
                caps.hasTransport(android.net.NetworkCapabilities.TRANSPORT_CELLULAR) ||
                caps.hasTransport(android.net.NetworkCapabilities.TRANSPORT_ETHERNET) ||
                caps.hasTransport(android.net.NetworkCapabilities.TRANSPORT_VPN)
        }.getOrDefault(true)
    }

    internal fun isNetworkOrQuotaExhaustionError(t: Throwable): Boolean {
        if (t is java.net.UnknownHostException ||
            t is java.net.ConnectException ||
            t is java.net.SocketTimeoutException ||
            t is java.net.NoRouteToHostException
        ) {
            return true
        }
        val msg = t.message.orEmpty().lowercase(Locale.US)
        return "unable to resolve host" in msg ||
            "no address associated" in msg ||
            "network is unreachable" in msg ||
            "failed to connect" in msg ||
            "connection refused" in msg ||
            "all api keys in rotation pool are currently rate-limited" in msg ||
            "resource_exhausted" in msg ||
            Regex("\\b(?:429|503)\\b").containsMatchIn(msg)
    }

    private fun isFatalApiKeyFailure(t: Throwable): Boolean {
        val msg = t.message.orEmpty().lowercase(Locale.US)
        return "api key not valid" in msg ||
            "api_key_invalid" in msg ||
            "invalid api key" in msg ||
            "bad api key" in msg ||
            "please pass a valid api key" in msg ||
            "api key expired" in msg ||
            "an internal error has occurred" in msg ||
            "configuration_not_found" in msg
    }

    private fun isAppCheckOrAuthFailure(t: Throwable): Boolean {
        val msg = t.message.orEmpty().lowercase(Locale.US)
        return isFatalApiKeyFailure(t) ||
            "app check" in msg ||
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
        val canUseFirebaseAi = AuraGeminiKeyManager.canCallFirebaseAiNow()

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
            if (isFatalApiKeyFailure(t)) {
                AuraGeminiKeyManager.markFirebaseAppCheckFailed()
                throw t
            }
            if (isAppCheckOrAuthFailure(t)) {
                Log.w(TAG, "Firebase AI transcription hit App Check/auth rejection; forcing App Check refresh and retrying once")
                ensureAppCheckReadyForAi(forceRefresh = true)
                try {
                    runFirebaseScript()
                } catch (ce2: CancellationException) {
                    throw ce2
                } catch (t2: Throwable) {
                    if (isAppCheckOrAuthFailure(t2)) {
                        AuraGeminiKeyManager.markFirebaseAppCheckFailed()
                    }
                    throw t2
                }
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

    internal suspend fun buildDubLinesFromSubtitleCues(
        cues: List<SubtitleCue>,
        acousticHints: Map<Int, DubAudioTimelineProcessor.CueAcousticHint> = emptyMap(),
        videoId: Int = 0,
        mediaDir: File? = null
    ): List<DubLine> {
        if (cues.isEmpty()) return emptyList()
        val rawCues = cues.take(MAX_SUBTITLE_DUB_CUES)
        // Batch-translate CJK cues in chunks of 30 via User Multi-Key Pool or Personal Edition Firebase AI Logic
        val translatedByIndex = mutableMapOf<Int, String>()
        val hasUserKeyPool = AuraGeminiKeyManager.hasActiveOrUsableKey()
        val canUseFirebaseAi = AuraGeminiKeyManager.canCallFirebaseAiNow()
        val cjkIndices = rawCues.indices.filter { DramaTranslator.containsCjk(rawCues[it].text) }
        if (cjkIndices.isNotEmpty() && (hasUserKeyPool || canUseFirebaseAi)) {
            if (!hasUserKeyPool && canUseFirebaseAi) {
                ensureAppCheckReadyForAi(forceRefresh = false)
            }
            for (batch in cjkIndices.chunked(30)) {
                currentCoroutineContext().ensureActive()
                if (!hasUserKeyPool && !AuraGeminiKeyManager.canCallFirebaseAiNow()) break
                val prompt = buildString {
                    appendLine("Translate these Chinese, Japanese, or Korean drama and anime subtitle lines into concise spoken English dubbing lines. Use ASCII English only with zero emojis or CJK characters.")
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
                            if (!AuraGeminiKeyManager.canCallFirebaseAiNow()) throw poolErr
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
                                try {
                                    callFbSub()
                                } catch (ce2: CancellationException) {
                                    throw ce2
                                } catch (fbErr2: Throwable) {
                                    if (isAppCheckOrAuthFailure(fbErr2)) {
                                        AuraGeminiKeyManager.markFirebaseAppCheckFailed()
                                    }
                                    throw fbErr2
                                }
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

        val femaleSpeakers = listOf("F1", "F2")
        val maleSpeakers = listOf("M1", "M2", "M3")
        var femaleIdx = 0
        var maleIdx = 0
        var lastGender = ""
        var lastEndMs = 0L
        val rolePitchSamples = LinkedHashMap<String, MutableList<Double>>()

        val builtLines = rawCues.mapIndexedNotNull { idx, cue ->
            val cloudLine = translatedByIndex[idx]
            val translated = if (!cloudLine.isNullOrBlank()) {
                cloudLine
            } else if (DramaTranslator.containsCjk(cue.text)) {
                val mlKitEn = HybridDramaTranslator.translateLineOfflineMlKit(
                    rawText = cue.text,
                    kind = TranslationFieldKind.COMMENT
                )
                if (!mlKitEn.isNullOrBlank()) {
                    mlKitEn
                } else {
                    val localEn = LocalDialogueTranslator.translateSpokenDialogueToEnglish(cue.text)
                    if (localEn.isNotBlank()) localEn else DramaTranslator.formatCommentText(cue.text)
                }
            } else {
                LocalDialogueTranslator.translateSpokenDialogueToEnglish(cue.text).ifBlank { cue.text }
            }
            val clean = sanitizeEnglishLine(translated)
            if (clean.isBlank()) return@mapIndexedNotNull null

            val hint = acousticHints[idx]
            val gapMs = (cue.startMs - lastEndMs).coerceAtLeast(0L)
            val gender = when (hint?.estimatedGender) {
                "F", "M" -> hint.estimatedGender
                else -> when {
                    lastGender.isEmpty() -> "F"
                    gapMs > 1_100L -> if (lastGender == "F") "M" else "F"
                    else -> lastGender
                }
            }
            val fallbackSpeaker = if (gender == "M") {
                if (lastGender == "M" && gapMs > 1_400L) {
                    maleIdx = (maleIdx + 1) % maleSpeakers.size
                }
                maleSpeakers[maleIdx]
            } else {
                if (lastGender == "F" && gapMs > 1_400L) {
                    femaleIdx = (femaleIdx + 1) % femaleSpeakers.size
                }
                femaleSpeakers[femaleIdx]
            }
            val speaker = DubAudioTimelineProcessor.resolveCharacterConsistentSpeaker(
                videoId = videoId,
                gender = gender,
                medianF0Hz = hint?.medianF0Hz ?: 0.0,
                energyRatio = hint?.energyRatio ?: 1.0f,
                fallbackSpeaker = fallbackSpeaker
            )
            if (hint != null && hint.medianF0Hz in 72.0..320.0) {
                rolePitchSamples.getOrPut(speaker) { mutableListOf() }.add(hint.medianF0Hz)
            }
            lastGender = gender
            lastEndMs = maxOf(cue.endMs, cue.startMs + 1_200L)

            val emotion = LocalDialogueTranslator.inferDialogueEmotion(
                rawText = cue.text,
                translatedEnglish = clean,
                acousticEnergyRatio = hint?.energyRatio ?: 1.0f
            )
            DubLine(
                startMs = cue.startMs.coerceAtLeast(0L),
                endMs = lastEndMs,
                text = clean,
                speaker = speaker,
                emotion = emotion
            )
        }
        if (videoId > 0 && rolePitchSamples.isNotEmpty()) {
            DubAudioTimelineProcessor.updateSeriesVoiceProfile(
                videoId = videoId,
                rolePitchSamplesHz = rolePitchSamples,
                mediaDir = mediaDir
            )
        }
        return builtLines
    }

    private suspend fun synthesizeLineWithGeminiTts(
        line: DubLine,
        voiceName: String,
        tempDir: File,
        geminiTtsDisabledForRun: AtomicBoolean
    ): ShortArray? {
        val toneHint = when (line.emotion.lowercase(Locale.US)) {
            "angry" -> "with intense, dramatic conviction and crisp articulation"
            "sad" -> "with warm, heartfelt emotion and a gentle breathy cadence"
            "excited" -> "with vibrant, expressive energy and natural inflection"
            "whisper" -> "in a close, intimate, hushed voice"
            "gentle", "calm" -> "in a warm, composed, natural conversational voice"
            else -> "with expressive, lifelike human acting and natural conversational pacing"
        }
        val spokenText = formatTextForNaturalVocalCadence(line.text)
        val geminiCacheKey = "gemini|${voiceName}|${line.emotion.lowercase(Locale.US)}|${spokenText.lowercase(Locale.US)}"
        getCachedPhrasePcm(geminiCacheKey)?.let { cached ->
            if (cached.isNotEmpty()) return cached
        }
        val prompt = "Perform this short-drama dialogue line aloud in natural American English $toneHint. Speak ONLY the dialogue words with no intro or commentary: $spokenText"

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
                    if (pcm.isNotEmpty()) {
                        putCachedPhrasePcm(geminiCacheKey, pcm)
                        return pcm
                    }
                }
            } catch (ce: CancellationException) {
                throw ce
            } catch (e: GeminiKeyHttpException) {
                // Short-circuit to fast multi-voice Android TTS only on permanent auth/model-not-found errors,
                // never on a single line's content-specific HTTP 400.
                val msgLower = e.message.lowercase(Locale.US)
                val permanentPoolTtsFailure = e.httpCode == 404 ||
                    AuraGeminiKeyManager.isApiKeyRejectionError(e.httpCode, e.message) ||
                    (e.httpCode == 400 && ("modality" in msgLower || "speechconfig" in msgLower || "not supported" in msgLower || "unknown model" in msgLower))
                if (permanentPoolTtsFailure && !AuraGeminiKeyManager.canCallFirebaseAiNow()) {
                    geminiTtsDisabledForRun.set(true)
                }
                Log.w(TAG, "Key pool TTS failed (HTTP ${e.httpCode}): ${AuraGeminiKeyManager.sanitizeSensitiveKeyInfo(e.message)}")
            } catch (e: Exception) {
                if (!AuraGeminiKeyManager.canCallFirebaseAiNow() &&
                    !AuraGeminiKeyManager.hasActiveOrUsableKey()
                ) {
                    geminiTtsDisabledForRun.set(true)
                }
                Log.w(TAG, "Key pool TTS failed: ${AuraGeminiKeyManager.sanitizeSensitiveKeyInfo(e.message)}")
            }
        }

        // 2. When Firebase AI Logic is unavailable or in App Check cooldown, fall back cleanly to on-device multi-voice Android TTS
        if (!AuraGeminiKeyManager.canCallFirebaseAiNow()) {
            return null
        }

        // 3. On Personal Edition, use Firebase AI Logic TTS (gemini-3.1-flash-tts-preview -> gemini-2.5-flash-preview-tts failover)
        ensureAppCheckReadyForAi(forceRefresh = false)
        val modelOrder = if (preferFallbackFirebaseTts.get()) {
            listOf(true, false)
        } else {
            listOf(false, true)
        }
        for (useFallbackModel in modelOrder) {
            val model = getOrCreateTtsModel(voiceName, useFallbackModel = useFallbackModel)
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
                        if (pcm.isNotEmpty()) {
                            putCachedPhrasePcm(geminiCacheKey, pcm)
                            return pcm
                        }
                    }
                    break
                } catch (e: TimeoutCancellationException) {
                    currentCoroutineContext().ensureActive()
                    Log.w(TAG, "Gemini TTS attempt ${attempt + 1} timed out for voice=$voiceName (fallback=$useFallbackModel)")
                    if (attempt == 0) delay(900L)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    if (isFatalApiKeyFailure(e)) {
                        AuraGeminiKeyManager.markFirebaseAppCheckFailed()
                        geminiTtsDisabledForRun.set(true)
                        return null
                    }
                    if (attempt == 0 && isAppCheckOrAuthFailure(e)) {
                        Log.w(TAG, "Gemini TTS hit App Check/auth error; refreshing App Check token and retrying once")
                        ensureAppCheckReadyForAi(forceRefresh = true)
                    } else if (attempt == 0 && isTransientAiFailure(e)) {
                        Log.w(TAG, "Gemini TTS transient error on voice=$voiceName, retrying: ${e.message}")
                        delay(1_200L)
                    } else {
                        if (isAppCheckOrAuthFailure(e)) {
                            AuraGeminiKeyManager.markFirebaseAppCheckFailed()
                            geminiTtsDisabledForRun.set(true)
                            return null
                        }
                        val msgLower = e.message.orEmpty().lowercase(Locale.US)
                        val isModelNotFound = "404" in msgLower || "not found" in msgLower || "not supported" in msgLower
                        if (!useFallbackModel && isModelNotFound) {
                            preferFallbackFirebaseTts.set(true)
                            Log.w(TAG, "Primary Firebase TTS model unavailable; switching to fallback TTS model")
                            break
                        }
                        if (useFallbackModel && (isModelNotFound || "401" in msgLower || "403" in msgLower || "permission" in msgLower)) {
                            geminiTtsDisabledForRun.set(true)
                        }
                        Log.w(TAG, "Gemini TTS failed for voice=$voiceName (fallback=$useFallbackModel): ${e.message}")
                        break
                    }
                }
            }
        }
        return null
    }

    private const val MAX_PHRASE_CACHE_ENTRIES = 96
    private val ttsPhrasePcmCacheLock = Any()
    private val ttsPhrasePcmCache = object : LinkedHashMap<String, ShortArray>(128, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, ShortArray>?): Boolean {
            return size > MAX_PHRASE_CACHE_ENTRIES
        }
    }

    private fun getCachedPhrasePcm(cacheKey: String): ShortArray? = synchronized(ttsPhrasePcmCacheLock) {
        ttsPhrasePcmCache[cacheKey]?.copyOf()
    }

    private fun putCachedPhrasePcm(cacheKey: String, pcm: ShortArray) {
        if (pcm.isEmpty() || pcm.size > DubAudioTimelineProcessor.OUTPUT_SAMPLE_RATE * 10) return
        synchronized(ttsPhrasePcmCacheLock) {
            ttsPhrasePcmCache[cacheKey] = pcm.copyOf()
        }
    }

    /**
     * Pre-warms the persistent on-device Android Neural TextToSpeech engine in the background
     * so offline voice synthesis starts with zero Binder connection latency.
     */
    suspend fun prewarmOfflineTtsEngine(context: Context?) {
        if (context == null) return
        runCatching {
            SharedAndroidTtsEngine.getOrBind(context.applicationContext)
        }
    }

    internal fun usableEnglishVoiceCount(): Int = SharedAndroidTtsEngine.usableEnglishVoiceCountValue

    /**
     * Persistent shared Android TextToSpeech binder pool that stays warm across episodes,
     * eliminating the ~1.2s Binder cold-start on repeated or consecutive offline dubs, with automatic
     * failover to Google's TTS package (`com.google.android.tts`) if the OEM default engine fails.
     */
    private object SharedAndroidTtsEngine {
        private val bindMutex = Mutex()
        val synthesisMutex = Mutex()
        val speakerVoiceMap = ConcurrentHashMap<String, AndroidTtsVoice>()
        val speakerHasNativeGenderVoice = ConcurrentHashMap<String, Boolean>()

        @Volatile
        var usableEnglishVoiceCountValue: Int = 0

        @Volatile
        private var engine: TextToSpeech? = null

        @Volatile
        private var boundContextHash: Int = 0

        fun hasDistinctVoices(): Boolean =
            speakerVoiceMap.values.map { it.name }.distinct().size > 1

        private fun isVoiceInstalledAndUsable(v: AndroidTtsVoice): Boolean {
            val feats = v.features ?: emptySet()
            return feats.none { feat ->
                feat.equals(TextToSpeech.Engine.KEY_FEATURE_NOT_INSTALLED, ignoreCase = true) ||
                    feat.contains("notInstalled", ignoreCase = true)
            }
        }

        private fun isEnglishVoice(v: AndroidTtsVoice): Boolean {
            val lang = v.locale?.language.orEmpty()
            val iso3 = runCatching { v.locale?.isO3Language.orEmpty() }.getOrDefault("")
            val name = v.name.orEmpty()
            return lang.startsWith("en", ignoreCase = true) ||
                iso3.equals("eng", ignoreCase = true) ||
                name.startsWith("en-", ignoreCase = true) ||
                name.startsWith("en_", ignoreCase = true) ||
                name.startsWith("eng-", ignoreCase = true) ||
                name.startsWith("eng_", ignoreCase = true)
        }

        private fun configureEnglishLocaleAndVoices(instance: TextToSpeech, allowNetworkFallback: Boolean): Int {
            var langSupported = false
            for (loc in listOf(Locale.US, Locale.UK, Locale.ENGLISH)) {
                val res = runCatching { instance.setLanguage(loc) }.getOrDefault(TextToSpeech.LANG_NOT_SUPPORTED)
                if (res >= TextToSpeech.LANG_AVAILABLE || res == TextToSpeech.SUCCESS) {
                    langSupported = true
                    break
                }
            }
            val voices = runCatching { instance.voices }.getOrNull().orEmpty()
                .filter(::isVoiceInstalledAndUsable)
            if (voices.isEmpty()) {
                usableEnglishVoiceCountValue = if (langSupported) 1 else 0
                return usableEnglishVoiceCountValue
            }

            fun neuralPreferenceScore(v: AndroidTtsVoice): Int {
                val nameLower = (v.name + " " + v.features.joinToString(" ")).lowercase(Locale.US)
                var score = v.quality * 10
                if (v.locale?.country.equals("US", ignoreCase = true)) score += 25
                if ("neural" in nameLower || "wavenet" in nameLower || "studio" in nameLower) score += 40
                if ("-x-" in nameLower || "local" in nameLower) score += 20
                if (!v.isNetworkConnectionRequired) score += 30
                return score
            }

            val englishOffline = voices.filter { v ->
                isEnglishVoice(v) && !v.isNetworkConnectionRequired
            }
            val englishAny = if (allowNetworkFallback) {
                voices.filter(::isEnglishVoice)
            } else {
                emptyList()
            }
            val pool = (if (englishOffline.isNotEmpty()) englishOffline else englishAny).sortedWith(
                compareByDescending<AndroidTtsVoice> { neuralPreferenceScore(it) }
                    .thenBy { it.latency }
                    .thenBy { it.name }
            )
            if (pool.isEmpty()) {
                usableEnglishVoiceCountValue = 1
                return usableEnglishVoiceCountValue
            }
            usableEnglishVoiceCountValue = pool.size

            fun looksFemale(v: AndroidTtsVoice): Boolean {
                val desc = (v.name + " " + v.features.joinToString(" ")).lowercase(Locale.US)
                return "female" in desc || "sfg" in desc || "tpd" in desc || "iol" in desc ||
                    "tpf" in desc || "en-us-x-sfg" in desc || "en-us-x-tpd" in desc || "woman" in desc
            }

            fun looksMale(v: AndroidTtsVoice): Boolean {
                val desc = (v.name + " " + v.features.joinToString(" ")).lowercase(Locale.US)
                return ("male" in desc && "female" !in desc) || "sfb" in desc || "iob" in desc ||
                    "iom" in desc || "rjs" in desc || "tpc" in desc || "man" in desc
            }

            val detectedFemales = pool.filter(::looksFemale)
            val detectedMales = pool.filter(::looksMale)
            val femaleCandidates = detectedFemales.ifEmpty { pool }
            val maleCandidates = detectedMales.ifEmpty {
                pool.filter { it !in femaleCandidates }.ifEmpty { pool.reversed() }
            }

            speakerVoiceMap["F1"] = femaleCandidates[0]
            speakerVoiceMap["F2"] = femaleCandidates[1 % femaleCandidates.size]
            speakerVoiceMap["F3"] = femaleCandidates[2 % femaleCandidates.size]
            speakerVoiceMap["M1"] = maleCandidates[0]
            speakerVoiceMap["M2"] = maleCandidates[1 % maleCandidates.size]
            speakerVoiceMap["M3"] = maleCandidates[2 % maleCandidates.size]

            speakerHasNativeGenderVoice["F1"] = detectedFemales.isNotEmpty()
            speakerHasNativeGenderVoice["F2"] = detectedFemales.size > 1
            speakerHasNativeGenderVoice["F3"] = detectedFemales.size > 2
            speakerHasNativeGenderVoice["M1"] = detectedMales.isNotEmpty()
            speakerHasNativeGenderVoice["M2"] = detectedMales.size > 1
            speakerHasNativeGenderVoice["M3"] = detectedMales.size > 2
            return pool.size
        }

        private suspend fun bindSpecificEngine(appCtx: Context, enginePkg: String?): TextToSpeech? {
            val allowNetFallback = isDeviceOnline(appCtx)
            return runCatching {
                withTimeout(7_500L) {
                    withContext(Dispatchers.Main) {
                        suspendCancellableCoroutine<TextToSpeech?> { cont ->
                            val callbackLock = Any()
                            var ttsRef: TextToSpeech? = null
                            var syncCallbackFired = false
                            var syncStatus = TextToSpeech.ERROR
                            val listener = TextToSpeech.OnInitListener { status ->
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
                                    if (status == TextToSpeech.SUCCESS) {
                                        val count = configureEnglishLocaleAndVoices(instance, allowNetFallback)
                                        if (count > 0) {
                                            if (cont.isActive) cont.resume(instance)
                                        } else {
                                            runCatching { instance.shutdown() }
                                            if (cont.isActive) cont.resume(null)
                                        }
                                    } else {
                                        runCatching { instance.shutdown() }
                                        if (cont.isActive) cont.resume(null)
                                    }
                                }
                            }
                            val tts = if (enginePkg.isNullOrBlank()) {
                                TextToSpeech(appCtx, listener)
                            } else {
                                TextToSpeech(appCtx, listener, enginePkg)
                            }
                            val asyncHandled = synchronized(callbackLock) {
                                ttsRef = tts
                                !syncCallbackFired
                            }
                            if (!asyncHandled) {
                                if (syncStatus == TextToSpeech.SUCCESS) {
                                    val count = configureEnglishLocaleAndVoices(tts, allowNetFallback)
                                    if (count > 0) {
                                        if (cont.isActive) cont.resume(tts)
                                    } else {
                                        runCatching { tts.shutdown() }
                                        if (cont.isActive) cont.resume(null)
                                    }
                                } else {
                                    runCatching { tts.shutdown() }
                                    if (cont.isActive) cont.resume(null)
                                }
                            }
                            cont.invokeOnCancellation { runCatching { tts.shutdown() } }
                        }
                    }
                }
            }.getOrNull()
        }

        suspend fun invalidateAndRebind(appCtx: Context): TextToSpeech? = bindMutex.withLock {
            if ("robolectric" in android.os.Build.FINGERPRINT.lowercase()) {
                return@withLock null
            }
            val current = engine
            if (current != null) {
                runCatching { current.stop() }
                runCatching { current.shutdown() }
            }
            engine = null
            boundContextHash = 0
            speakerVoiceMap.clear()
            speakerHasNativeGenderVoice.clear()
            val recreated = bindSpecificEngine(appCtx, null)
                ?: bindSpecificEngine(appCtx, "com.google.android.tts")
            if (recreated != null) {
                engine = recreated
                boundContextHash = System.identityHashCode(appCtx)
            }
            recreated
        }

        suspend fun getOrBind(appCtx: Context): TextToSpeech? = bindMutex.withLock {
            if ("robolectric" in android.os.Build.FINGERPRINT.lowercase()) {
                return@withLock null
            }
            val current = engine
            val ctxHash = System.identityHashCode(appCtx)
            if (current != null && boundContextHash == ctxHash) {
                return@withLock current
            }
            if (current != null) {
                runCatching { current.stop() }
                runCatching { current.shutdown() }
                engine = null
            }
            val created = bindSpecificEngine(appCtx, null)
                ?: bindSpecificEngine(appCtx, "com.google.android.tts")
            if (created != null) {
                engine = created
                boundContextHash = ctxHash
            }
            created
        }
    }

    internal fun shouldCacheOfflineSynthesizedPcm(fromRealTtsEngine: Boolean, pcm: ShortArray): Boolean {
        return fromRealTtsEngine && pcm.isNotEmpty()
    }

    /**
     * Fast Android TextToSpeech session backed by `SharedAndroidTtsEngine` and the 96-entry
     * in-memory LRU phrase PCM cache for rapid, zero-cold-start local dubbing.
     */
    private class AndroidTtsFallbackSession(private val context: Context?) {
        private val isClosed = AtomicBoolean(false)

        fun hasDistinctVoices(): Boolean = SharedAndroidTtsEngine.hasDistinctVoices()

        suspend fun synthesize(line: DubLine, tempDir: File): ShortArray {
            if (isClosed.get()) return ShortArray(0)
            val appCtx = context?.applicationContext ?: return ShortArray(0)
            val speakerKey = line.speaker.uppercase(Locale.US)
            val emotionKey = line.emotion.lowercase(Locale.US)
            val spokenText = formatTextForNaturalVocalCadence(line.text)
            val targetRate = computeTtsSpeechRate(line.text, line.endMs - line.startMs)
            val rateBucket = (targetRate * 16f).toInt()
            val cacheKey = "$speakerKey|$emotionKey|$rateBucket|$spokenText"

            getCachedPhrasePcm(cacheKey)?.let { cachedPcm ->
                if (cachedPcm.isNotEmpty()) return cachedPcm
            }

            return SharedAndroidTtsEngine.synthesisMutex.withLock {
                if (isClosed.get()) return@withLock ShortArray(0)
                getCachedPhrasePcm(cacheKey)?.let { cachedPcm ->
                    if (cachedPcm.isNotEmpty()) return@withLock cachedPcm
                }
                var activeTts = SharedAndroidTtsEngine.getOrBind(appCtx)
                if (activeTts == null || isClosed.get()) {
                    // Never cache robotic formant fallback output so real Android TTS can replace it once bound
                    return@withLock OfflineVoicePackManager.synthesizeFormantSpeechPcm24k(line)
                }
                val outWav = File(tempDir, "android_tts_${System.nanoTime()}.wav")
                suspend fun attemptSynthesize(targetTts: TextToSpeech, useSpeakerVoice: Boolean): Boolean {
                    runCatching { if (outWav.exists()) outWav.delete() }
                    return runCatching {
                        withTimeout(8_000L) {
                            suspendCancellableCoroutine<Boolean> { cont ->
                                val uttId = "aura_dub_${System.nanoTime()}"
                                cont.invokeOnCancellation { runCatching { targetTts.stop() } }
                                runCatching {
                                    if (useSpeakerVoice) {
                                        SharedAndroidTtsEngine.speakerVoiceMap[speakerKey]?.let { chosenVoice ->
                                            runCatching { targetTts.voice = chosenVoice }
                                        }
                                    } else {
                                        runCatching { targetTts.setLanguage(Locale.US) }
                                    }
                                    val hasNativeVoice = useSpeakerVoice &&
                                        SharedAndroidTtsEngine.speakerHasNativeGenderVoice[speakerKey] == true
                                    val basePitch = if (hasNativeVoice) {
                                        when (speakerKey) {
                                            "F1" -> 1.01f
                                            "F2" -> 1.06f
                                            "F3" -> 0.96f
                                            "M1" -> 0.98f
                                            "M2" -> 1.03f
                                            "M3" -> 0.93f
                                            else -> 1.0f
                                        }
                                    } else {
                                        when (speakerKey) {
                                            "F1" -> 1.09f
                                            "F2" -> 1.16f
                                            "F3" -> 1.04f
                                            "M1" -> 0.87f
                                            "M2" -> 0.94f
                                            "M3" -> 0.81f
                                            else -> 1.0f
                                        }
                                    }
                                    val (emotionPitchMul, emotionRateMul) = when (emotionKey) {
                                        "angry" -> 1.04f to 1.06f
                                        "excited" -> 1.06f to 1.05f
                                        "sad" -> 0.95f to 0.92f
                                        "whisper" -> 0.96f to 0.90f
                                        "gentle", "calm" -> 0.98f to 0.95f
                                        else -> 1.0f to 1.0f
                                    }
                                    targetTts.setPitch((basePitch * emotionPitchMul).coerceIn(0.74f, 1.32f))
                                    targetTts.setSpeechRate((targetRate * emotionRateMul).coerceIn(0.88f, 1.38f))
                                    targetTts.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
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
                                    val res = targetTts.synthesizeToFile(spokenText, Bundle(), outWav, uttId)
                                    if (res != TextToSpeech.SUCCESS && cont.isActive) {
                                        cont.resume(false)
                                    }
                                }.onFailure {
                                    if (cont.isActive) cont.resume(false)
                                }
                            }
                        }
                    }.getOrDefault(false)
                }

                var ok = attemptSynthesize(activeTts, useSpeakerVoice = true)
                if (!ok || !outWav.exists() || outWav.length() <= 44L) {
                    SharedAndroidTtsEngine.speakerVoiceMap.remove(speakerKey)
                    SharedAndroidTtsEngine.speakerHasNativeGenderVoice[speakerKey] = false
                    ok = attemptSynthesize(activeTts, useSpeakerVoice = false)
                }
                if ((!ok || !outWav.exists() || outWav.length() <= 44L) && !isClosed.get()) {
                    // OEM TTS service binder can die after backgrounding; rebind once and retry cleanly
                    val rebound = SharedAndroidTtsEngine.invalidateAndRebind(appCtx)
                    if (rebound != null && !isClosed.get()) {
                        activeTts = rebound
                        ok = attemptSynthesize(activeTts, useSpeakerVoice = true)
                        if (!ok || !outWav.exists() || outWav.length() <= 44L) {
                            ok = attemptSynthesize(activeTts, useSpeakerVoice = false)
                        }
                    }
                }

                try {
                    val parsedPcm = if (ok && outWav.exists() && outWav.length() > 44L) {
                        val rawPcm = DubAudioTimelineProcessor.parseWavToPcm24k(outWav.readBytes())
                        if (emotionKey == "whisper" && rawPcm.isNotEmpty()) {
                            ShortArray(rawPcm.size) { i ->
                                (rawPcm[i] * 0.55f).toInt().coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt()).toShort()
                            }
                        } else {
                            rawPcm
                        }
                    } else {
                        ShortArray(0)
                    }
                    if (shouldCacheOfflineSynthesizedPcm(fromRealTtsEngine = true, pcm = parsedPcm)) {
                        putCachedPhrasePcm(cacheKey, parsedPcm)
                        parsedPcm
                    } else {
                        // Return formant fallback without caching so future lines never inherit synthetic buzzing
                        OfflineVoicePackManager.synthesizeFormantSpeechPcm24k(line)
                    }
                } finally {
                    runCatching { outWav.delete() }
                }
            }
        }

        fun close() {
            isClosed.set(true)
        }
    }

    private fun buildScriptPrompt(
        chunkIndex: Int,
        totalChunks: Int,
        chunkDurationMs: Long,
        previousLine: String,
        episodeTitle: String = ""
    ): String = buildString {
        append("This is audio clip ${chunkIndex + 1} of $totalChunks (duration ~${chunkDurationMs}ms). ")
        if (episodeTitle.isNotBlank()) {
            val cleanTitle = sanitizeEnglishLine(episodeTitle).take(80)
            if (cleanTitle.isNotBlank()) {
                append("Drama context: \"$cleanTitle\". ")
            }
        }
        append("Timestamps startMs and endMs MUST be integer milliseconds relative to the START of THIS audio clip (0 to $chunkDurationMs). ")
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
        // Auto-detect models returning seconds (e.g., 1..48 instead of 1000..48000) even for 1-line chunks
        val maxRawEnd = rawLines.maxOf { it.endMs }
        val avgRawSpan = rawLines.map { (it.endMs - it.startMs).coerceAtLeast(0L) }.average()
        val looksLikeSecondsScale = safeChunkDurMs >= 4_000L &&
            maxRawEnd in 1L..maxOf(360L, (safeChunkDurMs / 1000L) + 30L) &&
            avgRawSpan <= 45.0
        val scaledLines = if (looksLikeSecondsScale) {
            rawLines.map { it.copy(startMs = it.startMs * 1000L, endMs = it.endMs * 1000L) }
        } else {
            rawLines
        }
        // Only treat timestamps as already global when they start near/after chunkStartMs AND extend beyond local clip duration
        val alreadyGlobal = chunkStartMs >= 10_000L &&
            scaledLines.first().startMs >= (chunkStartMs - 2_000L) &&
            scaledLines.maxOf { it.endMs } > maxOf(safeChunkDurMs + 2_500L, chunkStartMs + 1_000L)
        val upperBoundMs = chunkStartMs + safeChunkDurMs + 4_000L
        return scaledLines.mapNotNull { line ->
            val clean = sanitizeEnglishLine(line.text)
            if (clean.isBlank() || clean.none { it.isLetterOrDigit() }) return@mapNotNull null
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

    private fun parseFlexibleTimestampMs(prim: JsonPrimitive?, isExplicitSecondsKey: Boolean = false): Long {
        if (prim == null) return -1L
        val raw = prim.content.trim()
        if (raw.isEmpty()) return -1L
        // Handle "MM:SS.mmm" or "HH:MM:SS.mmm"
        if (raw.contains(':')) {
            val parts = raw.split(':')
            if (parts.size == 2) {
                val mins = parts[0].trim().toLongOrNull() ?: return -1L
                val secs = parts[1].trim().replace(',', '.').toDoubleOrNull() ?: return -1L
                return ((mins * 60.0 + secs) * 1000.0).toLong()
            } else if (parts.size == 3) {
                val hrs = parts[0].trim().toLongOrNull() ?: return -1L
                val mins = parts[1].trim().toLongOrNull() ?: return -1L
                val secs = parts[2].trim().replace(',', '.').toDoubleOrNull() ?: return -1L
                return (((hrs * 3600.0) + (mins * 60.0) + secs) * 1000.0).toLong()
            }
        }
        // Handle "12.5s" or "1500ms"
        if (raw.endsWith("ms", ignoreCase = true)) {
            return raw.dropLast(2).trim().toDoubleOrNull()?.toLong() ?: -1L
        }
        if (raw.endsWith("s", ignoreCase = true)) {
            val sec = raw.dropLast(1).trim().toDoubleOrNull() ?: return -1L
            return (sec * 1000.0).toLong()
        }
        val numLong = prim.longOrNull
        if (numLong != null) {
            return if (isExplicitSecondsKey && numLong in 0L..600L) numLong * 1000L else numLong
        }
        val numDouble = prim.doubleOrNull ?: raw.toDoubleOrNull() ?: return -1L
        // Fractional double like 1.5 or 12.35 is always seconds
        return if (isExplicitSecondsKey || (numDouble in 0.0..600.0 && numDouble % 1.0 != 0.0)) {
            (numDouble * 1000.0).toLong()
        } else {
            numDouble.toLong()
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
                        ?: (element["dialogue"] as? JsonArray)
                        ?: return emptyList()
                else -> return emptyList()
            }
            for (elem in array) {
                val item = elem as? JsonObject ?: continue
                val startPrimMs = (item["startMs"] ?: item["start_ms"]) as? JsonPrimitive
                val startPrimSec = (item["start"] ?: item["startTime"] ?: item["start_time"]) as? JsonPrimitive
                val endPrimMs = (item["endMs"] ?: item["end_ms"]) as? JsonPrimitive
                val endPrimSec = (item["end"] ?: item["endTime"] ?: item["end_time"]) as? JsonPrimitive
                val startMs = if (startPrimMs != null) {
                    parseFlexibleTimestampMs(startPrimMs, isExplicitSecondsKey = false)
                } else {
                    parseFlexibleTimestampMs(startPrimSec, isExplicitSecondsKey = true)
                }
                val endMs = if (endPrimMs != null) {
                    parseFlexibleTimestampMs(endPrimMs, isExplicitSecondsKey = false)
                } else {
                    parseFlexibleTimestampMs(endPrimSec, isExplicitSecondsKey = true)
                }
                val rawText = ((item["text"] ?: item["en"] ?: item["line"]) as? JsonPrimitive)?.content.orEmpty()
                val text = sanitizeEnglishLine(rawText)
                if (startMs >= 0L && text.isNotBlank() && text.any { it.isLetterOrDigit() }) {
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
                if (clean.isBlank() || clean.none { it.isLetterOrDigit() }) return@mapNotNull null
                val start = line.startMs.coerceAtLeast(0L)
                val end = maxOf(line.endMs, start + 450L)
                val fitted = condenseEnglishLineForDubWindow(clean, end - start)
                line.copy(startMs = start, endMs = end, text = fitted, speaker = normalizeSpeakerId(line.speaker))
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
                    if (line.startMs < trimmedEnd + 20L) {
                        val shiftedStart = trimmedEnd + 20L
                        out.add(line.copy(startMs = shiftedStart, endMs = maxOf(line.endMs, shiftedStart + 450L)))
                        continue
                    }
                }
                out.add(line)
            }
        }
        return out
    }

    private val FILLER_DUB_REPLACEMENTS: List<Pair<Regex, String>> = listOf(
        Regex("\\bi am going to\\b", RegexOption.IGNORE_CASE) to "I'll",
        Regex("\\byou are going to\\b", RegexOption.IGNORE_CASE) to "you'll",
        Regex("\\bdo not\\b", RegexOption.IGNORE_CASE) to "don't",
        Regex("\\bcannot\\b", RegexOption.IGNORE_CASE) to "can't",
        Regex("\\bwill not\\b", RegexOption.IGNORE_CASE) to "won't",
        Regex("\\bi have\\b", RegexOption.IGNORE_CASE) to "I've",
        Regex("\\byou have\\b", RegexOption.IGNORE_CASE) to "you've",
        Regex("\\bit is\\b", RegexOption.IGNORE_CASE) to "it's",
        Regex("\\bthat is\\b", RegexOption.IGNORE_CASE) to "that's",
        Regex("\\bthere is\\b", RegexOption.IGNORE_CASE) to "there's",
        Regex("\\bwhat is\\b", RegexOption.IGNORE_CASE) to "what's",
        Regex("\\bwho is\\b", RegexOption.IGNORE_CASE) to "who's",
        Regex("\\blet us\\b", RegexOption.IGNORE_CASE) to "let's",
        Regex("\\bin order to\\b", RegexOption.IGNORE_CASE) to "to",
        Regex("\\bat this very moment\\b", RegexOption.IGNORE_CASE) to "right now",
        Regex("\\bfrom this moment on\\b", RegexOption.IGNORE_CASE) to "from now on"
    )

    /**
     * Condenses overly verbose translated English dub lines using natural spoken contractions
     * when the character-per-second density exceeds comfortable lip-sync pacing (~18.5 chars/sec),
     * preventing unnatural chipmunk speedups during WSOLA alignment.
     */
    internal fun condenseEnglishLineForDubWindow(text: String, windowMs: Long): String {
        val clean = text.trim()
        if (clean.isEmpty()) return clean
        val safeSec = (windowMs.coerceAtLeast(500L) / 1000.0)
        val maxComfortableChars = (safeSec * 18.5).toInt().coerceAtLeast(18)
        if (clean.length <= maxComfortableChars) return clean

        var condensed = clean
        for ((pattern, replacement) in FILLER_DUB_REPLACEMENTS) {
            condensed = condensed.replace(pattern, replacement)
        }
        condensed = condensed.replace(Regex("\\s+"), " ").trim()
        return condensed.ifBlank { clean }
    }

    private fun normalizeSpeakerId(raw: String): String = when (raw.trim().uppercase(Locale.US)) {
        "F1", "FEMALE1", "FEMALE" -> "F1"
        "F2", "FEMALE2" -> "F2"
        "F3", "FEMALE3" -> "F3"
        "M1", "MALE1", "MALE" -> "M1"
        "M2", "MALE2" -> "M2"
        "M3", "MALE3" -> "M3"
        else -> "F1"
    }

    internal fun formatTextForNaturalVocalCadence(raw: String): String {
        return raw
            .replace(Regex("\\.{2,}"), ", ")
            .replace(Regex("[-—–]{2,}"), ", ")
            .replace(Regex("\\s+([,.;!?])"), "$1")
            .replace(Regex("([,;:])(?=\\S)"), "$1 ")
            .replace(Regex("\\s+"), " ")
            .trim()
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

    internal fun formatFriendlyDubError(t: Throwable, hasOfflinePack: Boolean = false): String {
        val raw = AuraGeminiKeyManager.sanitizeSensitiveKeyInfo(t.message.orEmpty())
        val lower = raw.lowercase(Locale.US)
        val isPublic = AuraGeminiKeyManager.isPublicAdsEdition()
        return when {
            t is TimeoutCancellationException || lower.contains("timeout") ->
                "Voice dubbing timed out. Please try again on a steady connection."
            hasOfflinePack && (lower.contains("api key") || lower.contains("api_key_invalid") || lower.contains("app check") || lower.contains("appcheck")) ->
                "Could not prepare the episode audio stream for Offline AI dubbing. Let playback buffer for a moment and retry."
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
