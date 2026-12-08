// NEWDAYS: capture lifecycle of upstream's MainService with the SUNMI grant (spec PHASE5 s7.1, wave 5.5). Called from
// `// NEWDAYS` hooks in MainService (applied by newdays/apply-config.sh), in both flavors:
//  - startCapture -> newdaysStartCapture -> [start]: the first authorized session (upstream's add_connection handler),
//    a rotation or a half-scale change (updateScreenInfo restarts capture), or the fallback restart below;
//  - stopCapture -> [stop]: the last non-file-transfer session ended (Rust "stop_capture"), or one of those restarts;
//  - rustSetByName "stop_capture" -> [onSessionsEnded], just before its stopCapture: every session has ended;
//  - onDestroy -> [release].
// The decisions are in CaptureLifecycle (pure, JUnit); this object does the Android work they ask for.
// Licence: AGPL-3.0, as the rest of this repository (newdays/MODIFICATIONS.md).
package ca.newdays.remote.capture

import android.content.Context
import android.content.pm.PackageManager
import android.os.Handler
import android.os.HandlerThread
import android.os.Process
import android.os.SystemClock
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
    private val lifecycle = CaptureLifecycle(BuildConfig.NEWDAYS_POS)
    private var source: MirrorCapture? = null
    private var service: WeakReference<MainService>? = null

    /** The capture path in use (logged on change as "captureMode=<wire>"; for getStatus in wave 5.3). */
    @Volatile
    var mode: CaptureMode = CaptureMode.NONE
        private set

    private val lingerRelease = Runnable {
        synchronized(NewdaysCapture) {
            if (lifecycle.releaseDue(SystemClock.uptimeMillis())) {
                source?.release()
                source = null
                Log.i(TAG, "mirror released (no session for ${CapabilityPolicy.CAPTURE_LINGER_MS / 1000} s)")
            }
        }
    }

    /**
     * MainService.startCapture (under MainService's lock, screen info already updated, raw frames already enabled so
     * the mirror's first frame reaches the core). True: the mirror delivers frames. False: no capture (pos without the
     * grant: `none`). Null: not ours, upstream's MediaProjection path runs (dev fallback).
     */
    @Synchronized
    fun start(service: MainService, width: Int, height: Int, dpi: Int): Boolean? {
        this.service = WeakReference(service)
        handler.removeCallbacks(lingerRelease)
        val granted = granted(service, CapabilityPolicy.PERMISSION_CAPTURE)
        val size = MirrorSize(width, height, dpi)
        return when (val plan = lifecycle.start(granted, size)) {
            is StartPlan.Other -> {
                if (plan.releaseOld) freeSource()
                report(plan.mode)
            }
            StartPlan.Resume -> {
                // The lingering mirror: give it its surface back, which makes the display compose a fresh frame (the
                // core dropped its last frame when stock stopCapture turned raw frames off), and re-send the newest.
                source?.resume()
                report(CaptureMode.MIRROR)
            }
            is StartPlan.Create -> {
                if (plan.releaseOld) freeSource() // size changed (rotation, half scale): a new mirror at the new size
                val mirror = MirrorCapture(service, handler, { FFI.onVideoFrameUpdate(it) }, ::onCheck)
                if (mirror.start(width, height, dpi)) {
                    source = mirror
                    lifecycle.created(size)
                    Log.i(TAG, "mirror created ${width}x$height dpi=$dpi")
                    report(CaptureMode.MIRROR)
                } else {
                    report(lifecycle.createFailed(granted))
                }
            }
        }
    }

    /**
     * MainService.stopCapture: pause the mirror now (no surface: nothing is composed or copied while it lingers),
     * free it after [CapabilityPolicy.CAPTURE_LINGER_MS]. A held finger or key is released (a rotation restart
     * changes the coordinates; at the end of the sessions nothing may stay pressed).
     */
    @Synchronized
    fun stop() {
        val at = lifecycle.stop(SystemClock.uptimeMillis())
        if (at != null) {
            source?.pause()
            handler.removeCallbacks(lingerRelease)
            handler.postAtTime(lingerRelease, at)
        }
        NewdaysInput.releaseHeld()
    }

    /** Rust stop_capture (every session has ended), just before its stopCapture: the next session decides again. */
    @Synchronized
    fun onSessionsEnded() {
        lifecycle.sessionsEnded()
        NewdaysInput.allSessionsEnded()
    }

    /** MainService.onDestroy: free everything now. */
    @Synchronized
    fun release() {
        handler.removeCallbacks(lingerRelease)
        lifecycle.released()
        freeSource()
        NewdaysInput.allSessionsEnded()
    }

    private fun freeSource() {
        source?.release()
        source = null
    }

    /** First-frame check of [mirror] (capture thread). A failure hands the session to the fallback path. */
    private fun onCheck(mirror: MirrorCapture, check: MirrorCheck) {
        val svc = synchronized(this) {
            if (mirror !== source) return
            if (!lifecycle.checked(check)) {
                Log.i(TAG, "mirror check: ${check.name.lowercase()}")
                return
            }
            Log.w(TAG, "mirror check: ${check.name.lowercase()}: falling back")
            freeSource()
            service?.get()
        } ?: return
        // Outside our lock (MainService's lock comes first, as on every other path): restart capture, which now
        // takes the fallback (dev: upstream's MediaProjection; pos: none). mirrorFailed stays set until the sessions
        // end, so this restart does not try the mirror again.
        try {
            svc.stopCapture()
            svc.startCapture()
        } catch (e: RuntimeException) {
            Log.w(TAG, "capture fallback failed: ${e.javaClass.simpleName}")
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
