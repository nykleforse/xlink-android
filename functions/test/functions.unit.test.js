"use strict";

const assert = require("node:assert/strict");
const {test} = require("node:test");
const {
  registrationGroups, invalidTokenIndexes, retryableTokenIndexes,
} = require("../notification-tokens");
const {
  claimsForAuthoritativeBinding, claimsWithLocalId, deviceBindingBelongsTo, isBoundedBase64,
  nextDevices,
  previousBindingCleanupLocalId,
} = require("../binding-policy");
const {groupLeavePlan, groupMembershipResult, normalizedGroup} = require("../group-policy");
const {
  DAY_MS, EXPIRABLE_STATES, HARD_LIMITS, MIN_MUTATIONS_PER_RUN, MIN_SCANS_PER_RUN,
  cleanupOptionsFromEnv, expiryReason, flatDeletionPlan, isStale, markUnique,
  signalDeletionPlan, staleStateQuery, terminalReason, timestampMillis,
} = require("../retention-cleanup");
const {
  CoturnRestCredentialIssuer, DEFAULT_TTL_SECONDS, MAX_REQUESTS_PER_WINDOW,
  MeteredCredentialIssuer, configFromEnvironment, createGetTurnCredentialsHandler,
  credentialIssuerFor, rateLimitDecision,
} = require("../turn-credentials");
const {notifyMessageCreated} = require("../index");

test("multidevice token lookup is distinct and ignores malformed documents", () => {
  assert.deepEqual([...registrationGroups([
    {token: "device-a"}, {token: "device-b"}, {token: "device-a"},
    {token: ""}, {token: null}, {},
  ]).keys()], ["device-a", "device-b"]);
});

test("invalid registration responses select only stale token indexes", () => {
  assert.deepEqual(invalidTokenIndexes([
    {success: true},
    {success: false, error: {code: "messaging/registration-token-not-registered"}},
    {success: false, error: {code: "messaging/internal-error"}},
    {success: false, error: {code: "messaging/invalid-registration-token"}},
  ]), [1, 3]);
});

test("transient notification failures remain eligible for trigger retry", () => {
  assert.deepEqual(retryableTokenIndexes([
    {success: true},
    {success: false, error: {code: "messaging/registration-token-not-registered"}},
    {success: false, error: {code: "messaging/internal-error"}},
    {success: false, error: {code: "messaging/mismatched-credential"}},
  ]), [2]);
});

test("message push is a retryable post-create trigger", () => {
  const trigger = notifyMessageCreated.__trigger || notifyMessageCreated.__endpoint;
  assert.ok(trigger);
  assert.equal(
    trigger.eventTrigger.eventType,
    "google.cloud.firestore.document.v1.created",
  );
  assert.equal(
    trigger.eventTrigger.eventFilterPathPatterns.document,
    "messages/{messageId}",
  );
  assert.equal(trigger.eventTrigger.retry, true);
});

test("binding policy keeps three newest devices and preserves unrelated claims", () => {
  const result = nextDevices({old: 1, middle: 2, recent: 3}, "new", 4, 3);
  assert.deepEqual(result.devices, {middle: 2, recent: 3, new: 4});
  assert.deepEqual(result.evicted, ["old"]);
  assert.deepEqual(claimsWithLocalId({admin: true}, "ALICE001"), {
    admin: true, localId: "ALICE001",
  });
});

test("binding payload policy rejects malformed and oversized base64", () => {
  assert.equal(isBoundedBase64(Buffer.alloc(32).toString("base64"), 32, 64), true);
  assert.equal(isBoundedBase64("not base64", 1, 64), false);
  assert.equal(isBoundedBase64(Buffer.alloc(65).toString("base64"), 1, 64), false);
});

test("token grouping rejects oversized tokens and keeps all references to duplicates", () => {
  const groups = registrationGroups([
    {token: "a", ref: "one"}, {token: "a", ref: "two"},
    {token: "x".repeat(4097)},
  ]);
  assert.deepEqual([...groups.keys()], ["a"]);
  assert.deepEqual(groups.get("a").map(({ref}) => ref), ["one", "two"]);
});

test("rebind cleanup does not depend on the previous binding document", () => {
  assert.equal(previousBindingCleanupLocalId("OLDID01", "NEWID01"), "OLDID01");
  assert.equal(previousBindingCleanupLocalId("corrupt/id", "NEWID01"), null);
  assert.equal(previousBindingCleanupLocalId("NEWID01", "NEWID01"), null);
});

