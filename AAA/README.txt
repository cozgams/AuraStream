AuraStream v0.1.264 Release Bundle
This App Created by AAA. All rights reserved.

Build Info
- Version: 0.1.264 (versionCode 364)
- Release Tag: v0.1.264
- Signing: APK Signature Scheme v2 verified
- Signer SHA-256: 8b70ca410a14ae4f3942ac59f010be7d80c8b2515d24e94877d9e1e771caa0a1
- Unit Tests: 372 passed, 0 failed, 0 errors (Personal and Public editions)
- Release App Check Guard: DebugAppCheckProvider count 0 (both editions)

Included Release APKs (strictly two editions)
1. AuraStream_v0.1.264_personal_release.apk (Ad-Free, com.aurastream.app)
   Size: 9,654,512 bytes
   SHA-256: 744d357fdbbb61c42bbcc4af762d7d80fe6ad15889111ab8abdf7f64bb086a6a

2. AuraStream_v0.1.264_public_ads_release.apk (Adsterra, com.aurastream.publicapp)
   Size: 9,654,700 bytes
   SHA-256: ed982ef77fb5926381e667f06e62adac72bc81293c307d75eacf061892d78c66

Included Checksums and Documentation
- SHA256SUMS.txt
- README.txt

Changelog (v0.1.264)
- Fixed AuraApiClient.buildHttpClient concurrency race against client reconfiguration by synchronizing lookup/creation, coercing timeouts to 1-120s, and capping cached timeout buckets at 16.
- Bounded AuraApiClient.dxHandshakeLocks via unlocked-only pruning (max 32 during normal use, cleared on proxy reset and full API cache clear).
- Made AuraApiClient.resolveMediaUrl scheme checks case-insensitive for HTTPS/HTTP/FILE URLs.
- Keyed Adsterra WebView mainHandler on placement, provider, and HTML payload so disposing an old WebView cannot cancel callbacks for a newly created WebView.
- Cleared stale lastWorkerProgressMs entries on download failure, pause, cancel, delete, and clear operations, and self-removed completed retryWakeJobs entries safely.
- Deduplicated offline series episodes by epNum before computing Downloads folder size, cover selection, episode badge count, and CC ratio so headers always match the episode shelf.
- Isolated shared foreground-start failure cooldown in AppUpdaterAndPlaybackTests.backgroundServiceEtaAndSignedUrlExpiryWorkEndToEnd.
- Added 4 Robolectric regression tests covering buildHttpClient bounds and thread safety, dxHandshakeLocks pruning, uppercase media URL schemes, and download progress timestamp cleanup.

This App Created by AAA. All rights reserved.
