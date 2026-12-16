# Delivery hardening results — 2026-12-16

## Implemented

- Receipt polling visits all document-ID pages instead of stopping at 50. Status updates cannot downgrade READ.
- Inbox reconciliation uses server reads and an overlapping timestamp window. ID-ordered full recovery advances one page per tick and runs again periodically, covering legacy timestamps and late inserts without scanning all retained history every five seconds.
- Group sends commit their outgoing history and per-recipient queue together in encrypted preferences. Success/receipts remove only confirmed recipients. Interrupted or failed recipients remain queued across Activity/process recreation.
- Acquisition-owned work gates hold document and canonical IDs through the UI callback. A failed acquisition cannot release someone else's work.
- New escaped message headers preserve arbitrary authors and IDs inside the existing encrypted journal and backup format. No dependency or Room migration was introduced. Legacy ID-less or delimiter-ambiguous entries cannot be reliably matched to remote documents; body-based deduplication is deliberately avoided.
- Deletion requires a durable tombstone first. Tombstones are not expired on elapsed time because dry-run or delayed server cleanup cannot prove a remote document is absent. UI commit repeats the deletion check.
- Receipt pruning first durably processes status/fanout confirmation and preserves concurrent READ upgrades.
- Foreground notification state belongs to the current process. Push deduplication uses a creation-event hash when present, with legacy message-ID fallback. Locked-storage fallback is RAM-only; once storage recovers, a subsequent duplicate persists the marker before suppression.
- Backend event checkpoints avoid repeating known successful token sends, serialize concurrent event processing, retry transient failures, and protect refreshed token registrations using transactional version checks. A crash between FCM acceptance and checkpoint can still repeat a push; client deduplication remains necessary.
- Production readiness reads index states, ledger TTL, cleanup configuration and the Scheduler job/target. Destructive cleanup requires two explicit flags. The existing three-device policy remains intentional.

## Verification

Full repository verification ran successfully: Android JVM tests, Kotlin compile, lint, backend unit/syntax tests, 13 Firestore regression tests, 21 security tests and 3 callable integration scenarios. Final targeted reruns cover subsequent review fixes; final counts are reported in the session handoff.

No APK, deployment, commit or push was performed. No physical Android device, configured AVD or system image was available. Device cases in `delivery-validation.md` are planned, not executed. FCM TTL remains 30 seconds; retained inbox recovery supplies message delivery after long offline periods independently of queued alerts.

## Production inspection (read-only)

`npm --prefix functions run check:production -- --project xxxlinkxxx-81cbf` returned exit 1: all four declared composite indexes MISSING; `messagePushEvents.expiresAt` TTL UNSET; cleanup function and Scheduler job returned 404. This is a rollout blocker, not a passing test. No production mutation was attempted.

Use `backend-operations.md` for reviewed dry-run-first rollout. Production changes and enabling deletion remain separate actions requiring explicit direction. The measured incident frequency and original production root cause remain unproven without a correlated device/server trace.

## Remaining limits

The local journal remains encrypted SharedPreferences with escaped structured headers, not a relational database. Tombstones and pending fanout are installation-local and are not included in existing backup snapshots. Historical entries without trustworthy IDs remain ambiguous. RAM-only notification dedupe is bounded to 512 keys and cannot survive process death while secure storage stays unavailable. These limits must not be described as fully resolved device/runtime guarantees.
