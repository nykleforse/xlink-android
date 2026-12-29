"use strict";

const assert = require("node:assert/strict");
const {generateKeyPairSync, sign} = require("node:crypto");
const {after, before, test} = require("node:test");
const {deleteApp: deleteAdminApp, initializeApp: initializeAdminApp} = require("firebase-admin/app");
const {getAuth: getAdminAuth} = require("firebase-admin/auth");
const {getFirestore: getAdminFirestore} = require("firebase-admin/firestore");
const {deleteApp, initializeApp} = require("firebase/app");
const {connectAuthEmulator, getAuth, signInAnonymously} = require("firebase/auth");
const {connectFirestoreEmulator, doc, getDocFromServer, getFirestore, serverTimestamp, setDoc} =
  require("firebase/firestore");
const {connectFunctionsEmulator, getFunctions, httpsCallable} = require("firebase/functions");

const PROJECT_ID = "demo-xlink-callables";
const LOOPBACK = /^127\.0\.0\.1:\d+$/;
let adminApp;
let adminDb;
let functionsPort;

before(async () => {
  assert.equal(process.env.GCLOUD_PROJECT, PROJECT_ID, "Run this suite with npm run test:callables");
  const hub = process.env.FIREBASE_EMULATOR_HUB;
  assert.match(hub || "", LOOPBACK);
  assert.match(process.env.FIREBASE_AUTH_EMULATOR_HOST || "", LOOPBACK);
  assert.match(process.env.FIRESTORE_EMULATOR_HOST || "", LOOPBACK);
  const response = await fetch(`http://${hub}/emulators`, {signal: AbortSignal.timeout(5000)});
  assert.equal(response.ok, true);
  const {functions} = await response.json();
  assert.equal(functions?.host, "127.0.0.1");
  functionsPort = functions.port;
  assert.ok(Number.isInteger(functionsPort) && functionsPort > 0);
  adminApp = initializeAdminApp({projectId: PROJECT_ID});
  adminDb = getAdminFirestore(adminApp);
});

after(async () => {
  if (adminApp) {
    await adminDb.terminate();
    await deleteAdminApp(adminApp);
  }
});

async function client(t, name, authenticated = true) {
  const app = initializeApp({projectId: PROJECT_ID, apiKey: "demo-api-key"}, name);
  t.after(() => deleteApp(app));
  const auth = getAuth(app);
  connectAuthEmulator(auth, `http://${process.env.FIREBASE_AUTH_EMULATOR_HOST}`, {disableWarnings: true});
  const db = getFirestore(app);
  const [, firestorePort] = process.env.FIRESTORE_EMULATOR_HOST.split(":");
  connectFirestoreEmulator(db, "127.0.0.1", Number(firestorePort));
  const functions = getFunctions(app, "us-central1");
  connectFunctionsEmulator(functions, "127.0.0.1", functionsPort);
  const user = authenticated ? (await signInAnonymously(auth)).user : null;
  return {
    db,
    user,
    async call(functionName, data) {
      return (await httpsCallable(functions, functionName, {timeout: 15_000})(data)).data;
    },
  };
}

function identity(localId) {
  const {privateKey, publicKey} = generateKeyPairSync("ec", {namedCurve: "prime256v1"});
  const pubkey = publicKey.export({type: "spki", format: "der"}).toString("base64");
  return {
    localId,
    pubkey,
    proof(uid, ts = Date.now()) {
      const signature = sign("sha256", Buffer.from(`${localId}\n${uid}\n${ts}`), privateKey).toString("base64");
      return {localId, pubkey, signature, ts};
    },
  };
}

function reserve({localId, pubkey}) {
  return adminDb.doc(`bindings/${localId}`).set({pubkey, devices: {}, updatedAt: Date.now()});
}

async function bind(device, account, extra = {}) {
  const result = await device.call("bindLocalId", {...account.proof(device.user.uid), ...extra});
  const token = await device.user.getIdTokenResult(true);
  assert.equal(token.claims.localId, account.localId);
  return {result, claims: token.claims};
}

function denied(device, name, data, code = "permission-denied") {
  return assert.rejects(device.call(name, data), {code: `functions/${code}`});
}

