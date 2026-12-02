package com.aurastream.app

import com.aurastream.app.data.*
import com.aurastream.app.ui.components.formatBytes
import com.aurastream.app.ui.components.formatDurationSec
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.junit.Assert.*
import org.junit.Test
import java.io.BufferedReader
import java.io.File
import java.io.InputStreamReader
import java.net.ServerSocket
import java.nio.file.Files
import java.util.Locale
import java.util.concurrent.atomic.AtomicBoolean
import javax.crypto.Cipher
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.SecretKeySpec
import kotlin.concurrent.thread

class AuraStreamRobolectricTest {

    @Test
    fun dramaTranslator_translatesChineseTitlesTagsAuthorsAndRemovesEmojis() {
        val translatedTitle = DramaTranslator.translateTitle("霸总闪婚复仇记", 1001)
        assertFalse("Translated title must not contain CJK characters", DramaTranslator.containsCjk(translatedTitle))
        assertTrue("Translated title should not be blank", translatedTitle.isNotBlank())

        val knownDrama = DramaTranslator.formatDramaTitle("战神归来")
        assertEquals("Return of the God of War", knownDrama)

        val translatedTag = DramaTranslator.translateTag("战神")
        assertTrue(translatedTag.contains("God of War"))

        val superpowersTag = DramaTranslator.formatDramaTag("超能力")
        assertEquals("Superpowers", superpowersTag)

        val unknownCjkTag = DramaTranslator.formatDramaTag("未知标签")
        assertFalse("Tag must never leak raw CJK characters", DramaTranslator.containsCjk(unknownCjkTag))

        val translatedAuthor = DramaTranslator.formatDramaAuthor("极光影业")
        assertEquals("AuroraMedia", translatedAuthor)

        val translatedComment = DramaTranslator.formatCommentText("剧情反转太绝了")
        assertEquals("The plot twist was incredible!", translatedComment)

        val gibberishDesc = DramaTranslator.formatDramaDesc("他带着神秘系统回到都市一路逆袭")
        assertFalse("Description must not contain CJK characters", DramaTranslator.containsCjk(gibberishDesc))

        val cleanedText = DramaTranslator.stripEmojis("This App Created by AAA. All rights reserved. \uD83D\uDD25\uD83D\uDE80")
        assertEquals("This App Created by AAA. All rights reserved.", cleanedText)

        // Ensure zero fake/fabricated fallbacks on blank inputs
        assertEquals("", DramaTranslator.formatDramaTitle(""))
        assertEquals("", DramaTranslator.formatDramaTitle(null))
        assertEquals("", DramaTranslator.formatDramaDesc(""))
        assertEquals("", DramaTranslator.formatDramaAuthor(""))
        assertEquals("", DramaTranslator.formatCommentText(""))
    }

    @Test
    fun dramaTranslator_reverseSearchKeywordsExpandsEnglishQueriesAndSkipsCjk() {
        val godOfWarTerms = DramaTranslator.reverseSearchKeywords("God of War")
        assertTrue(
            "English query 'God of War' should map back to Chinese tag/drama keywords",
            godOfWarTerms.any { it.contains("战神") }
        )

        val superpowersTerms = DramaTranslator.reverseSearchKeywords("Superpowers")
        assertTrue(
            "English tag 'Superpowers' should expand to Chinese keyword",
            superpowersTerms.contains("超能力")
        )

        assertTrue(
            "Already-CJK queries should not trigger extra reverse-translation calls",
            DramaTranslator.reverseSearchKeywords("战神归来").isEmpty()
        )
        assertTrue(
            "Blank queries should return empty keywords",
            DramaTranslator.reverseSearchKeywords("   ").isEmpty()
        )
    }

    @Test
    fun aesImageDecryptor_decryptsAesCbcPayloadAndPassesPlainImages() {
        val jpegHeaderPayload = byteArrayOf(
            0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte(), 0xE0.toByte(),
            0x00, 0x10, 0x4A, 0x46, 0x49, 0x46, 0x00, 0x01, 0x02, 0x03, 0x04, 0x05
        )
        assertTrue(AesImageDecryptor.isPlainImageHeader(jpegHeaderPayload))

        val passthrough = AesImageDecryptor.decryptIfNeeded(jpegHeaderPayload)
        assertArrayEquals(jpegHeaderPayload, passthrough)

        val cipher = Cipher.getInstance("AES/CBC/PKCS5Padding")
        val keySpec = SecretKeySpec("f5d965df75336270".toByteArray(Charsets.UTF_8), "AES")
        val ivSpec = IvParameterSpec("97b60394abc2fbe1".toByteArray(Charsets.UTF_8))
        cipher.init(Cipher.ENCRYPT_MODE, keySpec, ivSpec)
        val encrypted = cipher.doFinal(jpegHeaderPayload)

        assertFalse(AesImageDecryptor.isPlainImageHeader(encrypted))
        val decrypted = AesImageDecryptor.decryptIfNeeded(encrypted)
        assertArrayEquals(jpegHeaderPayload, decrypted)
    }

