package dev.subt.trainingwidget

import java.util.Locale
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin

/** What a stretch of route is made of, from OSM surface / highway tags. */
enum class Surface(val word: String) { PAVED("paved"), UNPAVED("trail"), UNKNOWN("surface unknown") }

/** Where you run on it: off-road, or on a street with a sidewalk, a shoulder, neither, or not mapped. */
enum class Safety(val word: String) { OFFROAD("off-road"), SIDEWALK("sidewalk"), SHOULDER("shoulder"), NONE("no footpath"), UNKNOWN("footpath unknown") }

/** OSM tags → surface and road safety (pure). */
object RouteTags {
    private val PAVED = setOf(
        "paved", "asphalt", "concrete", "concrete:plates", "concrete:lanes", "paving_stones", "sett", "cobblestone", "unhewn_cobblestone",
        "metal", "chipseal", "brick", "bricks", "wood", "tartan", "rubber", "acrylic",
    )
    private val UNPAVED = setOf(
        "unpaved", "gravel", "fine_gravel", "compacted", "dirt", "earth", "ground", "grass", "mud", "sand", "pebblestone", "rock",
        "woodchips", "gravel_turf", "stone", "shells", "clay", "snow", "ice", "salt",
    )
    private val ROADS = setOf(
        "motorway", "motorway_link", "trunk", "trunk_link", "primary", "primary_link", "secondary", "secondary_link",
        "tertiary", "tertiary_link", "unclassified", "residential", "living_street", "service", "road",
    )

    fun isRoad(tags: Map<String, String>): Boolean = tags["highway"] in ROADS

    /** A sidewalk mapped as its own way (footway=sidewalk). */
    fun isSidewalkWay(tags: Map<String, String>): Boolean = tags["footway"] == "sidewalk" || tags["path"] == "sidewalk" || tags["cycleway"] == "sidewalk"

    /**
     * surface=* first (asphalt, concrete… paved; gravel, dirt, ground… trail); untagged: streets, sidewalks, cycleways and pedestrian
     * streets count as paved, tracks and bridleways as trail (tracktype=grade1 paved), footways and paths unknown.
     */
    fun surface(tags: Map<String, String>): Surface {
        val s = tags["surface"]?.lowercase()?.trim()
        if (s != null) {
            val first = s.split(';').first().trim()
            if (first in PAVED) return Surface.PAVED
            if (first in UNPAVED) return Surface.UNPAVED
        }
        val hw = tags["highway"] ?: return Surface.UNKNOWN
        return when {
            hw in ROADS -> Surface.PAVED
            isSidewalkWay(tags) -> Surface.PAVED
            hw == "track" -> if (tags["tracktype"] == "grade1") Surface.PAVED else Surface.UNPAVED
            hw == "bridleway" -> Surface.UNPAVED
            hw == "cycleway" || hw == "pedestrian" || hw == "steps" -> Surface.PAVED
            else -> Surface.UNKNOWN
        }
    }

    private fun yesSide(v: String?): Boolean? = when (v?.lowercase()?.trim()) {
        null, "" -> null
        "no", "none", "false" -> false
        else -> true    // both, left, right, yes, separate (mapped as its own way)
    }

    /**
     * Road safety of a way: not a street → off-road (a separate sidewalk way → sidewalk). A street: sidewalk=* (any side, or "separate")
     * → sidewalk; else shoulder=* → shoulder; sidewalk=no without a shoulder (or shoulder=no) → none; nothing tagged → unknown.
     * Living streets and pedestrian zones count as sidewalk.
     */
    fun safety(tags: Map<String, String>): Safety {
        if (isSidewalkWay(tags)) return Safety.SIDEWALK
        if (!isRoad(tags)) return Safety.OFFROAD
        if (tags["highway"] == "living_street") return Safety.SIDEWALK
        val sw = listOf("sidewalk", "sidewalk:both", "sidewalk:left", "sidewalk:right").map { yesSide(tags[it]) }
        if (sw.any { it == true }) return Safety.SIDEWALK
        val sh = listOf("shoulder", "shoulder:both", "shoulder:left", "shoulder:right").map { yesSide(tags[it]) }
        if (sh.any { it == true }) return Safety.SHOULDER
        if (sw.any { it == false } || sh.any { it == false }) return Safety.NONE
        return Safety.UNKNOWN
    }

