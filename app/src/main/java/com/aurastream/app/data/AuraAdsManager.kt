package com.aurastream.app.data

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.content.pm.PackageManager
import android.net.Uri
import androidx.browser.customtabs.CustomTabColorSchemeParams
import androidx.browser.customtabs.CustomTabsClient
import androidx.browser.customtabs.CustomTabsIntent
import androidx.core.content.edit
import androidx.core.graphics.toColorInt
import androidx.core.net.toUri
import com.aurastream.app.BuildConfig
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.lang.ref.WeakReference
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean

enum class AdProvider {
    NONE,
    ADMOB,
    ADMOB_NATIVE,
    ADMOB_INTERSTITIAL,
    ADSTERRA_BANNER,
    ADSTERRA_NATIVE,
    ADSTERRA_SMARTLINK
}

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
    const val MIN_TRANSITIONS_BEFORE_INTERSTITIAL: Int = 1
    const val PROVIDER_FAILURE_COOLDOWN_MS: Long = 90_000L
    const val SMARTLINK_CLICK_DEBOUNCE_MS: Long = 800L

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
    private val smartlinkRotationCursor = java.util.concurrent.atomic.AtomicInteger(0)

    @Volatile
    private var appContext: Context? = null

    @Volatile
    private var currentActivityRef: WeakReference<Activity>? = null

    @Volatile
    private var pacingPrefs: SharedPreferences? = null

    private val _isInPipModeFlow = MutableStateFlow(false)
    val isInPipModeFlow: StateFlow<Boolean> = _isInPipModeFlow.asStateFlow()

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

    val isAdsEnabled: Boolean
        get() = testAdsEnabledOverride ?: BuildConfig.ADS_ENABLED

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

    fun editionShortLabel(adsEnabled: Boolean = isAdsEnabled): String =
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

    fun editionBadgeLabel(adsEnabled: Boolean = isAdsEnabled): String =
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
        return when (placementKey.lowercase()) {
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

        val slotLower = placementKey.lowercase()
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
        val allowedToOpen = synchronized(pacingLock) {
            val prevClick = lastExternalAdClickAtMs
            previousClickAtMs = prevClick
            if (prevClick > 0L && (nowMs - prevClick) in 0 until SMARTLINK_CLICK_DEBOUNCE_MS) {
                false
            } else {
                lastExternalAdClickAtMs = nowMs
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
        val browserPackage = resolveExternalBrowserPackage(launchContext, uri)
        if (browserPackage.isNullOrBlank()) {
            // Never launch an unresolved VIEW intent that pops up an empty Android "Open with" chooser
            rollbackDebounceIfStillCurrent()
            return false
        }
        val launchedCustomTab = runCatching {
            val lightParams = CustomTabColorSchemeParams.Builder()
                .setToolbarColor("#FFFFFF".toColorInt())
                .setNavigationBarColor("#FFFFFF".toColorInt())
                .build()
            val darkParams = CustomTabColorSchemeParams.Builder()
                .setToolbarColor("#0F172A".toColorInt())
                .setNavigationBarColor("#0F172A".toColorInt())
                .build()
            val customTabsIntent = CustomTabsIntent.Builder()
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
            customTabsIntent.launchUrl(launchContext, uri)
            true
        }.getOrDefault(false)
        if (launchedCustomTab) return true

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
        if (!launchedFallback) {
            rollbackDebounceIfStillCurrent()
        }
        return launchedFallback
    }

    internal fun resolveExternalBrowserPackage(context: Context, uri: Uri): String? {
        val ownPkg = context.packageName
        val pm = context.packageManager
        val customTabsPkg = runCatching {
            CustomTabsClient.getPackageName(context, emptyList())
        }.getOrNull()?.takeIf { it.isNotBlank() && it != ownPkg && it != "android" }
        if (customTabsPkg != null) return customTabsPkg

        val probeUri = if (uri.scheme.equals("http", ignoreCase = true)) {
            uri.buildUpon().scheme("https").build()
        } else {
            uri
        }
        val probeIntent = Intent(Intent.ACTION_VIEW, probeUri).apply {
            addCategory(Intent.CATEGORY_BROWSABLE)
        }
        val defaultResolved = runCatching {
            pm.resolveActivity(probeIntent, PackageManager.MATCH_DEFAULT_ONLY)
        }.getOrNull()?.activityInfo?.packageName
        if (!defaultResolved.isNullOrBlank() && defaultResolved != ownPkg && defaultResolved != "android") {
            return defaultResolved
        }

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
        return preferredOrder.firstOrNull { it in candidates } ?: candidates.firstOrNull()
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
    ): Boolean = launchRotatedSmartlinkWithFailover(context = context, nowMs = nowMs)

    private fun launchRotatedSmartlinkWithFailover(
        context: Context?,
        nowMs: Long
    ): Boolean {
        val primaryCandidate = nextAdsterraSmartlinkUrl()
        if (openExternalAdUrl(context = context, rawUrl = primaryCandidate, nowMs = nowMs)) {
            return true
        }
        val backups = activeSmartlinkUrls().filterNot { it.equals(primaryCandidate, ignoreCase = true) }
        for (backupUrl in backups) {
            if (openExternalAdUrl(context = context, rawUrl = backupUrl, nowMs = nowMs)) {
                return true
            }
        }
        return false
    }

    /**
     * Triggers Adsterra Smartlink (rotating primary `auctionr.org` and backup `ardance.org`)
     * when a Public Edition viewer selects a drama/episode to watch, respecting `VIDEO_WATCH_AD_COOLDOWN_MS`.
     */
    fun onVideoWatchRequested(
        context: Context? = null,
        nowMs: Long = System.currentTimeMillis()
    ): Boolean = synchronized(pacingLock) {
        if (!isAdsEnabled || _isInPipModeFlow.value || !isAdsterraSmartlinkConfigured) {
            return@synchronized false
        }
        if (lastVideoWatchAdAtMs > 0L && (nowMs - lastVideoWatchAdAtMs) in 0L until VIDEO_WATCH_AD_COOLDOWN_MS) {
            return@synchronized false
        }
        if (lastShownAtMs > 0L && (nowMs - lastShownAtMs) in 0L until VIDEO_WATCH_AD_COOLDOWN_MS) {
            return@synchronized false
        }
        val activeActivity = resolveActiveActivity(context)
        val canLaunch = testExternalBrowserLauncherOverride != null ||
            activeActivity != null ||
            context != null ||
            appContext != null
        if (!canLaunch) return@synchronized false

        val launched = launchRotatedSmartlinkWithFailover(
            context = activeActivity ?: context ?: appContext,
            nowMs = nowMs
        )
        if (launched) {
            lastVideoWatchAdAtMs = nowMs
            lastShownAtMs = nowMs
        }
        launched
    }

    /**
     * Triggers Adsterra Smartlink normally in the external system browser every `EPISODES_PER_AD_BREAK`
     * episodes on Public Edition, rotating primary & backup Smartlinks and respecting cooldown pacing.
     */
    fun onEpisodeTransition(
        context: Context? = null,
        nowMs: Long = System.currentTimeMillis()
    ): Boolean = synchronized(pacingLock) {
        if (!isAdsEnabled || (!isAdMobInterstitialConfigured && !isAdsterraSmartlinkConfigured)) {
            return@synchronized false
        }
        val nextCount = episodeTransitionsSinceLastAd + 1
        episodeTransitionsSinceLastAd = nextCount
        pacingPrefs?.edit { putInt(KEY_EPISODE_COUNTER, nextCount) }

        if (_isInPipModeFlow.value) return@synchronized false
        if (nextCount < EPISODES_PER_AD_BREAK) return@synchronized false
        if (lastShownAtMs > 0L && (nowMs - lastShownAtMs) in 0L until INTERSTITIAL_COOLDOWN_MS) {
            return@synchronized false
        }

        val activeActivity = resolveActiveActivity(context)
        val launched = launchRotatedSmartlinkWithFailover(
            context = activeActivity ?: context ?: appContext,
            nowMs = nowMs
        )
        if (launched) {
            episodeTransitionsSinceLastAd = 0
            pacingPrefs?.edit { putInt(KEY_EPISODE_COUNTER, 0) }
            lastShownAtMs = nowMs
        }
        launched
    }

    /**
     * Triggers Adsterra Smartlink (rotating primary `auctionr.org` and backup `ardance.org`)
     * when a Public Edition viewer starts a manual episode or batch download (respecting cooldown pacing).
     */
    fun onDownloadTriggered(
        context: Context? = null,
        nowMs: Long = System.currentTimeMillis()
    ): Boolean = synchronized(pacingLock) {
        if (!isAdsEnabled || _isInPipModeFlow.value || (!isAdMobInterstitialConfigured && !isAdsterraSmartlinkConfigured)) {
            return@synchronized false
        }
        if (lastShownAtMs > 0L && (nowMs - lastShownAtMs) in 0L until INTERSTITIAL_COOLDOWN_MS) {
            return@synchronized false
        }

        val activeActivity = resolveActiveActivity(context)
        val launched = launchRotatedSmartlinkWithFailover(
            context = activeActivity ?: context ?: appContext,
            nowMs = nowMs
        )
        if (launched) {
            lastShownAtMs = nowMs
        }
        launched
    }

    /**
     * Triggers Adsterra Smartlink when a Public Edition viewer performs a browse filter/search action.
     */
    fun onBrowseActionTriggered(
        context: Context? = null,
        nowMs: Long = System.currentTimeMillis()
    ): Boolean = synchronized(pacingLock) {
        if (!isAdsEnabled || _isInPipModeFlow.value || !isAdsterraSmartlinkConfigured) {
            return@synchronized false
        }
        if (lastShownAtMs > 0L && (nowMs - lastShownAtMs) in 0L until INTERSTITIAL_COOLDOWN_MS) {
            return@synchronized false
        }
        val activeActivity = resolveActiveActivity(context)
        val launched = launchRotatedSmartlinkWithFailover(
            context = activeActivity ?: context ?: appContext,
            nowMs = nowMs
        )
        if (launched) {
            lastShownAtMs = nowMs
        }
        launched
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
    ): Boolean = synchronized(pacingLock) {
        if (!isAdsEnabled || _isInPipModeFlow.value || (!isAdMobInterstitialConfigured && !isAdsterraSmartlinkConfigured)) {
            return@synchronized false
        }
        if (isVideoScreen || isCleanViewOrLocked) return@synchronized false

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
        if (!eligible) return@synchronized false

        val resolvedActivity = resolveActiveActivity(activity)
        val canLaunch = testExternalBrowserLauncherOverride != null ||
            resolvedActivity != null ||
            appContext != null
        if (!canLaunch) return@synchronized false

        val launched = launchRotatedSmartlinkWithFailover(
            context = resolvedActivity ?: appContext,
            nowMs = nowMs
        )
        if (launched) {
            transitionsSinceLastAd = 0
            lastShownAtMs = nowMs
        }
        launched
    }

    fun adMobDiagnosticsSummary(): String {
        if (!isAdsEnabled) return "Ad-Free Personal Edition"
        return "Adsterra Active (${activeSmartlinkUrls().size} Smartlinks Ready)"
    }

    internal fun resetForTesting() {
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
        providerFailureTimestamps.clear()
        smartlinkRotationCursor.set(0)
        currentActivityRef = null
        pacingPrefs?.edit { putInt(KEY_EPISODE_COUNTER, 0) }
        _isInPipModeFlow.value = false
        initialized.set(false)
        lastShownAtMs = 0L
        lastVideoWatchAdAtMs = 0L
        lastExternalAdClickAtMs = 0L
        transitionsSinceLastAd = 0
        episodeTransitionsSinceLastAd = 0
    }
}
