package com.example.p2pcodec2

import org.junit.Assert.*
import org.junit.Test

class MessageComposerStateTest {
    @Test fun draftsAndRepliesStayWithTheirChats() {
        val drafts = ChatDraftStore()
        val alice = ChatDraft("draft for Alice", "message-a")
        val bob = ChatDraft("draft for Bob", "message-b")
        assertEquals(ChatDraft(), drafts.switchChat("alice", alice, "bob"))
        assertEquals(alice, drafts.switchChat("bob", bob, "alice"))
        assertEquals(bob, drafts.switchChat("alice", alice, "bob"))
    }

    @Test fun completionOnlyClearsTheUnchangedParkedDraft() {
        val drafts = ChatDraftStore()
        val alice = ChatDraft("send this", "message-a")
        val edited = alice.copy(text = "keep this")
        drafts.switchChat("alice", edited, "bob")
        drafts.clearIfUnchanged("alice", alice)
        assertEquals(edited, drafts.switchChat("bob", ChatDraft(), "alice"))
        drafts.switchChat("alice", alice, "bob")
        drafts.clearIfUnchanged("alice", alice)
        assertEquals(ChatDraft(), drafts.switchChat("bob", ChatDraft(), "alice"))
    }

    @Test fun repeatedClickCannotStartSecondRequest() {
        val state = MessageComposerState()
        val request = state.beginSend()
        assertNotNull(request)
        assertNull(state.beginSend())
        assertFalse(state.finishSend(null))
        assertTrue(state.finishSend(request))
        assertFalse(state.finishSend(request))
        assertNotNull(state.beginSend())
    }

    @Test fun identityRetryRestoresSendWithoutLosingDraft() {
        val state = MessageComposerState()
        assertFalse(state.canSend(identityReady = false, hasText = true))
        assertTrue(state.canSend(identityReady = true, hasText = true))
        assertFalse(state.canSend(identityReady = true, hasText = false))
    }

    @Test fun failureReleasesBusyStateForRetry() {
        val state = MessageComposerState()
        val request = state.beginSend()
        assertFalse(state.canSend(true, true))
        assertTrue(state.finishSend(request))
        assertTrue(state.canSend(true, true))
    }

    @Test fun oldIdentityCallbackCannotUnlockNewRequest() {
        val state = MessageComposerState()
        val old = state.beginSend()
        state.reset()
        val current = state.beginSend()
        assertFalse(state.finishSend(old))
        assertFalse(state.canSend(true, true))
        assertTrue(state.finishSend(current))
        assertTrue(state.canSend(true, true))
    }

    @Test fun completedSendCannotClearAnotherChatOrEditedDraft() {
        assertTrue(shouldClearSentDraft("alice", "alice", "hello", "hello", "reply", "reply"))
        assertFalse(shouldClearSentDraft("alice", "bob", "hello", "hello", null, null))
        assertFalse(shouldClearSentDraft("alice", "alice", "hello", "new draft", null, null))
        assertFalse(shouldClearSentDraft("alice", "alice", "hello", "hello", "reply", null))
    }
}
