AuraStream for Android — v0.1.140 Release Bundle (versionCode 240)
==================================================================

This App Created by AAA. All rights reserved.

Included Release Artifacts (Strictly Two APKs Only)
---------------------------------------------------
1. AuraStream_v0.1.140_personal_release.apk
   - Edition: Personal Edition (100% Ad-Free + Firebase AI Logic + Cloud Sync)
   - Package Name: com.aurastream.app
   - Exact File Size: 9,205,962 bytes
   - SHA-256: 45569b617eb3cd4650acbd68e8f10fb2f50ec78b9a6a80646b474667b14ac1ec

2. AuraStream_v0.1.140_public_ads_release.apk
   - Edition: Public Edition (Adsterra Primary + Backup Smartlink Rotation + User Google AI Studio API Key Pool)
   - Package Name: com.aurastream.publicapp
   - Exact File Size: 9,205,974 bytes
   - SHA-256: 647ee4177d9bd766f0d5a48575d4fa014a65e0ea382a270e5584997f06e2c334
   - Cloudflare R2 Public Mirror: https://pub-38d9a5a2924d4214bcf24d910f94b765.r2.dev/aurastream.apk

What Is New in v0.1.140
-----------------------
- Strict Two-APK GitHub Actions Release & Cloudflare R2 Sync: Builds and publishes exclusively AuraStream_v0.1.140_personal_release.apk and AuraStream_v0.1.140_public_ads_release.apk (plus SHA256SUMS.txt) and uploads the Public Edition APK to Cloudflare R2 bucket aurastream-app-files/aurastream.apk.
- Full Firebase Sign-In, Cloud Vault Sync & Firebase AI Logic Restoration: Provisioned both com.aurastream.app and com.aurastream.publicapp with XOR-masked runtime Firebase fallback options so Google Sign-In and Cloud Sync work across local and GitHub Actions builds without committing google-services.json.
- Adsterra Exclusive Engine with Primary & Backup Smartlink Rotation: Removed Google AdMob completely and upgraded Adsterra Smartlink triggers (video watch, episode transition, single/batch downloads, and browse navigation) with round-robin rotation and failover across primary auctionr.org and backup ardance.org Smartlinks.
- Modern AQ. & Classic AIza Google AI Studio API Key Support: Added full validation, rotation, model fallback, and dual-endpoint support for both classic AIza... and modern AQ.... Google AI Studio API keys, and fixed key status badge layout so ACTIVE/INACTIVE never wraps across lines.
