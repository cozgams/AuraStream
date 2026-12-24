# AuraStream v0.1.289 GitHub Push & Antigravity Handoff Checklist

This App Created by AAA. All rights reserved.

## 1. Current Verified Build Status (v0.1.289 / versionCode 389)

- `app/build.gradle.kts`: `versionCode = 389`, `versionName = "0.1.289"`
- `README.md`: `# AuraStream — v0.1.289`
- `docs/store-site/version.json`: updated to `v0.1.289`
- `docs/release-notes/v0.1.289.md`: added
- Unit & Compose UI tests: `390/390` Personal (`com.aurastream.app`) and `390/390` Public (`com.aurastream.publicapp`) passed (0 failures, 0 errors, 0 skipped)
- `AAA/` release artifacts verified on disk:
  - `AuraStream_v0.1.289_personal_release.apk` (`com.aurastream.app`, Ad-Free) — 9,789,832 bytes
  - `AuraStream_v0.1.289_public_ads_release.apk` (`com.aurastream.publicapp`, Ads Enabled) — 9,789,880 bytes
  - `AuraStream_v0.1.289_release.zip` — bundled and verified with `unzip -t`
  - `SHA256SUMS.txt` and `README.txt`
- APK verification passed on both editions:
  - APK Signature Scheme v2: `true`
  - Signing cert SHA-256: `8b70ca410a14ae4f3942ac59f010be7d80c8b2515d24e94877d9e1e771caa0a1`
  - `DebugAppCheckProvider` DEX hits: `0`
  - Kotlin release compiler warnings: `0`

## 2. Key Improvements & Fixes Shipped in v0.1.289

- **Groq Whisper Continuation Recovery**: Updated `VoiceSubtitleEngine` so physically sliced WAV tail sub-chunks can use any active key pool provider (including Groq-only Public Edition setups), and added `v01289_groqOnlyPoolContinuationOnSlicedWavTail` in `CcAccuracyAndSyncTest.kt`.
- **Mixed-Format HLS Completeness**: Updated `EpisodeAudioExtractor` to flush prior AAC buffers cleanly before transitioning into fMP4 remux on mixed HLS streams instead of dropping trailing segments.
- **State Cleanup & Android Lint Fixes**: Fixed `AuraViewModelSubtitlesAndAi` so cancelled zero-cue jobs are not marked partial, fixed `StringFormatInvalid` in `strings.xml`, resolved `SuspiciousIndentation` warnings, and guarded `InlinedApi` constants in `EpisodeAudioExtractor` and `DownloadForegroundService`.

## 3. Exact 9 Active GitHub Repository Secrets

Verify under GitHub -> Settings -> Secrets and variables -> Actions (see `docs/github-secrets.md`):

- Signing (`release.yml`): `AURASTREAM_KEYSTORE_BASE64`, `AURASTREAM_KEYSTORE_PASS`, `AURASTREAM_KEY_ALIAS`, `AURASTREAM_KEY_PASS`
- Firebase (`release.yml`, `ci.yml`): `GOOGLE_SERVICES_JSON` (raw JSON, NOT base64)
- Cloudflare R2 Worker (`release.yml`): `R2_UPLOAD_TOKEN`
- External website automation (NOT wired into `release.yml`): `CLOUDFLARE_ACCOUNT_ID`, `CLOUDFLARE_API_KEY`, `CLOUDFLARE_EMAIL`

Do NOT add deprecated secrets (`GOOGLE_SERVICES_JSON_BASE64`, `ANDROID_KEY_BASE64`, `ANDROID_KEYSTORE_PASSWORD`, `ANDROID_KEY_ALIAS`, `ANDROID_KEY_PASSWORD`).

## 4. Note on GitHub `AAA/` Folder vs GitHub Releases

- `.gitignore` excludes loose `*.apk` files while keeping `AAA/AuraStream_v0.1.289_release.zip`, `AAA/README.txt`, `AAA/SHA256SUMS.txt`, and `AAA/GITHUB_PUSH_CHECKLIST.md` visible in the `AAA/` folder.
- Pushing code changes to `main` automatically runs `.github/workflows/release.yml`, which builds, signs, and publishes both `v0.1.289` APKs + `SHA256SUMS.txt` to GitHub Releases (`https://github.com/cozgams/AuraStream/releases/tag/v0.1.289`) and uploads the Public APK + `release.json` to Cloudflare R2.
