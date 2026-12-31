AuraStream Android Release Package - v0.1.324 (versionCode 424)
This App Created by AAA. All rights reserved.

Release Artifacts:
1. AuraStream_v0.1.324_personal_release.apk
   - Application ID: com.aurastream.app
   - Size: 22,299,769 bytes
   - SHA-256: 2a40251db97bf8c3bb1b395b1d6e0513bbd99757ff6be7a579e0f3f14ebbd3ab
   - Download: https://github.com/cozgams/AuraStream/releases/download/v0.1.324/AuraStream_v0.1.324_personal_release.apk

2. AuraStream_v0.1.324_public_ads_release.apk
   - Application ID: com.aurastream.publicapp
   - Size: 22,308,829 bytes
   - SHA-256: dd5df613a5b03108e1ae4b2d823e16f78bba929d6d6a356fdfebd87a108243b5
   - Download (GitHub): https://github.com/cozgams/AuraStream/releases/download/v0.1.324/AuraStream_v0.1.324_public_ads_release.apk
   - Download (R2): https://pub-38d9a5a2924d4214bcf24d910f94b765.r2.dev/aurastream.apk

Release Signing Certificate SHA-256:
8de316d077b49a84927aa29fdef563ade7064bcef4fb55d099f20644d236689f

Highlights (v0.1.324):
- Closed remaining Offline-Only Mode gaps in forceRefreshAppCheckToken, AuraApiDx150Tunnel (getOrEstablishDx150Session, tryDx150Call, tryEdgeEnvelopeCall, tryDirectCall), OfflineMediaPipeline thumbnail cover fetches, and Adsterra WebView/DirectLink/ForcedAdBreak overlays
- Hardened savePickedAvatarToLocalFile to propagate CancellationException and continue past transient 0-byte reads from cloud ContentResolver providers
- Awaited bounded NonCancellable cloud flush (awaitSignOutCloudFlush) before Google account mismatch switches and interactive sign-in session swaps
- Added defense-in-depth LocalSuppressModalOverlays guards to SaveToCollectionSheet and CreateOrRenameCollectionDialog
- Added :app:lintDebug and zero-Fatal/Error XML gating to GitHub Actions Android CI
- Added regression test v01324_appCheckDx150OfflineGuardsAndAvatarCleanupSafety

Verify Checksums:
sha256sum -c SHA256SUMS.txt
