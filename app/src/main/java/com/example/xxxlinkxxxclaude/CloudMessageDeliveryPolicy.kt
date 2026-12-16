package com.example.p2pcodec2

import java.util.Collections
import java.util.concurrent.ConcurrentHashMap

internal fun canonicalCloudMessageId(documentId: String, localId: String, groupId: String?): String =
    if (groupId.isNullOrBlank()) documentId else documentId.removeSuffix("-$localId")

internal fun shouldProcessRetainedMessage(isPersistedLocally: Boolean): Boolean =
    !isPersistedLocally

internal fun shouldAcknowledgeCloudMessage(localPersistenceSucceeded: Boolean): Boolean =
    localPersistenceSucceeded

internal fun cloudMessageDeletionRecorded(
    documentId: String,
    canonicalMessageId: String,
    deletedIds: Collection<String>
): Boolean = documentId in deletedIds || canonicalMessageId in deletedIds

internal fun activeCloudMessageDeletionTombstones(
    existing: Map<String, Long>,
    nowMillis: Long,
    retentionMillis: Long
): Map<String, Long> {
    require(retentionMillis > 0)
    val cutoff = nowMillis - retentionMillis
    return existing.filter { (id, timestamp) -> id.isNotBlank() && timestamp >= cutoff }
}

internal fun recordCloudMessageDeletionTombstones(
    existing: Map<String, Long>,
    additions: Collection<String>,
    nowMillis: Long,
    retentionMillis: Long
): Map<String, Long> {
    val updated = activeCloudMessageDeletionTombstones(existing, nowMillis, retentionMillis).toMutableMap()
    additions.filter { it.isNotBlank() }.forEach { updated[it] = nowMillis }
    return updated
}

internal fun receiptStatusMessageId(receiptDocumentId: String, canonicalMessageId: String?): String =
    canonicalMessageId?.takeIf { it.isNotBlank() } ?: receiptDocumentId

internal class InFlightMessageDeduplicator {
    private val ids = Collections.newSetFromMap(ConcurrentHashMap<String, Boolean>())

    fun tryStart(id: String): Boolean = ids.add(id)

    fun finish(id: String) {
        ids.remove(id)
    }
}
