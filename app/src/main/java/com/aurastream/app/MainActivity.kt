package com.aurastream.app

import android.Manifest
import android.app.Activity
import android.app.PictureInPictureParams
import android.content.Context
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.os.Build
import android.os.Bundle
import android.util.Rational
import android.view.KeyEvent
import android.view.WindowManager
import androidx.fragment.app.FragmentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.core.content.ContextCompat
import androidx.core.content.edit
import androidx.core.view.WindowCompat
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.EmojiEvents
import androidx.compose.material.icons.outlined.Explore
import androidx.compose.material.icons.outlined.Home
import androidx.compose.material.icons.outlined.Person
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material.icons.rounded.EmojiEvents
import androidx.compose.material.icons.rounded.Explore
import androidx.compose.material.icons.rounded.Home
import androidx.compose.material.icons.rounded.Person
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.VerticalDivider
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.DialogWindowProvider
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.zIndex
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider.AndroidViewModelFactory.Companion.APPLICATION_KEY
import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.ViewModelStoreOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.LocalViewModelStoreOwner
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import android.content.ComponentCallbacks2
import com.aurastream.app.data.AesImageDecryptor
import com.aurastream.app.data.AppLockManager
import com.aurastream.app.data.AppUpdater
import com.aurastream.app.data.AuraAdsManager
import com.aurastream.app.data.AuraApiClient
import com.aurastream.app.data.AuraRepository
import com.aurastream.app.data.AuthMode
import com.aurastream.app.data.DeviceMemoryProfile
import com.aurastream.app.data.DownloadForegroundService
import com.aurastream.app.data.DramaTranslator
import com.aurastream.app.data.GeminiApiKeyPool
import com.aurastream.app.data.GoogleCredentialAuthHelper
import com.aurastream.app.data.GoogleInteractiveOutcome
import com.aurastream.app.data.LocalAccountStore
import com.aurastream.app.data.LocalSession
import com.aurastream.app.data.RestoredCloudApiKey
import com.aurastream.app.data.ThemePreference
import com.aurastream.app.data.WifiTurboController
import com.aurastream.app.ui.components.ApiKeyOnboardingDialog
import com.aurastream.app.ui.components.AppLockOverlay
import com.aurastream.app.ui.components.AuraForcedAdBreakOverlay
import com.aurastream.app.ui.components.AuraScrollStateStore
import com.aurastream.app.ui.components.ExternalKeySetupTracker
import com.aurastream.app.ui.components.LocalAuraScrollStates
import com.aurastream.app.ui.components.LocalOfflineOnlyMode
import com.aurastream.app.ui.components.LocalSuppressModalOverlays
import com.aurastream.app.data.scrollKey
import com.aurastream.app.data.AccentColor
import com.aurastream.app.ui.*
import com.aurastream.app.ui.components.AuraProfileAvatar
import com.aurastream.app.ui.components.ToastOverlay
import com.aurastream.app.ui.screens.*
import android.content.Intent
import com.aurastream.app.data.EpisodeReleaseNotifier
import com.aurastream.app.ui.theme.AuraStreamTheme
import com.aurastream.app.ui.theme.DockColors
import com.aurastream.app.ui.theme.LocalAuraColors
import com.google.firebase.auth.FirebaseAuth
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

internal enum class TrimMemoryAction {
    NONE,
    GENTLE_TRIM,
    FULL_CLEAR
}

@Suppress("DEPRECATION")
internal fun resolveTrimMemoryAction(level: Int): TrimMemoryAction = when {
    level >= ComponentCallbacks2.TRIM_MEMORY_BACKGROUND ||
        level == ComponentCallbacks2.TRIM_MEMORY_RUNNING_CRITICAL -> TrimMemoryAction.FULL_CLEAR
    level == ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN ||
        level == ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW -> TrimMemoryAction.GENTLE_TRIM
    else -> TrimMemoryAction.NONE
}

class MainActivity : FragmentActivity() {
    companion object {
        const val MEDIA_KEY_PLAY_PAUSE = 1
        const val MEDIA_KEY_REWIND_10 = 2
        const val MEDIA_KEY_FORWARD_10 = 3
        const val MEDIA_KEY_PLAY = 4
        const val MEDIA_KEY_PAUSE = 5
    }

    internal var onMediaKeyAction: ((Int) -> Unit)? = null
    internal var isVideoOrAdEligibleForPip: Boolean = false
    internal var isExternalAuthOrSignInActive: Boolean = false
    internal val pendingReminderVideoIdFlow = MutableStateFlow<Int?>(null)

    private fun handleReminderLaunchIntent(intent: Intent?) {
        val vid = intent?.getIntExtra(EpisodeReleaseNotifier.EXTRA_OPEN_REMINDER_VIDEO_ID, 0) ?: 0
        if (vid > 0) {
            pendingReminderVideoIdFlow.value = vid
            intent?.removeExtra(EpisodeReleaseNotifier.EXTRA_OPEN_REMINDER_VIDEO_ID)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        com.aurastream.app.data.configureAppCheck(this, intent)
        handleReminderLaunchIntent(intent)
        val appCtx = applicationContext
        runCatching {
            AuraAdsManager.attachActivity(this)
        }
        runCatching {
            val budget = DeviceMemoryProfile.detect(appCtx)
            AesImageDecryptor.configureForMemory(budget, cacheRootDir = appCtx.cacheDir)
        }
        runCatching { DramaTranslator.init(appCtx) }
        enableEdgeToEdge()
        lifecycleScope.launch(Dispatchers.IO) {
            runCatching { com.aurastream.app.data.EpisodePrebufferManager.warmUpCacheAsync(appCtx) }
        }
        lifecycleScope.launch(Dispatchers.IO) {
            runCatching { com.aurastream.app.data.AuraSecurityGuard.verifyRuntimeIntegrity(appCtx) }
            runCatching { com.aurastream.app.data.EpisodeAudioExtractor.cleanupStaleTempFiles(appCtx) }
            runCatching { com.aurastream.app.data.AppUpdater.cleanupStaleUpdateApks(appCtx) }
            runCatching { com.aurastream.app.data.VoiceSubtitleEngine.warmUpLocalCacheIndexAsync(appCtx) }
        }
        setContent {
            AuraStreamRoot()
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        com.aurastream.app.data.configureAppCheck(this, intent)
        handleReminderLaunchIntent(intent)
    }

    internal var activePipAspectRatio: Rational = Rational(9, 16)
    private var pendingOrientationUnlockRunnable: Runnable? = null

    internal fun setVideoLandscapeLocked(locked: Boolean, returnToPortrait: Boolean = true) {
        pendingOrientationUnlockRunnable?.let { window?.decorView?.removeCallbacks(it) }
        pendingOrientationUnlockRunnable = null
        val target = resolveOrientationTarget(locked = locked, returnToPortrait = returnToPortrait)
        requestedOrientation = target
        if (!locked && returnToPortrait) {
            val unlock = Runnable {
                pendingOrientationUnlockRunnable = null
                if (!isFinishing && !isDestroyed &&
                    requestedOrientation == android.content.pm.ActivityInfo.SCREEN_ORIENTATION_SENSOR_PORTRAIT
                ) {
                    requestedOrientation = android.content.pm.ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
                }
            }
            pendingOrientationUnlockRunnable = unlock
            window?.decorView?.postDelayed(unlock, 900L)
        }
    }

    internal fun updatePipAspectRatio(ratio: Float) {
        if (!ratio.isFinite() || ratio <= 0f) return
        val clamped = ratio.coerceIn(0.42f, 2.38f)
        val next = Rational((clamped * 1000f).toInt().coerceAtLeast(1), 1000)
        if (next != activePipAspectRatio) {
            activePipAspectRatio = next
            syncPipParams(isVideoOrAdEligibleForPip)
        }
    }

    internal fun syncPipParams(eligible: Boolean) {
        val effectiveEligible = eligible &&
            !isExternalAuthOrSignInActive &&
            !AuraAdsManager.isExternalAdLaunchActive &&
            !ExternalKeySetupTracker.isFlowActive()
        isVideoOrAdEligibleForPip = effectiveEligible
        if (isFinishing || isDestroyed) return
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O &&
            packageManager.hasSystemFeature(PackageManager.FEATURE_PICTURE_IN_PICTURE)
        ) {
            runCatching {
                val builder = PictureInPictureParams.Builder()
                    .setAspectRatio(activePipAspectRatio)
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                    builder.setAutoEnterEnabled(effectiveEligible)
                    builder.setSeamlessResizeEnabled(true)
                    val rect = android.graphics.Rect()
                    if (window?.decorView?.getGlobalVisibleRect(rect) == true && rect.width() > 0 && rect.height() > 0) {
                        builder.setSourceRectHint(rect)
                    }
                }
                setPictureInPictureParams(builder.build())
            }
        }
    }

    override fun onUserLeaveHint() {
        super.onUserLeaveHint()
        // Never shrink into PiP while launching an external forced ad tab, Google Sign-In,
        // Share chooser, or file picker on Android 8-11
        if (AuraAdsManager.isExternalAdLaunchActive ||
            isExternalAuthOrSignInActive ||
            ExternalKeySetupTracker.isFlowActive()
        ) return
        // Android 12+ (API 31+) enters PiP seamlessly via setAutoEnterEnabled(true) in syncPipParams.
        if (isVideoOrAdEligibleForPip &&
            !isFinishing &&
            !isDestroyed &&
            Build.VERSION.SDK_INT in Build.VERSION_CODES.O until Build.VERSION_CODES.S &&
            packageManager.hasSystemFeature(PackageManager.FEATURE_PICTURE_IN_PICTURE) &&
            !isInPictureInPictureMode
        ) {
            runCatching {
                val params = PictureInPictureParams.Builder()
                    .setAspectRatio(activePipAspectRatio)
                    .build()
                if (enterPictureInPictureMode(params)) {
                    AuraAdsManager.setPipModeState(true)
                }
            }
        }
    }

    override fun onPictureInPictureModeChanged(
        isInPictureInPictureMode: Boolean,
        newConfig: Configuration
    ) {
        super.onPictureInPictureModeChanged(isInPictureInPictureMode, newConfig)
        AuraAdsManager.setPipModeState(isInPictureInPictureMode)
    }

    @Volatile
    internal var pendingAppResumeAdCheck: Boolean = false

    override fun onResume() {
        super.onResume()
        AuraAdsManager.onHostActivityResumed(this)
        if (pendingAppResumeAdCheck) {
            pendingAppResumeAdCheck = false
            AuraAdsManager.onAppForegroundResume(
                activity = this,
                isAppLocked = false
            )
        }
    }

