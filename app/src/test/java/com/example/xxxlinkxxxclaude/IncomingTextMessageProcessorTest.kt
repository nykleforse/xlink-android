package com.example.p2pcodec2

import java.util.Base64
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class IncomingTextMessageProcessorTest {
    private val messageId = "ALICE001-1700000000000-1"

    @Test
    fun successfulMessageOrdersPersistenceMarkersAckAndUi() {
        val fixture = Fixture()

        val result = fixture.process(textPacket("hello"))

        assertEquals(IncomingTextProcessingResult.ACKNOWLEDGED_NEW, result)
        assertEquals(
            listOf("lookup", "replay", "persist", "mark", "send:ACK|$messageId|", "ui"),
            fixture.events
        )
        assertEquals(1, fixture.appendCount)
        assertTrue(fixture.replayAdvanced)
        assertTrue(fixture.seenAdvanced)
        assertEquals("hello", fixture.persistedRequest?.text)
    }

    @Test
    fun commitFalseDoesNotAckOrAdvanceMarkers() {
        val fixture = Fixture().apply { persistResult = false }

        val result = fixture.process(textPacket("hello"))

        assertEquals(IncomingTextProcessingResult.PERSISTENCE_FAILED, result)
        assertEquals(listOf("lookup", "replay", "persist"), fixture.events)
        assertNoAckOrAdvance(fixture)
    }

    @Test
    fun persistenceThrowDoesNotAckOrAdvanceMarkers() {
        val fixture = Fixture().apply { persistThrows = true }

        val result = fixture.process(textPacket("hello"))

        assertEquals(IncomingTextProcessingResult.PERSISTENCE_FAILED, result)
        assertEquals(listOf("lookup", "replay", "persist"), fixture.events)
        assertNoAckOrAdvance(fixture)
    }

    @Test
    fun invalidBase64AndBlankTextHaveNoSideEffects() {
        val invalid = Fixture()
        val blank = Fixture()

        assertEquals(
            IncomingTextProcessingResult.IGNORED,
            invalid.process(MessagePacketCodec.formatText(messageId, "%%%not-base64%%%"))
        )
        assertEquals(IncomingTextProcessingResult.IGNORED, blank.process(textPacket("  \n\t")))

        assertTrue(invalid.events.isEmpty())
        assertTrue(blank.events.isEmpty())
        assertNoAckOrAdvance(invalid)
        assertNoAckOrAdvance(blank)
    }

    @Test
    fun blankMessageIdHasNoSideEffects() {
        val fixture = Fixture()
        val payload = Base64.getEncoder().encodeToString("hello".toByteArray(Charsets.UTF_8))

        val result = fixture.process("TXT||$payload")

        assertEquals(IncomingTextProcessingResult.IGNORED, result)
        assertTrue(fixture.events.isEmpty())
        assertEquals(0, fixture.appendCount)
        assertNoAckOrAdvance(fixture)
    }

    @Test
    fun alreadyPersistedDuplicateCommitsMarkerThenAcksWithoutReplayCheckOrAppend() {
        val fixture = Fixture().apply { durableMessagePresent = true }

        val result = fixture.process(textPacket("hello"))

        assertEquals(IncomingTextProcessingResult.ACKNOWLEDGED_DUPLICATE, result)
        assertEquals(listOf("lookup", "mark", "send:ACK|$messageId|"), fixture.events)
        assertEquals(0, fixture.appendCount)
        assertTrue(fixture.replayAdvanced)
        assertTrue(fixture.seenAdvanced)
    }

    @Test
    fun replayRejectedUnpersistedMessageIsNotAcknowledged() {
        val fixture = Fixture().apply { replayAccepted = false }

        val result = fixture.process(textPacket("hello"))

        assertEquals(IncomingTextProcessingResult.REPLAY_REJECTED, result)
        assertEquals(listOf("lookup", "replay"), fixture.events)
        assertNoAckOrAdvance(fixture)
    }

    @Test
    fun crashAfterCommitRetriesAsPersistedDuplicateWithoutSecondAppend() {
        val fixture = Fixture().apply { markerThrows = true }

        val first = fixture.process(textPacket("hello"))
        fixture.markerThrows = false
        val second = fixture.process(textPacket("hello"))

        assertEquals(IncomingTextProcessingResult.POST_COMMIT_FAILED, first)
        assertEquals(IncomingTextProcessingResult.ACKNOWLEDGED_DUPLICATE, second)
        assertEquals(1, fixture.appendCount)
        assertEquals(listOf("ACK|$messageId|"), fixture.sentPackets)
        assertEquals(
            listOf(
                "lookup", "replay", "persist", "mark",
                "lookup", "mark", "send:ACK|$messageId|"
            ),
            fixture.events
        )
    }

    @Test
    fun freshMarkerFalseLeavesDurableMessageUnackedForRecovery() {
        val fixture = Fixture().apply { markerResult = false }

        val result = fixture.process(textPacket("hello"))

        assertEquals(IncomingTextProcessingResult.POST_COMMIT_FAILED, result)
        assertTrue(fixture.durableMessagePresent)
        assertEquals(1, fixture.appendCount)
        assertTrue(fixture.sentPackets.isEmpty())
        assertFalse(fixture.replayAdvanced)
        assertFalse(fixture.seenAdvanced)
    }

    @Test
    fun persistedDuplicateMarkerFalseDoesNotAckOrAppend() {
        val fixture = Fixture().apply {
            durableMessagePresent = true
            markerResult = false
        }

        val result = fixture.process(textPacket("hello"))

        assertEquals(IncomingTextProcessingResult.POST_COMMIT_FAILED, result)
        assertEquals(listOf("lookup", "mark"), fixture.events)
        assertEquals(0, fixture.appendCount)
        assertTrue(fixture.sentPackets.isEmpty())
    }

    @Test
    fun persistedDuplicateMarkerThrowDoesNotAckOrAppend() {
        val fixture = Fixture().apply {
            durableMessagePresent = true
            markerThrows = true
        }

        val result = fixture.process(textPacket("hello"))

        assertEquals(IncomingTextProcessingResult.POST_COMMIT_FAILED, result)
        assertEquals(listOf("lookup", "mark"), fixture.events)
        assertEquals(0, fixture.appendCount)
        assertTrue(fixture.sentPackets.isEmpty())
    }

    @Test
    fun firstPersistenceFailureThenRetrySuccessRemainsPossible() {
        val fixture = Fixture().apply { persistResult = false }

        val first = fixture.process(textPacket("hello"))
        fixture.persistResult = true
        val second = fixture.process(textPacket("hello"))

        assertEquals(IncomingTextProcessingResult.PERSISTENCE_FAILED, first)
        assertEquals(IncomingTextProcessingResult.ACKNOWLEDGED_NEW, second)
        assertEquals(2, fixture.appendCount)
        assertEquals(listOf("ACK|$messageId|"), fixture.sentPackets)
        assertTrue(fixture.replayAdvanced)
        assertTrue(fixture.seenAdvanced)
    }

    @Test
    fun malformedMessageIdKeepsReplayFallthroughAndExactAckBytes() {
        val fixture = Fixture()

        val result = fixture.process(textPacket("hello", "legacy-id"))

        assertEquals(IncomingTextProcessingResult.ACKNOWLEDGED_NEW, result)
        assertEquals("ACK|legacy-id|", fixture.sentPackets.single())
    }

    @Test
    fun oldGenerationAfterReactivationCannotPersistMarkAckOrNotify() {
        val lifecycle = IdentityNetworkLifecycle()
        lifecycle.update(true)
        val oldLease = requireNotNull(lifecycle.capture())
        lifecycle.update(false)
        lifecycle.update(true)
        val fixture = Fixture(operationAllowed = { lifecycle.isValid(oldLease) })

        val result = fixture.process(textPacket("hello"))

        assertEquals(IncomingTextProcessingResult.IGNORED, result)
        assertTrue(fixture.events.isEmpty())
        assertEquals(0, fixture.appendCount)
        assertNoAckOrAdvance(fixture)
    }

    @Test
    fun synchronizedMarkerSerializesCommitAndPreventsLostSeenUpdates() {
        val monitor = Any()
        val seen = linkedSetOf<String>()
        val firstCommitEntered = CountDownLatch(1)
        val releaseFirstCommit = CountDownLatch(1)
        val secondStarted = CountDownLatch(1)
        val secondCommitEntered = AtomicBoolean(false)
        val executor = Executors.newFixedThreadPool(2)
        try {
            val first = executor.submit<Boolean> {
                commitIncomingTextMarkerSynchronized(
                    monitor,
                    "message-1",
                    currentSeen = { seen.toSet() },
                    commit = {
                        firstCommitEntered.countDown()
                        releaseFirstCommit.await(2, TimeUnit.SECONDS)
                    },
                    replaceSeen = { updated ->
                        seen.clear()
                        seen.addAll(updated)
                    }
                )
            }
            assertTrue(firstCommitEntered.await(2, TimeUnit.SECONDS))
            val second = executor.submit<Boolean> {
                secondStarted.countDown()
                commitIncomingTextMarkerSynchronized(
                    monitor,
                    "message-2",
                    currentSeen = { seen.toSet() },
                    commit = {
                        secondCommitEntered.set(true)
                        true
                    },
                    replaceSeen = { updated ->
                        seen.clear()
                        seen.addAll(updated)
                    }
                )
            }
            assertTrue(secondStarted.await(2, TimeUnit.SECONDS))
            assertFalse(secondCommitEntered.get())

            releaseFirstCommit.countDown()
            assertTrue(first.get(2, TimeUnit.SECONDS))
            assertTrue(second.get(2, TimeUnit.SECONDS))
            assertEquals(setOf("message-1", "message-2"), seen)
        } finally {
            releaseFirstCommit.countDown()
            executor.shutdownNow()
        }
    }

    @Test
    fun synchronizedMarkerEvictsOldestAndRetainsCurrentAtFiveHundredEntryBoundary() {
        val monitor = Any()
        val seen = (1..500).mapTo(linkedSetOf()) { "message-$it" }

        val result = commitIncomingTextMarkerSynchronized(
            monitor,
            "message-501",
            currentSeen = { seen.toSet() },
            commit = { true },
            replaceSeen = { updated ->
                seen.clear()
                seen.addAll(updated)
            }
        )

        assertTrue(result)
        assertEquals(500, seen.size)
        assertFalse("message-1" in seen)
        assertTrue("message-2" in seen)
        assertTrue("message-501" in seen)
        assertEquals((2..501).map { "message-$it" }, seen.toList())
    }

    private fun assertNoAckOrAdvance(fixture: Fixture) {
        assertTrue(fixture.sentPackets.isEmpty())
        assertFalse(fixture.replayAdvanced)
        assertFalse(fixture.seenAdvanced)
    }

    private fun textPacket(text: String, id: String = messageId): String =
        MessagePacketCodec.formatText(
            id,
            Base64.getEncoder().encodeToString(text.toByteArray(Charsets.UTF_8))
        )

    private inner class Fixture(
        operationAllowed: () -> Boolean = { true }
    ) {
        val events = mutableListOf<String>()
        val sentPackets = mutableListOf<String>()
        var durableMessagePresent = false
        var replayAccepted = true
        var persistResult = true
        var persistThrows = false
        var markerResult = true
        var markerThrows = false
        var replayAdvanced = false
        var seenAdvanced = false
        var appendCount = 0
        var persistedRequest: IncomingMessagePersistenceRequest? = null

        private val processor = IncomingTextMessageProcessor(
            decoder = IncomingTextPayloadDecoder { encoded ->
                String(Base64.getDecoder().decode(encoded), Charsets.UTF_8)
            },
            persistedLookup = IncomingTextPersistedLookup { _, _ ->
                events += "lookup"
                durableMessagePresent
            },
            persistence = IncomingMessagePersistence { request ->
                events += "persist"
                appendCount += 1
                persistedRequest = request
                if (persistThrows) error("storage unavailable")
                if (persistResult) durableMessagePresent = true
                persistResult
            },
            replayGate = IncomingTextReplayGate {
                events += "replay"
                replayAccepted
            },
            postCommitMarker = IncomingTextPostCommitMarker {
                events += "mark"
                if (markerThrows) error("crash window")
                if (markerResult) {
                    replayAdvanced = true
                    seenAdvanced = true
                }
                markerResult
            },
            packetSender = IncomingTextPacketSender { packet ->
                events += "send:$packet"
                sentPackets += packet
            },
            onPersisted = { events += "ui" },
            operationAllowed = operationAllowed
        )

        fun process(packet: String): IncomingTextProcessingResult =
            processor.process(packet, chatId = "ALICE001", author = "Alice")
    }
}
