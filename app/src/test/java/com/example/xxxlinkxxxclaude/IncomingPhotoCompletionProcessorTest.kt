package com.example.p2pcodec2

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class IncomingPhotoCompletionProcessorTest {
    @Test
    fun freshSuccessOrdersHistoryAckAndUi() {
        val fixture = Fixture()

        val result = fixture.process()

        assertEquals(IncomingPhotoCompletionResult.ACKNOWLEDGED_NEW, result)
        assertEquals(listOf("lookup", "persist", "send:PHO_ACK|transfer-1", "ui"), fixture.events)
        assertEquals(listOf("PHO_ACK|transfer-1"), fixture.sentPackets)
        assertEquals(1, fixture.appendCount)
    }

    @Test
    fun historyCommitFalseSendsSaveFailedNackWithoutAckOrUi() {
        val fixture = Fixture().apply { persistResult = false }

        val result = fixture.process()

        assertEquals(IncomingPhotoCompletionResult.HISTORY_PERSISTENCE_FAILED, result)
        assertEquals(
            listOf("lookup", "persist", "send:PHO_NACK|transfer-1|save_failed"),
            fixture.events
        )
        assertNoAckOrUi(fixture)
    }

    @Test
    fun historyThrowSendsSaveFailedNackWithoutAckOrUi() {
        val fixture = Fixture().apply { persistThrows = true }

        val result = fixture.process()

        assertEquals(IncomingPhotoCompletionResult.HISTORY_PERSISTENCE_FAILED, result)
        assertEquals(listOf("PHO_NACK|transfer-1|save_failed"), fixture.sentPackets)
        assertNoAckOrUi(fixture)
    }

    @Test
    fun existingDurableHistoryAcksWithoutAppendOrNotification() {
        val fixture = Fixture().apply { durableHistoryPresent = true }

        val result = fixture.process()

        assertEquals(IncomingPhotoCompletionResult.ACKNOWLEDGED_DUPLICATE, result)
        assertEquals(listOf("lookup", "send:PHO_ACK|transfer-1"), fixture.events)
        assertEquals(0, fixture.appendCount)
        assertFalse(fixture.uiNotified)
    }

    @Test
    fun ackThrowAfterCommittedHistoryRetriesWithoutSecondAppend() {
        val fixture = Fixture().apply { ackThrows = true }

        val first = fixture.process()
        fixture.ackThrows = false
        val second = fixture.process()

        assertEquals(IncomingPhotoCompletionResult.ACK_SEND_FAILED, first)
        assertEquals(IncomingPhotoCompletionResult.ACKNOWLEDGED_DUPLICATE, second)
        assertTrue(fixture.durableHistoryPresent)
        assertEquals(1, fixture.appendCount)
        assertEquals(listOf("PHO_ACK|transfer-1"), fixture.sentPackets)
        assertFalse(fixture.uiNotified)
    }

    @Test
    fun retryAfterHistoryFailureCanPersistAndAck() {
        val fixture = Fixture().apply { persistResult = false }

        val first = fixture.process()
        fixture.persistResult = true
        val second = fixture.process()

        assertEquals(IncomingPhotoCompletionResult.HISTORY_PERSISTENCE_FAILED, first)
        assertEquals(IncomingPhotoCompletionResult.ACKNOWLEDGED_NEW, second)
        assertEquals(2, fixture.appendCount)
        assertEquals(
            listOf("PHO_NACK|transfer-1|save_failed", "PHO_ACK|transfer-1"),
            fixture.sentPackets
        )
        assertTrue(fixture.uiNotified)
    }

    @Test
    fun lookupThrowSendsSaveFailedNackWithoutAppend() {
        val fixture = Fixture().apply { lookupThrows = true }

        val result = fixture.process()

        assertEquals(IncomingPhotoCompletionResult.LOOKUP_FAILED, result)
        assertEquals(listOf("PHO_NACK|transfer-1|save_failed"), fixture.sentPackets)
        assertEquals(0, fixture.appendCount)
        assertNoAckOrUi(fixture)
    }

    @Test
    fun fileStoreFailureUsesExactSaveFailedNackBytes() {
        val fixture = Fixture()

        val result = fixture.processor.fileStoreFailed("transfer-1")

        assertEquals(IncomingPhotoCompletionResult.FILE_STORE_FAILED, result)
        assertEquals(listOf("PHO_NACK|transfer-1|save_failed"), fixture.sentPackets)
        assertEquals(listOf("send:PHO_NACK|transfer-1|save_failed"), fixture.events)
        assertEquals(0, fixture.appendCount)
        assertNoAckOrUi(fixture)
    }

    @Test
    fun oldGenerationAfterReactivationCannotPersistAckNackOrNotify() {
        val lifecycle = IdentityNetworkLifecycle()
        lifecycle.update(true)
        val oldLease = requireNotNull(lifecycle.capture())
        lifecycle.update(false)
        lifecycle.update(true)
        val fixture = Fixture(operationAllowed = { lifecycle.isValid(oldLease) })

        val result = fixture.process()
        val fileFailure = fixture.processor.fileStoreFailed("transfer-1")

        assertEquals(IncomingPhotoCompletionResult.ACK_SEND_FAILED, result)
        assertEquals(IncomingPhotoCompletionResult.FILE_STORE_FAILED, fileFailure)
        assertTrue(fixture.events.isEmpty())
        assertEquals(0, fixture.appendCount)
        assertTrue(fixture.sentPackets.isEmpty())
        assertNoAckOrUi(fixture)
    }

    private fun assertNoAckOrUi(fixture: Fixture) {
        assertFalse(fixture.sentPackets.any { it.startsWith("PHO_ACK|") })
        assertFalse(fixture.uiNotified)
    }

    private class Fixture(
        operationAllowed: () -> Boolean = { true }
    ) {
        val events = mutableListOf<String>()
        val sentPackets = mutableListOf<String>()
        var durableHistoryPresent = false
        var lookupThrows = false
        var persistResult = true
        var persistThrows = false
        var ackThrows = false
        var appendCount = 0
        var uiNotified = false

        val processor = IncomingPhotoCompletionProcessor(
            persistedLookup = IncomingPhotoPersistedLookup { _, _ ->
                events += "lookup"
                if (lookupThrows) error("lookup failed")
                durableHistoryPresent
            },
            historyPersistence = IncomingPhotoHistoryPersistence {
                events += "persist"
                appendCount += 1
                if (persistThrows) error("commit failed")
                if (persistResult) durableHistoryPresent = true
                persistResult
            },
            packetSender = IncomingPhotoPacketSender { packet ->
                events += "send:$packet"
                if (ackThrows && packet.startsWith("PHO_ACK|")) error("channel closed")
                sentPackets += packet
            },
            onPersisted = {
                events += "ui"
                uiNotified = true
            },
            operationAllowed = operationAllowed
        )

        fun process(): IncomingPhotoCompletionResult = processor.process(
            IncomingPhotoCompletionRequest(
                transferId = "transfer-1",
                chatId = "ALICE001",
                finalPath = "/photos/ALICE001/transfer-1.jpg"
            )
        )
    }
}
