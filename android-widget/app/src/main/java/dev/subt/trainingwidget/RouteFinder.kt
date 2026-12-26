package dev.subt.trainingwidget

import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Where to run, the pure route finder (no Android, no network): from OSM data around a stay it builds the walk and drive graphs,
 * finds runnable corridors (continuous path / cycleway / footway / track chains of 1.5 km or more), the best join point of each
 * (shortest access from the stay along the walk graph, not the trailhead), the getting-there mode within your limits, an out-and-back
 * (or a loop) that fits the planned run at your easy pace, and the numbers it is ranked on. Shade comes from [RouteShade].
 */
object RouteFinder {
    const val MIN_CORRIDOR_M = 1500.0
    const val WALK_MS = 1.33            // 4.8 km/h
    const val DRIVE_MS = 35.0 / 3.6     // 35 km/h over the road graph, when no routing service is set
    const val MAX_RADIUS_M = 8000.0

    enum class Mode(val word: String) { DOOR("from the door"), RUN("run in"), WALK("walk"), DRIVE("drive") }
    enum class Kind { OUT_BACK, LOOP, DOOR }

    /** Most times a path is run out and back, or laps of a loop; one that needs more is "too short for this run". */
    const val MAX_REPS = 3

    /** Getting-there limits (null = off): how far you'd run to the start in metres (it counts in the run), minutes on foot and by car. */
    data class Limits(val runInM: Double? = null, val walk: Int? = 10, val drive: Int? = null) {
        companion object {
            val DEFAULT = Limits()
            /** Walking limits offered (minutes). */
            val WALK_CHOICES = listOf(5, 10, 15, 20)
        }
    }

    class Params(
        val stay: LL,
        /** Planned run, minutes. */
        val runMin: Int,
        /** Easy pace as speed (m/s) from your own runs; null when unknown (no turn distance then, never a guess). */
        val speed: Double?,
        val limits: Limits,
        /** Areas no route goes through, nor the way to it. */
        val avoid: List<SafeAreas.Area> = emptyList(),
    )

    class Access(val mode: Mode, val minutes: Int, val meters: Double, val path: List<LL>)

    class Crossing(val at: LL, val signal: Boolean, val road: String?)

    class Amenity(val kind: String, val at: LL, val alongM: Double)

    /** The numbers a pick is ranked on (0..1 unless noted). */
    data class Metrics(
        val shade: Double = 0.0,
        val nature: Double = 0.0,
        /** 1 for once out and back or one lap, less for each repeat. */
        val outBack: Double = 0.0,
        val crossings: Int = 0,
        val lit: Double = 0.0,
        /** Athletes on Strava segments overlapping it; null when there is no popularity data. */
        val popularity: Int? = null,
        /** Busiest road beside it, averaged, 0..1. */
        val traffic: Double = 0.0,
        /** Closed at the run's time (opening_hours or access on its ways or the park it is in). */
        val closed: Boolean = false,
        val accessMin: Int = 0,
        /** Share of the run on the path itself; the rest is running there and back. */
        val nice: Double = 1.0,
        /** The whole run on foot after dark ([Dark]); null when not measured. */
        val dark: Dark? = null,
    )

    /**
     * What the run is like in the dark, over its whole length with the way there, 0..1: [lit] (lights on the map; a main street without
     * light data counts as lit), [main] on or right beside a main street (not a motorway), [park] inside a park.
     */
    data class Dark(val lit: Double, val main: Double, val park: Double)

    class Pick(
        val id: String,
        var name: String,
        val kind: Kind,
        var access: Access,
        val alt: Access?,
        val join: LL,
        val joinWhere: String?,
        /** The way out from the join point to the turn point (or round the loop). */
        val trail: List<LL>,
        val turn: LL,
        /** One way along the trail to the turn point, metres (a loop: once round). */
        val outM: Double,
        /** The most the corridor allows one way from the join point (a loop: its length). */
        val availM: Double,
        val corridorM: Double,
        val crossings: List<Crossing>,
        val water: String?,
        val waterFrac: Double,
        val greenFrac: Double,
        val litFrac: Double,
        val unlitFrac: Double,
        val trafficIdx: Double,
        val closed: Boolean,
        val amenities: List<Amenity>,
        val gainM: Double?,
        val surface: String?,
        /** Times out and back, or laps, to fill the planned run. */
        val reps: Int = 1,
        val dark: Dark? = null,
        var popularity: Int? = null,
        var segments: Int = 0,
        var shade: RouteShade.Result? = null,
        var shadeAt: Double? = null,
    ) {
        val bbox: RGeo.BBox get() = RGeo.BBox.of((trail + access.path + join).map { it.lat to it.lon })!!
        /** The way there is part of the run (run from where you stay). */
        val runThere: Boolean get() = access.mode == Mode.RUN || access.mode == Mode.DOOR
        /** Metres run to the path and back (0 when you walk or drive there). */
        val thereM: Double get() = if (runThere) 2 * access.meters else 0.0
        /** Metres run on the path itself. */
        val niceM: Double get() = reps * (if (kind == Kind.LOOP) availM else 2 * outM)
        val totalM: Double get() = thereM + niceM
        val niceFrac: Double get() = if (totalM > 0) niceM / totalM else 1.0
        val tooShort: Boolean get() = reps > MAX_REPS
        /** From the door along main streets: for after dark only. */
        val mainDoor: Boolean get() = id == MAIN_DOOR
        fun metrics(): Metrics = Metrics(
            shade = shadeAt ?: 0.0, nature = max(waterFrac, greenFrac).coerceAtMost(1.0),
            outBack = (1.0 - 0.15 * (reps - 1)).coerceAtLeast(0.0), nice = if (kind == Kind.DOOR) 0.0 else niceFrac,   // plain streets have no nice part
            crossings = crossings.size, lit = litFrac, popularity = popularity, traffic = trafficIdx, closed = closed, accessMin = access.minutes, dark = dark,
        )
    }

    // ---------------------------------------------------------------- distances

    /**
     * One way along the trail for a run of [runMin] at [speed] m/s with a run-in of [runInM] (run there and back, so it comes off twice):
     * half of what is left. Never below zero.
     */
    fun turnDistance(runMin: Int, speed: Double, runInM: Double): Double = max(0.0, (runMin * 60.0 * speed - 2 * runInM) / 2)

