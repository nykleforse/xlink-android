package com.example.p2pcodec2

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class MediaTrackStateTest {
    @Test
    fun alreadyEnabledTrackIsAcceptedWhenEnablingIsIdempotent() {
        assertTrue(trackHasRequestedState(currentlyEnabled = true, requestedEnabled = true, setterResult = false))
    }

    @Test
    fun failedStateChangeIsRejected() {
        assertFalse(trackHasRequestedState(currentlyEnabled = false, requestedEnabled = true, setterResult = false))
    }
}
