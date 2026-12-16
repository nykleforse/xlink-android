package com.example.p2pcodec2

import java.nio.charset.StandardCharsets
import java.util.Base64
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Test

class MessagePacketCodecTest {
    @Test
    fun textPacket_preservesBase64ForDelimiterAndNewlineText() {
        val text = "hello|world\nline2"
        val payload = Base64.getEncoder().encodeToString(text.toByteArray(StandardCharsets.UTF_8))

        val wire = MessagePacketCodec.formatText("msg-1", payload)

        assertEquals("TXT|msg-1|aGVsbG98d29ybGQKbGluZTI=", wire)
        val parsed = MessagePacketCodec.parse(wire) as MessagePacket.Text
        assertEquals("msg-1", parsed.id)
        assertEquals(payload, parsed.encodedPayload)
        assertEquals(
            text,
            String(Base64.getDecoder().decode(parsed.encodedPayload), StandardCharsets.UTF_8)
        )
    }

    @Test
    fun parse_preservesLimitThreePayloadRemainder() {
        assertEquals(
            MessagePacket.Text("msg-1", "payload|with|delimiters"),
            MessagePacketCodec.parse("TXT|msg-1|payload|with|delimiters")
        )
        assertEquals(
            MessagePacket.Ack("msg-1"),
            MessagePacketCodec.parse("ACK|msg-1|ignored|tail")
        )
        assertEquals(
            MessagePacket.Read("msg-1"),
            MessagePacketCodec.parse("READ|msg-1|ignored|tail")
        )
    }

    @Test
    fun ackAndRead_formatExactUtf8Bytes() {
        assertArrayEquals(
            "ACK|msg-1|".toByteArray(StandardCharsets.UTF_8),
            MessagePacketCodec.formatAck("msg-1").toByteArray(StandardCharsets.UTF_8)
        )
        assertArrayEquals(
            "READ|msg-1|".toByteArray(StandardCharsets.UTF_8),
            MessagePacketCodec.formatRead("msg-1").toByteArray(StandardCharsets.UTF_8)
        )
    }

    @Test
    fun parse_ignoresMalformedTruncatedAndUnknownPackets() {
        assertNull(MessagePacketCodec.parse(""))
        assertNull(MessagePacketCodec.parse("TXT"))
        assertNull(MessagePacketCodec.parse("TXT|msg-1"))
        assertNull(MessagePacketCodec.parse("ACK"))
        assertNull(MessagePacketCodec.parse("READ"))
        assertNull(MessagePacketCodec.parse("UNKNOWN|msg-1|payload"))
    }

    @Test
    fun parse_preservesAcceptedEmptyFieldsAndInvalidPayloadForDownstream() {
        assertEquals(MessagePacket.Ack(""), MessagePacketCodec.parse("ACK||"))
        assertEquals(MessagePacket.Read(""), MessagePacketCodec.parse("READ||"))
        assertEquals(MessagePacket.Text("msg-1", ""), MessagePacketCodec.parse("TXT|msg-1|"))

        val invalid = MessagePacketCodec.parse("TXT|msg-1|%%%") as MessagePacket.Text
        assertThrows(IllegalArgumentException::class.java) {
            Base64.getDecoder().decode(invalid.encodedPayload)
        }
    }
}
