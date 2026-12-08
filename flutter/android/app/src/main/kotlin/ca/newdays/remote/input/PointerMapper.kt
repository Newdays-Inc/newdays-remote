// NEWDAYS: RustDesk pointer events -> touch operations for InjectInputSink (spec PHASE5 s7.1, s2.5; wave 5.5).
// Pure Kotlin, unit-tested on the JVM (PointerMapperTest). It reproduces what upstream's accessibility InputService
// does with the same events (onMouseInput, onTouchInput), as real touch events instead of accessibility gestures.
// Licence: AGPL-3.0, as the rest of this repository (newdays/MODIFICATIONS.md).
package ca.newdays.remote.input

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
 * confines it to its input thread.
 *
 * Mouse masks (`mask = (buttons << 3) | type`, s2.5; values as upstream's InputService):
 *  - 0 / LEFT_MOVE (8): position (a move while left is held drags the finger);
 *  - LEFT_DOWN (9) / LEFT_UP (10): finger down / up. A press held still becomes the app's own long press (the real
 *    finger stays down, so no hold timer is needed as with stock gestures);
 *  - RIGHT_UP (18): long press at the pointer (stock);
 *  - BACK_UP (66): BACK key (stock);
 *  - WHEEL_BUTTON_DOWN (33) / WHEEL_BUTTON_UP (34): middle click = HOME, held for [RECENTS_HOLD_MS] = RECENTS (stock);
 *  - MOUSE_TYPE_WHEEL (3): wheel tick, the delta in y (y < 0 = down): a [WHEEL_STEP] px swipe (stock);
 *  - anything else (right down, right drag, legacy wheel masks, trackpad): ignored, as stock.
 * Touch kinds (from a touch controller): TOUCH_PAN_START (4) / _UPDATE (5) / _END (6), as stock (update carries a
 * delta that is subtracted).
 * Positions are scaled by the capture scale (upstream's SCREEN_INFO.scale) and clamped to the screen.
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
            LEFT_DOWN -> {
                move(rx, ry, scale, maxX, maxY)
                if (isDown) return listOf(InjectOp.Touch(InjectOp.Phase.MOVE, x, y))
                isDown = true
                return listOf(InjectOp.Touch(InjectOp.Phase.DOWN, x, y))
            }
            LEFT_UP -> {
                if (!isDown) return emptyList()
                move(rx, ry, scale, maxX, maxY)
                isDown = false
                return listOf(InjectOp.Touch(InjectOp.Phase.UP, x, y))
            }
            RIGHT_UP -> {
                if (isDown) return emptyList()
                move(rx, ry, scale, maxX, maxY)
                return listOf(InjectOp.LongPress(x, y))
            }
            BACK_UP -> return listOf(InjectOp.Key(KEYCODE_BACK))
            WHEEL_BUTTON_DOWN -> {
                middleDownAt = nowMs
                return emptyList()
            }
            WHEEL_BUTTON_UP -> {
                val since = middleDownAt ?: return emptyList()
                middleDownAt = null
                return listOf(InjectOp.Key(if (nowMs - since >= RECENTS_HOLD_MS) KEYCODE_APP_SWITCH else KEYCODE_HOME))
            }
            MOUSE_TYPE_WHEEL -> {
                // y = 0: a horizontal tick (or a delta truncated to 0), not a vertical swipe. No wheel while dragging.
                if (ry == 0 || isDown) return emptyList()
                val toY = y + if (ry < 0) -WHEEL_STEP else WHEEL_STEP
                if (toY < 0 || (maxY > 0 && toY > maxY)) return emptyList()
                return listOf(InjectOp.Swipe(x, y, toY))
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
        // Mouse masks (upstream InputService.kt constants).
        const val LEFT_MOVE = 8
        const val LEFT_DOWN = 9
        const val LEFT_UP = 10
        const val RIGHT_UP = 18
        const val BACK_UP = 66
        const val WHEEL_BUTTON_DOWN = 33
        const val WHEEL_BUTTON_UP = 34
        const val MOUSE_TYPE_WHEEL = 3

        // Touch kinds (upstream InputService.kt).
        const val TOUCH_PAN_START = 4
        const val TOUCH_PAN_UPDATE = 5
        const val TOUCH_PAN_END = 6

        /** Wheel-tick swipe length (upstream MOUSE_WHEEL_STEP). */
        const val WHEEL_STEP = 90

        /** Middle button held this long = RECENTS instead of HOME (upstream LONG_TAP_DELAY). */
        const val RECENTS_HOLD_MS = 200L

        // android.view.KeyEvent key codes (literal for the JVM tests).
        const val KEYCODE_HOME = 3
        const val KEYCODE_BACK = 4
        const val KEYCODE_APP_SWITCH = 187
    }
}
