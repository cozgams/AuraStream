package com.aurastream.app.ui.components

import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.Color as AndroidColor
import android.os.Build
import android.os.Message
import android.view.ViewGroup
import android.webkit.CookieManager
import android.webkit.WebChromeClient
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Lightbulb
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.view.doOnLayout
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.aurastream.app.R
import com.aurastream.app.data.AdProvider
import com.aurastream.app.data.AuraAdMobBridge
import com.aurastream.app.data.AuraAdsManager
import com.aurastream.app.ui.theme.JetBrainsMono
import com.aurastream.app.ui.theme.LocalAuraColors
import kotlinx.coroutines.delay

private data class StartupGuidanceTip(
    val badge: String,
    val title: String,
    val detail: String
)

private val STARTUP_GUIDANCE_TIPS = listOf(
    StartupGuidanceTip(
        badge = "FLOATING PIP MULTI-TASKING",
        title = "Press Home to Keep Watching in Picture-in-Picture",
        detail = "Minimize AuraStream anytime and your active drama continues playing smoothly in a floating mini-window."
    ),
    StartupGuidanceTip(
        badge = "PRO PLAYBACK GESTURES",
        title = "2x Speed Hold & Instant 10s Double-Tap Seek",
        detail = "Press and hold anywhere on the video for 2x speed, or double-tap left and right edges to jump 10 seconds."
    ),
    StartupGuidanceTip(
        badge = "OFFLINE EPISODE STUDIO",
        title = "Save Full Series for Zero-Buffer Offline Viewing",
        detail = "Tap Save on any drama to queue episodes in the background and watch offline even without internet."
    ),
    StartupGuidanceTip(
        badge = "CLEAN VIEW & SCREEN LOCK",
        title = "Distraction-Free Fullscreen Drama Mode",
        detail = "Tap the Clean View icon at the top-right of the player to hide overlays while keeping all playback gestures active."
    )
)

/**
 * Animated Cinema Startup & Background Video Pre-Loader with Rotating User Guidance.
 *
 * Replaces raw upstream URL loading strings with an obsidian cinema orbital animation,
 * live pre-buffer progress stage, and rotating viewer guidance cards while the drama
 * catalog and first video stream pre-buffer in the background.
 */
