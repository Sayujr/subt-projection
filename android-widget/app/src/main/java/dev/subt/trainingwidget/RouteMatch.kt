package dev.subt.trainingwidget

import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min

/**
 * A route laid over OSM data (pure): each point gets the way it runs on (surface, road safety, lights, name), and the things along it
 * (water, toilets, crossings, peaks, parks with opening hours). Works for any route: finder picks, GPX files, Strava routes.
 */
object RouteMatch {
    /** Ways farther than this from a point don't count as what it runs on. */
    const val SNAP_M = 22.0

    class Result(
        val pts: List<RPoint>,
        val along: List<Along>,
        /** opening_hours of the parks (and ways) the route goes through: (name, hours). */
        val hours: List<Pair<String, String>>,
        val peaks: List<Along>,
    )

    /** The route as points every [RouteProfile.STEP_M] m, with heights from [ele] (one per input point) when given. */
    fun points(src: List<LL>, ele: List<Double?>? = null): List<RPoint> {
        val rs = RouteProfile.resample(src)
        if (ele == null || ele.none { it != null } || ele.size != src.size) return rs.map { (ll, d) -> RPoint(ll.lat, ll.lon, d) }
        // heights of the source points, by distance along
        val cum = DoubleArray(src.size)
        for (k in 1 until src.size) cum[k] = cum[k - 1] + RGeo.dist(src[k - 1].lat, src[k - 1].lon, src[k].lat, src[k].lon)
        var j = 0
        return rs.map { (ll, d) ->
            while (j < src.size - 2 && cum[j + 1] < d) j++
            val a = ele[j]; val b = ele.getOrNull(j + 1)
            val span = (cum.getOrElse(j + 1) { cum[j] } - cum[j])
            val e = if (a != null && b != null && span > 0) a + (b - a) * ((d - cum[j]) / span).coerceIn(0.0, 1.0) else a ?: b
            RPoint(ll.lat, ll.lon, d, e)
        }
    }

    /**
     * Lays [pts] over [data]: the nearest walkable way within [SNAP_M] m (keeping the previous way while it is about as near, so a
     * route on a street doesn't flicker onto a sidewalk beside it), then what is near the route.
     */
    fun match(pts: List<RPoint>, data: Osm.Data): Result {
        if (pts.isEmpty()) return Result(pts, emptyList(), emptyList(), emptyList())
        val proj = RGeo.Proj(pts[0].lat, pts[0].lon)
        val segs = ArrayList<DoubleArray>(); val segWay = ArrayList<Osm.Way>()
        val idx = GridIndex(40.0)
        for (w in data.ways) {
            if (w.hw == null) continue
            for (k in 0 until w.lat.size - 1) {
                val s = doubleArrayOf(proj.x(w.lon[k]), proj.y(w.lat[k]), proj.x(w.lon[k + 1]), proj.y(w.lat[k + 1]))
                idx.add(segs.size, min(s[0], s[2]), min(s[1], s[3]), max(s[0], s[2]), max(s[1], s[3]))
                segs += s; segWay += w
            }
        }
        val tmp = ArrayList<Int>()
        var prev: Osm.Way? = null
        for (p in pts) {
            val x = proj.x(p.lon); val y = proj.y(p.lat)
            tmp.clear(); idx.query(x - SNAP_M, y - SNAP_M, x + SNAP_M, y + SNAP_M, tmp)
            var best: Osm.Way? = null; var bd = SNAP_M; var prevD = Double.MAX_VALUE
            for (i in tmp) {
                val s = segs[i]
                val dd = Plane.segDist(x, y, s[0], s[1], s[2], s[3])
                if (segWay[i] === prev) prevD = min(prevD, dd)
                if (dd < bd) { bd = dd; best = segWay[i] }
            }
            val w = if (prev != null && prevD <= SNAP_M && prevD - bd < 6.0) prev else best
            prev = w
            if (w == null) { p.surface = Surface.UNKNOWN; p.safety = Safety.OFFROAD; continue }
            p.surface = RouteTags.surface(w.tags); p.rawSurface = w.tags["surface"]
            p.safety = RouteTags.safety(w.tags)
            p.lit = Osm.lit(w.tags)
            p.wayName = w.name
        }
        return Result(pts, nearby(pts, data, proj), hours(pts, data, proj), peaks(pts, data, proj))
    }

    /** The point of [pts] nearest (x, y) in [proj], within [r] m: its distance along, or null. */
    private fun alongOf(pts: List<RPoint>, xs: DoubleArray, ys: DoubleArray, x: Double, y: Double, r: Double): Double? {
        var bd = r; var at: Double? = null
        for (k in pts.indices) { val d = hypot(xs[k] - x, ys[k] - y); if (d <= bd) { bd = d; at = pts[k].d } }
        return at
    }