    @Test
    fun auraApiClient_configuresRealHuangguoLinesAndResolvesMediaUrls() {
        val lines = AuraApiClient.availableLines()
        assertTrue("Should expose at least 3 Huangguo AI upstream lines", lines.size >= 3)
        assertTrue(lines.any { it.url == "https://huangguoai.com" })
        assertTrue(lines.any { it.url == "https://huangguoai.ai" })
        assertTrue(lines.any { it.url == "https://huangguoai.io" })
        assertTrue(lines.none { it.url.contains("commondatastorage.googleapis.com") })

        val absUrl = AuraApiClient.resolveMediaUrl("https://cdn.example.com/poster.jpg")
        assertEquals("https://cdn.example.com/poster.jpg", absUrl)

        val protoRel = AuraApiClient.resolveMediaUrl("//cdn.example.com/video.m3u8")
        assertEquals("https://cdn.example.com/video.m3u8", protoRel)

        val pathRel = AuraApiClient.resolveMediaUrl("/upload/cover.enc", "https://huangguoai.com")
        assertEquals("https://huangguoai.com/upload/cover.enc", pathRel)

        // Guard against Android JSONObject.optString literal "null" / "undefined" values
        assertEquals("", AuraApiClient.resolveMediaUrl("null"))
        assertEquals("", AuraApiClient.resolveMediaUrl("NULL"))
        assertEquals("", AuraApiClient.resolveMediaUrl("undefined"))
        assertEquals("", AuraApiClient.resolveMediaUrl("   "))
        assertEquals(
            "https://cdn.example.com/my%20cover.jpg",
            AuraApiClient.resolveMediaUrl("https:\\/\\/cdn.example.com\\/my cover.jpg")
        )
        assertEquals(
            "data:image/png;base64,AAAA",
            AuraApiClient.resolveMediaUrl("data:image/png;base64,AAAA")
        )
    }

    @Test
    fun aesImageDecryptor_recognizesModernPlaintextHeadersAndRejectsHtml() {
        val pngHeader = byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A, 0, 0, 0, 0)
        val gifHeader = "GIF89a000000".toByteArray(Charsets.US_ASCII)
        val webpHeader = "RIFF1234WEBP".toByteArray(Charsets.US_ASCII)
        val bmpHeader = byteArrayOf(0x42, 0x4D, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0)
        val avifHeader = byteArrayOf(0, 0, 0, 0x20, 'f'.code.toByte(), 't'.code.toByte(), 'y'.code.toByte(), 'p'.code.toByte(), 'a'.code.toByte(), 'v'.code.toByte(), 'i'.code.toByte(), 'f'.code.toByte())
        val htmlError = "<!DOCTYPE html><html>404</html>".toByteArray(Charsets.UTF_8)

        assertTrue(AesImageDecryptor.isStandardImageHeader(pngHeader))
        assertTrue(AesImageDecryptor.isStandardImageHeader(gifHeader))
        assertTrue(AesImageDecryptor.isStandardImageHeader(webpHeader))
        assertTrue(AesImageDecryptor.isStandardImageHeader(bmpHeader))
        assertTrue(AesImageDecryptor.isStandardImageHeader(avifHeader))
        assertFalse(AesImageDecryptor.isStandardImageHeader(htmlError))
        assertArrayEquals(avifHeader, AesImageDecryptor.decryptIfNeeded(avifHeader))

        // Base64-wrapped AES-128-CBC and trailing-newline AES payloads must also decrypt cleanly
        val cipher = Cipher.getInstance("AES/CBC/PKCS5Padding")
        val keySpec = SecretKeySpec("f5d965df75336270".toByteArray(Charsets.UTF_8), "AES")
        val ivSpec = IvParameterSpec("97b60394abc2fbe1".toByteArray(Charsets.UTF_8))
        cipher.init(Cipher.ENCRYPT_MODE, keySpec, ivSpec)
        val encrypted = cipher.doFinal(pngHeader)
        val withNewline = encrypted + "\n".toByteArray(Charsets.US_ASCII)
        assertArrayEquals(pngHeader, AesImageDecryptor.decryptIfNeeded(withNewline))

