package dev.subt.trainingwidget

import android.content.Context
import android.graphics.Canvas
import android.graphics.DashPathEffect
import android.graphics.Paint
import android.graphics.Path
import android.view.View
import kotlin.math.floor

/**
 * Navigation map: the route and your dot, turning with you (your direction is up). Paved stretches solid blue, unpaved dashed orange (when
 * the map data says), the part already run grey, "no sidewalk" stretches red, the turnaround amber and the end white. Drawn from the route
 * alone, so it needs no signal.
 */
class NavMapView(ctx: Context) : View(ctx) {
    private val d = resources.displayMetrics.density
    var line: NavLine? = null
    var unpaved: List<Boolean?> = emptyList()
    var turnaround: Double? = null
    var endAlong: Double? = null
    var stretches: List<NavStretch> = emptyList()
    var turnMarks: List<Double> = emptyList()
    var caption: String = "Map rotates with you"
    private var px = 0.0
    private var py = 0.0
    private var heading: Double? = null
    private var along = 0.0
    private var hasPos = false

    fun setPos(x: Double, y: Double, heading: Double?, along: Double) {
        px = x; py = y; this.heading = heading; this.along = along; hasPos = true
        invalidate()
    }

    private fun stroke(color: Int, wDp: Float) = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        this.color = color; style = Paint.Style.STROKE; strokeWidth = wDp * d; strokeCap = Paint.Cap.ROUND; strokeJoin = Paint.Join.ROUND
    }
    private fun fill(color: Int) = Paint(Paint.ANTI_ALIAS_FLAG).apply { this.color = color; style = Paint.Style.FILL }

    override fun onDraw(c: Canvas) {
        c.drawColor(MAP_BG)
        val l = line ?: return
        val w = width.toFloat(); val h = height.toFloat()
        val cx: Float; val cy: Float; val s: Float; val ox: Double; val oy: Double
        if (hasPos) {
            cx = w / 2; cy = h * 0.70f
            s = h * 0.70f / 260f   // about 260 m ahead of you fits above the dot
            ox = px; oy = py
        } else {
            // before the run: the whole route, north up
            val x0 = l.x.minOrNull() ?: 0.0; val x1 = l.x.maxOrNull() ?: 0.0
            val y0 = l.y.minOrNull() ?: 0.0; val y1 = l.y.maxOrNull() ?: 0.0
            cx = w / 2; cy = h / 2
            s = minOf((w - 40 * d) / maxOf(50.0, x1 - x0).toFloat(), (h - 50 * d) / maxOf(50.0, y1 - y0).toFloat())
            ox = (x0 + x1) / 2; oy = (y0 + y1) / 2
        }
        fun sx(x: Double) = ((x - ox) * s).toFloat()
        fun sy(y: Double) = (-(y - oy) * s).toFloat()

        c.save()
        c.translate(cx, cy)
        if (hasPos) heading?.let { c.rotate(-it.toFloat()) }

        // a faint 100 m grid, so the map visibly moves
        val grid = stroke(GRID, 1f)
        val r = 900.0
        var gx = floor((ox - r) / 100) * 100
        while (gx <= ox + r) { c.drawLine(sx(gx), sy(oy - r), sx(gx), sy(oy + r), grid); gx += 100 }
        var gy = floor((oy - r) / 100) * 100
        while (gy <= oy + r) { c.drawLine(sx(ox - r), sy(gy), sx(ox + r), sy(gy), grid); gy += 100 }

        // the route, in runs of one style
        val done = stroke(DONE, 6f)
        val paved = stroke(PAVED, 6f)
        val trail = stroke(TRAIL, 6f).apply { pathEffect = DashPathEffect(floatArrayOf(10 * d, 7 * d), 0f) }
        var path = Path(); var style = -1
        fun flush() { if (style >= 0) c.drawPath(path, when (style) { 0 -> done; 1 -> trail; else -> paved }) }
        for (i in 0 until l.n - 1) {
            val st = if (hasPos && l.cum[i + 1] <= along) 0 else if (unpaved.getOrNull(i) == true) 1 else 2
            if (st != style) { flush(); path = Path(); path.moveTo(sx(l.x[i]), sy(l.y[i])); style = st }
            path.lineTo(sx(l.x[i + 1]), sy(l.y[i + 1]))
        }
        flush()

        // no-sidewalk stretches
        val warn = stroke(WARN_RED, 10f).apply { alpha = 150 }
        for (st in stretches) {
            val p = Path(); var a = st.start; p.moveTo(sx(l.xAt(a)), sy(l.yAt(a)))
            while (a < st.end) { a = minOf(st.end, a + 10); p.lineTo(sx(l.xAt(a)), sy(l.yAt(a))) }
            c.drawPath(p, warn)
        }
        // turns, turnaround, end
        val tm = fill(0xCCFFFFFF.toInt())
        for (a in turnMarks) c.drawCircle(sx(l.xAt(a)), sy(l.yAt(a)), 3.5f * d, tm)
        turnaround?.let { a -> c.drawCircle(sx(l.xAt(a)), sy(l.yAt(a)), 8 * d, fill(AMBER)) }
        endAlong?.let { a -> c.drawCircle(sx(l.xAt(a)), sy(l.yAt(a)), 7 * d, fill(0xFFFFFFFF.toInt())) }
        c.restore()

        // you: heading is always up
        if (hasPos) {
            if (heading != null) {
                val tri = Path().apply { moveTo(cx, cy - 22 * d); lineTo(cx - 10 * d, cy - 4 * d); lineTo(cx + 10 * d, cy - 4 * d); close() }
                c.drawPath(tri, fill(PAVED))
            }
            c.drawCircle(cx, cy, 11 * d, fill(PAVED))
            c.drawCircle(cx, cy, 11 * d, stroke(0xFFFFFFFF.toInt(), 3f))
        }
        val cap = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = GymColors.FAINT; textSize = 11 * d }
        c.drawText(caption, 14 * d, h - 12 * d, cap)
    }

    companion object {
        const val MAP_BG = 0xFF16221E.toInt()
        const val GRID = 0xFF22342C.toInt()
        const val PAVED = 0xFF4EA1FF.toInt()
        const val TRAIL = 0xFFFF8C3C.toInt()
        const val DONE = 0xFF586070.toInt()
        const val AMBER = 0xFFFFC53D.toInt()
        const val WARN_RED = 0xFFFF5A5A.toInt()
    }
}

