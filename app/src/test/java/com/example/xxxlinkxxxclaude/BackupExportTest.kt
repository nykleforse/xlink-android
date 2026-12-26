package com.example.p2pcodec2

import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.OutputStream
import org.junit.Assert.*
import org.junit.Test

class BackupExportTest {
    private val repository = BackupRepository()
    private val envelope = byteArrayOf(1, 2, 3)

    @Test fun providerReturningNoStreamCannotReportSuccess() {
        assertThrows(IOException::class.java) { repository.writeExport(null, envelope) }
    }

    @Test fun successfulWriteClosesStreamBeforeReturning() {
        var closed = false
        val output = object : ByteArrayOutputStream() {
            override fun close() { closed = true; super.close() }
        }
        repository.writeExport(output, envelope)
        assertArrayEquals(envelope, output.toByteArray())
        assertTrue(closed)
    }

    @Test fun writeFailurePropagatesAndStillCloses() {
        var closed = false
        val output = object : OutputStream() {
            override fun write(value: Int) { throw IOException("write failed") }
            override fun close() { closed = true }
        }
        assertThrows(IOException::class.java) { repository.writeExport(output, envelope) }
        assertTrue(closed)
    }

    @Test fun closeFailureCannotReportSuccess() {
        val output = object : ByteArrayOutputStream() {
            override fun close() { throw IOException("close failed") }
        }
        assertThrows(IOException::class.java) { repository.writeExport(output, envelope) }
    }
}