    /** "trail (dirt)", "paved (asphalt)", "surface unknown". */
    fun surfaceText(s: Surface, raw: String?): String = if (raw.isNullOrBlank() || s == Surface.UNKNOWN) s.word else "${s.word} (${raw.replace('_', ' ')})"
}

/** One point of a route, every ~20 m: where, how far along, height, and what it is on. */
class RPoint(
    val lat: Double, val lon: Double,
    /** Metres from the start. */
    val d: Double,
    var ele: Double? = null,
    var surface: Surface = Surface.UNKNOWN,
    var rawSurface: String? = null,
    var safety: Safety = Safety.OFFROAD,
    var lit: Boolean? = null,
    var wayName: String? = null,
)

/** Something along the route at [d] metres: water, toilets, a crossing, a turn, a peak, a bail-out, a note. */
class Along(val d: Double, val kind: String, val text: String)

/** Numbers of a stretch (two-finger select). */
class StretchStats(val fromM: Double, val toM: Double, val climbM: Double, val dropM: Double, val avgGradePct: Double, val mix: Map<Surface, Double>)

/** Route profile maths and words (pure). */
object RouteProfile {
    const val STEP_M = 20.0
    const val STEEP = 0.10
    const val MODERATE = 0.05

    // grade colours on the profile and the map
    const val GREEN = 0xFF3DD68C.toInt()
    const val AMBER = 0xFFFFC53D.toInt()
    const val RED = 0xFFFF6B6B.toInt()

    /** Green under 5 %, amber 5–10 %, red over 10 % (up or down). */
    fun gradeColour(g: Double): Int { val a = abs(g); return if (a > STEEP) RED else if (a >= MODERATE) AMBER else GREEN }

    // ---------------------------------------------------------------- geometry

    /** Points every [step] m along [pts] (first and last kept), with their distance from the start. */
    fun resample(pts: List<LL>, step: Double = STEP_M): List<Pair<LL, Double>> {
        if (pts.isEmpty()) return emptyList()
        val out = ArrayList<Pair<LL, Double>>()
        out += pts[0] to 0.0
        var dist = 0.0; var next = step
        for (k in 1 until pts.size) {
            val a = pts[k - 1]; val b = pts[k]
            val seg = RGeo.dist(a.lat, a.lon, b.lat, b.lon)
            if (seg <= 0) continue
            while (next <= dist + seg) {
                val f = (next - dist) / seg
                out += LL(a.lat + (b.lat - a.lat) * f, a.lon + (b.lon - a.lon) * f) to next
                next += step
            }
            dist += seg
        }
        if (dist - out.last().second > 0.5) out += pts.last() to dist
        return out
    }

    fun length(pts: List<LL>): Double = pts.zipWithNext().sumOf { (a, b) -> RGeo.dist(a.lat, a.lon, b.lat, b.lon) }

    /**
     * Out-and-back: the index where the route turns back on itself (it ends near the start and the second half retraces the first,
     * on average within 30 m). Null for a loop or a one-way route.
     */
    fun turnaround(pts: List<LL>): Int? {
        val n = pts.size
        if (n < 6) return null
        if (RGeo.dist(pts[0].lat, pts[0].lon, pts[n - 1].lat, pts[n - 1].lon) > 80) return null
        val far = (0 until n).maxBy { RGeo.dist(pts[0].lat, pts[0].lon, pts[it].lat, pts[it].lon) }
        // the same way there and back, wherever its furthest point is (a trail that curls back towards the start)
        mirrored(pts)?.let { return it }
        if (far < 2 || far > n - 3) return null
        val out = pts.subList(0, far + 1); val back = pts.subList(far, n).reversed()
        val ro = resample(out, 25.0); val rb = resample(back, 25.0)
        val m = min(ro.size, rb.size)
        if (m < 3) return null
        var sum = 0.0
        for (k in 0 until m) sum += RGeo.dist(ro[k].first.lat, ro[k].first.lon, rb[k].first.lat, rb[k].first.lon)
        return if (sum / m <= 30.0 && abs(ro.last().second - rb.last().second) < max(100.0, 0.08 * ro.last().second)) far else null
    }

