const {
  initializeTestEnvironment,
  assertFails,
  assertSucceeds,
} = require("@firebase/rules-unit-testing");
const { test, before, after, beforeEach } = require("node:test");
const fs = require("node:fs");

let testEnv;
const PROJECT_ID = process.env.GCP_PROJECT || "demo-no-project";
const ALICE_UID = "alice_123";
const BOB_UID = "bob_456";

const [emulatorHost, emulatorPortStr] = (
  process.env.FIRESTORE_EMULATOR_HOST || "127.0.0.1:8085"
).split(":");
const emulatorPort = parseInt(emulatorPortStr, 10);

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
  if (testEnv) {
    await testEnv.cleanup();
  }
});

beforeEach(async () => {
  if (testEnv) {
    await testEnv.clearFirestore();
  }
});

test("Unauthenticated user: cannot read or write knowledge sources or chunks", async () => {
  const unauthDb = testEnv.unauthenticatedContext().firestore();
  const now = new Date(Date.now() - 1000);

  await assertFails(
    unauthDb.collection("users").doc(ALICE_UID).collection("knowledgeSources").get()
  );
  await assertFails(
    unauthDb.collection("users").doc(ALICE_UID).collection("knowledgeChunks").get()
  );
  await assertFails(
    unauthDb
      .collection("users")
      .doc(ALICE_UID)
      .collection("knowledgeSources")
      .doc("src_1")
      .set({
        name: "parkgids.txt",
        sizeBytes: 1200,
        chunkCount: 1,
        createdAt: now,
      })
  );
});

test("Authenticated owner: atomic batch create of source + chunks, list, update, and delete succeed", async () => {
  const aliceDb = testEnv.authenticatedContext(ALICE_UID).firestore();
  const created = new Date(Date.now() - 5000);

  const userRef = aliceDb.collection("users").doc(ALICE_UID);
  const sourceRef = userRef.collection("knowledgeSources").doc("src_1");
  const chunkRef = userRef.collection("knowledgeChunks").doc("chunk_1");

  const batch = aliceDb.batch();
  batch.set(sourceRef, {
    name: "parkgids.txt",
    sizeBytes: 1024,
    chunkCount: 1,
    createdAt: created,
  });
  batch.set(chunkRef, {
    sourceId: "src_1",
    sourceName: "parkgids.txt",
    chunkIndex: 0,
    content: "De receptie is dagelijks geopend van 08:30 tot 19:00 uur.",
    createdAt: created,
  });
  await assertSucceeds(batch.commit());

  // Mirror Kotlin observeSources() & observeChunks() queries
  await assertSucceeds(userRef.collection("knowledgeSources").get());
  await assertSucceeds(userRef.collection("knowledgeChunks").get());
  await assertSucceeds(
    userRef.collection("knowledgeChunks").where("sourceId", "==", "src_1").get()
  );

  // Mirror partial update on source (allowed keys only)
  await assertSucceeds(
    sourceRef.update({
      name: "parkgids-2026.txt",
    })
  );

  // Chunks are immutable
  await assertFails(
    chunkRef.update({
      content: "Tampered content",
    })
  );

  // Delete chunk and source
  await assertSucceeds(chunkRef.delete());
  await assertSucceeds(sourceRef.delete());
});

test("Authenticated user: cannot read or modify another user's knowledge base", async () => {
  const created = new Date(Date.now() - 5000);
  await testEnv.withSecurityRulesDisabled(async (context) => {
    const bobUser = context.firestore().collection("users").doc(BOB_UID);
    await bobUser.collection("knowledgeSources").doc("bob_src").set({
      name: "bob_notes.txt",
      sizeBytes: 512,
      chunkCount: 1,
      createdAt: created,
    });
    await bobUser.collection("knowledgeChunks").doc("bob_chunk").set({
      sourceId: "bob_src",
      sourceName: "bob_notes.txt",
      chunkIndex: 0,
      content: "Private park notes",
      createdAt: created,
    });
  });

  const aliceDb = testEnv.authenticatedContext(ALICE_UID).firestore();
  const bobUserAsAlice = aliceDb.collection("users").doc(BOB_UID);

  await assertFails(bobUserAsAlice.collection("knowledgeSources").get());
  await assertFails(bobUserAsAlice.collection("knowledgeSources").doc("bob_src").get());
  await assertFails(bobUserAsAlice.collection("knowledgeChunks").get());
  await assertFails(bobUserAsAlice.collection("knowledgeSources").doc("bob_src").delete());
});

test("Security bounds: reject ghost fields, @DocumentId id field, orphaned chunks, and future timestamps", async () => {
  const aliceDb = testEnv.authenticatedContext(ALICE_UID).firestore();
  const userRef = aliceDb.collection("users").doc(ALICE_UID);
  const now = new Date(Date.now() - 2000);

  // Ghost field / @DocumentId `id` field rejected
  await assertFails(
    userRef.collection("knowledgeSources").doc("src_bad_id").set({
      id: "src_bad_id",
      name: "park.txt",
      sizeBytes: 100,
      chunkCount: 1,
      createdAt: now,
    })
  );

  // Future timestamp rejected
  await assertFails(
    userRef.collection("knowledgeSources").doc("src_future").set({
      name: "park.txt",
      sizeBytes: 100,
      chunkCount: 1,
      createdAt: new Date(Date.now() + 60000),
    })
  );

  // Orphaned chunk without existing parent source rejected
  await assertFails(
    userRef.collection("knowledgeChunks").doc("chunk_orphan").set({
      sourceId: "non_existent_source",
      sourceName: "ghost.txt",
      chunkIndex: 0,
      content: "Orphan chunk content",
      createdAt: now,
    })
  );

  // Oversized chunk content (> 4000 chars) rejected
  await assertSucceeds(
    userRef.collection("knowledgeSources").doc("src_valid").set({
      name: "park.txt",
      sizeBytes: 5000,
      chunkCount: 1,
      createdAt: now,
    })
  );
  await assertFails(
    userRef.collection("knowledgeChunks").doc("chunk_oversized").set({
      sourceId: "src_valid",
      sourceName: "park.txt",
      chunkIndex: 0,
      content: "a".repeat(4001),
      createdAt: now,
    })
  );
});
