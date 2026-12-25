package dev.subt.trainingwidget

import kotlin.math.hypot
import kotlin.math.ln
import kotlin.math.roundToInt

/** Street and trail names on the route map: the named lines, where a name fits along one, and what a tap says about it. Pure. */
object RouteNames {
    /** One named street or trail, its pieces joined where they meet. A line without a name on the map stays without one. */
    class Line(val name: String, val trail: Boolean, val rank: Int, val lat: DoubleArray, val lon: DoubleArray, val ways: List<Osm.Way>)

    private val MAJOR = listOf("motorway", "trunk", "primary", "secondary", "tertiary")

    fun lines(d: Osm.Data): List<Line> {
        val out = ArrayList<Line>()
        for ((name, ws) in d.ways.filter { it.hw != null && it.name != null && it.lat.size > 1 && it.nodes.size == it.lat.size }.groupBy { it.name!! }) {
            val left = ws.toMutableList()
            while (left.isNotEmpty()) {
                val first = left.removeAt(0)
                val used = arrayListOf(first)
                val ids = ArrayDeque(first.nodes.toList()); val la = ArrayDeque(first.lat.toList()); val lo = ArrayDeque(first.lon.toList())
                fun add(w: Osm.Way, end: Boolean, turn: Boolean) {
                    val ix = w.nodes.indices.toList().let { if (turn) it.reversed() else it }.drop(1)
                    for (i in ix) if (end) { ids.addLast(w.nodes[i]); la.addLast(w.lat[i]); lo.addLast(w.lon[i]) } else { ids.addFirst(w.nodes[i]); la.addFirst(w.lat[i]); lo.addFirst(w.lon[i]) }
                    used += w
                }
                while (true) {
                    val a = ids.first(); val b = ids.last()
                    val w = left.firstOrNull { val s = it.nodes.first(); val e = it.nodes.last(); s == b || e == b || s == a || e == a } ?: break
                    left.remove(w)
                    when { w.nodes.first() == b -> add(w, true, false); w.nodes.last() == b -> add(w, true, true); w.nodes.first() == a -> add(w, false, false); else -> add(w, false, true) }
                }
                val trail = used.count { Osm.isTrail(it) } * 2 >= used.size
                out += Line(name, trail, if (trail) 1 else MAJOR.indexOf(first.hw!!.removeSuffix("_link")).let { if (it in 0..3) 0 else if (it == 4) 2 else 3 }, la.toDoubleArray(), lo.toDoubleArray(), used)
            }
        }
        return out.sortedBy { it.rank }
    }

    /**
     * Where a name [tw] wide goes on a line drawn at [x],[y] (screen pixels) on a [w] × [h] screen: the distances along it where the text
     * starts and ends, nearest the middle of the screen, on a stretch that doesn't bend much. Null when it doesn't fit.
     */
    fun place(x: FloatArray, y: FloatArray, tw: Float, w: Float, h: Float, free: (Float, Float) -> Boolean = { _, _ -> true }): Pair<Float, Float>? {
        val n = x.size
        if (n < 2) return null
        val s = FloatArray(n)
        for (i in 1 until n) s[i] = s[i - 1] + hypot(x[i] - x[i - 1], y[i] - y[i - 1])
        val total = s[n - 1]
        if (total < tw * 1.1f) return null
        fun at(d: Float): Pair<Float, Float> {
            var i = 1; while (i < n - 1 && s[i] < d) i++
            val l = s[i] - s[i - 1]; val f = if (l > 0) ((d - s[i - 1]) / l).coerceIn(0f, 1f) else 0f
            return x[i - 1] + (x[i] - x[i - 1]) * f to y[i - 1] + (y[i] - y[i - 1]) * f
        }
        var best: Pair<Float, Float>? = null; var bd = Float.MAX_VALUE
        val step = maxOf(tw / 3, total / 60)
        var a = 0f
        while (a + tw <= total) {
            val p = at(a); val q = at(a + tw); val m = at(a + tw / 2)
            val on = p.first in 0f..w && q.first in 0f..w && p.second in 0f..h && q.second in 0f..h
            // the text's own stretch is nearly straight: end to end is at least 93% of its length, and its middle is near that line
            if (on && hypot(q.first - p.first, q.second - p.second) >= tw * 0.93f && free(m.first, m.second)) {
                val far = hypot(m.first - w / 2, m.second - h / 2)
                if (far < bd) { bd = far; best = a to a + tw }
            }
            a += step
        }
        return best
    }