    override fun onDestroy() {
        pendingOrientationUnlockRunnable?.let { window?.decorView?.removeCallbacks(it) }
        pendingOrientationUnlockRunnable = null
        onMediaKeyAction = null
        if (WifiTurboController.shouldReleaseOnActivityDestroy(isChangingConfigurations)) {
            WifiTurboController.release()
        }
        AuraAdsManager.detachActivity(this)
        super.onDestroy()
    }

    override fun onKeyDown(keyCode: Int, event: KeyEvent?): Boolean {
        val handler = onMediaKeyAction
        if (handler != null) {
            when (keyCode) {
                KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE,
                KeyEvent.KEYCODE_HEADSETHOOK -> {
                    handler(MEDIA_KEY_PLAY_PAUSE)
                    return true
                }
                KeyEvent.KEYCODE_MEDIA_PLAY -> {
                    handler(MEDIA_KEY_PLAY)
                    return true
                }
                KeyEvent.KEYCODE_MEDIA_PAUSE -> {
                    handler(MEDIA_KEY_PAUSE)
                    return true
                }
                KeyEvent.KEYCODE_MEDIA_REWIND -> {
                    handler(MEDIA_KEY_REWIND_10)
                    return true
                }
                KeyEvent.KEYCODE_MEDIA_FAST_FORWARD -> {
                    handler(MEDIA_KEY_FORWARD_10)
                    return true
                }
            }
        }
        return super.onKeyDown(keyCode, event)
    }

    @Suppress("DEPRECATION")
    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        val keepDownloadsAlive = DownloadForegroundService.hasActiveDownloads() ||
            AuraViewModel.hasActiveOrQueuedDownloads.get()
        when (resolveTrimMemoryAction(level)) {
            TrimMemoryAction.FULL_CLEAR -> {
                AesImageDecryptor.clearMemoryCache()
                AuraApiClient.clearApiCache(preserveActiveSessions = keepDownloadsAlive)
                DramaTranslator.trimMemoryCache(0)
                com.aurastream.app.data.VoiceSubtitleEngine.trimMemoryCache(0)
            }
            TrimMemoryAction.GENTLE_TRIM -> {
                AesImageDecryptor.trimCache(0.4f)
                AuraApiClient.trimMemoryCache(12)
                DramaTranslator.trimMemoryCache(200)
                com.aurastream.app.data.VoiceSubtitleEngine.trimMemoryCache(12)
            }
            TrimMemoryAction.NONE -> Unit
        }
    }

    @Deprecated("Deprecated in Java")
    override fun onLowMemory() {
        super.onLowMemory()
        val keepDownloadsAlive = DownloadForegroundService.hasActiveDownloads() ||
            AuraViewModel.hasActiveOrQueuedDownloads.get()
        AesImageDecryptor.clearMemoryCache()
        AuraApiClient.clearApiCache(preserveActiveSessions = keepDownloadsAlive)
        DramaTranslator.trimMemoryCache(0)
        com.aurastream.app.data.VoiceSubtitleEngine.trimMemoryCache(0)
    }
}

@Composable
fun AuraStreamRoot() {
    val context = LocalContext.current
    val accountStore = remember(context) { LocalAccountStore(context) }
    val rootScope = rememberCoroutineScope()
    var localSession by remember {
        mutableStateOf<LocalSession?>(
            accountStore.loadActiveSession()?.takeUnless {
                it.mode == AuthMode.GUEST || LocalAccountStore.isGuestAccountKey(it.accountKey)
            }
        )
    }
    var hasLegacyGuestDataToMigrate by remember { mutableStateOf(false) }
    suspend fun migrateAndPurgeLegacyGuestData(appCtx: Context, targetAccountKey: String) {
        if (LocalAccountStore.isGuestAccountKey(targetAccountKey)) return
        val hasGuestData = withContext(Dispatchers.IO) {
            AuraRepository.hasLegacyGuestVaultData(appCtx) || GeminiApiKeyPool.hasLegacyGuestKeys(appCtx)
        }
        if (!hasGuestData) return
        withContext(Dispatchers.IO) {
            val legacyKeys = GeminiApiKeyPool.exportLegacyGuestKeysForMigration(appCtx)
            AuraRepository(appCtx, accountKey = targetAccountKey)
                .mergeFromAccount(LocalAccountStore.GUEST_ACCOUNT_KEY)
            if (legacyKeys.isNotEmpty()) {
                GeminiApiKeyPool.setActiveAccount(appCtx, targetAccountKey)
                GeminiApiKeyPool.importKeysFromCloud(
                    appCtx,
                    legacyKeys.map { k ->
                        RestoredCloudApiKey(
                            id = k.id,
                            label = k.label,
                            providerName = k.providerName,
                            plainKey = k.plainKey,
                            maskedPreview = k.maskedPreview,
                            keyFingerprint = k.keyFingerprint,
                            enabled = k.enabled,
                            addedAtMs = k.addedAtMs
                        )
                    }
                )
            }
            accountStore.purgeLegacyGuestSessionMetadata()
            AuraRepository.purgeGuestVault(appCtx)
            GeminiApiKeyPool.purgeGuestAccountVault(appCtx)
        }
        hasLegacyGuestDataToMigrate = false
    }
    LaunchedEffect(context) {
        val hasGuestData = withContext(Dispatchers.IO) {
            val dataExists = AuraRepository.hasLegacyGuestVaultData(context) ||
                GeminiApiKeyPool.hasLegacyGuestKeys(context)
            if (!dataExists) {
                accountStore.purgeLegacyGuestSessionMetadata()
                AuraRepository.purgeGuestVault(context)
                GeminiApiKeyPool.purgeGuestAccountVault(context)
            }
            dataExists
        }
        hasLegacyGuestDataToMigrate = hasGuestData
    }
    val appLockManager = remember(context) { AppLockManager(context) }
    val isAppLockedState = rememberSaveable {
        mutableStateOf(localSession != null && appLockManager.shouldLockOnLaunch())
    }
    val lockSessionNonceState = remember { mutableIntStateOf(if (isAppLockedState.value) 1 else 0) }
    var suppressAutoSignIn by rememberSaveable { mutableStateOf(false) }
    var isGoogleAuthInFlight by remember { mutableStateOf(false) }
    var isSignOutInFlight by remember { mutableStateOf(false) }
    val currentLocal = localSession
    val parentOwner = LocalViewModelStoreOwner.current
    val sessionHolder: SessionStoreHolderViewModel = viewModel(
        viewModelStoreOwner = checkNotNull(parentOwner),
        key = "aurastream_session_store_holder"
    )

    when {
        currentLocal != null -> {
            key(currentLocal.accountKey) {
                val latestLocal by rememberUpdatedState(currentLocal)
                val appContext = context.applicationContext
                val sessionStore = remember(sessionHolder, currentLocal.accountKey) {
                    sessionHolder.getOrCreateStore(currentLocal.accountKey)
                }
                val sessionOwner = remember(sessionStore, parentOwner) {
                    object : ViewModelStoreOwner, androidx.lifecycle.HasDefaultViewModelProviderFactory {
                        override val viewModelStore: ViewModelStore = sessionStore
                        override val defaultViewModelProviderFactory: androidx.lifecycle.ViewModelProvider.Factory
                            get() = (parentOwner as? androidx.lifecycle.HasDefaultViewModelProviderFactory)
                                ?.defaultViewModelProviderFactory
                                ?: androidx.lifecycle.ViewModelProvider.NewInstanceFactory()
                        override val defaultViewModelCreationExtras: androidx.lifecycle.viewmodel.CreationExtras
                            get() = (parentOwner as? androidx.lifecycle.HasDefaultViewModelProviderFactory)
                                ?.defaultViewModelCreationExtras
                                ?: androidx.lifecycle.viewmodel.CreationExtras.Empty
                    }
                }
                CompositionLocalProvider(LocalViewModelStoreOwner provides sessionOwner) {
                    val vm: AuraViewModel = viewModel(
                        key = currentLocal.accountKey,
                        factory = viewModelFactory {
                            initializer {
                                val activeFirebaseUid = if (latestLocal.mode == AuthMode.GOOGLE) {
                                    runCatching { FirebaseAuth.getInstance().currentUser }
                                        .getOrNull()
                                        ?.takeUnless { it.isAnonymous }
                                        ?.uid
                                        ?.takeIf { it.isNotBlank() }
                                } else {
                                    null
                                }
                                AuraViewModel(
                                    repository = AuraRepository(
                                        appContext,
                                        accountKey = latestLocal.accountKey
                                    ),
                                    authMode = latestLocal.mode,
                                    accountDisplayName = latestLocal.displayName,
                                    accountEmail = latestLocal.email.ifBlank { null },
                                    onLocalDisplayNameUpdated = { newName ->
                                        val updated = accountStore.updateDisplayName(latestLocal, newName)
                                        localSession = updated
                                    },
                                    firebaseUid = activeFirebaseUid,
                                    accountUserId = latestLocal.resolvedUserId()
                                )
                        }
                    }
                )
                val vmUiStateForOffline = vm.uiState.collectAsStateWithLifecycle()
                val isOfflineOnly by remember(vmUiStateForOffline) {
                    derivedStateOf { vmUiStateForOffline.value.offlineOnlyMode }
                }
                LaunchedEffect(currentLocal.accountKey, currentLocal.mode, isOfflineOnly) {
                    if (isOfflineOnly) return@LaunchedEffect
                    if (currentLocal.mode == AuthMode.GOOGLE) {
                        val currentFbUser = runCatching { FirebaseAuth.getInstance().currentUser }
                            .getOrNull()
                            ?.takeUnless { it.isAnonymous }
                        val fbUid = currentFbUser?.uid?.takeIf { it.isNotBlank() }
                        if (fbUid == null) {
                            val recovered = com.aurastream.app.data.runSuspendCatching {
                                GoogleCredentialAuthHelper.attemptAutoSignIn(context)
                            }.getOrNull()
                            if (recovered != null) {
                                val expectedKey = LocalAccountStore.computeGoogleAccountKey(recovered.uid)
                                if (expectedKey != currentLocal.accountKey) {
                                    vm.prepareForSignOut()
                                    withContext(NonCancellable) {
                                        vm.awaitSignOutCloudFlush(2_500L)
                                    }
                                    sessionHolder.clearStore()
                                    localSession = accountStore.signInGoogleAccount(
                                        uid = recovered.uid,
                                        email = recovered.email,
                                        displayName = recovered.displayName
                                    )
                                } else {
                                    vm.attachFirebaseUidIfNeeded(recovered.uid)
                                }
                            }
                        } else {
                            val expectedKey = LocalAccountStore.computeGoogleAccountKey(fbUid)
                            if (expectedKey != currentLocal.accountKey) {
                                vm.prepareForSignOut()
                                withContext(NonCancellable) {
                                    vm.awaitSignOutCloudFlush(2_500L)
                                }
                                sessionHolder.clearStore()
                                localSession = accountStore.signInGoogleAccount(
                                    uid = fbUid,
                                    email = currentFbUser.email.orEmpty(),
                                    displayName = currentFbUser.displayName.orEmpty()
                                )
                            } else {
                                vm.attachFirebaseUidIfNeeded(fbUid)
                            }
                        }
                    }
                }
                AuraStreamApp(
                    viewModel = vm,
                    isGoogleSignInActive = isGoogleAuthInFlight,
                    sharedAppLockManager = appLockManager,
                    isAppLockedState = isAppLockedState,
                    lockSessionNonceState = lockSessionNonceState,
                    onConnectGoogleAccount = {
                        if (isGoogleAuthInFlight || isSignOutInFlight) return@AuraStreamApp
                        isGoogleAuthInFlight = true
                        rootScope.launch {
                            try {
                                when (val outcome = GoogleCredentialAuthHelper.launchInteractiveSignIn(context)) {
                                    is GoogleInteractiveOutcome.Success -> {
                                        suppressAutoSignIn = false
                                        val oldKey = latestLocal.accountKey
                                        val appCtx = context.applicationContext
                                        val keysToMigrate = withContext(Dispatchers.IO) {
                                            GeminiApiKeyPool.exportKeysForCloudSync()
                                        }
                                        // Flush debounced vault edits and stop outgoing workers before merging
                                        // and switching key(currentLocal.accountKey) to the Google session.
                                        vm.prepareForSignOut()
                                        withContext(NonCancellable) {
                                            vm.awaitSignOutCloudFlush(2_500L)
                                        }
                                        val googleSession = accountStore.signInGoogleAccount(
                                            uid = outcome.identity.uid,
                                            email = outcome.identity.email,
                                            displayName = outcome.identity.displayName
                                        )
                                        withContext(Dispatchers.IO) {
                                            AuraRepository(appCtx, accountKey = googleSession.accountKey)
                                                .mergeFromAccount(oldKey)
                                            if (LocalAccountStore.isGuestAccountKey(oldKey)) {
                                                accountStore.purgeLegacyGuestSessionMetadata()
                                                AuraRepository.purgeGuestVault(appCtx)
                                                GeminiApiKeyPool.purgeGuestAccountVault(appCtx)
                                            }
                                            if (keysToMigrate.isNotEmpty()) {
                                                GeminiApiKeyPool.setActiveAccount(appCtx, googleSession.accountKey)
                                                GeminiApiKeyPool.importKeysFromCloud(
                                                    appCtx,
                                                    keysToMigrate.map { k ->
                                                        RestoredCloudApiKey(
                                                            id = k.id,
                                                            label = k.label,
                                                            providerName = k.providerName,
                                                            plainKey = k.plainKey,
                                                            maskedPreview = k.maskedPreview,
                                                            keyFingerprint = k.keyFingerprint,
                                                            enabled = k.enabled,
                                                            addedAtMs = k.addedAtMs
                                                        )
                                                    }
                                                )
                                            }
                                        }
                                        sessionHolder.clearStore()
                                        localSession = googleSession
                                    }
                                    is GoogleInteractiveOutcome.Error -> vm.showToast(outcome.message)
                                    GoogleInteractiveOutcome.Cancelled -> Unit
                                }
                            } finally {
                                isGoogleAuthInFlight = false
                            }
                        }
                    },
                    onSignOutSession = {
                        if (isSignOutInFlight || isGoogleAuthInFlight) return@AuraStreamApp
                        isSignOutInFlight = true
                        suppressAutoSignIn = true
                        vm.prepareForSignOut()
                        rootScope.launch {
                            try {
                                withContext(NonCancellable) {
                                    vm.awaitSignOutCloudFlush(2_500L)
                                    GoogleCredentialAuthHelper.signOutGoogleSafely(context)
                                }
                                accountStore.clearActiveSession()
                                sessionHolder.clearStore()
                                isAppLockedState.value = false
                                localSession = null
                            } finally {
                                isSignOutInFlight = false
                            }
                        }.join()
                    }
                )
                }
            }
        }
        else -> {
            val isSystemDark = isSystemInDarkTheme()
            LaunchedEffect(isSystemDark) {
                runCatching {
                    val activity = AppUpdater.findActivity(context)
                    (activity as? MainActivity)?.syncPipParams(false)
                    val window = activity?.window
                    if (window != null) {
                        val controller = WindowCompat.getInsetsController(window, window.decorView)
                        controller.isAppearanceLightStatusBars = !isSystemDark
                        controller.isAppearanceLightNavigationBars = !isSystemDark
                    }
                }
            }
            LaunchedEffect(Unit) {
                if (!suppressAutoSignIn) {
                    val autoGoogleIdentity = com.aurastream.app.data.runSuspendCatching {
                        GoogleCredentialAuthHelper.attemptAutoSignIn(context)
                    }.getOrNull()
                    if (autoGoogleIdentity != null && localSession == null) {
                        val signedIn = accountStore.signInGoogleAccount(
                            uid = autoGoogleIdentity.uid,
                            email = autoGoogleIdentity.email,
                            displayName = autoGoogleIdentity.displayName
                        )
                        migrateAndPurgeLegacyGuestData(context.applicationContext, signedIn.accountKey)
                        localSession = signedIn
                    }
                }
            }
            LaunchedEffect(Unit) {
                com.aurastream.app.data.StartupWarmupManager.startWarmupInBackground(context)
            }
            AuraStreamTheme(
                themePreference = ThemePreference.SYSTEM,
                accentColor = AccentColor.BLUE
            ) {
                AuthScreen(
                    hasLegacyGuestData = hasLegacyGuestDataToMigrate,
                    onLocalSessionStarted = { session ->
                        suppressAutoSignIn = false
                        val appCtx = context.applicationContext
                        if (hasLegacyGuestDataToMigrate && !LocalAccountStore.isGuestAccountKey(session.accountKey)) {
                            rootScope.launch {
                                migrateAndPurgeLegacyGuestData(appCtx, session.accountKey)
                                localSession = session
                            }
                        } else {
                            localSession = session
                        }
                    }
                )
            }
        }
    }
}

