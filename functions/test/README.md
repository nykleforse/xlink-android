# Firestore rules emulator tests

The default suite documents the legitimate contract that the current Android client relies on. It is green and runs in local verification and CI:

```powershell
cd functions
npm ci
npm run lint
npm test
npm run test:rules
npm run test:rules:security-target
npm run test:callables
```

`npm run lint` parses the project's JavaScript with `node --check`, including helpers,
scripts and tests, without loading them. Dependencies and hidden directories are skipped.
This is syntax validation, not a style or semantic linter. `npm test` also checks that
syntax errors fail validation and that the checker never executes the scanned code.

The security-target suite verifies the fail-closed production contract: no legacy unauthenticated fallbacks, no private binding/device reads, no token-shaped public users, no outsider signaling reads, and no forged writes. It must remain green:

```powershell
cd functions
npm ci
npm run test:rules:security-target
```

The callable suite starts Auth, Functions, and Firestore together on the isolated demo project `demo-xlink-callables`. It executes the actual `bindLocalId`, `upsertGroup`, `leaveGroup`, `deleteGroup`, and `confirmGroupMembership` endpoints through the client SDK. The tests cover free legacy-ID first claim, occupied-ID protection, key proof and rotation, device eviction, claim and Firestore access, and group roles. The Admin SDK seeds reservations for existing-identity and multi-device scenarios.

The Functions runtime stays on Node.js 22. Audit the deployed dependency tree with `npm audit --omit=dev` and the complete tooling tree with `npm audit`. Admin 14 and Functions 7 move the runtime to patched dependencies. Some audit entries remain in emulator tooling. The patched Firebase client/rules test major requires Node.js 24.12+, and the patched `tar` major changes the API that the pinned CLI uses. Review those updates when the test toolchain can move together.

`bindings/{localId}` is Admin-only. Clients discover only `bindingPublicKeys/{localId}` (`pubkey`, `updatedAt`). Existing reservations require the dry-run-first backfill before these rules ship:

```powershell
cd functions
npm run backfill:public-identities
# Review output and backup first. Explicit production execution is separate:
npm run backfill:public-identities -- --apply
```

The script never creates a binding, device membership, claim, or token owner. It only copies already-reserved public keys and removes legacy `fcmToken` / `fcmUpdatedAt` fields. Fresh identity enrollment still requires a separate trusted ownership protocol.
