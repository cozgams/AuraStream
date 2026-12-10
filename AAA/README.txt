AuraStream v0.1.183 (versionCode 283) Release Bundle
This App Created by AAA. All rights reserved.

Included APKs (strictly two signed release APKs):
1. AuraStream_v0.1.183_personal_release.apk
   - Edition: Personal (Ad-Free, com.aurastream.app)
   - Size: 5,487,783 bytes
   - SHA-256: 1c8c515187f5bfec0a2934bb9e27636bdd3b276095875263b8ab427821e99be3

2. AuraStream_v0.1.183_public_ads_release.apk
   - Edition: Public Ads (Adsterra, com.aurastream.publicapp)
   - Size: 5,487,599 bytes
   - SHA-256: bcabaf3f21d924a329f96d4082026342d82a3b5c1c3d989cb2553fe6880e58b1

Highlights in v0.1.183:
- Fixed Picture-in-Picture auto-enter remaining active after sign-out, released WifiTurboController on MainActivity teardown, and unwrapped Activity contexts safely across MainActivity, AppUpdater, and drama sharing.
- Tracked and destroyed popup Adsterra WebViews on dispose with a main-looper cleanup handler and switched native ad CTA text to theme onAccent contrast.
- Fixed SystemHealthChecker to measure CDN latency monotonically and report WARN instead of false-positive PASS on diagnostic exceptions.
- Prevented cancelled HybridDramaTranslator batch jobs from respawning and ensured concurrent disk persistence requests are never dropped.
- Made picked profile avatar JPEG writes atomic so failed compression never deletes the previous working avatar.

GitHub Release:
https://github.com/cozgams/AuraStream/releases/tag/v0.1.183