        val base64Wrapped = java.util.Base64.getEncoder().encodeToString(encrypted)
            .toByteArray(Charsets.US_ASCII)
        assertArrayEquals(pngHeader, AesImageDecryptor.decryptIfNeeded(base64Wrapped))
    }

    @Test
    fun parsePlaybackJson_handlesNullFieldsTopLevelHeadersNestedAndArrayStreams() {
        val previousHevc = AuraApiClient.preferHevc
        AuraApiClient.preferHevc = false
        try {
            // 1. JSON null on main stream should fall back to hls, and top-level headers work without cdn object
            val jsonWithNullMain = """
                {
                  "ep_num": 2,
                  "duration": 145,
                  "streams": {
                    "main": null,
                    "hls": "https://cdn.example.com/ep2/index.m3u8"
                  },
                  "headers": {
                    "Referer": "https://huangguoai.com/",
                    "X-Stream-Token": "abc123"
                  }
                }
            """.trimIndent()
            val parsed1 = AuraApiClient.parsePlaybackJson(101, 2, jsonWithNullMain)
            assertNotNull(parsed1)
            assertEquals("https://cdn.example.com/ep2/index.m3u8", parsed1?.videoUrl)
            assertEquals(145, parsed1?.duration)
            assertEquals("https://huangguoai.com/", parsed1?.headers?.get("Referer"))
            assertEquals("abc123", parsed1?.headers?.get("X-Stream-Token"))

            // 2. Nested playback object with array-shaped streams and HEVC preference
            AuraApiClient.preferHevc = true
            val nestedArrayJson = """
                {
                  "playback": {
                    "ep_num": 3,
                    "streams": [
                      {"codec": "h264", "url": "https://cdn.example.com/ep3/h264.m3u8"},
                      {"codec": "hevc", "url": "https://cdn.example.com/ep3/hevc.m3u8"}
                    ]
                  },
                  "headers": {
                    "Origin": "https://huangguoai.com"
                  }
                }
            """.trimIndent()
            val parsed2 = AuraApiClient.parsePlaybackJson(102, 3, nestedArrayJson)
            assertNotNull(parsed2)
            assertEquals("https://cdn.example.com/ep3/hevc.m3u8", parsed2?.videoUrl)
            assertEquals("https://cdn.example.com/ep3/hevc.m3u8", parsed2?.videoUrlHevc)
            assertEquals("https://cdn.example.com/ep3/h264.m3u8", parsed2?.fallbackVideoUrl)
            assertEquals("https://huangguoai.com", parsed2?.headers?.get("Origin"))
            assertEquals(ThemePreference.LIGHT.name, PersistedVaultState().themePreference)
        } finally {
            AuraApiClient.preferHevc = previousHevc
        }
    }

    @Test
    fun downloadEpisodeMedia_downloadsMp4AndValidatesOfflineIntegrity() = runBlocking {
        val fakeMp4 = ByteArray(4096) { (it % 251).toByte() }
        val routes = mapOf(
            "/stream/ep1.mp4" to ("video/mp4" to fakeMp4)
        )
        withLocalHttpServer(routes) { baseUrl ->
            val targetDir = Files.createTempDirectory("aura_mp4_test").toFile()
            try {
                var reached100 = false
                val (file, size) = AuraApiClient.downloadEpisodeMedia(
                    streamUrl = "$baseUrl/stream/ep1.mp4",
                    headers = emptyMap(),
                    targetDir = targetDir
                ) { _, _, pct, _ ->
                    if (pct == 100) reached100 = true
                }

                assertTrue(file.exists())
                assertEquals("episode.mp4", file.name)
                assertEquals(fakeMp4.size.toLong(), size)
                assertArrayEquals(fakeMp4, file.readBytes())
                assertTrue(reached100)
                assertTrue(AuraRepository.isOfflineMediaPlayable("file://${file.absolutePath}"))
            } finally {
                targetDir.deleteRecursively()
            }
        }
    }

    @Test
    fun downloadEpisodeMedia_downloadsHlsMasterKeysInitMapAndSegmentsWithPauseResume() = runBlocking {
        val masterPlaylist = """
            #EXTM3U
            #EXT-X-STREAM-INF:BANDWIDTH=800000
            low/media.m3u8
            #EXT-X-STREAM-INF:BANDWIDTH=2400000
            hd/media.m3u8
        """.trimIndent().toByteArray()

        val hdPlaylist = """
            #EXTM3U
            #EXT-X-VERSION:7
            #EXT-X-TARGETDURATION:6
            #EXT-X-KEY:METHOD=AES-128,URI="enc.key"
            #EXT-X-MAP:URI="init.mp4"
            #EXTINF:5.0,
            seg1.m4s
            #EXTINF:5.0,
            seg2.m4s
            #EXT-X-ENDLIST
        """.trimIndent().toByteArray()

        val keyBytes = ByteArray(16) { 0x42 }
        val initBytes = ByteArray(128) { 0x11 }
        val seg1Bytes = ByteArray(512) { 0x22 }
        val seg2Bytes = ByteArray(512) { 0x33 }

        val routes = mapOf(
            "/hls/master" to ("application/vnd.apple.mpegurl" to masterPlaylist),
            "/hls/hd/media.m3u8" to ("application/vnd.apple.mpegurl" to hdPlaylist),
            "/hls/hd/enc.key" to ("application/octet-stream" to keyBytes),
            "/hls/hd/init.mp4" to ("video/mp4" to initBytes),
            "/hls/hd/seg1.m4s" to ("video/iso.segment" to seg1Bytes),
            "/hls/hd/seg2.m4s" to ("video/iso.segment" to seg2Bytes)
        )

        withLocalHttpServer(routes) { baseUrl ->
            val targetDir = Files.createTempDirectory("aura_hls_test").toFile()
            try {
                val paused = AtomicBoolean(true)
                val deferred = async {
                    AuraApiClient.downloadEpisodeMedia(
                        streamUrl = "$baseUrl/hls/master",
                        headers = emptyMap(),
                        targetDir = targetDir,
                        isPaused = { paused.get() }
                    ) { _, _, _, _ -> }
                }

                // While paused, download must not finish
                delay(350)
                assertFalse("Download should remain paused until resumed", deferred.isCompleted)
                paused.set(false)

                val (indexFile, totalBytes) = deferred.await()
                assertTrue(indexFile.exists())
                assertEquals("index.m3u8", indexFile.name)
                assertEquals((keyBytes.size + initBytes.size + seg1Bytes.size + seg2Bytes.size).toLong(), totalBytes)

                val rewritten = indexFile.readText()
                assertTrue("Rewritten playlist must reference local key file", rewritten.contains("""URI="key_0.key"""") || rewritten.contains("""URI="file://"""))
                assertFalse("Rewritten playlist must not contain remote URLs", rewritten.contains("http://") || rewritten.contains("https://"))
                assertTrue("Rewritten playlist must reference local init segment", rewritten.contains("init_0.mp4"))
                assertTrue("Rewritten playlist must reference local m4s segments", rewritten.contains("seg_0.m4s"))
                assertTrue(rewritten.contains("seg_1.m4s"))
                assertTrue(File(targetDir, "key_0.key").exists())
                assertTrue(File(targetDir, "init_0.mp4").exists())
                assertTrue(File(targetDir, "seg_0.m4s").exists())
                assertTrue(File(targetDir, "seg_1.m4s").exists())

                val localUrl = "file://${indexFile.absolutePath}"
                assertTrue(AuraRepository.isOfflineMediaPlayable(localUrl))

                // Deleting a segment must cause integrity check to reject broken playlist
                File(targetDir, "seg_0.m4s").delete()
                assertFalse(AuraRepository.isOfflineMediaPlayable(localUrl))
            } finally {
                targetDir.deleteRecursively()
            }
        }
    }

    @Test
    fun deviceMemoryProfile_adaptsBudgetsForLowRamAndStandardPhones() {
        val lowRam2Gb = DeviceMemoryProfile.buildBudget(isLowRamFlag = false, totalRamMb = 2048L)
        assertTrue(lowRam2Gb.isLowRamDevice)
        assertEquals(8 * 1024 * 1024, lowRam2Gb.coverCacheBytes)
        assertEquals(480, lowRam2Gb.coverMaxDimensionPx)
        assertEquals(12 * 1024 * 1024, lowRam2Gb.playerTargetBufferBytes)
        assertEquals(1, lowRam2Gb.maxConcurrentDownloads)
        assertTrue(lowRam2Gb.playerMaxBufferMs <= 16_000)

        val lowRamFlagged = DeviceMemoryProfile.buildBudget(isLowRamFlag = true, totalRamMb = 4096L)
        assertTrue(lowRamFlagged.isLowRamDevice)
        assertEquals(1, lowRamFlagged.maxConcurrentDownloads)

        val standard8Gb = DeviceMemoryProfile.buildBudget(isLowRamFlag = false, totalRamMb = 8192L)
        assertFalse(standard8Gb.isLowRamDevice)
        assertEquals(16 * 1024 * 1024, standard8Gb.coverCacheBytes)
        assertEquals(720, standard8Gb.coverMaxDimensionPx)
        assertEquals(2, standard8Gb.maxConcurrentDownloads)

        AesImageDecryptor.configureForMemory(lowRam2Gb)
        AesImageDecryptor.trimCache(0.5f)
        AuraApiClient.trimMemoryCache(lowRam2Gb.maxVideoCacheEntries)
    }

    @Test
    fun offlineIntegrity_rejectsMissingAndZeroByteFiles() {
        val tempDir = Files.createTempDirectory("aura_corrupt_test").toFile()
        try {
            val zeroFile = File(tempDir, "empty.mp4").apply { createNewFile() }
            assertFalse(AuraRepository.isOfflineMediaPlayable("file://${zeroFile.absolutePath}"))
            assertFalse(AuraRepository.isOfflineMediaPlayable("file://${tempDir.absolutePath}/missing.mp4"))
            assertFalse(AuraRepository.isOfflineMediaPlayable("https://example.com/not_local.mp4"))
        } finally {
            tempDir.deleteRecursively()
        }
    }

    @Test
    fun vaultState_serializesAndDeserializesCleanly() {
        val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }
        val customSubtitles = SubtitleSettings(
            enabled = true,
            verticalPercent = SubtitlePreset.TOP.verticalPercent,
            fontSizeSp = 18,
            colorName = SubtitleColorOption.CYAN.name,
            bgStyleName = SubtitleBgStyle.SOLID.name
        )
        val original = PersistedVaultState(
            likes = setOf(1001, 1002),
            favs = setOf(1003),
            themePreference = ThemePreference.DARK.name,
            accentColor = AccentColor.CYAN.name,
            subtitleSettings = customSubtitles,
            autoSkipIntroSec = 15,
            audioSyncOffsetMs = -50,
            streamQualityMode = StreamQualityMode.DATA_SAVER.name
        )

        val encoded = json.encodeToString(original)
        val decoded = json.decodeFromString<PersistedVaultState>(encoded)

        assertEquals(original.likes, decoded.likes)
        assertEquals(original.favs, decoded.favs)
        assertEquals(AccentColor.CYAN.name, decoded.accentColor)
        assertEquals(82, decoded.subtitleSettings.verticalPercent)
        assertEquals(18, decoded.subtitleSettings.fontSizeSp)
        assertEquals(15, decoded.autoSkipIntroSec)
        assertEquals(-50, decoded.audioSyncOffsetMs)
        assertEquals(StreamQualityMode.DATA_SAVER.name, decoded.streamQualityMode)
    }

    @Test
    fun localTasteRanker_boostsPreferredTagsAndDeduplicates() {
        val romanceDrama = VideoCard(id = 1, title = "Sweet Contract", cover = "", tags = listOf("Romance", "CEO"), hot = 5_000, score = 8.4)
        val revengeDrama = VideoCard(id = 2, title = "Rise of the Heir", cover = "", tags = listOf("Revenge", "Urban"), hot = 4_000, score = 8.8)
        val fantasyDrama = VideoCard(id = 3, title = "Immortal Blade", cover = "", tags = listOf("Fantasy", "Martial"), hot = 9_000, score = 8.5)
        val newRevengeDrama = VideoCard(id = 4, title = "Shadow Return", cover = "", tags = listOf("Revenge", "Urban"), hot = 3_800, score = 9.0)

        val catalog = listOf(fantasyDrama, romanceDrama, revengeDrama, newRevengeDrama, revengeDrama)
        val known = catalog.associateBy { it.id }
        val history = listOf(
            WatchProgress(id = 2, title = revengeDrama.title, cover = "", ep = 3, t = 90, dur = 100, at = 1000L)
        )

        val ranked = LocalTasteRanker.rankForYou(
            catalog = catalog,
            knownVideos = known,
            favIds = setOf(2),
            likeIds = setOf(2),
            history = history
        )

        assertEquals("Ranked feed must deduplicate video IDs", 4, ranked.size)
        assertEquals(
            "Unwatched drama matching favorited Revenge+Urban tags should rank first",
            4,
            ranked.first().id
        )
    }

    @Test
    fun auraRepository_calculatesDownloadableEpisodeCountAndHandlesLowStorage() {
        // Under 50 MB safety reserve -> 0 downloadable episodes
        val criticalLow = AuraRepository.calculateDownloadableEpisodeCount(
            freeBytes = 40L * 1024L * 1024L,
            quality = DownloadQuality.HEVC,
            existingEpisodes = emptyList()
        )
        assertEquals(0, criticalLow)

        // With 1.05 GB free -> 1 GB usable -> HEVC (~14 MB) fits ~73, H.264 (~24 MB) fits ~42
        val oneGbPlusReserve = (1024L + 50L) * 1024L * 1024L
        val hevcCount = AuraRepository.calculateDownloadableEpisodeCount(
            freeBytes = oneGbPlusReserve,
            quality = DownloadQuality.HEVC,
            existingEpisodes = emptyList()
        )
        val stdCount = AuraRepository.calculateDownloadableEpisodeCount(
            freeBytes = oneGbPlusReserve,
            quality = DownloadQuality.STANDARD,
            existingEpisodes = emptyList()
        )
        assertTrue("HEVC should fit more episodes than Standard H.264", hevcCount > stdCount)
        assertEquals(73, hevcCount)
        assertEquals(42, stdCount)

        // Adapts to real downloaded episode sizes when offlineEpisodes is populated (20 MB avg -> ~51 eps in 1 GB)
        val savedSample = listOf(
            OfflineEpisode(
                videoId = 1,
                epNum = 1,
                title = "Sample",
                epTitle = "Episode 1",
                cover = "",
                videoUrl = "file:///tmp/ep1.mp4",
                sizeBytes = 20L * 1024L * 1024L,
                quality = "HEVC HD",
                downloadedAt = 1000L
            )
        )
        assertEquals(
            20L * 1024L * 1024L,
            AuraRepository.estimateAverageEpisodeBytes(DownloadQuality.HEVC, savedSample)
        )
        assertEquals(
            51,
            AuraRepository.calculateDownloadableEpisodeCount(oneGbPlusReserve, DownloadQuality.HEVC, savedSample)
        )
    }

    @Test
    fun downloadEpisodeMedia_yieldsSlotWhilePreservingSegmentsAndResumesWithoutRedownload() = runBlocking {
        val playlist = """
            #EXTM3U
            #EXT-X-TARGETDURATION:6
            #EXTINF:5.0,
            seg1.m4s
            #EXTINF:5.0,
            seg2.m4s
            #EXT-X-ENDLIST
        """.trimIndent().toByteArray()

        val seg1Bytes = ByteArray(512) { 0x22 }
        val seg2Bytes = ByteArray(512) { 0x33 }
        var seg1Requests = 0

        val server = ServerSocket(0)
        val running = AtomicBoolean(true)
        val shouldYield = AtomicBoolean(false)
        val acceptThread = thread(isDaemon = true) {
            while (running.get()) {
                val socket = runCatching { server.accept() }.getOrNull() ?: break
                thread(isDaemon = true) {
                    socket.use { s ->
                        val reader = BufferedReader(InputStreamReader(s.getInputStream()))
                        val requestLine = reader.readLine() ?: return@use
                        while (true) {
                            val header = reader.readLine() ?: break
                            if (header.isEmpty()) break
                        }
                        val path = requestLine.split(" ").getOrNull(1)?.substringBefore('?').orEmpty()
                        val entry = when (path) {
                            "/hls/media.m3u8" -> "application/vnd.apple.mpegurl" to playlist
                            "/hls/seg1.m4s" -> {
                                seg1Requests++
                                "video/iso.segment" to seg1Bytes
                            }
                            "/hls/seg2.m4s" -> "video/iso.segment" to seg2Bytes
                            else -> null
                        }
                        val out = s.getOutputStream()
                        if (entry != null) {
                            val (contentType, body) = entry
                            out.write(
                                ("HTTP/1.1 200 OK\r\nContent-Type: $contentType\r\nContent-Length: ${body.size}\r\nConnection: close\r\n\r\n")
                                    .toByteArray(Charsets.US_ASCII)
                            )
                            out.write(body)
                        } else {
                            out.write("HTTP/1.1 404 Not Found\r\nContent-Length: 0\r\nConnection: close\r\n\r\n".toByteArray())
                        }
                        out.flush()
                    }
                }
            }
        }

        val targetDir = Files.createTempDirectory("aura_hls_resume_test").toFile()
        try {
            val baseUrl = "http://127.0.0.1:${server.localPort}"
            var yielded = false
            try {
                AuraApiClient.downloadEpisodeMedia(
                    streamUrl = "$baseUrl/hls/media.m3u8",
                    headers = emptyMap(),
                    targetDir = targetDir,
                    isPaused = { shouldYield.get() },
                    shouldYieldSlot = { shouldYield.get() }
                ) { downloaded, _, _, _ ->
                    if (downloaded >= seg1Bytes.size.toLong()) {
                        shouldYield.set(true)
                    }
                }
            } catch (_: AuraApiClient.DownloadSlotYieldedException) {
                yielded = true
            }
            assertTrue("Expected DownloadSlotYieldedException when paused item yields slot", yielded)
            assertTrue("seg_0.m4s must remain preserved on disk after yielding slot", File(targetDir, "seg_0.m4s").exists())
            assertFalse("seg_1.m4s should not have downloaded before yielding", File(targetDir, "seg_1.m4s").exists())
            assertEquals(1, seg1Requests)

            // Now resume without resetting targetDir
            shouldYield.set(false)
            val (indexFile, totalBytes) = AuraApiClient.downloadEpisodeMedia(
                streamUrl = "$baseUrl/hls/media.m3u8",
                headers = emptyMap(),
                targetDir = targetDir,
                isPaused = { false },
                shouldYieldSlot = { false }
            ) { _, _, _, _ -> }

            assertTrue(indexFile.exists())
            assertTrue(File(targetDir, "seg_1.m4s").exists())
            assertEquals((seg1Bytes.size + seg2Bytes.size).toLong(), totalBytes)
            assertEquals("seg_0.m4s must be reused from disk without re-downloading", 1, seg1Requests)
            assertTrue(AuraRepository.isOfflineMediaPlayable("file://${indexFile.absolutePath}"))
        } finally {
            running.set(false)
            runCatching { server.close() }
            acceptThread.join(500)
            targetDir.deleteRecursively()
        }
    }

    @Test
    fun persistedVaultState_roundTripsPendingDownloads() {
        val json = Json {
            ignoreUnknownKeys = true
            encodeDefaults = true
        }
        val task = PendingDownloadTask(
            videoId = 42,
            epNum = 7,
            title = "Secret Billionaire",
            cover = "https://cdn.example.com/c.jpg",
            qualityName = DownloadQuality.HEVC.name,
            paused = true
        )
        val original = PersistedVaultState(pendingDownloads = listOf(task))
        val encoded = json.encodeToString(original)
        val decoded = json.decodeFromString<PersistedVaultState>(encoded)

        assertEquals(1, decoded.pendingDownloads.size)
        val restored = decoded.pendingDownloads.first()
        assertEquals(42, restored.videoId)
        assertEquals(7, restored.epNum)
        assertEquals("Secret Billionaire", restored.title)
        assertEquals(DownloadQuality.HEVC.name, restored.qualityName)
        assertTrue(restored.paused)
    }

    @Test
    fun downloadEpisodeMedia_resumesPartialMp4UsingHttpRange206() = runBlocking {
        val fullMp4 = ByteArray(1024) { idx -> (idx and 0x7F).toByte() }
        val splitPoint = 400
        var requestedRangeHeader: String? = null

        val server = ServerSocket(0)
        val running = AtomicBoolean(true)
        val acceptThread = thread(isDaemon = true) {
            while (running.get()) {
                val socket = runCatching { server.accept() }.getOrNull() ?: break
                thread(isDaemon = true) {
                    socket.use { s ->
                        val reader = BufferedReader(InputStreamReader(s.getInputStream()))
                        val requestLine = reader.readLine() ?: return@use
                        var rangeHeader: String? = null
                        while (true) {
                            val header = reader.readLine() ?: break
                            if (header.isEmpty()) break
                            if (header.startsWith("Range:", ignoreCase = true)) {
                                rangeHeader = header.substringAfter(":").trim()
                            }
                        }
                        requestedRangeHeader = rangeHeader
                        val path = requestLine.split(" ").getOrNull(1)?.substringBefore('?').orEmpty()
                        val out = s.getOutputStream()
                        if (path == "/video/ep1.mp4" && rangeHeader == "bytes=$splitPoint-") {
                            val slice = fullMp4.copyOfRange(splitPoint, fullMp4.size)
                            out.write(
                                ("HTTP/1.1 206 Partial Content\r\n" +
                                    "Content-Type: video/mp4\r\n" +
                                    "Content-Range: bytes $splitPoint-${fullMp4.size - 1}/${fullMp4.size}\r\n" +
                                    "Content-Length: ${slice.size}\r\n" +
                                    "Connection: close\r\n\r\n").toByteArray(Charsets.US_ASCII)
                            )
                            out.write(slice)
                        } else if (path == "/video/ep1.mp4") {
                            out.write(
                                ("HTTP/1.1 200 OK\r\nContent-Type: video/mp4\r\nContent-Length: ${fullMp4.size}\r\nConnection: close\r\n\r\n")
                                    .toByteArray(Charsets.US_ASCII)
                            )
                            out.write(fullMp4)
                        } else {
                            out.write("HTTP/1.1 404 Not Found\r\nContent-Length: 0\r\nConnection: close\r\n\r\n".toByteArray())
                        }
                        out.flush()
                    }
                }
            }
        }

        val targetDir = Files.createTempDirectory("aura_mp4_range_test").toFile()
        try {
            val tempFile = File(targetDir, "episode.mp4.tmp")
            tempFile.writeBytes(fullMp4.copyOfRange(0, splitPoint))

            val baseUrl = "http://127.0.0.1:${server.localPort}"
            val (savedFile, totalBytes) = AuraApiClient.downloadEpisodeMedia(
                streamUrl = "$baseUrl/video/ep1.mp4",
                headers = emptyMap(),
                targetDir = targetDir
            ) { _, _, _, _ -> }

            assertEquals("bytes=$splitPoint-", requestedRangeHeader)
            assertEquals(fullMp4.size.toLong(), totalBytes)
            assertTrue(savedFile.exists())
            assertArrayEquals(fullMp4, savedFile.readBytes())
        } finally {
            running.set(false)
            runCatching { server.close() }
            acceptThread.join(500)
            targetDir.deleteRecursively()
        }
    }

    @Test
    fun isOfflineMediaPlayable_detectsMissingMiddleSegmentOrKey() {
        val dir = Files.createTempDirectory("aura_offline_integrity").toFile()
        try {
            val keyFile = File(dir, "key_0.key").apply { writeBytes(ByteArray(16) { 1 }) }
            val seg0 = File(dir, "seg_0.ts").apply { writeBytes(ByteArray(128) { 2 }) }
            val seg1 = File(dir, "seg_1.ts").apply { writeBytes(ByteArray(128) { 3 }) }
            val indexFile = File(dir, "index.m3u8").apply {
                writeText(
                    """
                    #EXTM3U
                    #EXT-X-VERSION:3
                    #EXT-X-KEY:METHOD=AES-128,URI="file://${keyFile.absolutePath}"
                    #EXTINF:4.0,
                    file://${seg0.absolutePath}
                    #EXTINF:4.0,
                    file://${seg1.absolutePath}
                    #EXT-X-ENDLIST
                    """.trimIndent()
                )
            }
            val url = "file://${indexFile.absolutePath}"
            assertTrue(AuraRepository.isOfflineMediaPlayable(url))

            // Deleting second segment must fail offline playability verification
            assertTrue(seg1.delete())
            assertFalse(AuraRepository.isOfflineMediaPlayable(url))

            // Restoring seg1 and deleting AES key must also fail verification
            seg1.writeBytes(ByteArray(128) { 3 })
            assertTrue(AuraRepository.isOfflineMediaPlayable(url))
            assertTrue(keyFile.delete())
            assertFalse(AuraRepository.isOfflineMediaPlayable(url))
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun downloadEpisodeMedia_invalidatesStaleHlsSegmentsOnSourceChangeAndAddsVodEndlist() = runBlocking {
        val lowPlaylist = """
            #EXTM3U
            #EXT-X-TARGETDURATION:5
            #EXTINF:5.0,
            seg_a.ts
        """.trimIndent().toByteArray()
        val highPlaylist = """
            #EXTM3U
            #EXT-X-TARGETDURATION:5
            #EXTINF:5.0,
            seg_b.ts
        """.trimIndent().toByteArray()
        val staleBytes = ByteArray(100) { 0x11 }
        val freshBytes = ByteArray(256) { 0x44 }

        val routes = mapOf(
            "/low/media.m3u8" to ("application/vnd.apple.mpegurl" to lowPlaylist),
            "/low/seg_a.ts" to ("video/mp2t" to staleBytes),
            "/high/media.m3u8" to ("application/vnd.apple.mpegurl" to highPlaylist),
            "/high/seg_b.ts" to ("video/mp2t" to freshBytes)
        )

        val targetDir = Files.createTempDirectory("aura_hls_source_switch").toFile()
        try {
            withLocalHttpServer(routes) { baseUrl ->
                val (lowIndex, lowTotal) = AuraApiClient.downloadEpisodeMedia(
                    streamUrl = "$baseUrl/low/media.m3u8",
                    headers = emptyMap(),
                    targetDir = targetDir
                ) { _, _, _, _ -> }
                assertEquals(staleBytes.size.toLong(), lowTotal)
                val lowText = lowIndex.readText()
                assertTrue(lowText.contains("#EXT-X-PLAYLIST-TYPE:VOD"))
                assertTrue(lowText.contains("#EXT-X-ENDLIST"))

                // Now re-download into the same directory from a different source/quality URL
                val (highIndex, highTotal) = AuraApiClient.downloadEpisodeMedia(
                    streamUrl = "$baseUrl/high/media.m3u8",
                    headers = emptyMap(),
                    targetDir = targetDir
                ) { _, _, _, _ -> }
                assertEquals(freshBytes.size.toLong(), highTotal)
                assertArrayEquals(freshBytes, File(targetDir, "seg_0.ts").readBytes())
                assertTrue(AuraRepository.isOfflineMediaPlayable("file://${highIndex.absolutePath}"))
            }
        } finally {
            targetDir.deleteRecursively()
        }
    }

    @Test
    fun downloadEpisodeMedia_supportsHlsByteRangeSegments() = runBlocking {
        val initData = ByteArray(64) { 0x01 }
        val seg0Data = ByteArray(128) { 0x02 }
        val seg1Data = ByteArray(128) { 0x03 }
        val combinedMedia = initData + seg0Data + seg1Data

        val byteRangePlaylist = """
            #EXTM3U
            #EXT-X-VERSION:7
            #EXT-X-TARGETDURATION:5
            #EXT-X-MAP:URI="video.mp4",BYTERANGE="64@0"
            #EXTINF:5.0,
            #EXT-X-BYTERANGE:128@64
            video.mp4
            #EXTINF:5.0,
            #EXT-X-BYTERANGE:128
            video.mp4
            #EXT-X-ENDLIST
        """.trimIndent().toByteArray()

        val routes = mapOf(
            "/br/media.m3u8" to ("application/vnd.apple.mpegurl" to byteRangePlaylist),
            "/br/video.mp4" to ("video/mp4" to combinedMedia)
        )

        val targetDir = Files.createTempDirectory("aura_hls_byterange").toFile()
        try {
            withLocalHttpServer(routes) { baseUrl ->
                val (indexFile, totalBytes) = AuraApiClient.downloadEpisodeMedia(
                    streamUrl = "$baseUrl/br/media.m3u8",
                    headers = emptyMap(),
                    targetDir = targetDir
                ) { _, _, _, _ -> }
                assertEquals(combinedMedia.size.toLong(), totalBytes)
                assertArrayEquals(initData, File(targetDir, "init_0.mp4").readBytes())
                assertArrayEquals(seg0Data, File(targetDir, "seg_0.mp4").readBytes())
                assertArrayEquals(seg1Data, File(targetDir, "seg_1.mp4").readBytes())
                val rewritten = indexFile.readText()
                assertFalse(rewritten.contains("BYTERANGE"))
                assertTrue(AuraRepository.isOfflineMediaPlayable("file://${indexFile.absolutePath}"))
            }
        } finally {
            targetDir.deleteRecursively()
        }
    }

    @Test
    fun aesImageDecryptor_clearMemoryCachePreservesDiskCoversWhileClearCacheWipesDisk() {
        val tempRoot = Files.createTempDirectory("aura_cover_cache_test").toFile()
        try {
            val budget = DeviceMemoryProfile.buildBudget(isLowRamFlag = false, totalRamMb = 4096L)
            AesImageDecryptor.configureForMemory(budget, cacheRootDir = tempRoot)
            val diskDir = File(tempRoot, "aura_cover_cache")
            assertTrue(diskDir.isDirectory)
            val cachedCover = File(diskDir, "sample_cover.img")
            cachedCover.writeBytes(ByteArray(2048) { 0x55 })

            assertTrue(AesImageDecryptor.cacheSizeBytes() >= 2048L)
            AesImageDecryptor.clearMemoryCache()
            assertTrue("clearMemoryCache must keep disk cover files for offline mode", cachedCover.exists())

            AesImageDecryptor.clearCache()
            assertFalse("clearCache must delete disk cover files on explicit purge", cachedCover.exists())
        } finally {
            tempRoot.deleteRecursively()
        }
    }

    @Test
    fun commonUiFormatting_usesUsDecimalSeparatorsAcrossLocales() {
        val prevLocale = Locale.getDefault()
        try {
            Locale.setDefault(Locale.FRANCE)
            assertEquals("0 MB", formatBytes(0L))
            assertEquals("0.1 MB", formatBytes(512L))
            assertEquals("1.5 MB", formatBytes((1.5 * 1024 * 1024).toLong()))
            assertEquals("1.25 GB", formatBytes((1.25 * 1024 * 1024 * 1024).toLong()))
            assertEquals("02:05", formatDurationSec(125))
        } finally {
            Locale.setDefault(prevLocale)
        }
    }

    @Test
    fun downloadEpisodeMedia_reportsNetworkWaitReasonAndResumesAutomatically() = runBlocking {
        val mp4Payload = ByteArray(1024) { idx -> (idx % 97).toByte() }
        val networkAvailable = AtomicBoolean(false)
        val observedReasons = mutableListOf<String?>()

        val routes = mapOf(
            "/net/ep.mp4" to ("video/mp4" to mp4Payload)
        )
        val targetDir = Files.createTempDirectory("aura_net_wait_test").toFile()
        try {
            withLocalHttpServer(routes) { baseUrl ->
                val downloadDeferred = async {
                    AuraApiClient.downloadEpisodeMedia(
                        streamUrl = "$baseUrl/net/ep.mp4",
                        headers = emptyMap(),
                        targetDir = targetDir,
                        canUseNetwork = { networkAvailable.get() },
                        networkWaitReason = { if (networkAvailable.get()) null else "Waiting for internet" },
                        onWaitingChanged = { reason ->
                            synchronized(observedReasons) {
                                observedReasons.add(reason)
                            }
                        }
                    ) { _, _, _, _ -> }
                }

                delay(350)
                networkAvailable.set(true)
                val (savedFile, totalBytes) = downloadDeferred.await()

                assertEquals(mp4Payload.size.toLong(), totalBytes)
                assertTrue(savedFile.exists())
                assertEquals("Waiting for internet", observedReasons.firstOrNull())
                assertEquals(null, observedReasons.lastOrNull())
            }
        } finally {
            targetDir.deleteRecursively()
        }
    }

    private suspend fun withLocalHttpServer(
        routes: Map<String, Pair<String, ByteArray>>,
        block: suspend (baseUrl: String) -> Unit
    ) {
        val server = ServerSocket(0)
        val running = AtomicBoolean(true)
        val acceptThread = thread(isDaemon = true) {
            while (running.get()) {
                val socket = runCatching { server.accept() }.getOrNull() ?: break
                thread(isDaemon = true) {
                    socket.use { s ->
                        val reader = BufferedReader(InputStreamReader(s.getInputStream()))
                        val requestLine = reader.readLine() ?: return@use
                        while (true) {
                            val header = reader.readLine() ?: break
                            if (header.isEmpty()) break
                        }
                        val path = requestLine.split(" ").getOrNull(1)?.substringBefore('?').orEmpty()
                        val entry = routes[path]
                        val out = s.getOutputStream()
                        if (entry != null) {
                            val (contentType, body) = entry
                            val headers = buildString {
                                append("HTTP/1.1 200 OK\r\n")
                                append("Content-Type: $contentType\r\n")
                                append("Content-Length: ${body.size}\r\n")
                                append("Connection: close\r\n\r\n")
                            }
                            out.write(headers.toByteArray(Charsets.US_ASCII))
                            out.write(body)
                        } else {
                            out.write("HTTP/1.1 404 Not Found\r\nContent-Length: 0\r\nConnection: close\r\n\r\n".toByteArray())
                        }
                        out.flush()
                    }
                }
            }
        }
        try {
            block("http://127.0.0.1:${server.localPort}")
        } finally {
            running.set(false)
            runCatching { server.close() }
            acceptThread.join(500)
        }
    }
}
