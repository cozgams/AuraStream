# AuraStream v0.1.278 GitHub Push & Antigravity Handoff Checklist

This App Created by AAA. All rights reserved.

## 1. Current Verified Build Status (v0.1.278 / versionCode 378)

- `app/build.gradle.kts`: `versionCode = 378`, `versionName = "0.1.278"`
- `README.md`: `# AuraStream — v0.1.278`
- `docs/store-site/version.json`: updated to `v0.1.278`
- `docs/release-notes/v0.1.278.md`: added
- Unit & Compose UI tests: `384/384` passed (0 failures, 0 errors, 0 skipped) on both Personal and Public editions
- `AAA/` release artifacts verified on disk:
  - `AuraStream_v0.1.278_personal_release.apk` (`com.aurastream.app`, Ad-Free) — 9,704,420 bytes
  - `AuraStream_v0.1.278_public_ads_release.apk` (`com.aurastream.publicapp`, Ads Enabled) — 9,704,356 bytes
  - `AuraStream_v0.1.278_release.zip` — bundled and verified with `unzip -t`
  - `SHA256SUMS.txt` and `README.txt`
- APK verification passed on both editions:
  - APK Signature Scheme v2: `true`
  - Signing cert SHA-256: `8b70ca410a14ae4f3942ac59f010be7d80c8b2515d24e94877d9e1e771caa0a1`
  - `DebugAppCheckProvider` DEX hits: `0`

## 2. Key Improvements Shipped in v0.1.278

- Added pure helper guards `shouldPreparePlayerStream` and `shouldPlayPlayerNow` in `HomePlayerMedia.kt` and gated `HomeDramaPlayerPage` stream preparation, `playWhenReady` sync, `pendingCodecRecovery`, and `shouldKeepScreenOn` on `pageState.isHostForeground` so late async stream URLs never allocate hardware codecs or start audio while backgrounded.
- Gated `CcLayoutEditorScreen` preview stream preparation and `playWhenReady` sync on `isEditorForeground`.
- Fixed `HomeFeedScreen.suspendPlayerCodecsForBackground` to check `latestActiveBridge.isPlayingState.value` without requiring `player.playWhenReady`, closing a same-frame race where forced-ad or App Lock pauses could drop `wasPlayingBeforeBackground` before PiP/background resume.
- Updated `.github/workflows/release.yml` to extract and pass `-PaurastreamReleaseCertSha256` across all signing modes (including default keystore fallback) and enforce `apksigner verify` (Scheme v2) plus zero `DebugAppCheckProvider` DEX hits on both release APKs.
- Removed the last unused `LocalConfiguration` import (`HomePlayerOverlayLayer.kt`), aligned `README.md` strictly with shipped features, and added regression unit test `v01278_backgroundStreamPrepareAndPlayGuards` (`384/384` tests passing on both editions).

## 3. Exact 9 Active GitHub Repository Secrets

Verify under GitHub -> Settings -> Secrets and variables -> Actions (see `docs/github-secrets.md`):

- Signing (`release.yml`): `AURASTREAM_KEYSTORE_BASE64`, `AURASTREAM_KEYSTORE_PASS`, `AURASTREAM_KEY_ALIAS`, `AURASTREAM_KEY_PASS`
- Firebase (`release.yml`, `ci.yml`): `GOOGLE_SERVICES_JSON` (raw JSON, NOT base64)
- Cloudflare R2 Worker (`release.yml`): `R2_UPLOAD_TOKEN`
- External website automation (NOT wired into `release.yml`): `CLOUDFLARE_ACCOUNT_ID`, `CLOUDFLARE_API_KEY`, `CLOUDFLARE_EMAIL`

Do NOT add deprecated secrets (`GOOGLE_SERVICES_JSON_BASE64`, `ANDROID_KEY_BASE64`, `ANDROID_KEYSTORE_PASSWORD`, `ANDROID_KEY_ALIAS`, `ANDROID_KEY_PASSWORD`).

## 4. Note on GitHub `AAA/` Folder vs GitHub Releases

- `.gitignore` excludes `*.apk` and `AAA/*.zip` (and AI Studio Explorer / GitHub Sync blocks binary `.apk`/`.zip` uploads), so syncing source code updates `AAA/README.txt`, `AAA/SHA256SUMS.txt`, and `AAA/GITHUB_PUSH_CHECKLIST.md` while leaving legacy tracked zips untouched.
- Pushing code changes to `main` automatically runs `.github/workflows/release.yml`, which builds, signs, and publishes both `v0.1.278` APKs + `SHA256SUMS.txt` to GitHub Releases (`https://github.com/cozgams/AuraStream/releases/tag/v0.1.278`) and uploads the Public APK + `release.json` to Cloudflare R2.
