package com.aurastream.app.ui

import android.content.Context
import androidx.lifecycle.viewModelScope
import com.aurastream.app.data.AccentColor
import com.aurastream.app.data.ApiKeyHealthStatus
import com.aurastream.app.data.ApiKeyRoutingMode
import com.aurastream.app.data.AuthMode
import com.aurastream.app.data.CcStyle
import com.aurastream.app.data.CcTextSize
import com.aurastream.app.data.CloudSubtitleRepository
import com.aurastream.app.data.CloudUserLibrary
import com.aurastream.app.data.CloudUserSettings
import com.aurastream.app.data.CloudUserSyncRepository
import com.aurastream.app.data.DecodedUserLibrary
import com.aurastream.app.data.DownloadQuality
import com.aurastream.app.data.GeminiApiKeyPool
import com.aurastream.app.data.StreamQualityMode
import com.aurastream.app.data.ThemePreference
import com.aurastream.app.data.VideoScaleMode
import com.aurastream.app.data.VoiceSubtitleEngine
import com.aurastream.app.ui.screens.clampCcBgOpacity
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import com.google.firebase.firestore.FirebaseFirestoreException
import java.util.concurrent.atomic.AtomicBoolean

internal fun AuraViewModel.handleCloudSyncFailureImpl(err: Throwable) {
    val authOrPermFailure = generateSequence(err) { it.cause }.any { cause ->
        when (cause) {
            is FirebaseFirestoreException ->
                cause.code == FirebaseFirestoreException.Code.PERMISSION_DENIED ||
                    cause.code == FirebaseFirestoreException.Code.UNAUTHENTICATED
            is SecurityException -> true
            else -> false
        }
    }
    if (authOrPermFailure) {
        _uiState.update { it.copy(isCloudSyncActive = false) }
    }
}

internal fun AuraViewModel.markOnboardingSeenLocallyImpl(appCtx: Context) {
    onboardingCompletedLocal = true
    runCatching {
        appCtx.applicationContext
            .getSharedPreferences(AuraViewModel.ONBOARDING_PREFS, Context.MODE_PRIVATE)
            .edit()
            .putBoolean(onboardingSeenKey, true)
            .apply()
    }
}

internal fun AuraViewModel.buildCloudSettingsSnapshotImpl(uid: String): CloudUserSettings {
    val st = _uiState.value
    val routing = GeminiApiKeyPool.stateFlow.value.routingMode.name
    val avatarSpec = st.userProfile?.avatar?.trim().orEmpty()
    val cloudAvatar = if (avatarSpec.isEmpty() || avatarSpec.startsWith("preset:", ignoreCase = true)) {
        avatarSpec.lowercase(java.util.Locale.ROOT)
    } else {
        null
    }
    val cloudAvatarColor = st.userProfile?.avatarColor?.trim()?.takeIf { it.matches(Regex("^#[0-9A-Fa-f]{6}$")) }
    val cloudBio = st.userProfile?.desc?.trim()?.take(80)
    val resolvedMemberId = st.userId.ifBlank {
        com.aurastream.app.data.LocalAccountStore.computePublicUserId(
            com.aurastream.app.data.LocalAccountStore.computeGoogleAccountKey(uid)
        )
    }
    return CloudUserSettings(
        uid = uid,
        userId = uid,
        memberId = resolvedMemberId.takeIf { it.isNotBlank() },
        email = accountEmail.orEmpty(),
        displayName = st.userProfile?.nickname.orEmpty().ifBlank { accountDisplayName },
        routingMode = routing,
        ccEnabled = st.ccEnabled,
        aiCcEnabled = st.aiCcEnabled,
        ccTextSize = st.ccTextSize.name,
        ccStyle = st.ccStyle.name,
        ccPosX = (kotlin.math.round(st.ccPosX.toDouble() * 1000.0) / 1000.0).coerceIn(0.0, 1.0),
        ccPosY = (kotlin.math.round(st.ccPosY.toDouble() * 1000.0) / 1000.0).coerceIn(0.0, 1.0),
        ccTextScale = (kotlin.math.round(VoiceSubtitleEngine.clampCcTextScale(st.ccTextScale).toDouble() * 100.0) / 100.0).coerceIn(0.65, 2.0),
        ccBgOpacity = (kotlin.math.round(clampCcBgOpacity(st.ccBgOpacity).toDouble() * 100.0) / 100.0).coerceIn(0.0, 1.0),
        ccPosXLandscape = (kotlin.math.round(st.ccPosXLandscape.toDouble() * 1000.0) / 1000.0).coerceIn(0.0, 1.0),
        ccPosYLandscape = (kotlin.math.round(st.ccPosYLandscape.toDouble() * 1000.0) / 1000.0).coerceIn(0.0, 1.0),
        playbackSpeed = (kotlin.math.round(st.playbackSpeed.toDouble() * 100.0) / 100.0).coerceIn(0.5, 3.0),
        streamQualityMode = st.streamQualityMode.name,
        downloadQuality = st.downloadQuality.name,
        themePreference = st.themePreference.name,
        accentColor = st.accentColor.name,
        autoSkipIntroSec = st.autoSkipIntroSec,
        fullEpisodePreCache = st.fullEpisodePreCache,
        nextEpisodePreload = st.nextEpisodePreload,
        stopAfterOneEp = st.stopAfterOneEp,
        loopSingleEpisode = st.loopSingleEpisode,
        muteOnStartup = st.muteOnStartup,
        pictureInPictureEnabled = st.pictureInPictureEnabled,
        wifiOnlyDownload = st.wifiOnlyDownload,
        autoDownloadNext = st.autoDownloadNext,
        autoDeleteWatched = st.autoDeleteWatched,
        videoScaleMode = st.videoScaleMode.name,
        onboardingCompleted = onboardingCompletedLocal,
        blContentMode = st.blContentMode.name,
        hiddenTags = st.hiddenTags.take(com.aurastream.app.data.FeedContentFilter.MAX_HIDDEN_TAGS),
        dismissedVideoIds = st.dismissedVideoIds
            .filter { it > 0 }
            .take(com.aurastream.app.data.FeedContentFilter.MAX_DISMISSED_VIDEO_IDS)
            .map { it.toLong() },
        avatar = cloudAvatar,
        avatarColor = cloudAvatarColor,
        bio = cloudBio
    )
}

