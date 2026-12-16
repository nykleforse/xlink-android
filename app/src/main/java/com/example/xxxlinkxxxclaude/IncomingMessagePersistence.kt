package com.example.p2pcodec2

internal data class IncomingMessagePersistenceRequest(
    val chatId: String,
    val author: String,
    val text: String,
    val messageId: String,
    val replyToMessageId: String?
)

internal fun interface IncomingMessagePersistence {
    fun persist(request: IncomingMessagePersistenceRequest): Boolean
}