@Composable
fun AuraStreamApp(
    viewModel: AuraViewModel,
    isGoogleSignInActive: Boolean = false,
    sharedAppLockManager: AppLockManager? = null,
    isAppLockedState: MutableState<Boolean>? = null,
    lockSessionNonceState: MutableIntState? = null,
    onConnectGoogleAccount: () -> Unit = {},
    onSignOutSession: suspend () -> Unit = {}
) {
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    val apiKeyPool by viewModel.apiKeyPoolState.collectAsStateWithLifecycle()
    val topSubScreenForGate = uiState.subScreenStack.lastOrNull()
    val isOfflineAreaActive = uiState.offlineOnlyMode ||
        topSubScreenForGate is SubScreen.Downloads ||
        (topSubScreenForGate is SubScreen.ContextFeed && topSubScreenForGate.offlineOnly)
    val isMandatoryPublicApiKeyGate = apiKeyPool.isPublicEdition &&
        !apiKeyPool.hasMandatoryLiveKeyForPublic &&
        !isOfflineAreaActive
    val context = LocalContext.current
    var isOverlaySheetOpen by remember { mutableStateOf(false) }
    var isCleanViewMode by remember { mutableStateOf(false) }
    var lastBackPressMs by remember { mutableLongStateOf(0L) }
    val permPrefs = remember(context) {
        context.applicationContext.getSharedPreferences("aurastream_perm_prefs", Context.MODE_PRIVATE)
    }

    val notificationPermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission()
    ) { granted ->
        viewModel.onNotificationPermissionResult(granted)
    }

    val hostActivity = remember(context) { AppUpdater.findActivity(context) as? MainActivity }
    val appLockManager = sharedAppLockManager ?: remember(context) { AppLockManager(context) }
    val fallbackAppLockedState = rememberSaveable {
        mutableStateOf(if (isAppLockedState == null) appLockManager.shouldLockOnLaunch() else false)
    }
    val fallbackLockNonceState = remember {
        mutableIntStateOf(if (fallbackAppLockedState.value) 1 else 0)
    }
    var isAppLocked by (isAppLockedState ?: fallbackAppLockedState)
    var lockSessionNonce by (lockSessionNonceState ?: fallbackLockNonceState)
    var isExternalAuthActive by remember { mutableStateOf(false) }
    val lifecycleOwner = LocalLifecycleOwner.current
    val isInPipMode by AuraAdsManager.isInPipModeFlow.collectAsStateWithLifecycle()
    val activeForcedAd by AuraAdsManager.forcedAdBreakFlow.collectAsStateWithLifecycle()
    val isExternalAdLaunchActive by AuraAdsManager.isExternalAdLaunchActiveFlow.collectAsStateWithLifecycle()
    val isExternalFlowActive by ExternalKeySetupTracker.isFlowActiveFlow.collectAsStateWithLifecycle()

    val latestIsExternalAuthActive by rememberUpdatedState(isExternalAuthActive || isGoogleSignInActive)
    val latestIsAppLocked by rememberUpdatedState(isAppLocked)
    val latestIsMandatoryPublicApiKeyGate by rememberUpdatedState(isMandatoryPublicApiKeyGate)
    DisposableEffect(lifecycleOwner, viewModel, appLockManager, hostActivity) {
        val observer = LifecycleEventObserver { _, event ->
            val pipActiveNow = AuraAdsManager.isInPipModeFlow.value ||
                (hostActivity?.isInPictureInPictureMode == true)
            when (event) {
                Lifecycle.Event.ON_RESUME -> {
                    ExternalKeySetupTracker.consumeIfActive()
                }
                Lifecycle.Event.ON_PAUSE -> {
                    viewModel.onAppEnteringBackground(isInPipMode = pipActiveNow)
                }
                Lifecycle.Event.ON_STOP -> {
                    hostActivity?.pendingAppResumeAdCheck = false
                    AuraAdsManager.setPipModeState(false)
                    // Always persist background timestamp once off-screen (unless rotating/config change).
                    // Visible PiP never dispatches ON_STOP; ON_STOP in PiP means dismissal or screen-off.
                    // External ad/auth/key-setup grace windows are evaluated in ON_START instead so
                    // process death during an external flow can never bypass App Lock.
                    if (hostActivity?.isChangingConfigurations != true) {
                        appLockManager.onAppBackgrounded()
                    }
                    if (!latestIsExternalAuthActive && !AuraAdsManager.isExternalAdLaunchActive && !ExternalKeySetupTracker.isFlowActive()) {
                        AuraAdsManager.onAppBackgrounded()
                    }
                }
                Lifecycle.Event.ON_START -> {
                    val pipResumingNow = hostActivity?.isInPictureInPictureMode == true
                    if (pipResumingNow) {
                        AuraAdsManager.setPipModeState(true)
                    }
                    viewModel.onAppReturnedToForeground()
                    val returnedFromExternalKeySetup = ExternalKeySetupTracker.consumeIfActive()
                    val suppressLockForExternalFlow = latestIsExternalAuthActive ||
                        AuraAdsManager.isExternalAdLaunchActive ||
                        returnedFromExternalKeySetup
                    val lockedNow = if (suppressLockForExternalFlow) {
                        appLockManager.resetBackgroundTimer()
                        latestIsAppLocked
                    } else if (appLockManager.shouldLockOnForegroundResume(isInPip = pipResumingNow)) {
                        isAppLocked = true
                        lockSessionNonce++
                        true
                    } else {
                        latestIsAppLocked
                    }
                    hostActivity?.pendingAppResumeAdCheck =
                        !lockedNow && !latestIsMandatoryPublicApiKeyGate && !pipResumingNow && !suppressLockForExternalFlow
                }
                else -> Unit
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    // Re-evaluate App Lock when expanding from PiP back to full-screen, in case the screen
    // turned off while in PiP (ON_START skipped lock checks while isInPip == true).
    var wasInPipModeForLock by remember { mutableStateOf(false) }
    LaunchedEffect(isInPipMode) {
        val exitedPip = wasInPipModeForLock && !isInPipMode
        wasInPipModeForLock = isInPipMode
        if (exitedPip) {
            val suppressLockForExternalFlow = latestIsExternalAuthActive ||
                AuraAdsManager.isExternalAdLaunchActive ||
                ExternalKeySetupTracker.isFlowActive()
            if (suppressLockForExternalFlow) {
                appLockManager.resetBackgroundTimer()
            } else if (appLockManager.shouldLockOnForegroundResume(isInPip = false)) {
                isAppLocked = true
                lockSessionNonce++
            }
        }
    }

    val pendingReminderVideoId by remember(hostActivity) {
        hostActivity?.pendingReminderVideoIdFlow ?: MutableStateFlow(null)
    }.collectAsStateWithLifecycle()

    LaunchedEffect(pendingReminderVideoId, isAppLocked, isMandatoryPublicApiKeyGate) {
        if (isAppLocked || isMandatoryPublicApiKeyGate) return@LaunchedEffect
        val targetId = pendingReminderVideoId ?: return@LaunchedEffect
        hostActivity?.pendingReminderVideoIdFlow?.value = null
        viewModel.openRemindedDramaById(targetId)
    }

    // Ask for POST_NOTIFICATIONS at most once when the user initiates a download or enables an episode reminder
    val hasBackgroundTaskForNotif = uiState.manualDownloadRequestCount > 0 || uiState.reminderOptInRequestCount > 0
    LaunchedEffect(hasBackgroundTaskForNotif) {
        if (hasBackgroundTaskForNotif && Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            val alreadyAsked = permPrefs.getBoolean("asked_post_notifications", false)
            if (!alreadyAsked) {
                permPrefs.edit { putBoolean("asked_post_notifications", true) }
                val granted = ContextCompat.checkSelfPermission(
                    context,
                    Manifest.permission.POST_NOTIFICATIONS
                ) == PackageManager.PERMISSION_GRANTED
                if (!granted) {
                    runCatching {
                        notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
                    }
                }
            }
        }
    }

    val scrollStateStore = remember { AuraScrollStateStore() }
    LaunchedEffect(uiState.subScreenStack) {
        val activeKeys = buildSet {
            uiState.subScreenStack.forEach { sub ->
                when (sub) {
                    is SubScreen.Channel -> add("sub:channel:${sub.cate}")
                    is SubScreen.Rankings -> add("sub:rankings")
                    is SubScreen.Topics -> add("sub:topics")
                    is SubScreen.TopicDetail -> add("sub:topic:${sub.topic.slug}")
                    is SubScreen.Tags -> add("sub:tags")
                    is SubScreen.TagDetail -> add("sub:tag:${sub.tag.scrollKey()}")
                    is SubScreen.CommunityPosts -> add("sub:community")
                    is SubScreen.PostDetail -> add("sub:post:${sub.post.id}")
                    is SubScreen.Settings -> add("sub:settings")
                    is SubScreen.Downloads -> add("sub:downloads")
                    is SubScreen.ProfileCollection -> add("sub:collection:${sub.section}")
                    is SubScreen.CreatorProfile -> add("sub:creator:${viewModel.creatorKey(sub.author)}")
                    else -> Unit
                }
            }
        }
        scrollStateStore.retainSubKeys(activeKeys)
    }

    CompositionLocalProvider(
        LocalAuraScrollStates provides scrollStateStore,
        LocalSuppressModalOverlays provides (isAppLocked || activeForcedAd != null || isInPipMode),
        LocalOfflineOnlyMode provides uiState.offlineOnlyMode
    ) {
    AuraStreamTheme(
        themePreference = uiState.themePreference,
        accentColor = uiState.accentColor
    ) {
        val auraColors = LocalAuraColors.current
        val activeSubScreen = uiState.subScreenStack.lastOrNull()
        val isOverVideo = activeSubScreen is SubScreen.ContextFeed ||
            (activeSubScreen == null && uiState.activeTab == PrimaryTab.HOME && uiState.homeCatalog.isNotEmpty())

        LaunchedEffect(isOverVideo) {
            if (!isOverVideo) {
                isCleanViewMode = false
                if (uiState.playbackLocked) {
                    viewModel.setPlaybackLocked(false, silent = true)
                }
            }
        }

        LaunchedEffect(activeSubScreen, uiState.activeTab) {
            isOverlaySheetOpen = false
        }

        // System bar icon contrast is synced below once responsive dock visibility is known

        val currentOrientation = androidx.compose.ui.platform.LocalConfiguration.current.orientation
        val isOrientationLandscape = currentOrientation == Configuration.ORIENTATION_LANDSCAPE
        var isForcedLandscape by rememberSaveable { mutableStateOf(false) }
        val isCcEditorNow = activeSubScreen is SubScreen.CcLayoutEditor
        LaunchedEffect(isOverVideo, isCcEditorNow, isInPipMode, isAppLocked, isMandatoryPublicApiKeyGate) {
            if ((!isOverVideo && !isCcEditorNow) || isInPipMode || isAppLocked || isMandatoryPublicApiKeyGate) {
                if (isForcedLandscape) {
                    isForcedLandscape = false
                    hostActivity?.setVideoLandscapeLocked(locked = false, returnToPortrait = !isInPipMode)
                }
            }
        }

        LaunchedEffect(isForcedLandscape, isOrientationLandscape) {
            if (isForcedLandscape && !isOrientationLandscape) {
                delay(700L)
                isForcedLandscape = false
            }
        }

        // Graceful Back navigation & double-tap exit on Home tab (v0.1.9)
        BackHandler(enabled = true) {
            if (isForcedLandscape && !isOrientationLandscape) {
                isForcedLandscape = false
            }
            when {
                uiState.playbackLocked -> viewModel.setPlaybackLocked(false, silent = false)
                isOverVideo && isCleanViewMode -> isCleanViewMode = false
                isForcedLandscape && isOrientationLandscape -> {
                    isForcedLandscape = false
                    hostActivity?.setVideoLandscapeLocked(locked = false, returnToPortrait = true)
                }
                viewModel.popSubScreen() -> Unit
                uiState.activeTab != PrimaryTab.HOME -> viewModel.selectTab(PrimaryTab.HOME)
                else -> {
                    val now = android.os.SystemClock.elapsedRealtime()
                    if (lastBackPressMs > 0L && (now - lastBackPressMs) in 0L until 2000L) {
                        val act = AppUpdater.findActivity(context)
                        val keepRunningInBg = DownloadForegroundService.hasActiveDownloads() ||
                            viewModel.hasActiveUnpausedDownloads()
                        if (keepRunningInBg && act != null) {
                            viewModel.onAppEnteringBackground(isInPipMode = false)
                            viewModel.showToast("Downloads continuing at full speed in background")
                            act.moveTaskToBack(true)
                        } else {
                            act?.finish()
                        }
                    } else {
                        lastBackPressMs = now
                        val msg = if (DownloadForegroundService.hasActiveDownloads() || viewModel.hasActiveUnpausedDownloads()) {
                            "Press back again to minimize (downloads stay active)"
                        } else {
                            "Press back again to exit"
                        }
                        viewModel.showToast(msg)
                    }
                }
            }
        }

        var isHomeVideoPlaying by remember { mutableStateOf(false) }
        var isContextVideoPlaying by remember { mutableStateOf(false) }
        val isVideoActivelyPlaying = if (activeSubScreen is SubScreen.ContextFeed) {
            isContextVideoPlaying
        } else {
            isHomeVideoPlaying
        }
        LaunchedEffect(isOverVideo) {
            if (!isOverVideo) {
                isHomeVideoPlaying = false
                isContextVideoPlaying = false
            }
        }
        LaunchedEffect(
            hostActivity,
            isOverVideo,
            isVideoActivelyPlaying,
            activeForcedAd,
            uiState.pictureInPictureEnabled,
            isAppLocked,
            isMandatoryPublicApiKeyGate,
            uiState.showApiKeyOnboardingSheet,
            isOverlaySheetOpen,
            isExternalAuthActive,
            isGoogleSignInActive,
            isExternalAdLaunchActive,
            isExternalFlowActive,
            currentOrientation
        ) {
            val externalOverlayActive = isExternalAuthActive ||
                isGoogleSignInActive ||
                isExternalAdLaunchActive ||
                isExternalFlowActive
            hostActivity?.isExternalAuthOrSignInActive = externalOverlayActive
            val canPipNow = uiState.pictureInPictureEnabled &&
                !isAppLocked &&
                !isMandatoryPublicApiKeyGate &&
                !externalOverlayActive &&
                (activeForcedAd != null || (isOverVideo && isVideoActivelyPlaying && !uiState.showApiKeyOnboardingSheet && !isOverlaySheetOpen))
            hostActivity?.syncPipParams(canPipNow)
        }
        DisposableEffect(hostActivity) {
            onDispose {
                hostActivity?.isExternalAuthOrSignInActive = false
                hostActivity?.syncPipParams(false)
            }
        }

        BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
            val isLandscapeNow = maxWidth > maxHeight
            val isCompactLandscape = isLandscapeNow && maxHeight < 500.dp && !isInPipMode
            val isWideScreen = maxWidth >= 720.dp && maxHeight >= 500.dp && !isInPipMode
            val isCcEditorOpen = activeSubScreen is SubScreen.CcLayoutEditor
            val isVideoSceneHidden = isInPipMode || isCcEditorOpen || (isOverVideo && (uiState.playbackLocked || isCleanViewMode))
            val showCompactLandscapeRail = isCompactLandscape && !isOverVideo && !isVideoSceneHidden &&
                activeSubScreen == null
            val showMobileBottomBar = !isInPipMode && !isWideScreen && !isCompactLandscape && !isOverlaySheetOpen && !isVideoSceneHidden &&
                activeSubScreen == null
            val useDarkVideoBars = (isOverVideo || isCcEditorOpen) && !isAppLocked && !isMandatoryPublicApiKeyGate && activeForcedAd == null
            LaunchedEffect(auraColors.isDark, useDarkVideoBars, showMobileBottomBar, isCompactLandscape, uiState.playbackLocked, isCleanViewMode, isOverlaySheetOpen) {
                runCatching {
                    val window = AppUpdater.findActivity(context)?.window
                    if (window != null) {
                        val controller = WindowCompat.getInsetsController(window, window.decorView)
                        controller.isAppearanceLightStatusBars = !auraColors.isDark && !useDarkVideoBars
                        controller.isAppearanceLightNavigationBars = !auraColors.isDark && (!useDarkVideoBars || showMobileBottomBar)
                        if (useDarkVideoBars && !isOverlaySheetOpen && (isCompactLandscape || uiState.playbackLocked || isCleanViewMode)) {
                            controller.systemBarsBehavior = androidx.core.view.WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
                            controller.hide(androidx.core.view.WindowInsetsCompat.Type.systemBars())
                        } else {
                            controller.show(androidx.core.view.WindowInsetsCompat.Type.systemBars())
                        }
                    }
                }
            }
            val activeDownloads = uiState.activeDownloads.values
            val hasFailedDownloads = activeDownloads.any { it.failedReason != null }
            val hasRunningDownloads = activeDownloads.any {
                !uiState.isDownloadQueuePaused &&
                    it.isActivelyDownloading &&
                    it.failedReason == null &&
                    !it.paused &&
                    (it.waitingReason == null || it.waitingReason.startsWith("Generating", ignoreCase = true))
            }
            val hasUnseenEpisodeReleases = uiState.episodeReminders.any { it.hasNewEpisodes }
            val profileBadgeColor: Color? = when {
                activeDownloads.isNotEmpty() && hasFailedDownloads && !hasRunningDownloads -> auraColors.danger
                activeDownloads.isNotEmpty() && uiState.isDownloadQueuePaused -> auraColors.warning
                activeDownloads.isNotEmpty() -> auraColors.accent
                hasUnseenEpisodeReleases -> auraColors.accent
                else -> null
            }

            val isCoveredByForcedAd = activeForcedAd != null && !isAppLocked
            val focusManager = LocalFocusManager.current
            LaunchedEffect(isCoveredByForcedAd) {
                if (isCoveredByForcedAd) {
                    focusManager.clearFocus(force = true)
                }
            }

            Row(
                modifier = Modifier
                    .fillMaxSize()
                    .then(
                        if (isCoveredByForcedAd) {
                            Modifier
                                .clearAndSetSemantics { }
                                .focusProperties {
                                    canFocus = false
                                    onEnter = { cancelFocusChange() }
                                }
                        } else {
                            Modifier
                        }
                    )
            ) {
                // Wide-Screen Sidebar for tablet/foldable layouts; slim left rail on compact landscape browse tabs
                if (isWideScreen && !isVideoSceneHidden && !isInPipMode) {
                    AuraWideSidebar(
                        activeTab = if (activeSubScreen is SubScreen.Downloads) PrimaryTab.PROFILE else uiState.activeTab,
                        isRankingsActive = activeSubScreen is SubScreen.Rankings,
                        userNickname = uiState.userProfile?.nickname ?: "AuraStream",
                        userAvatarSpec = uiState.userProfile?.avatar.orEmpty(),
                        userAvatarColorHex = uiState.userProfile?.avatarColor.orEmpty(),
                        profileBadgeColor = profileBadgeColor,
                        activeDownloadCount = activeDownloads.size,
                        onSelectTab = { tab -> viewModel.selectTab(tab) },
                        onOpenRankings = { viewModel.pushSubScreen(SubScreen.Rankings("hot")) }
                    )
                } else if (showCompactLandscapeRail) {
                    AuraCompactLandscapeRail(
                        activeTab = if (activeSubScreen is SubScreen.Downloads) PrimaryTab.PROFILE else uiState.activeTab,
                        profileBadgeColor = profileBadgeColor,
                        activeDownloadCount = activeDownloads.size,
                        onSelectTab = { tab -> viewModel.selectTab(tab) }
                    )
                }

                Box(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxHeight()
                        .background(auraColors.background)
                ) {
                    val sceneKey = when (val s = activeSubScreen) {
                        is SubScreen.Channel -> "sub:channel:${s.cate}"
                        is SubScreen.Rankings -> "sub:rankings"
                        is SubScreen.Topics -> "sub:topics"
                        is SubScreen.TopicDetail -> "sub:topic:${s.topic.slug}"
                        is SubScreen.Tags -> "sub:tags"
                        is SubScreen.TagDetail -> "sub:tag:${s.tag.scrollKey()}"
                        is SubScreen.CommunityPosts -> "sub:community"
                        is SubScreen.PostDetail -> "sub:post:${s.post.id}"
                        is SubScreen.Settings -> "sub:settings"
                        is SubScreen.CcLayoutEditor -> "sub:cc_editor:${s.previewVideoId}:${s.previewEpNum}"
                        is SubScreen.Downloads -> "sub:downloads"
                        is SubScreen.ProfileCollection -> "sub:profile:${s.section}"
                        is SubScreen.CreatorProfile -> "sub:creator:${s.author.id}:${s.author.name}"
                        is SubScreen.ContextFeed -> "sub:context:${s.sessionId}"
                        null -> "tab:${uiState.activeTab.name}"
                    }
                    val sceneDepth = uiState.subScreenStack.size
                    var lastAdTrackedSceneKey by remember { mutableStateOf<String?>(null) }
                    LaunchedEffect(sceneKey) {
                        val prev = lastAdTrackedSceneKey
                        lastAdTrackedSceneKey = sceneKey
                        if (prev != null && prev != sceneKey && !isOverVideo && !uiState.offlineOnlyMode && !isInPipMode && !isAppLocked && !isMandatoryPublicApiKeyGate) {
                            AuraAdsManager.onMeaningfulNavigation(
                                activity = AuraAdsManager.resolveActiveActivity(context),
                                isVideoScreen = false,
                                isCleanViewOrLocked = isVideoSceneHidden
                            )
                        }
                    }
                    AnimatedContent(
                        targetState = Triple(sceneKey, sceneDepth, activeSubScreen to uiState.activeTab),
                        contentKey = { it.first },
                        transitionSpec = {
                            val fromDepth = initialState.second
                            val toDepth = targetState.second
                            val involvesVideoPlayer =
                                targetState.first.startsWith("sub:context:") ||
                                    initialState.first.startsWith("sub:context:") ||
                                    targetState.first.startsWith("sub:cc_editor:") ||
                                    initialState.first.startsWith("sub:cc_editor:") ||
                                    targetState.first == "tab:HOME" ||
                                    initialState.first == "tab:HOME"
                            when {
                                involvesVideoPlayer -> {
                                    // Avoid two ExoPlayer instances overlapping on decoder/audio hardware
                                    EnterTransition.None togetherWith ExitTransition.None
                                }
                                toDepth > fromDepth -> {
                                    (slideInHorizontally(tween(210)) { full -> full / 5 } + fadeIn(tween(180))) togetherWith
                                        (slideOutHorizontally(tween(210)) { full -> -full / 8 } + fadeOut(tween(140)))
                                }
                                toDepth < fromDepth -> {
                                    (slideInHorizontally(tween(210)) { full -> -full / 6 } + fadeIn(tween(180))) togetherWith
                                        (slideOutHorizontally(tween(210)) { full -> full / 5 } + fadeOut(tween(140)))
                                }
                                else -> {
                                    fadeIn(tween(150)) togetherWith fadeOut(tween(120))
                                }
                            }
                        },
                        label = "aura_navigation_transition"
                    ) { (_, _, targetRoute) ->
                    val targetSub = targetRoute.first
                    val targetTab = targetRoute.second
                    when (val sub = targetSub) {
                        is SubScreen.Channel -> {
                            ChannelDetailScreen(
                                cate = sub.cate,
                                title = sub.title,
                                uiState = uiState,
                                viewModel = viewModel,
                                onBack = { viewModel.popSubScreen() }
                            )
                        }
                        is SubScreen.Rankings -> {
                            RankingsScreen(
                                initialType = sub.initialType,
                                uiState = uiState,
                                viewModel = viewModel,
                                onBack = { viewModel.popSubScreen() }
                            )
                        }
                        is SubScreen.Topics -> {
                            TopicsScreen(
                                uiState = uiState,
                                viewModel = viewModel,
                                onBack = { viewModel.popSubScreen() }
                            )
                        }
                        is SubScreen.TopicDetail -> {
                            TopicDetailScreen(
                                topic = sub.topic,
                                uiState = uiState,
                                viewModel = viewModel,
                                onBack = { viewModel.popSubScreen() }
                            )
                        }
                        is SubScreen.Tags -> {
                            TagsDirectoryScreen(
                                uiState = uiState,
                                viewModel = viewModel,
                                onBack = { viewModel.popSubScreen() }
                            )
                        }
                        is SubScreen.TagDetail -> {
                            TagDetailScreen(
                                tag = sub.tag,
                                uiState = uiState,
                                viewModel = viewModel,
                                onBack = { viewModel.popSubScreen() }
                            )
                        }
                        is SubScreen.CommunityPosts -> {
                            CommunityPostsScreen(
                                uiState = uiState,
                                viewModel = viewModel,
                                onBack = { viewModel.popSubScreen() }
                            )
                        }
                        is SubScreen.PostDetail -> {
                            PostDetailScreen(
                                post = sub.post,
                                uiState = uiState,
                                viewModel = viewModel,
                                onBack = { viewModel.popSubScreen() }
                            )
                        }
                        is SubScreen.Settings -> {
                            SettingsScreen(
                                uiState = uiState,
                                viewModel = viewModel,
                                onBack = { viewModel.popSubScreen() },
                                onLockAppNow = {
                                    appLockManager.resetBackgroundTimer()
                                    isAppLocked = true
                                    lockSessionNonce++
                                }
                            )
                        }
                        is SubScreen.CcLayoutEditor -> {
                            CcLayoutEditorScreen(
                                config = sub,
                                uiState = uiState,
                                viewModel = viewModel,
                                onClose = { viewModel.popSubScreen() }
                            )
                        }
                        is SubScreen.Downloads -> {
                            DownloadsStudioScreen(
                                initialTab = sub.initialTab,
                                uiState = uiState,
                                viewModel = viewModel,
                                onBack = { viewModel.popSubScreen() },
                                onSheetVisibilityChanged = { open -> isOverlaySheetOpen = open }
                            )
                        }
                        is SubScreen.ProfileCollection -> {
                            ProfileCollectionDetailScreen(
                                section = sub.section,
                                uiState = uiState,
                                viewModel = viewModel,
                                onBack = { viewModel.popSubScreen() }
                            )
                        }
                        is SubScreen.CreatorProfile -> {
                            CreatorProfileScreen(
                                author = sub.author,
                                uiState = uiState,
                                viewModel = viewModel,
                                onBack = { viewModel.popSubScreen() }
                            )
                        }
                        is SubScreen.ContextFeed -> {
                            key(sub.sessionId) {
                                HomeFeedScreen(
                                    uiState = uiState,
                                    viewModel = viewModel,
                                    contextItems = sub.items,
                                    contextEpisodeNumbers = sub.fixedEpisodeNumbers,
                                    isOfflineOnlyFeed = sub.offlineOnly,
                                    contextTitle = sub.title,
                                    contextSessionId = sub.sessionId,
                                    initialIndex = sub.initialIndex,
                                    isAppLocked = isAppLocked || isMandatoryPublicApiKeyGate,
                                    hasBottomNavBar = false,
                                    isLandscapeMode = isLandscapeNow,
                                    isCompactLandscape = isCompactLandscape,
                                    onToggleRotate = {
                                        val next = !isLandscapeNow
                                        isForcedLandscape = next
                                        hostActivity?.setVideoLandscapeLocked(locked = next, returnToPortrait = !next)
                                    },
                                    onVideoAspectRatioChanged = { ratio -> hostActivity?.updatePipAspectRatio(ratio) },
                                    onBackFromContext = { viewModel.popSubScreen() },
                                    onSheetVisibilityChanged = { open -> isOverlaySheetOpen = open },
                                    onCleanViewChanged = { clean -> isCleanViewMode = clean },
                                    onPlaybackPipEligibleChanged = { eligible -> isContextVideoPlaying = eligible }
                                )
                            }
                        }
                        null -> {
                            when (targetTab) {
                                PrimaryTab.HOME -> {
                                    HomeFeedScreen(
                                        uiState = uiState,
                                        viewModel = viewModel,
                                        initialIndex = uiState.currentHomeIndex,
                                        isAppLocked = isAppLocked || isMandatoryPublicApiKeyGate,
                                        hasBottomNavBar = !isWideScreen && !isCompactLandscape,
                                        isLandscapeMode = isLandscapeNow,
                                        isCompactLandscape = isCompactLandscape,
                                        onToggleRotate = {
                                            val next = !isLandscapeNow
                                            isForcedLandscape = next
                                            hostActivity?.setVideoLandscapeLocked(locked = next, returnToPortrait = !next)
                                        },
                                        onVideoAspectRatioChanged = { ratio -> hostActivity?.updatePipAspectRatio(ratio) },
                                        onSheetVisibilityChanged = { open -> isOverlaySheetOpen = open },
                                        onCleanViewChanged = { clean -> isCleanViewMode = clean },
                                        onPlaybackPipEligibleChanged = { eligible -> isHomeVideoPlaying = eligible }
                                    )
                                }
                                PrimaryTab.CATEGORIES -> {
                                    CategoriesScreen(
                                        uiState = uiState,
                                        viewModel = viewModel
                                    )
                                }
                                PrimaryTab.SEARCH -> {
                                    SearchScreen(
                                        uiState = uiState,
                                        viewModel = viewModel
                                    )
                                }
                                PrimaryTab.PROFILE -> {
                                    ProfileScreen(
                                        uiState = uiState,
                                        viewModel = viewModel,
                                        initialTab = ProfileCollectionTab.FAVORITES,
                                        onSheetVisibilityChanged = { open -> isOverlaySheetOpen = open },
                                        onConnectGoogleAccount = onConnectGoogleAccount,
                                        onSignOutSession = onSignOutSession
                                    )
                                }
                            }
                        }
                    }
                    }

                    // Floating Capsule Bottom Navigation Bar with ambient download queue status
                    if (showMobileBottomBar) {
                        val highlightedTab = if (activeSubScreen is SubScreen.Downloads) {
                            PrimaryTab.PROFILE
                        } else {
                            uiState.activeTab
                        }
                        if (isOverVideo) {
                            AuraBottomNavBar(
                                activeTab = highlightedTab,
                                isVideoOverlay = true,
                                profileBadgeColor = profileBadgeColor,
                                activeDownloadCount = activeDownloads.size,
                                onSelectTab = { tab -> viewModel.selectTab(tab) },
                                modifier = Modifier
                                    .align(Alignment.BottomCenter)
                                    .fillMaxWidth()
                            )
                        } else {
                            val bottomDockScrim = remember(auraColors.background) {
                                Brush.verticalGradient(
                                    0.0f to Color.Transparent,
                                    0.42f to auraColors.background.copy(alpha = 0.88f),
                                    1.0f to auraColors.background.copy(alpha = 0.98f)
                                )
                            }
                            Box(
                                modifier = Modifier
                                    .align(Alignment.BottomCenter)
                                    .fillMaxWidth()
                                    .background(bottomDockScrim),
                                contentAlignment = Alignment.BottomCenter
                            ) {
                                AuraBottomNavBar(
                                    activeTab = highlightedTab,
                                    isVideoOverlay = false,
                                    profileBadgeColor = profileBadgeColor,
                                    activeDownloadCount = activeDownloads.size,
                                    onSelectTab = { tab -> viewModel.selectTab(tab) },
                                    modifier = Modifier
                                        .widthIn(max = 520.dp)
                                        .navigationBarsPadding()
                                        .padding(horizontal = 14.dp, vertical = 10.dp)
                                )
                            }
                        }
                    }

                    if (!isInPipMode) {
                        ToastOverlay(
                            message = uiState.toastMessage,
                            modifier = Modifier
                                .align(Alignment.BottomCenter)
                                .navigationBarsPadding()
                                .padding(bottom = if (showMobileBottomBar) (if (isOverVideo) 72.dp else 88.dp) else 18.dp)
                        )
                    }
                }
            }

            if ((uiState.showApiKeyOnboardingSheet || isMandatoryPublicApiKeyGate) &&
                !isAppLocked &&
                !isInPipMode &&
                activeForcedAd == null &&
                !isExternalAuthActive &&
                !isGoogleSignInActive
            ) {
                ApiKeyOnboardingDialog(
                    snapshot = apiKeyPool,
                    authMode = uiState.authMode,
                    isMandatory = isMandatoryPublicApiKeyGate,
                    isVerifyingKeys = uiState.isVerifyingNewApiKeys,
                    verifyFeedbackError = uiState.lastApiKeyVerifyError,
                    hasOfflineDownloads = uiState.offlineEpisodes.isNotEmpty(),
                    onUseOfflineMode = {
                        viewModel.setOfflineOnlyMode(true)
                        viewModel.dismissApiKeyOnboarding()
                        viewModel.pushSubScreen(SubScreen.Downloads(0))
                    },
                    onClearVerifyError = { viewModel.clearApiKeyVerifyError() },
                    onAddAndVerifyKeys = { raw, label -> viewModel.addGeminiApiKeys(raw, label) },
                    onSignInToUnlock = {
                        if (!isMandatoryPublicApiKeyGate) {
                            viewModel.dismissApiKeyOnboarding()
                        }
                        onConnectGoogleAccount()
                    },
                    onDismiss = {
                        if (!isMandatoryPublicApiKeyGate) {
                            viewModel.dismissApiKeyOnboarding()
                        }
                    }
                )
            }

            if (isInPipMode && !isOverVideo && activeForcedAd == null) {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .background(Color(0xFF07090F)),
                    contentAlignment = Alignment.Center
                ) {
                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        Text(
                            text = "AuraStream",
                            color = Color.White,
                            fontSize = 15.sp,
                            fontWeight = FontWeight.Bold
                        )
                        Text(
                            text = "Tap to return",
                            color = Color.White.copy(alpha = 0.72f),
                            fontSize = 12.sp
                        )
                    }
                }
            }

            val currentForcedAd = activeForcedAd
            if (currentForcedAd != null && !isAppLocked) {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .zIndex(10f)
                ) {
                    AuraForcedAdBreakOverlay(
                        state = currentForcedAd,
                        isInPipMode = isInPipMode
                    )
                }
            }

            if (isAppLocked) {
                Dialog(
                    onDismissRequest = { hostActivity?.moveTaskToBack(true) },
                    properties = DialogProperties(
                        usePlatformDefaultWidth = false,
                        decorFitsSystemWindows = false,
                        dismissOnBackPress = true,
                        dismissOnClickOutside = false
                    )
                ) {
                    val dialogView = LocalView.current
                    SideEffect {
                        val dialogWindow = (dialogView.parent as? DialogWindowProvider)?.window
                        if (dialogWindow != null) {
                            dialogWindow.setDimAmount(0f)
                            dialogWindow.clearFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND)
                            val controller = WindowCompat.getInsetsController(dialogWindow, dialogWindow.decorView)
                            controller.isAppearanceLightStatusBars = !auraColors.isDark
                            controller.isAppearanceLightNavigationBars = !auraColors.isDark
                        }
                    }
                    AppLockOverlay(
                        lockManager = appLockManager,
                        lockSessionNonce = lockSessionNonce,
                        onUnlocked = {
                            appLockManager.resetBackgroundTimer()
                            isExternalAuthActive = false
                            isAppLocked = false
                        },
                        onExternalAuthActiveChanged = { active ->
                            isExternalAuthActive = active
                        }
                    )
                }
            }
        }
    }
    }
}

