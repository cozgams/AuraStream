AuraStream v0.1.135 (versionCode 235) Release Bundle
====================================================

This App Created by AAA. All rights reserved.

Included Signed Release APKs
----------------------------
1. AuraStream_v0.1.135_release.apk (Personal Edition - Ad-Free)
   - Package ID : com.aurastream.app
   - App Label  : AuraStream
   - Size       : 9,189,666 bytes
   - SHA-256    : 56137140ebdf5c7efa3eaafddf151c8c8daba3ba1a4b7d308af6d3d0193e22e2
   - Ads        : 100% Ad-Free (Google Mobile Ads SDK excluded)

2. AuraStream_v0.1.135_personal_release.apk (Personal Edition - Ad-Free)
   - Package ID : com.aurastream.app
   - App Label  : AuraStream
   - Size       : 9,189,666 bytes
   - SHA-256    : 56137140ebdf5c7efa3eaafddf151c8c8daba3ba1a4b7d308af6d3d0193e22e2
   - Ads        : 100% Ad-Free (Google Mobile Ads SDK excluded)

3. AuraStream_v0.1.135_public_ads_release.apk (Public Edition - AdMob + Adsterra)
   - Package ID : com.aurastream.publicapp
   - App Label  : AuraStream Public
   - Size       : 11,539,736 bytes
   - SHA-256    : cbacf36b56edbd13f1a3d3c1395f74c0b484ad06bdaaeea8fc1d9cc28564b44c
   - Ads        : Google AdMob (App ID + Adaptive Banner + Native Advanced + Interstitial)
                  with automatic Adsterra Banner / External Browser Smartlink failover

What's New in v0.1.135
----------------------
- Fixed GitHub post-push and CI build failures when app/google-services.json is absent: app/build.gradle.kts now applies the Google Services plugin conditionally only when app/google-services.json exists with a matching package_name, and AuthScreen resolves default_web_client_id dynamically via Resources.getIdentifier so APK builds and unit tests succeed cleanly without inventing fake Firebase credentials.
- Updated .github/workflows/ci.yml and .github/workflows/release.yml to remove invented placeholder Firebase configs, support optional GOOGLE_SERVICES_JSON and GOOGLE_SERVICES_JSON_BASE64 secrets, harden Android SDK 36 and keystore setup, and build/test both Personal and Public editions with SHA256SUMS.txt.
- Added app/google-services.json to .gitignore to keep public GitHub pushes clean and avoid secret-scanning blocks.
- Includes all v0.1.134 background download speed fixes (WIFI_MODE_FULL_HIGH_PERF background Wi-Fi lock, dedicated high-throughput download HTTP pool, 4/6/8 HLS segment concurrency, 2 MB+ up to 6-chunk MP4 parallel range downloads, larger I/O buffers, preserved ECDH sessions on TRIM_MEMORY_BACKGROUND, and next-episode playInfo prefetching).

Verification
------------
Verify APK checksums against SHA256SUMS.txt before installation:
  sha256sum -c SHA256SUMS.txt

This App Created by AAA. All rights reserved.
