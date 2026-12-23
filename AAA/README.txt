AuraStream v0.1.274 (versionCode 374)
This App Created by AAA. All rights reserved.

Included Signed Release APKs (strictly two APKs):
1. AuraStream_v0.1.274_personal_release.apk
   Package: com.aurastream.app (Personal Edition, Ad-Free)
   Size: 9,696,252 bytes
2. AuraStream_v0.1.274_public_ads_release.apk
   Package: com.aurastream.publicapp (Public Edition, Ads Enabled)
   Size: 9,696,300 bytes

Included Verification File:
- SHA256SUMS.txt

Signing Certificate SHA-256:
8b70ca410a14ae4f3942ac59f010be7d80c8b2515d24e94877d9e1e771caa0a1

Release Notes (v0.1.274):
- Fixed "Could not decode this episode's audio for Voice CC" across MP4, HLS TS/AAC, and fMP4 episodes by normalizing audio chunks directly to 16kHz/8kHz mono PCM WAV (audio/wav) with sanitized ADTS AAC fallback instead of sending unsupported audio/mp4 inline payloads to Firebase AI.
- Upgraded EpisodeAudioExtractor MediaCodec transcoding to convert ENCODING_PCM_FLOAT, 8-bit, 24-bit, and 32-bit PCM outputs into 16-bit signed LE via an incremental streaming resampler (<5 MB heap footprint), add sanitized MediaFormat and MediaCodecList decoder fallbacks, add FileDescriptor fallback, add direct ADTS frame feeding when MediaExtractor rejects raw .aac, and decode non-AAC MP4 audio tracks directly via MediaCodec.
- Hardened VoiceSubtitleEngine with proactive audio/mp4 -> audio/wav normalization, HTTP 500/502 and network/socket timeout transient failover, App Check recovery on secondary and tertiary Gemini models, and backup API Key Pool failover if local WAV transcoding is unavailable.
- Removed the misleading yellow "Sign in for AI Keys & Guide" warning for Personal Edition Guest users inside the CC More sheet and made Retry CC clear stale errors immediately on tap.
- Verified APK Signature Scheme v2 on both APKs with zero DebugAppCheckProvider references in DEX and 379/379 unit tests passing on both Personal and Public editions.
