package dev.subt.trainingwidget

import org.json.JSONArray
import org.json.JSONObject
import kotlin.math.abs
import kotlin.math.cos

/** What helps you find your way on the route map: area names, landmarks, mile marks, the first direction and the places you pass. Pure. */
object MapPlaces {
    enum class Kind(val icon: String, val rank: Int) {
        AREA("", 0), STADIUM("🏟", 1), STATION("🚆", 1), CIVIC("🏛", 1), SIGHT("★", 2), CAMPUS("🎓", 2), HOSPITAL("🏥", 3)
    }

    /** [known]: it has a Wikipedia or Wikidata entry, so it is likely one people recognise. */
    class Place(val name: String, val kind: Kind, val lat: Double, val lon: Double, val known: Boolean)

    /** Names of parts of town and well-known buildings in the map's box; centres only, so the answer is small. */
    fun query(b: RGeo.BBox): String {
        val s = b.overpass()
        return "[out:json][timeout:${RouteReq.OVERPASS_TIMEOUT_S}];(" +
            "node[\"place\"~\"^(suburb|neighbourhood|quarter|village|hamlet)$\"][\"name\"]($s);" +
            "nwr[\"leisure\"=\"stadium\"][\"name\"]($s);" +
            "nwr[\"railway\"=\"station\"][\"name\"]($s);" +
            "nwr[\"amenity\"~\"^(townhall|university|college|hospital)$\"][\"name\"]($s);" +
            "nwr[\"tourism\"~\"^(museum|attraction)$\"][\"name\"][\"wikidata\"]($s);" +
            ");out center tags qt 400;"
    }

    fun parse(json: String): List<Place> {
        val els = JSONObject(json).optJSONArray("elements") ?: JSONArray()
        val out = ArrayList<Place>()
        for (i in 0 until els.length()) {
            val e = els.optJSONObject(i) ?: continue
            val t = e.optJSONObject("tags") ?: continue
            val at = if (e.has("lat")) e else e.optJSONObject("center") ?: continue
            val name = t.optString("name").trim().ifEmpty { null } ?: continue
            val k = when {
                t.has("place") -> Kind.AREA
                t.optString("leisure") == "stadium" -> Kind.STADIUM
                t.optString("railway") == "station" -> Kind.STATION
                t.optString("amenity") == "townhall" -> Kind.CIVIC
                t.optString("amenity") == "hospital" -> Kind.HOSPITAL
                t.optString("amenity") in setOf("university", "college") -> Kind.CAMPUS
                t.has("tourism") -> Kind.SIGHT
                else -> continue
            }
            out += Place(name, k, at.optDouble("lat"), at.optDouble("lon"), t.has("wikidata") || t.has("wikipedia"))
        }
        // a station is often mapped more than once: each name once per half mile
        val keep = ArrayList<Place>()
        for (p in out.sortedWith(compareBy({ it.kind.rank }, { !it.known }))) if (keep.none { it.name == p.name && RGeo.dist(it.lat, it.lon, p.lat, p.lon) < 800 }) keep += p
        return keep
    }

    /** The way out only: up to the turnaround of an out-and-back. */
    fun outward(pts: List<RPoint>, turnM: Double?): List<RPoint> = if (turnM == null) pts else pts.filter { it.d <= turnM + 1 }

    /** Each whole mile on the way out, at least 0.15 mi before its end. */
    fun miles(pts: List<RPoint>, turnM: Double?): List<Pair<Int, RPoint>> {
        val o = outward(pts, turnM); val end = o.lastOrNull()?.d ?: return emptyList()
        return (1..200).map { it to it * RGeo.M_PER_MI }.takeWhile { it.second < end - 0.15 * RGeo.M_PER_MI }.map { (n, m) -> n to o.first { it.d >= m } }
    }

    private val WINDS = listOf("north", "north-east", "east", "south-east", "south", "south-west", "west", "north-west")
    fun wind(deg: Double): String = WINDS[(((deg % 360 + 360) % 360 + 22.5) / 45).toInt() % 8]

    /** The way the first 120 m go. */
    fun heading(pts: List<RPoint>): Double? {
        val a = pts.firstOrNull() ?: return null
        val b = pts.firstOrNull { it.d >= 120 } ?: pts.last()
        if (b.d < 20) return null
        return (RouteProfile.bearing(LL(a.lat, a.lon), LL(b.lat, b.lon)) + 360) % 360
    }

