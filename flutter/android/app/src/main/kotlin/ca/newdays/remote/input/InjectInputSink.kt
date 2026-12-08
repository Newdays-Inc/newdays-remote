// NEWDAYS: input through injected events with the SUNMI Remote Control grant (spec PHASE5 s7.1, s2.7; wave 5.5).
//
// Events are injected UNTARGETED with the hidden (greylisted, @UnsupportedAppUsage without maxTargetSdk)
// `InputManager.injectInputEvent(InputEvent, int mode)`, reached by reflection on the public InputManager service, in
// async mode, with INJECT_EVENTS (SUNMI grant). Not Instrumentation: since Android 13 its sendPointerSync/sendKeySync
// inject targeted at our own uid, and InputDispatcher drops every such event bound for another app's window
// ("Dropping targeted injection: ... not owned by uid"; D3 Pro device test 2026-12-08: the down landed, moves and the
// up were dropped, so every touch became a long press). A SecurityException (no grant), a missing or hidden-API-denied
// method, or a failed self-test refuse the sink (InjectOutcome) and NewdaysInput falls back (CapabilityPolicy).
// Every injection runs on one input thread, in order, never on the Rust thread that delivered the event. Work waits in
// an InjectQueue, where a run of drag moves collapses to the newest. Key content is never logged.
// Licence: AGPL-3.0, as the rest of this repository (newdays/MODIFICATIONS.md).
package ca.newdays.remote.input

import android.content.Context
import android.hardware.input.InputManager
import android.os.Handler
import android.os.HandlerThread
import android.os.SystemClock
import android.util.Log
import android.view.InputDevice
import android.view.InputEvent
import android.view.KeyCharacterMap
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.ViewConfiguration
import com.carriez.flutter_hbb.SCREEN_INFO
import com.carriez.flutter_hbb.WHEEL_DURATION
import hbb.KeyEventConverter
import hbb.MessageOuterClass
import java.lang.reflect.InvocationTargetException
import java.lang.reflect.Method

class InjectInputSink(private val onRefused: () -> Unit) : InputSink {
    private val handler = Handler(HandlerThread("NewdaysInput").apply { start() }.looper)

    // Guarded by lock: the mapper runs on the caller's thread, so the queue holds positions and coalesces moves.
    private val lock = Any()
    private val mapper = PointerMapper()
    private val queue = InjectQueue()
    private var draining = false

    // Input thread only.
    private val held = HeldKeys() // keyboard keys (key events)
    private val mouseKeys = HeldKeys() // BACK/HOME/RECENTS from mouse buttons, apart: never clears a keyboard key
    private var downTime = 0L
    private var refused = false
    private var inputManager: InputManager? = null
    private var fingerDown = false // an injected touch down was taken and not lifted yet
    private val loggedFailures = HashSet<InjectOutcome>() // logged once each until the next accepted event

    /** Hold time of the stock right-click long press (upstream: tap timeout + long-press timeout). */
    private val longPressMs = (ViewConfiguration.getTapTimeout() + ViewConfiguration.getLongPressTimeout()).toLong()

    override fun pointer(kind: Int, mask: Int, x: Int, y: Int) {
        // Upstream's coordinates are in capture pixels; SCREEN_INFO.scale maps them to the screen (as InputService).
        val scale = SCREEN_INFO.scale
        val maxX = SCREEN_INFO.width * scale - 1
        val maxY = SCREEN_INFO.height * scale - 1
        val now = SystemClock.uptimeMillis()
        synchronized(lock) {
            val ops = if (kind == 0) mapper.touch(mask, x, y, scale, maxX, maxY) else mapper.mouse(mask, x, y, scale, maxX, maxY, now)
            for (op in ops) queue.add(Pending.Op(op))
            scheduleLocked()
        }
    }

    override fun key(bytes: ByteArray) {
        enqueue { injectKey(bytes) }
    }

