package com.example.p2pcodec2

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class IncomingMessagePersistenceTest {
    private val request = IncomingMessagePersistenceRequest(
        chatId = "sender-123",
        author = "Alice",
        text = "hello",
        messageId = "sender-123-1",
        replyToMessageId = null
    )

    @Test
    fun successfulPersistenceCanBeInjectedAndAllowsAcknowledgement() {
        var captured: IncomingMessagePersistenceRequest? = null
        val persistence = IncomingMessagePersistence { candidate ->
            captured = candidate
            true
        }

        val persisted = persistence.persist(request)

        assertEquals(request, captured)
        assertTrue(persisted)
        assertTrue(shouldAcknowledgeCloudMessage(persisted))
    }

    @Test
    fun failedPersistenceCanBeInjectedAndPreventsAcknowledgement() {
        val persistence = IncomingMessagePersistence { false }

        val persisted = persistence.persist(request)

        assertFalse(persisted)
        assertFalse(shouldAcknowledgeCloudMessage(persisted))
    }
}
