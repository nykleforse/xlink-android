package com.example.p2pcodec2

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.security.MessageDigest
import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

internal enum class IdentityMigrationState {
    LEGACY_ACTIVE,
    DUAL_PROOF_PENDING,
    DUAL_BOUND,
    PORTABLE_ACTIVE,
    LOCKED
}

internal enum class IdentityMigrationEvent { BEGIN, PROOF_ACCEPTED, ACTIVATE, ROLLBACK }

internal object IdentityMigrationStateMachine {
    fun transition(state: IdentityMigrationState, event: IdentityMigrationEvent): IdentityMigrationState =
        when (state to event) {
            IdentityMigrationState.LEGACY_ACTIVE to IdentityMigrationEvent.BEGIN ->
                IdentityMigrationState.DUAL_PROOF_PENDING
            IdentityMigrationState.DUAL_PROOF_PENDING to IdentityMigrationEvent.PROOF_ACCEPTED ->
                IdentityMigrationState.DUAL_BOUND
            IdentityMigrationState.DUAL_BOUND to IdentityMigrationEvent.ACTIVATE ->
            IdentityMigrationState.PORTABLE_ACTIVE
            IdentityMigrationState.DUAL_PROOF_PENDING to IdentityMigrationEvent.ROLLBACK ->
                IdentityMigrationState.LEGACY_ACTIVE
            else -> error("Illegal identity migration transition")
        }

    fun resolveOnRestart(
        recordedState: IdentityMigrationState,
        envelopeValid: Boolean
    ): IdentityMigrationState = when {
        recordedState == IdentityMigrationState.LEGACY_ACTIVE -> IdentityMigrationState.LEGACY_ACTIVE
        !envelopeValid -> IdentityMigrationState.LOCKED
        else -> recordedState
    }
}

internal data class IdentityMigrationRecord(
    val migrationVersion: Int,
    val localId: String,
    val legacyFingerprint: ByteArray,
    val portableFingerprint: ByteArray,
    val scalar: ByteArray,
    val state: IdentityMigrationState
)

internal object IdentityMigrationEnvelopeCodec {
    private val MAGIC = "XLMIGKEY".toByteArray(Charsets.US_ASCII)
    private val ALGORITHM = "P256-HKDF-SHA256/AES-256-GCM".toByteArray(Charsets.US_ASCII)
    private const val VERSION = 1
    private const val SALT_BYTES = 16
    private const val IV_BYTES = 12

    fun encode(record: IdentityMigrationRecord, accountSecret: ByteArray): ByteArray {
        val salt = ByteArray(SALT_BYTES).also { SecureRandom().nextBytes(it) }
        val iv = ByteArray(IV_BYTES).also { SecureRandom().nextBytes(it) }
        return encode(record, accountSecret, salt, iv)
    }