    /** The middle of a course whose way back is its way out: 95 % of the points at the same distance from either end are within 30 m. */
    private fun mirrored(pts: List<LL>): Int? {
        val half = length(pts) / 2
        val a = resample(pts, 25.0).filter { it.second <= half }; val b = resample(pts.reversed(), 25.0).filter { it.second <= half }
        val m = min(a.size, b.size)
        if (m < 3) return null
        val same = (0 until m).count { RGeo.dist(a[it].first.lat, a[it].first.lon, b[it].first.lat, b[it].first.lon) <= 30.0 }
        if (same < 0.95 * m) return null
        var d = 0.0
        for (k in 1 until pts.size) {
            val s = RGeo.dist(pts[k - 1].lat, pts[k - 1].lon, pts[k].lat, pts[k].lon)
            if (d + s >= half) return if (half - d < s / 2) k - 1 else k
            d += s
        }
        return null
    }

    fun isLoop(pts: List<LL>): Boolean = pts.size >= 4 && turnaround(pts) == null &&
        RGeo.dist(pts[0].lat, pts[0].lon, pts.last().lat, pts.last().lon) <= 150

    /** "out & back", "loop" or "one way". */
    fun kindWord(pts: List<LL>): String = if (turnaround(pts) != null) "out & back" else if (isLoop(pts)) "loop" else "one way"

    /** Out to point [i] and back the same way. */
    fun outAndBack(pts: List<LL>, i: Int): List<LL> { val o = pts.subList(0, i.coerceIn(0, pts.lastIndex) + 1); return o + o.dropLast(1).reversed() }

    private fun bearing(a: LL, b: LL): Double {
        val p1 = Math.toRadians(a.lat); val p2 = Math.toRadians(b.lat); val dl = Math.toRadians(b.lon - a.lon)
        return (Math.toDegrees(atan2(sin(dl) * cos(p2), cos(p1) * sin(p2) - sin(p1) * cos(p2) * cos(dl))) + 360) % 360
    }

    /** Turns along resampled points: where the heading over ~40 m before and after changes by 50° or more (a turnaround: 150°+). */
    fun turns(pts: List<RPoint>, look: Int = 2): List<Along> {
        val out = ArrayList<Along>()
        var lastD = -1e9
        for (i in look until pts.size - look) {
            val a = pts[i - look]; val b = pts[i]; val c = pts[i + look]
            val h1 = bearing(LL(a.lat, a.lon), LL(b.lat, b.lon)); val h2 = bearing(LL(b.lat, b.lon), LL(c.lat, c.lon))
            var dh = h2 - h1
            while (dh > 180) dh -= 360
            while (dh < -180) dh += 360
            if (abs(dh) < 50 || b.d - lastD < 60) continue
            lastD = b.d
            val name = c.wayName?.takeIf { it != b.wayName || it != a.wayName }
            val what = when { abs(dh) >= 150 -> "turn back"; dh < 0 -> if (abs(dh) < 75) "bear left" else "turn left"; else -> if (abs(dh) < 75) "bear right" else "turn right" }
            out += Along(b.d, "turn", what + (name?.let { " onto $it" } ?: ""))
        }
        return out
    }

    // ---------------------------------------------------------------- heights

    /** Heights smoothed over ±[win] points (terrain tiles are noisy at ~5 m). Null heights stay null. */
    fun smooth(ele: List<Double?>, win: Int = 2): List<Double?> = ele.indices.map { i ->
        if (ele[i] == null) null else {
            val xs = (max(0, i - win)..min(ele.lastIndex, i + win)).mapNotNull { ele[it] }
            xs.average()
        }
    }

    /** Grade (rise / run, 0.08 = 8 %) at each point, over ±50 m. */
    fun grades(pts: List<RPoint>, span: Double = 50.0): DoubleArray {
        val n = pts.size
        val g = DoubleArray(n)
        var lo = 0; var hi = 0
        for (i in 0 until n) {
            while (lo < i && pts[i].d - pts[lo].d > span) lo++
            if (hi < i) hi = i
            while (hi < n - 1 && pts[hi + 1].d - pts[i].d <= span) hi++
            val a = pts[lo]; val b = pts[hi]
            val ea = a.ele; val eb = b.ele
            g[i] = if (ea != null && eb != null && b.d - a.d > 1) (eb - ea) / (b.d - a.d) else 0.0
        }
        return g
    }

