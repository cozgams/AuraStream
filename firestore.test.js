const {
  initializeTestEnvironment,
  assertFails,
  assertSucceeds,
} = require("@firebase/rules-unit-testing");
const { test, before, after, beforeEach } = require("node:test");
const assert = require("node:assert/strict");
const fs = require("node:fs");

const PROJECT_ID = process.env.GCP_PROJECT || "demo-no-project";
const ALICE_UID = "alice_uid_01";
const BOB_UID = "bob_uid_02";
const [emulatorHost, emulatorPortStr] = (
  process.env.FIRESTORE_EMULATOR_HOST || "127.0.0.1:8085"
).split(":");
const emulatorPort = parseInt(emulatorPortStr, 10);

let testEnv;

function validUserProfile(uid, ts = new Date(Date.now() - 10000)) {
  return {
    uid,
    email: "owner@example.com",
    displayName: "Aura Owner",
    routingMode: "AUTO",
    ccEnabled: true,
    ccTextSize: "MEDIUM",
    ccStyle: "STUDIO",
    ccPosX: 0.5,
    ccPosY: 0.78,
    playbackSpeed: 1.0,
    streamQualityMode: "AUTO",
    downloadQuality: "HD",
    themePreference: "SYSTEM",
    accentColor: "BLUE",
    autoSkipIntroSec: 0,
    fullEpisodePreCache: true,
    nextEpisodePreload: true,
    stopAfterOneEp: false,
    loopSingleEpisode: false,
    muteOnStartup: false,
    pictureInPictureEnabled: true,
    wifiOnlyDownload: false,
    autoDownloadNext: false,
    autoDeleteWatched: false,
    videoScaleMode: "FIT",
    onboardingCompleted: true,
    createdAt: ts,
    updatedAt: ts,
  };
}

function validApiKey(userId, ts = new Date(Date.now() - 10000)) {
  return {
    userId,
    label: "Groq Main",
    provider: "GROQ",
    encryptedPayload: "cv1:base64payloadhere",
    maskedPreview: "gsk_ab••••yz99",
    keyFingerprint: "fp1234567890abcdef123456",
    enabled: true,
    addedAtMs: 1734500000000,
    createdAt: ts,
    updatedAt: ts,
  };
}

before(async () => {
  const rules = fs.readFileSync("./firestore.rules", "utf8");
  testEnv = await initializeTestEnvironment({
    projectId: PROJECT_ID,
    firestore: {
      rules,
      host: emulatorHost,
      port: emulatorPort,
    },
  });
});

after(async () => {
  if (testEnv) await testEnv.cleanup();
});

beforeEach(async () => {
  if (testEnv) await testEnv.clearFirestore();
});

test("unauthenticated read and write are denied on user profiles and api_keys", async () => {
  const unauthDb = testEnv.unauthenticatedContext().firestore();
  await assertFails(unauthDb.collection("users").doc(ALICE_UID).get());
  await assertFails(
    unauthDb.collection("users").doc(ALICE_UID).set(validUserProfile(ALICE_UID))
  );
  await assertFails(
    unauthDb.collection("users").doc(ALICE_UID).collection("api_keys").get()
  );
  await assertFails(
    unauthDb
      .collection("users")
      .doc(ALICE_UID)
      .collection("api_keys")
      .doc("key_01")
      .set(validApiKey(ALICE_UID))
  );
  await assertFails(unauthDb.collection("shared_subtitles").doc("12345_1").get());
});

