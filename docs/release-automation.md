# AuraStream release automation

The `Build and Release Android APK` workflow builds the personal release, personal debug, and public ads APKs, publishes all artifacts to the GitHub release, and publishes `AuraStream_public_latest.apk` to the stable Cloudflare R2 object `aurastream-app-files/aurastream.apk`.

The website already downloads that stable R2 URL, so future public APK releases do not require editing or redeploying the website.

## One-time repository secrets

The repository stores these values as encrypted GitHub Actions secrets:

- `CLOUDFLARE_API_KEY`
- `CLOUDFLARE_EMAIL`
- `CLOUDFLARE_ACCOUNT_ID`

The workflow uses them only during the R2 upload step. A scoped Cloudflare API token is preferable to a global API key; rotate the current key and replace the repository secret with a scoped token when available. After the secrets are present, pushing a version bump to `main` or running the release workflow manually will build all APKs, publish the GitHub release, and replace the stable public download object automatically.
