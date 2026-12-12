AuraStream v0.1.196 (versionCode 296) Release Bundle
This App Created by AAA. All rights reserved.

Included Signed Release APKs (Strictly Two Editions):
1. AuraStream_v0.1.196_personal_release.apk
   - Edition: Personal Edition (Ad-Free)
   - Package ID: com.aurastream.app
   - Size: 6,322,023 bytes
   - SHA-256: 3d6bf2565c76a3a446772efec446b925727d922dcfba128532e62f971f9a60b6

2. AuraStream_v0.1.196_public_ads_release.apk
   - Edition: Public Edition (Adsterra)
   - Package ID: com.aurastream.publicapp
   - Size: 6,322,179 bytes
   - SHA-256: 8eba81f5aad150cea4cbd5e51ae9e6680ff21d3c6ffb8bdaecfe6237d482b7f6

Highlights in v0.1.196:
- Fixed App Lock background timer arming when a Picture-in-Picture window is dismissed (ON_STOP) and cleared stale PiP state cleanly.
- Deferred Episode Release Notification deep-links until after App Lock unlock and added cold-start fallback hydration so tapped notifications always open the target drama.
- Hardened Phone Passkey sign-in against double submission and stale Compose callbacks across Auth, Profile, Downloads, and Home player screens, and pruned orphaned avatar files if the account sheet closes mid-import.
- Improved HLS pre-buffer URL resolution for protocol-relative and unencoded signed CDN URLs, cancelled stale scroll-restoration timers with collectLatest, and confined offline .m3u8 entries to their episode directory.

Verification:
- Verify APK checksums with: sha256sum -c SHA256SUMS.txt
- Release page: https://github.com/cozgams/AuraStream/releases/tag/v0.1.196
