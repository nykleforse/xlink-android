package com.example.p2pcodec2

/** Holds the latest notification destination until its UI and network actions can run. */
internal class PendingNotificationNavigation {
    data class Snapshot(val chatId: String?, val messageId: String?)

    private var chatId: String? = null
    private var messageId: String? = null

    fun offer(chatId: String?, messageId: String?) {
        val chat = chatId?.takeIf(String::isNotBlank)
        val message = messageId?.takeIf(String::isNotBlank)
        if (chat == null && message == null) return
        this.chatId = chat
        this.messageId = message
    }

    fun takeChat(coreStarted: Boolean, locallySignedIn: Boolean, unlocked: Boolean): String? {
        if (!canNavigate(coreStarted, locallySignedIn, unlocked)) return null
        return chatId.also { chatId = null }
    }

    fun takeMessage(
        identityActive: Boolean,
        coreStarted: Boolean,
        locallySignedIn: Boolean,
        unlocked: Boolean,
    ): String? {
        if (!identityActive || !canNavigate(coreStarted, locallySignedIn, unlocked)) return null
        return messageId.also { messageId = null }
    }

    fun clear() = restore(Snapshot(null, null))

    fun snapshot() = Snapshot(chatId, messageId)

    fun restore(snapshot: Snapshot) {
        chatId = snapshot.chatId
        messageId = snapshot.messageId
    }

    private fun canNavigate(coreStarted: Boolean, locallySignedIn: Boolean, unlocked: Boolean) =
        coreStarted && locallySignedIn && unlocked
}
