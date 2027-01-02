package com.aurastream.app.data

import android.app.Activity
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.content.pm.PackageManager
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.Uri
import android.os.Bundle
import androidx.browser.customtabs.CustomTabsCallback
import androidx.browser.customtabs.CustomTabColorSchemeParams
import androidx.browser.customtabs.CustomTabsClient
import androidx.browser.customtabs.CustomTabsIntent
import androidx.browser.customtabs.CustomTabsService
import androidx.browser.customtabs.CustomTabsServiceConnection
import androidx.browser.customtabs.CustomTabsSession
import androidx.core.content.edit
import androidx.core.graphics.toColorInt
import androidx.core.net.toUri
import com.aurastream.app.BuildConfig
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.lang.ref.WeakReference
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

enum class AdProvider {
    NONE,
    ADMOB,
    ADMOB_NATIVE,
    ADMOB_INTERSTITIAL,
    ADSTERRA_BANNER,
    ADSTERRA_NATIVE,
    ADSTERRA_SMARTLINK
}

enum class ForcedAdTrigger(
    val title: String,
    val requiredViewSeconds: Int,
    val fallbackCountdownSeconds: Int
) {
    EPISODE_TRANSITION("Next Episode Unlock", requiredViewSeconds = 5, fallbackCountdownSeconds = 10),
    VIDEO_WATCH("Drama Stream Unlock", requiredViewSeconds = 5, fallbackCountdownSeconds = 10),
    DOWNLOAD("Offline Download Unlock", requiredViewSeconds = 5, fallbackCountdownSeconds = 10),
    APP_RESUME("Welcome Back Break", requiredViewSeconds = 4, fallbackCountdownSeconds = 8),
    BROWSE_ACTION("Sponsored Offer", requiredViewSeconds = 4, fallbackCountdownSeconds = 8)
}

data class ForcedAdBreakState(
    val sessionId: Long,
    val trigger: ForcedAdTrigger,
    val smartlinkUrl: String,
    val totalSeconds: Int,
    val remainingSeconds: Int,
    val externalBrowserOpened: Boolean,
    val returnedEarly: Boolean = false,
    val startedAtMs: Long
)

private data class PendingExternalAdSession(
    val trigger: ForcedAdTrigger,
    val smartlinkUrl: String,
    val launchedAtMs: Long,
    val requiredViewSecondsOverride: Int = trigger.requiredViewSeconds,
    @Volatile var pageLoadedConfirmed: Boolean = false
)

data class DirectLinkBannerCopy(
    val badge: String,
    val title: String,
    val subtitle: String,
    val cta: String
)

/**
 * Hybrid Google AdMob + Adsterra Ad Engine for AuraStream Public Edition (`com.aurastream.publicapp`).
 *
 * - Personal Edition (`com.aurastream.app`): 100% Ad-Free (`ADS_ENABLED = false`).
 * - Public Edition (`com.aurastream.publicapp`): AdMob Banner / Native / Interstitial primary with
 *   automatic Adsterra Banner / Smartlink failover (`ADS_ENABLED = true`).
 * - Lightweight banners/cards appear only on non-video browse screens and never during video
 *   playback or Clean View / Lock mode.
 *
 * This App Created by AAA. All rights reserved.
 */
object AuraAdsManager {
    const val DEFAULT_ADSTERRA_SMARTLINK_URL: String =
        "https://auctionr.org/4/a31294850c38d8989496b84e96560174"
    const val DEFAULT_ADSTERRA_BACKUP_SMARTLINK_URL: String =
        "https://ardance.org/4/9ae2f795e34bf2bd627e7488c71a77a2"
    const val EPISODES_PER_AD_BREAK: Int = 1
    const val INTERSTITIAL_COOLDOWN_MS: Long = 12_000L
    const val VIDEO_WATCH_AD_COOLDOWN_MS: Long = 8_000L
    const val APP_RESUME_AD_THRESHOLD_MS: Long = 60_000L
    const val EXTERNAL_AD_LAUNCH_GRACE_MS: Long = 90_000L
    const val MIN_TRANSITIONS_BEFORE_INTERSTITIAL: Int = 1
    const val PROVIDER_FAILURE_COOLDOWN_MS: Long = 90_000L
    const val SMARTLINK_CLICK_DEBOUNCE_MS: Long = 800L
    private const val SAME_FRAME_DEDUP_MS: Long = 1_000L

    private const val PREFS_NAME = "aurastream_ad_pacing_prefs"
    private const val KEY_EPISODE_COUNTER = "episode_transition_counter"

    private val adAppIdRegex = Regex("^ca-app-pub-\\d{16}~\\d{10}$")
    private val adUnitRegex = Regex("^ca-app-pub-\\d{16}/\\d{10}$")
    private val adsterraKeyRegex = Regex("^[a-fA-F0-9]{32}$")
    private val numericIdRegex = Regex("^\\d{5,12}$")
    private val hostRegex = Regex("^[a-zA-Z0-9.-]+\\.[a-zA-Z]{2,}$")
    private val webViewVersionRegex = Regex("Version/\\d+\\.\\d+\\s+")
    private val packageNameRegex = Regex("^[a-zA-Z0-9._]+$")

    const val MOBILE_CHROME_USER_AGENT: String =
        "Mozilla/5.0 (Linux; Android 15; Pixel 9) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/134.0.0.0 Mobile Safari/537.36"

    private val initialized = AtomicBoolean(false)
    private val pacingLock = Any()
    private val providerFailureTimestamps = ConcurrentHashMap<AdProvider, Long>()
    private val smartlinkRotationCursor = AtomicInteger(0)
    private val forcedAdSessionSeq = AtomicLong(1L)
    private val completedForcedAdsCount = AtomicInteger(0)

    @Volatile
    private var appContext: Context? = null

    @Volatile
    private var currentActivityRef: WeakReference<Activity>? = null

    @Volatile
    private var pacingPrefs: SharedPreferences? = null

    @Volatile
    private var customTabsClient: CustomTabsClient? = null

    @Volatile
    private var customTabsSession: CustomTabsSession? = null

    @Volatile
    private var customTabsBoundPackage: String? = null

    @Volatile
    private var customTabsConnection: CustomTabsServiceConnection? = null

    private val customTabsBindingInFlight = AtomicBoolean(false)

    private val _isInPipModeFlow = MutableStateFlow(false)
    val isInPipModeFlow: StateFlow<Boolean> = _isInPipModeFlow.asStateFlow()

    private val _forcedAdBreakFlow = MutableStateFlow<ForcedAdBreakState?>(null)
    val forcedAdBreakFlow: StateFlow<ForcedAdBreakState?> = _forcedAdBreakFlow.asStateFlow()

    private val _isPlaybackPausedByAdFlow = MutableStateFlow(false)
    val isPlaybackPausedByAdFlow: StateFlow<Boolean> = _isPlaybackPausedByAdFlow.asStateFlow()

    private val _isExternalAdLaunchActiveFlow = MutableStateFlow(false)
    val isExternalAdLaunchActiveFlow: StateFlow<Boolean> = _isExternalAdLaunchActiveFlow.asStateFlow()

    @Volatile
    private var pendingExternalAdSession: PendingExternalAdSession? = null

    @Volatile
    private var externalAdLaunchStartedAtMs: Long = 0L

    @Volatile
    private var lastAppBackgroundedAtMs: Long = 0L

    @Volatile
    private var lastShownAtMs: Long = 0L

    @Volatile
    private var lastVideoWatchAdAtMs: Long = 0L

    @Volatile
    private var lastExternalAdClickAtMs: Long = 0L

    @Volatile
    private var transitionsSinceLastAd: Int = 0

    @Volatile
    private var episodeTransitionsSinceLastAd: Int = 0

    @Volatile
    internal var testAdsEnabledOverride: Boolean? = null

    @Volatile
    internal var testAdMobAppIdOverride: String? = null

    @Volatile
    internal var testAdMobBannerUnitIdOverride: String? = null

    @Volatile
    internal var testAdMobInterstitialUnitIdOverride: String? = null

    @Volatile
    internal var testAdMobNativeUnitIdOverride: String? = null

    @Volatile
    internal var testAdsterraBannerKeyOverride: String? = null

    @Volatile
    internal var testAdsterraNativeKeyOverride: String? = null

    @Volatile
    internal var testAdsterraSmartlinkUrlOverride: String? = null

    @Volatile
    internal var testAdsterraBackupSmartlinkUrlOverride: String? = null

    @Volatile
    internal var testAdsterraPlacementIdOverride: String? = null