    /** How a path fills a run: [reps] times out and back turning at [outM], or [reps] laps of [outM]. */
    data class Shape(val reps: Int, val outM: Double)

    /**
     * [targetM] is half of what is left of the run on the path ([turnDistance]); the path goes on for [availM] one way (a loop: once round).
     * A path a little short (10 %) isn't repeated for the rest.
     */
    fun shape(loop: Boolean, availM: Double, targetM: Double): Shape {
        if (availM <= 0 || targetM <= 0) return Shape(1, 0.0)
        if (loop) return Shape(max(1, (2 * targetM / availM - 0.1).roundToInt()), availM)
        val n = max(1, kotlin.math.ceil(targetM / availM - 0.1).toInt())
        return Shape(n, min(targetM / n, availM))
    }

    /** Streets wind: running [m] metres gets you about this far in a straight line. */
    private fun straight(m: Double) = m / 1.25

    fun reach(limits: Limits, speed: Double?): Map<Mode, Double> = buildMap {
        if (limits.runInM != null && speed != null) put(Mode.RUN, limits.runInM)
        if (limits.walk != null) put(Mode.WALK, limits.walk * 60.0 * WALK_MS)
        if (limits.drive != null) put(Mode.DRIVE, limits.drive * 60.0 * DRIVE_MS)
    }

    /** Room beyond the access limit for the corridor itself (a runnable path of [MIN_CORRIDOR_M] that starts within reach). */
    const val CORRIDOR_ROOM_M = 1200.0

    /** Radius of the area to fetch: the farthest you may get to, plus room for the corridor, at most 8 km (walk 10 min ≈ 800 m + 1.2 km). */
    fun radius(limits: Limits, speed: Double?): Double = min(MAX_RADIUS_M, (reach(limits, speed).map { (k, v) -> if (k == Mode.RUN) straight(v) else v }.maxOrNull() ?: 800.0) + CORRIDOR_ROOM_M)

    /**
     * Radius of the box where every street is fetched (the walk graph to the paths): what you may walk plus 300 m, 900 m–3 km; for a longer
     * run there at most 1.6 km, and beyond it main streets and paths are enough.
     */
    fun streetRadius(limits: Limits, speed: Double?): Double {
        val r = reach(limits, speed)
        return (max(min(r[Mode.RUN] ?: 0.0, 1300.0), r[Mode.WALK] ?: 0.0) + 300.0).coerceIn(900.0, 3000.0)
    }

    /**
     * What to say when nothing fits the getting-there limits, with what to try: "Nothing within a 10-min walk — try 15 min or turn on Drive".
     */
    fun emptyMessage(limits: Limits): String {
        val w = limits.walk
        val nextWalk = w?.let { cur -> Limits.WALK_CHOICES.firstOrNull { it > cur } }
        val reach = listOfNotNull(
            w?.let { "a $it-min walk" }, limits.runInM?.let { "a ${RGeo.mi(it)} run" }, limits.drive?.let { "a $it-min drive" },
        )
        val tries = listOfNotNull(
            nextWalk?.let { "try $it min" } ?: if (w == null) "turn on Walk (10 min)" else null,
            if (limits.drive == null) "turn on Drive" else if (limits.drive < 30) "allow a longer drive" else null,
        )
        val head = if (reach.isEmpty()) "Nothing fits: every way of getting there is off" else "Nothing within " + reach.joinToString(" or ")
        return head + (if (tries.isEmpty()) "" else " — " + tries.joinToString(" or "))
    }

    /**
     * Which way you get to a join point that is [walkM] along the walk graph and [driveM] along the road graph from the stay: run in when
     * it fits, else walk, else drive; null when none fits the limits. The second is the next option that also fits (shown as "or …").
     */
    fun chooseAccess(walkM: Double?, driveM: Double?, limits: Limits, speed: Double?): Pair<Pair<Mode, Double>, Pair<Mode, Double>?>? {
        val opts = ArrayList<Pair<Mode, Double>>()
        if (walkM != null && walkM < 60) opts += Mode.DOOR to walkM
        else {
            if (walkM != null && limits.runInM != null && speed != null && walkM <= limits.runInM) opts += Mode.RUN to walkM
            if (walkM != null && limits.walk != null && walkM / WALK_MS <= limits.walk * 60.0) opts += Mode.WALK to walkM
            if (driveM != null && limits.drive != null && driveM / DRIVE_MS <= limits.drive * 60.0) opts += Mode.DRIVE to driveM
        }
        if (opts.isEmpty()) return null
        val first = opts.first()
        // "Drive 9 min · or run in 25 min": a longer run-in is still worth naming next to a drive
        val second = opts.getOrNull(1) ?: if (first.first == Mode.DRIVE && walkM != null && speed != null && walkM / speed <= 40 * 60.0) Mode.RUN to walkM else null
        return first to second
    }

    fun minutes(mode: Mode, m: Double, speed: Double?): Int = when (mode) {
        Mode.DOOR -> 0
        Mode.RUN -> ((m / (speed ?: WALK_MS)) / 60.0).roundToInt()
        Mode.WALK -> ((m / WALK_MS) / 60.0).roundToInt()
        Mode.DRIVE -> ((m / DRIVE_MS) / 60.0).roundToInt().coerceAtLeast(1)
    }

    // ---------------------------------------------------------------- crossings

    /**
     * Road crossings on a node path: a node shared with a road (residential and up, not service roads) that the path doesn't run along.
     * Each road crossing counts once; signals (traffic_signals / crossing=traffic_signals) are noted.
     */
    fun crossings(g: RGraph, path: List<Int>, nodeTags: Map<Long, Map<String, String>>): List<Crossing> {
        val out = ArrayList<Crossing>()
        val seen = HashSet<Int>()
        for (i in path.indices) {
            val n = path[i]
            val ePrev = if (i > 0) g.edgeBetween(path[i - 1], n) else -1
            val eNext = if (i < path.size - 1) g.edgeBetween(n, path[i + 1]) else -1
            val own = listOfNotNull(ePrev.takeIf { it >= 0 }?.let { g.eway[it] }, eNext.takeIf { it >= 0 }?.let { g.eway[it] })
            val ownNames = own.mapNotNull { it.name }.toSet()
            val ownIds = own.map { it.id }.toSet()
            if (i == 0 || i == path.size - 1) continue
            // roads at this node other than the one you're on (a street split into several ways counts as one)
            val roadEdges = g.adj[n].filter { val w = g.eway[it]; Osm.isCrossRoad(w) && w.id !in ownIds && (w.name == null || w.name !in ownNames) }
            if (roadEdges.isEmpty()) continue
            val roads = roadEdges.map { g.eway[it] }
            // on a path, a road that just ends at it isn't crossed; along a street, every side street is
            val onStreet = own.any { Osm.isRoad(it) }
            if (!onStreet && roadEdges.size < 2) continue
            if (!seen.add(n)) continue
            val sig = Osm.isSignal(nodeTags[g.ids[n]]) || g.adj[n].any { e -> Osm.isSignal(nodeTags[g.ids[g.other(e, n)]]) && g.elen[e] < 15 }
            out += Crossing(g.ll(n), sig, roads.firstNotNullOfOrNull { it.name })
        }
        return out
    }

