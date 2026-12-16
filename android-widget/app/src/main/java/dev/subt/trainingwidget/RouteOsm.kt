package dev.subt.trainingwidget

import java.util.PriorityQueue
import kotlin.math.abs
import kotlin.math.floor
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min

/** A latitude / longitude pair. */
data class LL(val lat: Double, val lon: Double)

/**
 * OpenStreetMap data as read from Overpass, and how the route finder reads its tags (pure: no Android, no JSON here).
 * Ways keep their node ids so the walk graph connects where ways share a node; areas are outer rings.
 */
object Osm {
    class Node(val id: Long, val lat: Double, val lon: Double, val tags: Map<String, String>)

    class Way(val id: Long, val nodes: LongArray, val lat: DoubleArray, val lon: DoubleArray, val tags: Map<String, String>) {
        val hw: String? get() = tags["highway"]
        val name: String? get() = tags["name"]?.trim()?.takeIf { it.isNotEmpty() }
    }

    /** A polygon (outer rings only) with its tags: parks, woods, water, buildings. */
    class Area(val id: Long, val rings: List<Pair<DoubleArray, DoubleArray>>, val tags: Map<String, String>) {
        val name: String? get() = tags["name"]?.trim()?.takeIf { it.isNotEmpty() }
    }

    class Data(val nodes: List<Node>, val ways: List<Way>, val areas: List<Area>) {
        val nodeTags: Map<Long, Map<String, String>> by lazy { nodes.associate { it.id to it.tags } }
        fun plus(o: Data) = Data(nodes + o.nodes, ways + o.ways, areas + o.areas)
    }

    // ---------------------------------------------------------------- tag rules

    private val ROADS = setOf(
        "motorway", "motorway_link", "trunk", "trunk_link", "primary", "primary_link", "secondary", "secondary_link",
        "tertiary", "tertiary_link", "unclassified", "residential", "living_street", "service", "road",
    )
    private val CROSS_ROADS = ROADS - setOf("service")
    private val DRIVE = ROADS
    private val TRAILS = setOf("path", "footway", "cycleway", "track", "pedestrian", "bridleway")
    private val NO = setOf("no", "private")
    private val YES_FOOT = setOf("yes", "designated", "permissive")

    fun isRoad(w: Way) = w.hw in ROADS
    fun isCrossRoad(w: Way) = w.hw in CROSS_ROADS

    /** Can you walk or run on it: not motorways, not foot=no, not private (unless foot is allowed), trunks only with a sidewalk or foot=yes. */
    fun walkable(w: Way): Boolean {
        val hw = w.hw ?: return false
        if (hw in setOf("motorway", "motorway_link", "construction", "proposed", "abandoned", "platform", "raceway", "bus_guideway", "corridor", "elevator")) return false
        val foot = w.tags["foot"]
        if (foot == "no") return false
        if (w.tags["access"] in NO && foot !in YES_FOOT) return false
        if ((hw == "trunk" || hw == "trunk_link") && foot !in YES_FOOT && (w.tags["sidewalk"] ?: "no") == "no") return false
        return true
    }

    /** A runnable path: footway (not a sidewalk or crossing), path, cycleway, track, pedestrian, bridleway. */
    fun isTrail(w: Way): Boolean {
        val hw = w.hw ?: return false
        if (hw !in TRAILS || !walkable(w)) return false
        if (w.tags["footway"] in setOf("sidewalk", "crossing", "access_aisle", "traffic_island")) return false
        if (w.tags["path"] in setOf("sidewalk", "crossing")) return false
        if (w.tags["cycleway"] == "crossing") return false
        if (w.tags["area"] == "yes") return false
        return true
    }

    fun drivable(w: Way): Boolean {
        val hw = w.hw ?: return false
        if (hw !in DRIVE) return false
        if (w.tags["access"] in NO || w.tags["motor_vehicle"] in NO || w.tags["motorcar"] in NO) return false
        if (hw == "service" && w.tags["service"] in setOf("parking_aisle", "driveway", "drive-through", "emergency_access")) return false
        return true
    }

