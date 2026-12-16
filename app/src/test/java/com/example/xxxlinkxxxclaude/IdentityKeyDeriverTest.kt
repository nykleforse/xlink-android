package com.example.p2pcodec2

import java.util.Base64
import org.junit.Assert.assertEquals
import org.junit.Test

class IdentityKeyDeriverTest {
    private val deriver: IdentityKeyDeriver = LegacyIdentityKeyDeriver()

    @Test
    fun pbkdf2_preservesSignedByteToCharGoldenVector() {
        val password = byteArrayOf(0, 127, 128.toByte(), 255.toByte(), 65)
        val salt = ByteArray(16) { it.toByte() }

        val derived = deriver.pbkdf2(password, salt, iters = 1_000, length = 32)

        assertEquals(
            "k2jWjQz1KDRexfmHnV+IuqSBXgGO/As2+KbyTaCJpDQ=",
            Base64.getEncoder().encodeToString(derived)
        )
    }

    @Test
    fun deriveLocalId_preservesFourByteUppercaseHexGolden() {
        val secret = "local-id-secret".toByteArray(Charsets.UTF_8)

        assertEquals("9C9E121F", deriver.deriveLocalId(secret))
    }

    @Test
    fun deriveEcKeyPair_preservesProviderSpecificEncodedGolden() {
        val pair = deriver.deriveEcKeyPair(fixedSecret())

        assertEquals("EC", pair.public.algorithm)
        assertEquals("X.509", pair.public.format)
        assertEquals(
            "MFkwEwYHKoZIzj0CAQYIKoZIzj0DAQcDQgAEmAQlVXUbfdLVRP1KqnviL2IqNDWBzoQ7bJZUgpk1b2EGl5FQV8qdtq/VnsNvD6EQ36So2gckr7ZmRPbNErWLHA==",
            Base64.getEncoder().encodeToString(pair.public.encoded)
        )
        assertEquals("EC", pair.private.algorithm)
        assertEquals("PKCS#8", pair.private.format)
        assertEquals(
            "MEECAQAwEwYHKoZIzj0CAQYIKoZIzj0DAQcEJzAlAgEBBCBL9mrQSpKTCwKysM5S2R24bPySDleg21K7eBelWxlDUw==",
            Base64.getEncoder().encodeToString(pair.private.encoded)
        )
    }

    private fun fixedSecret(): ByteArray = ByteArray(32) { (it * 17 + 3).toByte() }
}
