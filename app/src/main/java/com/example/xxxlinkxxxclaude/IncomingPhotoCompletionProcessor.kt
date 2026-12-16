package com.example.p2pcodec2

internal data class IncomingPhotoCompletionRequest(
    val transferId: String,
    val chatId: String,
    val finalPath: String
)

internal fun interface IncomingPhotoPersistedLookup {
    fun contains(chatId: String, transferId: String): Boolean
}

internal fun interface IncomingPhotoHistoryPersistence {
    fun persist(request: IncomingPhotoCompletionRequest): Boolean
}

internal fun interface IncomingPhotoPacketSender {
    /**
     * Throwing transports produce ACK_SEND_FAILED. MainActivity's production
     * sendPhotoControlPacket is deliberately best-effort and swallows channel failures,
     * preserving the existing wire-send semantics.
     */
    fun send(packet: String)
}

internal enum class IncomingPhotoCompletionResult {
    FILE_STORE_FAILED,
    LOOKUP_FAILED,
    HISTORY_PERSISTENCE_FAILED,
    ACK_SEND_FAILED,
    ACKNOWLEDGED_DUPLICATE,
    ACKNOWLEDGED_NEW
}

internal class IncomingPhotoCompletionProcessor(
    private val persistedLookup: IncomingPhotoPersistedLookup,
    private val historyPersistence: IncomingPhotoHistoryPersistence,
    private val packetSender: IncomingPhotoPacketSender,
    private val onPersisted: (IncomingPhotoCompletionRequest) -> Unit = {},
    private val operationAllowed: () -> Boolean = { true }
) {
    fun process(request: IncomingPhotoCompletionRequest): IncomingPhotoCompletionResult {
        if (!operationAllowed()) return IncomingPhotoCompletionResult.ACK_SEND_FAILED
        val alreadyPersisted = try {
            persistedLookup.contains(request.chatId, request.transferId)
        } catch (_: Exception) {
            sendSaveFailedNack(request.transferId)
            return IncomingPhotoCompletionResult.LOOKUP_FAILED
        }

        if (alreadyPersisted) {
            if (!operationAllowed()) return IncomingPhotoCompletionResult.ACK_SEND_FAILED
            return if (sendAck(request.transferId)) {
                IncomingPhotoCompletionResult.ACKNOWLEDGED_DUPLICATE
            } else {
                IncomingPhotoCompletionResult.ACK_SEND_FAILED
            }
        }

        if (!operationAllowed()) return IncomingPhotoCompletionResult.ACK_SEND_FAILED
        val persisted = try {
            historyPersistence.persist(request)
        } catch (_: Exception) {
            false
        }
        if (!persisted) {
            sendSaveFailedNack(request.transferId)
            return IncomingPhotoCompletionResult.HISTORY_PERSISTENCE_FAILED
        }

        if (!operationAllowed() || !sendAck(request.transferId)) {
            return IncomingPhotoCompletionResult.ACK_SEND_FAILED
        }
        if (!operationAllowed()) return IncomingPhotoCompletionResult.ACK_SEND_FAILED
        onPersisted(request)
        return IncomingPhotoCompletionResult.ACKNOWLEDGED_NEW
    }

    fun fileStoreFailed(transferId: String): IncomingPhotoCompletionResult {
        if (!operationAllowed()) return IncomingPhotoCompletionResult.FILE_STORE_FAILED
        sendSaveFailedNack(transferId)
        return IncomingPhotoCompletionResult.FILE_STORE_FAILED
    }

    private fun sendAck(transferId: String): Boolean {
        if (!operationAllowed()) return false
        return try {
            packetSender.send(PhotoPacketCodec.formatAck(transferId))
            true
        } catch (_: Exception) {
            false
        }
    }

    private fun sendSaveFailedNack(transferId: String) {
        if (!operationAllowed()) return
        runCatching {
            packetSender.send(PhotoPacketCodec.formatNack(transferId, "save_failed"))
        }
    }
}
