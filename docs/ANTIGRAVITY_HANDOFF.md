# AuraStream — Antigravity Master Handoff Guide

This App Created by AAA. All rights reserved.

Use this document as the single starting point when transferring the AuraStream Android project to Antigravity.

## 1. Current Verified State

- **Version:** `v0.1.296` (`versionCode = 396`, defined in `app/build.gradle.kts`)
- **Packages (strictly two editions):**
  - Personal (Ad-Free): `com.aurastream.app`
  - Public (Ads Enabled — Adsterra/Monetag): `com.aurastream.publicapp`
- **Build & SDK Baseline:** Kotlin + Jetpack Compose (Material 3) + Media3 ExoPlayer, `minSdk = 24`, `targetSdk = 36`, `compileSdk = 36`
- **Verification Status (v0.1.296):**
  - Unit tests: `401/401` Personal + `401/401` Public passing (0 failures, 0 errors, 0 skipped)
  - Firestore emulator rules tests: `7/7` passing (`firestore.test.js`, port `8085`)
  - Deployed Firestore rules: synced via `fax.DeployRules`
  - Release bundle on disk: `AAA/AuraStream_v0.1.296_release.zip` (45,157,616 bytes, `unzip -t` OK)
  - Signing cert SHA-256: `8b70ca410a14ae4f3942ac59f010be7d80c8b2515d24e94877d9e1e771caa0a1` (APK Signature Scheme v2 verified, `0` `DebugAppCheckProvider` DEX hits)
- **GitHub Repository:** `https://github.com/cozgams/AuraStream` (PUBLIC — strict zero-secret policy)
- **Latest Release Tag:** `https://github.com/cozgams/AuraStream/releases/tag/v0.1.296`

## 2. Mandatory Project Rules (from `GEMINI.md`)

1. **Zero-Emoji Policy:** Strictly zero emojis in UI strings, system notifications, release notes, README files, and user-facing copy.
2. **Attribution:** Keep `"This App Created by AAA. All rights reserved."` in About/Profile/License headers and `AAA/README.txt`.
3. **Minimalist Video Player:** No inline setting pills (`1 EP`, speed, quality, `Fill/Fit`, `CC`, `Next Ep`) or multi-button transport clusters on the video canvas. Secondary controls (including **Import .vtt / .srt**) live inside the `More` bottom sheet (`HomePlayerSheets.kt`).
4. **Smart Picture-in-Picture (PiP):** Keep `android:supportsPictureInPicture="true"` on `MainActivity`; ad countdowns and playback continue inside floating PiP.
5. **Clean View Mode:** Only hides visual clutter; never disable vertical swipe, pull-to-refresh, single-tap play/pause, hold-2x speed, double-tap seek, brightness/volume edge drags, pinch-to-zoom, or hairline scrubbing.
6. **Public Repo Secret Hygiene:** Never commit, hardcode, print, or expose GitHub tokens, API keys, keystores, signing passwords, `google-services.json`, `.env`, or service account JSON files.
7. **Strictly Two Release APKs Only:**
   - `AuraStream_v<VERSION>_personal_release.apk` (`com.aurastream.app`)
   - `AuraStream_v<VERSION>_public_ads_release.apk` (`com.aurastream.publicapp`)
   - Never publish debug APKs or duplicate `latest` APK aliases.
8. **AAA Folder Bundle Rule:** After any code/UI/bug-fix change, bump `versionCode` (+1) and `versionName`, verify unit tests, rebuild both signed APKs, update `AAA/SHA256SUMS.txt` and `AAA/README.txt` (with exact comma-formatted byte sizes), bundle into `AAA/AuraStream_v<VERSION>_release.zip`, remove stale previous ZIPs, and run `unzip -t`.
9. **Exact 9 GitHub Actions Secrets:** Do not use or fall back to deprecated secret names (`GOOGLE_SERVICES_JSON_BASE64`, `ANDROID_KEY_*`). See `docs/github-secrets.md`.

## 3. Repository Layout