/** "Get to the start": a big arrow pointing at the start, relative to the way you're heading (north-up with an N when it isn't known). */
class NavArrowView(ctx: Context) : View(ctx) {
    private val d = resources.displayMetrics.density
    /** Degrees to turn the arrow (0 = straight up). */
    var angle: Double = 0.0
        set(v) { field = v; invalidate() }
    var northUp: Boolean = true
        set(v) { field = v; invalidate() }

    override fun onDraw(c: Canvas) {
        val cx = width / 2f; val cy = height / 2f
        val r = minOf(width, height) * 0.38f
        c.drawCircle(cx, cy, r * 1.15f, Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFF1E2430.toInt() })
        c.save(); c.rotate(angle.toFloat(), cx, cy)
        val p = Path().apply {
            moveTo(cx, cy - r); lineTo(cx + r * 0.55f, cy + r * 0.1f); lineTo(cx + r * 0.2f, cy + r * 0.1f)
            lineTo(cx + r * 0.2f, cy + r * 0.8f); lineTo(cx - r * 0.2f, cy + r * 0.8f); lineTo(cx - r * 0.2f, cy + r * 0.1f)
            lineTo(cx - r * 0.55f, cy + r * 0.1f); close()
        }
        c.drawPath(p, Paint(Paint.ANTI_ALIAS_FLAG).apply { color = GymColors.LINK })
        c.restore()
        if (northUp) c.drawText("N", cx, cy - r * 1.15f + 16 * d, Paint(Paint.ANTI_ALIAS_FLAG).apply { color = GymColors.DIM; textSize = 13 * d; textAlign = Paint.Align.CENTER })
    }
}
