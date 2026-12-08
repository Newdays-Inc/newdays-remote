// NEWDAYS: capture lifecycle of upstream's MainService with the SUNMI grant (spec PHASE5 s7.1, wave 5.5). Called from
// `// NEWDAYS` hooks in MainService (applied by newdays/apply-config.sh), in both flavors:
//  - startCapture -> newdaysStartCapture -> [start]: the first authorized session (upstream's add_connection handler),
//    a rotation or a half-scale change (updateScreenInfo restarts capture);
//  - stopCapture -> [stop]: the last non-file-transfer session ended (Rust "stop_capture"), or a restart;
//  - onDestroy -> [release].
// Licence: AGPL-3.0, as the rest of this repository (newdays/MODIFICATIONS.md).
package ca.newdays.remote.capture

import android.content.Context
import android.content.pm.PackageManager
import android.os.Handler
import android.os.HandlerThread
import android.os.Process
import android.util.Log
import androidx.core.content.ContextCompat
import ca.newdays.remote.CapabilityPolicy
import ca.newdays.remote.CaptureMode
import ca.newdays.remote.MirrorCheck
import ca.newdays.remote.input.NewdaysInput
import com.carriez.flutter_hbb.BuildConfig
import com.carriez.flutter_hbb.MainService
import ffi.FFI
import java.lang.ref.WeakReference

object NewdaysCapture {
    private const val TAG = "NewdaysCapture"

    // One thread for the mirror's frames, its first-frame check and the linger timer (process lifetime).
    private val handler: Handler by lazy {
        Handler(HandlerThread("NewdaysCapture", Process.THREAD_PRIORITY_DISPLAY).apply { start() }.looper)
    }

    // Guarded by this object's lock.
    private var source: MirrorCapture? = null
    private var mirrorFailed = false
    private var service: WeakReference<MainService>? = null

    // True while a failed mirror hands the session over to the fallback (stopCapture + startCapture).
    @Volatile
    private var restarting = false

    /** The capture path in use (logged on change as "captureMode=<wire>"; for getStatus in wave 5.3). */
    @Volatile
    var mode: CaptureMode = CaptureMode.NONE
        private set

    private val lingerRelease = Runnable {
        synchronized(NewdaysCapture) {
            val s = source
            if (s != null && !s.delivering) {
                s.release()
                source = null
                Log.i(TAG, "mirror released (no session for ${CapabilityPolicy.CAPTURE_LINGER_MS / 1000} s)")
            }
        }
    }

    /**
     * MainService.startCapture (under MainService's lock, screen info already updated). True: the mirror delivers
     * frames. False: no capture (pos without the grant: `none`). Null: not ours, upstream's MediaProjection path runs
     * (dev fallback).
     */
    @Synchronized
    fun start(service: MainService, width: Int, height: Int, dpi: Int): Boolean? {
        this.service = WeakReference(service)
        val pos = BuildConfig.NEWDAYS_POS
        val granted = granted(service, CapabilityPolicy.PERMISSION_CAPTURE)
        val decided = CapabilityPolicy.capture(pos, granted, mirrorFailed)
        if (decided != CaptureMode.MIRROR) return report(decided)
        handler.removeCallbacks(lingerRelease)
        val current = source
        if (current != null && current.width == width && current.height == height && current.dpi == dpi) {
            current.resume()
            return report(CaptureMode.MIRROR)
        }
        current?.release() // size changed (rotation, half scale): a new mirror at the new size
        source = null
        val mirror = MirrorCapture(service, handler, { FFI.onVideoFrameUpdate(it) }, ::onCheck)
        if (!mirror.start(width, height, dpi)) {
            mirrorFailed = true
            return report(CapabilityPolicy.capture(pos, granted, true))
        }
        source = mirror
        return report(CaptureMode.MIRROR)
    }

    /** MainService.stopCapture: stop delivering now, free the mirror after [CapabilityPolicy.CAPTURE_LINGER_MS]. */
    @Synchronized
    fun stop() {
        val s = source
        if (s != null) {
            s.stop()
            handler.removeCallbacks(lingerRelease)
            handler.postDelayed(lingerRelease, CapabilityPolicy.CAPTURE_LINGER_MS)
        }
        if (!restarting) {
            // The sessions are over: the next one tries the mirror again (and re-decides input).
            mirrorFailed = false
            NewdaysInput.reset()
        }
    }

    /** MainService.onDestroy: free everything now. */
    @Synchronized
    fun release() {
        handler.removeCallbacks(lingerRelease)
        source?.release()
        source = null
        NewdaysInput.reset()
    }

    /** First-frame check of [mirror] (capture thread). A failure hands the session to the fallback path. */
    private fun onCheck(mirror: MirrorCapture, check: MirrorCheck) {
        val pos = BuildConfig.NEWDAYS_POS
        val svc = synchronized(this) {
            if (mirror !== source) return
            if (!CapabilityPolicy.mirrorFailsOn(pos, check)) {
                Log.i(TAG, "mirror check: ${check.name.lowercase()}")
                return
            }
            Log.w(TAG, "mirror check: ${check.name.lowercase()}: falling back")
            mirrorFailed = true
            mirror.release()
            source = null
            service?.get()
        } ?: return
        // Outside our lock (MainService's lock comes first, as on every other path): restart capture, which now
        // takes the fallback (dev: upstream's MediaProjection; pos: none).
        restarting = true
        try {
            svc.stopCapture()
            svc.startCapture()
        } catch (e: RuntimeException) {
            Log.w(TAG, "capture fallback failed: ${e.javaClass.simpleName}")
        } finally {
            restarting = false
        }
    }

    private fun report(m: CaptureMode): Boolean? {
        if (m != mode) {
            mode = m
            Log.i(TAG, "captureMode=${m.wire}")
        }
        return when (m) {
            CaptureMode.MIRROR -> true
            CaptureMode.NONE -> false
            CaptureMode.MEDIA_PROJECTION -> null
        }
    }

    private fun granted(context: Context, permission: String): Boolean =
        ContextCompat.checkSelfPermission(context, permission) == PackageManager.PERMISSION_GRANTED
}