internal fun AuraViewModel.attachFirebaseUidIfNeededImpl(uid: String) {
    val cleanUid = uid.trim()
    if (cleanUid.isEmpty() || authMode != AuthMode.GOOGLE || CloudUserSyncRepository.isDisallowedGuestUid(cleanUid)) return
    _uiState.update { if (it.firebaseUid == cleanUid) it else it.copy(firebaseUid = cleanUid) }
    if (activeFirebaseUid == cleanUid && _uiState.value.isCloudSyncActive && cloudSettingsJob?.isActive == true) return
    activeFirebaseUid = cleanUid
    if (_uiState.value.offlineOnlyMode) return
    val appCtx = repository.appContext ?: return
    startCloudSyncIfAuthenticated(appCtx, cleanUid)
}

internal fun AuraViewModel.scheduleCloudSettingsSyncImpl() {
    if (suppressCloudUpload) return
    val nowMs = System.currentTimeMillis()
    lastLocalSettingsEditMs = nowMs
    hasUnsyncedCloudSettings = true
    cloudSettingsEditRevision++
    _uiState.update { st ->
        st.copy(
            settingsUpdatedAtMs = maxOf(st.settingsUpdatedAtMs, nowMs),
            settingsDirtyForCloud = true
        )
    }
    saveLocalOnly()
    if (!com.aurastream.app.BuildConfig.ADS_ENABLED) {
        schedulePersonalAutoBackupImpl(delayMs = 3_000L)
    }
    if (_uiState.value.offlineOnlyMode || api.offlineOnlyMode) return
    val uid = activeFirebaseUid?.takeIf { authMode == AuthMode.GOOGLE && it.isNotBlank() } ?: return
    val repo = cloudSyncRepo ?: return
    cloudSettingsUploadJob?.cancel()
    cloudSettingsUploadJob = viewModelScope.launch {
        try {
            delay(450L)
            repo.saveUserSettings(uid, buildCloudSettingsSnapshot(uid))
                .onSuccess {
                    hasUnsyncedCloudSettings = false
                    _uiState.update { it.copy(settingsDirtyForCloud = false) }
                    saveLocalOnly()
                }
                .onFailure { handleCloudSyncFailureImpl(it) }
        } finally {
            if (deferredCloudSettings != null && cloudSettingsUploadJob === currentCoroutineContext()[Job]) {
                repository.appContext?.let { scheduleDeferredCloudSettingsReplayImpl(it) }
            }
        }
    }
}

internal fun AuraViewModel.buildLocalDecodedLibrarySnapshotImpl(): DecodedUserLibrary {
    val st = _uiState.value
    return DecodedUserLibrary(
        likes = st.likes,
        favs = st.favs,
        watchLater = st.watchLater,
        follows = st.follows,
        history = st.history,
        reminders = st.episodeReminders,
        collections = st.customCollections,
        libraryUpdatedAtMs = st.libraryUpdatedAtMs
    )
}

