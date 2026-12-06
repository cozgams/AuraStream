AuraStream for Android - v0.1.145 Release Bundle (versionCode 245)
==================================================================

This App Created by AAA. All rights reserved.

Included Release Artifacts (Strictly Two APKs Only)
---------------------------------------------------
1. AuraStream_v0.1.145_personal_release.apk
   - Edition: Personal Edition (100% Ad-Free + Firebase AI Logic + Cloud Sync)
   - Package Name: com.aurastream.app
   - Exact File Size: 9,727,395 bytes
   - SHA-256: 10d90133973b6233f5865da5907c343da2b9280c5e85f06325e4d82e6395adf0

2. AuraStream_v0.1.145_public_ads_release.apk
   - Edition: Public Edition (Adsterra Primary + Backup Smartlink Rotation + User Google AI Studio API Key Pool)
   - Package Name: com.aurastream.publicapp
   - Exact File Size: 9,727,407 bytes
   - SHA-256: 293e5a24b3dbb5e0a8bde99950f5e52ecf873945eea63ec0f088265d6bf51459
   - Cloudflare R2 Public Mirror: https://pub-38d9a5a2924d4214bcf24d910f94b765.r2.dev/aurastream.apk

What Is New in v0.1.145
-----------------------
- Permanent Release Signing Support: Added build-time RELEASE_CERT_SHA256 support in app/build.gradle.kts and AuraSecurityGuard.kt so GitHub Actions releases signed with permanent AURASTREAM_KEYSTORE_* secrets pass runtime certificate verification automatically without modifying debug signing configs.
- GitHub Actions CI & Release Workflow Upgrades: Updated .github/workflows/release.yml and .github/workflows/ci.yml to inject Firebase configuration from GOOGLE_SERVICES_JSON_BASE64 or GOOGLE_SERVICES_JSON, sign releases strictly with AURASTREAM_KEYSTORE_* secrets (ignoring deprecated legacy Antigravity secrets), verify signed APK fingerprints via apksigner, and clean up temporary credentials on every run.
- Repository & Documentation Cleanup: Updated README.md to v0.1.145, ignored AI Studio chat screenshot attachments in .gitignore so private screenshots are never synced to public GitHub, and documented permanent GitHub Actions secrets policy in GEMINI.md.