    fun encode(
        record: IdentityMigrationRecord,
        accountSecret: ByteArray,
        salt: ByteArray,
        iv: ByteArray
    ): ByteArray {
        require(accountSecret.size == 32) { "Account master must be 32 bytes" }
        require(salt.size == SALT_BYTES && iv.size == IV_BYTES)
        validateRecord(record, accountSecret)
        val aad = envelopeAad(record)
        val key = hkdfSha256(accountSecret, salt, "xlink-identity-migration-v1/envelope".toByteArray(), 32)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, SecretKeySpec(key, "AES"), GCMParameterSpec(128, iv))
        cipher.updateAAD(aad)
        val ciphertext = cipher.doFinal(recordPlaintext(record))
        return MAGIC + byteArrayOf(VERSION.toByte()) + salt + iv + aad + ciphertext
    }

    fun decode(
        envelope: ByteArray,
        accountSecret: ByteArray,
        expectedLocalId: String,
        expectedLegacyFingerprint: ByteArray,
        expectedPortableFingerprint: ByteArray
    ): IdentityMigrationRecord {
        require(accountSecret.size == 32) { "Account master must be 32 bytes" }
        require(envelope.size > MAGIC.size + 1 + SALT_BYTES + IV_BYTES)
        require(envelope.copyOfRange(0, MAGIC.size).contentEquals(MAGIC))
        val version = envelope[MAGIC.size].toInt() and 0xff
        require(version == VERSION) { "Unsupported migration envelope version $version" }
        var offset = MAGIC.size + 1
        val salt = envelope.copyOfRange(offset, offset + SALT_BYTES); offset += SALT_BYTES
        val iv = envelope.copyOfRange(offset, offset + IV_BYTES); offset += IV_BYTES
        val expected = IdentityMigrationRecord(
            migrationVersion = VERSION,
            localId = expectedLocalId,
            legacyFingerprint = expectedLegacyFingerprint,
            portableFingerprint = expectedPortableFingerprint,
            scalar = ByteArray(32),
            state = IdentityMigrationState.LEGACY_ACTIVE
        )
        val aad = envelopeAad(expected)
        require(envelope.size > offset + aad.size)
        require(envelope.copyOfRange(offset, offset + aad.size).contentEquals(aad))
        offset += aad.size
        val key = hkdfSha256(accountSecret, salt, "xlink-identity-migration-v1/envelope".toByteArray(), 32)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, SecretKeySpec(key, "AES"), GCMParameterSpec(128, iv))
        cipher.updateAAD(aad)
        val record = parsePlaintext(cipher.doFinal(envelope.copyOfRange(offset, envelope.size)))
        validateRecord(record, accountSecret)
        require(record.localId == expectedLocalId)
        require(record.legacyFingerprint.contentEquals(expectedLegacyFingerprint))
        require(record.portableFingerprint.contentEquals(expectedPortableFingerprint))
        return record
    }

    private fun envelopeAad(record: IdentityMigrationRecord): ByteArray = canonicalFields(
        "xlink-identity-migration-aad-v1".toByteArray(),
        ALGORITHM,
        record.localId.toByteArray(),
        record.legacyFingerprint,
        record.portableFingerprint,
        byteArrayOf(record.migrationVersion.toByte())
    )

    private fun recordPlaintext(record: IdentityMigrationRecord): ByteArray = canonicalFields(
        record.localId.toByteArray(), record.legacyFingerprint, record.portableFingerprint,
        record.scalar, record.state.name.toByteArray(), byteArrayOf(record.migrationVersion.toByte())
    )

    private fun parsePlaintext(bytes: ByteArray): IdentityMigrationRecord {
        val fields = parseCanonicalFields(bytes)
        require(fields.size == 6)
        return IdentityMigrationRecord(
            localId = fields[0].toString(Charsets.UTF_8),
            legacyFingerprint = fields[1], portableFingerprint = fields[2], scalar = fields[3],
            state = IdentityMigrationState.valueOf(fields[4].toString(Charsets.UTF_8)),
            migrationVersion = fields[5].single().toInt() and 0xff
        )
    }

    private fun validateRecord(record: IdentityMigrationRecord, accountSecret: ByteArray) {
        require(record.migrationVersion == VERSION && record.localId.isNotBlank())
        require(record.legacyFingerprint.size == 32 && record.portableFingerprint.size == 32)
        require(record.scalar.size == 32 && record.scalar.any { it != 0.toByte() })
        val material = PortableIdentityKeyDeriver().deriveMaterial(accountSecret)
        require(record.scalar.contentEquals(material.scalar))
        require(record.portableFingerprint.contentEquals(
            identityPublicKeyFingerprint(material.canonicalX509)
        ))
    }
}

/**
 * Exact bindLocalId proof bytes already used by Main and Functions.
 * `signature` proves the submitted/proposed key; on rotation `prevSignature` over the same bytes
 * proves possession of the stored old key. The submitted public key is therefore bound by its own
 * signature without introducing a new server protocol.
 */
internal fun bindLocalIdProofBytes(localId: String, uid: String, timestampMillis: Long): ByteArray =
    "$localId\n$uid\n$timestampMillis".toByteArray(Charsets.UTF_8)

internal fun keyFingerprint(uncompressedPoint: ByteArray): ByteArray =
    MessageDigest.getInstance("SHA-256").digest(uncompressedPoint)

private fun canonicalFields(vararg fields: ByteArray): ByteArray = ByteArrayOutputStream().use { bytes ->
    DataOutputStream(bytes).use { out ->
        fields.forEach { field -> out.writeInt(field.size); out.write(field) }
    }
    bytes.toByteArray()
}

private fun parseCanonicalFields(bytes: ByteArray): List<ByteArray> {
    val fields = mutableListOf<ByteArray>()
    DataInputStream(ByteArrayInputStream(bytes)).use { input ->
        while (input.available() > 0) {
            val size = input.readInt()
            require(size >= 0 && size <= input.available())
            fields += ByteArray(size).also(input::readFully)
        }
    }
    return fields
}
