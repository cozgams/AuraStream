# AuraStream GitHub Push & Release Checklist (v0.1.305)

This App Created by AAA. All rights reserved.

## Release Metadata
- Tag: `v0.1.305`
- Version Name: `0.1.305`
- Version Code: `405`
- Release Signing Certificate SHA-256: `8de316d077b49a84927aa29fdef563ade7064bcef4fb55d099f20644d236689f`

## Pre-Push Verification
1. Verify unit tests pass for both editions:
   - `./gradlew :app:testDebugUnitTest --no-daemon`
   - `./gradlew :app:testDebugUnitTest -PaurastreamEdition=public --no-daemon`
2. Verify zero secrets, tokens, keystores, or credentials exist in tracked files or staged diffs.
3. Verify zero emojis exist in UI strings, release notes, or AAA/ storefront metadata.
4. Verify `AAA/SHA256SUMS.txt` and `docs/store-site/version.json` match the signed v0.1.305 release APKs:
   - `AuraStream_v0.1.305_personal_release.apk` (`22378321` bytes, `bb4be8750bf1a59fc590c0d0d7bcc44303d5b5beb9a32f4d5a6b7fb0b769161f`)
   - `AuraStream_v0.1.305_public_ads_release.apk` (`22378433` bytes, `fdbfc2215c9c847f0c39cbb33dfd4b56f2c64ac65a4fa444fe52d616a4a81ba3`)

## Release Steps
1. Commit changes to `main` and push `git push origin main`.
2. For app code releases, push tag `v0.1.305` (`git push origin v0.1.305`) so `.github/workflows/release.yml` builds and attaches signed dual-edition APKs.
3. Confirm release page is live at https://github.com/cozgams/AuraStream/releases/tag/v0.1.305 and storefront `release.json` serves `0.1.305`.