    /** Total climb and drop, ignoring wiggles under [hyst] m. */
    fun climbDrop(ele: List<Double?>, hyst: Double = 3.0): Pair<Double, Double> {
        var up = 0.0; var down = 0.0
        var ref: Double? = null
        for (e in ele) {
            if (e == null) continue
            val r = ref
            if (r == null) { ref = e; continue }
            if (e - r >= hyst) { up += e - r; ref = e } else if (r - e >= hyst) { down += r - e; ref = e }
        }
        return up to down
    }

    // ---------------------------------------------------------------- words

    fun mi(m: Double): String = String.format(Locale.US, "%.1f mi", m / RGeo.M_PER_MI)
    fun miKm(m: Double): String = RGeo.miKm(m)
    fun ft(m: Double): String = String.format(Locale.US, "%,d ft", (m / RGeo.M_PER_FT).roundToInt())
    fun ftM(m: Double): String = String.format(Locale.US, "%,d ft (%,d m)", (m / RGeo.M_PER_FT).roundToInt(), m.roundToInt())
    fun upFtM(m: Double): String = "+" + ftM(m)

    /** "8% ↑", "3% ↓", "flat". */
    fun gradeText(g: Double): String { val p = (g * 100).roundToInt(); return if (p == 0) "flat" else "${abs(p)}% ${if (p > 0) "↑" else "↓"}" }

    fun hhmm(epochMs: Long, zone: java.time.ZoneId): String = java.time.Instant.ofEpochMilli(epochMs).atZone(zone).toLocalTime().let { String.format(Locale.US, "%02d:%02d", it.hour, it.minute) }

    /** On a street: "sidewalk", "shoulder only", "no footpath", "street, footpath unknown"; off-road: null. */
    fun safetyText(s: Safety): String? = when (s) {
        Safety.OFFROAD -> null
        Safety.SIDEWALK -> "sidewalk"
        Safety.SHOULDER -> "shoulder only"
        Safety.NONE -> "no footpath"
        Safety.UNKNOWN -> "street, footpath unknown"
    }

    /** The flag on a road stretch of the map: "⚠ 0.3 mi no sidewalk · shoulder only". */
    fun safetyFlag(s: Safety, lenM: Double): String? = when (s) {
        Safety.OFFROAD -> null
        Safety.SIDEWALK -> "${mi(lenM)} sidewalk"
        Safety.SHOULDER -> "⚠ ${mi(lenM)} no sidewalk · shoulder only"
        Safety.NONE -> "⚠ ${mi(lenM)} no footpath"
        Safety.UNKNOWN -> "? ${mi(lenM)} street · footpath unknown"
    }

    /** What the sun does at a point at the time you'd get there. */
    enum class Sun { SHADE, SUN, DARK }

    /**
     * The scrub label at point [i]:
     * 1 "2.3 mi from start · 3.8 mi to go" (before a turnaround: "· 1.3 mi to the turnaround")
     * 2 "1,020 ft · grade 8% ↑ · trail (dirt)"
     * 3 "ETA 16:52 at your pace · shade ✓ at that time" (no pace: "Pace unknown: no ETA")
     * 4 on streets "Street: sidewalk" / "shoulder only" / "no footpath"
     * 5 "Next: turn left in 0.2 mi · water at 1.9 mi (passed)"
     */
    fun scrubLines(
        pts: List<RPoint>, grades: DoubleArray, i: Int, turnM: Double?, etaMs: Long?, sun: Sun?, along: List<Along>, zone: java.time.ZoneId,
    ): List<String> {
        val p = pts[i]
        val total = pts.last().d
        val head = mi(p.d) + " from start · " + if (turnM != null && p.d < turnM - 10) "${mi(turnM - p.d)} to the turnaround" else "${mi(total - p.d)} to go"
        val second = listOfNotNull(p.ele?.let { ft(it) }, "grade " + gradeText(grades[i]), RouteTags.surfaceText(p.surface, p.rawSurface)).joinToString(" · ")
        val third = if (etaMs == null) "Pace unknown: no ETA" else "ETA ${hhmm(etaMs, zone)} at your pace" + when (sun) {
            Sun.SHADE -> " · shade ✓ at that time"
            Sun.SUN -> " · sun at that time"
            Sun.DARK -> " · dark by then"
            null -> ""
        }
        val out = arrayListOf(head, second, third)
        safetyText(p.safety)?.let { out += "Street: $it" + (p.wayName?.let { n -> " ($n)" } ?: "") }
        nextLine(p.d, along)?.let { out += it }
        return out
    }

