# AuraStream Architecture & Subsystem Map

This App Created by AAA. All rights reserved.

## 1. High-Level Pattern

AuraStream follows an **MVVM** architecture with Kotlin Coroutines, `StateFlow`, `collectAsStateWithLifecycle`, and Jetpack Compose (Material 3):

- **UI Layer (`app/src/main/java/com/aurastream/app/ui/`):**
  - `AuraViewModel.kt` + split extension files (`AuraViewModelSubtitlesAndAi.kt`, `AuraViewModelCloudSync.kt`, `AuraViewModelDownloads.kt`, etc.) hold application state and side-effect orchestration.
  - `screens/` contains Compose screens and bottom sheets (`HomeFeedScreen.kt`, `HomeDramaPlayerPage.kt`, `HomePlayerSheets.kt`, `CcLayoutEditorScreen.kt`, `DownloadsScreen.kt`, `ProfileScreen.kt`, `SettingsScreen.kt`, `CategoryAndDiscoverScreen.kt`).
- **Data Layer (`app/src/main/java/com/aurastream/app/data/`):**
  - Networking & Catalog: `AuraApiClient.kt`, `AuraApiParsers.kt`, `AuraApiDx150Tunnel.kt` (standard HTTPS port 443; primary nodes `huangguoai.com`, `huangguoai.ai`, `huangguoai.io`).
  - Playback & Prebuffer: Media3 ExoPlayer managed in player pages, `EpisodePrebufferManager`.
  - Offline Downloads: `AuraApiMediaDownloader.kt`, `BackgroundDownloadRunner.kt`, `DownloadForegroundService.kt` (implements Android 15+ `onTimeout` overrides for `dataSync` FGS), `OfflineMediaPipeline.kt`.
  - Authentication & App Check: `GoogleCredentialAuthHelper.kt` (Jetpack Credential Manager Google Sign-In), `AppCheckInit.kt` (Play Integrity / `addOnCanceledListener`).
  - Cloud Sync & Shared CC: `CloudUserSyncRepository.kt`, `CloudSubtitleRepository.kt`.
  - AI & Subtitle Engine: `VoiceSubtitleEngine.kt`, `EpisodeAudioExtractor.kt`, `BuiltInSubtitleDetector.kt` (on-device ML Kit Latin OCR), `GeminiApiKeyPool.kt` (encrypted multi-key vault & routing).
  - Ads (Public Edition only): `AuraAdsManager.kt`.
  - Self-Updater: `AppUpdater.kt` (checks GitHub Releases / R2 `release.json`).

## 2. Dual-Edition Gating

Edition is controlled at Gradle build time via `-PaurastreamEdition=public` (`BuildConfig.ADS_ENABLED`):

| Feature | Personal (`com.aurastream.app`) | Public (`com.aurastream.publicapp`) |
| --- | --- | --- |
| Ads (Adsterra/Monetag) | Disabled | Enabled |
| Shared Cloud CC (`/shared_subtitles`) | Enabled (download + auto-backup) | Strictly Disabled |
| Manual `.vtt` / `.srt` Import (`More` sheet) | Enabled | Enabled |
| Mandatory Live API Key Gate | Optional backup keys | Required live Gemini/Groq key |
| Local AI CC Cache (`filesDir/aura_subtitles`) | Enabled (24 MB / 2,500 files) | Enabled (24 MB / 2,500 files) |

Key gating function: `CloudSubtitleRepository.isCloudCcEnabledForCurrentEdition()`.

## 3. Closed Caption (CC) Resolution & Backup Order

When an episode opens with CC enabled (`AuraViewModelSubtitlesAndAi.kt` + `VoiceSubtitleEngine.kt`):

1. **Loaded UI state / In-memory LRU cache** (96 entries).
2. **Durable local disk cache** (`offlineDir/subtitles_en.vtt` first, then `filesDir/aura_subtitles/{videoId}_ep{epNum}_en.vtt`).
   - On Personal Edition, if the local file is not recorded in the persistent backup ledger (`aura_cloud_cc_backup`), it queues a silent background upload (`0` writes if already backed up).
   - Local/imported/Cloud CC always takes priority over any cached `BuiltInSubtitleDetector` OCR verdict so manual imports and regenerated tracks are never shadowed after restart.
