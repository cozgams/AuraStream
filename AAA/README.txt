AuraStream for Android - v0.1.152 Release Bundle (versionCode 252)
==================================================================

This App Created by AAA. All rights reserved.

Included Release Artifacts (Strictly Two APKs Only)
---------------------------------------------------
1. AuraStream_v0.1.152_personal_release.apk
   - Edition: Personal Edition (100% Ad-Free + Firebase AI Logic + Cloud Sync)
   - Package Name: com.aurastream.app
   - Exact File Size: 72,672,202 bytes
   - SHA-256: be80861c47929b5013df3b3aa9a58240152bbe2f0e28c4d30edb6d437916e998

2. AuraStream_v0.1.152_public_ads_release.apk
   - Edition: Public Edition (Adsterra Primary + Backup Smartlink Rotation + User Google AI Studio API Key Pool)
   - Package Name: com.aurastream.publicapp
   - Exact File Size: 72,672,210 bytes
   - SHA-256: e4a89e2bd25d58991d82ec11063104ea1161faea27be727f825197320aea9e0f
   - Cloudflare R2 Public Mirror: https://pub-38d9a5a2924d4214bcf24d910f94b765.r2.dev/aurastream.apk

What Is New in v0.1.152
-----------------------
- Permanent Firebase API Key Validation & CI Fix: Removed legacy hardcoded fallback Firebase credentials, hardened Auth error sanitization so raw bracketed internal API-key errors never appear in UI, and updated the GitHub Release workflow to fail fast unless GOOGLE_SERVICES_JSON_BASE64 matches both package IDs and the signing keystore SHA-1 certificate.
- Upgraded Smart Offline AI Neural Translation & Voice Dubbing: Integrated Google ML Kit On-Device Neural Machine Translation (Zh / Ja / Ko -> En), Android 13+ on-device SpeechRecognizer PCM audio-pipe transcription, non-blocking Google TTS engine failover, and 24kHz harmonic formant safety synthesis while removing the API-key error dead-end when Offline AI Pack is active.
- Categories & Startup ANR Elimination: Expanded emulator WebView cold-start protection, null-safe HorizontalPager carousel keys, and off-main-thread startup initialization for translator, offline voice pack, and prebuffer managers.