    /** "Next: turn left in 0.2 mi · crossing in 0.4 mi · water at 1.9 mi (passed)": the next turn, crossing and water (or the last passed). */
    fun nextLine(at: Double, along: List<Along>): String? {
        val parts = ArrayList<String>()
        along.filter { it.kind == "turn" && it.d > at + 5 }.minByOrNull { it.d }?.let { parts += "${it.text} in ${mi(it.d - at)}" }
        along.filter { it.kind == "crossing" && it.d > at + 5 }.minByOrNull { it.d }?.let { parts += "${it.text} in ${mi(it.d - at)}" }
        val water = along.filter { it.kind == "water" || it.kind == "toilets" }
        (water.filter { it.d >= at - 5 }.minByOrNull { it.d } ?: water.maxByOrNull { it.d })?.let { w ->
            parts += "${w.text} at ${mi(w.d)}" + if (w.d < at - 5) " (passed)" else ""
        }
        return if (parts.isEmpty()) null else "Next: " + parts.joinToString(" · ")
    }

    /** Distance, climb, drop, average grade and surface mix between [a] and [b] (indices, either order). */
    fun stretch(pts: List<RPoint>, a: Int, b: Int): StretchStats {
        val i0 = min(a, b).coerceIn(0, pts.lastIndex); val i1 = max(a, b).coerceIn(0, pts.lastIndex)
        val sub = pts.subList(i0, i1 + 1)
        val (up, down) = climbDrop(sub.map { it.ele }, 1.0)
        val len = pts[i1].d - pts[i0].d
        val e0 = pts[i0].ele; val e1 = pts[i1].ele
        val avg = if (len > 1 && e0 != null && e1 != null) (e1 - e0) / len * 100 else 0.0
        val mix = HashMap<Surface, Double>()
        for (k in i0 until i1) mix.merge(pts[k].surface, pts[k + 1].d - pts[k].d, Double::plus)
        return StretchStats(pts[i0].d, pts[i1].d, up, down, avg, mix)
    }

    /** "1.1 → 2.3 mi · +410 ft · avg 6.5% · 100% trail". */
    fun stretchText(s: StretchStats): String {
        val len = s.toM - s.fromM
        val mix = if (len <= 0) "" else Surface.entries.mapNotNull { k ->
            val v = s.mix[k] ?: 0.0
            if (v <= 0) null else (v / len * 100).roundToInt().takeIf { it > 0 }?.let { "$it% ${if (k == Surface.UNKNOWN) "unknown" else k.word}" }
        }.joinToString(" · ")
        return listOfNotNull(
            String.format(Locale.US, "%.1f → %.1f mi", s.fromM / RGeo.M_PER_MI, s.toM / RGeo.M_PER_MI),
            "+" + ft(s.climbM) + if (s.dropM >= 3) " −" + ft(s.dropM) else "",
            String.format(Locale.US, "avg %.1f%%", s.avgGradePct),
            mix.ifBlank { null },
        ).joinToString(" · ")
    }

    // ---------------------------------------------------------------- the route's totals

    class Totals(
        val totalM: Double, val offroadM: Double, val pavedM: Double, val unpavedM: Double, val unknownSurfM: Double,
        /** Street metres by safety (sidewalk, shoulder, none, unknown). */
        val street: Map<Safety, Double>,
        /** Off-road but paved (paved paths). */
        val pavedPathM: Double,
        val litM: Double, val unlitM: Double,
    ) {
        val streetM: Double get() = street.values.sum()
        val offroadFrac: Double get() = if (totalM > 0) offroadM / totalM else 0.0
    }

