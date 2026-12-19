AuraStream v0.1.222 Android Release Bundle
=====================================

This App Created by AAA. All rights reserved.

Included APKs (Strictly Two Release APKs):
1. AuraStream_v0.1.222_personal_release.apk
   - Edition: Personal Edition (Ad-Free)
   - Package ID: com.aurastream.app
   - Exact Size: 9,377,800 bytes
   - SHA-256: 17056edff613fc40e5018e595f276d246615d6407d2b903594bdbb309fdd3775

2. AuraStream_v0.1.222_public_ads_release.apk
   - Edition: Public Edition (Adsterra Ads)
   - Package ID: com.aurastream.publicapp
   - Exact Size: 9,377,828 bytes
   - SHA-256: e42e25199e0ef920cdf45dd39748b30f06549acda073382ffd275b9ac2f45783

Release Highlights (v0.1.222):
- Full Structured Concurrency Cleanup: replaced all remaining runCatching blocks wrapping suspend calls (mirror discovery, HLS auxiliary media downloads, opportunistic discovery blending, and TextureView letterbox frame scanning) with runSuspendCatching so CancellationException always propagates cleanly.
- Public Edition Ad & Custom Tabs Hardening: exempted external banner Smartlink launches from triggering App Lock or Welcome-Back Ads on return, added onBindingDied and onNullBinding recovery to the Chrome Custom Tabs service connection, added an offline network guard to reopenSponsorOfferFromGate(), and made external ad launch timing deterministic.
- UI & Compiler Polish: eliminated the remaining VoiceSubtitleEngine Kotlin compiler warning, fixed Light Mode status and navigation bar icon contrast during the Forced Ad Break overlay, removed the stray backdrop ripple flash on the Forced Ad Break click-blocker, and keyed Account Editor sheet state cleanly by active account.

Official GitHub Release:
https://github.com/cozgams/AuraStream/releases/tag/v0.1.222

This App Created by AAA. All rights reserved.
