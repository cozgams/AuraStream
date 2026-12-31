package com.aurastream.app.ui.components

import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.Color as AndroidColor
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.Message
import android.view.ViewGroup
import android.webkit.CookieManager
import android.webkit.RenderProcessGoneDetail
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
import androidx.compose.animation.core.animateDpAsState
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
import androidx.compose.foundation.interaction.MutableInteractionSource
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
import androidx.compose.foundation.rememberScrollState
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.isTraversalGroup
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.activity.compose.BackHandler
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.OpenInNew
import androidx.compose.material.icons.filled.DownloadForOffline
import androidx.compose.material.icons.filled.PictureInPictureAlt
import androidx.compose.material.icons.filled.Schedule
import androidx.compose.material.icons.filled.TouchApp
import androidx.compose.material.icons.filled.VisibilityOff
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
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
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.vector.ImageVector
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
import com.aurastream.app.data.ForcedAdBreakState
import com.aurastream.app.ui.theme.JetBrainsMono
import com.aurastream.app.ui.theme.LocalAuraColors
import kotlinx.coroutines.delay
import java.util.Locale
import java.util.concurrent.atomic.AtomicBoolean

private data class StartupGuidanceTip(
    val badge: String,
    val title: String,
    val detail: String,
    val icon: ImageVector,
    val accentColor: Color
)

private val STARTUP_GUIDANCE_TIPS = listOf(
    StartupGuidanceTip(
        badge = "FLOATING PIP MULTI-TASKING",
        title = "Keep Watching in Picture-in-Picture",
        detail = "Minimize AuraStream anytime to float your drama in a mini-window, or toggle PiP off anytime in Settings.",
        icon = Icons.Default.PictureInPictureAlt,
        accentColor = Color(0xFF0EA5E9)
    ),
    StartupGuidanceTip(
        badge = "PRO PLAYBACK GESTURES",
        title = "2x Speed Hold & Instant 10s Seek",
        detail = "Press and hold anywhere on the video for 2x speed, or double-tap the left and right edges to jump 10 seconds.",
        icon = Icons.Default.TouchApp,
        accentColor = Color(0xFF7C3AED)
    ),
    StartupGuidanceTip(
        badge = "OFFLINE EPISODE STUDIO",
        title = "Save Series for Zero-Buffer Viewing",
        detail = "Tap Save on any drama to download episodes in the background and watch offline even without internet.",
        icon = Icons.Default.DownloadForOffline,
        accentColor = Color(0xFF059669)
    ),
    StartupGuidanceTip(
        badge = "CLEAN VIEW & SCREEN LOCK",
        title = "Distraction-Free Fullscreen Drama Mode",
        detail = "Tap the Clean View icon at the top-right of the player to hide overlays while keeping all playback gestures active.",
        icon = Icons.Default.VisibilityOff,
        accentColor = Color(0xFFF59E0B)
    )
)

/**
 * Animated Startup & Background Video Pre-Loader with Bright Adaptive Palette and Interactive Feature Tips.
 *
 * Uses a bright, vibrant pastel sky-lavender gradient canvas in Light Mode (and adaptive themed surfaces
 * in Dark Mode) with a multi-color orbital brand halo, smooth live loading stage text, and interactive
 * color-coded tip cards while the catalog and first episode pre-buffer in the background.
 */
