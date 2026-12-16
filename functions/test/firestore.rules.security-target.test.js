"use strict";

const { after, before, beforeEach, test } = require("node:test");
const {
  ALICE,
  BOB,
  CHARLIE,
  assertFails,
  createRulesHarness,
  deleteDoc,
  doc,
  getDoc,
  setDoc,
  validCall,
  validMessage,
  validTransfer,
  validUser,
} = require("./rules-harness");

let harness;

before(async () => {
  harness = await createRulesHarness();
});

beforeEach(async () => {
  await harness.environment.clearFirestore();
  await harness.seedBindings();
});

after(async () => {
  await harness.environment.cleanup();
});

test("SECURITY TARGET: unauthenticated clients must not forge user profiles", async () => {
  await assertFails(setDoc(doc(harness.unauthenticated(), `users/${ALICE}`), validUser(ALICE)));
});

test("SECURITY TARGET: authenticated clients without localId claim must not forge user profiles", async () => {
  await assertFails(setDoc(
    doc(harness.authenticatedWithoutClaim(), `users/${ALICE}`),
    validUser(ALICE),
  ));
});

test("SECURITY TARGET: unauthenticated clients must not forge messages", async () => {
  await assertFails(setDoc(doc(harness.unauthenticated(), "messages/forged-unauth"), validMessage()));
});

test("SECURITY TARGET: authenticated clients without localId claim must not forge messages", async () => {
  await assertFails(setDoc(
    doc(harness.authenticatedWithoutClaim(), "messages/forged-no-claim"),
    validMessage(),
  ));
});

test("SECURITY TARGET: unauthenticated clients must not read users or FCM tokens", async () => {
  await harness.seed(`users/${ALICE}`, validUser(ALICE));
  await assertFails(getDoc(doc(harness.unauthenticated(), `users/${ALICE}`)));
});

test("SECURITY TARGET: no client can read private binding membership or device timestamps", async () => {
  await assertFails(getDoc(doc(harness.claimed(ALICE), `bindings/${ALICE}`)));
  await assertFails(getDoc(doc(harness.authenticatedWithoutClaim(), `bindings/${ALICE}`)));
});

test("SECURITY TARGET: push event checkpoints are inaccessible to bound clients", async () => {
  const path = "messagePushEvents/event-hash";
  await harness.seed(path, {complete: true});
  const checkpoint = doc(harness.claimed(ALICE), path);
  await assertFails(getDoc(checkpoint));
  await assertFails(setDoc(checkpoint, {complete: false}));
  await assertFails(setDoc(doc(harness.claimed(ALICE), "messagePushEvents/forged"), {complete: true}));
  await assertFails(deleteDoc(checkpoint));
});

test("SECURITY TARGET: legacy token-shaped users fail closed for authenticated peers", async () => {
  await harness.seed(`users/${ALICE}`, {
    ...validUser(ALICE),
    updatedAt: 1_700_000_000_000,
    fcmToken: "legacy-secret-token",
  });
  await assertFails(getDoc(doc(harness.claimed(BOB), `users/${ALICE}`)));
});

test("SECURITY TARGET: unauthenticated clients must not read calls", async () => {
  await harness.seed("calls/public-call", validCall());
  await assertFails(getDoc(doc(harness.unauthenticated(), "calls/public-call")));
});

test("SECURITY TARGET: claimed outsiders must not read calls", async () => {
  await harness.seed("calls/outsider-call", validCall());
  await assertFails(getDoc(doc(harness.claimed(CHARLIE), "calls/outsider-call")));
});

test("SECURITY TARGET: unauthenticated clients must not read call candidates", async () => {
  await harness.seed("calls/public-call/candidates/public-candidate", {
    sessionId: "call-session-1",
    sender: ALICE,
    sdpMid: "0",
    sdpMLineIndex: 0,
    candidate: "public-candidate",
  });
  await assertFails(getDoc(doc(
    harness.unauthenticated(),
    "calls/public-call/candidates/public-candidate",
  )));
});

test("SECURITY TARGET: claimed outsiders must not read call candidates", async () => {
  const path = "calls/outsider-call/candidates/outsider-candidate";
  await harness.seed(path, {
    sessionId: "call-session-1",
    sender: ALICE,
    sdpMid: "0",
    sdpMLineIndex: 0,
    candidate: "outsider-visible-candidate",
  });
  await assertFails(getDoc(doc(harness.claimed(CHARLIE), path)));
});

test("SECURITY TARGET: unauthenticated clients must not read receipts", async () => {
  await harness.seed("receipts/public-receipt", {
    from: BOB,
    to: ALICE,
    delivered: true,
    read: false,
    createdAt: 1_700_000_000_000,
  });
  await assertFails(getDoc(doc(harness.unauthenticated(), "receipts/public-receipt")));
});

test("SECURITY TARGET: claimed outsiders must not read receipts", async () => {
  await harness.seed("receipts/outsider-receipt", {
    from: BOB,
    to: ALICE,
    delivered: true,
    read: false,
    createdAt: 1_700_000_000_000,
  });
  await assertFails(getDoc(doc(harness.claimed(CHARLIE), "receipts/outsider-receipt")));
});

test("SECURITY TARGET: unauthenticated clients must not read transfers", async () => {
  await harness.seed("transfers/public-transfer", validTransfer("public-transfer"));
  await assertFails(getDoc(doc(harness.unauthenticated(), "transfers/public-transfer")));
});

test("SECURITY TARGET: claimed outsiders must not read transfers", async () => {
  await harness.seed("transfers/outsider-transfer", validTransfer("outsider-transfer"));
  await assertFails(getDoc(doc(harness.claimed(CHARLIE), "transfers/outsider-transfer")));
});

test("SECURITY TARGET: unauthenticated clients must not read transfer candidates", async () => {
  const path = "transfers/public-transfer/candidates/public-candidate";
  await harness.seed(path, {
    sender: ALICE,
    sdpMid: "0",
    sdpMLineIndex: 0,
    candidate: "public-transfer-candidate",
  });
  await assertFails(getDoc(doc(harness.unauthenticated(), path)));
});

test("SECURITY TARGET: claimed outsiders must not read transfer candidates", async () => {
  const path = "transfers/outsider-transfer/candidates/outsider-candidate";
  await harness.seed(path, {
    sender: ALICE,
    sdpMid: "0",
    sdpMLineIndex: 0,
    candidate: "outsider-visible-transfer-candidate",
  });
  await assertFails(getDoc(doc(harness.claimed(CHARLIE), path)));
});

test("SECURITY TARGET: claimed outsiders must not read group metadata", async () => {
  const groupPath = "groups/outsider-group";
  await harness.seed(groupPath, {
    name: "Participant-only group",
    members: [ALICE, BOB],
    adminId: ALICE,
    createdAt: 1_700_000_000_000,
  });
  await assertFails(getDoc(doc(harness.claimed(CHARLIE), groupPath)));
});

test("SECURITY TARGET: unauthenticated clients must not delete groups", async () => {
  const groupPath = "groups/public-delete";
  await harness.seed(groupPath, {
    name: "Protected group",
    members: [ALICE, BOB],
    adminId: ALICE,
    createdAt: 1_700_000_000_000,
  });
  await assertFails(deleteDoc(doc(harness.unauthenticated(), groupPath)));
});

test("SECURITY TARGET: clients must not create future-dated messages", async () => {
  await assertFails(setDoc(
    doc(harness.claimed(ALICE), "messages/future-created-at"),
    validMessage({ createdAt: 4_102_444_800_000 }),
  ));
});
