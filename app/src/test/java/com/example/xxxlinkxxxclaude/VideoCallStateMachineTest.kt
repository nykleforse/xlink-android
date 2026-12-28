package com.example.p2pcodec2

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class VideoCallStateMachineTest {
    @Test
    fun normalVideoCallFollowsPermissionPreparationNegotiationAndActiveStates() {
        val machine = VideoCallStateMachine()

        assertTrue(machine.transition(VideoCallState.WAITING_PERMISSION))
        assertTrue(machine.transition(VideoCallState.PREPARING))
        assertTrue(machine.transition(VideoCallState.NEGOTIATING))
        assertTrue(machine.transition(VideoCallState.ACTIVE))
        assertEquals(VideoCallState.ACTIVE, machine.state)
    }

    @Test
    fun cameraCanPauseAndResumeWithoutRenegotiating() {
        val machine = VideoCallStateMachine()
        machine.transition(VideoCallState.PREPARING)
        machine.transition(VideoCallState.NEGOTIATING)
        machine.transition(VideoCallState.ACTIVE)

        assertTrue(machine.transition(VideoCallState.PAUSED))
        assertTrue(machine.transition(VideoCallState.ACTIVE))
    }

    @Test
    fun invalidTransitionsDoNotMutateState() {
        val machine = VideoCallStateMachine()

        assertFalse(machine.transition(VideoCallState.ACTIVE))
        assertEquals(VideoCallState.OFF, machine.state)
        assertTrue(machine.transition(VideoCallState.PREPARING))
        assertFalse(machine.transition(VideoCallState.ACTIVE))
        assertEquals(VideoCallState.PREPARING, machine.state)
    }

    @Test
    fun failureAndCloseAreIdempotentTerminalPaths() {
        val machine = VideoCallStateMachine()
        machine.transition(VideoCallState.PREPARING)

        assertTrue(machine.transition(VideoCallState.FAILED))
        assertTrue(machine.transition(VideoCallState.CLOSED))
        assertFalse(machine.transition(VideoCallState.PREPARING))
        assertTrue(machine.transition(VideoCallState.CLOSED))
        assertEquals(VideoCallState.CLOSED, machine.state)
    }
}
