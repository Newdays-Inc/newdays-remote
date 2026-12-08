// NEWDAYS: what the supporter overlay shows (spec PHASE5 s6.3, wave 5.4): cursor, pings, ink. Pure Kotlin, unit-tested
// on the JVM (OverlayModelTest). OverlayView draws it on the main thread; NewdaysOverlay applies the router's actions
// from the Rust input threads. Not thread-safe: both hold the model's own monitor (synchronized(model)).
// Licence: AGPL-3.0, as the rest of this repository (newdays/MODIFICATIONS.md).
package ca.newdays.remote.overlay

/** A point in screen pixels. */
data class Pt(val x: Int, val y: Int)

/** A ping at [at], started at [startMs] (monotonic clock). */
data class PingState(val at: Pt, val startMs: Long)

class OverlayModel {
    /** Finished strokes, oldest first (at most [MAX_STROKES], the oldest is dropped). */
    val strokes = ArrayList<List<Pt>>()

    /** The stroke being drawn, or null. */
    var current: MutableList<Pt>? = null
        private set

    private var lastPointMs = 0L
    private var cursorAt: Pt? = null
    private var cursorMovedMs = 0L
    private val pings = ArrayList<PingState>()

    /** Apply one router action at [nowMs] (a monotonic clock, e.g. SystemClock.uptimeMillis). */
    fun apply(action: OverlayAction, nowMs: Long) {
        when (action) {
            is OverlayAction.Cursor -> {
                cursorAt = Pt(action.x, action.y)
                cursorMovedMs = nowMs
            }
            is OverlayAction.Ping -> {
                if (pings.size >= MAX_PINGS) pings.removeAt(0)
                pings.add(PingState(Pt(action.x, action.y), nowMs))
            }
            is OverlayAction.StrokeStart -> {
                endStroke()
                current = arrayListOf(Pt(action.x, action.y))
                lastPointMs = nowMs
            }
            is OverlayAction.StrokePoint -> addPoint(Pt(action.x, action.y), nowMs)
            OverlayAction.StrokeEnd -> endStroke()
            OverlayAction.Clear -> {
                strokes.clear()
                current = null
            }
            OverlayAction.Reset -> {
                strokes.clear()
                current = null
                pings.clear()
                cursorAt = null
            }
        }
    }

    /** The cursor, or null when it never moved or has been idle for [CURSOR_HIDE_MS] (shown again on the next move). */
    fun cursor(nowMs: Long): Pt? {
        val at = cursorAt ?: return null
        return if (nowMs - cursorMovedMs < CURSOR_HIDE_MS) at else null
    }

    /** When the visible cursor hides (for one redraw then), or null when it is hidden already. */
    fun cursorHidesAt(nowMs: Long): Long? = if (cursor(nowMs) != null) cursorMovedMs + CURSOR_HIDE_MS else null

    /** The pings still animating at [nowMs], oldest first; finished ones are dropped. */
    fun pings(nowMs: Long): List<PingState> {
        pings.removeAll { nowMs - it.startMs >= PING_MS }
        return ArrayList(pings)
    }

    /** True when nothing is drawn at [nowMs] (no cursor, ping or ink). */
    fun isEmpty(nowMs: Long): Boolean = cursor(nowMs) == null && pings(nowMs).isEmpty() && strokes.isEmpty() && current == null

    /**
     * s6.3 "points coalesced at most every 16 ms": a point within [POINT_INTERVAL_MS] of the last one kept replaces it
     * (the stroke still ends where the pointer is); a long stroke continues as a new one after [MAX_POINTS] points.
     */
    private fun addPoint(p: Pt, nowMs: Long) {
        val stroke = current ?: return // no stroke started (or cleared by a middle click): nothing to draw
        if (stroke.size > 1 && nowMs - lastPointMs < POINT_INTERVAL_MS) {
            stroke[stroke.size - 1] = p
            return
        }
        if (stroke.size >= MAX_POINTS) {
            val last = stroke[stroke.size - 1]
            endStroke()
            current = arrayListOf(last)
        }
        current!!.add(p)
        lastPointMs = nowMs
    }

    private fun endStroke() {
        val stroke = current ?: return
        current = null
        if (strokes.size >= MAX_STROKES) strokes.removeAt(0)
        strokes.add(stroke)
    }

    companion object {
        /** s6.3: the cursor hides after 3 s without a move. */
        const val CURSOR_HIDE_MS = 3_000L

        /** s6.3: a ping expands and fades out over 800 ms ... */
        const val PING_MS = 800L

        /** ... and at most 3 run at once (the oldest is dropped). */
        const val MAX_PINGS = 3

        /** s6.3 (Q3): ink persists until a middle click or the session end, at most 200 strokes. */
        const val MAX_STROKES = 200

        /** s6.3: points coalesced at most every 16 ms. */
        const val POINT_INTERVAL_MS = 16L

        /** One stroke holds at most this many points; longer ones continue as a new stroke. */
        const val MAX_POINTS = 2_000
    }
}
