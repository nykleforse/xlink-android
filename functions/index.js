const {onDocumentCreated, onDocumentWritten} = require("firebase-functions/v2/firestore");
const {onSchedule} = require("firebase-functions/v2/scheduler");
const {onCall, HttpsError} = require("firebase-functions/v2/https");
const logger = require("firebase-functions/logger");
const {defineSecret} = require("firebase-functions/params");
const {initializeApp} = require("firebase-admin/app");
const {getFirestore, Timestamp} = require("firebase-admin/firestore");
const {getMessaging} = require("firebase-admin/messaging");
const {getAuth} = require("firebase-admin/auth");
const crypto = require("crypto");
const {
  boundRegistrations, deleteStaleRegistrations, invalidTokenIndexes, retryableTokenIndexes,
  sendMulticast,
} = require("./notification-tokens");
const {createMessageNotificationHandler, TIMEOUT_SECONDS} = require("./message-notification");
const {
  MAX_DEVICES, claimsForAuthoritativeBinding, claimsWithLocalId, deviceBindingBelongsTo,
  isBoundedBase64, nextDevices,
  previousBindingCleanupLocalId,
} = require("./binding-policy");
const {
  groupLeavePlan, groupMembershipResult, isGroupId, normalizedGroup,
} = require("./group-policy");
const {cleanupOptionsFromEnv, runRetentionCleanup} = require("./retention-cleanup");
const {
  configFromEnvironment, createGetTurnCredentialsHandler,
} = require("./turn-credentials");

initializeApp();

const db = getFirestore();
const messaging = getMessaging();
const auth = getAuth();
const turnSharedSecret = defineSecret("TURN_SHARED_SECRET");

function isShortId(value) {
  return typeof value === "string" && /^[A-Z0-9]{4,32}$/.test(value);
}

function isLegacyLocalId(value) {
  return typeof value === "string" && /^[0-9A-F]{8}$/.test(value);
}

function selfEnrollmentLocalId(pubkeyB64) {
  return crypto.createHash("sha256")
      .update(Buffer.from("xlink-id-v3:", "utf8"))
      .update(Buffer.from(pubkeyB64, "base64"))
      .digest("hex").slice(0, 32).toUpperCase();
}

/**
 * First-device registration. This is intentionally separate from bindLocalId:
 * an existing identity still requires the old-key proof during rotation, while
 * a never-seen identity may be claimed exactly once by the key that signs it.
 */
exports.enrollIdentity = onCall({region: "us-central1"}, async (request) => {
  const uid = request.auth && request.auth.uid;
  if (!uid) throw new HttpsError("unauthenticated", "Sign-in required");
  const {localId, pubkey, signature, ts, idempotencyKey} = request.data || {};
  if (!isShortId(localId) || !isBoundedBase64(pubkey, 32, 2048) ||
      !isBoundedBase64(signature, 8, 256) ||
      typeof ts !== "number" || !Number.isInteger(ts) ||
      typeof idempotencyKey !== "string" || !/^[A-Za-z0-9_-]{16,128}$/.test(idempotencyKey)) {
    throw new HttpsError("invalid-argument", "Invalid enrollment payload");
  }
  // v3 identities are self-describing from their public key. Legacy v2
  // identities use an 8-character KDF-derived ID, so the server cannot
  // recompute that ID from the public key. Allow first enrollment only when
  // the legacy ID is still unclaimed; existing bindings remain protected by
  // the stored public key check below.
  if (selfEnrollmentLocalId(pubkey) !== localId && !isLegacyLocalId(localId)) {
    throw new HttpsError("invalid-argument", "Identity proof does not match localId");
  }
  if (Math.abs(Date.now() - ts) > 60_000) {
    throw new HttpsError("invalid-argument", "ts outside acceptable window");
  }
  if (!verifySignature(localId, uid, ts, pubkey, signature)) {
    throw new HttpsError("permission-denied", "Signature invalid");
  }

  const bindRef = db.collection("bindings").doc(localId);
  const publicKeyRef = db.collection("bindingPublicKeys").doc(localId);
  const uidRef = db.collection("deviceBindings").doc(uid);
  let deviceCount = 0;
  await db.runTransaction(async (transaction) => {
    const existing = await transaction.get(bindRef);
    if (existing.exists) {
      const stored = existing.data() || {};
      const devices = stored.devices && typeof stored.devices === "object" ? stored.devices : {};
      if (stored.pubkey !== pubkey) {
        throw new HttpsError("already-exists", "Identity is already registered");
      }
      const now = Date.now();
      if (!Object.hasOwn(devices, uid)) {
        const next = nextDevices(devices, uid, now, MAX_DEVICES);
        transaction.set(bindRef, {devices: next.devices, updatedAt: now}, {merge: true});
        next.evicted.forEach((oldUid) => transaction.delete(db.collection("deviceBindings").doc(oldUid)));
        transaction.set(uidRef, {localId, updatedAt: now});
        deviceCount = Object.keys(next.devices).length;
      } else {
        deviceCount = Object.keys(devices).length;
      }
      return;
    }
    const now = Date.now();
    const devices = {[uid]: now};
    transaction.set(bindRef, {pubkey, devices, enrollmentKey: idempotencyKey, updatedAt: now});
    transaction.set(publicKeyRef, {pubkey, updatedAt: Timestamp.fromMillis(now)});
    transaction.set(uidRef, {localId, updatedAt: now});
    deviceCount = 1;
  });
  const record = await auth.getUser(uid);
  await auth.setCustomUserClaims(uid, claimsWithLocalId(record.customClaims, localId));
  return {ok: true, devices: deviceCount};
});

