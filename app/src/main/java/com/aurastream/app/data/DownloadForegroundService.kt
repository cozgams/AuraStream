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
    private var lastWakeLockAcquireMs: Long = 0L

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_CMD_PAUSE -> {
                _commands.tryEmit(DownloadNotificationCommand.PAUSE_ALL)
                releaseLocks()
                val pausePlan = synchronized(stateLock) {
                    val stop = !isServiceRunning && lastActiveCount == 0
                    val needDummyForeground = if (stop) {
                        shouldStopAfterForeground = false
                        val needed = pendingForegroundStart && !isServiceRunning
                        pendingForegroundStart = false
                        isServiceRunning = false
                        needed
                    } else {
                        false
                    }
                    Pair(stop, needDummyForeground)
                }
                if (pausePlan.first) {
                    if (pausePlan.second) {
                        ensureChannel(this)
                        val dummy = buildNotification(
                            context = this,
                            title = "Pausing downloads",
                            progress = 0,
                            activeCount = 1,
                            speedText = "",
                            paused = true,
                            waitingReason = "",
                            failed = false
                        )
                        promoteForegroundCompat(dummy)
                        stopForegroundCompat()
                    }
                    runCatching {
                        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager
                        nm?.cancel(NOTIFICATION_ID)
                    }
                    stopSelf(startId)
                }
                return START_NOT_STICKY
            }
            ACTION_CMD_RESUME -> {
                _commands.tryEmit(DownloadNotificationCommand.RESUME_ALL)
                return START_NOT_STICKY
            }
            ACTION_CMD_CANCEL -> {
                _commands.tryEmit(DownloadNotificationCommand.CANCEL_ALL)
                val needsDummyForeground = synchronized(stateLock) {
                    shouldStopAfterForeground = false
                    val needed = pendingForegroundStart && !isServiceRunning
                    pendingForegroundStart = false
                    isServiceRunning = false
                    needed
                }
                if (needsDummyForeground) {
                    ensureChannel(this)
                    val dummy = buildNotification(
                        context = this,
                        title = "Stopping downloads",
                        progress = 0,
                        activeCount = 1,
                        speedText = "",
                        paused = true,
                        waitingReason = "",
                        failed = false
                    )
                    promoteForegroundCompat(dummy)
                }
                releaseLocks()
                stopForegroundCompat()
                runCatching {
                    val nm = getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager
                    nm?.cancel(NOTIFICATION_ID)
                }
                stopSelf(startId)
                return START_NOT_STICKY
            }
            ACTION_STOP -> {
                val actionPlan = synchronized(stateLock) {
                    shouldStopAfterForeground = false
                    if (lastActiveCount > 0) {
                        val activeNotif = lastNotification ?: buildNotification(
                            context = this,
                            title = lastItemTitle.ifBlank { "AuraStream Downloads" },
                            progress = 0,
                            activeCount = lastActiveCount.coerceAtLeast(1),
                            speedText = "",
                            paused = lastPausedState == true,
                            waitingReason = lastWaitingState,
                            failed = lastFailedState
                        )
                        val needPromote = !isServiceRunning
                        if (!needPromote) {
                            pendingForegroundStart = false
                        }
                        Triple(true, needPromote, activeNotif)
                    } else {
                        val needDummy = pendingForegroundStart && !isServiceRunning
                        pendingForegroundStart = false
                        isServiceRunning = false
                        Triple(false, needDummy, null)
                    }
                }
                if (actionPlan.first) {
                    val activeNotif = actionPlan.third
                    if (actionPlan.second && activeNotif != null) {
                        ensureChannel(this)
                        val promoted = promoteForegroundCompat(activeNotif)
                        synchronized(stateLock) {
                            pendingForegroundStart = false
                            isServiceRunning = promoted
                        }
                    }
                    return START_NOT_STICKY
                }
                if (actionPlan.second) {
                    ensureChannel(this)
                    val dummy = buildNotification(
                        context = this,
                        title = "Stopping downloads",
                        progress = 0,
                        activeCount = 1,
                        speedText = "",
                        paused = true,
                        waitingReason = "",
                        failed = false
                    )
                    promoteForegroundCompat(dummy)
                }
                releaseLocks()
                stopForegroundCompat()
                stopSelf(startId)
                return START_NOT_STICKY
            }
            ACTION_UPDATE, null -> {
                val shouldStopNow = synchronized(stateLock) {
                    val stop = shouldStopAfterForeground && lastActiveCount == 0
                    shouldStopAfterForeground = false
                    if (stop) {
                        pendingForegroundStart = false
                        isServiceRunning = false
                    }
                    stop
                }
                if (shouldStopNow) {
                    ensureChannel(this)
                    val dummy = buildNotification(
                        context = this,
                        title = "Stopping downloads",
                        progress = 0,
                        activeCount = 1,
                        speedText = "",
                        paused = true,
                        waitingReason = "",
                        failed = false
                    )
                    promoteForegroundCompat(dummy)
                    releaseLocks()
                    stopForegroundCompat()
                    stopSelf(startId)
                    return START_NOT_STICKY
                }
                val title = intent?.getStringExtra(EXTRA_TITLE).orEmpty().ifBlank { "AuraStream Downloads" }
                val progress = intent?.getIntExtra(EXTRA_PROGRESS, 0)?.coerceIn(0, 100) ?: 0
                val activeCount = intent?.getIntExtra(EXTRA_ACTIVE_COUNT, 1)?.coerceAtLeast(1) ?: 1
                val speedText = intent?.getStringExtra(EXTRA_SPEED_TEXT).orEmpty()
                val paused = intent?.getBooleanExtra(EXTRA_PAUSED, false) ?: false
                val waitingReason = intent?.getStringExtra(EXTRA_WAITING_REASON).orEmpty()
                val failed = intent?.getBooleanExtra(EXTRA_FAILED, false) ?: false
                val holdLocks = intent?.getBooleanExtra(EXTRA_HOLD_LOCKS, !paused && !failed && !isNetworkWaitReason(waitingReason))
                    ?: (!paused && !failed && !isNetworkWaitReason(waitingReason))

                if (holdLocks) {
                    acquireLocks()
                } else {
                    releaseLocks()
                }

                ensureChannel(this)
                val notification = buildNotification(
                    context = this,
                    title = title,
                    progress = progress,
                    activeCount = activeCount,
                    speedText = speedText,
                    paused = paused,
                    waitingReason = waitingReason,
                    failed = failed
                )
                val promoted = promoteForegroundCompat(notification)
                synchronized(stateLock) {
                    pendingForegroundStart = false
                    isServiceRunning = promoted
                }
            }
        }
        return START_NOT_STICKY
    }

    @Suppress("OVERRIDE_DEPRECATION")
    override fun onTimeout(startId: Int) {
        handleTimeout(startId)
    }

    override fun onTimeout(startId: Int, fgsType: Int) {
        handleTimeout(startId)
    }

    private fun handleTimeout(startId: Int) {
        _commands.tryEmit(DownloadNotificationCommand.PAUSE_ALL)
        synchronized(stateLock) {
            pendingForegroundStart = false
            shouldStopAfterForeground = false
            isServiceRunning = false
        }
        releaseLocks()
        stopForegroundCompat()
        stopSelf(startId)
    }

    private fun promoteForegroundCompat(notification: Notification): Boolean {
        return runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                startForeground(
                    NOTIFICATION_ID,
                    notification,
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC
                )
            } else {
                startForeground(NOTIFICATION_ID, notification)
            }
            true
        }.getOrDefault(false)
    }

    override fun onDestroy() {
        synchronized(stateLock) {
            pendingForegroundStart = false
            shouldStopAfterForeground = false
            isServiceRunning = false
        }
        releaseLocks()
        stopForegroundCompat()
        super.onDestroy()
    }

    private fun acquireLocks() {
        val now = System.currentTimeMillis()
        runCatching {
            val pm = applicationContext.getSystemService(Context.POWER_SERVICE) as? PowerManager
            if (pm != null) {
                val wl = wakeLock ?: pm.newWakeLock(
                    PowerManager.PARTIAL_WAKE_LOCK,
                    "AuraStream:OfflineDownloadWakeLock"
                ).apply {
                    setReferenceCounted(false)
                }.also { wakeLock = it }
                if (!wl.isHeld || (now - lastWakeLockAcquireMs) >= WAKELOCK_RENEWAL_INTERVAL_MS) {
                    wl.acquire(WAKELOCK_TIMEOUT_MS)
                    lastWakeLockAcquireMs = now
                }
            }
        }
        runCatching {
            val wm = applicationContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager
            if (wm != null) {
                // WIFI_MODE_FULL_LOW_LATENCY is silently deactivated by Android 10+ whenever the app
                // is backgrounded or the screen turns off, allowing the Wi-Fi radio to enter DTIM
                // power-save sleep and throttling background download throughput.
                // WIFI_MODE_FULL_HIGH_PERF keeps Wi-Fi active at high throughput while backgrounded
                // or screen-off, and is released immediately on pause/idle/completion.
                @Suppress("DEPRECATION")
                val mode = backgroundWifiLockMode()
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
        lastWakeLockAcquireMs = 0L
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
        private const val WAKELOCK_TIMEOUT_MS = 30L * 60L * 1000L
        private const val WAKELOCK_RENEWAL_INTERVAL_MS = 8L * 60L * 1000L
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
        private const val EXTRA_FAILED = "extra_failed"
        private const val EXTRA_HOLD_LOCKS = "extra_hold_locks"

        private val _commands = MutableSharedFlow<DownloadNotificationCommand>(extraBufferCapacity = 8)
        val commands: SharedFlow<DownloadNotificationCommand> = _commands.asSharedFlow()

        private val stateLock = Any()

        @Volatile
        private var isServiceRunning: Boolean = false

        @Volatile
        private var pendingForegroundStart: Boolean = false

        @Volatile
        private var shouldStopAfterForeground: Boolean = false

        @Volatile
        private var lastUpdateSentMs: Long = 0L

        @Volatile
        private var lastLockRefreshSyncMs: Long = 0L

        @Volatile
        private var lastPausedState: Boolean? = null

        @Volatile
        private var lastFailedState: Boolean = false

        @Volatile
        private var lastWaitingState: String = ""

        @Volatile
        private var lastHoldLocksState: Boolean? = null

        @Volatile
        private var lastActiveCount: Int = 0

        @Volatile
        private var lastItemKey: String = ""

        @Volatile
        private var lastItemTitle: String = ""

        @Volatile
        private var lastNotification: Notification? = null

        @Suppress("DEPRECATION")
        internal fun backgroundWifiLockMode(): Int = WifiManager.WIFI_MODE_FULL_HIGH_PERF

        fun hasActiveDownloads(): Boolean {
            synchronized(stateLock) {
                return (isServiceRunning || pendingForegroundStart) &&
                    lastActiveCount > 0 &&
                    lastHoldLocksState == true
            }
        }

        private fun isNetworkWaitReason(reason: String?): Boolean {
            if (reason.isNullOrBlank()) return false
            return reason.startsWith("Waiting for internet", ignoreCase = true) ||
                reason.startsWith("Waiting for Wi-Fi", ignoreCase = true) ||
                reason.startsWith("Waiting for network", ignoreCase = true)
        }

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
            waitingReason: String,
            failed: Boolean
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
                    failed -> {
                        append(waitingReason.ifBlank { "Failed · Tap Retry" })
                        if (progress > 0) append(" · $progress%")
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

            val toggleAction = when {
                failed -> NotificationCompat.Action.Builder(
                    0,
                    "Retry",
                    actionPendingIntent(context, ACTION_CMD_RESUME, 101)
                ).build()
                paused -> NotificationCompat.Action.Builder(
                    0,
                    "Resume",
                    actionPendingIntent(context, ACTION_CMD_RESUME, 101)
                ).build()
                else -> NotificationCompat.Action.Builder(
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
                .setOngoing(!paused && !failed)
                .setOnlyAlertOnce(true)
                .setSilent(true)
                .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
                .setCategory(NotificationCompat.CATEGORY_PROGRESS)
                .setProgress(100, progress, progress <= 0 && !paused && !failed && waitingReason.isBlank())
                .setContentIntent(contentIntent)
                .addAction(toggleAction)
                .addAction(cancelAction)
                .build()
        }

        fun sync(context: Context, activeDownloads: Map<String, ActiveDownload>) {
            runCatching {
                val appCtx = context.applicationContext
                val values = activeDownloads.values
                val activeWorkers = values.filter {
                    it.isActivelyDownloading && !it.paused && it.failedReason == null && !isNetworkWaitReason(it.waitingReason)
                }
                val displayItem = activeWorkers.firstOrNull()
                    ?: values.firstOrNull { !it.paused && it.failedReason == null && !isNetworkWaitReason(it.waitingReason) }
                    ?: values.firstOrNull { !it.paused && it.failedReason == null }
                    ?: values.firstOrNull { it.failedReason != null }
                    ?: values.firstOrNull()
                if (displayItem == null) {
                    val stopAction = synchronized(stateLock) {
                        lastUpdateSentMs = 0L
                        lastLockRefreshSyncMs = 0L
                        lastPausedState = null
                        lastFailedState = false
                        lastWaitingState = ""
                        lastHoldLocksState = null
                        lastActiveCount = 0
                        lastItemKey = ""
                        lastItemTitle = ""
                        lastNotification = null
                        if (pendingForegroundStart && !isServiceRunning) {
                            // A startForegroundService() intent is already in flight; let onStartCommand()
                            // promote foreground and stop itself cleanly instead of racing with stopService().
                            shouldStopAfterForeground = true
                            false
                        } else if (isServiceRunning) {
                            isServiceRunning = false
                            true
                        } else {
                            false
                        }
                    }
                    if (stopAction) {
                        val stopIntent = Intent(appCtx, DownloadForegroundService::class.java).apply {
                            action = ACTION_STOP
                        }
                        runCatching { appCtx.startService(stopIntent) }
                            .onFailure { appCtx.stopService(stopIntent) }
                    }
                    val mgr = appCtx.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager
                    mgr?.cancel(NOTIFICATION_ID)
                    return
                }

                val now = System.currentTimeMillis()
                val waitingText = displayItem.waitingReason.orEmpty()
                val isFailed = displayItem.failedReason != null
                val holdLocksNow = activeWorkers.isNotEmpty() || values.any { item ->
                    !item.paused && item.failedReason == null && !isNetworkWaitReason(item.waitingReason)
                }
                val aggregateSpeed = activeWorkers.sumOf { it.speedBytesPerSec.coerceAtLeast(0L) }
                    .coerceAtLeast(displayItem.speedBytesPerSec.coerceAtLeast(0L))
                val speedText = if (!displayItem.paused && !isFailed && waitingText.isBlank() && aggregateSpeed > 0L) {
                    "${AuraApiClient.formatBytes(aggregateSpeed)}/s"
                } else ""

                // Determine under stateLock whether to throttle, update notification, startService, or startForegroundService
                val syncMode: Int // 0 = skip, 1 = notify only, 2 = notify + startService, 3 = startForegroundService + notify
                synchronized(stateLock) {
                    shouldStopAfterForeground = false
                    val needsWakeLockRefresh = holdLocksNow && (now - lastLockRefreshSyncMs >= WAKELOCK_RENEWAL_INTERVAL_MS)
                    val stateChanged = displayItem.paused != lastPausedState ||
                        isFailed != lastFailedState ||
                        waitingText != lastWaitingState ||
                        holdLocksNow != lastHoldLocksState ||
                        activeDownloads.size != lastActiveCount ||
                        displayItem.key != lastItemKey ||
                        displayItem.title != lastItemTitle
                    if ((isServiceRunning || pendingForegroundStart) &&
                        !stateChanged &&
                        !needsWakeLockRefresh &&
                        now - lastUpdateSentMs < 1_100L &&
                        displayItem.progressPercent in 1..99
                    ) {
                        syncMode = 0
                    } else {
                        lastUpdateSentMs = now
                        lastPausedState = displayItem.paused
                        lastFailedState = isFailed
                        lastWaitingState = waitingText
                        lastHoldLocksState = holdLocksNow
                        lastActiveCount = activeDownloads.size
                        lastItemKey = displayItem.key
                        lastItemTitle = displayItem.title
                        syncMode = when {
                            isServiceRunning -> {
                                if (stateChanged || needsWakeLockRefresh) {
                                    if (holdLocksNow) lastLockRefreshSyncMs = now
                                    2
                                } else {
                                    1
                                }
                            }
                            !pendingForegroundStart -> {
                                pendingForegroundStart = true
                                if (holdLocksNow) lastLockRefreshSyncMs = now
                                3
                            }
                            else -> 1
                        }
                    }
                }
                if (syncMode == 0) return

                ensureChannel(appCtx)
                val notification = buildNotification(
                    context = appCtx,
                    title = displayItem.title,
                    progress = displayItem.progressPercent.coerceIn(0, 100),
                    activeCount = activeDownloads.size.coerceAtLeast(1),
                    speedText = speedText,
                    paused = displayItem.paused,
                    waitingReason = waitingText,
                    failed = isFailed
                )
                synchronized(stateLock) {
                    lastNotification = notification
                }

                when (syncMode) {
                    1 -> {
                        val mgr = appCtx.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager
                        mgr?.notify(NOTIFICATION_ID, notification)
                    }
                    2 -> {
                        val mgr = appCtx.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager
                        mgr?.notify(NOTIFICATION_ID, notification)
                        val syncLockIntent = Intent(appCtx, DownloadForegroundService::class.java).apply {
                            action = ACTION_UPDATE
                            putExtra(EXTRA_TITLE, displayItem.title)
                            putExtra(EXTRA_PROGRESS, displayItem.progressPercent)
                            putExtra(EXTRA_ACTIVE_COUNT, activeDownloads.size)
                            putExtra(EXTRA_SPEED_TEXT, speedText)
                            putExtra(EXTRA_PAUSED, displayItem.paused)
                            putExtra(EXTRA_WAITING_REASON, waitingText)
                            putExtra(EXTRA_FAILED, isFailed)
                            putExtra(EXTRA_HOLD_LOCKS, holdLocksNow)
                        }
                        runCatching { appCtx.startService(syncLockIntent) }
                            .onFailure {
                                if (holdLocksNow) {
                                    runCatching { ContextCompat.startForegroundService(appCtx, syncLockIntent) }
                                }
                            }
                    }
                    3 -> {
                        val intent = Intent(appCtx, DownloadForegroundService::class.java).apply {
                            action = ACTION_UPDATE
                            putExtra(EXTRA_TITLE, displayItem.title)
                            putExtra(EXTRA_PROGRESS, displayItem.progressPercent)
                            putExtra(EXTRA_ACTIVE_COUNT, activeDownloads.size)
                            putExtra(EXTRA_SPEED_TEXT, speedText)
                            putExtra(EXTRA_PAUSED, displayItem.paused)
                            putExtra(EXTRA_WAITING_REASON, waitingText)
                            putExtra(EXTRA_FAILED, isFailed)
                            putExtra(EXTRA_HOLD_LOCKS, holdLocksNow)
                        }
                        val started = runCatching {
                            ContextCompat.startForegroundService(appCtx, intent)
                        }
                        if (started.isFailure) {
                            synchronized(stateLock) {
                                pendingForegroundStart = false
                                isServiceRunning = false
                            }
                        }
                        val mgr = appCtx.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager
                        mgr?.notify(NOTIFICATION_ID, notification)
                    }
                }
            }
        }
    }
}