    /** How busy a road beside the route is, 0 (none) … 1 (motorway). */
    fun traffic(hw: String?): Double = when (hw?.removeSuffix("_link")) {
        "motorway", "trunk" -> 1.0
        "primary" -> 0.9
        "secondary" -> 0.7
        "tertiary" -> 0.5
        "unclassified" -> 0.3
        "residential", "road" -> 0.2
        "living_street", "service" -> 0.1
        else -> 0.0
    }

    /** lit=yes (or 24/7, automatic, sunset-sunrise…) true, lit=no false, untagged null. */
    fun lit(tags: Map<String, String>): Boolean? = when (tags["lit"]?.lowercase()) {
        null, "" -> null
        "no", "disused" -> false
        else -> true
    }

    fun isSignal(tags: Map<String, String>?): Boolean = tags != null &&
        (tags["highway"] == "traffic_signals" || tags["crossing"] == "traffic_signals" || tags["crossing_signals"] == "yes" || tags["crossing"] == "signals")

    // ---------------------------------------------------------------- areas

    enum class Kind { PARK, WOOD, WATER, BUILDING, OTHER }

    fun kind(a: Area): Kind {
        val t = a.tags
        return when {
            t.containsKey("building") || t.containsKey("building:part") -> Kind.BUILDING
            t["natural"] == "water" || t["waterway"] == "riverbank" || t["landuse"] == "reservoir" || t["landuse"] == "basin" -> Kind.WATER
            t["natural"] == "wood" || t["landuse"] == "forest" -> Kind.WOOD
            t["leisure"] in setOf("park", "nature_reserve", "garden") || t["boundary"] == "national_park" || t["boundary"] == "protected_area" -> Kind.PARK
            else -> Kind.OTHER
        }
    }

    /** Height of a building in metres: height tag, else levels × 3.2 m, else null (estimated as 9 m by the caller). */
    fun buildingHeight(t: Map<String, String>): Double? {
        t["height"]?.let { parseLen(it) }?.takeIf { it > 0 }?.let { return it }
        t["building:levels"]?.trim()?.replace(',', '.')?.toDoubleOrNull()?.takeIf { it > 0 }?.let { lv ->
            val roof = t["roof:levels"]?.trim()?.toDoubleOrNull() ?: 0.0
            return (lv + roof) * 3.2
        }
        return null
    }

    /** "12", "12 m", "12.5m", "40'", "40 ft" → metres. */
    fun parseLen(s: String): Double? {
        val v = s.trim().lowercase()
        Regex("^([0-9]+(?:[.,][0-9]+)?)\\s*(m|ft|')?$").find(v)?.let { m ->
            val n = m.groupValues[1].replace(',', '.').toDouble()
            return if (m.groupValues[2] == "ft" || m.groupValues[2] == "'") n * RGeo.M_PER_FT else n
        }
        return null
    }

    // ---------------------------------------------------------------- opening hours

    /**
     * Whether [oh] (OSM opening_hours) is open at [minute] (after midnight); sunrise / sunset / dawn / dusk use the given minutes.
     * Day selectors are read as "every day" (parks rarely differ by weekday at night). Null when it can't be read.
     */
    fun openAt(oh: String?, minute: Int, sunrise: Int?, sunset: Int?): Boolean? {
        if (oh.isNullOrBlank()) return null
        val s = oh.trim().lowercase()
        if (s == "24/7") return true
        var open = false; var any = false
        for (rule0 in s.split(';')) {
            var rule = rule0.trim()
            if (rule.isEmpty()) continue
            rule = rule.replace(Regex("^(?:(?:mo|tu|we|th|fr|sa|su|ph)(?:\\s*-\\s*(?:mo|tu|we|th|fr|sa|su))?\\s*,?\\s*)+\\s+"), "")
            if (rule == "off" || rule == "closed") { any = true; continue }
            if (rule == "24/7" || rule == "00:00-24:00") { any = true; open = true; continue }
            for (r in rule.split(',')) {
                val m = Regex("^\\s*([0-9]{1,2}:[0-9]{2}|sunrise|sunset|dawn|dusk)\\s*-\\s*([0-9]{1,2}:[0-9]{2}|sunrise|sunset|dawn|dusk)\\+?\\s*$").find(r) ?: return null
                fun t(x: String): Int? = when (x) {
                    "sunrise", "dawn" -> sunrise
                    "sunset", "dusk" -> sunset
                    else -> x.split(':').let { it[0].toInt() * 60 + it[1].toInt() }
                }
                val a = t(m.groupValues[1]) ?: return null
                val b = t(m.groupValues[2]) ?: return null
                any = true
                val inside = if (b > a) minute in a until b else minute >= a || minute < b
                if (inside) open = true
            }
        }
        return if (any) open else null
    }
}

