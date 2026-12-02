package com.aurastream.app

import android.app.Notification
import android.app.NotificationManager
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.net.wifi.WifiManager
import android.os.PowerManager
import androidx.lifecycle.ViewModelStore
import androidx.test.core.app.ApplicationProvider
import com.aurastream.app.data.ActiveDownload
import com.aurastream.app.data.AppUpdater
import com.aurastream.app.data.AuraApiClient
import com.aurastream.app.data.AuraRepository
import com.aurastream.app.data.AuthMode
import com.aurastream.app.data.DeviceMemoryProfile
import com.aurastream.app.data.DownloadForegroundService
import com.aurastream.app.data.OfflineEpisode
import com.aurastream.app.data.PendingDownloadTask
import com.aurastream.app.data.PersistedVaultState
import com.aurastream.app.data.VideoCard
import com.aurastream.app.data.extractSeasonBaseTitle
import com.aurastream.app.ui.AuraViewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowPowerManager
import java.io.File
import java.io.FileOutputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.nio.file.Files
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class AppUpdaterAndPlaybackTests {

    @Test
    fun versionComparisonHandlesSemverAndMultiDigitPatches() {
        assertTrue(AppUpdater.isNewerVersion("v0.1.75", "0.1.74"))
        assertTrue(AppUpdater.isNewerVersion("0.1.100", "0.1.74"))
        assertTrue(AppUpdater.isNewerVersion("v0.2.0", "0.1.99"))
        assertTrue(AppUpdater.isNewerVersion("1.0.0", "0.9.99"))

        assertFalse(AppUpdater.isNewerVersion("v0.1.74", "0.1.74"))
        assertFalse(AppUpdater.isNewerVersion("0.1.73", "0.1.74"))
        assertFalse(AppUpdater.isNewerVersion("v0.1.73-rc1", "0.1.74"))
        assertFalse(AppUpdater.isNewerVersion("invalid-tag", "0.1.74"))
        assertFalse(AppUpdater.isNewerVersion("", "0.1.74"))
    }

    @Test
    fun parseLatestReleasePrefersReleaseApkOverDebugApkAndSanitizesNotes() {
        val sampleJson = """
            {
              "tag_name": "v0.1.75",
              "name": "AuraStream v0.1.75",
              "draft": false,
              "prerelease": false,
              "published_at": "2026-11-30T10:00:00Z",
              "html_url": "https://github.com/cozgams/AuraStream/releases/tag/v0.1.75",
              "body": "### What's New\n- **Zero-lag** HLS playback\n- Faster offline switching",
              "assets": [
                {
                  "name": "AuraStream-v0.1.75-debug.apk",
                  "size": 25000000,
                  "browser_download_url": "https://github.com/cozgams/AuraStream/releases/download/v0.1.75/AuraStream-v0.1.75-debug.apk"
                },
                {
                  "name": "AuraStream-v0.1.75-release.apk",
                  "size": 24000000,
                  "browser_download_url": "https://github.com/cozgams/AuraStream/releases/download/v0.1.75/AuraStream-v0.1.75-release.apk"
                }
              ]
            }
        """.trimIndent()

        val parsed = AppUpdater.parseLatestReleaseJson(sampleJson, currentVersion = "0.1.74")
        assertNotNull(parsed)
        assertEquals("0.1.75", parsed!!.versionName)
        assertEquals("AuraStream-v0.1.75-release.apk", parsed.assetName)
        assertEquals(24000000L, parsed.sizeBytes)
        assertTrue(parsed.releaseNotes.contains("Zero-lag HLS playback"))
        assertFalse(parsed.releaseNotes.contains("**"))

        // Already on 0.1.75 -> returns null
        assertNull(AppUpdater.parseLatestReleaseJson(sampleJson, currentVersion = "0.1.75"))
    }

    @Test
    fun parseLatestReleaseSkipsDraftAndPrerelease() {
        val draftJson = """
            {
              "tag_name": "v0.2.0",
              "draft": true,
              "prerelease": false,
              "assets": [
                {
                  "name": "AuraStream_v0.2.0.apk",
                  "size": 20000000,
                  "browser_download_url": "https://github.com/cozgams/AuraStream/releases/download/v0.2.0/AuraStream_v0.2.0.apk"
                }
              ]
            }
        """.trimIndent()
        val preJson = draftJson.replace("\"draft\": true", "\"draft\": false")
            .replace("\"prerelease\": false", "\"prerelease\": true")

        assertNull(AppUpdater.parseLatestReleaseJson(draftJson, "0.1.74"))
        assertNull(AppUpdater.parseLatestReleaseJson(preJson, "0.1.74"))
    }

    @Test
    fun verifyApkFileValidatesPkZipHeaderAndSize() {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        val dir = File(ctx.cacheDir, "apk_verify_test").apply { mkdirs() }
        val validApk = File(dir, "valid.apk")
        val corruptApk = File(dir, "corrupt.apk")
        val tinyApk = File(dir, "tiny.apk")

        FileOutputStream(validApk).use { out ->
            out.write(byteArrayOf(0x50, 0x4B, 0x03, 0x04))
            out.write(ByteArray(2048))
        }
        FileOutputStream(corruptApk).use { out ->
            out.write("<html>not an apk</html>".toByteArray())
            out.write(ByteArray(2048))
        }
        FileOutputStream(tinyApk).use { out ->
            out.write(byteArrayOf(0x50, 0x4B, 0x03, 0x04))
        }

        assertTrue(AppUpdater.verifyApkFile(validApk, minSizeBytes = 1024L))
        assertFalse(AppUpdater.verifyApkFile(corruptApk, minSizeBytes = 1024L))
        assertFalse(AppUpdater.verifyApkFile(tinyApk, minSizeBytes = 1024L))
        assertFalse(AppUpdater.verifyApkFile(File(dir, "missing.apk"), minSizeBytes = 1024L))

        dir.deleteRecursively()
    }

    @Test
    fun offlineHlsValidationSupportsRelativeAndFileUrisAndRejectsBrokenSegments() {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        val relDir = File(ctx.cacheDir, "hls_rel_test").apply {
            deleteRecursively()
            mkdirs()
        }
        val keyFile = File(relDir, "key_0.key").apply { writeBytes(ByteArray(16) { 1 }) }
        val initFile = File(relDir, "init_0.m4s").apply { writeBytes(ByteArray(64) { 2 }) }
        val seg0 = File(relDir, "seg_0.ts").apply { writeBytes(ByteArray(256) { 3 }) }
        val relPlaylist = File(relDir, "index.m3u8").apply {
            writeText(
                """
                #EXTM3U
                #EXT-X-PLAYLIST-TYPE:VOD
                #EXT-X-KEY:METHOD=AES-128,URI="${keyFile.name}"
                #EXT-X-MAP:URI="${initFile.name}"
                #EXTINF:4.0,
                ${seg0.name}
                #EXT-X-ENDLIST
                """.trimIndent()
            )
        }
        assertTrue(AuraRepository.isOfflineMediaPlayable("file://${relPlaylist.absolutePath}"))

        // Deleting a referenced segment must invalidate offline playability
        seg0.delete()
        assertFalse(AuraRepository.isOfflineMediaPlayable("file://${relPlaylist.absolutePath}"))

        relDir.deleteRecursively()
    }

    @Test
    fun seasonBaseTitleExtractorHandlesEnglishAndChineseSeasonSuffixes() {
        assertEquals("Awakening of Mystic Eyes", extractSeasonBaseTitle("Awakening of Mystic Eyes: Season 1"))
        assertEquals("Awakening of Mystic Eyes", extractSeasonBaseTitle("Awakening of Mystic Eyes Season 2"))
        assertEquals("Time Watch", extractSeasonBaseTitle("Time Watch Part 2"))
        assertEquals("神瞳觉醒", extractSeasonBaseTitle("神瞳觉醒 第一季"))
        assertEquals("儿媳觉醒", extractSeasonBaseTitle("儿媳觉醒 第二季"))
        assertNull(extractSeasonBaseTitle("Standalone Drama Title"))
    }

    @Test
    fun memoryBudgetProvidesSmoothBuffersAndResumeClampsNearEnd() {
        val lowRam = DeviceMemoryProfile.buildBudget(isLowRamFlag = true, totalRamMb = 2048L)
        val standard = DeviceMemoryProfile.buildBudget(isLowRamFlag = false, totalRamMb = 6144L)
        assertTrue(lowRam.playerMinBufferMs >= 4_000)
        assertTrue(standard.playerMinBufferMs >= 6_000)
        assertTrue(standard.playerMaxBufferMs >= 20_000)
        assertTrue(standard.playerBufferForPlaybackMs <= 600)

        val ctx = ApplicationProvider.getApplicationContext<Context>()
        val repo = AuraRepository(ctx)
        repo.saveVaultState(
            PersistedVaultState(
                offlineEpisodes = listOf(
                    OfflineEpisode(
                        videoId = 777,
                        epNum = 1,
                        title = "Test Drama",
                        epTitle = "Episode 1",
                        cover = "",
                        videoUrl = "file:///tmp/nonexistent.mp4",
                        sizeBytes = 1024L,
                        downloadedAt = 1L
                    )
                )
            )
        )
        val vm = AuraViewModel(repo)
        val card = VideoCard(id = 777, title = "Test Drama", cover = "", episodeCount = 5)

        // Mid-episode resume preserved
        vm.recordWatchProgress(card, epNum = 1, positionSec = 25, durationSec = 90)
        assertEquals(25, vm.getResumePositionSec(777, 1))

        // Near-end resume resets to 0 to prevent instant STATE_ENDED stall loop
        vm.recordWatchProgress(card, epNum = 1, positionSec = 88, durationSec = 90)
        assertEquals(0, vm.getResumePositionSec(777, 1))

        // Invalidating offline verification cleanly drops key for online fallback
        vm.invalidateOfflineEpisodeVerification(777, 1)
        assertFalse(vm.uiState.value.verifiedOfflineKeys.contains(777 to 1))
    }

    @Test
    fun stopAfterOneEpTogglesAndPersistsAndHomeFeedDedupesSiblingSeasons() {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        val repo = AuraRepository(ctx, accountKey = "one_ep_mode_test")
        repo.saveVaultState(PersistedVaultState(stopAfterOneEp = false))

        val vm = AuraViewModel(repo)
        assertFalse(vm.uiState.value.stopAfterOneEp)

        vm.toggleStopAfterOneEp()
        assertTrue(vm.uiState.value.stopAfterOneEp)

        vm.setStopAfterOneEp(false)
        assertFalse(vm.uiState.value.stopAfterOneEp)

        // Verify Home feed deduplicates sibling seasons of the same series so scrolling moves to new dramas
        val candidates = listOf(
            VideoCard(id = 101, title = "Awakening of Mystic Eyes: Season 1", cover = ""),
            VideoCard(id = 102, title = "Awakening of Mystic Eyes: Season 2", cover = ""),
            VideoCard(id = 201, title = "Time Watch", cover = ""),
            VideoCard(id = 202, title = "Time Watch Part 2", cover = ""),
            VideoCard(id = 301, title = "神瞳觉醒 第一季", cover = ""),
            VideoCard(id = 302, title = "神瞳觉醒 第二季", cover = ""),
            VideoCard(id = 401, title = "Standalone Drama", cover = "")
        )
        val deduped = AuraViewModel.dedupeHomeFeedSeries(candidates)
        assertEquals(listOf(101, 201, 301, 401), deduped.map { it.id })

        // Subsequent pagination page also skips sibling seasons already on the Home feed
        val page2 = listOf(
            VideoCard(id = 103, title = "Awakening of Mystic Eyes Season 3", cover = ""),
            VideoCard(id = 501, title = "Brand New Drama", cover = "")
        )
        val dedupedPage2 = AuraViewModel.dedupeHomeFeedSeries(page2, existing = deduped)
        assertEquals(listOf(501), dedupedPage2.map { it.id })
    }

    @Test
    fun communityThreadVideoIdResolutionSupportsLinkedDramaAndStandalonePostVideos() {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        val repo = AuraRepository(ctx, accountKey = "community_thread_dl_test")
        val vm = AuraViewModel(repo)

        val linkedPost = com.aurastream.app.data.PostItem(
            id = 42,
            title = "Linked Drama Thread",
            desc = "Preview",
            content = "Watch now",
            cover = "",
            tags = listOf("Drama"),
            hot = 100,
            videoUrl = "",
            videoId = 8801
        )
        assertEquals(8801, vm.resolveCommunityPostVideoId(linkedPost))

        val directVideoPost = com.aurastream.app.data.PostItem(
            id = 55,
            title = "Standalone Thread Video",
            desc = "Preview",
            content = "Direct video clip",
            cover = "",
            tags = listOf("Short"),
            hot = 250,
            videoUrl = "https://cdn.example.com/thread/clip.mp4",
            videoId = 0
        )
        assertEquals(AuraViewModel.COMMUNITY_POST_VIDEO_ID_OFFSET + 55, vm.resolveCommunityPostVideoId(directVideoPost))
    }

    @Test
    fun repositoryAndLocalAccountStoreRecoverAutomaticallyFromCorruptedPrimaryJson() {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        val accountKey = "backup_recovery_test"
        val repo = AuraRepository(ctx, accountKey = accountKey)
        repo.saveVaultState(
            PersistedVaultState(
                favs = setOf(101, 202),
                likes = setOf(303),
                stopAfterOneEp = true,
                nextEpisodePreload = false
            )
        )

        // Simulate crash-truncated primary JSON in SharedPreferences
        val prefs = ctx.getSharedPreferences("aurastream_state_v3", Context.MODE_PRIVATE)
        prefs.edit().putString("vault_json_v3_$accountKey", "{corrupted_truncated_json").commit()

        val recovered = AuraRepository(ctx, accountKey = accountKey).loadVaultState()
        assertEquals(setOf(101, 202), recovered.favs)
        assertEquals(setOf(303), recovered.likes)
        assertTrue(recovered.stopAfterOneEp)
        assertFalse(recovered.nextEpisodePreload)

        // Verify nextEpisodePreload = false is honored on ViewModel startup (not hardcoded to true)
        val vm = AuraViewModel(AuraRepository(ctx, accountKey = accountKey))
        assertFalse(vm.uiState.value.nextEpisodePreload)

        // LocalAccountStore backup recovery
        val store = com.aurastream.app.data.LocalAccountStore(ctx)
        val reg = store.registerEmailAccount("Test User", "recover@example.com", "StrongPass123")
        assertTrue(reg.isSuccess)
        val acctPrefs = ctx.getSharedPreferences("aurastream_accounts_v1", Context.MODE_PRIVATE)
        acctPrefs.edit().putString("email_accounts_map", "{broken").commit()
        val accounts = com.aurastream.app.data.LocalAccountStore(ctx).listSavedEmailAccounts()
        assertTrue(accounts.any { it.email == "recover@example.com" })
    }

    @Test
    fun episodePrebufferManagerParsesHlsPlansAndIsolatesOfflineMediaOnClear() {
        val masterUrl = "https://cdn.example.com/dramas/101/master.m3u8"
        val masterText = """
            #EXTM3U
            #EXT-X-STREAM-INF:BANDWIDTH=800000,RESOLUTION=480x854
            480p/index.m3u8
            #EXT-X-STREAM-INF:BANDWIDTH=1800000,RESOLUTION=720x1280
            720p/index.m3u8
            #EXT-X-STREAM-INF:BANDWIDTH=3200000,RESOLUTION=1080x1920
            1080p/index.m3u8
        """.trimIndent()

        val stdMasterPlan = com.aurastream.app.data.EpisodePrebufferManager.parseHlsPrebufferPlan(
            masterUrl,
            masterText,
            maxSegments = 2,
            preferLowerBandwidth = false
        )
        assertEquals("https://cdn.example.com/dramas/101/720p/index.m3u8", stdMasterPlan.variantPlaylistUrl)

        val lowRamMasterPlan = com.aurastream.app.data.EpisodePrebufferManager.parseHlsPrebufferPlan(
            masterUrl,
            masterText,
            maxSegments = 1,
            preferLowerBandwidth = true
        )
        assertEquals("https://cdn.example.com/dramas/101/480p/index.m3u8", lowRamMasterPlan.variantPlaylistUrl)

        val mediaUrl = "https://cdn.example.com/dramas/101/720p/index.m3u8"
        val mediaText = """
            #EXTM3U
            #EXT-X-VERSION:7
            #EXT-X-KEY:METHOD=AES-128,URI="../keys/enc.key"
            #EXT-X-MAP:URI="init.mp4"
            #EXTINF:4.0,
            seg_000.m4s
            #EXTINF:4.0,
            seg_001.m4s
            #EXTINF:4.0,
            seg_002.m4s
            #EXT-X-ENDLIST
        """.trimIndent()
        val mediaPlan = com.aurastream.app.data.EpisodePrebufferManager.parseHlsPrebufferPlan(
            mediaUrl,
            mediaText,
            maxSegments = 2
        )
        assertNull(mediaPlan.variantPlaylistUrl)
        assertEquals(
            listOf(
                "https://cdn.example.com/dramas/101/keys/enc.key",
                "https://cdn.example.com/dramas/101/720p/init.mp4",
                "https://cdn.example.com/dramas/101/720p/seg_000.m4s",
                "https://cdn.example.com/dramas/101/720p/seg_001.m4s"
            ),
            mediaPlan.assetUrls
        )

        // Verify clearing video prebuffer cache NEVER touches offline_media downloads
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        val repo = AuraRepository(ctx)
        val offlineFile = File(repo.offlineMediaDir(), "protected_ep1.mp4").apply {
            writeBytes(ByteArray(2048) { 7 })
        }
        val prebufferDir = com.aurastream.app.data.EpisodePrebufferManager.cacheDir(ctx).apply { mkdirs() }
        File(prebufferDir, "temp_chunk.exo").writeBytes(ByteArray(4096) { 3 })
        assertTrue(com.aurastream.app.data.EpisodePrebufferManager.cacheSizeBytes(ctx) >= 4096L)

        com.aurastream.app.data.EpisodePrebufferManager.clearCache(ctx)
        assertEquals(0L, com.aurastream.app.data.EpisodePrebufferManager.cacheSizeBytes(ctx))
        assertTrue("Offline download must remain protected after cache clear", offlineFile.exists() && offlineFile.length() == 2048L)
        offlineFile.delete()
    }

    @Test
    fun openOfflineFolderFeedScopesStrictlyToPlayableSeriesEpisodes() {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        val tempDir = File(ctx.cacheDir, "test_offline_folder_feed").apply {
            deleteRecursively()
            mkdirs()
        }
        try {
            val ep1File = File(tempDir, "ep1.mp4").apply { writeBytes(ByteArray(2048) { 0x42 }) }
            val ep2File = File(tempDir, "ep2.mp4").apply { writeBytes(ByteArray(2048) { 0x43 }) }
            val ep3CorruptFile = File(tempDir, "ep3_corrupt.mp4").apply {
                writeText("<html><body>403 Forbidden</body></html>")
            }
            val ep4File = File(tempDir, "ep4.mp4").apply { writeBytes(ByteArray(2048) { 0x44 }) }

            val targetDrama = VideoCard(id = 777, title = "BinFaker One", cover = "", episodeCount = 10, totalEpisodes = 10)
            val otherDrama = VideoCard(id = 888, title = "Unrelated Online Drama", cover = "", episodeCount = 5, totalEpisodes = 5)

            val repo = AuraRepository(ctx, accountKey = "offline_folder_scope_test")
            repo.saveVaultState(
                PersistedVaultState(
                    offlineEpisodes = listOf(
                        OfflineEpisode(videoId = 777, epNum = 4, title = "BinFaker One", epTitle = "EP 4", cover = "", videoUrl = "file://${ep4File.absolutePath}", sizeBytes = ep4File.length()),
                        OfflineEpisode(videoId = 777, epNum = 1, title = "BinFaker One", epTitle = "EP 1", cover = "", videoUrl = "file://${ep1File.absolutePath}", sizeBytes = ep1File.length()),
                        OfflineEpisode(videoId = 777, epNum = 3, title = "BinFaker One", epTitle = "EP 3", cover = "", videoUrl = "file://${ep3CorruptFile.absolutePath}", sizeBytes = ep3CorruptFile.length()),
                        OfflineEpisode(videoId = 777, epNum = 2, title = "BinFaker One", epTitle = "EP 2", cover = "", videoUrl = "file://${ep2File.absolutePath}", sizeBytes = ep2File.length()),
                        OfflineEpisode(videoId = 888, epNum = 1, title = "Unrelated Online Drama", epTitle = "EP 1", cover = "", videoUrl = "file://${ep1File.absolutePath}", sizeBytes = ep1File.length())
                    )
                )
            )
            val vm = AuraViewModel(repo)
            val epListFor777 = vm.uiState.value.offlineEpisodes.filter { it.videoId == 777 }

            vm.openOfflineFolderFeed(
                video = targetDrama,
                episodes = epListFor777,
                startEpNum = 2
            )

            val stack = vm.uiState.value.subScreenStack
            val ctxFeed = stack.lastOrNull() as? com.aurastream.app.ui.SubScreen.ContextFeed
            assertNotNull("Expected offline ContextFeed on navigation stack", ctxFeed)
            assertTrue("Offline folder feed must set offlineOnly = true", ctxFeed!!.offlineOnly)
            assertEquals("Must exclude corrupt Ep 3 and unrelated dramas", listOf(1, 2, 4), ctxFeed.fixedEpisodeNumbers)
            assertEquals("Must start on clicked episode (Ep 2 at index 1)", 1, ctxFeed.initialIndex)
            assertEquals(2, ctxFeed.initialEpisode)
            assertTrue("All items in feed must belong to the selected drama", ctxFeed.items.all { it.id == 777 && it.id != otherDrama.id })
            assertEquals(listOf(777, 777, 777), ctxFeed.items.map { it.id })
        } finally {
            tempDir.deleteRecursively()
        }
    }

    @Test
    fun offlineValidationAndDownloaderRejectHtmlJsonAndTruncatedSegments() {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        val tempDir = File(ctx.cacheDir, "test_media_integrity").apply {
            deleteRecursively()
            mkdirs()
        }
        try {
            val htmlFakeMp4 = File(tempDir, "fake_html.mp4").apply {
                writeText("<!DOCTYPE html><html><title>Blocked</title>" + "x".repeat(2048))
            }
            val jsonFakeMp4 = File(tempDir, "fake_json.mp4").apply {
                writeText("""{"code":403,"msg":"token expired","padding":"${"a".repeat(2048)}"}""")
            }
            val tinyCorruptMp4 = File(tempDir, "tiny.mp4").apply {
                writeBytes(ByteArray(128) { 0x11 })
            }
            val realMp4 = File(tempDir, "valid.mp4").apply {
                writeBytes(ByteArray(4096) { 0x22 })
            }

            assertFalse("HTML error file must fail validation", AuraRepository.isOfflineMediaPlayable("file://${htmlFakeMp4.absolutePath}"))
            assertFalse("JSON error file must fail validation", AuraRepository.isOfflineMediaPlayable("file://${jsonFakeMp4.absolutePath}"))
            assertFalse("Tiny corrupt MP4 must fail validation", AuraRepository.isOfflineMediaPlayable("file://${tinyCorruptMp4.absolutePath}"))
            assertTrue("Valid binary MP4 must pass validation", AuraRepository.isOfflineMediaPlayable("file://${realMp4.absolutePath}"))

            // Single-quoted KEY URI + EXT-X-MEDIA playlist check
            val hlsDir = File(tempDir, "hls_single_quote").apply { mkdirs() }
            File(hlsDir, "key_0.key").writeBytes(ByteArray(16) { 0x55 })
            File(hlsDir, "media_0.bin").writeBytes(ByteArray(512) { 0x66 })
            File(hlsDir, "seg_0.ts").writeBytes(ByteArray(2048) { 0x47 })
            val sqIndex = File(hlsDir, "index.m3u8").apply {
                writeText(
                    """
                    #EXTM3U
                    #EXT-X-PLAYLIST-TYPE:VOD
                    #EXT-X-MEDIA:TYPE=AUDIO,GROUP-ID="aac",NAME="Default",URI='media_0.bin'
                    #EXT-X-KEY:METHOD=AES-128,URI='key_0.key'
                    #EXTINF:4.0,
                    seg_0.ts
                    #EXT-X-ENDLIST
                    """.trimIndent()
                )
            }
            assertTrue(
                "Local HLS with single-quoted URI and EXT-X-MEDIA must pass validation",
                AuraRepository.isOfflineMediaPlayable("file://${sqIndex.absolutePath}")
            )

            // End-to-end download rejection of HTTP 200 HTML soft-error using a real local ServerSocket
            val htmlServer = java.net.ServerSocket(0)
            val htmlPort = htmlServer.localPort
            val serverThread = Thread {
                repeat(4) {
                    runCatching {
                        htmlServer.accept().use { sock ->
                            val reader = sock.getInputStream().bufferedReader()
                            while (true) {
                                val line = reader.readLine() ?: break
                                if (line.isEmpty()) break
                            }
                            val bodyBytes = "<html><body>Access Denied</body></html>".toByteArray(Charsets.UTF_8)
                            val headers = (
                                "HTTP/1.1 200 OK\r\n" +
                                    "Content-Type: text/html; charset=utf-8\r\n" +
                                    "Content-Length: ${bodyBytes.size}\r\n" +
                                    "Connection: close\r\n\r\n"
                                ).toByteArray(Charsets.US_ASCII)
                            sock.getOutputStream().apply {
                                write(headers)
                                write(bodyBytes)
                                flush()
                            }
                        }
                    }
                }
            }
            serverThread.isDaemon = true
            serverThread.start()

            val dlOutDir = File(tempDir, "dl_html_reject").apply { mkdirs() }
            val result = runCatching {
                kotlinx.coroutines.runBlocking {
                    com.aurastream.app.data.AuraApiClient.downloadEpisodeMedia(
                        streamUrl = "http://127.0.0.1:$htmlPort/video/ep1.mp4",
                        headers = emptyMap(),
                        targetDir = dlOutDir,
                        onProgress = { _, _, _, _ -> }
                    )
                }
            }
            htmlServer.close()
            assertTrue("Downloader must reject HTTP 200 HTML soft-error responses", result.isFailure)
            assertFalse("No episode.mp4 may be committed after HTML error response", File(dlOutDir, "episode.mp4").exists())
        } finally {
            tempDir.deleteRecursively()
        }
    }

    @Test
    fun strictSecurityResetsHttpLineProfileUpdatesBioAndServiceSyncStopsCleanly() {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        val repo = AuraRepository(ctx, accountKey = "security_profile_fgs_test")
        val vm = AuraViewModel(repo)

        com.aurastream.app.data.AuraApiClient.strictSecurity = false
        vm.selectBaseLine("http://insecure.mirror.local", silent = true)
        assertEquals("http://insecure.mirror.local", com.aurastream.app.data.AuraApiClient.currentBase)

        vm.setStrictSecurity(true)
        assertTrue(vm.uiState.value.strictSecurity)
        assertEquals(com.aurastream.app.data.AuraApiClient.DEFAULT_BASE, com.aurastream.app.data.AuraApiClient.currentBase)
        assertEquals(com.aurastream.app.data.AuraApiClient.DEFAULT_BASE, vm.uiState.value.baseLineUrl)

        vm.updateUserProfile("AAA Viewer", "Thriller & Romance")
        assertEquals("AAA Viewer", vm.uiState.value.userProfile?.nickname)
        assertEquals("Thriller & Romance", vm.uiState.value.userProfile?.desc)

        val dummyDownload = com.aurastream.app.data.ActiveDownload(
            key = "99:1",
            videoId = 99,
            epNum = 1,
            title = "Test Drama - EP 1",
            cover = "",
            progressPercent = 42,
            speedBytesPerSec = 1024L,
            totalBytes = 10_000L,
            downloadedBytes = 4_200L
        )
        com.aurastream.app.data.DownloadForegroundService.sync(ctx, mapOf("99:1" to dummyDownload))
        com.aurastream.app.data.DownloadForegroundService.sync(ctx, emptyMap())
        vm.setStrictSecurity(false)
    }

    @Test
    fun autoDeleteWatchedPreservesPlayingEpisodeUntilAfterAdvance() {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        val tempDir = File(ctx.cacheDir, "test_auto_delete_after_advance").apply {
            deleteRecursively()
            mkdirs()
        }
        try {
            val ep1File = File(tempDir, "ep1.mp4").apply { writeBytes(ByteArray(2048) { 0x33 }) }
            val ep2File = File(tempDir, "ep2.mp4").apply { writeBytes(ByteArray(2048) { 0x34 }) }
            val repo = AuraRepository(ctx, accountKey = "auto_delete_timing_test")
            repo.saveVaultState(
                PersistedVaultState(
                    autoDeleteWatched = true,
                    offlineEpisodes = listOf(
                        OfflineEpisode(videoId = 515, epNum = 1, title = "Drama", epTitle = "EP 1", cover = "", videoUrl = "file://${ep1File.absolutePath}", sizeBytes = ep1File.length()),
                        OfflineEpisode(videoId = 515, epNum = 2, title = "Drama", epTitle = "EP 2", cover = "", videoUrl = "file://${ep2File.absolutePath}", sizeBytes = ep2File.length())
                    )
                )
            )
            val vm = AuraViewModel(repo)
            val card = VideoCard(id = 515, title = "Drama", cover = "", episodeCount = 2)

            // Watching at 96% must NOT delete Ep 1 mid-playback
            vm.onPlaybackProgress(card, epNum = 1, positionSec = 96, durationSec = 100)
            assertTrue(
                "Actively playing episode must stay verified until advancing",
                vm.uiState.value.offlineEpisodes.any { it.videoId == 515 && it.epNum == 1 }
            )
            assertTrue(vm.uiState.value.verifiedOfflineKeys.contains(515 to 1))

            // Advancing away cleanly removes the finished episode
            vm.onOfflineEpisodeCompletedAndAdvanced(515, 1)
            assertFalse(
                "Completed episode must be deleted after advancing when autoDeleteWatched is enabled",
                vm.uiState.value.offlineEpisodes.any { it.videoId == 515 && it.epNum == 1 }
            )
            assertTrue(vm.uiState.value.offlineEpisodes.any { it.videoId == 515 && it.epNum == 2 })
        } finally {
            tempDir.deleteRecursively()
        }
    }

    @Test
    fun downloadForegroundServiceActionStopDoesNotKillNewlyQueuedDownload() {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        val item1 = com.aurastream.app.data.ActiveDownload(
            key = "10:1",
            videoId = 10,
            epNum = 1,
            title = "Series A - EP 1",
            cover = "",
            progressPercent = 50,
            speedBytesPerSec = 5000L,
            totalBytes = 10000L,
            downloadedBytes = 5000L
        )
        val item2 = item1.copy(key = "10:2", epNum = 2, title = "Series A - EP 2", progressPercent = 12)

        // Rapid sequence: start -> empty (queues ACTION_STOP) -> new download starts before ACTION_STOP executes
        com.aurastream.app.data.DownloadForegroundService.sync(ctx, mapOf(item1.key to item1))
        com.aurastream.app.data.DownloadForegroundService.sync(ctx, emptyMap())
        com.aurastream.app.data.DownloadForegroundService.sync(ctx, mapOf(item2.key to item2))

        val stopIntent = android.content.Intent(ctx, com.aurastream.app.data.DownloadForegroundService::class.java).apply {
            action = "com.aurastream.app.action.DOWNLOAD_STOP"
        }
        val controller = org.robolectric.Robolectric.buildService(
            com.aurastream.app.data.DownloadForegroundService::class.java,
            stopIntent
        ).create()
        controller.startCommand(0, 1)

        val shadowService = org.robolectric.Shadows.shadowOf(controller.get())
        assertFalse(
            "Stale ACTION_STOP must not stop foreground or self while new download is active",
            shadowService.isStoppedBySelf
        )

        // Now empty queue -> ACTION_STOP must cleanly stop
        com.aurastream.app.data.DownloadForegroundService.sync(ctx, emptyMap())
        controller.startCommand(0, 2)
        assertTrue(
            "ACTION_STOP with zero active downloads must stop service cleanly",
            shadowService.isStoppedBySelf
        )
    }

    @Test
    fun appUpdaterInvalidatesCachedApkWhenAssetSizeDiffers() {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        val update = com.aurastream.app.data.AppUpdateInfo(
            versionName = "0.1.77",
            tagName = "v0.1.77",
            title = "AuraStream v0.1.77",
            releaseNotes = "Fixes",
            downloadUrl = "http://127.0.0.1:0/missing.apk",
            assetName = "AuraStream_v0.1.77_test.apk",
            sizeBytes = 1_100_000L,
            publishedAt = "2026-11-30T00:00:00Z",
            htmlUrl = AppUpdater.GITHUB_RELEASES_PAGE
        )
        val cachedFile = AppUpdater.targetApkFile(ctx, update)
        cachedFile.parentFile?.mkdirs()
        // Write a valid PK ZIP > 1MB, but slightly smaller than declared update.sizeBytes
        FileOutputStream(cachedFile).use { out ->
            out.write(byteArrayOf(0x50, 0x4B, 0x03, 0x04))
            out.write(ByteArray(1_060_000) { 0x01 })
        }
        assertTrue(AppUpdater.verifyApkFile(cachedFile))

        val server = java.net.ServerSocket(0)
        val port = server.localPort
        val validApkPayload = ByteArray(1_100_000) { 0x02 }.apply {
            this[0] = 0x50
            this[1] = 0x4B
            this[2] = 0x03
            this[3] = 0x04
        }
        val t = Thread {
            runCatching {
                server.accept().use { sock ->
                    val reader = sock.getInputStream().bufferedReader()
                    while (true) {
                        val line = reader.readLine() ?: break
                        if (line.isEmpty()) break
                    }
                    val headers = (
                        "HTTP/1.1 200 OK\r\n" +
                            "Content-Type: application/vnd.android.package-archive\r\n" +
                            "Content-Length: ${validApkPayload.size}\r\n" +
                            "Connection: close\r\n\r\n"
                        ).toByteArray(Charsets.US_ASCII)
                    sock.getOutputStream().apply {
                        write(headers)
                        write(validApkPayload)
                        flush()
                    }
                }
            }
        }
        t.isDaemon = true
        t.start()

        val result = kotlinx.coroutines.runBlocking {
            AppUpdater.downloadApk(
                context = ctx,
                update = update.copy(downloadUrl = "http://127.0.0.1:$port/AuraStream_v0.1.77_test.apk"),
                onProgress = { _, _, _ -> }
            )
        }
        server.close()
        assertTrue("Expected fresh download when cached size mismatches declared sizeBytes", result.isSuccess)
        val downloadedFile = result.getOrThrow()
        assertEquals(1_100_000L, downloadedFile.length())
        downloadedFile.delete()
    }

    @Test
    fun downloaderRejectsJsonArrayAndErrorPrefixPayloads() {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        val tempDir = File(ctx.cacheDir, "test_json_array_reject").apply {
            deleteRecursively()
            mkdirs()
        }
        try {
            val arrayErrorFile = File(tempDir, "arr_err.mp4").apply {
                writeText("""[{"error":"unauthorized"}]${" ".repeat(2048)}""")
            }
            val textErrorFile = File(tempDir, "txt_err.mp4").apply {
                writeText("error: forbidden stream${" ".repeat(2048)}")
            }
            assertFalse(AuraRepository.isOfflineMediaPlayable("file://${arrayErrorFile.absolutePath}"))
            assertFalse(AuraRepository.isOfflineMediaPlayable("file://${textErrorFile.absolutePath}"))

            val server = java.net.ServerSocket(0)
            val port = server.localPort
            val t = Thread {
                repeat(4) {
                    runCatching {
                        server.accept().use { sock ->
                            val reader = sock.getInputStream().bufferedReader()
                            while (true) {
                                val line = reader.readLine() ?: break
                                if (line.isEmpty()) break
                            }
                            val bodyBytes = """[{"error":"expired"}]""".toByteArray(Charsets.UTF_8)
                            val headers = (
                                "HTTP/1.1 200 OK\r\n" +
                                    "Content-Type: video/mp4\r\n" +
                                    "Content-Length: ${bodyBytes.size}\r\n" +
                                    "Connection: close\r\n\r\n"
                                ).toByteArray(Charsets.US_ASCII)
                            sock.getOutputStream().apply {
                                write(headers)
                                write(bodyBytes)
                                flush()
                            }
                        }
                    }
                }
            }
            t.isDaemon = true
            t.start()

            val dlOutDir = File(tempDir, "dl_array_err").apply { mkdirs() }
            val result = runCatching {
                kotlinx.coroutines.runBlocking {
                    com.aurastream.app.data.AuraApiClient.downloadEpisodeMedia(
                        streamUrl = "http://127.0.0.1:$port/video/ep1.mp4",
                        headers = emptyMap(),
                        targetDir = dlOutDir,
                        onProgress = { _, _, _, _ -> }
                    )
                }
            }
            server.close()
            assertTrue("Downloader must reject JSON array soft-error payloads", result.isFailure)
            assertFalse(File(dlOutDir, "episode.mp4").exists())
        } finally {
            tempDir.deleteRecursively()
        }
    }

    private class TestMemoryPrefs : SharedPreferences {
        private val map = linkedMapOf<String, Any?>()
        override fun getAll(): MutableMap<String, *> = map.toMutableMap()
        override fun getString(key: String?, defValue: String?): String? = (map[key] as? String) ?: defValue
        @Suppress("UNCHECKED_CAST")
        override fun getStringSet(key: String?, defValues: MutableSet<String>?): MutableSet<String>? =
            (map[key] as? Set<String>)?.toMutableSet() ?: defValues
        override fun getInt(key: String?, defValue: Int): Int = (map[key] as? Int) ?: defValue
        override fun getLong(key: String?, defValue: Long): Long = (map[key] as? Long) ?: defValue
        override fun getFloat(key: String?, defValue: Float): Float = (map[key] as? Float) ?: defValue
        override fun getBoolean(key: String?, defValue: Boolean): Boolean = (map[key] as? Boolean) ?: defValue
        override fun contains(key: String?): Boolean = map.containsKey(key)
        override fun edit(): SharedPreferences.Editor = object : SharedPreferences.Editor {
            private val pending = linkedMapOf<String, Any?>()
            private var cleared = false
            override fun putString(key: String?, value: String?) = apply { if (key != null) pending[key] = value }
            override fun putStringSet(key: String?, values: MutableSet<String>?) = apply {
                if (key != null) pending[key] = values?.toSet()
            }
            override fun putInt(key: String?, value: Int) = apply { if (key != null) pending[key] = value }
            override fun putLong(key: String?, value: Long) = apply { if (key != null) pending[key] = value }
            override fun putFloat(key: String?, value: Float) = apply { if (key != null) pending[key] = value }
            override fun putBoolean(key: String?, value: Boolean) = apply { if (key != null) pending[key] = value }
            override fun remove(key: String?) = apply { if (key != null) pending[key] = null }
            override fun clear() = apply { cleared = true }
            override fun commit(): Boolean { apply(); return true }
            override fun apply() {
                if (cleared) map.clear()
                pending.forEach { (k, v) -> if (v == null) map.remove(k) else map[k] = v }
            }
        }
        override fun registerOnSharedPreferenceChangeListener(listener: SharedPreferences.OnSharedPreferenceChangeListener?) {}
        override fun unregisterOnSharedPreferenceChangeListener(listener: SharedPreferences.OnSharedPreferenceChangeListener?) {}
    }

    private fun validTestMp4Bytes(): ByteArray = ByteArray(4096) { 0x11 }.apply {
        // Minimal MP4 ftyp header box so local playback verifier recognizes real media
        this[0] = 0x00; this[1] = 0x00; this[2] = 0x00; this[3] = 0x18
        this[4] = 'f'.code.toByte(); this[5] = 't'.code.toByte(); this[6] = 'y'.code.toByte(); this[7] = 'p'.code.toByte()
        this[8] = 'i'.code.toByte(); this[9] = 's'.code.toByte(); this[10] = 'o'.code.toByte(); this[11] = 'm'.code.toByte()
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun downloadQueueAutoRetriesTransientFailureAndRecovers() = runBlocking {
        Dispatchers.setMain(Dispatchers.Unconfined)
        val running = AtomicBoolean(true)
        val executor = Executors.newCachedThreadPool()
        val server = ServerSocket(0, 50, InetAddress.getByName("127.0.0.1"))
        val port = server.localPort
        val mediaHits = AtomicInteger(0)
        val mp4Bytes = validTestMp4Bytes()

        executor.submit {
            while (running.get()) {
                val sock = runCatching { server.accept() }.getOrNull() ?: break
                executor.submit {
                    sock.use { s ->
                        val reader = s.getInputStream().bufferedReader()
                        val reqLine = reader.readLine() ?: return@use
                        var contentLen = 0
                        while (true) {
                            val line = reader.readLine() ?: break
                            if (line.isEmpty()) break
                            if (line.startsWith("Content-Length:", ignoreCase = true)) {
                                contentLen = line.substringAfter(":").trim().toIntOrNull() ?: 0
                            }
                        }
                        if (contentLen > 0) {
                            val buf = CharArray(contentLen)
                            var r = 0
                            while (r < contentLen) {
                                val n = reader.read(buf, r, contentLen - r)
                                if (n < 0) break
                                r += n
                            }
                        }
                        val path = reqLine.split(" ").getOrNull(1).orEmpty()
                        val out = s.getOutputStream()
                        when {
                            path.startsWith("/api/edge/request") || path.startsWith("/api/playback/request") -> {
                                out.write(
                                    ("HTTP/1.1 404 Not Found\r\nContent-Length: 0\r\nConnection: close\r\n\r\n")
                                        .toByteArray(Charsets.US_ASCII)
                                )
                            }
                            path.startsWith("/api/videos/9101/episodes/1/playback") -> {
                                val json = """{"video_url":"http://127.0.0.1:$port/media/ep1.mp4"}""".toByteArray(Charsets.UTF_8)
                                out.write(
                                    ("HTTP/1.1 200 OK\r\nContent-Type: application/json\r\nContent-Length: ${json.size}\r\nConnection: close\r\n\r\n")
                                        .toByteArray(Charsets.US_ASCII)
                                )
                                out.write(json)
                            }
                            path.startsWith("/media/ep1.mp4") -> {
                                val hit = mediaHits.incrementAndGet()
                                if (hit == 1) {
                                    val msg = "Service Temporarily Unavailable".toByteArray(Charsets.UTF_8)
                                    out.write(
                                        ("HTTP/1.1 503 Service Unavailable\r\nContent-Length: ${msg.size}\r\nConnection: close\r\n\r\n")
                                            .toByteArray(Charsets.US_ASCII)
                                    )
                                    out.write(msg)
                                } else {
                                    out.write(
                                        ("HTTP/1.1 200 OK\r\nContent-Type: video/mp4\r\nContent-Length: ${mp4Bytes.size}\r\nConnection: close\r\n\r\n")
                                            .toByteArray(Charsets.US_ASCII)
                                    )
                                    out.write(mp4Bytes)
                                }
                            }
                            else -> {
                                val emptyJson = """{"items":[]}""".toByteArray(Charsets.UTF_8)
                                out.write(
                                    ("HTTP/1.1 200 OK\r\nContent-Type: application/json\r\nContent-Length: ${emptyJson.size}\r\nConnection: close\r\n\r\n")
                                        .toByteArray(Charsets.US_ASCII)
                                )
                                out.write(emptyJson)
                            }
                        }
                        out.flush()
                    }
                }
            }
        }

        val mediaRoot = Files.createTempDirectory("aura_retry_recover").toFile()
        val prefs = TestMemoryPrefs()
        val vmStore = ViewModelStore()
        try {
            AuraApiClient.setLine("http://127.0.0.1:$port", custom = true)
            val repo = AuraRepository(null, prefs, mediaDirOverride = mediaRoot, accountKey = "retry_recover")
            repo.saveVaultState(PersistedVaultState(customBaseLineUrl = "http://127.0.0.1:$port", autoLine = false))
            val vm = AuraViewModel(repo, null, "", AuthMode.GUEST, "Tester")
            vmStore.put("retry_vm", vm)

            val video = VideoCard(id = 9101, title = "Storm Recovery", cover = "", episodeCount = 2)
            vm.downloadEpisodeOffline(video, epNum = 1)

            val start = System.currentTimeMillis()
            while (System.currentTimeMillis() - start < 10_000L) {
                if (vm.uiState.value.offlineEpisodes.any { it.videoId == 9101 && it.epNum == 1 }) break
                delay(50)
            }
            val saved = vm.uiState.value.offlineEpisodes.firstOrNull { it.videoId == 9101 && it.epNum == 1 }
            assertNotNull("Transient HTTP 503 download must auto-retry and succeed", saved)
            assertTrue("Multiple attempts must have hit the server", mediaHits.get() >= 2)
            assertTrue("Active queue must clear after recovery", vm.uiState.value.activeDownloads.isEmpty())
            assertTrue("Verified offline key must be registered", vm.uiState.value.verifiedOfflineKeys.contains(9101 to 1))
        } finally {
            running.set(false)
            runCatching { server.close() }
            vmStore.clear()
            delay(150)
            executor.shutdownNow()
            Dispatchers.resetMain()
            mediaRoot.deleteRecursively()
        }
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun downloadQueueRetainsFailedItemWhenRetriesExhaustedAndSupportsManualRetry() = runBlocking {
        Dispatchers.setMain(Dispatchers.Unconfined)
        val running = AtomicBoolean(true)
        val executor = Executors.newCachedThreadPool()
        val server = ServerSocket(0, 50, InetAddress.getByName("127.0.0.1"))
        val port = server.localPort
        val serveValidMp4 = AtomicBoolean(false)
        val mp4Bytes = validTestMp4Bytes()

        executor.submit {
            while (running.get()) {
                val sock = runCatching { server.accept() }.getOrNull() ?: break
                executor.submit {
                    sock.use { s ->
                        val reader = s.getInputStream().bufferedReader()
                        val reqLine = reader.readLine() ?: return@use
                        var contentLen = 0
                        while (true) {
                            val line = reader.readLine() ?: break
                            if (line.isEmpty()) break
                            if (line.startsWith("Content-Length:", ignoreCase = true)) {
                                contentLen = line.substringAfter(":").trim().toIntOrNull() ?: 0
                            }
                        }
                        if (contentLen > 0) {
                            val buf = CharArray(contentLen)
                            var r = 0
                            while (r < contentLen) {
                                val n = reader.read(buf, r, contentLen - r)
                                if (n < 0) break
                                r += n
                            }
                        }
                        val path = reqLine.split(" ").getOrNull(1).orEmpty()
                        val out = s.getOutputStream()
                        when {
                            path.startsWith("/api/edge/request") || path.startsWith("/api/playback/request") -> {
                                out.write(
                                    ("HTTP/1.1 404 Not Found\r\nContent-Length: 0\r\nConnection: close\r\n\r\n")
                                        .toByteArray(Charsets.US_ASCII)
                                )
                            }
                            path.startsWith("/api/videos/9102/episodes/1/playback") -> {
                                val json = """{"video_url":"http://127.0.0.1:$port/media/ep_fail_recover.mp4"}""".toByteArray(Charsets.UTF_8)
                                out.write(
                                    ("HTTP/1.1 200 OK\r\nContent-Type: application/json\r\nContent-Length: ${json.size}\r\nConnection: close\r\n\r\n")
                                        .toByteArray(Charsets.US_ASCII)
                                )
                                out.write(json)
                            }
                            path.startsWith("/media/ep_fail_recover.mp4") -> {
                                if (serveValidMp4.get()) {
                                    out.write(
                                        ("HTTP/1.1 200 OK\r\nContent-Type: video/mp4\r\nContent-Length: ${mp4Bytes.size}\r\nConnection: close\r\n\r\n")
                                            .toByteArray(Charsets.US_ASCII)
                                    )
                                    out.write(mp4Bytes)
                                } else {
                                    // Corrupt HTML error page triggers CorruptOfflineDownloadException (1 quick auto-retry before Failed state)
                                    val bad = "<html><body>Error stream</body></html>${" ".repeat(1500)}".toByteArray(Charsets.UTF_8)
                                    out.write(
                                        ("HTTP/1.1 200 OK\r\nContent-Type: text/html\r\nContent-Length: ${bad.size}\r\nConnection: close\r\n\r\n")
                                            .toByteArray(Charsets.US_ASCII)
                                    )
                                    out.write(bad)
                                }
                            }
                            else -> {
                                val emptyJson = """{"items":[]}""".toByteArray(Charsets.UTF_8)
                                out.write(
                                    ("HTTP/1.1 200 OK\r\nContent-Type: application/json\r\nContent-Length: ${emptyJson.size}\r\nConnection: close\r\n\r\n")
                                        .toByteArray(Charsets.US_ASCII)
                                )
                                out.write(emptyJson)
                            }
                        }
                        out.flush()
                    }
                }
            }
        }

        val mediaRoot = Files.createTempDirectory("aura_failed_manual_retry").toFile()
        val prefs = TestMemoryPrefs()
        val vmStore = ViewModelStore()
        try {
            AuraApiClient.setLine("http://127.0.0.1:$port", custom = true)
            val repo = AuraRepository(null, prefs, mediaDirOverride = mediaRoot, accountKey = "failed_retry")
            repo.saveVaultState(PersistedVaultState(customBaseLineUrl = "http://127.0.0.1:$port", autoLine = false))
            val vm = AuraViewModel(repo, null, "", AuthMode.GUEST, "Tester")
            vmStore.put("failed_retry_vm", vm)

            val video = VideoCard(id = 9102, title = "Retryable Show", cover = "", episodeCount = 1)
            vm.downloadEpisodeOffline(video, epNum = 1)

            val failWaitStart = System.currentTimeMillis()
            while (System.currentTimeMillis() - failWaitStart < 10_000L) {
                if (vm.uiState.value.activeDownloads["9102:1"]?.failedReason != null) break
                delay(50)
            }
            val failedItem = vm.uiState.value.activeDownloads["9102:1"]
            assertNotNull("Failed download must remain in activeDownloads for manual Retry", failedItem)
            assertNotNull("failedReason must be recorded on failed download", failedItem?.failedReason)
            assertFalse("Failed download must not masquerade as user-paused", failedItem?.paused ?: true)

            serveValidMp4.set(true)
            vm.retryDownload("9102:1")

            val recoverWaitStart = System.currentTimeMillis()
            while (System.currentTimeMillis() - recoverWaitStart < 8_000L) {
                if (vm.uiState.value.offlineEpisodes.any { it.videoId == 9102 && it.epNum == 1 }) break
                delay(50)
            }
            assertNotNull(
                "Manual Retry must recover the failed download once stream succeeds",
                vm.uiState.value.offlineEpisodes.firstOrNull { it.videoId == 9102 && it.epNum == 1 }
            )
            assertTrue("Active queue must clear after manual retry completion", vm.uiState.value.activeDownloads.isEmpty())
        } finally {
            running.set(false)
            runCatching { server.close() }
            vmStore.clear()
            delay(150)
            executor.shutdownNow()
            Dispatchers.resetMain()
            mediaRoot.deleteRecursively()
        }
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun pendingDownloadsAutoResumeNonUserPausedAndRespectUserPausedOnStartup() = runBlocking {
        Dispatchers.setMain(Dispatchers.Unconfined)
        val running = AtomicBoolean(true)
        val executor = Executors.newCachedThreadPool()
        val server = ServerSocket(0, 50, InetAddress.getByName("127.0.0.1"))
        val port = server.localPort
        val mp4Bytes = validTestMp4Bytes()

        executor.submit {
            while (running.get()) {
                val sock = runCatching { server.accept() }.getOrNull() ?: break
                executor.submit {
                    sock.use { s ->
                        val reader = s.getInputStream().bufferedReader()
                        val reqLine = reader.readLine() ?: return@use
                        var contentLen = 0
                        while (true) {
                            val line = reader.readLine() ?: break
                            if (line.isEmpty()) break
                            if (line.startsWith("Content-Length:", ignoreCase = true)) {
                                contentLen = line.substringAfter(":").trim().toIntOrNull() ?: 0
                            }
                        }
                        if (contentLen > 0) {
                            val buf = CharArray(contentLen)
                            var r = 0
                            while (r < contentLen) {
                                val n = reader.read(buf, r, contentLen - r)
                                if (n < 0) break
                                r += n
                            }
                        }
                        val path = reqLine.split(" ").getOrNull(1).orEmpty()
                        val out = s.getOutputStream()
                        when {
                            path.startsWith("/api/edge/request") || path.startsWith("/api/playback/request") -> {
                                out.write(
                                    ("HTTP/1.1 404 Not Found\r\nContent-Length: 0\r\nConnection: close\r\n\r\n")
                                        .toByteArray(Charsets.US_ASCII)
                                )
                            }
                            path.startsWith("/api/videos/9201/episodes/1/playback") -> {
                                val json = """{"video_url":"http://127.0.0.1:$port/media/resume_ep1.mp4"}""".toByteArray(Charsets.UTF_8)
                                out.write(
                                    ("HTTP/1.1 200 OK\r\nContent-Type: application/json\r\nContent-Length: ${json.size}\r\nConnection: close\r\n\r\n")
                                        .toByteArray(Charsets.US_ASCII)
                                )
                                out.write(json)
                            }
                            path.startsWith("/media/resume_ep1.mp4") -> {
                                out.write(
                                    ("HTTP/1.1 200 OK\r\nContent-Type: video/mp4\r\nContent-Length: ${mp4Bytes.size}\r\nConnection: close\r\n\r\n")
                                        .toByteArray(Charsets.US_ASCII)
                                )
                                out.write(mp4Bytes)
                            }
                            else -> {
                                val emptyJson = """{"items":[]}""".toByteArray(Charsets.UTF_8)
                                out.write(
                                    ("HTTP/1.1 200 OK\r\nContent-Type: application/json\r\nContent-Length: ${emptyJson.size}\r\nConnection: close\r\n\r\n")
                                        .toByteArray(Charsets.US_ASCII)
                                )
                                out.write(emptyJson)
                            }
                        }
                        out.flush()
                    }
                }
            }
        }

        val mediaRoot = Files.createTempDirectory("aura_startup_resume").toFile()
        val prefs = TestMemoryPrefs()
        val vmStore = ViewModelStore()
        try {
            AuraApiClient.setLine("http://127.0.0.1:$port", custom = true)
            val repo = AuraRepository(null, prefs, mediaDirOverride = mediaRoot, accountKey = "startup_resume")
            repo.saveVaultState(
                PersistedVaultState(
                    customBaseLineUrl = "http://127.0.0.1:$port",
                    autoLine = false,
                    pendingDownloads = listOf(
                        PendingDownloadTask(videoId = 9201, epNum = 1, title = "AutoResume", cover = "", paused = false, userPaused = false),
                        PendingDownloadTask(videoId = 9202, epNum = 1, title = "UserPaused", cover = "", paused = true, userPaused = true),
                        PendingDownloadTask(videoId = 9203, epNum = 1, title = "FailedItem", cover = "", paused = false, userPaused = false, failedReason = "Timeout")
                    )
                )
            )

            val vm = AuraViewModel(repo, null, "", AuthMode.GUEST, "Tester")
            vmStore.put("startup_vm", vm)

            val start = System.currentTimeMillis()
            while (System.currentTimeMillis() - start < 8_000L) {
                if (vm.uiState.value.offlineEpisodes.any { it.videoId == 9201 && it.epNum == 1 }) break
                delay(50)
            }

            assertNotNull(
                "Interrupted non-user-paused task must auto-resume on startup",
                vm.uiState.value.offlineEpisodes.firstOrNull { it.videoId == 9201 && it.epNum == 1 }
            )
            val userPausedItem = vm.uiState.value.activeDownloads["9202:1"]
            assertNotNull("Explicit user-paused task must remain in active queue", userPausedItem)
            assertTrue("Explicit user-paused task must remain paused on startup", userPausedItem?.paused == true)

            val failedItem = vm.uiState.value.activeDownloads["9203:1"]
            assertNotNull("Previously failed task must remain retryable in active queue", failedItem)
            assertEquals("Timeout", failedItem?.failedReason)
            assertFalse("Failed task must not be marked paused", failedItem?.paused ?: true)
            assertFalse("Queue must not be globally paused while an active task exists", vm.uiState.value.isDownloadQueuePaused)
        } finally {
            running.set(false)
            runCatching { server.close() }
            vmStore.clear()
            delay(150)
            executor.shutdownNow()
            Dispatchers.resetMain()
            mediaRoot.deleteRecursively()
        }
    }

    @Test
    fun downloadForegroundServiceShowsRetryOnFailedAndReleasesLocksWhenWaiting() {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        val notifMgr = ctx.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        try {
            val failedItem = ActiveDownload(
                key = "7001:1",
                videoId = 7001,
                epNum = 1,
                title = "Skyline - EP 1",
                cover = "",
                progressPercent = 40,
                speedBytesPerSec = 0L,
                totalBytes = 10_000L,
                downloadedBytes = 4_000L,
                paused = false,
                waitingReason = "Failed · Tap Retry",
                failedReason = "HTTP 503"
            )
            DownloadForegroundService.sync(ctx, mapOf(failedItem.key to failedItem))
            val notifications = Shadows.shadowOf(notifMgr).allNotifications
            assertTrue("Notification should be posted for failed queue item", notifications.isNotEmpty())
            val notif = notifications.last()
            val actionTitles = notif.actions?.mapNotNull { it.title?.toString() }.orEmpty()
            assertTrue("Failed notification must expose Retry action, found: $actionTitles", actionTitles.contains("Retry"))
            assertFalse(
                "Failed notification should be swipeable/non-ongoing",
                (notif.flags and Notification.FLAG_ONGOING_EVENT) != 0
            )

            // Verify WakeLock acquisition when transferring vs release when waiting for internet
            val activeIntent = Intent(ctx, DownloadForegroundService::class.java).apply {
                action = "com.aurastream.app.action.DOWNLOAD_UPDATE"
                putExtra("extra_title", "Skyline - EP 1")
                putExtra("extra_progress", 50)
                putExtra("extra_active_count", 1)
                putExtra("extra_paused", false)
                putExtra("extra_failed", false)
                putExtra("extra_hold_locks", true)
            }
            val controller = Robolectric.buildService(DownloadForegroundService::class.java, activeIntent).create()
            controller.startCommand(0, 1)
            val wifiMgr = ctx.getSystemService(Context.WIFI_SERVICE) as WifiManager
            val wakeLockAfterActive = ShadowPowerManager.getLatestWakeLock()
            assertNotNull(wakeLockAfterActive)
            assertTrue("WakeLock should be held during active transfer", wakeLockAfterActive.isHeld)

            val waitingIntent = Intent(ctx, DownloadForegroundService::class.java).apply {
                action = "com.aurastream.app.action.DOWNLOAD_UPDATE"
                putExtra("extra_title", "Skyline - EP 1")
                putExtra("extra_progress", 50)
                putExtra("extra_active_count", 1)
                putExtra("extra_paused", false)
                putExtra("extra_waiting_reason", "Waiting for internet")
                putExtra("extra_failed", false)
                putExtra("extra_hold_locks", false)
            }
            Robolectric.buildService(DownloadForegroundService::class.java, waitingIntent)
            // Send waiting intent through existing service instance to verify lock release
            controller.get().onStartCommand(waitingIntent, 0, 2)
            assertFalse(
                "WakeLock must be released immediately while waiting for internet",
                wakeLockAfterActive.isHeld
            )
            assertNotNull(wifiMgr)
        } finally {
            DownloadForegroundService.sync(ctx, emptyMap())
        }
    }

    @Test
    fun parallelRangeDownloadReassemblesLargeMp4AndFallsBackCleanlyWhen206Unsupported() = runBlocking {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        val tempRoot = File(ctx.cacheDir, "test_parallel_range_dl").apply {
            deleteRecursively()
            mkdirs()
        }
        val payloadSize = 4 * 1024 * 1024 + 123_457 // > 4 MB threshold for multi-connection mode
        val payload = ByteArray(payloadSize) { idx -> ((idx * 31 + 7) and 0xFF).toByte() }.apply {
            this[0] = 0x00; this[1] = 0x00; this[2] = 0x00; this[3] = 0x18
            this[4] = 'f'.code.toByte(); this[5] = 't'.code.toByte(); this[6] = 'y'.code.toByte(); this[7] = 'p'.code.toByte()
            this[8] = 'i'.code.toByte(); this[9] = 's'.code.toByte(); this[10] = 'o'.code.toByte(); this[11] = 'm'.code.toByte()
        }

        val executor = Executors.newCachedThreadPool()
        val running = AtomicBoolean(true)
        val allowRange = AtomicBoolean(true)
        val range206Count = AtomicInteger(0)
        val server = ServerSocket(0, 50, InetAddress.getByName("127.0.0.1"))
        val port = server.localPort

        executor.submit {
            while (running.get()) {
                val sock = runCatching { server.accept() }.getOrNull() ?: break
                executor.submit {
                    runCatching {
                        sock.use { s ->
                            val reader = s.getInputStream().bufferedReader()
                            reader.readLine() ?: return@use
                            var rangeHeader: String? = null
                            while (true) {
                                val line = reader.readLine() ?: break
                                if (line.isEmpty()) break
                                if (line.startsWith("Range:", ignoreCase = true)) {
                                    rangeHeader = line.substringAfter(":").trim()
                                }
                            }
                            val out = s.getOutputStream()
                            val parsedRange = if (allowRange.get() && rangeHeader?.startsWith("bytes=") == true) {
                                val parts = rangeHeader!!.removePrefix("bytes=").split("-")
                                val start = parts.getOrNull(0)?.toIntOrNull() ?: 0
                                val end = parts.getOrNull(1)?.toIntOrNull() ?: (payloadSize - 1)
                                if (start in 0 until payloadSize && end >= start && end < payloadSize) start to end else null
                            } else {
                                null
                            }
                            if (parsedRange != null) {
                                range206Count.incrementAndGet()
                                val len = parsedRange.second - parsedRange.first + 1
                                val hdr = (
                                    "HTTP/1.1 206 Partial Content\r\n" +
                                        "Content-Type: video/mp4\r\n" +
                                        "Accept-Ranges: bytes\r\n" +
                                        "Content-Range: bytes ${parsedRange.first}-${parsedRange.second}/$payloadSize\r\n" +
                                        "Content-Length: $len\r\n" +
                                        "Connection: close\r\n\r\n"
                                    ).toByteArray(Charsets.US_ASCII)
                                out.write(hdr)
                                out.write(payload, parsedRange.first, len)
                            } else {
                                val hdr = (
                                    "HTTP/1.1 200 OK\r\n" +
                                        "Content-Type: video/mp4\r\n" +
                                        "Content-Length: $payloadSize\r\n" +
                                        "Connection: close\r\n\r\n"
                                    ).toByteArray(Charsets.US_ASCII)
                                out.write(hdr)
                                out.write(payload)
                            }
                            out.flush()
                        }
                    }
                }
            }
        }

        val prevTurbo = AuraApiClient.wifiTurboMode
        try {
            AuraApiClient.setWifiTurboEnabled(true)

            // 1. Range-capable CDN: uses parallel 206 chunks and assembles byte-identical MP4
            val turboDir = File(tempRoot, "parallel_206").apply { mkdirs() }
            val (file206, bytes206) = AuraApiClient.downloadEpisodeMedia(
                streamUrl = "http://127.0.0.1:$port/video/parallel.mp4",
                headers = emptyMap(),
                targetDir = turboDir,
                onProgress = { _, _, _, _ -> }
            )
            assertEquals(payloadSize.toLong(), bytes206)
            assertEquals(payloadSize.toLong(), file206.length())
            assertTrue("Expected probe + parallel 206 requests", range206Count.get() >= 3)
            assertTrue("Assembled MP4 must match source bytes exactly", file206.readBytes().contentEquals(payload))
            assertTrue(AuraRepository.isOfflineMediaPlayable("file://${file206.absolutePath}"))

            // 2. Non-206 server: cleanly falls back to single-stream 200 download
            allowRange.set(false)
            val fallbackDir = File(tempRoot, "fallback_200").apply { mkdirs() }
            val (file200, bytes200) = AuraApiClient.downloadEpisodeMedia(
                streamUrl = "http://127.0.0.1:$port/video/single.mp4",
                headers = emptyMap(),
                targetDir = fallbackDir,
                onProgress = { _, _, _, _ -> }
            )
            assertEquals(payloadSize.toLong(), bytes200)
            assertTrue(file200.readBytes().contentEquals(payload))
        } finally {
            AuraApiClient.setWifiTurboEnabled(prevTurbo)
            running.set(false)
            runCatching { server.close() }
            executor.shutdownNow()
            tempRoot.deleteRecursively()
        }
    }

    @Test
    fun wifiTurboModePersistsControlsLockAndReadsMetrics() {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        val repo = AuraRepository(ctx, accountKey = "wifi_turbo_mode_test")
        repo.saveVaultState(PersistedVaultState(wifiTurboMode = true))

        val vm = AuraViewModel(repo)
        assertTrue(vm.uiState.value.wifiTurboMode)
        assertTrue(AuraApiClient.wifiTurboMode)

        com.aurastream.app.data.WifiTurboController.setPlaybackTurboActive(ctx, true)
        vm.refreshWifiLinkMetrics()
        assertNotNull(vm.uiState.value.wifiMetrics.transportLabel)

        vm.setWifiTurboMode(false)
        assertFalse(vm.uiState.value.wifiTurboMode)
        assertFalse(AuraApiClient.wifiTurboMode)
        assertFalse(com.aurastream.app.data.WifiTurboController.isPlaybackTurboHeld())

        vm.setWifiTurboMode(true)
        assertTrue(vm.uiState.value.wifiTurboMode)
        assertTrue(AuraApiClient.wifiTurboMode)
        com.aurastream.app.data.WifiTurboController.release()
    }

    @Test
    fun aesImageDecryptorDoesNotPoisonSharedFetchWhenFirstWaiterCancels() {
        runBlocking {
            com.aurastream.app.data.AesImageDecryptor.clearCache()
            val png1x1 = byteArrayOf(
                0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A,
                0x00, 0x00, 0x00, 0x0D, 0x49, 0x48, 0x44, 0x52,
                0x00, 0x00, 0x00, 0x01, 0x00, 0x00, 0x00, 0x01,
                0x08, 0x06, 0x00, 0x00, 0x00, 0x1F, 0x15, 0xC4.toByte(),
                0x89.toByte(), 0x00, 0x00, 0x00, 0x0A, 0x49, 0x44, 0x41,
                0x54, 0x78, 0x9C.toByte(), 0x63, 0x00, 0x01, 0x00, 0x00,
                0x05, 0x00, 0x01, 0x0D, 0x0A, 0x2D, 0xB4.toByte(), 0x00,
                0x00, 0x00, 0x00, 0x49, 0x45, 0x4E, 0x44, 0xAE.toByte(),
                0x42, 0x60, 0x82.toByte()
            )
            val server = ServerSocket(0, 50, InetAddress.getByName("127.0.0.1"))
            val port = server.localPort
            val running = AtomicBoolean(true)
            val hits = AtomicInteger(0)
            val executor = Executors.newCachedThreadPool()

            executor.submit {
                while (running.get()) {
                    val sock = runCatching { server.accept() }.getOrNull() ?: break
                    executor.submit {
                        runCatching {
                            sock.use { s ->
                                val reader = s.getInputStream().bufferedReader()
                                while (true) {
                                    val line = reader.readLine() ?: break
                                    if (line.isEmpty()) break
                                }
                                hits.incrementAndGet()
                                Thread.sleep(350)
                                val out = s.getOutputStream()
                                val hdr = (
                                    "HTTP/1.1 200 OK\r\n" +
                                        "Content-Type: image/png\r\n" +
                                        "Content-Length: ${png1x1.size}\r\n" +
                                        "Connection: close\r\n\r\n"
                                    ).toByteArray(Charsets.US_ASCII)
                                out.write(hdr)
                                out.write(png1x1)
                                out.flush()
                            }
                        }
                    }
                }
            }

            try {
                val coverUrl = "http://127.0.0.1:$port/poster_shared_cancel_test.png"
                val firstCaller = launch(Dispatchers.IO) {
                    com.aurastream.app.data.AesImageDecryptor.fetchAndDecodeBitmap(coverUrl)
                }
                val secondCaller = async(Dispatchers.IO) {
                    com.aurastream.app.data.AesImageDecryptor.fetchAndDecodeBitmap(coverUrl)
                }
                delay(80)
                firstCaller.cancel()
                val secondBitmap = secondCaller.await()
                assertNotNull("Second card awaiting same cover URL must still receive decoded bitmap", secondBitmap)
                assertEquals("Shared in-flight request should execute upstream fetch once", 1, hits.get())
            } finally {
                running.set(false)
                runCatching { server.close() }
                executor.shutdownNow()
                com.aurastream.app.data.AesImageDecryptor.clearCache()
            }
        }
    }

    @Test
    fun appUpdaterResumesPartialApkDownloadAcrossSeparateCalls() {
        runBlocking {
            val ctx = ApplicationProvider.getApplicationContext<Context>()
            val totalSize = 1_100_000
            val apkBytes = ByteArray(totalSize) { idx -> ((idx * 17 + 3) and 0xFF).toByte() }.apply {
                this[0] = 0x50; this[1] = 0x4B; this[2] = 0x03; this[3] = 0x04
            }
            val firstCut = 400_000

            val server = ServerSocket(0, 50, InetAddress.getByName("127.0.0.1"))
            val port = server.localPort
            val running = AtomicBoolean(true)
            val allowFullResume = AtomicBoolean(false)
            val observedRangeHeader = AtomicBoolean(false)
            val executor = Executors.newCachedThreadPool()

            executor.submit {
                while (running.get()) {
                    val sock = runCatching { server.accept() }.getOrNull() ?: break
                    executor.submit {
                        runCatching {
                            sock.use { s ->
                                val reader = s.getInputStream().bufferedReader()
                                reader.readLine() ?: return@use
                                var rangeHeader: String? = null
                                while (true) {
                                    val line = reader.readLine() ?: break
                                    if (line.isEmpty()) break
                                    if (line.startsWith("Range:", ignoreCase = true)) {
                                        rangeHeader = line.substringAfter(":").trim()
                                    }
                                }
                                val out = s.getOutputStream()
                                if (!allowFullResume.get()) {
                                    // Phase 1: abort cleanly after writing first chunk and fail follow-up internal retries
                                    if (rangeHeader == null) {
                                        val hdr = (
                                            "HTTP/1.1 200 OK\r\n" +
                                                "Content-Type: application/vnd.android.package-archive\r\n" +
                                                "Content-Length: $totalSize\r\n" +
                                                "Accept-Ranges: bytes\r\n" +
                                                "Connection: close\r\n\r\n"
                                            ).toByteArray(Charsets.US_ASCII)
                                        out.write(hdr)
                                        out.write(apkBytes, 0, firstCut)
                                        out.flush()
                                    } else {
                                        out.write(
                                            "HTTP/1.1 503 Service Unavailable\r\nContent-Length: 0\r\nConnection: close\r\n\r\n"
                                                .toByteArray(Charsets.US_ASCII)
                                        )
                                        out.flush()
                                    }
                                } else {
                                    val start = rangeHeader?.removePrefix("bytes=")?.substringBefore("-")?.toIntOrNull() ?: 0
                                    if (start > 0) observedRangeHeader.set(true)
                                    val slice = apkBytes.copyOfRange(start, totalSize)
                                    val hdr = (
                                        "HTTP/1.1 206 Partial Content\r\n" +
                                            "Content-Type: application/vnd.android.package-archive\r\n" +
                                            "Content-Range: bytes $start-${totalSize - 1}/$totalSize\r\n" +
                                            "Content-Length: ${slice.size}\r\n" +
                                            "Connection: close\r\n\r\n"
                                        ).toByteArray(Charsets.US_ASCII)
                                    out.write(hdr)
                                    out.write(slice)
                                    out.flush()
                                }
                            }
                        }
                    }
                }
            }

            val update = com.aurastream.app.data.AppUpdateInfo(
                versionName = "0.1.99",
                tagName = "v0.1.99",
                title = "AuraStream v0.1.99",
                releaseNotes = "Resume test",
                downloadUrl = "http://127.0.0.1:$port/AuraStream_resume_test.apk",
                assetName = "AuraStream_resume_test.apk",
                sizeBytes = totalSize.toLong(),
                publishedAt = "2026-11-30T00:00:00Z",
                htmlUrl = AppUpdater.GITHUB_RELEASES_PAGE
            )
            try {
                val firstAttempt = AppUpdater.downloadApk(ctx, update) { _, _, _ -> }
                assertTrue("First interrupted attempt should return failure while preserving .part", firstAttempt.isFailure)
                val partFile = File(AppUpdater.updateCacheDir(ctx), "${update.assetName}.part")
                assertTrue("Partial .apk.part must be preserved on network error", partFile.exists() && partFile.length() == firstCut.toLong())

                allowFullResume.set(true)
                val secondAttempt = AppUpdater.downloadApk(ctx, update) { _, _, _ -> }
                assertTrue("Second attempt should resume and complete APK download", secondAttempt.isSuccess)
                assertTrue("Second attempt must send Range header from preserved .part", observedRangeHeader.get())
                val finalApk = secondAttempt.getOrThrow()
                assertTrue("Resumed APK must match source bytes identically", finalApk.readBytes().contentEquals(apkBytes))
                finalApk.delete()
            } finally {
                running.set(false)
                runCatching { server.close() }
                executor.shutdownNow()
            }
        }
    }

    @Test
    fun channelPagination_strictlyAppendsNewPagesAtBottom() = runBlocking {
        val ctx = ApplicationProvider.getApplicationContext<android.content.Context>()
        val server = ServerSocket(0, 50, java.net.InetAddress.getByName("127.0.0.1"))
        val port = server.localPort
        val running = AtomicBoolean(true)
        val executor = Executors.newCachedThreadPool()
        val mediaRoot = Files.createTempDirectory("channel_append_robo").toFile()
        val vmStore = androidx.lifecycle.ViewModelStore()

        executor.submit {
            while (running.get()) {
                val socket = runCatching { server.accept() }.getOrNull() ?: break
                executor.submit {
                    socket.use { s ->
                        val reader = s.getInputStream().bufferedReader()
                        val reqLine = reader.readLine() ?: return@use
                        val rawPath = reqLine.split(" ").getOrNull(1) ?: "/"
                        while (true) {
                            val h = reader.readLine() ?: break
                            if (h.isEmpty()) break
                        }
                        val status = if (rawPath.startsWith("/api/edge/request") || rawPath.startsWith("/api/playback/request")) {
                            "404 Not Found"
                        } else {
                            "200 OK"
                        }
                        val body = when {
                            rawPath.contains("/api/videos/category/ai-duanju") && rawPath.contains("page=1") -> {
                                val arr = (1..8).joinToString(",") { i ->
                                    """{"id":${100 + i},"title":"Page1_$i","cover":"","cate":"ai-duanju","episode_count":4,"hot":${500 - i * 10},"score":7.5,"tags":["Drama","Drama"]}"""
                                }
                                """{"items":[$arr]}"""
                            }
                            rawPath.contains("/api/videos/category/ai-duanju") && rawPath.contains("page=2") -> {
                                // Page 2 has MUCH HIGHER hot/score values — must still append BELOW Page 1!
                                val arr = (1..8).joinToString(",") { i ->
                                    """{"id":${200 + i},"title":"Page2_$i","cover":"","cate":"ai-duanju","episode_count":12,"hot":${9999 - i},"score":9.8,"tags":["Urban"]}"""
                                }
                                """{"items":[$arr]}"""
                            }
                            else -> """{"items":[]}"""
                        }
                        val bytes = if (status.startsWith("200")) body.toByteArray(Charsets.UTF_8) else ByteArray(0)
                        val resp = "HTTP/1.1 $status\r\nContent-Type: application/json\r\nContent-Length: ${bytes.size}\r\nConnection: close\r\n\r\n"
                        s.getOutputStream().write(resp.toByteArray(Charsets.UTF_8))
                        s.getOutputStream().write(bytes)
                        s.getOutputStream().flush()
                    }
                }
            }
        }

        suspend fun awaitUntil(timeoutMs: Long = 5000L, predicate: () -> Boolean) {
            val start = System.currentTimeMillis()
            while (!predicate() && System.currentTimeMillis() - start < timeoutMs) {
                org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()
                delay(25)
            }
            org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()
            assertTrue("Timed out waiting for channel pagination state", predicate())
        }

        val prevLine = AuraApiClient.currentBase
        try {
            AuraApiClient.setLine("http://127.0.0.1:$port", custom = true)
            AuraApiClient.clearApiCache()
            val prefs = ctx.getSharedPreferences("channel_append_robo_prefs", android.content.Context.MODE_PRIVATE)
            prefs.edit().clear().commit()
            val repo = AuraRepository(null, prefs, mediaDirOverride = mediaRoot, accountKey = "append_robo")
            repo.saveVaultState(com.aurastream.app.data.PersistedVaultState(customBaseLineUrl = "http://127.0.0.1:$port"))
            val vm = com.aurastream.app.ui.AuraViewModel(
                repository = repo,
                cloudRepository = null,
                currentUserId = "",
                authMode = com.aurastream.app.data.AuthMode.GUEST,
                accountDisplayName = "Tester"
            )
            vmStore.put("append_robo_vm", vm)

            vm.loadChannelVideos("ai-duanju", sort = "hot", forceRefresh = true)
            awaitUntil {
                !vm.uiState.value.isLoadingChannel &&
                    vm.uiState.value.channelVideos["ai-duanju"]?.size == 8
            }
            assertEquals((101..108).toList(), vm.uiState.value.channelVideos["ai-duanju"].orEmpty().map { it.id })

            vm.loadMoreChannelVideos("ai-duanju", sort = "hot")
            awaitUntil {
                !vm.uiState.value.isLoadingMoreChannel &&
                    vm.uiState.value.channelVideos["ai-duanju"]?.size == 16
            }
            val combinedIds = vm.uiState.value.channelVideos["ai-duanju"].orEmpty().map { it.id }
            // Page 1 IDs MUST stay at indices 0..7; Page 2 IDs MUST append strictly at indices 8..15 (never upside!)
            assertEquals((101..108).toList() + (201..208).toList(), combinedIds)
            assertEquals("hot", vm.uiState.value.channelSortByCate["ai-duanju"])
            assertEquals(2, vm.uiState.value.channelPageByCate["ai-duanju"])
        } finally {
            AuraApiClient.setLine(prevLine, custom = false)
            AuraApiClient.clearApiCache()
            running.set(false)
            runCatching { server.close() }
            executor.shutdownNow()
            vmStore.clear()
            delay(150)
            mediaRoot.deleteRecursively()
        }
    }
}


