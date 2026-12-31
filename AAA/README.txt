AuraStream Android Release Package - v0.1.327 (versionCode 427)
This App Created by AAA. All rights reserved.

Release Artifacts:
1. AuraStream_v0.1.327_personal_release.apk
   - Application ID: com.aurastream.app
   - Size: 22,299,349 bytes
   - SHA-256: dfed39cbcc02941d9a030dddff99407f73ecfc84a909257f4964b42c9c5276b8
   - Download: https://github.com/cozgams/AuraStream/releases/download/v0.1.327/AuraStream_v0.1.327_personal_release.apk

2. AuraStream_v0.1.327_public_ads_release.apk
   - Application ID: com.aurastream.publicapp
   - Size: 22,309,301 bytes
   - SHA-256: 842d56622b13e7c61f7e8036a70424dd77efdf5e352bc4fa009bfa2f1aaf25b4
   - Download (GitHub): https://github.com/cozgams/AuraStream/releases/download/v0.1.327/AuraStream_v0.1.327_public_ads_release.apk
   - Download (R2): https://pub-38d9a5a2924d4214bcf24d910f94b765.r2.dev/aurastream.apk

Release Signing Certificate SHA-256:
8de316d077b49a84927aa29fdef563ade7064bcef4fb55d099f20644d236689f

Highlights (v0.1.327):
- Restored missing as_completed import in scripts/aaa_drive_archiver.py so parallel 8-thread HLS remuxing works without NameError fallback
- Switched probe_mp4_duration ffprobe call to stderr=subprocess.DEVNULL so non-fatal warnings never corrupt JSON duration parsing
- Tightened Settings 360dp labels on SettingsStorageOverviewBar (App data · N saved eps), Clear All Temp Cache (temp cache), and AI API Keys rows

Verify Checksums:
sha256sum -c SHA256SUMS.txt
