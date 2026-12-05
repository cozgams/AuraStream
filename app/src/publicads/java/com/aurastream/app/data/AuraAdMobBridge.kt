package com.aurastream.app.data

import android.app.Activity
import android.content.Context
import android.graphics.Color as AndroidColor
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Handler
import android.os.Looper
import android.text.TextUtils
import android.util.Log
import android.util.TypedValue
import android.view.Gravity
import android.view.ViewGroup
import android.widget.Button
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.aurastream.app.ui.theme.LocalAuraColors
import com.google.android.gms.ads.AdError
import com.google.android.gms.ads.AdListener
import com.google.android.gms.ads.AdLoader
import com.google.android.gms.ads.AdRequest
import com.google.android.gms.ads.AdSize
import com.google.android.gms.ads.AdView
import com.google.android.gms.ads.FullScreenContentCallback
import com.google.android.gms.ads.LoadAdError
import com.google.android.gms.ads.MobileAds
import com.google.android.gms.ads.initialization.AdapterStatus
import com.google.android.gms.ads.interstitial.InterstitialAd
import com.google.android.gms.ads.interstitial.InterstitialAdLoadCallback
import com.google.android.gms.ads.nativead.AdChoicesView
import com.google.android.gms.ads.nativead.NativeAd
import com.google.android.gms.ads.nativead.NativeAdOptions
import com.google.android.gms.ads.nativead.NativeAdView
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

/**
 * Google Mobile Ads (AdMob) SDK bridge compiled exclusively into the Public Edition
 * (`com.aurastream.publicapp`).
 *
 * Initializes MobileAds off the main thread before any banner, native, or interstitial request
 * executes, renders standard anchored adaptive banners with explicit height synchronization,
 * places Native AdChoices cleanly without overlapping the CTA button, schedules resilient
 * interstitial retries, and logs/exposes live LoadAdError diagnostics.
 *
 * This App Created by AAA. All rights reserved.
 */
object AuraAdMobBridge {
    private const val TAG = "AuraAdMob"
    const val isSdkAvailable: Boolean = true
    private const val AD_LOAD_STALL_TIMEOUT_MS: Long = 6_000L
    private const val INTERSTITIAL_RETRY_DELAY_MS: Long = 45_000L

    private val sdkInitStarted = AtomicBoolean(false)
    private val sdkReady = AtomicBoolean(false)
    private val _sdkReadyFlow = MutableStateFlow(false)
    private val sdkReadyFlow = _sdkReadyFlow.asStateFlow()

    private val interstitialLoading = AtomicBoolean(false)
    private val bgScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val mainHandler = Handler(Looper.getMainLooper())

    private val cachedInterstitialRef = AtomicReference<InterstitialAd?>(null)
    private var interstitialRetryJob: Job? = null

    @Volatile
    private var sdkInitStatus: String = "Pending"

    @Volatile
    private var lastBannerStatus: String = "Idle"

    @Volatile
    private var lastNativeStatus: String = "Idle"

    @Volatile
    private var lastInterstitialStatus: String = "Idle"

    private fun formatLoadError(error: LoadAdError): String {
        val label = when (error.code) {
            AdRequest.ERROR_CODE_INTERNAL_ERROR -> "Internal error"
            AdRequest.ERROR_CODE_INVALID_REQUEST -> "Invalid request/unit"
            AdRequest.ERROR_CODE_NETWORK_ERROR -> "Network error"
            AdRequest.ERROR_CODE_NO_FILL -> "No fill"
            AdRequest.ERROR_CODE_APP_ID_MISSING -> "App ID missing"
            AdRequest.ERROR_CODE_REQUEST_ID_MISMATCH -> "Request mismatch"
            else -> error.message.ifBlank { "Load failed" }
        }
        return "$label (code ${error.code})"
    }

    private const val SDK_INIT_WATCHDOG_MS: Long = 12_000L

