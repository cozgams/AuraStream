AuraStream v0.1.133 (versionCode 233) Release Bundle
====================================================

This App Created by AAA. All rights reserved.

Included Signed Release APKs
----------------------------
1. AuraStream_v0.1.133_release.apk (Personal Edition - Ad-Free)
   - Package ID : com.aurastream.app
   - App Label  : AuraStream
   - Size       : 9,189,662 bytes
   - SHA-256    : d022f7799102b03b3590d63213ae9991391181001424bffee3215c5f48c75647
   - Ads        : 100% Ad-Free (Google Mobile Ads SDK excluded)

2. AuraStream_v0.1.133_personal_release.apk (Personal Edition - Ad-Free)
   - Package ID : com.aurastream.app
   - App Label  : AuraStream
   - Size       : 9,189,662 bytes
   - SHA-256    : d022f7799102b03b3590d63213ae9991391181001424bffee3215c5f48c75647
   - Ads        : 100% Ad-Free (Google Mobile Ads SDK excluded)

3. AuraStream_v0.1.133_public_ads_release.apk (Public Edition - AdMob + Adsterra)
   - Package ID : com.aurastream.publicapp
   - App Label  : AuraStream Public
   - Size       : 11,539,732 bytes
   - SHA-256    : 24f675f5c14a950a613acc174429ccff6298713bfabde7deb9d6ec3931c2f247
   - Ads        : Google AdMob (App ID + Adaptive Banner + Native Advanced + Interstitial)
                  with automatic Adsterra Banner / External Browser Smartlink failover

What's New in v0.1.133
----------------------
- Fixed AdMob adaptive banner width clipping across phones and tablets by computing the anchored adaptive banner size from each container's real measured width via BoxWithConstraints instead of full screen metrics.
- Added a 12-second MobileAds initialization timeout watchdog so stalled SDK startups automatically retry on subsequent triggers, and ensured interstitial load exceptions schedule automatic retries.
- Added app-ads.txt (google.com, pub-5356761432305414, DIRECT, f08c47fec0942fa0) to the repository root and docs folder for hosting at the root of the developer website once linked in Google Play / AdMob.
- Improved Adsterra banner WebView handling so non-HTTP offer schemes (intent:// and market://) inside ad iframes resolve cleanly to external browser or Play Store links.
- Guarded Downloads, Topics, Tags, Community, and Rankings banner slots behind AuraAdsManager.isAdsEnabled so Personal Edition renders zero empty ad spacers.
- Fixed a batch scheduler concurrency race in HybridDramaTranslator so newly queued titles are never stranded when an active batch finishes.

Verification
------------
Verify APK checksums against SHA256SUMS.txt before installation:
  sha256sum -c SHA256SUMS.txt

This App Created by AAA. All rights reserved.
