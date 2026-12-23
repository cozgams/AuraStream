package com.aurastream.app.ui

import androidx.lifecycle.viewModelScope
import com.aurastream.app.data.ApiKeyHealthStatus
import com.aurastream.app.data.ApiKeyRoutingMode
import com.aurastream.app.data.AuthMode
import com.aurastream.app.data.CloudSubtitleRepository
import com.aurastream.app.data.DeviceMemoryProfile
import com.aurastream.app.data.EpisodePrebufferManager
import com.aurastream.app.data.EpisodeSubtitleTrack
import com.aurastream.app.data.GeminiApiKeyPool
import com.aurastream.app.data.OfflineEpisode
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
    previewHeaders: Map<String, String> = emptyMap()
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
                previewHeaders = previewHeaders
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
    val uid = activeFirebaseUid?.takeIf { authMode == AuthMode.GOOGLE && it.isNotBlank() }
    val repo = cloudSyncRepo
    if (uid != null && repo != null) {
        viewModelScope.launch {
            repo.deleteSyncedApiKey(uid, keyId)
        }
    }
    enforcePublicMandatoryApiKeyGateIfNeeded("No live API key remaining. Add a live Gemini or Groq key to continue.")
    showToast("API key removed")
}

internal fun AuraViewModel.setGeminiApiKeyEnabledImpl(keyId: String, enabled: Boolean) {
    val ctx = repository.appContext ?: return
    GeminiApiKeyPool.setKeyEnabled(ctx, keyId, enabled)
    if (enabled) {
        clearErrorOnlySubtitleTracks()
    } else {
        enforcePublicMandatoryApiKeyGateIfNeeded("At least one live API key must remain active on AuraStream Public.")
    }
    syncAllLocalKeysToCloudIfSignedIn()
}

internal fun AuraViewModel.setApiKeyRoutingModeImpl(mode: ApiKeyRoutingMode) {
    val ctx = repository.appContext ?: return
    GeminiApiKeyPool.setRoutingMode(ctx, mode)
    scheduleCloudSettingsSync()
    showToast("AI routing set to ${mode.label}")
}

internal fun AuraViewModel.testGeminiApiKeyImpl(keyId: String) {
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
    clearErrorOnlySubtitleTracks()
    showToast("Cleared API key cooldowns")
}

