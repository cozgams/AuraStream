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
import android.os.Handler
import android.os.IBinder
import android.os.Looper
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
    private var lowLatencyWifiLock: WifiManager.WifiLock? = null
    private var lastWakeLockAcquireMs: Long = 0L
    private val mainHandler = Handler(Looper.getMainLooper())
    private val wakeLockRenewRunnable = object : Runnable {
        override fun run() {
            val shouldKeepHolding = synchronized(stateLock) {
                isServiceRunning && lastHoldLocksState == true && (lastActiveCount > 0 || parallelCcActiveCount > 0)
            }
            if (shouldKeepHolding) {
                val needWifi = synchronized(stateLock) { lastHoldWifiState == true }
                acquireLocks(needWifiLock = needWifi)
            }
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_CMD_PAUSE -> {
                val prePauseState = synchronized(stateLock) {
                    val hasReceiver = (_commands.subscriptionCount.value > 0 && lastActiveCount > 0) ||
                        BackgroundDownloadRunner.hasManagedTasks()
                    val stop = (!isServiceRunning && lastActiveCount == 0 && parallelCcActiveCount == 0) ||
                        (!hasReceiver && parallelCcActiveCount == 0)
                    val needPromotePending = (pendingForegroundStart || Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) && !isServiceRunning
                    val gen = syncGeneration
                    val title = lastItemTitle
                    val count = lastActiveCount
                    val ccCount = parallelCcActiveCount
                    if (stop) {
                        shouldStopAfterForeground = false
                        pendingForegroundStart = false
                        pendingForegroundStartAtMs = 0L
                        isServiceRunning = false
                    }
                    listOf(stop, needPromotePending, gen, title, count, ccCount)
                }
                val stopNow = prePauseState[0] as Boolean
                val needPromotePending = prePauseState[1] as Boolean
                val capturedGen = prePauseState[2] as Long
                val capturedTitle = prePauseState[3] as String
                val capturedCount = prePauseState[4] as Int
                val capturedCcCount = prePauseState[5] as Int

                _commands.tryEmit(DownloadNotificationCommand.PAUSE_ALL)
                releaseLocks()
                if (stopNow) {
                    if (needPromotePending) {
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
                } else if (needPromotePending) {
                    ensureChannel(this)
                    val activeNotif = synchronized(stateLock) {
                        lastNotification?.takeIf {
                            syncGeneration != capturedGen && (lastPausedState == true || lastActiveCount > 0)
                        }
                    } ?: buildNotification(
                        context = this,
                        title = capturedTitle.ifBlank { "AuraStream Downloads" },
                        progress = 0,
                        activeCount = capturedCount.coerceAtLeast(1),
                        speedText = "",
                        paused = true,
                        waitingReason = "",
                        failed = false,
                        parallelCcCount = capturedCcCount
                    )
                    val promoted = promoteForegroundCompat(activeNotif)
                    val postPromote = synchronized(stateLock) {
                        pendingForegroundStart = false
                        pendingForegroundStartAtMs = 0L
                        isServiceRunning = promoted
                        if (!promoted) {
                            lastForegroundStartFailureMs = monotonicNowMs()
                        }
                        val keepCc = parallelCcActiveCount > 0
                        val allowFallbackNotify = shouldPostPauseFallbackNotification(
                            capturedGeneration = capturedGen,
                            currentGeneration = syncGeneration,
                            currentPausedState = lastPausedState
                        )
                        keepCc to allowFallbackNotify
                    }
                    if (!promoted) {
                        releaseLocks()
                        stopSelf(startId)
                    } else if (!postPromote.first) {
                        runCatching { stopForeground(STOP_FOREGROUND_DETACH) }
                        if (postPromote.second) {
                            runCatching {
                                val nm = getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager
                                nm?.notify(NOTIFICATION_ID, activeNotif)
                            }
                        }
                        synchronized(stateLock) {
                            isServiceRunning = false
                        }
                        stopSelf(startId)
                    }
                }
                return START_NOT_STICKY
            }
            ACTION_CMD_RESUME -> {
                val hasReceiver = (_commands.subscriptionCount.value > 0 && lastActiveCount > 0) ||
                    BackgroundDownloadRunner.hasManagedTasks()
                if (!hasReceiver) {
                    val needPromote = synchronized(stateLock) {
                        val needed = (pendingForegroundStart || Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) && !isServiceRunning
                        pendingForegroundStart = false
                        pendingForegroundStartAtMs = 0L
                        isServiceRunning = false
                        shouldStopAfterForeground = false
                        needed
                    }
                    if (needPromote) {
                        ensureChannel(this)
                        val dummy = buildNotification(
                            context = this,
                            title = "Downloads unavailable",
                            progress = 0,
                            activeCount = 1,
                            speedText = "",
                            paused = true,
                            waitingReason = "Open app to resume",
                            failed = false
                        )
                        promoteForegroundCompat(dummy)
                        stopForegroundCompat()
                    }
                    releaseLocks()
                    runCatching {
                        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager
                        nm?.cancel(NOTIFICATION_ID)
                    }
                    stopSelf(startId)
                    return START_NOT_STICKY
                }
                val resumePlan = synchronized(stateLock) {
                    val needPromotePending = !isServiceRunning
                    Pair(needPromotePending, lastNotification)
                }
                if (resumePlan.first) {
                    ensureChannel(this)
                    val activeNotif = resumePlan.second ?: buildNotification(
                        context = this,
                        title = lastItemTitle.ifBlank { "Resuming downloads" },
                        progress = 0,
                        activeCount = lastActiveCount.coerceAtLeast(1),
                        speedText = "",
                        paused = false,
                        waitingReason = "",
                        failed = false
                    )
                    val promoted = promoteForegroundCompat(activeNotif)
                    synchronized(stateLock) {
                        pendingForegroundStart = false
                        pendingForegroundStartAtMs = 0L
                        isServiceRunning = promoted
                        if (!promoted) {
                            lastForegroundStartFailureMs = monotonicNowMs()
                        } else {
                            lastHoldLocksState = true
                            lastHoldWifiState = true
                        }
                    }
                    if (!promoted) {
                        releaseLocks()
                        stopSelf(startId)
                        return START_NOT_STICKY
                    } else {
                        acquireLocks(needWifiLock = true)
                    }
                }
                _commands.tryEmit(DownloadNotificationCommand.RESUME_ALL)
                return START_NOT_STICKY
            }
            ACTION_CMD_CANCEL -> {
                val needsDummyForeground = synchronized(stateLock) {
                    shouldStopAfterForeground = false
                    parallelCcActiveCount = 0
                    parallelCcLabel = ""
                    lastActiveDownloadsSnapshot = emptyMap()
                    lastActiveCount = 0
                    lastHoldLocksState = null
                    lastHoldWifiState = null
                    lastNotification = null
                    syncGeneration++
                    val needed = (pendingForegroundStart || Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) && !isServiceRunning
                    pendingForegroundStart = false
                    pendingForegroundStartAtMs = 0L
                    isServiceRunning = false
                    needed
                }
                _commands.tryEmit(DownloadNotificationCommand.CANCEL_ALL)
                runCatching { OfflineMediaPipeline.cancelAll() }
                if (needsDummyForeground) {
                    ensureChannel(this)
                    val dummy = buildNotification(
                        context = this,
                        title = "Stopping background tasks",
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
                    if (lastActiveCount > 0 || parallelCcActiveCount > 0) {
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
                            pendingForegroundStartAtMs = 0L
                        }
                        Triple(true, needPromote, activeNotif)
                    } else {
                        val needDummy = pendingForegroundStart && !isServiceRunning
                        pendingForegroundStart = false
                        pendingForegroundStartAtMs = 0L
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
                            pendingForegroundStartAtMs = 0L
                            isServiceRunning = promoted
                            if (promoted) {
                                lastForegroundStartFailureMs = 0L
                            } else {
                                lastForegroundStartFailureMs = monotonicNowMs()
                            }
                        }
                        if (!promoted) {
                            releaseLocks()
                            stopSelf(startId)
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
                    val stop = shouldStopAfterForeground && lastActiveCount == 0 && parallelCcActiveCount == 0
                    shouldStopAfterForeground = false
                    if (stop) {
                        pendingForegroundStart = false
                        pendingForegroundStartAtMs = 0L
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
                val holdWifi = intent?.getBooleanExtra(EXTRA_HOLD_WIFI_LOCK, holdLocks)
                    ?: holdLocks
                val ccOnlyMode = intent?.getBooleanExtra(EXTRA_CC_ONLY_MODE, false) ?: false
                val parallelCcCount = intent?.getIntExtra(EXTRA_PARALLEL_CC_COUNT, 0)?.coerceAtLeast(0) ?: 0

                ensureChannel(this)
                val intentGeneration = intent?.getLongExtra(EXTRA_SYNC_GENERATION, -1L) ?: -1L
                val shouldAbortStaleEmptyIntent = synchronized(stateLock) {
                    intentGeneration >= 0L &&
                        intentGeneration < syncGeneration &&
                        lastActiveCount <= 0 &&
                        parallelCcActiveCount <= 0
                }
                val fallbackNotification = buildNotification(
                    context = this,
                    title = title,
                    progress = progress,
                    activeCount = activeCount,
                    speedText = speedText,
                    paused = paused,
                    waitingReason = waitingReason,
                    failed = failed,
                    ccOnlyMode = ccOnlyMode,
                    parallelCcCount = parallelCcCount
                )
                if (shouldAbortStaleEmptyIntent) {
                    promoteForegroundCompat(fallbackNotification)
                    synchronized(stateLock) {
                        isServiceRunning = false
                        pendingForegroundStart = false
                        pendingForegroundStartAtMs = 0L
                    }
                    releaseLocks()
                    stopForegroundCompat()
                    stopSelf(startId)
                    return START_NOT_STICKY
                }
                val effectivePlan = synchronized(stateLock) {
                    val isStaleSyncIntent = intentGeneration >= 0L &&
                        intentGeneration < syncGeneration &&
                        (lastActiveCount > 0 || parallelCcActiveCount > 0)
                    val cachedNotif = lastNotification
                    val notif = if (isStaleSyncIntent && cachedNotif != null) cachedNotif else fallbackNotification
                    val locks = if (isStaleSyncIntent && lastHoldLocksState != null) {
                        lastHoldLocksState == true
                    } else {
                        holdLocks
                    }
                    val wifi = if (isStaleSyncIntent && lastHoldWifiState != null) {
                        lastHoldWifiState == true
                    } else {
                        holdWifi
                    }
                    Triple(notif, locks, wifi)
                }
                val promoted = promoteForegroundCompat(effectivePlan.first)
                synchronized(stateLock) {
                    pendingForegroundStart = false
                    pendingForegroundStartAtMs = 0L
                    isServiceRunning = promoted
                    if (promoted) {
                        lastForegroundStartFailureMs = 0L
                    } else {
                        lastForegroundStartFailureMs = monotonicNowMs()
                    }
                }
                if (promoted) {
                    if (effectivePlan.second) {
                        acquireLocks(needWifiLock = effectivePlan.third)
                    } else {
                        releaseLocks()
                        // Detach non-ongoing paused/failed/waiting notification and stop FGS to save dataSync quota.
                        runCatching { stopForeground(STOP_FOREGROUND_DETACH) }
                        runCatching {
                            val nm = getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager
                            nm?.notify(NOTIFICATION_ID, effectivePlan.first)
                        }
                        synchronized(stateLock) {
                            isServiceRunning = false
                            pendingForegroundStart = false
                            pendingForegroundStartAtMs = 0L
                        }
                        stopSelf(startId)
                    }
                } else {
                    releaseLocks()
                    stopSelf(startId)
                }
            }
        }
        return START_NOT_STICKY
    }

    override fun onTaskRemoved(rootIntent: Intent?) {
        val shouldStop = synchronized(stateLock) {
            lastActiveCount <= 0 &&
                parallelCcActiveCount <= 0 &&
                lastHoldLocksState != true &&
                !BackgroundDownloadRunner.hasActiveTasks() &&
                !OfflineMediaPipeline.hasActiveCcTasks()
        }
        if (shouldStop) {
            releaseLocks()
            stopForegroundCompat()
            stopSelf()
        }
        super.onTaskRemoved(rootIntent)
    }

    @Suppress("OVERRIDE_DEPRECATION")
    override fun onTimeout(startId: Int) {
        handleTimeout(startId)
    }

    override fun onTimeout(startId: Int, fgsType: Int) {
        handleTimeout(startId)
    }

    private fun handleTimeout(startId: Int) {
        synchronized(stateLock) {
            pendingForegroundStart = false
            pendingForegroundStartAtMs = 0L
            shouldStopAfterForeground = false
            isServiceRunning = false
            lastActiveCount = 0
            lastForegroundStartFailureMs = monotonicNowMs()
            parallelCcActiveCount = 0
            parallelCcLabel = ""
            lastActiveDownloadsSnapshot = emptyMap()
            syncGeneration++
            lastHoldLocksState = null
            lastHoldWifiState = null
            lastNotification = null
        }
        _commands.tryEmit(DownloadNotificationCommand.PAUSE_ALL)
        runCatching { OfflineMediaPipeline.cancelAll() }
        releaseLocks()
        stopForegroundCompat()
        runCatching {
            val nm = getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager
            nm?.cancel(NOTIFICATION_ID)
        }
        stopSelf()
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
        val keepNonOngoingNotification: Boolean
        val preservedNotif: Notification?
        synchronized(stateLock) {
            pendingForegroundStart = false
            pendingForegroundStartAtMs = 0L
            shouldStopAfterForeground = false
            isServiceRunning = false
            keepNonOngoingNotification = lastActiveCount > 0 &&
                lastHoldLocksState == false &&
                (lastPausedState == true || lastFailedState || lastWaitingState.isNotBlank())
            preservedNotif = if (keepNonOngoingNotification) lastNotification else null
        }
        releaseLocks()
        if (keepNonOngoingNotification) {
            runCatching { stopForeground(STOP_FOREGROUND_DETACH) }
            if (preservedNotif != null) {
                runCatching {
                    val mgr = getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager
                    mgr?.notify(NOTIFICATION_ID, preservedNotif)
                }
            }
        } else {
            stopForegroundCompat()
        }
        super.onDestroy()
    }

    private fun acquireLocks(needWifiLock: Boolean = true) {
        val now = monotonicNowMs()
        runCatching {
            val pm = applicationContext.getSystemService(Context.POWER_SERVICE) as? PowerManager
            if (pm != null) {
                val wl = wakeLock ?: pm.newWakeLock(
                    PowerManager.PARTIAL_WAKE_LOCK,
                    "AuraStream:OfflineDownloadWakeLock"
                ).apply {
                    setReferenceCounted(false)
                }.also { wakeLock = it }
                val wakeElapsed = now - lastWakeLockAcquireMs
                if (!wl.isHeld || wakeElapsed < 0L || wakeElapsed >= WAKELOCK_RENEWAL_INTERVAL_MS) {
                    wl.acquire(WAKELOCK_TIMEOUT_MS)
                    lastWakeLockAcquireMs = now
                }
            }
        }
        if (needWifiLock) {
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
                    // On Android 10–16 (API 29+), WIFI_MODE_FULL_HIGH_PERF is deprecated and ignored by
                    // modern Wi-Fi HALs; also hold WIFI_MODE_FULL_LOW_LATENCY alongside HIGH_PERF so
                    // background FGS downloads sustain full foreground throughput without DTIM sleep.
                    if (usesDualLowLatencyWifiLock()) {
                        @android.annotation.SuppressLint("InlinedApi")
                        val llLock = lowLatencyWifiLock ?: wm.createWifiLock(
                            WifiManager.WIFI_MODE_FULL_LOW_LATENCY,
                            "AuraStream:OfflineDownloadLowLatencyWifiLock"
                        ).apply {
                            setReferenceCounted(false)
                        }.also { lowLatencyWifiLock = it }
                        if (!llLock.isHeld) {
                            llLock.acquire()
                        }
                    }
                }
            }
        } else {
            runCatching {
                if (wifiLock?.isHeld == true) wifiLock?.release()
            }
            runCatching {
                if (lowLatencyWifiLock?.isHeld == true) lowLatencyWifiLock?.release()
            }
        }
        mainHandler.removeCallbacks(wakeLockRenewRunnable)
        mainHandler.postDelayed(wakeLockRenewRunnable, WAKELOCK_RENEWAL_INTERVAL_MS)
    }

    private fun releaseLocks() {
        mainHandler.removeCallbacks(wakeLockRenewRunnable)
        lastWakeLockAcquireMs = 0L
        runCatching {
            if (wakeLock?.isHeld == true) wakeLock?.release()
        }
        runCatching {
            if (wifiLock?.isHeld == true) wifiLock?.release()
        }
        runCatching {
            if (lowLatencyWifiLock?.isHeld == true) lowLatencyWifiLock?.release()
        }
    }

    private fun stopForegroundCompat() {
        runCatching {
            stopForeground(STOP_FOREGROUND_REMOVE)
        }
    }

    companion object {
        private const val CHANNEL_ID = "aurastream_offline_downloads"
        private const val NOTIFICATION_ID = 4201
        private const val WAKELOCK_TIMEOUT_MS = 30L * 60L * 1000L
        private const val WAKELOCK_RENEWAL_INTERVAL_MS = 8L * 60L * 1000L
        internal const val FOREGROUND_START_RETRY_COOLDOWN_MS = 15_000L
        internal const val PENDING_START_TIMEOUT_MS = 4_000L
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
        private const val EXTRA_HOLD_WIFI_LOCK = "extra_hold_wifi_lock"
        private const val EXTRA_SYNC_GENERATION = "extra_sync_generation"
        private const val EXTRA_CC_ONLY_MODE = "extra_cc_only_mode"
        private const val EXTRA_PARALLEL_CC_COUNT = "extra_parallel_cc_count"

        private val _commands = MutableSharedFlow<DownloadNotificationCommand>(extraBufferCapacity = 8)
        val commands: SharedFlow<DownloadNotificationCommand> = _commands.asSharedFlow()

        private val stateLock = Any()

        @Volatile
        private var isServiceRunning: Boolean = false

        @Volatile
        private var pendingForegroundStart: Boolean = false

        @Volatile
        private var pendingForegroundStartAtMs: Long = 0L

        @Volatile
        private var shouldStopAfterForeground: Boolean = false

        @Volatile
        private var lastUpdateSentMs: Long = 0L

        @Volatile
        private var lastLockRefreshSyncMs: Long = 0L

        @Volatile
        private var lastForegroundStartFailureMs: Long = 0L

        private val MONOTONIC_ORIGIN_NS: Long = System.nanoTime()

        private fun monotonicNowMs(): Long =
            ((System.nanoTime() - MONOTONIC_ORIGIN_NS) / 1_000_000L).coerceAtLeast(0L) + 1L

        fun detachIfIdle(context: Context) {
            val snap = synchronized(stateLock) {
                if (!isServiceRunning || parallelCcActiveCount > 0) return
                HashMap(lastActiveDownloadsSnapshot)
            }
            sync(context, snap)
        }

        fun clearForegroundStartCooldown() {
            synchronized(stateLock) {
                lastForegroundStartFailureMs = 0L
                val now = monotonicNowMs()
                val pendingElapsed = now - pendingForegroundStartAtMs
                if (pendingForegroundStart &&
                    pendingForegroundStartAtMs > 0L &&
                    (pendingElapsed < 0L || pendingElapsed >= PENDING_START_TIMEOUT_MS)
                ) {
                    pendingForegroundStart = false
                    pendingForegroundStartAtMs = 0L
                }
            }
        }

        internal fun shouldPostPauseFallbackNotification(
            capturedGeneration: Long,
            currentGeneration: Long,
            currentPausedState: Boolean?
        ): Boolean = capturedGeneration == currentGeneration && currentPausedState != true

        internal fun shouldAttemptForegroundStart(
            isServiceRunning: Boolean,
            pendingForegroundStart: Boolean,
            nowMs: Long,
            lastFailureMs: Long,
            pendingStartedAtMs: Long = 0L
        ): Boolean {
            if (isServiceRunning) return false
            if (pendingForegroundStart) {
                val pendingElapsed = nowMs - pendingStartedAtMs
                val pendingTimedOut = pendingStartedAtMs > 0L &&
                    (pendingElapsed < 0L || pendingElapsed >= PENDING_START_TIMEOUT_MS)
                if (!pendingTimedOut) return false
            }
            if (lastFailureMs <= 0L) return true
            val failureElapsed = nowMs - lastFailureMs
            return failureElapsed < 0L || failureElapsed >= FOREGROUND_START_RETRY_COOLDOWN_MS
        }

        @Volatile
        private var lastPausedState: Boolean? = null

        @Volatile
        private var lastFailedState: Boolean = false

        @Volatile
        private var lastWaitingState: String = ""

        @Volatile
        private var lastHoldLocksState: Boolean? = null

        @Volatile
        private var lastHoldWifiState: Boolean? = null

        @Volatile
        private var lastActiveCount: Int = 0

        @Volatile
        private var lastItemKey: String = ""

        @Volatile
        private var lastItemTitle: String = ""

        @Volatile
        private var lastNotification: Notification? = null

        @Volatile
        private var syncGeneration: Long = 0L

        @Volatile
        private var parallelCcActiveCount: Int = 0

        @Volatile
        private var parallelCcLabel: String = ""

        @Volatile
        private var lastActiveDownloadsSnapshot: Map<String, ActiveDownload> = emptyMap()

        @Suppress("DEPRECATION")
        internal fun backgroundWifiLockMode(): Int = WifiManager.WIFI_MODE_FULL_HIGH_PERF

        internal fun usesDualLowLatencyWifiLock(sdkInt: Int = Build.VERSION.SDK_INT): Boolean =
            sdkInt >= Build.VERSION_CODES.Q

        fun hasActiveDownloads(): Boolean {
            synchronized(stateLock) {
                val activeCc = parallelCcActiveCount > 0 && OfflineMediaPipeline.hasActiveCcTasks()
                return (isServiceRunning || pendingForegroundStart) &&
                    (lastActiveCount > 0 || activeCc) &&
                    lastHoldLocksState == true
            }
        }

        fun syncParallelCc(context: Context, activeCount: Int, currentLabel: String = "") {
            val safeCount = activeCount.coerceAtLeast(0)
            val safeLabel = currentLabel.trim()
            val snapshot = synchronized(stateLock) {
                val changed = safeCount != parallelCcActiveCount || safeLabel != parallelCcLabel
                parallelCcActiveCount = safeCount
                parallelCcLabel = safeLabel
                if (!changed) return
                lastActiveDownloadsSnapshot
            }
            sync(context, snapshot)
        }

        internal fun formatEtaText(remainingBytes: Long, speedBytesPerSec: Long): String {
            if (remainingBytes <= 0L || speedBytesPerSec <= 0L) return ""
            val etaSec = (remainingBytes / speedBytesPerSec + if (remainingBytes % speedBytesPerSec > 0L) 1L else 0L)
                .coerceIn(1L, 86_400L)
            return when {
                etaSec < 60L -> "~${etaSec}s left"
                etaSec < 3600L -> {
                    val mins = etaSec / 60L
                    val secs = etaSec % 60L
                    if (secs == 0L) "~${mins}m left" else "~${mins}m ${secs}s left"
                }
                else -> {
                    val hrs = etaSec / 3600L
                    val mins = (etaSec % 3600L) / 60L
                    "~${hrs}h ${mins}m left"
                }
            }
        }

        private val fractionStatusRegex = Regex("""\((\d+)\s*/\s*(\d+)\)""")
        private val percentStatusRegex = Regex("""(\d{1,3})%""")

        internal fun parsePercentFromStatus(statusText: String): Int {
            if (statusText.isBlank()) return 0
            fractionStatusRegex.find(statusText)?.let { m ->
                val done = m.groupValues[1].toLongOrNull() ?: 0L
                val total = m.groupValues[2].toLongOrNull() ?: 0L
                if (total > 0L) {
                    val safeDone = done.coerceIn(0L, total)
                    val pct = if (safeDone > Long.MAX_VALUE / 100L) {
                        ((safeDone / 100L) * 100L / (total / 100L).coerceAtLeast(1L))
                    } else {
                        (safeDone * 100L) / total
                    }
                    return pct.toInt().coerceIn(1, 99)
                }
            }
            percentStatusRegex.find(statusText)?.let { m ->
                val pct = m.groupValues[1].toIntOrNull() ?: 0
                if (pct in 1..99) return pct
            }
            return 0
        }

        private fun isNetworkWaitReason(reason: String?): Boolean {
            if (reason.isNullOrBlank()) return false
            return reason.startsWith("Waiting for internet", ignoreCase = true) ||
                reason.startsWith("Waiting for Wi-Fi", ignoreCase = true) ||
                reason.startsWith("Waiting for network", ignoreCase = true) ||
                reason.startsWith("Offline-Only", ignoreCase = true)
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
            val flags = PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            val needsFgs = action == ACTION_CMD_RESUME ||
                action == ACTION_CMD_PAUSE ||
                action == ACTION_CMD_CANCEL
            return if (needsFgs && Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                PendingIntent.getForegroundService(context, reqCode, intent, flags)
            } else {
                PendingIntent.getService(context, reqCode, intent, flags)
            }
        }

        private fun buildNotification(
            context: Context,
            title: String,
            progress: Int,
            activeCount: Int,
            speedText: String,
            paused: Boolean,
            waitingReason: String,
            failed: Boolean,
            ccOnlyMode: Boolean = false,
            parallelCcCount: Int = 0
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

            val statusLine = if (ccOnlyMode) {
                waitingReason.ifBlank {
                    if (parallelCcCount <= 1) "Generating offline English CC in background"
                    else "Generating offline English CC · $parallelCcCount episodes"
                }
            } else {
                buildString {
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
                    if (parallelCcCount > 0) {
                        append(" · CC syncing ($parallelCcCount)")
                    }
                }
            }

            val builder = NotificationCompat.Builder(context, CHANNEL_ID)
                .setSmallIcon(R.drawable.ic_stat_aurastream)
                .setContentTitle(title)
                .setContentText(statusLine)
                .setOngoing(!paused && !failed && !isNetworkWaitReason(waitingReason))
                .setOnlyAlertOnce(true)
                .setSilent(true)
                .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
                .setCategory(NotificationCompat.CATEGORY_PROGRESS)
                .setProgress(
                    100,
                    progress,
                    ccOnlyMode || (progress <= 0 && !paused && !failed && waitingReason.isBlank())
                )
                .setContentIntent(contentIntent)

            if (!ccOnlyMode) {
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
                builder.addAction(toggleAction)
            }
            val cancelAction = NotificationCompat.Action.Builder(
                0,
                if (ccOnlyMode) "Stop" else "Cancel",
                actionPendingIntent(context, ACTION_CMD_CANCEL, 103)
            ).build()
            builder.addAction(cancelAction)

            return builder.build()
        }

        fun sync(
            context: Context,
            activeDownloads: Map<String, ActiveDownload>
        ) {
            runCatching {
                val appCtx = context.applicationContext ?: context
                val snapshotCopy = HashMap(activeDownloads)
                val pipelineHasCc = OfflineMediaPipeline.hasActiveCcTasks()
                val (ccCount, ccLabel) = synchronized(stateLock) {
                    lastActiveDownloadsSnapshot = snapshotCopy
                    if (!pipelineHasCc && parallelCcActiveCount > 0) {
                        parallelCcActiveCount = 0
                        parallelCcLabel = ""
                    }
                    parallelCcActiveCount to parallelCcLabel
                }
                val values = snapshotCopy.values
                val activeWorkers = values.filter {
                    it.isActivelyDownloading && !it.paused && it.failedReason == null && !isNetworkWaitReason(it.waitingReason)
                }
                val anyNetworkWaiting = values.any {
                    !it.paused && it.failedReason == null && isNetworkWaitReason(it.waitingReason)
                }
                val displayItem = activeWorkers.firstOrNull()
                    ?: if (anyNetworkWaiting) {
                        values.firstOrNull { !it.paused && it.failedReason == null && isNetworkWaitReason(it.waitingReason) }
                    } else {
                        values.firstOrNull { !it.paused && it.failedReason == null && !isNetworkWaitReason(it.waitingReason) }
                    }
                    ?: values.firstOrNull { !it.paused && it.failedReason == null }
                    ?: values.firstOrNull { it.failedReason != null }
                    ?: values.firstOrNull()
                if (displayItem == null && ccCount <= 0) {
                    val stopAction = synchronized(stateLock) {
                        lastUpdateSentMs = 0L
                        lastLockRefreshSyncMs = 0L
                        lastPausedState = null
                        lastFailedState = false
                        lastWaitingState = ""
                        lastHoldLocksState = null
                        lastHoldWifiState = null
                        lastActiveCount = 0
                        lastItemKey = ""
                        lastItemTitle = ""
                        lastNotification = null
                        syncGeneration++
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

                val now = monotonicNowMs()
                val activeItem = displayItem
                val ccOnlyMode = activeItem == null
                val notifTitle = if (activeItem == null) {
                    "Syncing Offline English CC"
                } else {
                    activeItem.title
                }
                val notifKey = if (activeItem == null) {
                    "cc_sync:$ccCount:$ccLabel"
                } else {
                    "${activeItem.key}:cc$ccCount"
                }
                val notifProgress = activeItem?.progressPercent?.coerceIn(0, 100) ?: 0
                val notifCount = if (ccOnlyMode) ccCount.coerceAtLeast(1) else snapshotCopy.size.coerceAtLeast(1)
                val isPaused = activeItem?.paused ?: false
                val isFailed = activeItem?.failedReason != null
                val waitingText = if (activeItem == null) {
                    if (ccCount == 1 && ccLabel.isNotBlank()) {
                        "Generating CC for $ccLabel"
                    } else {
                        val unit = if (ccCount <= 1) "1 offline episode" else "$ccCount offline episodes"
                        "Generating CC for $unit"
                    }
                } else {
                    activeItem.waitingReason.orEmpty()
                }
                val hasActiveDownloadTransfer = ccOnlyMode || activeWorkers.isNotEmpty() ||
                    (!anyNetworkWaiting && values.any { dl ->
                        !dl.paused && dl.failedReason == null && !isNetworkWaitReason(dl.waitingReason)
                    })
                val holdWifiNow = hasActiveDownloadTransfer || ccCount > 0
                val holdLocksNow = hasActiveDownloadTransfer || ccCount > 0
                val speedText = if (activeItem != null) {
                    val aggregateSpeed = activeWorkers.sumOf { it.speedBytesPerSec.coerceAtLeast(0L) }
                        .coerceAtLeast(activeItem.speedBytesPerSec.coerceAtLeast(0L))
                    val itemEtaSpeed = activeItem.speedBytesPerSec.coerceAtLeast(0L).let {
                        if (it > 0L) it else aggregateSpeed
                    }
                    val remainingBytes = (activeItem.totalBytes - activeItem.downloadedBytes).coerceAtLeast(0L)
                    val etaText = if (activeItem.totalBytes > activeItem.downloadedBytes && activeItem.downloadedBytes > 0L) {
                        formatEtaText(remainingBytes, itemEtaSpeed)
                    } else ""
                    if (!isPaused && !isFailed && waitingText.isBlank() && aggregateSpeed > 0L) {
                        buildString {
                            append("${AuraApiClient.formatBytes(aggregateSpeed)}/s")
                            if (etaText.isNotBlank()) {
                                append(" · ")
                                append(etaText)
                            }
                        }
                    } else ""
                } else ""

                // Determine under stateLock whether to throttle, update notification, startService, or startForegroundService
                val syncMode: Int // 0 = skip, 1 = notify only, 2 = notify + startService, 3 = startForegroundService + notify
                var intentSyncGeneration = 0L
                synchronized(stateLock) {
                    shouldStopAfterForeground = false
                    val pendingElapsed = now - pendingForegroundStartAtMs
                    val pendingTimedOut = pendingForegroundStart &&
                        pendingForegroundStartAtMs > 0L &&
                        (pendingElapsed < 0L || pendingElapsed >= PENDING_START_TIMEOUT_MS)
                    if (pendingTimedOut) {
                        pendingForegroundStart = false
                        pendingForegroundStartAtMs = 0L
                    }
                    val lockRefreshElapsed = now - lastLockRefreshSyncMs
                    val needsWakeLockRefresh = holdLocksNow &&
                        (lockRefreshElapsed < 0L || lockRefreshElapsed >= WAKELOCK_RENEWAL_INTERVAL_MS)
                    val effectiveDownloadCount = if (ccOnlyMode) 0 else notifCount
                    val stateChanged = isPaused != lastPausedState ||
                        isFailed != lastFailedState ||
                        waitingText != lastWaitingState ||
                        holdLocksNow != lastHoldLocksState ||
                        holdWifiNow != lastHoldWifiState ||
                        effectiveDownloadCount != lastActiveCount ||
                        notifKey != lastItemKey ||
                        notifTitle != lastItemTitle
                    val updateElapsed = now - lastUpdateSentMs
                    if ((isServiceRunning || pendingForegroundStart) &&
                        holdLocksNow &&
                        !stateChanged &&
                        !needsWakeLockRefresh &&
                        updateElapsed in 0L until 1_100L &&
                        notifProgress in 1..99
                    ) {
                        syncMode = 0
                    } else {
                        lastUpdateSentMs = now
                        lastPausedState = isPaused
                        lastFailedState = isFailed
                        lastWaitingState = waitingText
                        lastHoldLocksState = holdLocksNow
                        lastHoldWifiState = holdWifiNow
                        lastActiveCount = effectiveDownloadCount
                        lastItemKey = notifKey
                        lastItemTitle = notifTitle
                        syncGeneration++
                        intentSyncGeneration = syncGeneration
                        syncMode = when {
                            isServiceRunning -> {
                                if (stateChanged || needsWakeLockRefresh || !holdLocksNow) {
                                    if (holdLocksNow) lastLockRefreshSyncMs = now
                                    2
                                } else {
                                    1
                                }
                            }
                            holdLocksNow && shouldAttemptForegroundStart(
                                isServiceRunning = isServiceRunning,
                                pendingForegroundStart = pendingForegroundStart,
                                nowMs = now,
                                lastFailureMs = lastForegroundStartFailureMs,
                                pendingStartedAtMs = pendingForegroundStartAtMs
                            ) -> {
                                pendingForegroundStart = true
                                pendingForegroundStartAtMs = now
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
                    title = notifTitle,
                    progress = notifProgress,
                    activeCount = notifCount,
                    speedText = speedText,
                    paused = isPaused,
                    waitingReason = waitingText,
                    failed = isFailed,
                    ccOnlyMode = ccOnlyMode,
                    parallelCcCount = ccCount
                )
                synchronized(stateLock) {
                    if (intentSyncGeneration == syncGeneration) {
                        lastNotification = notification
                    }
                }

                when (syncMode) {
                    1 -> {
                        val mgr = appCtx.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager
                        synchronized(stateLock) {
                            if (intentSyncGeneration == syncGeneration) {
                                mgr?.notify(NOTIFICATION_ID, notification)
                            }
                        }
                    }
                    2 -> {
                        val mgr = appCtx.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager
                        val isCurrentBeforeNotify = synchronized(stateLock) {
                            if (intentSyncGeneration == syncGeneration) {
                                mgr?.notify(NOTIFICATION_ID, notification)
                                true
                            } else {
                                false
                            }
                        }
                        if (!isCurrentBeforeNotify) return
                        val syncLockIntent = Intent(appCtx, DownloadForegroundService::class.java).apply {
                            action = ACTION_UPDATE
                            putExtra(EXTRA_TITLE, notifTitle)
                            putExtra(EXTRA_PROGRESS, notifProgress)
                            putExtra(EXTRA_ACTIVE_COUNT, notifCount)
                            putExtra(EXTRA_SPEED_TEXT, speedText)
                            putExtra(EXTRA_PAUSED, isPaused)
                            putExtra(EXTRA_WAITING_REASON, waitingText)
                            putExtra(EXTRA_FAILED, isFailed)
                            putExtra(EXTRA_HOLD_LOCKS, holdLocksNow)
                            putExtra(EXTRA_HOLD_WIFI_LOCK, holdWifiNow)
                            putExtra(EXTRA_SYNC_GENERATION, intentSyncGeneration)
                            putExtra(EXTRA_CC_ONLY_MODE, ccOnlyMode)
                            putExtra(EXTRA_PARALLEL_CC_COUNT, ccCount)
                        }
                        runCatching { appCtx.startService(syncLockIntent) }
                            .onFailure {
                                if (holdLocksNow) {
                                    synchronized(stateLock) {
                                        isServiceRunning = false
                                        pendingForegroundStart = true
                                        pendingForegroundStartAtMs = monotonicNowMs()
                                    }
                                    val restarted = runCatching {
                                        ContextCompat.startForegroundService(appCtx, syncLockIntent)
                                    }
                                    if (restarted.isFailure) {
                                        synchronized(stateLock) {
                                            pendingForegroundStart = false
                                            pendingForegroundStartAtMs = 0L
                                            isServiceRunning = false
                                            lastForegroundStartFailureMs = monotonicNowMs()
                                        }
                                    } else {
                                        synchronized(stateLock) {
                                            lastForegroundStartFailureMs = 0L
                                        }
                                    }
                                } else {
                                    // Android 12-16 may reject startService() while backgrounded; stop the
                                    // running service cleanly so onDestroy() releases WifiLocks and detaches FGS.
                                    runCatching { appCtx.stopService(syncLockIntent) }
                                    val stillCurrent = synchronized(stateLock) {
                                        isServiceRunning = false
                                        intentSyncGeneration == syncGeneration
                                    }
                                    if (stillCurrent && (isPaused || isFailed || waitingText.isNotBlank())) {
                                        runCatching { mgr?.notify(NOTIFICATION_ID, notification) }
                                    }
                                }
                            }
                    }
                    3 -> {
                        val intent = Intent(appCtx, DownloadForegroundService::class.java).apply {
                            action = ACTION_UPDATE
                            putExtra(EXTRA_TITLE, notifTitle)
                            putExtra(EXTRA_PROGRESS, notifProgress)
                            putExtra(EXTRA_ACTIVE_COUNT, notifCount)
                            putExtra(EXTRA_SPEED_TEXT, speedText)
                            putExtra(EXTRA_PAUSED, isPaused)
                            putExtra(EXTRA_WAITING_REASON, waitingText)
                            putExtra(EXTRA_FAILED, isFailed)
                            putExtra(EXTRA_HOLD_LOCKS, holdLocksNow)
                            putExtra(EXTRA_HOLD_WIFI_LOCK, holdWifiNow)
                            putExtra(EXTRA_SYNC_GENERATION, intentSyncGeneration)
                            putExtra(EXTRA_CC_ONLY_MODE, ccOnlyMode)
                            putExtra(EXTRA_PARALLEL_CC_COUNT, ccCount)
                        }
                        val started = runCatching {
                            ContextCompat.startForegroundService(appCtx, intent)
                        }
                        if (started.isFailure) {
                            val stillCurrent = synchronized(stateLock) {
                                pendingForegroundStart = false
                                pendingForegroundStartAtMs = 0L
                                isServiceRunning = false
                                lastForegroundStartFailureMs = monotonicNowMs()
                                intentSyncGeneration == syncGeneration
                            }
                            if (stillCurrent && (isPaused || isFailed)) {
                                val mgr = appCtx.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager
                                mgr?.notify(NOTIFICATION_ID, notification)
                            }
                        } else {
                            val stillCurrent = synchronized(stateLock) {
                                lastForegroundStartFailureMs = 0L
                                intentSyncGeneration == syncGeneration
                            }
                            if (stillCurrent) {
                                val mgr = appCtx.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager
                                mgr?.notify(NOTIFICATION_ID, notification)
                            }
                        }
                    }
                }
            }
        }
    }
}