    /** The points of the line from [from] to [to] along it, turned so the text reads left to right. */
    fun piece(x: FloatArray, y: FloatArray, from: Float, to: Float): List<Pair<Float, Float>> {
        val out = ArrayList<Pair<Float, Float>>()
        var s = 0f
        for (i in 1 until x.size) {
            val l = hypot(x[i] - x[i - 1], y[i] - y[i - 1])
            fun pt(d: Float) = ((d - s) / l).let { f -> x[i - 1] + (x[i] - x[i - 1]) * f to y[i - 1] + (y[i] - y[i - 1]) * f }
            if (l > 0f && s + l >= from && s <= to) {
                if (out.isEmpty()) out += pt(maxOf(from, s))
                out += pt(minOf(to, s + l))
            }
            s += l
        }
        return if (out.size > 1 && out.last().first < out.first().first) out.reversed() else out
    }

    /** "footpath", "residential street", "cycle path"… */
    fun kind(l: Line): String = when (val h = l.ways.groupingBy { it.hw }.eachCount().maxByOrNull { it.value }?.key) {
        "path", "track" -> if (h == "track") "track" else "trail"
        "footway", "pedestrian" -> "footpath"; "steps" -> "steps"; "cycleway" -> "cycle path"; "bridleway" -> "bridleway"
        "residential", "living_street" -> "residential street"; "service" -> "service road"; "unclassified" -> "minor road"
        "motorway", "trunk", "primary", "secondary" -> "main road"; "tertiary" -> "through road"; else -> h?.replace('_', ' ') ?: "way"
    }

    fun surface(l: Line): String {
        val w = l.ways.groupBy { RouteTags.surface(it.tags) }.maxByOrNull { e -> e.value.sumOf { it.lat.size } } ?: return Surface.UNKNOWN.word
        return RouteTags.surfaceText(w.key, w.value.firstNotNullOfOrNull { it.tags["surface"] })
    }

    /** "On your route: 0.4–1.1 mi · +120 ft (+37 m)", or that it isn't on it. Two passes (out and back) count the first. */
    fun onRoute(name: String, pts: List<RPoint>): String {
        val a = pts.indexOfFirst { it.wayName == name }
        if (a < 0) return "Not on your route"
        var b = a; var i = a
        // small gaps (a crossing, a bridge without a name) don't end the stretch
        while (i < pts.size && pts[i].d - pts[b].d <= 80) { if (pts[i].wayName == name) b = i; i++ }
        var up = 0.0; var known = true
        for (k in a + 1..b) { val e0 = pts[k - 1].ele; val e1 = pts[k].ele; if (e0 == null || e1 == null) known = false else if (e1 > e0) up += e1 - e0 }
        return "On your route: ${String.format(java.util.Locale.US, "%.1f", pts[a].d / RGeo.M_PER_MI)}–${RouteProfile.mi(pts[b].d)}" + if (known && b > a) " · " + RGeo.ftM(up) else ""
    }

    // ================================================================ popular runs

    /** Few → many runners. */
    val HEAT = intArrayOf(0xFF7E57C2.toInt(), 0xFFE53935.toInt(), 0xFFFF9800.toInt(), 0xFFFFF3B0.toInt())

    /** The colour for [n] runners between the fewest [lo] and the most [hi] shown (each step is about the same number of times more). */
    fun heat(n: Int, lo: Int, hi: Int): Int {
        if (hi <= lo) return HEAT[2]
        val f = ((ln(n.coerceAtLeast(1).toDouble()) - ln(lo.coerceAtLeast(1).toDouble())) / (ln(hi.toDouble()) - ln(lo.coerceAtLeast(1).toDouble()))).coerceIn(0.0, 1.0) * (HEAT.size - 1)
        val i = f.toInt().coerceAtMost(HEAT.size - 2); val t = f - i
        fun ch(sh: Int): Int { val a = HEAT[i] shr sh and 0xFF; val b = HEAT[i + 1] shr sh and 0xFF; return (a + (b - a) * t).roundToInt() }
        return (0xFF shl 24) or (ch(16) shl 16) or (ch(8) shl 8) or ch(0)
    }

    /** A course from a popular stretch: round it when it is a loop, else out and back. */
    fun course(p: List<LL>): List<LL> = if (p.size > 2 && RGeo.dist(p.first().lat, p.first().lon, p.last().lat, p.last().lon) < 60) p else p + p.reversed().drop(1)

    /** Distance from a point to a drawn line, pixels. */
    fun away(x: FloatArray, y: FloatArray, px: Float, py: Float): Float {
        var best = Float.MAX_VALUE
        for (i in 1 until x.size) {
            val dx = x[i] - x[i - 1]; val dy = y[i] - y[i - 1]; val l = dx * dx + dy * dy
            val t = if (l > 0) (((px - x[i - 1]) * dx + (py - y[i - 1]) * dy) / l).coerceIn(0f, 1f) else 0f
            best = minOf(best, hypot(x[i - 1] + dx * t - px, y[i - 1] + dy * t - py))
        }
        return best
    }
}
