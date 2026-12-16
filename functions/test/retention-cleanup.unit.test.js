"use strict";

const assert = require("node:assert/strict");
const {test} = require("node:test");
const {runRetentionCleanup} = require("../retention-cleanup");

class FakeTimestamp {
  constructor(millis) {
    this.millis = millis;
  }
  toMillis() {
    return this.millis;
  }
  static fromMillis(millis) {
    return new FakeTimestamp(millis);
  }
}

class FakeSnapshot {
  constructor(ref, data) {
    this.ref = ref;
    this.id = ref.id;
    this.exists = data !== undefined;
    this._data = data;
  }
  data() {
    return this._data;
  }
  get(field) {
    return this._data && this._data[field];
  }
}

class FakeDocumentRef {
  constructor(db, path) {
    this.db = db;
    this.path = path;
    this.id = path.split("/").at(-1);
  }
  collection(name) {
    return new FakeQuery(this.db, `${this.path}/${name}`);
  }
  async get() {
    return this.db.snapshot(this);
  }
}

class FakeQuery {
  constructor(db, path, filters = [], queryLimit = Number.MAX_SAFE_INTEGER) {
    this.db = db;
    this.path = path;
    this.filters = filters;
    this.queryLimit = queryLimit;
    this.isQuery = true;
  }
  where(field, operator, value) {
    return new FakeQuery(this.db, this.path, [...this.filters, {field, operator, value}],
        this.queryLimit);
  }
  limit(value) {
    return new FakeQuery(this.db, this.path, this.filters, value);
  }
  doc(id) {
    return new FakeDocumentRef(this.db, `${this.path}/${id}`);
  }
  async get() {
    this.db.queries.push({path: this.path, limit: this.queryLimit, filters: this.filters});
    const depth = this.path.split("/").length + 1;
    const docs = [];
    for (const [path, data] of this.db.docs) {
      if (!path.startsWith(`${this.path}/`) || path.split("/").length !== depth) continue;
      const matches = this.filters.every(({field, operator, value}) => {
        const actual = data[field];
        if (operator === "==") return actual === value;
        if (operator !== "<") throw new Error(`unsupported operator ${operator}`);
        if (value instanceof FakeTimestamp) {
          return actual instanceof FakeTimestamp && actual.toMillis() < value.toMillis();
        }
        return typeof actual === "number" && actual < value;
      });
      if (matches) docs.push(new FakeSnapshot(new FakeDocumentRef(this.db, path), data));
    }
    const limited = docs.slice(0, this.queryLimit);
    return {docs: limited, size: limited.length, empty: limited.length === 0};
  }
}

class FakeTransaction {
  constructor(db) {
    this.db = db;
    this.operations = [];
  }
  async get(target) {
    return target.isQuery ? target.get() : this.db.snapshot(target);
  }
  delete(ref) {
    this.operations.push({kind: "delete", ref});
  }
  update(ref, patch) {
    this.operations.push({kind: "update", ref, patch});
  }
  commit() {
    for (const operation of this.operations) {
      this.db.writes.push(`${operation.kind}:${operation.ref.path}`);
      if (operation.kind === "delete") this.db.docs.delete(operation.ref.path);
      else this.db.docs.set(operation.ref.path, {
        ...this.db.docs.get(operation.ref.path), ...operation.patch,
      });
    }
  }
}

class FakeFirestore {
  constructor(seed = {}) {
    this.docs = new Map(Object.entries(seed));
    this.writes = [];
    this.queries = [];
    this.transactionHooks = [];
  }
  collection(path) {
    return new FakeQuery(this, path);
  }
  snapshot(ref) {
    return new FakeSnapshot(ref, this.docs.get(ref.path));
  }
  async runTransaction(callback) {
    const hook = this.transactionHooks.shift();
    if (hook) hook(this);
    const transaction = new FakeTransaction(this);
    const result = await callback(transaction);
    transaction.commit();
    return result;
  }
}

const quietLogger = {info() {}, error() {}};
const oldTimestamp = new FakeTimestamp(1_000);
const nowMillis = 10 * 24 * 60 * 60 * 1000;

function options(overrides = {}) {
  return {
    dryRun: false,
    retentionMs: 7 * 24 * 60 * 60 * 1000,
    parentPageSize: 20,
    childPageSize: 20,
    flatPageSize: 20,
    maxScanned: 100,
    maxDeletes: 100,
    maxRuntimeMs: 60_000,
    ...overrides,
  };
}