test("owner can create, read, partially update, list, and delete own profile and api_keys", async () => {
  const aliceDb = testEnv.authenticatedContext(ALICE_UID).firestore();
  const profileRef = aliceDb.collection("users").doc(ALICE_UID);

  await assertSucceeds(profileRef.set(validUserProfile(ALICE_UID)));
  const snap = await assertSucceeds(profileRef.get());
  assert.equal(snap.data().uid, ALICE_UID);

  await assertSucceeds(
    profileRef.update({
      ccPosX: 0.42,
      ccPosY: 0.65,
      updatedAt: new Date(Date.now() - 1000),
    })
  );

  // Listing empty subcollection succeeds
  const keysCol = profileRef.collection("api_keys");
  await assertSucceeds(keysCol.get());

  const keyRef = keysCol.doc("key_01");
  await assertSucceeds(keyRef.set(validApiKey(ALICE_UID)));
  const keyList = await assertSucceeds(keysCol.get());
  assert.equal(keyList.size, 1);

  await assertSucceeds(
    keyRef.update({
      label: "Groq Backup",
      enabled: false,
      updatedAt: new Date(Date.now() - 1000),
    })
  );

  await assertSucceeds(keyRef.delete());
  await assertSucceeds(profileRef.delete());
});

test("cross-user reads, writes, queries, and deletes are rejected", async () => {
  await testEnv.withSecurityRulesDisabled(async (ctx) => {
    const adminDb = ctx.firestore();
    await adminDb.collection("users").doc(ALICE_UID).set(validUserProfile(ALICE_UID));
    await adminDb
      .collection("users")
      .doc(ALICE_UID)
      .collection("api_keys")
      .doc("key_01")
      .set(validApiKey(ALICE_UID));
  });

  const bobDb = testEnv.authenticatedContext(BOB_UID).firestore();
  await assertFails(bobDb.collection("users").doc(ALICE_UID).get());
  await assertFails(
    bobDb.collection("users").doc(ALICE_UID).set(validUserProfile(ALICE_UID))
  );
  await assertFails(
    bobDb.collection("users").doc(ALICE_UID).collection("api_keys").get()
  );
  await assertFails(
    bobDb
      .collection("users")
      .doc(ALICE_UID)
      .collection("api_keys")
      .doc("key_02")
      .set(validApiKey(ALICE_UID))
  );
  await assertFails(
    bobDb
      .collection("users")
      .doc(ALICE_UID)
      .collection("api_keys")
      .doc("key_01")
      .delete()
  );
});

function validSharedSubtitle(createdBy, videoId = 12345, epNum = 1, ts = new Date(Date.now() - 10000)) {
  return {
    videoId,
    epNum,
    detectedLanguage: "Chinese",
    vtt: "WEBVTT\nNOTE EngineVersion: 2\n\n1\n00:00:00.500 --> 00:00:02.000\nHello world\n\n",
    cueCount: 1,
    createdBy,
    createdAt: ts,
    updatedAt: ts,
  };
}

test("shared_subtitles allows signed-in get/create, blocks list/unauth/invalid IDs, and restricts update/delete to owner", async () => {
  const unauthDb = testEnv.unauthenticatedContext().firestore();
  const aliceDb = testEnv.authenticatedContext(ALICE_UID).firestore();
  const bobDb = testEnv.authenticatedContext(BOB_UID).firestore();
  const subRef = aliceDb.collection("shared_subtitles").doc("12345_1");

  // Unauthenticated denied
  await assertFails(unauthDb.collection("shared_subtitles").doc("12345_1").get());
  await assertFails(unauthDb.collection("shared_subtitles").doc("12345_1").set(validSharedSubtitle(ALICE_UID)));

  // Collection listing denied to prevent scraping
  await assertFails(aliceDb.collection("shared_subtitles").get());

  // Invalid docId or mismatched videoId/epNum denied
  await assertFails(aliceDb.collection("shared_subtitles").doc("12345_1_en").set(validSharedSubtitle(ALICE_UID)));
  await assertFails(aliceDb.collection("shared_subtitles").doc("0_1").set(validSharedSubtitle(ALICE_UID, 0, 1)));
  await assertFails(aliceDb.collection("shared_subtitles").doc("12345_2").set(validSharedSubtitle(ALICE_UID, 12345, 1)));

  // Non-WEBVTT or mismatched createdBy denied
  await assertFails(subRef.set({ ...validSharedSubtitle(ALICE_UID), vtt: "NOT VTT DATA" }));
  await assertFails(subRef.set({ ...validSharedSubtitle(BOB_UID) }));
  await assertFails(subRef.set({ ...validSharedSubtitle(ALICE_UID), cueCount: 0 }));

  // Owner creates and reads shared subtitle
  await assertSucceeds(subRef.set(validSharedSubtitle(ALICE_UID)));
  const aliceSnap = await assertSucceeds(subRef.get());
  assert.equal(aliceSnap.data().createdBy, ALICE_UID);

  // Another signed-in user can download shared subtitle (zero AI quota), but cannot overwrite or delete
  const bobSubRef = bobDb.collection("shared_subtitles").doc("12345_1");
  const bobSnap = await assertSucceeds(bobSubRef.get());
  assert.equal(bobSnap.data().cueCount, 1);
  await assertFails(bobSubRef.update({ cueCount: 2, updatedAt: new Date(Date.now() - 500) }));
  await assertFails(bobSubRef.delete());

  // Owner can update allowed fields only and delete
  await assertSucceeds(
    subRef.update({
      detectedLanguage: "English",
      vtt: "WEBVTT\n\n1\n00:00:00.500 --> 00:00:02.500\nUpdated line\n\n",
      cueCount: 1,
      updatedAt: new Date(Date.now() - 500),
    })
  );
  await assertFails(
    subRef.update({
      createdBy: BOB_UID,
      updatedAt: new Date(Date.now() - 400),
    })
  );
  await assertSucceeds(subRef.delete());
});

