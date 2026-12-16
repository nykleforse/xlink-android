package com.example.p2pcodec2

import android.content.SharedPreferences
import java.io.File
import java.lang.reflect.Proxy
import java.nio.file.Files
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class BackupRepositoryTest {
    private val secret = "secret".toByteArray()
    private val snapshot = BackupSnapshot(3, 1L, "LOCAL", emptyList(), emptyList())

    @Test
    fun successValidatesPromotesCommitsPathThenDeletesDistinctOldBackup() = withRoot { root ->
        val old = File(root, "old.xlinkbak").also { it.writeBytes(byteArrayOf(8)) }
        val prefs = FakePrefs(old.absolutePath)
        val repository = BackupRepository()

        val result = repository.publishAutoBackup(root, prefs.proxy, snapshot, secret)

        assertEquals(File(root, "xlink_backup_auto.xlinkbak").absolutePath, result.absolutePath)
        assertEquals(3, result.readBytes()[8].toInt() and 0xFF)
        assertEquals(result.absolutePath, prefs.path)
        assertFalse(old.exists())
        assertNoTemporaryFiles(root)
    }

    @Test
    fun validationFailurePreservesExactPriorAndOldPath() = withRoot { root ->
        val destination = File(root, "xlink_backup_auto.xlinkbak").also { it.writeBytes(byteArrayOf(4, 5)) }
        val prefs = FakePrefs(destination.absolutePath)
        val repository = BackupRepository(envelopeDecoder = { _, _ -> error("invalid") })

        assertTrue(runCatching { repository.publishAutoBackup(root, prefs.proxy, snapshot, secret) }.isFailure)

        assertArrayEquals(byteArrayOf(4, 5), destination.readBytes())
        assertEquals(destination.absolutePath, prefs.path)
        assertNoTemporaryFiles(root)
    }

    @Test
    fun promotionFailureRollsBackExactPriorAndCleansPart() = withRoot { root ->
        val destination = File(root, "xlink_backup_auto.xlinkbak").also { it.writeBytes(byteArrayOf(6, 7)) }
        val prefs = FakePrefs(destination.absolutePath)
        val repository = BackupRepository(fileOperations = failingRename { source, _ -> source.name.endsWith(".part") })

        assertTrue(runCatching { repository.publishAutoBackup(root, prefs.proxy, snapshot, secret) }.isFailure)

        assertArrayEquals(byteArrayOf(6, 7), destination.readBytes())
        assertEquals(destination.absolutePath, prefs.path)
        assertNoTemporaryFiles(root)
    }

    @Test
    fun pathCommitFailureRollsBackStablePriorAndRetainsDistinctOldFile() = withRoot { root ->
        val destination = File(root, "xlink_backup_auto.xlinkbak").also { it.writeBytes(byteArrayOf(1, 2)) }
        val oldDistinct = File(root, "old.xlinkbak").also { it.writeBytes(byteArrayOf(9)) }
        val prefs = FakePrefs(oldDistinct.absolutePath, commitResult = false)
        val repository = BackupRepository()

        assertTrue(runCatching { repository.publishAutoBackup(root, prefs.proxy, snapshot, secret) }.isFailure)

        assertArrayEquals(byteArrayOf(1, 2), destination.readBytes())
        assertArrayEquals(byteArrayOf(9), oldDistinct.readBytes())
        assertEquals(oldDistinct.absolutePath, prefs.path)
        assertNoTemporaryFiles(root)
    }

    @Test
    fun pathCommitThrowRollsBackStablePriorAndRetainsDistinctOldFile() = withRoot { root ->
        val destination = File(root, "xlink_backup_auto.xlinkbak").also { it.writeBytes(byteArrayOf(2, 4)) }
        val oldDistinct = File(root, "old.xlinkbak").also { it.writeBytes(byteArrayOf(8)) }
        val prefs = FakePrefs(oldDistinct.absolutePath, commitThrows = true)

        assertTrue(runCatching {
            BackupRepository().publishAutoBackup(root, prefs.proxy, snapshot, secret)
        }.isFailure)

        assertArrayEquals(byteArrayOf(2, 4), destination.readBytes())
        assertArrayEquals(byteArrayOf(8), oldDistinct.readBytes())
        assertEquals(oldDistinct.absolutePath, prefs.path)
        assertNoTemporaryFiles(root)
    }

    @Test
    fun startupRecoversBackupBeforeAttemptAndPreservesItOnValidationFailure() = withRoot { root ->
        val backup = File(root, "xlink_backup_auto.xlinkbak.bak").also { it.writeBytes(byteArrayOf(3, 3)) }
        val destination = File(root, "xlink_backup_auto.xlinkbak")
        val prefs = FakePrefs(destination.absolutePath)
        val repository = BackupRepository(envelopeDecoder = { _, _ -> error("invalid") })

        assertTrue(runCatching { repository.publishAutoBackup(root, prefs.proxy, snapshot, secret) }.isFailure)

        assertArrayEquals(byteArrayOf(3, 3), destination.readBytes())
        assertFalse(backup.exists())
        assertNoTemporaryFiles(root)
    }

    private fun failingRename(shouldFail: (File, File) -> Boolean) = object : BackupFileOperations {
        override fun rename(source: File, destination: File): Boolean =
            if (shouldFail(source, destination)) false else source.renameTo(destination)
        override fun delete(file: File): Boolean = file.delete()
    }

    private fun assertNoTemporaryFiles(root: File) {
        assertFalse(File(root, "xlink_backup_auto.xlinkbak.part").exists())
        assertFalse(File(root, "xlink_backup_auto.xlinkbak.bak").exists())
    }

    private fun withRoot(block: (File) -> Unit) {
        val root = Files.createTempDirectory("backup-repository").toFile()
        try { block(root) } finally { root.deleteRecursively() }
    }

    private class FakePrefs(
        initialPath: String?,
        private val commitResult: Boolean = true,
        private val commitThrows: Boolean = false
    ) {
        var path: String? = initialPath
        val proxy: SharedPreferences = Proxy.newProxyInstance(
            SharedPreferences::class.java.classLoader,
            arrayOf(SharedPreferences::class.java)
        ) { _, method, args ->
            when (method.name) {
                "getString" -> if (args?.get(0) == BACKUP_KEY_LAST_PATH) path else args?.getOrNull(1)
                "edit" -> editorProxy()
                else -> error("Unexpected prefs call ${method.name}")
            }
        } as SharedPreferences

        private fun editorProxy(): SharedPreferences.Editor {
            var pending: String? = null
            lateinit var editor: SharedPreferences.Editor
            editor = Proxy.newProxyInstance(
                SharedPreferences.Editor::class.java.classLoader,
                arrayOf(SharedPreferences.Editor::class.java)
            ) { _, method, args ->
                when (method.name) {
                    "putString" -> { pending = args?.get(1) as String?; editor }
                    "commit" -> {
                        if (commitThrows) error("path commit threw")
                        if (commitResult) path = pending
                        commitResult
                    }
                    else -> error("Unexpected editor call ${method.name}")
                }
            } as SharedPreferences.Editor
            return editor
        }
    }
}
