package dev.subt.trainingwidget

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Camera
import android.graphics.Canvas
import android.graphics.DashPathEffect
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Typeface
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sqrt

/** Everything the route map and its profile show, worked out by [RouteMapActivity]. */
class RouteMapModel(
    val title: String,
    val pts: List<RPoint>,
    val grades: DoubleArray,
    /** Turns, crossings, water, WCs, peaks (sorted by distance). */
    val along: List<Along>,
    val data: Osm.Data?,
    /** Sun or shade at each point at the time you'd get there; null until worked out. */
    val sun: Array<RouteProfile.Sun?>?,
) {
    val total: Double get() = pts.lastOrNull()?.d ?: 0.0
    fun indexAt(d: Double): Int {
        var lo = 0; var hi = pts.lastIndex
        while (lo < hi) { val m = (lo + hi) / 2; if (pts[m].d < d) lo = m + 1 else hi = m }
        return lo
    }
}

/** The map layers you can switch (Layers ▤). */
enum class MapLayer(val label: String, val default: Boolean) {
    RELIEF("Relief colours", true), CONTOURS("Contours", true), SURFACE("Surface", true), SHADE("Shade", true),
    SIDEWALKS("Sidewalks", true), LIGHTS("Lights", false), WATER("Water/WC", true), CROSSINGS("Crossings", false),
    NAMES("Names", true), POPULAR("Popular runs", false),
}

/**
 * The route map: altitude relief (hillshade, height colours, contours from AWS terrain tiles) under the OSM streets, paths and water;
 * the route coloured by surface (paved solid blue, trail dashed orange, unknown grey), road-safety flags on street stretches, ▲ on steep
 * bits, and the layers. Drag to move, pinch to zoom and turn, tap the route to scrub there, tap the label for turnaround / bail-out / note.
 * World units are web-map pixels at zoom [z] from ([ox], [oy]); the relief bitmap sits at the world origin.
 */
class ReliefMapView(ctx: Context) : View(ctx) {
    private val d = resources.displayMetrics.density
    var model: RouteMapModel? = null
        set(v) { field = v; buildPaths(); if (!fitted) post { fit() }; invalidate() }
    var z = 14; var ox = 0.0; var oy = 0.0
    var relief: Bitmap? = null
        set(v) { field = v; invalidate() }
    /** Where the relief picture lies: its own zoom and top-left pixel there. */
    private var rz = 14; private var rx = 0.0; private var ry = 0.0
    fun setRelief(b: Bitmap, g: ElevGrid) { rz = g.z; rx = g.x0.toDouble(); ry = g.y0.toDouble(); relief = b }
    /** Numbered photo pins on the route. */
    var pins: List<LL> = emptyList()
        set(v) { field = v; invalidate() }
    var onPinTap: ((Int) -> Unit)? = null
    /** The view moved or was fitted (called often; the caller waits until it rests). */
    var onMoved: (() -> Unit)? = null
    var layers: Set<MapLayer> = MapLayer.entries.filter { it.default }.toSet()
        set(v) { field = v; invalidate() }
    var tilt = false
        set(v) { field = v; updateTilt(); invalidate(); onMoved?.invoke() }
    var cursor: Int? = null
        set(v) { field = v; invalidate() }
    var stretch: Pair<Int, Int>? = null
        set(v) { field = v; invalidate() }
    /** The label in the top-left corner (stays after you lift your finger). */
    var label: List<Pair<String, Int>> = emptyList()
        set(v) { field = v; invalidate() }
    var turnM: Double? = null
        set(v) { field = v; invalidate() }
    var marks: List<Along> = emptyList()
        set(v) { field = v; invalidate() }
    var fix: LL? = null
        set(v) { field = v; invalidate() }
    /** Fills its parent (the full-screen map) instead of the fixed height on the page. */
    var fillParent = false
        set(v) { field = v; requestLayout() }
    /** Stretches many people run, coloured by how many (layer Popular runs). */
    var popular: List<RouteFinder.Segment> = emptyList()
        set(v) { field = v; popRange = (v.minOfOrNull { it.athletes } ?: 0) to (v.maxOfOrNull { it.athletes } ?: 0); invalidate() }
    private var popRange = 0 to 0
    var onPopularTap: ((RouteFinder.Segment) -> Unit)? = null
    var onNameTap: ((RouteNames.Line) -> Unit)? = null
    private var names = emptyList<RouteNames.Line>()
    /** The names' lines in world units, in the order of [names]. */
    private var nameXY = emptyList<FloatArray>()
    var onLabelTap: (() -> Unit)? = null
    var onRouteTap: ((Int) -> Unit)? = null
    var onBearing: ((Float) -> Unit)? = null

    private val m = Matrix()
    private val full = Matrix()
    private val inv = Matrix()
    private var fitted = false
    private var labelRect: RectF? = null

    init { contentDescription = "Route map" }

    override fun onMeasure(w: Int, h: Int) = setMeasuredDimension(getDefaultSize(0, w), if (fillParent) getDefaultSize(0, h) else (400 * d).roundToInt())

    // ---------------------------------------------------------------- world ↔ screen