    fun totals(pts: List<RPoint>): Totals {
        var tot = 0.0; var off = 0.0; var pav = 0.0; var unp = 0.0; var unk = 0.0; var pp = 0.0; var lit = 0.0; var unlit = 0.0
        val st = HashMap<Safety, Double>()
        for (k in 0 until pts.size - 1) {
            val p = pts[k]; val l = pts[k + 1].d - p.d
            tot += l
            when (p.surface) { Surface.PAVED -> pav += l; Surface.UNPAVED -> unp += l; Surface.UNKNOWN -> unk += l }
            if (p.safety == Safety.OFFROAD) { off += l; if (p.surface == Surface.PAVED) pp += l } else st.merge(p.safety, l, Double::plus)
            when (p.lit) { true -> lit += l; false -> unlit += l; null -> {} }
        }
        return Totals(tot, off, pav, unp, unk, st, pp, lit, unlit)
    }

    /** "0.4 mi street (sidewalk)", "0.8 mi street · 0.3 shoulder", "no streets". */
    fun streetText(t: Totals): String {
        if (t.streetM < 30) return "no streets"
        val parts = listOf(Safety.SIDEWALK, Safety.SHOULDER, Safety.NONE, Safety.UNKNOWN).mapNotNull { s -> (t.street[s] ?: 0.0).takeIf { it >= 30 }?.let { s to it } }
        if (parts.size == 1) return "${mi(t.streetM)} street (${parts[0].first.word})"
        return "${mi(t.streetM)} street · " + parts.joinToString(" · ") { (s, m) -> String.format(Locale.US, "%.1f %s", m / RGeo.M_PER_MI, s.word) }
    }

    /** Worst road safety on the route, for the card's colour: green with sidewalks only, amber with shoulders or unknown, red with none. */
    fun streetTone(t: Totals): Int = when {
        (t.street[Safety.NONE] ?: 0.0) >= 30 -> GymColors.BAD
        (t.street[Safety.SHOULDER] ?: 0.0) >= 30 || (t.street[Safety.UNKNOWN] ?: 0.0) >= 30 -> GymColors.WARN
        else -> GymColors.GOOD
    }

    /** "sidewalk 0.3 · shoulder 0.3 · none 0 mi". */
    fun safetyLine(t: Totals): String = listOf(Safety.SIDEWALK, Safety.SHOULDER, Safety.NONE, Safety.UNKNOWN).filter { it != Safety.UNKNOWN || (t.street[it] ?: 0.0) >= 30 }
        .joinToString(" · ") { s -> val w = if (s == Safety.NONE) "none" else if (s == Safety.UNKNOWN) "unknown" else s.word; String.format(Locale.US, "%s %.1f", w, (t.street[s] ?: 0.0) / RGeo.M_PER_MI) } + " mi"

    /**
     * Daylight / closing warning: "Finishes 17:40, after sunset (17:05)" or "Park closes at 18:00 (opening_hours), you finish 18:20"; null
     * when fine. [closesMin] is the earliest closing minute along the route (today), from OSM opening_hours.
     */
    fun daylightWarning(finishMin: Int, sunsetMin: Int?, closesMin: Int?, startMin: Int, sunriseMin: Int?): String? {
        val w = ArrayList<String>()
        if (sunriseMin != null && startMin < sunriseMin) w += "Starts in the dark (sunrise ${RGeo.hhmm(sunriseMin)})"
        if (sunsetMin != null && finishMin > sunsetMin && startMin < sunsetMin + 60) w += "Finishes ${RGeo.hhmm(finishMin)}, after sunset (${RGeo.hhmm(sunsetMin)})"
        if (closesMin != null && finishMin > closesMin && startMin < closesMin) w += "Closes ${RGeo.hhmm(closesMin)} (posted hours), you finish ${RGeo.hhmm(finishMin)}"
        return if (w.isEmpty()) null else w.joinToString(" · ")
    }

    /** The earliest time today (minute) after [fromMin] that [oh] stops being open, checked every 5 min; null when it stays open or can't be read. */
    fun closingAfter(oh: String?, fromMin: Int, sunrise: Int?, sunset: Int?): Int? {
        if (Osm.openAt(oh, fromMin, sunrise, sunset) != true) return null
        var m = fromMin
        while (m < 24 * 60) { if (Osm.openAt(oh, m, sunrise, sunset) == false) return m; m += 5 }
        return null
    }
}

/** GPX in and out (pure): routes for the watch with heights, and any GPX file you open. */
object RouteGpx {
    class Parsed(val name: String?, val pts: List<LL>, val ele: List<Double?>)