    // ---------------------------------------------------------------- the area's features, indexed

    private class Features(data: Osm.Data, val proj: RGeo.Proj) {
        val waterSegs = ArrayList<DoubleArray>(); val waterKind = ArrayList<String>(); val waterName = ArrayList<String?>()
        val wIdx = GridIndex(60.0)
        val polys = ArrayList<Triple<DoubleArray, DoubleArray, Osm.Area>>()
        val pIdx = GridIndex(100.0)
        val roadSegs = ArrayList<DoubleArray>(); val roadHw = ArrayList<String?>()
        val rIdx = GridIndex(40.0)
        val treeIdx = GridIndex(40.0); val treePts = ArrayList<Pair<Double, Double>>()
        val amen = ArrayList<Pair<String, LL>>()
        val ele = ArrayList<Triple<Double, Double, Double>>(); val eIdx = GridIndex(150.0)

        init {
            for (w in data.ways) {
                val ww = w.tags["waterway"]
                val hw = w.hw
                if (ww in setOf("river", "stream", "canal", "brook", "drain", "ditch")) {
                    for (k in 0 until w.lat.size - 1) {
                        val s = doubleArrayOf(proj.x(w.lon[k]), proj.y(w.lat[k]), proj.x(w.lon[k + 1]), proj.y(w.lat[k + 1]))
                        wIdx.add(waterSegs.size, min(s[0], s[2]), min(s[1], s[3]), max(s[0], s[2]), max(s[1], s[3]))
                        waterSegs += s; waterKind += ww!!; waterName += w.name
                    }
                } else if (hw != null && Osm.isRoad(w)) {
                    for (k in 0 until w.lat.size - 1) {
                        val s = doubleArrayOf(proj.x(w.lon[k]), proj.y(w.lat[k]), proj.x(w.lon[k + 1]), proj.y(w.lat[k + 1]))
                        rIdx.add(roadSegs.size, min(s[0], s[2]), min(s[1], s[3]), max(s[0], s[2]), max(s[1], s[3]))
                        roadSegs += s; roadHw += hw
                    }
                } else if (w.tags["natural"] == "tree_row") {
                    for (k in w.lat.indices) { val x = proj.x(w.lon[k]); val y = proj.y(w.lat[k]); treeIdx.add(treePts.size, x, y, x, y); treePts += x to y }
                }
            }
            for (a in data.areas) {
                val k = Osm.kind(a)
                if (k == Osm.Kind.BUILDING || k == Osm.Kind.OTHER) continue
                for ((la, lo) in a.rings) {
                    val xs = DoubleArray(lo.size) { proj.x(lo[it]) }; val ys = DoubleArray(la.size) { proj.y(la[it]) }
                    if (xs.size < 3) continue
                    pIdx.add(polys.size, xs.min(), ys.min(), xs.max(), ys.max())
                    polys += Triple(xs, ys, a)
                }
            }
            for (n in data.nodes) {
                val x = proj.x(n.lon); val y = proj.y(n.lat)
                if (n.tags["natural"] == "tree") { treeIdx.add(treePts.size, x, y, x, y); treePts += x to y }
                n.tags["amenity"]?.takeIf { it == "drinking_water" || it == "toilets" }?.let { amen += it to LL(n.lat, n.lon) }
                n.tags["ele"]?.let { Osm.parseLen(it) }?.let { e -> eIdx.add(ele.size, x, y, x, y); ele += Triple(x, y, e) }
            }
        }

        private val tmp = ArrayList<Int>()

        /** Nearest waterway within [r]: (kind, name), or null. */
        fun water(x: Double, y: Double, r: Double): Pair<String, String?>? {
            tmp.clear(); wIdx.query(x - r, y - r, x + r, y + r, tmp)
            var best: Int? = null; var bd = r
            for (i in tmp) { val s = waterSegs[i]; val d = Plane.segDist(x, y, s[0], s[1], s[2], s[3]); if (d <= bd) { bd = d; best = i } }
            if (best != null) return waterKind[best] to waterName[best]
            tmp.clear(); pIdx.query(x - r, y - r, x + r, y + r, tmp)
            for (i in tmp) {
                val (xs, ys, a) = polys[i]
                if (Osm.kind(a) != Osm.Kind.WATER) continue
                if (Plane.inside(x, y, xs, ys) || xs.indices.any { j -> val jj = (j + 1) % xs.size; Plane.segDist(x, y, xs[j], ys[j], xs[jj], ys[jj]) <= r }) return "lake" to a.name
            }
            return null
        }

        /** Inside (or within [r] of) a park or wood: the area, or null. */
        fun green(x: Double, y: Double, r: Double): Osm.Area? {
            tmp.clear(); pIdx.query(x - r, y - r, x + r, y + r, tmp)
            for (i in tmp) {
                val (xs, ys, a) = polys[i]
                val k = Osm.kind(a)
                if (k != Osm.Kind.PARK && k != Osm.Kind.WOOD) continue
                if (Plane.inside(x, y, xs, ys)) return a
            }
            if (r > 0) {
                tmp.clear(); treeIdx.query(x - r, y - r, x + r, y + r, tmp)
                if (tmp.count { hypot(treePts[it].first - x, treePts[it].second - y) <= r } >= 2) return TREES
            }
            return null
        }

