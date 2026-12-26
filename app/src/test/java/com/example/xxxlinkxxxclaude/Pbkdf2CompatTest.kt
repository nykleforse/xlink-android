package com.example.p2pcodec2

import java.security.NoSuchAlgorithmException
import java.util.Base64
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

class Pbkdf2CompatTest {
    private val salt = ByteArray(16) { it.toByte() }

    @Test
    fun missingPlatformAlgorithmPreservesPinHash() {
        assertFallbackMatchesGolden(
            "123456".toCharArray(), 600_000, "k5IuOfF746yC7knkG2ibL4Jf/LmxjGRAY1DJK0+jxZw="
        )
    }

    @Test
    fun fallbackPreservesBothPasswordEncodings() {
        val unicode = "пароль💬"
        assertFallbackMatchesGolden(
            unicode.toCharArray(), 1_000, "nXXj4r3R+bIQkNb8oS5LLfkO+xP9bVspKTj1y3gk9AM="
        )
        assertFallbackMatchesGolden(
            unicode.toByteArray(Charsets.UTF_8).map { it.toInt().toChar() }.toCharArray(),
            1_000,
            "baW2mj/MSOXX1oLF2myScBdHLofUYzCmXiwy+x0Tf0E="
        )
    }

    @Test
    fun fallbackReadsExistingV3BackupKey() {
        val existing = "photo-secret".toByteArray(Charsets.UTF_8)
        val password = existing.map { it.toInt().toChar() }.toCharArray()
        val fallback = deriveWithoutPlatform(password, 600_000)
        assertArrayEquals(BackupEnvelopeCodec.deriveV3Key(existing, salt).encoded, fallback)
        assertEquals(
            "WfCDVK5hXcXhVAacQyft+mT7NbP5bpRvdowYjPpPLNM=",
            Base64.getEncoder().encodeToString(fallback)
        )
    }

    @Test
    fun unexpectedProviderFailureIsNotSwallowed() {
        assertThrows(IllegalStateException::class.java) {
            Pbkdf2Compat.derive("password".toCharArray(), salt, 1_000, 32) {
                error("provider failure")
            }
        }
    }

    private fun assertFallbackMatchesGolden(password: CharArray, iters: Int, expected: String) {
        val fallback = deriveWithoutPlatform(password, iters)
        assertEquals(expected, Base64.getEncoder().encodeToString(fallback))
        assertArrayEquals(Pbkdf2Compat.derive(password, salt, iters, 32), fallback)
    }

    private fun deriveWithoutPlatform(password: CharArray, iters: Int): ByteArray {
        var lookups = 0
        val derived = Pbkdf2Compat.derive(password, salt, iters, 32) {
            lookups++
            throw NoSuchAlgorithmException("Android API 23–25")
        }
        assertEquals(1, lookups)
        return derived
    }
}
