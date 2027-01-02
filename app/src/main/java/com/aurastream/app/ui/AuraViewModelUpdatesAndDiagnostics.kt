package com.aurastream.app.ui

import android.content.Context
import androidx.lifecycle.viewModelScope
import com.aurastream.app.BuildConfig
import com.aurastream.app.data.AesImageDecryptor
import com.aurastream.app.data.AppUpdater
import com.aurastream.app.data.AuraSecurityGuard
import com.aurastream.app.data.DeviceMemoryProfile
import com.aurastream.app.data.EpisodeAudioExtractor
import com.aurastream.app.data.EpisodePrebufferManager
import com.aurastream.app.data.InstallLaunchResult
import com.aurastream.app.data.VoiceSubtitleEngine
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.lang.ref.WeakReference

internal fun AuraViewModel.checkAppAndMirrorStatusImpl() {
    if (_uiState.value.offlineOnlyMode || api.offlineOnlyMode) {
        val budget = DeviceMemoryProfile.current()
        val modeTag = if (budget.isLowRamDevice) "Low-RAM Optimized" else "Standard Mode"
        showToast("AuraStream v${BuildConfig.VERSION_NAME} · $modeTag · Offline-Only Mode active")
        return
    }
    viewModelScope.launch {
        val budget = DeviceMemoryProfile.current()
        val modeTag = if (budget.isLowRamDevice) "Low-RAM Optimized" else "Standard Mode"
        val results = api.probeAllLines()
        val onlineCount = results.count { it.ok }
        _uiState.update { it.copy(lineProbes = results) }
        showToast("AuraStream v${BuildConfig.VERSION_NAME} · $modeTag · $onlineCount/${results.size} mirrors online")
    }
}

internal fun AuraViewModel.checkForAppUpdateImpl(manual: Boolean = true): Boolean {
    if (_uiState.value.appUpdateState.isChecking || _uiState.value.appUpdateState.isDownloading) {
        return false
    }
    if (_uiState.value.offlineOnlyMode) {
        if (manual) {
            showToast("Offline-Only Mode is active · Turn it off to check for updates")
        }
        return false
    }
    if (!repository.isNetworkAvailable()) {
        if (manual) {
            _uiState.update {
                it.copy(
                    appUpdateState = it.appUpdateState.copy(
                        isChecking = false,
                        errorMessage = "No internet connection"
                    )
                )
            }
            showToast("Connect to the internet to check for updates")
        }
        return false
    }
    appUpdateCheckJob?.cancel()
    appUpdateCheckJob = viewModelScope.launch {
        _uiState.update {
            it.copy(
                appUpdateState = it.appUpdateState.copy(
                    isChecking = true,
                    errorMessage = null,
                    isUpToDate = false
                )
            )
        }
        try {
            val result = AppUpdater.checkForUpdate(BuildConfig.VERSION_NAME)
            result.onSuccess { update ->
                _uiState.update { state ->
                    val prev = state.appUpdateState
                    val sameVersion = prev.availableUpdate?.versionName == update?.versionName
                    state.copy(
                        appUpdateState = prev.copy(
                            isChecking = false,
                            availableUpdate = update,
                            isUpToDate = update == null,
                            dismissedBanner = if (manual) false else (sameVersion && prev.dismissedBanner),
                            downloadedApkPath = if (sameVersion) prev.downloadedApkPath else null,
                            needsInstallPermission = if (sameVersion) prev.needsInstallPermission else false,
                            errorMessage = null,
                            lastCheckedAtMs = System.currentTimeMillis()
                        )
                    )
                }
                if (manual) {
                    if (update != null) {
                        showToast("Update v${update.versionName} is available")
                    } else {
                        showToast("AuraStream v${BuildConfig.VERSION_NAME} is up to date")
                    }
                }
            }.onFailure { err ->
                val msg = err.localizedMessage?.takeIf { it.isNotBlank() } ?: "Could not check for updates"
                _uiState.update { state ->
                    state.copy(
                        appUpdateState = state.appUpdateState.copy(
                            isChecking = false,
                            errorMessage = if (manual) msg else null,
                            lastCheckedAtMs = System.currentTimeMillis()
                        )
                    )
                }
                if (manual) {
                    showToast(msg)
                }
            }
        } finally {
            _uiState.update { state ->
                if (state.appUpdateState.isChecking) {
                    state.copy(appUpdateState = state.appUpdateState.copy(isChecking = false))
                } else state
            }
        }
    }
    return true
}