test("eviction deletes a device mapping only while it still owns the evicted identity", () => {
  assert.equal(deviceBindingBelongsTo("ALICE001", "ALICE001"), true);
  assert.equal(deviceBindingBelongsTo("NEWID001", "ALICE001"), false);
  assert.equal(deviceBindingBelongsTo(null, "ALICE001"), false);
});

test("post-bind claim reconciliation follows authoritative mapping and preserves other claims", () => {
  assert.deepEqual(claimsForAuthoritativeBinding({admin: true, localId: "OLDID01"}, "NEWID01"), {
    admin: true, localId: "NEWID01",
  });
  assert.deepEqual(claimsForAuthoritativeBinding({admin: true, localId: "OLDID01"}, null), {
    admin: true,
  });
  assert.deepEqual(claimsForAuthoritativeBinding({admin: true, localId: "OLDID01"}, "bad/id"), {
    admin: true,
  });
});

test("group policy validates every member, uniqueness, and exact payload", () => {
  assert.deepEqual(normalizedGroup({
    groupId: "GROUP-001", name: "Friends", members: ["ALICE001", "BOB002"],
  }, "ALICE001"), {
    groupId: "GROUP-001", name: "Friends", members: ["ALICE001", "BOB002"], adminId: "ALICE001",
  });
  assert.throws(() => normalizedGroup({
    groupId: "GROUP001", name: "Friends", members: ["ALICE001", "bad/id"],
  }, "ALICE001"), /members/);
  assert.throws(() => normalizedGroup({
    groupId: "GROUP001", name: "Friends", members: ["ALICE001", "ALICE001"],
  }, "ALICE001"), /members/);
  assert.throws(() => normalizedGroup({
    groupId: "GROUP001", name: "Friends", members: ["ALICE001"], extra: true,
  }, "ALICE001"), /payload/);
});

test("group leave removes non-admin, is idempotent for nonmember, and blocks admin", () => {
  const group = {adminId: "ALICE001", members: ["ALICE001", "BOB002"]};
  assert.deepEqual(groupLeavePlan(group, "BOB002"), {
    members: ["ALICE001"], changed: true,
  });
  assert.deepEqual(groupLeavePlan(group, "CHARLIE003"), {
    members: ["ALICE001", "BOB002"], changed: false,
  });
  assert.throws(() => groupLeavePlan(group, "ALICE001"), /admin must delete/);
});

test("group membership confirmation distinguishes missing, member, nonmember, and malformed", () => {
  assert.deepEqual(groupMembershipResult(false, null, "BOB002"), {exists: false, member: false});
  assert.deepEqual(groupMembershipResult(true, {
    members: ["ALICE001", "BOB002"],
  }, "BOB002"), {exists: true, member: true});
  assert.deepEqual(groupMembershipResult(true, {
    members: ["ALICE001"],
  }, "BOB002"), {exists: true, member: false});
  assert.deepEqual(groupMembershipResult(true, {members: "corrupt"}, "BOB002"), {
    exists: true, member: null,
  });
});

test("retention timestamps support Firestore Timestamp and legacy epoch millis", () => {
  const firestoreTimestamp = {toMillis: () => 1_700_000_000_000};
  assert.equal(timestampMillis(firestoreTimestamp), 1_700_000_000_000);
  assert.equal(timestampMillis(1_700_000_000_001), 1_700_000_000_001);
  assert.equal(timestampMillis("1700000000000"), null);
  assert.equal(isStale({createdAt: firestoreTimestamp}, 1_700_000_000_001), true);
  assert.equal(isStale({createdAt: 1_700_000_000_001}, 1_700_000_000_001), false);
});

test("retention deletes only stale terminal signaling parents", () => {
  const cutoff = 2_000;
  for (const state of ["ended", "declined", "expired"]) {
    assert.equal(terminalReason("calls", {state, createdAt: 1_000}, cutoff), "eligible");
  }
  assert.equal(terminalReason("calls", {state: "declined", createdAt: 2_000}, cutoff), "fresh");
  assert.equal(terminalReason("calls", {state: "answered", createdAt: 1}, cutoff), "active");
  for (const state of ["done", "failed", "expired", "rejected", "rejected_busy"]) {
    assert.equal(terminalReason("transfers", {state, createdAt: 1_000}, cutoff), "eligible");
  }
  assert.equal(terminalReason("transfers", {state: "accepted", createdAt: 1}, cutoff), "active");
  assert.equal(terminalReason("transfers", {state: "failed"}, cutoff), "malformed");
  assert.deepEqual(EXPIRABLE_STATES, {calls: "ringing", transfers: "pending"});
});

