package com.example.p2pcodec2

import org.junit.Assert.*
import org.junit.Test

class ChatReadVisibilityTest {
    @Test fun backgroundAndLockDoNotAdvanceReadEvenIfOldChatViewIsVisible() {
        assertFalse(ChatReadVisibility.canRead(false, true, true, "ABCD", "ABCD"))
        assertFalse(ChatReadVisibility.canRead(true, false, true, "ABCD", "ABCD"))
        assertTrue(ChatReadVisibility.canRead(true, true, true, "ABCD", "ABCD"))
    }

    @Test fun returningToForegroundStillWaitsForUnlockAndActualChatScreen() {
        val states = listOf(false to false, true to false, true to true)
        assertEquals(listOf(false, false, true), states.map { (foreground, unlocked) ->
            ChatReadVisibility.canRead(foreground, unlocked, true, "ABCD", "ABCD")
        })
        assertFalse(ChatReadVisibility.canRead(true, true, false, "ABCD", "ABCD"))
    }

    @Test fun anotherChatOrEmptySelectionIsNeverRead() {
        assertFalse(ChatReadVisibility.canRead(true, true, true, "ABCD", "EFGH"))
        assertFalse(ChatReadVisibility.canRead(true, true, true, "", ""))
    }
}