    /** The part of the world on the screen (north-up box round it; more than that while tilted), or null before the first layout. */
    fun visible(): RGeo.BBox? {
        if (width == 0 || !fitted) return null
        val back = Matrix(); if (!m.invert(back)) return null
        val far = if (tilt) height * 0.6f else 0f; val side = if (tilt) width * 0.4f else 0f
        val c = floatArrayOf(-side, -far, width + side, -far, width + side, height.toFloat(), -side, height.toFloat())
        back.mapPoints(c)
        val xs = listOf(c[0], c[2], c[4], c[6]); val ys = listOf(c[1], c[3], c[5], c[7])
        return RGeo.BBox(Terrain.latOf(ys.max() + oy, z), Terrain.lonOf(xs.min() + ox, z), Terrain.latOf(ys.min() + oy, z), Terrain.lonOf(xs.max() + ox, z))
    }

    fun wx(lon: Double) = (Terrain.px(lon, z) - ox).toFloat()
    fun wy(lat: Double) = (Terrain.py(lat, z) - oy).toFloat()

    private val tiltM = Matrix()
    private val tiltInv = Matrix()

    private fun updateTilt() {
        tiltM.reset()
        if (tilt && width > 0) {
            val cam = Camera()
            cam.save(); cam.setLocation(0f, 0f, -14f); cam.rotateX(42f); cam.getMatrix(tiltM); cam.restore()
            tiltM.preTranslate(-width / 2f, -height * 0.55f); tiltM.postTranslate(width / 2f, height * 0.55f)
        }
        tiltM.invert(tiltInv)
    }

    private fun updateFull() {
        full.set(m)
        full.postConcat(tiltM)
        full.invert(inv)
    }

    private val tmpPt = FloatArray(2)
    private fun toScreen(x: Float, y: Float): Pair<Float, Float> { tmpPt[0] = x; tmpPt[1] = y; full.mapPoints(tmpPt); return tmpPt[0] to tmpPt[1] }

    /** Screen point → the same point before the tilt (where pans and pinches act). */
    private fun untilt(x: Float, y: Float): Pair<Float, Float> {
        tmpPt[0] = x; tmpPt[1] = y; tiltInv.mapPoints(tmpPt)
        return tmpPt[0] to tmpPt[1]
    }

    private fun scale(): Float { val v = FloatArray(9); m.getValues(v); return sqrt(abs(v[0] * v[4] - v[1] * v[3])).coerceAtLeast(1e-4f) }

    fun bearing(): Float { val v = FloatArray(9); m.getValues(v); return Math.toDegrees(atan2(v[3].toDouble(), v[0].toDouble())).toFloat() }

    /** Fit the whole route (or the relief) in the view, north up. */
    fun fit() {
        val mo = model ?: return
        if (width == 0 || mo.pts.isEmpty()) return
        var x0 = Float.MAX_VALUE; var x1 = -Float.MAX_VALUE; var y0 = Float.MAX_VALUE; var y1 = -Float.MAX_VALUE
        for (p in mo.pts) { val x = wx(p.lon); val y = wy(p.lat); x0 = min(x0, x); x1 = max(x1, x); y0 = min(y0, y); y1 = max(y1, y) }
        val pad = 40 * d; val topPad = 120 * d
        val s = min((width - 2 * pad) / max(1f, x1 - x0), (height - pad - topPad) / max(1f, y1 - y0))
        m.reset(); m.postTranslate(-(x0 + x1) / 2, -(y0 + y1) / 2); m.postScale(s, s)
        m.postTranslate(width / 2f, topPad + (height - topPad - pad) / 2f)
        fitted = true; atFit = true
        onBearing?.invoke(0f); invalidate(); onMoved?.invoke()
    }

    fun northUp() {
        val b = bearing()
        m.postRotate(-b, width / 2f, height / 2f)
        onBearing?.invoke(0f); invalidate()
    }

    /** Keeps the scale and turn, moves point [i] to the middle (flyover, locate-me). */
    fun centerOn(lat: Double, lon: Double) {
        atFit = false
        val pt = floatArrayOf(wx(lon), wy(lat)); m.mapPoints(pt)
        m.postTranslate(width / 2f - pt[0], height * (if (tilt) 0.62f else 0.55f) - pt[1])
        invalidate(); onMoved?.invoke()
    }

    /** Still showing the whole route: a new size fits it again; otherwise the middle of the map stays the middle. */
    private var atFit = false
    override fun onSizeChanged(w: Int, h: Int, ow: Int, oh: Int) {
        updateTilt()
        if (!fitted || ow == 0 || atFit) fit() else { m.postTranslate((w - ow) / 2f, (h - oh) / 2f); invalidate(); onMoved?.invoke() }
    }

    // ---------------------------------------------------------------- paths (world units)

    private class Seg(val surface: Surface, val path: Path)
    /** Metres run to the path before it begins (and back after it); null when the route starts on it. */
    var thereM: Double? = null
        set(v) { field = v; invalidate() }
    /** Areas to avoid from the trip note, in red. */
    var avoid: List<SafeAreas.Area> = emptyList()
        set(v) { field = v; invalidate() }
    private var segs = emptyList<Seg>()
    private val roadP = Path(); private val pathP = Path(); private val waterL = Path(); private val waterA = Path(); private val greenA = Path(); private val litP = Path()
    private val bldA = Path()
    private val lamps = ArrayList<Pair<Float, Float>>()

    private var namesOf: Osm.Data? = null

