AuraStream v0.1.286 (versionCode 386)
This App Created by AAA. All rights reserved.

Included Signed Release APKs (strictly two APKs):
1. AuraStream_v0.1.286_personal_release.apk
   Package: com.aurastream.app (Personal Edition, Ad-Free)
   Size: 9,757,296 bytes
2. AuraStream_v0.1.286_public_ads_release.apk
   Package: com.aurastream.publicapp (Public Edition, Ads Enabled)
   Size: 9,757,472 bytes

Included Verification File:
- SHA256SUMS.txt

Signing Certificate SHA-256:
8b70ca410a14ae4f3942ac59f010be7d80c8b2515d24e94877d9e1e771caa0a1

Release Notes (v0.1.286):
- Adaptive 1x..4x Parallel Offline CC Engine: Automatically scales concurrent English CC workers with your active healthy Gemini and Groq API key pool, scales back to 1x on 429 rate-limit backoff, prioritizes the most recently watched or downloaded series with Resume EP ascending first, and yields gracefully whenever active foreground playback needs instant CC.
- Faster Single-Pass CC & Live Coalesced Foreground Streaming: Raised short-episode single-pass audio extraction threshold from 155s to 210s (3m 30s) and upgraded VoiceSubtitleEngine coalescing so live partial captions stream immediately into the active player, with one-shot automatic partial-chunk recovery.
- Offline-Only Mode & Background Runner Guards: Enforces strict offline-only safety across AuraViewModelDownloads, BackgroundDownloadRunner, onCleared, and manual offline CC generators, immediately canceling or pausing background CC sync when enabled and auto-resuming when disabled.
- Smart One-Tap API Key Helper & Clipboard Auto-Detect: Opens Google AI Studio and Groq Console via in-app Chrome Custom Tabs so existing browser sessions stay active, scans clipboard on return for newly copied keys, and surfaces a one-tap Verify & Add banner alongside live 1x..4x worker speed readout.
- UI & Thumbnail Polish: Upgraded Downloads Parallel CC banner with live worker speed, yield state, and 48.dp Pause/Resume pill, wrapped Offline-Only Mode subtitle to 2 lines, strengthened Home player top-right icon shadow contrast, clarified Partial stream status text, and improved frame sampling past opening intro bumpers.
- Verified APK Signature Scheme v2 on both APKs with zero DebugAppCheckProvider references in DEX, zero Kotlin release compiler warnings, and 385/385 Personal + 384/384 Public unit tests passing.
