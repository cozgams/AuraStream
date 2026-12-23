# AuraStream v0.1.269 GitHub Push & Antigravity Handoff Checklist

This App Created by AAA. All rights reserved.

## 1. Current Verified Build Status (v0.1.269 / versionCode 369)

- `app/build.gradle.kts`: `versionCode = 369`, `versionName = "0.1.269"`
- `README.md`: updated to `# AuraStream — v0.1.269`
- Unit & Compose UI tests: `375/375` passed (0 failures, 0 errors, 0 skipped) on both Personal and Public editions
- `AAA/` release artifacts verified on disk:
  - `AuraStream_v0.1.269_personal_release.apk` (`com.aurastream.app`, Ad-Free) — 9,669,036 bytes
  - `AuraStream_v0.1.269_public_ads_release.apk` (`com.aurastream.publicapp`, Ads Enabled) — 9,668,940 bytes
  - `AuraStream_v0.1.269_release.zip` — 17,479,414 bytes (`unzip -t` OK)
  - `SHA256SUMS.txt` and `README.txt`
- APK verification passed on both editions:
  - APK Signature Scheme v2: `true`
  - Signing cert SHA-256: `8b70ca410a14ae4f3942ac59f010be7d80c8b2515d24e94877d9e1e771caa0a1`
  - `DebugAppCheckProvider` DEX hits: `0`
- Pre-push workspace audit passed:
  - Zero real leaked secrets/tokens in source, workflows, or docs (test matches in `EngineReliabilityAndUiHardeningTest.kt` are synthetic dummy fixtures)
  - Zero deprecated secret references in `.github/workflows/`
  - Zero `TODO`/`FIXME`/`HACK` or `printStackTrace` calls in `app/src/main/java/`
  - Zero `android:debuggable="true"` entries in `AndroidManifest.xml`
  - Zero UI emojis (only subtitle filter regex symbols in `VoiceSubtitleEngine.kt`)
  - Local `app/google-services.json` (gitignored) matches project `gen-lang-client-0344533483`, both packages have Web OAuth (`client_type=3`), and project SHA-1 is registered on both
  - `backup_rules.xml` and `data_extraction_rules.xml` exclude sensitive lock/account/ad/AI-key preferences

## 2. Audit Findings & Non-Blocking Items to Review

1. **Stale static store metadata (`docs/store-site/version.json`)**
   - Still points to `v0.1.160` (old ~29.8 MB APK sizes). `release.yml` automatically updates Cloudflare R2 `release.json`, so update or remove `docs/store-site/version.json` only if any static page reads it directly.
2. **Release tag vs `versionName` mismatch risk (`.github/workflows/release.yml`)**
   - Pushing a `v*` tag overrides the release asset filename version without modifying `app/build.gradle.kts`. Always bump `versionCode` and `versionName` in `app/build.gradle.kts` before creating a `v*` tag.
3. **Keystore alignment (`release.yml` Option A vs Option B)**
   - `release.yml` supports custom permanent release keystores (`AURASTREAM_KEYSTORE_BASE64`, `AURASTREAM_KEYSTORE_PASS`, `AURASTREAM_KEY_ALIAS`, `AURASTREAM_KEY_PASS`) and falls back to `debug.keystore.base64` / `androiddebugkey` if custom credentials are not configured.
   - If using a custom keystore (`Option B`), add its public SHA-1 and SHA-256 to BOTH `com.aurastream.app` and `com.aurastream.publicapp` in Firebase Console and update the `GOOGLE_SERVICES_JSON` GitHub secret.
   - Remember Android blocks in-place updates between APKs signed with different certificates.
4. **Network & Play policy notes (`app/src/main/AndroidManifest.xml`)**
   - `usesCleartextTraffic="true"` is enabled for dynamic streaming mirrors, while `network_security_config.xml` enforces HTTPS for Firebase, Google, Groq, GitHub, Cloudflare R2, and Workers.
   - `REQUEST_INSTALL_PACKAGES` is required for the in-app sideload updater; remove only if submitting to Google Play.
