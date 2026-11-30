package com.aurastream.app

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.aurastream.app.data.AppUpdater
import com.aurastream.app.data.AuraRepository
import com.aurastream.app.data.DeviceMemoryProfile
import com.aurastream.app.data.OfflineEpisode
import com.aurastream.app.data.PersistedVaultState
import com.aurastream.app.data.VideoCard
import com.aurastream.app.data.extractSeasonBaseTitle
import com.aurastream.app.ui.AuraViewModel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.io.FileOutputStream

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
}
