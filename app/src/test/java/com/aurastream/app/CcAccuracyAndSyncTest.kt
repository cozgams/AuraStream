package com.aurastream.app

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.aurastream.app.data.EpisodeAudioExtractor
import com.aurastream.app.data.ExtractedAudioChunk
import com.aurastream.app.data.GeminiApiKeyPool
import com.aurastream.app.data.Mp4ExtractionResult
import com.aurastream.app.data.SubtitleCue
import com.aurastream.app.data.VoiceSubtitleEngine
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.ByteArrayOutputStream
import java.io.File

/**
 * Verifies closed-caption completeness, overlap deduplication, video-aligned PTS anchoring,
 * and stale cache migration fixes introduced in v0.1.241.
 * This App Created by AAA. All rights reserved.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class CcAccuracyAndSyncTest {

    @Test
    fun chunkRelativeTimestampsInSecondHalfOfChunkOneAreNeverShiftedEarly() {
        // Chunk 1 starts at offset=12_000ms with duration=20_000ms (covers 12s..32s).
        // Speech occurs at 14s..19s inside this chunk (episode 26s..31s).
        // Previously, allStartAtOrAfterOffset falsely treated 14_000..19_000 as episode-absolute
        // and subtracted 12_000ms, shifting captions 12 seconds early!
        val json = """
            {
              "detectedLanguage": "Mandarin Chinese",
              "cues": [
                {"startMs": 14000, "endMs": 16200, "text": "Why did you hide the contract?"},
                {"startMs": 16500, "endMs": 19100, "text": "Because he threatened my mother."}
              ]
            }
        """.trimIndent()

        val (lang, cues) = VoiceSubtitleEngine.parseStructuredChunkJson(
            rawJson = json,
            chunkOffsetMs = 12_000L,
            chunkDurationMs = 20_000L
        )
        assertEquals("Mandarin Chinese", lang)
        assertEquals(2, cues.size)
        assertEquals("Must anchor relative 14s to episode 26s", 26_000L, cues[0].startMs)
        assertEquals(28_200L, cues[0].endMs)
        assertEquals("Must anchor relative 16.5s to episode 28.5s", 28_500L, cues[1].startMs)
        assertEquals(31_100L, cues[1].endMs)
    }

    @Test
    fun overlapDedupKeepsFullerSentenceWhilePreservingRepeatedDramaticExclamations() {
        val rawCues = listOf(
            // Boundary fragment from end of chunk 0 + complete sentence from 1.5s overlap start of chunk 1
            SubtitleCue(startMs = 11_400L, endMs = 12_050L, text = "I told you"),
            SubtitleCue(startMs = 11_420L, endMs = 13_100L, text = "I told you never to come back!"),
            // Legitimate repeated dramatic exclamations separated by 900ms
            SubtitleCue(startMs = 15_000L, endMs = 15_700L, text = "Wait!"),
            SubtitleCue(startMs = 16_600L, endMs = 17_300L, text = "Wait!")
        )

        val cleaned = VoiceSubtitleEngine.sanitizeAndSortCues(rawCues)
        assertEquals("Should merge overlap fragment and keep both separated 'Wait!' lines", 3, cleaned.size)
        assertTrue(
            "Merged boundary cue should retain the complete sentence",
            cleaned[0].text.replace('\n', ' ').contains("never to come back", ignoreCase = true)
        )
        assertEquals("Wait!", cleaned[1].text)
        assertEquals("Wait!", cleaned[2].text)
    }

    @Test
    fun resolveContainerBasePtsUsMatchesExoPlayerTimelineOrigin() {
        // Both video and audio start at 2.0s (common CDN remux edit offset) -> base is 2.0s -> audio starts at 0ms
        val sharedBase = EpisodeAudioExtractor.resolveContainerBasePtsUs(
            audioFirstPtsUs = 2_000_000L,
            videoFirstPtsUs = 2_000_000L
        )
        assertEquals(2_000_000L, sharedBase)

        // Video starts at 0.0s, audio genuinely enters at 1.5s -> base is 0.0s -> preserve 1.5s intro offset
        val introSilenceBase = EpisodeAudioExtractor.resolveContainerBasePtsUs(
            audioFirstPtsUs = 1_500_000L,
            videoFirstPtsUs = 0L
        )
        assertEquals(0L, introSilenceBase)

        // Audio-only fallback retains >10s remux normalization
        assertEquals(0L, EpisodeAudioExtractor.resolveContainerBasePtsUs(3_000_000L, -1L))
        assertEquals(15_000_000L, EpisodeAudioExtractor.resolveContainerBasePtsUs(15_000_000L, -1L))
    }

    @Test
    fun mp4ExtractionResultDetectsTruncatedRemoteStream() {
        val truncated = Mp4ExtractionResult(
            emittedCount = 1,
            completedToEof = true,
            lastSampleTimeMs = 12_000L,
            expectedDurationMs = 150_000L
        )
        assertFalse("Truncated 12s/150s stream must NOT be treated as complete", truncated.isComplete())

        val interrupted = Mp4ExtractionResult(
            emittedCount = 3,
            completedToEof = false,
            lastSampleTimeMs = 148_000L,
            expectedDurationMs = 150_000L
        )
        assertFalse("Interrupted stream must NOT be treated as complete", interrupted.isComplete())

        val finished = Mp4ExtractionResult(
            emittedCount = 8,
            completedToEof = true,
            lastSampleTimeMs = 147_500L,
            expectedDurationMs = 150_000L
        )
        assertTrue("EOF stream reaching within 8s of duration is complete", finished.isComplete())
    }

    @Test
    fun sanitizeAdtsFramesStripsTrailingPartialFrameAndComputesExactDuration() {
        fun buildAdtsFrame(frameLen: Int): ByteArray {
            val frame = ByteArray(frameLen) { 0x33 }
            frame[0] = 0xFF.toByte()
            frame[1] = 0xF1.toByte() // MPEG-4, layer=00, protection_absent=1 (7-byte header)
            frame[2] = 0x50.toByte() // AAC-LC (profile=1 -> AOT=2), 44.1kHz (idx=4), channel bit=0
            frame[3] = (0x80 or ((frameLen ushr 11) and 0x03)).toByte() // channels=2
            frame[4] = ((frameLen ushr 3) and 0xFF).toByte()
            frame[5] = (((frameLen and 0x07) shl 5) or 0x1F).toByte()
            frame[6] = 0xFC.toByte() // 0 additional raw blocks (1024 samples)
            return frame
        }

        val out = ByteArrayOutputStream()
        repeat(43) { out.write(buildAdtsFrame(32)) } // 43 * 1024 / 44100 = 998ms
        // Append a truncated trailing partial ADTS frame (claims 40 bytes, only 12 bytes present)
        out.write(buildAdtsFrame(40).copyOfRange(0, 12))

        val sanitized = EpisodeAudioExtractor.sanitizeAdtsFrames(out.toByteArray())
        assertEquals("Should retain all 43 complete frames and drop trailing partial frame", 43, sanitized.frameCount)
        assertEquals(43 * 32, sanitized.bytes.size)
        assertEquals(44100, sanitized.sampleRateHz)
        assertEquals(2, sanitized.channelCount)
        assertEquals(998L, sanitized.durationMs)
    }

    @Test
    fun mpegTsPesPtsParsingAndDiscontinuityAlignmentEliminateExtinfDrift() {
        // Encode PTS = 900_000 (10_000ms at 90kHz) into a valid PES header
        val pts90k = 10_000L * 90L
        val pes = ByteArray(20)
        pes[0] = 0x00
        pes[1] = 0x00
        pes[2] = 0x01
        pes[3] = 0xC0.toByte() // audio stream_id
        pes[7] = 0x80.toByte() // PTS present
        pes[8] = 0x05 // PES header data len
        pes[9] = (0x21 or (((pts90k ushr 30) and 0x07L).toInt() shl 1)).toByte()
        pes[10] = ((pts90k ushr 22) and 0xFFL).toByte()
        pes[11] = (0x01 or (((pts90k ushr 15) and 0x7FL).toInt() shl 1)).toByte()
        pes[12] = ((pts90k ushr 7) and 0xFFL).toByte()
        pes[13] = (0x01 or ((pts90k and 0x7FL).toInt() shl 1)).toByte()

        assertEquals(10_000L, EpisodeAudioExtractor.parsePesPtsMs(pes, 0, pes.size))

        // Segment 0 starts at PTS 10_000ms -> anchor origin = 10_000ms -> episode offset = 0ms
        val (seg0Start, origin) = EpisodeAudioExtractor.resolveHlsSegmentStartMsFromPts(
            extinfStartMs = 0L,
            segAudioPtsMs = 10_000L,
            segMinMediaPtsMs = 10_000L,
            tsPtsOriginMs = -1L,
            tsTimelineAnchorMs = 0L
        )
        assertEquals(0L, seg0Start)
        assertEquals(10_000L, origin)

        // Segment 5 has #EXTINF estimate 20_000ms, but actual MPEG-TS PTS is 30_850ms (+850ms true offset)
        val (seg5Start, _) = EpisodeAudioExtractor.resolveHlsSegmentStartMsFromPts(
            extinfStartMs = 20_000L,
            segAudioPtsMs = 30_850L,
            segMinMediaPtsMs = 30_850L,
            tsPtsOriginMs = origin,
            tsTimelineAnchorMs = 0L
        )
        assertEquals("True MPEG-TS PTS must correct +850ms #EXTINF drift", 20_850L, seg5Start)

        val playlist = """
            #EXTM3U
            #EXT-X-VERSION:3
            #EXTINF:4.0,
            seg0.ts
            #EXT-X-DISCONTINUITY
            #EXTINF:4.0,
            seg1.ts
            #EXT-X-ENDLIST
        """.trimIndent()
        val parsed = EpisodeAudioExtractor.parseHlsMediaSegments("https://cdn.example.com/p.m3u8", playlist)
        assertEquals(2, parsed.size)
        assertFalse(parsed[0].hasDiscontinuity)
        assertTrue(parsed[1].hasDiscontinuity)
    }

    @Test
    fun groqVerboseNormalizerKeepsEmotionalDialogueOverBgmAndUsesFallbackDuration() {
        val raw = """
            {
              "language": "chinese",
              "segments": [
                {"start": 0.5, "end": 2.4, "text": "Please do not leave me here.", "no_speech_prob": 0.88, "avg_logprob": -0.45, "compression_ratio": 1.4},
                {"start": 3.0, "end": 5.0, "text": "Thank you for watching!", "no_speech_prob": 0.96, "avg_logprob": -1.5, "compression_ratio": 1.2}
              ]
            }
        """.trimIndent()
        val normalized = GeminiApiKeyPool.normalizeGroqVerboseResponseToCueJson(raw, fallbackDurationMs = 18_000L)
        val cues = JSONObject(normalized).getJSONArray("cues")
        assertEquals("Should keep real BGM dialogue (0.88) and drop silent hallucination (0.96)", 1, cues.length())
        assertEquals("Please do not leave me here.", cues.getJSONObject(0).getString("text"))

        val unsegmented = """{"language":"korean","text":"Stop everything right now!"}"""
        val fallbackNorm = GeminiApiKeyPool.normalizeGroqVerboseResponseToCueJson(unsegmented, fallbackDurationMs = 16_000L)
        val fallbackCue = JSONObject(fallbackNorm).getJSONArray("cues").getJSONObject(0)
        assertEquals(16_000L, fallbackCue.getLong("endMs"))
    }

    @Test
    fun legacyOnlineCacheMigrationClearsOldV1VttWithoutTouchingV2OrOffline() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        VoiceSubtitleEngine.resetForTesting()
        VoiceSubtitleEngine.clearOnlineCache(context)
        context.getSharedPreferences("aura_cc_cache_meta", Context.MODE_PRIVATE).edit().clear().commit()

        val legacyFile = VoiceSubtitleEngine.onlineSubtitleFile(context, 7701, 1)
        legacyFile.writeText("WEBVTT\nNOTE Language: Mandarin\n\n1\n00:00:01.000 --> 00:00:02.000\nOld broken line\n", Charsets.UTF_8)

        val currentFile = VoiceSubtitleEngine.onlineSubtitleFile(context, 7702, 1)
        VoiceSubtitleEngine.saveSubtitlesToFile(
            currentFile,
            "Mandarin",
            listOf(SubtitleCue(1_000L, 2_500L, "Fresh v2 line"))
        )

        val offlineDir = File(context.cacheDir, "offline_cc_test_${System.nanoTime()}").apply { mkdirs() }
        val offlineFile = VoiceSubtitleEngine.offlineSubtitleFile(offlineDir)
        offlineFile.writeText("WEBVTT\n\n1\n00:00:01.000 --> 00:00:02.000\nOffline line\n", Charsets.UTF_8)

        try {
            val removed = VoiceSubtitleEngine.migrateLegacyOnlineCacheIfNeeded(context)
            assertEquals("Should remove exactly the 1 stale v1 online VTT file", 1, removed)
            assertFalse("Stale v1 file must be deleted", legacyFile.exists())
            assertTrue("Current v2 file must be preserved", currentFile.exists())
            assertTrue("Offline bundle file must never be deleted", offlineFile.exists())

            // Second run is a no-op
            assertEquals(0, VoiceSubtitleEngine.migrateLegacyOnlineCacheIfNeeded(context))
        } finally {
            VoiceSubtitleEngine.clearOnlineCache(context)
            runCatching { offlineDir.deleteRecursively() }
        }
    }

    @Test
    fun partialExtractionErrorNeverPoisonsDiskCacheAsComplete() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        VoiceSubtitleEngine.resetForTesting()
        VoiceSubtitleEngine.clearOnlineCache(context)
        GeminiApiKeyPool.resetForTesting(context)
        try {
            GeminiApiKeyPool.testEditionOverride = false
            // Simulate a producer crash mid-episode: override throws after chunk 0 isn't possible directly
            // with testAudioChunksOverride returning a List, so test missing chunk + non-caching invariant
            val chunk0 = ExtractedAudioChunk(0, 2, 0L, 12_000L, "audio/mp4", ByteArray(128) { 1 })
            val chunk1 = ExtractedAudioChunk(1, 2, 10_500L, 20_000L, "audio/mp4", ByteArray(128) { 2 })
            VoiceSubtitleEngine.testAudioChunksOverride = { listOf(chunk0, chunk1) }
            VoiceSubtitleEngine.testFirebaseStreamOverride = { chunk ->
                if (chunk.index == 1) throw IllegalStateException("503 Service Unavailable")
                """{"detectedLanguage":"Mandarin","cues":[{"startMs":1000,"endMs":3000,"text":"Opening line."}]}"""
            }

            val track = VoiceSubtitleEngine.generateEpisodeSubtitles(
                context = context,
                videoId = 8811,
                epNum = 1,
                mediaUrl = "file:///fake_test.mp4",
                forceRegenerate = true
            )
            assertTrue("Track with missing chunk must stay marked partial", track.isPartial)
            assertEquals(setOf(1), track.missingChunkIndices)
            assertFalse(
                "Partial track must NOT be written to persistent online VTT cache",
                VoiceSubtitleEngine.onlineSubtitleFile(context, 8811, 1).exists()
            )
        } finally {
            VoiceSubtitleEngine.resetForTesting()
            VoiceSubtitleEngine.clearOnlineCache(context)
            GeminiApiKeyPool.resetForTesting(context)
        }
    }
}
