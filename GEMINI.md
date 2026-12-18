# Agent Rules & Instructions for AuraStream

## 1. MANDATORY GitHub APK Release & Cloudflare R2 Rule
Whenever ANY UI improvements, new features, bug fixes, or design adjustments are made to the app:
1. **Version Bump**:
   - Bump `versionCode` (+1) and `versionName` in `app/build.gradle.kts`.
2. **Build and Test Verification**:
   - Verify applet compilation (`compile_applet`) and unit tests (`gradle :app:testDebugUnitTest` and `gradle :app:testDebugUnitTest -PaurastreamEdition=public`).
3. **Strictly Two Release APKs Only**:
   - Build and publish **EXACTLY TWO** APK files only:
     1. Normal personal release (Ad-Free, `com.aurastream.app`):
        `AuraStream_v<VERSION>_personal_release.apk`
     2. Public ads release (Adsterra, `com.aurastream.publicapp`):
        `AuraStream_v<VERSION>_public_ads_release.apk`
   - Do **NOT** build or publish:
     - Debug APK
     - `AuraStream_latest.apk`
     - `AuraStream_public_latest.apk`
     - `AuraStream_v<VERSION>.apk`
     - `AuraStream_v<VERSION>_release.apk`
     - Any duplicate APK aliases
4. **GitHub Release & Cloudflare R2 Upload (`.github/workflows/release.yml`)**:
   - Publish only these three files to the GitHub Release:
     - `AuraStream_v<VERSION>_personal_release.apk`
     - `AuraStream_v<VERSION>_public_ads_release.apk`
     - `SHA256SUMS.txt`
   - Upload `artifacts/AuraStream_v<VERSION>_public_ads_release.apk` (via `POST /upload/apk`) and `artifacts/release.json` (via `POST /upload/release-json`) through the private Cloudflare Worker (`https://aurastream-release-ingest.aaateam2.workers.dev`) using ONLY the encrypted GitHub repository secret `R2_UPLOAD_TOKEN`. Do NOT use direct Cloudflare R2 REST API URLs.
   - Keep the stable public download and metadata URLs unchanged: `https://pub-38d9a5a2924d4214bcf24d910f94b765.r2.dev/aurastream.apk` and `https://pub-38d9a5a2924d4214bcf24d910f94b765.r2.dev/release.json`.
5. **Surface Release Link**:
   - Always present the clickable GitHub Release link (`https://github.com/cozgams/AuraStream/releases/tag/v<version>`) in the final response to the user so they can immediately download the APK on their device.

## 2. Branding & Zero-Emoji Policy
- AuraStream is handcrafted by AAA.
- Strictly ZERO emojis in any UI strings, system notifications, or UI components.
- In about/profile/license headers, keep "This App Created by AAA. All rights reserved."

## 3. Platform Scoping
- Android APK releases are the primary distribution format.
- Test and verify locally on Android container (`127.0.0.1:5555`).

## 4. Mandatory Public Repo & Secret Hygiene Rule
- `cozgams/AuraStream` is a PUBLIC repository. Never commit, hardcode, print, or expose any secrets anywhere in source code, scripts, workflows, docs, tests, or git history.
- Forbidden in the repository and git history: GitHub tokens (`ghp_`, `github_pat_`), API keys (`AIza`, `AQ.`, `sk-`, `gsk_`), Cloudflare credentials, Android signing keystores (`*.keystore`, `*.jks`, `*.p12`, `*.pem`), keystore/signing passwords (`--ks-pass pass:...`), `google-services.json`, `.env` files, private certificates, or personal credentials.
- Keep signing keystores exclusively outside the repository (e.g. `/data/home/Project/A/.signing/release.keystore` with `0600` permissions) and inject signing credentials only via environment variables (`AURASTREAM_KEYSTORE`, `AURASTREAM_KEYSTORE_PASS`, `AURASTREAM_KEY_ALIAS`) or GitHub Actions Secrets (`${{ secrets.* }}`).
- Before ANY commit, tag push, or release, scan tracked files and git history to verify zero leaked tokens, keys, or signing passwords exist.

