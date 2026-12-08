// NEWDAYS: the mouse router of the supporter overlay (spec PHASE5 s6.1, wave 5.4). Pure Kotlin (only upstream's
// compile-time constants), unit-tested on the JVM (MouseRouterTest: every row of the s6.1 table). It sits in front of
// every input sink (NewdaysInput.mouse / touch, called from MainService.rustPointerInput): each event either goes on to
// the input path (InjectInputSink, or upstream's accessibility InputService in dev) or is consumed by the overlay tools,
// and may produce overlay actions (cursor, ping, ink, clear).
// Licence: AGPL-3.0, as the rest of this repository (newdays/MODIFICATIONS.md).
package ca.newdays.remote.overlay

import com.carriez.flutter_hbb.RIGHT_UP
import com.carriez.flutter_hbb.WHEEL_BUTTON_DOWN
import com.carriez.flutter_hbb.WHEEL_BUTTON_UP

/** What the overlay draws. Coordinates are real screen pixels (the same space as the injected touches). */
sealed class OverlayAction {
    /** The supporter's pointer moved: show the cursor there and restart its idle timer. */
    data class Cursor(val x: Int, val y: Int) : OverlayAction()

    /** A ping (expanding ring) at a point. */
    data class Ping(val x: Int, val y: Int) : OverlayAction()

    /** A new ink stroke starting at a point (the right-button press point). */
    data class StrokeStart(val x: Int, val y: Int) : OverlayAction()

    /** The next point of the current stroke. */
    data class StrokePoint(val x: Int, val y: Int) : OverlayAction()

    /** The current stroke is finished and stays on screen. */
    object StrokeEnd : OverlayAction() {
        override fun toString() = "StrokeEnd"
    }

    /** Every stroke (and the one being drawn) is removed. */
    object Clear : OverlayAction() {
        override fun toString() = "Clear"
    }

    /** The sessions ended: cursor, pings and ink are removed. */
    object Reset : OverlayAction() {
        override fun toString() = "Reset"
    }
}

/**
 * The router's answer for one event: [forward] is the mask to hand to the input path (null: consumed, nothing reaches
 * the POS app), [actions] what the overlay shows.
 */
data class Route(val forward: Int?, val actions: List<OverlayAction>)

/**
 * s6.1, for `kind == "mouse"`: `type = mask & 7`, `buttons = mask >> 3` (s2.5: type 0 move, 1 down, 2 up, 3 wheel;
 * buttons left 1, right 2, middle 4, back 8). Positions arrive only with moves (the client sends buttons with x = y = 0,
 * wave 5.5 device test), so every button acts at the last move position, as InjectInputSink does.
 *
 * | Input            | Mask          | Action                                                  | Forwarded              |
 * | Move, any button | 0, 8, 16, ... | cursor to (x, y)                                        | 0, 8: yes; right held: |
 * |                  |               |                                                         | position only (mask 0) |
 * | Left down/up/drag| 9 / 10 / 8    | none                                                    | yes (a touch)          |
 * | Right down       | 17            | remember the start; start a right gesture               | no                     |
 * | Right-held move  | 16            | farther than the threshold from the start: draw         | position only (mask 0) |
 * | Right up         | 18            | not drawing: ping at the position; drawing: end stroke  | no                     |
 * | Middle down / up | 33 / 34       | on up: clear all ink (and cancel a stroke being drawn)  | no                     |
 * | Wheel            | type 3        | none                                                    | yes                    |
 * | Back button      | 66            | none                                                    | yes                    |
 * | Touch kind       | any           | none                                                    | yes                    |
 * Anything else is forwarded unchanged (forward-compatible).
 *
 * Differs from s6.1 ("16: no"): a move with the right button held (and the left button up) is forwarded as a
 * POSITION-ONLY move (mask 0). Both input paths only record the position from mask 0 (no touch happens: the finger is
 * up), so the next left click lands where the cursor is, also after a right-drag (newdays/DEVIATIONS.md, wave 5.4).
 * The same for a move with only the middle or back button held (32, 64, ...): mask 0 (the input paths ignore those
 * masks, so their position would go stale). While the left button is held no ink is drawn (the finger is down: a
 * stroke would hide what is being dragged). Before the first move of a session the position is unknown: a right click
 * then pings nothing (the buttons carry 0, 0, which is not where the supporter clicked).
 *
 * Not thread-safe: NewdaysOverlay guards it with its lock.
 */
class MouseRouter(private val drawThresholdPx: Int) {
    private enum class Gesture { NONE, PENDING, DRAWING, CANCELLED }

    var x = 0
        private set
    var y = 0
        private set

    /** False until the first move (and again after [reset]): [x]/[y] are not the supporter's pointer yet. */
    var known = false
        private set

    private var gesture = Gesture.NONE
    private var startX = 0
    private var startY = 0
    private var startKnown = false

    /** True while the right button draws a stroke. */
    val drawing: Boolean
        get() = gesture == Gesture.DRAWING

    /**
     * A mouse event as MainService.rustPointerInput gets it. [scale]: the capture scale (upstream's SCREEN_INFO.scale);
     * [maxX]/[maxY]: the last valid pixel (<= 0: unknown, no upper clamp).
     */
    fun mouse(mask: Int, rx: Int, ry: Int, scale: Int, maxX: Int, maxY: Int): Route {
        val type = mask and TYPE_MASK
        val buttons = mask ushr 3
        return when (type) {
            TYPE_MOVE -> move(mask, buttons, rx, ry, scale, maxX, maxY)
            TYPE_DOWN -> when (mask) {
                RIGHT_DOWN -> rightDown()
                WHEEL_BUTTON_DOWN -> Route(null, emptyList())
                else -> Route(mask, emptyList())
            }
            TYPE_UP -> when (mask) {
                RIGHT_UP -> rightUp()
                WHEEL_BUTTON_UP -> middleUp()
                else -> Route(mask, emptyList())
            }
            else -> Route(mask, emptyList()) // wheel (type 3) and anything unknown
        }
    }

