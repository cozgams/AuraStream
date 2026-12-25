AuraStream v0.1.296 (versionCode 396)
This App Created by AAA. All rights reserved.

Included Signed Release APKs (strictly two APKs):
1. AuraStream_v0.1.296_personal_release.apk
   Package: com.aurastream.app (Personal Edition, Ad-Free)
   Size: 23,811,556 bytes
2. AuraStream_v0.1.296_public_ads_release.apk
   Package: com.aurastream.publicapp (Public Edition, Ads Enabled)
   Size: 23,811,580 bytes

Included Verification File:
- SHA256SUMS.txt

Signing Certificate SHA-256:
8b70ca410a14ae4f3942ac59f010be7d80c8b2515d24e94877d9e1e771caa0a1

Release Notes (v0.1.296):
- Fixed Swallowed CancellationException in VoiceSubtitleEngine: Non-timeout CancellationException is now rethrown immediately in the chunk worker retry loop so swiping away, cancelling CC, or importing a subtitle file stops cleanly without logging false errors or clearing chunk cues.
- Fixed App Check Cancelled Task Stall: Added addOnCanceledListener to AppCheckInit.refreshAppCheckTokenNow so cancelled token tasks resume immediately instead of stalling until the outer timeout.
- Clean Fresh-Device Backup Rules: Excluded aura_cloud_cc_backup.xml and aura_builtin_cc_cache.xml in backup_rules.xml and data_extraction_rules.xml so restores never copy stale CC cache or backup ledger flags without local .vtt files.
- Included from v0.1.295: Shared Cloud CC cache (/shared_subtitles) with persistent auto-backup ledger strictly for Personal Edition, and manual .vtt/.srt subtitle import in the player More sheet for both editions.
- Verification: APK Signature Scheme v2 verified on both APKs with zero DebugAppCheckProvider DEX hits, and 401/401 Personal + 401/401 Public unit tests passing.