internal fun AuraViewModel.scheduleCloudLibrarySyncImpl(delayMs: Long = 900L) {
    if (suppressCloudUpload) return
    val nowMs = System.currentTimeMillis()
    lastLocalLibraryEditMs = nowMs
    hasUnsyncedCloudLibrary = true
    cloudLibraryEditRevision++
    _uiState.update { st ->
        if (st.libraryUpdatedAtMs >= nowMs) st else st.copy(libraryUpdatedAtMs = nowMs)
    }
    // Persist the bumped libraryUpdatedAtMs locally so offline edits survive app restarts
    // and never get overwritten by an older cloud snapshot on reconnect.
    saveLocalOnly()
    if (!com.aurastream.app.BuildConfig.ADS_ENABLED) {
        schedulePersonalAutoBackupImpl(delayMs = 3_000L)
    }
    if (_uiState.value.offlineOnlyMode || api.offlineOnlyMode) return
    val uid = activeFirebaseUid?.takeIf { authMode == AuthMode.GOOGLE && it.isNotBlank() } ?: return
    val repo = cloudSyncRepo ?: return
    cloudLibraryUploadJob?.cancel()
    cloudLibraryUploadJob = viewModelScope.launch {
        try {
            delay(delayMs.coerceAtLeast(250L))
            val encoded = CloudUserSyncRepository.encodeLibrarySnapshot(uid, buildLocalDecodedLibrarySnapshotImpl())
            repo.saveUserLibrary(uid, encoded)
                .onSuccess { hasUnsyncedCloudLibrary = false }
                .onFailure { handleCloudSyncFailureImpl(it) }
        } finally {
            if (deferredCloudLibrary != null && cloudLibraryUploadJob === currentCoroutineContext()[Job]) {
                scheduleDeferredCloudLibraryReplayImpl()
            }
        }
    }
}

internal fun AuraViewModel.scheduleDeferredCloudLibraryReplayImpl() {
    deferredCloudLibraryReplayJob?.cancel()
    deferredCloudLibraryReplayJob = viewModelScope.launch {
        while (deferredCloudLibrary != null) {
            val activeUpload = cloudLibraryUploadJob
            if (activeUpload?.isActive == true) {
                activeUpload.join()
            }
            val remaining = (lastLocalLibraryEditMs + AuraViewModel.INBOUND_CLOUD_DEFER_WINDOW_MS) - System.currentTimeMillis()
            if (remaining > 0L) {
                delay(remaining + 50L)
                continue
            }
            if (activeFirebaseUid == null) {
                deferredCloudLibrary = null
                break
            }
            val next = deferredCloudLibrary ?: break
            deferredCloudLibrary = null
            applyCloudUserLibraryImpl(next)
            if (deferredCloudLibrary != null) {
                break
            }
        }
    }
}

internal fun AuraViewModel.scheduleDeferredCloudSettingsReplayImpl(appCtx: Context) {
    deferredCloudSettingsReplayJob?.cancel()
    deferredCloudSettingsReplayJob = viewModelScope.launch {
        while (deferredCloudSettings != null) {
            val activeUpload = cloudSettingsUploadJob
            if (activeUpload?.isActive == true) {
                activeUpload.join()
            }
            val remaining = (lastLocalSettingsEditMs + AuraViewModel.INBOUND_CLOUD_DEFER_WINDOW_MS) - System.currentTimeMillis()
            if (remaining > 0L) {
                delay(remaining + 50L)
                continue
            }
            if (activeFirebaseUid == null) {
                deferredCloudSettings = null
                break
            }
            val next = deferredCloudSettings ?: break
            deferredCloudSettings = null
            applyCloudUserSettingsImpl(appCtx, next)
            if (deferredCloudSettings != null) {
                break
            }
        }
    }
}

internal fun AuraViewModel.applyCloudUserLibraryImpl(cloud: CloudUserLibrary) {
    if (AuraViewModel.shouldDeferInboundCloudSettings(
            nowMs = System.currentTimeMillis(),
            uploadActive = cloudLibraryUploadJob?.isActive == true,
            lastLocalEditMs = lastLocalLibraryEditMs
        )
    ) {
        deferredCloudLibrary = cloud
        scheduleDeferredCloudLibraryReplayImpl()
        return
    }
    deferredCloudLibrary = null
    val decodedCloud = CloudUserSyncRepository.decodeLibrarySnapshot(cloud)
    val localSnapshot = buildLocalDecodedLibrarySnapshotImpl()
    val forceAdditive = _uiState.value.needsAdditiveCloudMerge
    val effectiveLocal = if (forceAdditive) localSnapshot.copy(libraryUpdatedAtMs = 0L) else localSnapshot
    val (rawMerged, rawShouldPushBack) = CloudUserSyncRepository.mergeLibrarySnapshots(
        local = effectiveLocal,
        cloud = decodedCloud
    )
    val merged = if (forceAdditive) {
        rawMerged.copy(
            libraryUpdatedAtMs = maxOf(
                localSnapshot.libraryUpdatedAtMs,
                decodedCloud.libraryUpdatedAtMs,
                rawMerged.libraryUpdatedAtMs,
                System.currentTimeMillis()
            )
        )
    } else {
        rawMerged
    }
    val shouldPushBack = rawShouldPushBack || forceAdditive
    if (!forceAdditive && merged == localSnapshot) {
        if (shouldPushBack) {
            scheduleCloudLibrarySyncImpl(delayMs = 1200L)
        }
        return
    }
    suppressCloudUpload = true
    try {
        _uiState.update { st ->
            st.copy(
                likes = merged.likes,
                favs = merged.favs,
                watchLater = merged.watchLater,
                follows = merged.follows,
                history = merged.history,
                episodeReminders = sortEpisodeReminders(merged.reminders),
                customCollections = merged.collections,
                libraryUpdatedAtMs = merged.libraryUpdatedAtMs,
                needsAdditiveCloudMerge = false
            )
        }
        saveLocalOnly()
    } finally {
        suppressCloudUpload = false
    }
    if (shouldPushBack) {
        scheduleCloudLibrarySyncImpl(delayMs = 1200L)
    }
    if (!com.aurastream.app.BuildConfig.ADS_ENABLED) {
        schedulePersonalLibraryCcPreSyncImpl(initialDelayMs = 1_500L, maxSeries = 12)
        schedulePersonalAutoBackupImpl(delayMs = 3_500L)
    }
}