3. **Shared Cloud CC cache** (`CloudSubtitleRepository.tryDownloadIfPersonal`, **Personal Edition only**, ~150ms, 4s timeout).
   - Checked **before** the slower (~6.5s) remote video frame OCR probe.
   - Downloaded hash is persisted into `aura_cloud_cc_backup` so it is never circularly re-uploaded.
4. **Built-in English CC detector** (`BuiltInSubtitleDetector.detectOrGetCached`, on-device ML Kit OCR on cropped lower-center video band, letterbox-aware).
5. **AI Voice-to-English CC Generation** (`VoiceSubtitleEngine.generateEpisodeSubtitles`).
   - Parallel chunked transcription via Gemini/Groq (`task`: detect language + translate to English WebVTT cues).
   - Non-timeout `CancellationException` is rethrown cleanly across chunk workers.
   - On complete success, saves durably to disk, updates memory cache, and uploads to `/shared_subtitles` on Personal Edition.
6. **Automatic Post-Login Backup Sweep** (`CloudSubtitleRepository.scheduleAutoBackupAllLocalIfPersonal`):
   - Triggered 3.5s after Google Sign-In on Personal Edition only.
   - Scans `VoiceSubtitleEngine.listDurableLocalSubtitles()`, skips ledger matches and 7-day `remote_owned` entries, uploads up to 40 episodes per sweep with 600ms spacing.
   - Cancelled cleanly on sign-out and `ViewModel.onCleared()`.

## 4. Manual Subtitle Import Flow (Both Editions)

1. User opens player `More` sheet (`HomePlayerSheets.kt`) -> **Import .vtt / .srt** (`ActivityResultContracts.OpenDocument()`).
2. `AuraViewModel.importSubtitleFile` reads bytes (512 KB cap) on `Dispatchers.IO`.
3. `VoiceSubtitleEngine.decodeSubtitleBytes` auto-detects UTF-8, UTF-8 BOM, UTF-16LE BOM, and UTF-16BE BOM.
4. `VoiceSubtitleEngine.parseImportedSubtitleText` handles both `.vtt` (dot ms) and `.srt` (comma ms), skips `STYLE`/`REGION`/multi-line `NOTE` blocks (preserving stacked `NOTE Language:`), and strips HTML & ASS override tags (`{\an8}`).
5. `VoiceSubtitleEngine.cacheImportedSubtitles` cancels any in-flight AI job, clears built-in verdict overrides, saves online + optional offline `.vtt`, updates UI immediately, and (Personal Edition only) shares to `/shared_subtitles`.

## 5. Key Storage & Backup Exclusion Rules

- `filesDir/aura_subtitles/`: durable online WebVTT cache (up to 24 MB / 2,500 files).
- `backup_rules.xml` & `data_extraction_rules.xml` exclude hardware-bound/sensitive/cache prefs:
  - `aurastream_security_lock_v1.xml`
  - `aurastream_accounts_v1.xml`
  - `aurastream_ad_pacing_prefs.xml`
  - `aurastream_ai_keys_vault.xml`
  - `aura_cloud_cc_backup.xml`
  - `aura_builtin_cc_cache.xml`

## 6. Upstream Streaming Endpoints (HTTPS Port 443)

- Nodes: `https://huangguoai.com`, `https://huangguoai.ai`, `https://huangguoai.io`
- Catalog: `GET /api/videos/category/{cate}?page={page}&size=24&sort=hot`
- Detail: `GET /api/videos/{id}`
- Playback: `POST /api/videos/{id}/episodes/{ep}/playback` (primary) and `GET /api/videos/{id}/play?ep={ep}` (legacy fallback)
- Related / Tag / Comments: `GET /api/videos/{id}/related`, `GET /api/videos/tag/{tagName}?page={page}&size=24`, `GET /api/videos/{id}/comments?ep={ep}&page=1&size=20`
