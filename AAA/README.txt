AuraStream Android Release Package - v0.1.320 (versionCode 420)
This App Created by AAA. All rights reserved.

Release Artifacts:
1. AuraStream_v0.1.320_personal_release.apk
   - Application ID: com.aurastream.app
   - Size: 22,283,541 bytes
   - SHA-256: 3ee61efad3e40e921bfcec8ce21b3f70495d95f72b8d847187cae3ae2221d5ed
   - Download: https://github.com/cozgams/AuraStream/releases/download/v0.1.320/AuraStream_v0.1.320_personal_release.apk

2. AuraStream_v0.1.320_public_ads_release.apk
   - Application ID: com.aurastream.publicapp
   - Size: 22,295,449 bytes
   - SHA-256: 382762a518e35f406ef160140685eec0e210685427edfe861d23238079138f07
   - Download (GitHub): https://github.com/cozgams/AuraStream/releases/download/v0.1.320/AuraStream_v0.1.320_public_ads_release.apk
   - Download (R2): https://pub-38d9a5a2924d4214bcf24d910f94b765.r2.dev/aurastream.apk

Release Signing Certificate SHA-256:
8de316d077b49a84927aa29fdef563ade7064bcef4fb55d099f20644d236689f

Highlights:
- Fixed v0.1.319 live Closed Captions overlay freeze by forwarding precomputed active cues into YouTubeStyleSubtitleOverlay
- Fixed Android CI UninitializedPropertyAccessException on synchronous video detail fetch via CoroutineStart.LAZY
- Fixed App Lock bypass on PiP dismissal/screen-off, hoisted App Lock state across Google connect, and fixed premature ExternalKeySetupTracker consumption
- Trapped TalkBack and keyboard focus behind Forced Ad Break overlay while preserving Smart PiP Minimize countdown ticking
- Guarded Watch History against clobbering on episode switch/auto-advance and paused CcLayoutEditor preview ExoPlayer while covered
- Added coalesced replay for deferred cloud library/settings snapshots, awaited sign-out cloud flush, and cancelled episode release notifications on sign-out
- Isolated BackgroundDownloadRunner worker epochs/accountKeys with NonCancellable completion persistence and fixed DownloadForegroundService RESUME_ALL ordering and stale notifications
- Added alreadyVerified fast-launch and expectedVersionName checks in AppUpdater; obfuscated customProxyUrl and added deleteAccountVault on saved account removal
- Enforced Public Edition isolation (isPublicEdition vs isAdsEnabled) and full data-layer Offline-Only Mode gates across AuraApiClient, AesImageDecryptor, AuraOkHttpDataSource, BuiltInSubtitleDetector, SystemHealthChecker, and ViewModel actions
- Removed hardcoded upstream domain stems from BuiltInSubtitleDetector WATERMARK_NOISE_TOKENS (verified zero DEX hits)
- Fixed chunked unknown-length EOFException in AuraOkHttpDataSource and LATM AAC HLS 0-byte fallback + MediaCodec cancellation propagation in EpisodeAudioExtractor
- Fixed Groq/Gemini/CloudSubtitle/HybridDramaTranslator cancellation handling, 5 MB manifest bound, stale disk fallback, ko/ja/zh-CN detection, and cold-start cache wipe guard
- Fixed VoiceSubtitleEngine phantom checkpoints, partial offline VTT writes, and stale progress owner checks; synchronized OfflineMediaPipeline wake job swaps
- Fixed offline infinite shimmers on Topic/Tag detail screens, Creator Profile translation observation, duplicate Rankings fetch, offline subtitle regeneration preservation, Watch Later batch resume, and skipPartiallyExpanded on Comments, Edit Profile, Manage Episodes, and Manage Storage sheets

Verify Checksums:
sha256sum -c SHA256SUMS.txt
