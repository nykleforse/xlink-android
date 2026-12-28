package com.example.p2pcodec2

import org.json.JSONObject

internal const val UPDATE_MANIFEST_ASSET = "x-link-update.json"
internal const val UPDATE_MANIFEST_SIGNATURE_ASSET = "x-link-update.json.sig"

internal data class ReleaseAsset(val name: String, val url: String, val size: Long)

internal data class ReleaseDiscovery(
    val tagName: String,
    val releaseNotes: String,
    val manifest: ReleaseAsset,
    val manifestSignature: ReleaseAsset,
    val assets: Map<String, ReleaseAsset>
)

internal data class ReleaseInfo(
    val tagName: String,
    val apkUrl: String,
    val releaseNotes: String,
    val manifest: SignedUpdateManifest
)

internal fun allowedUpdateChannels(kind: UpdateCheckKind): Set<String> = when (kind) {
    UpdateCheckKind.BETA -> setOf("beta")
    UpdateCheckKind.STABLE, UpdateCheckKind.AUTO -> setOf("stable")
}

internal fun parseRelease(json: JSONObject, expectedOwner: String, expectedRepo: String): ReleaseDiscovery {
    val tag = json.getString("tag_name").trim()
    require(tag.matches(Regex("v?[0-9]+(?:\\.[0-9]+){1,3}(?:-[0-9A-Za-z.-]+)?"))) { "Invalid release tag" }
    val notes = json.optString("body", "").take(300)
    val parsedAssets = linkedMapOf<String, ReleaseAsset>()
    val assets = json.getJSONArray("assets")
    for (i in 0 until assets.length()) {
        val item = assets.getJSONObject(i)
        val name = item.getString("name")
        require(name !in parsedAssets) { "Duplicate release asset: $name" }
        val asset = ReleaseAsset(name, item.getString("browser_download_url"), item.getLong("size"))
        require(asset.size in 1..UpdateDownloader.MAX_APK_BYTES) { "Invalid release asset size" }
        require(UpdateDownloader.isTrustedDiscoveryAssetUrl(asset.url, expectedOwner, expectedRepo)) {
            "Untrusted release asset URL"
        }
        parsedAssets[name] = asset
    }
    val manifest = parsedAssets[UPDATE_MANIFEST_ASSET]
        ?: error("Missing signed update manifest in release $tag")
    val manifestSignature = parsedAssets[UPDATE_MANIFEST_SIGNATURE_ASSET]
        ?: error("Missing update manifest signature in release $tag")
    require(manifest.size <= UpdateDownloader.MAX_MANIFEST_BYTES) { "Update manifest is too large" }
    require(manifestSignature.size <= UpdateDownloader.MAX_SIGNATURE_BYTES) { "Manifest signature is too large" }
    return ReleaseDiscovery(tag, notes, manifest, manifestSignature, parsedAssets)
}

/** Returns true when [latest] has higher SemVer-style precedence than [current]. */
internal fun isNewerVersion(latest: String, current: String): Boolean {
    val left = parseComparableVersion(latest) ?: return false
    val right = parseComparableVersion(current) ?: return false

    for (i in 0 until maxOf(left.core.size, right.core.size)) {
        val comparison = compareNumericIdentifier(
            left.core.getOrElse(i) { "0" },
            right.core.getOrElse(i) { "0" }
        )
        if (comparison != 0) return comparison > 0
    }

    if (left.prerelease == null) return right.prerelease != null
    if (right.prerelease == null) return false
    for (i in 0 until maxOf(left.prerelease.size, right.prerelease.size)) {
        val l = left.prerelease.getOrNull(i) ?: return false
        val r = right.prerelease.getOrNull(i) ?: return true
        val lNumeric = l.all(Char::isDigit)
        val rNumeric = r.all(Char::isDigit)
        val comparison = when {
            lNumeric && rNumeric -> compareNumericIdentifier(l, r)
            lNumeric -> -1
            rNumeric -> 1
            else -> l.compareTo(r)
        }
        if (comparison != 0) return comparison > 0
    }
    return false
}

private data class ComparableVersion(val core: List<String>, val prerelease: List<String>?)

private val comparableVersionPattern = Regex(
    "^v?([0-9]+(?:\\.[0-9]+){1,3})(?:-([0-9A-Za-z-]+(?:\\.[0-9A-Za-z-]+)*))?(?:\\+[0-9A-Za-z-]+(?:\\.[0-9A-Za-z-]+)*)?$"
)

private fun parseComparableVersion(value: String): ComparableVersion? {
    val match = comparableVersionPattern.matchEntire(value.trim()) ?: return null
    return ComparableVersion(
        core = match.groupValues[1].split('.'),
        prerelease = match.groupValues[2].takeIf(String::isNotEmpty)?.split('.')
    )
}

private fun compareNumericIdentifier(left: String, right: String): Int {
    val normalizedLeft = left.trimStart('0').ifEmpty { "0" }
    val normalizedRight = right.trimStart('0').ifEmpty { "0" }
    return normalizedLeft.length.compareTo(normalizedRight.length)
        .takeIf { it != 0 }
        ?: normalizedLeft.compareTo(normalizedRight)
}
