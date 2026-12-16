package com.example.p2pcodec2

import java.io.ByteArrayInputStream
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class UpdateDownloaderTest {
    @Test fun verifiedDownloadFsyncPathPublishesOnlyMatchingZip() {
        val body = byteArrayOf(0x50, 0x4b, 0x03, 0x04) + ByteArray(20_000) { it.toByte() }
        val destination = File.createTempFile("xlink-final-", ".apk").also { it.delete() }
        val connection = FakeConnection(body)
        UpdateDownloader.downloadVerified(
            "https://github.com/nykleforse/xlink-android/releases/download/v2/app.apk",
            destination, body.size.toLong(), sha(body), connectionFactory = { connection }, onProgress = {}
        )
        assertArrayEquals(body, destination.readBytes())
        assertTrue(connection.disconnected)
        assertFalse(File(destination.parentFile, ".${destination.name}.part").exists())
        destination.delete()
    }

    @Test fun verifiedDownloadRejectsHashNonZipAndUntrustedRedirectWithoutPublishing() {
        val zip = byteArrayOf(0x50, 0x4b, 0x03, 0x04, 1)
        val destination = File.createTempFile("xlink-final-", ".apk").also { it.delete() }
        assertThrows(IllegalArgumentException::class.java) {
            UpdateDownloader.downloadVerified(
                "https://github.com/nykleforse/xlink-android/releases/download/v2/app.apk",
                destination, zip.size.toLong(), "0".repeat(64), connectionFactory = { FakeConnection(zip) }, onProgress = {}
            )
        }
        assertFalse(destination.exists())

        val redirect = FakeConnection(ByteArray(0), code = 302, location = "https://evil.test/app.apk")
        assertThrows(IllegalArgumentException::class.java) {
            UpdateDownloader.downloadVerified(
                "https://github.com/nykleforse/xlink-android/releases/download/v2/app.apk",
                destination, zip.size.toLong(), sha(zip), connectionFactory = { redirect }, onProgress = {}
            )
        }
        assertFalse(destination.exists())
    }

    @Test fun boundedFetchRequiresAllowedMime() {
        val body = "{}".toByteArray()
        val fetched = UpdateDownloader.fetchBytes(
            "https://github.com/nykleforse/xlink-android/releases/download/v2/x-link-update.json",
            10, setOf("application/json"), connectionFactory = { FakeConnection(body, mime = "application/json") }
        )
        assertArrayEquals(body, fetched)
        assertThrows(IllegalArgumentException::class.java) {
            UpdateDownloader.fetchBytes(
                "https://github.com/nykleforse/xlink-android/releases/download/v2/x-link-update.json",
                10, setOf("application/json"), connectionFactory = { FakeConnection(body, mime = "text/html") }
            )
        }
        assertThrows(IllegalArgumentException::class.java) {
            UpdateDownloader.fetchBytes(
                "https://github.com/nykleforse/xlink-android/releases/download/v2/x-link-update.json",
                10, setOf("application/json"), connectionFactory = {
                    FakeConnection(ByteArray(0), code = 204, mime = "application/json")
                }
            )
        }
    }

    private fun sha(bytes: ByteArray) = MessageDigest.getInstance("SHA-256").digest(bytes)
        .joinToString("") { "%02x".format(it) }

    private class FakeConnection(
        private val body: ByteArray,
        private val code: Int = 200,
        private val location: String? = null,
        private val mime: String = "application/octet-stream"
    ) : HttpURLConnection(URL("https://fake.test")) {
        var disconnected = false
        override fun connect() = Unit
        override fun disconnect() { disconnected = true }
        override fun usingProxy() = false
        override fun getResponseCode() = code
        override fun getHeaderField(name: String?) = if (name == "Location") location else null
        override fun getContentLengthLong() = body.size.toLong()
        override fun getContentLength() = body.size
        override fun getContentType() = mime
        override fun getInputStream() = ByteArrayInputStream(body)
    }
}