    private fun buildPaths() {
        roadP.reset(); pathP.reset(); waterL.reset(); waterA.reset(); greenA.reset(); litP.reset(); bldA.reset(); lamps.clear()
        val mo = model ?: run { segs = emptyList(); return }
        val out = ArrayList<Seg>()
        var cur: Path? = null; var cs: Surface? = null
        for ((k, p) in mo.pts.withIndex()) {
            val x = wx(p.lon); val y = wy(p.lat)
            if (cur == null || p.surface != cs) {
                val prev = if (k > 0) mo.pts[k - 1] else null
                cur = Path(); cs = p.surface; out += Seg(p.surface, cur)
                if (prev != null) cur.moveTo(wx(prev.lon), wy(prev.lat)) else cur.moveTo(x, y)
                if (prev != null) cur.lineTo(x, y)
            } else cur.lineTo(x, y)
        }
        segs = out
        val data = mo.data ?: run { names = emptyList(); nameXY = emptyList(); namesOf = null; return }
        if (namesOf !== data) { names = RouteNames.lines(data); namesOf = data }
        nameXY = names.map { n -> FloatArray(n.lat.size * 2) { i -> if (i % 2 == 0) wx(n.lon[i / 2]) else wy(n.lat[i / 2]) } }
        fun add(path: Path, la: DoubleArray, lo: DoubleArray, close: Boolean) {
            if (la.isEmpty()) return
            path.moveTo(wx(lo[0]), wy(la[0])); for (i in 1 until la.size) path.lineTo(wx(lo[i]), wy(la[i])); if (close) path.close()
        }
        for (a in data.areas) when (Osm.kind(a)) {
            Osm.Kind.WATER -> a.rings.forEach { (la, lo) -> add(waterA, la, lo, true) }
            Osm.Kind.WOOD, Osm.Kind.PARK -> a.rings.forEach { (la, lo) -> add(greenA, la, lo, true) }
            Osm.Kind.BUILDING -> a.rings.forEach { (la, lo) -> add(bldA, la, lo, true) }
            else -> {}
        }
        for (w in data.ways) {
            when {
                w.tags["waterway"] != null -> add(waterL, w.lat, w.lon, false)
                RouteTags.isRoad(w.tags) -> add(roadP, w.lat, w.lon, false)
                w.hw != null -> add(pathP, w.lat, w.lon, false)
            }
            if (w.hw != null && Osm.lit(w.tags) == true) add(litP, w.lat, w.lon, false)
        }
        for (n in data.nodes) if (n.tags["highway"] == "street_lamp") lamps += wx(n.lon) to wy(n.lat)
    }

    // ---------------------------------------------------------------- drawing

