package com.example.p2pcodec2

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withTimeout

internal fun interface TurnCredentialFetcher {
    suspend fun fetch(): Map<*, *>
}

internal data class TurnCredentialBundle(
    val urls: List<String>,
    val username: String,
    val credential: String,
    val expiresAtEpochMillis: Long
)

internal sealed interface TurnCredentialResult {
    data class RelayAvailable(val bundle: TurnCredentialBundle) : TurnCredentialResult
    data class RelayUnavailable(val reason: String) : TurnCredentialResult
}

/** Memory-only, single-flight source for short-lived TURN credentials. */
internal class TurnCredentialProvider(
    private val fetcher: TurnCredentialFetcher,
    private val clock: () -> Long = System::currentTimeMillis,
    private val fetchTimeoutMillis: Long = MAX_FETCH_TIMEOUT_MS
) {
    private data class Flight(
        val generation: Long,
        val scopeKey: Long,
        val result: CompletableDeferred<TurnCredentialResult>
    )

    private data class CachedBundle(
        val generation: Long,
        val scopeKey: Long,
        val bundle: TurnCredentialBundle
    )

    private val lock = Any()
    private var generation = 0L
    private var cached: CachedBundle? = null
    private var inFlight: Flight? = null

    init {
        require(fetchTimeoutMillis in 1..MAX_FETCH_TIMEOUT_MS)
    }

    fun invalidate() {
        val obsolete = synchronized(lock) {
            generation += 1
            cached = null
            inFlight.also { inFlight = null }
        }
        obsolete?.result?.complete(invalidatedResult())
    }

    suspend fun acquire(scopeKey: Long, replacing: TurnCredentialBundle? = null): TurnCredentialResult {
        require(scopeKey > 0L)
        val now = clock()
        synchronized(lock) {
            val usable = cached?.takeIf {
                it.generation == generation &&
                    it.scopeKey == scopeKey &&
                    isUsable(it.bundle, now)
            }
            if (usable != null && usable.bundle != replacing) return TurnCredentialResult.RelayAvailable(usable.bundle)
            if (usable == null) cached = null
        }

        var obsolete: Flight? = null
        val (flight, leader) = synchronized(lock) {
            val existing = inFlight
            if (existing != null &&
                existing.generation == generation &&
                existing.scopeKey == scopeKey
            ) {
                existing to false
            } else {
                obsolete = existing
                Flight(generation, scopeKey, CompletableDeferred()).also { inFlight = it } to true
            }
        }
        obsolete?.result?.complete(invalidatedResult())
        if (!leader) return flight.result.await()

        val result = try {
            validate(withTimeout(fetchTimeoutMillis) { fetcher.fetch() }, clock())
        } catch (_: TimeoutCancellationException) {
            TurnCredentialResult.RelayUnavailable("TURN credential request timed out")
        } catch (cancelled: CancellationException) {
            finish(flight, TurnCredentialResult.RelayUnavailable("TURN credential request cancelled"))
            throw cancelled
        } catch (_: Exception) {
            TurnCredentialResult.RelayUnavailable("TURN credential service unavailable")
        }
        return finish(flight, result)
    }

    /** Run in the connection's job, on the dispatcher that owns the connection. */
    suspend fun maintain(
        scopeKey: Long,
        initial: TurnCredentialResult,
        isCurrent: () -> Boolean,
        apply: suspend (TurnCredentialBundle) -> Boolean,
        sleep: suspend (Long) -> Unit = { delay(it) }
    ) {
        val context = currentCoroutineContext()
        var installed = (initial as? TurnCredentialResult.RelayAvailable)?.bundle
        var retryMillis = MIN_RETRY_MS

        fun renewalDelay(bundle: TurnCredentialBundle?): Long {
            val remaining = bundle?.let { (it.expiresAtEpochMillis - clock()).coerceAtLeast(0L) }
                ?: return MIN_RETRY_MS
            return remaining - minOf(remaining / 2, MAX_RENEW_AHEAD_MS)
        }

        var waitMillis = renewalDelay(installed)
        while (isCurrent()) {
            sleep(waitMillis)
            context.ensureActive()
            if (!isCurrent()) return
            val next = (acquire(scopeKey, replacing = installed) as? TurnCredentialResult.RelayAvailable)?.bundle
            context.ensureActive()
            if (!isCurrent()) return
            if (next != null && next != installed && apply(next)) {
                installed = next
                retryMillis = MIN_RETRY_MS
                waitMillis = renewalDelay(next).coerceAtLeast(MIN_RETRY_MS)
            } else {
                waitMillis = retryMillis
                retryMillis = (retryMillis * 2).coerceAtMost(MAX_RETRY_MS)
            }
        }
    }

    private fun finish(flight: Flight, result: TurnCredentialResult): TurnCredentialResult {
        val published = synchronized(lock) {
            if (generation != flight.generation || inFlight !== flight) {
                invalidatedResult()
            } else {
                if (result is TurnCredentialResult.RelayAvailable) {
                    cached = CachedBundle(flight.generation, flight.scopeKey, result.bundle)
                }
                inFlight = null
                result
            }
        }
        flight.result.complete(published)
        return published
    }

    private fun invalidatedResult(): TurnCredentialResult.RelayUnavailable =
        TurnCredentialResult.RelayUnavailable("TURN credential request invalidated")

    private fun validate(raw: Map<*, *>, now: Long): TurnCredentialResult {
        val rawUrls = raw["urls"] as? List<*>
            ?: return TurnCredentialResult.RelayUnavailable("invalid TURN urls")
        if (rawUrls.any { it !is String }) {
            return TurnCredentialResult.RelayUnavailable("invalid TURN urls")
        }
        val urls = rawUrls.filterIsInstance<String>().map(String::trim).distinct()
        val username = (raw["username"] as? String)?.trim().orEmpty()
        val credential = (raw["credential"] as? String).orEmpty()
        val expiresAt = (raw["expiresAt"] as? Number)?.toLong() ?: 0L

        val invalid = when {
            urls.isEmpty() || urls.size > MAX_URLS -> "invalid TURN urls"
            urls.any { !isValidTurnUrl(it) } -> "invalid TURN url"
            username.isEmpty() || username.length > MAX_USERNAME_LENGTH -> "invalid TURN username"
            credential.isEmpty() || credential.length > MAX_CREDENTIAL_LENGTH -> "invalid TURN credential"
            expiresAt - now < MIN_REMAINING_TTL_MS -> "TURN credentials expire too soon"
            expiresAt - now > MAX_TTL_MS -> "TURN credentials TTL too long"
            else -> null
        }
        if (invalid != null) return TurnCredentialResult.RelayUnavailable(invalid)
        return TurnCredentialResult.RelayAvailable(
            TurnCredentialBundle(urls, username, credential, expiresAt)
        )
    }

    private fun isUsable(bundle: TurnCredentialBundle, now: Long): Boolean =
        bundle.expiresAtEpochMillis - now >= MIN_REMAINING_TTL_MS

    private fun isValidTurnUrl(url: String): Boolean {
        if (url.isEmpty() || url.length > MAX_URL_LENGTH || url.any(Char::isWhitespace)) return false
        val schemeEnd = url.indexOf(':')
        if (schemeEnd <= 0) return false
        val scheme = url.substring(0, schemeEnd)
        if (scheme != "turn" && scheme != "turns") return false
        val remainder = url.substring(schemeEnd + 1)
        val endpoint = remainder.substringBefore('?')
        if (endpoint.isEmpty() || endpoint.any { it == '/' || it == '#' || it == '@' }) return false
        val query = remainder.substringAfter('?', missingDelimiterValue = "")
        if ('?' in remainder && query !in setOf("transport=udp", "transport=tcp")) return false
        return true
    }

    private companion object {
        const val MAX_FETCH_TIMEOUT_MS = 5_000L
        const val MIN_REMAINING_TTL_MS = 30_000L
        const val MAX_RENEW_AHEAD_MS = 60_000L
        const val MIN_RETRY_MS = 10_000L
        const val MAX_RETRY_MS = 60_000L
        const val MAX_TTL_MS = 60L * 60L * 1_000L
        const val MAX_URLS = 8
        const val MAX_URL_LENGTH = 512
        const val MAX_USERNAME_LENGTH = 256
        const val MAX_CREDENTIAL_LENGTH = 512
    }
}
