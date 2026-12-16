package com.example.p2pcodec2

internal enum class IdentityNetworkTransition { NONE, ATTACH, DETACH }

/** Opaque capability for one exact active identity-network generation. */
internal data class IdentityNetworkLease internal constructor(internal val generation: Long)

/** Lease plus immutable owner id (call session, transfer, or channel session). */
internal data class IdentityOperationOwner(
    val lease: IdentityNetworkLease,
    val operationId: String
) {
    fun isValid(lifecycle: IdentityNetworkLifecycle, currentOperationId: String?): Boolean =
        lifecycle.isValid(lease) && operationId == currentOperationId
}

/** Pure exact-once gate for every identity-dependent network surface. */
internal class IdentityNetworkLifecycle {
    private val lock = Any()
    private var active = false
    private var generation = 0L

    val isActive: Boolean
        get() = synchronized(lock) { active }

    fun update(ready: Boolean): IdentityNetworkTransition = synchronized(lock) {
        when {
            ready && !active -> {
                generation += 1
                active = true
                IdentityNetworkTransition.ATTACH
            }
            !ready && active -> {
                active = false
                generation += 1
                IdentityNetworkTransition.DETACH
            }
            else -> IdentityNetworkTransition.NONE
        }
    }

    fun reset(): IdentityNetworkTransition = update(false)

    fun capture(): IdentityNetworkLease? = synchronized(lock) {
        if (active) IdentityNetworkLease(generation) else null
    }

    fun isValid(lease: IdentityNetworkLease?): Boolean = synchronized(lock) {
        lease != null && active && lease.generation == generation
    }

    fun allowsSensitiveInbound(): Boolean = isActive
    fun allowsReceiptWrite(): Boolean = isActive
    fun allowsIdentityPublication(): Boolean = isActive
}