private suspend fun verifyCachedUpdateApk(
    appCtx: Context,
    file: File,
    expectedSha256: String,
    expectedVersionName: String = ""
): Boolean = withContext(Dispatchers.IO) {
    AppUpdater.verifyApkPackageMatches(appCtx, file, expectedVersionName = expectedVersionName) &&
        AppUpdater.verifyApkSha256(file, expectedSha256)
}

internal fun AuraViewModel.downloadAndInstallAppUpdateImpl(context: Context) {
    val state = _uiState.value.appUpdateState
    val update = state.availableUpdate ?: return
    if (state.isDownloading || appUpdateDownloadJob?.isActive == true) return

    val cachedPath = state.downloadedApkPath
    val appCtx = context.applicationContext
    val activityRef = WeakReference(AppUpdater.findActivity(context))
    val job = viewModelScope.launch(start = kotlinx.coroutines.CoroutineStart.LAZY) {
        val selfJob = coroutineContext[Job]
        if (!cachedPath.isNullOrBlank()) {
            val cachedFile = File(cachedPath)
            val cachedValid = verifyCachedUpdateApk(appCtx, cachedFile, update.sha256, update.versionName)
            if (cachedValid) {
                val launchCtx: Context = activityRef.get()
                    ?.takeUnless { it.isFinishing || it.isDestroyed }
                    ?: appCtx
                launchVerifiedUpdateInstallerImpl(launchCtx, cachedFile)
                return@launch
            } else {
                withContext(Dispatchers.IO) { runCatching { cachedFile.delete() } }
                if (appUpdateDownloadJob === selfJob) {
                    _uiState.update { cur ->
                        cur.copy(appUpdateState = cur.appUpdateState.copy(downloadedApkPath = null))
                    }
                }
            }
        }

        if (_uiState.value.offlineOnlyMode) {
            if (appUpdateDownloadJob === selfJob) {
                _uiState.update { cur ->
                    cur.copy(
                        appUpdateState = cur.appUpdateState.copy(
                            isDownloading = false,
                            errorMessage = "Offline-Only Mode is active"
                        )
                    )
                }
            }
            showToast("Offline-Only Mode is active · Turn it off to download update")
            return@launch
        }
        if (!repository.isNetworkAvailable()) {
            if (appUpdateDownloadJob === selfJob) {
                _uiState.update { cur ->
                    cur.copy(
                        appUpdateState = cur.appUpdateState.copy(
                            isDownloading = false,
                            errorMessage = "No internet connection"
                        )
                    )
                }
            }
            showToast("Connect to the internet to download update")
            return@launch
        }

        if (appUpdateDownloadJob === selfJob) {
            _uiState.update { cur ->
                cur.copy(
                    appUpdateState = cur.appUpdateState.copy(
                        isDownloading = true,
                        downloadProgressPercent = 0,
                        downloadedBytes = 0L,
                        totalBytes = update.sizeBytes,
                        errorMessage = null,
                        needsInstallPermission = false,
                        dismissedBanner = false
                    )
                )
            }
        }
        try {
            val downloadResult = AppUpdater.downloadApk(appCtx, update) { downloaded, total, pct ->
                if (appUpdateDownloadJob === selfJob) {
                    _uiState.update { cur ->
                        cur.copy(
                            appUpdateState = cur.appUpdateState.copy(
                                isDownloading = true,
                                downloadedBytes = downloaded,
                                totalBytes = total,
                                downloadProgressPercent = pct
                            )
                        )
                    }
                }
            }
            downloadResult.onSuccess { apkFile ->
                if (appUpdateDownloadJob === selfJob) {
                    _uiState.update { cur ->
                        cur.copy(
                            appUpdateState = cur.appUpdateState.copy(
                                isDownloading = false,
                                downloadProgressPercent = 100,
                                downloadedBytes = apkFile.length(),
                                totalBytes = apkFile.length(),
                                downloadedApkPath = apkFile.absolutePath,
                                errorMessage = null
                            )
                        )
                    }
                    val launchCtx: Context = activityRef.get()
                        ?.takeUnless { it.isFinishing || it.isDestroyed }
                        ?: appCtx
                    launchVerifiedUpdateInstallerImpl(launchCtx, apkFile)
                }
            }.onFailure { err ->
                if (appUpdateDownloadJob === selfJob) {
                    val msg = AuraSecurityGuard.maskSecretDomains(
                        err.localizedMessage?.takeIf { it.isNotBlank() } ?: "Update download failed"
                    )
                    _uiState.update { cur ->
                        cur.copy(
                            appUpdateState = cur.appUpdateState.copy(
                                isDownloading = false,
                                errorMessage = msg
                            )
                        )
                    }
                    showToast(msg)
                }
            }
        } catch (ce: CancellationException) {
            if (appUpdateDownloadJob === selfJob) {
                _uiState.update { cur ->
                    cur.copy(
                        appUpdateState = cur.appUpdateState.copy(
                            isDownloading = false,
                            downloadProgressPercent = 0,
                            errorMessage = null
                        )
                    )
                }
            }
            throw ce
        } finally {
            if (appUpdateDownloadJob === selfJob && _uiState.value.appUpdateState.isDownloading) {
                _uiState.update { cur ->
                    cur.copy(
                        appUpdateState = cur.appUpdateState.copy(
                            isDownloading = false
                        )
                    )
                }
            }
        }
    }
    appUpdateDownloadJob = job
    job.start()
}

