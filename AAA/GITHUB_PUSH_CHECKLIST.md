# AuraStream GitHub Push & Release Checklist (v0.1.321)

This App Created by AAA. All rights reserved.

## Release Metadata
- Tag: `v0.1.321`
- Version Name: `0.1.321`
- Version Code: `421`
- Release Signing Certificate SHA-256: `8de316d077b49a84927aa29fdef563ade7064bcef4fb55d099f20644d236689f`

## Pre-Push Verification
1. Verify unit tests pass for both editions (477/477 each) and Personal lintDebug passes (0 Fatal, 0 Error):
   - `./gradlew :app:testDebugUnitTest --no-daemon`
   - `./gradlew :app:testDebugUnitTest -PaurastreamEdition=public --no-daemon`
   - `./gradlew :app:lintDebug --no-daemon`
2. Verify zero secrets, tokens, keystores, or credentials exist in tracked files or staged diffs.
3. Verify zero emojis exist in UI strings, release notes, or AAA/ storefront metadata.
4. Verify `AAA/SHA256SUMS.txt` and `docs/store-site/version.json` match the signed v0.1.321 release APKs:
   - `AuraStream_v0.1.321_personal_release.apk` (`22,299,249` bytes, `ee205948e8b2d38371b9e71f8efbc0144eabf1fc660ed6bbe9b70bef0f6f0cb0`)
   - `AuraStream_v0.1.321_public_ads_release.apk` (`22,307,133` bytes, `71c9219bf16d30ca426c15492ee32e4446c768c3b6c9514f44eba066eec4b5db`)

## Release Steps
1. Commit changes to `main` and push `git push origin main`.
2. Push tag `v0.1.321` (`git push origin v0.1.321`) so `.github/workflows/release.yml` builds, signs, verifies, and publishes dual-edition APKs to GitHub Releases and Cloudflare R2.
3. Confirm release page is live at https://github.com/cozgams/AuraStream/releases/tag/v0.1.321 and storefront `release.json` serves `0.1.321`.
