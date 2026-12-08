// NEWDAYS: the mouse router (spec PHASE5 s6.1, wave 5.4): one test per row of the s6.1 table, plus the cases s6.1
// names ("right down then up without move", "move below threshold", "middle during a stroke", "session ends
// mid-stroke"), unknown masks, and that the verified input behaviour (left click/drag, wheel, BACK, touch) reaches the
// input path unchanged. Licence: AGPL-3.0.
package ca.newdays.remote.overlay

import ca.newdays.remote.overlay.OverlayAction.Clear
import ca.newdays.remote.overlay.OverlayAction.Cursor
import ca.newdays.remote.overlay.OverlayAction.Ping
import ca.newdays.remote.overlay.OverlayAction.Reset
import ca.newdays.remote.overlay.OverlayAction.StrokeEnd
import ca.newdays.remote.overlay.OverlayAction.StrokePoint
import ca.newdays.remote.overlay.OverlayAction.StrokeStart
import com.carriez.flutter_hbb.BACK_UP
import com.carriez.flutter_hbb.LEFT_DOWN
import com.carriez.flutter_hbb.LEFT_MOVE
import com.carriez.flutter_hbb.LEFT_UP
import com.carriez.flutter_hbb.MOUSE_TYPE_WHEEL
import com.carriez.flutter_hbb.RIGHT_UP
import com.carriez.flutter_hbb.TOUCH_PAN_END
import com.carriez.flutter_hbb.TOUCH_PAN_START
import com.carriez.flutter_hbb.TOUCH_PAN_UPDATE
import com.carriez.flutter_hbb.WHEEL_BUTTON_DOWN
import com.carriez.flutter_hbb.WHEEL_BUTTON_UP
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class MouseRouterTest {
    private val threshold = 24 // 12 dp at density 2
    private val r = MouseRouter(threshold)

    // A 1920 x 1080 screen at scale 1 (pos), as NewdaysOverlay passes it.
    private fun mouse(mask: Int, x: Int = 0, y: Int = 0, scale: Int = 1) = r.mouse(mask, x, y, scale, 1919, 1079)

    private fun forwarded(route: Route, mask: Int) = assertEquals("forwarded mask", mask, route.forward)
    private fun consumed(route: Route) = assertNull("must not reach the input path", route.forward)

    @Test
    fun `mask decoding agrees with upstream's constants (s2_5)`() {
        assertEquals(LEFT_MOVE, (MouseRouter.BUTTON_LEFT shl 3) or MouseRouter.TYPE_MOVE)
        assertEquals(LEFT_DOWN, (MouseRouter.BUTTON_LEFT shl 3) or MouseRouter.TYPE_DOWN)
        assertEquals(LEFT_UP, (MouseRouter.BUTTON_LEFT shl 3) or MouseRouter.TYPE_UP)
        assertEquals(RIGHT_UP, (MouseRouter.BUTTON_RIGHT shl 3) or MouseRouter.TYPE_UP)
        assertEquals(17, MouseRouter.RIGHT_DOWN)
        assertEquals(16, MouseRouter.RIGHT_MOVE)
        assertEquals(33, WHEEL_BUTTON_DOWN)
        assertEquals(34, WHEEL_BUTTON_UP)
        assertEquals(66, BACK_UP)
        assertEquals(3, MOUSE_TYPE_WHEEL)
        assertEquals(12, MouseRouter.DRAW_THRESHOLD_DP)
    }

    // ---- Row 1: move, any buttons (0, 8, 16, ...): cursor to (x, y); 0 and 8 forwarded, 16 not as a touch.

    @Test
    fun `row 1 - move without buttons moves the cursor and is forwarded`() {
        val route = mouse(0, 100, 200)
        forwarded(route, 0)
        assertEquals(listOf(Cursor(100, 200)), route.actions)
    }

    @Test
    fun `row 1 - move with the left button held moves the cursor and is forwarded (drag)`() {
        val route = mouse(LEFT_MOVE, 300, 400)
        forwarded(route, LEFT_MOVE)
        assertEquals(listOf(Cursor(300, 400)), route.actions)
    }

    @Test
    fun `row 1 - move with the right button held moves the cursor and is forwarded only as a position (mask 0)`() {
        val route = mouse(MouseRouter.RIGHT_MOVE, 50, 60)
        forwarded(route, 0) // never 16, never a touch: only the position (DEVIATIONS 5.4)
        assertEquals(listOf(Cursor(50, 60)), route.actions)
    }

    @Test
    fun `row 1 - move with left and right held is not forwarded (the finger stays where it is)`() {
        val route = mouse(MouseRouter.RIGHT_MOVE or LEFT_MOVE, 50, 60)
        consumed(route)
        assertEquals(listOf(Cursor(50, 60)), route.actions)
    }

    @Test
    fun `row 1 - move with only the middle or back button held moves the cursor and goes on as a position (mask 0)`() {
        forwarded(mouse(32, 1, 2), 0) // the input paths ignore 32/64: mask 0 keeps their position current
        forwarded(mouse(64, 3, 4), 0)
        forwarded(mouse(32 or 64, 3, 4), 0)
        assertEquals(listOf(Cursor(3, 4)), mouse(64, 3, 4).actions)
        forwarded(mouse(LEFT_MOVE or 32, 5, 6), LEFT_MOVE or 32) // left held: a drag stays as it is
    }

    @Test
    fun `row 1 - positions are scaled like InjectInputSink and clamped to the screen`() {
        assertEquals(listOf(Cursor(200, 400)), mouse(0, 100, 200, scale = 2).actions)
        assertEquals(listOf(Cursor(1919, 1079)), mouse(0, 5000, 5000).actions)
        assertEquals(listOf(Cursor(0, 0)), mouse(0, -5, -5).actions)
        assertEquals(listOf(Cursor(7, 9)), r.mouse(0, 7, 9, 0, 0, 0).actions) // scale unknown, no upper clamp
    }

    // ---- Row 2: left down / up / drag (9 / 10 / 8): no overlay action, forwarded (a touch, verified 2026-12-08).

    @Test
    fun `row 2 - left click and drag reach the input path unchanged, with no overlay action except the cursor`() {
        mouse(0, 500, 500)
        val down = mouse(LEFT_DOWN) // buttons carry 0, 0
        forwarded(down, LEFT_DOWN)
        assertTrue(down.actions.isEmpty())
        val drag = mouse(LEFT_MOVE, 520, 540)
        forwarded(drag, LEFT_MOVE)
        assertEquals(listOf(Cursor(520, 540)), drag.actions)
        val up = mouse(LEFT_UP)
        forwarded(up, LEFT_UP)
        assertTrue(up.actions.isEmpty())
        assertEquals(520, r.x) // a button's (0, 0) never moves the cursor
        assertEquals(540, r.y)
    }

    // ---- Row 3: right down (17): remember the start point, start a right gesture; not forwarded.

    @Test
    fun `row 3 - right down is consumed and shows nothing yet`() {
        mouse(0, 100, 100)
        val down = mouse(MouseRouter.RIGHT_DOWN)
        consumed(down)
        assertTrue(down.actions.isEmpty())
        assertFalse(r.drawing)
    }

    // ---- Row 4: right-held move (16): beyond the threshold from the start: drawing, append the point.

    @Test
    fun `row 4 - right-held move beyond the threshold starts a stroke at the press point and appends points`() {
        mouse(0, 100, 100)
        mouse(MouseRouter.RIGHT_DOWN)
        val first = mouse(MouseRouter.RIGHT_MOVE, 100 + threshold + 1, 100)
        forwarded(first, 0)
        assertEquals(listOf(Cursor(125, 100), StrokeStart(100, 100), StrokePoint(125, 100)), first.actions)
        assertTrue(r.drawing)
        val next = mouse(MouseRouter.RIGHT_MOVE, 130, 110)
        assertEquals(listOf(Cursor(130, 110), StrokePoint(130, 110)), next.actions)
    }

    @Test
    fun `row 4 - move below the threshold does not draw, and the up still pings (small jitter)`() {
        mouse(0, 100, 100)
        mouse(MouseRouter.RIGHT_DOWN)
        // exactly at the threshold (24 px): not beyond it
        assertEquals(listOf(Cursor(124, 100)), mouse(MouseRouter.RIGHT_MOVE, 124, 100).actions)
        assertEquals(listOf(Cursor(110, 110)), mouse(MouseRouter.RIGHT_MOVE, 110, 110).actions)
        assertFalse(r.drawing)
        val up = mouse(RIGHT_UP)
        consumed(up)
        assertEquals(listOf(Ping(110, 110)), up.actions) // at the pointer, not at the press point
    }

    @Test
    fun `row 4 - the threshold is a distance, diagonal included`() {
        mouse(0, 0, 0)
        mouse(MouseRouter.RIGHT_DOWN)
        assertFalse(mouse(MouseRouter.RIGHT_MOVE, 16, 16).actions.any { it is StrokeStart }) // 22.6 px
        assertTrue(mouse(MouseRouter.RIGHT_MOVE, 17, 17).actions.any { it is StrokeStart }) // 24.04 px
    }

    @Test
    fun `row 4 - right-held move without a right down (gesture not seen) moves the cursor only`() {
        val route = mouse(MouseRouter.RIGHT_MOVE, 400, 400)
        assertEquals(listOf(Cursor(400, 400)), route.actions)
        assertFalse(r.drawing)
    }

    // ---- Row 5: right up (18): not drawing: ping at the position; drawing: end the stroke. Not forwarded.

    @Test
    fun `row 5 - right down then up without a move is a ping at the cursor (no long press reaches the POS)`() {
        mouse(0, 640, 360)
        consumed(mouse(MouseRouter.RIGHT_DOWN))
        val up = mouse(RIGHT_UP) // carries 0, 0
        consumed(up)
        assertEquals(listOf(Ping(640, 360)), up.actions)
    }

    @Test
    fun `row 5 - right up while drawing ends the stroke without a ping`() {
        mouse(0, 100, 100)
        mouse(MouseRouter.RIGHT_DOWN)
        mouse(MouseRouter.RIGHT_MOVE, 200, 200)
        val up = mouse(RIGHT_UP)
        consumed(up)
        assertEquals(listOf(StrokeEnd), up.actions)
        assertFalse(r.drawing)
        // the next quick right click pings again
        mouse(MouseRouter.RIGHT_DOWN)
        assertEquals(listOf(Ping(200, 200)), mouse(RIGHT_UP).actions)
    }

    @Test
    fun `row 5 - a right up without its down still pings (gesture started before the router saw it)`() {
        mouse(0, 10, 20)
        assertEquals(listOf(Ping(10, 20)), mouse(RIGHT_UP).actions)
    }

    @Test
    fun `row 5 - a second right down while drawing ends that stroke and starts a new gesture`() {
        mouse(0, 0, 0)
        mouse(MouseRouter.RIGHT_DOWN)
        mouse(MouseRouter.RIGHT_MOVE, 100, 0)
        val again = mouse(MouseRouter.RIGHT_DOWN)
        consumed(again)
        assertEquals(listOf(StrokeEnd), again.actions)
        assertEquals(listOf(Ping(100, 0)), mouse(RIGHT_UP).actions)
    }

    // ---- Row 6: middle down / up (33 / 34): on up, clear all ink. Not forwarded (no HOME / RECENTS).

    @Test
    fun `row 6 - middle click clears and never reaches the input path`() {
        val down = mouse(WHEEL_BUTTON_DOWN)
        consumed(down)
        assertTrue(down.actions.isEmpty())
        val up = mouse(WHEEL_BUTTON_UP)
        consumed(up)
        assertEquals(listOf(Clear), up.actions)
    }

    @Test
    fun `row 6 - middle during a stroke clears and cancels the stroke - the rest of that gesture draws and pings nothing`() {
        mouse(0, 0, 0)
        mouse(MouseRouter.RIGHT_DOWN)
        mouse(MouseRouter.RIGHT_MOVE, 100, 0)
        assertTrue(r.drawing)
        consumed(mouse(WHEEL_BUTTON_DOWN))
        assertEquals(listOf(Clear), mouse(WHEEL_BUTTON_UP).actions)
        assertFalse(r.drawing)
        assertEquals(listOf(Cursor(200, 0)), mouse(MouseRouter.RIGHT_MOVE, 200, 0).actions)
        val up = mouse(RIGHT_UP)
        consumed(up)
        assertTrue(up.actions.isEmpty())
        // a new right click afterwards pings as usual
        mouse(MouseRouter.RIGHT_DOWN)
        assertEquals(listOf(Ping(200, 0)), mouse(RIGHT_UP).actions)
    }

    @Test
    fun `row 6 - middle while the right button is pressed but not drawing yet cancels the ping too`() {
        mouse(0, 5, 5)
        mouse(MouseRouter.RIGHT_DOWN)
        mouse(WHEEL_BUTTON_DOWN)
        assertEquals(listOf(Clear), mouse(WHEEL_BUTTON_UP).actions)
        assertTrue(mouse(RIGHT_UP).actions.isEmpty())
    }

    // ---- Row 7: wheel (type 3): none, forwarded.

    @Test
    fun `row 7 - wheel ticks are forwarded unchanged with their delta and change nothing on the overlay`() {
        mouse(0, 300, 300)
        val tick = r.mouse(MOUSE_TYPE_WHEEL, 0, -1, 1, 1919, 1079)
        forwarded(tick, MOUSE_TYPE_WHEEL)
        assertTrue(tick.actions.isEmpty())
        assertEquals(300, r.y) // the delta is not a position
        forwarded(mouse(MOUSE_TYPE_WHEEL or (1 shl 3)), MOUSE_TYPE_WHEEL or (1 shl 3)) // any type-3 mask
    }

    // ---- Row 8: back button (66): none, forwarded.

    @Test
    fun `row 8 - the back button is forwarded unchanged`() {
        val back = mouse(BACK_UP)
        forwarded(back, BACK_UP)
        assertTrue(back.actions.isEmpty())
        forwarded(mouse(65), 65) // its down too
    }

    // ---- Row 9: touch kind (mobile controllers, 4/5/6): none, forwarded.

    @Test
    fun `row 9 - touch-controller events are forwarded unchanged with no ping or ink`() {
        for (m in listOf(TOUCH_PAN_START, TOUCH_PAN_UPDATE, TOUCH_PAN_END, 1, 2, 3)) {
            val t = r.touch(m)
            forwarded(t, m)
            assertTrue(t.actions.isEmpty())
        }
    }

    // ---- Unknown masks: forwarded unchanged (forward-compatible).

    @Test
    fun `unknown masks are forwarded unchanged`() {
        for (m in listOf(4, 5, 6, 7, 12, 25, 26, 41, 42, (1 shl 8) or 1, (1 shl 8) or 2)) {
            val route = mouse(m)
            forwarded(route, m)
            assertTrue("$m", route.actions.isEmpty())
        }
    }

    // ---- Session ends.

    @Test
    fun `session ends mid-stroke - every session gone resets the overlay, the next right click pings`() {
        mouse(0, 0, 0)
        mouse(MouseRouter.RIGHT_DOWN)
        mouse(MouseRouter.RIGHT_MOVE, 100, 0)
        assertEquals(listOf(Reset), r.reset())
        assertFalse(r.drawing)
        assertFalse(r.known)
        assertEquals(0, r.x)
        // a late right up of the old gesture is no stroke end, and no ping either: the position is unknown again
        assertTrue(mouse(RIGHT_UP).actions.isEmpty())
        mouse(MouseRouter.RIGHT_DOWN)
        assertTrue(mouse(RIGHT_UP).actions.isEmpty())
        mouse(0, 40, 50) // the next session's first move
        mouse(MouseRouter.RIGHT_DOWN)
        assertEquals(listOf(Ping(40, 50)), mouse(RIGHT_UP).actions)
    }

    @Test
    fun `before the first move a right click pings nothing (buttons carry 0, 0)`() {
        assertFalse(r.known)
        consumed(mouse(MouseRouter.RIGHT_DOWN))
        val up = mouse(RIGHT_UP)
        consumed(up)
        assertTrue(up.actions.isEmpty())
    }

    @Test
    fun `a right press before the first move starts its gesture at the first move`() {
        mouse(MouseRouter.RIGHT_DOWN)
        assertEquals(listOf(Cursor(500, 500)), mouse(MouseRouter.RIGHT_MOVE, 500, 500).actions) // the start, no ink yet
        val draw = mouse(MouseRouter.RIGHT_MOVE, 600, 500)
        assertEquals(listOf(Cursor(600, 500), StrokeStart(500, 500), StrokePoint(600, 500)), draw.actions)
    }

    @Test
    fun `no ink while the left button is held`() {
        mouse(0, 0, 0)
        mouse(MouseRouter.RIGHT_DOWN)
        val both = MouseRouter.RIGHT_MOVE or LEFT_MOVE
        val held = mouse(both, 200, 0)
        consumed(held)
        assertEquals(listOf(Cursor(200, 0)), held.actions) // beyond the threshold, but the finger is down
        assertFalse(r.drawing)
        // left released: the right drag draws again
        assertTrue(mouse(MouseRouter.RIGHT_MOVE, 210, 0).actions.contains(StrokeStart(0, 0)))
        // a stroke in progress pauses while the left is held
        assertEquals(listOf(Cursor(220, 0)), mouse(both, 220, 0).actions)
        assertEquals(listOf(Cursor(230, 0), StrokePoint(230, 0)), mouse(MouseRouter.RIGHT_MOVE, 230, 0).actions)
    }

    @Test
    fun `one of several sessions ends mid-stroke - the stroke is finished and kept`() {
        mouse(0, 0, 0)
        mouse(MouseRouter.RIGHT_DOWN)
        mouse(MouseRouter.RIGHT_MOVE, 100, 0)
        assertEquals(listOf(StrokeEnd), r.sessionEnded())
        assertFalse(r.drawing)
        assertTrue(r.sessionEnded().isEmpty()) // nothing in progress: nothing to do
        // a pending right press is forgotten; its up (from a session still connected) pings like any lone up
        mouse(MouseRouter.RIGHT_DOWN)
        assertTrue(r.sessionEnded().isEmpty())
        assertEquals(listOf(Ping(100, 0)), mouse(RIGHT_UP).actions)
    }
}
