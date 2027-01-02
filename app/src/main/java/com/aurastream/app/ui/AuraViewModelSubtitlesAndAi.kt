package com.aurastream.app.ui

import android.content.Context
import android.net.Uri
import androidx.lifecycle.viewModelScope
import com.aurastream.app.BuildConfig
import com.aurastream.app.data.ApiKeyHealthStatus
import com.aurastream.app.data.ApiKeyRoutingMode
import com.aurastream.app.data.AuthMode
import com.aurastream.app.data.BackupShareTarget
import com.aurastream.app.data.BuiltInSubtitleDetector
import com.aurastream.app.data.CloudSubtitleRepository
import com.aurastream.app.data.CloudUserSyncRepository
import com.aurastream.app.data.DeviceMemoryProfile
import com.aurastream.app.data.EpisodePrebufferManager
import com.aurastream.app.data.EpisodeSubtitleTrack
import com.aurastream.app.data.GeminiApiKeyPool
import com.aurastream.app.data.OfflineEpisode
import com.aurastream.app.data.OfflineMediaPipeline
import com.aurastream.app.data.PersonalCcBackupManager
import com.aurastream.app.data.VoiceSubtitleEngine
import com.aurastream.app.data.runSuspendCatching
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

internal fun AuraViewModel.openCcLayoutEditorImpl(
    previewVideoId: Int? = null,
    previewEpNum: Int = 1,
    previewStreamUrl: String? = null,
    previewCoverUrl: String? = null,
    previewTitle: String? = null,
    previewHeaders: Map<String, String> = emptyMap(),
    initialPositionMs: Long = 0L
) {
    val s = _uiState.value
    if (previewVideoId != null) {
        pushSubScreen(
            SubScreen.CcLayoutEditor(
                previewVideoId = previewVideoId,
                previewEpNum = previewEpNum.coerceAtLeast(1),
                previewStreamUrl = previewStreamUrl,
                previewCoverUrl = previewCoverUrl,
                previewTitle = previewTitle,
                previewHeaders = previewHeaders,
                initialPositionMs = initialPositionMs.coerceAtLeast(0L)
            )
        )
        return
    }
    val activeHomeVideo = s.homeCatalog.getOrNull(s.currentHomeIndex) ?: s.homeCatalog.firstOrNull()
    val offlinePreview = s.offlineEpisodes.firstOrNull()
    val historyPreview = s.history.firstOrNull()
    val chosenVideoId = activeHomeVideo?.id ?: historyPreview?.id ?: offlinePreview?.videoId
    val chosenEp = chosenVideoId?.let { id ->
        (s.activeEpisodeByVideo[id]
            ?: historyPreview?.takeIf { it.id == id }?.ep
            ?: offlinePreview?.takeIf { it.videoId == id }?.epNum
            ?: 1).coerceAtLeast(1)
    } ?: 1
    val chosenCover = activeHomeVideo?.cover
        ?: historyPreview?.cover
        ?: offlinePreview?.cover
        ?: chosenVideoId?.let { s.knownVideos[it]?.cover }
    val chosenTitle = activeHomeVideo?.title
        ?: historyPreview?.title
        ?: offlinePreview?.title
        ?: chosenVideoId?.let { s.knownVideos[it]?.title }
    val cachedPlay = chosenVideoId?.let { s.playInfoCache["${it}:$chosenEp"] }
    val offlineUrl = chosenVideoId?.let { id ->
        s.offlineEpisodes.firstOrNull { it.videoId == id && it.epNum == chosenEp }?.videoUrl
    }
    val chosenUrl = offlineUrl?.takeIf { it.isNotBlank() }
        ?: cachedPlay?.videoUrlHevc?.takeIf { it.isNotBlank() && s.preferHevc }
        ?: cachedPlay?.videoUrl?.takeIf { it.isNotBlank() }
        ?: cachedPlay?.fallbackVideoUrl?.takeIf { it.isNotBlank() }
    pushSubScreen(
        SubScreen.CcLayoutEditor(
            previewVideoId = chosenVideoId,
            previewEpNum = chosenEp,
            previewStreamUrl = chosenUrl,
            previewCoverUrl = chosenCover,
            previewTitle = chosenTitle,
            previewHeaders = cachedPlay?.headers.orEmpty()
        )
    )
}

internal fun AuraViewModel.addGeminiApiKeysImpl(rawInput: String, label: String = "") {
    val ctx = repository.appContext ?: return
    if (_uiState.value.offlineOnlyMode) {
        val msg = "Offline-Only Mode is active · Turn it off to add and verify API keys"
        _uiState.update { it.copy(lastApiKeyVerifyError = msg) }
        showToast(msg)
        return
    }
    if (_uiState.value.isVerifyingNewApiKeys) return
    viewModelScope.launch {
        _uiState.update { it.copy(isVerifyingNewApiKeys = true, lastApiKeyVerifyError = null) }
        try {
            val rejectDead = GeminiApiKeyPool.currentIsPublicEdition()
            val res = withContext(Dispatchers.IO) {
                GeminiApiKeyPool.addAndVerifyKeys(
                    context = ctx,
                    rawInput = rawInput,
                    customLabel = label,
                    rejectDeadKeys = rejectDead
                )
            }
            val totalAdded = res.addedLiveCount + res.addedPendingCount
            if (totalAdded > 0) {
                markOnboardingSeenLocally(ctx)
                clearErrorOnlySubtitleTracks()
                OfflineMediaPipeline.notifySchedulerStateChanged()
                syncAllLocalKeysToCloudIfSignedIn()
                scheduleCloudSettingsSync()
            }
            val unsupportedHint = if (totalAdded == 0 && res.rejectedDeadCount == 0 && !res.capReached && res.duplicateCount == 0) {
                res.lastErrorMessage?.takeIf { it.isNotBlank() } ?: GeminiApiKeyPool.classifyUnsupportedKeyPrefix(rawInput)
            } else {
                null
            }
            val verifyError = when {
                totalAdded == 0 && res.rejectedDeadCount > 0 ->
                    res.lastErrorMessage?.takeIf { it.isNotBlank() }
                        ?: "Dead, revoked, or invalid API key rejected. Only live Gemini or Groq keys are accepted."
                totalAdded == 0 && res.capReached -> "Maximum 30 API keys reached"
                totalAdded == 0 && res.duplicateCount > 0 -> "API key already exists in your pool"
                !unsupportedHint.isNullOrBlank() -> unsupportedHint
                totalAdded == 0 -> "Enter a valid live Gemini (AIza... / AQ....) or Groq (gsk_...) key (20+ chars)"
                else -> null
            }
            val shouldCloseMandatoryOnboarding = res.addedLiveCount > 0 &&
                _uiState.value.showApiKeyOnboardingSheet &&
                GeminiApiKeyPool.stateFlow.value.hasMandatoryLiveKeyForPublic
            _uiState.update {
                it.copy(
                    lastApiKeyVerifyError = verifyError,
                    showApiKeyOnboardingSheet = if (shouldCloseMandatoryOnboarding) false else it.showApiKeyOnboardingSheet
                )
            }
            val msg = when {
                res.addedLiveCount > 0 && res.rejectedDeadCount > 0 ->
                    "Verified ${res.addedLiveCount} live key(s) · Rejected ${res.rejectedDeadCount} dead/revoked key(s)"
                res.addedLiveCount > 0 ->
                    "Verified & saved ${res.addedLiveCount} live API ${if (res.addedLiveCount == 1) "key" else "keys"}"
                res.addedPendingCount > 0 ->
                    "Saved ${res.addedPendingCount} backup API ${if (res.addedPendingCount == 1) "key" else "keys"}"
                else -> verifyError ?: "Could not verify API key"
            }
            showToast(msg)
        } finally {
            _uiState.update { it.copy(isVerifyingNewApiKeys = false) }
        }
    }
}

internal fun AuraViewModel.removeGeminiApiKeyImpl(keyId: String) {
    val ctx = repository.appContext ?: return
    GeminiApiKeyPool.removeKey(ctx, keyId)
    OfflineMediaPipeline.notifySchedulerStateChanged()
    val uid = activeFirebaseUid?.takeIf { authMode == AuthMode.GOOGLE && it.isNotBlank() }
    val repo = cloudSyncRepo
    if (uid != null && repo != null) {
        viewModelScope.launch {
            repo.deleteSyncedApiKey(uid, keyId)
                .onFailure { handleCloudSyncFailureImpl(it) }
        }
    }
    enforcePublicMandatoryApiKeyGateIfNeeded("No live API key remaining. Add a live Gemini or Groq key to continue.")
    showToast("API key removed")
}

internal fun AuraViewModel.setGeminiApiKeyEnabledImpl(keyId: String, enabled: Boolean) {
    val ctx = repository.appContext ?: return
    GeminiApiKeyPool.setKeyEnabled(ctx, keyId, enabled)
    OfflineMediaPipeline.notifySchedulerStateChanged()
    if (enabled) {
        clearErrorOnlySubtitleTracks()
    } else {
        enforcePublicMandatoryApiKeyGateIfNeeded("At least one live API key must remain active on AuraStream Public.")
    }
    syncSingleApiKeyToCloudIfSignedInImpl(keyId)
}

internal fun AuraViewModel.setApiKeyRoutingModeImpl(mode: ApiKeyRoutingMode) {
    val ctx = repository.appContext ?: return
    GeminiApiKeyPool.setRoutingMode(ctx, mode)
    OfflineMediaPipeline.notifySchedulerStateChanged()
    scheduleCloudSettingsSync()
    showToast("AI routing set to ${mode.label}")
}

internal fun AuraViewModel.testGeminiApiKeyImpl(keyId: String) {
    if (_uiState.value.offlineOnlyMode) {
        showToast("Offline-Only Mode is active · Turn it off to test API keys")
        return
    }
    viewModelScope.launch(Dispatchers.IO) {
        try {
            val entry = GeminiApiKeyPool.testSingleKey(keyId) ?: return@launch
            if (entry.status == ApiKeyHealthStatus.ACTIVE) {
                clearErrorOnlySubtitleTracks()
            } else if (entry.status == ApiKeyHealthStatus.INVALID) {
                enforcePublicMandatoryApiKeyGateIfNeeded(
                    entry.lastError ?: "Your API key is dead or revoked. Add a live Gemini or Groq key to continue."
                )
            }
            val msg = when (entry.status) {
                ApiKeyHealthStatus.ACTIVE -> "${entry.label} working (${entry.lastLatencyMs ?: 0}ms · ${entry.lastModel})"
                ApiKeyHealthStatus.RATE_LIMITED -> "${entry.label} rate limited (429)"
                ApiKeyHealthStatus.INVALID -> "${entry.label} is dead, revoked, or unauthorized"
                else -> "${entry.label}: ${entry.lastError ?: "Test failed"}"
            }
            showToast(msg)
        } catch (ce: CancellationException) {
            throw ce
        } catch (_: Throwable) {
            showToast("Live API key test failed")
        }
    }
}

internal fun AuraViewModel.testAllGeminiApiKeysImpl() {
    if (_uiState.value.offlineOnlyMode) {
        showToast("Offline-Only Mode is active · Turn it off to test API keys")
        return
    }
    viewModelScope.launch(Dispatchers.IO) {
        try {
            GeminiApiKeyPool.testAllKeys()
            val snap = GeminiApiKeyPool.stateFlow.value
            if (snap.verifiedLiveCount > 0) {
                clearErrorOnlySubtitleTracks()
            } else {
                enforcePublicMandatoryApiKeyGateIfNeeded(
                    "All saved API keys failed live verification (dead or revoked). Add a live key to continue."
                )
            }
            showToast("Live test complete: ${snap.activeHealthyCount}/${snap.enabledCount} keys ready")
        } catch (ce: CancellationException) {
            throw ce
        } catch (_: Throwable) {
            showToast("Live API key test failed")
        }
    }
}

internal fun AuraViewModel.clearGeminiApiKeyCooldownsImpl() {
    GeminiApiKeyPool.clearAllCooldowns()
    if (!com.aurastream.app.data.AuraSecurityGuard.isPublicRestrictedUi) {
        com.aurastream.app.data.CloudflareAiClient.clearAllCooldowns()
        VoiceSubtitleEngine.clearFirebaseTelemetry()
    }
    OfflineMediaPipeline.clearRateLimitBackoff()
    clearErrorOnlySubtitleTracks()
    showToast("Cleared all AI cooldowns and quota counters")
}