    /** "Start: head north on Mill Road", then "Town Hall on your left · turn right in 0.2 mi"; null without a direction. */
    fun start(pts: List<RPoint>, along: List<Along>, places: List<Place>): Pair<String, String?>? {
        val h = heading(pts) ?: return null
        val a = pts.first()
        val street = pts.takeWhile { it.d <= 120 }.mapNotNull { it.wayName }.groupingBy { it }.eachCount().maxByOrNull { it.value }?.key
        val mark = places.filter { it.kind != Kind.AREA }.map { it to RGeo.dist(a.lat, a.lon, it.lat, it.lon) }.filter { it.second in 40.0..700.0 }
            .minByOrNull { (p, d) -> d * (if (p.known) 1.0 else 2.0) }?.first?.let { p ->
                var r = RouteProfile.bearing(LL(a.lat, a.lon), LL(p.lat, p.lon)) - h
                while (r > 180) r -= 360; while (r < -180) r += 360
                p.name + when { abs(r) <= 30 -> " ahead"; abs(r) >= 150 -> " behind you"; r < 0 -> " on your left"; else -> " on your right" }
            }
        val turn = along.firstOrNull { it.kind == "turn" && it.d in 60.0..3000.0 }?.let { "${it.text} in ${RouteProfile.mi(it.d)}" }
        return ("Start: head ${wind(h)}" + (street?.let { " on $it" } ?: "")) to listOfNotNull(mark, turn).joinToString(" · ").ifEmpty { null }
    }

    /** One place you pass, for the strip under the map. */
    data class Stop(val d: Double, val icon: String, val name: String)

    /** Start, the areas, parks, landmarks and water you pass on the way out, and the turnaround or finish; [max] in between, spread out. */
    fun strip(pts: List<RPoint>, turnM: Double?, along: List<Along>, places: List<Place>, data: Osm.Data?, startWord: String, max: Int = 5): List<Stop> {
        val o = outward(pts, turnM)
        if (o.size < 2) return emptyList()
        val end = o.last().d
        val step = o.filterIndexed { i, _ -> i % (o.size / 300 + 1) == 0 }
        val mid = ArrayList<Pair<Stop, Int>>()
        for (p in places) {
            val near = step.minByOrNull { RGeo.dist(it.lat, it.lon, p.lat, p.lon) } ?: continue
            if (RGeo.dist(near.lat, near.lon, p.lat, p.lon) <= (if (p.kind == Kind.AREA) 500 else 200)) mid += Stop(near.d, if (p.kind == Kind.AREA) "◦" else p.kind.icon, p.name) to (if (p.kind == Kind.AREA) 1 else 2)
        }
        for (a in data?.areas.orEmpty()) if (a.name != null && Osm.kind(a) == Osm.Kind.PARK) {
            val at = step.firstOrNull { q -> a.rings.any { (la, lo) -> Plane.inside(q.lon, q.lat, lo, la) } } ?: continue
            mid += Stop(at.d, "🌳", a.name!!) to 0
        }
        along.firstOrNull { it.kind == "water" && it.d <= end }?.let { mid += Stop(it.d, "💧", "Water") to 0 }
        val picked = ArrayList<Stop>()
        val gap = end / (max + 3)
        for ((s, _) in mid.distinctBy { it.first.name }.sortedWith(compareBy({ it.second }, { it.first.d }))) {
            if (picked.size >= max) break
            if (s.d > gap / 2 && s.d < end - gap / 2 && picked.none { abs(it.d - s.d) < gap }) picked += s
        }
        return listOf(Stop(0.0, "●", startWord)) + picked.sortedBy { it.d } + Stop(end, if (turnM != null) "⟲" else "⚑", if (turnM != null) "Turn round" else "Finish")
    }

    /** What a big road is called on signs: "US 101", else its name. */
    fun roadLabel(l: RouteNames.Line): String =
        l.ways.firstOrNull { it.hw?.startsWith("motorway") == true || it.hw?.startsWith("trunk") == true }?.tags?.get("ref")?.substringBefore(';')?.trim()?.takeIf { it.isNotEmpty() } ?: l.name

    /** How wide a road is drawn: 3 freeway, 2 main road, 1 street. */
    fun roadClass(hw: String?): Int = when (hw?.removeSuffix("_link")) { "motorway", "trunk" -> if (hw.endsWith("_link")) 2 else 3; "primary", "secondary" -> 2; else -> 1 }

    /** One road-safety flag per run of the same kind; short gaps of [gap] metres or less don't split it. */
    data class Flag(val from: Int, val to: Int, val safety: Safety, val len: Double)

    fun flags(pts: List<RPoint>, outEnd: Double, gap: Double = 60.0): List<Flag> {
        val out = ArrayList<Flag>()
        var k = 0
        while (k < pts.size - 1) {
            val s = pts[k].safety
            var e = k
            while (e < pts.size - 1 && pts[e + 1].safety == s && pts[e + 1].d <= outEnd) e++
            if (s != Safety.OFFROAD && pts[k].d <= outEnd) {
                val last = out.lastOrNull()
                val len = pts[e].d - pts[k].d
                if (last != null && last.safety == s && pts[k].d - pts[last.to].d <= gap) out[out.size - 1] = Flag(last.from, e, s, last.len + len) else out += Flag(k, e, s, len)
            }
            k = e + 1
        }
        return out.filter { it.len >= 80 }
    }

    /** The middle of an area's biggest ring, for its name, and how wide it is in metres. */
    fun middle(a: Osm.Area): Triple<Double, Double, Double>? {
        val (la, lo) = a.rings.maxByOrNull { it.first.size } ?: return null
        val s = la.min(); val n = la.max(); val w = lo.min(); val e = lo.max()
        return Triple((s + n) / 2, (w + e) / 2, (e - w) * 111_320 * cos(Math.toRadians(s)))
    }
}
