# AuraStream GitHub Push & Release Checklist (v0.1.327)

This App Created by AAA. All rights reserved.

## Release Metadata
- Tag: `v0.1.327`
- Version Name: `0.1.327`
- Version Code: `427`
- Release Signing Certificate SHA-256: `8de316d077b49a84927aa29fdef563ade7064bcef4fb55d099f20644d236689f`

## Verification
1. GitHub Actions CI (`Android CI`, run `52920091963`) passed on `6a3d6f2` (Personal + Public unit tests, debug APK builds, and `:app:lintDebug` zero-Fatal/Error XML check).
2. GitHub Actions Release (`Build and Release Android APK`, run `52920091824`) passed on tag `v0.1.327` (signed Personal + Public release APKs and Cloudflare R2 publish).
3. Zero secrets, tokens, keystores, credentials, or emojis exist in tracked files or staged diffs.
4. `AAA/SHA256SUMS.txt` and `docs/store-site/version.json` match the signed `v0.1.327` release APKs:
   - `AuraStream_v0.1.327_personal_release.apk` (`22,299,349` bytes, `dfed39cbcc02941d9a030dddff99407f73ecfc84a909257f4964b42c9c5276b8`)
   - `AuraStream_v0.1.327_public_ads_release.apk` (`22,309,301` bytes, `842d56622b13e7c61f7e8036a70424dd77efdf5e352bc4fa009bfa2f1aaf25b4`)

## Release Endpoints
- GitHub Release: https://github.com/cozgams/AuraStream/releases/tag/v0.1.327
- Cloudflare R2 manifest: https://pub-38d9a5a2924d4214bcf24d910f94b765.r2.dev/release.json
