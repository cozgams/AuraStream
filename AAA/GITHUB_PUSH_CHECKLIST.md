# AuraStream v0.1.286 GitHub Push & Antigravity Handoff Checklist

This App Created by AAA. All rights reserved.

## 1. Current Verified Build Status (v0.1.286 / versionCode 386)

- `app/build.gradle.kts`: `versionCode = 386`, `versionName = "0.1.286"`
- `README.md`: `# AuraStream — v0.1.286`
- `docs/store-site/version.json`: updated to `v0.1.286`
- `docs/release-notes/v0.1.286.md`: added
- Unit & Compose UI tests: `385/385` Personal (`com.aurastream.app`) and `384/384` Public (`com.aurastream.publicapp`) passed (0 failures, 0 errors, 0 skipped)
- `AAA/` release artifacts verified on disk:
  - `AuraStream_v0.1.286_personal_release.apk` (`com.aurastream.app`, Ad-Free) — 9,757,296 bytes
  - `AuraStream_v0.1.286_public_ads_release.apk` (`com.aurastream.publicapp`, Ads Enabled) — 9,757,472 bytes
  - `AuraStream_v0.1.286_release.zip` — bundled and verified with `unzip -t`
  - `SHA256SUMS.txt` and `README.txt`
- APK verification passed on both editions:
  - APK Signature Scheme v2: `true`
  - Signing cert SHA-256: `8b70ca410a14ae4f3942ac59f010be7d80c8b2515d24e94877d9e1e771caa0a1`
  - `DebugAppCheckProvider` DEX hits: `0`
  - Kotlin release compiler warnings: `0`

## 2. Key Improvements & Fixes Shipped in v0.1.286

- **Adaptive 1x..4x Parallel Offline CC Scheduler**: Replaced fixed 2-worker semaphore with a priority scheduler in `OfflineMediaPipeline` scaling dynamically (`1x..4x`) via `GeminiApiKeyPool.computeRecommendedParallelCcWorkers`, sorting by recent series recency and Resume EP ascending, yielding to active foreground player CC (`VoiceSubtitleEngine.isForegroundCcActive()`), backing off smoothly on 429 limits, and supporting interactive Pause/Resume from `DownloadsScreen`.
- **Faster Single-Pass CC & Seamless Foreground Coalescing**: Raised `EpisodeAudioExtractor.SINGLE_PASS_MAX_DURATION_MS` to `210_000L` (3m 30s), upgraded `VoiceSubtitleEngine` coalesced listeners so late-attaching foreground viewers stream live progress updates immediately, and added bounded one-shot partial-chunk auto-recovery in `AuraViewModelSubtitlesAndAi`.
- **Strict Offline-Only Mode & Background Guards**: Cancelled `OfflineMediaPipeline` on enabling Offline-Only Mode, resumed backfill on disabling, guarded `AuraViewModelDownloads`, `BackgroundDownloadRunner`, `AuraViewModel.onCleared`, and manual offline CC generators against `offlineOnlyMode` / `wifiOnlyDownload`, and passed watch history for Resume-EP priority sorting.
- **Chrome Custom Tabs Console Helper & Clipboard Auto-Detect**: Upgraded `ApiKeyOnboardingDialog` and `ApiKeyManagerSheet` to launch AI Studio and Groq Console via in-app Chrome Custom Tabs, scan clipboard on `ON_RESUME`/`ON_START` with `GeminiApiKeyPool.extractNewCandidateKeysFromText`, display a one-tap `Verify & Add` banner, and surface the `1x..4x` parallel speed indicator.
- **Player, Downloads & Thumbnail Polish**: Added Pause/Resume & worker-speed display to `downloads_parallel_cc_banner`, fixed `Sync CC` foreground color (`auraColors.onAccent`), wrapped `Offline-Only Mode` subtitle to 2 lines, strengthened Home player top-right icon shadow contrast (`0.70f`), clarified `Partial (stream interrupted)` in `HomePlayerSheets`, and improved smart thumbnail frame sampling past opening intro bumpers.
- Added comprehensive regression unit test `v01286_adaptiveParallelCcPriorityClipboardKeysAndOfflineSafety` passing on both editions.

## 3. Exact 9 Active GitHub Repository Secrets

Verify under GitHub -> Settings -> Secrets and variables -> Actions (see `docs/github-secrets.md`):

- Signing (`release.yml`): `AURASTREAM_KEYSTORE_BASE64`, `AURASTREAM_KEYSTORE_PASS`, `AURASTREAM_KEY_ALIAS`, `AURASTREAM_KEY_PASS`
- Firebase (`release.yml`, `ci.yml`): `GOOGLE_SERVICES_JSON` (raw JSON, NOT base64)
- Cloudflare R2 Worker (`release.yml`): `R2_UPLOAD_TOKEN`
- External website automation (NOT wired into `release.yml`): `CLOUDFLARE_ACCOUNT_ID`, `CLOUDFLARE_API_KEY`, `CLOUDFLARE_EMAIL`

Do NOT add deprecated secrets (`GOOGLE_SERVICES_JSON_BASE64`, `ANDROID_KEY_BASE64`, `ANDROID_KEYSTORE_PASSWORD`, `ANDROID_KEY_ALIAS`, `ANDROID_KEY_PASSWORD`).

## 4. Note on GitHub `AAA/` Folder vs GitHub Releases

- `.gitignore` excludes loose `*.apk` files while keeping `AAA/AuraStream_v0.1.286_release.zip`, `AAA/README.txt`, `AAA/SHA256SUMS.txt`, and `AAA/GITHUB_PUSH_CHECKLIST.md` visible in the `AAA/` folder.
- Pushing code changes to `main` automatically runs `.github/workflows/release.yml`, which builds, signs, and publishes both `v0.1.286` APKs + `SHA256SUMS.txt` to GitHub Releases (`https://github.com/cozgams/AuraStream/releases/tag/v0.1.286`) and uploads the Public APK + `release.json` to Cloudflare R2.
