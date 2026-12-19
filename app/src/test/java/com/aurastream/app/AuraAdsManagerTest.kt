package com.aurastream.app

import com.aurastream.app.data.AdProvider
import com.aurastream.app.data.AuraAdsManager
import com.aurastream.app.data.AuraSecurityGuard
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AuraAdsManagerTest {

    @After
    fun tearDown() {
        AuraAdsManager.resetForTesting()
    }

    @Test
    fun personalEditionDefaultsToAdFreeAndSuppressesAllAds() {
        AuraAdsManager.testAdsEnabledOverride = false
        val launchedUrls = mutableListOf<String>()
        AuraAdsManager.testExternalBrowserLauncherOverride = { url ->
            launchedUrls.add(url)
            true
        }

        assertFalse(AuraAdsManager.isAdsEnabled)
        assertFalse(AuraSecurityGuard.isPublicRestrictedUi)
        assertEquals("Personal Edition", AuraAdsManager.editionShortLabel())
        assertEquals("Personal Edition (Ad-Free)", AuraAdsManager.editionBadgeLabel())
        assertEquals(
            AdProvider.NONE to AdProvider.NONE,
            AuraAdsManager.selectPlacementProviders(
                placementKey = "categories",
                adsEnabled = false,
                admobAvailable = true,
                adsterraBannerAvailable = true
            )
        )
        assertFalse(
            AuraAdsManager.shouldShowInterstitial(
                adsEnabled = false,
                isVideoScreen = false,
                isCleanViewOrLocked = false,
                transitionsSinceLastAd = 10,
                lastShownAtMs = 0L,
                nowMs = 500_000L
            )
        )
        assertFalse(
            AuraAdsManager.onMeaningfulNavigation(
                activity = null,
                isVideoScreen = false,
                isCleanViewOrLocked = false,
                nowMs = 500_000L
            )
        )
        assertFalse(AuraAdsManager.onEpisodeTransition(nowMs = 500_000L))
        assertFalse(AuraAdsManager.onDownloadTriggered(nowMs = 500_000L))
        assertFalse(AuraAdsManager.openExternalAdUrl(context = null, nowMs = 500_000L))
        assertTrue("Personal Edition must never launch external ad URLs", launchedUrls.isEmpty())
    }

    @Test
    fun publicEditionEnforcesTransitionThresholdCooldownAndVideoSuppression() {
        AuraAdsManager.testAdsEnabledOverride = true
        assertTrue(AuraAdsManager.isAdsEnabled)
        assertTrue(AuraSecurityGuard.isPublicRestrictedUi)
        assertEquals("Public Edition", AuraAdsManager.editionShortLabel())

        // Below minimum transition count -> suppressed
        assertFalse(
            AuraAdsManager.shouldShowInterstitial(
                adsEnabled = true,
                isVideoScreen = false,
                isCleanViewOrLocked = false,
                transitionsSinceLastAd = AuraAdsManager.MIN_TRANSITIONS_BEFORE_INTERSTITIAL - 1,
                lastShownAtMs = 0L,
                nowMs = 1_000_000L
            )
        )

        // Never shown via navigation trigger during video playback or Clean View
        assertFalse(
            AuraAdsManager.shouldShowInterstitial(
                adsEnabled = true,
                isVideoScreen = true,
                isCleanViewOrLocked = false,
                transitionsSinceLastAd = 10,
                lastShownAtMs = 0L,
                nowMs = 1_000_000L
            )
        )
        assertFalse(
            AuraAdsManager.shouldShowInterstitial(
                adsEnabled = true,
                isVideoScreen = false,
                isCleanViewOrLocked = true,
                transitionsSinceLastAd = 10,
                lastShownAtMs = 0L,
                nowMs = 1_000_000L
            )
        )

        // Eligible on non-player screen once threshold reached and no prior ad shown
        assertTrue(
            AuraAdsManager.shouldShowInterstitial(
                adsEnabled = true,
                isVideoScreen = false,
                isCleanViewOrLocked = false,
                transitionsSinceLastAd = AuraAdsManager.MIN_TRANSITIONS_BEFORE_INTERSTITIAL,
                lastShownAtMs = 0L,
                nowMs = 1_000_000L
            )
        )

        // Suppressed during cooldown window, then eligible again once elapsed
        assertFalse(
            AuraAdsManager.shouldShowInterstitial(
                adsEnabled = true,
                isVideoScreen = false,
                isCleanViewOrLocked = false,
                transitionsSinceLastAd = 6,
                lastShownAtMs = 1_000_000L,
                nowMs = 1_000_000L + AuraAdsManager.INTERSTITIAL_COOLDOWN_MS - 1L
            )
        )
        assertTrue(
            AuraAdsManager.shouldShowInterstitial(
                adsEnabled = true,
                isVideoScreen = false,
                isCleanViewOrLocked = false,
                transitionsSinceLastAd = 6,
                lastShownAtMs = 1_000_000L,
                nowMs = 1_000_000L + AuraAdsManager.INTERSTITIAL_COOLDOWN_MS
            )
        )
    }

    @Test
    fun adsterraOnlyModeRoutesBrowseBannersAndOpensNormalExternalBrowserWithPacing() {
        AuraAdsManager.testAdsEnabledOverride = true
        AuraAdsManager.testAdMobAppIdOverride = ""
        AuraAdsManager.testAdMobBannerUnitIdOverride = ""
        AuraAdsManager.testAdMobInterstitialUnitIdOverride = ""
        AuraAdsManager.testAdMobNativeUnitIdOverride = ""
        val launchedUrls = mutableListOf<String>()
        AuraAdsManager.testExternalBrowserLauncherOverride = { url ->
            launchedUrls.add(url)
            true
        }

        assertFalse(AuraAdsManager.isAdMobAppConfigured)
        assertFalse(AuraAdsManager.isAdMobBannerConfigured)
        assertFalse(AuraAdsManager.isAdMobInterstitialConfigured)
        assertTrue(AuraAdsManager.isAdsterraConfigured)
        assertEquals("Public Edition (Adsterra)", AuraAdsManager.editionBadgeLabel())

        // Browse banners use Adsterra Banner primary + Adsterra Smartlink fallback (zero Monetag)
        assertEquals(
            AdProvider.ADSTERRA_BANNER to AdProvider.ADSTERRA_SMARTLINK,
            AuraAdsManager.selectPlacementProviders(
                placementKey = "categories",
                adsEnabled = true,
                admobAvailable = false,
                adsterraBannerAvailable = true,
                adsterraNativeAvailable = false,
                adsterraSmartlinkAvailable = true
            )
        )
        assertEquals(
            AdProvider.ADSTERRA_SMARTLINK to AdProvider.ADSTERRA_BANNER,
            AuraAdsManager.selectPlacementProviders(
                placementKey = "downloads",
                adsEnabled = true,
                admobAvailable = false,
                adsterraBannerAvailable = true,
                adsterraNativeAvailable = false,
                adsterraSmartlinkAvailable = true
            )
        )

        // Banner copy uses Adsterra-only sponsored tag
        val copy = AuraAdsManager.directLinkBannerCopy("categories")
        assertEquals("SPONSORED • ADSTERRA", copy.badge)

        // Every episode (EPISODES_PER_AD_BREAK = 1) opens Adsterra Smartlink normally, respecting INTERSTITIAL_COOLDOWN_MS (12s)
        val t0 = 500_000L
        assertTrue(AuraAdsManager.onEpisodeTransition(nowMs = t0))
        assertFalse(AuraAdsManager.onEpisodeTransition(nowMs = t0 + 1_000L))
        assertEquals(listOf(AuraAdsManager.adsterraSmartlinkUrl), launchedUrls)

        // Download trigger respects cooldown, then rotates to backup Smartlink after cooldown elapses
        assertFalse(AuraAdsManager.onDownloadTriggered(nowMs = t0 + 5_000L))
        val tAfterCooldown = t0 + AuraAdsManager.INTERSTITIAL_COOLDOWN_MS
        assertTrue(AuraAdsManager.onDownloadTriggered(nowMs = tAfterCooldown))
        assertEquals(
            listOf(AuraAdsManager.adsterraSmartlinkUrl, AuraAdsManager.adsterraBackupSmartlinkUrl),
            launchedUrls
        )

        // Video watch trigger respects VIDEO_WATCH_AD_COOLDOWN_MS (8s), then rotates back to primary Smartlink
        assertFalse(AuraAdsManager.onVideoWatchRequested(nowMs = tAfterCooldown + 3_000L))
        val tWatch = tAfterCooldown + AuraAdsManager.VIDEO_WATCH_AD_COOLDOWN_MS
        assertTrue(AuraAdsManager.onVideoWatchRequested(nowMs = tWatch))
        assertEquals(3, launchedUrls.size)

        // Meaningful non-video navigation triggers on 1st transition (MIN_TRANSITIONS_BEFORE_INTERSTITIAL = 1) after cooldown
        val tNav = tWatch + AuraAdsManager.INTERSTITIAL_COOLDOWN_MS
        assertTrue(AuraAdsManager.onMeaningfulNavigation(null, isVideoScreen = false, isCleanViewOrLocked = false, nowMs = tNav))
        assertFalse(AuraAdsManager.onMeaningfulNavigation(null, isVideoScreen = false, isCleanViewOrLocked = false, nowMs = tNav + 1_000L))
        assertEquals(4, launchedUrls.size)

        // Browse action trigger fires after cooldown in Public Edition and respects cooldown/PiP/Personal Edition guards
        val tBrowse = tNav + AuraAdsManager.INTERSTITIAL_COOLDOWN_MS
        assertTrue(AuraAdsManager.onBrowseActionTriggered(nowMs = tBrowse))
        assertFalse(AuraAdsManager.onBrowseActionTriggered(nowMs = tBrowse + 1_000L))
        assertEquals(5, launchedUrls.size)

        // Rapid double-tap on sponsored banner is debounced (800ms)
        val tTap = tBrowse + AuraAdsManager.INTERSTITIAL_COOLDOWN_MS
        assertTrue(AuraAdsManager.openExternalAdUrl(context = null, rawUrl = AuraAdsManager.adsterraSmartlinkUrl, nowMs = tTap))
        assertFalse(AuraAdsManager.openExternalAdUrl(context = null, rawUrl = AuraAdsManager.adsterraSmartlinkUrl, nowMs = tTap + 400L))
        assertTrue(AuraAdsManager.openExternalAdUrl(context = null, rawUrl = AuraAdsManager.adsterraSmartlinkUrl, nowMs = tTap + 900L))
        assertEquals(7, launchedUrls.size)
    }

    @Test
    fun hybridAdMobAndAdsterraReadinessSupportsCircuitBreakerFailover() {
        AuraAdsManager.testAdsEnabledOverride = true

        assertEquals(
            "AdMob + Adsterra",
            AuraAdsManager.activeAdNetworksSummary(
                admobConfigured = true,
                adsterraConfigured = true
            )
        )
        assertEquals(
            "Adsterra",
            AuraAdsManager.activeAdNetworksSummary(
                admobConfigured = false,
                adsterraConfigured = true
            )
        )

        // When AdMob + Adsterra are both configured (non-native slot), AdMob Banner leads with Adsterra Banner fallback
        assertEquals(
            AdProvider.ADMOB to AdProvider.ADSTERRA_BANNER,
            AuraAdsManager.selectPlacementProviders(
                placementKey = "categories",
                adsEnabled = true,
                admobAvailable = true,
                admobNativeAvailable = false,
                adsterraBannerAvailable = true,
                adsterraNativeAvailable = false,
                adsterraSmartlinkAvailable = true
            )
        )

        // Circuit breaker: if AdMob fails on Categories, Adsterra Banner is promoted to primary
        AuraAdsManager.recordProviderFailure(AdProvider.ADMOB, nowMs = 50_000L)
        assertTrue(AuraAdsManager.isProviderCoolingDown(AdProvider.ADMOB, nowMs = 60_000L))
        assertEquals(
            AdProvider.ADSTERRA_BANNER to AdProvider.ADSTERRA_SMARTLINK,
            AuraAdsManager.selectPlacementProviders(
                placementKey = "categories",
                adsEnabled = true,
                admobAvailable = true,
                admobNativeAvailable = false,
                adsterraBannerAvailable = true,
                adsterraNativeAvailable = false,
                adsterraSmartlinkAvailable = true,
                nowMs = 60_000L
            )
        )
    }

    @Test
    fun adMobAndAdsterraCredentialValidationHtmlBuilderAndIntentParsingVerifyLiveIds() {
        assertTrue(AuraAdsManager.isValidAdMobAppId("ca-app-pub-5356761432305414~7696108176"))
        assertTrue(AuraAdsManager.isValidAdUnitId("ca-app-pub-5356761432305414/9405821846"))
        assertTrue(AuraAdsManager.isValidAdUnitId("ca-app-pub-5356761432305414/9804055909"))
        assertTrue(AuraAdsManager.isValidAdUnitId("ca-app-pub-5356761432305414/5760869116"))
        assertEquals(
            AdProvider.ADMOB_NATIVE to AdProvider.ADSTERRA_SMARTLINK,
            AuraAdsManager.selectPlacementProviders(
                placementKey = "profile",
                adsEnabled = true,
                admobAvailable = true,
                admobNativeAvailable = true,
                adsterraBannerAvailable = true,
                adsterraSmartlinkAvailable = true
            )
        )
        // Full failover chain degrades cleanly all the way to Adsterra Smartlink
        assertEquals(
            listOf(
                AdProvider.ADMOB,
                AdProvider.ADMOB_NATIVE,
                AdProvider.ADSTERRA_BANNER,
                AdProvider.ADSTERRA_SMARTLINK
            ),
            AuraAdsManager.selectPlacementChain(
                placementKey = "categories",
                adsEnabled = true,
                admobAvailable = true,
                admobNativeAvailable = true,
                adsterraBannerAvailable = true,
                adsterraSmartlinkAvailable = true
            )
        )
        // Banner failure cooldown must NOT silence Interstitial provider
        AuraAdsManager.recordProviderFailure(AdProvider.ADMOB, nowMs = 90_000L)
        assertTrue(AuraAdsManager.isProviderCoolingDown(AdProvider.ADMOB, nowMs = 95_000L))
        assertFalse(AuraAdsManager.isProviderCoolingDown(AdProvider.ADMOB_INTERSTITIAL, nowMs = 95_000L))

        // Active Picture-in-Picture mode suppresses intrusive episode/download ad launches
        AuraAdsManager.testAdsEnabledOverride = true
        val pipLaunched = mutableListOf<String>()
        AuraAdsManager.testExternalBrowserLauncherOverride = { url -> pipLaunched.add(url); true }
        AuraAdsManager.setPipModeState(true)
        assertFalse(AuraAdsManager.onDownloadTriggered(nowMs = 900_000L))
        assertTrue("PiP mode must suppress external ad launches", pipLaunched.isEmpty())
        AuraAdsManager.setPipModeState(false)

        // Edition-aware auto-updater picks matching Personal vs Public APK asset
        val releaseAssets = kotlinx.serialization.json.Json.parseToJsonElement(
            """[
                {"name":"AuraStream_v0.1.128_personal_release.apk","browser_download_url":"https://example.com/personal.apk","size":9200000},
                {"name":"AuraStream_v0.1.128_public_ads_release.apk","browser_download_url":"https://example.com/public.apk","size":11500000}
            ]"""
        ) as kotlinx.serialization.json.JsonArray
        assertEquals(
            "AuraStream_v0.1.128_personal_release.apk",
            com.aurastream.app.data.AppUpdater.selectBestApkAsset(releaseAssets, isPublicEdition = false)?.name
        )
        assertEquals(
            "AuraStream_v0.1.128_public_ads_release.apk",
            com.aurastream.app.data.AppUpdater.selectBestApkAsset(releaseAssets, isPublicEdition = true)?.name
        )
        assertTrue(AuraAdsManager.isValidAdMobAppId("ca-app-pub-3940256099942544~3347511713"))
        assertFalse(AuraAdsManager.isValidAdMobAppId(""))
        assertTrue(AuraAdsManager.isValidAdUnitId("ca-app-pub-3940256099942544/6300978111"))
        assertFalse(AuraAdsManager.isValidAdUnitId(""))

        val sampleAdsterraKey = "a31294850c38d8989496b84e96560174"
        assertTrue(AuraAdsManager.isValidAdsterraKey(sampleAdsterraKey))
        assertTrue(AuraAdsManager.isValidAdsterraKey(BuildConfig.ADSTERRA_BANNER_KEY))
        assertTrue(AuraAdsManager.isValidAdsterraPlacementId("32648680"))
        assertTrue(AuraAdsManager.isValidAdsterraPlacementId(BuildConfig.ADSTERRA_PLACEMENT_ID))
        assertTrue(AuraAdsManager.isValidAdsterraSmartlink("https://auctionr.org/4/a31294850c38d8989496b84e96560174"))

        val cleanUa = AuraAdsManager.buildChromeCompatibleUserAgent(
            "Mozilla/5.0 (Linux; Android 15; Pixel 9; wv) AppleWebKit/537.36 (KHTML, like Gecko) Version/4.0 Chrome/131.0.0.0 Mobile Safari/537.36"
        )
        assertFalse(cleanUa.contains("; wv"))
        assertFalse(cleanUa.contains("Version/4.0"))

        val bannerHtml = AuraAdsManager.buildAdsterraHtml(
            provider = AdProvider.ADSTERRA_BANNER,
            bannerKey = sampleAdsterraKey,
            scriptHost = "www.highperformanceformat.com",
            placementId = "32648680",
            smartlinkUrl = "https://auctionr.org/4/a31294850c38d8989496b84e96560174",
            isDarkTheme = true
        )
        assertTrue(bannerHtml.contains("atOptions"))
        assertTrue(bannerHtml.contains("32648680"))
        assertFalse("Banner HTML must not reference Monetag", bannerHtml.contains("uplcm.com"))
        assertTrue("Expected MutationObserver creative sync script", bannerHtml.contains("MutationObserver"))
        assertTrue("Expected invoke.js script error flag", bannerHtml.contains("__auraScriptError"))

        // Intent & market:// offer resolution decodes HTTPS fallbacks and Play Store package listings
        val intentUrl = "intent://offer.example/open#Intent;scheme=https;package=com.example.app;S.browser_fallback_url=https%3A%2F%2Fpartner.example.com%2Foffer%3Fid%3D42;end"
        assertEquals(
            "https://partner.example.com/offer?id=42",
            AuraAdsManager.extractBrowserFallbackUrl(intentUrl)
        )
        assertEquals(
            "https://partner.example.com/offer?id=42",
            AuraAdsManager.resolveNonHttpOfferUrl(intentUrl)
        )
        assertEquals(
            "https://play.google.com/store/apps/details?id=com.partner.game",
            AuraAdsManager.resolveNonHttpOfferUrl("market://details?id=com.partner.game")
        )
        assertEquals(
            "https://play.google.com/store/apps/details?id=com.partner.app",
            AuraAdsManager.resolveNonHttpOfferUrl("intent://open#Intent;scheme=app;package=com.partner.app;end")
        )
        val unsafeIntentUrl = "intent://x#Intent;S.browser_fallback_url=javascript%3Aalert(1);end"
        assertEquals(null, AuraAdsManager.extractBrowserFallbackUrl(unsafeIntentUrl))

        // Adaptive banner width fits strictly inside bounded container width (prevents AdMob clipping)
        assertEquals(328, AuraAdsManager.computeAdaptiveBannerWidthDp(availableWidthDp = 328, fallbackScreenWidthDp = 360))
        assertEquals(608, AuraAdsManager.computeAdaptiveBannerWidthDp(availableWidthDp = 608, fallbackScreenWidthDp = 1200))
        assertEquals(280, AuraAdsManager.computeAdaptiveBannerWidthDp(availableWidthDp = 240, fallbackScreenWidthDp = 320))
        assertEquals(728, AuraAdsManager.computeAdaptiveBannerWidthDp(availableWidthDp = 1000, fallbackScreenWidthDp = 1200))
        assertEquals(368, AuraAdsManager.computeAdaptiveBannerWidthDp(availableWidthDp = 0, fallbackScreenWidthDp = 400))
    }

    @Test
    fun securityGuardAuthorizesSeparatePersonalAndPublicPackagesAndDeobfuscatesSecrets() {
        assertEquals("com.aurastream.app", AuraSecurityGuard.PERSONAL_PACKAGE_NAME)
        assertEquals("com.aurastream.publicapp", AuraSecurityGuard.PUBLIC_PACKAGE_NAME)

        val keyBytes = AuraSecurityGuard.resolveCoverAesKeyBytes()
        val ivBytes = AuraSecurityGuard.resolveCoverAesIvBytes()
        assertEquals(16, keyBytes.size)
        assertEquals(16, ivBytes.size)

        val node1 = AuraSecurityGuard.resolveUpstreamNode1Url()
        val node2 = AuraSecurityGuard.resolveUpstreamNode2Url()
        val node3 = AuraSecurityGuard.resolveUpstreamNode3Url()
        assertTrue(node1.startsWith("https://"))
        assertTrue(node2.startsWith("https://"))
        assertTrue(node3.startsWith("https://"))

        val rawLeak = "Loading live catalog from $node1... Failed on ${AuraSecurityGuard.resolveUpstreamHost2()} and ${AuraSecurityGuard.resolvePublishJsUrl()}"
        val scrubbed = AuraSecurityGuard.maskSecretDomains(rawLeak)
        assertFalse(scrubbed.contains(AuraSecurityGuard.resolveUpstreamHost1()))
        assertFalse(scrubbed.contains(AuraSecurityGuard.resolveUpstreamHost2()))
        assertFalse(scrubbed.contains(AuraSecurityGuard.resolveUpstreamPagesHost()))
        assertTrue(scrubbed.contains("Aura Cloud Node Alpha"))
        assertTrue(scrubbed.contains("Aura Cloud Node Beta"))

        val roundTrip = "AuraStreamProtectedSecret".toByteArray(Charsets.UTF_8)
        val encoded = AuraSecurityGuard.encodeXorMask(roundTrip)
        val decoded = AuraSecurityGuard.decodeXorMask(encoded)
        assertArrayEquals(roundTrip, decoded)
        assertEquals("Node #1", AuraSecurityGuard.publicSafeLineLabel(0))

        assertEquals("aura://node-alpha", AuraSecurityGuard.encodeNodeAliasForStorage(node1))
        assertEquals("aura://node-beta", AuraSecurityGuard.encodeNodeAliasForStorage(node2))
        assertEquals("aura://node-gamma", AuraSecurityGuard.encodeNodeAliasForStorage(node3))
        assertEquals(node1, AuraSecurityGuard.decodeNodeAliasFromStorage("aura://node-alpha"))
        assertEquals(node2, AuraSecurityGuard.decodeNodeAliasFromStorage("aura://node-beta"))
        assertEquals(node3, AuraSecurityGuard.decodeNodeAliasFromStorage("aura://node-gamma"))
        assertEquals("http://127.0.0.1:8080", AuraSecurityGuard.encodeNodeAliasForStorage("http://127.0.0.1:8080"))
        assertEquals("http://127.0.0.1:8080", AuraSecurityGuard.decodeNodeAliasFromStorage("http://127.0.0.1:8080"))
    }

    @Test
    fun hybridDramaTranslatorExpandsEnglishSearchQueriesLocallyWithCaching() = kotlinx.coroutines.test.runTest {
        com.aurastream.app.data.HybridDramaTranslator.resetForTesting()
        try {
            val localKeywords = com.aurastream.app.data.HybridDramaTranslator.expandEnglishSearchToChineseKeywords("flash marriage billionaire")
            assertTrue("Offline search expansion should yield Chinese keywords", localKeywords.isNotEmpty())
            assertTrue(localKeywords.any { it in setOf("闪婚", "先婚后爱", "总裁", "霸总", "首富") })

            var callCount = 0
            com.aurastream.app.data.HybridDramaTranslator.testSearchExpanderOverride = { query ->
                callCount++
                if (query.contains("time travel", ignoreCase = true)) {
                    listOf("穿越", "重生")
                } else {
                    emptyList()
                }
            }
            val first = com.aurastream.app.data.HybridDramaTranslator.expandEnglishSearchToChineseKeywords("time travel heiress")
            val second = com.aurastream.app.data.HybridDramaTranslator.expandEnglishSearchToChineseKeywords("Time Travel Heiress")
            assertEquals(listOf("穿越", "重生"), first)
            assertEquals(listOf("穿越", "重生"), second)
            assertEquals("Cached expansion should avoid duplicate call", 1, callCount)
        } finally {
            com.aurastream.app.data.HybridDramaTranslator.resetForTesting()
        }
    }

    @Test
    fun securityGuardMasksSecretTokensForLocalStorageCleanly() {
        val sampleToken = "local_session_token_9876543210"
        val storedToken = AuraSecurityGuard.encodeSecretTokenForStorage(sampleToken)
        assertTrue(storedToken.startsWith("obf1:"))
        assertFalse(storedToken.contains(sampleToken))
        assertEquals(sampleToken, AuraSecurityGuard.decodeSecretTokenFromStorage(storedToken))
    }

    @Test
    fun apiClientCoalesceInFlightDeduplicatesConcurrentRequestsAndAllowsForceRefresh() = kotlinx.coroutines.runBlocking {
        val executions = java.util.concurrent.atomic.AtomicInteger(0)
        val entered = java.util.concurrent.CountDownLatch(1)
        val gate = kotlinx.coroutines.CompletableDeferred<Unit>()
        val key = "test_coalesce_${System.nanoTime()}"

        val results = kotlinx.coroutines.coroutineScope {
            val jobs = (1..5).map {
                async(Dispatchers.Default) {
                    com.aurastream.app.data.AuraApiClient.coalesceInFlight(key = key, forceRefresh = false) {
                        executions.incrementAndGet()
                        entered.countDown()
                        gate.await()
                        "payload_shared"
                    }
                }
            }
            entered.await(3, java.util.concurrent.TimeUnit.SECONDS)
            kotlinx.coroutines.delay(50L)
            gate.complete(Unit)
            jobs.awaitAll()
        }

        assertEquals(List(5) { "payload_shared" }, results)
        assertEquals("5 concurrent callers must coalesce into 1 upstream execution", 1, executions.get())

        val refreshed = com.aurastream.app.data.AuraApiClient.coalesceInFlight(key = key, forceRefresh = true) {
            executions.incrementAndGet()
            "payload_fresh"
        }
        assertEquals("payload_fresh", refreshed)
        assertEquals(2, executions.get())
    }

    @Test
    fun boundedApiMemoryCachePrunesExpiredEntriesAndEnforcesMaxLimit() {
        com.aurastream.app.data.AuraApiClient.clearApiCache()
        try {
            com.aurastream.app.data.AuraApiClient.putMemoryCache("expired_1", -5_000L, "old", maxEntries = 4)
            com.aurastream.app.data.AuraApiClient.putMemoryCache("expired_2", -1_000L, "old", maxEntries = 4)
            for (i in 1..16) {
                com.aurastream.app.data.AuraApiClient.putMemoryCache(
                    key = "live_$i",
                    ttlMs = (i * 10_000L),
                    value = "v_$i",
                    maxEntries = 4
                )
            }
            assertTrue(
                "Bounded memory cache must auto-trim instead of growing without bound",
                com.aurastream.app.data.AuraApiClient.apiCacheEntryCount() <= 12
            )
            com.aurastream.app.data.AuraApiClient.trimMemoryCache(maxEntries = 4)
            assertEquals(4, com.aurastream.app.data.AuraApiClient.apiCacheEntryCount())
        } finally {
            com.aurastream.app.data.AuraApiClient.clearApiCache()
        }
    }

    @Test
    fun allNineBrowsePlacementsHaveCompleteFailoverChainsAndVerifyLiveSmartlink() {
        AuraAdsManager.testAdsEnabledOverride = true
        val slots = listOf(
            "categories",
            "search",
            "profile",
            "settings",
            "downloads",
            "rankings",
            "topics",
            "tags",
            "community"
        )
        for (slot in slots) {
            val chain = AuraAdsManager.selectPlacementChain(
                placementKey = slot,
                adsEnabled = true,
                admobAvailable = true,
                admobNativeAvailable = true,
                adsterraBannerAvailable = true,
                adsterraSmartlinkAvailable = true
            )
            assertEquals("Slot '$slot' must have 4-stage failover chain", 4, chain.size)
            assertTrue("Slot '$slot' chain must include ADSTERRA_SMARTLINK", chain.contains(AdProvider.ADSTERRA_SMARTLINK))
            val copy = AuraAdsManager.directLinkBannerCopy(slot)
            assertTrue(copy.title.isNotBlank())
            assertTrue(copy.cta.isNotBlank())
        }
    }

    @Test
    fun publicEditionForcedAdEnforcesAntiBypassEarlyReturnAndAutoUnlocksAtZero() {
        AuraAdsManager.testAdsEnabledOverride = true
        val launchedUrls = mutableListOf<String>()
        AuraAdsManager.testExternalBrowserLauncherOverride = { url ->
            launchedUrls.add(url)
            true
        }

        val t0 = 2_000_000L
        assertTrue(AuraAdsManager.onEpisodeTransition(nowMs = t0))
        assertEquals(1, launchedUrls.size)

        // Viewer immediately slams Back after 1 second (< 5s required view time) -> activates anti-bypass gate
        AuraAdsManager.onHostActivityResumed(activity = null, nowMs = t0 + 1_000L)
        val gate = AuraAdsManager.forcedAdBreakFlow.value
        assertTrue("Early return from external ad must activate forced ad break gate", gate != null)
        assertTrue(gate!!.returnedEarly)
        assertTrue(AuraAdsManager.isPlaybackPausedByAdFlow.value)
        assertEquals(4, gate.remainingSeconds)

        // Ticking countdown to 0s automatically clears gate and resumes playback
        assertFalse(AuraAdsManager.tickForcedAdBreak(gate.sessionId))
        assertEquals(3, AuraAdsManager.forcedAdBreakFlow.value?.remainingSeconds)
        assertFalse(AuraAdsManager.tickForcedAdBreak(gate.sessionId))
        assertFalse(AuraAdsManager.tickForcedAdBreak(gate.sessionId))
        assertTrue(AuraAdsManager.tickForcedAdBreak(gate.sessionId))
        assertEquals(null, AuraAdsManager.forcedAdBreakFlow.value)
        assertFalse(AuraAdsManager.isPlaybackPausedByAdFlow.value)

        // Next episode break where viewer stays >= 5s unlocks immediately with zero gate
        val tNext = t0 + AuraAdsManager.INTERSTITIAL_COOLDOWN_MS + 5_000L
        assertTrue(AuraAdsManager.onEpisodeTransition(nowMs = tNext))
        AuraAdsManager.onHostActivityResumed(activity = null, nowMs = tNext + 6_000L)
        assertEquals(null, AuraAdsManager.forcedAdBreakFlow.value)
        assertFalse(AuraAdsManager.isPlaybackPausedByAdFlow.value)
        assertTrue(AuraAdsManager.adMobDiagnosticsSummary().contains("2 Completed"))
    }

    @Test
    fun publicEditionForcedAdSupportsWelcomeBackResumeOfflineGuardAndReopenFromGate() {
        AuraAdsManager.testAdsEnabledOverride = true
        val launchedUrls = mutableListOf<String>()
        AuraAdsManager.testExternalBrowserLauncherOverride = { url ->
            launchedUrls.add(url)
            true
        }

        // Offline network guard suppresses broken external browser launches
        AuraAdsManager.testNetworkConnectedOverride = false
        assertFalse(AuraAdsManager.onVideoWatchRequested(nowMs = 3_000_000L))
        assertFalse(AuraAdsManager.onEpisodeTransition(nowMs = 3_000_000L))
        assertFalse(AuraAdsManager.onDownloadTriggered(nowMs = 3_000_000L))
        assertTrue("Offline device must not open external browser ad URLs", launchedUrls.isEmpty())

        // Restore online connectivity and test welcome-back background-return forced ad
        AuraAdsManager.testNetworkConnectedOverride = true
        val bgAt = 4_000_000L
        AuraAdsManager.onAppBackgrounded(nowMs = bgAt)
        assertFalse(
            "Short background (< 60s) must not trigger welcome-back forced ad",
            AuraAdsManager.onAppForegroundResume(nowMs = bgAt + 30_000L)
        )

        AuraAdsManager.onAppBackgrounded(nowMs = bgAt)
        assertTrue(
            "Returning after >= 60s in background must trigger welcome-back forced ad on Public Edition",
            AuraAdsManager.onAppForegroundResume(nowMs = bgAt + AuraAdsManager.APP_RESUME_AD_THRESHOLD_MS)
        )
        assertEquals(1, launchedUrls.size)

        // Early return activates gate; tapping Open Sponsor Offer re-opens rotated Smartlink
        val resumeAt = bgAt + AuraAdsManager.APP_RESUME_AD_THRESHOLD_MS + 500L
        AuraAdsManager.onHostActivityResumed(activity = null, nowMs = resumeAt)
        assertTrue(AuraAdsManager.forcedAdBreakFlow.value != null)
        assertTrue(AuraAdsManager.reopenSponsorOfferFromGate(nowMs = resumeAt + 1_000L))
        assertEquals(2, launchedUrls.size)

        // Personal Edition never triggers welcome-back forced ads or in-app gates
        AuraAdsManager.resetForTesting()
        AuraAdsManager.testAdsEnabledOverride = false
        AuraAdsManager.testExternalBrowserLauncherOverride = { url -> launchedUrls.add(url); true }
        AuraAdsManager.onAppBackgrounded(nowMs = bgAt)
        assertFalse(AuraAdsManager.onAppForegroundResume(nowMs = bgAt + AuraAdsManager.APP_RESUME_AD_THRESHOLD_MS + 5_000L))
        assertEquals(null, AuraAdsManager.forcedAdBreakFlow.value)
    }

    @Test
    fun bannerTapExemptsExternalLaunchFromBackgroundLockAndGateReopenRespectsOfflineGuard() {
        AuraAdsManager.testAdsEnabledOverride = true
        var shouldSucceed = false
        AuraAdsManager.testExternalBrowserLauncherOverride = { shouldSucceed }

        val t0 = 5_000_000L
        // Failed launch rolls back external-launch grace so normal backgrounding still works
        assertFalse(AuraAdsManager.openNextSmartlinkWithFailover(nowMs = t0))
        assertFalse(AuraAdsManager.isExternalAdLaunchActiveAt(t0 + 1_000L))

        // Successful banner tap marks external launch active so ON_STOP does not arm App Lock or Welcome-Back Ad
        shouldSucceed = true
        assertTrue(AuraAdsManager.openNextSmartlinkWithFailover(nowMs = t0 + 2_000L))
        assertTrue(AuraAdsManager.isExternalAdLaunchActiveAt(t0 + 3_000L))
        AuraAdsManager.onAppBackgrounded(nowMs = t0 + 3_000L)
        // Even after grace window expires, welcome-back ad must not trigger because leaving was due to a banner tap
        assertFalse(
            AuraAdsManager.onAppForegroundResume(
                nowMs = t0 + 3_000L + AuraAdsManager.EXTERNAL_AD_LAUNCH_GRACE_MS + AuraAdsManager.APP_RESUME_AD_THRESHOLD_MS
            )
        )

        // Forced ad gate reopen must not launch broken Chrome Custom Tab while offline
        AuraAdsManager.activateForcedAdGate(
            trigger = com.aurastream.app.data.ForcedAdTrigger.EPISODE_TRANSITION,
            smartlinkUrl = "https://auctionr.org/4/a31294850c38d8989496b84e96560174",
            totalSeconds = 6,
            nowMs = t0 + 10_000L
        )
        AuraAdsManager.testNetworkConnectedOverride = false
        assertFalse(AuraAdsManager.reopenSponsorOfferFromGate(nowMs = t0 + 12_000L))
    }
}


