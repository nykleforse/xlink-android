package com.example.p2pcodec2

import java.security.NoSuchAlgorithmException
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.PBEKeySpec
import org.bouncycastle.crypto.PBEParametersGenerator
import org.bouncycastle.crypto.digests.SHA256Digest
import org.bouncycastle.crypto.generators.PKCS5S2ParametersGenerator
import org.bouncycastle.crypto.params.KeyParameter

internal object Pbkdf2Compat {
    private const val ALGORITHM = "PBKDF2WithHmacSHA256"

    fun derive(
        password: CharArray,
        salt: ByteArray,
        iters: Int,
        lengthBytes: Int,
        platformFactory: () -> SecretKeyFactory = { SecretKeyFactory.getInstance(ALGORITHM) }
    ): ByteArray {
        require(lengthBytes in 1..Int.MAX_VALUE / 8) { "Invalid derived key length" }
        val keyBits = lengthBytes * 8
        val spec = PBEKeySpec(password, salt, iters, keyBits)
        return try {
            val factory = try {
                platformFactory()
            } catch (_: NoSuchAlgorithmException) {
                // Android 23–25 may not provide this factory. Match its UTF-8 password encoding.
                return deriveWithBouncyCastle(password, salt, iters, keyBits)
            }
            factory.generateSecret(spec).encoded
        } finally {
            spec.clearPassword()
        }
    }

    private fun deriveWithBouncyCastle(
        password: CharArray,
        salt: ByteArray,
        iters: Int,
        keyBits: Int
    ): ByteArray {
        val passwordBytes = PBEParametersGenerator.PKCS5PasswordToUTF8Bytes(password)
        return try {
            val generator = PKCS5S2ParametersGenerator(SHA256Digest())
            generator.init(passwordBytes, salt, iters)
            (generator.generateDerivedParameters(keyBits) as KeyParameter).key
        } finally {
            passwordBytes.fill(0)
        }
    }
}
