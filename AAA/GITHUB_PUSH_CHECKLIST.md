# AuraStream GitHub Push & Release Checklist (v0.1.316)

This App Created by AAA. All rights reserved.

## Release Metadata
- Tag: `v0.1.316`
- Version Name: `0.1.316`
- Version Code: `416`
- Release Signing Certificate SHA-256: `8de316d077b49a84927aa29fdef563ade7064bcef4fb55d099f20644d236689f`

## Pre-Push Verification
1. Verify unit tests pass for both editions:
   - `./gradlew :app:testDebugUnitTest --no-daemon`
   - `./gradlew :app:testDebugUnitTest -PaurastreamEdition=public --no-daemon`
2. Verify zero secrets, tokens, keystores, or credentials exist in tracked files or staged diffs.
3. Verify zero emojis exist in UI strings, release notes, or AAA/ storefront metadata.
4. Verify `AAA/SHA256SUMS.txt` and `docs/store-site/version.json` match the signed v0.1.316 release APKs:
   - `AuraStream_v0.1.316_personal_release.apk` (`22,234,797` bytes, `400c1f52b81dd795f87025127ccbf81636126497ca23ac4aec890834151b30af`)
   - `AuraStream_v0.1.316_public_ads_release.apk` (`22,245,309` bytes, `49fc048564577f21686320869d10e156a41bc5d7180ff10757dd7f98cbb36a3c`)

## Release Steps
1. Commit changes to `main` and push `git push origin main`.
2. For app code releases, push tag `v0.1.316` (`git push origin v0.1.316`) so `.github/workflows/release.yml` builds and attaches signed dual-edition APKs.
3. Confirm release page is live at https://github.com/cozgams/AuraStream/releases/tag/v0.1.316 and storefront `release.json` serves `0.1.316`.
