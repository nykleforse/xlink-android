package com.example.p2pcodec2

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class VideoCallPolicyTest {
    @Test
    fun unknownWireModeIsAudioForBackwardCompatibility() {
        assertEquals(VideoCallMediaMode.AUDIO, VideoCallMediaMode.fromWireValue(null))
        assertEquals(VideoCallMediaMode.AUDIO, VideoCallMediaMode.fromWireValue("future-mode"))
    }

    @Test
    fun videoRequiresBothMicrophoneAndCamera() {
        assertTrue(VideoCallPermissions(true, true).canStart(VideoCallMediaMode.VIDEO))
        assertFalse(VideoCallPermissions(false, true).canStart(VideoCallMediaMode.VIDEO))
        assertFalse(VideoCallPermissions(true, false).canStart(VideoCallMediaMode.VIDEO))
    }

    @Test
    fun audioRemainsAvailableWhenCameraPermissionIsDenied() {
        val permissions = VideoCallPermissions(microphoneGranted = true, cameraGranted = false)

        assertTrue(permissions.canStart(VideoCallMediaMode.AUDIO))
        assertEquals(VideoCallMediaMode.AUDIO, permissions.modeAfterPermissionCheck(VideoCallMediaMode.AUDIO))
        assertNull(permissions.modeAfterPermissionCheck(VideoCallMediaMode.VIDEO))
    }

    @Test
    fun oldSessionCallbacksCannotTouchTheNewSession() {
        val guard = VideoCallSessionGuard()
        val old = VideoCallSessionToken("call-1", "session-1", 7L)
        val next = VideoCallSessionToken("call-2", "session-2", 7L)

        guard.activate(old)
        assertTrue(guard.isCurrent(old))
        guard.activate(next)

        assertFalse(guard.isCurrent(old))
        assertTrue(guard.isCurrent(next))
    }

    @Test
    fun identityGenerationInvalidatesSameCallIdentifiers() {
        val guard = VideoCallSessionGuard()
        val beforeReactivation = VideoCallSessionToken("call-1", "session-1", 7L)
        val afterReactivation = beforeReactivation.copy(identityGeneration = 8L)

        guard.activate(beforeReactivation)
        guard.activate(afterReactivation)

        assertFalse(guard.isCurrent(beforeReactivation))
        assertTrue(guard.isCurrent(afterReactivation))
    }

    @Test
    fun peerGenerationInvalidatesCallbacksAfterPeerReplacement() {
        val guard = VideoCallSessionGuard()
        val oldPeer = VideoCallSessionToken("call-1", "session-1", 7L, peerGeneration = 1L)
        val newPeer = oldPeer.copy(peerGeneration = 2L)

        guard.activate(oldPeer)
        guard.activate(newPeer)

        assertFalse(guard.isCurrent(oldPeer))
        assertTrue(guard.isCurrent(newPeer))
    }

    @Test
    fun clearOnlyRemovesTheSessionItWasAskedToRemove() {
        val guard = VideoCallSessionGuard()
        val old = VideoCallSessionToken("call-1", "session-1", 1L)
        val next = VideoCallSessionToken("call-2", "session-2", 1L)

        guard.activate(old)
        guard.activate(next)
        assertFalse(guard.clear(old))
        assertTrue(guard.isCurrent(next))
        assertTrue(guard.clear(next))
        assertNull(guard.current())
    }

    @Test
    fun cameraPermissionResultMustBelongToTheCurrentRequest() {
        val old = VideoCallSessionToken("call-1", "session-1", 1L, peerGeneration = 1L)
        val next = old.copy(sessionId = "session-2", peerGeneration = 2L)
        val request = VideoCallPermissionRequest(old, VideoCallMediaMode.VIDEO)

        assertFalse(request.isCurrent(next))
        assertTrue(request.isCurrent(old))
        assertEquals(VideoCallMediaMode.VIDEO, request.resolve(true, true))
        assertNull(request.resolve(true, false))
    }
}
