// NEWDAYS: input through injected events with the SUNMI Remote Control grant (spec PHASE5 s7.1, s2.7; wave 5.5).
//
// Instrumentation().sendPointerSync(MotionEvent) and sendKeyDownUpSync work from a background thread with
// INJECT_EVENTS (probe check 5, PASSED on the D3 Pro 2026-12-07: a tap, then HOME brought the launcher to the front).
// Without the grant they throw SecurityException: the sink reports it and NewdaysInput falls back (CapabilityPolicy).
// Every injection runs on one input thread, in order, never on the main thread (Instrumentation refuses it) and never
// on the Rust thread that delivered the event (injection waits for the target app). Work waits in an InjectQueue,
// where a run of drag moves collapses to the newest (each injection waits for a frame; replaying every move lagged
// seconds behind a fast drag). Key content is never logged.
// Licence: AGPL-3.0, as the rest of this repository (newdays/MODIFICATIONS.md).
package ca.newdays.remote.input

import android.app.Instrumentation
import android.os.Handler
import android.os.HandlerThread
import android.os.SystemClock
import android.util.Log
import android.view.InputDevice
import android.view.KeyCharacterMap
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.ViewConfiguration
import com.carriez.flutter_hbb.SCREEN_INFO
import com.carriez.flutter_hbb.WHEEL_DURATION
import hbb.KeyEventConverter
import hbb.MessageOuterClass

class InjectInputSink(private val onRefused: () -> Unit) : InputSink {
    private val handler = Handler(HandlerThread("NewdaysInput").apply { start() }.looper)
    private val instrumentation = Instrumentation()

    // Guarded by lock: the mapper runs on the caller's thread, so the queue holds positions and coalesces moves.
    private val lock = Any()
    private val mapper = PointerMapper()
    private val queue = InjectQueue()
    private var draining = false

    // Input thread only.
    private val held = HeldKeys()
    private var downTime = 0L
    private var refused = false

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
     * s7.1 self-test: one ACTION_HOVER_MOVE outside every window (-1, -1), so no app sees it. Without INJECT_EVENTS
     * the system throws SecurityException and the sink is refused before any real event is sent.
     */
    fun selfTest() {
        enqueue {
            refused = false // a new decision (new session): try again
            inject {
                val t = SystemClock.uptimeMillis()
                val ev = MotionEvent.obtain(t, t, MotionEvent.ACTION_HOVER_MOVE, -1f, -1f, 0)
                ev.source = InputDevice.SOURCE_MOUSE
                try { instrumentation.sendPointerSync(ev) } finally { ev.recycle() }
            }
        }
    }

    /** A session ended or capture restarted: lift a finger that is still down and release every held key. */
    fun releaseHeld() {
        synchronized(lock) {
            for (op in mapper.reset()) queue.add(Pending.Op(op))
            queue.add(Pending.Task {
                val now = SystemClock.uptimeMillis()
                for (code in held.releaseAll()) {
                    inject { instrumentation.sendKeySync(KeyEvent(now, now, KeyEvent.ACTION_UP, code, 0)) }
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
            is InjectOp.Key -> if (KeyPlan.isAllowed(op.keyCode)) inject { instrumentation.sendKeyDownUpSync(op.keyCode) }
        }
    }

    private fun touch(phase: InjectOp.Phase, x: Int, y: Int) {
        val now = SystemClock.uptimeMillis()
        val action = when (phase) {
            InjectOp.Phase.DOWN -> { downTime = now; MotionEvent.ACTION_DOWN }
            InjectOp.Phase.MOVE -> MotionEvent.ACTION_MOVE
            InjectOp.Phase.UP -> MotionEvent.ACTION_UP
        }
        motion(downTime, now, action, x, y)
    }

    private fun swipe(x: Int, fromY: Int, toY: Int) {
        val start = SystemClock.uptimeMillis()
        motion(start, start, MotionEvent.ACTION_DOWN, x, fromY)
        for (i in 1..SWIPE_STEPS) {
            if (refused) return
            sleep(SWIPE_MS / SWIPE_STEPS)
            val y = fromY + (toY - fromY) * i / SWIPE_STEPS
            motion(start, SystemClock.uptimeMillis(), MotionEvent.ACTION_MOVE, x, y)
        }
        motion(start, SystemClock.uptimeMillis(), MotionEvent.ACTION_UP, x, toY)
    }

    private fun longPress(x: Int, y: Int) {
        val start = SystemClock.uptimeMillis()
        motion(start, start, MotionEvent.ACTION_DOWN, x, y)
        sleep(longPressMs)
        motion(start, SystemClock.uptimeMillis(), MotionEvent.ACTION_UP, x, y)
    }

    private fun motion(down: Long, time: Long, action: Int, x: Int, y: Int) {
        if (refused) return
        inject {
            // One finger (tool type FINGER, pressure and size 1) on the touchscreen, as a real touch: some views
            // ignore events of an unknown tool type.
            val props = MotionEvent.PointerProperties().apply { id = 0; toolType = MotionEvent.TOOL_TYPE_FINGER }
            val coords = MotionEvent.PointerCoords().apply {
                this.x = x.toFloat(); this.y = y.toFloat(); pressure = 1f; size = 1f
            }
            val ev = MotionEvent.obtain(
                down, time, action, 1, arrayOf(props), arrayOf(coords),
                0, 0, 1f, 1f, 0, 0, InputDevice.SOURCE_TOUCHSCREEN, 0,
            )
            try { instrumentation.sendPointerSync(ev) } finally { ev.recycle() }
        }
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
                sendKey(KeyEvent(now, now, action, converted.keyCode, 0, converted.metaState))
                if (plan.pressAndRelease && action == KeyEvent.ACTION_DOWN) {
                    val up = SystemClock.uptimeMillis()
                    sendKey(KeyEvent(now, up, KeyEvent.ACTION_UP, converted.keyCode, 0, converted.metaState))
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
            sendKey(ev)
        }
    }

    /** Inject one key event and track it, so a session end releases every key still down. */
    private fun sendKey(ev: KeyEvent) {
        if (refused) return
        var sent = false
        inject {
            instrumentation.sendKeySync(ev)
            sent = true
        }
        if (sent) held.injected(ev.keyCode, ev.action == KeyEvent.ACTION_DOWN)
    }

    /** Run one injection; a SecurityException means INJECT_EVENTS is not granted: stop and report (fallback). */
    private inline fun inject(block: () -> Unit) {
        if (refused) return
        try {
            block()
        } catch (e: SecurityException) {
            refused = true
            Log.w(TAG, "injection refused (INJECT_EVENTS not granted)")
            onRefused()
        } catch (e: RuntimeException) {
            // Exception class only: the message may name the injected event (a key code) and is never logged.
            Log.w(TAG, "injection failed: ${e.javaClass.simpleName}")
        }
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
        private const val SWIPE_STEPS = 5
        private const val SWIPE_MS = WHEEL_DURATION // upstream wheel gesture length
    }
}
