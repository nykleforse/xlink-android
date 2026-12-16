package com.example.p2pcodec2

import java.util.Calendar
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class BackupWorkerPolicyTest {
    @Test
    fun workerDecisionsFailClosedAndSkipOnlyMissingAccount() {
        assertEquals(BackupWorkDecision.RETRY, backupWorkDecision(false, false, false))
        assertEquals(BackupWorkDecision.SUCCESS, backupWorkDecision(true, false, false))
        assertEquals(BackupWorkDecision.RETRY, backupWorkDecision(true, true, false))
        assertEquals(BackupWorkDecision.SUCCESS, backupWorkDecision(true, true, true))
    }

    @Test
    fun periodicScheduleIsUniqueDailyAndUsesBoundedBackoff() {
        val noon = Calendar.getInstance().apply {
            set(2026, Calendar.AUGUST, 13, 12, 0, 0)
            set(Calendar.MILLISECOND, 0)
        }.timeInMillis
        val spec = BackupWorker.scheduleSpec(noon)

        assertEquals("daily_backup", spec.uniqueName)
        assertEquals(24L * 60L * 60L * 1000L, spec.intervalMs)
        assertEquals(30L * 60L * 1000L, spec.backoffMs)
        assertEquals(16L * 60L * 60L * 1000L, spec.initialDelayMs)
        assertTrue(spec.initialDelayMs in 60_000L..(24L * 60L * 60L * 1000L))
    }
}
