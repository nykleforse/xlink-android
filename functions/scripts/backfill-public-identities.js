"use strict";

// Dry-run by default. Use --apply only after reviewing output and taking a backup.
const {initializeApp} = require("firebase-admin/app");
const {FieldValue, getFirestore, Timestamp} = require("firebase-admin/firestore");

initializeApp();
const db = getFirestore();
const apply = process.argv.includes("--apply");
const isShortId = (value) => typeof value === "string" && /^[A-Z0-9]{4,32}$/.test(value);

async function main() {
  const [bindings, users] = await Promise.all([
    db.collection("bindings").get(),
    db.collection("users").get(),
  ]);
  const publicKeys = bindings.docs.filter((doc) => {
    const pubkey = doc.get("pubkey");
    return isShortId(doc.id) && typeof pubkey === "string" && pubkey.length > 0 && pubkey.length <= 4096;
  });
  const legacyUsers = users.docs.filter((doc) =>
    Object.hasOwn(doc.data(), "fcmToken") || Object.hasOwn(doc.data(), "fcmUpdatedAt"));

  console.log(JSON.stringify({mode: apply ? "apply" : "dry-run", publicKeys: publicKeys.length,
    legacyUsersToScrub: legacyUsers.length}, null, 2));
  if (!apply) return;

  const writer = db.bulkWriter();
  publicKeys.forEach((doc) => {
    const updatedAt = doc.get("updatedAt");
    writer.set(db.collection("bindingPublicKeys").doc(doc.id), {
      pubkey: doc.get("pubkey"),
      updatedAt: updatedAt instanceof Timestamp ? updatedAt : Timestamp.now(),
    }, {merge: false});
  });
  legacyUsers.forEach((doc) => writer.update(doc.ref, {
    fcmToken: FieldValue.delete(),
    fcmUpdatedAt: FieldValue.delete(),
  }));
  await writer.close();
  console.log("Applied reviewed public-key backfill and legacy user-field scrub.");
}

main().catch((error) => {
  console.error(error);
  process.exitCode = 1;
});
