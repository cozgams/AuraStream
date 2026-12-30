AuraStream Android Release Package - v0.1.319 (versionCode 419)
This App Created by AAA. All rights reserved.

Release Artifacts:
1. AuraStream_v0.1.319_personal_release.apk
   - Application ID: com.aurastream.app
   - Size: 22,270,309 bytes
   - SHA-256: 6df85ac2f29ecbb9b67ce69859b84c2ed44337ba777b009a9b4f8097122f176f
   - Download: https://github.com/cozgams/AuraStream/releases/download/v0.1.319/AuraStream_v0.1.319_personal_release.apk

2. AuraStream_v0.1.319_public_ads_release.apk
   - Application ID: com.aurastream.publicapp
   - Size: 22,288,957 bytes
   - SHA-256: 14f7d6258a8bcce40adbd743f00ce7b9ad839a58e46e5511b1da2d557f11b8bf
   - Download (GitHub): https://github.com/cozgams/AuraStream/releases/download/v0.1.319/AuraStream_v0.1.319_public_ads_release.apk
   - Download (R2): https://pub-38d9a5a2924d4214bcf24d910f94b765.r2.dev/aurastream.apk

Release Signing Certificate SHA-256:
8de316d077b49a84927aa29fdef563ade7064bcef4fb55d099f20644d236689f

Highlights:
- SessionStoreHolderViewModel.clearStore() teardown fix on sign-out, Google connect, and UID switches
- Single persistent in-Activity Forced Ad Break overlay across PiP transitions
- App Lock back-to-minimize, zero-dim dialog window, light-mode bar contrast, and persisted background timestamp
- Preserved drafts across modal suppression and IME padding on API key sheets, Profile, Comments, and PIN dialog
- Theme contrast (onWarning, light warning/success), harmonized gradients, responsive wide-screen layout, TalkBack semantics
- Compose frame-rate optimizations (derivedStateOf cue isolation, graphicsLayer pager alpha, drawWithCache, paused-safe timeline loop, TextureView transform caching)
- Off-main-thread AesImageDecryptor and lazy SimpleCache initialization; capped BuiltInSubtitleDetector disk cache
- Worker-side MPEG-TS audio demux, unified audioCodecMutex, striped download directory locks, and removed thread-priority mutations
- Unresolved proxy InetSocketAddress, proxyAuthenticator credentials, derived OkHttp clients, bounded HTTP reads, dead-mirror short-circuit, and DX150 single retry
- Cloud Library zero-timestamp protection, deferred inbound snapshot buffering, single-key cloud sync, throttled watch progress sync, and cancellable play fetches
- Offline-Only Mode enforcement across AuraAdsManager and download watchdog; Custom Tabs TAB_HIDDEN false-gate fix; click-debounce separation
- Cross-account deleteRecursively guards, synchronized subtitleJobs, generic author filtering in LocalTasteRanker, and reused signingInfo

Verify Checksums:
sha256sum -c SHA256SUMS.txt