```text
/
├── GEMINI.md                        # Mandatory agent/release/UI rules
├── README.md                        # Project overview & docs index
├── app/
│   ├── build.gradle.kts             # Version, Personal/Public edition flag, signing config
│   ├── src/main/AndroidManifest.xml # Permissions, PiP, DownloadForegroundService, FileProvider
│   ├── src/main/java/com/aurastream/app/
│   │   ├── MainActivity.kt          # Entry point, PiP, deep/window handling
│   │   ├── data/                    # Repositories, Cloud CC, AI CC engine, downloader, updater, ads
│   │   └── ui/                      # AuraViewModel + Compose M3 screens/sheets
│   ├── src/main/res/                # Strings, XML backup/network rules, icons, firebase config
│   └── src/test/java/               # JVM & Robolectric unit tests (15 test files, 401 tests)
├── AAA/
│   ├── AuraStream_v0.1.296_release.zip
│   ├── GITHUB_PUSH_CHECKLIST.md
│   ├── README.txt
│   └── SHA256SUMS.txt
├── docs/
│   ├── ANTIGRAVITY_HANDOFF.md       # This file
│   ├── architecture.md              # Architecture & CC resolution flow
│   ├── firestore-schema.md          # Firestore DB ID, collections, rules, emulator tests
│   ├── external-whisper-cc-setup.md # Free open-source faster-whisper batch CC guide
│   ├── github-secrets.md            # Exact 9 secrets & Firebase SHA-1 alignment
│   ├── release-automation.md        # GitHub Actions & Cloudflare R2 publish flow
│   ├── playback-diagnostics.md      # Playback debugging notes
│   ├── playback-seek.md             # Seek behavior notes
│   ├── release-notes/               # Per-version markdown changelogs
│   └── store-site/version.json      # Storefront metadata (updated per release)
├── firebase.json                    # Firestore database ID & emulator port (8085)
├── firebase-blueprint.json          # Schema blueprint
├── firestore.rules                  # Deployed zero-trust security rules
├── firestore.test.js                # Local emulator rules test suite (7 tests)
└── .github/workflows/               # ci.yml and release.yml
```

## 4. Exact Build, Test & Verification Commands

### Unit Tests (Personal & Public)
```bash
./gradlew :app:testDebugUnitTest --console=plain
./gradlew :app:testDebugUnitTest -PaurastreamEdition=public --console=plain
```

### Signed Release APKs (both editions)
Keep the release keystore outside the repo (`0600`) and pass credentials strictly via environment variables or GitHub Actions Secrets:
```bash
./gradlew :app:assembleRelease \
  -PaurastreamReleaseCertSha256=<64-hex-sha256> --console=plain

./gradlew :app:assembleRelease \
  -PaurastreamEdition=public \
  -PaurastreamReleaseCertSha256=<64-hex-sha256> --console=plain
```

### APK Verification
```bash
apksigner verify --verbose --print-certs <apk>
aapt2 dump badging <apk> | head -n 1
sha256sum <apk>
```
Confirm `Verifies`, `Verified using v2 scheme: true`, matching `versionCode`/`versionName`, matching package name, and `0` `DebugAppCheckProvider` DEX entries.

### Firestore Rules Testing (Local Emulator)
Ensure Java 21+ and Firebase CLI are installed, then run the emulator against `firebase.json` (`127.0.0.1:8085`) and execute `node --test firestore.test.js` (see `docs/firestore-schema.md`).

### Release Distribution
Pushing to `main` triggers `.github/workflows/release.yml`, which:
1. Validates raw `GOOGLE_SERVICES_JSON` (both packages, Web OAuth client, SHA-1 match, non-printing live API key check).
2. Builds and signs strictly the two APKs.
3. Publishes the two APKs + `SHA256SUMS.txt` to GitHub Releases.
4. Uploads the Public APK (`aurastream.apk`) and `release.json` to Cloudflare R2 via the private Worker (`https://aurastream-release-ingest.aaateam2.workers.dev`) using `R2_UPLOAD_TOKEN`.

## 5. Known Technical Debt & Optional Future Improvements

- **Large monolithic files:** `AuraViewModel.kt` (3,978 lines), `VoiceSubtitleEngine.kt` (3,485), `ProfileScreen.kt` (3,344), `EpisodeAudioExtractor.kt` (3,326), `DownloadsScreen.kt` (2,921), `GeminiApiKeyPool.kt` (2,670), and `HomePlayerSheets.kt` (2,573). Gradual decomposition will speed incremental builds and improve readability.
- **Global cleartext HTTP:** `AndroidManifest.xml` and `network_security_config.xml` permit cleartext globally for dynamic CDN mirror compatibility, while locking Google, Firebase, Groq, GitHub, R2, and Pages domains strictly to HTTPS.
- **`REQUEST_INSTALL_PACKAGES`:** Required for direct GitHub/R2 in-app APK self-updates; would need adjustment if submitting to Google Play Store.
- **Optional external CC generation:** See `docs/external-whisper-cc-setup.md` for running open-source `faster-whisper` on a free Colab/Kaggle GPU or local PC to populate `/shared_subtitles` and `out_vtt/`.
