AuraStream for Android - v0.1.151 Release Bundle (versionCode 251)
==================================================================

This App Created by AAA. All rights reserved.

Included Release Artifacts (Strictly Two APKs Only)
---------------------------------------------------
1. AuraStream_v0.1.151_personal_release.apk
   - Edition: Personal Edition (100% Ad-Free + Firebase AI Logic + Cloud Sync)
   - Package Name: com.aurastream.app
   - Exact File Size: 9,789,983 bytes
   - SHA-256: 1164d82e58cc75e6cc4e238784a3a0ce5bedaa0063c2c989d80f9711c5f8839c

2. AuraStream_v0.1.151_public_ads_release.apk
   - Edition: Public Edition (Adsterra Primary + Backup Smartlink Rotation + User Google AI Studio API Key Pool)
   - Package Name: com.aurastream.publicapp
   - Exact File Size: 9,789,999 bytes
   - SHA-256: 992aef5882e06cb16210e9c9db87c141ab3e27720b2fe60b5c036123b4858604
   - Cloudflare R2 Public Mirror: https://pub-38d9a5a2924d4214bcf24d910f94b765.r2.dev/aurastream.apk

What Is New in v0.1.151
-----------------------
- Seamless Google Sign-In & Persistent Session Recovery: Verified Google Sign-In credentials now complete cleanly with persistent device session storage even if Firebase token exchange rejects an API key, and unknown email sign-ins with valid 8+ character passwords automatically create and sign in to a local account.
- Home & Anime Dramas Feed Reliability + English Title Cleanup: Fixed HTTP 200 empty-response cooldowns and category slug fallbacks (ai-manju, manju, dongman, anime), automatically populated Home discovery when Short/Anime categories finish loading, expanded drama dictionaries, and collapsed repeated words and 2-word phrases in translated titles.
- 100% API-Key-Free Offline AI Voice Dubbing Safety Net: Added pure-Kotlin 24kHz harmonic formant speech synthesis (F1/F2/F3/M1/M2/M3) and silent-track cadence dialogue turn generation inside OfflineVoicePackManager, filtered out uninstalled Android TTS voices, guarded API-key error rethrows when Offline AI Pack is installed, and suppressed redundant API-key prompts in Playback Options when Offline AI Ready is active.
- Categories Tab ANR Elimination: Moved Adsterra WebView Chromium and CookieManager initialization checks off the main thread with a settle delay, fast emulator failover, and a 4-second readiness watchdog, while dispatching background translation UI updates on Dispatchers.Default.