        /** The park (not wood) containing the point, for names and opening hours. */
        fun park(x: Double, y: Double): Osm.Area? {
            tmp.clear(); pIdx.query(x, y, x, y, tmp)
            return tmp.map { polys[it] }.filter { Osm.kind(it.third) == Osm.Kind.PARK && Plane.inside(x, y, it.first, it.second) }
                .minByOrNull { (xs, ys, _) -> (xs.max() - xs.min()) * (ys.max() - ys.min()) }?.third
        }

        /** The busiest road within [r] m (0 none … 1 motorway). */
        fun traffic(x: Double, y: Double, r: Double): Double {
            tmp.clear(); rIdx.query(x - r, y - r, x + r, y + r, tmp)
            var t = 0.0
            for (i in tmp) { val s = roadSegs[i]; if (Plane.segDist(x, y, s[0], s[1], s[2], s[3]) <= r) t = max(t, Osm.traffic(roadHw[i])) }
            return t
        }

        /** On or beside a main street (tertiary to primary; motorways and trunk roads don't count) within [r] m. */
        fun main(x: Double, y: Double, r: Double): Boolean {
            tmp.clear(); rIdx.query(x - r, y - r, x + r, y + r, tmp)
            return tmp.any { i -> isMain(roadHw[i]) && roadSegs[i].let { s -> Plane.segDist(x, y, s[0], s[1], s[2], s[3]) <= r } }
        }

        fun ele(x: Double, y: Double, r: Double): Double? {
            tmp.clear(); eIdx.query(x - r, y - r, x + r, y + r, tmp)
            return tmp.map { ele[it] }.filter { hypot(it.first - x, it.second - y) <= r }.minByOrNull { hypot(it.first - x, it.second - y) }?.third
        }

        companion object { val TREES = Osm.Area(-1, emptyList(), mapOf("name" to "trees")) }
    }

    // ---------------------------------------------------------------- corridors

    /** A corridor: a set of trail edges in the walk graph, its name and length; [ring] when it is one closed loop. */
    class Corridor(val name: String?, val edges: IntArray, val nodes: IntArray, val length: Double, val ring: Boolean)

    /** Continuous chains of trail ways of [MIN_CORRIDOR_M] or more: named trails by name, unnamed ones by what connects. */
    fun corridors(g: RGraph, edgeOk: (Int) -> Boolean = { true }): List<Corridor> {
        val groups = HashMap<String, MutableList<Int>>()
        for (e in 0 until g.ea.size) {
            val w = g.eway[e]
            if (!Osm.isTrail(w) || !edgeOk(e)) continue
            val key = w.name?.lowercase() ?: ""
            groups.getOrPut(key) { ArrayList() }.add(e)
        }
        val out = ArrayList<Corridor>()
        for ((key, edges) in groups) {
            // connected components of this group's edges (union-find over nodes)
            val parent = HashMap<Int, Int>()
            fun find(a: Int): Int { var x = a; while (parent[x] != null && parent[x] != x) x = parent[x]!!; return x }
            for (e in edges) {
                val a = g.ea[e]; val b = g.eb[e]
                parent.putIfAbsent(a, a); parent.putIfAbsent(b, b)
                val ra = find(a); val rb = find(b)
                if (ra != rb) parent[ra] = rb
            }
            val comp = edges.groupBy { find(g.ea[it]) }
            for (ce in comp.values) {
                val len = ce.sumOf { g.elen[it] }
                if (len < MIN_CORRIDOR_M) continue
                val nodes = ce.flatMap { listOf(g.ea[it], g.eb[it]) }.distinct()
                val deg = HashMap<Int, Int>()
                for (e in ce) { deg.merge(g.ea[e], 1, Int::plus); deg.merge(g.eb[e], 1, Int::plus) }
                val ring = nodes.size == ce.size && deg.values.all { it == 2 }
                out += Corridor(if (key.isEmpty()) null else g.eway[ce.first()].name, ce.toIntArray(), nodes.toIntArray(), len, ring)
            }
        }
        return out
    }

    // ---------------------------------------------------------------- the whole search

    /** [inside]: the area to avoid that you stay in: nothing starts from the door then. */
    class Found(val picks: List<Pick>, val corridors: Int, val note: String?, val inside: String? = null)

    const val MAIN_DOOR = "door_main"
    fun isMain(hw: String?): Boolean = hw != null && Osm.traffic(hw) in 0.5..0.95

    /**
     * All candidates around [p].stay: every corridor within reach with its join point, access, out-and-back and numbers; plus one
     * "from the door" route on quiet streets. [nightAt] is the run's start (minute of day) and sunrise / sunset, for opening hours.
     */
    fun find(data: Osm.Data, p: Params, startMin: Int, sunrise: Int?, sunset: Int?): Found {
        val proj = RGeo.Proj(p.stay.lat, p.stay.lon)
        val walk = RGraph.build(proj, data.ways) { Osm.walkable(it) }
        val drive = RGraph.build(proj, data.ways) { Osm.drivable(it) }
        if (walk.size == 0) return Found(emptyList(), 0, "No paths or streets are mapped here")
        val f = Features(data, proj)
        val sx = 0.0; val sy = 0.0
        val start = walk.nearest(sx, sy, 400.0) ?: return Found(emptyList(), 0, "No mapped path or street within 400 m of this spot")
        val snapM = hypot(walk.xs[start], walk.ys[start])
        // areas to avoid: their streets and paths (and a block around) don't exist for any route or the way to it
        val zones = SafeAreas.Zones(p.avoid, proj)
        val no = BooleanArray(walk.ea.size) { e -> val a = walk.ea[e]; val b = walk.eb[e]; zones.crosses(walk.xs[a], walk.ys[a], walk.xs[b], walk.ys[b]) }
        val ok: (Int) -> Boolean = { !no[it] }
        val inside = zones.at(sx, sy)?.name
        val reach = reach(p.limits, p.speed)
        val walkMax = max(reach[Mode.RUN] ?: 0.0, reach[Mode.WALK] ?: 0.0) + 100
        val doorTarget = p.speed?.let { turnDistance(p.runMin, it, 0.0) } ?: 2000.0
        val wt = walk.dijkstra(start, max(walkMax, min(doorTarget * 1.3, 6000.0)), ok)
        val dStart = drive.nearest(sx, sy, 600.0)
        val dt = dStart?.let { drive.dijkstra(it, reach[Mode.DRIVE] ?: 0.0) }
        val dSnap = dStart?.let { hypot(drive.xs[it], drive.ys[it]) } ?: 0.0
        val tags = data.nodeTags
        val maxReach = (reach.values.maxOrNull() ?: 0.0) + 200
        val all = corridors(walk, ok).filter { c -> c.nodes.any { hypot(walk.xs[it], walk.ys[it]) <= maxReach } }
        val picks = ArrayList<Pick>()
        // paths that can only be too short for this run: the nearest few are enough for the "Too short" list
        val total = p.speed?.let { p.runMin * 60.0 * it }
        fun walkTo(c: Corridor): Double? = c.nodes.filter { wt.reached(it) }.minOfOrNull { wt.len[it] }
        val (tiny, fits) = if (total == null) emptyList<Corridor>() to all else all.partition { c ->
            val w = walkTo(c) ?: 0.0
            val left = total - if (p.limits.runInM != null && w <= p.limits.runInM && fitsRunThere(w, total)) 2 * w else 0.0
            c.length * (MAX_REPS + 0.1) < left / 2
        }
        for (c in fits + tiny.sortedBy { walkTo(it) ?: Double.MAX_VALUE }.take(MAX_SHORT)) runCatching { corridorPick(c, walk, drive, wt, dt, snapM, dSnap, f, p, tags, startMin, sunrise, sunset) }.getOrNull()?.let { picks += it }
        if (inside == null) for (main in listOf(false, true)) runCatching { doorPick(walk, start, snapM, f, p, tags, startMin, sunrise, sunset, ok, main) }.getOrNull()?.let { picks += it }
        // one per name: the nearer join wins
        val best = picks.groupBy { it.name.lowercase() }.values.map { l -> l.minBy { (if (it.tooShort) 1e6 else 0.0) + it.access.minutes * 10 - it.availM / 1000 } }
        return Found(best, all.size, if (inside != null) insideMessage(inside) else if (best.isEmpty()) emptyMessage(p.limits) else null, inside)
    }

