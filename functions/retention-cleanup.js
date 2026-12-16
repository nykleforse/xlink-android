"use strict";

const DAY_MS = 24 * 60 * 60 * 1000;
const HARD_LIMITS = Object.freeze({
  retentionDays: 365,
  maxScanned: 5000,
  maxDeletes: 5000,
  maxRuntimeMs: 480000,
});
const MIN_SCANS_PER_RUN = 24;
const MIN_MUTATIONS_PER_RUN = 26;
const TERMINAL_STATES = Object.freeze({
  calls: new Set(["ended", "declined", "expired"]),
  transfers: new Set(["done", "failed", "expired", "rejected", "rejected_busy"]),
});
const EXPIRABLE_STATES = Object.freeze({calls: "ringing", transfers: "pending"});

function timestampMillis(value) {
  if (typeof value === "number" && Number.isFinite(value)) return value;
  if (value && typeof value.toMillis === "function") {
    const millis = value.toMillis();
    return Number.isFinite(millis) ? millis : null;
  }
  return null;
}

function isStale(data, cutoffMillis) {
  const createdAt = data && timestampMillis(data.createdAt);
  return createdAt !== null && createdAt < cutoffMillis;
}

function terminalReason(collection, data, cutoffMillis) {
  const states = TERMINAL_STATES[collection];
  if (!states || !data || !states.has(data.state)) return "active";
  const createdAt = timestampMillis(data.createdAt);
  if (createdAt === null) return "malformed";
  return createdAt < cutoffMillis ? "eligible" : "fresh";
}

function expiryReason(data, expectedState, cutoffMillis) {
  if (!data || data.state !== expectedState) return "active";
  const createdAt = timestampMillis(data.createdAt);
  if (createdAt === null) return "malformed";
  return createdAt < cutoffMillis ? "eligible" : "fresh";
}

function signalDeletionPlan(collection, currentData, cutoffMillis, childRefs, childPageSize,
    operationBudget = Number.POSITIVE_INFINITY) {
  const reason = terminalReason(collection, currentData, cutoffMillis);
  if (reason !== "eligible") return {reason, refs: [], deleteParent: false};
  const childBudget = Math.max(0, Math.min(childPageSize, operationBudget));
  const selectedChildren = childRefs.slice(0, childBudget);
  const hasMoreChildren = childRefs.length > childBudget;
  const parentFits = !hasMoreChildren && selectedChildren.length + 1 <= operationBudget;
  return {
    reason,
    refs: selectedChildren,
    deleteParent: parentFits,
  };
}

function staleStateQuery(collectionRef, state, cutoff, limit) {
  return collectionRef.where("state", "==", state)
      .where("createdAt", "<", cutoff)
      .limit(limit);
}

function markUnique(seen, id) {
  if (seen.has(id)) return false;
  seen.add(id);
  return true;
}

function splitBudget(total, laneCount) {
  const base = Math.floor(total / laneCount);
  const remainder = total % laneCount;
  return Array.from({length: laneCount}, (_, index) => base + (index < remainder ? 1 : 0));
}

function reservedDomainLimits(total, reservations, weights) {
  const names = Object.keys(reservations);
  const reserved = names.reduce((sum, name) => sum + reservations[name], 0);
  let remaining = Math.max(0, total - reserved);
  const result = Object.fromEntries(names.map((name) => [name, reservations[name]]));
  const weightTotal = names.reduce((sum, name) => sum + weights[name], 0);
  names.forEach((name) => {
    const extra = Math.floor((total - reserved) * weights[name] / weightTotal);
    result[name] += extra;
    remaining -= extra;
  });
  for (let index = 0; remaining > 0; index++, remaining--) {
    result[names[index % names.length]]++;
  }
  return result;
}

function flatDeletionPlan(operationBudget, hasDependentReceipt) {
  let remaining = Math.max(0, operationBudget);
  const receipt = hasDependentReceipt && remaining > 0 ? 1 : 0;
  remaining -= receipt;
  return {receipt, parent: remaining > 0 ? 1 : 0};
}

