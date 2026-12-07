AuraStream for Android - v0.1.153 Release Bundle (versionCode 253)
==================================================================

This App Created by AAA. All rights reserved.

Included Release Artifacts (Strictly Two APKs Only)
---------------------------------------------------
1. AuraStream_v0.1.153_personal_release.apk
   - Edition: Personal Edition (100% Ad-Free + Firebase AI Logic + Cloud Sync)
   - Package Name: com.aurastream.app
   - Exact File Size: 29,807,143 bytes
   - SHA-256: f93f0ae68c7c1a325ee544a0f5ffdc4ed8d1862f116984c99f5e8c2197045a45

2. AuraStream_v0.1.153_public_ads_release.apk
   - Edition: Public Edition (Adsterra Primary + Backup Smartlink Rotation + User Google AI Studio API Key Pool)
   - Package Name: com.aurastream.publicapp
   - Exact File Size: 29,807,339 bytes
   - SHA-256: 3f0f7011373794085041d8436c1ecfed9d1ff0e789c6a7562bf3dcc66f918eae
   - Cloudflare R2 Public Mirror: https://pub-38d9a5a2924d4214bcf24d910f94b765.r2.dev/aurastream.apk

What Is New in v0.1.153
-----------------------
- APK Size Reduction (72.67 MB to 29.8 MB) & Install Reliability: Enabled compressed native library packaging (useLegacyPackaging) and filtered obsolete 32-bit x86 binaries while retaining arm64-v8a, armeabi-v7a, and x86_64 native support, plus enforced strict apksigner verification in GitHub Actions release builds. Note: if upgrading from an older APK signed with a previous keystore, uninstall the old app once before installing this release.
- Smarter Offline AI Neural Translation & Dubbing Pipeline: Prioritized English and Chinese ML Kit neural model downloads with generous timeouts, added on-demand ML Kit availability verification inside single-line translation, and inferred Japanese/Korean/Chinese locales automatically for Android 13+ on-device speech recognition.
- Inherited v0.1.152 Stability Improvements: Permanent GitHub CI Firebase API key and SHA-1 validation, sanitized authentication error messaging, Android TTS failover with 24kHz harmonic formant safety synthesis, and off-main-thread startup/WebView ANR elimination.