    @Volatile
    internal var testExternalBrowserLauncherOverride: ((String) -> Boolean)? = null

    @Volatile
    internal var testNetworkConnectedOverride: Boolean? = null

    val isExternalAdLaunchActive: Boolean
        get() = isExternalAdLaunchActiveAt(System.currentTimeMillis())

    internal fun isExternalAdLaunchActiveAt(nowMs: Long = System.currentTimeMillis()): Boolean {
        val startedAt = externalAdLaunchStartedAtMs
        if (startedAt <= 0L) return false
        val elapsed = nowMs - startedAt
        return elapsed in 0L until EXTERNAL_AD_LAUNCH_GRACE_MS
    }

    val isCustomTabsWarmedUp: Boolean
        get() = customTabsSession != null

    @Volatile
    internal var isOfflineOnlyMode: Boolean = false
        set(value) {
            field = value
            if (value) {
                clearForcedAdGate()
            }
        }

    @Volatile
    private var lastExternalLaunchSkippedByDebounce: Boolean = false

    val isPublicEdition: Boolean
        get() = testAdsEnabledOverride ?: BuildConfig.ADS_ENABLED

    val isAdsEnabled: Boolean
        get() = !isOfflineOnlyMode && isPublicEdition

    val admobAppId: String
        get() = (testAdMobAppIdOverride ?: BuildConfig.ADMOB_APP_ID).trim()

    val admobBannerUnitId: String
        get() = (testAdMobBannerUnitIdOverride ?: BuildConfig.ADMOB_BANNER_UNIT_ID).trim()

    val admobInterstitialUnitId: String
        get() = (testAdMobInterstitialUnitIdOverride ?: BuildConfig.ADMOB_INTERSTITIAL_UNIT_ID).trim()

    val admobNativeUnitId: String
        get() = (testAdMobNativeUnitIdOverride ?: BuildConfig.ADMOB_NATIVE_UNIT_ID).trim()

    val adsterraBannerKey: String
        get() = (testAdsterraBannerKeyOverride ?: BuildConfig.ADSTERRA_BANNER_KEY).trim()

    val adsterraNativeKey: String
        get() = (testAdsterraNativeKeyOverride ?: BuildConfig.ADSTERRA_NATIVE_KEY).trim()

    val adsterraSmartlinkUrl: String
        get() = (testAdsterraSmartlinkUrlOverride ?: BuildConfig.ADSTERRA_SMARTLINK_URL).trim()

    val adsterraBackupSmartlinkUrl: String
        get() = (testAdsterraBackupSmartlinkUrlOverride ?: BuildConfig.ADSTERRA_BACKUP_SMARTLINK_URL).trim()

    val adsterraPlacementId: String
        get() = (testAdsterraPlacementIdOverride ?: BuildConfig.ADSTERRA_PLACEMENT_ID).trim()

    val adsterraScriptHost: String
        get() = sanitizeAdsterraHost(BuildConfig.ADSTERRA_SCRIPT_HOST)

    val isAdMobAppConfigured: Boolean
        get() = isValidAdMobAppId(admobAppId)

    val isAdMobBannerConfigured: Boolean
        get() = isValidAdUnitId(admobBannerUnitId)

    val isAdMobInterstitialConfigured: Boolean
        get() = isValidAdUnitId(admobInterstitialUnitId)

    val isAdMobNativeConfigured: Boolean
        get() = isValidAdUnitId(admobNativeUnitId)

    val isAdsterraBannerConfigured: Boolean
        get() = isValidAdsterraKey(adsterraBannerKey)

    val isAdsterraNativeConfigured: Boolean
        get() = isValidAdsterraKey(adsterraNativeKey)

    val isAdsterraBackupSmartlinkConfigured: Boolean
        get() = isValidAdsterraSmartlink(adsterraBackupSmartlinkUrl)

    val isAdsterraSmartlinkConfigured: Boolean
        get() = isValidAdsterraSmartlink(adsterraSmartlinkUrl) || isAdsterraBackupSmartlinkConfigured

    val isAdsterraConfigured: Boolean
        get() = isAdsterraBannerConfigured || isAdsterraNativeConfigured || isAdsterraSmartlinkConfigured

    fun activeSmartlinkUrls(): List<String> {
        val candidates = if (testAdsterraSmartlinkUrlOverride != null && testAdsterraBackupSmartlinkUrlOverride == null) {
            listOf(adsterraSmartlinkUrl)
        } else {
            listOf(adsterraSmartlinkUrl, adsterraBackupSmartlinkUrl)
        }
        return candidates
            .map { it.trim() }
            .filter { isValidAdsterraSmartlink(it) }
            .distinct()
    }

    fun nextAdsterraSmartlinkUrl(): String {
        val pool = activeSmartlinkUrls()
        if (pool.isEmpty()) return adsterraSmartlinkUrl
        val idx = (smartlinkRotationCursor.getAndIncrement() and Int.MAX_VALUE) % pool.size
        return pool[idx]
    }

    fun editionShortLabel(adsEnabled: Boolean = isPublicEdition): String =
        if (adsEnabled) "Public Edition" else "Personal Edition"

    fun activeAdNetworksSummary(
        admobConfigured: Boolean = isAdMobBannerConfigured || isAdMobInterstitialConfigured || isAdMobNativeConfigured,
        adsterraConfigured: Boolean = isAdsterraConfigured
    ): String = when {
        admobConfigured && adsterraConfigured -> "AdMob + Adsterra"
        admobConfigured -> "AdMob"
        adsterraConfigured -> "Adsterra"
        else -> "Ad-Supported"
    }

    fun editionBadgeLabel(adsEnabled: Boolean = isPublicEdition): String =
        if (adsEnabled) {
            "Public Edition (${activeAdNetworksSummary()})"
        } else {
            "Personal Edition (Ad-Free)"
        }

    fun isValidAdMobAppId(appId: String): Boolean = adAppIdRegex.matches(appId.trim())

    fun isValidAdUnitId(unitId: String): Boolean = adUnitRegex.matches(unitId.trim())

    fun isValidAdsterraKey(key: String): Boolean = adsterraKeyRegex.matches(key.trim())

    fun isValidAdsterraPlacementId(id: String): Boolean = numericIdRegex.matches(id.trim())

    fun isValidDirectLinkUrl(url: String): Boolean {
        val trimmed = url.trim()
        if (!trimmed.startsWith("https://", ignoreCase = true)) return false
        return runCatching {
            val uri = java.net.URI(trimmed)
            val host = uri.host?.trim().orEmpty()
            host.contains('.') && !host.contains(' ')
        }.getOrDefault(false)
    }

    fun isValidAdsterraSmartlink(url: String): Boolean = isValidDirectLinkUrl(url)

    fun sanitizeAdsterraHost(rawHost: String): String {
        val cleaned = rawHost.trim()
            .removePrefix("https://")
            .removePrefix("http://")
            .trimEnd('/')
        return if (hostRegex.matches(cleaned)) cleaned else "www.highperformanceformat.com"
    }

    internal fun escapeHtmlAttr(raw: String): String {
        if (raw.isEmpty()) return ""
        return buildString(raw.length + 8) {
            for (ch in raw) {
                when (ch) {
                    '&' -> append("&amp;")
                    '"' -> append("&quot;")
                    '\'' -> append("&#39;")
                    '<' -> append("&lt;")
                    '>' -> append("&gt;")
                    else -> append(ch)
                }
            }
        }
    }

    fun computeAdaptiveBannerWidthDp(
        availableWidthDp: Int,
        fallbackScreenWidthDp: Int = 360
    ): Int {
        val raw = if (availableWidthDp > 0) {
            availableWidthDp
        } else {
            (fallbackScreenWidthDp - 32).coerceAtLeast(280)
        }
        return raw.coerceIn(280, 728)
    }

    fun buildChromeCompatibleUserAgent(rawWebViewUserAgent: String?): String {
        val base = rawWebViewUserAgent?.trim().orEmpty()
        if (base.isEmpty()) {
            return MOBILE_CHROME_USER_AGENT
        }
        return base
            .replace("; wv)", ")")
            .replace("; wv;", ";")
            .replace(" wv ", " ")
            .replace(webViewVersionRegex, "")
            .trim()
    }

