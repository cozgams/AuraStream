# Mandatory GitHub APK Release Rule

Whenever updates, improvements, bug fixes, or UI changes are made to AuraStream:
1. Bump version: `node scripts/set-version.mjs <new_version>`
2. Test and verify: `pnpm tsc --noEmit && pnpm tsc --project tsconfig.tests.json && pnpm test`
3. Commit and Tag: `git tag v<version>` and push `git push origin main --tags`
4. Publish GitHub Release with downloadable APK assets attached
5. Surface the clickable GitHub Release URL (`https://github.com/cozgams/AuraStream/releases/tag/v<version>`) to the user.

# Mandatory Public Repo & Secret Hygiene Rule

Never commit or push GitHub tokens, API keys, Android signing keystores (`*.keystore`/`*.jks`), keystore passwords, or `.env` files into tracked files or git history. Always keep signing keystores outside the repository and pass credentials via environment variables or GitHub Actions Secrets.

# Mandatory AAA Folder APK & ZIP Bundle Rule

Whenever ANY code, UI, feature, or bug-fix change is completed for the AuraStream Android app:
1. Run `gradle :app:testDebugUnitTest` and verify compilation.
2. Build the signed release APK (`gradle :app:assembleRelease`) and name it `AuraStream_v<versionName>_release.apk` matching `versionName` in `app/build.gradle.kts`.
3. Generate `SHA256SUMS.txt` and `README.txt` (exact byte count, `"This App Created by AAA. All rights reserved."`, zero emojis).
4. Package `AuraStream_v<versionName>_release.apk`, `SHA256SUMS.txt`, and `README.txt` into `AAA/AuraStream_v<versionName>_release.zip`, update `AAA/SHA256SUMS.txt` and `AAA/README.txt`, and verify with `unzip -t`.
