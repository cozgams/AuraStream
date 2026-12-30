AuraStream Android Release Package - v0.1.318 (versionCode 418)
This App Created by AAA. All rights reserved.

Release Artifacts:
1. AuraStream_v0.1.318_personal_release.apk
   - Application ID: com.aurastream.app
   - Size: 22,251,697 bytes
   - SHA-256: d67a0b03ba271db9808049fe7fe154caa67acaf00749f0f4d4f584d90aaf0ddb
   - Download: https://github.com/cozgams/AuraStream/releases/download/v0.1.318/AuraStream_v0.1.318_personal_release.apk

2. AuraStream_v0.1.318_public_ads_release.apk
   - Application ID: com.aurastream.publicapp
   - Size: 22,267,077 bytes
   - SHA-256: 471531b00776312aafa0782dd253405b8c1c6971792a92bef71ddf189af7bb70
   - Download (GitHub): https://github.com/cozgams/AuraStream/releases/download/v0.1.318/AuraStream_v0.1.318_public_ads_release.apk
   - Download (R2): https://pub-38d9a5a2924d4214bcf24d910f94b765.r2.dev/aurastream.apk

Release Signing Certificate SHA-256:
8de316d077b49a84927aa29fdef563ade7064bcef4fb55d099f20644d236689f

Highlights:
- App Lock & Forced Ad Dialog layering (prevents modal sheets/dialogs from appearing over lock/ad screens)
- Config-change survival (SessionStoreHolderViewModel + uiMode/fontScale/density/layoutDirection/locale)
- ExternalKeySetupTracker ON_RESUME cleanup after translucent system pickers
- Smart PiP gating on active video playback + non-video PiP placeholder
- Gemini HTTP 429 transient billing-details fix + HTTP 200 per-model cooldown clear + accountEpoch isolation
- Complete Offline-Only Mode enforcement across feed, search, browse, updates, Cloud CC, and OfflineMediaPipeline
- autoDeleteWatched history capture fix, DownloadForegroundService lock/cancel/detach fixes, per-directory download mutex
- 16-byte AES-128 key & recursive HLS sub-playlist validation, parseEnvelopeData & HTML entity fixes
- AppUpdater version verification, versioned filenames, GitHub fallback mirror, and safe stale APK cleanup
- Kana/Hangul detection, MyMemory 8-chunk cap, double-tap seek precision, landscape sheet clipping fixes

Verify Checksums:
sha256sum -c SHA256SUMS.txt
