AuraStream v0.1.253 (versionCode 353) — Signed Release Bundle
This App Created by AAA. All rights reserved.

Included Release Artifacts (Strictly Two Release APKs Only):
1. AuraStream_v0.1.253_personal_release.apk
   - Edition: Personal Edition (Ad-Free)
   - Application ID: com.aurastream.app
   - Size: 9,598,400 bytes (9.15 MB)
   - SHA-256: 2d6a05e8de4d8b724b7138c2c18887cb28ada1f79b4c14a705d6c04c18ca1acd
   - Signing: APK Signature Scheme v2 verified (permanent cert SHA-256: 8b70ca410a14ae4f3942ac59f010be7d80c8b2515d24e94877d9e1e771caa0a1)

2. AuraStream_v0.1.253_public_ads_release.apk
   - Edition: Public Edition (Adsterra)
   - Application ID: com.aurastream.publicapp
   - Size: 9,598,428 bytes (9.15 MB)
   - SHA-256: 1b37ab3aef82ae8167ab6f1def0bb0e2c9bb4d363eb31e613104038ec9f5278b
   - Signing: APK Signature Scheme v2 verified (permanent cert SHA-256: 8b70ca410a14ae4f3942ac59f010be7d80c8b2515d24e94877d9e1e771caa0a1)

3. SHA256SUMS.txt
   - SHA-256 verification checksums for both signed release APKs.

4. README.txt
   - Release notes, exact APK sizes, and verification metadata.

What Changed in v0.1.253:
- End-to-End Downloader Storage-Full Guard: Fixed zero-byte-free masking in AuraRepository so 0 bytes free on a real mounted partition is reported accurately (never masked as 4 GB), added StorageFullException and full ENOSPC cause-chain detection, and guarded downloads at pre-flight, HTTP Content-Length/Content-Range, pre-merge, and every 2 MB during streaming writes across HLS, single-stream MP4, and parallel MP4 parts.
- Smart Parallel-to-Single MP4 Fallback: Automatically switches from 2x-space parallel range merge to single-stream MP4 when free storage fits 1x episode plus the 50 MB safety reserve.
- Instant Queue Auto-Pause on Storage Full: Cancels running parallel workers and pending retry wakeups immediately on StorageFullException/ENOSPC with zero wasted retries, pauses the queue cleanly, blocks manual/network-restore resume until space is freed, and formats user-facing errors without raw errno strings.
- Cross-Sector Storage Protection: EpisodePrebufferManager automatically steps aside below 50 MB (opening prebuffer) and 100 MB (full-episode cache), AppUpdater checks 25 MB + remaining APK size and fails fast on ENOSPC without mirror retries, and Smart Wi-Fi Auto-Download skips queuing when paused or low on space.
- Downloads Hub Storage Guard Banner: Added live storage refresh and a Material 3 Storage Guard warning banner with a 1-tap Clear Cache button when device space runs low.
- Regression Coverage: Added deterministic Robolectric tests verifying zero-byte detection, ENOSPC cause chains, pre-flight and Content-Length abort without retries, prebuffer/AppUpdater backoff, and clean error formatting across both Personal and Public editions.

GitHub Release:
https://github.com/cozgams/AuraStream/releases/tag/v0.1.253

This App Created by AAA. All rights reserved.
