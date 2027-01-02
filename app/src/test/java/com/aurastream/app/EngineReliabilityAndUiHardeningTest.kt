package com.aurastream.app

import android.content.Context
import kotlinx.coroutines.async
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
import com.aurastream.app.ui.cancelActiveDownloadImpl
import com.aurastream.app.ui.cancelAllActiveDownloadsImpl
import com.aurastream.app.ui.markDownloadFailedImpl
import com.aurastream.app.ui.markOfflineEpisodeHasSubtitlesImpl
import android.graphics.Bitmap
import android.media.ExifInterface
import android.view.TextureView
import com.aurastream.app.data.AuraApiClient
import com.aurastream.app.data.parsePostItemJson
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
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.ResponseBody.Companion.toResponseBody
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

    @androidx.annotation.OptIn(UnstableApi::class)
    @Test
    fun auraOkHttpDataSource_skipFullyOn200OkWithTransferListenerDoesNotCrash() {
        val payload = ByteArray(128) { it.toByte() }
        val mockClient = OkHttpClient.Builder()
            .addInterceptor { chain ->
                okhttp3.Response.Builder()
                    .request(chain.request())
                    .protocol(okhttp3.Protocol.HTTP_1_1)
                    .code(200)
                    .message("OK")
                    .body(payload.toResponseBody("application/octet-stream".toMediaType()))
                    .build()
            }
            .build()

        val ds = AuraOkHttpDataSource.Factory(mockClient).createDataSource()
        var started = false
        var transferred = 0
        ds.addTransferListener(object : androidx.media3.datasource.TransferListener {
            override fun onTransferInitializing(
                source: androidx.media3.datasource.DataSource,
                dataSpec: androidx.media3.datasource.DataSpec,
                isNetwork: Boolean
            ) = Unit

            override fun onTransferStart(
                source: androidx.media3.datasource.DataSource,
                dataSpec: androidx.media3.datasource.DataSpec,
                isNetwork: Boolean
            ) {
                started = true
            }

            override fun onBytesTransferred(
                source: androidx.media3.datasource.DataSource,
                dataSpec: androidx.media3.datasource.DataSpec,
                isNetwork: Boolean,
                bytesTransferred: Int
            ) {
                assertTrue("onTransferStart must run before onBytesTransferred", started)
                transferred += bytesTransferred
            }

            override fun onTransferEnd(
                source: androidx.media3.datasource.DataSource,
                dataSpec: androidx.media3.datasource.DataSpec,
                isNetwork: Boolean
            ) = Unit
        })

        val spec = androidx.media3.datasource.DataSpec.Builder()
            .setUri(android.net.Uri.parse("https://cdn.example.com/ep1.mp4"))
            .setPosition(32L)
            .build()
        try {
            val remaining = ds.open(spec)
            assertEquals(96L, remaining)
            assertTrue("Transfer must be marked started after open()", started)
            val out = ByteArray(96)
            var offset = 0
            while (offset < out.size) {
                val n = ds.read(out, offset, out.size - offset)
                if (n <= 0) break
                offset += n
            }
            assertEquals(96, offset)
            assertEquals(96, transferred)
            assertTrue(payload.copyOfRange(32, 128).contentEquals(out))
        } finally {
            ds.close()
        }
    }

    @Test
    fun auraAdsManager_escapesHtmlAttributesInBannerFallbackUrl() {
        val trickyUrl = "https://partner.example.com/offer?a=1&b=\"x\"&c='y'&d=<tag>"
        val escaped = AuraAdsManager.escapeHtmlAttr(trickyUrl)
        assertFalse(escaped.contains("\""))
        assertFalse(escaped.contains("'"))
        assertFalse(escaped.contains("<"))
        assertFalse(escaped.contains(">"))
        assertTrue(escaped.contains("&amp;"))
        assertTrue(escaped.contains("&quot;"))

        val validQuerySmartlink = "https://partner.example.com/offer?a=1&b=2&utm_source=aura"
        val escapedValid = AuraAdsManager.escapeHtmlAttr(validQuerySmartlink)
        val html = AuraAdsManager.buildAdsterraHtml(
            provider = AdProvider.ADSTERRA_BANNER,
            bannerKey = "a31294850c38d8989496b84e96560174",
            smartlinkUrl = validQuerySmartlink
        )
        assertTrue("Banner fallback href must contain HTML-escaped query ampersands", html.contains("href=\"$escapedValid\""))
    }

    @Test
    fun appLockManager_loadConfigNormalizesExpiredLockoutTimestampToZero() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val prefs = context.getSharedPreferences("app_lock_expired_cfg_${System.nanoTime()}", Context.MODE_PRIVATE)
        val lockManager = AppLockManager(context = null, prefs = prefs)

        assertTrue(lockManager.setCustomPin("2580"))
        val pastMs = System.currentTimeMillis() - 120_000L
        for (attempt in 1..5) {
            lockManager.verifyPin("0000", nowMs = pastMs + attempt)
        }
        val config = lockManager.loadConfig()
        assertEquals("Expired lockoutUntilMs must be normalized to 0L in loadConfig()", 0L, config.lockoutUntilMs)
    }

    @Test
    fun voiceSubtitleEngine_webVttRoundTripPreservesLanguageAndExactTimestamps() {
        val originalCues = listOf(
            com.aurastream.app.data.SubtitleCue(1_250L, 4_120L, "I told you not to open that door."),
            com.aurastream.app.data.SubtitleCue(4_500L, 7_890L, "Wait, listen to me first!"),
            com.aurastream.app.data.SubtitleCue(65_010L, 69_450L, "We have to leave before sunrise.")
        )
        val vtt = com.aurastream.app.data.VoiceSubtitleEngine.formatWebVtt("Mandarin Chinese", originalCues)
        assertTrue(vtt.startsWith("WEBVTT"))
        assertTrue(vtt.contains("NOTE Language: Mandarin Chinese"))
        assertTrue(vtt.contains("00:01:05.010 --> 00:01:09.450"))

        val (parsedLang, parsedCues) = com.aurastream.app.data.VoiceSubtitleEngine.parseWebVtt(vtt)
        assertEquals("Mandarin Chinese", parsedLang)
        assertEquals(3, parsedCues.size)
        assertEquals(1_250L, parsedCues[0].startMs)
        assertEquals(4_120L, parsedCues[0].endMs)
        assertEquals("I told you not to open that door.", parsedCues[0].text)
        assertEquals(65_010L, parsedCues[2].startMs)
        assertEquals(69_450L, parsedCues[2].endMs)
    }

    @Test
    fun voiceSubtitleEngine_parseStructuredJsonSanitizeAndBinarySearchSync() {
        val rawJson = """
            {
              "detectedLanguage": "Korean",
              "cues": [
                {"startMs": 1000, "endMs": 4200, "text": "Why are you here so late?"},
                {"startMs": 3900, "endMs": 6800, "text": "I needed to tell you the truth."},
                {"startMs": 6850, "endMs": 9100, "text": "I needed to tell you the truth."}
              ]
            }
        """.trimIndent()
        val (lang, rawCues) = com.aurastream.app.data.VoiceSubtitleEngine.parseStructuredChunkJson(
            rawJson = rawJson,
            chunkOffsetMs = 45_000L,
            chunkDurationMs = 45_000L
        )
        assertEquals("Korean", lang)
        assertEquals(3, rawCues.size)
        assertEquals(46_000L, rawCues[0].startMs)

        val clean = com.aurastream.app.data.VoiceSubtitleEngine.sanitizeAndSortCues(rawCues)
        // Duplicate text within 1s boundary is deduplicated and overlap between cue 0 and cue 1 is resolved
        assertEquals(2, clean.size)
        assertTrue("Non-overlapping sanitized cues required", clean[0].endMs <= clean[1].startMs)

        // Binary search sync accuracy at exact boundaries and gaps
        assertNull(com.aurastream.app.data.VoiceSubtitleEngine.findActiveCue(clean, 45_500L))
        assertEquals(
            "Why are you here so late?",
            com.aurastream.app.data.VoiceSubtitleEngine.findActiveCue(clean, 46_000L)?.text
        )
        assertEquals(
            "I needed to tell you the truth.",
            com.aurastream.app.data.VoiceSubtitleEngine.findActiveCue(clean, 50_000L)?.text
        )
        assertNull(com.aurastream.app.data.VoiceSubtitleEngine.findActiveCue(clean, 55_000L))
    }

    @Test
    fun voiceSubtitleEngine_offlineBundleTakesPriorityOverOnlineCacheAndCopiesCleanly() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val videoId = 900_123
        val epNum = 7
        val offlineDir = File(context.cacheDir, "offline_cc_test_${System.nanoTime()}").apply { mkdirs() }
        try {
            com.aurastream.app.data.VoiceSubtitleEngine.clearOnlineCache(context)
            val onlineFile = File(File(context.cacheDir, "aura_subtitles").apply { mkdirs() }, "${videoId}_ep${epNum}_en.vtt")
            onlineFile.writeText(
                com.aurastream.app.data.VoiceSubtitleEngine.formatWebVtt(
                    "Japanese",
                    listOf(com.aurastream.app.data.SubtitleCue(500L, 2_500L, "Online cached line"))
                )
            )

            assertTrue(
                "copyCachedSubtitleToOfflineDir must copy existing online VTT into offline folder",
                com.aurastream.app.data.VoiceSubtitleEngine.copyCachedSubtitleToOfflineDir(context, videoId, epNum, offlineDir)
            )
            val loadedOffline = com.aurastream.app.data.VoiceSubtitleEngine.loadCachedSubtitles(
                context = context,
                videoId = videoId,
                epNum = epNum,
                offlineEpisodeDir = offlineDir
            )
            assertNotNull(loadedOffline)
            assertTrue("Loaded track must be flagged as offline bundle", loadedOffline!!.isFromOfflineBundle)
            assertEquals("Japanese", loadedOffline.detectedLanguage)
            assertEquals("Online cached line", loadedOffline.cues.first().text)
        } finally {
            offlineDir.deleteRecursively()
            com.aurastream.app.data.VoiceSubtitleEngine.clearOnlineCache(context)
        }
    }

    @Test
    fun episodeAudioExtractor_parsesHlsSegmentsWindowsAes128AndDemuxesMpegTsAudio() {
        val playlist = buildString {
            appendLine("#EXTM3U")
            appendLine("#EXT-X-MEDIA-SEQUENCE:10")
            appendLine("#EXT-X-KEY:METHOD=AES-128,URI=\"key.bin\"")
            for (i in 0 until 15) {
                appendLine("#EXTINF:6.0,")
                appendLine("seg_$i.ts")
            }
            appendLine("#EXT-X-ENDLIST")
        }
        val segments = com.aurastream.app.data.EpisodeAudioExtractor.parseHlsMediaSegments(
            playlistUrl = "https://cdn.example.com/hls/index.m3u8",
            playlistText = playlist
        )
        assertEquals(15, segments.size)
        assertEquals("https://cdn.example.com/hls/key.bin", segments[0].keyUri)
        assertEquals(10L, segments[0].sequenceNumber)
        assertEquals(0L, segments[0].startMs)
        assertEquals(6_000L, segments[1].startMs)

        // Windowing 90s (15 x 6s) into <=45s windows produces 3 windows (42s, 42s, 6s)
        val windows = com.aurastream.app.data.EpisodeAudioExtractor.groupSegmentsIntoWindows(segments, 45_000L)
        assertEquals(3, windows.size)
        assertEquals(0L, windows[0].first().startMs)
        assertEquals(42_000L, windows[1].first().startMs)
        assertEquals(84_000L, windows[2].first().startMs)

        // Full HLS prebuffer plan supports > 3 segments for complete online episode caching
        val fullPlan = com.aurastream.app.data.EpisodePrebufferManager.parseHlsPrebufferPlan(
            playlistUrl = "https://cdn.example.com/hls/index.m3u8",
            playlistText = playlist,
            maxSegments = 300
        )
        assertEquals(16, fullPlan.assetUrls.size)
        assertTrue(fullPlan.assetUrls.contains("https://cdn.example.com/hls/key.bin"))
        assertTrue(fullPlan.assetUrls.contains("https://cdn.example.com/hls/seg_14.ts"))

        // AES-128 CBC decrypt matches standard PKCS5 encrypted payload with RFC 8216 sequence IV
        val aesKey = ByteArray(16) { (it + 1).toByte() }
        val seqNum = 10L
        val iv = ByteArray(16).apply { this[15] = seqNum.toByte() }
        val plain = "AuraStream Audio Payload".toByteArray(Charsets.UTF_8)
        val cipher = javax.crypto.Cipher.getInstance("AES/CBC/PKCS5Padding")
        cipher.init(
            javax.crypto.Cipher.ENCRYPT_MODE,
            javax.crypto.spec.SecretKeySpec(aesKey, "AES"),
            javax.crypto.spec.IvParameterSpec(iv)
        )
        val encrypted = cipher.doFinal(plain)
        val decrypted = com.aurastream.app.data.EpisodeAudioExtractor.decryptAes128Cbc(encrypted, aesKey, null, seqNum)
        assertNotNull(decrypted)
        assertTrue(plain.contentEquals(decrypted!!))

        // Synthetic 3-packet 188-byte MPEG-TS stream: PAT (PID 0) -> PMT (PID 0x100) -> AAC ADTS PES (PID 0x101)
        val ts = ByteArray(188 * 3) { 0xFF.toByte() }
        // Packet 0: PAT pointing program 1 -> PMT PID 0x0100
        ts[0] = 0x47; ts[1] = 0x40; ts[2] = 0x00; ts[3] = 0x10
        ts[4] = 0x00 // pointer
        ts[5] = 0x00 // table_id PAT
        ts[6] = 0xB0.toByte(); ts[7] = 0x0D // section_length = 13
        ts[8] = 0x00; ts[9] = 0x01; ts[10] = 0xC1.toByte(); ts[11] = 0x00; ts[12] = 0x00
        ts[13] = 0x00; ts[14] = 0x01 // program_number = 1
        ts[15] = 0xE1.toByte(); ts[16] = 0x00 // PMT PID = 0x0100

        // Packet 1: PMT mapping stream_type 0x0F (ADTS AAC) -> ES PID 0x0101
        val p1 = 188
        ts[p1] = 0x47; ts[p1 + 1] = 0x41; ts[p1 + 2] = 0x00; ts[p1 + 3] = 0x10
        ts[p1 + 4] = 0x00 // pointer
        ts[p1 + 5] = 0x02 // table_id PMT
        ts[p1 + 6] = 0xB0.toByte(); ts[p1 + 7] = 0x12 // section_length = 18
        ts[p1 + 8] = 0x00; ts[p1 + 9] = 0x01; ts[p1 + 10] = 0xC1.toByte(); ts[p1 + 11] = 0x00; ts[p1 + 12] = 0x00
        ts[p1 + 13] = 0xE1.toByte(); ts[p1 + 14] = 0x01 // PCR PID
        ts[p1 + 15] = 0xF0.toByte(); ts[p1 + 16] = 0x00 // program_info_length = 0
        ts[p1 + 17] = 0x0F // ADTS AAC stream_type
        ts[p1 + 18] = 0xE1.toByte(); ts[p1 + 19] = 0x01 // ES PID = 0x0101
        ts[p1 + 20] = 0xF0.toByte(); ts[p1 + 21] = 0x00 // ES_info_length = 0

        // Packet 2: Audio PES packet on PID 0x0101 carrying ADTS header (FF F1 ...)
        val p2 = 376
        ts[p2] = 0x47; ts[p2 + 1] = 0x41; ts[p2 + 2] = 0x01; ts[p2 + 3] = 0x10
        ts[p2 + 4] = 0x00; ts[p2 + 5] = 0x00; ts[p2 + 6] = 0x01; ts[p2 + 7] = 0xC0.toByte()
        ts[p2 + 8] = 0x00; ts[p2 + 9] = 0x00; ts[p2 + 10] = 0x80.toByte(); ts[p2 + 11] = 0x00; ts[p2 + 12] = 0x00
        ts[p2 + 13] = 0xFF.toByte(); ts[p2 + 14] = 0xF1.toByte(); ts[p2 + 15] = 0x50; ts[p2 + 16] = 0x80.toByte()

        val demuxed = com.aurastream.app.data.EpisodeAudioExtractor.extractAudioFromMpegTs(ts)
        assertEquals("audio/aac", demuxed.mimeType)
        assertTrue("Demuxed ADTS AAC payload must be non-empty", demuxed.bytes.size >= 4)
        assertTrue("Demuxed payload must start with ADTS syncword 0xFFF", com.aurastream.app.data.EpisodeAudioExtractor.isRawAdtsAac(demuxed.bytes))
    }

    @Test
    fun voiceSubtitleEngine_parsesMarkdownFencedJsonAndFloatStringTimestamps() {
        val fenced = """
            ```json
            {
              "detectedLanguage": "Thai",
              "cues": [
                {"startMs": 1250.4, "endMs": "3899.6", "text": "Wait right here for me."},
                {"startMs": "4100", "endMs": 6200.0, "text": "I will be right back."}
              ]
            }
            ```
        """.trimIndent()
        val (lang, cues) = com.aurastream.app.data.VoiceSubtitleEngine.parseStructuredChunkJson(
            rawJson = "\uFEFF$fenced",
            chunkOffsetMs = 10_000L,
            chunkDurationMs = 45_000L
        )
        assertEquals("Thai", lang)
        assertEquals(2, cues.size)
        assertEquals(11_250L, cues[0].startMs)
        assertEquals(13_900L, cues[0].endMs)
        assertEquals(14_100L, cues[1].startMs)
        assertEquals(16_200L, cues[1].endMs)
    }

    @Test
    fun voiceSubtitleEngine_offlineDirOverridesOnlineMemoryCache() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val videoId = 900_456
        val epNum = 3
        val offlineDir = File(context.cacheDir, "offline_cc_override_${System.nanoTime()}").apply { mkdirs() }
        try {
            com.aurastream.app.data.VoiceSubtitleEngine.clearOnlineCache(context)
            val onlineFile = File(File(context.cacheDir, "aura_subtitles").apply { mkdirs() }, "${videoId}_ep${epNum}_en.vtt")
            onlineFile.writeText(
                com.aurastream.app.data.VoiceSubtitleEngine.formatWebVtt(
                    "Mandarin",
                    listOf(com.aurastream.app.data.SubtitleCue(0L, 2_000L, "Online line"))
                )
            )
            // First load populates memoryCache with online track (isFromOfflineBundle = false)
            val onlineLoaded = com.aurastream.app.data.VoiceSubtitleEngine.loadCachedSubtitles(context, videoId, epNum, null)
            assertNotNull(onlineLoaded)
            assertFalse(onlineLoaded!!.isFromOfflineBundle)

            // Now bundle an offline VTT and load with offlineEpisodeDir -> MUST return offline bundle
            com.aurastream.app.data.VoiceSubtitleEngine.offlineSubtitleFile(offlineDir).writeText(
                com.aurastream.app.data.VoiceSubtitleEngine.formatWebVtt(
                    "Mandarin",
                    listOf(com.aurastream.app.data.SubtitleCue(0L, 2_000L, "Offline bundled line"))
                )
            )
            val offlineLoaded = com.aurastream.app.data.VoiceSubtitleEngine.loadCachedSubtitles(context, videoId, epNum, offlineDir)
            assertNotNull(offlineLoaded)
            assertTrue("Offline bundle must take priority even when online track is in memoryCache", offlineLoaded!!.isFromOfflineBundle)
            assertEquals("Offline bundled line", offlineLoaded.cues.first().text)
        } finally {
            offlineDir.deleteRecursively()
            com.aurastream.app.data.VoiceSubtitleEngine.clearOnlineCache(context)
        }
    }

    @Test
    fun episodeAudioExtractor_guardsLocalHlsTraversalNormalizesBasePtsAndPrunesStaleTempFiles() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val root = File(context.cacheDir, "hls_safe_test_${System.nanoTime()}").apply { mkdirs() }
        val outside = File(root, "secret.ts").apply { writeBytes(ByteArray(64) { 1 }) }
        val epDir = File(root, "ep1").apply { mkdirs() }
        val inside = File(epDir, "seg0.ts").apply { writeBytes(ByteArray(64) { 2 }) }
        val tmpDir = File(context.cacheDir, "aura_audio_tmp").apply { mkdirs() }
        val staleTmp = File(tmpDir, "stale_${System.nanoTime()}.m4a").apply {
            writeBytes(ByteArray(128) { 3 })
            setLastModified(System.currentTimeMillis() - 900_000L)
        }
        val freshTmp = File(tmpDir, "fresh_${System.nanoTime()}.m4a").apply {
            writeBytes(ByteArray(128) { 4 })
            setLastModified(System.currentTimeMillis())
        }
        try {
            assertNull(
                "Parent traversal must be rejected",
                com.aurastream.app.data.EpisodeAudioExtractor.resolveSafeLocalHlsFile(epDir, "../${outside.name}")
            )
            assertNull(
                "Remote URL must be rejected for local HLS resolver",
                com.aurastream.app.data.EpisodeAudioExtractor.resolveSafeLocalHlsFile(epDir, "https://example.com/seg0.ts")
            )
            assertEquals(
                inside.canonicalPath,
                com.aurastream.app.data.EpisodeAudioExtractor.resolveSafeLocalHlsFile(epDir, "seg0.ts?v=1")?.canonicalPath
            )
            assertEquals(
                inside.canonicalPath,
                com.aurastream.app.data.EpisodeAudioExtractor.resolveSafeLocalHlsFile(epDir, "file://${inside.absolutePath}")?.canonicalPath
            )

            // Base PTS normalization: keep <=10s natural intro silence, strip large >10s remux PTS offsets
            assertEquals(0L, com.aurastream.app.data.EpisodeAudioExtractor.normalizeContainerBasePtsUs(2_500_000L))
            assertEquals(3_600_000_000L, com.aurastream.app.data.EpisodeAudioExtractor.normalizeContainerBasePtsUs(3_600_000_000L))

            val freed = com.aurastream.app.data.EpisodeAudioExtractor.cleanupStaleTempFiles(context, maxAgeMs = 600_000L)
            assertTrue("Expected stale temp file bytes freed", freed >= 128L)
            assertFalse("Stale temp audio file must be removed", staleTmp.exists())
            assertTrue("Fresh in-flight temp audio file must be preserved", freshTmp.exists())
        } finally {
            root.deleteRecursively()
            freshTmp.delete()
            staleTmp.delete()
        }
    }

    @Test
    fun episodeAudioExtractor_extractPreferredAudioRenditionUrlPrefersDefaultAndAutoselect() {
        val baseUrl = "https://cdn.example.com/drama/ep1/master.m3u8"
        val playlistWithDefault = """
            #EXTM3U
            #EXT-X-MEDIA:TYPE=SUBTITLES,GROUP-ID="subs",NAME="English",URI="subs/en.m3u8"
            #EXT-X-MEDIA:TYPE=AUDIO,GROUP-ID="aud",NAME="Alt",AUTOSELECT=NO,DEFAULT=NO,URI="audio/alt.m3u8"
            #EXT-X-MEDIA:TYPE=AUDIO,GROUP-ID="aud",NAME="Auto",AUTOSELECT=YES,DEFAULT=NO,URI="audio/auto.m3u8"
            #EXT-X-MEDIA:TYPE=AUDIO,GROUP-ID="aud",NAME="Main",AUTOSELECT=YES,DEFAULT=YES,URI="audio/main.m3u8"
            #EXT-X-STREAM-INF:BANDWIDTH=2500000,AUDIO="aud"
            video/1080p.m3u8
        """.trimIndent()
        assertEquals(
            "https://cdn.example.com/drama/ep1/audio/main.m3u8",
            com.aurastream.app.data.EpisodeAudioExtractor.extractPreferredAudioRenditionUrl(baseUrl, playlistWithDefault)
        )

        val playlistAutoselectOnly = """
            #EXTM3U
            #EXT-X-MEDIA:TYPE=AUDIO,GROUP-ID="aud",NAME="Alt",URI="audio/alt.m3u8"
            #EXT-X-MEDIA:TYPE=AUDIO,GROUP-ID="aud",NAME="Auto",AUTOSELECT=YES,URI="/shared/audio_auto.m3u8"
        """.trimIndent()
        assertEquals(
            "https://cdn.example.com/shared/audio_auto.m3u8",
            com.aurastream.app.data.EpisodeAudioExtractor.extractPreferredAudioRenditionUrl(baseUrl, playlistAutoselectOnly)
        )

        val playlistNoAudioMedia = """
            #EXTM3U
            #EXT-X-MEDIA:TYPE=SUBTITLES,GROUP-ID="subs",NAME="English",DEFAULT=YES,URI="subs/en.m3u8"
            #EXT-X-STREAM-INF:BANDWIDTH=1200000
            video/720p.m3u8
        """.trimIndent()
        assertNull(
            "Non-audio EXT-X-MEDIA entries must not be selected as audio renditions",
            com.aurastream.app.data.EpisodeAudioExtractor.extractPreferredAudioRenditionUrl(baseUrl, playlistNoAudioMedia)
        )
    }

    @Test
    fun voiceSubtitleEngine_evictFromMemoryDropsDeletedOfflineTrack() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val videoId = 990042
        val epNum = 3
        val offlineDir = File(context.cacheDir, "offline_evict_test_${System.nanoTime()}").apply { mkdirs() }
        try {
            com.aurastream.app.data.VoiceSubtitleEngine.clearOnlineCache(context)
            com.aurastream.app.data.VoiceSubtitleEngine.offlineSubtitleFile(offlineDir).writeText(
                com.aurastream.app.data.VoiceSubtitleEngine.formatWebVtt(
                    "Korean",
                    listOf(com.aurastream.app.data.SubtitleCue(0L, 2_500L, "Bundled offline caption"))
                )
            )

            // Load from offline bundle -> populates memoryCache with isFromOfflineBundle = true
            val loaded = com.aurastream.app.data.VoiceSubtitleEngine.loadCachedSubtitles(context, videoId, epNum, offlineDir)
            assertNotNull(loaded)
            assertTrue(loaded!!.isFromOfflineBundle)

            // Delete offline folder and evict from memory -> subsequent load must return null
            offlineDir.deleteRecursively()
            com.aurastream.app.data.VoiceSubtitleEngine.evictFromMemory(videoId, epNum)
            val afterDelete = com.aurastream.app.data.VoiceSubtitleEngine.loadCachedSubtitles(context, videoId, epNum, null)
            assertNull("Evicted offline track must not remain in memoryCache after deletion", afterDelete)
        } finally {
            offlineDir.deleteRecursively()
            com.aurastream.app.data.VoiceSubtitleEngine.evictFromMemory(videoId, epNum)
            com.aurastream.app.data.VoiceSubtitleEngine.clearOnlineCache(context)
        }
    }

    @Test
    fun voiceSubtitleEngine_salvagesCompletedCuesFromTruncatedJsonAndTrimsMemoryCache() {
        val truncatedJson = """
            {"detectedLanguage": "Japanese", "cues": [
              {"startMs": 500, "endMs": 2400, "text": "Wait right there!"},
              {"startMs": 2800, "endMs": 4900, "text": "I have something to tell you."},
              {"startMs": 5100, "endMs": 6800, "text": "Unfinished cue cut off
        """.trimIndent()
        val (lang, cues) = com.aurastream.app.data.VoiceSubtitleEngine.parseStructuredChunkJson(
            rawJson = truncatedJson,
            chunkOffsetMs = 45_000L,
            chunkDurationMs = 45_000L
        )
        assertEquals("Japanese", lang)
        assertEquals(2, cues.size)
        assertEquals(45_500L, cues[0].startMs)
        assertEquals("Wait right there!", cues[0].text)
        assertEquals(47_800L, cues[1].startMs)
        assertEquals("I have something to tell you.", cues[1].text)

        // Verify trimMemoryCache safely clears in-memory entries without throwing
        com.aurastream.app.data.VoiceSubtitleEngine.trimMemoryCache(0)
    }

    @Test
    fun episodeAudioExtractor_carriesAudioPidAcrossPatLessTsSegmentsAndHandlesMalformedIvHex() {
        // Build a 2-packet MPEG-TS segment with NO PAT/PMT packets, only audio PES on PID 0x0101
        val ts = ByteArray(188 * 2)
        val audioPid = 0x0101
        val payloadBytes = byteArrayOf(0xFF.toByte(), 0xF1.toByte(), 0x50, 0x80.toByte(), 0x02, 0x1F, 0xFC.toByte())
        // Packet 0: PUSI=1, PID=0x0101, PES header (9 bytes, opt len 0) + ADTS payload
        ts[0] = 0x47
        ts[1] = (0x40 or ((audioPid shr 8) and 0x1F)).toByte()
        ts[2] = (audioPid and 0xFF).toByte()
        ts[3] = 0x10 // payload only
        ts[4] = 0x00; ts[5] = 0x00; ts[6] = 0x01; ts[7] = 0xC0.toByte()
        ts[12] = 0x00 // PES header data length = 0
        payloadBytes.copyInto(ts, destinationOffset = 13)
        // Packet 1: sync byte for valid 2-packet TS stream
        ts[188] = 0x47
        ts[189] = 0x1F; ts[190] = 0xFF.toByte(); ts[191] = 0x10 // null padding PID

        // Without carried PID -> empty
        val withoutHint = com.aurastream.app.data.EpisodeAudioExtractor.extractAudioFromMpegTs(ts)
        assertTrue(withoutHint.bytes.isEmpty())

        // With carried PID from prior segment -> extracts ADTS audio bytes cleanly
        val withHint = com.aurastream.app.data.EpisodeAudioExtractor.extractAudioFromMpegTs(
            tsBytes = ts,
            fallbackAudioPid = audioPid,
            fallbackStreamType = 0x0F
        )
        assertEquals("audio/aac", withHint.mimeType)
        assertEquals(audioPid, withHint.audioPid)
        assertTrue(withHint.bytes.size >= payloadBytes.size)
        assertEquals(0xFF, withHint.bytes[0].toInt() and 0xFF)
        assertEquals(0xF1, withHint.bytes[1].toInt() and 0xFF)

        // Malformed non-hex IV must NOT throw NumberFormatException; falls back to sequence-number IV
        val key = ByteArray(16) { (it + 1).toByte() }
        val plain = "Hello AuraStream".toByteArray(Charsets.UTF_8)
        val seqNum = 7L
        val seqIv = ByteArray(16).apply { this[15] = seqNum.toByte() }
        val cipher = javax.crypto.Cipher.getInstance("AES/CBC/PKCS5Padding")
        cipher.init(javax.crypto.Cipher.ENCRYPT_MODE, javax.crypto.spec.SecretKeySpec(key, "AES"), javax.crypto.spec.IvParameterSpec(seqIv))
        val encrypted = cipher.doFinal(plain)

        val decrypted = com.aurastream.app.data.EpisodeAudioExtractor.decryptAes128Cbc(
            encrypted = encrypted,
            key = key,
            ivHex = "0xZZZZ_NOT_HEX",
            sequenceNumber = seqNum
        )
        assertNotNull(decrypted)
        assertEquals("Hello AuraStream", String(decrypted!!, Charsets.UTF_8))
    }

    @Test
    fun voiceSubtitleEngine_coalescesConcurrentGenerationsAndTracksCacheStats() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val videoId = 901_201
        val epNum = 1
        val workDir = File(context.cacheDir, "coalesce_cc_test_${System.nanoTime()}").apply { mkdirs() }
        val offlineDir = File(workDir, "offline_ep").apply { mkdirs() }
        val mediaDir = File(workDir, "hls_media").apply { mkdirs() }

        // Build a valid local ADTS AAC HLS segment (>= 1024 bytes) + local index.m3u8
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
        File(mediaDir, "seg0.aac").writeBytes(adts)
        val playlistFile = File(mediaDir, "index.m3u8").apply {
            writeText("#EXTM3U\n#EXT-X-VERSION:3\n#EXT-X-TARGETDURATION:6\n#EXTINF:6.0,\nseg0.aac\n#EXT-X-ENDLIST\n")
        }

        val invokeCount = java.util.concurrent.atomic.AtomicInteger(0)
        try {
            com.aurastream.app.data.VoiceSubtitleEngine.resetForTesting()
            com.aurastream.app.data.VoiceSubtitleEngine.clearOnlineCache(context)
            assertEquals(0L to 0, com.aurastream.app.data.VoiceSubtitleEngine.cacheStats(context))

            com.aurastream.app.data.VoiceSubtitleEngine.testChunkTranscriberOverride = { _ ->
                invokeCount.incrementAndGet()
                kotlinx.coroutines.delay(150)
                "Korean" to listOf(
                    com.aurastream.app.data.SubtitleCue(200L, 2_400L, "Do not leave yet."),
                    com.aurastream.app.data.SubtitleCue(2_600L, 5_100L, "I need to tell you the truth.")
                )
            }

            // Launch online playback CC + offline download CC concurrently for the same episode
            val onlineDeferred = async(kotlinx.coroutines.Dispatchers.IO) {
                com.aurastream.app.data.VoiceSubtitleEngine.generateEpisodeSubtitles(
                    context = context,
                    videoId = videoId,
                    epNum = epNum,
                    mediaUrl = "file://${playlistFile.absolutePath}",
                    offlineEpisodeDir = null
                )
            }
            val offlineDeferred = async(kotlinx.coroutines.Dispatchers.IO) {
                com.aurastream.app.data.VoiceSubtitleEngine.generateEpisodeSubtitles(
                    context = context,
                    videoId = videoId,
                    epNum = epNum,
                    mediaUrl = "file://${playlistFile.absolutePath}",
                    offlineEpisodeDir = offlineDir
                )
            }

            val onlineTrack = onlineDeferred.await()
            val offlineTrack = offlineDeferred.await()

            assertEquals("Concurrent calls for same episode must share a single transcription call", 1, invokeCount.get())
            assertEquals("Korean", onlineTrack.detectedLanguage)
            assertEquals(2, onlineTrack.cues.size)
            assertEquals(2, offlineTrack.cues.size)
            assertTrue(
                "Offline waiter must receive bundled offline subtitles_en.vtt",
                com.aurastream.app.data.VoiceSubtitleEngine.offlineSubtitleFile(offlineDir).let { it.exists() && it.length() > 12L }
            )

            val (bytes, count) = com.aurastream.app.data.VoiceSubtitleEngine.cacheStats(context)
            assertEquals(1, count)
            assertTrue("Online subtitle cache size must be > 0 bytes", bytes > 20L)

            val clearedBytes = com.aurastream.app.data.VoiceSubtitleEngine.clearOnlineCache(context)
            assertTrue(clearedBytes >= bytes)
            assertEquals(0L to 0, com.aurastream.app.data.VoiceSubtitleEngine.cacheStats(context))
        } finally {
            com.aurastream.app.data.VoiceSubtitleEngine.resetForTesting()
            com.aurastream.app.data.VoiceSubtitleEngine.clearOnlineCache(context)
            workDir.deleteRecursively()
        }
    }

    @Test
    fun persistedVaultState_roundTripsCcTextSizePreference() {
        val json = kotlinx.serialization.json.Json { ignoreUnknownKeys = true; encodeDefaults = true }
        val state = com.aurastream.app.data.PersistedVaultState(
            ccEnabled = true,
            ccTextSize = com.aurastream.app.data.CcTextSize.LARGE.name
        )
        val encoded = json.encodeToString(com.aurastream.app.data.PersistedVaultState.serializer(), state)
        val decoded = json.decodeFromString(com.aurastream.app.data.PersistedVaultState.serializer(), encoded)
        assertEquals(com.aurastream.app.data.CcTextSize.LARGE.name, decoded.ccTextSize)
        assertEquals(17f, com.aurastream.app.data.CcTextSize.valueOf(decoded.ccTextSize).fontSp, 0.01f)
    }

    @Test
    fun viewModel_wifiOnlyGuardsFullEpisodeCacheAndClearAllEvictsOfflineCc() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val repo = AuraRepository(context, "test_cc_cleanup_${System.nanoTime()}")
        val vm = AuraViewModel(repo)
        val videoId = 902_202
        val epNum = 1
        val epDir = File(repo.offlineMediaDir(), "${videoId}_ep$epNum").apply { mkdirs() }
        val mediaFile = File(epDir, "video.mp4").apply { writeBytes(ByteArray(8192) { 7 }) }
        try {
            // 1. Wi-Fi Only guard for full-episode auto-caching
            assertTrue(vm.shouldAllowFullEpisodeCache(fullCacheEnabled = true, wifiOnly = false, onWifi = false))
            assertFalse(
                "Wi-Fi Only mode must block full-episode auto-caching on cellular",
                vm.shouldAllowFullEpisodeCache(fullCacheEnabled = true, wifiOnly = true, onWifi = false)
            )
            assertTrue(
                "Wi-Fi Only mode must allow full-episode auto-caching on Wi-Fi",
                vm.shouldAllowFullEpisodeCache(fullCacheEnabled = true, wifiOnly = true, onWifi = true)
            )
            assertFalse(vm.shouldAllowFullEpisodeCache(fullCacheEnabled = false, wifiOnly = false, onWifi = true))

            // 2. clearAllOfflineDownloads must evict offline-bundled CC from memory and UI state
            val offlineVtt = com.aurastream.app.data.VoiceSubtitleEngine.offlineSubtitleFile(epDir)
            com.aurastream.app.data.VoiceSubtitleEngine.saveSubtitlesToFile(
                file = offlineVtt,
                detectedLanguage = "Mandarin",
                cues = listOf(com.aurastream.app.data.SubtitleCue(0L, 2_000L, "Saved offline line"))
            )
            // Populate VoiceSubtitleEngine memory cache with offline track
            val loaded = com.aurastream.app.data.VoiceSubtitleEngine.loadCachedSubtitles(context, videoId, epNum, epDir)
            assertNotNull(loaded)
            assertTrue(loaded!!.isFromOfflineBundle)

            repo.saveVaultState(
                com.aurastream.app.data.PersistedVaultState(
                    offlineEpisodes = listOf(
                        com.aurastream.app.data.OfflineEpisode(
                            videoId = videoId,
                            epNum = epNum,
                            title = "Test Drama",
                            epTitle = "Episode 1",
                            cover = "",
                            videoUrl = "file://${mediaFile.absolutePath}",
                            sizeBytes = mediaFile.length(),
                            hasOfflineSubtitles = true
                        )
                    )
                )
            )
            val vm2 = AuraViewModel(repo)
            vm2.ensureEpisodeSubtitles(videoId, epNum, "file://${mediaFile.absolutePath}")
            assertTrue(
                "Offline CC track must load into UI state",
                vm2.uiState.value.subtitleTracks["$videoId:$epNum"]?.isFromOfflineBundle == true
            )

            vm2.clearAllOfflineDownloads()
            assertTrue("Offline episodes must be empty after clearAllOfflineDownloads", vm2.uiState.value.offlineEpisodes.isEmpty())
            assertNull(
                "Offline CC track must be removed from UI state on clearAllOfflineDownloads",
                vm2.uiState.value.subtitleTracks["$videoId:$epNum"]
            )
            assertNull(
                "Offline CC track must be evicted from VoiceSubtitleEngine memory cache",
                com.aurastream.app.data.VoiceSubtitleEngine.loadCachedSubtitles(context, videoId, epNum, null)
            )
        } finally {
            runCatching { if (epDir.exists()) epDir.deleteRecursively() }
            com.aurastream.app.data.VoiceSubtitleEngine.clearOnlineCache(context)
        }
    }

    @Test
    fun episodeAudioExtractor_usesFast15sOpeningWindowAnd30sBodyWindows() {
        val playlist = buildString {
            appendLine("#EXTM3U")
            appendLine("#EXT-X-MEDIA-SEQUENCE:0")
            for (i in 0 until 15) {
                appendLine("#EXTINF:6.0,")
                appendLine("seg_$i.ts")
            }
            appendLine("#EXT-X-ENDLIST")
        }
        val segments = com.aurastream.app.data.EpisodeAudioExtractor.parseHlsMediaSegments(
            playlistUrl = "https://cdn.example.com/hls/index.m3u8",
            playlistText = playlist
        )
        assertEquals(15, segments.size)

        // 15s opening window (2 x 6s = 12s) + 30s body windows (5 x 6s = 30s, 5 x 6s = 30s, 3 x 6s = 18s)
        val fastWindows = com.aurastream.app.data.EpisodeAudioExtractor.groupSegmentsIntoWindows(
            segments = segments,
            targetWindowMs = 30_000L,
            firstWindowMs = 15_000L
        )
        assertEquals(4, fastWindows.size)
        assertEquals("Opening window should pack <= 15s for fast first caption", 2, fastWindows[0].size)
        assertEquals(0L, fastWindows[0].first().startMs)
        assertEquals("Second window should start right at 12s", 12_000L, fastWindows[1].first().startMs)
        assertEquals(5, fastWindows[1].size)
        assertEquals(42_000L, fastWindows[2].first().startMs)
        assertEquals(5, fastWindows[2].size)
        assertEquals(72_000L, fastWindows[3].first().startMs)
        assertEquals(3, fastWindows[3].size)
    }

    @Test
    fun voiceSubtitleEngine_stripsHallucinationsBalancesTwoLinesAndExtractsIncrementalStreamCues() {
        // 1. Non-speech hallucinations are completely stripped
        assertEquals("", com.aurastream.app.data.VoiceSubtitleEngine.cleanCueText("[Music]"))
        assertEquals("", com.aurastream.app.data.VoiceSubtitleEngine.cleanCueText("(soft background music)"))
        assertEquals("", com.aurastream.app.data.VoiceSubtitleEngine.cleanCueText("♪ ♪"))

        // 2. Stray timestamps, HTML tags, generic speaker labels, and inline sound effects are stripped
        assertEquals(
            "Don't go in there.",
            com.aurastream.app.data.VoiceSubtitleEngine.cleanCueText("[00:04] Speaker 1: <i>Don't go in there.</i> (sighs)")
        )

        // 3. Long single-line cue wraps into two visually balanced lines without a 1-word orphan
        val wrapped = com.aurastream.app.data.VoiceSubtitleEngine.balanceSubtitleLines(
            "I told you not to open that door before midnight tonight.",
            maxLineChars = 38
        )
        val wrappedLines = wrapped.split('\n')
        assertEquals("Long caption should wrap cleanly into 2 lines", 2, wrappedLines.size)
        assertTrue("First line should be <= 38 chars: ${wrappedLines[0]}", wrappedLines[0].length <= 38)
        assertTrue("Second line should be <= 38 chars: ${wrappedLines[1]}", wrappedLines[1].length <= 38)
        assertTrue("Should avoid 1-word orphan on either line", wrappedLines[0].contains(' ') && wrappedLines[1].contains(' '))

        // 4. Two-speaker dialogue turns preserve their explicit 2-line dash structure
        val dialogue = com.aurastream.app.data.VoiceSubtitleEngine.cleanCueText("- Are you sure?\n- Trust me.")
        assertEquals("- Are you sure?\n- Trust me.", dialogue)

        // 5. Micro-gap anti-flicker bridging & comfortable reading duration without overlap
        val sanitized = com.aurastream.app.data.VoiceSubtitleEngine.sanitizeAndSortCues(
            listOf(
                com.aurastream.app.data.SubtitleCue(1_000L, 1_450L, "Wait!"),
                com.aurastream.app.data.SubtitleCue(3_000L, 5_000L, "Listen closely."),
                com.aurastream.app.data.SubtitleCue(5_090L, 7_200L, "He is lying to you."),
                com.aurastream.app.data.SubtitleCue(7_500L, 9_000L, "[Music]")
            )
        )
        assertEquals("Pure [Music] cue must be dropped", 3, sanitized.size)
        assertTrue("Short cue should extend to comfortable >= 900ms reading window in silence", sanitized[0].endMs - sanitized[0].startMs >= 900L)
        assertTrue("Extended cue must not overlap next cue", sanitized[0].endMs < sanitized[1].startMs)
        assertEquals("Sub-160ms micro-gap (90ms) should be bridged to prevent flicker", sanitized[2].startMs - 1L, sanitized[1].endMs)

        // 6. Non-throwing live incremental streaming extractor parses completed cues before EOF
        val partialStream = """
            {"detectedLanguage":"Mandarin Chinese","cues":[
              {"startMs":350,"endMs":2100,"text":"Stop right there!"},
              {"startMs":2300,"endMs":4200,"text":"Who sent you here?"},
              {"startMs":4500,"endMs":6100,"text":"I won't tell
        """.trimIndent()
        val (liveLang, liveCues) = com.aurastream.app.data.VoiceSubtitleEngine.extractIncrementalStreamState(
            rawStreamPrefix = partialStream,
            chunkOffsetMs = 0L,
            chunkDurationMs = 15_000L
        )
        assertEquals("Mandarin Chinese", liveLang)
        assertEquals("Should extract the 2 completed cues live while 3rd cue is still streaming", 2, liveCues.size)
        assertEquals("Stop right there!", liveCues[0].text)
        assertEquals("Who sent you here?", liveCues[1].text)
    }

    @Test
    fun voiceSubtitleEngine_pipelinesMultiChunkTranscriptionConcurrently() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val videoId = 903_203
        val epNum = 1
        val workDir = File(context.cacheDir, "pipeline_cc_test_${System.nanoTime()}").apply { mkdirs() }
        val mediaDir = File(workDir, "hls_media").apply { mkdirs() }

        // Build 12 local ADTS AAC segments (6s each = 72s -> 12s chunk 0 + 30s chunk 1 + 30s chunk 2)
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
                File(mediaDir, "seg_$i.aac").writeBytes(adts)
                appendLine("#EXTINF:6.0,")
                appendLine("seg_$i.aac")
            }
            appendLine("#EXT-X-ENDLIST")
        }
        val playlistFile = File(mediaDir, "index.m3u8").apply { writeText(playlistText) }

        val startedOrder = java.util.Collections.synchronizedList(mutableListOf<Int>())
        val inFlightNow = java.util.concurrent.atomic.AtomicInteger(0)
        val peakParallelism = java.util.concurrent.atomic.AtomicInteger(0)
        try {
            com.aurastream.app.data.VoiceSubtitleEngine.resetForTesting()
            com.aurastream.app.data.VoiceSubtitleEngine.clearOnlineCache(context)
            com.aurastream.app.data.EpisodeAudioExtractor.testMaxSinglePassDurationMsOverride = 1L

            com.aurastream.app.data.VoiceSubtitleEngine.testChunkTranscriberOverride = { chunk ->
                startedOrder.add(chunk.index)
                val concurrent = inFlightNow.incrementAndGet()
                peakParallelism.updateAndGet { prev -> maxOf(prev, concurrent) }
                try {
                    // Chunk 1 finishes slower than chunk 2 so we verify chronological sorting on completion
                    kotlinx.coroutines.delay(if (chunk.index == 1) 180L else 60L)
                    "Mandarin Chinese" to listOf(
                        com.aurastream.app.data.SubtitleCue(
                            startMs = chunk.offsetMs + 500L,
                            endMs = chunk.offsetMs + 3_500L,
                            text = "Line from chunk ${chunk.index}"
                        )
                    )
                } finally {
                    inFlightNow.decrementAndGet()
                }
            }

            val track = com.aurastream.app.data.VoiceSubtitleEngine.generateEpisodeSubtitles(
                context = context,
                videoId = videoId,
                epNum = epNum,
                mediaUrl = "file://${playlistFile.absolutePath}"
            )

            assertEquals("Chunk 0 must run first for fast-start", 0, startedOrder.first())
            assertEquals("All 5 audio chunks (12s + 18s + 18s + 18s + 6s) must be transcribed", 5, startedOrder.size)
            assertTrue("Remaining chunks should transcribe concurrently", peakParallelism.get() >= 2)
            assertEquals("Mandarin", track.detectedLanguage)
            assertEquals(5, track.cues.size)
            for (idx in 0 until 5) {
                assertEquals("Line from chunk $idx", track.cues[idx].text)
                if (idx > 0) {
                    assertTrue("Cues must be strictly ordered chronologically", track.cues[idx - 1].endMs < track.cues[idx].startMs)
                }
            }
            assertFalse(track.isGenerating)
            assertNull(track.errorMessage)
        } finally {
            com.aurastream.app.data.VoiceSubtitleEngine.resetForTesting()
            com.aurastream.app.data.VoiceSubtitleEngine.clearOnlineCache(context)
            workDir.deleteRecursively()
        }
    }

    @Test
    fun voiceSubtitleEngine_normalizesSecondsColonTimeAndAbsoluteChunkTimestamps() {
        // 1. Model accidentally returns seconds instead of milliseconds for a 15-second clip
        val secondsJson = """
            {
              "detectedLanguage": "Korean",
              "cues": [
                {"startMs": 1.2, "endMs": 3.8, "text": "Wait right here for me."},
                {"startMs": 5.0, "endMs": 8.4, "text": "I will be right back."}
              ]
            }
        """.trimIndent()
        val (langSec, cuesSec) = com.aurastream.app.data.VoiceSubtitleEngine.parseStructuredChunkJson(
            rawJson = secondsJson,
            chunkOffsetMs = 0L,
            chunkDurationMs = 15_000L
        )
        assertEquals("Korean", langSec)
        assertEquals(2, cuesSec.size)
        assertEquals(1_200L, cuesSec[0].startMs)
        assertEquals(3_800L, cuesSec[0].endMs)
        assertEquals(5_000L, cuesSec[1].startMs)
        assertEquals(8_400L, cuesSec[1].endMs)

        // 2. Model returns MM:SS.mmm colon-formatted strings
        val colonJson = """
            {
              "detectedLanguage": "Japanese",
              "cues": [
                {"startMs": "00:02.500", "endMs": "00:05.250", "text": "Don't look away now."}
              ]
            }
        """.trimIndent()
        val (_, cuesColon) = com.aurastream.app.data.VoiceSubtitleEngine.parseStructuredChunkJson(
            rawJson = colonJson,
            chunkOffsetMs = 15_000L,
            chunkDurationMs = 30_000L
        )
        assertEquals(1, cuesColon.size)
        assertEquals(17_500L, cuesColon[0].startMs)
        assertEquals(20_250L, cuesColon[0].endMs)

        // 3. Model returns episode-absolute timestamps instead of chunk-relative timestamps on chunk at 45s
        val absoluteJson = """
            {
              "detectedLanguage": "Mandarin",
              "cues": [
                {"startMs": 46200, "endMs": 49100, "text": "Everything changes tonight."},
                {"startMs": 51000, "endMs": 54500, "text": "We have no time left."}
              ]
            }
        """.trimIndent()
        val (_, cuesAbs) = com.aurastream.app.data.VoiceSubtitleEngine.parseStructuredChunkJson(
            rawJson = absoluteJson,
            chunkOffsetMs = 45_000L,
            chunkDurationMs = 30_000L
        )
        assertEquals(2, cuesAbs.size)
        assertEquals(46_200L, cuesAbs[0].startMs)
        assertEquals(49_100L, cuesAbs[0].endMs)
        assertEquals(51_000L, cuesAbs[1].startMs)
        assertEquals(54_500L, cuesAbs[1].endMs)
    }

    @Test
    fun episodeAudioExtractor_trimsLeadingPartialBytesToFirstAdtsSyncword() {
        val raw = byteArrayOf(
            0x12, 0x34, 0x56, 0x78, // partial trailing bytes from previous AAC frame
            0xFF.toByte(), 0xF1.toByte(), 0x50, 0x80.toByte(), 0x02, 0x1F, 0xFC.toByte()
        )
        val trimmed = com.aurastream.app.data.EpisodeAudioExtractor.trimToFirstAdtsSync(raw)
        assertEquals(7, trimmed.size)
        assertEquals(0xFF.toByte(), trimmed[0])
        assertEquals(0xF1.toByte(), trimmed[1])

        // Already-aligned ADTS payload returns unchanged
        val aligned = byteArrayOf(0xFF.toByte(), 0xF9.toByte(), 0x50, 0x80.toByte(), 0x01, 0x02)
        val trimmedAligned = com.aurastream.app.data.EpisodeAudioExtractor.trimToFirstAdtsSync(aligned)
        assertEquals(aligned.size, trimmedAligned.size)
        assertEquals(0xFF.toByte(), trimmedAligned[0])
    }

    @Test
    fun persistedVaultState_andViewModelClampAndRoundTripCcPosition() {
        // NaN / Infinity / out-of-range coordinates clamp safely inside viewport bounds
        val (nanX, nanY) = com.aurastream.app.data.VoiceSubtitleEngine.clampCcPosition(Float.NaN, Float.POSITIVE_INFINITY)
        assertEquals(com.aurastream.app.data.VoiceSubtitleEngine.DEFAULT_CC_POS_X, nanX, 0.0001f)
        assertEquals(com.aurastream.app.data.VoiceSubtitleEngine.DEFAULT_CC_POS_Y, nanY, 0.0001f)

        val (minX, maxY) = com.aurastream.app.data.VoiceSubtitleEngine.clampCcPosition(-3.5f, 9.2f)
        assertEquals(0.06f, minX, 0.0001f)
        assertEquals(0.98f, maxY, 0.0001f)

        // PersistedVaultState round-trips custom CC position
        val context = ApplicationProvider.getApplicationContext<Context>()
        val repo = AuraRepository(context, "cc_pos_roundtrip_${System.nanoTime()}")
        repo.saveVaultState(com.aurastream.app.data.PersistedVaultState(ccPosX = 0.32f, ccPosY = 0.24f))
        val restored = repo.loadVaultState()
        assertEquals(0.32f, restored.ccPosX, 0.001f)
        assertEquals(0.24f, restored.ccPosY, 0.001f)

        // ViewModel restores, updates, clamps, and resets CC position cleanly
        val vm = AuraViewModel(repo)
        assertEquals(0.32f, vm.uiState.value.ccPosX, 0.001f)
        assertEquals(0.24f, vm.uiState.value.ccPosY, 0.001f)

        vm.setCcPosition(1.5f, -0.4f)
        assertEquals(0.94f, vm.uiState.value.ccPosX, 0.001f)
        assertEquals(0.08f, vm.uiState.value.ccPosY, 0.001f)

        vm.resetCcPosition()
        assertEquals(com.aurastream.app.data.VoiceSubtitleEngine.DEFAULT_CC_POS_X, vm.uiState.value.ccPosX, 0.001f)
        assertEquals(com.aurastream.app.data.VoiceSubtitleEngine.DEFAULT_CC_POS_Y, vm.uiState.value.ccPosY, 0.001f)
    }

    @Test
    fun geminiApiKeyPool_masksRedactsBulkImportsAndRespectsEditionRouting() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        try {
            com.aurastream.app.data.GeminiApiKeyPool.resetForTesting(context)

            val sampleA = "TEST_KEY_ALPHA_1234567890_AAAA"
            val sampleB = "TEST_KEY_BRAVO_1234567890_BBBB"
            val sampleC = "TEST_KEY_CHARLIE_12345678_CCCC"
            assertEquals("TEST_K••••AAAA", com.aurastream.app.data.GeminiApiKeyPool.maskApiKey(sampleA))
            val fakeSecretToken = "AI" + "zaSyFakeExampleSecret1234567890"
            val redacted = com.aurastream.app.data.GeminiApiKeyPool.redactSecrets(
                "Auth error for key $fakeSecretToken in request"
            )
            assertFalse("Raw secret key must be redacted", redacted.contains("FakeExample"))
            assertTrue("Redacted placeholder must appear", redacted.contains("[REDACTED_KEY]"))

            val addRes = com.aurastream.app.data.GeminiApiKeyPool.addKeys(
                context = context,
                rawInput = "$sampleA\n$sampleB, $sampleA\nshort\n$sampleC",
                customLabel = "Pool"
            )
            assertEquals(3, addRes.addedCount)
            assertEquals(1, addRes.duplicateCount)
            assertEquals(1, addRes.invalidFormatCount)
            assertEquals(3, com.aurastream.app.data.GeminiApiKeyPool.stateFlow.value.keys.size)

            // Personal Edition default (AUTO): Firebase AI Main, API Keys Backup
            com.aurastream.app.data.GeminiApiKeyPool.testEditionOverride = false
            assertFalse(
                "Personal Edition AUTO must keep Firebase AI as Main and API Keys as Backup",
                com.aurastream.app.data.GeminiApiKeyPool.shouldUseApiKeysFirst()
            )

            // Public Edition default (AUTO): API Keys Main, Firebase AI Backup
            com.aurastream.app.data.GeminiApiKeyPool.testEditionOverride = true
            assertTrue(
                "Public Edition AUTO must use API Key Pool as Main when keys exist",
                com.aurastream.app.data.GeminiApiKeyPool.shouldUseApiKeysFirst()
            )

            // Public Edition NEVER routes to Firebase even if preference was imported/set
            com.aurastream.app.data.GeminiApiKeyPool.setRoutingMode(context, com.aurastream.app.data.ApiKeyRoutingMode.FIREBASE_FIRST)
            assertTrue(
                "Public Edition must strictly ignore FIREBASE_FIRST and never use Firebase",
                com.aurastream.app.data.GeminiApiKeyPool.shouldUseApiKeysFirst()
            )

            // Personal Edition honors manual routing overrides
            com.aurastream.app.data.GeminiApiKeyPool.testEditionOverride = false
            assertFalse(com.aurastream.app.data.GeminiApiKeyPool.shouldUseApiKeysFirst())
            com.aurastream.app.data.GeminiApiKeyPool.setRoutingMode(context, com.aurastream.app.data.ApiKeyRoutingMode.API_KEYS_FIRST)
            assertTrue(com.aurastream.app.data.GeminiApiKeyPool.shouldUseApiKeysFirst())
        } finally {
            com.aurastream.app.data.GeminiApiKeyPool.resetForTesting(context)
        }
    }

    @Test
    fun geminiApiKeyPool_rotatesOnRateLimitSkipsInvalidAndSupportsLiveTester() = kotlinx.coroutines.runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        try {
            com.aurastream.app.data.GeminiApiKeyPool.resetForTesting(context)
            val keyRateLimited = "TEST_KEY_RATELIMIT_000000001"
            val keyInvalid = "TEST_KEY_INVALID_00000000002"
            val keyHealthy = "TEST_KEY_HEALTHY_00000000003"
            com.aurastream.app.data.GeminiApiKeyPool.addKeys(
                context = context,
                rawInput = "$keyRateLimited\n$keyInvalid\n$keyHealthy",
                customLabel = "Node"
            )

            val attemptedKeys = java.util.Collections.synchronizedList(mutableListOf<String>())
            com.aurastream.app.data.GeminiApiKeyPool.testHttpExecutorOverride = { apiKey, _, isLiveTest ->
                attemptedKeys.add(apiKey)
                when (apiKey) {
                    keyRateLimited -> com.aurastream.app.data.GeminiApiKeyPool.RestCallResult(
                        httpCode = 429,
                        responseText = "",
                        errorBody = """{"error":{"message":"RESOURCE_EXHAUSTED quota rate limit"}}""",
                        latencyMs = 95L
                    )
                    keyInvalid -> com.aurastream.app.data.GeminiApiKeyPool.RestCallResult(
                        httpCode = 400,
                        responseText = "",
                        errorBody = """{"error":{"message":"API_KEY_INVALID"}}""",
                        latencyMs = 80L
                    )
                    else -> com.aurastream.app.data.GeminiApiKeyPool.RestCallResult(
                        httpCode = 200,
                        responseText = if (isLiveTest) "OK" else """{"detectedLanguage":"Korean","cues":[{"startMs":500,"endMs":2400,"text":"We made it in time."}]}""",
                        latencyMs = 140L
                    )
                }
            }

            // 1. Transcription call must seamlessly rotate past 429 & 400 keys and succeed on healthy key
            val (jsonOut, usedLabel) = com.aurastream.app.data.GeminiApiKeyPool.transcribeAudioChunkViaKeyPool(
                audioBytes = byteArrayOf(0xFF.toByte(), 0xF1.toByte(), 0x50, 0x80.toByte()),
                mimeType = "audio/aac",
                systemInstruction = "Test",
                promptText = "Transcribe"
            )
            assertTrue("Must return healthy key response", jsonOut.contains("We made it in time."))
            assertEquals("Node #3", usedLabel)
            // Key 1 exhausts all separate per-model quotas in MODEL_CASCADE before switching to Key 2 (invalid) -> Key 3
            assertEquals(com.aurastream.app.data.GeminiApiKeyPool.MODEL_CASCADE.size + 2, attemptedKeys.size)

            val snapAfterRoute = com.aurastream.app.data.GeminiApiKeyPool.stateFlow.value
            val k0Id = snapAfterRoute.keys[0].id
            assertTrue(
                "All rate-limited Gemini models on Key 1 must have per-model cooldown before rotating key",
                com.aurastream.app.data.GeminiApiKeyPool.MODEL_CASCADE.all {
                    com.aurastream.app.data.GeminiApiKeyPool.isModelCoolingDown(k0Id, it.modelName)
                }
            )
            assertTrue(snapAfterRoute.keys[0].cooldownUntilMs > System.currentTimeMillis())
            assertTrue(snapAfterRoute.keys[0].lastError.orEmpty().contains("429") || snapAfterRoute.keys[0].lastError.orEmpty().contains("Rate limited"))
            assertEquals(com.aurastream.app.data.ApiKeyHealthStatus.INVALID, snapAfterRoute.keys[1].status)
            assertEquals(com.aurastream.app.data.ApiKeyHealthStatus.ACTIVE, snapAfterRoute.keys[2].status)
            assertEquals(1, snapAfterRoute.keys[2].successCount)

            // 2. Live Tester checks all enabled keys and records status + latency
            com.aurastream.app.data.GeminiApiKeyPool.testAllKeys()
            val snapAfterTest = com.aurastream.app.data.GeminiApiKeyPool.stateFlow.value
            assertEquals(com.aurastream.app.data.ApiKeyHealthStatus.RATE_LIMITED, snapAfterTest.keys[0].status)
            assertEquals(com.aurastream.app.data.ApiKeyHealthStatus.INVALID, snapAfterTest.keys[1].status)
            assertEquals(com.aurastream.app.data.ApiKeyHealthStatus.ACTIVE, snapAfterTest.keys[2].status)
            assertEquals(140L, snapAfterTest.keys[2].lastLatencyMs)

            // 3. Clearing cooldowns resets temporary rate-limit cooldown without clearing permanent invalid status
            com.aurastream.app.data.GeminiApiKeyPool.clearAllCooldowns()
            val snapAfterClear = com.aurastream.app.data.GeminiApiKeyPool.stateFlow.value
            assertEquals(0L, snapAfterClear.keys[0].cooldownUntilMs)
            assertEquals(com.aurastream.app.data.ApiKeyHealthStatus.INVALID, snapAfterClear.keys[1].status)
        } finally {
            com.aurastream.app.data.GeminiApiKeyPool.resetForTesting(context)
        }
    }

    @Test
    fun voiceSubtitleEngine_routesPersonalBackupAndPublicMainEndToEnd() = kotlinx.coroutines.runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val workDir = File(context.cacheDir, "cc_edition_routing_${System.nanoTime()}").apply { mkdirs() }
        val adts = ByteArray(16 * 64) { 0x33 }.apply {
            for (frameIdx in 0 until 16) {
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
        File(workDir, "seg_0.aac").writeBytes(adts)
        val playlistFile = File(workDir, "index.m3u8").apply {
            writeText("#EXTM3U\n#EXT-X-VERSION:3\n#EXT-X-TARGETDURATION:6\n#EXTINF:6.0,\nseg_0.aac\n#EXT-X-ENDLIST\n")
        }

        try {
            com.aurastream.app.data.VoiceSubtitleEngine.resetForTesting()
            com.aurastream.app.data.VoiceSubtitleEngine.clearOnlineCache(context)
            com.aurastream.app.data.GeminiApiKeyPool.resetForTesting(context)
            com.aurastream.app.data.GeminiApiKeyPool.addKeys(context, "TEST_KEY_BACKUP_MAIN_000001", "PrimaryKey")

            // Case 1: Personal Edition -> Firebase is Main; when Firebase + Cloudflare AI fail, API Key Pool takes over as Backup
            com.aurastream.app.data.GeminiApiKeyPool.testEditionOverride = false
            var fbCallsPersonal = 0
            var cfCallsPersonal = 0
            com.aurastream.app.data.VoiceSubtitleEngine.testFirebaseStreamOverride = {
                fbCallsPersonal++
                throw IllegalStateException("429 RESOURCE_EXHAUSTED quota")
            }
            com.aurastream.app.data.CloudflareAiClient.testEndpointOverride = { _, _, _ ->
                cfCallsPersonal++
                throw java.io.IOException("429 Cloudflare Workers AI Neurons exhausted")
            }
            com.aurastream.app.data.GeminiApiKeyPool.testHttpExecutorOverride = { _, _, _ ->
                com.aurastream.app.data.GeminiApiKeyPool.RestCallResult(
                    httpCode = 200,
                    responseText = """{"detectedLanguage":"Mandarin","cues":[{"startMs":400,"endMs":2800,"text":"Backup key saved the captions."}]}""",
                    latencyMs = 110L
                )
            }
            val personalTrack = com.aurastream.app.data.VoiceSubtitleEngine.generateEpisodeSubtitles(
                context = context,
                videoId = 9001,
                epNum = 1,
                mediaUrl = "file://${playlistFile.absolutePath}",
                forceRegenerate = true
            )
            assertEquals("Personal Edition must attempt Firebase AI Logic first", 1, fbCallsPersonal)
            assertEquals("Personal Edition must try Cloudflare Workers AI before backup API key pool", 1, cfCallsPersonal)
            assertEquals(1, personalTrack.cues.size)
            assertEquals("Backup key saved the captions.", personalTrack.cues[0].text)
            assertTrue("Source label should reflect backup API key", personalTrack.sourceLabel.contains("PrimaryKey"))

            // Case 2: Public Edition -> API Key Pool is Main (Firebase & Cloudflare AI are NOT called)
            com.aurastream.app.data.GeminiApiKeyPool.testEditionOverride = true
            var fbCallsPublic = 0
            var cfCallsPublic = 0
            com.aurastream.app.data.VoiceSubtitleEngine.testFirebaseStreamOverride = {
                fbCallsPublic++
                """{"detectedLanguage":"Japanese","cues":[{"startMs":400,"endMs":2600,"text":"Firebase backup line."}]}"""
            }
            com.aurastream.app.data.CloudflareAiClient.testEndpointOverride = { _, _, _ ->
                cfCallsPublic++
                """{"detectedLanguage":"Japanese","cues":[{"startMs":400,"endMs":2600,"text":"Cloudflare line."}]}"""
            }
            com.aurastream.app.data.GeminiApiKeyPool.testHttpExecutorOverride = { _, _, _ ->
                com.aurastream.app.data.GeminiApiKeyPool.RestCallResult(
                    httpCode = 200,
                    responseText = """{"detectedLanguage":"Japanese","cues":[{"startMs":500,"endMs":2900,"text":"Public main API key caption."}]}""",
                    latencyMs = 100L
                )
            }
            val publicTrack = com.aurastream.app.data.VoiceSubtitleEngine.generateEpisodeSubtitles(
                context = context,
                videoId = 9002,
                epNum = 1,
                mediaUrl = "file://${playlistFile.absolutePath}",
                forceRegenerate = true
            )
            assertEquals("Public Edition must NOT call Firebase when API Key Pool succeeds", 0, fbCallsPublic)
            assertEquals("Public Edition must NEVER call Cloudflare AI", 0, cfCallsPublic)
            assertEquals(1, publicTrack.cues.size)
            assertEquals("Public main API key caption.", publicTrack.cues[0].text)

            // Case 3: Public Edition -> NEVER falls back to Firebase AI Logic even when all API keys fail
            com.aurastream.app.data.GeminiApiKeyPool.testHttpExecutorOverride = { _, _, _ ->
                com.aurastream.app.data.GeminiApiKeyPool.RestCallResult(
                    httpCode = 429,
                    responseText = "",
                    errorBody = "RESOURCE_EXHAUSTED",
                    latencyMs = 50L
                )
            }
            val publicExhaustedTrack = com.aurastream.app.data.VoiceSubtitleEngine.generateEpisodeSubtitles(
                context = context,
                videoId = 9003,
                epNum = 1,
                mediaUrl = "file://${playlistFile.absolutePath}",
                forceRegenerate = true
            )
            assertEquals("Public Edition must NEVER call Firebase even when all API keys fail", 0, fbCallsPublic)
            assertEquals("Public Edition must NEVER call Cloudflare AI even when all API keys fail", 0, cfCallsPublic)
            assertTrue("Exhausted Public track should have no cues", publicExhaustedTrack.cues.isEmpty())
            assertTrue(
                "Exhausted Public track should surface helpful API key error",
                !publicExhaustedTrack.errorMessage.isNullOrBlank()
            )
        } finally {
            com.aurastream.app.data.VoiceSubtitleEngine.resetForTesting()
            com.aurastream.app.data.VoiceSubtitleEngine.clearOnlineCache(context)
            com.aurastream.app.data.GeminiApiKeyPool.resetForTesting(context)
            workDir.deleteRecursively()
        }
    }

    @Test
    fun geminiApiKeyPool_supportsBulkEnvParsingModelFailoverRenameAndInvalidCleanup() = kotlinx.coroutines.runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        try {
            com.aurastream.app.data.GeminiApiKeyPool.resetForTesting(context)

            val k1 = "TEST_KEY_FAILOVER_ONE_00001"
            val k2 = "TEST_KEY_INVALID_TWO_000002"
            val addRes = com.aurastream.app.data.GeminiApiKeyPool.addKeys(
                context = context,
                rawInput = "GEMINI_API_KEY=\"$k1\"  '$k2'",
                customLabel = ""
            )
            assertEquals("Must parse quoted & KEY=VALUE space-separated keys", 2, addRes.addedCount)

            val id1 = com.aurastream.app.data.GeminiApiKeyPool.stateFlow.value.keys[0].id
            val id2 = com.aurastream.app.data.GeminiApiKeyPool.stateFlow.value.keys[1].id
            assertTrue(com.aurastream.app.data.GeminiApiKeyPool.renameKey(context, id1, "Primary Env Key"))
            assertEquals("Primary Env Key", com.aurastream.app.data.GeminiApiKeyPool.stateFlow.value.keys[0].label)

            // Disable k2 temporarily so only k1 is active, then return 429 on gemini-4-hydrogen and 200 on gemini-3.5-flash-lite
            com.aurastream.app.data.GeminiApiKeyPool.setKeyEnabled(context, id2, false)
            val triedModels = mutableListOf<String>()
            com.aurastream.app.data.GeminiApiKeyPool.testHttpExecutorOverride = { apiKey, model, _ ->
                if (apiKey == k1 && model == "gemini-4-hydrogen") {
                    triedModels.add(model)
                    com.aurastream.app.data.GeminiApiKeyPool.RestCallResult(
                        httpCode = 429,
                        responseText = "",
                        errorBody = "RESOURCE_EXHAUSTED",
                        latencyMs = 45L,
                        retryAfterMs = 30_000L
                    )
                } else if (apiKey == k1 && model == "gemini-3.5-flash-lite") {
                    triedModels.add(model)
                    com.aurastream.app.data.GeminiApiKeyPool.RestCallResult(
                        httpCode = 200,
                        responseText = """{"detectedLanguage":"Spanish","cues":[{"startMs":200,"endMs":1800,"text":"Rescued via Lite fallback."}]}""",
                        latencyMs = 75L
                    )
                } else {
                    com.aurastream.app.data.GeminiApiKeyPool.RestCallResult(
                        httpCode = 400,
                        responseText = "",
                        errorBody = """{"error":{"message":"API_KEY_INVALID"}}""",
                        latencyMs = 40L
                    )
                }
            }

            val (jsonOut, usedLabel) = com.aurastream.app.data.GeminiApiKeyPool.transcribeAudioChunkViaKeyPool(
                audioBytes = byteArrayOf(0xFF.toByte(), 0xF1.toByte(), 0x50, 0x80.toByte()),
                mimeType = "audio/aac",
                systemInstruction = "Test",
                promptText = "Transcribe"
            )
            assertEquals("Primary Env Key", usedLabel)
            assertTrue(jsonOut.contains("Rescued via Lite fallback."))
            assertEquals(listOf("gemini-4-hydrogen", "gemini-3.5-flash-lite"), triedModels)
            val k1Snap = com.aurastream.app.data.GeminiApiKeyPool.stateFlow.value.keys.first { it.id == id1 }
            assertEquals(com.aurastream.app.data.ApiKeyHealthStatus.ACTIVE, k1Snap.status)
            assertEquals("gemini-3.5-flash-lite", k1Snap.lastModel)

            // Re-enable k2, mark invalid via Live Test, then sweep all invalid keys cleanly
            com.aurastream.app.data.GeminiApiKeyPool.setKeyEnabled(context, id2, true)
            com.aurastream.app.data.GeminiApiKeyPool.testSingleKey(id2)
            assertEquals(
                com.aurastream.app.data.ApiKeyHealthStatus.INVALID,
                com.aurastream.app.data.GeminiApiKeyPool.stateFlow.value.keys.first { it.id == id2 }.status
            )
            val removed = com.aurastream.app.data.GeminiApiKeyPool.removeInvalidKeys(context)
            assertEquals(1, removed)
            assertEquals(1, com.aurastream.app.data.GeminiApiKeyPool.stateFlow.value.keys.size)
            assertEquals(id1, com.aurastream.app.data.GeminiApiKeyPool.stateFlow.value.keys[0].id)
        } finally {
            com.aurastream.app.data.GeminiApiKeyPool.resetForTesting(context)
        }
    }

    @Test
    fun geminiApiKeyPool_supportsGroqDetectionLiveVerificationAndWhisperTranslation() = kotlinx.coroutines.runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        try {
            com.aurastream.app.data.GeminiApiKeyPool.resetForTesting(context)
            val groqLiveKey = "gsk_test_live_whisper_00000000001"
            val deadGeminiKey = "AIzaTestDeadRejectedKey00000000002"

            assertEquals(
                com.aurastream.app.data.AiKeyProvider.GROQ,
                com.aurastream.app.data.GeminiApiKeyPool.detectProviderFromKey(groqLiveKey)
            )
            assertEquals(
                com.aurastream.app.data.AiKeyProvider.GEMINI,
                com.aurastream.app.data.GeminiApiKeyPool.detectProviderFromKey(deadGeminiKey)
            )

            com.aurastream.app.data.GeminiApiKeyPool.testEditionOverride = true
            com.aurastream.app.data.GeminiApiKeyPool.testHttpExecutorOverride = { apiKey, model, isLiveTest ->
                if (apiKey == deadGeminiKey) {
                    com.aurastream.app.data.GeminiApiKeyPool.RestCallResult(
                        httpCode = 401,
                        responseText = "",
                        errorBody = """{"error":{"message":"invalid_api_key"}}""",
                        latencyMs = 35L
                    )
                } else if (isLiveTest) {
                    assertEquals(com.aurastream.app.data.GeminiApiKeyPool.GROQ_WHISPER_MODEL, model)
                    com.aurastream.app.data.GeminiApiKeyPool.RestCallResult(
                        httpCode = 200,
                        responseText = "OK",
                        latencyMs = 60L
                    )
                } else {
                    assertEquals(com.aurastream.app.data.GeminiApiKeyPool.GROQ_WHISPER_MODEL, model)
                    com.aurastream.app.data.GeminiApiKeyPool.RestCallResult(
                        httpCode = 200,
                        responseText = """{"language":"chinese","segments":[{"start":0.4,"end":2.2,"text":"Stand back!"},{"start":2.5,"end":4.0,"text":"Help is here."}]}""",
                        latencyMs = 85L
                    )
                }
            }

            // Dead key must be strictly rejected on Public Edition
            val deadResult = com.aurastream.app.data.GeminiApiKeyPool.addAndVerifyKeys(
                context = context,
                rawInput = deadGeminiKey,
                customLabel = "DeadKey",
                rejectDeadKeys = true
            )
            assertEquals(0, deadResult.addedLiveCount)
            assertEquals(1, deadResult.rejectedDeadCount)
            assertFalse(com.aurastream.app.data.GeminiApiKeyPool.hasVerifiedLiveKeys())
            assertTrue(com.aurastream.app.data.GeminiApiKeyPool.stateFlow.value.keys.isEmpty())

            // Live Groq key is verified & saved
            val liveResult = com.aurastream.app.data.GeminiApiKeyPool.addAndVerifyKeys(
                context = context,
                rawInput = groqLiveKey,
                customLabel = "GroqWhisper",
                rejectDeadKeys = true
            )
            assertEquals(1, liveResult.addedLiveCount)
            assertEquals(0, liveResult.rejectedDeadCount)
            assertTrue(com.aurastream.app.data.GeminiApiKeyPool.hasVerifiedLiveKeys())
            val savedEntry = com.aurastream.app.data.GeminiApiKeyPool.stateFlow.value.keys.single()
            assertEquals(com.aurastream.app.data.AiKeyProvider.GROQ, savedEntry.provider)
            assertEquals(com.aurastream.app.data.ApiKeyHealthStatus.ACTIVE, savedEntry.status)

            // Whisper verbose_json response normalizes to canonical cue JSON
            val (cueJson, label) = com.aurastream.app.data.GeminiApiKeyPool.transcribeAudioChunkViaKeyPool(
                audioBytes = byteArrayOf(0xFF.toByte(), 0xF1.toByte(), 0x50, 0x80.toByte()),
                mimeType = "audio/aac",
                systemInstruction = "Translate",
                promptText = "Drama"
            )
            assertEquals("GroqWhisper", label)
            val parsed = org.json.JSONObject(cueJson)
            assertEquals("Chinese", parsed.getString("detectedLanguage"))
            val cues = parsed.getJSONArray("cues")
            assertEquals(2, cues.length())
            assertEquals(400L, cues.getJSONObject(0).getLong("startMs"))
            assertEquals(2200L, cues.getJSONObject(0).getLong("endMs"))
            assertEquals("Stand back!", cues.getJSONObject(0).getString("text"))
        } finally {
            com.aurastream.app.data.GeminiApiKeyPool.resetForTesting(context)
        }
    }

    @Test
    fun geminiApiKeyPool_isolatesAccountVaultsAndCloudEncryptionRoundTrip() = kotlinx.coroutines.runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        try {
            com.aurastream.app.data.GeminiApiKeyPool.resetForTesting(context)

            val guestKey = "TEST_GUEST_ONLY_KEY_0000001"
            val googleKey = "gsk_test_google_synced_00002"
            com.aurastream.app.data.GeminiApiKeyPool.setActiveAccount(context, "test_guest_acc")
            com.aurastream.app.data.GeminiApiKeyPool.addKeys(context, guestKey, "Guest")

            com.aurastream.app.data.GeminiApiKeyPool.setActiveAccount(context, "google_uid_abc")
            assertTrue(
                "New Google account vault must not inherit guest account keys",
                com.aurastream.app.data.GeminiApiKeyPool.stateFlow.value.keys.isEmpty()
            )

            // Encrypt for uid_abc -> wrong uid cannot decrypt -> right uid restores cleanly
            val encrypted = com.aurastream.app.data.CloudUserSyncRepository.encryptCloudKey("uid_abc", googleKey)
            assertTrue(encrypted.startsWith("cv1:"))
            assertNull(com.aurastream.app.data.CloudUserSyncRepository.decryptCloudKey("other_uid", encrypted))
            val decrypted = com.aurastream.app.data.CloudUserSyncRepository.decryptCloudKey("uid_abc", encrypted)
            assertEquals(googleKey, decrypted)

            val importedCount = com.aurastream.app.data.GeminiApiKeyPool.importKeysFromCloud(
                context = context,
                cloudKeys = listOf(
                    com.aurastream.app.data.RestoredCloudApiKey(
                        id = "cloud_key_1",
                        label = "Synced Groq",
                        providerName = "GROQ",
                        plainKey = decrypted!!,
                        maskedPreview = com.aurastream.app.data.GeminiApiKeyPool.maskApiKey(decrypted),
                        keyFingerprint = "",
                        enabled = true,
                        addedAtMs = 123456L
                    )
                ),
                routingModeFromCloud = com.aurastream.app.data.ApiKeyRoutingMode.API_KEYS_FIRST
            )
            assertEquals(2, importedCount) // 1 key + 1 routing change
            val exported = com.aurastream.app.data.GeminiApiKeyPool.exportKeysForCloudSync()
            assertEquals(1, exported.size)
            assertEquals(googleKey, exported[0].plainKey)
            assertEquals("GROQ", exported[0].providerName)
            assertEquals(
                com.aurastream.app.data.ApiKeyRoutingMode.API_KEYS_FIRST,
                com.aurastream.app.data.GeminiApiKeyPool.stateFlow.value.routingMode
            )
        } finally {
            com.aurastream.app.data.GeminiApiKeyPool.resetForTesting(context)
        }
    }

    @Test
    fun auraViewModel_enforcesGuestAuthGateAndPublicLiveKeyGate() = kotlinx.coroutines.runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val guestAcc = "test_cc_guest_${System.nanoTime()}"
        val publicAcc = "test_cc_public_${System.nanoTime()}"
        try {
            com.aurastream.app.data.VoiceSubtitleEngine.resetForTesting()
            com.aurastream.app.data.VoiceSubtitleEngine.clearOnlineCache(context)
            com.aurastream.app.data.GeminiApiKeyPool.resetForTesting(context)

            // 1. Personal Edition Guest user is NOT blocked by a sign-in gate (built-in Firebase AI works directly)
            com.aurastream.app.data.GeminiApiKeyPool.testEditionOverride = false
            val guestVm = AuraViewModel(
                repository = AuraRepository(context, accountKey = guestAcc),
                authMode = com.aurastream.app.data.AuthMode.GUEST,
                accountDisplayName = "Guest"
            )
            guestVm.ensureEpisodeSubtitles(
                videoId = 7101,
                epNum = 1,
                mediaUrl = "https://example.com/drama/7101/ep1.m3u8"
            )
            val guestTrack = guestVm.uiState.value.subtitleTracks["7101:1"]
            assertFalse(
                "Personal Edition Guest users must not be forced to sign in for AI CC",
                guestTrack?.errorMessage.orEmpty().contains("Sign in", ignoreCase = true)
            )

            // 2. Public Edition without verified live key is strictly gated before network call
            com.aurastream.app.data.GeminiApiKeyPool.testEditionOverride = true
            val emailVm = AuraViewModel(
                repository = AuraRepository(context, accountKey = publicAcc),
                authMode = com.aurastream.app.data.AuthMode.EMAIL,
                accountDisplayName = "Member",
                accountEmail = "member@example.com"
            )
            emailVm.ensureEpisodeSubtitles(
                videoId = 7102,
                epNum = 1,
                mediaUrl = "https://example.com/drama/7102/ep1.m3u8"
            )
            // Poll briefly until coroutine gate emits error state
            var publicTrack: com.aurastream.app.data.EpisodeSubtitleTrack? = null
            repeat(30) {
                org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()
                publicTrack = emailVm.uiState.value.subtitleTracks["7102:1"]
                if (publicTrack?.errorMessage != null) return@repeat
                kotlinx.coroutines.delay(25)
            }
            assertNotNull(publicTrack)
            assertFalse(publicTrack!!.isGenerating)
            assertTrue(
                "Public Edition should require a verified live API key",
                publicTrack!!.errorMessage.orEmpty().contains("live verified", ignoreCase = true)
            )
        } finally {
            com.aurastream.app.data.VoiceSubtitleEngine.resetForTesting()
            com.aurastream.app.data.VoiceSubtitleEngine.clearOnlineCache(context)
            com.aurastream.app.data.GeminiApiKeyPool.resetForTesting(context)
        }
    }

    @Test
    fun geminiApiKeyPool_liveTestProbesLiteFirstFallsBackOnTimeoutAndSkipsCooldown() = kotlinx.coroutines.runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        try {
            com.aurastream.app.data.GeminiApiKeyPool.resetForTesting(context)
            val sampleKey = "AQ.Ab8TimeoutTestKey_0123456789abcdef"
            val added = com.aurastream.app.data.GeminiApiKeyPool.addKeys(context, sampleKey, "AQ Test")
            val keyId = added.addedIds.single()
            val probedModels = mutableListOf<String>()

            // Both attempts time out -> tries lite first, falls back once, and sets NO cooldown
            com.aurastream.app.data.GeminiApiKeyPool.testHttpExecutorOverride = { _, model, isLiveTest ->
                assertTrue(isLiveTest)
                probedModels.add(model)
                com.aurastream.app.data.GeminiApiKeyPool.RestCallResult(
                    httpCode = 408,
                    responseText = "",
                    errorBody = "Live test timed out",
                    latencyMs = 200L
                )
            }
            val res = com.aurastream.app.data.GeminiApiKeyPool.testSingleKey(keyId)
            assertNotNull(res)
            assertEquals(listOf("gemini-3.5-flash-lite", "gemini-4-hydrogen"), probedModels)
            assertEquals(com.aurastream.app.data.ApiKeyHealthStatus.ERROR, res!!.status)
            assertEquals(0L, res.cooldownUntilMs)
            assertTrue(res.lastError.orEmpty().contains("Timed out", ignoreCase = true))
        } finally {
            com.aurastream.app.data.GeminiApiKeyPool.resetForTesting(context)
        }
    }

    @Test
    fun geminiApiKeyPool_filtersBearerPrefixesRedactsHeadersAndSkipsGroqHallucinations() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        try {
            com.aurastream.app.data.GeminiApiKeyPool.resetForTesting(context)

            // 1. Pasting "Authorization: Bearer <key>" should add key with zero spurious invalid tokens
            val sampleGroq = "gsk_test_bearer_cleaned_000012345"
            val addRes = com.aurastream.app.data.GeminiApiKeyPool.addKeys(
                context = context,
                rawInput = "Authorization: Bearer $sampleGroq",
                customLabel = "BearerTest"
            )
            assertEquals(1, addRes.addedCount)
            assertEquals(0, addRes.invalidFormatCount)

            // 2. Bearer secrets are redacted
            val redactedBearer = com.aurastream.app.data.GeminiApiKeyPool.redactSecrets(
                "401 error sending Bearer secretTokenValue_123456789"
            )
            assertFalse(redactedBearer.contains("secretTokenValue"))
            assertTrue(redactedBearer.contains("[REDACTED_KEY]"))

            // 3. Groq Whisper high no_speech_prob / hallucination boilerplate / high compression_ratio filtered out
            val whisperJson = """
                {
                  "language": "korean",
                  "segments": [
                    {"start": 0.2, "end": 1.8, "text": "Thank you for watching.", "no_speech_prob": 0.75},
                    {"start": 2.0, "end": 3.5, "text": "Subtitles by fans", "no_speech_prob": 0.90},
                    {"start": 3.6, "end": 5.0, "text": "haha haha haha haha haha", "no_speech_prob": 0.10, "compression_ratio": 3.4},
                    {"start": 5.2, "end": 7.6, "text": "Do not let go!", "no_speech_prob": 0.12, "compression_ratio": 1.2}
                  ]
                }
            """.trimIndent()
            val normalized = com.aurastream.app.data.GeminiApiKeyPool.normalizeGroqVerboseResponseToCueJson(whisperJson)
            val obj = org.json.JSONObject(normalized)
            val cues = obj.getJSONArray("cues")
            assertEquals("Only real dialogue segment must remain", 1, cues.length())
            assertEquals("Do not let go!", cues.getJSONObject(0).getString("text"))

            // 4. VoiceSubtitleEngine.formatUserFacingError distinguishes rate-limit exhaustion vs missing key in Public Edition
            com.aurastream.app.data.GeminiApiKeyPool.testEditionOverride = true
            val rateErr = com.aurastream.app.data.VoiceSubtitleEngine.formatUserFacingError(
                com.aurastream.app.data.ApiKeyPoolExhaustedException("Node #1: Rate limited 429 (cooldown 60s)")
            )
            assertTrue(rateErr.contains("429") || rateErr.contains("rate limit", ignoreCase = true))

            val deadErr = com.aurastream.app.data.VoiceSubtitleEngine.formatUserFacingError(
                com.aurastream.app.data.ApiKeyPoolExhaustedException("No active Gemini or Groq API keys available in pool.")
            )
            assertTrue(deadErr.contains("Public Edition", ignoreCase = true))
        } finally {
            com.aurastream.app.data.GeminiApiKeyPool.resetForTesting(context)
        }
    }

    @Test
    fun geminiApiKeyPool_supportsAqKeysCurlExtractionAndUnsupportedPrefixHints() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        try {
            com.aurastream.app.data.GeminiApiKeyPool.resetForTesting(context)

            // 1. Google AI Studio AQ. key format is detected as GEMINI and added cleanly
            val sampleAq = "AQ.Ab8RN6L_testKey_0123456789abcdefgh"
            assertEquals(
                com.aurastream.app.data.AiKeyProvider.GEMINI,
                com.aurastream.app.data.GeminiApiKeyPool.detectProviderFromKey(sampleAq)
            )
            val redactedAq = com.aurastream.app.data.GeminiApiKeyPool.redactSecrets("Error with $sampleAq in header")
            assertFalse(redactedAq.contains("Ab8RN6L_testKey"))
            assertTrue(redactedAq.contains("[REDACTED_KEY]"))

            // 2. Smart cURL/JSON/env extraction pulls AQ. and AIza keys out of pasted snippets
            val curlSnippet = """
                curl "https://generativelanguage.googleapis.com/v1beta/models/gemini-2.5-flash:generateContent" \
                  -H "x-goog-api-key: $sampleAq" \
                  -H "Content-Type: application/json"
            """.trimIndent()
            val curlRes = com.aurastream.app.data.GeminiApiKeyPool.addKeys(
                context = context,
                rawInput = curlSnippet,
                customLabel = "CurlAQ"
            )
            assertEquals(1, curlRes.addedCount)
            assertEquals(0, curlRes.invalidFormatCount)

            val envAq = "AQ.Cd9XYZ_secondKey_9876543210ijklmn"
            val aizaKey = "AIzaSyTestMixedPasteKey00001111222233"
            val jsonRes = com.aurastream.app.data.GeminiApiKeyPool.addKeys(
                context = context,
                rawInput = """{"GEMINI_API_KEY": "$envAq", "backup": "$aizaKey"}"""
            )
            assertEquals(2, jsonRes.addedCount)
            assertEquals(0, jsonRes.invalidFormatCount)

            // 3. Unsupported key prefixes produce targeted actionable guidance
            assertTrue(
                com.aurastream.app.data.GeminiApiKeyPool
                    .classifyUnsupportedKeyPrefix("sk-proj-1234567890abcdef")
                    .orEmpty()
                    .contains("OpenAI/Anthropic", ignoreCase = true)
            )
            assertTrue(
                com.aurastream.app.data.GeminiApiKeyPool
                    .classifyUnsupportedKeyPrefix("sk_1234567890abcdef1234")
                    .orEmpty()
                    .contains("ElevenLabs", ignoreCase = true)
            )
            assertTrue(
                com.aurastream.app.data.GeminiApiKeyPool
                    .classifyUnsupportedKeyPrefix("hf_abcdef1234567890")
                    .orEmpty()
                    .contains("HuggingFace", ignoreCase = true)
            )
            assertTrue(
                com.aurastream.app.data.GeminiApiKeyPool
                    .classifyUnsupportedKeyPrefix("ghp_abcdef1234567890")
                    .orEmpty()
                    .contains("GitHub", ignoreCase = true)
            )
            assertTrue(
                com.aurastream.app.data.GeminiApiKeyPool
                    .classifyUnsupportedKeyPrefix("github_pat_abcdef1234567890")
                    .orEmpty()
                    .contains("GitHub", ignoreCase = true)
            )
            assertNull(com.aurastream.app.data.GeminiApiKeyPool.classifyUnsupportedKeyPrefix(sampleAq))
        } finally {
            com.aurastream.app.data.GeminiApiKeyPool.resetForTesting(context)
        }
    }

    @Test
    fun appUpdaterWebsiteCdnConstantsAndEditionManifestRoutingAreSafe() {
        assertEquals("https://aurastream-app-store.pages.dev/release.json", AppUpdater.OFFICIAL_STORE_RELEASE_JSON_URL)
        assertEquals("https://aurastream-app-store.pages.dev/download-apk", AppUpdater.OFFICIAL_WEBSITE_APK_URL)

        val publicOnlyManifest = """
            {
              "tag_name": "v9.9.9",
              "channel": "public",
              "asset_name": "AuraStream_v9.9.9_public_ads_release.apk",
              "download_url": "https://aurastream-app-store.pages.dev/download-apk",
              "size": 9500000,
              "body": "Public release"
            }
        """.trimIndent()
        // Personal Edition must reject public-channel single-APK manifest
        assertNull(
            AppUpdater.parseLatestReleaseJson(
                jsonText = publicOnlyManifest,
                currentVersion = "0.1.208",
                isPublicEdition = false
            )
        )
        // Public Edition accepts it cleanly
        val publicParsed = AppUpdater.parseLatestReleaseJson(
            jsonText = publicOnlyManifest,
            currentVersion = "0.1.208",
            isPublicEdition = true
        )
        assertNotNull(publicParsed)
        assertEquals("https://aurastream-app-store.pages.dev/download-apk", publicParsed!!.downloadUrl)

        val multiAssetReleaseJson = """
            {
              "tag_name": "v9.9.9",
              "assets": [
                {
                  "name": "AuraStream_v9.9.9_personal_release.apk",
                  "browser_download_url": "https://pub-38d9a5a2924d4214bcf24d910f94b765.r2.dev/AuraStream_v9.9.9_personal_release.apk",
                  "size": 9400000
                },
                {
                  "name": "AuraStream_v9.9.9_public_ads_release.apk",
                  "browser_download_url": "https://aurastream-app-store.pages.dev/download-apk",
                  "size": 9500000
                }
              ]
            }
        """.trimIndent()
        val personalMulti = AppUpdater.parseLatestReleaseJson(
            jsonText = multiAssetReleaseJson,
            currentVersion = "0.1.208",
            isPublicEdition = false
        )
        assertNotNull(personalMulti)
        assertTrue(personalMulti!!.assetName.contains("personal"))
    }

    @Test
    fun ccStylePersistsLocallyAndSubtitlesWrapAt34CharsAndBridge220MsGaps() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val repo = AuraRepository(context, accountKey = "test_cc_style_user")
        try {
            repo.saveVaultState(
                repo.loadVaultState().copy(ccStyle = com.aurastream.app.data.CcStyle.HIGH_CONTRAST.name)
            )
            assertEquals(com.aurastream.app.data.CcStyle.HIGH_CONTRAST.name, repo.loadVaultState().ccStyle)

            val wrapped = com.aurastream.app.data.VoiceSubtitleEngine.balanceSubtitleLines(
                "Please tell me why you hid the contract from the board.",
                maxLineChars = 34
            )
            val lines = wrapped.lines()
            assertEquals(2, lines.size)
            assertTrue("Lines should stay balanced under ~34 chars: $lines", lines.all { it.length <= 36 })

            val cues = listOf(
                com.aurastream.app.data.SubtitleCue(startMs = 1000L, endMs = 2500L, text = "Wait for me outside."),
                com.aurastream.app.data.SubtitleCue(startMs = 2680L, endMs = 4200L, text = "I will not leave yet.")
            )
            val sanitized = com.aurastream.app.data.VoiceSubtitleEngine.sanitizeAndSortCues(cues)
            assertEquals(2, sanitized.size)
            // 180ms gap <= 220ms must be bridged cleanly to nextStart - 1
            assertEquals(2679L, sanitized[0].endMs)
        } finally {
            context.getSharedPreferences("aurastream_state_v3", Context.MODE_PRIVATE).edit().clear().commit()
        }
    }

    @Test
    fun ccHardeningAndBackupExcludedVaultMigrationWorkCleanly() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        // 1. CC fallback timestamp keys (start_ms/end_ms and start/end) + quote & double-hyphen cleanup + majority absolute offset
        val json = """
            {
              "detectedLanguage": "id",
              "cues": [
                {"start_ms": 43000, "end_ms": 44500, "text": "\"Opening line.\""},
                {"start": 45200, "end": 47000, "text": "- - Wait for me!"},
                {"start": 47200, "end": 48900, "text": "Wait for me."},
                {"startMs": 49500, "endMs": 51200, "text": "I am right here."}
              ]
            }
        """.trimIndent()
        val (lang, rawCues) = com.aurastream.app.data.VoiceSubtitleEngine.parseStructuredChunkJson(
            rawJson = json,
            chunkOffsetMs = 45_000L,
            chunkDurationMs = 20_000L
        )
        assertEquals("id", lang)
        val merged = com.aurastream.app.data.VoiceSubtitleEngine.sanitizeAndSortCues(rawCues)
        // Cue 0 had 43000 relative to offset 45000 -> clamped cleanly near chunk start; 3/4 matched absolute window
        assertEquals("Opening line.", merged.first().text)
        assertEquals(45_000L, merged.first().startMs)
        // Punctuation-echoed "Wait for me." must dedupe against "- Wait for me!" only if identical after trim;
        // verify double-hyphen collapsed cleanly.
        assertTrue(merged.any { it.text == "- Wait for me!" })
        assertTrue(merged.any { it.text == "I am right here." })

        // 2. Punctuation-only boundary echo dedup
        val echoDedup = com.aurastream.app.data.VoiceSubtitleEngine.sanitizeAndSortCues(
            listOf(
                com.aurastream.app.data.SubtitleCue(1000L, 2500L, "Stop right there!"),
                com.aurastream.app.data.SubtitleCue(3000L, 4200L, "stop right there.")
            )
        )
        assertEquals(1, echoDedup.size)

        // 3. DramaTranslator.trimMemoryCache executes cleanly
        com.aurastream.app.data.DramaTranslator.trimMemoryCache(0)

        // 4. Legacy per-account key vault migrates into backup-excluded aurastream_ai_keys_vault prefs
        val accountKey = "test_vault_mig_user"
        val oldPrefsName = "aurastream_ai_keys_vault_$accountKey"
        val excludedPrefsName = "aurastream_ai_keys_vault"
        val sampleVaultJson = """{"routingMode":"AUTO","records":[]}"""
        try {
            com.aurastream.app.data.GeminiApiKeyPool.resetForTesting(context)
            context.getSharedPreferences(oldPrefsName, Context.MODE_PRIVATE)
                .edit().putString("vault_json_v1", sampleVaultJson).commit()
            com.aurastream.app.data.GeminiApiKeyPool.setActiveAccount(context, accountKey)
            val migrated = context.getSharedPreferences(excludedPrefsName, Context.MODE_PRIVATE)
                .getString("vault_json_v1_$accountKey", null)
            assertEquals(sampleVaultJson, migrated)
            val oldCleared = context.getSharedPreferences(oldPrefsName, Context.MODE_PRIVATE)
                .getString("vault_json_v1", null)
            assertNull(oldCleared)
        } finally {
            context.getSharedPreferences(oldPrefsName, Context.MODE_PRIVATE).edit().clear().commit()
            context.getSharedPreferences(excludedPrefsName, Context.MODE_PRIVATE).edit().clear().commit()
            com.aurastream.app.data.GeminiApiKeyPool.resetForTesting(context)
        }
    }

    @Test
    fun englishOnlyCcFilterAndStartupWarmupResetWorkCleanly() {
        // Pure Chinese / Japanese / Korean lines must be dropped completely
        assertEquals("", com.aurastream.app.data.VoiceSubtitleEngine.stripOrDropForeignScript("你好世界"))
        assertEquals("", com.aurastream.app.data.VoiceSubtitleEngine.stripOrDropForeignScript("わかりました"))
        assertEquals("", com.aurastream.app.data.VoiceSubtitleEngine.stripOrDropForeignScript("안녕하세요"))

        // Mixed lines must strip leaked foreign-script tokens and tidy stray punctuation
        assertEquals("Wait!", com.aurastream.app.data.VoiceSubtitleEngine.stripOrDropForeignScript("Wait, 哥哥!"))
        assertEquals("Okay", com.aurastream.app.data.VoiceSubtitleEngine.stripOrDropForeignScript("Okay, はい"))
        assertEquals("We need to leave now.", com.aurastream.app.data.VoiceSubtitleEngine.stripOrDropForeignScript("We need to leave now."))

        // Groq verbose response with leaked CJK/Japanese segments must drop pure foreign lines and clean mixed ones
        val groqJson = """
            {
              "language": "chinese",
              "segments": [
                {"start": 0.0, "end": 1.8, "text": "不要走", "no_speech_prob": 0.1},
                {"start": 2.0, "end": 4.2, "text": "Wait, 哥哥!", "no_speech_prob": 0.1},
                {"start": 4.5, "end": 6.0, "text": "I promise I will return.", "no_speech_prob": 0.1}
              ]
            }
        """.trimIndent()
        val normalized = org.json.JSONObject(
            com.aurastream.app.data.GeminiApiKeyPool.normalizeGroqVerboseResponseToCueJson(groqJson)
        )
        val cues = normalized.getJSONArray("cues")
        assertEquals(2, cues.length())
        assertEquals("Wait!", cues.getJSONObject(0).getString("text"))
        assertEquals("I promise I will return.", cues.getJSONObject(1).getString("text"))

        // Groq fallback response without segments must also drop pure foreign script
        val groqFallback = org.json.JSONObject(
            com.aurastream.app.data.GeminiApiKeyPool.normalizeGroqVerboseResponseToCueJson(
                """{"language":"japanese","text":"わかりました"}"""
            )
        )
        assertEquals(0, groqFallback.getJSONArray("cues").length())

        // StartupWarmupManager reset and connectivity/loopback guard checks
        assertFalse(com.aurastream.app.data.StartupWarmupManager.canStartWarmup(isLoopback = true, isConnected = true))
        assertFalse(com.aurastream.app.data.StartupWarmupManager.canStartWarmup(isLoopback = false, isConnected = false))
        assertTrue(com.aurastream.app.data.StartupWarmupManager.canStartWarmup(isLoopback = false, isConnected = true))
        com.aurastream.app.data.StartupWarmupManager.resetForTesting()

        // Two-speaker dialogue turns must NOT bypass foreign-script filtering
        assertEquals(
            "Wait!",
            com.aurastream.app.data.VoiceSubtitleEngine.cleanCueText("- Wait, 哥哥!\n- 不要走!")
        )
        assertEquals(
            "",
            com.aurastream.app.data.VoiceSubtitleEngine.cleanCueText("- 不要走!\n- わかりました!")
        )
        assertEquals(
            "- Wait!\n- Fine?",
            com.aurastream.app.data.VoiceSubtitleEngine.cleanCueText("- Wait，哥哥！\n- 「Fine？」")
        )

        // Fullwidth CJK punctuation, halfwidth Katakana, and Bopomofo must be normalized/dropped
        assertEquals(
            "Are you ready?",
            com.aurastream.app.data.VoiceSubtitleEngine.stripOrDropForeignScript("「Are you ready？」")
        )
        assertEquals("", com.aurastream.app.data.VoiceSubtitleEngine.stripOrDropForeignScript("ｱｲｳｴｵ"))
        assertEquals("", com.aurastream.app.data.VoiceSubtitleEngine.stripOrDropForeignScript("ㄅㄆㄇ"))

        // Short mixed English cues with a foreign name/honorific must keep their English text
        assertEquals("No!", com.aurastream.app.data.VoiceSubtitleEngine.stripOrDropForeignScript("No, 哥哥!"))
        assertEquals("Stop!", com.aurastream.app.data.VoiceSubtitleEngine.stripOrDropForeignScript("Stop, 林总!"))

        // Normal clip-relative Chunk 1 cues with mostly second-half dialogue must NOT falsely shift back by 15s
        val clipRelativeChunk1 = """
            {
              "detectedLanguage": "Mandarin Chinese",
              "cues": [
                {"startMs": 2000, "endMs": 4000, "text": "Listen to me."},
                {"startMs": 5000, "endMs": 7000, "text": "I know the truth."},
                {"startMs": 16000, "endMs": 18000, "text": "Show me the proof."},
                {"startMs": 19000, "endMs": 21000, "text": "It is right here."},
                {"startMs": 22000, "endMs": 24000, "text": "Do not open it."},
                {"startMs": 25000, "endMs": 27000, "text": "Too late now."}
              ]
            }
        """.trimIndent()
        val (_, chunk1Cues) = com.aurastream.app.data.VoiceSubtitleEngine.parseStructuredChunkJson(
            rawJson = clipRelativeChunk1,
            chunkOffsetMs = 15_000L,
            chunkDurationMs = 30_000L
        )
        assertEquals(6, chunk1Cues.size)
        assertEquals(17_000L, chunk1Cues[0].startMs)
        assertEquals(20_000L, chunk1Cues[1].startMs)
        assertEquals(31_000L, chunk1Cues[2].startMs)
        assertEquals(40_000L, chunk1Cues[5].startMs)
    }

    @Test
    fun mergeFromAccountAndSafeSubtitleWriteWorkCleanly() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val prefs = context.getSharedPreferences("merge_test_${System.nanoTime()}", Context.MODE_PRIVATE)
        val guestRepo = AuraRepository(context = null, prefs = prefs, accountKey = "guest_src")
        val googleRepo = AuraRepository(context = null, prefs = prefs, accountKey = "google_dst")

        guestRepo.saveVaultState(
            com.aurastream.app.data.PersistedVaultState(
                pendingDownloads = listOf(
                    com.aurastream.app.data.PendingDownloadTask(
                        videoId = 501,
                        epNum = 2,
                        title = "Test Drama",
                        cover = "",
                        qualityName = "AUTO"
                    ),
                    com.aurastream.app.data.PendingDownloadTask(
                        videoId = 502,
                        epNum = 1,
                        title = "Dup Drama",
                        cover = "",
                        qualityName = "AUTO"
                    )
                ),
                ccEnabled = true,
                ccStyle = com.aurastream.app.data.CcStyle.HIGH_CONTRAST.name,
                ccTextSize = com.aurastream.app.data.CcTextSize.LARGE.name,
                ccPosX = 0.25f,
                ccPosY = 0.72f
            )
        )
        googleRepo.saveVaultState(
            com.aurastream.app.data.PersistedVaultState(
                pendingDownloads = listOf(
                    com.aurastream.app.data.PendingDownloadTask(
                        videoId = 502,
                        epNum = 1,
                        title = "Dup Drama",
                        cover = "",
                        qualityName = "AUTO"
                    )
                )
            )
        )

        val merged = googleRepo.mergeFromAccount("guest_src")
        assertNotNull(merged)
        assertEquals(2, merged!!.pendingDownloads.size)
        assertTrue(merged.ccEnabled)
        assertEquals(com.aurastream.app.data.CcStyle.HIGH_CONTRAST.name, merged.ccStyle)
        assertEquals(com.aurastream.app.data.CcTextSize.LARGE.name, merged.ccTextSize)
        assertEquals(0.25f, merged.ccPosX, 0.001f)
        assertEquals(0.72f, merged.ccPosY, 0.001f)

        // Bare relative File with null parent must safely return false instead of writing to cwd
        assertFalse(
            com.aurastream.app.data.VoiceSubtitleEngine.saveSubtitlesToFile(
                file = File("relative_orphan.vtt"),
                detectedLanguage = "Chinese",
                cues = listOf(com.aurastream.app.data.SubtitleCue(0L, 1500L, "Hello there."))
            )
        )
    }

    @Test
    fun ccStyleSyncsInCloudSettingsAndSanitizesUnknownValues() {
        val rawValid = com.aurastream.app.data.CloudUserSettings(
            uid = "u_123",
            ccStyle = com.aurastream.app.data.CcStyle.HIGH_CONTRAST.name
        )
        val sanitizedValid = com.aurastream.app.data.CloudUserSyncRepository.sanitizeSettings("u_123", rawValid)
        assertEquals("HIGH_CONTRAST", sanitizedValid.ccStyle)
        assertEquals("HIGH_CONTRAST", com.aurastream.app.data.CloudUserSyncRepository.toCreateSettingsMap(sanitizedValid)["ccStyle"])
        assertEquals("HIGH_CONTRAST", com.aurastream.app.data.CloudUserSyncRepository.toUpdateSettingsMap(sanitizedValid)["ccStyle"])

        val rawInvalid = com.aurastream.app.data.CloudUserSettings(uid = "u_123", ccStyle = "INVALID_STYLE")
        val sanitizedInvalid = com.aurastream.app.data.CloudUserSyncRepository.sanitizeSettings("u_123", rawInvalid)
        assertEquals("STUDIO", sanitizedInvalid.ccStyle)
    }

    @Test
    fun appUpdaterParsesAndVerifiesApkSha256Digest() {
        val tempFile = File.createTempFile("aurastream_sha_test", ".bin")
        try {
            tempFile.writeText("AuraStream SHA256 payload check", Charsets.UTF_8)
            val actualHash = com.aurastream.app.data.AppUpdater.computeFileSha256(tempFile)
            assertNotNull(actualHash)
            assertEquals(64, actualHash!!.length)
            assertTrue(com.aurastream.app.data.AppUpdater.verifyApkSha256(tempFile, actualHash))
            assertTrue(com.aurastream.app.data.AppUpdater.verifyApkSha256(tempFile, "sha256:${actualHash.uppercase()}"))
            assertTrue(com.aurastream.app.data.AppUpdater.verifyApkSha256(tempFile, ""))
            assertFalse(com.aurastream.app.data.AppUpdater.verifyApkSha256(tempFile, "0".repeat(64)))

            val releaseJson = """
                {
                  "tag_name": "v9.9.9",
                  "assets": [
                    {
                      "name": "AuraStream_v9.9.9_personal_release.apk",
                      "browser_download_url": "https://example.com/AuraStream_v9.9.9_personal_release.apk",
                      "size": 1234567,
                      "digest": "sha256:${actualHash.uppercase()}"
                    }
                  ]
                }
            """.trimIndent()
            val parsed = com.aurastream.app.data.AppUpdater.parseLatestReleaseJson(
                jsonText = releaseJson,
                currentVersion = "0.1.219",
                isPublicEdition = false
            )
            assertNotNull(parsed)
            assertEquals(actualHash, parsed!!.sha256)

            val r2Manifest = """
                {
                  "version": "9.9.9",
                  "channel": "public",
                  "filename": "AuraStream_v9.9.9_public_ads_release.apk",
                  "download_url": "https://example.com/public.apk",
                  "sha256_public": "$actualHash"
                }
            """.trimIndent()
            val parsedPublic = com.aurastream.app.data.AppUpdater.parseLatestReleaseJson(
                jsonText = r2Manifest,
                currentVersion = "0.1.219",
                isPublicEdition = true
            )
            assertNotNull(parsedPublic)
            assertEquals(actualHash, parsedPublic!!.sha256)
        } finally {
            tempFile.delete()
        }
    }

    @Test
    fun downloadHttpClientUsesIsolatedConnectionPoolAndDedicatedDispatcher() {
        val base = com.aurastream.app.data.AuraApiClient.buildHttpClient()
        val download = com.aurastream.app.data.AuraApiClient.downloadHttpClient()
        assertTrue(base.connectionPool !== download.connectionPool)
        assertTrue(base.dispatcher !== download.dispatcher)
    }

    @Test
    fun subtitleTrackExposesMissingChunkIndicesDefaultEmpty() {
        val track = com.aurastream.app.data.EpisodeSubtitleTrack(videoId = 42, epNum = 1)
        assertTrue(track.missingChunkIndices.isEmpty())
        assertTrue(com.aurastream.app.data.VoiceSubtitleEngine.getPartialCheckpointMissingChunks(42, 1).isEmpty())
    }

    @Test
    fun runSuspendCatching_rethrowsCancellationAndWrapsStandardFailures() {
        runBlocking {
            val ok = com.aurastream.app.data.runSuspendCatching { 42 }
            assertTrue(ok.isSuccess)
            assertEquals(42, ok.getOrNull())

            val err = com.aurastream.app.data.runSuspendCatching {
                throw IllegalStateException("network boom")
            }
            assertTrue(err.isFailure)
            assertEquals("network boom", err.exceptionOrNull()?.message)

            var caughtCancellation = false
            try {
                com.aurastream.app.data.runSuspendCatching {
                    throw CancellationException("caller cancelled")
                }
            } catch (ce: CancellationException) {
                caughtCancellation = ce.message == "caller cancelled"
            }
            assertTrue("runSuspendCatching must rethrow CancellationException", caughtCancellation)
        }
    }

    @Test
    fun appLockManagerLoadConfig_clampsFutureLockoutOnBackwardClockJump() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val prefs = context.getSharedPreferences("applock_clock_jump_${System.nanoTime()}", Context.MODE_PRIVATE)
        val manager = AppLockManager(context = context, prefs = prefs)

        // Simulate a 4-hour future lockout caused by a backward system clock jump
        val nowBefore = System.currentTimeMillis()
        val farFuture = nowBefore + 4 * 60 * 60 * 1000L
        prefs.edit().putLong("lockout_until_ms", farFuture).commit()

        val config = manager.loadConfig()
        val nowAfter = System.currentTimeMillis()
        assertTrue("Active lockout must remain non-zero", config.lockoutUntilMs > 0L)
        assertTrue(
            "Lockout must be clamped to at most COOLDOWN_DURATION_MS (30s) in the future",
            config.lockoutUntilMs <= nowAfter + 30_000L + 500L
        )
        assertEquals(
            "Clamped lockout should be persisted back to preferences",
            config.lockoutUntilMs,
            prefs.getLong("lockout_until_ms", 0L)
        )

        // Expired lockout should self-heal to 0L
        prefs.edit().putLong("lockout_until_ms", nowBefore - 5_000L).commit()
        val healed = manager.loadConfig()
        assertEquals(0L, healed.lockoutUntilMs)
        assertEquals(0L, prefs.getLong("lockout_until_ms", -1L))
    }

    @Test
    fun auraRepositoryMergeFromAccount_supportsLegacyDefaultAccountKey() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val prefs = context.getSharedPreferences("merge_default_test_${System.nanoTime()}", Context.MODE_PRIVATE)
        val legacyDefaultRepo = AuraRepository(context = null, prefs = prefs, accountKey = "default")
        val googleRepo = AuraRepository(context = null, prefs = prefs, accountKey = "google_uid_default_merge")

        legacyDefaultRepo.saveVaultState(
            com.aurastream.app.data.PersistedVaultState(
                favs = setOf(101, 202),
                likes = setOf(303),
                watchLater = setOf(404)
            )
        )
        googleRepo.saveVaultState(
            com.aurastream.app.data.PersistedVaultState(
                favs = setOf(202, 505)
            )
        )

        val merged = googleRepo.mergeFromAccount("default")
        assertNotNull("Merging from legacy default account key must succeed", merged)
        assertTrue(merged!!.favs.containsAll(listOf(101, 202, 505)))
        assertTrue(merged.likes.contains(303))
        assertTrue(merged.watchLater.contains(404))
    }

    @Test
    fun voiceSubtitleEngineForceRegenerate_cancelsPriorInFlightGeneration() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val testVideoId = 987654
        val testEpNum = 1
        val firstStarted = kotlinx.coroutines.CompletableDeferred<Unit>()
        val firstWasCancelled = java.util.concurrent.atomic.AtomicBoolean(false)
        val callCount = java.util.concurrent.atomic.AtomicInteger(0)

        com.aurastream.app.data.VoiceSubtitleEngine.testAudioChunksOverride = {
            listOf(
                com.aurastream.app.data.ExtractedAudioChunk(
                    index = 0,
                    totalChunks = 1,
                    offsetMs = 0L,
                    durationMs = 5_000L,
                    mimeType = "audio/mp4",
                    bytes = ByteArray(1024) { 1 }
                )
            )
        }
        com.aurastream.app.data.VoiceSubtitleEngine.testChunkTranscriberOverride = { _ ->
            val attempt = callCount.incrementAndGet()
            if (attempt == 1) {
                firstStarted.complete(Unit)
                try {
                    kotlinx.coroutines.delay(30_000L)
                } catch (ce: CancellationException) {
                    firstWasCancelled.set(true)
                    throw ce
                }
                "Chinese" to listOf(com.aurastream.app.data.SubtitleCue(0L, 1_500L, "Stale run"))
            } else {
                "Chinese" to listOf(com.aurastream.app.data.SubtitleCue(0L, 1_500L, "Fresh forced run"))
            }
        }

        try {
            runBlocking {
                val firstJob = async {
                    com.aurastream.app.data.VoiceSubtitleEngine.generateEpisodeSubtitles(
                        context = context,
                        videoId = testVideoId,
                        epNum = testEpNum,
                        mediaUrl = "https://example.invalid/ep1.m3u8"
                    )
                }
                firstStarted.await()

                val forcedResult = com.aurastream.app.data.VoiceSubtitleEngine.generateEpisodeSubtitles(
                    context = context,
                    videoId = testVideoId,
                    epNum = testEpNum,
                    mediaUrl = "https://example.invalid/ep1.m3u8",
                    forceRegenerate = true
                )

                var firstThrewCancellation = false
                try {
                    firstJob.await()
                } catch (_: CancellationException) {
                    firstThrewCancellation = true
                }

                assertTrue("Prior in-flight subtitle job must be cancelled on forceRegenerate", firstThrewCancellation)
                assertTrue("Prior transcriber coroutine must observe cancellation", firstWasCancelled.get())
                assertEquals("Fresh forced run", forcedResult.cues.firstOrNull()?.text)
            }
        } finally {
            com.aurastream.app.data.VoiceSubtitleEngine.testAudioChunksOverride = null
            com.aurastream.app.data.VoiceSubtitleEngine.testChunkTranscriberOverride = null
            com.aurastream.app.data.VoiceSubtitleEngine.onlineSubtitleFile(context, testVideoId, testEpNum).delete()
        }
    }

    @Test
    fun appLockManager_verifiesLegacySha256PinAndSilentlyUpgradesToPbkdf2() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val prefs = context.getSharedPreferences("app_lock_legacy_upgrade_${System.nanoTime()}", Context.MODE_PRIVATE)
        val lockManager = AppLockManager(context = null, prefs = prefs)

        assertTrue(lockManager.setCustomPin("2580"))
        val saltHex = prefs.getString("pin_salt", "").orEmpty()
        val pbkdf2Hex = prefs.getString("pin_hash", "").orEmpty()
        assertTrue(saltHex.isNotBlank())
        assertTrue(pbkdf2Hex.isNotBlank())

        val saltBytes = ByteArray(saltHex.length / 2) { i ->
            saltHex.substring(i * 2, i * 2 + 2).toInt(16).toByte()
        }
        val legacyHex = lockManager.hashPinLegacySha256("2580", saltBytes)
            .joinToString("") { "%02x".format(java.util.Locale.US, it) }
        assertFalse("PBKDF2 hash must differ from legacy single-round SHA-256", pbkdf2Hex == legacyHex)

        // Simulate a PIN hash stored on an older build using legacy SHA-256
        prefs.edit().putString("pin_hash", legacyHex).commit()

        val now = 1_700_000_000_000L
        assertEquals(PinVerifyResult.WrongPin(4), lockManager.verifyPin("0000", nowMs = now))
        assertEquals("Wrong PIN must not modify stored hash", legacyHex, prefs.getString("pin_hash", ""))

        assertEquals(PinVerifyResult.Success, lockManager.verifyPin("2580", nowMs = now + 100L))
        assertEquals(
            "Matching legacy SHA-256 PIN must silently upgrade stored pin_hash to PBKDF2",
            pbkdf2Hex,
            prefs.getString("pin_hash", "")
        )
        assertEquals(PinVerifyResult.Success, lockManager.verifyPin("2580", nowMs = now + 200L))
    }

    @androidx.annotation.OptIn(UnstableApi::class)
    @Test
    fun auraOkHttpDataSource_ignoresMalformedOptionalRequestHeadersWithoutCrashing() {
        val payload = "AuraStreamOK".toByteArray(Charsets.UTF_8)
        val mockClient = OkHttpClient.Builder()
            .addInterceptor { chain ->
                okhttp3.Response.Builder()
                    .request(chain.request())
                    .protocol(okhttp3.Protocol.HTTP_1_1)
                    .code(200)
                    .message("OK")
                    .body(payload.toResponseBody("application/octet-stream".toMediaType()))
                    .build()
            }
            .build()

        val ds = AuraOkHttpDataSource.Factory(mockClient)
            .setUserAgent("AuraStream\nInvalidUA")
            .createDataSource()
        val spec = androidx.media3.datasource.DataSpec.Builder()
            .setUri(android.net.Uri.parse("https://cdn.example.com/ep2.mp4"))
            .setHttpRequestHeaders(
                mapOf(
                    "X-Valid-Header" to "ok",
                    "X-Bad-Header" to "line1\r\nInjected: yes",
                    "Bad\nName" to "value"
                )
            )
            .build()
        try {
            val length = ds.open(spec)
            assertEquals(payload.size.toLong(), length)
            val out = ByteArray(payload.size)
            val read = ds.read(out, 0, out.size)
            assertEquals(payload.size, read)
            assertTrue(payload.contentEquals(out))
        } finally {
            ds.close()
        }
    }

    @Test
    fun voiceSubtitleEngine_splitsLongMultiSentenceCuesIntoReadablePacedBeats() {
        val denseCue = com.aurastream.app.data.SubtitleCue(
            startMs = 1_000L,
            endMs = 7_500L,
            text = "I told you never to come back here again. You lied to everyone in this family, and now it is way too late to apologize."
        )
        val paced = com.aurastream.app.data.VoiceSubtitleEngine.sanitizeAndSortCues(listOf(denseCue))
        assertTrue("Dense multi-sentence cue must split into >= 3 sequential beats, got ${paced.size}", paced.size >= 3)
        for (i in paced.indices) {
            val cue = paced[i]
            val singleLen = cue.text.replace('\n', ' ').trim().length
            assertTrue("Each beat must stay concise (<= 56 chars), got $singleLen: '${cue.text}'", singleLen <= 56)
            assertTrue("Each beat must be at most 2 lines, got ${cue.text.lines().size}", cue.text.lines().size <= 2)
            assertTrue("Each beat must have readable duration >= 1000ms, got ${cue.endMs - cue.startMs}", cue.endMs - cue.startMs >= 1_000L)
            if (i > 0) {
                assertTrue("Sequential beats must never overlap", cue.startMs > paced[i - 1].endMs)
            }
        }
        assertEquals(1_000L, paced.first().startMs)
    }

    @Test
    fun voiceSubtitleEngine_extendsShortCuesAndBorrowsSlackFromGenerousFollower() {
        // Cue 0 is rushed (500ms) followed immediately by Cue 1 with generous 4500ms window for a short phrase
        val cues = listOf(
            com.aurastream.app.data.SubtitleCue(1_000L, 1_500L, "Wait, do not sign that!"),
            com.aurastream.app.data.SubtitleCue(1_505L, 6_005L, "Why not?"),
            com.aurastream.app.data.SubtitleCue(10_000L, 10_600L, "Because he forged every single page.")
        )
        val paced = com.aurastream.app.data.VoiceSubtitleEngine.sanitizeAndSortCues(cues)
        assertEquals(3, paced.size)
        assertTrue(
            "Rushed cue 0 should borrow slack from generous cue 1 (> 500ms), got ${paced[0].endMs - paced[0].startMs}",
            paced[0].endMs - paced[0].startMs >= 800L
        )
        assertTrue("Non-overlapping boundary preserved", paced[1].startMs > paced[0].endMs)
        // Cue 2 followed by silence should extend to comfortable ~16 CPS reading floor (>= 2400ms for 36 chars)
        assertTrue(
            "Cue followed by silence must extend to comfortable reading duration, got ${paced[2].endMs - paced[2].startMs}",
            paced[2].endMs - paced[2].startMs >= 2_400L
        )
    }

    @Test
    fun voiceSubtitleEngine_parseWebVttRetroactivelySplitsPreviouslyCachedDenseCues() {
        val denseVtt = """
            WEBVTT
            NOTE Language: Mandarin

            1
            00:00:01.000 --> 00:00:05.500
            Tell me right now why you hid the truth from me. I waited three whole years for your answer!
        """.trimIndent()
        val (lang, cues) = com.aurastream.app.data.VoiceSubtitleEngine.parseWebVtt(denseVtt)
        assertEquals("Mandarin", lang)
        assertTrue("Cached dense VTT cue must retroactively split into >= 2 beats", cues.size >= 2)
        assertTrue("All parsed beats must be <= 2 lines", cues.all { it.text.lines().size <= 2 })
    }

    @Test
    fun subtitleCue_preservesExactMillisecondPrecisionAcrossLongEpisodes() {
        val trickyTimestamps = listOf(
            2_679L to 4_123L,
            600_001L to 602_345L,
            3_599_999L to 3_602_001L
        )
        for ((startMs, endMs) in trickyTimestamps) {
            val cue = com.aurastream.app.data.SubtitleCue(startMs = startMs, endMs = endMs, text = "Exact cue.")
            assertEquals("startMs must round-trip without Float truncation", startMs, cue.startMs)
            assertEquals("endMs must round-trip without Float truncation", endMs, cue.endMs)
        }
        val floatCompatCue = com.aurastream.app.data.SubtitleCue(startSec = 1.5f, endSec = 3.25f, text = "Float compat")
        assertEquals(1_500L, floatCompatCue.startMs)
        assertEquals(3_250L, floatCompatCue.endMs)
    }

    @Test
    fun auraAdsManager_reopenSponsorOfferFromGatePreservesRemainingSecondsAndClearsLaunchState() {
        com.aurastream.app.data.AuraAdsManager.resetForTesting()
        try {
            com.aurastream.app.data.AuraAdsManager.testAdsEnabledOverride = true
            com.aurastream.app.data.AuraAdsManager.testNetworkConnectedOverride = true
            com.aurastream.app.data.AuraAdsManager.testExternalBrowserLauncherOverride = { true }

            val gate = com.aurastream.app.data.AuraAdsManager.activateForcedAdGate(
                trigger = com.aurastream.app.data.ForcedAdTrigger.EPISODE_TRANSITION,
                smartlinkUrl = com.aurastream.app.data.AuraAdsManager.DEFAULT_ADSTERRA_SMARTLINK_URL,
                totalSeconds = 5,
                nowMs = 10_000L
            )
            assertNotNull(gate)
            // Tick down from 5s -> 2s remaining
            repeat(3) {
                assertFalse(com.aurastream.app.data.AuraAdsManager.tickForcedAdBreak(gate!!.sessionId))
            }
            assertEquals(2, com.aurastream.app.data.AuraAdsManager.forcedAdBreakFlow.value?.remainingSeconds)

            // Reopen sponsor offer from gate at t=13_000ms
            assertTrue(com.aurastream.app.data.AuraAdsManager.reopenSponsorOfferFromGate(context = null, nowMs = 13_000L))
            assertTrue(com.aurastream.app.data.AuraAdsManager.isExternalAdLaunchActiveAt(13_500L))

            // User closes Custom Tab early after 1s (activity == null simulates TAB_HIDDEN)
            com.aurastream.app.data.AuraAdsManager.onHostActivityResumed(activity = null, nowMs = 14_000L)
            val resumedGate = com.aurastream.app.data.AuraAdsManager.forcedAdBreakFlow.value
            assertNotNull(resumedGate)
            assertTrue(
                "Reopening sponsor offer must never reset countdown above prior 2s remaining, got ${resumedGate?.remainingSeconds}",
                (resumedGate?.remainingSeconds ?: 99) <= 2
            )
            assertFalse(
                "Consuming pending external ad session must clear externalAdLaunchStartedAtMs",
                com.aurastream.app.data.AuraAdsManager.isExternalAdLaunchActiveAt(14_100L)
            )

            // Returning after >= 2s unlocks cleanly
            assertTrue(com.aurastream.app.data.AuraAdsManager.reopenSponsorOfferFromGate(context = null, nowMs = 20_000L))
            com.aurastream.app.data.AuraAdsManager.onHostActivityResumed(activity = null, nowMs = 22_100L)
            assertNull("Spending full preserved remaining seconds must clear the forced ad gate", com.aurastream.app.data.AuraAdsManager.forcedAdBreakFlow.value)
        } finally {
            com.aurastream.app.data.AuraAdsManager.resetForTesting()
        }
    }

    @Test
    fun cloudUserSyncRepository_sanitizeSettingsGuardsNaNAndInvalidEnums() {
        val corrupted = com.aurastream.app.data.CloudUserSettings(
            uid = "wrong",
            playbackSpeed = Double.NaN,
            ccPosX = Double.POSITIVE_INFINITY,
            ccPosY = Double.NaN,
            streamQualityMode = "INVALID_Q",
            downloadQuality = "",
            themePreference = "NEON_LEGACY",
            accentColor = "UNKNOWN_COLOR",
            videoScaleMode = "STRETCHED_OLD"
        )
        val clean = com.aurastream.app.data.CloudUserSyncRepository.sanitizeSettings("uid_123", corrupted)
        assertEquals("uid_123", clean.uid)
        assertEquals(1.0, clean.playbackSpeed, 0.0001)
        assertTrue(clean.ccPosX.isFinite() && clean.ccPosX in 0.06..0.94)
        assertTrue(clean.ccPosY.isFinite() && clean.ccPosY in 0.08..0.92)
        assertEquals(com.aurastream.app.data.StreamQualityMode.AUTO.name, clean.streamQualityMode)
        assertEquals(com.aurastream.app.data.DownloadQuality.AUTO.name, clean.downloadQuality)
        assertEquals(com.aurastream.app.data.ThemePreference.LIGHT.name, clean.themePreference)
        assertEquals(com.aurastream.app.data.AccentColor.BLUE.name, clean.accentColor)
        assertEquals(com.aurastream.app.data.VideoScaleMode.SHORTS.name, clean.videoScaleMode)
    }

    @Test
    fun auraApiClient_parsePlaybackJsonPreservesDoublePrecisionSubtitles() {
        val json = """
            {
              "playback": {
                "ep_num": 1,
                "duration": 720,
                "title": "Precision Test",
                "streams": { "main": "https://cdn.example.com/ep1.m3u8" },
                "subtitles": [
                  { "startMs": 600001, "endMs": 602345, "text": "Meet me at dawn." }
                ]
              }
            }
        """.trimIndent()
        val info = com.aurastream.app.data.AuraApiClient.parsePlaybackJson(9701, 1, json)
        assertNotNull(info)
        assertEquals(1, info!!.subtitles.size)
        assertEquals(600_001L, info.subtitles[0].startMs)
        assertEquals(602_345L, info.subtitles[0].endMs)
    }

    @Test
    fun voiceSubtitleEngine_normalizesEpisodeAbsoluteSecondsOnLaterChunks() {
        val json = """
            {
              "detectedLanguage": "Mandarin Chinese",
              "cues": [
                {"startMs": 46.5, "endMs": 49.2, "text": "Stay right where you are."},
                {"startMs": 50.0, "endMs": 52.8, "text": "Do not move another step."}
              ]
            }
        """.trimIndent()
        val (lang, cues) = com.aurastream.app.data.VoiceSubtitleEngine.parseStructuredChunkJson(
            rawJson = json,
            chunkOffsetMs = 45_000L,
            chunkDurationMs = 30_000L
        )
        assertEquals("Mandarin Chinese", lang)
        assertEquals(2, cues.size)
        assertEquals(46_500L, cues[0].startMs)
        assertEquals(49_200L, cues[0].endMs)
        assertEquals(50_000L, cues[1].startMs)
        assertEquals(52_800L, cues[1].endMs)
    }

    @Test
    fun voiceSubtitleEngine_splitBeatsStayWithinSpokenSpanWithoutCrushingFinalBeat() {
        val cues = listOf(
            com.aurastream.app.data.SubtitleCue(
                startMs = 1_000L,
                endMs = 3_200L,
                text = "You hid the will from grandfather. Now give me the keys right now!"
            ),
            com.aurastream.app.data.SubtitleCue(
                startMs = 3_250L,
                endMs = 5_500L,
                text = "Never, over my dead body."
            )
        )
        val paced = com.aurastream.app.data.VoiceSubtitleEngine.sanitizeAndSortCues(cues)
        assertTrue("Dense 2-sentence cue + follower must produce >= 3 cues, got ${paced.size}", paced.size >= 3)
        for (i in 1 until paced.size) {
            assertTrue(
                "Cues must remain strictly sequential and non-overlapping at index $i",
                paced[i].startMs > paced[i - 1].endMs
            )
        }
        val finalSplitBeat = paced[paced.size - 2]
        val finalSplitDuration = finalSplitBeat.endMs - finalSplitBeat.startMs
        assertTrue(
            "Final split beat must not be crushed against the next speaker (>= 500ms), got ${finalSplitDuration}ms",
            finalSplitDuration >= 500L
        )
        assertTrue(
            "Final split beat must end before the next speaker starts at 3250ms, got ${finalSplitBeat.endMs}",
            finalSplitBeat.endMs < paced.last().startMs
        )
    }

    @Test
    fun episodeAudioExtractor_trimToFirstAdtsSyncRejectsFalseSyncBytesAndAlignsChainedFrames() {
        fun buildAdtsFrame(frameLen: Int): ByteArray {
            val frame = ByteArray(frameLen) { 0x2A }
            frame[0] = 0xFF.toByte()
            frame[1] = 0xF1.toByte() // MPEG-4, layer=00, protection_absent=1
            frame[2] = 0x50.toByte() // AAC-LC, 44.1kHz (idx=4), channel=0
            frame[3] = (0x80 or ((frameLen ushr 11) and 0x03)).toByte()
            frame[4] = ((frameLen ushr 3) and 0xFF).toByte()
            frame[5] = (((frameLen and 0x07) shl 5) or 0x1F).toByte()
            frame[6] = 0xFC.toByte()
            return frame
        }

        val noise = byteArrayOf(
            0x11,
            0xFF.toByte(), 0xF7.toByte(), 0x50, 0x00, 0x02, 0x00, 0xFC.toByte(), // invalid layer bits (0xF7)
            0xFF.toByte(), 0xF1.toByte(), 0x3C, 0x00, 0x02, 0x00, 0xFC.toByte(), // forbidden sampleRateIdx=15 (0x3C)
            0x33
        )
        val frame1 = buildAdtsFrame(24)
        val frame2 = buildAdtsFrame(24)
        val combined = noise + frame1 + frame2

        val trimmed = com.aurastream.app.data.EpisodeAudioExtractor.trimToFirstAdtsSync(combined)
        assertEquals("Should trim leading noise and false sync bytes cleanly", frame1.size + frame2.size, trimmed.size)
        assertTrue("Trimmed output must start on valid ADTS frame", com.aurastream.app.data.EpisodeAudioExtractor.isRawAdtsAac(trimmed))
        assertEquals(0xFF, trimmed[0].toInt() and 0xFF)
        assertEquals(0xF1, trimmed[1].toInt() and 0xFF)
    }

    @Test
    fun episodeAudioExtractor_flushesContiguousHlsRunBeforeMissingSegmentGapToPreventSyncDrift() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val tempDir = File(context.cacheDir, "hls_gap_test_${System.nanoTime()}").apply { mkdirs() }
        fun buildAdtsChunk(frames: Int, frameLen: Int = 64): ByteArray {
            val out = java.io.ByteArrayOutputStream(frames * frameLen)
            repeat(frames) {
                val frame = ByteArray(frameLen) { 0x15 }
                frame[0] = 0xFF.toByte()
                frame[1] = 0xF1.toByte()
                frame[2] = 0x50.toByte()
                frame[3] = (0x80 or ((frameLen ushr 11) and 0x03)).toByte()
                frame[4] = ((frameLen ushr 3) and 0xFF).toByte()
                frame[5] = (((frameLen and 0x07) shl 5) or 0x1F).toByte()
                frame[6] = 0xFC.toByte()
                out.write(frame)
            }
            return out.toByteArray()
        }
        try {
            File(tempDir, "seg0.aac").writeBytes(buildAdtsChunk(frames = 20))
            // seg1.aac intentionally missing (simulates failed middle segment fetch)
            File(tempDir, "seg2.aac").writeBytes(buildAdtsChunk(frames = 20))
            val playlist = File(tempDir, "index.m3u8").apply {
                writeText(
                    """
                    #EXTM3U
                    #EXT-X-VERSION:3
                    #EXT-X-TARGETDURATION:5
                    #EXTINF:5.0,
                    seg0.aac
                    #EXTINF:5.0,
                    seg1.aac
                    #EXTINF:5.0,
                    seg2.aac
                    #EXT-X-ENDLIST
                    """.trimIndent(),
                    Charsets.UTF_8
                )
            }
            val emitted = mutableListOf<com.aurastream.app.data.ExtractedAudioChunk>()
            runBlocking {
                com.aurastream.app.data.EpisodeAudioExtractor.extractChunks(
                    context = context,
                    mediaUrl = "file://${playlist.absolutePath}"
                ) { chunk ->
                    emitted.add(chunk)
                }
            }
            assertEquals("Missing mid-window segment must split into 2 zero-drift chunks", 2, emitted.size)
            assertEquals(0L, emitted[0].offsetMs)
            assertEquals(5_000L, emitted[0].durationMs)
            assertEquals("Post-gap chunk must re-anchor at exact seg2 startMs (10000ms)", 10_000L, emitted[1].offsetMs)
            assertEquals(5_000L, emitted[1].durationMs)
        } finally {
            runCatching { tempDir.deleteRecursively() }
        }
    }

    @Test
    fun auraAdsManager_completingForcedGateClearsPendingExternalAdSession() {
        com.aurastream.app.data.AuraAdsManager.resetForTesting()
        try {
            com.aurastream.app.data.AuraAdsManager.testAdsEnabledOverride = true
            com.aurastream.app.data.AuraAdsManager.testNetworkConnectedOverride = true
            com.aurastream.app.data.AuraAdsManager.testExternalBrowserLauncherOverride = { true }

            val gate = com.aurastream.app.data.AuraAdsManager.activateForcedAdGate(
                trigger = com.aurastream.app.data.ForcedAdTrigger.EPISODE_TRANSITION,
                smartlinkUrl = com.aurastream.app.data.AuraAdsManager.DEFAULT_ADSTERRA_SMARTLINK_URL,
                totalSeconds = 2,
                nowMs = 10_000L
            )
            assertNotNull(gate)
            assertTrue(com.aurastream.app.data.AuraAdsManager.reopenSponsorOfferFromGate(context = null, nowMs = 10_500L))
            assertTrue(com.aurastream.app.data.AuraAdsManager.isExternalAdLaunchActiveAt(10_600L))

            // Complete the gate to 0s
            assertFalse(com.aurastream.app.data.AuraAdsManager.tickForcedAdBreak(gate!!.sessionId))
            assertTrue(com.aurastream.app.data.AuraAdsManager.tickForcedAdBreak(gate.sessionId))
            assertNull(com.aurastream.app.data.AuraAdsManager.forcedAdBreakFlow.value)
            assertFalse(com.aurastream.app.data.AuraAdsManager.isExternalAdLaunchActiveAt(10_700L))

            // Early resume must NOT resurrect a duplicate forced ad break
            com.aurastream.app.data.AuraAdsManager.onHostActivityResumed(activity = null, nowMs = 11_000L)
            assertNull(
                "Completed forced ad break must never be resurrected by stale pendingExternalAdSession",
                com.aurastream.app.data.AuraAdsManager.forcedAdBreakFlow.value
            )
        } finally {
            com.aurastream.app.data.AuraAdsManager.resetForTesting()
        }
    }

    @Test
    fun auraOkHttpDataSource_mergeHeadersCaseInsensitiveReplacesDefaultsCleanly() {
        val defaults = linkedMapOf(
            "Referer" to "https://default.example/",
            "Origin" to "https://default.example",
            "Accept" to "*/*"
        )
        val requestProps = linkedMapOf(
            "referer" to "https://cdn.example/watch",
            "X-Custom" to "one"
        )
        val dataSpecHeaders = linkedMapOf(
            "ORIGIN" to "https://cdn.example",
            "accept" to "video/*",
            "x-custom" to "two"
        )

        val merged = com.aurastream.app.data.AuraOkHttpDataSource.mergeHeadersCaseInsensitive(
            defaults,
            null,
            requestProps,
            emptyMap(),
            dataSpecHeaders
        )

        assertEquals(4, merged.size)
        assertFalse("Old Referer casing must be removed", merged.containsKey("Referer"))
        assertFalse("Old Origin casing must be removed", merged.containsKey("Origin"))
        assertFalse("Old Accept casing must be removed", merged.containsKey("Accept"))
        assertFalse("Old X-Custom casing must be removed", merged.containsKey("X-Custom"))
        assertEquals("https://cdn.example/watch", merged["referer"])
        assertEquals("https://cdn.example", merged["ORIGIN"])
        assertEquals("video/*", merged["accept"])
        assertEquals("two", merged["x-custom"])
    }

    @Test
    fun voiceSubtitleEngine_chunkZeroFailureReportsAccurateCountsWithoutDoubleCounting() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        com.aurastream.app.data.VoiceSubtitleEngine.resetForTesting()
        com.aurastream.app.data.VoiceSubtitleEngine.clearOnlineCache(context)
        com.aurastream.app.data.GeminiApiKeyPool.resetForTesting(context)
        try {
            com.aurastream.app.data.GeminiApiKeyPool.testEditionOverride = false
            val chunk0 = com.aurastream.app.data.ExtractedAudioChunk(
                index = 0,
                totalChunks = 2,
                offsetMs = 0L,
                durationMs = 15_000L,
                mimeType = "audio/aac",
                bytes = ByteArray(256) { 0x11 }
            )
            val chunk1 = com.aurastream.app.data.ExtractedAudioChunk(
                index = 1,
                totalChunks = 2,
                offsetMs = 15_000L,
                durationMs = 15_000L,
                mimeType = "audio/aac",
                bytes = ByteArray(256) { 0x22 }
            )

            // Case 1: Non-transient failure on chunk 0 (single chunk) -> 0 completed, clean error
            com.aurastream.app.data.VoiceSubtitleEngine.testAudioChunksOverride = { listOf(chunk0.copy(totalChunks = 1)) }
            com.aurastream.app.data.VoiceSubtitleEngine.testFirebaseStreamOverride = {
                throw IllegalStateException("PERMISSION_DENIED invalid configuration")
            }
            val fatalTrack = com.aurastream.app.data.VoiceSubtitleEngine.generateEpisodeSubtitles(
                context = context,
                videoId = 9901,
                epNum = 1,
                mediaUrl = "file:///nonexistent_v227.m3u8",
                forceRegenerate = true
            )
            assertEquals(0, fatalTrack.completedChunks)
            assertEquals(1, fatalTrack.totalChunks)
            assertTrue(fatalTrack.cues.isEmpty())
            assertFalse(fatalTrack.errorMessage.isNullOrBlank())

            // Case 2: Transient failure on chunk 0, success on chunk 1 -> exactly 1 completed, 1 missing, total 2
            com.aurastream.app.data.VoiceSubtitleEngine.testAudioChunksOverride = { listOf(chunk0, chunk1) }
            com.aurastream.app.data.VoiceSubtitleEngine.testFirebaseStreamOverride = { c ->
                if (c.index == 0) {
                    throw IllegalStateException("503 Service Unavailable")
                }
                """{"detectedLanguage":"Mandarin","cues":[{"startMs":1000,"endMs":3000,"text":"Second chunk line."}]}"""
            }
            val partialTrack = com.aurastream.app.data.VoiceSubtitleEngine.generateEpisodeSubtitles(
                context = context,
                videoId = 9902,
                epNum = 1,
                mediaUrl = "file:///nonexistent_v227_partial.m3u8",
                forceRegenerate = true
            )
            assertEquals("Only chunk 1 completed", 1, partialTrack.completedChunks)
            assertEquals("Total chunks must remain 2 without double-counting chunk 0", 2, partialTrack.totalChunks)
            assertEquals(setOf(0), partialTrack.missingChunkIndices)
            assertTrue(partialTrack.isPartial)
            assertEquals(1, partialTrack.cues.size)
        } finally {
            com.aurastream.app.data.VoiceSubtitleEngine.resetForTesting()
            com.aurastream.app.data.VoiceSubtitleEngine.clearOnlineCache(context)
            com.aurastream.app.data.GeminiApiKeyPool.resetForTesting(context)
        }
    }

    @Test
    fun ccDirectTouchHelpers_clampScaleSnapCenterAndMigrateLegacySize() {
        // Clamping guards NaN, Inf, zero, negative, below min, and above max
        assertEquals(
            com.aurastream.app.data.VoiceSubtitleEngine.DEFAULT_CC_TEXT_SCALE,
            com.aurastream.app.data.VoiceSubtitleEngine.clampCcTextScale(Float.NaN),
            0.001f
        )
        assertEquals(
            com.aurastream.app.data.VoiceSubtitleEngine.DEFAULT_CC_TEXT_SCALE,
            com.aurastream.app.data.VoiceSubtitleEngine.clampCcTextScale(0f),
            0.001f
        )
        assertEquals(
            com.aurastream.app.data.VoiceSubtitleEngine.MIN_CC_TEXT_SCALE,
            com.aurastream.app.data.VoiceSubtitleEngine.clampCcTextScale(0.20f),
            0.001f
        )
        assertEquals(
            com.aurastream.app.data.VoiceSubtitleEngine.MAX_CC_TEXT_SCALE,
            com.aurastream.app.data.VoiceSubtitleEngine.clampCcTextScale(4.50f),
            0.001f
        )

        // Legacy bucket migration & nearest bucket derivation
        assertEquals(
            0.86f,
            com.aurastream.app.data.VoiceSubtitleEngine.ccTextScaleFromLegacySize(com.aurastream.app.data.CcTextSize.SMALL),
            0.001f
        )
        assertEquals(
            com.aurastream.app.data.CcTextSize.SMALL,
            com.aurastream.app.data.VoiceSubtitleEngine.nearestCcTextSize(0.75f)
        )
        assertEquals(
            com.aurastream.app.data.CcTextSize.MEDIUM,
            com.aurastream.app.data.VoiceSubtitleEngine.nearestCcTextSize(1.00f)
        )
        assertEquals(
            com.aurastream.app.data.CcTextSize.LARGE,
            com.aurastream.app.data.VoiceSubtitleEngine.nearestCcTextSize(1.65f)
        )

        // Vector font metric scaling
        val (fontSp, lineSp) = com.aurastream.app.data.VoiceSubtitleEngine.computeCcFontMetrics(1.5f)
        assertEquals(21.75f, fontSp, 0.01f)
        assertTrue("Line height must scale proportionally above font size", lineSp > fontSp)

        // Magnetic snap
        val (snappedX, didSnapX) = com.aurastream.app.data.VoiceSubtitleEngine.snapCcAxis(0.515f, 0.50f)
        assertTrue(didSnapX)
        assertEquals(0.50f, snappedX, 0.001f)

        val (freeX, didFreeSnapX) = com.aurastream.app.data.VoiceSubtitleEngine.snapCcAxis(0.62f, 0.50f)
        assertFalse(didFreeSnapX)
        assertEquals(0.62f, freeX, 0.001f)
    }

    @Test
    fun auraViewModel_persistsCcTransformAndMigratesLegacyTextSize() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val repo = com.aurastream.app.data.AuraRepository(context)
        // Legacy vault saved only ccTextSize=LARGE with unset ccTextScale (0f)
        repo.saveVaultState(
            com.aurastream.app.data.PersistedVaultState(
                ccTextSize = com.aurastream.app.data.CcTextSize.LARGE.name,
                ccTextScale = 0f,
                ccPosX = 0.40f,
                ccPosY = 0.30f
            )
        )
        val vm = com.aurastream.app.ui.AuraViewModel(repo)
        assertEquals(1.17f, vm.uiState.value.ccTextScale, 0.001f)
        assertEquals(0.40f, vm.uiState.value.ccPosX, 0.001f)
        assertEquals(0.30f, vm.uiState.value.ccPosY, 0.001f)

        // Direct pinch + drag transform clamps and derives cloud bucket cleanly
        vm.setCcTransform(x = 1.4f, y = -0.2f, scale = 1.72f, persist = true)
        assertEquals(0.94f, vm.uiState.value.ccPosX, 0.001f)
        assertEquals(0.08f, vm.uiState.value.ccPosY, 0.001f)
        assertEquals(1.72f, vm.uiState.value.ccTextScale, 0.001f)
        assertEquals(com.aurastream.app.data.CcTextSize.LARGE, vm.uiState.value.ccTextSize)

        // Double-tap / Reset restores both position and scale
        vm.resetCcTransform(showFeedback = false)
        assertEquals(com.aurastream.app.data.VoiceSubtitleEngine.DEFAULT_CC_POS_X, vm.uiState.value.ccPosX, 0.001f)
        assertEquals(com.aurastream.app.data.VoiceSubtitleEngine.DEFAULT_CC_POS_Y, vm.uiState.value.ccPosY, 0.001f)
        assertEquals(com.aurastream.app.data.VoiceSubtitleEngine.DEFAULT_CC_TEXT_SCALE, vm.uiState.value.ccTextScale, 0.001f)
        assertEquals(com.aurastream.app.data.CcTextSize.MEDIUM, vm.uiState.value.ccTextSize)
    }

    @Test
    fun ccDirectTouchHelpers_snapCcScaleWithDetentEscapesSlowlyWithoutSticking() {
        var rawScale = 1.00f
        // Simulate slow incremental pinch out (0.8% per frame) from 1.00f
        repeat(6) {
            rawScale = com.aurastream.app.data.VoiceSubtitleEngine.clampCcTextScale(rawScale * 1.008f)
        }
        val (escapedScale, stillSnapped) = com.aurastream.app.data.VoiceSubtitleEngine.snapCcScaleWithDetent(rawScale)
        assertFalse("Slow pinch using unsnapped rawScale must escape the 100% detent", stillSnapped)
        assertTrue("Escaped scale must exceed 1.032f", escapedScale > 1.032f)

        // Inside detent window -> snaps cleanly to 1.00f
        val (detentScale, didSnap) = com.aurastream.app.data.VoiceSubtitleEngine.snapCcScaleWithDetent(1.018f)
        assertTrue(didSnap)
        assertEquals(1.00f, detentScale, 0.001f)
    }

    @Test
    fun auraViewModel_shouldDeferInboundCloudSettingsProtectsLocalEdits() {
        assertTrue(
            "Active pending upload must defer stale inbound snapshot",
            com.aurastream.app.ui.AuraViewModel.shouldDeferInboundCloudSettings(
                nowMs = 10_000L,
                uploadActive = true,
                lastLocalEditMs = 0L
            )
        )
        assertTrue(
            "Recent local edit within 1.5s window must defer stale inbound snapshot",
            com.aurastream.app.ui.AuraViewModel.shouldDeferInboundCloudSettings(
                nowMs = 10_800L,
                uploadActive = false,
                lastLocalEditMs = 10_000L
            )
        )
        assertFalse(
            "Settled edit past 1.5s window must allow inbound cloud settings",
            com.aurastream.app.ui.AuraViewModel.shouldDeferInboundCloudSettings(
                nowMs = 11_600L,
                uploadActive = false,
                lastLocalEditMs = 10_000L
            )
        )
        assertFalse(
            "Sign-out / fresh session (lastLocalEditMs == 0) must accept cloud settings immediately",
            com.aurastream.app.ui.AuraViewModel.shouldDeferInboundCloudSettings(
                nowMs = 10_000L,
                uploadActive = false,
                lastLocalEditMs = 0L
            )
        )
    }

    @Test
    fun auraViewModel_ccStyleUpdateAndResetIdempotencyWorkCleanly() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val repo = com.aurastream.app.data.AuraRepository(context)
        repo.saveVaultState(com.aurastream.app.data.PersistedVaultState())
        val vm = com.aurastream.app.ui.AuraViewModel(repo)

        vm.setCcStyle(com.aurastream.app.data.CcStyle.CINEMA)
        assertEquals(com.aurastream.app.data.CcStyle.CINEMA, vm.uiState.value.ccStyle)

        vm.resetCcTransform(showFeedback = false)
        assertEquals(com.aurastream.app.data.VoiceSubtitleEngine.DEFAULT_CC_POS_X, vm.uiState.value.ccPosX, 0.001f)
        assertEquals(com.aurastream.app.data.VoiceSubtitleEngine.DEFAULT_CC_TEXT_SCALE, vm.uiState.value.ccTextScale, 0.001f)
    }

    @Test
    fun episodeAudioExtractor_resolveDecryptedHlsSegmentBytesNeverReturnsCiphertextOnFailure() {
        val rawPlain = "HELLO-HLS-AUDIO-PAYLOAD-12345678".toByteArray(Charsets.UTF_8)
        // Unencrypted segment passes through untouched
        val passthrough = com.aurastream.app.data.EpisodeAudioExtractor.resolveDecryptedHlsSegmentBytes(
            rawBytes = rawPlain,
            keyUri = null,
            keyBytes = null,
            ivHex = null,
            sequenceNumber = 1L
        )
        assertTrue(passthrough != null && passthrough.contentEquals(rawPlain))

        // Missing or wrong-sized key for an encrypted segment must return null (never ciphertext)
        assertNull(
            com.aurastream.app.data.EpisodeAudioExtractor.resolveDecryptedHlsSegmentBytes(
                rawBytes = rawPlain,
                keyUri = "https://cdn.example.com/key.bin",
                keyBytes = null,
                ivHex = null,
                sequenceNumber = 1L
            )
        )
        assertNull(
            com.aurastream.app.data.EpisodeAudioExtractor.resolveDecryptedHlsSegmentBytes(
                rawBytes = rawPlain,
                keyUri = "https://cdn.example.com/key.bin",
                keyBytes = ByteArray(8) { 1 },
                ivHex = null,
                sequenceNumber = 1L
            )
        )

        // Valid AES-128 round-trip decrypts cleanly; corrupt ciphertext returns null
        val keyBytes = ByteArray(16) { (it + 1).toByte() }
        val iv = ByteArray(16).apply { this[15] = 7 }
        val cipher = javax.crypto.Cipher.getInstance("AES/CBC/PKCS5Padding")
        cipher.init(
            javax.crypto.Cipher.ENCRYPT_MODE,
            javax.crypto.spec.SecretKeySpec(keyBytes, "AES"),
            javax.crypto.spec.IvParameterSpec(iv)
        )
        val encrypted = cipher.doFinal(rawPlain)
        val decrypted = com.aurastream.app.data.EpisodeAudioExtractor.resolveDecryptedHlsSegmentBytes(
            rawBytes = encrypted,
            keyUri = "https://cdn.example.com/key.bin",
            keyBytes = keyBytes,
            ivHex = null,
            sequenceNumber = 7L
        )
        assertTrue(decrypted != null && decrypted.contentEquals(rawPlain))

        val corrupted = encrypted.copyOf().apply { this[lastIndex] = (this[lastIndex].toInt() xor 0xFF).toByte() }
        assertNull(
            com.aurastream.app.data.EpisodeAudioExtractor.resolveDecryptedHlsSegmentBytes(
                rawBytes = corrupted,
                keyUri = "https://cdn.example.com/key.bin",
                keyBytes = keyBytes,
                ivHex = null,
                sequenceNumber = 7L
            )
        )
    }

    @Test
    fun auraAdsManager_reopenSponsorOfferFromGateRejectsStaleCompletedSession() {
        AuraAdsManager.resetForTesting()
        try {
            AuraAdsManager.testAdsEnabledOverride = true
            AuraAdsManager.testNetworkConnectedOverride = true
            AuraAdsManager.testAdsterraSmartlinkUrlOverride = "https://example.com/smartlink"

            val gate = AuraAdsManager.activateForcedAdGate(
                trigger = com.aurastream.app.data.ForcedAdTrigger.VIDEO_WATCH,
                smartlinkUrl = "https://example.com/smartlink",
                totalSeconds = 1,
                nowMs = 10_000L
            )
            assertNotNull(gate)
            // Simulate countdown completing while external offer launch is in flight
            AuraAdsManager.testExternalBrowserLauncherOverride = {
                AuraAdsManager.tickForcedAdBreak(gate!!.sessionId)
                true
            }
            val reopened = AuraAdsManager.reopenSponsorOfferFromGate(nowMs = 10_500L)
            assertFalse("Reopen must reject a gate that completed mid-launch", reopened)
            assertFalse(
                "Must not leave a stale external ad launch timestamp after gate completion",
                AuraAdsManager.isExternalAdLaunchActiveAt(10_500L)
            )
        } finally {
            AuraAdsManager.resetForTesting()
        }
    }

    @Test
    fun ccLayoutEditor_nudgeClampsAndSaveAppliesStyleTransformAtomically() {
        val (leftX, leftY) = com.aurastream.app.ui.screens.nudgeCcPosition(0.08f, 0.50f, -0.50f, 0f)
        assertEquals(0.06f, leftX, 0.001f)
        assertEquals(0.50f, leftY, 0.001f)

        val (downX, downY) = com.aurastream.app.ui.screens.nudgeCcPosition(0.50f, 0.85f, 0f, 0.50f)
        assertEquals(0.50f, downX, 0.001f)
        assertEquals(0.98f, downY, 0.001f)

        val context = ApplicationProvider.getApplicationContext<Context>()
        val repo = com.aurastream.app.data.AuraRepository(context, accountKey = "cc_editor_${System.nanoTime()}")
        repo.saveVaultState(com.aurastream.app.data.PersistedVaultState())
        val vm = com.aurastream.app.ui.AuraViewModel(repo)

        vm.openCcLayoutEditor(
            previewVideoId = 42,
            previewEpNum = 3,
            previewStreamUrl = "https://cdn.example.com/ep3.m3u8",
            previewTitle = "Test Drama"
        )
        val top = vm.uiState.value.subScreenStack.lastOrNull() as? com.aurastream.app.ui.SubScreen.CcLayoutEditor
        assertNotNull("openCcLayoutEditor must push SubScreen.CcLayoutEditor", top)
        assertEquals(42, top?.previewVideoId)
        assertEquals(3, top?.previewEpNum)

        vm.applyCcEditorDraft(
            style = com.aurastream.app.data.CcStyle.HIGH_CONTRAST,
            x = 0.35f,
            y = 0.62f,
            scale = 1.45f
        )
        assertTrue(vm.uiState.value.ccEnabled)
        assertEquals(com.aurastream.app.data.CcStyle.HIGH_CONTRAST, vm.uiState.value.ccStyle)
        assertEquals(0.35f, vm.uiState.value.ccPosX, 0.001f)
        assertEquals(0.62f, vm.uiState.value.ccPosY, 0.001f)
        assertEquals(1.45f, vm.uiState.value.ccTextScale, 0.001f)
        assertEquals(com.aurastream.app.data.CcTextSize.LARGE, vm.uiState.value.ccTextSize)
    }

    @androidx.annotation.OptIn(UnstableApi::class)
    @Test
    fun ccLayoutEditor_resolveEditorResizeModeMatchesVideoScaleMode() {
        assertEquals(
            androidx.media3.ui.AspectRatioFrameLayout.RESIZE_MODE_FIT,
            com.aurastream.app.ui.screens.resolveEditorResizeMode(VideoScaleMode.FIT)
        )
        assertEquals(
            androidx.media3.ui.AspectRatioFrameLayout.RESIZE_MODE_ZOOM,
            com.aurastream.app.ui.screens.resolveEditorResizeMode(VideoScaleMode.SHORTS)
        )
        assertEquals(
            androidx.media3.ui.AspectRatioFrameLayout.RESIZE_MODE_FILL,
            com.aurastream.app.ui.screens.resolveEditorResizeMode(VideoScaleMode.FILL)
        )
    }

    @Test
    fun localeRoot_helpersAndRankerRemainDeterministicUnderTurkishLocale() {
        val prevLocale = java.util.Locale.getDefault()
        java.util.Locale.setDefault(java.util.Locale.forLanguageTag("tr"))
        try {
            assertTrue(com.aurastream.app.ui.AuraViewModelHelpers.isGenericDramaTitle("SHORT DRAMA"))
            assertEquals(
                "iloveyou",
                com.aurastream.app.ui.AuraViewModelHelpers.normalizeSeriesKey("I Love You")
            )
            assertEquals(
                ProfileAvatarColorPreset.EMERALD,
                ProfileAvatarColorPreset.fromHex("#2e7d32")
            )
            val wavPayload = com.aurastream.app.data.EpisodeAudioExtractor.encodePcm16MonoToWav(
                ByteArray(3200) { 0x01 },
                16_000
            )
            assertTrue(
                com.aurastream.app.data.EpisodeAudioExtractor.isValidAudioChunkPayload(
                    wavPayload,
                    "AUDIO/WAV"
                )
            )

            val liked = VideoCard(
                id = 101,
                title = "Inspector Story",
                cover = "https://cdn.example.com/101.jpg",
                tags = listOf("inspector", "mystery"),
                author = Author(id = 1, name = "studio iris", avatar = "")
            )
            val other = VideoCard(
                id = 102,
                title = "Comedy Reel",
                cover = "https://cdn.example.com/102.jpg",
                tags = listOf("comedy"),
                author = Author(id = 2, name = "Other", avatar = "")
            )
            val filler = VideoCard(
                id = 104,
                title = "Sci-Fi Short",
                cover = "https://cdn.example.com/104.jpg",
                tags = listOf("scifi"),
                author = Author(id = 3, name = "Third Studio", avatar = "")
            )
            val matching = VideoCard(
                id = 103,
                title = "Inspector Sequel",
                cover = "https://cdn.example.com/103.jpg",
                tags = listOf("INSPECTOR", "MYSTERY"),
                author = Author(id = 1, name = "STUDIO IRIS", avatar = "")
            )
            val ranked = LocalTasteRanker.rankForYou(
                catalog = listOf(other, filler, matching),
                favIds = setOf(101),
                likeIds = emptySet(),
                history = emptyList(),
                knownVideos = mapOf(101 to liked, 102 to other, 104 to filler, 103 to matching)
            )
            assertEquals("Turkish I case folding must not break taste affinity matching", 103, ranked.first().id)
        } finally {
            java.util.Locale.setDefault(prevLocale)
        }
    }

    @Test
    fun voiceSubtitleEngine_malformedNonWavTriggersWavRepairBeforeBackupKeyFailover() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val videoId = 99812
        val epNum = 1
        val seenMimes = mutableListOf<String>()
        var backupKeyCallCount = 0
        val wavPayload = com.aurastream.app.data.EpisodeAudioExtractor.encodePcm16MonoToWav(
            ByteArray(3200) { 0x04 },
            16_000
        )
        com.aurastream.app.data.VoiceSubtitleEngine.resetForTesting()
        com.aurastream.app.data.GeminiApiKeyPool.resetForTesting(context)
        val prevEdition = com.aurastream.app.data.GeminiApiKeyPool.testEditionOverride
        try {
            com.aurastream.app.data.GeminiApiKeyPool.testEditionOverride = false
            com.aurastream.app.data.GeminiApiKeyPool.initialize(context)
            com.aurastream.app.data.GeminiApiKeyPool.addKeys(
                context,
                "AI" + "zaTestBackupKeyOnly0001",
                "BackupTestKey"
            )
            com.aurastream.app.data.GeminiApiKeyPool.testHttpExecutorOverride = { _, _, _ ->
                backupKeyCallCount++
                com.aurastream.app.data.GeminiApiKeyPool.RestCallResult(
                    httpCode = 200,
                    responseText = """{"detectedLanguage":"Mandarin","cues":[{"startMs":100,"endMs":1200,"text":"Backup should not run."}]}""",
                    latencyMs = 15L
                )
            }
            com.aurastream.app.data.VoiceSubtitleEngine.onlineSubtitleFile(context, videoId, epNum).delete()
            com.aurastream.app.data.VoiceSubtitleEngine.testAudioChunksOverride = {
                listOf(
                    com.aurastream.app.data.ExtractedAudioChunk(
                        index = 0,
                        totalChunks = 1,
                        offsetMs = 0L,
                        durationMs = 4_000L,
                        mimeType = "audio/mp4",
                        bytes = ByteArray(1024) { 0x05 }
                    )
                )
            }
            com.aurastream.app.data.VoiceSubtitleEngine.testWavTranscodeOverride = { wavPayload }
            com.aurastream.app.data.VoiceSubtitleEngine.testFirebaseStreamOverride = { chunk ->
                seenMimes.add(chunk.mimeType)
                if (chunk.mimeType.equals("audio/mp4", ignoreCase = true)) {
                    throw IllegalArgumentException(
                        "Unable to process input: the file or media data is empty, corrupted, or malformed."
                    )
                }
                """{"detectedLanguage":"Mandarin","cues":[{"startMs":150,"endMs":2400,"text":"Wait for me."}]}"""
            }

            val track = com.aurastream.app.data.VoiceSubtitleEngine.generateEpisodeSubtitles(
                context = context,
                videoId = videoId,
                epNum = epNum,
                mediaUrl = "file:///nonexistent_wav_repair_first.mp4",
                offlineEpisodeDir = null,
                forceRegenerate = true
            )
            assertEquals(listOf("audio/mp4", "audio/wav"), seenMimes)
            assertEquals("Backup API key pool must not be consumed before WAV transcode repair", 0, backupKeyCallCount)
            assertEquals(1, track.cues.size)
            assertEquals("Wait for me.", track.cues.first().text)
        } finally {
            com.aurastream.app.data.VoiceSubtitleEngine.resetForTesting()
            com.aurastream.app.data.VoiceSubtitleEngine.clearOnlineCache(context)
            com.aurastream.app.data.GeminiApiKeyPool.testEditionOverride = prevEdition
            com.aurastream.app.data.GeminiApiKeyPool.resetForTesting(context)
        }
    }

    @Test
    fun voiceSubtitleEngine_resetForTestingClearsAllOverridesAndDetectsMalformedErrors() {
        try {
            com.aurastream.app.data.VoiceSubtitleEngine.testChunkTranscriberOverride = { _ ->
                "" to emptyList()
            }
            com.aurastream.app.data.VoiceSubtitleEngine.testLiveChunkTranscriberOverride = { _, _ ->
                "" to emptyList()
            }
            com.aurastream.app.data.VoiceSubtitleEngine.testFirebaseStreamOverride = { "{}" }
            com.aurastream.app.data.VoiceSubtitleEngine.testAudioChunksOverride = { emptyList() }
            com.aurastream.app.data.VoiceSubtitleEngine.testAppCheckRefreshOverride = { true }
            com.aurastream.app.data.VoiceSubtitleEngine.testWavTranscodeOverride = { null }
            com.aurastream.app.data.EpisodeAudioExtractor.testMaxSinglePassDurationMsOverride = 12_345L

            com.aurastream.app.data.VoiceSubtitleEngine.resetForTesting()

            assertNull(com.aurastream.app.data.VoiceSubtitleEngine.testChunkTranscriberOverride)
            assertNull(com.aurastream.app.data.VoiceSubtitleEngine.testLiveChunkTranscriberOverride)
            assertNull(com.aurastream.app.data.VoiceSubtitleEngine.testFirebaseStreamOverride)
            assertNull(com.aurastream.app.data.VoiceSubtitleEngine.testAudioChunksOverride)
            assertNull(com.aurastream.app.data.VoiceSubtitleEngine.testAppCheckRefreshOverride)
            assertNull(com.aurastream.app.data.VoiceSubtitleEngine.testWavTranscodeOverride)
            assertNull(com.aurastream.app.data.EpisodeAudioExtractor.testMaxSinglePassDurationMsOverride)

            assertTrue(
                com.aurastream.app.data.VoiceSubtitleEngine.isMalformedMediaInputError(
                    IllegalArgumentException("Unable to process input: corrupted audio")
                )
            )
            assertFalse(
                com.aurastream.app.data.VoiceSubtitleEngine.isMalformedMediaInputError(
                    IllegalStateException("503 Service Unavailable")
                )
            )
        } finally {
            com.aurastream.app.data.VoiceSubtitleEngine.resetForTesting()
        }
    }

    @Test
    fun runSuspendCatching_rethrowsCancellationAndReturnsFailureForNormalErrors() = runBlocking {
        var threwCancellation = false
        try {
            com.aurastream.app.data.runSuspendCatching {
                throw CancellationException("job cancelled")
            }
        } catch (_: CancellationException) {
            threwCancellation = true
        }
        assertTrue("runSuspendCatching must rethrow CancellationException", threwCancellation)

        val errResult = com.aurastream.app.data.runSuspendCatching<Int> {
            throw IllegalStateException("normal failure")
        }
        assertTrue("Normal exceptions should wrap in Result.failure", errResult.isFailure)
    }

    @Test
    fun voiceSubtitleEngine_cancellationDuringAppCheckRefreshPropagatesWithoutCaching() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val videoId = 99813
        val epNum = 1
        com.aurastream.app.data.VoiceSubtitleEngine.resetForTesting()
        com.aurastream.app.data.GeminiApiKeyPool.resetForTesting(context)
        val prevEdition = com.aurastream.app.data.GeminiApiKeyPool.testEditionOverride
        try {
            com.aurastream.app.data.GeminiApiKeyPool.testEditionOverride = false
            com.aurastream.app.data.VoiceSubtitleEngine.onlineSubtitleFile(context, videoId, epNum).delete()
            com.aurastream.app.data.VoiceSubtitleEngine.testAudioChunksOverride = {
                listOf(
                    com.aurastream.app.data.ExtractedAudioChunk(
                        index = 0,
                        totalChunks = 1,
                        offsetMs = 0L,
                        durationMs = 4_000L,
                        mimeType = "audio/wav",
                        bytes = com.aurastream.app.data.EpisodeAudioExtractor.encodePcm16MonoToWav(
                            ByteArray(3200) { 0x02 },
                            16_000
                        )
                    )
                )
            }
            com.aurastream.app.data.VoiceSubtitleEngine.testFirebaseStreamOverride = {
                throw IllegalStateException("403 App Check token invalid")
            }
            com.aurastream.app.data.VoiceSubtitleEngine.testAppCheckRefreshOverride = {
                throw CancellationException("User swiped away")
            }

            var cancelled = false
            try {
                com.aurastream.app.data.VoiceSubtitleEngine.generateEpisodeSubtitles(
                    context = context,
                    videoId = videoId,
                    epNum = epNum,
                    mediaUrl = "file:///nonexistent_appcheck_cancel.mp4",
                    offlineEpisodeDir = null,
                    forceRegenerate = true
                )
            } catch (_: CancellationException) {
                cancelled = true
            }
            assertTrue("Cancellation during App Check refresh must propagate cleanly", cancelled)
            assertNull(
                "Cancelled generation must not write a failed track into cache",
                com.aurastream.app.data.VoiceSubtitleEngine.loadCachedSubtitles(context, videoId, epNum)
            )
        } finally {
            com.aurastream.app.data.VoiceSubtitleEngine.resetForTesting()
            com.aurastream.app.data.VoiceSubtitleEngine.clearOnlineCache(context)
            com.aurastream.app.data.GeminiApiKeyPool.testEditionOverride = prevEdition
            com.aurastream.app.data.GeminiApiKeyPool.resetForTesting(context)
        }
    }

    @Test
    fun hybridDramaTranslator_descTitlecaseUsesLocaleRootUnderTurkishLocale() {
        val prevLocale = java.util.Locale.getDefault()
        try {
            java.util.Locale.setDefault(java.util.Locale.forLanguageTag("tr-TR"))
            val result = HybridDramaTranslator.sanitizeOutput(
                TranslationFieldKind.DESC,
                "in the quiet night"
            )
            assertEquals("In the quiet night", result)
            assertFalse(
                "Locale.ROOT titlecase must never emit Turkish dotted uppercase I",
                result.startsWith("\u0130")
            )
        } finally {
            java.util.Locale.setDefault(prevLocale)
        }
    }

    @Test
    fun auraApiClient_recordParallelRangeDisabledHostIsBounded() {
        AuraApiClient.parallelRangeDisabledHosts.clear()
        AuraApiClient.recordParallelRangeDisabledHost("   ")
        assertTrue(AuraApiClient.parallelRangeDisabledHosts.isEmpty())

        for (idx in 1..90) {
            AuraApiClient.recordParallelRangeDisabledHost("cdn-$idx.example.com")
        }
        assertTrue(
            "parallelRangeDisabledHosts must stay bounded at <= 64 entries, was ${AuraApiClient.parallelRangeDisabledHosts.size}",
            AuraApiClient.parallelRangeDisabledHosts.size <= 64
        )
        assertTrue(AuraApiClient.parallelRangeDisabledHosts.contains("cdn-90.example.com"))
        AuraApiClient.parallelRangeDisabledHosts.clear()
    }

    @Test
    fun aesImageDecryptor_corruptPayloadDoesNotPoisonSubsequentDecryptsOrCache() {
        // Repeatedly feed invalid block sizes / garbage so ThreadLocal Cipher error recovery is exercised
        val corruptNonBlock = ByteArray(19) { 0x55 }
        val corruptBlock = ByteArray(32) { 0x1A }
        assertTrue(AesImageDecryptor.decryptCoverBytes(corruptNonBlock).contentEquals(corruptNonBlock))
        AesImageDecryptor.decryptCoverBytes(corruptBlock)

        // Subsequent standard JPEG payload must still pass cleanly untouched
        val jpegHeader = byteArrayOf(
            0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte(), 0xE0.toByte(),
            0x00, 0x10, 0x4A, 0x46, 0x49, 0x46, 0x00, 0x01
        )
        assertTrue(AesImageDecryptor.isStandardImageHeader(jpegHeader))
        assertTrue(AesImageDecryptor.decryptCoverBytes(jpegHeader).contentEquals(jpegHeader))
        assertNull(AesImageDecryptor.getCachedBitmap("   "))
    }

    @Test
    fun auraViewModel_markOfflineEpisodeHasSubtitlesIsIdempotent() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val tempFile = java.io.File(context.cacheDir, "ep2_idempotent_${System.nanoTime()}.mp4")
        tempFile.writeBytes(ByteArray(1024) { 1 })
        try {
            val repo = AuraRepository(context, accountKey = "sub_flag_${System.nanoTime()}")
            val offlineEp = com.aurastream.app.data.OfflineEpisode(
                videoId = 412,
                epNum = 2,
                title = "Test Drama",
                epTitle = "Episode 2",
                cover = "",
                videoUrl = "file://${tempFile.absolutePath}",
                sizeBytes = tempFile.length(),
                hasOfflineSubtitles = false
            )
            repo.saveVaultState(com.aurastream.app.data.PersistedVaultState(offlineEpisodes = listOf(offlineEp)))
            val vm = AuraViewModel(repo)
            vm._uiState.value = vm._uiState.value.copy(offlineEpisodes = listOf(offlineEp))

            vm.markOfflineEpisodeHasSubtitlesImpl(412, 2)
            vm.markOfflineEpisodeHasSubtitlesImpl(412, 2)
            val updated = vm.uiState.value.offlineEpisodes.first { it.videoId == 412 && it.epNum == 2 }
            assertTrue(updated.hasOfflineSubtitles)
        } finally {
            tempFile.delete()
        }
    }

    @Test
    fun auraApiClient_buildHttpClientCoercesTimeoutsAndIsThreadSafe() {
        val negClient = AuraApiClient.buildHttpClient(-5L)
        val zeroClient = AuraApiClient.buildHttpClient(0L)
        val hugeClient = AuraApiClient.buildHttpClient(999L)
        assertEquals(1_000, negClient.connectTimeoutMillis)
        assertEquals(1_000, zeroClient.readTimeoutMillis)
        assertEquals(negClient, zeroClient)
        assertEquals(120_000, hugeClient.connectTimeoutMillis)
        assertEquals(120_000, hugeClient.writeTimeoutMillis)

        // Race multiple threads building clients while toggling Wi-Fi turbo mode
        val failures = java.util.concurrent.CopyOnWriteArrayList<Throwable>()
        val threads = (0 until 6).map { idx ->
            Thread {
                try {
                    repeat(12) { step ->
                        val c = AuraApiClient.buildHttpClient(((idx * 5 + step) % 20 + 1).toLong())
                        assertTrue(c.connectTimeoutMillis in 1_000..120_000)
                        if (idx == 0 && step % 4 == 0) {
                            AuraApiClient.setWifiTurboEnabled(step % 8 == 0)
                        }
                    }
                } catch (t: Throwable) {
                    failures.add(t)
                }
            }.apply { start() }
        }
        threads.forEach { it.join(5_000L) }
        AuraApiClient.setWifiTurboEnabled(true)
        assertTrue("Concurrent buildHttpClient calls must never throw: $failures", failures.isEmpty())
    }

    @Test
    fun auraApiClient_dxHandshakeLocksPrunesOnlyUnlockedEntries() = runBlocking {
        AuraApiClient.clearApiCache(preserveActiveSessions = false)
        val pinnedKey = "https://locked.example.com"
        val pinnedLock = AuraApiClient.getOrCreateDxHandshakeLock(pinnedKey)
        pinnedLock.lock()
        try {
            for (i in 1..48) {
                AuraApiClient.getOrCreateDxHandshakeLock("https://mirror-$i.example.com")
            }
            assertTrue(
                "dxHandshakeLocks should stay bounded at <= 32 entries, got ${AuraApiClient.dxHandshakeLocks.size}",
                AuraApiClient.dxHandshakeLocks.size <= 32
            )
            assertTrue("Locked handshake mutex must never be evicted while held", AuraApiClient.dxHandshakeLocks.containsKey(pinnedKey))
            assertTrue("Latest requested mirror lock must be preserved", AuraApiClient.dxHandshakeLocks.containsKey("https://mirror-48.example.com"))

            AuraApiClient.clearApiCache(preserveActiveSessions = false)
            assertTrue("clearApiCache must keep currently locked mutex", AuraApiClient.dxHandshakeLocks.containsKey(pinnedKey))
            assertEquals("clearApiCache must evict all unlocked mutexes", 1, AuraApiClient.dxHandshakeLocks.size)
        } finally {
            pinnedLock.unlock()
            AuraApiClient.clearApiCache(preserveActiveSessions = false)
        }
        assertEquals(0, AuraApiClient.dxHandshakeLocks.size)
    }

    @Test
    fun auraApiClient_resolveMediaUrlHandlesUppercaseSchemes() {
        val base = "https://cdn.example.com"
        assertEquals("HTTPS://media.other.com/a.mp4", AuraApiClient.resolveMediaUrl("HTTPS://media.other.com/a.mp4", base))
        assertEquals("HTTP://media.other.com/b.jpg", AuraApiClient.resolveMediaUrl("HTTP://media.other.com/b.jpg", base))
        assertEquals("FILE:///data/user/0/ep1.mp4", AuraApiClient.resolveMediaUrl("FILE:///data/user/0/ep1.mp4", base))
        assertEquals("https://cdn.example.com/path/img.jpg", AuraApiClient.resolveMediaUrl("/path/img.jpg", base))
    }

    @Test
    fun auraViewModel_cancelAndFailDownloadsClearStaleLastWorkerProgressMs() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val repo = AuraRepository(context, accountKey = "progress_cleanup_${System.nanoTime()}")
        repo.saveVaultState(com.aurastream.app.data.PersistedVaultState())
        val vm = AuraViewModel(repo)

        val item1 = com.aurastream.app.data.ActiveDownload(
            key = "901:1",
            videoId = 901,
            epNum = 1,
            title = "Drama One - EP 1",
            cover = "",
            progressPercent = 25,
            speedBytesPerSec = 1024L,
            totalBytes = 4096L,
            downloadedBytes = 1024L,
            paused = false,
            isActivelyDownloading = true
        )
        val item2 = item1.copy(key = "901:2", epNum = 2, title = "Drama One - EP 2")
        vm._uiState.value = vm._uiState.value.copy(
            activeDownloads = linkedMapOf(item1.key to item1, item2.key to item2)
        )
        vm.lastWorkerProgressMs[item1.key] = 1024L to 10_000L
        vm.lastWorkerProgressMs[item2.key] = 1024L to 10_000L

        vm.markDownloadFailedImpl(
            key = item1.key,
            partialBytes = 1024L,
            reason = "Timeout",
            silentQueue = true
        )
        assertFalse(
            "markDownloadFailedImpl must clear stale lastWorkerProgressMs entry",
            vm.lastWorkerProgressMs.containsKey(item1.key)
        )
        assertTrue(vm.lastWorkerProgressMs.containsKey(item2.key))

        vm.cancelActiveDownloadImpl(key = item2.key)
        assertFalse(
            "cancelActiveDownloadImpl must clear stale lastWorkerProgressMs entry",
            vm.lastWorkerProgressMs.containsKey(item2.key)
        )

        vm.lastWorkerProgressMs["902:1"] = 512L to 12_000L
        vm.cancelAllActiveDownloadsImpl()
        assertTrue(
            "cancelAllActiveDownloadsImpl must clear all lastWorkerProgressMs entries",
            vm.lastWorkerProgressMs.isEmpty()
        )
    }

    @Test
    fun dramaTranslator_mapsMissingTagsAndSuppressesRawPinyinWalls() {
        assertEquals("Gender Swap", com.aurastream.app.data.DramaTranslator.formatDramaTag("性转"))
        assertEquals(
            "Mom Accompanies Son to College Exam",
            com.aurastream.app.data.DramaTranslator.formatDramaTitle("妈妈陪儿子高考")
        )

        val longRawHeadline = "抖音网红直播事故突发曝光哭求删视频全网热议翻车实锤事件始末"
        val formattedTitle = com.aurastream.app.data.DramaTranslator.formatDramaTitle(longRawHeadline)
        assertTrue(
            "Long low-coverage headline must become concise Chinese Article label, got: $formattedTitle",
            formattedTitle.startsWith("Chinese Article #")
        )

        val longRawArticle =
            "昨天晚上直播间突发尴尬状况引发大量围观讨论网友纷纷截图转发引起热议当事人至今没有正面回应" +
                "\n\n" +
                "事件持续发酵相关话题热度不断攀升不少博主发布评论视频分析来龙去脉大家都在等待后续声明"
        val formattedDesc = com.aurastream.app.data.DramaTranslator.formatDramaDesc(longRawArticle)
        assertEquals(com.aurastream.app.data.DramaTranslator.UNTRANSLATED_ARTICLE_NOTICE, formattedDesc)

        val cachedPinyinWall =
            "Dou Yin Nu Shen Nie Xiao Yu Zhi Bo Shi Gu Lu Dian Bai Hu Bao Liao Shi Chui Ku Qiu Shan Shi Pin Beng Ta Fan Cha"
        assertTrue(com.aurastream.app.data.DramaTranslator.looksLikeUntranslatedPinyinWall(cachedPinyinWall))

        assertEquals("Male Lead", com.aurastream.app.data.DramaTranslator.formatDramaTag("大男主"))
        assertEquals("Male Lead", com.aurastream.app.data.DramaTranslator.formatDramaTag("Great Lord Master"))
        assertEquals("Entertainment", com.aurastream.app.data.DramaTranslator.formatDramaTag("娱乐圈"))
        assertEquals("Entertainment", com.aurastream.app.data.DramaTranslator.formatDramaTag("Yu Le Quan"))
        assertEquals("NTR", com.aurastream.app.data.DramaTranslator.formatDramaTag("ntr"))
        assertEquals("Female Lead", com.aurastream.app.data.DramaTranslator.formatDramaTag("大女主"))
        assertEquals("娱乐圈", com.aurastream.app.data.DramaTranslator.reverseTagLookup("Entertainment"))
        assertEquals("海岛", com.aurastream.app.data.DramaTranslator.reverseTagLookup("Island"))
        assertEquals("1 Episode", com.aurastream.app.ui.components.formatEpisodeCountLabel(1))
        assertEquals("5 Episodes", com.aurastream.app.ui.components.formatEpisodeCountLabel(5))
        assertEquals("0 views", com.aurastream.app.ui.components.formatCountLabel(0, "view"))
        assertEquals("1 view", com.aurastream.app.ui.components.formatCountLabel(1, "view"))
        assertEquals("12 views", com.aurastream.app.ui.components.formatCountLabel(12, "view"))
        assertEquals("1 match", com.aurastream.app.ui.components.formatCountLabel(1, "match", "matches"))
        assertEquals("3 matches", com.aurastream.app.ui.components.formatCountLabel(3, "match", "matches"))
        assertEquals(
            "Top-Rated AI Short Drama Collection",
            com.aurastream.app.data.DramaTranslator.formatDramaTitle("精品高分AI短剧专辑")
        )
        assertEquals(
            "Family Drama AI Short Drama Collection",
            com.aurastream.app.data.DramaTranslator.formatDramaTitle("家庭伦理AI短剧专辑")
        )

        val mixedArticleWithShortLines =
            "昨天晚上直播间突发尴尬状况引发大量围观讨论网友纷纷截图转发引起热议当事人至今没有正面回应" +
                "\n\n" +
                "Shu Shi Ba Ca Bian Wan Dao Jin Tou Le" +
                "\n\n" +
                "Yi Shi AI He Cheng Shi Pin"
        assertEquals(
            com.aurastream.app.data.DramaTranslator.UNTRANSLATED_ARTICLE_NOTICE,
            com.aurastream.app.data.DramaTranslator.formatDramaDesc(mixedArticleWithShortLines)
        )

        val normalEnglish =
            "After returning to the city, she uncovers a secret conspiracy behind her family's collapse and vows to reclaim everything she lost."
        assertFalse(com.aurastream.app.data.DramaTranslator.looksLikeUntranslatedPinyinWall(normalEnglish))
    }

    @Test
    fun parsePostItemJson_extractsMultiImageGalleriesVideosAfterImagesAndFallbackId() {
        val rawJson = org.json.JSONObject(
            """
            {
              "title": "Behind The Scenes Set Photos",
              "desc": "Gallery teaser",
              "content": "<p>Frame 1</p><img src=\"https:\/\/cdn.example.com\/gallery\/html1.jpg\" /><img src='https://cdn.example.com/gallery/html2.webp' />",
              "images": [
                "https:\/\/cdn.example.com\/gallery\/arr1.jpg",
                "https://cdn.example.com/gallery/html1.jpg"
              ],
              "media": [
                {
                  "type": "image",
                  "url": "https://cdn.example.com/gallery/media_img.png"
                },
                {
                  "type": "video",
                  "video_url": "https:\/\/cdn.example.com\/video\/clip.m3u8",
                  "cover": "https://cdn.example.com/gallery/video_thumb.jpg"
                }
              ]
            }
            """.trimIndent()
        )
        val parsed = with(AuraApiClient) { parsePostItemJson(rawJson, fallbackId = 4321) }
        assertNotNull(parsed)
        val post = parsed!!
        assertEquals(4321, post.id)
        assertTrue(post.hasVideo)
        assertEquals("https://cdn.example.com/video/clip.m3u8", post.videoUrl)
        assertTrue(
            "Expected cover fallback to first extracted image, got: ${post.cover}",
            post.cover.isNotBlank() && post.cover.startsWith("https://cdn.example.com/gallery/")
        )
        val gallery = post.galleryImages
        assertTrue(gallery.contains("https://cdn.example.com/gallery/arr1.jpg"))
        assertTrue(gallery.contains("https://cdn.example.com/gallery/media_img.png"))
        assertTrue(gallery.contains("https://cdn.example.com/gallery/html1.jpg"))
        assertTrue(gallery.contains("https://cdn.example.com/gallery/html2.webp"))
        assertEquals(
            "Duplicate image URLs should be removed in galleryImages",
            gallery.distinct().size,
            gallery.size
        )
    }

    @Test
    fun mergePostDetailsImpl_preservesAndDeduplicatesGalleryImages() {
        val base = com.aurastream.app.data.PostItem(
            id = 77,
            title = "Photo Thread",
            desc = "Base desc",
            content = "Base content",
            cover = "https://cdn.example.com/p1.jpg",
            tags = listOf("Gallery"),
            hot = 120,
            images = listOf("https://cdn.example.com/p1.jpg", "https://cdn.example.com/p2.jpg")
        )
        val remote = com.aurastream.app.data.PostItem(
            id = 77,
            title = "Photo Thread Extended",
            desc = "Remote desc",
            content = "Remote content",
            cover = "https://cdn.example.com/p0.jpg",
            tags = listOf("Gallery", "BTS"),
            hot = 250,
            videoUrl = "https://cdn.example.com/reel.mp4",
            images = listOf("https://cdn.example.com/p2.jpg", "https://cdn.example.com/p3.jpg")
        )
        val merged = com.aurastream.app.ui.mergePostDetailsImpl(base, remote)
        assertEquals("https://cdn.example.com/p0.jpg", merged.cover)
        assertEquals("https://cdn.example.com/reel.mp4", merged.videoUrl)
        assertEquals(
            listOf(
                "https://cdn.example.com/p0.jpg",
                "https://cdn.example.com/p2.jpg",
                "https://cdn.example.com/p3.jpg",
                "https://cdn.example.com/p1.jpg"
            ),
            merged.images
        )
        assertEquals(4, merged.galleryImages.size)
    }
}

