package com.example.p2pcodec2

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class GroupMembershipConfirmationPolicyTest {
    @Test
    fun unconfirmedDenialAlwaysPreservesLocalGroup() {
        assertFalse(GroupMembershipConfirmationPolicy.shouldRemove(false, false, false))
        assertFalse(GroupMembershipConfirmationPolicy.shouldRemove(false, null, null))
    }

    @Test
    fun confirmedMissingOrNonmembershipRemovesLocalGroup() {
        assertTrue(GroupMembershipConfirmationPolicy.shouldRemove(true, false, false))
        assertTrue(GroupMembershipConfirmationPolicy.shouldRemove(true, true, false))
    }

    @Test
    fun confirmedMembershipOrMalformedResponsePreservesLocalGroup() {
        assertFalse(GroupMembershipConfirmationPolicy.shouldRemove(true, true, true))
        assertFalse(GroupMembershipConfirmationPolicy.shouldRemove(true, true, null))
    }

    @Test
    fun groupCreationPersistsOnlyAfterServerConfirmation() {
        assertFalse(GroupCreationPersistencePolicy.shouldPersist(false))
        assertTrue(GroupCreationPersistencePolicy.shouldPersist(true))
    }
}
