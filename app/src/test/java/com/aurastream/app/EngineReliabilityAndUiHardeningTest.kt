package com.aurastream.app

import android.content.Context
import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import androidx.test.core.app.ApplicationProvider
import com.aurastream.app.data.AdProvider
import com.aurastream.app.data.AesImageDecryptor
import com.aurastream.app.data.AppLockManager
import com.aurastream.app.data.AppLockTimeout
import com.aurastream.app.data.AppUpdateInfo
import com.aurastream.app.data.AppUpdater
import com.aurastream.app.data.AuraAdsManager
import com.aurastream.app.data.AuraOkHttpDataSource
import com.aurastream.app.data.AuraRepository
import com.aurastream.app.data.Author
import android.content.Intent
import com.aurastream.app.data.DownloadForegroundService
import com.aurastream.app.data.PinVerifyResult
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
import android.media.ExifInterface
import android.view.TextureView
import com.aurastream.app.data.AuraApiClient
import com.aurastream.app.data.ProxyMode
import com.aurastream.app.ui.components.ProfileAvatarColorPreset
import com.aurastream.app.ui.components.ProfileAvatarPreset
import com.aurastream.app.ui.components.applyExifOrientationTransform
import com.aurastream.app.ui.components.decodeLocalAvatarBitmap
import com.aurastream.app.ui.components.extractAvatarMonogram
import com.aurastream.app.ui.components.pruneUnusedAvatarFiles
import com.aurastream.app.ui.components.resolveLocalAvatarFile
import com.aurastream.app.ui.components.safeSeedIndex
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

    @Test
    fun avatarMonogramExifRotationAndSafePruningWorkCleanly() {
        assertEquals("AL", extractAvatarMonogram("@alex"))
        assertEquals("1D", extractAvatarMonogram("#1 Drama!"))
        assertEquals("AR", extractAvatarMonogram("@alex _rivera"))

        val src = Bitmap.createBitmap(40, 20, Bitmap.Config.ARGB_8888)
        val rotated = applyExifOrientationTransform(src, ExifInterface.ORIENTATION_ROTATE_90)
        assertEquals(20, rotated.width)
        assertEquals(40, rotated.height)
        if (rotated !== src && !rotated.isRecycled) rotated.recycle()
        if (!src.isRecycled) src.recycle()

        val context = ApplicationProvider.getApplicationContext<Context>()
        val avatarsDir = File(context.filesDir, "avatars").apply { mkdirs() }
        val accountKey = "prune_${System.nanoTime()}"
        val safeKey = accountKey.replace(Regex("[^A-Za-z0-9_-]"), "_")
        val stale = File(avatarsDir, "avatar_${safeKey}_1000.jpg").apply { writeBytes(ByteArray(64) { 1 }) }
        val keep = File(avatarsDir, "avatar_${safeKey}_2000.jpg").apply { writeBytes(ByteArray(64) { 2 }) }
        val otherAccount = File(avatarsDir, "avatar_other_user_999.jpg").apply { writeBytes(ByteArray(64) { 3 }) }
        try {
            pruneUnusedAvatarFiles(context, accountKey, "file://${keep.absolutePath}")
            assertFalse("Stale avatar for same account must be deleted", stale.exists())
            assertTrue("Committed avatar must be preserved", keep.exists())
            assertTrue("Other account avatars must never be deleted", otherAccount.exists())
        } finally {
            stale.delete()
            keep.delete()
            otherAccount.delete()
        }
    }

    @Test
    fun auraApiClientMonotonicCacheTrimAndClientReconfigurationWorkSafely() {
        AuraApiClient.resetLine()
        AuraApiClient.clearApiCache(preserveActiveSessions = false)

        AuraApiClient.putMemoryCache("feed:expired", -100L, "old", maxEntries = 10)
        AuraApiClient.putMemoryCache("feed:fresh_1", 60_000L, "v1", maxEntries = 10)
        AuraApiClient.putMemoryCache("feed:fresh_2", 120_000L, "v2", maxEntries = 10)
        AuraApiClient.trimMemoryCache(maxEntries = 1)
        assertEquals(1, AuraApiClient.apiCacheEntryCount())

        AuraApiClient.setWifiTurboEnabled(false)
        AuraApiClient.setWifiTurboEnabled(true)
        AuraApiClient.setProxyConfig(ProxyMode.SYSTEM, "")
        assertEquals(0, AuraApiClient.apiCacheEntryCount())
        AuraApiClient.resetLine()
    }

    @Test
    fun viewModelSetMutedAndAdsPipSuppressionBehaveDeterministically() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val repo = AuraRepository(context, accountKey = "mute_test_${System.nanoTime()}")
        val vm = AuraViewModel(repository = repo, accountDisplayName = "Tester")

        vm.setMuted(true)
        assertTrue(vm.uiState.value.isMuted)
        vm.setMuted(false)
        assertFalse(vm.uiState.value.isMuted)

        AuraAdsManager.resetForTesting()
        AuraAdsManager.setPipModeState(true)
        val activityController = org.robolectric.Robolectric.buildActivity(android.app.Activity::class.java).setup()
        try {
            val suppressed = AuraAdsManager.onMeaningfulNavigation(
                activity = activityController.get(),
                isVideoScreen = false,
                isCleanViewOrLocked = false
            )
            assertFalse("Navigation ad trigger must be suppressed while PiP is active", suppressed)
        } finally {
            AuraAdsManager.setPipModeState(false)
            activityController.destroy()
            AuraAdsManager.resetForTesting()
        }
    }

    @Test
    fun appLockManagerPinPasskeyCooldownAndTimeoutBehaveDeterministically() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val prefs = context.getSharedPreferences("app_lock_test_${System.nanoTime()}", Context.MODE_PRIVATE)
        val lockManager = AppLockManager(context = null, prefs = prefs)

        // Default disabled
        assertFalse(lockManager.loadConfig().isEnabled)
        assertEquals(PinVerifyResult.NotConfigured, lockManager.verifyPin("1234"))

        // Invalid PIN lengths/chars rejected
        assertFalse(lockManager.setCustomPin("12"))
        assertFalse(lockManager.setCustomPin("12ab"))
        assertFalse(lockManager.setCustomPin("1234567"))

        // 4-digit & 6-digit PIN setup + verification
        assertTrue(lockManager.setCustomPin("2580"))
        assertTrue(lockManager.loadConfig().hasPinConfigured)
        assertTrue(lockManager.loadConfig().isEnabled)
        assertEquals(4, lockManager.loadConfig().pinLength)

        val now = 1_700_000_000_000L
        assertEquals(PinVerifyResult.Success, lockManager.verifyPin("2580", nowMs = now))

        // 5 consecutive wrong guesses trigger 30s lockout
        for (attempt in 1..4) {
            val res = lockManager.verifyPin("0000", nowMs = now + attempt)
            assertEquals(PinVerifyResult.WrongPin(5 - attempt), res)
        }
        val fifth = lockManager.verifyPin("0000", nowMs = now + 5)
        assertEquals(PinVerifyResult.LockedOut(10), fifth)
        // Even correct PIN is paused briefly during cooldown
        assertTrue(lockManager.verifyPin("2580", nowMs = now + 4_000L) is PinVerifyResult.LockedOut)
        // After cooldown expires, correct PIN succeeds and resets failure count
        assertEquals(PinVerifyResult.Success, lockManager.verifyPin("2580", nowMs = now + 11_000L))
        assertEquals(0, lockManager.loadConfig().failedAttempts)
        assertEquals(AppLockTimeout.ONE_MINUTE, lockManager.loadConfig().lockTimeout)

        // 6-digit PIN + phone passkey enrollment + auto-lock delay checks
        assertTrue(lockManager.setCustomPin("135790"))
        assertEquals(6, lockManager.loadConfig().pinLength)
        val passkeyFp = lockManager.ensurePhonePasskeyEnrolled()
        assertTrue(passkeyFp.isNotBlank())
        assertTrue(lockManager.verifyDevicePasskeyChallenge())

        lockManager.setLockTimeout(AppLockTimeout.ONE_MINUTE)
        lockManager.onAppBackgrounded(nowMs = now)
        assertFalse(
            "Must not re-lock while PiP window is active",
            lockManager.shouldLockOnForegroundResume(nowMs = now + 90_000L, isInPip = true)
        )
        lockManager.onAppBackgrounded(nowMs = now)
        assertFalse(
            "Must not re-lock before configured 1-minute delay",
            lockManager.shouldLockOnForegroundResume(nowMs = now + 30_000L, isInPip = false)
        )
        lockManager.onAppBackgrounded(nowMs = now)
        assertTrue(
            "Must re-lock once elapsed time meets configured delay",
            lockManager.shouldLockOnForegroundResume(nowMs = now + 65_000L, isInPip = false)
        )

        lockManager.clearCustomPin()
        assertFalse(lockManager.loadConfig().hasPinConfigured)
    }

    @Test
    fun downloadForegroundServiceRecoversFromStalePendingForegroundStartTimeout() {
        val now = 1_700_000_000_000L
        assertFalse(
            "Recent pending foreground start within timeout window must not double-start",
            DownloadForegroundService.shouldAttemptForegroundStart(
                isServiceRunning = false,
                pendingForegroundStart = true,
                nowMs = now,
                lastFailureMs = 0L,
                pendingStartedAtMs = now - 1_500L
            )
        )
        assertTrue(
            "Stale pending foreground start past PENDING_START_TIMEOUT_MS must recover and retry",
            DownloadForegroundService.shouldAttemptForegroundStart(
                isServiceRunning = false,
                pendingForegroundStart = true,
                nowMs = now,
                lastFailureMs = 0L,
                pendingStartedAtMs = now - DownloadForegroundService.PENDING_START_TIMEOUT_MS - 100L
            )
        )
    }

    @Test
    fun appLockManagerGuardsAgainstBackwardWallClockJumps() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val prefs = context.getSharedPreferences("app_lock_clock_test_${System.nanoTime()}", Context.MODE_PRIVATE)
        val lockManager = AppLockManager(context = null, prefs = prefs)

        assertTrue(lockManager.setCustomPin("2580"))
        val now = 1_700_000_000_000L

        // Trigger 30-second lockout via 5 consecutive failed attempts
        for (attempt in 1..5) {
            lockManager.verifyPin("0000", nowMs = now + attempt)
        }

        // Simulate wall clock jumping backward by 1 hour: remaining lockout must be clamped <= 10s
        val backwardNow = now - 3_600_000L
        val clampedResult = lockManager.verifyPin("2580", nowMs = backwardNow)
        assertTrue("Expected LockedOut after backward clock jump", clampedResult is PinVerifyResult.LockedOut)
        val remaining = (clampedResult as PinVerifyResult.LockedOut).remainingSeconds
        assertTrue("Expected clamped cooldown <= 10s, got $remaining", remaining in 1..10)

        // After 11s from the clamped timestamp, correct PIN must succeed
        assertEquals(PinVerifyResult.Success, lockManager.verifyPin("2580", nowMs = backwardNow + 11_000L))

        // Auto-lock delay must not be bypassed when wall clock rolls backward
        lockManager.setLockTimeout(AppLockTimeout.FIVE_MINUTES)
        lockManager.onAppBackgrounded(nowMs = now)
        assertTrue(
            "Backward wall-clock jump must trigger re-lock instead of bypassing auto-lock",
            lockManager.shouldLockOnForegroundResume(nowMs = now - 60_000L, isInPip = false)
        )
    }

    @Test
    fun localAccountStoreEnforcesBruteForceCooldownAndClockJumpClamping() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val prefs = context.getSharedPreferences("account_lockout_test_${System.nanoTime()}", Context.MODE_PRIVATE)
        val store = LocalAccountStore(prefs)

        val reg = store.registerEmailAccount("Viewer One", "viewer@example.com", "StrongPass123!")
        assertTrue(reg.isSuccess)
        store.clearActiveSession()

        val now = 1_700_000_000_000L
        for (attempt in 1..4) {
            val res = store.signInEmailAccount("viewer@example.com", "WrongPass$attempt", nowMs = now + attempt)
            assertTrue(res.isFailure)
            assertTrue(res.exceptionOrNull()?.message?.contains("Incorrect password") == true)
        }
        val fifth = store.signInEmailAccount("viewer@example.com", "WrongPass5", nowMs = now + 5)
        assertTrue(fifth.isFailure)
        assertTrue(fifth.exceptionOrNull()?.message?.contains("Too many failed attempts") == true)

        // Even correct password is blocked during active cooldown
        val duringLockout = store.signInEmailAccount("viewer@example.com", "StrongPass123!", nowMs = now + 10_000L)
        assertTrue(duringLockout.isFailure)
        assertTrue(duringLockout.exceptionOrNull()?.message?.contains("Too many failed attempts") == true)

        // Backward wall-clock jump clamps cooldown to <= 30s so account never freezes for hours
        val backwardNow = now - 3_600_000L
        val afterRollback = store.signInEmailAccount("viewer@example.com", "StrongPass123!", nowMs = backwardNow)
        assertTrue(afterRollback.isFailure)
        assertTrue(
            "Expected clamped cooldown after backward clock jump",
            afterRollback.exceptionOrNull()?.message?.contains("Too many failed attempts") == true
        )
        val afterClampedExpiry = store.signInEmailAccount(
            "viewer@example.com",
            "StrongPass123!",
            nowMs = backwardNow + LocalAccountStore.SIGNIN_COOLDOWN_MS + 1_000L
        )
        assertTrue("Correct password must succeed once clamped cooldown expires", afterClampedExpiry.isSuccess)
    }

    @Test
    fun appUpdaterTargetApkFileConfinesPathsAndDownloadServiceRecoversOnClockRollback() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val updatesDir = AppUpdater.updateCacheDir(context)
        val baseCanonical = updatesDir.canonicalPath

        val traversalInfo = AppUpdateInfo(
            versionName = "0.1.189",
            tagName = "v0.1.189",
            title = "Test",
            releaseNotes = "Notes",
            downloadUrl = "https://github.com/cozgams/AuraStream/releases/download/v0.1.189/test.apk",
            assetName = "../../evil",
            sizeBytes = 0L,
            publishedAt = "",
            htmlUrl = AppUpdater.OFFICIAL_DOWNLOAD_PAGE_URL
        )
        val resolved = AppUpdater.targetApkFile(context, traversalInfo)
        assertTrue(
            "targetApkFile must stay strictly inside updates cache dir",
            resolved.canonicalPath.startsWith("$baseCanonical${File.separator}")
        )
        assertTrue("targetApkFile must end with .apk", resolved.name.endsWith(".apk"))
        assertFalse("targetApkFile must not start with dot", resolved.name.startsWith("."))

        val dotOnly = AppUpdater.targetApkFile(context, traversalInfo.copy(assetName = ".."))
        assertTrue(dotOnly.canonicalPath.startsWith("$baseCanonical${File.separator}"))
        assertTrue(dotOnly.name.endsWith(".apk"))

        // Backward wall-clock jump must allow DownloadForegroundService recovery instead of locking out retry
        val now = 1_700_000_000_000L
        assertTrue(
            "Backward wall-clock jump must recover stale pending foreground start",
            DownloadForegroundService.shouldAttemptForegroundStart(
                isServiceRunning = false,
                pendingForegroundStart = true,
                nowMs = now - 5_000L,
                lastFailureMs = now,
                pendingStartedAtMs = now
            )
        )
    }

    @Test
    fun appLockRemainingCooldownClampsBackwardClockAndClearsExpiredLockout() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val prefs = context.getSharedPreferences("app_lock_rem_test_${System.nanoTime()}", Context.MODE_PRIVATE)
        val lockManager = AppLockManager(context = null, prefs = prefs)

        assertTrue(lockManager.setCustomPin("4321"))
        val now = 1_700_000_000_000L
        for (attempt in 1..5) {
            lockManager.verifyPin("9999", nowMs = now + attempt)
        }
        assertEquals(10, lockManager.remainingPinLockoutSeconds(nowMs = now + 5))

        // Backward wall-clock jump by 2 hours must clamp remaining seconds to <= 10s and persist clamped value
        val backwardNow = now - 7_200_000L
        val clamped = lockManager.remainingPinLockoutSeconds(nowMs = backwardNow)
        assertTrue("Expected clamped remaining seconds in 1..10, got $clamped", clamped in 1..10)
        assertEquals(
            "Expired clamped cooldown must clear to 0s",
            0,
            lockManager.remainingPinLockoutSeconds(nowMs = backwardNow + 11_000L)
        )
    }

    @Test
    fun aesImageDecryptorHealsCooldownOnBackwardClockJump() {
        val testUrl = "https://cdn.example.invalid/cover_${System.nanoTime()}.jpg"
        val now = 1_700_000_000_000L
        AesImageDecryptor.clearFailedUrls()
        AesImageDecryptor.recordFailedUrlCooldown(testUrl, nowMs = now)
        assertTrue(
            "Recently failed URL must be in cooldown",
            AesImageDecryptor.isUrlCoolingDown(testUrl, nowMs = now + 2_000L)
        )
        assertFalse(
            "Backward wall-clock jump must self-heal failed URL cooldown instead of blocking indefinitely",
            AesImageDecryptor.isUrlCoolingDown(testUrl, nowMs = now - 60_000L)
        )
        assertFalse(
            "Self-healed URL entry must remain cleared",
            AesImageDecryptor.isUrlCoolingDown(testUrl, nowMs = now + 2_000L)
        )

        // Exercise pruneDiskCacheIfNeeded for stale old, future-dated, and active recent .tmp files
        val context = ApplicationProvider.getApplicationContext<Context>()
        val cacheDir = File(context.cacheDir, "aura_prune_test_${System.nanoTime()}").apply { mkdirs() }
        val staleTmp = File(cacheDir, "stale.tmp").apply {
            writeBytes(byteArrayOf(1, 2, 3))
            setLastModified(now - 600_000L)
        }
        val futureTmp = File(cacheDir, "future.tmp").apply {
            writeBytes(byteArrayOf(4, 5, 6))
            setLastModified(now + 600_000L)
        }
        val recentTmp = File(cacheDir, "recent.tmp").apply {
            writeBytes(byteArrayOf(7, 8, 9))
            setLastModified(now - 1_000L)
        }
        try {
            AesImageDecryptor.pruneDiskCacheIfNeeded(cacheDir, nowMs = now)
            assertFalse("pruneDiskCacheIfNeeded must remove stale old temp files", staleTmp.exists())
            assertFalse("pruneDiskCacheIfNeeded must remove future-dated temp files", futureTmp.exists())
            assertTrue("pruneDiskCacheIfNeeded must preserve in-flight recent temp files", recentTmp.exists())
        } finally {
            cacheDir.deleteRecursively()
            AesImageDecryptor.clearFailedUrls()
        }
    }

    @Test
    fun safeSeedIndex_handlesIntMinValueNegativesAndSingleElementPool() {
        val poolSize = 4
        val minIdx = safeSeedIndex(Int.MIN_VALUE, poolSize)
        assertTrue("Int.MIN_VALUE must map to valid index in 0..3, got $minIdx", minIdx in 0 until poolSize)
        val negIdx = safeSeedIndex(-7, poolSize)
        assertEquals(1, negIdx)
        assertEquals(0, safeSeedIndex(0, poolSize))
        val maxIdx = safeSeedIndex(Int.MAX_VALUE, poolSize)
        assertTrue("Int.MAX_VALUE must map to valid index in 0..3, got $maxIdx", maxIdx in 0 until poolSize)
        assertEquals(0, safeSeedIndex(Int.MIN_VALUE, 1))
        assertEquals(0, safeSeedIndex(42, 0))
    }

    @Test
    fun aesImageDecryptor_memoryCacheDoesNotDowngradeHigherResolutionBitmap() {
        val testUrl = "https://cdn.example.invalid/highres_guard_${System.nanoTime()}.jpg"
        val largeBmp = Bitmap.createBitmap(480, 640, Bitmap.Config.ARGB_8888)
        val smallBmp = Bitmap.createBitmap(240, 320, Bitmap.Config.ARGB_8888)
        val largerBmp = Bitmap.createBitmap(640, 854, Bitmap.Config.ARGB_8888)
        try {
            AesImageDecryptor.putInMemoryCache(testUrl, largeBmp)
            assertEquals(480, AesImageDecryptor.getCachedBitmap(testUrl)?.width)

            // Inserting a smaller thumbnail must NOT overwrite the higher-res cached cover
            AesImageDecryptor.putInMemoryCache(testUrl, smallBmp)
            assertEquals(480, AesImageDecryptor.getCachedBitmap(testUrl)?.width)

            // Inserting an even larger bitmap SHOULD upgrade the cache entry
            AesImageDecryptor.putInMemoryCache(testUrl, largerBmp)
            assertEquals(640, AesImageDecryptor.getCachedBitmap(testUrl)?.width)
        } finally {
            AesImageDecryptor.clearMemoryCache()
            if (!largeBmp.isRecycled) largeBmp.recycle()
            if (!smallBmp.isRecycled) smallBmp.recycle()
            if (!largerBmp.isRecycled) largerBmp.recycle()
        }
    }

    @Test
    fun resolveLocalAvatarFile_rejectsPathTraversalAndExtractsSafeMonograms() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val tempAvatar = File(context.cacheDir, "avatar_valid_${System.nanoTime()}.jpg").apply {
            writeBytes(ByteArray(128) { 0x42 })
        }
        try {
            assertNotNull(
                "Valid existing local avatar file should resolve",
                resolveLocalAvatarFile("file://${tempAvatar.absolutePath}")
            )
            assertNull(
                "Path traversal with '..' segment must be rejected",
                resolveLocalAvatarFile("file://${tempAvatar.parentFile?.absolutePath}/../${tempAvatar.parentFile?.name}/${tempAvatar.name}")
            )
            assertNull("Preset spec must return null", resolveLocalAvatarFile("preset:studio"))
            assertNull("Blank spec must return null", resolveLocalAvatarFile("   "))
            assertEquals("A", extractAvatarMonogram("   "))
            assertEquals("AS", extractAvatarMonogram("Aura Stream"))
            assertEquals("AU", extractAvatarMonogram("Aura"))
        } finally {
            tempAvatar.delete()
        }
    }

    @Test
    fun dramaTranslatorLocalizeError_masksRawUpstreamSecretHosts() {
        val secretHost = com.aurastream.app.data.AuraSecurityGuard.resolveUpstreamHost1()
        val secretUrl = com.aurastream.app.data.AuraSecurityGuard.resolveUpstreamNode2Url()
        val dnsErr = RuntimeException("Unable to resolve host \"$secretHost\": No address associated with hostname")
        val httpErr = RuntimeException("Failed connecting to $secretUrl/api/video")

        val maskedDns = com.aurastream.app.data.DramaTranslator.localizeError(dnsErr)
        val maskedHttp = com.aurastream.app.data.DramaTranslator.localizeError(httpErr)

        assertFalse("Localized DNS error must never expose secret upstream host", maskedDns.contains(secretHost, ignoreCase = true))
        assertTrue("Localized DNS error should substitute safe cloud label", maskedDns.contains("Aura Cloud Node"))
        assertFalse("Localized HTTP error must never expose secret upstream URL", maskedHttp.contains(secretUrl, ignoreCase = true))
        assertTrue("Localized HTTP error should substitute safe cloud label", maskedHttp.contains("Aura Cloud Node"))
    }

    @Test
    fun downloadForegroundServiceFormatEtaText_guardsLongOverflow() {
        assertEquals("~1s left", DownloadForegroundService.formatEtaText(512L, 1_024L))
        assertEquals("~1m 30s left", DownloadForegroundService.formatEtaText(90_000L, 1_000L))
        assertEquals("~24h 0m left", DownloadForegroundService.formatEtaText(Long.MAX_VALUE, 10_000L))
        assertEquals("", DownloadForegroundService.formatEtaText(0L, 10_000L))
        assertEquals("", DownloadForegroundService.formatEtaText(10_000L, 0L))
    }

    @Test
    fun localAccountStoreIsValidEmail_rejectsMalformedDotsAndAcceptsValidAddresses() {
        assertTrue(LocalAccountStore.isValidEmail("viewer+aura@example.co.uk"))
        assertTrue(LocalAccountStore.isValidEmail("first.last@sub.example.com"))
        assertFalse("Leading dot in domain must be rejected", LocalAccountStore.isValidEmail("user@.com"))
        assertFalse("Consecutive dots in domain must be rejected", LocalAccountStore.isValidEmail("user@example..com"))
        assertFalse("Leading dot in local part must be rejected", LocalAccountStore.isValidEmail(".user@example.com"))
        assertFalse("Trailing dot in local part must be rejected", LocalAccountStore.isValidEmail("user.@example.com"))
        assertFalse("Consecutive dots in local part must be rejected", LocalAccountStore.isValidEmail("us..er@example.com"))
        assertFalse("Leading hyphen in domain must be rejected", LocalAccountStore.isValidEmail("user@-example.com"))
    }

    @Test
    fun formatDownloadEtaLabelAndDurationSec_handleHoursSubSecondAndOverflowCleanly() {
        assertEquals("ETA 1s", com.aurastream.app.ui.screens.formatDownloadEtaLabel(512L, 1_024L))
        assertEquals("ETA 2m", com.aurastream.app.ui.screens.formatDownloadEtaLabel(120_000L, 1_000L))
        assertEquals("ETA 2m 5s", com.aurastream.app.ui.screens.formatDownloadEtaLabel(125_000L, 1_000L))
        assertEquals("ETA 2h 5m", com.aurastream.app.ui.screens.formatDownloadEtaLabel(7_500_000L, 1_000L))
        assertEquals("ETA 24h 0m", com.aurastream.app.ui.screens.formatDownloadEtaLabel(Long.MAX_VALUE, 10_000L))
        assertEquals("", com.aurastream.app.ui.screens.formatDownloadEtaLabel(0L, 1_000L))
        assertEquals("", com.aurastream.app.ui.screens.formatDownloadEtaLabel(1_000L, 0L))

        assertEquals("00:00", com.aurastream.app.ui.components.formatDurationSec(-5))
        assertEquals("02:05", com.aurastream.app.ui.components.formatDurationSec(125))
        assertEquals("1:01:05", com.aurastream.app.ui.components.formatDurationSec(3665))
    }

    @Test
    fun auraRepositoryMergeFromAccount_preservesUnseenZeroEpisodeReminderCount() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val prefs = context.getSharedPreferences("merge_rem_test_${System.nanoTime()}", Context.MODE_PRIVATE)
        val sourceKey = "src_${System.nanoTime()}"
        val targetKey = "dst_${System.nanoTime()}"
        val sourceRepo = AuraRepository(context = null, prefs = prefs, accountKey = sourceKey)
        val targetRepo = AuraRepository(context = null, prefs = prefs, accountKey = targetKey)

        val unseenReminder = EpisodeReminder(
            videoId = 808,
            title = "First Light",
            cover = "",
            lastKnownEpisodeCount = 1,
            latestSeenEpisodeCount = 0,
            lastNewEpisodeAt = 100L
        )
        sourceRepo.saveVaultState(com.aurastream.app.data.PersistedVaultState(episodeReminders = listOf(unseenReminder)))
        targetRepo.saveVaultState(com.aurastream.app.data.PersistedVaultState(episodeReminders = listOf(unseenReminder)))

        val merged = targetRepo.mergeFromAccount(sourceKey)
        assertNotNull(merged)
        val mergedReminder = merged!!.episodeReminders.firstOrNull { it.videoId == 808 }
        assertNotNull(mergedReminder)
        assertEquals(0, mergedReminder!!.latestSeenEpisodeCount)
        assertTrue("Unseen Episode 1 reminder badge must be preserved across account merge", mergedReminder.hasNewEpisodes)
    }

    @Test
    fun appUpdaterPartialContentRangeValidation_rejectsMismatchedOffsetsAndMalformedHeaders() {
        assertTrue(AppUpdater.isMatchingPartialContentRange("bytes 1024-2047/4096", 1024L))
        assertTrue(AppUpdater.isMatchingPartialContentRange("BYTES 0-99/*", 0L))
        assertFalse(
            "Mismatched start offset must be rejected to avoid corrupting resumed file",
            AppUpdater.isMatchingPartialContentRange("bytes 0-2047/4096", 1024L)
        )
        assertFalse(
            "Missing Content-Range header must be rejected on HTTP 206 resume",
            AppUpdater.isMatchingPartialContentRange(null, 1024L)
        )
        assertFalse(
            "Inverted byte range must be rejected",
            AppUpdater.isMatchingPartialContentRange("bytes 2048-1024/4096", 2048L)
        )
        assertFalse(
            "Non-byte unit must be rejected",
            AppUpdater.isMatchingPartialContentRange("items 1024-2047/4096", 1024L)
        )
    }

    @Test
    fun downloadForegroundServiceParsePercentFromStatus_avoidsIntOverflowOnLargeFractions() {
        assertEquals(50, DownloadForegroundService.parsePercentFromStatus("Downloading (50000000 / 100000000)"))
        assertEquals(75, DownloadForegroundService.parsePercentFromStatus("Syncing (1500000000 / 2000000000)"))
        assertEquals(99, DownloadForegroundService.parsePercentFromStatus("Saving (2147483647 / 2147483647)"))
        assertEquals(42, DownloadForegroundService.parsePercentFromStatus("Downloading 42%"))
        assertEquals(0, DownloadForegroundService.parsePercentFromStatus(""))
    }

    @Test
    fun localAccountStoreEmailPerLabelHyphensAndPbkdf2HashWorkReliably() {
        assertTrue(LocalAccountStore.isValidEmail("user@my-sub.example-host.com"))
        assertFalse("Trailing hyphen in domain label must be rejected", LocalAccountStore.isValidEmail("user@foo-.com"))
        assertFalse("Leading hyphen in interior domain label must be rejected", LocalAccountStore.isValidEmail("user@sub.-example.com"))

        val salt1 = ByteArray(16) { it.toByte() }
        val salt2 = ByteArray(16) { (it + 1).toByte() }
        val h1 = LocalAccountStore.pbkdf2Hash("StrongPass123!".toCharArray(), salt1)
        val h2 = LocalAccountStore.pbkdf2Hash("StrongPass123!".toCharArray(), salt1)
        val h3 = LocalAccountStore.pbkdf2Hash("StrongPass123!".toCharArray(), salt2)
        assertEquals(32, h1.size)
        assertTrue("PBKDF2 hash must be deterministic for same password and salt", h1.contentEquals(h2))
        assertFalse("PBKDF2 hash must differ for different salts", h1.contentEquals(h3))
    }

    @Test
    fun updateCacheDirAndCoverCache_recoverFromRegularFileCollision() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val updatesPath = File(context.cacheDir, "updates")
        updatesPath.deleteRecursively()
        updatesPath.writeText("stale file blocking dir")
        assertTrue(updatesPath.isFile)
        val resolvedUpdatesDir = AppUpdater.updateCacheDir(context)
        assertTrue("updateCacheDir must recover when a regular file collides with updates dir", resolvedUpdatesDir.isDirectory)

        val tempRoot = File(context.cacheDir, "cover_collision_${System.nanoTime()}").apply { mkdirs() }
        val collidingCoverFile = File(tempRoot, "aura_cover_cache").apply { writeText("collision") }
        try {
            assertTrue(collidingCoverFile.isFile)
            AesImageDecryptor.configureForMemory(
                budget = com.aurastream.app.data.DeviceMemoryProfile.buildBudget(isLowRamFlag = false, totalRamMb = 4096L),
                cacheRootDir = tempRoot
            )
            assertTrue("configureForMemory must replace colliding file with cover cache directory", collidingCoverFile.isDirectory)
        } finally {
            tempRoot.deleteRecursively()
        }
    }

    @Test
    fun episodePrebufferResolveUrl_handlesProtocolRelativeAndUnencodedSignedQueryBaseUrls() {
        assertEquals(
            "https://cdn.example.com/seg0.ts",
            com.aurastream.app.data.EpisodePrebufferManager.resolveUrl(
                "https://edge.example.com/hls/master.m3u8?sig=a|b",
                "//cdn.example.com/seg0.ts"
            )
        )
        assertEquals(
            "http://cdn.example.com/seg0.ts",
            com.aurastream.app.data.EpisodePrebufferManager.resolveUrl(
                "http://edge.example.com/hls/master.m3u8",
                "//cdn.example.com/seg0.ts"
            )
        )
        assertEquals(
            "https://edge.example.com/hls/seg_001.ts",
            com.aurastream.app.data.EpisodePrebufferManager.resolveUrl(
                "https://edge.example.com/hls/index.m3u8?token=a|b[0]",
                "seg_001.ts"
            )
        )
        assertEquals(
            "https://edge.example.com/keys/k1.key",
            com.aurastream.app.data.EpisodePrebufferManager.resolveUrl(
                "https://edge.example.com/hls/index.m3u8?token=a|b",
                "/keys/k1.key"
            )
        )
    }

    @Test
    fun auraRepositoryIsOfflineMediaPlayable_rejectsPathTraversalInLocalM3u8() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val root = File(context.cacheDir, "m3u8_traversal_${System.nanoTime()}").apply { mkdirs() }
        val outsideSeg = File(root, "secret.ts").apply { writeBytes(ByteArray(2048) { 0x47 }) }
        val epDir = File(root, "100_ep1").apply { mkdirs() }
        val playlist = File(epDir, "index.m3u8").apply {
            writeText("#EXTM3U\n#EXTINF:4.0,\n../${outsideSeg.name}\n#EXT-X-ENDLIST\n")
        }
        try {
            val playlistUrl = "file://${playlist.absolutePath}"
            assertFalse(
                "Local .m3u8 referencing parent directory traversal must be rejected",
                AuraRepository.isOfflineMediaPlayable(playlistUrl)
            )
            val validSeg = File(epDir, "seg0.ts").apply { writeBytes(ByteArray(2048) { 0x47 }) }
            playlist.writeText("#EXTM3U\n#EXTINF:4.0,\n${validSeg.name}\n#EXT-X-ENDLIST\n")
            assertTrue(
                "Local .m3u8 referencing valid in-directory segment must pass",
                AuraRepository.isOfflineMediaPlayable(playlistUrl)
            )
        } finally {
            root.deleteRecursively()
        }
    }
}