internal fun AuraViewModel.removeInvalidGeminiApiKeysImpl() {
    val ctx = repository.appContext ?: return
    val beforeIds = GeminiApiKeyPool.stateFlow.value.keys.map { it.id }.toSet()
    val removed = GeminiApiKeyPool.removeInvalidKeys(ctx)
    if (removed > 0) {
        OfflineMediaPipeline.notifySchedulerStateChanged()
        val afterIds = GeminiApiKeyPool.stateFlow.value.keys.map { it.id }.toSet()
        val deletedIds = beforeIds - afterIds
        val uid = activeFirebaseUid?.takeIf { authMode == AuthMode.GOOGLE && it.isNotBlank() }
        val repo = cloudSyncRepo
        if (uid != null && repo != null && deletedIds.isNotEmpty()) {
            viewModelScope.launch {
                deletedIds.forEach {
                    repo.deleteSyncedApiKey(uid, it)
                        .onFailure { err -> handleCloudSyncFailureImpl(err) }
                }
            }
        }
        enforcePublicMandatoryApiKeyGateIfNeeded("Invalid keys removed. Add a live Gemini or Groq key to continue.")
        showToast("Removed $removed invalid API ${if (removed == 1) "key" else "keys"}")
    } else {
        showToast("No invalid keys to remove")
    }
}

internal fun AuraViewModel.renameGeminiApiKeyImpl(keyId: String, newLabel: String) {
    val ctx = repository.appContext ?: return
    if (GeminiApiKeyPool.renameKey(ctx, keyId, newLabel)) {
        syncSingleApiKeyToCloudIfSignedInImpl(keyId)
        showToast("API key label updated")
    }
}

internal fun AuraViewModel.cacheFullOnlineEpisodeImpl(
    videoId: Int,
    epNum: Int,
    streamUrl: String,
    headers: Map<String, String> = emptyMap()
) {
    val appCtx = repository.appContext ?: return
    if (!shouldAllowFullEpisodeCache()) return
    val cleanUrl = streamUrl.trim()
    if (cleanUrl.isBlank() || cleanUrl.startsWith("file://") || !cleanUrl.startsWith("http")) return
    val key = "$videoId:$epNum"
    if (_uiState.value.fullCachedEpisodeKeys.contains(key) &&
        EpisodePrebufferManager.isEpisodeFullyCached(appCtx, cleanUrl)
    ) {
        return
    }
    fullCacheJob?.cancel()
    fullCacheJob = viewModelScope.launch(Dispatchers.IO) {
        try {
            val cached = EpisodePrebufferManager.cacheFullEpisode(
                context = appCtx,
                streamUrl = cleanUrl,
                headers = headers
            )
            if (cached) {
                _uiState.update { st ->
                    st.copy(fullCachedEpisodeKeys = (st.fullCachedEpisodeKeys + key).toList().takeLast(32).toSet())
                }
            }
        } catch (ce: CancellationException) {
            throw ce
        } catch (_: Throwable) {
        }
    }
}

internal fun AuraViewModel.resolveOfflineEpisodeDirImpl(
    videoId: Int,
    epNum: Int,
    offlineVideoUrl: String? = null
): File? {
    val rawUrl = offlineVideoUrl
        ?: _uiState.value.offlineEpisodes.firstOrNull { it.videoId == videoId && it.epNum == epNum }?.videoUrl
    if (!rawUrl.isNullOrBlank()) {
        val fromFile = com.aurastream.app.data.AuraRepository.resolveLocalFile(rawUrl)?.parentFile
        if (fromFile != null && fromFile.isDirectory) return fromFile
    }
    return File(repository.offlineMediaDir(), "${videoId}_ep${epNum}").takeIf { it.isDirectory }
}

internal fun AuraViewModel.clearErrorOnlySubtitleTracksImpl() {
    _uiState.update { st ->
        val cleaned = st.subtitleTracks.filterValues { track ->
            track.cues.isNotEmpty() || track.isGenerating || track.errorMessage.isNullOrBlank()
        }
        if (cleaned.size == st.subtitleTracks.size) st else st.copy(subtitleTracks = cleaned)
    }
}

internal fun AuraViewModel.ensureEpisodeSubtitlesImpl(
    videoId: Int,
    epNum: Int,
    mediaUrl: String,
    headers: Map<String, String> = emptyMap(),
    forceRegenerate: Boolean = false,
    retryMissingOnly: Boolean = false
) {
    val appCtx = repository.appContext ?: return
    val cleanUrl = mediaUrl.trim()
    if (cleanUrl.isBlank()) return
    val key = VoiceSubtitleEngine.cacheKey(videoId, epNum)
    val offlineDir = resolveOfflineEpisodeDir(videoId, epNum, if (cleanUrl.startsWith("file://")) cleanUrl else null)

    val existingState = _uiState.value.subtitleTracks[key]
    var effectiveRetryMissingOnly = retryMissingOnly
    if (!forceRegenerate) {
        // Always prioritize real loaded/imported/Cloud CC captions BEFORE any cached
        // built-in English CC OCR verdict so user imports and regenerated tracks are never
        // shadowed after an app restart.
        if (existingState != null && existingState.cues.isNotEmpty() && !existingState.isGenerating && !existingState.isPartial) {
            if (offlineDir != null && !existingState.isFromOfflineBundle) {
                viewModelScope.launch(Dispatchers.IO) {
                    val copied = VoiceSubtitleEngine.copyCachedSubtitleToOfflineDir(appCtx, videoId, epNum, offlineDir)
                    if (copied) {
                        markOfflineEpisodeHasSubtitlesImpl(videoId, epNum)
                    }
                }
            }
            scheduleNextEpisodeSubtitlePreGenerationImpl(videoId, epNum)
            return
        }
        val memTrack = VoiceSubtitleEngine.loadCachedSubtitlesFromMemory(
            videoId = videoId,
            epNum = epNum,
            requireOfflineBacked = offlineDir != null
        )
        if (memTrack != null) {
            _uiState.update { st ->
                st.copy(subtitleTracks = boundedMapPut(st.subtitleTracks, key, memTrack, 24))
            }
            val hasLocalCuratedOnline = offlineDir != null &&
                VoiceSubtitleEngine.readSubtitleFileSourceNote(
                    VoiceSubtitleEngine.onlineSubtitleFileReadOnly(appCtx, videoId, epNum)
                ) == VoiceSubtitleEngine.SOURCE_NOTE_CLOUD_CURATED
            val needsCuratedUpgrade = VoiceSubtitleEngine.testChunkTranscriberOverride == null &&
                CloudSubtitleRepository.shouldUpgradeLocalToCuratedR2(appCtx, videoId, epNum, offlineDir) &&
                (hasLocalCuratedOnline || (!_uiState.value.offlineOnlyMode && repository.isNetworkAvailable()))
            if (!needsCuratedUpgrade) {
                scheduleNextEpisodeSubtitlePreGenerationImpl(videoId, epNum)
                return
            }
        }
        if (existingState != null && existingState.isPartial && !existingState.isGenerating &&
            existingState.missingChunkIndices.isNotEmpty()
        ) {
            // Automatically resume ONLY the missing chunks using the saved checkpoint rather than
            // permanently leaving half the episode without captions.
            effectiveRetryMissingOnly = true
        }
        if (existingState != null && existingState.hasBuiltInEnglishCc && existingState.cues.isEmpty() &&
            (!CloudSubtitleRepository.isCloudCcEnabledForCurrentEdition() ||
                CloudSubtitleRepository.isEpisodeListedInManifest(videoId, epNum) == false)
        ) {
            return
        }
    }

    val (activeJob, activeUrl) = synchronized(subtitleJobsLock) {
        subtitleJobs[key] to subtitleJobUrls[key]
    }
    if (!forceRegenerate && activeJob != null && activeJob.isActive && activeUrl == cleanUrl) return
    if (activeJob != null && activeJob.isActive) {
        activeJob.cancel()
    }
    if ((forceRegenerate || effectiveRetryMissingOnly) &&
        (_uiState.value.offlineOnlyMode || !repository.isNetworkAvailable()) &&
        existingState != null &&
        (existingState.cues.isNotEmpty() || existingState.hasBuiltInEnglishCc)
    ) {
        showToast(
            if (_uiState.value.offlineOnlyMode) {
                "Disable Offline-Only Mode to regenerate English CC"
            } else {
                "Connect to internet to regenerate English CC"
            }
        )
        return
    }
    if (effectiveRetryMissingOnly && existingState != null) {
        val retryLoading = existingState.copy(
            isGenerating = true,
            errorMessage = null
        )
        _uiState.update { st ->
            st.copy(subtitleTracks = boundedMapPut(st.subtitleTracks, key, retryLoading, 24))
        }
    } else if (forceRegenerate && !effectiveRetryMissingOnly) {
        autoRecoveredPartialSubtitleKeys.remove(key)
        BuiltInSubtitleDetector.clearVerdictForForceRegenerate(appCtx, videoId, epNum)
        val immediateLoading = EpisodeSubtitleTrack(
            videoId = videoId,
            epNum = epNum,
            isGenerating = true,
            sourceLabel = "Voice Auto",
            errorMessage = null
        )
        _uiState.update { st ->
            st.copy(subtitleTracks = boundedMapPut(st.subtitleTracks, key, immediateLoading, 24))
        }
    }

    var jobRef: Job? = null
    val job = viewModelScope.launch(Dispatchers.IO, start = CoroutineStart.LAZY) {
        try {
            VoiceSubtitleEngine.migrateLegacyOnlineCacheIfNeeded(appCtx)
            if (!forceRegenerate) {
                val cachedTrack = VoiceSubtitleEngine.loadCachedSubtitles(
                    context = appCtx,
                    videoId = videoId,
                    epNum = epNum,
                    offlineEpisodeDir = offlineDir
                )
                if (cachedTrack != null && cachedTrack.cues.isNotEmpty()) {
                    if (offlineDir != null && !cachedTrack.isFromOfflineBundle) {
                        val copied = VoiceSubtitleEngine.copyCachedSubtitleToOfflineDir(appCtx, videoId, epNum, offlineDir)
                        if (copied) {
                            markOfflineEpisodeHasSubtitlesImpl(videoId, epNum)
                        }
                    }
                    var effectiveTrack: EpisodeSubtitleTrack = cachedTrack
                    if (VoiceSubtitleEngine.testChunkTranscriberOverride == null &&
                        CloudSubtitleRepository.shouldUpgradeLocalToCuratedR2(appCtx, videoId, epNum, offlineDir)
                    ) {
                        val onlineCachedFile = VoiceSubtitleEngine.onlineSubtitleFileReadOnly(appCtx, videoId, epNum)
                        if (offlineDir != null &&
                            VoiceSubtitleEngine.readSubtitleFileSourceNote(onlineCachedFile) ==
                            VoiceSubtitleEngine.SOURCE_NOTE_CLOUD_CURATED &&
                            VoiceSubtitleEngine.copyCachedSubtitleToOfflineDir(
                                appCtx,
                                videoId,
                                epNum,
                                offlineDir,
                                overwriteNonManual = true
                            )
                        ) {
                            VoiceSubtitleEngine.loadCachedSubtitles(appCtx, videoId, epNum, offlineDir)?.let { promoted ->
                                effectiveTrack = promoted
                                VoiceSubtitleEngine.putMemoryCache(key, promoted)
                                markOfflineEpisodeHasSubtitlesImpl(videoId, epNum)
                            }
                        } else if (!_uiState.value.offlineOnlyMode && repository.isNetworkAvailable()) {
                            _uiState.update { st ->
                                st.copy(subtitleTracks = boundedMapPut(st.subtitleTracks, key, cachedTrack, 24))
                            }
                            val upgraded = CloudSubtitleRepository.tryDownloadIfPersonal(
                                context = appCtx,
                                videoId = videoId,
                                epNum = epNum,
                                offlineEpisodeDir = offlineDir
                            )
                            if (upgraded != null && upgraded.cues.isNotEmpty()) {
                                effectiveTrack = upgraded
                                VoiceSubtitleEngine.putMemoryCache(key, upgraded)
                                if (offlineDir != null && upgraded.isFromOfflineBundle) {
                                    markOfflineEpisodeHasSubtitlesImpl(videoId, epNum)
                                }
                            }
                        }
                    }
                    if (VoiceSubtitleEngine.testChunkTranscriberOverride == null &&
                        effectiveTrack === cachedTrack &&
                        !_uiState.value.offlineOnlyMode
                    ) {
                        CloudSubtitleRepository.tryBackupExistingLocalIfPersonalAsync(
                            context = appCtx,
                            videoId = videoId,
                            epNum = epNum,
                            detectedLanguage = cachedTrack.detectedLanguage,
                            cues = cachedTrack.cues
                        )
                    }
                    _uiState.update { st ->
                        st.copy(subtitleTracks = boundedMapPut(st.subtitleTracks, key, effectiveTrack, 24))
                    }
                    scheduleNextEpisodeSubtitlePreGenerationImpl(videoId, epNum)
                    return@launch
                }
                if (BuiltInSubtitleDetector.getCachedVerdict(appCtx, videoId, epNum) == true &&
                    (!CloudSubtitleRepository.isCloudCcEnabledForCurrentEdition() ||
                        CloudSubtitleRepository.isEpisodeListedInManifest(videoId, epNum) == false)
                ) {
                    val builtInTrack = EpisodeSubtitleTrack(
                        videoId = videoId,
                        epNum = epNum,
                        detectedLanguage = "English (On-video)",
                        isGenerating = false,
                        isPartial = false,
                        sourceLabel = "On-video English CC",
                        hasBuiltInEnglishCc = true
                    )
                    _uiState.update { st ->
                        st.copy(subtitleTracks = boundedMapPut(st.subtitleTracks, key, builtInTrack, 24))
                    }
                    return@launch
                }
            }
            if (_uiState.value.offlineOnlyMode || !repository.isNetworkAvailable()) {
                val errMsg = if (_uiState.value.offlineOnlyMode) {
                    "Disable Offline-Only Mode to generate English CC for this episode."
                } else {
                    "Connect to internet to generate English CC for this episode."
                }
                _uiState.update { st ->
                    val existingNow = st.subtitleTracks[key]
                    val offlineErr = if (existingNow != null && existingNow.cues.isNotEmpty()) {
                        existingNow.copy(isGenerating = false, errorMessage = errMsg)
                    } else {
                        EpisodeSubtitleTrack(
                            videoId = videoId,
                            epNum = epNum,
                            isGenerating = false,
                            errorMessage = errMsg
                        )
                    }
                    st.copy(subtitleTracks = boundedMapPut(st.subtitleTracks, key, offlineErr, 24))
                }
                return@launch
            }
            val allowAiNow = _uiState.value.aiCcEnabled || forceRegenerate
            if (allowAiNow && GeminiApiKeyPool.currentIsPublicEdition() && VoiceSubtitleEngine.testChunkTranscriberOverride == null) {
                if (!GeminiApiKeyPool.hasVerifiedLiveKeys()) {
                    val hasUntested = GeminiApiKeyPool.stateFlow.value.keys.any {
                        it.enabled && it.status == ApiKeyHealthStatus.UNTESTED
                    }
                    if (hasUntested) {
                        GeminiApiKeyPool.testAllKeys()
                    }
                }
                if (!GeminiApiKeyPool.hasVerifiedLiveKeys()) {
                    val publicKeyErr = EpisodeSubtitleTrack(
                        videoId = videoId,
                        epNum = epNum,
                        isGenerating = false,
                        errorMessage = "Public Edition needs a live verified Gemini or Groq API key. Open AI API Keys or turn Live AI OFF."
                    )
                    _uiState.update { st ->
                        st.copy(subtitleTracks = boundedMapPut(st.subtitleTracks, key, publicKeyErr, 24))
                    }
                    return@launch
                }
            }
            val resultTrack = VoiceSubtitleEngine.generateEpisodeSubtitles(
                context = appCtx,
                videoId = videoId,
                epNum = epNum,
                mediaUrl = cleanUrl,
                headers = headers,
                offlineEpisodeDir = offlineDir,
                forceRegenerate = forceRegenerate,
                retryMissingOnly = effectiveRetryMissingOnly,
                isForegroundPriority = true,
                allowAiGeneration = allowAiNow
            ) { progressTrack ->
                _uiState.update { st ->
                    st.copy(subtitleTracks = boundedMapPut(st.subtitleTracks, key, progressTrack, 24))
                }
            }
            var finalTrack = resultTrack
            if (allowAiNow &&
                !effectiveRetryMissingOnly &&
                finalTrack.isPartial &&
                repository.isNetworkAvailable() &&
                !_uiState.value.offlineOnlyMode &&
                autoRecoveredPartialSubtitleKeys.add(key)
            ) {
                finalTrack = VoiceSubtitleEngine.generateEpisodeSubtitles(
                    context = appCtx,
                    videoId = videoId,
                    epNum = epNum,
                    mediaUrl = cleanUrl,
                    headers = headers,
                    offlineEpisodeDir = offlineDir,
                    forceRegenerate = false,
                    retryMissingOnly = finalTrack.missingChunkIndices.isNotEmpty(),
                    isForegroundPriority = true,
                    allowAiGeneration = true
                ) { progressTrack ->
                    _uiState.update { st ->
                        st.copy(subtitleTracks = boundedMapPut(st.subtitleTracks, key, progressTrack, 24))
                    }
                }
            }
            if (finalTrack.hasBuiltInEnglishCc && finalTrack.cues.isEmpty()) {
                _uiState.update { st ->
                    st.copy(subtitleTracks = boundedMapPut(st.subtitleTracks, key, finalTrack, 24))
                }
                showToast("English CC detected on video")
                return@launch
            }
            if (offlineDir != null &&
                finalTrack.cues.isNotEmpty() &&
                VoiceSubtitleEngine.offlineSubtitleFile(offlineDir).let { it.exists() && it.length() > 12L }
            ) {
                markOfflineEpisodeHasSubtitlesImpl(videoId, epNum)
            }
            if (finalTrack.cues.isNotEmpty() && !finalTrack.isPartial) {
                scheduleNextEpisodeSubtitlePreGenerationImpl(videoId, epNum)
                if (!BuildConfig.ADS_ENABLED) {
                    schedulePersonalAutoBackupImpl(delayMs = 3_500L)
                }
            }
        } catch (ce: CancellationException) {
            throw ce
        } catch (t: Throwable) {
            val errTrack = EpisodeSubtitleTrack(
                videoId = videoId,
                epNum = epNum,
                isGenerating = false,
                isPartial = false,
                errorMessage = VoiceSubtitleEngine.formatUserFacingError(t)
            )
            _uiState.update { st ->
                val existing = st.subtitleTracks[key]
                val merged = if (existing != null && existing.cues.isNotEmpty()) {
                    existing.copy(
                        isGenerating = false,
                        isPartial = true,
                        errorMessage = existing.errorMessage?.takeIf { it.isNotBlank() } ?: errTrack.errorMessage
                    )
                } else {
                    errTrack
                }
                st.copy(subtitleTracks = boundedMapPut(st.subtitleTracks, key, merged, 24))
            }
        } finally {
            val isStillOwner = synchronized(subtitleJobsLock) {
                if (jobRef != null && subtitleJobs[key] === jobRef) {
                    subtitleJobs.remove(key)
                    subtitleJobUrls.remove(key)
                    true
                } else {
                    false
                }
            }
            if (isStillOwner) {
                _uiState.update { st ->
                    val cur = st.subtitleTracks[key]
                    if (cur != null && cur.isGenerating) {
                        st.copy(
                            subtitleTracks = boundedMapPut(
                                st.subtitleTracks,
                                key,
                                cur.copy(isGenerating = false, isPartial = cur.cues.isNotEmpty()),
                                24
                            )
                        )
                    } else {
                        st
                    }
                }
            }
        }
    }
    jobRef = job
    synchronized(subtitleJobsLock) {
        subtitleJobs[key] = job
        subtitleJobUrls[key] = cleanUrl
    }
    job.start()
}

