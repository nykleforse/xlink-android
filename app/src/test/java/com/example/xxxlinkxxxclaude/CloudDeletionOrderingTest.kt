package com.example.p2pcodec2

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CloudDeletionOrderingTest {
    @Test
    fun failedTombstoneCommitKeepsHistoryAndSuccessfulRetryPreventsRedelivery() {
        val history = mutableSetOf("message-1", "message-2")
        val tombstones = mutableSetOf<String>()
        var canCommit = false
        val persist: (Collection<String>) -> Boolean = { ids ->
            if (canCommit) tombstones.addAll(ids)
            canCommit
        }
        val delete = {
            assertEquals(history, tombstones)
            history.clear()
        }

        assertFalse(deleteWithCloudTombstones(history, persist, delete))
        assertEquals(setOf("message-1", "message-2"), history)
        assertTrue(tombstones.isEmpty())

        canCommit = true
        assertTrue(deleteWithCloudTombstones(history, persist, delete))
        listOf("message-1", "message-2").forEach { id ->
            if (!cloudMessageDeletionRecorded("$id-recipient", id, tombstones)) history.add(id)
        }
        assertTrue(history.isEmpty())
    }

    @Test
    fun legacyEntryWithoutIdCanBeRemovedWithoutGuessingATombstone() {
        var deleted = false
        assertTrue(deleteWithCloudTombstones(emptyList(), { error("No ID to persist") }) {
            deleted = true
        })
        assertTrue(deleted)
    }
}
