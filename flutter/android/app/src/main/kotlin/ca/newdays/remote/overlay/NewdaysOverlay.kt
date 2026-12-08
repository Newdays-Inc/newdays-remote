// NEWDAYS: the supporter overlay (spec PHASE5 s6, wave 5.4), both flavors. Called from:
//  - NewdaysInput.mouse / touch (MainService.rustPointerInput, Rust threads): [route] runs MouseRouter in front of every
//    input sink, logs raw masks on change (s6.5 step 1) and applies the overlay actions;
//  - `// NEWDAYS` hooks in MainService (applied by newdays/apply-config.sh): [onRustEvent] (rustSetByName: add_connection
//    authorized / newdays_remove_connection), [onAllSessionsEnded] (stop_capture), [onServiceStop] (onDestroy).
// The window is shown while at least one authorized screen session exists and removed with its ink at the end. Its type
// comes from CapabilityPolicy.overlay: TYPE_ACCESSIBILITY_OVERLAY through upstream's accessibility service (dev), else
// TYPE_APPLICATION_OVERLAY at alpha 0.8 (Android 12+ lets touches through it), else none. Nothing is ever requested:
// a missing grant means no window (pos zero prompts, P6). The window never takes touches or focus.
// Logs: masks, the overlay type and the show-taps result; never a position or ink.
// Licence: AGPL-3.0, as the rest of this repository (newdays/MODIFICATIONS.md).
package ca.newdays.remote.overlay

import android.content.Context
import android.content.res.Resources
import android.graphics.PixelFormat
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.provider.Settings
import android.util.Log
import android.view.WindowManager
import ca.newdays.remote.CapabilityPolicy
import ca.newdays.remote.OverlayMode
import ca.newdays.remote.PosEvent
import ca.newdays.remote.PosEvents
import com.carriez.flutter_hbb.BuildConfig
import com.carriez.flutter_hbb.InputService
import com.carriez.flutter_hbb.SCREEN_INFO

object NewdaysOverlay {
    private const val TAG = "NewdaysOverlay"

    private val main = Handler(Looper.getMainLooper())

    // Guarded by this object's lock (Rust threads).
    private val sessions = OverlaySessions()
    private val maskLog = MaskLog()
    private val router = MouseRouter(
        (MouseRouter.DRAW_THRESHOLD_DP * Resources.getSystem().displayMetrics.density + 0.5f).toInt(),
    )

    // Guarded by its own monitor (shared with OverlayView.onDraw).
    private val model = OverlayModel()

    // The view while a window is shown; read on Rust threads to request a redraw.
    @Volatile
    private var view: OverlayView? = null

    // Main thread only.
    private var windowManager: WindowManager? = null
    private var showTaps: ShowTaps? = null

    /** The overlay in use (getStatus `overlay` during a session, s4.5); NONE between sessions. */
    @Volatile
    var mode: OverlayMode = OverlayMode.NONE
        private set

    /** s6.4 debug record `showTapsControl`: null before the first session, else whether show_touches could be set. */
    @Volatile
    var showTapsControl: Boolean? = null
        private set

    /**
     * Rust thread (NewdaysInput): route one pointer event. Returns the mask to hand to the input path, or null when the
     * overlay tools consume it (nothing reaches the POS app). [kind] 0 = touch, 1 = mouse.
     */
    fun route(kind: Int, mask: Int, x: Int, y: Int): Int? {
        val r: Route
        synchronized(this) {
            if (maskLog.changed(kind, mask)) Log.i(TAG, "pointer kind=$kind mask=$mask")
            r = if (kind == 1) {
                // The same pixels as InjectInputSink: capture coordinates times SCREEN_INFO.scale, clamped to the screen.
                val scale = SCREEN_INFO.scale
                router.mouse(mask, x, y, scale, SCREEN_INFO.width * scale - 1, SCREEN_INFO.height * scale - 1)
            } else {
                router.touch(mask)
            }
        }
        apply(r.actions)
        return r.forward
    }

    /** MainService.rustSetByName (Rust thread), both flavors: authorized session starts and every session end. */
    fun onRustEvent(context: Context, name: String, arg1: String) {
        if (name != PosEvents.EVT_ADD_CONNECTION && name != PosEvents.EVT_REMOVE_CONNECTION) return
        when (val e = PosEvents.parse(name, arg1)) {
            is PosEvent.Authorized -> {
                val first = synchronized(this) { sessions.authorized(e.id, e.isFileTransfer) }
                if (first) main.post { start(context) }
            }
            is PosEvent.Removed -> {
                var removal = OverlaySessions.Removal.NOT_COUNTED
                val actions = synchronized(this) {
                    removal = sessions.removed(e.id)
                    // An end of a session that was never counted (file transfer, ...) changes nothing.
                    OverlaySessions.routerOnEnd(removal, router)
                }
                apply(actions)
                if (removal == OverlaySessions.Removal.LAST) main.post { end() }
            }
            else -> {}
        }
    }

    /** MainService "stop_capture" (no screen session left): the safety net if a session end was missed. */
    fun onAllSessionsEnded() {
        val had = synchronized(this) { sessions.allEnded() }
        if (!had) return
        apply(synchronized(this) { router.reset() })
        main.post { end() }
    }

