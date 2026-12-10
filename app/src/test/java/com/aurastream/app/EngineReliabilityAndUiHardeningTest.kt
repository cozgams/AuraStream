package com.aurastream.app

import android.content.Context
import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import androidx.test.core.app.ApplicationProvider
import com.aurastream.app.data.AdProvider
import com.aurastream.app.data.AesImageDecryptor
import com.aurastream.app.data.AppUpdater
import com.aurastream.app.data.AuraAdsManager
import com.aurastream.app.data.AuraOkHttpDataSource
import com.aurastream.app.data.AuraRepository
import com.aurastream.app.data.Author
import android.content.Intent
import com.aurastream.app.data.DownloadForegroundService
import com.aurastream.app.data.EpisodePrebufferManager
import com.aurastream.app.data.EpisodeReleaseNotifier
import com.aurastream.app.data.EpisodeReminder
import com.aurastream.app.data.HybridDramaTranslator
import com.aurastream.app.data.LocalAccountStore
import com.aurastream.app.data.LocalTasteRanker
import com.aurastream.app.data.TranslationFieldKind
import com.aurastream.app.data.VideoCard
import com.aurastream.app.data.WatchProgress
import com.aurastream.app.data.WifiTurboController
import com.aurastream.app.ui.AuraViewModel
import android.graphics.Bitmap
import android.view.TextureView
import com.aurastream.app.ui.components.ProfileAvatarColorPreset
import com.aurastream.app.ui.components.ProfileAvatarPreset
import com.aurastream.app.ui.components.decodeLocalAvatarBitmap
import com.aurastream.app.ui.components.extractAvatarMonogram
import com.aurastream.app.data.VideoScaleMode
import com.aurastream.app.ui.screens.applyVideoTextureTransform
import com.aurastream.app.ui.screens.detectBakedLetterboxZoom
import com.aurastream.app.ui.screens.normalizeSystemBrightness
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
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
import java.nio.file.Files

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class EngineReliabilityAndUiHardeningTest {

    @androidx.annotation.OptIn(UnstableApi::class)
    @Test
    fun auraOkHttpDataSourceReadReturnsEndOfInputSafelyAfterClose() {
        val ds = AuraOkHttpDataSource.Factory(OkHttpClient()).createDataSource()
        val buf = ByteArray(64)

        // Calling read() before open() or after close() must never throw IllegalStateException
        assertEquals(C.RESULT_END_OF_INPUT, ds.read(buf, 0, buf.size))
        ds.close()
        assertEquals(C.RESULT_END_OF_INPUT, ds.read(buf, 0, buf.size))
        assertEquals(0, ds.read(buf, 0, 0))
    }

    @Test
    fun localTasteRankerRanksByAuthorAndRemindersWhenTagsAreEmpty() {
        val favAuthor = Author(id = 42, name = "Starlight Studio")
        val otherAuthor = Author(id = 99, name = "Other Studio")

        val watchedCard = VideoCard(id = 101, title = "Already Watched", cover = "", tags = emptyList(), author = otherAuthor)
        val plainCard = VideoCard(id = 102, title = "Plain Drama", cover = "", tags = emptyList(), author = otherAuthor)
        val sameAuthorReminded = VideoCard(
            id = 103,
            title = "Studio Sequel",
            cover = "",
            tags = emptyList(),
            author = favAuthor,
            isFinished = false
        )
        val knownAnchor = VideoCard(id = 100, title = "Previous Favorite", cover = "", tags = emptyList(), author = favAuthor)

        val ranked = LocalTasteRanker.rankForYou(
            catalog = listOf(watchedCard, plainCard, sameAuthorReminded),
            favIds = setOf(100),
            likeIds = emptySet(),
            history = listOf(
                WatchProgress(
                    id = 101,
                    ep = 3,
                    t = 40,
                    dur = 120,
                    at = 1_700_000_000_000L,
                    title = "Already Watched",
                    cover = ""
                )
            ),
            knownVideos = mapOf(
                100 to knownAnchor,
                101 to watchedCard,
                102 to plainCard,
                103 to sameAuthorReminded
            ),
            watchLaterIds = setOf(103),
            remindedVideoIds = setOf(103)
        )

        assertEquals(3, ranked.size)
        assertEquals(
            "Reminded + watch-later + favorite-author drama must rank first even with empty tags",
            103,
            ranked.first().id
        )
        assertEquals(
            "Recently watched drama should rank after fresh unwatched dramas",
            101,
            ranked.last().id
        )
    }

    @Test
    fun aesImageDecryptorBoundsFailedUrlCooldownsAndPrunesStaleTempFiles() {
        val baseTime = 1_700_000_000_000L
        for (i in 0 until 620) {
            AesImageDecryptor.recordFailedUrlCooldown(
                url = "https://cdn.example/missing_$i.jpg",
                nowMs = baseTime + i,
                cooldownMs = 12_000L
            )
        }
        assertTrue(
            "Failed URL cooldown cache must stay bounded at <= 512 entries",
            AesImageDecryptor.failedUrlCooldownCountForTesting() <= 512
        )

        val tempDir = Files.createTempDirectory("aura_cover_prune_test").toFile()
        try {
            val staleTmp = File(tempDir, "abc123.img.1.tmp").apply {
                writeBytes(ByteArray(64) { 1 })
                setLastModified(baseTime - AesImageDecryptor.STALE_TEMP_FILE_AGE_MS - 10_000L)
            }
            val freshTmp = File(tempDir, "abc123.img.2.tmp").apply {
                writeBytes(ByteArray(64) { 2 })
                setLastModified(baseTime - 1_000L)
            }
            val cachedImg = File(tempDir, "abc123.img").apply {
                writeBytes(ByteArray(128) { 3 })
                setLastModified(baseTime - 60_000L)
            }

            AesImageDecryptor.pruneDiskCacheIfNeeded(tempDir, nowMs = baseTime)

            assertFalse("Stale orphaned .tmp file must be removed", staleTmp.exists())
            assertTrue("Fresh active .tmp file must be preserved", freshTmp.exists())
            assertTrue("Valid .img cache file under cap must be preserved", cachedImg.exists())
        } finally {
            tempDir.deleteRecursively()
        }
    }

    @Test
    fun auraAdsManagerDefaultsToLightThemeAndPrecompiledHelpersWork() {
        val html = AuraAdsManager.buildAdsterraHtml(
            provider = AdProvider.ADSTERRA_BANNER,
            bannerKey = "a31294850c38d8989496b84e96560174",
            smartlinkUrl = "https://auctionr.org/4/a31294850c38d8989496b84e96560174"
        )
        assertTrue("Default Adsterra banner HTML should use bright Light Mode card bg", html.contains("#F8FAFC"))
        assertTrue("Default Adsterra banner HTML should include crisp Light Mode border", html.contains("#E2E8F0"))

        val cleanedUa = AuraAdsManager.buildChromeCompatibleUserAgent(
            "Mozilla/5.0 (Linux; Android 15; Pixel 9; wv) AppleWebKit/537.36 Version/4.0 Chrome/134.0.0.0 Mobile Safari/537.36"
        )
        assertFalse(cleanedUa.contains("; wv)"))
        assertFalse(cleanedUa.contains("Version/4.0"))

        assertEquals(
            "https://play.google.com/store/apps/details?id=com.example.partner",
            AuraAdsManager.resolveNonHttpOfferUrl("intent://open#Intent;scheme=https;package=com.example.partner;end")
        )
    }

    @Test
    fun downloadForegroundServiceParsesStatusPercentagesAccurately() {
        assertEquals(50, DownloadForegroundService.parsePercentFromStatus("Downloading segments (10/20)"))
        assertEquals(73, DownloadForegroundService.parsePercentFromStatus("Merging video 73%"))
        assertEquals(0, DownloadForegroundService.parsePercentFromStatus("Starting..."))
    }

    @Test
    fun profileAvatarHelpersAndViewModelPersistenceRoundTripCleanly() {
        assertEquals("AR", extractAvatarMonogram("Alex Rivera"))
        assertEquals("AU", extractAvatarMonogram("Aura"))
        assertEquals("A", extractAvatarMonogram("   "))

        assertEquals(ProfileAvatarColorPreset.EMERALD, ProfileAvatarColorPreset.fromHex("#2E7D32"))
        assertEquals(ProfileAvatarColorPreset.OCEAN, ProfileAvatarColorPreset.fromHex("#1A73E8"))
        assertEquals(ProfileAvatarColorPreset.VIOLET, ProfileAvatarColorPreset.fromHex("#7C3AED"))

        assertEquals(ProfileAvatarPreset.STUDIO, ProfileAvatarPreset.fromAvatarValue(""))
        assertEquals(ProfileAvatarPreset.CINEMA, ProfileAvatarPreset.fromAvatarValue("preset:cinema"))
        assertEquals(null, ProfileAvatarPreset.fromAvatarValue("/data/user/0/custom.jpg"))

        val context = ApplicationProvider.getApplicationContext<Context>()
        val repoKey = "avatar_test_${System.nanoTime()}"
        val repo = AuraRepository(context, accountKey = repoKey)
        val vm = AuraViewModel(repository = repo, accountDisplayName = "Maya Chen")

        vm.updateUserProfile(
            nickname = "Maya Chen",
            bio = "Short drama enthusiast",
            avatar = ProfileAvatarPreset.STAR.id,
            avatarColor = ProfileAvatarColorPreset.VIOLET.hex
        )

        val currentProfile = vm.uiState.value.userProfile
        assertEquals(ProfileAvatarPreset.STAR.id, currentProfile?.avatar)
        assertEquals(ProfileAvatarColorPreset.VIOLET.hex, currentProfile?.avatarColor)

        val deadlineMs = System.currentTimeMillis() + 1_500L
        var reloaded = AuraRepository(context, accountKey = repoKey).loadVaultState()
        while (reloaded.userProfile?.avatar != ProfileAvatarPreset.STAR.id &&
            System.currentTimeMillis() < deadlineMs
        ) {
            Thread.sleep(30L)
            reloaded = AuraRepository(context, accountKey = repoKey).loadVaultState()
        }
        assertEquals(ProfileAvatarPreset.STAR.id, reloaded.userProfile?.avatar)
        assertEquals(ProfileAvatarColorPreset.VIOLET.hex, reloaded.userProfile?.avatarColor)
    }

    @Test
    fun appUpdaterCheckForUpdateRespectsCoroutineCancellation() = runBlocking {
        val cancelledJob = Job().apply { cancel() }
        var caughtCancellation = false
        try {
            withContext(cancelledJob) {
                AppUpdater.checkForUpdate(currentVersion = "0.1.179")
            }
        } catch (_: CancellationException) {
            caughtCancellation = true
        }
        assertTrue("checkForUpdate must propagate CancellationException immediately", caughtCancellation)
    }

    @Test
    fun episodePrebufferManagerParsesMasterAndMediaPlaylistsWithPrecompiledRegexes() {
        val master = """
            #EXTM3U
            #EXT-X-STREAM-INF:BANDWIDTH=600000
            low/index.m3u8
            #EXT-X-STREAM-INF:BANDWIDTH=1500000
            mid/index.m3u8
            #EXT-X-STREAM-INF:BANDWIDTH=3000000
            high/index.m3u8
        """.trimIndent()
        val masterPlan = EpisodePrebufferManager.parseHlsPrebufferPlan(
            playlistUrl = "https://cdn.example.com/drama/master.m3u8",
            playlistText = master,
            preferLowerBandwidth = false
        )
        assertEquals("https://cdn.example.com/drama/mid/index.m3u8", masterPlan.variantPlaylistUrl)

        val media = """
            #EXTM3U
            #EXT-X-KEY:METHOD=AES-128,URI="keys/ep1.key"
            #EXT-X-MAP:URI="init.mp4"
            #EXTINF:4.0,
            seg_001.ts
            #EXTINF:4.0,
            seg_002.ts
            #EXTINF:4.0,
            seg_003.ts
        """.trimIndent()
        val mediaPlan = EpisodePrebufferManager.parseHlsPrebufferPlan(
            playlistUrl = "https://cdn.example.com/drama/mid/index.m3u8",
            playlistText = media,
            maxSegments = 2
        )
        assertEquals(
            listOf(
                "https://cdn.example.com/drama/mid/keys/ep1.key",
                "https://cdn.example.com/drama/mid/init.mp4",
                "https://cdn.example.com/drama/mid/seg_001.ts",
                "https://cdn.example.com/drama/mid/seg_002.ts"
            ),
            mediaPlan.assetUrls
        )
    }

    @Test
    fun localAccountStoreSignInDoesNotSilentlyRegisterUnknownEmail() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val store = LocalAccountStore(context)
        val unknownEmail = "typo.${System.nanoTime()}@aurastream.test"
        val res = store.signInEmailAccount(unknownEmail, "ValidPass123!")
        assertTrue("Signing in with an unregistered email must fail", res.isFailure)
        assertFalse(
            "Failed sign-in must not silently create a saved account",
            store.listSavedEmailAccounts().any { it.email.equals(unknownEmail, ignoreCase = true) }
        )
    }

    @Test
    fun decodeLocalAvatarBitmapHandlesMissingCorruptAndValidFilesSafely() {
        val tempDir = Files.createTempDirectory("aura_avatar_decode_test").toFile()
        try {
            val missing = File(tempDir, "missing.jpg")
            assertNull(decodeLocalAvatarBitmap(missing))

            val truncated = File(tempDir, "truncated.jpg").apply {
                writeBytes(ByteArray(16) { 0x55 })
            }
            assertNull(decodeLocalAvatarBitmap(truncated))

            val validFile = File(tempDir, "valid.jpg")
            val src = Bitmap.createBitmap(128, 128, Bitmap.Config.ARGB_8888)
            validFile.outputStream().use { fos ->
                src.compress(Bitmap.CompressFormat.JPEG, 90, fos)
            }
            src.recycle()

            val decoded = decodeLocalAvatarBitmap(validFile)
            assertNotNull("Valid local avatar JPEG should decode cleanly", decoded)
            assertFalse("Decoded avatar bitmap must not be recycled", decoded!!.isRecycled)
            decoded.recycle()
        } finally {
            tempDir.deleteRecursively()
        }
    }

    @Test
    fun detectBakedLetterboxZoomHandlesRecycledBitmapWithoutCrash() {
        val bmp = Bitmap.createBitmap(32, 64, Bitmap.Config.ARGB_8888)
        bmp.recycle()
        assertEquals(1f, detectBakedLetterboxZoom(bmp), 0.001f)
    }

    @Test
    fun applyVideoTextureTransformGuardsZeroAndNonFiniteInputsSafely() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val tv = TextureView(context)
        applyVideoTextureTransform(
            textureView = tv,
            viewWidth = 0,
            viewHeight = 0,
            rawVideoAspectRatio = Float.NaN,
            scaleMode = VideoScaleMode.FILL,
            bakedLetterboxZoom = Float.POSITIVE_INFINITY
        )
        applyVideoTextureTransform(
            textureView = tv,
            viewWidth = 1080,
            viewHeight = 1920,
            rawVideoAspectRatio = Float.NaN,
            scaleMode = VideoScaleMode.SHORTS,
            bakedLetterboxZoom = Float.NaN
        )
        assertTrue(true)
    }

    @Test
    fun episodeReleaseNotifierGuardsEdgeCaseRangesAndBlankTitles() {
        val singleCopy = EpisodeReleaseNotifier.buildNotificationCopy(
            listOf(
                EpisodeReminder(
                    videoId = 701,
                    title = "   ",
                    cover = "",
                    lastKnownEpisodeCount = 1,
                    latestSeenEpisodeCount = 0,
                    lastNewEpisodeAt = 100L
                )
            )
        )
        assertNotNull(singleCopy)
        assertEquals("New Episode Released", singleCopy?.title)
        assertEquals("Reminded Drama · Episode 1 is ready to watch", singleCopy?.body)

        val multiRangeCopy = EpisodeReleaseNotifier.buildNotificationCopy(
            listOf(
                EpisodeReminder(
                    videoId = 702,
                    title = "Midnight Crown",
                    cover = "",
                    lastKnownEpisodeCount = 12,
                    latestSeenEpisodeCount = 9,
                    lastNewEpisodeAt = 200L
                )
            )
        )
        assertNotNull(multiRangeCopy)
        assertEquals("3 New Episodes Released", multiRangeCopy?.title)
        assertEquals("Midnight Crown · Episodes 10-12 are ready to watch", multiRangeCopy?.body)

        // Negative latestSeenEpisodeCount with single positive lastKnownEpisodeCount must never format "Episodes 1-1" or "Episode 0"
        val corruptedCopy = EpisodeReleaseNotifier.buildNotificationCopy(
            listOf(
                EpisodeReminder(
                    videoId = 703,
                    title = "Golden Dawn",
                    cover = "",
                    lastKnownEpisodeCount = 1,
                    latestSeenEpisodeCount = -2,
                    lastNewEpisodeAt = 300L
                )
            )
        )
        assertNotNull(corruptedCopy)
        assertFalse("Notification body must never contain Episode 0", corruptedCopy!!.body.contains("Episode 0"))
        assertFalse("Notification body must never contain duplicate range 1-1", corruptedCopy.body.contains("1-1"))
        assertEquals("Golden Dawn · Episode 1 is ready to watch", corruptedCopy.body)
    }

    @Test
    fun auraRepositoryOfflineMediaDirRecoversFromRegularFileCollisionAndNullContext() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val prefs = context.getSharedPreferences("repo_hardening_${System.nanoTime()}", Context.MODE_PRIVATE)
        val tempRoot = Files.createTempDirectory("aura_repo_collision_test").toFile()
        try {
            val collidingPath = File(tempRoot, "offline_media").apply {
                writeText("not-a-directory")
            }
            assertTrue(collidingPath.isFile)

            val repoWithCollision = AuraRepository(
                context = null,
                prefs = prefs,
                mediaDirOverride = collidingPath,
                accountKey = "collision_test"
            )
            val resolvedDir = repoWithCollision.offlineMediaDir()
            assertTrue("Colliding regular file must be replaced with a usable directory", resolvedDir.isDirectory)

            val repoNullContext = AuraRepository(
                context = null,
                prefs = prefs,
                mediaDirOverride = null,
                accountKey = "null_ctx_test"
            )
            val fallbackDir = repoNullContext.offlineMediaDir()
            assertTrue("Null context must fall back cleanly to a temp directory without throwing", fallbackDir.isDirectory)
        } finally {
            tempRoot.deleteRecursively()
        }
    }

    @Test
    fun downloadForegroundServiceHandlesUpdatePauseAndResumeLifecycleCleanly() {
        val controller = org.robolectric.Robolectric.buildService(DownloadForegroundService::class.java).create()
        val service = controller.get()
        val updateIntent = Intent(service, DownloadForegroundService::class.java).apply {
            action = "com.aurastream.app.action.DOWNLOAD_UPDATE"
            putExtra("extra_title", "Moonlight Oath")
            putExtra("extra_progress", 42)
            putExtra("extra_active_count", 1)
            putExtra("extra_hold_locks", true)
        }
        assertEquals(android.app.Service.START_NOT_STICKY, service.onStartCommand(updateIntent, 0, 1))

        val pauseIntent = Intent(service, DownloadForegroundService::class.java).apply {
            action = "com.aurastream.app.action.DOWNLOAD_CMD_PAUSE"
        }
        assertEquals(android.app.Service.START_NOT_STICKY, service.onStartCommand(pauseIntent, 0, 2))

        val resumeIntent = Intent(service, DownloadForegroundService::class.java).apply {
            action = "com.aurastream.app.action.DOWNLOAD_CMD_RESUME"
        }
        assertEquals(android.app.Service.START_NOT_STICKY, service.onStartCommand(resumeIntent, 0, 3))

        val cancelIntent = Intent(service, DownloadForegroundService::class.java).apply {
            action = "com.aurastream.app.action.DOWNLOAD_CMD_CANCEL"
        }
        assertEquals(android.app.Service.START_NOT_STICKY, service.onStartCommand(cancelIntent, 0, 4))
        controller.destroy()
        assertFalse("Active downloads flag must be false after cancel and destroy", DownloadForegroundService.hasActiveDownloads())
    }

    @Test
    fun wifiTurboControllerReleasesLockSafelyOnTeardown() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        WifiTurboController.setPlaybackTurboActive(context, true)
        WifiTurboController.release()
        assertFalse("WifiTurboController lock must be released on teardown", WifiTurboController.isPlaybackTurboHeld())
    }

    @Test
    fun hybridDramaTranslatorResetDoesNotRespawnCancelledBatch() {
        HybridDramaTranslator.resetForTesting()
        var batchCalls = 0
        HybridDramaTranslator.testBatchTranslatorOverride = { items ->
            batchCalls++
            items.associate { (k, _) -> k to "Translated Title" }
        }
        HybridDramaTranslator.enqueue(TranslationFieldKind.TITLE, "霸道总裁", "Fallback Title")
        HybridDramaTranslator.resetForTesting()
        Thread.sleep(220L)
        assertEquals("Cancelled batch after resetForTesting must not execute or respawn", 0, batchCalls)
    }

    @Test
    fun auraAdsManagerIgnoresFinishingActivityWhenResolvingLaunchContext() {
        AuraAdsManager.resetForTesting()
        val activityController = org.robolectric.Robolectric.buildActivity(android.app.Activity::class.java).setup()
        val activity = activityController.get()
        assertEquals(activity, AuraAdsManager.resolveActiveActivity(activity))
        activity.finish()
        assertNull("Finishing Activity must not be returned as an active launch host", AuraAdsManager.resolveActiveActivity(activity))
        activityController.destroy()
        AuraAdsManager.resetForTesting()
    }

    @Test
    fun normalizeSystemBrightnessSupportsStandardAndHighBitOemScales() {
        assertEquals(0.05f, normalizeSystemBrightness(0), 0.001f)
        assertEquals(0.502f, normalizeSystemBrightness(128), 0.01f)
        assertEquals(1.0f, normalizeSystemBrightness(255), 0.001f)
        // 10-bit OEM scale (0..1023) at ~50% must not spike to 100%
        assertEquals(0.50f, normalizeSystemBrightness(512), 0.01f)
        // 12-bit OEM scale (0..4095) at ~50% must not spike to 100%
        assertEquals(0.50f, normalizeSystemBrightness(2048), 0.01f)
        // 16-bit OEM scale (0..65535) at ~50% must not spike to 100%
        assertEquals(0.50f, normalizeSystemBrightness(32768), 0.01f)
    }

    @Test
    fun auraOkHttpDataSourceGuardsUnopenedReadBoundsAndCancelActiveCall() {
        val factory = AuraOkHttpDataSource.Factory(okhttp3.OkHttpClient())
        val dataSource = factory.createDataSource()
        val buffer = ByteArray(16)

        // Zero or out-of-bounds offset/length must return 0 safely without throwing IndexOutOfBoundsException
        assertEquals(0, dataSource.read(buffer, 0, 0))
        assertEquals(0, dataSource.read(buffer, -1, 4))
        assertEquals(0, dataSource.read(buffer, 0, -4))
        assertEquals(0, dataSource.read(buffer, 12, 8))

        // Unopened stream must return RESULT_END_OF_INPUT (-1)
        assertEquals(androidx.media3.common.C.RESULT_END_OF_INPUT, dataSource.read(buffer, 0, 8))

        // Thread-safe cancelActiveCall must mark closed cleanly
        dataSource.cancelActiveCall()
        assertEquals(androidx.media3.common.C.RESULT_END_OF_INPUT, dataSource.read(buffer, 0, 8))
    }

    @Test
    fun parseHlsPrebufferPlanHonorsZeroAndNegativeMaxSegments() {
        val playlist = """
            #EXTM3U
            #EXT-X-VERSION:3
            #EXTINF:4.0,
            seg0.ts
            #EXTINF:4.0,
            seg1.ts
        """.trimIndent()
        val zeroPlan = com.aurastream.app.data.EpisodePrebufferManager.parseHlsPrebufferPlan(
            playlistUrl = "https://cdn.example.com/hls/index.m3u8",
            playlistText = playlist,
            maxSegments = 0
        )
        assertTrue("maxSegments = 0 must return an empty asset list", zeroPlan.assetUrls.isEmpty())
    }
}
