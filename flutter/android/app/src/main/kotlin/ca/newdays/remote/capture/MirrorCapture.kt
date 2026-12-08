// NEWDAYS: consent-free screen capture with the SUNMI Remote Control grant (spec PHASE5 s7.1, s2.7; wave 5.5).
//
// DisplayManager.createVirtualDisplay(name, w, h, dpi, imageReader.surface, AUTO_MIRROR | PUBLIC) mirrors the default
// display into an ImageReader without MediaProjection and without any consent, given CAPTURE_VIDEO_OUTPUT (probe
// check 4, method A, PASSED on the D3 Pro 2026-12-07: a full 1920x1080 frame of another app). Without the grant the
// call throws SecurityException: the caller falls back (CapabilityPolicy). Frames go to the same
// FFI.onVideoFrameUpdate path as upstream's MediaProjection ImageReader (MainService.createSurface).
// Licence: AGPL-3.0, as the rest of this repository (newdays/MODIFICATIONS.md).
package ca.newdays.remote.capture

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.PixelFormat
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.Image
import android.media.ImageReader
import android.os.Handler
import android.os.Looper
import android.util.Log
import ca.newdays.remote.CapabilityPolicy
import ca.newdays.remote.CaptureMode
import ca.newdays.remote.MirrorCheck
import java.nio.ByteBuffer

/**
 * One mirror at one size. Every callback runs on [handler]'s thread, and [release] runs there too, so a frame is never
 * read while its reader is being closed. [onCheck] is called once, with the first-frame result, on that thread.
 */
class MirrorCapture(
    context: Context,
    private val handler: Handler,
    private val onFrame: (ByteBuffer) -> Unit,
    private val onCheck: (MirrorCapture, MirrorCheck) -> Unit,
) : CaptureSource {
    private val ctx = context.applicationContext

    override val mode = CaptureMode.MIRROR

    var width = 0
        private set
    var height = 0
        private set
    var dpi = 0
        private set

    /** True while frames go to the core (between start and stop). */
    @Volatile
    var delivering = false
        private set

    // Written on the caller's thread in start (before the listener can run) and on the handler thread afterwards.
    @Volatile
    private var reader: ImageReader? = null

    @Volatile
    private var display: VirtualDisplay? = null

    @Volatile
    private var released = false

    // Handler thread only.
    private var checked = false
    private var frames = 0

    // The newest frame, kept open (one of the reader's 4 images) so [resume] can hand it to the core again at once.
    private var last: Image? = null

    private val checkTimeout = Runnable {
        if (!checked && !released) {
            checked = true
            onCheck(this, if (frames == 0) MirrorCheck.NO_FRAME else MirrorCheck.BLACK)
        }
    }

    @SuppressLint("WrongConstant") // PixelFormat.RGBA_8888, as upstream's ImageReader (MainService.createSurface).
    override fun start(width: Int, height: Int, dpi: Int): Boolean {
        if (released || reader != null) return false
        if (width <= 0 || height <= 0 || dpi <= 0) {
            Log.w(TAG, "mirror not started: screen size unknown")
            return false
        }
        val dm = ctx.getSystemService(Context.DISPLAY_SERVICE) as? DisplayManager ?: return false
        val r = try {
            ImageReader.newInstance(width, height, PixelFormat.RGBA_8888, 4)
        } catch (e: RuntimeException) {
            Log.w(TAG, "mirror ImageReader failed: ${e.javaClass.simpleName}")
            return false
        }
        r.setOnImageAvailableListener({ onImage(it) }, handler)
        val d = try {
            dm.createVirtualDisplay(DISPLAY_NAME, width, height, dpi, r.surface, CapabilityPolicy.MIRROR_FLAGS)
        } catch (e: SecurityException) {
            // No CAPTURE_VIDEO_OUTPUT (no SUNMI grant): never ask for anything, the policy falls back.
            Log.w(TAG, "mirror refused: SecurityException")
            null
        } catch (e: RuntimeException) {
            Log.w(TAG, "mirror failed: ${e.javaClass.simpleName}")
            null
        }
        if (d == null) {
            try { r.close() } catch (e: RuntimeException) {}
            return false
        }
        this.width = width
        this.height = height
        this.dpi = dpi
        reader = r
        display = d
        delivering = true
        handler.postDelayed(checkTimeout, CapabilityPolicy.MIRROR_CHECK_MS)
        return true
    }

    /**
     * Pause while the mirror lingers: the display loses its surface (upstream's reuseVirtualDisplay pattern,
     * `setSurface(null)`), so nothing is composed or copied until [resume].
     */
    fun pause() {
        delivering = false
        handler.post {
            if (!released) {
                try { display?.setSurface(null) } catch (e: RuntimeException) {}
            }
        }
    }

    /**
     * A session came back while the mirror lingered: deliver again and give the display its surface back. Setting the
     * surface makes the display compose a new frame, so a static screen still sends one (the core dropped its last
     * frame when stock stopCapture turned raw frames off; raw frames are on again before this runs).
     */
    fun resume() {
        if (released) return
        delivering = true
        handler.post {
            if (!released) {
                try { display?.setSurface(reader?.surface) } catch (e: RuntimeException) {}
                redeliverLast()
            }
        }
    }

    override fun stop() = pause()

    override fun release() {
        released = true
        delivering = false
        if (Looper.myLooper() == handler.looper) doRelease() else handler.post { doRelease() }
    }

    /** Handler thread: the core gets the newest frame again (until the display composes a new one). */
    private fun redeliverLast() {
        val image = last ?: return
        if (!delivering || released) return
        try {
            val buffer = image.planes[0].buffer
            buffer.rewind()
            onFrame(buffer)
        } catch (e: RuntimeException) {
            // The image went away with its reader: nothing to re-deliver.
        }
    }

    private fun doRelease() {
        handler.removeCallbacks(checkTimeout)
        try { last?.close() } catch (e: RuntimeException) {}
        last = null
        // As upstream: stop producing frames, then close the reader (which owns the surface).
        try { display?.release() } catch (e: RuntimeException) {}
        display = null
        try { reader?.close() } catch (e: RuntimeException) {}
        reader = null
    }

    private fun onImage(r: ImageReader) {
        if (released) return
        try {
            // acquireLatestImage must be called, or the listener is not called again.
            val image = r.acquireLatestImage() ?: return
            var keep = false
            try {
                frames++
                val plane = image.planes[0]
                val buffer = plane.buffer
                if (!checked && FrameCheck.looksNonBlack(buffer, image.width, image.height, plane.rowStride, plane.pixelStride)) {
                    checked = true
                    handler.removeCallbacks(checkTimeout)
                    onCheck(this, MirrorCheck.NON_BLACK)
                }
                if (delivering && !released) {
                    buffer.rewind()
                    onFrame(buffer)
                }
                if (!released) {
                    // Keep this frame for resume; the previous one goes back to the reader.
                    try { last?.close() } catch (e: RuntimeException) {}
                    last = image
                    keep = true
                }
            } finally {
                if (!keep) image.close()
            }
        } catch (e: RuntimeException) {
            // IllegalStateException after close, and the like: drop the frame (as upstream).
        }
    }

    companion object {
        private const val TAG = "NewdaysCapture"
        const val DISPLAY_NAME = "NewdaysMirror"
    }
}
