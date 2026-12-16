"use strict";

const assert = require("node:assert/strict");
const {test} = require("node:test");
const {checkReadiness} = require("../scripts/check-production-readiness");
const {indexes} = require("../../firestore.indexes.json");

function check(env, {ttl = "ACTIVE", indexState = "READY", cleanupError,
  jobState = "ENABLED", jobError, wrongTarget = false} = {}) {
  const project = "xlink-test";
  const uri = "https://cleanup-example.run.app";
  const deployed = indexes.map(({collectionGroup, ...index}) => ({
    ...index,
    name: `projects/${project}/databases/(default)/collectionGroups/${collectionGroup}/indexes/one`,
    state: indexState,
  }));
  return checkReadiness({
    project,
    async getFirestore(path, query) {
      if (path.endsWith("/fields/expiresAt")) return {ttlConfig: {state: ttl}};
      assert.ok(path.endsWith("/-/indexes"));
      return query?.pageToken === "next" ? {indexes: deployed.slice(1)} :
        {indexes: deployed.slice(0, 1), nextPageToken: "next"};
    },
    async getFunctions() {
      if (cleanupError) throw cleanupError;
      return {state: "ACTIVE", serviceConfig: {uri, environmentVariables: env}};
    },
    async getScheduler(path, query) {
      assert.equal(path, `/v1/projects/${project}/locations/us-central1/jobs/` +
        "firebase-schedule-cleanupExpiredMessages-us-central1");
      assert.equal(query.fields, "state,httpTarget(uri,httpMethod)");
      if (jobError) throw jobError;
      return {
        state: jobState,
        httpTarget: {uri: wrongTarget ? "https://unrelated-example.run.app" : uri, httpMethod: "POST"},
      };
    },
  });
}

test("safe dry-run does not count as operational live cleanup readiness", async () => {
  const report = await check({UNRELATED_SECRET: "never-report-this"});
  assert.equal(report.checks.indexes.ready, true);
  assert.equal(report.checks.ledgerTtl.ready, true);
  assert.equal(report.checks.cleanup.dryRunReady, true);
  assert.equal(report.checks.cleanup.ready, false);
  assert.equal(report.ready, false);
  assert.doesNotMatch(JSON.stringify(report), /UNRELATED_SECRET|never-report-this/);
});

test("live readiness requires both explicit flags and the index and TTL prerequisites", async () => {
  const env = {RETENTION_CLEANUP_DRY_RUN: "false"};
  const legacy = await check(env);
  assert.equal(legacy.checks.cleanup.ready, false);
  assert.equal(legacy.checks.cleanup.dryRunReady, false);
  env.RETENTION_CLEANUP_ALLOW_MUTATIONS = "true";
  assert.equal((await check(env)).ready, true);
  assert.equal((await check(env, {ttl: "CREATING"})).ready, false);
  assert.equal((await check(env, {indexState: "CREATING"})).ready, false);
});

test("missing cleanup config reports status without leaking raw error details", async () => {
  const report = await check({}, {
    cleanupError: Object.assign(new Error("sensitive diagnostic detail"), {status: 404}),
  });
  assert.deepEqual(report.checks.cleanup, {ready: false, status: 404});
  assert.doesNotMatch(JSON.stringify(report), /sensitive diagnostic detail/);
});

test("missing scheduler job blocks live readiness and reports only the HTTP status", async () => {
  const report = await check({
    RETENTION_CLEANUP_DRY_RUN: "false", RETENTION_CLEANUP_ALLOW_MUTATIONS: "true",
  }, {jobError: Object.assign(new Error("private error detail"), {status: 404})});
  assert.deepEqual(report.checks.scheduler, {ready: false, status: 404});
  assert.equal(report.checks.cleanup.ready, false);
  assert.equal(report.ready, false);
  assert.doesNotMatch(JSON.stringify(report), /private error detail/);
});

test("paused scheduler job blocks both live and preview readiness", async () => {
  const live = await check({
    RETENTION_CLEANUP_DRY_RUN: "false", RETENTION_CLEANUP_ALLOW_MUTATIONS: "true",
  }, {jobState: "PAUSED"});
  assert.deepEqual(live.checks.scheduler, {ready: false, state: "PAUSED"});
  assert.equal(live.checks.cleanup.ready, false);
  assert.equal((await check({}, {jobState: "PAUSED"})).checks.cleanup.dryRunReady, false);
});

test("an enabled job targeting another service does not make cleanup ready", async () => {
  const report = await check({
    RETENTION_CLEANUP_DRY_RUN: "false", RETENTION_CLEANUP_ALLOW_MUTATIONS: "true",
  }, {wrongTarget: true});
  assert.equal(report.checks.scheduler.ready, true);
  assert.equal(report.checks.cleanup.schedulerTargetMatches, false);
  assert.equal(report.ready, false);
  assert.doesNotMatch(JSON.stringify(report), /\.run\.app/);
});
