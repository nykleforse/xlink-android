package com.example.p2pcodec2

import android.util.Log
import com.google.firebase.firestore.DocumentReference
import com.google.firebase.firestore.DocumentSnapshot
import com.google.firebase.firestore.FieldValue
import com.google.firebase.firestore.MetadataChanges
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.tasks.await
import kotlinx.coroutines.withTimeoutOrNull
import org.webrtc.MediaConstraints
import org.webrtc.PeerConnection
import org.webrtc.SessionDescription
import java.util.concurrent.atomic.AtomicBoolean

/** Owns a single connected peer. Initial signaling remains in MainActivity. */
internal class PeerIceRenewal(
    scope: CoroutineScope,
    private val peer: PeerConnection,
    private val document: DocumentReference,
    private val activeState: String,
    private val offerer: Boolean,
    private val credentials: TurnCredentialProvider,
    private val scopeKey: Long,
    initial: TurnCredentialResult,
    private val isCurrent: () -> Boolean,
    private val configuration: (TurnCredentialResult) -> PeerConnection.RTCConfiguration
) {
    private val server = MutableStateFlow<DocumentSnapshot?>(null)
    private val negotiation = Mutex()
    private var installed = initial
    private var descriptionSettled: CompletableDeferred<Unit>? = null
    @Volatile private var closed = false
    @Volatile var usesCompleteSdp = false
        private set

    private val job = scope.launch(Dispatchers.Main) {
        val listener = document.addSnapshotListener(MetadataChanges.INCLUDE) { snapshot, error ->
            if (error != null && current()) Log.w(TAG, "TURN signaling listener unavailable", error)
            if (error == null && snapshot != null && !snapshot.metadata.hasPendingWrites() &&
                !snapshot.metadata.isFromCache && current()
            ) {
                server.value = snapshot
                if (!snapshot.exists() || snapshot.getString("state") in TERMINAL_STATES) close()
            }
        }
        try {
            coroutineScope {
                launch { announceReadiness() }
                if (!offerer) launch { answerRestarts() }
                credentials.maintain(scopeKey, initial, ::current, apply = { bundle ->
                    negotiation.withLock { renew(TurnCredentialResult.RelayAvailable(bundle)) }
                })
            }
        } finally {
            listener.remove()
        }
    }

    fun close() {
        closed = true
        job.cancel()
    }

    private fun current() = !closed && isCurrent()

    private suspend fun announceReadiness() {
        val field = if (offerer) OFFERER_READY else ANSWERER_READY
        var backoff = 5_000L
        while (current()) {
            val state = server.filterNotNull().first {
                it.getString("state") == activeState && (offerer || it.getBoolean(OFFERER_READY) == true)
            }
            if (!current() || state.getBoolean(field) == true) return
            if (attempt("readiness") { document.update(field, true).await() }) return
            delay(backoff)
            backoff = (backoff * 2).coerceAtMost(60_000L)
        }
    }

    private suspend fun renew(result: TurnCredentialResult.RelayAvailable): Boolean {
        val state = server.value
        if (!current()) return false

        if (!offerer || state?.getString("state") != activeState || !state.ready()) {
            // The answerer prepares its relay now and only the offerer starts negotiation.
            val installed = attempt("configuration") { check(install(result)) }
            return installed && !offerer
        }

        val priorUse = usesCompleteSdp
        val completed = attempt("offer", PeerConnection.SignalingState.HAVE_LOCAL_OFFER) {
            settleDescription(PeerConnection.SignalingState.HAVE_LOCAL_OFFER)
            check(peer.signalingState() == PeerConnection.SignalingState.STABLE)
            check(install(result))
            usesCompleteSdp = true
            peer.restartIce()
            val offer = gather(createDescription(offer = true), requireRelay = true)
            val generation = state.generation() + 1L
            publish(state.generation(), mapOf(
                GENERATION to generation,
                OFFER to offer,
                ANSWER to FieldValue.delete(),
                ANSWER_GENERATION to FieldValue.delete()
            ))
            val reply = server.filterNotNull().first {
                it.generation() > generation || it.getLong(ANSWER_GENERATION) == generation
            }
            check(reply.generation() == generation)
            val answer = checkNotNull(reply.getString(ANSWER))
            setDescription(SessionDescription(SessionDescription.Type.ANSWER, answer), local = false)
        }
        if (!completed && current() && descriptionSettled?.isCompleted != false &&
            peer.signalingState() == PeerConnection.SignalingState.STABLE
        ) usesCompleteSdp = priorUse
        return completed
    }

    private suspend fun answerRestarts() {
        var seen = 0L
        while (current()) {
            val offer = server.filterNotNull().first {
                it.ready() && it.generation() > seen && it.getString(OFFER) != null
            }
            val generation = offer.generation()
            fun pending(): Boolean = current() && server.value?.let {
                it.generation() == generation && it.getLong(ANSWER_GENERATION) != generation
            } == true
            var beforeAnswer: String? = null
            var withRelay = false
            var gathered: String? = null
            val priorUse = usesCompleteSdp
            retryOutstandingIceAnswer(::pending, answer = {
                negotiation.withLock {
                    if (!pending()) return@withLock true
                    attempt("answer", PeerConnection.SignalingState.HAVE_REMOTE_OFFER) {
                        settleDescription(PeerConnection.SignalingState.HAVE_REMOTE_OFFER)
                        check(peer.signalingState() == PeerConnection.SignalingState.STABLE)
                        if (beforeAnswer?.iceCredentials() == peer.localDescription?.description?.iceCredentials()) {
                            beforeAnswer = null
                        }
                        if (beforeAnswer == null) {
                            val result = credentials.acquire(scopeKey)
                            check(pending())
                            // Expired relay credentials cannot authenticate a new allocation.
                            val fallback = (installed as? TurnCredentialResult.RelayAvailable)
                                ?.takeIf { it.bundle.expiresAtEpochMillis > System.currentTimeMillis() }
                                ?: TurnCredentialResult.RelayUnavailable("No active relay credentials")
                            check(install(if (result is TurnCredentialResult.RelayAvailable) result else fallback))
                            usesCompleteSdp = true
                            setDescription(
                                SessionDescription(SessionDescription.Type.OFFER, checkNotNull(offer.getString(OFFER))),
                                local = false
                            )
                            val answer = createDescription(offer = false)
                            beforeAnswer = peer.localDescription?.description.orEmpty()
                            withRelay = result is TurnCredentialResult.RelayAvailable
                            setDescription(answer, local = true)
                        }
                        val answer = gathered ?: awaitGatheredDescription(checkNotNull(beforeAnswer), withRelay)
                            .also { gathered = it }
                        check(pending())
                        publish(generation, mapOf(ANSWER to answer, ANSWER_GENERATION to generation))
                    }
                }
            })
            if (gathered == null && current() && descriptionSettled?.isCompleted != false &&
                peer.signalingState() == PeerConnection.SignalingState.STABLE
            ) {
                usesCompleteSdp = priorUse
            }
            seen = generation
        }
    }

    private fun install(result: TurnCredentialResult): Boolean {
        if (current() && installed == result) return true
        if (!current() || !peer.setConfiguration(configuration(result))) return false
        installed = result
        return true
    }

    private suspend fun publish(expectedGeneration: Long, fields: Map<String, Any>) {
        // A queued offline SDP write could outlive a rolled-back local description.
        val pending = AtomicBoolean(true)
        try {
            document.firestore.runTransaction { tx ->
                val state = tx.get(document)
                check(pending.get() && current() && state.getString("state") == activeState &&
                    state.generation() == expectedGeneration)
                tx.update(document, fields)
                Unit
            }.await()
        } finally {
            pending.set(false)
        }
    }

    private suspend fun gather(description: SessionDescription, requireRelay: Boolean = false): String {
        check(current())
        val previous = peer.localDescription?.description.orEmpty()
        setDescription(description, local = true)
        return awaitGatheredDescription(previous, requireRelay)
    }

    private suspend fun awaitGatheredDescription(previous: String, requireRelay: Boolean): String {
        // shortcut: continual gathering has no completion event. Use an SDP snapshot after a quiet interval;
        // add generation-tagged trickle if late candidates are needed for connectivity.
        return checkNotNull(withTimeoutOrNull(GATHER_TIMEOUT_MS) {
            var last: String? = null
            var stableSamples = 0
            while (current()) {
                val local = peer.localDescription?.description
                if (local != null && hasNewIceCandidates(previous, local, requireRelay)) {
                    stableSamples = if (local == last) stableSamples + 1 else 0
                    if (stableSamples == 5) return@withTimeoutOrNull local
                    last = local
                } else {
                    last = null
                    stableSamples = 0
                }
                delay(150L)
            }
            null
        }) {
            "No candidates gathered for the new ICE credentials"
        }
    }

    private suspend fun createDescription(offer: Boolean): SessionDescription {
        check(current())
        val result = CompletableDeferred<SessionDescription>()
        val observer = object : SdpObserverAdapter() {
            override fun onCreateSuccess(description: SessionDescription?) {
                if (description == null) result.completeExceptionally(IllegalStateException("Missing SDP"))
                else result.complete(description)
            }
            override fun onCreateFailure(error: String?) {
                result.completeExceptionally(IllegalStateException("Could not create restart SDP"))
            }
        }
        if (offer) peer.createOffer(observer, MediaConstraints())
        else peer.createAnswer(observer, MediaConstraints())
        return result.await()
    }

    private suspend fun setDescription(description: SessionDescription, local: Boolean) {
        descriptionSettled?.await()
        check(current())
        val result = CompletableDeferred<Unit>()
        val settled = CompletableDeferred<Unit>()
        descriptionSettled = settled
        val observer = object : SdpObserverAdapter() {
            override fun onSetSuccess() {
                settled.complete(Unit)
                result.complete(Unit)
            }
            override fun onSetFailure(error: String?) {
                settled.complete(Unit)
                result.completeExceptionally(IllegalStateException("Could not set restart SDP"))
            }
        }
        try {
            if (local) peer.setLocalDescription(observer, description)
            else peer.setRemoteDescription(observer, description)
        } catch (error: Exception) {
            settled.complete(Unit)
            throw error
        }
        result.await()
    }

    private suspend fun settleDescription(pending: PeerConnection.SignalingState) {
        descriptionSettled?.await()
        if (current() && peer.signalingState() == pending) {
            setDescription(SessionDescription(SessionDescription.Type.ROLLBACK, ""),
                local = pending == PeerConnection.SignalingState.HAVE_LOCAL_OFFER)
        }
    }

    private suspend fun attempt(
        phase: String,
        pending: PeerConnection.SignalingState? = null,
        block: suspend () -> Unit
    ): Boolean {
        val complete = try {
            withTimeoutOrNull(SIGNAL_TIMEOUT_MS) { block(); true } ?: false
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            Log.w(TAG, "TURN ICE restart $phase failed", error)
            false
        }
        if (!complete && current()) {
            Log.w(TAG, "TURN ICE restart $phase did not complete")
            if (pending != null) {
                try {
                    val rolledBack = withTimeoutOrNull(ROLLBACK_TIMEOUT_MS) { settleDescription(pending); true }
                    if (rolledBack == null) Log.w(TAG, "TURN ICE restart rollback is waiting for WebRTC")
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    Log.w(TAG, "TURN ICE restart rollback failed")
                }
            }
        }
        return complete
    }

    private fun DocumentSnapshot.generation() = getLong(GENERATION) ?: 0L
    private fun DocumentSnapshot.ready() = getBoolean(OFFERER_READY) == true && getBoolean(ANSWERER_READY) == true

    private companion object {
        const val TAG = "PeerIceRenewal"
        const val OFFERER_READY = "iceOffererReady"
        const val ANSWERER_READY = "iceAnswererReady"
        const val GENERATION = "iceRestartGeneration"
        const val OFFER = "iceRestartOffer"
        const val ANSWER = "iceRestartAnswer"
        const val ANSWER_GENERATION = "iceRestartAnswerGeneration"
        const val SIGNAL_TIMEOUT_MS = 25_000L
        const val GATHER_TIMEOUT_MS = 8_000L
        const val ROLLBACK_TIMEOUT_MS = 2_000L
        val TERMINAL_STATES = setOf("ended", "declined", "done", "failed", "expired", "rejected", "rejected_busy")
    }
}

internal suspend fun retryOutstandingIceAnswer(
    isPending: () -> Boolean,
    answer: suspend () -> Boolean,
    sleep: suspend (Long) -> Unit = { delay(it) }
) {
    var backoff = 2_000L
    while (isPending()) {
        if (answer() || !isPending()) return
        sleep(backoff)
        backoff = (backoff * 2).coerceAtMost(8_000L)
    }
}

internal fun hasNewIceCandidates(previous: String, candidate: String, requireRelay: Boolean = false): Boolean {
    val newIce = candidate.iceCredentials()
    return newIce.isNotEmpty() && newIce != previous.iceCredentials() &&
        candidate.lineSequence().any { it.startsWith("a=candidate:") &&
            (!requireRelay || it.iceCandidateType() == "relay") }
}

private fun String.iceCandidateType(): String =
    substringAfter(" typ ", "unknown").substringBefore(' ').lowercase()

private fun String.iceCredentials() = lineSequence().filter { it.startsWith("a=ice-ufrag:") }.toSet()
