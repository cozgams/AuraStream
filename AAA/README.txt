AuraStream for Android - v0.1.143 Release Bundle (versionCode 243)
==================================================================

This App Created by AAA. All rights reserved.

Included Release Artifacts (Strictly Two APKs Only)
---------------------------------------------------
1. AuraStream_v0.1.143_personal_release.apk
   - Edition: Personal Edition (100% Ad-Free + Firebase AI Logic + Cloud Sync)
   - Package Name: com.aurastream.app
   - Exact File Size: 9,691,619 bytes
   - SHA-256: d81eb98ac08559606ccd45031ead83a5d90b9f3df01b2a9e7e58af3eabb1b460

2. AuraStream_v0.1.143_public_ads_release.apk
   - Edition: Public Edition (Adsterra Primary + Backup Smartlink Rotation + User Google AI Studio API Key Pool)
   - Package Name: com.aurastream.publicapp
   - Exact File Size: 9,691,631 bytes
   - SHA-256: 1c811510bb830a06c2005c81d9b9d50787253ef91d5cc36bc7d1da62e6e687f2
   - Cloudflare R2 Public Mirror: https://pub-38d9a5a2924d4214bcf24d910f94b765.r2.dev/aurastream.apk

What Is New in v0.1.143
-----------------------
- Fixed Network & API Line Switching Reliability: Cancelled and cleared stale in-flight request coalescing entries when switching or resetting server nodes, synchronized shared OkHttp client rebuilds on Wi-Fi Turbo and proxy changes, preserved actual upstream HTTP error codes in failover diagnostics, bounded sniffed HLS playlist reads to 4 MB, and failed fast with explicit errors when all HLS master variants fail validation.
- Fixed Player & Playback State Integrity: Preserved saved unfinished episode resume timestamps in selectEpisode instead of resetting progress to 0 on re-selection, hardened AuraOkHttpDataSource stream/response volatility during cross-thread closes, aligned batch dubbing eligibility with single-episode dubbing (supporting Firebase AI Logic and saved download-time subtitles), and guarded cloud sync vault listener updates against overwriting in-flight local edits.
- Improved Ad Engine, Cover Cache & Updater Resilience: Synchronized ad pacing cooldowns and counters with a dedicated lock, verified rendered bounding-box dimensions on Adsterra creatives so 0x0/1x1 tracking pixels do not mask fallback cards, cleaned up popup WebViews reliably, isolated in-flight image decodes by resolution bucket so thumbnails never downgrade full-size posters, excluded active temp files from cache pruning, cleaned stale partial update metadata on HTTP 416 errors, fast-skipped translation queuing when offline without active AI backends, unified search history to 20 entries, and extended symbol stripping across translators and dubbing sanitizers.