@Composable
fun AuraCinemaStartupPreloader(
    modifier: Modifier = Modifier
) {
    val infiniteTransition = rememberInfiniteTransition(label = "cinema_startup_preloader")
    val pulseScale by infiniteTransition.animateFloat(
        initialValue = 0.94f,
        targetValue = 1.08f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 1200, easing = FastOutSlowInEasing),
            repeatMode = RepeatMode.Reverse
        ),
        label = "emblem_pulse"
    )
    val sweepAngle by infiniteTransition.animateFloat(
        initialValue = 0f,
        targetValue = 360f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 2200, easing = LinearEasing),
            repeatMode = RepeatMode.Restart
        ),
        label = "orbital_sweep"
    )

    var tipIndex by remember { mutableIntStateOf(0) }
    var stageIndex by remember { mutableIntStateOf(0) }
    val stages = remember {
        listOf(
            "Connecting to Aura Cloud Node Alpha...",
            "Decrypting HD drama catalog & cover art...",
            "Pre-buffering first episode stream in background..."
        )
    }

    LaunchedEffect(Unit) {
        while (true) {
            delay(3200L)
            tipIndex = (tipIndex + 1) % STARTUP_GUIDANCE_TIPS.size
            stageIndex = (stageIndex + 1) % stages.size
        }
    }

    val currentTip = STARTUP_GUIDANCE_TIPS[tipIndex]
    val currentStage = stages[stageIndex]

    Box(
        modifier = modifier
            .fillMaxSize()
            .background(
                Brush.verticalGradient(
                    colors = listOf(
                        Color(0xFF07090E),
                        Color(0xFF0E1320),
                        Color(0xFF07090E)
                    )
                )
            )
            .statusBarsPadding()
            .navigationBarsPadding()
            .padding(horizontal = 24.dp, vertical = 20.dp)
            .testTag("aura_cinema_startup_preloader"),
        contentAlignment = Alignment.Center
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .widthIn(max = 420.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Box(
                modifier = Modifier.size(116.dp),
                contentAlignment = Alignment.Center
            ) {
                Canvas(modifier = Modifier.fillMaxSize()) {
                    val strokeWidth = 3.5.dp.toPx()
                    drawCircle(
                        color = Color(0xFF38BDF8).copy(alpha = 0.16f),
                        style = Stroke(width = strokeWidth)
                    )
                    drawArc(
                        brush = Brush.sweepGradient(
                            colors = listOf(
                                Color.Transparent,
                                Color(0xFF38BDF8),
                                Color(0xFFF59E0B),
                                Color.Transparent
                            )
                        ),
                        startAngle = sweepAngle,
                        sweepAngle = 220f,
                        useCenter = false,
                        style = Stroke(width = strokeWidth, cap = StrokeCap.Round)
                    )
                }

                Box(
                    modifier = Modifier
                        .size(76.dp)
                        .scale(pulseScale)
                        .clip(RoundedCornerShape(22.dp))
                        .background(Color(0xFF151C2C))
                        .border(1.dp, Color.White.copy(alpha = 0.18f), RoundedCornerShape(22.dp)),
                    contentAlignment = Alignment.Center
                ) {
                    Image(
                        painter = painterResource(id = R.drawable.aura_logo),
                        contentDescription = "AuraStream",
                        modifier = Modifier
                            .size(52.dp)
                            .clip(RoundedCornerShape(14.dp))
                    )
                }
            }

            Spacer(modifier = Modifier.height(18.dp))

            Text(
                text = "AURA STREAM",
                fontFamily = JetBrainsMono,
                fontSize = 18.sp,
                fontWeight = FontWeight.ExtraBold,
                letterSpacing = 3.sp,
                color = Color.White
            )

            Spacer(modifier = Modifier.height(6.dp))

            Text(
                text = currentStage,
                style = MaterialTheme.typography.bodySmall,
                fontWeight = FontWeight.Medium,
                color = Color(0xFF94A3B8),
                textAlign = TextAlign.Center
            )

            Spacer(modifier = Modifier.height(14.dp))

            LinearProgressIndicator(
                modifier = Modifier
                    .width(200.dp)
                    .height(3.dp)
                    .clip(RoundedCornerShape(999.dp)),
                color = Color(0xFF38BDF8),
                trackColor = Color.White.copy(alpha = 0.12f)
            )

            Spacer(modifier = Modifier.height(28.dp))

            AnimatedContent(
                targetState = currentTip,
                transitionSpec = {
                    fadeIn(tween(260)) togetherWith fadeOut(tween(200))
                },
                label = "startup_guidance_card"
            ) { tip ->
                Surface(
                    shape = RoundedCornerShape(20.dp),
                    color = Color(0xFF111726),
                    border = BorderStroke(1.dp, Color(0xFF38BDF8).copy(alpha = 0.28f)),
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("startup_guidance_tip_card")
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 18.dp, vertical = 16.dp)
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Default.Lightbulb,
                                contentDescription = null,
                                tint = Color(0xFFF59E0B),
                                modifier = Modifier.size(15.dp)
                            )
                            Text(
                                text = tip.badge,
                                fontFamily = JetBrainsMono,
                                fontSize = 10.sp,
                                fontWeight = FontWeight.Bold,
                                color = Color(0xFFF59E0B)
                            )
                        }
                        Spacer(modifier = Modifier.height(6.dp))
                        Text(
                            text = tip.title,
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.Bold,
                            color = Color.White
                        )
                        Spacer(modifier = Modifier.height(4.dp))
                        Text(
                            text = tip.detail,
                            style = MaterialTheme.typography.bodySmall,
                            color = Color(0xFFCBD5E1),
                            lineHeight = 17.sp
                        )
                    }
                }
            }
        }
    }
}

/**
 * Adsterra adaptive Material 3 Banner Ad container for non-video browse screens
 * (`categories`, `search`, `profile`, `settings`, `downloads`, `rankings`, `topics`, `tags`, `community`).
 * Tapping any offer opens normally in the user's external system browser.
 */