    fun insideMessage(area: String) = "Where you stay is inside $area, which your trip note says to avoid: no runs from the door. Use the treadmill, or drive to a path."

    /** [Dark] over the way [nodes]. */
    private fun dark(g: RGraph, f: Features, nodes: List<Int>): Dark {
        var lit = 0.0; var main = 0.0; var park = 0.0; var tot = 0.0
        for (i in 0 until nodes.size - 1) {
            val e = g.edgeBetween(nodes[i], nodes[i + 1]); if (e < 0) continue
            val l = g.elen[e]; val w = g.eway[e]
            val x = (g.xs[nodes[i]] + g.xs[nodes[i + 1]]) / 2; val y = (g.ys[nodes[i]] + g.ys[nodes[i + 1]]) / 2
            val mn = isMain(w.hw) || (!Osm.isRoad(w) && f.main(x, y, 25.0))
            tot += l
            if (mn) main += l
            if (Osm.lit(w.tags) ?: mn) lit += l
            if (!isMain(w.hw) && f.park(x, y) != null) park += l
        }
        return if (tot <= 0) Dark(0.0, 0.0, 0.0) else Dark(lit / tot, main / tot, park / tot)
    }

    /** Paths kept for the "Too short for this run" list. */
    const val MAX_SHORT = 8

    /** Running [m] there and back leaves at least a fifth of the run for the path. */
    fun fitsRunThere(m: Double, totalM: Double): Boolean = 2 * m <= 0.8 * totalM

    /** "No path within 2 mi is long enough for 1h00." */
    fun shortMessage(limits: Limits, runMin: Int): String =
        "No path ${limits.runInM?.let { "within ${RGeo.mi(it)}" } ?: "near here"} is long enough for ${PlanCalc.dur(runMin)}."

    /** The line through [nodes], cut at [m] metres. */
    private fun cut(g: RGraph, nodes: List<Int>, m: Double): List<LL> {
        val out = arrayListOf(g.ll(nodes[0]))
        var d = 0.0
        for (k in 1 until nodes.size) {
            val a = nodes[k - 1]; val b = nodes[k]
            val s = hypot(g.xs[a] - g.xs[b], g.ys[a] - g.ys[b])
            if (d + s >= m && s > 0) {
                val f = ((m - d) / s).coerceIn(0.0, 1.0)
                out += LL(g.lat[a] + (g.lat[b] - g.lat[a]) * f, g.lon[a] + (g.lon[b] - g.lon[a]) * f)
                return out
            }
            d += s; out += g.ll(b)
        }
        return out
    }

