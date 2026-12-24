AuraStream v0.1.283 (versionCode 383)
This App Created by AAA. All rights reserved.

Included Signed Release APKs (strictly two APKs):
1. AuraStream_v0.1.283_personal_release.apk
   Package: com.aurastream.app (Personal Edition, Ad-Free)
   Size: 9,727,536 bytes
2. AuraStream_v0.1.283_public_ads_release.apk
   Package: com.aurastream.publicapp (Public Edition, Ads Enabled)
   Size: 9,727,780 bytes

Included Verification File:
- SHA256SUMS.txt

Signing Certificate SHA-256:
8b70ca410a14ae4f3942ac59f010be7d80c8b2515d24e94877d9e1e771caa0a1

Release Notes (v0.1.283):
- Upgraded BackgroundDownloadRunner to match foreground download reliability: automatically detects expired signed CDN links, evicts stale PlayInfo cache on retries, fetches fresh stream links and alternate fallback streams on failure, removes corrupt episode folders if playback verification fails, formats failures with friendly domain-masked messages, honors Standard HD fallback stream selection, and observes live network changes to immediately wake paused background downloads when internet or Wi-Fi returns.
- Fixed Loop Single Episode setting not persisting locally across app restarts by adding loopSingleEpisode to PersistedVaultState, restoring it at startup, and persisting it when toggled.
- Fixed knownVideos metadata merging (indexVideos) dropping rawTitle and rawDescription when merging partial offline or history cards, preserving collision-free live English translation updates.
- Fixed Community pagination race condition by tracking and cancelling communityLoadMoreJob during pull-to-refresh and ViewModel cleanup with coroutine Job identity guards.
- Hardened System Health Diagnostics and download error formatting so raw upstream hostnames are always masked before reaching user-facing messages.
- Verified APK Signature Scheme v2 on both APKs with zero DebugAppCheckProvider references in DEX and 389/389 unit tests passing on both Personal and Public editions.
