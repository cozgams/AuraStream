AuraStream v0.1.207 (versionCode 307) Release Bundle
This App Created by AAA. All rights reserved.

Included Artifacts (Strictly Two Release APKs):
1. AuraStream_v0.1.207_personal_release.apk
   - Edition: Personal (Ad-Free)
   - Package ID: com.aurastream.app
   - Size: 9,326,364 bytes

2. AuraStream_v0.1.207_public_ads_release.apk
   - Edition: Public Ads (Adsterra)
   - Package ID: com.aurastream.publicapp
   - Size: 9,326,472 bytes

3. SHA256SUMS.txt
   - SHA-256 verification checksums for both release APKs.

4. README.txt
   - Release notes and artifact verification summary.

What's New in v0.1.207:
- Returning Google Auto-Attach & Cloud Restore Polish: Automatically recovers returning Google Firebase Auth UIDs on startup via Credential Manager so encrypted API keys and preferences sync seamlessly across logins and devices, and backfills onboarding completion when cloud keys restore.
- Safer Multi-Key Import & Secret Redaction: Filters pasted Authorization/Bearer prefixes when adding multiple Gemini or Groq API keys without false format errors, redacts Bearer headers from logs and error reports, and supports decimal Retry-After cooldown headers.
- Cleaner Groq Whisper Captions & Error Recovery: Guards empty audio chunks, filters common Whisper silence/background-music hallucination segments using compression ratio and no-speech probability thresholds, and automatically clears stale error-only CC states when keys are restored, added, enabled, or verified.
- Clearer Edition & Auth Gating UI: Surfaces accurate error states and dynamic API key CTA labels in the More sheet, displays a Cloud Synced indicator for signed-in Google accounts in the API Key Manager, and adds a multi-key failover paste hint in first-time onboarding.
