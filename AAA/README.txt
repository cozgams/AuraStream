AuraStream v0.1.240 (versionCode 340)
This App Created by AAA. All rights reserved.

Release Artifacts
1. AuraStream_v0.1.240_personal_release.apk (Ad-Free, com.aurastream.app)
   Size: 9,517,344 bytes
   SHA-256: 7b042a3f4bec8d8d6b530f332699fd31a1fd1b2d0c1fec2ef60e1709b7cf6126

2. AuraStream_v0.1.240_public_ads_release.apk (Adsterra, com.aurastream.publicapp)
   Size: 9,517,336 bytes
   SHA-256: 76f2997ba3f7b62276f3e7e862c3857b76e0d5810973deb862fa876da0665128

Signing Verification
- APK Signature Scheme v2: verified on both APKs
- Signer SHA-256: 8b70ca410a14ae4f3942ac59f010be7d80c8b2515d24e94877d9e1e771caa0a1
- DebugAppCheckProvider in R8 mapping: 0 on both APKs

Changes in v0.1.240
- Suppressed Android 8-16 Picture-in-Picture auto-enter (setAutoEnterEnabled and onUserLeaveHint) during Google Sign-In, external auth, and external Adsterra browser launches via a reactive AuraAdsManager.isExternalAdLaunchActiveFlow.
- Hardened Adsterra banner WebView against unsolicited non-gesture background popups and redirects (requiring isUserGesture / hasGesture before launching external offers) and fixed an atomic compareAndSet double-destroy race in onRenderProcessGone.
- Fixed a cloud sync sign-out race in AuraViewModelCloudSync by synchronizing collector setup on Main.immediate with cancellation checks, and guarded cloud playbackSpeed against non-finite Double.NaN crashes in ExoPlayer.
- Aligned firestore.rules optional ccTextScale max bound to 2.00 to match VoiceSubtitleEngine.MAX_CC_TEXT_SCALE.
- Added R8 keep rules for Jetpack Credential Manager CredentialProvider and Google ID classes to protect release Google Sign-In, and cleaned up unused imports in HomePlayerMedia.
- Added unit tests for external-ad PiP suppression flow and non-finite cloud playbackSpeed safety (100% pass across both Personal and Public editions).

Download / Release Page
https://github.com/cozgams/AuraStream/releases/tag/v0.1.240

Checksum Verification
Verify included files with:
  sha256sum -c SHA256SUMS.txt
