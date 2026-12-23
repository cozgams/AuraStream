# AuraStream v0.1.274 GitHub Push & Antigravity Handoff Checklist

This App Created by AAA. All rights reserved.

## 1. Current Verified Build Status (v0.1.274 / versionCode 374)

- `app/build.gradle.kts`: `versionCode = 374`, `versionName = "0.1.274"`
- `README.md`: `# AuraStream — v0.1.274`
- `docs/store-site/version.json`: updated to `v0.1.274`
- `docs/release-notes/v0.1.274.md`: added
- Unit & Compose UI tests: `379/379` passed (0 failures, 0 errors, 0 skipped) on both Personal and Public editions
- `AAA/` release artifacts verified on disk:
  - `AuraStream_v0.1.274_personal_release.apk` (`com.aurastream.app`, Ad-Free) — 9,696,252 bytes
  - `AuraStream_v0.1.274_public_ads_release.apk` (`com.aurastream.publicapp`, Ads Enabled) — 9,696,300 bytes
  - `AuraStream_v0.1.274_release.zip` — bundled and verified with `unzip -t`
  - `SHA256SUMS.txt` and `README.txt`
- APK verification passed on both editions:
  - APK Signature Scheme v2: `true`
  - Signing cert SHA-256: `8b70ca410a14ae4f3942ac59f010be7d80c8b2515d24e94877d9e1e771caa0a1`
  - `DebugAppCheckProvider` DEX hits: `0`

## 2. Key Improvements Shipped in v0.1.274

- Fixed `"Could not decode this episode's audio for Voice CC"` across MP4, HLS TS/AAC, and fMP4 streams by emitting Gemini-supported `audio/wav` (16kHz/8kHz mono PCM) first with sanitized `audio/aac` fallback instead of unsupported `audio/mp4`.
- Rebuilt `EpisodeAudioExtractor` MediaCodec WAV decoding to normalize `ENCODING_PCM_FLOAT`, `ENCODING_PCM_8BIT`, 24-bit, and 32-bit PCM outputs with streaming incremental resampling, sanitized `MediaFormat` + `MediaCodecList` multi-decoder fallbacks, direct raw ADTS feeding, and direct MediaCodec extraction when `MediaMuxer` rejects non-AAC tracks.
- Hardened `VoiceSubtitleEngine` with proactive `audio/mp4` -> `audio/wav` conversion on live calls, HTTP `500`/`502` and socket/connection timeout failover, App Check recovery on secondary and tertiary Gemini models, and backup API Key Pool rescue when WAV repair is unavailable.
- Replaced the misleading yellow `"Sign in for AI Keys & Guide"` banner in the CC sheet for Personal Edition Guest users with neutral `"Backup AI API Keys & Guide"` (`Optional`), and made Retry CC clear stale errors immediately on tap.
- Added regression unit tests covering Float32/8-bit/24-bit PCM normalization, streaming WAV downsampling, HTTP `500`/`502` failover, and backup key rescue.

## 3. Exact 9 Active GitHub Repository Secrets

Verify under GitHub -> Settings -> Secrets and variables -> Actions (see `docs/github-secrets.md`):

- Signing (`release.yml`): `AURASTREAM_KEYSTORE_BASE64`, `AURASTREAM_KEYSTORE_PASS`, `AURASTREAM_KEY_ALIAS`, `AURASTREAM_KEY_PASS`
- Firebase (`release.yml`, `ci.yml`): `GOOGLE_SERVICES_JSON` (raw JSON, NOT base64)
- Cloudflare R2 Worker (`release.yml`): `R2_UPLOAD_TOKEN`
- External website automation (NOT wired into `release.yml`): `CLOUDFLARE_ACCOUNT_ID`, `CLOUDFLARE_API_KEY`, `CLOUDFLARE_EMAIL`

Do NOT add deprecated secrets (`GOOGLE_SERVICES_JSON_BASE64`, `ANDROID_KEY_BASE64`, `ANDROID_KEYSTORE_PASSWORD`, `ANDROID_KEY_ALIAS`, `ANDROID_KEY_PASSWORD`).

## 4. On-Device & Post-GitHub-Push Checklist

1. Confirm both GitHub Actions workflows pass green: `Android CI` and `Build and Release Android APK`.
2. In `Prepare Firebase google-services.json`, confirm `Verified SHA-1 match` and `HTTP 200` live key checks for both `com.aurastream.app` and `com.aurastream.publicapp`.
3. Verify release page (`https://github.com/cozgams/AuraStream/releases/tag/v0.1.274`) attaches strictly 3 files: the 2 APKs and `SHA256SUMS.txt`.
4. Verify Cloudflare R2 mirrors (`release.json` and `aurastream.apk`) serve `0.1.274`.
5. Smoke-test on your phone:
   - Open an episode with English CC (`Voice Auto`) on both Personal Edition (built-in Firebase AI Logic) and Public Edition (live Gemini/Groq API key).
   - Tap `More` -> `Retry CC` if needed and confirm immediate `"Analyzing voice..."` progress without `"Sign in for AI Keys & Guide"` warnings.
   - Always bump `versionCode` and `versionName` in `app/build.gradle.kts` before pushing any `v*` tag.
