"use strict";

const crypto = require("crypto");

const DEFAULT_TTL_SECONDS = 600;
const MIN_TTL_SECONDS = 60;
const MAX_TTL_SECONDS = 3600;
const MAX_TURN_URLS = 8;
const MAX_REQUESTS_PER_WINDOW = 6;
const RATE_LIMIT_WINDOW_MS = 60_000;
const TURN_URL_PATTERN = /^(turn|turns):(\[[0-9a-f:.]+\]|[a-z0-9](?:[a-z0-9.-]{0,251}[a-z0-9])?)(?::([0-9]{1,5}))?(?:\?transport=(udp|tcp))?$/i;

function normalizedUrls(raw) {
  if (typeof raw !== "string" || raw.length === 0 || raw.length > 8192) return null;
  let values;
  try {
    values = JSON.parse(raw);
  } catch (_) {
    return null;
  }
  if (!Array.isArray(values) || values.length === 0 || values.length > MAX_TURN_URLS) return null;
  const urls = [];
  for (const value of values) {
    if (typeof value !== "string" || value.length === 0 || value.length > 512) return null;
    const match = TURN_URL_PATTERN.exec(value);
    if (!match) return null;
    if (match[3]) {
      const port = Number(match[3]);
      if (!Number.isInteger(port) || port < 1 || port > 65535) return null;
    }
    if (!urls.includes(value)) urls.push(value);
  }
  return urls.length > 0 ? urls : null;
}

function normalizedTtl(raw) {
  if (raw == null || raw === "") return DEFAULT_TTL_SECONDS;
  if (!/^\d+$/.test(String(raw))) return null;
  const value = Number(raw);
  return Number.isInteger(value) && value >= MIN_TTL_SECONDS && value <= MAX_TTL_SECONDS ?
    value : null;
}

function configFromEnvironment(environment) {
  const env = environment || {};
  if (env.TURN_PROVIDER !== "coturn-rest") return null;
  const urls = normalizedUrls(env.TURN_URLS);
  const secret = env.TURN_SHARED_SECRET;
  const ttlSeconds = normalizedTtl(env.TURN_TTL_SECONDS);
  if (!urls || typeof secret !== "string" || Buffer.byteLength(secret, "utf8") < 32 ||
      Buffer.byteLength(secret, "utf8") > 4096 || ttlSeconds == null) return null;
  return {provider: "coturn-rest", urls, secret, ttlSeconds};
}

class CoturnRestCredentialIssuer {
  constructor({urls, secret, ttlSeconds, randomBytes = crypto.randomBytes}) {
    const safeUrls = normalizedUrls(JSON.stringify(urls));
    if (!safeUrls || typeof secret !== "string" || Buffer.byteLength(secret, "utf8") < 32 ||
        !Number.isInteger(ttlSeconds) || ttlSeconds < MIN_TTL_SECONDS ||
        ttlSeconds > MAX_TTL_SECONDS || typeof randomBytes !== "function") {
      throw new TypeError("Invalid TURN credential provider configuration");
    }
    this.urls = safeUrls;
    this.secret = secret;
    this.ttlSeconds = ttlSeconds;
    this.randomBytes = randomBytes;
  }

  issue(nowMillis = Date.now()) {
    if (!Number.isFinite(nowMillis) || nowMillis < 0) throw new TypeError("Invalid current time");
    const expiresAtEpochSeconds = Math.floor(nowMillis / 1000) + this.ttlSeconds;
    const nonce = this.randomBytes(16);
    if (!Buffer.isBuffer(nonce) || nonce.length !== 16) throw new Error("TURN nonce unavailable");
    const opaqueId = nonce.toString("base64url");
    const username = `${expiresAtEpochSeconds}:${opaqueId}`;
    const credential = crypto.createHmac("sha1", this.secret).update(username, "utf8").digest("base64");
    return {
      urls: [...this.urls],
      username,
      credential,
      expiresAt: expiresAtEpochSeconds * 1000,
    };
  }
}

function credentialIssuerFor(config, randomBytes = crypto.randomBytes) {
  if (!config || config.provider !== "coturn-rest") {
    throw new TypeError("Unsupported TURN credential provider");
  }
  return new CoturnRestCredentialIssuer({...config, randomBytes});
}

function rateLimitDecision(current, nowMillis, options = {}) {
  const windowMs = options.windowMs || RATE_LIMIT_WINDOW_MS;
  const maxRequests = options.maxRequests || MAX_REQUESTS_PER_WINDOW;
  const start = current && current.windowStartedAt;
  const count = current && current.count;
  const validState = Number.isFinite(start) && Number.isInteger(count) && count >= 0 &&
    start <= nowMillis && nowMillis - start < windowMs;
  if (!validState) {
    return {allowed: true, state: {windowStartedAt: nowMillis, count: 1, updatedAt: nowMillis}};
  }
  if (count >= maxRequests) {
    return {
      allowed: false,
      retryAfterSeconds: Math.max(1, Math.min(60, Math.ceil((start + windowMs - nowMillis) / 1000))),
    };
  }
  return {
    allowed: true,
    state: {windowStartedAt: start, count: count + 1, updatedAt: nowMillis},
  };
}

function createGetTurnCredentialsHandler({
  db, HttpsError, configProvider, nowMillis = Date.now, randomBytes = crypto.randomBytes,
}) {
  if (!db || typeof db.runTransaction !== "function" || typeof HttpsError !== "function" ||
      typeof configProvider !== "function" || typeof nowMillis !== "function") {
    throw new TypeError("Invalid TURN handler dependencies");
  }
  return async (request) => {
    const data = request && request.data;
    if (data != null && (typeof data !== "object" || Array.isArray(data) ||
        Object.keys(data).length !== 0)) {
      throw new HttpsError("invalid-argument", "No request data expected");
    }

    const uid = request && request.auth && request.auth.uid;
    const localId = request && request.auth && request.auth.token && request.auth.token.localId;
    if (!uid) throw new HttpsError("unauthenticated", "Sign-in required");
    if (typeof localId !== "string" || !/^[A-Z0-9]{4,32}$/.test(localId)) {
      throw new HttpsError("permission-denied", "Verified identity required");
    }

    const now = nowMillis();
    let config = null;
    await db.runTransaction(async (transaction) => {
      const binding = await transaction.get(db.collection("bindings").doc(localId));
      const devices = binding.exists && binding.get("devices");
      if (!devices || typeof devices !== "object" || !Object.hasOwn(devices, uid)) {
        throw new HttpsError("permission-denied", "Verified device required");
      }

      config = configProvider();
      if (!config) throw new HttpsError("unavailable", "TURN credentials unavailable");

      const rateRef = db.collection("turnCredentialRateLimits").doc(uid);
      const rateSnapshot = await transaction.get(rateRef);
      const decision = rateLimitDecision(rateSnapshot.exists ? rateSnapshot.data() : null, now);
      if (!decision.allowed) {
        throw new HttpsError("resource-exhausted", "TURN credential rate limit exceeded", {
          retryAfterSeconds: decision.retryAfterSeconds,
        });
      }
      transaction.set(rateRef, decision.state, {merge: false});
    });

    try {
      return credentialIssuerFor(config, randomBytes).issue(now);
    } catch (_) {
      throw new HttpsError("internal", "TURN credentials unavailable");
    }
  };
}

module.exports = {
  DEFAULT_TTL_SECONDS,
  MAX_REQUESTS_PER_WINDOW,
  CoturnRestCredentialIssuer,
  configFromEnvironment,
  credentialIssuerFor,
  createGetTurnCredentialsHandler,
  rateLimitDecision,
};