test("schema rules block extra fields, @DocumentId leakage, bad enums, future timestamps, and createdAt mutations", async () => {
  const aliceDb = testEnv.authenticatedContext(ALICE_UID).firestore();
  const profileRef = aliceDb.collection("users").doc(ALICE_UID);

  // Unknown top-level collection rejected
  await assertFails(
    aliceDb.collection("public_secrets").doc("x").set({ hello: "world" })
  );

  // Extra field rejected
  await assertFails(
    profileRef.set({ ...validUserProfile(ALICE_UID), isAdmin: true })
  );

  // Invalid routingMode rejected
  await assertFails(
    profileRef.set({ ...validUserProfile(ALICE_UID), routingMode: "UNKNOWN" })
  );

  // Out-of-bounds ccPosY rejected
  await assertFails(
    profileRef.set({ ...validUserProfile(ALICE_UID), ccPosY: 2.5 })
  );

  // Future timestamp rejected
  await assertFails(
    profileRef.set({
      ...validUserProfile(ALICE_UID),
      updatedAt: new Date(Date.now() + 60000),
    })
  );

  // @DocumentId `id` key leakage rejected on create
  await assertFails(
    profileRef
      .collection("api_keys")
      .doc("key_bad")
      .set({ ...validApiKey(ALICE_UID), id: "key_bad" })
  );

  // Invalid provider rejected
  await assertFails(
    profileRef
      .collection("api_keys")
      .doc("key_bad2")
      .set({ ...validApiKey(ALICE_UID), provider: "OPENAI" })
  );

  // Valid create, then reject createdAt mutation on update
  await assertSucceeds(profileRef.set(validUserProfile(ALICE_UID)));
  // Optional CC Layout Studio fields bounds validation
  await assertSucceeds(
    profileRef.update({
      ccTextScale: 1.25,
      ccBgOpacity: 1.0,
      ccPosXLandscape: 0.5,
      ccPosYLandscape: 0.86,
      updatedAt: new Date(Date.now() - 400),
    })
  );
  await assertFails(
    profileRef.update({
      ccBgOpacity: 1.5,
      updatedAt: new Date(Date.now() - 350),
    })
  );
  await assertFails(
    profileRef.update({
      ccPosXLandscape: -0.1,
      updatedAt: new Date(Date.now() - 320),
    })
  );
  await assertFails(
    profileRef.update({
      ccTextScale: 2.5,
      updatedAt: new Date(Date.now() - 300),
    })
  );
  await assertFails(
    profileRef.update({
      ccTextScale: 0.4,
      updatedAt: new Date(Date.now() - 250),
    })
  );
  await assertFails(
    profileRef.update({
      ccTextScale: "large",
      updatedAt: new Date(Date.now() - 200),
    })
  );

  await assertFails(
    profileRef.update({
      createdAt: new Date(Date.now() - 500),
      updatedAt: new Date(Date.now() - 500),
    })
  );
});