    /**
     * s7.1 self-test: one ACTION_HOVER_MOVE outside every window (-1, -1), so no app sees it. No grant
     * (SecurityException), no reachable injection method, or the event not taken: the sink is refused before any real
     * event is sent (pos: `none`; dev: accessibility).
     */
    fun selfTest(context: Context) {
        val app = context.applicationContext
        enqueue {
            refused = false // a new decision (new session): try again
            loggedFailures.clear()
            inputManager = app.getSystemService(InputManager::class.java)
            val t = SystemClock.uptimeMillis()
            val ev = MotionEvent.obtain(t, t, MotionEvent.ACTION_HOVER_MOVE, -1f, -1f, 0)
            ev.source = InputDevice.SOURCE_MOUSE
            try { inject(ev, selfTest = true) } finally { ev.recycle() }
        }
    }

    /** A session ended or capture restarted: lift a finger that is still down and release every held key. */
    fun releaseHeld() {
        synchronized(lock) {
            for (op in mapper.reset()) queue.add(Pending.Op(op))
            queue.add(Pending.Task {
                val now = SystemClock.uptimeMillis()
                for (code in mouseKeys.releaseAll() + held.releaseAll()) {
                    val up = keyEvent(now, now, KeyEvent.ACTION_UP, code, 0)
                    if (!inject(up)) inject(up)
                }
            })
            scheduleLocked()
        }
    }

    private fun enqueue(work: () -> Unit) {
        synchronized(lock) {
            queue.add(Pending.Task(work))
            scheduleLocked()
        }
    }

    /** Start the input thread on the queue unless it is already working through it. Hold [lock]. */
    private fun scheduleLocked() {
        if (draining) return
        draining = true
        handler.post(drain)
    }

    /**
     * Input thread: run the queued work in order until the queue is empty. [draining] is cleared in the same critical
     * section where the queue is found empty (no lost wake-up); one failing item never stops the rest.
     */
    private val drain = Runnable {
        var idle = false
        try {
            while (true) {
                val item = synchronized(lock) {
                    queue.poll().also { if (it == null) { draining = false; idle = true } }
                } ?: break
                try {
                    when (item) {
                        is Pending.Op -> perform(item.op)
                        is Pending.Task -> item.work()
                    }
                } catch (e: RuntimeException) {
                    Log.w(TAG, "queued input failed: ${e.javaClass.simpleName}")
                }
            }
        } finally {
            // Something other than a RuntimeException escaped: never leave the queue marked as being worked on.
            if (!idle) synchronized(lock) { draining = false }
        }
    }

    private fun perform(op: InjectOp) {
        if (refused) return
        when (op) {
            is InjectOp.Touch -> touch(op.phase, op.x, op.y)
            is InjectOp.Swipe -> swipe(op.x, op.fromY, op.toY)
            is InjectOp.LongPress -> longPress(op.x, op.y)
            is InjectOp.Key -> if (KeyPlan.isAllowed(op.keyCode)) {
                // Key down and up (BACK, HOME, RECENTS), as Instrumentation.sendKeyDownUpSync built them. The key is
                // tracked while down: an up that fails twice is sent again by releaseHeld at the session end.
                val now = SystemClock.uptimeMillis()
                if (inject(keyEvent(now, now, KeyEvent.ACTION_DOWN, op.keyCode, 0))) {
                    mouseKeys.injected(op.keyCode, true)
                    val up = keyEvent(now, SystemClock.uptimeMillis(), KeyEvent.ACTION_UP, op.keyCode, 0)
                    if (inject(up) || inject(up)) mouseKeys.injected(op.keyCode, false)
                }
            }
        }
    }

    private fun touch(phase: InjectOp.Phase, x: Int, y: Int) {
        val now = SystemClock.uptimeMillis()
        when (phase) {
            InjectOp.Phase.DOWN -> press(now, x, y)
            InjectOp.Phase.MOVE -> motion(downTime, now, MotionEvent.ACTION_MOVE, x, y)
            InjectOp.Phase.UP -> lift(x, y)
        }
    }

