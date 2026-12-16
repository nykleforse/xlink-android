package com.example.p2pcodec2

import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

class CloudMessageSyncPolicyTest {
    @Test
    fun reconciliationConsumesAllPagesWithoutSkippingTheCursorBoundary() = runBlocking {
        val requests = mutableListOf<String?>()
        val consumed = mutableListOf<String>()
        val coordinator = CloudMessageSyncCoordinator<String, String>(
            fetchPage = { cursor ->
                requests += cursor
                when (cursor) {
                    null -> CloudMessageSyncPage(listOf("message-1", "message-2"), "message-2")
                    "message-2" -> CloudMessageSyncPage(listOf("message-3"), null)
                    else -> error("unexpected cursor: $cursor")
                }
            },
            consume = consumed::add
        )

        coordinator.sync()

        assertEquals(listOf(null, "message-2"), requests)
        assertEquals(listOf("message-1", "message-2", "message-3"), consumed)
    }

    @Test
    fun temporaryNetworkFailureIsRetryableByTheNextReconciliation() = runBlocking {
        val attempts = AtomicInteger(0)
        val consumed = mutableListOf<String>()
        val coordinator = CloudMessageSyncCoordinator<String, String>(
            fetchPage = {
                if (attempts.getAndIncrement() == 0) error("temporary network failure")
                CloudMessageSyncPage(listOf("message-1"), null)
            },
            consume = consumed::add
        )

        assertThrows(IllegalStateException::class.java) { runBlocking { coordinator.sync() } }
        coordinator.sync()

        assertEquals(listOf("message-1"), consumed)
        assertEquals(2, attempts.get())
    }

    @Test
    fun aRepeatedPageCursorIsRejectedInsteadOfLoopingForever() = runBlocking {
        val coordinator = CloudMessageSyncCoordinator<String, String>(
            fetchPage = { CloudMessageSyncPage(listOf("message-1"), "same") },
            consume = {}
        )

        var failure: IllegalStateException? = null
        try {
            coordinator.sync()
        } catch (error: IllegalStateException) {
            failure = error
        }
        assertEquals(IllegalStateException::class.java, failure?.javaClass)
    }
}
