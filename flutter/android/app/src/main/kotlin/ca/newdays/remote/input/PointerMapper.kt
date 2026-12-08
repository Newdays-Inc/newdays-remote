// NEWDAYS: RustDesk pointer events -> touch operations for InjectInputSink (spec PHASE5 s7.1, s2.5; wave 5.5).
// Pure Kotlin, unit-tested on the JVM (PointerMapperTest). It follows what upstream's accessibility InputService does
// with the same events (onMouseInput, onTouchInput), as real touch events instead of accessibility gestures, and uses
// upstream's own constants (com.carriez.flutter_hbb, InputService.kt; compile-time constants, inlined). Where it
// differs, the difference is listed below and in newdays/DEVIATIONS.md (wave 5.5).
// Licence: AGPL-3.0, as the rest of this repository (newdays/MODIFICATIONS.md).
package ca.newdays.remote.input

import android.view.KeyEvent
import com.carriez.flutter_hbb.BACK_UP
import com.carriez.flutter_hbb.LEFT_DOWN
import com.carriez.flutter_hbb.LEFT_MOVE
import com.carriez.flutter_hbb.LEFT_UP
import com.carriez.flutter_hbb.LONG_TAP_DELAY
import com.carriez.flutter_hbb.MOUSE_TYPE_WHEEL
import com.carriez.flutter_hbb.MOUSE_WHEEL_STEP
import com.carriez.flutter_hbb.RIGHT_UP
import com.carriez.flutter_hbb.TOUCH_PAN_END
import com.carriez.flutter_hbb.TOUCH_PAN_START
import com.carriez.flutter_hbb.TOUCH_PAN_UPDATE
import com.carriez.flutter_hbb.WHEEL_BUTTON_DOWN
import com.carriez.flutter_hbb.WHEEL_BUTTON_UP

/** One thing to inject. Coordinates are real screen pixels. */
sealed class InjectOp {
    enum class Phase { DOWN, MOVE, UP }

    /** One touch event of the single injected finger. */
    data class Touch(val phase: Phase, val x: Int, val y: Int) : InjectOp()

    /** A short vertical swipe (a wheel tick), injected as down, moves, up. */
    data class Swipe(val x: Int, val fromY: Int, val toY: Int) : InjectOp()

    /** Touch and hold at one point for the long-press time (stock right-click). */
    data class LongPress(val x: Int, val y: Int) : InjectOp()

    /** A key pressed and released (Android key code). */
    data class Key(val keyCode: Int) : InjectOp()
}

/**
 * State of the injected pointer: the position and whether the finger is down. Not thread-safe: InjectInputSink
 * guards it with its queue lock.
 *
 * Mouse masks (`mask = (buttons << 3) | type`, s2.5; upstream's InputService constants):
 *  - 0 / LEFT_MOVE: position (a move while left is held drags the finger), as upstream;
 *  - LEFT_DOWN / LEFT_UP: finger down / up at the last move position, as upstream: RustDesk's client sends the
 *    buttons with x = y = 0, the position comes only with moves. A press held still becomes the app's own long press
 *    (the real finger stays down, so upstream's hold timer is not needed). Differs: a second down while the finger
 *    is down is ignored (upstream restarts its gesture);
 *  - RIGHT_UP: long press at the last move position, as upstream. Differs: ignored while the finger is down
 *    (upstream's long press cancels the drag gesture; an injected second press would corrupt the touch stream);
 *  - BACK_UP: BACK key, as upstream;
 *  - WHEEL_BUTTON_DOWN / WHEEL_BUTTON_UP: middle click = HOME, held for [RECENTS_HOLD_MS] = RECENTS, as upstream
 *    (decided at the release instead of by a timer, so RECENTS comes at the release);
 *  - MOUSE_TYPE_WHEEL: wheel tick at the last move position, the delta in y (y < 0 = down): a MOUSE_WHEEL_STEP px
 *    swipe, dropped when y = 0 or the pointer is less than MOUSE_WHEEL_STEP from the top, as upstream. Differs: also
 *    dropped while the finger is down (a second injected press would corrupt the touch stream);
 *  - anything else (right down, right drag, legacy wheel masks, trackpad): ignored, as upstream.
 * Touch kinds (from a touch controller): TOUCH_PAN_START / _UPDATE / _END, as upstream (update carries a delta that
 * is subtracted). Differs: a second start lifts the first finger before pressing again.
 * Positions are scaled by the capture scale (upstream's SCREEN_INFO.scale) and clamped to the screen (upstream clamps
 * at 0 only).
 */