internal fun AuraViewModel.applyCloudUserSettingsImpl(appCtx: Context, cloud: CloudUserSettings) {
    if (AuraViewModel.shouldDeferInboundCloudSettings(
            nowMs = System.currentTimeMillis(),
            uploadActive = cloudSettingsUploadJob?.isActive == true,
            lastLocalEditMs = lastLocalSettingsEditMs
        )
    ) {
        deferredCloudSettings = cloud
        scheduleDeferredCloudSettingsReplayImpl(appCtx)
        return
    }
    deferredCloudSettings = null
    val cloudUpdatedMs = cloud.updatedAt?.toDate()?.time ?: 0L
    val curState = _uiState.value
    val recentlyEditedLocally = lastLocalSettingsEditMs > 0L &&
        (System.currentTimeMillis() - lastLocalSettingsEditMs) in 0L until 15_000L
    if (curState.settingsDirtyForCloud && (recentlyEditedLocally || cloudUpdatedMs == 0L || curState.settingsUpdatedAtMs >= cloudUpdatedMs)) {
        scheduleCloudSettingsSyncImpl()
        return
    }
    suppressCloudUpload = true
    try {
        val (safeX, safeY) = VoiceSubtitleEngine.clampCcPosition(
            cloud.ccPosX.toFloat(),
            cloud.ccPosY.toFloat()
        )
        val parsedRouting = runCatching { ApiKeyRoutingMode.valueOf(cloud.routingMode) }.getOrNull()
        if (parsedRouting != null && GeminiApiKeyPool.stateFlow.value.routingMode != parsedRouting) {
            GeminiApiKeyPool.setRoutingMode(appCtx, parsedRouting)
        }
        if (cloud.onboardingCompleted) {
            markOnboardingSeenLocally(appCtx)
        }
        var syncedPreferHevc: Boolean? = null
        var syncedCloudDisplayName: String? = null
        var feedPrefsChanged = false
        _uiState.update { st ->
            val resolvedSpeed = if (cloud.playbackSpeed.isFinite()) {
                cloud.playbackSpeed.toFloat().coerceIn(0.5f, 3.0f)
            } else {
                st.playbackSpeed
            }
            val resolvedScale = runCatching { VideoScaleMode.valueOf(cloud.videoScaleMode) }
                .getOrDefault(st.videoScaleMode)
            val resolvedCcSize = runCatching { CcTextSize.valueOf(cloud.ccTextSize) }
                .getOrDefault(st.ccTextSize)
            val resolvedCcStyle = runCatching { CcStyle.valueOf(cloud.ccStyle) }
                .getOrDefault(st.ccStyle)
            val resolvedTheme = runCatching { ThemePreference.valueOf(cloud.themePreference) }
                .getOrDefault(st.themePreference)
            val resolvedAccent = runCatching { AccentColor.valueOf(cloud.accentColor) }
                .getOrDefault(st.accentColor)
            val resolvedStreamQ = runCatching { StreamQualityMode.valueOf(cloud.streamQualityMode) }
                .getOrDefault(st.streamQualityMode)
            val resolvedDownQ = runCatching { DownloadQuality.valueOf(cloud.downloadQuality) }
                .getOrDefault(st.downloadQuality)
            val preferHevcNow = when (resolvedStreamQ) {
                StreamQualityMode.HIGH -> true
                StreamQualityMode.DATA_SAVER -> false
                StreamQualityMode.AUTO -> st.preferHevc
            }
            syncedPreferHevc = preferHevcNow
            val cloudScale = cloud.ccTextScale?.takeIf { it.isFinite() }?.let {
                VoiceSubtitleEngine.clampCcTextScale(it.toFloat())
            }
            val resolvedCcScale = cloudScale ?: if (resolvedCcSize == VoiceSubtitleEngine.nearestCcTextSize(st.ccTextScale)) {
                st.ccTextScale
            } else {
                VoiceSubtitleEngine.ccTextScaleFromLegacySize(resolvedCcSize)
            }
            val resolvedCcBgOpacity = cloud.ccBgOpacity?.takeIf { it.isFinite() }?.let {
                clampCcBgOpacity(it.toFloat())
            } ?: st.ccBgOpacity
            val rawLandX = cloud.ccPosXLandscape?.takeIf { it.isFinite() }?.toFloat() ?: st.ccPosXLandscape
            val rawLandY = cloud.ccPosYLandscape?.takeIf { it.isFinite() }?.toFloat() ?: st.ccPosYLandscape
            val (safeLandX, safeLandY) = VoiceSubtitleEngine.clampCcPosition(rawLandX, rawLandY)
            val cloudDisplayName = cloud.displayName.trim().take(60)
            val cloudMemberId = cloud.memberId?.trim()?.takeIf { it.matches(Regex("^AS-[A-Z0-9]{8}$")) }
            val resolvedUserId = st.userId.ifBlank { cloudMemberId.orEmpty() }
            val syncedProfile = st.userProfile?.let { prof ->
                val keepLocalPhoto = prof.avatar.isNotBlank() && !prof.avatar.startsWith("preset:", ignoreCase = true)
                val resolvedAvatar = if (keepLocalPhoto) {
                    prof.avatar
                } else {
                    cloud.avatar?.trim()?.takeIf { it.isEmpty() || it.startsWith("preset:", ignoreCase = true) } ?: prof.avatar
                }
                val resolvedColor = cloud.avatarColor?.trim()?.takeIf { it.matches(Regex("^#[0-9A-Fa-f]{6}$")) } ?: prof.avatarColor
                val resolvedBio = cloud.bio?.trim()?.take(80) ?: prof.desc
                val updatedNickname = if (cloudDisplayName.isNotBlank() && prof.nickname != cloudDisplayName) {
                    syncedCloudDisplayName = cloudDisplayName
                    cloudDisplayName
                } else {
                    prof.nickname
                }
                prof.copy(
                    nickname = updatedNickname,
                    avatar = resolvedAvatar,
                    avatarColor = resolvedColor,
                    desc = resolvedBio,
                    userId = resolvedUserId.ifBlank { prof.userId }
                )
            }
            val resolvedAiCc = cloud.aiCcEnabled ?: st.aiCcEnabled
            val resolvedBlMode = cloud.blContentMode
                ?.let { com.aurastream.app.data.FeedContentFilter.parseBlContentMode(it) }
                ?: st.blContentMode
            val resolvedHiddenTags = cloud.hiddenTags
                ?.map { com.aurastream.app.data.FeedContentFilter.canonicalTagKey(it) }
                ?.filter { it.isNotEmpty() }
                ?.take(com.aurastream.app.data.FeedContentFilter.MAX_HIDDEN_TAGS)
                ?.toSet()
                ?: st.hiddenTags
            val resolvedDismissedIds = cloud.dismissedVideoIds
                ?.mapNotNull { it.toInt().takeIf { id -> id > 0 } }
                ?.take(com.aurastream.app.data.FeedContentFilter.MAX_DISMISSED_VIDEO_IDS)
                ?.toSet()
                ?: st.dismissedVideoIds
            feedPrefsChanged = resolvedBlMode != st.blContentMode ||
                resolvedHiddenTags != st.hiddenTags ||
                resolvedDismissedIds != st.dismissedVideoIds
            st.copy(
                userProfile = syncedProfile,
                userId = resolvedUserId,
                ccEnabled = cloud.ccEnabled,
                aiCcEnabled = resolvedAiCc,
                ccTextSize = resolvedCcSize,
                ccStyle = resolvedCcStyle,
                ccPosX = safeX,
                ccPosY = safeY,
                ccTextScale = resolvedCcScale,
                ccBgOpacity = resolvedCcBgOpacity,
                ccPosXLandscape = safeLandX,
                ccPosYLandscape = safeLandY,
                playbackSpeed = resolvedSpeed,
                streamQualityMode = resolvedStreamQ,
                preferHevc = preferHevcNow,
                downloadQuality = resolvedDownQ,
                themePreference = resolvedTheme,
                accentColor = resolvedAccent,
                autoSkipIntroSec = cloud.autoSkipIntroSec.coerceIn(0, 90),
                fullEpisodePreCache = cloud.fullEpisodePreCache,
                nextEpisodePreload = cloud.nextEpisodePreload,
                stopAfterOneEp = cloud.stopAfterOneEp,
                loopSingleEpisode = cloud.loopSingleEpisode,
                muteOnStartup = cloud.muteOnStartup,
                pictureInPictureEnabled = cloud.pictureInPictureEnabled,
                wifiOnlyDownload = cloud.wifiOnlyDownload,
                autoDownloadNext = cloud.autoDownloadNext,
                autoDeleteWatched = cloud.autoDeleteWatched,
                videoScaleMode = resolvedScale,
                blContentMode = resolvedBlMode,
                hiddenTags = resolvedHiddenTags,
                dismissedVideoIds = resolvedDismissedIds,
                settingsUpdatedAtMs = maxOf(st.settingsUpdatedAtMs, cloudUpdatedMs),
                settingsDirtyForCloud = false,
                showApiKeyOnboardingSheet = when {
                    GeminiApiKeyPool.currentIsPublicEdition() && !GeminiApiKeyPool.stateFlow.value.hasMandatoryLiveKeyForPublic -> true
                    cloud.onboardingCompleted -> false
                    else -> st.showApiKeyOnboardingSheet
                }
            )
        }
        if (feedPrefsChanged) {
            applyFeedPrefsToInMemoryCatalog(currentFeedPrefs())
        }
        syncedPreferHevc?.let { api.preferHevc = it }
        com.aurastream.app.data.OfflineMediaPipeline.setAiCcGenerationAllowed(
            _uiState.value.ccEnabled && _uiState.value.aiCcEnabled
        )
        syncedCloudDisplayName?.let { newName ->
            viewModelScope.launch(Dispatchers.Main) {
                onLocalDisplayNameUpdated?.invoke(newName)
            }
        }
        saveLocalOnly()
    } finally {
        suppressCloudUpload = false
    }
}

