package dev.subt.trainingwidget

import android.content.Context
import android.graphics.Canvas
import android.graphics.DashPathEffect
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.view.GestureDetector
import android.view.MotionEvent
import android.view.ScaleGestureDetector
import android.view.View
import kotlin.math.hypot
import kotlin.math.min

/**
 * The start of a hike with the streets, paths and stairs round it. A tap picks a spot ([onPick]). On the page a finger that moves scrolls the
 * page; [big] (full screen) moves the map with one finger and zooms with two.
 */
class HikeMapView(ctx: Context, private val g: HikeGround, private val big: Boolean) : View(ctx) {
    private val d = resources.displayMetrics.density
    private val proj = RGeo.Proj(g.at.lat, g.at.lon)
    /** The way shown from the start, and where the finger is on it. */
    var way: List<LL>? = null
        set(v) { field = v; if (!moved) fit(); invalidate() }
    var cursor: LL? = null
        set(v) { field = v; invalidate() }
    var onPick: ((LL) -> Unit)? = null

    private class Line(val w: Osm.Way, val x: FloatArray, val y: FloatArray, val len: Double)
    private val lines = g.ways.map { w -> Line(w, FloatArray(w.lon.size) { proj.x(w.lon[it]).toFloat() }, FloatArray(w.lat.size) { -proj.y(w.lat[it]).toFloat() }, (1 until w.lat.size).sumOf { RGeo.dist(w.lat[it - 1], w.lon[it - 1], w.lat[it], w.lon[it]) }) }
    private val areas = g.data.areas.filter { Osm.kind(it).let { k -> k == Osm.Kind.WOOD || k == Osm.Kind.PARK || k == Osm.Kind.WATER } }.flatMap { a ->
        a.rings.map { (la, lo) -> (Osm.kind(a) == Osm.Kind.WATER) to Path().apply { la.indices.forEach { i -> val x = proj.x(lo[i]).toFloat(); val y = -proj.y(la[i]).toFloat(); if (i == 0) moveTo(x, y) else lineTo(x, y) }; close() } }
    }
    private var s = 1f; private var ox = 0f; private var oy = 0f
    private var moved = false

    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private fun stroke(c: Int, w: Float, dash: Boolean = false) = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = c; style = Paint.Style.STROKE; strokeWidth = w * d; strokeJoin = Paint.Join.ROUND; strokeCap = if (dash) Paint.Cap.BUTT else Paint.Cap.ROUND
        if (dash) pathEffect = DashPathEffect(floatArrayOf(3 * d, 2.5f * d), 0f)
    }
    private val road = stroke(RouteColors.ROAD, 1.6f); private val mainRoad = stroke(RouteColors.ROAD, 4f); private val trail = stroke(RouteColors.TRAIL, 2.2f)
    private val steps = stroke(STAIRS, 5f, true); private val wayP = stroke(0xFFF2F4F8.toInt(), 3.2f)
    private val name = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFFC3CAD8.toInt(); textSize = 10.5f * d; textAlign = Paint.Align.CENTER; setShadowLayer(3 * d, 0f, 0f, 0xFF0B0E13.toInt()) }
    private val tag = Paint(Paint.ANTI_ALIAS_FLAG).apply { textSize = 12 * d; isFakeBoldText = true; textAlign = Paint.Align.CENTER }

    init { contentDescription = "Map of the start" + if (g.stairs > 0) ", ${g.stairs} stairs" else "" }

    override fun onSizeChanged(w: Int, h: Int, ow: Int, oh: Int) { if (!moved) fit() }

    /** The start with what is within a short walk of it, and the whole way when there is one. */
    private fun fit() {
        if (width == 0 || height == 0) return
        val xs = way.orEmpty().map { proj.x(it.lon) } + listOf(-NEAR_M, NEAR_M); val ys = way.orEmpty().map { -proj.y(it.lat) } + listOf(-NEAR_M, NEAR_M)
        val pad = 18 * d
        s = min((width - 2 * pad) / (xs.max() - xs.min()), (height - 2 * pad) / (ys.max() - ys.min())).toFloat()
        ox = width / 2f - ((xs.max() + xs.min()) / 2).toFloat() * s; oy = height / 2f - ((ys.max() + ys.min()) / 2).toFloat() * s
    }

    private fun sx(p: LL) = ox + proj.x(p.lon).toFloat() * s
    private fun sy(p: LL) = oy - proj.y(p.lat).toFloat() * s

    override fun onDraw(c: Canvas) {
        val r = RectF(0f, 0f, width.toFloat(), height.toFloat())
        val clip = Path().apply { val q = if (big) 0f else 10 * d; addRoundRect(r, q, q, Path.Direction.CW) }
        c.save(); c.clipPath(clip); c.drawColor(RouteColors.MAP_BG)
        c.save(); c.translate(ox, oy); c.scale(s, s)
        for ((water, p) in areas) { fill.color = if (water) 0xFF1C3B4A.toInt() else 0xFF1E3527.toInt(); c.drawPath(p, fill) }
        c.restore()
        fun path(l: Line) = Path().apply { l.x.indices.forEach { i -> val x = ox + l.x[i] * s; val y = oy + l.y[i] * s; if (i == 0) moveTo(x, y) else lineTo(x, y) } }
        val stairs = lines.filter { it.w.hw == "steps" }
        for (l in lines) if (l.w.hw != "steps") c.drawPath(path(l), if (Osm.isTrail(l.w)) trail else if (l.w.hw in MAIN) mainRoad else road)
        way?.takeIf { it.size > 1 }?.let { w -> c.drawPath(Path().apply { w.forEachIndexed { i, p -> if (i == 0) moveTo(sx(p), sy(p)) else lineTo(sx(p), sy(p)) } }, wayP) }
        for (l in stairs) c.drawPath(path(l), steps)
        // the longest names that fit, never over each other or the start
        val used = arrayListOf(RectF(sx(g.at) - 36 * d, sy(g.at) - 34 * d, sx(g.at) + 36 * d, sy(g.at) + 34 * d))
        var left = if (big) 24 else 7
        for (l in lines.filter { it.w.name != null }.sortedByDescending { it.len }.distinctBy { it.w.name }) {
            if (left == 0) break
            val t = l.w.name!!; val hw = name.measureText(t) / 2 + 4 * d
            val i = l.x.indices.sortedBy { kotlin.math.abs(it - l.x.size / 2) }.firstOrNull { k ->
                val x = ox + l.x[k] * s; val y = oy + l.y[k] * s
                val b = RectF(x - hw, y - 12 * d, x + hw, y + 5 * d)
                b.left > 0 && b.right < width && b.top > 0 && b.bottom < height && used.none { RectF.intersects(it, b) }
            } ?: continue
            val x = ox + l.x[i] * s; val y = oy + l.y[i] * s
            used += RectF(x - hw, y - 12 * d, x + hw, y + 5 * d); c.drawText(t, x, y, name); left--
        }
        val x = sx(g.at); val y = sy(g.at)
        fill.color = 0xFFF2F4F8.toInt(); c.drawCircle(x, y, 6.5f * d, fill)
        // on the side the way doesn't leave by
        val top = if (way?.let { w -> w[minOf(3, w.lastIndex)].lat > g.at.lat } == true) y + 11 * d else y - 31 * d
        c.drawRoundRect(RectF(x - 24 * d, top, x + 24 * d, top + 20 * d), 6 * d, 6 * d, fill)
        tag.color = 0xFF0B0E13.toInt(); c.drawText("Start", x, top + 14 * d, tag)
        cursor?.let { p -> fill.color = 0xFF0B0E13.toInt(); c.drawCircle(sx(p), sy(p), 8 * d, fill); fill.color = RouteColors.LINK; c.drawCircle(sx(p), sy(p), 6 * d, fill) }
        c.restore()
    }

    private fun pick(x: Float, y: Float) { onPick?.invoke(LL(proj.lat((-(y - oy) / s).toDouble()), proj.lon(((x - ox) / s).toDouble()))) }

    private val taps = GestureDetector(ctx, object : GestureDetector.SimpleOnGestureListener() {
        override fun onDown(e: MotionEvent) = true
        override fun onSingleTapUp(e: MotionEvent): Boolean { pick(e.x, e.y); return true }
        override fun onScroll(a: MotionEvent?, b: MotionEvent, dx: Float, dy: Float): Boolean {
            if (!big) return false
            moved = true; ox -= dx; oy -= dy; invalidate(); return true
        }
    })
    private val zoom = ScaleGestureDetector(ctx, object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
        override fun onScale(z: ScaleGestureDetector): Boolean {
            val f = (s * z.scaleFactor).coerceIn(0.02f * d, 6f * d) / s
            moved = true; ox = z.focusX - (z.focusX - ox) * f; oy = z.focusY - (z.focusY - oy) * f; s *= f; invalidate(); return true
        }
    })

    @android.annotation.SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(e: MotionEvent): Boolean {
        if (big) zoom.onTouchEvent(e)
        taps.onTouchEvent(e)
        return true
    }

    companion object {
        const val STAIRS = 0xFFFFB454.toInt()
        /** Shown round the start in every direction. */
        private const val NEAR_M = 420.0
        private val MAIN = setOf("primary", "secondary", "tertiary", "trunk", "primary_link", "secondary_link", "tertiary_link", "trunk_link")
    }
}
