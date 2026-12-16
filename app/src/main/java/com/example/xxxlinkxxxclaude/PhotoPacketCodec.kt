package com.example.p2pcodec2

internal sealed interface PhotoPacket {
    data class Start(
        val transferId: String,
        val totalChunks: Int,
        val encryptedKey: String,
        val iv: String,
        val legacyChatId: String
    ) : PhotoPacket

    data class Chunk(
        val transferId: String,
        val index: Int,
        val encodedData: String
    ) : PhotoPacket

    data class Abort(val transferId: String) : PhotoPacket
    data class End(val transferId: String) : PhotoPacket
}

internal data class PhotoStartCrypto(
    val ephemeralPublicKey: ByteArray,
    val wrappingIv: ByteArray,
    val wrappedAesKey: ByteArray,
    val photoIv: ByteArray
)

internal object PhotoPacketCodec {
    internal const val MAX_CHUNK_BYTES = 12_000
    internal const val MAX_ENCRYPTED_PHOTO_BYTES = 8 * 1024 * 1024
    internal const val MAX_PACKET_BYTES = 17_000
    private const val MAX_ENCODED_CHUNK_CHARS = 16_000
    private val safeTransferId = Regex("^[A-Za-z0-9][A-Za-z0-9_-]{0,127}$")

    internal fun parseIncoming(packet: String): PhotoPacket? {
        return when {
            packet.startsWith("PHO_START|") -> {
                val parts = packet.split("|")
                if (parts.size < 5) return null
                val totalChunks = parts[2].toIntOrNull() ?: return null
                val transferId = parts[1].takeIf(::isSafeTransferId) ?: return null
                PhotoPacket.Start(
                    transferId = transferId,
                    totalChunks = totalChunks,
                    encryptedKey = parts[3],
                    iv = parts[4],
                    legacyChatId = parts.getOrNull(5) ?: ""
                )
            }
            packet.startsWith("PHO_CHUNK|") -> {
                val parts = packet.split("|")
                if (parts.size < 4) return null
                val index = parts[2].toIntOrNull() ?: return null
                val transferId = parts[1].takeIf(::isSafeTransferId) ?: return null
                PhotoPacket.Chunk(transferId, index, parts[3])
            }
            packet.startsWith("PHO_ABORT|") -> {
                val parts = packet.split("|")
                if (parts.size < 2) return null
                PhotoPacket.Abort(parts[1].takeIf(::isSafeTransferId) ?: return null)
            }
            packet.startsWith("PHO_END|") -> {
                val parts = packet.split("|")
                if (parts.size < 2) return null
                PhotoPacket.End(parts[1].takeIf(::isSafeTransferId) ?: return null)
            }
            else -> null
        }
    }

    internal fun isSupportedChunkCount(totalChunks: Int): Boolean =
        totalChunks in 1..4096

    internal fun isSafeTransferId(transferId: String): Boolean = safeTransferId.matches(transferId)

    internal fun isSupportedEncodedChunk(encodedData: String): Boolean =
        encodedData.isNotEmpty() && encodedData.length <= MAX_ENCODED_CHUNK_CHARS

    internal fun canRetainChunk(currentBytes: Int, chunkBytes: Int): Boolean =
        currentBytes >= 0 && chunkBytes in 1..MAX_CHUNK_BYTES &&
            currentBytes <= MAX_ENCRYPTED_PHOTO_BYTES - chunkBytes

    internal fun decodeStartCrypto(
        encryptedKey: String,
        photoIv: String,
        decodeBase64: (String) -> ByteArray
    ): PhotoStartCrypto? {
        if (encryptedKey.length !in 1..1024 || photoIv.length !in 1..64) return null
        val parts = encryptedKey.split(':')
        if (parts.size != 3 || parts.any { it.isEmpty() }) return null
        return runCatching {
            val ephemeralPublicKey = decodeBase64(parts[0])
            val wrappingIv = decodeBase64(parts[1])
            val wrappedAesKey = decodeBase64(parts[2])
            val decodedPhotoIv = decodeBase64(photoIv)
            require(ephemeralPublicKey.size in 64..256)
            require(wrappingIv.size == 12)
            require(wrappedAesKey.size == 48)
            require(decodedPhotoIv.size == 12)
            PhotoStartCrypto(ephemeralPublicKey, wrappingIv, wrappedAesKey, decodedPhotoIv)
        }.getOrNull()
    }

    internal fun isAckFor(packet: String, transferId: String): Boolean =
        packet == "PHO_ACK|$transferId"

    internal fun isNackFor(packet: String, transferId: String): Boolean =
        packet.split("|", limit = 3).let { parts ->
            parts.size == 3 && parts[0] == "PHO_NACK" && parts[1] == transferId &&
                isSafeTransferId(parts[1]) && parts[2].isNotBlank()
        }

    internal fun formatStart(
        transferId: String,
        totalChunks: Int,
        encryptedKey: String,
        iv: String
    ): String {
        require(isSafeTransferId(transferId))
        return "PHO_START|$transferId|$totalChunks|$encryptedKey|$iv"
    }

    internal fun formatChunk(transferId: String, index: Int, encodedData: String): String {
        require(isSafeTransferId(transferId))
        return "PHO_CHUNK|$transferId|$index|$encodedData"
    }

    internal fun formatEnd(transferId: String): String {
        require(isSafeTransferId(transferId))
        return "PHO_END|$transferId"
    }

    internal fun formatAbort(transferId: String): String {
        require(isSafeTransferId(transferId))
        return "PHO_ABORT|$transferId"
    }

    internal fun formatAck(transferId: String): String {
        require(isSafeTransferId(transferId))
        return "PHO_ACK|$transferId"
    }

    internal fun formatNack(transferId: String, reason: String): String {
        require(isSafeTransferId(transferId) && reason.isNotBlank() && '|' !in reason)
        return "PHO_NACK|$transferId|$reason"
    }
}