internal class SessionStoreHolderViewModel : ViewModel() {
    private var activeKey: String? = null
    private var store: ViewModelStore? = null

    fun getOrCreateStore(accountKey: String): ViewModelStore {
        val current = store
        if (current != null && activeKey == accountKey) {
            return current
        }
        current?.clear()
        val created = ViewModelStore()
        activeKey = accountKey
        store = created
        return created
    }

    fun clearStore() {
        store?.clear()
        store = null
        activeKey = null
    }

    override fun onCleared() {
        clearStore()
        super.onCleared()
    }
}

private data class NavTabItem(
    val tab: PrimaryTab,
    val labelRes: Int,
    val selectedIcon: ImageVector,
    val unselectedIcon: ImageVector,
    val testTag: String
)

private val BOTTOM_NAV_ITEMS = listOf(
    NavTabItem(PrimaryTab.HOME, R.string.nav_home, Icons.Rounded.Home, Icons.Outlined.Home, "nav_tab_home"),
    NavTabItem(PrimaryTab.SEARCH, R.string.nav_search, Icons.Rounded.Search, Icons.Outlined.Search, "nav_tab_search"),
    NavTabItem(PrimaryTab.CATEGORIES, R.string.nav_categories, Icons.Rounded.Explore, Icons.Outlined.Explore, "nav_tab_categories"),
    NavTabItem(PrimaryTab.PROFILE, R.string.nav_profile, Icons.Rounded.Person, Icons.Outlined.Person, "nav_tab_profile")
)