internal fun AuraViewModel.refreshInstallPermissionStateImpl(context: Context) {
    val currentState = _uiState.value.appUpdateState
    val permissionGrantedNow = android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.O &&
        currentState.needsInstallPermission &&
        context.packageManager.canRequestPackageInstalls()
    if (permissionGrantedNow) {
        _uiState.update { cur ->
            cur.copy(
                appUpdateState = cur.appUpdateState.copy(
                    needsInstallPermission = false,
                    errorMessage = null
                )
            )
        }
    }
    val cachedPath = currentState.downloadedApkPath ?: return
    val expectedSha256 = currentState.availableUpdate?.sha256.orEmpty()
    val expectedVersionName = currentState.availableUpdate?.versionName.orEmpty()
    val appCtx = context.applicationContext
    viewModelScope.launch {
        val cachedFile = File(cachedPath)
        val cachedStillValid = verifyCachedUpdateApk(appCtx, cachedFile, expectedSha256, expectedVersionName)
        if (!cachedStillValid) {
            withContext(Dispatchers.IO) { runCatching { cachedFile.delete() } }
            _uiState.update { cur ->
                if (cur.appUpdateState.downloadedApkPath == cachedPath) {
                    cur.copy(appUpdateState = cur.appUpdateState.copy(downloadedApkPath = null))
                } else cur
            }
        }
    }
}

internal fun AuraViewModel.retryInstallDownloadedApkImpl(context: Context) {
    val state = _uiState.value.appUpdateState
    val path = state.downloadedApkPath ?: return
    val expectedSha256 = state.availableUpdate?.sha256.orEmpty()
    val expectedVersionName = state.availableUpdate?.versionName.orEmpty()
    val appCtx = context.applicationContext
    val activityRef = WeakReference(AppUpdater.findActivity(context))
    viewModelScope.launch {
        val file = File(path)
        val valid = verifyCachedUpdateApk(appCtx, file, expectedSha256, expectedVersionName)
        val launchCtx: Context = activityRef.get()
            ?.takeUnless { it.isFinishing || it.isDestroyed }
            ?: appCtx
        if (valid) {
            launchVerifiedUpdateInstallerImpl(launchCtx, file)
        } else {
            withContext(Dispatchers.IO) { runCatching { file.delete() } }
            _uiState.update { cur ->
                cur.copy(appUpdateState = cur.appUpdateState.copy(downloadedApkPath = null))
            }
            downloadAndInstallAppUpdate(launchCtx)
        }
    }
}

