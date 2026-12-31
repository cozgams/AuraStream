AuraStream Android Release Package - v0.1.323 (versionCode 423)
This App Created by AAA. All rights reserved.

Release Artifacts:
1. AuraStream_v0.1.323_personal_release.apk
   - Application ID: com.aurastream.app
   - Size: 22,299,869 bytes
   - SHA-256: 6696c330a5863af820312ac84ca3acf19a304586b197c958d8085c7394437961
   - Download: https://github.com/cozgams/AuraStream/releases/download/v0.1.323/AuraStream_v0.1.323_personal_release.apk

2. AuraStream_v0.1.323_public_ads_release.apk
   - Application ID: com.aurastream.publicapp
   - Size: 22,308,549 bytes
   - SHA-256: b93025db30998e53fff5f418a2d789572434f774a5d4c1719c9b40fe12d54b40
   - Download (GitHub): https://github.com/cozgams/AuraStream/releases/download/v0.1.323/AuraStream_v0.1.323_public_ads_release.apk
   - Download (R2): https://pub-38d9a5a2924d4214bcf24d910f94b765.r2.dev/aurastream.apk

Release Signing Certificate SHA-256:
8de316d077b49a84927aa29fdef563ade7064bcef4fb55d099f20644d236689f

Highlights (v0.1.322 - v0.1.323):
- Closed Offline-Only Mode defense-in-depth gaps across AuraApiClient, CloudflareAiClient, GroqAudioClient, HybridDramaTranslator, StartupWarmupManager, AuraViewModelUpdatesAndDiagnostics, EpisodePrebufferManager, AuraApiMediaDownloader, AppUpdater, AuraViewModelCloudSync, and SystemHealthChecker
- Reset stuck in-progress UI flags (isRunningSystemHealthCheck, isProbingLines, isRunningDiag, appUpdateState checking/downloading) when enabling Offline-Only Mode and added finally reset in downloadAndInstallAppUpdateImpl
- Added transparent legacy PBKDF2-SHA1 verification and automatic hash upgrade in LocalAccountStore.signInEmailAccount
- Added AES-128-CBC cover decryption, in-place repair of existing encrypted cover.jpg files, single/unquoted HLS URI attribute parsing, and verified series_init_done marking in scripts/aaa_drive_archiver.py
- Added regression tests covering v0.1.322 and v0.1.323 offline guards, stuck UI state resets, updater/prebuffer/health pauses, and legacy PBKDF2-SHA1 sign-in upgrade

Verify Checksums:
sha256sum -c SHA256SUMS.txt