    private val PT = Regex("<(trkpt|rtept)\\b([^>]*?)(/>|>(.*?)</\\1>)", RegexOption.DOT_MATCHES_ALL)
    private val LAT = Regex("\\blat\\s*=\\s*[\"']([-0-9.eE+]+)[\"']")
    private val LON = Regex("\\blon\\s*=\\s*[\"']([-0-9.eE+]+)[\"']")
    private val ELE = Regex("<ele>\\s*([-0-9.eE+]+)\\s*</ele>")
    private val NAME = Regex("<name>\\s*(.*?)\\s*</name>", RegexOption.DOT_MATCHES_ALL)

    /** Track points (else route points) of a GPX file, with heights when it has them. */
    fun parse(text: String): Parsed {
        val pts = ArrayList<LL>(); val ele = ArrayList<Double?>()
        val all = PT.findAll(text).toList()
        val trk = all.filter { it.groupValues[1] == "trkpt" }.ifEmpty { all }
        for (m in trk) {
            val attrs = m.groupValues[2]
            val la = LAT.find(attrs)?.groupValues?.get(1)?.toDoubleOrNull() ?: continue
            val lo = LON.find(attrs)?.groupValues?.get(1)?.toDoubleOrNull() ?: continue
            if (la !in -90.0..90.0 || lo !in -180.0..180.0) continue
            pts += LL(la, lo)
            ele += ELE.find(m.groupValues.getOrElse(4) { "" })?.groupValues?.get(1)?.toDoubleOrNull()
        }
        val name = NAME.find(text)?.groupValues?.get(1)?.let { unescape(it) }?.takeIf { it.isNotBlank() }
        return Parsed(name, pts, ele)
    }

    private fun escape(s: String) = s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\"", "&quot;")
    private fun unescape(s: String) = s.replace("&lt;", "<").replace("&gt;", ">").replace("&quot;", "\"").replace("&amp;", "&")

    /** A GPX 1.1 track (a course for the watch) with heights when known. */
    fun write(name: String, pts: List<LL>, ele: List<Double?>? = null): String = buildString {
        append("<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n")
        append("<gpx version=\"1.1\" creator=\"Training Today\" xmlns=\"http://www.topografix.com/GPX/1/1\">\n")
        append("<metadata><name>").append(escape(name)).append("</name></metadata>\n")
        append("<trk><name>").append(escape(name)).append("</name><type>running</type><trkseg>\n")
        for ((k, p) in pts.withIndex()) {
            val e = ele?.getOrNull(k)
            if (e != null) append(String.format(Locale.US, "<trkpt lat=\"%.6f\" lon=\"%.6f\"><ele>%.1f</ele></trkpt>\n", p.lat, p.lon, e))
            else append(String.format(Locale.US, "<trkpt lat=\"%.6f\" lon=\"%.6f\"/>\n", p.lat, p.lon))
        }
        append("</trkseg></trk>\n</gpx>\n")
    }

    /** A file name from a route name: "route-rancho-creek-trail.gpx". */
    fun fileName(name: String): String = "route-" + name.lowercase().replace(Regex("[^a-z0-9]+"), "-").trim('-').take(40).ifBlank { "run" } + ".gpx"
}

/** "Routes near your stay" by category: which routes fit Trail, Hilly, Shady, Flat, Loop or Night-safe, and in what order (pure). */
object RouteCats {
    enum class Cat(val label: String) { TRAIL("Trail"), HILLY("Hilly"), SHADY("Shady"), FLAT("Flat"), LOOP("Loop"), NIGHT("Night-safe") }

    /** What a route is like, measured along it. */
    class Info(
        val totalM: Double,
        val offroad: Double,
        /** Metres of climb (up only, the whole course); null until terrain heights load. */
        val climbM: Double?,
        /** Shade at the planned start, 0..1; null when unknown. */
        val shade: Double?,
        val loop: Boolean,
        val lit: Double,
        val closedAtNight: Boolean,
        val street: Map<Safety, Double>,
        /** Total length against the planned run (1 = exact); null without a pace. */
        val fit: Double?,
        val accessMin: Int,
        val summit: Boolean,
        val totals: RouteProfile.Totals? = null,
    ) {
        /** Metres of climb per km. */
        val climbPerKm: Double? get() = climbM?.let { if (totalM > 0) it / (totalM / 1000.0) else 0.0 }
    }