function validUserLibrary(userId, ts = new Date(Date.now() - 10000)) {
  return {
    userId,
    likes: [101, 202],
    favs: [101, 303],
    watchLater: [404],
    follows: [55],
    historyJson: JSON.stringify([{ id: 101, ep: 3, t: 45, dur: 90, at: 1734500000000 }]),
    remindersJson: JSON.stringify([{ videoId: 101, title: "Secret Heir", lastKnownEpisodeCount: 12, latestSeenEpisodeCount: 3 }]),
    collectionsJson: JSON.stringify([{ id: "col_weekend", name: "Weekend Binge", videoIds: [101, 303] }]),
    libraryUpdatedAtMs: 1734500000000,
    createdAt: ts,
    updatedAt: ts,
  };
}

test("user library enforces owner-only access, main docId, schema bounds, and immutable createdAt", async () => {
  const unauthDb = testEnv.unauthenticatedContext().firestore();
  const aliceDb = testEnv.authenticatedContext(ALICE_UID).firestore();
  const bobDb = testEnv.authenticatedContext(BOB_UID).firestore();
  const libRef = aliceDb.collection("users").doc(ALICE_UID).collection("library").doc("main");

  // Unauthenticated denied
  await assertFails(
    unauthDb.collection("users").doc(ALICE_UID).collection("library").doc("main").get()
  );
  await assertFails(
    unauthDb
      .collection("users")
      .doc(ALICE_UID)
      .collection("library")
      .doc("main")
      .set(validUserLibrary(ALICE_UID))
  );

  // Wrong docId denied even for owner
  await assertFails(
    aliceDb
      .collection("users")
      .doc(ALICE_UID)
      .collection("library")
      .doc("other")
      .set(validUserLibrary(ALICE_UID))
  );

  // Extra field rejected
  await assertFails(
    libRef.set({ ...validUserLibrary(ALICE_UID), extraFlag: true })
  );

  // Oversized likes array (> 1000) rejected
  await assertFails(
    libRef.set({
      ...validUserLibrary(ALICE_UID),
      likes: Array.from({ length: 1001 }, (_, i) => i + 1),
    })
  );

  // Future timestamp rejected
  await assertFails(
    libRef.set({
      ...validUserLibrary(ALICE_UID),
      updatedAt: new Date(Date.now() + 60000),
    })
  );

  // Valid create, read, and update succeed for owner
  await assertSucceeds(libRef.set(validUserLibrary(ALICE_UID)));
  const snap = await assertSucceeds(libRef.get());
  assert.equal(snap.data().userId, ALICE_UID);
  assert.deepEqual(snap.data().favs, [101, 303]);

  await assertSucceeds(
    libRef.update({
      favs: [101, 303, 505],
      collectionsJson: JSON.stringify([
        { id: "col_weekend", name: "Weekend Binge", videoIds: [101, 303, 505] },
      ]),
      libraryUpdatedAtMs: 1734500005000,
      updatedAt: new Date(Date.now() - 1000),
    })
  );

  // Immutable createdAt enforced on update
  await assertFails(
    libRef.update({
      createdAt: new Date(Date.now() - 500),
      updatedAt: new Date(Date.now() - 500),
    })
  );

  // Cross-user read, write, and delete denied
  const bobLibRef = bobDb.collection("users").doc(ALICE_UID).collection("library").doc("main");
  await assertFails(bobLibRef.get());
  await assertFails(bobLibRef.set(validUserLibrary(ALICE_UID)));
  await assertFails(bobLibRef.delete());

  // Owner can delete own library doc
  await assertSucceeds(libRef.delete());
});

