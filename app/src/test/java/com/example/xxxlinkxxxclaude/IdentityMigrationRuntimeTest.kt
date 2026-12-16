package com.example.p2pcodec2

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Test
import java.security.KeyPair

class IdentityMigrationRuntimeTest {
    private val master = ByteArray(32) { (it + 3).toByte() }
    private val legacy = LegacyIdentityKeyDeriver().deriveEcKeyPair(master)
    private val portable = PortableIdentityKeyDeriver().run { materialize(deriveMaterial(master)) }

    @Test
    fun missingAuthoritativeBindingActivatesPortableAndRetainsLegacyDecrypt() = runBlocking {
        val gateway = FakeGateway(DiscoveredIdentityBinding.Missing)
        val result = runtime(FakeStore(), gateway).run(master, "LOCAL001", "uid-1", legacy)

        assertEquals(IdentityKeySelection.PORTABLE, result.migration.keySelection)
        assertArrayEquals(portable.public.encoded, result.publicKeyPair?.public?.encoded)
        assertEquals(2, result.decryptionKeyPairs.size)
        assertArrayEquals(legacy.public.encoded, result.decryptionKeyPairs.last().public.encoded)
        assertEquals(1, gateway.bindCount)
    }

    @Test
    fun bindOrClaimFailureNeverFallsBackToLegacy() = runBlocking {
        listOf(
            FakeGateway(DiscoveredIdentityBinding.Missing, bindOk = false),
            FakeGateway(DiscoveredIdentityBinding.Missing, claimOk = false)
        ).forEach { gateway ->
            val result = runtime(FakeStore(), gateway).run(master, "LOCAL001", "uid-1", legacy)
            assertEquals(IdentityKeySelection.UNAVAILABLE, result.migration.keySelection)
            assertNull(result.publicKeyPair)
            assertEquals(emptyList<KeyPair>(), result.decryptionKeyPairs)
        }
    }

    @Test
    fun storeFailureNeverPublishesEitherKey() = runBlocking {
        val result = runtime(FakeStore(failSave = true), FakeGateway(DiscoveredIdentityBinding.Missing))
            .run(master, "LOCAL001", "uid-1", legacy)
        assertEquals(IdentityKeySelection.UNAVAILABLE, result.migration.keySelection)
        assertNull(result.publicKeyPair)
    }

    @Test
    fun legacyWithoutMasterIsNeverPublishedOrBound() = runBlocking {
        val gateway = FakeGateway(DiscoveredIdentityBinding.PublicKey(legacy.public.encoded))
        val result = runtime(FakeStore(), gateway).run(null, "LOCAL001", "uid-legacy", legacy)

        assertEquals(IdentityKeySelection.LEGACY, result.migration.keySelection)
        assertNull(result.publicKeyPair)
        assertEquals(emptyList<KeyPair>(), result.decryptionKeyPairs)
        assertEquals(0, gateway.bindCount)
        assertEquals(emptyList<String>(), gateway.claimIds)
    }

    @Test
    fun legacyGatewayFlagsCannotMakeLegacyReady() = runBlocking {
        listOf(
            FakeGateway(DiscoveredIdentityBinding.PublicKey(legacy.public.encoded), bindOk = false),
            FakeGateway(DiscoveredIdentityBinding.PublicKey(legacy.public.encoded), claimOk = false)
        ).forEach { gateway ->
            val result = runtime(FakeStore(), gateway).run(null, "LOCAL001", "uid", legacy)
            assertEquals(IdentityKeySelection.LEGACY, result.migration.keySelection)
            assertEquals(false, result.isNetworkReady)
            assertNull(result.publicKeyPair)
            assertEquals(0, gateway.bindCount)
        }
    }

    @Test
    fun onlyPortableActivePortableStableIsNetworkReady() {
        IdentityMigrationState.entries.forEach { state ->
            IdentityKeySelection.entries.forEach { selection ->
                IdentityMigrationOutcome.entries.forEach { outcome ->
                    val result = IdentityMigrationRuntimeResult(
                        ControlledIdentityMigrationResult(state, selection, outcome),
                        legacy,
                        portable
                    )
                    val expected = state == IdentityMigrationState.PORTABLE_ACTIVE &&
                        selection == IdentityKeySelection.PORTABLE &&
                        outcome == IdentityMigrationOutcome.STABLE
                    assertEquals("$state/$selection/$outcome", expected, result.isNetworkReady)
                    if (!expected) {
                        assertNull(result.publicKeyPair)
                        assertEquals(emptyList<KeyPair>(), result.decryptionKeyPairs)
                    }
                }
            }
        }
    }

    @Test
    fun restartOnSecondDeviceConvergesToPortableWithoutLegacyFallback() = runBlocking {
        val store = FakeStore()
        runtime(store, FakeGateway(DiscoveredIdentityBinding.Missing))
            .run(master, "LOCAL001", "uid-1", legacy)
        val gateway = FakeGateway(DiscoveredIdentityBinding.PublicKey(portable.public.encoded))

        val restarted = runtime(store, gateway).run(master, "LOCAL001", "uid-2", legacy)

        assertEquals(IdentityKeySelection.PORTABLE, restarted.migration.keySelection)
        assertArrayEquals(portable.public.encoded, restarted.publicKeyPair?.public?.encoded)
        assertEquals(listOf("LOCAL001"), gateway.claimIds)
    }

    private fun runtime(store: FakeStore, gateway: FakeGateway) =
        IdentityMigrationRuntime(store, gateway) { 1_700_000_000_000L }

    private class FakeStore(
        var record: IdentityMigrationRecord? = null,
        private val failSave: Boolean = false
    ) : IdentityMigrationRecordStore {
        override fun peekMetadata(): IdentityMigrationMetadataPeek = record?.let {
            IdentityMigrationMetadataPeek.Loaded(it.state)
        } ?: IdentityMigrationMetadataPeek.Missing

        override fun load(accountMaster: ByteArray, localId: String, legacyFingerprint: ByteArray,
            portableFingerprint: ByteArray): IdentityMigrationRecordLoad = record?.let {
            IdentityMigrationRecordLoad.Loaded(it)
        } ?: IdentityMigrationRecordLoad.Missing

        override fun save(record: IdentityMigrationRecord, accountMaster: ByteArray): Boolean {
            if (failSave) return false
            this.record = record
            return true
        }
    }

    private class FakeGateway(
        private val discovered: DiscoveredIdentityBinding,
        private val bindOk: Boolean = true,
        private val claimOk: Boolean = true
    ) : IdentityMigrationGateway {
        var bindCount = 0
        val requests = mutableListOf<BindLocalIdRotationRequest>()
        val claimIds = mutableListOf<String>()
        override suspend fun discover(localId: String) = discovered
        override suspend fun bind(request: BindLocalIdRotationRequest): Boolean {
            bindCount++
            requests += request
            return bindOk
        }
        override suspend fun refreshAndVerifyClaim(localId: String): Boolean {
            claimIds += localId
            return claimOk
        }
    }
}