    fun extractBrowserFallbackUrl(rawUrl: String): String? {
        val trimmed = rawUrl.trim()
        if (!trimmed.startsWith("intent://", ignoreCase = true)) return null
        val marker = "S.browser_fallback_url="
        val startIdx = trimmed.indexOf(marker)
        if (startIdx < 0) return null
        val valueStart = startIdx + marker.length
        val endIdx = trimmed.indexOf(';', startIndex = valueStart).let { if (it < 0) trimmed.length else it }
        if (endIdx <= valueStart) return null
        val encoded = trimmed.substring(valueStart, endIdx)
        val decoded = runCatching {
            java.net.URLDecoder.decode(encoded, "UTF-8")
        }.getOrDefault(encoded).trim()
        return if (decoded.startsWith("https://", ignoreCase = true) ||
            decoded.startsWith("http://", ignoreCase = true)
        ) {
            decoded
        } else {
            null
        }
    }

    fun resolveNonHttpOfferUrl(rawUrl: String): String? {
        val trimmed = rawUrl.trim()
        if (trimmed.isEmpty()) return null
        if (trimmed.startsWith("https://", ignoreCase = true) ||
            trimmed.startsWith("http://", ignoreCase = true)
        ) {
            return trimmed
        }
        extractBrowserFallbackUrl(trimmed)?.let { return it }
        if (trimmed.startsWith("market://details", ignoreCase = true)) {
            val queryIdx = trimmed.indexOf('?')
            if (queryIdx >= 0 && queryIdx + 1 < trimmed.length) {
                return "https://play.google.com/store/apps/details?${trimmed.substring(queryIdx + 1)}"
            }
        }
        if (trimmed.startsWith("intent://", ignoreCase = true)) {
            val pkgMarker = "package="
            val pkgIdx = trimmed.indexOf(pkgMarker)
            if (pkgIdx >= 0) {
                val start = pkgIdx + pkgMarker.length
                val end = trimmed.indexOf(';', startIndex = start).let { if (it < 0) trimmed.length else it }
                val pkg = trimmed.substring(start, end).trim()
                if (pkg.isNotEmpty() && packageNameRegex.matches(pkg)) {
                    return "https://play.google.com/store/apps/details?id=$pkg"
                }
            }
        }
        return null
    }

    fun directLinkBannerCopy(placementKey: String): DirectLinkBannerCopy {
        val partnerTag = "SPONSORED • ADSTERRA"
        return when (placementKey.lowercase(Locale.ROOT)) {
            "categories" -> DirectLinkBannerCopy(
                badge = partnerTag,
                title = "Discover Trending Drama & Entertainment Deals",
                subtitle = "Opens partner offer in your browser",
                cta = "Explore"
            )
            "search" -> DirectLinkBannerCopy(
                badge = partnerTag,
                title = "Recommended Partner Spotlight & App Offers",
                subtitle = "Opens verified Adsterra offer in your browser",
                cta = "View"
            )
            "downloads" -> DirectLinkBannerCopy(
                badge = partnerTag,
                title = "High-Speed Offline Streaming Partner Offer",
                subtitle = "Support free HD drama downloads via our sponsor",
                cta = "Open"
            )
            "rankings" -> DirectLinkBannerCopy(
                badge = partnerTag,
                title = "Top Chart Partner Rewards & Featured Apps",
                subtitle = "Curated offers for top-ranked drama fans",
                cta = "Explore"
            )
            "topics", "tags", "community" -> DirectLinkBannerCopy(
                badge = partnerTag,
                title = "Curated Drama Fan Perks & Partner Deals",
                subtitle = "Tap to view today's sponsored community offer",
                cta = "View"
            )
            "settings" -> DirectLinkBannerCopy(
                badge = partnerTag,
                title = "Support Free Streaming via Our Sponsored Partner",
                subtitle = "Check out exclusive partner rewards & apps",
                cta = "Open"
            )
            "forced_break" -> DirectLinkBannerCopy(
                badge = partnerTag,
                title = "Featured Sponsor Offer · Keeps AuraStream Free",
                subtitle = "Tap to view offer in Chrome and unlock right away",
                cta = "View"
            )
            else -> DirectLinkBannerCopy(
                badge = partnerTag,
                title = "Explore Featured Partner Offers & Recommended Streams",
                subtitle = "Curated promotions for AuraStream members",
                cta = "Open"
            )
        }
    }

    fun recordProviderFailure(
        provider: AdProvider,
        nowMs: Long = System.currentTimeMillis()
    ) {
        if (provider == AdProvider.NONE) return
        providerFailureTimestamps[provider] = nowMs
    }

    fun recordProviderSuccess(provider: AdProvider) {
        if (provider == AdProvider.NONE) return
        providerFailureTimestamps.remove(provider)
    }

    fun isProviderCoolingDown(
        provider: AdProvider,
        nowMs: Long = System.currentTimeMillis()
    ): Boolean {
        if (provider == AdProvider.NONE) return false
        val failedAt = providerFailureTimestamps[provider] ?: return false
        val elapsed = nowMs - failedAt
        if (elapsed < 0L || elapsed >= PROVIDER_FAILURE_COOLDOWN_MS) {
            providerFailureTimestamps.remove(provider, failedAt)
            return false
        }
        return true
    }

    /**
     * Returns the full ordered failover chain of healthy providers (followed by cooling-down backups)
     * for non-video browse screens so banners can gracefully degrade all the way to Adsterra Smartlink
     * with zero dead slots.
     */
    fun selectPlacementChain(
        placementKey: String,
        adsEnabled: Boolean = isAdsEnabled,
        admobAvailable: Boolean = isAdMobBannerConfigured,
        admobNativeAvailable: Boolean = isAdMobNativeConfigured,
        adsterraBannerAvailable: Boolean = isAdsterraBannerConfigured,
        adsterraNativeAvailable: Boolean = isAdsterraNativeConfigured,
        adsterraSmartlinkAvailable: Boolean = isAdsterraSmartlinkConfigured,
        nowMs: Long = System.currentTimeMillis()
    ): List<AdProvider> {
        if (!adsEnabled) return emptyList()

        val bestAdsterraWeb = when {
            adsterraBannerAvailable -> AdProvider.ADSTERRA_BANNER
            adsterraNativeAvailable -> AdProvider.ADSTERRA_NATIVE
            adsterraSmartlinkAvailable -> AdProvider.ADSTERRA_SMARTLINK
            else -> AdProvider.NONE
        }
        val admobProvider = if (admobAvailable) AdProvider.ADMOB else AdProvider.NONE
        val admobNativeProvider = if (admobNativeAvailable) AdProvider.ADMOB_NATIVE else AdProvider.NONE
        val adsterraSmartlinkProvider = if (adsterraSmartlinkAvailable) AdProvider.ADSTERRA_SMARTLINK else AdProvider.NONE

        val slotLower = placementKey.lowercase(Locale.ROOT)
        val preferNativeCard = when (slotLower) {
            "profile", "downloads", "tags", "rankings", "topics" -> true
            else -> false
        }

        val candidates = when {
            preferNativeCard -> listOfNotNull(
                admobNativeProvider.takeIf { it != AdProvider.NONE },
                adsterraSmartlinkProvider.takeIf { it != AdProvider.NONE },
                bestAdsterraWeb.takeIf { it != AdProvider.NONE },
                admobProvider.takeIf { it != AdProvider.NONE }
            )
            else -> listOfNotNull(
                admobProvider.takeIf { it != AdProvider.NONE },
                admobNativeProvider.takeIf { it != AdProvider.NONE },
                bestAdsterraWeb.takeIf { it != AdProvider.NONE },
                adsterraSmartlinkProvider.takeIf { it != AdProvider.NONE }
            )
        }.distinct()

        if (candidates.isEmpty()) return emptyList()

        val healthy = candidates.filterNot { isProviderCoolingDown(it, nowMs) }
        return (healthy + candidates.filter { isProviderCoolingDown(it, nowMs) }).distinct()
    }

    /**
     * Selects non-video browse banner placements (primary + first fallback) across browse screens.
     * Never renders on the video player.
     */
    fun selectPlacementProviders(
        placementKey: String,
        adsEnabled: Boolean = isAdsEnabled,
        admobAvailable: Boolean = isAdMobBannerConfigured,
        admobNativeAvailable: Boolean = isAdMobNativeConfigured,
        adsterraBannerAvailable: Boolean = isAdsterraBannerConfigured,
        adsterraNativeAvailable: Boolean = isAdsterraNativeConfigured,
        adsterraSmartlinkAvailable: Boolean = isAdsterraSmartlinkConfigured,
        nowMs: Long = System.currentTimeMillis()
    ): Pair<AdProvider, AdProvider> {
        val ordered = selectPlacementChain(
            placementKey = placementKey,
            adsEnabled = adsEnabled,
            admobAvailable = admobAvailable,
            admobNativeAvailable = admobNativeAvailable,
            adsterraBannerAvailable = adsterraBannerAvailable,
            adsterraNativeAvailable = adsterraNativeAvailable,
            adsterraSmartlinkAvailable = adsterraSmartlinkAvailable,
            nowMs = nowMs
        )
        val primary = ordered.getOrNull(0) ?: AdProvider.NONE
        val fallback = ordered.getOrNull(1) ?: AdProvider.NONE
        return primary to fallback
    }

