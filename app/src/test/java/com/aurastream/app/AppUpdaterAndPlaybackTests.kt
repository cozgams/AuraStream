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
import com.aurastream.app.data.DramaTranslator
import com.aurastream.app.data.OfflineEpisode
import com.aurastream.app.data.OfflineSubtitleGenerator
import com.aurastream.app.data.PendingDownloadTask
import com.aurastream.app.data.PersistedVaultState
import com.aurastream.app.data.PlayInfo
import com.aurastream.app.data.SubtitleCue
import com.aurastream.app.data.TranslationBatchDelta
import com.aurastream.app.data.VideoCard
import com.aurastream.app.data.WatchProgress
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

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun parallelDownloadSchedulerRunsStrictlyTwoAtOnceAndCompletesDramaSessionFirst() = runBlocking {
        Dispatchers.setMain(Dispatchers.Unconfined)
        val running = AtomicBoolean(true)
        val executor = Executors.newCachedThreadPool()
        val server = ServerSocket(0, 64, InetAddress.getByName("127.0.0.1"))
        val port = server.localPort
        val mp4Bytes = validTestMp4Bytes()
        val activeMediaTransfers = AtomicInteger(0)
        val maxConcurrentObserved = AtomicInteger(0)
        val completionOrder = java.util.Collections.synchronizedList(mutableListOf<String>())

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
                            path.contains("/api/videos/") && path.contains("/episodes/") && path.contains("/playback") -> {
                                val vid = path.substringAfter("/api/videos/").substringBefore("/").toIntOrNull() ?: 0
                                val ep = path.substringAfter("/episodes/").substringBefore("/").toIntOrNull() ?: 1
                                val json = """{"video_url":"http://127.0.0.1:$port/media/${vid}_${ep}.mp4"}""".toByteArray(Charsets.UTF_8)
                                out.write(
                                    ("HTTP/1.1 200 OK\r\nContent-Type: application/json\r\nContent-Length: ${json.size}\r\nConnection: close\r\n\r\n")
                                        .toByteArray(Charsets.US_ASCII)
                                )
                                out.write(json)
                            }
                            path.startsWith("/media/") -> {
                                val nowActive = activeMediaTransfers.incrementAndGet()
                                while (true) {
                                    val prev = maxConcurrentObserved.get()
                                    if (nowActive <= prev || maxConcurrentObserved.compareAndSet(prev, nowActive)) break
                                }
                                try {
                                    Thread.sleep(240)
                                    val tag = path.removePrefix("/media/").substringBefore(".mp4")
                                    completionOrder.add(tag)
                                    out.write(
                                        ("HTTP/1.1 200 OK\r\nContent-Type: video/mp4\r\nContent-Length: ${mp4Bytes.size}\r\nConnection: close\r\n\r\n")
                                            .toByteArray(Charsets.US_ASCII)
                                    )
                                    out.write(mp4Bytes)
                                } finally {
                                    activeMediaTransfers.decrementAndGet()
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

        val mediaRoot = Files.createTempDirectory("aura_parallel_two").toFile()
        val prefs = TestMemoryPrefs()
        val vmStore = ViewModelStore()
        val prevLine = AuraApiClient.currentBase
        try {
            AuraApiClient.setLine("http://127.0.0.1:$port", custom = true)
            AuraApiClient.clearApiCache()
            val repo = AuraRepository(null, prefs, mediaDirOverride = mediaRoot, accountKey = "parallel_two")
            repo.saveVaultState(PersistedVaultState(customBaseLineUrl = "http://127.0.0.1:$port", autoLine = false))
            val vm = AuraViewModel(repo, null, "", AuthMode.GUEST, "Tester")
            vmStore.put("parallel_two_vm", vm)

            val drama1 = VideoCard(id = 9201, title = "Session Drama One", cover = "", episodeCount = 3)
            val drama2 = VideoCard(id = 9202, title = "Session Drama Two", cover = "", episodeCount = 3)
            vm.batchDownloadEpisodes(drama1, listOf(1, 2, 3))
            vm.batchDownloadEpisodes(drama2, listOf(1, 2, 3))

            val start = System.currentTimeMillis()
            while (System.currentTimeMillis() - start < 12_000L) {
                if (vm.uiState.value.offlineEpisodes.size >= 6 && vm.uiState.value.activeDownloads.isEmpty()) break
                delay(40)
            }

            assertEquals("All 6 episodes should finish downloading", 6, vm.uiState.value.offlineEpisodes.size)
            assertTrue("Queue should be empty once done", vm.uiState.value.activeDownloads.isEmpty())
            assertEquals("Parallel scheduler must run 2 episodes at once and never exceed 2", 2, maxConcurrentObserved.get())
            assertEquals(
                "Drama 1 must complete its 3-episode session before Drama 2 starts finishing",
                listOf("9201", "9201", "9201"),
                completionOrder.take(3).map { it.substringBefore("_") }
            )
        } finally {
            AuraApiClient.setLine(prevLine, custom = false)
            AuraApiClient.clearApiCache()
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
    fun togglePauseOnQueuedItemAndActiveItemPromotesNextWorkerCleanly() = runBlocking {
        Dispatchers.setMain(Dispatchers.Unconfined)
        val running = AtomicBoolean(true)
        val executor = Executors.newCachedThreadPool()
        val server = ServerSocket(0, 64, InetAddress.getByName("127.0.0.1"))
        val port = server.localPort
        val mp4Bytes = validTestMp4Bytes()
        val holdEp1Gate = java.util.concurrent.CountDownLatch(1)

        executor.submit {
            while (running.get()) {
                val sock = runCatching { server.accept() }.getOrNull() ?: break
                executor.submit {
                    sock.use { s ->
                        val reader = s.getInputStream().bufferedReader()
                        val reqLine = reader.readLine() ?: return@use
                        while (true) {
                            val line = reader.readLine() ?: break
                            if (line.isEmpty()) break
                        }
                        val path = reqLine.split(" ").getOrNull(1).orEmpty()
                        val out = s.getOutputStream()
                        when {
                            path.startsWith("/api/edge/request") || path.startsWith("/api/playback/request") -> {
                                out.write(("HTTP/1.1 404 Not Found\r\nContent-Length: 0\r\nConnection: close\r\n\r\n").toByteArray(Charsets.US_ASCII))
                            }
                            path.contains("/api/videos/9301/episodes/") && path.contains("/playback") -> {
                                val ep = path.substringAfter("/episodes/").substringBefore("/").toIntOrNull() ?: 1
                                val json = """{"video_url":"http://127.0.0.1:$port/media/9301_${ep}.mp4"}""".toByteArray(Charsets.UTF_8)
                                out.write(("HTTP/1.1 200 OK\r\nContent-Type: application/json\r\nContent-Length: ${json.size}\r\nConnection: close\r\n\r\n").toByteArray(Charsets.US_ASCII))
                                out.write(json)
                            }
                            path.startsWith("/media/9301_1.mp4") -> {
                                holdEp1Gate.await(4, java.util.concurrent.TimeUnit.SECONDS)
                                out.write(("HTTP/1.1 200 OK\r\nContent-Type: video/mp4\r\nContent-Length: ${mp4Bytes.size}\r\nConnection: close\r\n\r\n").toByteArray(Charsets.US_ASCII))
                                out.write(mp4Bytes)
                            }
                            path.startsWith("/media/9301_") -> {
                                Thread.sleep(120)
                                out.write(("HTTP/1.1 200 OK\r\nContent-Type: video/mp4\r\nContent-Length: ${mp4Bytes.size}\r\nConnection: close\r\n\r\n").toByteArray(Charsets.US_ASCII))
                                out.write(mp4Bytes)
                            }
                            else -> {
                                val emptyJson = """{"items":[]}""".toByteArray(Charsets.UTF_8)
                                out.write(("HTTP/1.1 200 OK\r\nContent-Type: application/json\r\nContent-Length: ${emptyJson.size}\r\nConnection: close\r\n\r\n").toByteArray(Charsets.US_ASCII))
                                out.write(emptyJson)
                            }
                        }
                        out.flush()
                    }
                }
            }
        }

        val mediaRoot = Files.createTempDirectory("aura_pause_queued").toFile()
        val prefs = TestMemoryPrefs()
        val vmStore = ViewModelStore()
        val prevLine = AuraApiClient.currentBase
        try {
            AuraApiClient.setLine("http://127.0.0.1:$port", custom = true)
            AuraApiClient.clearApiCache()
            val repo = AuraRepository(null, prefs, mediaDirOverride = mediaRoot, accountKey = "pause_queued")
            repo.saveVaultState(PersistedVaultState(customBaseLineUrl = "http://127.0.0.1:$port", autoLine = false))
            val vm = AuraViewModel(repo, null, "", AuthMode.GUEST, "Tester")
            vmStore.put("pause_queued_vm", vm)

            val drama = VideoCard(id = 9301, title = "Queue Control", cover = "", episodeCount = 3)
            vm.batchDownloadEpisodes(drama, listOf(1, 2, 3))
            delay(180)

            // Episode 3 starts in waiting queue while 1 and 2 hold the 2 parallel slots -> togglePauseDownload must pause 9301:3 cleanly
            vm.togglePauseDownload("9301:3")
            assertTrue("Queued item 9301:3 should be marked paused", vm.uiState.value.activeDownloads["9301:3"]?.paused == true)

            holdEp1Gate.countDown()
            val waitStart = System.currentTimeMillis()
            while (System.currentTimeMillis() - waitStart < 6_000L) {
                if (vm.uiState.value.offlineEpisodes.size == 2) break
                delay(40)
            }
            assertEquals("Only unpaused Ep 1 and Ep 2 should finish", setOf(1, 2), vm.uiState.value.offlineEpisodes.map { it.epNum }.toSet())
            assertTrue("Paused Ep 3 must remain paused in queue", vm.uiState.value.activeDownloads["9301:3"]?.paused == true)

            // Resuming Ep 3 completes the queue cleanly
            vm.togglePauseDownload("9301:3")
            val resumeStart = System.currentTimeMillis()
            while (System.currentTimeMillis() - resumeStart < 6_000L) {
                if (vm.uiState.value.offlineEpisodes.size == 3 && vm.uiState.value.activeDownloads.isEmpty()) break
                delay(40)
            }
            assertEquals(setOf(1, 2, 3), vm.uiState.value.offlineEpisodes.map { it.epNum }.toSet())
        } finally {
            holdEp1Gate.countDown()
            AuraApiClient.setLine(prevLine, custom = false)
            AuraApiClient.clearApiCache()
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
    fun offlinePlaybackSkipsNetworkCallsAndRejectsPlaylistWithRemoteUrls() = runBlocking {
        Dispatchers.setMain(Dispatchers.Unconfined)
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        val tempDir = Files.createTempDirectory("aura_offline_zero_net").toFile()
        val running = AtomicBoolean(true)
        val executor = Executors.newCachedThreadPool()
        val server = ServerSocket(0, 50, InetAddress.getByName("127.0.0.1"))
        val port = server.localPort
        val video9401NetworkHits = AtomicInteger(0)

        executor.submit {
            while (running.get()) {
                val sock = runCatching { server.accept() }.getOrNull() ?: break
                executor.submit {
                    sock.use { s ->
                        val reader = s.getInputStream().bufferedReader()
                        val reqLine = reader.readLine() ?: return@use
                        while (true) {
                            val line = reader.readLine() ?: break
                            if (line.isEmpty()) break
                        }
                        val path = reqLine.split(" ").getOrNull(1).orEmpty()
                        if (path.contains("9401")) {
                            video9401NetworkHits.incrementAndGet()
                        }
                        val out = s.getOutputStream()
                        val emptyJson = """{"items":[]}""".toByteArray(Charsets.UTF_8)
                        out.write(("HTTP/1.1 200 OK\r\nContent-Type: application/json\r\nContent-Length: ${emptyJson.size}\r\nConnection: close\r\n\r\n").toByteArray(Charsets.US_ASCII))
                        out.write(emptyJson)
                        out.flush()
                    }
                }
            }
        }

        val prevLine = AuraApiClient.currentBase
        val vmStore = ViewModelStore()
        try {
            // 1. Offline HLS validation must reject any playlist still referencing http(s):// URIs (e.g. I-FRAME-STREAM-INF / SESSION-KEY)
            val leakyHlsDir = File(tempDir, "leaky_hls").apply { mkdirs() }
            File(leakyHlsDir, "seg_0.ts").writeBytes(ByteArray(2048) { 0x47 })
            val leakyIndex = File(leakyHlsDir, "index.m3u8").apply {
                writeText(
                    """
                    #EXTM3U
                    #EXT-X-PLAYLIST-TYPE:VOD
                    #EXT-X-I-FRAME-STREAM-INF:BANDWIDTH=120000,URI="https://cdn.example.com/iframe.m3u8"
                    #EXTINF:4.0,
                    seg_0.ts
                    #EXT-X-ENDLIST
                    """.trimIndent()
                )
            }
            assertFalse(
                "Offline HLS playlist containing remote https:// URI must be rejected",
                AuraRepository.isOfflineMediaPlayable("file://${leakyIndex.absolutePath}")
            )

            // 2. Verified offline episode playback must fire 0 network calls from ViewModel hooks
            val localEp1 = File(tempDir, "9401_ep1.mp4").apply { writeBytes(validTestMp4Bytes()) }
            AuraApiClient.setLine("http://127.0.0.1:$port", custom = true)
            AuraApiClient.clearApiCache()
            val prefs = TestMemoryPrefs()
            val repo = AuraRepository(null, prefs, mediaDirOverride = tempDir, accountKey = "offline_zero_net")
            repo.saveVaultState(
                PersistedVaultState(
                    customBaseLineUrl = "http://127.0.0.1:$port",
                    autoLine = false,
                    nextEpisodePreload = true,
                    autoDownloadNext = true,
                    offlineEpisodes = listOf(
                        OfflineEpisode(
                            videoId = 9401,
                            epNum = 1,
                            title = "Pure Offline Drama",
                            epTitle = "Episode 1",
                            cover = "",
                            videoUrl = "file://${localEp1.absolutePath}",
                            sizeBytes = localEp1.length()
                        )
                    )
                )
            )
            val vm = AuraViewModel(repo, null, "", AuthMode.GUEST, "Tester")
            vmStore.put("offline_zero_net_vm", vm)
            delay(150)
            video9401NetworkHits.set(0)

            val card = VideoCard(id = 9401, title = "Pure Offline Drama", cover = "", episodeCount = 5)
            vm.openDramaInFeed(card, epNum = 1)
            vm.ensureVideoDetailLoaded(9401, epNum = 1, forceRefreshPlay = false)
            vm.selectEpisode(card, epNum = 1)
            vm.onPlaybackProgress(card, epNum = 1, positionSec = 85, durationSec = 100, isOfflinePlayback = true)
            delay(250)

            assertEquals("Offline verified episode playback must hit network 0 times", 0, video9401NetworkHits.get())
            val savedHist = vm.uiState.value.history.firstOrNull { it.id == 9401 }
            assertNotNull("Local watch progress must still be recorded during offline playback", savedHist)
            assertEquals(85, savedHist?.t)
        } finally {
            AuraApiClient.setLine(prevLine, custom = false)
            AuraApiClient.clearApiCache()
            running.set(false)
            runCatching { server.close() }
            vmStore.clear()
            delay(150)
            executor.shutdownNow()
            Dispatchers.resetMain()
            tempDir.deleteRecursively()
        }
    }

    @Test
    fun encryptedHlsSegmentsStartingWithBraceOrBracketBytesDownloadAndValidateCleanly() = runBlocking {
        val tempDir = Files.createTempDirectory("aura_enc_hls_brace").toFile()
        val running = AtomicBoolean(true)
        val executor = Executors.newCachedThreadPool()
        val server = ServerSocket(0, 50, InetAddress.getByName("127.0.0.1"))
        val port = server.localPort

        // Simulate AES-128 ciphertext whose first byte happens to be '{' (0x7B), '[' (0x5B), or "error" + binary
        val seg0Cipher = ByteArray(4096) { i -> ((i * 73 + 19) and 0xFF).toByte() }.apply {
            this[0] = '{'.code.toByte()
            this[1] = 0x00
            this[2] = 0xFF.toByte()
            this[3] = 0x81.toByte()
        }
        val seg1Cipher = ByteArray(4096) { i -> ((i * 41 + 7) and 0xFF).toByte() }.apply {
            this[0] = '['.code.toByte()
            this[1] = 0x02
            this[2] = 0xFE.toByte()
            this[3] = 0x00
        }
        val seg2Cipher = ByteArray(4096) { i -> ((i * 29 + 3) and 0xFF).toByte() }.apply {
            "error".toByteArray(Charsets.US_ASCII).copyInto(this, 0)
            this[5] = 0x00
            this[6] = 0xD3.toByte()
            this[7] = 0xFF.toByte()
        }
        val aesKeyBytes = ByteArray(16) { i -> (0xA0 + i).toByte() }

        executor.submit {
            while (running.get()) {
                val sock = runCatching { server.accept() }.getOrNull() ?: break
                executor.submit {
                    sock.use { s ->
                        val reader = s.getInputStream().bufferedReader()
                        val reqLine = reader.readLine() ?: return@use
                        while (true) {
                            val line = reader.readLine() ?: break
                            if (line.isEmpty()) break
                        }
                        val path = reqLine.split(" ").getOrNull(1).orEmpty()
                        val out = s.getOutputStream()
                        val (contentType, body) = when {
                            path.endsWith("/index.m3u8") -> "application/vnd.apple.mpegurl" to """
                                #EXTM3U
                                #EXT-X-VERSION:3
                                #EXT-X-TARGETDURATION:4
                                #EXT-X-KEY:METHOD=AES-128,URI="enc.key"
                                #EXTINF:4.0,
                                seg_0.ts
                                #EXTINF:4.0,
                                seg_1.ts
                                #EXTINF:4.0,
                                seg_2.ts
                                #EXT-X-ENDLIST
                            """.trimIndent().toByteArray(Charsets.UTF_8)
                            path.endsWith("/enc.key") -> "application/octet-stream" to aesKeyBytes
                            path.endsWith("/seg_0.ts") -> "video/mp2t" to seg0Cipher
                            path.endsWith("/seg_1.ts") -> "video/mp2t" to seg1Cipher
                            path.endsWith("/seg_2.ts") -> "video/mp2t" to seg2Cipher
                            else -> "text/plain" to "not found".toByteArray(Charsets.UTF_8)
                        }
                        val status = if (contentType == "text/plain") "404 Not Found" else "200 OK"
                        out.write(("HTTP/1.1 $status\r\nContent-Type: $contentType\r\nContent-Length: ${body.size}\r\nConnection: close\r\n\r\n").toByteArray(Charsets.US_ASCII))
                        out.write(body)
                        out.flush()
                    }
                }
            }
        }

        try {
            val targetDir = File(tempDir, "enc_ep").apply { mkdirs() }
            val (savedFile, totalBytes) = AuraApiClient.downloadEpisodeMedia(
                streamUrl = "http://127.0.0.1:$port/enc/index.m3u8",
                headers = emptyMap(),
                targetDir = targetDir,
                onProgress = { _, _, _, _ -> }
            )
            assertTrue("Encrypted HLS download with '{' and '[' ciphertext prefixes must succeed", savedFile.exists())
            assertTrue("Saved bytes should cover all 3 segments", totalBytes >= 12_000L)
            assertTrue(
                "Offline playback validator must accept encrypted HLS segments starting with '{' or '['",
                AuraRepository.isOfflineMediaPlayable("file://${savedFile.absolutePath}")
            )

            // Real text/JSON/HTML soft errors must still be rejected
            val realJsonErr = """{"code":403,"msg":"forbidden"}""".toByteArray(Charsets.UTF_8)
            val realArrErr = """[{"error":"expired"}]""".toByteArray(Charsets.UTF_8)
            val realHtmlErr = "<!DOCTYPE html><html><body>403</body></html>".toByteArray(Charsets.UTF_8)
            val realTextErr = "error: link expired".toByteArray(Charsets.UTF_8)
            assertTrue(AuraRepository.isLikelyTextErrorBytes(realJsonErr, realJsonErr.size))
            assertTrue(AuraRepository.isLikelyTextErrorBytes(realArrErr, realArrErr.size))
            assertTrue(AuraRepository.isLikelyTextErrorBytes(realHtmlErr, realHtmlErr.size))
            assertTrue(AuraRepository.isLikelyTextErrorBytes(realTextErr, realTextErr.size))
            assertFalse(AuraRepository.isLikelyTextErrorBytes(seg0Cipher, 128))
            assertFalse(AuraRepository.isLikelyTextErrorBytes(seg1Cipher, 128))
            assertFalse(AuraRepository.isLikelyTextErrorBytes(seg2Cipher, 128))
        } finally {
            running.set(false)
            runCatching { server.close() }
            executor.shutdownNow()
            tempDir.deleteRecursively()
        }
    }

    @Test
    fun hlsTokenRefreshInPathPreservesDownloadedSegmentsAndResumes() = runBlocking {
        val tempDir = Files.createTempDirectory("aura_hls_token_resume").toFile()
        val running = AtomicBoolean(true)
        val executor = Executors.newCachedThreadPool()
        val server = ServerSocket(0, 50, InetAddress.getByName("127.0.0.1"))
        val port = server.localPort
        val segHits = Array(8) { AtomicInteger(0) }
        val yieldAfterSeg0 = AtomicBoolean(false)
        val validTsSegment = ByteArray(4096) { i -> if (i % 188 == 0) 0x47 else ((i * 17 + 5) and 0xFF).toByte() }

        executor.submit {
            while (running.get()) {
                val sock = runCatching { server.accept() }.getOrNull() ?: break
                executor.submit {
                    sock.use { s ->
                        val reader = s.getInputStream().bufferedReader()
                        val reqLine = reader.readLine() ?: return@use
                        while (true) {
                            val line = reader.readLine() ?: break
                            if (line.isEmpty()) break
                        }
                        val path = reqLine.split(" ").getOrNull(1).orEmpty()
                        val out = s.getOutputStream()
                        if (path.endsWith("/index.m3u8")) {
                            val m3u8 = buildString {
                                appendLine("#EXTM3U")
                                appendLine("#EXT-X-VERSION:3")
                                appendLine("#EXT-X-TARGETDURATION:4")
                                for (i in 0 until 8) {
                                    appendLine("#EXTINF:4.0,")
                                    appendLine("seg_$i.ts")
                                }
                                appendLine("#EXT-X-ENDLIST")
                            }.toByteArray(Charsets.UTF_8)
                            out.write(("HTTP/1.1 200 OK\r\nContent-Type: application/vnd.apple.mpegurl\r\nContent-Length: ${m3u8.size}\r\nConnection: close\r\n\r\n").toByteArray(Charsets.US_ASCII))
                            out.write(m3u8)
                            out.flush()
                        } else {
                            val match = Regex("""seg_(\d+)\.ts""").find(path)
                            val idx = match?.groupValues?.get(1)?.toIntOrNull()
                            if (idx != null && idx in 0 until 8) {
                                if (path.contains("/1733120000/") && idx >= 4) {
                                    Thread.sleep(60L)
                                }
                                segHits[idx].incrementAndGet()
                                out.write(("HTTP/1.1 200 OK\r\nContent-Type: video/mp2t\r\nContent-Length: ${validTsSegment.size}\r\nConnection: close\r\n\r\n").toByteArray(Charsets.US_ASCII))
                                out.write(validTsSegment)
                                out.flush()
                            } else {
                                out.write("HTTP/1.1 404 Not Found\r\nContent-Length: 0\r\nConnection: close\r\n\r\n".toByteArray(Charsets.US_ASCII))
                                out.flush()
                            }
                        }
                    }
                }
            }
        }

        try {
            val targetDir = File(tempDir, "resume_ep").apply { mkdirs() }
            // Pass 1: start with signed token path 1 and yield once seg_0.ts is committed on disk
            var yielded = false
            try {
                AuraApiClient.downloadEpisodeMedia(
                    streamUrl = "http://127.0.0.1:$port/1733120000/a1b2c3d4e5f6a7b8c9d0e1f2a3b4c5d6/ep/index.m3u8",
                    headers = emptyMap(),
                    targetDir = targetDir,
                    shouldYieldSlot = {
                        if (File(targetDir, "seg_0.ts").length() == validTsSegment.size.toLong()) {
                            yieldAfterSeg0.set(true)
                        }
                        yieldAfterSeg0.get()
                    },
                    onProgress = { _, _, _, _ ->
                        if (File(targetDir, "seg_0.ts").length() == validTsSegment.size.toLong()) {
                            yieldAfterSeg0.set(true)
                        }
                    }
                )
            } catch (_: AuraApiClient.DownloadSlotYieldedException) {
                yielded = true
            }
            assertTrue("First pass should yield after partial progress", yielded)
            val seg0File = File(targetDir, "seg_0.ts")
            assertTrue("seg_0.ts should remain saved on disk after yield", seg0File.exists() && seg0File.length() == validTsSegment.size.toLong())
            val seg0HitsAfterPass1 = segHits[0].get()
            assertEquals("seg_0.ts should have been fetched once in pass 1", 1, seg0HitsAfterPass1)

            // Pass 2: resume with a completely new timestamp & hex token in the URL path
            val (savedFile, _) = AuraApiClient.downloadEpisodeMedia(
                streamUrl = "http://127.0.0.1:$port/1733129999/ffeeddccbbaa99887766554433221100/ep/index.m3u8",
                headers = emptyMap(),
                targetDir = targetDir,
                shouldYieldSlot = { false },
                onProgress = { _, _, _, _ -> }
            )
            assertTrue("Resumed download must finish cleanly", savedFile.exists())
            assertTrue("Offline HLS must validate cleanly", AuraRepository.isOfflineMediaPlayable("file://${savedFile.absolutePath}"))
            assertEquals("Already-downloaded seg_0.ts must be reused across path-token refresh, not re-downloaded", 1, segHits[0].get())
            assertTrue("Remaining tail segment seg_7.ts must be fetched on resume", segHits[7].get() >= 1)
        } finally {
            running.set(false)
            runCatching { server.close() }
            executor.shutdownNow()
            tempDir.deleteRecursively()
        }
    }

    @Test
    fun dramaTranslatorAndFriendlyDownloadErrorFormatting() {
        assertEquals("Flesh and Blood", DramaTranslator.translateTitle("骨肉亲"))
        assertEquals("Desire Realm Hunter", DramaTranslator.translateTitle("性域猎手"))
        val bliss = DramaTranslator.translateTitle("欢喜")
        assertTrue("Translated title must not collapse to Short Drama", bliss.isNotBlank() && !bliss.equals("Short Drama", ignoreCase = true))

        assertEquals("Link expired", AuraViewModel.formatFriendlyDownloadError("HTTP 403 Forbidden"))
        assertEquals("Episode unavailable", AuraViewModel.formatFriendlyDownloadError("HTTP 404 Not Found"))
        assertEquals("Server busy", AuraViewModel.formatFriendlyDownloadError("HTTP 429 Too Many Requests"))
        assertEquals("Connection timed out", AuraViewModel.formatFriendlyDownloadError("SocketTimeoutException: connect timed out"))
        assertEquals("Connection dropped", AuraViewModel.formatFriendlyDownloadError("Truncated MP4 stream: got 6100000 / 8800000 bytes"))
        assertEquals("Low phone storage (12 MB free)", AuraViewModel.formatFriendlyDownloadError("Low phone storage (12 MB free)"))
    }

    @Test
    fun hlsPrebufferIgnoresAverageBandwidthAndParsesCaseInsensitiveUris() {
        val masterPlaylist = """
            #EXTM3U
            #EXT-X-STREAM-INF:AVERAGE-BANDWIDTH=9000000,BANDWIDTH=600000
            low/index.m3u8
            #EXT-X-STREAM-INF:AVERAGE-BANDWIDTH=1200000,BANDWIDTH=2400000
            mid/index.m3u8
            #EXT-X-STREAM-INF:AVERAGE-BANDWIDTH=3500000,BANDWIDTH=5000000
            high/index.m3u8
        """.trimIndent()

        val lowPlan = com.aurastream.app.data.EpisodePrebufferManager.parseHlsPrebufferPlan(
            playlistUrl = "https://cdn.example.com/drama/master.m3u8",
            playlistText = masterPlaylist,
            preferLowerBandwidth = true
        )
        assertEquals("https://cdn.example.com/drama/low/index.m3u8", lowPlan.variantPlaylistUrl)

        val balancedPlan = com.aurastream.app.data.EpisodePrebufferManager.parseHlsPrebufferPlan(
            playlistUrl = "https://cdn.example.com/drama/master.m3u8",
            playlistText = masterPlaylist,
            preferLowerBandwidth = false
        )
        assertEquals("https://cdn.example.com/drama/mid/index.m3u8", balancedPlan.variantPlaylistUrl)

        val mediaPlaylist = """
            #EXTM3U
            #ext-x-key:METHOD=AES-128,uri=keys/enc.key
            #ext-x-map:uri='init/header.mp4'
            #EXTINF:4.0,
            seg_001.ts
            #EXTINF:4.0,
            seg_002.ts
        """.trimIndent()

        val mediaPlan = com.aurastream.app.data.EpisodePrebufferManager.parseHlsPrebufferPlan(
            playlistUrl = "https://cdn.example.com/drama/mid/index.m3u8",
            playlistText = mediaPlaylist,
            maxSegments = 2
        )
        assertEquals(
            listOf(
                "https://cdn.example.com/drama/mid/keys/enc.key",
                "https://cdn.example.com/drama/mid/init/header.mp4",
                "https://cdn.example.com/drama/mid/seg_001.ts",
                "https://cdn.example.com/drama/mid/seg_002.ts"
            ),
            mediaPlan.assetUrls
        )
    }

    @Test
    fun appUpdaterSelectsMatchingAbiAssetAndFallsBackToUniversal() {
        val json = kotlinx.serialization.json.Json { ignoreUnknownKeys = true }
        val abiAssets = json.parseToJsonElement(
            """
            [
              {"name":"AuraStream_v0.1.94_x86_64_release.apk","browser_download_url":"https://github.com/cozgams/AuraStream/releases/download/v0.1.94/AuraStream_v0.1.94_x86_64_release.apk","size":22000000},
              {"name":"AuraStream_v0.1.94_arm64-v8a_release.apk","browser_download_url":"https://github.com/cozgams/AuraStream/releases/download/v0.1.94/AuraStream_v0.1.94_arm64-v8a_release.apk","size":21000000},
              {"name":"AuraStream_v0.1.94_universal_release.apk","browser_download_url":"https://github.com/cozgams/AuraStream/releases/download/v0.1.94/AuraStream_v0.1.94_universal_release.apk","size":28000000}
            ]
            """.trimIndent()
        ) as kotlinx.serialization.json.JsonArray

        val pickedArm64 = AppUpdater.selectBestApkAsset(abiAssets, supportedAbis = arrayOf("arm64-v8a", "armeabi-v7a"))
        assertEquals("AuraStream_v0.1.94_arm64-v8a_release.apk", pickedArm64?.name)

        val pickedUniversalWhenUnknownAbi = AppUpdater.selectBestApkAsset(abiAssets, supportedAbis = arrayOf("mips64"))
        assertEquals("AuraStream_v0.1.94_universal_release.apk", pickedUniversalWhenUnknownAbi?.name)

        val pickedUniversalWhenEmptyAbi = AppUpdater.selectBestApkAsset(abiAssets, supportedAbis = emptyArray())
        assertEquals("AuraStream_v0.1.94_universal_release.apk", pickedUniversalWhenEmptyAbi?.name)
    }

    @Test
    fun dramaTranslatorStripsVariationSelectorsAndZwjAndOkHttpDataSourceGuardsBadUrl() {
        val dirty = "Hero\uFE0F\u200DTitle\u2605"
        assertEquals("HeroTitle", DramaTranslator.stripEmojis(dirty))

        val ds = com.aurastream.app.data.AuraOkHttpDataSource.Factory(okhttp3.OkHttpClient()).createDataSource()
        val badSpec = androidx.media3.datasource.DataSpec(android.net.Uri.parse("not-a-valid-scheme://bad url"))
        val thrown = runCatching { ds.open(badSpec) }.exceptionOrNull()
        assertTrue(
            "Malformed stream URL must throw HttpDataSourceException instead of crashing loader thread",
            thrown is androidx.media3.datasource.HttpDataSource.HttpDataSourceException
        )
    }

    @Test
    fun customHttpLineListedWhenStrictSecurityOffAndFormatBytesHandlesZero() {
        val originalBase = AuraApiClient.currentBase
        val originalCustom = AuraApiClient.isCustomLine
        val originalStrict = AuraApiClient.strictSecurity
        try {
            assertEquals("0 MB", AuraApiClient.formatBytes(0L))
            assertEquals("0 MB", AuraApiClient.formatBytes(-512L))

            AuraApiClient.strictSecurity = false
            AuraApiClient.setLine("http://custom.lan.mirror:8080", custom = true)
            assertTrue(
                "Custom http:// line should appear in availableLines when strictSecurity is disabled",
                AuraApiClient.availableLines().any { it.url == "http://custom.lan.mirror:8080" && it.tier == "custom" }
            )

            AuraApiClient.strictSecurity = true
            assertFalse(
                "Custom http:// line must be hidden when strictSecurity is enabled",
                AuraApiClient.availableLines().any { it.url == "http://custom.lan.mirror:8080" }
            )
        } finally {
            AuraApiClient.strictSecurity = originalStrict
            AuraApiClient.setLine(originalBase, custom = originalCustom)
        }
    }

    @Test
    fun downloaderFailsFastOnHttp404WithoutWastingRetries() {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        val tempDir = File(ctx.cacheDir, "test_404_fail_fast").apply {
            deleteRecursively()
            mkdirs()
        }
        val hits = AtomicInteger(0)
        val server = ServerSocket(0, 50, InetAddress.getByName("127.0.0.1"))
        val port = server.localPort
        val running = AtomicBoolean(true)
        val serverThread = Thread {
            while (running.get()) {
                val sock = runCatching { server.accept() }.getOrNull() ?: break
                runCatching {
                    sock.use { s ->
                        val reader = s.getInputStream().bufferedReader()
                        while (true) {
                            val line = reader.readLine() ?: break
                            if (line.isEmpty()) break
                        }
                        hits.incrementAndGet()
                        val body = "Not Found".toByteArray(Charsets.UTF_8)
                        val resp = (
                            "HTTP/1.1 404 Not Found\r\n" +
                                "Content-Type: text/plain\r\n" +
                                "Content-Length: ${body.size}\r\n" +
                                "Connection: close\r\n\r\n"
                            ).toByteArray(Charsets.US_ASCII)
                        s.getOutputStream().apply {
                            write(resp)
                            write(body)
                            flush()
                        }
                    }
                }
            }
        }
        serverThread.isDaemon = true
        serverThread.start()

        try {
            // HLS playlist 404 must fail on first request (1 hit, 0 retries)
            val hlsDir = File(tempDir, "hls_404").apply { mkdirs() }
            val hlsResult = runCatching {
                runBlocking {
                    AuraApiClient.downloadEpisodeMedia(
                        streamUrl = "http://127.0.0.1:$port/stream/missing.m3u8",
                        headers = emptyMap(),
                        targetDir = hlsDir,
                        onProgress = { _, _, _, _ -> }
                    )
                }
            }
            assertTrue("HLS 404 must fail", hlsResult.isFailure)
            assertEquals("HLS 404 must fail fast on the first attempt without retrying", 1, hits.get())

            // MP4 404 must not enter multi-attempt retry loop (at most 1 range probe + 1 GET = 2 hits)
            hits.set(0)
            val mp4Dir = File(tempDir, "mp4_404").apply { mkdirs() }
            val mp4Result = runCatching {
                runBlocking {
                    AuraApiClient.downloadEpisodeMedia(
                        streamUrl = "http://127.0.0.1:$port/stream/missing.mp4",
                        headers = emptyMap(),
                        targetDir = mp4Dir,
                        onProgress = { _, _, _, _ -> }
                    )
                }
            }
            assertTrue("MP4 404 must fail", mp4Result.isFailure)
            assertTrue("MP4 404 must fail fast without retrying (got ${hits.get()} hits)", hits.get() <= 2)
        } finally {
            running.set(false)
            runCatching { server.close() }
            tempDir.deleteRecursively()
        }
    }

    @Test
    fun cacheBreakdownDefaultsToUnmeasuredSentinelAndPushChannelPreservesLoadedSort() {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        val repo = AuraRepository(ctx, accountKey = "channel_sort_preserve_test")
        val vm = AuraViewModel(repo)

        assertEquals(-1L, vm.uiState.value.cacheBreakdown.freeStorageBytes)

        // Seed channelVideos and non-hot sort via reflection-free state verification:
        // pushing Channel with no videos keeps default targetSort = "hot", and if channelSortByCate
        // already has a custom sort + loaded videos, pushSubScreen must not clobber it back to "hot".
        val uiStateField = AuraViewModel::class.java.getDeclaredField("_uiState").apply { isAccessible = true }
        @Suppress("UNCHECKED_CAST")
        val mutableState = uiStateField.get(vm) as kotlinx.coroutines.flow.MutableStateFlow<com.aurastream.app.ui.AuraUiState>
        mutableState.value = mutableState.value.copy(
            channelVideos = mapOf("ai-duanju" to listOf(VideoCard(id = 42, title = "Sample", cover = ""))),
            channelSortByCate = mapOf("ai-duanju" to "score")
        )

        vm.pushSubScreen(com.aurastream.app.ui.SubScreen.Channel("ai-duanju", "AI Drama"))
        assertEquals("score", vm.uiState.value.channelSortByCate["ai-duanju"])
        assertEquals(listOf(42), vm.uiState.value.channelVideos["ai-duanju"]?.map { it.id })
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun hybridTranslatorUpgradesUnknownChineseTitlesAndPatchesViewModelState() = runBlocking {
        Dispatchers.setMain(Dispatchers.Unconfined)
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        val hybrid = com.aurastream.app.data.HybridDramaTranslator
        hybrid.init(ctx)
        hybrid.resetForTesting()
        try {
            val rawA = "苍穹孤舟踏浪行"
            val rawB = "幽冥古剑破长空"

            // First call with empty cache must never leak CJK and must not collapse distinct dramas into "Short Drama"
            val fallbackA = DramaTranslator.translateTitle(rawA)
            val fallbackB = DramaTranslator.translateTitle(rawB)
            assertFalse("Fallback A must contain zero CJK", DramaTranslator.containsCjk(fallbackA))
            assertFalse("Fallback B must contain zero CJK", DramaTranslator.containsCjk(fallbackB))
            assertFalse("Unknown title must not collapse to generic Short Drama", fallbackA.equals("Short Drama", ignoreCase = true))
            assertTrue("Distinct unknown titles must produce distinct fallback labels", fallbackA != fallbackB)

            // Wire deterministic ML Kit + Gemini overrides and verify Gemini (tier 2) upgrades ML Kit (tier 1)
            hybrid.testMlKitTranslatorOverride = { raw ->
                if (raw == rawA) "Sky Boat Wave" else null
            }
            hybrid.testBatchTranslatorOverride = { items ->
                items.associate { (cacheKey, raw) ->
                    cacheKey to when (raw) {
                        rawA -> "Lone Boat Across the Sky"
                        rawB -> "Phantom Blade Splits the Heavens"
                        else -> "Translated Series"
                    }
                }
            }

            // Re-enqueue so the debounced batch runs with overrides active
            hybrid.enqueue(com.aurastream.app.data.TranslationFieldKind.TITLE, rawA, fallbackA)
            hybrid.enqueue(com.aurastream.app.data.TranslationFieldKind.TITLE, rawB, fallbackB)

            val deadline = System.currentTimeMillis() + 5_000L
            while (System.currentTimeMillis() < deadline &&
                DramaTranslator.translateTitle(rawA) != "Lone Boat Across the Sky"
            ) {
                delay(50L)
            }

            assertEquals("Lone Boat Across the Sky", DramaTranslator.translateTitle(rawA))
            assertEquals("Phantom Blade Splits the Heavens", DramaTranslator.translateTitle(rawB))

            // Reverse search keywords must now resolve learned English title back to raw Chinese
            val reverseTerms = DramaTranslator.reverseSearchKeywords("Lone Boat")
            assertTrue("Expected reverse search to include learned Chinese title", reverseTerms.contains(rawA))

            // Seed ViewModel with fallbackA and verify reactive ViewModel patching updates homeCatalog and activeDownloads
            val repo = AuraRepository(ctx, accountKey = "hybrid_translator_test")
            val vm = AuraViewModel(repo)
            val uiStateField = AuraViewModel::class.java.getDeclaredField("_uiState").apply { isAccessible = true }
            @Suppress("UNCHECKED_CAST")
            val mutableState = uiStateField.get(vm) as kotlinx.coroutines.flow.MutableStateFlow<com.aurastream.app.ui.AuraUiState>
            val card = VideoCard(id = 7101, title = fallbackA, cover = "")
            mutableState.value = mutableState.value.copy(
                homeCatalog = listOf(card),
                activeDownloads = mapOf(
                    "7101:1" to ActiveDownload(
                        key = "7101:1",
                        videoId = 7101,
                        epNum = 1,
                        title = "$fallbackA - EP 1",
                        cover = "",
                        progressPercent = 25,
                        speedBytesPerSec = 0L,
                        totalBytes = 1000L,
                        downloadedBytes = 250L
                    )
                )
            )
            vm.applyTranslationDelta(
                com.aurastream.app.data.TranslationBatchDelta(
                    fallbackToTranslated = mapOf(fallbackA to "Lone Boat Across the Sky"),
                    rawToTranslated = mapOf(rawA to "Lone Boat Across the Sky")
                )
            )
            assertEquals("Lone Boat Across the Sky", vm.uiState.value.homeCatalog.first { it.id == 7101 }.title)
            assertEquals("Lone Boat Across the Sky - EP 1", vm.uiState.value.activeDownloads["7101:1"]?.title)
        } finally {
            hybrid.resetForTesting()
            Dispatchers.resetMain()
        }
    }

    @Test
    fun downloaderHandlesHls302RedirectUtf8BomAndInlineDataKeyUri() {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        val tempDir = File(ctx.cacheDir, "test_hls_redirect_bom").apply {
            deleteRecursively()
            mkdirs()
        }
        val running = AtomicBoolean(true)
        val executor = Executors.newCachedThreadPool()
        val server = ServerSocket(0, 50, InetAddress.getByName("127.0.0.1"))
        val port = server.localPort
        val segBytes = ByteArray(2048) { idx -> if (idx % 188 == 0) 0x47 else 0x2A }
        val base64Key = android.util.Base64.encodeToString(ByteArray(16) { 0x5A }, android.util.Base64.NO_WRAP)

        executor.submit {
            while (running.get()) {
                val sock = runCatching { server.accept() }.getOrNull() ?: break
                executor.submit {
                    runCatching {
                        sock.use { s ->
                            val reader = s.getInputStream().bufferedReader()
                            val reqLine = reader.readLine() ?: return@use
                            while (true) {
                                val line = reader.readLine() ?: break
                                if (line.isEmpty()) break
                            }
                            val path = reqLine.split(" ").getOrNull(1).orEmpty()
                            val out = s.getOutputStream()
                            when (path) {
                                "/entry/start.m3u8" -> {
                                    val resp = (
                                        "HTTP/1.1 302 Found\r\n" +
                                            "Location: http://127.0.0.1:$port/cdn/v2/master.m3u8\r\n" +
                                            "Content-Length: 0\r\n" +
                                            "Connection: close\r\n\r\n"
                                        ).toByteArray(Charsets.US_ASCII)
                                    out.write(resp)
                                    out.flush()
                                }
                                "/cdn/v2/master.m3u8" -> {
                                    // UTF-8 BOM prefixed media playlist with relative segment + inline data: key URI
                                    val m3u8 = "\uFEFF#EXTM3U\n" +
                                        "#EXT-X-VERSION:3\n" +
                                        "#EXT-X-TARGETDURATION:5\n" +
                                        "#EXT-X-KEY:METHOD=AES-128,URI=\"data:application/octet-stream;base64,$base64Key\"\n" +
                                        "#EXTINF:4.0,\n" +
                                        "seg_0.ts\n" +
                                        "#EXT-X-ENDLIST\n"
                                    val bytes = m3u8.toByteArray(Charsets.UTF_8)
                                    val resp = (
                                        "HTTP/1.1 200 OK\r\n" +
                                            "Content-Type: application/vnd.apple.mpegurl\r\n" +
                                            "Content-Length: ${bytes.size}\r\n" +
                                            "Connection: close\r\n\r\n"
                                        ).toByteArray(Charsets.US_ASCII)
                                    out.write(resp)
                                    out.write(bytes)
                                    out.flush()
                                }
                                "/cdn/v2/seg_0.ts" -> {
                                    val resp = (
                                        "HTTP/1.1 200 OK\r\n" +
                                            "Content-Type: video/mp2t\r\n" +
                                            "Content-Length: ${segBytes.size}\r\n" +
                                            "Connection: close\r\n\r\n"
                                        ).toByteArray(Charsets.US_ASCII)
                                    out.write(resp)
                                    out.write(segBytes)
                                    out.flush()
                                }
                                else -> {
                                    val body = "Not Found".toByteArray(Charsets.UTF_8)
                                    val resp = (
                                        "HTTP/1.1 404 Not Found\r\n" +
                                            "Content-Length: ${body.size}\r\n" +
                                            "Connection: close\r\n\r\n"
                                        ).toByteArray(Charsets.US_ASCII)
                                    out.write(resp)
                                    out.write(body)
                                    out.flush()
                                }
                            }
                        }
                    }
                }
            }
        }

        try {
            val outDir = File(tempDir, "ep_out").apply { mkdirs() }
            val progressSeen = mutableListOf<Int>()
            val (outFile, _) = runBlocking {
                AuraApiClient.downloadEpisodeMedia(
                    streamUrl = "http://127.0.0.1:$port/entry/start.m3u8",
                    headers = emptyMap(),
                    targetDir = outDir,
                    onProgress = { _, _, pct, _ -> progressSeen.add(pct) }
                )
            }
            assertTrue("Downloaded redirected BOM HLS must be offline playable", AuraRepository.isOfflineMediaPlayable("file://${outFile.absolutePath}"))
            val indexFile = File(outDir, "index.m3u8")
            val indexText = indexFile.readText()
            assertTrue("Inline data: key URI must remain intact", indexText.contains("data:application/octet-stream;base64,$base64Key"))
            assertTrue("Segment must be rewritten locally", indexText.contains("seg_0.ts"))
            assertTrue("Progress callback should report non-zero progress early", progressSeen.any { it >= 1 })
        } finally {
            running.set(false)
            runCatching { server.close() }
            executor.shutdownNow()
            tempDir.deleteRecursively()
        }
    }

    @Test
    fun retryDownloadEvictsStalePlayInfoCacheEntryForFreshUrl() {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        val repo = AuraRepository(ctx, accountKey = "retry_evict_cache_test")
        val vm = AuraViewModel(repo)

        val key = "9501:1"
        val uiStateField = AuraViewModel::class.java.getDeclaredField("_uiState").apply { isAccessible = true }
        @Suppress("UNCHECKED_CAST")
        val mutableState = uiStateField.get(vm) as kotlinx.coroutines.flow.MutableStateFlow<com.aurastream.app.ui.AuraUiState>
        mutableState.value = mutableState.value.copy(
            playInfoCache = mapOf(
                key to com.aurastream.app.data.PlayInfo(
                    id = 9501,
                    epNum = 1,
                    duration = 120,
                    title = "Sample Drama",
                    videoUrl = "https://expired.cdn.example.com/old_token.m3u8"
                )
            ),
            activeDownloads = mapOf(
                key to ActiveDownload(
                    key = key,
                    videoId = 9501,
                    epNum = 1,
                    title = "Sample Drama - EP 1",
                    cover = "",
                    progressPercent = 0,
                    speedBytesPerSec = 0L,
                    totalBytes = 0L,
                    downloadedBytes = 0L,
                    failedReason = "Stream link expired or unauthorized (HTTP 403)"
                )
            )
        )

        vm.retryDownload(key, silent = true)
        assertFalse(
            "retryDownload must evict stale playInfoCache token so a fresh signed stream URL is fetched",
            vm.uiState.value.playInfoCache.containsKey(key)
        )
        assertNull(vm.uiState.value.activeDownloads[key]?.failedReason)
        vm.cancelActiveDownload(key)
    }

    @Test
    fun dramaTranslatorTranslatesTitlesByMeaningAndTranslatesChineseCommentsToEnglish() {
        assertEquals("Sister Lost in Thailand", DramaTranslator.formatDramaTitle("姐在囧途泰国篇"))
        assertEquals("The Gynecology Master", DramaTranslator.formatDramaTitle("妇科圣手"))
        assertEquals("Drain Me! Botanical Girl", DramaTranslator.formatDramaTitle("榨干我吧！植物娘"))
        assertEquals("Path of Deception", DramaTranslator.formatDramaTitle("无奸道"))
        assertEquals("Golden Lotus Chronicles", DramaTranslator.formatDramaTitle("潘金莲"))
        assertEquals("Emerald Short Drama", DramaTranslator.formatDramaTitle("黄瓜短剧"))
        assertEquals("Winter Passion", DramaTranslator.formatDramaTitle("冬情"))

        // Titles containing "短剧" must never collapse into a generic "Short Drama" placeholder
        val compoundTitle = DramaTranslator.formatDramaTitle("星河霸总短剧")
        assertFalse("Compound drama title should not collapse to generic Short Drama", compoundTitle.equals("Short Drama", ignoreCase = true))
        assertFalse("Translated title must contain zero Chinese characters", DramaTranslator.containsCjk(compoundTitle))

        // Chinese viewer comments must translate into English with zero CJK characters remaining
        val comment1 = DramaTranslator.formatCommentText("这剧情在好几个地方看过")
        assertEquals("I've seen this plot in several places", comment1)
        val comment2 = DramaTranslator.formatCommentText("男主好帅，剧情好看")
        assertFalse("Translated comment must not contain raw Chinese characters: $comment2", DramaTranslator.containsCjk(comment2))
        assertTrue("Translated comment should contain English words: $comment2", comment2.contains("male lead", ignoreCase = true))

        assertEquals("Just now", DramaTranslator.formatRelativeTime("刚刚"))
        assertEquals("3m ago", DramaTranslator.formatRelativeTime("3分钟前"))
        assertEquals("2h ago", DramaTranslator.formatRelativeTime("2小时前"))
        assertEquals("Yesterday", DramaTranslator.formatRelativeTime("昨天"))
    }

    @Test
    fun detectBakedLetterboxZoomDetectsTopAndBottomBlackBarsInVerticalVideo() {
        val bmp = android.graphics.Bitmap.createBitmap(48, 96, android.graphics.Bitmap.Config.ARGB_8888)
        for (y in 0 until 96) {
            val isBlackBar = y < 16 || y >= 80
            val color = if (isBlackBar) android.graphics.Color.BLACK else android.graphics.Color.rgb(180, 120, 90)
            for (x in 0 until 48) {
                bmp.setPixel(x, y, color)
            }
        }
        val zoom = com.aurastream.app.ui.screens.detectBakedLetterboxZoom(bmp)
        assertTrue("Expected zoom > 1.35f for baked top/bottom black bars, got $zoom", zoom > 1.35f)

        // Full-bleed vertical video with no black bars should return 1.0f
        val fullBmp = android.graphics.Bitmap.createBitmap(48, 96, android.graphics.Bitmap.Config.ARGB_8888)
        fullBmp.eraseColor(android.graphics.Color.rgb(140, 160, 200))
        val noZoom = com.aurastream.app.ui.screens.detectBakedLetterboxZoom(fullBmp)
        assertEquals(1.0f, noZoom, 0.01f)
    }

    @Test
    fun generateOfflineEnglishSubtitlesPersistsCuesAndLoadsIntoUiState() = runBlocking {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        val repo = AuraRepository(ctx, accountKey = "offline_cc_test")
        val mediaRoot = repo.offlineMediaDir()
        val videoId = 8842
        val epNum = 1
        val epDir = File(mediaRoot, "${videoId}_ep$epNum").apply { mkdirs() }
        val dummyMp4 = File(epDir, "video.mp4")
        dummyMp4.writeBytes(ByteArray(4096) { (it % 127).toByte() })

        OfflineSubtitleGenerator.testTranscriberOverride = { _, _ ->
            listOf(
                SubtitleCue(startMs = 500L, endMs = 2800L, text = "Wait for me at the palace gate."),
                SubtitleCue(startMs = 3100L, endMs = 5900L, text = "I will never let anyone hurt you again.")
            )
        }
        try {
            val res = OfflineSubtitleGenerator.generateEnglishSubtitlesForDownload(
                mediaDir = mediaRoot,
                videoId = videoId,
                epNum = epNum,
                forceRegenerate = true
            )
            assertTrue("Expected offline CC generation to succeed", res.isSuccess)
            val savedCues = OfflineSubtitleGenerator.loadSavedSubtitles(mediaRoot, videoId, epNum)
            assertEquals(2, savedCues.size)
            assertEquals("Wait for me at the palace gate.", savedCues[0].text)
            assertTrue(File(epDir, "subtitles_en.vtt").exists())
        } finally {
            OfflineSubtitleGenerator.testTranscriberOverride = null
            epDir.deleteRecursively()
        }
    }

    @Test
    fun generateOfflineEnglishSubtitlesResolvesEpisodeMp4AndAes128Hls() = runBlocking {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        val repo = AuraRepository(ctx, accountKey = "offline_cc_aes_test")
        val mediaRoot = repo.offlineMediaDir()

        // 1. Verify exact AuraApiClient filename (`episode.mp4`) resolves cleanly
        val mp4VideoId = 8843
        val mp4EpDir = File(mediaRoot, "${mp4VideoId}_ep1").apply { mkdirs() }
        val episodeMp4 = File(mp4EpDir, "episode.mp4")
        episodeMp4.writeBytes(ByteArray(2048) { (it % 97).toByte() })

        OfflineSubtitleGenerator.testTranscriberOverride = { payloadFile, _ ->
            assertTrue("Expected episode.mp4 or extracted m4a payload", payloadFile.exists() && payloadFile.length() > 0L)
            listOf(SubtitleCue(startMs = 200L, endMs = 2200L, text = "We need to leave before dawn."))
        }
        try {
            val mp4Res = OfflineSubtitleGenerator.generateEnglishSubtitlesForDownload(
                mediaDir = mediaRoot,
                videoId = mp4VideoId,
                epNum = 1,
                forceRegenerate = true
            )
            assertTrue("Expected episode.mp4 CC generation to succeed", mp4Res.isSuccess)
            assertEquals("We need to leave before dawn.", mp4Res.getOrNull()?.firstOrNull()?.text)
        } finally {
            OfflineSubtitleGenerator.testTranscriberOverride = null
            mp4EpDir.deleteRecursively()
        }

        // 2. Verify AES-128 encrypted HLS decryption + concatenation for offline CC
        val hlsVideoId = 8844
        val hlsEpDir = File(mediaRoot, "${hlsVideoId}_ep2").apply { mkdirs() }
        val keyBytes = ByteArray(16) { (it + 10).toByte() }
        val ivHex = "00000000000000000000000000000005"
        val ivBytes = OfflineSubtitleGenerator.hexTo16ByteIv(ivHex)
        assertEquals(5, OfflineSubtitleGenerator.sequenceToIv(5L)[15].toInt())

        val plainTs = ByteArray(188 * 4) { idx -> if (idx % 188 == 0) 0x47.toByte() else (idx and 0x7F).toByte() }
        val cipher = javax.crypto.Cipher.getInstance("AES/CBC/PKCS5Padding").apply {
            init(
                javax.crypto.Cipher.ENCRYPT_MODE,
                javax.crypto.spec.SecretKeySpec(keyBytes, "AES"),
                javax.crypto.spec.IvParameterSpec(ivBytes)
            )
        }
        val encryptedSeg = cipher.doFinal(plainTs)
        File(hlsEpDir, "key_0.key").writeBytes(keyBytes)
        File(hlsEpDir, "seg_0.ts").writeBytes(encryptedSeg)
        File(hlsEpDir, "index.m3u8").writeText(
            """
            #EXTM3U
            #EXT-X-VERSION:3
            #EXT-X-MEDIA-SEQUENCE:5
            #EXT-X-KEY:METHOD=AES-128,URI="key_0.key",IV=0x$ivHex
            #EXTINF:4.0,
            seg_0.ts
            #EXT-X-ENDLIST
            """.trimIndent()
        )

        var seenPayloadBytes: ByteArray? = null
        OfflineSubtitleGenerator.testTranscriberOverride = { payloadFile, mimeType ->
            seenPayloadBytes = payloadFile.readBytes()
            assertEquals("video/mp2t", mimeType)
            listOf(SubtitleCue(startMs = 400L, endMs = 2600L, text = "The truth is finally out."))
        }
        try {
            val hlsRes = OfflineSubtitleGenerator.generateEnglishSubtitlesForDownload(
                mediaDir = mediaRoot,
                videoId = hlsVideoId,
                epNum = 2,
                forceRegenerate = true
            )
            assertTrue("Expected AES-128 HLS CC generation to succeed", hlsRes.isSuccess)
            assertTrue(
                "Decrypted concatenated TS payload must match original plaintext",
                plainTs.contentEquals(seenPayloadBytes)
            )
            val leftoverTempFiles = hlsEpDir.listFiles()?.filter { it.name.startsWith("temp_cc_") }.orEmpty()
            assertTrue("Temp CC extraction files must be cleaned up", leftoverTempFiles.isEmpty())
        } finally {
            OfflineSubtitleGenerator.testTranscriberOverride = null
            hlsEpDir.deleteRecursively()
        }
    }

    @Test
    fun detectBakedLetterboxZoomHandlesTvRangeBlackAndCaptionRowsInsideBottomBar() {
        val bmp = android.graphics.Bitmap.createBitmap(48, 96, android.graphics.Bitmap.Config.ARGB_8888)
        for (y in 0 until 96) {
            val isTopBar = y < 18
            val isBottomBar = y >= 78
            val isThinCaptionInBottomBar = y == 85
            val color = when {
                isThinCaptionInBottomBar -> android.graphics.Color.WHITE
                isTopBar || isBottomBar -> android.graphics.Color.rgb(22, 22, 24)
                else -> android.graphics.Color.rgb(175, 130, 95)
            }
            for (x in 0 until 48) {
                bmp.setPixel(x, y, color)
            }
        }
        val zoom = com.aurastream.app.ui.screens.detectBakedLetterboxZoom(bmp)
        assertTrue("Expected zoom > 1.35f for TV-range black bars with bottom caption row, got $zoom", zoom > 1.35f)
    }

    @Test
    fun dramaTranslatorFormatsHighCjkDescriptionsWithoutDiscardingPhraseTranslations() {
        val desc = "离婚后，她逆袭成为女帝，这剧情真的太好看了"
        val formatted = DramaTranslator.formatDramaDesc(desc)
        assertFalse("Formatted description must contain zero CJK characters: $formatted", DramaTranslator.containsCjk(formatted))
        assertTrue("Expected meaningful English translation in description: $formatted", formatted.length > 10)
    }

    @Test
    fun parsePlaybackJsonParsesMillisecondSubtitlesAndTranslatesCjkText() {
        val json = """
            {
              "playback": {
                "title": "妇科圣手",
                "duration": 95,
                "video_url": "https://cdn.example.com/stream.m3u8",
                "subtitles": [
                  {
                    "startMs": 1500,
                    "endMs": 4200,
                    "caption": "这剧情在好几个地方看过"
                  },
                  {
                    "start_sec": 5.0,
                    "end_sec": 8.0,
                    "line": "男主好帅，剧情好看"
                  }
                ]
              }
            }
        """.trimIndent()

        val info = AuraApiClient.parsePlaybackJson(9601, 1, json)
        assertNotNull("Expected valid PlayInfo", info)
        requireNotNull(info)
        assertEquals("The Gynecology Master", info.title)
        assertEquals(2, info.subtitles.size)
        assertEquals(1.5f, info.subtitles[0].startSec, 0.01f)
        assertEquals(4.2f, info.subtitles[0].endSec, 0.01f)
        assertEquals("I've seen this plot in several places", info.subtitles[0].text)
        assertEquals(5.0f, info.subtitles[1].startSec, 0.01f)
        assertEquals(8.0f, info.subtitles[1].endSec, 0.01f)
        assertFalse("Subtitle line must contain zero CJK characters", DramaTranslator.containsCjk(info.subtitles[1].text))
    }

    @Test
    fun applyTranslationDeltaPatchesPlayInfoCacheAndInvalidatesApiMemoryCache() {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        val repo = AuraRepository(ctx, accountKey = "delta_playinfo_test")
        val vm = AuraViewModel(repo)

        // Populate memoryCache via reflection to verify invalidateTranslatedMemoryCache() clears it cleanly
        val memField = AuraApiClient::class.java.getDeclaredField("memoryCache").apply { isAccessible = true }
        @Suppress("UNCHECKED_CAST")
        val memMap = memField.get(AuraApiClient) as java.util.concurrent.ConcurrentHashMap<String, Pair<Long, Any>>
        memMap["test_stale_catalog_key"] = (System.currentTimeMillis() + 60_000L) to "stale_entry"
        assertTrue(AuraApiClient.apiCacheEntryCount() >= 1)
        AuraApiClient.invalidateTranslatedMemoryCache()
        assertEquals(0, AuraApiClient.apiCacheEntryCount())

        val key = "9602:1"
        val uiStateField = AuraViewModel::class.java.getDeclaredField("_uiState").apply { isAccessible = true }
        @Suppress("UNCHECKED_CAST")
        val mutableState = uiStateField.get(vm) as kotlinx.coroutines.flow.MutableStateFlow<com.aurastream.app.ui.AuraUiState>
        mutableState.value = mutableState.value.copy(
            playInfoCache = mapOf(
                key to PlayInfo(
                    id = 9602,
                    epNum = 1,
                    duration = 80,
                    title = "Xinghe Bazong Fallback",
                    videoUrl = "https://cdn.example.com/ep1.m3u8",
                    subtitles = listOf(SubtitleCue(startSec = 1f, endSec = 3f, text = "Raw Fallback Line"))
                )
            )
        )

        val delta = TranslationBatchDelta(
            rawToTranslated = emptyMap(),
            fallbackToTranslated = mapOf(
                "Xinghe Bazong Fallback" to "Starlight CEO Awakening",
                "Raw Fallback Line" to "Do not underestimate me."
            )
        )
        vm.applyTranslationDelta(delta)

        val updated = vm.uiState.value.playInfoCache[key]
        assertNotNull(updated)
        assertEquals("Starlight CEO Awakening", updated?.title)
        assertEquals("Do not underestimate me.", updated?.subtitles?.firstOrNull()?.text)
    }

    @Test
    fun viewModelNormalizesRestoredPendingAndMergedVaultTitles() = runBlocking {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        val sourceRepo = AuraRepository(ctx, accountKey = "source_cjk_vault")
        val epDir = File(sourceRepo.offlineMediaDir(), "7702_ep2").apply { mkdirs() }
        val epFile = File(epDir, "episode.mp4").apply {
            writeBytes(ByteArray(2048) { (it % 113).toByte() })
        }
        try {
            sourceRepo.saveVaultState(
                PersistedVaultState(
                    history = listOf(
                        WatchProgress(
                            id = 7701,
                            ep = 1,
                            t = 12,
                            dur = 90,
                            at = 1000L,
                            title = "无奸道",
                            cover = ""
                        )
                    ),
                    offlineEpisodes = listOf(
                        OfflineEpisode(
                            videoId = 7702,
                            epNum = 2,
                            title = "冬情",
                            epTitle = "EP 2",
                            cover = "",
                            videoUrl = "file://${epFile.absolutePath}",
                            sizeBytes = epFile.length()
                        )
                    )
                )
            )

            val targetRepo = AuraRepository(ctx, accountKey = "target_merged_vault")
            targetRepo.saveVaultState(
                PersistedVaultState(
                    pendingDownloads = listOf(
                        PendingDownloadTask(
                            videoId = 7703,
                            epNum = 1,
                            title = "妇科圣手",
                            cover = "",
                            userPaused = true
                        )
                    )
                )
            )

            val vm = AuraViewModel(targetRepo, pendingMergeAccountKey = "source_cjk_vault")
            val pendingTitle = vm.uiState.value.activeDownloads["7703:1"]?.title.orEmpty()
            assertEquals("The Gynecology Master - EP 1", pendingTitle)

            var mergedReady = false
            for (i in 0 until 25) {
                val hasHistory = vm.uiState.value.history.any { it.id == 7701 }
                val hasOffline = vm.uiState.value.offlineEpisodes.any { it.videoId == 7702 }
                if (hasHistory && hasOffline) {
                    mergedReady = true
                    break
                }
                delay(100L)
            }
            assertTrue("Expected pendingMergeAccountKey vault merge to complete", mergedReady)
            assertEquals("Path of Deception", vm.uiState.value.history.first { it.id == 7701 }.title)
            assertEquals("Winter Passion", vm.uiState.value.offlineEpisodes.first { it.videoId == 7702 }.title)
        } finally {
            epDir.deleteRecursively()
        }
    }
}
