# AuraStream — v0.1.158

This App Created by AAA. All rights reserved.

AuraStream is a native Android vertical short-drama, AI anime reel, and original series streaming platform built with **Kotlin**, **Jetpack Compose (Material 3)**, and **AndroidX Media3 ExoPlayer**.

## Highlights

- **Minimalist Vertical Cinema Player & Media3 ExoPlayer Engine**: Smooth vertical paging (`For You`, `Originals`, `Trending`), single-tap play/pause, double-tap +/-10s seek, hold for `2.0x` speed boost, edge brightness/volume drag gestures, pinch-to-zoom screen fit, hairline timeline scrubber, Smart Picture-in-Picture (PiP), and Clean View mode with full player gestures preserved.
- **On-Device Offline AI Neural NMT, Voice Pack, Cross-Episode Voice Memory & Story Recap**: 1-tap downloadable Offline AI Neural Translation (ML Kit Zh/Ja/Ko -> En) & Multi-Voice Pack in Settings, character-consistent cross-episode voice pitch memory (`SeriesVoiceProfile`), background next-episode AI dub pre-buffering, on-demand `"Story So Far (AI Recap)"` plot summary & 1-tap `"Cache Next 3 + Dub"` inside the Episodes drawer, adaptive battery/cellular conservation, and Phase-Locked Loop (PLL) lip-sync within `<35ms`.
- **Redesigned Material 3 Settings Hub**: Clean overview card with quick AI Voice, Storage, and Version tiles, streamlined Appearance theme/accent controls, dedicated AI Key Pool modal, 1-tap Offline AI Neural NMT & Voice Pack installer, visual segmented storage breakdown, and uncluttered Playback, Network, and Update controls.
- **Firebase Cloud Sync & Permanent Release Signing**: Google Sign-In via Jetpack Credential Manager, Firestore cloud sync across devices, App Check protection, and automated GitHub Actions release signing with permanent keystore verification.
- **AES-128-CBC Cover Decryptor & LRU Memory Cache**: Automatically detects and decrypts AES-128-CBC encrypted cover payloads while passing standard JPEG/PNG/WEBP images straight through.
- **English Translation Engine**: Automatically translates Chinese drama titles, genre tags, studio names, descriptions, and comments into clean English with strictly zero emojis.
- **Dedicated Offline Downloads Hub**: Single-episode and batch turbo downloader (`HEVC Data Saver` vs `Standard HD`), storage usage visualizer, `Wi-Fi Only`, `Auto-Save Next Episode`, `Auto-Clean Watched`, and episode export/share.
- **1-Tap RAM Booster & Network Diagnostics**: Reclaims media and bitmap memory buffers in one tap, probes upstream streaming source lines with live latency measurement, configures custom HTTP/SOCKS5 proxies, and exports detailed diagnostic reports.
- **Dynamic Material 3 Theme Studio**: Supports System, Dark, and Warm Light themes alongside 6 selectable accent colors (*Electric Blue*, *Cyan*, *Emerald*, *Rose*, *Amber*, *Violet*).

## Build & Test

- Compile Debug APK: `gradle assembleDebug`
- Run Personal Unit Tests: `gradle :app:testDebugUnitTest`
- Run Public Unit Tests: `gradle :app:testDebugUnitTest -PaurastreamEdition=public`