    /**
     * Builds a self-contained responsive HTML snippet for an Adsterra 320x50 Banner or Native
     * placement on browse screens, with an Adsterra Smartlink fallback card that opens normally
     * in the user's external browser when tapped.
     */
    fun buildAdsterraHtml(
        provider: AdProvider,
        bannerKey: String = adsterraBannerKey,
        nativeKey: String = adsterraNativeKey,
        scriptHost: String = adsterraScriptHost,
        placementId: String = adsterraPlacementId,
        smartlinkUrl: String = nextAdsterraSmartlinkUrl(),
        isDarkTheme: Boolean = false
    ): String {
        val safeHost = sanitizeAdsterraHost(scriptHost)
        val safePlacementId = placementId.trim().takeIf { isValidAdsterraPlacementId(it) }.orEmpty()
        val safeFallbackUrl = smartlinkUrl.trim().takeIf { isValidAdsterraSmartlink(it) }.orEmpty()
        val textColor = if (isDarkTheme) "#E2E8F0" else "#0F172A"
        val subTextColor = if (isDarkTheme) "#94A3B8" else "#64748B"
        val cardBg = if (isDarkTheme) "#111827" else "#F8FAFC"
        val cardBorder = if (isDarkTheme) "#1F2937" else "#E2E8F0"
        val accentBg = "#2563EB"
        val escapedFallbackUrl = escapeHtmlAttr(safeFallbackUrl)
        val fallbackCardHtml = if (escapedFallbackUrl.isNotEmpty()) {
            """
            <a id="aura-fallback-link" href="$escapedFallbackUrl" rel="noopener noreferrer"
               style="display:flex;align-items:center;justify-content:space-between;width:100%;max-width:340px;height:50px;padding:0 12px;box-sizing:border-box;border-radius:10px;background:$cardBg;border:1px solid $cardBorder;text-decoration:none;color:$textColor;">
              <div style="display:flex;flex-direction:column;overflow:hidden;padding-right:8px;">
                <span style="font-size:12px;font-weight:700;white-space:nowrap;overflow:hidden;text-overflow:ellipsis;">Featured Partner Offer</span>
                <span style="font-size:10px;color:$subTextColor;white-space:nowrap;overflow:hidden;text-overflow:ellipsis;">Tap to open in your browser</span>
              </div>
              <span style="font-size:11px;font-weight:700;color:#FFFFFF;background:$accentBg;padding:5px 10px;border-radius:999px;white-space:nowrap;">Open</span>
            </a>
            """.trimIndent()
        } else {
            ""
        }
        val creativeObserverScript = """
            <script type="text/javascript">
              (function(){
                function syncFallback(){
                  try {
                    var wrap = document.getElementById('ad-wrap');
                    var fb = document.getElementById('aura-fallback-link');
                    if (!wrap || !fb) return;
                    var creatives = wrap.querySelectorAll('iframe, ins, img');
                    var hasCreative = false;
                    for (var i = 0; i < creatives.length; i++) {
                      var el = creatives[i];
                      var rect = el.getBoundingClientRect ? el.getBoundingClientRect() : null;
                      var w = Math.max(el.offsetWidth || 0, rect ? rect.width : 0);
                      var h = Math.max(el.offsetHeight || 0, rect ? rect.height : 0);
                      if (w >= 50 && h >= 20) {
                        hasCreative = true;
                        break;
                      }
                    }
                    fb.style.display = hasCreative ? 'none' : 'flex';
                  } catch (e) {}
                }
                if (typeof MutationObserver !== 'undefined') {
                  var target = document.getElementById('ad-wrap');
                  if (target) {
                    new MutationObserver(syncFallback).observe(target, { childList: true, subtree: true });
                  }
                }
                setTimeout(syncFallback, 1200);
                setTimeout(syncFallback, 3000);
              })();
            </script>
        """.trimIndent()
        return when (provider) {
            AdProvider.ADSTERRA_NATIVE -> {
                val key = nativeKey.trim()
                if (!isValidAdsterraKey(key)) return ""
                """
                <!DOCTYPE html>
                <html>
                <head>
                  <meta charset="utf-8" />
                  <meta name="viewport" content="width=device-width, initial-scale=1.0, maximum-scale=1.0, user-scalable=no" />
                  <style>
                    html, body {
                      margin: 0;
                      padding: 0;
                      background: transparent;
                      color: $textColor;
                      font-family: -apple-system, BlinkMacSystemFont, "Segoe UI", Roboto, sans-serif;
                      overflow: hidden;
                      display: flex;
                      justify-content: center;
                      align-items: center;
                    }
                    #ad-wrap {
                      width: 100%;
                      min-height: 52px;
                      display: flex;
                      justify-content: center;
                      align-items: center;
                    }
                  </style>
                </head>
                <body>
                  <div id="ad-wrap" data-placement-id="$safePlacementId">
                    <div id="container-$key">$fallbackCardHtml</div>
                  </div>
                  <script async="async" data-cfasync="false" src="https://$safeHost/$key/invoke.js" onerror="window.__auraScriptError=true;"></script>
                  $creativeObserverScript
                </body>
                </html>
                """.trimIndent()
            }
            AdProvider.ADSTERRA_BANNER -> {
                val key = bannerKey.trim()
                if (!isValidAdsterraKey(key)) return ""
                """
                <!DOCTYPE html>
                <html>
                <head>
                  <meta charset="utf-8" />
                  <meta name="viewport" content="width=device-width, initial-scale=1.0, maximum-scale=1.0, user-scalable=no" />
                  <style>
                    html, body {
                      margin: 0;
                      padding: 0;
                      background: transparent;
                      color: $textColor;
                      font-family: -apple-system, BlinkMacSystemFont, "Segoe UI", Roboto, sans-serif;
                      overflow: hidden;
                      display: flex;
                      justify-content: center;
                      align-items: center;
                    }
                    #ad-wrap {
                      width: 100%;
                      min-height: 50px;
                      display: flex;
                      justify-content: center;
                      align-items: center;
                    }
                  </style>
                </head>
                <body>
                  <div id="ad-wrap" data-placement-id="$safePlacementId">
                    $fallbackCardHtml
                    <script type="text/javascript">
                      atOptions = {
                        'key' : '$key',
                        'format' : 'iframe',
                        'height' : 50,
                        'width' : 320,
                        'params' : { 'placement_id' : '$safePlacementId' }
                      };
                    </script>
                    <script type="text/javascript" src="https://$safeHost/$key/invoke.js" onerror="window.__auraScriptError=true;"></script>
                  </div>
                  $creativeObserverScript
                </body>
                </html>
                """.trimIndent()
            }
            else -> ""
        }
    }

