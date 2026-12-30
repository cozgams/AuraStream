# AuraStream GitHub Push & Release Checklist (v0.1.320)

This App Created by AAA. All rights reserved.

## Release Metadata
- Tag: `v0.1.320`
- Version Name: `0.1.320`
- Version Code: `420`
- Release Signing Certificate SHA-256: `8de316d077b49a84927aa29fdef563ade7064bcef4fb55d099f20644d236689f`

## Pre-Push Verification
1. Verify unit tests pass for both editions:
   - `./gradlew :app:testDebugUnitTest --no-daemon`
   - `./gradlew :app:testDebugUnitTest -PaurastreamEdition=public --no-daemon`
2. Verify zero secrets, tokens, keystores, or credentials exist in tracked files or staged diffs.
3. Verify zero emojis exist in UI strings, release notes, or AAA/ storefront metadata.
4. Verify `AAA/SHA256SUMS.txt` and `docs/store-site/version.json` match the signed v0.1.320 release APKs:
   - `AuraStream_v0.1.320_personal_release.apk` (`22,283,541` bytes, `3ee61efad3e40e921bfcec8ce21b3f70495d95f72b8d847187cae3ae2221d5ed`)
   - `AuraStream_v0.1.320_public_ads_release.apk` (`22,295,449` bytes, `382762a518e35f406ef160140685eec0e210685427edfe861d23238079138f07`)

## Release Steps
1. Commit changes to `main` and push `git push origin main`.
2. For app code releases, push tag `v0.1.320` (`git push origin v0.1.320`) so `.github/workflows/release.yml` builds and attaches signed dual-edition APKs.
3. Confirm release page is live at https://github.com/cozgams/AuraStream/releases/tag/v0.1.320 and storefront `release.json` serves `0.1.320`.
