package dev.subt.trainingwidget

import android.content.Context
import android.graphics.Canvas
import android.graphics.DashPathEffect
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.drawable.GradientDrawable
import android.util.TypedValue
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/** Chips that wrap onto the next line. */
class FlowRow(ctx: Context, private val gapPx: Int) : ViewGroup(ctx) {
    override fun onMeasure(wSpec: Int, hSpec: Int) {
        val w = MeasureSpec.getSize(wSpec)
        var x = 0; var y = 0; var rowH = 0
        for (i in 0 until childCount) {
            val c = getChildAt(i)
            c.measure(MeasureSpec.makeMeasureSpec(w, MeasureSpec.AT_MOST), MeasureSpec.UNSPECIFIED)
            if (x > 0 && x + c.measuredWidth > w) { x = 0; y += rowH + gapPx; rowH = 0 }
            x += c.measuredWidth + gapPx
            rowH = max(rowH, c.measuredHeight)
        }
        setMeasuredDimension(w, y + rowH)
    }

    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        val w = r - l
        var x = 0; var y = 0; var rowH = 0
        for (i in 0 until childCount) {
            val c = getChildAt(i)
            if (x > 0 && x + c.measuredWidth > w) { x = 0; y += rowH + gapPx; rowH = 0 }
            c.layout(x, y, x + c.measuredWidth, y + c.measuredHeight)
            x += c.measuredWidth + gapPx
            rowH = max(rowH, c.measuredHeight)
        }
    }

    companion object {
        /** An outlined tag ("shade 85% @7am") in [color]. */
        fun tag(ctx: Context, t: String, color: Int, onClick: (() -> Unit)? = null): TextView {
            val d = ctx.resources.displayMetrics.density
            return TextView(ctx).apply {
                text = t; setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f); setTextColor(color); maxLines = 1
                background = GradientDrawable().apply { cornerRadius = 14 * d; setStroke((1 * d).roundToInt().coerceAtLeast(1), color); setColor((color and 0x00FFFFFF) or 0x14000000) }
                setPadding((9 * d).roundToInt(), (4 * d).roundToInt(), (9 * d).roundToInt(), (4 * d).roundToInt())
                if (onClick != null) setOnClickListener { onClick() }
            }
        }
    }
}

/** Shade by start hour 06–18: a bar per hour (green ≥ 60 %, amber ≥ 35 %, red below; grey when the run would be mostly in the dark). */
class ShadeBarsView(ctx: Context, private val byHour: Map<Int, Double>, private val dark: Map<Int, Double>, private val selFrom: Int?, private val selTo: Int?) : View(ctx) {
    private val d = resources.displayMetrics.density
    override fun onMeasure(w: Int, h: Int) = setMeasuredDimension(getDefaultSize(0, w), (96 * d).roundToInt())

    init { Scrubber.attach(this, hold = true) { x, _ -> scrub(x) } }

    /** Hold and slide: the start hour under your finger and how shaded the run would be. */
    private fun scrub(x: Float): Scrubber.Info? {
        val hours = (6..18).toList()
        if (width <= 0) return null
        val gap = 4 * d; val bw = (width - gap * (hours.size - 1)) / hours.size
        val i = (x / (bw + gap)).toInt().coerceIn(0, hours.lastIndex)
        val h = hours[i]
        val v = byHour[h] ?: return Scrubber.Info(i * (bw + gap) + bw / 2, emptyList(), listOf(Scrubber.Line(String.format(java.util.Locale.US, "Start %02d:00", h)), Scrubber.Line("no data", GymColors.DIM)))
        val dk = (dark[h] ?: 0.0) > 0.5
        val col = if (dk) 0xFF3A4150.toInt() else RouteEngine.tone(v)
        val lines = mutableListOf(Scrubber.Line(String.format(java.util.Locale.US, "Start %02d:00", h)), Scrubber.Line("${(v * 100).roundToInt()}% shaded", if (dk) GymColors.DIM else col))
        if (dk) lines += Scrubber.Line("mostly in the dark", GymColors.DIM)
        return Scrubber.Info(i * (bw + gap) + bw / 2, emptyList(), lines)
    }

