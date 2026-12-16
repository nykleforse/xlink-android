package com.example.p2pcodec2

internal object SignalingDocuments {
    internal fun callOffer(
        sessionId: String,
        callerId: String,
        calleeId: String,
        offer: String,
        mode: String,
        createdAt: Any
    ): Map<String, Any> = mapOf(
        "sessionId" to sessionId,
        "callerId" to callerId,
        "calleeId" to calleeId,
        "offer" to offer,
        "mode" to mode,
        "state" to "ringing",
        "createdAt" to createdAt
    )

    internal fun callAnswer(
        sessionId: String,
        answer: String,
        mode: String,
        answeredAt: Any
    ): Map<String, Any> = mapOf(
        "answerSessionId" to sessionId,
        "answer" to answer,
        "answerMode" to mode,
        "state" to "answered",
        "answeredAt" to answeredAt
    )

    internal fun callCandidate(
        sessionId: String,
        sender: String,
        sdpMid: String?,
        sdpMLineIndex: Int,
        candidate: String
    ): Map<String, Any?> = mapOf(
        "sessionId" to sessionId,
        "sender" to sender,
        "sdpMid" to sdpMid,
        "sdpMLineIndex" to sdpMLineIndex,
        "candidate" to candidate
    )

    internal fun photoTransferOffer(
        transferId: String,
        senderId: String,
        receiverId: String,
        offer: String,
        createdAt: Any
    ): Map<String, Any> = mapOf(
        "transferId" to transferId,
        "senderId" to senderId,
        "receiverId" to receiverId,
        "offer" to offer,
        "state" to "pending",
        "createdAt" to createdAt
    )

    internal fun photoTransferAnswer(answer: String): Map<String, Any> = mapOf(
        "answer" to answer,
        "state" to "accepted"
    )

    internal fun photoCandidate(
        sender: String,
        sdpMid: String?,
        sdpMLineIndex: Int,
        candidate: String
    ): Map<String, Any?> = mapOf(
        "sender" to sender,
        "sdpMid" to sdpMid,
        "sdpMLineIndex" to sdpMLineIndex,
        "candidate" to candidate
    )
}
