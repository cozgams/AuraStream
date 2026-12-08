package com.aurastream.app

import android.content.SharedPreferences
import androidx.lifecycle.ViewModelStore
import com.aurastream.app.data.*
import com.aurastream.app.ui.AuraViewModel
import com.aurastream.app.ui.HomeFeedFilter
import com.aurastream.app.ui.PrimaryTab
import com.aurastream.app.ui.SubScreen
import com.aurastream.app.ui.components.AuraScrollStateStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import kotlinx.serialization.json.Json
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import java.io.File
import java.net.InetAddress
import java.net.ServerSocket
import java.nio.file.Files
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

class AuraPlatformFeatureTests {

    @Before
    fun setUp() {
        AuraApiClient.resetLine()
        AuraApiClient.clearApiCache()
        AuraApiClient.autoLineFailover = true
        AuraApiClient.strictSecurity = false
        AuraApiClient.preferHevc = true
    }

    @After
    fun tearDown() {
        AuraApiClient.resetLine()
        AuraApiClient.clearApiCache()
        AuraApiClient.autoLineFailover = true
        AuraApiClient.strictSecurity = false
        AuraApiClient.preferHevc = true
    }

    @Test
    fun localAccountStore_handlesGuestEmailRegistrationSignInPasswordResetAndRemoval() {
        val prefs = InMemorySharedPreferences()
        val store = LocalAccountStore(prefs)

        assertNull(store.loadActiveSession())

        val guest = store.startGuestSession("Movie Lover")
        assertEquals(AuthMode.GUEST, guest.mode)
        assertEquals(LocalAccountStore.GUEST_ACCOUNT_KEY, guest.accountKey)
        assertEquals("Movie Lover", store.loadActiveSession()?.displayName)

        // Update guest name
        val renamedGuest = store.updateDisplayName(guest, "Night Viewer")
        assertEquals("Night Viewer", renamedGuest.displayName)
        assertEquals("Night Viewer", store.loadActiveSession()?.displayName)

        // Reject malformed email & weak/long password
        assertTrue(store.registerEmailAccount("Alice", "bad-email", "StrongPass1").isFailure)
        assertTrue(store.registerEmailAccount("Alice", "alice@example.com", "short").isFailure)
        assertTrue(store.registerEmailAccount("Alice", "alice@example.com", "a".repeat(129)).isFailure)

        // Successful registration
        val registered = store.registerEmailAccount("Alice Cooper", "  Alice.Cooper@Example.COM ", "SecretPass99")
        assertTrue(registered.isSuccess)
        val emailSession = registered.getOrThrow()
        assertEquals(AuthMode.EMAIL, emailSession.mode)
        assertEquals("alice.cooper@example.com", emailSession.email)
        assertEquals("Alice Cooper", emailSession.displayName)
        assertTrue(emailSession.accountKey.startsWith("email_"))

        // Duplicate registration rejected
        assertTrue(store.registerEmailAccount("Alice 2", "alice.cooper@example.com", "AnotherPass1").isFailure)

        // Wrong password & unknown email rejected
        assertTrue(store.signInEmailAccount("alice.cooper@example.com", "WrongPass99").isFailure)
        assertTrue(store.signInEmailAccount("nobody@example.com", "SecretPass99").isFailure)

        // Email prefix alone must NOT bypass display-name check on password reset
        assertTrue(
            "Resetting password with email prefix instead of registered displayName must fail",
            store.resetPasswordWithDisplayName("alice.cooper@example.com", "alice.cooper", "NewPass123").isFailure
        )

        // Exact registered displayName (case-insensitive) succeeds
        val resetResult = store.resetPasswordWithDisplayName(
            "ALICE.COOPER@example.com",
            "alice cooper",
            "ResetPass88"
        )
        assertTrue(resetResult.isSuccess)
        assertTrue(store.signInEmailAccount("alice.cooper@example.com", "SecretPass99").isFailure)
        assertTrue(store.signInEmailAccount("alice.cooper@example.com", "ResetPass88").isSuccess)

        // Saved accounts listing and removal
        assertEquals(1, store.listSavedEmailAccounts().size)
        assertTrue(store.removeSavedEmailAccount("alice.cooper@example.com"))
        assertNull("Removing active email account must clear active session", store.loadActiveSession())
        assertTrue(store.listSavedEmailAccounts().isEmpty())
        assertFalse(store.removeSavedEmailAccount("alice.cooper@example.com"))

        // Google account key sanitization
        val gKey = LocalAccountStore.computeGoogleAccountKey("uid/123?abc_XYZ-9")
        assertEquals("google_uid123abc_XYZ-9", gKey)
    }