    override fun onDraw(c: Canvas) {
        val hours = (6..18).toList()
        val w = width.toFloat(); val gap = 4 * d
        val bw = (w - gap * (hours.size - 1)) / hours.size
        val top = 6 * d; val bot = 70 * d
        val lab = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = GymColors.FAINT; textSize = 10.5f * d; textAlign = Paint.Align.CENTER }
        for ((i, h) in hours.withIndex()) {
            val v = byHour[h] ?: continue
            val dk = (dark[h] ?: 0.0) > 0.5
            val x = i * (bw + gap)
            val hgt = (bot - top) * (0.15f + 0.85f * v.toFloat())
            val col = if (dk) 0xFF3A4150.toInt() else RouteEngine.tone(v)
            c.drawRoundRect(RectF(x, bot - hgt, x + bw, bot), 3 * d, 3 * d, Paint(Paint.ANTI_ALIAS_FLAG).apply { color = col })
            c.drawText(h.toString(), x + bw / 2, bot + 16 * d, lab)
        }
        if (selFrom != null && selTo != null) {
            val a = hours.indexOf(selFrom.coerceIn(6, 18)); val b = hours.indexOf(selTo.coerceIn(6, 18))
            if (a >= 0 && b >= 0) {
                val p = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = RouteColors.WATER; style = Paint.Style.STROKE; strokeWidth = 2 * d }
                c.drawRoundRect(RectF(a * (bw + gap) - 2 * d, top - 4 * d, b * (bw + gap) + bw + 2 * d, bot + 2 * d), 4 * d, 4 * d, p)
            }
        }
    }
}

/**
 * The route drawn from the map data itself (no map tiles): tree cover, water, roads, the suggested trail out to the turn point, the
 * way there (dashed), where you start, the join point, the turn point and the road crossings (signals marked).
 */
class RouteMapView(ctx: Context, private val o: RouteEngine.Output, private val p: RouteFinder.Pick) : View(ctx) {
    private val d = resources.displayMetrics.density
    override fun onMeasure(w: Int, h: Int) = setMeasuredDimension(getDefaultSize(0, w), (320 * d).roundToInt())

