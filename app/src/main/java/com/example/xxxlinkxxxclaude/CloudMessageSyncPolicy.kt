package com.example.p2pcodec2

/** One page returned by a retained cloud-message reconciliation query. */
internal data class CloudMessageSyncPage<T, C>(
    val items: List<T>,
    val nextCursor: C?
)

/**
 * Reads every retained inbox page and hands each document to the idempotent
 * message processor. A failed page is allowed to escape so the caller can
 * retry the whole reconciliation on the next network tick.
 */
internal class CloudMessageSyncCoordinator<T, C>(
    private val fetchPage: suspend (C?) -> CloudMessageSyncPage<T, C>,
    private val consume: (T) -> Unit
) {
    suspend fun sync() {
        var cursor: C? = null
        val visitedCursors = mutableSetOf<C>()
        while (true) {
            val page = fetchPage(cursor)
            page.items.forEach(consume)
            val next = page.nextCursor ?: return
            check(visitedCursors.add(next)) { "Cloud message sync cursor did not advance" }
            cursor = next
        }
    }
}
