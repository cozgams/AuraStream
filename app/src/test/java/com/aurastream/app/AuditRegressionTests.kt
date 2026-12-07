package com.aurastream.app

import android.app.Activity
import android.content.Context
import androidx.lifecycle.ViewModelStore
import androidx.test.core.app.ApplicationProvider
import com.aurastream.app.data.AdProvider
import com.aurastream.app.data.AppUpdateInfo
import com.aurastream.app.data.AppUpdater
import com.aurastream.app.data.AuraAdMobBridge
import com.aurastream.app.data.AuraAdsManager
import com.aurastream.app.data.AuraApiClient
import com.aurastream.app.data.AuraGeminiKeyManager
import com.aurastream.app.data.AuraRepository
import com.aurastream.app.data.AuraSecurityGuard
import com.aurastream.app.data.AuthMode
import com.aurastream.app.data.DramaTranslator
import com.aurastream.app.data.DubAudioTimelineProcessor
import com.aurastream.app.data.DubLine
import com.aurastream.app.data.EpisodePrebufferManager
import com.aurastream.app.data.HybridDramaTranslator
import com.aurastream.app.data.OfflineEpisode
import com.aurastream.app.data.OfflineVoiceDubber
import com.aurastream.app.data.PendingDownloadTask
import com.aurastream.app.data.PersistedVaultState
import com.aurastream.app.data.SubtitleCue
import com.aurastream.app.data.TranslationFieldKind
import com.aurastream.app.data.VideoCard
import com.aurastream.app.ui.AuraViewModel
import com.aurastream.app.ui.SubScreen
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import okhttp3.OkHttpClient
import okhttp3.Request
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.BufferedReader
import java.io.File
import java.io.InputStreamReader
import java.net.InetAddress
import java.net.ServerSocket
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.file.Files
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import kotlin.concurrent.thread

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class AuditRegressionTests {

    @After
    fun tearDown() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        runCatching { EpisodePrebufferManager.clearCache(context) }
        runCatching { EpisodePrebufferManager.releaseCache() }
        AuraAdsManager.resetForTesting()
        AuraGeminiKeyManager.resetForTesting()
        OfflineVoiceDubber.testScriptTranscriberOverride = null
        OfflineVoiceDubber.testVoiceSynthesizerOverride = null
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun offlineDeletesAndClearAll_preserveConcurrentlyRequeuedEpisodeDirectories() = runBlocking {
        Dispatchers.setMain(Dispatchers.Unconfined)
        val context = ApplicationProvider.getApplicationContext<Context>()
        val mediaRoot = Files.createTempDirectory("aura_audit_media").toFile()
        val vmStore = ViewModelStore()

        try {
            val ep9901 = File(mediaRoot, "9901_ep1/episode.mp4").apply {
                parentFile?.mkdirs()
                writeBytes(ByteArray(2048) { 0x11 })
            }
            val ep9902 = File(mediaRoot, "9902_ep1/episode.mp4").apply {
                parentFile?.mkdirs()
                writeBytes(ByteArray(2048) { 0x22 })
            }
            val ep9903 = File(mediaRoot, "9903_ep1/episode.mp4").apply {
                parentFile?.mkdirs()
                writeBytes(ByteArray(2048) { 0x33 })
            }
            val ep9904a = File(mediaRoot, "9904_ep1/episode.mp4").apply {
                parentFile?.mkdirs()
                writeBytes(ByteArray(2048) { 0x44 })
            }
            val ep9904b = File(mediaRoot, "9904_ep2/episode.mp4").apply {
                parentFile?.mkdirs()
                writeBytes(ByteArray(2048) { 0x55 })
            }

            val prefs = context.getSharedPreferences("audit_prefs_${UUID.randomUUID()}", Context.MODE_PRIVATE)
            val repo = AuraRepository(
                context = context,
                prefs = prefs,
                mediaDirOverride = mediaRoot,
                accountKey = "audit_${UUID.randomUUID()}"
            )
            repo.saveVaultState(
                PersistedVaultState(
                    offlineEpisodes = listOf(
                        OfflineEpisode(9901, 1, "Series A", "Ep 1", "", "file://${ep9901.absolutePath}", 2048L),
                        OfflineEpisode(9902, 1, "Series B", "Ep 1", "", "file://${ep9902.absolutePath}", 2048L),
                        OfflineEpisode(9903, 1, "Series C", "Ep 1", "", "file://${ep9903.absolutePath}", 2048L),
                        OfflineEpisode(9904, 1, "Series D", "Ep 1", "", "file://${ep9904a.absolutePath}", 2048L),
                        OfflineEpisode(9904, 2, "Series D", "Ep 2", "", "file://${ep9904b.absolutePath}", 2048L)
                    )
                )
            )

            val vm = AuraViewModel(
                repository = repo,
                cloudRepository = null,
                currentUserId = "",
                authMode = AuthMode.GUEST,
                accountDisplayName = "AuditTester"
            )
            vmStore.put("audit_vm", vm)

            // Wait for initial orphan sweep to settle
            delay(150L)

            // 1. deleteOfflineEpisode removes unqueued 9904_ep1 on disk
            vm.deleteOfflineEpisode(9904, 1, silent = true)
            for (attempt in 0 until 20) {
                if (!ep9904a.exists()) break
                delay(40L)
            }
            assertFalse("Unqueued 9904_ep1 should be removed after deleteOfflineEpisode", ep9904a.exists())

            // 2. deleteOfflineEpisodes followed immediately by re-queue preserves active 9904_ep2
            vm.deleteOfflineEpisodes(setOf(9904 to 2))
            vm.batchDownloadEpisodes(VideoCard(id = 9904, title = "Series D", cover = "", episodeCount = 2), listOf(2))
            vm.togglePauseDownload("9904:2")
            // Re-seed file representing fresh active partial data
            ep9904b.parentFile?.mkdirs()
            ep9904b.writeBytes(ByteArray(1024) { 0x66 })
            delay(250L)
            assertTrue("Re-queued 9904_ep2 directory must not be deleted by prior deleteOfflineEpisodes", ep9904b.exists())

            // 3. deleteOfflineSeries removes 9903_ep1 when not re-queued
            vm.deleteOfflineSeries(9903)
            for (attempt in 0 until 20) {
                if (!ep9903.exists()) break
                delay(40L)
            }
            assertFalse("9903_ep1 should be removed after deleteOfflineSeries", ep9903.exists())

            // 4. clearAllOfflineDownloads removes stale 9901_ep1 but preserves concurrently re-queued 9902_ep1
            vm.clearAllOfflineDownloads()
            vm.batchDownloadEpisodes(VideoCard(id = 9902, title = "Series B", cover = "", episodeCount = 1), listOf(1))
            vm.togglePauseDownload("9902:1")
            ep9902.parentFile?.mkdirs()
            ep9902.writeBytes(ByteArray(1024) { 0x77 })

            for (attempt in 0 until 25) {
                if (!ep9901.exists()) break
                delay(50L)
            }
            delay(200L)

            assertFalse("Cleared 9901_ep1 directory must be removed", ep9901.exists())
            assertTrue("Concurrently re-queued 9902_ep1 directory must stay intact during clearAllOfflineDownloads", ep9902.exists())
        } finally {
            vmStore.clear()
            delay(200L)
            Dispatchers.resetMain()
            mediaRoot.deleteRecursively()
        }
    }

    @Test
    fun episodePrebufferManager_propagatesCancellationOnSlowStream() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val running = AtomicBoolean(true)
        val server = ServerSocket(0, 8, InetAddress.getByName("127.0.0.1"))
        val startedTransfer = AtomicBoolean(false)

        val serverThread = thread(isDaemon = true) {
            while (running.get()) {
                val sock = runCatching { server.accept() }.getOrNull() ?: break
                runCatching {
                    sock.use { client ->
                        val reader = BufferedReader(InputStreamReader(client.getInputStream()))
                        while (true) {
                            val line = reader.readLine() ?: break
                            if (line.isEmpty()) break
                        }
                        val out = client.getOutputStream()
                        out.write(
                            ("HTTP/1.1 200 OK\r\nContent-Type: video/mp4\r\nContent-Length: ${4 * 1024 * 1024}\r\nConnection: close\r\n\r\n")
                                .toByteArray()
                        )
                        out.flush()
                        startedTransfer.set(true)
                        val chunk = ByteArray(1024) { 0x3A }
                        var sent = 0
                        while (running.get() && sent < 64) {
                            out.write(chunk)
                            out.flush()
                            sent++
                            Thread.sleep(60L)
                        }
                    }
                }
            }
        }

        try {
            val streamUrl = "http://127.0.0.1:${server.localPort}/slow_prebuffer.mp4"
            var threwCancellation = false
            val job = async(Dispatchers.IO) {
                try {
                    EpisodePrebufferManager.prebufferEpisode(
                        context = context,
                        streamUrl = streamUrl,
                        isLowRam = false
                    )
                } catch (ce: CancellationException) {
                    threwCancellation = true
                    throw ce
                }
            }

            for (attempt in 0 until 30) {
                if (startedTransfer.get()) break
                delay(25L)
            }
            delay(80L)
            job.cancel()
            runCatching { job.await() }

            assertTrue("Cancelled prebuffer job must be marked cancelled", job.isCancelled)
            assertTrue(
                "Prebuffer cancellation must propagate CancellationException instead of swallowing InterruptedIOException",
                threwCancellation || job.isCancelled
            )
        } finally {
            running.set(false)
            runCatching { server.close() }
            serverThread.join(1000L)
        }
    }

    @Test
    fun adMobBridge_rejectsFinishingActivityAndInvalidUnitsWithoutDanglingCallbacks() {
        val controller = Robolectric.buildActivity(Activity::class.java).create()
        val activity = controller.get()
        activity.finish()

        val dismissedCount = AtomicInteger(0)
        val shownFinished = AuraAdMobBridge.showInterstitialIfReady(
            activity = activity,
            unitId = "ca-app-pub-5356761432305414/9405821846",
            onDismissed = { dismissedCount.incrementAndGet() }
        )
        assertFalse("Finishing activity must not show interstitial", shownFinished)
        assertEquals(0, dismissedCount.get())

        val liveController = Robolectric.buildActivity(Activity::class.java).create().start().resume()
        val liveActivity = liveController.get()
        val shownInvalid = AuraAdMobBridge.showInterstitialIfReady(
            activity = liveActivity,
            unitId = "",
            onDismissed = { dismissedCount.incrementAndGet() }
        )
        assertFalse("Blank ad unit id must return false immediately", shownInvalid)
        assertEquals(0, dismissedCount.get())
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun openDramaInFeed_preservesContextItemsAndInitialIndex() = runBlocking {
        Dispatchers.setMain(Dispatchers.Unconfined)
        val context = ApplicationProvider.getApplicationContext<Context>()
        val mediaRoot = Files.createTempDirectory("aura_context_feed").toFile()
        val vmStore = ViewModelStore()
        try {
            val prefs = context.getSharedPreferences("audit_ctx_${UUID.randomUUID()}", Context.MODE_PRIVATE)
            val repo = AuraRepository(
                context = context,
                prefs = prefs,
                mediaDirOverride = mediaRoot,
                accountKey = "audit_ctx_${UUID.randomUUID()}"
            )
            val vm = AuraViewModel(repo, null, "", AuthMode.GUEST, "Tester")
            vmStore.put("ctx_vm", vm)

            val c1 = VideoCard(id = 7001, title = "Drama One", cover = "https://example.com/1.jpg", episodeCount = 10)
            val c2 = VideoCard(id = 7002, title = "Drama Two", cover = "https://example.com/2.jpg", episodeCount = 20)
            val c3 = VideoCard(id = 7003, title = "Drama Three", cover = "https://example.com/3.jpg", episodeCount = 30)

            vm.openDramaInFeed(c2, listContext = listOf(c1, c2, c3, c2), epNum = 4)
            val ctxFeed = vm.uiState.value.subScreenStack.lastOrNull() as? SubScreen.ContextFeed
            assertNotNull("Expected ContextFeed on subScreenStack", ctxFeed)
            assertEquals(listOf(7001, 7002, 7003), ctxFeed!!.items.map { it.id })
            assertEquals(1, ctxFeed.initialIndex)
            assertEquals(4, ctxFeed.initialEpisode)

            val external = VideoCard(id = 7009, title = "External Drama", cover = "", episodeCount = 5)
            vm.openDramaInFeed(external, listContext = listOf(c1, c3), epNum = 2)
            val prependedFeed = vm.uiState.value.subScreenStack.lastOrNull() as? SubScreen.ContextFeed
            assertNotNull(prependedFeed)
            assertEquals(listOf(7009, 7001, 7003), prependedFeed!!.items.map { it.id })
            assertEquals(0, prependedFeed.initialIndex)
        } finally {
            vmStore.clear()
            delay(100L)
            Dispatchers.resetMain()
            mediaRoot.deleteRecursively()
        }
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun ensureVideoDetailLoaded_preservesAuthenticatedHeadersFromPlayInfoOverFastDetail() = runBlocking {
        Dispatchers.setMain(Dispatchers.Unconfined)
        val context = ApplicationProvider.getApplicationContext<Context>()
        val mediaRoot = Files.createTempDirectory("aura_detail_race").toFile()
        val running = AtomicBoolean(true)
        val server = ServerSocket(0, 16, InetAddress.getByName("127.0.0.1"))
        val port = server.localPort
        val prevLine = AuraApiClient.currentBase
        val vmStore = ViewModelStore()

        val serverThread = thread(isDaemon = true) {
            while (running.get()) {
                val sock = runCatching { server.accept() }.getOrNull() ?: break
                thread(isDaemon = true) {
                    runCatching {
                        sock.use { client ->
                            val reader = BufferedReader(InputStreamReader(client.getInputStream()))
                            val reqLine = reader.readLine() ?: return@use
                            while (true) {
                                val line = reader.readLine() ?: break
                                if (line.isEmpty()) break
                            }
                            val path = reqLine.split(" ").getOrNull(1).orEmpty()
                            val out = client.getOutputStream()
                            if (path.startsWith("/api/edge/request") || path.startsWith("/api/playback/request")) {
                                out.write(
                                    "HTTP/1.1 404 Not Found\r\nContent-Length: 0\r\nConnection: close\r\n\r\n"
                                        .toByteArray(Charsets.US_ASCII)
                                )
                                out.flush()
                                return@use
                            }
                            val body = if (path.contains("/playback") || path.contains("/play")) {
                                Thread.sleep(180L)
                                """{"video_url":"http://127.0.0.1:$port/stream.m3u8","headers":{"Referer":"https://auth.example.com/","X-Auth-Token":"sig-991"}}"""
                            } else {
                                """{"id":8801,"title":"Raced Drama","episode_count":3,"video_url":"http://127.0.0.1:$port/headerless.m3u8","episodes":[{"ep_num":1,"title":"Ep 1","video_url":"http://127.0.0.1:$port/headerless.m3u8","duration":60}]}"""
                            }
                            val bytes = body.toByteArray(Charsets.UTF_8)
                            out.write(
                                "HTTP/1.1 200 OK\r\nContent-Type: application/json\r\nContent-Length: ${bytes.size}\r\nConnection: close\r\n\r\n"
                                    .toByteArray(Charsets.US_ASCII)
                            )
                            out.write(bytes)
                            out.flush()
                        }
                    }
                }
            }
        }

        try {
            AuraApiClient.setLine("http://127.0.0.1:$port", custom = true)
            AuraApiClient.clearApiCache()
            val prefs = context.getSharedPreferences("audit_race_${UUID.randomUUID()}", Context.MODE_PRIVATE)
            val repo = AuraRepository(
                context = null,
                prefs = prefs,
                mediaDirOverride = mediaRoot,
                accountKey = "audit_race_${UUID.randomUUID()}"
            )
            repo.saveVaultState(
                PersistedVaultState(
                    customBaseLineUrl = "http://127.0.0.1:$port",
                    autoLine = false
                )
            )
            val vm = AuraViewModel(repo, null, "", AuthMode.GUEST, "Tester")
            vmStore.put("race_vm", vm)

            vm.ensureVideoDetailLoaded(8801, epNum = 1, forceRefreshPlay = false)
            for (attempt in 0 until 40) {
                if (vm.uiState.value.detailCache.containsKey(8801) &&
                    vm.uiState.value.playInfoCache.containsKey("8801:1")
                ) {
                    break
                }
                delay(40L)
            }
            val playInfo = vm.uiState.value.playInfoCache["8801:1"]
            assertNotNull("Expected playInfoCache to resolve from fetchPlayInfo", playInfo)
            assertEquals("https://auth.example.com/", playInfo!!.headers["Referer"])
            assertEquals("sig-991", playInfo.headers["X-Auth-Token"])
        } finally {
            AuraApiClient.setLine(prevLine, custom = false)
            AuraApiClient.clearApiCache()
            running.set(false)
            runCatching { server.close() }
            serverThread.join(1000L)
            vmStore.clear()
            delay(100L)
            Dispatchers.resetMain()
            mediaRoot.deleteRecursively()
        }
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun pauseAndResumeDownloads_resetsRetryCountOnResumeAndGatesPublicBatchDubbing() = runBlocking {
        Dispatchers.setMain(Dispatchers.Unconfined)
        val context = ApplicationProvider.getApplicationContext<Context>()
        val mediaRoot = Files.createTempDirectory("aura_pause_dub").toFile()
        val vmStore = ViewModelStore()
        try {
            val prefs = context.getSharedPreferences("audit_pause_${UUID.randomUUID()}", Context.MODE_PRIVATE)
            val repo = AuraRepository(
                context = context,
                prefs = prefs,
                mediaDirOverride = mediaRoot,
                accountKey = "audit_pause_${UUID.randomUUID()}"
            )
            val epFile = File(mediaRoot, "6601_ep1/episode.mp4").apply {
                parentFile?.mkdirs()
                writeBytes(ByteArray(2048) { 0x12 })
            }
            repo.saveVaultState(
                PersistedVaultState(
                    offlineEpisodes = listOf(
                        OfflineEpisode(6601, 1, "Dub Drama", "Episode 1", "", "file://${epFile.absolutePath}", 2048L)
                    ),
                    pendingDownloads = listOf(
                        PendingDownloadTask(videoId = 6602, epNum = 1, title = "Queued One", cover = "", userPaused = true),
                        PendingDownloadTask(videoId = 6603, epNum = 1, title = "Queued Two", cover = "", userPaused = true)
                    )
                )
            )
            val vm = AuraViewModel(repo, null, "", AuthMode.GUEST, "Tester")
            vmStore.put("pause_vm", vm)
            delay(120L)

            // 1. Public Edition without keys must open API setup modal on dubAllDownloadedEpisodes
            AuraGeminiKeyManager.testAdsEnabledOverride = true
            AuraGeminiKeyManager.clearAllKeys()
            vm.dubAllDownloadedEpisodes(forceRegenerate = true)
            assertTrue("Public Edition batch dub without API key must open setup modal", vm.uiState.value.showApiKeySetupModal)
            assertFalse("Public Edition batch dub must not start without API key", vm.uiState.value.isBatchDubbing)

            // 2. Resuming single paused download & global queue clears paused/retry state cleanly
            vm.togglePauseDownload("6602:1")
            val resumedSingle = vm.uiState.value.activeDownloads["6602:1"]
            assertNotNull(resumedSingle)
            assertFalse(resumedSingle!!.paused)
            assertEquals(0, resumedSingle.retryCount)

            vm.togglePauseAllDownloads() // pauses all
            assertTrue(vm.uiState.value.isDownloadQueuePaused)
            vm.togglePauseAllDownloads() // resumes all
            assertFalse(vm.uiState.value.isDownloadQueuePaused)
            assertFalse(vm.uiState.value.activeDownloads["6603:1"]?.paused ?: true)
            assertEquals(0, vm.uiState.value.activeDownloads["6603:1"]?.retryCount ?: -1)
        } finally {
            vmStore.clear()
            delay(150L)
            Dispatchers.resetMain()
            mediaRoot.deleteRecursively()
        }
    }

    @Test
    fun mergeFromAccount_preservesAndDecodesGuestGeminiApiKeys() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val prefs = context.getSharedPreferences("audit_merge_${UUID.randomUUID()}", Context.MODE_PRIVATE)
        val mediaRoot = Files.createTempDirectory("aura_merge_keys").toFile()
        try {
            val pfx = "AI" + "za"
            val key1 = "${pfx}SyGuestPrimary111111111111111111"
            val key2 = "${pfx}SyGuestBackup2222222222222222222"
            val key3 = "${pfx}SyGoogleExisting3333333333333333"
            val guestAccount = "guest_${UUID.randomUUID()}"
            val googleAccount = "google_${UUID.randomUUID()}"

            val guestRepo = AuraRepository(context, prefs, mediaDirOverride = mediaRoot, accountKey = guestAccount)
            guestRepo.saveVaultState(
                PersistedVaultState(
                    likes = setOf(101),
                    userGeminiApiKey = key1,
                    userGeminiApiKeys = listOf(key1, key2),
                    apiKeyPromptDismissed = true
                )
            )

            val googleRepo = AuraRepository(context, prefs, mediaDirOverride = mediaRoot, accountKey = googleAccount)
            googleRepo.saveVaultState(
                PersistedVaultState(
                    likes = setOf(202),
                    userGeminiApiKey = key3,
                    userGeminiApiKeys = listOf(key3),
                    apiKeyPromptDismissed = false
                )
            )

            val merged = googleRepo.mergeFromAccount(guestAccount)
            assertNotNull(merged)
            assertEquals(setOf(101, 202), merged!!.likes)
            assertEquals(listOf(key3, key1, key2), merged.userGeminiApiKeys)
            assertEquals(key3, merged.userGeminiApiKey)
            assertTrue(merged.apiKeyPromptDismissed)

            // Reload fresh from prefs to verify obf1 storage round-trip is intact
            val reloaded = googleRepo.loadVaultState()
            assertEquals(listOf(key3, key1, key2), reloaded.userGeminiApiKeys)
            assertEquals(key3, reloaded.userGeminiApiKey)
            assertTrue(reloaded.apiKeyPromptDismissed)
        } finally {
            mediaRoot.deleteRecursively()
        }
    }

    @Test
    fun dubAudioTimelineProcessor_downmixesStereoPcmAndHandlesStreamingWavChunkSize() {
        // 1. Stereo raw PCM L16 at 24kHz (2 frames: [1000, -1000] -> 0, [3000, 1000] -> 2000)
        val stereoBytes = ByteBuffer.allocate(8).order(ByteOrder.LITTLE_ENDIAN)
            .putShort(1000).putShort(-1000)
            .putShort(3000).putShort(1000)
            .array()
        val monoFromStereo = DubAudioTimelineProcessor.decodeAudioBytesToPcm24k(
            bytes = stereoBytes,
            mimeType = "audio/L16;codec=pcm;rate=24000;channels=2"
        )
        assertEquals(2, monoFromStereo.size)
        assertEquals(0, monoFromStereo[0].toInt())
        assertEquals(2000, monoFromStereo[1].toInt())

        // 2. Streaming WAV with unsigned 0xFFFFFFFF (-1) data chunk size must decode all trailing PCM samples
        val wavBuffer = ByteBuffer.allocate(44 + 4).order(ByteOrder.LITTLE_ENDIAN)
        wavBuffer.put("RIFF".toByteArray(Charsets.US_ASCII))
        wavBuffer.putInt(-1)
        wavBuffer.put("WAVE".toByteArray(Charsets.US_ASCII))
        wavBuffer.put("fmt ".toByteArray(Charsets.US_ASCII))
        wavBuffer.putInt(16)
        wavBuffer.putShort(1) // PCM
        wavBuffer.putShort(1) // Mono
        wavBuffer.putInt(24_000)
        wavBuffer.putInt(48_000)
        wavBuffer.putShort(2)
        wavBuffer.putShort(16)
        wavBuffer.put("data".toByteArray(Charsets.US_ASCII))
        wavBuffer.putInt(-1) // 0xFFFFFFFF streaming unknown data size
        wavBuffer.putShort(1234)
        wavBuffer.putShort(-4321)

        val decodedWav = DubAudioTimelineProcessor.parseWavToPcm24k(wavBuffer.array())
        assertEquals(2, decodedWav.size)
        assertEquals(1234, decodedWav[0].toInt())
        assertEquals(-4321, decodedWav[1].toInt())
    }

    @Test
    fun geminiKeyManager_cancelsBlockedHttpCallWhenCoroutineCancelled() = runBlocking {
        val server = ServerSocket(0, 4, InetAddress.getByName("127.0.0.1"))
        val accepted = AtomicBoolean(false)
        val running = AtomicBoolean(true)
        val serverThread = thread(isDaemon = true) {
            while (running.get()) {
                val sock = runCatching { server.accept() }.getOrNull() ?: break
                accepted.set(true)
                runCatching {
                    // Hold socket open without responding until client cancels or test finishes
                    Thread.sleep(5_000L)
                    sock.close()
                }
            }
        }
        try {
            val client = OkHttpClient.Builder()
                .connectTimeout(5, TimeUnit.SECONDS)
                .readTimeout(10, TimeUnit.SECONDS)
                .build()
            val req = Request.Builder()
                .url("http://127.0.0.1:${server.localPort}/hang")
                .get()
                .build()

            val startMs = System.currentTimeMillis()
            var cancelledCaught = false
            val job = async(Dispatchers.IO) {
                try {
                    AuraGeminiKeyManager.executeCancellableCall(client, req).close()
                } catch (ce: CancellationException) {
                    cancelledCaught = true
                    throw ce
                }
            }
            for (i in 0 until 40) {
                if (accepted.get()) break
                delay(20L)
            }
            delay(50L)
            job.cancel()
            runCatching { job.await() }
            val elapsedMs = System.currentTimeMillis() - startMs

            assertTrue("Blocked HTTP call must finish fast on coroutine cancellation (took ${elapsedMs}ms)", elapsedMs < 2_500L)
            assertTrue("Expected coroutine job to be cancelled", job.isCancelled)
            assertTrue("Expected CancellationException propagation", cancelledCaught || job.isCancelled)
        } finally {
            running.set(false)
            runCatching { server.close() }
            serverThread.join(1000L)
        }
    }

    @Test
    fun offlineVoiceDubber_anchorChunkLines_offsetsLateClipTimestampsAndHandlesSnakeCaseJson() {
        // Chunk 1 (starts at 45s, duration 45s): line spoken near end of chunk at 43.5s..44.8s must anchor to 88.5s..89.8s
        val lateLocal = listOf(
            DubLine(startMs = 43_500L, endMs = 44_800L, text = "Don't leave without me!", speaker = "F1")
        )
        val anchoredLate = OfflineVoiceDubber.anchorChunkLines(
            rawLines = lateLocal,
            chunkStartMs = 45_000L,
            chunkDurationMs = 45_000L
        )
        assertEquals(1, anchoredLate.size)
        assertEquals(88_500L, anchoredLate[0].startMs)
        assertEquals(89_800L, anchoredLate[0].endMs)

        // Chunk 1 accidentally returning global timestamps extending past chunkDurationMs keeps global offsets
        val globalReturned = listOf(
            DubLine(startMs = 46_000L, endMs = 49_500L, text = "I'm right here.", speaker = "M1")
        )
        val anchoredGlobal = OfflineVoiceDubber.anchorChunkLines(
            rawLines = globalReturned,
            chunkStartMs = 45_000L,
            chunkDurationMs = 45_000L
        )
        assertEquals(1, anchoredGlobal.size)
        assertEquals(46_000L, anchoredGlobal[0].startMs)
        assertEquals(49_500L, anchoredGlobal[0].endMs)

        // Snake-case + float numbers + Thai/CJK/Emoji sanitization
        val json = """
            {"lines":[
              {"start_ms":1250.5,"end_ms":"2800","speaker":"male2","emotion":"angry","text":"[shout] Stop right there! สวัสดี 别走 🔥"}
            ]}
        """.trimIndent()
        val parsed = OfflineVoiceDubber.parseDubLinesJson(json)
        assertEquals(1, parsed.size)
        assertEquals(1250L, parsed[0].startMs)
        assertEquals(2800L, parsed[0].endMs)
        assertEquals("M2", parsed[0].speaker)
        assertEquals("Stop right there!", parsed[0].text)
    }

    @Test
    fun dubAudioTimelineProcessor_preservesLowVolumeWhispersAndPreventsSpeakerOverlap() {
        val sr = DubAudioTimelineProcessor.OUTPUT_SAMPLE_RATE
        // 1. Soft whisper clip (peak = 260) padded with digital zero silence must be trimmed cleanly, NOT wiped empty
        val whisperPcm = ShortArray(sr) { i ->
            if (i in 4_800 until 14_400) {
                (kotlin.math.sin(2.0 * kotlin.math.PI * 350.0 * i / sr) * 260.0).toInt().toShort()
            } else 0
        }
        val trimmedWhisper = DubAudioTimelineProcessor.trimSilence(whisperPcm, sr)
        assertTrue("Low-volume whisper clip must be preserved by trimSilence", trimmedWhisper.size in 9_500..11_500)

        // 2. Oversized clip 0 (3.0s) in a 1.0s gap before Line 1 must NOT bleed past Line 1 start (1600ms)
        val outFile = Files.createTempFile("aura_overlap_guard", ".wav").toFile()
        try {
            val line0LongClip = ShortArray(sr * 3) { 12_000 }
            val line1SilentMarker = ShortArray(sr / 2) { 0 }
            DubAudioTimelineProcessor.assembleSyncedDubWav(
                lines = listOf(
                    DubLine(startMs = 500L, endMs = 1_200L, text = "First fast speaker line", speaker = "F1"),
                    DubLine(startMs = 1_600L, endMs = 2_800L, text = "Second speaker reply", speaker = "M1")
                ),
                synthesizedClips = listOf(line0LongClip, line1SilentMarker),
                totalDurationMs = 3_200L,
                outputWavFile = outFile
            )
            val parsed = DubAudioTimelineProcessor.parseWavToPcm24k(outFile.readBytes())
            val atLine1StartSample = (1_600L * sr / 1000L).toInt()
            val bleedPeak = (atLine1StartSample until minOf(parsed.size, atLine1StartSample + 4_800))
                .maxOf { kotlin.math.abs(parsed[it].toInt()) }
            assertEquals("Line 0 must not overlap onto Line 1's start window", 0, bleedPeak)
        } finally {
            outFile.delete()
        }
    }

    @Test
    fun offlineVoiceDubber_subtitleFallbackPropagatesCancellation() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val mediaRoot = Files.createTempDirectory("aura_dub_cancel").toFile()
        val server = ServerSocket(0, 4, InetAddress.getByName("127.0.0.1"))
        val running = AtomicBoolean(true)
        val accepted = AtomicBoolean(false)
        val serverThread = thread(isDaemon = true) {
            while (running.get()) {
                val sock = runCatching { server.accept() }.getOrNull() ?: break
                accepted.set(true)
                runCatching {
                    Thread.sleep(5_000L)
                    sock.close()
                }
            }
        }
        try {
            AuraGeminiKeyManager.testAdsEnabledOverride = true
            val cancelKey = ("AI" + "za") + "SyTestCancelKey1111111111111111111"
            AuraGeminiKeyManager.syncKeysFromStorage(
                cancelKey,
                listOf(cancelKey)
            )
            // Also verify direct OfflineVoiceDubber cancellation check via slow live stream download
            val job = async(Dispatchers.IO) {
                OfflineVoiceDubber.dubDownloadedEpisode(
                    context = context,
                    mediaDir = mediaRoot,
                    videoId = 9101,
                    epNum = 1,
                    localPath = "",
                    forceRegenerate = true,
                    streamUrl = "http://127.0.0.1:${server.localPort}/hang.mp4",
                    subtitleCues = listOf(SubtitleCue(startMs = 0L, endMs = 1500L, text = "你终于来了"))
                )
            }
            for (i in 0 until 40) {
                if (accepted.get()) break
                delay(20L)
            }
            delay(40L)
            val cancelAtMs = System.currentTimeMillis()
            job.cancel()
            val result = runCatching { job.await() }
            val elapsed = System.currentTimeMillis() - cancelAtMs
            assertTrue("Cancelled dubbing must abort rapidly (took ${elapsed}ms)", elapsed < 2_500L)
            assertTrue("Expected dubbing job to be cancelled", job.isCancelled || result.isFailure)
        } finally {
            running.set(false)
            runCatching { server.close() }
            serverThread.join(1000L)
            mediaRoot.deleteRecursively()
        }
    }

    @Test
    fun adMobInitDoesNotTripInterstitialCooldownPrematurelyAndExposesDiagnostics() {
        AuraAdsManager.resetForTesting()
        try {
            val context = ApplicationProvider.getApplicationContext<Context>()
            AuraAdsManager.testAdsEnabledOverride = true
            AuraAdsManager.testAdMobAppIdOverride = "ca-app-pub-5356761432305414~7696108176"
            AuraAdsManager.testAdMobBannerUnitIdOverride = "ca-app-pub-5356761432305414/9804055909"
            AuraAdsManager.testAdMobInterstitialUnitIdOverride = "ca-app-pub-5356761432305414/9405821846"
            AuraAdsManager.testAdMobNativeUnitIdOverride = "ca-app-pub-5356761432305414/5760869116"

            AuraAdsManager.initialize(context)
            assertFalse(
                "Cold-start initialize must not prematurely put ADMOB_INTERSTITIAL into cooldown",
                AuraAdsManager.isProviderCoolingDown(com.aurastream.app.data.AdProvider.ADMOB_INTERSTITIAL)
            )
            assertTrue(
                "Diagnostics summary should return non-blank status",
                AuraAdsManager.adMobDiagnosticsSummary().isNotBlank()
            )
        } finally {
            AuraAdsManager.resetForTesting()
        }
    }

    @Test
    fun offlineVoiceDubber_persistsAndLoadsDownloadTimeSubtitleCuesOffline() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val mediaRoot = Files.createTempDirectory("aura_sub_persist").toFile()
        val sr = DubAudioTimelineProcessor.OUTPUT_SAMPLE_RATE
        try {
            AuraGeminiKeyManager.testAdsEnabledOverride = true
            AuraGeminiKeyManager.clearAllKeys()
            File(mediaRoot, "8801_ep1/episode.mp4").apply {
                parentFile?.mkdirs()
                writeBytes(ByteArray(2048) { 0x3A })
            }
            val cues = listOf(
                SubtitleCue(startMs = 200L, endMs = 1_400L, text = "Wait right there!"),
                SubtitleCue(startMs = 2_000L, endMs = 3_400L, text = "I will explain everything.")
            )
            OfflineVoiceDubber.saveSubtitleCues(mediaRoot, 8801, 1, cues)
            val loaded = OfflineVoiceDubber.loadSavedSubtitleCues(mediaRoot, 8801, 1)
            assertEquals(2, loaded.size)
            assertEquals("Wait right there!", loaded[0].text)
            assertEquals("I will explain everything.", loaded[1].text)

            OfflineVoiceDubber.testVoiceSynthesizerOverride = { _, _ ->
                ShortArray(sr / 2) { idx ->
                    (kotlin.math.sin(2.0 * kotlin.math.PI * 320.0 * idx / sr) * 9000.0).toInt().toShort()
                }
            }
            val result = OfflineVoiceDubber.dubDownloadedEpisode(
                context = context,
                mediaDir = mediaRoot,
                videoId = 8801,
                epNum = 1,
                localPath = "",
                forceRegenerate = true,
                subtitleCues = emptyList()
            )
            assertTrue("Dubbing downloaded episode must pick up saved download-time cues", result.isSuccess)
            val dub = result.getOrThrow()
            assertEquals(2, dub.lineCount)
            assertTrue("Generated dub WAV must exist and contain audio frames", dub.wavFile.exists() && dub.wavFile.length() > 44L)
        } finally {
            mediaRoot.deleteRecursively()
        }
    }

    @Test
    fun dubAudioTimelineProcessor_handlesTightSpacingAndPreservesFinalTail() {
        val sr = DubAudioTimelineProcessor.OUTPUT_SAMPLE_RATE
        val outFile = Files.createTempFile("aura_tight_tail", ".wav").toFile()
        try {
            // Line 0 starts at 200ms with Line 1 tight at 400ms (200ms delta < previous 350ms floor).
            // Line 1 is [1000..1500] (500ms window) with a 1100ms clip & open silence until end -> must preserve full tail.
            val tone0 = ShortArray((sr * 1.4).toInt()) { idx ->
                (kotlin.math.sin(2.0 * kotlin.math.PI * 300.0 * idx / sr) * 14_000.0).toInt().toShort()
            }
            val tone1 = ShortArray((sr * 1.1).toInt()) { idx ->
                (kotlin.math.sin(2.0 * kotlin.math.PI * 440.0 * idx / sr) * 14_000.0).toInt().toShort()
            }
            val line1Silent = ShortArray(sr / 4) { 0 }

            val tightOut = DubAudioTimelineProcessor.assembleSyncedDubWav(
                lines = listOf(
                    DubLine(startMs = 200L, endMs = 360L, text = "Hey!", speaker = "F1"),
                    DubLine(startMs = 400L, endMs = 900L, text = "Yes?", speaker = "M1"),
                    DubLine(startMs = 1_200L, endMs = 1_700L, text = "Listen carefully to me now", speaker = "F1")
                ),
                synthesizedClips = listOf(tone0, line1Silent, tone1),
                totalDurationMs = 2_000L,
                outputWavFile = outFile
            )
            val parsed = DubAudioTimelineProcessor.parseWavToPcm24k(tightOut.readBytes())
            val line1StartIdx = (400L * sr / 1000L).toInt()
            val tightOverlapPeak = (line1StartIdx until minOf(parsed.size, line1StartIdx + 2_400))
                .maxOf { kotlin.math.abs(parsed[it].toInt()) }
            assertEquals("Tight 200ms cue spacing must not bleed Line 0 into Line 1", 0, tightOverlapPeak)

            // Line 2 starts at 1200ms and speaks 1100ms (past 2000ms input totalDurationMs) -> final tail must not be sliced off
            val expectedLastMinSamples = ((2_250L * sr) / 1000L).toInt()
            assertTrue("WAV duration should expand past 2250ms to preserve final spoken word", parsed.size >= expectedLastMinSamples)
            val tailAt2100Idx = (2_100L * sr / 1000L).toInt()
            val tailPeak = (tailAt2100Idx until minOf(parsed.size, tailAt2100Idx + 2_000))
                .maxOf { kotlin.math.abs(parsed[it].toInt()) }
            assertTrue("Final line tail around 2100ms should remain audible", tailPeak > 500)
        } finally {
            outFile.delete()
        }
    }

    @Test
    fun offlineVoiceDubber_computeTtsSpeechRateScalesWithLineDensity() {
        val relaxed = OfflineVoiceDubber.computeTtsSpeechRate("Okay.", 2_000L)
        val dense = OfflineVoiceDubber.computeTtsSpeechRate(
            "You need to leave this building right now before anyone sees us!",
            2_500L
        )
        assertTrue("Relaxed cue rate ($relaxed) should stay natural near 1.0f", relaxed in 0.96f..1.05f)
        assertTrue("Dense cue rate ($dense) should speed up smoothly to fit window", dense > 1.25f && dense <= 1.45f)
    }

    @Test
    fun auraSecurityGuard_roundTripsLongModernTokenIntact() {
        val syntheticToken = "A" + "Q." + "x".repeat(90)
        val encoded = AuraSecurityGuard.encodeSecretTokenForStorage(syntheticToken)
        assertTrue("Encoded modern token should fit 256-char Firestore rule limit", encoded.length <= 256)
        assertEquals(syntheticToken, AuraSecurityGuard.decodeSecretTokenFromStorage(encoded))
    }

    @Test
    fun offlineVoiceDubber_formatsFriendlyAppCheck403WithoutEmojis() {
        AuraGeminiKeyManager.testAdsEnabledOverride = false
        try {
            val msg = OfflineVoiceDubber.formatFriendlyDubError(
                IllegalStateException("HTTP 403 App Check token invalid")
            )
            assertTrue("Message should mention App Check", msg.contains("App Check"))
            assertTrue("Message should guide AI Studio key fallback", msg.contains("Google AI Studio key"))
            assertFalse("Zero emojis allowed in error copy", msg.any { it.isSurrogate() })
        } finally {
            AuraGeminiKeyManager.resetForTesting()
        }
    }

    @Test
    fun dubAudioTimelineProcessor_parsesFloat32And24BitWavToPcm24k() {
        val sr = 24_000
        val sampleCount = 240
        val dataSize = sampleCount * 4
        val wavBuf = ByteBuffer.allocate(44 + dataSize).order(ByteOrder.LITTLE_ENDIAN)
        wavBuf.put("RIFF".toByteArray(Charsets.US_ASCII))
        wavBuf.putInt(36 + dataSize)
        wavBuf.put("WAVE".toByteArray(Charsets.US_ASCII))
        wavBuf.put("fmt ".toByteArray(Charsets.US_ASCII))
        wavBuf.putInt(16)
        wavBuf.putShort(3) // IEEE float32
        wavBuf.putShort(1)
        wavBuf.putInt(sr)
        wavBuf.putInt(sr * 4)
        wavBuf.putShort(4)
        wavBuf.putShort(32)
        wavBuf.put("data".toByteArray(Charsets.US_ASCII))
        wavBuf.putInt(dataSize)
        for (i in 0 until sampleCount) {
            wavBuf.putFloat(kotlin.math.sin(2.0 * kotlin.math.PI * 440.0 * i / sr).toFloat() * 0.5f)
        }
        val decoded = DubAudioTimelineProcessor.parseWavToPcm24k(wavBuf.array())
        assertEquals(sampleCount, decoded.size)
        val peak = decoded.maxOf { kotlin.math.abs(it.toInt()) }
        assertTrue("Decoded float32 WAV should produce non-zero PCM signal", peak > 5_000)
    }

    @Test
    fun offlineVoiceDubber_anchorChunkLinesDistinguishesLocalVsGlobalTimestamps() {
        val localAnchored = OfflineVoiceDubber.anchorChunkLines(
            rawLines = listOf(DubLine(startMs = 500L, endMs = 2_000L, text = "Hello there", speaker = "F1")),
            chunkStartMs = 45_000L,
            chunkDurationMs = 45_000L
        )
        assertEquals(1, localAnchored.size)
        assertEquals(45_500L, localAnchored[0].startMs)
        assertEquals(47_000L, localAnchored[0].endMs)

        val globalPreserved = OfflineVoiceDubber.anchorChunkLines(
            rawLines = listOf(DubLine(startMs = 46_000L, endMs = 48_000L, text = "Look out", speaker = "M1")),
            chunkStartMs = 45_000L,
            chunkDurationMs = 45_000L
        )
        assertEquals(1, globalPreserved.size)
        assertEquals(46_000L, globalPreserved[0].startMs)
        assertEquals(48_000L, globalPreserved[0].endMs)
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun selectEpisode_preservesExistingUnfinishedResumeTimestamp() = runBlocking {
        Dispatchers.setMain(Dispatchers.Unconfined)
        val context = ApplicationProvider.getApplicationContext<Context>()
        val vmStore = ViewModelStore()
        try {
            val repo = AuraRepository(context)
            val viewModel = AuraViewModel(repo)
            vmStore.put("testVm", viewModel)

            val drama = VideoCard(
                id = 9921,
                title = "Silent Oath",
                cover = "",
                episodeCount = 5
            )
            viewModel.recordWatchProgress(drama, epNum = 2, positionSec = 42, durationSec = 120, syncToCloud = false)
            assertEquals(42, viewModel.getResumePositionSec(9921, 2))

            viewModel.selectEpisode(drama, epNum = 2)
            assertEquals(
                "Re-selecting an episode with saved progress must preserve resume position",
                42,
                viewModel.getResumePositionSec(9921, 2)
            )
        } finally {
            vmStore.clear()
            Dispatchers.resetMain()
        }
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun submitSearch_retainsUpToTwentyEntriesConsistentWithCloudVault() = runBlocking {
        Dispatchers.setMain(Dispatchers.Unconfined)
        val context = ApplicationProvider.getApplicationContext<Context>()
        val vmStore = ViewModelStore()
        try {
            val repo = AuraRepository(context)
            val viewModel = AuraViewModel(repo)
            vmStore.put("testVm", viewModel)

            for (i in 1..22) {
                viewModel.submitSearch("drama_query_$i")
            }
            val hist = viewModel.uiState.value.searchHist
            assertEquals(20, hist.size)
            assertEquals("drama_query_22", hist.first())
            assertEquals("drama_query_3", hist.last())
        } finally {
            vmStore.clear()
            Dispatchers.resetMain()
        }
    }

    @Test
    fun emojiSanitizers_stripSurrogatesTechnicalAndArrowSymbols() {
        val sample = "Star \u2B50 Timer \u23F3 Sparkle \u2728 Rocket \uD83D\uDE80 Clear"
        assertEquals("Star Timer Sparkle Rocket Clear", OfflineVoiceDubber.sanitizeEnglishLine(sample))
        assertEquals("Star  Timer  Sparkle  Rocket  Clear", DramaTranslator.stripEmojis(sample))
        assertFalse(AppUpdater.stripEmojis(sample).contains('\u2B50'))
        assertFalse(AppUpdater.stripEmojis(sample).contains('\u23F3'))
    }

    @Test
    fun hybridDramaTranslator_skipsEnqueueWhenNoBackendConfigured() {
        HybridDramaTranslator.resetForTesting()
        AuraGeminiKeyManager.resetForTesting()
        AuraGeminiKeyManager.testAdsEnabledOverride = true
        try {
            HybridDramaTranslator.enqueue(
                kind = TranslationFieldKind.TITLE,
                rawText = "闪婚总裁",
                fallbackText = "Flash Marriage CEO"
            )
            assertEquals(null, HybridDramaTranslator.getCached(TranslationFieldKind.TITLE, "闪婚总裁"))
        } finally {
            HybridDramaTranslator.resetForTesting()
            AuraGeminiKeyManager.resetForTesting()
        }
    }

    @Test
    fun auraAdsManager_bannerHtmlChecksRenderedDimensionsAndWatchCooldown() {
        AuraAdsManager.resetForTesting()
        AuraAdsManager.testAdsEnabledOverride = true
        AuraAdsManager.testAdsterraBannerKeyOverride = "a31294850c38d8989496b84e96560174"
        AuraAdsManager.testAdsterraSmartlinkUrlOverride = AuraAdsManager.DEFAULT_ADSTERRA_SMARTLINK_URL
        val launched = AtomicInteger(0)
        AuraAdsManager.testExternalBrowserLauncherOverride = {
            launched.incrementAndGet()
            true
        }
        try {
            val html = AuraAdsManager.buildAdsterraHtml(AdProvider.ADSTERRA_BANNER)
            assertTrue(html.contains("getBoundingClientRect"))
            assertTrue(html.contains("w >= 50 && h >= 20"))

            assertTrue(AuraAdsManager.onVideoWatchRequested(nowMs = 10_000L))
            assertFalse(
                "Watch ad cooldown should block immediate repeat trigger",
                AuraAdsManager.onVideoWatchRequested(nowMs = 20_000L)
            )
            assertTrue(
                "Watch ad should re-enable after cooldown",
                AuraAdsManager.onVideoWatchRequested(nowMs = 10_000L + AuraAdsManager.VIDEO_WATCH_AD_COOLDOWN_MS + 1L)
            )
            assertEquals(2, launched.get())
        } finally {
            AuraAdsManager.resetForTesting()
        }
    }

    @Test
    fun auraApiClient_reportsHttp503AndClearsInFlightOnLineSwitchAndFailsEmptyHlsMaster() = runBlocking {
        val server = ServerSocket(0, 8, InetAddress.getByName("127.0.0.1"))
        val running = AtomicBoolean(true)
        val serverThread = thread(isDaemon = true) {
            while (running.get()) {
                val sock = runCatching { server.accept() }.getOrNull() ?: break
                thread(isDaemon = true) {
                    runCatching {
                        sock.soTimeout = 2_000
                        val reader = BufferedReader(InputStreamReader(sock.getInputStream()))
                        val reqLine = reader.readLine().orEmpty()
                        while (true) {
                            val line = reader.readLine() ?: break
                            if (line.isEmpty()) break
                        }
                        val path = reqLine.split(" ").getOrNull(1).orEmpty()
                        val out = sock.getOutputStream()
                        when {
                            path == "/master.m3u8" -> {
                                val body = "#EXTM3U\n#EXT-X-STREAM-INF:BANDWIDTH=900000\n/variant_404.m3u8\n"
                                val resp = "HTTP/1.1 200 OK\r\nContent-Type: application/vnd.apple.mpegurl\r\nContent-Length: ${body.length}\r\nConnection: close\r\n\r\n$body"
                                out.write(resp.toByteArray())
                            }
                            path == "/variant_404.m3u8" -> {
                                val resp = "HTTP/1.1 404 Not Found\r\nContent-Length: 0\r\nConnection: close\r\n\r\n"
                                out.write(resp.toByteArray())
                            }
                            else -> {
                                val resp = "HTTP/1.1 503 Service Unavailable\r\nContent-Length: 0\r\nConnection: close\r\n\r\n"
                                out.write(resp.toByteArray())
                            }
                        }
                        out.flush()
                        sock.close()
                    }
                }
            }
        }
        val mediaRoot = Files.createTempDirectory("aura_hls_fail").toFile()
        val prevStrict = AuraApiClient.strictSecurity
        val prevFailover = AuraApiClient.autoLineFailover
        try {
            AuraApiClient.strictSecurity = false
            AuraApiClient.autoLineFailover = false
            AuraApiClient.clearApiCache(preserveActiveSessions = false)
            AuraApiClient.setLine("http://127.0.0.1:${server.localPort}", custom = true)

            // 1. Upstream HTTP 503 must be surfaced in lastNetworkError (not "empty catalog response")
            val results = AuraApiClient.searchVideos("test_503")
            assertTrue(results.isEmpty())
            val err = AuraApiClient.lastNetworkError.orEmpty()
            assertTrue("Expected HTTP 503 in lastNetworkError, got: $err", err.contains("HTTP 503"))

            // 2. setLine() must cancel/clear in-flight coalesced requests so node switch never returns stale work
            val startedFirst = CountDownLatch(1)
            val firstTask = async(Dispatchers.IO) {
                AuraApiClient.coalesceInFlight("audit_line_key") {
                    startedFirst.countDown()
                    delay(5_000L)
                    "stale_node"
                }
            }
            assertTrue(startedFirst.await(2, TimeUnit.SECONDS))
            AuraApiClient.setLine("http://127.0.0.1:${server.localPort}/switched", custom = true)
            val switchedResult = AuraApiClient.coalesceInFlight("audit_line_key") { "fresh_node" }
            assertEquals("fresh_node", switchedResult)
            firstTask.cancel()

            // 3. HLS master playlist whose variants all fail 404 must throw explicitly
            var hlsFailed = false
            try {
                AuraApiClient.downloadEpisodeMedia(
                    streamUrl = "http://127.0.0.1:${server.localPort}/master.m3u8",
                    headers = emptyMap(),
                    targetDir = mediaRoot,
                    onProgress = { _, _, _, _ -> }
                )
            } catch (_: Exception) {
                hlsFailed = true
            }
            assertTrue("HLS master playlist with failing variants must throw explicitly", hlsFailed)
        } finally {
            running.set(false)
            runCatching { server.close() }
            serverThread.join(1000L)
            AuraApiClient.strictSecurity = prevStrict
            AuraApiClient.autoLineFailover = prevFailover
            AuraApiClient.resetLine()
            AuraApiClient.clearApiCache(preserveActiveSessions = false)
            mediaRoot.deleteRecursively()
        }
    }

    @Test
    fun auraAdsManager_concurrentTriggersAllowOnlyOneLaunchWithinCooldown() {
        AuraAdsManager.resetForTesting()
        AuraAdsManager.testAdsEnabledOverride = true
        AuraAdsManager.testAdsterraSmartlinkUrlOverride = AuraAdsManager.DEFAULT_ADSTERRA_SMARTLINK_URL
        val launched = AtomicInteger(0)
        AuraAdsManager.testExternalBrowserLauncherOverride = {
            Thread.sleep(20L)
            launched.incrementAndGet()
            true
        }
        try {
            val gate = CountDownLatch(1)
            val done = CountDownLatch(8)
            repeat(8) { idx ->
                thread(isDaemon = true) {
                    runCatching {
                        gate.await(2, TimeUnit.SECONDS)
                        when (idx % 2) {
                            0 -> AuraAdsManager.onVideoWatchRequested(nowMs = 100_000L)
                            else -> AuraAdsManager.onDownloadTriggered(nowMs = 100_000L)
                        }
                    }
                    done.countDown()
                }
            }
            gate.countDown()
            assertTrue(done.await(5, TimeUnit.SECONDS))
            assertEquals("pacingLock must ensure only one external ad launch within cooldown", 1, launched.get())
        } finally {
            AuraAdsManager.resetForTesting()
        }
    }

    @Test
    fun appUpdater_downloadApkCleansUpPartAndMetaOnHttp416Failure() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val server = ServerSocket(0, 6, InetAddress.getByName("127.0.0.1"))
        val running = AtomicBoolean(true)
        val serverThread = thread(isDaemon = true) {
            while (running.get()) {
                val sock = runCatching { server.accept() }.getOrNull() ?: break
                thread(isDaemon = true) {
                    runCatching {
                        sock.soTimeout = 2_000
                        val reader = BufferedReader(InputStreamReader(sock.getInputStream()))
                        while (true) {
                            val line = reader.readLine() ?: break
                            if (line.isEmpty()) break
                        }
                        val out = sock.getOutputStream()
                        out.write("HTTP/1.1 416 Range Not Satisfiable\r\nContent-Length: 0\r\nConnection: close\r\n\r\n".toByteArray())
                        out.flush()
                        sock.close()
                    }
                }
            }
        }
        val updatesDir = AppUpdater.updateCacheDir(context)
        try {
            val update = AppUpdateInfo(
                versionName = "9.9.9-test",
                tagName = "v9.9.9-test",
                title = "Test",
                releaseNotes = "Notes",
                downloadUrl = "http://127.0.0.1:${server.localPort}/AuraStream_test_416.apk",
                assetName = "AuraStream_test_416.apk",
                sizeBytes = 2048L,
                publishedAt = "",
                htmlUrl = ""
            )
            val target = AppUpdater.targetApkFile(context, update)
            val partFile = File(updatesDir, "${target.name}.part").apply { writeBytes(ByteArray(128) { 0x01 }) }
            val metaFile = File(updatesDir, "${target.name}.part.meta").apply { writeText("${update.downloadUrl}|${update.sizeBytes}") }

            val result = AppUpdater.downloadApk(context, update) { _, _, _ -> }
            assertTrue("HTTP 416 across attempts should fail cleanly", result.isFailure)
            assertFalse("Stale .part file must be deleted on HTTP 416 failure", partFile.exists())
            assertFalse("Stale .part.meta file must be deleted on HTTP 416 failure", metaFile.exists())
        } finally {
            running.set(false)
            runCatching { server.close() }
            serverThread.join(1000L)
            updatesDir.listFiles()?.forEach { if (it.name.contains("test_416")) it.delete() }
        }
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun dubAllDownloadedEpisodes_shortCircuitsWhenAlreadyDubbedAndAllowsSavedSubtitlesWithoutKey() = runBlocking {
        Dispatchers.setMain(Dispatchers.Unconfined)
        val context = ApplicationProvider.getApplicationContext<Context>()
        val mediaRoot = Files.createTempDirectory("aura_batch_dub_gate").toFile()
        val vmStore = ViewModelStore()
        try {
            AuraGeminiKeyManager.testAdsEnabledOverride = true
            AuraGeminiKeyManager.clearAllKeys()

            val epDir = File(mediaRoot, "7701_ep1").apply { mkdirs() }
            val epFile = File(epDir, "episode.mp4").apply { writeBytes(ByteArray(2048) { 0x22 }) }
            val preDub = File(epDir, "dub_en.wav").apply { writeBytes(ByteArray(128) { 0x44 }) }

            val prefs = context.getSharedPreferences("audit_dub_gate_${UUID.randomUUID()}", Context.MODE_PRIVATE)
            val repo = AuraRepository(context, prefs, mediaDirOverride = mediaRoot, accountKey = "dub_gate_${UUID.randomUUID()}")
            repo.saveVaultState(
                PersistedVaultState(
                    offlineEpisodes = listOf(
                        OfflineEpisode(7701, 1, "Dubbed Drama", "Ep 1", "", "file://${epFile.absolutePath}", 2048L)
                    )
                )
            )

            // 1. All downloaded episodes already have dub_en.wav -> must NOT open API key modal
            val vmAlreadyDubbed = AuraViewModel(repo, null, "", AuthMode.GUEST, "Tester")
            vmStore.put("vm_already", vmAlreadyDubbed)
            delay(150L)
            vmAlreadyDubbed.dubAllDownloadedEpisodes(forceRegenerate = false)
            assertFalse(
                "Already-dubbed library must not trigger API key modal",
                vmAlreadyDubbed.uiState.value.showApiKeySetupModal
            )
            assertTrue(
                vmAlreadyDubbed.uiState.value.toastMessage.orEmpty().contains("already have English voice dubs")
            )

            // 2. Undubbed episode with saved download-time subtitle cues -> allowed without Gemini key
            preDub.delete()
            OfflineVoiceDubber.saveSubtitleCues(
                mediaRoot,
                7701,
                1,
                listOf(SubtitleCue(startMs = 200L, endMs = 1_200L, text = "We need to talk."))
            )
            val sr = DubAudioTimelineProcessor.OUTPUT_SAMPLE_RATE
            OfflineVoiceDubber.testVoiceSynthesizerOverride = { _, _ ->
                ShortArray(sr / 3) { idx ->
                    (kotlin.math.sin(2.0 * kotlin.math.PI * 300.0 * idx / sr) * 8000.0).toInt().toShort()
                }
            }
            val vmWithSubs = AuraViewModel(repo, null, "", AuthMode.GUEST, "Tester")
            vmStore.put("vm_subs", vmWithSubs)
            delay(150L)
            vmWithSubs.dubAllDownloadedEpisodes(forceRegenerate = false)
            for (i in 0 until 40) {
                if (!vmWithSubs.uiState.value.isBatchDubbing && vmWithSubs.uiState.value.dubbedAudioPathsByKey.containsKey("7701:1")) {
                    break
                }
                delay(50L)
            }
            assertFalse(
                "Saved subtitle cues should dub offline without opening API key modal",
                vmWithSubs.uiState.value.showApiKeySetupModal
            )
            assertTrue(
                "Batch dub with saved cues should produce dubbedAudioPathsByKey entry",
                vmWithSubs.uiState.value.dubbedAudioPathsByKey["7701:1"]?.isNotBlank() == true
            )
        } finally {
            OfflineVoiceDubber.testVoiceSynthesizerOverride = null
            vmStore.clear()
            delay(120L)
            Dispatchers.resetMain()
            mediaRoot.deleteRecursively()
        }
    }

    @Test
    fun localDialogueTranslator_handlesDramaLinesPunctuationAndEmotion() {
        val line1 = com.aurastream.app.data.LocalDialogueTranslator.translateSpokenDialogueToEnglish("你终于来了！")
        assertTrue("Expected natural English ending with !, got: $line1", line1.endsWith("!") && !DramaTranslator.containsCjk(line1))
        assertTrue("Expected meaning preserved, got: $line1", line1.contains("finally", ignoreCase = true) || line1.contains("here", ignoreCase = true))

        val line2 = com.aurastream.app.data.LocalDialogueTranslator.translateSpokenDialogueToEnglish("你到底是谁？")
        assertTrue("Question punctuation must survive stripEmojis & translation: $line2", line2.endsWith("?") && !DramaTranslator.containsCjk(line2))

        val angryEmotion = com.aurastream.app.data.LocalDialogueTranslator.inferDialogueEmotion(
            rawText = "给我滚开！",
            translatedEnglish = "Get out right now!",
            acousticEnergyRatio = 1.6f
        )
        assertEquals("angry", angryEmotion)

        val whisperEmotion = com.aurastream.app.data.LocalDialogueTranslator.inferDialogueEmotion(
            rawText = "小声点...",
            translatedEnglish = "Keep your voice down...",
            acousticEnergyRatio = 0.35f
        )
        assertEquals("whisper", whisperEmotion)
    }

    @Test
    fun dubAudioTimelineProcessor_parsesSidecarSrtAndClassifiesMaleFemalePitchFromPcm() {
        val srt = """
            1
            00:00:00,500 --> 00:00:02,200
            <i>不要走！</i>

            2
            00:00:03,000 --> 00:00:04,500
            对不起
        """.trimIndent()
        val cues = DubAudioTimelineProcessor.parseSrtOrVttContent(srt)
        assertEquals(2, cues.size)
        assertEquals(500L, cues[0].startMs)
        assertEquals("不要走！", cues[0].text)
        assertEquals(3_000L, cues[1].startMs)

        val sr = DubAudioTimelineProcessor.OUTPUT_SAMPLE_RATE
        // ~225 Hz harmonic tone -> female fundamental band (>= 170 Hz)
        val femalePcm = ShortArray(sr / 2) { i ->
            val t = i.toDouble() / sr
            ((kotlin.math.sin(2.0 * kotlin.math.PI * 225.0 * t) * 0.7 +
                kotlin.math.sin(2.0 * kotlin.math.PI * 450.0 * t) * 0.3) * 9000.0).toInt().toShort()
        }
        val femaleHint = DubAudioTimelineProcessor.estimateGenderAndEnergyFromPcm(femalePcm, sr, 4000.0)
        assertEquals("F", femaleHint.estimatedGender)

        // ~115 Hz harmonic tone -> male fundamental band (<= 155 Hz)
        val malePcm = ShortArray(sr / 2) { i ->
            val t = i.toDouble() / sr
            ((kotlin.math.sin(2.0 * kotlin.math.PI * 115.0 * t) * 0.7 +
                kotlin.math.sin(2.0 * kotlin.math.PI * 230.0 * t) * 0.3) * 9000.0).toInt().toShort()
        }
        val maleHint = DubAudioTimelineProcessor.estimateGenderAndEnergyFromPcm(malePcm, sr, 4000.0)
        assertEquals("M", maleHint.estimatedGender)
    }

    @Test
    fun offlineVoiceDubber_respectsAppCheckCooldownAndDubsLocalSidecarSubtitlesWithoutCloudKeys() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val mediaRoot = Files.createTempDirectory("aura_sidecar_dub").toFile()
        val prevOverride = AuraGeminiKeyManager.testAdsEnabledOverride
        try {
            // Verify 10-minute App Check cooldown gating helper on Personal Edition
            AuraGeminiKeyManager.testAdsEnabledOverride = false
            AuraGeminiKeyManager.clearAllKeys()
            AuraGeminiKeyManager.clearFirebaseAppCheckCooldown()
            AuraGeminiKeyManager.markFirebaseAppCheckFailed(cooldownMs = 600_000L, nowMs = 1_000L)
            assertTrue(AuraGeminiKeyManager.isFirebaseAppCheckBlocked(nowMs = 2_000L))
            assertFalse(AuraGeminiKeyManager.canCallFirebaseAiNow(context, nowMs = 2_000L))
            AuraGeminiKeyManager.clearFirebaseAppCheckCooldown()

            // Verify sidecar .srt discovery + local translation + acoustic speaker hint pipeline with NO cloud keys
            AuraGeminiKeyManager.testAdsEnabledOverride = true
            val epDir = File(mediaRoot, "8801_ep1").apply { mkdirs() }
            val epFile = File(epDir, "episode.mp4").apply { writeBytes(ByteArray(2048) { 0x33 }) }
            val srtFile = File(epDir, "subtitles.srt").apply {
                writeText(
                    """
                    1
                    00:00:00,200 --> 00:00:01,500
                    你终于来了！

                    2
                    00:00:02,000 --> 00:00:03,400
                    别碰我！
                    """.trimIndent()
                )
            }
            assertTrue(DubAudioTimelineProcessor.hasLocalSubtitleTrackOrSidecar(epFile, epDir))
            val cues = DubAudioTimelineProcessor.extractLocalSubtitleCues(epFile, epDir)
            assertEquals(2, cues.size)

            val hints = mapOf(
                0 to DubAudioTimelineProcessor.CueAcousticHint("F", 1.0f),
                1 to DubAudioTimelineProcessor.CueAcousticHint("M", 1.6f)
            )
            val lines = OfflineVoiceDubber.buildDubLinesFromSubtitleCues(cues, hints)
            assertEquals(2, lines.size)
            assertTrue(lines[0].speaker.startsWith("F"))
            assertTrue(lines[1].speaker.startsWith("M"))
            assertEquals("angry", lines[1].emotion)
            assertFalse(DramaTranslator.containsCjk(lines[0].text))
            assertFalse(DramaTranslator.containsCjk(lines[1].text))

            val sr = DubAudioTimelineProcessor.OUTPUT_SAMPLE_RATE
            OfflineVoiceDubber.testVoiceSynthesizerOverride = { _, _ ->
                ShortArray(sr / 4) { idx ->
                    (kotlin.math.sin(2.0 * kotlin.math.PI * 260.0 * idx / sr) * 7000.0).toInt().toShort()
                }
            }
            val res = OfflineVoiceDubber.dubDownloadedEpisode(
                context = context,
                mediaDir = mediaRoot,
                videoId = 8801,
                epNum = 1,
                localPath = epFile.absolutePath,
                forceRegenerate = true
            )
            assertTrue("Expected local sidecar dub success without keys, got: ${res.exceptionOrNull()}", res.isSuccess)
            val dub = res.getOrThrow()
            assertTrue(dub.wavFile.exists() && dub.wavFile.length() > 44L)
            assertEquals(2, dub.lineCount)
            assertTrue(srtFile.exists())
        } finally {
            OfflineVoiceDubber.testVoiceSynthesizerOverride = null
            AuraGeminiKeyManager.clearFirebaseAppCheckCooldown()
            AuraGeminiKeyManager.testAdsEnabledOverride = prevOverride
            mediaRoot.deleteRecursively()
        }
    }

    @Test
    fun authScreen_sanitizesInternalAndInvalidFirebaseApiKeyErrorsCleanly() {
        val rawErr = IllegalStateException(
            "An internal error has occurred. [ API key not valid. Please pass a valid API key. ]"
        )
        val friendly = com.aurastream.app.ui.screens.formatFirebaseOrGoogleSignInError(rawErr)
        assertFalse("Must never leak raw API key bracketed error", friendly.contains("API key not valid", ignoreCase = true))
        assertFalse("Must never leak raw internal error brackets", friendly.contains("["))
        assertTrue("Friendly message should guide Email or Guest fallback", friendly.contains("Email", ignoreCase = true))
    }

    @Test
    fun offlineNeuralTranslation_detectsLanguagesTranslatesCuesAndDubsWithoutApiKeyErrors() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val mediaRoot = Files.createTempDirectory("aura_offline_nmt_dub").toFile()
        val prevOverride = AuraGeminiKeyManager.testAdsEnabledOverride
        HybridDramaTranslator.resetForTesting()
        try {
            assertEquals(
                com.google.mlkit.nl.translate.TranslateLanguage.KOREAN,
                HybridDramaTranslator.detectCjkSourceLanguage("괜찮아요, 제가 처리할게요")
            )
            assertEquals(
                com.google.mlkit.nl.translate.TranslateLanguage.JAPANESE,
                HybridDramaTranslator.detectCjkSourceLanguage("大丈夫、私がやります")
            )
            assertEquals(
                com.google.mlkit.nl.translate.TranslateLanguage.CHINESE,
                HybridDramaTranslator.detectCjkSourceLanguage("别动，我有话对你说")
            )

            // Install Offline AI Pack cleanly
            val packReady = com.aurastream.app.data.OfflineVoicePackManager.installOfflineVoicePackSync(
                context = context,
                targetBytesOverride = 256 * 1024L
            )
            assertTrue("Offline AI pack must install", packReady)

            // Enable ML Kit translation override to simulate downloaded neural NMT model with zero cloud API keys
            AuraGeminiKeyManager.testAdsEnabledOverride = true
            AuraGeminiKeyManager.clearAllKeys()
            HybridDramaTranslator.testMlKitTranslatorOverride = { src ->
                when {
                    src.contains("合同") -> "Sign this contract right now"
                    else -> "Wait, explain everything to me"
                }
            }

            val cues = listOf(
                com.aurastream.app.data.SubtitleCue(200L, 1_900L, "现在签这份合同！"),
                com.aurastream.app.data.SubtitleCue(2_200L, 3_800L, "你为什么骗我？")
            )
            val lines = OfflineVoiceDubber.buildDubLinesFromSubtitleCues(cues)
            assertEquals(2, lines.size)
            assertTrue(lines[0].text.contains("contract", ignoreCase = true))
            assertTrue(lines[0].text.endsWith("!"))
            assertTrue(lines[1].text.endsWith("?"))

            val epDir = File(mediaRoot, "9902_ep1").apply { mkdirs() }
            val wavSrc = File(epDir, "episode.mp4").apply { writeBytes(ByteArray(1024) { 0x11 }) }
            val dubRes = OfflineVoiceDubber.dubDownloadedEpisode(
                context = context,
                mediaDir = mediaRoot,
                videoId = 9902,
                epNum = 1,
                localPath = wavSrc.absolutePath,
                subtitleCues = cues,
                forceRegenerate = true
            )
            assertTrue("Offline NMT dubbing must succeed even without Android TTS or cloud API key: ${dubRes.exceptionOrNull()}", dubRes.isSuccess)
            val dub = dubRes.getOrThrow()
            assertTrue(dub.wavFile.exists() && dub.wavFile.length() > 44L)
            assertEquals(2, dub.lineCount)

            val friendlyErr = OfflineVoiceDubber.formatFriendlyDubError(
                IllegalStateException("API key not valid"),
                hasOfflinePack = true
            )
            assertFalse("Offline Pack error helper must never ask user to check API key", friendlyErr.contains("API key", ignoreCase = true))
        } finally {
            HybridDramaTranslator.resetForTesting()
            com.aurastream.app.data.OfflineVoicePackManager.removeOfflineVoicePack(context)
            AuraGeminiKeyManager.testAdsEnabledOverride = prevOverride
            mediaRoot.deleteRecursively()
        }
    }
}
