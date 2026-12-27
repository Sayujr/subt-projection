package dev.subt.trainingwidget

import org.json.JSONArray
import org.json.JSONObject
import kotlin.math.max

/**
 * What the note says about a hike beyond its numbers, one line each under the hike's own line: "start checked: County parks, 2030-01-02",
 * "meet: Lake Cafe", "parking: Free lot at Oak Rd; Street", "hours: 06:00-20:00", "about: …", "why: …; …", "careful: Steep; No shade". Pure.
 */
data class HikeInfo(
    /** Who says the hike starts there, and when it was looked up; null: nobody confirmed the start. */
    val checked: String? = null, val meet: String? = null, val parking: List<String> = emptyList(), val hours: String? = null,
    val about: String? = null, val why: List<String> = emptyList(), val careful: List<String> = emptyList(),
) {
    val empty: Boolean get() = this == NONE

    fun toJson(): JSONObject = JSONObject().putOpt("c", checked).putOpt("m", meet).put("p", JSONArray(parking)).putOpt("h", hours).putOpt("a", about).put("y", JSONArray(why)).put("w", JSONArray(careful))

    /** With the note's line [l] read into it, or null when it isn't one of these lines. */
    fun with(l: String): HikeInfo? {
        val cut = l.indexOf(':').takeIf { it > 0 } ?: return null
        val v = l.drop(cut + 1).trim()
        fun many() = v.split(';').map { it.trim() }.filter { it.isNotEmpty() }
        val one = v.ifEmpty { null }
        return when (l.take(cut).trim().lowercase()) {
            "start checked" -> copy(checked = one); "meet" -> copy(meet = one); "parking" -> copy(parking = many()); "hours" -> copy(hours = one)
            "about" -> copy(about = one); "why" -> copy(why = many()); "careful" -> copy(careful = many())
            else -> null
        }
    }

    companion object {
        val NONE = HikeInfo()
        fun fromJson(o: JSONObject?): HikeInfo? {
            if (o == null) return null
            fun s(k: String) = if (o.has(k) && !o.isNull(k)) o.getString(k) else null
            fun l(k: String) = o.optJSONArray(k)?.let { a -> (0 until a.length()).map { a.getString(it) } }.orEmpty()
            return HikeInfo(s("c"), s("m"), l("p"), s("h"), s("a"), l("y"), l("w")).takeIf { !it.empty }
        }

        private val RANGE = Regex("""\b(\d{1,2}):(\d{2})\s*[-–]\s*(\d{1,2}):(\d{2})\b""")

        /** Open from and until (minutes of the day), only when [hours] has exactly one time range; else null. */
        fun open(hours: String?): Pair<Int, Int>? {
            val m = RANGE.findAll(hours ?: return null).toList().singleOrNull()?.groupValues ?: return null
            val a = m[1].toInt() * 60 + m[2].toInt(); val b = m[3].toInt() * 60 + m[4].toInt()
            return if (b in (a + 1)..1440) a to b else null
        }

        /** The latest start to be done by sunset or closing time, whichever is first, in steps of 5 min. The second says which. */
        fun latest(sunset: Int?, hours: String?, needMin: Int): Pair<Int, String>? {
            val close = open(hours)?.second?.takeIf { it < 1440 }
            val end = listOfNotNull(sunset, close).minOrNull() ?: return null
            val at = (end - needMin) / 5 * 5
            return if (at <= 0) null else at to if (end == close) "to finish before it closes (${RGeo.hhmm(end)})" else "to finish before sunset (${RGeo.hhmm(end)})"
        }

        /** What "Share" sends: the hike, why, and where to meet. Never where you stay. [at]: null when the note doesn't give the start, so Google Maps looks for its name. [photo]: who took the picture that goes with it. */
        fun shareText(h: Hike, i: HikeInfo, at: LL?, photo: String?): String {
            val out = ArrayList<String>()
            out += h.name + (h.rating?.let { " ★ $it" } ?: "") + (h.reviews?.let { " (${Hikes.fmt(it)} reviews)" } ?: "")
            Hikes.facts(h).takeIf { it.isNotEmpty() }?.let { out += it }
            i.about?.let { out += ""; out += it }
            if (i.why.isNotEmpty()) { out += ""; out += "Why it's worth it:"; i.why.forEach { out += "• $it" } }
            if (i.careful.isNotEmpty()) { out += ""; out += "Good to know: " + i.careful.joinToString(". ") + "." }
            out += ""
            i.meet?.let { out += "Meet: $it" }
            out += "Start: " + Hikes.mapsUrl(at, listOfNotNull(h.name, h.where).joinToString(", "), null, null)
            i.parking.firstOrNull()?.let { out += "Parking: $it" }
            h.link?.let { out += "Trail: $it" }
            photo?.let { out += it }
            return out.joinToString("\n").trim()
        }
    }
}

