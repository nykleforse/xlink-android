"use strict";

const { readFileSync } = require("node:fs");
const { resolve } = require("node:path");
const {
  assertFails,
  assertSucceeds,
  initializeTestEnvironment,
} = require("@firebase/rules-unit-testing");
const {
  collection,
  deleteDoc,
  doc,
  getDoc,
  getDocs,
  limit,
  query,
  serverTimestamp,
  setDoc,
  Timestamp,
  updateDoc,
  where,
} = require("firebase/firestore");

const PROJECT_ID = "demo-xlink-rules";
const ALICE = "ALICE001";
const BOB = "BOB002";
const CHARLIE = "CHARLIE003";

async function createRulesHarness() {
  const rules = readFileSync(resolve(__dirname, "../../firestore.rules"), "utf8");
  const environment = await initializeTestEnvironment({
    projectId: PROJECT_ID,
    firestore: { rules },
  });

  return {
    environment,
    claimed(localId) {
      return environment.authenticatedContext(`uid-${localId}`, { localId }).firestore();
    },
    authenticatedWithoutClaim(uid = "uid-no-claim") {
      return environment.authenticatedContext(uid).firestore();
    },
    unauthenticated() {
      return environment.unauthenticatedContext().firestore();
    },
    async seed(path, data) {
      await environment.withSecurityRulesDisabled(async (context) => {
        await setDoc(doc(context.firestore(), path), data);
      });
    },
    async seedBindings(localIds = [ALICE, BOB, CHARLIE]) {
      await environment.withSecurityRulesDisabled(async (context) => {
        await Promise.all(localIds.map((localId) => setDoc(
          doc(context.firestore(), `bindings/${localId}`),
          {
            pubkey: `test-pubkey-${localId}`,
            devices: {[`uid-${localId}`]: 1_700_000_000_000},
            updatedAt: 1_700_000_000_000,
          },
        )));
        await Promise.all(localIds.map((localId) => setDoc(
          doc(context.firestore(), `bindingPublicKeys/${localId}`),
          {pubkey: `test-pubkey-${localId}`, updatedAt: Timestamp.fromMillis(1_700_000_000_000)},
        )));
      });
    },
  };
}

function validUser(id, overrides = {}) {
  return {
    id,
    messagePublicKey: "PUBLIC-KEY",
    keyAlgorithm: "EC",
    updatedAt: serverTimestamp(),
    ...overrides,
  };
}

function validMessage(overrides = {}) {
  return {
    from: ALICE,
    to: BOB,
    encryptedKey: "encrypted-key",
    iv: "initialization-vector",
    cipherText: "cipher-text",
    messageAlgorithm: "AES/GCM/NoPadding",
    keyAlgorithm: "EC",
    canonicalMessageId: "canonical-message",
    createdAt: serverTimestamp(),
    ...overrides,
  };
}

function validCall(overrides = {}) {
  return {
    sessionId: "call-session-1",
    callerId: ALICE,
    calleeId: BOB,
    offer: "call-offer",
    mode: "base",
    state: "ringing",
    createdAt: serverTimestamp(),
    ...overrides,
  };
}

function validTransfer(transferId, overrides = {}) {
  return {
    transferId,
    senderId: ALICE,
    receiverId: BOB,
    offer: "transfer-offer",
    state: "pending",
    createdAt: serverTimestamp(),
    ...overrides,
  };
}

module.exports = {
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
  where,
  validCall,
  validMessage,
  validTransfer,
  validUser,
};