    private fun corridorPick(
        c: Corridor, g: RGraph, drive: RGraph, wt: RGraph.Tree, dt: RGraph.Tree?, snapM: Double, dSnap: Double, f: Features,
        p: Params, tags: Map<Long, Map<String, String>>, startMin: Int, sunrise: Int?, sunset: Int?,
    ): Pick? {
        // join on foot: the corridor node nearest along the walk graph
        val jw = c.nodes.filter { wt.reached(it) }.minByOrNull { wt.len[it] }
        val walkM = jw?.let { wt.len[it] + snapM }
        // join by car: corridor node nearest a road node, the shortest drive
        var jd: Int? = null; var driveM: Double? = null
        if (dt != null && p.limits.drive != null) {
            for ((i, n) in c.nodes.withIndex()) {
                if (i % 3 != 0) continue
                val dn = drive.nearest(g.xs[n], g.ys[n], 250.0) { dt.reached(it) } ?: continue
                val m = dt.len[dn] + dSnap + hypot(drive.xs[dn] - g.xs[n], drive.ys[dn] - g.ys[n]) * 1.3
                if (driveM == null || m < driveM) { driveM = m; jd = n }
            }
        }
        // running there must leave something of the run for the path; else it's a walk or a drive
        val lim = if (p.speed != null && walkM != null && !fitsRunThere(walkM, p.runMin * 60.0 * p.speed)) p.limits.copy(runInM = null) else p.limits
        val choice = chooseAccess(walkM, driveM, lim, p.speed) ?: return null
        val (mode, accM) = choice.first
        val join = if (mode == Mode.DRIVE) jd!! else jw!!
        val accPath = if (mode == Mode.DRIVE) listOf(p.stay, g.ll(join)) else listOf(p.stay) + g.path(wt, join).map { g.ll(it) }
        val access = Access(mode, minutes(mode, accM, p.speed), accM, accPath)
        val alt = choice.second?.let { (m2, d2) -> Access(m2, minutes(m2, d2, p.speed), d2, emptyList()) }
        // along the corridor from the join point
        val inC = BooleanArray(g.ea.size); c.edges.forEach { inC[it] = true }
        val ct = g.dijkstra(join, Double.MAX_VALUE / 4, edgeOk = { inC[it] })
        val avail = c.nodes.filter { ct.reached(it) }.maxOf { ct.len[it] }
        val runInM = if (mode == Mode.RUN || mode == Mode.DOOR) accM else 0.0
        val target = p.speed?.let { turnDistance(p.runMin, it, runInM) }
        val kind: Kind
        val trailNodes: List<Int>
        val outM: Double
        val reps: Int
        if (c.ring && target != null && c.length <= target * 2.4) {
            kind = Kind.LOOP
            trailNodes = ringFrom(g, c, join)
            outM = c.length
            reps = shape(true, c.length, target).reps
        } else {
            kind = Kind.OUT_BACK
            val sh = target?.let { shape(false, avail, it) }
            reps = sh?.reps ?: 1
            outM = sh?.outM ?: min(avail, 2500.0)
            // the first point of the path at or past the turn; the line is cut at the turn itself
            val turn = c.nodes.filter { ct.reached(it) && ct.len[it] >= outM - 0.5 }.minBy { ct.len[it] }
            trailNodes = g.path(ct, turn)
        }
        val trail = if (kind == Kind.LOOP) trailNodes.map { g.ll(it) } else cut(g, trailNodes, outM)
        if (trail.size < 2) return null
        val fullPath = (if (mode == Mode.RUN) g.path(wt, join) else emptyList()) + trailNodes.drop(if (mode == Mode.RUN) 1 else 0)
        val cr = crossings(g, fullPath, tags)
        val m = measure(f, g, trailNodes, startMin, sunrise, sunset)
        val name = c.name ?: m.place
        return Pick(
            id = "c" + g.ids[c.nodes.min()], name = name, kind = kind, access = access, alt = alt, join = g.ll(join),
            joinWhere = joinWhere(g, f, join), trail = trail, turn = trail.last(), outM = outM,
            availM = if (kind == Kind.LOOP) c.length else avail, corridorM = c.length, crossings = cr,
            water = m.water, waterFrac = m.waterFrac, greenFrac = m.greenFrac, litFrac = m.lit, unlitFrac = m.unlit,
            trafficIdx = m.traffic, closed = m.closed, amenities = amenities(f, g, trailNodes), gainM = m.gain, surface = m.surface, reps = reps,
            dark = dark(g, f, fullPath),
        )
    }

    /** Round a closed ring from [start]. */
    private fun ringFrom(g: RGraph, c: Corridor, start: Int): List<Int> {
        val inC = HashSet<Int>(); c.edges.forEach { inC += it }
        val out = arrayListOf(start)
        var prevE = -1; var n = start
        while (true) {
            val e = g.adj[n].firstOrNull { it in inC && it != prevE } ?: break
            n = g.other(e, n); prevE = e
            out += n
            if (n == start || out.size > c.nodes.size + 2) break
        }
        return out
    }

    private fun doorPick(g: RGraph, start: Int, snapM: Double, f: Features, p: Params, tags: Map<Long, Map<String, String>>, startMin: Int, sunrise: Int?, sunset: Int?,
                         edgeOk: (Int) -> Boolean, main: Boolean): Pick? {
        val speed = p.speed ?: return null
        val target = turnDistance(p.runMin, speed, 0.0)
        // quiet streets first: busy roads cost more
        val t = if (!main) g.dijkstra(start, target * 3, edgeOk, weight = { e -> g.elen[e] * (1 + 4 * Osm.traffic(g.eway[e].hw)) })
        // for the dark: lit main streets first; back streets, unlit ways and park paths cost more
        else g.dijkstra(start, target * 4, edgeOk, weight = { e ->
            val w = g.eway[e]; val mn = isMain(w.hw) || (!Osm.isRoad(w) && f.main((g.xs[g.ea[e]] + g.xs[g.eb[e]]) / 2, (g.ys[g.ea[e]] + g.ys[g.eb[e]]) / 2, 25.0))
            g.elen[e] * (1 + (if (mn) 0 else 3) + (if (Osm.lit(w.tags) ?: mn) 0 else 2))
        })
        // once out and back; where the streets known around you don't go that far, a shorter one 2 or 3 times
        var reps = 1; var turn = -1
        while (turn < 0) {
            if (reps > MAX_REPS) return null
            val one = target / reps
            fun best(from: Double, to: Double) = (0 until g.size).filter { t.reached(it) && t.len[it] in from..to }.minByOrNull { t.cost[it] / t.len[it] }
            turn = best(one, one * 1.15) ?: best(one * 0.85, one) ?: -1
            if (turn < 0) reps++
        }
        val all = g.path(t, turn)
        if (all.size < 2) return null
        // turn at the run's own distance, not at the corner past it
        val outM = min(target / reps, t.len[turn])
        val nodes = all.take(all.indexOfFirst { t.len[it] >= outM - 0.5 }.let { if (it < 1) all.size else it + 1 })
        val trail = cut(g, nodes, outM)
        val m = measure(f, g, nodes, startMin, sunrise, sunset)
        return Pick(
            id = if (main) MAIN_DOOR else "door", dark = dark(g, f, nodes), name = (if (main) "Main streets from the door" else "From the door") + (m.place.takeIf { !it.startsWith("Unnamed") }?.let { " · $it" } ?: ""), kind = Kind.DOOR,
            access = Access(Mode.DOOR, 0, snapM, listOf(p.stay, g.ll(start))), alt = null, join = g.ll(start), joinWhere = null,
            trail = trail, turn = trail.last(), outM = outM, availM = t.len[turn], corridorM = t.len[turn], reps = reps,
            crossings = crossings(g, nodes, tags), water = m.water, waterFrac = m.waterFrac, greenFrac = m.greenFrac,
            litFrac = m.lit, unlitFrac = m.unlit, trafficIdx = m.traffic, closed = m.closed, amenities = amenities(f, g, nodes), gainM = m.gain, surface = m.surface,
        )
    }

    private class Measured(val water: String?, val waterFrac: Double, val greenFrac: Double, val lit: Double, val unlit: Double,
                           val traffic: Double, val closed: Boolean, val gain: Double?, val place: String, val surface: String?)