test("signal retention query filters stale createdAt before applying page limit", () => {
  const operations = [];
  const query = {
    where(field, operator, value) {
      operations.push(["where", field, operator, value]);
      return this;
    },
    limit(value) {
      operations.push(["limit", value]);
      return this;
    },
  };
  assert.equal(staleStateQuery(query, "ended", 2_000, 100), query);
  assert.deepEqual(operations, [
    ["where", "state", "==", "ended"],
    ["where", "createdAt", "<", 2_000],
    ["limit", 100],
  ]);
});

test("fresh prefix cannot starve stale terminal signaling documents", async () => {
  class MemoryQuery {
    constructor(rows) {
      this.rows = rows;
    }
    where(field, operator, value) {
      assert.ok(operator === "==" || operator === "<");
      this.rows = this.rows.filter((row) => operator === "==" ?
        row[field] === value : row[field] < value);
      return this;
    }
    limit(value) {
      this.rows = this.rows.slice(0, value);
      return this;
    }
    async get() {
      return this.rows;
    }
  }
  const freshPrefix = Array.from({length: 100}, (_, index) => ({
    id: `fresh-${index}`, state: "ended", createdAt: 3_000 + index,
  }));
  const stale = {id: "stale-behind-prefix", state: "ended", createdAt: 1_000};
  const result = await staleStateQuery(new MemoryQuery([...freshPrefix, stale]),
      "ended", 2_000, 1).get();
  assert.deepEqual(result, [stale]);
});

test("stale offers expire only while still ringing or pending", () => {
  assert.equal(expiryReason({state: "ringing", createdAt: 1}, "ringing", 2_000), "eligible");
  assert.equal(expiryReason({state: "answered", createdAt: 1}, "ringing", 2_000), "active");
  assert.equal(expiryReason({state: "pending", createdAt: 1}, "pending", 2_000), "eligible");
  assert.equal(expiryReason({state: "accepted", createdAt: 1}, "pending", 2_000), "active");
  assert.equal(expiryReason({state: "ringing", createdAt: 2_000}, "ringing", 2_000), "fresh");
  assert.equal(expiryReason({state: "pending"}, "pending", 2_000), "malformed");
});

test("signal cleanup rechecks current parent, deletes children first, and pages large subcollections", () => {
  const refs = ["child-1", "child-2", "child-3"];
  assert.deepEqual(signalDeletionPlan("calls", {state: "answered", createdAt: 1}, 2_000, refs, 2), {
    reason: "active", refs: [], deleteParent: false,
  });
  assert.deepEqual(signalDeletionPlan("calls", {state: "ended", createdAt: 1}, 2_000, refs, 2), {
    reason: "eligible", refs: ["child-1", "child-2"], deleteParent: false,
  });
  assert.deepEqual(signalDeletionPlan("calls", {state: "ended", createdAt: 1}, 2_000,
      refs.slice(0, 2), 2), {
    reason: "eligible", refs: ["child-1", "child-2"], deleteParent: true,
  });
  assert.deepEqual(signalDeletionPlan("calls", {state: "ended", createdAt: 1}, 2_000,
      refs.slice(0, 2), 2, 2), {
    reason: "eligible", refs: ["child-1", "child-2"], deleteParent: false,
  });
});

test("dry-run dedup records each document once", () => {
  const seen = new Set();
  assert.equal(markUnique(seen, "same-document"), true);
  assert.equal(markUnique(seen, "same-document"), false);
  assert.equal(markUnique(seen, "different-document"), true);
  assert.equal(seen.size, 2);
  assert.deepEqual(flatDeletionPlan(2, true), {receipt: 1, parent: 1});
  assert.deepEqual(flatDeletionPlan(1, true), {receipt: 1, parent: 0});
  assert.deepEqual(flatDeletionPlan(1, false), {receipt: 0, parent: 1});
  assert.deepEqual(flatDeletionPlan(0, true), {receipt: 0, parent: 0});
});

