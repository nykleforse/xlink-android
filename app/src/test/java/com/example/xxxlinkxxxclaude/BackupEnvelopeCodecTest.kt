package com.example.p2pcodec2

import java.nio.charset.StandardCharsets
import java.util.Base64
import javax.crypto.AEADBadTagException
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

class BackupEnvelopeCodecTest {
    private val secret = "photo-secret".toByteArray(StandardCharsets.UTF_8)
    private val plaintext = "{\"v\":3,\"localId\":\"ABCD1234\"}".toByteArray(StandardCharsets.UTF_8)
    private val salt = ByteArray(16) { it.toByte() }
    private val v3Iv = ByteArray(12) { (16 + it).toByte() }
    private val v2Iv = ByteArray(12) { (32 + it).toByte() }

    @Test
    fun keyDerivation_matchesCurrentGoldenVectors() {
        assertEquals(
            "1/bE0UGr6i97suI+oO7yzPTiAnY008D4LlCphUDufso=",
            Base64.getEncoder().encodeToString(BackupEnvelopeCodec.deriveV2Key(secret).encoded)
        )
        assertEquals(
            "WfCDVK5hXcXhVAacQyft+mT7NbP5bpRvdowYjPpPLNM=",
            Base64.getEncoder().encodeToString(BackupEnvelopeCodec.deriveV3Key(secret, salt).encoded)
        )
    }

    @Test
    fun v2Envelope_matchesGoldenAndDecodes() {
        val encoded = BackupEnvelopeCodec.encodeV2(plaintext, secret, v2Iv)

        assertEquals(
            "WExJTktCQUsCICEiIyQlJicoKSorDA9lHfj8byb+jJWhsPrCtFs67C9kbHYnv5n492Ak02YacIJSYg8dxkLxLjw=",
            Base64.getEncoder().encodeToString(encoded)
        )
        assertArrayEquals(plaintext, BackupEnvelopeCodec.decode(encoded, secret))
    }

    @Test
    fun repositoryRestoresLegacyV2EnvelopeAndNormalizesSnapshotVersion() {
        val legacyJson = """{"v":2,"ts":99,"localId":"LEGACY","contacts":[{"id":"A","name":"Alice"}],"chats":[{"id":"A","log":"Alice|m1: hi\\t1"}]}"""
        val envelope = BackupEnvelopeCodec.encodeV2(
            legacyJson.toByteArray(StandardCharsets.UTF_8),
            secret,
            v2Iv
        )

        val snapshot = BackupRepository().decode(envelope, secret)

        assertEquals(3, snapshot.version)
        assertEquals("LEGACY", snapshot.localId)
        assertEquals(listOf(BackupContact("A", "Alice")), snapshot.contacts)
        assertEquals(listOf(BackupChat("A", "Alice|m1: hi\\t1")), snapshot.chats)
        assertEquals(emptyList<BackupGroup>(), snapshot.groups)
    }

    @Test
    fun repositoryRejectsUnknownSnapshotVersionInsideValidEnvelope() {
        val unknown = """{"v":4,"ts":1,"localId":"A","contacts":[],"chats":[]}"""
        val envelope = BackupEnvelopeCodec.encodeV3(
            unknown.toByteArray(StandardCharsets.UTF_8), secret, salt, v3Iv
        )
        assertThrows(IllegalStateException::class.java) {
            BackupRepository().decode(envelope, secret)
        }
    }

    @Test
    fun v3Envelope_matchesGoldenAndDecodes() {
        val encoded = BackupEnvelopeCodec.encodeV3(plaintext, secret, salt, v3Iv)

        assertEquals(
            "WExJTktCQUsDAAECAwQFBgcICQoLDA0ODxAREhMUFRYXGBkaGzbchJ9QjIdD3Qvp8561pdDIjHDtu3+pXzVX3qOaSojLD4mvJgCHYx2g5v+A",
            Base64.getEncoder().encodeToString(encoded)
        )
        assertArrayEquals(plaintext, BackupEnvelopeCodec.decode(encoded, secret))
        assertEquals(3, encoded[8].toInt() and 0xFF)
    }

    @Test
    fun v3CorruptionIsRejected() {
        val encoded = BackupEnvelopeCodec.encodeV3(plaintext, secret, salt, v3Iv)
        encoded[encoded.lastIndex] = (encoded.last() + 1).toByte()
        assertThrows(AEADBadTagException::class.java) {
            BackupEnvelopeCodec.decode(encoded, secret)
        }
    }

    @Test
    fun decode_preservesCurrentHeaderErrors() {
        assertEquals(
            "File too small",
            assertThrows(Exception::class.java) {
                BackupEnvelopeCodec.decode(ByteArray(20), secret)
            }.message
        )

        val wrongMagic = ByteArray(21)
        assertEquals(
            "Not an xlink backup file",
            assertThrows(Exception::class.java) {
                BackupEnvelopeCodec.decode(wrongMagic, secret)
            }.message
        )

        val unsupported = headerOnly(version = 4, size = 21)
        assertEquals(
            "Unsupported backup version 4",
            assertThrows(Exception::class.java) {
                BackupEnvelopeCodec.decode(unsupported, secret)
            }.message
        )

        val truncatedV3 = headerOnly(version = 3, size = 21)
        assertEquals(
            "v3 header truncated",
            assertThrows(Exception::class.java) {
                BackupEnvelopeCodec.decode(truncatedV3, secret)
            }.message
        )
    }

    @Test
    fun decode_wrongSecretPreservesAeadFailureType() {
        val encoded = Base64.getDecoder().decode(
            "WExJTktCQUsDAAECAwQFBgcICQoLDA0ODxAREhMUFRYXGBkaGzbchJ9QjIdD3Qvp8561pdDIjHDtu3+pXzVX3qOaSojLD4mvJgCHYx2g5v+A"
        )

        assertThrows(AEADBadTagException::class.java) {
            BackupEnvelopeCodec.decode(encoded, "wrong-secret".toByteArray(StandardCharsets.UTF_8))
        }
    }

    private fun headerOnly(version: Int, size: Int): ByteArray = ByteArray(size).also { bytes ->
        "XLINKBAK".toByteArray(StandardCharsets.US_ASCII).copyInto(bytes)
        bytes[8] = version.toByte()
    }
}
