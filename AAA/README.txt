AuraStream v0.1.278 (versionCode 378)
This App Created by AAA. All rights reserved.

Included Signed Release APKs (strictly two APKs):
1. AuraStream_v0.1.278_personal_release.apk
   Package: com.aurastream.app (Personal Edition, Ad-Free)
   Size: 9,704,420 bytes
2. AuraStream_v0.1.278_public_ads_release.apk
   Package: com.aurastream.publicapp (Public Edition, Ads Enabled)
   Size: 9,704,356 bytes

Included Verification File:
- SHA256SUMS.txt

Signing Certificate SHA-256:
8b70ca410a14ae4f3942ac59f010be7d80c8b2515d24e94877d9e1e771caa0a1

Release Notes (v0.1.278):
- Gated stream preparation, playWhenReady sync, pending codec recovery, and keepScreenOn in HomeDramaPlayerPage on active foreground state (shouldPreparePlayerStream / shouldPlayPlayerNow) so async stream URLs arriving after ON_STOP never allocate MediaCodec instances or start audio playback in the background.
- Gated CcLayoutEditorScreen preview stream preparation and playWhenReady sync on isEditorForeground so backgrounded preview URL resolutions cannot start playback or wake hardware decoders.
- Fixed a same-frame forced-ad and App Lock race in HomeFeedScreen.suspendPlayerCodecsForBackground so PiP and background resume consistently preserve prior playback state after an ad break or unlock.
- Hardened .github/workflows/release.yml to always pass the active keystore SHA-256 via -PaurastreamReleaseCertSha256 across all signing modes and enforce APK Signature Scheme v2 plus zero DebugAppCheckProvider DEX references on both release APKs.
- Removed the unused LocalConfiguration import from HomePlayerOverlayLayer and aligned README.md strictly with shipped capabilities.
- Verified APK Signature Scheme v2 on both APKs with zero DebugAppCheckProvider references in DEX and 384/384 unit tests passing on both Personal and Public editions.