internal fun AuraViewModel.launchVerifiedUpdateInstallerImpl(context: Context, apkFile: File) {
    when (AppUpdater.launchApkInstaller(context, apkFile, alreadyVerified = true)) {
        InstallLaunchResult.LAUNCHED -> {
            _uiState.update { cur ->
                cur.copy(appUpdateState = cur.appUpdateState.copy(needsInstallPermission = false, errorMessage = null))
            }
        }
        InstallLaunchResult.NEEDS_UNKNOWN_SOURCES_PERMISSION -> {
            _uiState.update { cur ->
                cur.copy(appUpdateState = cur.appUpdateState.copy(needsInstallPermission = true))
            }
            showToast("Allow 'Install unknown apps' for AuraStream, then tap Install Update")
        }
        InstallLaunchResult.FILE_INVALID -> {
            runCatching { apkFile.delete() }
            _uiState.update { cur ->
                cur.copy(
                    appUpdateState = cur.appUpdateState.copy(
                        downloadedApkPath = null,
                        errorMessage = "Downloaded package was invalid. Tap to retry."
                    )
                )
            }
            showToast("Downloaded APK could not be verified. Please retry.")
        }
        InstallLaunchResult.FAILED -> {
            _uiState.update { cur ->
                cur.copy(
                    appUpdateState = cur.appUpdateState.copy(
                        errorMessage = "Could not open Android package installer"
                    )
                )
            }
            showToast("Unable to open installer on this device")
        }
    }
}

internal fun AuraViewModel.cancelAppUpdateDownloadImpl() {
    appUpdateDownloadJob?.cancel()
    appUpdateDownloadJob = null
    _uiState.update { cur ->
        cur.copy(
            appUpdateState = cur.appUpdateState.copy(
                isDownloading = false,
                downloadProgressPercent = 0,
                errorMessage = null
            )
        )
    }
    showToast("Update download cancelled")
}

internal fun AuraViewModel.computeAndPublishCacheBreakdownImpl(appCtx: Context) {
    val breakdown = AuraCacheDiagnosticsSupport.measureCacheBreakdown(
        appCtx = appCtx,
        api = api,
        repository = repository,
        playInfoCacheSize = _uiState.value.playInfoCache.size
    )
    _uiState.update { it.copy(cacheBreakdown = breakdown) }
}

internal fun AuraViewModel.clearVideoPrebufferCacheImpl(context: Context) {
    val appCtx = context.applicationContext
    prebufferJob?.cancel()
    prebufferJob = null
    fullCacheJob?.cancel()
    fullCacheJob = null
    viewModelScope.launch(Dispatchers.IO) {
        val freedBytes = EpisodePrebufferManager.clearCache(appCtx)
        val freedMb = freedBytes.toFloat() / (1024f * 1024f)
        _uiState.update {
            it.copy(
                ramCacheFreedMb = freedMb,
                fullCachedEpisodeKeys = emptySet()
            )
        }
        computeAndPublishCacheBreakdown(appCtx)
        showToast(String.format(java.util.Locale.US, "Cleared %.1f MB of video pre-buffer cache", freedMb))
    }
}

