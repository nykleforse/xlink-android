package com.example.p2pcodec2

import java.security.KeyPair
import java.security.MessageDigest
import java.security.Signature

internal sealed interface IdentityMigrationRecordLoad {
    data object Missing : IdentityMigrationRecordLoad
    data class Loaded(val record: IdentityMigrationRecord) : IdentityMigrationRecordLoad
    data class Corrupt(val cause: Throwable) : IdentityMigrationRecordLoad
}

internal sealed interface IdentityMigrationMetadataPeek {
    data object Missing : IdentityMigrationMetadataPeek
    data class Loaded(val state: IdentityMigrationState) : IdentityMigrationMetadataPeek
    data class Corrupt(val cause: Throwable) : IdentityMigrationMetadataPeek
}

internal interface IdentityMigrationRecordStore {
    fun peekMetadata(): IdentityMigrationMetadataPeek

    fun load(
        accountMaster: ByteArray,
        localId: String,
        legacyFingerprint: ByteArray,
        portableFingerprint: ByteArray
    ): IdentityMigrationRecordLoad

    fun save(record: IdentityMigrationRecord, accountMaster: ByteArray): Boolean
}

internal sealed interface DiscoveredIdentityBinding {
    data object Missing : DiscoveredIdentityBinding
    data class PublicKey(val x509Encoded: ByteArray) : DiscoveredIdentityBinding
    data object Malformed : DiscoveredIdentityBinding
}

internal data class BindLocalIdRotationRequest(
    val localId: String,
    val uid: String,
    val timestampMillis: Long,
    val proposedPublicKey: ByteArray,
    val signature: ByteArray,
    val previousSignature: ByteArray?
)

internal interface IdentityMigrationGateway {
    suspend fun discover(localId: String): DiscoveredIdentityBinding
    suspend fun bind(request: BindLocalIdRotationRequest): Boolean
    suspend fun refreshAndVerifyClaim(localId: String): Boolean
}

internal enum class IdentityKeySelection { LEGACY, PORTABLE, UNAVAILABLE }
internal enum class IdentityMigrationOutcome { STABLE, RETRY, LOCKED, NOT_ELIGIBLE }

internal data class ControlledIdentityMigrationResult(
    val state: IdentityMigrationState,
    val keySelection: IdentityKeySelection,
    val outcome: IdentityMigrationOutcome
)

