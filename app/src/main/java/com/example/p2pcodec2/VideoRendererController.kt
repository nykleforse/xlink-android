package com.example.p2pcodec2

import org.webrtc.EglBase
import org.webrtc.RendererCommon
import org.webrtc.SurfaceViewRenderer
import org.webrtc.VideoTrack

/** Owns the view initialization and sink attachments for one call, on the main thread. */
internal class VideoRendererController(
    eglContext: EglBase.Context,
    private val preview: SurfaceViewRenderer,
    private val remote: SurfaceViewRenderer
) : AutoCloseable {
    private var localTrack: VideoTrack? = null
    private var remoteTrack: VideoTrack? = null
    private var closed = false

    init {
        try {
            remote.init(eglContext, null)
            remote.setScalingType(RendererCommon.ScalingType.SCALE_ASPECT_FIT)
            preview.init(eglContext, null)
            preview.setScalingType(RendererCommon.ScalingType.SCALE_ASPECT_FILL)
        } catch (error: Exception) {
            close()
            throw error
        }
    }

    fun showLocal(track: VideoTrack?, mirror: Boolean) {
        if (closed) return
        preview.setMirror(mirror)
        if (localTrack === track) return
        localTrack?.removeSink(preview)
        localTrack = track
        if (track == null) preview.clearImage() else track.addSink(preview)
    }

    fun showRemote(track: VideoTrack?) {
        if (closed || remoteTrack === track) return
        remoteTrack?.removeSink(remote)
        remoteTrack = track
        if (track == null) remote.clearImage() else track.addSink(remote)
    }

    override fun close() {
        if (closed) return
        closed = true
        runCatching { localTrack?.removeSink(preview) }
        runCatching { remoteTrack?.removeSink(remote) }
        localTrack = null
        remoteTrack = null
        runCatching { preview.release() }
        runCatching { remote.release() }
    }
}
