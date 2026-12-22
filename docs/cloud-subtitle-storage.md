# AuraStream Cloud Subtitle Storage Architecture & Cloudflare R2 Migration Plan

This App Created by AAA. All rights reserved.

## 1. Overview

AuraStream uses a 3-tier automatic subtitle caching and generation pipeline so short drama episodes (`<= 155s`) generate full-episode English closed captions once, reuse them instantly across replays and devices, and avoid redundant AI calls.

### Active 3-Tier Runtime Pipeline (v0.1.242+)

1. **Tier 1 - Durable Local Device Storage (`filesDir/aura_subtitles`)**:
   - Complete WebVTT tracks are saved to durable app storage (`context.filesDir/aura_subtitles/{videoId}_ep{epNum}_en.vtt`), preventing Android from purging cached subtitles under low-storage pressure.
   - Capacity: up to `1,000` episodes locally with automatic LRU pruning and automatic one-time migration from legacy `cacheDir/aura_subtitles`.
   - Next-episode pre-generation quietly starts after 5 seconds of active playback on the current episode so the next episode opens with instant subtitles.
2. **Tier 2 - Shared Cloud Cache (Active: Firebase Firestore `/shared_subtitles`)**:
   - Document key: `/shared_subtitles/{videoId}_{epNum}_en`.
   - Automatic lookup runs for signed-in users whenever Tier 1 misses. On a cloud hit, the WebVTT track is saved straight into Tier 1 durable local storage and AI generation is skipped completely.
   - Automatic upload runs in the background whenever Tier 3 finishes generating a complete (non-partial) subtitle track.
   - Security rules (`firestore.rules`) enforce strict ID regex (`^[0-9]+_[0-9]+_en$`), `allow list: if false`, payload size limits (`<= 64 KB`), non-downgrade updates (`engineVersion` / `cueCount`), and `allow delete: if false`.
3. **Tier 3 - Full-Episode Single-Pass Streaming AI (`VoiceSubtitleEngine`)**:
   - Short drama episodes (`<= 155s`) are extracted in a single pass and streamed live so captions appear within seconds and complete the entire episode in one request without waiting for slow multi-part chunks.
   - Longer episodes (`> 155s`) automatically split into `~85s` chunks with parallel workers (`3` concurrent) and live streaming enabled on every chunk.

---

## 2. Planned Migration to Cloudflare R2 (High-Scale & Guest-Readable CDN)

Firebase Firestore Spark provides `1 GiB` of document storage and `50,000` reads/day, which easily covers roughly `150,000 - 250,000` shared WebVTT episodes (~`3-6 KB` each). To scale beyond millions of episodes, eliminate per-read database quotas, and serve shared subtitles to unsigned-in guest users over global edge caching, AuraStream is designed to migrate Tier 2 subtitle hosting to **Cloudflare R2 + Cloudflare Worker**.

### Target Cloudflare R2 Object Layout

- **Bucket**: Reuse the existing public AuraStream R2 bucket or a dedicated `aurastream-subtitles` R2 bucket behind the CDN origin.
- **Object Key**: `cc/{videoId}_{epNum}_en.vtt`
  - Example: `cc/104829_3_en.vtt`
- **Public Read URL (Zero-Egress Edge CDN)**:
  - `https://pub-38d9a5a2924d4214bcf24d910f94b765.r2.dev/cc/{videoId}_{epNum}_en.vtt`
- **HTTP Headers on Stored Objects**:
  - `Content-Type: text/vtt; charset=utf-8`
  - `Cache-Control: public, max-age=604800, stale-while-revalidate=86400`
  - Custom metadata: `x-aura-engine-version`, `x-aura-cue-count`, `x-aura-lang`

### Target Cloudflare Worker Ingest Endpoint (`POST /upload/cc`)

Uploads will NEVER talk to the Cloudflare R2 S3 API directly from the Android client. All writes pass through a private Cloudflare Worker endpoint (sibling to the existing release Worker):

1. **Endpoint**: `POST https://aurastream-release-ingest.aaateam2.workers.dev/upload/cc`
2. **Authentication & Abuse Protection**:
   - Verify a valid Firebase App Check token (`X-Firebase-AppCheck`) or Firebase ID token (`Authorization: Bearer <idToken>`) before accepting any subtitle upload.
   - Apply per-IP and per-user rate limits (e.g., max `60` subtitle uploads per hour per client).
3. **Strict Payload Validation**:
   - `videoId`: positive integer (`1..9999999999`)
   - `epNum`: positive integer (`1..9999`)
   - `vttContent`: UTF-8 text starting with `WEBVTT`, byte size between `20` and `65,536` bytes (`64 KB`).
   - `engineVersion`: integer `>= 2`
   - `cueCount`: integer `1..1000`
4. **Non-Downgrade Upsert Policy**:
   - Perform an R2 `HEAD` check on `cc/{videoId}_{epNum}_en.vtt`.
   - Accept the upload only if the object does not exist yet, OR `incoming.engineVersion > existing.engineVersion`, OR (`incoming.engineVersion == existing.engineVersion && incoming.cueCount > existing.cueCount`).
   - Otherwise return `200 OK` (`status: "kept_existing"`) without overwriting a higher-quality track.

### Android Client Migration Path (`CloudSubtitleRepository.kt`)

`CloudSubtitleRepository.kt` isolates all Tier 2 network reads and writes behind two clean functions:

- `fetchSharedSubtitle(context, videoId, epNum)`
- `uploadSharedSubtitle(context, videoId, epNum, detectedLanguage, cues)`

When the Cloudflare R2 Worker endpoint is provisioned:
1. Update `fetchSharedSubtitle` to perform a fast `GET` against `https://pub-38d9a5a2924d4214bcf24d910f94b765.r2.dev/cc/{videoId}_{epNum}_en.vtt` (works for both guest and signed-in users, with Firestore fallback during transition).
2. Update `uploadSharedSubtitle` to `POST` completed WebVTT tracks to the Cloudflare Worker `/upload/cc` endpoint with an App Check token.
3. No changes are required in `VoiceSubtitleEngine.kt`, local `filesDir/aura_subtitles` caching, or `AuraViewModel`.
