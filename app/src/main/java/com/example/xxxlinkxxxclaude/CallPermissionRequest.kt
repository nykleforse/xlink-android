package com.example.p2pcodec2

/** Immutable permission request; prevents a dialog result from acting on a newer call/UI target. */
internal enum class PendingMicAction { OUTGOING_CALL, ACCEPT_INCOMING }

internal data class PendingMicRequest(
    val action: PendingMicAction,
    val lease: IdentityNetworkLease,
    val targetId: String?,
    val callId: String?,
    val sessionId: String?,
    val mediaMode: VideoCallMediaMode = VideoCallMediaMode.AUDIO
)

internal fun PendingMicRequest.matches(
    lifecycle: IdentityNetworkLifecycle,
    action: PendingMicAction,
    targetId: String?,
    callId: String?,
    sessionId: String?
): Boolean = this.action == action && lifecycle.isValid(lease) &&
    this.targetId == targetId && this.callId == callId && this.sessionId == sessionId