/**
 * Callable: bindLocalId
 *
 * Binds the caller's Firebase Auth uid to a localId, proving ownership of the
 * photo+password-derived EC private key via an ECDSA signature.
 *
 * Input (data):
 *   localId   : string — uppercase hex (4–32 chars)
 *   pubkey    : string — X.509 SubjectPublicKeyInfo DER, base64
 *   signature : string — ECDSA P-256 SHA-256 signature over
 *               (localId + "\n" + uid + "\n" + ts), base64
 *
 * Side effects:
 *   bindings/{localId} = { pubkey, devices: { uid: timestampMillis, ... } }
 *   Custom claim { localId } set on the Firebase Auth user.
 *
 * Behavior:
 *   - The localId must already have an authoritative binding reservation.
 *   - Calls verify against the stored key; rotation additionally requires old-key proof.
 *   - LRU eviction: when devices map reaches MAX_DEVICES, the oldest entry
 *     by timestamp is removed before adding the new uid.
 */
exports.bindLocalId = onCall({region: "us-central1"}, async (request) => {
  const uid = request.auth && request.auth.uid;
  if (!uid) throw new HttpsError("unauthenticated", "Sign-in required");

  const {localId, pubkey, signature, ts, prevSignature} = request.data || {};
  if (typeof localId !== "string" || !/^[A-Z0-9]{4,32}$/.test(localId)) {
    throw new HttpsError("invalid-argument", "Invalid localId");
  }
  if (!isBoundedBase64(pubkey, 32, 2048)) {
    throw new HttpsError("invalid-argument", "Invalid pubkey");
  }
  if (!isBoundedBase64(signature, 8, 256)) {
    throw new HttpsError("invalid-argument", "Invalid signature");
  }
  if (typeof ts !== "number" || !Number.isFinite(ts) || !Number.isInteger(ts)) {
    throw new HttpsError("invalid-argument", "Invalid ts");
  }

  // ±60s skew window guards against replay and minor clock drift.
  // The signed blob includes ts, so a captured signature cannot be reused
  // outside this window.
  const now = Date.now();
  if (Math.abs(now - ts) > 60_000) {
    throw new HttpsError("invalid-argument", "ts outside acceptable window");
  }

  const bindRef = db.collection("bindings").doc(localId);
  const publicKeyRef = db.collection("bindingPublicKeys").doc(localId);
  const uidRef = db.collection("deviceBindings").doc(uid);

  // The submitted pubkey must produce a valid signature over
  // (localId + "\n" + uid + "\n" + ts). This proves possession of the
  // private key that pairs with the submitted pubkey — but on its own
  // does NOT prove ownership of the localId. See the rotation branch
  // below for that.
  if (!verifySignature(localId, uid, ts, pubkey, signature)) {
    throw new HttpsError("permission-denied", "Signature invalid");
  }

  let deviceCount = 0;
  await db.runTransaction(async (transaction) => {
    const snap = await transaction.get(bindRef);
    if (!snap.exists) {
      throw new HttpsError("failed-precondition", "Identity is not reserved");
    }
    const stored = snap.data();
    const storedPubkey = stored.pubkey;
    if (typeof storedPubkey !== "string" || storedPubkey.length === 0) {
      throw new HttpsError("failed-precondition", "Identity reservation is invalid");
    }
    if (storedPubkey !== pubkey) {
      // Key rotation. The caller must additionally prove possession of the
      // OLD private key by signing the same blob with it. This closes the
      // identity-hijack window that existed in v1.15.6–v1.15.7, where the
      // server accepted any submitted pubkey on rebind.
      //
      // Legitimate rotation paths (v1→v2 upgrade, password change) must
      // sign with both old and new privkey. They have access to both
      // because both derive from photo + (old or new) password, and the
      // user supplies both passwords during the change UI.
      if (!isBoundedBase64(prevSignature, 8, 256)) {
        throw new HttpsError(
          "permission-denied",
          "Rotation requires prevSignature signed by the stored pubkey"
        );
      }
      if (!verifySignature(localId, uid, ts, storedPubkey, prevSignature)) {
        throw new HttpsError("permission-denied", "prevSignature invalid");
      }
    }
  const uidSnap = await transaction.get(uidRef);
  const previousLocalId = previousBindingCleanupLocalId(
      uidSnap.exists ? uidSnap.get("localId") : null, localId);
  let previousRef = null;
  let previousSnap = null;
  if (previousLocalId) {
    previousRef = db.collection("bindings").doc(previousLocalId);
    previousSnap = await transaction.get(previousRef);
  }

  // Build the new devices map (≤ MAX_DEVICES, LRU eviction).
  const next = nextDevices(stored.devices, uid, now, MAX_DEVICES);
  const devices = next.devices;
  // Read every mapping before writes. A concurrent rebind changes its mapping,
  // causing this transaction to retry instead of deleting the fresh owner.
  const evictedMappings = await Promise.all(next.evicted.map(async (oldestUid) => ({
    uid: oldestUid,
    snapshot: await transaction.get(db.collection("deviceBindings").doc(oldestUid)),
  })));

  if (previousSnap && previousSnap.exists) {
    const previous = previousSnap.data();
    const previousDevices = previous.devices && typeof previous.devices === "object" ?
      {...previous.devices} : {};
    delete previousDevices[uid];
    transaction.update(previousRef, {devices: previousDevices, updatedAt: now});
  }
  if (previousLocalId) {
    // Token cleanup must not depend on the old private binding being readable or valid.
    transaction.delete(db.collection("notificationTokens").doc(previousLocalId)
        .collection("devices").doc(uid));
  }
  evictedMappings.forEach(({uid: oldestUid, snapshot}) => {
    transaction.delete(db.collection("notificationTokens").doc(localId)
        .collection("devices").doc(oldestUid));
    if (snapshot.exists && deviceBindingBelongsTo(snapshot.get("localId"), localId)) {
      transaction.delete(snapshot.ref);
    }
  });
  transaction.set(bindRef, {
    pubkey,
    devices,
    updatedAt: now,
  }, {merge: false});
  transaction.set(publicKeyRef, {
    pubkey,
    updatedAt: Timestamp.fromMillis(now),
  }, {merge: false});
  transaction.set(uidRef, {localId, updatedAt: now}, {merge: false});
  deviceCount = Object.keys(devices).length;
  });

  const record = await auth.getUser(uid);
  await auth.setCustomUserClaims(uid, claimsWithLocalId(record.customClaims, localId));
  // Auth claims are outside the Firestore transaction. Another bind by this UID
  // can commit between our transaction and claim write, so reconcile once to the
  // authoritative uid mapping. Any later race remains fail-closed in rules.
  const authoritative = await uidRef.get();
  const authoritativeLocalId = authoritative.exists ? authoritative.get("localId") : null;
  if (authoritativeLocalId !== localId) {
    const latestRecord = await auth.getUser(uid);
    await auth.setCustomUserClaims(uid,
        claimsForAuthoritativeBinding(latestRecord.customClaims, authoritativeLocalId));
  }

  return {ok: true, devices: deviceCount};
});

