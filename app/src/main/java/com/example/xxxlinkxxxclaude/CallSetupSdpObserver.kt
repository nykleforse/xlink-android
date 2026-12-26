package com.example.p2pcodec2

import org.webrtc.SdpObserver
import org.webrtc.SessionDescription

/** Negotiation errors terminate only the call that still owns this callback. */
internal open class CallSetupSdpObserver(
    private val isCurrent: () -> Boolean,
    private val onFailure: () -> Unit
) : SdpObserver {
    final override fun onCreateSuccess(description: SessionDescription?) {
        if (!isCurrent()) return
        if (description == null) onFailure() else descriptionCreated(description)
    }

    final override fun onSetSuccess() {
        if (isCurrent()) descriptionSet()
    }

    final override fun onCreateFailure(error: String?) {
        if (isCurrent()) onFailure()
    }

    final override fun onSetFailure(error: String?) {
        if (isCurrent()) onFailure()
    }

    protected open fun descriptionCreated(description: SessionDescription) {}
    protected open fun descriptionSet() {}
}
