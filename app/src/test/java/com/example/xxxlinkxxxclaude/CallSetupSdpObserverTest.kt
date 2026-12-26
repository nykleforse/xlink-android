package com.example.p2pcodec2

import org.junit.Assert.*
import org.junit.Test
import org.webrtc.SessionDescription

class CallSetupSdpObserverTest {
    @Test fun offerAndAnswerCreationFailuresEndCurrentCall() {
        val fixture = Fixture()
        fixture.observer.onCreateFailure("offer or answer failed")
        assertEquals(1, fixture.failures)
        assertFalse(fixture.current)
    }

    @Test fun localAndRemoteDescriptionFailuresEndCurrentCall() {
        val fixture = Fixture()
        fixture.observer.onSetFailure("invalid SDP")
        assertEquals(1, fixture.failures)
    }

    @Test fun nullDescriptionCannotLeaveCallConnecting() {
        val fixture = Fixture()
        fixture.observer.onCreateSuccess(null)
        assertEquals(1, fixture.failures)
        assertEquals(0, fixture.created)
    }

    @Test fun staleFailureAndSuccessCannotAffectReplacementCall() {
        val fixture = Fixture()
        fixture.current = false
        fixture.observer.onCreateFailure("old error")
        fixture.observer.onSetFailure("old error")
        fixture.observer.onCreateSuccess(null)
        fixture.observer.onCreateSuccess(SessionDescription(SessionDescription.Type.ANSWER, "old"))
        fixture.observer.onSetSuccess()
        assertEquals(0, fixture.failures)
        assertEquals(0, fixture.created)
        assertEquals(0, fixture.set)
    }

    @Test fun repeatedFailuresAfterTeardownDoNotEndAnotherCall() {
        val fixture = Fixture()
        fixture.observer.onCreateFailure("first")
        fixture.observer.onSetFailure("duplicate")
        fixture.observer.onCreateSuccess(null)
        assertEquals(1, fixture.failures)
    }

    @Test fun currentSuccessContinuesNegotiationWithoutFailure() {
        val fixture = Fixture()
        fixture.observer.onCreateSuccess(SessionDescription(SessionDescription.Type.OFFER, "v=0"))
        fixture.observer.onSetSuccess()
        assertEquals(1, fixture.created)
        assertEquals(1, fixture.set)
        assertEquals(0, fixture.failures)
    }

    private class Fixture {
        var current = true
        var failures = 0
        var created = 0
        var set = 0
        val observer = object : CallSetupSdpObserver({ current }, { failures++; current = false }) {
            override fun descriptionCreated(description: SessionDescription) { created++ }
            override fun descriptionSet() { set++ }
        }
    }
}
