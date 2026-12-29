"use strict";

const assert = require("node:assert/strict");
const { after, before, beforeEach, test } = require("node:test");
const {
  ALICE,
  BOB,
  CHARLIE,
  assertFails,
  assertSucceeds,
  collection,
  createRulesHarness,
  deleteDoc,
  doc,
  getDoc,
  getDocs,
  limit,
  query,
  setDoc,
  serverTimestamp,
  Timestamp,
  updateDoc,
  validCall,
  validMessage,
  validTransfer,
  validUser,
  where,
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

test("claimed user writes own profile but not another profile", async () => {
  const aliceDb = harness.claimed(ALICE);

  await assertSucceeds(setDoc(doc(aliceDb, `users/${ALICE}`), validUser(ALICE)));
  await assertFails(setDoc(doc(aliceDb, `users/${BOB}`), validUser(BOB)));
});

test("legacy user token fields are unreadable until owner replaces with a clean public profile", async () => {
  await harness.seed(`users/${ALICE}`, {
    id: ALICE,
    messagePublicKey: "PUBLIC-KEY",
    keyAlgorithm: "EC",
    updatedAt: Timestamp.fromMillis(1_700_000_000_000),
    fcmToken: "legacy-secret-token",
    fcmUpdatedAt: 1_700_000_000_000,
  });
  await assertFails(getDoc(doc(harness.claimed(BOB), `users/${ALICE}`)));
  await assertSucceeds(setDoc(doc(harness.claimed(ALICE), `users/${ALICE}`), validUser(ALICE)));
  const clean = await assertSucceeds(getDoc(doc(harness.claimed(BOB), `users/${ALICE}`)));
  assert.deepEqual(Object.keys(clean.data()).sort(),
    ["id", "keyAlgorithm", "messagePublicKey", "updatedAt"]);
});

test("verified device owns only its private notification token", async () => {
  const aliceDb = harness.claimed(ALICE);
  await assertSucceeds(setDoc(doc(aliceDb, `notificationTokens/${ALICE}/devices/uid-${ALICE}`), {
    token: "alice-device-token",
    platform: "android",
    updatedAt: serverTimestamp(),
  }));
  await assertFails(getDoc(doc(harness.claimed(BOB),
    `notificationTokens/${ALICE}/devices/uid-${ALICE}`)));
});

test("claimed sender creates a valid message and only claimed receiver reads it", async () => {
  const aliceDb = harness.claimed(ALICE);
  const bobDb = harness.claimed(BOB);
  const charlieDb = harness.claimed(CHARLIE);
  const messagePath = "messages/message-green-1";

  await assertSucceeds(setDoc(doc(aliceDb, messagePath), validMessage()));
  const receivedMessage = await assertSucceeds(getDoc(doc(bobDb, messagePath)));
  assert.equal(receivedMessage.data().from, ALICE);
  assert.equal(receivedMessage.data().to, BOB);
  await assertFails(getDoc(doc(aliceDb, messagePath)));
  await assertFails(getDoc(doc(charlieDb, messagePath)));
  await assertFails(getDoc(doc(harness.authenticatedWithoutClaim(), messagePath)));
  await assertFails(getDoc(doc(harness.unauthenticated(), messagePath)));
  await assertFails(updateDoc(doc(bobDb, messagePath), { cipherText: "changed" }));
  await assertFails(deleteDoc(doc(bobDb, messagePath)));
});

test("claimed call and transfer participants write valid signaling while outsiders are denied", async () => {
  const aliceDb = harness.claimed(ALICE);
  const bobDb = harness.claimed(BOB);
  const charlieDb = harness.claimed(CHARLIE);

  const callPath = "calls/call-green-1";
  await assertSucceeds(setDoc(doc(aliceDb, callPath), validCall()));
  await assertSucceeds(updateDoc(doc(bobDb, callPath), {
    state: "answered",
    answer: "call-answer",
    answerMode: "base",
    answerSessionId: "call-session-1",
    answeredAt: serverTimestamp(),
  }));
  await assertSucceeds(getDoc(doc(aliceDb, callPath)));
  await assertSucceeds(getDoc(doc(bobDb, callPath)));
  await assertFails(getDoc(doc(charlieDb, callPath)));
  await assertSucceeds(setDoc(doc(aliceDb, `${callPath}/candidates/alice-1`), {
    sessionId: "call-session-1",
    sender: ALICE,
    sdpMid: "0",
    sdpMLineIndex: 0,
    candidate: "call-candidate",
  }));
  await assertSucceeds(getDoc(doc(bobDb, `${callPath}/candidates/alice-1`)));
  await assertFails(setDoc(doc(charlieDb, "calls/call-outsider"), validCall()));
  await assertFails(setDoc(doc(charlieDb, `${callPath}/candidates/outsider-1`), {
    sessionId: "call-session-1",
    sender: ALICE,
    sdpMid: "0",
    sdpMLineIndex: 0,
    candidate: "forged-call-candidate",
  }));
  await assertFails(updateDoc(doc(charlieDb, callPath), {
    state: "ended",
    endedBy: CHARLIE,
    endedSessionId: "call-session-1",
    endedReason: "outsider",
    endedAt: 1_700_000_000_200,
  }));

  const transferPath = "transfers/transfer-green-1";
  await assertSucceeds(setDoc(doc(aliceDb, transferPath), validTransfer("transfer-green-1")));
  await assertSucceeds(updateDoc(doc(bobDb, transferPath), {
    state: "accepted",
    answer: "transfer-answer",
  }));
  await assertSucceeds(getDoc(doc(bobDb, transferPath)));
  await assertFails(getDoc(doc(charlieDb, transferPath)));
  await assertSucceeds(setDoc(doc(aliceDb, `${transferPath}/candidates/alice-1`), {
    sender: ALICE,
    sdpMid: "0",
    sdpMLineIndex: 0,
    candidate: "transfer-candidate",
  }));
  await assertSucceeds(getDoc(doc(bobDb, `${transferPath}/candidates/alice-1`)));
  await assertFails(setDoc(
    doc(charlieDb, "transfers/transfer-outsider"),
    validTransfer("transfer-outsider"),
  ));
  await assertFails(setDoc(doc(charlieDb, `${transferPath}/candidates/outsider-1`), {
    sender: ALICE,
    sdpMid: "0",
    sdpMLineIndex: 0,
    candidate: "forged-transfer-candidate",
  }));
  await assertFails(updateDoc(doc(charlieDb, transferPath), {
    state: "failed",
  }));
});

test("private bindings are unreadable while clean public discovery keys are get-only", async () => {
  const aliceDb = harness.claimed(ALICE);

  await assertFails(getDoc(doc(aliceDb, `bindings/${ALICE}`)));
  const publicKey = await assertSucceeds(getDoc(doc(aliceDb, `bindingPublicKeys/${ALICE}`)));
  assert.deepEqual(Object.keys(publicKey.data()).sort(), ["pubkey", "updatedAt"]);
  assert.equal(publicKey.data().devices, undefined);
  await assertSucceeds(getDoc(doc(aliceDb, "bindingPublicKeys/CCCC")));
  await assertSucceeds(getDoc(doc(harness.unauthenticated(), `bindingPublicKeys/${ALICE}`)));
  await harness.seed(`bindingPublicKeys/DDDD`, {
    pubkey: "legacy-pubkey", updatedAt: 1_700_000_000_000,
  });
  await assertSucceeds(getDoc(doc(aliceDb, "bindingPublicKeys/DDDD")));
  await harness.seed(`bindingPublicKeys/EEEE`, {pubkey: "legacy-pubkey-no-time"});
  await assertSucceeds(getDoc(doc(aliceDb, "bindingPublicKeys/EEEE")));
  await harness.seed(`bindingPublicKeys/${BOB}`, {
    pubkey: "test-pubkey", devices: {"uid-secret": 1_700_000_000_000},
    updatedAt: Timestamp.fromMillis(1_700_000_000_000),
  });
  await assertFails(getDoc(doc(aliceDb, `bindingPublicKeys/${BOB}`)));
  await assertFails(setDoc(doc(aliceDb, `bindings/${BOB}`), {
    localId: BOB,
    publicKey: "forged-binding-key",
  }));
  await assertFails(setDoc(doc(aliceDb, `bindingPublicKeys/${BOB}`), {
    pubkey: "forged-binding-key", updatedAt: serverTimestamp(),
  }));
});

test("groups allow member reads and deny outsiders and unauthenticated reads", async () => {
  const groupPath = "groups/group-green-1";
  await harness.seed(groupPath, {
    name: "Green group",
    members: [ALICE, BOB],
    adminId: ALICE,
    createdAt: 1_700_000_000_000,
  });

  await assertSucceeds(getDoc(doc(harness.claimed(ALICE), groupPath)));
  await assertSucceeds(getDoc(doc(harness.claimed(BOB), groupPath)));
  await assertFails(getDoc(doc(harness.claimed(CHARLIE), groupPath)));
  await assertFails(getDoc(doc(harness.unauthenticated(), groupPath)));
});

test("call and transfer state machines reject wrong actors and resurrection", async () => {
  const alice = harness.claimed(ALICE);
  const bob = harness.claimed(BOB);
  const call = doc(alice, "calls/state-call");
  await assertSucceeds(setDoc(call, validCall()));
  await assertFails(updateDoc(call, {
    state: "answered", answer: "forged", answerMode: "base",
    answerSessionId: "call-session-1", answeredAt: serverTimestamp(),
  }));
  await assertSucceeds(updateDoc(doc(bob, "calls/state-call"), {
    state: "answered", answer: "answer", answerMode: "base",
    answerSessionId: "call-session-1", answeredAt: serverTimestamp(),
  }));
  await assertFails(updateDoc(call, {
    state: "ended", endedBy: ALICE, endedSessionId: "call-session-1",
    endedAt: serverTimestamp(), answer: "mutated-after-acceptance",
  }));
  await assertSucceeds(updateDoc(call, {
    state: "ended", endedBy: ALICE, endedSessionId: "call-session-1",
    endedAt: serverTimestamp(),
  }));
  await assertFails(updateDoc(call, {state: "ringing"}));
  await assertFails(setDoc(doc(alice, "calls/state-call/candidates/after-end"), {
    sessionId: "call-session-1", sender: ALICE, sdpMid: "0", sdpMLineIndex: 0,
    candidate: "late-call-candidate",
  }));

  const transferPath = "transfers/state-transfer";
  await assertSucceeds(setDoc(doc(alice, transferPath), validTransfer("state-transfer")));
  await assertFails(updateDoc(doc(alice, transferPath), {state: "accepted", answer: "forged"}));
  await assertSucceeds(updateDoc(doc(bob, transferPath), {state: "accepted", answer: "answer"}));
  await assertFails(updateDoc(doc(alice, transferPath), {
    state: "done", answer: "mutated-after-acceptance",
  }));
  await assertSucceeds(updateDoc(doc(alice, transferPath), {state: "done"}));
  await assertFails(updateDoc(doc(bob, transferPath), {state: "pending"}));
  await assertFails(setDoc(doc(alice, `${transferPath}/candidates/after-done`), {
    sender: ALICE, sdpMid: "0", sdpMLineIndex: 0, candidate: "late-transfer-candidate",
  }));
});

test("video signaling requires participant agreement and keeps media mode immutable", async () => {
  const alice = harness.claimed(ALICE);
  const bob = harness.claimed(BOB);
  const videoCall = doc(alice, "calls/video-agreement");

  await assertSucceeds(setDoc(videoCall, validCall({mediaMode: "video"})));
  await assertSucceeds(updateDoc(doc(bob, "calls/video-agreement"), {
    state: "answered", answer: "audio-answer", answerMode: "base",
    answerSessionId: "call-session-1", answeredAt: serverTimestamp(),
    answerMediaMode: "audio",
  }));
  await assertFails(updateDoc(doc(alice, "calls/video-agreement"), {mediaMode: "audio"}));

  const fullyVideoCall = doc(alice, "calls/video-agreement-both");
  await assertSucceeds(setDoc(fullyVideoCall, validCall({mediaMode: "video"})));
  await assertSucceeds(updateDoc(doc(bob, "calls/video-agreement-both"), {
    state: "answered", answer: "video-answer", answerMode: "base",
    answerSessionId: "call-session-1", answeredAt: serverTimestamp(),
    answerMediaMode: "video",
  }));
  await assertFails(setDoc(doc(alice, "calls/video-invalid"), validCall({mediaMode: "screen"})));
});

test("receipts must reference the exact sender and receiver message", async () => {
  await assertFails(setDoc(doc(harness.claimed(BOB), "receipts/missing-message"), {
    from: BOB, to: ALICE, canonicalMessageId: "missing-message",
    delivered: true, read: false, createdAt: serverTimestamp(),
  }));

  await assertSucceeds(setDoc(doc(harness.claimed(ALICE), "messages/receipt-message"), validMessage()));
  const receipt = doc(harness.claimed(BOB), "receipts/receipt-message");
  await assertSucceeds(setDoc(receipt, {
    from: BOB, to: ALICE, canonicalMessageId: "canonical-message",
    delivered: true, read: false, createdAt: serverTimestamp(),
  }));
  await assertFails(updateDoc(receipt, {read: true, injected: "no"}));
  await assertSucceeds(updateDoc(receipt, {read: true}));

  const legacyMessage = validMessage();
  delete legacyMessage.canonicalMessageId;
  await harness.seed("messages/legacy-message", legacyMessage);
  await assertSucceeds(setDoc(doc(harness.claimed(BOB), "receipts/legacy-message"), {
    from: BOB, to: ALICE, canonicalMessageId: "legacy-message",
    delivered: true, read: false, createdAt: serverTimestamp(),
  }));
});

test("receipt retention queries cover Timestamp and legacy numeric createdAt", async () => {
  const oldMillis = 1_600_000_000_000;
  await harness.seed("receipts/old-timestamp", {
    from: BOB, to: ALICE, delivered: true, read: false,
    createdAt: Timestamp.fromMillis(oldMillis),
  });
  await harness.seed("receipts/old-number", {
    from: BOB, to: ALICE, delivered: true, read: false, createdAt: oldMillis,
  });
  const receipts = collection(harness.claimed(ALICE), "receipts");
  const timestampDocs = await assertSucceeds(getDocs(query(receipts,
    where("to", "==", ALICE),
    where("createdAt", "<", Timestamp.fromMillis(oldMillis + 1)), limit(50))));
  const numericDocs = await assertSucceeds(getDocs(query(receipts,
    where("to", "==", ALICE), where("createdAt", "<", oldMillis + 1), limit(50))));
  assert.deepEqual(timestampDocs.docs.map((item) => item.id), ["old-timestamp"]);
  assert.deepEqual(numericDocs.docs.map((item) => item.id), ["old-number"]);
  await Promise.all([...timestampDocs.docs, ...numericDocs.docs].map((item) =>
    assertSucceeds(deleteDoc(item.ref))));
});

test("group schema and group-message membership reject injection", async () => {
  const groupPath = "groups/SECURE-GROUP";
  await assertFails(setDoc(doc(harness.claimed(ALICE), groupPath), {
    name: "Secure", members: [ALICE, BOB], adminId: ALICE,
    createdAt: serverTimestamp(),
  }));
  await harness.seed(groupPath, {
    name: "Secure", members: [ALICE, BOB], adminId: ALICE,
    createdAt: 1_700_000_000_000,
  });
  await assertFails(updateDoc(doc(harness.claimed(ALICE), groupPath), {
    members: [BOB], extra: "injected",
  }));
  await assertFails(deleteDoc(doc(harness.claimed(ALICE), groupPath)));
  await assertSucceeds(setDoc(doc(harness.claimed(ALICE), "messages/group-legitimate"),
    validMessage({groupId: "g:SECURE-GROUP", groupDocId: "SECURE-GROUP"})));
  await assertFails(setDoc(doc(harness.claimed(ALICE), "messages/group-prefix-mismatch"),
    validMessage({groupId: "GRP_SECURE-GROUP", groupDocId: "SECURE-GROUP"})));
  await assertFails(setDoc(doc(harness.claimed(ALICE), "messages/group-doc-mismatch"),
    validMessage({groupId: "g:OTHER-GROUP", groupDocId: "SECURE-GROUP"})));
  await assertFails(setDoc(doc(harness.claimed(CHARLIE), "messages/group-injection"),
    validMessage({
      from: CHARLIE, to: BOB, groupId: "g:SECURE-GROUP", groupDocId: "SECURE-GROUP",
    })));

  const groupMessage = doc(harness.claimed(ALICE), "messages/group-receipt-BOB002");
  await assertSucceeds(setDoc(groupMessage, validMessage({
    canonicalMessageId: "group-receipt",
    groupId: "g:SECURE-GROUP",
    groupDocId: "SECURE-GROUP",
  })));
  await assertSucceeds(setDoc(doc(harness.claimed(BOB), "receipts/group-receipt-BOB002"), {
    from: BOB, to: ALICE, canonicalMessageId: "group-receipt",
    groupId: "g:SECURE-GROUP", groupDocId: "SECURE-GROUP",
    delivered: true, read: false, createdAt: serverTimestamp(),
  }));
  await assertFails(setDoc(doc(harness.claimed(BOB), "receipts/group-receipt-forged"), {
    from: BOB, to: ALICE, canonicalMessageId: "canonical-message",
    groupId: "g:SECURE-GROUP", groupDocId: "SECURE-GROUP",
    delivered: true, read: false, createdAt: serverTimestamp(),
  }));
});