    fun initialize(context: Context, appId: String) {
        if (!AuraAdsManager.isValidAdMobAppId(appId)) {
            sdkInitStatus = "Invalid App ID"
            return
        }
        if (sdkReady.get()) return
        if (!sdkInitStarted.compareAndSet(false, true)) return
        val appCtx = context.applicationContext
        sdkInitStatus = "Initializing"
        bgScope.launch {
            launch {
                delay(SDK_INIT_WATCHDOG_MS)
                if (!sdkReady.get() && sdkInitStarted.compareAndSet(true, false)) {
                    if (sdkInitStatus == "Initializing") {
                        sdkInitStatus = "Init timeout (retry)"
                    }
                    Log.w(TAG, "MobileAds.initialize timed out; reset gate for retry")
                }
            }
            runCatching {
                MobileAds.initialize(appCtx) { initStatus ->
                    val notReadyAdapters = initStatus.adapterStatusMap.entries
                        .filter { it.value.initializationState != AdapterStatus.State.READY }
                        .joinToString { "${it.key}:${it.value.initializationState}" }
                    if (notReadyAdapters.isNotEmpty()) {
                        Log.w(TAG, "MobileAds adapters not ready yet: $notReadyAdapters")
                    }
                    sdkReady.set(true)
                    _sdkReadyFlow.value = true
                    sdkInitStatus = "Ready"
                    val unitId = AuraAdsManager.admobInterstitialUnitId
                    if (AuraAdsManager.isValidAdUnitId(unitId)) {
                        preloadInterstitial(appCtx, unitId)
                    }
                }
            }.onFailure { err ->
                Log.w(TAG, "MobileAds.initialize failed: ${err.message}")
                sdkInitStatus = "Init failed: ${err.message ?: "error"}"
                sdkInitStarted.set(false)
            }
        }
    }

    fun preloadInterstitial(context: Context, unitId: String) {
        if (!AuraAdsManager.isValidAdUnitId(unitId)) return
        val appCtx = context.applicationContext
        if (!sdkReady.get()) {
            initialize(appCtx, AuraAdsManager.admobAppId)
            return
        }
        if (cachedInterstitialRef.get() != null) return
        if (!interstitialLoading.compareAndSet(false, true)) return
        lastInterstitialStatus = "Loading"
        mainHandler.post {
            runCatching {
                InterstitialAd.load(
                    appCtx,
                    unitId,
                    AdRequest.Builder().build(),
                    object : InterstitialAdLoadCallback() {
                        override fun onAdLoaded(ad: InterstitialAd) {
                            interstitialLoading.set(false)
                            interstitialRetryJob?.cancel()
                            cachedInterstitialRef.set(ad)
                            lastInterstitialStatus = "Loaded"
                            AuraAdsManager.recordProviderSuccess(AdProvider.ADMOB_INTERSTITIAL)
                        }

                        override fun onAdFailedToLoad(error: LoadAdError) {
                            interstitialLoading.set(false)
                            cachedInterstitialRef.set(null)
                            lastInterstitialStatus = formatLoadError(error)
                            Log.w(TAG, "Interstitial failed (code=${error.code}): ${error.message}")
                            AuraAdsManager.recordProviderFailure(AdProvider.ADMOB_INTERSTITIAL)
                            scheduleInterstitialRetry(appCtx, unitId)
                        }
                    }
                )
            }.onFailure { err ->
                interstitialLoading.set(false)
                lastInterstitialStatus = err.message ?: "Load exception"
                Log.w(TAG, "Interstitial load threw: ${err.message}")
                AuraAdsManager.recordProviderFailure(AdProvider.ADMOB_INTERSTITIAL)
                scheduleInterstitialRetry(appCtx, unitId)
            }
        }
    }

    private fun scheduleInterstitialRetry(appContext: Context, unitId: String) {
        if (!AuraAdsManager.isValidAdUnitId(unitId)) return
        interstitialRetryJob?.cancel()
        interstitialRetryJob = bgScope.launch {
            delay(INTERSTITIAL_RETRY_DELAY_MS)
            if (cachedInterstitialRef.get() == null) {
                preloadInterstitial(appContext, unitId)
            }
        }
    }

    fun hasReadyInterstitial(): Boolean = cachedInterstitialRef.get() != null

