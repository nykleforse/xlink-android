# X-link

Encrypted voice and messaging for Android. Calls and direct photos travel over WebRTC. Firestore stores encrypted message bodies and delivery metadata. The app derives the account identity on the device from a photo and password.

For source owners and agent startup, see the [project map](PROJECT_MAP.md).

**Configured app version:** `v3.0` · minSdk 23 · targetSdk 34

---

## What it does

- **Voice calls.** WebRTC audio in Comfy mode, or Codec2 audio over a DataChannel in Base and Xtream modes. TURN provides relay fallback when configured.
- **1:1 messages.** ECIES envelope with ephemeral P-256, ECDH, and AES-256-GCM.
- **Group chats.** Messages fan out to members. The app loads an unknown group from Firestore when it receives a group message.
- **Reply-to.** Long-press a message, reply with a quoted preview.
- **Photo transfer.** Photo bytes travel over a separate peer-to-peer DataChannel. Firestore carries the transfer signaling.
- **Search.** Inline pill-style search across chats and contacts.
- **Auto-update.** When a manifest public key is configured, the app checks GitHub Releases and verifies the signed manifest and APK before opening the installer.
- **Beta logger.** Beta builds capture the app’s diagnostics in rotating local log files that users can share.

---

## Security model

| Layer | Mechanism |
|------|-----------|
| Identity | Photo and password derive a v2 account secret and a separate `localId` through PBKDF2-HMAC-SHA256 (600,000 iterations) and domain-separated hashes. Controlled migration governs when an account can switch from its legacy P-256 key to the portable key. |
| Server bind | Firebase Auth anonymous UID → callable `bindLocalId`; a free legacy ID is atomically claimed by its first valid key proof, while existing bindings require the stored-key proof for rotation |
| Device cap | Each `localId` can have up to three bound Auth device UIDs. A new bind at capacity evicts the least recently bound UID from the authoritative binding. Push targets current bound UIDs with valid registrations. |
| Messages | Firestore stores ECIES ciphertext with routing and delivery metadata. |
| Keys at rest | `EncryptedSharedPreferences` wrapped by Android Keystore master key |
| PIN / biometric | When app lock is enabled, the app requires a PIN or configured biometrics on cold start. |
| Backup | V3 envelope uses PBKDF2-HMAC-SHA256 with a fresh salt; v2 account material is first separated with a backup-only HKDF domain |
| Push | FCM sends data messages with identifiers and generic notification text. The message body remains encrypted. |

