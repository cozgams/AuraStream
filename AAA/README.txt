AuraStream v0.1.156 (Build 256) — Official Release Bundle
This App Created by AAA. All rights reserved.

Included Release Artifacts:
1. AuraStream_v0.1.156_personal_release.apk
   - Package ID: com.aurastream.app
   - Edition: Personal Ad-Free Edition
   - Size: 29,822,535 bytes
   - SHA-256: 6cba1dc82ed5a1cccbff1c662b33b3884037e6fb38876f09931a9a4a6026dcfc

2. AuraStream_v0.1.156_public_ads_release.apk
   - Package ID: com.aurastream.publicapp
   - Edition: Public Ads Edition (Adsterra + Monetag)
   - Size: 29,822,691 bytes
   - SHA-256: 41e5e5608c7fb0c8c6caad9437569559f6ebfe3bf0f21a959b724fd7b6d9ffe2

3. SHA256SUMS.txt
   - Standard SHA-256 checksum manifest for both release APKs.

What's New in v0.1.156 (Build 256):
- Pre-Buffered Next-Episode AI Dubbing: Automatically pre-synthesizes the next episode's English AI dub track in the background once current episode playback reaches >=58%, eliminating dub startup latency on episode transitions.
- Character-Consistent Cross-Episode Voice Memory: Learns and persists per-series fundamental pitch centroids (SeriesVoiceProfile for F1, F2, M1, M2, M3) across episodes so lead characters keep their exact assigned English AI voice throughout a drama series.
- Smart AI Recap ("Story So Far"): Added an on-demand collapsible "Story So Far (AI Recap)" card inside the Episodes drawer that summarizes prior plot context and watched episodes using the hybrid AI engine with a 100% offline deterministic fallback.
- One-Tap Offline Episode + AI Dub Caching: Added a "Cache Next 3 + Dub" quick action inside the Episodes drawer to batch-cache upcoming episodes along with their English AI voice dub tracks for zero-data offline playback.
- Adaptive Network & Battery Optimization: Dynamically scales video prebuffer depth and TTS synthesis concurrency (1x on Battery Saver / low-RAM, 2x balanced, 3x on unmetered Wi-Fi Turbo) while automatically pausing background next-episode dub pre-synthesis when Android Battery Saver is active.

Public Distribution Endpoints:
- Direct APK Download: https://pub-38d9a5a2924d4214bcf24d910f94b765.r2.dev/aurastream.apk
- Release Metadata JSON: https://pub-38d9a5a2924d4214bcf24d910f94b765.r2.dev/release.json
- GitHub Release: https://github.com/cozgams/AuraStream/releases/tag/v0.1.156
