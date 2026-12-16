package com.example.p2pcodec2

import java.io.File
import java.io.IOException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class CloudDeliveryRecoveryTest {
    @get:Rule
    val files = TemporaryFolder()

    @Test
    fun retainedInboxRecoversFromFailedFetchWithoutListener() {
        val delivery = retainedDelivery(failFirstFetch = true)

        assertThrows(IOException::class.java) { delivery.sync(now = 0) }
        assertEquals(emptyList<PendingCloudDeliveryReceipt>(), delivery.pending())

        delivery.sync(now = 5_000)

        assertEquals(listOf(receipt), delivery.pending())
    }

    @Test
    fun replayAfterRestartPreservesConfirmedReceiptAndPendingRead() {
        val delivery = retainedDelivery()
        delivery.sync(now = 0)
        delivery.confirmDeliveryAndRequestRead()

        val reopened = DeliveryFixture(files.root)
        reopened.sync(now = 0)
        reopened.retain(freshReceipt.receiptDocumentId)
        reopened.sync(now = 300_000)

        assertEquals(
            listOf(receipt.copy(deliveredConfirmed = true, readRequested = true), freshReceipt),
            reopened.pending()
        )
    }

    @Test
    fun persistedCanonicalDeletionRejectsRetainedFanoutReplayAfterRestart() {
        val delivery = retainedDelivery()
        delivery.sync(now = 0)
        delivery.deleteCanonicalMessage()

        val reopened = DeliveryFixture(files.root)
        reopened.sync(now = 0)

        // The deleted fanout is still retained. A different ID in the same chat must recover.
        assertEquals(listOf(freshReceipt), reopened.pending())
    }

    private fun retainedDelivery(failFirstFetch: Boolean = false): DeliveryFixture {
        File(files.root, "inbox").writeText("${receipt.receiptDocumentId}\n")
        return DeliveryFixture(files.root, failFirstFetch)
    }

    // Disk-backed adapters for the production reconciliation state and outbox. No listener is registered.
    // The tombstone check models the consumer boundary; MainActivity's append and race are device cases.
    private class DeliveryFixture(root: File, private var failFirstFetch: Boolean = false) {
        private val inbox = File(root, "inbox")
        private val deleted = File(root, "deleted")
        private val receiptState = File(root, "receipt-state")
        private val outbox = CloudDeliveryReceiptOutbox(
            read = { receiptState.takeIf(File::isFile)?.readText() },
            store = CloudReceiptStateStore { value ->
                receiptState.writeText(value)
                true
            }
        )
        private val reconciliation = InboxReconciliation<String>(
            overlapMillis = 60_000,
            fullIntervalMillis = 300_000
        )

        fun sync(now: Long) {
            if (!reconciliation.fullPageDue(now)) return
            if (failFirstFetch) {
                failFirstFetch = false
                throw IOException("injected first fetch failure")
            }
            val deletedIds = deleted.takeIf(File::isFile)?.readLines().orEmpty()
            for (documentId in inbox.readLines()) {
                val incoming = receiptFor(documentId)
                if (!cloudMessageDeletionRecorded(documentId, incoming.canonicalMessageId, deletedIds)) {
                    check(outbox.enqueue(incoming))
                }
            }
            reconciliation.fullPageSucceeded(next = null, maximum = null, now = now)
        }

        fun pending() = outbox.pending()

        fun retain(documentId: String) = inbox.appendText("$documentId\n")

        fun confirmDeliveryAndRequestRead() {
            checkNotNull(outbox.markDelivered(receipt.receiptDocumentId))
            checkNotNull(outbox.requestRead(receipt.receiptDocumentId))
        }

        fun deleteCanonicalMessage() {
            deleted.writeText("${receipt.canonicalMessageId}\n")
            check(outbox.removeIfMatches(outbox.pending().single()))
            retain(freshReceipt.receiptDocumentId)
        }
    }

    private companion object {
        val receipt = PendingCloudDeliveryReceipt(
            receiptDocumentId = "original-BOB002",
            canonicalMessageId = "original",
            from = "BOB002",
            to = "ALICE001",
            chatId = "g:friends",
            groupId = "g:friends",
            groupDocId = "friends"
        )

        val freshReceipt = receipt.copy(receiptDocumentId = "fresh-BOB002", canonicalMessageId = "fresh")

        fun receiptFor(documentId: String) = receipt.copy(
            receiptDocumentId = documentId,
            canonicalMessageId = canonicalCloudMessageId(documentId, "BOB002", "g:friends")
        )
    }
}