    @Test
    fun auraRepository_handlesPersistenceMigrationMergeAndAutoCapacityEstimation() {
        val prefs = InMemorySharedPreferences()
        val mediaRoot = Files.createTempDirectory("aura_repo_media").toFile()
        try {
            // 1. Corrupt legacy JSON recovers cleanly without crashing
            prefs.edit().putString("vault_json_v3", "{not-valid-json").apply()
            val repo = AuraRepository(null, prefs, mediaDirOverride = mediaRoot, accountKey = "email_test1")
            val emptyState = repo.loadVaultState()
            assertTrue(emptyState.likes.isEmpty())

            // 2. Valid offline MP4 vs missing offline MP4 during load & merge
            val validFile = File(mediaRoot, "101_ep1/episode.mp4").apply {
                parentFile?.mkdirs()
                writeBytes(ByteArray(2048) { 1 })
            }
            val missingPath = "file://${File(mediaRoot, "101_ep2/episode.mp4").absolutePath}"
            val validPath = "file://${validFile.absolutePath}"

            val sourceKey = "guest_local"
            val sourceRepo = AuraRepository(null, prefs, mediaDirOverride = mediaRoot, accountKey = sourceKey)
            val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }
            val brokenTarget = PersistedVaultState(
                likes = setOf(10),
                offlineEpisodes = listOf(
                    OfflineEpisode(101, 1, "Broken Target Entry", "Ep 1", "", missingPath, 100L),
                    OfflineEpisode(101, 1, "Fallback", "Ep 1", "", missingPath, 100L)
                ),
                history = listOf(WatchProgress(101, 1, 20, 100, 500L, "Drama", ""))
            )
            // Persist target directly so broken entry hasn't been pruned yet
            prefs.edit().putString(
                "vault_json_v3_email_test1",
                json.encodeToString(PersistedVaultState.serializer(), brokenTarget)
            ).apply()

            sourceRepo.saveVaultState(
                PersistedVaultState(
                    favs = setOf(101),
                    offlineEpisodes = listOf(
                        OfflineEpisode(101, 1, "Valid Source Entry", "Ep 1", "", validPath, 2048L)
                    ),
                    history = listOf(WatchProgress(101, 2, 80, 100, 900L, "Drama", "")),
                    searchHist = listOf("revenge", "ceo")
                )
            )

            repo.mergeFromAccount(sourceKey)
            val merged = repo.loadVaultState()
            assertTrue(merged.likes.contains(10))
            assertTrue(merged.favs.contains(101))
            assertEquals("Valid Source Entry must not be shadowed by invalid entry", 1, merged.offlineEpisodes.size)
            assertEquals(validPath, merged.offlineEpisodes.first().videoUrl)
            assertEquals("Newest watch progress should win on merge", 2, merged.history.first().ep)
            assertEquals(listOf("revenge", "ceo"), merged.searchHist)

            // 3. DownloadQuality.AUTO uses preferHevc preference accurately
            AuraApiClient.preferHevc = true
            assertEquals(
                AuraRepository.DEFAULT_HEVC_EPISODE_BYTES,
                AuraRepository.estimateAverageEpisodeBytes(DownloadQuality.AUTO)
            )
            AuraApiClient.preferHevc = false
            assertEquals(
                AuraRepository.DEFAULT_STANDARD_EPISODE_BYTES,
                AuraRepository.estimateAverageEpisodeBytes(DownloadQuality.AUTO)
            )

            // 4. Directory measurement works accurately
            assertEquals(2048L, repo.measureDirectoryBytes(mediaRoot))
        } finally {
            mediaRoot.deleteRecursively()
        }
    }

    @Test
    fun auraApiClient_parsesSubtitlesCdnAuthAndSecurityLineRules() {
        val playbackPayload = """
            {
              "episode": {
                "ep_num": 5,
                "declaredDuration": 180,
                "title": "战神归来",
                "streams": {
                  "main": "/hls/5/main.m3u8",
                  "hevc": "/hls/5/hevc.m3u8"
                },
                "subtitles": [
                  {"start": 1.0, "end": 4.5, "text": "Hold the line!"},
                  {"start": 5.0, "text": "Backup has arrived."}
                ],
                "cdn": {
                  "authKey": "X-Auth-Token",
                  "authValue": "tok_9988"
                }
              }
            }
        """.trimIndent()

        AuraApiClient.preferHevc = true
        val parsed = AuraApiClient.parsePlaybackJson(5001, 1, playbackPayload)
        assertNotNull(parsed)
        assertEquals(5, parsed!!.epNum)
        assertEquals(180, parsed.duration)
        assertEquals("Return of the God of War", parsed.title)
        val node1 = com.aurastream.app.data.AuraSecurityGuard.resolveUpstreamNode1Url()
        assertEquals("$node1/hls/5/hevc.m3u8", parsed.videoUrl)
        assertEquals("$node1/hls/5/main.m3u8", parsed.fallbackVideoUrl)
        assertEquals("tok_9988", parsed.headers["X-Auth-Token"])
        assertEquals(2, parsed.subtitles.size)
        assertEquals(4.5f, parsed.subtitles[0].endSec, 0.01f)
        assertEquals(8.0f, parsed.subtitles[1].endSec, 0.01f)

        // Strict security rejects insecure http:// custom lines while accepting https://
        AuraApiClient.strictSecurity = true
        AuraApiClient.setLine("http://insecure.example.com", custom = true)
        assertEquals(AuraApiClient.DEFAULT_BASE, AuraApiClient.currentBase)

        AuraApiClient.setLine("https://mirror.example.com/", custom = true)
        assertEquals("https://mirror.example.com", AuraApiClient.currentBase)
        assertTrue(AuraApiClient.isCustomLine)
        assertTrue(AuraApiClient.availableLines().any { it.url == "https://mirror.example.com" })

        AuraApiClient.setProxyConfig(ProxyMode.CUSTOM, "127.0.0.1:8888")
        assertEquals(ProxyMode.CUSTOM, AuraApiClient.proxyMode)
        assertEquals("127.0.0.1:8888", AuraApiClient.customProxyUrl)
        AuraApiClient.setProxyConfig(ProxyMode.SYSTEM, "")
    }

    @Test
    fun formattingAndRankerEdgeCases_behaveDeterministically() {
        val prev = Locale.getDefault()
        try {
            Locale.setDefault(Locale.FRANCE)
            assertEquals("1.5M", AuraApiClient.formatCount(1_500_000))
            assertEquals("2.4K", AuraApiClient.formatCount(2_400))
            assertEquals("1:05", AuraApiClient.formatTime(65))
            assertEquals("1.5 MB", AuraApiClient.formatBytes((1.5 * 1024 * 1024).toLong()))
        } finally {
            Locale.setDefault(prev)
        }

        // Empty affinities still deduplicates cleanly without reordering randomly
        val items = listOf(
            VideoCard(id = 1, title = "One", cover = ""),
            VideoCard(id = 2, title = "Two", cover = ""),
            VideoCard(id = 1, title = "One Dup", cover = ""),
            VideoCard(id = 3, title = "Three", cover = "")
        )
        val ranked = LocalTasteRanker.rankForYou(items, emptySet(), emptySet(), emptyList(), emptyMap())
        assertEquals(listOf(1, 2, 3), ranked.map { it.id })

        // Decryptor safely passes through empty bytes without crashing
        assertEquals(0, AesImageDecryptor.decryptCoverBytes(ByteArray(0)).size)
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun auraViewModel_managesCollectionsSettingsOfflineIntegrityAndAutoDeleteWatched() = runBlocking {
        Dispatchers.setMain(Dispatchers.Unconfined)
        val mediaRoot = Files.createTempDirectory("aura_vm_media").toFile()
        val prefs = InMemorySharedPreferences()
        val vmStore = ViewModelStore()

        try {
            val ep1File = File(mediaRoot, "8801_ep1/episode.mp4").apply {
                parentFile?.mkdirs()
                writeBytes(ByteArray(2048) { 0x1A })
            }
            val ep2File = File(mediaRoot, "8801_ep2/episode.mp4").apply {
                parentFile?.mkdirs()
                writeBytes(ByteArray(2048) { 0x2B })
            }
            val missingFilePath = "file://${File(mediaRoot, "8801_ep3/episode.mp4").absolutePath}"

            val repo = AuraRepository(null, prefs, mediaDirOverride = mediaRoot, accountKey = "vm_test")
            repo.saveVaultState(
                PersistedVaultState(
                    autoDeleteWatched = true,
                    offlineEpisodes = listOf(
                        OfflineEpisode(8801, 1, "Return of the Legend", "Ep 1", "", "file://${ep1File.absolutePath}", 2048L),
                        OfflineEpisode(8801, 2, "Return of the Legend", "Ep 2", "", "file://${ep2File.absolutePath}", 2048L),
                        OfflineEpisode(8801, 3, "Return of the Legend", "Ep 3", "", missingFilePath, 2048L)
                    )
                )
            )
            // Also create an orphaned dir that should be swept cleanly by ViewModel init
            val orphanDir = File(mediaRoot, "9999_ep9").apply {
                mkdirs()
                File(this, "stale.tmp").writeBytes(ByteArray(128))
            }

            val vm = AuraViewModel(
                repository = repo,
                cloudRepository = null,
                currentUserId = "",
                authMode = AuthMode.GUEST,
                accountDisplayName = "Tester"
            )
            vmStore.put("test_vm", vm)
            for (attempt in 0 until 20) {
                if (!orphanDir.exists()) break
                delay(50)
            }

            // Startup pruned missing ep3 and kept verified ep1 + ep2
            assertEquals(2, vm.uiState.value.offlineEpisodes.size)
            assertEquals(setOf(8801 to 1, 8801 to 2), vm.uiState.value.verifiedOfflineKeys)
            assertEquals(listOf(1, 2), vm.playableOfflineEpisodesForVideo(8801))
            assertEquals(2, vm.nextOfflineEpisode(8801, 1))
            assertFalse("Orphan directory must be swept on startup", orphanDir.exists())

            val drama = VideoCard(id = 8801, title = "Return of the Legend", cover = "", episodeCount = 3)

            // Collections & Playback Settings
            vm.toggleLike(drama.id)
            vm.toggleFavorite(drama)
            vm.toggleWatchLater(drama)
            vm.toggleFollowAuthor(42, "AuroraMedia")
            vm.setThemePreference(ThemePreference.DARK)
            vm.setAccentColor(AccentColor.CYAN)
            vm.setDownloadQuality(DownloadQuality.AUTO)
            vm.setStreamQualityMode(StreamQualityMode.HIGH)
            vm.setPlaybackSpeed(1.5f)
            vm.toggleMute()
            vm.setAutoSkipIntro(15)
            vm.setAudioSyncOffset(-100)
            vm.setUseEnglishDubAudio(false)
            vm.setAutoDubOfflineVideos(false)

            val st = vm.uiState.value
            assertTrue(st.likes.contains(8801))
            assertTrue(st.favs.contains(8801))
            assertTrue(st.watchLater.contains(8801))
            assertTrue(st.follows.contains(42))
            assertEquals(ThemePreference.DARK, st.themePreference)
            assertEquals(AccentColor.CYAN, st.accentColor)
            assertEquals(DownloadQuality.AUTO, st.downloadQuality)
            assertEquals(StreamQualityMode.HIGH, st.streamQualityMode)
            assertEquals(1.5f, st.playbackSpeed, 0.01f)
            assertTrue(st.isMuted)
            assertEquals(15, st.autoSkipIntroSec)
            assertEquals(-100, st.audioSyncOffsetMs)
            assertFalse(st.useEnglishDubAudio)
            assertFalse(st.autoDubOfflineVideos)

            // Record progress and verify resume position lookup
            vm.recordWatchProgress(drama, epNum = 2, positionSec = 42, durationSec = 120)
            assertEquals(42, vm.getResumePositionSec(8801, 2))
            assertEquals(0, vm.getResumePositionSec(8801, 1))

            // Jumping forward from Ep 1 before watching >=85% or jumping backward must NOT delete offline files
            vm.selectEpisode(drama, epNum = 3)
            assertTrue("Ep 1 must stay if skipped before finishing", vm.uiState.value.verifiedOfflineKeys.contains(8801 to 1))
            vm.selectEpisode(drama, epNum = 1)
            assertTrue("Ep 2 must stay when jumping backward to Ep 1", vm.uiState.value.verifiedOfflineKeys.contains(8801 to 2))

            // Watching >=95% of Ep 1 must keep the active file playable until advancing to the next episode
            vm.onPlaybackProgress(drama, epNum = 1, positionSec = 58, durationSec = 60)
            assertEquals(2, vm.uiState.value.offlineEpisodes.size)
            assertTrue(vm.uiState.value.verifiedOfflineKeys.contains(8801 to 1))

            // Advancing away triggers autoDeleteWatched removal + file cleanup for Ep 1 while keeping Ep 2
            vm.onOfflineEpisodeCompletedAndAdvanced(8801, 1)
            assertEquals(1, vm.uiState.value.offlineEpisodes.size)
            assertFalse(vm.uiState.value.verifiedOfflineKeys.contains(8801 to 1))
            assertTrue(vm.uiState.value.verifiedOfflineKeys.contains(8801 to 2))

            // Delete remaining series removes disk files & verified keys
            vm.deleteOfflineSeries(8801)
            for (attempt in 0 until 20) {
                if (!ep2File.exists()) break
                delay(50)
            }
            assertTrue(vm.uiState.value.offlineEpisodes.isEmpty())
            assertTrue(vm.uiState.value.verifiedOfflineKeys.isEmpty())
            assertFalse(ep2File.exists())

            // History removal & Navigation backstack
            vm.removeWatchHistoryItem(8801)
            assertTrue(vm.uiState.value.history.isEmpty())

            vm.pushSubScreen(SubScreen.Downloads(0))
            assertEquals(1, vm.uiState.value.subScreenStack.size)
            assertTrue(vm.popSubScreen())
            assertTrue(vm.uiState.value.subScreenStack.isEmpty())
            vm.selectTab(PrimaryTab.SEARCH)
            assertEquals(PrimaryTab.SEARCH, vm.uiState.value.activeTab)
        } finally {
            vmStore.clear()
            delay(200)
            Dispatchers.resetMain()
            mediaRoot.deleteRecursively()
        }
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun auraViewModel_homeFiltersPaginationGuardsEpisodeResolutionAndClearWatchLater() = runBlocking {
        Dispatchers.setMain(Dispatchers.Unconfined)
        val running = AtomicBoolean(true)
        val executor = Executors.newCachedThreadPool()
        val server = ServerSocket(0, 50, InetAddress.getByName("127.0.0.1"))
        val port = server.localPort
        val requestedPaths = ConcurrentHashMap.newKeySet<String>()

        executor.submit {
            while (running.get()) {
                val socket = runCatching { server.accept() }.getOrNull() ?: break
                executor.submit {
                    socket.use { s ->
                        val input = s.getInputStream().bufferedReader()
                        val requestLine = input.readLine() ?: return@use
                        var contentLength = 0
                        while (true) {
                            val header = input.readLine() ?: break
                            if (header.isEmpty()) break
                            if (header.startsWith("Content-Length:", ignoreCase = true)) {
                                contentLength = header.substringAfter(":").trim().toIntOrNull() ?: 0
                            }
                        }
                        if (contentLength > 0) {
                            val buf = CharArray(contentLength)
                            var read = 0
                            while (read < contentLength) {
                                val n = input.read(buf, read, contentLength - read)
                                if (n < 0) break
                                read += n
                            }
                        }
                        val target = requestLine.split(" ").getOrNull(1).orEmpty()
                        if (target.isNotBlank()) requestedPaths.add(target)
                        val body = """{"items":[]}"""
                        val status = if (target.startsWith("/api/edge/request") || target.startsWith("/api/playback/request")) {
                            "404 Not Found"
                        } else {
                            "200 OK"
                        }
                        val bytes = if (status.startsWith("200")) body.toByteArray(Charsets.UTF_8) else ByteArray(0)
                        val resp = buildString {
                            append("HTTP/1.1 $status\r\n")
                            append("Content-Type: application/json\r\n")
                            append("Content-Length: ${bytes.size}\r\n")
                            append("Connection: close\r\n\r\n")
                        }.toByteArray(Charsets.UTF_8)
                        val out = s.getOutputStream()
                        out.write(resp)
                        out.write(bytes)
                        out.flush()
                    }
                }
            }
        }

        val mediaRoot = Files.createTempDirectory("aura_page_media").toFile()
        val prefs = InMemorySharedPreferences()
        val vmStore = ViewModelStore()

        suspend fun awaitUntil(timeoutMs: Long = 12_000L, predicate: () -> Boolean) {
            val start = System.currentTimeMillis()
            while (!predicate() && System.currentTimeMillis() - start < timeoutMs) {
                delay(25)
            }
            assertTrue("Timed out waiting for ViewModel state transition", predicate())
        }

        try {
            AuraApiClient.setLine("http://127.0.0.1:$port", custom = true)
            val ep2File = File(mediaRoot, "7701_ep2/episode.mp4").apply {
                parentFile?.mkdirs()
                writeBytes(ByteArray(2048) { 0x33 })
            }
            val ep4File = File(mediaRoot, "7701_ep4/episode.mp4").apply {
                parentFile?.mkdirs()
                writeBytes(ByteArray(2048) { 0x44 })
            }

            val repo = AuraRepository(null, prefs, mediaDirOverride = mediaRoot, accountKey = "page_test")
            repo.saveVaultState(
                PersistedVaultState(
                    customBaseLineUrl = "http://127.0.0.1:$port",
                    watchLater = setOf(7701, 7702),
                    favs = setOf(7701),
                    likes = setOf(7701),
                    offlineEpisodes = listOf(
                        OfflineEpisode(7701, 2, "Sample Series", "Ep 2", "", "file://${ep2File.absolutePath}", 2048L),
                        OfflineEpisode(7701, 4, "Sample Series", "Ep 4", "", "file://${ep4File.absolutePath}", 2048L)
                    )
                )
            )

            val vm = AuraViewModel(
                repository = repo,
                cloudRepository = null,
                currentUserId = "",
                authMode = AuthMode.GUEST,
                accountDisplayName = "Tester"
            )
            vmStore.put("page_vm", vm)

            awaitUntil { !vm.uiState.value.isLoadingFeed }
            assertEquals(HomeFeedFilter.RECOMMEND, vm.uiState.value.homeFilter)
            assertEquals(1, vm.uiState.value.homePage)
            assertTrue("Expected /api/videos?page=1 but got: $requestedPaths", requestedPaths.any { it.startsWith("/api/videos?page=1") })

            // Switch Home filters -> resets index, requests corresponding filter query params, finishes cleanly
            vm.setCurrentHomeIndex(3)
            vm.setHomeFilter(HomeFeedFilter.ORIGINAL)
            awaitUntil {
                !vm.uiState.value.isLoadingFeed &&
                    vm.uiState.value.homeFilter == HomeFeedFilter.ORIGINAL &&
                    requestedPaths.any { it.contains("is_original=1") }
            }
            assertEquals(0, vm.uiState.value.currentHomeIndex)

            vm.setHomeFilter(HomeFeedFilter.HOT)
            awaitUntil {
                !vm.uiState.value.isLoadingFeed &&
                    vm.uiState.value.homeFilter == HomeFeedFilter.HOT &&
                    requestedPaths.any { it.contains("sort=hot_window") }
            }
            assertEquals("Trending", vm.uiState.value.homeFilter.label)

            // Pagination completion guards never hang when upstream has no more pages
            vm.loadMoreHomeFeed()
            awaitUntil { !vm.uiState.value.isLoadingMoreFeed }
            vm.loadChannelVideos("ai-duanju", "latest")
            awaitUntil { vm.uiState.value.channelPageByCate["ai-duanju"] == 1 }
            vm.loadMoreChannelVideos("ai-duanju", "latest")
            awaitUntil { !vm.uiState.value.isLoadingMoreChannel }
            vm.loadMoreCommunityPosts()
            awaitUntil { !vm.uiState.value.isLoadingMoreCommunity }

            // Offline episode lookup & episode selection
            assertEquals(listOf(2, 4), vm.playableOfflineEpisodesForVideo(7701))
            assertEquals(4, vm.nextOfflineEpisode(7701, 2))
            assertNull(vm.nextOfflineEpisode(7701, 4))

            val sample = VideoCard(id = 7701, title = "Sample Series", cover = "", episodeCount = 6)
            vm.selectEpisode(sample, 4)
            assertEquals(4, vm.getActiveEpisode(7701))
            vm.recordWatchProgress(sample, epNum = 4, positionSec = 25, durationSec = 90)
            assertEquals(25, vm.getResumePositionSec(7701, 4))

            // clearWatchLater clears persisted Watch Later while keeping favs, likes, and history intact
            assertEquals(setOf(7701, 7702), vm.uiState.value.watchLater)
            vm.clearWatchLater()
            awaitUntil { vm.uiState.value.watchLater.isEmpty() }

            // CreatorProfile navigation, author ID resolution, and follow toggle
            val creator = Author(id = 0, name = "Studio Aurora", followers = 1200)
            val resolvedCreatorId = vm.resolveAuthorId(creator)
            assertTrue(resolvedCreatorId > 0)
            vm.pushSubScreen(SubScreen.CreatorProfile(creator))
            assertTrue(vm.uiState.value.subScreenStack.lastOrNull() is SubScreen.CreatorProfile)
            awaitUntil { !vm.uiState.value.isLoadingCreator }
            val cKey = vm.creatorKey(creator)
            assertTrue(vm.uiState.value.creatorVideos.containsKey(cKey))
            vm.toggleFollowAuthor(0, "Studio Aurora")
            assertTrue(vm.uiState.value.follows.contains(resolvedCreatorId))
            val followedCreators = vm.resolveFollowedCreators()
            assertTrue(followedCreators.any { it.id == resolvedCreatorId })
            assertTrue(vm.popSubScreen())

            // Individual search history removal
            vm.submitSearch("revenge")
            vm.submitSearch("billionaire")
            assertEquals(listOf("billionaire", "revenge"), vm.uiState.value.searchHist)
            vm.removeSearchHistoryItem("revenge")
            assertEquals(listOf("billionaire"), vm.uiState.value.searchHist)

            // Bulk deleteOfflineEpisodes removes multiple episodes in one operation
            vm.deleteOfflineEpisodes(setOf(7701 to 2, 7701 to 4))
            assertTrue(vm.uiState.value.offlineEpisodes.none { it.videoId == 7701 })

            delay(150) // allow saveLocalOnly debounce to flush
            val persisted = repo.loadVaultState()
            assertTrue(persisted.watchLater.isEmpty())
            assertTrue(persisted.favs.contains(7701))
            assertTrue(persisted.likes.contains(7701))
            assertTrue(persisted.follows.contains(resolvedCreatorId))
            assertTrue(persisted.offlineEpisodes.isEmpty())
            assertEquals(1, persisted.history.size)
        } finally {
            AuraApiClient.resetLine()
            running.set(false)
            runCatching { server.close() }
            executor.shutdownNow()
            vmStore.clear()
            delay(200)
            Dispatchers.resetMain()
            mediaRoot.deleteRecursively()
        }
    }

    @Test
    fun scrollStateStore_preserves_and_cleans_subscreen_offsets() {
        val store = AuraScrollStateStore()
        assertEquals(0 to 0, store.get("tab:categories"))

        store.save("tab:categories", 14, 52)
        store.save("sub:channel:ai-duanju", 8, 120)
        store.save("sub:topics", 4, 30)

        assertEquals(14 to 52, store.get("tab:categories"))
        assertEquals(8 to 120, store.get("sub:channel:ai-duanju"))
        assertEquals(4 to 30, store.get("sub:topics"))

        // When subscreen pops, retainSubKeys retains active keys and purges popped subs while preserving tabs
        store.retainSubKeys(setOf("sub:channel:ai-duanju"))
        assertEquals(14 to 52, store.get("tab:categories")) // tab preserved
        assertEquals(8 to 120, store.get("sub:channel:ai-duanju")) // active sub preserved
        assertEquals(0 to 0, store.get("sub:topics")) // popped sub cleaned
    }

    @Test
    fun playerFeatureSettings_updateAndPersistCorrectly() {
        val tempDir = Files.createTempDirectory("test_player_features").toFile()
        try {
            val prefs = InMemorySharedPreferences()
            val repo = AuraRepository(null, prefs, mediaDirOverride = tempDir, accountKey = "test_player")
            val vm = AuraViewModel(
                repository = repo,
                cloudRepository = null,
                currentUserId = "",
                authMode = AuthMode.GUEST,
                accountDisplayName = "Viewer"
            )

            // English voice dub toggle defaults to enabled (original muted)
            assertTrue(vm.uiState.value.useEnglishDubAudio)
            vm.setUseEnglishDubAudio(false)
            assertFalse(vm.uiState.value.useEnglishDubAudio)
            vm.setUseEnglishDubAudio(true)
            assertTrue(vm.uiState.value.useEnglishDubAudio)

            // Audio sync offset clamping
            vm.setAudioSyncOffset(125)
            assertEquals(125, vm.uiState.value.audioSyncOffsetMs)
            vm.setAudioSyncOffset(-650)
            assertEquals(-500, vm.uiState.value.audioSyncOffsetMs)

            // Stream quality mode
            vm.setStreamQualityMode(com.aurastream.app.data.StreamQualityMode.HIGH)
            assertEquals(com.aurastream.app.data.StreamQualityMode.HIGH, vm.uiState.value.streamQualityMode)
            assertTrue(vm.uiState.value.preferHevc)

            // Mute toggle
            assertFalse(vm.uiState.value.isMuted)
            vm.toggleMute()
            assertTrue(vm.uiState.value.isMuted)
            vm.toggleMute()
            assertFalse(vm.uiState.value.isMuted)
        } finally {
            tempDir.deleteRecursively()
        }
    }

    @Test
    fun reconcileDownloadProgress_alignsPercentWithDownloadedBytes() {
        val mb = 1024L * 1024L

        val (d1, t1, p1) = com.aurastream.app.ui.AuraViewModel.reconcileDownloadProgress(
            downloadedBytes = (15.2 * mb).toLong(),
            totalBytes = (135.0 * mb).toLong(),
            reportedPercent = 2
        )
        assertEquals((15.2 * mb).toLong(), d1)
        assertEquals((135.0 * mb).toLong(), t1)
        assertEquals(11, p1)

        val (_, _, p2) = com.aurastream.app.ui.AuraViewModel.reconcileDownloadProgress(
            downloadedBytes = (24.8 * mb).toLong(),
            totalBytes = (70.1 * mb).toLong(),
            reportedPercent = 3
        )
        assertEquals(35, p2)

        val (_, _, p3) = com.aurastream.app.ui.AuraViewModel.reconcileDownloadProgress(
            downloadedBytes = (16.7 * mb).toLong(),
            totalBytes = (66.0 * mb).toLong(),
            reportedPercent = 3
        )
        assertEquals(25, p3)

        val (_, _, pDone) = com.aurastream.app.ui.AuraViewModel.reconcileDownloadProgress(
            downloadedBytes = 50L * mb,
            totalBytes = 50L * mb,
            reportedPercent = 100
        )
        assertEquals(100, pDone)
    }

    @Test
    fun scrollStateStore_preservesAndRetainsChannelScrollAndFilterKeys() {
        val store = com.aurastream.app.ui.components.AuraScrollStateStore()
        store.save("sub:channel:ai-duanju", 18, 240)
        store.saveString("sub:channel:ai-duanju:sort", "score")
        store.saveString("sub:channel:ai-duanju:status", "finished")
        store.save("sub:rankings:recommend", 12, 95)
        store.save("sub:downloads:saved", 5, 110)
        store.save("sub:downloads:queue", 9, 64)
        store.saveString("sub:downloads:tab", "queue")
        store.save("sub:tag:romance", 7, 120)
        store.save("tab:categories", 4, 80)

        // Retaining parent subscreen prefixes keeps both offsets and string subkeys while purging popped subscreens
        store.retainSubKeys(setOf("sub:channel:ai-duanju", "sub:rankings", "sub:downloads"))
        assertEquals(18 to 240, store.get("sub:channel:ai-duanju"))
        assertEquals("score", store.getString("sub:channel:ai-duanju:sort", "hot"))
        assertEquals("finished", store.getString("sub:channel:ai-duanju:status", "all"))
        assertEquals(12 to 95, store.get("sub:rankings:recommend"))
        assertEquals(5 to 110, store.get("sub:downloads:saved"))
        assertEquals(9 to 64, store.get("sub:downloads:queue"))
        assertEquals("queue", store.getString("sub:downloads:tab", "saved"))
        assertEquals(0 to 0, store.get("sub:tag:romance"))
        assertEquals(4 to 80, store.get("tab:categories"))

        // Popping all subscreens clears their offsets and string keys while preserving tab offsets
        store.retainSubKeys(emptySet())
        assertEquals(0 to 0, store.get("sub:channel:ai-duanju"))
        assertEquals(0 to 0, store.get("sub:rankings:recommend"))
        assertEquals(0 to 0, store.get("sub:downloads:saved"))
        assertEquals("hot", store.getString("sub:channel:ai-duanju:sort", "hot"))
        assertEquals("saved", store.getString("sub:downloads:tab", "saved"))
        assertEquals(4 to 80, store.get("tab:categories"))
    }

    @Test
    fun mergeFromAccount_deduplicatesSearchHistoryCaseInsensitivelyAndTrims() {
        val tempDir = Files.createTempDirectory("test_merge_hist").toFile()
        try {
            val prefs = InMemorySharedPreferences()
            val guestRepo = AuraRepository(null, prefs, mediaDirOverride = tempDir, accountKey = "guest")
            val userRepo = AuraRepository(null, prefs, mediaDirOverride = tempDir, accountKey = "user_1")

            guestRepo.saveVaultState(
                PersistedVaultState(
                    searchHist = listOf("  Revenge ", "  ", "CEO Romance", "ceo romance")
                )
            )
            userRepo.saveVaultState(
                PersistedVaultState(
                    searchHist = listOf("revenge", "Billionaire")
                )
            )

            userRepo.mergeFromAccount("guest")
            val merged = userRepo.loadVaultState(verifyOfflineFiles = false)
            assertEquals(listOf("revenge", "Billionaire", "CEO Romance"), merged.searchHist)
        } finally {
            tempDir.deleteRecursively()
        }
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun loadMoreAndProbeGuards_resetFlagsWhenUpstreamFails() = runBlocking {
        Dispatchers.setMain(Dispatchers.Unconfined)
        val closedSocket = ServerSocket(0, 1, InetAddress.getByName("127.0.0.1"))
        val closedPort = closedSocket.localPort
        closedSocket.close()

        val tempDir = Files.createTempDirectory("test_guards").toFile()
        val vmStore = ViewModelStore()
        try {
            AuraApiClient.strictSecurity = false
            AuraApiClient.autoLineFailover = false
            AuraApiClient.baseLineUrl = "http://127.0.0.1:$closedPort"

            val prefs = InMemorySharedPreferences()
            val repo = AuraRepository(null, prefs, mediaDirOverride = tempDir, accountKey = "guard_test")
            val vm = AuraViewModel(
                repository = repo,
                cloudRepository = null,
                currentUserId = "",
                authMode = AuthMode.GUEST,
                accountDisplayName = "GuardTester"
            )
            vmStore.put("guard_vm", vm)

            suspend fun awaitUntil(timeoutMs: Long = 12_000L, predicate: () -> Boolean) {
                val deadline = System.currentTimeMillis() + timeoutMs
                while (System.currentTimeMillis() < deadline && !predicate()) {
                    delay(20)
                }
                assertTrue("Timed out waiting for guard flag reset", predicate())
            }

            awaitUntil {
                !vm.uiState.value.isLoadingFeed &&
                    !vm.uiState.value.isRefreshingHome &&
                    !vm.uiState.value.isLoadingMoreFeed
            }

            vm.probeStreamingLines()
            awaitUntil { !vm.uiState.value.isProbingLines }

            vm.loadChannelVideos("ai-duanju", "latest", forceRefresh = true)
            awaitUntil { !vm.uiState.value.isLoadingChannel && !vm.uiState.value.isRefreshingSubScreen }

            vm.loadMoreCommunityPosts()
            awaitUntil { !vm.uiState.value.isLoadingMoreCommunity }

            vm.runNetworkDiagnostics()
            awaitUntil { !vm.uiState.value.isRunningDiag }

            assertFalse(vm.uiState.value.isProbingLines)
            assertFalse(vm.uiState.value.isLoadingChannel)
            assertFalse(vm.uiState.value.isLoadingMoreCommunity)
            assertFalse(vm.uiState.value.isRunningDiag)
            assertFalse(vm.uiState.value.isRefreshingCatalog)
        } finally {
            AuraApiClient.strictSecurity = false
            AuraApiClient.autoLineFailover = true
            AuraApiClient.resetLine()
            vmStore.clear()
            delay(150)
            Dispatchers.resetMain()
            tempDir.deleteRecursively()
        }
    }

    @Test
    fun strictSecurityStartupSyncAndQualityModeInvalidatesPlayCacheAndTranslationDeltaUpdatesAllMetadata() {
        val prefs = InMemorySharedPreferences()
        val mediaRoot = Files.createTempDirectory("aura_regression_vm").toFile()
        try {
            AuraApiClient.strictSecurity = false
            val repo = AuraRepository(null, prefs, mediaDirOverride = mediaRoot, accountKey = "regression_vm")
            repo.saveVaultState(
                PersistedVaultState(
                    strictSecurity = true,
                    customBaseLineUrl = "http://insecure.mirror.local",
                    preferHevc = true,
                    streamQualityMode = StreamQualityMode.HIGH.name
                )
            )
            val vm = AuraViewModel(
                repository = repo,
                cloudRepository = null,
                currentUserId = "",
                authMode = AuthMode.GUEST,
                accountDisplayName = "Tester"
            )
            // strictSecurity on loadVaultState resets insecure http:// base line; ViewModel must reflect api.currentBase
            assertEquals(AuraApiClient.DEFAULT_BASE, AuraApiClient.currentBase)
            assertEquals(AuraApiClient.currentBase, vm.uiState.value.baseLineUrl)

            val uiStateField = AuraViewModel::class.java.getDeclaredField("_uiState").apply { isAccessible = true }
            @Suppress("UNCHECKED_CAST")
            val mutableState = uiStateField.get(vm) as kotlinx.coroutines.flow.MutableStateFlow<com.aurastream.app.ui.AuraUiState>
            val samplePlay = PlayInfo(
                id = 501,
                epNum = 1,
                duration = 90,
                title = "Sample",
                videoUrl = "https://cdn.example.com/hevc.m3u8",
                videoUrlHevc = "https://cdn.example.com/hevc.m3u8"
            )
            val samplePost = PostItem(
                id = 88,
                title = "PostFallbackTitle",
                desc = "PostFallbackDesc",
                content = "PostFallbackContent",
                cover = "",
                tags = listOf("TagFallback"),
                hot = 10,
                author = Author(id = 7, name = "AuthorFallback")
            )
            mutableState.value = mutableState.value.copy(
                playInfoCache = mapOf("501:1" to samplePlay),
                creatorPosts = mapOf("id:7" to listOf(samplePost)),
                tagGroups = listOf(TagGroup(id = 1, name = "GroupFallback", tags = listOf(TagItem(10, "TagFallback", "tag-10")))),
                searchKeywords = listOf("KeywordFallback"),
                rankingItems = listOf(
                    RankItem(
                        rank = 1,
                        videoId = 501,
                        title = "RankFallbackTitle",
                        cover = "",
                        tags = listOf("TagFallback"),
                        score = 9.1,
                        cateName = "CateFallback",
                        episodeCount = 20,
                        isFinished = true,
                        metricLabel = "Hot",
                        metricValue = 100,
                        playCount = 1000,
                        likeCount = 50,
                        commentCount = 10,
                        collectCount = 20
                    )
                ),
                detailCache = mapOf(
                    501 to Detail(
                        id = 501,
                        title = "DetailTitle",
                        description = "DetailDesc",
                        cover = "",
                        tags = listOf("TagFallback"),
                        score = 9.0,
                        episodeCount = 1,
                        totalEpisodes = 1,
                        episodes = listOf(Episode(epNum = 1, title = "EpisodeFallback")),
                        likeCount = 1,
                        collectCount = 1,
                        commentCount = 1,
                        hotCount = 1,
                        author = Author(7, "AuthorFallback"),
                        videoUrl = ""
                    )
                )
            )

            // Switching StreamQualityMode to DATA_SAVER must flip preferHevc AND clear playInfoCache
            vm.setStreamQualityMode(StreamQualityMode.DATA_SAVER)
            assertFalse(vm.uiState.value.preferHevc)
            assertTrue("Switching quality mode must clear cached PlayInfo URLs", vm.uiState.value.playInfoCache.isEmpty())

            // Re-populate cache, switch back to HIGH -> clears cache again
            mutableState.value = mutableState.value.copy(playInfoCache = mapOf("501:1" to samplePlay))
            vm.setStreamQualityMode(StreamQualityMode.HIGH)
            assertTrue(vm.uiState.value.preferHevc)
            assertTrue(vm.uiState.value.playInfoCache.isEmpty())

            // TranslationBatchDelta must update creatorPosts, tagGroups, searchKeywords, post author/tags, ranking cateName, and detail episodes
            vm.applyTranslationDelta(
                TranslationBatchDelta(
                    fallbackToTranslated = mapOf(
                        "PostFallbackTitle" to "Real Review Title",
                        "PostFallbackDesc" to "Real Review Summary",
                        "PostFallbackContent" to "Full Episode Analysis",
                        "TagFallback" to "Romance",
                        "AuthorFallback" to "StarStudio",
                        "GroupFallback" to "Moods & Genres",
                        "KeywordFallback" to "Rebirth",
                        "CateFallback" to "Short Dramas",
                        "RankFallbackTitle" to "Top Drama",
                        "EpisodeFallback" to "Episode 1: Awakening"
                    ),
                    rawToTranslated = emptyMap()
                )
            )

            val updated = vm.uiState.value
            val updatedPost = updated.creatorPosts["id:7"]?.firstOrNull()
            assertEquals("Real Review Title", updatedPost?.title)
            assertEquals("StarStudio", updatedPost?.author?.name)
            assertEquals(listOf("Romance"), updatedPost?.tags)
            assertEquals("Moods & Genres", updated.tagGroups.first().name)
            assertEquals("Romance", updated.tagGroups.first().tags.first().name)
            assertEquals(listOf("Rebirth"), updated.searchKeywords)
            assertEquals("Short Dramas", updated.rankingItems.first().cateName)
            assertEquals("Episode 1: Awakening", updated.detailCache[501]?.episodes?.firstOrNull()?.title)
        } finally {
            AuraApiClient.strictSecurity = false
            AuraApiClient.resetLine()
            mediaRoot.deleteRecursively()
        }
    }

    @Test
    fun dubAudioTimelineProcessor_concatFilesRespectsByteCapAndResolvesHls() {
        val tempDir = Files.createTempDirectory("aura_dub_cap_test").toFile()
        try {
            val part1 = File(tempDir, "p1.bin").apply { writeBytes(ByteArray(300_000) { 0x11 }) }
            val part2 = File(tempDir, "p2.bin").apply { writeBytes(ByteArray(300_000) { 0x22 }) }
            val merged = File(tempDir, "merged.bin")

            val ok = DubAudioTimelineProcessor.concatFiles(listOf(part1, part2), merged, 350_000L)
            assertTrue(ok)
            assertEquals("concatFiles must enforce maxBytes inside copy loop", 350_000L, merged.length())

            val episodeDir = OfflineVoiceDubber.resolveEpisodeDir(tempDir, 777, 1).apply { mkdirs() }
            val segFile = File(episodeDir, "seg_0001.ts").apply { writeBytes(byteArrayOf(0x47, 0x01, 0x02)) }

            val resolvedRel = DubAudioTimelineProcessor.resolveLocalHlsEntry(episodeDir, "seg_0001.ts")
            assertEquals(segFile.canonicalPath, resolvedRel?.canonicalPath)

            val resolvedFileSlashUri = DubAudioTimelineProcessor.resolveLocalHlsEntry(episodeDir, segFile.toURI().toString())
            assertEquals(segFile.canonicalPath, resolvedFileSlashUri?.canonicalPath)

            val resolvedFileDoubleSlashUri = DubAudioTimelineProcessor.resolveLocalHlsEntry(episodeDir, "file://${segFile.absolutePath}")
            assertEquals(segFile.canonicalPath, resolvedFileDoubleSlashUri?.canonicalPath)

            assertNull(DubAudioTimelineProcessor.resolveLocalHlsEntry(episodeDir, "https://cdn.example.com/seg.ts"))
            assertNull(DubAudioTimelineProcessor.resolveLocalHlsEntry(episodeDir, "http://cdn.example.com/seg.ts"))
            assertNull(DubAudioTimelineProcessor.resolveLocalHlsEntry(episodeDir, "   "))

            val appCheckMsg = OfflineVoiceDubber.formatFriendlyDubError(
                IllegalStateException("Error fetching App Check token: attestation invalid")
            )
            assertTrue(appCheckMsg.contains("App Check", ignoreCase = true))

            val quotaMsg = OfflineVoiceDubber.formatFriendlyDubError(
                IllegalStateException("HTTP 429 RESOURCE_EXHAUSTED quota")
            )
            if (AuraGeminiKeyManager.isPublicAdsEdition()) {
                assertTrue(quotaMsg.contains("rate limit", ignoreCase = true))
            } else {
                assertTrue(quotaMsg.contains("busy", ignoreCase = true))
            }

            val cjkCleanMsg = OfflineVoiceDubber.formatFriendlyDubError(
                IllegalStateException("配音失败 \u274C please retry")
            )
            assertFalse(DramaTranslator.containsCjk(cjkCleanMsg))
        } finally {
            tempDir.deleteRecursively()
        }
    }

    @Test
    fun hybridDramaTranslator_preservesConcurrentInFlightFallbacksAndContextSessionId() = runBlocking {
        val prefs = InMemorySharedPreferences()
        val mediaRoot = Files.createTempDirectory("aura_inflight_test").toFile()
        HybridDramaTranslator.resetForTesting()
        try {
            val started = kotlinx.coroutines.CompletableDeferred<Unit>()
            val release = kotlinx.coroutines.CompletableDeferred<Unit>()
            HybridDramaTranslator.testBatchTranslatorOverride = { items ->
                started.complete(Unit)
                release.await()
                items.associate { (id, _) -> id to "Secret Empress Returns" }
            }

            val updates = mutableListOf<TranslationBatchDelta>()
            val collectJob = kotlinx.coroutines.CoroutineScope(Dispatchers.Default).launch {
                HybridDramaTranslator.translationUpdates.collect { delta ->
                    synchronized(updates) { updates.add(delta) }
                }
            }

            HybridDramaTranslator.enqueue(TranslationFieldKind.TITLE, "神秘女皇归来", "Fallback A")
            started.await()
            HybridDramaTranslator.enqueue(TranslationFieldKind.TITLE, "神秘女皇归来", "Fallback B")
            release.complete(Unit)

            val deadline = System.currentTimeMillis() + 3000L
            while (System.currentTimeMillis() < deadline) {
                val found = synchronized(updates) {
                    updates.any { it.fallbackToTranslated["Fallback B"] == "Secret Empress Returns" }
                }
                if (found) break
                delay(20)
            }
            collectJob.cancel()

            val mappedB = synchronized(updates) {
                updates.any {
                    it.fallbackToTranslated["Fallback A"] == "Secret Empress Returns" &&
                        it.fallbackToTranslated["Fallback B"] == "Secret Empress Returns"
                }
            }
            assertTrue("Late concurrent enqueue fallback must not be dropped while in-flight", mappedB)

            // ContextFeed sessionId must stay constant when background translation mutates its title/items
            val repo = AuraRepository(null, prefs, mediaDirOverride = mediaRoot, accountKey = "ctx_sess_test")
            val vm = AuraViewModel(
                repository = repo,
                cloudRepository = null,
                currentUserId = "",
                authMode = AuthMode.GUEST,
                accountDisplayName = "Tester"
            )
            val originalContext = SubScreen.ContextFeed(
                title = "Fallback Context Title",
                items = listOf(VideoCard(id = 909, title = "Fallback Item Title", cover = "", tags = listOf("Romance"))),
                initialIndex = 0
            )
            val uiStateField = AuraViewModel::class.java.getDeclaredField("_uiState").apply { isAccessible = true }
            @Suppress("UNCHECKED_CAST")
            val mutableState = uiStateField.get(vm) as kotlinx.coroutines.flow.MutableStateFlow<com.aurastream.app.ui.AuraUiState>
            mutableState.value = mutableState.value.copy(subScreenStack = listOf(originalContext))

            vm.applyTranslationDelta(
                TranslationBatchDelta(
                    fallbackToTranslated = mapOf(
                        "Fallback Context Title" to "Translated Context Title",
                        "Fallback Item Title" to "Translated Item Title"
                    ),
                    rawToTranslated = emptyMap()
                )
            )
            val updatedContext = vm.uiState.value.subScreenStack.single() as SubScreen.ContextFeed
            assertEquals("Translated Context Title", updatedContext.title)
            assertEquals("Translated Item Title", updatedContext.items.single().title)
            assertEquals(originalContext.sessionId, updatedContext.sessionId)
        } finally {
            HybridDramaTranslator.resetForTesting()
            mediaRoot.deleteRecursively()
        }
    }

    @Test
    fun dramaTranslator_cleanlyTranslatesReportedTitlesWithoutDuplicateWords() {
        val t1 = DramaTranslator.formatDramaTitle("妈妈陪儿高考")
        val t2 = DramaTranslator.formatDramaTitle("艳风流")
        val t3 = DramaTranslator.formatDramaTitle("恨风流")
        val t4 = DramaTranslator.formatDramaTitle("宁负苍天不负卿")

        assertEquals("Mom Accompanies Son to College Exam", t1)
        assertFalse("Must not contain raw pinyin Pei", t1.contains("Pei", ignoreCase = true))
        assertEquals("Passionate Romance", t2)
        assertEquals("Bitter Romance", t3)
        assertEquals("Defying Heaven for You", t4)

        val collapsed = DramaTranslator.formatDramaTitle("天凡天凡")
        val words = collapsed.split(" ").filter { it.isNotBlank() }
        assertTrue("Duplicate repeated words must be collapsed: $collapsed", words.size < 4)
    }

    internal class InMemorySharedPreferences : SharedPreferences {
        private val data = ConcurrentHashMap<String, Any>()

        override fun getAll(): MutableMap<String, *> = data.toMutableMap()
        override fun getString(key: String?, defValue: String?): String? =
            if (key == null) defValue else (data[key] as? String ?: defValue)

        @Suppress("UNCHECKED_CAST")
        override fun getStringSet(key: String?, defValues: MutableSet<String>?): MutableSet<String>? =
            if (key == null) defValues else (data[key] as? Set<String>)?.toMutableSet() ?: defValues

        override fun getInt(key: String?, defValue: Int): Int =
            if (key == null) defValue else (data[key] as? Int ?: defValue)

        override fun getLong(key: String?, defValue: Long): Long =
            if (key == null) defValue else (data[key] as? Long ?: defValue)

        override fun getFloat(key: String?, defValue: Float): Float =
            if (key == null) defValue else (data[key] as? Float ?: defValue)

        override fun getBoolean(key: String?, defValue: Boolean): Boolean =
            if (key == null) defValue else (data[key] as? Boolean ?: defValue)

        override fun contains(key: String?): Boolean = key != null && data.containsKey(key)
        override fun edit(): SharedPreferences.Editor = EditorImpl()
        override fun registerOnSharedPreferenceChangeListener(listener: SharedPreferences.OnSharedPreferenceChangeListener?) = Unit
        override fun unregisterOnSharedPreferenceChangeListener(listener: SharedPreferences.OnSharedPreferenceChangeListener?) = Unit

        private inner class EditorImpl : SharedPreferences.Editor {
            private val pending = linkedMapOf<String, Any?>()
            private var clearAll = false

            override fun putString(key: String?, value: String?): SharedPreferences.Editor = apply {
                if (key != null) pending[key] = value
            }
            override fun putStringSet(key: String?, values: MutableSet<String>?): SharedPreferences.Editor = apply {
                if (key != null) pending[key] = values?.toSet()
            }
            override fun putInt(key: String?, value: Int): SharedPreferences.Editor = apply {
                if (key != null) pending[key] = value
            }
            override fun putLong(key: String?, value: Long): SharedPreferences.Editor = apply {
                if (key != null) pending[key] = value
            }
            override fun putFloat(key: String?, value: Float): SharedPreferences.Editor = apply {
                if (key != null) pending[key] = value
            }
            override fun putBoolean(key: String?, value: Boolean): SharedPreferences.Editor = apply {
                if (key != null) pending[key] = value
            }
            override fun remove(key: String?): SharedPreferences.Editor = apply {
                if (key != null) pending[key] = null
            }
            override fun clear(): SharedPreferences.Editor = apply { clearAll = true }
            override fun commit(): Boolean {
                apply()
                return true
            }
            override fun apply() {
                if (clearAll) data.clear()
                pending.forEach { (k, v) ->
                    if (v == null) data.remove(k) else data[k] = v
                }
            }
        }
    }
}
