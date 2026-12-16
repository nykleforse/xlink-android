package com.example.p2pcodec2

import java.io.ByteArrayOutputStream
import java.security.MessageDigest
import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.SecretKey
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.PBEKeySpec
import javax.crypto.spec.SecretKeySpec

internal object BackupEnvelopeCodec {
    private const val MAGIC = "XLINKBAK"
    private const val VERSION_V2 = 2
    private const val VERSION_V3 = 3
    private const val SALT_BYTES = 16
    private const val IV_BYTES = 12
    private const val PBKDF2_ITERS = 600_000

    /** Legacy v2 derivation retained for importing and characterizing v2 envelopes. */
    internal fun deriveV2Key(photoSecret: ByteArray): SecretKey {
        val info = "xlink-backup-v1:".toByteArray(Charsets.UTF_8)
        return SecretKeySpec(MessageDigest.getInstance("SHA-256").digest(info + photoSecret), "AES")
    }

    /** v3 derivation: PBKDF2-HMAC-SHA256 with the envelope's 16-byte salt. */
    internal fun deriveV3Key(photoSecret: ByteArray, salt: ByteArray): SecretKey {
        val spec = PBEKeySpec(
            photoSecret.map { it.toInt().toChar() }.toCharArray(),
            salt,
            PBKDF2_ITERS,
            256
        )
        val derived = SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256")
            .generateSecret(spec)
            .encoded
        return SecretKeySpec(derived, "AES")
    }

    /** Production v3 encoder: fresh random 16-byte salt and 12-byte IV per envelope. */
    internal fun encodeV3(plaintext: ByteArray, photoSecret: ByteArray): ByteArray {
        val iv = ByteArray(IV_BYTES).also { SecureRandom().nextBytes(it) }
        val salt = ByteArray(SALT_BYTES).also { SecureRandom().nextBytes(it) }
        return encodeV3(plaintext, photoSecret, salt, iv)
    }

    /** Deterministic v2 encoder seam used to lock the legacy envelope format. */
    internal fun encodeV2(
        plaintext: ByteArray,
        photoSecret: ByteArray,
        iv: ByteArray
    ): ByteArray = encode(
        version = VERSION_V2,
        plaintext = plaintext,
        key = deriveV2Key(photoSecret),
        salt = null,
        iv = iv
    )

    /** Deterministic v3 encoder seam; production supplies random salt and IV above. */
    internal fun encodeV3(
        plaintext: ByteArray,
        photoSecret: ByteArray,
        salt: ByteArray,
        iv: ByteArray
    ): ByteArray = encode(
        version = VERSION_V3,
        plaintext = plaintext,
        key = deriveV3Key(photoSecret, salt),
        salt = salt,
        iv = iv
    )

    internal fun decode(bytes: ByteArray, photoSecret: ByteArray): ByteArray {
        if (bytes.size < 21) throw Exception("File too small")
        val magic = String(bytes, 0, 8, Charsets.US_ASCII)
        if (magic != MAGIC) throw Exception("Not an xlink backup file")
        val version = bytes[8].toInt() and 0xFF

        val (key, iv, ciphertext) = when (version) {
            VERSION_V2 -> {
                // v2: [magic:8][version:1][iv:12][ciphertext]
                val iv = bytes.copyOfRange(9, 9 + IV_BYTES)
                val ciphertext = bytes.copyOfRange(9 + IV_BYTES, bytes.size)
                Triple(deriveV2Key(photoSecret), iv, ciphertext)
            }
            VERSION_V3 -> {
                // v3: [magic:8][version:1][salt:16][iv:12][ciphertext]
                if (bytes.size < 9 + SALT_BYTES + IV_BYTES) throw Exception("v3 header truncated")
                val salt = bytes.copyOfRange(9, 9 + SALT_BYTES)
                val ivOffset = 9 + SALT_BYTES
                val iv = bytes.copyOfRange(ivOffset, ivOffset + IV_BYTES)
                val ciphertext = bytes.copyOfRange(ivOffset + IV_BYTES, bytes.size)
                Triple(deriveV3Key(photoSecret, salt), iv, ciphertext)
            }
            else -> throw Exception("Unsupported backup version $version")
        }

        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(128, iv))
        return cipher.doFinal(ciphertext)
    }

    private fun encode(
        version: Int,
        plaintext: ByteArray,
        key: SecretKey,
        salt: ByteArray?,
        iv: ByteArray
    ): ByteArray {
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, key, GCMParameterSpec(128, iv))
        val ciphertext = cipher.doFinal(plaintext)

        return ByteArrayOutputStream().use { out ->
            out.write(MAGIC.toByteArray(Charsets.US_ASCII))
            out.write(version)
            if (salt != null) out.write(salt)
            out.write(iv)
            out.write(ciphertext)
            out.toByteArray()
        }
    }
}
