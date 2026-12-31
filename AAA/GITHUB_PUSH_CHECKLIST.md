# AuraStream GitHub Push & Release Checklist (v0.1.324)

This App Created by AAA. All rights reserved.

## Release Metadata
- Tag: `v0.1.324`
- Version Name: `0.1.324`
- Version Code: `424`
- Release Signing Certificate SHA-256: `8de316d077b49a84927aa29fdef563ade7064bcef4fb55d099f20644d236689f`

## Verification
1. GitHub Actions CI (`Android CI`, run `52911097203`) passed on `b382a2b` (Personal + Public unit tests, debug APK builds, and `:app:lintDebug` zero-Fatal/Error XML check).
2. GitHub Actions Release (`Build and Release Android APK`, run `52911097229`) passed on tag `v0.1.324` (signed Personal + Public release APKs and Cloudflare R2 publish).
3. Zero secrets, tokens, keystores, credentials, or emojis exist in tracked files or staged diffs.
4. `AAA/SHA256SUMS.txt` and `docs/store-site/version.json` match the signed `v0.1.324` release APKs:
   - `AuraStream_v0.1.324_personal_release.apk` (`22,299,769` bytes, `2a40251db97bf8c3bb1b395b1d6e0513bbd99757ff6be7a579e0f3f14ebbd3ab`)
   - `AuraStream_v0.1.324_public_ads_release.apk` (`22,308,829` bytes, `dd5df613a5b03108e1ae4b2d823e16f78bba929d6d6a356fdfebd87a108243b5`)

## Release Endpoints
- GitHub Release: https://github.com/cozgams/AuraStream/releases/tag/v0.1.324
- Cloudflare R2 manifest: https://pub-38d9a5a2924d4214bcf24d910f94b765.r2.dev/release.json