    fun diagnosticsSummary(): String =
        "SDK=$sdkInitStatus | Banner=$lastBannerStatus | Native=$lastNativeStatus | Interstitial=$lastInterstitialStatus"

    fun showInterstitialIfReady(
        activity: Activity,
        unitId: String,
        onDismissed: () -> Unit = {}
    ): Boolean {
        if (!AuraAdsManager.isValidAdUnitId(unitId)) return false
        if (activity.isFinishing || activity.isDestroyed) return false
        val ad = cachedInterstitialRef.getAndSet(null) ?: run {
            preloadInterstitial(activity.applicationContext, unitId)
            return false
        }
        val appCtx = activity.applicationContext
        val dismissedOnce = AtomicBoolean(false)
        val dispatchDismissed = {
            if (dismissedOnce.compareAndSet(false, true)) {
                onDismissed()
            }
        }
        val showBlock = {
            if (!activity.isFinishing && !activity.isDestroyed) {
                runCatching {
                    ad.fullScreenContentCallback = object : FullScreenContentCallback() {
                        override fun onAdShowedFullScreenContent() {
                            lastInterstitialStatus = "Shown"
                        }

                        override fun onAdDismissedFullScreenContent() {
                            dispatchDismissed()
                            preloadInterstitial(appCtx, unitId)
                        }

                        override fun onAdFailedToShowFullScreenContent(adError: AdError) {
                            Log.w(TAG, "Interstitial show failed (code=${adError.code}): ${adError.message}")
                            lastInterstitialStatus = "Show failed (code ${adError.code})"
                            AuraAdsManager.recordProviderFailure(AdProvider.ADMOB_INTERSTITIAL)
                            AuraAdsManager.openExternalAdUrl(
                                context = activity,
                                rawUrl = AuraAdsManager.adsterraSmartlinkUrl
                            )
                            dispatchDismissed()
                            preloadInterstitial(appCtx, unitId)
                        }
                    }
                    ad.show(activity)
                }.onFailure { err ->
                    Log.w(TAG, "Interstitial show threw: ${err.message}")
                    AuraAdsManager.recordProviderFailure(AdProvider.ADMOB_INTERSTITIAL)
                    AuraAdsManager.openExternalAdUrl(
                        context = activity,
                        rawUrl = AuraAdsManager.adsterraSmartlinkUrl
                    )
                    dispatchDismissed()
                    preloadInterstitial(appCtx, unitId)
                }
            } else {
                dispatchDismissed()
                preloadInterstitial(appCtx, unitId)
            }
        }
        return if (Looper.myLooper() == Looper.getMainLooper()) {
            runCatching {
                showBlock()
                true
            }.getOrDefault(false)
        } else {
            val posted = mainHandler.post { showBlock() }
            if (!posted) {
                cachedInterstitialRef.compareAndSet(null, ad)
                return false
            }
            true
        }
    }

