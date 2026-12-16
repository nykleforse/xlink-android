package com.example.p2pcodec2

import java.io.File
import java.nio.file.Files
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class IncomingPhotoFileStoreTest {
    @Test
    fun successfulStoreSyncsToFinalPathAndRemovesPart() {
        withTempRoot { root ->
            val store = DurableIncomingPhotoFileStore(root)
            val bytes = byteArrayOf(1, 2, 3, 4)

            val destination = store.store("ALICE001", "transfer-1", bytes)

            assertEquals(File(root, "ALICE001/transfer-1.jpg").absolutePath, destination.absolutePath)
            assertArrayEquals(bytes, destination.readBytes())
            assertFalse(File(root, "ALICE001/transfer-1.jpg.part").exists())
        }
    }

    @Test
    fun retryOverwritesSameFinalPathWithoutLeavingPart() {
        withTempRoot { root ->
            val store = DurableIncomingPhotoFileStore(root)
            val first = store.store("ALICE001", "transfer-1", byteArrayOf(1, 2))
            val second = store.store("ALICE001", "transfer-1", byteArrayOf(9, 8, 7))

            assertEquals(first.absolutePath, second.absolutePath)
            assertArrayEquals(byteArrayOf(9, 8, 7), second.readBytes())
            assertFalse(File(root, "ALICE001/transfer-1.jpg.part").exists())
            assertFalse(File(root, "ALICE001/transfer-1.jpg.bak").exists())
        }
    }

    @Test
    fun blockedPromotionRestoresPriorFinalAndCleansPartAndBackup() {
        withTempRoot { root ->
            val photoDir = File(root, "ALICE001").also { assertTrue(it.mkdirs()) }
            val destination = File(photoDir, "transfer-1.jpg").also {
                it.writeBytes(byteArrayOf(4, 5, 6))
            }
            val store = DurableIncomingPhotoFileStore(
                root,
                operationsFailing { source, _ -> source.name.endsWith(".part") }
            )

            val result = runCatching {
                store.store("ALICE001", "transfer-1", byteArrayOf(1, 2, 3))
            }

            assertTrue(result.isFailure)
            assertArrayEquals(byteArrayOf(4, 5, 6), destination.readBytes())
            assertFalse(File(photoDir, "transfer-1.jpg.part").exists())
            assertFalse(File(photoDir, "transfer-1.jpg.bak").exists())
        }
    }

    @Test
    fun startupRecoversBackupWhenDestinationMissing() {
        withTempRoot { root ->
            val photoDir = File(root, "ALICE001").also { assertTrue(it.mkdirs()) }
            val destination = File(photoDir, "transfer-1.jpg")
            val backup = File(photoDir, "transfer-1.jpg.bak").also {
                it.writeBytes(byteArrayOf(7, 7, 7))
            }
            val store = DurableIncomingPhotoFileStore(
                root,
                operationsFailing { source, target ->
                    source == destination && target == backup
                }
            )

            val result = runCatching {
                store.store("ALICE001", "transfer-1", byteArrayOf(1, 2, 3))
            }

            assertTrue(result.isFailure)
            assertArrayEquals(byteArrayOf(7, 7, 7), destination.readBytes())
            assertFalse(backup.exists())
            assertFalse(File(photoDir, "transfer-1.jpg.part").exists())
        }
    }

    @Test
    fun unsafeIdsCannotEscapePhotoRoot() {
        withTempRoot { root ->
            val store = DurableIncomingPhotoFileStore(root)

            assertTrue(runCatching {
                store.store("ALICE001", "../escape", byteArrayOf(1))
            }.isFailure)
            assertTrue(runCatching {
                store.store("../escape", "transfer-1", byteArrayOf(1))
            }.isFailure)
            assertFalse(File(root.parentFile, "escape.jpg").exists())
        }
    }

    private fun operationsFailing(
        shouldFailRename: (File, File) -> Boolean
    ): IncomingPhotoFileOperations = object : IncomingPhotoFileOperations {
        override fun rename(source: File, destination: File): Boolean =
            if (shouldFailRename(source, destination)) false else source.renameTo(destination)

        override fun delete(file: File): Boolean = file.delete()
    }

    private fun withTempRoot(block: (File) -> Unit) {
        val root = Files.createTempDirectory("incoming-photo-store").toFile()
        try {
            block(root)
        } finally {
            root.deleteRecursively()
        }
    }
}
