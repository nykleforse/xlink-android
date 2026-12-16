package com.example.p2pcodec2

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.yield
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.atomic.AtomicInteger

class TurnCredentialProviderTest {
    @Test
    fun activeConnectionRenewsBeforeExpiryAndSharesNewBundleWithSetup() = runBlocking {
        var now = 1_000_000L
        var current = true
        val fetchTimes = mutableListOf<Long>()
        val provider = TurnCredentialProvider(TurnCredentialFetcher {
            fetchTimes += now
            validPayload(now + 60_000L)
        }, clock = { now })
        val initial = provider.acquire(1L)
        val applied = mutableListOf<TurnCredentialBundle>()

        provider.maintain(1L, initial, { current }, apply = {
            applied += it
            assertEquals(TurnCredentialResult.RelayAvailable(it), provider.acquire(1L))
            current = false
            true
        }, sleep = { now += it })

        assertEquals(listOf(1_000_000L, 1_030_000L), fetchTimes)
        assertEquals(1_090_000L, applied.single().expiresAtEpochMillis)
    }

    @Test
    fun longLivedCredentialsAreRenewedSixtySecondsBeforeExpiry() = runBlocking {
        var now = 1_000_000L
        var current = true
        val waits = mutableListOf<Long>()
        val provider = TurnCredentialProvider(TurnCredentialFetcher { validPayload(now + 600_000L) }, clock = { now })
        provider.maintain(1L, provider.acquire(1L), { current }, apply = {
            current = false
            true
        }, sleep = { waits += it; now += it })

        assertEquals(listOf(540_000L), waits)
    }

    @Test
    fun renewalAndApplyFailuresBackOffAndRecoverWithoutDroppingCurrentBundle() = runBlocking {
        var now = 1_000_000L
        var current = true
        var fetches = 0
        val waits = mutableListOf<Long>()
        val provider = TurnCredentialProvider(TurnCredentialFetcher {
            when (++fetches) {
                2, 3 -> error("temporarily unavailable")
                else -> validPayload(now + 120_000L)
            }
        }, clock = { now })
        val initial = provider.acquire(1L)
        val attempts = mutableListOf<TurnCredentialBundle>()

        provider.maintain(1L, initial, { current }, apply = {
            attempts += it
            if (attempts.size == 2) current = false
            attempts.size == 2
        }, sleep = { waits += it; now += it })

        assertEquals(listOf(60_000L, 10_000L, 20_000L, 40_000L), waits)
        assertEquals(4, fetches)
        assertEquals(attempts.first(), attempts.last())
    }

    @Test
    fun invalidOwnerDoesNotApplyBundleFetchedAfterIdentityChanges() = runBlocking {
        var current = true
        var applied = false
        val provider = TurnCredentialProvider(TurnCredentialFetcher {
            current = false
            validPayload(1_120_000L)
        }, clock = { 1_000_000L })

        provider.maintain(1L, TurnCredentialResult.RelayUnavailable("initial"), { current },
            apply = { applied = true; true }, sleep = {})

        assertTrue(!applied)
    }

    @Test
    fun cancelledConnectionDoesNotApplyAnInFlightRenewal() = runBlocking {
        val fetching = CompletableDeferred<Unit>()
        var applied = false
        val provider = TurnCredentialProvider(TurnCredentialFetcher {
            fetching.complete(Unit)
            awaitCancellation()
        })

        val renewal = launch {
            provider.maintain(1L, TurnCredentialResult.RelayUnavailable("initial"), { true },
                apply = { applied = true; true }, sleep = {})
        }
        fetching.await()
        renewal.cancelAndJoin()

        assertTrue(!applied)
    }

    @Test
    fun validBundleIsCachedOnlyWhileUsable() = runBlocking {
        var now = 1_000_000L
        val fetches = AtomicInteger()
        val provider = TurnCredentialProvider(
            fetcher = TurnCredentialFetcher {
                val count = fetches.incrementAndGet()
                validPayload(now + if (count == 1) 90_000L else 120_000L)
            },
            clock = { now }
        )

        assertTrue(provider.acquire(1L) is TurnCredentialResult.RelayAvailable)
        now += 40_000L
        assertTrue(provider.acquire(1L) is TurnCredentialResult.RelayAvailable)
        assertEquals(1, fetches.get())
        now += 21_000L
        assertTrue(provider.acquire(1L) is TurnCredentialResult.RelayAvailable)
        assertEquals(2, fetches.get())
    }

    @Test
    fun concurrentRequestsShareSingleFetch() = runBlocking {
        val gate = CompletableDeferred<Unit>()
        val fetches = AtomicInteger()
        val provider = TurnCredentialProvider(TurnCredentialFetcher {
            fetches.incrementAndGet()
            gate.await()
            validPayload(1_120_000L)
        }, clock = { 1_000_000L })

        val first = async { provider.acquire(1L) }
        val second = async { provider.acquire(1L) }
        gate.complete(Unit)

        assertTrue(first.await() is TurnCredentialResult.RelayAvailable)
        assertTrue(second.await() is TurnCredentialResult.RelayAvailable)
        assertEquals(1, fetches.get())
    }