test("binding a reserved identity grants scoped Auth and Firestore access",
    {timeout: 60_000}, async (t) => {
      const owner = await client(t, "binding-owner");
      const other = await client(t, "binding-other");
      const guest = await client(t, "binding-guest", false);
      const account = identity("OWNER001");
      const ownerProof = account.proof(owner.user.uid);
      const bindingRef = adminDb.doc(`bindings/${account.localId}`);
      const publicPath = `bindingPublicKeys/${account.localId}`;
      const publicRef = adminDb.doc(publicPath);
      const ownerMapping = adminDb.doc(`deviceBindings/${owner.user.uid}`);

      await denied(guest, "bindLocalId", ownerProof, "unauthenticated");
      await denied(owner, "bindLocalId", ownerProof, "failed-precondition");
      assert.equal((await bindingRef.get()).exists, false);
      assert.equal((await publicRef.get()).exists, false);
      assert.equal((await ownerMapping.get()).exists, false);
      assert.equal((await owner.user.getIdTokenResult(true)).claims.localId, undefined);

      await reserve(account);
      await denied(other, "bindLocalId", ownerProof);
      await denied(other, "bindLocalId", identity(account.localId).proof(other.user.uid));
      assert.deepEqual((await bindingRef.get()).get("devices"), {});
      assert.equal((await adminDb.doc(`deviceBindings/${other.user.uid}`).get()).exists, false);

      await getAdminAuth(adminApp).setCustomUserClaims(owner.user.uid, {testClaim: true});
      const {result, claims} = await bind(owner, account);
      assert.deepEqual(result, {ok: true, devices: 1});
      assert.equal(claims.testClaim, true);
      assert.deepEqual(Object.keys((await bindingRef.get()).get("devices")), [owner.user.uid]);
      assert.equal((await ownerMapping.get()).get("localId"), account.localId);
      const discovered = (await getDocFromServer(doc(other.db, publicPath))).data();
      assert.deepEqual(Object.keys(discovered).sort(), ["pubkey", "updatedAt"]);
      assert.equal(discovered.pubkey, account.pubkey);
      assert.equal((await getDocFromServer(doc(guest.db, publicPath))).get("pubkey"), account.pubkey);
      await assert.rejects(getDocFromServer(doc(owner.db, bindingRef.path)), {code: "permission-denied"});
      await assert.rejects(getDocFromServer(doc(owner.db, ownerMapping.path)), {code: "permission-denied"});

      const profile = {id: account.localId, messagePublicKey: account.pubkey, keyAlgorithm: "EC"};
      const profilePath = `users/${account.localId}`;
      await setDoc(doc(owner.db, profilePath), {...profile, updatedAt: serverTimestamp()});
      assert.equal((await getDocFromServer(doc(owner.db, profilePath))).get("id"), account.localId);
      await assert.rejects(getDocFromServer(doc(other.db, profilePath)), {code: "permission-denied"});

      const rotated = identity(account.localId);
      const ts = Date.now();
      await denied(owner, "bindLocalId", rotated.proof(owner.user.uid, ts));
      assert.equal((await publicRef.get()).get("pubkey"), account.pubkey);
      assert.deepEqual(await owner.call("bindLocalId", {
        ...rotated.proof(owner.user.uid, ts),
        prevSignature: account.proof(owner.user.uid, ts).signature,
      }), {ok: true, devices: 1});
      assert.equal((await bindingRef.get()).get("pubkey"), rotated.pubkey);
      assert.equal((await getDocFromServer(doc(other.db, publicPath))).get("pubkey"), rotated.pubkey);
    });

test("first enrollment accepts an unreserved legacy 8-character identity",
    {timeout: 60_000}, async (t) => {
      const owner = await client(t, "legacy-enrollment-owner");
      const account = identity("2B1EBEF6");
      const result = await owner.call("enrollIdentity", {
        ...account.proof(owner.user.uid),
        idempotencyKey: "legacy-enrollment-test-001",
      });
      assert.deepEqual(result, {ok: true, devices: 1});
      const token = await owner.user.getIdTokenResult(true);
      assert.equal(token.claims.localId, account.localId);
      assert.equal((await adminDb.doc(`bindingPublicKeys/${account.localId}`).get()).get("pubkey"), account.pubkey);

      const other = await client(t, "legacy-enrollment-other");
      await denied(other, "enrollIdentity", {
        ...identity(account.localId).proof(other.user.uid),
        idempotencyKey: "legacy-enrollment-test-002",
      }, "already-exists");
    });

