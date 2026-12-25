# AuraStream — v0.1.298

This App Created by AAA. All rights reserved.

AuraStream is a native Android vertical short-drama, AI anime reel, and original series streaming platform built with **Kotlin**, **Jetpack Compose (Material 3)**, and **AndroidX Media3 ExoPlayer**.

## Editions

- **Personal Edition (`com.aurastream.app`, Ad-Free):** Full player, AI CC, shared Cloud CC cache with automatic background backup (`/shared_subtitles`), and manual `.vtt`/`.srt` subtitle import.
- **Public Edition (`com.aurastream.publicapp`, Ads Enabled):** Adsterra/Monetag integration, live API key onboarding, and manual `.vtt`/`.srt` subtitle import (never reads from or writes to `/shared_subtitles`).

## Highlights

- **Minimalist Vertical Cinema Player & Media3 ExoPlayer Engine**: Smooth vertical paging (`For You`, `Originals`, `Trending`), single-tap play/pause, double-tap +/-10s seek, hold for `2.0x` speed boost, edge brightness/volume drag gestures, pinch-to-zoom screen fit, hairline timeline scrubber, Smart Picture-in-Picture (PiP), and Clean View mode with full gestures preserved.
- **Cloud CC, Auto-Backup & Manual Subtitle Import**: Shared Cloud CC cache (`/shared_subtitles/{videoId}_{epNum}`) strictly for Personal Edition with a persistent backup ledger (`aura_cloud_cc_backup`), throttled background backup sweep on Google Sign-In, UTF-8 byte-limit checks, 7-day remote-owner TTL tracking, and manual `.vtt`/`.srt` import inside the player `More` sheet on both editions with BOM-aware UTF-8/UTF-16 decoding.
- **Adaptive Parallel AI CC Engine & Local Storage**: Short clips (`<= 75s`) run in a single streaming pass while standard episodes extract into chunks with software-first decoding, safe `MediaMuxer` lifecycle, parallel multi-worker transcription, clean `CancellationException` handling, and durable local persistence (`filesDir/aura_subtitles` plus offline episode bundles).
- **Hardened Firebase Auth, App Check & Cloud Sync**: Google Sign-In via Jetpack Credential Manager syncs settings, CC Layout Studio coordinates, encrypted API keys, and drama library (`/users/{uid}`, `/users/{uid}/api_keys/{keyId}`, `/users/{uid}/library/main`) using update-first writes, SHA-256 payload dedup, and hardened Firestore security rules.
- **Offline Binge Tools & Offline-Only Mode**: Batch episode selection (`Next 10`, `Remaining`), `Offline-Only Mode`, `Play All Offline`, `Clean Watched`, and `BackgroundDownloadRunner` with Android 15+ `onTimeout` handling and Storage-Full Guard.
- **CC Layout Studio, Live Translation, Cover Decryptor & Theme Studio**: 4-tab layout dock with `Cover Hardsubs` matte backdrop, Chinese-to-English live translation, AES-128-CBC cover decryptor, RAM Booster, network diagnostics, and Material 3 light/dark/system themes with 6 accent colors.

## Documentation Index

- [`docs/ANTIGRAVITY_HANDOFF.md`](docs/ANTIGRAVITY_HANDOFF.md) — Master handoff guide for Antigravity
- [`docs/architecture.md`](docs/architecture.md) — Codebase map, playback/CC resolution order, and module guide
- [`docs/firestore-schema.md`](docs/firestore-schema.md) — Firestore database ID, collections, security rules, and emulator testing
- [`docs/external-whisper-cc-setup.md`](docs/external-whisper-cc-setup.md) — Open-source `faster-whisper` batch CC generator & Cloud CC uploader
- [`docs/github-secrets.md`](docs/github-secrets.md) — Exact 9 active GitHub Actions secrets & Firebase SHA-1 reference
- [`docs/release-automation.md`](docs/release-automation.md) — GitHub Release & Cloudflare R2 distribution workflow
- [`AAA/GITHUB_PUSH_CHECKLIST.md`](AAA/GITHUB_PUSH_CHECKLIST.md) — Latest verified `v0.1.298` push & release checklist

## Build & Test

- Compile Debug APK: `./gradlew assembleDebug`
- Run Personal Unit Tests: `./gradlew :app:testDebugUnitTest`
- Run Public Unit Tests: `./gradlew :app:testDebugUnitTest -PaurastreamEdition=public`
- Release Builds: see [`docs/ANTIGRAVITY_HANDOFF.md`](docs/ANTIGRAVITY_HANDOFF.md)
