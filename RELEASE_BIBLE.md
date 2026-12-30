# XLink release bible

This is the canonical procedure for production Android releases and in-app updates.

## Invariants

- Application ID: `com.example.xxxlinkxxx`.
- Production Android signing must use `C:\Users\root\.xlink-signing\production-v3\xlink-release.p12`.
- The installed production signature must remain `148B993C41BEB82D79F38859F2048FD685A3FF0B8F2E48BC36E37BE62B9A85D5`.
- Every release must increase both `versionCode` and `versionName`.
- The update manifest signature asset name is **exactly** `x-link-update.json.sig`.

## Release assets

Every stable GitHub release must contain exactly these update assets:

1. `x-link-<version>.apk`
2. `x-link-update.json`
3. `x-link-update.json.sig`

The legacy name `x-link-update.sig` is wrong and is not recognized by the app.

The manifest must contain:

- `repository`: `nykleforse/xlink-android`
- `channel`: `stable`
- `tag`: the exact release tag, for example `v3.3.10`
- `packageName`: `com.example.xxxlinkxxx`
- `versionName` and `versionCode`: exact values from the APK
- `apkAsset`: exact APK asset name
- `apkSize`: exact byte size of the APK
- `apkSha256`: lowercase SHA-256 of the APK

The signature is a base64 ECDSA P-256/RFC3279 DER signature over the exact UTF-8 bytes of `x-link-update.json`.

## Mandatory pre-publication checks

1. Run `prepare-release.ps1 -Build` and require assemble, unit tests, and release lint to pass.
2. Verify the APK package name, version code/name, and production signing certificate.
3. Verify the manifest APK size and SHA-256 against the final APK.
4. Verify the signature using the public key configured in `gradle.properties`.
5. Query the GitHub release API and confirm all three exact asset names are present.
6. Test the in-app updater on a device with the previous production build installed. Confirm the log has no `Missing update manifest signature`, signature, hash, package, or version mismatch.
7. Confirm the installed package reports the new version and retains application data.

## Known incident

Release `v3.3.9` was initially published with `x-link-update.sig`. The app correctly rejected it because its contract requires `x-link-update.json.sig`. Do not repeat that filename mistake.
