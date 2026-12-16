package com.example.p2pcodec2

import java.io.Closeable
import java.nio.ByteBuffer
import java.util.TreeMap

/** Packet state belongs to one call; closing also gates late worker publication. */
internal class VoiceSession : Closeable {
    private val frames = TreeMap<Int, ByteArray>()
    private var txSequence = 0
    private var rxSequence: Int? = null
    private var closed = false
    @Volatile var sent = 0
        private set
    @Volatile var received = 0
        private set
    @Volatile var played = 0
        private set

    @Synchronized
    fun send(encoded: ByteArray, transport: (ByteArray) -> Boolean): Boolean {
        if (closed) return false
        val packet = ByteBuffer.allocate(HEADER_BYTES + encoded.size).putInt(txSequence++).put(encoded).array()
        return transport(packet).also { if (it) sent++ }
    }

    @Synchronized
    fun receive(packet: ByteArray, expectedPayloadBytes: Int): Boolean {
        if (closed || packet.size < HEADER_BYTES + expectedPayloadBytes) return false
        val buffer = ByteBuffer.wrap(packet)
        val sequence = buffer.int
        val encoded = ByteArray(packet.size - HEADER_BYTES)
        buffer.get(encoded)
        frames[sequence] = encoded
        received++
        while (frames.size > MAX_JITTER_FRAMES) frames.pollFirstEntry()
        return true
    }

    @Synchronized
    fun nextFrame(): ByteArray? {
        if (closed) return null
        if (rxSequence == null) {
            if (frames.size < START_JITTER_FRAMES) return null
            rxSequence = frames.firstKey()
        }
        val sequence = rxSequence ?: return null
        val first = if (frames.isEmpty()) null else frames.firstKey()
        if (first != null && sequence < first) {
            rxSequence = first + 1
            return frames.remove(first)
        }
        if (!frames.containsKey(sequence) && first != null && first - sequence > MAX_MISSING_FRAMES) {
            rxSequence = first + 1
            return frames.remove(first)
        }
        rxSequence = sequence + 1
        frames.headMap(sequence).clear()
        return frames.remove(sequence)
    }

    @Synchronized
    fun didPlay() { if (!closed) played++ }

    @Synchronized
    override fun close() {
        closed = true
        frames.clear()
    }

    private companion object {
        const val HEADER_BYTES = 4
        const val START_JITTER_FRAMES = 3
        const val MAX_JITTER_FRAMES = 24
        const val MAX_MISSING_FRAMES = 6
    }
}
