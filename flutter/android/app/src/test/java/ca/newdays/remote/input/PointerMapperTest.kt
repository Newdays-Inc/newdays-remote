// NEWDAYS: JVM unit tests of the pointer mapping for injected input (spec PHASE5 s7.1, s2.5). Licence: AGPL-3.0.
package ca.newdays.remote.input

import android.view.KeyEvent
import ca.newdays.remote.input.InjectOp.Phase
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
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PointerMapperTest {
    // D3 Pro: 1920 x 1080, capture scale 1.
    private val maxX = 1919
    private val maxY = 1079

    private fun PointerMapper.m(mask: Int, x: Int, y: Int, now: Long = 0L, scale: Int = 1) =
        mouse(mask, x, y, scale, maxX, maxY, now)

    private fun PointerMapper.t(mask: Int, x: Int, y: Int, scale: Int = 1) = touch(mask, x, y, scale, maxX, maxY)

    @Test
    fun upstreamMasksHaveTheProtocolValues() {
        // mask = (buttons << 3) | type (s2.5). PointerMapper uses upstream's own constants (InputService.kt); this pins
        // them to the protocol, so an upstream change is noticed.
        assertEquals((1 shl 3) or 0, LEFT_MOVE)
        assertEquals((1 shl 3) or 1, LEFT_DOWN)
        assertEquals((1 shl 3) or 2, LEFT_UP)
        assertEquals((2 shl 3) or 2, RIGHT_UP)
        assertEquals((8 shl 3) or 2, BACK_UP)
        assertEquals((4 shl 3) or 1, WHEEL_BUTTON_DOWN)
        assertEquals((4 shl 3) or 2, WHEEL_BUTTON_UP)
        assertEquals(3, MOUSE_TYPE_WHEEL)
        assertEquals(90, MOUSE_WHEEL_STEP)
        assertEquals(LONG_TAP_DELAY, PointerMapper.RECENTS_HOLD_MS)
    }

    @Test
    fun hoverMovesTheFingerPositionOnly() {
        val p = PointerMapper()
        assertTrue(p.m(0, 100, 200).isEmpty())
        assertEquals(100, p.x)
        assertEquals(200, p.y)
        assertFalse(p.isDown)
    }

    @Test
    fun clickIsDownThenUpAtThePointer() {
        val p = PointerMapper()
        p.m(0, 300, 400)
        // As RustDesk's client sends them: the buttons at (0, 0), the position from the move.
        assertEquals(listOf(InjectOp.Touch(Phase.DOWN, 300, 400)), p.m(LEFT_DOWN, 0, 0))
        assertTrue(p.isDown)
        assertEquals(listOf(InjectOp.Touch(Phase.UP, 300, 400)), p.m(LEFT_UP, 0, 0))
        assertFalse(p.isDown)
    }

    @Test
    fun buttonsSentAtZeroActAtTheLastMovePosition() {
        // The device test: RustDesk's client sends LEFT_DOWN / LEFT_UP with x = y = 0; the position comes only with
        // moves. As upstream, the buttons act at the last move position, never at the top-left corner.
        val p = PointerMapper()
        p.m(0, 800, 500)
        assertEquals(listOf(InjectOp.Touch(Phase.DOWN, 800, 500)), p.m(LEFT_DOWN, 0, 0))
        assertEquals(listOf(InjectOp.Touch(Phase.UP, 800, 500)), p.m(LEFT_UP, 0, 0))
        assertEquals(800, p.x)
        assertEquals(500, p.y)
    }

    @Test
    fun aClickWithNoMoveBeforeItIsAtTheStartPosition() {
        // Nothing moved yet: the pointer is at upstream's start position (0, 0); the button coordinates are not used.
        val p = PointerMapper()
        assertEquals(listOf(InjectOp.Touch(Phase.DOWN, 0, 0)), p.m(LEFT_DOWN, 300, 400))
        assertEquals(listOf(InjectOp.Touch(Phase.UP, 0, 0)), p.m(LEFT_UP, 300, 400))
    }

    @Test
    fun dragMovesTheFingerAndEndsWithoutAJump() {
        val p = PointerMapper()
        p.m(0, 10, 10)
        assertEquals(listOf(InjectOp.Touch(Phase.DOWN, 10, 10)), p.m(LEFT_DOWN, 0, 0))
        assertEquals(listOf(InjectOp.Touch(Phase.MOVE, 50, 60)), p.m(LEFT_MOVE, 50, 60))
        // A plain move while the finger is down (a controller that drops the button bit) still drags.
        assertEquals(listOf(InjectOp.Touch(Phase.MOVE, 70, 80)), p.m(0, 70, 80))
        // The up (sent at 0, 0) lifts the finger where the drag ended: no jump to the corner (the notification shade).
        assertEquals(listOf(InjectOp.Touch(Phase.UP, 70, 80)), p.m(LEFT_UP, 0, 0))
    }

    @Test
    fun upWithoutDownAndDoubleDownAreSafe() {
        val p = PointerMapper()
        assertTrue(p.m(LEFT_UP, 5, 5).isEmpty())
        p.m(0, 5, 5)
        p.m(LEFT_DOWN, 0, 0)
        // A second down without an up never starts a second finger.
        assertTrue(p.m(LEFT_DOWN, 9, 9).isEmpty())
        assertEquals(5, p.x)
        assertTrue(p.isDown)
    }

    @Test
    fun positionsAreScaledAndClamped() {
        val p = PointerMapper()
        p.m(0, 400, 300, scale = 2)
        assertEquals(800, p.x)
        assertEquals(600, p.y)
        p.m(0, -5, 5000)
        assertEquals(0, p.x)
        assertEquals(maxY, p.y)
        p.m(0, 99999, -1)
        assertEquals(maxX, p.x)
        assertEquals(0, p.y)
    }

    @Test
    fun atScaleOneClientCoordinatesAreScreenPixels() {
        // pos (no half scale): the D3 Pro's 1920 x 1080 screen, the client's coordinates land where they were clicked,
        // corners included; nothing collapses to the bottom-right corner.
        val p = PointerMapper()
        p.m(0, 960, 540)
        assertEquals(listOf(InjectOp.Touch(Phase.DOWN, 960, 540)), p.m(LEFT_DOWN, 0, 0))
        assertEquals(listOf(InjectOp.Touch(Phase.UP, 960, 540)), p.m(LEFT_UP, 0, 0))
        p.m(0, 0, 0)
        assertEquals(listOf(InjectOp.Touch(Phase.DOWN, 0, 0)), p.m(LEFT_DOWN, 0, 0))
        p.m(LEFT_UP, 0, 0)
        p.m(0, maxX, maxY)
        assertEquals(listOf(InjectOp.Touch(Phase.DOWN, maxX, maxY)), p.m(LEFT_DOWN, 0, 0))
    }

    @Test
    fun fullSizeCoordinatesWithScaleTwoCollapseToTheCorner() {
        // The device-test failure, pinned: 1920-space coordinates multiplied by a half-scale factor of 2 are clamped
        // to the bottom-right corner. pos therefore never runs at scale 2 (CapabilityPolicy.halfScale).
        val p = PointerMapper()
        p.m(0, 1200, 700, scale = 2)
        assertEquals(listOf(InjectOp.Touch(Phase.DOWN, maxX, maxY)), p.m(LEFT_DOWN, 0, 0, scale = 2))
    }

    @Test
    fun unknownScreenSizeOnlyClampsAtZero() {
        val p = PointerMapper()
        p.mouse(0, 5000, 4000, 1, 0, 0, 0L)
        assertEquals(5000, p.x)
        assertEquals(4000, p.y)
    }

    @Test
    fun rightClickIsALongPressAtTheLastMovePosition() {
        // As upstream (longPress(mouseX, mouseY)): the right button's own coordinates (0, 0) are not used.
        val p = PointerMapper()
        p.m(0, 20, 30)
        assertEquals(listOf(InjectOp.LongPress(20, 30)), p.m(RIGHT_UP, 0, 0))
        assertEquals(20, p.x)
        assertEquals(30, p.y)
    }

    @Test
    fun rightClickWhileDraggingIsIgnoredUnlikeUpstream() {
        // Upstream's long press cancels its drag gesture; a second injected press would corrupt the touch stream.
        val p = PointerMapper()
        p.m(0, 20, 30)
        p.m(LEFT_DOWN, 0, 0)
        assertTrue(p.m(RIGHT_UP, 0, 0).isEmpty())
    }

    @Test
    fun rightDownAndRightDragAreIgnoredAsUpstream() {
        val p = PointerMapper()
        assertTrue(p.m((2 shl 3) or 1, 20, 30).isEmpty())
        assertTrue(p.m((2 shl 3) or 0, 40, 50).isEmpty())
        assertEquals(0, p.x) // upstream moves its pointer only on mask 0 and LEFT_MOVE
    }

    @Test
    fun backButtonIsTheBackKey() {
        assertEquals(listOf(InjectOp.Key(KeyEvent.KEYCODE_BACK)), PointerMapper().m(BACK_UP, 0, 0))
    }

    @Test
    fun middleClickIsHomeAndAHeldMiddleIsRecents() {
        val p = PointerMapper()
        assertTrue(p.m(WHEEL_BUTTON_DOWN, 0, 0, now = 1_000).isEmpty())
        assertEquals(listOf(InjectOp.Key(KeyEvent.KEYCODE_HOME)), p.m(WHEEL_BUTTON_UP, 0, 0, now = 1_150))
        p.m(WHEEL_BUTTON_DOWN, 0, 0, now = 2_000)
        assertEquals(listOf(InjectOp.Key(KeyEvent.KEYCODE_APP_SWITCH)), p.m(WHEEL_BUTTON_UP, 0, 0, now = 2_000 + PointerMapper.RECENTS_HOLD_MS))
        // An up without a down does nothing.
        assertTrue(p.m(WHEEL_BUTTON_UP, 0, 0, now = 3_000).isEmpty())
    }

    @Test
    fun wheelTicksAreShortSwipesAtThePointer() {
        val p = PointerMapper()
        p.m(0, 500, 500)
        // y < 0 = wheel down = the finger moves up (as upstream).
        assertEquals(listOf(InjectOp.Swipe(500, 500, 500 - MOUSE_WHEEL_STEP)), p.m(MOUSE_TYPE_WHEEL, 0, -120))
        assertEquals(listOf(InjectOp.Swipe(500, 500, 500 + MOUSE_WHEEL_STEP)), p.m(MOUSE_TYPE_WHEEL, 0, 120))
        // The wheel's y is a delta, never a position.
        assertEquals(500, p.y)
    }

    @Test
    fun wheelTicksNearTheTopOrHorizontalAreDroppedAsUpstream() {
        val p = PointerMapper()
        // Upstream drops a tick while the pointer is less than MOUSE_WHEEL_STEP from the top, in both directions.
        p.m(0, 500, MOUSE_WHEEL_STEP - 1)
        assertTrue(p.m(MOUSE_TYPE_WHEEL, 0, -120).isEmpty())
        assertTrue(p.m(MOUSE_TYPE_WHEEL, 0, 120).isEmpty())
        p.m(0, 500, MOUSE_WHEEL_STEP)
        assertEquals(listOf(InjectOp.Swipe(500, MOUSE_WHEEL_STEP, 0)), p.m(MOUSE_TYPE_WHEEL, 0, -120))
        // Near the bottom it swipes, as upstream (the end point may be past the edge).
        p.m(0, 500, maxY - 10)
        assertEquals(listOf(InjectOp.Swipe(500, maxY - 10, maxY - 10 + MOUSE_WHEEL_STEP)), p.m(MOUSE_TYPE_WHEEL, 0, 120))
        // y = 0: a horizontal tick.
        p.m(0, 500, 500)
        assertTrue(p.m(MOUSE_TYPE_WHEEL, 0, 0).isEmpty())
    }

    @Test
    fun wheelTicksWhileDraggingAreDroppedUnlikeUpstream() {
        val p = PointerMapper()
        p.m(0, 500, 500)
        p.m(LEFT_DOWN, 0, 0)
        assertTrue(p.m(MOUSE_TYPE_WHEEL, 0, 120).isEmpty())
    }

    @Test
    fun legacyAndUnknownMasksAreIgnored() {
        val p = PointerMapper()
        for (mask in listOf(523331, 963, 4, 12, 17, 16)) assertTrue("mask $mask", p.m(mask, 1, 1).isEmpty())
    }

    @Test
    fun touchPanIsDownMovesUpAsUpstream() {
        val p = PointerMapper()
        assertEquals(listOf(InjectOp.Touch(Phase.DOWN, 100, 100)), p.t(TOUCH_PAN_START, 100, 100))
        // Pan update carries a delta that upstream subtracts.
        assertEquals(listOf(InjectOp.Touch(Phase.MOVE, 90, 80)), p.t(TOUCH_PAN_UPDATE, 10, 20))
        assertEquals(listOf(InjectOp.Touch(Phase.UP, 90, 80)), p.t(TOUCH_PAN_END, 300, 300))
        assertFalse(p.isDown)
        assertEquals(300, p.x)
    }

    @Test
    fun aSecondPanStartLiftsTheFirstFingerUnlikeUpstream() {
        // Upstream starts a new gesture (which replaces the old one); injected, the first finger must be lifted.
        val p = PointerMapper()
        p.t(TOUCH_PAN_START, 100, 100)
        assertEquals(
            listOf(InjectOp.Touch(Phase.UP, 100, 100), InjectOp.Touch(Phase.DOWN, 200, 200)),
            p.t(TOUCH_PAN_START, 200, 200)
        )
    }

    @Test
    fun panUpdateWithoutStartOnlyMoves() {
        val p = PointerMapper()
        p.m(0, 100, 100)
        assertTrue(p.t(TOUCH_PAN_UPDATE, 10, 10).isEmpty())
        assertEquals(90, p.x)
        assertTrue(p.t(TOUCH_PAN_END, 0, 0).isEmpty())
        assertTrue(p.t(1, 0, 0).isEmpty()) // scale gestures are ignored, as upstream
    }

    @Test
    fun resetLiftsAHeldFingerOnce() {
        val p = PointerMapper()
        p.m(0, 40, 50)
        p.m(LEFT_DOWN, 0, 0)
        assertEquals(listOf(InjectOp.Touch(Phase.UP, 40, 50)), p.reset())
        assertFalse(p.isDown)
        assertTrue(p.reset().isEmpty())
        // A pending middle press is forgotten.
        p.m(WHEEL_BUTTON_DOWN, 0, 0, now = 0)
        p.reset()
        assertTrue(p.m(WHEEL_BUTTON_UP, 0, 0, now = 10).isEmpty())
    }
}
