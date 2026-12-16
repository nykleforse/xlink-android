package com.example.p2pcodec2

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.media.AudioAttributes
import android.media.AudioDeviceInfo
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioRecord
import android.media.AudioTrack
import android.media.MediaRecorder
import android.media.audiofx.AcousticEchoCanceler
import android.media.audiofx.AutomaticGainControl
import android.media.audiofx.NoiseSuppressor
import android.util.Log
import androidx.core.content.ContextCompat

internal class Codec2AudioSession private constructor(
    val record: AudioRecord,
    val track: AudioTrack,
    val encoder: Codec2Bridge?,
    val decoder: Codec2Bridge?,
    val frameSize: Int,
    private val resources: CallAudioResources
) {
    val frameMs = ((frameSize * 1000L) / SAMPLE_RATE).coerceAtLeast(1L)

    fun closeInput() = resources.closeInput()
    fun closeOutput() = resources.closeOutput()

    fun stop() {
        // Unblock workers first; each worker releases its codec after leaving JNI.
        runCatching {
            if (record.state == AudioRecord.STATE_INITIALIZED && record.recordingState == AudioRecord.RECORDSTATE_RECORDING) record.stop()
        }.onFailure { Log.w("CallAudio", "Could not unblock microphone", it) }
        runCatching {
            if (track.state == AudioTrack.STATE_INITIALIZED && track.playState == AudioTrack.PLAYSTATE_PLAYING) track.pause()
        }.onFailure { Log.w("CallAudio", "Could not pause speaker", it) }
        runCatching { if (track.state == AudioTrack.STATE_INITIALIZED) track.flush() }
            .onFailure { Log.w("CallAudio", "Could not flush speaker", it) }
    }

    companion object {
        private const val SAMPLE_RATE = 8000

        fun open(context: Context, codecMode: Int?, rawFrameSize: Int, output: AudioDeviceInfo?): Codec2AudioSession =
            CallAudioResources.open(
                ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
            ) { resources ->
                val encoder = codecMode?.let { mode ->
                    Codec2Bridge(mode).also { resources.onInputRelease(it::release) }
                }
                val decoder = codecMode?.let { mode ->
                    Codec2Bridge(mode).also { resources.onOutputRelease(it::release) }
                }
                val frameSize = encoder?.samplesPerFrame() ?: rawFrameSize
                check(frameSize > 0 && (decoder == null || decoder.samplesPerFrame() == frameSize)) {
                    "Codec2 initialization failed"
                }
                val minRecord = AudioRecord.getMinBufferSize(
                    SAMPLE_RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT
                )
                val minTrack = AudioTrack.getMinBufferSize(
                    SAMPLE_RATE, AudioFormat.CHANNEL_OUT_MONO, AudioFormat.ENCODING_PCM_16BIT
                )
                check(minRecord > 0 && minTrack > 0) { "Audio format is unavailable" }
                if (ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
                    throw SecurityException("Microphone permission was revoked")
                }
                val record = AudioRecord(
                    MediaRecorder.AudioSource.MIC, SAMPLE_RATE, AudioFormat.CHANNEL_IN_MONO,
                    AudioFormat.ENCODING_PCM_16BIT, maxOf(minRecord, frameSize * 2 * 6)
                ).also { resources.onInputRelease(it::release) }
                check(record.state == AudioRecord.STATE_INITIALIZED) { "Microphone initialization failed" }
                val track = AudioTrack(
                    AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_VOICE_COMMUNICATION)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build(),
                    AudioFormat.Builder().setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                        .setSampleRate(SAMPLE_RATE).setChannelMask(AudioFormat.CHANNEL_OUT_MONO).build(),
                    maxOf(minTrack, frameSize * 2 * 12), AudioTrack.MODE_STREAM,
                    AudioManager.AUDIO_SESSION_ID_GENERATE
                ).also { resources.onOutputRelease(it::release) }
                check(track.state == AudioTrack.STATE_INITIALIZED) { "Speaker initialization failed" }
                if (output != null) track.preferredDevice = output
                if (NoiseSuppressor.isAvailable()) {
                    NoiseSuppressor.create(record.audioSessionId)?.also {
                        resources.onInputRelease(it::release)
                        it.enabled = true
                    }
                }
                if (AcousticEchoCanceler.isAvailable()) {
                    AcousticEchoCanceler.create(record.audioSessionId)?.also {
                        resources.onInputRelease(it::release)
                        it.enabled = true
                    }
                }
                if (AutomaticGainControl.isAvailable()) {
                    AutomaticGainControl.create(record.audioSessionId)?.also {
                        resources.onInputRelease(it::release)
                        it.enabled = true
                    }
                }
                resources.onInputRelease { if (record.recordingState == AudioRecord.RECORDSTATE_RECORDING) record.stop() }
                resources.onOutputRelease { if (track.playState == AudioTrack.PLAYSTATE_PLAYING) track.pause() }
                record.startRecording()
                check(record.recordingState == AudioRecord.RECORDSTATE_RECORDING) { "Microphone did not start" }
                track.play()
                check(track.playState == AudioTrack.PLAYSTATE_PLAYING) { "Speaker did not start" }
                Codec2AudioSession(record, track, encoder, decoder, frameSize, resources)
            }
    }
}