internal fun AuraViewModel.removeInvalidGeminiApiKeysImpl() {
    val ctx = repository.appContext ?: return
    val beforeIds = GeminiApiKeyPool.stateFlow.value.keys.map { it.id }.toSet()
    val removed = GeminiApiKeyPool.removeInvalidKeys(ctx)
    if (removed > 0) {
        val afterIds = GeminiApiKeyPool.stateFlow.value.keys.map { it.id }.toSet()
        val deletedIds = beforeIds - afterIds
        val uid = activeFirebaseUid?.takeIf { authMode == AuthMode.GOOGLE && it.isNotBlank() }
        val repo = cloudSyncRepo
        if (uid != null && repo != null && deletedIds.isNotEmpty()) {
            viewModelScope.launch {
                deletedIds.forEach { repo.deleteSyncedApiKey(uid, it) }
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
        syncAllLocalKeysToCloudIfSignedIn()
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
    if (!rawUrl.isNullOrBlank() && rawUrl.startsWith("file://")) {
        val fromFile = File(rawUrl.removePrefix("file://")).parentFile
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
        if (existingState != null && existingState.isPartial && !existingState.isGenerating &&
            existingState.missingChunkIndices.isNotEmpty()
        ) {
            // Automatically resume ONLY the missing chunks using the saved checkpoint rather than
            // permanently leaving half the episode without captions.
            effectiveRetryMissingOnly = true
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
            scheduleNextEpisodeSubtitlePreGenerationImpl(videoId, epNum)
            return
        }
    }

    val activeJob = subtitleJobs[key]
    val activeUrl = subtitleJobUrls[key]
    if (!forceRegenerate && activeJob != null && activeJob.isActive && activeUrl == cleanUrl) return
    if (activeJob != null && activeJob.isActive) {
        activeJob.cancel()
    }
    if (forceRegenerate && !effectiveRetryMissingOnly) {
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
                    _uiState.update { st ->
                        st.copy(subtitleTracks = boundedMapPut(st.subtitleTracks, key, cachedTrack, 24))
                    }
                    syncTrackToFirebaseSilentlyIfNeeded(appCtx, videoId, epNum, cachedTrack)
                    scheduleNextEpisodeSubtitlePreGenerationImpl(videoId, epNum)
                    return@launch
                }
            }
            if (!repository.isNetworkAvailable()) {
                val offlineErr = EpisodeSubtitleTrack(
                    videoId = videoId,
                    epNum = epNum,
                    isGenerating = false,
                    errorMessage = "Connect to internet to generate English CC for this episode."
                )
                _uiState.update { st ->
                    st.copy(subtitleTracks = boundedMapPut(st.subtitleTracks, key, offlineErr, 24))
                }
                return@launch
            }
            // Check Tier 2 Shared Cloud Subtitle Cache BEFORE requiring a Public Edition API key
            // so signed-in users get instant free captions whenever any user already generated them.
            if (!forceRegenerate && !effectiveRetryMissingOnly) {
                val cloudTrack = VoiceSubtitleEngine.tryRestoreFromCloudCache(
                    context = appCtx,
                    videoId = videoId,
                    epNum = epNum,
                    offlineEpisodeDir = offlineDir
                )
                if (cloudTrack != null) {
                    if (offlineDir != null && cloudTrack.isFromOfflineBundle) {
                        markOfflineEpisodeHasSubtitlesImpl(videoId, epNum)
                    }
                    _uiState.update { st ->
                        st.copy(subtitleTracks = boundedMapPut(st.subtitleTracks, key, cloudTrack, 24))
                    }
                    scheduleNextEpisodeSubtitlePreGenerationImpl(videoId, epNum)
                    return@launch
                }
            }
            if (GeminiApiKeyPool.currentIsPublicEdition() && VoiceSubtitleEngine.testChunkTranscriberOverride == null) {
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
                        errorMessage = "Public Edition needs a live verified Gemini or Groq API key. Open Guide or AI API Keys."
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
                retryMissingOnly = effectiveRetryMissingOnly
            ) { progressTrack ->
                _uiState.update { st ->
                    st.copy(subtitleTracks = boundedMapPut(st.subtitleTracks, key, progressTrack, 24))
                }
            }
            if (offlineDir != null &&
                resultTrack.cues.isNotEmpty() &&
                VoiceSubtitleEngine.offlineSubtitleFile(offlineDir).let { it.exists() && it.length() > 12L }
            ) {
                markOfflineEpisodeHasSubtitlesImpl(videoId, epNum)
            }
            if (resultTrack.cues.isNotEmpty() && !resultTrack.isPartial) {
                scheduleNextEpisodeSubtitlePreGenerationImpl(videoId, epNum)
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
                    existing.copy(isGenerating = false, isPartial = true)
                } else {
                    errTrack
                }
                st.copy(subtitleTracks = boundedMapPut(st.subtitleTracks, key, merged, 24))
            }
        } finally {
            val isStillOwner = jobRef != null && subtitleJobs[key] === jobRef
            if (isStillOwner) {
                subtitleJobs.remove(key)
                subtitleJobUrls.remove(key)
                _uiState.update { st ->
                    val cur = st.subtitleTracks[key]
                    if (cur != null && cur.isGenerating) {
                        st.copy(
                            subtitleTracks = boundedMapPut(
                                st.subtitleTracks,
                                key,
                                cur.copy(isGenerating = false, isPartial = true),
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
    subtitleJobs[key] = job
    subtitleJobUrls[key] = cleanUrl
    job.start()
}

/**
 * Instant, zero-AI-cost background prefetch that checks durable local storage and Firebase
 * Firestore (`/shared_subtitles/{videoId}_{epNum}_en`) BEFORE playback URLs finish loading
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
    if (memTrack != null) {
        _uiState.update { st ->
            st.copy(subtitleTracks = boundedMapPut(st.subtitleTracks, key, memTrack, 24))
        }
        syncTrackToFirebaseSilentlyIfNeeded(appCtx, videoId, epNum, memTrack)
        return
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
                syncTrackToFirebaseSilentlyIfNeeded(appCtx, videoId, epNum, localTrack)
                return@launch
            }
            if (!repository.isNetworkAvailable()) return@launch
            val cloudTrack = VoiceSubtitleEngine.tryRestoreFromCloudCache(
                context = appCtx,
                videoId = videoId,
                epNum = epNum,
                offlineEpisodeDir = offlineDir
            )
            if (cloudTrack != null && cloudTrack.cues.isNotEmpty()) {
                if (offlineDir != null && cloudTrack.isFromOfflineBundle) {
                    markOfflineEpisodeHasSubtitlesImpl(videoId, epNum)
                }
                _uiState.update { st ->
                    st.copy(subtitleTracks = boundedMapPut(st.subtitleTracks, key, cloudTrack, 24))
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

private fun AuraViewModel.syncTrackToFirebaseSilentlyIfNeeded(
    appCtx: android.content.Context,
    videoId: Int,
    epNum: Int,
    track: EpisodeSubtitleTrack
) {
    if (track.cues.isEmpty() || track.isPartial) return
    if (authMode != AuthMode.GOOGLE || activeFirebaseUid.isNullOrBlank()) return
    if (CloudSubtitleRepository.isConfirmedInCloud(appCtx, videoId, epNum)) return
    if (!repository.isNetworkAvailable()) return
    val cuesSnapshot = track.cues.toList()
    val detectedLang = track.detectedLanguage
    viewModelScope.launch(Dispatchers.IO) {
        runCatching {
            CloudSubtitleRepository.uploadSharedSubtitleDetailed(
                context = appCtx,
                videoId = videoId,
                epNum = epNum,
                detectedLanguage = detectedLang,
                cues = cuesSnapshot
            )
        }
    }
}

/**
 * Quietly pre-fetches from Firebase or pre-generates English AI CC for the upcoming episode
 * (epNum + 1, or the next Home feed drama in 1-EP mode / on the final episode) after a fast
 * 2-second settle delay so rapid feed swipes never waste AI quota while normal watching gets
 * instant 0ms captions and automatically populates Firebase Firestore in the background.
 */
internal fun AuraViewModel.scheduleNextEpisodeSubtitlePreGenerationImpl(
    videoId: Int,
    currentEpNum: Int
) {
    val appCtx = repository.appContext ?: return
    val state = _uiState.value
    if (!state.ccEnabled || !state.nextEpisodePreload) return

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
            if (!liveState.ccEnabled || !liveState.nextEpisodePreload) return@launch
            if (!repository.isNetworkAvailable()) return@launch
            val nextOfflineDir = resolveOfflineEpisodeDir(targetVideoId, targetEpNum)
            val alreadyCached = VoiceSubtitleEngine.loadCachedSubtitles(
                context = appCtx,
                videoId = targetVideoId,
                epNum = targetEpNum,
                offlineEpisodeDir = nextOfflineDir
            )
            if (alreadyCached != null && alreadyCached.cues.isNotEmpty()) {
                _uiState.update { st ->
                    st.copy(subtitleTracks = boundedMapPut(st.subtitleTracks, nextKey, alreadyCached, 24))
                }
                syncTrackToFirebaseSilentlyIfNeeded(appCtx, targetVideoId, targetEpNum, alreadyCached)
                return@launch
            }
            val cloudNextTrack = VoiceSubtitleEngine.tryRestoreFromCloudCache(
                context = appCtx,
                videoId = targetVideoId,
                epNum = targetEpNum,
                offlineEpisodeDir = nextOfflineDir
            )
            if (cloudNextTrack != null) {
                _uiState.update { st ->
                    st.copy(subtitleTracks = boundedMapPut(st.subtitleTracks, nextKey, cloudNextTrack, 24))
                }
                if (nextOfflineDir != null && cloudNextTrack.isFromOfflineBundle) {
                    markOfflineEpisodeHasSubtitlesImpl(targetVideoId, targetEpNum)
                }
                return@launch
            }
            if (GeminiApiKeyPool.currentIsPublicEdition() &&
                VoiceSubtitleEngine.testChunkTranscriberOverride == null &&
                !GeminiApiKeyPool.hasVerifiedLiveKeys()
            ) {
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
                forceRegenerate = false
            )
            if (nextTrack.cues.isNotEmpty()) {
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
    batchOfflineCcJob = viewModelScope.launch(Dispatchers.IO) {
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

        if (!repository.isNetworkAvailable()) {
            val msg = if (copiedFromCache > 0) {
                "Saved $copiedFromCache cached CC · Connect to internet for remaining ${needGeneration.size}"
            } else {
                "Connect to internet to generate offline CC"
            }
            showToast(msg)
            return@launch
        }

        // First restore any available tracks from the free shared cloud subtitle archive before requiring an AI key
        val remainingAfterCloud = mutableListOf<Pair<OfflineEpisode, File>>()
        for ((ep, dir) in needGeneration) {
            currentCoroutineContext().ensureActive()
            val cloudTrack = VoiceSubtitleEngine.tryRestoreFromCloudCache(
                context = appCtx,
                videoId = ep.videoId,
                epNum = ep.epNum,
                offlineEpisodeDir = dir
            )
            if (cloudTrack != null && cloudTrack.isFromOfflineBundle) {
                val key = VoiceSubtitleEngine.cacheKey(ep.videoId, ep.epNum)
                _uiState.update { st ->
                    st.copy(subtitleTracks = boundedMapPut(st.subtitleTracks, key, cloudTrack, 24))
                }
                markOfflineEpisodeHasSubtitlesImpl(ep.videoId, ep.epNum)
                copiedFromCache++
            } else {
                remainingAfterCloud.add(ep to dir)
            }
        }
        if (remainingAfterCloud.isEmpty()) {
            computeAndPublishCacheBreakdown(appCtx)
            showToast("Saved offline English CC for $copiedFromCache ${if (copiedFromCache == 1) "episode" else "episodes"}")
            return@launch
        }

        if (GeminiApiKeyPool.currentIsPublicEdition() &&
            VoiceSubtitleEngine.testChunkTranscriberOverride == null &&
            !GeminiApiKeyPool.hasVerifiedLiveKeys()
        ) {
            computeAndPublishCacheBreakdown(appCtx)
            val msg = if (copiedFromCache > 0) {
                "Restored $copiedFromCache cloud CC · Add a Gemini or Groq key for remaining ${remainingAfterCloud.size}"
            } else {
                "Public Edition needs a live verified Gemini or Groq API key"
            }
            showToast(msg)
            return@launch
        }

        showToast("Generating offline English CC for ${remainingAfterCloud.size} ${if (remainingAfterCloud.size == 1) "episode" else "episodes"}...")
        var generatedCount = 0
        for ((ep, dir) in remainingAfterCloud) {
            currentCoroutineContext().ensureActive()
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
                    forceRegenerate = false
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
            }
        }
        computeAndPublishCacheBreakdown(appCtx)
        val totalSaved = copiedFromCache + generatedCount
        if (totalSaved > 0) {
            showToast("Saved offline English CC for $totalSaved ${if (totalSaved == 1) "episode" else "episodes"}")
        } else {
            showToast("Could not generate offline CC right now")
        }
    }
}

/**
 * Quietly uploads previously cached durable local WebVTT files to Firebase Firestore
 * right after Google Sign-In connects so locally generated captions automatically populate
 * the shared cloud archive without blocking startup or requiring any manual tap.
 */
internal fun AuraViewModel.backfillLocalSubtitlesToFirebaseSilentlyImpl(maxCount: Int = 25) {
    val appCtx = repository.appContext ?: return
    if (authMode != AuthMode.GOOGLE || activeFirebaseUid.isNullOrBlank()) return
    if (localCcBackfillJob?.isActive == true) return
    localCcBackfillJob = viewModelScope.launch(Dispatchers.IO) {
        try {
            delay(2_500L)
            if (authMode != AuthMode.GOOGLE || activeFirebaseUid.isNullOrBlank()) return@launch
            if (!repository.isNetworkAvailable()) return@launch
            VoiceSubtitleEngine.migrateLegacyOnlineCacheIfNeeded(appCtx)
            val locals = VoiceSubtitleEngine.listDurableLocalSubtitles(appCtx)
                .asSequence()
                .filter { !CloudSubtitleRepository.isConfirmedInCloud(appCtx, it.videoId, it.epNum) }
                .take(maxCount)
                .toList()
            for (ref in locals) {
                currentCoroutineContext().ensureActive()
                val parsed = runCatching { VoiceSubtitleEngine.parseLocalCachedWebVtt(ref.file.readText(Charsets.UTF_8)) }.getOrNull()
                    ?: continue
                if (parsed.second.isEmpty()) continue
                CloudSubtitleRepository.uploadSharedSubtitleDetailed(
                    context = appCtx,
                    videoId = ref.videoId,
                    epNum = ref.epNum,
                    detectedLanguage = parsed.first,
                    cues = parsed.second
                )
                delay(150L)
            }
        } catch (ce: CancellationException) {
            throw ce
        } catch (_: Throwable) {
        }
    }
}
