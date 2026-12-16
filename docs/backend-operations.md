# Backend operations

## Production readiness

Run `npm --prefix functions run check:production -- --project PROJECT_ID` from
the repository root with an authenticated Firebase CLI session or Application
Default Credentials. The check reads the default database's composite index
states, the push ledger's TTL field, the deployed `us-central1` cleanup
function configuration, and its Firebase-managed Cloud Scheduler job. Cleanup
readiness requires an enabled job targeting the deployed function via POST.
The check prints a sanitized summary and exits 1 when any live
prerequisite is missing. A safe preview reports `dryRunReady: true` and
`ready: false` for cleanup. The reported mode applies the local implementation
to the deployed settings. Confirm the running revision's behavior in its
scheduled-run logs.

## Retention rollout

1. Verify the target project and wait for required indexes to become ready. In
   the approved preview revision leave `RETENTION_CLEANUP_DRY_RUN=true` or unset
   and leave `RETENTION_CLEANUP_ALLOW_MUTATIONS` unset. Check for a stale
   `RETENTION_CLEANUP_DRY_RUN=false` before deploying any older revision.
2. Review several scheduled `retention_cleanup` logs. Confirm `dryRun: true`,
   zero writes and errors, and expected `wouldDelete`, `wouldExpire` and
   cutoff values. The preview samples bounded pages and gives a per-run
   estimate. The default retention window is seven days.
3. After explicit rollout approval, set both
   `RETENTION_CLEANUP_DRY_RUN=false` and
   `RETENTION_CLEANUP_ALLOW_MUTATIONS=true` in the target project's function
   environment and apply the approved revision. Review the first scheduled run
   for errors and actual expiry/deletion counts. Restore dry-run by setting
   `RETENTION_CLEANUP_DRY_RUN=true` and removing the mutation flag in the
   next serving revision.

## Message push

The backend targets registrations belonging to the current authoritative
binding, which intentionally permits three bound Auth device UIDs per identity.
It records terminal FCM outcomes per Firestore create event. The Admin-only
`messagePushEvents` collection stores event and terminal token hashes, lease
state, and a seven-day expiry. Enable its TTL field before rolling out the
trigger so the ledger ages out beyond the 24-hour retry window. This TTL applies
to the push ledger independently of scheduled retention cleanup.

The message trigger retries transient failures and skips checkpointed outcomes.
It includes `notificationEventId` in message pushes for client deduplication.
This SHA-256 event ID stays stable across retries and changes for a fresh create
event. Older payloads can still use the client's legacy deduplication key.
An FCM acceptance followed by a crash or checkpoint failure can still produce a
duplicate on replay. A push is an inbox wake-up, and FCM acceptance is separate
from the client's durable message receipt. Logs include counts and
`messageIdHash` (SHA-256 of the Firestore document ID) for correlation.
