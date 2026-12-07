AuraStream Android Release Bundle - v0.1.154 (versionCode 254)
This App Created by AAA. All rights reserved.

Included Artifacts (Strictly Two Signed Release APKs):
1. AuraStream_v0.1.154_personal_release.apk
   - Edition: Personal Edition (Ad-Free, com.aurastream.app)
   - Size: 29,804,079 bytes
   - SHA-256: 023342ba1b186bb098db9a6fa7510e1611dca7ebb9029af14fa7b2b6f28605ed

2. AuraStream_v0.1.154_public_ads_release.apk
   - Edition: Public Edition (Adsterra, com.aurastream.publicapp)
   - Size: 29,804,279 bytes
   - SHA-256: 54de82284d6794d850d252a9594a76a42fb2c19916d6a2383d80092447de7e14

3. SHA256SUMS.txt
   - Verified SHA-256 checksums for both signed release APKs.

4. README.txt
   - Release notes and bundle manifest.

What Changed in v0.1.154:
- Fixed MainActivity.onTrimMemory threshold precedence so switching apps or minimizing (TRIM_MEMORY_UI_HIDDEN) performs a gentle trim instead of wiping the entire image and API cache, and guarded manual PiP entry on Android 12+ so seamless auto-enter is preserved.
- Fixed AppUpdater fallback manifest parsing and added APK archive package-name verification so Personal Edition never downloads or installs a Public Edition APK (and vice versa).
- Fixed GeminiKeyPoolState expired cooldown auto-recovery so keys automatically return from Amber cooldown to ready status once their cooldown expires, and short-circuited HTTP 400 invalid-key verification pings instead of retrying all fallback models.
- Fixed AuraAdsManager external launch debounce rollback on failover errors and protected provider/interstitial cooldowns against backwards system clock jumps.
- Synchronized LocalAccountStore read-modify-write operations, normalized email keys during display-name updates, added true LRU refresh and immutable key snapshots in EpisodePrebufferManager, and deduplicated migration writes with backup fallback in AuraRepository.

GitHub Release:
https://github.com/cozgams/AuraStream/releases/tag/v0.1.154