async function boundCaller(request, transaction) {
  const uid = request.auth && request.auth.uid;
  const localId = request.auth && request.auth.token && request.auth.token.localId;
  if (!uid) throw new HttpsError("unauthenticated", "Sign-in required");
  if (!isShortId(localId)) throw new HttpsError("permission-denied", "Verified identity required");
  const binding = await transaction.get(db.collection("bindings").doc(localId));
  const devices = binding.exists && binding.get("devices");
  if (!devices || typeof devices !== "object" || !Object.hasOwn(devices, uid)) {
    throw new HttpsError("permission-denied", "Verified device required");
  }
  return localId;
}

const getTurnCredentialsHandler = createGetTurnCredentialsHandler({
  db,
  HttpsError,
  configProvider: () => {
    let secret = null;
    try {
      secret = turnSharedSecret.value();
    } catch (_) {
      // Disabled by default. Do not reveal secret/config details to callers or logs.
    }
    return configFromEnvironment({
      TURN_PROVIDER: process.env.TURN_PROVIDER,
      TURN_URLS: process.env.TURN_URLS,
      TURN_TTL_SECONDS: process.env.TURN_TTL_SECONDS,
      TURN_SHARED_SECRET: secret,
    });
  },
});

exports.getTurnCredentials = onCall({
  region: "us-central1",
  secrets: [turnSharedSecret],
}, getTurnCredentialsHandler);

