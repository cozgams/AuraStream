package com.aurastream.app

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.aurastream.app.data.AuraApiClient
import com.aurastream.app.data.AuraRepository
import com.aurastream.app.data.Author
import com.aurastream.app.data.EpisodeReleaseNotifier
import com.aurastream.app.data.EpisodeReminder
import com.aurastream.app.data.LocalTasteRanker
import com.aurastream.app.data.SystemHealthChecker
import com.aurastream.app.data.VideoCard
import com.aurastream.app.ui.AuraViewModel
import com.aurastream.app.ui.SubScreen
import com.sun.net.httpserver.HttpServer
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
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
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.net.InetSocketAddress

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class EpisodeReleaseRemindersAndHardeningTest {

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun reminderTogglePersistsReloadsAndMergesAcrossAccounts() = runBlocking {
        Dispatchers.setMain(Dispatchers.Unconfined)
        val prevBase = AuraApiClient.currentBase
        val createdVms = mutableListOf<AuraViewModel>()
        try {
            AuraApiClient.baseLineUrl = "http://127.0.0.1:9"
            val ctx = ApplicationProvider.getApplicationContext<Context>()
            val guestKey = "reminder_guest_${System.nanoTime()}"
            val emailKey = "reminder_email_${System.nanoTime()}"
            val guestRepo = AuraRepository(ctx, accountKey = guestKey)
            val vm = AuraViewModel(guestRepo).also { createdVms += it }

            val drama = VideoCard(
                id = 7011,
                title = "Shadow Contract",
                cover = "https://cdn.example/7011.jpg",
                episodeCount = 12,
                totalEpisodes = 12,
                isFinished = false
            )

            vm.toggleEpisodeReminder(drama)
            assertTrue(vm.isEpisodeReminderEnabled(7011))
            val saved = vm.uiState.value.episodeReminders.first { it.videoId == 7011 }
            assertEquals(12, saved.lastKnownEpisodeCount)
            assertEquals(12, saved.latestSeenEpisodeCount)
            assertEquals(0, saved.newEpisodeCount)
            assertFalse(saved.hasNewEpisodes)
            assertEquals(1, vm.uiState.value.reminderOptInRequestCount)

            // Wait for debounced saveLocalOnly
            delay(200L)

            // Reload fresh ViewModel and confirm persistence
            val reloaded = AuraViewModel(AuraRepository(ctx, accountKey = guestKey)).also { createdVms += it }
            assertTrue(reloaded.isEpisodeReminderEnabled(7011))
            assertEquals("Shadow Contract", reloaded.uiState.value.episodeReminders.first().title)

            // Merge guest reminder into email account that has a higher known count
            val emailRepo = AuraRepository(ctx, accountKey = emailKey)
            val existingEmailVault = emailRepo.loadVaultState(verifyOfflineFiles = false)
            emailRepo.saveVaultState(
                existingEmailVault.copy(
                    episodeReminders = listOf(
                        EpisodeReminder(
                            videoId = 7011,
                            title = "Shadow Contract",
                            cover = "",
                            lastKnownEpisodeCount = 15,
                            latestSeenEpisodeCount = 10,
                            isFinished = true,
                            addedAt = 5000L
                        )
                    )
                )
            )
            val merged = emailRepo.mergeFromAccount(guestKey)
            assertNotNull(merged)
            val mergedRem = merged!!.episodeReminders.first { it.videoId == 7011 }
            assertEquals(15, mergedRem.lastKnownEpisodeCount)
            assertEquals(12, mergedRem.latestSeenEpisodeCount)
            assertEquals(3, mergedRem.newEpisodeCount)
            assertTrue(mergedRem.isFinished)
            assertEquals("https://cdn.example/7011.jpg", mergedRem.cover)

            // Toggle off removes cleanly
            reloaded.toggleEpisodeReminder(drama)
            assertFalse(reloaded.isEpisodeReminderEnabled(7011))
        } finally {
            createdVms.forEach { it.viewModelScope.cancel() }
            AuraApiClient.baseLineUrl = prevBase
            Dispatchers.resetMain()
        }
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun passiveAndActiveChecksDetectNewEpisodesAndOpenJumpsToFirstUnseen() = runBlocking {
        Dispatchers.setMain(Dispatchers.Unconfined)
        val prevBase = AuraApiClient.currentBase
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        var vm: AuraViewModel? = null
        try {
            server.createContext("/api/videos/8802") { exchange ->
                val body = """
                    {
                      "code": 200,
                      "data": {
                        "id": 8802,
                        "title": "Crimson Heir",
                        "cover": "https://cdn.example/8802.jpg",
                        "episode_count": 18,
                        "total_episodes": 18,
                        "is_finished": true,
                        "episodes": [
                          {"ep_num": 1, "duration": 90},
                          {"ep_num": 18, "duration": 95}
                        ]
                      }
                    }
                """.trimIndent().toByteArray()
                exchange.responseHeaders.add("Content-Type", "application/json")
                exchange.sendResponseHeaders(200, body.size.toLong())
                exchange.responseBody.use { it.write(body) }
            }
            server.start()
            val baseUrl = "http://127.0.0.1:${server.address.port}"
            AuraApiClient.baseLineUrl = baseUrl
            AuraApiClient.clearApiCache()

            val ctx = ApplicationProvider.getApplicationContext<Context>()
            val repo = AuraRepository(ctx, accountKey = "reminder_check_${System.nanoTime()}")
            vm = AuraViewModel(repo)

            val initialCard = VideoCard(
                id = 8802,
                title = "Crimson Heir",
                cover = "https://cdn.example/8802.jpg",
                episodeCount = 15,
                totalEpisodes = 15,
                isFinished = false
            )
            vm.toggleEpisodeReminder(initialCard)
            assertEquals(0, vm.uiState.value.episodeReminders.first().newEpisodeCount)

            // Active manual check hits loopback /video/detail/8802 returning 18 episodes & is_finished = true
            vm.checkEpisodeReminders(manual = true)
            var waited = 0
            while (waited < 40 && vm.uiState.value.episodeReminders.first().lastKnownEpisodeCount < 18) {
                delay(50L)
                waited++
            }
            val updated = vm.uiState.value.episodeReminders.first { it.videoId == 8802 }
            assertEquals(18, updated.lastKnownEpisodeCount)
            assertEquals(15, updated.latestSeenEpisodeCount)
            assertEquals(3, updated.newEpisodeCount)
            assertTrue(updated.hasNewEpisodes)
            assertTrue(updated.isFinished)

            // Verify notification summary copy (zero emojis, accurate range)
            val copy = EpisodeReleaseNotifier.buildNotificationCopy(listOf(updated))
            assertNotNull(copy)
            assertEquals("3 New Episodes Released", copy!!.title)
            assertTrue(copy.body.contains("Crimson Heir"))
            assertTrue(copy.body.contains("Episodes 16-18"))
            assertEquals(8802, copy.targetVideoId)

            // Opening the reminded drama jumps straight to Episode 16 (first unseen) and clears unseen count
            vm.openRemindedDrama(updated)
            val topFeed = vm.uiState.value.subScreenStack.lastOrNull() as? SubScreen.ContextFeed
            assertNotNull(topFeed)
            assertEquals(16, topFeed!!.initialEpisode)
            assertEquals(0, vm.uiState.value.episodeReminders.first { it.videoId == 8802 }.newEpisodeCount)
            assertNull(EpisodeReleaseNotifier.buildNotificationCopy(vm.uiState.value.episodeReminders))
        } finally {
            vm?.viewModelScope?.cancel()
            delay(50L)
            server.stop(0)
            AuraApiClient.baseLineUrl = prevBase
            AuraApiClient.clearApiCache()
            Dispatchers.resetMain()
        }
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun recordWatchProgressNeverRegressesMetadataAndAdvancesReminderSeenCount() = runBlocking {
        Dispatchers.setMain(Dispatchers.Unconfined)
        val prevBase = AuraApiClient.currentBase
        var vm: AuraViewModel? = null
        try {
            AuraApiClient.baseLineUrl = "http://127.0.0.1:9"
            val ctx = ApplicationProvider.getApplicationContext<Context>()
            val repo = AuraRepository(ctx, accountKey = "progress_guard_${System.nanoTime()}")
            vm = AuraViewModel(repo)

            val richCard = VideoCard(
                id = 9104,
                title = "Golden Verdict",
                cover = "https://cdn.example/9104.jpg",
                tags = listOf("Revenge", "CEO"),
                episodeCount = 24,
                totalEpisodes = 24,
                isFinished = true
            )
            vm.recordWatchProgress(richCard, epNum = 10, positionSec = 45, durationSec = 100)

            // Stale card snapshot with empty cover, generic title, episodeCount=1, isFinished=false
            val staleCard = VideoCard(
                id = 9104,
                title = "Short Drama",
                cover = "",
                tags = emptyList(),
                episodeCount = 1,
                totalEpisodes = 1,
                isFinished = false
            )
            vm.recordWatchProgress(staleCard, epNum = 11, positionSec = 20, durationSec = 100)

            val savedHist = vm.uiState.value.history.first { it.id == 9104 }
            assertEquals(11, savedHist.ep)
            assertEquals("Golden Verdict", savedHist.title)
            assertEquals("https://cdn.example/9104.jpg", savedHist.cover)
            assertEquals(24, savedHist.episodeCount)
            assertTrue(savedHist.isFinished)
            assertEquals(listOf("Revenge", "CEO"), savedHist.tags)
        } finally {
            vm?.viewModelScope?.cancel()
            delay(50L)
            AuraApiClient.baseLineUrl = prevBase
            Dispatchers.resetMain()
        }
    }

    @Test
    fun tasteRankerNormalizesTagStuffingAndRewardsRemindedSeriesAffinity() {
        val anchor = VideoCard(
            id = 1,
            title = "Anchor Thriller",
            cover = "",
            tags = listOf("Suspense"),
            author = Author(id = 5, name = "Noir Studio")
        )
        val focusedMatch = VideoCard(
            id = 2,
            title = "Focused Suspense",
            cover = "",
            tags = listOf("Suspense"),
            score = 8.5
        )
        val tagStuffed = VideoCard(
            id = 3,
            title = "Everything Soup",
            cover = "",
            tags = listOf("Suspense", "Cooking", "Pets", "Travel", "Sports", "Music", "Gardening", "DIY", "News"),
            score = 8.5
        )
        val unrelated = VideoCard(
            id = 4,
            title = "Unrelated Comedy",
            cover = "",
            tags = listOf("Comedy"),
            score = 8.5
        )

        val ranked = LocalTasteRanker.rankForYou(
            catalog = listOf(unrelated, tagStuffed, focusedMatch),
            favIds = emptySet(),
            likeIds = emptySet(),
            history = emptyList(),
            knownVideos = mapOf(1 to anchor),
            remindedVideoIds = setOf(1)
        )

        assertEquals(
            "Focused genre match aligned with reminded drama must outrank tag-stuffed drama",
            2,
            ranked.first().id
        )
    }

    @Test
    fun systemHealthCheckerProbesRealOfflineMediaDirectory() = runBlocking {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        val staleWrongDir = File(ctx.filesDir, "offline_videos")
        staleWrongDir.deleteRecursively()

        val prevBase = AuraApiClient.currentBase
        try {
            AuraApiClient.baseLineUrl = "http://127.0.0.1:9"
            val report = SystemHealthChecker.runDiagnostics(ctx)
            val storageItem = report.items.firstOrNull { it.title == "Offline Media Vault" }
            assertNotNull(storageItem)
            assertTrue(File(ctx.filesDir, "offline_media").exists())
            assertFalse(
                "SystemHealthChecker must never recreate the unused offline_videos directory",
                staleWrongDir.exists()
            )
        } finally {
            AuraApiClient.baseLineUrl = prevBase
        }
    }

    @Test
    fun coalesceInFlightRecoversCleanlyAfterFailure() = runBlocking {
        val uniqueKey = "test_coalesce_fail_${System.nanoTime()}"
        val firstAttempt = runCatching {
            AuraApiClient.coalesceInFlight<String>(uniqueKey) {
                throw IllegalStateException("Transient upstream error")
            }
        }
        assertTrue(firstAttempt.isFailure)

        val secondAttempt = AuraApiClient.coalesceInFlight(uniqueKey) {
            "recovered_ok"
        }
        assertEquals("recovered_ok", secondAttempt)
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun openRemindedDramaMergesUpdatedEpisodeCountIntoCachedCard() {
        Dispatchers.setMain(Dispatchers.Unconfined)
        val prevBase = AuraApiClient.currentBase
        var vm: AuraViewModel? = null
        try {
            AuraApiClient.baseLineUrl = "http://127.0.0.1:9"
            val ctx = ApplicationProvider.getApplicationContext<Context>()
            val repo = AuraRepository(ctx, accountKey = "reminder_merge_${System.nanoTime()}")
            vm = AuraViewModel(repo)
            val staleCard = VideoCard(
                id = 61001,
                title = "Moonlight Contract",
                cover = "https://cdn.example/61001.jpg",
                episodeCount = 10,
                totalEpisodes = 10,
                isFinished = false
            )
            vm.toggleEpisodeReminder(staleCard)
            val updatedReminder = EpisodeReminder(
                videoId = 61001,
                title = "Moonlight Contract",
                cover = "https://cdn.example/61001.jpg",
                lastKnownEpisodeCount = 12,
                latestSeenEpisodeCount = 10,
                isFinished = true,
                addedAt = 1000L,
                lastCheckedAt = 2000L,
                lastNewEpisodeAt = 2000L
            )

            vm.openRemindedDrama(updatedReminder)

            val topScreen = vm.uiState.value.subScreenStack.lastOrNull() as? SubScreen.ContextFeed
            assertNotNull("Expected ContextFeed to be opened", topScreen)
            val openedCard = topScreen!!.items.firstOrNull { it.id == 61001 }
            assertNotNull(openedCard)
            assertEquals(12, openedCard!!.episodeCount)
            assertEquals(12, openedCard.totalEpisodes)
            assertTrue(openedCard.isFinished)
            assertEquals(11, vm.getActiveEpisode(61001))
        } finally {
            runBlocking {
                vm?.viewModelScope?.coroutineContext?.get(kotlinx.coroutines.Job)?.let { job ->
                    job.cancel()
                    job.join()
                }
            }
            org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()
            AuraApiClient.baseLineUrl = prevBase
            Dispatchers.resetMain()
        }
    }

    @Test
    fun appUpdaterCheckForUpdateRespectsCancellation() = runBlocking {
        val job = kotlinx.coroutines.Job().apply { cancel() }
        val thrown = runCatching {
            kotlinx.coroutines.withContext(job) {
                com.aurastream.app.data.AppUpdater.checkForUpdate("0.1.174")
            }
        }.exceptionOrNull()
        assertTrue(
            "Expected CancellationException when coroutine is already cancelled, got: $thrown",
            thrown is kotlinx.coroutines.CancellationException
        )
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun pictureInPicturePreferencePersistsAcrossReloadAndCreatorsUseUniqueKeys() = runBlocking {
        Dispatchers.setMain(Dispatchers.Unconfined)
        val prevBase = AuraApiClient.currentBase
        val createdVms = mutableListOf<AuraViewModel>()
        try {
            AuraApiClient.baseLineUrl = "http://127.0.0.1:9"
            val ctx = ApplicationProvider.getApplicationContext<Context>()
            val key = "pip_pref_${System.nanoTime()}"
            val vm = AuraViewModel(AuraRepository(ctx, accountKey = key)).also { createdVms += it }

            assertTrue("Picture-in-Picture should default to enabled", vm.uiState.value.pictureInPictureEnabled)
            vm.setPictureInPictureEnabled(false)
            assertFalse(vm.uiState.value.pictureInPictureEnabled)

            delay(200L)

            val reloaded = AuraViewModel(AuraRepository(ctx, accountKey = key)).also { createdVms += it }
            assertFalse("Disabled Picture-in-Picture preference must persist across reload", reloaded.uiState.value.pictureInPictureEnabled)

            // Verify two id=0 creators produce distinct keys so Compose LazyRow never crashes
            val creatorA = Author(id = 0, name = "Studio Alpha")
            val creatorB = Author(id = 0, name = "Studio Beta")
            assertTrue(reloaded.creatorKey(creatorA) != reloaded.creatorKey(creatorB))
        } finally {
            createdVms.forEach { it.viewModelScope.cancel() }
            delay(50L)
            AuraApiClient.baseLineUrl = prevBase
            Dispatchers.resetMain()
        }
    }

    @Test
    fun probeLineRespectsCancellation() = runBlocking {
        val job = kotlinx.coroutines.Job().apply { cancel() }
        val thrown = runCatching {
            kotlinx.coroutines.withContext(job) {
                AuraApiClient.probeLine(
                    com.aurastream.app.data.LineItem("Loopback", "http://127.0.0.1:9", "127.0.0.1")
                )
            }
        }.exceptionOrNull()
        assertTrue(
            "Expected CancellationException when probeLine coroutine is cancelled, got: $thrown",
            thrown is kotlinx.coroutines.CancellationException
        )
    }

    @Test
    fun systemHealthCheckerRespectsCancellation() = runBlocking {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        val job = kotlinx.coroutines.Job().apply { cancel() }
        val thrown = runCatching {
            kotlinx.coroutines.withContext(job) {
                SystemHealthChecker.runDiagnostics(ctx)
            }
        }.exceptionOrNull()
        assertTrue(
            "Expected CancellationException when SystemHealthChecker coroutine is cancelled, got: $thrown",
            thrown is kotlinx.coroutines.CancellationException
        )
    }

    @Test
    fun precompiledTranslatorRegexesFormatRelativeTimeAndSanitizeOutput() {
        assertEquals("Just now", com.aurastream.app.data.DramaTranslator.formatRelativeTime("刚刚"))
        assertEquals("5m ago", com.aurastream.app.data.DramaTranslator.formatRelativeTime("5分钟前"))
        assertEquals("3h ago", com.aurastream.app.data.DramaTranslator.formatRelativeTime("3 小时前"))
        assertEquals("2mo ago", com.aurastream.app.data.DramaTranslator.formatRelativeTime("2个月前"))
        assertEquals(
            "StarlightVow",
            com.aurastream.app.data.HybridDramaTranslator.sanitizeOutput(
                com.aurastream.app.data.TranslationFieldKind.AUTHOR,
                "《Starlight Vow》 中文!"
            )
        )
        assertEquals(
            "Hidden Heir Returns",
            com.aurastream.app.data.HybridDramaTranslator.sanitizeOutput(
                com.aurastream.app.data.TranslationFieldKind.TITLE,
                "【hidden   heir returns】 测试"
            )
        )
    }
}
