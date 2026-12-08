// NEWDAYS: input routing of upstream's MainService with the SUNMI grant (spec PHASE5 s7.1, wave 5.5). Called from
// `// NEWDAYS` lines in MainService.rustPointerInput / rustKeyEventInput (applied by newdays/apply-config.sh), in both
// flavors: each upstream `InputService.ctx?.on...(...)` call runs only when this returns false, so
//  - inject (INJECT_EVENTS granted, self-test passed): InjectInputSink takes the event;
//  - otherwise the stock accessibility InputService gets it (dev; pos has no InputService, so nothing happens: `none`).
// Upstream's screen wake-up on a click (rustPointerInput) still runs first, unchanged.
// Licence: AGPL-3.0, as the rest of this repository (newdays/MODIFICATIONS.md).
package ca.newdays.remote.input

import android.content.Context
import android.content.pm.PackageManager
import android.util.Log
import androidx.core.content.ContextCompat
import ca.newdays.remote.CapabilityPolicy
import ca.newdays.remote.InputMode
import com.carriez.flutter_hbb.BuildConfig
import com.carriez.flutter_hbb.InputService

object NewdaysInput {
    private const val TAG = "NewdaysInput"

    // Decided at the first event of a session (null = not yet), reset when the sessions end (NewdaysCapture.stop).
    @Volatile
    private var decided: InputMode? = null

    @Volatile
    private var injectFailed = false

    private val sink: InjectInputSink by lazy { InjectInputSink(::onRefused) }

    /** The input path in use (logged on change as "inputMode=<wire>"; for getStatus in wave 5.3). */
    @Volatile
    var mode: InputMode = InputMode.NONE
        private set

    /** MainService.rustPointerInput, touch kind. True: injected (skip the stock path). */
    fun touch(context: Context, mask: Int, x: Int, y: Int): Boolean = pointer(context, 0, mask, x, y)

    /** MainService.rustPointerInput, mouse kind. True: injected (skip the stock path). */
    fun mouse(context: Context, mask: Int, x: Int, y: Int): Boolean = pointer(context, 1, mask, x, y)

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

    /** Sessions over: lift any held finger; the next session decides again. */
    @Synchronized
    fun reset() {
        // Only touch the sink once it exists (inject was chosen this session, or chosen and then refused).
        if (decided == InputMode.INJECT || injectFailed) sink.reset()
        decided = null
        injectFailed = false
    }

    @Synchronized
    private fun decide(context: Context): InputMode {
        decided?.let { return it }
        val granted = ContextCompat.checkSelfPermission(context, CapabilityPolicy.PERMISSION_INJECT) ==
            PackageManager.PERMISSION_GRANTED
        val m = CapabilityPolicy.input(BuildConfig.NEWDAYS_POS, granted, injectFailed, InputService.isOpen)
        // The self-test is queued first on the input thread, ahead of this event.
        if (m == InputMode.INJECT) sink.selfTest()
        decided = m
        report(m)
        return m
    }

    /** Input thread: the system refused an injection. The rest of the session takes the fallback. */
    private fun onRefused() {
        synchronized(this) {
            injectFailed = true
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
