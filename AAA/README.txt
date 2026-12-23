AuraStream v0.1.268 (versionCode 368)
This App Created by AAA. All rights reserved.

Included Signed Release APKs (strictly two APKs):
1. AuraStream_v0.1.268_personal_release.apk
   Package: com.aurastream.app (Personal Edition, Ad-Free)
   Size: 9,669,036 bytes
2. AuraStream_v0.1.268_public_ads_release.apk
   Package: com.aurastream.publicapp (Public Edition, Ads Enabled)
   Size: 9,668,940 bytes

Included Verification File:
- SHA256SUMS.txt

Signing Certificate SHA-256:
8b70ca410a14ae4f3942ac59f010be7d80c8b2515d24e94877d9e1e771caa0a1

Release Notes (v0.1.268):
- Fixed full-screen photo lightbox gesture blocking so single-finger horizontal swipes cleanly switch images at 1x zoom while pinch-to-zoom, clamped panning, and double-tap zoom (1x <-> 2.2x) work smoothly.
- Guarded photo lightbox against empty image lists and out-of-range initial indices.
- Improved WCAG contrast on the Download Folder white CTA button across all 6 accent color presets and on the light-mode SYNCED profile badge.
- Aligned bottom padding to 140dp above the floating navigation dock on Categories and Search video results tabs.
- Eliminated a concurrent Dispatchers.Main teardown race in EpisodeReleaseRemindersAndHardeningTest.
- Verified 375 unit and Compose UI tests passing on both Personal and Public editions.
