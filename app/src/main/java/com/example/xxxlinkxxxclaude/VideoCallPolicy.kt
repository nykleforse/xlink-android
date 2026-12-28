package com.example.p2pcodec2

/** The media negotiated when a call is created. This is independent of VoiceMode/Codec2. */
internal enum class VideoCallMediaMode(val wireValue: String) {
    AUDIO("audio"),
    VIDEO("video");

    val includesVideo: Boolean
        get() = this == VIDEO

    companion object {
        fun fromWireValue(value: String?): VideoCallMediaMode =
            entries.firstOrNull { it.wireValue == value } ?: AUDIO
    }
}

internal data class VideoCallPermissions(
    val microphoneGranted: Boolean,
    val cameraGranted: Boolean
) {
    fun canStart(mode: VideoCallMediaMode): Boolean =
        microphoneGranted && (!mode.includesVideo || cameraGranted)

    fun modeAfterPermissionCheck(requested: VideoCallMediaMode): VideoCallMediaMode? =
        when {
            !microphoneGranted -> null
            requested.includesVideo && !cameraGranted -> null
            else -> requested
        }
}

/** Stable identity for callbacks belonging to one negotiated call. */
internal data class VideoCallSessionToken(
    val callId: String,
    val sessionId: String,
    val identityGeneration: Long,
    val peerGeneration: Long = 0L
)

internal data class VideoCallPermissionRequest(
    val session: VideoCallSessionToken,
    val requestedMode: VideoCallMediaMode
) {
    fun isCurrent(activeSession: VideoCallSessionToken): Boolean = session == activeSession

    fun resolve(microphoneGranted: Boolean, cameraGranted: Boolean): VideoCallMediaMode? =
        VideoCallPermissions(microphoneGranted, cameraGranted)
            .modeAfterPermissionCheck(requestedMode)
}

/**
 * Pure callback guard. MainActivity should check this before touching tracks, renderers or UI.
 * A new call or identity generation invalidates every callback from the previous session.
 */
internal class VideoCallSessionGuard {
    private var active: VideoCallSessionToken? = null

    fun activate(token: VideoCallSessionToken) {
        active = token
    }

    fun isCurrent(token: VideoCallSessionToken): Boolean = active == token

    fun clear(token: VideoCallSessionToken): Boolean {
        if (active != token) return false
        active = null
        return true
    }

    fun current(): VideoCallSessionToken? = active
}
