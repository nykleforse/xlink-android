package com.example.p2pcodec2

import java.util.concurrent.CyclicBarrier
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit.SECONDS
import org.junit.Test

import org.junit.Assert.*

class MessagingPolicyTest {
    @Test
    fun retainedMessage_isSkippedOnlyAfterLocalPersistence() {
        assertTrue(shouldProcessRetainedMessage(isPersistedLocally = false))
        assertFalse(shouldProcessRetainedMessage(isPersistedLocally = true))
    }

    @Test
    fun notificationRouting_prefersGroupAndFallsBackToSender() {
        assertEquals("g:GROUP", notificationChatId("sender-123", "g:GROUP"))
        assertEquals("sender-123", notificationChatId("sender-123", null))
        assertEquals("sender-123", notificationChatId("sender-123", ""))
    }

    @Test
    fun repeatedPushForTheSameMessageId_isNotDisplayedTwice() {
        assertTrue(shouldDisplayMessageNotification("message-1", emptySet()))
        assertFalse(shouldDisplayMessageNotification("message-1", setOf("message-1")))
        assertFalse(shouldDisplayMessageNotification("", emptySet()))
    }

    @Test
    fun groupFanout_usesCanonicalMessageId() {
        assertEquals(
            "sender-123-1",
            canonicalCloudMessageId("sender-123-1-ABCD1234", "ABCD1234", "g:GROUP")
        )
        assertEquals(
            "sender-123-1",
            canonicalCloudMessageId("sender-123-1", "ABCD1234", null)
        )
    }

    @Test
    fun groupReceipt_updatesCanonicalBubbleNotFanoutDocumentId() {
        assertEquals(
            "sender-123-1",
            receiptStatusMessageId("sender-123-1-ABCD1234", "sender-123-1")
        )
        assertEquals("g:GROUP", notificationChatId("ABCD1234", "g:GROUP"))
    }

    @Test
    fun inFlightDedup_allowsRetryAfterProcessingFinishes() {
        val deduplicator = InFlightMessageDeduplicator()

        assertTrue(deduplicator.tryStart("message-1"))
        assertFalse(deduplicator.tryStart("message-1"))
        deduplicator.finish("message-1")
        assertTrue(deduplicator.tryStart("message-1"))
    }

    @Test
    fun inFlightDedup_allowsOnlyOneConcurrentStartForTheSameId() {
        val deduplicator = InFlightMessageDeduplicator()
        val start = CyclicBarrier(2)
        val executor = Executors.newFixedThreadPool(2)

        try {
            val attempts = List(2) {
                executor.submit<Boolean> {
                    start.await(5, SECONDS)
                    deduplicator.tryStart("message-1")
                }
            }
            assertEquals(1, attempts.count { it.get(5, SECONDS) })
        } finally {
            executor.shutdownNow()
        }
    }

    @Test
    fun acknowledgement_requiresConfirmedLocalPersistence() {
        assertFalse(shouldAcknowledgeCloudMessage(localPersistenceSucceeded = false))
        assertTrue(shouldAcknowledgeCloudMessage(localPersistenceSucceeded = true))
    }

    @Test
    fun deletedCloudMessage_isIgnoredForDocumentAndCanonicalIds() {
        val deleted = setOf("message-1", "canonical-2")

        assertTrue(cloudMessageDeletionRecorded("message-1", "other", deleted))
        assertTrue(cloudMessageDeletionRecorded("other", "canonical-2", deleted))
        assertFalse(cloudMessageDeletionRecorded("other", "canonical-3", deleted))
    }

    @Test
    fun deletedCloudMessageTombstones_expireByAgeWithoutDroppingRecentBulkDeletes() {
        val tombstones = recordCloudMessageDeletionTombstones(
            existing = mapOf("old" to 1_000L, "recent" to 9_500L),
            additions = (1..501).map { "message-$it" },
            nowMillis = 10_000L,
            retentionMillis = 8_000L
        )

        assertFalse(tombstones.containsKey("old"))
        assertTrue(tombstones.containsKey("recent"))
        assertEquals(501, tombstones.keys.count { it.startsWith("message-") })
    }
}