test("retention configuration is dry-run by default and bounded", () => {
  const defaults = cleanupOptionsFromEnv({});
  assert.equal(cleanupOptionsFromEnv({RETENTION_CLEANUP_DRY_RUN: "false"}).dryRun, true);
  assert.equal(cleanupOptionsFromEnv({RETENTION_CLEANUP_ALLOW_MUTATIONS: "true"}).dryRun, true);
  assert.equal(defaults.dryRun, true);
  assert.equal(defaults.retentionMs, 7 * DAY_MS);
  const enabled = cleanupOptionsFromEnv({
    RETENTION_CLEANUP_DRY_RUN: "false",
    RETENTION_CLEANUP_ALLOW_MUTATIONS: "true",
    RETENTION_CLEANUP_CHILD_PAGE: "9999",
    RETENTION_CLEANUP_FLAT_PAGE: "9999",
    RETENTION_CLEANUP_MAX_RUNTIME_MS: "3000",
  });
  assert.equal(enabled.dryRun, false);
  assert.equal(enabled.childPageSize, 450);
  assert.equal(enabled.flatPageSize, 450);
  assert.equal(enabled.maxRuntimeMs, 3000);
  const capped = cleanupOptionsFromEnv({
    RETENTION_CLEANUP_RETENTION_DAYS: "999999",
    RETENTION_CLEANUP_MAX_SCANNED: "999999",
    RETENTION_CLEANUP_MAX_DELETES: "999999",
    RETENTION_CLEANUP_MAX_RUNTIME_MS: "999999999",
  });
  assert.equal(capped.retentionMs, HARD_LIMITS.retentionDays * DAY_MS);
  assert.equal(capped.maxScanned, HARD_LIMITS.maxScanned);
  assert.equal(capped.maxDeletes, HARD_LIMITS.maxDeletes);
  assert.equal(capped.maxRuntimeMs, HARD_LIMITS.maxRuntimeMs);
  const minimum = cleanupOptionsFromEnv({
    RETENTION_CLEANUP_MAX_SCANNED: "1", RETENTION_CLEANUP_MAX_DELETES: "1",
  });
  assert.equal(minimum.maxScanned, MIN_SCANS_PER_RUN);
  assert.equal(minimum.maxDeletes, MIN_MUTATIONS_PER_RUN);
});

test("TURN credentials stay disabled until trusted URLs and secret are configured", () => {
  assert.equal(configFromEnvironment({}), null);
  assert.equal(configFromEnvironment({
    TURN_URLS: '["turn:relay.example:3478"]', TURN_SHARED_SECRET: "x".repeat(32),
  }), null);
  assert.equal(configFromEnvironment({
    TURN_PROVIDER: "metered", TURN_URLS: '["turn:relay.example:3478"]',
    TURN_SHARED_SECRET: "x".repeat(32),
  }), null);
  assert.equal(configFromEnvironment({
    TURN_PROVIDER: "coturn-rest", TURN_URLS: '["turn:relay.example:3478"]',
  }), null);
  assert.equal(configFromEnvironment({
    TURN_PROVIDER: "coturn-rest",
    TURN_URLS: '["turn:relay.example:3478"]',
    TURN_SHARED_SECRET: "too-short",
  }), null);
});

test("TURN configuration accepts bounded coturn URLs and rejects unsafe input", () => {
  const secret = "s".repeat(32);
  assert.deepEqual(configFromEnvironment({
    TURN_PROVIDER: "coturn-rest",
    TURN_URLS: '["turn:relay.example:3478?transport=udp","turns:relay.example:5349?transport=tcp"]',
    TURN_SHARED_SECRET: secret,
  }), {
    provider: "coturn-rest",
    urls: ["turn:relay.example:3478?transport=udp", "turns:relay.example:5349?transport=tcp"],
    secret,
    ttlSeconds: DEFAULT_TTL_SECONDS,
  });
  assert.equal(configFromEnvironment({
    TURN_PROVIDER: "coturn-rest",
    TURN_URLS: '["https://relay.example"]', TURN_SHARED_SECRET: secret,
  }), null);
  assert.equal(configFromEnvironment({
    TURN_PROVIDER: "coturn-rest",
    TURN_URLS: JSON.stringify(Array.from({length: 9}, (_, i) => `turn:r${i}.example:3478`)),
    TURN_SHARED_SECRET: secret,
  }), null);
  assert.equal(configFromEnvironment({
    TURN_PROVIDER: "coturn-rest",
    TURN_URLS: '["turn:user:pass@relay.example:3478"]', TURN_SHARED_SECRET: secret,
  }), null);
  assert.equal(configFromEnvironment({
    TURN_PROVIDER: "coturn-rest",
    TURN_URLS: '["turn:relay.example:3478"]', TURN_SHARED_SECRET: secret,
    TURN_TTL_SECONDS: "59",
  }), null);
  assert.equal(configFromEnvironment({
    TURN_PROVIDER: "coturn-rest",
    TURN_URLS: '["turn:relay.example:3478"]', TURN_SHARED_SECRET: secret,
    TURN_TTL_SECONDS: "3601",
  }), null);
});

