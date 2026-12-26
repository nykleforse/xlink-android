package com.example.p2pcodec2

import android.content.SharedPreferences
import java.io.File
import java.io.FileOutputStream
import java.io.OutputStream
import java.io.IOException

internal interface BackupFileOperations {
    fun rename(source: File, destination: File): Boolean
    fun delete(file: File): Boolean
}

private object DefaultBackupFileOperations : BackupFileOperations {
    override fun rename(source: File, destination: File) = source.renameTo(destination)
    override fun delete(file: File) = file.delete()
}

internal class BackupRepository(
    private val envelopeEncoder: (BackupSnapshot, ByteArray) -> ByteArray = { snapshot, secret ->
        BackupEnvelopeCodec.encodeV3(
            BackupSnapshotCodec.encode(snapshot).toByteArray(Charsets.UTF_8),
            secret
        )
    },
    private val envelopeDecoder: (ByteArray, ByteArray) -> BackupSnapshot = { bytes, secret ->
        BackupSnapshotCodec.decode(
            BackupEnvelopeCodec.decode(bytes, secret).toString(Charsets.UTF_8)
        )
    },
    private val fileOperations: BackupFileOperations = DefaultBackupFileOperations
) {
    fun encode(snapshot: BackupSnapshot, secret: ByteArray): ByteArray =
        envelopeEncoder(snapshot, secret)

    fun decode(bytes: ByteArray, secret: ByteArray): BackupSnapshot =
        envelopeDecoder(bytes, secret)

    fun writeExport(output: OutputStream?, envelope: ByteArray) {
        (output ?: throw IOException("Cannot open backup destination")).use { it.write(envelope) }
    }

    @android.annotation.SuppressLint("ApplySharedPref")
    fun publishAutoBackup(
        directory: File,
        prefs: SharedPreferences,
        snapshot: BackupSnapshot,
        secret: ByteArray
    ): File {
        check(snapshot.version == BACKUP_SNAPSHOT_VERSION)
        check(snapshot.localId.isNotBlank())
        check(directory.isDirectory || directory.mkdirs())
        val destination = File(directory, "xlink_backup_auto.xlinkbak")
        val part = File(directory, "xlink_backup_auto.xlinkbak.part")
        val backup = File(directory, "xlink_backup_auto.xlinkbak.bak")
        val previousPath = prefs.getString(BACKUP_KEY_LAST_PATH, null)
        recover(destination, backup)
        try {
            FileOutputStream(part, false).use { output ->
                output.write(encode(snapshot, secret))
                output.flush()
                output.fd.sync()
            }
            val verified = decode(part.readBytes(), secret)
            check(verified.version == BACKUP_SNAPSHOT_VERSION && verified.localId == snapshot.localId)

            val hadDestination = destination.exists()
            if (hadDestination) check(fileOperations.rename(destination, backup))
            if (!fileOperations.rename(part, destination)) {
                if (hadDestination) check(fileOperations.rename(backup, destination))
                error("Backup promotion failed")
            }
            val pathCommitted = try {
                prefs.edit().putString(BACKUP_KEY_LAST_PATH, destination.absolutePath).commit()
            } catch (_: Exception) {
                false
            }
            if (!pathCommitted) {
                fileOperations.delete(destination)
                if (hadDestination) check(fileOperations.rename(backup, destination))
                error("Backup path commit failed")
            }
            fileOperations.delete(backup)
            if (!previousPath.isNullOrBlank() && previousPath != destination.absolutePath) {
                fileOperations.delete(File(previousPath))
            }
            return destination
        } finally {
            fileOperations.delete(part)
        }
    }

    private fun recover(destination: File, backup: File) {
        if (!backup.exists()) return
        if (destination.exists()) fileOperations.delete(backup)
        else check(fileOperations.rename(backup, destination))
    }
}
