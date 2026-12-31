package com.aurastream.app.data

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Silently warms streaming mirrors, Home Feed page 1, discovery shelves, top cover images,
 * and the lead episode's opening video bytes while the user is on the first-time Login screen
 * so playback starts without waiting after signing in or tapping Continue as Guest.
 *
 * This App Created by AAA. All rights reserved.
 */
object StartupWarmupManager {
    private val startedOnce = AtomicBoolean(false)
    private val warmupScope = CoroutineScope(
        SupervisorJob() +
            Dispatchers.IO +
            kotlinx.coroutines.CoroutineExceptionHandler { _, t ->
                android.util.Log.w("StartupWarmupManager", "Startup warmup failed: ${t.message}")
            }
    )

    private fun isNetworkConnected(context: Context): Boolean {
        val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager ?: return true
        val net = cm.activeNetwork ?: return false
        val caps = cm.getNetworkCapabilities(net) ?: return false
        return caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
    }

    private suspend inline fun <T> runWarmupStep(block: () -> T): T? {
        return try {
            block()
        } catch (ce: CancellationException) {
            throw ce
        } catch (_: Exception) {
            null
        }
    }

    internal fun canStartWarmup(isLoopback: Boolean, isConnected: Boolean): Boolean =
        !isLoopback && isConnected

    /**
     * Starts warmup on an independent app-scoped IO coroutine so signing in or tapping
     * Continue as Guest immediately does not cancel in-flight cover or video prebuffering.
     */
    fun startWarmupInBackground(context: Context) {
        val appCtx = context.applicationContext
        if (startedOnce.get()) return
        warmupScope.launch {
            warmUpOnLoginScreen(appCtx)
        }
    }

    suspend fun warmUpOnLoginScreen(context: Context) = withContext(Dispatchers.IO) {
        val appCtx = context.applicationContext
        if (AuraApiClient.offlineOnlyMode) return@withContext
        val isLoopback = AuraApiClient.currentBase.contains("127.0.0.1") ||
            AuraApiClient.currentBase.contains("localhost")
        // Check network/loopback BEFORE claiming startedOnce so an offline cold launch
        // can still warm up once connectivity returns.
        if (!canStartWarmup(isLoopback = isLoopback, isConnected = isNetworkConnected(appCtx))) {
            return@withContext
        }
        if (!startedOnce.compareAndSet(false, true)) return@withContext

        var warmedFeed = false
        try {
            withTimeoutOrNull(18_000L) {
                val api = AuraApiClient
                coroutineScope {
                    val mirrorsJob = async {
                        runWarmupStep { api.discoverMirrors() }.orEmpty()
                    }
                    val feedJob = async {
                        runWarmupStep { api.fetchFeedList(page = 1, size = 20, forceRefresh = false) }
                            .orEmpty()
                    }
                    val shortJob = async {
                        runWarmupStep { api.fetchCategory("ai-duanju", "latest") }
                    }
                    val animeJob = async {
                        runWarmupStep { api.fetchCategory("ai-manju", "latest") }
                    }

                    var feed = feedJob.await()
                    if (feed.isEmpty()) {
                        val discovered = mirrorsJob.await()
                        if (discovered.isNotEmpty()) {
                            feed = runWarmupStep {
                                api.fetchFeedList(page = 1, size = 20, forceRefresh = false)
                            }.orEmpty()
                        }
                    }
                    if (feed.isNotEmpty()) {
                        warmedFeed = true
                        // Warm top 6 cover posters into disk/memory cache in parallel
                        AesImageDecryptor.prefetchCovers(
                            urls = feed.take(6).map { it.cover },
                            requestedMaxDimPx = 480,
                            refererBase = api.currentBase
                        )
                        // Warm lead episode manifest & opening video bytes into SimpleCache
                        val lead = feed.first()
                        val detail = runWarmupStep { api.fetchDetail(lead.id, forceRefresh = false) }
                        val firstEpNum = detail?.episodes?.firstOrNull()?.epNum ?: 1
                        val playInfo = runWarmupStep {
                            api.fetchPlayInfo(lead.id, firstEpNum, forceRefresh = false)
                        }
                        val candidateUrl = if (api.preferHevc) {
                            playInfo?.videoUrlHevc?.takeIf { it.isNotBlank() }
                                ?: playInfo?.videoUrl?.takeIf { it.isNotBlank() }
                                ?: playInfo?.fallbackVideoUrl.orEmpty()
                        } else {
                            playInfo?.videoUrl?.takeIf { it.isNotBlank() }
                                ?: playInfo?.videoUrlHevc?.takeIf { it.isNotBlank() }
                                ?: playInfo?.fallbackVideoUrl.orEmpty()
                        }
                        if (candidateUrl.isNotBlank()) {
                            runWarmupStep {
                                EpisodePrebufferManager.prebufferEpisode(
                                    context = appCtx,
                                    streamUrl = candidateUrl,
                                    headers = playInfo?.headers.orEmpty()
                                )
                            }
                        }
                    }
                    mirrorsJob.await()
                    val warmedShort = shortJob.await().orEmpty()
                    val warmedAnime = animeJob.await().orEmpty()
                    val shelfCovers = (warmedShort.take(3) + warmedAnime.take(3)).map { it.cover }
                    if (shelfCovers.isNotEmpty()) {
                        AesImageDecryptor.prefetchCovers(
                            urls = shelfCovers,
                            requestedMaxDimPx = 360,
                            refererBase = api.currentBase
                        )
                    }
                }
            }
        } catch (ce: CancellationException) {
            throw ce
        } finally {
            if (!warmedFeed) {
                startedOnce.set(false)
            }
        }
    }

    internal fun resetForTesting() {
        startedOnce.set(false)
    }
}
