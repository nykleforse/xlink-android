package com.example.p2pcodec2

import java.security.KeyPair
import java.security.Signature
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ControlledIdentityMigrationTest {
    private val master = ByteArray(32) { (it * 7 + 11).toByte() }
    private val legacy = LegacyIdentityKeyDeriver().deriveEcKeyPair(master)
    private val portable = PortableIdentityKeyDeriver().materialize(
        PortableIdentityKeyDeriver().deriveMaterial(master)
    )
    private val portableX509 = PortableIdentityKeyDeriver().deriveMaterial(master).canonicalX509

    @Test
    fun missingMasterAndMetadataSelectsLegacyOnlyAfterAuthoritativeDiscovery() = runBlocking {
        val gateway = FakeGateway(DiscoveredIdentityBinding.Missing)
        val result = coordinator(FakeStore(), gateway).migrate(null, "LOCAL001", "uid", legacy)
        assertEquals(IdentityMigrationOutcome.NOT_ELIGIBLE, result.outcome)
        assertEquals(IdentityKeySelection.LEGACY, result.keySelection)
        assertEquals(1, gateway.discoveries)

        val legacyGateway = FakeGateway(DiscoveredIdentityBinding.PublicKey(legacy.public.encoded))
        val legacyResult = coordinator(FakeStore(), legacyGateway)
            .migrate(ByteArray(31), "LOCAL001", "uid", legacy)
        assertEquals(IdentityKeySelection.LEGACY, legacyResult.keySelection)
        assertEquals(1, legacyGateway.discoveries)
    }

    @Test
    fun missingMasterAndMetadataDiscoveryFailureOrForeignBindingNeverSelectsLegacy() = runBlocking {
        val failed = coordinator(
            FakeStore(),
            FakeGateway(DiscoveredIdentityBinding.Missing, throwDiscover = true)
        ).migrate(null, "LOCAL001", "uid", legacy)
        assertEquals(IdentityKeySelection.UNAVAILABLE, failed.keySelection)
        assertEquals(IdentityMigrationOutcome.RETRY, failed.outcome)

        listOf(
            DiscoveredIdentityBinding.PublicKey(portableX509),
            DiscoveredIdentityBinding.Malformed
        ).forEach { binding ->
            val result = coordinator(FakeStore(), FakeGateway(binding))
                .migrate(null, "LOCAL001", "uid", legacy)
            assertEquals(IdentityMigrationState.LEGACY_ACTIVE, result.state)
            assertEquals(IdentityKeySelection.UNAVAILABLE, result.keySelection)
            assertEquals(IdentityMigrationOutcome.LOCKED, result.outcome)
        }
    }

    @Test
    fun missingMasterWithAnyDurableMigrationStateIsUnavailable() = runBlocking {
        for (accountMaster in listOf<ByteArray?>(null, ByteArray(31))) {
            for (state in listOf(
                IdentityMigrationState.DUAL_PROOF_PENDING,
                IdentityMigrationState.DUAL_BOUND,
                IdentityMigrationState.PORTABLE_ACTIVE,
                IdentityMigrationState.LOCKED
            )) {
                val result = coordinator(FakeStore(record = record(state)),
                    FakeGateway(DiscoveredIdentityBinding.Missing))
                    .migrate(accountMaster, "LOCAL001", "uid", legacy)
                assertEquals(state, result.state)
                assertEquals(IdentityKeySelection.UNAVAILABLE, result.keySelection)
                assertEquals(IdentityMigrationOutcome.LOCKED, result.outcome)
            }
        }
    }

    @Test
    fun missingMasterWithLoadedOrForgedLegacyMetadataIsUnavailableWithoutDiscovery() = runBlocking {
        val gateway = FakeGateway(DiscoveredIdentityBinding.PublicKey(legacy.public.encoded))
        val result = coordinator(
            FakeStore(record(IdentityMigrationState.LEGACY_ACTIVE)),
            gateway
        ).migrate(null, "LOCAL001", "uid", legacy)
        assertEquals(IdentityMigrationState.LEGACY_ACTIVE, result.state)
        assertEquals(IdentityKeySelection.UNAVAILABLE, result.keySelection)
        assertEquals(IdentityMigrationOutcome.LOCKED, result.outcome)
        assertEquals(0, gateway.discoveries)
    }

    @Test
    fun missingMasterWithCorruptOrPartialMetadataIsLockedNeverLegacy() = runBlocking {
        val corrupt = IdentityMigrationMetadataPeek.Corrupt(IllegalStateException("torn"))
        val coordinator = coordinator(
            FakeStore(metadataPeek = corrupt),
            FakeGateway(DiscoveredIdentityBinding.Missing)
        )
        val first = coordinator.migrate(null, "LOCAL001", "uid", legacy)
        val second = coordinator.migrate(null, "LOCAL001", "uid", legacy)
        assertEquals(IdentityMigrationState.LOCKED, first.state)
        assertEquals(IdentityKeySelection.UNAVAILABLE, first.keySelection)
        assertEquals(IdentityMigrationOutcome.LOCKED, first.outcome)
        assertEquals(IdentityKeySelection.UNAVAILABLE, second.keySelection)
    }

    @Test
    fun legacyBindingPersistsPendingThenSendsExactDualPossessionProofAndActivates() = runBlocking {
        val store = FakeStore()
        val gateway = FakeGateway(DiscoveredIdentityBinding.PublicKey(legacy.public.encoded))
        val result = coordinator(store, gateway).migrate(master, "LOCAL001", "uid-123", legacy)

        assertEquals(listOf(
            IdentityMigrationState.DUAL_PROOF_PENDING,
            IdentityMigrationState.DUAL_BOUND,
            IdentityMigrationState.PORTABLE_ACTIVE
        ), store.savedStates)
        val request = gateway.requests.single()
        assertArrayEquals(portableX509, request.proposedPublicKey)
        assertTrue(verify(portable, request.signature, request))
        assertTrue(verify(legacy, checkNotNull(request.previousSignature), request))
        assertEquals(IdentityKeySelection.PORTABLE, result.keySelection)
        assertEquals(IdentityMigrationOutcome.STABLE, result.outcome)
    }

    @Test
    fun authoritativeMissingBindingUsesPortableOnlyWithoutPreviousSignature() = runBlocking {
        val gateway = FakeGateway(DiscoveredIdentityBinding.Missing)
        val result = coordinator(FakeStore(), gateway).migrate(master, "LOCAL001", "uid", legacy)
        assertNull(gateway.requests.single().previousSignature)
        assertArrayEquals(portableX509, gateway.requests.single().proposedPublicKey)
        assertEquals(IdentityKeySelection.PORTABLE, result.keySelection)
    }

    @Test
    fun serverAlreadyPortableConvergesWithoutCallable() = runBlocking {
        val store = FakeStore()
        val gateway = FakeGateway(DiscoveredIdentityBinding.PublicKey(portableX509))
        val result = coordinator(store, gateway).migrate(master, "LOCAL001", "uid", legacy)
        assertEquals(1, gateway.requests.size)
        assertNull(gateway.requests.single().previousSignature)
        assertArrayEquals(portableX509, gateway.requests.single().proposedPublicKey)
        assertEquals(
            listOf(IdentityMigrationState.DUAL_BOUND, IdentityMigrationState.PORTABLE_ACTIVE),
            store.savedStates
        )
        assertEquals(IdentityKeySelection.PORTABLE, result.keySelection)
    }

    @Test
    fun foreignOrMalformedBindingLocksWithoutCallableOrOverwrite() = runBlocking {
        listOf(
            DiscoveredIdentityBinding.PublicKey(ByteArray(91) { 5 }),
            DiscoveredIdentityBinding.Malformed
        ).forEach { binding ->
            val store = FakeStore()
            val gateway = FakeGateway(binding)
            val result = coordinator(store, gateway).migrate(master, "LOCAL001", "uid", legacy)
            assertEquals(IdentityMigrationOutcome.LOCKED, result.outcome)
            assertEquals(IdentityKeySelection.UNAVAILABLE, result.keySelection)
            assertEquals(listOf(IdentityMigrationState.LOCKED), store.savedStates)
            assertTrue(gateway.requests.isEmpty())
        }
    }

    @Test
    fun durableLockedStateRechecksAndRecoversWhenBindingIsRepaired() = runBlocking {
        val store = FakeStore(record = record(IdentityMigrationState.LOCKED))
        val gateway = FakeGateway(DiscoveredIdentityBinding.PublicKey(portableX509))

        val result = coordinator(store, gateway).migrate(master, "LOCAL001", "uid", legacy)

        assertEquals(IdentityMigrationOutcome.STABLE, result.outcome)
        assertEquals(IdentityKeySelection.PORTABLE, result.keySelection)
        assertEquals(1, gateway.discoveries)
        assertEquals(1, gateway.requests.size)
        assertEquals(
            listOf(IdentityMigrationState.DUAL_BOUND, IdentityMigrationState.PORTABLE_ACTIVE),
            store.savedStates
        )
    }

    @Test
    fun pendingCommitFalseOrThrowPreventsCallableAndBlocksLegacyFallback() = runBlocking {
        listOf(FakeStore(failSave = 1), FakeStore(throwSave = 1)).forEach { store ->
            val gateway = FakeGateway(DiscoveredIdentityBinding.PublicKey(legacy.public.encoded))
            val result = coordinator(store, gateway).migrate(master, "LOCAL001", "uid", legacy)
            assertTrue(gateway.requests.isEmpty())
            assertEquals(IdentityKeySelection.UNAVAILABLE, result.keySelection)
            assertEquals(IdentityMigrationOutcome.RETRY, result.outcome)
        }
    }

    @Test
    fun bindAttemptFalseOrThrowLeavesDurablePendingAndPausesOutbound() = runBlocking {
        listOf(FakeGateway(DiscoveredIdentityBinding.Missing, bindResult = false),
            FakeGateway(DiscoveredIdentityBinding.Missing, throwBind = true)
        ).forEach { gateway ->
            val store = FakeStore()
            val result = coordinator(store, gateway).migrate(master, "LOCAL001", "uid", legacy)
            assertEquals(listOf(IdentityMigrationState.DUAL_PROOF_PENDING), store.savedStates)
            assertEquals(IdentityKeySelection.UNAVAILABLE, result.keySelection)
        }
    }

    @Test
    fun lostBindResponseAfterServerCommitPausesThenRestartConverges() = runBlocking {
        var simulatedServer: DiscoveredIdentityBinding = DiscoveredIdentityBinding.PublicKey(legacy.public.encoded)
        val store = FakeStore()
        val lostResponse = object : IdentityMigrationGateway {
            override suspend fun discover(localId: String) = simulatedServer
            override suspend fun bind(request: BindLocalIdRotationRequest): Boolean {
                simulatedServer = DiscoveredIdentityBinding.PublicKey(request.proposedPublicKey)
                error("response lost")
            }
            override suspend fun refreshAndVerifyClaim(localId: String) = error("not reached")
        }
        val first = ControlledIdentityMigrationCoordinator(store, lostResponse) { 1_700_000_000_000L }
            .migrate(master, "LOCAL001", "uid", legacy)
        assertEquals(IdentityMigrationState.DUAL_PROOF_PENDING, first.state)
        assertEquals(IdentityKeySelection.UNAVAILABLE, first.keySelection)

        val restartGateway = FakeGateway(simulatedServer)
        val restart = coordinator(store, restartGateway).migrate(master, "LOCAL001", "uid", legacy)
        assertEquals(IdentityMigrationState.PORTABLE_ACTIVE, restart.state)
        assertEquals(IdentityKeySelection.PORTABLE, restart.keySelection)
        assertEquals(1, restartGateway.requests.size)
        assertNull(restartGateway.requests.single().previousSignature)
        assertArrayEquals(portableX509, restartGateway.requests.single().proposedPublicKey)
    }

    @Test
    fun crashAfterServerBeforeBoundCommitRestartsThroughPortableDiscovery() = runBlocking {
        val store = FakeStore(failSave = 2)
        val firstGateway = FakeGateway(DiscoveredIdentityBinding.Missing)
        val first = coordinator(store, firstGateway).migrate(master, "LOCAL001", "uid", legacy)
        assertEquals(IdentityMigrationState.DUAL_PROOF_PENDING, first.state)
        assertEquals(IdentityKeySelection.UNAVAILABLE, first.keySelection)

        store.failSave = null
        val secondGateway = FakeGateway(DiscoveredIdentityBinding.PublicKey(portableX509))
        val second = coordinator(store, secondGateway).migrate(master, "LOCAL001", "uid", legacy)
        assertEquals(1, secondGateway.requests.size)
        assertEquals(IdentityKeySelection.PORTABLE, second.keySelection)
    }

    @Test
    fun claimFailureKeepsBoundAndRetryConvergesWithoutReverseRotation() = runBlocking {
        val store = FakeStore()
        val firstGateway = FakeGateway(DiscoveredIdentityBinding.Missing, claimResult = false)
        val first = coordinator(store, firstGateway).migrate(master, "LOCAL001", "uid", legacy)
        assertEquals(IdentityMigrationState.DUAL_BOUND, first.state)
        assertEquals(IdentityKeySelection.UNAVAILABLE, first.keySelection)

        val retryGateway = FakeGateway(DiscoveredIdentityBinding.PublicKey(portableX509))
        val retry = coordinator(store, retryGateway).migrate(master, "LOCAL001", "uid", legacy)
        assertEquals(1, retryGateway.requests.size)
        assertEquals(IdentityKeySelection.PORTABLE, retry.keySelection)
    }

    @Test
    fun activeCommitFailureKeepsBoundAndLegacyUntilRetry() = runBlocking {
        val store = FakeStore(failSave = 3)
        val result = coordinator(store, FakeGateway(DiscoveredIdentityBinding.Missing))
            .migrate(master, "LOCAL001", "uid", legacy)
        assertEquals(IdentityMigrationState.DUAL_BOUND, result.state)
        assertEquals(IdentityKeySelection.UNAVAILABLE, result.keySelection)
        assertEquals(IdentityMigrationState.DUAL_BOUND, store.record?.state)
    }

    @Test
    fun boundRestartWithLegacyOrMissingServerLocksAndNeverReverses() = runBlocking {
        listOf(DiscoveredIdentityBinding.Missing,
            DiscoveredIdentityBinding.PublicKey(legacy.public.encoded)
        ).forEach { binding ->
            val store = FakeStore(record = record(IdentityMigrationState.DUAL_BOUND))
            val gateway = FakeGateway(binding)
            val result = coordinator(store, gateway).migrate(master, "LOCAL001", "uid", legacy)
            assertEquals(IdentityMigrationOutcome.LOCKED, result.outcome)
            assertEquals(IdentityKeySelection.UNAVAILABLE, result.keySelection)
            assertTrue(gateway.requests.isEmpty())
        }
    }

    @Test
    fun activeRestartSelectsPortableOnlyAfterExactServerMatch() = runBlocking {
        val store = FakeStore(record = record(IdentityMigrationState.PORTABLE_ACTIVE))
        val gateway = FakeGateway(DiscoveredIdentityBinding.PublicKey(portableX509))
        val result = coordinator(store, gateway).migrate(master, "LOCAL001", "uid", legacy)
        assertEquals(IdentityKeySelection.PORTABLE, result.keySelection)
        assertEquals(1, gateway.requests.size)
        assertEquals(listOf("LOCAL001"), gateway.claimLocalIds)
    }

    @Test
    fun serverPortableSameKeyBindFailureRetainsPriorStateAndLegacySelection() = runBlocking {
        listOf(
            FakeGateway(DiscoveredIdentityBinding.PublicKey(portableX509), bindResult = false),
            FakeGateway(DiscoveredIdentityBinding.PublicKey(portableX509), throwBind = true)
        ).forEach { gateway ->
            val store = FakeStore(record = record(IdentityMigrationState.DUAL_PROOF_PENDING))
            val result = coordinator(store, gateway).migrate(master, "LOCAL001", "uid", legacy)
            assertEquals(IdentityMigrationState.DUAL_PROOF_PENDING, result.state)
            assertEquals(IdentityKeySelection.UNAVAILABLE, result.keySelection)
            assertEquals(1, gateway.requests.size)
            assertNull(gateway.requests.single().previousSignature)
        }
        val activeGateway = FakeGateway(
            DiscoveredIdentityBinding.PublicKey(portableX509), bindResult = false
        )
        val active = coordinator(
            FakeStore(record = record(IdentityMigrationState.PORTABLE_ACTIVE)), activeGateway
        ).migrate(master, "LOCAL001", "uid", legacy)
        assertEquals(IdentityMigrationState.PORTABLE_ACTIVE, active.state)
        assertEquals(IdentityKeySelection.UNAVAILABLE, active.keySelection)
    }

    @Test
    fun wrongOrFailedClaimKeepsTruthfulDurableStateUnavailable() = runBlocking {
        listOf(IdentityMigrationState.DUAL_BOUND, IdentityMigrationState.PORTABLE_ACTIVE).forEach { state ->
            listOf(false, null).forEach { claim ->
                val gateway = FakeGateway(
                    DiscoveredIdentityBinding.PublicKey(portableX509),
                    claimResult = claim
                )
                val result = coordinator(FakeStore(record = record(state)), gateway)
                    .migrate(master, "LOCAL001", "uid", legacy)
                assertEquals(state, result.state)
                assertEquals(IdentityKeySelection.UNAVAILABLE, result.keySelection)
            }
        }
    }

    @Test
    fun discoveryFailureIsUnavailableForEveryDurableState() = runBlocking {
        for (state in listOf(
            IdentityMigrationState.DUAL_PROOF_PENDING,
            IdentityMigrationState.DUAL_BOUND,
            IdentityMigrationState.PORTABLE_ACTIVE
        )) {
            val result = coordinator(FakeStore(record = record(state)),
                FakeGateway(DiscoveredIdentityBinding.Missing, throwDiscover = true))
                .migrate(master, "LOCAL001", "uid", legacy)
            assertEquals(IdentityKeySelection.UNAVAILABLE, result.keySelection)
            assertEquals(IdentityMigrationOutcome.RETRY, result.outcome)
        }
        val legacyResult = coordinator(FakeStore(record = record(IdentityMigrationState.LEGACY_ACTIVE)),
            FakeGateway(DiscoveredIdentityBinding.Missing, throwDiscover = true))
            .migrate(master, "LOCAL001", "uid", legacy)
        assertEquals(IdentityKeySelection.UNAVAILABLE, legacyResult.keySelection)
        assertEquals(IdentityMigrationOutcome.RETRY, legacyResult.outcome)
    }

    @Test
    fun serverPortableBoundCommitFailureIsUnavailable() = runBlocking {
        val store = FakeStore(record = record(IdentityMigrationState.DUAL_PROOF_PENDING), failSave = 1)
        val result = coordinator(store, FakeGateway(DiscoveredIdentityBinding.PublicKey(portableX509)))
            .migrate(master, "LOCAL001", "uid", legacy)
        assertEquals(IdentityMigrationState.DUAL_PROOF_PENDING, result.state)
        assertEquals(IdentityKeySelection.UNAVAILABLE, result.keySelection)
        assertEquals(IdentityMigrationOutcome.RETRY, result.outcome)
    }

    @Test
    fun rollbackAllowedOnlyForPendingAndServerStillLegacy() = runBlocking {
        val store = FakeStore(record = record(IdentityMigrationState.DUAL_PROOF_PENDING))
        val result = coordinator(store, FakeGateway(DiscoveredIdentityBinding.PublicKey(legacy.public.encoded)))
            .rollbackPending(master, "LOCAL001", legacy)
        assertEquals(IdentityMigrationState.LEGACY_ACTIVE, result.state)
        assertEquals(IdentityMigrationOutcome.STABLE, result.outcome)

        for (state in listOf(IdentityMigrationState.DUAL_BOUND, IdentityMigrationState.PORTABLE_ACTIVE)) {
            val blocked = coordinator(FakeStore(record = record(state)),
                FakeGateway(DiscoveredIdentityBinding.PublicKey(legacy.public.encoded)))
                .rollbackPending(master, "LOCAL001", legacy)
            assertEquals(IdentityMigrationOutcome.LOCKED, blocked.outcome)
        }
    }

    @Test
    fun rollbackCommitFailureOrServerRaceNeverClaimsRollback() = runBlocking {
        listOf(FakeStore(record(IdentityMigrationState.DUAL_PROOF_PENDING), failSave = 1),
            FakeStore(record(IdentityMigrationState.DUAL_PROOF_PENDING), throwSave = 1)
        ).forEach { store ->
            val result = coordinator(store, FakeGateway(DiscoveredIdentityBinding.PublicKey(legacy.public.encoded)))
                .rollbackPending(master, "LOCAL001", legacy)
            assertEquals(IdentityMigrationState.DUAL_PROOF_PENDING, result.state)
            assertEquals(IdentityMigrationOutcome.RETRY, result.outcome)
            assertEquals(IdentityKeySelection.UNAVAILABLE, result.keySelection)
        }
        val raced = coordinator(FakeStore(record(IdentityMigrationState.DUAL_PROOF_PENDING)),
            FakeGateway(DiscoveredIdentityBinding.PublicKey(portableX509)))
            .rollbackPending(master, "LOCAL001", legacy)
        assertEquals(IdentityMigrationState.DUAL_PROOF_PENDING, raced.state)
        assertEquals(IdentityMigrationOutcome.RETRY, raced.outcome)
    }

    @Test
    fun rollbackDiscoveryFailureNeverSelectsLegacy() = runBlocking {
        val result = coordinator(
            FakeStore(record(IdentityMigrationState.DUAL_PROOF_PENDING)),
            FakeGateway(DiscoveredIdentityBinding.Missing, throwDiscover = true)
        ).rollbackPending(master, "LOCAL001", legacy)
        assertEquals(IdentityMigrationState.DUAL_PROOF_PENDING, result.state)
        assertEquals(IdentityKeySelection.UNAVAILABLE, result.keySelection)
        assertEquals(IdentityMigrationOutcome.RETRY, result.outcome)
    }

    @Test
    fun failedLockSaveRemainsFailClosedButCanRetryAuthoritativeDiscovery() = runBlocking {
        listOf(
            FakeStore(record(IdentityMigrationState.LEGACY_ACTIVE), failSave = 1),
            FakeStore(record(IdentityMigrationState.LEGACY_ACTIVE), throwSave = 1)
        ).forEach { store ->
            val gateway = FakeGateway(DiscoveredIdentityBinding.Malformed)
            val coordinator = coordinator(store, gateway)
            val first = coordinator.migrate(master, "LOCAL001", "uid", legacy)
            assertEquals(IdentityMigrationState.LEGACY_ACTIVE, first.state)
            assertEquals(IdentityKeySelection.UNAVAILABLE, first.keySelection)
            assertEquals(IdentityMigrationOutcome.LOCKED, first.outcome)
            assertEquals(IdentityMigrationState.LEGACY_ACTIVE, store.record?.state)

            val second = coordinator.migrate(master, "LOCAL001", "uid", legacy)
            assertEquals(IdentityMigrationState.LOCKED, second.state)
            assertEquals(IdentityKeySelection.UNAVAILABLE, second.keySelection)
            assertEquals(2, gateway.discoveries)
        }
    }

    @Test
    fun freshCoordinatorAfterFailedLockSaveStillRequiresAuthoritativeEvidence() = runBlocking {
        listOf(
            FakeStore(record(IdentityMigrationState.LEGACY_ACTIVE), failSave = 1),
            FakeStore(record(IdentityMigrationState.LEGACY_ACTIVE), throwSave = 1)
        ).forEach { store ->
            coordinator(store, FakeGateway(DiscoveredIdentityBinding.Malformed))
                .migrate(master, "LOCAL001", "uid", legacy)

            val loadedGateway = FakeGateway(DiscoveredIdentityBinding.Missing, throwDiscover = true)
            val loadedRestart = coordinator(store, loadedGateway)
                .migrate(null, "LOCAL001", "uid", legacy)
            assertEquals(IdentityKeySelection.UNAVAILABLE, loadedRestart.keySelection)
            assertEquals(0, loadedGateway.discoveries)

            store.record = null
            val missingGateway = FakeGateway(DiscoveredIdentityBinding.Missing, throwDiscover = true)
            val missingRestart = coordinator(store, missingGateway)
                .migrate(null, "LOCAL001", "uid", legacy)
            assertEquals(IdentityKeySelection.UNAVAILABLE, missingRestart.keySelection)
            assertEquals(IdentityMigrationOutcome.RETRY, missingRestart.outcome)
            assertEquals(1, missingGateway.discoveries)

            val corruptGateway = FakeGateway(DiscoveredIdentityBinding.Missing)
            val corruptRestart = coordinator(
                FakeStore(metadataPeek = IdentityMigrationMetadataPeek.Corrupt(
                    IllegalStateException("partial")
                )),
                corruptGateway
            ).migrate(null, "LOCAL001", "uid", legacy)
            assertEquals(IdentityKeySelection.UNAVAILABLE, corruptRestart.keySelection)
            assertEquals(0, corruptGateway.discoveries)
        }
    }

    @Test
    fun freshCoordinatorAfterForeignBindingAndFailedLockWithMissingStoreNeverFailsOpen() = runBlocking {
        val store = FakeStore(failSave = 1)
        val first = coordinator(
            store,
            FakeGateway(DiscoveredIdentityBinding.PublicKey(ByteArray(91) { 7 }))
        ).migrate(master, "LOCAL001", "uid", legacy)
        assertEquals(IdentityKeySelection.UNAVAILABLE, first.keySelection)
        assertEquals(IdentityMigrationOutcome.LOCKED, first.outcome)
        assertNull(store.record)

        val restartGateway = FakeGateway(DiscoveredIdentityBinding.Missing, throwDiscover = true)
        val restarted = coordinator(store, restartGateway)
            .migrate(master, "LOCAL001", "uid", legacy)
        assertEquals(IdentityMigrationState.LEGACY_ACTIVE, restarted.state)
        assertEquals(IdentityKeySelection.UNAVAILABLE, restarted.keySelection)
        assertEquals(IdentityMigrationOutcome.RETRY, restarted.outcome)
        assertEquals(1, restartGateway.discoveries)
    }

    @Test
    fun activeClaimFailureAndRestartRemainTruthfulAndRecoverPortable() = runBlocking {
        val store = FakeStore(record(IdentityMigrationState.PORTABLE_ACTIVE))
        val failed = coordinator(
            store,
            FakeGateway(DiscoveredIdentityBinding.PublicKey(portableX509), claimResult = false)
        ).migrate(master, "LOCAL001", "uid", legacy)
        assertEquals(IdentityMigrationState.PORTABLE_ACTIVE, failed.state)
        assertEquals(IdentityMigrationState.PORTABLE_ACTIVE, store.record?.state)
        assertEquals(IdentityKeySelection.UNAVAILABLE, failed.keySelection)

        val restarted = coordinator(
            store,
            FakeGateway(DiscoveredIdentityBinding.PublicKey(portableX509), claimResult = true)
        ).migrate(master, "LOCAL001", "uid", legacy)
        assertEquals(IdentityMigrationState.PORTABLE_ACTIVE, restarted.state)
        assertEquals(IdentityKeySelection.PORTABLE, restarted.keySelection)
    }

    private fun coordinator(store: FakeStore, gateway: FakeGateway) =
        ControlledIdentityMigrationCoordinator(store, gateway) { 1_700_000_000_000L }

    private fun verify(keyPair: KeyPair, signature: ByteArray, request: BindLocalIdRotationRequest): Boolean =
        Signature.getInstance("SHA256withECDSA").run {
            initVerify(keyPair.public)
            update(bindLocalIdProofBytes(request.localId, request.uid, request.timestampMillis))
            verify(signature)
        }

    private fun record(state: IdentityMigrationState): IdentityMigrationRecord {
        val material = PortableIdentityKeyDeriver().deriveMaterial(master)
        return IdentityMigrationRecord(
            1, "LOCAL001", identityPublicKeyFingerprint(legacy.public.encoded),
            identityPublicKeyFingerprint(material.canonicalX509), material.scalar, state
        )
    }

    private inner class FakeStore(
        var record: IdentityMigrationRecord? = null,
        var failSave: Int? = null,
        var throwSave: Int? = null,
        private val metadataPeek: IdentityMigrationMetadataPeek? = null
    ) : IdentityMigrationRecordStore {
        var saves = 0
        val savedStates = mutableListOf<IdentityMigrationState>()
        override fun peekMetadata(): IdentityMigrationMetadataPeek = metadataPeek
            ?: record?.state?.let(IdentityMigrationMetadataPeek::Loaded)
            ?: IdentityMigrationMetadataPeek.Missing
        override fun load(accountMaster: ByteArray, localId: String, legacyFingerprint: ByteArray,
            portableFingerprint: ByteArray): IdentityMigrationRecordLoad =
            record?.let(IdentityMigrationRecordLoad::Loaded) ?: IdentityMigrationRecordLoad.Missing

        override fun save(record: IdentityMigrationRecord, accountMaster: ByteArray): Boolean {
            saves++
            if (throwSave == saves) error("save")
            if (failSave == saves) return false
            this.record = record
            savedStates += record.state
            return true
        }
    }

    private class FakeGateway(
        var binding: DiscoveredIdentityBinding,
        private val bindResult: Boolean = true,
        private val claimResult: Boolean? = true,
        private val throwBind: Boolean = false,
        private val throwDiscover: Boolean = false
    ) : IdentityMigrationGateway {
        var discoveries = 0
        val requests = mutableListOf<BindLocalIdRotationRequest>()
        val claimLocalIds = mutableListOf<String>()
        override suspend fun discover(localId: String): DiscoveredIdentityBinding {
            discoveries++
            if (throwDiscover) error("discover")
            return binding
        }
        override suspend fun bind(request: BindLocalIdRotationRequest): Boolean {
            requests += request
            if (throwBind) error("bind")
            return bindResult
        }
        override suspend fun refreshAndVerifyClaim(localId: String): Boolean {
            claimLocalIds += localId
            return claimResult == true
        }
    }
}