internal fun AuraViewModel.startCloudSyncIfAuthenticatedImpl(appCtx: Context, uid: String) {
    cloudSyncInitJob?.cancel()
    cloudSettingsJob?.cancel()
    cloudApiKeysJob?.cancel()
    cloudLibraryJob?.cancel()
    cloudSyncInitJob = viewModelScope.launch(Dispatchers.IO) {
        val repo = runCatching { CloudUserSyncRepository(appCtx) }.getOrNull() ?: return@launch
        withContext(Dispatchers.Main.immediate) {
            if (!isActive || activeFirebaseUid != uid || authMode != AuthMode.GOOGLE || _uiState.value.offlineOnlyMode) return@withContext
            cloudSyncRepo = repo
            _uiState.update { it.copy(isCloudSyncActive = true) }
            // Personal Edition only: quietly back up any local CC tracks generated offline or before sign-in.
            CloudSubtitleRepository.scheduleAutoBackupAllLocalIfPersonal(appCtx)

            val cloudReportedOnboardingDone = AtomicBoolean(false)
            val initialSettingsHydrated = AtomicBoolean(false)
            cloudSettingsJob?.cancel()
            cloudSettingsJob = viewModelScope.launch {
            var seededInitial = false
            repo.observeUserSettings(uid).collect { result ->
                result.onSuccess { cloud ->
                    if (!_uiState.value.isCloudSyncActive) {
                        _uiState.update { it.copy(isCloudSyncActive = true) }
                    }
                    if (cloud == null) {
                        initialSettingsHydrated.set(true)
                        if (!seededInitial) {
                            seededInitial = true
                            repo.saveUserSettings(uid, buildCloudSettingsSnapshot(uid))
                                .onFailure { handleCloudSyncFailureImpl(it) }
                        }
                    } else {
                        seededInitial = true
                        cloudReportedOnboardingDone.set(cloud.onboardingCompleted)
                        applyCloudUserSettings(appCtx, cloud)
                        initialSettingsHydrated.set(true)
                        if (onboardingCompletedLocal && !cloud.onboardingCompleted) {
                            scheduleCloudSettingsSync()
                        }
                    }
                }.onFailure { err ->
                    handleCloudSyncFailureImpl(err)
                }
            }
        }

        cloudApiKeysJob?.cancel()
        cloudApiKeysJob = viewModelScope.launch {
            var uploadedLocalOnConnect = false
            var initialPublicVerificationRan = false
            repo.observeSyncedApiKeys(uid).collect { result ->
                result.onSuccess { restoredKeys ->
                    if (restoredKeys.isNotEmpty()) {
                        val importedCount = withContext(Dispatchers.IO) {
                            GeminiApiKeyPool.importKeysFromCloud(appCtx, restoredKeys)
                        }
                        val snapBeforeProbe = GeminiApiKeyPool.stateFlow.value
                        val needsPublicLiveCheck = GeminiApiKeyPool.currentIsPublicEdition() &&
                            (!initialPublicVerificationRan || !snapBeforeProbe.hasMandatoryLiveKeyForPublic) &&
                            snapBeforeProbe.keys.any { it.enabled && it.status != ApiKeyHealthStatus.ACTIVE }
                        if (importedCount > 0 || needsPublicLiveCheck) {
                            initialPublicVerificationRan = true
                            withContext(Dispatchers.IO) {
                                GeminiApiKeyPool.testAllKeys()
                            }
                        } else if (GeminiApiKeyPool.currentIsPublicEdition()) {
                            initialPublicVerificationRan = true
                        }
                        val hasLiveNow = GeminiApiKeyPool.stateFlow.value.hasMandatoryLiveKeyForPublic
                        if (hasLiveNow) {
                            val markedNewlyCompleted = !onboardingCompletedLocal
                            if (markedNewlyCompleted) {
                                markOnboardingSeenLocally(appCtx)
                            }
                            // Only push onboardingCompleted to cloud AFTER initial cloud settings have hydrated,
                            // preventing a fresh device from overwriting existing cloud settings with defaults.
                            if (initialSettingsHydrated.get() && (markedNewlyCompleted || !cloudReportedOnboardingDone.get())) {
                                scheduleCloudSettingsSync()
                            }
                            if (_uiState.value.showApiKeyOnboardingSheet) {
                                _uiState.update { it.copy(showApiKeyOnboardingSheet = false, lastApiKeyVerifyError = null) }
                            }
                            if (importedCount > 0) {
                                clearErrorOnlySubtitleTracks()
                                showToast("Restored & verified $importedCount live API ${if (importedCount == 1) "key" else "keys"} from cloud")
                            }
                        } else {
                            enforcePublicMandatoryApiKeyGateIfNeeded(
                                "Restored cloud API keys are dead or revoked. Add a live Gemini or Groq key to continue."
                            )
                        }
                    }
                    if (!uploadedLocalOnConnect) {
                        uploadedLocalOnConnect = true
                        val cloudFingerprints = restoredKeys.map { it.keyFingerprint }.toSet()
                        val localExport = withContext(Dispatchers.IO) {
                            GeminiApiKeyPool.exportKeysForCloudSync()
                        }
                        localExport.filterNot { it.keyFingerprint in cloudFingerprints }.forEach { localKey ->
                            repo.upsertSyncedApiKey(uid, localKey)
                                .onFailure { handleCloudSyncFailureImpl(it) }
                        }
                    }
                }.onFailure { err ->
                    handleCloudSyncFailureImpl(err)
                }
            }
        }
            cloudLibraryJob?.cancel()
            cloudLibraryJob = viewModelScope.launch {
                var seededInitialLibrary = false
                repo.observeUserLibrary(uid).collect { result ->
                    result.onSuccess { cloudLib ->
                        if (cloudLib == null) {
                            if (!seededInitialLibrary) {
                                seededInitialLibrary = true
                                val localSnap = buildLocalDecodedLibrarySnapshotImpl()
                                val hasLocalLibraryData = localSnap.likes.isNotEmpty() ||
                                    localSnap.favs.isNotEmpty() ||
                                    localSnap.watchLater.isNotEmpty() ||
                                    localSnap.follows.isNotEmpty() ||
                                    localSnap.history.isNotEmpty() ||
                                    localSnap.reminders.isNotEmpty() ||
                                    localSnap.collections.isNotEmpty()
                                if (hasLocalLibraryData) {
                                    val stamped = localSnap.copy(
                                        libraryUpdatedAtMs = localSnap.libraryUpdatedAtMs.takeIf { it > 0L }
                                            ?: System.currentTimeMillis()
                                    )
                                    repo.saveUserLibrary(
                                        uid,
                                        CloudUserSyncRepository.encodeLibrarySnapshot(uid, stamped)
                                    ).onFailure { handleCloudSyncFailureImpl(it) }
                                }
                            }
                        } else {
                            seededInitialLibrary = true
                            applyCloudUserLibraryImpl(cloudLib)
                        }
                    }.onFailure { err ->
                        handleCloudSyncFailureImpl(err)
                    }
                }
            }
        }
    }
}

