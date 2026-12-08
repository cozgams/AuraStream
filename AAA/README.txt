AuraStream v0.1.159 (versionCode 259)
This App Created by AAA. All rights reserved.

Included Signed Release APKs (Strictly Two Editions):
1. AuraStream_v0.1.159_personal_release.apk
   - Package ID: com.aurastream.app
   - Edition: Personal Edition (Ad-Free)
   - Size: 29,838,539 bytes

2. AuraStream_v0.1.159_public_ads_release.apk
   - Package ID: com.aurastream.publicapp
   - Edition: Public Edition (Adsterra Ads)
   - Size: 29,838,587 bytes

Release Highlights (v0.1.159):
- Re-provisioned Firebase Google Sign-In, Firestore Cloud Sync, and Firebase AI Logic across both Personal (com.aurastream.app) and Public (com.aurastream.publicapp) editions.
- Fixed Firestore saveUserVault PERMISSION_DENIED failures when local pending writes had an unresolved createdAt server timestamp, and added automatic NOT_FOUND recovery to saveUserVault, upsertWatchHistory, and syncWatchHistoryBatch.
- Fixed AuraOkHttpDataSource HTTP/2 stream and socket leaks during fast vertical feed swipes by closing canceled responses immediately on race with close().
- Raised OfflineVoiceDubber subtitle dubbing cue capacity from 120 to 450 cues so full 24-minute anime and drama episodes dub completely, broadened CJK subtitle translation prompts, and made TTS model map caching atomic via computeIfAbsent.
- Hardened HomeFeedScreen dub-track playback sync so original video audio is immediately restored if a dub track hits STATE_ENDED without a known duration, and reliably restarts dubbing after seeking back into the dubbed window.
- Increased steady-state ExoPlayer buffer headroom on standard and low-RAM devices while preserving 500ms fast startup and low-RAM OOM caps.

Verification:
- Verify APK checksums against SHA256SUMS.txt before installation.
