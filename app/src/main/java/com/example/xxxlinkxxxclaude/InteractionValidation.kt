package com.example.p2pcodec2

/** Input boundaries shared by UI entry points and their existing server contracts. */
internal object InteractionValidation {
    // Firestore allows 16,384 Base64 characters; AES-GCM appends a 16-byte tag.
    const val MAX_MESSAGE_UTF8_BYTES = 12272
    private val contactId = Regex("[A-Z0-9]{4,32}")
    private val groupId = Regex("g:[A-Z0-9-]{4,64}")

    fun isMessageWithinLimit(text: String): Boolean =
        text.toByteArray(Charsets.UTF_8).size <= MAX_MESSAGE_UTF8_BYTES

    fun isContactId(id: String): Boolean = contactId.matches(id)

    fun isNewPinValid(pin: String): Boolean = pin.length in 4..8 && pin.all { it in '0'..'9' }

    fun isChatId(id: String): Boolean = isContactId(id) || groupId.matches(id)

    /** Editing metadata must retain members that are absent from the local address book. */
    fun groupCandidates(currentMembers: List<String>, savedContacts: Set<String>, localId: String): List<String> =
        (currentMembers + savedContacts).distinct().filter { it != localId }

    fun isGroupInputValid(name: String, members: List<String>, adminId: String): Boolean =
        name.isNotEmpty() && name.length <= 128 && name == name.trim() &&
            members.size in 1..100 && members.distinct().size == members.size &&
            members.all(::isContactId) && adminId in members
}
