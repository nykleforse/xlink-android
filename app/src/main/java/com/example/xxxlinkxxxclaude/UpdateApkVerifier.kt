package com.example.p2pcodec2

import android.content.Context
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.os.Build
import java.io.File
import java.security.MessageDigest

internal data class UpdateApkMetadata(
    val packageName: String,
    val versionName: String,
    val versionCode: Long,
    val currentSignerSha256: Set<String>,
    val signerLineageSha256: Set<String>
)

internal fun validateUpdateApk(manifest: SignedUpdateManifest, candidate: UpdateApkMetadata, installed: UpdateApkMetadata) {
    require(candidate.packageName == manifest.packageName && candidate.packageName == installed.packageName) { "Update package name mismatch" }
    require(candidate.versionName == manifest.versionName) { "Update version name mismatch" }
    require(candidate.versionCode == manifest.versionCode) { "Update version code mismatch" }
    require(candidate.versionCode > installed.versionCode) { "Update is not newer than installed app" }
    require(candidate.currentSignerSha256.isNotEmpty() && installed.currentSignerSha256.isNotEmpty()) {
        "APK signer information unavailable"
    }
    val exactCurrentMatch = candidate.currentSignerSha256 == installed.currentSignerSha256
    val validForwardRotation = candidate.currentSignerSha256.size == 1 &&
        installed.currentSignerSha256.size == 1 &&
        candidate.signerLineageSha256.containsAll(candidate.currentSignerSha256) &&
        candidate.signerLineageSha256.containsAll(installed.currentSignerSha256)
    require(exactCurrentMatch || validForwardRotation) { "APK signer does not match installed app" }
}

internal class UpdateApkVerifier(private val context: Context) {
    fun verify(apk: File, manifest: SignedUpdateManifest) {
        val flags = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            PackageManager.GET_SIGNING_CERTIFICATES
        } else {
            @Suppress("DEPRECATION")
            PackageManager.GET_SIGNATURES
        }
        @Suppress("DEPRECATION")
        val candidate = context.packageManager.getPackageArchiveInfo(apk.absolutePath, flags)
            ?: error("Downloaded file is not a valid APK")
        @Suppress("DEPRECATION")
        val installed = context.packageManager.getPackageInfo(context.packageName, flags)
        validateUpdateApk(manifest, candidate.toMetadata(), installed.toMetadata())
    }

    private fun PackageInfo.toMetadata(): UpdateApkMetadata = UpdateApkMetadata(
        packageName = packageName,
        versionName = versionName.orEmpty(),
        versionCode = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) longVersionCode else {
            @Suppress("DEPRECATION") versionCode.toLong()
        },
        currentSignerSha256 = currentSigners().mapTo(linkedSetOf()) { certificate ->
            MessageDigest.getInstance("SHA-256").digest(certificate.toByteArray()).toHex()
        },
        signerLineageSha256 = signerLineage().mapTo(linkedSetOf()) { certificate ->
            MessageDigest.getInstance("SHA-256").digest(certificate.toByteArray()).toHex()
        }
    )

    private fun PackageInfo.currentSigners(): List<android.content.pm.Signature> =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            signingInfo?.apkContentsSigners.orEmpty().toList()
        } else {
            @Suppress("DEPRECATION") signatures.orEmpty().toList()
        }

    private fun PackageInfo.signerLineage(): List<android.content.pm.Signature> {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            val info = signingInfo ?: return emptyList()
            info.signingCertificateHistory.orEmpty().toList().ifEmpty {
                info.apkContentsSigners.orEmpty().toList()
            }
        } else {
            @Suppress("DEPRECATION") signatures.orEmpty().toList()
        }
    }

    private fun ByteArray.toHex(): String = joinToString("") { "%02x".format(it) }
}