/**
 * Instant, zero-AI-cost background prefetch that checks durable local storage
 * (`filesDir/aura_subtitles` and offline episode folders) BEFORE playback URLs finish loading
 * or before the user swipes to the next video in the feed.
 */
internal fun AuraViewModel.prefetchSubtitleFromLocalOrCloudImpl(
    videoId: Int,
    epNum: Int
) {
    val appCtx = repository.appContext ?: return
    if (videoId < 1 || epNum !in 1..5000) return
    val state = _uiState.value
    if (!state.ccEnabled) return
    val key = VoiceSubtitleEngine.cacheKey(videoId, epNum)
    val existing = state.subtitleTracks[key]
    if (existing != null && existing.cues.isNotEmpty() && !existing.isPartial) return
    val memTrack = VoiceSubtitleEngine.loadCachedSubtitlesFromMemory(videoId, epNum)
    val offlineDirForMem = resolveOfflineEpisodeDir(videoId, epNum)
    if (memTrack != null) {
        _uiState.update { st ->
            st.copy(subtitleTracks = boundedMapPut(st.subtitleTracks, key, memTrack, 24))
        }
        val needsCuratedUpgrade = VoiceSubtitleEngine.testChunkTranscriberOverride == null &&
            CloudSubtitleRepository.shouldUpgradeLocalToCuratedR2(appCtx, videoId, epNum, offlineDirForMem) &&
            !state.offlineOnlyMode &&
            repository.isNetworkAvailable()
        if (!needsCuratedUpgrade) return
    }
    if (!prefetchingSubtitleKeys.add(key)) return
    viewModelScope.launch(Dispatchers.IO) {
        try {
            VoiceSubtitleEngine.migrateLegacyOnlineCacheIfNeeded(appCtx)
            val offlineDir = resolveOfflineEpisodeDir(videoId, epNum)
            val localTrack = VoiceSubtitleEngine.loadCachedSubtitles(
                context = appCtx,
                videoId = videoId,
                epNum = epNum,
                offlineEpisodeDir = offlineDir
            )
            if (localTrack != null && localTrack.cues.isNotEmpty()) {
                _uiState.update { st ->
                    st.copy(subtitleTracks = boundedMapPut(st.subtitleTracks, key, localTrack, 24))
                }
                if (VoiceSubtitleEngine.testChunkTranscriberOverride == null &&
                    CloudSubtitleRepository.shouldUpgradeLocalToCuratedR2(appCtx, videoId, epNum, offlineDir) &&
                    !_uiState.value.offlineOnlyMode &&
                    repository.isNetworkAvailable()
                ) {
                    val upgraded = CloudSubtitleRepository.tryDownloadIfPersonal(
                        context = appCtx,
                        videoId = videoId,
                        epNum = epNum,
                        offlineEpisodeDir = offlineDir
                    )
                    if (upgraded != null && upgraded.cues.isNotEmpty()) {
                        VoiceSubtitleEngine.putMemoryCache(key, upgraded)
                        if (offlineDir != null && upgraded.isFromOfflineBundle) {
                            markOfflineEpisodeHasSubtitlesImpl(videoId, epNum)
                        }
                        _uiState.update { st ->
                            st.copy(subtitleTracks = boundedMapPut(st.subtitleTracks, key, upgraded, 24))
                        }
                        return@launch
                    }
                }
                if (VoiceSubtitleEngine.testChunkTranscriberOverride == null && !_uiState.value.offlineOnlyMode) {
                    CloudSubtitleRepository.tryBackupExistingLocalIfPersonalAsync(
                        context = appCtx,
                        videoId = videoId,
                        epNum = epNum,
                        detectedLanguage = localTrack.detectedLanguage,
                        cues = localTrack.cues
                    )
                }
            } else if (CloudSubtitleRepository.isCloudCcEnabledForCurrentEdition() &&
                !_uiState.value.offlineOnlyMode &&
                repository.isNetworkAvailable() &&
                VoiceSubtitleEngine.testChunkTranscriberOverride == null
            ) {
                val cloudTrack = CloudSubtitleRepository.tryDownloadIfPersonal(
                    context = appCtx,
                    videoId = videoId,
                    epNum = epNum,
                    offlineEpisodeDir = offlineDir
                )
                if (cloudTrack != null && cloudTrack.cues.isNotEmpty()) {
                    VoiceSubtitleEngine.putMemoryCache(key, cloudTrack)
                    if (offlineDir != null && cloudTrack.isFromOfflineBundle) {
                        markOfflineEpisodeHasSubtitlesImpl(videoId, epNum)
                    }
                    _uiState.update { st ->
                        st.copy(subtitleTracks = boundedMapPut(st.subtitleTracks, key, cloudTrack, 24))
                    }
                }
            }
        } catch (ce: CancellationException) {
            throw ce
        } catch (_: Throwable) {
        } finally {
            prefetchingSubtitleKeys.remove(key)
        }
    }
}

