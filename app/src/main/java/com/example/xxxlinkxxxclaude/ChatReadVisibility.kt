package com.example.p2pcodec2

/** A selected chat behind the PIN overlay or a stopped Activity has not been read. */
internal object ChatReadVisibility {
    fun canRead(
        foreground: Boolean,
        unlocked: Boolean,
        chatScreenVisible: Boolean,
        currentChat: String,
        messageChat: String
    ): Boolean = foreground && unlocked && chatScreenVisible &&
        messageChat.isNotBlank() && currentChat == messageChat
}
