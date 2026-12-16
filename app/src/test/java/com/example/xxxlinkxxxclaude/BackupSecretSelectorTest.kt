package com.example.p2pcodec2

import java.util.Base64
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class BackupSecretSelectorTest {
    private val decode: (String) -> ByteArray = { Base64.getDecoder().decode(it) }
    private val v2 = ByteArray(32) { it.toByte() }
    private val v1 = ByteArray(32) { (it + 32).toByte() }

    @Test
    fun v2AccountUsesDeterministicDomainSeparatedBackupSecret() {
        val selected = selectCurrentAccountBackupSecret(
            "LOCAL", Base64.getEncoder().encodeToString(v2), null, decode
        ) as BackupSecretSelection.Available

        assertTrue(selected.source == BackupSecretSource.V2_ACCOUNT)
        assertArrayEquals(deriveV2BackupSecret(v2, "LOCAL"), selected.secret)
        assertFalse(v2.contentEquals(selected.secret))
    }

    @Test
    fun legacyV1AccountKeepsExistingBackupCredential() {
        val selected = selectCurrentAccountBackupSecret(
            "LOCAL", null, Base64.getEncoder().encodeToString(v1), decode
        ) as BackupSecretSelection.Available

        assertTrue(selected.source == BackupSecretSource.LEGACY_V1_ACCOUNT)
        assertArrayEquals(v1, selected.secret)
    }

    @Test
    fun missingAccountIsExplicitlySkipped() {
        assertTrue(
            selectCurrentAccountBackupSecret(null, null, null, decode) ===
                BackupSecretSelection.NoAccount
        )
    }

    @Test
    fun malformedV2FailsClosedWithoutFallingBackToLegacy() {
        val selected = selectCurrentAccountBackupSecret(
            "LOCAL", "not-base64", Base64.getEncoder().encodeToString(v1), decode
        )

        assertTrue(selected is BackupSecretSelection.Unavailable)
    }
}