test("hardened rules reject missing required fields, immutable key mutations, bad list item types, invalid api_key IDs, and out-of-range autoSkipIntroSec", async () => {
  const aliceDb = testEnv.authenticatedContext(ALICE_UID).firestore();
  const profileRef = aliceDb.collection("users").doc(ALICE_UID);
  const keysCol = profileRef.collection("api_keys");
  const libRef = profileRef.collection("library").doc("main");

  // Missing required field on create rejected across all 3 collections
  const incompleteProfile = { ...validUserProfile(ALICE_UID) };
  delete incompleteProfile.routingMode;
  await assertFails(profileRef.set(incompleteProfile));

  const incompleteKey = { ...validApiKey(ALICE_UID) };
  delete incompleteKey.keyFingerprint;
  await assertFails(keysCol.doc("key_missing_fp").set(incompleteKey));

  const incompleteLib = { ...validUserLibrary(ALICE_UID) };
  delete incompleteLib.historyJson;
  await assertFails(libRef.set(incompleteLib));

  // autoSkipIntroSec bounds: 90 allowed, 91 and -1 rejected
  await assertFails(
    profileRef.set({ ...validUserProfile(ALICE_UID), autoSkipIntroSec: 91 })
  );
  await assertFails(
    profileRef.set({ ...validUserProfile(ALICE_UID), autoSkipIntroSec: -1 })
  );
  await assertSucceeds(
    profileRef.set({ ...validUserProfile(ALICE_UID), autoSkipIntroSec: 90 })
  );

  // Immutable uid mutation rejected on update
  await assertFails(
    profileRef.update({
      uid: BOB_UID,
      updatedAt: new Date(Date.now() - 500),
    })
  );

  // Invalid api_keys doc ID rejected on get, create, and delete; list still allowed
  const badKeyRef = keysCol.doc("bad id!");
  await assertFails(badKeyRef.get());
  await assertFails(badKeyRef.set(validApiKey(ALICE_UID)));
  await assertFails(badKeyRef.delete());
  await assertSucceeds(keysCol.get());

  // Valid api_key create, then immutable keyFingerprint / userId mutations rejected on update
  const goodKeyRef = keysCol.doc("key_good_01");
  await assertSucceeds(goodKeyRef.set(validApiKey(ALICE_UID)));
  await assertFails(
    goodKeyRef.update({
      keyFingerprint: "different_fp_123456",
      updatedAt: new Date(Date.now() - 500),
    })
  );
  await assertFails(
    goodKeyRef.update({
      userId: BOB_UID,
      updatedAt: new Date(Date.now() - 500),
    })
  );
  await assertSucceeds(
    goodKeyRef.update({
      label: "Updated Label",
      updatedAt: new Date(Date.now() - 400),
    })
  );

  // Non-integer and non-positive values in library ID lists rejected
  await assertFails(
    libRef.set({ ...validUserLibrary(ALICE_UID), likes: ["not-an-int"] })
  );
  await assertFails(
    libRef.set({ ...validUserLibrary(ALICE_UID), favs: [-5] })
  );
  await assertFails(
    libRef.set({ ...validUserLibrary(ALICE_UID), watchLater: [0] })
  );
  await assertFails(
    libRef.set({ ...validUserLibrary(ALICE_UID), follows: [10, "bad"] })
  );
  await assertSucceeds(
    libRef.set({ ...validUserLibrary(ALICE_UID), likes: [], favs: [1], watchLater: [], follows: [] })
  );
  await assertFails(
    libRef.update({
      userId: BOB_UID,
      updatedAt: new Date(Date.now() - 400),
    })
  );
});

