// NEWDAYS: what the overlay shows (spec PHASE5 s6.3, wave 5.4): cursor idle hide, pings (800 ms, at most 3), ink
// (persists until clear or reset, at most 200 strokes, points coalesced every 16 ms). Licence: AGPL-3.0.
package ca.newdays.remote.overlay

import ca.newdays.remote.overlay.OverlayAction.Clear
import ca.newdays.remote.overlay.OverlayAction.Cursor
import ca.newdays.remote.overlay.OverlayAction.Ping
import ca.newdays.remote.overlay.OverlayAction.Reset
import ca.newdays.remote.overlay.OverlayAction.StrokeEnd
import ca.newdays.remote.overlay.OverlayAction.StrokePoint
import ca.newdays.remote.overlay.OverlayAction.StrokeStart
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class OverlayModelTest {
    private val m = OverlayModel()
    private val t0 = 10_000L

    @Test
    fun `spec values`() {
        assertEquals(3_000L, OverlayModel.CURSOR_HIDE_MS)
        assertEquals(800L, OverlayModel.PING_MS)
        assertEquals(3, OverlayModel.MAX_PINGS)
        assertEquals(200, OverlayModel.MAX_STROKES)
        assertEquals(16L, OverlayModel.POINT_INTERVAL_MS)
    }

    @Test
    fun `cursor shows on a move, hides after 3 s idle, shows again on the next move`() {
        assertNull(m.cursor(t0))
        m.apply(Cursor(10, 20), t0)
        assertEquals(Pt(10, 20), m.cursor(t0))
        assertEquals(t0 + 3_000, m.cursorHidesAt(t0 + 1))
        assertEquals(Pt(10, 20), m.cursor(t0 + 2_999))
        assertNull(m.cursor(t0 + 3_000))
        assertNull(m.cursorHidesAt(t0 + 3_000))
        m.apply(Cursor(30, 40), t0 + 5_000)
        assertEquals(Pt(30, 40), m.cursor(t0 + 5_000))
    }

    @Test
    fun `a ping lasts 800 ms and at most 3 run at once (oldest dropped)`() {
        m.apply(Ping(1, 1), t0)
        assertEquals(1, m.pings(t0 + 799).size)
        assertTrue(m.pings(t0 + 800).isEmpty())
        for (i in 1..4) m.apply(Ping(i, i), t0 + 1_000 + i)
        val pings = m.pings(t0 + 1_010)
        assertEquals(listOf(Pt(2, 2), Pt(3, 3), Pt(4, 4)), pings.map { it.at })
    }

    @Test
    fun `a stroke starts at the press point, collects points and stays after its end`() {
        m.apply(StrokeStart(0, 0), t0)
        m.apply(StrokePoint(30, 0), t0)
        assertEquals(listOf(Pt(0, 0), Pt(30, 0)), m.current)
        m.apply(StrokePoint(40, 0), t0 + 20)
        m.apply(StrokeEnd, t0 + 30)
        assertNull(m.current)
        assertEquals(listOf(listOf(Pt(0, 0), Pt(30, 0), Pt(40, 0))), m.strokes)
        assertFalse(m.isEmpty(t0 + 999_999)) // ink persists (Q3)
    }

    @Test
    fun `points within 16 ms replace the last one, so the stroke still ends at the pointer`() {
        m.apply(StrokeStart(0, 0), t0)
        m.apply(StrokePoint(10, 0), t0)
        m.apply(StrokePoint(11, 0), t0 + 5)
        m.apply(StrokePoint(12, 0), t0 + 15)
        assertEquals(listOf(Pt(0, 0), Pt(12, 0)), m.current)
        m.apply(StrokePoint(20, 0), t0 + 16)
        assertEquals(listOf(Pt(0, 0), Pt(12, 0), Pt(20, 0)), m.current)
    }

    @Test
    fun `points without a stroke are ignored (cleared by a middle click)`() {
        m.apply(StrokePoint(1, 1), t0)
        assertNull(m.current)
        assertTrue(m.strokes.isEmpty())
    }

    @Test
    fun `at most 200 strokes - the oldest is dropped`() {
        for (i in 0 until 201) {
            m.apply(StrokeStart(i, 0), t0 + i * 100L)
            m.apply(StrokeEnd, t0 + i * 100L + 1)
        }
        assertEquals(200, m.strokes.size)
        assertEquals(Pt(1, 0), m.strokes.first().first())
        assertEquals(Pt(200, 0), m.strokes.last().first())
    }

    @Test
    fun `a very long stroke continues as a new one`() {
        m.apply(StrokeStart(0, 0), t0)
        for (i in 1..OverlayModel.MAX_POINTS + 5) m.apply(StrokePoint(i, 0), t0 + i * 20L)
        assertEquals(1, m.strokes.size)
        assertEquals(OverlayModel.MAX_POINTS, m.strokes[0].size)
        val cur = m.current!!
        assertEquals(m.strokes[0].last(), cur.first()) // no gap
        assertEquals(Pt(OverlayModel.MAX_POINTS + 5, 0), cur.last())
    }

    @Test
    fun `clear removes every stroke and the one being drawn, but not the cursor`() {
        m.apply(Cursor(5, 5), t0)
        m.apply(StrokeStart(0, 0), t0)
        m.apply(StrokeEnd, t0)
        m.apply(StrokeStart(1, 1), t0)
        m.apply(StrokePoint(50, 50), t0)
        m.apply(Clear, t0 + 1)
        assertTrue(m.strokes.isEmpty())
        assertNull(m.current)
        assertEquals(Pt(5, 5), m.cursor(t0 + 1))
        m.apply(StrokeEnd, t0 + 2) // the late end of the cleared stroke adds nothing
        assertTrue(m.strokes.isEmpty())
    }

    @Test
    fun `reset (session end) removes cursor, pings and ink`() {
        m.apply(Cursor(5, 5), t0)
        m.apply(Ping(5, 5), t0)
        m.apply(StrokeStart(0, 0), t0)
        m.apply(StrokePoint(50, 50), t0)
        m.apply(Reset, t0 + 1)
        assertTrue(m.isEmpty(t0 + 1))
        assertTrue(m.strokes.isEmpty())
    }
}
