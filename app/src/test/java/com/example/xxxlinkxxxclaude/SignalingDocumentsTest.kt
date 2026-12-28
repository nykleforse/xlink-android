package com.example.p2pcodec2

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SignalingDocumentsTest {
    @Test
    fun callOfferDocument_preservesExactKeysValuesAndTypes() {
        val document = SignalingDocuments.callOffer(
            sessionId = "caller-1000",
            callerId = "CALLER",
            calleeId = "CALLEE",
            offer = "offer-sdp",
            mode = "Comfy",
            createdAt = 1_234L
        )

        assertEquals(
            listOf("sessionId", "callerId", "calleeId", "offer", "mode", "state", "createdAt"),
            document.keys.toList()
        )
        assertEquals("caller-1000", document["sessionId"])
        assertEquals("CALLER", document["callerId"])
        assertEquals("CALLEE", document["calleeId"])
        assertEquals("offer-sdp", document["offer"])
        assertEquals("Comfy", document["mode"])
        assertEquals("ringing", document["state"])
        assertEquals(1_234L, document["createdAt"])
    }

    @Test
    fun callAnswerDocument_preservesExactKeysValuesAndTypes() {
        val document = SignalingDocuments.callAnswer(
            sessionId = "caller-1000",
            answer = "answer-sdp",
            mode = "Comfy",
            answeredAt = 2_345L
        )

        assertEquals(
            listOf("answerSessionId", "answer", "answerMode", "state", "answeredAt"),
            document.keys.toList()
        )
        assertEquals("caller-1000", document["answerSessionId"])
        assertEquals("answer-sdp", document["answer"])
        assertEquals("Comfy", document["answerMode"])
        assertEquals("answered", document["state"])
        assertEquals(2_345L, document["answeredAt"])
        assertTrue(document["answeredAt"] is Long)
    }

    @Test
    fun callCandidateDocument_preservesNullableMidAndIntIndex() {
        val document = SignalingDocuments.callCandidate(
            sessionId = "caller-1000",
            sender = "CALLER",
            sdpMid = null,
            sdpMLineIndex = 7,
            candidate = "candidate-sdp"
        )

        assertEquals(
            listOf("sessionId", "sender", "sdpMid", "sdpMLineIndex", "candidate"),
            document.keys.toList()
        )
        assertNull(document["sdpMid"])
        assertEquals(7, document["sdpMLineIndex"])
        assertTrue(document["sdpMLineIndex"] is Int)
    }

    @Test
    fun photoOfferAndAnswerDocuments_preserveExactMaps() {
        val offer = SignalingDocuments.photoTransferOffer(
            transferId = "transfer-1",
            senderId = "SENDER",
            receiverId = "RECEIVER",
            offer = "offer-sdp",
            createdAt = 3_456L
        )

        assertEquals(
            listOf("transferId", "senderId", "receiverId", "offer", "state", "createdAt"),
            offer.keys.toList()
        )
        assertEquals("pending", offer["state"])
        assertEquals(3_456L, offer["createdAt"])
        assertEquals(
            mapOf("answer" to "answer-sdp", "state" to "accepted"),
            SignalingDocuments.photoTransferAnswer("answer-sdp")
        )
    }

    @Test
    fun photoCandidateDocument_preservesExactKeysAndIntIndex() {
        val document = SignalingDocuments.photoCandidate(
            sender = "RECEIVER",
            sdpMid = "data",
            sdpMLineIndex = 3,
            candidate = "candidate-sdp"
        )

        assertEquals(
            listOf("sender", "sdpMid", "sdpMLineIndex", "candidate"),
            document.keys.toList()
        )
        assertEquals("RECEIVER", document["sender"])
        assertEquals("data", document["sdpMid"])
        assertEquals(3, document["sdpMLineIndex"])
        assertTrue(document["sdpMLineIndex"] is Int)
        assertEquals("candidate-sdp", document["candidate"])
    }

    @Test
    fun videoCallAddsOnlyOptionalMediaFieldsAndNegotiatesOnlyWhenBothSidesAgree() {
        val offer = SignalingDocuments.callOffer(
            sessionId = "caller-video-1",
            callerId = "CALLER",
            calleeId = "CALLEE",
            offer = "video-offer-sdp",
            mode = "comfy",
            createdAt = 4_567L,
            mediaMode = VideoCallMediaMode.VIDEO
        )
        val answer = SignalingDocuments.callAnswer(
            sessionId = "caller-video-1",
            answer = "video-answer-sdp",
            mode = "comfy",
            answeredAt = 5_678L,
            answerMediaMode = VideoCallMediaMode.VIDEO
        )

        assertEquals("video", offer["mediaMode"])
        assertEquals("video", answer["answerMediaMode"])
        assertEquals(
            VideoCallMediaMode.VIDEO,
            SignalingDocuments.negotiatedMediaMode(VideoCallMediaMode.VIDEO, "video")
        )
        assertEquals(
            VideoCallMediaMode.AUDIO,
            SignalingDocuments.negotiatedMediaMode(VideoCallMediaMode.VIDEO, null)
        )
    }
}
