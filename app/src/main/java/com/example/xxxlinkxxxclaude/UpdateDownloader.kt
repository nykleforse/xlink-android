package com.example.p2pcodec2

import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URI
import java.net.URL
import java.security.MessageDigest
import kotlinx.coroutines.CancellationException

internal object UpdateDownloader {
    const val MAX_APK_BYTES = 250L * 1024L * 1024L
    const val MAX_MANIFEST_BYTES = 64L * 1024L
    const val MAX_SIGNATURE_BYTES = 1024L
    private const val MAX_GITHUB_JSON_BYTES = 2L * 1024L * 1024L
    private const val MAX_REDIRECTS = 5
    private val trustedHosts = setOf("github.com", "objects.githubusercontent.com", "release-assets.githubusercontent.com")

    internal fun isTrustedReleaseAssetUrl(value: String): Boolean = runCatching {
        val uri = URI(value)
        uri.scheme == "https" && uri.userInfo == null && uri.port == -1 && uri.host?.lowercase() in trustedHosts
    }.getOrDefault(false)

    internal fun isTrustedDiscoveryAssetUrl(value: String, owner: String, repo: String): Boolean = runCatching {
        val uri = URI(value)
        isTrustedReleaseAssetUrl(value) && uri.host.equals("github.com", ignoreCase = true) &&
            uri.path.startsWith("/$owner/$repo/releases/download/")
    }.getOrDefault(false)

    internal fun fetchBytes(
        url: String,
        maxBytes: Long,
        allowedContentTypes: Set<String>,
        connectionFactory: (String) -> HttpURLConnection = ::openConnection
    ): ByteArray = withConnection(url, maxBytes, allowedContentTypes, connectionFactory) { conn, declaredLength ->
        val capacity = if (declaredLength in 0..maxBytes) declaredLength.toInt() else 1024
        val output = ByteArrayOutputStream(capacity)
        copyBounded(conn, maxBytes, output::write)
        output.toByteArray()
    }

    internal fun fetchGitHubReleaseJson(url: String, owner: String, repo: String): ByteArray {
        val uri = URI(url)
        val expectedPaths = setOf("/repos/$owner/$repo/releases/latest", "/repos/$owner/$repo/releases")
        require(uri.scheme == "https" && uri.userInfo == null && uri.port == -1 &&
            uri.host.equals("api.github.com", ignoreCase = true) && uri.path in expectedPaths &&
            (uri.query == null || uri.path.endsWith("/releases") && uri.query == "per_page=20")) {
            "Untrusted GitHub API URL"
        }
        val conn = openConnection(url)
        try {
            conn.instanceFollowRedirects = false
            conn.connectTimeout = 10_000
            conn.readTimeout = 10_000
            conn.setRequestProperty("Accept", "application/vnd.github+json")
            conn.setRequestProperty("User-Agent", "X-Link-UpdateChecker")
            conn.connect()
            require(conn.responseCode == 200) { "GitHub API returned HTTP ${conn.responseCode}" }
            val contentType = conn.contentType?.substringBefore(';')?.trim()?.lowercase()
            require(contentType in setOf("application/json", "application/vnd.github+json")) {
                "Unexpected GitHub API content type"
            }
            val length = conn.contentLength.toLong()
            require(length == -1L || length in 0..MAX_GITHUB_JSON_BYTES) { "GitHub response is too large" }
            val output = ByteArrayOutputStream(if (length >= 0) length.toInt() else 8192)
            copyBounded(conn, MAX_GITHUB_JSON_BYTES, output::write)
            return output.toByteArray()
        } finally {
            runCatching { conn.disconnect() }
        }
    }

