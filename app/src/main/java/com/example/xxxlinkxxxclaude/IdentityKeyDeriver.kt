package com.example.p2pcodec2

import java.security.KeyPair
import java.security.KeyPairGenerator
import java.security.MessageDigest
import java.security.SecureRandom
import java.security.spec.ECGenParameterSpec
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.PBEKeySpec

internal interface IdentityKeyDeriver {
    fun pbkdf2(
        password: ByteArray,
        salt: ByteArray,
        iters: Int,
        length: Int
    ): ByteArray

    fun deriveLocalId(photoSecret: ByteArray): String

    fun deriveEcKeyPair(photoSecret: ByteArray): KeyPair
}

internal class LegacyIdentityKeyDeriver : IdentityKeyDeriver {
    /** PBKDF2-HMAC-SHA256. password = key material, salt = personalization. */
    override fun pbkdf2(
        password: ByteArray,
        salt: ByteArray,
        iters: Int,
        length: Int
    ): ByteArray {
        val spec = PBEKeySpec(
            password.map { it.toInt().toChar() }.toCharArray(),
            salt,
            iters,
            length * 8
        )
        val factory = SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256")
        return factory.generateSecret(spec).encoded
    }

    /** 8-char uppercase hex ID, derived deterministically from photo secret. */
    override fun deriveLocalId(photoSecret: ByteArray): String =
        sha256("xlink-id-v1:".toByteArray(Charsets.UTF_8) + photoSecret)
            .take(4)
            .joinToString("") { "%02X".format(it) }

    /**
     * Derives an EC P-256 keypair deterministically from photo secret.
     * Same photo → same keypair, on any device, with no server involvement.
     * 64 bytes of deterministic material cover any provider's internal retry loop.
     */
    override fun deriveEcKeyPair(photoSecret: ByteArray): KeyPair {
        val seed = sha256("xlink-ec-key-v1:".toByteArray(Charsets.UTF_8) + photoSecret)
        val material = seed + sha256(seed) // 64 bytes
        var pos = 0
        val det = object : SecureRandom() {
            override fun nextBytes(out: ByteArray) {
                for (i in out.indices) { out[i] = material.getOrElse(pos++) { 0 } }
            }
            override fun generateSeed(n: Int): ByteArray = ByteArray(n)
        }
        val kpg = KeyPairGenerator.getInstance("EC")
        kpg.initialize(ECGenParameterSpec("secp256r1"), det)
        return kpg.generateKeyPair()
    }

    private fun sha256(bytes: ByteArray): ByteArray =
        MessageDigest.getInstance("SHA-256").digest(bytes)
}
