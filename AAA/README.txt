AuraStream v0.1.206 (versionCode 306) Release Bundle
This App Created by AAA. All rights reserved.

Included Artifacts (Strictly Two Release APKs):
1. AuraStream_v0.1.206_personal_release.apk
   - Edition: Personal (Ad-Free)
   - Package ID: com.aurastream.app
   - Size: 9,324,416 bytes

2. AuraStream_v0.1.206_public_ads_release.apk
   - Edition: Public Ads (Adsterra)
   - Package ID: com.aurastream.publicapp
   - Size: 9,323,912 bytes

3. SHA256SUMS.txt
   - SHA-256 verification checksums for both release APKs.

4. README.txt
   - Release notes and artifact verification summary.

What's New in v0.1.206:
- Groq Whisper Large V3 Audio Provider: Added free Groq (`gsk_...`) Whisper Large V3 speech-to-English caption support alongside Google Gemini (`AIza...`), with automatic provider detection, live `/models` verification, and synchronized `/audio/translations` cue normalization.
- First-Time API Key Setup Onboarding Guide: Added a dedicated first-open setup dialog (re-openable anytime from Settings > API Key Setup Guide and the API Key Manager) featuring step-by-step instructions, direct Google AI Studio and Groq Console links, inline live key testing, and a Google/Email sign-in prompt for Guests.
- Zero Firebase AI Usage in Public Edition: Removed Firebase AI Logic backup from Public Edition so public builds run exclusively on user-supplied, verified live Gemini or Groq API keys, while Personal Edition retains Firebase AI Logic (Main) with multi-key pool backup.
- Auth Gating & Strict Live-Key Validation: Signed-in Google and Email users can generate new AI Closed Captions while Guests watch dramas and bundled offline VTTs; Public Edition strictly verifies new keys live and rejects dead/invalid keys before saving.
- Google Sign-In & Automatic Cloud Sync/Restore: Added Credential Manager Google Sign-In (`GetSignInWithGoogleOption`) and Cloud Firestore sync for encrypted API keys and playback/CC/theme preferences so returning users automatically restore keys and settings across logins and devices.
