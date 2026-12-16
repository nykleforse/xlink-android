package com.example.p2pcodec2

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class SecurePrefsCoordinatorTest {
    @Test
    fun encryptedOpenThrowDoesNotOpenLegacyAndLaterRetrySucceeds() {
        val encrypted = FakePreferenceStore()
        val legacy = FakePreferenceStore(mapOf("secret" to "value"))
        var encryptedAttempts = 0
        var legacyOpens = 0
        val coordinator = SecurePrefsCoordinator(
            encryptedOpener = {
                encryptedAttempts += 1
                if (encryptedAttempts == 1) error("keystore locked") else encrypted
            },
            legacyOpener = { legacyOpens += 1; legacy }
        )

        assertUnavailable(coordinator.open())
        assertEquals(0, legacyOpens)
        assertEquals(0, legacy.allReads)
        assertTrue(legacy.editorOps.isEmpty())

        val recovered = coordinator.open()
        assertOpenStore(encrypted, recovered)
        assertEquals(2, encryptedAttempts)
        assertEquals(1, legacyOpens)
    }

    @Test
    fun nullEncryptedOpenDoesNotOpenLegacyAndRetries() {
        val encrypted = FakePreferenceStore()
        val legacy = FakePreferenceStore()
        var encryptedAttempts = 0
        var legacyOpens = 0
        val coordinator = SecurePrefsCoordinator(
            encryptedOpener = {
                encryptedAttempts += 1
                if (encryptedAttempts == 1) null else encrypted
            },
            legacyOpener = { legacyOpens += 1; legacy }
        )

        assertUnavailable(coordinator.open())
        assertEquals(0, legacyOpens)
        assertOpenStore(encrypted, coordinator.open())
        assertEquals(2, encryptedAttempts)
    }

    @Test
    fun encryptedCommitFalseAndThrowPreserveLegacyWithoutLegacyEdits() {
        listOf(CommitBehavior.False, CommitBehavior.Throw).forEach { failure ->
            val encrypted = FakePreferenceStore(commitBehaviors = mutableListOf(failure))
            val legacy = FakePreferenceStore(mapOf("secret" to "value"))
            val coordinator = coordinator(encrypted, legacy)

            assertUnavailable(coordinator.open())

            assertEquals(mapOf("secret" to "value"), legacy.snapshot())
            assertTrue(legacy.editorOps.isEmpty())
        }
    }

    @Test
    fun everySupportedValueAndMarkerReadbackMismatchPreservesLegacy() {
        val values = linkedMapOf<String, Any>(
            "string" to "value",
            "int" to 7,
            "long" to 9L,
            "float" to 1.5f,
            "boolean" to true,
            "set" to linkedSetOf("a", "b")
        )
        (values.keys + SECURE_PREFS_MIGRATION_MARKER).forEach { mismatchedKey ->
            val encrypted = FakePreferenceStore(ignoredPutKeys = setOf(mismatchedKey))
            val legacy = FakePreferenceStore(values)

            assertUnavailable(coordinator(encrypted, legacy).open())

            assertEquals(values, legacy.snapshot())
            assertTrue(legacy.editorOps.isEmpty())
        }
    }

    @Test
    fun unsupportedValueAndNonStringSetFailBeforeAnyWrites() {
        listOf<Any>(byteArrayOf(1), setOf("ok", 2)).forEach { unsupported ->
            val encrypted = FakePreferenceStore()
            val legacy = FakePreferenceStore(mapOf("unsupported" to unsupported))

            assertUnavailable(coordinator(encrypted, legacy).open())

            assertTrue(encrypted.editorOps.isEmpty())
            assertTrue(legacy.editorOps.isEmpty())
            assertTrue(legacy.snapshot().isNotEmpty())
        }
    }

    @Test
    fun successfulMigrationCopiesAllTypesAndMarkerThenOnlyClearsLegacy() {
        val values = linkedMapOf<String, Any>(
            "string" to "value",
            "int" to 7,
            "long" to 9L,
            "float" to 1.5f,
            "boolean" to true,
            "set" to linkedSetOf("a", "b")
        )
        val encrypted = FakePreferenceStore()
        val legacy = FakePreferenceStore(values)

        assertOpenStore(encrypted, coordinator(encrypted, legacy).open())

        val expected = values + (SECURE_PREFS_MIGRATION_MARKER to true)
        assertEquals(expected, encrypted.snapshot())
        assertTrue(legacy.snapshot().isEmpty())
        assertEquals(listOf("edit", "clear", "commit"), legacy.editorOps)
        assertFalse(legacy.editorOps.any { it.startsWith("put") })
    }

    @Test
    fun emptyLegacyCommitsAndVerifiesMarker() {
        val encrypted = FakePreferenceStore()
        val legacy = FakePreferenceStore()

        assertOpenStore(encrypted, coordinator(encrypted, legacy).open())

        assertEquals(true, encrypted.snapshot()[SECURE_PREFS_MIGRATION_MARKER])
        assertTrue(legacy.editorOps.isEmpty())
    }

    @Test
    fun emptyLegacyMarkerCommitOrReadbackFailureIsUnavailable() {
        val commitFalse = FakePreferenceStore(
            commitBehaviors = mutableListOf(CommitBehavior.False)
        )
        val markerMismatch = FakePreferenceStore(
            ignoredPutKeys = setOf(SECURE_PREFS_MIGRATION_MARKER)
        )

        assertUnavailable(coordinator(commitFalse, FakePreferenceStore()).open())
        assertUnavailable(coordinator(markerMismatch, FakePreferenceStore()).open())
    }

    @Test
    fun allLegacyClearFailureModesAreUnavailableAndPreserveLegacy() {
        val modes = listOf(
            FakePreferenceStore(
                mapOf("secret" to "value"),
                commitBehaviors = mutableListOf(CommitBehavior.False)
            ),
            FakePreferenceStore(
                mapOf("secret" to "value"),
                commitBehaviors = mutableListOf(CommitBehavior.Throw)
            ),
            FakePreferenceStore(mapOf("secret" to "value"), clearLeavesData = true)
        )

        modes.forEach { legacy ->
            assertUnavailable(coordinator(FakePreferenceStore(), legacy).open())
            assertEquals(mapOf("secret" to "value"), legacy.snapshot())
            assertFalse(legacy.editorOps.any { it.startsWith("put") })
        }
    }

    @Test
    fun clearFailureRecoveryVerifiesExistingEncryptedCopyThenClearsOnRetry() {
        val encrypted = FakePreferenceStore()
        val legacy = FakePreferenceStore(
            mapOf("secret" to "value", "set" to linkedSetOf("a", "b")),
            commitBehaviors = mutableListOf(CommitBehavior.False, CommitBehavior.Success)
        )
        val coordinator = coordinator(encrypted, legacy)

        assertUnavailable(coordinator.open())
        val encryptedOpsAfterFirst = encrypted.editorOps.toList()
        assertTrue(legacy.snapshot().isNotEmpty())

        assertOpenStore(encrypted, coordinator.open())
        assertEquals(encryptedOpsAfterFirst, encrypted.editorOps)
        assertTrue(legacy.snapshot().isEmpty())
        assertEquals(2, legacy.editorOps.count { it == "clear" })
    }

    @Test
    fun verifiedMarkerWithMismatchedLegacyIsUnavailableWithoutOverwriteOrClear() {
        val encrypted = FakePreferenceStore(
            mapOf(SECURE_PREFS_MIGRATION_MARKER to true, "secret" to "encrypted")
        )
        val legacy = FakePreferenceStore(mapOf("secret" to "different"))

        assertUnavailable(coordinator(encrypted, legacy).open())

        assertEquals("encrypted", encrypted.snapshot()["secret"])
        assertTrue(encrypted.editorOps.isEmpty())
        assertEquals(mapOf("secret" to "different"), legacy.snapshot())
        assertTrue(legacy.editorOps.isEmpty())
    }

    @Test
    fun onlyVerifiedSuccessIsCached() {
        val encrypted = FakePreferenceStore(
            commitBehaviors = mutableListOf(CommitBehavior.False, CommitBehavior.Success)
        )
        val legacy = FakePreferenceStore()
        var encryptedOpens = 0
        var legacyOpens = 0
        val coordinator = SecurePrefsCoordinator(
            encryptedOpener = { encryptedOpens += 1; encrypted },
            legacyOpener = { legacyOpens += 1; legacy }
        )

        assertUnavailable(coordinator.open())
        assertOpenStore(encrypted, coordinator.open())
        assertOpenStore(encrypted, coordinator.open())

        assertEquals(2, encryptedOpens)
        assertEquals(2, legacyOpens)
    }

    private fun coordinator(
        encrypted: PreferenceStore,
        legacy: PreferenceStore
    ): SecurePrefsCoordinator = SecurePrefsCoordinator({ encrypted }, { legacy })

    private fun assertUnavailable(result: PreferenceStoreOpenResult) {
        assertTrue(result is PreferenceStoreOpenResult.Unavailable)
    }

    private fun assertOpenStore(expected: PreferenceStore, result: PreferenceStoreOpenResult) {
        assertTrue(result is PreferenceStoreOpenResult.Open)
        assertSame(expected, (result as PreferenceStoreOpenResult.Open).store)
    }

    private enum class CommitBehavior { Success, False, Throw }

    private class FakePreferenceStore(
        initial: Map<String, Any> = emptyMap(),
        private val ignoredPutKeys: Set<String> = emptySet(),
        private val commitBehaviors: MutableList<CommitBehavior> = mutableListOf(),
        private val clearLeavesData: Boolean = false
    ) : PreferenceStore {
        private val values = LinkedHashMap(initial)
        val editorOps = mutableListOf<String>()
        var allReads = 0
            private set

        override val all: Map<String, *>
            get() {
                allReads += 1
                return snapshot()
            }

        override fun edit(): PreferenceStoreEditor {
            editorOps += "edit"
            return Editor()
        }

        fun snapshot(): Map<String, Any> = LinkedHashMap(values)

        private inner class Editor : PreferenceStoreEditor {
            private val puts = LinkedHashMap<String, Any?>()
            private var clears = false

            override fun putString(key: String, value: String?) = put("putString:$key", key, value)
            override fun putStringSet(key: String, value: Set<String>?) =
                put("putStringSet:$key", key, value?.toSet())
            override fun putInt(key: String, value: Int) = put("putInt:$key", key, value)
            override fun putLong(key: String, value: Long) = put("putLong:$key", key, value)
            override fun putFloat(key: String, value: Float) = put("putFloat:$key", key, value)
            override fun putBoolean(key: String, value: Boolean) = put("putBoolean:$key", key, value)

            private fun put(op: String, key: String, value: Any?): PreferenceStoreEditor {
                editorOps += op
                puts[key] = value
                return this
            }

            override fun clear(): PreferenceStoreEditor {
                editorOps += "clear"
                clears = true
                return this
            }

            override fun commit(): Boolean {
                editorOps += "commit"
                return when (commitBehaviors.removeFirstOrNull() ?: CommitBehavior.Success) {
                    CommitBehavior.False -> false
                    CommitBehavior.Throw -> error("commit threw")
                    CommitBehavior.Success -> {
                        if (clears && !clearLeavesData) values.clear()
                        puts.forEach { (key, value) ->
                            if (key !in ignoredPutKeys) {
                                if (value == null) values.remove(key) else values[key] = value
                            }
                        }
                        true
                    }
                }
            }
        }
    }
}
