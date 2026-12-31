# AuraStream GitHub Push & Release Checklist (v0.1.332)

This App Created by AAA. All rights reserved.

## Release Metadata
- Tag: `v0.1.332`
- Version Name: `0.1.332`
- Version Code: `432`
- Release Signing Certificate SHA-256: `8de316d077b49a84927aa29fdef563ade7064bcef4fb55d099f20644d236689f`

## Verification
1. GitHub Actions CI (`Android CI`, run `52925592246`) passed on `ee1ab56` (Personal + Public unit tests, debug APK builds, and `:app:lintDebug` zero-Fatal/Error XML check).
2. GitHub Actions Release (`Build and Release Android APK`, run `52925592205`) passed on tag `v0.1.332` (signed Personal + Public release APKs and Cloudflare R2 publish).
3. Zero secrets, tokens, keystores, credentials, or emojis exist in tracked files or staged diffs.
4. `AAA/SHA256SUMS.txt` and `docs/store-site/version.json` match the signed `v0.1.332` release APKs:
   - `AuraStream_v0.1.332_personal_release.apk` (`22,315,181` bytes, `223ffbae3ac7dc40c601bca64992fa13eb662c968f949cec9678bd6a5b1e4cb1`)
   - `AuraStream_v0.1.332_public_ads_release.apk` (`22,322,669` bytes, `01da475820bd89626c8779bff52b9cd25fec1f927af3819b415b054c8bc0a214`)

## Release Endpoints
- GitHub Release: https://github.com/cozgams/AuraStream/releases/tag/v0.1.332
- Cloudflare R2 manifest: https://pub-38d9a5a2924d4214bcf24d910f94b765.r2.dev/release.json
