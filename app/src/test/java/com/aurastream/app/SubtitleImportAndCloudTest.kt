package com.aurastream.app

import com.aurastream.app.data.CloudSubtitleRepository
import com.aurastream.app.data.VoiceSubtitleEngine
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SubtitleImportAndCloudTest {

    @Test
    fun parseImportedSubtitleText_supportsSrtWithBomHtmlAndAssTags() {
        val srt = "\uFEFF1\r\n00:00:01,250 --> 00:00:03,500\r\n{\\an8}<i>Hello</i> world!\r\nSecond line\r\n\r\n2\r\n00:00:04,000 --> 00:00:06,200\r\n{\\i1}Ready to watch?{\\i0}\r\n"
        val (lang, cues) = VoiceSubtitleEngine.parseImportedSubtitleText(srt)
        assertEquals("Imported", lang)
        assertEquals(2, cues.size)
        assertEquals(1250L, cues[0].startMs)
        assertEquals(3500L, cues[0].endMs)
        assertTrue(cues[0].text.contains("Hello world!"))
        assertFalse(cues[0].text.contains("\\an8"))
        assertEquals(4000L, cues[1].startMs)
        assertEquals("Ready to watch?", cues[1].text)
    }

    @Test
    fun parseImportedSubtitleText_supportsVttWithStyleRegionNoteAndRejectsInvalidOrOversized() {
        val vtt = buildString {
            append("WEBVTT\n")
            append("NOTE Language: English\n\n")
            append("STYLE\n::cue { color: white; }\n\n")
            append("REGION\nid:top\nwidth:80%\n\n")
            append("NOTE\nMulti-line comment block\n\n")
            append("00:00:00.500 --> 00:00:02.000 line:90%\nWelcome back\n\n")
        }
        val (lang, cues) = VoiceSubtitleEngine.parseImportedSubtitleText(vtt)
        assertEquals("English", lang)
        assertEquals(1, cues.size)
        assertEquals(500L, cues[0].startMs)
        assertEquals("Welcome back", cues[0].text)

        assertTrue(VoiceSubtitleEngine.parseImportedSubtitleText("").second.isEmpty())
        assertTrue(VoiceSubtitleEngine.parseImportedSubtitleText("just random text").second.isEmpty())
        val oversized = "a".repeat(VoiceSubtitleEngine.MAX_IMPORTED_SUBTITLE_CHARS + 1)
        assertTrue(VoiceSubtitleEngine.parseImportedSubtitleText(oversized).second.isEmpty())
    }

    @Test
    fun decodeSubtitleBytes_handlesUtf8Utf16BomAndBounds() {
        val sample = "00:00:01,000 --> 00:00:02,000\nHello"
        assertEquals(sample, VoiceSubtitleEngine.decodeSubtitleBytes(sample.toByteArray(Charsets.UTF_8)))

        val utf8Bom = byteArrayOf(0xEF.toByte(), 0xBB.toByte(), 0xBF.toByte()) + sample.toByteArray(Charsets.UTF_8)
        assertEquals(sample, VoiceSubtitleEngine.decodeSubtitleBytes(utf8Bom))

        val utf16Le = byteArrayOf(0xFF.toByte(), 0xFE.toByte()) + sample.toByteArray(Charsets.UTF_16LE)
        assertEquals(sample, VoiceSubtitleEngine.decodeSubtitleBytes(utf16Le))

        val utf16Be = byteArrayOf(0xFE.toByte(), 0xFF.toByte()) + sample.toByteArray(Charsets.UTF_16BE)
        assertEquals(sample, VoiceSubtitleEngine.decodeSubtitleBytes(utf16Be))

        assertNull(VoiceSubtitleEngine.decodeSubtitleBytes(ByteArray(0)))
        assertNull(VoiceSubtitleEngine.decodeSubtitleBytes(ByteArray(16), maxBytes = 8))
    }

    @Test
    fun cloudSubtitleRepository_gatesPersonalOnlyAndValidatesDocIdsAndUtf8Size() {
        assertTrue(CloudSubtitleRepository.isCloudCcEnabledForCurrentEdition(isPublicEdition = false))
        assertFalse(CloudSubtitleRepository.isCloudCcEnabledForCurrentEdition(isPublicEdition = true))

        assertEquals("12345_1", CloudSubtitleRepository.sharedSubtitleDocId(12345, 1))
        assertNull(CloudSubtitleRepository.sharedSubtitleDocId(0, 1))
        assertNull(CloudSubtitleRepository.sharedSubtitleDocId(12345, 0))
        assertNull(CloudSubtitleRepository.sharedSubtitleDocId(-5, 2))

        // 45,000 em-dashes = 45,000 UTF-16 chars but 135,000 UTF-8 bytes (> 120,000 byte Firestore rule limit)
        val multiByteOverflow = "\u2014".repeat(45_000)
        assertFalse(CloudSubtitleRepository.isUtf8ByteSizeWithinLimit(multiByteOverflow))
        assertTrue(CloudSubtitleRepository.isUtf8ByteSizeWithinLimit("WEBVTT\n\n00:00:00.000 --> 00:00:01.000\nHi"))
        assertFalse(CloudSubtitleRepository.isUtf8ByteSizeWithinLimit(""))

        assertEquals("Mandarin", CloudSubtitleRepository.sanitizeSharedLanguage("Mandarin\r\n"))
        assertEquals("English", CloudSubtitleRepository.sanitizeSharedLanguage("  \r\n "))
    }

    @Test
    fun cloudSubtitleRepository_backupLedgerSkipsSameHashAndRespectsRemoteOwnedTtl() {
        val hash = "abc123"
        val now = 1_000_000_000L
        assertFalse(CloudSubtitleRepository.shouldSkipBackupForLedgerValue(null, hash, now))
        assertTrue(CloudSubtitleRepository.shouldSkipBackupForLedgerValue(hash, hash, now))
        assertFalse(CloudSubtitleRepository.shouldSkipBackupForLedgerValue("different", hash, now))

        val recentRemote = CloudSubtitleRepository.formatRemoteOwnedValue(now - 60_000L)
        assertTrue(CloudSubtitleRepository.shouldSkipBackupForLedgerValue(recentRemote, hash, now))

        val expiredRemote = CloudSubtitleRepository.formatRemoteOwnedValue(
            now - CloudSubtitleRepository.REMOTE_OWNED_TTL_MS - 1_000L
        )
        assertFalse(CloudSubtitleRepository.shouldSkipBackupForLedgerValue(expiredRemote, hash, now))
    }

    @Test
    fun mergeLibrarySnapshots_preservesLegacyUnstampedCloudDataWhenLocalHasTimestampedEdit() {
        val local = com.aurastream.app.data.DecodedUserLibrary(
            favs = setOf(202),
            likes = setOf(303),
            libraryUpdatedAtMs = 5_000L
        )
        val legacyCloud = com.aurastream.app.data.DecodedUserLibrary(
            favs = setOf(101),
            watchLater = setOf(404),
            libraryUpdatedAtMs = 0L
        )
        val (merged, shouldPush) = com.aurastream.app.data.CloudUserSyncRepository.mergeLibrarySnapshots(
            local = local,
            cloud = legacyCloud
        )
        assertTrue("Legacy unstamped cloud fav must be preserved during union migration", merged.favs.contains(101))
        assertTrue("Local fav must also be preserved", merged.favs.contains(202))
        assertTrue("Legacy unstamped cloud watchLater must be preserved", merged.watchLater.contains(404))
        assertTrue("Local like must be preserved", merged.likes.contains(303))
        assertEquals(5_000L, merged.libraryUpdatedAtMs)
        assertTrue("Merged union must push back to stamp legacy cloud doc", shouldPush)
    }

    @Test
    fun applyCcEditorDraftToState_enablesCcEvenWhenLayoutCoordinatesUnchanged() {
        val initial = com.aurastream.app.ui.AuraUiState(ccEnabled = false)
        val (updated, changed) = com.aurastream.app.ui.AuraCcAndPlaybackSupport.applyCcEditorDraftToState(
            cur = initial,
            style = initial.ccStyle,
            x = initial.ccPosX,
            y = initial.ccPosY,
            scale = initial.ccTextScale,
            bgOpacity = initial.ccBgOpacity,
            landscapeX = initial.ccPosXLandscape,
            landscapeY = initial.ccPosYLandscape
        )
        assertTrue("Saving CC layout while CC is off must be treated as a change", changed)
        assertTrue("Saving CC layout while CC is off must enable CC", updated.ccEnabled)
    }

    @Test
    fun parseImportedSubtitleText_supportsShortFractionalSecondsAndSingleDigitMinutes() {
        val raw = buildString {
            append("WEBVTT\n\n")
            append("00:00:01.5 --> 00:00:03.25\nFirst line\n\n")
            append("0:04,50 --> 0:06\nSecond line\n\n")
            append("1:02.5 --> 1:05.75\nThird line\n")
        }
        val (_, cues) = VoiceSubtitleEngine.parseImportedSubtitleText(raw)
        assertEquals(3, cues.size)
        assertEquals(1_500L, cues[0].startMs)
        assertEquals(3_250L, cues[0].endMs)
        assertEquals(4_500L, cues[1].startMs)
        assertEquals(6_000L, cues[1].endMs)
        assertEquals(62_500L, cues[2].startMs)
        assertEquals(65_750L, cues[2].endMs)
    }
}