    /** A touch-controller event (upstream's "touch" kind, mobile controllers): no ping or ink by decision, forwarded. */
    fun touch(mask: Int): Route = Route(mask, emptyList())

    /**
     * One session ended while others may stay: a stroke being drawn is finished (its ink stays until a middle click or
     * the end of all sessions) and a pending right press is forgotten.
     */
    fun sessionEnded(): List<OverlayAction> {
        val wasDrawing = gesture == Gesture.DRAWING
        gesture = Gesture.NONE
        return if (wasDrawing) listOf(OverlayAction.StrokeEnd) else emptyList()
    }

    /** Every session ended (or the service stops): forget everything; the overlay removes cursor, pings and ink. */
    fun reset(): List<OverlayAction> {
        gesture = Gesture.NONE
        x = 0
        y = 0
        known = false
        startKnown = false
        return listOf(OverlayAction.Reset)
    }

    private fun move(mask: Int, buttons: Int, rx: Int, ry: Int, scale: Int, maxX: Int, maxY: Int): Route {
        val s = if (scale > 0) scale else 1
        x = clamp(rx * s, maxX)
        y = clamp(ry * s, maxY)
        known = true
        val actions = ArrayList<OverlayAction>(3)
        actions.add(OverlayAction.Cursor(x, y))
        val leftHeld = buttons and BUTTON_LEFT != 0
        if (buttons and BUTTON_RIGHT == 0) {
            // 0 and LEFT_MOVE as stock (a drag with the left held, whatever else is held, stays as it is); a move with
            // only other buttons held (middle, back, ...) goes on as a position-only move: the input paths ignore those
            // masks, so the position would go stale.
            return Route(if (leftHeld || buttons == 0) mask else 0, actions)
        }
        if (gesture == Gesture.PENDING && !startKnown) {
            // The right press came before any move: it starts here.
            startX = x
            startY = y
            startKnown = true
        }
        when (gesture) {
            Gesture.PENDING -> if (!leftHeld && beyondThreshold()) {
                gesture = Gesture.DRAWING
                actions.add(OverlayAction.StrokeStart(startX, startY))
                actions.add(OverlayAction.StrokePoint(x, y))
            }
            Gesture.DRAWING -> if (!leftHeld) actions.add(OverlayAction.StrokePoint(x, y)) // no ink while the finger is down
            Gesture.NONE, Gesture.CANCELLED -> {}
        }
        // Right held: never a touch. With the left button up, the position still goes on (mask 0, no touch) so the
        // next left click lands at the cursor; with the left button also held, nothing (the finger stays where it is).
        return Route(if (buttons and BUTTON_LEFT == 0) 0 else null, actions)
    }

    private fun rightDown(): Route {
        // A second right down without its up (lost event): a stroke in progress is finished first.
        val actions = if (gesture == Gesture.DRAWING) listOf<OverlayAction>(OverlayAction.StrokeEnd) else emptyList()
        gesture = Gesture.PENDING
        startX = x
        startY = y
        startKnown = known
        return Route(null, actions)
    }

    private fun rightUp(): Route {
        val actions = when (gesture) {
            Gesture.DRAWING -> listOf(OverlayAction.StrokeEnd)
            Gesture.CANCELLED -> emptyList() // a middle click cleared the stroke: nothing more for this gesture
            // A quick right click (or its up only), at the pointer; nothing before the first move of the session.
            Gesture.PENDING, Gesture.NONE -> if (known) listOf(OverlayAction.Ping(x, y)) else emptyList()
        }
        gesture = Gesture.NONE
        return Route(null, actions)
    }

    private fun middleUp(): Route {
        // Clear removes the stroke being drawn as well; the rest of that right gesture draws nothing and pings nothing.
        if (gesture == Gesture.DRAWING || gesture == Gesture.PENDING) gesture = Gesture.CANCELLED
        return Route(null, listOf(OverlayAction.Clear))
    }

    private fun beyondThreshold(): Boolean {
        val dx = (x - startX).toLong()
        val dy = (y - startY).toLong()
        val t = drawThresholdPx.toLong()
        return dx * dx + dy * dy > t * t
    }

    private fun clamp(v: Int, max: Int): Int = when {
        v < 0 -> 0
        max > 0 && v > max -> max
        else -> v
    }

    companion object {
        /** s6.1: a right-held move farther than this from the press point starts drawing (else the up pings). */
        const val DRAW_THRESHOLD_DP = 12

        const val TYPE_MASK = 7
        const val TYPE_MOVE = 0
        const val TYPE_DOWN = 1
        const val TYPE_UP = 2
        const val BUTTON_LEFT = 1
        const val BUTTON_RIGHT = 2

        /** Right button down: (BUTTON_RIGHT << 3) | TYPE_DOWN = 17 (s2.5; upstream defines only RIGHT_UP). */
        const val RIGHT_DOWN = (BUTTON_RIGHT shl 3) or TYPE_DOWN

        /** Right-held move: (BUTTON_RIGHT << 3) | TYPE_MOVE = 16. */
        const val RIGHT_MOVE = (BUTTON_RIGHT shl 3) or TYPE_MOVE
    }
}
