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
  await assertFails(unauthDb.collection("shared_subtitles").doc("12345_1_en").get());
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

test("deprecated shared_subtitles path is denied by default-deny rules (local-only subtitles)", async () => {
  const aliceDb = testEnv.authenticatedContext(ALICE_UID).firestore();
  const subRef = aliceDb.collection("shared_subtitles").doc("12345_1_en");
  await assertFails(subRef.get());
  await assertFails(subRef.set({ videoId: 12345, epNum: 1, vtt: "WEBVTT\n\n" }));
  await assertFails(aliceDb.collection("shared_subtitles").get());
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

