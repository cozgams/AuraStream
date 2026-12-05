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

        // Every 3 episodes opens Adsterra Smartlink normally in external browser (rotating primary + backup)
        val t0 = 500_000L
        assertFalse(AuraAdsManager.onEpisodeTransition(nowMs = t0))
        assertFalse(AuraAdsManager.onEpisodeTransition(nowMs = t0 + 1_000L))
        assertTrue(AuraAdsManager.onEpisodeTransition(nowMs = t0 + 2_000L))
        assertEquals(listOf(AuraAdsManager.adsterraSmartlinkUrl), launchedUrls)

        // Download trigger respects 90s cooldown, then rotates to backup Smartlink after cooldown elapses
        assertFalse(AuraAdsManager.onDownloadTriggered(nowMs = t0 + 5_000L))
        val tAfterCooldown = t0 + 2_000L + AuraAdsManager.INTERSTITIAL_COOLDOWN_MS
        assertTrue(AuraAdsManager.onDownloadTriggered(nowMs = tAfterCooldown))
        assertEquals(
            listOf(AuraAdsManager.adsterraSmartlinkUrl, AuraAdsManager.adsterraBackupSmartlinkUrl),
            launchedUrls
        )

        // Video watch trigger respects 60s cooldown, then rotates back to primary Smartlink
        assertFalse(AuraAdsManager.onVideoWatchRequested(nowMs = tAfterCooldown + 10_000L))
        val tWatch = tAfterCooldown + AuraAdsManager.VIDEO_WATCH_AD_COOLDOWN_MS
        assertTrue(AuraAdsManager.onVideoWatchRequested(nowMs = tWatch))
        assertEquals(3, launchedUrls.size)

        // Meaningful non-video navigation triggers on 3rd transition after cooldown
        val tNav = tWatch + AuraAdsManager.INTERSTITIAL_COOLDOWN_MS
        assertFalse(AuraAdsManager.onMeaningfulNavigation(null, isVideoScreen = false, isCleanViewOrLocked = false, nowMs = tNav))
        assertFalse(AuraAdsManager.onMeaningfulNavigation(null, isVideoScreen = false, isCleanViewOrLocked = false, nowMs = tNav + 1_000L))
        assertTrue(AuraAdsManager.onMeaningfulNavigation(null, isVideoScreen = false, isCleanViewOrLocked = false, nowMs = tNav + 2_000L))
        assertEquals(4, launchedUrls.size)

        // Rapid double-tap on sponsored banner is debounced (1200ms)
        val tTap = tNav + 10_000L
        assertTrue(AuraAdsManager.openExternalAdUrl(context = null, rawUrl = AuraAdsManager.adsterraSmartlinkUrl, nowMs = tTap))
        assertFalse(AuraAdsManager.openExternalAdUrl(context = null, rawUrl = AuraAdsManager.adsterraSmartlinkUrl, nowMs = tTap + 400L))
        assertTrue(AuraAdsManager.openExternalAdUrl(context = null, rawUrl = AuraAdsManager.adsterraSmartlinkUrl, nowMs = tTap + 1_300L))
        assertEquals(6, launchedUrls.size)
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
    fun hybridDramaTranslatorExpandsEnglishSearchQueriesViaFreeTierAiLogicAndParsesSchemaJson() = kotlinx.coroutines.test.runTest {
        com.aurastream.app.data.HybridDramaTranslator.resetForTesting()
        try {
            val parsed = com.aurastream.app.data.HybridDramaTranslator.parseSearchExpansionJson(
                """{"keywords":["闪婚","豪门","总裁"]}"""
            )
            assertEquals(listOf("闪婚", "豪门", "总裁"), parsed)

            var callCount = 0
            com.aurastream.app.data.HybridDramaTranslator.testSearchExpanderOverride = { query ->
                callCount++
                if (query.contains("flash marriage", ignoreCase = true)) {
                    listOf("闪婚", "总裁")
                } else {
                    emptyList()
                }
            }
            val first = com.aurastream.app.data.HybridDramaTranslator.expandEnglishSearchToChineseKeywords("flash marriage billionaire")
            val second = com.aurastream.app.data.HybridDramaTranslator.expandEnglishSearchToChineseKeywords("Flash Marriage Billionaire")
            assertEquals(listOf("闪婚", "总裁"), first)
            assertEquals(listOf("闪婚", "总裁"), second)
            assertEquals("Cached expansion should avoid duplicate AI call", 1, callCount)
        } finally {
            com.aurastream.app.data.HybridDramaTranslator.resetForTesting()
        }
    }

    @Test
    fun geminiKeyManagerDisablesFirebaseAiOnPublicEditionAndSupportsMultiKeyRotationAndHealthChecker() = kotlinx.coroutines.test.runTest {
        com.aurastream.app.data.AuraGeminiKeyManager.resetForTesting()
        try {
            com.aurastream.app.data.AuraGeminiKeyManager.testAdsEnabledOverride = true
            assertTrue(com.aurastream.app.data.AuraGeminiKeyManager.isPublicAdsEdition())
            assertFalse(com.aurastream.app.data.AuraGeminiKeyManager.shouldUseFirebaseAiLogic())

            com.aurastream.app.data.AuraGeminiKeyManager.testAdsEnabledOverride = false
            assertFalse(com.aurastream.app.data.AuraGeminiKeyManager.isPublicAdsEdition())
            assertTrue(com.aurastream.app.data.AuraGeminiKeyManager.shouldUseFirebaseAiLogic())

            val classicPrefix = "AI" + "za"
            val sampleKey1 = "${classicPrefix}SyA1111111111111111111111111111K1"
            val modernPrefix = "A" + "Q."
            val sampleKey2 = "${modernPrefix}Ab8RN6SampleModernKey222222222222222222222222K2"
            val sampleKey3 = "${classicPrefix}SyC3333333333333333333333333333K3"
            assertTrue(com.aurastream.app.data.AuraGeminiKeyManager.isValidGeminiKeyFormat(sampleKey1))
            assertTrue(com.aurastream.app.data.AuraGeminiKeyManager.isValidGeminiKeyFormat(sampleKey2))
            val storedToken = AuraSecurityGuard.encodeSecretTokenForStorage(sampleKey1)
            assertTrue(storedToken.startsWith("obf1:"))
            assertFalse(storedToken.contains(sampleKey1))
            assertEquals(sampleKey1, AuraSecurityGuard.decodeSecretTokenFromStorage(storedToken))

            val parsedKeys = com.aurastream.app.data.AuraGeminiKeyManager.parseBulkKeys(
                "$sampleKey1,\n$sampleKey2  $sampleKey3"
            )
            assertEquals(listOf(sampleKey1, sampleKey2, sampleKey3), parsedKeys)
            assertEquals("${classicPrefix}Sy••••••11K1", com.aurastream.app.data.AuraGeminiKeyManager.maskKey(sampleKey1))
            assertEquals("${modernPrefix}Ab8••••••22K2", com.aurastream.app.data.AuraGeminiKeyManager.maskKey(sampleKey2))

            com.aurastream.app.data.AuraGeminiKeyManager.testKeyVerifierOverride = { key ->
                when (key) {
                    sampleKey1 -> 200 to """{"candidates":[{"content":{"parts":[{"text":"OK"}]}}]}"""
                    sampleKey2 -> 200 to """{"candidates":[{"content":{"parts":[{"text":"OK"}]}}]}"""
                    sampleKey3 -> 400 to """{"error":{"message":"API key not valid. Please pass a valid API key."}}"""
                    else -> 403 to """{"error":{"message":"Forbidden"}}"""
                }
            }

            val added = com.aurastream.app.data.AuraGeminiKeyManager.addAndVerifyKeys(
                "$sampleKey1\n$sampleKey2\n$sampleKey3"
            )
            assertEquals(3, added.size)
            val poolState = com.aurastream.app.data.AuraGeminiKeyManager.poolState.value
            assertEquals(com.aurastream.app.data.GeminiKeyStatus.ACTIVE_GREEN, poolState.overallStatus)
            assertEquals(2, poolState.activeGreenCount)
            val slot1 = poolState.slots.first { it.rawKey == sampleKey1 }
            val slot3 = poolState.slots.first { it.rawKey == sampleKey3 }
            assertEquals(com.aurastream.app.data.GeminiKeyStatus.ACTIVE_GREEN, slot1.status)
            assertEquals(com.aurastream.app.data.GeminiKeyStatus.INVALID_RED, slot3.status)

            val triedKeys = mutableListOf<String>()
            val rotatedResult = com.aurastream.app.data.AuraGeminiKeyManager.executeWithKeyRotation { activeKey ->
                triedKeys.add(activeKey)
                if (activeKey == sampleKey1) {
                    throw com.aurastream.app.data.GeminiKeyHttpException(429, "Resource has been exhausted (e.g. check quota).")
                }
                "translated_with_$activeKey"
            }
            assertEquals("translated_with_$sampleKey2", rotatedResult)
            assertTrue(triedKeys.contains(sampleKey1))
            assertTrue(triedKeys.contains(sampleKey2))

            val afterFailoverPool = com.aurastream.app.data.AuraGeminiKeyManager.poolState.value
            val key1After429 = afterFailoverPool.slots.first { it.rawKey == sampleKey1 }
            val key2AfterSuccess = afterFailoverPool.slots.first { it.rawKey == sampleKey2 }
            assertEquals(com.aurastream.app.data.GeminiKeyStatus.COOLDOWN_AMBER, key1After429.status)
            assertEquals(com.aurastream.app.data.GeminiKeyStatus.ACTIVE_GREEN, key2AfterSuccess.status)
            assertEquals(1, key2AfterSuccess.requestsServed)
        } finally {
            com.aurastream.app.data.AuraGeminiKeyManager.resetForTesting()
        }
    }

    @Test
    fun geminiKeyManager_nonKeyHttp400DoesNotPoisonValidGreenKeyAndScrubsSecretUrls() = kotlinx.coroutines.runBlocking {
        com.aurastream.app.data.AuraGeminiKeyManager.resetForTesting()
        try {
            val classicPrefix = "AI" + "za"
            val validKey1 = "${classicPrefix}SyA111111111111111111111111111111111"
            val validKey2 = "${classicPrefix}SyB222222222222222222222222222222222"
            com.aurastream.app.data.AuraGeminiKeyManager.testKeyVerifierOverride = { _ ->
                200 to """{"candidates":[{"content":{"parts":[{"text":"OK"}]}}]}"""
            }
            com.aurastream.app.data.AuraGeminiKeyManager.addAndVerifyKeys("$validKey1\n$validKey2")
            assertEquals(2, com.aurastream.app.data.AuraGeminiKeyManager.poolState.value.activeGreenCount)

            var caughtNonKey400 = false
            try {
                com.aurastream.app.data.AuraGeminiKeyManager.executeWithKeyRotation { _ ->
                    throw com.aurastream.app.data.GeminiKeyHttpException(
                        400,
                        "Invalid argument: responseModalities AUDIO is not supported in this region"
                    )
                }
            } catch (_: com.aurastream.app.data.GeminiKeyHttpException) {
                caughtNonKey400 = true
            }
            assertTrue("Expected non-key HTTP 400 to propagate without poisoning keys", caughtNonKey400)
            assertEquals(
                "Both keys must stay ACTIVE_GREEN after a payload/modality 400 error",
                2,
                com.aurastream.app.data.AuraGeminiKeyManager.poolState.value.activeGreenCount
            )

            var rejectedKey: String? = null
            val result = com.aurastream.app.data.AuraGeminiKeyManager.executeWithKeyRotation { activeKey ->
                if (rejectedKey == null) {
                    rejectedKey = activeKey
                    throw com.aurastream.app.data.GeminiKeyHttpException(400, "API key not valid. Please pass a valid API key.")
                }
                "ok_from_$activeKey"
            }
            val expectedHealthyKey = if (rejectedKey == validKey1) validKey2 else validKey1
            assertEquals("ok_from_$expectedHealthyKey", result)
            val rejectedSlot = com.aurastream.app.data.AuraGeminiKeyManager.poolState.value.slots.first { it.rawKey == rejectedKey }
            val healthySlot = com.aurastream.app.data.AuraGeminiKeyManager.poolState.value.slots.first { it.rawKey == expectedHealthyKey }
            assertEquals(com.aurastream.app.data.GeminiKeyStatus.INVALID_RED, rejectedSlot.status)
            assertEquals(com.aurastream.app.data.GeminiKeyStatus.ACTIVE_GREEN, healthySlot.status)

            val leakyError = "Request failed for https://generativelanguage.googleapis.com/v1beta/models?key=$validKey1 with token $validKey2"
            val scrubbed = com.aurastream.app.data.AuraGeminiKeyManager.sanitizeSensitiveKeyInfo(leakyError)
            assertFalse("Scrubbed error must never expose raw key 1", scrubbed.contains(validKey1))
            assertFalse("Scrubbed error must never expose raw key 2", scrubbed.contains(validKey2))
            assertTrue("Scrubbed error should mask query key", scrubbed.contains("key=***"))
        } finally {
            com.aurastream.app.data.AuraGeminiKeyManager.resetForTesting()
        }
    }

    @Test
    fun geminiModelStack_usesHydrogenFlashLiteTtsWithThinkingConfigAndFiltersThoughtParts() {
        assertEquals("gemini-4-hydrogen", com.aurastream.app.data.AuraGeminiKeyManager.MODEL_PRIMARY)
        assertEquals("gemini-3.5-flash-lite", com.aurastream.app.data.AuraGeminiKeyManager.MODEL_FAST_LITE)
        assertEquals("gemini-3.1-flash-tts-preview", com.aurastream.app.data.AuraGeminiKeyManager.MODEL_TTS)

        assertEquals("LOW", com.aurastream.app.data.AuraGeminiKeyManager.thinkingLevelForModel("gemini-4-hydrogen"))
        assertEquals("MINIMAL", com.aurastream.app.data.AuraGeminiKeyManager.thinkingLevelForModel("gemini-3.5-flash-lite"))

        val responseWithThoughts = """
            {
              "candidates": [
                {
                  "content": {
                    "parts": [
                      {"thought": true, "text": "Let me think about translating this title..."},
                      {"text": "{\"items\":[{\"id\":\"t:1\",\"en\":\"Hidden Billionaire\"}]}"}
                    ]
                  }
                }
              ]
            }
        """.trimIndent()
        val extracted = com.aurastream.app.data.AuraGeminiKeyManager.extractCandidateText(responseWithThoughts)
        assertFalse("Thought part must be filtered out", extracted.contains("Let me think"))
        val parsedBatch = com.aurastream.app.data.HybridDramaTranslator.parseGeminiBatchJson(extracted)
        assertEquals("Hidden Billionaire", parsedBatch["t:1"])

        val dubJson = """
            ```json
            {"lines":[{"startMs":500,"endMs":2400,"speaker":"F1","emotion":"excited","text":"You finally came back!"}]}
            ```
        """.trimIndent()
        val dubLines = com.aurastream.app.data.OfflineVoiceDubber.parseDubLinesJson(dubJson)
        assertEquals(1, dubLines.size)
        assertEquals(500L, dubLines.first().startMs)
        assertEquals("You finally came back!", dubLines.first().text)
        assertEquals("F1", dubLines.first().speaker)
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
}
