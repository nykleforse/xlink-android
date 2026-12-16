package com.example.p2pcodec2

import java.io.Closeable

/** Recording and playback workers release only the resources they own. */
internal class CallAudioResources : Closeable {
    private val input = mutableListOf<() -> Unit>()
    private val output = mutableListOf<() -> Unit>()

    @Synchronized
    fun onInputRelease(action: () -> Unit) { input += action }

    @Synchronized
    fun onOutputRelease(action: () -> Unit) { output += action }

    fun closeInput() = release(take(input))
    fun closeOutput() = release(take(output))

    override fun close() = release(listOf({ closeOutput() }, { closeInput() }))

    @Synchronized
    private fun take(actions: MutableList<() -> Unit>): List<() -> Unit> =
        actions.asReversed().toList().also { actions.clear() }

    private fun release(actions: List<() -> Unit>) {
        var failure: Throwable? = null
        for (action in actions) {
            try {
                action()
            } catch (error: Throwable) {
                if (failure == null) failure = error else if (failure !== error) failure.addSuppressed(error)
            }
        }
        failure?.let { throw it }
    }

    companion object {
        fun <T> open(hasPermission: Boolean, acquire: (CallAudioResources) -> T): T {
            if (!hasPermission) throw SecurityException("Microphone permission is required")
            val resources = CallAudioResources()
            try {
                return acquire(resources)
            } catch (error: Throwable) {
                try {
                    resources.close()
                } catch (cleanupError: Throwable) {
                    if (cleanupError !== error) error.addSuppressed(cleanupError)
                }
                throw error
            }
        }
    }
}
