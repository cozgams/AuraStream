package com.aurastream.app.data

import android.util.Log
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okio.ByteString
import java.io.ByteArrayOutputStream
import java.io.File
import java.security.MessageDigest
import java.util.Locale
import java.util.UUID
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume
import kotlin.math.roundToInt

/**
 * Free online multi-speaker neural English voice synthesizer powered by Microsoft Edge Read Aloud
 * Neural TTS (zero API key, zero billing, distinct expressive male & female voices).
 *
 * Supports 3 selectable voice cast styles ([DubVoiceStyle]), automatic transient-socket retry,
 * one-tap sample preview synthesis, and a fast WebSocket health check probe.
 *
 * This App Created by AAA. All rights reserved.
 */
object EdgeNeuralTtsClient {

    private const val TAG = "EdgeNeuralTtsClient"
    private const val TRUSTED_CLIENT_TOKEN = "6A5AA1D4EAFF4E9FB37E23D68491D6F4"
    private const val CHROMIUM_FULL_VERSION = "130.0.2849.68"
    private const val SEC_MS_GEC_VERSION = "1-$CHROMIUM_FULL_VERSION"
    private const val WSS_BASE =
        "wss://speech.platform.bing.com/consumer/speech/synthesize/readaloud/edge/v1"
    private const val ORIGIN_HEADER = "chrome-extension://jdiccldimpdaibmpdkjnbmckianbfold"
    private const val USER_AGENT =
        "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/$CHROMIUM_FULL_VERSION Safari/537.36 Edg/$CHROMIUM_FULL_VERSION"
    private const val SYNTHESIS_TIMEOUT_MS = 14_000L
    private const val MAX_RETRY_ATTEMPTS = 2
    private const val WINDOWS_EPOCH_OFFSET_SEC = 11_644_473_600L

    @Volatile
    var activeVoiceStyle: DubVoiceStyle = DubVoiceStyle.CINEMATIC_US

