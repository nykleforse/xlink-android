package com.example.p2pcodec2

import java.util.concurrent.ConcurrentHashMap

/** Each release is tied to an acquisition, including when a deferred callback runs inline. */
internal class CloudWorkGate<K : Any> {
    private val owners = ConcurrentHashMap<K, Any>()

    fun acquire(key: K): (() -> Unit)? {
        val owner = Any()
        if (owners.putIfAbsent(key, owner) != null) return null
        return { owners.remove(key, owner) }
    }
}

internal fun <C> nextDeliveryPageCursor(size: Int, limit: Int, last: C?): C? =
    last?.takeIf { size == limit }

internal fun deleteWithCloudTombstones(
    messageIds: Collection<String>,
    persistTombstones: (Collection<String>) -> Boolean,
    delete: () -> Unit
): Boolean {
    val ids = messageIds.filter(String::isNotBlank)
    if (ids.isNotEmpty() && !persistTombstones(ids)) return false
    delete()
    return true
}

/** Lease-local progress. A periodic ID-ordered pass covers every timestamp type and late insert. */
internal class InboxReconciliation<C>(
    private val overlapMillis: Long,
    private val fullIntervalMillis: Long
) {
    var fullCursor: C? = null
        private set
    private var fullMaximum: Long? = null
    private var fullDueAt = 0L
    private var incrementalDueAt = 0L
    private var highWater: Long? = 0L

    fun fullPageDue(now: Long): Boolean = fullCursor != null || now >= fullDueAt

    fun fullPageSucceeded(next: C?, maximum: Long?, now: Long) {
        fullCursor = next
        fullMaximum = newer(fullMaximum, maximum)
        if (next == null) {
            incrementalSucceeded(fullMaximum)
            fullMaximum = null
            fullDueAt = now + fullIntervalMillis
        }
    }

    fun incrementalFloor(now: Long): Long? =
        highWater?.takeIf { now >= incrementalDueAt }?.let { (it - overlapMillis).coerceAtLeast(0) }

    fun incrementalSucceeded(maximum: Long?) {
        highWater = newer(highWater, maximum)
    }

    fun incrementalFailed(now: Long) {
        incrementalDueAt = now + fullIntervalMillis
    }

    private fun newer(first: Long?, second: Long?): Long? =
        if (first == null || second == null) first ?: second else maxOf(first, second)
}
