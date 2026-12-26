package com.example.p2pcodec2

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CallPermissionRequestTest {
    @Test fun requestMatchesOnlySameTargetAndLease() {
        val lifecycle = IdentityNetworkLifecycle()
        lifecycle.update(true)
        val lease = lifecycle.capture()!!
        val request = PendingMicRequest(PendingMicAction.OUTGOING_CALL, lease, "peer-a", null, null)

        assertTrue(request.matches(lifecycle, PendingMicAction.OUTGOING_CALL, "peer-a", null, null))
        assertFalse(request.matches(lifecycle, PendingMicAction.OUTGOING_CALL, "peer-b", null, null))

        lifecycle.reset()
        assertFalse(request.matches(lifecycle, PendingMicAction.OUTGOING_CALL, "peer-a", null, null))
    }

    @Test fun incomingRequestDoesNotAcceptReplacementCall() {
        val lifecycle = IdentityNetworkLifecycle()
        lifecycle.update(true)
        val request = PendingMicRequest(
            PendingMicAction.ACCEPT_INCOMING, lifecycle.capture()!!, null, "call-a", "session-a"
        )

        assertTrue(request.matches(lifecycle, PendingMicAction.ACCEPT_INCOMING, null, "call-a", "session-a"))
        assertFalse(request.matches(lifecycle, PendingMicAction.ACCEPT_INCOMING, null, "call-b", "session-b"))
    }
}