@Composable
private fun NavTabBadgeOverlay(
    badgeColor: Color,
    downloadCount: Int,
    borderColor: Color
) {
    val auraColors = LocalAuraColors.current
    val badgeTextColor = if (badgeColor == auraColors.warning) auraColors.onWarning else Color.White
    if (downloadCount > 0) {
        val countLabel = if (downloadCount > 9) "9+" else downloadCount.toString()
        Box(
            modifier = Modifier
                .offset(x = 7.dp, y = (-4).dp)
                .defaultMinSize(minWidth = 15.dp, minHeight = 15.dp)
                .clip(RoundedCornerShape(50))
                .background(badgeColor)
                .border(1.1.dp, borderColor, RoundedCornerShape(50))
                .padding(horizontal = 3.5.dp),
            contentAlignment = Alignment.Center
        ) {
            Text(
                text = countLabel,
                fontSize = 8.5.sp,
                lineHeight = 10.sp,
                fontWeight = FontWeight.ExtraBold,
                color = badgeTextColor,
                maxLines = 1
            )
        }
    } else {
        Box(
            modifier = Modifier
                .offset(x = 3.dp, y = (-1).dp)
                .size(7.5.dp)
                .clip(CircleShape)
                .background(badgeColor)
                .border(1.dp, borderColor, CircleShape)
        )
    }
}

