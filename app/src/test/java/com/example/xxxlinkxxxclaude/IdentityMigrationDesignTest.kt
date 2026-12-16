package com.example.p2pcodec2

import java.util.Base64
import javax.crypto.AEADBadTagException
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

class IdentityMigrationDesignTest {
    private val secret = ByteArray(32) { (it * 13 + 7).toByte() }
    private val portableMaterial = PortableIdentityKeyDeriver().deriveMaterial(secret)
    private val scalar = portableMaterial.scalar
    private val legacy = ByteArray(32) { it.toByte() }
    private val portable = identityPublicKeyFingerprint(portableMaterial.canonicalX509)
    private val record = IdentityMigrationRecord(
        migrationVersion = 1,
        localId = "LOCAL001",
        legacyFingerprint = legacy,
        portableFingerprint = portable,
        scalar = scalar,
        state = IdentityMigrationState.DUAL_PROOF_PENDING
    )
    private val salt = ByteArray(16) { it.toByte() }
    private val iv = ByteArray(12) { (16 + it).toByte() }

    @Test
    fun stateMachineAllowsOnlyForwardProofActivationAndPreActivationRollback() {
        assertEquals(
            IdentityMigrationState.DUAL_PROOF_PENDING,
            IdentityMigrationStateMachine.transition(IdentityMigrationState.LEGACY_ACTIVE, IdentityMigrationEvent.BEGIN)
        )
        assertEquals(
            IdentityMigrationState.DUAL_BOUND,
            IdentityMigrationStateMachine.transition(IdentityMigrationState.DUAL_PROOF_PENDING, IdentityMigrationEvent.PROOF_ACCEPTED)
        )
        assertEquals(
            IdentityMigrationState.PORTABLE_ACTIVE,
            IdentityMigrationStateMachine.transition(IdentityMigrationState.DUAL_BOUND, IdentityMigrationEvent.ACTIVATE)
        )
        assertThrows(IllegalStateException::class.java) {
            IdentityMigrationStateMachine.transition(IdentityMigrationState.DUAL_BOUND, IdentityMigrationEvent.ROLLBACK)
        }
        assertThrows(IllegalStateException::class.java) {
            IdentityMigrationStateMachine.transition(IdentityMigrationState.PORTABLE_ACTIVE, IdentityMigrationEvent.ROLLBACK)
        }
        assertThrows(IllegalStateException::class.java) {
            IdentityMigrationStateMachine.transition(IdentityMigrationState.LEGACY_ACTIVE, IdentityMigrationEvent.ACTIVATE)
        }
    }

    @Test
    fun restartNeverSilentlyCreatesOrActivatesKey() {
        assertEquals(IdentityMigrationState.LEGACY_ACTIVE, IdentityMigrationStateMachine.resolveOnRestart(IdentityMigrationState.LEGACY_ACTIVE, false))
        assertEquals(IdentityMigrationState.LOCKED, IdentityMigrationStateMachine.resolveOnRestart(IdentityMigrationState.DUAL_BOUND, false))
        assertEquals(IdentityMigrationState.DUAL_BOUND, IdentityMigrationStateMachine.resolveOnRestart(IdentityMigrationState.DUAL_BOUND, true))
        assertEquals(IdentityMigrationState.LOCKED, IdentityMigrationStateMachine.resolveOnRestart(IdentityMigrationState.PORTABLE_ACTIVE, false))
    }

    @Test
    fun deterministicEnvelopeGoldenRoundTripsAndValidatesBoundIdentity() {
        val encoded = IdentityMigrationEnvelopeCodec.encode(record, secret, salt, iv)
        assertEquals(
            "WExNSUdLRVkBAAECAwQFBgcICQoLDA0ODxAREhMUFRYXGBkaGwAAAB94bGluay1pZGVudGl0eS1taWdyYXRpb24tYWFkLXYxAAAAHFAyNTYtSEtERi1TSEEyNTYvQUVTLTI1Ni1HQ00AAAAITE9DQUwwMDEAAAAgAAECAwQFBgcICQoLDA0ODxAREhMUFRYXGBkaGxwdHh8AAAAgZvH3Czg2hvY6xaU+Ru3DhUysL5vfjXFYChY12Ki129UAAAABAQBk1yy2T1zPxUqX4wb1jm8wjVd2bGhtYfnHL1SGOY3j6DCVe8cnGrXicQC55vpqmgyVjb7/z0M5OXlW73EUGYrSWWyXT6D708pLuRM23lCkwelyMt69ydfRbhzMMOoQ8xuE/Hc2+X+XLuq86qXh3GTIL3UO5LM+CSAbOKj2s7K3DlvF9N0UVT1LpWGxae0wvqgh6z1WspNOqZ1wWgKaZi3YXcw=",
            Base64.getEncoder().encodeToString(encoded)
        )
        val decoded = IdentityMigrationEnvelopeCodec.decode(encoded, secret, "LOCAL001", legacy, portable)

        assertEquals(record.migrationVersion, decoded.migrationVersion)
        assertEquals(record.localId, decoded.localId)
        assertArrayEquals(record.scalar, decoded.scalar)
        assertEquals(record.state, decoded.state)
    }

