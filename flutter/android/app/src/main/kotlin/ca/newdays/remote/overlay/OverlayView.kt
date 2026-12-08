// NEWDAYS: the supporter overlay's single custom View (spec PHASE5 s6.3, wave 5.4): cursor (24 dp arrow, white with a
// dark outline), pings (ring 0 -> 48 dp fading out over 800 ms) and ink (4 dp, Newdays coral), drawn from OverlayModel
// on the main thread. Redraws are requested with postInvalidateOnAnimation, so a burst of moves is drawn once per frame.
// It lives in a full-screen window that never receives touches (NewdaysOverlay); it is captured like any window, so the
// supporter sees it too (s6.2).
// Licence: AGPL-3.0, as the rest of this repository (newdays/MODIFICATIONS.md).
package ca.newdays.remote.overlay

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.os.SystemClock
import android.util.TypedValue
import android.view.View
import ca.newdays.remote.NewdaysColors

class OverlayView(context: Context, private val model: OverlayModel) : View(context) {
    private val loc = IntArray(2)
    private val path = Path() // the stroke being drawn, rebuilt each frame

    // Main thread: one Path per finished stroke (finished strokes never change), keyed by the stroke itself.
    private val finished = java.util.IdentityHashMap<List<Pt>, Path>()
    private val arrow = Path()

    private val inkPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = dp(INK_DP)
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
        color = NewdaysColors.CORAL
    }
    private val pingPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = dp(3f)
        color = NewdaysColors.CORAL
    }
    private val cursorFill = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = 0xFFFFFFFF.toInt()
    }
    private val cursorLine = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = dp(1.5f)
        strokeJoin = Paint.Join.ROUND
        color = NewdaysColors.INK
    }

    // Main thread: one pending redraw for the cursor's hide time.
    private val hideCheck = Runnable { invalidate() }

    init {
        // A classic pointer arrow in a 24 x 24 dp box, tip at (0, 0) = the pointer position.
        val u = dp(CURSOR_DP) / 24f
        arrow.moveTo(0f, 0f)
        arrow.lineTo(0f, 18f * u)
        arrow.lineTo(4.5f * u, 14f * u)
        arrow.lineTo(7.5f * u, 21f * u)
        arrow.lineTo(10.5f * u, 19.8f * u)
        arrow.lineTo(7.6f * u, 13f * u)
        arrow.lineTo(13f * u, 13f * u)
        arrow.close()
    }

    /** Any thread: a new action was applied; redraw at the next frame (coalesced). */
    fun changed() {
        postInvalidateOnAnimation()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val now = SystemClock.uptimeMillis()
        // Model coordinates are screen pixels; the window may not start at the screen's origin.
        getLocationOnScreen(loc)
        canvas.save()
        canvas.translate(-loc[0].toFloat(), -loc[1].toFloat())
        var animating = false
        var hidesAt: Long? = null
        synchronized(model) {
            for (s in model.strokes) drawFinished(canvas, s)
            // Strokes dropped by a clear, a reset or the 200 cap lose their cached Path.
            if (finished.size > model.strokes.size) {
                val live = java.util.Collections.newSetFromMap(java.util.IdentityHashMap<List<Pt>, Boolean>())
                live.addAll(model.strokes)
                finished.keys.retainAll(live)
            }
            model.current?.let { drawStroke(canvas, it) }
            val pings = model.pings(now)
            val maxR = dp(PING_DP)
            for (p in pings) {
                val t = ((now - p.startMs).toFloat() / OverlayModel.PING_MS).coerceIn(0f, 1f)
                pingPaint.alpha = ((1f - t) * 255).toInt()
                canvas.drawCircle(p.at.x.toFloat(), p.at.y.toFloat(), maxR * t, pingPaint)
            }
            animating = pings.isNotEmpty()
            model.cursor(now)?.let { c ->
                canvas.save()
                canvas.translate(c.x.toFloat(), c.y.toFloat())
                canvas.drawPath(arrow, cursorFill)
                canvas.drawPath(arrow, cursorLine)
                canvas.restore()
            }
            hidesAt = model.cursorHidesAt(now)
        }
        canvas.restore()
        if (animating) postInvalidateOnAnimation()
        removeCallbacks(hideCheck)
        hidesAt?.let { postDelayed(hideCheck, (it - now).coerceAtLeast(1L)) }
    }

    override fun onDetachedFromWindow() {
        removeCallbacks(hideCheck)
        finished.clear()
        super.onDetachedFromWindow()
    }

    private fun drawFinished(canvas: Canvas, s: List<Pt>) {
        if (s.size < 2) {
            drawStroke(canvas, s)
            return
        }
        val p = finished.getOrPut(s) { Path().also { fill(it, s) } }
        canvas.drawPath(p, inkPaint)
    }

    private fun fill(p: Path, s: List<Pt>) {
        p.rewind()
        p.moveTo(s[0].x.toFloat(), s[0].y.toFloat())
        for (i in 1 until s.size) p.lineTo(s[i].x.toFloat(), s[i].y.toFloat())
    }

    private fun drawStroke(canvas: Canvas, s: List<Pt>) {
        if (s.isEmpty()) return
        if (s.size == 1) {
            canvas.drawPoint(s[0].x.toFloat(), s[0].y.toFloat(), inkPaint)
            return
        }
        fill(path, s)
        canvas.drawPath(path, inkPaint)
    }

    private fun dp(v: Float): Float = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v, resources.displayMetrics)

    companion object {
        /** s6.3 visuals (placeholders until the owner's colours, Q2). */
        const val CURSOR_DP = 24f
        const val PING_DP = 48f
        const val INK_DP = 4f
    }
}
