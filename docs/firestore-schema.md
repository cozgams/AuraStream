# AuraStream Firestore Schema, Security Rules & Testing

This App Created by AAA. All rights reserved.

## 1. Database Target

- **Firebase Project ID:** `gen-lang-client-0344533483`
- **Firestore Database ID:** `ai-studio-android-aurastre-c6ec83e6-762d-46e2-b3a3-57cc9083f6ca`
  - Defined in `firebase.json` and `app/src/main/res/values/firebase_applet_config.xml` (`@string/firestore_database_id`).
  - **CRITICAL:** Always instantiate Firestore using `FirebaseFirestore.getInstance(context.getString(R.string.firestore_database_id))` (or `firestore.client(database_id=...)` in Admin SDK). Never target `(default)`.
- **Security Rules File:** `firestore.rules` (deployed and verified with `7/7` emulator tests passing).
- **Schema Blueprint:** `firebase-blueprint.json`.

## 2. Collections Overview

Top-level default-deny catch-all blocks any path not explicitly listed below.

### `/users/{userId}`
Owner-only playback, theme, routing, identity, Feed Preferences, and CC Layout Studio settings (`CloudUserSettings`).
- Access: `read`, `create`, `update`, `delete` restricted strictly to `isOwner(userId)` (which blocks unauthenticated, anonymous, and any `guest*`/`anon*` UIDs).
- Identity & extended optional fields: `uid` (required, immutable), `userId` (optional, immutable once set, `== userId`), `memberId` (`^AS-[A-Z0-9]{8}$`), `aiCcEnabled`, `blContentMode` (`HIDE`|`SHOW_LESS`|`OFF`), `hiddenTags` (<=40 non-empty strings), `dismissedVideoIds` (<=200 positive ints), `avatar` (empty or `preset:*` only — never device file paths), `avatarColor` (`#RRGGBB`), and `bio` (<=80 chars).
- Client optimization: update-first (`0` reads, `1` write), falling back to `set()` only on `NOT_FOUND`, with session SHA-256 payload dedup and automatic legacy-field fallback if live rules have not yet been redeployed.
- Account deletion: `CloudUserSyncRepository.deleteUserCloudData(uid)` deletes `/users/{uid}/api_keys/*`, `/users/{uid}/library/main`, and `/users/{uid}` cleanly.

### `/users/{userId}/api_keys/{keyId}`
Owner-only AES-GCM encrypted Gemini/Groq API key vault (`CloudApiKeyRecord`).
- Access: `get` (owner + valid ID), `list` (owner), `create`/`update`/`delete` (owner + valid ID).
- Key rules: `keyFingerprint` must be non-empty (client falls back to deterministic SHA-256 if blank). Plaintext API keys are never stored in Firestore.

### `/users/{userId}/library/main`
Owner-only synced library (`CloudUserLibrary`): likes, favs, watchLater, follows (positive integer lists), historyJson, remindersJson, collectionsJson, and `libraryUpdatedAtMs`.
- Client optimization: update-first with `NOT_FOUND -> set()` and session SHA-256 dedup (invalidated on error, deletion, or divergent remote snapshot).

### `/shared_subtitles/{subId}` (Personal Edition Only)
Shared English WebVTT subtitle cache (`SharedSubtitleRecord`).
- Client gating: strictly enabled only when `!GeminiApiKeyPool.currentIsPublicEdition()` (`com.aurastream.app`). Public Edition (`com.aurastream.publicapp`) never reads or writes this collection.
- Document ID regex: `^[1-9][0-9]{0,11}_[1-9][0-9]{0,4}$` (format `{videoId}_{epNum}`, e.g. `12345_1`).
- Required fields (strict allowlist):
  - `videoId`: `int` (`> 0`, matches ID prefix)
  - `epNum`: `int` (`> 0`, matches ID suffix)
  - `detectedLanguage`: `string` (`<= 64` UTF-8 bytes)
  - `vtt`: `string` (starts with `WEBVTT`, `<= 120,000` UTF-8 bytes)
  - `cueCount`: `int` (`1..2000`)
  - `createdBy`: `string` (`<= 128` bytes, must match `request.auth.uid` on create)
  - `createdAt`, `updatedAt`: `timestamp` (`<= request.time`)
- Access:
  - `get`: signed-in user with valid `subId`
  - `list`: disabled (`false`)
  - `create`: signed-in user with `createdBy == request.auth.uid`
  - `update`: owner-only (`existing.createdBy == request.auth.uid`), immutable `createdBy`/`videoId`/`epNum`/`createdAt`, `affectedKeys` restricted to `['detectedLanguage', 'vtt', 'cueCount', 'updatedAt']`
  - `delete`: owner-only (`existing.createdBy == request.auth.uid`)
- Client optimization: checks UTF-8 byte length (not UTF-16 `String.length`), persists backup hashes in `aura_cloud_cc_backup` (0 duplicate writes across restarts), and records a 7-day `remote_owned` TTL on `PERMISSION_DENIED`.

## 3. Running Local Firestore Rules Tests

`firebase.json` configures the local emulator at `127.0.0.1:8085`.

```bash
firebase emulators:exec --only firestore --project gen-lang-client-0344533483 "node --test firestore.test.js"
```

Always shut down any lingering emulator processes before running heavy Gradle/R8 release builds on memory-constrained machines.

## 4. Storage Limits & Notes

- Firebase Spark (free) tier: `1 GiB` total Firestore storage.
- Per-subtitle limit enforced by rules and client: `120,000` UTF-8 bytes (`~117 KB`) and `2,000` cues. Typical drama episodes are `5–15 KB`, allowing tens of thousands of episodes within the free tier.
- Remember: `string.size()` in Firestore Security Rules counts **UTF-8 bytes**, not UTF-16 characters.