    /**
     * How much the street part costs, 0 (none) … 3.5 (all of it without a footpath): sidewalk counts 1, shoulder 2, unknown 2.5, none 3.5,
     * per metre of the route.
     */
    fun roadPenalty(street: Map<Safety, Double>, totalM: Double): Double {
        if (totalM <= 0) return 0.0
        val w = (street[Safety.SIDEWALK] ?: 0.0) * 1.0 + (street[Safety.SHOULDER] ?: 0.0) * 2.0 + (street[Safety.UNKNOWN] ?: 0.0) * 2.5 + (street[Safety.NONE] ?: 0.0) * 3.5
        return w / totalM
    }

    /** Does [x] belong in [cat], and how well (0..1); null when it doesn't. */
    fun fit(cat: Cat, x: Info): Double? = when (cat) {
        Cat.TRAIL -> x.offroad.takeIf { it >= 0.5 }
        Cat.HILLY -> x.climbPerKm?.takeIf { it >= 12 }?.let { min(1.0, it / 40.0) }
        Cat.SHADY -> x.shade?.takeIf { it >= 0.4 }
        Cat.FLAT -> x.climbPerKm?.takeIf { it <= 8 }?.let { 1.0 - it / 8.0 * 0.5 }
        Cat.LOOP -> if (x.loop) 1.0 else null
        Cat.NIGHT -> if (!x.closedAtNight && x.lit >= 0.6) x.lit else null
    }

    /**
     * The score in [cat]: how well it fits (60 %), when travelling a lean to trails, climbing and shade, less the street part
     * (sidewalk > shoulder > none), a little per minute to get there and for a length far from the planned run; [wantSummit] lifts routes
     * that reach a top. Null when it doesn't belong.
     */
    fun score(cat: Cat, x: Info, travel: Boolean, wantSummit: Boolean): Double? {
        val f = fit(cat, x) ?: return null
        var s = 0.6 * f
        if (travel) s += 0.15 * x.offroad + 0.10 * min(1.0, (x.climbPerKm ?: 0.0) / 30.0) + 0.10 * (x.shade ?: 0.0)
        s -= 0.15 * roadPenalty(x.street, x.totalM)
        s -= 0.004 * x.accessMin
        x.fit?.let { s -= 0.3 * min(1.0, abs(1.0 - it)) }
        if (wantSummit) s += if (x.summit) 0.3 else -0.1
        return s
    }

    /** The routes in [cat], best first, at most [max]. */
    fun <T> rank(cat: Cat, items: List<Pair<T, Info>>, travel: Boolean, wantSummit: Boolean, max: Int = 3): List<Pair<T, Info>> =
        items.mapNotNull { (t, x) -> score(cat, x, travel, wantSummit)?.let { Triple(t, x, it) } }.sortedByDescending { it.third }.take(max).map { it.first to it.second }

    /** The chip picked first: Trail when travelling (trails, climbing and shade first), else the first category that has a route. */
    fun <T> defaultCat(items: List<Pair<T, Info>>, travel: Boolean): Cat {
        if (travel) return Cat.TRAIL
        return Cat.entries.firstOrNull { c -> items.any { fit(c, it.second) != null } } ?: Cat.TRAIL
    }

    /** "81% off-road · +610 ft (186 m) · 60% shade". */
    fun line(x: Info): String = listOfNotNull(
        "${(x.offroad * 100).roundToInt()}% off-road",
        x.climbM?.let { RouteProfile.upFtM(it) },
        x.shade?.let { "${(it * 100).roundToInt()}% shade" },
        if (x.summit) "▲ summit" else null,
    ).joinToString(" · ")

    /** Why a category is empty here. */
    fun emptyText(cat: Cat, heightsKnown: Boolean): String = when (cat) {
        Cat.TRAIL -> "No route here is mostly off-road."
        Cat.HILLY -> if (!heightsKnown) "Heights are still loading." else "Nothing hilly within reach (under 63 ft climb per mile, 12 m per km)."
        Cat.SHADY -> "No route is 40% shaded at your start time."
        Cat.FLAT -> if (!heightsKnown) "Heights are still loading." else "No flat route within reach."
        Cat.LOOP -> "No loop that fits today's run nearby."
        Cat.NIGHT -> "No route is mostly lit and open after dark."
    }
}
