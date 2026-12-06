AuraStream for Android - v0.1.150 Release Bundle (versionCode 250)
==================================================================

This App Created by AAA. All rights reserved.

Included Release Artifacts (Strictly Two APKs Only)
---------------------------------------------------
1. AuraStream_v0.1.150_personal_release.apk
   - Edition: Personal Edition (100% Ad-Free + Firebase AI Logic + Cloud Sync)
   - Package Name: com.aurastream.app
   - Exact File Size: 9,773,599 bytes
   - SHA-256: b7226eb3be8fb433efb282b3818c77ee97249418fdbf8d289699360a62d46de8

2. AuraStream_v0.1.150_public_ads_release.apk
   - Edition: Public Edition (Adsterra Primary + Backup Smartlink Rotation + User Google AI Studio API Key Pool)
   - Package Name: com.aurastream.publicapp
   - Exact File Size: 9,773,611 bytes
   - SHA-256: 0dd316e9132c4c85d87c8eec8dd376f76c8a3c7351dd1d5587cc350cb897d562
   - Cloudflare R2 Public Mirror: https://pub-38d9a5a2924d4214bcf24d910f94b765.r2.dev/aurastream.apk

What Is New in v0.1.150
-----------------------
- Background Foreground Service with Live ETA Countdown & AI Voice Dubbing WakeLock Protection: Upgraded DownloadForegroundService with live download ETA countdown (~15s left, ~2m 5s left) alongside aggregate throughput, extended foreground service protection to background English AI voice dubbing so screen-off or backgrounding never interrupts AI synthesis, decoupled CPU PARTIAL_WAKE_LOCK from WifiLock when only local AI dubbing is running to save battery, and wired the notification Cancel action to stop both downloads and active AI dubbing.
- Proactive CDN Signed URL Expiry Detection & Dual-Worker Parallel PlayInfo Prefetch: Added AuraApiClient.isSignedUrlLikelyExpired supporting both decimal epoch timestamps (expires, expire, exp, e, validto) and 8-character hex CDN timestamps (wsTime, txTime) so download workers refresh expiring signed stream URLs before starting a transfer, and upgraded prefetchNextQueuedPlayInfo to prefetch up to MAX_PARALLEL_DOWNLOADS (2) queued episodes in parallel.
- Zero-Latency Offline AI Failover, Cloud Phrase Caching & Cloudflare R2 OTA Manifest Alignment: Added immediate offline detection (isDeviceOnline / isNetworkOrQuotaExhaustionError) in OfflineVoiceDubber to bypass cloud timeouts when offline, added phrase PCM caching to cloud Gemini TTS, and aligned release.json and AppUpdater.kt with Cloudflare R2 OTA metadata fallback.