    private fun swipe(x: Int, fromY: Int, toY: Int) {
        val start = SystemClock.uptimeMillis()
        press(start, x, fromY)
        for (i in 1..SWIPE_STEPS) {
            if (refused) return
            sleep(SWIPE_MS / SWIPE_STEPS)
            val y = fromY + (toY - fromY) * i / SWIPE_STEPS
            motion(start, SystemClock.uptimeMillis(), MotionEvent.ACTION_MOVE, x, y)
        }
        lift(x, toY)
    }

    private fun longPress(x: Int, y: Int) {
        val start = SystemClock.uptimeMillis()
        press(start, x, y)
        sleep(longPressMs)
        lift(x, y)
    }

    private fun press(now: Long, x: Int, y: Int) {
        downTime = now
        fingerDown = motion(now, now, MotionEvent.ACTION_DOWN, x, y)
    }

    /**
     * Lift the finger. Nothing is sent when the down was never taken (no stray up). An up the system did not take is
     * tried once more, then cancelled: never a stuck finger.
     */
    private fun lift(x: Int, y: Int) {
        if (!fingerDown) return
        fingerDown = false
        if (motion(downTime, SystemClock.uptimeMillis(), MotionEvent.ACTION_UP, x, y)) return
        if (motion(downTime, SystemClock.uptimeMillis(), MotionEvent.ACTION_UP, x, y)) return
        motion(downTime, SystemClock.uptimeMillis(), MotionEvent.ACTION_CANCEL, x, y)
    }

    /** One touch event of the single finger. True: the system took it. */
    private fun motion(down: Long, time: Long, action: Int, x: Int, y: Int): Boolean {
        if (refused) return false
        // One finger (tool type FINGER, pressure and size 1) on the touchscreen, as a real touch: some views ignore
        // events of an unknown tool type.
        val props = MotionEvent.PointerProperties().apply { id = 0; toolType = MotionEvent.TOOL_TYPE_FINGER }
        val coords = MotionEvent.PointerCoords().apply {
            this.x = x.toFloat(); this.y = y.toFloat(); pressure = 1f; size = 1f
        }
        val ev = MotionEvent.obtain(
            down, time, action, 1, arrayOf(props), arrayOf(coords),
            0, 0, 1f, 1f, 0, 0, InputDevice.SOURCE_TOUCHSCREEN, 0,
        )
        // The event is copied into the binder call, so it can be recycled at once (async mode).
        return try { inject(ev) } finally { ev.recycle() }
    }

    private fun injectKey(bytes: ByteArray) {
        val event = try {
            MessageOuterClass.KeyEvent.parseFrom(bytes)
        } catch (e: Exception) { // InvalidProtocolBufferException
            return
        }
        val plan = KeyPlan.of(
            seq = if (event.hasSeq()) event.seq else null,
            legacy = event.mode == MessageOuterClass.KeyboardMode.Legacy,
            chr = if (event.hasChr()) event.chr else null,
            down = event.down,
            press = event.press,
        )
        when (plan) {
            is KeyPlan.Text -> text(plan.text)
            is KeyPlan.Key -> {
                val converted = try {
                    KeyEventConverter.toAndroidKeyEvent(event)
                } catch (e: RuntimeException) {
                    return
                }
                if (!KeyPlan.isAllowed(converted.keyCode)) return
                val action = converted.action
                if (action != KeyEvent.ACTION_DOWN && action != KeyEvent.ACTION_UP) return
                // A key up for a key we never pressed (e.g. dropped, or pressed before this session) is not sent.
                if (action == KeyEvent.ACTION_UP && !held.isHeld(converted.keyCode)) return
                val now = SystemClock.uptimeMillis()
                sendKey(keyEvent(now, now, action, converted.keyCode, converted.metaState))
                if (plan.pressAndRelease && action == KeyEvent.ACTION_DOWN) {
                    val up = SystemClock.uptimeMillis()
                    sendKey(keyEvent(now, up, KeyEvent.ACTION_UP, converted.keyCode, converted.metaState))
                }
            }
            KeyPlan.Ignore -> {}
        }
    }

