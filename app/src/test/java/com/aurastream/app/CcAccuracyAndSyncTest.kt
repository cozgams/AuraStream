package com.aurastream.app

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.aurastream.app.data.CcStyle
import com.aurastream.app.data.CloudSubtitleRepository
import com.aurastream.app.data.CloudUploadStatus
import com.aurastream.app.data.CloudUserSettings
import com.aurastream.app.data.CloudUserSyncRepository
import com.aurastream.app.data.EpisodeAudioExtractor
import com.aurastream.app.data.EpisodeSubtitleTrack
import com.aurastream.app.data.ExtractedAudioChunk
import com.aurastream.app.data.GeminiApiKeyPool
import com.aurastream.app.data.Mp4ExtractionResult
import com.aurastream.app.data.SubtitleCue
import com.aurastream.app.data.VoiceSubtitleEngine
import com.aurastream.app.ui.screens.CcLayoutDraft
import com.aurastream.app.ui.screens.CcOrientationProfile
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import java.util.concurrent.atomic.AtomicInteger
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

    @Test
    fun shortHlsEpisodeUnder155SecondsExtractsInSingleFullPass() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val workDir = File(context.cacheDir, "single_pass_hls_${System.nanoTime()}").apply { mkdirs() }
        val adts = ByteArray(2048) { 0x55 }
        adts[0] = 0xFF.toByte()
        adts[1] = 0xF1.toByte()
        adts[2] = 0x50
        adts[3] = 0x80.toByte()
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
    fun cloudSubtitleCacheHitSkipsAiAndCompleteAiUploadPushesToCloud() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        VoiceSubtitleEngine.resetForTesting()
        VoiceSubtitleEngine.clearOnlineCache(context)
        GeminiApiKeyPool.resetForTesting(context)

        try {
            // Part A: Tier 2 Cloud Cache Hit skips AI completely and saves locally
            var aiInvocations = 0
            CloudSubtitleRepository.testFetchOverride = { videoId, epNum ->
                if (videoId == 44100 && epNum == 1) {
                    EpisodeSubtitleTrack(
                        videoId = videoId,
                        epNum = epNum,
                        detectedLanguage = "Mandarin",
                        cues = listOf(SubtitleCue(800L, 2_900L, "Instant cloud subtitle!"))
                    )
                } else null
            }
            VoiceSubtitleEngine.testChunkTranscriberOverride = {
                aiInvocations++
                "Mandarin" to emptyList()
            }

            val cloudHitTrack = VoiceSubtitleEngine.generateEpisodeSubtitles(
                context = context,
                videoId = 44100,
                epNum = 1,
                mediaUrl = "file:///unused.mp4"
            )
            assertEquals("Cloud cache hit must skip AI generation", 0, aiInvocations)
            assertEquals("Instant cloud subtitle!", cloudHitTrack.cues.single().text)
            assertTrue(
                "Cloud hit must persist into durable local storage",
                VoiceSubtitleEngine.onlineSubtitleFile(context, 44100, 1).exists()
            )

            // Part B: Tier 3 AI completion triggers automatic background cloud upload
            val uploaded = java.util.concurrent.atomic.AtomicReference<Pair<Int, Int>?>(null)
            CloudSubtitleRepository.testFetchOverride = { _, _ -> null }
            CloudSubtitleRepository.testUploadOverride = { vid, ep, _, cues ->
                if (cues.isNotEmpty()) uploaded.set(vid to ep)
                true
            }
            VoiceSubtitleEngine.testAudioChunksOverride = {
                listOf(ExtractedAudioChunk(0, 1, 0L, 20_000L, "audio/mp4", ByteArray(64) { 7 }))
            }
            VoiceSubtitleEngine.testChunkTranscriberOverride = {
                "Mandarin" to listOf(SubtitleCue(1_000L, 3_000L, "Freshly generated subtitle."))
            }

            val aiTrack = VoiceSubtitleEngine.generateEpisodeSubtitles(
                context = context,
                videoId = 44200,
                epNum = 3,
                mediaUrl = "file:///unused2.mp4"
            )
            assertFalse(aiTrack.isPartial)
            // Wait briefly for fire-and-forget cloud upload coroutine
            repeat(25) {
                if (uploaded.get() != null) return@repeat
                delay(20L)
            }
            assertEquals(44200 to 3, uploaded.get())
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
    fun publicEditionWithoutApiKeyStillRestoresSharedCloudSubtitleCache() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        VoiceSubtitleEngine.resetForTesting()
        VoiceSubtitleEngine.clearOnlineCache(context)
        GeminiApiKeyPool.resetForTesting(context)
        val offlineDir = File(context.cacheDir, "public_cloud_cc_${System.nanoTime()}").apply { mkdirs() }
        try {
            GeminiApiKeyPool.testEditionOverride = true // Public Edition with ZERO API keys
            CloudSubtitleRepository.testFetchOverride = { videoId, epNum ->
                if (videoId == 66100 && epNum == 2) {
                    EpisodeSubtitleTrack(
                        videoId = videoId,
                        epNum = epNum,
                        detectedLanguage = "Mandarin",
                        cues = listOf(SubtitleCue(500L, 2_400L, "Shared cloud line without API key.")),
                        sourceLabel = "Cloud CC"
                    )
                } else null
            }

            val restored = VoiceSubtitleEngine.tryRestoreFromCloudCache(
                context = context,
                videoId = 66100,
                epNum = 2,
                offlineEpisodeDir = offlineDir
            )
            assertTrue("Public Edition must restore shared cloud CC without an API key", restored != null)
            assertEquals("Shared cloud line without API key.", restored!!.cues.single().text)
            assertTrue("Restored track must also save into offline bundle dir", restored.isFromOfflineBundle)
            assertTrue(VoiceSubtitleEngine.offlineSubtitleFile(offlineDir).exists())
            assertTrue(VoiceSubtitleEngine.onlineSubtitleFile(context, 66100, 2).exists())
        } finally {
            VoiceSubtitleEngine.resetForTesting()
            VoiceSubtitleEngine.clearOnlineCache(context)
            GeminiApiKeyPool.resetForTesting(context)
            runCatching { offlineDir.deleteRecursively() }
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
    fun cloudSubtitleValidatesUtf8ByteLimitAndCachesNegativeMissUntilUpload() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        CloudSubtitleRepository.resetForTesting()
        try {
            // 25,000 em-dashes = 25,000 UTF-16 chars (<= 65,536), but 75,000 UTF-8 bytes (> 65,536 Firestore rule limit)
            val multiByteOversizedVtt = "WEBVTT\n\n" + "\u2014".repeat(25_000)
            assertTrue(multiByteOversizedVtt.length <= CloudSubtitleRepository.MAX_VTT_BYTES)
            assertFalse(
                "VTT exceeding 65,536 UTF-8 bytes must be rejected even if UTF-16 length is smaller",
                CloudSubtitleRepository.isValidUploadVttPayload(multiByteOversizedVtt)
            )
            assertTrue(
                "Normal valid WebVTT must pass UTF-8 byte validation",
                CloudSubtitleRepository.isValidUploadVttPayload("WEBVTT\n\n1\n00:00:01.000 --> 00:00:02.000\nHello.\n")
            )

            // Negative-miss cache avoids redundant cloud fetches until an upload invalidates it
            var fetchCalls = 0
            var cloudHasSubtitle = false
            CloudSubtitleRepository.testFetchOverride = { videoId, epNum ->
                fetchCalls++
                if (cloudHasSubtitle) {
                    EpisodeSubtitleTrack(
                        videoId = videoId,
                        epNum = epNum,
                        detectedLanguage = "Mandarin",
                        cues = listOf(SubtitleCue(1_000L, 2_500L, "Freshly uploaded cloud CC."))
                    )
                } else null
            }
            CloudSubtitleRepository.testUploadOverride = { _, _, _, _ ->
                cloudHasSubtitle = true
                true
            }

            assertEquals(null, CloudSubtitleRepository.fetchSharedSubtitle(context, 77300, 4))
            assertEquals(1, fetchCalls)
            // Immediate second lookup must hit negative-miss cache without issuing another Firestore read
            assertEquals(null, CloudSubtitleRepository.fetchSharedSubtitle(context, 77300, 4))
            assertEquals("Second fetch within TTL must hit negative-miss cache", 1, fetchCalls)

            // Uploading invalidates the negative-miss entry so subsequent fetches succeed immediately
            val uploaded = CloudSubtitleRepository.uploadSharedSubtitle(
                context = context,
                videoId = 77300,
                epNum = 4,
                detectedLanguage = "Mandarin",
                cues = listOf(SubtitleCue(1_000L, 2_500L, "Freshly uploaded cloud CC."))
            )
            assertTrue(uploaded)
            val fetchedAfterUpload = CloudSubtitleRepository.fetchSharedSubtitle(context, 77300, 4)
            assertEquals(2, fetchCalls)
            assertEquals("Freshly uploaded cloud CC.", fetchedAfterUpload?.cues?.single()?.text)
        } finally {
            CloudSubtitleRepository.resetForTesting()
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
    fun uploadSharedSubtitleDetailedReportsUploadedAlreadyInCloudAndFailedStatuses() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        CloudSubtitleRepository.resetForTesting()
        try {
            val cues = listOf(SubtitleCue(0L, 2_200L, "Everything is ready."))
            CloudSubtitleRepository.testDetailedUploadOverride = { videoId, _, _, _ ->
                when (videoId) {
                    10 -> CloudUploadStatus.UPLOADED
                    20 -> CloudUploadStatus.ALREADY_IN_CLOUD
                    else -> CloudUploadStatus.FAILED
                }
            }

            assertEquals(
                CloudUploadStatus.UPLOADED,
                CloudSubtitleRepository.uploadSharedSubtitleDetailed(context, 10, 1, "Mandarin", cues)
            )
            assertEquals(
                CloudUploadStatus.ALREADY_IN_CLOUD,
                CloudSubtitleRepository.uploadSharedSubtitleDetailed(context, 20, 1, "Mandarin", cues)
            )
            assertEquals(
                CloudUploadStatus.FAILED,
                CloudSubtitleRepository.uploadSharedSubtitleDetailed(context, 30, 1, "Mandarin", cues)
            )
            assertEquals(
                CloudUploadStatus.FAILED,
                CloudSubtitleRepository.uploadSharedSubtitleDetailed(context, 0, 1, "Mandarin", cues)
            )
            assertEquals(
                CloudUploadStatus.FAILED,
                CloudSubtitleRepository.uploadSharedSubtitleDetailed(context, 10, 1, "Mandarin", emptyList())
            )
            assertTrue(CloudSubtitleRepository.uploadSharedSubtitle(context, 10, 1, "Mandarin", cues))
            assertTrue(CloudSubtitleRepository.uploadSharedSubtitle(context, 20, 1, "Mandarin", cues))
            assertFalse(CloudSubtitleRepository.uploadSharedSubtitle(context, 30, 1, "Mandarin", cues))
        } finally {
            CloudSubtitleRepository.resetForTesting()
        }
    }

    @Test
    fun concurrentCloudSubtitleFetchesCoalesceIntoSingleLookup() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        CloudSubtitleRepository.resetForTesting()
        try {
            val lookupCount = AtomicInteger(0)
            CloudSubtitleRepository.testFetchOverride = { videoId, epNum ->
                lookupCount.incrementAndGet()
                delay(120L)
                EpisodeSubtitleTrack(
                    videoId = videoId,
                    epNum = epNum,
                    detectedLanguage = "Mandarin",
                    cues = listOf(SubtitleCue(500L, 2_300L, "Instant coalesced Firebase CC."))
                )
            }

            assertFalse(CloudSubtitleRepository.isConfirmedInCloud(91500, 2))
            val first = async { CloudSubtitleRepository.fetchSharedSubtitle(context, 91500, 2) }
            delay(20L)
            val second = async { CloudSubtitleRepository.fetchSharedSubtitle(context, 91500, 2) }

            val firstTrack = first.await()
            val secondTrack = second.await()

            assertEquals("Concurrent prefetch + playback lookups must coalesce into 1 cloud read", 1, lookupCount.get())
            assertEquals("Instant coalesced Firebase CC.", firstTrack?.cues?.single()?.text)
            assertEquals("Instant coalesced Firebase CC.", secondTrack?.cues?.single()?.text)
            assertTrue(
                "Successful Firebase fetch must mark track confirmed in cloud for O(1) upload deduplication",
                CloudSubtitleRepository.isConfirmedInCloud(91500, 2)
            )
        } finally {
            CloudSubtitleRepository.resetForTesting()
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
    fun coalescedCloudFetchSurvivesPrefetchCancellationWithoutPoisoningActivePlayer() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        CloudSubtitleRepository.resetForTesting()
        try {
            val lookupCount = AtomicInteger(0)
            CloudSubtitleRepository.testFetchOverride = { videoId, epNum ->
                lookupCount.incrementAndGet()
                delay(140L)
                EpisodeSubtitleTrack(
                    videoId = videoId,
                    epNum = epNum,
                    detectedLanguage = "Mandarin",
                    cues = listOf(SubtitleCue(400L, 2_100L, "Survived prefetch cancel."))
                )
            }

            val prefetchJob = async { CloudSubtitleRepository.fetchSharedSubtitle(context, 94100, 3) }
            delay(25L)
            val playerJob = async { CloudSubtitleRepository.fetchSharedSubtitle(context, 94100, 3) }
            delay(15L)
            prefetchJob.cancel()

            val playerTrack = playerJob.await()
            assertEquals("Coalesced fetch must still issue only 1 cloud lookup", 1, lookupCount.get())
            assertEquals(
                "Cancelling background prefetch must never poison active player with null",
                "Survived prefetch cancel.",
                playerTrack?.cues?.single()?.text
            )
            assertTrue(CloudSubtitleRepository.isConfirmedInCloud(94100, 3))
        } finally {
            CloudSubtitleRepository.resetForTesting()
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
            CloudSubtitleRepository.resetForTesting()
            VoiceSubtitleEngine.evictFromMemory(videoId, epNum)
            CloudSubtitleRepository.testFetchOverride = { vid, ep ->
                if (vid == videoId && ep == epNum) {
                    EpisodeSubtitleTrack(
                        videoId = vid,
                        epNum = ep,
                        cues = cues,
                        detectedLanguage = "Mandarin",
                        isGenerating = false
                    )
                } else null
            }
            // Populate memory cache via cloud restore, then delete online disk file to simulate a memory-only hit
            val restored = VoiceSubtitleEngine.tryRestoreFromCloudCache(context, videoId, epNum, offlineEpisodeDir = null)
            assertTrue(restored != null && restored.cues.size == 2)
            VoiceSubtitleEngine.onlineSubtitleFile(context, videoId, epNum).delete()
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
            CloudSubtitleRepository.resetForTesting()
            VoiceSubtitleEngine.evictFromMemory(videoId, epNum)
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
}