    /**
     * Opens an Adsterra Smartlink or partner URL normally in the user's external system browser
     * (`Intent.ACTION_VIEW`) with click-debounce protection. Never opens an in-app ad WebView.
     */
    fun openExternalAdUrl(
        context: Context? = appContext,
        rawUrl: String = adsterraSmartlinkUrl,
        nowMs: Long = System.currentTimeMillis()
    ): Boolean {
        if (!isAdsEnabled) return false
        val resolved = resolveNonHttpOfferUrl(rawUrl)?.trim().orEmpty()
        if (!resolved.startsWith("https://", ignoreCase = true) &&
            !resolved.startsWith("http://", ignoreCase = true)
        ) {
            return false
        }
        var previousClickAtMs = 0L
        var previousLaunchStartedAtMs = 0L
        val allowedToOpen = synchronized(pacingLock) {
            val prevClick = lastExternalAdClickAtMs
            previousClickAtMs = prevClick
            previousLaunchStartedAtMs = externalAdLaunchStartedAtMs
            if (prevClick > 0L && (nowMs - prevClick) in 0 until SMARTLINK_CLICK_DEBOUNCE_MS) {
                lastExternalLaunchSkippedByDebounce = true
                false
            } else {
                lastExternalLaunchSkippedByDebounce = false
                lastExternalAdClickAtMs = nowMs
                externalAdLaunchStartedAtMs = nowMs
                _isExternalAdLaunchActiveFlow.value = true
                true
            }
        }
        if (!allowedToOpen) {
            return false
        }

        fun rollbackDebounceIfStillCurrent() {
            synchronized(pacingLock) {
                if (lastExternalAdClickAtMs == nowMs) {
                    lastExternalAdClickAtMs = previousClickAtMs
                }
                if (externalAdLaunchStartedAtMs == nowMs) {
                    externalAdLaunchStartedAtMs = previousLaunchStartedAtMs
                    _isExternalAdLaunchActiveFlow.value = isExternalAdLaunchActiveAt(nowMs)
                }
            }
        }

        testExternalBrowserLauncherOverride?.let { launcher ->
            val ok = launcher(resolved)
            if (!ok) rollbackDebounceIfStillCurrent()
            return ok
        }

        val liveActivity = resolveActiveActivity(context)
        val launchContext: Context = liveActivity ?: (context ?: appContext)?.applicationContext ?: run {
            rollbackDebounceIfStillCurrent()
            return false
        }
        val needsNewTaskFlag = liveActivity == null
        val uri = resolved.toUri()
        val browserCandidates = resolveExternalBrowserCandidates(launchContext, uri)
        if (browserCandidates.isEmpty()) {
            // Never launch an unresolved VIEW intent that pops up an empty Android "Open with" chooser
            rollbackDebounceIfStillCurrent()
            return false
        }

        val activeSession = customTabsSession
        val boundPkg = customTabsBoundPackage
        val lightParams = CustomTabColorSchemeParams.Builder()
            .setToolbarColor("#FFFFFF".toColorInt())
            .setNavigationBarColor("#FFFFFF".toColorInt())
            .build()
        val darkParams = CustomTabColorSchemeParams.Builder()
            .setToolbarColor("#0F172A".toColorInt())
            .setNavigationBarColor("#0F172A".toColorInt())
            .build()

        for (browserPackage in browserCandidates) {
            val launchedCustomTab = runCatching {
                val builder = if (activeSession != null && browserPackage == boundPkg) {
                    CustomTabsIntent.Builder(activeSession)
                } else {
                    CustomTabsIntent.Builder()
                }
                val customTabsIntent = builder
                    .setColorScheme(CustomTabsIntent.COLOR_SCHEME_SYSTEM)
                    .setDefaultColorSchemeParams(lightParams)
                    .setColorSchemeParams(CustomTabsIntent.COLOR_SCHEME_DARK, darkParams)
                    .setShowTitle(true)
                    .setUrlBarHidingEnabled(true)
                    .setShareState(CustomTabsIntent.SHARE_STATE_ON)
                    .build()
                customTabsIntent.intent.setPackage(browserPackage)
                if (needsNewTaskFlag) {
                    customTabsIntent.intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
                (liveActivity as? com.aurastream.app.MainActivity)?.syncPipParams(false)
                customTabsIntent.launchUrl(launchContext, uri)
                true
            }.getOrDefault(false)
            if (launchedCustomTab) {
                prewarmNextSmartlinkUrl()
                return true
            }

            val launchedFallback = runCatching {
                val intent = Intent(Intent.ACTION_VIEW, uri).apply {
                    setPackage(browserPackage)
                    if (needsNewTaskFlag) {
                        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    }
                }
                launchContext.startActivity(intent)
                true
            }.getOrDefault(false)
            if (launchedFallback) {
                return true
            }
        }

        rollbackDebounceIfStillCurrent()
        return false
    }

    internal fun resolveExternalBrowserCandidates(context: Context, uri: Uri): List<String> {
        val ownPkg = context.packageName
        val pm = context.packageManager
        val ordered = LinkedHashSet<String>()

        customTabsBoundPackage
            ?.takeIf { it.isNotBlank() && it != ownPkg && it != "android" }
            ?.let { ordered.add(it) }

        runCatching {
            CustomTabsClient.getPackageName(context, emptyList())
        }.getOrNull()
            ?.takeIf { it.isNotBlank() && it != ownPkg && it != "android" }
            ?.let { ordered.add(it) }

        val probeUri = if (uri.scheme.equals("http", ignoreCase = true)) {
            uri.buildUpon().scheme("https").build()
        } else {
            uri
        }
        val probeIntent = Intent(Intent.ACTION_VIEW, probeUri).apply {
            addCategory(Intent.CATEGORY_BROWSABLE)
        }
        runCatching {
            pm.resolveActivity(probeIntent, PackageManager.MATCH_DEFAULT_ONLY)
        }.getOrNull()?.activityInfo?.packageName
            ?.takeIf { it.isNotBlank() && it != ownPkg && it != "android" }
            ?.let { ordered.add(it) }

        val candidates = runCatching {
            pm.queryIntentActivities(probeIntent, PackageManager.MATCH_ALL)
        }.getOrDefault(emptyList())
            .mapNotNull { it.activityInfo?.packageName }
            .filter { it.isNotBlank() && it != ownPkg && it != "android" }
            .distinct()
        val preferredOrder = listOf(
            "com.android.chrome",
            "com.sec.android.app.sbrowser",
            "org.mozilla.firefox",
            "com.microsoft.emmx",
            "com.brave.browser",
            "com.opera.browser"
        )
        preferredOrder.filter { it in candidates }.forEach { ordered.add(it) }
        candidates.forEach { ordered.add(it) }
        return ordered.toList()
    }

    internal fun resolveExternalBrowserPackage(context: Context, uri: Uri): String? =
        resolveExternalBrowserCandidates(context, uri).firstOrNull()

    /**
     * Pre-warms Chrome Custom Tabs + pre-resolves the rotated Adsterra Smartlink URLs so
     * forced ads open nearly instantaneously with dramatically higher viewability.
     */
    fun warmUpCustomTabs(context: Context? = appContext) {
        if (!isAdsEnabled || !isAdsterraSmartlinkConfigured) return
        val ctx = (context ?: appContext)?.applicationContext ?: return
        if (customTabsSession != null) {
            prewarmNextSmartlinkUrl()
            return
        }
        if (!customTabsBindingInFlight.compareAndSet(false, true)) return
        val pkg = runCatching {
            CustomTabsClient.getPackageName(
                ctx,
                listOf(
                    "com.android.chrome",
                    "com.sec.android.app.sbrowser",
                    "com.microsoft.emmx",
                    "com.brave.browser",
                    "org.mozilla.firefox"
                )
            )
        }.getOrNull()?.takeIf { it.isNotBlank() && it != ctx.packageName }
        if (pkg == null) {
            customTabsBindingInFlight.set(false)
            return
        }
        val connection = object : CustomTabsServiceConnection() {
            override fun onCustomTabsServiceConnected(name: ComponentName, client: CustomTabsClient) {
                customTabsBindingInFlight.set(false)
                if (!isAdsEnabled) {
                    clearCustomTabsBindingState()
                    runCatching { ctx.unbindService(this) }
                    return
                }
                customTabsClient = client
                customTabsBoundPackage = pkg
                runCatching { client.warmup(0L) }
                val session = runCatching {
                    client.newSession(object : CustomTabsCallback() {
                        override fun onNavigationEvent(navigationEvent: Int, extras: Bundle?) {
                            when (navigationEvent) {
                                NAVIGATION_FINISHED -> {
                                    pendingExternalAdSession?.pageLoadedConfirmed = true
                                }
                                TAB_HIDDEN -> {
                                    // Do not prematurely evaluate early-return on TAB_HIDDEN;
                                    // wait for MainActivity.onResume() so Custom Tab transitions
                                    // never trigger a false forced countdown gate.
                                }
                            }
                        }
                    })
                }.getOrNull()
                customTabsSession = session
                prewarmNextSmartlinkUrl()
            }

            override fun onServiceDisconnected(name: ComponentName) {
                val activeConn = customTabsConnection ?: this
                clearCustomTabsBindingState()
                runCatching { ctx.unbindService(activeConn) }
            }

            override fun onBindingDied(name: ComponentName?) {
                val activeConn = customTabsConnection ?: this
                clearCustomTabsBindingState()
                runCatching { ctx.unbindService(activeConn) }
            }

            override fun onNullBinding(name: ComponentName?) {
                val activeConn = customTabsConnection ?: this
                clearCustomTabsBindingState()
                runCatching { ctx.unbindService(activeConn) }
            }
        }
        customTabsConnection = connection
        val bound = runCatching {
            CustomTabsClient.bindCustomTabsService(ctx, pkg, connection)
        }.getOrDefault(false)
        if (!bound) {
            if (customTabsConnection === connection) {
                clearCustomTabsBindingState()
            } else {
                customTabsBindingInFlight.set(false)
            }
        }
    }

    private fun clearCustomTabsBindingState() {
        customTabsBindingInFlight.set(false)
        customTabsClient = null
        customTabsSession = null
        customTabsBoundPackage = null
        customTabsConnection = null
    }

    private fun prewarmNextSmartlinkUrl() {
        if (!isAdsEnabled) return
        val session = customTabsSession ?: return
        val pool = activeSmartlinkUrls()
        if (pool.isEmpty()) return
        val nextIdx = (smartlinkRotationCursor.get() and Int.MAX_VALUE) % pool.size
        val primaryUri = runCatching { pool[nextIdx].toUri() }.getOrNull() ?: return
        val extras = pool.filterIndexed { idx, _ -> idx != nextIdx }.mapNotNull { url ->
            runCatching {
                Bundle().apply { putParcelable(CustomTabsService.KEY_URL, url.toUri()) }
            }.getOrNull()
        }
        runCatching {
            session.mayLaunchUrl(primaryUri, null, extras.ifEmpty { null })
        }
    }

    private fun isNetworkAvailableForAd(context: Context?): Boolean {
        testNetworkConnectedOverride?.let { return it }
        if (testExternalBrowserLauncherOverride != null) return true
        val ctx = (context ?: appContext)?.applicationContext ?: return true
        return runCatching {
            val cm = ctx.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
                ?: return@runCatching true
            val active = cm.activeNetwork ?: return@runCatching false
            val caps = cm.getNetworkCapabilities(active) ?: return@runCatching false
            caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
        }.getOrDefault(true)
    }

    fun setPipModeState(inPip: Boolean) {
        _isInPipModeFlow.value = inPip
    }

    fun attachActivity(activity: Activity) {
        currentActivityRef = WeakReference(activity)
    }

    fun detachActivity(activity: Activity) {
        if (currentActivityRef?.get() === activity) {
            currentActivityRef = null
            _isInPipModeFlow.value = false
        }
    }

    internal fun resolveActiveActivity(context: Context?): Activity? {
        val candidate = AppUpdater.findActivity(context) ?: currentActivityRef?.get()
        return candidate?.takeIf { !it.isFinishing && !it.isDestroyed }
    }

    fun initialize(context: Context) {
        val ctx = context.applicationContext
        appContext = ctx
        if (!isAdsEnabled) return
        if (!initialized.compareAndSet(false, true)) return
        synchronized(pacingLock) {
            val prefs = ctx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            pacingPrefs = prefs
            episodeTransitionsSinceLastAd = prefs.getInt(KEY_EPISODE_COUNTER, 0).coerceAtLeast(0)
        }
        if (isAdMobAppConfigured) {
            AuraAdMobBridge.initialize(ctx, admobAppId)
        }
        warmUpCustomTabs(ctx)
    }

    /**
     * Records when the user intentionally leaves AuraStream (not because of our own external ad launch)
     * so returning after `APP_RESUME_AD_THRESHOLD_MS` triggers a welcome-back forced ad on Public Edition.
     */
    fun onAppBackgrounded(nowMs: Long = System.currentTimeMillis()) {
        if (!isAdsEnabled) return
        synchronized(pacingLock) {
            if (!isExternalAdLaunchActiveAt(nowMs)) {
                lastAppBackgroundedAtMs = nowMs
            }
        }
    }

    /**
     * Triggers a warm Adsterra forced ad on Public Edition when returning after a long background absence
     * (`>= APP_RESUME_AD_THRESHOLD_MS`), respecting cooldown, PiP, and network availability.
     */
    fun onAppForegroundResume(
        activity: Activity? = null,
        isAppLocked: Boolean = false,
        nowMs: Long = System.currentTimeMillis()
    ): Boolean {
        val launchCtx = synchronized(pacingLock) {
            if (!isAdsEnabled || _isInPipModeFlow.value || isAppLocked || !isAdsterraSmartlinkConfigured) {
                return false
            }
            if (isExternalAdLaunchActiveAt(nowMs) || _forcedAdBreakFlow.value != null) {
                return false
            }
            val bgAt = lastAppBackgroundedAtMs
            lastAppBackgroundedAtMs = 0L
            if (bgAt <= 0L || (nowMs - bgAt) < APP_RESUME_AD_THRESHOLD_MS) {
                return false
            }
            if (lastShownAtMs > 0L && (nowMs - lastShownAtMs) in 0L until INTERSTITIAL_COOLDOWN_MS) {
                return false
            }
            resolveActiveActivity(activity) ?: appContext
        }
        if (!isNetworkAvailableForAd(launchCtx)) return false
        val launchedUrl = launchRotatedSmartlinkWithFailoverUrl(context = launchCtx, nowMs = nowMs)
        return if (launchedUrl != null) {
            synchronized(pacingLock) {
                lastShownAtMs = nowMs
                recordPendingExternalForcedAdLocked(ForcedAdTrigger.APP_RESUME, launchedUrl, nowMs)
            }
            true
        } else {
            false
        }
    }

    /**
     * Called when `MainActivity` resumes (or Custom Tab closes). Enforces anti-bypass minimum view time:
     * - If the viewer stayed in the sponsor offer for at least `requiredViewSeconds`, unlocks immediately.
     * - If the viewer backed out early before the Adsterra offer completed loading, activates the sleek
     *   in-app Forced Ad Break countdown gate for the remaining seconds so Public Edition stays monetized.
     */
    fun onHostActivityResumed(
        activity: Activity? = null,
        nowMs: Long = System.currentTimeMillis()
    ) {
        if (activity != null) {
            attachActivity(activity)
        }
        if (!isAdsEnabled) return
        val activeSession = synchronized(pacingLock) {
            val session = pendingExternalAdSession.also { pendingExternalAdSession = null }
            if (activity != null || session != null) {
                externalAdLaunchStartedAtMs = 0L
                _isExternalAdLaunchActiveFlow.value = false
            }
            session
        }
        if (activeSession != null) {
            val elapsedMs = (nowMs - activeSession.launchedAtMs).coerceAtLeast(0L)
            val requiredSec = activeSession.requiredViewSecondsOverride.coerceAtLeast(1)
            val requiredMs = requiredSec * 1000L
            if (elapsedMs >= requiredMs) {
                completedForcedAdsCount.incrementAndGet()
                clearForcedAdGate()
            } else {
                val minRemainingFloor = minOf(3, requiredSec)
                val remainingSec = (requiredSec - (elapsedMs / 1000L).toInt())
                    .coerceIn(minRemainingFloor, requiredSec)
                activateForcedAdGate(
                    trigger = activeSession.trigger,
                    smartlinkUrl = activeSession.smartlinkUrl,
                    totalSeconds = remainingSec,
                    externalBrowserOpened = true,
                    returnedEarly = true,
                    nowMs = nowMs
                )
            }
        }
        warmUpCustomTabs(activity ?: appContext)
    }

    internal fun activateForcedAdGate(
        trigger: ForcedAdTrigger,
        smartlinkUrl: String,
        totalSeconds: Int = trigger.fallbackCountdownSeconds,
        externalBrowserOpened: Boolean = false,
        returnedEarly: Boolean = false,
        nowMs: Long = System.currentTimeMillis()
    ): ForcedAdBreakState? = synchronized(pacingLock) {
        if (!isAdsEnabled) return@synchronized null
        val safeSeconds = totalSeconds.coerceIn(1, 30)
        val state = ForcedAdBreakState(
            sessionId = forcedAdSessionSeq.incrementAndGet(),
            trigger = trigger,
            smartlinkUrl = smartlinkUrl.ifBlank { nextAdsterraSmartlinkUrl() },
            totalSeconds = safeSeconds,
            remainingSeconds = safeSeconds,
            externalBrowserOpened = externalBrowserOpened,
            returnedEarly = returnedEarly,
            startedAtMs = nowMs
        )
        _forcedAdBreakFlow.value = state
        _isPlaybackPausedByAdFlow.value = true
        state
    }

    fun tickForcedAdBreak(sessionId: Long): Boolean = synchronized(pacingLock) {
        val current = _forcedAdBreakFlow.value ?: return@synchronized false
        if (current.sessionId != sessionId) return@synchronized false
        val nextRemaining = (current.remainingSeconds - 1).coerceAtLeast(0)
        if (nextRemaining <= 0) {
            completedForcedAdsCount.incrementAndGet()
            clearForcedAdGateLocked()
            true
        } else {
            _forcedAdBreakFlow.value = current.copy(remainingSeconds = nextRemaining)
            false
        }
    }

    fun reopenSponsorOfferFromGate(
        context: Context? = appContext,
        nowMs: Long = System.currentTimeMillis()
    ): Boolean {
        if (!isAdsEnabled) return false
        val currentGate = synchronized(pacingLock) { _forcedAdBreakFlow.value } ?: return false
        val targetCtx = resolveActiveActivity(context) ?: context ?: appContext
        if (!isNetworkAvailableForAd(targetCtx)) return false
        val launchedUrl = launchRotatedSmartlinkWithFailoverUrl(context = targetCtx, nowMs = nowMs)
        return if (launchedUrl != null) {
            synchronized(pacingLock) {
                val activeGate = _forcedAdBreakFlow.value
                if (activeGate == null || activeGate.sessionId != currentGate.sessionId) {
                    return@synchronized false
                }
                lastShownAtMs = nowMs
                val preservedRemainingSec = activeGate.remainingSeconds
                    .coerceIn(1, activeGate.trigger.requiredViewSeconds)
                recordPendingExternalForcedAdLocked(
                    trigger = activeGate.trigger,
                    launchedUrl = launchedUrl,
                    nowMs = nowMs,
                    requiredViewSecondsOverride = preservedRemainingSec
                )
                true
            }
        } else {
            false
        }
    }

    private fun clearForcedAdGate() {
        synchronized(pacingLock) {
            clearForcedAdGateLocked()
        }
    }

    private fun clearForcedAdGateLocked() {
        _forcedAdBreakFlow.value = null
        _isPlaybackPausedByAdFlow.value = false
        pendingExternalAdSession = null
        externalAdLaunchStartedAtMs = 0L
        _isExternalAdLaunchActiveFlow.value = false
    }

    private fun recordPendingExternalForcedAdLocked(
        trigger: ForcedAdTrigger,
        launchedUrl: String,
        nowMs: Long,
        requiredViewSecondsOverride: Int = trigger.requiredViewSeconds
    ) {
        externalAdLaunchStartedAtMs = nowMs
        _isExternalAdLaunchActiveFlow.value = true
        pendingExternalAdSession = PendingExternalAdSession(
            trigger = trigger,
            smartlinkUrl = launchedUrl,
            launchedAtMs = nowMs,
            requiredViewSecondsOverride = requiredViewSecondsOverride.coerceAtLeast(1)
        )
    }

    fun shouldShowInterstitial(
        adsEnabled: Boolean,
        isVideoScreen: Boolean,
        isCleanViewOrLocked: Boolean,
        transitionsSinceLastAd: Int,
        lastShownAtMs: Long,
        nowMs: Long
    ): Boolean {
        if (!adsEnabled) return false
        if (isVideoScreen || isCleanViewOrLocked) return false
        if (transitionsSinceLastAd < MIN_TRANSITIONS_BEFORE_INTERSTITIAL) return false
        if (lastShownAtMs > 0L && (nowMs - lastShownAtMs) in 0L until INTERSTITIAL_COOLDOWN_MS) return false
        return true
    }

    fun openNextSmartlinkWithFailover(
        context: Context? = appContext,
        nowMs: Long = System.currentTimeMillis()
    ): Boolean = launchRotatedSmartlinkWithFailoverUrl(context = context, nowMs = nowMs) != null

    private fun launchRotatedSmartlinkWithFailoverUrl(
        context: Context?,
        nowMs: Long
    ): String? {
        lastExternalLaunchSkippedByDebounce = false
        val primaryCandidate = nextAdsterraSmartlinkUrl()
        if (openExternalAdUrl(context = context, rawUrl = primaryCandidate, nowMs = nowMs)) {
            return primaryCandidate
        }
        if (lastExternalLaunchSkippedByDebounce) {
            return null
        }
        val backups = activeSmartlinkUrls().filterNot { it.equals(primaryCandidate, ignoreCase = true) }
        for (backupUrl in backups) {
            if (openExternalAdUrl(context = context, rawUrl = backupUrl, nowMs = nowMs)) {
                return backupUrl
            }
            if (lastExternalLaunchSkippedByDebounce) {
                return null
            }
        }
        return null
    }

    /**
     * Triggers Adsterra Smartlink (rotating primary `auctionr.org` and backup `ardance.org`)
     * when a Public Edition viewer selects a drama/episode to watch, respecting `VIDEO_WATCH_AD_COOLDOWN_MS`
     * and falling back to the in-app Sponsored Break gate if no external browser can launch.
     */
    fun onVideoWatchRequested(
        context: Context? = null,
        nowMs: Long = System.currentTimeMillis()
    ): Boolean {
        val (activeActivity, launchCtx) = synchronized(pacingLock) {
            if (!isAdsEnabled || _isInPipModeFlow.value || !isAdsterraSmartlinkConfigured) {
                return false
            }
            if (_forcedAdBreakFlow.value != null) {
                return false
            }
            if (lastVideoWatchAdAtMs > 0L && (nowMs - lastVideoWatchAdAtMs) in 0L until VIDEO_WATCH_AD_COOLDOWN_MS) {
                return false
            }
            if (lastShownAtMs > 0L && (nowMs - lastShownAtMs) in 0L until VIDEO_WATCH_AD_COOLDOWN_MS) {
                return false
            }
            val act = resolveActiveActivity(context)
            val ctx = act ?: context ?: appContext
            val canLaunch = testExternalBrowserLauncherOverride != null || ctx != null
            if (!canLaunch) return false
            act to ctx
        }
        if (!isNetworkAvailableForAd(launchCtx)) return false

        val launchedUrl = launchRotatedSmartlinkWithFailoverUrl(context = launchCtx, nowMs = nowMs)
        return synchronized(pacingLock) {
            if (launchedUrl != null) {
                lastVideoWatchAdAtMs = nowMs
                lastShownAtMs = nowMs
                recordPendingExternalForcedAdLocked(ForcedAdTrigger.VIDEO_WATCH, launchedUrl, nowMs)
                true
            } else if (lastExternalLaunchSkippedByDebounce) {
                false
            } else if (testExternalBrowserLauncherOverride == null && activeActivity != null) {
                lastVideoWatchAdAtMs = nowMs
                lastShownAtMs = nowMs
                activateForcedAdGate(
                    trigger = ForcedAdTrigger.VIDEO_WATCH,
                    smartlinkUrl = nextAdsterraSmartlinkUrl(),
                    externalBrowserOpened = false,
                    returnedEarly = false,
                    nowMs = nowMs
                ) != null
            } else {
                false
            }
        }
    }

    /**
     * Triggers Adsterra Smartlink normally in the warmed Custom Tab / external browser every `EPISODES_PER_AD_BREAK`
     * episodes on Public Edition, rotating primary & backup Smartlinks, enforcing anti-bypass return check,
     * and falling back to the in-app Sponsored Break gate if no browser can launch.
     */
    fun onEpisodeTransition(
        context: Context? = null,
        nowMs: Long = System.currentTimeMillis()
    ): Boolean {
        val (activeActivity, launchCtx) = synchronized(pacingLock) {
            if (!isAdsEnabled || !isAdsterraSmartlinkConfigured) {
                return false
            }
            val nextCount = episodeTransitionsSinceLastAd + 1
            episodeTransitionsSinceLastAd = nextCount
            pacingPrefs?.edit { putInt(KEY_EPISODE_COUNTER, nextCount) }

            if (_isInPipModeFlow.value || _forcedAdBreakFlow.value != null) return false
            if (nextCount < EPISODES_PER_AD_BREAK) return false
            if (lastShownAtMs > 0L && (nowMs - lastShownAtMs) in 0L until INTERSTITIAL_COOLDOWN_MS) {
                return false
            }

            val act = resolveActiveActivity(context)
            act to (act ?: context ?: appContext)
        }
        if (!isNetworkAvailableForAd(launchCtx)) return false

        val launchedUrl = launchRotatedSmartlinkWithFailoverUrl(context = launchCtx, nowMs = nowMs)
        return synchronized(pacingLock) {
            if (launchedUrl != null) {
                episodeTransitionsSinceLastAd = 0
                pacingPrefs?.edit { putInt(KEY_EPISODE_COUNTER, 0) }
                lastShownAtMs = nowMs
                recordPendingExternalForcedAdLocked(ForcedAdTrigger.EPISODE_TRANSITION, launchedUrl, nowMs)
                true
            } else if (lastExternalLaunchSkippedByDebounce) {
                false
            } else if (testExternalBrowserLauncherOverride == null && activeActivity != null) {
                val fallbackUrl = nextAdsterraSmartlinkUrl()
                if (fallbackUrl.isBlank()) return@synchronized false
                episodeTransitionsSinceLastAd = 0
                pacingPrefs?.edit { putInt(KEY_EPISODE_COUNTER, 0) }
                lastShownAtMs = nowMs
                activateForcedAdGate(
                    trigger = ForcedAdTrigger.EPISODE_TRANSITION,
                    smartlinkUrl = fallbackUrl,
                    externalBrowserOpened = false,
                    returnedEarly = false,
                    nowMs = nowMs
                ) != null
            } else {
                false
            }
        }
    }

    /**
     * Triggers Adsterra Smartlink (rotating primary `auctionr.org` and backup `ardance.org`)
     * when a Public Edition viewer starts a manual episode or batch download (respecting cooldown pacing).
     */
    fun onDownloadTriggered(
        context: Context? = null,
        nowMs: Long = System.currentTimeMillis()
    ): Boolean {
        val (activeActivity, launchCtx) = synchronized(pacingLock) {
            if (!isAdsEnabled || _isInPipModeFlow.value || _forcedAdBreakFlow.value != null ||
                !isAdsterraSmartlinkConfigured
            ) {
                return false
            }
            if (lastShownAtMs > 0L && (nowMs - lastShownAtMs) in 0L until INTERSTITIAL_COOLDOWN_MS) {
                return false
            }

            val act = resolveActiveActivity(context)
            act to (act ?: context ?: appContext)
        }
        if (!isNetworkAvailableForAd(launchCtx)) return false

        val launchedUrl = launchRotatedSmartlinkWithFailoverUrl(context = launchCtx, nowMs = nowMs)
        return synchronized(pacingLock) {
            if (launchedUrl != null) {
                lastShownAtMs = nowMs
                recordPendingExternalForcedAdLocked(ForcedAdTrigger.DOWNLOAD, launchedUrl, nowMs)
                true
            } else if (lastExternalLaunchSkippedByDebounce) {
                false
            } else if (testExternalBrowserLauncherOverride == null && activeActivity != null) {
                val fallbackUrl = nextAdsterraSmartlinkUrl()
                if (fallbackUrl.isBlank()) return@synchronized false
                lastShownAtMs = nowMs
                activateForcedAdGate(
                    trigger = ForcedAdTrigger.DOWNLOAD,
                    smartlinkUrl = fallbackUrl,
                    externalBrowserOpened = false,
                    returnedEarly = false,
                    nowMs = nowMs
                ) != null
            } else {
                false
            }
        }
    }

    /**
     * Triggers Adsterra Smartlink when a Public Edition viewer performs a browse filter/search action.
     */
    fun onBrowseActionTriggered(
        context: Context? = null,
        nowMs: Long = System.currentTimeMillis()
    ): Boolean {
        val launchCtx = synchronized(pacingLock) {
            if (!isAdsEnabled || _isInPipModeFlow.value || _forcedAdBreakFlow.value != null || !isAdsterraSmartlinkConfigured) {
                return false
            }
            if (lastShownAtMs > 0L && (nowMs - lastShownAtMs) in 0L until INTERSTITIAL_COOLDOWN_MS) {
                return false
            }
            resolveActiveActivity(context) ?: context ?: appContext
        }
        if (!isNetworkAvailableForAd(launchCtx)) return false
        val launchedUrl = launchRotatedSmartlinkWithFailoverUrl(context = launchCtx, nowMs = nowMs)
        return if (launchedUrl != null) {
            synchronized(pacingLock) {
                lastShownAtMs = nowMs
                recordPendingExternalForcedAdLocked(ForcedAdTrigger.BROWSE_ACTION, launchedUrl, nowMs)
            }
            true
        } else {
            false
        }
    }

    /**
     * Triggers Adsterra Smartlink (rotating primary `auctionr.org` and backup `ardance.org`)
     * after `MIN_TRANSITIONS_BEFORE_INTERSTITIAL` non-video browse navigations once cooldown elapses.
     */
    fun onMeaningfulNavigation(
        activity: Activity?,
        isVideoScreen: Boolean,
        isCleanViewOrLocked: Boolean,
        nowMs: Long = System.currentTimeMillis()
    ): Boolean {
        val launchCtx = synchronized(pacingLock) {
            if (!isAdsEnabled || _isInPipModeFlow.value || _forcedAdBreakFlow.value != null ||
                !isAdsterraSmartlinkConfigured
            ) {
                return false
            }
            if (isVideoScreen || isCleanViewOrLocked) return false

            // Deduplicate same-frame pushSubScreen + sceneKey navigation fires without burning transition counter
            if (lastShownAtMs > 0L && (nowMs - lastShownAtMs) in 0L until SAME_FRAME_DEDUP_MS) {
                return false
            }

            val nextCount = transitionsSinceLastAd + 1
            transitionsSinceLastAd = nextCount

            val eligible = shouldShowInterstitial(
                adsEnabled = true,
                isVideoScreen = false,
                isCleanViewOrLocked = false,
                transitionsSinceLastAd = nextCount,
                lastShownAtMs = lastShownAtMs,
                nowMs = nowMs
            )
            if (!eligible) return false

            val resolvedActivity = resolveActiveActivity(activity)
            val ctx = resolvedActivity ?: appContext
            val canLaunch = testExternalBrowserLauncherOverride != null || ctx != null
            if (!canLaunch) return false
            ctx
        }
        if (!isNetworkAvailableForAd(launchCtx)) return false

        val launchedUrl = launchRotatedSmartlinkWithFailoverUrl(context = launchCtx, nowMs = nowMs)
        return if (launchedUrl != null) {
            synchronized(pacingLock) {
                transitionsSinceLastAd = 0
                lastShownAtMs = nowMs
                recordPendingExternalForcedAdLocked(ForcedAdTrigger.BROWSE_ACTION, launchedUrl, nowMs)
            }
            true
        } else {
            false
        }
    }

    fun adMobDiagnosticsSummary(): String {
        if (!isPublicEdition) return "Ad-Free Personal Edition"
        if (isOfflineOnlyMode) return "Ads paused (Offline-Only Mode)"
        val warmLabel = if (isCustomTabsWarmedUp) "Custom Tabs Warm" else "Browser Ready"
        val completed = completedForcedAdsCount.get()
        return if (completed > 0) {
            "Adsterra Active (${activeSmartlinkUrls().size} Smartlinks · $warmLabel · $completed Completed)"
        } else {
            "Adsterra Active (${activeSmartlinkUrls().size} Smartlinks · $warmLabel)"
        }
    }

    internal fun resetForTesting() {
        isOfflineOnlyMode = false
        lastExternalLaunchSkippedByDebounce = false
        testAdsEnabledOverride = null
        testAdMobAppIdOverride = null
        testAdMobBannerUnitIdOverride = null
        testAdMobInterstitialUnitIdOverride = null
        testAdMobNativeUnitIdOverride = null
        testAdsterraBannerKeyOverride = null
        testAdsterraNativeKeyOverride = null
        testAdsterraSmartlinkUrlOverride = null
        testAdsterraBackupSmartlinkUrlOverride = null
        testAdsterraPlacementIdOverride = null
        testExternalBrowserLauncherOverride = null
        testNetworkConnectedOverride = null
        providerFailureTimestamps.clear()
        smartlinkRotationCursor.set(0)
        completedForcedAdsCount.set(0)
        currentActivityRef = null
        customTabsClient = null
        customTabsSession = null
        customTabsBoundPackage = null
        customTabsConnection = null
        customTabsBindingInFlight.set(false)
        pacingPrefs?.edit { putInt(KEY_EPISODE_COUNTER, 0) }
        _isInPipModeFlow.value = false
        _forcedAdBreakFlow.value = null
        _isPlaybackPausedByAdFlow.value = false
        pendingExternalAdSession = null
        externalAdLaunchStartedAtMs = 0L
        _isExternalAdLaunchActiveFlow.value = false
        lastAppBackgroundedAtMs = 0L
        initialized.set(false)
        lastShownAtMs = 0L
        lastVideoWatchAdAtMs = 0L
        lastExternalAdClickAtMs = 0L
        transitionsSinceLastAd = 0
        episodeTransitionsSinceLastAd = 0
    }
}