    private fun measure(f: Features, g: RGraph, nodes: List<Int>, startMin: Int, sunrise: Int?, sunset: Int?): Measured {
        val pts = nodes.map { g.xs[it] to g.ys[it] }
        val s = RouteShade.resample(pts, 20.0)
        var nWater = 0; var nGreen = 0
        val kinds = HashMap<String, Int>(); val names = HashMap<String, Int>()
        var traffic = 0.0
        val parks = HashMap<Osm.Area, Int>()
        val eles = ArrayList<Double>()
        for ((x, y, _) in s) {
            f.water(x, y, 60.0)?.let { (k, nm) -> nWater++; kinds.merge(k, 1, Int::plus); nm?.let { names.merge(it, 1, Int::plus) } }
            val gr = f.green(x, y, 25.0)
            if (gr != null) nGreen++
            f.park(x, y)?.let { parks.merge(it, 1, Int::plus) }
            traffic += f.traffic(x, y, 25.0)
            f.ele(x, y, 150.0)?.let { if (eles.isEmpty() || eles.last() != it) eles += it }
        }
        val n = s.size.coerceAtLeast(1)
        // lit / unlit / surface, length-weighted over the edges
        var litL = 0.0; var unlitL = 0.0; var tot = 0.0
        val surf = HashMap<String, Double>()
        var closed = false
        for (i in 0 until nodes.size - 1) {
            val e = g.edgeBetween(nodes[i], nodes[i + 1]); if (e < 0) continue
            val w = g.eway[e]; val l = g.elen[e]
            tot += l
            when (Osm.lit(w.tags)) { true -> litL += l; false -> unlitL += l; null -> if (Osm.isRoad(w)) litL += l }
            w.tags["surface"]?.let { surf.merge(it, l, Double::plus) }
            if (Osm.openAt(w.tags["opening_hours"], startMin, sunrise, sunset) == false) closed = true
            if (w.tags["access"] in setOf("no", "private") && w.tags["foot"] !in setOf("yes", "designated", "permissive")) closed = true
        }
        val mainPark = parks.maxByOrNull { it.value }?.takeIf { it.value >= n / 2 }?.key
        if (mainPark != null) {
            if (Osm.openAt(mainPark.tags["opening_hours"], startMin, sunrise, sunset) == false) closed = true
            if (mainPark.tags["access"] in setOf("no", "private")) closed = true
        }
        val water = kinds.maxByOrNull { it.value }?.key?.let { k -> when (k) { "stream", "brook", "drain", "ditch" -> "creek"; "river" -> "river"; "canal" -> "canal"; else -> "lake" } }
        val gain = if (eles.size >= 2) eles.zipWithNext().sumOf { (a, b) -> max(0.0, b - a) } else null
        val place = when {
            mainPark?.name != null -> "Paths in ${mainPark.name}"
            names.isNotEmpty() -> "Path along ${names.maxBy { it.value }.key}"
            else -> "Unnamed path"
        }
        return Measured(
            water.takeIf { nWater >= n * 0.3 }, nWater.toDouble() / n, nGreen.toDouble() / n,
            if (tot > 0) litL / tot else 0.0, if (tot > 0) unlitL / tot else 0.0, traffic / n, closed, gain, place,
            surf.maxByOrNull { it.value }?.key,
        )
    }

    private fun joinWhere(g: RGraph, f: Features, n: Int): String? {
        f.park(g.xs[n], g.ys[n])?.name?.let { return it }
        return g.adj[n].map { g.eway[it] }.firstOrNull { Osm.isRoad(it) && it.name != null }?.name
    }

    private fun amenities(f: Features, g: RGraph, nodes: List<Int>): List<Amenity> {
        val pts = RouteShade.resample(nodes.map { g.xs[it] to g.ys[it] }, 20.0)
        val out = ArrayList<Amenity>()
        for ((k, ll) in f.amen) {
            val x = g.proj.x(ll.lon); val y = g.proj.y(ll.lat)
            val near = pts.minByOrNull { hypot(it.first - x, it.second - y) } ?: continue
            if (hypot(near.first - x, near.second - y) <= 60) out += Amenity(k, ll, near.third)
        }
        return out.sortedBy { it.alongM }
    }

    // ---------------------------------------------------------------- popularity (Strava segments)

    /** A running segment: its points and how many athletes ran it. */
    class Segment(val id: Long, val name: String, val pts: List<LL>, val athletes: Int, val efforts: Int)

    /** Sets each pick's popularity to the athletes of the segments overlapping its trail (half or more of the segment within 30 m). */
    fun popularity(picks: List<Pick>, segs: List<Segment>) {
        for (pk in picks) {
            val proj = RGeo.Proj(pk.join.lat, pk.join.lon)
            val idx = GridIndex(40.0)
            val lines = (pk.trail.zipWithNext() + pk.access.path.takeIf { pk.kind == Kind.DOOR }.orEmpty().zipWithNext()).map { (a, b) ->
                doubleArrayOf(proj.x(a.lon), proj.y(a.lat), proj.x(b.lon), proj.y(b.lat))
            }
            lines.forEachIndexed { i, s -> idx.add(i, min(s[0], s[2]), min(s[1], s[3]), max(s[0], s[2]), max(s[1], s[3])) }
            var athletes = 0; var n = 0
            val tmp = ArrayList<Int>()
            for (sg in segs) {
                if (sg.pts.isEmpty()) continue
                val hit = sg.pts.count { q ->
                    val x = proj.x(q.lon); val y = proj.y(q.lat)
                    tmp.clear(); idx.query(x - 30, y - 30, x + 30, y + 30, tmp)
                    tmp.any { val s = lines[it]; Plane.segDist(x, y, s[0], s[1], s[2], s[3]) <= 30 }
                }
                if (hit * 2 >= sg.pts.size) { athletes += sg.athletes; n++ }
            }
            pk.popularity = athletes; pk.segments = n
        }
    }

    // ---------------------------------------------------------------- ranking

    enum class Crit(val word: String) {
        SHADE("shade"), NATURE("nature"), OUT_BACK("out & back"), CROSSINGS("crossings"),
        LIT("lit"), POPULAR("popular"), TRAFFIC("traffic");

