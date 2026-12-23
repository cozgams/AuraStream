AuraStream v0.1.271 (versionCode 371)
This App Created by AAA. All rights reserved.

Included Signed Release APKs (strictly two APKs):
1. AuraStream_v0.1.271_personal_release.apk
   Package: com.aurastream.app (Personal Edition, Ad-Free)
   Size: 9,677,864 bytes
2. AuraStream_v0.1.271_public_ads_release.apk
   Package: com.aurastream.publicapp (Public Edition, Ads Enabled)
   Size: 9,677,868 bytes

Included Verification File:
- SHA256SUMS.txt

Signing Certificate SHA-256:
8b70ca410a14ae4f3942ac59f010be7d80c8b2515d24e94877d9e1e771caa0a1

Release Notes (v0.1.271):
- Fixed empty tag detail screens (such as #Island returning 0 dramas) by preserving raw upstream tag slugs, adding reverseTagLookup, falling back to /api/tags and /api/search when /api/videos?tag returns an empty list, and matching normalized genre labels locally.
- Fixed singular "1 Episodes" grammar across Official Charts, Community linked series cards, Episodes sheet, Related tab, Downloads storage card, and TagDetail subtitle.
- Fixed raw pinyin and awkward tag leaks across Official Charts, Search, and Related tab: 大男主 / Great Lord Master -> Male Lead, 娱乐圈 / Yu Le Quan -> Entertainment, ntr -> NTR, 大女主 / Strong Female Lead -> Female Lead, plus common missing tags.
- Improved Curated Anthologies and chart title translations (Top-Rated, Original Hits, Family Drama, Supernatural Stories, AI Short Drama Collection) and normalized AIShort spacing.
- Removed stray short pinyin lines beneath the untranslated Chinese notice on Community Thread detail pages.
- Deduplicated the full Watch History list in ProfileListsScreen by both ID and normalized lowercase title.
- Fixed a startup offline verification race in AuraViewModel so concurrent hasOfflineSubtitles=true updates are never reverted back to false.
- Verified APK Signature Scheme v2 on both APKs with zero DebugAppCheckProvider references in DEX and 375/375 tests passing on both Personal and Public editions.
