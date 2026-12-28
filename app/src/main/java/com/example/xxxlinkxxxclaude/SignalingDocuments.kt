package com.example.p2pcodec2

internal object SignalingDocuments {
    internal fun callOffer(
        sessionId: String,
        callerId: String,
        calleeId: String,
        offer: String,
        mode: String,
        createdAt: Any,
        mediaMode: VideoCallMediaMode? = null
    ): Map<String, Any> = buildMap {
        put("sessionId", sessionId)
        put("callerId", callerId)
        put("calleeId", calleeId)
        put("offer", offer)
        put("mode", mode)
        put("state", "ringing")
        put("createdAt", createdAt)
        mediaMode?.let { put("mediaMode", it.wireValue) }
    }

    internal fun callAnswer(
        sessionId: String,
        answer: String,
        mode: String,
        answeredAt: Any,
        answerMediaMode: VideoCallMediaMode? = null
    ): Map<String, Any> = buildMap {
        put("answerSessionId", sessionId)
        put("answer", answer)
        put("answerMode", mode)
        put("state", "answered")
        put("answeredAt", answeredAt)
        answerMediaMode?.let { put("answerMediaMode", it.wireValue) }
    }

    fun negotiatedMediaMode(offer: VideoCallMediaMode, answerMediaMode: String?): VideoCallMediaMode =
        if (offer.includesVideo && VideoCallMediaMode.fromWireValue(answerMediaMode).includesVideo) {
            VideoCallMediaMode.VIDEO
        } else {
            VideoCallMediaMode.AUDIO
        }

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
