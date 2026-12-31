# AuraStream GitHub Push & Release Checklist (v0.1.325)

This App Created by AAA. All rights reserved.

## Release Metadata
- Tag: `v0.1.325`
- Version Name: `0.1.325`
- Version Code: `425`
- Release Signing Certificate SHA-256: `8de316d077b49a84927aa29fdef563ade7064bcef4fb55d099f20644d236689f`

## Verification
1. GitHub Actions CI (`Android CI`, run `52912799470`) passed on `e220515` (Personal + Public unit tests, debug APK builds, and `:app:lintDebug` zero-Fatal/Error XML check).
2. GitHub Actions Release (`Build and Release Android APK`, run `52912799837`) passed on tag `v0.1.325` (signed Personal + Public release APKs and Cloudflare R2 publish).
3. Zero secrets, tokens, keystores, credentials, or emojis exist in tracked files or staged diffs.
4. `AAA/SHA256SUMS.txt` and `docs/store-site/version.json` match the signed `v0.1.325` release APKs:
   - `AuraStream_v0.1.325_personal_release.apk` (`22,299,489` bytes, `2dffeb23861b102df07c897e1225da11f3284cdcea30b3ac903f66d6dd6ad85a`)
   - `AuraStream_v0.1.325_public_ads_release.apk` (`22,308,741` bytes, `4edb0d6c28495cd70abd5127baf2dda084c6b49f462a7988a8b233953f44146c`)

## Release Endpoints
- GitHub Release: https://github.com/cozgams/AuraStream/releases/tag/v0.1.325
- Cloudflare R2 manifest: https://pub-38d9a5a2924d4214bcf24d910f94b765.r2.dev/release.json
