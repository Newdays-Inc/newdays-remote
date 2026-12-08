// NEWDAYS: overlay session lifecycle, show-taps and mask logging (spec PHASE5 s6.2, s6.4, s6.5; wave 5.4).
// Licence: AGPL-3.0.
package ca.newdays.remote.overlay

import ca.newdays.remote.overlay.OverlaySessions.Removal
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class OverlayLifecycleTest {
    // ---- OverlaySessions (s6.2: shown while at least one authorized session exists)

    @Test
    fun `the first authorized screen session shows the overlay, the last end removes it`() {
        val s = OverlaySessions()
        assertTrue(s.authorized(1, isFileTransfer = false))
        assertFalse(s.authorized(2, isFileTransfer = false))
        assertFalse(s.authorized(1, isFileTransfer = false)) // add_connection again for the same id
        assertEquals(Removal.OTHERS_REMAIN, s.removed(1))
        assertTrue(s.active)
        assertEquals(Removal.LAST, s.removed(2))
        assertFalse(s.active)
        assertEquals(Removal.NOT_COUNTED, s.removed(2)) // a duplicate end
    }

    @Test
    fun `file-transfer sessions never show the overlay`() {
        val s = OverlaySessions()
        assertFalse(s.authorized(7, isFileTransfer = true))
        assertFalse(s.active)
        assertEquals(Removal.NOT_COUNTED, s.removed(7))
        // ... and their end during a screen session leaves that session's stroke and overlay alone
        s.authorized(1, false)
        s.authorized(8, isFileTransfer = true)
        assertEquals(Removal.NOT_COUNTED, s.removed(8))
        assertTrue(s.active)
    }

    @Test
    fun `an uncounted session end leaves the stroke in progress alone, a counted one finishes it, the last resets`() {
        val r = MouseRouter(24)
        r.mouse(0, 0, 0, 1, 1919, 1079)
        r.mouse(MouseRouter.RIGHT_DOWN, 0, 0, 1, 1919, 1079)
        r.mouse(MouseRouter.RIGHT_MOVE, 100, 0, 1, 1919, 1079)
        assertTrue(r.drawing)
        assertTrue(OverlaySessions.routerOnEnd(Removal.NOT_COUNTED, r).isEmpty())
        assertTrue(r.drawing) // a file-transfer session ending does not cut the stroke
        assertEquals(listOf(OverlayAction.StrokeEnd), OverlaySessions.routerOnEnd(Removal.OTHERS_REMAIN, r))
        assertFalse(r.drawing)
        assertEquals(listOf(OverlayAction.Reset), OverlaySessions.routerOnEnd(Removal.LAST, r))
    }

    @Test
    fun `stop_capture ends every session (safety net for a missed end)`() {
        val s = OverlaySessions()
        assertFalse(s.allEnded())
        s.authorized(1, false)
        s.authorized(2, false)
        assertTrue(s.allEnded())
        assertFalse(s.active)
        assertEquals(Removal.NOT_COUNTED, s.removed(1)) // the late removal changes nothing
        assertTrue(s.authorized(3, false)) // the next session shows it again
    }

    // ---- ShowTaps (s6.4)

    private class Setting(var value: Int?, var writable: Boolean) {
        val writes = mutableListOf<Int>()
        val read: () -> Int? = { value }
        val write: (Int) -> Boolean = { v ->
            writes += v
            if (writable) value = v
            writable
        }
    }

    @Test
    fun `show taps is set at the session start and the previous value restored at the end`() {
        val st = Setting(0, writable = true)
        val t = ShowTaps(st.read, st.write)
        assertNull(t.supported)
        assertTrue(t.sessionStart())
        assertEquals(true, t.supported)
        assertEquals(1, st.value)
        assertTrue(t.sessionStart()) // a second start does not write again
        assertEquals(listOf(1), st.writes)
        t.sessionEnd()
        assertEquals(0, st.value)
        assertEquals(listOf(1, 0), st.writes)
        t.sessionEnd() // idempotent
        assertEquals(listOf(1, 0), st.writes)
    }

    @Test
    fun `refused write - recorded as unsupported (showTapsControl=false), nothing restored`() {
        val st = Setting(0, writable = false)
        val t = ShowTaps(st.read, st.write)
        assertFalse(t.sessionStart())
        assertEquals(false, t.supported)
        t.sessionEnd()
        assertEquals(listOf(1), st.writes) // only the attempt
        assertEquals(0, st.value)
    }

    @Test
    fun `unreadable setting - unsupported, never written`() {
        val st = Setting(null, writable = true)
        val t = ShowTaps(st.read, st.write)
        assertFalse(t.sessionStart())
        assertEquals(false, t.supported)
        t.sessionEnd()
        assertTrue(st.writes.isEmpty())
    }

    @Test
    fun `already on (set permanently by staging) - nothing written, nothing restored`() {
        val st = Setting(1, writable = true)
        val t = ShowTaps(st.read, st.write)
        assertTrue(t.sessionStart())
        t.sessionEnd()
        assertTrue(st.writes.isEmpty())
        assertEquals(1, st.value)
    }

    @Test
    fun `each session period is handled again`() {
        val st = Setting(0, writable = true)
        val t = ShowTaps(st.read, st.write)
        t.sessionStart()
        t.sessionEnd()
        t.sessionStart()
        t.sessionEnd()
        assertEquals(listOf(1, 0, 1, 0), st.writes)
        assertEquals("show_touches", ShowTaps.KEY)
    }

    // ---- MaskLog (s6.5 step 1, checklist row 8)

    @Test
    fun `masks are logged when they change, a drag only once`() {
        val l = MaskLog()
        assertTrue(l.changed(1, 0))
        assertFalse(l.changed(1, 0))
        assertTrue(l.changed(1, 17))
        assertTrue(l.changed(1, 16))
        assertFalse(l.changed(1, 16))
        assertFalse(l.changed(1, 16))
        assertTrue(l.changed(1, 18))
        assertTrue(l.changed(0, 18)) // another kind
        l.reset()
        assertTrue(l.changed(0, 18))
    }
}