    @Composable
    fun AdMobAdaptiveBanner(
        placementKey: String,
        unitId: String,
        modifier: Modifier = Modifier,
        onAdLoaded: () -> Unit = {},
        onAdFailed: () -> Unit = {}
    ) {
        if (!AuraAdsManager.isValidAdUnitId(unitId)) {
            LaunchedEffect(placementKey, unitId) {
                onAdFailed()
            }
            return
        }

        val context = LocalContext.current
        val density = LocalDensity.current
        val lifecycleOwner = LocalLifecycleOwner.current
        val auraColors = LocalAuraColors.current
        val isSdkReady by sdkReadyFlow.collectAsStateWithLifecycle()

        LaunchedEffect(context) {
            initialize(context.applicationContext, AuraAdsManager.admobAppId)
        }

        BoxWithConstraints(modifier = modifier.fillMaxWidth()) {
            val containerWidthDp = with(density) { constraints.maxWidth.toDp().value.toInt() }
            val fallbackScreenWidthDp = remember(context) {
                val metrics = context.resources.displayMetrics
                (metrics.widthPixels / metrics.density).toInt()
            }
            val widthDp = AuraAdsManager.computeAdaptiveBannerWidthDp(
                availableWidthDp = if (constraints.hasBoundedWidth) containerWidthDp else 0,
                fallbackScreenWidthDp = fallbackScreenWidthDp
            )

            var adReady by remember(placementKey, unitId, widthDp) { mutableStateOf(false) }
            var loadDispatched by remember(placementKey, unitId, widthDp) { mutableStateOf(false) }
            val failureNotified = remember(placementKey, unitId, widthDp) { AtomicBoolean(false) }

            fun notifyFailureOnce() {
                if (failureNotified.compareAndSet(false, true)) {
                    adReady = false
                    onAdFailed()
                }
            }

            val adaptiveSize = remember(context, widthDp) {
                runCatching {
                    @Suppress("DEPRECATION")
                    AdSize.getCurrentOrientationAnchoredAdaptiveBannerAdSize(context, widthDp)
                }.getOrDefault(AdSize.BANNER)
            }
            val bannerHeightDp = remember(adaptiveSize, context, density) {
                val px = adaptiveSize.getHeightInPixels(context).coerceAtLeast(dpToPx(context, 50))
                with(density) { px.toDp() }
            }

            val adView = remember(placementKey, unitId, widthDp, adaptiveSize) {
                runCatching {
                    AdView(context).apply {
                        layoutParams = FrameLayout.LayoutParams(
                            ViewGroup.LayoutParams.MATCH_PARENT,
                            ViewGroup.LayoutParams.WRAP_CONTENT
                        )
                        adUnitId = unitId
                        setAdSize(adaptiveSize)
                        adListener = object : AdListener() {
                            override fun onAdLoaded() {
                                if (!failureNotified.get()) {
                                    adReady = true
                                    lastBannerStatus = "Loaded"
                                    post { requestLayout() }
                                    AuraAdsManager.recordProviderSuccess(AdProvider.ADMOB)
                                    onAdLoaded()
                                }
                            }

                            override fun onAdFailedToLoad(error: LoadAdError) {
                                lastBannerStatus = formatLoadError(error)
                                Log.w(TAG, "Banner ($placementKey) failed (code=${error.code}): ${error.message}")
                                notifyFailureOnce()
                            }
                        }
                    }
                }.getOrNull()
            }

            if (adView == null) {
                LaunchedEffect(placementKey, unitId, widthDp) {
                    lastBannerStatus = "AdView unavailable"
                    notifyFailureOnce()
                }
                return@BoxWithConstraints
            }

            // Dispatch AdRequest only once MobileAds.initialize completes, then enforce post-init timeout
            LaunchedEffect(adView, isSdkReady, adReady) {
                if (!isSdkReady) {
                    delay(AD_LOAD_STALL_TIMEOUT_MS)
                    if (!sdkReady.get() && !adReady) {
                        lastBannerStatus = "SDK init timed out"
                        notifyFailureOnce()
                    }
                    return@LaunchedEffect
                }
                if (!loadDispatched && !failureNotified.get()) {
                    loadDispatched = true
                    lastBannerStatus = "Loading"
                    runCatching {
                        adView.loadAd(AdRequest.Builder().build())
                    }.onFailure { err ->
                        lastBannerStatus = err.message ?: "Load failed"
                        notifyFailureOnce()
                    }
                }
                if (!adReady && !failureNotified.get()) {
                    delay(AD_LOAD_STALL_TIMEOUT_MS)
                    if (!adReady && !failureNotified.get()) {
                        lastBannerStatus = "Timed out"
                        Log.w(TAG, "Banner ($placementKey) timed out after ${AD_LOAD_STALL_TIMEOUT_MS}ms")
                        notifyFailureOnce()
                    }
                }
            }

            DisposableEffect(lifecycleOwner, adView) {
                val observer = LifecycleEventObserver { _, event ->
                    when (event) {
                        Lifecycle.Event.ON_RESUME -> runCatching { adView.resume() }
                        Lifecycle.Event.ON_PAUSE -> runCatching { adView.pause() }
                        else -> Unit
                    }
                }
                lifecycleOwner.lifecycle.addObserver(observer)
                onDispose {
                    lifecycleOwner.lifecycle.removeObserver(observer)
                    runCatching {
                        (adView.parent as? ViewGroup)?.removeView(adView)
                        adView.destroy()
                    }
                }
            }

            Box(modifier = Modifier.fillMaxWidth()) {
                if (!adReady) {
                    com.aurastream.app.ui.components.DirectLinkNativeBannerCard(
                        placementKey = placementKey,
                        modifier = Modifier.fillMaxWidth()
                    )
                }
                Surface(
                    shape = RoundedCornerShape(16.dp),
                    color = if (adReady) auraColors.surface1 else Color.Transparent,
                    border = if (adReady) BorderStroke(0.75.dp, auraColors.borderSubtle) else null,
                    modifier = if (adReady) {
                        Modifier
                            .fillMaxWidth()
                            .testTag("aura_banner_ad_$placementKey")
                    } else {
                        Modifier
                            .fillMaxWidth()
                            .height(1.dp)
                    }
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(vertical = if (adReady) 6.dp else 0.dp),
                        horizontalAlignment = Alignment.CenterHorizontally
                    ) {
                        if (adReady) {
                            Text(
                                text = "Sponsored · AdMob",
                                style = MaterialTheme.typography.labelSmall,
                                fontSize = 9.5.sp,
                                fontWeight = FontWeight.Medium,
                                color = auraColors.textMuted,
                                modifier = Modifier.padding(horizontal = 8.dp)
                            )
                            Spacer(modifier = Modifier.height(4.dp))
                        }
                        Box(modifier = Modifier.fillMaxWidth()) {
                            AndroidView(
                                factory = {
                                    (adView.parent as? ViewGroup)?.removeView(adView)
                                    adView
                                },
                                update = { view ->
                                    if (adReady) {
                                        view.requestLayout()
                                    }
                                },
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .heightIn(min = if (adReady) bannerHeightDp else 1.dp)
                            )
                        }
                    }
                }
            }
        }
    }

    @Composable
    fun AdMobNativeAdvancedCard(
        placementKey: String,
        unitId: String,
        modifier: Modifier = Modifier,
        onAdLoaded: () -> Unit = {},
        onAdFailed: () -> Unit = {}
    ) {
        if (!AuraAdsManager.isValidAdUnitId(unitId)) {
            LaunchedEffect(placementKey, unitId) {
                onAdFailed()
            }
            return
        }

        val context = LocalContext.current
        val auraColors = LocalAuraColors.current
        val isSdkReady by sdkReadyFlow.collectAsStateWithLifecycle()

        LaunchedEffect(context) {
            initialize(context.applicationContext, AuraAdsManager.admobAppId)
        }

        var loadedNativeAd by remember(placementKey, unitId) { mutableStateOf<NativeAd?>(null) }
        var loadDispatched by remember(placementKey, unitId) { mutableStateOf(false) }
        var disposed by remember(placementKey, unitId) { mutableStateOf(false) }
        val failureNotified = remember(placementKey, unitId) { AtomicBoolean(false) }

        fun notifyFailureOnce() {
            if (failureNotified.compareAndSet(false, true)) {
                onAdFailed()
            }
        }

        LaunchedEffect(placementKey, unitId, isSdkReady, loadedNativeAd) {
            if (!isSdkReady) {
                delay(AD_LOAD_STALL_TIMEOUT_MS)
                if (!sdkReady.get() && loadedNativeAd == null) {
                    lastNativeStatus = "SDK init timed out"
                    notifyFailureOnce()
                }
                return@LaunchedEffect
            }
            if (!loadDispatched && !failureNotified.get() && !disposed) {
                loadDispatched = true
                lastNativeStatus = "Loading"
                runCatching {
                    val loader = AdLoader.Builder(context, unitId)
                        .forNativeAd { nativeAd ->
                            if (disposed || failureNotified.get()) {
                                nativeAd.destroy()
                            } else {
                                loadedNativeAd?.destroy()
                                loadedNativeAd = nativeAd
                                lastNativeStatus = "Loaded"
                                AuraAdsManager.recordProviderSuccess(AdProvider.ADMOB_NATIVE)
                                onAdLoaded()
                            }
                        }
                        .withAdListener(object : AdListener() {
                            override fun onAdFailedToLoad(error: LoadAdError) {
                                lastNativeStatus = formatLoadError(error)
                                Log.w(TAG, "Native ($placementKey) failed (code=${error.code}): ${error.message}")
                                if (!disposed) {
                                    notifyFailureOnce()
                                }
                            }
                        })
                        .withNativeAdOptions(
                            NativeAdOptions.Builder()
                                .setAdChoicesPlacement(NativeAdOptions.ADCHOICES_TOP_RIGHT)
                                .build()
                        )
                        .build()
                    loader.loadAd(AdRequest.Builder().build())
                }.onFailure { err ->
                    lastNativeStatus = err.message ?: "Load failed"
                    Log.w(TAG, "Native ($placementKey) load threw: ${err.message}")
                    if (!disposed) {
                        notifyFailureOnce()
                    }
                }
            }
            if (loadedNativeAd == null && !failureNotified.get()) {
                delay(AD_LOAD_STALL_TIMEOUT_MS)
                if (loadedNativeAd == null && !failureNotified.get()) {
                    lastNativeStatus = "Timed out"
                    Log.w(TAG, "Native ($placementKey) timed out after ${AD_LOAD_STALL_TIMEOUT_MS}ms")
                    notifyFailureOnce()
                }
            }
        }

        DisposableEffect(placementKey, unitId) {
            disposed = false
            onDispose {
                disposed = true
                runCatching { loadedNativeAd?.destroy() }
                loadedNativeAd = null
            }
        }

        val activeNativeAd = loadedNativeAd
        if (activeNativeAd == null) {
            com.aurastream.app.ui.components.DirectLinkNativeBannerCard(
                placementKey = placementKey,
                modifier = modifier
            )
            return
        }
        val isDark = auraColors.isDark

        Surface(
            shape = RoundedCornerShape(16.dp),
            color = auraColors.surface1,
            border = BorderStroke(0.75.dp, auraColors.borderSubtle),
            modifier = modifier
                .fillMaxWidth()
                .testTag("aura_banner_ad_$placementKey")
        ) {
            AndroidView(
                factory = { ctx ->
                    buildNativeAdView(ctx, activeNativeAd, isDark)
                },
                update = { view ->
                    val currentBinding = view.tag as? Pair<*, *>
                    if (currentBinding?.first !== activeNativeAd || currentBinding.second != isDark) {
                        bindNativeAdView(view, activeNativeAd, isDark)
                    }
                },
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 78.dp)
            )
        }
    }

    private fun dpToPx(context: Context, dp: Int): Int =
        TypedValue.applyDimension(
            TypedValue.COMPLEX_UNIT_DIP,
            dp.toFloat(),
            context.resources.displayMetrics
        ).toInt()

    private fun buildNativeAdView(
        context: Context,
        nativeAd: NativeAd,
        isDark: Boolean
    ): NativeAdView {
        val adView = NativeAdView(context).apply {
            layoutParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
        }

        val padH = dpToPx(context, 12)
        val padV = dpToPx(context, 10)
        val rootContainer = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(padH, padV, padH, padV)
            layoutParams = ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
        }

        // Dedicated top header row keeps AdChoices clear of the CTA button
        val headerRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply {
                bottomMargin = dpToPx(context, 6)
            }
        }

        val adBadge = TextView(context).apply {
            text = "AD"
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 9f)
            setTypeface(null, Typeface.BOLD)
            setTextColor(AndroidColor.WHITE)
            setPadding(dpToPx(context, 5), dpToPx(context, 1), dpToPx(context, 5), dpToPx(context, 1))
            background = GradientDrawable().apply {
                cornerRadius = dpToPx(context, 4).toFloat()
                setColor(AndroidColor.parseColor("#2563EB"))
            }
        }

        val advertiserView = TextView(context).apply {
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 10f)
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            setPadding(dpToPx(context, 6), 0, dpToPx(context, 8), 0)
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }

        val adChoicesView = AdChoicesView(context).apply {
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
        }

        headerRow.addView(adBadge)
        headerRow.addView(advertiserView)
        headerRow.addView(adChoicesView)

        val contentRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
        }

        val iconSize = dpToPx(context, 42)
        val iconView = ImageView(context).apply {
            scaleType = ImageView.ScaleType.CENTER_CROP
            layoutParams = LinearLayout.LayoutParams(iconSize, iconSize).apply {
                marginEnd = dpToPx(context, 10)
            }
        }

        val textColumn = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                marginEnd = dpToPx(context, 10)
            }
        }

        val headlineView = TextView(context).apply {
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            setTypeface(null, Typeface.BOLD)
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
        }

        val bodyView = TextView(context).apply {
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
            maxLines = 2
            ellipsize = TextUtils.TruncateAt.END
            setPadding(0, dpToPx(context, 2), 0, 0)
        }

        textColumn.addView(headlineView)
        textColumn.addView(bodyView)

        val ctaButton = Button(context).apply {
            isAllCaps = false
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f)
            setTypeface(null, Typeface.BOLD)
            setTextColor(AndroidColor.WHITE)
            minHeight = dpToPx(context, 34)
            minimumHeight = dpToPx(context, 34)
            minWidth = dpToPx(context, 64)
            minimumWidth = dpToPx(context, 64)
            setPadding(dpToPx(context, 12), dpToPx(context, 4), dpToPx(context, 12), dpToPx(context, 4))
            background = GradientDrawable().apply {
                cornerRadius = dpToPx(context, 999).toFloat()
                setColor(AndroidColor.parseColor("#2563EB"))
            }
        }

        contentRow.addView(iconView)
        contentRow.addView(textColumn)
        contentRow.addView(ctaButton)

        rootContainer.addView(headerRow)
        rootContainer.addView(contentRow)
        adView.addView(rootContainer)

        adView.adChoicesView = adChoicesView
        adView.iconView = iconView
        adView.advertiserView = advertiserView
        adView.headlineView = headlineView
        adView.bodyView = bodyView
        adView.callToActionView = ctaButton

        bindNativeAdView(adView, nativeAd, isDark)
        return adView
    }

    private fun bindNativeAdView(
        adView: NativeAdView,
        nativeAd: NativeAd,
        isDark: Boolean
    ) {
        val primaryColor = if (isDark) AndroidColor.parseColor("#F8FAFC") else AndroidColor.parseColor("#0F172A")
        val mutedColor = if (isDark) AndroidColor.parseColor("#94A3B8") else AndroidColor.parseColor("#64748B")

        (adView.headlineView as? TextView)?.apply {
            text = nativeAd.headline.orEmpty()
            setTextColor(primaryColor)
        }
        (adView.bodyView as? TextView)?.apply {
            val bodyText = nativeAd.body?.trim().orEmpty()
            text = bodyText
            setTextColor(mutedColor)
            visibility = if (bodyText.isNotEmpty()) android.view.View.VISIBLE else android.view.View.GONE
        }
        (adView.advertiserView as? TextView)?.apply {
            val adv = nativeAd.advertiser?.trim().orEmpty()
            text = if (adv.isNotEmpty()) adv else "Sponsored"
            setTextColor(mutedColor)
        }
        (adView.iconView as? ImageView)?.apply {
            val drawable = nativeAd.icon?.drawable
            if (drawable != null) {
                setImageDrawable(drawable)
                visibility = android.view.View.VISIBLE
            } else {
                visibility = android.view.View.GONE
            }
        }
        (adView.callToActionView as? Button)?.apply {
            val cta = nativeAd.callToAction?.trim().orEmpty()
            if (cta.isNotEmpty()) {
                text = cta
                visibility = android.view.View.VISIBLE
            } else {
                visibility = android.view.View.GONE
            }
        }
        adView.tag = Pair(nativeAd, isDark)
        adView.setNativeAd(nativeAd)
        adView.requestLayout()
    }
}