function cleanupOptionsFromEnv(env = process.env) {
  const positiveInt = (name, fallback, hardMax = Number.MAX_SAFE_INTEGER, hardMin = 1) => {
    const parsed = /^\d+$/.test(env[name] || "") ? Number(env[name]) : NaN;
    return Number.isSafeInteger(parsed) && parsed > 0 ?
      Math.max(hardMin, Math.min(parsed, hardMax)) : fallback;
  };
  return {
    // A legacy dry-run setting alone cannot authorize production mutations.
    dryRun: env.RETENTION_CLEANUP_DRY_RUN !== "false" ||
      env.RETENTION_CLEANUP_ALLOW_MUTATIONS !== "true",
    retentionMs: positiveInt("RETENTION_CLEANUP_RETENTION_DAYS", 7,
        HARD_LIMITS.retentionDays) * DAY_MS,
    parentPageSize: Math.min(positiveInt("RETENTION_CLEANUP_PARENT_PAGE", 100), 200),
    childPageSize: Math.min(positiveInt("RETENTION_CLEANUP_CHILD_PAGE", 400), 450),
    flatPageSize: Math.min(positiveInt("RETENTION_CLEANUP_FLAT_PAGE", 400), 450),
    maxScanned: positiveInt("RETENTION_CLEANUP_MAX_SCANNED", 2000,
        HARD_LIMITS.maxScanned, MIN_SCANS_PER_RUN),
    maxDeletes: positiveInt("RETENTION_CLEANUP_MAX_DELETES", 4000,
        HARD_LIMITS.maxDeletes, MIN_MUTATIONS_PER_RUN),
    maxRuntimeMs: positiveInt("RETENTION_CLEANUP_MAX_RUNTIME_MS", 240000,
        HARD_LIMITS.maxRuntimeMs, 1000),
  };
}

function newMetrics(options, nowMillis) {
  return {
    event: "retention_cleanup",
    dryRun: options.dryRun,
    cutoffMillis: nowMillis - options.retentionMs,
    scanned: {calls: 0, transfers: 0, receipts: 0, messages: 0},
    eligible: {calls: 0, transfers: 0, receipts: 0, messages: 0},
    deleted: {callCandidates: 0, calls: 0, transferCandidates: 0, transfers: 0,
      receipts: 0, messages: 0},
    wouldDelete: {callCandidates: 0, calls: 0, transferCandidates: 0, transfers: 0,
      receipts: 0, messages: 0},
    expired: {calls: 0, transfers: 0},
    wouldExpire: {calls: 0, transfers: 0},
    skipped: {active: 0, fresh: 0, malformed: 0, race: 0},
    cappedDomains: {terminalSignals: false, expiry: false, messages: false, receipts: false},
    capped: false,
    timedOut: false,
    errors: 0,
  };
}

