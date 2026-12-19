# Mandatory GitHub APK Release & Signing Rule

This App Created by AAA. All rights reserved.

Whenever ANY app code, UI, feature, or bug-fix change is made to AuraStream:
1. **Version Bump**: Increment `versionCode` (+1) and `versionName` in `app/build.gradle.kts`.
2. **Verify Build & Tests**: Verify compilation (`compile_applet`) and both unit test suites:
   - `./gradlew :app:testDebugUnitTest` (Personal Edition)
   - `./gradlew :app:testDebugUnitTest -PaurastreamEdition=public` (Public Ads Edition)
3. **Strictly Two Release APKs Only**:
   - `AuraStream_v<VERSION>_personal_release.apk` (`com.aurastream.app`, Ad-Free)
   - `AuraStream_v<VERSION>_public_ads_release.apk` (`com.aurastream.publicapp`, Adsterra)
   - Never publish debug APKs or duplicate alias filenames.
4. **GitHub Release & Cloudflare R2 (`.github/workflows/release.yml`)**:
   - Publish only the two release APKs and `SHA256SUMS.txt` to the GitHub Release.
   - Upload `AuraStream_v<VERSION>_public_ads_release.apk` (`POST /upload/apk`) and `release.json` (`POST /upload/release-json`) through `https://aurastream-release-ingest.aaateam2.workers.dev` using `R2_UPLOAD_TOKEN`.
   - Surface the clickable link: `https://github.com/cozgams/AuraStream/releases/tag/v<VERSION>`.

# Permanent GitHub Actions Secrets Reminder (Exact 9)

See `docs/github-secrets.md` for full details and troubleshooting.

- Signing (`release.yml`):
  - `AURASTREAM_KEYSTORE_BASE64` (permanent Android release keystore, base64-encoded)
  - `AURASTREAM_KEYSTORE_PASS`
  - `AURASTREAM_KEY_ALIAS`
  - `AURASTREAM_KEY_PASS`
- Firebase (`release.yml`, `ci.yml`):
  - `GOOGLE_SERVICES_JSON` (raw JSON content, NOT base64)
- Cloudflare R2 Worker (`release.yml`):
  - `R2_UPLOAD_TOKEN`
- External Website Automation (documented only, NOT wired into `release.yml`):
  - `CLOUDFLARE_ACCOUNT_ID`
  - `CLOUDFLARE_API_KEY`
  - `CLOUDFLARE_EMAIL`

Deprecated secrets (do NOT add or reference):
- `GOOGLE_SERVICES_JSON_BASE64`
- `ANDROID_KEY_BASE64`, `ANDROID_KEYSTORE_PASSWORD`, `ANDROID_KEY_ALIAS`, `ANDROID_KEY_PASSWORD`

Keystore and Firebase Alignment Rule:
- Project `debug.keystore` / `debug.keystore.base64` public fingerprints match `app/google-services.json` (`gen-lang-client-0344533483`):
  - SHA-1: `DB:D4:D8:DC:C5:94:0A:95:71:1D:D1:F6:DB:FD:B0:C3:E1:7D:25:3D`
  - SHA-256: `8B:70:CA:41:0A:14:AE:4F:39:42:AC:59:F0:10:BE:7D:80:C8:B2:51:5D:24:E9:48:77:D9:E1:E7:71:CA:A0:A1`
- If `AURASTREAM_KEYSTORE_BASE64` uses a different custom keystore, its public SHA-1 and SHA-256 MUST also be added to BOTH `com.aurastream.app` and `com.aurastream.publicapp` in Firebase Console, and `GOOGLE_SERVICES_JSON` must be refreshed with the updated raw JSON.

# Mandatory Public Repo & Secret Hygiene Rule

Never commit, hardcode, or print GitHub tokens, API keys, raw keystore contents, keystore passwords, `google-services.json`, or `.env` files in tracked files, logs, or chat.

# Mandatory AAA Folder APK & ZIP Bundle Rule

Whenever ANY app code, UI, feature, or bug-fix change is completed:
1. Build both signed release APKs (`AuraStream_v<VERSION>_personal_release.apk` and `AuraStream_v<VERSION>_public_ads_release.apk`).
2. Generate `AAA/SHA256SUMS.txt` and `AAA/README.txt` (exact comma-formatted byte sizes, `"This App Created by AAA. All rights reserved."`, zero emojis).
3. Bundle those two APKs, `SHA256SUMS.txt`, and `README.txt` into `AAA/AuraStream_v<VERSION>_release.zip`, remove stale previous-version ZIPs, and verify with `unzip -t`.
