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

function validProfilePayload(uid, ts = new Date(Date.now() - 5000)) {
  return {
    userId: uid,
    preferredName: "Aarav",
    languageMode: "HINGLISH",
    conversationStyle: "AUTO",
    allowPlayfulNicknames: true,
    autoMemoryEnabled: true,
    createdAt: ts,
    updatedAt: ts,
  };
}

function validMessagePayload(uid, role = "USER", ts = new Date(Date.now() - 5000)) {
  return {
    userId: uid,
    role,
    content: "Oye Companion, aaj ka plan kya hai?",
    mode: "CASUAL",
    createdAt: ts,
  };
}

function validMemoryPayload(uid, ts = new Date(Date.now() - 5000)) {
  return {
    userId: uid,
    category: "ONGOING_PROJECTS",
    title: "Android Companion App",
    detail: "Building a Hinglish AI companion with Firebase memory.",
    source: "AUTO",
    pinned: false,
    createdAt: ts,
    updatedAt: ts,
  };
}

// --- UNAUTHENTICATED ACCESS DENIAL ---

test("Unauthenticated user: denied on profile, messages, and memories", async () => {
  const unauthDb = testEnv.unauthenticatedContext().firestore();
  await assertFails(unauthDb.collection("users").doc(ALICE_UID).get());
  await assertFails(
    unauthDb.collection("users").doc(ALICE_UID).set(validProfilePayload(ALICE_UID))
  );
  await assertFails(
    unauthDb.collection("users").doc(ALICE_UID).collection("messages").get()
  );
  await assertFails(
    unauthDb.collection("users").doc(ALICE_UID).collection("memories").get()
  );
});

// --- PROFILE RULES ---

test("Profile: owner can create, read, and partially update; ghost/immutable/future fields rejected", async () => {
  const aliceDb = testEnv.authenticatedContext(ALICE_UID).firestore();
  const created = new Date(Date.now() - 10000);
  const profileRef = aliceDb.collection("users").doc(ALICE_UID);

  await assertSucceeds(profileRef.set(validProfilePayload(ALICE_UID, created)));
  await assertSucceeds(profileRef.get());

  // Partial update mirroring CompanionRepository.updateProfile
  await assertSucceeds(
    profileRef.update({
      preferredName: "Aarav ji",
      conversationStyle: "TECHNICAL",
      updatedAt: new Date(Date.now() - 1000),
    })
  );

  // Reject immutable createdAt mutation
  await assertFails(
    profileRef.update({
      createdAt: new Date(Date.now() - 500),
      updatedAt: new Date(Date.now() - 500),
    })
  );

  // Reject ghost field injection
  await assertFails(
    profileRef.update({
      isAdmin: true,
      updatedAt: new Date(Date.now() - 500),
    })
  );

  // Reject tampered future timestamp
  await assertFails(
    profileRef.update({
      preferredName: "Future",
      updatedAt: new Date(Date.now() + 60000),
    })
  );
});

test("Profile: cross-user access and mismatched userId rejected", async () => {
  await testEnv.withSecurityRulesDisabled(async (ctx) => {
    await ctx.firestore().collection("users").doc(BOB_UID).set(validProfilePayload(BOB_UID));
  });

  const aliceDb = testEnv.authenticatedContext(ALICE_UID).firestore();
  await assertFails(aliceDb.collection("users").doc(BOB_UID).get());
  await assertFails(
    aliceDb.collection("users").doc(BOB_UID).update({
      preferredName: "Hacked",
      updatedAt: new Date(Date.now() - 1000),
    })
  );
  await assertFails(
    aliceDb.collection("users").doc(ALICE_UID).set(validProfilePayload(BOB_UID))
  );
});

// --- CHAT MESSAGES RULES ---