internal class ControlledIdentityMigrationCoordinator(
    private val store: IdentityMigrationRecordStore,
    private val gateway: IdentityMigrationGateway,
    private val timestampMillis: () -> Long
) {
    suspend fun migrate(
        accountMaster: ByteArray?,
        localId: String,
        uid: String,
        legacyKeyPair: KeyPair
    ): ControlledIdentityMigrationResult {
        if (accountMaster == null || accountMaster.size != 32) {
            val metadata = try { store.peekMetadata() } catch (cause: Throwable) {
                IdentityMigrationMetadataPeek.Corrupt(cause)
            }
            return when (metadata) {
                IdentityMigrationMetadataPeek.Missing -> verifyLegacyWithoutMaster(localId, legacyKeyPair)
                is IdentityMigrationMetadataPeek.Loaded ->
                    unavailable(metadata.state, IdentityMigrationOutcome.LOCKED)
                is IdentityMigrationMetadataPeek.Corrupt -> {
                    unavailable(IdentityMigrationState.LOCKED, IdentityMigrationOutcome.LOCKED)
                }
            }
        }
        val portableMaterial = PortableIdentityKeyDeriver().deriveMaterial(accountMaster)
        val portableKeyPair = PortableIdentityKeyDeriver().materialize(portableMaterial)
        val legacyFingerprint = identityPublicKeyFingerprint(legacyKeyPair.public.encoded)
        val portableFingerprint = identityPublicKeyFingerprint(portableMaterial.canonicalX509)
        val baseRecord = IdentityMigrationRecord(
            migrationVersion = 1,
            localId = localId,
            legacyFingerprint = legacyFingerprint,
            portableFingerprint = portableFingerprint,
            scalar = portableMaterial.scalar,
            state = IdentityMigrationState.LEGACY_ACTIVE
        )
        val loaded = try {
            store.load(accountMaster, localId, legacyFingerprint, portableFingerprint)
        } catch (cause: Throwable) {
            IdentityMigrationRecordLoad.Corrupt(cause)
        }
        val state = when (loaded) {
            IdentityMigrationRecordLoad.Missing -> IdentityMigrationState.LEGACY_ACTIVE
            is IdentityMigrationRecordLoad.Loaded -> loaded.record.state
            is IdentityMigrationRecordLoad.Corrupt -> {
                // A damaged local migration envelope must not become a
                // permanent lock. The accountMaster and derived keys are the
                // recovery material; rebuild the migration record after the
                // normal server-key ownership checks below. A foreign server
                // key still fails closed through lock().
                IdentityMigrationState.LEGACY_ACTIVE
            }
        }

        // LOCKED is a durable diagnostic state, not a permanent process fuse.
        // The server binding may have been repaired by the account's other
        // device since the last attempt. Re-discover it below and converge
        // normally when it is now the legacy or portable key. A foreign key
        // still fails closed through lock() and is never overwritten.
        val effectiveState = state.takeUnless { it == IdentityMigrationState.LOCKED }
            ?: IdentityMigrationState.LEGACY_ACTIVE

        val discovered = try {
            gateway.discover(localId)
        } catch (_: Throwable) {
            return unavailable(effectiveState, IdentityMigrationOutcome.RETRY)
        }
        val serverKey = (discovered as? DiscoveredIdentityBinding.PublicKey)?.x509Encoded
        val serverIsLegacy = serverKey?.contentEquals(legacyKeyPair.public.encoded) == true
        val serverIsPortable = serverKey?.contentEquals(portableMaterial.canonicalX509) == true
        if (discovered == DiscoveredIdentityBinding.Malformed ||
            (serverKey != null && !serverIsLegacy && !serverIsPortable) ||
            (effectiveState in setOf(IdentityMigrationState.DUAL_BOUND, IdentityMigrationState.PORTABLE_ACTIVE) &&
                !serverIsPortable)
        ) {
            return lock(baseRecord, accountMaster, effectiveState)
        }

        if (serverIsPortable) {
            val sameKeyRequest = createBindLocalIdRotationRequest(
                localId = localId,
                uid = uid,
                timestampMillis = timestampMillis(),
                proposedKeyPair = portableKeyPair,
                proposedPublicKey = portableMaterial.canonicalX509,
                previousKeyPair = null
            )
            val registered = try { gateway.bind(sameKeyRequest) } catch (_: Throwable) { false }
            if (!registered) return unavailable(effectiveState)
            return convergePortable(baseRecord, accountMaster, effectiveState)
        }

        val pending = baseRecord.copy(state = IdentityMigrationState.DUAL_PROOF_PENDING)
        if (!safeSave(pending, accountMaster)) {
            return unavailable(effectiveState, IdentityMigrationOutcome.RETRY)
        }
        val request = createBindLocalIdRotationRequest(
            localId = localId,
            uid = uid,
            timestampMillis = timestampMillis(),
            proposedKeyPair = portableKeyPair,
            proposedPublicKey = portableMaterial.canonicalX509,
            previousKeyPair = legacyKeyPair.takeIf { serverIsLegacy }
        )
        val bound = try { gateway.bind(request) } catch (_: Throwable) { false }
        if (!bound) return unavailable(IdentityMigrationState.DUAL_PROOF_PENDING)
        return convergeAfterServerRotation(baseRecord, accountMaster)
    }

    private suspend fun convergePortable(
        base: IdentityMigrationRecord,
        accountMaster: ByteArray,
        priorState: IdentityMigrationState
    ): ControlledIdentityMigrationResult {
        if (priorState != IdentityMigrationState.DUAL_BOUND &&
            priorState != IdentityMigrationState.PORTABLE_ACTIVE
        ) {
            if (!safeSave(base.copy(state = IdentityMigrationState.DUAL_BOUND), accountMaster)) {
                return unavailable(priorState)
            }
        }
        return activateAfterClaim(
            base,
            accountMaster,
            durableState = if (priorState == IdentityMigrationState.PORTABLE_ACTIVE) {
                IdentityMigrationState.PORTABLE_ACTIVE
            } else {
                IdentityMigrationState.DUAL_BOUND
            },
            persistActive = priorState != IdentityMigrationState.PORTABLE_ACTIVE
        )
    }

    private suspend fun convergeAfterServerRotation(
        base: IdentityMigrationRecord,
        accountMaster: ByteArray
    ): ControlledIdentityMigrationResult {
        if (!safeSave(base.copy(state = IdentityMigrationState.DUAL_BOUND), accountMaster)) {
            return unavailable(IdentityMigrationState.DUAL_PROOF_PENDING)
        }
        return activateAfterClaim(
            base,
            accountMaster,
            durableState = IdentityMigrationState.DUAL_BOUND,
            persistActive = true
        )
    }

    private suspend fun activateAfterClaim(
        base: IdentityMigrationRecord,
        accountMaster: ByteArray,
        durableState: IdentityMigrationState,
        persistActive: Boolean
    ): ControlledIdentityMigrationResult {
        val refreshed = try { gateway.refreshAndVerifyClaim(base.localId) } catch (_: Throwable) { false }
        if (!refreshed) return unavailable(durableState)
        if (persistActive && !safeSave(base.copy(state = IdentityMigrationState.PORTABLE_ACTIVE), accountMaster)) {
            return unavailable(durableState)
        }
        return ControlledIdentityMigrationResult(
            IdentityMigrationState.PORTABLE_ACTIVE,
            IdentityKeySelection.PORTABLE,
            IdentityMigrationOutcome.STABLE
        )
    }

    private fun safeSave(record: IdentityMigrationRecord, accountMaster: ByteArray): Boolean =
        try { store.save(record, accountMaster) } catch (_: Throwable) { false }

    private fun lock(
        base: IdentityMigrationRecord,
        accountMaster: ByteArray,
        durableState: IdentityMigrationState
    ): ControlledIdentityMigrationResult {
        return if (safeSave(base.copy(state = IdentityMigrationState.LOCKED), accountMaster)) {
            unavailable(IdentityMigrationState.LOCKED, IdentityMigrationOutcome.LOCKED)
        } else {
            unavailable(durableState, IdentityMigrationOutcome.LOCKED)
        }
    }

    private fun result(state: IdentityMigrationState, outcome: IdentityMigrationOutcome) =
        if (state != IdentityMigrationState.LEGACY_ACTIVE) {
            unavailable(state, outcome)
        } else {
            ControlledIdentityMigrationResult(state, IdentityKeySelection.LEGACY, outcome)
        }

    private fun unavailable(
        state: IdentityMigrationState,
        outcome: IdentityMigrationOutcome = IdentityMigrationOutcome.RETRY
    ) = ControlledIdentityMigrationResult(state, IdentityKeySelection.UNAVAILABLE, outcome)

    private suspend fun verifyLegacyWithoutMaster(
        localId: String,
        legacyKeyPair: KeyPair
    ): ControlledIdentityMigrationResult {
        val discovered = try { gateway.discover(localId) } catch (_: Throwable) {
            return unavailable(IdentityMigrationState.LEGACY_ACTIVE, IdentityMigrationOutcome.RETRY)
        }
        return when (discovered) {
            DiscoveredIdentityBinding.Missing ->
                result(IdentityMigrationState.LEGACY_ACTIVE, IdentityMigrationOutcome.NOT_ELIGIBLE)
            is DiscoveredIdentityBinding.PublicKey ->
                if (discovered.x509Encoded.contentEquals(legacyKeyPair.public.encoded)) {
                    result(IdentityMigrationState.LEGACY_ACTIVE, IdentityMigrationOutcome.NOT_ELIGIBLE)
                } else {
                    unavailable(IdentityMigrationState.LEGACY_ACTIVE, IdentityMigrationOutcome.LOCKED)
                }
            DiscoveredIdentityBinding.Malformed ->
                unavailable(IdentityMigrationState.LEGACY_ACTIVE, IdentityMigrationOutcome.LOCKED)
        }
    }

    suspend fun rollbackPending(
        accountMaster: ByteArray,
        localId: String,
        legacyKeyPair: KeyPair
    ): ControlledIdentityMigrationResult {
        if (accountMaster.size != 32) {
            return unavailable(IdentityMigrationState.LOCKED, IdentityMigrationOutcome.LOCKED)
        }
        val portableMaterial = PortableIdentityKeyDeriver().deriveMaterial(accountMaster)
        val legacyFingerprint = identityPublicKeyFingerprint(legacyKeyPair.public.encoded)
        val portableFingerprint = identityPublicKeyFingerprint(portableMaterial.canonicalX509)
        val loaded = try {
            store.load(accountMaster, localId, legacyFingerprint, portableFingerprint)
        } catch (_: Throwable) {
            return unavailable(IdentityMigrationState.LOCKED, IdentityMigrationOutcome.LOCKED)
        }
        val record = (loaded as? IdentityMigrationRecordLoad.Loaded)?.record
            ?: return unavailable(IdentityMigrationState.LOCKED, IdentityMigrationOutcome.LOCKED)
        if (record.state != IdentityMigrationState.DUAL_PROOF_PENDING) {
            return unavailable(record.state, IdentityMigrationOutcome.LOCKED)
        }
        val server = try { gateway.discover(localId) } catch (_: Throwable) {
            return unavailable(record.state, IdentityMigrationOutcome.RETRY)
        }
        return when (server) {
            is DiscoveredIdentityBinding.PublicKey -> when {
                server.x509Encoded.contentEquals(legacyKeyPair.public.encoded) -> {
                    val legacy = record.copy(state = IdentityMigrationState.LEGACY_ACTIVE)
                    if (safeSave(legacy, accountMaster)) {
                        result(IdentityMigrationState.LEGACY_ACTIVE, IdentityMigrationOutcome.STABLE)
                    } else unavailable(record.state, IdentityMigrationOutcome.RETRY)
                }
                server.x509Encoded.contentEquals(portableMaterial.canonicalX509) ->
                    unavailable(record.state)
                else -> lock(record, accountMaster, record.state)
            }
            DiscoveredIdentityBinding.Missing,
            DiscoveredIdentityBinding.Malformed ->
                lock(record, accountMaster, record.state)
        }
    }

}

internal fun createBindLocalIdRotationRequest(
    localId: String,
    uid: String,
    timestampMillis: Long,
    proposedKeyPair: KeyPair,
    proposedPublicKey: ByteArray,
    previousKeyPair: KeyPair?
): BindLocalIdRotationRequest {
    val bytes = bindLocalIdProofBytes(localId, uid, timestampMillis)
    fun sign(keyPair: KeyPair): ByteArray = Signature.getInstance("SHA256withECDSA").run {
        initSign(keyPair.private)
        update(bytes)
        sign()
    }
    return BindLocalIdRotationRequest(
        localId = localId,
        uid = uid,
        timestampMillis = timestampMillis,
        proposedPublicKey = proposedPublicKey,
        signature = sign(proposedKeyPair),
        previousSignature = previousKeyPair?.let(::sign)
    )
}

internal fun identityPublicKeyFingerprint(x509Encoded: ByteArray): ByteArray =
    MessageDigest.getInstance("SHA-256").digest(x509Encoded)