    private fun stroke(col: Int, wDp: Float, s: Float) = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = col; style = Paint.Style.STROKE; strokeWidth = wDp * d / s; strokeCap = Paint.Cap.ROUND; strokeJoin = Paint.Join.ROUND
    }
    private fun fill(col: Int) = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = col; style = Paint.Style.FILL }
    private val txt = Paint(Paint.ANTI_ALIAS_FLAG).apply { textSize = 11.5f * resources.displayMetrics.density; typeface = Typeface.create("sans-serif-medium", Typeface.BOLD) }

    override fun onDraw(c: Canvas) {
        val w = width.toFloat(); val h = height.toFloat()
        c.drawColor(RouteColors.MAP_BG)
        val mo = model ?: return
        updateFull()
        val s = scale()
        c.save()
        c.concat(full)
        relief?.let { b ->
            val k = Math.pow(2.0, (z - rz).toDouble())
            val l = (rx * k - ox).toFloat(); val t = (ry * k - oy).toFloat()
            c.drawBitmap(b, null, RectF(l, t, l + (b.width * k).toFloat(), t + (b.height * k).toFloat()), Paint(Paint.FILTER_BITMAP_FLAG))
        }
        val reliefOn = relief != null
        c.drawPath(greenA, fill(if (reliefOn) 0x2A3DD68C else 0xFF1F3A2A.toInt()))
        c.drawPath(waterA, fill(0xCC2E6FA8.toInt()))
        c.drawPath(bldA, fill(if (reliefOn) 0x553A3F4A else 0xFF353A45.toInt()))
        c.drawPath(waterL, stroke(0xFF3A8FD9.toInt(), 2f, s))
        c.drawPath(roadP, stroke(0xFF3A3F4A.toInt(), 3.6f, s))
        c.drawPath(roadP, stroke(0xFFE6E8EE.toInt(), 2.2f, s))
        c.drawPath(pathP, stroke(0xDD2A2620.toInt(), 1.6f, s).apply { pathEffect = DashPathEffect(floatArrayOf(4 * d / s, 3 * d / s), 0f) })
        if (MapLayer.LIGHTS in layers) {
            c.drawPath(litP, stroke(0x88FFD54F.toInt(), 6f, s))
            val lp = fill(0xFFFFE082.toInt())
            for ((x, y) in lamps) c.drawCircle(x, y, 2.2f * d / s, lp)
        }
        if (MapLayer.POPULAR in layers) for (sg in popular.sortedBy { it.athletes }) {
            val p = Path(); sg.pts.forEachIndexed { i, q -> if (i == 0) p.moveTo(wx(q.lon), wy(q.lat)) else p.lineTo(wx(q.lon), wy(q.lat)) }
            c.drawPath(p, stroke(0xAA0B0E13.toInt(), 12f, s)); c.drawPath(p, stroke(RouteNames.heat(sg.athletes, popRange.first, popRange.second), 9f, s))
        }
        // shade along the route at the time you'd pass
        val sun = mo.sun
        if (MapLayer.SHADE in layers && sun != null) {
            val shadeP = stroke(0xAA0E5A2E.toInt(), 13f, s); val sunP = stroke(0x66FFC53D, 13f, s)
            for (k in 0 until mo.pts.size - 1) {
                val st = sun[k] ?: continue
                if (st == RouteProfile.Sun.DARK) continue
                val a = mo.pts[k]; val b = mo.pts[k + 1]
                c.drawLine(wx(a.lon), wy(a.lat), wx(b.lon), wy(b.lat), if (st == RouteProfile.Sun.SHADE) shadeP else sunP)
            }
        }
        for (a in avoid) {
            val p = Path(); a.corners.forEachIndexed { i, q -> if (i == 0) p.moveTo(wx(q.lon), wy(q.lat)) else p.lineTo(wx(q.lon), wy(q.lat)) }; p.close()
            c.drawPath(p, fill(0x40FF6B6B)); c.drawPath(p, stroke(GymColors.BAD, 2f, s))
        }
        // the route: dark casing, then by surface; with a run there, a green edge on the path itself
        val there = thereM
        if (there != null) {
            val p = Path(); var on = false
            for (q in mo.pts) if (q.d >= there && q.d <= mo.total - there) { if (on) p.lineTo(wx(q.lon), wy(q.lat)) else p.moveTo(wx(q.lon), wy(q.lat)); on = true }
            c.drawPath(p, stroke(GymColors.GOOD, 13f, s))
        }
        for (sg in segs) c.drawPath(sg.path, stroke(0xCC0B0E13.toInt(), 8.5f, s))
        val dash = DashPathEffect(floatArrayOf(10 * d / s, 7 * d / s), 0f)
        for (sg in segs) {
            val p = if (MapLayer.SURFACE !in layers) stroke(RouteColors.LINK, 5.5f, s) else when (sg.surface) {
                Surface.PAVED -> stroke(RouteColors.LINK, 5.5f, s)
                Surface.UNPAVED -> stroke(GymColors.ORANGE, 5.5f, s).apply { pathEffect = dash; strokeCap = Paint.Cap.BUTT }
                Surface.UNKNOWN -> stroke(0xFFB4BAC4.toInt(), 5f, s)
            }
            c.drawPath(sg.path, p)
        }
        // getting there: light dashes over the surface colour
        if (there != null) {
            val p = Path()
            mo.pts.takeWhile { it.d <= there }.forEachIndexed { i, q -> if (i == 0) p.moveTo(wx(q.lon), wy(q.lat)) else p.lineTo(wx(q.lon), wy(q.lat)) }
            c.drawPath(p, stroke(0xFF0B0E13.toInt(), 8.5f, s))
            c.drawPath(p, stroke(RouteColors.WATER, 5f, s).apply { pathEffect = dash; strokeCap = Paint.Cap.BUTT })
        }
        stretch?.let { (a, b) ->
            val i0 = min(a, b); val i1 = max(a, b)
            val sp = Path(); sp.moveTo(wx(mo.pts[i0].lon), wy(mo.pts[i0].lat))
            for (k in i0 + 1..i1) sp.lineTo(wx(mo.pts[k].lon), wy(mo.pts[k].lat))
            c.drawPath(sp, stroke(0x99FFFFFF.toInt(), 12f, s))
        }
        c.restore()
        if (MapLayer.NAMES in layers) drawNames(c, w, h)
        drawMarks(c, mo, w, h)
    }

    private val nameP = Paint(Paint.ANTI_ALIAS_FLAG).apply { textSize = 11f * resources.displayMetrics.density; typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL) }
    private val nameEdge = Paint(nameP).apply { style = Paint.Style.STROKE; strokeWidth = 3.2f * resources.displayMetrics.density; strokeJoin = Paint.Join.ROUND; color = 0xE60B0E13.toInt() }

    /** A line of [nameXY] on the screen: x and y apart. */
    private fun onScreen(world: FloatArray): Pair<FloatArray, FloatArray> {
        val p = FloatArray(world.size); full.mapPoints(p, world)
        return FloatArray(p.size / 2) { p[2 * it] } to FloatArray(p.size / 2) { p[2 * it + 1] }
    }

    /** Names along their streets and trails; a name shows once its line is long enough on the screen, so more appear as you zoom in. */
    private fun drawNames(c: Canvas, w: Float, h: Float) {
        val used = ArrayList<RectF>()
        labelRect?.let { used += RectF(it) }
        val gap = 6 * d
        var n = 0
        for ((k, l) in names.withIndex()) {
            if (n >= 60) break
            val (x, y) = onScreen(nameXY[k])
            if (x.max() < 0 || x.min() > w || y.max() < 0 || y.min() > h) continue
            val tw = nameP.measureText(l.name)
            fun box(mx: Float, my: Float) = RectF(mx - tw / 2 - gap, my - 9 * d - gap, mx + tw / 2 + gap, my + 9 * d + gap)
            val at = RouteNames.place(x, y, tw, w - 56 * d, h - 26 * d) { mx, my -> val b = box(mx, my); used.none { RectF.intersects(it, b) } } ?: continue
            val pts = RouteNames.piece(x, y, at.first, at.second)
            if (pts.size < 2) continue
            val p = Path(); pts.forEachIndexed { i, q -> if (i == 0) p.moveTo(q.first, q.second) else p.lineTo(q.first, q.second) }
            nameP.color = if (l.trail) 0xFFFFD08A.toInt() else 0xFFF2F4F8.toInt()
            c.drawTextOnPath(l.name, p, 0f, 4 * d, nameEdge); c.drawTextOnPath(l.name, p, 0f, 4 * d, nameP)
            val mid = pts[pts.size / 2].let { q -> if (pts.size == 2) (pts[0].first + pts[1].first) / 2 to (pts[0].second + pts[1].second) / 2 else q }
            used += box(mid.first, mid.second); n++
        }
    }

    /** The named street or trail within 18 dp of a tap. */
    private fun nameAt(x: Float, y: Float): RouteNames.Line? = if (MapLayer.NAMES !in layers) null else
        names.indices.map { i -> i to onScreen(nameXY[i]).let { (a, b) -> RouteNames.away(a, b, x, y) } }.minByOrNull { it.second }?.takeIf { it.second < 18 * d }?.let { names[it.first] }

    private fun popularAt(x: Float, y: Float): RouteFinder.Segment? = if (MapLayer.POPULAR !in layers) null else popular.map { sg ->
        val w = FloatArray(sg.pts.size * 2) { i -> if (i % 2 == 0) wx(sg.pts[i / 2].lon) else wy(sg.pts[i / 2].lat) }
        sg to onScreen(w).let { (a, b) -> RouteNames.away(a, b, x, y) }
    }.filter { it.second < 18 * d }.minByOrNull { it.second }?.first

    private fun drawMarks(c: Canvas, mo: RouteMapModel, w: Float, h: Float) {
        val pts = mo.pts
        if (pts.isEmpty()) return
        val outEnd = turnM ?: Double.MAX_VALUE
        // ▲ on steep stretches (once per 150 m, on the way out only for an out-and-back)
        var lastSteep = -1e9
        val red = fill(RouteProfile.RED)
        for (k in pts.indices) {
            if (pts[k].d > outEnd + 5) break
            if (abs(mo.grades[k]) <= RouteProfile.STEEP || pts[k].d - lastSteep < 150) continue
            lastSteep = pts[k].d
            val (x, y) = toScreen(wx(pts[k].lon), wy(pts[k].lat))
            val tri = Path(); tri.moveTo(x + 9 * d, y - 13 * d); tri.lineTo(x + 3 * d, y - 3 * d); tri.lineTo(x + 15 * d, y - 3 * d); tri.close()
            c.drawPath(tri, red)
        }
        // road-safety flags on street stretches of 80 m or more
        if (MapLayer.SIDEWALKS in layers) {
            var k = 0
            while (k < pts.size - 1) {
                val sf = pts[k].safety
                var e = k
                while (e < pts.size - 1 && pts[e + 1].safety == sf) e++
                val len = pts[e].d - pts[k].d
                if (sf != Safety.OFFROAD && len >= 80 && pts[k].d <= outEnd) {
                    val mid = pts[(k + e) / 2]
                    RouteProfile.safetyFlag(sf, len)?.let { t ->
                        val (x, y) = toScreen(wx(mid.lon), wy(mid.lat))
                        val col = when (sf) { Safety.SIDEWALK -> GymColors.GOOD; Safety.UNKNOWN -> GymColors.WARN; else -> GymColors.BAD }
                        val bg = when (sf) { Safety.SIDEWALK -> RouteColors.GREEN_BG; Safety.UNKNOWN -> 0xEE3A3320.toInt(); else -> 0xEE3A1F22.toInt() }
                        tag(c, t, x + 10 * d, y + 18 * d, col, bg, w)
                    }
                }
                k = e + 1
            }
        }
        val a = mo.along
        if (MapLayer.CROSSINGS in layers) for (cr in a.filter { it.kind == "crossing" && it.d <= outEnd + 5 }) {
            val p = pts[mo.indexAt(cr.d)]
            val (x, y) = toScreen(wx(p.lon), wy(p.lat))
            c.drawRect(x - 5 * d, y - 5 * d, x + 5 * d, y + 5 * d, fill(0xFFF2F4F8.toInt()))
            c.drawRect(x - 5 * d, y - 5 * d, x + 5 * d, y + 5 * d, Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = 1.5f * d; color = 0xFF0B0E13.toInt() })
            if (cr.text.contains("signal")) c.drawCircle(x, y, 2.2f * d, red)
        }
        if (MapLayer.WATER in layers) for (wa in a.filter { (it.kind == "water" || it.kind == "toilets") && it.d <= outEnd + 5 }) {
            val p = pts[mo.indexAt(wa.d)]
            val (x, y) = toScreen(wx(p.lon), wy(p.lat))
            c.drawCircle(x, y - 14 * d, 9 * d, fill(0xFF1E3A55.toInt()))
            val tp = Paint(txt).apply { color = RouteColors.WATER; textAlign = Paint.Align.CENTER; textSize = 9.5f * d }
            c.drawText(if (wa.kind == "water") "💧" else "WC", x, y - 10.5f * d, tp)
        }
        for (pk in a.filter { it.kind == "peak" }) {
            val p = pts[mo.indexAt(pk.d)]
            val (x, y) = toScreen(wx(p.lon), wy(p.lat))
            c.drawText(pk.text, x + 8 * d, y - 8 * d, Paint(txt).apply { color = 0xFFF2F4F8.toInt(); setShadowLayer(3 * d, 0f, 0f, 0xFF000000.toInt()) })
        }
        for (mk in marks) {
            val p = pts[mo.indexAt(mk.d)]
            val (x, y) = toScreen(wx(p.lon), wy(p.lat))
            val bail = mk.kind == "bail"
            c.drawCircle(x, y, 9 * d, fill(if (bail) GymColors.BAD else RouteColors.PURPLE))
            c.drawText(if (bail) "B" else "✎", x, y + 4 * d, Paint(txt).apply { color = 0xFF0B0E13.toInt(); textAlign = Paint.Align.CENTER })
        }
        // start, turnaround / end
        val (sx, sy) = toScreen(wx(pts[0].lon), wy(pts[0].lat))
        c.drawCircle(sx, sy, 8 * d, fill(0xFF0B0E13.toInt())); c.drawCircle(sx, sy, 6 * d, fill(0xFFF2F4F8.toInt()))
        val tm = turnM
        if (tm != null) {
            val tp = pts[mo.indexAt(tm)]
            val (tx, ty) = toScreen(wx(tp.lon), wy(tp.lat))
            c.drawCircle(tx, ty, 8 * d, fill(RouteColors.TURN))
            tag(c, "⟲ Turnaround · ${RouteProfile.mi(tm)}", tx + 12 * d, ty + 4 * d, RouteColors.TURN, 0xEE0B0E13.toInt(), w)
        } else {
            val e = pts.last()
            val (ex, ey) = toScreen(wx(e.lon), wy(e.lat))
            if (hypot(ex - sx, ey - sy) > 12 * d) { c.drawCircle(ex, ey, 7 * d, fill(RouteColors.TURN)) }
        }
        for ((n, pin) in pins.withIndex()) {
            val (x, y) = pinXY(pin)
            c.drawLine(x, y, x, y + 22 * d, Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFF0B0E13.toInt(); strokeWidth = 2 * d })
            c.drawCircle(x, y, 12 * d, fill(0xFF0B0E13.toInt())); c.drawCircle(x, y, 10.5f * d, fill(RouteColors.LINK))
            c.drawText("${n + 1}", x, y + 4 * d, Paint(txt).apply { color = 0xFF0B0E13.toInt(); textAlign = Paint.Align.CENTER })
        }
        fix?.let { f ->
            val (fx, fy) = toScreen(wx(f.lon), wy(f.lat))
            c.drawCircle(fx, fy, 16 * d, fill(0x334EA1FF)); c.drawCircle(fx, fy, 7 * d, fill(0xFFF2F4F8.toInt())); c.drawCircle(fx, fy, 5 * d, fill(RouteColors.LINK))
        }
        cursor?.let { i ->
            val p = pts[i.coerceIn(0, pts.lastIndex)]
            val (x, y) = toScreen(wx(p.lon), wy(p.lat))
            c.drawCircle(x, y, 10 * d, fill(0xFFF2F4F8.toInt())); c.drawCircle(x, y, 7 * d, fill(RouteColors.LINK))
        }
        // legend
        val leg = Paint(Paint.ANTI_ALIAS_FLAG).apply { textSize = 10.5f * d; color = 0xFFF2F4F8.toInt(); setShadowLayer(3 * d, 0f, 0f, 0xFF000000.toInt()) }
        if (thereM != null) c.drawText("green edge = nice part  ┅ light blue = getting there", 10 * d, h - (if (MapLayer.POPULAR in layers && popular.isNotEmpty()) 46 else 28) * d, leg)
        c.drawText(if (MapLayer.SURFACE in layers) "━ paved  ┅ trail/unpaved  ━ grey unknown  ▲ steep" else "━ route  ▲ steep", 10 * d, h - 10 * d, leg)
        if (MapLayer.POPULAR in layers && popular.isNotEmpty()) {
            val y = h - 28 * d; var x = 10 * d
            c.drawText("few", x, y, leg); x += leg.measureText("few") + 6 * d
            for (k in 0 until 24) { c.drawRect(x, y - 7 * d, x + 3.2f * d, y, fill(RouteNames.heat(1 + k, 1, 24))); x += 3 * d }
            c.drawText("many runners", x + 6 * d, y, leg)
        }
        // the label (top-left, clear of the buttons on the right)
        labelRect = null
        if (label.isNotEmpty()) {
            val pad = 10 * d; val lh = 17 * d
            val maxW = w - 72 * d - 2 * pad - 10 * d
            val lines = label.map { (t, col) -> fitText(t, Paint(txt).apply { textSize = 12.5f * d }, maxW) to col }
            val tw = lines.maxOf { Paint(txt).apply { textSize = 12.5f * d }.measureText(it.first) } + 2 * pad
            val r = RectF(10 * d, 10 * d, 10 * d + tw, 10 * d + lines.size * lh + 2 * pad - 4 * d)
            c.drawRoundRect(r, 12 * d, 12 * d, fill(0xF20B0E13.toInt()))
            c.drawRoundRect(r, 12 * d, 12 * d, Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = 1 * d; color = 0xFF464E60.toInt() })
            for ((k, l) in lines.withIndex()) {
                val p = Paint(txt).apply { textSize = if (k == 0) 13.5f * d else 12f * d; color = l.second; typeface = if (k == 0) Typeface.create("sans-serif-medium", Typeface.BOLD) else Typeface.DEFAULT }
                c.drawText(l.first, r.left + pad, r.top + pad + 12 * d + k * lh, p)
            }
            labelRect = r
        }
    }

    private fun fitText(t: String, p: Paint, maxW: Float): String {
        if (p.measureText(t) <= maxW) return t
        var s = t
        while (s.length > 4 && p.measureText("$s…") > maxW) s = s.dropLast(1)
        return "$s…"
    }

    private fun tag(c: Canvas, t: String, x: Float, y: Float, col: Int, bg: Int, w: Float) {
        val p = Paint(txt).apply { color = col }
        val tw = p.measureText(t)
        val left = x.coerceIn(4 * d, max(4 * d, w - tw - 16 * d))
        val r = RectF(left, y - 14 * d, left + tw + 12 * d, y + 6 * d)
        c.drawRoundRect(r, 6 * d, 6 * d, fill(bg))
        c.drawText(t, left + 6 * d, y + 1 * d, p)
    }

    // ---------------------------------------------------------------- touch

    private val slop = ViewConfiguration.get(ctx).scaledTouchSlop
    private var lastX = 0f; private var lastY = 0f; private var downX = 0f; private var downY = 0f; private var downAt = 0L
    private var moved = false
    private var pDist = 0f; private var pAng = 0f; private var pMidX = 0f; private var pMidY = 0f
    private var two = false

    @android.annotation.SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(e: MotionEvent): Boolean {
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                parent?.requestDisallowInterceptTouchEvent(true)
                downX = e.x; downY = e.y; lastX = e.x; lastY = e.y; downAt = System.currentTimeMillis(); moved = false; two = false
            }
            MotionEvent.ACTION_POINTER_DOWN -> if (e.pointerCount == 2) {
                two = true; moved = true
                val (ax, ay) = untilt(e.getX(0), e.getY(0)); val (bx, by) = untilt(e.getX(1), e.getY(1))
                pDist = hypot(bx - ax, by - ay); pAng = Math.toDegrees(atan2((by - ay).toDouble(), (bx - ax).toDouble())).toFloat()
                pMidX = (ax + bx) / 2; pMidY = (ay + by) / 2
            }
            MotionEvent.ACTION_MOVE -> {
                if (two && e.pointerCount >= 2) {
                    val (ax, ay) = untilt(e.getX(0), e.getY(0)); val (bx, by) = untilt(e.getX(1), e.getY(1))
                    val dist = hypot(bx - ax, by - ay); val ang = Math.toDegrees(atan2((by - ay).toDouble(), (bx - ax).toDouble())).toFloat()
                    val mx = (ax + bx) / 2; val my = (ay + by) / 2
                    if (pDist > 10 && dist > 10) {
                        val sc = (dist / pDist).coerceIn(0.5f, 2f)
                        val ns = scale() * sc
                        if (ns in 0.05f..40f) m.postScale(sc, sc, mx, my)
                        m.postRotate(ang - pAng, mx, my)
                    }
                    m.postTranslate(mx - pMidX, my - pMidY)
                    pDist = dist; pAng = ang; pMidX = mx; pMidY = my
                    onBearing?.invoke(bearing()); invalidate()
                } else if (!two) {
                    if (!moved && (abs(e.x - downX) > slop || abs(e.y - downY) > slop)) moved = true
                    if (moved) {
                        val (ax, ay) = untilt(lastX, lastY); val (bx, by) = untilt(e.x, e.y)
                        m.postTranslate(bx - ax, by - ay); invalidate()
                    }
                }
                lastX = e.x; lastY = e.y
            }
            MotionEvent.ACTION_POINTER_UP -> { /* stay in pinch mode until all fingers lift */ }
            MotionEvent.ACTION_UP -> {
                if (!moved && System.currentTimeMillis() - downAt < 500) {
                    val r = labelRect
                    val pin = pinAt(e.x, e.y)
                    if (r != null && r.contains(e.x, e.y)) { onLabelTap?.invoke(); performClick() }
                    else if (pin != null && onPinTap != null) { onPinTap?.invoke(pin); performClick() }
                    else {
                        // near both, the route wins
                        val on = nearestRoute(e.x, e.y); val pop = if (on == null) popularAt(e.x, e.y) else null
                        if (on != null) onRouteTap?.invoke(on)
                        else if (pop != null) { onPopularTap?.invoke(pop); performClick() }
                        else nameAt(e.x, e.y)?.let { onNameTap?.invoke(it); performClick() }
                    }
                }
                if (moved) { atFit = false; onMoved?.invoke() }
                two = false
            }
            MotionEvent.ACTION_CANCEL -> two = false
        }
        return true
    }

    override fun performClick(): Boolean { super.performClick(); return true }

    /** Where a pin is drawn: just above its place on the route. */
    private fun pinXY(p: LL): Pair<Float, Float> = toScreen(wx(p.lon), wy(p.lat)).let { it.first to it.second - 22 * d }
    private fun pinAt(x: Float, y: Float): Int? = pins.indices.map { it to pinXY(pins[it]).let { (a, b) -> hypot(a - x, b - y) } }.filter { it.second < 20 * d }.minByOrNull { it.second }?.first

    /** The route point drawn nearest the screen point, within 32 dp. */
    private fun nearestRoute(x: Float, y: Float): Int? {
        val mo = model ?: return null
        var best: Int? = null; var bd = 32 * d
        for ((k, p) in mo.pts.withIndex()) {
            val (sx, sy) = toScreen(wx(p.lon), wy(p.lat))
            val dd = hypot(sx - x, sy - y)
            if (dd < bd) { bd = dd; best = k }
        }
        return best
    }
}