    private fun paint(col: Int, sw: Float = 0f, fill: Boolean = false) = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = col; strokeWidth = sw * d; style = if (fill) Paint.Style.FILL else Paint.Style.STROKE; strokeCap = Paint.Cap.ROUND; strokeJoin = Paint.Join.ROUND
    }

    // two fingers zoom and move; one finger moves while zoomed in, else the page scrolls; a double tap shows the whole route again
    private var zoom = 1f; private var tx = 0f; private var ty = 0f
    private var under: android.graphics.Bitmap? = null
    private var uz = 1f; private var ux = 0f; private var uy = 0f
    private var moving = false

    /** For tests and the buttons: zoom by [f] around ([fx], [fy]). */
    fun zoomBy(f: Float, fx: Float, fy: Float) {
        val z = (zoom * f).coerceIn(1f, 12f); val k = z / zoom
        zoom = z; tx = fx - (fx - tx) * k; ty = fy - (fy - ty) * k
        clamp(); invalidate()
    }
    private fun clamp() { tx = tx.coerceIn(width * (1 - zoom), 0f); ty = ty.coerceIn(height * (1 - zoom), 0f) }
    val zoomed: Boolean get() = zoom > 1.01f

    private val scaler = android.view.ScaleGestureDetector(ctx, object : android.view.ScaleGestureDetector.SimpleOnScaleGestureListener() {
        override fun onScale(g: android.view.ScaleGestureDetector): Boolean { zoomBy(g.scaleFactor, g.focusX, g.focusY); return true }
    })
    private val mover = android.view.GestureDetector(ctx, object : android.view.GestureDetector.SimpleOnGestureListener() {
        override fun onDown(e: android.view.MotionEvent) = true
        override fun onScroll(e1: android.view.MotionEvent?, e2: android.view.MotionEvent, dx: Float, dy: Float): Boolean { tx -= dx; ty -= dy; clamp(); invalidate(); return true }
        override fun onDoubleTap(e: android.view.MotionEvent): Boolean { if (zoomed) { zoom = 1f; tx = 0f; ty = 0f; invalidate() } else zoomBy(3f, e.x, e.y); return true }
    })

    @android.annotation.SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(e: android.view.MotionEvent): Boolean {
        if (e.pointerCount > 1 || zoomed) parent?.requestDisallowInterceptTouchEvent(true)
        scaler.onTouchEvent(e); mover.onTouchEvent(e)
        moving = e.actionMasked != android.view.MotionEvent.ACTION_UP && e.actionMasked != android.view.MotionEvent.ACTION_CANCEL
        if (!moving) invalidate()   // drawn sharp again when the fingers are off
        return true
    }

    override fun onDraw(c: Canvas) {
        val w = width.toFloat(); val h = height.toFloat()
        // the streets are drawn once and moved as a picture while your fingers are on the map
        var u = under
        if (u == null || u.width != width || u.height != height || (!moving && (uz != zoom || ux != tx || uy != ty))) {
            if (u == null || u.width != width || u.height != height) u = android.graphics.Bitmap.createBitmap(max(1, width), max(1, height), android.graphics.Bitmap.Config.ARGB_8888)
            else u.eraseColor(0)
            draw(Canvas(u), w, h, streets = true)
            under = u; uz = zoom; ux = tx; uy = ty
        }
        c.save()
        c.clipPath(Path().apply { addRoundRect(RectF(0f, 0f, w, h), 14 * d, 14 * d, Path.Direction.CW) })
        c.drawColor(RouteColors.MAP_BG)
        val k = zoom / uz
        c.drawBitmap(u, null, RectF(tx - ux * k, ty - uy * k, tx - ux * k + w * k, ty - uy * k + h * k), Paint(Paint.FILTER_BITMAP_FLAG))
        draw(c, w, h, streets = false)
        c.restore()
    }

    private fun draw(c: Canvas, w: Float, h: Float, streets: Boolean) {
        val pts = p.trail + p.access.path.takeIf { p.access.mode != RouteFinder.Mode.DRIVE }.orEmpty() + p.join
        val b = RGeo.BBox.of(pts.map { it.lat to it.lon })!!.pad(120.0)
        val proj = RGeo.Proj(b.centerLat, b.centerLon)
        val bx0 = proj.x(b.w); val bx1 = proj.x(b.e); val by0 = proj.y(b.s); val by1 = proj.y(b.n)
        val pad = 24 * d; val topPad = 24 * d
        val s = zoom * min((w - 2 * pad) / (bx1 - bx0), (h - pad - topPad) / (by1 - by0)).toFloat()
        val ox = tx + zoom * w / 2 - ((bx0 + bx1) / 2).toFloat() * s
        val oy = ty + zoom * (topPad + (h - topPad - pad) / 2) + ((by0 + by1) / 2).toFloat() * s
        fun X(lon: Double) = ox + proj.x(lon).toFloat() * s
        fun Y(lat: Double) = oy - proj.y(lat).toFloat() * s
        fun inView(la: Double, lo: Double) = b.pad(300.0).contains(la, lo)
        fun line(lat: DoubleArray, lon: DoubleArray): Path? {
            if (lat.indices.none { inView(lat[it], lon[it]) }) return null
            val path = Path(); path.moveTo(X(lon[0]), Y(lat[0]))
            for (i in 1 until lat.size) path.lineTo(X(lon[i]), Y(lat[i]))
            return path
        }
        if (streets) {
        // green and water areas
        for (a in o.data.areas) {
            val k = Osm.kind(a)
            val col = when (k) { Osm.Kind.WOOD -> RouteColors.TREE; Osm.Kind.PARK -> 0xFF1F3A2A.toInt(); Osm.Kind.WATER -> 0xFF1E3A55.toInt(); else -> continue }
            for ((la, lo) in a.rings) line(la, lo)?.let { pth -> pth.close(); c.drawPath(pth, paint(col, fill = true)) }
        }
        // buildings and trees are in the stay's projection: back through lat / lon
        val sp = RGeo.Proj(o.input.stay.lat, o.input.stay.lon)
        for (bd in o.model.buildings) {
            val la = DoubleArray(bd.ys.size) { sp.lat(bd.ys[it]) }; val lo = DoubleArray(bd.xs.size) { sp.lon(bd.xs[it]) }
            line(la, lo)?.let { q -> q.close(); c.drawPath(q, paint(0xFF353A45.toInt(), fill = true)) }
        }
        val treeP = paint(RouteColors.TREE, fill = true)
        for ((tx, ty) in o.model.trees) {
            val la = sp.lat(ty); val lo = sp.lon(tx)
            if (inView(la, lo)) c.drawCircle(X(lo), Y(la), max(2.5f * d, 4f * s), treeP)
        }
        for (r in o.model.rows) {
            val la0 = sp.lat(r[1]); val lo0 = sp.lon(r[0]); val la1 = sp.lat(r[3]); val lo1 = sp.lon(r[2])
            if (inView(la0, lo0)) c.drawLine(X(lo0), Y(la0), X(lo1), Y(la1), paint(RouteColors.TREE, max(3f, 8f * s / d)))
        }
        // roads and water lines
        for (wy in o.data.ways) {
            val col: Int; val sw: Float
            when {
                wy.tags["waterway"] != null -> { col = 0xFF3A8FD9.toInt(); sw = if (wy.tags["waterway"] == "river") 4f else 2.5f }
                Osm.isRoad(wy) -> { col = RouteColors.ROAD; sw = 1.5f + 3.5f * Osm.traffic(wy.hw).toFloat() }
                Osm.isTrail(wy) -> { col = 0xFF2F5A44.toInt(); sw = 1.5f }
                else -> continue
            }
            line(wy.lat, wy.lon)?.let { c.drawPath(it, paint(col, sw)) }
        }
        // areas to avoid
        for (a in o.avoid.areas) {
            val z = Path(); a.corners.forEachIndexed { i, q -> if (i == 0) z.moveTo(X(q.lon), Y(q.lat)) else z.lineTo(X(q.lon), Y(q.lat)) }; z.close()
            c.drawPath(z, paint(0x40FF6B6B, fill = true)); c.drawPath(z, paint(GymColors.BAD, 1.8f).apply { pathEffect = DashPathEffect(floatArrayOf(6 * d, 4 * d), 0f) })
            val q = a.corners.maxBy { it.lat }
            c.drawText("Avoid: ${a.name}", X(a.corners.minOf { it.lon }).coerceIn(8 * d, w - 110 * d), Y(q.lat).coerceAtLeast(6 * d) + 15 * d, Paint(Paint.ANTI_ALIAS_FLAG).apply { textSize = 11.5f * d; color = GymColors.BAD })
        }
        return
        }
        // the way there (dashed), the trail (green)
        if (p.access.path.size >= 2) {
            val ap = Path(); ap.moveTo(X(p.access.path[0].lon), Y(p.access.path[0].lat))
            for (q in p.access.path.drop(1)) ap.lineTo(X(q.lon), Y(q.lat))
            c.drawPath(ap, paint(if (p.access.mode == RouteFinder.Mode.DRIVE) GymColors.DIM else RouteColors.WATER, 3f).apply { pathEffect = DashPathEffect(floatArrayOf(8 * d, 6 * d), 0f) })
        }
        val tp = Path(); tp.moveTo(X(p.trail[0].lon), Y(p.trail[0].lat))
        for (q in p.trail.drop(1)) tp.lineTo(X(q.lon), Y(q.lat))
        c.drawPath(tp, paint(RouteColors.TRAIL, 4.5f))
        // crossings
        val lab = Paint(Paint.ANTI_ALIAS_FLAG).apply { textSize = 11 * d; color = GymColors.BAD }
        for (cr in p.crossings) {
            val x = X(cr.at.lon); val y = Y(cr.at.lat)
            c.drawRect(x - 6 * d, y - 6 * d, x + 6 * d, y + 6 * d, paint(GymColors.BAD, 2f))
            if (cr.signal) c.drawText("signal", x + 9 * d, y - 6 * d, lab)
        }
        // stay, join, turn
        val txt = Paint(Paint.ANTI_ALIAS_FLAG).apply { textSize = 12 * d; color = GymColors.TEXT }
        c.drawCircle(X(o.input.stay.lon), Y(o.input.stay.lat), 6 * d, paint(GymColors.TEXT, fill = true))
        c.drawCircle(X(p.join.lon), Y(p.join.lat), 9 * d, paint(0xFFF2F4F8.toInt(), fill = true))
        c.drawText(if (p.access.mode == RouteFinder.Mode.DOOR) "Start" else "Join", X(p.join.lon) + 12 * d, Y(p.join.lat) + 4 * d, txt)
        c.drawCircle(X(p.turn.lon), Y(p.turn.lat), 9 * d, paint(RouteColors.TURN, fill = true))
        val turnLab = if (p.kind == RouteFinder.Kind.LOOP) "Loop" else "Turn at " + RGeo.miKm(p.outM)
        c.drawText(turnLab, (X(p.turn.lon) + 12 * d).coerceAtMost(w - txt.measureText(turnLab) - 6 * d), Y(p.turn.lat) + 22 * d,
            Paint(txt).apply { color = RouteColors.TURN })
    }
}

