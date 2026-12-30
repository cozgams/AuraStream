# AuraStream GitHub Push & Release Checklist (v0.1.318)

This App Created by AAA. All rights reserved.

## Release Metadata
- Tag: `v0.1.318`
- Version Name: `0.1.318`
- Version Code: `418`
- Release Signing Certificate SHA-256: `8de316d077b49a84927aa29fdef563ade7064bcef4fb55d099f20644d236689f`

## Pre-Push Verification
1. Verify unit tests pass for both editions:
   - `./gradlew :app:testDebugUnitTest --no-daemon`
   - `./gradlew :app:testDebugUnitTest -PaurastreamEdition=public --no-daemon`
2. Verify zero secrets, tokens, keystores, or credentials exist in tracked files or staged diffs.
3. Verify zero emojis exist in UI strings, release notes, or AAA/ storefront metadata.
4. Verify `AAA/SHA256SUMS.txt` and `docs/store-site/version.json` match the signed v0.1.318 release APKs:
   - `AuraStream_v0.1.318_personal_release.apk` (`22,251,697` bytes, `d67a0b03ba271db9808049fe7fe154caa67acaf00749f0f4d4f584d90aaf0ddb`)
   - `AuraStream_v0.1.318_public_ads_release.apk` (`22,267,077` bytes, `471531b00776312aafa0782dd253405b8c1c6971792a92bef71ddf189af7bb70`)

## Release Steps
1. Commit changes to `main` and push `git push origin main`.
2. For app code releases, push tag `v0.1.318` (`git push origin v0.1.318`) so `.github/workflows/release.yml` builds and attaches signed dual-edition APKs.
3. Confirm release page is live at https://github.com/cozgams/AuraStream/releases/tag/v0.1.318 and storefront `release.json` serves `0.1.318`.
