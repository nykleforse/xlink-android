package com.example.p2pcodec2

import android.util.Base64
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

internal const val BACKUP_KEY_V2_SECRET = "v2_crypto_secret"

internal enum class BackupSecretSource { V2_ACCOUNT, LEGACY_V1_ACCOUNT }

internal sealed interface BackupSecretSelection {
    data class Available(val secret: ByteArray, val source: BackupSecretSource) : BackupSecretSelection
    data object NoAccount : BackupSecretSelection
    data class Unavailable(val reason: String) : BackupSecretSelection
}

/**
 * Selects the current account's backup credential. V2 identity material is never
 * used directly: HKDF gives backup encryption its own cryptographic domain.
 */
internal fun selectCurrentAccountBackupSecret(
    localId: String?,
    v2SecretB64: String?,
    legacyV1SecretB64: String?,
    decodeBase64: (String) -> ByteArray = { Base64.decode(it, Base64.NO_WRAP) }
): BackupSecretSelection {
    if (v2SecretB64.isNullOrBlank() && legacyV1SecretB64.isNullOrBlank()) {
        return BackupSecretSelection.NoAccount
    }
    if (localId.isNullOrBlank()) {
        return BackupSecretSelection.Unavailable("Account identity is incomplete")
    }
    if (!v2SecretB64.isNullOrBlank()) {
        val identitySecret = runCatching { decodeBase64(v2SecretB64) }.getOrElse {
            return BackupSecretSelection.Unavailable("V2 account secret is invalid")
        }
        return try {
            if (identitySecret.size != 32) {
                BackupSecretSelection.Unavailable("V2 account secret has invalid length")
            } else {
                BackupSecretSelection.Available(
                    deriveV2BackupSecret(identitySecret, localId),
                    BackupSecretSource.V2_ACCOUNT
                )
            }
        } finally {
            identitySecret.fill(0)
        }
    }

    val legacySecret = runCatching { decodeBase64(requireNotNull(legacyV1SecretB64)) }.getOrElse {
        return BackupSecretSelection.Unavailable("Legacy account secret is invalid")
    }
    return if (legacySecret.size == 32) {
        // Preserve the credential used by existing v2/v3 backup envelopes.
        BackupSecretSelection.Available(legacySecret, BackupSecretSource.LEGACY_V1_ACCOUNT)
    } else {
        legacySecret.fill(0)
        BackupSecretSelection.Unavailable("Legacy account secret has invalid length")
    }
}

internal fun deriveV2BackupSecret(identitySecret: ByteArray, localId: String): ByteArray {
    require(identitySecret.size == 32) { "V2 identity secret must be 32 bytes" }
    require(localId.isNotBlank()) { "Local ID is required" }
    val extractSalt = "xlink-backup-v2:extract:$localId".toByteArray(Charsets.UTF_8)
    val info = "xlink-backup-v2:envelope-key".toByteArray(Charsets.UTF_8)
    val prk = hmacSha256(extractSalt, identitySecret)
    return try {
        hmacSha256(prk, info + byteArrayOf(1))
    } finally {
        prk.fill(0)
    }
}

private fun hmacSha256(key: ByteArray, data: ByteArray): ByteArray =
    Mac.getInstance("HmacSHA256").run {
        init(SecretKeySpec(key, "HmacSHA256"))
        doFinal(data)
    }