internal fun AuraViewModel.syncAllLocalKeysToCloudIfSignedInImpl() {
    if (_uiState.value.offlineOnlyMode || api.offlineOnlyMode) return
    val uid = activeFirebaseUid?.takeIf { authMode == AuthMode.GOOGLE && it.isNotBlank() } ?: return
    val repo = cloudSyncRepo ?: return
    viewModelScope.launch {
        val exported = withContext(Dispatchers.IO) {
            GeminiApiKeyPool.exportKeysForCloudSync()
        }
        exported.forEach { item ->
            repo.upsertSyncedApiKey(uid, item)
                .onFailure { handleCloudSyncFailureImpl(it) }
        }
    }
}

internal fun AuraViewModel.syncSingleApiKeyToCloudIfSignedInImpl(keyId: String) {
    if (_uiState.value.offlineOnlyMode || api.offlineOnlyMode) return
    val uid = activeFirebaseUid?.takeIf { authMode == AuthMode.GOOGLE && it.isNotBlank() } ?: return
    val repo = cloudSyncRepo ?: return
    viewModelScope.launch {
        val match = withContext(Dispatchers.IO) {
            GeminiApiKeyPool.exportKeysForCloudSync().firstOrNull { it.id == keyId }
        } ?: return@launch
        repo.upsertSyncedApiKey(uid, match)
            .onFailure { handleCloudSyncFailureImpl(it) }
    }
}