@Composable
fun AuraBannerAd(
    placementKey: String,
    modifier: Modifier = Modifier
) {
    if (!AuraAdsManager.isAdsEnabled) return
    val isInPip by AuraAdsManager.isInPipModeFlow.collectAsStateWithLifecycle()
    if (isInPip) return

    val providerChain = remember(placementKey) {
        AuraAdsManager.selectPlacementChain(placementKey)
    }
    if (providerChain.isEmpty()) return

    var activeIndex by remember(placementKey, providerChain) {
        mutableIntStateOf(0)
    }
    val activeProvider = providerChain.getOrNull(activeIndex) ?: return

    val onActiveProviderFailed: () -> Unit = {
        val currentIdx = activeIndex
        if (providerChain.getOrNull(currentIdx) == activeProvider) {
            AuraAdsManager.recordProviderFailure(activeProvider)
            activeIndex = currentIdx + 1
        }
    }

    key(placementKey, activeIndex, activeProvider) {
        when (activeProvider) {
            AdProvider.ADMOB -> {
                if (AuraAdMobBridge.isSdkAvailable && AuraAdsManager.isAdMobBannerConfigured) {
                    AuraAdMobBridge.AdMobAdaptiveBanner(
                        placementKey = placementKey,
                        unitId = AuraAdsManager.admobBannerUnitId,
                        modifier = modifier,
                        onAdFailed = onActiveProviderFailed
                    )
                } else {
                    LaunchedEffect(placementKey, activeProvider) {
                        onActiveProviderFailed()
                    }
                }
            }
            AdProvider.ADMOB_NATIVE -> {
                if (AuraAdMobBridge.isSdkAvailable && AuraAdsManager.isAdMobNativeConfigured) {
                    AuraAdMobBridge.AdMobNativeAdvancedCard(
                        placementKey = placementKey,
                        unitId = AuraAdsManager.admobNativeUnitId,
                        modifier = modifier,
                        onAdFailed = onActiveProviderFailed
                    )
                } else {
                    LaunchedEffect(placementKey, activeProvider) {
                        onActiveProviderFailed()
                    }
                }
            }
            AdProvider.ADSTERRA_BANNER,
            AdProvider.ADSTERRA_NATIVE -> {
                AdsterraWebBannerCard(
                    placementKey = placementKey,
                    provider = activeProvider,
                    modifier = modifier,
                    onAdFailed = onActiveProviderFailed
                )
            }
            AdProvider.ADSTERRA_SMARTLINK -> {
                DirectLinkNativeBannerCard(
                    placementKey = placementKey,
                    modifier = modifier
                )
            }
            AdProvider.ADMOB_INTERSTITIAL,
            AdProvider.NONE -> Unit
        }
    }
}

