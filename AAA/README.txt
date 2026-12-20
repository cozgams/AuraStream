AuraStream v0.1.241 (versionCode 341)
This App Created by AAA. All rights reserved.

Release Artifacts
1. AuraStream_v0.1.241_personal_release.apk (Ad-Free, com.aurastream.app)
   Size: 9,532,160 bytes
   SHA-256: 0c30c56aa55ea79fe9fc5e4408efcbe0979ecd5738f13f4ea97d4d7453df75df

2. AuraStream_v0.1.241_public_ads_release.apk (Adsterra, com.aurastream.publicapp)
   Size: 9,532,176 bytes
   SHA-256: 07b5fb26f9a6af4c5d12f47eaf3ddf07d1de458a22bcb0758df78015435450fd

Signing Verification
- APK Signature Scheme v2: verified on both APKs
- Signer SHA-256: 8b70ca410a14ae4f3942ac59f010be7d80c8b2515d24e94877d9e1e771caa0a1
- DebugAppCheckProvider in R8 mapping: 0 on both APKs

Changes in v0.1.241
- Anchored HLS MPEG-TS audio chunks to real 90 kHz PES PTS timelines with #EXT-X-DISCONTINUITY handling, ADTS frame sanitization, and clean M4A container wrapping so captions match spoken lip-sync accurately from start to finish.
- Added shared video/audio MP4 base-PTS alignment, 1.5-second compressed audio overlap across MP4 chunk boundaries, and truncated HTTP range fallback recovery so mid-episode dialogue is never clipped or dropped.
- Tightened audio chunking to 12s first chunk + 20s subsequent chunks with lower-temperature transcription (0.15), stricter verbatim coverage for short/whispered lines over background music, empty-chunk fallback double-check, and 3-attempt exponential retry.
- Fixed false-positive Chunk 1 absolute-timestamp shifting, tightened cue clamping, upgraded overlap-zone deduplication while preserving repeated short exclamations, and fixed Groq Whisper ADTS MIME/extension matching with gentler BGM filtering.
- Removed partial-subtitle completion lockout so missing chunks auto-resume seamlessly, added one-time automatic invalidation of stale pre-v0.1.241 online CC cache files (preserving offline bundles), and fixed live subtitle playback position polling when HLS duration reports TIME_UNSET.
- Added 9 dedicated CC accuracy and sync unit tests (100% pass across both Personal and Public editions).

Download / Release Page
https://github.com/cozgams/AuraStream/releases/tag/v0.1.241

Checksum Verification
Verify included files with:
  sha256sum -c SHA256SUMS.txt
