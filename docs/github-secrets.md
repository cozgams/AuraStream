# AuraStream GitHub Secrets & Firebase Reference

This is the permanent, secret-free reference for `cozgams/AuraStream` GitHub Actions secrets, signing certificates, and Firebase configuration.

This App Created by AAA. All rights reserved.

## Security Policy

- `cozgams/AuraStream` is a PUBLIC repository.
- NEVER commit, hardcode, paste, or print secret values in source code, workflows, docs, logs, or git history.
- Forbidden in the repository: API keys (`AIza`, `AQ.`, `sk-`, `gsk_`), tokens (`ghp_`, `github_pat_`), Cloudflare credentials, keystores (`*.keystore`, `*.jks`, `*.p12`, `*.pem`), signing passwords, `google-services.json`, and `.env` files.

## Active GitHub Repository Secrets (Exact 9)

| Secret Name | Category | Used In | Format & Notes |
| --- | --- | --- | --- |
| `AURASTREAM_KEYSTORE_BASE64` | Signing | `release.yml`, `ci.yml` | Base64-encoded permanent Android release keystore (single line or wrapped; workflow strips whitespace). |
| `AURASTREAM_KEYSTORE_PASS` | Signing | `release.yml`, `ci.yml` | Password for the keystore file above. |
| `AURASTREAM_KEY_ALIAS` | Signing | `release.yml`, `ci.yml` | Alias of the release signing key inside the keystore. |
| `AURASTREAM_KEY_PASS` | Signing | `release.yml`, `ci.yml` | Key password for the alias (falls back to `AURASTREAM_KEYSTORE_PASS` if empty). |
| `GOOGLE_SERVICES_JSON` | Firebase | `release.yml`, `ci.yml` | Raw JSON contents of `app/google-services.json` (NOT base64). Must include both Android package names. |
| `R2_UPLOAD_TOKEN` | Release Storage | `release.yml` | Bearer token for `https://aurastream-release-ingest.aaateam2.workers.dev` (`POST /upload/apk`, `POST /upload/release-json`). |
| `CLOUDFLARE_ACCOUNT_ID` | Website (External) | External only | Reserved for website automation; intentionally NOT wired into `release.yml`. |
| `CLOUDFLARE_API_KEY` | Website (External) | External only | Reserved for website automation; intentionally NOT wired into `release.yml`. |
| `CLOUDFLARE_EMAIL` | Website (External) | External only | Reserved for website automation; intentionally NOT wired into `release.yml`. |

Note: `GITHUB_TOKEN` is automatically provided by GitHub Actions and does not need to be added manually.

## Deprecated Secrets (Do Not Add or Reference)

Never wire or fall back to these legacy secret names in any workflow:

- `GOOGLE_SERVICES_JSON_BASE64` (replaced by raw `GOOGLE_SERVICES_JSON`)
- `ANDROID_KEY_BASE64`
- `ANDROID_KEYSTORE_PASSWORD`
- `ANDROID_KEY_ALIAS`
- `ANDROID_KEY_PASSWORD`

## Non-Secret Firebase & Signing Metadata

- GitHub Repository: `cozgams/AuraStream`
- Firebase Project ID: `gen-lang-client-0344533483`
- Firebase Project Number: `123380103176`
- Storage Bucket: `gen-lang-client-0344533483.firebasestorage.app`
- Personal Edition (Ad-Free):
  - Package name: `com.aurastream.app`
  - Firebase App ID: `1:123380103176:android:439effda67016db90cb9bd`
- Public Ads Edition (Adsterra):
  - Package name: `com.aurastream.publicapp`
  - Firebase App ID: `1:123380103176:android:fdbcbbd53d8e60810cb9bd`
- Permanent custom release keystore (active in `AURASTREAM_KEYSTORE_BASE64`, stored outside the repo with `0600` permissions):
  - SHA-1: `4F:F9:C3:E8:8E:B9:04:3A:AD:52:8D:DE:D9:C5:15:E6:D0:9F:5B:79`
  - SHA-1 (hex): `4ff9c3e88eb9043aad528dded9c515e6d09f5b79`
  - SHA-256: `8D:E3:16:D0:77:B4:9A:84:92:7A:A2:9F:DE:F5:63:AD:E7:06:4B:CE:F4:FB:55:D0:99:F2:06:44:D2:36:68:9F`
