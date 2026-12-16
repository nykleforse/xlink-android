package com.example.p2pcodec2

internal sealed interface MessagePacket {
    data class Ack(val id: String) : MessagePacket
    data class Read(val id: String) : MessagePacket
    data class Text(val id: String, val encodedPayload: String) : MessagePacket
}

internal object MessagePacketCodec {
    internal fun parse(packet: String): MessagePacket? {
        val parts = packet.split("|", limit = 3)
        return when (parts.firstOrNull()) {
            "ACK" -> {
                val id = parts.getOrNull(1) ?: return null
                MessagePacket.Ack(id)
            }
            "READ" -> {
                val id = parts.getOrNull(1) ?: return null
                MessagePacket.Read(id)
            }
            "TXT" -> {
                val id = parts.getOrNull(1) ?: return null
                val payload = parts.getOrNull(2) ?: return null
                MessagePacket.Text(id, payload)
            }
            else -> null
        }
    }

    internal fun formatText(id: String, encodedPayload: String): String =
        "TXT|$id|$encodedPayload"

    internal fun formatAck(id: String): String = "ACK|$id|"

    internal fun formatRead(id: String): String = "READ|$id|"
}
