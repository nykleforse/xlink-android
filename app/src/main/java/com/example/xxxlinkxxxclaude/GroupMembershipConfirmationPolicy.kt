package com.example.p2pcodec2

internal object GroupMembershipConfirmationPolicy {
    internal fun shouldRemove(
        confirmationSucceeded: Boolean,
        exists: Boolean?,
        member: Boolean?
    ): Boolean = confirmationSucceeded && (exists == false || member == false)
}

internal object GroupCreationPersistencePolicy {
    internal fun shouldPersist(serverConfirmed: Boolean): Boolean = serverConfirmed
}
