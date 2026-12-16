package com.example.p2pcodec2

import java.math.BigInteger
import java.security.KeyFactory
import java.security.KeyPair
import java.security.spec.PKCS8EncodedKeySpec
import java.security.spec.X509EncodedKeySpec
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec
import org.bouncycastle.asn1.pkcs.PrivateKeyInfo
import org.bouncycastle.asn1.sec.ECPrivateKey
import org.bouncycastle.asn1.x509.AlgorithmIdentifier
import org.bouncycastle.asn1.x509.SubjectPublicKeyInfo
import org.bouncycastle.asn1.x9.X9ObjectIdentifiers
import org.bouncycastle.crypto.ec.CustomNamedCurves

internal data class PortableP256Material(
    val scalar: ByteArray,
    val x: ByteArray,
    val y: ByteArray
) {
    val uncompressedPoint: ByteArray get() = byteArrayOf(0x04) + x + y
    val canonicalX509: ByteArray get() = SubjectPublicKeyInfo(
        P256_ALGORITHM_IDENTIFIER,
        uncompressedPoint
    ).encoded
    val canonicalPkcs8: ByteArray get() = PrivateKeyInfo(
        P256_ALGORITHM_IDENTIFIER,
        ECPrivateKey(256, BigInteger(1, scalar))
    ).encoded
}

private val P256_ALGORITHM_IDENTIFIER = AlgorithmIdentifier(
    X9ObjectIdentifiers.id_ecPublicKey,
    X9ObjectIdentifiers.prime256v1
)

/**
 * Portable identity derivation used by the controlled production migration runtime.
 *
 * Crypto spec v1:
 * - input is exactly one 32-byte high-entropy account master;
 * - RFC 5869 HKDF-SHA-256 uses salt `xlink-portable-p256-v1/extract`, info
 *   `xlink-portable-p256-v1/scalar`, and 48 output bytes;
 * - `d = OS2IP(OKM) mod (n - 1) + 1`, eliminating invalid zero/out-of-range scalars;
 * - Q=dG uses Bouncy Castle's reviewed lightweight `CustomNamedCurves` implementation;
 * - BC is not registered as a JCA provider. JCA only materializes explicit EC specs.
 */
internal class PortableIdentityKeyDeriver {
    fun deriveMaterial(accountSecret: ByteArray): PortableP256Material {
        require(accountSecret.size == ACCOUNT_MASTER_BYTES) { "Account master must be 32 bytes" }
        val okm = hkdfSha256(
            inputKeyMaterial = accountSecret,
            salt = "xlink-portable-p256-v1/extract".toByteArray(Charsets.UTF_8),
            info = "xlink-portable-p256-v1/scalar".toByteArray(Charsets.UTF_8),
            length = 48
        )
        val scalar = BigInteger(1, okm).mod(N.subtract(BigInteger.ONE)).add(BigInteger.ONE)
        val parameters = checkNotNull(CustomNamedCurves.getByName(CURVE_NAME))
        check(parameters.n == N)
        val generator = parameters.g.normalize()
        check(generator.affineXCoord.toBigInteger() == GX)
        check(generator.affineYCoord.toBigInteger() == GY)
        val point = generator.multiply(scalar).normalize()
        return PortableP256Material(
            scalar = scalar.toFixed32(),
            x = point.affineXCoord.toBigInteger().toFixed32(),
            y = point.affineYCoord.toBigInteger().toFixed32()
        )
    }

    fun materialize(material: PortableP256Material, provider: String? = null): KeyPair {
        val factory = if (provider == null) KeyFactory.getInstance("EC")
        else KeyFactory.getInstance("EC", provider)
        return KeyPair(
            factory.generatePublic(X509EncodedKeySpec(material.canonicalX509)),
            factory.generatePrivate(PKCS8EncodedKeySpec(material.canonicalPkcs8))
        )
    }

    private fun BigInteger.toFixed32(): ByteArray {
        val raw = toByteArray()
        val unsigned = if (raw.size == 33 && raw[0] == 0.toByte()) raw.copyOfRange(1, raw.size) else raw
        require(unsigned.size <= 32)
        return ByteArray(32 - unsigned.size) + unsigned
    }

    companion object {
        private const val ACCOUNT_MASTER_BYTES = 32
        private const val CURVE_NAME = "secp256r1"
        private val N = BigInteger("FFFFFFFF00000000FFFFFFFFFFFFFFFFBCE6FAADA7179E84F3B9CAC2FC632551", 16)
        private val GX = BigInteger("6B17D1F2E12C4247F8BCE6E563A440F277037D812DEB33A0F4A13945D898C296", 16)
        private val GY = BigInteger("4FE342E2FE1A7F9B8EE7EB4A7C0F9E162BCE33576B315ECECBB6406837BF51F5", 16)
    }
}

internal fun hkdfSha256(
    inputKeyMaterial: ByteArray,
    salt: ByteArray,
    info: ByteArray,
    length: Int
): ByteArray {
    require(length in 1..(255 * 32))
    val mac = Mac.getInstance("HmacSHA256")
    mac.init(SecretKeySpec(salt, "HmacSHA256"))
    val prk = mac.doFinal(inputKeyMaterial)
    val output = ByteArray(length)
    var previous = ByteArray(0)
    var offset = 0
    var counter = 1
    while (offset < length) {
        mac.init(SecretKeySpec(prk, "HmacSHA256"))
        mac.update(previous)
        mac.update(info)
        mac.update(counter.toByte())
        previous = mac.doFinal()
        val count = minOf(previous.size, length - offset)
        previous.copyInto(output, offset, 0, count)
        offset += count
        counter++
    }
    return output
}
