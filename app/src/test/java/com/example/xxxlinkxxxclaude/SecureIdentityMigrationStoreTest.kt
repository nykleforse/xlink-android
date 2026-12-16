package com.example.p2pcodec2

import java.util.Base64
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SecureIdentityMigrationStoreTest {
    private val master = ByteArray(32) { (it * 5 + 3).toByte() }
    private val material = PortableIdentityKeyDeriver().deriveMaterial(master)
    private val portable = PortableIdentityKeyDeriver().materialize(material)
    private val legacy = LegacyIdentityKeyDeriver().deriveEcKeyPair(master)
    private val record = IdentityMigrationRecord(
        1, "LOCAL001", identityPublicKeyFingerprint(legacy.public.encoded),
        identityPublicKeyFingerprint(material.canonicalX509), material.scalar,
        IdentityMigrationState.DUAL_PROOF_PENDING
    )

    @Test
    fun saveCommitsEnvelopeStateAndFingerprintsTogetherThenLoads() {
        val prefs = FakePreferences()
        val store = store(prefs)
        assertTrue(store.save(record, master))
        assertEquals(
            IdentityMigrationMetadataPeek.Loaded(IdentityMigrationState.DUAL_PROOF_PENDING),
            store.peekMetadata()
        )
        assertEquals(4, prefs.values.size)
        assertEquals(1, prefs.commitCalls)
        val loaded = store.load(master, record.localId, record.legacyFingerprint, record.portableFingerprint)
            as IdentityMigrationRecordLoad.Loaded
        assertEquals(record.state, loaded.record.state)
        assertTrue(record.scalar.contentEquals(loaded.record.scalar))
    }

    @Test
    fun commitFalseThrowOrReadbackMismatchNeverReportsDurableSuccess() {
        val falsePrefs = FakePreferences(commitResult = false)
        assertFalse(store(falsePrefs).save(record, master))
        assertTrue(falsePrefs.values.isEmpty())

        val throwPrefs = FakePreferences(throwCommit = true)
        val thrown = runCatching { store(throwPrefs).save(record, master) }
        assertTrue(thrown.isFailure)
        assertTrue(throwPrefs.values.isEmpty())

        val mismatchPrefs = FakePreferences(mismatchKey = SecureIdentityMigrationStore.KEY_STATE)
        assertFalse(store(mismatchPrefs).save(record, master))
    }

    @Test
    fun everyTornMetadataKeyCombinationPeeksAndLoadsCorruptNeverMissing() {
        val complete = FakePreferences()
        val completeStore = store(complete)
        assertTrue(completeStore.save(record, master))
        val saved = complete.values.toMap()
        for (mask in 1 until 15) {
            val partialValues = linkedMapOf<String, String>()
            SecureIdentityMigrationStore.metadataKeys.forEachIndexed { index, key ->
                if (mask and (1 shl index) != 0) partialValues[key] = checkNotNull(saved[key])
            }
            val partial = store(FakePreferences(values = partialValues))
            assertTrue("mask=$mask", partial.peekMetadata() is IdentityMigrationMetadataPeek.Corrupt)
            assertTrue("mask=$mask", partial.load(master, "LOCAL001", record.legacyFingerprint,
                record.portableFingerprint) is IdentityMigrationRecordLoad.Corrupt)
        }
    }

    @Test
    fun tamperedWrongMasterOrMetadataMismatchLoadsCorruptNeverMissing() {

        val prefs = FakePreferences()
        val store = store(prefs)
        assertTrue(store.save(record, master))
        assertTrue(store.load(ByteArray(32) { 8 }, "LOCAL001", record.legacyFingerprint,
            record.portableFingerprint) is IdentityMigrationRecordLoad.Corrupt)
        prefs.values[SecureIdentityMigrationStore.KEY_STATE] = IdentityMigrationState.DUAL_BOUND.name
        assertTrue(store.load(master, "LOCAL001", record.legacyFingerprint,
            record.portableFingerprint) is IdentityMigrationRecordLoad.Corrupt)
    }

    @Test
    fun absentMetadataIsTheOnlyMissingCase() {
        val empty = store(FakePreferences())
        assertTrue(empty.peekMetadata() is IdentityMigrationMetadataPeek.Missing)
        assertTrue(empty.load(master, "LOCAL001", record.legacyFingerprint,
            record.portableFingerprint) is IdentityMigrationRecordLoad.Missing)
    }

    @Test
    fun invalidCompleteMetadataPeeksCorrupt() {
        val prefs = FakePreferences()
        val store = store(prefs)
        assertTrue(store.save(record, master))
        prefs.values[SecureIdentityMigrationStore.KEY_STATE] = "NOT_A_STATE"
        assertTrue(store.peekMetadata() is IdentityMigrationMetadataPeek.Corrupt)

        assertTrue(store.save(record, master))
        prefs.values[SecureIdentityMigrationStore.KEY_ENVELOPE] = "%%%"
        assertTrue(store.peekMetadata() is IdentityMigrationMetadataPeek.Corrupt)
    }

    @Test
    fun forgedLegacyStateOverPendingOrActiveEnvelopeIsLoadedButFullLoadRejectsIt() {
        listOf(IdentityMigrationState.DUAL_PROOF_PENDING, IdentityMigrationState.PORTABLE_ACTIVE)
            .forEach { envelopeState ->
                val prefs = FakePreferences()
                val store = store(prefs)
                assertTrue(store.save(record.copy(state = envelopeState), master))
                prefs.values[SecureIdentityMigrationStore.KEY_STATE] =
                    IdentityMigrationState.LEGACY_ACTIVE.name

                assertEquals(
                    IdentityMigrationMetadataPeek.Loaded(IdentityMigrationState.LEGACY_ACTIVE),
                    store.peekMetadata()
                )
                assertTrue(store.load(master, "LOCAL001", record.legacyFingerprint,
                    record.portableFingerprint) is IdentityMigrationRecordLoad.Corrupt)
            }
    }

    private fun store(prefs: FakePreferences) = SecureIdentityMigrationStore(
        prefs,
        { Base64.getEncoder().encodeToString(it) },
        { Base64.getDecoder().decode(it) }
    )

    private class FakePreferences(
        val values: MutableMap<String, String> = linkedMapOf(),
        private val commitResult: Boolean = true,
        private val throwCommit: Boolean = false,
        private val mismatchKey: String? = null
    ) : IdentityMigrationPreferences {
        var commitCalls = 0
        override fun getString(key: String): String? =
            if (key == mismatchKey && values.containsKey(key)) "mismatch" else values[key]

        override fun edit(): IdentityMigrationPreferencesEditor = object : IdentityMigrationPreferencesEditor {
            private val staged = linkedMapOf<String, String>()
            override fun putString(key: String, value: String) = apply { staged[key] = value }
            override fun commit(): Boolean {
                commitCalls++
                if (throwCommit) error("commit")
                if (!commitResult) return false
                values.putAll(staged)
                return true
            }
        }
    }
}
