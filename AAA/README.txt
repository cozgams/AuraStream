AuraStream Android Release Package - v0.1.326 (versionCode 426)
This App Created by AAA. All rights reserved.

Release Artifacts:
1. AuraStream_v0.1.326_personal_release.apk
   - Application ID: com.aurastream.app
   - Size: 22,299,329 bytes
   - SHA-256: fec7f206e03d4daadc00420afb5249ac0a47b4ecf14537d4891d88137ff22d9c
   - Download: https://github.com/cozgams/AuraStream/releases/download/v0.1.326/AuraStream_v0.1.326_personal_release.apk

2. AuraStream_v0.1.326_public_ads_release.apk
   - Application ID: com.aurastream.publicapp
   - Size: 22,309,653 bytes
   - SHA-256: cda1b730a8f8f71aa18e541bd31e4274cd2bf99191fa75f6555bbcae3b4d8c7b
   - Download (GitHub): https://github.com/cozgams/AuraStream/releases/download/v0.1.326/AuraStream_v0.1.326_public_ads_release.apk
   - Download (R2): https://pub-38d9a5a2924d4214bcf24d910f94b765.r2.dev/aurastream.apk

Release Signing Certificate SHA-256:
8de316d077b49a84927aa29fdef563ade7064bcef4fb55d099f20644d236689f

Highlights (v0.1.326):
- Masked upstream creator handles to AuraStream Studio via XOR-derived stem check in AuraSecurityGuard, DramaTranslator, player overlay, and Episodes sheet
- Masked upstream CDN URLs in System Health Check and More sheet and formatted App Check errors cleanly without mid-word truncation
- Fixed 360dp Playback Speed bar clipping so all 6 options (0.5x through 2x) fit cleanly on one row, and expanded Episodes sheet title to 2 lines
- Prevented portrait CC subtitles from colliding with bottom drama metadata when controls are visible and strengthened bottom scrim contrast
- Polished 360dp copy across Profile, Search, Settings (edition-aware PiP subtitle and App Data hero tile), and Public API key onboarding cards
- Added pirate-site ad-bumper regex filters and idempotent <250ms flash-cue rescue in scripts/cc_batch_generator.py
- Added regression test v01326_authorSanitizerHealthErrorsAndPortraitCcClearance

Verify Checksums:
sha256sum -c SHA256SUMS.txt