    private fun text(text: String) {
        // Characters the virtual keyboard map cannot type (getEvents returns null) are skipped, as with a hardware
        // keyboard; the text itself is never logged.
        val events = KeyCharacterMap.load(KeyCharacterMap.VIRTUAL_KEYBOARD).getEvents(text.toCharArray())
        if (events == null) return
        for (ev in events) {
            if (refused) return
            if (!KeyPlan.isAllowed(ev.keyCode)) continue
            sendKey(asInjectedKey(ev))
        }
    }

    /** Inject one key event and track it, so a session end releases every key still down. */
    private fun sendKey(ev: KeyEvent) {
        if (refused) return
        if (inject(ev)) held.injected(ev.keyCode, ev.action == KeyEvent.ACTION_DOWN)
    }

    /**
     * Inject one event untargeted, in async mode. True: the system took it. Otherwise the outcome decides
     * (InjectOutcome.refuses): stop and report the fallback, or log and go on with the next event.
     */
    private fun inject(ev: InputEvent, selfTest: Boolean = false): Boolean {
        if (refused) return false
        val im = inputManager
        val method = injectMethod
        var result: Any? = null
        var error: Throwable? = null
        if (im == null || method == null) {
            error = NoSuchMethodException("injectInputEvent")
        } else try {
            result = method.invoke(im, ev, INJECT_MODE_ASYNC)
        } catch (e: InvocationTargetException) {
            val t = e.targetException
            if (t is Error) throw t // not ours to handle
            error = e
        } catch (e: ReflectiveOperationException) { // IllegalAccessException: hidden-API denial at call time
            error = e
        } catch (e: RuntimeException) {
            error = e
        }
        val outcome = InjectOutcome.of(result, error)
        if (outcome == InjectOutcome.OK) {
            loggedFailures.clear()
            return true
        }
        // Outcome and exception class only: a message may name the injected event (a key code) and is never logged.
        val cause = InjectOutcome.cause(error)?.javaClass?.simpleName
        val what = outcome.name.lowercase() + (cause?.let { " ($it)" } ?: "")
        if (outcome.refuses(selfTest)) {
            refused = true
            Log.w(TAG, "injection refused: $what")
            onRefused()
        } else if (loggedFailures.add(outcome)) {
            Log.w(TAG, "injection failed: $what (logged once until an event is taken)")
        }
        return false
    }

    /** A key event as Instrumentation.sendKeySync sent it: keyboard source, FLAG_FROM_SYSTEM. */
    private fun keyEvent(down: Long, time: Long, action: Int, code: Int, meta: Int): KeyEvent =
        asInjectedKey(KeyEvent(down, time, action, code, 0, meta))

    private fun asInjectedKey(ev: KeyEvent): KeyEvent {
        val out = KeyEvent.changeFlags(ev, ev.flags or KeyEvent.FLAG_FROM_SYSTEM)
        if (out.source == InputDevice.SOURCE_UNKNOWN) out.source = InputDevice.SOURCE_KEYBOARD
        return out
    }

    private fun sleep(ms: Long) {
        try {
            Thread.sleep(ms)
        } catch (e: InterruptedException) {
            Thread.currentThread().interrupt()
        }
    }

    companion object {
        private const val TAG = "NewdaysInput"

        /** InputManager.INJECT_INPUT_EVENT_MODE_ASYNC (hidden): queue the event, do not wait for the target app. */
        private const val INJECT_MODE_ASYNC = 0

        /** The hidden 2-arg `injectInputEvent(InputEvent, int)` (untargeted), looked up once; null: not reachable. */
        private val injectMethod: Method? by lazy {
            try {
                InputManager::class.java
                    .getMethod("injectInputEvent", InputEvent::class.java, Int::class.javaPrimitiveType)
            } catch (e: ReflectiveOperationException) { // NoSuchMethodException: missing or hidden-API denied
                Log.w(TAG, "injectInputEvent not reachable: ${e.javaClass.simpleName}")
                null
            } catch (e: RuntimeException) {
                Log.w(TAG, "injectInputEvent not reachable: ${e.javaClass.simpleName}")
                null
            }
        }
        private const val SWIPE_STEPS = 5
        private const val SWIPE_MS = WHEEL_DURATION // upstream wheel gesture length
    }
}
