AuraStream v0.1.289 (versionCode 389)
This App Created by AAA. All rights reserved.

Included Signed Release APKs (strictly two APKs):
1. AuraStream_v0.1.289_personal_release.apk
   Package: com.aurastream.app (Personal Edition, Ad-Free)
   Size: 9,789,832 bytes
2. AuraStream_v0.1.289_public_ads_release.apk
   Package: com.aurastream.publicapp (Public Edition, Ads Enabled)
   Size: 9,789,880 bytes

Included Verification File:
- SHA256SUMS.txt

Signing Certificate SHA-256:
8b70ca410a14ae4f3942ac59f010be7d80c8b2515d24e94877d9e1e771caa0a1

Release Notes (v0.1.289):
- Groq & Multi-Provider Continuation Recovery: Enabled Groq Whisper keys to run on physically sliced tail WAV chunks during truncated stream continuation in VoiceSubtitleEngine instead of filtering continuation strictly to Gemini keys, unlocking tail recovery for Groq-only Public Edition configurations.
- Mixed-Format HLS Segment Completeness Fix: Updated EpisodeAudioExtractor to flush buffered AAC audio runs cleanly before switching to fMP4 fallback on mixed HLS playlists instead of silently skipping non-TS/LATM segments.
- Interrupted Empty Track & Lint Reliability Fixes: Updated AuraViewModelSubtitlesAndAi so interrupted empty subtitle jobs do not falsely mark zero-cue tracks as partial, resolved StringFormatInvalid lint errors on literal percent strings in strings.xml, fixed suspicious indentation warnings, and annotated API-guarded InlinedApi flags in EpisodeAudioExtractor and DownloadForegroundService.
- Verified APK Signature Scheme v2 on both APKs with zero DebugAppCheckProvider references in DEX, zero Kotlin release compiler warnings, and 390/390 Personal + 390/390 Public unit tests passing.
