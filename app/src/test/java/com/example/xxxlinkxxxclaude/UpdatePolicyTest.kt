package com.example.p2pcodec2

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class UpdatePolicyTest {
    @Test fun updateButtonsUseSeparateReleaseChannels() {
        assertEquals(setOf("stable"), allowedUpdateChannels(UpdateCheckKind.STABLE))
        assertEquals(setOf("stable"), allowedUpdateChannels(UpdateCheckKind.AUTO))
        assertEquals(setOf("beta"), allowedUpdateChannels(UpdateCheckKind.BETA))
    }

    @Test fun releaseDiscoveryRequiresExactManifestSignatureAndTrustedRepoAssets() {
        val release = JSONObject().put("tag_name", "v2.0.5-beta").put("body", "notes").put(
            "assets", JSONArray()
                .put(asset(UPDATE_MANIFEST_ASSET, 100))
                .put(asset(UPDATE_MANIFEST_SIGNATURE_ASSET, 96))
                .put(asset("x-link-2.0.5-beta.apk", 1234))
        )
        val parsed = parseRelease(release, "nykleforse", "xlink-android")
        assertEquals("v2.0.5-beta", parsed.tagName)
        assertEquals(3, parsed.assets.size)
        assertEquals(UPDATE_MANIFEST_SIGNATURE_ASSET, parsed.manifestSignature.name)
    }

    @Test fun releaseDiscoveryRejectsMissingSignatureAndLookalikeHost() {
        val missing = JSONObject().put("tag_name", "v2.0.5").put(
            "assets", JSONArray().put(asset(UPDATE_MANIFEST_ASSET, 100))
        )
        assertThrows(IllegalStateException::class.java) { parseRelease(missing, "nykleforse", "xlink-android") }

        val hostile = JSONObject().put("tag_name", "v2.0.5").put(
            "assets", JSONArray()
                .put(asset(UPDATE_MANIFEST_ASSET, 100, "https://github.com.evil.test/x"))
                .put(asset(UPDATE_MANIFEST_SIGNATURE_ASSET, 96))
        )
        assertThrows(IllegalArgumentException::class.java) { parseRelease(hostile, "nykleforse", "xlink-android") }
    }

    @Test fun versionComparisonRemainsNumericAndStrict() {
        assertTrue(isNewerVersion("v2.0.5", "2.0.4"))
        assertTrue(isNewerVersion("1.10.0", "1.9.9"))
        assertFalse(isNewerVersion("1.2", "1.2.0"))
        assertFalse(isNewerVersion("2.0.3", "v2.0.4"))
    }

    @Test fun stableReleaseSupersedesPrereleaseOfSameVersion() {
        assertTrue(isNewerVersion("2.0.4", "2.0.4-beta"))
        assertFalse(isNewerVersion("2.0.4-beta", "2.0.4"))
        assertTrue(isNewerVersion("2.0.4-beta.10", "2.0.4-beta.2"))
        assertTrue(isNewerVersion("2.0.4-beta.1", "2.0.4-beta"))
        assertFalse(isNewerVersion("2.0.4+build.2", "2.0.4+build.1"))
        assertFalse(isNewerVersion("not-a-version", "2.0.4-beta"))
    }

    private fun asset(name: String, size: Long, url: String =
        "https://github.com/nykleforse/xlink-android/releases/download/v2.0.5/$name"
    ): JSONObject = JSONObject().put("name", name).put("browser_download_url", url).put("size", size)
}
