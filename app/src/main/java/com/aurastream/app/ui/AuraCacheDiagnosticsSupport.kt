package com.aurastream.app.ui

import android.content.Context
import com.aurastream.app.data.AesImageDecryptor
import com.aurastream.app.data.AuraApiClient
import com.aurastream.app.data.AuraRepository
import com.aurastream.app.data.EpisodePrebufferManager
import com.aurastream.app.data.VoiceSubtitleEngine

/**
 * Pure disk & memory cache measurement helper extracted from AuraViewModel.
 *
 * This App Created by AAA. All rights reserved.
 */
internal object AuraCacheDiagnosticsSupport {
    fun measureCacheBreakdown(
        appCtx: Context,
        api: AuraApiClient,
        repository: AuraRepository,
        playInfoCacheSize: Int
    ): CacheBreakdown {
        val videoBytes = EpisodePrebufferManager.cacheSizeBytes(appCtx)
        val videoCapBytes = EpisodePrebufferManager.maxCacheBytes(appCtx)
        val (subtitleBytes, subtitleCount) = VoiceSubtitleEngine.cacheStats(appCtx)
        val coverBytes = AesImageDecryptor.cacheSizeBytes()
        val apiEntries = api.apiCacheEntryCount() + playInfoCacheSize
        val offlineBytes = repository.offlineDownloadsTotalBytes()
        val freeBytes = repository.availableStorageBytes()
        return CacheBreakdown(
            videoPrebufferBytes = videoBytes,
            videoPrebufferCapBytes = videoCapBytes,
            subtitleCacheBytes = subtitleBytes,
            subtitleCacheCount = subtitleCount,
            coverImageBytes = coverBytes,
            apiCacheEntries = apiEntries,
            offlineDownloadsBytes = offlineBytes,
            freeStorageBytes = freeBytes
        )
    }
}