test("coturn REST issuer returns expiring opaque HMAC credentials without identity leakage", () => {
  const provider = new CoturnRestCredentialIssuer({
    urls: ["turn:relay.example:3478?transport=udp"],
    secret: "0123456789abcdef0123456789abcdef",
    ttlSeconds: 600,
    randomBytes: () => Buffer.from("00112233445566778899aabbccddeeff", "hex"),
  });
  const result = provider.issue(1_700_000_000_000);
  assert.deepEqual(result, {
    urls: ["turn:relay.example:3478?transport=udp"],
    username: "1700000600:ABEiM0RVZneImaq7zN3u_w",
    credential: "E+q9GPgpBO+BK7xn+5MlZzIOJAs=",
    expiresAt: 1_700_000_600_000,
  });
  assert.equal(JSON.stringify(result).includes("ALICE001"), false);
  assert.equal(JSON.stringify(result).includes("0123456789abcdef"), false);
  assert.throws(() => new CoturnRestCredentialIssuer({
    urls: ["https://relay.example"], secret: "s".repeat(32), ttlSeconds: 600,
  }), /Invalid TURN credential provider configuration/);
  assert.throws(() => credentialIssuerFor({provider: "metered"}),
      /Unsupported TURN credential provider/);
});

test("Metered configuration requires a bounded app domain and credential API key", () => {
  assert.deepEqual(configFromEnvironment({
    TURN_PROVIDER: "metered",
    METERED_DOMAIN: "xxxlinkxxx.metered.live",
    METERED_API_KEY: "metered-api-key",
  }), {
    provider: "metered",
    domain: "xxxlinkxxx.metered.live",
    apiKey: "metered-api-key",
    refreshTtlSeconds: 3000,
  });
  assert.equal(configFromEnvironment({
    TURN_PROVIDER: "metered",
    METERED_DOMAIN: "https://xxxlinkxxx.metered.live",
    METERED_API_KEY: "metered-api-key",
  }), null);
  assert.equal(configFromEnvironment({
    TURN_PROVIDER: "metered",
    METERED_DOMAIN: "xxxlinkxxx.metered.live",
    METERED_API_KEY: "short",
  }), null);
});

test("Metered issuer maps the complete TURN array and keeps the API key out of the result", async () => {
  let requestedUrl = null;
  const issuer = new MeteredCredentialIssuer({
    domain: "xxxlinkxxx.metered.live",
    apiKey: "metered-secret-key",
    fetchImpl: async (url) => {
      requestedUrl = url;
      return {
        ok: true,
        json: async () => [
          {urls: "stun:stun.relay.metered.ca:80"},
          {urls: "turn:global.relay.metered.ca:80", username: "user", credential: "pass"},
          {urls: "turn:global.relay.metered.ca:80?transport=tcp", username: "user", credential: "pass"},
          {urls: "turns:global.relay.metered.ca:443?transport=tcp", username: "user", credential: "pass"},
        ],
      };
    },
  });
  const result = await issuer.issue(1_700_000_000_000);
  assert.equal(requestedUrl,
      "https://xxxlinkxxx.metered.live/api/v1/turn/credentials?apiKey=metered-secret-key");
  assert.deepEqual(result, {
    urls: [
      "turn:global.relay.metered.ca:80",
      "turn:global.relay.metered.ca:80?transport=tcp",
      "turns:global.relay.metered.ca:443?transport=tcp",
    ],
    username: "user",
    credential: "pass",
    expiresAt: 1_700_003_000_000,
  });
  assert.equal(JSON.stringify(result).includes("metered-secret-key"), false);
});

test("TURN rate limit is per uid window and gives bounded retry delay", () => {
  const now = 10_000;
  let state = null;
  for (let count = 1; count <= MAX_REQUESTS_PER_WINDOW; count += 1) {
    const decision = rateLimitDecision(state, now + count);
    assert.equal(decision.allowed, true);
    assert.equal(decision.state.count, count);
    state = decision.state;
  }
  const denied = rateLimitDecision(state, now + 500);
  assert.equal(denied.allowed, false);
  assert.ok(denied.retryAfterSeconds >= 1 && denied.retryAfterSeconds <= 60);
  const reset = rateLimitDecision(state, now + 60_001);
  assert.equal(reset.allowed, true);
  assert.equal(reset.state.count, 1);
});

