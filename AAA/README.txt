AuraStream v0.1.158 (versionCode 258)
This App Created by AAA. All rights reserved.

Included Signed Release APKs (Strictly Two Editions):
1. AuraStream_v0.1.158_personal_release.apk
   - Package ID: com.aurastream.app
   - Edition: Personal Edition (Ad-Free)
   - Size: 29,836,827 bytes

2. AuraStream_v0.1.158_public_ads_release.apk
   - Package ID: com.aurastream.publicapp
   - Edition: Public Edition (Adsterra Ads)
   - Size: 29,837,035 bytes

Release Highlights (v0.1.158):
- Restored Firebase Google Sign-In, Firestore Cloud Sync, and Firebase AI Logic configuration across both Personal (com.aurastream.app) and Public (com.aurastream.publicapp) editions.
- Added automatic Android TextToSpeech binder invalidation and rebind recovery in OfflineVoiceDubber and prevented robotic formant fallback PCM from ever poisoning the TTS phrase cache.
- Expanded long-episode offline ASR transcription capacity (up to 96 segments with locale fallback across Japanese, Korean, Chinese, and English) and removed the 2-minute duration ceiling on VAD-empty offline fallback dubbing.
- Fixed AQ. Vertex Express keys prematurely marking Gemini TTS models unavailable on initial GEMINI_API_BASE 404 responses before retrying Vertex Express.
- Made ML Kit translator initialization atomic via computeIfAbsent, applied cooldown gating to the user key pool during offline periods, and updated the Gemini metadata prompt for Chinese, Japanese, and Korean dramas and anime.
- Added 15-second retry backoff after background startForegroundService rejections in DownloadForegroundService and strengthened in-flight Firestore vault push protection against stale snapshots.

Verification:
- Verify APK checksums against SHA256SUMS.txt before installation.