    @Test
    fun envelopeRejectsWrongSecretTamperWrongIdentityAndUnknownVersion() {
        val encoded = IdentityMigrationEnvelopeCodec.encode(record, secret, salt, iv)
        assertThrows(AEADBadTagException::class.java) {
            IdentityMigrationEnvelopeCodec.decode(encoded, ByteArray(32) { 9 }, "LOCAL001", legacy, portable)
        }
        val tampered = encoded.copyOf().also { it[it.lastIndex] = (it.last() + 1).toByte() }
        assertThrows(AEADBadTagException::class.java) {
            IdentityMigrationEnvelopeCodec.decode(tampered, secret, "LOCAL001", legacy, portable)
        }
        assertThrows(IllegalArgumentException::class.java) {
            IdentityMigrationEnvelopeCodec.decode(encoded, secret, "OTHER", legacy, portable)
        }
        assertThrows(IllegalArgumentException::class.java) {
            IdentityMigrationEnvelopeCodec.decode(encoded, secret, "LOCAL001", legacy.copyOf().also { it[0]++ }, portable)
        }
        assertThrows(IllegalArgumentException::class.java) {
            IdentityMigrationEnvelopeCodec.decode(encoded, secret, "LOCAL001", legacy, portable.copyOf().also { it[0]++ })
        }
        val unknown = encoded.copyOf().also { it[8] = 2 }
        assertThrows(IllegalArgumentException::class.java) {
            IdentityMigrationEnvelopeCodec.decode(unknown, secret, "LOCAL001", legacy, portable)
        }
        val unknownState = withAuthenticatedState(encoded, "UNKNOWN_STATE_1234")
        assertThrows(IllegalArgumentException::class.java) {
            IdentityMigrationEnvelopeCodec.decode(unknownState, secret, "LOCAL001", legacy, portable)
        }
    }

    @Test
    fun accountMasterContractIsExactly32Bytes() {
        assertThrows(IllegalArgumentException::class.java) {
            PortableIdentityKeyDeriver().deriveMaterial(ByteArray(31))
        }
        assertThrows(IllegalArgumentException::class.java) {
            IdentityMigrationEnvelopeCodec.encode(record, ByteArray(33), salt, iv)
        }
        val encoded = IdentityMigrationEnvelopeCodec.encode(record, secret, salt, iv)
        assertThrows(IllegalArgumentException::class.java) {
            IdentityMigrationEnvelopeCodec.decode(encoded, ByteArray(31), "LOCAL001", legacy, portable)
        }
    }

    @Test
    fun bindRotationProofBytesMatchCurrentMainAndFunctionsContractExactly() {
        val proof = bindLocalIdProofBytes("LOCAL001", "uid-123", 1_700_000_000_000L)
        assertEquals("LOCAL001\nuid-123\n1700000000000", proof.toString(Charsets.UTF_8))
        assertEquals(
            "4C4F43414C3030310A7569642D3132330A31373030303030303030303030",
            proof.joinToString("") { "%02X".format(it) }
        )
    }

    private fun withAuthenticatedState(envelope: ByteArray, replacement: String): ByteArray {
        val headerBytes = 8 + 1 + 16 + 12
        val plaintextBytes = 6 * 4 + 8 + 32 + 32 + 32 + 18 + 1
        val aadBytes = envelope.size - headerBytes - plaintextBytes - 16
        val saltBytes = envelope.copyOfRange(9, 25)
        val ivBytes = envelope.copyOfRange(25, 37)
        val aad = envelope.copyOfRange(headerBytes, headerBytes + aadBytes)
        val ciphertext = envelope.copyOfRange(headerBytes + aadBytes, envelope.size)
        val key = hkdfSha256(secret, saltBytes, "xlink-identity-migration-v1/envelope".toByteArray(), 32)
        fun cipher(mode: Int) = Cipher.getInstance("AES/GCM/NoPadding").apply {
            init(mode, SecretKeySpec(key, "AES"), GCMParameterSpec(128, ivBytes))
            updateAAD(aad)
        }
        val plaintext = cipher(Cipher.DECRYPT_MODE).doFinal(ciphertext)
        val original = "DUAL_PROOF_PENDING".toByteArray()
        val start = plaintext.indices.first { index ->
            index + original.size <= plaintext.size &&
                plaintext.copyOfRange(index, index + original.size).contentEquals(original)
        }
        val replacementBytes = replacement.toByteArray()
        require(replacementBytes.size == original.size)
        replacementBytes.copyInto(plaintext, start)
        return envelope.copyOfRange(0, headerBytes + aadBytes) +
            cipher(Cipher.ENCRYPT_MODE).doFinal(plaintext)
    }
}