    @Test
    fun rejectsExpiredExcessiveTtlAndNonTurnUrls() = runBlocking {
        val cases = listOf(
            validPayload(1_020_000L),
            validPayload(1_000_000L + 3_600_001L),
            validPayload(1_120_000L).toMutableMap().apply { put("urls", listOf("https://evil.test")) },
            validPayload(1_120_000L).toMutableMap().apply { put("urls", listOf("turn:")) },
            validPayload(1_120_000L).toMutableMap().apply { put("urls", listOf("turn:relay.test?transport=evil")) },
            validPayload(1_120_000L).toMutableMap().apply { put("urls", listOf("turn:relay.test", 7)) }
        )

        cases.forEach { payload ->
            val result = TurnCredentialProvider(
                TurnCredentialFetcher { payload },
                clock = { 1_000_000L }
            ).acquire(1L)
            assertTrue(result is TurnCredentialResult.RelayUnavailable)
        }
    }

    @Test
    fun fetchFailureHasExplicitRelayUnavailableOutcome() = runBlocking {
        val result = TurnCredentialProvider(
            TurnCredentialFetcher { error("backend offline") },
            clock = { 1_000_000L }
        ).acquire(1L)

        assertEquals(
            "TURN credential service unavailable",
            (result as TurnCredentialResult.RelayUnavailable).reason
        )
    }

    @Test
    fun invalidationClearsCachedCredentialBundle() = runBlocking {
        val fetches = AtomicInteger()
        val provider = TurnCredentialProvider(TurnCredentialFetcher {
            val fetch = fetches.incrementAndGet()
            validPayload(1_120_000L + fetch)
        }, clock = { 1_000_000L })

        assertTrue(provider.acquire(1L) is TurnCredentialResult.RelayAvailable)
        provider.invalidate()
        assertTrue(provider.acquire(2L) is TurnCredentialResult.RelayAvailable)
        assertEquals(2, fetches.get())
    }

    @Test
    fun oldInFlightCannotJoinOrPopulateNewIdentityGeneration() = runBlocking {
        val firstStarted = CompletableDeferred<Unit>()
        val releaseFirst = CompletableDeferred<Unit>()
        val fetches = AtomicInteger()
        val provider = TurnCredentialProvider(TurnCredentialFetcher {
            when (fetches.incrementAndGet()) {
                1 -> {
                    firstStarted.complete(Unit)
                    releaseFirst.await()
                    validPayload(1_120_001L)
                }
                else -> validPayload(1_120_002L)
            }
        }, clock = { 1_000_000L })

        val oldLeader = async { provider.acquire(1L) }
        firstStarted.await()
        val oldFollower = async { provider.acquire(1L) }
        yield()
        provider.invalidate()

        assertTrue(oldFollower.await() is TurnCredentialResult.RelayUnavailable)
        val fresh = provider.acquire(2L)
        assertTrue(fresh is TurnCredentialResult.RelayAvailable)
        assertEquals(2, fetches.get())

        releaseFirst.complete(Unit)
        assertTrue(oldLeader.await() is TurnCredentialResult.RelayUnavailable)
        assertTrue(provider.acquire(2L) is TurnCredentialResult.RelayAvailable)
        assertEquals(2, fetches.get())
    }

    @Test
    fun staleScopeStartedAfterResetCannotPopulateOrJoinNewScope() = runBlocking {
        val staleStarted = CompletableDeferred<Unit>()
        val releaseStale = CompletableDeferred<Unit>()
        val fetches = AtomicInteger()
        val provider = TurnCredentialProvider(TurnCredentialFetcher {
            when (fetches.incrementAndGet()) {
                1 -> {
                    staleStarted.complete(Unit)
                    releaseStale.await()
                    validPayload(1_120_001L)
                }
                else -> validPayload(1_120_002L)
            }
        }, clock = { 1_000_000L })

        provider.invalidate()
        val stale = async { provider.acquire(1L) }
        staleStarted.await()

        val fresh = provider.acquire(2L)
        assertTrue(fresh is TurnCredentialResult.RelayAvailable)
        assertEquals(2, fetches.get())

        releaseStale.complete(Unit)
        assertTrue(stale.await() is TurnCredentialResult.RelayUnavailable)
        assertTrue(provider.acquire(2L) is TurnCredentialResult.RelayAvailable)
        assertEquals(2, fetches.get())
    }

    @Test
    fun hungFetchTimesOutToRelayUnavailable() = runBlocking {
        val provider = TurnCredentialProvider(
            fetcher = TurnCredentialFetcher { awaitCancellation() },
            clock = { 1_000_000L },
            fetchTimeoutMillis = 25L
        )

        assertEquals(
            "TURN credential request timed out",
            (provider.acquire(1L) as TurnCredentialResult.RelayUnavailable).reason
        )
    }

    private fun validPayload(expiresAt: Long): Map<String, Any> = mapOf(
        "urls" to listOf("turn:relay.example.test:3478", "turns:relay.example.test:5349"),
        "username" to "1700000000:user",
        "credential" to "secret",
        "expiresAt" to expiresAt
    )
}
