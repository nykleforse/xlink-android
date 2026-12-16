package com.example.p2pcodec2

import java.util.Collections
import java.util.IdentityHashMap

internal fun notificationChatId(senderId: String, groupId: String?): String =
    groupId?.takeIf { it.isNotBlank() } ?: senderId

internal fun shouldDisplayMessageNotification(messageId: String, seenIds: Collection<String>): Boolean =
    messageId.isNotBlank() && messageId !in seenIds

// Firestore document IDs cannot contain '/', so event keys cannot collide with legacy keys.
internal fun messageNotificationKey(notificationEventId: String?, messageId: String): String =
    notificationEventId?.takeIf { it.isNotBlank() }?.let { "event/$it" } ?: messageId

internal open class NotificationForegroundTracker {
    private val startedOwners = Collections.newSetFromMap(IdentityHashMap<Any, Boolean>())

    @Synchronized
    fun onStarted(owner: Any) {
        startedOwners.add(owner)
    }

    @Synchronized
    fun onStopped(owner: Any) {
        startedOwners.remove(owner)
    }

    @Synchronized
    fun isForeground(): Boolean = startedOwners.isNotEmpty()
}

internal object NotificationForegroundState : NotificationForegroundTracker()

// Backend retries can submit a fresh FCM delivery for the same creation event.
private const val DEDUPE_RETENTION_MS = 8L * 24 * 60 * 60 * 1000
private const val RECENT_MESSAGE_LIMIT = 512

internal class MessageNotificationDeduplicator {
    private data class Seen(val elapsedMillis: Long, val wallMillis: Long, val persisted: Boolean)

    private val recentlySeen = LinkedHashMap<String, Seen>()

    @Synchronized
    fun postIfNew(
        key: String,
        elapsedMillis: Long,
        wallMillis: Long,
        readEncrypted: () -> Map<String, Long>?,
        writeEncrypted: (Map<String, Long>) -> Boolean,
        post: () -> Unit
    ): Boolean {
        // Legacy payloads without a document ID still display.
        if (key.isBlank()) {
            post()
            return true
        }
        recentlySeen.values.removeAll { it.elapsedMillis < elapsedMillis - DEDUPE_RETENTION_MS }
        val recent = recentlySeen[key]
        if (recent?.persisted == true) return false

        val active = readEncrypted()?.filterValues { it > 0L && it >= wallMillis - DEDUPE_RETENTION_MS }
        val seenAt = active?.get(key)
        if (recent != null) {
            // Retry the write even if a failed commit changed the preferences' in-memory view.
            val originalWallMillis = minOf(recent.wallMillis, seenAt ?: recent.wallMillis)
            if (active != null && writeEncrypted(active + (key to originalWallMillis))) {
                remember(key, recent.copy(persisted = true))
            }
            return false
        }
        if (seenAt != null) {
            val age = (wallMillis - seenAt).coerceAtLeast(0L)
            remember(key, Seen(elapsedMillis - age, seenAt, persisted = true))
            return false
        }

        post()
        // Record a successful post even when encrypted storage is unavailable.
        val posted = Seen(elapsedMillis, wallMillis, persisted = false)
        remember(key, posted)
        if (active != null && writeEncrypted(active + (key to wallMillis))) {
            remember(key, posted.copy(persisted = true))
        }
        return true
    }

    private fun remember(key: String, seen: Seen) {
        recentlySeen[key] = seen
        if (recentlySeen.size > RECENT_MESSAGE_LIMIT) {
            recentlySeen.remove(recentlySeen.keys.first())
        }
    }
}