@SuppressLint("SetJavaScriptEnabled")
@Composable
private fun AdsterraWebBannerCard(
    placementKey: String,
    provider: AdProvider,
    modifier: Modifier,
    onAdFailed: () -> Unit
) {
    val auraColors = LocalAuraColors.current
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current

    val htmlPayload = remember(placementKey, provider, auraColors.isDark) {
        AuraAdsManager.buildAdsterraHtml(
            provider = provider,
            isDarkTheme = auraColors.isDark
        )
    }
    if (htmlPayload.isBlank()) {
        LaunchedEffect(placementKey, provider) {
            onAdFailed()
        }
        return
    }

    var webRuntimeReady by remember(placementKey, provider) { mutableStateOf(false) }
    var adReady by remember(placementKey, provider) { mutableStateOf(false) }
    var adFailed by remember(placementKey, provider) { mutableStateOf(false) }
    val baseUrl = remember { com.aurastream.app.data.AppUpdater.OFFICIAL_APP_STORE_URL }

    LaunchedEffect(placementKey, provider) {
        val fp = android.os.Build.FINGERPRINT.lowercase()
        val hw = android.os.Build.HARDWARE.lowercase()
        val prod = android.os.Build.PRODUCT.lowercase()
        val model = android.os.Build.MODEL.lowercase()
        val board = android.os.Build.BOARD.lowercase()
        val device = android.os.Build.DEVICE.lowercase()
        val abis = android.os.Build.SUPPORTED_ABIS.map { it.lowercase() }
        val emuSignals = listOf(
            "generic", "emulator", "ranchu", "goldfish", "sdk_gphone",
            "cutf", "cuttlefish", "vsoc", "vbox", "andy", "aosp_cf"
        )
        val combinedDeviceInfo = "$fp $hw $prod $model $board $device"
        val isEmulatorEnv = emuSignals.any { it in combinedDeviceInfo } ||
            abis.any { it == "x86" || it == "x86_64" }
        if (isEmulatorEnv) {
            // Avoid heavy Chromium renderer cold-start ANR on emulators/Cuttlefish; fail over immediately to native card.
            if (!adFailed) {
                adFailed = true
                onAdFailed()
            }
            return@LaunchedEffect
        }
        // Let initial LazyColumn composition and layout settle cleanly before initializing WebView.
        delay(650L)
        val warmOk = kotlinx.coroutines.withTimeoutOrNull(1_600L) {
            kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Default) {
                isWebViewRuntimeAvailable(context)
            }
        } ?: false
        if (!warmOk) {
            if (!adFailed) {
                adFailed = true
                onAdFailed()
            }
        } else {
            webRuntimeReady = true
        }
    }

    if (!webRuntimeReady) {
        if (!adFailed && AuraAdsManager.isAdsterraSmartlinkConfigured) {
            DirectLinkNativeBannerCard(
                placementKey = placementKey,
                modifier = modifier
            )
        }
        return
    }

    val webView = remember(placementKey, provider, htmlPayload, webRuntimeReady) {
        runCatching {
            WebView(context).apply {
                layoutParams = ViewGroup.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                )
                setBackgroundColor(AndroidColor.TRANSPARENT)
                isVerticalScrollBarEnabled = false
                isHorizontalScrollBarEnabled = false
                runCatching {
                    val cm = CookieManager.getInstance()
                    cm.setAcceptCookie(true)
                    cm.setAcceptThirdPartyCookies(this, true)
                }
                settings.apply {
                    javaScriptEnabled = true
                    domStorageEnabled = true
                    loadsImagesAutomatically = true
                    mediaPlaybackRequiresUserGesture = true
                    javaScriptCanOpenWindowsAutomatically = true
                    setSupportMultipleWindows(true)
                    allowFileAccess = false
                    allowContentAccess = false
                    mixedContentMode = WebSettings.MIXED_CONTENT_COMPATIBILITY_MODE
                    cacheMode = WebSettings.LOAD_DEFAULT
                    userAgentString = AuraAdsManager.buildChromeCompatibleUserAgent(userAgentString)
                }
                webChromeClient = object : WebChromeClient() {
                    override fun onCreateWindow(
                        view: WebView?,
                        isDialog: Boolean,
                        isUserGesture: Boolean,
                        resultMsg: Message?
                    ): Boolean {
                        val transport = resultMsg?.obj as? WebView.WebViewTransport ?: return false
                        val popupWebView = runCatching {
                            WebView(context).apply {
                                webViewClient = object : WebViewClient() {
                                    override fun shouldOverrideUrlLoading(
                                        popup: WebView?,
                                        request: WebResourceRequest?
                                    ): Boolean {
                                        val popupUrl = request?.url?.toString().orEmpty()
                                        val resolved = AuraAdsManager.resolveNonHttpOfferUrl(popupUrl) ?: popupUrl
                                        if (resolved.startsWith("https://", ignoreCase = true) ||
                                            resolved.startsWith("http://", ignoreCase = true)
                                        ) {
                                            AuraAdsManager.openExternalAdUrl(context = context, rawUrl = resolved)
                                        }
                                        runCatching { popup?.destroy() }
                                        return true
                                    }

                                    override fun onReceivedError(
                                        popup: WebView?,
                                        request: WebResourceRequest?,
                                        error: WebResourceError?
                                    ) {
                                        runCatching { popup?.destroy() }
                                    }

                                    override fun onPageFinished(popup: WebView?, url: String?) {
                                        popup?.postDelayed({ runCatching { popup.destroy() } }, 1_500L)
                                    }
                                }
                            }
                        }.getOrNull() ?: return false
                        view?.postDelayed({ runCatching { popupWebView.destroy() } }, 5_000L)
                        transport.webView = popupWebView
                        resultMsg.sendToTarget()
                        return true
                    }
                }
                webViewClient = object : WebViewClient() {
                    override fun onPageFinished(view: WebView?, url: String?) {
                        if (!adFailed) {
                            AuraAdsManager.recordProviderSuccess(provider)
                            adReady = true
                        }
                    }

                    override fun shouldOverrideUrlLoading(
                        view: WebView?,
                        request: WebResourceRequest?
                    ): Boolean {
                        val targetUrl = request?.url?.toString().orEmpty()
                        if (targetUrl.isBlank() || targetUrl.startsWith("about:")) {
                            return false
                        }
                        val isHttpScheme = targetUrl.startsWith("https://", ignoreCase = true) ||
                            targetUrl.startsWith("http://", ignoreCase = true)
                        val resolved = AuraAdsManager.resolveNonHttpOfferUrl(targetUrl) ?: targetUrl
                        if (request?.isForMainFrame == true || !isHttpScheme) {
                            AuraAdsManager.openExternalAdUrl(context = context, rawUrl = resolved)
                            return true
                        }
                        return false
                    }

                    override fun onReceivedError(
                        view: WebView?,
                        request: WebResourceRequest?,
                        error: WebResourceError?
                    ) {
                        val reqUrl = request?.url?.toString().orEmpty()
                        if (!adFailed && (request?.isForMainFrame == true || reqUrl.contains("invoke.js", ignoreCase = true))) {
                            adFailed = true
                            onAdFailed()
                        }
                    }

                    override fun onReceivedHttpError(
                        view: WebView?,
                        request: WebResourceRequest?,
                        errorResponse: WebResourceResponse?
                    ) {
                        val status = errorResponse?.statusCode ?: 0
                        val reqUrl = request?.url?.toString().orEmpty()
                        if (!adFailed && status >= 400 && (request?.isForMainFrame == true || reqUrl.contains("invoke.js", ignoreCase = true))) {
                            adFailed = true
                            onAdFailed()
                        }
                    }
                }
            }
        }.getOrNull()
    }

    if (webView == null) {
        LaunchedEffect(placementKey, provider) {
            if (!adFailed) {
                adFailed = true
                onAdFailed()
            }
        }
        return
    }

    LaunchedEffect(webView, adFailed) {
        if (adFailed) return@LaunchedEffect
        delay(4_000L)
        if (!adReady && !adFailed) {
            adFailed = true
            onAdFailed()
        }
    }

    LaunchedEffect(webView, adReady, adFailed) {
        if (!adReady || adFailed) return@LaunchedEffect
        delay(2_000L)
        if (adFailed) return@LaunchedEffect
        runCatching {
            webView.evaluateJavascript(
                "(function(){try{if(window.__auraScriptError)return 'ERR';var wrap=document.getElementById('ad-wrap');if(!wrap)return 'NO_CREATIVE';var els=wrap.querySelectorAll('iframe, ins, img');for(var i=0;i<els.length;i++){var el=els[i];var r=el.getBoundingClientRect?el.getBoundingClientRect():null;var w=Math.max(el.offsetWidth||0,r?r.width:0);var h=Math.max(el.offsetHeight||0,r?r.height:0);if(w>=50&&h>=20)return 'OK';}return 'NO_CREATIVE';}catch(e){return 'OK';}})();"
            ) { result ->
                val cleaned = result?.trim()?.trim('"')
                if (!adFailed && (cleaned == "ERR" || cleaned == "NO_CREATIVE")) {
                    adFailed = true
                    onAdFailed()
                }
            }
        }
    }

    DisposableEffect(lifecycleOwner, webView) {
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_RESUME -> runCatching { webView.onResume() }
                Lifecycle.Event.ON_PAUSE -> runCatching { webView.onPause() }
                else -> Unit
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
            runCatching {
                webView.stopLoading()
                webView.loadUrl("about:blank")
                (webView.parent as? ViewGroup)?.removeView(webView)
                webView.destroy()
            }
        }
    }

    AnimatedVisibility(
        visible = !adFailed,
        enter = fadeIn() + expandVertically(),
        exit = fadeOut() + shrinkVertically(),
        modifier = modifier
            .fillMaxWidth()
            .testTag("aura_banner_ad_$placementKey")
    ) {
        Surface(
            shape = RoundedCornerShape(16.dp),
            color = auraColors.surface1,
            border = BorderStroke(0.75.dp, auraColors.borderSubtle),
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 8.dp, vertical = 6.dp),
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                if (adReady) {
                    Text(
                        text = "Sponsored • Adsterra",
                        style = MaterialTheme.typography.labelSmall,
                        fontSize = 9.5.sp,
                        fontWeight = FontWeight.Medium,
                        color = auraColors.textMuted
                    )
                    Spacer(modifier = Modifier.height(4.dp))
                }
                key(webView) {
                    AndroidView(
                        factory = {
                            (webView.parent as? ViewGroup)?.removeView(webView)
                            webView.doOnLayout { v ->
                                val wv = v as? WebView ?: return@doOnLayout
                                if (wv.tag != htmlPayload) {
                                    wv.tag = htmlPayload
                                    wv.loadDataWithBaseURL(baseUrl, htmlPayload, "text/html", "UTF-8", null)
                                }
                            }
                            webView
                        },
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 52.dp)
                    )
                }
            }
        }
    }
}

