# AuraStream v0.1.271 GitHub Push & Antigravity Handoff Checklist

This App Created by AAA. All rights reserved.

## 1. Current Verified Build Status (v0.1.271 / versionCode 371)

- `app/build.gradle.kts`: `versionCode = 371`, `versionName = "0.1.271"`
- `README.md`: `# AuraStream — v0.1.271`
- `docs/store-site/version.json`: updated to `v0.1.271`
- `docs/release-notes/v0.1.271.md`: added
- Unit & Compose UI tests: `375/375` passed (0 failures, 0 errors, 0 skipped) on both Personal and Public editions
- `AAA/` release artifacts verified on disk:
  - `AuraStream_v0.1.271_personal_release.apk` (`com.aurastream.app`, Ad-Free) — 9,677,864 bytes
  - `AuraStream_v0.1.271_public_ads_release.apk` (`com.aurastream.publicapp`, Ads Enabled) — 9,677,868 bytes
  - `AuraStream_v0.1.271_release.zip` — bundled and verified with `unzip -t`
  - `SHA256SUMS.txt` and `README.txt`
- APK verification passed on both editions:
  - APK Signature Scheme v2: `true`
  - Signing cert SHA-256: `8b70ca410a14ae4f3942ac59f010be7d80c8b2515d24e94877d9e1e771caa0a1`
  - `DebugAppCheckProvider` DEX hits: `0`

## 2. Key Improvements Shipped in v0.1.271

- Fixed empty tag detail screens (e.g. `#Island` returning 0 dramas) by preserving raw upstream tag slugs, adding `DramaTranslator.reverseTagLookup`, falling back across `/api/tags` and `/api/search` when `/api/videos?tag=` returns empty, and matching normalized genre labels locally.
- Fixed singular `"1 Episode"` grammar across Official Charts, Community linked series cards, Episodes sheet, Related tab, Downloads storage card, and TagDetail subtitle.
- Fixed raw pinyin and awkward tag leaks across Official Charts, Search, and Related tab (`Great Lord Master` -> `Male Lead`, `Yu Le Quan` -> `Entertainment`, `ntr` -> `NTR`, `Strong Female Lead` -> `Female Lead`, plus missing common Chinese tags).
- Added missing `Curated Anthologies` and chart title translations (`Top-Rated`, `Original Hits`, `Family Drama`, `Supernatural Stories`, `AI Short Drama Collection`) and fixed `AIShort` spacing.
- Removed stray short pinyin lines beneath the untranslated Chinese notice on Community Thread detail pages.
- Deduplicated the full `Watch History` list in `ProfileListsScreen` by both video ID and normalized lowercase title.
- Fixed a startup race in `AuraViewModel` where offline verification could overwrite a concurrent `hasOfflineSubtitles = true` update back to `false`.
- Stabilized `auraViewModel_markOfflineEpisodeHasSubtitlesIsIdempotent` with a real temp file backed by a `file://` URI.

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
3. Verify release page (`https://github.com/cozgams/AuraStream/releases/tag/v0.1.271`) attaches strictly 3 files: the 2 APKs and `SHA256SUMS.txt`.
4. Verify Cloudflare R2 mirrors (`release.json` and `aurastream.apk`) serve `0.1.271`.
5. Smoke-test on your phone:
   - Official Charts tags (`#Male Lead`, `#Entertainment`, `#NTR`) and singular `"1 Episode"` rows.
   - Tapping `#Island` and other Trending Genres / Community tags.
   - Curated Anthologies translated titles and Community Thread untranslated notice card.
   - PiP minimize during video and ad-break countdown resume.
   - Voice CC with Firebase AI Logic (App Check) and backup Gemini/Groq keys.
   - Always bump `versionCode` and `versionName` in `app/build.gradle.kts` before pushing any `v*` tag.