    /** MainService.onDestroy (main thread): no window may outlive the service. */
    fun onServiceStop() {
        synchronized(this) {
            sessions.allEnded()
            router.reset()
            maskLog.reset()
        }
        end()
    }

    private fun apply(actions: List<OverlayAction>) {
        if (actions.isEmpty()) return
        val v = view ?: return // no window: nothing to draw (the router still decides what reaches the POS)
        val now = SystemClock.uptimeMillis()
        synchronized(model) { for (a in actions) model.apply(a, now) }
        v.changed()
    }

    /** Main thread: the first authorized screen session started. */
    private fun start(context: Context) {
        if (!synchronized(this) { sessions.active }) return // ended again before this ran
        if (view == null) addWindow(context)
        if (showTaps == null) showTaps = ShowTaps(read = { readShowTouches(context) }, write = { writeShowTouches(context, it) })
        val ok = showTaps!!.sessionStart()
        if (showTapsControl != ok) Log.i(TAG, "showTapsControl=$ok")
        showTapsControl = ok
    }

    /** Main thread: the last session ended (or the service stops). Idempotent. */
    private fun end() {
        if (synchronized(this) { sessions.active }) return // a new session started before this ran
        removeWindow()
        synchronized(model) { model.apply(OverlayAction.Reset, SystemClock.uptimeMillis()) }
        showTaps?.sessionEnd()
    }

    private fun addWindow(context: Context) {
        val canDraw = Build.VERSION.SDK_INT < Build.VERSION_CODES.M || Settings.canDrawOverlays(context)
        val accessibility = InputService.ctx
        val chosen = CapabilityPolicy.overlay(BuildConfig.NEWDAYS_POS, accessibility != null, canDraw)
        // The accessibility window can fail (the service unbound meanwhile): then the application overlay if allowed.
        val tries = if (chosen == OverlayMode.ACCESSIBILITY && canDraw) listOf(chosen, OverlayMode.APPLICATION) else listOf(chosen)
        for (m in tries) {
            if (m == OverlayMode.NONE) break
            val owner: Context = if (m == OverlayMode.ACCESSIBILITY) accessibility ?: continue else context
            if (tryAdd(owner, m)) {
                report(m)
                return
            }
        }
        report(OverlayMode.NONE)
    }

    private fun tryAdd(owner: Context, m: OverlayMode): Boolean {
        val wm = owner.getSystemService(Context.WINDOW_SERVICE) as? WindowManager ?: return false
        val v = OverlayView(owner, model)
        return try {
            wm.addView(v, params(m))
            windowManager = wm
            view = v
            true
        } catch (e: RuntimeException) {
            // WindowManager.BadTokenException / SecurityException (no grant): no window, never a prompt.
            Log.w(TAG, "overlay ${m.wire} not added: ${e.javaClass.simpleName}")
            false
        }
    }

    private fun params(m: OverlayMode): WindowManager.LayoutParams {
        @Suppress("DEPRECATION")
        val type = when {
            m == OverlayMode.ACCESSIBILITY -> WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.O -> WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
            else -> WindowManager.LayoutParams.TYPE_PHONE
        }
        return WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT, WindowManager.LayoutParams.MATCH_PARENT, type,
            // s6.2: never touchable or focusable, full screen. Hardware acceleration is not on by default for a window
            // added from a service; the overlay redraws every frame while a ping runs.
            WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                WindowManager.LayoutParams.FLAG_HARDWARE_ACCELERATED,
            PixelFormat.TRANSLUCENT,
        ).apply {
            alpha = if (m == OverlayMode.APPLICATION) CapabilityPolicy.APP_OVERLAY_ALPHA else 1f
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
            }
            title = "NewdaysOverlay"
        }
    }

    private fun removeWindow() {
        val v = view ?: return
        view = null
        try {
            windowManager?.removeView(v)
        } catch (e: RuntimeException) {
            Log.w(TAG, "overlay remove failed: ${e.javaClass.simpleName}")
        }
        windowManager = null
        report(OverlayMode.NONE)
    }

    private fun report(m: OverlayMode) {
        if (m != mode) {
            mode = m
            Log.i(TAG, "overlay=${m.wire}")
        }
    }

    // s6.4: show_touches is a hidden System setting. Reading it may be refused (Android 12+ restricts hidden keys);
    // writing it is expected to be refused (not a public setting: SecurityException or IllegalArgumentException).
    private fun readShowTouches(context: Context): Int? = try {
        Settings.System.getInt(context.contentResolver, ShowTaps.KEY, 0)
    } catch (e: RuntimeException) {
        Log.i(TAG, "show_touches not readable: ${e.javaClass.simpleName}")
        null
    }

    private fun writeShowTouches(context: Context, value: Int): Boolean = try {
        Settings.System.putInt(context.contentResolver, ShowTaps.KEY, value)
    } catch (e: RuntimeException) {
        Log.i(TAG, "show_touches not writable: ${e.javaClass.simpleName}")
        false
    }
}
