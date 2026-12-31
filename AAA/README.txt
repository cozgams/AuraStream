AuraStream Android Release Package - v0.1.321 (versionCode 421)
This App Created by AAA. All rights reserved.

Release Artifacts:
1. AuraStream_v0.1.321_personal_release.apk
   - Application ID: com.aurastream.app
   - Size: 22,299,249 bytes
   - SHA-256: ee205948e8b2d38371b9e71f8efbc0144eabf1fc660ed6bbe9b70bef0f6f0cb0
   - Download: https://github.com/cozgams/AuraStream/releases/download/v0.1.321/AuraStream_v0.1.321_personal_release.apk

2. AuraStream_v0.1.321_public_ads_release.apk
   - Application ID: com.aurastream.publicapp
   - Size: 22,307,133 bytes
   - SHA-256: 71c9219bf16d30ca426c15492ee32e4446c768c3b6c9514f44eba066eec4b5db
   - Download (GitHub): https://github.com/cozgams/AuraStream/releases/download/v0.1.321/AuraStream_v0.1.321_public_ads_release.apk
   - Download (R2): https://pub-38d9a5a2924d4214bcf24d910f94b765.r2.dev/aurastream.apk

Release Signing Certificate SHA-256:
8de316d077b49a84927aa29fdef563ade7064bcef4fb55d099f20644d236689f

Highlights:
- Fixed CcLayoutEditor preview ExoPlayer ON_RESUME freeze, HomeDramaPlayerPage prepareRetryNonce retries and episode-switch watch progress save, cancelled CC gesture commits, singleTask launchMode, and awaited async sign-out
- Fixed 360dp narrow-screen layout truncation/clipping on ProfileScreen hero badge, Download Folder pill, Release Reminders badge, Edit Profile header, and DownloadsScreen SegmentedDownloadPill
- Fixed stuck dataSync FGS and WakeLock/WifiLock holds in offline/storage-full/queued states, Foreground/Background download cancel/delete races, and Android 15/16 FGS timeout snapshot cleanup
- Closed Offline-Only Mode network bypasses across AuraAdsManager, AppCheck, GeminiApiKeyPool, and OfflineMediaPipeline, and cleaned deleted email account API key vaults and onboarding flags
- Persisted playbackSpeed, added settingsDirtyForCloud anti-loop cloud sync, flushed unsynced edits on sign-out/teardown, and cancelled coalesced VoiceSubtitleEngine jobs on offline deletes
- Added HLS #EXT-X-BYTERANGE support, disk-streamed fMP4/LATM audio extraction, MediaCodec outputDone gating, BuiltInSubtitleDetector remote Range preflight, AuraOkHttpDataSource sticky cancellation, and derived OkHttp Dispatcher cleanup
- Fixed MAX_TOKENS empty-salvage handling, Cloudflare AI timeout, CloudSubtitleRepository 20k batched ledger and empty-manifest rejection, Groq LLM failure health tracking, CC pipeline ffmpeg probing/sync, and Drive archiver silent-MP4 probing and O(N) directory indexing

Verify Checksums:
sha256sum -c SHA256SUMS.txt
