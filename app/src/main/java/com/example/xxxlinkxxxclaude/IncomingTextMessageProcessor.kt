package com.example.p2pcodec2

internal fun interface IncomingTextPayloadDecoder {
    fun decode(encodedPayload: String): String
}

internal fun interface IncomingTextPersistedLookup {
    fun contains(chatId: String, messageId: String): Boolean
}

internal fun interface IncomingTextReplayGate {
    fun accepts(messageId: String): Boolean
}

internal fun interface IncomingTextPostCommitMarker {
    fun mark(messageId: String): Boolean
}

internal fun interface IncomingTextPacketSender {
    fun send(packet: String)
}

internal fun commitIncomingTextMarkerSynchronized(
    monitor: Any,
    messageId: String,
    currentSeen: () -> Collection<String>,
    commit: (Set<String>) -> Boolean,
    replaceSeen: (Set<String>) -> Unit
): Boolean = synchronized(monitor) {
    val updatedSeen = currentSeen()
        .filterNot { it == messageId }
        .takeLast(499)
        .toCollection(LinkedHashSet())
        .apply { add(messageId) }
    if (!commit(updatedSeen)) return@synchronized false
    replaceSeen(updatedSeen)
    true
}

internal enum class IncomingTextProcessingResult {
    IGNORED,
    LOOKUP_FAILED,
    REPLAY_REJECTED,
    PERSISTENCE_FAILED,
    POST_COMMIT_FAILED,
    ACKNOWLEDGED_DUPLICATE,
    ACKNOWLEDGED_NEW
}

internal class IncomingTextMessageProcessor(
    private val decoder: IncomingTextPayloadDecoder,
    private val persistedLookup: IncomingTextPersistedLookup,
    private val persistence: IncomingMessagePersistence,
    private val replayGate: IncomingTextReplayGate,
    private val postCommitMarker: IncomingTextPostCommitMarker,
    private val packetSender: IncomingTextPacketSender,
    private val onPersisted: (IncomingMessagePersistenceRequest) -> Unit = {},
    private val operationAllowed: () -> Boolean = { true }
) {
    fun process(packet: String, chatId: String, author: String): IncomingTextProcessingResult {
        if (!operationAllowed()) return IncomingTextProcessingResult.IGNORED
        val textPacket = MessagePacketCodec.parse(packet) as? MessagePacket.Text
            ?: return IncomingTextProcessingResult.IGNORED
        if (textPacket.id.isBlank()) return IncomingTextProcessingResult.IGNORED
        val text = try {
            decoder.decode(textPacket.encodedPayload)
        } catch (_: Exception) {
            return IncomingTextProcessingResult.IGNORED
        }
        if (text.isBlank()) return IncomingTextProcessingResult.IGNORED

        val request = IncomingMessagePersistenceRequest(
            chatId = chatId,
            author = author,
            text = text,
            messageId = textPacket.id,
            replyToMessageId = null
        )
        val alreadyPersisted = try {
            persistedLookup.contains(chatId, textPacket.id)
        } catch (_: Exception) {
            return IncomingTextProcessingResult.LOOKUP_FAILED
        }
        if (alreadyPersisted) {
            if (!operationAllowed()) return IncomingTextProcessingResult.IGNORED
            if (!markPostCommit(textPacket.id)) {
                return IncomingTextProcessingResult.POST_COMMIT_FAILED
            }
            if (!operationAllowed()) return IncomingTextProcessingResult.IGNORED
            packetSender.send(MessagePacketCodec.formatAck(textPacket.id))
            return IncomingTextProcessingResult.ACKNOWLEDGED_DUPLICATE
        }

        val replayAccepted = try {
            replayGate.accepts(textPacket.id)
        } catch (_: Exception) {
            false
        }
        if (!replayAccepted) return IncomingTextProcessingResult.REPLAY_REJECTED

        if (!operationAllowed()) return IncomingTextProcessingResult.IGNORED
        val persisted = try {
            persistence.persist(request)
        } catch (_: Exception) {
            false
        }
        if (!persisted) return IncomingTextProcessingResult.PERSISTENCE_FAILED

        if (!operationAllowed()) return IncomingTextProcessingResult.IGNORED
        if (!markPostCommit(textPacket.id)) return IncomingTextProcessingResult.POST_COMMIT_FAILED

        if (!operationAllowed()) return IncomingTextProcessingResult.IGNORED
        packetSender.send(MessagePacketCodec.formatAck(textPacket.id))
        if (!operationAllowed()) return IncomingTextProcessingResult.IGNORED
        onPersisted(request)
        return IncomingTextProcessingResult.ACKNOWLEDGED_NEW
    }

    private fun markPostCommit(messageId: String): Boolean = try {
        postCommitMarker.mark(messageId)
    } catch (_: Exception) {
        false
    }
}