    private fun nearby(pts: List<RPoint>, data: Osm.Data, proj: RGeo.Proj): List<Along> {
        val xs = DoubleArray(pts.size) { proj.x(pts[it].lon) }; val ys = DoubleArray(pts.size) { proj.y(pts[it].lat) }
        val bx0 = xs.min() - 80; val bx1 = xs.max() + 80; val by0 = ys.min() - 80; val by1 = ys.max() + 80
        val out = ArrayList<Along>()
        for (n in data.nodes) {
            val x = proj.x(n.lon); val y = proj.y(n.lat)
            if (x !in bx0..bx1 || y !in by0..by1) continue
            val t = n.tags
            when {
                t["amenity"] == "drinking_water" -> alongOf(pts, xs, ys, x, y, 60.0)?.let { out += Along(it, "water", "water") }
                t["amenity"] == "toilets" -> alongOf(pts, xs, ys, x, y, 60.0)?.let { out += Along(it, "toilets", "WC") }
                t["highway"] == "crossing" || t["highway"] == "traffic_signals" ->
                    alongOf(pts, xs, ys, x, y, 12.0)?.let { out += Along(it, "crossing", if (Osm.isSignal(t)) "crossing (signals)" else "crossing") }
            }
        }
        // one per kind within 40 m (an out-and-back passes everything twice: both kept, they are at different distances)
        val kept = ArrayList<Along>()
        for (a in out.sortedBy { it.d }) if (kept.none { it.kind == a.kind && kotlin.math.abs(it.d - a.d) < 40 }) kept += a
        return kept
    }

    private fun peaks(pts: List<RPoint>, data: Osm.Data, proj: RGeo.Proj): List<Along> {
        val xs = DoubleArray(pts.size) { proj.x(pts[it].lon) }; val ys = DoubleArray(pts.size) { proj.y(pts[it].lat) }
        return data.nodes.filter { it.tags["natural"] == "peak" }.mapNotNull { n ->
            alongOf(pts, xs, ys, proj.x(n.lon), proj.y(n.lat), 80.0)?.let { Along(it, "peak", n.tags["name"]?.let { nm -> "▲ $nm" } ?: "▲ summit") }
        }.sortedBy { it.d }
    }

    /** opening_hours of the parks the route runs through (a third of a park's points or 300 m), and of ways on it. */
    private fun hours(pts: List<RPoint>, data: Osm.Data, proj: RGeo.Proj): List<Pair<String, String>> {
        val out = LinkedHashMap<String, String>()
        val step = max(1, pts.size / 150)
        for (a in data.areas) {
            val oh = a.tags["opening_hours"] ?: continue
            if (Osm.kind(a) != Osm.Kind.PARK && Osm.kind(a) != Osm.Kind.WOOD) continue
            var hits = 0
            for ((la, lo) in a.rings) {
                val xs = DoubleArray(lo.size) { proj.x(lo[it]) }; val ys = DoubleArray(la.size) { proj.y(la[it]) }
                for (k in pts.indices step step) if (Plane.inside(proj.x(pts[k].lon), proj.y(pts[k].lat), xs, ys)) hits++
            }
            if (hits * step >= 15) out[a.name ?: "Park"] = oh
        }
        return out.entries.map { it.key to it.value }
    }
}

/** The Overpass query for a route's map (built here so the tests can check nothing more precise than 3 decimals leaves the phone). */
object RouteMapReq {
    /** Buildings (for shade) only when the box is small, so a long route doesn't download a whole city. */
    const val BUILDINGS_MAX_KM2 = 6.0

    fun areaKm2(b: RGeo.BBox): Double = RGeo.dist(b.s, b.w, b.s, b.e) * RGeo.dist(b.s, b.w, b.n, b.w) / 1e6

    /** Streets and paths (with sidewalk / shoulder / surface / lit tags), water, parks, woods, water taps, WCs, crossings, lamps, peaks, trees. */
    fun query(b: RGeo.BBox): String {
        val s = b.overpass()
        return "[out:json][timeout:${RouteReq.OVERPASS_TIMEOUT_S}];(" +
            "way[\"highway\"]($s);" +
            "way[\"waterway\"~\"^(river|stream|canal)$\"]($s);" +
            "way[\"natural\"~\"^(water|wood|tree_row)$\"]($s);relation[\"natural\"~\"^(water|wood)$\"]($s);" +
            "way[\"landuse\"=\"forest\"]($s);relation[\"landuse\"=\"forest\"]($s);" +
            "way[\"leisure\"~\"^(park|nature_reserve|garden)$\"]($s);relation[\"leisure\"~\"^(park|nature_reserve)$\"]($s);" +
            "node[\"amenity\"~\"^(drinking_water|toilets)$\"]($s);" +
            "node[\"highway\"~\"^(traffic_signals|crossing|street_lamp)$\"]($s);" +
            "node[\"natural\"~\"^(peak|tree)$\"]($s);" +
            (if (areaKm2(b) <= BUILDINGS_MAX_KM2) "way[\"building\"]($s);" else "") +
            ");out body geom qt;"
    }
}