See [Production rollout](#production-rollout), [TURN](#turn), and [update signing](UPDATE_SIGNING.md) for open rollout requirements.

---

## Stack

- **Android:** Kotlin, ViewBinding, ConstraintLayout, Material 3 components, custom drawer-style dark theme
- **Voice:** `io.github.webrtc-sdk:android` + Codec2 via CMake/NDK (`arm64-v8a`, `armeabi-v7a`)
- **Crypto:** JCE (`KeyAgreement`, `Cipher/GCM`, `MessageDigest`) + `androidx.security:security-crypto`
- **Backend:** Firebase Auth, Firestore, Cloud Functions (Node 22), FCM
- **QR:** ZXing core + `journeyapps:zxing-android-embedded`
- **Build:** Gradle Kotlin DSL, AGP 8.3.2, Kotlin 1.9.23, Java 17 bytecode. CI uses JDK 21.

---

## Layout

```
app/                                 Android module
├── src/main/java/
│   ├── com/example/p2pcodec2/         FCM, foreground service, Codec2 bridge
│   └── com/example/xxxlinkxxxclaude/  MainActivity + app logic (package com.example.p2pcodec2)
├── src/main/cpp/                      codec2 native + JNI shim
└── src/main/res/                      layouts, drawables, raw sounds
functions/                          Cloud Functions (bindLocalId, FCM dispatch)
firestore.rules                     Fail-closed access for authenticated, authoritatively bound recipients
scripts/                            Local and CI verification
.agents/                            Multi-agent coordination framework + registry
```

---

## Local setup and verification

Use JDK 21, Node.js 22, and Android SDK 34 with build tools 34.0.0 and NDK
26.1.10909125 to match [CI](.github/workflows/verify.yml). Native builds also
need CMake 3.22.1 or later. For a local run against Firebase, put your project’s
configuration at `app/google-services.json`.

Run the full checks from the repository root in PowerShell. Make Java available
on PATH for the Firebase emulators. The script installs the locked Functions
dependencies with `npm ci` and runs Android unit tests, Kotlin compilation, Android
lint, backend syntax and unit tests, and both Firestore rules suites. It also
runs identity binding and group integration tests against the local Auth,
Functions, and Firestore emulators, then checks the Git diff for whitespace errors.
[Verification script](scripts/verify.ps1) and [backend tests](functions/test/README.md).

```powershell
./scripts/verify.ps1
```

For an Android-only check on Windows:

```powershell
.\gradlew.bat :app:testDebugUnitTest :app:compileDebugKotlin :app:lintDebug
```

### Build or install an APK

Run these tasks only when you intend to create an APK. Use `gradlew.bat` on
Windows.

```bash
# Build and install a debug APK on a connected device
./gradlew :app:installDebug

# Build a release APK with external signing configured
./gradlew :app:assembleRelease
# Output: app/build/outputs/apk/release/x-link-<versionName>.apk
```

## TURN

TURN credentials are not
stored in `local.properties` or baked into the APK. The authenticated client obtains
short-lived credentials from the `getTurnCredentials` callable and keeps them only in
memory. The only supported backend issuer is coturn REST authentication: set
`TURN_PROVIDER=coturn-rest`, configure `TURN_URLS` as a JSON array, optionally set
`TURN_TTL_SECONDS` (60–3600; default 600), and store coturn's exact
`static-auth-secret` in the Functions secret `TURN_SHARED_SECRET`. Missing or unknown
providers disable credential issuance. Never put a Metered API key, arbitrary provider
secret, or long-lived TURN password in `TURN_SHARED_SECRET`; this implementation does
not call Metered or any third-party credential API.

The app fetches TURN credentials at connection setup and renews them during
connected calls and accepted photo transfers. When both devices support ICE
restart, the initiating device exchanges new ICE settings using the renewed
credentials. Older peers continue using the initial signaling flow. If TURN
credentials are unavailable at setup, the connection tries STUN only.

Before rollout, test long calls and direct photo transfers on physical devices
behind restrictive or symmetric NAT with your coturn configuration.

---

## Production rollout

The fail-closed rules require authoritative `bindings/{localId}` ownership and
device membership before a client receives access. A free legacy ID is claimed
atomically by the first valid photo+password key proof; an occupied ID cannot be
overwritten without the previously bound key. Before any production rollout,
back up Firestore and verify the target project and credentials. From the repository
root, run `npm --prefix functions run backfill:public-identities` in dry-run mode.
Review the result before adding `-- --apply`. The migration copies public keys from
existing reservations and removes legacy token fields. Complete the migration for
existing accounts before deploying the rules or functions.

Retention cleanup defaults to a dry-run. Review the
[backend rollout and readiness checks](docs/backend-operations.md) before
authorizing expiry updates or deletion.

After completing the rollout prerequisites, run the deployment commands from
the repository root. Set `FIREBASE_PROJECT_ID` to the intended project.

```bash
npm --prefix functions ci
npm --prefix functions exec --no -- firebase deploy --project "$FIREBASE_PROJECT_ID" --only functions
npm --prefix functions exec --no -- firebase deploy --project "$FIREBASE_PROJECT_ID" --only firestore:rules
npm --prefix functions exec --no -- firebase deploy --project "$FIREBASE_PROJECT_ID" --only firestore:indexes
```

---

## Versioning + releases

- `main` — stable line + beta cuts
- `develop` — kept in sync with `main`
- Use release tags that match the Android version name with a `v` prefix, such as `v3.0`.
- To publish an update, include the signed manifest, its signature, and the
  manifest-named APK in the GitHub release for the tag.
- Production releases require two independent external trust roots: the Android
  release keystore and the offline update-manifest signing key. See
  [`UPDATE_SIGNING.md`](UPDATE_SIGNING.md); neither private key belongs in the repo.

---

## Status

Check the [English](en_Version.txt) or [Russian](rus_Version.txt) version
history and the migration requirements before upgrading.
Existing beta installations signed with a different key need a backup before
switching to the production-signed build. [Update signing](UPDATE_SIGNING.md)
