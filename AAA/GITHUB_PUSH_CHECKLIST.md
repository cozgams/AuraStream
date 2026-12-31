# AuraStream GitHub Push & Release Checklist (v0.1.323)

This App Created by AAA. All rights reserved.

## Release Metadata
- Tag: `v0.1.323`
- Version Name: `0.1.323`
- Version Code: `423`
- Release Signing Certificate SHA-256: `8de316d077b49a84927aa29fdef563ade7064bcef4fb55d099f20644d236689f`

## Verification
1. GitHub Actions CI (`Android CI`, run `52909333466`) passed on `acb574d` (Personal + Public unit tests and debug APK builds).
2. GitHub Actions Release (`Build and Release Android APK`, run `52909334146`) passed on tag `v0.1.323` (signed Personal + Public release APKs and Cloudflare R2 publish).
3. Zero secrets, tokens, keystores, credentials, or emojis exist in tracked files or staged diffs.
4. `AAA/SHA256SUMS.txt` and `docs/store-site/version.json` match the signed `v0.1.323` release APKs:
   - `AuraStream_v0.1.323_personal_release.apk` (`22,299,869` bytes, `6696c330a5863af820312ac84ca3acf19a304586b197c958d8085c7394437961`)
   - `AuraStream_v0.1.323_public_ads_release.apk` (`22,308,549` bytes, `b93025db30998e53fff5f418a2d789572434f774a5d4c1719c9b40fe12d54b40`)

## Release Endpoints
- GitHub Release: https://github.com/cozgams/AuraStream/releases/tag/v0.1.323
- Cloudflare R2 manifest: https://pub-38d9a5a2924d4214bcf24d910f94b765.r2.dev/release.json
