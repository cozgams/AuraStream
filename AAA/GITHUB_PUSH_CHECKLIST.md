# AuraStream GitHub Push & Release Checklist (v0.1.319)

This App Created by AAA. All rights reserved.

## Release Metadata
- Tag: `v0.1.319`
- Version Name: `0.1.319`
- Version Code: `419`
- Release Signing Certificate SHA-256: `8de316d077b49a84927aa29fdef563ade7064bcef4fb55d099f20644d236689f`

## Pre-Push Verification
1. Verify unit tests pass for both editions:
   - `./gradlew :app:testDebugUnitTest --no-daemon`
   - `./gradlew :app:testDebugUnitTest -PaurastreamEdition=public --no-daemon`
2. Verify zero secrets, tokens, keystores, or credentials exist in tracked files or staged diffs.
3. Verify zero emojis exist in UI strings, release notes, or AAA/ storefront metadata.
4. Verify `AAA/SHA256SUMS.txt` and `docs/store-site/version.json` match the signed v0.1.319 release APKs:
   - `AuraStream_v0.1.319_personal_release.apk` (`22,270,309` bytes, `6df85ac2f29ecbb9b67ce69859b84c2ed44337ba777b009a9b4f8097122f176f`)
   - `AuraStream_v0.1.319_public_ads_release.apk` (`22,288,957` bytes, `14f7d6258a8bcce40adbd743f00ce7b9ad839a58e46e5511b1da2d557f11b8bf`)

## Release Steps
1. Commit changes to `main` and push `git push origin main`.
2. For app code releases, push tag `v0.1.319` (`git push origin v0.1.319`) so `.github/workflows/release.yml` builds and attaches signed dual-edition APKs.
3. Confirm release page is live at https://github.com/cozgams/AuraStream/releases/tag/v0.1.319 and storefront `release.json` serves `0.1.319`.
