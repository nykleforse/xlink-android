package com.example.p2pcodec2

/** Main-thread ownership of the one send awaiting completion. */
internal class MessageComposerState {
    private var generation = 0L
    private var pending: Long? = null

    val isSending: Boolean get() = pending != null

    fun canSend(identityReady: Boolean, hasText: Boolean): Boolean =
        identityReady && hasText && !isSending

    fun beginSend(): Long? {
        if (isSending) return null
        return (++generation).also { pending = it }
    }

    fun finishSend(request: Long?): Boolean {
        if (request == null || pending != request) return false
        pending = null
        return true
    }

    fun reset() {
        pending = null
    }
}

internal fun shouldClearSentDraft(
    sentChat: String,
    currentChat: String,
    sentDraft: String,
    currentDraft: String,
    sentReply: String?,
    currentReply: String?
): Boolean = sentChat == currentChat && sentDraft == currentDraft && sentReply == currentReply

internal data class ChatDraft(val text: String = "", val replyTo: String? = null)

/** Holds drafts for chats that are not currently being edited. */
internal class ChatDraftStore {
    private val drafts = mutableMapOf<String, ChatDraft>()

    fun switchChat(previousChat: String?, previousDraft: ChatDraft, nextChat: String): ChatDraft {
        if (previousChat == nextChat) return previousDraft
        if (previousChat != null && previousDraft != ChatDraft()) drafts[previousChat] = previousDraft
        return drafts.remove(nextChat) ?: ChatDraft()
    }

    fun clearIfUnchanged(chat: String, sentDraft: ChatDraft) {
        if (drafts[chat] == sentDraft) drafts.remove(chat)
    }
}
