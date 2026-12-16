"use strict";

const assert = require("node:assert/strict");
const {createHash} = require("node:crypto");
const {test} = require("node:test");
const {createMessageNotificationHandler} = require("../message-notification");

const DAY_MS = 86400000;
const ok = {success: true};
const transient = {success: false, error: {code: "messaging/server-unavailable"}};
const invalid = {success: false, error: {code: "messaging/registration-token-not-registered"}};
const permanent = {success: false, error: {code: "messaging/mismatched-credential"}};

function harness(send) {
  const startedAt = Date.parse("2026-12-16T00:00:00Z");
  let now = startedAt;
  const records = new Map();
  const writes = [];
  const logs = [];
  const sent = [];
  function put(path, data) {
    records.set(path, {data, version: (records.get(path)?.version || 0) + 1});
  }
  function ref(path = "") {
    return {
      path,
      doc: (id) => ref(`${path}/${id}`),
      collection: (name) => ref(path ? `${path}/${name}` : name),
      async get() {
        const record = records.get(path);
        return {
          ref: this, exists: Boolean(record),
          data: () => record?.data,
          get: (field) => record?.data[field],
          updateTime: {
            version: record?.version,
            isEqual: (other) => record?.version === other.version,
          },
        };
      },
    };
  }
  const getAll = (...refs) => Promise.all(refs.map((doc) => doc.get()));
  const db = {
    collection: ref().collection, getAll,
    async runTransaction(callback) {
      const pending = [];
      const merge = (doc, data) => pending.push(() => put(doc.path,
          {...records.get(doc.path)?.data, ...data}));
      const result = await callback({
        get: (doc) => doc.get(), getAll, set: merge, update: merge,
        delete: (doc) => pending.push(() => {
          writes.push(doc.path);
          records.delete(doc.path);
        }),
      });
      pending.forEach((write) => write());
      return result;
    },
  };
  const handler = createMessageNotificationHandler({
    db, now: () => now, isShortId: (id) => /^[A-Z0-9]{4,32}$/.test(id),
    messaging: {
      async sendEachForMulticast(payload) {
        sent.push(payload);
        return {responses: await send(payload, sent.length)};
      },
    },
    logger: {info: (...args) => logs.push(args), warn: (...args) => logs.push(args)},
  });
  const register = (uid, token) => put(`notificationTokens/RECIPIENT/devices/${uid}`, {token});
  put("bindings/RECIPIENT", {devices: {one: 1, two: 2, three: 3}});
  register("one", "token-one");
  register("two", "token-two");
  register("three", "token-three");
  register("orphan", "orphan-token");
  const event = {
    id: "event-1", time: new Date(startedAt).toISOString(),
    params: {messageId: "user-controlled-doc-id"},
    data: {data: () => ({to: "RECIPIENT", from: "SENDER", cipherText: "sensitive-ciphertext"})},
  };
  return {handler, event, sent, logs, records, writes, register, put,
    advance: (ms) => { now += ms; }};
}

test("retry sends only unfinished tokens after mixed results; redelivery is a no-op", async () => {
  const h = harness((_, attempt) => attempt === 1 ? [ok, transient, permanent] : [ok]);
  await assert.rejects(h.handler(h.event), /requires retry/);
  await h.handler(h.event);
  await h.handler(h.event);
  assert.deepEqual(h.sent.map(({tokens}) => tokens), [
    ["token-one", "token-two", "token-three"], ["token-two"],
  ]);
  assert.deepEqual(h.sent[0].data, {
    type: "message", messageId: h.event.params.messageId,
    notificationEventId: createHash("sha256").update(h.event.id).digest("hex"),
    canonicalMessageId: h.event.params.messageId, senderId: "SENDER",
    groupId: "", body: "Encrypted message",
  });
  assert.equal(h.sent[1].data.notificationEventId, h.sent[0].data.notificationEventId);
  const [ledger] = [...h.records].filter(([path]) => path.startsWith("messagePushEvents/"));
  assert.equal(ledger[1].data.expiresAt.getTime() - Date.parse(h.event.time), 7 * DAY_MS);
  assert.equal(ledger[1].data.complete, true);
  const output = JSON.stringify([ledger, h.logs]);
  assert.doesNotMatch(output, /token-one|token-two|token-three|SENDER|RECIPIENT|sensitive-ciphertext|user-controlled-doc-id/);
  assert.match(h.logs[0][1].messageIdHash, /^[0-9a-f]{64}$/);
});

test("invalid token cleanup preserves both changed tokens and same-token refreshes", async () => {
  const h = harness(() => {
    h.register("one", "refreshed-token");
    h.register("two", "token-two");
    return [invalid, invalid, invalid];
  });
  await h.handler(h.event);
  assert.deepEqual(h.writes, ["notificationTokens/RECIPIENT/devices/three"]);
  assert.equal(h.records.get("notificationTokens/RECIPIENT/devices/one").data.token,
      "refreshed-token");
  assert.ok(h.records.has("notificationTokens/RECIPIENT/devices/two"));
});

test("concurrent duplicate waits for the first invocation to checkpoint", async () => {
  let started;
  let finish;
  const sending = new Promise((resolve) => { started = resolve; });
  const response = new Promise((resolve) => { finish = resolve; });
  const h = harness(() => { started(); return response; });
  const first = h.handler(h.event);
  await sending;
  await assert.rejects(h.handler(h.event), /requires retry/);
  finish([ok, ok, ok]);
  await first;
  await h.handler(h.event);
  assert.equal(h.sent.length, 1);
});

test("expired redelivery does not suppress a fresh event using the same document ID", async () => {
  const h = harness(({tokens}) => tokens.map(() => ok));
  await h.handler(h.event);
  h.advance(DAY_MS + 1);
  h.put("bindings/RECIPIENT", {devices: {fresh: 1}});
  h.register("fresh", "new-device-token");
  await h.handler(h.event);
  await h.handler({...h.event, id: "event-2",
    time: new Date(Date.parse(h.event.time) + DAY_MS + 1).toISOString()});
  assert.equal(h.sent.length, 2);
  assert.deepEqual(h.sent[1].tokens, ["new-device-token"]);
  assert.notEqual(h.sent[1].data.notificationEventId, h.sent[0].data.notificationEventId);
});

test("batch transport failure retries without deleting registrations or logging raw errors", async () => {
  const h = harness((_, attempt) => {
    if (attempt === 1) throw new Error("raw transport secret");
    return [ok, ok, ok];
  });
  await assert.rejects(h.handler(h.event));
  await h.handler(h.event);
  assert.deepEqual(h.sent[0].tokens, h.sent[1].tokens);
  assert.deepEqual(h.writes, []);
  assert.doesNotMatch(JSON.stringify(h.logs), /raw transport secret/);
});
