# AuraStream v0.1.283 GitHub Push & Antigravity Handoff Checklist

This App Created by AAA. All rights reserved.

## 1. Current Verified Build Status (v0.1.283 / versionCode 383)

- `app/build.gradle.kts`: `versionCode = 383`, `versionName = "0.1.283"`
- `README.md`: `# AuraStream — v0.1.283`
- `docs/store-site/version.json`: updated to `v0.1.283`
- `docs/release-notes/v0.1.283.md`: added
- Unit & Compose UI tests: `389/389` passed (0 failures, 0 errors, 0 skipped) on both Personal and Public editions
- `AAA/` release artifacts verified on disk:
  - `AuraStream_v0.1.283_personal_release.apk` (`com.aurastream.app`, Ad-Free) — 9,727,536 bytes
  - `AuraStream_v0.1.283_public_ads_release.apk` (`com.aurastream.publicapp`, Ads Enabled) — 9,727,780 bytes
  - `AuraStream_v0.1.283_release.zip` — bundled and verified with `unzip -t`
  - `SHA256SUMS.txt` and `README.txt`
- APK verification passed on both editions:
  - APK Signature Scheme v2: `true`
  - Signing cert SHA-256: `8b70ca410a14ae4f3942ac59f010be7d80c8b2515d24e94877d9e1e771caa0a1`
  - `DebugAppCheckProvider` DEX hits: `0`

## 2. Key Improvements Shipped in v0.1.283

- Upgraded `BackgroundDownloadRunner.kt` to parity with the foreground download engine: checks `isSignedUrlLikelyExpired(...)` before downloading, evicts stale `cachedPlayInfoByKey` on error/retry, forces fresh `PlayInfo` and tries alternate stream URLs on failure before consuming a retry slot, deletes corrupt episode folders on playback verification failure, matches `DownloadQuality.STANDARD` / `AUTO` stream selection, formats failures through `formatFriendlyDownloadError(...)`, and adds a lifecycle-managed `networkObserverJob` to wake paused background downloads immediately when internet or Wi-Fi reconnects.
- Fixed `loopSingleEpisode` silently resetting on app restart by adding `loopSingleEpisode` to `PersistedVaultState` (backward-compatible default `false`), restoring it in `AuraViewModel.init`, saving it in `buildPersistedState()`, and calling `persistVault()` in `setLoopSingleEpisode()`.
- Fixed `indexVideos()` dropping `rawTitle` and `rawDescription` during `VideoCard` merges via `AuraViewModelHelpers.mergeVideoCardForIndex(...)`, keeping live translation patching intact.
- Fixed a pagination race between `refreshCommunityPosts()` and `loadMoreCommunityPosts()` by tracking `communityLoadMoreJob`, cancelling it on pull-to-refresh and `onCleared()`, and guarding its `finally` block with coroutine `Job` identity.
- Masked secret upstream hostnames in `AuraViewModelHelpers.formatFriendlyDownloadError(...)` and `AuraViewModelSearchAndSocial.runSystemHealthDiagnosticsImpl()`.
- Added regression unit test `v01283_backgroundDownloadQualityAndUrlRefreshVaultLoopPersistenceAndRawCardMerge` (`389/389` tests passing on both editions).

## 3. Exact 9 Active GitHub Repository Secrets

Verify under GitHub -> Settings -> Secrets and variables -> Actions (see `docs/github-secrets.md`):

- Signing (`release.yml`): `AURASTREAM_KEYSTORE_BASE64`, `AURASTREAM_KEYSTORE_PASS`, `AURASTREAM_KEY_ALIAS`, `AURASTREAM_KEY_PASS`
- Firebase (`release.yml`, `ci.yml`): `GOOGLE_SERVICES_JSON` (raw JSON, NOT base64)
- Cloudflare R2 Worker (`release.yml`): `R2_UPLOAD_TOKEN`
- External website automation (NOT wired into `release.yml`): `CLOUDFLARE_ACCOUNT_ID`, `CLOUDFLARE_API_KEY`, `CLOUDFLARE_EMAIL`

Do NOT add deprecated secrets (`GOOGLE_SERVICES_JSON_BASE64`, `ANDROID_KEY_BASE64`, `ANDROID_KEYSTORE_PASSWORD`, `ANDROID_KEY_ALIAS`, `ANDROID_KEY_PASSWORD`).

## 4. Note on GitHub `AAA/` Folder vs GitHub Releases

- `.gitignore` excludes loose `*.apk` files while keeping `AAA/AuraStream_v0.1.283_release.zip`, `AAA/README.txt`, `AAA/SHA256SUMS.txt`, and `AAA/GITHUB_PUSH_CHECKLIST.md` visible in the `AAA/` folder.
- Pushing code changes to `main` automatically runs `.github/workflows/release.yml`, which builds, signs, and publishes both `v0.1.283` APKs + `SHA256SUMS.txt` to GitHub Releases (`https://github.com/cozgams/AuraStream/releases/tag/v0.1.283`) and uploads the Public APK + `release.json` to Cloudflare R2.
