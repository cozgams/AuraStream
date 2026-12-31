package com.aurastream.app.data

import android.content.Context
import android.net.wifi.WifiManager
import android.os.Build

/**
 * Manages a non-reference-counted low-latency Wi-Fi radio lock during active online
 * playback and pre-buffering so Android Wi-Fi power-saving sleep does not throttle
 * video segment throughput. Released immediately on pause, exit, or local playback.
 * This App Created by AAA. All rights reserved.
 */
object WifiTurboController {

    private val lock = Any()
    private var playbackWifiLock: WifiManager.WifiLock? = null

    fun setPlaybackTurboActive(context: Context, active: Boolean) {
        val appCtx = context.applicationContext
        synchronized(lock) {
            if (!active || AuraApiClient.offlineOnlyMode) {
                releaseLocked()
                return
            }
            runCatching {
                val wm = appCtx.getSystemService(Context.WIFI_SERVICE) as? WifiManager ?: return@runCatching
                @Suppress("DEPRECATION")
                val mode = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    WifiManager.WIFI_MODE_FULL_LOW_LATENCY
                } else {
                    WifiManager.WIFI_MODE_FULL_HIGH_PERF
                }
                val wifiLock = playbackWifiLock ?: wm.createWifiLock(mode, "AuraStream:PlaybackWifiTurbo").apply {
                    setReferenceCounted(false)
                }.also { playbackWifiLock = it }
                if (!wifiLock.isHeld) {
                    wifiLock.acquire()
                }
            }
        }
    }

    fun isPlaybackTurboHeld(): Boolean {
        synchronized(lock) {
            return runCatching { playbackWifiLock?.isHeld == true }.getOrDefault(false)
        }
    }

    fun shouldReleaseOnActivityDestroy(isChangingConfigurations: Boolean): Boolean {
        return !isChangingConfigurations
    }

    fun release() {
        synchronized(lock) {
            releaseLocked()
        }
    }

    private fun releaseLocked() {
        runCatching {
            if (playbackWifiLock?.isHeld == true) {
                playbackWifiLock?.release()
            }
        }
    }
}
