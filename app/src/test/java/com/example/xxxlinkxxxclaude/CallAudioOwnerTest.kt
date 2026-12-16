package com.example.p2pcodec2

import org.junit.Assert.*
import org.junit.Test

class CallAudioOwnerTest {
    @Test
    fun delayedServiceFailureRequiresExactCallAndIdentityGeneration() {
        val lifecycle = IdentityNetworkLifecycle()
        lifecycle.update(true)
        val lease = lifecycle.capture()!!
        val serviceOwner = IdentityOperationOwner(IdentityNetworkLease(lease.generation), "call/session")
        assertTrue(serviceOwner.isValid(lifecycle, "call/session"))
        assertFalse(serviceOwner.isValid(lifecycle, "next/session"))
        lifecycle.reset()
        lifecycle.update(true)
        assertFalse(serviceOwner.isValid(lifecycle, "call/session"))
    }
}
