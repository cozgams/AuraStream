# AuraStream release automation

The `Build and Release Android APK` workflow (`.github/workflows/release.yml`) builds and publishes strictly two APK files:

1. `AuraStream_v<VERSION>_personal_release.apk` (Personal Edition, `com.aurastream.app`, Ad-Free)
2. `AuraStream_v<VERSION>_public_ads_release.apk` (Public Edition, `com.aurastream.publicapp`, Adsterra)

Before publishing, the workflow verifies that `find artifacts -maxdepth 1 -type f -name '*.apk' | wc -l` is strictly `2`, generates `artifacts/SHA256SUMS.txt` and `artifacts/release.json`, publishes only the two APKs and `SHA256SUMS.txt` to the GitHub Release, and uploads both `artifacts/AuraStream_v<VERSION>_public_ads_release.apk` (`aurastream.apk`) and `artifacts/release.json` (`release.json`) through the private Cloudflare Worker (`https://aurastream-release-ingest.aaateam2.workers.dev`) to keep the stable public URLs up to date:

- `https://pub-38d9a5a2924d4214bcf24d910f94b765.r2.dev/aurastream.apk`
- `https://pub-38d9a5a2924d4214bcf24d910f94b765.r2.dev/release.json`

## Required repository secrets

See [`docs/github-secrets.md`](./github-secrets.md) for the permanent, secret-free specification of all 9 GitHub Actions secrets, Firebase project metadata, SHA-1 matching rules, and troubleshooting steps.

- Signing (`release.yml`): `AURASTREAM_KEYSTORE_BASE64`, `AURASTREAM_KEYSTORE_PASS`, `AURASTREAM_KEY_ALIAS`, `AURASTREAM_KEY_PASS`
- Firebase (`release.yml`, `ci.yml`): `GOOGLE_SERVICES_JSON` (raw JSON — `GOOGLE_SERVICES_JSON_BASE64` is deprecated)
- Cloudflare R2 Worker (`release.yml`): `R2_UPLOAD_TOKEN` (used for `POST /upload/apk` and `POST /upload/release-json`)
- External website automation (documented only, not wired into `release.yml`): `CLOUDFLARE_ACCOUNT_ID`, `CLOUDFLARE_API_KEY`, `CLOUDFLARE_EMAIL`

It uses GitHub's built-in `GITHUB_TOKEN` to publish the GitHub Release.

## Automated Firebase verification

Before building release APKs, `.github/workflows/release.yml` validates `GOOGLE_SERVICES_JSON` without printing any secret values:

- Confirms valid JSON and checks both `com.aurastream.app` and `com.aurastream.publicapp` are present.
- Verifies each app has an `api_key` entry and a Web OAuth client (`client_type == 3`).
- Compares the active signing certificate SHA-1 against `android_info.certificate_hash` (`client_type == 1`) and warns on mismatch.
- Performs a non-printing live HTTPS check against Identity Toolkit and fails fast on HTTP 400/403.