5. **Release lint check disabled (`app/build.gradle.kts`)**
   - `lint { checkReleaseBuilds = false; abortOnError = false }` keeps CI builds fast. Run `./gradlew :app:lintDebug` locally in Antigravity if you want a full Android Lint report.
6. **Public repo hygiene for `debug.keystore.base64`**
   - `cozgams/AuraStream` is public. Keep any private production keystore strictly outside git (injected only via GitHub Actions Secrets). `debug.keystore.base64` is currently present in the AI Studio workspace for container builds.

## 3. Exact 9 Active GitHub Repository Secrets

Verify under GitHub -> Settings -> Secrets and variables -> Actions (see `docs/github-secrets.md`):

- Signing (`release.yml`): `AURASTREAM_KEYSTORE_BASE64`, `AURASTREAM_KEYSTORE_PASS`, `AURASTREAM_KEY_ALIAS`, `AURASTREAM_KEY_PASS`
- Firebase (`release.yml`, `ci.yml`): `GOOGLE_SERVICES_JSON` (raw JSON, NOT base64)
- Cloudflare R2 Worker (`release.yml`): `R2_UPLOAD_TOKEN`
- External website automation (NOT wired into `release.yml`): `CLOUDFLARE_ACCOUNT_ID`, `CLOUDFLARE_API_KEY`, `CLOUDFLARE_EMAIL`

Do NOT add deprecated secrets (`GOOGLE_SERVICES_JSON_BASE64`, `ANDROID_KEY_BASE64`, `ANDROID_KEYSTORE_PASSWORD`, `ANDROID_KEY_ALIAS`, `ANDROID_KEY_PASSWORD`).

## 4. Steps After Pushing to GitHub

1. Wait for both workflows in GitHub Actions to finish green:
   - `Android CI` (`.github/workflows/ci.yml`)
   - `Build and Release Android APK` (`.github/workflows/release.yml`)
2. In the `Build and Release Android APK` log under `Prepare Firebase google-services.json`, confirm:
   - `Verified SHA-1 match` for both `com.aurastream.app` and `com.aurastream.publicapp` (no SHA-1 mismatch warning)
   - `Verified live Firebase API key check ... HTTP 200` for both packages
   - Zero secret values printed anywhere in logs
3. Open the release page and verify strictly three assets are attached:
   - `https://github.com/cozgams/AuraStream/releases/tag/v0.1.269`
   - `AuraStream_v0.1.269_personal_release.apk`
   - `AuraStream_v0.1.269_public_ads_release.apk`
   - `SHA256SUMS.txt`
4. Verify both Cloudflare R2 public URLs serve `0.1.269`:
   - `https://pub-38d9a5a2924d4214bcf24d910f94b765.r2.dev/release.json`
   - `https://pub-38d9a5a2924d4214bcf24d910f94b765.r2.dev/aurastream.apk`
5. Smoke-test on your Android device:
   - Google Sign-In, Firestore sync, and AI subtitles (App Check)
   - Community posts/photos/videos and lightbox swipe/zoom gestures
   - Profile avatar, theme contrast, and Download Folder CTA
   - Minimalist player gestures in normal and Clean View modes, plus PiP minimize
   - In-app update check reads `0.1.269` from R2 `release.json`

## 5. Transfer Notes for Antigravity

- First files for Antigravity to read:
  - `GEMINI.md`
  - `.agents/rules/release_rule.md`
  - `docs/github-secrets.md`
  - `docs/release-automation.md`
- Local prerequisites (gitignored, not in GitHub):
  - `app/google-services.json` (raw Firebase config for `gen-lang-client-0344533483`)
  - Signing keystore stored outside the repo with `chmod 600`
- Standard test and release build commands:
  - `./gradlew :app:testDebugUnitTest`
  - `./gradlew :app:testDebugUnitTest -PaurastreamEdition=public`
  - `./gradlew :app:assembleRelease -PaurastreamReleaseCertSha256=<cert_sha256>`
  - `./gradlew :app:assembleRelease -PaurastreamEdition=public -PaurastreamReleaseCertSha256=<cert_sha256>`
- Remember `.gitignore` excludes `*.apk` and `AAA/*.zip`, so `AAA/` binary release bundles stay local and are never committed to GitHub.
