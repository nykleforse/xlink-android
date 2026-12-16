package com.example.p2pcodec2

import java.nio.charset.StandardCharsets
import java.util.Base64
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PhotoPacketCodecTest {
    @Test
    fun startParser_acceptsCurrentAndLegacyGrammar() {
        assertEquals(
            PhotoPacket.Start("transfer-1", 2, "pub:iv:key", "photo-iv", ""),
            PhotoPacketCodec.parseIncoming("PHO_START|transfer-1|2|pub:iv:key|photo-iv")
        )
        assertEquals(
            PhotoPacket.Start("transfer-1", 2, "pub:iv:key", "photo-iv", "legacy-chat"),
            PhotoPacketCodec.parseIncoming(
                "PHO_START|transfer-1|2|pub:iv:key|photo-iv|legacy-chat|ignored"
            )
        )
    }

    @Test
    fun packetFormatters_preserveExactUtf8Bytes() {
        assertPacketBytes(
            "PHO_START|transfer-1|2|pub:iv:key|photo-iv",
            PhotoPacketCodec.formatStart("transfer-1", 2, "pub:iv:key", "photo-iv")
        )
        assertPacketBytes(
            "PHO_CHUNK|transfer-1|0|AAEC",
            PhotoPacketCodec.formatChunk("transfer-1", 0, "AAEC")
        )
        assertPacketBytes("PHO_END|transfer-1", PhotoPacketCodec.formatEnd("transfer-1"))
        assertPacketBytes("PHO_ABORT|transfer-1", PhotoPacketCodec.formatAbort("transfer-1"))
        assertPacketBytes("PHO_ACK|transfer-1", PhotoPacketCodec.formatAck("transfer-1"))
        assertPacketBytes(
            "PHO_NACK|transfer-1|incomplete",
            PhotoPacketCodec.formatNack("transfer-1", "incomplete")
        )
    }

    @Test
    fun chunkParser_preservesRawBase64AndIndexBoundariesForMain() {
        assertEquals(
            PhotoPacket.Chunk("transfer-1", 0, "AAEC"),
            PhotoPacketCodec.parseIncoming("PHO_CHUNK|transfer-1|0|AAEC")
        )
        assertEquals(
            PhotoPacket.Chunk("transfer-1", -1, "%%%"),
            PhotoPacketCodec.parseIncoming("PHO_CHUNK|transfer-1|-1|%%%|ignored")
        )
    }

    @Test
    fun parseIncoming_ignoresMalformedUnknownAndWrongPrefixes() {
        assertNull(PhotoPacketCodec.parseIncoming(""))
        assertNull(PhotoPacketCodec.parseIncoming("PHO_START"))
        assertNull(PhotoPacketCodec.parseIncoming("PHO_START|id|bad|key|iv"))
        assertNull(PhotoPacketCodec.parseIncoming("PHO_STARTER|id|1|key|iv"))
        assertNull(PhotoPacketCodec.parseIncoming("PHO_CHUNK|id|0"))
        assertNull(PhotoPacketCodec.parseIncoming("PHO_CHUNK|id|bad|AAEC"))
        assertNull(PhotoPacketCodec.parseIncoming("PHO_END"))
        assertNull(PhotoPacketCodec.parseIncoming("PHO_ABORT"))
        assertNull(PhotoPacketCodec.parseIncoming("PHO_ACK|id"))
        assertNull(PhotoPacketCodec.parseIncoming("UNKNOWN|id"))
    }

    @Test
    fun limitsAndControlMatching_enforceExactSafeBoundaries() {
        assertFalse(PhotoPacketCodec.isSupportedChunkCount(0))
        assertTrue(PhotoPacketCodec.isSupportedChunkCount(1))
        assertTrue(PhotoPacketCodec.isSupportedChunkCount(4096))
        assertFalse(PhotoPacketCodec.isSupportedChunkCount(4097))

        assertTrue(PhotoPacketCodec.isAckFor("PHO_ACK|transfer-1", "transfer-1"))
        assertFalse(PhotoPacketCodec.isAckFor("PHO_ACK|transfer-1|extra", "transfer-1"))
        assertTrue(PhotoPacketCodec.isNackFor("PHO_NACK|transfer-1|save_failed", "transfer-1"))
        assertFalse(PhotoPacketCodec.isNackFor("PHO_NACK|transfer-12|save_failed", "transfer-1"))
        assertFalse(PhotoPacketCodec.isNackFor("PHO_NACK|transfer-1", "transfer-1"))
        assertFalse(PhotoPacketCodec.isNackFor("PHO_NACK|other", "transfer-1"))

        assertTrue(PhotoPacketCodec.isSafeTransferId("ALICE001-photo-123"))
        assertFalse(PhotoPacketCodec.isSafeTransferId("../escape"))
        assertFalse(PhotoPacketCodec.isSafeTransferId("dir/escape"))
        assertTrue(PhotoPacketCodec.canRetainChunk(0, PhotoPacketCodec.MAX_CHUNK_BYTES))
        assertFalse(PhotoPacketCodec.canRetainChunk(0, PhotoPacketCodec.MAX_CHUNK_BYTES + 1))
        assertFalse(PhotoPacketCodec.canRetainChunk(
            PhotoPacketCodec.MAX_ENCRYPTED_PHOTO_BYTES, 1
        ))
    }

    @Test
    fun parserRejectsUnsafeTransferIdsAndOversizedChunkText() {
        assertNull(PhotoPacketCodec.parseIncoming("PHO_START|../escape|1|key|iv"))
        assertNull(PhotoPacketCodec.parseIncoming("PHO_CHUNK|dir/escape|0|AAEC"))
        assertFalse(PhotoPacketCodec.isSupportedEncodedChunk("A".repeat(16_001)))
    }

    @Test
    fun startCryptoValidationRejectsMalformedOrWrongSizedFields() {
        val encode: (ByteArray) -> String = { Base64.getEncoder().encodeToString(it) }
        val decode: (String) -> ByteArray = { Base64.getDecoder().decode(it) }
        val valid = PhotoPacketCodec.decodeStartCrypto(
            listOf(encode(ByteArray(91)), encode(ByteArray(12)), encode(ByteArray(48))).joinToString(":"),
            encode(ByteArray(12)),
            decode
        )
        assertEquals(12, valid?.photoIv?.size)
        assertNull(PhotoPacketCodec.decodeStartCrypto("%%%:bad:key", "%%%", decode))
        assertNull(PhotoPacketCodec.decodeStartCrypto(
            listOf(encode(ByteArray(91)), encode(ByteArray(11)), encode(ByteArray(48))).joinToString(":"),
            encode(ByteArray(12)),
            decode
        ))
        assertNull(PhotoPacketCodec.decodeStartCrypto(
            listOf(encode(ByteArray(91)), encode(ByteArray(12)), encode(ByteArray(48))).joinToString(":"),
            encode(ByteArray(16)),
            decode
        ))
    }

    private fun assertPacketBytes(expected: String, actual: String) {
        assertArrayEquals(
            expected.toByteArray(StandardCharsets.UTF_8),
            actual.toByteArray(StandardCharsets.UTF_8)
        )
    }
}
