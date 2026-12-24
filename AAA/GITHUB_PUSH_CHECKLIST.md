# AuraStream v0.1.281 GitHub Push & Antigravity Handoff Checklist

This App Created by AAA. All rights reserved.

## 1. Current Verified Build Status (v0.1.281 / versionCode 381)

- `app/build.gradle.kts`: `versionCode = 381`, `versionName = "0.1.281"`
- `README.md`: `# AuraStream — v0.1.281`
- `docs/store-site/version.json`: updated to `v0.1.281`
- `docs/release-notes/v0.1.281.md`: added
- Unit & Compose UI tests: `387/387` passed (0 failures, 0 errors, 0 skipped) on both Personal and Public editions
- `AAA/` release artifacts verified on disk:
  - `AuraStream_v0.1.281_personal_release.apk` (`com.aurastream.app`, Ad-Free) — 9,720,956 bytes
  - `AuraStream_v0.1.281_public_ads_release.apk` (`com.aurastream.publicapp`, Ads Enabled) — 9,720,900 bytes
  - `AuraStream_v0.1.281_release.zip` — bundled and verified with `unzip -t`
  - `SHA256SUMS.txt` and `README.txt`
- APK verification passed on both editions:
  - APK Signature Scheme v2: `true`
  - Signing cert SHA-256: `8b70ca410a14ae4f3942ac59f010be7d80c8b2515d24e94877d9e1e771caa0a1`
  - `DebugAppCheckProvider` DEX hits: `0`

## 2. Key Improvements Shipped in v0.1.281

- Enabled real zero-API-key, zero-Firebase-quota batched online English translation in `HybridDramaTranslator` (with multi-provider fallback, cooldowns, multi-paragraph preservation, and persistent caching), fixing raw Pinyin drama titles and `"Chinese Article #XXXX"` / `"Translation unavailable offline"` Community posts.
- Added `rawTitle`, `rawDescription`, `rawDesc`, and `rawContent` on `VideoCard`, `Detail`, and `PostItem` plus collision-free `delta.rawToTranslated` patching in `AuraViewModelSearchAndSocial.kt` and `MainActivity.kt` early translator initialization.
- Expanded `DramaTranslator` glossary and aliases (`Elopement`, `Short Story`, `Father & Daughter`, `Brother & Sister`, `Sister & Brother`, `Teacher & Student`, `Taboo Family`, `Younger Partner`, `Older Partner`, `Crime`, `J-Drama`, `Widow`, `Grocery Store`, `College Student`, `Girlfriend`, `Heroine`).
- Added live translating indicators, 48dp `Retry Translation` button, and resolved tag navigation (`resolveTagItem`) to Community cards and threads.
- Fixed Light Mode `accentSoft.copy(alpha = 0.55f..0.75f)` contrast bug across `CategoryAndDiscoverScreen.kt`, `SearchAndRankScreen.kt`, `CommonUi.kt`, `DownloadsScreen.kt`, and `ProfileScreen.kt`.
- Removed `AAA/*.zip` from `.gitignore` so the versioned release ZIP bundle is visible in the `AAA/` folder in File Explorer.
- Added regression unit test `v01281_onlineTranslationParsersCollisionFreePostPatchingAndTagGlossary` (`387/387` tests passing on both editions).

## 3. Exact 9 Active GitHub Repository Secrets

Verify under GitHub -> Settings -> Secrets and variables -> Actions (see `docs/github-secrets.md`):

- Signing (`release.yml`): `AURASTREAM_KEYSTORE_BASE64`, `AURASTREAM_KEYSTORE_PASS`, `AURASTREAM_KEY_ALIAS`, `AURASTREAM_KEY_PASS`
- Firebase (`release.yml`, `ci.yml`): `GOOGLE_SERVICES_JSON` (raw JSON, NOT base64)
- Cloudflare R2 Worker (`release.yml`): `R2_UPLOAD_TOKEN`
- External website automation (NOT wired into `release.yml`): `CLOUDFLARE_ACCOUNT_ID`, `CLOUDFLARE_API_KEY`, `CLOUDFLARE_EMAIL`

Do NOT add deprecated secrets (`GOOGLE_SERVICES_JSON_BASE64`, `ANDROID_KEY_BASE64`, `ANDROID_KEYSTORE_PASSWORD`, `ANDROID_KEY_ALIAS`, `ANDROID_KEY_PASSWORD`).

## 4. Note on GitHub `AAA/` Folder vs GitHub Releases

- `.gitignore` excludes loose `*.apk` files while keeping `AAA/AuraStream_v0.1.281_release.zip`, `AAA/README.txt`, `AAA/SHA256SUMS.txt`, and `AAA/GITHUB_PUSH_CHECKLIST.md` visible in the `AAA/` folder.
- Pushing code changes to `main` automatically runs `.github/workflows/release.yml`, which builds, signs, and publishes both `v0.1.281` APKs + `SHA256SUMS.txt` to GitHub Releases (`https://github.com/cozgams/AuraStream/releases/tag/v0.1.281`) and uploads the Public APK + `release.json` to Cloudflare R2.
