const { describe, it, before, after, beforeEach } = require("node:test");
const assert = require("node:assert/strict");
const fs = require("node:fs");
const {
  initializeTestEnvironment,
  assertFails,
  assertSucceeds,
} = require("@firebase/rules-unit-testing");

const PROJECT_ID = "demo-no-project";
const DATABASE_ID = "ai-studio-android-aurastre-c6ec83e6-762d-46e2-b3a3-57cc9083f6ca";

let testEnv;

function validVaultPayload(uid, overrides = {}) {
  const now = new Date(Date.now() - 1000);
  return {
    userId: uid,
    displayName: "AAA Viewer",
    email: "aaa@example.com",
    themePreference: "LIGHT",
    accentColor: "BLUE",
    downloadQuality: "AUTO",
    baseLineUrl: "aura://node-alpha",
    autoSkipIntroSec: 0,
    audioSyncOffsetMs: 0,
    muteOnStartup: false,
    preferHevc: true,
    autoLine: true,
    stopAfterOneEp: false,
    streamQualityMode: "AUTO",
    likes: [101, 202],
    favs: [101],
    watchLater: [202],
    follows: [12],
    searchHist: ["Imperial"],
    createdAt: now,
    updatedAt: now,
    ...overrides,
  };
}

function validHistoryPayload(uid, videoId, overrides = {}) {
  const now = new Date(Date.now() - 1000);
  return {
    userId: uid,
    videoId,
    ep: 2,
    positionSec: 45,
    durationSec: 180,
    title: "Imperial Alliance",
    cover: "https://cdn.example.com/cover.jpg",
    episodeCount: 10,
    finished: true,
    createdAt: now,
    updatedAt: now,
    ...overrides,
  };
}