@Composable
private fun AnimatedCinemaStartupEmblem(
    accentColor: Color,
    surface2: Color,
    isDark: Boolean
) {
    val infiniteTransition = rememberInfiniteTransition(label = "cinema_startup_preloader")
    val pulseScale by infiniteTransition.animateFloat(
        initialValue = 0.96f,
        targetValue = 1.05f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 1350, easing = FastOutSlowInEasing),
            repeatMode = RepeatMode.Reverse
        ),
        label = "emblem_pulse"
    )
    val sweepAngle by infiniteTransition.animateFloat(
        initialValue = 0f,
        targetValue = 360f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 2000, easing = LinearEasing),
            repeatMode = RepeatMode.Restart
        ),
        label = "orbital_sweep"
    )
    val orbitalBrush = remember(accentColor) {
        Brush.sweepGradient(
            colors = listOf(
                Color.Transparent,
                accentColor,
                Color(0xFF0EA5E9),
                Color(0xFF8B5CF6),
                Color(0xFF10B981),
                Color.Transparent
            )
        )
    }

    Box(
        modifier = Modifier.size(124.dp),
        contentAlignment = Alignment.Center
    ) {
        Canvas(modifier = Modifier.fillMaxSize()) {
            if (size.minDimension <= 0f) return@Canvas
            val strokeWidth = 4.dp.toPx()
            drawCircle(
                color = accentColor.copy(alpha = if (isDark) 0.18f else 0.14f),
                style = Stroke(width = strokeWidth)
            )
            drawArc(
                brush = orbitalBrush,
                startAngle = sweepAngle,
                sweepAngle = 240f,
                useCenter = false,
                style = Stroke(width = strokeWidth, cap = StrokeCap.Round)
            )
        }

        Surface(
            shape = RoundedCornerShape(24.dp),
            color = if (isDark) surface2 else Color.White,
            shadowElevation = if (isDark) 4.dp else 12.dp,
            border = BorderStroke(
                width = 1.2.dp,
                color = if (isDark) accentColor.copy(alpha = 0.30f) else accentColor.copy(alpha = 0.22f)
            ),
            modifier = Modifier
                .size(82.dp)
                .graphicsLayer {
                    scaleX = pulseScale
                    scaleY = pulseScale
                }
        ) {
            Box(
                modifier = Modifier.fillMaxSize(),
                contentAlignment = Alignment.Center
            ) {
                Image(
                    painter = painterResource(id = R.drawable.aura_logo),
                    contentDescription = "AuraStream",
                    modifier = Modifier
                        .size(58.dp)
                        .clip(RoundedCornerShape(16.dp))
                )
            }
        }
    }
}

