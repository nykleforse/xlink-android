package com.example.p2pcodec2

internal enum class UpdateCheckKind { STABLE, BETA, AUTO }
internal enum class UpdateOperationPhase { DISCOVERY, OFFERED, DOWNLOADING, HANDOFF }

internal object UpdatePreflight {
    fun isEnabled(publicKeyBase64: String): Boolean = publicKeyBase64.isNotBlank()
}

/** One owner spans discovery, user decision, download, verification and handoff. */
internal class UpdateJobGate {
    private var activeOwner: Any? = null
    private var activeKind: UpdateCheckKind? = null
    private var phase: UpdateOperationPhase? = null

    @Synchronized
    fun tryAcquire(owner: Any, kind: UpdateCheckKind): Boolean {
        if (activeOwner != null) return false
        activeOwner = owner
        activeKind = kind
        phase = UpdateOperationPhase.DISCOVERY
        return true
    }

    @Synchronized
    fun transition(owner: Any, next: UpdateOperationPhase): Boolean {
        if (activeOwner !== owner) return false
        val current = phase ?: return false
        if (next.ordinal < current.ordinal) return false
        phase = next
        return true
    }

    @Synchronized
    fun isOwner(owner: Any): Boolean = activeOwner === owner

    @Synchronized
    fun isBusy(): Boolean = activeOwner != null

    @Synchronized
    fun kind(owner: Any): UpdateCheckKind? = if (activeOwner === owner) activeKind else null

    @Synchronized
    fun release(owner: Any): Boolean {
        if (activeOwner !== owner) return false
        activeOwner = null
        activeKind = null
        phase = null
        return true
    }
}
