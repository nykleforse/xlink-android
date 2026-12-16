package com.example.p2pcodec2

import org.junit.Assert.*
import org.junit.Test

class CallAudioResourcesTest {
    @Test
    fun deniedPermissionAllocatesNothing() {
        var allocated = false
        assertThrows(SecurityException::class.java) {
            CallAudioResources.open(hasPermission = false) {
                allocated = true
            }
        }
        assertFalse(allocated)
    }

    @Test
    fun startupFailureReleasesBothDirectionsInReverseAcquisitionOrder() {
        val released = mutableListOf<String>()
        val failure = IllegalStateException("output not initialized")
        val caught = assertThrows(IllegalStateException::class.java) {
            CallAudioResources.open(hasPermission = true) { resources ->
                resources.onInputRelease { released += "encoder" }
                resources.onInputRelease { released += "microphone" }
                resources.onOutputRelease { released += "decoder" }
                resources.onOutputRelease { released += "speaker" }
                throw failure
            }
        }
        assertSame(failure, caught)
        assertEquals(listOf("speaker", "decoder", "microphone", "encoder"), released)
    }

    @Test
    fun successfulStartupKeepsResourcesUntilTheirWorkerFinishes() {
        val released = mutableListOf<String>()
        val resources = CallAudioResources.open(hasPermission = true) {
            it.onInputRelease { released += "input" }
            it.onOutputRelease { released += "output" }
            it
        }
        assertTrue(released.isEmpty())
        resources.closeInput()
        resources.closeInput()
        assertEquals(listOf("input"), released)
        resources.close()
        resources.close()
        assertEquals(listOf("input", "output"), released)
    }

    @Test
    fun releaseFailureDoesNotSkipOtherResourcesOrMaskStartupFailure() {
        val released = mutableListOf<String>()
        val startupFailure = IllegalStateException("start recording failed")
        val releaseFailure = IllegalArgumentException("stop failed")
        val caught = assertThrows(IllegalStateException::class.java) {
            CallAudioResources.open(hasPermission = true) {
                it.onInputRelease { released += "record.release" }
                it.onInputRelease { throw releaseFailure }
                it.onOutputRelease { released += "track.release" }
                throw startupFailure
            }
        }
        assertSame(startupFailure, caught)
        assertEquals(listOf("track.release", "record.release"), released)
        assertSame(releaseFailure, caught.suppressed.single())
    }
}
