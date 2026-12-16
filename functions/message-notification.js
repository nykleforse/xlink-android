"use strict";

const {createHash, randomUUID} = require("node:crypto");
const {
  boundRegistrations, deleteStaleRegistrations, invalidTokenIndexes, retryableTokenIndexes,
  sendMulticast,
} = require("./notification-tokens");

const TIMEOUT_SECONDS = 60;
const LEASE_MS = 2 * TIMEOUT_SECONDS * 1000;
const DAY_MS = 86400000;
const hash = (value) => createHash("sha256").update(value).digest("hex");

function createMessageNotificationHandler({db, messaging, logger, isShortId, now = Date.now}) {
  return async (event) => {
    const message = event.data?.data();
    const messageId = event.params?.messageId;
    if (!message || typeof messageId !== "string" || !messageId ||
        typeof event.id !== "string" || !event.id ||
        !isShortId(message.to) || !isShortId(message.from) || message.to === message.from) return;

    // Firestore IDs can contain user-controlled text. Hash the document ID for tracing.
    const trace = {messageIdHash: hash(messageId)};
    const eventTime = Date.parse(event.time);
    if (!Number.isFinite(eventTime) || now() - eventTime >= DAY_MS) {
      logger.info("message_push_expired", trace);
      return;
    }
    const notificationEventId = hash(event.id);
    const ref = db.collection("messagePushEvents").doc(notificationEventId);
    const tokenKey = (token) => hash(JSON.stringify([event.id, token]));
    const owner = randomUUID();
    try {
      const terminal = await db.runTransaction(async (transaction) => {
        const state = (await transaction.get(ref)).data() || {};
        if (state.complete) return null;
        if (state.leaseUntil > now()) throw new Error("Message push lease held");
        transaction.set(ref, {
          owner, leaseUntil: now() + LEASE_MS,
          expiresAt: state.expiresAt || new Date(now() + 7 * DAY_MS),
        }, {merge: true});
        return new Set(state.terminal || []);
      });
      if (!terminal) {
        logger.info("message_push_duplicate", trace);
        return;
      }

      let groups;
      let tokens;
      let responses;
      try {
        groups = await boundRegistrations(db, message.to);
        tokens = [...groups.keys()].filter((token) => !terminal.has(tokenKey(token)));
        responses = tokens.length ? await sendMulticast(messaging, tokens, {
          type: "message", messageId, notificationEventId,
          canonicalMessageId: message.canonicalMessageId || messageId,
          senderId: message.from, groupId: message.groupId || "", body: "Encrypted message",
        }) : [];
      } catch {
        // Persist the release when no send was attempted, so retries needn't wait for expiry.
        await checkpoint(false);
        throw new Error("Message push preparation failed");
      }
      const retryable = new Set(retryableTokenIndexes(responses));
      tokens.forEach((token, index) => {
        if (!retryable.has(index)) terminal.add(tokenKey(token));
      });
      await checkpoint(retryable.size === 0);

      const invalid = invalidTokenIndexes(responses);
      try {
        await deleteStaleRegistrations(db, invalid.flatMap((index) => groups.get(tokens[index])));
      } catch {
        logger.warn("message_push_token_cleanup_failed", trace);
      }
      const accepted = responses.filter((result) => result.success).length;
      logger.info("message_push_result", {
        ...trace, attempted: tokens.length, accepted,
        invalid: invalid.length, retryable: retryable.size,
        permanent: tokens.length - accepted - invalid.length - retryable.size,
      });
      if (retryable.size) throw new Error("Message push transient failure");

      async function checkpoint(complete) {
        await db.runTransaction(async (transaction) => {
          const state = await transaction.get(ref);
          if (state.get("owner") !== owner) throw new Error("Message push lease lost");
          transaction.update(ref, {terminal: [...terminal], leaseUntil: 0, complete});
        });
      }
    } catch {
      logger.warn("message_push_retry", trace);
      throw new Error("Message push requires retry");
    }
  };
}

module.exports = {createMessageNotificationHandler, TIMEOUT_SECONDS};
