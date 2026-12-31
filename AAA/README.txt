AuraStream Android Release Package - v0.1.332 (versionCode 432)
This App Created by AAA. All rights reserved.

Release Artifacts:
1. AuraStream_v0.1.332_personal_release.apk
   - Application ID: com.aurastream.app
   - Size: 22,315,181 bytes
   - SHA-256: 223ffbae3ac7dc40c601bca64992fa13eb662c968f949cec9678bd6a5b1e4cb1
   - Download: https://github.com/cozgams/AuraStream/releases/download/v0.1.332/AuraStream_v0.1.332_personal_release.apk

2. AuraStream_v0.1.332_public_ads_release.apk
   - Application ID: com.aurastream.publicapp
   - Size: 22,322,669 bytes
   - SHA-256: 01da475820bd89626c8779bff52b9cd25fec1f927af3819b415b054c8bc0a214
   - Download (GitHub): https://github.com/cozgams/AuraStream/releases/download/v0.1.332/AuraStream_v0.1.332_public_ads_release.apk
   - Download (R2): https://pub-38d9a5a2924d4214bcf24d910f94b765.r2.dev/aurastream.apk

Release Signing Certificate SHA-256:
8de316d077b49a84927aa29fdef563ade7064bcef4fb55d099f20644d236689f

Highlights (v0.1.332):
- Added native per-episode CC Export (.vtt WebVTT and .srt SubRip) alongside Import CC inside the player More sheet
- Added full CC Library Backup (Import .zip and Export .zip with manifest.json and automatic offline-episode sync) in Settings
- Added live on-device pirate-site ad-bumper cue filtering inside VoiceSubtitleEngine via XOR-derived stem checks
- Masked remaining creator handle display sites across CategoryAndDiscoverScreen, CommunityScreens, SearchAndRankScreen, HomeFeedScreen, and AuraViewModelSearchAndSocial
- Added Offline-Only Mode guards to CloudSubtitleRepository low-level R2 fetches and EpisodeAudioExtractor MP4 range probes
- Tightened Settings Cloudflare AI subtitle label to fit 360dp and widened retry backoff test windows in AppUpdaterAndPlaybackTests
- Added regression tests v01328_liveCcAdBumperFilterAndOfflineProbeGuard and v01330_ccExportSrtVttAndBulkPackRoundTrip

Verify Checksums:
sha256sum -c SHA256SUMS.txt
