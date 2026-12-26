package com.example.p2pcodec2

import org.junit.Assert.*
import org.junit.Test

class PendingNotificationNavigationTest {
    @Test fun coldNotificationWaitsForStartupSignInAndUnlock() {
        val pending = PendingNotificationNavigation()
        pending.offer("chat", "message")

        assertNull(pending.takeChat(coreStarted = false, locallySignedIn = true, unlocked = true))
        assertNull(pending.takeChat(coreStarted = true, locallySignedIn = false, unlocked = true))
        assertNull(pending.takeChat(coreStarted = true, locallySignedIn = true, unlocked = false))
        assertNull(pending.takeMessage(true, true, true, false))
        assertEquals("chat", pending.takeChat(true, true, true))
        assertEquals("message", pending.takeMessage(true, true, true, true))
    }

    @Test fun warmNotificationNavigatesAndFetchesOnceAcrossRepeatedStartEvents() {
        val pending = PendingNotificationNavigation()
        pending.offer("chat", "message")
        pending.offer("chat", "message")
        assertEquals("chat", pending.takeChat(true, true, true))
        assertEquals("message", pending.takeMessage(true, true, true, true))
        assertNull(pending.takeChat(true, true, true))
        assertNull(pending.takeMessage(true, true, true, true))
    }

    @Test fun recreationRetainsUnfetchedMessageUntilIdentityRecovers() {
        val previous = PendingNotificationNavigation()
        previous.offer("chat", "message")
        assertEquals("chat", previous.takeChat(true, true, true))
        assertNull(previous.takeMessage(false, true, true, true))

        val restored = PendingNotificationNavigation()
        restored.restore(previous.snapshot())
        assertNull(restored.takeMessage(false, true, true, true))
        assertNull(restored.takeChat(true, true, true))
        assertEquals("message", restored.takeMessage(true, true, true, true))
        assertNull(restored.takeMessage(true, true, true, true))
    }

    @Test fun newerNotificationReplacesTheWholeOlderPendingDestination() {
        val pending = PendingNotificationNavigation()
        pending.offer("one", "old-message")
        pending.offer("two", null)
        pending.offer(" ", "\n")
        assertEquals("two", pending.takeChat(true, true, true))
        assertNull(pending.takeMessage(true, true, true, true))
    }

    @Test fun clearingOnLogoutPreventsOldNavigationOrFetchAfterAnotherLogin() {
        val pending = PendingNotificationNavigation()
        pending.offer("chat", "message")
        assertNull(pending.takeChat(true, false, true))
        assertNull(pending.takeMessage(true, true, false, true))
        pending.clear()
        assertNull(pending.takeChat(true, true, true))
        assertNull(pending.takeMessage(true, true, true, true))
    }
}
