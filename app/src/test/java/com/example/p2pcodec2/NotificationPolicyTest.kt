package com.example.p2pcodec2

import java.util.concurrent.CyclicBarrier
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit.SECONDS
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class NotificationPolicyTest {
    @Test
    fun foregroundRequiresAStartedOwnerInThisProcess() {
        val firstProcess = NotificationForegroundTracker()
        val oldActivity = Any()
        val newActivity = Any()
        assertFalse(firstProcess.isForeground())

        firstProcess.onStarted(oldActivity)
        firstProcess.onStarted(oldActivity)
        assertTrue(firstProcess.isForeground())
        assertFalse(NotificationForegroundTracker().isForeground())

        firstProcess.onStarted(newActivity)
        firstProcess.onStopped(oldActivity)
        assertTrue(firstProcess.isForeground())
        firstProcess.onStopped(newActivity)
        assertFalse(firstProcess.isForeground())
    }

    @Test
    fun duplicateAfterUnlockPersistsOriginalTimestampAndSurvivesRestart() {
        val history = History()
        assertTrue(history.deliver("first"))
        assertFalse(history.deliver("first"))
        assertTrue(history.deliver("second"))
        assertEquals(emptyMap<String, Long>(), history.encrypted)

        history.available = true
        history.wall += 500
        history.elapsed += 500
        assertFalse(history.deliver("first"))
        assertEquals(mapOf("first" to 1_000L), history.encrypted)

        history.restart()
        assertFalse(history.deliver("first"))
        assertTrue(history.deliver("third"))
        assertEquals(setOf("first", "third"), history.encrypted.keys)
        assertEquals(listOf("first", "second", "third"), history.posted)
    }

    @Test
    fun failedPromotionIsRetriedOnTheNextDuplicate() {
        val history = History()
        assertTrue(history.deliver("message"))
        history.available = true
        history.writeSucceeds = false
        assertFalse(history.deliver("message"))
        assertTrue(history.encrypted.isEmpty())
        history.writeSucceeds = true
        assertFalse(history.deliver("message"))
        history.restart()
        assertFalse(history.deliver("message"))
        assertEquals(listOf("message"), history.posted)
    }

    @Test
    fun distinctCreationEventsForTheSameDocumentCanEachNotify() {
        val history = History().apply { available = true }
        assertTrue(history.deliver("document"))
        assertFalse(history.deliver("document", eventId = " "))
        assertTrue(history.deliver("document", eventId = "created"))
        assertFalse(history.deliver("document", eventId = "created"))
        history.restart()
        assertFalse(history.deliver("document", eventId = "created"))
        assertTrue(history.deliver("document", eventId = "recreated"))
        assertFalse(history.deliver("document", eventId = "recreated"))
        assertEquals(List(3) { "document" }, history.posted)
    }

    @Test
    fun aDurableHitAfterRestartStillSuppressesDuplicatesDuringAnOutage() {
        val history = History().apply { available = true }
        assertTrue(history.deliver("persisted"))
        history.restart()
        assertFalse(history.deliver("persisted"))

        history.available = false
        assertFalse(history.deliver("persisted"))
        assertEquals(listOf("persisted"), history.posted)
    }

    @Test
    fun memoryExpiresByElapsedTimeAndEncryptedHistoryExpiresByWallTime() {
        val history = History().apply { available = true }
        assertTrue(history.deliver("persisted"))
        history.available = false
        assertTrue(history.deliver("memory-only"))

        val retention = 8 * 24 * 60 * 60 * 1000L
        history.elapsed += retention
        assertFalse(history.deliver("memory-only"))
        history.elapsed++
        assertTrue(history.deliver("memory-only"))

        history.available = true
        history.restart()
        history.wall += retention
        assertFalse(history.deliver("persisted"))
        history.wall++
        history.elapsed++
        assertTrue(history.deliver("persisted"))
    }

    @Test
    fun memoryEvictsOldestEntriesAndMissingIdsCanStillPost() {
        val history = History()
        repeat(513) { assertTrue(history.deliver("message-$it")) }
        assertFalse(history.deliver("message-512"))
        assertTrue(history.deliver("message-0"))
        assertTrue(history.deliver(""))
        assertTrue(history.deliver(""))
    }

    @Test
    fun failedPostCanBeRetried() {
        val history = History().apply { available = true }
        val deduplicator = MessageNotificationDeduplicator()
        val attempt = runCatching {
            deduplicator.postIfNew("failed", history.elapsed, history.wall, { history.encrypted }, {
                history.encrypted = it
                true
            }) { error("post failed") }
        }
        assertTrue(attempt.isFailure)
        assertTrue(deduplicator.postIfNew("failed", history.elapsed, history.wall, { history.encrypted }, { true }) {})
    }

    @Test
    fun concurrentRetriesWithoutEncryptedHistoryOnlyPostOnce() {
        val history = History()
        val start = CyclicBarrier(2)
        val executor = Executors.newFixedThreadPool(2)
        try {
            val attempts = List(2) {
                executor.submit<Boolean> {
                    start.await(5, SECONDS)
                    history.deliver("same-id")
                }
            }
            assertEquals(1, attempts.count { it.get(5, SECONDS) })
            assertEquals(listOf("same-id"), history.posted)
        } finally {
            executor.shutdownNow()
        }
    }

    private class History {
        private var deduplicator = MessageNotificationDeduplicator()
        var available = false
        var writeSucceeds = true
        var elapsed = 0L
        var wall = 1_000L
        var encrypted = emptyMap<String, Long>()
        val posted = mutableListOf<String>()

        fun restart() {
            deduplicator = MessageNotificationDeduplicator()
        }

        fun deliver(id: String, eventId: String? = null): Boolean = deduplicator.postIfNew(
            key = messageNotificationKey(eventId, id),
            elapsedMillis = elapsed,
            wallMillis = wall,
            readEncrypted = { if (available) encrypted else null },
            writeEncrypted = {
                if (writeSucceeds) encrypted = it
                writeSucceeds
            },
            post = { posted.add(id) }
        )
    }
}
