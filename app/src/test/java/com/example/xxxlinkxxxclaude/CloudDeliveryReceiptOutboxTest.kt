package com.example.p2pcodec2

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CloudDeliveryReceiptOutboxTest {
    private var persisted: String? = null
    private var writesSucceed = true
    private val outbox = CloudDeliveryReceiptOutbox(
        read = { persisted },
        store = CloudReceiptStateStore { value ->
            if (writesSucceed) persisted = value
            writesSucceed
        }
    )
    private val receipt = PendingCloudDeliveryReceipt(
        receiptDocumentId = "message-1-BOB002",
        canonicalMessageId = "message-1",
        from = "BOB002",
        to = "ALICE001",
        chatId = "g:friends",
        groupId = "g:friends",
        groupDocId = "friends",
        readRequested = true
    )

    @Test
    fun pendingReceipt_survivesOutboxRecreation() {
        assertTrue(outbox.enqueue(receipt))

        val reopened = CloudDeliveryReceiptOutbox({ persisted }, CloudReceiptStateStore { true })
        assertEquals(listOf(receipt), reopened.pending())
    }

    @Test
    fun failedDurableWrite_doesNotPretendReceiptWasQueued() {
        writesSucceed = false

        assertFalse(outbox.enqueue(receipt))
        assertTrue(outbox.pending().isEmpty())
    }

    @Test
    fun duplicateEnqueue_isIdempotentAndSuccessfulRemovalClearsEntry() {
        assertTrue(outbox.enqueue(receipt.copy(readRequested = false)))
        assertTrue(outbox.enqueue(receipt))
        assertEquals(1, outbox.pending().size)
        assertTrue(outbox.pending().single().readRequested)

        assertTrue(outbox.removeIfMatches(outbox.pending().single()))
        assertTrue(outbox.pending().isEmpty())
    }

    @Test
    fun readUpgrade_survivesRestartWhenFirestoreUpdateFails() {
        assertTrue(outbox.enqueue(receipt.copy(readRequested = false, deliveredConfirmed = true)))
        val upgraded = outbox.requestRead(receipt.receiptDocumentId)
        assertEquals(true, upgraded?.readRequested)

        // No removal models a failed async Firestore READ update.
        val reopened = CloudDeliveryReceiptOutbox({ persisted }, CloudReceiptStateStore { true })
        assertEquals(true, reopened.pending().single().readRequested)
        assertEquals(true, reopened.pending().single().deliveredConfirmed)
    }

    @Test
    fun staleDeliveredCallback_cannotRemoveConcurrentReadUpgrade() {
        assertTrue(outbox.enqueue(receipt.copy(readRequested = false)))
        val staleSnapshot = outbox.pending().single()
        assertEquals(true, outbox.requestRead(receipt.receiptDocumentId)?.readRequested)

        assertFalse(outbox.removeIfMatches(staleSnapshot))
        assertTrue(outbox.pending().single().readRequested)
    }

    @Test
    fun malformedPersistedState_isIgnoredWithoutLosingValidEntries() {
        assertTrue(outbox.enqueue(receipt))
        persisted = "broken\n$persisted"

        assertEquals(listOf(receipt), outbox.pending())
    }
}
