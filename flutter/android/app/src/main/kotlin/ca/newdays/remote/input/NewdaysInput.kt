// NEWDAYS: input routing of upstream's MainService with the SUNMI grant (spec PHASE5 s7.1, wave 5.5). Called from
// `// NEWDAYS` lines in MainService.rustPointerInput / rustKeyEventInput (applied by newdays/apply-config.sh), in both
// flavors: each upstream `InputService.ctx?.on...(...)` call runs only when this returns false, so
//  - inject (INJECT_EVENTS granted, self-test passed): InjectInputSink takes the event;
//  - otherwise the stock accessibility InputService gets it (dev; pos has no InputService, so nothing happens: `none`).
// Upstream's screen wake-up on a click (rustPointerInput) still runs first, unchanged. Wave 5.4: every pointer event
// passes the overlay's MouseRouter (ca.newdays.remote.overlay, spec s6.1) before either path.
// Ends: every session end (MainService.rustSetByName "newdays_remove_connection" branch) and every capture stop or
// restart (NewdaysCapture.stop) -> [releaseHeld]; the end of all sessions (NewdaysCapture.onSessionsEnded) and the
// service's end (NewdaysCapture.release) -> [allSessionsEnded]. The decisions are in InputLifecycle (pure, JUnit).
// Licence: AGPL-3.0, as the rest of this repository (newdays/MODIFICATIONS.md).
package ca.newdays.remote.input

import android.content.Context
import android.content.pm.PackageManager
import android.util.Log
import androidx.core.content.ContextCompat
import ca.newdays.remote.CapabilityPolicy
import ca.newdays.remote.InputMode
import ca.newdays.remote.overlay.NewdaysOverlay
import com.carriez.flutter_hbb.BuildConfig
import com.carriez.flutter_hbb.InputService

object NewdaysInput {
    private const val TAG = "NewdaysInput"

    // Guarded by this object's lock.
    private val lifecycle = InputLifecycle(BuildConfig.NEWDAYS_POS)

    // The current decision, read without the lock on every event (null: decide at the next event).
    @Volatile
    private var decided: InputMode? = null

    private val sink: InjectInputSink by lazy { InjectInputSink(::onRefused) }

    /** The input path in use (logged on change as "inputMode=<wire>"; for getStatus in wave 5.3). */
    @Volatile
    var mode: InputMode = InputMode.NONE
        private set

    /**
     * MainService.rustPointerInput, touch kind. True: handled here (skip the stock path). The overlay router sees it
     * first (wave 5.4; touch events are always forwarded unchanged).
     */
    fun touch(context: Context, mask: Int, x: Int, y: Int): Boolean {
        val forward = NewdaysOverlay.route(0, mask, x, y) ?: return true
        return pointer(context, 0, forward, x, y)
    }

    /**
     * MainService.rustPointerInput, mouse kind. True: handled here (skip the stock path). Wave 5.4: the overlay router
     * (spec s6.1) runs first, in front of both input paths. It consumes the right and middle buttons (ping, ink, clear:
     * nothing reaches the POS app), forwards a right-held move as a position-only move (mask 0) and everything else
     * unchanged, so left clicks, drags, the wheel and BACK reach the same injection as before.
     */
    fun mouse(context: Context, mask: Int, x: Int, y: Int): Boolean {
        val forward = NewdaysOverlay.route(1, mask, x, y) ?: return true
        if (forward == mask) return pointer(context, 1, mask, x, y)
        // A changed mask: the hook in MainService would hand the ORIGINAL mask to the stock path, so do it here.
        if (!pointer(context, 1, forward, x, y)) InputService.ctx?.onMouseInput(forward, x, y)
        return true
    }

    /** MainService.rustKeyEventInput. True: injected (skip the stock path). */
    fun key(context: Context, bytes: ByteArray): Boolean {
        if (decide(context) != InputMode.INJECT) return false
        sink.key(bytes)
        return true
    }

    private fun pointer(context: Context, kind: Int, mask: Int, x: Int, y: Int): Boolean {
        if (decide(context) != InputMode.INJECT) return false
        sink.pointer(kind, mask, x, y)
        return true
    }

    /**
     * A session ended (any of them, even with others still connected) or capture stopped or restarted: lift a held
     * finger and release held keys. The decision stays for the sessions still connected.
     */
    @Synchronized
    fun releaseHeld() {
        if (lifecycle.sessionEnded()) sink.releaseHeld()
    }

    /** Every session has ended (or the service stops): release everything; the next session decides again. */
    @Synchronized
    fun allSessionsEnded() {
        if (lifecycle.allSessionsEnded()) sink.releaseHeld()
        decided = null
    }

    private fun decide(context: Context): InputMode {
        decided?.let { return it }
        return synchronized(this) { decided ?: decideLocked(context) }
    }

    // Under this object's lock.
    private fun decideLocked(context: Context): InputMode {
        val granted = ContextCompat.checkSelfPermission(context, CapabilityPolicy.PERMISSION_INJECT) ==
            PackageManager.PERMISSION_GRANTED
        val d = lifecycle.decide(granted, InputService.isOpen)
        // The self-test is queued first on the input thread, ahead of this event.
        if (d.selfTest) sink.selfTest(context)
        decided = d.mode
        report(d.mode)
        return d.mode
    }

    /** Input thread: the system refused an injection. The rest of the sessions take the fallback. */
    private fun onRefused() {
        synchronized(this) {
            lifecycle.refused()
            decided = null
        }
    }

    private fun report(m: InputMode) {
        if (m != mode) {
            mode = m
            Log.i(TAG, "inputMode=${m.wire}")
        }
    }
}