- Legacy project `debug.keystore` (`androiddebugkey`) public certificate fingerprints (also registered in Firebase):
  - SHA-1: `DB:D4:D8:DC:C5:94:0A:95:71:1D:D1:F6:DB:FD:B0:C3:E1:7D:25:3D`
  - SHA-1 (hex): `dbd4d8dcc5940a95711dd1f6dbfdb0c3e17d253d`
  - SHA-256: `8B:70:CA:41:0A:14:AE:4F:39:42:AC:59:F0:10:BE:7D:80:C8:B2:51:5D:24:E9:48:77:D9:E1:E7:71:CA:A0:A1`

If you release with a custom permanent keystore in `AURASTREAM_KEYSTORE_BASE64`, its SHA-1 and SHA-256 fingerprints will differ from the project `debug.keystore` above and MUST also be registered in Firebase Console for both Android apps.

## `AURASTREAM_KEYSTORE_BASE64` Alignment Options

Always remember there are only two valid configurations for `AURASTREAM_KEYSTORE_BASE64`:

1. **Option A — Instant Firebase Match (Project Keystore)**
   - Set `AURASTREAM_KEYSTORE_BASE64` to the exact contents of the repository's existing `debug.keystore.base64` file (do NOT print it in logs or chat).
   - Both `com.aurastream.app` and `com.aurastream.publicapp` in Firebase project `gen-lang-client-0344533483` already match this keystore's SHA-1 (`DB:D4:D8:DC:C5:94:0A:95:71:1D:D1:F6:DB:FD:B0:C3:E1:7D:25:3D`) and SHA-256 (`8B:70:CA:41:0A:14:AE:4F:39:42:AC:59:F0:10:BE:7D:80:C8:B2:51:5D:24:E9:48:77:D9:E1:E7:71:CA:A0:A1`).
   - `.github/workflows/release.yml` automatically detects and unlocks this keystore with the default project alias (`androiddebugkey`) if custom passwords do not apply, and sets `AURASTREAM_KEYSTORE_PASS` / `AURASTREAM_KEY_ALIAS` / `AURASTREAM_KEY_PASS` accordingly.
   - Note: Only switch to Option A if users can reinstall or already have APKs signed with the project keystore (Android blocks in-place updates between different signing certificates).

2. **Option B — Custom Permanent Release Keystore**
   - Keep your custom `.keystore` (stored outside the repo with `0600` permissions) base64-encoded in `AURASTREAM_KEYSTORE_BASE64`, with matching `AURASTREAM_KEYSTORE_PASS`, `AURASTREAM_KEY_ALIAS`, and `AURASTREAM_KEY_PASS`.
   - Register that custom keystore's public SHA-1 and SHA-256 on BOTH `com.aurastream.app` and `com.aurastream.publicapp` in Firebase Console (`gen-lang-client-0344533483`).
   - Re-download `google-services.json` and update `GOOGLE_SERVICES_JSON` (raw JSON) in GitHub Secrets.
   - Note: `.github/workflows/release.yml` passes `-PaurastreamReleaseCertSha256` automatically in custom mode.

## Why Firebase Breaks Even When App Version Matches

Most recurring Firebase/Auth failures happen because of one of these mismatches:

1. **Signing SHA-1 missing in Firebase Console**: The APK version matches, but the APK was signed with a different keystore whose SHA-1 is not registered on both `com.aurastream.app` and `com.aurastream.publicapp` in Firebase Console. Google Sign-In fails (commonly Developer Error 10) and App Check rejects requests.
2. **Stale `GOOGLE_SERVICES_JSON` secret**: After adding a SHA-1 fingerprint or enabling Google Sign-In, the updated `google-services.json` was not re-downloaded from Firebase Console and pasted into the `GOOGLE_SERVICES_JSON` GitHub secret.
3. **Google Cloud API key restriction mismatch**: The Firebase Android API key in `google-services.json` is restricted by Android package/SHA-1 or missing the Identity Toolkit / Firebase Installations / Vertex AI in Firebase APIs, causing HTTP 400 or 403 (`API_KEY_INVALID` / `API_KEY_SERVICE_BLOCKED`).
4. **Missing Web OAuth client (`client_type: 3`)**: Credential Manager Google Sign-In requires a Web OAuth client ID entry in `oauth_client` for each Android app.

