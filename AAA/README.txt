AuraStream v0.1.281 (versionCode 381)
This App Created by AAA. All rights reserved.

Included Signed Release APKs (strictly two APKs):
1. AuraStream_v0.1.281_personal_release.apk
   Package: com.aurastream.app (Personal Edition, Ad-Free)
   Size: 9,720,956 bytes
2. AuraStream_v0.1.281_public_ads_release.apk
   Package: com.aurastream.publicapp (Public Edition, Ads Enabled)
   Size: 9,720,900 bytes

Included Verification File:
- SHA256SUMS.txt

Signing Certificate SHA-256:
8b70ca410a14ae4f3942ac59f010be7d80c8b2515d24e94877d9e1e771caa0a1

Release Notes (v0.1.281):
- Enabled live zero-API-key, zero-Firebase-quota batched online English translation in HybridDramaTranslator (primary Google Translate batch endpoint with fallback providers, cooldown protection, multi-paragraph preservation, and persistent disk caching) so drama titles, synopses, and Community Threads translate into clean English instead of raw Pinyin or "Chinese Article #XXXX / Translation unavailable offline".
- Added rawTitle, rawDescription, rawDesc, and rawContent fields on VideoCard, Detail, and PostItem so live translation deltas patch the exact matching item without cross-post collisions or placeholder regressions.
- Expanded DramaTranslator genre/tag glossary and aliases (Elopement, Short Story, Father & Daughter, Brother & Sister, Sister & Brother, Teacher & Student, Taboo Family, Younger Partner, Older Partner, Crime, J-Drama, Widow, Grocery Store, College Student, Girlfriend, Heroine).
- Improved Community Thread & Card UX with live "Translating thread to English..." indicators, a 48dp Retry Translation button when offline, formatted tag labels, and direct tag metadata resolution when tapping Community tags.
- Fixed Light Mode contrast bug across Tags Directory ("Genre & Trope Matrix"), Search Popular Genres, EmptyStateBox, Downloads engine badge, and Profile Release Reminders where accentSoft.copy(alpha = 0.55f..0.75f) produced overly dark blue fills instead of subtle tinted pills.
- Removed AAA/*.zip from .gitignore so AuraStream_v0.1.281_release.zip is visible in the AAA folder inside AI Studio File Explorer.
- Verified APK Signature Scheme v2 on both APKs with zero DebugAppCheckProvider references in DEX and 387/387 unit tests passing on both Personal and Public editions.
