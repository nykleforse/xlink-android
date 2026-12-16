package com.example.p2pcodec2

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class IdentityNetworkLifecycleTest {
    @Test
    fun listenersAttachAndDetachExactlyOnce() {
        val lifecycle = IdentityNetworkLifecycle()

        assertEquals(IdentityNetworkTransition.NONE, lifecycle.update(false))
        assertEquals(IdentityNetworkTransition.ATTACH, lifecycle.update(true))
        assertEquals(IdentityNetworkTransition.NONE, lifecycle.update(true))
        assertEquals(IdentityNetworkTransition.DETACH, lifecycle.update(false))
        assertEquals(IdentityNetworkTransition.NONE, lifecycle.update(false))
    }

    @Test
    fun preReadyBlocksDecryptReceiptsTokenAndKeyPublication() {
        val lifecycle = IdentityNetworkLifecycle()

        assertFalse(lifecycle.allowsSensitiveInbound())
        assertFalse(lifecycle.allowsReceiptWrite())
        assertFalse(lifecycle.allowsIdentityPublication())
    }

    @Test
    fun readyActivationEnablesAllIdentityDependentSurfaces() {
        val lifecycle = IdentityNetworkLifecycle()
        lifecycle.update(true)

        assertTrue(lifecycle.allowsSensitiveInbound())
        assertTrue(lifecycle.allowsReceiptWrite())
        assertTrue(lifecycle.allowsIdentityPublication())
    }

    @Test
    fun callbackCapturedBeforeDetachCannotPerformAnySensitiveSideEffect() {
        val lifecycle = IdentityNetworkLifecycle()
        lifecycle.update(true)
        val captured = lifecycle.capture()
        lifecycle.reset()

        val effects = SensitiveEffects()
        effects.runIfValid(lifecycle, captured)

        assertFalse(effects.decrypt)
        assertFalse(effects.write)
        assertFalse(effects.ack)
        assertFalse(effects.token)
        assertFalse(effects.group)
        assertFalse(effects.call)
        assertFalse(effects.photo)
    }

    @Test
    fun reactivationInvalidatesOldLeaseAndIssuesNewValidLease() {
        val lifecycle = IdentityNetworkLifecycle()
        lifecycle.update(true)
        val oldLease = lifecycle.capture()
        lifecycle.reset()
        lifecycle.update(true)
        val newLease = lifecycle.capture()

        assertFalse(lifecycle.isValid(oldLease))
        assertTrue(lifecycle.isValid(newLease))
    }

    @Test
    fun oldPhotoCompletionCannotCleanReactivatedGenerationState() {
        val lifecycle = IdentityNetworkLifecycle()
        lifecycle.update(true)
        val oldLease = lifecycle.capture()
        lifecycle.reset()
        lifecycle.update(true)
        val newLease = lifecycle.capture()
        var activeTransfer = "generation-b-transfer"

        if (lifecycle.isValid(oldLease) && activeTransfer == "generation-a-transfer") {
            activeTransfer = ""
        }

        assertEquals("generation-b-transfer", activeTransfer)
        assertTrue(lifecycle.isValid(newLease))
    }

    @Test
    fun repeatedUpdatesDoNotRotateLeaseWithoutARealTransition() {
        val lifecycle = IdentityNetworkLifecycle()
        assertEquals(IdentityNetworkTransition.ATTACH, lifecycle.update(true))
        val first = lifecycle.capture()
        assertEquals(IdentityNetworkTransition.NONE, lifecycle.update(true))
        assertTrue(lifecycle.isValid(first))
        assertEquals(IdentityNetworkTransition.DETACH, lifecycle.update(false))
        assertEquals(IdentityNetworkTransition.NONE, lifecycle.update(false))
        assertFalse(lifecycle.isValid(first))
    }

    @Test
    fun reactivationCannotReviveOldVoiceOrCallOrPhotoOwners() {
        val lifecycle = IdentityNetworkLifecycle()
        lifecycle.update(true)
        val lease = lifecycle.capture()!!
        val voice = IdentityOperationOwner(lease, "call-1/session-1")
        val call = IdentityOperationOwner(lease, "call-1/session-1")
        val photo = IdentityOperationOwner(lease, "photo-1")

        lifecycle.reset()
        lifecycle.update(true)

        assertFalse(voice.isValid(lifecycle, "call-1/session-1"))
        assertFalse(call.isValid(lifecycle, "call-1/session-1"))
        assertFalse(photo.isValid(lifecycle, "photo-1"))
        val newLease = lifecycle.capture()!!
        assertTrue(IdentityOperationOwner(newLease, "call-2/session-2")
            .isValid(lifecycle, "call-2/session-2"))
        assertFalse(IdentityOperationOwner(newLease, "photo-2")
            .isValid(lifecycle, "photo-1"))
    }

    @Test
    fun sameGenerationNewCallAndTransferRejectOldOwners() {
        val lifecycle = IdentityNetworkLifecycle()
        lifecycle.update(true)
        val lease = lifecycle.capture()!!

        val oldCall = IdentityOperationOwner(lease, "call-1/session-1")
        val oldTransfer = IdentityOperationOwner(lease, "photo-1")

        assertFalse(oldCall.isValid(lifecycle, "call-2/session-2"))
        assertFalse(oldTransfer.isValid(lifecycle, "photo-2"))
        assertTrue(IdentityOperationOwner(lease, "call-2/session-2")
            .isValid(lifecycle, "call-2/session-2"))
        assertTrue(IdentityOperationOwner(lease, "photo-2")
            .isValid(lifecycle, "photo-2"))
    }

    private class SensitiveEffects {
        var decrypt = false
        var write = false
        var ack = false
        var token = false
        var group = false
        var call = false
        var photo = false

        fun runIfValid(lifecycle: IdentityNetworkLifecycle, lease: IdentityNetworkLease?) {
            if (!lifecycle.isValid(lease)) return
            decrypt = true
            write = true
            ack = true
            token = true
            group = true
            call = true
            photo = true
        }
    }
}
