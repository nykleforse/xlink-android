package com.example.p2pcodec2

import java.nio.ByteBuffer
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit.SECONDS
import java.util.concurrent.TimeUnit.MILLISECONDS
import java.util.concurrent.TimeoutException
import org.junit.Assert.*
import org.junit.Test

class VoiceSessionTest {
    private fun packet(sequence: Int, value: Int) =
        ByteBuffer.allocate(5).putInt(sequence).put(value.toByte()).array()

    @Test
    fun jitterStartsAfterThreeFramesAndPreservesOrder() {
        val session = VoiceSession()
        assertFalse(session.receive(byteArrayOf(1), 1))
        session.receive(packet(2, 12), 1)
        session.receive(packet(0, 10), 1)
        assertNull(session.nextFrame())
        session.receive(packet(1, 11), 1)
        assertArrayEquals(byteArrayOf(10), session.nextFrame())
        assertArrayEquals(byteArrayOf(11), session.nextFrame())
        assertArrayEquals(byteArrayOf(12), session.nextFrame())
    }

    @Test
    fun resynchronizationDoesNotSkipTheFollowingFrame() {
        val session = VoiceSession()
        for (sequence in 0..2) session.receive(packet(sequence, sequence), 1)
        repeat(3) { session.nextFrame() }
        session.receive(packet(20, 20), 1)
        session.receive(packet(21, 21), 1)
        assertArrayEquals(byteArrayOf(20), session.nextFrame())
        assertArrayEquals(byteArrayOf(21), session.nextFrame())
    }

    @Test
    fun backlogKeepsOnlyTheNewestTwentyFourFrames() {
        val session = VoiceSession()
        for (sequence in 0..30) session.receive(packet(sequence, sequence), 1)
        assertArrayEquals(byteArrayOf(7), session.nextFrame())
    }

    @Test
    fun framePausedDuringStopCannotSendOrConsumeTheNextCall() {
        val old = VoiceSession()
        val next = VoiceSession()
        val reading = CountDownLatch(1)
        val resume = CountDownLatch(1)
        val executor = Executors.newSingleThreadExecutor()
        val oldPackets = mutableListOf<ByteArray>()
        val nextPackets = mutableListOf<ByteArray>()
        try {
            val pending = executor.submit<Boolean> {
                reading.countDown()
                check(resume.await(5, SECONDS))
                old.send(byteArrayOf(42)) { oldPackets += it; true }
            }
            assertTrue(reading.await(5, SECONDS))
            old.close()
            for (sequence in 0..2) next.receive(packet(sequence, sequence + 10), 1)
            assertTrue(next.send(byteArrayOf(7)) { nextPackets += it; true })
            resume.countDown()
            assertFalse(pending.get(5, SECONDS))
            assertTrue(oldPackets.isEmpty())
            assertNull(old.nextFrame())
            assertFalse(old.receive(packet(0, 99), 1))
            assertEquals(0, ByteBuffer.wrap(nextPackets.single()).int)
            assertArrayEquals(byteArrayOf(10), next.nextFrame())
            assertEquals(1, next.sent)
            assertEquals(0, old.sent)
        } finally {
            resume.countDown()
            executor.shutdownNow()
        }
    }

    @Test
    fun closingWaitsForAnInFlightPublicationAndRejectsFurtherFrames() {
        val session = VoiceSession()
        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)
        val closing = CountDownLatch(1)
        val executor = Executors.newFixedThreadPool(2)
        try {
            val publication = executor.submit<Boolean> {
                session.send(byteArrayOf(1)) {
                    entered.countDown()
                    check(release.await(5, SECONDS))
                    true
                }
            }
            assertTrue(entered.await(5, SECONDS))
            val closed = executor.submit {
                closing.countDown()
                session.close()
            }
            assertTrue(closing.await(5, SECONDS))
            assertThrows(TimeoutException::class.java) { closed.get(100, MILLISECONDS) }
            release.countDown()
            assertTrue(publication.get(5, SECONDS))
            closed.get(5, SECONDS)
            assertFalse(session.send(byteArrayOf(2)) { fail("Closed session reached transport"); true })
        } finally {
            release.countDown()
            executor.shutdownNow()
        }
    }
}
