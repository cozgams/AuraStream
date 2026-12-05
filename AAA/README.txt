AuraStream v0.1.138 (versionCode 238) Release Bundle
====================================================

This App Created by AAA. All rights reserved.

Included Signed Release APKs
----------------------------
1. AuraStream_v0.1.138_release.apk (Personal Edition - Ad-Free)
   - Package ID : com.aurastream.app
   - App Label  : AuraStream
   - Size       : 9,203,038 bytes
   - SHA-256    : d46d71fad1ae3452f4dfe068c4348bc5503c8bceb03d3780927a016afb0dc4b1
   - Ads        : 100% Ad-Free (Google Mobile Ads SDK excluded)

2. AuraStream_v0.1.138_personal_release.apk (Personal Edition - Ad-Free)
   - Package ID : com.aurastream.app
   - App Label  : AuraStream
   - Size       : 9,203,038 bytes
   - SHA-256    : d46d71fad1ae3452f4dfe068c4348bc5503c8bceb03d3780927a016afb0dc4b1
   - Ads        : 100% Ad-Free (Google Mobile Ads SDK excluded)

3. AuraStream_v0.1.138_public_ads_release.apk (Public Edition - AdMob + Adsterra)
   - Package ID : com.aurastream.publicapp
   - App Label  : AuraStream Public
   - Size       : 11,536,720 bytes
   - SHA-256    : ed8c9da70ab2019178de04b94cb14b3ee5d6ba653d7eba57fab85e8685646ba2
   - Ads        : Google AdMob (App ID + Adaptive Banner + Native Advanced + Interstitial)
                  with automatic Adsterra Banner / External Browser Smartlink failover

Official App Store & Download Portal
------------------------------------
- Store Home    : https://aurastream-app-store.pages.dev/
- Download Page : https://aurastream-app-store.pages.dev/download/
- AdMob app-ads : https://aurastream-app-store.pages.dev/app-ads.txt
                  (google.com, pub-5356761432305414, DIRECT, f08c47fec0942fa0)

What's New in v0.1.138
----------------------
- Audited and hardened the Public Edition ad pipeline across all 9 non-video browse placements (categories, search, profile, settings, downloads, rankings, topics, tags, community) and all 3 interstitial/Smartlink triggers (every 3 episodes, manual episode downloads, and every 3 meaningful browse navigations with 90s cooldown).
- Added instant Frame-0 Sponsored Partner standby cards inside AdMobAdaptiveBanner and AdMobNativeAdvancedCard while AdMob initializes or awaits network fill (including while AdMob approval status is "Requires review"), eliminating blank banner slots and swapping seamlessly to live AdMob creatives on load.
- Fixed ContextWrapper unwrapping in AuraAdsManager.resolveActiveActivity and MainActivity navigation triggers, added automatic Adsterra Smartlink failover if an AdMob interstitial fails at show() time, and set the Adsterra WebView origin to the official publisher domain (https://aurastream-app-store.pages.dev/).
- Updated .github/workflows/release.yml to also publish AuraStream_public_latest.apk alongside AuraStream_v<version>_public_ads_release.apk.

Verification
------------
Verify APK checksums against SHA256SUMS.txt before installation:
  sha256sum -c SHA256SUMS.txt

This App Created by AAA. All rights reserved.
