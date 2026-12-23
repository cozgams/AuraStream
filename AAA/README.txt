AuraStream v0.1.262 Release Bundle
This App Created by AAA. All rights reserved.

Build Info
- Version: 0.1.262 (versionCode 362)
- Release Tag: v0.1.262
- Signing: APK Signature Scheme v2 verified
- Signer SHA-256: 8b70ca410a14ae4f3942ac59f010be7d80c8b2515d24e94877d9e1e771caa0a1
- Unit Tests: 363 passed, 0 failed, 0 errors (Personal and Public editions)
- Release App Check Guard: DebugAppCheckProvider count 0 (both editions)

Included Release APKs (strictly two editions)
1. AuraStream_v0.1.262_personal_release.apk (Ad-Free, com.aurastream.app)
   Size: 9,653,476 bytes
   SHA-256: e0f88c320f0bd64b4a3fb0b9babc51ae23173d8702ffbb77806e392cd731c2a5

2. AuraStream_v0.1.262_public_ads_release.apk (Adsterra, com.aurastream.publicapp)
   Size: 9,653,352 bytes
   SHA-256: 3aa7bc3e7f3b1e28537ea90eea3d11e4c0bd72fb8f96c44242110bd1867da90d

Included Checksums and Documentation
- SHA256SUMS.txt
- README.txt

Changelog (v0.1.262)
- Excluded large AAA/*.zip release bundles and .aistudio artifact directories in .gitignore and marked binary asset extensions in .gitattributes so AI Studio GitHub Push stays within RPC payload limits.
- Replaced runCatching with runSuspendCatching in VoiceSubtitleEngine App Check refresh and zero-cue verification, AuraViewModel key probing, and AuraViewModelSubtitlesAndAi next-episode PlayInfo prefetch so coroutine cancellation propagates cleanly.
- Scoped EpisodeAudioExtractor remote MP4 setDataSource timeout strictly with withTimeoutOrNull so outer timeouts are never swallowed.
- Ordered activeCcKeys state update ahead of activeCcLabels removal in OfflineMediaPipeline so parallel CC notifications always resolve active episode labels cleanly.
- Added 2 regression unit tests covering runSuspendCatching cancellation propagation and VoiceSubtitleEngine App Check refresh cancellation isolation.

This App Created by AAA. All rights reserved.
