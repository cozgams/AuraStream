package com.aurastream.app.data

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.wifi.WifiManager
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import com.aurastream.app.MainActivity
import com.aurastream.app.R
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow

enum class DownloadNotificationCommand {
    PAUSE_ALL,
    RESUME_ALL,
    CANCEL_ALL
}

/**
 * Lightweight Android Foreground Service (dataSync) that keeps active offline episode downloads
 * alive reliably in the background with a partial WakeLock + WifiLock (released immediately on
 * pause/completion) and interactive Pause / Resume / Cancel notification controls.
 * Calls startForegroundService once when transitioning from idle; subsequent progress ticks
 * update the existing notification directly via NotificationManager to avoid Binder IPC churn.
 * Zero emojis in any notification text.
 * This App Created by AAA. All rights reserved.
 */
class DownloadForegroundService : Service() {

    private var wakeLock: PowerManager.WakeLock? = null
    private var wifiLock: WifiManager.WifiLock? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_CMD_PAUSE -> {
                _commands.tryEmit(DownloadNotificationCommand.PAUSE_ALL)
                releaseLocks()
                return START_NOT_STICKY
            }
            ACTION_CMD_RESUME -> {
                _commands.tryEmit(DownloadNotificationCommand.RESUME_ALL)
                return START_NOT_STICKY
            }
            ACTION_CMD_CANCEL -> {
                _commands.tryEmit(DownloadNotificationCommand.CANCEL_ALL)
                isServiceRunning = false
                releaseLocks()
                stopForegroundCompat()
                stopSelf()
                return START_NOT_STICKY
            }
            ACTION_STOP -> {
                isServiceRunning = false
                releaseLocks()
                stopForegroundCompat()
                stopSelf()
                return START_NOT_STICKY
            }
            ACTION_UPDATE, null -> {
                val title = intent?.getStringExtra(EXTRA_TITLE).orEmpty().ifBlank { "AuraStream Downloads" }
                val progress = intent?.getIntExtra(EXTRA_PROGRESS, 0)?.coerceIn(0, 100) ?: 0
                val activeCount = intent?.getIntExtra(EXTRA_ACTIVE_COUNT, 1)?.coerceAtLeast(1) ?: 1
                val speedText = intent?.getStringExtra(EXTRA_SPEED_TEXT).orEmpty()
                val paused = intent?.getBooleanExtra(EXTRA_PAUSED, false) ?: false
                val waitingReason = intent?.getStringExtra(EXTRA_WAITING_REASON).orEmpty()

                if (paused) {
                    releaseLocks()
                } else {
                    acquireLocks()
                }

                ensureChannel(this)
                val notification = buildNotification(
                    context = this,
                    title = title,
                    progress = progress,
                    activeCount = activeCount,
                    speedText = speedText,
                    paused = paused,
                    waitingReason = waitingReason
                )
                runCatching {
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                        startForeground(
                            NOTIFICATION_ID,
                            notification,
                            ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC
                        )
                    } else {
                        startForeground(NOTIFICATION_ID, notification)
                    }
                    isServiceRunning = true
                }.onFailure {
                    isServiceRunning = false
                }
            }
        }
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        isServiceRunning = false
        releaseLocks()
        stopForegroundCompat()
        super.onDestroy()
    }

    private fun acquireLocks() {
        runCatching {
            val pm = applicationContext.getSystemService(Context.POWER_SERVICE) as? PowerManager
            if (pm != null) {
                val wl = wakeLock ?: pm.newWakeLock(
                    PowerManager.PARTIAL_WAKE_LOCK,
                    "AuraStream:OfflineDownloadWakeLock"
                ).apply {
                    setReferenceCounted(false)
                }.also { wakeLock = it }
                if (!wl.isHeld) {
                    wl.acquire(30L * 60L * 1000L)
                }
            }
        }
        runCatching {
            val wm = applicationContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager
            if (wm != null) {
                @Suppress("DEPRECATION")
                val mode = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    WifiManager.WIFI_MODE_FULL_LOW_LATENCY
                } else {
                    WifiManager.WIFI_MODE_FULL_HIGH_PERF
                }
                val wfl = wifiLock ?: wm.createWifiLock(mode, "AuraStream:OfflineDownloadWifiLock").apply {
                    setReferenceCounted(false)
                }.also { wifiLock = it }
                if (!wfl.isHeld) {
                    wfl.acquire()
                }
            }
        }
    }

    private fun releaseLocks() {
        runCatching {
            if (wakeLock?.isHeld == true) wakeLock?.release()
        }
        runCatching {
            if (wifiLock?.isHeld == true) wifiLock?.release()
        }
    }

    private fun stopForegroundCompat() {
        runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
                stopForeground(STOP_FOREGROUND_REMOVE)
            } else {
                @Suppress("DEPRECATION")
                stopForeground(true)
            }
        }
    }

    companion object {
        private const val CHANNEL_ID = "aurastream_offline_downloads"
        private const val NOTIFICATION_ID = 4201
        private const val ACTION_UPDATE = "com.aurastream.app.action.DOWNLOAD_UPDATE"
        private const val ACTION_STOP = "com.aurastream.app.action.DOWNLOAD_STOP"
        private const val ACTION_CMD_PAUSE = "com.aurastream.app.action.DOWNLOAD_CMD_PAUSE"
        private const val ACTION_CMD_RESUME = "com.aurastream.app.action.DOWNLOAD_CMD_RESUME"
        private const val ACTION_CMD_CANCEL = "com.aurastream.app.action.DOWNLOAD_CMD_CANCEL"
        private const val EXTRA_TITLE = "extra_title"
        private const val EXTRA_PROGRESS = "extra_progress"
        private const val EXTRA_ACTIVE_COUNT = "extra_active_count"
        private const val EXTRA_SPEED_TEXT = "extra_speed_text"
        private const val EXTRA_PAUSED = "extra_paused"
        private const val EXTRA_WAITING_REASON = "extra_waiting_reason"

        private val _commands = MutableSharedFlow<DownloadNotificationCommand>(extraBufferCapacity = 8)
        val commands: SharedFlow<DownloadNotificationCommand> = _commands.asSharedFlow()

        @Volatile
        private var isServiceRunning: Boolean = false

        @Volatile
        private var lastUpdateSentMs: Long = 0L

        @Volatile
        private var lastPausedState: Boolean? = null

        @Volatile
        private var lastWaitingState: String = ""

        @Volatile
        private var lastActiveCount: Int = 0

        private fun ensureChannel(context: Context) {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                val mgr = context.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager ?: return
                if (mgr.getNotificationChannel(CHANNEL_ID) == null) {
                    val channel = NotificationChannel(
                        CHANNEL_ID,
                        "Offline Downloads",
                        NotificationManager.IMPORTANCE_LOW
                    ).apply {
                        description = "Shows progress while episodes are downloading for offline viewing"
                        setShowBadge(false)
                    }
                    mgr.createNotificationChannel(channel)
                }
            }
        }

        private fun actionPendingIntent(context: Context, action: String, reqCode: Int): PendingIntent {
            val intent = Intent(context, DownloadForegroundService::class.java).apply {
                this.action = action
            }
            return PendingIntent.getService(
                context,
                reqCode,
                intent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
        }

        private fun buildNotification(
            context: Context,
            title: String,
            progress: Int,
            activeCount: Int,
            speedText: String,
            paused: Boolean,
            waitingReason: String
        ): Notification {
            val openIntent = Intent(context, MainActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
            }
            val contentIntent = PendingIntent.getActivity(
                context,
                0,
                openIntent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )

            val statusLine = buildString {
                when {
                    paused -> {
                        append("Paused · $progress%")
                    }
                    waitingReason.isNotBlank() -> {
                        append(waitingReason)
                        if (progress > 0) append(" · $progress%")
                    }
                    else -> {
                        append("$progress%")
                        if (speedText.isNotBlank()) {
                            append(" · ")
                            append(speedText)
                        }
                    }
                }
                if (activeCount > 1) {
                    append(" · $activeCount in queue")
                }
            }

            val toggleAction = if (paused) {
                NotificationCompat.Action.Builder(
                    0,
                    "Resume",
                    actionPendingIntent(context, ACTION_CMD_RESUME, 101)
                ).build()
            } else {
                NotificationCompat.Action.Builder(
                    0,
                    "Pause",
                    actionPendingIntent(context, ACTION_CMD_PAUSE, 102)
                ).build()
            }
            val cancelAction = NotificationCompat.Action.Builder(
                0,
                "Cancel",
                actionPendingIntent(context, ACTION_CMD_CANCEL, 103)
            ).build()

            return NotificationCompat.Builder(context, CHANNEL_ID)
                .setSmallIcon(R.drawable.ic_stat_aurastream)
                .setContentTitle(title)
                .setContentText(statusLine)
                .setOngoing(!paused)
                .setOnlyAlertOnce(true)
                .setSilent(true)
                .setCategory(NotificationCompat.CATEGORY_PROGRESS)
                .setProgress(100, progress, progress <= 0 && !paused && waitingReason.isBlank())
                .setContentIntent(contentIntent)
                .addAction(toggleAction)
                .addAction(cancelAction)
                .build()
        }

        fun sync(context: Context, activeDownloads: Map<String, ActiveDownload>) {
            runCatching {
                val appCtx = context.applicationContext
                val displayItem = activeDownloads.values.firstOrNull { !it.paused }
                    ?: activeDownloads.values.firstOrNull()
                if (displayItem == null) {
                    lastUpdateSentMs = 0L
                    lastPausedState = null
                    lastWaitingState = ""
                    lastActiveCount = 0
                    if (isServiceRunning) {
                        isServiceRunning = false
                        val stopIntent = Intent(appCtx, DownloadForegroundService::class.java).apply {
                            action = ACTION_STOP
                        }
                        appCtx.stopService(stopIntent)
                    }
                    val mgr = appCtx.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager
                    mgr?.cancel(NOTIFICATION_ID)
                    return
                }

                val now = System.currentTimeMillis()
                val waitingText = displayItem.waitingReason.orEmpty()
                val stateChanged = displayItem.paused != lastPausedState ||
                    waitingText != lastWaitingState ||
                    activeDownloads.size != lastActiveCount
                if (isServiceRunning && !stateChanged && now - lastUpdateSentMs < 850L && displayItem.progressPercent in 1..99) {
                    return
                }
                lastUpdateSentMs = now
                lastPausedState = displayItem.paused
                lastWaitingState = waitingText
                lastActiveCount = activeDownloads.size

                val speedText = if (!displayItem.paused && waitingText.isBlank() && displayItem.speedBytesPerSec > 0L) {
                    "${AuraApiClient.formatBytes(displayItem.speedBytesPerSec)}/s"
                } else ""

                ensureChannel(appCtx)
                val notification = buildNotification(
                    context = appCtx,
                    title = displayItem.title,
                    progress = displayItem.progressPercent.coerceIn(0, 100),
                    activeCount = activeDownloads.size.coerceAtLeast(1),
                    speedText = speedText,
                    paused = displayItem.paused,
                    waitingReason = waitingText
                )

                if (isServiceRunning) {
                    // Update foreground notification directly without redundant service restarts
                    val mgr = appCtx.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager
                    mgr?.notify(NOTIFICATION_ID, notification)
                    if (stateChanged) {
                        // Also notify service so WakeLock/WifiLock state toggles immediately on pause/resume
                        val syncLockIntent = Intent(appCtx, DownloadForegroundService::class.java).apply {
                            action = ACTION_UPDATE
                            putExtra(EXTRA_TITLE, displayItem.title)
                            putExtra(EXTRA_PROGRESS, displayItem.progressPercent)
                            putExtra(EXTRA_ACTIVE_COUNT, activeDownloads.size)
                            putExtra(EXTRA_SPEED_TEXT, speedText)
                            putExtra(EXTRA_PAUSED, displayItem.paused)
                            putExtra(EXTRA_WAITING_REASON, waitingText)
                        }
                        runCatching { appCtx.startService(syncLockIntent) }
                    }
                } else {
                    val intent = Intent(appCtx, DownloadForegroundService::class.java).apply {
                        action = ACTION_UPDATE
                        putExtra(EXTRA_TITLE, displayItem.title)
                        putExtra(EXTRA_PROGRESS, displayItem.progressPercent)
                        putExtra(EXTRA_ACTIVE_COUNT, activeDownloads.size)
                        putExtra(EXTRA_SPEED_TEXT, speedText)
                        putExtra(EXTRA_PAUSED, displayItem.paused)
                        putExtra(EXTRA_WAITING_REASON, waitingText)
                    }
                    val started = runCatching {
                        ContextCompat.startForegroundService(appCtx, intent)
                    }
                    if (started.isSuccess) {
                        isServiceRunning = true
                    } else {
                        // Fallback if Android 12+ prevents background FGS start: still show notification progress
                        isServiceRunning = false
                        val mgr = appCtx.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager
                        mgr?.notify(NOTIFICATION_ID, notification)
                    }
                }
            }
        }
    }
}