describe("AuraStream Firestore Security Rules", () => {
  before(async () => {
    testEnv = await initializeTestEnvironment({
      projectId: PROJECT_ID,
      firestore: {
        host: "127.0.0.1",
        port: 8085,
        rules: fs.readFileSync("firestore.rules", "utf8"),
      },
    });
  });

  after(async () => {
    if (testEnv) {
      await testEnv.cleanup();
    }
  });

  beforeEach(async () => {
    await testEnv.clearFirestore();
  });

  it("denies unauthenticated read and write on user vault and history", async () => {
    const unauthDb = testEnv.unauthenticatedContext().firestore(DATABASE_ID);
    await assertFails(unauthDb.collection("users").doc("alice").get());
    await assertFails(
      unauthDb.collection("users").doc("alice").set(validVaultPayload("alice"))
    );
    await assertFails(
      unauthDb
        .collection("users")
        .doc("alice")
        .collection("watchHistory")
        .doc("10769")
        .get()
    );
  });

  it("allows owner to create, read, and update their own UserVault including multi-key Gemini pool", async () => {
    const aliceDb = testEnv.authenticatedContext("alice").firestore(DATABASE_ID);
    const ref = aliceDb.collection("users").doc("alice");

    await assertSucceeds(ref.set(validVaultPayload("alice")));
    await assertSucceeds(ref.get());
    await assertSucceeds(
      ref.update({
        favs: [101, 303],
        themePreference: "DARK",
        stopAfterOneEp: true,
        streamQualityMode: "DATA_SAVER",
        userGeminiApiKey: "obf1:3031323334",
        userGeminiApiKeys: ["obf1:3031323334", "obf1:4142434445"],
        apiKeyPromptDismissed: true,
        updatedAt: new Date(Date.now() - 500),
      })
    );
  });

  it("supports legacy vault docs without optional fields and rejects invalid streamQualityMode, stopAfterOneEp, or oversized userGeminiApiKeys", async () => {
    const aliceDb = testEnv.authenticatedContext("alice").firestore(DATABASE_ID);
    const ref = aliceDb.collection("users").doc("alice");

    const legacyPayload = validVaultPayload("alice");
    delete legacyPayload.stopAfterOneEp;
    delete legacyPayload.streamQualityMode;
    await assertSucceeds(ref.set(legacyPayload));

    await assertFails(
      ref.update({
        streamQualityMode: "ULTRA_8K",
        updatedAt: new Date(Date.now() - 500),
      })
    );
    await assertFails(
      ref.update({
        stopAfterOneEp: "yes",
        updatedAt: new Date(Date.now() - 500),
      })
    );
    await assertFails(
      ref.update({
        userGeminiApiKeys: Array.from({ length: 25 }, (_, i) => `obf1:${i}`),
        updatedAt: new Date(Date.now() - 500),
      })
    );
  });

  it("denies cross-user reads, listing all users, and cross-user writes", async () => {
    const aliceDb = testEnv.authenticatedContext("alice").firestore(DATABASE_ID);
    const bobDb = testEnv.authenticatedContext("bob").firestore(DATABASE_ID);

    await assertSucceeds(
      aliceDb.collection("users").doc("alice").set(validVaultPayload("alice"))
    );

    await assertFails(bobDb.collection("users").doc("alice").get());
    await assertFails(bobDb.collection("users").get());
    await assertFails(
      bobDb.collection("users").doc("alice").update({
        displayName: "Hacked",
        updatedAt: new Date(Date.now() - 500),
      })
    );
  });

  it("rejects shadow fields, future timestamps, oversized lists, and immutable createdAt mutations", async () => {
    const aliceDb = testEnv.authenticatedContext("alice").firestore(DATABASE_ID);
    const ref = aliceDb.collection("users").doc("alice");

    await assertFails(
      ref.set(validVaultPayload("alice", { isAdmin: true }))
    );
    await assertFails(
      ref.set(
        validVaultPayload("alice", {
          createdAt: new Date(Date.now() + 60_000),
        })
      )
    );
    await assertFails(
      ref.set(
        validVaultPayload("alice", {
          searchHist: Array.from({ length: 25 }, (_, i) => `q${i}`),
        })
      )
    );

    await assertSucceeds(ref.set(validVaultPayload("alice")));
    await assertFails(
      ref.update({
        createdAt: new Date(Date.now() - 10_000),
        updatedAt: new Date(Date.now() - 500),
      })
    );
  });

  it("allows owner CRUD on watchHistory and blocks cross-user or mismatched videoId", async () => {
    const aliceDb = testEnv.authenticatedContext("alice").firestore(DATABASE_ID);
    const bobDb = testEnv.authenticatedContext("bob").firestore(DATABASE_ID);
    const histRef = aliceDb
      .collection("users")
      .doc("alice")
      .collection("watchHistory")
      .doc("10769");

    await assertSucceeds(histRef.set(validHistoryPayload("alice", 10769)));
    await assertSucceeds(
      aliceDb.collection("users").doc("alice").collection("watchHistory").get()
    );
    await assertSucceeds(
      histRef.update({
        ep: 3,
        positionSec: 92,
        updatedAt: new Date(Date.now() - 500),
      })
    );

    await assertFails(
      bobDb
        .collection("users")
        .doc("alice")
        .collection("watchHistory")
        .doc("10769")
        .get()
    );
    await assertFails(
      aliceDb
        .collection("users")
        .doc("alice")
        .collection("watchHistory")
        .doc("99999")
        .set(validHistoryPayload("alice", 10769))
    );
    await assertSucceeds(histRef.delete());

    // Community thread standalone video ID (COMMUNITY_POST_VIDEO_ID_OFFSET + postId)
    const threadRef = aliceDb
      .collection("users")
      .doc("alice")
      .collection("watchHistory")
      .doc("900000055");
    await assertSucceeds(
      threadRef.set(validHistoryPayload("alice", 900000055, { title: "Community Clip" }))
    );
    await assertSucceeds(threadRef.delete());
  });
});