internal fun AuraViewModel.clearSubtitleCacheImpl(context: Context) {
    val appCtx = context.applicationContext
    viewModelScope.launch(Dispatchers.IO) {
        val freedBytes = VoiceSubtitleEngine.clearOnlineCache(appCtx)
        com.aurastream.app.data.BuiltInSubtitleDetector.clearAllCache(appCtx)
        val freedKb = freedBytes.toFloat() / 1024f
        _uiState.update { st ->
            st.copy(
                subtitleTracks = st.subtitleTracks.filterValues { it.isGenerating || it.isFromOfflineBundle }
            )
        }
        computeAndPublishCacheBreakdown(appCtx)
        if (freedBytes >= 1024L * 1024L) {
            showToast(
                String.format(
                    java.util.Locale.US,
                    "Cleared %.1f MB of online voice CC cache",
                    freedBytes.toFloat() / (1024f * 1024f)
                )
            )
        } else {
            showToast(String.format(java.util.Locale.US, "Cleared %.0f KB of online voice CC cache", freedKb))
        }
    }
}

internal fun AuraViewModel.clearCoverImageCacheImpl(context: Context) {
    val appCtx = context.applicationContext
    viewModelScope.launch(Dispatchers.IO) {
        val before = AesImageDecryptor.cacheSizeBytes()
        AesImageDecryptor.clearCache()
        val freedMb = before.toFloat() / (1024f * 1024f)
        _uiState.update { it.copy(ramCacheFreedMb = freedMb) }
        computeAndPublishCacheBreakdown(appCtx)
        showToast(String.format(java.util.Locale.US, "Cleared %.1f MB of cover image cache", freedMb))
    }
}

internal fun AuraViewModel.clearApiMetadataCacheImpl(context: Context) {
    val appCtx = context.applicationContext
    viewModelScope.launch(Dispatchers.IO) {
        val cleared = api.clearApiCache() + _uiState.value.playInfoCache.size
        _uiState.update { it.copy(playInfoCache = emptyMap()) }
        computeAndPublishCacheBreakdown(appCtx)
        showToast("Cleared $cleared cached API entries")
    }
}

internal fun AuraViewModel.runRamBoosterAndCachePurgeImpl(context: Context? = null) {
    prebufferJob?.cancel()
    prebufferJob = null
    fullCacheJob?.cancel()
    fullCacheJob = null
    val appCtx = context?.applicationContext
    val isDownloadingUpdate = _uiState.value.appUpdateState.isDownloading
    viewModelScope.launch(Dispatchers.IO) {
        val videoBytes = if (appCtx != null) EpisodePrebufferManager.clearCache(appCtx) else 0L
        // Preserve durable local AI subtitles on disk (tiny ~4 KB/ep WebVTT files); only trim RAM cache
        VoiceSubtitleEngine.trimMemoryCache(8)
        val hasActiveAudioExtraction = synchronized(subtitleJobsLock) { subtitleJobs.isNotEmpty() } ||
            batchOfflineCcJob?.isActive == true ||
            nextEpisodeCcPreGenJob?.isActive == true ||
            com.aurastream.app.data.OfflineMediaPipeline.hasActiveCcTasks()
        val audioTmpBytes = if (appCtx != null && !hasActiveAudioExtraction) {
            EpisodeAudioExtractor.cleanupStaleTempFiles(appCtx, maxAgeMs = 0L)
        } else 0L
        val imageBytes = AesImageDecryptor.cacheSizeBytes()
        AesImageDecryptor.clearCache()
        api.clearApiCache()
        val updateApkBytes = if (appCtx != null && !isDownloadingUpdate) {
            listOf(File(appCtx.cacheDir, "updates"), File(appCtx.cacheDir, "app_updates")).sumOf { dir ->
                runCatching {
                    if (dir.exists()) {
                        val size = dir.walkTopDown().filter { it.isFile }.sumOf { it.length() }
                        dir.deleteRecursively()
                        size
                    } else 0L
                }.getOrDefault(0L)
            }
        } else 0L
        val totalFreedBytes = videoBytes + audioTmpBytes + imageBytes + updateApkBytes
        val freedMb = totalFreedBytes.toFloat() / (1024f * 1024f)
        _uiState.update { state ->
            state.copy(
                playInfoCache = emptyMap(),
                fullCachedEpisodeKeys = emptySet(),
                ramCacheFreedMb = freedMb,
                appUpdateState = if (!isDownloadingUpdate && updateApkBytes > 0L) {
                    state.appUpdateState.copy(downloadedApkPath = null)
                } else {
                    state.appUpdateState
                }
            )
        }
        if (appCtx != null) {
            computeAndPublishCacheBreakdown(appCtx)
        }
        showToast(
            String.format(
                java.util.Locale.US,
                "Cleared %.1f MB of temp cache (downloads & saved CC protected)",
                freedMb
            )
        )
    }
}