exports.upsertGroup = onCall({region: "us-central1"}, async (request) => {
  try {
    await db.runTransaction(async (transaction) => {
      const localId = await boundCaller(request, transaction);
      const group = normalizedGroup(request.data, localId);
      const ref = db.collection("groups").doc(group.groupId);
      const existing = await transaction.get(ref);
      if (existing.exists && existing.get("adminId") !== localId) {
        throw new HttpsError("permission-denied", "Only the group admin can update it");
      }
      transaction.set(ref, {
        name: group.name,
        members: group.members,
        adminId: localId,
        createdAt: existing.exists ? existing.get("createdAt") : Timestamp.now(),
      }, {merge: false});
    });
  } catch (error) {
    if (error instanceof HttpsError) throw error;
    throw new HttpsError("invalid-argument", error.message || "Invalid group");
  }
  return {ok: true};
});

exports.deleteGroup = onCall({region: "us-central1"}, async (request) => {
  const groupId = request.data && request.data.groupId;
  if (!isGroupId(groupId)) throw new HttpsError("invalid-argument", "Invalid groupId");
  await db.runTransaction(async (transaction) => {
    const localId = await boundCaller(request, transaction);
    const ref = db.collection("groups").doc(groupId);
    const existing = await transaction.get(ref);
    if (!existing.exists || existing.get("adminId") !== localId) {
      throw new HttpsError("permission-denied", "Only the group admin can delete it");
    }
    transaction.delete(ref);
  });
  return {ok: true};
});

exports.leaveGroup = onCall({region: "us-central1"}, async (request) => {
  const groupId = request.data && request.data.groupId;
  if (!isGroupId(groupId)) throw new HttpsError("invalid-argument", "Invalid groupId");
  let changed;
  try {
    changed = await db.runTransaction(async (transaction) => {
      const localId = await boundCaller(request, transaction);
      const ref = db.collection("groups").doc(groupId);
      const existing = await transaction.get(ref);
      if (!existing.exists) return false;
      const plan = groupLeavePlan(existing.data(), localId);
      if (!plan.changed) return false; // Idempotent for an already-removed member.
      transaction.update(ref, {members: plan.members});
      return true;
    });
  } catch (error) {
    if (error instanceof HttpsError) throw error;
    throw new HttpsError("failed-precondition", error.message || "Cannot leave group");
  }
  return {ok: true, changed};
});

