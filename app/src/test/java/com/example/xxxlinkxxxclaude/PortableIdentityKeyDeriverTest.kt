package com.example.p2pcodec2

import java.security.Security
import java.security.interfaces.ECPrivateKey
import java.security.interfaces.ECPublicKey
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PortableIdentityKeyDeriverTest {
    private val deriver = PortableIdentityKeyDeriver()

    @Test
    fun portableP256MaterialMatchesExactProviderIndependentGolden() {
        val material = deriver.deriveMaterial(fixedSecret())

        assertEquals("0751B89678D150A3AAF6044927551CB8F5191E1AFD223F2DD54B0A2533D4D4C5", material.scalar.hex())
        assertEquals("9671D6FA9F31B9F75C94CECE67FDC3C469153F508632BCA2BBD2FD089D5933C3", material.x.hex())
        assertEquals("AADDD39BCE87F06A328DF40CE7173DAEB2379EC675DF05A5C0A36313B5128404", material.y.hex())
        assertEquals(
            "049671D6FA9F31B9F75C94CECE67FDC3C469153F508632BCA2BBD2FD089D5933C3AADDD39BCE87F06A328DF40CE7173DAEB2379EC675DF05A5C0A36313B5128404",
            material.uncompressedPoint.hex()
        )
        assertEquals(
            "MFkwEwYHKoZIzj0CAQYIKoZIzj0DAQcDQgAElnHW+p8xufdclM7OZ/3DxGkVP1CGMryiu9L9CJ1ZM8Oq3dObzofwajKN9AznFz2usjeexnXfBaXAo2MTtRKEBA==",
            java.util.Base64.getEncoder().encodeToString(material.canonicalX509)
        )
        assertEquals(
            "MEECAQAwEwYHKoZIzj0CAQYIKoZIzj0DAQcEJzAlAgEBBCAHUbiWeNFQo6r2BEknVRy49RkeGv0iPy3VSwolM9TUxQ==",
            java.util.Base64.getEncoder().encodeToString(material.canonicalPkcs8)
        )
    }

    @Test
    fun defaultAndEveryUsableInstalledProviderMaterializeSameScalarAndPoint() {
        val material = deriver.deriveMaterial(fixedSecret())
        val pairs = mutableListOf(deriver.materialize(material))
        Security.getProviders().forEach { provider ->
            if (provider.services.any { it.type == "KeyFactory" && it.algorithm == "EC" }) {
                runCatching { deriver.materialize(material, provider.name) }.getOrNull()?.let(pairs::add)
            }
        }

        assertTrue(pairs.isNotEmpty())
        pairs.forEach { pair ->
            val privateKey = pair.private as ECPrivateKey
            val publicKey = pair.public as ECPublicKey
            assertArrayEquals(material.scalar, privateKey.s.toFixed32())
            assertArrayEquals(material.x, publicKey.w.affineX.toFixed32())
            assertArrayEquals(material.y, publicKey.w.affineY.toFixed32())
            if (pair.public.format == "X.509") assertArrayEquals(material.canonicalX509, pair.public.encoded)
            if (pair.private.format == "PKCS#8") assertArrayEquals(material.canonicalPkcs8, pair.private.encoded)
        }
    }

    @Test
    fun legacyGoldenRemainsUnchangedBesidePortableSeam() {
        val pair = LegacyIdentityKeyDeriver().deriveEcKeyPair(fixedSecret())
        assertEquals(
            "MFkwEwYHKoZIzj0CAQYIKoZIzj0DAQcDQgAEmAQlVXUbfdLVRP1KqnviL2IqNDWBzoQ7bJZUgpk1b2EGl5FQV8qdtq/VnsNvD6EQ36So2gckr7ZmRPbNErWLHA==",
            java.util.Base64.getEncoder().encodeToString(pair.public.encoded)
        )
    }

    private fun fixedSecret(): ByteArray = ByteArray(32) { (it * 17 + 3).toByte() }
    private fun ByteArray.hex() = joinToString("") { "%02X".format(it) }
    private fun java.math.BigInteger.toFixed32(): ByteArray = toByteArray().let { raw ->
        val unsigned = if (raw.size == 33 && raw[0] == 0.toByte()) raw.copyOfRange(1, raw.size) else raw
        ByteArray(32 - unsigned.size) + unsigned
    }
}
