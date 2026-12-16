package com.example.p2pcodec2

import java.security.AlgorithmParameters
import java.security.KeyFactory
import java.security.Signature
import java.security.interfaces.ECPublicKey
import java.security.spec.ECGenParameterSpec
import java.security.spec.ECParameterSpec
import java.security.spec.X509EncodedKeySpec
import org.json.JSONObject
import org.bouncycastle.util.encoders.Base64

internal data class SignedUpdateManifest(
    val repository: String,
    val channel: String,
    val tag: String,
    val packageName: String,
    val versionName: String,
    val versionCode: Long,
    val apkAsset: String,
    val apkSize: Long,
    val apkSha256: String
)

internal object UpdateManifestVerifier {
    fun verifyAndParse(
        manifestBytes: ByteArray,
        signatureBase64: String,
        publicKeyBase64: String,
        expectedRepository: String,
        expectedTag: String
    ): SignedUpdateManifest {
        require(publicKeyBase64.isNotBlank()) { "Signed updates are disabled: production public key is not configured" }
        val keyBytes = decodeBase64(publicKeyBase64, "Invalid update public key")
        val signatureBytes = decodeBase64(signatureBase64.trim(), "Invalid manifest signature")
        val key = KeyFactory.getInstance("EC").generatePublic(X509EncodedKeySpec(keyBytes)) as? ECPublicKey
            ?: throw IllegalArgumentException("Update public key is not EC")
        require(sameCurve(key.params, p256Parameters())) { "Update public key must use P-256" }
        val verified = Signature.getInstance("SHA256withECDSA").run {
            initVerify(key)
            update(manifestBytes)
            verify(signatureBytes)
        }
        require(verified) { "Update manifest signature verification failed" }

        val json = JSONObject(manifestBytes.toString(Charsets.UTF_8))
        val allowed = setOf(
            "schema", "repository", "channel", "tag", "packageName", "versionName",
            "versionCode", "apkAsset", "apkSize", "apkSha256"
        )
        require(json.keys().asSequence().toSet() == allowed) { "Unexpected update manifest fields" }
        require(json.get("schema") is Int) { "Manifest schema must be an integer" }
        listOf("repository", "channel", "tag", "packageName", "versionName", "apkAsset", "apkSha256")
            .forEach { field -> require(json.get(field) is String) { "Manifest $field must be a string" } }
        listOf("versionCode", "apkSize").forEach { field ->
            val value = json.get(field)
            require(value is Int || value is Long) { "Manifest $field must be an integer" }
        }
        require(json.getInt("schema") == 1) { "Unsupported update manifest schema" }
        val manifest = SignedUpdateManifest(
            repository = json.getString("repository"), channel = json.getString("channel"),
            tag = json.getString("tag"), packageName = json.getString("packageName"),
            versionName = json.getString("versionName"), versionCode = json.getLong("versionCode"),
            apkAsset = json.getString("apkAsset"), apkSize = json.getLong("apkSize"),
            apkSha256 = json.getString("apkSha256")
        )
        require(manifest.repository == expectedRepository) { "Manifest repository mismatch" }
        require(manifest.tag == expectedTag) { "Manifest tag mismatch" }
        require(manifest.channel in setOf("stable", "beta")) { "Invalid update channel" }
        require(manifest.packageName.matches(Regex("[A-Za-z][A-Za-z0-9_]*(?:\\.[A-Za-z][A-Za-z0-9_]*)+"))) { "Invalid manifest package" }
        require(manifest.versionName.isNotBlank() && manifest.versionName.length <= 64) { "Invalid manifest version" }
        require(manifest.versionCode > 0) { "Invalid manifest version code" }
        require(manifest.apkAsset.matches(Regex("[A-Za-z0-9._-]+\\.apk"))) { "Invalid manifest APK asset" }
        require(manifest.apkSize in 1..UpdateDownloader.MAX_APK_BYTES) { "Invalid manifest APK size" }
        require(manifest.apkSha256.matches(Regex("[0-9a-f]{64}"))) { "Invalid manifest APK SHA-256" }
        return manifest
    }

    private fun decodeBase64(value: String, message: String): ByteArray {
        val canonicalStandardBase64 = Regex(
            "(?:[A-Za-z0-9+/]{4})*(?:[A-Za-z0-9+/]{2}==|[A-Za-z0-9+/]{3}=)?"
        )
        require(value.isNotEmpty() && value.length % 4 == 0 && canonicalStandardBase64.matches(value)) {
            message
        }
        val decoded = runCatching { Base64.decode(value) }
            .getOrElse { throw IllegalArgumentException(message) }
        require(Base64.toBase64String(decoded) == value) { message }
        return decoded
    }

    private fun p256Parameters(): ECParameterSpec = AlgorithmParameters.getInstance("EC").run {
        init(ECGenParameterSpec("secp256r1"))
        getParameterSpec(ECParameterSpec::class.java)
    }

    private fun sameCurve(left: ECParameterSpec, right: ECParameterSpec): Boolean =
        left.curve == right.curve && left.generator == right.generator &&
            left.order == right.order && left.cofactor == right.cofactor
}
