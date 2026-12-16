# Delivery hardening

Scope: follow-up to retained inbox recovery. Preserve existing working-tree changes, encrypted content, identity boundaries and backup compatibility. No new dependencies or APK output.

## Work and acceptance

1. Android: page all receipts; reduce retained inbox read amplification without skipping late inserts; persist targeted group-send retries; preserve local message IDs across restart. Keep deletion and in-flight guards race-safe.
2. Notifications: derive foreground state from current process lifecycle; deduplicate repeated FCM events even when protected storage cannot open; keep message text and registration tokens out of logs.
3. Backend: verify retry and token cleanup behavior; expose explicit cleanup/index readiness checks without changing production data; keep destructive cleanup opt-in.
4. Verification: regression tests for suppressed listener, transient network failure, duplicate events, restart and deletion; documented physical-device matrix; full repository checks after integration.

Readiness is reported per item. Missing production credentials or devices must remain explicit verification gaps. Never infer completion of a physical-device test from JVM tests, or deployed index readiness from local JSON.

## Ownership

Android executor owns MainActivity and delivery policies. Notification executor owns the FCM service and process state helper. Backend executor owns Functions and backend operational scripts. Test engineer owns the device matrix and standalone delivery recovery tests. Director integrates; Overseer reviews the final code and evidence.

## Checks

Run `scripts/verify.ps1` with the Android SDK configured after all patches land. This covers JVM tests, Kotlin compile, Android lint, backend unit/syntax checks, Firestore rules/security suites and callable emulator integration. Inspect final diff and update Graphify.
