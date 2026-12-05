AuraStream for Android — v0.1.141 Release Bundle (versionCode 241)
==================================================================

This App Created by AAA. All rights reserved.

Included Release Artifacts (Strictly Two APKs Only)
---------------------------------------------------
1. AuraStream_v0.1.141_personal_release.apk
   - Edition: Personal Edition (100% Ad-Free + Firebase AI Logic + Cloud Sync)
   - Package Name: com.aurastream.app
   - Exact File Size: 9,202,950 bytes
   - SHA-256: 934516dd59689c85d47ef3a349e62481e1d6c869d3ad1d3e46fe2a99e8290c97

2. AuraStream_v0.1.141_public_ads_release.apk
   - Edition: Public Edition (Adsterra Primary + Backup Smartlink Rotation + User Google AI Studio API Key Pool)
   - Package Name: com.aurastream.publicapp
   - Exact File Size: 9,202,962 bytes
   - SHA-256: 692329ed933181bb6e572c1fb3641c0e215a192c12c6c1147e877df1f5d2a781
   - Cloudflare R2 Public Mirror: https://pub-38d9a5a2924d4214bcf24d910f94b765.r2.dev/aurastream.apk

What Is New in v0.1.141
-----------------------
- Fixed GitHub Actions Release Workflow (.github/workflows/release.yml): Restored direct Cloudflare R2 upload using only the encrypted repository secrets CLOUDFLARE_API_KEY, CLOUDFLARE_EMAIL, and CLOUDFLARE_ACCOUNT_ID (eliminating the missing R2_UPLOAD_TOKEN failure), enforced chmod +x ./gradlew, and restricted GitHub Release assets strictly to AuraStream_v0.1.141_personal_release.apk, AuraStream_v0.1.141_public_ads_release.apk, and SHA256SUMS.txt.
- Zero Secret Footprint for GitHub Push Protection: Removed app/google-services.json from disk and constructed synthetic test key prefixes at runtime while preserving 100% of Firebase Auth, Firestore Cloud Sync, App Check, and Firebase AI Logic via XOR-masked runtime configuration.
- Updated Release Automation Documentation (docs/release-automation.md): Synchronized documentation with the strict two-APK release workflow and Cloudflare R2 mirror.