/** Point-in-polygon and distances in the local metre projection. */
object Plane {
    fun inside(x: Double, y: Double, xs: DoubleArray, ys: DoubleArray): Boolean {
        var c = false
        var j = xs.size - 1
        for (i in xs.indices) {
            if ((ys[i] > y) != (ys[j] > y) && x < (xs[j] - xs[i]) * (y - ys[i]) / (ys[j] - ys[i]) + xs[i]) c = !c
            j = i
        }
        return c
    }

    fun segDist(px: Double, py: Double, ax: Double, ay: Double, bx: Double, by: Double): Double {
        val dx = bx - ax; val dy = by - ay
        val l2 = dx * dx + dy * dy
        val t = if (l2 <= 0) 0.0 else (((px - ax) * dx + (py - ay) * dy) / l2).coerceIn(0.0, 1.0)
        return hypot(px - (ax + t * dx), py - (ay + t * dy))
    }

    /** Distance along the ray (ox, oy) + t (dx, dy), t ≥ 0, to segment a–b; null when it misses. */
    fun raySeg(ox: Double, oy: Double, dx: Double, dy: Double, ax: Double, ay: Double, bx: Double, by: Double): Double? {
        val ex = bx - ax; val ey = by - ay
        val den = dx * ey - dy * ex
        if (abs(den) < 1e-12) return null
        val t = ((ax - ox) * ey - (ay - oy) * ex) / den
        val u = ((ax - ox) * dy - (ay - oy) * dx) / den
        return if (t >= 0 && u in 0.0..1.0) t else null
    }
}

/** A uniform grid over the local plane: items are added by their bounding box and found by a box query. */
class GridIndex(private val cell: Double) {
    private val cells = HashMap<Long, MutableList<Int>>()
    private var stamp = IntArray(0)
    private var gen = 0
    private var count = 0

    private fun key(ix: Int, iy: Int) = (ix.toLong() shl 32) xor (iy.toLong() and 0xffffffffL)

    fun add(item: Int, x0: Double, y0: Double, x1: Double, y1: Double) {
        val ax = floor(min(x0, x1) / cell).toInt(); val bx = floor(max(x0, x1) / cell).toInt()
        val ay = floor(min(y0, y1) / cell).toInt(); val by = floor(max(y0, y1) / cell).toInt()
        if ((bx - ax).toLong() * (by - ay) > 40_000) return   // a huge area: never matters at this scale
        for (ix in ax..bx) for (iy in ay..by) cells.getOrPut(key(ix, iy)) { ArrayList(2) }.add(item)
        if (item >= count) count = item + 1
    }

    fun query(x0: Double, y0: Double, x1: Double, y1: Double, out: MutableList<Int>) {
        if (stamp.size < count) stamp = IntArray(count + 64)
        gen++
        if (gen == Int.MAX_VALUE) { stamp.fill(0); gen = 1 }
        val ax = floor(min(x0, x1) / cell).toInt(); val bx = floor(max(x0, x1) / cell).toInt()
        val ay = floor(min(y0, y1) / cell).toInt(); val by = floor(max(y0, y1) / cell).toInt()
        for (ix in ax..bx) for (iy in ay..by) {
            val l = cells[key(ix, iy)] ?: continue
            for (i in l) if (i < stamp.size && stamp[i] != gen) { stamp[i] = gen; out += i }
        }
    }
}

/**
 * A graph of OSM ways for walking or driving: nodes are OSM node ids (so ways connect where they share one), edges the way segments,
 * in the local metre projection.
 */
class RGraph(val proj: RGeo.Proj) {
    val ids = ArrayList<Long>()
    val lat = ArrayList<Double>(); val lon = ArrayList<Double>()
    val xs = ArrayList<Double>(); val ys = ArrayList<Double>()
    private val idx = HashMap<Long, Int>()
    val adj = ArrayList<MutableList<Int>>()
    val ea = ArrayList<Int>(); val eb = ArrayList<Int>()
    val elen = ArrayList<Double>()
    val eway = ArrayList<Osm.Way>()
    private var grid: GridIndex? = null

