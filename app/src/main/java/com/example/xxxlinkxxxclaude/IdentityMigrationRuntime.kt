package com.example.p2pcodec2

import java.security.KeyPair

/** Small production seam that keeps migration policy out of MainActivity. */
internal class IdentityMigrationRuntime(
    store: IdentityMigrationRecordStore,
    private val gateway: IdentityMigrationGateway,
    private val timestampMillis: () -> Long
) {
    private val coordinator = ControlledIdentityMigrationCoordinator(store, gateway, timestampMillis)

    suspend fun run(
        accountMaster: ByteArray?,
        localId: String,
        uid: String,
        legacyKeyPair: KeyPair
    ): IdentityMigrationRuntimeResult {
        val result = coordinator.migrate(accountMaster, localId, uid, legacyKeyPair)
        val portable = if (result.keySelection == IdentityKeySelection.PORTABLE) {
            accountMaster?.takeIf { it.size == 32 }?.let {
                PortableIdentityKeyDeriver().run { materialize(deriveMaterial(it)) }
            }
        } else null
        return IdentityMigrationRuntimeResult(result, legacyKeyPair, portable)
    }
}

internal data class IdentityMigrationRuntimeResult(
    val migration: ControlledIdentityMigrationResult,
    val legacyKeyPair: KeyPair,
    val portableKeyPair: KeyPair?
) {
    val isNetworkReady: Boolean
        get() = migration.state == IdentityMigrationState.PORTABLE_ACTIVE &&
            migration.keySelection == IdentityKeySelection.PORTABLE &&
            migration.outcome == IdentityMigrationOutcome.STABLE &&
            portableKeyPair != null

    val publicKeyPair: KeyPair?
        get() = portableKeyPair.takeIf { isNetworkReady }

    /** Retained legacy ciphertext is decryptable only after portable activation. */
    val decryptionKeyPairs: List<KeyPair>
        get() = if (isNetworkReady) {
            listOfNotNull(portableKeyPair, legacyKeyPair)
                .distinctBy { it.public.encoded.contentHashCode() }
        } else {
            emptyList()
        }
}
