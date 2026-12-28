package com.example.p2pcodec2

import android.content.Context
import android.os.Handler
import android.os.Looper
import org.webrtc.Camera2Enumerator
import org.webrtc.CameraVideoCapturer
import org.webrtc.EglBase
import org.webrtc.PeerConnectionFactory
import org.webrtc.SurfaceTextureHelper
import org.webrtc.VideoSource
import org.webrtc.VideoTrack

/** Owns one local track and its capture pipeline. Public methods run on the main thread. */
internal class VideoCaptureSession private constructor(
    private val capturer: CameraVideoCapturer,
    private val helper: SurfaceTextureHelper,
    private val source: VideoSource,
    val track: VideoTrack,
    private val frontCamera: String?,
    private val backCamera: String?,
    private val onChanged: () -> Unit,
    private val onError: () -> Unit
) : AutoCloseable {
    private val mainHandler = Handler(Looper.getMainLooper())
    @Volatile private var captureGeneration = 0L
    private var capturing = false
    private var switching = false
    private var closed = false
    var isFrontFacing = frontCamera != null
        private set

    val isEnabled: Boolean get() = capturing && !closed
    val canSwitch: Boolean get() = isEnabled && !switching && frontCamera != null && backCamera != null

    fun setEnabled(enabled: Boolean) {
        if (closed || enabled == capturing) return
        if (enabled) {
            captureGeneration++
            capturing = true
            try {
                capturer.startCapture(640, 360, 15)
                check(track.setEnabled(true))
            } catch (_: Exception) {
                disable()
                onError()
            }
        } else {
            disable()
        }
    }

    private fun disable() {
        captureGeneration++
        capturing = false
        switching = false
        runCatching { track.setEnabled(false) }
        try {
            capturer.stopCapture()
        } catch (_: InterruptedException) {
            Thread.currentThread().interrupt()
        } catch (_: RuntimeException) {
            onError()
        }
    }

    fun switchCamera() {
        if (!canSwitch) return
        val target = if (isFrontFacing) backCamera else frontCamera
        val generation = captureGeneration
        switching = true
        capturer.switchCamera(object : CameraVideoCapturer.CameraSwitchHandler {
            override fun onCameraSwitchDone(isFrontCamera: Boolean) {
                mainHandler.post {
                    if (closed) return@post
                    // A completed switch changes the capturer's selected device even after pause.
                    isFrontFacing = isFrontCamera
                    if (generation == captureGeneration) switching = false
                    onChanged()
                }
            }

            override fun onCameraSwitchError(errorDescription: String) {
                mainHandler.post {
                    if (closed || generation != captureGeneration) return@post
                    switching = false
                    onChanged()
                    onError()
                }
            }
        }, checkNotNull(target))
    }

    private fun captureFailed() {
        val generation = captureGeneration
        mainHandler.post {
            if (!isEnabled || generation != captureGeneration) return@post
            disable()
            onChanged()
            onError()
        }
    }

    override fun close() {
        if (closed) return
        closed = true
        if (capturing) disable()
        runCatching { capturer.dispose() }
        runCatching { track.dispose() }
        runCatching { source.dispose() }
        runCatching { helper.dispose() }
    }

    companion object {
        fun open(
            context: Context,
            factory: PeerConnectionFactory,
            eglContext: EglBase.Context,
            onChanged: () -> Unit,
            onError: () -> Unit
        ): VideoCaptureSession {
            check(Camera2Enumerator.isSupported(context))
            val enumerator = Camera2Enumerator(context)
            val cameras = enumerator.deviceNames
            val front = cameras.firstOrNull(enumerator::isFrontFacing)
            val back = cameras.firstOrNull(enumerator::isBackFacing)
            val camera = checkNotNull(front ?: back ?: cameras.firstOrNull())
            var session: VideoCaptureSession? = null
            val events = object : CameraVideoCapturer.CameraEventsHandler {
                override fun onCameraError(errorDescription: String) { session?.captureFailed() }
                override fun onCameraDisconnected() { session?.captureFailed() }
                override fun onCameraFreezed(errorDescription: String) { session?.captureFailed() }
                override fun onCameraOpening(cameraName: String) {}
                override fun onFirstFrameAvailable() {}
                override fun onCameraClosed() {}
            }
            val capturer = checkNotNull(enumerator.createCapturer(camera, events))
            var helper: SurfaceTextureHelper? = null
            var source: VideoSource? = null
            var track: VideoTrack? = null
            try {
                val textureHelper = checkNotNull(SurfaceTextureHelper.create("CallCamera", eglContext))
                helper = textureHelper
                val videoSource = factory.createVideoSource(false)
                source = videoSource
                capturer.initialize(textureHelper, context.applicationContext, videoSource.capturerObserver)
                val videoTrack = factory.createVideoTrack("call-video", videoSource)
                track = videoTrack
                check(videoTrack.setEnabled(false))
                return VideoCaptureSession(capturer, textureHelper, videoSource, videoTrack, front, back, onChanged, onError)
                    .also { session = it }
            } catch (error: Exception) {
                runCatching { capturer.dispose() }
                runCatching { track?.dispose() }
                runCatching { source?.dispose() }
                runCatching { helper?.dispose() }
                throw error
            }
        }
    }
}
