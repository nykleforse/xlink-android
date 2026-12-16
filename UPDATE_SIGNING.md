# Production update signing

The updater is intentionally disabled while the Gradle property
`XLINK_UPDATE_MANIFEST_PUBLIC_KEY_B64` is empty. Generate a dedicated offline
P-256 key and embed only its Base64 X.509 SubjectPublicKeyInfo public key.
Never put the private key in this repository or CI logs.

Each GitHub release must contain exactly these named metadata assets plus the APK:

- `x-link-update.json`
- `x-link-update.json.sig`

The JSON has exactly: `schema` (1), `repository`, `channel` (`stable` or `beta`),
`tag`, `packageName`, `versionName`, `versionCode`, `apkAsset`, `apkSize`, and
`apkSha256` (lowercase hex). Sign the exact raw JSON bytes with
SHA256-with-ECDSA. Store the DER signature as standard Base64 text in the `.sig`
asset. Test keys belong only in test fixtures.

Release APK signing is separate. Release Gradle tasks fail unless these external
Gradle properties or environment variables are all configured:

- `XLINK_RELEASE_STORE_FILE`
- `XLINK_RELEASE_STORE_PASSWORD`
- `XLINK_RELEASE_KEY_ALIAS`
- `XLINK_RELEASE_KEY_PASSWORD`

The release build never falls back to the repository debug key. The updater also
checks HTTPS origin/redirects, MIME and size limits, SHA-256, ZIP framing,
package/version metadata, and continuity with the installed APK signer before
opening Android's installer.

These are separate trust roots: `XLINK_RELEASE_*` signs the APK, while the offline
manifest key signs the APK metadata. Configure both outside the repository. The
public manifest key is embedded at build time; keep its matching private key offline.

Existing beta installs signed by a different debug key cannot be upgraded over a
production-signed APK. Back up chats first; those users may need to uninstall the
old beta (which removes local app data) and install the production build.

## Version 3.0 trust roots

Version 3.0 establishes a dedicated production APK certificate and an independent
P-256 update-manifest key. The public manifest key is checked into
`gradle.properties`; no private material is included in Git.

The APK certificate SHA-256 fingerprint is
`148b993c41beb82d79f38859f2048fd685a3ff0b8f2e48bc36e37be62b9a85d5`.
Keep this signer for subsequent versions to preserve Android update compatibility.

On the release workstation, keys are stored in
`%USERPROFILE%/.xlink-signing/production-v3` with access restricted to the current
Windows user. The PKCS#12 keystore uses a random password; both that password and
the separate PKCS#8 manifest private key are protected with current-user Windows
DPAPI. Keep the Windows profile and signing directory safe: copying DPAPI files
alone to another account does not recover them. Release helper scripts in that
private directory load secrets into process environment only.
