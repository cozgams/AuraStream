AuraStream for Android - v0.1.147 Release Bundle (versionCode 247)
==================================================================

This App Created by AAA. All rights reserved.

Included Release Artifacts (Strictly Two APKs Only)
---------------------------------------------------
1. AuraStream_v0.1.147_personal_release.apk
   - Edition: Personal Edition (100% Ad-Free + Firebase AI Logic + Cloud Sync)
   - Package Name: com.aurastream.app
   - Exact File Size: 9,757,211 bytes
   - SHA-256: d69ce74f27fe5c7cae4b92519f2bceca6d80454b9c78d146661c380f0008989a

2. AuraStream_v0.1.147_public_ads_release.apk
   - Edition: Public Edition (Adsterra Primary + Backup Smartlink Rotation + User Google AI Studio API Key Pool)
   - Package Name: com.aurastream.publicapp
   - Exact File Size: 9,757,227 bytes
   - SHA-256: aadd903c0525f3b148314c1ad8000c2b0f7c070917344d3c75b48f2c2eccff6a
   - Cloudflare R2 Public Mirror: https://pub-38d9a5a2924d4214bcf24d910f94b765.r2.dev/aurastream.apk

What Is New in v0.1.147
-----------------------
- Upgraded AI Voice Translation & Dubbing Pipeline: Added Android 11+ TTS_SERVICE package visibility query in AndroidManifest.xml so offline device TextToSpeech binds reliably on Android 11-15, added MediaCodec 16kHz mono WAV fallback for fMP4 and non-ADTS MPEG-TS HLS streams, added ADTS sync-word alignment trimming, added automatic 16kHz WAV retry when Gemini rejects compressed audio chunks, added 10-minute REST model 404 caching with seamless TTS failover (gemini-3.1-flash-tts-preview -> gemini-2.5-flash-preview-tts -> Device Multi-Voice), added flexible timestamp parsing and seconds-to-milliseconds auto-rescaling, added live dub cancellation in the player More sheet, and locked dub/original volume isolation.
- Redesigned Material 3 Settings Hub & AI Key Pool Dialog: Rebuilt SettingsScreen.kt and modular SettingsDialogs.kt into a clean, uncluttered Settings Hub featuring a top overview card with interactive AI Voice, Storage, and Version tiles, streamlined Appearance theme and accent controls, a dedicated AI Key Pool modal with theme-aware status cards and collapsible 3-step setup guide, a visual segmented storage breakdown bar, and preserved offline media protection.
- Stability & Bug Fixes: Fixed background discovery refresh in AuraViewModel so offline or empty secondary responses never overwrite cached catalog metadata, eliminated deprecated icon warnings, and verified all 179 Robolectric unit and Compose UI tests across both Personal and Public editions.
