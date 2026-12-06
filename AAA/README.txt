AuraStream for Android - v0.1.144 Release Bundle (versionCode 244)
==================================================================

This App Created by AAA. All rights reserved.

Included Release Artifacts (Strictly Two APKs Only)
---------------------------------------------------
1. AuraStream_v0.1.144_personal_release.apk
   - Edition: Personal Edition (100% Ad-Free + Firebase AI Logic + Cloud Sync)
   - Package Name: com.aurastream.app
   - Exact File Size: 9,727,395 bytes
   - SHA-256: b9f4a98a0c4d10edb6f078efd407a03303ab25615f1d15db35b9f448115243fd

2. AuraStream_v0.1.144_public_ads_release.apk
   - Edition: Public Edition (Adsterra Primary + Backup Smartlink Rotation + User Google AI Studio API Key Pool)
   - Package Name: com.aurastream.publicapp
   - Exact File Size: 9,727,407 bytes
   - SHA-256: 675522267d36fe36ec5dc0d4719d4cfc9b5d7176aa7d40f6246cc6378178035e
   - Cloudflare R2 Public Mirror: https://pub-38d9a5a2924d4214bcf24d910f94b765.r2.dev/aurastream.apk

What Is New in v0.1.144
-----------------------
- Fixed Firebase Provisioning, App Check & Google Sign-In: Provisioned Firebase Firestore, Authentication, and Firebase AI Logic with the matching release/debug SHA-1 and SHA-256 certificates, added reCAPTCHA App Check token warm-up failure diagnostics in AppCheckInit, deployed Firestore security rules, serialized Credential Manager auto-sign-in and interactive Google Sign-In via a shared mutex and job join to prevent credential races, and preserved primary Credential Manager error diagnostics with clear Android Passwords & autofill setup guidance.
- Local-First AI Voice Dubbing & Multi-Voice Offline TTS: Upgraded OfflineVoiceDubber and AuraViewModel to detect and extract local .srt/.vtt sidecar subtitles, local HLS #EXT-X-MEDIA:TYPE=SUBTITLES playlists, and embedded MP4/MKV text tracks before requiring cloud API keys; added local PCM autocorrelation pitch and RMS energy speaker/emotion analysis paired with LocalDialogueTranslator and distinct offline Android TextToSpeech Voices (Device Multi-Voice); and enforced a 10-minute App Check failure cooldown across OfflineVoiceDubber and HybridDramaTranslator to abort failing chunk loops early and fall back cleanly.
- Bug Fixes & Test Suite Determinism: Fixed a critical Java regex surrogate-range bug in DramaTranslator.stripEmojis that accidentally deleted fullwidth CJK punctuation (U+D83C..U+FFFF), updated LocalDialogueTranslator trailing punctuation handling, replaced unavailable MediaExtractor.sampleDuration with consecutive cue timing inference, isolated DeviceMemoryProfile low-RAM state during HTTP download dispatcher tests, and added regression coverage verified across all 176 unit tests on both Personal and Public editions.