test("Messages: owner can create, list, and delete; updates, extra id field, and cross-user denied", async () => {
  const aliceDb = testEnv.authenticatedContext(ALICE_UID).firestore();
  const msgsCol = aliceDb.collection("users").doc(ALICE_UID).collection("messages");

  // Create without optional detectedTone
  await assertSucceeds(msgsCol.doc("msg_1").set(validMessagePayload(ALICE_UID, "USER")));

  // Create with optional detectedTone
  await assertSucceeds(
    msgsCol.doc("msg_2").set({
      ...validMessagePayload(ALICE_UID, "COMPANION"),
      detectedTone: "playful",
    })
  );

  // Matches Kotlin query: orderBy("createdAt", Query.Direction.ASCENDING)
  await assertSucceeds(msgsCol.orderBy("createdAt", "asc").get());

  // Messages are immutable (append-only)
  await assertFails(msgsCol.doc("msg_1").update({ content: "Edited" }));

  // Reject @DocumentId "id" key in body
  await assertFails(
    msgsCol.doc("msg_3").set({
      id: "msg_3",
      ...validMessagePayload(ALICE_UID, "USER"),
    })
  );

  // Reject invalid role
  await assertFails(
    msgsCol.doc("msg_4").set({
      ...validMessagePayload(ALICE_UID, "SYSTEM"),
    })
  );

  // Owner can delete message
  await assertSucceeds(msgsCol.doc("msg_1").delete());

  // Cross-user cannot list or read Alice's messages
  const bobDb = testEnv.authenticatedContext(BOB_UID).firestore();
  await assertFails(
    bobDb.collection("users").doc(ALICE_UID).collection("messages").get()
  );
  await assertFails(
    bobDb.collection("users").doc(ALICE_UID).collection("messages").doc("msg_2").get()
  );
});

// --- LONG-TERM MEMORIES RULES ---

test("Memories: owner can create, list, edit, toggle pin, and delete; invalid bounds and cross-user denied", async () => {
  const aliceDb = testEnv.authenticatedContext(ALICE_UID).firestore();
  const memCol = aliceDb.collection("users").doc(ALICE_UID).collection("memories");
  const created = new Date(Date.now() - 10000);

  // Create valid memory (matches Kotlin repository create map)
  await assertSucceeds(memCol.doc("mem_1").set(validMemoryPayload(ALICE_UID, created)));

  // Matches Kotlin query: collection("users").document(uid).collection("memories")
  await assertSucceeds(memCol.orderBy("updatedAt", "desc").get());

  // Action 1: Edit memory fields
  await assertSucceeds(
    memCol.doc("mem_1").update({
      category: "IMPORTANT_DETAILS",
      title: "Updated Project Milestone",
      detail: "Memory sync with Firestore is live.",
      source: "MANUAL",
      pinned: true,
      updatedAt: new Date(Date.now() - 1000),
    })
  );

  // Action 2: Toggle pin only
  await assertSucceeds(
    memCol.doc("mem_1").update({
      pinned: false,
      updatedAt: new Date(Date.now() - 500),
    })
  );

  // Reject invalid category
  await assertFails(
    memCol.doc("mem_bad_cat").set({
      ...validMemoryPayload(ALICE_UID, created),
      category: "SECRETS",
    })
  );

  // Reject oversized title (> 120 chars)
  await assertFails(
    memCol.doc("mem_long_title").set({
      ...validMemoryPayload(ALICE_UID, created),
      title: "a".repeat(121),
    })
  );

  // Reject immutable createdAt overwrite
  await assertFails(
    memCol.doc("mem_1").update({
      createdAt: new Date(Date.now() - 200),
      updatedAt: new Date(Date.now() - 200),
    })
  );

  // Reject @DocumentId "id" key on create
  await assertFails(
    memCol.doc("mem_with_id").set({
      id: "mem_with_id",
      ...validMemoryPayload(ALICE_UID, created),
    })
  );

  // Cross-user cannot read, update, or delete Alice's memories
  const bobDb = testEnv.authenticatedContext(BOB_UID).firestore();
  await assertFails(
    bobDb.collection("users").doc(ALICE_UID).collection("memories").get()
  );
  await assertFails(
    bobDb.collection("users").doc(ALICE_UID).collection("memories").doc("mem_1").update({
      pinned: true,
      updatedAt: new Date(Date.now() - 100),
    })
  );
  await assertFails(
    bobDb.collection("users").doc(ALICE_UID).collection("memories").doc("mem_1").delete()
  );

  // Owner can forget (delete) memory
  await assertSucceeds(memCol.doc("mem_1").delete());
});