/**
 * Quietly pre-generates English AI CC for the upcoming episode (epNum + 1, or the next Home feed
 * drama in 1-EP mode / on the final episode) after a fast 2-second settle delay and saves it to
 * durable local storage so rapid feed swipes never waste AI quota while normal watching gets
 * instant 0ms captions.
 */
internal fun AuraViewModel.scheduleNextEpisodeSubtitlePreGenerationImpl(
    videoId: Int,
    currentEpNum: Int
) {
    val appCtx = repository.appContext ?: return
    val state = _uiState.value
    if (!state.ccEnabled || !state.nextEpisodePreload || state.offlineOnlyMode) return

    val knownTotalEps = maxOf(
        state.knownVideos[videoId]?.episodeCount ?: 0,
        state.detailCache[videoId]?.episodeCount ?: 0
    )
    val sameDramaNextEp = currentEpNum + 1
    val canAdvanceSameDrama = !state.stopAfterOneEp && (knownTotalEps == 0 || sameDramaNextEp <= knownTotalEps)
    val (targetVideoId, targetEpNum) = if (canAdvanceSameDrama) {
        videoId to sameDramaNextEp
    } else {
        val homeIdx = state.homeCatalog.indexOfFirst { it.id == videoId }
        val nextDrama = if (homeIdx >= 0) state.homeCatalog.getOrNull(homeIdx + 1) else null
        if (nextDrama != null) {
            nextDrama.id to getActiveEpisode(nextDrama.id)
        } else {
            return
        }
    }

    val nextKey = VoiceSubtitleEngine.cacheKey(targetVideoId, targetEpNum)
    val existingNext = state.subtitleTracks[nextKey]
    if (existingNext != null && existingNext.cues.isNotEmpty() && !existingNext.isPartial) return
    if (VoiceSubtitleEngine.loadCachedSubtitlesFromMemory(targetVideoId, targetEpNum) != null) return

    nextEpisodeCcPreGenJob?.cancel()
    nextEpisodeCcPreGenJob = viewModelScope.launch(Dispatchers.IO) {
        try {
            // Short 2s settle window so fast swipes cancel cleanly while normal viewing starts immediately
            delay(2_000L)
            val liveState = _uiState.value
            if (!liveState.ccEnabled || !liveState.nextEpisodePreload || liveState.offlineOnlyMode) return@launch
            if (!repository.isNetworkAvailable()) return@launch
            val nextOfflineDir = resolveOfflineEpisodeDir(targetVideoId, targetEpNum)
            val alreadyCached = VoiceSubtitleEngine.loadCachedSubtitles(
                context = appCtx,
                videoId = targetVideoId,
                epNum = targetEpNum,
                offlineEpisodeDir = nextOfflineDir
            )
            if (alreadyCached != null && alreadyCached.cues.isNotEmpty()) {
                if (VoiceSubtitleEngine.testChunkTranscriberOverride == null && !_uiState.value.offlineOnlyMode) {
                    CloudSubtitleRepository.tryBackupExistingLocalIfPersonalAsync(
                        context = appCtx,
                        videoId = targetVideoId,
                        epNum = targetEpNum,
                        detectedLanguage = alreadyCached.detectedLanguage,
                        cues = alreadyCached.cues
                    )
                }
                _uiState.update { st ->
                    st.copy(subtitleTracks = boundedMapPut(st.subtitleTracks, nextKey, alreadyCached, 24))
                }
                return@launch
            }
            if (BuiltInSubtitleDetector.getCachedVerdict(appCtx, targetVideoId, targetEpNum) == true &&
                (!CloudSubtitleRepository.isCloudCcEnabledForCurrentEdition() ||
                    CloudSubtitleRepository.isEpisodeListedInManifest(targetVideoId, targetEpNum) == false)
            ) {
                val builtInNext = EpisodeSubtitleTrack(
                    videoId = targetVideoId,
                    epNum = targetEpNum,
                    detectedLanguage = "English (On-video)",
                    isGenerating = false,
                    isPartial = false,
                    sourceLabel = "On-video English CC",
                    hasBuiltInEnglishCc = true
                )
                _uiState.update { st ->
                    st.copy(subtitleTracks = boundedMapPut(st.subtitleTracks, nextKey, builtInNext, 24))
                }
                return@launch
            }
            if (GeminiApiKeyPool.currentIsPublicEdition() &&
                VoiceSubtitleEngine.testChunkTranscriberOverride == null &&
                !GeminiApiKeyPool.hasVerifiedLiveKeys()
            ) {
                return@launch
            }

            val allowAiPreGen = liveState.aiCcEnabled &&
                (!GeminiApiKeyPool.currentIsPublicEdition() || GeminiApiKeyPool.hasVerifiedLiveKeys())
            if (!allowAiPreGen) {
                if (!CloudSubtitleRepository.isCloudCcEnabledForCurrentEdition() ||
                    CloudSubtitleRepository.isEpisodeListedInManifest(targetVideoId, targetEpNum) == false
                ) {
                    return@launch
                }
                if (VoiceSubtitleEngine.testChunkTranscriberOverride == null) {
                    val cloudTrack = CloudSubtitleRepository.tryDownloadIfPersonal(
                        context = appCtx,
                        videoId = targetVideoId,
                        epNum = targetEpNum,
                        offlineEpisodeDir = nextOfflineDir
                    )
                    if (cloudTrack != null && cloudTrack.cues.isNotEmpty()) {
                        VoiceSubtitleEngine.putMemoryCache(nextKey, cloudTrack)
                        if (nextOfflineDir != null && cloudTrack.isFromOfflineBundle) {
                            markOfflineEpisodeHasSubtitlesImpl(targetVideoId, targetEpNum)
                        }
                        _uiState.update { st ->
                            st.copy(subtitleTracks = boundedMapPut(st.subtitleTracks, nextKey, cloudTrack, 24))
                        }
                    }
                }
                return@launch
            }

            // Resolve upcoming episode media URL from offline store, colon-keyed cache, or upstream API
            val offlineUrl = liveState.offlineEpisodes
                .firstOrNull { it.videoId == targetVideoId && it.epNum == targetEpNum }
                ?.videoUrl
                ?.takeIf { it.isNotBlank() }
            val playCacheKey = "${targetVideoId}:$targetEpNum"
            val playInfo = liveState.playInfoCache[playCacheKey]
                ?: runSuspendCatching { api.fetchPlayInfo(targetVideoId, targetEpNum, forceRefresh = false) }.getOrNull()?.also { fetched ->
                    _uiState.update { st ->
                        st.copy(
                            playInfoCache = boundedMapPut(
                                st.playInfoCache,
                                playCacheKey,
                                fetched,
                                DeviceMemoryProfile.current().maxVideoCacheEntries
                            )
                        )
                    }
                }
            val nextUrl = offlineUrl
                ?: playInfo?.videoUrlHevc?.takeIf { it.isNotBlank() && liveState.preferHevc }
                ?: playInfo?.videoUrl?.takeIf { it.isNotBlank() }
                ?: playInfo?.fallbackVideoUrl?.takeIf { it.isNotBlank() }
                ?: return@launch

            val nextTrack = VoiceSubtitleEngine.generateEpisodeSubtitles(
                context = appCtx,
                videoId = targetVideoId,
                epNum = targetEpNum,
                mediaUrl = nextUrl,
                headers = playInfo?.headers.orEmpty(),
                offlineEpisodeDir = nextOfflineDir,
                forceRegenerate = false,
                allowAiGeneration = true
            )
            if (nextTrack.hasBuiltInEnglishCc && nextTrack.cues.isEmpty()) {
                _uiState.update { st ->
                    st.copy(subtitleTracks = boundedMapPut(st.subtitleTracks, nextKey, nextTrack, 24))
                }
            } else if (nextTrack.cues.isNotEmpty()) {
                _uiState.update { st ->
                    st.copy(subtitleTracks = boundedMapPut(st.subtitleTracks, nextKey, nextTrack, 24))
                }
                if (nextOfflineDir != null &&
                    VoiceSubtitleEngine.offlineSubtitleFile(nextOfflineDir).let { it.exists() && it.length() > 12L }
                ) {
                    markOfflineEpisodeHasSubtitlesImpl(targetVideoId, targetEpNum)
                }
            }
        } catch (ce: CancellationException) {
            throw ce
        } catch (_: Throwable) {
        }
    }
}

internal fun AuraViewModel.markOfflineEpisodeHasSubtitlesImpl(videoId: Int, epNum: Int) {
    var updatedFlag = false
    _uiState.update { st ->
        updatedFlag = false
        val nextOffline = st.offlineEpisodes.map { ep ->
            if (ep.videoId == videoId && ep.epNum == epNum && !ep.hasOfflineSubtitles) {
                updatedFlag = true
                ep.copy(hasOfflineSubtitles = true)
            } else {
                ep
            }
        }
        if (updatedFlag) st.copy(offlineEpisodes = nextOffline) else st
    }
    if (updatedFlag) saveLocalOnly()
}

internal fun AuraViewModel.generateOfflineSubtitlesForEpisodeImpl(episode: OfflineEpisode) {
    val appCtx = repository.appContext ?: return
    viewModelScope.launch(Dispatchers.IO) {
        val offlineDir = resolveOfflineEpisodeDir(episode.videoId, episode.epNum, episode.videoUrl)
        if (offlineDir == null) {
            showToast("Offline video folder not found for EP ${episode.epNum}")
            return@launch
        }
        val existingOfflineFile = VoiceSubtitleEngine.offlineSubtitleFile(offlineDir)
        if (existingOfflineFile.exists() && existingOfflineFile.length() > 12L) {
            markOfflineEpisodeHasSubtitlesImpl(episode.videoId, episode.epNum)
            showToast("Offline English CC already saved for EP ${episode.epNum}")
            return@launch
        }
        val copiedOnline = VoiceSubtitleEngine.copyCachedSubtitleToOfflineDir(
            context = appCtx,
            videoId = episode.videoId,
            epNum = episode.epNum,
            offlineEpisodeDir = offlineDir
        )
        if (copiedOnline) {
            markOfflineEpisodeHasSubtitlesImpl(episode.videoId, episode.epNum)
            VoiceSubtitleEngine.loadCachedSubtitles(appCtx, episode.videoId, episode.epNum, offlineDir)?.let { loaded ->
                val key = VoiceSubtitleEngine.cacheKey(episode.videoId, episode.epNum)
                _uiState.update { st ->
                    st.copy(subtitleTracks = boundedMapPut(st.subtitleTracks, key, loaded, 24))
                }
            }
            showToast("Saved offline English CC for EP ${episode.epNum}")
            return@launch
        }
        if (_uiState.value.offlineOnlyMode) {
            showToast("Offline-Only Mode is active · Turn it off to generate new CC")
            return@launch
        }
        if (!repository.isNetworkAvailable()) {
            showToast("Connect to internet to generate offline CC")
            return@launch
        }
        showToast("Generating offline English CC for EP ${episode.epNum}...")
        ensureEpisodeSubtitles(
            videoId = episode.videoId,
            epNum = episode.epNum,
            mediaUrl = episode.videoUrl,
            forceRegenerate = false
        )
    }
}

