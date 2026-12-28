package com.example.p2pcodec2

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class UpdateJobGateTest {
    @Test fun stableAndBetaChecksCannotOverlap() {
        val gate = UpdateJobGate()
        val stable = Any()
        val beta = Any()
        assertTrue(gate.tryAcquire(stable, UpdateCheckKind.STABLE))
        assertTrue(gate.isBusy())
        assertTrue(gate.kind(stable) == UpdateCheckKind.STABLE)
        assertFalse(gate.tryAcquire(beta, UpdateCheckKind.BETA))
        assertTrue(gate.release(stable))
        assertFalse(gate.isBusy())
    }

    @Test fun staleCompletionCannotClearRestartedOperation() {
        val gate = UpdateJobGate()
        val first = Any()
        val second = Any()
        assertTrue(gate.tryAcquire(first, UpdateCheckKind.AUTO))
        assertTrue(gate.transition(first, UpdateOperationPhase.OFFERED))
        assertFalse(gate.tryAcquire(second, UpdateCheckKind.STABLE))
        assertTrue(gate.release(first))
        assertTrue(gate.tryAcquire(second, UpdateCheckKind.BETA))
        assertFalse(gate.release(first))
        assertFalse(gate.transition(first, UpdateOperationPhase.HANDOFF))
        assertFalse(gate.tryAcquire(Any(), UpdateCheckKind.STABLE))
        assertTrue(gate.release(second))
    }

    @Test fun cancellationMustFinishBeforeRestartCanAcquire() {
        val gate = UpdateJobGate()
        val cancelledButBlocking = Any()
        val restart = Any()
        assertTrue(gate.tryAcquire(cancelledButBlocking, UpdateCheckKind.STABLE))
        assertFalse(gate.tryAcquire(restart, UpdateCheckKind.BETA))
        assertTrue(gate.release(cancelledButBlocking))
        assertTrue(gate.tryAcquire(restart, UpdateCheckKind.BETA))
    }

    @Test fun blankKeyPreflightFailsBeforeOperationAcquisition() {
        assertFalse(UpdatePreflight.isEnabled(""))
        assertFalse(UpdatePreflight.isEnabled("   "))
        assertTrue(UpdatePreflight.isEnabled("fixture-key"))
    }
}
