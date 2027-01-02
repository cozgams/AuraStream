package com.aurastream.app

import android.content.Context
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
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
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToKey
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
        com.aurastream.app.ui.components.DefaultAuraScrollStateStore.clearAll()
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

            // Verify defaults and toggle Picture-in-Picture, Instant Episode Pre-Buffering + 1-Episode Home Mode
            assertTrue(viewModel.uiState.value.pictureInPictureEnabled)
            assertTrue(viewModel.uiState.value.nextEpisodePreload)
            assertFalse(viewModel.uiState.value.stopAfterOneEp)

            composeRule.onNodeWithTag("settings_list").performScrollToNode(hasTestTag("settings_pip_switch"))
            composeRule.onNodeWithTag("settings_pip_switch")
                .assertIsDisplayed()
                .performClick()
            composeRule.waitForIdle()
            assertFalse("Picture-in-Picture switch should toggle off", viewModel.uiState.value.pictureInPictureEnabled)
            composeRule.onNodeWithTag("settings_pip_switch").performClick()
            composeRule.waitForIdle()
            assertTrue("Picture-in-Picture switch should toggle back on", viewModel.uiState.value.pictureInPictureEnabled)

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
        assertTrue(
            "Registered member session must carry an AS-XXXXXXXX User ID",
            startedSession?.resolvedUserId()?.matches(Regex("^AS-[A-Z0-9]{8}$")) == true
        )

        // Verify Guest sign-in button has been removed from AuthScreen
        composeRule.onNodeWithTag("guest_sign_in_button").assertDoesNotExist()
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
        composeRule.onNodeWithTag("profile_downloads_card").assertIsDisplayed()
        composeRule.onNodeWithTag("profile_history_view_all").assertIsDisplayed()

        // Verify Download Folder card is positioned above the History section
        val downloadsBottom = composeRule.onNodeWithTag("profile_downloads_card").fetchSemanticsNode().boundsInRoot.bottom
        val historyTop = composeRule.onNodeWithTag("profile_history_view_all").fetchSemanticsNode().boundsInRoot.top
        assertTrue(
            "Expected Download Folder card ($downloadsBottom) to appear above History ($historyTop)",
            downloadsBottom <= historyTop + 1f
        )

        composeRule.onNodeWithTag("profile_lazy_column").performScrollToKey("profile_library_hub")
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("profile_reminders_see_all").assertIsDisplayed()
        composeRule.onNodeWithTag("profile_favorites_row").assertIsDisplayed()
        composeRule.onNodeWithTag("profile_watch_later_row").assertIsDisplayed()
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
    fun settingsScreen_redesignedHubOpensAndClosesSystemHealthDialog() {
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
        composeRule.onNodeWithTag("settings_hero_network_tile").assertIsDisplayed()
        composeRule.onNodeWithTag("settings_hero_storage_tile").assertIsDisplayed()
        composeRule.onNodeWithTag("settings_hero_update_tile").assertIsDisplayed()
        composeRule.onNodeWithTag("settings_list")
            .performScrollToNode(hasTestTag("settings_system_health_button"))
        composeRule.onNodeWithTag("settings_system_health_button").assertIsDisplayed().performClick()
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("system_health_dialog").assertIsDisplayed()
        composeRule.onNodeWithTag("close_system_health_button").performClick()
        composeRule.waitForIdle()
        composeRule.onAllNodesWithTag("system_health_dialog").assertCountEquals(0)
    }

    @Test
    fun startupPreloader_rendersBrightLightPaletteAndCyclesTipsOnTap() {
        composeRule.setContent {
            AuraStreamTheme(themePreference = com.aurastream.app.data.ThemePreference.LIGHT) {
                com.aurastream.app.ui.components.AuraCinemaStartupPreloader()
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("aura_cinema_startup_preloader").assertIsDisplayed()
        composeRule.onNodeWithTag("startup_guidance_tip_card").assertIsDisplayed()
        composeRule.onNodeWithText("Keep Watching in Picture-in-Picture", substring = true).assertIsDisplayed()
        composeRule.onNodeWithTag("startup_guidance_tip_card").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithText("2x Speed Hold & Instant 10s Seek", substring = true).assertIsDisplayed()
    }

    @Test
    fun v01320_interactiveSubtitleOverlayRendersPrecomputedActiveCueWhenActivePosIsZero() {
        val track = com.aurastream.app.data.EpisodeSubtitleTrack(
            videoId = 42,
            epNum = 1,
            detectedLanguage = "Mandarin",
            cues = listOf(
                com.aurastream.app.data.SubtitleCue(
                    startMs = 5_000L,
                    endMs = 9_000L,
                    text = "Hello world"
                )
            ),
            isGenerating = false,
            isPartial = false
        )
        composeRule.setContent {
            AuraStreamTheme(themePreference = com.aurastream.app.data.ThemePreference.LIGHT) {
                Box(modifier = Modifier.fillMaxSize()) {
                    com.aurastream.app.ui.components.InteractiveSubtitleOverlay(
                        subtitleTrack = track,
                        activePosMs = 0L,
                        cleanViewMode = false,
                        cinemaShadow = androidx.compose.ui.graphics.Shadow.None,
                        ccTextScale = 1.0f,
                        ccStyle = com.aurastream.app.data.CcStyle.STUDIO,
                        ccPosX = 0.5f,
                        ccPosY = 0.8f,
                        bottomDockOffset = 48.dp,
                        precomputedActiveCue = track.cues.first(),
                        usePrecomputedActiveCue = true,
                        onGestureActiveChanged = {},
                        onCommitTransform = { _, _, _ -> },
                        onResetTransform = {}
                    )
                }
            }
        }
        composeRule.waitForIdle()
        composeRule.onNodeWithText("Hello world").assertIsDisplayed()
    }

    @Test
    fun v01320_interactiveSubtitleOverlayTransitionsCuesDynamicallyWithZeroActivePos() {
        val cue1 = com.aurastream.app.data.SubtitleCue(5_000L, 8_000L, "First spoken line")
        val cue2 = com.aurastream.app.data.SubtitleCue(12_000L, 15_000L, "Second spoken line")
        val track = com.aurastream.app.data.EpisodeSubtitleTrack(
            videoId = 43,
            epNum = 1,
            detectedLanguage = "Mandarin",
            cues = listOf(cue1, cue2),
            isGenerating = false,
            isPartial = false
        )
        val liveCue = mutableStateOf<com.aurastream.app.data.SubtitleCue?>(cue1)
        composeRule.setContent {
            AuraStreamTheme(themePreference = com.aurastream.app.data.ThemePreference.LIGHT) {
                Box(modifier = Modifier.fillMaxSize()) {
                    com.aurastream.app.ui.components.InteractiveSubtitleOverlay(
                        subtitleTrack = track,
                        activePosMs = 0L,
                        cleanViewMode = false,
                        cinemaShadow = androidx.compose.ui.graphics.Shadow.None,
                        ccTextScale = 1.0f,
                        ccStyle = com.aurastream.app.data.CcStyle.STUDIO,
                        ccPosX = 0.5f,
                        ccPosY = 0.8f,
                        bottomDockOffset = 48.dp,
                        precomputedActiveCue = liveCue.value,
                        usePrecomputedActiveCue = true,
                        onGestureActiveChanged = {},
                        onCommitTransform = { _, _, _ -> },
                        onResetTransform = {}
                    )
                }
            }
        }
        composeRule.waitForIdle()
        composeRule.onNodeWithText("First spoken line").assertIsDisplayed()

        composeRule.runOnIdle { liveCue.value = null }
        composeRule.waitForIdle()
        composeRule.onAllNodesWithTag("youtube_cc_cue_text").assertCountEquals(0)

        composeRule.runOnIdle { liveCue.value = cue2 }
        composeRule.waitForIdle()
        composeRule.onNodeWithText("Second spoken line").assertIsDisplayed()
    }

    @Test
    fun v01320_forcedAdBreakOverlayRendersFullAndPipModesWithoutClickableBackdrop() {
        val prevOverride = com.aurastream.app.data.AuraAdsManager.testAdsEnabledOverride
        val prevOffline = com.aurastream.app.data.AuraAdsManager.isOfflineOnlyMode
        try {
            com.aurastream.app.data.AuraAdsManager.isOfflineOnlyMode = false
            com.aurastream.app.data.AuraAdsManager.testAdsEnabledOverride = true
            val state = com.aurastream.app.data.ForcedAdBreakState(
                sessionId = 99L,
                trigger = com.aurastream.app.data.ForcedAdTrigger.EPISODE_TRANSITION,
                smartlinkUrl = "https://example.invalid/offer",
                totalSeconds = 5,
                remainingSeconds = 4,
                externalBrowserOpened = true,
                startedAtMs = System.currentTimeMillis()
            )
            val pipState = mutableStateOf(false)
            composeRule.setContent {
                AuraStreamTheme(themePreference = com.aurastream.app.data.ThemePreference.DARK) {
                    com.aurastream.app.ui.components.AuraForcedAdBreakOverlay(
                        state = state,
                        isInPipMode = pipState.value
                    )
                }
            }
            composeRule.waitForIdle()
            composeRule.onNodeWithTag("aura_forced_ad_overlay").assertIsDisplayed()
            composeRule.onNodeWithTag("forced_ad_countdown_label").assertIsDisplayed()
            val overlayNode = composeRule.onNodeWithTag("aura_forced_ad_overlay").fetchSemanticsNode()
            org.junit.Assert.assertFalse(
                "Forced ad backdrop must not expose an unlabeled OnClick action to TalkBack",
                overlayNode.config.contains(androidx.compose.ui.semantics.SemanticsActions.OnClick)
            )

            composeRule.runOnIdle { pipState.value = true }
            composeRule.waitForIdle()
            composeRule.onNodeWithTag("aura_forced_ad_pip_overlay").assertIsDisplayed()
            composeRule.onNodeWithText("4s").assertIsDisplayed()
            composeRule.onNodeWithText("Resuming in 4s").assertIsDisplayed()
        } finally {
            com.aurastream.app.data.AuraAdsManager.isOfflineOnlyMode = prevOffline
            com.aurastream.app.data.AuraAdsManager.testAdsEnabledOverride = prevOverride
        }
    }

    @Test
    fun v01321_profileGuestViewerDoesNotTruncateAt360dp() {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        val accountKey = com.aurastream.app.data.LocalAccountStore.computeEmailAccountKey("member360@aurastream.test")
        val repo = com.aurastream.app.data.AuraRepository(
            context = null,
            prefs = ctx.getSharedPreferences("v01321_prof_${System.nanoTime()}", Context.MODE_PRIVATE),
            accountKey = accountKey
        )
        val vm = com.aurastream.app.ui.AuraViewModel(
            repository = repo,
            authMode = com.aurastream.app.data.AuthMode.EMAIL,
            accountDisplayName = "Aura Member",
            accountEmail = "member360@aurastream.test",
            accountUserId = com.aurastream.app.data.LocalAccountStore.computePublicUserId(accountKey)
        )
        try {
            val initialState = vm.uiState.value
            composeRule.setContent {
                AuraStreamTheme(themePreference = com.aurastream.app.data.ThemePreference.LIGHT) {
                    androidx.compose.foundation.layout.Box(
                        modifier = androidx.compose.ui.Modifier.width(360.dp)
                    ) {
                        com.aurastream.app.ui.screens.ProfileScreen(
                            uiState = initialState,
                            viewModel = vm
                        )
                    }
                }
            }
            composeRule.waitForIdle()
            composeRule.onNodeWithText("Aura Member").assertIsDisplayed()
            composeRule.onNodeWithText("MEMBER").assertIsDisplayed()
            composeRule.onNodeWithTag("profile_user_id_pill").assertIsDisplayed()
        } finally {
            vm.prepareForSignOut()
        }
    }
}