internal fun AuraViewModel.generateMissingOfflineSubtitlesForSeriesImpl(videoId: Int) {
    val appCtx = repository.appContext ?: return
    val missingEps = _uiState.value.offlineEpisodes
        .filter { it.videoId == videoId && !it.hasOfflineSubtitles }
        .sortedBy { it.epNum }
    if (missingEps.isEmpty()) {
        showToast("All downloaded episodes already have offline English CC")
        return
    }
    batchOfflineCcJob?.cancel()
    val batchJob = viewModelScope.launch(Dispatchers.IO, start = CoroutineStart.LAZY) {
        val selfBatchJob = currentCoroutineContext()[Job]
        try {
        if (!_uiState.value.offlineOnlyMode &&
            repository.isNetworkAvailable() &&
            CloudSubtitleRepository.isCloudCcEnabledForCurrentEdition() &&
            VoiceSubtitleEngine.testChunkTranscriberOverride == null
        ) {
            runSuspendCatching { CloudSubtitleRepository.ensureManifestLoaded(appCtx) }
            runSuspendCatching {
                CloudSubtitleRepository.prefetchSeriesIfPersonal(appCtx, videoId) { vid, ep ->
                    missingEps.firstOrNull { it.videoId == vid && it.epNum == ep }
                        ?.let { resolveOfflineEpisodeDir(vid, ep, it.videoUrl) }
                }
            }
        }
        var copiedFromCache = 0
        val needGeneration = mutableListOf<Pair<OfflineEpisode, File>>()
        for (ep in missingEps) {
            currentCoroutineContext().ensureActive()
            val dir = resolveOfflineEpisodeDir(ep.videoId, ep.epNum, ep.videoUrl) ?: continue
            val existingOffline = VoiceSubtitleEngine.offlineSubtitleFile(dir)
            if (existingOffline.exists() && existingOffline.length() > 12L) {
                markOfflineEpisodeHasSubtitlesImpl(ep.videoId, ep.epNum)
                copiedFromCache++
            } else if (VoiceSubtitleEngine.copyCachedSubtitleToOfflineDir(appCtx, ep.videoId, ep.epNum, dir)) {
                markOfflineEpisodeHasSubtitlesImpl(ep.videoId, ep.epNum)
                copiedFromCache++
            } else {
                needGeneration.add(ep to dir)
            }
        }

        if (needGeneration.isEmpty()) {
            computeAndPublishCacheBreakdown(appCtx)
            showToast("Saved offline English CC for $copiedFromCache ${if (copiedFromCache == 1) "episode" else "episodes"}")
            return@launch
        }

        if (_uiState.value.offlineOnlyMode) {
            computeAndPublishCacheBreakdown(appCtx)
            val msg = if (copiedFromCache > 0) {
                "Saved $copiedFromCache cached CC · Turn off Offline-Only Mode to generate remaining ${needGeneration.size}"
            } else {
                "Offline-Only Mode is active · Turn it off to generate new CC"
            }
            showToast(msg)
            return@launch
        }

        if (!repository.isNetworkAvailable()) {
            val msg = if (copiedFromCache > 0) {
                "Saved $copiedFromCache cached CC · Connect to internet for remaining ${needGeneration.size}"
            } else {
                "Connect to internet to generate offline CC"
            }
            showToast(msg)
            return@launch
        }

        val remainingToGenerate = needGeneration.toList()

        if (!_uiState.value.aiCcEnabled) {
            computeAndPublishCacheBreakdown(appCtx)
            val msg = if (copiedFromCache > 0) {
                "Saved $copiedFromCache curated CC · Turn Live AI ON to generate remaining ${remainingToGenerate.size}"
            } else {
                "Live AI CC is off · Turn Live AI ON to generate missing CC"
            }
            showToast(msg)
            return@launch
        }

        if (GeminiApiKeyPool.currentIsPublicEdition() &&
            VoiceSubtitleEngine.testChunkTranscriberOverride == null &&
            !GeminiApiKeyPool.hasVerifiedLiveKeys()
        ) {
            computeAndPublishCacheBreakdown(appCtx)
            val msg = if (copiedFromCache > 0) {
                "Saved $copiedFromCache cached CC · Add a Gemini or Groq key for remaining ${remainingToGenerate.size}"
            } else {
                "Public Edition needs a live verified Gemini or Groq API key"
            }
            showToast(msg)
            return@launch
        }

        showToast("Generating offline English CC for ${remainingToGenerate.size} ${if (remainingToGenerate.size == 1) "episode" else "episodes"}...")
        var generatedCount = 0
        for ((ep, dir) in remainingToGenerate) {
            currentCoroutineContext().ensureActive()
            if (!_uiState.value.aiCcEnabled) break
            val stillSaved = _uiState.value.offlineEpisodes.any { it.videoId == ep.videoId && it.epNum == ep.epNum }
            if (!stillSaved || !dir.isDirectory) continue
            val key = VoiceSubtitleEngine.cacheKey(ep.videoId, ep.epNum)
            try {
                val track = VoiceSubtitleEngine.generateEpisodeSubtitles(
                    context = appCtx,
                    videoId = ep.videoId,
                    epNum = ep.epNum,
                    mediaUrl = ep.videoUrl,
                    offlineEpisodeDir = dir,
                    forceRegenerate = false,
                    allowAiGeneration = true
                ) { progressTrack ->
                    _uiState.update { st ->
                        st.copy(subtitleTracks = boundedMapPut(st.subtitleTracks, key, progressTrack, 24))
                    }
                }
                if (track.cues.isNotEmpty() &&
                    VoiceSubtitleEngine.offlineSubtitleFile(dir).let { it.exists() && it.length() > 12L }
                ) {
                    markOfflineEpisodeHasSubtitlesImpl(ep.videoId, ep.epNum)
                    generatedCount++
                }
            } catch (ce: CancellationException) {
                throw ce
            } catch (_: Throwable) {
            } finally {
                _uiState.update { st ->
                    val cur = st.subtitleTracks[key]
                    if (cur != null && cur.isGenerating) {
                        st.copy(
                            subtitleTracks = boundedMapPut(
                                st.subtitleTracks,
                                key,
                                cur.copy(isGenerating = false, isPartial = cur.cues.isNotEmpty()),
                                24
                            )
                        )
                    } else st
                }
            }
        }
        computeAndPublishCacheBreakdown(appCtx)
        val totalSaved = copiedFromCache + generatedCount
        if (totalSaved > 0) {
            showToast("Saved offline English CC for $totalSaved ${if (totalSaved == 1) "episode" else "episodes"}")
        } else {
            showToast("Could not generate offline CC right now")
        }
        } finally {
            if (batchOfflineCcJob === selfBatchJob) {
                batchOfflineCcJob = null
            }
        }
    }
    batchOfflineCcJob = batchJob
    batchJob.start()
}

internal fun AuraViewModel.onBuiltInEnglishCcDetectedImpl(videoId: Int, epNum: Int) {
    val appCtx = repository.appContext ?: return
    if (BuiltInSubtitleDetector.isForceOverridden(appCtx, videoId, epNum)) return
    BuiltInSubtitleDetector.markVerdict(appCtx, videoId, epNum, hasBuiltInCc = true)
    val key = VoiceSubtitleEngine.cacheKey(videoId, epNum)
    val runningJob = synchronized(subtitleJobsLock) {
        subtitleJobUrls.remove(key)
        subtitleJobs.remove(key)
    }
    runningJob?.cancel(CancellationException("Built-in English CC detected on video"))
    VoiceSubtitleEngine.cancelInFlightGeneration(videoId, epNum, "Built-in English CC detected on video")
    val builtInTrack = EpisodeSubtitleTrack(
        videoId = videoId,
        epNum = epNum,
        detectedLanguage = "English (On-video)",
        isGenerating = false,
        isPartial = false,
        sourceLabel = "On-video English CC",
        hasBuiltInEnglishCc = true
    )
    var transitionedToBuiltIn = false
    _uiState.update { st ->
        val existing = st.subtitleTracks[key]
        when {
            existing != null && existing.cues.isNotEmpty() && !existing.isGenerating -> st
            existing != null && existing.hasBuiltInEnglishCc && existing.cues.isEmpty() && !existing.isGenerating -> st
            else -> {
                transitionedToBuiltIn = true
                st.copy(subtitleTracks = boundedMapPut(st.subtitleTracks, key, builtInTrack, 24))
            }
        }
    }
    if (transitionedToBuiltIn) {
        showToast("English CC detected on video")
    }
}

internal fun AuraViewModel.importSubtitleFileImpl(videoId: Int, epNum: Int, uri: Uri) {
    val appCtx = repository.appContext ?: return
    if (videoId <= 0 || epNum <= 0) return
    val key = VoiceSubtitleEngine.cacheKey(videoId, epNum)
    viewModelScope.launch(Dispatchers.IO) {
        val rawText = runCatching {
            appCtx.contentResolver.openInputStream(uri)?.use { stream ->
                val maxBytes = VoiceSubtitleEngine.MAX_IMPORTED_SUBTITLE_CHARS
                val buf = ByteArray(maxBytes + 1)
                var total = 0
                while (total < buf.size) {
                    val read = stream.read(buf, total, buf.size - total)
                    if (read <= 0) break
                    total += read
                }
                if (total <= 0 || total > maxBytes) null
                else VoiceSubtitleEngine.decodeSubtitleBytes(buf.copyOf(total), maxBytes)
            }
        }.getOrNull()

        if (rawText.isNullOrBlank()) {
            withContext(Dispatchers.Main) {
                showToast("Could not read subtitle file (max 512 KB)")
            }
            return@launch
        }
        val (lang, cues) = VoiceSubtitleEngine.parseImportedSubtitleText(rawText)
        if (cues.isEmpty()) {
            withContext(Dispatchers.Main) {
                showToast("No valid .vtt or .srt cues found")
            }
            return@launch
        }

        val offlineEp = _uiState.value.offlineEpisodes
            .firstOrNull { it.videoId == videoId && it.epNum == epNum }
        val offlineDir = offlineEp?.let { resolveOfflineEpisodeDir(videoId, epNum, it.videoUrl) }

        synchronized(subtitleJobsLock) {
            subtitleJobUrls.remove(key)
            subtitleJobs.remove(key)
        }?.cancel(CancellationException("Replaced by manual subtitle import"))

        val importedTrack = VoiceSubtitleEngine.cacheImportedSubtitles(
            context = appCtx,
            videoId = videoId,
            epNum = epNum,
            detectedLanguage = lang,
            cues = cues,
            offlineEpisodeDir = offlineDir
        )
        if (importedTrack == null) {
            withContext(Dispatchers.Main) {
                showToast("Failed to save imported subtitle")
            }
            return@launch
        }

        if (offlineDir != null && importedTrack.isFromOfflineBundle) {
            markOfflineEpisodeHasSubtitlesImpl(videoId, epNum)
        }
        _uiState.update { st ->
            st.copy(
                ccEnabled = true,
                subtitleTracks = boundedMapPut(st.subtitleTracks, key, importedTrack, 24),
                subtitleOffsetMsByKey = st.subtitleOffsetMsByKey - key
            )
        }
        OfflineMediaPipeline.setAiCcGenerationAllowed(_uiState.value.ccEnabled && _uiState.value.aiCcEnabled)
        computeAndPublishCacheBreakdown(appCtx)
        saveLocalOnly()
        schedulePersonalAutoBackupImpl(delayMs = 2_000L)
        withContext(Dispatchers.Main) {
            val cueWord = if (cues.size == 1) "cue" else "cues"
            showToast("Imported ${cues.size} $cueWord")
        }
    }
}

internal fun AuraViewModel.setSubtitleTimingOffsetImpl(
    videoId: Int,
    epNum: Int,
    offsetMs: Long,
    persist: Boolean = true
) {
    if (videoId <= 0 || epNum <= 0) return
    val key = VoiceSubtitleEngine.cacheKey(videoId, epNum)
    val clamped = VoiceSubtitleEngine.clampSubtitleOffsetMs(offsetMs)
    _uiState.update { st ->
        val nextOffsets = if (clamped == 0L) {
            st.subtitleOffsetMsByKey - key
        } else {
            boundedMapPut(st.subtitleOffsetMsByKey, key, clamped, 24)
        }
        st.copy(subtitleOffsetMsByKey = nextOffsets)
    }
    if (persist) {
        saveLocalOnly()
    }
}