internal fun AuraViewModel.triggerManualCloudSyncImpl() {
    if (_uiState.value.offlineOnlyMode || api.offlineOnlyMode) {
        showToast("Turn off Offline-Only Mode to sync with cloud")
        return
    }
    val uid = activeFirebaseUid?.takeIf { authMode == AuthMode.GOOGLE && it.isNotBlank() }
    val repo = cloudSyncRepo ?: repository.appContext?.let {
        runCatching { CloudUserSyncRepository(it) }.getOrNull()
    }?.also { cloudSyncRepo = it }
    if (uid == null || repo == null) {
        showToast("Sign in with Google to enable Cloud Sync")
        return
    }
    if (_uiState.value.isManualCloudSyncing) return
    _uiState.update { it.copy(isManualCloudSyncing = true) }
    viewModelScope.launch {
        try {
            val settingsRes = repo.saveUserSettings(uid, buildCloudSettingsSnapshot(uid))
            val libRes = repo.saveUserLibrary(
                uid,
                CloudUserSyncRepository.encodeLibrarySnapshot(uid, buildLocalDecodedLibrarySnapshotImpl())
            )
            val exportedKeys = withContext(Dispatchers.IO) { GeminiApiKeyPool.exportKeysForCloudSync() }
            exportedKeys.forEach { item ->
                repo.upsertSyncedApiKey(uid, item)
            }
            if (settingsRes.isSuccess && libRes.isSuccess) {
                hasUnsyncedCloudSettings = false
                hasUnsyncedCloudLibrary = false
                _uiState.update { it.copy(isCloudSyncActive = true, settingsDirtyForCloud = false) }
                saveLocalOnly()
                if (cloudSettingsJob?.isActive != true) {
                    repository.appContext?.let { startCloudSyncIfAuthenticated(it, uid) }
                }
                showToast("Cloud sync complete")
            } else {
                settingsRes.exceptionOrNull()?.let { handleCloudSyncFailureImpl(it) }
                libRes.exceptionOrNull()?.let { handleCloudSyncFailureImpl(it) }
                showToast("Cloud sync could not finish right now")
            }
        } finally {
            _uiState.update { it.copy(isManualCloudSyncing = false) }
        }
    }
}

