package com.example.p2pcodec2

import java.security.KeyPairGenerator
import java.security.Signature
import java.security.spec.ECGenParameterSpec
import java.util.Base64
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

class UpdateManifestTest {
    @Test fun verifiesRawManifestWithIsolatedFixtureKey() {
        val keys = KeyPairGenerator.getInstance("EC").apply {
            initialize(ECGenParameterSpec("secp256r1"))
        }.generateKeyPair()
        val bytes = manifestJson().toByteArray()
        val signature = Signature.getInstance("SHA256withECDSA").run {
            initSign(keys.private); update(bytes); sign()
        }
        val parsed = UpdateManifestVerifier.verifyAndParse(
            bytes,
            Base64.getEncoder().encodeToString(signature),
            Base64.getEncoder().encodeToString(keys.public.encoded),
            "nykleforse/xlink-android",
            "v2.0.5-beta"
        )
        assertEquals(2005L, parsed.versionCode)
        assertEquals("beta", parsed.channel)
    }

    @Test fun failsClosedForMissingProductionKeyAndTampering() {
        val bytes = manifestJson().toByteArray()
        assertThrows(IllegalArgumentException::class.java) {
            UpdateManifestVerifier.verifyAndParse(bytes, "AA==", "", "nykleforse/xlink-android", "v2.0.5-beta")
        }
        val keys = KeyPairGenerator.getInstance("EC").apply {
            initialize(ECGenParameterSpec("secp256r1"))
        }.generateKeyPair()
        val signature = Signature.getInstance("SHA256withECDSA").run {
            initSign(keys.private); update(bytes); sign()
        }
        assertThrows(IllegalArgumentException::class.java) {
            UpdateManifestVerifier.verifyAndParse(
                bytes + ' '.code.toByte(), Base64.getEncoder().encodeToString(signature),
                Base64.getEncoder().encodeToString(keys.public.encoded),
                "nykleforse/xlink-android", "v2.0.5-beta"
            )
        }
    }

    @Test fun rejectsNonP256KeyEvenWhenSignatureIsValid() {
        assertSignedManifestRejected(manifestJson(), "secp384r1")
    }

    @Test fun rejectsCoercedTypesAndUppercaseHashAfterValidSignature() {
        assertSignedManifestRejected(manifestJson().replace("\"schema\":1", "\"schema\":\"1\""))
        assertSignedManifestRejected(manifestJson().replace("\"versionCode\":2005", "\"versionCode\":2005.0"))
        assertSignedManifestRejected(
            manifestJson().replace("\"${"a".repeat(64)}\"", "\"${"A".repeat(64)}\"")
        )
    }

    @Test fun rejectsMalformedOrNonCanonicalBase64BeforeKeyParsing() {
        val bytes = manifestJson().toByteArray()
        listOf("A", "AA=A", "AA==\n", "-_==").forEach { malformed ->
            assertThrows(IllegalArgumentException::class.java) {
                UpdateManifestVerifier.verifyAndParse(
                    bytes, malformed, malformed,
                    "nykleforse/xlink-android", "v2.0.5-beta"
                )
            }
        }
    }

    private fun assertSignedManifestRejected(json: String, curve: String = "secp256r1") {
        val keys = KeyPairGenerator.getInstance("EC").apply {
            initialize(ECGenParameterSpec(curve))
        }.generateKeyPair()
        val bytes = json.toByteArray()
        val signature = Signature.getInstance("SHA256withECDSA").run {
            initSign(keys.private); update(bytes); sign()
        }
        assertThrows(IllegalArgumentException::class.java) {
            UpdateManifestVerifier.verifyAndParse(
                bytes, Base64.getEncoder().encodeToString(signature),
                Base64.getEncoder().encodeToString(keys.public.encoded),
                "nykleforse/xlink-android", "v2.0.5-beta"
            )
        }
    }

    private fun manifestJson() = """{"schema":1,"repository":"nykleforse/xlink-android","channel":"beta","tag":"v2.0.5-beta","packageName":"com.example.xxxlinkxxx","versionName":"2.0.5-beta","versionCode":2005,"apkAsset":"x-link-2.0.5-beta.apk","apkSize":1234,"apkSha256":"${"a".repeat(64)}"}"""
}