internal fun AuraViewModel.saveEditedSubtitlesImpl(
    videoId: Int,
    epNum: Int,
    editedTextsByIndex: Map<Int, String>,
    offsetMs: Long,
    onSaved: (() -> Unit)? = null
) {
    val appCtx = repository.appContext ?: return
    if (videoId <= 0 || epNum <= 0) return
    val key = VoiceSubtitleEngine.cacheKey(videoId, epNum)
    viewModelScope.launch(Dispatchers.IO) {
        val snap = _uiState.value
        val offlineDir = resolveOfflineEpisodeDir(videoId, epNum)
        val payload = VoiceSubtitleEngine.resolveEpisodeSubtitlePayload(
            context = appCtx,
            videoId = videoId,
            epNum = epNum,
            inMemoryTrack = snap.subtitleTracks[key],
            offlineEpisodeDir = offlineDir
        )
        if (payload == null || payload.second.isEmpty()) {
            withContext(Dispatchers.Main) {
                showToast("No subtitle cues available to edit")
            }
            return@launch
        }
        val (lang, rawCues) = payload
        val editedCues = VoiceSubtitleEngine.applyCueEditsAndOffset(
            cues = rawCues,
            editedTextsByIndex = editedTextsByIndex,
            offsetMs = VoiceSubtitleEngine.clampSubtitleOffsetMs(offsetMs)
        )
        if (editedCues.isEmpty()) {
            withContext(Dispatchers.Main) {
                showToast("At least one valid subtitle cue is required")
            }
            return@launch
        }
        val savedTrack = VoiceSubtitleEngine.saveEditedEpisodeSubtitles(
            context = appCtx,
            videoId = videoId,
            epNum = epNum,
            detectedLanguage = lang,
            cues = editedCues,
            offlineEpisodeDir = offlineDir
        )
        if (savedTrack == null) {
            withContext(Dispatchers.Main) {
                showToast("Could not save subtitle edits")
            }
            return@launch
        }
        if (offlineDir != null && savedTrack.isFromOfflineBundle) {
            markOfflineEpisodeHasSubtitlesImpl(videoId, epNum)
        }
        _uiState.update { st ->
            st.copy(
                ccEnabled = true,
                subtitleTracks = boundedMapPut(st.subtitleTracks, key, savedTrack, 24),
                subtitleOffsetMsByKey = st.subtitleOffsetMsByKey - key
            )
        }
        OfflineMediaPipeline.setAiCcGenerationAllowed(_uiState.value.ccEnabled && _uiState.value.aiCcEnabled)
        computeAndPublishCacheBreakdown(appCtx)
        saveLocalOnly()
        schedulePersonalAutoBackupImpl(delayMs = 1_500L)
        withContext(Dispatchers.Main) {
            val shiftLabel = when {
                offsetMs > 0L -> " · +${offsetMs}ms"
                offsetMs < 0L -> " · ${offsetMs}ms"
                else -> ""
            }
            showToast("Saved ${editedCues.size} cues$shiftLabel")
            onSaved?.invoke()
        }
    }
}

internal fun AuraViewModel.exportSubtitleFileImpl(
    videoId: Int,
    epNum: Int,
    uri: Uri,
    format: VoiceSubtitleEngine.SubtitleExportFormat = VoiceSubtitleEngine.SubtitleExportFormat.VTT
) {
    val appCtx = repository.appContext ?: return
    if (videoId <= 0 || epNum <= 0) return
    val key = VoiceSubtitleEngine.cacheKey(videoId, epNum)
    viewModelScope.launch(Dispatchers.IO) {
        val snap = _uiState.value
        val offlineEp = snap.offlineEpisodes.firstOrNull { it.videoId == videoId && it.epNum == epNum }
        val offlineDir = offlineEp?.let { resolveOfflineEpisodeDir(videoId, epNum, it.videoUrl) }
        val offsetMs = snap.subtitleOffsetMsByKey[key] ?: 0L
        val exportedCues = VoiceSubtitleEngine.writeEpisodeSubtitleToUri(
            context = appCtx,
            videoId = videoId,
            epNum = epNum,
            inMemoryTrack = snap.subtitleTracks[key],
            offlineEpisodeDir = offlineDir,
            uri = uri,
            format = format,
            offsetMs = offsetMs
        )
        withContext(Dispatchers.Main) {
            val ext = ".${format.extension}"
            when {
                exportedCues > 0 -> showToast("Exported $exportedCues ${if (exportedCues == 1) "cue" else "cues"} ($ext)")
                exportedCues == 0 -> showToast("Generate or import CC first before exporting")
                else -> showToast("Could not write subtitle file")
            }
        }
    }
}

internal fun AuraViewModel.shareEpisodeSubtitleImpl(
    context: Context,
    videoId: Int,
    epNum: Int,
    format: VoiceSubtitleEngine.SubtitleExportFormat = VoiceSubtitleEngine.SubtitleExportFormat.ZIP
) {
    val appCtx = repository.appContext ?: context.applicationContext
    if (videoId <= 0 || epNum <= 0) return
    val key = VoiceSubtitleEngine.cacheKey(videoId, epNum)
    viewModelScope.launch(Dispatchers.IO) {
        val snap = _uiState.value
        val offlineEp = snap.offlineEpisodes.firstOrNull { it.videoId == videoId && it.epNum == epNum }
        val offlineDir = offlineEp?.let { resolveOfflineEpisodeDir(videoId, epNum, it.videoUrl) }
        val offsetMs = snap.subtitleOffsetMsByKey[key] ?: 0L
        val prepared = VoiceSubtitleEngine.prepareShareableEpisodeSubtitleFile(
            context = appCtx,
            videoId = videoId,
            epNum = epNum,
            inMemoryTrack = snap.subtitleTracks[key],
            offlineEpisodeDir = offlineDir,
            format = format,
            offsetMs = offsetMs
        )
        if (prepared == null) {
            withContext(Dispatchers.Main) {
                showToast("Generate or import CC first before sharing")
            }
            return@launch
        }
        val (shareFile, _) = prepared
        withContext(Dispatchers.Main) {
            val title = "Share EP $epNum CC (${format.extension})"
            com.aurastream.app.ui.components.ExternalKeySetupTracker.prepareForExternalLaunch(context)
            val launched = PersonalCcBackupManager.shareFileWithTarget(
                context = context,
                file = shareFile,
                mimeType = format.mimeType,
                title = title,
                target = BackupShareTarget.ANY,
                subject = "AuraStream Episode $videoId EP $epNum Subtitles"
            )
            if (!launched) {
                com.aurastream.app.ui.components.ExternalKeySetupTracker.consumeIfActive()
                showToast("No share target available on this device")
            }
        }
    }
}

internal fun AuraViewModel.saveAndShareEditedSubtitlesImpl(
    context: Context,
    videoId: Int,
    epNum: Int,
    editedTextsByIndex: Map<Int, String>,
    offsetMs: Long,
    format: VoiceSubtitleEngine.SubtitleExportFormat = VoiceSubtitleEngine.SubtitleExportFormat.ZIP
) {
    val appCtx = repository.appContext ?: context.applicationContext
    if (videoId <= 0 || epNum <= 0) return
    val key = VoiceSubtitleEngine.cacheKey(videoId, epNum)
    viewModelScope.launch(Dispatchers.IO) {
        val snap = _uiState.value
        val offlineDir = resolveOfflineEpisodeDir(videoId, epNum)
        val clampedOffsetMs = VoiceSubtitleEngine.clampSubtitleOffsetMs(offsetMs)
        val trackToShare: EpisodeSubtitleTrack? = if (editedTextsByIndex.isNotEmpty() || clampedOffsetMs != 0L) {
            val payload = VoiceSubtitleEngine.resolveEpisodeSubtitlePayload(
                context = appCtx,
                videoId = videoId,
                epNum = epNum,
                inMemoryTrack = snap.subtitleTracks[key],
                offlineEpisodeDir = offlineDir
            )
            if (payload != null && payload.second.isNotEmpty()) {
                val (lang, rawCues) = payload
                val editedCues = VoiceSubtitleEngine.applyCueEditsAndOffset(
                    cues = rawCues,
                    editedTextsByIndex = editedTextsByIndex,
                    offsetMs = clampedOffsetMs
                )
                if (editedCues.isNotEmpty()) {
                    VoiceSubtitleEngine.saveEditedEpisodeSubtitles(
                        context = appCtx,
                        videoId = videoId,
                        epNum = epNum,
                        detectedLanguage = lang,
                        cues = editedCues,
                        offlineEpisodeDir = offlineDir
                    )?.also { savedTrack ->
                        if (offlineDir != null && savedTrack.isFromOfflineBundle) {
                            markOfflineEpisodeHasSubtitlesImpl(videoId, epNum)
                        }
                        _uiState.update { st ->
                            st.copy(
                                ccEnabled = true,
                                subtitleTracks = boundedMapPut(st.subtitleTracks, key, savedTrack, 24),
                                subtitleOffsetMsByKey = st.subtitleOffsetMsByKey - key
                            )
                        }
                        OfflineMediaPipeline.setAiCcGenerationAllowed(_uiState.value.ccEnabled && _uiState.value.aiCcEnabled)
                        computeAndPublishCacheBreakdown(appCtx)
                        saveLocalOnly()
                        schedulePersonalAutoBackupImpl(delayMs = 1_500L)
                    }
                } else {
                    snap.subtitleTracks[key]
                }
            } else {
                snap.subtitleTracks[key]
            }
        } else {
            snap.subtitleTracks[key]
        }
        val effectiveOffsetMs = if (trackToShare != snap.subtitleTracks[key]) {
            0L
        } else {
            _uiState.value.subtitleOffsetMsByKey[key] ?: 0L
        }
        val prepared = VoiceSubtitleEngine.prepareShareableEpisodeSubtitleFile(
            context = appCtx,
            videoId = videoId,
            epNum = epNum,
            inMemoryTrack = trackToShare,
            offlineEpisodeDir = offlineDir,
            format = format,
            offsetMs = effectiveOffsetMs
        )
        if (prepared == null) {
            withContext(Dispatchers.Main) {
                showToast("Generate or import CC first before sharing")
            }
            return@launch
        }
        val (shareFile, _) = prepared
        withContext(Dispatchers.Main) {
            val title = "Share EP $epNum CC (${format.extension})"
            com.aurastream.app.ui.components.ExternalKeySetupTracker.prepareForExternalLaunch(context)
            val launched = PersonalCcBackupManager.shareFileWithTarget(
                context = context,
                file = shareFile,
                mimeType = format.mimeType,
                title = title,
                target = BackupShareTarget.ANY,
                subject = "AuraStream Episode $videoId EP $epNum Subtitles"
            )
            if (!launched) {
                com.aurastream.app.ui.components.ExternalKeySetupTracker.consumeIfActive()
                showToast("No share target available on this device")
            }
        }
    }
}

private fun AuraViewModel.mergePortableLibraryIntoState(
    restoredLib: com.aurastream.app.data.DecodedUserLibrary
): Boolean {
    val localSnap = buildLocalDecodedLibrarySnapshotImpl()
    val localForMerge = if (localSnap.likes.isEmpty() &&
        localSnap.favs.isEmpty() &&
        localSnap.watchLater.isEmpty() &&
        localSnap.follows.isEmpty() &&
        localSnap.history.isEmpty() &&
        localSnap.collections.isEmpty() &&
        localSnap.reminders.isEmpty()
    ) {
        localSnap.copy(libraryUpdatedAtMs = 0L)
    } else {
        // Additive restore when merging a portable ZIP backup so user favorites & history never disappear
        val mergedHistory = (localSnap.history + restoredLib.history)
            .sortedByDescending { it.at }
            .distinctBy { it.id }
            .take(80)
        val mergedReminders = (localSnap.reminders + restoredLib.reminders)
            .distinctBy { it.videoId }
            .take(80)
        val mergedCols = (localSnap.collections + restoredLib.collections)
            .groupBy { it.id }
            .values
            .map { group ->
                val base = group.first()
                if (group.size == 1) base
                else base.copy(videoIds = group.flatMap { it.videoIds }.distinct())
            }
            .take(40)
        val combined = com.aurastream.app.data.DecodedUserLibrary(
            likes = localSnap.likes + restoredLib.likes,
            favs = localSnap.favs + restoredLib.favs,
            watchLater = localSnap.watchLater + restoredLib.watchLater,
            follows = localSnap.follows + restoredLib.follows,
            history = mergedHistory,
            reminders = mergedReminders,
            collections = mergedCols,
            libraryUpdatedAtMs = maxOf(
                localSnap.libraryUpdatedAtMs,
                restoredLib.libraryUpdatedAtMs,
                System.currentTimeMillis()
            )
        )
        if (combined == localSnap) return false
        _uiState.update { st ->
            st.copy(
                likes = combined.likes,
                favs = combined.favs,
                watchLater = combined.watchLater,
                follows = combined.follows,
                history = combined.history,
                episodeReminders = sortEpisodeReminders(combined.reminders),
                customCollections = combined.collections,
                libraryUpdatedAtMs = combined.libraryUpdatedAtMs
            )
        }
        return true
    }
    val (merged, _) = CloudUserSyncRepository.mergeLibrarySnapshots(local = localForMerge, cloud = restoredLib)
    if (merged == localSnap) return false
    _uiState.update { st ->
        st.copy(
            likes = merged.likes,
            favs = merged.favs,
            watchLater = merged.watchLater,
            follows = merged.follows,
            history = merged.history,
            episodeReminders = sortEpisodeReminders(merged.reminders),
            customCollections = merged.collections,
            libraryUpdatedAtMs = merged.libraryUpdatedAtMs
        )
    }
    return true
}