class PointerMapper {
    var x = 0
        private set
    var y = 0
        private set
    var isDown = false
        private set
    private var middleDownAt: Long? = null

    /** A mouse event. [maxX]/[maxY]: the last valid pixel (<= 0: unknown, no upper clamp). [nowMs]: a monotonic clock. */
    fun mouse(mask: Int, rx: Int, ry: Int, scale: Int, maxX: Int, maxY: Int, nowMs: Long): List<InjectOp> {
        when (mask) {
            0, LEFT_MOVE -> {
                move(rx, ry, scale, maxX, maxY)
                return if (isDown) listOf(InjectOp.Touch(InjectOp.Phase.MOVE, x, y)) else emptyList()
            }
            // Buttons carry no position (the client sends 0, 0): they act at the last move position, as upstream.
            LEFT_DOWN -> {
                if (isDown) return emptyList() // never a second finger
                isDown = true
                return listOf(InjectOp.Touch(InjectOp.Phase.DOWN, x, y))
            }
            LEFT_UP -> {
                if (!isDown) return emptyList()
                isDown = false
                return listOf(InjectOp.Touch(InjectOp.Phase.UP, x, y))
            }
            RIGHT_UP -> {
                if (isDown) return emptyList()
                return listOf(InjectOp.LongPress(x, y))
            }
            BACK_UP -> return listOf(InjectOp.Key(KeyEvent.KEYCODE_BACK))
            WHEEL_BUTTON_DOWN -> {
                middleDownAt = nowMs
                return emptyList()
            }
            WHEEL_BUTTON_UP -> {
                val since = middleDownAt ?: return emptyList()
                middleDownAt = null
                return listOf(InjectOp.Key(if (nowMs - since >= RECENTS_HOLD_MS) KeyEvent.KEYCODE_APP_SWITCH else KeyEvent.KEYCODE_HOME))
            }
            MOUSE_TYPE_WHEEL -> {
                // y = 0: a horizontal tick (or a delta truncated to 0), not a vertical swipe. Near the top: as upstream.
                if (ry == 0 || y < MOUSE_WHEEL_STEP || isDown) return emptyList()
                return listOf(InjectOp.Swipe(x, y, y + if (ry < 0) -MOUSE_WHEEL_STEP else MOUSE_WHEEL_STEP))
            }
            else -> return emptyList()
        }
    }

    /** A touch-controller event (upstream's "touch" kind). */
    fun touch(mask: Int, rx: Int, ry: Int, scale: Int, maxX: Int, maxY: Int): List<InjectOp> {
        when (mask) {
            TOUCH_PAN_START -> {
                val ops = ArrayList<InjectOp>(2)
                if (isDown) ops.add(InjectOp.Touch(InjectOp.Phase.UP, x, y))
                move(rx, ry, scale, maxX, maxY)
                isDown = true
                ops.add(InjectOp.Touch(InjectOp.Phase.DOWN, x, y))
                return ops
            }
            TOUCH_PAN_UPDATE -> {
                x = clamp(x - rx * scale, maxX)
                y = clamp(y - ry * scale, maxY)
                return if (isDown) listOf(InjectOp.Touch(InjectOp.Phase.MOVE, x, y)) else emptyList()
            }
            TOUCH_PAN_END -> {
                val ops = if (isDown) listOf(InjectOp.Touch(InjectOp.Phase.UP, x, y)) else emptyList()
                isDown = false
                move(rx, ry, scale, maxX, maxY)
                return ops
            }
            else -> return emptyList()
        }
    }

    /** Session over: lift a finger that is still down (never leave a stuck touch on the POS) and forget the state. */
    fun reset(): List<InjectOp> {
        val ops = if (isDown) listOf(InjectOp.Touch(InjectOp.Phase.UP, x, y)) else emptyList()
        isDown = false
        middleDownAt = null
        return ops
    }

    private fun move(rx: Int, ry: Int, scale: Int, maxX: Int, maxY: Int) {
        val s = if (scale > 0) scale else 1
        x = clamp(rx * s, maxX)
        y = clamp(ry * s, maxY)
    }

    private fun clamp(v: Int, max: Int): Int = when {
        v < 0 -> 0
        max > 0 && v > max -> max
        else -> v
    }

    companion object {
        /** Middle button held this long = RECENTS instead of HOME (upstream LONG_TAP_DELAY). */
        const val RECENTS_HOLD_MS = LONG_TAP_DELAY
    }
}
