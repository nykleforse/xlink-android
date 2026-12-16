package com.example.p2pcodec2

import org.junit.Assert.assertThrows
import org.junit.Test

class UpdateApkVerifierTest {
    private val manifest = SignedUpdateManifest(
        "nykleforse/xlink-android", "beta", "v2.0.5-beta", "com.example.xxxlinkxxx",
        "2.0.5-beta", 2005, "x-link.apk", 100, "a".repeat(64)
    )

    @Test fun acceptsMatchingNewerPackageAndSignerLineage() {
        validateUpdateApk(manifest, metadata(2005, setOf("old")), metadata(2004, setOf("old")))
        validateUpdateApk(
            manifest,
            metadata(2005, setOf("new"), setOf("old", "new")),
            metadata(2004, setOf("old"))
        )
    }

    @Test fun rejectsSignerPackageVersionAndDowngradeMismatches() {
        assertThrows(IllegalArgumentException::class.java) {
            validateUpdateApk(manifest, metadata(2005, setOf("attacker")), metadata(2004, setOf("old")))
        }
        assertThrows(IllegalArgumentException::class.java) {
            validateUpdateApk(manifest, metadata(2005, setOf("old"), pkg = "evil.app"), metadata(2004, setOf("old")))
        }
        assertThrows(IllegalArgumentException::class.java) {
            validateUpdateApk(manifest, metadata(2004, setOf("old")), metadata(2004, setOf("old")))
        }
        assertThrows(IllegalArgumentException::class.java) {
            validateUpdateApk(
                manifest,
                metadata(2005, setOf("old")),
                metadata(2004, setOf("new"), setOf("old", "new"))
            )
        }
        assertThrows(IllegalArgumentException::class.java) {
            validateUpdateApk(
                manifest,
                metadata(2005, setOf("old", "attacker")),
                metadata(2004, setOf("old"))
            )
        }
    }

    private fun metadata(
        code: Long,
        current: Set<String>,
        lineage: Set<String> = current,
        pkg: String = "com.example.xxxlinkxxx"
    ) = UpdateApkMetadata(
        pkg, if (code == 2005L) "2.0.5-beta" else "2.0.4-beta", code, current, lineage
    )
}