class FakeHttpsError extends Error {
  constructor(code, message, details) {
    super(message);
    this.code = code;
    this.details = details;
  }
}

class MemoryFirestore {
  constructor(documents = {}) {
    this.documents = new Map(Object.entries(documents));
  }
  collection(name) {
    return {doc: (id) => ({path: `${name}/${id}`})};
  }
  async runTransaction(callback) {
    return callback({
      get: async (ref) => {
        const value = this.documents.get(ref.path);
        return {
          exists: value != null,
          data: () => value,
          get: (field) => value && value[field],
        };
      },
      set: (ref, value) => this.documents.set(ref.path, {...value}),
    });
  }
}

function turnEndpointFixture({bound = true, member = true, enabled = true} = {}) {
  const documents = {};
  if (bound) documents["bindings/ALICE001"] = {devices: member ? {"uid-a": 1} : {"uid-b": 1}};
  const db = new MemoryFirestore(documents);
  const config = enabled ? {
    provider: "coturn-rest",
    urls: ["turn:relay.example:3478"],
    secret: "0123456789abcdef0123456789abcdef",
    ttlSeconds: 600,
  } : null;
  const handler = createGetTurnCredentialsHandler({
    db,
    HttpsError: FakeHttpsError,
    configProvider: () => config,
    nowMillis: () => 1_700_000_000_000,
    randomBytes: () => Buffer.from("00112233445566778899aabbccddeeff", "hex"),
  });
  return {db, handler};
}

function boundTurnRequest(data) {
  return {data, auth: {uid: "uid-a", token: {localId: "ALICE001"}}};
}

test("TURN endpoint accepts null and empty data and returns exact client contract", async () => {
  for (const data of [null, {}]) {
    const {handler} = turnEndpointFixture();
    const result = await handler(boundTurnRequest(data));
    assert.deepEqual(result, {
      urls: ["turn:relay.example:3478"],
      username: "1700000600:ABEiM0RVZneImaq7zN3u_w",
      credential: "E+q9GPgpBO+BK7xn+5MlZzIOJAs=",
      expiresAt: 1_700_000_600_000,
    });
    assert.deepEqual(Object.keys(result).sort(), ["credential", "expiresAt", "urls", "username"]);
  }
});

test("TURN endpoint rejects nonempty data and unauthenticated callers", async () => {
  const {handler} = turnEndpointFixture();
  await assert.rejects(handler(boundTurnRequest({ttl: 3600})),
      (error) => error.code === "invalid-argument");
  await assert.rejects(handler({data: {}}), (error) => error.code === "unauthenticated");
});

test("TURN endpoint requires valid localId claim and authoritative device membership", async () => {
  const {handler} = turnEndpointFixture();
  await assert.rejects(handler({data: {}, auth: {uid: "uid-a", token: {}}}),
      (error) => error.code === "permission-denied");
  await assert.rejects(handler({data: {}, auth: {uid: "uid-a", token: {localId: "bad/id"}}}),
      (error) => error.code === "permission-denied");
  await assert.rejects(turnEndpointFixture({bound: false}).handler(boundTurnRequest({})),
      (error) => error.code === "permission-denied");
  await assert.rejects(turnEndpointFixture({member: false}).handler(boundTurnRequest({})),
      (error) => error.code === "permission-denied");
});

test("TURN endpoint is unavailable when trusted server config is disabled", async () => {
  const {handler, db} = turnEndpointFixture({enabled: false});
  await assert.rejects(handler(boundTurnRequest({})), (error) => error.code === "unavailable");
  assert.equal(db.documents.has("turnCredentialRateLimits/uid-a"), false);
});

test("TURN endpoint transaction enforces per-uid quota before issuing credentials", async () => {
  const {handler, db} = turnEndpointFixture();
  for (let index = 0; index < MAX_REQUESTS_PER_WINDOW; index += 1) {
    await handler(boundTurnRequest({}));
  }
  assert.equal(db.documents.get("turnCredentialRateLimits/uid-a").count,
      MAX_REQUESTS_PER_WINDOW);
  await assert.rejects(handler(boundTurnRequest({})), (error) =>
    error.code === "resource-exhausted" && error.details.retryAfterSeconds === 60);
});
