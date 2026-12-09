AuraStream v0.1.172 (versionCode 272) Release Package
This App Created by AAA. All rights reserved.

Included Release APKs:
1. AuraStream_v0.1.172_personal_release.apk
   - Edition: Personal Edition (100% Ad-Free)
   - Package ID: com.aurastream.app
   - Size: 5,424,895 bytes
   - SHA-256: 04ce7ef4acec83fb4ca885440c8663819563fd290e4f36df979da29bc69f4e95

2. AuraStream_v0.1.172_public_ads_release.apk
   - Edition: Public Ads Edition (Adsterra SmartLink & Banner Pacing)
   - Package ID: com.aurastream.publicapp
   - Size: 5,425,099 bytes
   - SHA-256: e7c10d0faa58c68afcae4380284740506c83ab9e8f65334f7104a0fb19bf2ed8

What Is New in v0.1.172:
- Redesigned the Profile tab with a crisp YouTube-inspired hierarchy: borderless identity header with tonal quick-stat pills, high-contrast Download Folder vault promoted directly above the 16:9 History shelf, and a unified Library & Alerts Hub combining Release Reminders, Favorites, and Watch Later.
- Fixed a crash risk in segmented device storage bars across Profile, Downloads, and Settings when StatFs reports zero or invalid storage bounds, guarding all Compose Row weights against NaN and non-positive values.
- Hardened AuraApiClient.coalesceInFlight to evict completed, failed, or cancelled deferreds atomically so subsequent requests recover immediately without inheriting stale failures.
- Fixed Episode Release Reminders edge cases: atomic state updates in markReminderEpisodesSeen, merged episode counts and completion flags when opening reminded dramas from stale cached cards, expanded deep-link fallback to watch history and offline media, generic-title overwrite protection during checks, and automatic retry recovery after cold-start network errors.
- Verified 100% passing unit and Robolectric test suites (154 tests) across both Personal and Public editions with zero Android Lint errors.