/**
 * The elevation profile under the map, coloured by grade (green under 5 %, amber 5–10 %, red over 10 %). One finger scrubs (the dot on
 * the map follows; the line stays where you lift); two fingers select a stretch.
 */
class RouteProfileView(ctx: Context) : View(ctx) {
    private val d = resources.displayMetrics.density
    var model: RouteMapModel? = null
        set(v) { field = v; invalidate() }
    var cursor: Int? = null
        set(v) { field = v; invalidate() }
    var stretch: Pair<Int, Int>? = null
        set(v) { field = v; invalidate() }
    var turnM: Double? = null
        set(v) { field = v; invalidate() }
    var onCursor: ((Int) -> Unit)? = null
    var onStretch: ((Int, Int) -> Unit)? = null

    /** Its height: less under the full-screen map. */
    var heightDp = 170
        set(v) { field = v; requestLayout() }
    override fun onMeasure(w: Int, h: Int) = setMeasuredDimension(getDefaultSize(0, w), (heightDp * d).roundToInt())

    private val left get() = 6 * d
    private val right get() = width - 6 * d
    private val top get() = 26 * d
    private val bottom get() = height - 20 * d

    private fun xOf(dist: Double, total: Double) = (left + (right - left) * (dist / max(1.0, total))).toFloat()
    private fun indexOfX(x: Float): Int? {
        val mo = model ?: return null
        if (mo.pts.isEmpty()) return null
        return mo.indexAt(((x - left) / (right - left)).coerceIn(0f, 1f) * mo.total)
    }

