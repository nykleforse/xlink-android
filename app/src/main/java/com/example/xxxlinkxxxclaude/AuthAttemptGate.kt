package com.example.p2pcodec2

/** Tracks a single asynchronous auth attempt. Call from the UI thread. */
internal class AuthAttemptGate {
    private var nextAttempt = 0L
    private var runningAttempt: Long? = null

    val isRunning: Boolean get() = runningAttempt != null

    fun begin(): Long? {
        if (isRunning) return null
        return (++nextAttempt).also { runningAttempt = it }
    }

    fun finish(attempt: Long): Boolean {
        if (runningAttempt != attempt) return false
        reset()
        return true
    }

    fun reset() {
        runningAttempt = null
    }
}