    /** Downloads into a sibling temp file, fsyncs, verifies, then atomically publishes [dest]. */
    internal fun downloadVerified(
        apkUrl: String,
        dest: File,
        expectedSize: Long,
        expectedSha256: String,
        isCancelled: () -> Boolean = { false },
        connectionFactory: (String) -> HttpURLConnection = ::openConnection,
        onProgress: (Int) -> Unit
    ) {
        require(expectedSize in 1..MAX_APK_BYTES) { "Invalid APK size" }
        require(expectedSha256.matches(Regex("[0-9a-f]{64}"))) { "Invalid APK SHA-256" }
        dest.parentFile?.mkdirs()
        val temp = File.createTempFile(".${dest.name}.", ".part", dest.parentFile)
        try {
            withConnection(
                apkUrl,
                MAX_APK_BYTES,
                setOf("application/vnd.android.package-archive", "application/octet-stream"),
                connectionFactory
            ) { conn, declaredLength ->
                require(declaredLength == -1L || declaredLength == expectedSize) { "APK size differs from signed manifest" }
                val digest = MessageDigest.getInstance("SHA-256")
                var downloaded = 0L
                FileOutputStream(temp).use { output ->
                    val buffer = ByteArray(16_384)
                    conn.inputStream.use { input ->
                        while (true) {
                            if (isCancelled()) throw CancellationException("Download cancelled")
                            val count = input.read(buffer)
                            if (count == -1) break
                            downloaded += count
                            require(downloaded <= expectedSize && downloaded <= MAX_APK_BYTES) { "APK exceeds signed size" }
                            output.write(buffer, 0, count)
                            digest.update(buffer, 0, count)
                            onProgress(((downloaded * 100L) / expectedSize).toInt())
                        }
                    }
                    output.fd.sync()
                }
                require(downloaded == expectedSize) { "APK is truncated" }
                require(digest.digest().toHex() == expectedSha256) { "APK SHA-256 mismatch" }
                require(temp.inputStream().use { input ->
                    val header = ByteArray(4)
                    input.read(header) == 4 && header.contentEquals(byteArrayOf(0x50, 0x4b, 0x03, 0x04))
                }) { "Downloaded file is not an APK/ZIP" }
            }
            if (dest.exists()) {
                require(dest.length() == expectedSize && sha256(dest) == expectedSha256) {
                    "Refusing to overwrite an existing update"
                }
                return
            }
            check(temp.renameTo(dest)) { "Could not publish verified update" }
        } finally {
            if (temp.exists()) temp.delete()
        }
    }

    private fun <T> withConnection(
        initialUrl: String,
        maxBytes: Long,
        allowedContentTypes: Set<String>,
        connectionFactory: (String) -> HttpURLConnection,
        block: (HttpURLConnection, Long) -> T
    ): T {
        var current = validateUrl(initialUrl)
        repeat(MAX_REDIRECTS + 1) { redirectCount ->
            val conn = connectionFactory(current.toString())
            try {
                conn.instanceFollowRedirects = false
                conn.connectTimeout = 15_000
                conn.readTimeout = 60_000
                conn.connect()
                val code = conn.responseCode
                if (code in setOf(301, 302, 303, 307, 308)) {
                    check(redirectCount < MAX_REDIRECTS) { "Too many update redirects" }
                    val location = conn.getHeaderField("Location") ?: error("Redirect with no Location header")
                    current = validateUrl(current.resolve(location).toString())
                    return@repeat
                }
                require(code == 200) { "Update server returned HTTP $code" }
                val contentType = conn.contentType?.substringBefore(';')?.trim()?.lowercase()
                require(contentType in allowedContentTypes) { "Unexpected update content type" }
                val length = conn.contentLength.toLong()
                require(length == -1L || length in 0..maxBytes) { "Update response is too large" }
                return block(conn, length)
            } finally {
                runCatching { conn.disconnect() }
            }
        }
        error("Too many update redirects")
    }

    private fun copyBounded(conn: HttpURLConnection, maxBytes: Long, write: (ByteArray, Int, Int) -> Unit) {
        var total = 0L
        conn.inputStream.use { input ->
            val buffer = ByteArray(8_192)
            while (true) {
                val count = input.read(buffer)
                if (count == -1) return
                total += count
                require(total <= maxBytes) { "Update response is too large" }
                write(buffer, 0, count)
            }
        }
    }

    private fun validateUrl(value: String): URI {
        require(isTrustedReleaseAssetUrl(value)) { "Untrusted update URL" }
        return URI(value)
    }

    private fun openConnection(value: String): HttpURLConnection = URL(value).openConnection() as HttpURLConnection

    private fun sha256(file: File): String {
        val digest = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { input ->
            val buffer = ByteArray(16_384)
            while (true) {
                val count = input.read(buffer)
                if (count == -1) break
                digest.update(buffer, 0, count)
            }
        }
        return digest.digest().toHex()
    }

    private fun ByteArray.toHex(): String = joinToString("") { "%02x".format(it) }
}
