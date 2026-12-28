package com.example.p2pcodec2

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class CallSessionBoundaryTest {
    @Test
    fun explicitVideoWireModeSelectsVideo() {
        assertEquals(VideoCallMediaMode.VIDEO, VideoCallMediaMode.fromWireValue("video"))
    }

    @Test
    fun grantedPermissionsKeepTheRequestedVideoMode() {
        val permissions = VideoCallPermissions(microphoneGranted = true, cameraGranted = true)

        assertEquals(VideoCallMediaMode.VIDEO, permissions.modeAfterPermissionCheck(VideoCallMediaMode.VIDEO))
    }

    @Test
    fun cameraPermissionAloneCannotStartAudio() {
        val permissions = VideoCallPermissions(microphoneGranted = false, cameraGranted = true)

        assertNull(permissions.modeAfterPermissionCheck(VideoCallMediaMode.AUDIO))
    }

    @Test
    fun lateCleanupCannotClearReplacementVideoSessionForSameCall() {
        val guard = VideoCallSessionGuard()
        val original = VideoCallSessionToken("call-a", "session-a", 1L)
        val replacement = original.copy(sessionId = "session-b")
        guard.activate(original)
        guard.activate(replacement)

        assertFalse(guard.clear(original))

        assertEquals(replacement, guard.current())
    }

    @Test
    fun incomingPermissionResultExpiresWhenOnlySessionIdChanges() {
        val lifecycle = IdentityNetworkLifecycle()
        lifecycle.update(true)
        val request = PendingMicRequest(
            PendingMicAction.ACCEPT_INCOMING, lifecycle.capture()!!, null, "call-a", "session-a"
        )

        assertTrue(request.matches(lifecycle, PendingMicAction.ACCEPT_INCOMING, null, "call-a", "session-a"))
        assertFalse(request.matches(lifecycle, PendingMicAction.ACCEPT_INCOMING, null, "call-a", "session-b"))
    }

    @Test
    fun lateNegotiationFailureCannotTerminateReplacementSessionForSameCall() {
        val lifecycle = IdentityNetworkLifecycle()
        lifecycle.update(true)
        val lease = lifecycle.capture()!!
        val original = IdentityOperationOwner(lease, "call-a/session-a")
        val replacement = IdentityOperationOwner(lease, "call-a/session-b")
        var currentSession: String? = original.operationId
        val observer = CallSetupSdpObserver(
            isCurrent = { original.isValid(lifecycle, currentSession) },
            onFailure = { currentSession = null }
        )

        currentSession = replacement.operationId
        observer.onSetFailure("late SDP failure")

        assertTrue(replacement.isValid(lifecycle, currentSession))
    }

    @Test
    fun failedReleaseStillDisposesRemainingResourcesAndIsNotRetried() {
        val released = mutableListOf<String>()
        val failure = IllegalStateException("output release failed")
        val resources = CallAudioResources.open(hasPermission = true) {
            it.onInputRelease { released += "input" }
            it.onOutputRelease {
                released += "output"
                throw failure
            }
            it
        }

        assertSame(failure, assertThrows(IllegalStateException::class.java) { resources.close() })
        resources.close()

        assertEquals(listOf("output", "input"), released)
    }
}
