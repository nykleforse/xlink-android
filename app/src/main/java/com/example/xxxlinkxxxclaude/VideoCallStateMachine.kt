package com.example.p2pcodec2

internal enum class VideoCallState {
    OFF,
    WAITING_PERMISSION,
    PREPARING,
    NEGOTIATING,
    ACTIVE,
    PAUSED,
    RECONNECTING,
    FAILED,
    CLOSED
}

/** Pure lifecycle contract for video resources; camera/WebRTC objects stay outside this class. */
internal class VideoCallStateMachine {
    var state: VideoCallState = VideoCallState.OFF
        private set

    fun transition(next: VideoCallState): Boolean {
        if (next == VideoCallState.CLOSED) {
            state = next
            return true
        }
        if (state == VideoCallState.CLOSED) return false
        if (next == VideoCallState.FAILED) {
            if (state == VideoCallState.OFF) return false
            state = next
            return true
        }
        val allowed = when (state) {
            VideoCallState.OFF -> next == VideoCallState.WAITING_PERMISSION ||
                next == VideoCallState.PREPARING
            VideoCallState.WAITING_PERMISSION -> next == VideoCallState.PREPARING
            VideoCallState.PREPARING -> next == VideoCallState.NEGOTIATING
            VideoCallState.NEGOTIATING -> next == VideoCallState.ACTIVE
            VideoCallState.ACTIVE -> next == VideoCallState.PAUSED || next == VideoCallState.RECONNECTING
            VideoCallState.PAUSED -> next == VideoCallState.ACTIVE || next == VideoCallState.RECONNECTING
            VideoCallState.RECONNECTING -> next == VideoCallState.ACTIVE || next == VideoCallState.PAUSED
            VideoCallState.FAILED -> next == VideoCallState.CLOSED
            VideoCallState.CLOSED -> false
        }
        if (!allowed) return false
        state = next
        return true
    }
}