internal fun AuraViewModel.deleteCloudSyncDataImpl(onDeleted: () -> Unit = {}) {
    if (_uiState.value.offlineOnlyMode || api.offlineOnlyMode) {
        showToast("Turn off Offline-Only Mode to delete cloud data")
        return
    }
    val uid = activeFirebaseUid?.takeIf { authMode == AuthMode.GOOGLE && it.isNotBlank() }
    val repo = cloudSyncRepo
    if (uid == null || repo == null) {
        showToast("No active Google Cloud Sync session")
        return
    }
    viewModelScope.launch {
        cloudSyncInitJob?.cancel()
        cloudSyncInitJob = null
        cloudSettingsJob?.cancel()
        cloudSettingsJob = null
        cloudApiKeysJob?.cancel()
        cloudApiKeysJob = null
        cloudLibraryJob?.cancel()
        cloudLibraryJob = null
        cloudSettingsUploadJob?.cancel()
        cloudSettingsUploadJob = null
        cloudLibraryUploadJob?.cancel()
        cloudLibraryUploadJob = null
        deferredCloudSettingsReplayJob?.cancel()
        deferredCloudSettingsReplayJob = null
        deferredCloudLibraryReplayJob?.cancel()
        deferredCloudLibraryReplayJob = null
        deferredCloudSettings = null
        deferredCloudLibrary = null
        val res = repo.deleteUserCloudData(uid)
        if (res.isSuccess) {
            hasUnsyncedCloudSettings = false
            hasUnsyncedCloudLibrary = false
            _uiState.update { it.copy(isCloudSyncActive = false) }
            showToast("Cloud sync data deleted permanently")
            onDeleted()
        } else {
            showToast("Could not delete cloud data right now")
        }
    }
}

internal fun AuraViewModel.flushPendingCloudUploadsForSignOutImpl(): Job? {
    val uid = activeFirebaseUid?.takeIf { authMode == AuthMode.GOOGLE && it.isNotBlank() } ?: return null
    val repo = cloudSyncRepo ?: return null
    if (_uiState.value.offlineOnlyMode || !repository.isNetworkAvailable()) return null
    val needLibraryFlush = hasUnsyncedCloudLibrary || cloudLibraryUploadJob?.isActive == true
    val needSettingsFlush = hasUnsyncedCloudSettings || _uiState.value.settingsDirtyForCloud || cloudSettingsUploadJob?.isActive == true
    if (!needLibraryFlush && !needSettingsFlush) return null
    val capturedLibRev = cloudLibraryEditRevision
    val capturedSettingsRev = cloudSettingsEditRevision
    val libSnapshot = if (needLibraryFlush) {
        CloudUserSyncRepository.encodeLibrarySnapshot(uid, buildLocalDecodedLibrarySnapshotImpl())
    } else null
    val settingsSnapshot = if (needSettingsFlush) {
        buildCloudSettingsSnapshot(uid)
    } else null
    return kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.SupervisorJob() + Dispatchers.IO).launch {
        if (libSnapshot != null) {
            runCatching { repo.saveUserLibrary(uid, libSnapshot) }
                .onSuccess {
                    if (it.isSuccess && cloudLibraryEditRevision == capturedLibRev) {
                        hasUnsyncedCloudLibrary = false
                    }
                }
        }
        if (settingsSnapshot != null) {
            runCatching { repo.saveUserSettings(uid, settingsSnapshot) }
                .onSuccess {
                    if (it.isSuccess && cloudSettingsEditRevision == capturedSettingsRev) {
                        hasUnsyncedCloudSettings = false
                        _uiState.update { st -> st.copy(settingsDirtyForCloud = false) }
                        runCatching {
                            repository.updateVaultStateAtomic(verifyOfflineFiles = false, commitNow = true) { saved ->
                                saved.copy(settingsDirtyForCloud = false)
                            }
                        }
                    }
                }
        }
    }
}