async function runRetentionCleanup({db, Timestamp, nowMillis = Date.now(), options, logger = console}) {
  const opts = {...cleanupOptionsFromEnv({}), ...options};
  opts.retentionMs = Math.max(DAY_MS, Math.min(opts.retentionMs,
      HARD_LIMITS.retentionDays * DAY_MS));
  opts.parentPageSize = Math.max(1, Math.min(opts.parentPageSize, 200));
  opts.childPageSize = Math.max(1, Math.min(opts.childPageSize, 450));
  opts.flatPageSize = Math.max(1, Math.min(opts.flatPageSize, 450));
  opts.maxScanned = Math.max(MIN_SCANS_PER_RUN,
      Math.min(opts.maxScanned, HARD_LIMITS.maxScanned));
  opts.maxDeletes = Math.max(MIN_MUTATIONS_PER_RUN,
      Math.min(opts.maxDeletes, HARD_LIMITS.maxDeletes));
  opts.maxRuntimeMs = Math.max(1000, Math.min(opts.maxRuntimeMs, HARD_LIMITS.maxRuntimeMs));
  const metrics = newMetrics(opts, nowMillis);
  const dryRunPlannedReceipts = new Set();
  const dryRunSeen = {
    calls: new Set(), transfers: new Set(), messages: new Set(), receipts: new Set(),
    expireCalls: new Set(), expireTransfers: new Set(),
  };
  const scanReservations = {terminalSignals: 16, expiry: 4, messages: 2, receipts: 2};
  const mutationReservations = {terminalSignals: 16, expiry: 4, messages: 4, receipts: 2};
  const scanShares = {terminalSignals: 25, expiry: 15, messages: 35, receipts: 25};
  const mutationShares = {terminalSignals: 30, expiry: 10, messages: 40, receipts: 20};
  const scanLimits = reservedDomainLimits(opts.maxScanned, scanReservations, scanShares);
  const mutationLimits = reservedDomainLimits(opts.maxDeletes, mutationReservations,
      mutationShares);
  const domainLimits = {
    terminalSignals: {scan: scanLimits.terminalSignals,
      mutations: mutationLimits.terminalSignals},
    expiry: {scan: scanLimits.expiry, mutations: mutationLimits.expiry},
    messages: {scan: scanLimits.messages, mutations: mutationLimits.messages},
    receipts: {scan: scanLimits.receipts, mutations: mutationLimits.receipts},
  };
  const domainUsage = {
    terminalSignals: {scan: 0, mutations: 0}, expiry: {scan: 0, mutations: 0},
    messages: {scan: 0, mutations: 0}, receipts: {scan: 0, mutations: 0},
  };
  const startedAt = Date.now();
  const total = (values) => Object.values(values).reduce((sum, value) => sum + value, 0);
  const mutationCount = () => opts.dryRun ?
    total(metrics.wouldDelete) + total(metrics.wouldExpire) :
    total(metrics.deleted) + total(metrics.expired);
  const remainingMutationBudget = (domain) => Math.max(0, Math.min(
      opts.maxDeletes - mutationCount(),
      domainLimits[domain].mutations - domainUsage[domain].mutations));
  const remainingScanBudget = (domain) => Math.max(0, Math.min(
      opts.maxScanned - total(metrics.scanned),
      domainLimits[domain].scan - domainUsage[domain].scan));
  const outOfBudget = (domain) => {
    if (Date.now() - startedAt >= opts.maxRuntimeMs) metrics.timedOut = true;
    if (total(metrics.scanned) >= opts.maxScanned || opts.maxDeletes - mutationCount() <= 0) {
      metrics.capped = true;
    }
    if (domainUsage[domain].scan >= domainLimits[domain].scan ||
        remainingMutationBudget(domain) === 0) {
      metrics.cappedDomains[domain] = true;
    }
    return metrics.timedOut || metrics.capped || metrics.cappedDomains[domain];
  };

  const recordSkip = (reason) => {
    if (Object.hasOwn(metrics.skipped, reason)) metrics.skipped[reason]++;
  };

  const cleanupSignalLane = async (
      collection, state, cutoff, childMetric, parentMetric, laneBudget) => {
    const domain = "terminalSignals";
    if (outOfBudget(domain)) return;
    const laneUsage = {scan: 0, mutations: 0};
    const laneScanBudget = Math.min(opts.parentPageSize, laneBudget.scan,
        laneBudget.mutations, remainingScanBudget(domain), remainingMutationBudget(domain));
    if (laneScanBudget <= 0) return;
    let snapshot;
    try {
      snapshot = await staleStateQuery(db.collection(collection), state, cutoff,
          laneScanBudget).get();
    } catch (error) {
      metrics.errors++;
      logger.error("retention cleanup query failed", {collection, state,
        status: Number.isInteger(error.code) ? error.code : null});
      return;
    }
    for (const candidate of snapshot.docs) {
      if (laneUsage.scan >= laneBudget.scan ||
          laneUsage.mutations >= laneBudget.mutations) break;
      if (outOfBudget(domain)) return;
      if (opts.dryRun && !markUnique(dryRunSeen[collection], candidate.id)) continue;
      metrics.scanned[collection]++;
      domainUsage[domain].scan++;
      laneUsage.scan++;
      const initialReason = terminalReason(collection, candidate.data(), metrics.cutoffMillis);
      if (initialReason !== "eligible") {
        recordSkip(initialReason);
        continue;
      }
      metrics.eligible[collection]++;
      try {
        if (opts.dryRun) {
          const mutationBudget = Math.min(remainingMutationBudget(domain),
              laneBudget.mutations - laneUsage.mutations);
          const childBudget = Math.min(opts.childPageSize, mutationBudget);
          const children = await candidate.ref.collection("candidates")
              .limit(Math.max(1, Math.min(childBudget + 1, mutationBudget))).get();
          const plan = signalDeletionPlan(collection, candidate.data(), metrics.cutoffMillis,
              children.docs.map((doc) => doc.ref), childBudget, mutationBudget);
          metrics.wouldDelete[childMetric] += plan.refs.length;
          if (plan.deleteParent) metrics.wouldDelete[parentMetric]++;
          domainUsage[domain].mutations += plan.refs.length + (plan.deleteParent ? 1 : 0);
          laneUsage.mutations += plan.refs.length + (plan.deleteParent ? 1 : 0);
          continue;
        }
        const outcome = await db.runTransaction(async (transaction) => {
          // All reads happen inside transaction. Concurrent state/timestamp changes
          // cause retry; final decision uses current parent, never query snapshot.
          const current = await transaction.get(candidate.ref);
          if (!current.exists) return {reason: "race", children: 0, parent: 0};
          const mutationBudget = Math.min(remainingMutationBudget(domain),
              laneBudget.mutations - laneUsage.mutations);
          const childBudget = Math.min(opts.childPageSize, mutationBudget);
          const children = await transaction.get(candidate.ref.collection("candidates")
              .limit(Math.max(1, Math.min(childBudget + 1, mutationBudget))));
          const plan = signalDeletionPlan(collection, current.data(), metrics.cutoffMillis,
              children.docs.map((doc) => doc.ref), childBudget, mutationBudget);
          if (plan.reason !== "eligible") return {reason: plan.reason, children: 0, parent: 0};
          plan.refs.forEach((ref) => transaction.delete(ref));
          if (plan.deleteParent) transaction.delete(candidate.ref);
          return {reason: plan.reason, children: plan.refs.length,
            parent: plan.deleteParent ? 1 : 0};
        });
        metrics.deleted[childMetric] += outcome.children;
        metrics.deleted[parentMetric] += outcome.parent;
        domainUsage[domain].mutations += outcome.children + outcome.parent;
        laneUsage.mutations += outcome.children + outcome.parent;
        if (outcome.reason !== "eligible") recordSkip(outcome.reason);
      } catch (error) {
        metrics.errors++;
        logger.error("retention cleanup parent failed", {
          collection, status: Number.isInteger(error.code) ? error.code : null,
        });
      }
    }
  };

  const expireStaleActiveLane = async (collection, state, cutoff, seenKey, laneBudget) => {
    const domain = "expiry";
    if (outOfBudget(domain)) return;
    const laneUsage = {scan: 0, mutations: 0};
    const laneScanBudget = Math.min(opts.parentPageSize, laneBudget.scan,
        laneBudget.mutations, remainingScanBudget(domain), remainingMutationBudget(domain));
    if (laneScanBudget <= 0) return;
    let snapshot;
    try {
      snapshot = await staleStateQuery(db.collection(collection), state, cutoff,
          laneScanBudget).get();
    } catch (error) {
      metrics.errors++;
      logger.error("retention expiry query failed", {collection, state,
        status: Number.isInteger(error.code) ? error.code : null});
      return;
    }
    for (const candidate of snapshot.docs) {
        if (laneUsage.scan >= laneBudget.scan ||
            laneUsage.mutations >= laneBudget.mutations) break;
        if (outOfBudget(domain)) return;
        if (opts.dryRun && !markUnique(dryRunSeen[seenKey], candidate.id)) continue;
        metrics.scanned[collection]++;
        domainUsage[domain].scan++;
        laneUsage.scan++;
        const initialReason = expiryReason(candidate.data(), state, metrics.cutoffMillis);
        if (initialReason !== "eligible") {
          recordSkip(initialReason);
          continue;
        }
        if (opts.dryRun) {
          if (remainingMutationBudget(domain) === 0) return;
          metrics.wouldExpire[collection]++;
          domainUsage[domain].mutations++;
          laneUsage.mutations++;
          continue;
        }
        try {
          const changed = await db.runTransaction(async (transaction) => {
            const current = await transaction.get(candidate.ref);
            if (!current.exists || expiryReason(current.data(), state, metrics.cutoffMillis) !==
                "eligible") return false;
            transaction.update(candidate.ref, {state: "expired"});
            return true;
          });
          if (changed) {
            metrics.expired[collection]++;
            domainUsage[domain].mutations++;
            laneUsage.mutations++;
          }
          else recordSkip("race");
        } catch (error) {
          metrics.errors++;
          logger.error("retention expiry failed", {
            collection, status: Number.isInteger(error.code) ? error.code : null,
          });
        }
    }
  };

  const cleanupFlatLane = async (collection, metric, cutoff, beforeDelete, laneBudget) => {
    const domain = collection;
    const laneUsage = {scan: 0, mutations: 0};
    while (!outOfBudget(domain) && laneUsage.scan < laneBudget.scan &&
        laneUsage.mutations < laneBudget.mutations) {
        const remaining = Math.min(opts.flatPageSize,
            laneBudget.scan - laneUsage.scan,
            laneBudget.mutations - laneUsage.mutations,
            remainingScanBudget(domain), remainingMutationBudget(domain));
        if (remaining <= 0) break;
        let snapshot;
        try {
          snapshot = await db.collection(collection).where("createdAt", "<", cutoff)
              .limit(remaining).get();
        } catch (error) {
          metrics.errors++;
          logger.error("retention cleanup query failed", {collection,
            status: Number.isInteger(error.code) ? error.code : null});
          break;
        }
        if (snapshot.empty) break;
        for (const candidate of snapshot.docs) {
          if (laneUsage.scan >= laneBudget.scan ||
              laneUsage.mutations >= laneBudget.mutations) break;
          if (outOfBudget(domain)) break;
          if (opts.dryRun && !markUnique(dryRunSeen[collection], candidate.id)) continue;
          metrics.scanned[collection]++;
          domainUsage[domain].scan++;
          laneUsage.scan++;
          if (!isStale(candidate.data(), metrics.cutoffMillis)) {
            recordSkip(timestampMillis(candidate.data().createdAt) === null ? "malformed" : "fresh");
            continue;
          }
          if (opts.dryRun && collection === "receipts" &&
              dryRunPlannedReceipts.has(candidate.id)) {
            continue;
          }
          metrics.eligible[collection]++;
          if (opts.dryRun) {
            let dependency;
            try {
              dependency = beforeDelete ? await beforeDelete(candidate, true) : {extra: 0};
            } catch {
              metrics.errors++;
              logger.error("retention cleanup dependency read failed", {collection});
              continue;
            }
            const deleteBudget = Math.min(remainingMutationBudget(domain),
                laneBudget.mutations - laneUsage.mutations);
            const plan = flatDeletionPlan(deleteBudget, dependency.extra > 0);
            metrics.wouldDelete.receipts += plan.receipt;
            metrics.wouldDelete[metric] += plan.parent;
            domainUsage[domain].mutations += plan.receipt + plan.parent;
            laneUsage.mutations += plan.receipt + plan.parent;
            continue;
          }
          try {
            const outcome = await db.runTransaction(async (transaction) => {
              const current = await transaction.get(candidate.ref);
              if (!current.exists || !isStale(current.data(), metrics.cutoffMillis)) {
                return {parent: 0, extra: 0};
              }
              const deleteBudget = Math.min(remainingMutationBudget(domain),
                  laneBudget.mutations - laneUsage.mutations);
              const plan = beforeDelete ?
                await beforeDelete(candidate, false, transaction,
                    deleteBudget) :
                {deleteParent: true, extra: 0};
              if (plan.deleteParent !== false) transaction.delete(candidate.ref);
              return {parent: plan.deleteParent === false ? 0 : 1, extra: plan.extra || 0};
            });
            metrics.deleted[metric] += outcome.parent;
            if (metric === "messages") metrics.deleted.receipts += outcome.extra;
            domainUsage[domain].mutations += outcome.parent + outcome.extra;
            laneUsage.mutations += outcome.parent + outcome.extra;
            if (outcome.parent === 0 && outcome.extra === 0) recordSkip("race");
          } catch (error) {
            metrics.errors++;
            logger.error("retention cleanup document failed", {
              collection, status: Number.isInteger(error.code) ? error.code : null,
            });
          }
        }
        // Dry-run deliberately reads only one bounded page: no cursor writes and
        // no repeated reads of the same undeleted documents.
        if (opts.dryRun || snapshot.size < remaining) break;
      }
  };

  const timestampCutoffs = [Timestamp.fromMillis(metrics.cutoffMillis), metrics.cutoffMillis];
  const signalLanes = [];
  for (const [collection, childMetric, parentMetric] of [
    ["calls", "callCandidates", "calls"],
    ["transfers", "transferCandidates", "transfers"],
  ]) {
    for (const state of TERMINAL_STATES[collection]) {
      for (const cutoff of timestampCutoffs) {
        signalLanes.push({collection, state, cutoff, childMetric, parentMetric});
      }
    }
  }
  const signalScanBudgets = splitBudget(domainLimits.terminalSignals.scan, signalLanes.length);
  const signalMutationBudgets = splitBudget(
      domainLimits.terminalSignals.mutations, signalLanes.length);
  for (const [index, lane] of signalLanes.entries()) {
    await cleanupSignalLane(lane.collection, lane.state, lane.cutoff,
        lane.childMetric, lane.parentMetric,
        {scan: signalScanBudgets[index], mutations: signalMutationBudgets[index]});
  }
  // Expire abandoned offers only after terminal cleanup. Newly expired parents
  // remain visible until a later run instead of being deleted immediately.
  const expiryLanes = [];
  for (const [collection, seenKey] of [
    ["calls", "expireCalls"], ["transfers", "expireTransfers"],
  ]) {
    for (const cutoff of timestampCutoffs) {
      expiryLanes.push({collection, state: EXPIRABLE_STATES[collection], cutoff, seenKey});
    }
  }
  const expiryScanBudgets = splitBudget(domainLimits.expiry.scan, expiryLanes.length);
  const expiryMutationBudgets = splitBudget(domainLimits.expiry.mutations, expiryLanes.length);
  for (const [index, lane] of expiryLanes.entries()) {
    await expireStaleActiveLane(lane.collection, lane.state, lane.cutoff, lane.seenKey,
        {scan: expiryScanBudgets[index], mutations: expiryMutationBudgets[index]});
  }
  // A receipt depends on its message. Delete matching receipt first, in the same
  // transaction, so message cleanup cannot leave an unusable receipt behind.
  const messageCutoffs = timestampCutoffs;
  const messageScanBudgets = splitBudget(domainLimits.messages.scan, messageCutoffs.length);
  const messageMutationBudgets = splitBudget(domainLimits.messages.mutations,
      messageCutoffs.length);
  const deleteMessage = async (message, dryRun, transaction, deleteBudget) => {
    const receiptRef = db.collection("receipts").doc(message.id);
    if (dryRun) {
      const receipt = await receiptRef.get();
      if (receipt.exists) {
        dryRunPlannedReceipts.add(message.id);
      }
      return {deleteParent: true, extra: receipt.exists ? 1 : 0};
    }
    const receipt = await transaction.get(receiptRef);
    const plan = flatDeletionPlan(deleteBudget, receipt.exists);
    if (plan.receipt) {
      transaction.delete(receiptRef);
    }
    // With one write left, remove dependency first and defer parent.
    return {deleteParent: plan.parent === 1, extra: plan.receipt};
  };
  for (const [index, cutoff] of messageCutoffs.entries()) {
    await cleanupFlatLane("messages", "messages", cutoff, deleteMessage,
        {scan: messageScanBudgets[index], mutations: messageMutationBudgets[index]});
  }
  const receiptScanBudgets = splitBudget(domainLimits.receipts.scan, timestampCutoffs.length);
  const receiptMutationBudgets = splitBudget(domainLimits.receipts.mutations,
      timestampCutoffs.length);
  for (const [index, cutoff] of timestampCutoffs.entries()) {
    await cleanupFlatLane("receipts", "receipts", cutoff, undefined,
        {scan: receiptScanBudgets[index], mutations: receiptMutationBudgets[index]});
  }

  logger.info("retention_cleanup", metrics);
  return metrics;
}

module.exports = {
  DAY_MS,
  EXPIRABLE_STATES,
  HARD_LIMITS,
  MIN_MUTATIONS_PER_RUN,
  MIN_SCANS_PER_RUN,
  TERMINAL_STATES,
  cleanupOptionsFromEnv,
  expiryReason,
  flatDeletionPlan,
  isStale,
  markUnique,
  reservedDomainLimits,
  splitBudget,
  runRetentionCleanup,
  signalDeletionPlan,
  staleStateQuery,
  terminalReason,
  timestampMillis,
};
