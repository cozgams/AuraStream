# AuraStream GitHub Push & Release Checklist (v0.1.326)

This App Created by AAA. All rights reserved.

## Release Metadata
- Tag: `v0.1.326`
- Version Name: `0.1.326`
- Version Code: `426`
- Release Signing Certificate SHA-256: `8de316d077b49a84927aa29fdef563ade7064bcef4fb55d099f20644d236689f`

## Verification
1. GitHub Actions CI (`Android CI`, run `52916494591`) passed on `3c95943` (Personal + Public unit tests, debug APK builds, and `:app:lintDebug` zero-Fatal/Error XML check).
2. GitHub Actions Release (`Build and Release Android APK`, run `52916494409`) passed on tag `v0.1.326` (signed Personal + Public release APKs and Cloudflare R2 publish).
3. Zero secrets, tokens, keystores, credentials, or emojis exist in tracked files or staged diffs.
4. `AAA/SHA256SUMS.txt` and `docs/store-site/version.json` match the signed `v0.1.326` release APKs:
   - `AuraStream_v0.1.326_personal_release.apk` (`22,299,329` bytes, `fec7f206e03d4daadc00420afb5249ac0a47b4ecf14537d4891d88137ff22d9c`)
   - `AuraStream_v0.1.326_public_ads_release.apk` (`22,309,653` bytes, `cda1b730a8f8f71aa18e541bd31e4274cd2bf99191fa75f6555bbcae3b4d8c7b`)

## Release Endpoints
- GitHub Release: https://github.com/cozgams/AuraStream/releases/tag/v0.1.326
- Cloudflare R2 manifest: https://pub-38d9a5a2924d4214bcf24d910f94b765.r2.dev/release.json
