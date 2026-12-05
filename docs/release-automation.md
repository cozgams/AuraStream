# AuraStream release automation

The `Build and Release Android APK` workflow (`.github/workflows/release.yml`) builds and publishes strictly two APK files:

1. `AuraStream_v<VERSION>_personal_release.apk` (Personal Edition, `com.aurastream.app`, Ad-Free)
2. `AuraStream_v<VERSION>_public_ads_release.apk` (Public Edition, `com.aurastream.publicapp`, Adsterra)

Before publishing, the workflow verifies that `find artifacts -maxdepth 1 -type f -name '*.apk' | wc -l` is strictly `2`, generates `artifacts/SHA256SUMS.txt` and `artifacts/release.json`, publishes only the two APKs and `SHA256SUMS.txt` to the GitHub Release, and uploads both `artifacts/AuraStream_v<VERSION>_public_ads_release.apk` (`aurastream.apk`) and `artifacts/release.json` (`release.json`) through the private Cloudflare Worker (`https://aurastream-release-ingest.aaateam2.workers.dev`) to keep the stable public URLs up to date:

- `https://pub-38d9a5a2924d4214bcf24d910f94b765.r2.dev/aurastream.apk`
- `https://pub-38d9a5a2924d4214bcf24d910f94b765.r2.dev/release.json`

## Required repository secret

The workflow authenticates to the private Cloudflare Worker endpoints (`POST /upload/apk` and `POST /upload/release-json`) using this encrypted GitHub Actions secret:

- `R2_UPLOAD_TOKEN`

It uses GitHub's built-in `GITHUB_TOKEN` to publish the GitHub Release.
