# AuraStream (HGhubX) — v0.1.71

This App Created by AAA. All rights reserved.

AuraStream is a native Android vertical short-drama, AI anime reel, and original series streaming platform built with **Kotlin**, **Jetpack Compose (Material 3)**, and **AndroidX Media3 ExoPlayer**.

## Highlights

- **Vertical Cinema Feed & Media3 ExoPlayer Engine**: Smooth vertical paging (`For You`, `Originals`, `Trending`), double-tap to like, long-press `2.0x` speed boost, interactive seek scrubber, screen lock mode, sleep timer, auto-skip intro (`Off` / `5s` / `10s` / `15s` / `30s`), and audio sync offset fine-tuning.
- **Collision-Free Closed Captions (CC) Studio**: Real-time vertical screen positioning slider (`5%` to `92%`), 4 position presets (*Downside*, *Above Title*, *Middle*, *Top*), 4 text sizes, 4 high-contrast caption color palettes, and 3 backdrop styles.
- **AES-128-CBC Cover Decryptor & 24 MB LRU Memory Cache**: Automatically detects and decrypts AES-128-CBC encrypted cover payloads while passing standard JPEG/PNG/WEBP images straight through.
- **English Transliteration Engine**: Automatically translates Chinese drama titles, genre tags, studio names, descriptions, and comments into clean English with strictly zero emojis.
- **Dedicated Offline Downloads Hub**: Single-episode and batch turbo downloader (`HEVC Data Saver` vs `Standard HD`), storage usage visualizer, `Wi-Fi Only`, `Auto-Save Next Episode`, `Auto-Clean Watched`, and episode export/share with subtitles.
- **1-Tap RAM Booster & Network Diagnostics**: Reclaims media and bitmap memory buffers in one tap, probes upstream streaming source lines with live latency measurement, configures custom HTTP/SOCKS5 proxies, and exports detailed DNS/TCP/HTTPS diagnostic reports.
- **Dynamic Material 3 Theme Studio**: Supports System, Dark, and Warm Light themes alongside 6 selectable accent colors (*Electric Blue*, *Cyan*, *Emerald*, *Rose*, *Amber*, *Violet*).

## Build & Test

- Compile Debug APK: `gradle assembleDebug`
- Run Unit Tests: `gradle :app:testDebugUnitTest`
