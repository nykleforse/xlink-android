# Full interaction audit — 2026-12-16

## Scope and baseline

Director plan after Liaison intake: audit native Android controls, shared identity/network
gates, notifications, lifecycle, delivery and API failures. Preserve the existing dirty
tree, public contracts, encrypted messaging and direct P2P media. Do not build an APK,
deploy, send real messages or erase real account data.

Baseline HEAD: `aa40fe2`, branch `hardening/v2.0.5`. Existing local changes include
agent instructions, map/graph, CI files, `docs/ui-regression-audit.md` and an untracked
`MessageComposerStateTest.kt`. The latter references a production class/function absent
from the checkout. Record baseline build results separately in `audit-baseline.md`.

## Evidence and hypotheses before edits

1. Confirmed source path: `onAuthReady` disables Send after migration failure;
   its success branch never restores it. `status` and `chatStatus` are GONE in XML.
   The shared identity guard therefore makes Send, attach, calls and group actions
   appear inert, with no visible explanation.
2. Confirmed source path: anonymous auth failure only logs and has no retry entry
   except Activity initialization. A transient first-login failure leaves the shared
   network gate unavailable after connectivity recovers.
3. Confirmed source path: asynchronous DM success clears current input/reply without
   checking recipient, original draft or reply. Send is disabled through callbacks,
   without centralized request ownership or an explicit offline pending state.
4. Confirmed source path: warm notification navigation bypasses UI initialization
   and local login readiness and does not consume `openChatId`; cold and warm paths
   differ. Notification routing needs a single readiness/consumption boundary.
5. Layout baseline aligns a multiline composer with icon buttons. Check geometry
   separately from event-dispatch failure; no global invisible interceptor is proven.
6. Subsequent contract audit: contact IDs must match `[A-Z0-9]{4,32}`; unchecked
   slash-containing IDs can reach Firestore document construction. Message AES-GCM
   output adds 16 bytes, with Base64 limited to 16,384 characters by rules: maximum
   plaintext is 12,272 UTF-8 bytes. Oversize group text otherwise retries forever.
   Group names/rosters must also match the callable contract (128 characters/100 members).
   Add shared preflight validation before request, persistence and queue insertion.
7. Platform compatibility: Android documents PBKDF2WithHmacSHA256 availability from
   API 26, while the app supports API 23. Direct provider lookup in identity login,
   PIN and v3 backup paths can throw on API 23–25. Use the existing BC lightweight
   implementation only when JCA lacks the algorithm; preserve each existing char
   conversion and all keys/formats. Add forced-missing-provider and parity tests.
   Reference: https://developer.android.com/reference/javax/crypto/SecretKeyFactory

Source paths prove these branches, not device reproduction. JVM red/green evidence
will establish regression behavior. No connected ADB device or configured AVD was
found on the initial environment probe; real FCM, touch hit-testing and device
background/foreground remain explicit validation gaps unless a device becomes available.

## Implementation and verification plan

1. Complete static inventory of every XML control and dynamic click/menu/dialog action.
2. Run existing baseline tests/compile/lint before code edits. Preserve failing tests.
3. Add focused behavioral regression tests for composer ownership, duplicate dispatch,
   stale callbacks, draft changes, identity retry and notification readiness/consumption.
4. Repair the shared boundary: visible readiness/error state, single-flight retry on
   foreground and explicit user retry, and coherent control availability on recovery.
5. Route notification intents through the same deferred queue for cold/warm launches,
   respecting initialized UI, local authentication, app lock and active identity lease.
6. Make send completion request-owned; preserve drafts and handle API failure/pending
   state without blind retries or arbitrary timeouts. Preserve group durable outbox.
7. Independently review the patch (critic/Overseer); fix all substantiated findings.
8. Verifier runs final Kotlin compilation, JVM tests, Android lint, backend unit,
   Firestore rules/security/callable tests and JS syntax checks, plus available smoke.
9. Update this report with exact findings, changed files, counts and remaining limits.

## Inventory

See `interactive-inventory.md` for the full static control and callback inventory.
See `audit-baseline.md` for baseline commands and environment evidence.

## Bounded cleanup plan and independent review

`ai-slop-cleaner` is limited to changed key-derivation call sites: duplicate direct
provider lookups are the proven API 23–25 failure boundary. Behavior is locked by
existing identity/backup golden vectors and new forced-missing-provider parity tests.
Replace duplicated lookup code with one helper; retain legacy signed-byte-to-char
conversion and normal password char conversion independently. The provider fallback
is grounded compatibility (specific NoSuchAlgorithmException and official API table),
not an error-swallowing fallback. Other crypto exceptions still propagate.
Independent critic reviews this writer's plan and resulting diff. No additional
dependencies, provider registration, unrelated dead-code cleanup or redesign.

Subsequent Overseer findings: draft ownership must survive A -> B -> A without
exposing A's draft in B; storage Retry must remain available after repeated failure;
lock must be shown only after its handlers and local identity are ready, once per
lock presentation. The implementation owner is correcting these before final checks.

Final lifecycle review additionally confirmed that checking only the selected chat
and `View.VISIBLE` marks messages read behind the PIN overlay or stopped Activity.
Centralize foreground/unlocked/actual-screen read visibility, use it for cloud/P2P
receipt requests and local read cursors, and refresh read state on resume/unlock.
Test those state transitions with `ChatReadVisibilityTest` before final acceptance.

Final independent review on 2026-12-17: document export must fail if its Android
provider returns no output stream, instead of reporting success. Call setup must
terminate on every SDP failure/null description and answer-write failure, including
the accepting side before its timer starts. Repair at the stream-write and SDP
callback boundaries, with direct null/write/close and stale/current-owner tests.
