package com.aurastream.app

import android.content.Context
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Text
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import com.aurastream.app.data.AuthMode
import com.aurastream.app.data.Author
import com.aurastream.app.data.AuraApiClient
import com.aurastream.app.data.AuraRepository
import com.aurastream.app.data.EpisodePrebufferManager
import com.aurastream.app.data.LocalSession
import com.aurastream.app.data.PostItem
import com.aurastream.app.data.VideoCard
import com.aurastream.app.ui.AuraViewModel
import com.aurastream.app.ui.SubScreen
import com.aurastream.app.ui.screens.AuthScreen
import com.aurastream.app.ui.screens.DownloadsStudioScreen
import com.aurastream.app.ui.screens.HomeFeedScreen
import com.aurastream.app.ui.screens.PostDetailScreen
import com.aurastream.app.ui.screens.ProfileScreen
import com.aurastream.app.ui.screens.SearchScreen
import com.aurastream.app.ui.screens.SettingsScreen
import com.aurastream.app.ui.theme.AuraStreamTheme
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.BufferedReader
import java.io.File
import java.io.InputStreamReader
import java.net.ServerSocket
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.concurrent.thread

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class AuraComposeUiCujTests {

    @get:Rule
    val composeRule = createComposeRule()

    private fun createIsolatedViewModel(): Pair<Context, AuraViewModel> {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val repo = AuraRepository(context, accountKey = "test_${UUID.randomUUID()}")
        val vm = AuraViewModel(
            repository = repo,
            cloudRepository = null,
            currentUserId = "",
            authMode = AuthMode.GUEST,
            accountDisplayName = "Test Viewer"
        )
        return context to vm
    }

    @After
    fun tearDownCache() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        runCatching { EpisodePrebufferManager.clearCache(context) }
        runCatching { EpisodePrebufferManager.releaseCache() }
    }

    @Test
    fun settingsScreen_togglesPrebufferAndOneEpMode_andPurgesTempCacheKeepingOfflineFilesSafe() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val repo = AuraRepository(context, accountKey = "test_${UUID.randomUUID()}")
        val offlineDir = File(context.filesDir, "offline_media/9999_ep1").apply { mkdirs() }
        val offlineVideo = File(offlineDir, "episode.mp4").apply {
            writeBytes(ByteArray(8192) { 0x42 })
        }
        repo.saveVaultState(
            com.aurastream.app.data.PersistedVaultState(
                offlineEpisodes = listOf(
                    com.aurastream.app.data.OfflineEpisode(
                        videoId = 9999,
                        epNum = 1,
                        title = "Protected Drama",
                        epTitle = "Episode 1",
                        cover = "",
                        videoUrl = "file://${offlineVideo.absolutePath}",
                        sizeBytes = 8192L
                    )
                )
            )
        )
        val viewModel = AuraViewModel(
            repository = repo,
            cloudRepository = null,
            currentUserId = "",
            authMode = AuthMode.GUEST,
            accountDisplayName = "Test Viewer"
        )
        val staleUpdateDir = File(context.cacheDir, "updates").apply { mkdirs() }
        val staleApk = File(staleUpdateDir, "AuraStream_v0.1.75.apk").apply {
            writeBytes(ByteArray(4096) { 0x50 })
        }

        try {
            composeRule.setContent {
                val uiState by viewModel.uiState.collectAsState()
                AuraStreamTheme {
                    SettingsScreen(
                        uiState = uiState,
                        viewModel = viewModel,
                        onBack = {}
                    )
                }
            }
            composeRule.waitForIdle()

            // Verify defaults and toggle Instant Episode Pre-Buffering + 1-Episode Home Mode
            assertTrue(viewModel.uiState.value.nextEpisodePreload)
            assertFalse(viewModel.uiState.value.stopAfterOneEp)

            composeRule.onNodeWithTag("settings_list").performScrollToNode(hasTestTag("settings_prebuffer_switch"))
            composeRule.onNodeWithTag("settings_prebuffer_switch")
                .assertIsDisplayed()
                .performClick()
            composeRule.waitForIdle()
            assertFalse("Instant Episode Pre-Buffering switch should toggle off", viewModel.uiState.value.nextEpisodePreload)

            composeRule.onNodeWithTag("settings_list").performScrollToNode(hasTestTag("settings_stop_one_ep_switch"))
            composeRule.onNodeWithTag("settings_stop_one_ep_switch")
                .assertIsDisplayed()
                .performClick()
            composeRule.waitForIdle()
            assertTrue("1-Episode Home Mode switch should toggle on", viewModel.uiState.value.stopAfterOneEp)

            if (!com.aurastream.app.data.AuraSecurityGuard.isPublicRestrictedUi) {
                // Advanced network & cache bucket controls are collapsed by default to keep Settings clean
                composeRule.onNodeWithTag("settings_list").performScrollToNode(hasTestTag("settings_advanced_toggle"))
                composeRule.onNodeWithTag("settings_advanced_toggle")
                    .assertIsDisplayed()
                    .performClick()
                composeRule.waitForIdle()

                // Verify Network & Wi-Fi Speed controls render and Wi-Fi Max Speed Mode toggles cleanly
                composeRule.onNodeWithTag("settings_list").performScrollToNode(hasTestTag("settings_wifi_status_row"))
                composeRule.onNodeWithTag("settings_wifi_status_row").assertIsDisplayed()
                assertTrue(viewModel.uiState.value.wifiTurboMode)
                composeRule.onNodeWithTag("settings_list").performScrollToNode(hasTestTag("settings_wifi_turbo_switch"))
                composeRule.onNodeWithTag("settings_wifi_turbo_switch")
                    .assertIsDisplayed()
                    .performClick()
                composeRule.waitForIdle()
                assertFalse("Wi-Fi Max Speed Mode switch should toggle off", viewModel.uiState.value.wifiTurboMode)
                composeRule.onNodeWithTag("settings_wifi_turbo_switch").performClick()
                composeRule.waitForIdle()
                assertTrue("Wi-Fi Max Speed Mode switch should toggle back on", viewModel.uiState.value.wifiTurboMode)
                composeRule.onNodeWithTag("settings_list").performScrollToNode(hasTestTag("settings_fastest_mirror_button"))
                composeRule.onNodeWithTag("settings_fastest_mirror_button").assertIsDisplayed()

                // Verify Cache Bucket controls render on Personal Edition
                composeRule.onNodeWithTag("settings_list").performScrollToNode(hasTestTag("clear_video_prebuffer_button"))
                composeRule.onNodeWithTag("clear_video_prebuffer_button").assertIsDisplayed()
                composeRule.onNodeWithTag("settings_list").performScrollToNode(hasTestTag("clear_cover_cache_button"))
                composeRule.onNodeWithTag("clear_cover_cache_button").assertIsDisplayed()
                composeRule.onNodeWithTag("settings_list").performScrollToNode(hasTestTag("clear_api_cache_button"))
                composeRule.onNodeWithTag("clear_api_cache_button").assertIsDisplayed()
            }
            composeRule.onNodeWithTag("settings_list").performScrollToNode(hasTestTag("clear_cache_button"))
            composeRule.onNodeWithTag("clear_cache_button")
                .assertIsDisplayed()
                .performClick()
            composeRule.waitForIdle()

            // Wait briefly for Dispatchers.IO purge coroutine to complete
            val deadline = System.currentTimeMillis() + 3_000L
            while (staleApk.exists() && System.currentTimeMillis() < deadline) {
                Thread.sleep(50)
            }
            assertFalse("Clean All should purge stale update APKs in cacheDir/updates", staleApk.exists())
            assertTrue("Offline downloads must remain completely protected", offlineVideo.exists() && offlineVideo.length() == 8192L)
        } finally {
            offlineDir.deleteRecursively()
            staleUpdateDir.deleteRecursively()
        }
    }

    @Test
    fun postDetailScreen_displaysWatchAndDownloadButtons_andFollowsAuthor() {
        val (_, viewModel) = createIsolatedViewModel()
        val threadPost = PostItem(
            id = 5501,
            title = "Midnight Secret Episode Discussion",
            desc = "Review of the cliffhanger ending",
            content = "Full breakdown of the final scene and soundtrack.",
            cover = "",
            videoUrl = "https://cdn.example.com/thread_clip.m3u8",
            videoId = 0,
            author = Author(id = 77, name = "DramaFan", followers = 320),
            tags = listOf("Mystery", "Short Drama"),
            hot = 12400,
            createdAt = "2026-11-30"
        )

        composeRule.setContent {
            val uiState by viewModel.uiState.collectAsState()
            AuraStreamTheme {
                PostDetailScreen(
                    post = threadPost,
                    uiState = uiState,
                    viewModel = viewModel,
                    onBack = {}
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("post_watch_video_button").assertIsDisplayed()
        composeRule.onNodeWithTag("post_download_video_button").assertIsDisplayed()
        composeRule.onNodeWithTag("post_follow_author_button").assertIsDisplayed().performClick()
        composeRule.waitForIdle()
        assertTrue("Author should be added to followed set", viewModel.uiState.value.follows.contains(77))

        composeRule.onNodeWithTag("post_watch_video_button").performClick()
        composeRule.waitForIdle()
        val topSubScreen = viewModel.uiState.value.subScreenStack.lastOrNull()
        assertTrue(
            "Tapping Watch Video should push ContextFeed for the thread video",
            topSubScreen is SubScreen.ContextFeed
        )
    }

    @Test
    fun searchScreen_updatesQuery_clearsHistory_andOpensRankings() {
        val (_, viewModel) = createIsolatedViewModel()
        viewModel.submitSearch("Revenge")

        composeRule.setContent {
            val uiState by viewModel.uiState.collectAsState()
            AuraStreamTheme {
                SearchScreen(
                    uiState = uiState,
                    viewModel = viewModel
                )
            }
        }
        composeRule.waitForIdle()

        // Clear query to reveal Recent Searches and Rankings button
        viewModel.updateSearchQuery("")
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("clear_search_history_button").assertIsDisplayed().performClick()
        composeRule.waitForIdle()
        assertTrue("Search history should be empty after clicking Clear", viewModel.uiState.value.searchHist.isEmpty())

        composeRule.onNodeWithTag("open_rankings_button").assertIsDisplayed().performClick()
        composeRule.waitForIdle()
        assertTrue(
            "Tapping rankings button with empty query should open Rankings",
            viewModel.uiState.value.subScreenStack.lastOrNull() is SubScreen.Rankings
        )

        composeRule.onNodeWithTag("search_input").performTextInput("CEO")
        composeRule.waitForIdle()
        assertEquals("CEO", viewModel.uiState.value.searchQuery)
    }

    @Test
    fun authScreen_supportsEmailRegistrationAndGuestSignIn() {
        var startedSession: LocalSession? = null

        composeRule.setContent {
            AuraStreamTheme {
                AuthScreen(
                    onLocalSessionStarted = { session -> startedSession = session }
                )
            }
        }
        composeRule.waitForIdle()

        // Switch to Create Account tab and register a valid email account
        composeRule.onNodeWithTag("email_tab_create").performScrollTo().performClick()
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("email_auth_name_input").performScrollTo().performTextInput("Alex Rivera")
        composeRule.onNodeWithTag("email_auth_email_input").performScrollTo().performTextInput("alex.cuj@aurastream.test")
        composeRule.onNodeWithTag("email_auth_password_input").performScrollTo().performTextInput("AuraPass2026!")
        composeRule.onNodeWithTag("email_auth_submit_button").performScrollTo().performClick()
        composeRule.waitUntil(timeoutMillis = 5_000L) { startedSession != null }
        composeRule.waitForIdle()

        assertNotNull("Email registration should emit a LocalSession", startedSession)
        assertEquals(AuthMode.EMAIL, startedSession?.mode)
        assertEquals("alex.cuj@aurastream.test", startedSession?.email)

        // Verify Guest sign-in works cleanly as well
        startedSession = null
        composeRule.onNodeWithTag("guest_sign_in_button").performScrollTo().performClick()
        composeRule.waitForIdle()
        assertEquals(AuthMode.GUEST, startedSession?.mode)
    }

    @Test
    fun episodePrebufferManager_prebuffersHlsAndMp4IntoSimpleCache_andClearsCleanly() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        EpisodePrebufferManager.clearCache(context)

        val offlineDir = File(context.filesDir, "offline_media/7777_ep1").apply { mkdirs() }
        val protectedFile = File(offlineDir, "saved_ep.mp4").apply {
            writeBytes(ByteArray(4096) { 0x33 })
        }

        val masterPlaylist = """
            #EXTM3U
            #EXT-X-STREAM-INF:BANDWIDTH=800000
            media.m3u8
        """.trimIndent().toByteArray()

        val mediaPlaylist = """
            #EXTM3U
            #EXT-X-VERSION:3
            #EXT-X-TARGETDURATION:4
            #EXT-X-KEY:METHOD=AES-128,URI="enc.key"
            #EXT-X-MAP:URI="init.mp4"
            #EXTINF:4.0,
            seg0.ts
            #EXTINF:4.0,
            seg1.ts
            #EXT-X-ENDLIST
        """.trimIndent().toByteArray()

        val aesKeyBytes = ByteArray(16) { (it + 1).toByte() }
        val initBytes = ByteArray(2048) { 0x11 }
        val seg0Bytes = ByteArray(16 * 1024) { 0x22 }
        val seg1Bytes = ByteArray(16 * 1024) { 0x24 }
        val mp4Bytes = ByteArray(64 * 1024) { 0x55 }

        val serverSocket = ServerSocket(0)
        val running = AtomicBoolean(true)
        val serverThread = thread(isDaemon = true) {
            while (running.get()) {
                val client = runCatching { serverSocket.accept() }.getOrNull() ?: break
                thread(isDaemon = true) {
                    client.use { sock ->
                        val reader = BufferedReader(InputStreamReader(sock.getInputStream()))
                        val requestLine = reader.readLine().orEmpty()
                        var rangeHeader: String? = null
                        while (true) {
                            val line = reader.readLine() ?: break
                            if (line.isEmpty()) break
                            if (line.startsWith("Range:", ignoreCase = true)) {
                                rangeHeader = line.substringAfter(":").trim()
                            }
                        }
                        val path = requestLine.split(" ").getOrNull(1).orEmpty()
                        val payload: ByteArray? = when {
                            path.endsWith("/master.m3u8") -> masterPlaylist
                            path.endsWith("/media.m3u8") -> mediaPlaylist
                            path.endsWith("/enc.key") -> aesKeyBytes
                            path.endsWith("/init.mp4") -> initBytes
                            path.endsWith("/seg0.ts") -> seg0Bytes
                            path.endsWith("/seg1.ts") -> seg1Bytes
                            path.endsWith("/clip.mp4") -> mp4Bytes
                            else -> null
                        }
                        val out = sock.getOutputStream()
                        if (payload == null) {
                            out.write("HTTP/1.1 404 Not Found\r\nContent-Length: 0\r\nConnection: close\r\n\r\n".toByteArray())
                        } else if (rangeHeader != null && rangeHeader.startsWith("bytes=")) {
                            val rangeSpec = rangeHeader.removePrefix("bytes=").split("-")
                            val start = rangeSpec.getOrNull(0)?.toIntOrNull()?.coerceAtLeast(0) ?: 0
                            val endRaw = rangeSpec.getOrNull(1)?.toIntOrNull()
                            val end = (endRaw ?: (payload.size - 1)).coerceAtMost(payload.size - 1)
                            val slice = payload.copyOfRange(start, end + 1)
                            val headers = buildString {
                                append("HTTP/1.1 206 Partial Content\r\n")
                                append("Content-Range: bytes $start-$end/${payload.size}\r\n")
                                append("Content-Length: ${slice.size}\r\n")
                                append("Accept-Ranges: bytes\r\n")
                                append("Connection: close\r\n\r\n")
                            }
                            out.write(headers.toByteArray())
                            out.write(slice)
                        } else {
                            val headers = buildString {
                                append("HTTP/1.1 200 OK\r\n")
                                append("Content-Length: ${payload.size}\r\n")
                                append("Accept-Ranges: bytes\r\n")
                                append("Connection: close\r\n\r\n")
                            }
                            out.write(headers.toByteArray())
                            out.write(payload)
                        }
                        out.flush()
                    }
                }
            }
        }

        try {
            val baseUrl = "http://127.0.0.1:${serverSocket.localPort}"

            val hlsCached = EpisodePrebufferManager.prebufferEpisode(
                context = context,
                streamUrl = "$baseUrl/master.m3u8",
                isLowRam = false
            )
            assertTrue("HLS pre-buffering should succeed and populate SimpleCache", hlsCached)
            val sizeAfterHls = EpisodePrebufferManager.cacheSizeBytes(context)
            assertTrue("Cache size after HLS pre-buffer should be > 0 (got $sizeAfterHls)", sizeAfterHls > 0L)

            val mp4Cached = EpisodePrebufferManager.prebufferEpisode(
                context = context,
                streamUrl = "$baseUrl/clip.mp4",
                isLowRam = false
            )
            assertTrue("MP4 pre-buffering should succeed and populate SimpleCache", mp4Cached)
            val sizeAfterBoth = EpisodePrebufferManager.cacheSizeBytes(context)
            assertTrue("Cache size should grow after MP4 pre-buffer (before=$sizeAfterHls, after=$sizeAfterBoth)", sizeAfterBoth > sizeAfterHls)

            val freed = EpisodePrebufferManager.clearCache(context)
            assertTrue("clearCache should report freed bytes > 0", freed > 0L)
            assertEquals("Cache size should be 0 after clearCache", 0L, EpisodePrebufferManager.cacheSizeBytes(context))
            assertTrue("clearCache must never touch offline_media files", protectedFile.exists() && protectedFile.length() == 4096L)
        } finally {
            running.set(false)
            runCatching { serverSocket.close() }
            serverThread.join(1000)
            offlineDir.deleteRecursively()
        }
    }

    @Test
    fun mp4Download_recoversFromTruncatedStreamViaRangeResumeAndStrictCdn403() = runBlocking {
        val fullPayload = ByteArray(128 * 1024) { idx -> ((idx * 37 + 11) and 0xFF).toByte() }
        val serverSocket = ServerSocket(0)
        val running = AtomicBoolean(true)
        var requestCount = 0

        val serverThread = thread(isDaemon = true) {
            while (running.get()) {
                val client = runCatching { serverSocket.accept() }.getOrNull() ?: break
                runCatching {
                    client.use { sock ->
                        val reader = BufferedReader(InputStreamReader(sock.getInputStream()))
                        val requestLine = reader.readLine() ?: return@use
                        var hasOrigin = false
                        var rangeHeader: String? = null
                        while (true) {
                            val line = reader.readLine() ?: break
                            if (line.isEmpty()) break
                            if (line.startsWith("Origin:", ignoreCase = true)) hasOrigin = true
                            if (line.startsWith("Range:", ignoreCase = true)) {
                                rangeHeader = line.substringAfter(":").trim()
                            }
                        }
                        val out = sock.getOutputStream()
                        val reqIdx = ++requestCount
                        if (hasOrigin) {
                            // Simulate strict CDN rejecting cross-origin Origin header
                            out.write("HTTP/1.1 403 Forbidden\r\nContent-Length: 0\r\nConnection: close\r\n\r\n".toByteArray())
                        } else if (rangeHeader == null || rangeHeader == "bytes=0-") {
                            // First valid attempt truncates halfway to simulate mid-stream disconnect
                            val cutAt = fullPayload.size / 2
                            val headers = buildString {
                                append("HTTP/1.1 200 OK\r\n")
                                append("Content-Length: ${fullPayload.size}\r\n")
                                append("Accept-Ranges: bytes\r\n")
                                append("Connection: close\r\n\r\n")
                            }
                            out.write(headers.toByteArray())
                            out.write(fullPayload, 0, cutAt)
                        } else {
                            // Range-resume completes the remainder cleanly
                            val start = rangeHeader.removePrefix("bytes=").substringBefore("-").toIntOrNull() ?: 0
                            val slice = fullPayload.copyOfRange(start, fullPayload.size)
                            val headers = buildString {
                                append("HTTP/1.1 206 Partial Content\r\n")
                                append("Content-Range: bytes $start-${fullPayload.size - 1}/${fullPayload.size}\r\n")
                                append("Content-Length: ${slice.size}\r\n")
                                append("Accept-Ranges: bytes\r\n")
                                append("Connection: close\r\n\r\n")
                            }
                            out.write(headers.toByteArray())
                            out.write(slice)
                        }
                        out.flush()
                        if (reqIdx > 10) running.set(false)
                    }
                }
            }
        }

        val targetDir = File(
            ApplicationProvider.getApplicationContext<Context>().cacheDir,
            "test_mp4_resume_${UUID.randomUUID()}"
        )
        try {
            val url = "http://127.0.0.1:${serverSocket.localPort}/episode.mp4"
            val (savedFile, totalBytes) = AuraApiClient.downloadEpisodeMedia(
                streamUrl = url,
                headers = emptyMap(),
                targetDir = targetDir
            ) { _, _, _, _ -> }

            assertEquals("Downloaded byte count must match full payload", fullPayload.size.toLong(), totalBytes)
            assertTrue("Saved MP4 file should exist", savedFile.exists() && savedFile.name == "episode.mp4")
            assertTrue("Downloaded bytes must match payload byte-for-byte", savedFile.readBytes().contentEquals(fullPayload))
            assertTrue("Server should have observed 403 + truncated + 206 resume (>= 3 requests)", requestCount >= 3)
        } finally {
            running.set(false)
            runCatching { serverSocket.close() }
            serverThread.join(1000)
            targetDir.deleteRecursively()
        }
    }

    @Test
    fun hlsDownload_recoversFromStrictCdn403OriginRejection() = runBlocking {
        val seg0 = ByteArray(16 * 1024) { 0x2A }
        val seg1 = ByteArray(16 * 1024) { 0x55 }
        val playlist = """
            #EXTM3U
            #EXT-X-VERSION:3
            #EXT-X-TARGETDURATION:4
            #EXTINF:4.0,
            seg0.ts
            #EXTINF:4.0,
            seg1.ts
            #EXT-X-ENDLIST
        """.trimIndent().toByteArray()

        val serverSocket = ServerSocket(0)
        val running = AtomicBoolean(true)

        val serverThread = thread(isDaemon = true) {
            while (running.get()) {
                val client = runCatching { serverSocket.accept() }.getOrNull() ?: break
                runCatching {
                    client.use { sock ->
                        val reader = BufferedReader(InputStreamReader(sock.getInputStream()))
                        val requestLine = reader.readLine() ?: return@use
                        var hasOriginOrReferer = false
                        while (true) {
                            val line = reader.readLine() ?: break
                            if (line.isEmpty()) break
                            if (line.startsWith("Origin:", ignoreCase = true) || line.startsWith("Referer:", ignoreCase = true)) {
                                hasOriginOrReferer = true
                            }
                        }
                        val path = requestLine.split(" ").getOrNull(1).orEmpty()
                        val out = sock.getOutputStream()
                        if (hasOriginOrReferer) {
                            out.write("HTTP/1.1 403 Forbidden\r\nContent-Length: 0\r\nConnection: close\r\n\r\n".toByteArray())
                        } else {
                            val payload = when {
                                path.endsWith("/index.m3u8") -> playlist
                                path.endsWith("/seg0.ts") -> seg0
                                path.endsWith("/seg1.ts") -> seg1
                                else -> null
                            }
                            if (payload == null) {
                                out.write("HTTP/1.1 404 Not Found\r\nContent-Length: 0\r\nConnection: close\r\n\r\n".toByteArray())
                            } else {
                                out.write(
                                    ("HTTP/1.1 200 OK\r\nContent-Length: ${payload.size}\r\nConnection: close\r\n\r\n").toByteArray()
                                )
                                out.write(payload)
                            }
                        }
                        out.flush()
                    }
                }
            }
        }

        val targetDir = File(
            ApplicationProvider.getApplicationContext<Context>().cacheDir,
            "test_hls_403_${UUID.randomUUID()}"
        )
        try {
            val url = "http://127.0.0.1:${serverSocket.localPort}/index.m3u8"
            val (savedIndex, totalBytes) = AuraApiClient.downloadEpisodeMedia(
                streamUrl = url,
                headers = mapOf("Referer" to "https://strict-blocked.example/"),
                targetDir = targetDir
            ) { _, _, _, _ -> }

            assertEquals("Total HLS bytes should equal seg0 + seg1", (seg0.size + seg1.size).toLong(), totalBytes)
            assertTrue("Saved local HLS index must be playable", AuraRepository.isOfflineMediaPlayable("file://${savedIndex.absolutePath}"))
        } finally {
            running.set(false)
            runCatching { serverSocket.close() }
            serverThread.join(1000)
            targetDir.deleteRecursively()
        }
    }

    @Test
    fun homeFeedScreen_contextFeed_displaysPlayerOverlays_andTogglesCleanViewLockCleanly() {
        val (_, viewModel) = createIsolatedViewModel()
        val sampleVideo = VideoCard(
            id = 9001,
            title = "Rebirth: Empress City",
            cover = "",
            author = Author(id = 42, name = "Empress Studio"),
            episodeCount = 60,
            totalEpisodes = 60,
            tags = listOf("Rebirth", "Drama")
        )

        composeRule.setContent {
            val uiState by viewModel.uiState.collectAsState()
            AuraStreamTheme {
                HomeFeedScreen(
                    uiState = uiState,
                    viewModel = viewModel,
                    contextItems = listOf(sampleVideo),
                    contextTitle = sampleVideo.title,
                    initialIndex = 0,
                    onBackFromContext = {}
                )
            }
        }
        composeRule.waitForIdle()

        // Clean View & Lock is OFF by default: top bar + all player overlays must be visible
        composeRule.onNodeWithTag("context_feed_back_button").assertIsDisplayed()
        composeRule.onNodeWithTag("top_clean_lock_button").assertIsDisplayed()
        composeRule.onNodeWithTag("mute_toggle_button").assertIsDisplayed()
        composeRule.onNodeWithTag("rail_save_button").assertIsDisplayed()
        composeRule.onNodeWithTag("rail_comments_button").assertIsDisplayed()
        composeRule.onNodeWithTag("rail_download_button").assertIsDisplayed()
        composeRule.onNodeWithTag("top_more_button").assertIsDisplayed()
        composeRule.onNodeWithTag("player_creator_pill").assertIsDisplayed()
        composeRule.onNodeWithTag("open_episodes_bar").assertIsDisplayed()
        composeRule.onNodeWithTag("player_seek_slider").assertIsDisplayed()

        // Activate Clean View & Lock: action rail & bottom metadata hide cleanly
        composeRule.onNodeWithTag("top_clean_lock_button").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("unlock_playback_button").assertIsDisplayed()
        composeRule.onNodeWithTag("rail_save_button").assertDoesNotExist()
        composeRule.onNodeWithTag("open_episodes_bar").assertDoesNotExist()

        // Unlock Clean View & Lock: all player overlays restore immediately
        composeRule.onNodeWithTag("unlock_playback_button").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("rail_save_button").assertIsDisplayed()
        composeRule.onNodeWithTag("rail_comments_button").assertIsDisplayed()
        composeRule.onNodeWithTag("rail_download_button").assertIsDisplayed()
        composeRule.onNodeWithTag("top_more_button").assertIsDisplayed()
        composeRule.onNodeWithTag("open_episodes_bar").assertIsDisplayed()
        composeRule.onNodeWithTag("player_seek_slider").assertIsDisplayed()
    }

    @Test
    fun profileScreen_rendersRedesignedPhoneLayoutAndPrimaryControls() {
        val (_, viewModel) = createIsolatedViewModel()

        composeRule.setContent {
            val uiState by viewModel.uiState.collectAsState()
            AuraStreamTheme {
                ProfileScreen(
                    uiState = uiState,
                    viewModel = viewModel
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("profile_screen_root").assertIsDisplayed()
        composeRule.onNodeWithTag("open_settings_button").assertIsDisplayed()
        composeRule.onNodeWithTag("vault_tab_history").assertIsDisplayed()
        composeRule.onNodeWithTag("vault_tab_favorites").assertIsDisplayed()
        composeRule.onNodeWithTag("vault_tab_watch_later").assertIsDisplayed()
        composeRule.onNodeWithTag("vault_tab_downloads").assertIsDisplayed()
    }

    @Test
    fun downloadsStudioScreen_rendersRedesignedPhoneLayoutAndSwitchesTabs() {
        val (_, viewModel) = createIsolatedViewModel()

        composeRule.setContent {
            val uiState by viewModel.uiState.collectAsState()
            AuraStreamTheme {
                DownloadsStudioScreen(
                    uiState = uiState,
                    viewModel = viewModel,
                    onBack = {}
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("downloads_studio_screen").assertIsDisplayed()
        composeRule.onNodeWithTag("downloads_back_button").assertIsDisplayed()
        composeRule.onNodeWithTag("downloads_search_toggle").assertIsDisplayed()
        composeRule.onNodeWithTag("downloads_batch_button").assertIsDisplayed()
        composeRule.onNodeWithTag("downloads_tab_downloaded").assertIsDisplayed()
        composeRule.onNodeWithTag("downloads_tab_queue").assertIsDisplayed().performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("downloads_tab_queue").assertIsDisplayed()
    }

    @Test
    fun preservedLazyListState_waitsForAsyncItemsBeforeRestoringScrollPosition() {
        val scrollStore = com.aurastream.app.ui.components.AuraScrollStateStore().apply {
            save("sub:async_scroll_test", 12, 24)
        }
        val itemsState = mutableStateOf<List<Int>>(emptyList())
        var capturedListState: androidx.compose.foundation.lazy.LazyListState? = null

        composeRule.setContent {
            CompositionLocalProvider(
                com.aurastream.app.ui.components.LocalAuraScrollStates provides scrollStore
            ) {
                val listState = com.aurastream.app.ui.components.rememberPreservedLazyListState("sub:async_scroll_test")
                capturedListState = listState
                val currentItems = itemsState.value
                LazyColumn(
                    state = listState,
                    modifier = Modifier.fillMaxSize()
                ) {
                    items(currentItems, key = { it }) { id ->
                        Box(modifier = Modifier.height(64.dp)) {
                            Text("Row $id")
                        }
                    }
                }
            }
        }
        composeRule.waitForIdle()

        // Async items arrive after initial empty frame: restoration must still occur cleanly
        composeRule.runOnUiThread {
            itemsState.value = (0 until 50).toList()
        }
        composeRule.waitForIdle()

        assertEquals(
            "Saved scroll index must restore once async items populate",
            12,
            capturedListState?.firstVisibleItemIndex
        )
        assertEquals(
            12 to 24,
            scrollStore.get("sub:async_scroll_test")
        )
    }

    @Test
    fun offlineVoiceDubber_assemblesWavAtomicallyWithoutTmpLeftovers() {
        val tempDir = java.nio.file.Files.createTempDirectory("aura_robo_dub_save").toFile()
        try {
            val episodeDir = com.aurastream.app.data.OfflineVoiceDubber.resolveEpisodeDir(tempDir, 777, 1).apply { mkdirs() }
            val outWav = com.aurastream.app.data.OfflineVoiceDubber.dubAudioFile(tempDir, 777, 1)
            val savedWav = com.aurastream.app.data.DubAudioTimelineProcessor.assembleSyncedDubWav(
                lines = listOf(com.aurastream.app.data.DubLine(100L, 900L, "Hello world", "F1")),
                synthesizedClips = listOf(ShortArray(12_000) { 12_000 }),
                totalDurationMs = 2_000L,
                outputWavFile = outWav
            )
            assertTrue(savedWav.exists() && savedWav.length() > 44L)
            assertTrue(episodeDir.listFiles()?.none { it.name.endsWith(".tmp") } == true)
            assertEquals(
                savedWav.absolutePath,
                com.aurastream.app.data.OfflineVoiceDubber.findSavedDubPath(tempDir, 777, 1)
            )
        } finally {
            tempDir.deleteRecursively()
        }
    }

    @Test
    fun settingsScreen_redesignedHubOpensAndClosesAiKeyPoolDialog() {
        val (_, viewModel) = createIsolatedViewModel()

        composeRule.setContent {
            val uiState by viewModel.uiState.collectAsState()
            AuraStreamTheme {
                SettingsScreen(
                    uiState = uiState,
                    viewModel = viewModel,
                    onBack = {}
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("settings_screen_root").assertIsDisplayed()
        composeRule.onNodeWithTag("settings_hero_ai_tile").assertIsDisplayed()
        composeRule.onNodeWithTag("settings_list")
            .performScrollToNode(hasTestTag("settings_ai_keys_entry_row"))
        composeRule.onNodeWithTag("settings_ai_keys_entry_row").assertIsDisplayed().performClick()
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("settings_ai_key_pool_dialog").assertIsDisplayed()
        composeRule.onNodeWithTag("gemini_key_pool_section").assertIsDisplayed()
        composeRule.onNodeWithTag("gemini_key_input").assertIsDisplayed()
        composeRule.onNodeWithTag("close_settings_ai_keys_button").performClick()
        composeRule.waitForIdle()
        composeRule.onAllNodesWithTag("settings_ai_key_pool_dialog").assertCountEquals(0)
    }

    @Test
    fun offlineVoiceDubber_parsesFlexibleTimestampsAndRescalesSeconds() {
        val rawJson = """
            {
              "dialogue": [
                {"start": "00:01.500", "end": "3.2s", "text": "Stay right there!", "speaker": "F1", "emotion": "angry"},
                {"start_ms": 4000, "end_ms": 5000, "text": "...", "speaker": "M1"},
                {"startTime": "00:00:06.000", "endTime": "00:00:08.500", "text": "I will explain everything.", "speaker": "M1", "emotion": "calm"}
              ]
            }
        """.trimIndent()
        val parsed = com.aurastream.app.data.OfflineVoiceDubber.parseDubLinesJson(rawJson)
        assertEquals(2, parsed.size)
        assertEquals(1500L, parsed[0].startMs)
        assertEquals(3200L, parsed[0].endMs)
        assertEquals("Stay right there!", parsed[0].text)
        assertEquals(6000L, parsed[1].startMs)
        assertEquals(8500L, parsed[1].endMs)

        // Verify seconds-scale outputs (e.g., 1..18 in a 30s chunk) rescale cleanly to milliseconds
        val secondsScaleLines = listOf(
            com.aurastream.app.data.DubLine(1L, 4L, "First line", "F1"),
            com.aurastream.app.data.DubLine(6L, 12L, "Second line", "M1"),
            com.aurastream.app.data.DubLine(14L, 18L, "Third line", "F1")
        )
        val anchored = com.aurastream.app.data.OfflineVoiceDubber.anchorChunkLines(
            rawLines = secondsScaleLines,
            chunkStartMs = 30_000L,
            chunkDurationMs = 30_000L
        )
        assertEquals(3, anchored.size)
        assertEquals(31_000L, anchored[0].startMs)
        assertEquals(34_000L, anchored[0].endMs)
        assertEquals(44_000L, anchored[2].startMs)
        assertEquals(48_000L, anchored[2].endMs)
    }

    @Test
    fun dubAudioTimelineProcessor_trimsLeadingGarbageBeforeAdtsSync() {
        val tempDir = java.nio.file.Files.createTempDirectory("aura_adts_trim_test").toFile()
        try {
            val aacFile = java.io.File(tempDir, "sample.aac")
            // Construct 5 leading garbage bytes + valid 16-byte ADTS frame 1 + ADTS frame 2 sync
            val payload = ByteArray(28)
            payload[0] = 0x11
            payload[1] = 0x22
            payload[2] = 0x33
            payload[3] = 0x44
            payload[4] = 0x55
            // Frame 1 at offset 5, frameLength = 16 bytes (0x010)
            payload[5] = 0xFF.toByte()
            payload[6] = 0xF1.toByte()
            payload[7] = 0x50.toByte()
            payload[8] = 0x80.toByte()
            payload[9] = 0x02.toByte() // bits 10..3 of frameLength=16 -> (16 >> 3) = 2
            payload[10] = 0x1F.toByte() // bits 2..0 = 0 + buffer fullness
            payload[11] = 0xFC.toByte()
            // Frame 2 sync at offset 5 + 16 = 21
            payload[21] = 0xFF.toByte()
            payload[22] = 0xF1.toByte()
            aacFile.writeBytes(payload)

            com.aurastream.app.data.DubAudioTimelineProcessor.trimLeadingBytesToAdtsSync(aacFile)
            val trimmed = aacFile.readBytes()
            assertEquals(23, trimmed.size)
            assertEquals(0xFF.toByte(), trimmed[0])
            assertEquals(0xF1.toByte(), trimmed[1])
        } finally {
            tempDir.deleteRecursively()
        }
    }

    @Test
    fun offlineVoicePack_andAcousticLipSyncSnappingWorkEndToEnd() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val tempDir = java.nio.file.Files.createTempDirectory("aura_offline_pack_test").toFile()
        try {
            // 1. Install compact Offline AI Voice & Lip-Sync Pack and verify disk persistence
            val installed = com.aurastream.app.data.OfflineVoicePackManager.installOfflineVoicePackSync(
                context = context,
                targetBytesOverride = 256 * 1024L
            )
            assertTrue(installed)
            assertTrue(com.aurastream.app.data.OfflineVoicePackManager.isOfflinePackReady(context))

            // 2. Build a 3-second 24kHz WAV file with a voiced speech burst from 800ms to 1800ms
            val sr = com.aurastream.app.data.DubAudioTimelineProcessor.OUTPUT_SAMPLE_RATE
            val totalSamples = sr * 3
            val voicedPcm = ShortArray(totalSamples) { idx ->
                val timeMs = (idx * 1000L) / sr
                if (timeMs in 800L..1800L) {
                    (kotlin.math.sin(2.0 * Math.PI * 210.0 * idx / sr) * 14_000.0).toInt().toShort()
                } else {
                    0
                }
            }
            val wavFile = File(tempDir, "chunk_0.wav")
            com.aurastream.app.data.DubAudioTimelineProcessor.assembleSyncedDubWav(
                lines = listOf(com.aurastream.app.data.DubLine(800L, 1800L, "Hello", "F1")),
                synthesizedClips = listOf(voicedPcm.copyOfRange((sr * 800) / 1000, (sr * 1800) / 1000)),
                totalDurationMs = 3_000L,
                outputWavFile = wavFile
            )

            // 3. Verify on-device Acoustic VAD segments the speech burst and diarizes female fundamental pitch (~210 Hz -> F1/F2)
            val parsedPcm = com.aurastream.app.data.DubAudioTimelineProcessor.parseWavToPcm24k(wavFile.readBytes())
            val segments = com.aurastream.app.data.DubAudioTimelineProcessor.detectSpeechSegmentsFromPcm(
                samples = parsedPcm,
                sampleRate = sr,
                chunkStartMs = 0L
            )
            assertTrue("Acoustic VAD must detect speech burst", segments.isNotEmpty())
            assertTrue("210 Hz voiced burst must classify as female speaker", segments.first().speaker.startsWith("F"))

            // 4. Verify acoustic speech envelope snapping pulls an early 600ms subtitle start onto the real ~800ms vocal onset
            val extracted = com.aurastream.app.data.DubAudioTimelineProcessor.ExtractedAudioChunks(
                chunks = listOf(
                    com.aurastream.app.data.DubAudioTimelineProcessor.TimelineAudioChunk(
                        file = wavFile,
                        mimeType = "audio/wav",
                        startMs = 0L,
                        durationMs = 3_000L
                    )
                ),
                totalDurationMs = 3_000L
            )
            val unsnapped = listOf(com.aurastream.app.data.DubLine(600L, 1950L, "Wait right there.", "F1"))
            val snapped = com.aurastream.app.data.DubAudioTimelineProcessor.snapLinesToAcousticSpeechEnvelope(
                lines = unsnapped,
                extracted = extracted
            )
            assertEquals(1, snapped.size)
            assertTrue("Snapped startMs (${snapped[0].startMs}) must align near 800ms onset", snapped[0].startMs in 760L..850L)

            // 5. Verify genre-aware offline script synthesis reuses cached chunk PCM without re-decoding
            assertEquals(
                com.aurastream.app.data.OfflineVoicePackManager.DramaTheme.CEO_BILLIONAIRE,
                com.aurastream.app.data.OfflineVoicePackManager.classifyDramaTheme("The Billionaire CEO's Secret Heiress")
            )
            val offlineScript = com.aurastream.app.data.OfflineVoicePackManager.synthesizeOfflineTimedScriptFromAudio(
                extracted = extracted,
                episodeTitle = "The Billionaire CEO's Secret Heiress",
                tempDir = tempDir
            )
            assertTrue("Offline AI script generator must produce timed English dialogue lines", offlineScript.isNotEmpty())
            assertTrue("Decoded 24kHz PCM must be cached on TimelineAudioChunk for zero duplicate transcoding", extracted.chunks.first().cachedPcm24k != null)

            // 6. Verify bidirectional WSOLA expands a short 1.0s clip when speedFactor = 0.85
            val oneSecClip = ShortArray(sr) { i ->
                (kotlin.math.sin(2.0 * Math.PI * 180.0 * i / sr) * 10_000.0).toInt().toShort()
            }
            val expanded = com.aurastream.app.data.DubAudioTimelineProcessor.timeScaleWsola(
                pcm = oneSecClip,
                speedFactor = 0.85,
                sampleRate = sr
            )
            assertTrue("Bidirectional WSOLA with speedFactor=0.85 must expand clip length", expanded.size > (sr * 1.10).toInt())
        } finally {
            com.aurastream.app.data.OfflineVoicePackManager.removeOfflineVoicePack(context)
            tempDir.deleteRecursively()
        }
    }
}