test("hardened rules enforce shared_subtitles VTT/language/timestamps, profile enums, api_key immutability, and mid-list checks", async () => {
  const aliceDb = testEnv.authenticatedContext(ALICE_UID).firestore();
  const profileRef = aliceDb.collection("users").doc(ALICE_UID);
  const keyRef = profileRef.collection("api_keys").doc("key_hardened_01");
  const libRef = profileRef.collection("library").doc("main");
  const subRef = aliceDb.collection("shared_subtitles").doc("54321_2");

  // shared_subtitles: empty/whitespace detectedLanguage and malformed WEBVTT header rejected
  await assertFails(
    subRef.set({ ...validSharedSubtitle(ALICE_UID, 54321, 2), detectedLanguage: "" })
  );
  await assertFails(
    subRef.set({ ...validSharedSubtitle(ALICE_UID, 54321, 2), detectedLanguage: "   \t\n" })
  );
  await assertFails(
    subRef.set({ ...validSharedSubtitle(ALICE_UID, 54321, 2), vtt: "WEBVTTgarbage\n\n1\n00:00:00.000 --> 00:00:01.000\nhi" })
  );
  await assertFails(
    subRef.set({
      ...validSharedSubtitle(ALICE_UID, 54321, 2),
      createdAt: new Date(Date.now() - 5000),
      updatedAt: new Date(Date.now() - 10000),
    })
  );
  await assertSucceeds(subRef.set(validSharedSubtitle(ALICE_UID, 54321, 2)));

  // Profile enum validation
  await assertFails(
    profileRef.set({ ...validUserProfile(ALICE_UID), streamQualityMode: "ULTRA_8K" })
  );
  await assertFails(
    profileRef.set({ ...validUserProfile(ALICE_UID), downloadQuality: "RAW_4K" })
  );
  await assertFails(
    profileRef.set({ ...validUserProfile(ALICE_UID), themePreference: "NEON" })
  );
  await assertFails(
    profileRef.set({ ...validUserProfile(ALICE_UID), accentColor: "MAGENTA" })
  );
  await assertFails(
    profileRef.set({ ...validUserProfile(ALICE_UID), videoScaleMode: "STRETCH" })
  );
  await assertSucceeds(
    profileRef.set({
      ...validUserProfile(ALICE_UID),
      streamQualityMode: "DATA_SAVER",
      downloadQuality: "HEVC",
      themePreference: "DARK",
      accentColor: "VIOLET",
      videoScaleMode: "SHORTS",
    })
  );

  // api_keys: cv1: prefix required and provider/addedAtMs immutable on update
  await assertFails(
    profileRef
      .collection("api_keys")
      .doc("key_bad_payload")
      .set({ ...validApiKey(ALICE_UID), encryptedPayload: "plain:secret" })
  );
  await assertSucceeds(keyRef.set(validApiKey(ALICE_UID)));
  await assertFails(
    keyRef.update({ provider: "GEMINI", updatedAt: new Date(Date.now() - 500) })
  );
  await assertFails(
    keyRef.update({ addedAtMs: 123456789, updatedAt: new Date(Date.now() - 500) })
  );

  // library: mid-list invalid elements rejected
  await assertFails(
    libRef.set({ ...validUserLibrary(ALICE_UID), likes: [1, 2, 0, 4, 5] })
  );
  await assertFails(
    libRef.set({ ...validUserLibrary(ALICE_UID), favs: [1, "bad", 3, 4] })
  );
  await assertFails(
    libRef.set({ ...validUserLibrary(ALICE_UID), watchLater: [1, 2, 3, 4, null, 6] })
  );
});

