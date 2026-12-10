AuraStream v0.1.185 (versionCode 285) Release Bundle
This App Created by AAA. All rights reserved.

Included Release Artifacts:
1. AuraStream_v0.1.185_personal_release.apk
   - Edition: Personal Ad-Free Release (com.aurastream.app)
   - Size: 5,486,475 bytes
   - SHA-256: 99e9bc3f77d02df44a00f6882b869f6e6515ea02a4da3fce4b81ad1a12613a82

2. AuraStream_v0.1.185_public_ads_release.apk
   - Edition: Public Ads Release (com.aurastream.publicapp)
   - Size: 5,486,739 bytes
   - SHA-256: d6e38d2dbd8b678feb118e75f1fcc5589941cd41b2419d11c0022056d24bc796

3. SHA256SUMS.txt
   - Standard SHA-256 checksums for both release APKs.

What is New in v0.1.185:
- Eliminated a cross-thread CacheDataSource.close() race during prebuffer cancellation by aborting the upstream OkHttp call safely from invokeOnCompletion and closing CacheDataSource exclusively on the IO thread.
- Hardened AuraOkHttpDataSource.open() and read() with post-skip cancellation checks, unopened state checks, and buffer bounds validation.
- Fixed DecryptingCoverImage so recycled bitmaps are automatically re-decoded and refreshed on retry.
- Aligned the active search action button icon tint with the theme onAccent token and honored maxSegments <= 0 in parseHlsPrebufferPlan.

GitHub Release: https://github.com/cozgams/AuraStream/releases/tag/v0.1.185
