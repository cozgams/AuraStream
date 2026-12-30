# AuraStream GitHub Push & Release Checklist (v0.1.315)

This App Created by AAA. All rights reserved.

## Release Metadata
- Tag: `v0.1.315`
- Version Name: `0.1.315`
- Version Code: `415`
- Release Signing Certificate SHA-256: `8de316d077b49a84927aa29fdef563ade7064bcef4fb55d099f20644d236689f`

## Pre-Push Verification
1. Verify unit tests pass for both editions:
   - `./gradlew :app:testDebugUnitTest --no-daemon`
   - `./gradlew :app:testDebugUnitTest -PaurastreamEdition=public --no-daemon`
2. Verify zero secrets, tokens, keystores, or credentials exist in tracked files or staged diffs.
3. Verify zero emojis exist in UI strings, release notes, or AAA/ storefront metadata.
4. Verify `AAA/SHA256SUMS.txt` and `docs/store-site/version.json` match the signed v0.1.315 release APKs:
   - `AuraStream_v0.1.315_personal_release.apk` (`22,231,969` bytes, `9094815a9f8cda2f0241b0fbb36b0f3636f2d799a16c0e12d89980b7d0ab35ba`)
   - `AuraStream_v0.1.315_public_ads_release.apk` (`22,244,957` bytes, `d0f03febc568ea0e53b6d31d66cf234d5acc44b500a82fdd739d0c91ac2e9029`)

## Release Steps
1. Commit changes to `main` and push `git push origin main`.
2. For app code releases, push tag `v0.1.315` (`git push origin v0.1.315`) so `.github/workflows/release.yml` builds and attaches signed dual-edition APKs.
3. Confirm release page is live at https://github.com/cozgams/AuraStream/releases/tag/v0.1.315 and storefront `release.json` serves `0.1.315`.