test("hardened rules reject anonymous auth, users/library listing, cue-less or out-of-range shared_subtitles, updatedAt rollbacks, and malformed api_keys", async () => {
  const anonDb = testEnv
    .authenticatedContext("anon_uid_01", {
      firebase: { sign_in_provider: "anonymous" },
    })
    .firestore();
  const aliceDb = testEnv.authenticatedContext(ALICE_UID).firestore();
  const profileRef = aliceDb.collection("users").doc(ALICE_UID);
  const keyRef = profileRef.collection("api_keys").doc("key_rollback_01");
  const libRef = profileRef.collection("library").doc("main");
  const subRef = aliceDb.collection("shared_subtitles").doc("54321_3");

  // Anonymous sign_in_provider denied across all 4 collections
  await assertFails(anonDb.collection("shared_subtitles").doc("54321_3").get());
  await assertFails(
    anonDb
      .collection("shared_subtitles")
      .doc("54321_3")
      .set(validSharedSubtitle("anon_uid_01", 54321, 3))
  );
  await assertFails(
    anonDb.collection("users").doc("anon_uid_01").set(validUserProfile("anon_uid_01"))
  );
  await assertFails(
    anonDb
      .collection("users")
      .doc("anon_uid_01")
      .collection("api_keys")
      .doc("k1")
      .set(validApiKey("anon_uid_01"))
  );
  await assertFails(
    anonDb
      .collection("users")
      .doc("anon_uid_01")
      .collection("library")
      .doc("main")
      .set(validUserLibrary("anon_uid_01"))
  );

  // Explicit list denied on users and library collections even for owner
  await assertFails(aliceDb.collection("users").get());
  await assertFails(profileRef.collection("library").get());

  // shared_subtitles: cue-less WEBVTT payloads rejected
  await assertFails(subRef.set({ ...validSharedSubtitle(ALICE_UID, 54321, 3), vtt: "WEBVTT" }));
  await assertFails(
    subRef.set({ ...validSharedSubtitle(ALICE_UID, 54321, 3), vtt: "WEBVTT\nNOTE header only\n" })
  );
  await assertFails(
    subRef.set({ ...validSharedSubtitle(ALICE_UID, 54321, 3), vtt: "WEBVTT\n00:00:00.000 -->" })
  );

  // shared_subtitles: videoId > 2147483647 and epNum > 5000 rejected
  await assertFails(
    aliceDb
      .collection("shared_subtitles")
      .doc("2147483648_1")
      .set(validSharedSubtitle(ALICE_UID, 2147483648, 1))
  );
  await assertFails(
    aliceDb
      .collection("shared_subtitles")
      .doc("12345_5001")
      .set(validSharedSubtitle(ALICE_UID, 12345, 5001))
  );

  // api_keys: non-Base64 encryptedPayload and blank keyFingerprint rejected; padded Base64 allowed
  await assertFails(
    profileRef
      .collection("api_keys")
      .doc("key_bad_b64_1")
      .set({ ...validApiKey(ALICE_UID), encryptedPayload: "cv1:not base64!!" })
  );
  await assertFails(
    profileRef
      .collection("api_keys")
      .doc("key_bad_b64_2")
      .set({ ...validApiKey(ALICE_UID), encryptedPayload: "cv1:abc_def-ghi" })
  );
  await assertFails(
    profileRef
      .collection("api_keys")
      .doc("key_bad_b64_3")
      .set({ ...validApiKey(ALICE_UID), encryptedPayload: "cv1:====" })
  );
  await assertFails(
    profileRef
      .collection("api_keys")
      .doc("key_blank_fp_1")
      .set({ ...validApiKey(ALICE_UID), keyFingerprint: "   " })
  );
  await assertFails(
    profileRef
      .collection("api_keys")
      .doc("key_blank_fp_2")
      .set({ ...validApiKey(ALICE_UID), keyFingerprint: "" })
  );
  await assertSucceeds(
    keyRef.set({ ...validApiKey(ALICE_UID), encryptedPayload: "cv1:YWJj+ZGVm/w==" })
  );

  // updatedAt rollback (< existing().updatedAt, even when > createdAt) rejected across all 4 collections
  const tCreate = new Date(Date.now() - 10000);
  const tForward = new Date(Date.now() - 2000);
  const tRollback = new Date(Date.now() - 5000);

  // 1) shared_subtitles
  await assertSucceeds(subRef.set(validSharedSubtitle(ALICE_UID, 54321, 3, tCreate)));
  await assertSucceeds(
    subRef.update({ detectedLanguage: "English", updatedAt: tForward })
  );
  await assertFails(
    subRef.update({ detectedLanguage: "Japanese", updatedAt: tRollback })
  );

  // 2) users
  await assertSucceeds(
    profileRef.set({
      ...validUserProfile(ALICE_UID, tCreate),
      routingMode: "CLOUDFLARE_FIRST",
    })
  );
  await assertSucceeds(profileRef.update({ ccPosX: 0.3, updatedAt: tForward }));
  await assertFails(profileRef.update({ ccPosX: 0.4, updatedAt: tRollback }));

  // 3) api_keys (re-create with explicit tCreate to test deterministic rollback window)
  const keyRollbackRef = profileRef.collection("api_keys").doc("key_rollback_02");
  await assertSucceeds(keyRollbackRef.set(validApiKey(ALICE_UID, tCreate)));
  await assertSucceeds(
    keyRollbackRef.update({ label: "Newer", updatedAt: tForward })
  );
  await assertFails(
    keyRollbackRef.update({ label: "Older", updatedAt: tRollback })
  );

  // 4) library
  await assertSucceeds(libRef.set(validUserLibrary(ALICE_UID, tCreate)));
  await assertSucceeds(
    libRef.update({ libraryUpdatedAtMs: 1734500001000, updatedAt: tForward })
  );
  await assertFails(
    libRef.update({ libraryUpdatedAtMs: 1734500002000, updatedAt: tRollback })
  );
});