@Composable
fun AuraCinemaStartupPreloader(
    modifier: Modifier = Modifier
) {
    val auraColors = LocalAuraColors.current
    val isDark = auraColors.isDark

    var tipIndex by remember { mutableIntStateOf(0) }
    var stageIndex by remember { mutableIntStateOf(0) }
    val stages = remember {
        listOf(
            "Loading trending dramas for you...",
            "Preparing HD artwork & episode guide...",
            "Warming up instant playback...",
            "Still connecting to streaming nodes..."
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

    val backdropBrush = remember(isDark, auraColors.topGlow, auraColors.background, auraColors.canvas) {
        if (isDark) {
            Brush.verticalGradient(
                colors = listOf(auraColors.topGlow, auraColors.background, auraColors.canvas)
            )
        } else {
            Brush.verticalGradient(
                colors = listOf(
                    Color(0xFFEAF3FF),
                    Color(0xFFF3F0FF),
                    Color(0xFFFBFCFF)
                )
            )
        }
    }

    Box(
        modifier = modifier
            .fillMaxSize()
            .background(backdropBrush)
            .testTag("aura_cinema_startup_preloader")
    ) {
        // Soft ambient pastel glow blobs cached per canvas size & theme (zero per-frame shader allocations)
        val topOrbColor = if (isDark) auraColors.accent.copy(alpha = 0.14f) else Color(0x4038BDF8)
        val bottomOrbColor = if (isDark) Color(0xFF6366F1).copy(alpha = 0.14f) else Color(0x368B5CF6)
        val midOrbColor = if (isDark) Color(0xFF10B981).copy(alpha = 0.08f) else Color(0x2810B981)
        Spacer(
            modifier = Modifier
                .fillMaxSize()
                .drawWithCache {
                    if (size.minDimension <= 0f) {
                        onDrawBehind { }
                    } else {
                        val topCenter = Offset(size.width * 0.16f, size.height * 0.16f)
                        val topRadius = size.minDimension * 0.62f
                        val topBrush = Brush.radialGradient(
                            colors = listOf(topOrbColor, Color.Transparent),
                            center = topCenter,
                            radius = topRadius
                        )
                        val bottomCenter = Offset(size.width * 0.86f, size.height * 0.72f)
                        val bottomRadius = size.minDimension * 0.68f
                        val bottomBrush = Brush.radialGradient(
                            colors = listOf(bottomOrbColor, Color.Transparent),
                            center = bottomCenter,
                            radius = bottomRadius
                        )
                        val midCenter = Offset(size.width * 0.82f, size.height * 0.24f)
                        val midRadius = size.minDimension * 0.42f
                        val midBrush = Brush.radialGradient(
                            colors = listOf(midOrbColor, Color.Transparent),
                            center = midCenter,
                            radius = midRadius
                        )
                        onDrawBehind {
                            drawCircle(brush = topBrush, radius = topRadius, center = topCenter)
                            drawCircle(brush = bottomBrush, radius = bottomRadius, center = bottomCenter)
                            drawCircle(brush = midBrush, radius = midRadius, center = midCenter)
                        }
                    }
                }
        )

        Box(
            modifier = Modifier
                .fillMaxSize()
                .statusBarsPadding()
                .navigationBarsPadding()
                .verticalScroll(rememberScrollState())
                .padding(start = 24.dp, end = 24.dp, top = 20.dp, bottom = 92.dp),
            contentAlignment = Alignment.Center
        ) {
            Column(
                modifier = Modifier
                    .widthIn(max = 420.dp)
                    .fillMaxWidth(),
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                AnimatedCinemaStartupEmblem(
                    accentColor = auraColors.accent,
                    surface2 = auraColors.surface2,
                    isDark = isDark
                )

                Spacer(modifier = Modifier.height(18.dp))

                Text(
                    text = "AuraStream",
                    style = MaterialTheme.typography.headlineSmall,
                    fontWeight = FontWeight.ExtraBold,
                    letterSpacing = 0.4.sp,
                    color = auraColors.textPrimary
                )

                Spacer(modifier = Modifier.height(6.dp))

                Surface(
                    shape = RoundedCornerShape(50),
                    color = auraColors.accent.copy(alpha = if (isDark) 0.20f else 0.11f),
                    border = BorderStroke(0.75.dp, auraColors.accent.copy(alpha = 0.22f))
                ) {
                    Text(
                        text = "HD SHORT DRAMAS",
                        fontFamily = JetBrainsMono,
                        fontSize = 10.sp,
                        fontWeight = FontWeight.Bold,
                        letterSpacing = 1.4.sp,
                        color = auraColors.accent,
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 4.dp)
                    )
                }

                Spacer(modifier = Modifier.height(14.dp))

                AnimatedContent(
                    targetState = currentStage,
                    transitionSpec = { fadeIn(tween(240)) togetherWith fadeOut(tween(180)) },
                    label = "startup_stage_text"
                ) { stageText ->
                    Text(
                        text = stageText,
                        style = MaterialTheme.typography.bodyMedium,
                        fontWeight = FontWeight.Medium,
                        color = auraColors.textSecondary,
                        textAlign = TextAlign.Center
                    )
                }

                Spacer(modifier = Modifier.height(14.dp))

                LinearProgressIndicator(
                    modifier = Modifier
                        .width(210.dp)
                        .height(5.dp)
                        .clip(RoundedCornerShape(999.dp)),
                    color = auraColors.accent,
                    trackColor = auraColors.accent.copy(alpha = if (isDark) 0.20f else 0.14f)
                )

                Spacer(modifier = Modifier.height(28.dp))

                AnimatedContent(
                    targetState = currentTip,
                    transitionSpec = {
                        fadeIn(tween(260)) togetherWith fadeOut(tween(180))
                    },
                    label = "startup_guidance_card"
                ) { tip ->
                    Surface(
                        shape = RoundedCornerShape(22.dp),
                        color = if (isDark) auraColors.surface1 else Color.White,
                        shadowElevation = if (isDark) 2.dp else 8.dp,
                        border = BorderStroke(1.dp, tip.accentColor.copy(alpha = if (isDark) 0.32f else 0.26f)),
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(22.dp))
                            .clickable { tipIndex = (tipIndex + 1) % STARTUP_GUIDANCE_TIPS.size }
                            .testTag("startup_guidance_tip_card")
                    ) {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 18.dp, vertical = 16.dp)
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(10.dp)
                            ) {
                                Box(
                                    modifier = Modifier
                                        .size(34.dp)
                                        .clip(RoundedCornerShape(11.dp))
                                        .background(tip.accentColor.copy(alpha = if (isDark) 0.20f else 0.13f)),
                                    contentAlignment = Alignment.Center
                                ) {
                                    Icon(
                                        imageVector = tip.icon,
                                        contentDescription = null,
                                        tint = tip.accentColor,
                                        modifier = Modifier.size(18.dp)
                                    )
                                }
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = tip.badge,
                                        fontFamily = JetBrainsMono,
                                        fontSize = 10.sp,
                                        fontWeight = FontWeight.Bold,
                                        letterSpacing = 0.6.sp,
                                        color = tip.accentColor
                                    )
                                    Spacer(modifier = Modifier.height(2.dp))
                                    Text(
                                        text = tip.title,
                                        style = MaterialTheme.typography.titleSmall,
                                        fontWeight = FontWeight.Bold,
                                        color = auraColors.textPrimary
                                    )
                                }
                            }
                            Spacer(modifier = Modifier.height(10.dp))
                            Text(
                                text = tip.detail,
                                style = MaterialTheme.typography.bodySmall,
                                color = auraColors.textSecondary,
                                lineHeight = 18.sp
                            )
                        }
                    }
                }

                Spacer(modifier = Modifier.height(14.dp))

                // Interactive tip pagination dots with comfortable touch targets
                Row(
                    horizontalArrangement = Arrangement.spacedBy(2.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    STARTUP_GUIDANCE_TIPS.forEachIndexed { idx, tip ->
                        val active = idx == tipIndex
                        val dotWidth by animateDpAsState(
                            targetValue = if (active) 22.dp else 7.dp,
                            animationSpec = tween(220),
                            label = "startup_tip_dot_$idx"
                        )
                        Box(
                            modifier = Modifier
                                .height(48.dp)
                                .widthIn(min = 48.dp)
                                .clip(RoundedCornerShape(12.dp))
                                .semantics {
                                    role = Role.Tab
                                    selected = active
                                    contentDescription = "Tip ${idx + 1} of ${STARTUP_GUIDANCE_TIPS.size}"
                                }
                                .clickable { tipIndex = idx }
                                .padding(horizontal = 4.dp),
                            contentAlignment = Alignment.Center
                        ) {
                            Box(
                                modifier = Modifier
                                    .height(7.dp)
                                    .width(dotWidth)
                                    .clip(CircleShape)
                                    .background(
                                        if (active) tip.accentColor
                                        else auraColors.accent.copy(alpha = 0.24f)
                                    )
                            )
                        }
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
    if (LocalOfflineOnlyMode.current) return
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
    val latestOnAdFailed by rememberUpdatedState(onAdFailed)

    val htmlPayload = remember(placementKey, provider, auraColors.isDark) {
        AuraAdsManager.buildAdsterraHtml(
            provider = provider,
            isDarkTheme = auraColors.isDark
        )
    }
    if (htmlPayload.isBlank()) {
        LaunchedEffect(placementKey, provider) {
            latestOnAdFailed()
        }
        return
    }

    var webRuntimeReady by remember(placementKey, provider) { mutableStateOf(false) }
    var adReady by remember(placementKey, provider, htmlPayload) { mutableStateOf(false) }
    var adFailed by remember(placementKey, provider, htmlPayload) { mutableStateOf(false) }
    val webViewDisposed = remember(placementKey, provider, htmlPayload) { AtomicBoolean(false) }
    val trackedPopups = remember(placementKey, provider, htmlPayload) { mutableListOf<WebView>() }
    val mainHandler = remember(placementKey, provider, htmlPayload) { Handler(Looper.getMainLooper()) }
    val baseUrl = remember { com.aurastream.app.data.AppUpdater.OFFICIAL_APP_STORE_URL }

    LaunchedEffect(placementKey, provider) {
        val fp = android.os.Build.FINGERPRINT.lowercase(Locale.ROOT)
        val hw = android.os.Build.HARDWARE.lowercase(Locale.ROOT)
        val prod = android.os.Build.PRODUCT.lowercase(Locale.ROOT)
        val model = android.os.Build.MODEL.lowercase(Locale.ROOT)
        val board = android.os.Build.BOARD.lowercase(Locale.ROOT)
        val device = android.os.Build.DEVICE.lowercase(Locale.ROOT)
        val abis = android.os.Build.SUPPORTED_ABIS.map { it.lowercase(Locale.ROOT) }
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
                latestOnAdFailed()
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
                latestOnAdFailed()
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
                    mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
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
                        if (webViewDisposed.get() || !isUserGesture) return false
                        val transport = resultMsg?.obj as? WebView.WebViewTransport ?: return false
                        val popupDestroyed = AtomicBoolean(false)
                        fun destroyPopupOnce(popup: WebView?) {
                            if (popup != null && popupDestroyed.compareAndSet(false, true)) {
                                synchronized(trackedPopups) { trackedPopups.remove(popup) }
                                runCatching {
                                    popup.stopLoading()
                                    (popup.parent as? ViewGroup)?.removeView(popup)
                                    popup.destroy()
                                }
                            }
                        }
                        val popupWebView = runCatching {
                            WebView(context).apply {
                                settings.apply {
                                    allowFileAccess = false
                                    allowContentAccess = false
                                    javaScriptEnabled = false
                                }
                                webViewClient = object : WebViewClient() {
                                    override fun shouldOverrideUrlLoading(
                                        popup: WebView?,
                                        request: WebResourceRequest?
                                    ): Boolean {
                                        val popupUrl = request?.url?.toString().orEmpty()
                                        val resolved = AuraAdsManager.resolveNonHttpOfferUrl(popupUrl) ?: popupUrl
                                        if ((resolved.startsWith("https://", ignoreCase = true) ||
                                            resolved.startsWith("http://", ignoreCase = true)) &&
                                            !AuraAdsManager.isOfflineOnlyMode &&
                                            !com.aurastream.app.data.AuraApiClient.offlineOnlyMode
                                        ) {
                                            AuraAdsManager.openExternalAdUrl(context = context, rawUrl = resolved)
                                        }
                                        destroyPopupOnce(popup)
                                        return true
                                    }

                                    override fun onReceivedError(
                                        popup: WebView?,
                                        request: WebResourceRequest?,
                                        error: WebResourceError?
                                    ) {
                                        destroyPopupOnce(popup)
                                    }

                                    override fun onPageFinished(popup: WebView?, url: String?) {
                                        mainHandler.postDelayed({ destroyPopupOnce(popup) }, 1_500L)
                                    }

                                    override fun onRenderProcessGone(
                                        popup: WebView?,
                                        detail: RenderProcessGoneDetail?
                                    ): Boolean {
                                        destroyPopupOnce(popup)
                                        return true
                                    }
                                }
                            }
                        }.getOrNull() ?: return false
                        synchronized(trackedPopups) { trackedPopups.add(popupWebView) }
                        mainHandler.postDelayed({ destroyPopupOnce(popupWebView) }, 5_000L)
                        return runCatching {
                            transport.webView = popupWebView
                            resultMsg.sendToTarget()
                            true
                        }.getOrElse {
                            destroyPopupOnce(popupWebView)
                            false
                        }
                    }
                }
                webViewClient = object : WebViewClient() {
                    override fun onPageFinished(view: WebView?, url: String?) {
                        if (!adFailed && !webViewDisposed.get()) {
                            AuraAdsManager.recordProviderSuccess(provider)
                            adReady = true
                        }
                    }

                    override fun shouldOverrideUrlLoading(
                        view: WebView?,
                        request: WebResourceRequest?
                    ): Boolean {
                        val targetUrl = request?.url?.toString().orEmpty().trim()
                        if (targetUrl.isBlank() || targetUrl.startsWith("about:", ignoreCase = true)) {
                            return false
                        }
                        val lowerUrl = targetUrl.lowercase(Locale.ROOT)
                        if (lowerUrl.startsWith("javascript:") ||
                            lowerUrl.startsWith("file:") ||
                            lowerUrl.startsWith("data:") ||
                            lowerUrl.startsWith("content:")
                        ) {
                            return true
                        }
                        val isHttpScheme = lowerUrl.startsWith("https://") || lowerUrl.startsWith("http://")
                        val resolved = AuraAdsManager.resolveNonHttpOfferUrl(targetUrl) ?: targetUrl
                        if (request?.isForMainFrame == true || !isHttpScheme) {
                            if (request?.hasGesture() == true &&
                                !AuraAdsManager.isOfflineOnlyMode &&
                                !com.aurastream.app.data.AuraApiClient.offlineOnlyMode
                            ) {
                                AuraAdsManager.openExternalAdUrl(context = context, rawUrl = resolved)
                            }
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
                        if (!adFailed && !webViewDisposed.get() && (request?.isForMainFrame == true || reqUrl.contains("invoke.js", ignoreCase = true))) {
                            adFailed = true
                            latestOnAdFailed()
                        }
                    }

                    override fun onReceivedHttpError(
                        view: WebView?,
                        request: WebResourceRequest?,
                        errorResponse: WebResourceResponse?
                    ) {
                        val status = errorResponse?.statusCode ?: 0
                        val reqUrl = request?.url?.toString().orEmpty()
                        if (!adFailed && !webViewDisposed.get() && status >= 400 && (request?.isForMainFrame == true || reqUrl.contains("invoke.js", ignoreCase = true))) {
                            adFailed = true
                            latestOnAdFailed()
                        }
                    }

                    override fun onRenderProcessGone(
                        view: WebView?,
                        detail: RenderProcessGoneDetail?
                    ): Boolean {
                        val shouldDestroyMain = webViewDisposed.compareAndSet(false, true)
                        mainHandler.removeCallbacksAndMessages(null)
                        val popupsToClean = synchronized(trackedPopups) {
                            trackedPopups.toList().also { trackedPopups.clear() }
                        }
                        popupsToClean.forEach { popup ->
                            runCatching {
                                popup.stopLoading()
                                (popup.parent as? ViewGroup)?.removeView(popup)
                                popup.destroy()
                            }
                        }
                        if (shouldDestroyMain) {
                            runCatching {
                                (view?.parent as? ViewGroup)?.removeView(view)
                                view?.destroy()
                            }
                        }
                        if (!adFailed) {
                            adFailed = true
                            latestOnAdFailed()
                        }
                        return true
                    }
                }
            }
        }.getOrNull()
    }

    if (webView == null) {
        LaunchedEffect(placementKey, provider) {
            if (!adFailed) {
                adFailed = true
                latestOnAdFailed()
            }
        }
        return
    }

    LaunchedEffect(webView, adFailed) {
        if (adFailed) return@LaunchedEffect
        delay(4_000L)
        if (!adReady && !adFailed) {
            adFailed = true
            latestOnAdFailed()
        }
    }

    LaunchedEffect(webView, adReady, adFailed) {
        if (!adReady || adFailed || webViewDisposed.get()) return@LaunchedEffect
        delay(2_000L)
        if (adFailed || webViewDisposed.get()) return@LaunchedEffect
        runCatching {
            webView.evaluateJavascript(
                "(function(){try{if(window.__auraScriptError)return 'ERR';var wrap=document.getElementById('ad-wrap');if(!wrap)return 'NO_CREATIVE';var els=wrap.querySelectorAll('iframe, ins, img');for(var i=0;i<els.length;i++){var el=els[i];var r=el.getBoundingClientRect?el.getBoundingClientRect():null;var w=Math.max(el.offsetWidth||0,r?r.width:0);var h=Math.max(el.offsetHeight||0,r?r.height:0);if(w>=50&&h>=20)return 'OK';}return 'NO_CREATIVE';}catch(e){return 'OK';}})();"
            ) { result ->
                val cleaned = result?.trim()?.trim('"')
                if (!adFailed && !webViewDisposed.get() && (cleaned == "ERR" || cleaned == "NO_CREATIVE")) {
                    adFailed = true
                    latestOnAdFailed()
                }
            }
        }
    }

    DisposableEffect(lifecycleOwner, webView) {
        val observer = LifecycleEventObserver { _, event ->
            if (webViewDisposed.get()) return@LifecycleEventObserver
            when (event) {
                Lifecycle.Event.ON_RESUME -> runCatching { webView.onResume() }
                Lifecycle.Event.ON_PAUSE -> runCatching { webView.onPause() }
                else -> Unit
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose {
            val wasAlreadyDisposed = webViewDisposed.getAndSet(true)
            mainHandler.removeCallbacksAndMessages(null)
            lifecycleOwner.lifecycle.removeObserver(observer)
            val popupsToClean = synchronized(trackedPopups) {
                trackedPopups.toList().also { trackedPopups.clear() }
            }
            popupsToClean.forEach { popup ->
                runCatching {
                    popup.stopLoading()
                    (popup.parent as? ViewGroup)?.removeView(popup)
                    popup.destroy()
                }
            }
            if (!wasAlreadyDisposed) {
                runCatching {
                    webView.onPause()
                    webView.webChromeClient = null
                    webView.webViewClient = WebViewClient()
                    webView.stopLoading()
                    webView.loadUrl("about:blank")
                    webView.removeAllViews()
                    (webView.parent as? ViewGroup)?.removeView(webView)
                    webView.destroy()
                }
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
                                if (webViewDisposed.get()) return@doOnLayout
                                val wv = v as? WebView ?: return@doOnLayout
                                if (wv.tag != htmlPayload) {
                                    wv.tag = htmlPayload
                                    runCatching {
                                        wv.loadDataWithBaseURL(baseUrl, htmlPayload, "text/html", "UTF-8", null)
                                    }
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
    if (LocalOfflineOnlyMode.current || AuraAdsManager.isOfflineOnlyMode) return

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
                    color = auraColors.onAccent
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

/**
 * Clean, non-dismissable Forced Ad Break Overlay for Public Edition (`com.aurastream.publicapp`).
 *
 * Shown only when a viewer closes the external Adsterra Smartlink too early before the sponsor
 * impression finishes, or when no external browser is available. Keeps ticking down smoothly
 * inside Picture-in-Picture mode and automatically resumes drama playback at 0s.
 *
 * This App Created by AAA. All rights reserved.
 */
@Composable
fun AuraForcedAdBreakOverlay(
    state: ForcedAdBreakState,
    isInPipMode: Boolean,
    modifier: Modifier = Modifier
) {
    if (!AuraAdsManager.isAdsEnabled) return
    if (LocalOfflineOnlyMode.current || AuraAdsManager.isOfflineOnlyMode) return

    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val latestIsInPip by rememberUpdatedState(isInPipMode)
    val auraColors = LocalAuraColors.current
    val isDark = auraColors.isDark

    // Block hardware Back bypass until the forced break reaches 0s
    BackHandler(enabled = true) { }

    // Countdown ticks only while visibly on-screen (STARTED covers both foreground and visible floating PiP;
    // pauses automatically on ON_STOP when PiP is dismissed, screen turns off, or app is hidden).
    LaunchedEffect(state.sessionId) {
        while (true) {
            delay(1_000L)
            val isVisiblyOnScreen = lifecycleOwner.lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)
            if (!isVisiblyOnScreen || AuraAdsManager.isExternalAdLaunchActive) continue
            val completed = AuraAdsManager.tickForcedAdBreak(state.sessionId)
            if (completed) break
        }
    }

    val progress = remember(state.remainingSeconds, state.totalSeconds) {
        val total = state.totalSeconds.coerceAtLeast(1)
        ((total - state.remainingSeconds).toFloat() / total.toFloat()).coerceIn(0f, 1f)
    }

    val backdropColor = if (isDark) Color(0xEB070A12) else Color(0xF2F4F7FC)

    if (isInPipMode) {
        Box(
            modifier = modifier
                .fillMaxSize()
                .background(Color(0xFF0A0F1D))
                .padding(12.dp)
                .testTag("aura_forced_ad_pip_overlay"),
            contentAlignment = Alignment.Center
        ) {
            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                val pipAccent = androidx.compose.ui.graphics.lerp(auraColors.accent, Color.White, 0.42f)
                Box(
                    modifier = Modifier.size(46.dp),
                    contentAlignment = Alignment.Center
                ) {
                    CircularProgressIndicator(
                        progress = { progress },
                        modifier = Modifier.fillMaxSize(),
                        color = pipAccent,
                        trackColor = Color.White.copy(alpha = 0.16f),
                        strokeWidth = 3.5.dp
                    )
                    Text(
                        text = "${state.remainingSeconds}s",
                        fontFamily = JetBrainsMono,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Bold,
                        color = Color.White
                    )
                }
                Text(
                    text = "SPONSORED BREAK",
                    fontFamily = JetBrainsMono,
                    fontSize = 9.sp,
                    fontWeight = FontWeight.Bold,
                    letterSpacing = 0.8.sp,
                    color = pipAccent,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Text(
                    text = "Resuming in ${state.remainingSeconds}s",
                    style = MaterialTheme.typography.labelSmall,
                    color = Color.White.copy(alpha = 0.85f),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }
        return
    }

    Box(
        modifier = modifier
            .fillMaxSize()
            .background(backdropColor)
            .semantics { isTraversalGroup = true }
            .pointerInput(Unit) {
                awaitPointerEventScope {
                    while (true) {
                        awaitPointerEvent().changes.forEach { it.consume() }
                    }
                }
            }
            .statusBarsPadding()
            .navigationBarsPadding()
            .padding(horizontal = 20.dp, vertical = 24.dp)
            .testTag("aura_forced_ad_overlay"),
        contentAlignment = Alignment.Center
    ) {
        Surface(
            shape = RoundedCornerShape(24.dp),
            color = if (isDark) auraColors.surface1 else Color.White,
            shadowElevation = if (isDark) 8.dp else 14.dp,
            border = BorderStroke(1.dp, auraColors.accent.copy(alpha = if (isDark) 0.30f else 0.20f)),
            modifier = Modifier
                .widthIn(max = 420.dp)
                .fillMaxWidth()
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 20.dp, vertical = 20.dp),
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Surface(
                        shape = RoundedCornerShape(50),
                        color = auraColors.accent.copy(alpha = if (isDark) 0.18f else 0.11f),
                        border = BorderStroke(0.75.dp, auraColors.accent.copy(alpha = 0.25f))
                    ) {
                        Text(
                            text = "SPONSORED BREAK",
                            fontFamily = JetBrainsMono,
                            fontSize = 10.sp,
                            fontWeight = FontWeight.Bold,
                            letterSpacing = 1.sp,
                            color = auraColors.accent,
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp)
                        )
                    }

                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Box(
                            modifier = Modifier.size(30.dp),
                            contentAlignment = Alignment.Center
                        ) {
                            CircularProgressIndicator(
                                progress = { progress },
                                modifier = Modifier.fillMaxSize(),
                                color = auraColors.accent,
                                trackColor = auraColors.accent.copy(alpha = 0.16f),
                                strokeWidth = 2.6.dp
                            )
                            Text(
                                text = "${state.remainingSeconds}",
                                fontFamily = JetBrainsMono,
                                fontSize = 10.sp,
                                fontWeight = FontWeight.Bold,
                                color = auraColors.textPrimary
                            )
                        }
                        Text(
                            text = "${state.remainingSeconds}s",
                            fontFamily = JetBrainsMono,
                            fontSize = 12.sp,
                            fontWeight = FontWeight.Bold,
                            color = auraColors.textSecondary,
                            modifier = Modifier.testTag("forced_ad_countdown_label")
                        )
                    }
                }

                Spacer(modifier = Modifier.height(16.dp))

                Text(
                    text = if (state.returnedEarly) {
                        "Complete Sponsor Break"
                    } else {
                        state.trigger.title
                    },
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold,
                    color = auraColors.textPrimary,
                    textAlign = TextAlign.Center
                )

                Spacer(modifier = Modifier.height(6.dp))

                Text(
                    text = if (state.returnedEarly) {
                        "Wait ${state.remainingSeconds}s to continue watching free HD dramas, or reopen the sponsor offer below."
                    } else {
                        "This brief sponsor break keeps AuraStream Public free. Playback resumes automatically at 0s."
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = auraColors.textSecondary,
                    textAlign = TextAlign.Center,
                    lineHeight = 18.sp
                )

                Spacer(modifier = Modifier.height(14.dp))

                LinearProgressIndicator(
                    progress = { progress },
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(5.dp)
                        .clip(RoundedCornerShape(999.dp)),
                    color = auraColors.accent,
                    trackColor = auraColors.accent.copy(alpha = 0.14f)
                )

                Spacer(modifier = Modifier.height(16.dp))

                AuraBannerAd(
                    placementKey = "forced_break",
                    modifier = Modifier.fillMaxWidth()
                )

                Spacer(modifier = Modifier.height(16.dp))

                Button(
                    onClick = {
                        AuraAdsManager.reopenSponsorOfferFromGate(context = context)
                    },
                    shape = RoundedCornerShape(14.dp),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = auraColors.accent,
                        contentColor = auraColors.onAccent
                    ),
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 50.dp)
                        .testTag("forced_ad_open_offer_btn")
                ) {
                    Icon(
                        imageVector = Icons.AutoMirrored.Filled.OpenInNew,
                        contentDescription = null,
                        modifier = Modifier.size(18.dp)
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(
                        text = "Open Sponsor Offer",
                        style = MaterialTheme.typography.labelLarge,
                        fontWeight = FontWeight.Bold
                    )
                }

                Spacer(modifier = Modifier.height(10.dp))

                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Icon(
                        imageVector = Icons.Default.Schedule,
                        contentDescription = null,
                        tint = auraColors.textMuted,
                        modifier = Modifier.size(14.dp)
                    )
                    Text(
                        text = "Unlocking automatically in ${state.remainingSeconds}s",
                        style = MaterialTheme.typography.labelSmall,
                        color = auraColors.textMuted
                    )
                }
            }
        }
    }
}