internal fun AuraViewModel.autoRecoverAndRefreshFeedImpl() {
    if (_uiState.value.offlineOnlyMode || api.offlineOnlyMode) {
        _uiState.update { it.copy(isLoadingFeed = false) }
        showToast("Offline-Only Mode is active · Turn it off to recover mirrors")
        return
    }
    viewModelScope.launch {
        _uiState.update { it.copy(isLoadingFeed = true, feedError = null) }
        try {
            val results = api.probeAllLines()
            val fastest = results.filter { it.ok }.minByOrNull { it.ms }
            if (fastest != null) {
                val lineChanged = api.currentBase != fastest.url
                api.baseLineUrl = fastest.url
                if (lineChanged) {
                    AesImageDecryptor.clearFailedUrls()
                }
                _uiState.update {
                    it.copy(
                        lineProbes = results,
                        baseLineUrl = fastest.url,
                        playInfoCache = if (lineChanged) emptyMap() else it.playInfoCache,
                        playErrorByKey = if (lineChanged) emptyMap() else it.playErrorByKey
                    )
                }
                persistVault()
            } else {
                _uiState.update { it.copy(lineProbes = results) }
            }
            refreshHomeFeed()
            loadDiscoveryMetadata()
        } catch (ce: CancellationException) {
            throw ce
        } catch (_: Throwable) {
            _uiState.update {
                it.copy(
                    isLoadingFeed = false,
                    feedError = AuraSecurityGuard.maskSecretDomains(
                        api.lastNetworkError ?: "Unable to recover streaming line. Tap Retry."
                    )
                )
            }
        }
    }
}

internal fun AuraViewModel.probeStreamingLinesImpl() {
    if (_uiState.value.offlineOnlyMode || api.offlineOnlyMode) {
        showToast("Offline-Only Mode is active · Turn it off to probe mirrors")
        return
    }
    if (_uiState.value.isProbingLines) return
    viewModelScope.launch {
        _uiState.update { it.copy(isProbingLines = true) }
        try {
            val results = api.probeAllLines()
            _uiState.update {
                it.copy(
                    lineProbes = results,
                    isProbingLines = false
                )
            }
            if (_uiState.value.autoLine) {
                val fastest = results.filter { it.ok }.minByOrNull { it.ms }
                if (fastest != null &&
                    !fastest.url.trim().trimEnd('/').equals(api.currentBase.trim().trimEnd('/'), ignoreCase = true)
                ) {
                    selectBaseLine(fastest.url, silent = true)
                }
            }
        } catch (ce: CancellationException) {
            throw ce
        } catch (t: Throwable) {
            val safeErr = AuraSecurityGuard.maskSecretDomains(t.message).take(60).ifBlank { "network unavailable" }
            showToast("Mirror probe failed: $safeErr")
        } finally {
            _uiState.update { it.copy(isProbingLines = false) }
        }
    }
}

