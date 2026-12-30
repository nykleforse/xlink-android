package com.example.p2pcodec2

/** WebRTC's setEnabled returns false when the requested state is already set. */
internal fun trackHasRequestedState(
    currentlyEnabled: Boolean,
    requestedEnabled: Boolean,
    setterResult: Boolean
): Boolean = currentlyEnabled == requestedEnabled || setterResult