test("hardened rules block guest/anon UIDs across all collections and validate upgraded user identity and preference fields", async () => {
  const guestDb = testEnv.authenticatedContext("guest_local").firestore();
  const guestPrefixedDb = testEnv.authenticatedContext("Guest_12345").firestore();
  const aliceDb = testEnv.authenticatedContext(ALICE_UID).firestore();
  const profileRef = aliceDb.collection("users").doc(ALICE_UID);

  // Guest UIDs denied across all 4 collections even when sign_in_provider is absent
  await assertFails(guestDb.collection("users").doc("guest_local").set(validUserProfile("guest_local")));
  await assertFails(guestDb.collection("users").doc("guest_local").get());
  await assertFails(
    guestDb.collection("users").doc("guest_local").collection("api_keys").doc("k1").set(validApiKey("guest_local"))
  );
  await assertFails(
    guestDb.collection("users").doc("guest_local").collection("library").doc("main").set(validUserLibrary("guest_local"))
  );
  await assertFails(
    guestDb.collection("shared_subtitles").doc("12345_1").set(validSharedSubtitle("guest_local", 12345, 1))
  );
  await assertFails(
    guestPrefixedDb.collection("users").doc("Guest_12345").set(validUserProfile("Guest_12345"))
  );

  // Valid upgraded optional fields succeed
  const t1 = new Date(Date.now() - 10000);
  const t2 = new Date(Date.now() - 2000);
  await assertSucceeds(
    profileRef.set({
      ...validUserProfile(ALICE_UID, t1),
      userId: ALICE_UID,
      memberId: "AS-7K4M9P2X",
      aiCcEnabled: false,
      blContentMode: "HIDE",
      hiddenTags: ["ntr", "恐怖"],
      dismissedVideoIds: [101, 202],
      avatar: "preset:studio",
      avatarColor: "#0EA5E9",
      bio: "Late night drama fan",
    })
  );

  // Valid partial update of new fields succeeds
  await assertSucceeds(
    profileRef.update({
      blContentMode: "SHOW_LESS",
      aiCcEnabled: true,
      avatar: "preset:cyber",
      avatarColor: "#2563EB",
      bio: "Updated bio",
      updatedAt: t2,
    })
  );

  // Invalid memberId, local file path in avatar, invalid blContentMode, or mutating userId rejected
  await assertFails(profileRef.update({ memberId: "GUEST-1234", updatedAt: new Date(Date.now() - 1000) }));
  await assertFails(profileRef.update({ avatar: "file:///data/user/0/avatar.jpg", updatedAt: new Date(Date.now() - 1000) }));
  await assertFails(profileRef.update({ blContentMode: "INVALID", updatedAt: new Date(Date.now() - 1000) }));
  await assertFails(profileRef.update({ userId: BOB_UID, updatedAt: new Date(Date.now() - 1000) }));
});