@Composable
private fun AuraBottomNavBar(
    activeTab: PrimaryTab,
    isVideoOverlay: Boolean,
    onSelectTab: (PrimaryTab) -> Unit,
    modifier: Modifier = Modifier,
    profileBadgeColor: Color? = null,
    activeDownloadCount: Int = 0
) {
    val auraColors = LocalAuraColors.current
    val haptic = LocalHapticFeedback.current
    val navItems = BOTTOM_NAV_ITEMS

    if (isVideoOverlay) {
        val useLightDock = !auraColors.isDark
        val dockBg = if (useLightDock) DockColors.LightOverlay else DockColors.DarkOverlay
        val dividerColor = if (useLightDock) auraColors.accent.copy(alpha = 0.18f) else Color.White.copy(alpha = 0.11f)
        Column(
            modifier = modifier
                .fillMaxWidth()
                .background(dockBg)
                .navigationBarsPadding()
        ) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(0.85.dp)
                    .background(dividerColor)
            )
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(58.dp)
                    .padding(horizontal = 8.dp),
                horizontalArrangement = Arrangement.SpaceEvenly,
                verticalAlignment = Alignment.CenterVertically
            ) {
                navItems.forEach { item ->
                    val selected = activeTab == item.tab
                    val contentTint by animateColorAsState(
                        targetValue = when {
                            useLightDock && selected -> auraColors.accent
                            useLightDock -> auraColors.textSecondary
                            selected -> Color.White
                            else -> Color.White.copy(alpha = 0.56f)
                        },
                        animationSpec = tween(170),
                        label = "video_nav_tint"
                    )
                    val indicatorWidth by animateDpAsState(
                        targetValue = if (selected) 26.dp else 0.dp,
                        animationSpec = spring(dampingRatio = Spring.DampingRatioMediumBouncy, stiffness = Spring.StiffnessMedium),
                        label = "video_nav_indicator_width"
                    )
                    val iconScale by animateFloatAsState(
                        targetValue = if (selected) 1.09f else 1f,
                        animationSpec = spring(dampingRatio = Spring.DampingRatioMediumBouncy, stiffness = Spring.StiffnessMedium),
                        label = "video_nav_icon_scale"
                    )
                    Column(
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxHeight()
                            .semantics {
                                role = Role.Tab
                                this.selected = selected
                            }
                            .clickable {
                                if (!selected) haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                onSelectTab(item.tab)
                            }
                            .testTag(item.testTag),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.Center
                    ) {
                        Box(
                            modifier = Modifier
                                .height(3.dp)
                                .width(indicatorWidth)
                                .clip(RoundedCornerShape(50))
                                .background(
                                    if (useLightDock) auraColors.accent else auraColors.accent.copy(alpha = 0.92f)
                                )
                        )
                        Spacer(modifier = Modifier.height(4.dp))
                        val itemLabel = stringResource(item.labelRes)
                        Box(contentAlignment = Alignment.TopEnd) {
                            Icon(
                                imageVector = if (selected) item.selectedIcon else item.unselectedIcon,
                                contentDescription = itemLabel,
                                tint = contentTint,
                                modifier = Modifier
                                    .size(22.dp)
                                    .graphicsLayer {
                                        scaleX = iconScale
                                        scaleY = iconScale
                                    }
                            )
                            if (item.tab == PrimaryTab.PROFILE && profileBadgeColor != null) {
                                NavTabBadgeOverlay(
                                    badgeColor = profileBadgeColor,
                                    downloadCount = activeDownloadCount,
                                    borderColor = dockBg
                                )
                            }
                        }
                        Spacer(modifier = Modifier.height(2.5.dp))
                        Text(
                            text = itemLabel,
                            style = MaterialTheme.typography.labelSmall,
                            fontSize = 10.5.sp,
                            fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                            color = contentTint,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
            }
        }
        return
    }

    val useDarkDock = auraColors.isDark
    val capsuleBg = if (useDarkDock) auraColors.surface1.copy(alpha = 0.97f) else DockColors.LightCapsule
    val capsuleBorder = if (useDarkDock) {
        Color.White.copy(alpha = 0.12f)
    } else {
        auraColors.accent.copy(alpha = 0.18f)
    }
    val activePillBrush = remember(auraColors.accent, useDarkDock) {
        if (useDarkDock) {
            Brush.verticalGradient(
                listOf(
                    auraColors.accent.copy(alpha = 0.30f),
                    auraColors.accent.copy(alpha = 0.16f)
                )
            )
        } else {
            Brush.verticalGradient(
                listOf(
                    auraColors.accent.copy(alpha = 0.16f),
                    auraColors.accent.copy(alpha = 0.08f)
                )
            )
        }
    }

    androidx.compose.material3.Surface(
        modifier = modifier.fillMaxWidth(),
        shape = RoundedCornerShape(30.dp),
        color = capsuleBg,
        shadowElevation = if (useDarkDock) 8.dp else 12.dp
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .border(0.9.dp, capsuleBorder, RoundedCornerShape(30.dp))
                .padding(horizontal = 7.dp, vertical = 5.5.dp),
            horizontalArrangement = Arrangement.spacedBy(4.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            navItems.forEach { item ->
                val selected = activeTab == item.tab
                val contentTint by animateColorAsState(
                    targetValue = when {
                        selected && useDarkDock -> Color.White
                        selected -> auraColors.accent
                        useDarkDock -> Color.White.copy(alpha = 0.68f)
                        else -> auraColors.textSecondary
                    },
                    animationSpec = tween(180),
                    label = "dock_pill_tint"
                )
                val iconScale by animateFloatAsState(
                    targetValue = if (selected) 1.09f else 1f,
                    animationSpec = spring(dampingRatio = Spring.DampingRatioMediumBouncy, stiffness = Spring.StiffnessMedium),
                    label = "dock_pill_icon_scale"
                )
                val pillBorderColor by animateColorAsState(
                    targetValue = if (selected) {
                        auraColors.accent.copy(alpha = if (useDarkDock) 0.42f else 0.28f)
                    } else {
                        Color.Transparent
                    },
                    animationSpec = tween(180),
                    label = "dock_pill_border"
                )

                Column(
                    modifier = Modifier
                        .weight(1f)
                        .heightIn(min = 52.dp)
                        .clip(RoundedCornerShape(24.dp))
                        .then(
                            if (selected) {
                                Modifier
                                    .background(activePillBrush)
                                    .border(0.8.dp, pillBorderColor, RoundedCornerShape(24.dp))
                            } else {
                                Modifier
                            }
                        )
                        .semantics {
                            role = Role.Tab
                            this.selected = selected
                        }
                        .clickable {
                            if (!selected) haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                            onSelectTab(item.tab)
                        }
                        .padding(vertical = 7.dp)
                        .testTag(item.testTag),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.Center
                ) {
                    val itemLabel = stringResource(item.labelRes)
                    Box(contentAlignment = Alignment.TopEnd) {
                        Icon(
                            imageVector = if (selected) item.selectedIcon else item.unselectedIcon,
                            contentDescription = itemLabel,
                            tint = contentTint,
                            modifier = Modifier
                                .size(22.dp)
                                .graphicsLayer {
                                    scaleX = iconScale
                                    scaleY = iconScale
                                }
                        )
                        if (item.tab == PrimaryTab.PROFILE && profileBadgeColor != null) {
                            NavTabBadgeOverlay(
                                badgeColor = profileBadgeColor,
                                downloadCount = activeDownloadCount,
                                borderColor = capsuleBg
                            )
                        }
                    }
                    Spacer(modifier = Modifier.height(3.dp))
                    Text(
                        text = itemLabel,
                        style = MaterialTheme.typography.labelMedium,
                        fontSize = 11.sp,
                        fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                        color = contentTint,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
        }
    }
}

@Composable
private fun AuraCompactLandscapeRail(
    activeTab: PrimaryTab,
    onSelectTab: (PrimaryTab) -> Unit,
    profileBadgeColor: Color? = null,
    activeDownloadCount: Int = 0
) {
    val auraColors = LocalAuraColors.current
    val haptic = LocalHapticFeedback.current
    Row(modifier = Modifier.fillMaxHeight()) {
        Column(
            modifier = Modifier
                .fillMaxHeight()
                .background(auraColors.surface1)
                .windowInsetsPadding(WindowInsets.displayCutout.only(WindowInsetsSides.Start))
                .statusBarsPadding()
                .windowInsetsPadding(WindowInsets.navigationBars.only(WindowInsetsSides.Vertical + WindowInsetsSides.Start))
                .width(76.dp)
                .verticalScroll(rememberScrollState())
                .padding(vertical = 8.dp, horizontal = 4.dp),
            verticalArrangement = Arrangement.SpaceEvenly,
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            BOTTOM_NAV_ITEMS.forEach { item ->
                val selected = activeTab == item.tab
                val contentTint = if (selected) auraColors.accent else auraColors.textSecondary
                val itemLabel = stringResource(item.labelRes)
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 52.dp)
                        .clip(RoundedCornerShape(14.dp))
                        .then(
                            if (selected) {
                                Modifier
                                    .background(auraColors.accentSoft)
                                    .border(0.8.dp, auraColors.accent.copy(alpha = 0.40f), RoundedCornerShape(14.dp))
                            } else {
                                Modifier
                            }
                        )
                        .semantics {
                            role = Role.Tab
                            this.selected = selected
                        }
                        .clickable {
                            if (!selected) haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                            onSelectTab(item.tab)
                        }
                        .padding(vertical = 6.dp, horizontal = 2.dp)
                        .testTag(item.testTag),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.Center
                ) {
                    Box(contentAlignment = Alignment.TopEnd) {
                        Icon(
                            imageVector = if (selected) item.selectedIcon else item.unselectedIcon,
                            contentDescription = itemLabel,
                            tint = contentTint,
                            modifier = Modifier.size(20.dp)
                        )
                        if (item.tab == PrimaryTab.PROFILE && profileBadgeColor != null) {
                            NavTabBadgeOverlay(
                                badgeColor = profileBadgeColor,
                                downloadCount = activeDownloadCount,
                                borderColor = if (selected) auraColors.accentSoft else auraColors.surface1
                            )
                        }
                    }
                    Spacer(modifier = Modifier.height(2.dp))
                    Text(
                        text = itemLabel,
                        style = MaterialTheme.typography.labelSmall,
                        fontSize = 10.sp,
                        fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                        color = contentTint,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
        }
        Box(
            modifier = Modifier
                .width(0.8.dp)
                .fillMaxHeight()
                .background(auraColors.borderSubtle)
        )
    }
}

internal fun resolveOrientationTarget(locked: Boolean, returnToPortrait: Boolean): Int {
    return when {
        locked -> android.content.pm.ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
        returnToPortrait -> android.content.pm.ActivityInfo.SCREEN_ORIENTATION_SENSOR_PORTRAIT
        else -> android.content.pm.ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
    }
}

@Composable
private fun AuraWideSidebar(
    activeTab: PrimaryTab,
    isRankingsActive: Boolean,
    userNickname: String,
    userAvatarSpec: String = "",
    userAvatarColorHex: String = "",
    profileBadgeColor: Color? = null,
    activeDownloadCount: Int = 0,
    onSelectTab: (PrimaryTab) -> Unit,
    onOpenRankings: () -> Unit
) {
    val auraColors = LocalAuraColors.current
    val isSearchSelected = !isRankingsActive && activeTab == PrimaryTab.SEARCH

    Row(modifier = Modifier.width(232.dp).fillMaxHeight()) {
    BoxWithConstraints(
        modifier = Modifier
            .weight(1f)
            .fillMaxHeight()
            .background(auraColors.surface1)
            .windowInsetsPadding(WindowInsets.displayCutout.only(WindowInsetsSides.Start))
            .statusBarsPadding()
            .navigationBarsPadding()
    ) {
        val compactHeight = maxHeight < 500.dp
        val verticalPad = if (compactHeight) 8.dp else 14.dp
        val sectionGap = if (compactHeight) 8.dp else 14.dp

        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(horizontal = 12.dp, vertical = verticalPad)
        ) {
            // Brand Header
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.padding(horizontal = 6.dp, vertical = if (compactHeight) 2.dp else 4.dp)
            ) {
                Box(
                    modifier = Modifier
                        .size(if (compactHeight) 28.dp else 32.dp)
                        .clip(RoundedCornerShape(10.dp))
                        .border(1.dp, auraColors.accent.copy(alpha = 0.35f), RoundedCornerShape(10.dp))
                ) {
                    Image(
                        painter = painterResource(id = R.drawable.aura_logo),
                        contentDescription = "AuraStream",
                        modifier = Modifier.fillMaxSize()
                    )
                }
                Spacer(modifier = Modifier.width(10.dp))
                Column {
                    Text(
                        text = "AuraStream",
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.ExtraBold,
                        color = auraColors.textPrimary
                    )
                    if (!compactHeight) {
                        Text(
                            text = "Short Drama Cinema",
                            style = MaterialTheme.typography.labelSmall,
                            fontSize = 10.sp,
                            color = auraColors.textMuted
                        )
                    }
                }
            }

            Spacer(modifier = Modifier.height(sectionGap))

            // Scrollable navigation body so the bottom profile card NEVER clips on compact landscape heights
            Column(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState())
            ) {
                // Sidebar Search Trigger Pill with active state highlight
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 48.dp)
                        .clip(RoundedCornerShape(14.dp))
                        .background(if (isSearchSelected) auraColors.accentSoft else auraColors.surface2)
                        .border(
                            width = if (isSearchSelected) 0.9.dp else 0.6.dp,
                            color = if (isSearchSelected) auraColors.accent.copy(alpha = 0.45f) else auraColors.borderSubtle,
                            shape = RoundedCornerShape(14.dp)
                        )
                        .clickable { onSelectTab(PrimaryTab.SEARCH) }
                        .padding(horizontal = 12.dp, vertical = if (compactHeight) 8.dp else 10.dp)
                        .testTag("nav_tab_search"),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(
                        imageVector = if (isSearchSelected) Icons.Rounded.Search else Icons.Outlined.Search,
                        contentDescription = "Search",
                        tint = if (isSearchSelected) auraColors.accent else auraColors.textMuted,
                        modifier = Modifier.size(18.dp)
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(
                        text = "Search dramas...",
                        style = MaterialTheme.typography.bodySmall,
                        fontWeight = if (isSearchSelected) FontWeight.Bold else FontWeight.Medium,
                        color = if (isSearchSelected) auraColors.accent else auraColors.textMuted,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }

                Spacer(modifier = Modifier.height(sectionGap))

                val homeSelected = !isRankingsActive && activeTab == PrimaryTab.HOME
                val categoriesSelected = !isRankingsActive && activeTab == PrimaryTab.CATEGORIES
                val profileSelected = !isRankingsActive && activeTab == PrimaryTab.PROFILE

                SidebarNavRow(
                    icon = if (homeSelected) Icons.Rounded.Home else Icons.Outlined.Home,
                    label = "Home",
                    selected = homeSelected,
                    compact = compactHeight,
                    testTag = "nav_tab_home",
                    onClick = { onSelectTab(PrimaryTab.HOME) }
                )
                SidebarNavRow(
                    icon = if (categoriesSelected) Icons.Rounded.Explore else Icons.Outlined.Explore,
                    label = "Categories",
                    selected = categoriesSelected,
                    compact = compactHeight,
                    testTag = "nav_tab_categories",
                    onClick = { onSelectTab(PrimaryTab.CATEGORIES) }
                )
                SidebarNavRow(
                    icon = if (profileSelected) Icons.Rounded.Person else Icons.Outlined.Person,
                    label = "Profile",
                    selected = profileSelected,
                    badgeColor = profileBadgeColor,
                    badgeCount = activeDownloadCount,
                    compact = compactHeight,
                    testTag = "nav_tab_profile",
                    onClick = { onSelectTab(PrimaryTab.PROFILE) }
                )
                SidebarNavRow(
                    icon = if (isRankingsActive) Icons.Rounded.EmojiEvents else Icons.Outlined.EmojiEvents,
                    label = "Rankings",
                    selected = isRankingsActive,
                    compact = compactHeight,
                    testTag = "nav_tab_rankings",
                    onClick = onOpenRankings
                )
            }

            Spacer(modifier = Modifier.height(if (compactHeight) 6.dp else 10.dp))

            // Pinned Bottom User Footer synced with Profile Avatar customization
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 50.dp)
                    .clip(RoundedCornerShape(16.dp))
                    .background(auraColors.surface2.copy(alpha = 0.72f))
                    .border(0.6.dp, auraColors.borderSubtle, RoundedCornerShape(16.dp))
                    .clickable { onSelectTab(PrimaryTab.PROFILE) }
                    .padding(horizontal = 10.dp, vertical = if (compactHeight) 6.dp else 8.dp)
                    .testTag("sidebar_user_footer"),
                verticalAlignment = Alignment.CenterVertically
            ) {
                AuraProfileAvatar(
                    displayName = userNickname,
                    avatarSpec = userAvatarSpec,
                    avatarColorHex = userAvatarColorHex,
                    size = if (compactHeight) 32.dp else 36.dp
                )
                Spacer(modifier = Modifier.width(10.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = userNickname,
                        style = MaterialTheme.typography.labelLarge,
                        fontWeight = FontWeight.Bold,
                        color = auraColors.textPrimary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Text(
                        text = "Created by AAA",
                        style = MaterialTheme.typography.labelSmall,
                        color = auraColors.textMuted,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
        }
    }
    VerticalDivider(thickness = 0.6.dp, color = auraColors.borderSubtle)
    }
}

@Composable
private fun SidebarNavRow(
    icon: ImageVector,
    label: String,
    selected: Boolean,
    badgeColor: Color? = null,
    badgeCount: Int = 0,
    compact: Boolean = false,
    testTag: String,
    onClick: () -> Unit
) {
    val auraColors = LocalAuraColors.current
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = if (compact) 1.5.dp else 2.5.dp)
            .heightIn(min = 48.dp)
            .clip(RoundedCornerShape(12.dp))
            .background(if (selected) auraColors.accentSoft else Color.Transparent)
            .border(
                width = if (selected) 0.8.dp else 0.dp,
                color = if (selected) auraColors.accent.copy(alpha = 0.36f) else Color.Transparent,
                shape = RoundedCornerShape(12.dp)
            )
            .clickable(onClick = onClick)
            .semantics {
                role = Role.Tab
                this.selected = selected
            }
            .padding(horizontal = 11.dp, vertical = if (compact) 8.dp else 10.dp)
            .testTag(testTag),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Icon(
            imageVector = icon,
            contentDescription = label,
            tint = if (selected) auraColors.accent else auraColors.textMuted,
            modifier = Modifier.size(20.dp)
        )
        Spacer(modifier = Modifier.width(12.dp))
        Text(
            text = label,
            style = MaterialTheme.typography.titleSmall,
            fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
            color = if (selected) auraColors.textPrimary else auraColors.textSecondary,
            modifier = Modifier.weight(1f)
        )
        if (badgeColor != null) {
            val badgeTextColor = if (badgeColor == auraColors.warning) auraColors.onWarning else Color.White
            if (badgeCount > 0) {
                Box(
                    modifier = Modifier
                        .defaultMinSize(minWidth = 20.dp, minHeight = 18.dp)
                        .clip(RoundedCornerShape(50))
                        .background(badgeColor)
                        .padding(horizontal = 5.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        text = if (badgeCount > 99) "99+" else badgeCount.toString(),
                        fontSize = 10.sp,
                        fontWeight = FontWeight.Bold,
                        color = badgeTextColor,
                        maxLines = 1
                    )
                }
            } else {
                Box(
                    modifier = Modifier
                        .size(8.dp)
                        .clip(CircleShape)
                        .background(badgeColor)
                )
            }
        }
    }
}
