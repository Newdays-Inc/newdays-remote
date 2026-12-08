// NEWDAYS: JVM unit tests of the pointer mapping for injected input (spec PHASE5 s7.1, s2.5). Licence: AGPL-3.0.
package ca.newdays.remote.input

import ca.newdays.remote.input.InjectOp.Phase
import ca.newdays.remote.input.PointerMapper.Companion.BACK_UP
import ca.newdays.remote.input.PointerMapper.Companion.LEFT_DOWN
import ca.newdays.remote.input.PointerMapper.Companion.LEFT_MOVE
import ca.newdays.remote.input.PointerMapper.Companion.LEFT_UP
import ca.newdays.remote.input.PointerMapper.Companion.MOUSE_TYPE_WHEEL
import ca.newdays.remote.input.PointerMapper.Companion.RIGHT_UP
import ca.newdays.remote.input.PointerMapper.Companion.TOUCH_PAN_END
import ca.newdays.remote.input.PointerMapper.Companion.TOUCH_PAN_START
import ca.newdays.remote.input.PointerMapper.Companion.TOUCH_PAN_UPDATE
import ca.newdays.remote.input.PointerMapper.Companion.WHEEL_BUTTON_DOWN
import ca.newdays.remote.input.PointerMapper.Companion.WHEEL_BUTTON_UP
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
    fun masksMatchUpstream() {
        // mask = (buttons << 3) | type (s2.5); values of upstream's InputService.kt.
        assertEquals((1 shl 3) or 0, LEFT_MOVE)
        assertEquals((1 shl 3) or 1, LEFT_DOWN)
        assertEquals((1 shl 3) or 2, LEFT_UP)
        assertEquals((2 shl 3) or 2, RIGHT_UP)
        assertEquals((8 shl 3) or 2, BACK_UP)
        assertEquals((4 shl 3) or 1, WHEEL_BUTTON_DOWN)
        assertEquals((4 shl 3) or 2, WHEEL_BUTTON_UP)
        assertEquals(3, MOUSE_TYPE_WHEEL)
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
        assertEquals(listOf(InjectOp.Touch(Phase.DOWN, 300, 400)), p.m(LEFT_DOWN, 300, 400))
        assertTrue(p.isDown)
        assertEquals(listOf(InjectOp.Touch(Phase.UP, 300, 400)), p.m(LEFT_UP, 300, 400))
        assertFalse(p.isDown)
    }

    @Test
    fun dragMovesTheFinger() {
        val p = PointerMapper()
        p.m(LEFT_DOWN, 10, 10)
        assertEquals(listOf(InjectOp.Touch(Phase.MOVE, 50, 60)), p.m(LEFT_MOVE, 50, 60))
        // A plain move while the finger is down (a controller that drops the button bit) still drags.
        assertEquals(listOf(InjectOp.Touch(Phase.MOVE, 70, 80)), p.m(0, 70, 80))
        assertEquals(listOf(InjectOp.Touch(Phase.UP, 70, 80)), p.m(LEFT_UP, 70, 80))
    }

    @Test
    fun upWithoutDownAndDoubleDownAreSafe() {
        val p = PointerMapper()
        assertTrue(p.m(LEFT_UP, 5, 5).isEmpty())
        p.m(LEFT_DOWN, 5, 5)
        // A second down without an up never starts a second finger.
        assertEquals(listOf(InjectOp.Touch(Phase.MOVE, 9, 9)), p.m(LEFT_DOWN, 9, 9))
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
    fun unknownScreenSizeOnlyClampsAtZero() {
        val p = PointerMapper()
        p.mouse(0, 5000, 4000, 1, 0, 0, 0L)
        assertEquals(5000, p.x)
        assertEquals(4000, p.y)
    }

    @Test
    fun rightClickIsALongPressButNotWhileDragging() {
        val p = PointerMapper()
        assertEquals(listOf(InjectOp.LongPress(20, 30)), p.m(RIGHT_UP, 20, 30))
        p.m(LEFT_DOWN, 20, 30)
        assertTrue(p.m(RIGHT_UP, 20, 30).isEmpty())
    }

    @Test
    fun rightDownAndRightDragAreIgnoredAsStock() {
        val p = PointerMapper()
        assertTrue(p.m((2 shl 3) or 1, 20, 30).isEmpty())
        assertTrue(p.m((2 shl 3) or 0, 40, 50).isEmpty())
        assertEquals(0, p.x) // a move with the right button held does not move the stock pointer either
    }

    @Test
    fun backButtonIsTheBackKey() {
        assertEquals(listOf(InjectOp.Key(PointerMapper.KEYCODE_BACK)), PointerMapper().m(BACK_UP, 0, 0))
    }

    @Test
    fun middleClickIsHomeAndAHeldMiddleIsRecents() {
        val p = PointerMapper()
        assertTrue(p.m(WHEEL_BUTTON_DOWN, 0, 0, now = 1_000).isEmpty())
        assertEquals(listOf(InjectOp.Key(PointerMapper.KEYCODE_HOME)), p.m(WHEEL_BUTTON_UP, 0, 0, now = 1_150))
        p.m(WHEEL_BUTTON_DOWN, 0, 0, now = 2_000)
        assertEquals(listOf(InjectOp.Key(PointerMapper.KEYCODE_APP_SWITCH)), p.m(WHEEL_BUTTON_UP, 0, 0, now = 2_000 + PointerMapper.RECENTS_HOLD_MS))
        // An up without a down does nothing.
        assertTrue(p.m(WHEEL_BUTTON_UP, 0, 0, now = 3_000).isEmpty())
    }

    @Test
    fun wheelTicksAreShortSwipesAtThePointer() {
        val p = PointerMapper()
        p.m(0, 500, 500)
        // y < 0 = wheel down = the finger moves up (stock).
        assertEquals(listOf(InjectOp.Swipe(500, 500, 500 - PointerMapper.WHEEL_STEP)), p.m(MOUSE_TYPE_WHEEL, 0, -120))
        assertEquals(listOf(InjectOp.Swipe(500, 500, 500 + PointerMapper.WHEEL_STEP)), p.m(MOUSE_TYPE_WHEEL, 0, 120))
        // The wheel's y is a delta, never a position.
        assertEquals(500, p.y)
    }

    @Test
    fun wheelTicksThatLeaveTheScreenOrAreHorizontalAreDropped() {
        val p = PointerMapper()
        p.m(0, 500, 10)
        assertTrue(p.m(MOUSE_TYPE_WHEEL, 0, -120).isEmpty())
        p.m(0, 500, maxY - 10)
        assertTrue(p.m(MOUSE_TYPE_WHEEL, 0, 120).isEmpty())
        p.m(0, 500, 500)
        assertTrue(p.m(MOUSE_TYPE_WHEEL, 0, 0).isEmpty())
        p.m(LEFT_DOWN, 500, 500)
        assertTrue(p.m(MOUSE_TYPE_WHEEL, 0, 120).isEmpty())
    }

    @Test
    fun legacyAndUnknownMasksAreIgnored() {
        val p = PointerMapper()
        for (mask in listOf(523331, 963, 4, 12, 17, 16)) assertTrue("mask $mask", p.m(mask, 1, 1).isEmpty())
    }

    @Test
    fun touchPanIsDownMovesUpAsStock() {
        val p = PointerMapper()
        assertEquals(listOf(InjectOp.Touch(Phase.DOWN, 100, 100)), p.t(TOUCH_PAN_START, 100, 100))
        // Pan update carries a delta that upstream subtracts.
        assertEquals(listOf(InjectOp.Touch(Phase.MOVE, 90, 80)), p.t(TOUCH_PAN_UPDATE, 10, 20))
        assertEquals(listOf(InjectOp.Touch(Phase.UP, 90, 80)), p.t(TOUCH_PAN_END, 300, 300))
        assertFalse(p.isDown)
        assertEquals(300, p.x)
    }

    @Test
    fun aSecondPanStartLiftsTheFirstFinger() {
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
        assertTrue(p.t(1, 0, 0).isEmpty()) // scale gestures are ignored, as stock
    }

    @Test
    fun resetLiftsAHeldFingerOnce() {
        val p = PointerMapper()
        p.m(LEFT_DOWN, 40, 50)
        assertEquals(listOf(InjectOp.Touch(Phase.UP, 40, 50)), p.reset())
        assertFalse(p.isDown)
        assertTrue(p.reset().isEmpty())
        // A pending middle press is forgotten.
        p.m(WHEEL_BUTTON_DOWN, 0, 0, now = 0)
        p.reset()
        assertTrue(p.m(WHEEL_BUTTON_UP, 0, 0, now = 10).isEmpty())
    }
}
