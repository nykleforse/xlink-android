package com.example.p2pcodec2

import org.junit.Assert.*
import org.junit.Test

class AndroidDeliveryPolicyTest {
    @Test fun staleReleaseCannotReleaseNewOwner() {
        val gate = CloudWorkGate<String>()
        val first = requireNotNull(gate.acquire("id"))
        assertNull(gate.acquire("id"))
        first()
        val second = requireNotNull(gate.acquire("id"))
        first()
        assertNull(gate.acquire("id"))
        second()
        assertNotNull(gate.acquire("id"))
    }

    @Test fun fullRecoveryAdvancesPagesAndRetainsLateInsertFallback() {
        val progress = InboxReconciliation<String>(60, 300)
        assertTrue(progress.fullPageDue(0))
        progress.fullPageSucceeded("m50", 1000, 0)
        assertEquals("m50", progress.fullCursor)
        assertTrue(progress.fullPageDue(5))
        progress.fullPageSucceeded(null, 1100, 5)
        assertFalse(progress.fullPageDue(10))
        assertEquals(1040L, progress.incrementalFloor(10))
        progress.incrementalSucceeded(1200)
        assertEquals(1140L, progress.incrementalFloor(10))
        assertTrue(progress.fullPageDue(305))
    }

    @Test fun transientIncrementalFailureKeepsFullRecoveryAvailable() {
        val progress = InboxReconciliation<String>(60, 300)
        progress.fullPageSucceeded(null, 1000, 0)
        progress.incrementalFailed(5)
        assertNull(progress.incrementalFloor(6))
        assertTrue(progress.fullPageDue(300))
    }

    @Test fun receiptCursorIncludesBoundaryAndTerminatesPartialPage() {
        assertEquals("m50", nextDeliveryPageCursor(50, 50, "m50"))
        assertNull(nextDeliveryPageCursor(16, 50, "m66"))
        assertNull(nextDeliveryPageCursor<String>(0, 50, null))
    }

    @Test fun groupQueueSurvivesRestartAndConfirmsOnlyMatchingRecipient() {
        val row = PendingGroupFanout("A", "g:friends", "id", "private text", null, setOf("B", "C"))
        val restored = GroupFanoutQueue.decode(GroupFanoutQueue.encode(listOf(row)))
        assertEquals(listOf(row), restored)
        assertEquals(restored, GroupFanoutQueue.confirm(restored, "A", "g:friends", "id", "wrong", "B"))
        val remaining = GroupFanoutQueue.confirm(restored, "A", "g:friends", "id", "id-B", "B")
        assertEquals(setOf("C"), remaining.single().recipients)
        assertEquals(remaining, GroupFanoutQueue.confirm(remaining, "A", "g:friends", "id", "id-B", "B"))
        assertTrue(GroupFanoutQueue.confirm(remaining, "A", "g:friends", "id", "id-C", "C").isEmpty())
    }

    @Test fun structuredHeaderPreservesArbitraryAuthorAndIdThroughLegacySnapshotString() {
        val author = "Работа: Анна|друзья"
        val id = "message: 1|group"
        val line = StructuredChatEntry.authorField(author, id) + ": body | text: test\t1733262000000"
        assertEquals(id, StructuredChatEntry.id(line))
        assertEquals(author to "body | text: test", StructuredChatEntry.authorAndBody(line))
        assertNull(StructuredChatEntry.id("Alice: legacy | text: body\t1733262000000"))
        assertEquals("message 42", StructuredChatEntry.id("Alice|message 42: original"))
        assertNull(StructuredChatEntry.id("Alice: legacy |ALICE001-1760000000000-1: body"))
        assertNull(StructuredChatEntry.id("Работа: Анна|msg-1: body"))
    }
}
