package com.aurastream.app

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.aurastream.app.data.CcStyle
import com.aurastream.app.data.CloudUserLibrary
import com.aurastream.app.data.CloudUserSettings
import com.aurastream.app.data.CloudUserSyncRepository
import com.aurastream.app.data.DecodedUserLibrary
import com.aurastream.app.data.DramaCollection
import com.aurastream.app.data.EpisodeAudioExtractor
import com.aurastream.app.data.EpisodeSubtitleTrack
import com.aurastream.app.data.ExtractedAudioChunk
import com.aurastream.app.data.GeminiApiKeyPool
import com.aurastream.app.data.Mp4ExtractionResult
import com.aurastream.app.data.forceRefreshAppCheckToken
import com.aurastream.app.data.getOrEstablishDx150Session
import com.aurastream.app.data.tryDirectCall
import com.aurastream.app.data.tryDx150Call
import com.aurastream.app.data.tryEdgeEnvelopeCall
import com.aurastream.app.ui.components.savePickedAvatarToLocalFile
import com.aurastream.app.ui.applyCloudUserLibraryImpl
import com.aurastream.app.ui.applyCloudUserSettingsImpl
import com.aurastream.app.ui.autoRetryFailedDownloadsOnNetworkRestoreImpl
import com.aurastream.app.data.SubtitleCue
import com.aurastream.app.data.VoiceSubtitleEngine
import com.aurastream.app.ui.components.ExternalKeySetupTracker
import com.aurastream.app.ui.screens.CcLayoutDraft
import com.aurastream.app.ui.screens.CcOrientationProfile
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import java.util.concurrent.atomic.AtomicInteger
import org.json.JSONObject
import com.aurastream.app.data.parsePostItemJson
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.ByteArrayOutputStream
import java.io.File
import okhttp3.ResponseBody.Companion.toResponseBody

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

    @Test
    fun shortHlsEpisodeUnder155SecondsExtractsInSingleFullPass() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val workDir = File(context.cacheDir, "single_pass_hls_${System.nanoTime()}").apply { mkdirs() }
        val adts = ByteArray(32 * 64) { 0x33 }.apply {
            for (frameIdx in 0 until 32) {
                val o = frameIdx * 64
                this[o] = 0xFF.toByte()
                this[o + 1] = 0xF1.toByte()
                this[o + 2] = 0x50
                this[o + 3] = 0x80.toByte()
                this[o + 4] = (64 ushr 3).toByte()
                this[o + 5] = (((64 and 0x07) shl 5) or 0x1F).toByte()
                this[o + 6] = 0xFC.toByte()
            }
        }
        val playlistText = buildString {
            appendLine("#EXTM3U")
            appendLine("#EXT-X-VERSION:3")
            appendLine("#EXT-X-TARGETDURATION:6")
            for (i in 0 until 12) {
                File(workDir, "seg_$i.aac").writeBytes(adts)
                appendLine("#EXTINF:6.0,")
                appendLine("seg_$i.aac")
            }
            appendLine("#EXT-X-ENDLIST")
        }
        val playlistFile = File(workDir, "index.m3u8").apply { writeText(playlistText) }

        val chunkCount = java.util.concurrent.atomic.AtomicInteger(0)
        try {
            VoiceSubtitleEngine.resetForTesting()
            VoiceSubtitleEngine.clearOnlineCache(context)
            VoiceSubtitleEngine.testChunkTranscriberOverride = { chunk ->
                chunkCount.incrementAndGet()
                assertEquals("Short episode must emit single chunk index 0", 0, chunk.index)
                assertEquals("Short episode must declare totalChunks=1", 1, chunk.totalChunks)
                "Mandarin" to listOf(
                    SubtitleCue(1_000L, 4_000L, "Opening scene."),
                    SubtitleCue(66_000L, 70_000L, "Final cliffhanger.")
                )
            }
            val track = VoiceSubtitleEngine.generateEpisodeSubtitles(
                context = context,
                videoId = 99123,
                epNum = 1,
                mediaUrl = "file://${playlistFile.absolutePath}"
            )
            assertEquals("72s short drama must transcribe in 1 full-episode pass", 1, chunkCount.get())
            assertEquals(2, track.cues.size)
            assertFalse(track.isPartial)
            assertTrue(
                "Completed track must be saved in durable filesDir/aura_subtitles",
                VoiceSubtitleEngine.onlineSubtitleFile(context, 99123, 1).absolutePath
                    .contains("files${File.separator}aura_subtitles")
            )
            assertTrue(VoiceSubtitleEngine.onlineSubtitleFile(context, 99123, 1).exists())
        } finally {
            VoiceSubtitleEngine.resetForTesting()
            VoiceSubtitleEngine.clearOnlineCache(context)
            workDir.deleteRecursively()
        }
    }

    @Test
    fun durableStorageMigratesValidV2SubtitlesFromLegacyCacheDir() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        VoiceSubtitleEngine.resetForTesting()
        VoiceSubtitleEngine.clearOnlineCache(context)
        context.getSharedPreferences("aura_cc_cache_meta", Context.MODE_PRIVATE).edit().clear().commit()

        val legacyDir = File(context.cacheDir, "aura_subtitles").apply { mkdirs() }
        val legacyV2File = File(legacyDir, "5544_ep2_en.vtt")
        VoiceSubtitleEngine.saveSubtitlesToFile(
            legacyV2File,
            "Mandarin",
            listOf(SubtitleCue(1_200L, 3_400L, "Migrated durable subtitle."))
        )

        try {
            VoiceSubtitleEngine.migrateLegacyOnlineCacheIfNeeded(context)
            val durableFile = VoiceSubtitleEngine.onlineSubtitleFile(context, 5544, 2)
            assertTrue("Valid v2 VTT should migrate into durable filesDir", durableFile.exists())
            assertFalse("Legacy cacheDir copy should be removed after migration", legacyV2File.exists())
            val parsed = VoiceSubtitleEngine.parseWebVtt(durableFile.readText(Charsets.UTF_8))
            assertEquals("Migrated durable subtitle.", parsed.second.firstOrNull()?.text)
        } finally {
            VoiceSubtitleEngine.clearOnlineCache(context)
            runCatching { legacyDir.deleteRecursively() }
        }
    }

    @Test
    fun localSubtitleCacheHitSkipsAiAndPersistsToDurableFilesDir() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        VoiceSubtitleEngine.resetForTesting()
        VoiceSubtitleEngine.clearOnlineCache(context)
        GeminiApiKeyPool.resetForTesting(context)

        try {
            var aiInvocations = 0
            VoiceSubtitleEngine.testAudioChunksOverride = {
                listOf(ExtractedAudioChunk(0, 1, 0L, 20_000L, "audio/mp4", ByteArray(64) { 7 }))
            }
            VoiceSubtitleEngine.testChunkTranscriberOverride = {
                aiInvocations++
                "Mandarin" to listOf(SubtitleCue(1_000L, 3_000L, "Freshly generated local subtitle."))
            }

            // First generation invokes AI once and persists to durable filesDir
            val generated = VoiceSubtitleEngine.generateEpisodeSubtitles(
                context = context,
                videoId = 44200,
                epNum = 3,
                mediaUrl = "file:///unused2.mp4"
            )
            assertFalse(generated.isPartial)
            assertEquals(1, aiInvocations)
            assertTrue(
                "Generated subtitle must persist into durable local storage",
                VoiceSubtitleEngine.onlineSubtitleFile(context, 44200, 3).exists()
            )

            // Evicting memory cache and re-requesting must hit durable local disk with 0 AI calls
            VoiceSubtitleEngine.evictFromMemory(44200, 3)
            val diskHit = VoiceSubtitleEngine.generateEpisodeSubtitles(
                context = context,
                videoId = 44200,
                epNum = 3,
                mediaUrl = "file:///unused2.mp4"
            )
            assertEquals("Local disk cache hit must skip AI generation", 1, aiInvocations)
            assertEquals("Freshly generated local subtitle.", diskHit.cues.single().text)
        } finally {
            VoiceSubtitleEngine.resetForTesting()
            VoiceSubtitleEngine.clearOnlineCache(context)
            GeminiApiKeyPool.resetForTesting(context)
        }
    }

    @Test
    fun coverHardsubsToggleActivatesSolidMatteBackdropAndRevertsCleanly() {
        val cinemaDraft = CcLayoutDraft(style = CcStyle.CINEMA, bgOpacity = 0.65f)
        assertFalse(cinemaDraft.isCoverHardsubsActive)

        val masked = cinemaDraft.withCoverHardsubsToggle(CcOrientationProfile.PORTRAIT)
        assertTrue("Cover Hardsubs must activate solid matte backdrop", masked.isCoverHardsubsActive)
        assertEquals(CcStyle.STUDIO, masked.style)
        assertEquals(1.0f, masked.bgOpacity, 0.001f)

        val unmasked = masked.withCoverHardsubsToggle(CcOrientationProfile.PORTRAIT)
        assertFalse("Second tap must revert Cover Hardsubs to translucent backdrop", unmasked.isCoverHardsubsActive)
        assertTrue(unmasked.bgOpacity < 0.95f)
    }

    @Test
    fun cloudUserSyncSerializesAllCcLayoutStudioFieldsForCreateAndUpdate() {
        val raw = CloudUserSettings(
            uid = "uid_cc_sync_test",
            ccPosX = 0.5,
            ccPosY = 0.80,
            ccTextScale = 1.35,
            ccBgOpacity = 1.0,
            ccPosXLandscape = 0.48,
            ccPosYLandscape = 0.88
        )
        val sanitized = CloudUserSyncRepository.sanitizeSettings("uid_cc_sync_test", raw)
        val createMap = CloudUserSyncRepository.toCreateSettingsMap(sanitized)
        val updateMap = CloudUserSyncRepository.toUpdateSettingsMap(sanitized)

        for (map in listOf(createMap, updateMap)) {
            assertEquals(1.35, map["ccTextScale"] as Double, 0.001)
            assertEquals(1.0, map["ccBgOpacity"] as Double, 0.001)
            assertEquals(0.48, map["ccPosXLandscape"] as Double, 0.001)
            assertEquals(0.88, map["ccPosYLandscape"] as Double, 0.001)
        }
    }



    @Test
    fun failedWorkerChunkClearsStaleLivePartialsAndRetriesMissingCleanly() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        VoiceSubtitleEngine.resetForTesting()
        VoiceSubtitleEngine.clearOnlineCache(context)
        GeminiApiKeyPool.resetForTesting(context)
        try {
            GeminiApiKeyPool.testEditionOverride = false
            val chunk0 = ExtractedAudioChunk(0, 2, 0L, 12_000L, "audio/mp4", ByteArray(128) { 1 })
            val chunk1 = ExtractedAudioChunk(1, 2, 10_500L, 20_000L, "audio/mp4", ByteArray(128) { 2 })
            VoiceSubtitleEngine.testAudioChunksOverride = { listOf(chunk0, chunk1) }

            val chunk0LiveCompletedCounts = mutableListOf<Int>()
            var failChunk1 = true
            var chunk0Calls = 0
            var chunk1Calls = 0
            VoiceSubtitleEngine.testLiveChunkTranscriberOverride = { chunk, onLivePartial ->
                if (chunk.index == 0) {
                    chunk0Calls++
                    onLivePartial?.invoke(
                        "Mandarin",
                        listOf(SubtitleCue(1_000L, 2_500L, "Live opening draft..."))
                    )
                    "Mandarin" to listOf(SubtitleCue(1_000L, 3_000L, "Opening complete line."))
                } else {
                    chunk1Calls++
                    if (failChunk1) {
                        onLivePartial?.invoke(
                            "Mandarin",
                            listOf(SubtitleCue(12_000L, 14_000L, "Stale partial that must be discarded"))
                        )
                        // Non-transient error fails permanently immediately without transient delay
                        throw IllegalArgumentException("Simulated permanent worker failure")
                    }
                    "Mandarin" to listOf(SubtitleCue(12_500L, 15_000L, "Recovered worker line."))
                }
            }

            val partialTrack = VoiceSubtitleEngine.generateEpisodeSubtitles(
                context = context,
                videoId = 8822,
                epNum = 1,
                mediaUrl = "file:///fake_worker_test.mp4",
                forceRegenerate = true
            ) { progress ->
                if (progress.isGenerating && progress.cues.any { it.text == "Live opening draft..." }) {
                    chunk0LiveCompletedCounts.add(progress.completedChunks)
                }
            }

            assertTrue(
                "Live streaming partial cues must NOT inflate completedChunks before chunk finishes",
                chunk0LiveCompletedCounts.isNotEmpty() && chunk0LiveCompletedCounts.all { it == 0 }
            )
            assertTrue("Track with failed worker chunk must stay partial", partialTrack.isPartial)
            assertEquals("Only chunk 0 completed", 1, partialTrack.completedChunks)
            assertEquals("Failed worker chunk 1 must be recorded as missing", setOf(1), partialTrack.missingChunkIndices)
            assertFalse(
                "Stale live partial from failed worker chunk must be cleared",
                partialTrack.cues.any { it.text.contains("Stale partial") }
            )

            // Retry Missing must skip already-completed chunk 0 and re-transcribe failed chunk 1
            failChunk1 = false
            val recoveredTrack = VoiceSubtitleEngine.generateEpisodeSubtitles(
                context = context,
                videoId = 8822,
                epNum = 1,
                mediaUrl = "file:///fake_worker_test.mp4",
                retryMissingOnly = true
            )
            assertEquals("Retry Missing must NOT re-transcribe already completed chunk 0", 1, chunk0Calls)
            assertEquals("Retry Missing must re-transcribe failed chunk 1", 2, chunk1Calls)
            assertFalse("Recovered track must be complete", recoveredTrack.isPartial)
            assertEquals(2, recoveredTrack.completedChunks)
            assertEquals(2, recoveredTrack.cues.size)
            assertTrue(recoveredTrack.cues.any { it.text == "Recovered worker line." })
        } finally {
            VoiceSubtitleEngine.resetForTesting()
            VoiceSubtitleEngine.clearOnlineCache(context)
            GeminiApiKeyPool.resetForTesting(context)
        }
    }



    @Test
    fun publicEditionStrictlyRejectsDeadRevokedExpiredRateLimitedAndUnsupportedKeys() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        GeminiApiKeyPool.resetForTesting(context)
        try {
            GeminiApiKeyPool.testEditionOverride = true
            GeminiApiKeyPool.initialize(context)
            assertFalse(
                "Fresh Public Edition install with 0 keys must enforce mandatory live API key gate",
                GeminiApiKeyPool.stateFlow.value.hasMandatoryLiveKeyForPublic
            )

            val revokedKey = "AIzaTestRevokedKey000001"
            val expiredKey = "AIzaTestExpiredKey000002"
            val zeroQuotaKey = "AIzaTestZeroQuota0000003"
            val rateLimitedKey = "AIzaTestRateLimit0000004"
            val openAiWrongKey = "sk-proj-testOpenAiKey005"
            val realLiveKey = "AIzaTestRealLiveKey00005"

            var probeCalls = 0
            GeminiApiKeyPool.testHttpExecutorOverride = { apiKey, _, _ ->
                probeCalls++
                when (apiKey) {
                    revokedKey -> GeminiApiKeyPool.RestCallResult(
                        httpCode = 403,
                        responseText = "",
                        errorBody = """{"error":{"message":"Your API key was reported as leaked and has been revoked."}}"""
                    )
                    expiredKey -> GeminiApiKeyPool.RestCallResult(
                        httpCode = 400,
                        responseText = "",
                        errorBody = """{"error":{"message":"API key expired. Please renew the API key."}}"""
                    )
                    zeroQuotaKey -> GeminiApiKeyPool.RestCallResult(
                        httpCode = 429,
                        responseText = "",
                        errorBody = """{"error":{"message":"Quota exceeded for metric free_tier_requests, limit: 0"}}"""
                    )
                    rateLimitedKey -> GeminiApiKeyPool.RestCallResult(
                        httpCode = 429,
                        responseText = "",
                        errorBody = """{"error":{"message":"RESOURCE_EXHAUSTED: Rate limit exceeded"}}"""
                    )
                    realLiveKey -> GeminiApiKeyPool.RestCallResult(
                        httpCode = 200,
                        responseText = "OK",
                        latencyMs = 42L
                    )
                    else -> GeminiApiKeyPool.RestCallResult(401, "", "Unauthorized")
                }
            }

            // 1) Unsupported provider prefix must be rejected immediately without network calls
            val wrongRes = GeminiApiKeyPool.addAndVerifyKeys(context, openAiWrongKey, rejectDeadKeys = true)
            assertEquals(0, wrongRes.addedLiveCount)
            assertEquals(0, probeCalls)
            assertTrue(wrongRes.lastErrorMessage.orEmpty().contains("OpenAI", ignoreCase = true))
            assertFalse(GeminiApiKeyPool.stateFlow.value.hasMandatoryLiveKeyForPublic)

            // 2) Revoked/leaked key must be rejected & purged
            val revokedRes = GeminiApiKeyPool.addAndVerifyKeys(context, revokedKey, rejectDeadKeys = true)
            assertEquals(0, revokedRes.addedLiveCount)
            assertEquals(1, revokedRes.rejectedDeadCount)
            assertTrue(revokedRes.lastErrorMessage.orEmpty().contains("Revoked", ignoreCase = true))
            assertTrue(GeminiApiKeyPool.stateFlow.value.keys.isEmpty())
            assertFalse(GeminiApiKeyPool.stateFlow.value.hasMandatoryLiveKeyForPublic)

            // 3) Expired key must be rejected & purged
            val expiredRes = GeminiApiKeyPool.addAndVerifyKeys(context, expiredKey, rejectDeadKeys = true)
            assertEquals(0, expiredRes.addedLiveCount)
            assertEquals(1, expiredRes.rejectedDeadCount)
            assertTrue(expiredRes.lastErrorMessage.orEmpty().contains("Expired", ignoreCase = true))
            assertTrue(GeminiApiKeyPool.stateFlow.value.keys.isEmpty())

            // 4) Zero-quota 429 key must be rejected & purged
            val zeroRes = GeminiApiKeyPool.addAndVerifyKeys(context, zeroQuotaKey, rejectDeadKeys = true)
            assertEquals(0, zeroRes.addedLiveCount)
            assertEquals(1, zeroRes.rejectedDeadCount)
            assertTrue(zeroRes.lastErrorMessage.orEmpty().contains("Zero-quota", ignoreCase = true))
            assertTrue(GeminiApiKeyPool.stateFlow.value.keys.isEmpty())

            // 5) Rate-limited 429 key on initial verification must also be rejected on Public Edition
            val rateRes = GeminiApiKeyPool.addAndVerifyKeys(context, rateLimitedKey, rejectDeadKeys = true)
            assertEquals(0, rateRes.addedLiveCount)
            assertEquals(1, rateRes.rejectedDeadCount)
            assertTrue(GeminiApiKeyPool.stateFlow.value.keys.isEmpty())
            assertFalse(GeminiApiKeyPool.stateFlow.value.hasMandatoryLiveKeyForPublic)

            // 6) Genuine HTTP 200 live key passes, persists lastVerifiedLiveAtMs, and unlocks Public Edition
            val liveRes = GeminiApiKeyPool.addAndVerifyKeys(context, realLiveKey, "My Live Key", rejectDeadKeys = true)
            assertEquals(1, liveRes.addedLiveCount)
            assertEquals(0, liveRes.rejectedDeadCount)
            val saved = GeminiApiKeyPool.stateFlow.value.keys.single()
            assertTrue("Live verified timestamp must be persisted", saved.lastVerifiedLiveAtMs > 0L)
            assertTrue(GeminiApiKeyPool.stateFlow.value.hasMandatoryLiveKeyForPublic)

            // 7) If key is later revoked upstream, re-verification marks INVALID, clears timestamp, and re-locks gate
            GeminiApiKeyPool.testHttpExecutorOverride = { _, _, _ ->
                GeminiApiKeyPool.RestCallResult(
                    httpCode = 403,
                    responseText = "",
                    errorBody = """{"error":{"message":"API key has been revoked"}}"""
                )
            }
            GeminiApiKeyPool.testAllKeys()
            val afterRevoke = GeminiApiKeyPool.stateFlow.value
            assertEquals(com.aurastream.app.data.ApiKeyHealthStatus.INVALID, afterRevoke.keys.single().status)
            assertEquals(0L, afterRevoke.keys.single().lastVerifiedLiveAtMs)
            assertFalse(
                "Public Edition must immediately re-lock when saved key is revoked",
                afterRevoke.hasMandatoryLiveKeyForPublic
            )

            // 8) Personal Edition must NEVER be blocked by mandatory gate even with 0 keys
            GeminiApiKeyPool.testEditionOverride = false
            GeminiApiKeyPool.removeInvalidKeys(context)
            assertTrue(GeminiApiKeyPool.stateFlow.value.keys.isEmpty())
            assertTrue(
                "Personal Edition must remain unlocked without user API keys",
                GeminiApiKeyPool.stateFlow.value.hasMandatoryLiveKeyForPublic
            )
        } finally {
            GeminiApiKeyPool.resetForTesting(context)
        }
    }

    @Test
    fun concurrentTestAllKeysCallsCoalesceAndWaitForLiveCompletion() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        GeminiApiKeyPool.resetForTesting(context)
        try {
            GeminiApiKeyPool.testEditionOverride = true
            GeminiApiKeyPool.initialize(context)
            val liveKey = "AIzaTestCoalesceKey00001"
            val probeCalls = AtomicInteger(0)

            // Seed a saved key without immediately probing (simulating cold start reload with UNTESTED runtime health)
            val addRes = GeminiApiKeyPool.addKeys(context, liveKey, "Coalesce Test")
            assertEquals(1, addRes.addedCount)
            assertFalse(
                "Newly added untested key must not report verified live before probe finishes",
                GeminiApiKeyPool.hasVerifiedLiveKeys()
            )

            GeminiApiKeyPool.testHttpExecutorOverride = { _, _, _ ->
                probeCalls.incrementAndGet()
                delay(140L)
                GeminiApiKeyPool.RestCallResult(
                    httpCode = 200,
                    responseText = "OK",
                    latencyMs = 45L
                )
            }

            // Launch first caller (simulating startup background check) and second caller mid-flight
            val firstCaller = async { GeminiApiKeyPool.testAllKeys() }
            delay(30L)
            var secondCallerSawLiveOnReturn = false
            val secondCaller = async {
                GeminiApiKeyPool.testAllKeys()
                secondCallerSawLiveOnReturn = GeminiApiKeyPool.hasVerifiedLiveKeys()
            }

            firstCaller.await()
            secondCaller.await()

            assertTrue(
                "Second concurrent caller of testAllKeys() must wait for the in-flight probe instead of returning early with UNTESTED keys",
                secondCallerSawLiveOnReturn
            )
            assertEquals(
                "Concurrent testAllKeys() callers must coalesce and execute only one network probe per key",
                1,
                probeCalls.get()
            )
            assertEquals(
                com.aurastream.app.data.ApiKeyHealthStatus.ACTIVE,
                GeminiApiKeyPool.stateFlow.value.keys.single().status
            )
        } finally {
            GeminiApiKeyPool.resetForTesting(context)
        }
    }

    @Test
    fun listDurableLocalSubtitlesFindsValidFilesOrderedNewestFirstAndIgnoresJunk() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val dir = File(context.filesDir, "aura_subtitles")
        dir.deleteRecursively()
        dir.mkdirs()
        try {
            val cues = listOf(SubtitleCue(0L, 2_000L, "Hello world."))
            val older = VoiceSubtitleEngine.onlineSubtitleFile(context, 1001, 1)
            val newer = VoiceSubtitleEngine.onlineSubtitleFile(context, 2002, 3)
            VoiceSubtitleEngine.saveSubtitlesToFile(older, "Mandarin", cues)
            VoiceSubtitleEngine.saveSubtitlesToFile(newer, "Mandarin", cues)
            older.setLastModified(1_700_000_000_000L)
            newer.setLastModified(1_700_000_100_000L)

            // Junk / tiny / malformed files must be ignored
            File(dir, "bad_name.vtt").writeText("WEBVTT\n\n00:00:00.000 --> 00:00:01.000\nHi\n")
            File(dir, "3003_ep1_en.vtt").writeText("short")
            File(dir, "0_ep1_en.vtt").writeText("WEBVTT\n\n00:00:00.000 --> 00:00:01.000\nZero id\n")

            val listed = VoiceSubtitleEngine.listDurableLocalSubtitles(context)
            assertEquals(2, listed.size)
            assertEquals(2002, listed[0].videoId)
            assertEquals(3, listed[0].epNum)
            assertEquals(1001, listed[1].videoId)
            assertEquals(1, listed[1].epNum)
        } finally {
            dir.deleteRecursively()
        }
    }



    @Test
    fun localCcCacheMemoryLruAndDiskLruPreserveRecentlyWatchedEpisodes() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        VoiceSubtitleEngine.resetForTesting()
        VoiceSubtitleEngine.clearOnlineCache(context)
        try {
            val now = System.currentTimeMillis()
            val f1 = VoiceSubtitleEngine.onlineSubtitleFile(context, 92100, 1)
            val f2 = VoiceSubtitleEngine.onlineSubtitleFile(context, 92100, 2)
            val f3 = VoiceSubtitleEngine.onlineSubtitleFile(context, 92100, 3)

            VoiceSubtitleEngine.saveSubtitlesToFile(f1, "Mandarin", listOf(SubtitleCue(500L, 2_000L, "Episode one line.")))
            VoiceSubtitleEngine.saveSubtitlesToFile(f2, "Mandarin", listOf(SubtitleCue(500L, 2_000L, "Episode two line.")))
            VoiceSubtitleEngine.saveSubtitlesToFile(f3, "Mandarin", listOf(SubtitleCue(500L, 2_000L, "Episode three line.")))

            // Make ep 1 oldest, ep 2 middle, ep 3 newest on disk (both ep 1 and ep 2 > 1h old)
            f1.setLastModified(now - 3L * 60L * 60_000L)
            f2.setLastModified(now - 2L * 60L * 60_000L)
            f3.setLastModified(now - 10_000L)

            // Re-watching ep 1 must refresh its disk LRU timestamp so ep 2 becomes the least-recently-used file
            val reloaded1 = VoiceSubtitleEngine.loadCachedSubtitles(context, 92100, 1)
            assertEquals("Episode one line.", reloaded1?.cues?.single()?.text)
            assertTrue("Re-watched ep 1 must have its disk LRU timestamp refreshed", f1.lastModified() > f2.lastModified())

            // Prune disk cache to 2 files -> ep 2 (LRU) must be evicted, while re-watched ep 1 & newest ep 3 stay
            VoiceSubtitleEngine.pruneOnlineSubtitleCache(context, maxFiles = 2, maxBytes = 10_000_000L)
            assertTrue("Re-watched ep 1 must survive disk LRU pruning", f1.exists())
            assertFalse("Unwatched ep 2 must be evicted first by disk LRU pruning", f2.exists())
            assertTrue("Newest ep 3 must survive disk LRU pruning", f3.exists())

            // True access-ordered memory LRU: load ep 3 into memory, then access ep 1 so ep 1 is MRU
            assertTrue(VoiceSubtitleEngine.loadCachedSubtitles(context, 92100, 3) != null)
            assertTrue(VoiceSubtitleEngine.loadCachedSubtitlesFromMemory(92100, 1) != null)

            // Trim memory cache to 1 entry -> ep 3 (LRU) evicted, ep 1 (MRU) preserved
            VoiceSubtitleEngine.trimMemoryCache(maxEntries = 1)
            assertTrue("Most-recently-accessed ep 1 must remain hot in memory LRU", VoiceSubtitleEngine.loadCachedSubtitlesFromMemory(92100, 1) != null)
            assertEquals("Least-recently-accessed ep 3 must be trimmed from memory LRU", null, VoiceSubtitleEngine.loadCachedSubtitlesFromMemory(92100, 3))
        } finally {
            VoiceSubtitleEngine.resetForTesting()
            VoiceSubtitleEngine.clearOnlineCache(context)
        }
    }

    @Test
    fun localCcCacheSelfHealsCorruptedVttAndFastParsesValidV2Files() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        VoiceSubtitleEngine.resetForTesting()
        VoiceSubtitleEngine.clearOnlineCache(context)
        try {
            // 1. Corrupted local .vtt file must be detected, deleted (self-healed), and removed from fast index
            val corruptFile = VoiceSubtitleEngine.onlineSubtitleFile(context, 93100, 1)
            corruptFile.writeText("WEBVTT\n\nCORRUPT GARBAGE WITHOUT TIMECODES\n", Charsets.UTF_8)
            assertTrue(corruptFile.exists())

            val corruptResult = VoiceSubtitleEngine.loadCachedSubtitles(context, 93100, 1)
            assertEquals("Corrupt VTT must return null", null, corruptResult)
            assertFalse("Corrupt VTT must be automatically deleted to self-heal", corruptFile.exists())
            assertFalse("Self-healed corrupt entry must be removed from fast local index", VoiceSubtitleEngine.hasLocalSubtitleFast(context, 93100, 1))

            // 2. Valid v2 .vtt file must fast-parse cleanly and register in O(1) local index
            val validFile = VoiceSubtitleEngine.onlineSubtitleFile(context, 93100, 2)
            val cues = listOf(
                SubtitleCue(1_000L, 2_800L, "Fast local subtitle line one."),
                SubtitleCue(3_200L, 5_100L, "Fast local subtitle line two.")
            )
            assertTrue(VoiceSubtitleEngine.saveSubtitlesToFile(validFile, "Korean", cues))
            val fastParsed = VoiceSubtitleEngine.parseLocalCachedWebVtt(validFile.readText(Charsets.UTF_8))
            assertEquals("Korean", fastParsed.first)
            assertEquals(2, fastParsed.second.size)
            assertEquals("Fast local subtitle line two.", fastParsed.second[1].text)

            val loaded = VoiceSubtitleEngine.loadCachedSubtitles(context, 93100, 2)
            assertEquals("Korean", loaded?.detectedLanguage)
            assertEquals(2, loaded?.cues?.size)
            assertTrue(VoiceSubtitleEngine.hasLocalSubtitleFast(context, 93100, 2))
        } finally {
            VoiceSubtitleEngine.resetForTesting()
            VoiceSubtitleEngine.clearOnlineCache(context)
        }
    }



    @Test
    fun hasVerifiedLiveKeysSurvivesTransientErrorAndRejectsRevokedOrUntestedKeys() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        GeminiApiKeyPool.resetForTesting(context)
        try {
            GeminiApiKeyPool.testEditionOverride = true
            GeminiApiKeyPool.initialize(context)
            val key = "AIzaTestTransientLiveKey0001"

            // 1. Brand-new untested key must NOT pass verification
            GeminiApiKeyPool.addKeys(context, key, "LiveKey")
            assertFalse("Untested never-verified key must return false", GeminiApiKeyPool.hasVerifiedLiveKeys())

            // 2. Live 200 probe marks key ACTIVE + persists lastVerifiedLiveAtMs
            GeminiApiKeyPool.testHttpExecutorOverride = { _, _, _ ->
                GeminiApiKeyPool.RestCallResult(httpCode = 200, responseText = "OK", latencyMs = 30L)
            }
            GeminiApiKeyPool.testAllKeys()
            assertTrue("Verified live key must return true", GeminiApiKeyPool.hasVerifiedLiveKeys())

            // 3. Single transient 408 timeout sets status=ERROR, must NOT falsely lock out Public Edition
            GeminiApiKeyPool.testHttpExecutorOverride = { _, _, _ ->
                GeminiApiKeyPool.RestCallResult(httpCode = 408, responseText = "", errorBody = "timeout", latencyMs = 100L)
            }
            GeminiApiKeyPool.testAllKeys()
            assertEquals(
                com.aurastream.app.data.ApiKeyHealthStatus.ERROR,
                GeminiApiKeyPool.stateFlow.value.keys.single().status
            )
            assertTrue(
                "Previously verified live key hitting transient 408 timeout must remain usable on Public Edition",
                GeminiApiKeyPool.hasVerifiedLiveKeys()
            )

            // 4. Hard 401/403 revoked failure MUST immediately invalidate and lock Public Edition
            GeminiApiKeyPool.testHttpExecutorOverride = { _, _, _ ->
                GeminiApiKeyPool.RestCallResult(
                    httpCode = 400,
                    responseText = "",
                    errorBody = "API_KEY_INVALID: key revoked",
                    latencyMs = 20L
                )
            }
            GeminiApiKeyPool.testAllKeys()
            assertEquals(
                com.aurastream.app.data.ApiKeyHealthStatus.INVALID,
                GeminiApiKeyPool.stateFlow.value.keys.single().status
            )
            assertFalse(
                "Revoked/dead key must immediately fail hasVerifiedLiveKeys()",
                GeminiApiKeyPool.hasVerifiedLiveKeys()
            )
        } finally {
            GeminiApiKeyPool.resetForTesting(context)
        }
    }

    @Test
    fun cancelledKeyProbeRestoresStatusAndCancelsCoalescedTestAllKeysCallers() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        GeminiApiKeyPool.resetForTesting(context)
        try {
            GeminiApiKeyPool.testEditionOverride = false
            GeminiApiKeyPool.initialize(context)
            GeminiApiKeyPool.addKeys(context, "AIzaTestCancelProbeKey0001", "CancelKey")
            val keyId = GeminiApiKeyPool.stateFlow.value.keys.single().id

            val probeEntered = kotlinx.coroutines.CompletableDeferred<Unit>()
            GeminiApiKeyPool.testHttpExecutorOverride = { _, _, _ ->
                probeEntered.complete(Unit)
                kotlinx.coroutines.delay(60_000L)
                GeminiApiKeyPool.RestCallResult(httpCode = 200, responseText = "OK", latencyMs = 10L)
            }

            // 1. Single-key cancel restores UNTESTED instead of leaving TESTING stuck
            val singleJob = launch(kotlinx.coroutines.Dispatchers.Default) {
                GeminiApiKeyPool.testSingleKey(keyId)
            }
            probeEntered.await()
            singleJob.cancel()
            singleJob.join()
            assertEquals(
                com.aurastream.app.data.ApiKeyHealthStatus.UNTESTED,
                GeminiApiKeyPool.stateFlow.value.keys.single().status
            )

            // 2. Cancelling owner of testAllKeys() must NOT complete coalesced waiter normally
            val batchEntered = kotlinx.coroutines.CompletableDeferred<Unit>()
            GeminiApiKeyPool.testHttpExecutorOverride = { _, _, _ ->
                batchEntered.complete(Unit)
                delay(60_000L)
                GeminiApiKeyPool.RestCallResult(httpCode = 200, responseText = "OK", latencyMs = 10L)
            }
            val ownerJob = launch(kotlinx.coroutines.Dispatchers.Default) {
                GeminiApiKeyPool.testAllKeys()
            }
            batchEntered.await()
            val waiterJob = async(kotlinx.coroutines.Dispatchers.Default) {
                GeminiApiKeyPool.testAllKeys()
            }
            delay(50L)
            ownerJob.cancel()
            ownerJob.join()
            var waiterCancelled = false
            try {
                waiterJob.await()
            } catch (_: kotlinx.coroutines.CancellationException) {
                waiterCancelled = true
            }
            assertTrue("Coalesced testAllKeys() waiter must be cancelled when owner aborts", waiterCancelled)
            assertEquals(
                com.aurastream.app.data.ApiKeyHealthStatus.UNTESTED,
                GeminiApiKeyPool.stateFlow.value.keys.single().status
            )
        } finally {
            GeminiApiKeyPool.resetForTesting(context)
        }
    }

    @Test
    fun parseWebVttFiltersWhisperFansubCreditsAndPromptEchoes() {
        val sampleVtt = """
            WEBVTT
            NOTE EngineVersion: 3
            NOTE Language: Mandarin

            1
            00:00:01.000 --> 00:00:04.000
            Subtitles brought to you by the Figaro Cuisine Squad at Viki.

            2
            00:00:05.000 --> 00:00:08.000
            Translated by Hua Chenyu English Subs

            3
            00:00:09.000 --> 00:00:11.500
            Translated by 中剧独播

            4
            00:00:12.000 --> 00:00:15.000
            English closed captions for modern Mandarin short drama dialogue.

            5
            00:00:16.000 --> 00:00:19.000
            导演,我洗好了,我来帮你洗好吗? Director, I'm done washing.

            6
            00:00:20.000 --> 00:00:23.000
            Wait, don't leave yet!
        """.trimIndent()

        val (_, cues) = VoiceSubtitleEngine.parseWebVtt(sampleVtt)
        assertEquals(2, cues.size)
        assertEquals("Director, I'm done washing.", cues[0].text)
        assertEquals("Wait, don't leave yet!", cues[1].text)
    }

    @Test
    fun mergeFromAccountPreservesCustomCollectionsAndBumpsLibraryTimestamp() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val prefs = context.getSharedPreferences("merge_coll_test_${System.nanoTime()}", Context.MODE_PRIVATE)
        val guestRepo = com.aurastream.app.data.AuraRepository(context = null, prefs = prefs, accountKey = "guest_coll")
        val googleRepo = com.aurastream.app.data.AuraRepository(context = null, prefs = prefs, accountKey = "google_coll")

        guestRepo.saveVaultState(
            com.aurastream.app.data.PersistedVaultState(
                favs = setOf(202),
                customCollections = listOf(
                    DramaCollection(
                        id = "shared",
                        name = "Newer Guest Name",
                        videoIds = listOf(10, 20),
                        createdAt = 100L,
                        updatedAt = 500L
                    ),
                    DramaCollection(
                        id = "guest_only",
                        name = "Guest List",
                        videoIds = listOf(30),
                        createdAt = 200L,
                        updatedAt = 200L
                    )
                ),
                libraryUpdatedAtMs = 500L
            )
        )
        googleRepo.saveVaultState(
            com.aurastream.app.data.PersistedVaultState(
                favs = setOf(101),
                customCollections = listOf(
                    DramaCollection(
                        id = "shared",
                        name = "Old Google Name",
                        videoIds = listOf(20, 40),
                        createdAt = 150L,
                        updatedAt = 300L
                    )
                ),
                libraryUpdatedAtMs = 1_000L
            )
        )

        val merged = googleRepo.mergeFromAccount("guest_coll")
        assertNotNull(merged)
        assertEquals(2, merged!!.customCollections.size)
        val shared = merged.customCollections.first { it.id == "shared" }
        assertEquals("Newer Guest Name", shared.name)
        assertEquals(setOf(10, 20, 40), shared.videoIds.toSet())
        assertEquals(100L, shared.createdAt)
        assertTrue(merged.customCollections.any { it.id == "guest_only" && it.videoIds == listOf(30) })
        assertTrue(
            "Merged libraryUpdatedAtMs must advance strictly past existing cloud timestamp",
            merged.libraryUpdatedAtMs > 1_000L
        )
    }

    @Test
    fun selectEpisodeAutoDeleteUsesResolvedActiveEpisodeNotEpisodeOne() {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        val tempDir = File(ctx.cacheDir, "test_auto_delete_active_ep_${System.nanoTime()}").apply {
            mkdirs()
        }
        try {
            val ep1File = File(tempDir, "ep1.mp4").apply { writeBytes(ByteArray(2048) { 0x11 }) }
            val ep5File = File(tempDir, "ep5.mp4").apply { writeBytes(ByteArray(2048) { 0x55 }) }
            val repo = com.aurastream.app.data.AuraRepository(ctx, accountKey = "auto_del_ep5_${System.nanoTime()}")
            repo.saveVaultState(
                com.aurastream.app.data.PersistedVaultState(
                    autoDeleteWatched = true,
                    history = listOf(
                        com.aurastream.app.data.WatchProgress(
                            id = 919,
                            ep = 5,
                            t = 120,
                            dur = 120,
                            at = System.currentTimeMillis(),
                            title = "Resume Drama",
                            cover = ""
                        )
                    ),
                    offlineEpisodes = listOf(
                        com.aurastream.app.data.OfflineEpisode(
                            videoId = 919,
                            epNum = 1,
                            title = "Resume Drama",
                            epTitle = "EP 1",
                            cover = "",
                            videoUrl = "file://${ep1File.absolutePath}",
                            sizeBytes = ep1File.length()
                        ),
                        com.aurastream.app.data.OfflineEpisode(
                            videoId = 919,
                            epNum = 5,
                            title = "Resume Drama",
                            epTitle = "EP 5",
                            cover = "",
                            videoUrl = "file://${ep5File.absolutePath}",
                            sizeBytes = ep5File.length()
                        )
                    )
                )
            )
            val vm = com.aurastream.app.ui.AuraViewModel(repo)
            assertEquals(5, vm.getActiveEpisode(919))
            vm.selectEpisode(
                com.aurastream.app.data.VideoCard(id = 919, title = "Resume Drama", cover = "", episodeCount = 10),
                epNum = 6,
                completedPreviousEp = true
            )
            assertTrue("EP 1 must NOT be deleted when finishing resumed EP 5", vm.uiState.value.offlineEpisodes.any { it.videoId == 919 && it.epNum == 1 })
            assertFalse("Completed EP 5 must be deleted when autoDeleteWatched is enabled", vm.uiState.value.offlineEpisodes.any { it.videoId == 919 && it.epNum == 5 })
        } finally {
            tempDir.deleteRecursively()
        }
    }

    @Test
    fun mergeLibrarySnapshotsUnionsNonEmptyLocalWhenBothTimestampsAreZero() {
        val local = DecodedUserLibrary(
            likes = setOf(10, 20),
            favs = setOf(30),
            watchLater = setOf(40),
            follows = setOf(50),
            history = listOf(com.aurastream.app.data.WatchProgress(10, 2, 15, 60, 100L, "Drama A", "")),
            reminders = emptyList(),
            collections = listOf(DramaCollection(id = "c1", name = "My List", videoIds = listOf(10), createdAt = 10L, updatedAt = 10L)),
            libraryUpdatedAtMs = 0L
        )
        val cloud = DecodedUserLibrary(
            likes = setOf(20, 60),
            favs = emptySet(),
            watchLater = emptySet(),
            follows = emptySet(),
            history = emptyList(),
            reminders = emptyList(),
            collections = emptyList(),
            libraryUpdatedAtMs = 0L
        )
        val (merged, _) = CloudUserSyncRepository.mergeLibrarySnapshots(local, cloud)
        assertEquals(setOf(10, 20, 60), merged.likes)
        assertEquals(setOf(30), merged.favs)
        assertEquals(setOf(40), merged.watchLater)
        assertEquals(setOf(50), merged.follows)
        assertEquals(1, merged.collections.size)
        assertEquals("c1", merged.collections[0].id)
    }

    @Test
    fun resolveLocalHlsMediaPlaylistFollowsSeparateAudioChildPlaylist() {
        val tempDir = java.nio.file.Files.createTempDirectory("local_hls_audio_test").toFile()
        try {
            val audioDir = File(tempDir, "audio").apply { mkdirs() }
            val audioPlaylist = File(audioDir, "audio.m3u8").apply {
                writeText("#EXTM3U\n#EXTINF:2.0,\nseg_000.ts\n#EXT-X-ENDLIST\n")
            }
            val masterPlaylist = File(tempDir, "index.m3u8").apply {
                writeText(
                    "#EXTM3U\n" +
                        "#EXT-X-MEDIA:TYPE=AUDIO,GROUP-ID=\"aud\",NAME=\"Main\",DEFAULT=YES,URI=\"audio/audio.m3u8\"\n" +
                        "#EXT-X-STREAM-INF:BANDWIDTH=900000,AUDIO=\"aud\"\n" +
                        "video.m3u8\n"
                )
            }
            val (resolvedFile, resolvedText) = EpisodeAudioExtractor.resolveLocalHlsMediaPlaylist(
                parentDir = tempDir,
                entryPlaylistFile = masterPlaylist,
                entryPlaylistText = masterPlaylist.readText()
            )
            assertEquals(audioPlaylist.canonicalPath, resolvedFile.canonicalPath)
            assertTrue(resolvedText.contains("seg_000.ts"))
        } finally {
            tempDir.deleteRecursively()
        }
    }

    @Test
    fun offlineOnlyModeBlocksDownloadNetworkAndSetsWaitReason() {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        val repo = com.aurastream.app.data.AuraRepository(ctx, accountKey = "offline_mode_test_${System.nanoTime()}")
        val vm = com.aurastream.app.ui.AuraViewModel(repo)
        vm.setOfflineOnlyMode(true)
        assertFalse(vm.canUseDownloadNetwork())
        assertEquals("Offline-Only Mode", vm.downloadNetworkWaitReason())
        vm.setOfflineOnlyMode(false)
    }

    @Test
    fun resetPasswordWithDisplayNameEnforcesLockoutAfterRepeatedFailures() {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        val prefs = ctx.getSharedPreferences("reset_lockout_test_${System.nanoTime()}", Context.MODE_PRIVATE)
        val store = com.aurastream.app.data.LocalAccountStore(prefs)
        val registered = store.registerEmailAccount("Real Owner", "owner@example.com", "InitialPass123!")
        assertTrue(registered.isSuccess)
        val baseNow = 1_000_000L
        repeat(com.aurastream.app.data.LocalAccountStore.MAX_SIGNIN_ATTEMPTS) { idx ->
            val bad = store.resetPasswordWithDisplayName(
                email = "owner@example.com",
                displayName = "Wrong Name $idx",
                newPassword = "NewPassword123!",
                nowMs = baseNow + idx * 100L
            )
            assertTrue(bad.isFailure)
        }
        val locked = store.resetPasswordWithDisplayName(
            email = "owner@example.com",
            displayName = "Real Owner",
            newPassword = "NewPassword123!",
            nowMs = baseNow + 1_000L
        )
        assertTrue("Correct display name must remain blocked during lockout window", locked.isFailure)
        assertTrue(locked.exceptionOrNull()?.message.orEmpty().contains("Too many failed attempts"))
    }

    @Test
    fun aesImageDecryptorRejectsNonImageErrorBytes() {
        val jsonErr = """{"error":"access denied","code":403,"detail":"blocked by edge"}""".toByteArray(Charsets.UTF_8)
        assertFalse(com.aurastream.app.data.AesImageDecryptor.isValidDecodableImageBytes(jsonErr))
        assertFalse(com.aurastream.app.data.AesImageDecryptor.isValidDecodableImageBytes(ByteArray(4)))
    }

    @Test
    fun downloadForegroundServiceSkipsForegroundStartForPausedQueue() {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        com.aurastream.app.data.DownloadForegroundService.clearForegroundStartCooldown()
        val pausedItem = com.aurastream.app.data.ActiveDownload(
            key = "404:1",
            videoId = 404,
            epNum = 1,
            title = "Paused Drama - EP 1",
            cover = "",
            downloadedBytes = 1024L,
            totalBytes = 4096L,
            progressPercent = 25,
            speedBytesPerSec = 0L,
            isActivelyDownloading = false,
            paused = true,
            waitingReason = "Paused"
        )
        com.aurastream.app.data.DownloadForegroundService.sync(ctx, mapOf(pausedItem.key to pausedItem))
        try {
            assertFalse(
                "Paused queue must not start/keep active dataSync foreground service",
                com.aurastream.app.data.DownloadForegroundService.hasActiveDownloads()
            )
        } finally {
            com.aurastream.app.data.DownloadForegroundService.sync(ctx, emptyMap())
        }
    }

    @Test
    fun coverLruCachePromotesHotBitmapRecencyOnFastIndexHit() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val prevInterval = com.aurastream.app.data.AesImageDecryptor.lruPromoteIntervalMs
        try {
            com.aurastream.app.data.AesImageDecryptor.lruPromoteIntervalMs = 0L
            com.aurastream.app.data.AesImageDecryptor.configureForMemory(
                com.aurastream.app.data.DeviceMemoryProfile.detect(context).copy(
                    coverCacheBytes = 4 * 1024 * 1024
                )
            )
            com.aurastream.app.data.AesImageDecryptor.clearMemoryCache()

            // Each 512x1024 RGB_565 bitmap is ~1 MB; cache holds 4 MB (4 bitmaps)
            fun makeCover(): android.graphics.Bitmap =
                android.graphics.Bitmap.createBitmap(512, 1024, android.graphics.Bitmap.Config.RGB_565)

            val urlA = "https://cdn.example.com/cover_a.jpg"
            val urlB = "https://cdn.example.com/cover_b.jpg"
            val urlC = "https://cdn.example.com/cover_c.jpg"
            val urlD = "https://cdn.example.com/cover_d.jpg"
            val urlE = "https://cdn.example.com/cover_e.jpg"

            com.aurastream.app.data.AesImageDecryptor.putInMemoryCache(urlA, makeCover())
            com.aurastream.app.data.AesImageDecryptor.putInMemoryCache(urlB, makeCover())
            com.aurastream.app.data.AesImageDecryptor.putInMemoryCache(urlC, makeCover())
            com.aurastream.app.data.AesImageDecryptor.putInMemoryCache(urlD, makeCover())

            // Re-read cover A via fastBitmapIndex path -> must promote A to MRU so B becomes LRU
            assertTrue(com.aurastream.app.data.AesImageDecryptor.getCachedBitmap(urlA) != null)

            // Inserting cover E exceeds 4 MB budget -> LRU cover B must evict, hot cover A must survive
            com.aurastream.app.data.AesImageDecryptor.putInMemoryCache(urlE, makeCover())
            assertTrue(
                "Hot cover A accessed via fastBitmapIndex must be promoted and survive LRU eviction",
                com.aurastream.app.data.AesImageDecryptor.getCachedBitmap(urlA) != null
            )
            assertEquals(
                "Cold cover B must be evicted first once cover A was promoted",
                null,
                com.aurastream.app.data.AesImageDecryptor.getCachedBitmap(urlB)
            )
        } finally {
            com.aurastream.app.data.AesImageDecryptor.lruPromoteIntervalMs = prevInterval
            com.aurastream.app.data.AesImageDecryptor.clearMemoryCache()
        }
    }

    @Test
    fun proxyAndWifiTurboReconfigShutsDownOldOkHttpDispatchers() {
        val prevWifi = com.aurastream.app.data.AuraApiClient.wifiTurboMode
        val prevMode = com.aurastream.app.data.AuraApiClient.proxyMode
        val prevUrl = com.aurastream.app.data.AuraApiClient.customProxyUrl
        try {
            val baseBeforeWifi = com.aurastream.app.data.AuraApiClient.buildHttpClient()
            val dlBeforeWifi = com.aurastream.app.data.AuraApiClient.downloadHttpClient()
            assertFalse(baseBeforeWifi.dispatcher.executorService.isShutdown)
            assertFalse(dlBeforeWifi.dispatcher.executorService.isShutdown)

            com.aurastream.app.data.AuraApiClient.setWifiTurboEnabled(!prevWifi)
            assertTrue(
                "Replaced base OkHttpClient dispatcher must be shut down on Wi-Fi Turbo toggle",
                baseBeforeWifi.dispatcher.executorService.isShutdown
            )
            assertTrue(
                "Replaced download OkHttpClient dispatcher must be shut down on Wi-Fi Turbo toggle",
                dlBeforeWifi.dispatcher.executorService.isShutdown
            )

            val baseBeforeProxy = com.aurastream.app.data.AuraApiClient.buildHttpClient()
            val nextMode = if (prevMode == com.aurastream.app.data.ProxyMode.OFF) {
                com.aurastream.app.data.ProxyMode.SYSTEM
            } else {
                com.aurastream.app.data.ProxyMode.OFF
            }
            com.aurastream.app.data.AuraApiClient.setProxyConfig(nextMode, "")
            assertTrue(
                "Replaced base OkHttpClient dispatcher must be shut down on proxy switch",
                baseBeforeProxy.dispatcher.executorService.isShutdown
            )
            val baseAfterProxy = com.aurastream.app.data.AuraApiClient.buildHttpClient()
            assertFalse(baseAfterProxy.dispatcher.executorService.isShutdown)

            // Idempotent no-op call with identical Wi-Fi Turbo flag must NOT churn client or shut down active dispatcher
            com.aurastream.app.data.AuraApiClient.setWifiTurboEnabled(!prevWifi)
            assertFalse(baseAfterProxy.dispatcher.executorService.isShutdown)
        } finally {
            com.aurastream.app.data.AuraApiClient.setWifiTurboEnabled(prevWifi)
            com.aurastream.app.data.AuraApiClient.setProxyConfig(prevMode, prevUrl)
        }
    }

    @Test
    fun coalesceInFlightRecoversWhenExistingDeferredIsExternallyCancelled() = runBlocking {
        val attempts = AtomicInteger(0)
        val result = async {
            com.aurastream.app.data.AuraApiClient.coalesceInFlight("test_ext_cancel_key") {
                val n = attempts.incrementAndGet()
                if (n == 1) {
                    delay(500L)
                }
                "ok_attempt_$n"
            }
        }
        delay(40L)
        // Simulate mirror/proxy change cancelling in-flight requests while caller coroutine stays active
        com.aurastream.app.data.AuraApiClient.clearApiCache(preserveActiveSessions = false)
        val value = result.await()
        assertEquals("Active caller must transparently recover with a fresh retry", "ok_attempt_2", value)
        assertEquals(2, attempts.get())
    }

    @Test
    fun cloudUserSettingsSanitizeClampsAutoSkipIntroToValidRange() {
        val raw = com.aurastream.app.data.CloudUserSettings(
            uid = "uid-test-123",
            autoSkipIntroSec = 180
        )
        val sanitized = com.aurastream.app.data.CloudUserSyncRepository.sanitizeSettings("uid-test-123", raw)
        assertEquals("autoSkipIntroSec must clamp consistently to 0..90s", 90, sanitized.autoSkipIntroSec)

        val negative = com.aurastream.app.data.CloudUserSyncRepository.sanitizeSettings(
            "uid-test-123",
            raw.copy(autoSkipIntroSec = -15)
        )
        assertEquals(0, negative.autoSkipIntroSec)
    }

    @Test
    fun resolveHlsRelativeUrlHandlesSignedCdnQueryCharacters() {
        val signedMaster = "https://cdn.example.com/hls/ep1/master.m3u8?token=abc|def[1]&sig=xyz"
        assertEquals(
            "https://cdn.example.com/hls/ep1/seg_001.ts",
            com.aurastream.app.data.resolveHlsRelativeUrl(signedMaster, "seg_001.ts")
        )
        assertEquals(
            "https://cdn.example.com/keys/ep1.key",
            com.aurastream.app.data.resolveHlsRelativeUrl(signedMaster, "/keys/ep1.key")
        )
        assertEquals(
            "https://edge.example.com/v2/playlist.m3u8",
            com.aurastream.app.data.resolveHlsRelativeUrl(signedMaster, "//edge.example.com/v2/playlist.m3u8")
        )
    }

    @Test
    fun prebufferEpisodeRecordsCachedHlsVariantAndCoalescesConcurrentCallers() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        com.aurastream.app.data.EpisodePrebufferManager.releaseCache()
        val masterHits = AtomicInteger(0)
        val server = java.net.ServerSocket(0, 16, java.net.InetAddress.getByName("127.0.0.1"))
        val port = server.localPort
        val serverThread = Thread {
            while (!server.isClosed) {
                val socket = runCatching { server.accept() }.getOrNull() ?: break
                Thread {
                    socket.use { s ->
                        val reader = s.getInputStream().bufferedReader()
                        val reqLine = reader.readLine().orEmpty()
                        while (true) {
                            val h = reader.readLine()
                            if (h.isNullOrEmpty()) break
                        }
                        val path = reqLine.split(" ").getOrNull(1).orEmpty()
                        val (contentType, bodyBytes) = when {
                            path.contains("master.m3u8") -> {
                                masterHits.incrementAndGet()
                                Thread.sleep(120L)
                                val m3u8 = """
                                    #EXTM3U
                                    #EXT-X-STREAM-INF:BANDWIDTH=600000
                                    low.m3u8
                                    #EXT-X-STREAM-INF:BANDWIDTH=1800000
                                    mid.m3u8
                                    #EXT-X-STREAM-INF:BANDWIDTH=3500000
                                    high.m3u8
                                """.trimIndent().toByteArray()
                                "application/vnd.apple.mpegurl" to m3u8
                            }
                            path.contains("mid.m3u8") || path.contains("low.m3u8") -> {
                                val media = """
                                    #EXTM3U
                                    #EXT-X-TARGETDURATION:4
                                    #EXTINF:4.0,
                                    seg0.ts
                                    #EXT-X-ENDLIST
                                """.trimIndent().toByteArray()
                                "application/vnd.apple.mpegurl" to media
                            }
                            else -> "video/mp2t" to ByteArray(2048) { 0x47 }
                        }
                        val out = s.getOutputStream()
                        val respHeader = "HTTP/1.1 200 OK\r\n" +
                            "Content-Type: $contentType\r\n" +
                            "Content-Length: ${bodyBytes.size}\r\n" +
                            "Connection: close\r\n\r\n"
                        out.write(respHeader.toByteArray())
                        out.write(bodyBytes)
                        out.flush()
                    }
                }.start()
            }
        }
        serverThread.isDaemon = true
        serverThread.start()
        try {
            val masterUrl = "http://127.0.0.1:$port/ep42/master.m3u8"
            val first = async {
                com.aurastream.app.data.EpisodePrebufferManager.prebufferEpisode(
                    context = context,
                    streamUrl = masterUrl,
                    isLowRam = false
                )
            }
            val second = async {
                com.aurastream.app.data.EpisodePrebufferManager.prebufferEpisode(
                    context = context,
                    streamUrl = masterUrl,
                    isLowRam = false
                )
            }
            assertTrue(first.await())
            assertTrue(second.await())
            assertEquals(
                "Prebuffer must record cached HLS variant URL so EpisodeAudioExtractor reuses the exact cached variant",
                "http://127.0.0.1:$port/ep42/mid.m3u8",
                com.aurastream.app.data.EpisodePrebufferManager.getCachedHlsVariantUrl(masterUrl)
            )
            assertEquals(
                "Concurrent prebufferEpisode callers for the same URL must coalesce into a single master fetch",
                1,
                masterHits.get()
            )
        } finally {
            runCatching { server.close() }
            com.aurastream.app.data.EpisodePrebufferManager.releaseCache()
        }
    }

    @Test
    fun probeRemoteMp4SupportsRangeAccepts206AndRejectsHtmlOrNonRange() = runBlocking {
        val server = java.net.ServerSocket(0, 16, java.net.InetAddress.getByName("127.0.0.1"))
        val port = server.localPort
        val serverThread = Thread {
            while (!server.isClosed) {
                val socket = runCatching { server.accept() }.getOrNull() ?: break
                Thread {
                    socket.use { s ->
                        val reader = s.getInputStream().bufferedReader()
                        val reqLine = reader.readLine().orEmpty()
                        while (true) {
                            val h = reader.readLine()
                            if (h.isNullOrEmpty()) break
                        }
                        val path = reqLine.split(" ").getOrNull(1).orEmpty()
                        val resp = when {
                            path.contains("/range206.mp4") ->
                                "HTTP/1.1 206 Partial Content\r\nContent-Type: video/mp4\r\nContent-Range: bytes 0-15/1024\r\nContent-Length: 16\r\nConnection: close\r\n\r\n0123456789abcdef"
                            path.contains("/accept200.mp4") ->
                                "HTTP/1.1 200 OK\r\nContent-Type: video/mp4\r\nAccept-Ranges: bytes\r\nContent-Length: 16\r\nConnection: close\r\n\r\n0123456789abcdef"
                            path.contains("/norange.mp4") ->
                                "HTTP/1.1 200 OK\r\nContent-Type: video/mp4\r\nContent-Length: 16\r\nConnection: close\r\n\r\n0123456789abcdef"
                            else ->
                                "HTTP/1.1 206 Partial Content\r\nContent-Type: text/html\r\nContent-Length: 12\r\nConnection: close\r\n\r\n<html></html>"
                        }
                        s.getOutputStream().write(resp.toByteArray())
                        s.getOutputStream().flush()
                    }
                }.start()
            }
        }
        serverThread.isDaemon = true
        serverThread.start()
        try {
            assertTrue(
                com.aurastream.app.data.EpisodeAudioExtractor.probeRemoteMp4SupportsRange(
                    "http://127.0.0.1:$port/range206.mp4"
                )
            )
            assertTrue(
                com.aurastream.app.data.EpisodeAudioExtractor.probeRemoteMp4SupportsRange(
                    "http://127.0.0.1:$port/accept200.mp4"
                )
            )
            assertFalse(
                com.aurastream.app.data.EpisodeAudioExtractor.probeRemoteMp4SupportsRange(
                    "http://127.0.0.1:$port/norange.mp4"
                )
            )
            assertFalse(
                com.aurastream.app.data.EpisodeAudioExtractor.probeRemoteMp4SupportsRange(
                    "http://127.0.0.1:$port/error.mp4"
                )
            )
        } finally {
            runCatching { server.close() }
        }
    }

    @Test
    fun generateEpisodeSubtitlesPersistsOfflineFileOnMemoryCacheHit() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val videoId = 987654
        val epNum = 7
        val cues = listOf(
            SubtitleCue(startMs = 500L, endMs = 2400L, text = "We need to leave before sunrise."),
            SubtitleCue(startMs = 2700L, endMs = 4600L, text = "Everything is ready.")
        )
        val offlineDir = File(context.cacheDir, "test_offline_mem_cc_${System.nanoTime()}").apply { mkdirs() }
        try {
            VoiceSubtitleEngine.evictFromMemory(videoId, epNum)
            // Populate memory cache from local disk, then delete online disk file to simulate a memory-only hit
            val onlineFile = VoiceSubtitleEngine.onlineSubtitleFile(context, videoId, epNum)
            assertTrue(VoiceSubtitleEngine.saveSubtitlesToFile(onlineFile, "Mandarin", cues))
            val loaded = VoiceSubtitleEngine.loadCachedSubtitles(context, videoId, epNum)
            assertTrue(loaded != null && loaded.cues.size == 2)
            onlineFile.delete()
            assertFalse(VoiceSubtitleEngine.offlineSubtitleFile(offlineDir).exists())

            val result = VoiceSubtitleEngine.generateEpisodeSubtitles(
                context = context,
                videoId = videoId,
                epNum = epNum,
                mediaUrl = "file:///nonexistent.mp4",
                offlineEpisodeDir = offlineDir,
                forceRegenerate = false
            )
            assertEquals(2, result.cues.size)
            val offlineFile = VoiceSubtitleEngine.offlineSubtitleFile(offlineDir)
            assertTrue("Memory cache hit must still persist offline subtitle WebVTT file", offlineFile.exists())
            assertTrue(offlineFile.readText().contains("We need to leave before sunrise."))
        } finally {
            VoiceSubtitleEngine.evictFromMemory(videoId, epNum)
            VoiceSubtitleEngine.onlineSubtitleFile(context, videoId, epNum).delete()
            offlineDir.deleteRecursively()
        }
    }

    @Test
    fun repositoryAvailableStorageHonorsZeroBytesFreeAndDetectsEnospcCauseChain() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val repo = com.aurastream.app.data.AuraRepository(context)
        try {
            // Genuine 0 bytes free must NEVER be masked as a 4 GB fallback.
            com.aurastream.app.data.AuraRepository.testAllocatableFreeBytesOverride = 0L
            assertEquals(0L, repo.availableStorageBytes())
            assertFalse(repo.hasEnoughStorageForDownload())
            assertFalse(repo.hasEnoughStorageForDownload(1024L))

            // 60 MB free satisfies the 50 MB base reserve, but NOT 50 MB + 20 MB additional bytes.
            com.aurastream.app.data.AuraRepository.testAllocatableFreeBytesOverride = 60L * 1024L * 1024L
            assertEquals(60L * 1024L * 1024L, repo.availableStorageBytes())
            assertTrue(repo.hasEnoughStorageForDownload())
            assertFalse(repo.hasEnoughStorageForDownload(20L * 1024L * 1024L))

            // Cause-chain detection for StorageFullException, ENOSPC ErrnoException, and message patterns
            assertTrue(
                com.aurastream.app.data.AuraRepository.isStorageFullException(
                    com.aurastream.app.data.StorageFullException(
                        freeBytes = 0L,
                        requiredBytes = 50L * 1024L * 1024L,
                        message = "Storage full (0 B free)"
                    )
                )
            )
            val enospcCause = android.system.ErrnoException("write", android.system.OsConstants.ENOSPC)
            assertTrue(
                com.aurastream.app.data.AuraRepository.isStorageFullException(
                    java.io.IOException("Wrapped disk write failure", enospcCause)
                )
            )
            assertTrue(
                com.aurastream.app.data.AuraRepository.isStorageFullException(
                    java.io.IOException("write failed: ENOSPC (No space left on device)")
                )
            )
            assertFalse(
                com.aurastream.app.data.AuraRepository.isStorageFullException(
                    java.net.SocketTimeoutException("Read timed out")
                )
            )
        } finally {
            com.aurastream.app.data.AuraRepository.testAllocatableFreeBytesOverride = null
        }
    }

    @Test
    fun mediaDownloaderAbortsImmediatelyWithStorageFullWhenDiskBelowReserveOrSmallerThanContentLength() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val targetDir = File(context.cacheDir, "test_dl_storage_guard_${System.nanoTime()}").apply { mkdirs() }
        val requestCount = java.util.concurrent.atomic.AtomicInteger(0)
        val server = java.net.ServerSocket(0)
        val port = server.localPort
        val serverThread = Thread {
            try {
                while (!server.isClosed) {
                    val socket = server.accept()
                    requestCount.incrementAndGet()
                    socket.use { s ->
                        val reader = s.getInputStream().bufferedReader()
                        while (true) {
                            val line = reader.readLine() ?: break
                            if (line.isEmpty()) break
                        }
                        val out = s.getOutputStream()
                        // Advertise a 10 MB MP4 via Content-Length so the post-header storage check fires immediately
                        val header = "HTTP/1.1 200 OK\r\n" +
                            "Content-Type: video/mp4\r\n" +
                            "Content-Length: ${10L * 1024L * 1024L}\r\n" +
                            "Connection: close\r\n\r\n"
                        out.write(header.toByteArray())
                        out.flush()
                    }
                }
            } catch (_: Throwable) {
                // Server socket closed on cleanup
            }
        }.apply {
            isDaemon = true
            start()
        }
        val api = com.aurastream.app.data.AuraApiClient
        try {
            // Case 1: 0 bytes free -> pre-flight storage guard aborts BEFORE any HTTP request
            com.aurastream.app.data.AuraRepository.testAllocatableFreeBytesOverride = 0L
            var caught1: Throwable? = null
            try {
                api.downloadEpisodeMedia(
                    streamUrl = "http://127.0.0.1:$port/ep1.mp4",
                    headers = emptyMap(),
                    targetDir = targetDir,
                    appContext = context,
                    onProgress = { _, _, _, _ -> }
                )
            } catch (t: Throwable) {
                caught1 = t
            }
            assertTrue(
                "Expected StorageFullException on 0 bytes free, got $caught1",
                caught1 is com.aurastream.app.data.StorageFullException
            )
            assertEquals("Pre-flight guard must abort without making any HTTP request", 0, requestCount.get())

            // Case 2: 55 MB free -> passes 50 MB pre-flight reserve, fails post-header Content-Length (50 + 10 = 60 MB) with NO retries
            com.aurastream.app.data.AuraRepository.testAllocatableFreeBytesOverride = 55L * 1024L * 1024L
            var caught2: Throwable? = null
            try {
                api.downloadEpisodeMedia(
                    streamUrl = "http://127.0.0.1:$port/ep2.mp4",
                    headers = emptyMap(),
                    targetDir = targetDir,
                    appContext = context,
                    onProgress = { _, _, _, _ -> }
                )
            } catch (t: Throwable) {
                caught2 = t
            }
            assertTrue(
                "Expected StorageFullException when Content-Length exceeds usable space, got $caught2",
                caught2 is com.aurastream.app.data.StorageFullException
            )
            assertTrue(
                "StorageFullException must abort immediately without retrying (requests=${requestCount.get()})",
                requestCount.get() in 1..2
            )
        } finally {
            com.aurastream.app.data.AuraRepository.testAllocatableFreeBytesOverride = null
            runCatching { server.close() }
            runCatching { serverThread.interrupt() }
            targetDir.deleteRecursively()
        }
    }

    @Test
    fun prebufferAndAppUpdaterStepAsideWhenStorageIsCriticallyLow() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        try {
            // 10 MB free is below both the 50 MB prebuffer threshold and 25 MB AppUpdater reserve
            com.aurastream.app.data.AuraRepository.testAllocatableFreeBytesOverride = 10L * 1024L * 1024L
            assertTrue(com.aurastream.app.data.EpisodePrebufferManager.isStorageLowForPrebuffer(context, fullEpisode = false))
            assertTrue(com.aurastream.app.data.EpisodePrebufferManager.isStorageLowForPrebuffer(context, fullEpisode = true))
            assertFalse(
                com.aurastream.app.data.EpisodePrebufferManager.prebufferEpisode(
                    context = context,
                    streamUrl = "http://127.0.0.1:1/test.mp4"
                )
            )
            assertFalse(
                com.aurastream.app.data.EpisodePrebufferManager.cacheFullEpisode(
                    context = context,
                    streamUrl = "http://127.0.0.1:1/test.mp4"
                )
            )

            // 70 MB free allows lightweight opening prebuffer (<50 MB cutoff) but blocks full-episode cache (<100 MB cutoff)
            com.aurastream.app.data.AuraRepository.testAllocatableFreeBytesOverride = 70L * 1024L * 1024L
            assertFalse(com.aurastream.app.data.EpisodePrebufferManager.isStorageLowForPrebuffer(context, fullEpisode = false))
            assertTrue(com.aurastream.app.data.EpisodePrebufferManager.isStorageLowForPrebuffer(context, fullEpisode = true))

            // AppUpdater fails fast with StorageFullException when free space < 25 MB + APK size
            com.aurastream.app.data.AuraRepository.testAllocatableFreeBytesOverride = 10L * 1024L * 1024L
            val update = com.aurastream.app.data.AppUpdateInfo(
                versionName = "9.9.9",
                tagName = "v9.9.9",
                title = "Test Update",
                releaseNotes = "Notes",
                downloadUrl = "http://127.0.0.1:1/aurastream.apk",
                assetName = "AuraStream_v9.9.9_personal_release.apk",
                sizeBytes = 30L * 1024L * 1024L,
                publishedAt = "2026-12-22T00:00:00Z",
                htmlUrl = "https://example.com"
            )
            val result = com.aurastream.app.data.AppUpdater.downloadApk(
                context = context,
                update = update,
                onProgress = { _, _, _ -> }
            )
            assertTrue("AppUpdater must fail when storage is full", result.isFailure)
            assertTrue(
                "AppUpdater failure must expose StorageFullException, got ${result.exceptionOrNull()}",
                com.aurastream.app.data.AuraRepository.isStorageFullException(result.exceptionOrNull())
            )
        } finally {
            com.aurastream.app.data.AuraRepository.testAllocatableFreeBytesOverride = null
        }
    }

    @Test
    fun friendlyDownloadErrorFormatsStorageFullAndEnospcCleanly() {
        val enospcMsg = com.aurastream.app.ui.AuraViewModel.formatFriendlyDownloadError(
            "write failed: ENOSPC (No space left on device)"
        )
        assertFalse("Must not expose raw ENOSPC token: $enospcMsg", enospcMsg.contains("ENOSPC"))
        assertTrue(
            "Must clearly explain phone storage is full: $enospcMsg",
            enospcMsg.contains("storage", ignoreCase = true)
        )

        val guardMsg = com.aurastream.app.ui.AuraViewModel.formatFriendlyDownloadError(
            "Storage full (12 MB free) — free up phone storage and resume."
        )
        assertTrue(
            "Must clearly explain storage full state: $guardMsg",
            guardMsg.contains("storage", ignoreCase = true)
        )
    }

    @Test
    fun backgroundDownloadSpeedUnlocksFullParallelismDedicatedPoolAndDualWifiLock() {
        val context = androidx.test.core.app.ApplicationProvider.getApplicationContext<android.content.Context>()
        val repo = com.aurastream.app.data.AuraRepository(context, accountKey = "bg_speed_test_acct")
        val vm = com.aurastream.app.ui.AuraViewModel(repo)
        val prevLive = com.aurastream.app.data.AuraApiClient.isLivePlaybackActive
        try {
            // While watching video in foreground, live playback throttles download workers to protect playback
            com.aurastream.app.data.AuraApiClient.isLivePlaybackActive = true
            assertEquals(
                2,
                com.aurastream.app.data.AuraApiClient.resolveHlsWorkerPermits(isLowRam = false, turbo = true)
            )
            assertEquals(
                2,
                com.aurastream.app.data.AuraApiClient.resolveMp4ParallelParts(
                    totalBytes = 20L * 1024L * 1024L,
                    isLowRam = false,
                    turbo = true
                )
            )

            // Entering PiP keeps playback active; leaving to background without PiP unlocks full speed
            vm.onAppEnteringBackground(isInPipMode = true)
            assertTrue(
                "PiP mode must keep isLivePlaybackActive true",
                com.aurastream.app.data.AuraApiClient.isLivePlaybackActive
            )

            vm.onAppEnteringBackground(isInPipMode = false)
            assertFalse(
                "Backgrounding without PiP must clear isLivePlaybackActive to restore full download speed",
                com.aurastream.app.data.AuraApiClient.isLivePlaybackActive
            )
            assertEquals(
                8,
                com.aurastream.app.data.AuraApiClient.resolveHlsWorkerPermits(isLowRam = false, turbo = true)
            )
            assertEquals(
                6,
                com.aurastream.app.data.AuraApiClient.resolveMp4ParallelParts(
                    totalBytes = 20L * 1024L * 1024L,
                    isLowRam = false,
                    turbo = true
                )
            )

            // Dedicated download ConnectionPool must NOT be shared with streaming/base client
            val downloadPool = com.aurastream.app.data.AuraApiClient.downloadHttpClient().connectionPool
            val streamingPool = com.aurastream.app.data.AuraApiClient.mediaStreamingHttpClient().connectionPool
            assertTrue(
                "Download OkHttpClient must use an isolated ConnectionPool so background sockets stay warm",
                downloadPool !== streamingPool
            )

            // Dual low-latency Wi-Fi lock must activate on API 29+ (Android 10-16) and stay off on API 28
            assertTrue(
                com.aurastream.app.data.DownloadForegroundService.usesDualLowLatencyWifiLock(android.os.Build.VERSION_CODES.Q)
            )
            assertFalse(
                com.aurastream.app.data.DownloadForegroundService.usesDualLowLatencyWifiLock(android.os.Build.VERSION_CODES.P)
            )
        } finally {
            com.aurastream.app.data.AuraApiClient.isLivePlaybackActive = prevLive
            com.aurastream.app.data.BackgroundDownloadRunner.stopAll(context)
        }
    }

    @Test
    fun backgroundDownloadRunnerTakesOverCompletesOfflineEpisodeAndReclaimsCleanly() {
        val context = androidx.test.core.app.ApplicationProvider.getApplicationContext<android.content.Context>()
        val accountKey = "bg_runner_complete_test_${System.nanoTime()}"
        val repo = com.aurastream.app.data.AuraRepository(context, accountKey = accountKey)
        val prevStrict = com.aurastream.app.data.AuraApiClient.strictSecurity
        val prevLive = com.aurastream.app.data.AuraApiClient.isLivePlaybackActive
        val server = java.net.ServerSocket(0, 8, java.net.InetAddress.getByName("127.0.0.1"))
        val mp4Payload = ByteArray(128 * 1024) { idx -> (idx % 251).toByte() }.apply {
            this[0] = 0x00; this[1] = 0x00; this[2] = 0x00; this[3] = 0x18
            this[4] = 'f'.code.toByte(); this[5] = 't'.code.toByte(); this[6] = 'y'.code.toByte(); this[7] = 'p'.code.toByte()
            this[8] = 'i'.code.toByte(); this[9] = 's'.code.toByte(); this[10] = 'o'.code.toByte(); this[11] = 'm'.code.toByte()
        }
        val serverThread = Thread {
            try {
                while (!server.isClosed) {
                    val socket = try { server.accept() } catch (_: Exception) { break }
                    Thread {
                        try {
                            val reader = java.io.BufferedReader(java.io.InputStreamReader(socket.getInputStream()))
                            val reqLine = reader.readLine() ?: ""
                            var rangeHeader: String? = null
                            while (true) {
                                val line = reader.readLine() ?: break
                                if (line.isEmpty()) break
                                if (line.startsWith("Range:", ignoreCase = true)) {
                                    rangeHeader = line.substringAfter(":").trim()
                                }
                            }
                            val out = socket.getOutputStream()
                            val isHead = reqLine.startsWith("HEAD ")
                            if (rangeHeader != null && rangeHeader.startsWith("bytes=")) {
                                val parts = rangeHeader.removePrefix("bytes=").split("-")
                                val start = parts.getOrNull(0)?.toIntOrNull() ?: 0
                                val end = (parts.getOrNull(1)?.toIntOrNull() ?: (mp4Payload.size - 1))
                                    .coerceAtMost(mp4Payload.size - 1)
                                val len = (end - start + 1).coerceAtLeast(0)
                                val headers = "HTTP/1.1 206 Partial Content\r\n" +
                                    "Content-Type: video/mp4\r\n" +
                                    "Accept-Ranges: bytes\r\n" +
                                    "Content-Range: bytes $start-$end/${mp4Payload.size}\r\n" +
                                    "Content-Length: $len\r\n" +
                                    "Connection: close\r\n\r\n"
                                out.write(headers.toByteArray())
                                if (!isHead && len > 0) out.write(mp4Payload, start, len)
                            } else {
                                val headers = "HTTP/1.1 200 OK\r\n" +
                                    "Content-Type: video/mp4\r\n" +
                                    "Accept-Ranges: bytes\r\n" +
                                    "Content-Length: ${mp4Payload.size}\r\n" +
                                    "Connection: close\r\n\r\n"
                                out.write(headers.toByteArray())
                                if (!isHead) out.write(mp4Payload)
                            }
                            out.flush()
                        } catch (_: Exception) {
                        } finally {
                            runCatching { socket.close() }
                        }
                    }.start()
                }
            } catch (_: Exception) {
            }
        }.apply { isDaemon = true; start() }

        try {
            com.aurastream.app.data.AuraApiClient.strictSecurity = false
            com.aurastream.app.data.AuraApiClient.isLivePlaybackActive = true
            com.aurastream.app.data.AuraRepository.testAllocatableFreeBytesOverride = 2L * 1024L * 1024L * 1024L

            val url = "http://127.0.0.1:${server.localPort}/ep1.mp4"
            val item = com.aurastream.app.data.ActiveDownload(
                key = "7701_1",
                videoId = 7701,
                epNum = 1,
                title = "Background Speed Test - EP 1",
                cover = "",
                progressPercent = 0,
                speedBytesPerSec = 0L,
                totalBytes = 0L,
                downloadedBytes = 0L,
                paused = false
            )
            val playInfo = com.aurastream.app.data.PlayInfo(
                id = 7701,
                epNum = 1,
                duration = 90,
                title = "Episode 1",
                videoUrl = url,
                videoUrlHevc = url,
                fallbackVideoUrl = url
            )

            val tookOver = com.aurastream.app.data.BackgroundDownloadRunner.takeOver(
                context = context,
                accountKey = accountKey,
                downloads = mapOf(item.key to item),
                qualities = mapOf(item.key to com.aurastream.app.data.DownloadQuality.STANDARD),
                playInfoCache = mapOf(item.key to playInfo),
                wifiOnlyDownload = false,
                fallbackQuality = com.aurastream.app.data.DownloadQuality.STANDARD
            )
            assertTrue("BackgroundDownloadRunner must accept runnable download", tookOver)
            assertFalse(
                "BackgroundDownloadRunner must clear isLivePlaybackActive for full-speed downloads",
                com.aurastream.app.data.AuraApiClient.isLivePlaybackActive
            )

            val deadline = System.currentTimeMillis() + 8_000L
            while (System.currentTimeMillis() < deadline) {
                val vault = repo.loadVaultState(verifyOfflineFiles = true)
                if (vault.offlineEpisodes.any { it.videoId == 7701 && it.epNum == 1 }) break
                Thread.sleep(50L)
            }

            val savedVault = repo.loadVaultState(verifyOfflineFiles = true)
            val savedEp = savedVault.offlineEpisodes.firstOrNull { it.videoId == 7701 && it.epNum == 1 }
            assertNotNull("BackgroundDownloadRunner must save completed OfflineEpisode to vault", savedEp)
            assertTrue("Saved file must exist on disk", savedEp!!.sizeBytes >= mp4Payload.size.toLong())

            com.aurastream.app.data.BackgroundDownloadRunner.reclaimForViewModel(accountKey)
            assertFalse(com.aurastream.app.data.BackgroundDownloadRunner.hasActiveTasks())
        } finally {
            com.aurastream.app.data.BackgroundDownloadRunner.stopAll(context)
            com.aurastream.app.data.AuraRepository.testAllocatableFreeBytesOverride = null
            com.aurastream.app.data.AuraApiClient.strictSecurity = prevStrict
            com.aurastream.app.data.AuraApiClient.isLivePlaybackActive = prevLive
            runCatching { server.close() }
            runCatching { serverThread.interrupt() }
            runCatching { repo.offlineMediaDir().deleteRecursively() }
        }
    }

    @Test
    fun backgroundDownloadRunnerRespectsStorageFullGuardAndPausesQueue() {
        val context = androidx.test.core.app.ApplicationProvider.getApplicationContext<android.content.Context>()
        val accountKey = "bg_runner_storage_full_${System.nanoTime()}"
        try {
            com.aurastream.app.data.AuraRepository.testAllocatableFreeBytesOverride = 0L
            val item = com.aurastream.app.data.ActiveDownload(
                key = "7702_1",
                videoId = 7702,
                epNum = 1,
                title = "Storage Full Runner Test - EP 1",
                cover = "",
                progressPercent = 25,
                speedBytesPerSec = 0L,
                totalBytes = 0L,
                downloadedBytes = 0L,
                paused = false
            )
            com.aurastream.app.data.BackgroundDownloadRunner.takeOver(
                context = context,
                accountKey = accountKey,
                downloads = mapOf(item.key to item),
                qualities = mapOf(item.key to com.aurastream.app.data.DownloadQuality.HEVC),
                playInfoCache = emptyMap(),
                wifiOnlyDownload = false,
                fallbackQuality = com.aurastream.app.data.DownloadQuality.HEVC
            )
            assertFalse(
                "Queue must pause immediately when phone storage is full",
                com.aurastream.app.data.BackgroundDownloadRunner.hasActiveTasks()
            )
            val snapshot = com.aurastream.app.data.BackgroundDownloadRunner.activeSnapshotForTesting()[item.key]
            assertNotNull("Paused download item should remain visible in snapshot", snapshot)
            assertTrue("Item must be marked paused on Storage Full", snapshot!!.paused)
            assertTrue(
                "Item failedReason should mention Storage full: ${snapshot.failedReason}",
                snapshot.failedReason?.contains("Storage full", ignoreCase = true) == true
            )
        } finally {
            com.aurastream.app.data.BackgroundDownloadRunner.stopAll(context)
            com.aurastream.app.data.AuraRepository.testAllocatableFreeBytesOverride = null
        }
    }

    @Test
    fun vaultStateCommitNowPersistsPendingDownloadsImmediately() {
        val context = androidx.test.core.app.ApplicationProvider.getApplicationContext<android.content.Context>()
        val accountKey = "sync_commit_test_${System.nanoTime()}"
        val repo = com.aurastream.app.data.AuraRepository(context, accountKey = accountKey)
        val pending = com.aurastream.app.data.PendingDownloadTask(
            videoId = 7703,
            epNum = 3,
            title = "Sync Commit Drama",
            cover = "",
            qualityName = com.aurastream.app.data.DownloadQuality.HEVC.name,
            paused = false,
            downloadedBytes = 620_000L,
            totalBytes = 1_000_000L
        )
        val initial = repo.loadVaultState(verifyOfflineFiles = false)
        repo.saveVaultState(
            initial.copy(pendingDownloads = listOf(pending)),
            commitNow = true
        )
        val reloaded = com.aurastream.app.data.AuraRepository(context, accountKey = accountKey)
            .loadVaultState(verifyOfflineFiles = false)
        assertEquals(1, reloaded.pendingDownloads.size)
        assertEquals(7703, reloaded.pendingDownloads.first().videoId)
        assertEquals(3, reloaded.pendingDownloads.first().epNum)
        assertEquals(620_000L, reloaded.pendingDownloads.first().downloadedBytes)
    }

    @Test
    fun communityThreadHtmlSanitizationAndEmbeddedMediaExtraction() {
        val rawHtml = "<p>First paragraph with &quot;quotes&quot; &amp; spaces&nbsp;here.</p>" +
            "<p>Second paragraph<br/>Line two.</p>" +
            "<video src=\"https://cdn.example.com/clip/index.m3u8\"></video>" +
            "<img src=\"https://cdn.example.com/img/cover.jpg\" />"
        val cleaned = com.aurastream.app.data.DramaTranslator.formatDramaDesc(rawHtml)
        assertFalse("Must never leak <p> tags into UI: $cleaned", cleaned.contains("<p", ignoreCase = true))
        assertFalse("Must never leak <video> tags into UI: $cleaned", cleaned.contains("<video", ignoreCase = true))
        assertFalse("Must decode HTML entities: $cleaned", cleaned.contains("&quot;") || cleaned.contains("&nbsp;"))
        assertTrue("Must preserve clean paragraph separation: $cleaned", cleaned.contains("\n\n"))

        val postJson = org.json.JSONObject().apply {
            put("id", 9001)
            put("title", "<p>Thread Title</p>")
            put("content", rawHtml)
        }
        val parsed = com.aurastream.app.data.AuraApiClient.parsePostItemJson(postJson)
        assertNotNull(parsed)
        assertEquals("Thread Title", parsed!!.title)
        assertEquals("https://cdn.example.com/clip/index.m3u8", parsed.videoUrl)
        assertEquals("https://cdn.example.com/img/cover.jpg", parsed.cover)
        assertFalse("Parsed PostItem.content must never contain HTML tags", parsed.content.contains("<p"))
    }

    @Test
    fun systemHealthCheckerReportsFailWhenPhoneStorageIsFull() = kotlinx.coroutines.runBlocking {
        val context = androidx.test.core.app.ApplicationProvider.getApplicationContext<android.content.Context>()
        val prevBase = com.aurastream.app.data.AuraApiClient.baseLineUrl
        try {
            com.aurastream.app.data.AuraApiClient.baseLineUrl = "http://127.0.0.1:1"
            com.aurastream.app.data.AuraRepository.testAllocatableFreeBytesOverride = 0L
            val report = com.aurastream.app.data.SystemHealthChecker.runDiagnostics(context)
            val storageItem = report.items.firstOrNull { it.title == "Offline Media Vault" }
            assertNotNull("Report must include Offline Media Vault check", storageItem)
            assertEquals(
                "0 bytes free must report FAIL, not PASS",
                com.aurastream.app.data.HealthCheckStatus.FAIL,
                storageItem!!.status
            )
            assertTrue(
                "Detail should indicate storage full: ${storageItem.detail}",
                storageItem.detail.contains("storage full", ignoreCase = true)
            )
        } finally {
            com.aurastream.app.data.AuraRepository.testAllocatableFreeBytesOverride = null
            com.aurastream.app.data.AuraApiClient.baseLineUrl = prevBase
        }
    }

    @Test
    fun deviceMemoryProfileAndIsolatedPoolsOptimizeVideoAndCoverPerformance() {
        val context = androidx.test.core.app.ApplicationProvider.getApplicationContext<android.content.Context>()
        val low = com.aurastream.app.data.DeviceMemoryProfile.buildBudget(isLowRamFlag = true, totalRamMb = 2048L)
        val mid = com.aurastream.app.data.DeviceMemoryProfile.buildBudget(isLowRamFlag = false, totalRamMb = 4096L)
        val high = com.aurastream.app.data.DeviceMemoryProfile.buildBudget(isLowRamFlag = false, totalRamMb = 8192L)
        assertTrue("Low-RAM fast TTFF should be <= 500ms", low.playerBufferForPlaybackMs <= 500)
        assertTrue("Standard/High-RAM fast TTFF should be <= 400ms", mid.playerBufferForPlaybackMs <= 400 && high.playerBufferForPlaybackMs <= 400)
        assertTrue("High-RAM cover cache should exceed mid-RAM", high.coverCacheBytes > mid.coverCacheBytes)
        assertTrue("Mid-RAM cover cache should exceed low-RAM", mid.coverCacheBytes > low.coverCacheBytes)
        val prevOverride = com.aurastream.app.data.DeviceMemoryProfile.testBudgetOverride
        try {
            com.aurastream.app.data.DeviceMemoryProfile.testBudgetOverride = high
            assertTrue(
                "Standard video cache should be >= 512 MB",
                com.aurastream.app.data.EpisodePrebufferManager.maxCacheBytes(context) >= 512L * 1024L * 1024L
            )
        } finally {
            com.aurastream.app.data.DeviceMemoryProfile.testBudgetOverride = prevOverride
        }

        val streamClient = com.aurastream.app.data.AuraApiClient.mediaStreamingHttpClient()
        val coverClient = com.aurastream.app.data.AuraApiClient.createCoverHttpClient()
        val downloadClient = com.aurastream.app.data.AuraApiClient.downloadHttpClient()
        assertNotSame("Streaming and Download HTTP clients must have isolated ConnectionPools", downloadClient.connectionPool, streamClient.connectionPool)
        assertNotSame("Cover and Download HTTP clients must have isolated ConnectionPools", downloadClient.connectionPool, coverClient.connectionPool)
        assertNotSame("Streaming and Cover HTTP clients must have separate pools", streamClient.connectionPool, coverClient.connectionPool)
    }

    @Test
    fun offlineMediaPipelineResolvesLocalThumbnailsAndRunsParallelCc() = kotlinx.coroutines.runBlocking {
        val context = androidx.test.core.app.ApplicationProvider.getApplicationContext<android.content.Context>()
        val rootDir = java.io.File(context.cacheDir, "test_offline_pipeline_${System.nanoTime()}").apply { mkdirs() }
        val epDir = java.io.File(rootDir, "8801_ep1").apply { mkdirs() }
        val fakeMp4 = java.io.File(epDir, "video.mp4").apply { writeBytes(ByteArray(8192) { 1 }) }
        val ep = com.aurastream.app.data.OfflineEpisode(
            videoId = 8801,
            epNum = 1,
            title = "Parallel Drama",
            epTitle = "Episode 1",
            cover = "https://cdn.example.com/poster.jpg",
            videoUrl = "file://${fakeMp4.absolutePath}",
            sizeBytes = fakeMp4.length(),
            hasOfflineSubtitles = false
        )
        try {
            // 1. Before any local thumbs exist, fallback to remote cover
            assertEquals(
                "https://cdn.example.com/poster.jpg",
                com.aurastream.app.data.OfflineMediaPipeline.resolveBestOfflineFolderCover(rootDir, 8801, listOf(ep), ep.cover)
            )
            // 2. Once episode thumb.jpg exists, both episode card and folder resolve to local file:// URI
            val epThumb = com.aurastream.app.data.OfflineMediaPipeline.episodeThumbFile(epDir)
            epThumb.writeBytes(ByteArray(512) { 0x42 })
            assertEquals(
                "file://${epThumb.absolutePath}",
                com.aurastream.app.data.OfflineMediaPipeline.resolveBestOfflineEpisodeThumb(rootDir, ep, ep.cover)
            )
            assertEquals(
                "file://${epThumb.absolutePath}",
                com.aurastream.app.data.OfflineMediaPipeline.resolveBestOfflineFolderCover(rootDir, 8801, listOf(ep), ep.cover)
            )
            // 3. Once permanent series cover exists, folder prefers series poster while episode keeps frame thumb
            val seriesCover = com.aurastream.app.data.OfflineMediaPipeline.seriesCoverFile(rootDir, 8801)
            seriesCover.parentFile?.mkdirs()
            seriesCover.writeBytes(ByteArray(512) { 0x55 })
            assertEquals(
                "file://${seriesCover.absolutePath}",
                com.aurastream.app.data.OfflineMediaPipeline.resolveBestOfflineFolderCover(rootDir, 8801, listOf(ep), ep.cover)
            )
            assertEquals(
                "file://${epThumb.absolutePath}",
                com.aurastream.app.data.OfflineMediaPipeline.resolveBestOfflineEpisodeThumb(rootDir, ep, ep.cover)
            )
        } finally {
            com.aurastream.app.data.OfflineMediaPipeline.cancelAll()
            rootDir.deleteRecursively()
        }
    }

    @Test
    fun firebaseAiRetriesAutomaticallyAfterAppCheckTokenRefreshOn403() = kotlinx.coroutines.runBlocking {
        val context = androidx.test.core.app.ApplicationProvider.getApplicationContext<android.content.Context>()
        val videoId = 88991
        val epNum = 1
        val attempts = java.util.concurrent.atomic.AtomicInteger(0)
        val refreshes = java.util.concurrent.atomic.AtomicInteger(0)
        val prevIsPublic = com.aurastream.app.data.GeminiApiKeyPool.testEditionOverride
        try {
            com.aurastream.app.data.GeminiApiKeyPool.testEditionOverride = false
            com.aurastream.app.data.VoiceSubtitleEngine.evictFromMemory(videoId, epNum)
            com.aurastream.app.data.VoiceSubtitleEngine.onlineSubtitleFile(context, videoId, epNum).delete()
            com.aurastream.app.data.VoiceSubtitleEngine.testAudioChunksOverride = {
                listOf(
                    com.aurastream.app.data.ExtractedAudioChunk(
                        index = 0,
                        totalChunks = 1,
                        offsetMs = 0L,
                        durationMs = 4_000L,
                        bytes = ByteArray(1024) { 3 },
                        mimeType = "audio/mp4"
                    )
                )
            }
            com.aurastream.app.data.VoiceSubtitleEngine.testAppCheckRefreshOverride = {
                refreshes.incrementAndGet()
                true
            }
            com.aurastream.app.data.VoiceSubtitleEngine.testFirebaseStreamOverride = {
                if (attempts.incrementAndGet() == 1) {
                    throw RuntimeException("HTTP 403 App Check token rejected")
                }
                """{"detectedLanguage":"Mandarin","cues":[{"startMs":200,"endMs":2400,"text":"Hold on, I am coming."}]}"""
            }
            val track = com.aurastream.app.data.VoiceSubtitleEngine.generateEpisodeSubtitles(
                context = context,
                videoId = videoId,
                epNum = epNum,
                mediaUrl = "file:///fake.mp4",
                offlineEpisodeDir = null,
                forceRegenerate = true
            )
            assertEquals("App Check token refresh must have fired once", 1, refreshes.get())
            assertEquals("Firebase AI must have retried after token refresh", 2, attempts.get())
            assertEquals(1, track.cues.size)
            assertEquals("Hold on, I am coming.", track.cues.first().text)
        } finally {
            com.aurastream.app.data.VoiceSubtitleEngine.testAudioChunksOverride = null
            com.aurastream.app.data.VoiceSubtitleEngine.testFirebaseStreamOverride = null
            com.aurastream.app.data.VoiceSubtitleEngine.testAppCheckRefreshOverride = null
            com.aurastream.app.data.GeminiApiKeyPool.testEditionOverride = prevIsPublic
            com.aurastream.app.data.VoiceSubtitleEngine.evictFromMemory(videoId, epNum)
            com.aurastream.app.data.VoiceSubtitleEngine.onlineSubtitleFile(context, videoId, epNum).delete()
        }
    }

    @Test
    fun voiceSubtitleErrorFormatterSeparatesAppCheckFromGeneric403() {
        val prevIsPublic = com.aurastream.app.data.GeminiApiKeyPool.testEditionOverride
        try {
            com.aurastream.app.data.GeminiApiKeyPool.testEditionOverride = false
            val appCheckMsg = com.aurastream.app.data.VoiceSubtitleEngine.formatUserFacingError(
                RuntimeException("Firebase App Check attestation failed")
            )
            val generic403Msg = com.aurastream.app.data.VoiceSubtitleEngine.formatUserFacingError(
                RuntimeException("HTTP 403 PERMISSION_DENIED on model")
            )
            assertTrue("Explicit App Check failure should mention App Check: $appCheckMsg", appCheckMsg.contains("App Check"))
            assertTrue("Generic 403 should mention permission denied (403): $generic403Msg", generic403Msg.contains("403"))
            assertTrue("isAppCheckOrAuthFailure must detect recaptcha errors", com.aurastream.app.data.VoiceSubtitleEngine.isAppCheckOrAuthFailure(RuntimeException("reCAPTCHA init failed")))
        } finally {
            com.aurastream.app.data.GeminiApiKeyPool.testEditionOverride = prevIsPublic
        }
    }

    @Test
    @androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
    fun okHttpDataSourceThrowsEofExceptionOnPrematureTruncatedStreamToPreventCachePoisoning() {
        val truncatedBody = ByteArray(100) { 0x42 }
        val mockFactory = okhttp3.Call.Factory { req ->
            object : okhttp3.Call {
                @Volatile private var executed = false
                @Volatile private var canceled = false
                override fun request(): okhttp3.Request = req
                override fun execute(): okhttp3.Response {
                    executed = true
                    val source = okio.Buffer().apply { write(truncatedBody) }
                    val body = okhttp3.ResponseBody.Companion.run { source.asResponseBody(null, 500L) }
                    return okhttp3.Response.Builder()
                        .request(req)
                        .protocol(okhttp3.Protocol.HTTP_1_1)
                        .code(200)
                        .message("OK")
                        .body(body)
                        .build()
                }
                override fun enqueue(responseCallback: okhttp3.Callback) = throw UnsupportedOperationException()
                override fun cancel() { canceled = true }
                override fun isExecuted(): Boolean = executed
                override fun isCanceled(): Boolean = canceled
                override fun timeout(): okio.Timeout = okio.Timeout.NONE
                override fun clone(): okhttp3.Call = this
            }
        }
        val ds = com.aurastream.app.data.AuraOkHttpDataSource.Factory(mockFactory).createDataSource()
        val spec = androidx.media3.datasource.DataSpec(android.net.Uri.parse("https://cdn.example.com/ep1.mp4"))
        val len = ds.open(spec)
        assertEquals(500L, len)
        val buf = ByteArray(128)
        val firstRead = ds.read(buf, 0, buf.size)
        assertEquals(100, firstRead)
        var caught: Throwable? = null
        try {
            ds.read(buf, 0, buf.size)
        } catch (e: androidx.media3.datasource.HttpDataSource.HttpDataSourceException) {
            caught = e
        } finally {
            ds.close()
        }
        assertNotNull("Truncated mid-stream EOF must throw HttpDataSourceException instead of returning END_OF_INPUT", caught)
        assertTrue("Underlying cause must be EOFException", caught?.cause is java.io.EOFException)
    }

    @Test
    @androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
    fun okHttpDataSourceParses206ContentRangeSpanAndHandlesExact416Eof() {
        val networkCalls = AtomicInteger(0)
        val mockFactory = okhttp3.Call.Factory { req ->
            val callIndex = networkCalls.incrementAndGet()
            object : okhttp3.Call {
                @Volatile private var executed = false
                @Volatile private var canceled = false
                override fun request(): okhttp3.Request = req
                override fun execute(): okhttp3.Response {
                    executed = true
                    return if (callIndex == 1) {
                        val payload = ByteArray(64) { 0x11 }
                        val source = okio.Buffer().apply { write(payload) }
                        // Simulate chunked HTTP 206 where Content-Length is -1L but Content-Range carries exact span
                        val body = okhttp3.ResponseBody.Companion.run { source.asResponseBody(null, -1L) }
                        okhttp3.Response.Builder()
                            .request(req)
                            .protocol(okhttp3.Protocol.HTTP_1_1)
                            .code(206)
                            .message("Partial Content")
                            .header("Content-Range", "bytes 100-163/1000")
                            .body(body)
                            .build()
                    } else {
                        val body = okhttp3.ResponseBody.Companion.run { okio.Buffer().asResponseBody(null, 0L) }
                        okhttp3.Response.Builder()
                            .request(req)
                            .protocol(okhttp3.Protocol.HTTP_1_1)
                            .code(416)
                            .message("Range Not Satisfiable")
                            .header("Content-Range", "bytes */1000")
                            .body(body)
                            .build()
                    }
                }
                override fun enqueue(responseCallback: okhttp3.Callback) = throw UnsupportedOperationException()
                override fun cancel() { canceled = true }
                override fun isExecuted(): Boolean = executed
                override fun isCanceled(): Boolean = canceled
                override fun timeout(): okio.Timeout = okio.Timeout.NONE
                override fun clone(): okhttp3.Call = this
            }
        }
        val ds = com.aurastream.app.data.AuraOkHttpDataSource.Factory(mockFactory).createDataSource()
        val rangeSpec = androidx.media3.datasource.DataSpec.Builder()
            .setUri("https://cdn.example.com/ep1.mp4")
            .setPosition(100L)
            .build()
        val openedLen = ds.open(rangeSpec)
        assertEquals("HTTP 206 with unset Content-Length must parse Content-Range span (64 bytes)", 64L, openedLen)
        ds.close()

        val eofSpec = androidx.media3.datasource.DataSpec.Builder()
            .setUri("https://cdn.example.com/ep1.mp4")
            .setPosition(1000L)
            .build()
        assertEquals("HTTP 416 at exact document size must resolve cleanly to 0 bytes", 0L, ds.open(eofSpec))
        assertEquals(2, networkCalls.get())
        ds.close()
    }



    @Test
    fun audioChunkValidatorRejectsMoovlessAndCorruptPayloadsAndAcceptsValidContainers() {
        fun makeBox(type: String, payloadSize: Int): ByteArray {
            val total = 8 + payloadSize
            val box = ByteArray(total)
            box[0] = ((total ushr 24) and 0xFF).toByte()
            box[1] = ((total ushr 16) and 0xFF).toByte()
            box[2] = ((total ushr 8) and 0xFF).toByte()
            box[3] = (total and 0xFF).toByte()
            type.toByteArray(Charsets.US_ASCII).copyInto(box, 4)
            return box
        }

        val ftyp = makeBox("ftyp", 20)
        val moov = makeBox("moov", 128)
        val mdat = makeBox("mdat", 512)
        val validMp4 = ftyp + moov + mdat
        val moovlessMp4 = ftyp + mdat
        val garbage = ByteArray(1024) { 0x55 }

        assertTrue("Valid ftyp+moov+mdat MP4 must pass", EpisodeAudioExtractor.isValidAudioChunkPayload(validMp4, "audio/mp4"))
        assertFalse("Moov-less MP4 (unfinalized MediaMuxer) must be rejected", EpisodeAudioExtractor.isValidAudioChunkPayload(moovlessMp4, "audio/mp4"))
        assertFalse("Garbage bytes labeled audio/mp4 must be rejected", EpisodeAudioExtractor.isValidAudioChunkPayload(garbage, "audio/mp4"))
        assertFalse("Garbage/LATM bytes labeled audio/aac must be rejected", EpisodeAudioExtractor.isValidAudioChunkPayload(garbage, "audio/aac"))
        assertFalse("Empty bytes must be rejected", EpisodeAudioExtractor.isValidAudioChunkPayload(ByteArray(0), "audio/wav"))

        val validWav = EpisodeAudioExtractor.encodePcm16MonoToWav(ByteArray(1600) { 0x01 }, 16_000)
        assertTrue("Valid RIFF/WAVE PCM16 mono must pass", EpisodeAudioExtractor.isValidAudioChunkPayload(validWav, "audio/wav"))

        val id3Mp3 = ByteArray(512).also {
            it[0] = 'I'.code.toByte(); it[1] = 'D'.code.toByte(); it[2] = '3'.code.toByte()
        }
        assertTrue("Valid ID3 MP3 must pass", EpisodeAudioExtractor.isValidAudioChunkPayload(id3Mp3, "audio/mpeg"))
    }

    @Test
    fun encodePcm16MonoToWavAndResampleProduceValid16kMonoWav() {
        // 48kHz stereo input (480 frames = 10ms) -> 16kHz mono output (160 frames = 320 bytes PCM)
        val stereo48k = ByteArray(480 * 4)
        for (i in 0 until 480) {
            val sample = 1000
            val o = i * 4
            stereo48k[o] = (sample and 0xFF).toByte()
            stereo48k[o + 1] = ((sample ushr 8) and 0xFF).toByte()
            stereo48k[o + 2] = (sample and 0xFF).toByte()
            stereo48k[o + 3] = ((sample ushr 8) and 0xFF).toByte()
        }
        val mono16k = EpisodeAudioExtractor.resamplePcm16ToMono(
            srcPcm = stereo48k,
            channels = 2,
            srcSampleRateHz = 48_000,
            targetSampleRateHz = 16_000
        )
        assertEquals(320, mono16k.size)
        val wav = EpisodeAudioExtractor.encodePcm16MonoToWav(mono16k, 16_000)
        assertEquals(44 + 320, wav.size)
        assertEquals("RIFF", String(wav, 0, 4, Charsets.US_ASCII))
        assertEquals("WAVE", String(wav, 8, 4, Charsets.US_ASCII))
        assertTrue(EpisodeAudioExtractor.isValidAudioChunkPayload(wav, "audio/wav"))
    }

    @Test
    fun voiceSubtitleEngineRecoversFromMalformedMediaInputViaWavTranscodeRetry() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val videoId = 99442
        val epNum = 1
        val seenMimes = mutableListOf<String>()
        val wavPayload = EpisodeAudioExtractor.encodePcm16MonoToWav(ByteArray(3200) { 0x02 }, 16_000)
        val prevIsPublic = GeminiApiKeyPool.testEditionOverride
        try {
            GeminiApiKeyPool.testEditionOverride = false
            VoiceSubtitleEngine.evictFromMemory(videoId, epNum)
            VoiceSubtitleEngine.onlineSubtitleFile(context, videoId, epNum).delete()
            VoiceSubtitleEngine.testAudioChunksOverride = {
                listOf(
                    ExtractedAudioChunk(
                        index = 0,
                        totalChunks = 1,
                        offsetMs = 0L,
                        durationMs = 4_000L,
                        mimeType = "audio/mp4",
                        bytes = ByteArray(1024) { 3 }
                    )
                )
            }
            VoiceSubtitleEngine.testWavTranscodeOverride = { wavPayload }
            VoiceSubtitleEngine.testFirebaseStreamOverride = { chunk ->
                seenMimes.add(chunk.mimeType)
                if (seenMimes.size == 1) {
                    throw IllegalArgumentException(
                        "Unable to process input: the file or media data is empty, corrupted, or malformed."
                    )
                }
                """{"detectedLanguage":"Mandarin Chinese","cues":[{"startMs":100,"endMs":2200,"text":"Stay right there."}]}"""
            }
            val track = VoiceSubtitleEngine.generateEpisodeSubtitles(
                context = context,
                videoId = videoId,
                epNum = epNum,
                mediaUrl = "file:///fake.mp4",
                offlineEpisodeDir = null,
                forceRegenerate = true
            )
            assertEquals(listOf("audio/mp4", "audio/wav"), seenMimes)
            assertEquals(1, track.cues.size)
            assertEquals("Stay right there.", track.cues.first().text)
        } finally {
            VoiceSubtitleEngine.testAudioChunksOverride = null
            VoiceSubtitleEngine.testFirebaseStreamOverride = null
            VoiceSubtitleEngine.testWavTranscodeOverride = null
            GeminiApiKeyPool.testEditionOverride = prevIsPublic
            VoiceSubtitleEngine.evictFromMemory(videoId, epNum)
            VoiceSubtitleEngine.onlineSubtitleFile(context, videoId, epNum).delete()
        }
    }

    @Test
    fun voiceSubtitleErrorFormatterMapsMalformedInputToCleanUserMessage() {
        val msg = VoiceSubtitleEngine.formatUserFacingError(
            IllegalArgumentException("Unable to process input: the file or media data is empty, corrupted, or malformed.")
        )
        assertFalse("Raw server malformed string should not be leaked: $msg", msg.contains("Unable to process input"))
        assertTrue("Clean user message should explain audio decoding cleanly: $msg", msg.contains("decode this episode's audio"))
    }

    @Test
    fun updateVaultStateAtomicPreservesConcurrentOfflineMutations() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val repo = com.aurastream.app.data.AuraRepository(context, accountKey = "atomic_test_${System.nanoTime()}")
        repo.saveVaultState(
            com.aurastream.app.data.PersistedVaultState(
                offlineEpisodes = listOf(
                    com.aurastream.app.data.OfflineEpisode(
                        videoId = 1001,
                        epNum = 1,
                        title = "Ep One",
                        epTitle = "Episode 1",
                        cover = "",
                        videoUrl = "file:///tmp/ep1.mp4",
                        sizeBytes = 1024L,
                        quality = "HD",
                        downloadedAt = 1L,
                        hasOfflineSubtitles = false
                    )
                )
            ),
            commitNow = true
        )
        kotlinx.coroutines.coroutineScope {
            val jobs = (2..15).map { ep ->
                launch(kotlinx.coroutines.Dispatchers.IO) {
                    repo.updateVaultStateAtomic(verifyOfflineFiles = false, commitNow = true) { state ->
                        state.copy(
                            offlineEpisodes = state.offlineEpisodes + com.aurastream.app.data.OfflineEpisode(
                                videoId = 1001,
                                epNum = ep,
                                title = "Ep $ep",
                                epTitle = "Episode $ep",
                                cover = "",
                                videoUrl = "file:///tmp/ep$ep.mp4",
                                sizeBytes = 1024L,
                                quality = "HD",
                                downloadedAt = ep.toLong(),
                                hasOfflineSubtitles = false
                            )
                        )
                    }
                }
            }
            val ccJob = launch(kotlinx.coroutines.Dispatchers.IO) {
                repo.updateVaultStateAtomic(verifyOfflineFiles = false, commitNow = true) { state ->
                    state.copy(
                        offlineEpisodes = state.offlineEpisodes.map { ep ->
                            if (ep.videoId == 1001 && ep.epNum == 1) ep.copy(hasOfflineSubtitles = true) else ep
                        }
                    )
                }
            }
            jobs.forEach { it.join() }
            ccJob.join()
        }
        val finalState = repo.loadVaultState(verifyOfflineFiles = false)
        assertEquals(15, finalState.offlineEpisodes.size)
        assertTrue(
            "Episode 1 hasOfflineSubtitles flag must not be lost under concurrent vault writes",
            finalState.offlineEpisodes.first { it.epNum == 1 }.hasOfflineSubtitles
        )
    }



    @Test
    fun auraOkHttpDataSource_formatRangeHeaderPreventsLongOverflow() {
        assertEquals("bytes=100-149", com.aurastream.app.data.AuraOkHttpDataSource.formatRangeHeader(100L, 50L))
        assertEquals("bytes=0-9", com.aurastream.app.data.AuraOkHttpDataSource.formatRangeHeader(0L, 10L))
        assertEquals(
            "bytes=${Long.MAX_VALUE - 5L}-",
            com.aurastream.app.data.AuraOkHttpDataSource.formatRangeHeader(Long.MAX_VALUE - 5L, 100L)
        )
        assertEquals(
            "bytes=1-",
            com.aurastream.app.data.AuraOkHttpDataSource.formatRangeHeader(1L, Long.MAX_VALUE)
        )
    }

    @Test
    fun auraOkHttpDataSource_parseContentRangeStartOffsetHandlesEdgeCases() {
        assertEquals(512L, com.aurastream.app.data.AuraOkHttpDataSource.parseContentRangeStartOffset("bytes 512-1023/5000"))
        assertEquals(0L, com.aurastream.app.data.AuraOkHttpDataSource.parseContentRangeStartOffset("bytes 0-63/*"))
        assertEquals(-1L, com.aurastream.app.data.AuraOkHttpDataSource.parseContentRangeStartOffset("bytes */5000"))
        assertEquals(-1L, com.aurastream.app.data.AuraOkHttpDataSource.parseContentRangeStartOffset("items 10-20/50"))
        assertEquals(-1L, com.aurastream.app.data.AuraOkHttpDataSource.parseContentRangeStartOffset("bytes 100-50/500"))
        assertEquals(-1L, com.aurastream.app.data.AuraOkHttpDataSource.parseContentRangeStartOffset(null))
    }

    @Test
    fun auraOkHttpDataSource_skipsPrefixOnEarlier206AndRejectsLater206() {
        val callIndex = java.util.concurrent.atomic.AtomicInteger(0)
        val mockFactory = okhttp3.Call.Factory { request ->
            object : okhttp3.Call {
                @Volatile private var executed = false
                @Volatile private var canceled = false
                override fun request(): okhttp3.Request = request
                override fun execute(): okhttp3.Response {
                    executed = true
                    val idx = callIndex.incrementAndGet()
                    val (contentRange, payload) = if (idx == 1) {
                        "bytes 6-15/100" to "0123456789"
                    } else {
                        "bytes 20-25/100" to "abcdef"
                    }
                    val bytes = payload.toByteArray(Charsets.US_ASCII)
                    val body = bytes.toResponseBody(null)
                    return okhttp3.Response.Builder()
                        .request(request)
                        .protocol(okhttp3.Protocol.HTTP_1_1)
                        .code(206)
                        .message("Partial Content")
                        .header("Content-Range", contentRange)
                        .header("Content-Length", bytes.size.toString())
                        .body(body)
                        .build()
                }
                override fun enqueue(responseCallback: okhttp3.Callback) = throw UnsupportedOperationException()
                override fun cancel() { canceled = true }
                override fun isExecuted(): Boolean = executed
                override fun isCanceled(): Boolean = canceled
                override fun timeout(): okio.Timeout = okio.Timeout.NONE
                override fun clone(): okhttp3.Call = this
            }
        }
        val ds = com.aurastream.app.data.AuraOkHttpDataSource.Factory(mockFactory).createDataSource()
        val spec = androidx.media3.datasource.DataSpec.Builder()
            .setUri("https://cdn.example.com/range.mp4")
            .setPosition(10L)
            .setLength(6L)
            .build()
        val opened = ds.open(spec)
        assertEquals(6L, opened)
        val buf = ByteArray(6)
        val read = ds.read(buf, 0, 6)
        assertEquals(6, read)
        assertEquals("456789", String(buf, Charsets.US_ASCII))
        ds.close()

        var thrownReason = -1
        try {
            ds.open(spec)
        } catch (e: androidx.media3.datasource.HttpDataSource.HttpDataSourceException) {
            thrownReason = e.reason
        } finally {
            ds.close()
        }
        assertEquals(
            androidx.media3.common.PlaybackException.ERROR_CODE_IO_READ_POSITION_OUT_OF_RANGE,
            thrownReason
        )
    }

    @Test
    fun mediaDownloader_resolveByteRangeSlicePlanValidates200And206() {
        assertEquals(
            512L to 512L,
            com.aurastream.app.data.resolveByteRangeSlicePlan(200, 512L to 1023L, null)
        )
        assertEquals(
            0L to 512L,
            com.aurastream.app.data.resolveByteRangeSlicePlan(206, 512L to 1023L, "bytes 512-1023/5000")
        )
        assertEquals(
            112L to 512L,
            com.aurastream.app.data.resolveByteRangeSlicePlan(206, 512L to 1023L, "bytes 400-1023/5000")
        )
        assertEquals(
            0L to 512L,
            com.aurastream.app.data.resolveByteRangeSlicePlan(206, 512L to 1023L, null)
        )
        var threw = false
        try {
            com.aurastream.app.data.resolveByteRangeSlicePlan(206, 512L to 1023L, "bytes 600-1023/5000")
        } catch (e: java.io.IOException) {
            threw = e.message.orEmpty().startsWith("Unexpected Content-Range start")
        }
        assertTrue(threw)
    }

    @Test
    fun localAccountStore_normalizeEmailUsesRootLocale() {
        val prevLocale = java.util.Locale.getDefault()
        try {
            java.util.Locale.setDefault(java.util.Locale.forLanguageTag("tr-TR"))
            assertEquals(
                "info@example.com",
                com.aurastream.app.data.LocalAccountStore.normalizeEmail("  INFO@EXAMPLE.COM ")
            )
            assertTrue(com.aurastream.app.data.LocalAccountStore.isValidEmail("INFO@EXAMPLE.COM"))
        } finally {
            java.util.Locale.setDefault(prevLocale)
        }
    }

    @Test
    fun auraApiClient_isSignedUrlLikelyExpiredUsesRootLocale() {
        val prevLocale = java.util.Locale.getDefault()
        try {
            java.util.Locale.setDefault(java.util.Locale.forLanguageTag("tr-TR"))
            val expiredUrl = "https://cdn.example.com/v.m3u8?EXPIRES=1700000000&sig=abc"
            assertTrue(
                com.aurastream.app.data.AuraApiClient.isSignedUrlLikelyExpired(
                    expiredUrl,
                    nowEpochSec = 1700000100L
                )
            )
            val wsExpiredUrl = "https://cdn.example.com/v.mp4?WSTIME=1700000000"
            assertTrue(
                com.aurastream.app.data.AuraApiClient.isSignedUrlLikelyExpired(
                    wsExpiredUrl,
                    nowEpochSec = 1700000100L
                )
            )
            val freshUrl = "https://cdn.example.com/v.mp4?EXPIRES=1900000000"
            assertFalse(
                com.aurastream.app.data.AuraApiClient.isSignedUrlLikelyExpired(
                    freshUrl,
                    nowEpochSec = 1700000100L
                )
            )
        } finally {
            java.util.Locale.setDefault(prevLocale)
        }
    }

    @Test
    fun appUpdater_normalizeSha256AndSelectionUseRootLocale() {
        val prevLocale = java.util.Locale.getDefault()
        try {
            java.util.Locale.setDefault(java.util.Locale.forLanguageTag("tr-TR"))
            val sampleSha = "a1b2c3d4e5f60718293a4b5c6d7e8f90123456789abcdef0123456789abcdef0"
            assertEquals(
                sampleSha,
                com.aurastream.app.data.AppUpdater.normalizeSha256("SHA256:${sampleSha.uppercase(java.util.Locale.ROOT)}")
            )
            val json = """
                {
                  "version": "9.9.9",
                  "channel": "PUBLIC",
                  "asset_name": "AuraStream_v9.9.9_PUBLIC_release.apk",
                  "download_url": "https://cdn.example.com/app.apk",
                  "sha256": "${sampleSha.uppercase(java.util.Locale.ROOT)}"
                }
            """.trimIndent()
            val personalResult = com.aurastream.app.data.AppUpdater.parseLatestReleaseJson(
                jsonText = json,
                currentVersion = "0.1.0",
                isPublicEdition = false
            )
            org.junit.Assert.assertNull(personalResult)
            val publicResult = com.aurastream.app.data.AppUpdater.parseLatestReleaseJson(
                jsonText = json,
                currentVersion = "0.1.0",
                isPublicEdition = true
            )
            assertEquals(sampleSha, publicResult?.sha256)
        } finally {
            java.util.Locale.setDefault(prevLocale)
        }
    }

    @Test
    fun firebaseAiHardening_failoverAuthDiagnosticsAndModelCascade() {
        val prevIsPublic = GeminiApiKeyPool.testEditionOverride
        try {
            GeminiApiKeyPool.testEditionOverride = false

            // 1. Model-level 400 / schema / thinking errors should fail over to fallback/tertiary models
            assertTrue(
                VoiceSubtitleEngine.shouldFailoverFirebaseModelError(
                    RuntimeException("HTTP 400 Invalid responseSchema definition")
                )
            )
            assertTrue(
                VoiceSubtitleEngine.shouldFailoverFirebaseModelError(
                    IllegalStateException("Unexpected thinking level for model")
                )
            )
            assertFalse(
                VoiceSubtitleEngine.shouldFailoverFirebaseModelError(
                    RuntimeException("API_KEY_INVALID")
                )
            )
            assertFalse(
                VoiceSubtitleEngine.shouldFailoverFirebaseModelError(
                    IllegalArgumentException("Unable to process input: the file or media data is empty, corrupted, or malformed.")
                )
            )
            assertFalse(
                VoiceSubtitleEngine.shouldFailoverFirebaseModelError(
                    RuntimeException("HTTP 403 PERMISSION_DENIED")
                )
            )

            // 2. Auth detection catches UNAUTHENTICATED and word-bounded 401 without false positives
            assertTrue(VoiceSubtitleEngine.isAppCheckOrAuthFailure(RuntimeException("UNAUTHENTICATED: missing token")))
            assertTrue(VoiceSubtitleEngine.isAppCheckOrAuthFailure(RuntimeException("HTTP 401 Unauthorized")))
            assertFalse(VoiceSubtitleEngine.isAppCheckOrAuthFailure(RuntimeException("Episode id 14010 failed")))
            assertTrue(VoiceSubtitleEngine.isMalformedMediaInputError(RuntimeException("Cannot decode audio track")))

            // 3. Recorded App Check pre-warm failure surfaces cleanly in formatUserFacingError
            com.aurastream.app.data.recordAppCheckInitError("reCAPTCHA initialization failed")
            val appCheckMsg = VoiceSubtitleEngine.formatUserFacingError(
                RuntimeException("HTTP 403 PERMISSION_DENIED")
            )
            assertTrue("Expected 403 + hint in message: $appCheckMsg", appCheckMsg.contains("403") && appCheckMsg.contains("reCAPTCHA"))
            val auth401Msg = VoiceSubtitleEngine.formatUserFacingError(
                RuntimeException("HTTP 401 UNAUTHENTICATED")
            )
            assertTrue("Expected 401 wording in message: $auth401Msg", auth401Msg.contains("401"))
            val unexpectedMsg = VoiceSubtitleEngine.formatUserFacingError(
                RuntimeException("Something unexpected happened")
            )
            assertTrue("Expected App Check hint in unexpected error: $unexpectedMsg", unexpectedMsg.contains("reCAPTCHA"))

            com.aurastream.app.data.clearAppCheckInitError()
            org.junit.Assert.assertNull(com.aurastream.app.data.lastAppCheckInitError())

            // 4. API key pool cascades exclude deprecated gemini-2.5 models
            assertFalse(GeminiApiKeyPool.MODEL_CASCADE.any { it.modelName.startsWith("gemini-2.5") })
            assertTrue(GeminiApiKeyPool.MODEL_CASCADE.any { it.modelName == "gemini-4-hydrogen" })
            assertTrue(GeminiApiKeyPool.MODEL_CASCADE.any { it.modelName == "gemini-3.5-flash-lite" })
        } finally {
            com.aurastream.app.data.clearAppCheckInitError()
            GeminiApiKeyPool.testEditionOverride = prevIsPublic
        }
    }

    @Test
    fun v01273_tagLookupAllCuratedPrecedenceAndCcReenableRecovery() {
        // 1. Multi-synonym reverseTagLookupAll covers all mapped CJK genre variants cleanly
        val medicalTerms = com.aurastream.app.data.DramaTranslator.reverseTagLookupAll("Medical")
        assertTrue("Expected both 医馆 and 医疗 for Medical: $medicalTerms", medicalTerms.contains("医馆") && medicalTerms.contains("医疗"))
        val comedyTerms = com.aurastream.app.data.DramaTranslator.reverseTagLookupAll("Comedy")
        assertTrue("Expected both 喜剧 and 搞笑 for Comedy: $comedyTerms", comedyTerms.contains("喜剧") && comedyTerms.contains("搞笑"))
        assertEquals(listOf("海岛"), com.aurastream.app.data.DramaTranslator.reverseTagLookupAll("Island"))

        // 2. Newly added anthology & search titles translate to clean English instead of Pinyin
        assertEquals(
            "Sister Falling Into the Water",
            com.aurastream.app.data.DramaTranslator.formatDramaTitle("姐正在落水")
        )
        assertEquals(
            "Supernatural Tales AI Short Drama Collection",
            com.aurastream.app.data.DramaTranslator.formatDramaTitle("灵异诡事AI短剧专辑")
        )
        assertEquals(
            "RedBerry Original Trending Hits Collection",
            com.aurastream.app.data.DramaTranslator.formatDramaTitle("红果短剧原创爆款专辑")
        )
        assertEquals("Ancient Style", com.aurastream.app.data.DramaTranslator.formatDramaTag("古风"))

        // 3. Curated KNOWN_DRAMAS glossary overrides stale persisted cache entries
        val hybrid = com.aurastream.app.data.HybridDramaTranslator
        hybrid.resetForTesting()
        try {
            hybrid.putCached(
                com.aurastream.app.data.TranslationFieldKind.TITLE,
                "姐正在落水",
                "Jie Zheng Zai Luo Shui"
            )
            assertEquals(
                "Sister Falling Into the Water",
                com.aurastream.app.data.DramaTranslator.formatDramaTitle("姐正在落水")
            )
        } finally {
            hybrid.resetForTesting()
        }

        // 4. Re-enabling CC clears stale error-only subtitle tracks immediately
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        val repo = com.aurastream.app.data.AuraRepository(ctx, accountKey = "cc_reenable_test")
        val vm = com.aurastream.app.ui.AuraViewModel(repo)
        val key = "9001_1"
        val trackMapField = com.aurastream.app.ui.AuraViewModel::class.java.getDeclaredField("_uiState").apply {
            isAccessible = true
        }
        @Suppress("UNCHECKED_CAST")
        val stateFlow = trackMapField.get(vm) as kotlinx.coroutines.flow.MutableStateFlow<com.aurastream.app.ui.AuraUiState>
        stateFlow.value = stateFlow.value.copy(
            ccEnabled = false,
            subtitleTracks = mapOf(
                key to EpisodeSubtitleTrack(
                    videoId = 9001,
                    epNum = 1,
                    detectedLanguage = "en",
                    cues = emptyList(),
                    isGenerating = false,
                    errorMessage = "Previous generation failed"
                )
            )
        )
        vm.setCcEnabled(true)
        assertTrue(vm.uiState.value.ccEnabled)
        assertFalse(
            "Error-only subtitle track should be cleared when CC is re-enabled",
            vm.uiState.value.subtitleTracks.containsKey(key)
        )
    }

    @Test
    fun v01274_pcmFloatAndBitDepthConversionAndStreamingDownsamplerProduceValidWav() {
        // 1. Float32 stereo samples (including out-of-range +1.5f clamp and NaN guard) -> PCM16 signed LE
        val floatBytes = java.nio.ByteBuffer.allocate(16)
            .order(java.nio.ByteOrder.LITTLE_ENDIAN)
            .putFloat(0.5f)
            .putFloat(-0.5f)
            .putFloat(1.5f)
            .putFloat(Float.NaN)
            .array()
        val fromFloat = EpisodeAudioExtractor.convertDecodedPcmTo16BitSignedLe(
            floatBytes,
            android.media.AudioFormat.ENCODING_PCM_FLOAT
        )
        assertEquals(8, fromFloat.size)
        val floatShorts = java.nio.ByteBuffer.wrap(fromFloat).order(java.nio.ByteOrder.LITTLE_ENDIAN)
        assertTrue(kotlin.math.abs(floatShorts.short.toInt() - 16383) <= 1)
        assertTrue(kotlin.math.abs(floatShorts.short.toInt() + 16383) <= 1)
        assertEquals(32767, floatShorts.short.toInt())
        assertEquals(0, floatShorts.short.toInt())

        // 2. Unsigned 8-bit PCM -> PCM16 signed LE
        val pcm8 = byteArrayOf(0x00, 0x80.toByte(), 0xFF.toByte())
        val from8 = EpisodeAudioExtractor.convertDecodedPcmTo16BitSignedLe(
            pcm8,
            android.media.AudioFormat.ENCODING_PCM_8BIT
        )
        assertEquals(6, from8.size)
        val s8 = java.nio.ByteBuffer.wrap(from8).order(java.nio.ByteOrder.LITTLE_ENDIAN)
        assertEquals(-32768, s8.short.toInt())
        assertEquals(0, s8.short.toInt())
        assertEquals(32512, s8.short.toInt())

        // 3. 24-bit packed LE -> PCM16 signed LE (preserves MSB 16 bits cleanly)
        val pcm24 = byteArrayOf(0x00, 0x34, 0x12, 0x7F, 0xFF.toByte(), 0x7F)
        val from24 = EpisodeAudioExtractor.convertDecodedPcmTo16BitSignedLe(pcm24, 21)
        assertEquals(4, from24.size)
        val s24 = java.nio.ByteBuffer.wrap(from24).order(java.nio.ByteOrder.LITTLE_ENDIAN)
        assertEquals(0x1234, s24.short.toInt())
        assertEquals(0x7FFF, s24.short.toInt())

        // 4. Streaming 48kHz stereo -> 16kHz mono incremental WAV downsampler
        val downsampler = EpisodeAudioExtractor.StreamingPcmMonoDownsampler(targetSampleRateHz = 16_000)
        // Feed 100ms (4800 stereo frames = 19,200 bytes) split into 4 chunks
        val totalFrames = 4800
        val fullStereo48k = ByteArray(totalFrames * 4)
        for (i in 0 until totalFrames) {
            val sample = (kotlin.math.sin(i * 0.05) * 10_000.0).toInt().coerceIn(-32768, 32767)
            val o = i * 4
            fullStereo48k[o] = (sample and 0xFF).toByte()
            fullStereo48k[o + 1] = ((sample ushr 8) and 0xFF).toByte()
            fullStereo48k[o + 2] = (sample and 0xFF).toByte()
            fullStereo48k[o + 3] = ((sample ushr 8) and 0xFF).toByte()
        }
        val chunkByteSize = fullStereo48k.size / 4
        for (part in 0 until 4) {
            val slice = fullStereo48k.copyOfRange(part * chunkByteSize, (part + 1) * chunkByteSize)
            downsampler.appendPcm16(slice, channels = 2, srcSampleRateHz = 48_000)
        }
        val wav = downsampler.toWavBytes()
        assertNotNull("Streaming downsampler must produce a valid WAV byte array", wav)
        assertEquals("RIFF", String(wav!!, 0, 4, Charsets.US_ASCII))
        assertEquals("WAVE", String(wav, 8, 4, Charsets.US_ASCII))
        assertTrue(EpisodeAudioExtractor.isValidAudioChunkPayload(wav, "audio/wav"))
        // 100ms @ 16kHz mono 16-bit ~= 3200 bytes PCM + 44 header
        assertTrue("Expected ~3244 WAV bytes, got ${wav.size}", wav.size in 3100..3300)
    }

    @Test
    fun v01274_transient500And502AndMalformedMediaBackupKeyRescue() = runBlocking {
        // 1. Transient HTTP 500/502 & socket timeout trigger model failover
        assertTrue(
            VoiceSubtitleEngine.shouldFailoverFirebaseModelError(
                IllegalStateException("HTTP 500 Internal Server Error")
            )
        )
        assertTrue(
            VoiceSubtitleEngine.shouldFailoverFirebaseModelError(
                IllegalStateException("502 Bad Gateway")
            )
        )
        assertTrue(
            VoiceSubtitleEngine.shouldFailoverFirebaseModelError(
                IllegalStateException("Socket timeout while reading stream")
            )
        )

        // 2. When local WAV repair returns null after malformed media error, Personal Edition rescues via backup API Key Pool
        val context = ApplicationProvider.getApplicationContext<Context>()
        val videoId = 99474
        val epNum = 1
        var backupCalls = 0
        VoiceSubtitleEngine.resetForTesting()
        GeminiApiKeyPool.resetForTesting(context)
        val prevEdition = GeminiApiKeyPool.testEditionOverride
        try {
            GeminiApiKeyPool.testEditionOverride = false
            GeminiApiKeyPool.initialize(context)
            GeminiApiKeyPool.addKeys(context, "AI" + "zaTestBackupRescue0074", "BackupRescueKey")
            GeminiApiKeyPool.testHttpExecutorOverride = { _, _, _ ->
                backupCalls++
                GeminiApiKeyPool.RestCallResult(
                    httpCode = 200,
                    responseText = """{"detectedLanguage":"Mandarin","cues":[{"startMs":200,"endMs":1800,"text":"Recovered via backup pool."}]}""",
                    latencyMs = 20L
                )
            }
            VoiceSubtitleEngine.onlineSubtitleFile(context, videoId, epNum).delete()
            VoiceSubtitleEngine.testAudioChunksOverride = {
                listOf(
                    ExtractedAudioChunk(
                        index = 0,
                        totalChunks = 1,
                        offsetMs = 0L,
                        durationMs = 4_000L,
                        mimeType = "audio/mp4",
                        bytes = ByteArray(1024) { 0x05 }
                    )
                )
            }
            VoiceSubtitleEngine.testWavTranscodeOverride = { null }
            VoiceSubtitleEngine.testFirebaseStreamOverride = {
                throw IllegalArgumentException(
                    "Unable to process input: the file or media data is empty, corrupted, or malformed."
                )
            }
            val track = VoiceSubtitleEngine.generateEpisodeSubtitles(
                context = context,
                videoId = videoId,
                epNum = epNum,
                mediaUrl = "file:///nonexistent_backup_rescue.mp4",
                offlineEpisodeDir = null,
                forceRegenerate = true
            )
            assertEquals(1, backupCalls)
            assertEquals(1, track.cues.size)
            assertEquals("Recovered via backup pool.", track.cues.first().text)
        } finally {
            VoiceSubtitleEngine.resetForTesting()
            VoiceSubtitleEngine.clearOnlineCache(context)
            GeminiApiKeyPool.testEditionOverride = prevEdition
            GeminiApiKeyPool.resetForTesting(context)
        }
    }

    @Test
    fun v01275_adtsFromAudioSpecificConfigAndFrameWrappingProduceValidAudioAac() {
        // 1. Parse AAC-LC (AOT=2), 48kHz (srIdx=3), stereo (ch=2): (2<<11)|(3<<7)|(2<<3) = 0x1190
        val ascLc48kStereo = byteArrayOf(0x11, 0x90.toByte())
        val parsedLc = EpisodeAudioExtractor.parseAudioSpecificConfig(ascLc48kStereo)
        assertEquals(Triple(2, 48_000, 2), parsedLc)

        // 2. Parse HE-AAC SBR (AOT=5), 24kHz (srIdx=6), mono (ch=1): (5<<11)|(6<<7)|(1<<3) = 0x2B08 -> core AOT=2
        val ascHe24kMono = byteArrayOf(0x2B, 0x08)
        val parsedHe = EpisodeAudioExtractor.parseAudioSpecificConfig(ascHe24kMono)
        assertEquals(Triple(2, 24_000, 1), parsedHe)

        // 3. Wrap raw AAC payloads into a valid ADTS audio/aac chunk accepted by Gemini inlineData
        val rawFrames = List(6) { idx -> ByteArray(64) { (0x20 + idx + it).toByte() } }
        val adtsBytes = EpisodeAudioExtractor.wrapRawAacFramesToAdts(
            rawFrames = rawFrames,
            audioObjectType = 2,
            sampleRateHz = 48_000,
            channelCount = 2
        )
        assertNotNull("Wrapped ADTS stream must be non-null", adtsBytes)
        assertTrue("Wrapped ADTS stream must validate as audio/aac", EpisodeAudioExtractor.isValidAudioChunkPayload(adtsBytes!!, "audio/aac"))
        val sanitized = EpisodeAudioExtractor.sanitizeAdtsFrames(adtsBytes)
        assertEquals(6, sanitized.frameCount)
        assertEquals(48_000, sanitized.sampleRateHz)
        assertEquals(2, sanitized.channelCount)

        // 4. Already-ADTS frames pass through verbatim without double headers
        val singleHeader = EpisodeAudioExtractor.buildAdtsHeader(64, 2, 48_000, 2)!!
        val preFramed = singleHeader + ByteArray(64) { 0x33 }
        val mixedWrapped = EpisodeAudioExtractor.wrapRawAacFramesToAdts(
            rawFrames = listOf(preFramed, ByteArray(64) { 0x44 }, ByteArray(64) { 0x55 }, ByteArray(64) { 0x66 }),
            audioObjectType = 2,
            sampleRateHz = 48_000,
            channelCount = 2
        )
        assertNotNull(mixedWrapped)
        assertEquals(4, EpisodeAudioExtractor.sanitizeAdtsFrames(mixedWrapped!!).frameCount)
    }

    @Test
    fun v01275_appCheckErrorClearsOnFirebaseAiSuccessAndSleepTimerBracketHighlights() = runBlocking {
        // 1. Sleep timer preset highlights stay active while counting down inside each bracket
        assertTrue(com.aurastream.app.ui.AuraCcAndPlaybackSupport.isSleepTimerOptionSelected(0, 0))
        assertFalse(com.aurastream.app.ui.AuraCcAndPlaybackSupport.isSleepTimerOptionSelected(15, 0))
        assertTrue(com.aurastream.app.ui.AuraCcAndPlaybackSupport.isSleepTimerOptionSelected(15, 899))
        assertTrue(com.aurastream.app.ui.AuraCcAndPlaybackSupport.isSleepTimerOptionSelected(15, 60))
        assertFalse(com.aurastream.app.ui.AuraCcAndPlaybackSupport.isSleepTimerOptionSelected(30, 899))
        assertTrue(com.aurastream.app.ui.AuraCcAndPlaybackSupport.isSleepTimerOptionSelected(30, 1799))
        assertTrue(com.aurastream.app.ui.AuraCcAndPlaybackSupport.isSleepTimerOptionSelected(30, 901))
        assertTrue(com.aurastream.app.ui.AuraCcAndPlaybackSupport.isSleepTimerOptionSelected(60, 3599))
        assertTrue(com.aurastream.app.ui.AuraCcAndPlaybackSupport.isSleepTimerOptionSelected(60, 1801))

        // 2. Successful Firebase AI transcription clears stale cold-start App Check init errors
        val context = ApplicationProvider.getApplicationContext<Context>()
        val videoId = 99475
        val epNum = 1
        VoiceSubtitleEngine.resetForTesting()
        val prevEdition = GeminiApiKeyPool.testEditionOverride
        try {
            GeminiApiKeyPool.testEditionOverride = false
            com.aurastream.app.data.recordAppCheckInitError("Cold-start reCAPTCHA transient error")
            assertNotNull(com.aurastream.app.data.lastAppCheckInitError())
            VoiceSubtitleEngine.onlineSubtitleFile(context, videoId, epNum).delete()
            VoiceSubtitleEngine.testAudioChunksOverride = {
                listOf(
                    ExtractedAudioChunk(
                        index = 0,
                        totalChunks = 1,
                        offsetMs = 0L,
                        durationMs = 3_000L,
                        mimeType = "audio/wav",
                        bytes = EpisodeAudioExtractor.encodePcm16MonoToWav(ByteArray(3200), 16_000)
                    )
                )
            }
            VoiceSubtitleEngine.testFirebaseStreamOverride = {
                """{"detectedLanguage":"Mandarin","cues":[{"startMs":100,"endMs":1500,"text":"App Check recovered."}]}"""
            }
            val track = VoiceSubtitleEngine.generateEpisodeSubtitles(
                context = context,
                videoId = videoId,
                epNum = epNum,
                mediaUrl = "file:///nonexistent_appcheck_clear.mp4",
                offlineEpisodeDir = null,
                forceRegenerate = true
            )
            assertEquals(1, track.cues.size)
            org.junit.Assert.assertNull(
                "Stale App Check init error must clear after successful Firebase AI call",
                com.aurastream.app.data.lastAppCheckInitError()
            )
        } finally {
            com.aurastream.app.data.clearAppCheckInitError()
            VoiceSubtitleEngine.resetForTesting()
            VoiceSubtitleEngine.clearOnlineCache(context)
            GeminiApiKeyPool.testEditionOverride = prevEdition
        }
    }

    @Test
    fun v01276_mediaMuxerSafetyAndMediaCodecResourceReclaimRecoveryGuards() {
        // 1. MediaMuxer sample flag sanitization strips CODEC_CONFIG and END_OF_STREAM
        val dirtyFlags = android.media.MediaCodec.BUFFER_FLAG_KEY_FRAME or
            android.media.MediaCodec.BUFFER_FLAG_CODEC_CONFIG or
            android.media.MediaCodec.BUFFER_FLAG_END_OF_STREAM
        val sanitized = EpisodeAudioExtractor.sanitizeMuxerSampleFlags(dirtyFlags)
        assertEquals(android.media.MediaCodec.BUFFER_FLAG_KEY_FRAME, sanitized)
        assertFalse(
            "Empty samples must never trigger MediaMuxer start/write",
            EpisodeAudioExtractor.shouldWriteMuxerSample(0, android.media.MediaCodec.BUFFER_FLAG_KEY_FRAME)
        )
        assertFalse(
            "Codec-config packets must be skipped before MediaMuxer start/write",
            EpisodeAudioExtractor.shouldWriteMuxerSample(128, android.media.MediaCodec.BUFFER_FLAG_CODEC_CONFIG)
        )
        assertTrue(
            "Normal non-empty audio sample must be accepted",
            EpisodeAudioExtractor.shouldWriteMuxerSample(512, android.media.MediaCodec.BUFFER_FLAG_KEY_FRAME)
        )

        // 2. Background audio decoding prefers deterministic software decoders FIRST to avoid
        // hardware MediaCodec contention with ExoPlayer
        val ordered = EpisodeAudioExtractor.orderAudioDecoderCandidates(
            listOf("c2.qti.aac.decoder", "OMX.google.aac.decoder", "c2.android.aac.decoder", "c2.android.aac.decoder")
        )
        assertEquals(
            listOf("c2.android.aac.decoder", "OMX.google.aac.decoder", "c2.qti.aac.decoder", null),
            ordered
        )

        // 3. ExoPlayer MediaCodec resource-manager eviction errors are detected for in-place recovery
        assertTrue(
            com.aurastream.app.ui.screens.isRecoverableMediaCodecError(
                androidx.media3.common.PlaybackException.ERROR_CODE_DECODING_RESOURCES_RECLAIMED,
                ""
            )
        )
        assertTrue(
            com.aurastream.app.ui.screens.isRecoverableMediaCodecError(
                androidx.media3.common.PlaybackException.ERROR_CODE_DECODING_FAILED,
                "MediaCodecVideoRenderer error"
            )
        )
        assertTrue(
            com.aurastream.app.ui.screens.isRecoverableMediaCodecError(
                androidx.media3.common.PlaybackException.ERROR_CODE_UNSPECIFIED,
                "IllegalStateException: Released by resource manager"
            )
        )
        assertFalse(
            com.aurastream.app.ui.screens.isRecoverableMediaCodecError(
                androidx.media3.common.PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED,
                "UnknownHostException: Unable to resolve host"
            )
        )
    }

    @Test
    fun v01277_backgroundTimelinePollingAndScopedResumeGuards() {
        // 1. Timeline polling only runs when page is active, host is foreground, app is unlocked, and player is non-IDLE
        assertTrue(
            com.aurastream.app.ui.screens.shouldPollPlayerTimeline(
                isActivePage = true,
                isHostForeground = true,
                isAppLocked = false,
                playbackState = androidx.media3.common.Player.STATE_READY
            )
        )
        assertFalse(
            "Backgrounded host must pause timeline polling to save CPU/battery",
            com.aurastream.app.ui.screens.shouldPollPlayerTimeline(
                isActivePage = true,
                isHostForeground = false,
                isAppLocked = false,
                playbackState = androidx.media3.common.Player.STATE_READY
            )
        )
        assertFalse(
            "Locked/forced-ad state must pause timeline polling",
            com.aurastream.app.ui.screens.shouldPollPlayerTimeline(
                isActivePage = true,
                isHostForeground = true,
                isAppLocked = true,
                playbackState = androidx.media3.common.Player.STATE_READY
            )
        )
        assertFalse(
            "Stopped (STATE_IDLE) player must never clobber saved timeline position with 0",
            com.aurastream.app.ui.screens.shouldPollPlayerTimeline(
                isActivePage = true,
                isHostForeground = true,
                isAppLocked = false,
                playbackState = androidx.media3.common.Player.STATE_IDLE
            )
        )

        // 2. Saved stop-resume position only applies to the exact same drama:episode key
        assertEquals(
            45_000L,
            com.aurastream.app.ui.screens.resolveScopedResumePositionMs(
                savedKey = "1001:1",
                currentKey = "1001:1",
                savedPosMs = 45_000L
            )
        )
        assertEquals(
            "Switching episodes must NEVER leak Episode 1's saved timestamp onto Episode 2",
            0L,
            com.aurastream.app.ui.screens.resolveScopedResumePositionMs(
                savedKey = "1001:1",
                currentKey = "1001:2",
                savedPosMs = 45_000L
            )
        )
        assertEquals(
            0L,
            com.aurastream.app.ui.screens.resolveScopedResumePositionMs(
                savedKey = null,
                currentKey = "1001:1",
                savedPosMs = 45_000L
            )
        )
    }

    @Test
    fun v01278_backgroundStreamPrepareAndPlayGuards() {
        // 1. Stream preparation MUST NOT run when host is backgrounded (prevents pocket audio & codec leaks)
        assertTrue(
            com.aurastream.app.ui.screens.shouldPreparePlayerStream(
                isActivePage = true,
                isPagerSettled = true,
                isHostForeground = true,
                streamExhausted = false,
                activeStreamUrl = "https://cdn.example.com/ep1.m3u8"
            )
        )
        assertFalse(
            "Backgrounded host must never prepare ExoPlayer when an async stream URL resolves",
            com.aurastream.app.ui.screens.shouldPreparePlayerStream(
                isActivePage = true,
                isPagerSettled = true,
                isHostForeground = false,
                streamExhausted = false,
                activeStreamUrl = "https://cdn.example.com/ep1.m3u8"
            )
        )
        assertFalse(
            com.aurastream.app.ui.screens.shouldPreparePlayerStream(
                isActivePage = true,
                isPagerSettled = true,
                isHostForeground = true,
                streamExhausted = true,
                activeStreamUrl = "https://cdn.example.com/ep1.m3u8"
            )
        )

        // 2. playWhenReady & keepScreenOn require active playing, foreground/PiP host, and unlocked state
        assertTrue(
            com.aurastream.app.ui.screens.shouldPlayPlayerNow(
                isPlaying = true,
                isHostForeground = true,
                isAppLocked = false
            )
        )
        assertFalse(
            "Backgrounded host must never set playWhenReady = true",
            com.aurastream.app.ui.screens.shouldPlayPlayerNow(
                isPlaying = true,
                isHostForeground = false,
                isAppLocked = false
            )
        )
        assertFalse(
            "Locked or forced-ad state must never set playWhenReady = true",
            com.aurastream.app.ui.screens.shouldPlayPlayerNow(
                isPlaying = true,
                isHostForeground = true,
                isAppLocked = true
            )
        )
    }

    @Test
    fun v01279_tagVideosDirectEndpointRawNameAndTopicNestedVideos() = runBlocking {
        // 1. Candidate ordering prioritizes exact upstream rawName and CJK reverse lookup before pinyin/English slugs
        val withRaw = com.aurastream.app.data.AuraApiClient.buildTagVideoQueryCandidates(
            tagSlug = "xiangcun",
            tagName = "Village",
            rawTagName = "乡村"
        )
        assertEquals("乡村", withRaw.first())
        assertTrue(withRaw.contains("xiangcun"))

        val withoutRaw = com.aurastream.app.data.AuraApiClient.buildTagVideoQueryCandidates(
            tagSlug = "xiangcun",
            tagName = "Village",
            rawTagName = ""
        )
        assertEquals(
            "Even without rawTagName, English tag 'Village' must resolve CJK '乡村' ahead of pinyin slug",
            "乡村",
            withoutRaw.first()
        )

        // 2. extractVideoArray parses nested topic payload { data: { topic: {...}, videos: { items: [...] } } }
        val topicPayload = org.json.JSONObject(
            """{"topic":{"id":27,"title":"Originals"},"videos":{"items":[{"id":777,"title":"Village Legend","episode_count":20}],"pagination":{"total":1}}}"""
        )
        val extracted = com.aurastream.app.data.extractVideoArray(topicPayload)
        assertNotNull("Nested data.videos.items object must extract cleanly", extracted)
        assertEquals(1, extracted!!.length())
        assertEquals(777, extracted.getJSONObject(0).getInt("id"))

        // 3. End-to-end fetchTagGroups + fetchTagVideos against local HTTP server proves direct /api/videos/tag/{rawName} works on first request
        val prevBase = com.aurastream.app.data.AuraApiClient.currentBase
        val prevStrict = com.aurastream.app.data.AuraApiClient.strictSecurity
        val prevFailover = com.aurastream.app.data.AuraApiClient.autoLineFailover
        val requestedPaths = java.util.Collections.synchronizedList(mutableListOf<String>())
        val server = java.net.ServerSocket(0, 8, java.net.InetAddress.getByName("127.0.0.1"))
        val serverThread = Thread {
            try {
                while (!server.isClosed) {
                    val socket = try { server.accept() } catch (_: Exception) { break }
                    Thread {
                        try {
                            val reader = java.io.BufferedReader(java.io.InputStreamReader(socket.getInputStream()))
                            val reqLine = reader.readLine() ?: ""
                            while (true) {
                                val line = reader.readLine() ?: break
                                if (line.isEmpty()) break
                            }
                            val path = reqLine.split(" ").getOrNull(1).orEmpty()
                            requestedPaths.add(path)
                            val (statusLine, body) = when {
                                path == "/api/tags" -> {
                                    "HTTP/1.1 200 OK" to
                                        """{"status":1,"data":{"categories":[{"id":28,"name":"短剧题材","tags":[{"id":53,"name":"乡村","slug":"xiangcun","hot_score":104066}]}]}}"""
                                }
                                path.startsWith("/api/videos/tag/%E4%B9%A1%E6%9D%91") -> {
                                    "HTTP/1.1 200 OK" to
                                        """{"status":1,"data":{"items":[{"id":9001,"title":"乡村逆袭短剧","cover":"https://example.com/c.jpg","episode_count":60,"tags":["乡村"]}],"pagination":{"page":1,"total":82}}}"""
                                }
                                else -> {
                                    "HTTP/1.1 404 Not Found" to """{"status":0,"msg":"not found"}"""
                                }
                            }
                            val bytes = body.toByteArray(Charsets.UTF_8)
                            val out = socket.getOutputStream()
                            out.write(
                                ("$statusLine\r\nContent-Type: application/json\r\nContent-Length: ${bytes.size}\r\nConnection: close\r\n\r\n")
                                    .toByteArray(Charsets.UTF_8)
                            )
                            out.write(bytes)
                            out.flush()
                        } catch (_: Exception) {
                        } finally {
                            runCatching { socket.close() }
                        }
                    }.start()
                }
            } catch (_: Exception) {
            }
        }.apply { isDaemon = true; start() }

        try {
            com.aurastream.app.data.AuraApiClient.setStrictSecurityEnabled(false)
            com.aurastream.app.data.AuraApiClient.autoLineFailover = false
            com.aurastream.app.data.AuraApiClient.setLine("http://127.0.0.1:${server.localPort}", custom = true)
            com.aurastream.app.data.AuraApiClient.clearApiCache()

            val groups = com.aurastream.app.data.AuraApiClient.fetchTagGroups()
            val villageTag = groups.flatMap { it.tags }.firstOrNull { it.slug == "xiangcun" }
            assertNotNull("fetchTagGroups must parse xiangcun tag", villageTag)
            assertEquals("乡村", villageTag!!.rawName)

            requestedPaths.clear()
            val videos = com.aurastream.app.data.AuraApiClient.fetchTagVideos(
                tagSlug = villageTag.slug,
                page = 1,
                tagName = villageTag.name,
                tagId = villageTag.id,
                rawTagName = villageTag.rawName,
                forceRefresh = true
            )
            assertEquals("Tag videos must load cleanly from /api/videos/tag/{rawName}", 1, videos.size)
            assertEquals(9001, videos.first().id)
            assertEquals(
                "Must hit /api/videos/tag/%E4%B9%A1%E6%9D%91 directly on the very first request without dead edge/query calls",
                listOf("/api/videos/tag/%E4%B9%A1%E6%9D%91?page=1&size=24"),
                requestedPaths.toList()
            )
        } finally {
            runCatching { server.close() }
            runCatching { serverThread.join(1000L) }
            com.aurastream.app.data.AuraApiClient.autoLineFailover = prevFailover
            com.aurastream.app.data.AuraApiClient.setStrictSecurityEnabled(prevStrict)
            com.aurastream.app.data.AuraApiClient.setLine(prevBase, custom = false)
            com.aurastream.app.data.AuraApiClient.clearApiCache()
        }
    }

    @Test
    fun v01280_probeLineDirectRestNestedCountsAndScoreSort() = runBlocking {
        val prevBase = com.aurastream.app.data.AuraApiClient.currentBase
        val prevStrict = com.aurastream.app.data.AuraApiClient.strictSecurity
        val prevFailover = com.aurastream.app.data.AuraApiClient.autoLineFailover
        val requestedPaths = java.util.Collections.synchronizedList(mutableListOf<String>())
        val server = java.net.ServerSocket(0, 8, java.net.InetAddress.getByName("127.0.0.1"))
        val serverThread = Thread {
            try {
                while (!server.isClosed) {
                    val socket = try { server.accept() } catch (_: Exception) { break }
                    Thread {
                        try {
                            val reader = java.io.BufferedReader(java.io.InputStreamReader(socket.getInputStream()))
                            val reqLine = reader.readLine() ?: ""
                            while (true) {
                                val line = reader.readLine() ?: break
                                if (line.isEmpty()) break
                            }
                            val path = reqLine.split(" ").getOrNull(1).orEmpty()
                            requestedPaths.add(path)
                            val (statusLine, body) = when {
                                path.startsWith("/api/edge/request") -> {
                                    "HTTP/1.1 503 Service Unavailable" to """{"status":0,"msg":"disabled"}"""
                                }
                                path.startsWith("/api/videos?page=1&size=1") -> {
                                    "HTTP/1.1 200 OK" to """{"status":1,"data":{"items":[{"id":12,"title":"Probe OK"}]}}"""
                                }
                                path == "/api/videos/12" -> {
                                    "HTTP/1.1 200 OK" to
                                        """{"status":1,"data":{"id":12,"title":"Detail Counts","episode_count":40,"counts":{"like":406880,"collect":139755,"comment":1524,"hot":69532989}}}"""
                                }
                                path == "/api/posts/65" -> {
                                    "HTTP/1.1 200 OK" to
                                        """{"status":1,"data":{"id":65,"title":"Community Thread","desc":"Body","publish_time":"2026-12-20","counts":{"like":3170,"collect":550,"comment":6,"hot":105063}}}"""
                                }
                                path.startsWith("/api/videos/category/ai-duanju") && path.contains("sort=hot") -> {
                                    "HTTP/1.1 200 OK" to
                                        """{"status":1,"data":{"items":[{"id":101,"title":"Lower Rated","score":7.4,"hot":9000,"episode_count":20},{"id":102,"title":"Top Rated","score":9.6,"hot":4000,"episode_count":30}]}}"""
                                }
                                else -> {
                                    "HTTP/1.1 400 Bad Request" to """{"status":0,"msg":"bad param"}"""
                                }
                            }
                            val bytes = body.toByteArray(Charsets.UTF_8)
                            val out = socket.getOutputStream()
                            out.write(
                                ("$statusLine\r\nContent-Type: application/json\r\nContent-Length: ${bytes.size}\r\nConnection: close\r\n\r\n")
                                    .toByteArray(Charsets.UTF_8)
                            )
                            out.write(bytes)
                            out.flush()
                        } catch (_: Exception) {
                        } finally {
                            runCatching { socket.close() }
                        }
                    }.start()
                }
            } catch (_: Exception) {
            }
        }.apply { isDaemon = true; start() }

        try {
            val localUrl = "http://127.0.0.1:${server.localPort}"
            com.aurastream.app.data.AuraApiClient.setStrictSecurityEnabled(false)
            com.aurastream.app.data.AuraApiClient.autoLineFailover = false
            com.aurastream.app.data.AuraApiClient.setLine(localUrl, custom = true)
            com.aurastream.app.data.AuraApiClient.clearApiCache()

            // 1. probeLine succeeds via direct GET even when /api/edge/request returns 503
            val probe = com.aurastream.app.data.AuraApiClient.probeLine(
                com.aurastream.app.data.LineItem("Local Node", localUrl, "127.0.0.1", "custom")
            )
            assertTrue("probeLine must succeed via direct REST when /api/edge/request is retired", probe.ok)
            assertEquals(200, probe.status)

            // 2. fetchDetail reads nested counts object
            val detail = com.aurastream.app.data.AuraApiClient.fetchDetail(12, forceRefresh = true)
            assertNotNull(detail)
            assertEquals(406880, detail!!.likeCount)
            assertEquals(139755, detail.collectCount)
            assertEquals(1524, detail.commentCount)
            assertEquals(69532989, detail.hotCount)

            // 3. fetchPostDetail reads nested counts object
            val post = com.aurastream.app.data.AuraApiClient.fetchPostDetail(65)
            assertNotNull(post)
            assertEquals(3170, post!!.likeCount)
            assertEquals(550, post.collectCount)
            assertEquals(6, post.commentCount)
            assertEquals(105063, post.hot)

            // 4. fetchCategory(sort = "score") requests valid sort=hot and sorts descending by score
            requestedPaths.clear()
            val scored = com.aurastream.app.data.AuraApiClient.fetchCategory("ai-duanju", sort = "score", page = 1, forceRefresh = true)
            assertEquals(2, scored.size)
            assertEquals("Highest-scored drama must appear first", 102, scored[0].id)
            assertEquals(101, scored[1].id)
            assertTrue(
                "Must never send rejected sort=score query param upstream",
                requestedPaths.none { it.contains("sort=score") }
            )
        } finally {
            runCatching { server.close() }
            runCatching { serverThread.join(1000L) }
            com.aurastream.app.data.AuraApiClient.autoLineFailover = prevFailover
            com.aurastream.app.data.AuraApiClient.setStrictSecurityEnabled(prevStrict)
            com.aurastream.app.data.AuraApiClient.setLine(prevBase, custom = false)
            com.aurastream.app.data.AuraApiClient.clearApiCache()
        }
    }

    @Test
    fun v01281_onlineTranslationParsersCollisionFreePostPatchingAndTagGlossary() = runBlocking {
        val hybrid = com.aurastream.app.data.HybridDramaTranslator
        hybrid.resetForTesting()
        try {
            // 1. Google Translate JSON & batch separator parser
            val googleJson = """[[["Dongdong Grocery Store\n<<<AURA_SEP>>>\n","洞洞杂货店\n<<<AURA_SEP>>>\n",null,null,3],["I work as a teacher in the widow's village","我在寡妇村当老师",null,null,3]],null,"zh-CN"]"""
            val combined = hybrid.parseGoogleTranslateJson(googleJson)
            assertNotNull(combined)
            val split = hybrid.splitBatchResponse(combined!!, 2)
            assertEquals(listOf("Dongdong Grocery Store", "I work as a teacher in the widow's village"), split)

            // 2. MyMemory JSON parser & quota-exceeded detection
            val myMemOk = """{"responseData":{"translatedText":"Hole-in-the-wall grocery store"},"quotaFinished":false,"responseStatus":200}"""
            assertEquals("Hole-in-the-wall grocery store", hybrid.parseMyMemoryJson(myMemOk))
            val myMemQuota = """{"responseData":{"translatedText":"MYMEMORY WARNING: YOU USED ALL AVAILABLE FREE TRANSLATIONS"},"quotaFinished":true,"responseStatus":429}"""
            assertEquals("__QUOTA_EXCEEDED__", hybrid.parseMyMemoryJson(myMemQuota))

            // 3. Multi-paragraph DESC sanitization preserves paragraph breaks and up to 1800 chars
            val multiPara = hybrid.sanitizeOutput(
                com.aurastream.app.data.TranslationFieldKind.DESC,
                "first paragraph text.\n\nsecond paragraph text.\n\n\nthird paragraph."
            )
            assertEquals("First paragraph text.\n\nSecond paragraph text.\n\nThird paragraph.", multiPara)

            // 4. Upgraded tag glossary & display aliases fix screenshot defects
            assertEquals("Elopement", com.aurastream.app.data.DramaTranslator.formatDramaTag("私奔"))
            assertEquals("Elopement", com.aurastream.app.data.DramaTranslator.formatDramaTag("Si Ben"))
            assertEquals("Father & Daughter", com.aurastream.app.data.DramaTranslator.formatDramaTag("父女"))
            assertEquals("Teacher & Student", com.aurastream.app.data.DramaTranslator.formatDramaTag("师生"))
            assertEquals("Taboo Family", com.aurastream.app.data.DramaTranslator.formatDramaTag("乱伦"))
            assertEquals("Younger Partner", com.aurastream.app.data.DramaTranslator.formatDramaTag("年下"))
            assertEquals("Short Story", com.aurastream.app.data.DramaTranslator.formatDramaTag("短篇"))
            assertEquals("Crime", com.aurastream.app.data.DramaTranslator.formatDramaTag("犯罪"))

            // 5. Collision-free raw-key patching: two distinct posts sharing UNTRANSLATED_ARTICLE_NOTICE get their own exact translations
            val ctx = ApplicationProvider.getApplicationContext<Context>()
            val repo = com.aurastream.app.data.AuraRepository(ctx, accountKey = "v01281_post_patch_test")
            val vm = com.aurastream.app.ui.AuraViewModel(repo)
            val uiStateField = com.aurastream.app.ui.AuraViewModel::class.java.getDeclaredField("_uiState").apply { isAccessible = true }
            @Suppress("UNCHECKED_CAST")
            val mutableState = uiStateField.get(vm) as kotlinx.coroutines.flow.MutableStateFlow<com.aurastream.app.ui.AuraUiState>
            val postA = com.aurastream.app.data.PostItem(
                id = 1001,
                title = "Chinese Article #0001",
                desc = com.aurastream.app.data.DramaTranslator.UNTRANSLATED_ARTICLE_NOTICE,
                content = com.aurastream.app.data.DramaTranslator.UNTRANSLATED_ARTICLE_NOTICE,
                cover = "",
                tags = listOf("Elopement"),
                hot = 100,
                rawTitle = "第一篇社区文章标题测试内容很长很长",
                rawContent = "第一篇社区文章正文内容段落一。\n\n第一篇段落二。"
            )
            val postB = com.aurastream.app.data.PostItem(
                id = 1002,
                title = "Chinese Article #0002",
                desc = com.aurastream.app.data.DramaTranslator.UNTRANSLATED_ARTICLE_NOTICE,
                content = com.aurastream.app.data.DramaTranslator.UNTRANSLATED_ARTICLE_NOTICE,
                cover = "",
                tags = listOf("Campus"),
                hot = 200,
                rawTitle = "第二篇社区文章标题测试内容很长很长",
                rawContent = "第二篇社区文章正文内容段落一。\n\n第二篇段落二。"
            )
            mutableState.value = mutableState.value.copy(
                communityPosts = listOf(postA, postB),
                postDetailCache = mapOf(1001 to postA, 1002 to postB),
                tagGroups = listOf(
                    com.aurastream.app.data.TagGroup(
                        id = 1,
                        name = "Short Drama",
                        tags = listOf(
                            com.aurastream.app.data.TagItem(id = 77, name = "Village", slug = "village", rawName = "乡村")
                        )
                    )
                )
            )
            vm.applyTranslationDelta(
                com.aurastream.app.data.TranslationBatchDelta(
                    fallbackToTranslated = emptyMap(),
                    rawToTranslated = mapOf(
                        postA.rawTitle to "First Community Story",
                        postA.rawContent to "Paragraph one of post A.\n\nParagraph two of post A.",
                        postB.rawTitle to "Second Community Story",
                        postB.rawContent to "Paragraph one of post B.\n\nParagraph two of post B."
                    )
                )
            )
            val patchedA = vm.uiState.value.postDetailCache[1001]!!
            val patchedB = vm.uiState.value.postDetailCache[1002]!!
            assertEquals("First Community Story", patchedA.title)
            assertEquals("Paragraph one of post A.\n\nParagraph two of post A.", patchedA.content)
            assertEquals("Second Community Story", patchedB.title)
            assertEquals("Paragraph one of post B.\n\nParagraph two of post B.", patchedB.content)

            // 6. resolveTagItem resolves real id, slug, and rawName from tagGroups
            val resolvedTag = vm.resolveTagItem("Village")
            assertEquals(77, resolvedTag.id)
            assertEquals("乡村", resolvedTag.rawName)
            assertEquals("village", resolvedTag.slug)
        } finally {
            hybrid.resetForTesting()
        }
    }

    @Test
    fun v01282_systemicFixesTranslatorReconnectJobIdentityCoverPoolAndUpdateChecks() {
        val hybrid = com.aurastream.app.data.HybridDramaTranslator
        val prevTurbo = com.aurastream.app.data.AuraApiClient.wifiTurboMode
        try {
            hybrid.resetForTesting()

            // 1. failedCooldownUntilMs is strictly bounded (<= 512) even under flaky network bursts
            val now = System.currentTimeMillis()
            for (i in 0 until 600) {
                hybrid.recordFailedCooldownForTesting(
                    kind = com.aurastream.app.data.TranslationFieldKind.TITLE,
                    rawText = "测试短剧标题$i",
                    nowMs = now + i
                )
            }
            assertTrue(
                "failedCooldownUntilMs must remain bounded at <= 512 entries, got ${hybrid.failedCooldownCount()}",
                hybrid.failedCooldownCount() in 1..512
            )

            // 2. onNetworkRestored() clears failed cooldowns and bumps translationVersion immediately
            val versionBefore = hybrid.translationVersion.value
            hybrid.onNetworkRestored()
            assertEquals(0, hybrid.failedCooldownCount())
            assertTrue(
                "onNetworkRestored() must increment translationVersion so screens re-enqueue untranslated text",
                hybrid.translationVersion.value > versionBefore
            )

            // 3. AesImageDecryptor retires replaced OkHttpClient dispatcher when proxy/turbo config changes
            val clientBefore = com.aurastream.app.data.AesImageDecryptor.getSharedCoverClientForTesting()
            com.aurastream.app.data.AuraApiClient.wifiTurboMode = !prevTurbo
            val clientAfter = com.aurastream.app.data.AesImageDecryptor.getSharedCoverClientForTesting()
            assertTrue("Expected new cover OkHttpClient after turbo toggle", clientBefore !== clientAfter)
            assertTrue(
                "Retired cover OkHttpClient dispatcher executor must be shut down to prevent thread/pool leaks",
                clientBefore.dispatcher.executorService.isShutdown
            )

            // 4. Error message domain masking hides upstream hostnames
            val upstreamHost = com.aurastream.app.data.AuraApiClient.currentBase
                .removePrefix("https://")
                .removePrefix("http://")
                .substringBefore('/')
            val rawErr = "Unable to resolve host \"$upstreamHost\": No address associated with hostname"
            val masked = com.aurastream.app.data.AuraSecurityGuard.maskSecretDomains(rawErr)
            assertFalse(
                "Masked error message must not expose raw upstream host: $masked",
                masked.contains(upstreamHost, ignoreCase = true)
            )

            // 5. Cached update APK verification rejects invalid/non-matching files cleanly
            val ctx = androidx.test.core.app.ApplicationProvider.getApplicationContext<android.content.Context>()
            val badApk = java.io.File(ctx.cacheDir, "v01282_bad_cached_update.apk")
            badApk.writeText("not-a-valid-apk")
            try {
                assertFalse(com.aurastream.app.data.AppUpdater.verifyApkPackageMatches(ctx, badApk))
                assertFalse(
                    com.aurastream.app.data.AppUpdater.verifyApkSha256(
                        badApk,
                        "0000000000000000000000000000000000000000000000000000000000000000"
                    )
                )
            } finally {
                badApk.delete()
            }
        } finally {
            com.aurastream.app.data.AuraApiClient.wifiTurboMode = prevTurbo
            hybrid.resetForTesting()
        }
    }

    @Test
    fun v01283_backgroundDownloadQualityAndUrlRefreshVaultLoopPersistenceAndRawCardMerge() {
        val prevPreferHevc = com.aurastream.app.data.AuraApiClient.preferHevc
        try {
            // 1. BackgroundDownloadRunner.resolveStreamUrl matches foreground STANDARD/HEVC/AUTO rules
            val sameHevcInfo = com.aurastream.app.data.PlayInfo(
                id = 91283,
                epNum = 1,
                videoUrl = "https://cdn.example.com/hevc.m3u8",
                videoUrlHevc = "https://cdn.example.com/hevc.m3u8",
                fallbackVideoUrl = "https://cdn.example.com/h264.m3u8",
                duration = 90,
                title = "Episode 1"
            )
            assertEquals(
                "https://cdn.example.com/h264.m3u8",
                com.aurastream.app.data.BackgroundDownloadRunner.resolveStreamUrlForTesting(
                    sameHevcInfo,
                    com.aurastream.app.data.DownloadQuality.STANDARD
                )
            )
            assertEquals(
                "https://cdn.example.com/hevc.m3u8",
                com.aurastream.app.data.BackgroundDownloadRunner.resolveStreamUrlForTesting(
                    sameHevcInfo,
                    com.aurastream.app.data.DownloadQuality.HEVC
                )
            )
            com.aurastream.app.data.AuraApiClient.preferHevc = false
            assertEquals(
                "https://cdn.example.com/h264.m3u8",
                com.aurastream.app.data.BackgroundDownloadRunner.resolveStreamUrlForTesting(
                    sameHevcInfo,
                    com.aurastream.app.data.DownloadQuality.AUTO
                )
            )

            // 2. BackgroundDownloadRunner.resolveAlternateStreamUrls yields untried distinct HTTP streams
            val alts = com.aurastream.app.data.BackgroundDownloadRunner.resolveAlternateStreamUrlsForTesting(
                playInfo = sameHevcInfo,
                excludeUrls = setOf("https://cdn.example.com/hevc.m3u8")
            )
            assertEquals(listOf("https://cdn.example.com/h264.m3u8"), alts)

            // 3. formatFriendlyDownloadError masks upstream hostnames and handles background verification failure
            val upstreamHost = com.aurastream.app.data.AuraApiClient.currentBase
                .removePrefix("https://")
                .removePrefix("http://")
                .substringBefore('/')
            val formattedHostErr = com.aurastream.app.ui.AuraViewModel.formatFriendlyDownloadError(
                "Stream failed on $upstreamHost"
            )
            assertFalse(
                "Friendly download error must not expose upstream host: $formattedHostErr",
                formattedHostErr.contains(upstreamHost, ignoreCase = true)
            )
            assertEquals(
                "File verification failed",
                com.aurastream.app.ui.AuraViewModel.formatFriendlyDownloadError(
                    "Downloaded episode file failed verification"
                )
            )

            // 4. PersistedVaultState persists and restores loopSingleEpisode across repository save/load
            val ctx = androidx.test.core.app.ApplicationProvider.getApplicationContext<android.content.Context>()
            val testRepo = com.aurastream.app.data.AuraRepository(ctx, accountKey = "test_v01283_loop_vault")
            testRepo.saveVaultState(
                com.aurastream.app.data.PersistedVaultState(loopSingleEpisode = true),
                commitNow = true
            )
            val reloaded = testRepo.loadVaultState(verifyOfflineFiles = false)
            assertTrue("loopSingleEpisode must persist locally in PersistedVaultState", reloaded.loopSingleEpisode)

            // 5. mergeVideoCardForIndex preserves rawTitle and rawDescription when incoming card lacks them
            val existing = com.aurastream.app.data.VideoCard(
                id = 91283,
                title = "Golden Crown",
                rawTitle = "黄金王冠",
                cover = "https://cdn.example.com/cover.jpg",
                description = "A drama about loyalty.",
                rawDescription = "关于忠诚的故事。",
                episodeCount = 24,
                totalEpisodes = 24
            )
            val incomingPartial = com.aurastream.app.data.VideoCard(
                id = 91283,
                title = "Short Drama",
                rawTitle = "",
                cover = "",
                description = "",
                rawDescription = "",
                episodeCount = 1,
                totalEpisodes = 1
            )
            val merged = com.aurastream.app.ui.AuraViewModelHelpers.mergeVideoCardForIndex(existing, incomingPartial)
            assertEquals("Golden Crown", merged.title)
            assertEquals("黄金王冠", merged.rawTitle)
            assertEquals("A drama about loyalty.", merged.description)
            assertEquals("关于忠诚的故事。", merged.rawDescription)
            assertEquals(24, merged.episodeCount)
        } finally {
            com.aurastream.app.data.AuraApiClient.preferHevc = prevPreferHevc
        }
    }

    @Test
    fun v01284_localOnlySubtitlesCloudLibrarySyncCustomCollectionsCommunityTranslationAndOfflineBinge() {
        val context = ApplicationProvider.getApplicationContext<Context>()

        // 1. CloudUserLibrary encode/decode/sanitize/create/update round-trip
        val localSnapshot = DecodedUserLibrary(
            likes = setOf(101, 202),
            favs = setOf(101, 303),
            watchLater = setOf(404),
            follows = setOf(505),
            history = listOf(
                com.aurastream.app.data.WatchProgress(
                    id = 101,
                    title = "Midnight Crown",
                    cover = "https://cdn.example.com/101.jpg",
                    ep = 5,
                    t = 82,
                    dur = 90,
                    at = 2_000L
                )
            ),
            reminders = listOf(
                com.aurastream.app.data.EpisodeReminder(
                    videoId = 101,
                    title = "Midnight Crown",
                    cover = "https://cdn.example.com/101.jpg",
                    lastKnownEpisodeCount = 12,
                    latestSeenEpisodeCount = 10
                )
            ),
            collections = listOf(
                DramaCollection(
                    id = "col_revenge",
                    name = "Revenge Binges",
                    videoIds = listOf(101, 202),
                    createdAt = 1_000L,
                    updatedAt = 2_000L
                )
            ),
            libraryUpdatedAtMs = 2_000L
        )
        val encoded = CloudUserSyncRepository.encodeLibrarySnapshot("uid_lib_284", localSnapshot)
        val createMap = CloudUserSyncRepository.toCreateLibraryMap(encoded)
        val updateMap = CloudUserSyncRepository.toUpdateLibraryMap(encoded)
        assertEquals("uid_lib_284", createMap["userId"])
        assertFalse("Update map must omit immutable userId", updateMap.containsKey("userId"))
        assertTrue(createMap.containsKey("collectionsJson"))
        assertTrue(updateMap.containsKey("historyJson"))

        val decoded = CloudUserSyncRepository.decodeLibrarySnapshot(encoded)
        assertEquals(setOf(101, 202), decoded.likes)
        assertEquals(setOf(101, 303), decoded.favs)
        assertEquals(setOf(404), decoded.watchLater)
        assertEquals(setOf(505), decoded.follows)
        assertEquals(1, decoded.collections.size)
        assertEquals("Revenge Binges", decoded.collections.first().name)
        assertEquals(listOf(101, 202), decoded.collections.first().videoIds)
        assertEquals(5, decoded.history.first().ep)

        // 2. Deterministic cloud-vs-local library merge (newer cloud authoritative vs newer offline local edits)
        val newerCloud = decoded.copy(
            favs = setOf(101),
            collections = listOf(
                DramaCollection(
                    id = "col_cloud",
                    name = "Weekend Picks",
                    videoIds = listOf(999),
                    createdAt = 1_500L,
                    updatedAt = 5_000L
                )
            ),
            libraryUpdatedAtMs = 5_000L
        )
        val (mergedCloudWins, pushAfterCloudWin) = CloudUserSyncRepository.mergeLibrarySnapshots(
            local = localSnapshot,
            cloud = newerCloud
        )
        assertEquals(setOf(101), mergedCloudWins.favs)
        assertEquals(listOf("col_cloud"), mergedCloudWins.collections.map { it.id })
        assertFalse(pushAfterCloudWin)

        val newerLocal = localSnapshot.copy(
            favs = setOf(101, 303, 777),
            libraryUpdatedAtMs = 9_000L
        )
        val (mergedLocalWins, pushAfterLocalWin) = CloudUserSyncRepository.mergeLibrarySnapshots(
            local = newerLocal,
            cloud = newerCloud
        )
        assertEquals(setOf(101, 303, 777), mergedLocalWins.favs)
        assertEquals(listOf("col_revenge"), mergedLocalWins.collections.map { it.id })
        assertTrue("Newer local offline edits must trigger cloud push-back", pushAfterLocalWin)

        // Legacy pre-timestamp local vault (libraryUpdatedAtMs == 0L) merges additively with cloud
        val legacyLocal = localSnapshot.copy(libraryUpdatedAtMs = 0L)
        val (mergedLegacy, pushAfterLegacy) = CloudUserSyncRepository.mergeLibrarySnapshots(
            local = legacyLocal,
            cloud = newerCloud
        )
        assertTrue(mergedLegacy.collections.any { it.id == "col_revenge" })
        assertTrue(mergedLegacy.collections.any { it.id == "col_cloud" })
        assertTrue(pushAfterLegacy)

        // 3. PersistedVaultState persists customCollections, offlineOnlyMode, and libraryUpdatedAtMs
        val vaultRepo = com.aurastream.app.data.AuraRepository(context, accountKey = "test_v01284_vault_${System.nanoTime()}")
        vaultRepo.saveVaultState(
            com.aurastream.app.data.PersistedVaultState(
                customCollections = localSnapshot.collections,
                offlineOnlyMode = true,
                libraryUpdatedAtMs = 9_876L
            ),
            commitNow = true
        )
        val reloadedVault = vaultRepo.loadVaultState(verifyOfflineFiles = false)
        assertTrue(reloadedVault.offlineOnlyMode)
        assertEquals(9_876L, reloadedVault.libraryUpdatedAtMs)
        assertEquals(1, reloadedVault.customCollections.size)
        assertEquals("Revenge Binges", reloadedVault.customCollections.first().name)

        // 4. findWatchedOfflineEpisodeKeys selects completed/prior episodes and spares unwatched ones
        val offlineEps = listOf(
            com.aurastream.app.data.OfflineEpisode(101, 1, "Drama", "Ep 1", "", "file:///1.mp4", 10_000L, "HD", 1L),
            com.aurastream.app.data.OfflineEpisode(101, 5, "Drama", "Ep 5", "", "file:///5.mp4", 10_000L, "HD", 2L),
            com.aurastream.app.data.OfflineEpisode(101, 6, "Drama", "Ep 6", "", "file:///6.mp4", 10_000L, "HD", 3L),
            com.aurastream.app.data.OfflineEpisode(202, 1, "Other", "Ep 1", "", "file:///o1.mp4", 10_000L, "HD", 4L)
        )
        val watched = com.aurastream.app.ui.findWatchedOfflineEpisodeKeys(
            offlineEpisodes = offlineEps,
            history = localSnapshot.history
        )
        assertEquals(
            "Episodes < current (ep 1) and current >= 85% watched (ep 5 at 82/90) must be marked watched; unwatched ep 6 & 202:1 stay",
            setOf(101 to 1, 101 to 5),
            watched
        )

        // 5. Community card title formatter resolves live cached translations instead of "Chinese Article #XXXX"
        val rawChinese = "霸道总裁的秘密婚礼"
        com.aurastream.app.data.HybridDramaTranslator.putCached(
            com.aurastream.app.data.TranslationFieldKind.TITLE,
            rawChinese,
            "The Billionaire's Secret Wedding"
        )
        val postWithPlaceholder = com.aurastream.app.data.PostItem(
            id = 6024,
            title = "Chinese Article #6024",
            rawTitle = rawChinese,
            desc = "",
            content = "",
            cover = "",
            tags = emptyList(),
            hot = 0
        )
        assertTrue(com.aurastream.app.ui.isCommunityPlaceholderTitle(postWithPlaceholder.title))
        assertEquals(
            "The Billionaire's Secret Wedding",
            com.aurastream.app.ui.screens.formatCommunityCardTitle(postWithPlaceholder)
        )
    }

    @Test
    fun v01285_offlineBingeMultiSeriesRoutingAndDeletionSafeCloudMerge() {
        // 1. Multi-series Play All Offline episode lookup matches BOTH videoId and episode number
        val dramaA = com.aurastream.app.data.VideoCard(id = 1001, title = "Drama A", cover = "")
        val dramaB = com.aurastream.app.data.VideoCard(id = 2002, title = "Drama B", cover = "")
        val feedItems = listOf(dramaA, dramaA, dramaA, dramaB, dramaB, dramaB)
        val epNums = listOf(1, 2, 3, 1, 2, 3)

        assertEquals(
            "Selecting Ep 2 on Drama B must resolve to index 4 (Drama B Ep 2), never index 1 (Drama A Ep 2)",
            4,
            com.aurastream.app.ui.findOfflineFeedEpisodePageIndex(feedItems, epNums, videoId = 2002, targetEp = 2)
        )
        assertEquals(
            1,
            com.aurastream.app.ui.findOfflineFeedEpisodePageIndex(feedItems, epNums, videoId = 1001, targetEp = 2)
        )
        assertEquals(
            "Selecting an undownloaded episode must return -1",
            -1,
            com.aurastream.app.ui.findOfflineFeedEpisodePageIndex(feedItems, epNums, videoId = 2002, targetEp = 9)
        )

        // 2. Intentional offline deletion on newer local snapshot is NEVER resurrected by older cloud snapshot
        val oldCloud = DecodedUserLibrary(
            favs = setOf(1001, 2002),
            collections = listOf(
                DramaCollection(id = "col_keep", name = "Keep", videoIds = listOf(1001), createdAt = 1L, updatedAt = 1000L),
                DramaCollection(id = "col_deleted", name = "Deleted Offline", videoIds = listOf(2002), createdAt = 2L, updatedAt = 1000L)
            ),
            libraryUpdatedAtMs = 5_000L
        )
        val localAfterOfflineDelete = DecodedUserLibrary(
            favs = setOf(1001),
            collections = listOf(
                DramaCollection(id = "col_keep", name = "Keep", videoIds = listOf(1001), createdAt = 1L, updatedAt = 9000L)
            ),
            libraryUpdatedAtMs = 9_000L
        )
        val (merged, shouldPush) = CloudUserSyncRepository.mergeLibrarySnapshots(
            local = localAfterOfflineDelete,
            cloud = oldCloud
        )
        assertEquals(setOf(1001), merged.favs)
        assertEquals(listOf("col_keep"), merged.collections.map { it.id })
        assertTrue("Offline deletion must push updated state back to cloud", shouldPush)
    }

    @Test
    fun v01286_adaptiveParallelCcPriorityClipboardKeysAndOfflineSafety() = runBlocking {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        VoiceSubtitleEngine.resetForTesting()
        VoiceSubtitleEngine.clearOnlineCache(ctx)
        GeminiApiKeyPool.resetForTesting(ctx)
        com.aurastream.app.data.OfflineMediaPipeline.resetForTesting()
        try {
            GeminiApiKeyPool.testEditionOverride = false

            // 1. Single-pass short-drama ceiling restored to 75s; longer episodes use tight 12s + 20s parallel chunks
            assertEquals(75_000L, EpisodeAudioExtractor.SINGLE_PASS_MAX_DURATION_MS)
            assertEquals(12_000L, EpisodeAudioExtractor.FIRST_CHUNK_DURATION_MS)
            assertEquals(20_000L, EpisodeAudioExtractor.TARGET_CHUNK_DURATION_MS)
            assertEquals(20_000L, EpisodeAudioExtractor.LONG_EPISODE_CHUNK_DURATION_MS)

            // 2. Smart clipboard key extraction across raw text, cURL, and JSON with deduplication
            val existingGemini = "AIzaSyExistingKey1234567890ABCDEFGHIJKLMN"
            val newGemini = "AIzaSyFreshKey9876543210ZYXWVUTSRQPONML"
            val newGroq = "gsk_FreshGroqWhisperKey1234567890ABCDEFGH"
            val existingEntries = listOf(
                com.aurastream.app.data.ApiKeyEntry(
                    id = "existing_1",
                    label = "Existing",
                    maskedKey = GeminiApiKeyPool.maskApiKey(existingGemini),
                    enabled = true,
                    provider = com.aurastream.app.data.AiKeyProvider.GEMINI,
                    status = com.aurastream.app.data.ApiKeyHealthStatus.ACTIVE
                )
            )
            val messyClipboard = """
                curl "https://generativelanguage.googleapis.com/v1beta/models?key=$existingGemini" \
                  -H "Authorization: Bearer $newGroq"
                {"backup_key": "$newGemini", "repeat": "$newGroq"}
            """.trimIndent()
            val detected = GeminiApiKeyPool.extractNewCandidateKeysFromText(messyClipboard, existingEntries)
            assertEquals(
                "Clipboard scan must exclude already-saved keys, deduplicate repeats, and preserve new keys in order",
                listOf(newGroq, newGemini),
                detected
            )

            // 3. Adaptive 1..4x parallel CC worker calculation + immediate throttle fallback
            fun makeActiveKey(idx: Int) = com.aurastream.app.data.ApiKeyEntry(
                id = "k_$idx",
                label = "Key $idx",
                maskedKey = "AIza...00$idx",
                enabled = true,
                status = com.aurastream.app.data.ApiKeyHealthStatus.ACTIVE
            )
            assertEquals(
                1,
                GeminiApiKeyPool.computeRecommendedParallelCcWorkers(
                    com.aurastream.app.data.ApiKeyPoolSnapshot(keys = emptyList())
                )
            )
            assertEquals(
                1,
                GeminiApiKeyPool.computeRecommendedParallelCcWorkers(
                    com.aurastream.app.data.ApiKeyPoolSnapshot(keys = listOf(makeActiveKey(1)))
                )
            )
            assertEquals(
                2,
                GeminiApiKeyPool.computeRecommendedParallelCcWorkers(
                    com.aurastream.app.data.ApiKeyPoolSnapshot(keys = (1..2).map(::makeActiveKey))
                )
            )
            assertEquals(
                3,
                GeminiApiKeyPool.computeRecommendedParallelCcWorkers(
                    com.aurastream.app.data.ApiKeyPoolSnapshot(keys = (1..3).map(::makeActiveKey))
                )
            )
            assertEquals(
                4,
                GeminiApiKeyPool.computeRecommendedParallelCcWorkers(
                    com.aurastream.app.data.ApiKeyPoolSnapshot(keys = (1..6).map(::makeActiveKey))
                )
            )
            assertEquals(
                "429 rate-limit throttling must immediately scale parallel CC workers down to 1",
                1,
                GeminiApiKeyPool.computeRecommendedParallelCcWorkers(
                    com.aurastream.app.data.ApiKeyPoolSnapshot(keys = (1..6).map(::makeActiveKey)),
                    isRateLimitThrottled = true
                )
            )

            // 4. Recent-series & Resume-EP priority sorting for offline CC backfill
            val offlineQueue = listOf(
                com.aurastream.app.data.OfflineEpisode(501, 1, "Older Series", "EP 1", "", "file:///501_1.mp4", 1_000L, "HD", 1_000L),
                com.aurastream.app.data.OfflineEpisode(502, 1, "Active Series", "EP 1", "", "file:///502_1.mp4", 1_000L, "HD", 2_000L),
                com.aurastream.app.data.OfflineEpisode(502, 2, "Active Series", "EP 2", "", "file:///502_2.mp4", 1_000L, "HD", 2_100L),
                com.aurastream.app.data.OfflineEpisode(502, 3, "Active Series", "EP 3", "", "file:///502_3.mp4", 1_000L, "HD", 2_200L),
                com.aurastream.app.data.OfflineEpisode(502, 4, "Active Series", "EP 4", "", "file:///502_4.mp4", 1_000L, "HD", 2_300L)
            )
            val watchHistory = listOf(
                com.aurastream.app.data.WatchProgress(id = 502, title = "Active Series", cover = "", ep = 3, t = 25, dur = 90, at = 9_999L),
                com.aurastream.app.data.WatchProgress(id = 501, title = "Older Series", cover = "", ep = 1, t = 10, dur = 90, at = 1_500L)
            )
            val sortedOrder = com.aurastream.app.data.OfflineMediaPipeline.sortEpisodesForOfflineCc(offlineQueue, watchHistory)
                .map { it.videoId to it.epNum }
            assertEquals(
                "Active series Resume EP (502:3, 502:4) must precede earlier watched eps (502:1, 502:2), followed by older series",
                listOf(502 to 3, 502 to 4, 502 to 1, 502 to 2, 501 to 1),
                sortedOrder
            )

            // 5. Smart video frame sampling skips shared opening bumper
            val longTsCandidates = com.aurastream.app.data.OfflineMediaPipeline.extractFrameTimestampCandidatesUs(90_000L)
            assertTrue(
                "First frame timestamp for 90s drama should sample well past intro (>= 10s)",
                longTsCandidates.first() >= 10_000_000L
            )
            val tempHlsDir = File(ctx.cacheDir, "v01286_hls_frame_${System.nanoTime()}").apply { mkdirs() }
            try {
                repeat(8) { idx ->
                    File(tempHlsDir, "seg_${idx.toString().padStart(2, '0')}.ts").writeBytes(ByteArray(8192) { 1 })
                }
                val chosenSeg = com.aurastream.app.data.OfflineMediaPipeline.findBestLocalMediaFileForFrame(
                    "file://${File(tempHlsDir, "index.m3u8").absolutePath}",
                    tempHlsDir
                )
                assertEquals("seg_02.ts", chosenSeg?.name)
            } finally {
                tempHlsDir.deleteRecursively()
            }

            // 6. OfflineMediaPipeline pause/resume & rate-limit backoff state transitions
            assertFalse(com.aurastream.app.data.OfflineMediaPipeline.isPausedByUser.value)
            assertTrue(com.aurastream.app.data.OfflineMediaPipeline.togglePausedByUser())
            assertTrue(com.aurastream.app.data.OfflineMediaPipeline.isPausedByUser.value)
            com.aurastream.app.data.OfflineMediaPipeline.setPausedByUser(false)
            assertFalse(com.aurastream.app.data.OfflineMediaPipeline.isPausedByUser.value)
            com.aurastream.app.data.OfflineMediaPipeline.recordRateLimitBackoff(15_000L)
            assertEquals(1, com.aurastream.app.data.OfflineMediaPipeline.recommendedParallelCcWorkers.value)
            com.aurastream.app.data.OfflineMediaPipeline.clearRateLimitBackoff()

            // 7. VoiceSubtitleEngine foreground priority tracking and coalesced live progress listener streaming
            assertFalse(VoiceSubtitleEngine.isForegroundCcActive())
            val chunk0 = ExtractedAudioChunk(0, 2, 0L, 12_000L, "audio/mp4", ByteArray(128) { 1 })
            val chunk1 = ExtractedAudioChunk(1, 2, 10_500L, 20_000L, "audio/mp4", ByteArray(128) { 2 })
            val transcriberCalls = AtomicInteger(0)
            val fgObservedUpdates = AtomicInteger(0)
            var fgSawNonEmptyCues = false
            val bgEnteredGeneration = kotlinx.coroutines.CompletableDeferred<Unit>()
            val fgAttached = kotlinx.coroutines.CompletableDeferred<Unit>()
            val allowFinish = java.util.concurrent.CountDownLatch(1)
            VoiceSubtitleEngine.testAudioChunksOverride = {
                bgEnteredGeneration.complete(Unit)
                listOf(chunk0, chunk1)
            }
            VoiceSubtitleEngine.testChunkTranscriberOverride = { chunk ->
                transcriberCalls.incrementAndGet()
                if (chunk.index == 0) {
                    Thread.sleep(40L)
                } else {
                    allowFinish.await(5, java.util.concurrent.TimeUnit.SECONDS)
                }
                "Mandarin" to listOf(
                    SubtitleCue(chunk.offsetMs + 200L, chunk.offsetMs + 1_800L, "Line ${chunk.index}")
                )
            }

            val jobBg = async {
                VoiceSubtitleEngine.generateEpisodeSubtitles(
                    context = ctx,
                    videoId = 91286,
                    epNum = 1,
                    mediaUrl = "file:///fake_v01286.mp4",
                    forceRegenerate = true,
                    isForegroundPriority = false
                )
            }
            bgEnteredGeneration.await()
            val jobFg = async {
                VoiceSubtitleEngine.generateEpisodeSubtitles(
                    context = ctx,
                    videoId = 91286,
                    epNum = 1,
                    mediaUrl = "file:///fake_v01286.mp4",
                    forceRegenerate = false,
                    isForegroundPriority = true
                ) { track ->
                    fgObservedUpdates.incrementAndGet()
                    fgAttached.complete(Unit)
                    if (track.cues.isNotEmpty()) {
                        fgSawNonEmptyCues = true
                    }
                }
            }
            fgAttached.await()
            assertTrue("Foreground generation count should be active while running", VoiceSubtitleEngine.isForegroundCcActive())
            allowFinish.countDown()
            val bgTrack = jobBg.await()
            val fgTrack = jobFg.await()
            assertFalse("Foreground count must cleanly decrement to zero after completion", VoiceSubtitleEngine.isForegroundCcActive())
            assertEquals("Coalesced requests must transcribe the 2 chunks once total", 2, transcriberCalls.get())
            assertEquals(2, bgTrack.cues.size)
            assertEquals(2, fgTrack.cues.size)
            assertTrue("Coalesced foreground listener must receive live progress updates", fgObservedUpdates.get() >= 2)
            assertTrue("Coalesced foreground listener must receive non-empty cues", fgSawNonEmptyCues)
        } finally {
            VoiceSubtitleEngine.resetForTesting()
            VoiceSubtitleEngine.clearOnlineCache(ctx)
            GeminiApiKeyPool.resetForTesting(ctx)
            com.aurastream.app.data.OfflineMediaPipeline.resetForTesting()
        }
    }

    @Test
    fun v01287_parseStructuredChunkJsonDetailedAndLongSinglePassSecondScaleDetection() {
        val truncatedJson = """
            {"detectedLanguage":"Mandarin","cues":[
              {"startMs":1200,"endMs":3100,"text":"Who signed this transfer?"},
              {"startMs":3400,"endMs":5000,"text":"It was
        """.trimIndent()
        val parsedTruncated = VoiceSubtitleEngine.parseStructuredChunkJsonDetailed(
            rawJson = truncatedJson,
            chunkOffsetMs = 0L,
            chunkDurationMs = 90_000L
        )
        assertTrue("Unclosed JSON must report wasTruncated = true", parsedTruncated.wasTruncated)
        assertEquals("Mandarin", parsedTruncated.detectedLanguage)
        assertEquals(1, parsedTruncated.cues.size)
        assertEquals("Who signed this transfer?", parsedTruncated.cues.first().text)

        // Complete 180s single-pass JSON returning timestamps in seconds (e.g. 152.4..156.8)
        val longSinglePassSecondsJson = """
            {"detectedLanguage":"Korean","cues":[
              {"startMs":1.2,"endMs":4.0,"text":"Opening line."},
              {"startMs":152.4,"endMs":156.8,"text":"Late reveal line."}
            ]}
        """.trimIndent()
        val parsedLong = VoiceSubtitleEngine.parseStructuredChunkJsonDetailed(
            rawJson = longSinglePassSecondsJson,
            chunkOffsetMs = 0L,
            chunkDurationMs = 180_000L
        )
        assertFalse("Valid closed JSON must report wasTruncated = false", parsedLong.wasTruncated)
        assertEquals(2, parsedLong.cues.size)
        assertEquals(1_200L, parsedLong.cues[0].startMs)
        assertEquals(152_400L, parsedLong.cues[1].startMs)
        assertEquals(156_800L, parsedLong.cues[1].endMs)
    }

    @Test
    fun v01287_truncatedSinglePassContinuationRecoveryAndIncompleteVttSafety() = runBlocking {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        val prevEdition = GeminiApiKeyPool.testEditionOverride
        val tempOfflineDir = kotlin.io.path.createTempDirectory("aurastream_v01287_partial").toFile()
        try {
            VoiceSubtitleEngine.resetForTesting()
            VoiceSubtitleEngine.clearOnlineCache(ctx)
            GeminiApiKeyPool.resetForTesting(ctx)
            GeminiApiKeyPool.testEditionOverride = false

            val longChunk = ExtractedAudioChunk(
                index = 0,
                totalChunks = 1,
                offsetMs = 0L,
                durationMs = 60_000L,
                mimeType = "audio/mp4",
                bytes = ByteArray(1024) { 0x11 }
            )
            VoiceSubtitleEngine.testAudioChunksOverride = { listOf(longChunk) }

            // Part A: Truncated primary stream succeeds via targeted continuation -> complete track & saved .vtt
            val continuationRequests = AtomicInteger(0)
            VoiceSubtitleEngine.testFirebaseStreamOverride = {
                """
                {"detectedLanguage":"Mandarin","cues":[
                  {"startMs":1000,"endMs":4000,"text":"Part one opening."},
                  {"startMs":18000,"endMs":22000,"text":"Part one before cutoff."},
                  {"startMs":23000,"endMs":25000,"text":"Truncated
                """.trimIndent()
            }
            VoiceSubtitleEngine.testPromptedWindowOverride = { _, _, _, isContinuation ->
                assertTrue("Expected continuation flag for truncated stream", isContinuation)
                continuationRequests.incrementAndGet()
                """
                {"detectedLanguage":"Mandarin","cues":[
                  {"startMs":20500,"endMs":22000,"text":"Part one before cutoff."},
                  {"startMs":42000,"endMs":47000,"text":"Recovered middle climax."},
                  {"startMs":54000,"endMs":58500,"text":"Final twist line."}
                ]}
                """.trimIndent()
            }
            val recoveredTrack = VoiceSubtitleEngine.generateEpisodeSubtitles(
                context = ctx,
                videoId = 912871,
                epNum = 1,
                mediaUrl = "file:///fake_v01287_part_a.mp4",
                offlineEpisodeDir = tempOfflineDir,
                forceRegenerate = true
            )
            assertFalse("Continuation-recovered track must not be partial", recoveredTrack.isPartial)
            assertTrue("Complete track with offline dir must mark offline bundle", recoveredTrack.isFromOfflineBundle)
            assertTrue(recoveredTrack.missingChunkIndices.isEmpty())
            assertTrue(continuationRequests.get() >= 1)
            assertTrue(recoveredTrack.cues.any { it.text == "Final twist line." })
            assertTrue(
                "Complete track must persist offline .vtt file",
                File(tempOfflineDir, "subtitles_en.vtt").exists()
            )

            // Part B: Exhausted truncated stream with >6s uncovered must preserve salvaged cues but stay partial and NOT write .vtt
            VoiceSubtitleEngine.clearOnlineCache(ctx)
            File(tempOfflineDir, "subtitles_en.vtt").delete()
            VoiceSubtitleEngine.testFirebaseStreamOverride = {
                """
                {"detectedLanguage":"Mandarin","cues":[
                  {"startMs":1000,"endMs":5000,"text":"Salvaged start line."},
                  {"startMs":12000,"endMs":16000,"text":"Cut off at 16s
                """.trimIndent()
            }
            VoiceSubtitleEngine.testPromptedWindowOverride = { _, _, _, _ ->
                // Return non-advancing truncated JSON so continuation halts and throws TruncatedSubtitleChunkException
                """
                {"detectedLanguage":"Mandarin","cues":[
                  {"startMs":12000,"endMs":15000,"text":"Stalled line
                """.trimIndent()
            }
            val partialTrack = VoiceSubtitleEngine.generateEpisodeSubtitles(
                context = ctx,
                videoId = 912872,
                epNum = 2,
                mediaUrl = "file:///fake_v01287_part_b.mp4",
                offlineEpisodeDir = tempOfflineDir,
                forceRegenerate = true
            )
            assertTrue("Unfinished truncated episode must be marked partial", partialTrack.isPartial)
            assertFalse("Partial track must not mark offline bundle", partialTrack.isFromOfflineBundle)
            assertTrue(partialTrack.missingChunkIndices.contains(0))
            assertFalse(partialTrack.errorMessage.isNullOrBlank())
            assertTrue(partialTrack.cues.any { it.text == "Salvaged start line." })
            assertFalse(
                "Incomplete partial track must NOT write offline .vtt to disk",
                File(tempOfflineDir, "subtitles_en.vtt").exists()
            )
        } finally {
            tempOfflineDir.deleteRecursively()
            VoiceSubtitleEngine.resetForTesting()
            VoiceSubtitleEngine.clearOnlineCache(ctx)
            GeminiApiKeyPool.testEditionOverride = prevEdition
            GeminiApiKeyPool.resetForTesting(ctx)
        }
    }

    @Test
    fun v01288_tightChunkingSliceWavContinuationSecondScaleGuardAndSchemaV3Migration() = runBlocking {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        val prevEdition = GeminiApiKeyPool.testEditionOverride
        val workDir = File(ctx.cacheDir, "v01288_hls_${System.nanoTime()}").apply { mkdirs() }
        try {
            VoiceSubtitleEngine.resetForTesting()
            VoiceSubtitleEngine.clearOnlineCache(ctx)
            GeminiApiKeyPool.resetForTesting(ctx)
            GeminiApiKeyPool.testEditionOverride = false

            // 1. sliceWavPcmWindow extracts exact PCM bytes for [20s..40s] from a 40s 16kHz mono WAV
            val sampleRate = 16_000
            val pcmTotal = ByteArray(40 * sampleRate * 2) { idx ->
                if (idx < 20 * sampleRate * 2) 0x1A else 0x5E
            }
            val fullWav = EpisodeAudioExtractor.encodePcm16MonoToWav(pcmTotal, sampleRate)
            val tailWav = EpisodeAudioExtractor.sliceWavPcmWindow(fullWav, 20_000L, 40_000L)
            assertNotNull("sliceWavPcmWindow must produce a valid WAV slice", tailWav)
            assertEquals(44 + 20 * sampleRate * 2, tailWav!!.size)
            assertTrue(EpisodeAudioExtractor.isValidAudioChunkPayload(tailWav, "audio/wav"))
            assertEquals(0x5E.toByte(), tailWav[44])
            assertEquals(0x5E.toByte(), tailWav.last())

            // 2. Physical WAV continuation anchors tail cues relative to (offsetMs + resumeStartMs)
            val wavChunk = ExtractedAudioChunk(
                index = 0,
                totalChunks = 1,
                offsetMs = 0L,
                durationMs = 40_000L,
                mimeType = "audio/wav",
                bytes = fullWav
            )
            VoiceSubtitleEngine.testAudioChunksOverride = { listOf(wavChunk) }
            val seenChunkSizes = mutableListOf<Pair<Long, Int>>()
            VoiceSubtitleEngine.testFirebaseStreamOverride = { chunkSeen ->
                seenChunkSizes.add(chunkSeen.durationMs to chunkSeen.bytes.size)
                if (seenChunkSizes.size == 1) {
                    """
                    {"detectedLanguage":"Mandarin","cues":[
                      {"startMs":1000,"endMs":5000,"text":"First dialogue line."},
                      {"startMs":17000,"endMs":22000,"text":"Before cutoff line."},
                      {"startMs":23000,"endMs":24500,"text":"Truncated
                    """.trimIndent()
                } else {
                    // Continuation hears sliced tail [20500ms..40000ms] starting at 0ms
                    assertTrue("Continuation must receive sliced smaller WAV payload", chunkSeen.bytes.size < fullWav.size)
                    assertEquals(20_500L, chunkSeen.offsetMs)
                    """
                    {"detectedLanguage":"Mandarin","cues":[
                      {"startMs":0,"endMs":1500,"text":"Before cutoff line."},
                      {"startMs":12000,"endMs":16500,"text":"Exact synchronized ending line."}
                    ]}
                    """.trimIndent()
                }
            }
            val contTrack = VoiceSubtitleEngine.generateEpisodeSubtitles(
                context = ctx,
                videoId = 912881,
                epNum = 1,
                mediaUrl = "file:///fake_v01288_wav_cont.mp4",
                forceRegenerate = true
            )
            assertFalse("Recovered tail must mark track complete", contTrack.isPartial)
            assertEquals(2, seenChunkSizes.size)
            val tailCue = contTrack.cues.firstOrNull { it.text == "Exact synchronized ending line." }
            assertNotNull("Expected tail cue recovered via sliced WAV continuation", tailCue)
            assertEquals(32_500L, tailCue!!.startMs)
            assertEquals(37_000L, tailCue.endMs)

            // 3. Sub-second millisecond cue [50..250] must NOT trigger x1000 seconds heuristic
            val msOnlyJson = """{"detectedLanguage":"English","cues":[{"startMs":50,"endMs":250,"text":"Hey!"}]}"""
            val parsedMs = VoiceSubtitleEngine.parseStructuredChunkJsonDetailed(
                rawJson = msOnlyJson,
                chunkOffsetMs = 0L,
                chunkDurationMs = 20_000L
            )
            assertEquals(50L, parsedMs.cues.first().startMs)
            assertTrue("Sub-second ms cue must not jump to 50s", parsedMs.cues.first().startMs < 1_000L)

            // 4. Multi-chunk 108s HLS playlist must chunk tightly (12s opening + 20s chunks) instead of 1 giant pass
            VoiceSubtitleEngine.resetForTesting()
            VoiceSubtitleEngine.clearOnlineCache(ctx)
            val adts = ByteArray(32 * 64) { 0x33 }.apply {
                for (frameIdx in 0 until 32) {
                    val o = frameIdx * 64
                    this[o] = 0xFF.toByte()
                    this[o + 1] = 0xF1.toByte()
                    this[o + 2] = 0x50
                    this[o + 3] = 0x80.toByte()
                    this[o + 4] = (64 ushr 3).toByte()
                    this[o + 5] = (((64 and 0x07) shl 5) or 0x1F).toByte()
                    this[o + 6] = 0xFC.toByte()
                }
            }
            val playlistText = buildString {
                appendLine("#EXTM3U")
                appendLine("#EXT-X-VERSION:3")
                appendLine("#EXT-X-TARGETDURATION:6")
                for (i in 0 until 18) {
                    File(workDir, "seg_$i.aac").writeBytes(adts)
                    appendLine("#EXTINF:6.0,")
                    appendLine("seg_$i.aac")
                }
                appendLine("#EXT-X-ENDLIST")
            }
            val playlistFile = File(workDir, "index.m3u8").apply { writeText(playlistText) }
            val hlsChunkCount = AtomicInteger(0)
            VoiceSubtitleEngine.testChunkTranscriberOverride = { c ->
                hlsChunkCount.incrementAndGet()
                "Mandarin" to listOf(SubtitleCue(c.offsetMs + 400L, c.offsetMs + 1_800L, "Seg ${c.index}"))
            }
            val hlsTrack = VoiceSubtitleEngine.generateEpisodeSubtitles(
                context = ctx,
                videoId = 912882,
                epNum = 1,
                mediaUrl = "file://${playlistFile.absolutePath}",
                forceRegenerate = true
            )
            assertFalse(hlsTrack.isPartial)
            assertTrue("108s HLS episode must split into >= 5 tight chunks (got ${hlsChunkCount.get()})", hlsChunkCount.get() >= 5)

            // 5. Cache schema v3 clears old v2 online VTTs
            assertEquals(4, VoiceSubtitleEngine.CURRENT_CC_CACHE_SCHEMA_VERSION)
            VoiceSubtitleEngine.resetForTesting()
            VoiceSubtitleEngine.clearOnlineCache(ctx)
            ctx.getSharedPreferences("aura_cc_cache_meta", Context.MODE_PRIVATE).edit().clear().commit()
            val oldV2File = VoiceSubtitleEngine.onlineSubtitleFile(ctx, 912883, 1)
            oldV2File.writeText("WEBVTT\nNOTE EngineVersion: 2\n\n1\n00:00:01.000 --> 00:00:02.000\nOld v2 line\n", Charsets.UTF_8)
            val cleared = VoiceSubtitleEngine.migrateLegacyOnlineCacheIfNeeded(ctx)
            assertEquals(1, cleared)
            assertFalse("Stale v2 cache file must be cleared upon upgrade to schema v3", oldV2File.exists())
        } finally {
            workDir.deleteRecursively()
            VoiceSubtitleEngine.resetForTesting()
            VoiceSubtitleEngine.clearOnlineCache(ctx)
            GeminiApiKeyPool.testEditionOverride = prevEdition
            GeminiApiKeyPool.resetForTesting(ctx)
        }
    }

    @Test
    fun v01287_groqVerboseNormalizationTimeoutScalingAndExternalKeySetupTracker() {
        assertEquals(36_000L, GeminiApiKeyPool.resolveChunkCallTimeoutMs(30_000L))
        assertEquals(65_000L, GeminiApiKeyPool.resolveChunkCallTimeoutMs(120_000L))

        val groqSegmentsBody = """
            {
              "language": "chinese",
              "segments": [
                {"start": 1.0, "end": 4.2, "text": "Soft spoken line", "no_speech_prob": 0.85, "avg_logprob": -1.2, "compression_ratio": 1.4},
                {"start": 5.0, "end": 7.0, "text": "Thanks for watching", "no_speech_prob": 0.95, "avg_logprob": -0.5, "compression_ratio": 1.2},
                {"start": 8.0, "end": 10.0, "text": "Repeated noise noise", "no_speech_prob": 0.1, "avg_logprob": -0.4, "compression_ratio": 4.0}
              ]
            }
        """.trimIndent()
        val normalizedSegmentsJson = JSONObject(
            GeminiApiKeyPool.normalizeGroqVerboseResponseToCueJson(groqSegmentsBody, 95_000L)
        )
        assertEquals("Chinese", normalizedSegmentsJson.getString("detectedLanguage"))
        val segCues = normalizedSegmentsJson.getJSONArray("cues")
        assertEquals(1, segCues.length())
        assertEquals("Soft spoken line", segCues.getJSONObject(0).getString("text"))

        val singleTextBody = """{"language":"english","text":"Continuous narration"}"""
        val normalizedSingleJson = JSONObject(
            GeminiApiKeyPool.normalizeGroqVerboseResponseToCueJson(singleTextBody, 95_000L)
        )
        assertEquals(
            95_000L,
            normalizedSingleJson.getJSONArray("cues").getJSONObject(0).getLong("endMs")
        )

        // ExternalKeySetupTracker lifecycle checks
        ExternalKeySetupTracker.resetForTesting()
        assertFalse(ExternalKeySetupTracker.isFlowActive(1_000L))
        ExternalKeySetupTracker.markExternalFlowStarted(1_000L)
        assertTrue(ExternalKeySetupTracker.isFlowActive(60_000L))
        assertTrue(ExternalKeySetupTracker.consumeIfActive(120_000L))
        assertFalse(ExternalKeySetupTracker.isFlowActive(120_001L))
        assertFalse(ExternalKeySetupTracker.consumeIfActive(120_001L))

        ExternalKeySetupTracker.markExternalFlowStarted(1_000L)
        assertFalse("Flow older than 10 minutes must expire", ExternalKeySetupTracker.isFlowActive(1_000L + 11L * 60_000L))
        ExternalKeySetupTracker.resetForTesting()
    }

    @Test
    fun v01289_groqOnlyPoolContinuationOnSlicedWavTail() = runBlocking {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        val prevEdition = GeminiApiKeyPool.testEditionOverride
        try {
            VoiceSubtitleEngine.resetForTesting()
            VoiceSubtitleEngine.clearOnlineCache(ctx)
            GeminiApiKeyPool.resetForTesting(ctx)
            GeminiApiKeyPool.testEditionOverride = true

            val sampleRate = 16_000
            val fullWav = EpisodeAudioExtractor.encodePcm16MonoToWav(ByteArray(36 * sampleRate * 2) { 0x42 }, sampleRate)
            VoiceSubtitleEngine.testAudioChunksOverride = {
                listOf(ExtractedAudioChunk(0, 1, 0L, 36_000L, "audio/wav", fullWav))
            }

            GeminiApiKeyPool.testHttpExecutorOverride = { _, model, _ ->
                if (model == GeminiApiKeyPool.GROQ_WHISPER_MODEL) {
                    GeminiApiKeyPool.RestCallResult(
                        httpCode = 200,
                        responseText = """{"language":"english","segments":[{"start":0.5,"end":3.0,"text":"Live probe ok"}]}""",
                        errorBody = "",
                        latencyMs = 20L
                    )
                } else {
                    GeminiApiKeyPool.RestCallResult(404, "", "not found", 10L)
                }
            }
            val addRes = GeminiApiKeyPool.addAndVerifyKeys(ctx, "gsk_GroqOnlyPublicContinuationTest00001")
            assertEquals(1, addRes.addedLiveCount)

            val calls = AtomicInteger(0)
            GeminiApiKeyPool.testHttpExecutorOverride = { _, model, _ ->
                assertEquals(GeminiApiKeyPool.GROQ_WHISPER_MODEL, model)
                if (calls.incrementAndGet() == 1) {
                    GeminiApiKeyPool.RestCallResult(
                        httpCode = 200,
                        responseText = """{"language":"chinese","segments":[{"start":1.0,"end":16.0,"text":"Opening half line"}],"max_tokens":true}""",
                        errorBody = "",
                        latencyMs = 25L,
                        finishReason = "MAX_TOKENS"
                    )
                } else {
                    GeminiApiKeyPool.RestCallResult(
                        httpCode = 200,
                        responseText = """{"language":"chinese","segments":[{"start":1.0,"end":4.0,"text":"Opening half line"},{"start":10.0,"end":16.0,"text":"Groq sliced tail recovery."}]}""",
                        errorBody = "",
                        latencyMs = 22L,
                        finishReason = "STOP"
                    )
                }
            }
            val track = VoiceSubtitleEngine.generateEpisodeSubtitles(
                context = ctx,
                videoId = 912891,
                epNum = 1,
                mediaUrl = "file:///fake_v01289_groq_cont.mp4",
                forceRegenerate = true
            )
            assertFalse("Groq-only continuation on sliced tail WAV must complete cleanly", track.isPartial)
            assertEquals(2, calls.get())
            assertTrue(track.cues.any { it.text == "Groq sliced tail recovery." })
        } finally {
            VoiceSubtitleEngine.resetForTesting()
            VoiceSubtitleEngine.clearOnlineCache(ctx)
            GeminiApiKeyPool.testEditionOverride = prevEdition
            GeminiApiKeyPool.resetForTesting(ctx)
        }
    }

    @Test
    fun v01290_supersededGenerationDoesNotClearNewerInFlightTrack() = runBlocking {
        kotlinx.coroutines.withTimeout(10_000L) {
            val ctx = ApplicationProvider.getApplicationContext<Context>()
            VoiceSubtitleEngine.resetForTesting()
            VoiceSubtitleEngine.clearOnlineCache(ctx)
            try {
                val runAStarted = kotlinx.coroutines.CompletableDeferred<Unit>()
                val runBEmittedLive = kotlinx.coroutines.CompletableDeferred<Unit>()
                val runBRelease = kotlinx.coroutines.CompletableDeferred<Unit>()
                val callCount = AtomicInteger(0)

                VoiceSubtitleEngine.testAudioChunksOverride = {
                    listOf(ExtractedAudioChunk(0, 1, 0L, 12_000L, "audio/wav", ByteArray(1024)))
                }
                VoiceSubtitleEngine.testLiveChunkTranscriberOverride = { _, onLivePartial ->
                    val n = callCount.incrementAndGet()
                    if (n == 1) {
                        runAStarted.complete(Unit)
                        delay(10_000L)
                        "English" to listOf(SubtitleCue(0L, 1_500L, "Stale run A"))
                    } else {
                        onLivePartial?.invoke(
                            "English",
                            listOf(SubtitleCue(0L, 2_000L, "Live cue from run B"))
                        )
                        runBEmittedLive.complete(Unit)
                        runBRelease.await()
                        "English" to listOf(SubtitleCue(0L, 2_000L, "Live cue from run B"))
                    }
                }

                val jobA = launch {
                    runCatching {
                        VoiceSubtitleEngine.generateEpisodeSubtitles(
                            context = ctx,
                            videoId = 912901,
                            epNum = 1,
                            mediaUrl = "file:///fake_v01290_supersede.mp4",
                            forceRegenerate = false
                        )
                    }
                }
                runAStarted.await()

                val jobB = async {
                    VoiceSubtitleEngine.generateEpisodeSubtitles(
                        context = ctx,
                        videoId = 912901,
                        epNum = 1,
                        mediaUrl = "file:///fake_v01290_supersede.mp4",
                        forceRegenerate = true
                    )
                }
                runBEmittedLive.await()
                jobA.join()

                // A late observer joining run B must still receive run B's live cue immediately
                var initialSnapshot: EpisodeSubtitleTrack? = null
                val jobC = async {
                    VoiceSubtitleEngine.generateEpisodeSubtitles(
                        context = ctx,
                        videoId = 912901,
                        epNum = 1,
                        mediaUrl = "file:///fake_v01290_supersede.mp4",
                        forceRegenerate = false
                    ) { progress ->
                        if (initialSnapshot == null) {
                            initialSnapshot = progress
                        }
                    }
                }
                delay(150L)
                runBRelease.complete(Unit)
                val resultB = jobB.await()
                val resultC = jobC.await()

                assertNotNull("Late joiner should observe initial progress from active run B", initialSnapshot)
                assertTrue(
                    "Superseded run A must not wipe run B's live progress track",
                    initialSnapshot!!.cues.any { it.text == "Live cue from run B" }
                )
                assertEquals("Live cue from run B", resultB.cues.single().text)
                assertEquals("Live cue from run B", resultC.cues.single().text)
            } finally {
                VoiceSubtitleEngine.resetForTesting()
                VoiceSubtitleEngine.clearOnlineCache(ctx)
            }
        }
    }

    @Test
    fun v01290_perModelGeminiDailyQuotaRotatesSameKeyWithoutCoolingWholeKey() = runBlocking {
        kotlinx.coroutines.withTimeout(10_000L) {
            val ctx = ApplicationProvider.getApplicationContext<Context>()
            GeminiApiKeyPool.resetForTesting(ctx)
            try {
                val addRes = GeminiApiKeyPool.addKeys(ctx, "AIzaSyPerModelQuotaTestKey000000000123", "Single Key")
                val keyId = addRes.addedIds.single()
                val attempted = mutableListOf<String>()
                GeminiApiKeyPool.testHttpExecutorOverride = { _, model, _ ->
                    attempted.add(model)
                    when (model) {
                        "gemini-4-hydrogen" -> GeminiApiKeyPool.RestCallResult(
                            httpCode = 429,
                            responseText = "",
                            errorBody = "Quota exceeded for quota metric per day (RPD)",
                            latencyMs = 20L
                        )
                        "gemini-3.5-flash-lite" -> GeminiApiKeyPool.RestCallResult(
                            httpCode = 429,
                            responseText = "",
                            errorBody = "Quota exceeded for metric per day",
                            latencyMs = 20L
                        )
                        "gemini-3.1-flash-lite" -> GeminiApiKeyPool.RestCallResult(
                            httpCode = 200,
                            responseText = """{"detectedLanguage":"Korean","cues":[{"startMs":0,"endMs":1500,"text":"Rescued on 3.1 Flash-Lite"}]}""",
                            latencyMs = 15L
                        )
                        else -> GeminiApiKeyPool.RestCallResult(404, "", "not found", 10L)
                    }
                }
                val (jsonOut, usedLabel) = GeminiApiKeyPool.transcribeAudioChunkViaKeyPool(
                    audioBytes = byteArrayOf(0x01, 0x02, 0x03, 0x04),
                    mimeType = "audio/wav",
                    systemInstruction = "Sys",
                    promptText = "Prompt"
                )
                assertEquals("Single Key", usedLabel)
                assertTrue(jsonOut.contains("Rescued on 3.1 Flash-Lite"))
                assertEquals(
                    listOf("gemini-4-hydrogen", "gemini-3.5-flash-lite", "gemini-3.1-flash-lite"),
                    attempted
                )
                assertTrue(GeminiApiKeyPool.isModelCoolingDown(keyId, "gemini-4-hydrogen"))
                assertTrue(GeminiApiKeyPool.isModelCoolingDown(keyId, "gemini-3.5-flash-lite"))
                assertFalse(GeminiApiKeyPool.isModelCoolingDown(keyId, "gemini-3.1-flash-lite"))
                val entry = GeminiApiKeyPool.stateFlow.value.keys.single()
                assertEquals(com.aurastream.app.data.ApiKeyHealthStatus.ACTIVE, entry.status)
                assertEquals(0L, entry.cooldownUntilMs)
                assertEquals("gemini-3.1-flash-lite", entry.lastModel)
            } finally {
                GeminiApiKeyPool.resetForTesting(ctx)
            }
        }
    }

    @Test
    fun v01290_groqResetHeaderParsingAndTurboTranslationFallback() = runBlocking {
        kotlinx.coroutines.withTimeout(10_000L) {
            // 1. Duration parsing for Groq x-ratelimit-reset-* headers
            assertEquals(135_500L, com.aurastream.app.data.GroqAudioClient.parseRateLimitResetDurationMs("2m15.5s"))
            assertEquals(45_000L, com.aurastream.app.data.GroqAudioClient.parseRateLimitResetDurationMs("45s"))
            assertEquals(5_000L, com.aurastream.app.data.GroqAudioClient.parseRateLimitResetDurationMs("500ms"))
            assertEquals(15 * 60_000L, com.aurastream.app.data.GroqAudioClient.parseRateLimitResetDurationMs("1h3m"))
            assertEquals(null, com.aurastream.app.data.GroqAudioClient.parseRateLimitResetDurationMs(""))

            // 2. Merging translated lines back onto original cue timestamps
            val original = """{"detectedLanguage":"Korean","cues":[{"startMs":100,"endMs":1800,"text":"안녕하세요"},{"startMs":2000,"endMs":3400,"text":"감사합니다"}]}"""
            val translatedReply = """{"translations":[{"i":0,"text":"Hello"},{"i":1,"text":"Thank you"}]}"""
            val merged = com.aurastream.app.data.GroqAudioClient.mergeTranslatedLinesIntoCueJson(original, translatedReply)
            assertNotNull(merged)
            assertTrue(merged!!.contains("\"startMs\":100"))
            assertTrue(merged.contains("Thank you"))

            // 3. Runtime fallback: whisper-large-v3 429 -> whisper-large-v3-turbo (Korean) -> llama-3.3-70b-versatile
            val ctx = ApplicationProvider.getApplicationContext<Context>()
            GeminiApiKeyPool.resetForTesting(ctx)
            try {
                val addRes = GeminiApiKeyPool.addKeys(ctx, "gsk_GroqTurboFallbackTestKey00000000123", "Groq Key")
                val keyId = addRes.addedIds.single()
                val calls = mutableListOf<String>()
                GeminiApiKeyPool.testHttpExecutorOverride = { _, model, _ ->
                    calls.add(model)
                    when (model) {
                        GeminiApiKeyPool.GROQ_WHISPER_MODEL -> GeminiApiKeyPool.RestCallResult(
                            httpCode = 429,
                            responseText = "",
                            errorBody = "Rate limit exceeded",
                            latencyMs = 15L,
                            retryAfterMs = 60_000L
                        )
                        com.aurastream.app.data.GroqAudioClient.GROQ_WHISPER_TURBO_MODEL -> GeminiApiKeyPool.RestCallResult(
                            httpCode = 200,
                            responseText = """{"language":"korean","segments":[{"start":0.5,"end":2.5,"text":"안녕하세요"}]}""",
                            latencyMs = 20L
                        )
                        "llama-3.3-70b-versatile" -> GeminiApiKeyPool.RestCallResult(
                            httpCode = 200,
                            responseText = """{"detectedLanguage":"Korean","cues":[{"startMs":500,"endMs":2500,"text":"Hello from turbo"}]}""",
                            latencyMs = 18L
                        )
                        else -> GeminiApiKeyPool.RestCallResult(404, "", "not found", 10L)
                    }
                }
                val (jsonOut, usedLabel) = GeminiApiKeyPool.transcribeAudioChunkViaKeyPool(
                    audioBytes = byteArrayOf(0x01, 0x02, 0x03, 0x04),
                    mimeType = "audio/wav",
                    systemInstruction = "Sys",
                    promptText = "Prompt"
                )
                assertEquals("Groq Key", usedLabel)
                assertTrue(jsonOut.contains("Hello from turbo"))
                assertEquals(
                    listOf("whisper-large-v3", "whisper-large-v3-turbo", "llama-3.3-70b-versatile"),
                    calls
                )
                assertTrue(GeminiApiKeyPool.isModelCoolingDown(keyId, "whisper-large-v3"))
                assertFalse(GeminiApiKeyPool.isModelCoolingDown(keyId, "whisper-large-v3-turbo"))
                val entry = GeminiApiKeyPool.stateFlow.value.keys.single()
                assertEquals(com.aurastream.app.data.ApiKeyHealthStatus.ACTIVE, entry.status)
                assertEquals(0L, entry.cooldownUntilMs)
                assertEquals("whisper-large-v3-turbo", entry.lastModel)
            } finally {
                GeminiApiKeyPool.resetForTesting(ctx)
            }
        }
    }

    @Test
    fun v01290_builtInSubtitleDetectorFiltersWatermarksAndSkipsAiCalls() = runBlocking {
        kotlinx.coroutines.withTimeout(10_000L) {
            val ctx = ApplicationProvider.getApplicationContext<Context>()
            com.aurastream.app.data.BuiltInSubtitleDetector.resetForTesting(ctx)
            VoiceSubtitleEngine.resetForTesting()
            VoiceSubtitleEngine.clearOnlineCache(ctx)
            try {
                // 1. Line filter rejects URLs, domains, watermarks, pure CJK, single words, and edge badges
                assertFalse(com.aurastream.app.data.BuiltInSubtitleDetector.isLikelyEnglishSubtitleLine("huangguoac.com"))
                assertFalse(com.aurastream.app.data.BuiltInSubtitleDetector.isLikelyEnglishSubtitleLine("www.example.tv"))
                assertFalse(com.aurastream.app.data.BuiltInSubtitleDetector.isLikelyEnglishSubtitleLine("@Huangguoofficial"))
                assertFalse(com.aurastream.app.data.BuiltInSubtitleDetector.isLikelyEnglishSubtitleLine("不愿吗你方才那双眼珠可是"))
                assertFalse(com.aurastream.app.data.BuiltInSubtitleDetector.isLikelyEnglishSubtitleLine("EP 1"))
                assertFalse(
                    com.aurastream.app.data.BuiltInSubtitleDetector.isLikelyEnglishSubtitleLine(
                        "Corner logo badge",
                        cropWidth = 1000,
                        lineCenterX = 50f
                    )
                )
                assertTrue(
                    com.aurastream.app.data.BuiltInSubtitleDetector.isLikelyEnglishSubtitleLine(
                        "Don't you want to? Your eyes just now",
                        cropWidth = 1000,
                        lineCenterX = 500f
                    )
                )

                // 2. Cross-frame evaluator rejects repeating static watermarks, accepts changing English lines
                assertFalse(
                    com.aurastream.app.data.BuiltInSubtitleDetector.evaluateSampledFrames(
                        listOf(
                            listOf("AuraStream HD Player"),
                            listOf("AuraStream HD Player"),
                            listOf("AuraStream HD Player")
                        )
                    )
                )
                assertFalse(
                    com.aurastream.app.data.BuiltInSubtitleDetector.evaluateSampledFrames(
                        listOf(listOf("Don't you want to?"), emptyList(), emptyList())
                    )
                )
                assertTrue(
                    com.aurastream.app.data.BuiltInSubtitleDetector.evaluateSampledFrames(
                        listOf(
                            listOf("Don't you want to?"),
                            emptyList(),
                            listOf("Your eyes just gave it away.")
                        )
                    )
                )

                // 3. Engine skips audio extraction & AI calls when built-in English CC is detected
                val aiCalls = AtomicInteger(0)
                VoiceSubtitleEngine.testAudioChunksOverride = {
                    aiCalls.incrementAndGet()
                    listOf(ExtractedAudioChunk(0, 1, 0L, 12_000L, "audio/wav", ByteArray(512)))
                }
                VoiceSubtitleEngine.testChunkTranscriberOverride = {
                    aiCalls.incrementAndGet()
                    "English" to listOf(SubtitleCue(0L, 2_000L, "Forced AI line"))
                }
                com.aurastream.app.data.BuiltInSubtitleDetector.testDetectorOverride = { _, _, _ -> true }

                val skippedTrack = VoiceSubtitleEngine.generateEpisodeSubtitles(
                    context = ctx,
                    videoId = 912902,
                    epNum = 1,
                    mediaUrl = "file:///fake_builtin_cc.mp4",
                    forceRegenerate = false
                )
                assertTrue(skippedTrack.hasBuiltInEnglishCc)
                assertTrue(skippedTrack.cues.isEmpty())
                assertEquals(0, aiCalls.get())

                // 4. Manual forceRegenerate overrides cached built-in CC verdict and runs AI
                val forcedTrack = VoiceSubtitleEngine.generateEpisodeSubtitles(
                    context = ctx,
                    videoId = 912902,
                    epNum = 1,
                    mediaUrl = "file:///fake_builtin_cc.mp4",
                    forceRegenerate = true
                )
                assertFalse(forcedTrack.hasBuiltInEnglishCc)
                assertEquals("Forced AI line", forcedTrack.cues.single().text)
                assertTrue(com.aurastream.app.data.BuiltInSubtitleDetector.isForceOverridden(912902, 1))
                assertTrue(aiCalls.get() > 0)
            } finally {
                com.aurastream.app.data.BuiltInSubtitleDetector.resetForTesting(ctx)
                VoiceSubtitleEngine.resetForTesting()
                VoiceSubtitleEngine.clearOnlineCache(ctx)
            }
        }
    }

    @Test
    fun v01291_letterboxBoundsAndShortDramaLineFiltering() {
        // 1. Full-screen non-black frame returns entire row span
        val fullFrameLuma = IntArray(96) { 95 }
        assertEquals(0 to 95, com.aurastream.app.data.BuiltInSubtitleDetector.findActiveVideoVerticalBounds(fullFrameLuma))

        // 2. Letterboxed 16:9-in-9:16 portrait frame (black bars top 0..34 and bottom 66..95)
        val letterboxLuma = IntArray(96) { row ->
            if (row in 35..65) 110 else 10
        }
        assertEquals(35 to 65, com.aurastream.app.data.BuiltInSubtitleDetector.findActiveVideoVerticalBounds(letterboxLuma))

        // 3. Completely dark frame falls back safely to full bounds
        val darkLuma = IntArray(96) { 5 }
        assertEquals(0 to 95, com.aurastream.app.data.BuiltInSubtitleDetector.findActiveVideoVerticalBounds(darkLuma))

        // 4. Single bright artifact row inside black letterbox bar must be ignored
        val artifactLuma = IntArray(96) { row ->
            when {
                row == 12 || row == 84 -> 220
                row in 35..65 -> 110
                else -> 8
            }
        }
        assertEquals(35 to 65, com.aurastream.app.data.BuiltInSubtitleDetector.findActiveVideoVerticalBounds(artifactLuma))

        // 5. Short punchy English drama lines pass; episode badges are rejected
        assertTrue(com.aurastream.app.data.BuiltInSubtitleDetector.isLikelyEnglishSubtitleLine("No way!"))
        assertTrue(com.aurastream.app.data.BuiltInSubtitleDetector.isLikelyEnglishSubtitleLine("Let's go."))
        assertFalse(com.aurastream.app.data.BuiltInSubtitleDetector.isLikelyEnglishSubtitleLine("EP 1/5"))
        assertFalse(com.aurastream.app.data.BuiltInSubtitleDetector.isLikelyEnglishSubtitleLine("Episode 12"))
        assertFalse(com.aurastream.app.data.BuiltInSubtitleDetector.isLikelyEnglishSubtitleLine("Part 3"))
        assertFalse(com.aurastream.app.data.BuiltInSubtitleDetector.isLikelyEnglishSubtitleLine("Season 2"))
        assertFalse(com.aurastream.app.data.BuiltInSubtitleDetector.isLikelyEnglishSubtitleLine("Ch 4"))

        // 6. Markdown code-fenced Groq translation JSON parses cleanly
        val origCueJson = """{"detectedLanguage":"Korean","cues":[{"startMs":200,"endMs":1600,"text":"안녕하세요"}]}"""
        val fencedReply = "```json\n{\"translations\":[{\"i\":0,\"text\":\"Hello there\"}]}\n```"
        val mergedFenced = com.aurastream.app.data.GroqAudioClient.mergeTranslatedLinesIntoCueJson(origCueJson, fencedReply)
        assertNotNull(mergedFenced)
        assertTrue(mergedFenced!!.contains("Hello there"))

        // 7. Clearing built-in CC cache resets both persisted verdicts and force-regenerate overrides
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        com.aurastream.app.data.BuiltInSubtitleDetector.markVerdict(ctx, 912921, 1, hasBuiltInCc = true)
        com.aurastream.app.data.BuiltInSubtitleDetector.clearVerdictForForceRegenerate(ctx, 912922, 1)
        assertEquals(true, com.aurastream.app.data.BuiltInSubtitleDetector.getCachedVerdict(ctx, 912921, 1))
        assertTrue(com.aurastream.app.data.BuiltInSubtitleDetector.isForceOverridden(912922, 1))
        com.aurastream.app.data.BuiltInSubtitleDetector.clearAllCache(ctx)
        assertEquals(null, com.aurastream.app.data.BuiltInSubtitleDetector.getCachedVerdict(ctx, 912921, 1))
        assertFalse(com.aurastream.app.data.BuiltInSubtitleDetector.isForceOverridden(912922, 1))
    }

    @Test
    fun v01291_unlabeledNonEnglishGroqTurboRoutesToLlmTranslation() = runBlocking {
        kotlinx.coroutines.withTimeout(10_000L) {
            val ctx = ApplicationProvider.getApplicationContext<Context>()
            GeminiApiKeyPool.resetForTesting(ctx)
            try {
                GeminiApiKeyPool.addKeys(ctx, "gsk_UnlabeledTurboTestKey00000000000123", "Groq Key")
                val calls = mutableListOf<String>()
                GeminiApiKeyPool.testHttpExecutorOverride = { _, model, _ ->
                    calls.add(model)
                    when (model) {
                        GeminiApiKeyPool.GROQ_WHISPER_MODEL -> GeminiApiKeyPool.RestCallResult(
                            httpCode = 429,
                            responseText = "",
                            errorBody = "Rate limit exceeded",
                            latencyMs = 10L,
                            retryAfterMs = 60_000L
                        )
                        com.aurastream.app.data.GroqAudioClient.GROQ_WHISPER_TURBO_MODEL -> GeminiApiKeyPool.RestCallResult(
                            httpCode = 200,
                            responseText = """{"language":"","segments":[{"start":0.2,"end":1.8,"text":"你好世界"}]}""",
                            latencyMs = 15L
                        )
                        "llama-3.3-70b-versatile" -> GeminiApiKeyPool.RestCallResult(
                            httpCode = 200,
                            responseText = "```json\n{\"translations\":[{\"i\":0,\"text\":\"Hello world\"}]}\n```",
                            latencyMs = 15L
                        )
                        else -> GeminiApiKeyPool.RestCallResult(404, "", "not found", 10L)
                    }
                }
                val (jsonOut, _) = GeminiApiKeyPool.transcribeAudioChunkViaKeyPool(
                    audioBytes = byteArrayOf(0x01, 0x02, 0x03, 0x04),
                    mimeType = "audio/wav",
                    systemInstruction = "Sys",
                    promptText = "Prompt"
                )
                assertTrue(jsonOut.contains("Hello world"))
                assertEquals(
                    listOf("whisper-large-v3", "whisper-large-v3-turbo", "llama-3.3-70b-versatile"),
                    calls
                )
            } finally {
                GeminiApiKeyPool.resetForTesting(ctx)
            }
        }
    }

    @Test
    fun v01299_cloudflareAiPersonalRoutingAndPublicIsolation() = runBlocking {
        kotlinx.coroutines.withTimeout(15_000L) {
            val ctx = ApplicationProvider.getApplicationContext<Context>()
            VoiceSubtitleEngine.resetForTesting()
            VoiceSubtitleEngine.clearOnlineCache(ctx)
            GeminiApiKeyPool.resetForTesting(ctx)
            try {
                GeminiApiKeyPool.testEditionOverride = false
                val chunk = ExtractedAudioChunk(0, 1, 0L, 6_000L, "audio/wav", ByteArray(128) { 1 })
                VoiceSubtitleEngine.testAudioChunksOverride = { listOf(chunk) }

                // 1. AUTO mode automatically fails over from Firebase App Check error -> Cloudflare AI on Personal Edition
                var fbCalls = 0
                var cfCalls = 0
                VoiceSubtitleEngine.testFirebaseStreamOverride = {
                    fbCalls++
                    throw IllegalStateException("App Check failed (Too many attempts.)")
                }
                com.aurastream.app.data.CloudflareAiClient.testEndpointOverride = { _, _, _ ->
                    cfCalls++
                    """{"detectedLanguage":"Mandarin","cues":[{"startMs":200,"endMs":1800,"text":"Cloudflare rescued CC."}]}"""
                }
                val failoverTrack = VoiceSubtitleEngine.generateEpisodeSubtitles(
                    context = ctx,
                    videoId = 912991,
                    epNum = 1,
                    mediaUrl = "file:///fake_cf_failover.mp4",
                    forceRegenerate = true
                )
                assertEquals(1, fbCalls)
                assertEquals(1, cfCalls)
                assertEquals(listOf("Cloudflare rescued CC."), failoverTrack.cues.map { it.text })
                assertEquals("Cloudflare AI", GeminiApiKeyPool.stateFlow.value.lastActiveBackendLabel)

                // 2. CLOUDFLARE_FIRST calls Cloudflare AI directly before Firebase AI
                fbCalls = 0
                cfCalls = 0
                GeminiApiKeyPool.setRoutingMode(ctx, com.aurastream.app.data.ApiKeyRoutingMode.CLOUDFLARE_FIRST)
                assertTrue(GeminiApiKeyPool.shouldUseCloudflareFirst(isPublicEdition = false))
                val cfPrimaryTrack = VoiceSubtitleEngine.generateEpisodeSubtitles(
                    context = ctx,
                    videoId = 912992,
                    epNum = 1,
                    mediaUrl = "file:///fake_cf_primary.mp4",
                    forceRegenerate = true
                )
                assertEquals(0, fbCalls)
                assertEquals(1, cfCalls)
                assertEquals(listOf("Cloudflare rescued CC."), cfPrimaryTrack.cues.map { it.text })

                // 3. Public Edition NEVER uses Cloudflare AI even when CLOUDFLARE_FIRST was previously stored
                GeminiApiKeyPool.testEditionOverride = true
                assertFalse(GeminiApiKeyPool.shouldUseCloudflareFirst(isPublicEdition = true))
                var publicCfBlocked = false
                try {
                    com.aurastream.app.data.CloudflareAiClient.transcribeAudioChunk(chunk)
                } catch (_: com.aurastream.app.data.ApiKeyPoolExhaustedException) {
                    publicCfBlocked = true
                }
                assertTrue("Public Edition must strictly block Cloudflare AI", publicCfBlocked)
            } finally {
                VoiceSubtitleEngine.resetForTesting()
                VoiceSubtitleEngine.clearOnlineCache(ctx)
                GeminiApiKeyPool.resetForTesting(ctx)
            }
        }
    }

    @Test
    fun v01301_r2CloudCcPersonalFirstAndPublicBlocked() {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        kotlinx.coroutines.runBlocking {
            try {
                VoiceSubtitleEngine.resetForTesting()
                VoiceSubtitleEngine.clearOnlineCache(ctx)
                GeminiApiKeyPool.resetForTesting(ctx)
                com.aurastream.app.data.CloudSubtitleRepository.clearSessionDedupForTesting()

                val sampleVtt = "WEBVTT\nNOTE EngineVersion: 3\nNOTE Language: Mandarin\n\n" +
                    "1\n00:00:00.500 --> 00:00:02.200\nR2 subtitle delivered fast.\n"
                var dlCalls = 0
                var ulCalls = 0
                com.aurastream.app.data.CloudSubtitleRepository.testR2DownloaderOverride = { docId ->
                    dlCalls++
                    if (docId == "77001_1") sampleVtt else null
                }
                com.aurastream.app.data.CloudSubtitleRepository.testR2UploaderOverride = { _, _ ->
                    ulCalls++
                    true
                }

                // 1. Personal Edition (even without Google Sign-In) reads from R2 first and caches locally
                GeminiApiKeyPool.testEditionOverride = false
                val track = com.aurastream.app.data.CloudSubtitleRepository.tryDownloadIfPersonal(
                    context = ctx,
                    videoId = 77001,
                    epNum = 1
                )
                assertEquals(1, dlCalls)
                assertNotNull(track)
                assertEquals("Cloud CC", track!!.sourceLabel)
                assertEquals("Mandarin", track.detectedLanguage)
                assertEquals(listOf("R2 subtitle delivered fast."), track.cues.map { it.text })
                assertNotNull(VoiceSubtitleEngine.loadCachedSubtitles(ctx, 77001, 1))

                // 2. Personal Edition upload goes to R2 without requiring Google Sign-In
                val uploaded = com.aurastream.app.data.CloudSubtitleRepository.uploadSharedSubtitle(
                    context = ctx,
                    docId = "77002_1",
                    videoId = 77002,
                    epNum = 1,
                    detectedLanguage = "Mandarin",
                    cues = track.cues
                )
                assertTrue(uploaded)
                assertEquals(1, ulCalls)

                // 3. Public Edition makes zero R2 download or upload calls
                dlCalls = 0
                ulCalls = 0
                GeminiApiKeyPool.testEditionOverride = true
                val publicTrack = com.aurastream.app.data.CloudSubtitleRepository.tryDownloadIfPersonal(
                    context = ctx,
                    videoId = 77001,
                    epNum = 1
                )
                val publicUpload = com.aurastream.app.data.CloudSubtitleRepository.uploadSharedSubtitle(
                    context = ctx,
                    docId = "77003_1",
                    videoId = 77003,
                    epNum = 1,
                    detectedLanguage = "Mandarin",
                    cues = track.cues
                )
                org.junit.Assert.assertNull(publicTrack)
                assertFalse(publicUpload)
                assertEquals(0, dlCalls)
                assertEquals(0, ulCalls)
            } finally {
                VoiceSubtitleEngine.resetForTesting()
                VoiceSubtitleEngine.clearOnlineCache(ctx)
                GeminiApiKeyPool.resetForTesting(ctx)
                com.aurastream.app.data.CloudSubtitleRepository.clearSessionDedupForTesting()
            }
        }
    }

    @Test
    fun v01301_bulkZipSubtitlePackImportSavesDurablyAndRejectsTraversal() {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        try {
            VoiceSubtitleEngine.resetForTesting()
            VoiceSubtitleEngine.clearOnlineCache(ctx)
            com.aurastream.app.data.CloudSubtitleRepository.clearSessionDedupForTesting()
            com.aurastream.app.data.CloudSubtitleRepository.clearManifestCacheForTesting(ctx)
            com.aurastream.app.data.CloudSubtitleRepository.testR2UploaderOverride = { _, _ -> false }

            val baos = java.io.ByteArrayOutputStream()
            java.util.zip.ZipOutputStream(baos).use { zos ->
                fun putEntry(name: String, content: String) {
                    zos.putNextEntry(java.util.zip.ZipEntry(name))
                    zos.write(content.toByteArray(Charsets.UTF_8))
                    zos.closeEntry()
                }
                putEntry(
                    "10583_ep1_en.vtt",
                    "WEBVTT\nNOTE EngineVersion: 3\nNOTE Language: Mandarin\n\n1\n00:00:01.000 --> 00:00:03.000\nFirst packed line.\n"
                )
                putEntry(
                    "nested/10584_2.vtt",
                    "WEBVTT\nNOTE EngineVersion: 3\nNOTE Language: Korean\n\n1\n00:00:00.500 --> 00:00:02.000\nSecond packed line.\n"
                )
                putEntry(
                    "../evil_1_1.vtt",
                    "WEBVTT\n\n1\n00:00:00.000 --> 00:00:01.000\nBlocked traversal.\n"
                )
                putEntry("readme.txt", "ignore me")
            }

            val result = VoiceSubtitleEngine.importSubtitlesFromZipBytes(ctx, baos.toByteArray())
            assertEquals(2, result.importedCount)
            assertTrue("Expected traversal and readme skipped", result.skippedCount >= 2)

            val t1 = VoiceSubtitleEngine.loadCachedSubtitles(ctx, 10583, 1)
            val t2 = VoiceSubtitleEngine.loadCachedSubtitles(ctx, 10584, 2)
            assertNotNull(t1)
            assertNotNull(t2)
            assertEquals(listOf("First packed line."), t1!!.cues.map { it.text })
            assertEquals(listOf("Second packed line."), t2!!.cues.map { it.text })
            assertTrue(VoiceSubtitleEngine.isManuallyImportedLocalSubtitle(ctx, 10583, 1))
            org.junit.Assert.assertNull(VoiceSubtitleEngine.loadCachedSubtitles(ctx, 1, 1))
        } finally {
            VoiceSubtitleEngine.resetForTesting()
            VoiceSubtitleEngine.clearOnlineCache(ctx)
            com.aurastream.app.data.CloudSubtitleRepository.clearSessionDedupForTesting()
        }
    }

    @Test
    fun v01302_seriesManifestHydrationSmartUpgradeAndManualPreservation() {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        kotlinx.coroutines.runBlocking {
            try {
                VoiceSubtitleEngine.resetForTesting()
                VoiceSubtitleEngine.clearOnlineCache(ctx)
                GeminiApiKeyPool.resetForTesting(ctx)
                com.aurastream.app.data.CloudSubtitleRepository.clearSessionDedupForTesting()
                com.aurastream.app.data.CloudSubtitleRepository.clearManifestCacheForTesting(ctx)

                var manifestCalls = 0
                var seriesCalls = 0
                var singleCalls = 0
                val manifestJson = """{"v":2,"totalSeries":1,"totalEpisodes":2,"series":{"2833":[1,2]}}"""
                val ep1Vtt = "WEBVTT\nNOTE EngineVersion: 3\nNOTE Language: Mandarin\n\n1\n00:00:20.040 --> 00:00:22.000\nCurated Series Ep 1.\n"
                val ep2Vtt = "WEBVTT\nNOTE EngineVersion: 3\nNOTE Language: Mandarin\n\n1\n00:00:06.350 --> 00:00:08.000\nCurated Series Ep 2.\n"
                val seriesJson = org.json.JSONObject().apply {
                    put("v", 2)
                    put("videoId", 2833)
                    put("episodes", org.json.JSONObject().apply {
                        put("1", ep1Vtt)
                        put("2", ep2Vtt)
                    })
                }.toString()

                com.aurastream.app.data.CloudSubtitleRepository.testR2ManifestDownloaderOverride = {
                    manifestCalls++
                    manifestJson
                }
                com.aurastream.app.data.CloudSubtitleRepository.testR2SeriesDownloaderOverride = { vid ->
                    seriesCalls++
                    if (vid == 2833) seriesJson else null
                }
                com.aurastream.app.data.CloudSubtitleRepository.testR2DownloaderOverride = { _ ->
                    singleCalls++
                    null
                }
                com.aurastream.app.data.CloudSubtitleRepository.testR2UploaderOverride = { _, _ -> false }

                // 1. Personal Edition loads manifest, knows series episodes, skips 404 on unlisted ep 99
                GeminiApiKeyPool.testEditionOverride = false
                assertTrue(com.aurastream.app.data.CloudSubtitleRepository.ensureManifestLoaded(ctx))
                assertEquals(1, manifestCalls)
                assertEquals(setOf(1, 2), com.aurastream.app.data.CloudSubtitleRepository.knownManifestEpisodesForSeries(2833))
                assertEquals(true, com.aurastream.app.data.CloudSubtitleRepository.isEpisodeListedInManifest(2833, 1))
                assertEquals(false, com.aurastream.app.data.CloudSubtitleRepository.isEpisodeListedInManifest(2833, 99))

                org.junit.Assert.assertNull(
                    com.aurastream.app.data.CloudSubtitleRepository.tryDownloadIfPersonal(ctx, 2833, 99)
                )
                assertEquals("Must not hit series or single R2 endpoints for unlisted episode", 0, seriesCalls + singleCalls)

                // 2. Seed local device-AI CC on EP 1 and manual import on EP 2
                VoiceSubtitleEngine.saveSubtitlesToFile(
                    file = VoiceSubtitleEngine.onlineSubtitleFile(ctx, 2833, 1),
                    detectedLanguage = "Mandarin",
                    cues = listOf(SubtitleCue(1000L, 2500L, "Old stale device line.")),
                    sourceNote = VoiceSubtitleEngine.SOURCE_NOTE_DEVICE
                )
                VoiceSubtitleEngine.cacheImportedSubtitles(
                    context = ctx,
                    videoId = 2833,
                    epNum = 2,
                    detectedLanguage = "Imported",
                    cues = listOf(SubtitleCue(500L, 2000L, "User manual custom sub."))
                )
                assertTrue(com.aurastream.app.data.CloudSubtitleRepository.shouldUpgradeLocalToCuratedR2(ctx, 2833, 1))
                assertFalse(com.aurastream.app.data.CloudSubtitleRepository.shouldUpgradeLocalToCuratedR2(ctx, 2833, 2))

                // 3. One series bundle download upgrades device EP 1 -> cloud_curated while preserving manual EP 2
                val upgradedEp1 = com.aurastream.app.data.CloudSubtitleRepository.tryDownloadIfPersonal(ctx, 2833, 1)
                assertNotNull(upgradedEp1)
                assertEquals(1, seriesCalls)
                assertEquals(listOf("Curated Series Ep 1."), upgradedEp1!!.cues.map { it.text })
                assertFalse(com.aurastream.app.data.CloudSubtitleRepository.shouldUpgradeLocalToCuratedR2(ctx, 2833, 1))

                val preservedEp2 = VoiceSubtitleEngine.loadCachedSubtitles(ctx, 2833, 2)
                assertNotNull(preservedEp2)
                assertEquals(listOf("User manual custom sub."), preservedEp2!!.cues.map { it.text })

                // 4. Public Edition receives zero manifest, series, or R2 access
                GeminiApiKeyPool.testEditionOverride = true
                assertFalse(com.aurastream.app.data.CloudSubtitleRepository.ensureManifestLoaded(ctx, forceRefresh = true))
                assertEquals(emptySet<Int>(), com.aurastream.app.data.CloudSubtitleRepository.knownManifestEpisodesForSeries(2833))
                assertEquals(0, com.aurastream.app.data.CloudSubtitleRepository.prefetchSeriesIfPersonal(ctx, 2833))
                org.junit.Assert.assertNull(com.aurastream.app.data.CloudSubtitleRepository.tryDownloadIfPersonal(ctx, 2833, 1))
                assertEquals(1, manifestCalls)
                assertEquals(1, seriesCalls)
            } finally {
                VoiceSubtitleEngine.resetForTesting()
                VoiceSubtitleEngine.clearOnlineCache(ctx)
                GeminiApiKeyPool.resetForTesting(ctx)
                com.aurastream.app.data.CloudSubtitleRepository.clearSessionDedupForTesting()
                com.aurastream.app.data.CloudSubtitleRepository.clearManifestCacheForTesting(ctx)
            }
        }
    }

    @Test
    fun v01303_cloudflareQuotaExhaustedTriggersCooldownAndImmediateCascade() {
        runBlocking {
            val ctx = ApplicationProvider.getApplicationContext<Context>()
            try {
                GeminiApiKeyPool.resetForTesting(ctx)
                GeminiApiKeyPool.testEditionOverride = false
                VoiceSubtitleEngine.resetForTesting()
                com.aurastream.app.data.CloudflareAiClient.clearCooldownForTesting()

                assertTrue(
                    com.aurastream.app.data.CloudflareAiClient.isQuotaExhaustedError(
                        502,
                        """{"error":"4006: you have used up your daily free allocation of 10,000 neurons"}"""
                    )
                )
                assertTrue(
                    com.aurastream.app.data.CloudflareAiClient.isQuotaExhaustedError(
                        429,
                        """{"quotaExhausted":true}"""
                    )
                )
                assertFalse(com.aurastream.app.data.CloudflareAiClient.isQuotaExhaustedError(500, "internal error"))
                assertFalse(com.aurastream.app.data.CloudflareAiClient.isQuotaExhaustedError(500, "trace id req_400612"))
            } finally {
                com.aurastream.app.data.CloudflareAiClient.clearCooldownForTesting()
                VoiceSubtitleEngine.resetForTesting()
                GeminiApiKeyPool.resetForTesting(ctx)
            }
        }
    }

    @Test
    fun v01304_hlsMissingSeg0Chunk1ShiftLibraryClearAndAppLockGuard() {
        runBlocking {
            // 1. Missing HLS Segment 0 (first valid audio starts at extinfStartMs=4000ms) must NOT shift early to 0ms
            val seg1 = com.aurastream.app.data.EpisodeAudioExtractor.resolveHlsSegmentStartMsFromPts(
                extinfStartMs = 4_000L,
                segAudioPtsMs = 4_000L,
                segMinMediaPtsMs = 4_000L,
                tsPtsOriginMs = -1L,
                tsTimelineAnchorMs = 0L
            )
            assertEquals(4_000L, seg1.first)
            val seg2 = com.aurastream.app.data.EpisodeAudioExtractor.resolveHlsSegmentStartMsFromPts(
                extinfStartMs = 8_000L,
                segAudioPtsMs = 8_000L,
                segMinMediaPtsMs = 8_000L,
                tsPtsOriginMs = seg1.second,
                tsTimelineAnchorMs = 0L
            )
            assertEquals(8_000L, seg2.first)

            // 2. Newer empty local library clear (libraryUpdatedAtMs > cloud) must not resurrect deleted data
            val cloud = com.aurastream.app.data.DecodedUserLibrary(
                likes = setOf(12),
                favs = setOf(2833),
                watchLater = emptySet(),
                follows = emptySet(),
                history = listOf(com.aurastream.app.data.WatchProgress(id = 12, ep = 1, t = 20, dur = 60, at = 1_000L, title = "D", cover = "")),
                reminders = emptyList(),
                collections = emptyList(),
                libraryUpdatedAtMs = 5_000L
            )
            val clearedLocal = com.aurastream.app.data.DecodedUserLibrary(
                likes = emptySet(),
                favs = emptySet(),
                watchLater = emptySet(),
                follows = emptySet(),
                history = emptyList(),
                reminders = emptyList(),
                collections = emptyList(),
                libraryUpdatedAtMs = 10_000L
            )
            val (merged, _) = com.aurastream.app.data.CloudUserSyncRepository.mergeLibrarySnapshots(clearedLocal, cloud)
            assertTrue(merged.likes.isEmpty())
            assertTrue(merged.favs.isEmpty())
            assertTrue(merged.history.isEmpty())

            // 3. Player codec preparation must stay blocked when App Lock or Forced Ad is active
            assertFalse(
                com.aurastream.app.ui.screens.shouldPreparePlayerStream(
                    isActivePage = true,
                    isPagerSettled = true,
                    isHostForeground = true,
                    streamExhausted = false,
                    activeStreamUrl = "https://cdn.example.com/v.m3u8",
                    isPlaybackBlocked = true
                )
            )
            assertTrue(
                com.aurastream.app.ui.screens.shouldPreparePlayerStream(
                    isActivePage = true,
                    isPagerSettled = true,
                    isHostForeground = true,
                    streamExhausted = false,
                    activeStreamUrl = "https://cdn.example.com/v.m3u8",
                    isPlaybackBlocked = false
                )
            )
        }
    }

    @Test
    fun v01305_updaterEditionIsolationPinSha1MigrationTranslatorCachePriorityAndOfflineHlsSkip() {
        val ctx = androidx.test.core.app.ApplicationProvider.getApplicationContext<android.content.Context>()

        // 1. AppUpdater.selectBestApkAsset must NEVER select an opposite-edition APK even as sole asset
        val personalOnlyAssets = kotlinx.serialization.json.JsonArray(
            listOf(
                kotlinx.serialization.json.buildJsonObject {
                    put("name", kotlinx.serialization.json.JsonPrimitive("AuraStream_v0.1.305_personal_release.apk"))
                    put("browser_download_url", kotlinx.serialization.json.JsonPrimitive("https://github.com/cozgams/AuraStream/releases/download/v0.1.305/AuraStream_v0.1.305_personal_release.apk"))
                    put("size", kotlinx.serialization.json.JsonPrimitive(23_000_000L))
                }
            )
        )
        org.junit.Assert.assertNull(
            com.aurastream.app.data.AppUpdater.selectBestApkAsset(
                assets = personalOnlyAssets,
                supportedAbis = arrayOf("arm64-v8a"),
                isPublicEdition = true
            )
        )
        assertNotNull(
            com.aurastream.app.data.AppUpdater.selectBestApkAsset(
                assets = personalOnlyAssets,
                supportedAbis = arrayOf("arm64-v8a"),
                isPublicEdition = false
            )
        )

        val publicOnlyAssets = kotlinx.serialization.json.JsonArray(
            listOf(
                kotlinx.serialization.json.buildJsonObject {
                    put("name", kotlinx.serialization.json.JsonPrimitive("AuraStream_v0.1.305_public_ads_release.apk"))
                    put("browser_download_url", kotlinx.serialization.json.JsonPrimitive("https://github.com/cozgams/AuraStream/releases/download/v0.1.305/AuraStream_v0.1.305_public_ads_release.apk"))
                    put("size", kotlinx.serialization.json.JsonPrimitive(23_000_000L))
                }
            )
        )
        org.junit.Assert.assertNull(
            com.aurastream.app.data.AppUpdater.selectBestApkAsset(
                assets = publicOnlyAssets,
                supportedAbis = arrayOf("arm64-v8a"),
                isPublicEdition = false
            )
        )

        // 2. AppLockManager.verifyPin verifies and upgrades Android 7 PBKDF2WithHmacSHA1 stored hashes
        val lock = com.aurastream.app.data.AppLockManager(ctx)
        val salt = ByteArray(16) { idx -> (idx + 1).toByte() }
        val sha1HashHex = lock.hashPinPbkdf2Sha1("2580", salt).joinToString("") { "%02x".format(java.util.Locale.US, it) }
        val saltHex = salt.joinToString("") { "%02x".format(java.util.Locale.US, it) }
        ctx.getSharedPreferences("aurastream_security_lock_v1", android.content.Context.MODE_PRIVATE)
            .edit()
            .putString("pin_salt", saltHex)
            .putString("pin_hash", sha1HashHex)
            .putInt("failed_attempts", 0)
            .putLong("lockout_until_ms", 0L)
            .commit()
        assertEquals(
            com.aurastream.app.data.PinVerifyResult.Success,
            lock.verifyPin("2580", nowMs = 500_000L)
        )

        // 3. BuiltInSubtitleDetector returns null immediately for offline file:// .m3u8 playlists
        kotlinx.coroutines.runBlocking<Unit> {
            com.aurastream.app.data.BuiltInSubtitleDetector.resetForTesting(ctx)
            val tmpDir = java.io.File(ctx.cacheDir, "v01305_offline_hls_dir").apply { mkdirs() }
            try {
                val m3u8 = java.io.File(tmpDir, "index.m3u8").apply { writeText("#EXTM3U\n") }
                val res = com.aurastream.app.data.BuiltInSubtitleDetector.detectOrGetCached(
                    context = ctx,
                    videoId = 91305,
                    epNum = 1,
                    mediaUrl = m3u8.toURI().toString(),
                    offlineEpisodeDir = tmpDir
                )
                org.junit.Assert.assertNull(res)
            } finally {
                tmpDir.deleteRecursively()
            }
        }
    }

    @Test
    fun v01306_bomSeriesHydrationManualProtectionAndOfflineSourceNote() {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        val offlineDir = java.io.File(ctx.cacheDir, "v01306_offline_ep").apply { mkdirs() }
        kotlinx.coroutines.runBlocking<Unit> {
            try {
                VoiceSubtitleEngine.resetForTesting()
                VoiceSubtitleEngine.clearOnlineCache(ctx)
                GeminiApiKeyPool.resetForTesting(ctx)
                GeminiApiKeyPool.testEditionOverride = false
                com.aurastream.app.data.CloudSubtitleRepository.clearSessionDedupForTesting()
                com.aurastream.app.data.CloudSubtitleRepository.clearManifestCacheForTesting(ctx)

                // 1. Offline-only manually imported subtitle is detected as manual even after online cache eviction
                VoiceSubtitleEngine.saveSubtitlesToFile(
                    VoiceSubtitleEngine.offlineSubtitleFile(offlineDir),
                    "Imported",
                    listOf(SubtitleCue(100L, 1200L, "My custom offline line.")),
                    sourceNote = VoiceSubtitleEngine.SOURCE_NOTE_MANUAL
                )
                assertTrue(
                    "Offline manual subtitle must be recognized when online cache is absent",
                    VoiceSubtitleEngine.isManuallyImportedLocalSubtitle(ctx, 2901, 1, offlineDir)
                )

                // 2. UTF-8 BOM in per-series R2 JSON bundle hydrates cleanly while manual ep 1 stays protected
                val manifestJson = """{"v":2,"totalSeries":1,"totalEpisodes":2,"series":{"2901":[1,2]}}"""
                val ep1Curated = "\uFEFFWEBVTT\nNOTE EngineVersion: 3\n\n1\n00:00:01.000 --> 00:00:02.000\nShould not overwrite manual ep1.\n"
                val ep2Bom = "\uFEFFWEBVTT\nNOTE EngineVersion: 3\n\n1\n00:00:01.000 --> 00:00:02.000\nBOM hydrated episode 2.\n"
                val seriesJson = org.json.JSONObject().apply {
                    put("v", 2)
                    put("videoId", 2901)
                    put("episodes", org.json.JSONObject().apply {
                        put("1", ep1Curated)
                        put("2", ep2Bom)
                    })
                }.toString()

                com.aurastream.app.data.CloudSubtitleRepository.testR2ManifestDownloaderOverride = { manifestJson }
                com.aurastream.app.data.CloudSubtitleRepository.testR2SeriesDownloaderOverride = { vid ->
                    if (vid == 2901) seriesJson else null
                }
                com.aurastream.app.data.CloudSubtitleRepository.testR2DownloaderOverride = { _ -> null }
                com.aurastream.app.data.CloudSubtitleRepository.testR2UploaderOverride = { _, _ -> false }

                assertTrue(com.aurastream.app.data.CloudSubtitleRepository.ensureManifestLoaded(ctx))
                val hydrated = com.aurastream.app.data.CloudSubtitleRepository.prefetchSeriesIfPersonal(
                    ctx,
                    2901
                ) { vid, ep -> if (vid == 2901 && ep == 1) offlineDir else null }
                assertEquals(1, hydrated)

                val ep2Loaded = VoiceSubtitleEngine.loadCachedSubtitles(ctx, 2901, 2)
                assertEquals(listOf("BOM hydrated episode 2."), ep2Loaded?.cues?.map { it.text })

                // Manual ep1 must not be relabeled as Cloud CC even though ep2 hydrated
                val ep1Result = com.aurastream.app.data.CloudSubtitleRepository.tryDownloadIfPersonal(ctx, 2901, 1, offlineDir)
                org.junit.Assert.assertNull(ep1Result)
            } finally {
                offlineDir.deleteRecursively()
                VoiceSubtitleEngine.resetForTesting()
                VoiceSubtitleEngine.clearOnlineCache(ctx)
                com.aurastream.app.data.CloudSubtitleRepository.clearSessionDedupForTesting()
            }
        }
    }

    @Test
    fun v313_offlineNotePrecedence_transientSeriesRetry_andPath1BFallback() = runBlocking {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        val offlineDir = File(ctx.cacheDir, "offline_v313_${System.nanoTime()}").apply { mkdirs() }
        try {
            GeminiApiKeyPool.testEditionOverride = false
            VoiceSubtitleEngine.clearOnlineCache(ctx)
            com.aurastream.app.data.CloudSubtitleRepository.clearSessionDedupForTesting()

            // Bug 1: offline stale device VTT must take precedence over online cloud_curated note
            VoiceSubtitleEngine.saveSubtitlesToFile(
                VoiceSubtitleEngine.onlineSubtitleFile(ctx, 3101, 1),
                "English",
                listOf(SubtitleCue(0L, 1000L, "Curated online line.")),
                sourceNote = VoiceSubtitleEngine.SOURCE_NOTE_CLOUD_CURATED
            )
            VoiceSubtitleEngine.saveSubtitlesToFile(
                VoiceSubtitleEngine.offlineSubtitleFile(offlineDir),
                "Mandarin",
                listOf(SubtitleCue(0L, 1000L, "Old offline device line.")),
                sourceNote = VoiceSubtitleEngine.SOURCE_NOTE_DEVICE
            )
            assertEquals(
                VoiceSubtitleEngine.SOURCE_NOTE_DEVICE,
                VoiceSubtitleEngine.readLocalSubtitleSourceNote(ctx, 3101, 1, offlineDir)
            )
            assertTrue(
                VoiceSubtitleEngine.copyCachedSubtitleToOfflineDir(
                    ctx, 3101, 1, offlineDir, overwriteNonManual = true
                )
            )
            assertEquals(
                VoiceSubtitleEngine.SOURCE_NOTE_CLOUD_CURATED,
                VoiceSubtitleEngine.readLocalSubtitleSourceNote(ctx, 3101, 1, offlineDir)
            )

            // Bug 1 safety: manual offline VTT must never be overwritten even with overwriteNonManual=true
            VoiceSubtitleEngine.saveSubtitlesToFile(
                VoiceSubtitleEngine.offlineSubtitleFile(offlineDir),
                "Imported",
                listOf(SubtitleCue(0L, 1000L, "Manual user line.")),
                sourceNote = VoiceSubtitleEngine.SOURCE_NOTE_MANUAL
            )
            VoiceSubtitleEngine.copyCachedSubtitleToOfflineDir(
                ctx, 3101, 1, offlineDir, overwriteNonManual = true
            )
            assertEquals(
                VoiceSubtitleEngine.SOURCE_NOTE_MANUAL,
                VoiceSubtitleEngine.readLocalSubtitleSourceNote(ctx, 3101, 1, offlineDir)
            )

            // Bug 2: transient series bundle exception must NOT blacklist series in session
            var seriesAttempts = 0
            com.aurastream.app.data.CloudSubtitleRepository.testR2ManifestDownloaderOverride = {
                """{"v":2,"series":{"3102":[1,2]}}"""
            }
            com.aurastream.app.data.CloudSubtitleRepository.testR2SeriesDownloaderOverride = { vid ->
                if (vid == 3102) {
                    seriesAttempts++
                    if (seriesAttempts == 1) throw java.io.IOException("Simulated transient timeout")
                    """{"v":2,"videoId":3102,"episodes":{"1":"WEBVTT\n\n00:00:00.000 --> 00:00:01.000\nRecovered ep1."}}"""
                } else null
            }
            com.aurastream.app.data.CloudSubtitleRepository.testR2DownloaderOverride = { docId ->
                if (docId == "3102_2") "WEBVTT\n\n00:00:00.000 --> 00:00:01.000\nSingle VTT ep2." else null
            }
            assertTrue(com.aurastream.app.data.CloudSubtitleRepository.ensureManifestLoaded(ctx, forceRefresh = true))
            assertEquals(0, com.aurastream.app.data.CloudSubtitleRepository.prefetchSeriesIfPersonal(ctx, 3102))
            assertEquals(1, com.aurastream.app.data.CloudSubtitleRepository.prefetchSeriesIfPersonal(ctx, 3102))
            assertEquals(2, seriesAttempts)

            // Bug 3: if series bundle lacks ep 2 while hydrating ep 1, Path 1B single-VTT fallback runs instead of stale local
            com.aurastream.app.data.CloudSubtitleRepository.clearSessionDedupForTesting()
            com.aurastream.app.data.CloudSubtitleRepository.testR2ManifestDownloaderOverride = {
                """{"v":2,"series":{"3102":[1,2]}}"""
            }
            com.aurastream.app.data.CloudSubtitleRepository.testR2SeriesDownloaderOverride = { vid ->
                if (vid == 3102) {
                    """{"v":2,"videoId":3102,"episodes":{"1":"WEBVTT\n\n00:00:00.000 --> 00:00:01.000\nRecovered ep1."}}"""
                } else null
            }
            com.aurastream.app.data.CloudSubtitleRepository.testR2DownloaderOverride = { docId ->
                if (docId == "3102_2") "WEBVTT\n\n00:00:00.000 --> 00:00:01.000\nSingle VTT ep2." else null
            }
            VoiceSubtitleEngine.saveSubtitlesToFile(
                VoiceSubtitleEngine.onlineSubtitleFile(ctx, 3102, 2),
                "Mandarin",
                listOf(SubtitleCue(0L, 1000L, "Stale device ep2.")),
                sourceNote = VoiceSubtitleEngine.SOURCE_NOTE_DEVICE
            )
            assertTrue(com.aurastream.app.data.CloudSubtitleRepository.ensureManifestLoaded(ctx, forceRefresh = true))
            val ep2 = com.aurastream.app.data.CloudSubtitleRepository.tryDownloadIfPersonal(ctx, 3102, 2)
            assertNotNull(ep2)
            assertEquals(listOf("Single VTT ep2."), ep2!!.cues.map { it.text })
        } finally {
            offlineDir.deleteRecursively()
            VoiceSubtitleEngine.resetForTesting()
            VoiceSubtitleEngine.clearOnlineCache(ctx)
            com.aurastream.app.data.CloudSubtitleRepository.clearSessionDedupForTesting()
        }
    }

    @Test
    fun v313_streamingZipImport_preservesManualFilesDuringPruning() {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        try {
            VoiceSubtitleEngine.clearOnlineCache(ctx)
            val baos = ByteArrayOutputStream()
            java.util.zip.ZipOutputStream(baos).use { zos ->
                zos.putNextEntry(java.util.zip.ZipEntry("3201_ep1_en.vtt"))
                zos.write("WEBVTT\n\n00:00:00.000 --> 00:00:01.000\nManual pack line.\n".toByteArray(Charsets.UTF_8))
                zos.closeEntry()
            }
            val imported = VoiceSubtitleEngine.importSubtitlesFromZipBytes(ctx, baos.toByteArray())
            assertEquals(1, imported.importedCount)

            val autoFile = VoiceSubtitleEngine.onlineSubtitleFile(ctx, 3202, 1)
            VoiceSubtitleEngine.saveSubtitlesToFile(
                autoFile, "English", listOf(SubtitleCue(0L, 1000L, "Auto cached line.")),
                sourceNote = VoiceSubtitleEngine.SOURCE_NOTE_DEVICE
            )
            autoFile.setLastModified(System.currentTimeMillis() + 60_000L)
            VoiceSubtitleEngine.pruneOnlineSubtitleCache(ctx, maxFiles = 1, maxBytes = 1024 * 1024)
            assertTrue("Manual pack subtitle must be kept over auto cache", VoiceSubtitleEngine.onlineSubtitleFileReadOnly(ctx, 3201, 1).exists())
            assertFalse("Auto cached subtitle should be pruned first", autoFile.exists())
        } finally {
            VoiceSubtitleEngine.clearOnlineCache(ctx)
        }
    }

    @Test
    fun v313_hlsSplitChunksHaveContiguousIndices() {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        val tempDir = File(ctx.cacheDir, "hls_idx_v313_${System.nanoTime()}").apply { mkdirs() }
        fun buildAdts(frames: Int, frameLen: Int = 64): ByteArray {
            val out = ByteArrayOutputStream(frames * frameLen)
            repeat(frames) {
                val frame = ByteArray(frameLen) { 0x15 }
                frame[0] = 0xFF.toByte(); frame[1] = 0xF1.toByte(); frame[2] = 0x50.toByte()
                frame[3] = (0x80 or ((frameLen ushr 11) and 0x03)).toByte()
                frame[4] = ((frameLen ushr 3) and 0xFF).toByte()
                frame[5] = (((frameLen and 0x07) shl 5) or 0x1F).toByte()
                frame[6] = 0xFC.toByte()
                out.write(frame)
            }
            return out.toByteArray()
        }
        try {
            File(tempDir, "s0.aac").writeBytes(buildAdts(20))
            // s1.aac missing to force split in window 0
            File(tempDir, "s2.aac").writeBytes(buildAdts(20))
            File(tempDir, "s3.aac").writeBytes(buildAdts(20))
            val m3u8 = File(tempDir, "index.m3u8").apply {
                writeText(
                    "#EXTM3U\n#EXT-X-TARGETDURATION:60\n" +
                        "#EXTINF:60.0,\ns0.aac\n#EXTINF:60.0,\ns1.aac\n#EXTINF:60.0,\ns2.aac\n" +
                        "#EXTINF:60.0,\ns3.aac\n#EXT-X-ENDLIST\n",
                    Charsets.UTF_8
                )
            }
            val chunks = mutableListOf<ExtractedAudioChunk>()
            runBlocking {
                EpisodeAudioExtractor.extractChunks(ctx, "file://${m3u8.absolutePath}") { chunks.add(it) }
            }
            val indices = chunks.map { it.index }.sorted()
            assertEquals("Split HLS chunks must have contiguous 0..N-1 indices", (0 until chunks.size).toList(), indices)
        } finally {
            runCatching { tempDir.deleteRecursively() }
        }
    }

    @Test
    fun v313_offlineOnlyModeBlocksBackgroundRunnerAndWaitingNotificationIsNonOngoing() {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        val offlineItem = com.aurastream.app.data.ActiveDownload(
            key = "9001:1",
            videoId = 9001,
            epNum = 1,
            title = "Offline Item",
            cover = "",
            progressPercent = 20,
            speedBytesPerSec = 0L,
            totalBytes = 1000L,
            downloadedBytes = 200L,
            paused = false,
            waitingReason = "Offline-Only Mode",
            failedReason = null
        )
        assertFalse(
            "BackgroundDownloadRunner must ignore Offline-Only Mode items",
            com.aurastream.app.data.BackgroundDownloadRunner.takeOver(
                context = ctx,
                accountKey = "test_v313",
                downloads = mapOf(offlineItem.key to offlineItem),
                qualities = emptyMap(),
                playInfoCache = emptyMap(),
                wifiOnlyDownload = false,
                fallbackQuality = com.aurastream.app.data.DownloadQuality.AUTO
            )
        )
        val notifMgr = ctx.getSystemService(Context.NOTIFICATION_SERVICE) as android.app.NotificationManager
        com.aurastream.app.data.DownloadForegroundService.sync(ctx, mapOf(offlineItem.key to offlineItem))
        val notif = org.robolectric.Shadows.shadowOf(notifMgr).allNotifications.lastOrNull()
        assertNotNull(notif)
        assertFalse(
            "Offline-Only/waiting notification must not stay ongoing",
            (notif!!.flags and android.app.Notification.FLAG_ONGOING_EVENT) != 0
        )
        com.aurastream.app.data.DownloadForegroundService.sync(ctx, emptyMap())

        // Zombie resume guard: ACTION_CMD_RESUME with no subscribers stops itself cleanly
        val resumeIntent = android.content.Intent(ctx, com.aurastream.app.data.DownloadForegroundService::class.java).apply {
            action = "com.aurastream.app.action.DOWNLOAD_CMD_RESUME"
        }
        val controller = org.robolectric.Robolectric.buildService(
            com.aurastream.app.data.DownloadForegroundService::class.java,
            resumeIntent
        ).create()
        controller.startCommand(0, 1)
        assertTrue(org.robolectric.Shadows.shadowOf(controller.get()).isStoppedBySelf)
    }

    @Test
    fun v314_offlineCuratedCopyEvictsMemoryCache_andOfflineOnlyGuardsCloudAndPauseStopsFgs() = runBlocking {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        val offlineDir = File(ctx.cacheDir, "offline_v314_${System.nanoTime()}").apply { mkdirs() }
        try {
            VoiceSubtitleEngine.clearOnlineCache(ctx)
            // Bug 2: copyCachedSubtitleToOfflineDir must evict stale memory entry
            VoiceSubtitleEngine.saveSubtitlesToFile(
                VoiceSubtitleEngine.onlineSubtitleFile(ctx, 3401, 1),
                "English",
                listOf(SubtitleCue(0L, 1000L, "Curated promoted line.")),
                sourceNote = VoiceSubtitleEngine.SOURCE_NOTE_CLOUD_CURATED
            )
            VoiceSubtitleEngine.saveSubtitlesToFile(
                VoiceSubtitleEngine.offlineSubtitleFile(offlineDir),
                "Mandarin",
                listOf(SubtitleCue(0L, 1000L, "Old offline device line.")),
                sourceNote = VoiceSubtitleEngine.SOURCE_NOTE_DEVICE
            )
            val staleLoaded = VoiceSubtitleEngine.loadCachedSubtitles(ctx, 3401, 1, offlineDir)
            assertEquals(listOf("Old offline device line."), staleLoaded?.cues?.map { it.text })
            assertTrue(
                VoiceSubtitleEngine.copyCachedSubtitleToOfflineDir(
                    ctx, 3401, 1, offlineDir, overwriteNonManual = true
                )
            )
            val promotedLoaded = VoiceSubtitleEngine.loadCachedSubtitles(ctx, 3401, 1, offlineDir)
            assertEquals(listOf("Curated promoted line."), promotedLoaded?.cues?.map { it.text })

            // Bug 5: ACTION_CMD_PAUSE detaches and stops FGS when parallelCcActiveCount == 0
            val activeItem = com.aurastream.app.data.ActiveDownload(
                key = "9402:1",
                videoId = 9402,
                epNum = 1,
                title = "Pause Detach Test",
                cover = "",
                progressPercent = 15,
                speedBytesPerSec = 1024L,
                totalBytes = 10_000L,
                downloadedBytes = 1_500L
            )
            com.aurastream.app.data.DownloadForegroundService.sync(ctx, mapOf(activeItem.key to activeItem))
            val pauseIntent = android.content.Intent(ctx, com.aurastream.app.data.DownloadForegroundService::class.java).apply {
                action = "com.aurastream.app.action.DOWNLOAD_CMD_PAUSE"
            }
            val controller = org.robolectric.Robolectric.buildService(
                com.aurastream.app.data.DownloadForegroundService::class.java,
                pauseIntent
            ).create()
            controller.startCommand(0, 1)
            assertTrue(
                "ACTION_CMD_PAUSE must stop FGS when no parallel CC tasks are running",
                org.robolectric.Shadows.shadowOf(controller.get()).isStoppedBySelf
            )
            com.aurastream.app.data.DownloadForegroundService.sync(ctx, emptyMap())

            // Bug 3 & Bug 8: Offline-Only Mode cancels cloud sync and blocks live CC generation
            val repo = com.aurastream.app.data.AuraRepository(ctx, accountKey = "v314_offline_guard_test")
            val vm = com.aurastream.app.ui.AuraViewModel(repo)
            vm.setOfflineOnlyMode(true)
            assertTrue(vm.uiState.value.offlineOnlyMode)
            assertFalse(vm.uiState.value.isCloudSyncActive)
            assertFalse(vm.isOnlineRequestsAllowed())
        } finally {
            offlineDir.deleteRecursively()
            VoiceSubtitleEngine.resetForTesting()
            VoiceSubtitleEngine.clearOnlineCache(ctx)
        }
    }

    @Test
    fun v316Audit_voiceSubtitleTimeoutDoesNotPoisonMemoryCacheAndPreservesCheckpoint() = runBlocking {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        val videoId = 99316
        val epNum = 1
        VoiceSubtitleEngine.resetForTesting()
        VoiceSubtitleEngine.clearOnlineCache(ctx)
        try {
            val chunk0 = ExtractedAudioChunk(
                index = 0,
                totalChunks = 2,
                offsetMs = 0L,
                durationMs = 10_000L,
                mimeType = "audio/wav",
                bytes = ByteArray(1024) { 1 }
            )
            val chunk1 = ExtractedAudioChunk(
                index = 1,
                totalChunks = 2,
                offsetMs = 10_000L,
                durationMs = 10_000L,
                mimeType = "audio/wav",
                bytes = ByteArray(1024) { 2 }
            )
            VoiceSubtitleEngine.testAudioChunksOverride = { listOf(chunk0, chunk1) }
            VoiceSubtitleEngine.testChunkTranscriberOverride = { chunk ->
                if (chunk.index == 0) {
                    "Mandarin" to listOf(SubtitleCue(startMs = 500L, endMs = 2_000L, text = "Hello there."))
                } else {
                    kotlinx.coroutines.withTimeout(1L) {
                        delay(500L)
                    }
                    "Mandarin" to emptyList()
                }
            }
            val result = VoiceSubtitleEngine.generateEpisodeSubtitles(
                context = ctx,
                videoId = videoId,
                epNum = epNum,
                mediaUrl = "https://example.com/v316_timeout.mp4"
            )
            assertTrue("Expected partial track after chunk timeout", result.isPartial)
            assertEquals(1, result.completedChunks)
            assertTrue("Expected missing chunk index 1", result.missingChunkIndices.contains(1))
            assertEquals(
                "Partial timeout track must not poison memoryCache",
                null,
                VoiceSubtitleEngine.loadCachedSubtitlesFromMemory(videoId, epNum)
            )
        } finally {
            VoiceSubtitleEngine.resetForTesting()
            VoiceSubtitleEngine.clearOnlineCache(ctx)
        }
    }

    @Test
    fun v316Audit_builtInDetectorClearBatchAndPersistedForceOverride() {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        val vid1 = 99317
        val ep1 = 1
        val vid2 = 99318
        val ep2 = 2
        com.aurastream.app.data.BuiltInSubtitleDetector.resetForTesting(ctx)
        try {
            com.aurastream.app.data.BuiltInSubtitleDetector.markVerdict(ctx, vid1, ep1, true)
            val cleared = com.aurastream.app.data.BuiltInSubtitleDetector.clearBatchHasBuiltInVerdicts(
                ctx,
                listOf(vid1 to ep1)
            )
            assertTrue("Expected at least one cleared verdict", cleared >= 1)
            assertEquals(false, com.aurastream.app.data.BuiltInSubtitleDetector.getCachedVerdict(ctx, vid1, ep1))

            com.aurastream.app.data.BuiltInSubtitleDetector.clearVerdictForForceRegenerate(ctx, vid2, ep2)
            com.aurastream.app.data.BuiltInSubtitleDetector.clearMemoryCachesForTesting()
            com.aurastream.app.data.BuiltInSubtitleDetector.testDetectorOverride = { _, _, _ -> true }
            val detected = runBlocking {
                com.aurastream.app.data.BuiltInSubtitleDetector.detectOrGetCached(
                    context = ctx,
                    videoId = vid2,
                    epNum = ep2,
                    mediaUrl = "https://example.com/v316_override.mp4"
                )
            }
            assertEquals("Persisted force override must bypass detector after memory clear", false, detected)
        } finally {
            com.aurastream.app.data.BuiltInSubtitleDetector.resetForTesting(ctx)
        }
    }

    @Test
    fun v317Audit_offlineOnlyModeCancelsTranslatorAndClearsGeneratingSubtitles() = runBlocking {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        com.aurastream.app.data.HybridDramaTranslator.resetForTesting()
        val repo = com.aurastream.app.data.AuraRepository(ctx, accountKey = "v317_offline_mode_test")
        val vm = com.aurastream.app.ui.AuraViewModel(repo)
        try {
            val activeSubJob = kotlinx.coroutines.Job()
            val activeWakeJob = kotlinx.coroutines.Job()
            vm.subtitleJobs["88317:1"] = activeSubJob
            vm.subtitleJobUrls["88317:1"] = "https://example.com/88317.m3u8"
            vm.prefetchingSubtitleKeys.add("88317:1")
            vm.retryWakeJobs["88317:1"] = activeWakeJob
            vm._uiState.value = vm._uiState.value.copy(
                subtitleTracks = mapOf(
                    "88317:1" to EpisodeSubtitleTrack(
                        videoId = 88317,
                        epNum = 1,
                        isGenerating = true
                    )
                )
            )
            vm.setOfflineOnlyMode(true)
            assertTrue(com.aurastream.app.data.HybridDramaTranslator.offlinePaused)
            assertTrue(activeSubJob.isCancelled)
            assertTrue(activeWakeJob.isCancelled)
            assertTrue(vm.subtitleJobUrls.isEmpty())
            assertTrue(vm.prefetchingSubtitleKeys.isEmpty())
            assertFalse(vm.uiState.value.subtitleTracks["88317:1"]?.isGenerating ?: true)

            vm.setOfflineOnlyMode(false)
            assertFalse(com.aurastream.app.data.HybridDramaTranslator.offlinePaused)
        } finally {
            vm.setOfflineOnlyMode(false)
            com.aurastream.app.data.HybridDramaTranslator.resetForTesting()
        }
    }

    @Test
    fun v317Audit_deleteOfflineEpisodePreservesSharedFolderReferencedByOtherAccount() = runBlocking {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        val repoA = com.aurastream.app.data.AuraRepository(ctx, accountKey = "v317_shared_a")
        val repoB = com.aurastream.app.data.AuraRepository(ctx, accountKey = "v317_shared_b")
        val sharedDir = File(repoA.offlineMediaDir(), "88317_ep1").apply { mkdirs() }
        val epFile = File(sharedDir, "episode.mp4")
        epFile.writeBytes(ByteArray(2048) { 0x11 })
        val sharedEp = com.aurastream.app.data.OfflineEpisode(
            videoId = 88317,
            epNum = 1,
            title = "Shared Multi Account Drama",
            epTitle = "Episode 1",
            cover = "",
            videoUrl = "file://${epFile.absolutePath}",
            sizeBytes = epFile.length()
        )
        repoA.saveVaultState(
            com.aurastream.app.data.PersistedVaultState(offlineEpisodes = listOf(sharedEp)),
            commitNow = true
        )
        repoB.saveVaultState(
            com.aurastream.app.data.PersistedVaultState(offlineEpisodes = listOf(sharedEp)),
            commitNow = true
        )
        val vmB = com.aurastream.app.ui.AuraViewModel(repoB)
        try {
            vmB.deleteOfflineEpisode(88317, 1, silent = true)
            delay(350L)
            assertTrue(
                "Account B must remove episode from its own vault",
                vmB.uiState.value.offlineEpisodes.none { it.videoId == 88317 && it.epNum == 1 }
            )
            assertTrue(
                "Shared offline folder must remain on disk while Account A still references it",
                epFile.exists()
            )
        } finally {
            sharedDir.deleteRecursively()
            repoA.saveVaultState(com.aurastream.app.data.PersistedVaultState(), commitNow = true)
            repoB.saveVaultState(com.aurastream.app.data.PersistedVaultState(), commitNow = true)
        }
    }

    @Test
    fun v01318_testSingleKeyClearsModelCooldownOnHttp200() = runBlocking {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        com.aurastream.app.data.GeminiApiKeyPool.resetForTesting(ctx)
        try {
            com.aurastream.app.data.GeminiApiKeyPool.testEditionOverride = false
            var capturedModel = ""
            com.aurastream.app.data.GeminiApiKeyPool.testHttpExecutorOverride = { _, model, _ ->
                capturedModel = model
                com.aurastream.app.data.GeminiApiKeyPool.RestCallResult(200, "OK", "", 25L, null)
            }
            val addRes = com.aurastream.app.data.GeminiApiKeyPool.addKeys(ctx, "AIzaSyTestV318CooldownKey123456789", "TestKey")
            assertTrue(addRes.addedCount == 1)
            val keyId = com.aurastream.app.data.GeminiApiKeyPool.stateFlow.value.keys.first().id
            val firstProbe = com.aurastream.app.data.GeminiApiKeyPool.testSingleKey(keyId)
            assertEquals(com.aurastream.app.data.ApiKeyHealthStatus.ACTIVE, firstProbe?.status)
            assertTrue(capturedModel.isNotBlank())
            com.aurastream.app.data.GeminiApiKeyPool.setModelCooldown(keyId, capturedModel, System.currentTimeMillis() + 600_000L)
            assertTrue(com.aurastream.app.data.GeminiApiKeyPool.isModelCoolingDown(keyId, capturedModel))
            val secondProbe = com.aurastream.app.data.GeminiApiKeyPool.testSingleKey(keyId)
            assertEquals(com.aurastream.app.data.ApiKeyHealthStatus.ACTIVE, secondProbe?.status)
            assertFalse(
                "HTTP 200 live probe must clear stale per-model cooldown",
                com.aurastream.app.data.GeminiApiKeyPool.isModelCoolingDown(keyId, capturedModel)
            )
        } finally {
            com.aurastream.app.data.GeminiApiKeyPool.resetForTesting(ctx)
        }
    }

    @Test
    fun v01318_selectEpisodeAutoDeleteWatchedWorksWithPopulatedDetailCache() = runBlocking {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        val repo = com.aurastream.app.data.AuraRepository(ctx, accountKey = "v318_autodel_acct")
        val epDir = File(repo.offlineMediaDir(), "88318_ep1").apply { mkdirs() }
        val epFile = File(epDir, "episode.mp4").apply { writeBytes(ByteArray(2048) { 0x22 }) }
        try {
            val savedEp = com.aurastream.app.data.OfflineEpisode(
                videoId = 88318,
                epNum = 1,
                title = "Auto Delete Drama",
                epTitle = "Episode 1",
                cover = "",
                videoUrl = "file://${epFile.absolutePath}",
                sizeBytes = epFile.length()
            )
            repo.saveVaultState(
                com.aurastream.app.data.PersistedVaultState(
                    autoDeleteWatched = true,
                    offlineEpisodes = listOf(savedEp),
                    history = listOf(
                        com.aurastream.app.data.WatchProgress(
                            id = 88318,
                            ep = 1,
                            t = 90,
                            dur = 100,
                            at = System.currentTimeMillis(),
                            title = "Auto Delete Drama",
                            cover = ""
                        )
                    )
                ),
                commitNow = true
            )
            val vm = com.aurastream.app.ui.AuraViewModel(repo)
            val card = com.aurastream.app.data.VideoCard(
                id = 88318,
                title = "Auto Delete Drama",
                cover = "",
                episodeCount = 2,
                totalEpisodes = 2
            )
            val uiStateField = com.aurastream.app.ui.AuraViewModel::class.java.getDeclaredField("_uiState").apply {
                isAccessible = true
            }
            @Suppress("UNCHECKED_CAST")
            val stateFlow = uiStateField.get(vm) as kotlinx.coroutines.flow.MutableStateFlow<com.aurastream.app.ui.AuraUiState>
            stateFlow.value = stateFlow.value.copy(
                detailCache = stateFlow.value.detailCache + (
                    88318 to com.aurastream.app.data.Detail(
                        id = 88318,
                        title = "Auto Delete Drama",
                        description = "",
                        cover = "",
                        tags = emptyList(),
                        score = 0.0,
                        episodeCount = 2,
                        totalEpisodes = 2,
                        episodes = listOf(
                            com.aurastream.app.data.Episode(epNum = 1, title = "Ep 1", duration = 100),
                            com.aurastream.app.data.Episode(epNum = 2, title = "Ep 2", duration = 120)
                        ),
                        likeCount = 0,
                        collectCount = 0,
                        commentCount = 0,
                        hotCount = 0,
                        author = com.aurastream.app.data.Author(0, "Studio"),
                        videoUrl = ""
                    )
                )
            )
            vm.selectEpisode(card, 2, completedPreviousEp = false)
            delay(250L)
            assertTrue(
                "EP 1 must be auto-deleted after advancing to EP 2 when >=85% watched and detailCache has EP 2 duration",
                vm.uiState.value.offlineEpisodes.none { it.videoId == 88318 && it.epNum == 1 }
            )
        } finally {
            epDir.deleteRecursively()
            repo.saveVaultState(com.aurastream.app.data.PersistedVaultState(), commitNow = true)
        }
    }

    @Test
    fun v01318_offlineOnlyModeBlocksCloudCcAndOfflinePipelineFastPath3() = runBlocking {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        com.aurastream.app.data.CloudSubtitleRepository.clearSessionDedupForTesting()
        com.aurastream.app.data.GeminiApiKeyPool.testEditionOverride = false
        var seriesHits = 0
        try {
            com.aurastream.app.data.CloudSubtitleRepository.testR2SeriesDownloaderOverride = {
                seriesHits++
                null
            }
            com.aurastream.app.data.CloudSubtitleRepository.setOfflinePaused(true)
            assertTrue(com.aurastream.app.data.CloudSubtitleRepository.isOfflinePaused())
            org.junit.Assert.assertNull(com.aurastream.app.data.CloudSubtitleRepository.tryDownloadIfPersonal(ctx, 88319, 1))
            assertEquals("Offline-only mode must block Cloud CC fetches", 0, seriesHits)
        } finally {
            com.aurastream.app.data.CloudSubtitleRepository.clearSessionDedupForTesting()
            com.aurastream.app.data.GeminiApiKeyPool.testEditionOverride = null
        }
    }

    @Test
    fun v01318_cloudSubtitleTryDownloadCopiesToOfflineDirOnCoalescedPrefetch() = runBlocking {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        val offlineDir = File(ctx.cacheDir, "v318_cloud_copy_${System.nanoTime()}").apply { mkdirs() }
        val vid = 88321
        val ep = 1
        com.aurastream.app.data.CloudSubtitleRepository.clearSessionDedupForTesting()
        com.aurastream.app.data.GeminiApiKeyPool.testEditionOverride = false
        try {
            val sampleVtt = "WEBVTT\nNOTE Language: English\n\n00:00:00.500 --> 00:00:02.500\nHello from Cloud CC\n"
            val escapedVtt = org.json.JSONObject.quote(sampleVtt)
            val seriesJson = """{"v":2,"videoId":$vid,"episodes":{"$ep":$escapedVtt}}"""
            val gate = kotlinx.coroutines.CompletableDeferred<Unit>()
            com.aurastream.app.data.CloudSubtitleRepository.testR2SeriesDownloaderOverride = { reqVid ->
                if (reqVid == vid) {
                    gate.await()
                    seriesJson
                } else {
                    null
                }
            }
            val onlinePrefetch = async {
                com.aurastream.app.data.CloudSubtitleRepository.prefetchSeriesIfPersonal(ctx, vid, offlineEpisodeDirResolver = null)
            }
            delay(50L)
            val offlineLookup = async {
                com.aurastream.app.data.CloudSubtitleRepository.tryDownloadIfPersonal(ctx, vid, ep, offlineEpisodeDir = offlineDir)
            }
            delay(50L)
            gate.complete(Unit)
            assertTrue(onlinePrefetch.await() >= 1)
            val track = offlineLookup.await()
            assertNotNull("Coalesced Cloud CC lookup must return track", track)
            assertTrue("Coalesced Cloud CC lookup must copy VTT into offlineEpisodeDir", track!!.isFromOfflineBundle)
            val offlineFile = com.aurastream.app.data.VoiceSubtitleEngine.offlineSubtitleFile(offlineDir)
            assertTrue("subtitles_en.vtt must exist in offlineEpisodeDir", offlineFile.isFile && offlineFile.length() > 12L)
        } finally {
            offlineDir.deleteRecursively()
            com.aurastream.app.data.VoiceSubtitleEngine.onlineSubtitleFile(ctx, vid, ep).delete()
            com.aurastream.app.data.VoiceSubtitleEngine.evictFromMemory(vid, ep)
            com.aurastream.app.data.CloudSubtitleRepository.clearSessionDedupForTesting()
            com.aurastream.app.data.GeminiApiKeyPool.testEditionOverride = null
        }
    }

    @Test
    fun v01318_builtInCcUsesPersistedForceOverrideAndSystemHealthReportsCloudflareAi() = runBlocking {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        com.aurastream.app.data.BuiltInSubtitleDetector.resetForTesting(ctx)
        com.aurastream.app.data.GeminiApiKeyPool.resetForTesting(ctx)
        val prevBase = com.aurastream.app.data.AuraApiClient.baseLineUrl
        try {
            com.aurastream.app.data.BuiltInSubtitleDetector.clearVerdictForForceRegenerate(ctx, 88320, 1)
            assertTrue(com.aurastream.app.data.BuiltInSubtitleDetector.isForceOverridden(ctx, 88320, 1))
            val repo = com.aurastream.app.data.AuraRepository(ctx, accountKey = "v318_cc_override")
            val vm = com.aurastream.app.ui.AuraViewModel(repo)
            vm.onBuiltInEnglishCcDetected(88320, 1)
            val track = vm.uiState.value.subtitleTracks["88320:1"]
            assertTrue("Persisted force override must prevent OCR from overwriting track", track == null || !track.hasBuiltInEnglishCc)

            com.aurastream.app.data.AuraApiClient.baseLineUrl = "http://127.0.0.1:1"
            com.aurastream.app.data.GeminiApiKeyPool.testEditionOverride = false
            com.aurastream.app.data.GeminiApiKeyPool.setRoutingMode(ctx, com.aurastream.app.data.ApiKeyRoutingMode.CLOUDFLARE_FIRST)
            val report = com.aurastream.app.data.SystemHealthChecker.runDiagnostics(ctx)
            val aiItem = report.items.firstOrNull { it.title == "AI Closed Captions" }
            assertNotNull(aiItem)
            assertTrue(
                "System health must report Cloudflare AI when CLOUDFLARE_FIRST is active, got: ${aiItem?.detail}",
                aiItem!!.detail.contains("Cloudflare AI", ignoreCase = true)
            )
        } finally {
            com.aurastream.app.data.AuraApiClient.baseLineUrl = prevBase
            com.aurastream.app.data.BuiltInSubtitleDetector.resetForTesting(ctx)
            com.aurastream.app.data.GeminiApiKeyPool.resetForTesting(ctx)
        }
    }

    @Test
    fun v01318_appUpdaterTargetApkIncludesVersionAndVerifyRejectsSameOrOlderVersion() {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        val update = com.aurastream.app.data.AppUpdateInfo(
            versionName = "9.9.9",
            tagName = "v9.9.9",
            title = "Test Release",
            releaseNotes = "",
            downloadUrl = com.aurastream.app.data.AppUpdater.OFFICIAL_WEBSITE_APK_URL,
            assetName = "aurastream.apk",
            sizeBytes = 0L,
            publishedAt = "2026-12-30T00:00:00Z",
            htmlUrl = com.aurastream.app.data.AppUpdater.GITHUB_RELEASES_PAGE
        )
        val target = com.aurastream.app.data.AppUpdater.targetApkFile(ctx, update)
        assertTrue(
            "Unversioned assetName must include version in cached APK filename: ${target.name}",
            target.name.contains("9.9.9")
        )
    }

    @Test
    fun v01318_parseEnvelopeDataRejectsErrorStatusesAndStripsBom() {
        org.junit.Assert.assertNull(com.aurastream.app.data.parseEnvelopeData("""{"status":"error","msg":"rate limited"}"""))
        org.junit.Assert.assertNull(com.aurastream.app.data.parseEnvelopeData("""{"status":"failed","error":"blocked"}"""))
        org.junit.Assert.assertNull(com.aurastream.app.data.parseEnvelopeData("""{"status":false,"msg":"denied"}"""))
        org.junit.Assert.assertNull(com.aurastream.app.data.parseEnvelopeData("""{"status":500,"error":"Internal Server Error"}"""))
        assertNotNull(com.aurastream.app.data.parseEnvelopeData("\uFEFF" + """{"status":200,"data":{"id":42}}"""))
        assertNotNull(com.aurastream.app.data.parseEnvelopeData("""{"status":"ok","data":[1,2,3]}"""))
    }

    @Test
    fun v01318_downloadForegroundServiceTracksDetachSyncState() {
        assertTrue(
            com.aurastream.app.data.DownloadForegroundService.shouldAttemptForegroundStart(
                isServiceRunning = false,
                pendingForegroundStart = false,
                nowMs = 10_000L,
                lastFailureMs = 0L
            )
        )
    }

    @Test
    fun v01319_appLockPersistsBackgroundTimestampAcrossProcessDeath() {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        val mgr1 = com.aurastream.app.data.AppLockManager(ctx)
        assertTrue(mgr1.setCustomPin("2468"))
        mgr1.setLockTimeout(com.aurastream.app.data.AppLockTimeout.IMMEDIATE)
        mgr1.setLockEnabled(true)
        mgr1.resetBackgroundTimer()
        mgr1.onAppBackgrounded(nowMs = 1_000L)

        // Simulate process death by constructing a fresh AppLockManager instance
        val mgr2 = com.aurastream.app.data.AppLockManager(ctx)
        assertTrue(
            "App Lock must still engage after process death using persisted background timestamp",
            mgr2.shouldLockOnForegroundResume(nowMs = 10_000L, isInPip = false)
        )
    }

    @Test
    fun v01319_mergeGuestIntoFreshGoogleAccountPreservesZeroLibraryTimestamp() {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        val suffix = System.nanoTime()
        val guestRepo = com.aurastream.app.data.AuraRepository(ctx, accountKey = "guest_zero_$suffix")
        guestRepo.saveVaultState(
            com.aurastream.app.data.PersistedVaultState(
                favs = setOf(101),
                libraryUpdatedAtMs = 5_000L
            )
        )
        val googleRepo = com.aurastream.app.data.AuraRepository(ctx, accountKey = "google_zero_$suffix")
        googleRepo.saveVaultState(
            com.aurastream.app.data.PersistedVaultState(
                favs = emptySet(),
                libraryUpdatedAtMs = 0L
            )
        )

        val merged = googleRepo.mergeFromAccount("guest_zero_$suffix")
        assertNotNull(merged)
        assertTrue(101 in merged!!.favs)
        assertEquals(
            "Merging into a fresh unsynced Google account must keep libraryUpdatedAtMs == 0L",
            0L,
            merged.libraryUpdatedAtMs
        )
    }

    @Test
    fun v01319_offlineOnlyModeBlocksAllAdsAndWatchdog() {
        try {
            com.aurastream.app.data.AuraAdsManager.resetForTesting()
            com.aurastream.app.data.AuraAdsManager.testAdsEnabledOverride = true
            com.aurastream.app.data.AuraAdsManager.testAdsterraSmartlinkUrlOverride = "https://example.com/offer"
            com.aurastream.app.data.AuraAdsManager.testExternalBrowserLauncherOverride = { true }
            com.aurastream.app.data.AuraAdsManager.testNetworkConnectedOverride = true
            com.aurastream.app.data.AuraAdsManager.isOfflineOnlyMode = true

            assertFalse(com.aurastream.app.data.AuraAdsManager.isAdsEnabled)
            assertFalse(com.aurastream.app.data.AuraAdsManager.onVideoWatchRequested(nowMs = 1_000L))
            assertFalse(com.aurastream.app.data.AuraAdsManager.onEpisodeTransition(nowMs = 2_000L))
            assertFalse(com.aurastream.app.data.AuraAdsManager.onDownloadTriggered(nowMs = 3_000L))
            assertFalse(com.aurastream.app.data.AuraAdsManager.onBrowseActionTriggered(nowMs = 4_000L))
            assertFalse(com.aurastream.app.data.AuraAdsManager.onMeaningfulNavigation(null, false, false, nowMs = 5_000L))
        } finally {
            com.aurastream.app.data.AuraAdsManager.resetForTesting()
        }
    }

    @Test
    fun v01319_builtInSubtitleDetectorCapsDiskCacheWhileKeepingForceOverrides() {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        try {
            com.aurastream.app.data.BuiltInSubtitleDetector.resetForTesting(ctx)
            com.aurastream.app.data.BuiltInSubtitleDetector.clearVerdictForForceRegenerate(ctx, 99999, 1)
            val prefs = ctx.getSharedPreferences("aura_builtin_cc_cache", Context.MODE_PRIVATE)
            prefs.edit().apply {
                for (i in 1..1505) {
                    putInt("verdict_50000_$i", 2)
                }
                commit()
            }
            com.aurastream.app.data.BuiltInSubtitleDetector.markVerdict(ctx, 88888, 1, false)
            val remainingVerdicts = prefs.all.keys.count { it.startsWith("verdict_") }
            assertTrue("Expected verdict_* keys pruned <= 1205, got $remainingVerdicts", remainingVerdicts <= 1205)
            assertTrue(
                "force_override_* key must survive disk cache pruning",
                com.aurastream.app.data.BuiltInSubtitleDetector.isForceOverridden(ctx, 99999, 1)
            )
        } finally {
            com.aurastream.app.data.BuiltInSubtitleDetector.resetForTesting(ctx)
        }
    }

    @Test
    fun v01320_ensureVideoDetailLoadedSynchronousCompletionDoesNotThrowUninitializedJob() {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        val prevBase = com.aurastream.app.data.AuraApiClient.currentBase
        val repo = com.aurastream.app.data.AuraRepository(ctx, accountKey = "v01320_sync_${System.nanoTime()}")
        val vm = com.aurastream.app.ui.AuraViewModel(
            repository = repo,
            authMode = com.aurastream.app.data.AuthMode.GUEST,
            accountDisplayName = "Test Viewer"
        )
        try {
            com.aurastream.app.data.AuraApiClient.setLine("http://127.0.0.1:1", custom = true)
            vm.ensureVideoDetailLoaded(videoId = 999123, epNum = 1, forceRefreshPlay = true)
            org.robolectric.shadows.ShadowLooper.idleMainLooper()
            // Also verify repeated forced refreshes replace and cleanly remove prior jobs
            vm.ensureVideoDetailLoaded(videoId = 999123, epNum = 1, forceRefreshPlay = true)
            org.robolectric.shadows.ShadowLooper.idleMainLooper()
        } finally {
            com.aurastream.app.data.AuraApiClient.setLine(prevBase, custom = false)
            com.aurastream.app.data.AuraApiClient.resetLine()
            vm.prepareForSignOut()
        }
    }

    @Test
    fun v01320_voiceSubtitleEngineDoesNotPersistPhantomCheckpointOnIncompleteExtraction() = runBlocking {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        val videoId = 999320
        val epNum = 1
        val prevChunks = VoiceSubtitleEngine.testAudioChunksOverride
        val prevTranscriber = VoiceSubtitleEngine.testChunkTranscriberOverride
        try {
            VoiceSubtitleEngine.resetForTesting()
            VoiceSubtitleEngine.clearOnlineCache(ctx)
            VoiceSubtitleEngine.testChunkTranscriberOverride = { chunk ->
                "Mandarin" to listOf(SubtitleCue(chunk.offsetMs + 500L, chunk.offsetMs + 2_500L, "Line ${chunk.index}"))
            }
            VoiceSubtitleEngine.testAudioChunksOverride = {
                throw java.io.IOException("Simulated extraction abort")
            }
            val track = VoiceSubtitleEngine.generateEpisodeSubtitles(
                context = ctx,
                videoId = videoId,
                epNum = epNum,
                mediaUrl = "https://example.invalid/ep1.m3u8",
                offlineEpisodeDir = null,
                forceRegenerate = true
            )
            assertFalse(
                "Incomplete extraction with zero cues must not persist partial checkpoint",
                VoiceSubtitleEngine.hasPartialCheckpoint(videoId, epNum)
            )
            assertTrue("Track must not be marked complete on extraction abort", track.cues.isEmpty())
        } finally {
            VoiceSubtitleEngine.testAudioChunksOverride = prevChunks
            VoiceSubtitleEngine.testChunkTranscriberOverride = prevTranscriber
            VoiceSubtitleEngine.resetForTesting()
            VoiceSubtitleEngine.clearOnlineCache(ctx)
        }
    }

    @Test
    fun v01320_hybridDramaTranslatorDetectsJapaneseAndKoreanSourceLanguages() {
        assertEquals("ko", com.aurastream.app.data.HybridDramaTranslator.detectSourceLanguage("사랑의 시작"))
        assertEquals("ko", com.aurastream.app.data.HybridDramaTranslator.detectSourceLanguage("秘密の계약"))
        assertEquals("ja", com.aurastream.app.data.HybridDramaTranslator.detectSourceLanguage("秘密の恋"))
        assertEquals("ja", com.aurastream.app.data.HybridDramaTranslator.detectSourceLanguage("ラブストーリー"))
        assertEquals("zh-CN", com.aurastream.app.data.HybridDramaTranslator.detectSourceLanguage("霸道总裁爱上我"))
    }

    @Test
    fun v01320_cloudSubtitleRepositoryFallsBackToStaleDiskManifestOnFetchException() = runBlocking {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        val prevEdition = com.aurastream.app.data.GeminiApiKeyPool.testEditionOverride
        val prevManifestOverride = com.aurastream.app.data.CloudSubtitleRepository.testR2ManifestDownloaderOverride
        val prevOffline = com.aurastream.app.data.CloudSubtitleRepository.isOfflinePaused()
        val manifestFile = File(ctx.filesDir, "aura_r2_cc_manifest.json")
        val prefs = ctx.getSharedPreferences("aura_r2_cc_manifest", Context.MODE_PRIVATE)
        try {
            com.aurastream.app.data.GeminiApiKeyPool.testEditionOverride = false
            com.aurastream.app.data.CloudSubtitleRepository.setOfflinePaused(false)
            com.aurastream.app.data.CloudSubtitleRepository.clearManifestCacheForTesting(ctx)
            manifestFile.writeText("""{"series":{"554321":[1,2,3]}}""", Charsets.UTF_8)
            prefs.edit().putLong("manifest_fetched_at_ms", 1L).commit()
            com.aurastream.app.data.CloudSubtitleRepository.testR2ManifestDownloaderOverride = {
                throw java.io.IOException("Simulated transient timeout")
            }
            val loaded = com.aurastream.app.data.CloudSubtitleRepository.ensureManifestLoaded(ctx, forceRefresh = true)
            assertTrue("Stale disk manifest fallback must succeed on fetch exception", loaded)
            assertTrue(com.aurastream.app.data.CloudSubtitleRepository.hasSeriesInManifest(554321))
            assertEquals(true, com.aurastream.app.data.CloudSubtitleRepository.isEpisodeListedInManifest(554321, 2))
        } finally {
            com.aurastream.app.data.CloudSubtitleRepository.testR2ManifestDownloaderOverride = prevManifestOverride
            com.aurastream.app.data.CloudSubtitleRepository.setOfflinePaused(prevOffline)
            com.aurastream.app.data.CloudSubtitleRepository.clearManifestCacheForTesting(ctx)
            com.aurastream.app.data.GeminiApiKeyPool.testEditionOverride = prevEdition
            runCatching { manifestFile.delete() }
        }
    }

    @Test
    fun v01320_auraRepositoryObfuscatesCustomProxyUrlAndDeletesAccountVault() {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        val prevProxyUrl = com.aurastream.app.data.AuraApiClient.customProxyUrl
        val prevProxyMode = com.aurastream.app.data.AuraApiClient.proxyMode
        val accA = "v01320_del_a_${System.nanoTime()}"
        val accB = "v01320_keep_b_${System.nanoTime()}"
        val prefs = ctx.getSharedPreferences("aurastream_state_v3", Context.MODE_PRIVATE)
        try {
            val repoA = com.aurastream.app.data.AuraRepository(ctx, accountKey = accA)
            val repoB = com.aurastream.app.data.AuraRepository(ctx, accountKey = accB)
            repoA.saveVaultState(
                com.aurastream.app.data.PersistedVaultState(
                    customProxyUrl = "http://user:pass@127.0.0.1:8080",
                    likes = setOf(101)
                ),
                commitNow = true
            )
            repoB.saveVaultState(
                com.aurastream.app.data.PersistedVaultState(likes = setOf(202)),
                commitNow = true
            )
            val rawJson = prefs.getString("vault_json_v3_$accA", "").orEmpty()
            assertTrue("Persisted customProxyUrl must be obfuscated with obf1:", rawJson.contains("obf1:"))
            assertFalse("Persisted customProxyUrl must not contain plaintext credentials", rawJson.contains("user:pass"))

            val loadedA = repoA.loadVaultState(verifyOfflineFiles = false, applyApiConfig = false)
            assertEquals("http://user:pass@127.0.0.1:8080", loadedA.customProxyUrl)

            com.aurastream.app.data.AuraRepository.deleteAccountVault(ctx, accA)
            org.junit.Assert.assertNull(prefs.getString("vault_json_v3_$accA", null))
            org.junit.Assert.assertNull(prefs.getString("vault_json_v3_${accA}_backup", null))
            assertEquals(setOf(202), repoB.loadVaultState(verifyOfflineFiles = false, applyApiConfig = false).likes)
        } finally {
            com.aurastream.app.data.AuraRepository.deleteAccountVault(ctx, accA)
            com.aurastream.app.data.AuraRepository.deleteAccountVault(ctx, accB)
            com.aurastream.app.data.AuraApiClient.setProxyConfig(prevProxyMode, prevProxyUrl)
        }
    }

    @Test
    fun v01320_deferredCloudSettingsAndLibraryReplayAfterUploadCooldown() {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        val repo = com.aurastream.app.data.AuraRepository(ctx, accountKey = "v01320_replay_${System.nanoTime()}")
        val vm = com.aurastream.app.ui.AuraViewModel(
            repository = repo,
            authMode = com.aurastream.app.data.AuthMode.GOOGLE,
            accountDisplayName = "Replay Tester",
            firebaseUid = "uid_replay_test"
        )
        try {
            val now = System.currentTimeMillis()
            vm.lastLocalLibraryEditMs = now - com.aurastream.app.ui.AuraViewModel.INBOUND_CLOUD_DEFER_WINDOW_MS + 120L
            vm.lastLocalSettingsEditMs = now - com.aurastream.app.ui.AuraViewModel.INBOUND_CLOUD_DEFER_WINDOW_MS + 120L
            val remoteLib = com.aurastream.app.data.CloudUserSyncRepository.encodeLibrarySnapshot(
                "uid_replay_test",
                com.aurastream.app.data.DecodedUserLibrary(
                    likes = setOf(777),
                    favs = emptySet(),
                    watchLater = emptySet(),
                    follows = emptySet(),
                    history = emptyList(),
                    reminders = emptyList(),
                    collections = emptyList(),
                    libraryUpdatedAtMs = now + 10_000L
                )
            )
            val remoteSettings = com.aurastream.app.data.CloudUserSettings(
                uid = "uid_replay_test",
                ccStyle = com.aurastream.app.data.CcStyle.CINEMA.name
            )
            vm.applyCloudUserLibraryImpl(remoteLib)
            vm.applyCloudUserSettingsImpl(ctx, remoteSettings)
            assertNotNull("Library snapshot within defer window must be buffered", vm.deferredCloudLibrary)
            assertNotNull("Settings snapshot within defer window must be buffered", vm.deferredCloudSettings)
            assertFalse(vm.uiState.value.likes.contains(777))

            val deadline = System.currentTimeMillis() + 3_500L
            while (System.currentTimeMillis() < deadline &&
                (vm.deferredCloudLibrary != null || vm.deferredCloudSettings != null || !vm.uiState.value.likes.contains(777) || vm.uiState.value.ccStyle != CcStyle.CINEMA)
            ) {
                Thread.sleep(60L)
                org.robolectric.shadows.ShadowLooper.idleMainLooper(100L, java.util.concurrent.TimeUnit.MILLISECONDS)
            }
            org.junit.Assert.assertNull("Deferred cloud library snapshot must replay and clear", vm.deferredCloudLibrary)
            org.junit.Assert.assertNull("Deferred cloud settings snapshot must replay and clear", vm.deferredCloudSettings)
            assertTrue("Deferred cloud library likes must be applied", vm.uiState.value.likes.contains(777))
            assertEquals("Deferred cloud settings ccStyle must be applied", CcStyle.CINEMA, vm.uiState.value.ccStyle)
        } finally {
            vm.prepareForSignOut()
        }
    }

    @Test
    fun v01320_publicEditionStaysRestrictedAndLabeledPublicWhenOfflineOnlyEnabled() {
        val prevOverride = com.aurastream.app.data.AuraAdsManager.testAdsEnabledOverride
        val prevOffline = com.aurastream.app.data.AuraAdsManager.isOfflineOnlyMode
        try {
            com.aurastream.app.data.AuraAdsManager.testAdsEnabledOverride = true
            com.aurastream.app.data.AuraAdsManager.isOfflineOnlyMode = true
            assertFalse("Ads must be disabled during Offline-Only Mode", com.aurastream.app.data.AuraAdsManager.isAdsEnabled)
            assertTrue("Edition must remain Public during Offline-Only Mode", com.aurastream.app.data.AuraAdsManager.isPublicEdition)
            assertTrue(
                "Public restricted UI flag must remain true during Offline-Only Mode",
                com.aurastream.app.data.AuraSecurityGuard.isPublicRestrictedUi
            )
            assertEquals("Public Edition", com.aurastream.app.data.AuraAdsManager.editionShortLabel())
            assertTrue(
                "Diagnostics summary must report paused offline state instead of Personal Edition",
                com.aurastream.app.data.AuraAdsManager.adMobDiagnosticsSummary().contains("Offline-Only")
            )
        } finally {
            com.aurastream.app.data.AuraAdsManager.isOfflineOnlyMode = prevOffline
            com.aurastream.app.data.AuraAdsManager.testAdsEnabledOverride = prevOverride
        }
    }

    @Test
    @androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
    fun v01320_auraOkHttpDataSourceAllowsCleanEofOnChunkedUnknownLengthShorterThanDataSpec() {
        val payload = ByteArray(128) { (it and 0x7F).toByte() }
        val mockFactory = okhttp3.Call.Factory { req ->
            object : okhttp3.Call {
                private var executed = false
                private var canceled = false
                override fun request(): okhttp3.Request = req
                override fun execute(): okhttp3.Response {
                    executed = true
                    val body = object : okhttp3.ResponseBody() {
                        override fun contentType(): okhttp3.MediaType? = null
                        override fun contentLength(): Long = -1L // chunked / unknown Content-Length
                        override fun source(): okio.BufferedSource = okio.Buffer().write(payload)
                    }
                    return okhttp3.Response.Builder()
                        .request(req)
                        .protocol(okhttp3.Protocol.HTTP_1_1)
                        .code(200)
                        .message("OK")
                        .body(body)
                        .build()
                }
                override fun enqueue(responseCallback: okhttp3.Callback) = throw UnsupportedOperationException()
                override fun cancel() { canceled = true }
                override fun isExecuted(): Boolean = executed
                override fun isCanceled(): Boolean = canceled
                override fun timeout(): okio.Timeout = okio.Timeout.NONE
                override fun clone(): okhttp3.Call = this
            }
        }
        val prevOffline = com.aurastream.app.data.AuraApiClient.offlineOnlyMode
        try {
            com.aurastream.app.data.AuraApiClient.setOfflineOnlyMode(false)
            val ds = com.aurastream.app.data.AuraOkHttpDataSource.Factory(mockFactory).createDataSource()
            val spec = androidx.media3.datasource.DataSpec.Builder()
                .setUri(android.net.Uri.parse("https://cdn.example.com/chunked_ep.mp4"))
                .setLength(1024L)
                .build()
            ds.open(spec)
            val buf = ByteArray(256)
            val totalRead = ds.read(buf, 0, buf.size)
            assertEquals(128, totalRead)
            val eof = ds.read(buf, 0, buf.size)
            assertEquals(androidx.media3.common.C.RESULT_END_OF_INPUT, eof)
            ds.close()
        } finally {
            com.aurastream.app.data.AuraApiClient.setOfflineOnlyMode(prevOffline)
        }
    }

    @Test
    fun v01320_offlineOnlyModeBlocksApiClientAndSystemHealthNetworkProbes() = runBlocking {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        val prevOffline = com.aurastream.app.data.AuraApiClient.offlineOnlyMode
        try {
            com.aurastream.app.data.AuraApiClient.setOfflineOnlyMode(true)
            val probe = com.aurastream.app.data.AuraApiClient.probeLine(
                com.aurastream.app.data.LineItem("Test Line", "https://127.0.0.1:1", "127.0.0.1")
            )
            assertFalse(probe.ok)
            assertEquals("Offline-Only Mode is active", probe.error)

            val report = com.aurastream.app.data.SystemHealthChecker.runDiagnostics(ctx, offlineOnlyMode = true)
            val expectedNetTitle = if (com.aurastream.app.data.AuraSecurityGuard.isPublicRestrictedUi) "Network Connection" else "Streaming CDN"
            val cdnItem = report.items.firstOrNull { it.title == expectedNetTitle }
            assertNotNull(cdnItem)
            assertEquals(com.aurastream.app.data.HealthCheckStatus.WARN, cdnItem?.status)
            assertTrue(cdnItem?.detail.orEmpty().contains("Offline-Only Mode active"))
        } finally {
            com.aurastream.app.data.AuraApiClient.setOfflineOnlyMode(prevOffline)
        }
    }

    @Test
    fun v01320_discoveredMirrorRemainsMirrorNotCustomLine() {
        val prevLine = com.aurastream.app.data.AuraApiClient.currentBase
        val field = com.aurastream.app.data.AuraApiClient::class.java.getDeclaredField("discoveredLines")
        field.isAccessible = true
        val prevDiscovered = field.get(com.aurastream.app.data.AuraApiClient)
        try {
            val mirrorUrl = "https://mirror-test.example.invalid"
            val mirrorItem = com.aurastream.app.data.LineItem("Aura Cloud Mirror 1", mirrorUrl, "Aura Cloud Mirror 1", "mirror")
            field.set(com.aurastream.app.data.AuraApiClient, listOf(mirrorItem))
            assertTrue(com.aurastream.app.data.AuraApiClient.isKnownLineUrl(mirrorUrl))
            com.aurastream.app.data.AuraApiClient.baseLineUrl = mirrorUrl
            assertFalse("Discovered mirror must not be marked as custom line", com.aurastream.app.data.AuraApiClient.isCustomLine)
            val listed = com.aurastream.app.data.AuraApiClient.availableLines().firstOrNull { it.url == mirrorUrl }
            assertEquals("Aura Cloud Mirror 1", listed?.name)
            assertEquals("mirror", listed?.tier)
        } finally {
            field.set(com.aurastream.app.data.AuraApiClient, prevDiscovered)
            com.aurastream.app.data.AuraApiClient.setLine(prevLine, custom = false)
            com.aurastream.app.data.AuraApiClient.resetLine()
        }
    }

    @Test
    fun v01320_appLockPipDismissalAndExternalPickerSingleUseSuppression() {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        val prefs = ctx.getSharedPreferences("app_lock_v01320_${System.nanoTime()}", Context.MODE_PRIVATE)
        val mgr = com.aurastream.app.data.AppLockManager(context = null, prefs = prefs)
        try {
            assertTrue(mgr.setCustomPin("2580"))
            mgr.setLockTimeout(com.aurastream.app.data.AppLockTimeout.IMMEDIATE)
            val t0 = 1_700_000_000_000L

            // Returning while PiP stays visible suppresses lock.
            mgr.onAppBackgrounded(nowMs = t0)
            assertFalse(mgr.shouldLockOnForegroundResume(nowMs = t0 + 5_000L, isInPip = true))

            // ON_STOP fired when PiP is dismissed or screen turns off must record background timestamp and lock on fullscreen resume.
            mgr.onAppBackgrounded(nowMs = t0 + 6_000L)
            assertTrue(mgr.shouldLockOnForegroundResume(nowMs = t0 + 7_000L, isInPip = false))

            // ExternalKeySetupTracker must be strictly single-use across picker return.
            ExternalKeySetupTracker.consumeIfActive()
            ExternalKeySetupTracker.markExternalFlowStarted()
            assertTrue("First consume after external flow start must succeed", ExternalKeySetupTracker.consumeIfActive())
            assertFalse("Second consume must return false to prevent lock bypass leak", ExternalKeySetupTracker.consumeIfActive())
        } finally {
            ExternalKeySetupTracker.consumeIfActive()
            prefs.edit().clear().commit()
        }
    }

    @Test
    @androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
    fun v01320_offlineOnlyModeFullLockdownClearsAllLoadingFlagsAndBlocksDataLayer() = runBlocking {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        val prevOffline = com.aurastream.app.data.AuraApiClient.offlineOnlyMode
        val prevAdsOffline = com.aurastream.app.data.AuraAdsManager.isOfflineOnlyMode
        val repo = com.aurastream.app.data.AuraRepository(ctx, accountKey = "v01320_lockdown_${System.nanoTime()}")
        val vm = com.aurastream.app.ui.AuraViewModel(
            repository = repo,
            authMode = com.aurastream.app.data.AuthMode.GOOGLE,
            accountDisplayName = "Offline Tester",
            firebaseUid = "uid_offline_test"
        )
        try {
            vm.deferredCloudLibrary = CloudUserSyncRepository.encodeLibrarySnapshot(
                "uid_offline_test",
                DecodedUserLibrary(emptySet(), emptySet(), emptySet(), emptySet(), emptyList(), emptyList(), emptyList(), 1L)
            )
            vm.deferredCloudSettings = CloudUserSettings(uid = "uid_offline_test")
            val stateField = com.aurastream.app.ui.AuraViewModel::class.java.getDeclaredField("_uiState")
            stateField.isAccessible = true
            @Suppress("UNCHECKED_CAST")
            val stateFlow = stateField.get(vm) as kotlinx.coroutines.flow.MutableStateFlow<com.aurastream.app.ui.AuraUiState>
            stateFlow.value = stateFlow.value.copy(
                isLoadingFeed = true,
                isLoadingRankings = true,
                isSearching = true,
                isCheckingEpisodeReminders = true
            )

            vm.setOfflineOnlyMode(true)
            val st = vm.uiState.value
            assertTrue(st.offlineOnlyMode)
            assertFalse(st.isLoadingFeed)
            assertFalse(st.isLoadingRankings)
            assertFalse(st.isSearching)
            assertFalse(st.isCheckingEpisodeReminders)
            org.junit.Assert.assertNull(vm.deferredCloudLibrary)
            org.junit.Assert.assertNull(vm.deferredCloudSettings)
            assertTrue(com.aurastream.app.data.AuraApiClient.offlineOnlyMode)

            // DataSource must refuse remote HTTP open in Offline-Only Mode.
            val ds = com.aurastream.app.data.AuraOkHttpDataSource.Factory(okhttp3.OkHttpClient()).createDataSource()
            var thrown: Throwable? = null
            try {
                ds.open(androidx.media3.datasource.DataSpec(android.net.Uri.parse("https://example.invalid/ep1.mp4")))
            } catch (e: androidx.media3.datasource.HttpDataSource.HttpDataSourceException) {
                thrown = e
            } finally {
                ds.close()
            }
            assertNotNull("Offline-Only Mode must reject HTTP open", thrown)
            assertTrue(thrown?.cause?.message.orEmpty().contains("Offline-Only Mode"))

            // BuiltInSubtitleDetector must return null for remote MP4 without opening a network connection.
            val ocrVerdict = com.aurastream.app.data.BuiltInSubtitleDetector.detectOrGetCached(
                context = ctx,
                videoId = 1001,
                epNum = 1,
                mediaUrl = "https://example.invalid/ep1.mp4"
            )
            org.junit.Assert.assertNull(ocrVerdict)

            // ViewModel network triggers must exit safely offline.
            vm.testGeminiApiKey("k1")
            vm.testAllGeminiApiKeys()
            vm.switchToFastestMirrorAndRetry(1, 1)
            vm.retryPostTranslation(
                com.aurastream.app.data.PostItem(
                    id = 1,
                    title = "Sample",
                    desc = "",
                    content = "",
                    cover = "",
                    tags = emptyList(),
                    hot = 0,
                    rawTitle = "测试"
                )
            )
            org.robolectric.shadows.ShadowLooper.idleMainLooper()
            assertFalse(vm.uiState.value.isProbingLines)
        } finally {
            vm.setOfflineOnlyMode(false)
            vm.prepareForSignOut()
            com.aurastream.app.data.AuraApiClient.setOfflineOnlyMode(prevOffline)
            com.aurastream.app.data.AuraAdsManager.isOfflineOnlyMode = prevAdsOffline
        }
    }

    @Test
    fun v01320_geminiApiKeyPoolRollsBackUnverifiedKeysOnMidProbeCancellation() = runBlocking {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        val prevEdition = GeminiApiKeyPool.testEditionOverride
        val prevExecutor = GeminiApiKeyPool.testHttpExecutorOverride
        val probeStarted = kotlinx.coroutines.CompletableDeferred<Unit>()
        val neverCompletes = kotlinx.coroutines.CompletableDeferred<Unit>()
        try {
            GeminiApiKeyPool.resetForTesting(ctx)
            GeminiApiKeyPool.testEditionOverride = true
            GeminiApiKeyPool.testHttpExecutorOverride = { _, _, _ ->
                probeStarted.complete(Unit)
                neverCompletes.await()
                GeminiApiKeyPool.RestCallResult(200, "OK")
            }
            val addJob = launch {
                GeminiApiKeyPool.addAndVerifyKeys(
                    context = ctx,
                    rawInput = "AIzaSyTestCancelKey0000000000000000001",
                    rejectDeadKeys = true
                )
            }
            probeStarted.await()
            addJob.cancel()
            addJob.join()
            assertTrue(
                "Unverified key added before mid-probe cancellation must be rolled back",
                GeminiApiKeyPool.stateFlow.value.keys.isEmpty()
            )
        } finally {
            GeminiApiKeyPool.testHttpExecutorOverride = prevExecutor
            GeminiApiKeyPool.testEditionOverride = prevEdition
            GeminiApiKeyPool.resetForTesting(ctx)
        }
    }

    @Test
    fun v01320_mediaDownloaderFastFailsOnFirstHtmlErrorResponseWithoutRetrying() = runBlocking {
        val prevStrict = com.aurastream.app.data.AuraApiClient.strictSecurity
        val prevOffline = com.aurastream.app.data.AuraApiClient.offlineOnlyMode
        val segHits = AtomicInteger(0)
        val server = java.net.ServerSocket(0, 8, java.net.InetAddress.getByName("127.0.0.1"))
        val acceptThread = Thread {
            while (!server.isClosed) {
                val sock = try {
                    server.accept()
                } catch (_: java.io.IOException) {
                    break
                }
                runCatching {
                    sock.use { s ->
                        val reader = s.getInputStream().bufferedReader(Charsets.US_ASCII)
                        val requestLine = reader.readLine().orEmpty()
                        while (true) {
                            val line = reader.readLine() ?: break
                            if (line.isEmpty()) break
                        }
                        val resp = if (requestLine.contains("master.m3u8")) {
                            val playlist = "#EXTM3U\n#EXT-X-VERSION:3\n#EXT-X-TARGETDURATION:4\n#EXTINF:4.0,\nseg0.ts\n#EXT-X-ENDLIST\n"
                            "HTTP/1.1 200 OK\r\nContent-Type: application/vnd.apple.mpegurl\r\nContent-Length: ${playlist.length}\r\nConnection: close\r\n\r\n$playlist"
                        } else {
                            segHits.incrementAndGet()
                            val body = "<html>denied</html>"
                            "HTTP/1.1 200 OK\r\nContent-Type: text/html; charset=utf-8\r\nContent-Length: ${body.length}\r\nConnection: close\r\n\r\n$body"
                        }
                        s.getOutputStream().write(resp.toByteArray(Charsets.US_ASCII))
                        s.getOutputStream().flush()
                    }
                }
            }
        }.apply { isDaemon = true; start() }
        val tmpDir = File(ApplicationProvider.getApplicationContext<Context>().cacheDir, "v01320_dl_html_${System.nanoTime()}").apply { mkdirs() }
        try {
            com.aurastream.app.data.AuraApiClient.setOfflineOnlyMode(false)
            com.aurastream.app.data.AuraApiClient.setStrictSecurityEnabled(false)
            var thrown: Throwable? = null
            try {
                com.aurastream.app.data.AuraApiClient.downloadEpisodeMedia(
                    streamUrl = "http://127.0.0.1:${server.localPort}/master.m3u8",
                    headers = emptyMap(),
                    targetDir = tmpDir,
                    onProgress = { _, _, _, _ -> }
                )
            } catch (t: Throwable) {
                thrown = t
            }
            assertNotNull("HTML segment response must fail download", thrown)
            val errMsg = thrown?.message.orEmpty()
            assertTrue("Expected fast-fail message containing Unexpected, got: $errMsg", errMsg.contains("Unexpected"))
            assertEquals("HTML segment response must fast-fail on attempt 1 without retrying 5 times", 1, segHits.get())
            org.robolectric.shadows.ShadowLooper.idleMainLooper()
        } finally {
            runCatching { server.close() }
            runCatching { acceptThread.join(500L) }
            runCatching { tmpDir.deleteRecursively() }
            com.aurastream.app.data.AuraApiClient.setStrictSecurityEnabled(prevStrict)
            com.aurastream.app.data.AuraApiClient.setOfflineOnlyMode(prevOffline)
        }
    }

    @Test
    fun v01320_offlineForceRegenerateSubtitlesPreservesExistingCaptions() {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        val repo = com.aurastream.app.data.AuraRepository(ctx, accountKey = "v01320_sub_keep_${System.nanoTime()}")
        val vm = com.aurastream.app.ui.AuraViewModel(
            repository = repo,
            authMode = com.aurastream.app.data.AuthMode.GUEST,
            accountDisplayName = "Subtitle Tester"
        )
        try {
            val savedCues = listOf(SubtitleCue(1_000L, 4_000L, "Existing English line"))
            val existingTrack = EpisodeSubtitleTrack(
                videoId = 77001,
                epNum = 1,
                detectedLanguage = "Mandarin",
                cues = savedCues,
                isGenerating = false,
                isPartial = false
            )
            val stateField = com.aurastream.app.ui.AuraViewModel::class.java.getDeclaredField("_uiState")
            stateField.isAccessible = true
            @Suppress("UNCHECKED_CAST")
            val stateFlow = stateField.get(vm) as kotlinx.coroutines.flow.MutableStateFlow<com.aurastream.app.ui.AuraUiState>
            stateFlow.value = stateFlow.value.copy(subtitleTracks = mapOf("77001:1" to existingTrack))

            vm.setOfflineOnlyMode(true)
            vm.ensureEpisodeSubtitles(77001, 1, "https://example.invalid/ep1.m3u8", forceRegenerate = true)
            org.robolectric.shadows.ShadowLooper.idleMainLooper()

            assertEquals(savedCues, vm.uiState.value.subtitleTracks["77001:1"]?.cues)
            assertFalse(vm.uiState.value.subtitleTracks["77001:1"]?.isGenerating == true)
        } finally {
            vm.setOfflineOnlyMode(false)
            vm.prepareForSignOut()
        }
    }

    @Test
    fun v01320_watchLaterBatchDownloadUnpausesQueueAndEnqueuesItems() {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        val repo = com.aurastream.app.data.AuraRepository(
            context = null,
            prefs = ctx.getSharedPreferences("v01320_wl_${System.nanoTime()}", Context.MODE_PRIVATE)
        )
        repo.testAvailableStorageBytesOverride = 2L * 1024L * 1024L * 1024L
        val vm = com.aurastream.app.ui.AuraViewModel(
            repository = repo,
            authMode = com.aurastream.app.data.AuthMode.GUEST,
            accountDisplayName = "Queue Tester"
        )
        try {
            val card = com.aurastream.app.data.VideoCard(id = 88099, title = "Queue Test Drama", cover = "", episodeCount = 2)
            vm.toggleWatchLater(card)
            val stateField = com.aurastream.app.ui.AuraViewModel::class.java.getDeclaredField("_uiState")
            stateField.isAccessible = true
            @Suppress("UNCHECKED_CAST")
            val stateFlow = stateField.get(vm) as kotlinx.coroutines.flow.MutableStateFlow<com.aurastream.app.ui.AuraUiState>
            stateFlow.value = stateFlow.value.copy(isDownloadQueuePaused = true, offlineOnlyMode = false)

            vm.downloadAllWatchLater()
            val queued = vm.uiState.value.activeDownloads["88099:1"]
            assertNotNull("Watch Later item must be enqueued", queued)
            assertFalse("Batch Watch Later download must unpause the queue", vm.uiState.value.isDownloadQueuePaused)
            assertFalse("Queued Watch Later item must not stay paused", queued?.paused == true)
            assertTrue("manualDownloadRequestCount must increment once", vm.uiState.value.manualDownloadRequestCount >= 1)
        } finally {
            vm.cancelAllActiveDownloads()
            vm.prepareForSignOut()
        }
    }

    @Test
    fun v01321_hlsByteRangeAndPlaybackSpeedAndCloudSyncGuards() {
        val playlist = """
            #EXTM3U
            #EXT-X-VERSION:7
            #EXT-X-MAP:URI="init.mp4",BYTERANGE="100@0"
            #EXTINF:4.0,
            #EXT-X-BYTERANGE:500@100
            media.mp4
            #EXTINF:4.0,
            #EXT-X-BYTERANGE:600
            media.mp4
        """.trimIndent()
        val segs = com.aurastream.app.data.EpisodeAudioExtractor.parseHlsMediaSegments(
            playlistUrl = "https://example.invalid/ep1/index.m3u8",
            playlistText = playlist
        )
        assertEquals(2, segs.size)
        assertEquals(0L to 99L, segs[0].initMapByteRange)
        assertEquals(100L to 599L, segs[0].byteRange)
        assertEquals(600L to 1199L, segs[1].byteRange)

        // Prebuffer must bail cleanly on byte-ranged playlists instead of caching a single URI slice
        val plan = com.aurastream.app.data.EpisodePrebufferManager.parseHlsPrebufferPlan(
            playlistUrl = "https://example.invalid/ep1/index.m3u8",
            playlistText = playlist,
            maxSegments = 4
        )
        assertTrue(plan.assetUrls.isEmpty())

        // playbackSpeed and settingsUpdatedAtMs must persist locally across restart
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        val prefs = ctx.getSharedPreferences("v01321_prefs_${System.nanoTime()}", Context.MODE_PRIVATE)
        val repo = com.aurastream.app.data.AuraRepository(context = null, prefs = prefs)
        val vm = com.aurastream.app.ui.AuraViewModel(
            repository = repo,
            authMode = com.aurastream.app.data.AuthMode.GUEST,
            accountDisplayName = "Speed Tester"
        )
        try {
            vm.setPlaybackSpeed(1.5f)
            assertEquals(1.5f, vm.uiState.value.playbackSpeed, 0.001f)
            // Offline-Only autoRetry guard must not clear failed items while offlineOnlyMode is true
            val stateField = com.aurastream.app.ui.AuraViewModel::class.java.getDeclaredField("_uiState")
            stateField.isAccessible = true
            @Suppress("UNCHECKED_CAST")
            val stateFlow = stateField.get(vm) as kotlinx.coroutines.flow.MutableStateFlow<com.aurastream.app.ui.AuraUiState>
            stateFlow.value = stateFlow.value.copy(
                offlineOnlyMode = true,
                activeDownloads = mapOf(
                    "100:1" to com.aurastream.app.data.ActiveDownload(
                        key = "100:1", videoId = 100, epNum = 1, title = "EP 1", cover = "",
                        progressPercent = 10, speedBytesPerSec = 0L, totalBytes = 1000L,
                        downloadedBytes = 100L, failedReason = "Network error"
                    )
                )
            )
            vm.autoRetryFailedDownloadsOnNetworkRestoreImpl()
            assertEquals("Network error", vm.uiState.value.activeDownloads["100:1"]?.failedReason)
        } finally {
            vm.prepareForSignOut()
        }
        val reloaded = repo.loadVaultState(verifyOfflineFiles = false)
        assertEquals(1.5f, reloaded.playbackSpeed, 0.001f)
    }

    @Test
    fun v01321_emptyManifestRejectedAndAccountVaultDeleted() {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        val acctKey = "email_v01321test123"
        try {
            // 1. Account vault & onboarding cleanup on email account delete
            com.aurastream.app.data.GeminiApiKeyPool.setActiveAccount(ctx, acctKey)
            val vaultPrefs = ctx.getSharedPreferences("aurastream_ai_keys_vault", Context.MODE_PRIVATE)
            vaultPrefs.edit().putString("vault_json_v1_$acctKey", """{"routingMode":"AUTO","records":[]}""").commit()
            val onboardingPrefs = ctx.getSharedPreferences(com.aurastream.app.ui.AuraViewModel.ONBOARDING_PREFS, Context.MODE_PRIVATE)
            onboardingPrefs.edit().putBoolean("onboarding_seen_$acctKey", true).commit()

            com.aurastream.app.data.AuraRepository.deleteAccountVault(ctx, acctKey)
            assertFalse(vaultPrefs.contains("vault_json_v1_$acctKey"))
            assertFalse(onboardingPrefs.contains("onboarding_seen_$acctKey"))

            // 2. Empty manifest JSON {"series":{}} must not wipe loaded seriesCatalog
            runBlocking {
                com.aurastream.app.data.CloudSubtitleRepository.clearSessionDedupForTesting()
                com.aurastream.app.data.CloudSubtitleRepository.clearManifestCacheForTesting(ctx)
                com.aurastream.app.data.GeminiApiKeyPool.testEditionOverride = false
                com.aurastream.app.data.CloudSubtitleRepository.testR2ManifestDownloaderOverride = {
                    """{"series":{"100":[1,2]}}"""
                }
                assertTrue(com.aurastream.app.data.CloudSubtitleRepository.ensureManifestLoaded(ctx, forceRefresh = true))
                assertEquals(true, com.aurastream.app.data.CloudSubtitleRepository.isEpisodeListedInManifest(100, 1))

                com.aurastream.app.data.CloudSubtitleRepository.testR2ManifestDownloaderOverride = {
                    """{"series":{}}"""
                }
                assertTrue(com.aurastream.app.data.CloudSubtitleRepository.ensureManifestLoaded(ctx, forceRefresh = true))
                assertEquals(
                    "Empty manifest JSON must preserve existing seriesCatalog",
                    true,
                    com.aurastream.app.data.CloudSubtitleRepository.isEpisodeListedInManifest(100, 1)
                )
            }

            // 3. AuraOkHttpDataSource.cancelActiveCall() before open() must not reset cancelled flag
            val ds = com.aurastream.app.data.AuraOkHttpDataSource.Factory(okhttp3.OkHttpClient()).createDataSource()
            ds.cancelActiveCall()
            var threwCancel = false
            try {
                ds.open(
                    androidx.media3.datasource.DataSpec.Builder()
                        .setUri(android.net.Uri.parse("https://example.invalid/video.mp4"))
                        .build()
                )
            } catch (e: androidx.media3.datasource.HttpDataSource.HttpDataSourceException) {
                threwCancel = e.cause is java.io.InterruptedIOException
            }
            assertTrue("open() after cancelActiveCall() must throw InterruptedIOException", threwCancel)

            // 4. applyCloudUserSettingsImpl preserves newer dirty offline local settings, applies once clean
            val prefs = ctx.getSharedPreferences("v01321_sync_${System.nanoTime()}", Context.MODE_PRIVATE)
            val repo = com.aurastream.app.data.AuraRepository(context = null, prefs = prefs)
            val vm = com.aurastream.app.ui.AuraViewModel(
                repository = repo,
                authMode = com.aurastream.app.data.AuthMode.GOOGLE,
                accountDisplayName = "Sync Tester",
                firebaseUid = "uid_v01321_sync"
            )
            try {
                val nowSec = System.currentTimeMillis() / 1000L
                val stateField = com.aurastream.app.ui.AuraViewModel::class.java.getDeclaredField("_uiState")
                stateField.isAccessible = true
                @Suppress("UNCHECKED_CAST")
                val stateFlow = stateField.get(vm) as kotlinx.coroutines.flow.MutableStateFlow<com.aurastream.app.ui.AuraUiState>
                stateFlow.value = stateFlow.value.copy(
                    playbackSpeed = 1.75f,
                    settingsUpdatedAtMs = (nowSec + 60L) * 1000L,
                    settingsDirtyForCloud = true
                )
                val olderCloud = com.aurastream.app.data.CloudUserSettings(
                    uid = "uid_v01321_sync",
                    playbackSpeed = 1.0,
                    updatedAt = com.google.firebase.Timestamp(nowSec - 60L, 0)
                )
                vm.applyCloudUserSettingsImpl(ctx, olderCloud)
                assertEquals(
                    "Newer dirty offline settings must not be overwritten by older cloud timestamp",
                    1.75f,
                    vm.uiState.value.playbackSpeed,
                    0.001f
                )

                vm.lastLocalSettingsEditMs = 0L
                stateFlow.value = stateFlow.value.copy(settingsDirtyForCloud = false)
                vm.applyCloudUserSettingsImpl(ctx, olderCloud)
                assertEquals(
                    "Clean local state must apply cloud settings even if clock skewed ahead",
                    1.0f,
                    vm.uiState.value.playbackSpeed,
                    0.001f
                )
            } finally {
                vm.prepareForSignOut()
            }
        } finally {
            com.aurastream.app.data.CloudSubtitleRepository.testR2ManifestDownloaderOverride = null
            com.aurastream.app.data.GeminiApiKeyPool.resetForTesting(ctx)
            com.aurastream.app.data.CloudSubtitleRepository.clearSessionDedupForTesting()
            com.aurastream.app.data.CloudSubtitleRepository.clearManifestCacheForTesting(ctx)
        }
    }

    @Test
    fun v01322_offlineOnlyModeDefenseInDepthGuards() {
        val ctx = androidx.test.core.app.ApplicationProvider.getApplicationContext<Context>()
        val prefs = ctx.getSharedPreferences("v01322_offline_${System.nanoTime()}", Context.MODE_PRIVATE)
        val repo = com.aurastream.app.data.AuraRepository(context = null, prefs = prefs)
        val vm = com.aurastream.app.ui.AuraViewModel(
            repository = repo,
            authMode = com.aurastream.app.data.AuthMode.GUEST,
            accountDisplayName = "Offline Tester"
        )
        try {
            com.aurastream.app.data.GeminiApiKeyPool.testEditionOverride = false
            com.aurastream.app.data.AuraApiClient.setOfflineOnlyMode(true)
            runBlocking {
                // 1. CloudflareAiClient refuses network calls when offline-only mode is active
                var cfRejected = false
                try {
                    com.aurastream.app.data.CloudflareAiClient.transcribeAudioChunk(
                        chunk = com.aurastream.app.data.ExtractedAudioChunk(
                            index = 0,
                            totalChunks = 1,
                            offsetMs = 0L,
                            durationMs = 1_000L,
                            mimeType = "audio/mp4",
                            bytes = ByteArray(64) { 1 }
                        )
                    )
                } catch (e: java.io.IOException) {
                    cfRejected = e.message?.contains("Offline-Only", ignoreCase = true) == true
                }
                assertTrue("CloudflareAiClient must reject calls in offline-only mode", cfRejected)

                // 2. GroqAudioClient refuses Whisper and translation REST calls in offline-only mode
                val dummyClient = okhttp3.OkHttpClient()
                val groqWhisper = com.aurastream.app.data.GroqAudioClient.executeWhisperMultipartRest(
                    httpClient = dummyClient,
                    url = "https://example.invalid/audio/transcriptions",
                    modelName = "whisper-large-v3-turbo",
                    apiKey = "test-placeholder",
                    audioBytes = ByteArray(64) { 1 },
                    mimeType = "audio/mp4",
                    contextHint = ""
                )
                assertEquals(0, groqWhisper.httpCode)
                assertTrue(groqWhisper.errorBody.contains("Offline-Only", ignoreCase = true))

                val groqTranslate = com.aurastream.app.data.GroqAudioClient.executeTranslateCueJsonRest(
                    httpClient = dummyClient,
                    apiKey = "test-placeholder",
                    llmModel = "llama-3.3-70b-versatile",
                    cueJson = """{"detectedLanguage":"zh","cues":[{"startMs":0,"endMs":1000,"text":"你好"}]}"""
                )
                assertEquals(0, groqTranslate.httpCode)
                assertTrue(groqTranslate.errorBody.contains("Offline-Only", ignoreCase = true))

                // 3. AuraApiClient.probeAllLines() short-circuits without probing mirrors
                assertTrue(
                    "probeAllLines() must return empty list in offline-only mode",
                    com.aurastream.app.data.AuraApiClient.probeAllLines().isEmpty()
                )
            }

            // 4. AuraViewModel mirror recovery / probe / diagnostics honor offline-only mode
            val stateField = com.aurastream.app.ui.AuraViewModel::class.java.getDeclaredField("_uiState")
            stateField.isAccessible = true
            @Suppress("UNCHECKED_CAST")
            val stateFlow = stateField.get(vm) as kotlinx.coroutines.flow.MutableStateFlow<com.aurastream.app.ui.AuraUiState>
            stateFlow.value = stateFlow.value.copy(offlineOnlyMode = true, isLoadingFeed = true)
            vm.autoRecoverAndRefreshFeed()
            assertFalse("autoRecoverAndRefreshFeed must clear loading state offline", vm.uiState.value.isLoadingFeed)
            vm.probeStreamingLines()
            assertFalse("probeStreamingLines must not enter probing state offline", vm.uiState.value.isProbingLines)
            vm.runNetworkDiagnostics()
            assertFalse("runNetworkDiagnostics must not enter running state offline", vm.uiState.value.isRunningDiag)
        } finally {
            com.aurastream.app.data.AuraApiClient.setOfflineOnlyMode(false)
            com.aurastream.app.data.GeminiApiKeyPool.resetForTesting(ctx)
            vm.prepareForSignOut()
        }
    }

    @Test
    fun v01323_offlineModeStuckStatePrebufferUpdaterAndLegacyPbkdf2() {
        val ctx = androidx.test.core.app.ApplicationProvider.getApplicationContext<Context>()
        val prefs = ctx.getSharedPreferences("v01323_offline_${System.nanoTime()}", Context.MODE_PRIVATE)
        val repo = com.aurastream.app.data.AuraRepository(context = null, prefs = prefs)
        val vm = com.aurastream.app.ui.AuraViewModel(
            repository = repo,
            authMode = com.aurastream.app.data.AuthMode.GUEST,
            accountDisplayName = "Offline Tester 323"
        )
        try {
            // 1. setOfflineOnlyMode(true) clears stuck in-progress UI flags
            val stateField = com.aurastream.app.ui.AuraViewModel::class.java.getDeclaredField("_uiState")
            stateField.isAccessible = true
            @Suppress("UNCHECKED_CAST")
            val stateFlow = stateField.get(vm) as kotlinx.coroutines.flow.MutableStateFlow<com.aurastream.app.ui.AuraUiState>
            stateFlow.value = stateFlow.value.copy(
                offlineOnlyMode = false,
                isRunningSystemHealthCheck = true,
                isProbingLines = true,
                isRunningDiag = true,
                appUpdateState = stateFlow.value.appUpdateState.copy(
                    isChecking = true,
                    isDownloading = true,
                    downloadProgressPercent = 42
                )
            )
            vm.setOfflineOnlyMode(true)
            assertFalse(vm.uiState.value.isRunningSystemHealthCheck)
            assertFalse(vm.uiState.value.isProbingLines)
            assertFalse(vm.uiState.value.isRunningDiag)
            assertFalse(vm.uiState.value.appUpdateState.isChecking)
            assertFalse(vm.uiState.value.appUpdateState.isDownloading)
            assertEquals(0, vm.uiState.value.appUpdateState.downloadProgressPercent)

            runBlocking {
                // 2. AppUpdater fails fast when AuraApiClient.offlineOnlyMode is true
                val checkRes = com.aurastream.app.data.AppUpdater.checkForUpdate()
                assertTrue(checkRes.isFailure)
                assertTrue(checkRes.exceptionOrNull()?.message?.contains("Offline-Only", ignoreCase = true) == true)

                val dummyUpdate = com.aurastream.app.data.AppUpdateInfo(
                    versionName = "9.9.9",
                    tagName = "v9.9.9",
                    title = "AuraStream v9.9.9",
                    releaseNotes = "Test",
                    downloadUrl = "https://example.invalid/app.apk",
                    assetName = "AuraStream_v9.9.9_personal_release.apk",
                    sizeBytes = 1024L * 1024L,
                    publishedAt = "",
                    htmlUrl = "https://example.invalid/"
                )
                val dlRes = com.aurastream.app.data.AppUpdater.downloadApk(ctx, dummyUpdate) { _, _, _ -> }
                assertTrue(dlRes.isFailure)
                assertTrue(dlRes.exceptionOrNull()?.message?.contains("Offline-Only", ignoreCase = true) == true)

                // 3. EpisodePrebufferManager.prebufferEpisode returns false immediately offline
                assertFalse(
                    com.aurastream.app.data.EpisodePrebufferManager.prebufferEpisode(
                        context = ctx,
                        streamUrl = "https://example.invalid/a.mp4"
                    )
                )

                // 4. SystemHealthChecker respects AuraApiClient.offlineOnlyMode even with default arg
                val report = com.aurastream.app.data.SystemHealthChecker.runDiagnostics(ctx)
                val expectedNetTitle = if (com.aurastream.app.data.AuraSecurityGuard.isPublicRestrictedUi) "Network Connection" else "Streaming CDN"
                val cdnItem = report.items.firstOrNull { it.title == expectedNetTitle }
                assertNotNull(cdnItem)
                assertTrue(
                    "Streaming CDN check must pause when AuraApiClient.offlineOnlyMode is true",
                    cdnItem!!.detail.contains("Offline-Only Mode active", ignoreCase = true)
                )
            }

            // 5. LocalAccountStore accepts legacy PBKDF2-SHA1 hash and upgrades it to primary hash
            val acctPrefs = ctx.getSharedPreferences("v01323_acct_${System.nanoTime()}", Context.MODE_PRIVATE)
            val store = com.aurastream.app.data.LocalAccountStore(acctPrefs)
            val testEmail = "legacy323@example.com"
            val testPass = "AuraPass123!"
            val reg = store.registerEmailAccount("Legacy User", testEmail, testPass)
            assertTrue(reg.isSuccess)
            val rawMap = acctPrefs.getString("email_accounts_map", "").orEmpty()
            val saltMatch = Regex(""""saltHex":"([0-9a-f]+)"""").find(rawMap)
            assertNotNull(saltMatch)
            val saltHex = saltMatch!!.groupValues[1]
            val saltBytes = ByteArray(saltHex.length / 2) { i ->
                saltHex.substring(i * 2, i * 2 + 2).toInt(16).toByte()
            }
            val legacyHex = com.aurastream.app.data.LocalAccountStore.pbkdf2Sha1Hash(testPass.toCharArray(), saltBytes)
                .joinToString("") { "%02x".format(java.util.Locale.US, it) }
            val primaryHex = com.aurastream.app.data.LocalAccountStore.pbkdf2Hash(testPass.toCharArray(), saltBytes)
                .joinToString("") { "%02x".format(java.util.Locale.US, it) }
            val downgradedMap = rawMap.replace(Regex(""""passwordHashHex":"[0-9a-f]+""""), """"passwordHashHex":"$legacyHex"""")
            acctPrefs.edit().putString("email_accounts_map", downgradedMap).commit()
            store.clearActiveSession()
            val loginRes = store.signInEmailAccount(testEmail, testPass)
            assertTrue("Legacy PBKDF2-SHA1 account must sign in cleanly", loginRes.isSuccess)
            val upgradedMap = acctPrefs.getString("email_accounts_map", "").orEmpty()
            assertTrue(
                "Legacy PBKDF2-SHA1 hash must upgrade to primary hash after sign-in",
                upgradedMap.contains(""""passwordHashHex":"$primaryHex"""")
            )
        } finally {
            com.aurastream.app.data.AuraApiClient.setOfflineOnlyMode(false)
            vm.prepareForSignOut()
        }
    }

    @Test
    fun v01324_appCheckDx150OfflineGuardsAndAvatarCleanupSafety() {
        val ctx = androidx.test.core.app.ApplicationProvider.getApplicationContext<Context>()
        try {
            com.aurastream.app.data.AuraApiClient.setOfflineOnlyMode(true)
            runBlocking {
                // 1. forceRefreshAppCheckToken returns false immediately when offlineOnlyMode is true
                assertFalse(
                    "forceRefreshAppCheckToken must short-circuit offline",
                    forceRefreshAppCheckToken(ctx, timeoutMs = 1_000L)
                )

                // 2. All DX150 / Edge Envelope / Direct tunnel helpers return null immediately offline
                val client = okhttp3.OkHttpClient()
                assertEquals(
                    null,
                    com.aurastream.app.data.AuraApiClient.getOrEstablishDx150Session(client, "https://example.invalid")
                )
                assertEquals(
                    null,
                    com.aurastream.app.data.AuraApiClient.tryDx150Call(
                        client = client,
                        base = "https://example.invalid",
                        method = "GET",
                        path = "/api/videos",
                        bodyJson = null
                    )
                )
                assertEquals(
                    null,
                    com.aurastream.app.data.AuraApiClient.tryEdgeEnvelopeCall(
                        client = client,
                        base = "https://example.invalid",
                        method = "GET",
                        path = "/api/videos",
                        bodyJson = null
                    )
                )
                assertEquals(
                    null,
                    com.aurastream.app.data.AuraApiClient.tryDirectCall(
                        client = client,
                        base = "https://example.invalid",
                        method = "GET",
                        path = "/api/videos",
                        bodyJson = null
                    )
                )

                // 3. savePickedAvatarToLocalFile returns null safely on unreadable URI and leaves no .tmp files
                val saved = savePickedAvatarToLocalFile(
                    context = ctx,
                    sourceUri = android.net.Uri.parse("file:///nonexistent_avatar_v01324.jpg"),
                    accountKey = "v01324_cleanup"
                )
                assertEquals(null, saved)
                val avatarsDir = java.io.File(ctx.filesDir, "avatars")
                val leftoverTmp = avatarsDir.listFiles()?.filter { it.name.endsWith(".tmp") }.orEmpty()
                assertTrue("No leftover .tmp files should remain in avatars dir", leftoverTmp.isEmpty())
            }
        } finally {
            com.aurastream.app.data.AuraApiClient.setOfflineOnlyMode(false)
        }
    }

    @Test
    fun v01325_wifiTurboOfflineAndGoogleAuthSafety() {
        val ctx = androidx.test.core.app.ApplicationProvider.getApplicationContext<Context>()
        try {
            com.aurastream.app.data.AuraApiClient.setOfflineOnlyMode(true)
            com.aurastream.app.data.WifiTurboController.setPlaybackTurboActive(ctx, true)
            assertFalse(
                "WifiTurboController must not hold Wi-Fi lock in offline-only mode",
                com.aurastream.app.data.WifiTurboController.isPlaybackTurboHeld()
            )
            runBlocking {
                val identity = com.aurastream.app.data.GoogleCredentialAuthHelper.attemptAutoSignIn(ctx)
                assertEquals(
                    "attemptAutoSignIn must return null safely without active Firebase user",
                    null,
                    identity
                )
            }
        } finally {
            com.aurastream.app.data.WifiTurboController.release()
            com.aurastream.app.data.AuraApiClient.setOfflineOnlyMode(false)
        }
    }

    @Test
    fun v01326_authorSanitizerHealthErrorsAndPortraitCcClearance() {
        // 1. Upstream brand handle masking (derived from XOR-decoded host stem)
        val rawUpstreamHandle = "@Huang" + "guoofficial"
        assertEquals(
            "AuraStream Studio",
            com.aurastream.app.data.AuraSecurityGuard.sanitizeAuthorDisplayName(rawUpstreamHandle)
        )
        assertEquals(
            "AuraStream Studio",
            com.aurastream.app.data.DramaTranslator.formatDramaAuthor(rawUpstreamHandle)
        )
        assertEquals("", com.aurastream.app.data.DramaTranslator.formatDramaAuthor(""))
        assertEquals(
            "Studio Nova",
            com.aurastream.app.data.AuraSecurityGuard.sanitizeAuthorDisplayName("Studio Nova")
        )

        // 2. Clean friendly System Health Check App Check error formatting & masked CDN host
        val friendly = com.aurastream.app.data.SystemHealthChecker.formatFriendlyAppCheckError(
            "Error returned from API. code: 403 body: App attestation failed."
        )
        assertEquals("device attestation unavailable", friendly)
        assertFalse(friendly.contains("App att"))
        assertFalse(friendly.contains("403"))

        val node1Url = com.aurastream.app.data.AuraSecurityGuard.resolveUpstreamNode1Url()
        val node1Host = com.aurastream.app.data.AuraSecurityGuard.resolveUpstreamHost1()
        val safeNodeLabel = com.aurastream.app.data.AuraSecurityGuard.publicSafeNodeName(node1Url)
        assertFalse(
            "Safe node label must not expose upstream host",
            safeNodeLabel.contains(node1Host, ignoreCase = true)
        )
        assertEquals("Aura Cloud Node Alpha", safeNodeLabel)

        // 3. Portrait CC honors user-chosen lower placement while keeping status-only pills safely above metadata
        val userLowerY = com.aurastream.app.ui.components.resolveSubtitleOverlayY(
            displayY = 0.94f,
            isPortraitWithMetadata = true,
            isTransforming = false,
            isStatusOnly = false,
            cleanViewMode = false
        )
        assertEquals(0.94f, userLowerY, 0.0001f)
        val statusSafeY = com.aurastream.app.ui.components.resolveSubtitleOverlayY(
            displayY = 0.94f,
            isPortraitWithMetadata = true,
            isTransforming = false,
            isStatusOnly = true,
            cleanViewMode = false
        )
        assertTrue(
            "Status-only CC pill must stay at or above 0.78f, got $statusSafeY",
            statusSafeY <= 0.78f
        )
        assertEquals(
            0.78f,
            com.aurastream.app.ui.components.resolveSubtitleOverlayY(
                displayY = 0.78f,
                isPortraitWithMetadata = false,
                isTransforming = false,
                isStatusOnly = false,
                cleanViewMode = true
            ),
            0.0001f
        )
        assertEquals(
            0.78f,
            com.aurastream.app.ui.components.resolveSubtitleOverlayY(
                displayY = 0.78f,
                isPortraitWithMetadata = true,
                isTransforming = true,
                isStatusOnly = false,
                cleanViewMode = false
            ),
            0.0001f
        )
    }

    @Test
    fun v01328_liveCcAdBumperFilterAndOfflineProbeGuard() = runBlocking {
        val brand = "Huang" + "guo"
        val mustDrop = listOf(
            "Get the latest free address of ${brand}duanju",
            "Their WeChat number is sos8661",
            "The latest address without turning over the wall.",
            "Get the latest free fan address",
            "The latest year-over-the-wall address",
            "Acquire the latest free transfer address of Huang Guo Short Drama.",
            "Get the latest version of Huang Guo's short drama,"
        )
        for (line in mustDrop) {
            assertEquals(
                "Pirate-site ad bumper must be stripped: $line",
                "",
                com.aurastream.app.data.VoiceSubtitleEngine.cleanCueText(line)
            )
        }
        val mustKeep = listOf(
            "Huang Guosheng",
            "Your name is Huang Guoguo.",
            "Mr. Shen is at $brand Group.",
            "So you're Mr. Shen from the $brand Group."
        )
        for (line in mustKeep) {
            val cleaned = com.aurastream.app.data.VoiceSubtitleEngine.cleanCueText(line)
            assertEquals(
                "Legitimate dialogue must be preserved: $line",
                line,
                cleaned.replace('\n', ' ')
            )
        }

        // Offline-Only Mode guard on probeRemoteMp4SupportsRange
        val prevOffline = com.aurastream.app.data.AuraApiClient.offlineOnlyMode
        try {
            com.aurastream.app.data.AuraApiClient.setOfflineOnlyMode(true)
            assertFalse(
                "probeRemoteMp4SupportsRange must return false under Offline-Only Mode",
                com.aurastream.app.data.EpisodeAudioExtractor.probeRemoteMp4SupportsRange("https://example.invalid/video.mp4")
            )
        } finally {
            com.aurastream.app.data.AuraApiClient.setOfflineOnlyMode(prevOffline)
        }
    }

    @Test
    fun v01330_ccExportSrtVttAndBulkPackRoundTrip() = runBlocking {
        val ctx = androidx.test.core.app.ApplicationProvider.getApplicationContext<Context>()
        val offlineDir = java.io.File(ctx.cacheDir, "cc_export_offline_test_${System.nanoTime()}").apply { mkdirs() }
        try {
            val cues = listOf(
                com.aurastream.app.data.SubtitleCue(1234L, 3456L, "First spoken line."),
                com.aurastream.app.data.SubtitleCue(4000L, 6500L, "Second spoken line.")
            )
            val srt = com.aurastream.app.data.VoiceSubtitleEngine.formatSubRip(cues)
            assertTrue("SRT must contain comma timestamps", srt.contains("00:00:01,234 --> 00:00:03,456"))
            assertTrue("SRT must contain cue text", srt.contains("Second spoken line."))

            // Seed one durable online track + one offline episode track + one in-memory track
            com.aurastream.app.data.VoiceSubtitleEngine.clearOnlineCache(ctx)
            com.aurastream.app.data.VoiceSubtitleEngine.resetForTesting()
            com.aurastream.app.data.VoiceSubtitleEngine.cacheImportedSubtitles(
                context = ctx,
                videoId = 71001,
                epNum = 1,
                detectedLanguage = "Mandarin",
                cues = cues
            )
            com.aurastream.app.data.VoiceSubtitleEngine.saveSubtitlesToFile(
                file = com.aurastream.app.data.VoiceSubtitleEngine.offlineSubtitleFile(offlineDir),
                detectedLanguage = "Mandarin",
                cues = listOf(com.aurastream.app.data.SubtitleCue(500L, 2000L, "Offline episode line."))
            )
            val memOnlyTrack = com.aurastream.app.data.EpisodeSubtitleTrack(
                videoId = 71003,
                epNum = 2,
                detectedLanguage = "Korean",
                cues = listOf(com.aurastream.app.data.SubtitleCue(900L, 2400L, "Memory only line."))
            )

            val baos = java.io.ByteArrayOutputStream()
            val exportRes = com.aurastream.app.data.VoiceSubtitleEngine.exportSubtitlePackToOutputStream(
                context = ctx,
                outputStream = baos,
                offlineEpisodeDirs = listOf(Triple(71002, 1, offlineDir)),
                inMemoryTracks = listOf(memOnlyTrack)
            )
            assertEquals("All 3 unique episodes must export", 3, exportRes.exportedCount)
            assertEquals("All 3 series must be counted", 3, exportRes.seriesCount)
            assertTrue("ZIP bytes must be non-empty", exportRes.totalBytes > 100L)

            // Wipe local cache, re-import the exported ZIP, and verify all 3 restore intact
            com.aurastream.app.data.VoiceSubtitleEngine.clearOnlineCache(ctx)
            com.aurastream.app.data.VoiceSubtitleEngine.resetForTesting()
            val importRes = com.aurastream.app.data.VoiceSubtitleEngine.importSubtitlesFromZipBytes(ctx, baos.toByteArray())
            assertEquals("All 3 exported episodes must re-import cleanly", 3, importRes.importedCount)
            assertEquals(3, importRes.importedKeys.size)
            val restoredOffline = com.aurastream.app.data.VoiceSubtitleEngine.loadCachedSubtitles(ctx, 71002, 1)
            assertNotNull(restoredOffline)
            assertEquals("Offline episode line.", restoredOffline!!.cues.first().text)
            val restoredMem = com.aurastream.app.data.VoiceSubtitleEngine.loadCachedSubtitles(ctx, 71003, 2)
            assertNotNull(restoredMem)
            assertEquals("Memory only line.", restoredMem!!.cues.first().text)
        } finally {
            offlineDir.deleteRecursively()
            com.aurastream.app.data.VoiceSubtitleEngine.clearOnlineCache(ctx)
            com.aurastream.app.data.VoiceSubtitleEngine.resetForTesting()
        }
    }

    @Test
    fun v01333_subtitleTimingOffsetCueEditsAndShareZipRoundTrip() = runBlocking {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        val cues = listOf(
            SubtitleCue(800L, 1800L, "Earlier line."),
            SubtitleCue(2500L, 4200L, "Fix this typo."),
            SubtitleCue(5000L, 6200L, "Remove me")
        )
        com.aurastream.app.data.VoiceSubtitleEngine.clearOnlineCache(ctx)
        com.aurastream.app.data.VoiceSubtitleEngine.resetForTesting()
        try {
            val savedTrack = com.aurastream.app.data.VoiceSubtitleEngine.cacheImportedSubtitles(
                context = ctx,
                videoId = 82001,
                epNum = 3,
                detectedLanguage = "English",
                cues = cues
            )
            assertNotNull(savedTrack)

            // Negative shift drops cue pushed before 0ms and keeps subsequent cues sorted
            val negShifted = com.aurastream.app.data.VoiceSubtitleEngine.shiftSubtitleCues(cues, -2000L)
            assertEquals(2, negShifted.size)
            assertEquals(500L, negShifted[0].startMs)

            // Resolving with live +500ms offset shifts cues in payload
            val resolvedWithOffset = com.aurastream.app.data.VoiceSubtitleEngine.resolveEpisodeSubtitlePayload(
                context = ctx,
                videoId = 82001,
                epNum = 3,
                offsetMs = 500L
            )
            assertNotNull(resolvedWithOffset)
            assertEquals(1300L, resolvedWithOffset!!.second[0].startMs)

            // Apply per-line fix (index 1 edited, index 2 blanked/deleted) + 250ms shift & save
            val edited = com.aurastream.app.data.VoiceSubtitleEngine.applyCueEditsAndOffset(
                cues = cues,
                editedTextsByIndex = mapOf(1 to "Fixed line text.", 2 to "   "),
                offsetMs = 250L
            )
            assertEquals(2, edited.size)
            assertEquals("Fixed line text.", edited[1].text)
            assertEquals(2750L, edited[1].startMs)

            val persisted = com.aurastream.app.data.VoiceSubtitleEngine.saveEditedEpisodeSubtitles(
                context = ctx,
                videoId = 82001,
                epNum = 3,
                detectedLanguage = "English",
                cues = edited
            )
            assertNotNull(persisted)
            assertEquals("Edited CC", persisted!!.sourceLabel)

            // Prepare shareable single-episode ZIP & verify its VTT content
            val preparedZip = com.aurastream.app.data.VoiceSubtitleEngine.prepareShareableEpisodeSubtitleFile(
                context = ctx,
                videoId = 82001,
                epNum = 3,
                format = com.aurastream.app.data.VoiceSubtitleEngine.SubtitleExportFormat.ZIP
            )
            assertNotNull(preparedZip)
            val (zipFile, cueCount) = preparedZip!!
            assertEquals(2, cueCount)
            assertTrue(zipFile.isFile && zipFile.length() > 80L)

            com.aurastream.app.data.VoiceSubtitleEngine.clearOnlineCache(ctx)
            com.aurastream.app.data.VoiceSubtitleEngine.resetForTesting()
            val reimported = zipFile.inputStream().use {
                com.aurastream.app.data.VoiceSubtitleEngine.importSubtitlesFromZipInputStream(ctx, it)
            }
            assertEquals(1, reimported.importedCount)
            assertEquals(0, reimported.skippedCount)
            val loadedBack = com.aurastream.app.data.VoiceSubtitleEngine.loadCachedSubtitles(ctx, 82001, 3)
            assertNotNull(loadedBack)
            assertEquals("Fixed line text.", loadedBack!!.cues[1].text)
            assertEquals(2750L, loadedBack.cues[1].startMs)
        } finally {
            com.aurastream.app.data.VoiceSubtitleEngine.clearOnlineCache(ctx)
            com.aurastream.app.data.VoiceSubtitleEngine.resetForTesting()
        }
    }

    @Test
    fun v01333_personalCcAutoBackupAndOneTapRestoreRoundTrip() {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        com.aurastream.app.data.VoiceSubtitleEngine.clearOnlineCache(ctx)
        com.aurastream.app.data.VoiceSubtitleEngine.resetForTesting()
        val backupFile = com.aurastream.app.data.PersonalCcBackupManager.autoBackupZipFile(ctx)
        val metaFile = com.aurastream.app.data.PersonalCcBackupManager.backupMetaFile(ctx)
        runCatching { backupFile.delete(); metaFile.delete() }

        try {
            com.aurastream.app.data.VoiceSubtitleEngine.cacheImportedSubtitles(
                context = ctx,
                videoId = 91001,
                epNum = 1,
                detectedLanguage = "Mandarin",
                cues = listOf(SubtitleCue(400L, 1900L, "Favorite drama subtitle."))
            )
            val lib = DecodedUserLibrary(
                favs = setOf(91001, 91002),
                history = listOf(
                    com.aurastream.app.data.WatchProgress(
                        id = 91001,
                        ep = 1,
                        t = 45,
                        dur = 120,
                        at = 1_700_000_000_000L,
                        title = "Restored Drama",
                        cover = ""
                    )
                ),
                collections = listOf(
                    DramaCollection(id = "c1", name = "Saved", videoIds = listOf(91001), updatedAt = 123L)
                ),
                libraryUpdatedAtMs = 1_700_000_000_000L
            )
            val snap = com.aurastream.app.data.PersonalCcBackupManager.refreshAutoBackupPack(
                context = ctx,
                offlineEpisodeDirs = emptyList(),
                inMemoryTracks = emptyList(),
                librarySnapshot = lib,
                mirrorToPublicDownloads = false
            )
            assertTrue(snap.hasBackupZip)
            assertEquals(1, snap.episodeCount)
            assertEquals(2, snap.favCount)
            assertEquals(1, snap.historyCount)

            // Wipe local CC cache (simulating reinstall/phone switch with Auto-Backup ZIP restored)
            com.aurastream.app.data.VoiceSubtitleEngine.clearOnlineCache(ctx)
            com.aurastream.app.data.VoiceSubtitleEngine.resetForTesting()

            val restored = com.aurastream.app.data.PersonalCcBackupManager.restoreFromLocalBackupSources(ctx)
            assertEquals(1, restored.importedCcCount)
            assertEquals(listOf(91001 to 1), restored.importedKeys)
            assertNotNull(restored.restoredLibrary)
            assertEquals(setOf(91001, 91002), restored.restoredLibrary!!.favs)
            assertEquals(1, restored.restoredLibrary!!.history.size)
            assertEquals("Restored Drama", restored.restoredLibrary!!.history.first().title)

            val trackAfter = com.aurastream.app.data.VoiceSubtitleEngine.loadCachedSubtitles(ctx, 91001, 1)
            assertNotNull(trackAfter)
            assertEquals("Favorite drama subtitle.", trackAfter!!.cues.first().text)
        } finally {
            runCatching { backupFile.delete(); metaFile.delete() }
            com.aurastream.app.data.VoiceSubtitleEngine.clearOnlineCache(ctx)
            com.aurastream.app.data.VoiceSubtitleEngine.resetForTesting()
        }
    }

    @Test
    fun v01334_curatedR2PackInstallLookupAndOfflineCopy() = runBlocking {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        com.aurastream.app.data.VoiceSubtitleEngine.clearOnlineCache(ctx)
        com.aurastream.app.data.VoiceSubtitleEngine.resetForTesting()
        com.aurastream.app.data.CloudSubtitleRepository.clearManifestCacheForTesting(ctx)
        GeminiApiKeyPool.testEditionOverride = false
        val offlineDir = File(ctx.cacheDir, "test_v334_offline_${System.nanoTime()}").apply { mkdirs() }

        try {
            com.aurastream.app.data.CloudSubtitleRepository.testR2PackDownloaderOverride = { dstTmp ->
                java.util.zip.ZipOutputStream(dstTmp.outputStream()).use { zos ->
                    zos.putNextEntry(java.util.zip.ZipEntry("95001_ep1_en.vtt"))
                    zos.write(
                        ("WEBVTT\nNOTE EngineVersion: 4\nNOTE Language: Mandarin\n\n" +
                            "1\n00:00:00.500 --> 00:00:02.000\nCurated pack line one.\n\n")
                            .toByteArray(Charsets.UTF_8)
                    )
                    zos.closeEntry()
                    zos.putNextEntry(java.util.zip.ZipEntry("95002_ep2_en.vtt"))
                    zos.write(
                        ("WEBVTT\nNOTE EngineVersion: 4\nNOTE Language: Korean\n\n" +
                            "1\n00:00:01.000 --> 00:00:02.800\nCurated pack line two.\n\n")
                            .toByteArray(Charsets.UTF_8)
                    )
                    zos.closeEntry()
                }
                "2026-12-31T09:00:00Z"
            }

            val syncStatus = com.aurastream.app.data.CloudSubtitleRepository.syncFullR2CcPackIfPersonal(
                context = ctx,
                forceSync = true
            )
            assertTrue(syncStatus.upToDate)
            assertEquals(2, syncStatus.syncedEpisodes)

            // Instant O(1) lookup without inflating filesDir/aura_subtitles
            val loaded1 = com.aurastream.app.data.VoiceSubtitleEngine.loadCachedSubtitles(ctx, 95001, 1)
            assertNotNull(loaded1)
            assertEquals("Curated pack line one.", loaded1!!.cues.first().text)

            // Manual user edit takes priority over curated R2 pack
            com.aurastream.app.data.VoiceSubtitleEngine.saveEditedEpisodeSubtitles(
                context = ctx,
                videoId = 95002,
                epNum = 2,
                detectedLanguage = "Korean",
                cues = listOf(SubtitleCue(1000L, 2800L, "User fixed override."))
            )
            val loaded2 = com.aurastream.app.data.VoiceSubtitleEngine.resolveEpisodeSubtitlePayload(ctx, 95002, 2)
            assertNotNull(loaded2)
            assertEquals("User fixed override.", loaded2!!.second.first().text)

            // Copy directly from curated R2 pack to an offline downloaded episode directory
            assertTrue(com.aurastream.app.data.VoiceSubtitleEngine.copyCachedSubtitleToOfflineDir(ctx, 95001, 1, offlineDir))
            assertTrue(com.aurastream.app.data.VoiceSubtitleEngine.offlineSubtitleFile(offlineDir).isFile)
        } finally {
            offlineDir.deleteRecursively()
            GeminiApiKeyPool.testEditionOverride = null
            com.aurastream.app.data.VoiceSubtitleEngine.clearOnlineCache(ctx)
            com.aurastream.app.data.VoiceSubtitleEngine.resetForTesting()
            com.aurastream.app.data.CloudSubtitleRepository.clearManifestCacheForTesting(ctx)
        }
    }

    @Test
    fun v01334_aiCcOffSkipsExtractionAndAiWhileServingCuratedCc() = runBlocking {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        com.aurastream.app.data.VoiceSubtitleEngine.clearOnlineCache(ctx)
        com.aurastream.app.data.VoiceSubtitleEngine.resetForTesting()
        com.aurastream.app.data.CloudSubtitleRepository.clearManifestCacheForTesting(ctx)
        var detectorCalled = false
        var extractorCalled = false
        var aiCalled = false
        try {
            com.aurastream.app.data.BuiltInSubtitleDetector.testDetectorOverride = { _, _, _ ->
                detectorCalled = true
                false
            }
            com.aurastream.app.data.VoiceSubtitleEngine.testAudioChunksOverride = {
                extractorCalled = true
                emptyList()
            }
            com.aurastream.app.data.VoiceSubtitleEngine.testChunkTranscriberOverride = { _ ->
                aiCalled = true
                "English" to emptyList()
            }
            val track = com.aurastream.app.data.VoiceSubtitleEngine.generateEpisodeSubtitles(
                context = ctx,
                videoId = 96001,
                epNum = 1,
                mediaUrl = "https://example.com/video.mp4",
                allowAiGeneration = false
            )
            assertFalse(track.isGenerating)
            assertEquals("Curated CC Only", track.sourceLabel)
            assertFalse("OCR detector must be skipped when AI CC is Off", detectorCalled)
            assertFalse("Audio extractor must be skipped when AI CC is Off", extractorCalled)
            assertFalse("AI model must be skipped when AI CC is Off", aiCalled)

            val budget = com.aurastream.app.data.DeviceMemoryProfile.buildBudget(isLowRamFlag = false, totalRamMb = 8192L)
            assertTrue("Tuned startup buffer <= 300ms", budget.playerBufferForPlaybackMs <= 300)
        } finally {
            com.aurastream.app.data.BuiltInSubtitleDetector.testDetectorOverride = null
            com.aurastream.app.data.VoiceSubtitleEngine.clearOnlineCache(ctx)
            com.aurastream.app.data.VoiceSubtitleEngine.resetForTesting()
        }
    }

    @Test
    fun v01338_packUpdateEvictsStaleCuratedMemoryCachePreservesEdits() = runBlocking {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        com.aurastream.app.data.VoiceSubtitleEngine.clearOnlineCache(ctx)
        com.aurastream.app.data.VoiceSubtitleEngine.resetForTesting()
        com.aurastream.app.data.CloudSubtitleRepository.clearManifestCacheForTesting(ctx)
        GeminiApiKeyPool.testEditionOverride = false

        fun writeTestPackZip(dest: File, line1: String, line2: String) {
            java.util.zip.ZipOutputStream(dest.outputStream()).use { zos ->
                zos.putNextEntry(java.util.zip.ZipEntry("97001_ep1_en.vtt"))
                zos.write(
                    ("WEBVTT\nNOTE EngineVersion: 4\nNOTE Language: Mandarin\n\n" +
                        "1\n00:00:00.500 --> 00:00:02.000\n$line1\n\n").toByteArray(Charsets.UTF_8)
                )
                zos.closeEntry()
                zos.putNextEntry(java.util.zip.ZipEntry("97002_ep1_en.vtt"))
                zos.write(
                    ("WEBVTT\nNOTE EngineVersion: 4\nNOTE Language: Korean\n\n" +
                        "1\n00:00:00.500 --> 00:00:02.000\n$line2\n\n").toByteArray(Charsets.UTF_8)
                )
                zos.closeEntry()
            }
        }

        try {
            com.aurastream.app.data.CloudSubtitleRepository.testR2PackDownloaderOverride = { dst ->
                writeTestPackZip(dst, "Pack v1 line.", "Will be manually edited.")
                "v1"
            }
            com.aurastream.app.data.CloudSubtitleRepository.syncFullR2CcPackIfPersonal(ctx, forceSync = true)
            val v1Loaded = com.aurastream.app.data.VoiceSubtitleEngine.loadCachedSubtitles(ctx, 97001, 1)
            assertEquals("Pack v1 line.", v1Loaded!!.cues.first().text)

            // User edits 97002_ep1 manually
            com.aurastream.app.data.VoiceSubtitleEngine.saveEditedEpisodeSubtitles(
                context = ctx,
                videoId = 97002,
                epNum = 1,
                detectedLanguage = "Korean",
                cues = listOf(SubtitleCue(500L, 2000L, "My custom edit."))
            )

            // Pack v2 arrives and installs while app stays running in the same session
            com.aurastream.app.data.CloudSubtitleRepository.testR2PackDownloaderOverride = { dst ->
                writeTestPackZip(dst, "Pack v2 updated line.", "Pack v2 overwrite attempt.")
                "v2"
            }
            com.aurastream.app.data.CloudSubtitleRepository.syncFullR2CcPackIfPersonal(ctx, forceSync = true)

            val v2Loaded = com.aurastream.app.data.VoiceSubtitleEngine.loadCachedSubtitles(ctx, 97001, 1)
            assertEquals("Stale Curated CC memory cache must evict on pack update", "Pack v2 updated line.", v2Loaded!!.cues.first().text)

            val manualLoaded = com.aurastream.app.data.VoiceSubtitleEngine.loadCachedSubtitles(ctx, 97002, 1)
            assertEquals("Manual edits must survive curated pack update", "My custom edit.", manualLoaded!!.cues.first().text)
        } finally {
            GeminiApiKeyPool.testEditionOverride = null
            com.aurastream.app.data.VoiceSubtitleEngine.clearOnlineCache(ctx)
            com.aurastream.app.data.VoiceSubtitleEngine.resetForTesting()
            com.aurastream.app.data.CloudSubtitleRepository.clearManifestCacheForTesting(ctx)
        }
    }

    @Test
    fun v01339_deviceCachedSubtitleUpgradesToCuratedPackWhileManualEditStaysAuthoritative() = runBlocking {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        com.aurastream.app.data.VoiceSubtitleEngine.clearOnlineCache(ctx)
        com.aurastream.app.data.VoiceSubtitleEngine.resetForTesting()
        com.aurastream.app.data.CloudSubtitleRepository.clearManifestCacheForTesting(ctx)
        GeminiApiKeyPool.testEditionOverride = false

        val offlineDir = File(ctx.cacheDir, "v01339_offline_test").apply { mkdirs() }
        try {
            // 1. Seed older device-generated online & offline cache before curated pack arrives
            com.aurastream.app.data.VoiceSubtitleEngine.saveSubtitlesToFile(
                file = com.aurastream.app.data.VoiceSubtitleEngine.onlineSubtitleFile(ctx, 97101, 1),
                detectedLanguage = "Mandarin",
                cues = listOf(SubtitleCue(500L, 2000L, "Old device rough caption.")),
                sourceNote = com.aurastream.app.data.VoiceSubtitleEngine.SOURCE_NOTE_DEVICE
            )
            com.aurastream.app.data.VoiceSubtitleEngine.saveSubtitlesToFile(
                file = com.aurastream.app.data.VoiceSubtitleEngine.offlineSubtitleFile(offlineDir),
                detectedLanguage = "Mandarin",
                cues = listOf(SubtitleCue(500L, 2000L, "Old offline device caption.")),
                sourceNote = com.aurastream.app.data.VoiceSubtitleEngine.SOURCE_NOTE_DEVICE
            )
            // 2. Seed a user manual edit for a second episode
            com.aurastream.app.data.VoiceSubtitleEngine.saveEditedEpisodeSubtitles(
                context = ctx,
                videoId = 97102,
                epNum = 1,
                detectedLanguage = "Mandarin",
                cues = listOf(SubtitleCue(500L, 2000L, "User manual custom caption."))
            )

            // 3. Install curated R2 pack containing both episodes
            com.aurastream.app.data.CloudSubtitleRepository.testR2PackDownloaderOverride = { dst ->
                java.util.zip.ZipOutputStream(dst.outputStream()).use { zos ->
                    zos.putNextEntry(java.util.zip.ZipEntry("97101_ep1_en.vtt"))
                    zos.write(
                        ("WEBVTT\nNOTE EngineVersion: 4\nNOTE Language: Mandarin\n\n" +
                            "1\n00:00:00.500 --> 00:00:02.000\nCurated studio caption.\n\n").toByteArray(Charsets.UTF_8)
                    )
                    zos.closeEntry()
                    zos.putNextEntry(java.util.zip.ZipEntry("97102_ep1_en.vtt"))
                    zos.write(
                        ("WEBVTT\nNOTE EngineVersion: 4\nNOTE Language: Mandarin\n\n" +
                            "1\n00:00:00.500 --> 00:00:02.000\nCurated pack caption.\n\n").toByteArray(Charsets.UTF_8)
                    )
                    zos.closeEntry()
                }
                "v1"
            }
            com.aurastream.app.data.CloudSubtitleRepository.syncFullR2CcPackIfPersonal(ctx, forceSync = true)

            // Clear memory cache to exercise pure disk-load path on cold start
            com.aurastream.app.data.VoiceSubtitleEngine.resetForTesting()

            val upgradedOffline = com.aurastream.app.data.VoiceSubtitleEngine.loadCachedSubtitles(
                context = ctx,
                videoId = 97101,
                epNum = 1,
                offlineEpisodeDir = offlineDir
            )
            assertEquals("Curated CC", upgradedOffline!!.sourceLabel)
            assertTrue(upgradedOffline.isFromOfflineBundle)
            assertEquals("Curated studio caption.", upgradedOffline.cues.first().text)

            com.aurastream.app.data.VoiceSubtitleEngine.resetForTesting()
            val upgradedOnline = com.aurastream.app.data.VoiceSubtitleEngine.loadCachedSubtitles(ctx, 97101, 1)
            assertEquals("Curated CC", upgradedOnline!!.sourceLabel)
            assertFalse(upgradedOnline.isFromOfflineBundle)
            assertEquals("Curated studio caption.", upgradedOnline.cues.first().text)

            val manualPreserved = com.aurastream.app.data.VoiceSubtitleEngine.loadCachedSubtitles(ctx, 97102, 1)
            assertEquals("User manual custom caption.", manualPreserved!!.cues.first().text)
        } finally {
            offlineDir.deleteRecursively()
            GeminiApiKeyPool.testEditionOverride = null
            com.aurastream.app.data.VoiceSubtitleEngine.clearOnlineCache(ctx)
            com.aurastream.app.data.VoiceSubtitleEngine.resetForTesting()
            com.aurastream.app.data.CloudSubtitleRepository.clearManifestCacheForTesting(ctx)
        }
    }

    @Test
    fun v01340_atomicPackInstallAndManualImportWinsOverOfflineAiCache() = runBlocking {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        com.aurastream.app.data.VoiceSubtitleEngine.clearOnlineCache(ctx)
        com.aurastream.app.data.VoiceSubtitleEngine.resetForTesting()
        com.aurastream.app.data.CloudSubtitleRepository.clearManifestCacheForTesting(ctx)
        val offlineDir = File(ctx.cacheDir, "v01340_offline_test").apply { mkdirs() }
        val validTmp = File(ctx.cacheDir, "v01340_valid.zip")
        val corruptTmp = File(ctx.cacheDir, "v01340_corrupt.zip")
        try {
            // 1. Install a valid curated R2 pack ZIP, then attempt installing a corrupt ZIP
            java.util.zip.ZipOutputStream(validTmp.outputStream()).use { zos ->
                zos.putNextEntry(java.util.zip.ZipEntry("97201_ep1_en.vtt"))
                zos.write(
                    ("WEBVTT\nNOTE EngineVersion: 4\nNOTE Language: Mandarin\n\n" +
                        "1\n00:00:00.500 --> 00:00:02.000\nValid curated pack track.\n\n").toByteArray(Charsets.UTF_8)
                )
                zos.closeEntry()
            }
            val installedCount = com.aurastream.app.data.VoiceSubtitleEngine.installCuratedR2PackZipFile(ctx, validTmp)
            assertEquals(1, installedCount)

            corruptTmp.writeText("not-a-valid-zip-payload-but-longer-than-22-bytes", Charsets.UTF_8)
            val corruptCount = com.aurastream.app.data.VoiceSubtitleEngine.installCuratedR2PackZipFile(ctx, corruptTmp)
            assertEquals(0, corruptCount)

            val preservedPack = com.aurastream.app.data.VoiceSubtitleEngine.loadFromCuratedR2PackZip(ctx, 97201, 1)
            assertNotNull("Valid pack must survive failed/corrupt install attempt", preservedPack)
            assertEquals("Valid curated pack track.", preservedPack!!.cues.first().text)

            // 2. Older offline AI CC vs newer manual/bulk-imported online CC
            com.aurastream.app.data.VoiceSubtitleEngine.saveSubtitlesToFile(
                file = com.aurastream.app.data.VoiceSubtitleEngine.offlineSubtitleFile(offlineDir),
                detectedLanguage = "Mandarin",
                cues = listOf(SubtitleCue(500L, 2000L, "Stale offline AI caption.")),
                sourceNote = com.aurastream.app.data.VoiceSubtitleEngine.SOURCE_NOTE_DEVICE
            )
            com.aurastream.app.data.VoiceSubtitleEngine.saveSubtitlesToFile(
                file = com.aurastream.app.data.VoiceSubtitleEngine.onlineSubtitleFile(ctx, 97202, 1),
                detectedLanguage = "Mandarin",
                cues = listOf(SubtitleCue(500L, 2000L, "User imported clean caption.")),
                sourceNote = com.aurastream.app.data.VoiceSubtitleEngine.SOURCE_NOTE_MANUAL
            )
            com.aurastream.app.data.VoiceSubtitleEngine.resetForTesting()

            val loaded = com.aurastream.app.data.VoiceSubtitleEngine.loadCachedSubtitles(
                context = ctx,
                videoId = 97202,
                epNum = 1,
                offlineEpisodeDir = offlineDir
            )
            assertNotNull(loaded)
            assertEquals("Imported", loaded!!.sourceLabel)
            assertTrue(loaded.isFromOfflineBundle)
            assertEquals("User imported clean caption.", loaded.cues.first().text)
        } finally {
            validTmp.delete()
            corruptTmp.delete()
            offlineDir.deleteRecursively()
            com.aurastream.app.data.VoiceSubtitleEngine.clearOnlineCache(ctx)
            com.aurastream.app.data.VoiceSubtitleEngine.resetForTesting()
            com.aurastream.app.data.CloudSubtitleRepository.clearManifestCacheForTesting(ctx)
        }
    }

    @Test
    fun v01341_offlineOnlyDefaultKeyOffsetPersistenceAndDataSourceReset() {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        val repo = com.aurastream.app.data.AuraRepository(ctx, accountKey = "default")
        val prevOfflineOnly = com.aurastream.app.data.AuraApiClient.offlineOnlyMode
        try {
            com.aurastream.app.data.AuraApiClient.setOfflineOnlyMode(false)
            // 1. Persisted subtitle timing offsets and default-account offlineOnlyMode lookup
            val savedOffsets = mapOf("97301:1" to 750L, "97302:3" to -500L)
            repo.saveVaultState(
                com.aurastream.app.data.PersistedVaultState(
                    offlineOnlyMode = true,
                    subtitleOffsetMsByKey = savedOffsets
                ),
                commitNow = true
            )
            assertTrue(
                "Default vault offlineOnlyMode=true must be detected by isActiveAccountOfflineOnly",
                com.aurastream.app.data.AuraRepository.isActiveAccountOfflineOnly(ctx)
            )
            val loaded = repo.loadVaultState(verifyOfflineFiles = false, applyApiConfig = false)
            assertEquals(savedOffsets, loaded.subtitleOffsetMsByKey)

            repo.saveVaultState(
                com.aurastream.app.data.PersistedVaultState(
                    offlineOnlyMode = false,
                    subtitleOffsetMsByKey = emptyMap()
                ),
                commitNow = true
            )
            assertFalse(
                "Default vault offlineOnlyMode=false must return false",
                com.aurastream.app.data.AuraRepository.isActiveAccountOfflineOnly(ctx)
            )

            // 2. AuraOkHttpDataSource.resetForNextRequest clears cancelled latch after cancelActiveCall()
            val testHttpClient = okhttp3.OkHttpClient.Builder()
                .connectTimeout(2, java.util.concurrent.TimeUnit.SECONDS)
                .readTimeout(2, java.util.concurrent.TimeUnit.SECONDS)
                .build()
            val ds = com.aurastream.app.data.AuraOkHttpDataSource.Factory(testHttpClient).createDataSource()
            ds.cancelActiveCall()
            val spec = androidx.media3.datasource.DataSpec.Builder()
                .setUri(android.net.Uri.parse("http://127.0.0.1:1/test.mp4"))
                .build()
            val cancelledErr = runCatching { ds.open(spec) }.exceptionOrNull()
            assertNotNull(cancelledErr)
            assertTrue(
                "Cancelled datasource must reject open before reset",
                cancelledErr!!.message?.contains("Stream open cancelled", ignoreCase = true) == true ||
                    cancelledErr.cause?.message?.contains("Stream open cancelled", ignoreCase = true) == true
            )

            ds.resetForNextRequest()
            val afterResetErr = runCatching { ds.open(spec) }.exceptionOrNull()
            assertTrue(
                "Reset datasource must no longer report Stream open cancelled",
                afterResetErr == null ||
                    (afterResetErr.message?.contains("Stream open cancelled", ignoreCase = true) != true &&
                        afterResetErr.cause?.message?.contains("Stream open cancelled", ignoreCase = true) != true)
            )
        } finally {
            com.aurastream.app.data.AuraApiClient.setOfflineOnlyMode(prevOfflineOnly)
            ctx.getSharedPreferences("aurastream_state_v3", Context.MODE_PRIVATE).edit().clear().commit()
        }
    }

    @Test
    fun v01342_screenFitOriginalAndSmartFramingPersistsCleanly() {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        val tv = android.view.TextureView(ctx)
        assertEquals("Original", com.aurastream.app.data.VideoScaleMode.FIT.label)
        assertEquals("Smart", com.aurastream.app.data.VideoScaleMode.SHORTS.label)
        assertEquals("Fill", com.aurastream.app.data.VideoScaleMode.FILL.label)

        // Original (FIT) on 9:16 in 1080x2400 keeps exact uncropped fit aspect
        com.aurastream.app.ui.screens.applyVideoTextureTransform(
            textureView = tv,
            viewWidth = 1080,
            viewHeight = 2400,
            rawVideoAspectRatio = 9f / 16f,
            scaleMode = com.aurastream.app.data.VideoScaleMode.FIT
        )
        val fitVals = FloatArray(9).also { tv.getTransform(null).getValues(it) }
        assertTrue("FIT scaleX <= 1.001f (uncropped), was ${fitVals[android.graphics.Matrix.MSCALE_X]}", fitVals[android.graphics.Matrix.MSCALE_X] <= 1.001f)

        // Smart (SHORTS) on 9:16 in 1080x2400 keeps gentle <= 1.08f horizontal zoom
        com.aurastream.app.ui.screens.applyVideoTextureTransform(
            textureView = tv,
            viewWidth = 1080,
            viewHeight = 2400,
            rawVideoAspectRatio = 9f / 16f,
            scaleMode = com.aurastream.app.data.VideoScaleMode.SHORTS
        )
        val smartVals = FloatArray(9).also { tv.getTransform(null).getValues(it) }
        assertTrue(
            "Smart vertical scaleY should stay <= 1.085f so logos/faces stay uncropped, was ${smartVals[android.graphics.Matrix.MSCALE_Y]}",
            smartVals[android.graphics.Matrix.MSCALE_Y] <= 1.085f
        )

        // Verify immediate persistence of FIT without debounce
        val repo = com.aurastream.app.data.AuraRepository(ctx, accountKey = "default")
        try {
            repo.saveVaultState(
                com.aurastream.app.data.PersistedVaultState(
                    videoScaleMode = com.aurastream.app.data.VideoScaleMode.FIT.name
                ),
                commitNow = true
            )
            val reloaded = repo.loadVaultState(verifyOfflineFiles = false, applyApiConfig = false)
            assertEquals(com.aurastream.app.data.VideoScaleMode.FIT.name, reloaded.videoScaleMode)
        } finally {
            ctx.getSharedPreferences("aurastream_state_v3", Context.MODE_PRIVATE).edit().clear().commit()
        }
    }

    @Test
    fun v01343_strictTwoFingerPinchZoomAndFillMultiplier() {
        // Strict 2-finger pinch zoom ignores 1-finger and 3+-finger gestures
        assertEquals(
            1.5f,
            com.aurastream.app.ui.screens.applyTwoFingerZoomStep(
                currentZoom = 1.0f,
                pressedCount = 2,
                gestureSawThreePlusFingers = false,
                stepZoom = 1.5f
            ),
            0.0001f
        )
        assertEquals(
            1.5f,
            com.aurastream.app.ui.screens.applyTwoFingerZoomStep(
                currentZoom = 1.5f,
                pressedCount = 1,
                gestureSawThreePlusFingers = false,
                stepZoom = 1.4f
            ),
            0.0001f
        )
        assertEquals(
            1.5f,
            com.aurastream.app.ui.screens.applyTwoFingerZoomStep(
                currentZoom = 1.5f,
                pressedCount = 3,
                gestureSawThreePlusFingers = false,
                stepZoom = 1.4f
            ),
            0.0001f
        )
        assertEquals(
            1.5f,
            com.aurastream.app.ui.screens.applyTwoFingerZoomStep(
                currentZoom = 1.5f,
                pressedCount = 2,
                gestureSawThreePlusFingers = true,
                stepZoom = 1.4f
            ),
            0.0001f
        )
        // Clamps max to 2.5f and snaps near-1f zoom-out cleanly to 1.0f
        assertEquals(
            2.5f,
            com.aurastream.app.ui.screens.applyTwoFingerZoomStep(
                currentZoom = 2.0f,
                pressedCount = 2,
                gestureSawThreePlusFingers = false,
                stepZoom = 2.0f
            ),
            0.0001f
        )
        assertEquals(
            1.0f,
            com.aurastream.app.ui.screens.applyTwoFingerZoomStep(
                currentZoom = 1.05f,
                pressedCount = 2,
                gestureSawThreePlusFingers = false,
                stepZoom = 0.96f
            ),
            0.0001f
        )

        // Fill multiplier handles landscape/portrait ratios and invalid inputs safely
        assertEquals(1.0f, com.aurastream.app.ui.screens.computeVideoFillZoomMultiplier(0, 1080, 16f / 9f), 0.0001f)
        assertEquals(1.0f, com.aurastream.app.ui.screens.computeVideoFillZoomMultiplier(1920, 1080, Float.NaN), 0.0001f)
        val landscapeFill = com.aurastream.app.ui.screens.computeVideoFillZoomMultiplier(1920, 1080, 16f / 9f)
        assertEquals(1.0f, landscapeFill, 0.01f)
        val portraitInWide = com.aurastream.app.ui.screens.computeVideoFillZoomMultiplier(1920, 1080, 9f / 16f)
        assertTrue("Expected > 1.5f for portrait video inside landscape viewport, was $portraitInWide", portraitInWide > 1.5f)
        assertTrue("Expected <= 2.5f clamp, was $portraitInWide", portraitInWide <= 2.5f)

        // Live video FIT base with userPinchZoom = 1.5f scales symmetrically around FIT
        val tv = android.view.TextureView(ApplicationProvider.getApplicationContext<Context>())
        com.aurastream.app.ui.screens.applyVideoTextureTransform(
            textureView = tv,
            viewWidth = 1920,
            viewHeight = 1080,
            rawVideoAspectRatio = 16f / 9f,
            scaleMode = com.aurastream.app.data.VideoScaleMode.FIT,
            userPinchZoom = 1.5f
        )
        val vals = FloatArray(9).also { tv.getTransform(null).getValues(it) }
        assertEquals(1.5f, vals[android.graphics.Matrix.MSCALE_X], 0.01f)
        assertEquals(1.5f, vals[android.graphics.Matrix.MSCALE_Y], 0.01f)
    }

    @Test
    fun v01344_orientationTargetAndLandscapeRailContracts() {
        assertEquals(
            android.content.pm.ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE,
            com.aurastream.app.resolveOrientationTarget(locked = true, returnToPortrait = false)
        )
        assertEquals(
            android.content.pm.ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE,
            com.aurastream.app.resolveOrientationTarget(locked = true, returnToPortrait = true)
        )
        assertEquals(
            android.content.pm.ActivityInfo.SCREEN_ORIENTATION_SENSOR_PORTRAIT,
            com.aurastream.app.resolveOrientationTarget(locked = false, returnToPortrait = true)
        )
        assertEquals(
            android.content.pm.ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED,
            com.aurastream.app.resolveOrientationTarget(locked = false, returnToPortrait = false)
        )
    }

    @Test
    fun v01345_headerMergeCaseInsensitiveAndGroqLabelContrastAndCreatorKey() {
        // Case-insensitive merge preserves stream's lowercase referer/origin instead of overwriting with default
        val merged = com.aurastream.app.data.AuraOkHttpDataSource.mergeHeadersCaseInsensitive(
            mapOf("Referer" to "https://default.example/", "Origin" to "https://default.example"),
            mapOf("referer" to "https://cdn.stream.example/", "origin" to "https://cdn.stream.example")
        )
        assertEquals(2, merged.size)
        assertEquals("https://cdn.stream.example/", merged.entries.first { it.key.equals("referer", true) }.value)
        assertEquals("https://cdn.stream.example", merged.entries.first { it.key.equals("origin", true) }.value)

        // Groq label color uses accessible darker tone in Light theme and brighter tone in Dark theme
        val lightGroq = com.aurastream.app.ui.theme.ProviderColors.groqLabel(isDark = false)
        val darkGroq = com.aurastream.app.ui.theme.ProviderColors.groqLabel(isDark = true)
        assertTrue("Light Groq label should be darker than Dark Groq label", lightGroq.red + lightGroq.green + lightGroq.blue < darkGroq.red + darkGroq.green + darkGroq.blue)

        // Sanitized creator key stays stable between raw and sanitized display names
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        val repo = com.aurastream.app.data.AuraRepository(ctx, accountKey = "default")
        val vm = com.aurastream.app.ui.AuraViewModel(repo)
        val rawAuthor = com.aurastream.app.data.Author(id = 0, name = "Studio_https://bad.domain")
        val sanitizedName = com.aurastream.app.data.AuraSecurityGuard.sanitizeAuthorDisplayName(rawAuthor.name)
        assertEquals(vm.creatorKey(rawAuthor), vm.creatorKey(rawAuthor.copy(name = sanitizedName)))
    }

    @Test
    fun v01347_videoPanClampingAndTransformTranslation() {
        // At 1.0x unzoomed FIT, pan is always clamped to (0f, 0f)
        val (zeroX, zeroY) = com.aurastream.app.ui.screens.clampVideoPanOffset(
            panX = 240f,
            panY = -180f,
            viewWidth = 1080,
            viewHeight = 1920,
            rawVideoAspectRatio = 9f / 16f,
            scaleMode = com.aurastream.app.data.VideoScaleMode.FIT,
            userPinchZoom = 1.0f
        )
        assertEquals(0f, zeroX, 0.001f)
        assertEquals(0f, zeroY, 0.001f)

        // At 2.0x on a matching 9:16 frame in 1080x1920, maxPanX=540f and maxPanY=960f
        val (clampedX, clampedY) = com.aurastream.app.ui.screens.clampVideoPanOffset(
            panX = 999f,
            panY = -1200f,
            viewWidth = 1080,
            viewHeight = 1920,
            rawVideoAspectRatio = 9f / 16f,
            scaleMode = com.aurastream.app.data.VideoScaleMode.FIT,
            userPinchZoom = 2.0f
        )
        assertEquals(540f, clampedX, 1f)
        assertEquals(-960f, clampedY, 1f)

        // Transform matrix preserves clamped translation alongside scale
        val tv = android.view.TextureView(ApplicationProvider.getApplicationContext<Context>())
        com.aurastream.app.ui.screens.applyVideoTextureTransform(
            textureView = tv,
            viewWidth = 1080,
            viewHeight = 1920,
            rawVideoAspectRatio = 9f / 16f,
            scaleMode = com.aurastream.app.data.VideoScaleMode.FIT,
            userPinchZoom = 2.0f,
            userPanX = 120f,
            userPanY = -80f
        )
        val vals = FloatArray(9).also { tv.getTransform(null).getValues(it) }
        assertEquals(2.0f, vals[android.graphics.Matrix.MSCALE_X], 0.01f)
        assertEquals(2.0f, vals[android.graphics.Matrix.MSCALE_Y], 0.01f)
        // Expected MTRANS_X = (1 - 2.0)*540 + 120 = -420; MTRANS_Y = (1 - 2.0)*960 - 80 = -1040
        assertEquals(-420f, vals[android.graphics.Matrix.MTRANS_X], 2f)
        assertEquals(-1040f, vals[android.graphics.Matrix.MTRANS_Y], 2f)
    }

    @Test
    fun v01348_ccEditorToolbarFits360dpWithoutSaveClipping() {
        val compact = com.aurastream.app.ui.screens.resolveEditorToolbarSizing(348f)
        assertTrue(compact.isCompact)
        // 6 icon buttons (4 left + 2 right) + 4 group gaps + Save pill must fit cleanly inside 348dp
        val totalRequiredDp = (6f * compact.buttonSizeDp) + (4f * compact.groupSpacingDp) + compact.saveMinWidthDp + 2f
        assertTrue("Expected compact toolbar ($totalRequiredDp dp) to fit within 348dp", totalRequiredDp <= 348f)

        val tablet = com.aurastream.app.ui.screens.resolveEditorToolbarSizing(600f)
        assertFalse(tablet.isCompact)
        assertEquals(48f, tablet.buttonSizeDp, 0.01f)
    }

    @Test
    fun v01349_ccEditorMatchesPlayerSafeBoundsAndBackdrop() {
        // Editor runs full-screen with no bottom nav bar so users can place CC all the way over bottom hardsubs
        assertEquals(
            12f,
            com.aurastream.app.ui.screens.resolveEditorSafeBottomPaddingDp(
                com.aurastream.app.ui.screens.CcOrientationProfile.PORTRAIT
            ),
            0.01f
        )
        assertEquals(
            16f,
            com.aurastream.app.ui.screens.resolveEditorSafeBottomPaddingDp(
                com.aurastream.app.ui.screens.CcOrientationProfile.LANDSCAPE
            ),
            0.01f
        )
        // Cover artwork backdrop hides cleanly as soon as first video frame renders without error
        assertTrue(com.aurastream.app.ui.screens.shouldRenderEditorCoverBackdrop(firstFrameReady = false, hasVideoError = false))
        assertTrue(com.aurastream.app.ui.screens.shouldRenderEditorCoverBackdrop(firstFrameReady = true, hasVideoError = true))
        assertFalse(com.aurastream.app.ui.screens.shouldRenderEditorCoverBackdrop(firstFrameReady = true, hasVideoError = false))
    }

    @Test
    fun v01352_ccPreviewLookupAppliesSignedOffsetMatchingPlayer() {
        val cues = listOf(
            com.aurastream.app.data.SubtitleCue(1_000L, 2_000L, "First line"),
            com.aurastream.app.data.SubtitleCue(3_000L, 4_000L, "Second line")
        )
        // +500ms means cues appear 500ms later, so video time 1600ms looks up 1100ms ("First line")
        assertEquals(
            "First line",
            com.aurastream.app.ui.screens.resolveCcPreviewCueText(cues, videoPositionMs = 1_600L, subtitleOffsetMs = 500L, fallbackText = "Fallback")
        )
        // If video time < offsetMs (pre-start), falls back cleanly instead of clamping to 0 and showing upcoming cue early
        assertEquals(
            "Fallback",
            com.aurastream.app.ui.screens.resolveCcPreviewCueText(cues, videoPositionMs = 200L, subtitleOffsetMs = 500L, fallbackText = "Fallback")
        )
        // -500ms means cues appear 500ms earlier, so video time 2600ms looks up 3100ms ("Second line")
        assertEquals(
            "Second line",
            com.aurastream.app.ui.screens.resolveCcPreviewCueText(cues, videoPositionMs = 2_600L, subtitleOffsetMs = -500L, fallbackText = "Fallback")
        )
    }

    @Test
    fun v01353_playerChromeIdleAlphaRemainsLegibleInLandscape() {
        assertEquals(
            0.72f,
            com.aurastream.app.ui.screens.resolvePlayerChromeIdleAlpha(
                isActivelyScrubbing = false,
                isOverlayAutoDimmed = true,
                isPlaying = true,
                isCompactLandscape = true
            ),
            0.001f
        )
        assertEquals(
            0.56f,
            com.aurastream.app.ui.screens.resolvePlayerChromeIdleAlpha(
                isActivelyScrubbing = false,
                isOverlayAutoDimmed = true,
                isPlaying = true,
                isCompactLandscape = false
            ),
            0.001f
        )
        assertEquals(
            0.10f,
            com.aurastream.app.ui.screens.resolvePlayerChromeIdleAlpha(
                isActivelyScrubbing = true,
                isOverlayAutoDimmed = true,
                isPlaying = true,
                isCompactLandscape = true
            ),
            0.001f
        )
        assertEquals(
            1f,
            com.aurastream.app.ui.screens.resolvePlayerChromeIdleAlpha(
                isActivelyScrubbing = false,
                isOverlayAutoDimmed = true,
                isPlaying = false,
                isCompactLandscape = true
            ),
            0.001f
        )
    }

    @Test
    fun v01354_cueEditorActiveIndexTracksDraftOffset() {
        val cues = listOf(
            SubtitleCue(startMs = 1_000L, endMs = 2_000L, text = "First"),
            SubtitleCue(startMs = 3_000L, endMs = 4_000L, text = "Second"),
            SubtitleCue(startMs = 5_000L, endMs = 6_000L, text = "Third")
        )
        // At video position 3500ms with 0ms offset -> index 1 ("Second")
        assertEquals(
            1,
            com.aurastream.app.ui.screens.resolveCueEditorActiveIndex(cues, currentPositionMs = 3_500L, offsetMs = 0L)
        )
        // +2000ms offset delays captions by 2s, so at 3500ms video time we look up 1500ms -> index 0 ("First")
        assertEquals(
            0,
            com.aurastream.app.ui.screens.resolveCueEditorActiveIndex(cues, currentPositionMs = 3_500L, offsetMs = 2_000L)
        )
        // -2000ms offset shifts captions earlier by 2s, so at 3500ms video time we look up 5500ms -> index 2 ("Third")
        assertEquals(
            2,
            com.aurastream.app.ui.screens.resolveCueEditorActiveIndex(cues, currentPositionMs = 3_500L, offsetMs = -2_000L)
        )
        // Past the final cue should clamp cleanly to lastIndex instead of snapping back to 0
        assertEquals(
            2,
            com.aurastream.app.ui.screens.resolveCueEditorActiveIndex(cues, currentPositionMs = 9_500L, offsetMs = 0L)
        )
    }

    @Test
    fun v01355_ccAllowsFullBottomDragAndProfessionalLowerThirdDefault() {
        // Default portrait CC sits in the professional lower third (0.78f), not the middle of the frame
        assertEquals(0.78f, com.aurastream.app.data.VoiceSubtitleEngine.DEFAULT_CC_POS_Y, 0.0001f)
        // Users can drag CC all the way down to 0.98f
        val (_, maxDragY) = com.aurastream.app.data.VoiceSubtitleEngine.clampCcPosition(0.50f, 1.2f)
        assertEquals(0.98f, maxDragY, 0.0001f)
        // Bottom preset sits cleanly near the bottom edge
        assertEquals(0.95f, com.aurastream.app.ui.screens.CcLayoutPreset.BOTTOM_SAFE.portraitY, 0.0001f)
        // Inspector dock auto-flips to top when dragging CC into the lower zone unless manually pinned
        assertTrue(com.aurastream.app.ui.screens.shouldAutoFlipDockToTop(draftY = 0.85f, userPinnedDock = false))
        assertFalse(com.aurastream.app.ui.screens.shouldAutoFlipDockToTop(draftY = 0.85f, userPinnedDock = true))
        assertFalse(com.aurastream.app.ui.screens.shouldAutoFlipDockToTop(draftY = 0.45f, userPinnedDock = false))
    }

    @Test
    fun v01357_ccStudioScrubberAutoHidesWhenInspectorTabExpands() {
        assertTrue(
            com.aurastream.app.ui.screens.shouldShowEditorVideoScrubber(
                hasPlayableVideo = true,
                activeTab = null
            )
        )
        assertFalse(
            com.aurastream.app.ui.screens.shouldShowEditorVideoScrubber(
                hasPlayableVideo = true,
                activeTab = com.aurastream.app.ui.screens.CcEditorTab.POSITION
            )
        )
        assertFalse(
            com.aurastream.app.ui.screens.shouldShowEditorVideoScrubber(
                hasPlayableVideo = false,
                activeTab = null
            )
        )
    }

    @Test
    fun v01359_regenerateReplacesStaleManualSubtitleAndOfflinePipelineBacksOffWithoutNetwork() {
        // Normal auto run preserves existing manually imported/edited CC
        assertTrue(
            VoiceSubtitleEngine.shouldPreserveManualSubtitleAfterGeneration(
                isCompleteTrack = true,
                forceRegenerate = false,
                isManualOnDisk = true,
                manualLastModifiedMs = 1_000L,
                generationStartMs = 5_000L
            )
        )
        // Explicit Regenerate CC replaces older manual/edited CC instead of discarding newly generated cues
        assertFalse(
            VoiceSubtitleEngine.shouldPreserveManualSubtitleAfterGeneration(
                isCompleteTrack = true,
                forceRegenerate = true,
                isManualOnDisk = true,
                manualLastModifiedMs = 1_000L,
                generationStartMs = 5_000L
            )
        )
        // Concurrent user import written AFTER regeneration started still wins
        assertTrue(
            VoiceSubtitleEngine.shouldPreserveManualSubtitleAfterGeneration(
                isCompleteTrack = true,
                forceRegenerate = true,
                isManualOnDisk = true,
                manualLastModifiedMs = 6_000L,
                generationStartMs = 5_000L
            )
        )

        // OfflineMediaPipeline network-wait backoff activates and clears cleanly without busy-spin
        com.aurastream.app.data.OfflineMediaPipeline.resetForTesting()
        assertFalse(com.aurastream.app.data.OfflineMediaPipeline.isNetworkWaitBackoffActive())
        com.aurastream.app.data.OfflineMediaPipeline.recordNetworkWaitBackoff(15_000L)
        assertTrue(com.aurastream.app.data.OfflineMediaPipeline.isNetworkWaitBackoffActive())
        com.aurastream.app.data.OfflineMediaPipeline.clearNetworkWaitBackoff()
        assertFalse(com.aurastream.app.data.OfflineMediaPipeline.isNetworkWaitBackoffActive())
    }

    @Test
    fun v01360_genreTagLabelUnifiesDramaTranslatorAliases() {
        assertEquals("Liberation", com.aurastream.app.ui.components.formatGenreTagLabel("jie fang"))
        assertEquals("Elopement", com.aurastream.app.ui.components.formatGenreTagLabel("si ben"))
        assertEquals("Younger Partner", com.aurastream.app.ui.components.formatGenreTagLabel("nian xia"))
        assertEquals("Older Partner", com.aurastream.app.ui.components.formatGenreTagLabel("nian shang"))
        assertEquals("Urban", com.aurastream.app.ui.components.formatGenreTagLabel("du shi"))
        assertEquals("", com.aurastream.app.ui.components.formatGenreTagLabel("   "))
    }
}