exports.confirmGroupMembership = onCall({region: "us-central1"}, async (request) => {
  const groupId = request.data && request.data.groupId;
  if (!isGroupId(groupId)) throw new HttpsError("invalid-argument", "Invalid groupId");
  return db.runTransaction(async (transaction) => {
    const localId = await boundCaller(request, transaction);
    const existing = await transaction.get(db.collection("groups").doc(groupId));
    return groupMembershipResult(existing.exists, existing.exists ? existing.data() : null, localId);
  });
});

function verifySignature(localId, uid, ts, pubkeyB64, signatureB64) {
  try {
    const pubkeyDer = Buffer.from(pubkeyB64, "base64");
    const signature = Buffer.from(signatureB64, "base64");
    const message = Buffer.from(localId + "\n" + uid + "\n" + ts, "utf8");
    const pubkey = crypto.createPublicKey({
      key: pubkeyDer,
      format: "der",
      type: "spki",
    });
    return crypto.verify("SHA256", message, {
      key: pubkey,
      dsaEncoding: "der",
    }, signature);
  } catch (e) {
    console.warn("verifySignature error", e.message);
    return false;
  }
}

// ────────────────────────────────────────────────────────────────────────────

exports.notifyMessageCreated = onDocumentCreated({
  document: "messages/{messageId}",
  retry: true,
  timeoutSeconds: TIMEOUT_SECONDS,
}, createMessageNotificationHandler({db, messaging, logger, isShortId}));

// Retain encrypted inbox documents long enough for every bound device to save
// them locally. Clients never consume/delete another device's copy.
exports.cleanupExpiredMessages = onSchedule({
  schedule: "every 24 hours",
  region: "us-central1",
  timeoutSeconds: 540,
  maxInstances: 1,
  concurrency: 1,
}, async () => {
  return runRetentionCleanup({
    db,
    Timestamp,
    options: cleanupOptionsFromEnv(process.env),
    logger,
  });
});

exports.notifyIncomingCall = onDocumentWritten("calls/{callId}", async (event) => {
  const after = event.data && event.data.after;
  if (!after || !after.exists) return;

  const call = after.data();
  const before = event.data.before && event.data.before.exists ? event.data.before.data() : null;

  const calleeId = call.calleeId;
  const callerId = call.callerId;
  if (!isShortId(calleeId) || !isShortId(callerId) || calleeId === callerId ||
      typeof call.sessionId !== "string" || call.sessionId.length === 0 ||
      call.sessionId.length > 128) return;

  if (call.state === "ringing") {
    if (before && before.state === "ringing" && before.sessionId === call.sessionId) return;
    await sendToUser(calleeId, {
      type: "call",
      callId: event.params.callId,
      sessionId: String(call.sessionId || ""),
      callerId,
    });
    return;
  }

  if (call.state !== "ended" && call.state !== "declined") return;
  if (before && before.state === call.state) return;

  const cancelTargets = new Set([calleeId]);
  if (call.state === "declined") cancelTargets.add(callerId);

  await Promise.all([...cancelTargets].map(async (userId) => {
    await sendToUser(userId, {
      type: "call_cancel",
      callId: event.params.callId,
      sessionId: String(call.sessionId || call.endedSessionId || call.declinedSessionId || ""),
      state: String(call.state),
    });
  }));
});

async function sendToUser(userId, data) {
  const groups = await boundRegistrations(db, userId);
  const tokens = [...groups.keys()];
  if (tokens.length === 0) return;
  const responses = await sendMulticast(messaging, tokens, data);
  const invalid = invalidTokenIndexes(responses);
  try {
    await deleteStaleRegistrations(db, invalid.flatMap((index) => groups.get(tokens[index])));
  } catch {
    logger.warn("call_push_token_cleanup_failed");
  }
  const failed = responses.filter((result) => !result.success).length - invalid.length;
  if (failed) logger.warn("call_push_failed", {
    failed, retryable: retryableTokenIndexes(responses).length,
  });
}