        companion object {
            val DAY = listOf(SHADE, NATURE, OUT_BACK, CROSSINGS)
            val NIGHT = listOf(LIT, POPULAR, CROSSINGS, TRAFFIC)
        }
    }

    private val WEIGHTS = listOf(0.4, 0.3, 0.2, 0.1)

    class Ranked<T>(val picks: List<T>, val excluded: List<Pair<T, String>>)

    /**
     * Ranks by [order] (first counts most: 40 / 30 / 20 / 10 %). Day: shade (counting less under heavy cloud, [cloudy]), nature,
     * out & back, few crossings. Night: lit fraction, popularity, crossings, traffic. At night, parks closed by opening_hours or access,
     * unlit trails (under half the way lit), and routes nobody runs (no popularity when popularity data exists) are left out.
     */
    fun <T> rank(items: List<T>, metrics: (T) -> Metrics, order: List<Crit>, night: Boolean, cloudy: Boolean, popularityKnown: Boolean): Ranked<T> {
        val excluded = ArrayList<Pair<T, String>>()
        val keep = items.filter { t ->
            val why = if (night) nightWhy(metrics(t), popularityKnown) else null
            if (why != null) excluded += t to why
            why == null
        }
        val score = scorer(keep, metrics, order, cloudy, popularityKnown)
        return Ranked(keep.sortedByDescending { score(metrics(it)) }, excluded)
    }

    /** Why a route is left out in the dark (closed, unlit, a park, back streets, nobody runs it), or null. */
    fun nightWhy(m: Metrics, popularityKnown: Boolean): String? = when {
        m.closed -> "closed after dark"
        (m.dark?.lit ?: m.lit) < if (m.dark != null) 0.7 else 0.5 -> "unlit"
        (m.dark?.park ?: 0.0) >= 0.25 -> "through a park"
        (m.dark?.main ?: 1.0) < 0.6 -> "quiet back streets"
        popularityKnown && (m.popularity ?: 0) == 0 -> "no recent runners"
        else -> null
    }

    /** The score of [order] (40 / 30 / 20 / 10 %) over [keep], 0..1 less a little per minute of access and for the share spent getting there. */
    private fun <T> scorer(keep: List<T>, metrics: (T) -> Metrics, order: List<Crit>, cloudy: Boolean, popularityKnown: Boolean): (Metrics) -> Double {
        val maxPop = keep.maxOfOrNull { metrics(it).popularity ?: 0 }?.coerceAtLeast(1) ?: 1
        val crits = order.filter { it != Crit.POPULAR || popularityKnown }
        val w = crits.mapIndexed { _, c -> c to (WEIGHTS.getOrElse(order.indexOf(c)) { 0.05 } * if (c == Crit.SHADE && cloudy) 0.3 else 1.0) }.toMap()
        val wsum = w.values.sum().coerceAtLeast(1e-9)
        return { m ->
            var s = 0.0
            for ((c, wt) in w) s += wt * when (c) {
                Crit.SHADE -> m.shade
                Crit.NATURE -> m.nature
                Crit.OUT_BACK -> m.outBack
                Crit.CROSSINGS -> 1.0 / (1.0 + m.crossings / 2.0)
                Crit.LIT -> m.lit
                Crit.POPULAR -> (m.popularity ?: 0).toDouble() / maxPop
                Crit.TRAFFIC -> 1.0 - m.traffic
            }
            s / wsum - 0.002 * m.accessMin - 0.2 * (1.0 - m.nice)
        }
    }

    /** A pick ranked for any time of day: its day score, its night score (null when it is left out in the dark, with why). */
    class Blended<T>(val item: T, val day: Double, val night: Double?, val nightWhy: String?) {
        val score: Double get() = 0.5 * day + 0.5 * (night ?: 0.0)
    }

    /**
     * "All times": every pick scored by the day order and the night order and ranked on the average, so the top ones are good whenever
     * you go; a route left out at night (closed, unlit) scores 0 for the night half.
     */
    fun <T> blend(items: List<T>, metrics: (T) -> Metrics, dayOrder: List<Crit>, nightOrder: List<Crit>, cloudy: Boolean, popularityKnown: Boolean): List<Blended<T>> {
        val dayF = scorer(items, metrics, dayOrder, cloudy, popularityKnown)
        val nightKeep = items.filter { nightWhy(metrics(it), popularityKnown) == null }
        val nightF = scorer(nightKeep, metrics, nightOrder, false, popularityKnown)
        return items.map { t ->
            val m = metrics(t)
            val why = nightWhy(m, popularityKnown)
            Blended(t, dayF(m), if (why == null) nightF(m) else null, why)
        }.sortedByDescending { it.score }
    }

    /** "shaded until 10:00", "shaded from 15:00", "shaded all day" or "little shade" from shade by start hour (06–18); null when unknown. */
    fun shadeSpan(byHour: Map<Int, Double>?): String? {
        val hours = (6..18).filter { byHour?.get(it) != null }
        if (hours.isEmpty()) return null
        val shaded = hours.filter { (byHour!![it] ?: 0.0) >= 0.6 }
        if (shaded.isEmpty()) return "little shade"
        if (shaded.size == hours.size) return "shaded all day"
        val first = shaded.first()
        if (first <= hours.first() + 2) {
            var end = first
            while (end + 1 in shaded) end++
            return "shaded until ${RGeo.hhmm((end + 1) * 60)}"
        }
        return "shaded from ${RGeo.hhmm(first * 60)}"
    }

    /** The "when" tags of an All-times pick: "best by day · shaded until 10:00", "OK at night · lit" or "day only · unlit". */
    fun whenTags(b: Blended<*>, litFrac: Double, byHour: Map<Int, Double>?): List<String> {
        val out = ArrayList<String>()
        val span = shadeSpan(byHour)
        val dayBest = b.night == null || b.day >= b.night - 0.02
        if (dayBest) out += "best by day" + (span?.let { " · $it" } ?: "")
        else out += "best at night"
        if (b.night != null) out += "OK at night · " + if (litFrac >= 0.8) "lit" else "partly lit"
        else out += "day only · ${b.nightWhy ?: "dark"}"
        if (!dayBest && span != null) out += "by day: $span"
        return out
    }

    /** Day or night for a run starting at [startMs]: dark (before sunrise or after sunset) at the start. */
    fun isNight(startMs: Long, lat: Double, lon: Double): Boolean = SolarPos.dark(startMs, lat, lon)
}