## 5. MANDATORY AAA Folder APK & ZIP Bundle Rule
Whenever ANY code, UI, feature, or bug-fix change is completed for the AuraStream Android app:
1. Bump `versionCode` (+1) and `versionName` (next patch version) in `app/build.gradle.kts` so every build produces a fresh, clearly identifiable versioned artifact.
2. Verify applet compilation (`compile_applet`) and unit tests (`gradle :app:testDebugUnitTest`).
3. Build the two signed release APKs (`AuraStream_v<versionName>_personal_release.apk` and `AuraStream_v<versionName>_public_ads_release.apk`).
4. Generate `AAA/SHA256SUMS.txt` and `AAA/README.txt` (including exact comma-formatted APK byte sizes, `"This App Created by AAA. All rights reserved."`, and zero emojis).
5. Bundle `AuraStream_v<versionName>_personal_release.apk`, `AuraStream_v<versionName>_public_ads_release.apk`, `SHA256SUMS.txt`, and `README.txt` into `AAA/AuraStream_v<versionName>_release.zip`, remove stale previous-version ZIP files from `AAA/`, verify archive integrity (`unzip -t AAA/AuraStream_v<versionName>_release.zip`), and explicitly mention the updated `AAA/AuraStream_v<versionName>_release.zip` bundle in the final response.

## 6. MANDATORY Minimalist Video Player Policy
- Keep the video player overlay strictly clean, minimal, and professional (TikTok / YouTube Shorts / DramaBox style).
- NEVER add cluttered inline setting pills (`1 EP`, speed `1.25x`, `Fill/Fit`, `CC`, quality `Auto/1080p`, `Next Ep`), redundant top episode/refresh/clean-view capsules, or multi-button center transport clusters (`Prev`, `-10s`, `+10s`, `Next`) onto the video canvas.
- Keep the player canvas strictly limited to: single clean top row (typographic feed tabs or back + title on context feed, with the subtle Clean View & Lock icon alongside the Mute icon on the top-right), single centered Play icon when paused, clean borderless right-side action icons (Fav, Comment, Save, More), clean bottom-left creator/title + single Episodes bar, and an ultra-slim hairline scrubber that reveals timecodes only while paused or scrubbing.
- Keep all secondary playback controls (Speed, Quality, Aspect Fill/Fit, 1-EP Mode, merged Clean View & Lock, Skip Intro, Sleep Timer, CDN Mirror) inside the `More` bottom sheet, and do not include non-existent CC/Subtitle or Audio Sync controls.

## 7. MANDATORY Smart Picture-in-Picture (PiP) Minimize Policy
- Keep `android:supportsPictureInPicture="true"` enabled on `MainActivity` so pressing Home or switching apps automatically transitions active drama playback and active 30s/10s Adsterra & Monetag ad breaks into a floating Picture-in-Picture window.
- Inside PiP mode, keep the 30s/10s ad countdown ticking while the window is visibly floating on screen and automatically resume the next episode once the ad break reaches `0s`.

## 8. MANDATORY Full Player Features in Clean View Policy
- Clean View mode must ONLY hide visual UI clutter — NEVER disable interactive player features or gestures.
- Keep vertical feed swipe, pull-to-refresh, single-tap play/pause, hold for 2x speed, double-tap +/-10s seek, left/right edge brightness and volume drag gestures, two-finger pinch-to-zoom screen fit, and hairline timeline scrubbing fully working in Clean View mode.

## 9. MANDATORY GitHub Actions Secrets & Permanent Signing Policy
- Legacy secrets from old setups (`ANDROID_KEY_BASE64`, `ANDROID_KEYSTORE_PASSWORD`, `ANDROID_KEY_ALIAS`, `ANDROID_KEY_PASSWORD`, `GOOGLE_SERVICES_JSON_BASE64`) are DEPRECATED — NEVER wire or fall back to them in GitHub workflows.
- Always KEEP and use the exact 9 active GitHub Actions Secrets (documented in `docs/github-secrets.md`):
  - Signing (`release.yml`): `AURASTREAM_KEYSTORE_BASE64`, `AURASTREAM_KEYSTORE_PASS`, `AURASTREAM_KEY_ALIAS`, `AURASTREAM_KEY_PASS`
  - Firebase (`release.yml`, `ci.yml`): `GOOGLE_SERVICES_JSON` (raw JSON)
  - Cloudflare R2 Worker (`release.yml`): `R2_UPLOAD_TOKEN`
  - Website automation (documented only; NOT wired into `release.yml`): `CLOUDFLARE_ACCOUNT_ID`, `CLOUDFLARE_API_KEY`, `CLOUDFLARE_EMAIL`
- Never expect AI Studio GitHub Sync to push `debug.keystore.base64` or `app/google-services.json`; GitHub Actions must inject both from the active secrets above, verify SHA-1/OAuth/live Firebase key health without printing secrets, and pass the permanent keystore's SHA-256 via `-PaurastreamReleaseCertSha256`.
