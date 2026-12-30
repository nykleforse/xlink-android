package com.example.p2pcodec2

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PeerIceRenewalTest {
    @Test
    fun relayRequiredRestartRejectsHostCandidateWithRelayTextInExtensions() {
        val previous = "a=ice-ufrag:old\r\n"
        val candidate = "a=ice-ufrag:new\r\n" +
            "a=candidate:1 1 UDP 1 192.0.2.1 37800 typ host label typ relay fallback\r\n"

        assertFalse("A host candidate must not satisfy the relay requirement",
            hasNewIceCandidates(previous, candidate, requireRelay = true))
    }

    @Test
    fun sameGenerationRetriesUntilItsAnswerIsPublished() = runBlocking {
        var attempts = 0
        val waits = mutableListOf<Long>()
        retryOutstandingIceAnswer({ true }, answer = { ++attempts == 5 }, sleep = { waits += it })

        assertEquals(5, attempts)
        assertEquals(listOf(2_000L, 4_000L, 8_000L, 8_000L), waits)
    }

    @Test
    fun supersededGenerationCannotStartAnotherAttempt() = runBlocking {
        var pending = true
        var attempts = 0
        retryOutstandingIceAnswer({ pending }, answer = { ++attempts; false }, sleep = { pending = false })

        assertEquals(1, attempts)
    }

    @Test
    fun restartSdpContainsCandidatesAndANewIceFragment() {
        val candidates = "a=candidate:1 1 UDP 1 192.0.2.1 37800 typ relay\r\n"
        val previous = "a=ice-ufrag:old\r\n$candidates"

        assertFalse(hasNewIceCandidates(previous, previous))
        assertFalse(hasNewIceCandidates(previous, candidates))
        assertFalse(hasNewIceCandidates(previous, "a=ice-ufrag:new\r\n"))
        assertTrue(hasNewIceCandidates(previous, "a=ice-ufrag:new\r\n$candidates"))
        assertFalse(hasNewIceCandidates(previous, "a=ice-ufrag:new\r\n${candidates.replace("typ relay", "typ host")}", true))
        assertTrue(hasNewIceCandidates(previous, "a=ice-ufrag:new\r\n$candidates", true))
    }
}