## Automated Workflow Checks

- `.github/workflows/release.yml`:
  - Injects raw `GOOGLE_SERVICES_JSON` (strips optional UTF-8 BOM and surrounding whitespace) with `chmod 600` and cleans it up in `if: always()`.
  - Verifies valid JSON, checks `project_info.project_id` (warns if different from `gen-lang-client-0344533483`), requires both `com.aurastream.app` and `com.aurastream.publicapp`, requires `api_key[0].current_key` length >= 30, and requires a Web OAuth client (`client_type == 3`).
  - Compares the active signing certificate SHA-1 (`steps.signing.outputs.cert_sha1`) against each app's registered `android_info.certificate_hash` (`client_type == 1`) and emits a GitHub Actions warning on mismatch.
  - Performs a non-printing live HTTPS check against `https://identitytoolkit.googleapis.com/v1/projects?key=...` and fails fast on HTTP 400/403 so broken Firebase keys never ship in a release APK. Never prints the key, full URL, or secret payload.
  - Passes the custom release certificate SHA-256 via `-PaurastreamReleaseCertSha256` when signing in custom mode.
- `.github/workflows/ci.yml`:
  - Injects raw `GOOGLE_SERVICES_JSON` (or uses an existing workspace copy if present), validates JSON, both package names, API key length >= 30, and Web OAuth client (`client_type == 3`), then cleans up the injected file in `if: always()`.

## Safe Secret Rotation Checklist

1. **Rotating `GOOGLE_SERVICES_JSON`**:
   - In Firebase Console (`gen-lang-client-0344533483`) -> Project Settings -> Your apps, verify BOTH `com.aurastream.app` and `com.aurastream.publicapp` include the SHA-1 and SHA-256 of every keystore used for builds (both project keystore and custom release keystore).
   - Confirm Google Sign-In is enabled under Authentication -> Sign-in method so `client_type: 3` Web OAuth clients exist.
   - Download the latest `google-services.json` and paste its raw JSON into GitHub -> Settings -> Secrets and variables -> Actions -> `GOOGLE_SERVICES_JSON`.
   - Do not commit `google-services.json` to the repo and do not base64-encode it.
2. **Rotating the Release Keystore**:
   - Store the `.keystore` file strictly outside the repo with `0600` permissions.
   - Base64-encode it locally and update `AURASTREAM_KEYSTORE_BASE64`, `AURASTREAM_KEYSTORE_PASS`, `AURASTREAM_KEY_ALIAS`, and `AURASTREAM_KEY_PASS`.
   - Register the new keystore's SHA-1 and SHA-256 in Firebase Console for both packages, then refresh `GOOGLE_SERVICES_JSON`.
   - Check Google Cloud Console -> APIs & Services -> Credentials for any Android app SHA-1 restrictions on the Firebase API key.
3. **Rotating `R2_UPLOAD_TOKEN`**:
   - Rotate the token on the Cloudflare Worker (`aurastream-release-ingest.aaateam2.workers.dev`) and update `R2_UPLOAD_TOKEN` in GitHub Secrets.
4. **Verifying After Rotation**:
   - Trigger `Build and Release Android APK` via `workflow_dispatch` and verify the `Prepare Firebase google-services.json` log prints:
     - `Verified SHA-1 match` for both packages (no SHA-1 mismatch warning)
     - `Verified live Firebase API key check ... HTTP 200` for both packages
     - Zero secret values printed anywhere in logs.

## Public Distribution Endpoints

- APK Mirror: `https://pub-38d9a5a2924d4214bcf24d910f94b765.r2.dev/aurastream.apk`
- Release Metadata: `https://pub-38d9a5a2924d4214bcf24d910f94b765.r2.dev/release.json`
- Cloudflare Worker Ingest: `https://aurastream-release-ingest.aaateam2.workers.dev`
