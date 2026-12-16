package com.example.p2pcodec2

import android.content.Context
import android.util.Log
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.util.Calendar
import java.util.concurrent.TimeUnit

internal enum class BackupWorkDecision { SUCCESS, RETRY }

internal fun backupWorkDecision(
    securePrefsAvailable: Boolean,
    hasAccount: Boolean,
    repositorySucceeded: Boolean
): BackupWorkDecision = when {
    !securePrefsAvailable -> BackupWorkDecision.RETRY
    !hasAccount -> BackupWorkDecision.SUCCESS
    repositorySucceeded -> BackupWorkDecision.SUCCESS
    else -> BackupWorkDecision.RETRY
}

internal data class BackupScheduleSpec(
    val uniqueName: String,
    val intervalMs: Long,
    val initialDelayMs: Long,
    val backoffMs: Long
)

class BackupWorker(ctx: Context, params: WorkerParameters) : CoroutineWorker(ctx, params) {
    override suspend fun doWork(): Result = withContext(Dispatchers.IO) {
        val prefs = when (val result = SecurePrefs.open(applicationContext)) {
            is SecurePrefsResult.Open -> result.prefs
            is SecurePrefsResult.Unavailable -> {
                Log.w(LOG_TAG, "Secure prefs unavailable: ${result.cause.javaClass.simpleName}: ${result.cause.message}")
                return@withContext Result.retry()
            }
        }
        val localId = prefs.getString(BACKUP_KEY_LOCAL_ID, null)
        val selection = selectCurrentAccountBackupSecret(
            localId = localId,
            v2SecretB64 = prefs.getString(BACKUP_KEY_V2_SECRET, null),
            legacyV1SecretB64 = prefs.getString(BACKUP_KEY_PHOTO_SECRET, null)
        )
        when (selection) {
            BackupSecretSelection.NoAccount -> return@withContext Result.success()
            is BackupSecretSelection.Unavailable -> {
                Log.e(LOG_TAG, "Auto-backup credential unavailable: ${selection.reason}")
                return@withContext Result.retry()
            }
            is BackupSecretSelection.Available -> Unit
        }

        try {
            val snapshot = BackupSnapshotCodec.collect(prefs, System.currentTimeMillis())
            val directory = applicationContext.getExternalFilesDir(null) ?: applicationContext.filesDir
            BackupRepository().publishAutoBackup(directory, prefs, snapshot, selection.secret)
            Result.success()
        } catch (error: Exception) {
            Log.e(LOG_TAG, "Auto-backup failed: ${error.javaClass.simpleName}: ${error.message}")
            Result.retry()
        } finally {
            selection.secret.fill(0)
        }
    }

    companion object {
        private const val LOG_TAG = "BackupWorker"
        internal const val WORK_NAME = "daily_backup"
        internal const val INTERVAL_MS = 24L * 60L * 60L * 1000L
        internal const val BACKOFF_MS = 30L * 60L * 1000L

        fun schedule(context: Context) {
            val spec = scheduleSpec(System.currentTimeMillis())
            val request = PeriodicWorkRequestBuilder<BackupWorker>(spec.intervalMs, TimeUnit.MILLISECONDS)
                .setInitialDelay(spec.initialDelayMs, TimeUnit.MILLISECONDS)
                .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, spec.backoffMs, TimeUnit.MILLISECONDS)
                .setConstraints(Constraints.Builder().build())
                .addTag(spec.uniqueName)
                .build()
            WorkManager.getInstance(context).enqueueUniquePeriodicWork(
                spec.uniqueName,
                ExistingPeriodicWorkPolicy.KEEP,
                request
            )
        }

        internal fun scheduleSpec(nowMs: Long): BackupScheduleSpec = BackupScheduleSpec(
            uniqueName = WORK_NAME,
            intervalMs = INTERVAL_MS,
            initialDelayMs = millisUntilNextFourAm(nowMs),
            backoffMs = BACKOFF_MS
        )

        internal fun millisUntilNextFourAm(nowMs: Long = System.currentTimeMillis()): Long {
            val now = Calendar.getInstance().apply { timeInMillis = nowMs }
            val target = Calendar.getInstance().apply {
                timeInMillis = nowMs
                set(Calendar.HOUR_OF_DAY, 4)
                set(Calendar.MINUTE, 0)
                set(Calendar.SECOND, 0)
                set(Calendar.MILLISECOND, 0)
                if (!after(now)) add(Calendar.DAY_OF_MONTH, 1)
            }
            return (target.timeInMillis - nowMs).coerceAtLeast(60_000L)
        }
    }
}