test("runner dry-run reports work but performs zero writes", async () => {
  const db = new FakeFirestore({
    "calls/call-ts": {state: "ended", createdAt: oldTimestamp},
    "calls/call-ts/candidates/a": {candidate: "a"},
    "messages/msg-number": {createdAt: 1_000},
    "receipts/msg-number": {createdAt: oldTimestamp},
  });
  const metrics = await runRetentionCleanup({
    db, Timestamp: FakeTimestamp, nowMillis,
    options: options({dryRun: true}), logger: quietLogger,
  });
  assert.deepEqual(db.writes, []);
  assert.equal(metrics.wouldDelete.callCandidates, 1);
  assert.equal(metrics.wouldDelete.calls, 1);
  assert.equal(metrics.wouldDelete.messages, 1);
  assert.equal(metrics.wouldDelete.receipts, 1);
});

test("transaction recheck preserves calls answered and transfers accepted after query", async () => {
  const db = new FakeFirestore({
    "calls/raced-call": {state: "ended", createdAt: oldTimestamp},
    "transfers/raced-transfer": {state: "pending", createdAt: 1_000},
  });
  db.transactionHooks.push(
      (store) => store.docs.set("calls/raced-call", {state: "answered", createdAt: oldTimestamp}),
      (store) => store.docs.set("transfers/raced-transfer", {state: "accepted", createdAt: 1_000}));
  await runRetentionCleanup({
    db, Timestamp: FakeTimestamp, nowMillis, options: options(), logger: quietLogger,
  });
  assert.equal(db.docs.get("calls/raced-call").state, "answered");
  assert.equal(db.docs.get("transfers/raced-transfer").state, "accepted");
  assert.deepEqual(db.writes, []);
});

test("runner pages children before parent across runs and handles both timestamp types", async () => {
  const db = new FakeFirestore({
    "calls/paged-call": {state: "ended", createdAt: oldTimestamp},
    "calls/paged-call/candidates/1": {candidate: "1"},
    "calls/paged-call/candidates/2": {candidate: "2"},
    "calls/paged-call/candidates/3": {candidate: "3"},
    "transfers/numeric-transfer": {state: "done", createdAt: 1_000},
    "messages/numeric-message": {createdAt: 1_000},
    "receipts/numeric-message": {createdAt: oldTimestamp},
  });
  const bounded = options({childPageSize: 2, maxDeletes: 100});
  await runRetentionCleanup({
    db, Timestamp: FakeTimestamp, nowMillis, options: bounded, logger: quietLogger,
  });
  assert.equal(db.docs.has("calls/paged-call"), true);
  assert.equal([...db.docs.keys()].filter((path) => path.startsWith(
      "calls/paged-call/candidates/")).length, 1);
  assert.equal(db.docs.has("transfers/numeric-transfer"), false);
  assert.equal(db.docs.has("messages/numeric-message"), false);
  const receiptDelete = db.writes.indexOf("delete:receipts/numeric-message");
  const messageDelete = db.writes.indexOf("delete:messages/numeric-message");
  assert.ok(receiptDelete >= 0 && receiptDelete < messageDelete);

  await runRetentionCleanup({
    db, Timestamp: FakeTimestamp, nowMillis, options: bounded, logger: quietLogger,
  });
  const lastChildDelete = db.writes.lastIndexOf("delete:calls/paged-call/candidates/3");
  const parentDelete = db.writes.lastIndexOf("delete:calls/paged-call");
  assert.ok(lastChildDelete >= 0 && lastChildDelete < parentDelete);
  assert.equal(db.docs.has("calls/paged-call"), false);
});

test("domain quotas bound backlog and still let message and receipt cleanup progress", async () => {
  const seed = {};
  for (let index = 0; index < 20; index++) {
    seed[`calls/backlog-${index}`] = {state: "ended", createdAt: 1_000};
  }
  seed["messages/flat-progress"] = {createdAt: 1_000};
  seed["receipts/flat-progress"] = {createdAt: oldTimestamp};
  seed["receipts/orphan-progress"] = {createdAt: 1_000};
  const db = new FakeFirestore(seed);
  const metrics = await runRetentionCleanup({
    db, Timestamp: FakeTimestamp, nowMillis,
    options: options({maxScanned: 8, maxDeletes: 8}), logger: quietLogger,
  });
  assert.equal(db.docs.has("messages/flat-progress"), false);
  assert.equal(db.docs.has("receipts/flat-progress"), false);
  assert.equal(db.docs.has("receipts/orphan-progress"), false);
  assert.ok([...db.docs.keys()].some((path) => path.startsWith("calls/backlog-")));
  const scanned = Object.values(metrics.scanned).reduce((sum, value) => sum + value, 0);
  const mutations = Object.values(metrics.deleted).reduce((sum, value) => sum + value, 0) +
    Object.values(metrics.expired).reduce((sum, value) => sum + value, 0);
  assert.ok(scanned <= 24);
  assert.ok(mutations <= 26);
});

