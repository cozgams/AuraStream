# AuraStream GitHub Push & Release Checklist (v0.1.317)

This App Created by AAA. All rights reserved.

## Release Metadata
- Tag: `v0.1.317`
- Version Name: `0.1.317`
- Version Code: `417`
- Release Signing Certificate SHA-256: `8de316d077b49a84927aa29fdef563ade7064bcef4fb55d099f20644d236689f`

## Pre-Push Verification
1. Verify unit tests pass for both editions:
   - `./gradlew :app:testDebugUnitTest --no-daemon`
   - `./gradlew :app:testDebugUnitTest -PaurastreamEdition=public --no-daemon`
2. Verify zero secrets, tokens, keystores, or credentials exist in tracked files or staged diffs.
3. Verify zero emojis exist in UI strings, release notes, or AAA/ storefront metadata.
4. Verify `AAA/SHA256SUMS.txt` and `docs/store-site/version.json` match the signed v0.1.317 release APKs:
   - `AuraStream_v0.1.317_personal_release.apk` (`22,238,157` bytes, `778160b73f385860fb1f87337df805a0eb417bd2230efaad1be84208a3a1e954`)
   - `AuraStream_v0.1.317_public_ads_release.apk` (`22,248,197` bytes, `26f185ab9f92c850f35b08eab408d70a4d6129af53156193147319b856e4a537`)

## Release Steps
1. Commit changes to `main` and push `git push origin main`.
2. For app code releases, push tag `v0.1.317` (`git push origin v0.1.317`) so `.github/workflows/release.yml` builds and attaches signed dual-edition APKs.
3. Confirm release page is live at https://github.com/cozgams/AuraStream/releases/tag/v0.1.317 and storefront `release.json` serves `0.1.317`.
