package com.example.p2pcodec2

import java.io.File
import java.io.FileOutputStream

internal fun interface IncomingPhotoFilePersistence {
    fun store(chatId: String, transferId: String, photoBytes: ByteArray): File
}

internal interface IncomingPhotoFileOperations {
    fun rename(source: File, destination: File): Boolean
    fun delete(file: File): Boolean
}

private object DefaultIncomingPhotoFileOperations : IncomingPhotoFileOperations {
    override fun rename(source: File, destination: File): Boolean = source.renameTo(destination)
    override fun delete(file: File): Boolean = file.delete()
}

internal class DurableIncomingPhotoFileStore(
    private val photosRoot: File,
    private val operations: IncomingPhotoFileOperations = DefaultIncomingPhotoFileOperations
) : IncomingPhotoFilePersistence {
    override fun store(chatId: String, transferId: String, photoBytes: ByteArray): File {
        require(chatId.matches(Regex("^[A-Z0-9]{4,32}$"))) { "Invalid photo chat id" }
        require(PhotoPacketCodec.isSafeTransferId(transferId)) { "Invalid photo transfer id" }
        val root = photosRoot.canonicalFile
        val photoDir = File(root, chatId).canonicalFile
        require(photoDir.parentFile == root) { "Photo directory escapes storage root" }
        check(photoDir.isDirectory || photoDir.mkdirs()) { "Unable to create photo directory" }

        val part = containedFile(photoDir, "$transferId.jpg.part")
        val destination = containedFile(photoDir, "$transferId.jpg")
        val backup = containedFile(photoDir, "$transferId.jpg.bak")

        if (backup.exists()) {
            if (destination.exists()) {
                check(operations.delete(backup) || !backup.exists()) {
                    "Unable to remove stale photo backup"
                }
            } else {
                check(operations.rename(backup, destination)) {
                    "Unable to recover previous received photo"
                }
            }
        }

        try {
            FileOutputStream(part, false).use { output ->
                output.write(photoBytes)
                output.flush()
                output.fd.sync()
            }

            if (destination.exists()) {
                check(operations.rename(destination, backup)) {
                    "Unable to preserve previous received photo"
                }
                val promoted = operations.rename(part, destination)
                if (!promoted) {
                    check(operations.rename(backup, destination)) {
                        "Unable to restore previous received photo; backup retained"
                    }
                    error("Unable to finalize received photo")
                }
                check(operations.delete(backup) || !backup.exists()) {
                    "Unable to remove replaced photo backup"
                }
            } else {
                val promoted = operations.rename(part, destination)
                check(promoted) { "Unable to finalize received photo" }
            }
            return destination
        } finally {
            if (part.exists()) operations.delete(part)
        }
    }

    private fun containedFile(directory: File, name: String): File =
        File(directory, name).canonicalFile.also { file ->
            require(file.parentFile == directory) { "Photo path escapes storage directory" }
        }
}