/** The streets, paths and stairs round a hike's start, and the shortest way on them from the start to any spot. Pure. */
class HikeGround(val data: Osm.Data, val at: LL, name: String) {
    /** A way from the start: its line and length. */
    class To(val pts: List<LL>, val meters: Double, val stairs: Boolean, val name: String?)

    val ways: List<Osm.Way> = data.ways.filter { Osm.walkable(it) }
    val stairs: Int = ways.count { it.hw == "steps" }
    private val proj = RGeo.Proj(at.lat, at.lon)
    private val g = RGraph.build(proj, ways) { true }
    private val src = g.nearest(0.0, 0.0, MAX_OFF_M)
    private val tree = src?.let { g.dijkstra(it, MAX_WAY_M) }

    /** The way to the spot nearest to [p]; null when nothing you can walk to is close. */
    fun to(p: LL): To? {
        val t = tree ?: return null
        val n = g.nearest(proj.x(p.lon), proj.y(p.lat), MAX_OFF_M) { t.reached(it) } ?: return null
        return way(n)
    }

    private fun way(n: Int): To? {
        val t = tree ?: return null
        val p = g.path(t, n)
        if (p.size < 2) return null
        val e = p.zipWithNext().map { (a, b) -> g.eway[g.edgeBetween(a, b)] }
        return To(p.map { g.ll(it) }, t.len[n], e.any { it.hw == "steps" }, e.last().let { it.name ?: if (it.hw == "steps") "stairs" else null })
    }

    /** Along the trail with the hike's own name as far as the map has it; null when no trail has that name. */
    val own: To? by lazy {
        val t = tree
        if (t == null) null else own(data, name).flatMap { it.nodes.toList() }.mapNotNull { g.indexOf(it) }.filter { t.reached(it) }.maxByOrNull { t.len[it] }?.let { way(it) }
    }

    companion object {
        /** How far from a path the start or a tap may be. */
        const val MAX_OFF_M = 200.0
        const val MAX_WAY_M = 8000.0

        private val COMMON = setOf("trail", "loop", "path", "the", "via", "and", "to", "from")
        private fun words(s: String) = s.lowercase().split(Regex("[^a-z0-9]+")).filter { it.length > 2 && it !in COMMON }.toSet()

        /** The trails whose name is in the hike's name. */
        fun own(d: Osm.Data, name: String): List<Osm.Way> {
            val w = words(name)
            return d.ways.filter { Osm.isTrail(it) }.filter { t -> t.name?.let { n -> words(n).let { x -> x.isNotEmpty() && w.containsAll(x) } } == true }
        }

        /** [t] as points every 20 m or so with heights, for the scrubbing graph. */
        fun model(title: String, t: To, heights: (List<LL>) -> List<Double?>): RouteMapModel {
            val l = RouteProfile.resample(t.pts, max(10.0, t.meters / 300))
            val e = RouteProfile.smooth(heights(l.map { it.first }), 2)
            val p = l.mapIndexed { i, (q, d) -> RPoint(q.lat, q.lon, d, e.getOrNull(i)) }
            return RouteMapModel(title, p, RouteProfile.grades(p), emptyList(), null, null)
        }

        /** "0.4 mi (0.6 km) from the start · 612 ft high · +180 ft (55 m) so far". */
        fun scrub(m: RouteMapModel, i: Int): String {
            val p = m.pts[i.coerceIn(0, m.pts.lastIndex)]
            val up = RouteProfile.climbDrop(m.pts.take(i + 1).map { it.ele }).first
            return listOfNotNull(RouteProfile.miKm(p.d) + " from the start", p.ele?.let { RouteProfile.ft(it) + " high" }, if (p.ele != null) RouteProfile.upFtM(up) + " so far" else null).joinToString(" · ")
        }
    }
}