@Composable
internal fun DirectLinkNativeBannerCard(
    placementKey: String,
    modifier: Modifier = Modifier
) {
    if (!AuraAdsManager.isAdsterraSmartlinkConfigured) return

    val context = LocalContext.current
    val copy = remember(placementKey) {
        AuraAdsManager.directLinkBannerCopy(placementKey)
    }
    val auraColors = LocalAuraColors.current

    Surface(
        shape = RoundedCornerShape(16.dp),
        color = auraColors.surface1,
        border = BorderStroke(0.75.dp, auraColors.borderSubtle),
        modifier = modifier
            .fillMaxWidth()
            .clickable {
                AuraAdsManager.openNextSmartlinkWithFailover(context = context)
            }
            .testTag("aura_banner_ad_$placementKey")
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 62.dp)
                .padding(horizontal = 14.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = copy.badge,
                    style = MaterialTheme.typography.labelSmall,
                    fontSize = 9.5.sp,
                    fontWeight = FontWeight.Bold,
                    color = auraColors.accent
                )
                Spacer(modifier = Modifier.height(2.dp))
                Text(
                    text = copy.title,
                    style = MaterialTheme.typography.bodySmall,
                    fontWeight = FontWeight.SemiBold,
                    color = auraColors.textPrimary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Text(
                    text = copy.subtitle,
                    style = MaterialTheme.typography.labelSmall,
                    fontSize = 10.sp,
                    color = auraColors.textMuted,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
            Spacer(modifier = Modifier.width(10.dp))
            Box(
                modifier = Modifier
                    .clip(RoundedCornerShape(50))
                    .background(auraColors.accent)
                    .padding(horizontal = 12.dp, vertical = 6.dp),
                contentAlignment = Alignment.Center
            ) {
                Text(
                    text = copy.cta,
                    style = MaterialTheme.typography.labelMedium,
                    fontWeight = FontWeight.Bold,
                    color = Color.White
                )
            }
        }
    }
}

@SuppressLint("WebViewApiAvailability")
private fun isWebViewRuntimeAvailable(context: Context): Boolean {
    return runCatching {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            WebView.getCurrentWebViewPackage() != null
        } else {
            context.packageManager.hasSystemFeature(PackageManager.FEATURE_WEBVIEW)
        }
    }.getOrDefault(false)
}