test("the fourth device evicts the oldest device even when it retains an issued claim",
    {timeout: 60_000}, async (t) => {
      const account = identity("SHARED001");
      await reserve(account);
      const bindingRef = adminDb.doc(`bindings/${account.localId}`);
      const first = await client(t, "device-oldest");
      await bind(first, account);
      // Make eviction order independent of wall-clock granularity.
      await bindingRef.update({[`devices.${first.user.uid}`]: 1});
      const firstMapping = adminDb.doc(`deviceBindings/${first.user.uid}`);
      const tokenRef = adminDb.doc(`notificationTokens/${account.localId}/devices/${first.user.uid}`);
      await tokenRef.set({token: "local-fixture"});

      const remaining = [];
      for (let i = 1; i <= 3; i++) {
        const device = await client(t, `device-${i}`);
        remaining.push(device.user.uid);
        assert.equal((await bind(device, account)).result.devices, Math.min(i + 1, 3));
      }
      assert.deepEqual(Object.keys((await bindingRef.get()).get("devices")).sort(), remaining.sort());
      assert.equal((await firstMapping.get()).exists, false);
      assert.equal((await tokenRef.get()).exists, false);
      assert.equal((await first.user.getIdTokenResult()).claims.localId, account.localId);
      const group = {groupId: "EVICTED01", name: "Rejected", members: [account.localId]};
      await denied(first, "upsertGroup", group);
      assert.equal((await adminDb.doc(`groups/${group.groupId}`).get()).exists, false);
    });

test("group callables enforce admin and member roles and synchronize Firestore reads",
    {timeout: 60_000}, async (t) => {
      const [owner, member, outsider, guest] = await Promise.all([
        client(t, "group-owner"),
        client(t, "group-member"),
        client(t, "group-outsider"),
        client(t, "group-guest", false),
      ]);
      const [ownerId, memberId, outsiderId] = ["ADMIN001", "MEMBER001", "VISITOR001"];
      for (const [device, id] of [[owner, ownerId], [member, memberId], [outsider, outsiderId]]) {
        const account = identity(id);
        await reserve(account);
        await bind(device, account);
      }

      const group = {groupId: "GROUP01", name: "Emulator group", members: [ownerId, memberId]};
      const id = {groupId: group.groupId};
      const groupPath = `groups/${group.groupId}`;
      const ref = adminDb.doc(groupPath);
      for (const [name, data] of [["upsertGroup", group], ["leaveGroup", id], ["deleteGroup", id]]) {
        await denied(guest, name, data, "unauthenticated");
      }
      assert.deepEqual(await owner.call("upsertGroup", group), {ok: true});
      const created = (await ref.get()).data();
      assert.equal(created.adminId, ownerId);
      assert.deepEqual(created.members, group.members);
      assert.deepEqual(await member.call("confirmGroupMembership", id), {exists: true, member: true});
      assert.equal((await getDocFromServer(doc(member.db, groupPath))).get("name"), group.name);
      await assert.rejects(getDocFromServer(doc(outsider.db, groupPath)), {code: "permission-denied"});
      await assert.rejects(setDoc(doc(owner.db, groupPath), {name: "Direct write"}, {merge: true}),
          {code: "permission-denied"});
      await denied(member, "upsertGroup", {...group, name: "Unauthorized rename"});
      await denied(member, "deleteGroup", id);
      await denied(owner, "leaveGroup", id, "failed-precondition");
      assert.equal((await ref.get()).get("name"), group.name);
      assert.deepEqual(await outsider.call("leaveGroup", id), {ok: true, changed: false});

      const updated = {...group, name: "Renamed group"};
      assert.deepEqual(await owner.call("upsertGroup", updated), {ok: true});
      const afterUpdate = (await ref.get()).data();
      assert.equal(afterUpdate.name, updated.name);
      assert.equal(afterUpdate.createdAt.isEqual(created.createdAt), true);
      assert.deepEqual(await member.call("leaveGroup", id), {ok: true, changed: true});
      assert.deepEqual(await member.call("leaveGroup", id), {ok: true, changed: false});
      assert.deepEqual((await ref.get()).get("members"), [ownerId]);
      assert.deepEqual(await member.call("confirmGroupMembership", id), {exists: true, member: false});
      await assert.rejects(getDocFromServer(doc(member.db, groupPath)), {code: "permission-denied"});
      assert.deepEqual(await owner.call("deleteGroup", id), {ok: true});
      assert.equal((await ref.get()).exists, false);
      assert.deepEqual(await owner.call("confirmGroupMembership", id), {exists: false, member: false});
    });
