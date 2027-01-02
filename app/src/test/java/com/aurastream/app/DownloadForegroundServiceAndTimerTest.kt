package com.aurastream.app

import android.content.Context
import android.content.Intent
import androidx.test.core.app.ApplicationProvider
import com.aurastream.app.data.ActiveDownload
import com.aurastream.app.data.AuraRepository
import com.aurastream.app.data.DownloadForegroundService
import com.aurastream.app.ui.AuraViewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class DownloadForegroundServiceAndTimerTest {

    @Test
    fun actionCmdPausePromotesForegroundBeforeStoppingWhenStartIsInFlight() {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        val item = ActiveDownload(
            key = "401:1",
            videoId = 401,
            epNum = 1,
            title = "Series Test - EP 1",
            cover = "",
            progressPercent = 10,
            speedBytesPerSec = 2048L,
            totalBytes = 10000L,
            downloadedBytes = 1000L
        )
        // Queue startForegroundService(), then clear active items before service finishes starting
        DownloadForegroundService.sync(ctx, mapOf(item.key to item))
        DownloadForegroundService.sync(ctx, emptyMap())

        val pauseIntent = Intent(ctx, DownloadForegroundService::class.java).apply {
            action = "com.aurastream.app.action.DOWNLOAD_CMD_PAUSE"
        }
        val controller = Robolectric.buildService(
            DownloadForegroundService::class.java,
            pauseIntent
        ).create()
        controller.startCommand(0, 1)

        val shadowService = Shadows.shadowOf(controller.get())
        assertTrue(
            "ACTION_CMD_PAUSE must promote and cleanly stop foreground when startForegroundService was pending",
            shadowService.isForegroundStopped
        )
        assertTrue(
            "ACTION_CMD_PAUSE with empty queue must stop service cleanly",
            shadowService.isStoppedBySelf
        )
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun sleepTimerCancellationNeverTriggersPlaybackPauseToastOrIncrement() = runBlocking {
        Dispatchers.setMain(Dispatchers.Unconfined)
        try {
            val ctx = ApplicationProvider.getApplicationContext<Context>()
            val repo = AuraRepository(ctx, accountKey = "sleep_timer_cancel_regression_test")
            val vm = AuraViewModel(repo)

            vm.startSleepTimer(1)
            assertEquals(60, vm.uiState.value.sleepTimerRemainingSec)
            assertEquals(0, vm.uiState.value.sleepTimerTriggeredCount)

            vm.startSleepTimer(0)
            delay(150L)

            assertEquals(0, vm.uiState.value.sleepTimerRemainingSec)
            assertEquals(
                "Cancelling sleep timer must never spuriously trigger sleepTimerTriggeredCount",
                0,
                vm.uiState.value.sleepTimerTriggeredCount
            )
            assertEquals("Sleep timer off", vm.uiState.value.toastMessage)
        } finally {
            Dispatchers.resetMain()
        }
    }

    @Test
    fun shouldPostPauseFallbackNotification_guardsAgainstStaleSyncGenerationAndPausedState() {
        assertTrue(
            "Must post fresh paused fallback when no sync ran since ACTION_CMD_PAUSE and state was not already paused",
            DownloadForegroundService.shouldPostPauseFallbackNotification(
                capturedGeneration = 10L,
                currentGeneration = 10L,
                currentPausedState = false
            )
        )
        assertTrue(
            "Must post fallback when no prior paused state was recorded",
            DownloadForegroundService.shouldPostPauseFallbackNotification(
                capturedGeneration = 10L,
                currentGeneration = 10L,
                currentPausedState = null
            )
        )
        org.junit.Assert.assertFalse(
            "Must skip fallback notify when syncGeneration advanced concurrently",
            DownloadForegroundService.shouldPostPauseFallbackNotification(
                capturedGeneration = 10L,
                currentGeneration = 11L,
                currentPausedState = false
            )
        )
        org.junit.Assert.assertFalse(
            "Must skip fallback notify when service already synced paused state",
            DownloadForegroundService.shouldPostPauseFallbackNotification(
                capturedGeneration = 10L,
                currentGeneration = 10L,
                currentPausedState = true
            )
        )
    }
}