    override fun onDraw(c: Canvas) {
        val mo = model ?: return
        val pts = mo.pts
        if (pts.size < 2) return
        val total = mo.total
        val es = pts.mapNotNull { it.ele }
        val lab = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = GymColors.FAINT; textSize = 10.5f * d }
        c.drawText("0", left, height - 5 * d, lab)
        val endT = RouteProfile.mi(total)
        c.drawText(endT, right - lab.measureText(endT), height - 5 * d, lab)
        if (es.size < 2) {
            c.drawText("Heights loading…", left, top + 30 * d, Paint(lab).apply { color = GymColors.DIM; textSize = 13 * d })
            return
        }
        val lo = es.min(); val hi = es.max()
        val span = max(20.0, hi - lo)
        val base = lo - span * 0.08
        fun yOf(e: Double) = (bottom - (bottom - top) * ((e - base) / (span * 1.12))).toFloat()
        val fillP = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
        val lineP = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = 2.2f * d; strokeCap = Paint.Cap.ROUND }
        for (k in 0 until pts.size - 1) {
            val a = pts[k]; val b = pts[k + 1]
            val ea = a.ele ?: continue; val eb = b.ele ?: continue
            val col = RouteProfile.gradeColour(mo.grades[k])
            val x0 = xOf(a.d, total); val x1 = xOf(b.d, total)
            val q = Path(); q.moveTo(x0, bottom); q.lineTo(x0, yOf(ea)); q.lineTo(x1, yOf(eb)); q.lineTo(x1, bottom); q.close()
            fillP.color = (col and 0x00FFFFFF) or 0x66000000
            c.drawPath(q, fillP)
            lineP.color = col
            c.drawLine(x0, yOf(ea), x1, yOf(eb), lineP)
        }
        c.drawText(RouteProfile.ft(hi), left, top - 4 * d, lab)
        turnM?.let { t ->
            val x = xOf(t, total)
            c.drawLine(x, top, x, bottom, Paint(Paint.ANTI_ALIAS_FLAG).apply { color = RouteColors.TURN; strokeWidth = 1.5f * d; pathEffect = DashPathEffect(floatArrayOf(4 * d, 3 * d), 0f) })
        }
        stretch?.let { (a, b) ->
            val x0 = xOf(pts[min(a, b)].d, total); val x1 = xOf(pts[max(a, b)].d, total)
            c.drawRect(x0, top - 4 * d, x1, bottom, Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0x224EA1FF })
            c.drawRect(x0, top - 4 * d, x1, bottom, Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = 2 * d; color = RouteColors.LINK })
        }
        cursor?.let { i ->
            val p = pts[i.coerceIn(0, pts.lastIndex)]
            val x = xOf(p.d, total)
            c.drawLine(x, top - 6 * d, x, bottom, Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xE6FFFFFF.toInt(); strokeWidth = 1.5f * d })
            p.ele?.let { c.drawCircle(x, yOf(it), 4.5f * d, Paint(Paint.ANTI_ALIAS_FLAG).apply { color = RouteProfile.gradeColour(mo.grades[i.coerceIn(0, pts.lastIndex)]) }) }
            val t = RouteProfile.mi(p.d)
            val tp = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = GymColors.TEXT; textSize = 11.5f * d }
            val tx = (x + 4 * d).coerceAtMost(width - tp.measureText(t) - 4 * d)
            c.drawText(t, tx, top - 10 * d, tp)
        }
    }

    private var twoFinger = false

    @android.annotation.SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(e: MotionEvent): Boolean {
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                parent?.requestDisallowInterceptTouchEvent(true)
                twoFinger = false; stretch = null
                indexOfX(e.x)?.let { cursor = it; onCursor?.invoke(it) }
            }
            MotionEvent.ACTION_POINTER_DOWN -> if (e.pointerCount >= 2) { twoFinger = true; select(e) }
            MotionEvent.ACTION_MOVE -> if (twoFinger && e.pointerCount >= 2) select(e) else if (!twoFinger) indexOfX(e.x)?.let { if (it != cursor) { cursor = it; onCursor?.invoke(it) } }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> { /* the line or the stretch stays */ }
        }
        return true
    }

    private fun select(e: MotionEvent) {
        val a = indexOfX(e.getX(0)) ?: return; val b = indexOfX(e.getX(1)) ?: return
        if (a == b) return
        stretch = a to b; cursor = null
        onStretch?.invoke(min(a, b), max(a, b))
    }
}
