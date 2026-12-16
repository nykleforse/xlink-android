"use strict";

const MAX_DEVICES = 3;

function timestampMillis(value) {
  if (Number.isFinite(value)) return value;
  if (value && typeof value.toMillis === "function") return value.toMillis();
  return Number.POSITIVE_INFINITY;
}

function nextDevices(current, uid, now, maxDevices = MAX_DEVICES) {
  const devices = current && typeof current === "object" && !Array.isArray(current) ? {...current} : {};
  devices[uid] = now;
  const evicted = Object.entries(devices)
      .sort((a, b) => timestampMillis(a[1]) - timestampMillis(b[1]))
      .slice(0, Math.max(0, Object.keys(devices).length - maxDevices))
      .map(([oldestUid]) => oldestUid);
  evicted.forEach((oldestUid) => delete devices[oldestUid]);
  return {devices, evicted};
}

function claimsWithLocalId(existingClaims, localId) {
  return {...(existingClaims || {}), localId};
}

function claimsForAuthoritativeBinding(existingClaims, authoritativeLocalId) {
  const claims = {...(existingClaims || {})};
  if (typeof authoritativeLocalId === "string" && /^[A-Z0-9]{4,32}$/.test(authoritativeLocalId)) {
    claims.localId = authoritativeLocalId;
  } else {
    delete claims.localId;
  }
  return claims;
}

function isBoundedBase64(value, minBytes, maxBytes) {
  if (typeof value !== "string" || value.length === 0 || value.length > maxBytes * 2 ||
      !/^[A-Za-z0-9+/]+={0,2}$/.test(value) || value.length % 4 !== 0) return false;
  const bytes = Buffer.from(value, "base64");
  return bytes.length >= minBytes && bytes.length <= maxBytes && bytes.toString("base64") === value;
}

function previousBindingCleanupLocalId(previousLocalId, nextLocalId) {
  return typeof previousLocalId === "string" && /^[A-Z0-9]{4,32}$/.test(previousLocalId) &&
    previousLocalId !== nextLocalId ? previousLocalId : null;
}

function deviceBindingBelongsTo(mappedLocalId, expectedLocalId) {
  return typeof mappedLocalId === "string" && mappedLocalId === expectedLocalId;
}

module.exports = {
  MAX_DEVICES,
  claimsForAuthoritativeBinding,
  claimsWithLocalId,
  deviceBindingBelongsTo,
  isBoundedBase64,
  nextDevices,
  previousBindingCleanupLocalId,
};
