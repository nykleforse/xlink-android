"use strict";

const {cleanupOptionsFromEnv, DAY_MS} = require("../retention-cleanup");
const localIndexes = require("../../firestore.indexes.json");

function indexKey(index) {
  const fields = index.fields.map(({fieldPath, order, arrayConfig}) =>
    [fieldPath, order || arrayConfig]);
  // Firestore adds a default document-name tiebreaker to index definitions.
  if (fields.at(-1)?.[0] !== "__name__") {
    const lastMode = fields.at(-1)?.[1];
    fields.push(["__name__", lastMode === "DESCENDING" ? lastMode : "ASCENDING"]);
  }
  const group = index.collectionGroup || index.name.split("/")[5];
  return JSON.stringify([group, index.queryScope, fields]);
}

async function checkReadiness({project, getFirestore, getFunctions, getScheduler}) {
  const database = `/v1/projects/${project}/databases/(default)/collectionGroups`;
  const location = `projects/${project}/locations/us-central1`;
  const cleanupName = "cleanupExpiredMessages";
  const jobName = `firebase-schedule-${cleanupName}-us-central1`;
  const jobRead = getScheduler(`/v1/${location}/jobs/${jobName}`, {
    fields: "state,httpTarget(uri,httpMethod)",
  }).then((job) => ({job}), (error) => ({error}));
  const scheduler = async () => {
    const {job, error} = await jobRead;
    if (error) throw error;
    return {ready: job.state === "ENABLED", state: job.state || "STATE_UNSPECIFIED"};
  };
  const indexes = async () => {
    const deployed = new Map();
    let pageToken;
    do {
      const page = await getFirestore(`${database}/-/indexes`, pageToken ? {pageToken} : undefined);
      for (const index of page.indexes || []) deployed.set(indexKey(index), index.state);
      pageToken = page.nextPageToken;
    } while (pageToken);
    const missing = localIndexes.indexes.map((index) => ({
      collection: index.collectionGroup,
      state: deployed.get(indexKey(index)) || "MISSING",
    }));
    return {ready: missing.every(({state}) => state === "READY"), indexes: missing};
  };
  const ledgerTtl = async () => {
    const field = await getFirestore(`${database}/messagePushEvents/fields/expiresAt`);
    const state = field.ttlConfig?.state || "UNSET";
    return {ready: state === "ACTIVE", state};
  };
  const cleanup = async () => {
    const fn = await getFunctions(`/v2/${location}/functions/${cleanupName}`);
    const {job} = await jobRead;
    const schedulerTargetMatches = Boolean(fn.serviceConfig?.uri &&
        job?.httpTarget?.uri === fn.serviceConfig.uri && job.httpTarget.httpMethod === "POST");
    const scheduled = fn.state === "ACTIVE" && job?.state === "ENABLED" && schedulerTargetMatches;
    const env = fn.serviceConfig?.environmentVariables || {};
    const options = cleanupOptionsFromEnv(env);
    const dryRunDisabled = env.RETENTION_CLEANUP_DRY_RUN === "false";
    const mutationsAllowed = env.RETENTION_CLEANUP_ALLOW_MUTATIONS === "true";
    return {
      ready: scheduled && !options.dryRun,
      dryRunReady: scheduled && options.dryRun &&
        !dryRunDisabled && !mutationsAllowed,
      functionActive: fn.state === "ACTIVE",
      schedulerTargetMatches,
      dryRunDisabled, mutationsAllowed,
      localCodeModeWithDeployedSettings: options.dryRun ? "dry-run" : "live",
      retentionDays: options.retentionMs / DAY_MS,
      maxScanned: options.maxScanned,
      maxMutations: options.maxDeletes,
      maxRuntimeMs: options.maxRuntimeMs,
    };
  };
  const groups = await Promise.all(Object.entries({indexes, ledgerTtl, cleanup, scheduler}).map(
      async ([name, check]) => {
        try {
          return [name, await check()];
        } catch (error) {
          return [name, {ready: false, status: Number.isInteger(error.status) ?
            error.status : "READ_FAILED"}];
        }
      }));
  return {project, ready: groups.every(([, result]) => result.ready), checks: Object.fromEntries(groups)};
}

async function main(args) {
  const [flag, project] = args;
  if (args.length !== 2 || flag !== "--project" ||
      !/^[a-z][a-z0-9-]{4,28}[a-z0-9]$/.test(project) || project.startsWith("demo-")) {
    console.error("Usage: npm run check:production -- --project PROJECT_ID");
    return 2;
  }
  // Use the pinned Firebase CLI's credential resolution in process. Never print
  // raw CLI JSON, credentials, API responses, or arbitrary environment values.
  const {getGlobalDefaultAccount} = require("firebase-tools/lib/auth");
  const {requireAuth} = require("firebase-tools/lib/requireAuth");
  const {Client} = require("firebase-tools/lib/apiv2");
  try {
    await requireAuth({project, ...getGlobalDefaultAccount()});
  } catch {
    console.error("Firebase credential resolution failed.");
    return 2;
  }
  const api = (urlPrefix) => {
    const client = new Client({urlPrefix, auth: true});
    return async (path, queryParams) => {
      const response = await client.get(path, {
        queryParams, timeout: 20000, resolveOnHTTPError: true,
        skipLog: {resBody: true},
      });
      if (response.status >= 400) throw Object.assign(new Error("Read failed"), {
        status: response.status,
      });
      return response.body;
    };
  };
  const report = await checkReadiness({
    project, getFirestore: api("https://firestore.googleapis.com"),
    getFunctions: api("https://cloudfunctions.googleapis.com"),
    getScheduler: api("https://cloudscheduler.googleapis.com"),
  });
  console.log(JSON.stringify(report, null, 2));
  return report.ready ? 0 : 1;
}

if (require.main === module) {
  main(process.argv.slice(2)).then((code) => { process.exitCode = code; }).catch(() => {
    console.error("Production readiness check failed.");
    process.exitCode = 2;
  });
}

module.exports = {checkReadiness};