    val size get() = ids.size
    fun indexOf(osmId: Long): Int? = idx[osmId]
    fun ll(i: Int) = LL(lat[i], lon[i])
    fun other(e: Int, n: Int) = if (ea[e] == n) eb[e] else ea[e]

    private fun node(id: Long, la: Double, lo: Double): Int = idx.getOrPut(id) {
        ids.add(id); lat.add(la); lon.add(lo); xs.add(proj.x(lo)); ys.add(proj.y(la)); adj.add(ArrayList(3))
        ids.size - 1
    }

    fun addWay(w: Osm.Way) {
        for (k in 0 until w.nodes.size - 1) {
            val a = node(w.nodes[k], w.lat[k], w.lon[k]); val b = node(w.nodes[k + 1], w.lat[k + 1], w.lon[k + 1])
            if (a == b) continue
            val e = ea.size
            ea.add(a); eb.add(b); elen.add(hypot(xs[a] - xs[b], ys[a] - ys[b])); eway.add(w)
            adj[a].add(e); adj[b].add(e)
        }
        grid = null
    }

    /** The nearest graph node to (x, y) within [maxM], or null. */
    fun nearest(x: Double, y: Double, maxM: Double, ok: (Int) -> Boolean = { true }): Int? {
        val g = grid ?: GridIndex(100.0).also { g -> for (i in 0 until size) g.add(i, xs[i], ys[i], xs[i], ys[i]); grid = g }
        val out = ArrayList<Int>()
        g.query(x - maxM, y - maxM, x + maxM, y + maxM, out)
        var best: Int? = null; var bd = maxM
        for (i in out) { val d = hypot(xs[i] - x, ys[i] - y); if (d <= bd && ok(i)) { bd = d; best = i } }
        return best
    }

    /** Shortest distances from [src] (metres, or the [weight]ed cost) up to [maxCost]; with the edge each node was reached by (−1 for none). */
    class Tree(val cost: DoubleArray, val len: DoubleArray, val via: IntArray) {
        fun reached(i: Int) = cost[i] < Double.MAX_VALUE
    }

    fun dijkstra(src: Int, maxCost: Double, edgeOk: (Int) -> Boolean = { true }, weight: (Int) -> Double = { elen[it] }): Tree {
        val cost = DoubleArray(size) { Double.MAX_VALUE }
        val len = DoubleArray(size) { Double.MAX_VALUE }
        val via = IntArray(size) { -1 }
        cost[src] = 0.0; len[src] = 0.0
        val pq = PriorityQueue<Pair<Double, Int>>(compareBy { it.first })
        pq.add(0.0 to src)
        while (pq.isNotEmpty()) {
            val (c, n) = pq.poll()!!
            if (c > cost[n]) continue
            for (e in adj[n]) {
                if (!edgeOk(e)) continue
                val m = other(e, n)
                val nc = c + weight(e)
                if (nc < cost[m] && nc <= maxCost) { cost[m] = nc; len[m] = len[n] + elen[e]; via[m] = e; pq.add(nc to m) }
            }
        }
        return Tree(cost, len, via)
    }

    /** Node path from the tree's source to [to]. */
    fun path(t: Tree, to: Int): List<Int> {
        val out = ArrayList<Int>()
        var n = to
        var guard = 0
        while (n >= 0 && guard++ < 1_000_000) {
            out += n
            val e = t.via[n]
            if (e < 0) break
            n = other(e, n)
        }
        return out.reversed()
    }

    /** The edge joining consecutive nodes [a] and [b] (the shortest when there are several), or −1. */
    fun edgeBetween(a: Int, b: Int): Int = adj[a].filter { other(it, a) == b }.minByOrNull { elen[it] } ?: -1

    companion object {
        fun build(proj: RGeo.Proj, ways: List<Osm.Way>, keep: (Osm.Way) -> Boolean): RGraph {
            val g = RGraph(proj)
            for (w in ways) if (keep(w)) g.addWay(w)
            return g
        }
    }
}