test("per-run lane slices prevent transfer starvation behind call timestamp backlog", async () => {
  const seed = {
    "transfers/legacy-transfer": {state: "done", createdAt: 1_000},
  };
  for (let index = 0; index < 100; index++) {
    seed[`calls/timestamp-backlog-${index}`] = {state: "ended", createdAt: oldTimestamp};
  }
  const db = new FakeFirestore(seed);
  await runRetentionCleanup({
    db,
    Timestamp: FakeTimestamp,
    nowMillis: 20 * 24 * 60 * 60 * 1000,
    options: options({maxScanned: 4, maxDeletes: 5}),
    logger: quietLogger,
  });
  assert.equal(db.docs.has("transfers/legacy-transfer"), false);
  const signalQueries = db.queries.filter(({path, filters}) =>
    (path === "calls" || path === "transfers") &&
    filters.some(({field}) => field === "state"));
  assert.ok(signalQueries.length > 0);
  assert.ok(signalQueries.every(({limit}) => limit <= 1));
});

test("per-run flat lane slices reach legacy numeric data despite timestamp backlog", async () => {
  const seed = {
    "messages/legacy-progress": {createdAt: 1_000},
  };
  for (let index = 0; index < 100; index++) {
    seed[`messages/timestamp-backlog-${index}`] = {createdAt: oldTimestamp};
  }
  const db = new FakeFirestore(seed);
  await runRetentionCleanup({
    db,
    Timestamp: FakeTimestamp,
    nowMillis: 20 * 24 * 60 * 60 * 1000,
    options: options({maxScanned: 4, maxDeletes: 5}),
    logger: quietLogger,
  });
  assert.equal(db.docs.has("messages/legacy-progress"), false);
  assert.ok([...db.docs.keys()].some((path) => path.startsWith("messages/timestamp-backlog-")));
  const messageQueries = db.queries.filter(({path}) => path === "messages");
  assert.ok(messageQueries.length > 0);
  assert.ok(messageQueries.every(({limit}) => limit <= 1));
});

test("minimum caps progress every terminal, expiry, and timestamp-type lane per run", async () => {
  const seed = {};
  const terminal = {
    calls: ["ended", "declined", "expired"],
    transfers: ["done", "failed", "expired", "rejected", "rejected_busy"],
  };
  for (const [collection, states] of Object.entries(terminal)) {
    for (const state of states) {
      seed[`${collection}/${state}-ts`] = {state, createdAt: oldTimestamp};
      seed[`${collection}/${state}-number`] = {state, createdAt: 1_000};
    }
  }
  seed["calls/ringing-ts"] = {state: "ringing", createdAt: oldTimestamp};
  seed["calls/ringing-number"] = {state: "ringing", createdAt: 1_000};
  seed["transfers/pending-ts"] = {state: "pending", createdAt: oldTimestamp};
  seed["transfers/pending-number"] = {state: "pending", createdAt: 1_000};
  seed["messages/message-ts"] = {createdAt: oldTimestamp};
  seed["messages/message-number"] = {createdAt: 1_000};
  seed["receipts/message-ts"] = {createdAt: oldTimestamp};
  seed["receipts/message-number"] = {createdAt: 1_000};
  seed["receipts/orphan-ts"] = {createdAt: oldTimestamp};
  seed["receipts/orphan-number"] = {createdAt: 1_000};
  const db = new FakeFirestore(seed);

  const metrics = await runRetentionCleanup({
    db, Timestamp: FakeTimestamp, nowMillis,
    options: options({maxScanned: 1, maxDeletes: 1}), logger: quietLogger,
  });

  for (const [collection, states] of Object.entries(terminal)) {
    for (const state of states) {
      assert.equal(db.docs.has(`${collection}/${state}-ts`), false);
      assert.equal(db.docs.has(`${collection}/${state}-number`), false);
    }
  }
  assert.equal(db.docs.get("calls/ringing-ts").state, "expired");
  assert.equal(db.docs.get("calls/ringing-number").state, "expired");
  assert.equal(db.docs.get("transfers/pending-ts").state, "expired");
  assert.equal(db.docs.get("transfers/pending-number").state, "expired");
  for (const path of [
    "messages/message-ts", "messages/message-number",
    "receipts/message-ts", "receipts/message-number",
    "receipts/orphan-ts", "receipts/orphan-number",
  ]) assert.equal(db.docs.has(path), false);

  const stateQueries = db.queries.filter(({path, filters}) =>
    (path === "calls" || path === "transfers") &&
    filters.some(({field}) => field === "state"));
  assert.equal(stateQueries.length, 20);
  assert.ok(stateQueries.every(({limit}) => limit === 1));
  assert.equal(db.queries.filter(({path}) => path === "messages").length, 2);
  assert.equal(db.queries.filter(({path}) => path === "receipts").length, 2);
  const scanned = Object.values(metrics.scanned).reduce((sum, value) => sum + value, 0);
  const mutations = Object.values(metrics.deleted).reduce((sum, value) => sum + value, 0) +
    Object.values(metrics.expired).reduce((sum, value) => sum + value, 0);
  assert.equal(scanned, 24);
  assert.equal(mutations, 26);
});
