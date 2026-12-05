AuraStream for Android — v0.1.142 Release Bundle (versionCode 242)
==================================================================

This App Created by AAA. All rights reserved.

Included Release Artifacts (Strictly Two APKs Only)
---------------------------------------------------
1. AuraStream_v0.1.142_personal_release.apk
   - Edition: Personal Edition (100% Ad-Free + Firebase AI Logic + Cloud Sync)
   - Package Name: com.aurastream.app
   - Exact File Size: 9,691,619 bytes
   - SHA-256: 24025b0c6d47b3bb6696344e45b3700684ee32550d935e7f5af1f2f0de6ee209

2. AuraStream_v0.1.142_public_ads_release.apk
   - Edition: Public Edition (Adsterra Primary + Backup Smartlink Rotation + User Google AI Studio API Key Pool)
   - Package Name: com.aurastream.publicapp
   - Exact File Size: 9,691,631 bytes
   - SHA-256: b54f20f9db6c72a25d0b42b2e173d3adca1d937a5b93512c79dcf762424a7a9b
   - Cloudflare R2 Public Mirror: https://pub-38d9a5a2924d4214bcf24d910f94b765.r2.dev/aurastream.apk

What Is New in v0.1.142
-----------------------
- Fixed Firebase Google Sign-In in Release APKs: Preserved Credential Manager, Play Services Auth, and Google Identity SDK classes in R8 ProGuard rules; added Activity context unwrapping, sequential GetGoogleIdOption fallback, Play Services availability verification, auto-sign-in cancellation race guard, and clear Firebase/GMS diagnostics.
- Fixed App Check Attestation & Release Stability: Preserved reCAPTCHA Enterprise WebView JavascriptInterface, Protobuf, Play Core, and Firebase component registrars under R8, pre-warmed App Check tokens at startup, and added automatic single force-refresh retry on 403/App Check rejections.
- Upgraded AI Voice Dubbing Pipeline: Fixed AQ. key TTS Vertex Express failover ordering, added MediaCodec chunked WAV audio fallback and buffered MPEG-TS 0x11 demuxing + float32/24-bit WAV decoding, chunked subtitle cue batches cleanly, enforced English TTS locale selection with multi-voice fallback on HTTP 401/403, cleared stale dub errors when keys verify active, and added 1-tap Setup Google AI Studio Key recovery inside Playback Options.
- Improved Cloud Sync & Audio Sync Stability: Prevented mid-byte obf1 token truncation during Firestore vault writes and refined companion dub audio sync drift tolerance to reduce steady-playback micro-seeks.
