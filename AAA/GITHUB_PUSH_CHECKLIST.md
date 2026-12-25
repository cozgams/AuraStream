# AuraStream v0.1.296 GitHub Push & Antigravity Handoff Checklist

This App Created by AAA. All rights reserved.

## 1. Current Verified Build Status (v0.1.296 / versionCode 396)

- `app/build.gradle.kts`: `versionCode = 396`, `versionName = "0.1.296"`
- `docs/store-site/version.json`: updated to `v0.1.296`
- `docs/release-notes/v0.1.296.md`: added
- `docs/external-whisper-cc-setup.md`: added (open-source `faster-whisper` batch CC generator & Cloud CC upload guide)
- Firestore security rules: deployed via `fax.DeployRules` and verified with `7/7` local emulator tests passing (`firestore.test.js`)
- Unit & Compose UI tests: `401/401` Personal (`com.aurastream.app`) and `401/401` Public (`com.aurastream.publicapp`) passed (0 failures, 0 errors, 0 skipped)
- `AAA/` release artifacts verified on disk:
  - `AuraStream_v0.1.296_personal_release.apk` (`com.aurastream.app`, Ad-Free) — 23,811,556 bytes
  - `AuraStream_v0.1.296_public_ads_release.apk` (`com.aurastream.publicapp`, Ads Enabled) — 23,811,580 bytes
  - `AuraStream_v0.1.296_release.zip` — bundled and verified with `unzip -t`
  - `SHA256SUMS.txt` and `README.txt`
- APK verification passed on both editions:
  - APK Signature Scheme v2: `true`
  - Signing cert SHA-256: `8b70ca410a14ae4f3942ac59f010be7d80c8b2515d24e94877d9e1e771caa0a1`
  - `DebugAppCheckProvider` DEX hits: `0`

## 2. Key Fixes Shipped in v0.1.296

- **VoiceSubtitleEngine Cancellation Fix**: Rethrew non-timeout `CancellationException` at the top of the chunk worker retry loop so cancelled CC tasks stop cleanly without logging false errors or clearing chunk cues.
- **App Check Task Cancellation Fix**: Added `addOnCanceledListener` to `AppCheckInit.refreshAppCheckTokenNow` so cancelled token tasks resume immediately.
- **Auto-Backup Exclusions**: Excluded `aura_cloud_cc_backup.xml` and `aura_builtin_cc_cache.xml` from `backup_rules.xml` and `data_extraction_rules.xml`.

## 3. Exact 9 Active GitHub Repository Secrets

Verify under GitHub -> Settings -> Secrets and variables -> Actions (see `docs/github-secrets.md`):

- Signing (`release.yml`): `AURASTREAM_KEYSTORE_BASE64`, `AURASTREAM_KEYSTORE_PASS`, `AURASTREAM_KEY_ALIAS`, `AURASTREAM_KEY_PASS`
- Firebase (`release.yml`, `ci.yml`): `GOOGLE_SERVICES_JSON` (raw JSON, NOT base64)
- Cloudflare R2 Worker (`release.yml`): `R2_UPLOAD_TOKEN`
- External website automation (NOT wired into `release.yml`): `CLOUDFLARE_ACCOUNT_ID`, `CLOUDFLARE_API_KEY`, `CLOUDFLARE_EMAIL`

Do NOT add deprecated secrets (`GOOGLE_SERVICES_JSON_BASE64`, `ANDROID_KEY_BASE64`, `ANDROID_KEYSTORE_PASSWORD`, `ANDROID_KEY_ALIAS`, `ANDROID_KEY_PASSWORD`).

## 4. Note on GitHub `AAA/` Folder vs GitHub Releases

- `.gitignore` excludes loose `*.apk` files while keeping `AAA/AuraStream_v0.1.296_release.zip`, `AAA/README.txt`, `AAA/SHA256SUMS.txt`, and `AAA/GITHUB_PUSH_CHECKLIST.md` visible in the `AAA/` folder.
- Pushing code changes to `main` automatically runs `.github/workflows/release.yml`, which builds, signs, and publishes both `v0.1.296` APKs + `SHA256SUMS.txt` to GitHub Releases (`https://github.com/cozgams/AuraStream/releases/tag/v0.1.296`) and uploads the Public APK + `release.json` to Cloudflare R2.
