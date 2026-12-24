# AuraStream — v0.1.286

This App Created by AAA. All rights reserved.

AuraStream is a native Android vertical short-drama, AI anime reel, and original series streaming platform built with **Kotlin**, **Jetpack Compose (Material 3)**, and **AndroidX Media3 ExoPlayer**.

## Highlights

- **Minimalist Vertical Cinema Player & Media3 ExoPlayer Engine**: Smooth vertical paging (`For You`, `Originals`, `Trending`), single-tap play/pause, double-tap +/-10s seek, hold for `2.0x` speed boost, edge brightness/volume drag gestures, pinch-to-zoom screen fit, hairline timeline scrubber, Smart Picture-in-Picture (PiP), and Clean View mode with full player gestures preserved.
- **Adaptive Parallel AI CC Engine & Pure Local Subtitle Storage**: Short episodes (`<= 210s`) generate in a single streaming pass with software-first serialized audio decoding and safe `MediaMuxer` lifecycle handling, scaling background offline CC dynamically (`1x..4x` concurrent workers) across verified Gemini and Groq keys while prioritizing recent series and Resume EP, yielding automatically to active foreground player CC, pausing cleanly on user toggle or 429 rate-limit backoff, and persisting exclusively in local storage (`filesDir/aura_subtitles` plus per-episode offline download bundles).
- **One-Tap Multi-Key Onboarding & Auto-Detect**: In-app Chrome Custom Tabs provider console helper (`AI Studio` / `Groq Console`) paired with automatic clipboard API key detection (`ON_RESUME` / `ON_START`), encrypted vault storage, and live round-robin cooldown rotation.
- **Full Firebase Account & Cloud Library Sync**: Google Sign-In via Jetpack Credential Manager syncs app settings, CC Layout Studio preferences, encrypted API keys, and your complete drama library (Favorites, Likes, Watch Later, Followed Creators, Watch History & resume timestamps, Episode Reminders, and Custom Drama Collections) across devices via Firestore (`/users/{uid}`, `/users/{uid}/api_keys`, `/users/{uid}/library/main`), protected by Firebase App Check and automated permanent release signing verification.
- **Custom Drama Collections**: Organize saved dramas into custom named lists (create, rename, delete, add/remove) from the player's `More` bottom sheet and the Profile Library Hub, synced locally and to your signed-in cloud account.
- **Smarter Offline Binge Tools & Offline-Only Mode**: One-tap `Next 10` and `Remaining` episode batch selectors, `Offline-Only Mode` toggle that pauses background network and CC sync immediately, interactive parallel CC Pause/Resume control, `Play All Offline` binge launcher, and one-tap global + per-folder `Clean Watched` storage reclamation alongside the full-speed `BackgroundDownloadRunner` and Storage-Full Guard.
- **Upgraded CC Layout Studio with Full Cloud Sync**: Non-blocking 4-tab dock (`Style`, `Size`, `Cover`, `Move`), 1-tap `Cover Hardsubs` solid matte backdrop, auto-hiding center snap guides, bottom-right one-thumb drag-to-resize handle, muted live video preview scrubber, and Portrait/Landscape coordinate sync.
- **Live English Translation Engine**: Automatically translates Chinese drama titles, genre tags, studio names, descriptions, comments, and Community article cards into clean English with live reactivity and strictly zero emojis.
- **AES-128-CBC Cover Decryptor & LRU Memory Cache**: Automatically detects and decrypts AES-128-CBC encrypted cover payloads while passing standard JPEG/PNG/WEBP images straight through, with low-storage protection.
- **1-Tap RAM Booster & Network Diagnostics**: Reclaims media and bitmap memory buffers in one tap, probes upstream streaming source lines with live latency measurement, configures custom HTTP/SOCKS5 proxies, and exports detailed diagnostic reports.
- **Dynamic Material 3 Theme Studio**: Supports System, Dark, and Warm Light themes alongside 6 selectable accent colors (*Electric Blue*, *Cyan*, *Emerald*, *Rose*, *Amber*, *Violet*).

## Build & Test

- Compile Debug APK: `gradle assembleDebug`
- Run Personal Unit Tests: `gradle :app:testDebugUnitTest`
- Run Public Unit Tests: `gradle :app:testDebugUnitTest -PaurastreamEdition=public`
