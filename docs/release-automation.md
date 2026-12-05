# AuraStream release automation

The `Build and Release Android APK` workflow (`.github/workflows/release.yml`) builds and publishes strictly two APK files:

1. `AuraStream_v<VERSION>_personal_release.apk` (Personal Edition, `com.aurastream.app`, Ad-Free)
2. `AuraStream_v<VERSION>_public_ads_release.apk` (Public Edition, `com.aurastream.publicapp`, Adsterra)

Before publishing, the workflow verifies that `find artifacts -maxdepth 1 -type f -name '*.apk' | wc -l` is strictly `2`, generates `artifacts/SHA256SUMS.txt`, publishes only those three files to the GitHub Release, and uploads `artifacts/AuraStream_v<VERSION>_public_ads_release.apk` to the Cloudflare R2 object `aurastream-app-files/aurastream.apk` (`https://pub-38d9a5a2924d4214bcf24d910f94b765.r2.dev/aurastream.apk`).

## One-time repository secrets

The repository stores these values as encrypted GitHub Actions secrets:

- `CLOUDFLARE_API_KEY`
- `CLOUDFLARE_EMAIL`
- `CLOUDFLARE_ACCOUNT_ID`

The workflow uses them only during the Cloudflare R2 upload step, and uses GitHub's built-in `GITHUB_TOKEN` for publishing the GitHub Release.
