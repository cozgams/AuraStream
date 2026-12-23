package com.aurastream.app.data

import android.app.ActivityManager
import android.content.Context

/**
 * Adaptive RAM & buffer budget profiler for smooth playback on 2GB-4GB low-RAM Android devices.
 * This App Created by AAA. All rights reserved.
 */
data class MemoryBudget(
    val isLowRamDevice: Boolean,
    val totalRamMb: Long,
    val coverCacheBytes: Int,
    val coverMaxDimensionPx: Int,
    val playerMinBufferMs: Int,
    val playerMaxBufferMs: Int,
    val playerBufferForPlaybackMs: Int,
    val playerBufferForRebufferMs: Int,
    val playerBackBufferMs: Int,
    val playerTargetBufferBytes: Int,
    val maxConcurrentDownloads: Int,
    val maxVideoCacheEntries: Int
)

object DeviceMemoryProfile {

    @Volatile
    private var cachedBudget: MemoryBudget? = null

    @Volatile
    internal var testBudgetOverride: MemoryBudget? = null

    fun detect(context: Context): MemoryBudget {
        testBudgetOverride?.let { return it }
        cachedBudget?.let { return it }
        val budget = runCatching {
            val am = context.applicationContext.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager
            val memInfo = ActivityManager.MemoryInfo()
            am?.getMemoryInfo(memInfo)
            val totalMb = (memInfo.totalMem / (1024L * 1024L)).coerceAtLeast(1024L)
            val lowRamFlag = am?.isLowRamDevice == true
            buildBudget(isLowRamFlag = lowRamFlag, totalRamMb = totalMb)
        }.getOrElse {
            buildBudget(isLowRamFlag = false, totalRamMb = 4096L)
        }
        cachedBudget = budget
        return budget
    }

    fun current(): MemoryBudget {
        return testBudgetOverride ?: cachedBudget ?: buildBudget(isLowRamFlag = false, totalRamMb = 4096L)
    }

    fun buildBudget(isLowRamFlag: Boolean, totalRamMb: Long): MemoryBudget {
        val lowRam = isLowRamFlag || totalRamMb <= 3584L
        val highRam = !lowRam && totalRamMb >= 6144L
        return when {
            lowRam -> MemoryBudget(
                isLowRamDevice = true,
                totalRamMb = totalRamMb,
                coverCacheBytes = 10 * 1024 * 1024,
                coverMaxDimensionPx = 480,
                playerMinBufferMs = 8_000,
                playerMaxBufferMs = 18_000,
                playerBufferForPlaybackMs = 450,
                playerBufferForRebufferMs = 1_600,
                playerBackBufferMs = 2_500,
                playerTargetBufferBytes = 12 * 1024 * 1024,
                maxConcurrentDownloads = 1,
                maxVideoCacheEntries = 24
            )
            highRam -> MemoryBudget(
                isLowRamDevice = false,
                totalRamMb = totalRamMb,
                coverCacheBytes = 36 * 1024 * 1024,
                coverMaxDimensionPx = 720,
                playerMinBufferMs = 15_000,
                playerMaxBufferMs = 40_000,
                playerBufferForPlaybackMs = 350,
                playerBufferForRebufferMs = 1_500,
                playerBackBufferMs = 6_000,
                playerTargetBufferBytes = 32 * 1024 * 1024,
                maxConcurrentDownloads = 2,
                maxVideoCacheEntries = 64
            )
            else -> MemoryBudget(
                isLowRamDevice = false,
                totalRamMb = totalRamMb,
                coverCacheBytes = 24 * 1024 * 1024,
                coverMaxDimensionPx = 720,
                playerMinBufferMs = 14_000,
                playerMaxBufferMs = 36_000,
                playerBufferForPlaybackMs = 350,
                playerBufferForRebufferMs = 1_500,
                playerBackBufferMs = 5_000,
                playerTargetBufferBytes = 28 * 1024 * 1024,
                maxConcurrentDownloads = 2,
                maxVideoCacheEntries = 52
            )
        }
    }
}