    private val wsClient: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .connectTimeout(10, TimeUnit.SECONDS)
            .readTimeout(15, TimeUnit.SECONDS)
            .writeTimeout(10, TimeUnit.SECONDS)
            .build()
    }

    /** Deterministic test hook for JVM / Robolectric unit tests (never set in production). */
    internal var testSynthesizerOverride: (suspend (DubLine) -> ShortArray)? = null

    internal fun voiceNameForSpeaker(
        speaker: String,
        style: DubVoiceStyle = activeVoiceStyle
    ): String {
        val sp = speaker.uppercase(Locale.US)
        return when (style) {
            DubVoiceStyle.CINEMATIC_US -> when (sp) {
                "F1" -> "en-US-JennyNeural"
                "F2" -> "en-US-AriaNeural"
                "F3" -> "en-US-AvaNeural"
                "M1" -> "en-US-GuyNeural"
                "M2" -> "en-US-ChristopherNeural"
                "M3" -> "en-US-AndrewNeural"
                else -> "en-US-JennyNeural"
            }
            DubVoiceStyle.EXPRESSIVE_MIX -> when (sp) {
                "F1" -> "en-US-AriaNeural"
                "F2" -> "en-GB-SoniaNeural"
                "F3" -> "en-AU-NatashaNeural"
                "M1" -> "en-US-AndrewNeural"
                "M2" -> "en-GB-RyanNeural"
                "M3" -> "en-AU-WilliamNeural"
                else -> "en-US-AriaNeural"
            }
            DubVoiceStyle.CALM_NARRATIVE -> when (sp) {
                "F1" -> "en-US-EmmaNeural"
                "F2" -> "en-GB-LibbyNeural"
                "F3" -> "en-US-MichelleNeural"
                "M1" -> "en-US-BrianNeural"
                "M2" -> "en-US-SteffanNeural"
                "M3" -> "en-GB-ThomasNeural"
                else -> "en-US-EmmaNeural"
            }
        }
    }

    /**
     * Generates the Microsoft Edge Sec-MS-GEC SHA-256 token required by the Read Aloud WebSocket endpoint.
     */
    internal fun computeSecMsGecToken(nowEpochSec: Long = System.currentTimeMillis() / 1000L): String {
        val winEpochSec = nowEpochSec + WINDOWS_EPOCH_OFFSET_SEC
        val flooredSec = winEpochSec - (winEpochSec % 300L)
        val ticks = flooredSec * 10_000_000L
        val payload = "${ticks}${TRUSTED_CLIENT_TOKEN}"
        val digest = MessageDigest.getInstance("SHA-256").digest(payload.toByteArray(Charsets.US_ASCII))
        return buildString(digest.size * 2) {
            for (b in digest) {
                val hi = (b.toInt() ushr 4) and 0x0F
                val lo = b.toInt() and 0x0F
                append("0123456789ABCDEF"[hi])
                append("0123456789ABCDEF"[lo])
            }
        }
    }

    internal fun buildSsmlPayload(
        line: DubLine,
        style: DubVoiceStyle = activeVoiceStyle
    ): String {
        val voice = voiceNameForSpeaker(line.speaker, style)
        val escapedText = escapeXml(line.text.trim())
        val durMs = (line.endMs - line.startMs).coerceIn(600L, 12_000L)
        val expectedCharsPerSec = (line.text.length.toDouble() / (durMs / 1000.0))
        val ratePct = when {
            expectedCharsPerSec > 20.0 -> 20
            expectedCharsPerSec > 16.5 -> 12
            expectedCharsPerSec < 8.0 -> -6
            else -> 0
        }
        val styleRateOffset = if (style == DubVoiceStyle.CALM_NARRATIVE) -4 else 0
        val (emotionRateDelta, pitchStr) = when (line.emotion.lowercase(Locale.US)) {
            "angry" -> 6 to "+3Hz"
            "excited" -> 8 to "+4Hz"
            "sad" -> -8 to "-3Hz"
            "whisper" -> -10 to "-2Hz"
            "gentle", "calm" -> -5 to "-1Hz"
            else -> 0 to "+0Hz"
        }
        val finalRate = (ratePct + emotionRateDelta + styleRateOffset).coerceIn(-18, 28)
        val rateAttr = if (finalRate >= 0) "+${finalRate}%" else "${finalRate}%"
        return "<speak version='1.0' xmlns='http://www.w3.org/2001/10/synthesis' xml:lang='en-US'>" +
            "<voice name='$voice'>" +
            "<prosody pitch='$pitchStr' rate='$rateAttr' volume='+0%'>$escapedText</prosody>" +
            "</voice></speak>"
    }

    internal fun extractAudioBytesFromBinaryFrame(frameBytes: ByteArray): ByteArray? {
        if (frameBytes.size < 4) return null
        val headerLen = ((frameBytes[0].toInt() and 0xFF) shl 8) or (frameBytes[1].toInt() and 0xFF)
        val dataOffset = 2 + headerLen
        if (dataOffset >= frameBytes.size) return null
        val headerStr = String(frameBytes, 2, headerLen, Charsets.UTF_8)
        if (!headerStr.contains("Path:audio", ignoreCase = true)) return null
        return frameBytes.copyOfRange(dataOffset, frameBytes.size)
    }

    /**
     * Synthesizes a single English [DubLine] into 24kHz mono PCM samples via Edge Neural TTS.
     * Automatically retries once on transient socket drop before returning an empty array.
     */
    suspend fun synthesizeLineToPcm24k(
        line: DubLine,
        tempDir: File,
        style: DubVoiceStyle = activeVoiceStyle
    ): ShortArray = withContext(Dispatchers.IO) {
        if (line.text.isBlank()) return@withContext ShortArray(0)
        testSynthesizerOverride?.let { override ->
            return@withContext override(line)
        }
        var mp3Bytes = ByteArray(0)
        for (attempt in 1..MAX_RETRY_ATTEMPTS) {
            mp3Bytes = try {
                withTimeout(SYNTHESIS_TIMEOUT_MS) {
                    fetchMp3BytesOverWebSocket(line, style)
                }
            } catch (ce: CancellationException) {
                throw ce
            } catch (t: Throwable) {
                Log.w(TAG, "Edge Neural TTS attempt $attempt failed for ${line.speaker}: ${t.message}")
                ByteArray(0)
            }
            if (mp3Bytes.size >= 256) break
            if (attempt < MAX_RETRY_ATTEMPTS) {
                delay(350L)
            }
        }
        if (mp3Bytes.size < 256) return@withContext ShortArray(0)

        val pcm = DubAudioTimelineProcessor.decodeAudioBytesToPcm24k(
            bytes = mp3Bytes,
            mimeType = "audio/mpeg",
            tempDir = tempDir
        )
        if (pcm.isEmpty()) return@withContext ShortArray(0)
        if (line.emotion.equals("whisper", ignoreCase = true)) {
            ShortArray(pcm.size) { i ->
                (pcm[i] * 0.62f).roundToInt().coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt()).toShort()
            }
        } else {
            pcm
        }
    }

    /**
     * Synthesizes a short preview MP3 file for the selected [DubVoiceStyle] so users can hear
     * the cast style directly from Settings before dubbing an episode.
     */
    suspend fun synthesizePreviewMp3(
        style: DubVoiceStyle,
        speaker: String = "F1",
        cacheDir: File
    ): File? = withContext(Dispatchers.IO) {
        val sampleLine = DubLine(
            startMs = 0L,
            endMs = 3_200L,
            text = "AuraStream neural voice dubbing is ready for your next drama.",
            speaker = speaker,
            emotion = "neutral"
        )
        val mp3Bytes = try {
            withTimeout(10_000L) {
                fetchMp3BytesOverWebSocket(sampleLine, style)
            }
        } catch (ce: CancellationException) {
            throw ce
        } catch (_: Throwable) {
            ByteArray(0)
        }
        if (mp3Bytes.size < 256) return@withContext null
        runCatching {
            if (!cacheDir.exists()) cacheDir.mkdirs()
            val out = File(cacheDir, "edge_preview_${style.id}_${speaker.lowercase(Locale.US)}.mp3")
            out.writeBytes(mp3Bytes)
            out
        }.getOrNull()
    }

    /**
     * Lightweight WebSocket health probe returning `(reachable, latencyMs)` for System Health Diagnostics.
     */
    suspend fun probeHealth(): Pair<Boolean, Long> = withContext(Dispatchers.IO) {
        val start = System.currentTimeMillis()
        val line = DubLine(0L, 1_200L, "Ready.", "F1", "neutral")
        val bytes = try {
            withTimeout(8_000L) {
                fetchMp3BytesOverWebSocket(line, activeVoiceStyle)
            }
        } catch (ce: CancellationException) {
            throw ce
        } catch (_: Throwable) {
            ByteArray(0)
        }
        val elapsed = (System.currentTimeMillis() - start).coerceAtLeast(1L)
        (bytes.size >= 256) to elapsed
    }

    private suspend fun fetchMp3BytesOverWebSocket(
        line: DubLine,
        style: DubVoiceStyle
    ): ByteArray = suspendCancellableCoroutine { cont ->
        val connectionId = UUID.randomUUID().toString().replace("-", "")
        val requestId = UUID.randomUUID().toString().replace("-", "")
        val muid = UUID.randomUUID().toString().replace("-", "").uppercase(Locale.US)
        val secMsGec = computeSecMsGecToken()
        val url = "$WSS_BASE?TrustedClientToken=$TRUSTED_CLIENT_TOKEN" +
            "&Sec-MS-GEC=$secMsGec&Sec-MS-GEC-Version=$SEC_MS_GEC_VERSION&ConnectionId=$connectionId"

        val request = Request.Builder()
            .url(url)
            .header("Pragma", "no-cache")
            .header("Cache-Control", "no-cache")
            .header("Origin", ORIGIN_HEADER)
            .header("User-Agent", USER_AGENT)
            .header("Accept-Encoding", "gzip, deflate, br")
            .header("Accept-Language", "en-US,en;q=0.9")
            .header("Cookie", "muid=$muid;")
            .build()

        val audioBuffer = ByteArrayOutputStream(32 * 1024)
        val ssml = buildSsmlPayload(line, style)
        var activeWs: WebSocket? = null

        val listener = object : WebSocketListener() {
            override fun onOpen(webSocket: WebSocket, response: Response) {
                val configMsg =
                    "Content-Type:application/json; charset=utf-8\r\n" +
                        "Path:speech.config\r\n\r\n" +
                        """{"context":{"synthesis":{"audio":{"metadataoptions":{"sentenceBoundaryEnabled":"false","wordBoundaryEnabled":"false"},"outputFormat":"audio-24khz-48kbitrate-mono-mp3"}}}}"""
                val ssmlMsg =
                    "X-RequestId:$requestId\r\n" +
                        "Content-Type:application/ssml+xml\r\n" +
                        "Path:ssml\r\n\r\n" +
                        ssml
                webSocket.send(configMsg)
                webSocket.send(ssmlMsg)
            }

            override fun onMessage(webSocket: WebSocket, text: String) {
                if (text.contains("Path:turn.end", ignoreCase = true)) {
                    val result = synchronized(audioBuffer) { audioBuffer.toByteArray() }
                    webSocket.close(1000, "done")
                    if (cont.isActive) cont.resume(result)
                }
            }

            override fun onMessage(webSocket: WebSocket, bytes: ByteString) {
                val chunk = extractAudioBytesFromBinaryFrame(bytes.toByteArray())
                if (chunk != null && chunk.isNotEmpty()) {
                    synchronized(audioBuffer) { audioBuffer.write(chunk) }
                }
            }

            override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                val partial = synchronized(audioBuffer) { audioBuffer.toByteArray() }
                if (cont.isActive) {
                    cont.resume(if (partial.size >= 512) partial else ByteArray(0))
                }
            }

            override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
                val result = synchronized(audioBuffer) { audioBuffer.toByteArray() }
                if (cont.isActive) cont.resume(result)
            }
        }

        activeWs = wsClient.newWebSocket(request, listener)
        cont.invokeOnCancellation {
            runCatching { activeWs?.cancel() }
        }
    }

    private fun escapeXml(raw: String): String = buildString(raw.length + 16) {
        for (ch in raw) {
            when (ch) {
                '&' -> append("&amp;")
                '<' -> append("&lt;")
                '>' -> append("&gt;")
                '"' -> append("&quot;")
                '\'' -> append("&apos;")
                else -> append(ch)
            }
        }
    }
}
