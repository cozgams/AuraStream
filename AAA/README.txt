AuraStream Android Release Package - v0.1.325 (versionCode 425)
This App Created by AAA. All rights reserved.

Release Artifacts:
1. AuraStream_v0.1.325_personal_release.apk
   - Application ID: com.aurastream.app
   - Size: 22,299,489 bytes
   - SHA-256: 2dffeb23861b102df07c897e1225da11f3284cdcea30b3ac903f66d6dd6ad85a
   - Download: https://github.com/cozgams/AuraStream/releases/download/v0.1.325/AuraStream_v0.1.325_personal_release.apk

2. AuraStream_v0.1.325_public_ads_release.apk
   - Application ID: com.aurastream.publicapp
   - Size: 22,308,741 bytes
   - SHA-256: 4edb0d6c28495cd70abd5127baf2dda084c6b49f462a7988a8b233953f44146c
   - Download (GitHub): https://github.com/cozgams/AuraStream/releases/download/v0.1.325/AuraStream_v0.1.325_public_ads_release.apk
   - Download (R2): https://pub-38d9a5a2924d4214bcf24d910f94b765.r2.dev/aurastream.apk

Release Signing Certificate SHA-256:
8de316d077b49a84927aa29fdef563ade7064bcef4fb55d099f20644d236689f

Highlights (v0.1.325):
- Prevented WifiTurboController from holding a high-perf Wi-Fi lock when Offline-Only Mode is active
- Guarded FirebaseAuth.getInstance().currentUser inside GoogleCredentialAuthHelper.attemptAutoSignIn() against uninitialized Firebase
- Added paths-ignore for AAA/**, docs/**, and **/*.md in Android CI so docs-only commits skip redundant builds
- Improved scripts/aaa_drive_archiver.py with VTT attachment on adopted episodes, SIGINT/SIGTERM stop handlers, and bounded sliding-window ThreadPoolExecutor scheduling
- Added regression test v01325_wifiTurboOfflineAndGoogleAuthSafety

Verify Checksums:
sha256sum -c SHA256SUMS.txt