internal fun AuraViewModel.schedulePersonalAutoBackupImpl(delayMs: Long = 2_500L) {
    val appCtx = repository.appContext ?: return
    personalBackupRefreshJob?.cancel()
    personalBackupRefreshJob = viewModelScope.launch(Dispatchers.IO) {
        try {
            if (delayMs > 0L) delay(delayMs)
            val snap = _uiState.value
            val offlineDirs = snap.offlineEpisodes.mapNotNull { ep ->
                resolveOfflineEpisodeDir(ep.videoId, ep.epNum, ep.videoUrl)?.let { dir ->
                    Triple(ep.videoId, ep.epNum, dir)
                }
            }
            val updatedSnap = PersonalCcBackupManager.refreshAutoBackupPack(
                context = appCtx,
                offlineEpisodeDirs = offlineDirs,
                inMemoryTracks = snap.subtitleTracks.values,
                librarySnapshot = buildLocalDecodedLibrarySnapshotImpl(),
                accountKey = repository.activeAccountKey
            )
            _uiState.update { it.copy(personalBackupSnapshot = updatedSnap) }
        } catch (ce: CancellationException) {
            throw ce
        } catch (_: Throwable) {
        }
    }
}

internal fun AuraViewModel.refreshPersonalBackupNowImpl(showSuccessToast: Boolean = true) {
    val appCtx = repository.appContext ?: return
    if (_uiState.value.isTransferringCcPack) return
    _uiState.update { it.copy(isTransferringCcPack = true) }
    viewModelScope.launch(Dispatchers.IO) {
        try {
            val snap = _uiState.value
            val offlineDirs = snap.offlineEpisodes.mapNotNull { ep ->
                resolveOfflineEpisodeDir(ep.videoId, ep.epNum, ep.videoUrl)?.let { dir ->
                    Triple(ep.videoId, ep.epNum, dir)
                }
            }
            val updatedSnap = PersonalCcBackupManager.refreshAutoBackupPack(
                context = appCtx,
                offlineEpisodeDirs = offlineDirs,
                inMemoryTracks = snap.subtitleTracks.values,
                librarySnapshot = buildLocalDecodedLibrarySnapshotImpl(),
                accountKey = repository.activeAccountKey
            )
            _uiState.update { it.copy(personalBackupSnapshot = updatedSnap) }
            if (showSuccessToast) {
                withContext(Dispatchers.Main) {
                    val kb = (updatedSnap.totalBytes / 1024L).coerceAtLeast(1L)
                    showToast(
                        "Backed up ${updatedSnap.episodeCount} CC + ${updatedSnap.favCount} favs (${kb} KB)"
                    )
                }
            }
        } finally {
            _uiState.update { it.copy(isTransferringCcPack = false) }
        }
    }
}

internal fun AuraViewModel.sharePersonalCcPackImpl(
    context: Context,
    target: BackupShareTarget
) {
    val appCtx = repository.appContext ?: context.applicationContext
    if (_uiState.value.isTransferringCcPack) return
    _uiState.update { it.copy(isTransferringCcPack = true) }
    viewModelScope.launch(Dispatchers.IO) {
        try {
            val snap = _uiState.value
            val offlineDirs = snap.offlineEpisodes.mapNotNull { ep ->
                resolveOfflineEpisodeDir(ep.videoId, ep.epNum, ep.videoUrl)?.let { dir ->
                    Triple(ep.videoId, ep.epNum, dir)
                }
            }
            val updatedSnap = PersonalCcBackupManager.refreshAutoBackupPack(
                context = appCtx,
                offlineEpisodeDirs = offlineDirs,
                inMemoryTracks = snap.subtitleTracks.values,
                librarySnapshot = buildLocalDecodedLibrarySnapshotImpl(),
                accountKey = repository.activeAccountKey
            )
            _uiState.update { it.copy(personalBackupSnapshot = updatedSnap) }
            val zipFile = PersonalCcBackupManager.autoBackupZipFile(appCtx, repository.activeAccountKey)
            withContext(Dispatchers.Main) {
                if (!updatedSnap.hasBackupZip || !zipFile.isFile) {
                    showToast("No saved CCs or library items to back up yet")
                } else {
                    val chooserTitle = when (target) {
                        BackupShareTarget.GOOGLE_DRIVE -> "Back up aurastream-cc-pack.zip to Google Drive"
                        BackupShareTarget.TELEGRAM -> "Send aurastream-cc-pack.zip to Telegram"
                        BackupShareTarget.ANY -> "Share aurastream-cc-pack.zip"
                    }
                    val shareBrand = if (com.aurastream.app.data.AuraSecurityGuard.isPublicRestrictedUi) "AuraStream" else "AuraStream Personal"
                    com.aurastream.app.ui.components.ExternalKeySetupTracker.prepareForExternalLaunch(context)
                    val launched = PersonalCcBackupManager.shareFileWithTarget(
                        context = context,
                        file = zipFile,
                        mimeType = "application/zip",
                        title = chooserTitle,
                        target = target,
                        subject = "$shareBrand CC & Library Backup (${updatedSnap.episodeCount} CCs, ${updatedSnap.favCount} favs)"
                    )
                    if (!launched) {
                        com.aurastream.app.ui.components.ExternalKeySetupTracker.consumeIfActive()
                        showToast("Could not open ${target.label} share sheet")
                    }
                }
            }
        } finally {
            _uiState.update { it.copy(isTransferringCcPack = false) }
        }
    }
}

internal fun AuraViewModel.scheduleR2FullPackSyncImpl(initialDelayMs: Long = 3_500L) {
    val appCtx = repository.appContext ?: return
    if (!CloudSubtitleRepository.isCloudCcEnabledForCurrentEdition()) return
    if (_uiState.value.offlineOnlyMode || !repository.isNetworkAvailable()) return
    r2PackSyncJob?.cancel()
    r2PackSyncJob = viewModelScope.launch(Dispatchers.IO) {
        try {
            if (initialDelayMs > 0L) delay(initialDelayMs)
            val live = _uiState.value
            if (!live.autoSyncR2CcPack || live.offlineOnlyMode || !repository.isNetworkAvailable()) return@launch
            runR2PackSyncInternal(appCtx, forceSync = false, showResultToast = false)
        } catch (ce: CancellationException) {
            throw ce
        } catch (_: Throwable) {
        }
    }
}

internal fun AuraViewModel.syncAllR2SubtitlesNowImpl(forceSync: Boolean = true) {
    val appCtx = repository.appContext ?: return
    if (!CloudSubtitleRepository.isCloudCcEnabledForCurrentEdition()) {
        showToast("Full R2 CC sync is exclusive to Personal Edition")
        return
    }
    if (_uiState.value.offlineOnlyMode) {
        showToast("Disable Offline-Only Mode to sync R2 CC library")
        return
    }
    if (!repository.isNetworkAvailable()) {
        showToast("Connect to internet to sync R2 CC library")
        return
    }
    if (_uiState.value.r2PackSyncState.isSyncing) return
    r2PackSyncJob?.cancel()
    r2PackSyncJob = viewModelScope.launch(Dispatchers.IO) {
        runR2PackSyncInternal(appCtx, forceSync = forceSync, showResultToast = true)
    }
}

private suspend fun AuraViewModel.runR2PackSyncInternal(
    appCtx: Context,
    forceSync: Boolean,
    showResultToast: Boolean
) {
    _uiState.update { st ->
        st.copy(r2PackSyncState = st.r2PackSyncState.copy(isSyncing = true, progressPercent = 2))
    }
    try {
        val prevCount = _uiState.value.r2PackSyncState.syncedEpisodes
        val status = CloudSubtitleRepository.syncFullR2CcPackIfPersonal(
            context = appCtx,
            forceSync = forceSync,
            onProgress = { pct, _, _ ->
                _uiState.update { st ->
                    if (st.r2PackSyncState.progressPercent == pct) st
                    else st.copy(r2PackSyncState = st.r2PackSyncState.copy(isSyncing = true, progressPercent = pct))
                }
            }
        )
        _uiState.update { st ->
            val cleanedTracks = if (status.errorMessage == null && status.syncedEpisodes > prevCount) {
                st.subtitleTracks.filterValues { tr ->
                    tr.sourceLabel != "Curated CC" && !(tr.cues.isEmpty() && tr.sourceLabel == "Curated CC Only")
                }
            } else {
                st.subtitleTracks
            }
            st.copy(
                subtitleTracks = cleanedTracks,
                r2PackSyncState = R2PackSyncState(
                    syncedEpisodes = status.syncedEpisodes,
                    totalR2Episodes = status.totalR2Episodes,
                    totalR2Series = status.totalR2Series,
                    packBytes = status.packBytes,
                    isSyncing = false,
                    progressPercent = if (status.upToDate) 100 else 0,
                    lastSyncedAtMs = status.lastSyncedAtMs,
                    updatedAtTag = status.updatedAtTag
                )
            )
        }
        if (status.errorMessage != null) {
            if (showResultToast) {
                withContext(Dispatchers.Main) {
                    showToast(status.errorMessage)
                }
            }
        } else {
            // Hydrate offline bundles that gained CCs from the newly synced curated pack
            val offlineWithoutCc = _uiState.value.offlineEpisodes.filter { !it.hasOfflineSubtitles }
            var copiedOffline = 0
            for (ep in offlineWithoutCc) {
                val dir = resolveOfflineEpisodeDir(ep.videoId, ep.epNum, ep.videoUrl) ?: continue
                if (VoiceSubtitleEngine.copyCachedSubtitleToOfflineDir(appCtx, ep.videoId, ep.epNum, dir)) {
                    markOfflineEpisodeHasSubtitlesImpl(ep.videoId, ep.epNum)
                    copiedOffline++
                }
            }
            if (showResultToast || status.syncedEpisodes > prevCount || copiedOffline > 0) {
                computeAndPublishCacheBreakdown(appCtx)
            }
            if (showResultToast) {
                withContext(Dispatchers.Main) {
                    val mb = String.format(java.util.Locale.US, "%.1f MB", status.packBytes / (1024.0 * 1024.0))
                    showToast("R2 CC library synced: ${status.syncedEpisodes} eps ($mb)")
                }
            }
        }
    } finally {
        _uiState.update { st ->
            if (st.r2PackSyncState.isSyncing) {
                st.copy(r2PackSyncState = st.r2PackSyncState.copy(isSyncing = false))
            } else st
        }
    }
}

internal fun AuraViewModel.schedulePersonalLibraryCcPreSyncImpl(
    initialDelayMs: Long = 5_000L,
    maxSeries: Int = 8
) {
    val appCtx = repository.appContext ?: return
    if (!CloudSubtitleRepository.isCloudCcEnabledForCurrentEdition()) return
    if (_uiState.value.offlineOnlyMode || !repository.isNetworkAvailable()) return
    personalLibraryCcSyncJob?.cancel()
    personalLibraryCcSyncJob = viewModelScope.launch(Dispatchers.IO) {
        try {
            if (initialDelayMs > 0L) delay(initialDelayMs)
            prefetchPersonalLibrarySubtitlesSuspendImpl(appCtx, maxSeries = maxSeries)
        } catch (ce: CancellationException) {
            throw ce
        } catch (_: Throwable) {
        }
    }
}

