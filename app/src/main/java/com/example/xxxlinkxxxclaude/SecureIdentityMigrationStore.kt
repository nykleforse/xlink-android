package com.example.p2pcodec2

internal interface IdentityMigrationPreferences {
    fun getString(key: String): String?
    fun edit(): IdentityMigrationPreferencesEditor
}

internal interface IdentityMigrationPreferencesEditor {
    fun putString(key: String, value: String): IdentityMigrationPreferencesEditor
    fun commit(): Boolean
}

internal class SecureIdentityMigrationStore(
    private val preferences: IdentityMigrationPreferences,
    private val encodeBase64: (ByteArray) -> String,
    private val decodeBase64: (String) -> ByteArray
) : IdentityMigrationRecordStore {
    override fun peekMetadata(): IdentityMigrationMetadataPeek = try {
        val values = metadataKeys.associateWith(preferences::getString)
        when {
            values.values.all { it == null } -> IdentityMigrationMetadataPeek.Missing
            values.values.any { it == null } -> IdentityMigrationMetadataPeek.Corrupt(
                IllegalStateException("Incomplete migration metadata")
            )
            else -> {
                val envelope = decodeBase64(checkNotNull(values[KEY_ENVELOPE]))
                val legacy = decodeBase64(checkNotNull(values[KEY_LEGACY_FINGERPRINT]))
                val portable = decodeBase64(checkNotNull(values[KEY_PORTABLE_FINGERPRINT]))
                require(envelope.isNotEmpty())
                require(legacy.size == 32)
                require(portable.size == 32)
                IdentityMigrationMetadataPeek.Loaded(
                    IdentityMigrationState.valueOf(checkNotNull(values[KEY_STATE]))
                )
            }
        }
    } catch (cause: Throwable) {
        IdentityMigrationMetadataPeek.Corrupt(cause)
    }

    override fun load(
        accountMaster: ByteArray,
        localId: String,
        legacyFingerprint: ByteArray,
        portableFingerprint: ByteArray
    ): IdentityMigrationRecordLoad {
        val envelope = preferences.getString(KEY_ENVELOPE)
        val state = preferences.getString(KEY_STATE)
        val legacy = preferences.getString(KEY_LEGACY_FINGERPRINT)
        val portable = preferences.getString(KEY_PORTABLE_FINGERPRINT)
        if (listOf(envelope, state, legacy, portable).all { it == null }) {
            return IdentityMigrationRecordLoad.Missing
        }
        if (listOf(envelope, state, legacy, portable).any { it == null }) {
            return IdentityMigrationRecordLoad.Corrupt(IllegalStateException("Incomplete migration metadata"))
        }
        return try {
            val decodedLegacy = decodeBase64(checkNotNull(legacy))
            val decodedPortable = decodeBase64(checkNotNull(portable))
            require(decodedLegacy.contentEquals(legacyFingerprint))
            require(decodedPortable.contentEquals(portableFingerprint))
            val record = IdentityMigrationEnvelopeCodec.decode(
                envelope = decodeBase64(checkNotNull(envelope)),
                accountSecret = accountMaster,
                expectedLocalId = localId,
                expectedLegacyFingerprint = legacyFingerprint,
                expectedPortableFingerprint = portableFingerprint
            )
            require(record.state.name == state)
            IdentityMigrationRecordLoad.Loaded(record)
        } catch (cause: Throwable) {
            IdentityMigrationRecordLoad.Corrupt(cause)
        }
    }

    override fun save(record: IdentityMigrationRecord, accountMaster: ByteArray): Boolean {
        val values = linkedMapOf(
            KEY_ENVELOPE to encodeBase64(IdentityMigrationEnvelopeCodec.encode(record, accountMaster)),
            KEY_STATE to record.state.name,
            KEY_LEGACY_FINGERPRINT to encodeBase64(record.legacyFingerprint),
            KEY_PORTABLE_FINGERPRINT to encodeBase64(record.portableFingerprint)
        )
        val editor = preferences.edit()
        values.forEach { (key, value) -> editor.putString(key, value) }
        if (!editor.commit()) return false
        return values.all { (key, expected) -> preferences.getString(key) == expected }
    }

    companion object {
        internal const val KEY_ENVELOPE = "identity_migration_envelope_v1"
        internal const val KEY_STATE = "identity_migration_state_v1"
        internal const val KEY_LEGACY_FINGERPRINT = "identity_migration_legacy_fp_v1"
        internal const val KEY_PORTABLE_FINGERPRINT = "identity_migration_portable_fp_v1"
        internal val metadataKeys = listOf(
            KEY_ENVELOPE,
            KEY_STATE,
            KEY_LEGACY_FINGERPRINT,
            KEY_PORTABLE_FINGERPRINT
        )
    }
}