/**
 * The small map on the travel Focus home's Where card: the top pick's trail (green), the way there (dashed), the join and the turn point,
 * from the geometry kept with the summary. Without it (a summary from before), a plain map tile with a pin.
 */
class MiniRouteView(ctx: Context, private val b: RouteStore.Brief) : View(ctx) {
    private val d = resources.displayMetrics.density
    private val bg = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = RouteColors.MAP_BG }
    private val tree = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = RouteColors.TREE }
    private val trailP = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = RouteColors.TRAIL; style = Paint.Style.STROKE; strokeWidth = 3.5f * d; strokeCap = Paint.Cap.ROUND; strokeJoin = Paint.Join.ROUND }
    private val wayP = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = RouteColors.WATER; style = Paint.Style.STROKE; strokeWidth = 2.5f * d; strokeCap = Paint.Cap.ROUND
        pathEffect = DashPathEffect(floatArrayOf(6 * d, 5 * d), 0f)
    }
    private val joinP = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFFF2F4F8.toInt() }
    private val turnP = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = RouteColors.TURN }
    private val pin = Paint(Paint.ANTI_ALIAS_FLAG).apply { textAlign = Paint.Align.CENTER; textSize = 22 * d }
    private val trail = Path(); private val way = Path()
    private var blobs = emptyList<Pair<Float, Float>>()
    private var join: Pair<Float, Float>? = null; private var turn: Pair<Float, Float>? = null
    private val rect = RectF()

    init { contentDescription = "Map of ${b.name}" }

    override fun onSizeChanged(w: Int, h: Int, ow: Int, oh: Int) {
        trail.reset(); way.reset(); join = null; turn = null; blobs = emptyList()
        if (b.trail.size < 2 || w == 0 || h == 0) return
        val all = b.trail + b.way
        val box = RGeo.BBox.of(all) ?: return
        val proj = RGeo.Proj(box.centerLat, box.centerLon)
        val x0 = proj.x(box.w); val x1 = proj.x(box.e); val y0 = proj.y(box.s); val y1 = proj.y(box.n)
        val pad = 14 * d
        val s = min((w - 2 * pad) / max(x1 - x0, 1.0), (h - 2 * pad) / max(y1 - y0, 1.0)).toFloat()
        val ox = w / 2f - ((x0 + x1) / 2).toFloat() * s
        val oy = h / 2f + ((y0 + y1) / 2).toFloat() * s
        fun pt(p: Pair<Double, Double>) = (ox + proj.x(p.second).toFloat() * s) to (oy - proj.y(p.first).toFloat() * s)
        val tp = b.trail.map { pt(it) }
        trail.moveTo(tp[0].first, tp[0].second); tp.drop(1).forEach { trail.lineTo(it.first, it.second) }
        if (b.way.size >= 2) { val wp = b.way.map { pt(it) }; way.moveTo(wp[0].first, wp[0].second); wp.drop(1).forEach { way.lineTo(it.first, it.second) } }
        blobs = listOf(0.2, 0.5, 0.8).map { tp[(it * (tp.size - 1)).toInt()] }
        join = tp.first()
        if (b.kindWord != "loop") turn = tp.last()
    }

    override fun onDraw(c: Canvas) {
        val w = width.toFloat(); val h = height.toFloat()
        rect.set(0f, 0f, w, h)
        c.drawRoundRect(rect, 12 * d, 12 * d, bg)
        if (join == null) { c.drawText("📍", w / 2, h / 2 + 8 * d, pin); return }
        c.save(); c.clipRect(rect)
        for ((x, y) in blobs) c.drawCircle(x + 6 * d, y - 4 * d, min(w, h) * 0.2f, tree)
        c.drawPath(way, wayP)
        c.drawPath(trail, trailP)
        join?.let { c.drawCircle(it.first, it.second, 5.5f * d, joinP) }
        turn?.let { c.drawCircle(it.first, it.second, 5.5f * d, turnP) }
        c.restore()
    }
}
