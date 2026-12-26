package com.example.p2pcodec2

import org.junit.Assert.*
import org.junit.Test

class AuthAttemptGateTest {
    @Test fun repeatedStartWhileSigningInDoesNotCreateAnotherAttempt() {
        val gate = AuthAttemptGate()
        assertNotNull(gate.begin())
        assertTrue(gate.isRunning)
        assertNull(gate.begin())
    }

    @Test fun failedAttemptFinishesAndLetsTheUserOrForegroundRetry() {
        val gate = AuthAttemptGate()
        val failed = requireNotNull(gate.begin())
        assertTrue(gate.finish(failed))
        assertFalse(gate.isRunning)
        val retry = requireNotNull(gate.begin())
        assertNotEquals(failed, retry)
        assertFalse(gate.finish(failed))
        assertTrue(gate.finish(retry))
    }

    @Test fun finishingAnAttemptTwiceOnlyAuthorizesTheFirstCallback() {
        val gate = AuthAttemptGate()
        val attempt = requireNotNull(gate.begin())
        assertTrue(gate.finish(attempt))
        assertFalse(gate.finish(attempt))
    }

    @Test fun resetRejectsTheOldCallbackWithoutFinishingTheNewAttempt() {
        val gate = AuthAttemptGate()
        val old = requireNotNull(gate.begin())
        gate.reset()
        assertFalse(gate.isRunning)
        val current = requireNotNull(gate.begin())
        assertFalse(gate.finish(old))
        assertTrue(gate.isRunning)
        assertTrue(gate.finish(current))
    }
}