private suspend fun AuraViewModel.prefetchPersonalLibrarySubtitlesSuspendImpl(
    appCtx: Context,
    maxSeries: Int = 12
): Int {
    if (!CloudSubtitleRepository.isCloudCcEnabledForCurrentEdition()) return 0
    val snap = _uiState.value
    if (snap.offlineOnlyMode || !repository.isNetworkAvailable()) return 0
    val candidateSeriesIds = buildList {
        snap.history.forEach { add(it.id) }
        snap.favs.forEach { add(it) }
        snap.watchLater.forEach { add(it) }
        snap.offlineEpisodes.forEach { add(it.videoId) }
        snap.customCollections.forEach { col -> addAll(col.videoIds) }
    }.filter { it > 0 }.distinct().take(maxSeries)
    if (candidateSeriesIds.isEmpty()) return 0

    var hydratedTotal = 0
    for (vid in candidateSeriesIds) {
        currentCoroutineContext().ensureActive()
        if (_uiState.value.offlineOnlyMode || !repository.isNetworkAvailable()) break
        val offlineDirsByEp = _uiState.value.offlineEpisodes
            .filter { it.videoId == vid }
            .mapNotNull { ep -> resolveOfflineEpisodeDir(vid, ep.epNum, ep.videoUrl)?.let { ep.epNum to it } }
            .toMap()
        hydratedTotal += runCatching {
            CloudSubtitleRepository.prefetchSeriesIfPersonal(appCtx, vid) { _, ep ->
                offlineDirsByEp[ep]
            }
        }.getOrDefault(0)
        delay(120L)
    }
    if (hydratedTotal > 0) {
        computeAndPublishCacheBreakdown(appCtx)
        schedulePersonalAutoBackupImpl(delayMs = 2_000L)
    }
    return hydratedTotal
}

internal fun AuraViewModel.oneTapRestorePersonalLibraryImpl(onNeedZipPicker: () -> Unit = {}) {
    val appCtx = repository.appContext ?: return
    if (_uiState.value.isRestoringPersonalLibrary || _uiState.value.isTransferringCcPack) return
    _uiState.update { it.copy(isRestoringPersonalLibrary = true) }
    viewModelScope.launch(Dispatchers.IO) {
        try {
            val localRestore = PersonalCcBackupManager.restoreFromLocalBackupSources(appCtx, repository.activeAccountKey)
            var libraryChanged = localRestore.restoredLibrary?.let { mergePortableLibraryIntoState(it) } == true
            val offlineEps = _uiState.value.offlineEpisodes
            var syncedOffline = 0
            for (ep in offlineEps) {
                if ((ep.videoId to ep.epNum) in localRestore.importedKeys) {
                    val dir = resolveOfflineEpisodeDir(ep.videoId, ep.epNum, ep.videoUrl) ?: continue
                    if (VoiceSubtitleEngine.copyCachedSubtitleToOfflineDir(appCtx, ep.videoId, ep.epNum, dir)) {
                        markOfflineEpisodeHasSubtitlesImpl(ep.videoId, ep.epNum)
                        syncedOffline++
                    }
                }
            }
            val cloudRestored = if (!_uiState.value.offlineOnlyMode && repository.isNetworkAvailable()) {
                prefetchPersonalLibrarySubtitlesSuspendImpl(appCtx, maxSeries = 24)
            } else 0
            val restoredStateKeys = localRestore.importedKeys
                .map { (vid, ep) -> VoiceSubtitleEngine.cacheKey(vid, ep) }
                .toSet()
            val refreshedTracks = localRestore.importedKeys.isNotEmpty() || cloudRestored > 0
            if (refreshedTracks) {
                _uiState.update { st ->
                    val updatedTracks = st.subtitleTracks.toMutableMap()
                    val keysToRefresh = st.subtitleTracks.keys.toList()
                    for (trackKey in keysToRefresh) {
                        val parts = trackKey.split(':', limit = 2)
                        val vid = parts.getOrNull(0)?.toIntOrNull() ?: continue
                        val ep = parts.getOrNull(1)?.toIntOrNull() ?: continue
                        if ((vid to ep) in localRestore.importedKeys || cloudRestored > 0) {
                            val offDir = offlineEps.firstOrNull { it.videoId == vid && it.epNum == ep }
                                ?.let { resolveOfflineEpisodeDir(vid, ep, it.videoUrl) }
                            VoiceSubtitleEngine.loadCachedSubtitles(appCtx, vid, ep, offDir)?.let { refreshed ->
                                updatedTracks[trackKey] = refreshed
                            }
                        }
                    }
                    st.copy(
                        ccEnabled = true,
                        subtitleTracks = updatedTracks,
                        subtitleOffsetMsByKey = st.subtitleOffsetMsByKey - restoredStateKeys
                    )
                }
            }
            if (libraryChanged || refreshedTracks) {
                saveLocalOnly()
            }
            if (libraryChanged) {
                scheduleCloudLibrarySyncImpl(delayMs = 800L)
            }
            val totalRestored = localRestore.importedCcCount + cloudRestored
            if (totalRestored > 0 || libraryChanged) {
                computeAndPublishCacheBreakdown(appCtx)
                refreshPersonalBackupNowImpl(showSuccessToast = false)
                withContext(Dispatchers.Main) {
                    val parts = buildList {
                        if (totalRestored > 0) add("$totalRestored CC")
                        if (libraryChanged) add("favorites & history")
                        if (syncedOffline > 0) add("$syncedOffline offline")
                    }
                    showToast("Restored ${parts.joinToString(" · ")}")
                }
            } else {
                withContext(Dispatchers.Main) {
                    showToast("Select your aurastream-cc-pack.zip from Drive, Telegram, or Downloads")
                    onNeedZipPicker()
                }
            }
        } finally {
            _uiState.update { it.copy(isRestoringPersonalLibrary = false) }
        }
    }
}

internal fun AuraViewModel.exportSubtitleFileImpl(
    videoId: Int,
    epNum: Int,
    uri: Uri,
    asSrt: Boolean = false
) = exportSubtitleFileImpl(
    videoId = videoId,
    epNum = epNum,
    uri = uri,
    format = if (asSrt) VoiceSubtitleEngine.SubtitleExportFormat.SRT else VoiceSubtitleEngine.SubtitleExportFormat.VTT
)

internal fun AuraViewModel.importSubtitlePackImpl(uri: Uri) {
    val appCtx = repository.appContext ?: return
    if (_uiState.value.isTransferringCcPack) return
    _uiState.update { it.copy(isTransferringCcPack = true) }
    viewModelScope.launch(Dispatchers.IO) {
        try {
            val isZipMagic = runCatching {
                appCtx.contentResolver.openInputStream(uri)?.use { stream ->
                    val hdr = ByteArray(4)
                    val read = stream.read(hdr)
                    read >= 2 && hdr[0] == 0x50.toByte() && hdr[1] == 0x4B.toByte()
                } ?: false
            }.getOrDefault(false)
            if (!isZipMagic) {
                withContext(Dispatchers.Main) {
                    showToast("Choose a .zip CC pack here, or use Import CC inside a video")
                }
                return@launch
            }
            val result = VoiceSubtitleEngine.importSubtitlePackFromUri(appCtx, uri)
            val portableLibJson = runCatching {
                appCtx.contentResolver.openInputStream(uri)?.use { stream ->
                    VoiceSubtitleEngine.readLibraryBackupJsonFromZipInputStream(stream)
                }
            }.getOrNull()
            val mergedPortableLib = portableLibJson
                ?.let { PersonalCcBackupManager.decodeLibraryBackupJson(it) }
                ?.let { mergePortableLibraryIntoState(it) } == true
            if (result.importedCount <= 0 && !mergedPortableLib) {
                withContext(Dispatchers.Main) {
                    showToast("No valid .vtt or .srt subtitles found in ZIP pack")
                }
                return@launch
            }
            val importedSet = result.importedKeys.toHashSet()
            val offlineEps = _uiState.value.offlineEpisodes
            var syncedOfflineCount = 0
            for (ep in offlineEps) {
                if ((ep.videoId to ep.epNum) in importedSet) {
                    val dir = resolveOfflineEpisodeDir(ep.videoId, ep.epNum, ep.videoUrl) ?: continue
                    if (VoiceSubtitleEngine.copyCachedSubtitleToOfflineDir(appCtx, ep.videoId, ep.epNum, dir)) {
                        markOfflineEpisodeHasSubtitlesImpl(ep.videoId, ep.epNum)
                        syncedOfflineCount++
                    }
                }
            }
            val importedCacheKeys = result.importedKeys
                .map { (vid, ep) -> VoiceSubtitleEngine.cacheKey(vid, ep) }
                .toSet()
            _uiState.update { st ->
                val updatedTracks = st.subtitleTracks.toMutableMap()
                for ((vid, ep) in result.importedKeys) {
                    val trackKey = VoiceSubtitleEngine.cacheKey(vid, ep)
                    if (updatedTracks.containsKey(trackKey)) {
                        val offDir = offlineEps.firstOrNull { it.videoId == vid && it.epNum == ep }
                            ?.let { resolveOfflineEpisodeDir(vid, ep, it.videoUrl) }
                        VoiceSubtitleEngine.loadCachedSubtitles(appCtx, vid, ep, offDir)?.let { refreshed ->
                            updatedTracks[trackKey] = refreshed
                        }
                    }
                }
                st.copy(
                    ccEnabled = true,
                    subtitleTracks = updatedTracks,
                    subtitleOffsetMsByKey = st.subtitleOffsetMsByKey - importedCacheKeys
                )
            }
            computeAndPublishCacheBreakdown(appCtx)
            saveLocalOnly()
            if (mergedPortableLib) {
                scheduleCloudLibrarySyncImpl(delayMs = 800L)
            }
            schedulePersonalAutoBackupImpl(delayMs = 2_000L)
            withContext(Dispatchers.Main) {
                val subWord = if (result.importedCount == 1) "subtitle" else "subtitles"
                val extra = buildList {
                    if (syncedOfflineCount > 0) add("$syncedOfflineCount offline synced")
                    if (mergedPortableLib) add("favorites & history restored")
                }.joinToString(" · ")
                val suffix = if (extra.isNotEmpty()) " · $extra" else ""
                val msg = if (result.importedCount > 0) {
                    "Imported ${result.importedCount} $subWord$suffix"
                } else {
                    "Restored favorites & history"
                }
                showToast(msg)
            }
        } finally {
            _uiState.update { it.copy(isTransferringCcPack = false) }
        }
    }
}

internal fun AuraViewModel.exportSubtitlePackImpl(uri: Uri) {
    val appCtx = repository.appContext ?: return
    if (_uiState.value.isTransferringCcPack) return
    _uiState.update { it.copy(isTransferringCcPack = true) }
    viewModelScope.launch(Dispatchers.IO) {
        try {
            val snap = _uiState.value
            val offlineDirs = snap.offlineEpisodes.mapNotNull { ep ->
                resolveOfflineEpisodeDir(ep.videoId, ep.epNum, ep.videoUrl)?.let { dir ->
                    Triple(ep.videoId, ep.epNum, dir)
                }
            }
            val extraEntries = mapOf(
                VoiceSubtitleEngine.LIBRARY_BACKUP_ENTRY_NAME to
                    PersonalCcBackupManager.encodeLibraryBackupJson(buildLocalDecodedLibrarySnapshotImpl())
            )
            val result = VoiceSubtitleEngine.exportSubtitlePackToUri(
                context = appCtx,
                uri = uri,
                offlineEpisodeDirs = offlineDirs,
                inMemoryTracks = snap.subtitleTracks.values,
                extraEntries = extraEntries
            )
            withContext(Dispatchers.Main) {
                when {
                    result.totalBytes < 0L -> showToast("Could not save CC pack file")
                    result.exportedCount == 0 -> showToast("No saved subtitles found to export yet")
                    else -> {
                        val epWord = if (result.exportedCount == 1) "episode" else "episodes"
                        val kb = (result.totalBytes / 1024L).coerceAtLeast(1L)
                        val sizeLabel = if (kb >= 1024L) {
                            String.format(java.util.Locale.US, "%.1f MB", result.totalBytes.toDouble() / (1024.0 * 1024.0))
                        } else {
                            "${kb} KB"
                        }
                        showToast("Exported ${result.exportedCount} $epWord ($sizeLabel)")
                    }
                }
            }
        } finally {
            _uiState.update { it.copy(isTransferringCcPack = false) }
        }
    }
}