internal fun AuraViewModel.switchToFastestMirrorAndRetryImpl(videoId: Int, epNum: Int) {
    if (_uiState.value.offlineOnlyMode) {
        showToast("Offline-Only Mode is active · Turn it off to probe mirrors")
        return
    }
    if (_uiState.value.isProbingLines) return
    val targetKey = if (videoId > 0 && epNum > 0) "${videoId}_$epNum" else null
    val previousError = targetKey?.let { _uiState.value.playErrorByKey[it] }
    viewModelScope.launch {
        _uiState.update { state ->
            state.copy(
                isProbingLines = true,
                playErrorByKey = if (targetKey != null) state.playErrorByKey - targetKey else state.playErrorByKey
            )
        }
        try {
            val results = api.probeAllLines()
            val fastest = results.filter { it.ok }.minByOrNull { it.ms }
            val metrics = withContext(Dispatchers.IO) { repository.readWifiLinkMetrics() }
            if (fastest != null) {
                val lineChanged = api.currentBase != fastest.url
                api.baseLineUrl = fastest.url
                AesImageDecryptor.clearFailedUrls()
                _uiState.update {
                    it.copy(
                        lineProbes = results,
                        baseLineUrl = fastest.url,
                        playInfoCache = if (lineChanged) emptyMap() else it.playInfoCache,
                        playErrorByKey = emptyMap(),
                        isProbingLines = false,
                        wifiMetrics = metrics
                    )
                }
                saveLocalOnly()
                val displayNode = if (AuraSecurityGuard.isPublicRestrictedUi) {
                    AuraSecurityGuard.publicSafeNodeName(fastest.url)
                } else {
                    fastest.name
                }
                showToast("Switched to fastest mirror ($displayNode, ${fastest.ms} ms)")
                if (videoId > 0 && epNum > 0) {
                    ensureVideoDetailLoaded(videoId, epNum, forceRefreshPlay = true)
                }
            } else {
                _uiState.update { state ->
                    state.copy(
                        lineProbes = results,
                        isProbingLines = false,
                        wifiMetrics = metrics,
                        playErrorByKey = if (targetKey != null && previousError != null && !state.playErrorByKey.containsKey(targetKey)) {
                            state.playErrorByKey + (targetKey to previousError)
                        } else state.playErrorByKey
                    )
                }
                showToast("Could not reach any mirror right now")
            }
        } catch (ce: CancellationException) {
            throw ce
        } catch (t: Throwable) {
            if (targetKey != null && previousError != null) {
                _uiState.update { state ->
                    if (state.playErrorByKey.containsKey(targetKey)) state
                    else state.copy(playErrorByKey = state.playErrorByKey + (targetKey to previousError))
                }
            }
            val safeErr = AuraSecurityGuard.maskSecretDomains(t.message).take(60).ifBlank { "network unavailable" }
            showToast("Mirror switch failed: $safeErr")
        } finally {
            _uiState.update { it.copy(isProbingLines = false) }
        }
    }
}

internal fun AuraViewModel.selectBaseLineImpl(url: String, silent: Boolean = false) {
    val cleaned = url.trim().trimEnd('/')
    if (cleaned.isEmpty()) return
    val lineChanged = api.currentBase != cleaned
    api.baseLineUrl = cleaned
    AesImageDecryptor.clearFailedUrls()
    _uiState.update {
        it.copy(
            baseLineUrl = cleaned,
            playInfoCache = if (lineChanged) emptyMap() else it.playInfoCache,
            playErrorByKey = emptyMap()
        )
    }
    persistVault()
    if (!silent) {
        val safeNode = AuraSecurityGuard.publicSafeNodeName(cleaned)
        showToast("Switched active streaming node to $safeNode")
    }
    refreshHomeFeed()
    loadDiscoveryMetadata()
}

internal fun AuraViewModel.runNetworkDiagnosticsImpl() {
    if (_uiState.value.offlineOnlyMode || api.offlineOnlyMode) {
        showToast("Offline-Only Mode is active · Turn it off to run network diagnostics")
        return
    }
    if (_uiState.value.isRunningDiag) return
    viewModelScope.launch {
        _uiState.update { it.copy(isRunningDiag = true) }
        try {
            val report = api.runNetworkDiagnostics()
            _uiState.update {
                it.copy(
                    netDiagReport = report,
                    isRunningDiag = false
                )
            }
        } catch (ce: CancellationException) {
            throw ce
        } catch (t: Throwable) {
            val safeErr = AuraSecurityGuard.maskSecretDomains(t.message).take(60).ifBlank { "unknown error" }
            showToast("Network diagnostics failed: $safeErr")
        } finally {
            _uiState.update { it.copy(isRunningDiag = false) }
        }
    }
}
