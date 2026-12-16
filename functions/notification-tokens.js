"use strict";

const {MAX_DEVICES} = require("./binding-policy");
const TRANSIENT_CODES = new Set([
  "messaging/internal-error", "messaging/server-unavailable", "messaging/unknown-error",
  "messaging/message-rate-exceeded", "messaging/device-message-rate-exceeded",
  "messaging/topics-message-rate-exceeded", "messaging/quota-exceeded",
  "app/network-error", "app/network-timeout",
]);

function registrationGroups(documents) {
  const groups = new Map();
  for (const document of documents) {
    const {token} = document;
    if (typeof token !== "string" || !token.length || token.length > 4096) continue;
    if (!groups.has(token)) groups.set(token, []);
    groups.get(token).push(document);
  }
  return groups;
}

async function boundRegistrations(db, userId) {
  const binding = await db.collection("bindings").doc(userId).get();
  const devices = binding.get("devices");
  if (!devices || typeof devices !== "object" || Array.isArray(devices)) return new Map();
  const uids = Object.keys(devices);
  // A malformed authoritative binding requires repair. Do not pick arbitrary recipients.
  if (!uids.length || uids.length > MAX_DEVICES) return new Map();
  const collection = db.collection("notificationTokens").doc(userId).collection("devices");
  const snapshots = await db.getAll(...uids.map((uid) => collection.doc(uid)));
  return registrationGroups(snapshots.filter((doc) => doc.exists).map((doc) => ({
    token: doc.get("token"), ref: doc.ref, updateTime: doc.updateTime,
  })));
}

async function deleteStaleRegistrations(db, registrations) {
  if (!registrations.length) return;
  await db.runTransaction(async (transaction) => {
    const current = await transaction.getAll(...registrations.map(({ref}) => ref));
    current.forEach((doc, index) => {
      const sent = registrations[index];
      if (doc.exists && doc.get("token") === sent.token &&
          doc.updateTime.isEqual(sent.updateTime)) transaction.delete(doc.ref);
    });
  });
}

function invalidTokenIndexes(responses) {
  return responses.flatMap((result, index) => {
    const code = result.error && result.error.code;
    return !result.success && (code === "messaging/registration-token-not-registered" ||
      code === "messaging/invalid-registration-token") ? [index] : [];
  });
}

function retryableTokenIndexes(responses) {
  return responses.flatMap((result, index) =>
    !result.success && isRetryable(result.error) ? [index] : []);
}

function isRetryable(error) {
  return !error?.code || TRANSIENT_CODES.has(error.code);
}

async function sendMulticast(messaging, tokens, data) {
  try {
    return (await messaging.sendEachForMulticast({
      tokens,
      data: Object.fromEntries(Object.entries(data).map(([key, value]) =>
        [key, value == null ? "" : String(value)])),
      android: {priority: "high", ttl: 30 * 1000},
    })).responses;
  } catch (error) {
    // A batch error carries no reliable per-token evidence for stale cleanup.
    const code = isRetryable(error) ? "messaging/internal-error" : "messaging/invalid-argument";
    return tokens.map(() => ({success: false, error: {code}}));
  }
}

module.exports = {
  boundRegistrations, deleteStaleRegistrations, invalidTokenIndexes, registrationGroups,
  retryableTokenIndexes, sendMulticast,
};
