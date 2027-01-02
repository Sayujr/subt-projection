package dev.subt.trainingwidget

import java.util.Locale
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sqrt

/**
 * Navigation run screen, the pure parts (no Android): GPX in and out, the route line with distance along it, turn cues worked out from
 * the route's shape, off-route distance and the way back, the time-based turnaround, cue text, the battery estimate and the share text.
 */
object NavGpx {
    class Pt(val lat: Double, val lon: Double, val ele: Double?, val name: String?)
    class Wpt(val lat: Double, val lon: Double, val name: String, val type: String?, val desc: String?)
    class Route(val name: String?, val pts: List<Pt>, val wpts: List<Wpt>)

    private val PT = Regex("<(trkpt|rtept)\\b([^>]*?)(?:/>|>(.*?)</\\1\\s*>)", RegexOption.DOT_MATCHES_ALL)
    private val WPT = Regex("<wpt\\b([^>]*?)(?:/>|>(.*?)</wpt\\s*>)", RegexOption.DOT_MATCHES_ALL)
    private val tagRe = HashMap<String, Regex>()

    private fun attr(attrs: String, name: String): Double? =
        Regex("\\b$name\\s*=\\s*[\"']([^\"']+)[\"']").find(attrs)?.groupValues?.get(1)?.trim()?.toDoubleOrNull()

    private fun tag(inner: String?, name: String): String? {
        if (inner == null) return null
        val re = synchronized(tagRe) { tagRe.getOrPut(name) { Regex("<$name\\b[^>]*>(.*?)</$name\\s*>", RegexOption.DOT_MATCHES_ALL) } }
        return re.find(inner)?.groupValues?.get(1)?.let { unescape(it).trim() }?.takeIf { it.isNotEmpty() }
    }

    fun unescape(s: String): String {
        var t = s.trim()
        if (t.startsWith("<![CDATA[") && t.endsWith("]]>")) return t.substring(9, t.length - 3)
        t = t.replace("&lt;", "<").replace("&gt;", ">").replace("&quot;", "\"").replace("&apos;", "'").replace("&#39;", "'")
        return t.replace("&amp;", "&")
    }

    private fun esc(s: String) = s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\"", "&quot;")

    /** Track points (or route points when there is no track), waypoints and the route's name. Points closer than 0.5 m are merged. */
    fun parse(xml: String): Route {
        val pts = ArrayList<Pt>()
        val trk = PT.findAll(xml).filter { it.groupValues[1] == "trkpt" }.toList()
        val use = if (trk.isNotEmpty()) trk else PT.findAll(xml).filter { it.groupValues[1] == "rtept" }.toList()
        for (m in use) {
            val la = attr(m.groupValues[2], "lat") ?: continue
            val lo = attr(m.groupValues[2], "lon") ?: continue
            if (la !in -90.0..90.0 || lo !in -180.0..180.0) continue
            val inner = m.groups[3]?.value
            val p = Pt(la, lo, tag(inner, "ele")?.toDoubleOrNull(), tag(inner, "name"))
            val last = pts.lastOrNull()
            if (last != null && RGeo.dist(last.lat, last.lon, la, lo) < 0.5) continue
            pts += p
        }
        val wpts = WPT.findAll(xml).mapNotNull { m ->
            val la = attr(m.groupValues[1], "lat") ?: return@mapNotNull null
            val lo = attr(m.groupValues[1], "lon") ?: return@mapNotNull null
            val inner = m.groups[2]?.value
            Wpt(la, lo, tag(inner, "name") ?: "", tag(inner, "type"), tag(inner, "desc"))
        }.toList()
        val name = sequenceOf(
            Regex("<trk\\b[^>]*>(.*?)(?:<trkseg|</trk>)", RegexOption.DOT_MATCHES_ALL),
            Regex("<rte\\b[^>]*>(.*?)(?:<rtept|</rte>)", RegexOption.DOT_MATCHES_ALL),
            Regex("<metadata\\b[^>]*>(.*?)</metadata>", RegexOption.DOT_MATCHES_ALL),
        ).mapNotNull { re -> re.find(xml)?.groupValues?.get(1)?.let { tag(it, "name") } }.firstOrNull()
        return Route(name, pts, wpts)
    }

    /** A GPX 1.1 course for the watch: the track with heights, plus the turnaround and end as waypoints (Garmin shows them as course points). */
    fun course(name: String, pts: List<Pt>, marks: List<Wpt>): String = buildString {
        append("<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n")
        append("<gpx version=\"1.1\" creator=\"Training Today\" xmlns=\"http://www.topografix.com/GPX/1/1\">\n")
        append("<metadata><name>").append(esc(name)).append("</name></metadata>\n")
        for (w in marks) {
            append(String.format(Locale.US, "<wpt lat=\"%.6f\" lon=\"%.6f\"><name>", w.lat, w.lon)).append(esc(w.name)).append("</name>")
            if (w.type != null) append("<type>").append(esc(w.type)).append("</type>")
            append("</wpt>\n")
        }
        append("<trk><name>").append(esc(name)).append("</name><trkseg>\n")
        for (p in pts) {
            append(String.format(Locale.US, "<trkpt lat=\"%.6f\" lon=\"%.6f\"", p.lat, p.lon))
            if (p.ele != null) append(String.format(Locale.US, "><ele>%.1f</ele></trkpt>\n", p.ele)) else append("/>\n")
        }
        append("</trkseg></trk>\n</gpx>\n")
    }
}

/** Compass maths: 0° is north, clockwise. */
object NavAngles {
    fun bearing(dx: Double, dy: Double): Double { val b = Math.toDegrees(atan2(dx, dy)); return if (b < 0) b + 360 else b }
    /** -180..180 */
    fun norm(d: Double): Double { var a = d % 360.0; if (a > 180) a -= 360.0; if (a < -180) a += 360.0; return a }
}

/** The route as a line in local metres, with distance along it, heights and cumulative climb / descent. */
class NavLine(val pts: List<NavGpx.Pt>) {
    val n = pts.size
    val proj = RGeo.Proj(pts.first().lat, pts.first().lon)
    val x = DoubleArray(n) { proj.x(pts[it].lon) }
    val y = DoubleArray(n) { proj.y(pts[it].lat) }
    val cum = DoubleArray(n)
    val hasEle: Boolean = n > 1 && pts.count { it.ele != null } * 2 >= n
    val ele = DoubleArray(n)
    val up = DoubleArray(n)
    val down = DoubleArray(n)

    init {
        for (i in 1 until n) cum[i] = cum[i - 1] + sqrt((x[i] - x[i - 1]).let { it * it } + (y[i] - y[i - 1]).let { it * it })
        if (hasEle) {
            // missing heights: the nearest known one
            var lastKnown = pts.firstOrNull { it.ele != null }?.ele ?: 0.0
            for (i in 0 until n) { pts[i].ele?.let { lastKnown = it }; ele[i] = lastKnown }
            // climb with a 2 m dead band, so GPS-height noise doesn't add up
            var ref = ele[0]; var u = 0.0; var d = 0.0
            for (i in 0 until n) {
                val e = ele[i]
                if (e - ref >= 2.0) { u += e - ref; ref = e } else if (ref - e >= 2.0) { d += ref - e; ref = e }
                up[i] = u; down[i] = d
            }
        }
    }

    val total: Double get() = cum[n - 1]

    /** The segment that holds [along] (i to i+1). */
    fun seg(along: Double): Int {
        if (n < 2) return 0
        val a = along.coerceIn(0.0, total)
        var lo = 0; var hi = n - 1
        while (hi - lo > 1) { val mid = (lo + hi) / 2; if (cum[mid] <= a) lo = mid else hi = mid }
        return lo
    }

    private fun frac(i: Int, along: Double): Double { val L = cum[i + 1] - cum[i]; return if (L <= 0) 0.0 else ((along - cum[i]) / L).coerceIn(0.0, 1.0) }
    private fun interp(arr: DoubleArray, along: Double): Double { if (n < 2) return arr[0]; val i = seg(along); val f = frac(i, along); return arr[i] + (arr[i + 1] - arr[i]) * f }

    fun xAt(along: Double) = interp(x, along)
    fun yAt(along: Double) = interp(y, along)
    fun eleAt(along: Double) = interp(ele, along)
    fun upAt(along: Double) = interp(up, along)
    fun downAt(along: Double) = interp(down, along)
    fun llAt(along: Double) = LL(proj.lat(yAt(along)), proj.lon(xAt(along)))

    /** Direction of travel at [along], from [look] m before to [look] m after. */
    fun headingAt(along: Double, look: Double = 15.0): Double {
        val a = (along - look).coerceAtLeast(0.0); val b = (along + look).coerceAtMost(total)
        return NavAngles.bearing(xAt(b) - xAt(a), yAt(b) - yAt(a))
    }

    /** Where a position is on the line: [along] it, [off] metres from it, and the nearest point on the line ([px], [py]). */
    class Fix(val along: Double, val off: Double, val px: Double, val py: Double)

    private fun onSeg(i: Int, qx: Double, qy: Double): Fix {
        val ax = x[i]; val ay = y[i]; val bx = x[i + 1]; val by = y[i + 1]
        val dx = bx - ax; val dy = by - ay; val L2 = dx * dx + dy * dy
        val t = if (L2 <= 0) 0.0 else (((qx - ax) * dx + (qy - ay) * dy) / L2).coerceIn(0.0, 1.0)
        val px = ax + dx * t; val py = ay + dy * t
        return Fix(cum[i] + (cum[i + 1] - cum[i]) * t, sqrt((qx - px) * (qx - px) + (qy - py) * (qy - py)), px, py)
    }

    /**
     * Nearest point on the line. With a [hint] (the last place along), segments from [behind] before it to [ahead] after it are searched
     * first; where the route runs over itself (out-and-back), near-equal matches go to the one just ahead of the hint, never back to the
     * other half. Without a hint, or when nothing in the window is close, the whole line is searched, up to [until].
     */
    fun locate(lat: Double, lon: Double, hint: Double?, ahead: Double = 300.0, behind: Double = 80.0, until: Double = total): Fix {
        val qx = proj.x(lon); val qy = proj.y(lat)
        if (n < 2) return Fix(0.0, sqrt(qx * qx + qy * qy), x[0], y[0])
        fun pick(range: IntRange): Fix? {
            val fixes = range.map { onSeg(it, qx, qy) }
            val best = fixes.minByOrNull { it.off } ?: return null
            val near = fixes.filter { it.off <= best.off + 6.0 }
            // which pass of the route: without a hint the first one; with a hint forward is cheap, backward costs three times as much
            val chosen = (if (hint == null) near.minByOrNull { it.along }
                else near.minByOrNull { val d = it.along - (hint + 3.0); if (d >= 0) d else -3 * d }) ?: best
            // then the nearest point on that pass
            return fixes.filter { abs(it.along - chosen.along) <= 50.0 }.minByOrNull { it.off } ?: chosen
        }
        val end = min(n - 2, seg(until))
        if (hint != null) {
            val lo = seg(hint - behind); val hi = min(end, seg(hint + ahead)).coerceAtLeast(lo)
            val local = pick(lo..hi)
            if (local != null && local.off <= 40.0) return local
            val global = pick(0..end)!!
            return if (local == null || global.off < local.off - 10.0) global else local
        }
        return pick(0..end)!!
    }

    /** The route ends where it starts without running back over itself: a loop, or a loop on a stem. */
    fun isLoop(): Boolean = n >= 4 && total >= 400 && !isOutAndBack() && RGeo.dist(pts.first().lat, pts.first().lon, pts.last().lat, pts.last().lon) <= 150

    /** The route ends near where it starts and runs back over itself (an out-and-back). */
    fun isOutAndBack(): Boolean {
        if (n < 4 || total < 200) return false
        if (RGeo.dist(pts.first().lat, pts.first().lon, pts.last().lat, pts.last().lon) > 150) return false
        // the second half lies on the first: sample a few points of the way back and check they're on the way out
        var on = 0; var tried = 0
        for (k in 1..9) {
            val back = total * (0.5 + k * 0.05)
            val mirror = total - back
            tried++
            val dx = xAt(back) - xAt(mirror); val dy = yAt(back) - yAt(mirror)
            if (sqrt(dx * dx + dy * dy) < 40) on++
        }
        return on * 10 >= tried * 7
    }

    /** The farthest point from the start (the natural turnaround of an out-and-back), as distance along. */
    fun farthestAlong(): Double {
        var best = 0; var bd = -1.0
        for (i in 0 until n) { val d = x[i] * x[i] + y[i] * y[i]; if (d > bd) { bd = d; best = i } }
        return cum[best]
    }
}

/** A turn worked out from the route's shape: [delta] degrees (+ right, − left) at [along], onto [name] when the map has one. */
class NavTurn(val along: Double, val delta: Double, val name: String?) {
    val right: Boolean get() = delta > 0
    val uTurn: Boolean get() = abs(delta) >= 150
}

object NavTurns {
    const val MIN_DEG = 35.0
    const val LOOK_M = 20.0
    const val MERGE_M = 25.0

    /**
     * Turns where the heading changes by more than [MIN_DEG] (heading over [LOOK_M] before and after each point). Points closer than [MERGE_M]
     * are one turn (the sharpest). [names] (one per point, the way leaving it) and [junction] (true / false / unknown per point) come from
     * the GPX or OSM: a bend under 100° at a point known not to be a junction, on the same named way, is not a turn.
     */
    fun detect(line: NavLine, names: List<String?> = emptyList(), junction: List<Boolean?> = emptyList()): List<NavTurn> {
        if (line.n < 3) return emptyList()
        class Cand(val i: Int, val along: Double, val delta: Double)
        val cands = ArrayList<Cand>()
        for (i in 1 until line.n - 1) {
            val a = line.cum[i]
            if (a < 10 || a > line.total - 10) continue
            val b0 = (a - LOOK_M).coerceAtLeast(0.0); val b1 = (a + LOOK_M).coerceAtMost(line.total)
            val inB = NavAngles.bearing(line.x[i] - line.xAt(b0), line.y[i] - line.yAt(b0))
            val outB = NavAngles.bearing(line.xAt(b1) - line.x[i], line.yAt(b1) - line.y[i])
            val d = NavAngles.norm(outB - inB)
            if (abs(d) >= MIN_DEG) cands += Cand(i, a, d)
        }
        // merge runs of candidates into the sharpest one
        val merged = ArrayList<Cand>()
        for (c in cands) {
            val last = merged.lastOrNull()
            if (last != null && c.along - last.along <= MERGE_M && (c.delta > 0) == (last.delta > 0)) {
                if (abs(c.delta) > abs(last.delta)) merged[merged.size - 1] = c
            } else merged += c
        }
        val out = ArrayList<NavTurn>()
        for (c in merged) {
            val nameOut = names.getOrNull(c.i) ?: names.getOrNull(c.i + 1)
            val nameIn = names.getOrNull(c.i - 1)
            val sameWay = nameOut != null && nameOut == nameIn
            if (junction.getOrNull(c.i) == false && abs(c.delta) < 100 && (sameWay || nameOut == null)) continue
            out += NavTurn(c.along, c.delta, nameOut?.takeIf { !sameWay })
        }
        return out
    }
}

/** A stretch to warn about ("no sidewalk"), from [start] to [end] along the route. */
class NavStretch(val start: Double, val end: Double, val label: String)

/** The route's special points from GPX waypoints: turnaround, end, "no sidewalk" stretches. */
object NavMarks {
    fun isTurnaround(w: NavGpx.Wpt) = w.name.contains("turnaround", true) || w.name.contains("turn around", true) || w.type.equals("turnaround", true)
    fun isEnd(w: NavGpx.Wpt) = w.name.trim().equals("end", true) || w.name.trim().equals("finish", true) || w.type.equals("end", true)
    private val NO_WALK = Regex("no[ _-]?(sidewalk|footpath|pavement)", RegexOption.IGNORE_CASE)
    private val WALK_AGAIN = Regex("(sidewalk|footpath|pavement)[ _-]?(again|resumes|starts|end)|end[ _-]?no[ _-]?(sidewalk|footpath)", RegexOption.IGNORE_CASE)
    fun isNoSidewalk(w: NavGpx.Wpt) = !isWalkAgain(w) && (NO_WALK.containsMatchIn(w.name) || NO_WALK.containsMatchIn(w.type ?: ""))
    fun isWalkAgain(w: NavGpx.Wpt) = WALK_AGAIN.containsMatchIn(w.name) || WALK_AGAIN.containsMatchIn(w.type ?: "")

    /** The turnaround as distance along: its first pass (on an out-and-back, the way out). */
    fun turnaroundAlong(line: NavLine, wpts: List<NavGpx.Wpt>): Double? {
        val w = wpts.firstOrNull { isTurnaround(it) } ?: return null
        return line.locate(w.lat, w.lon, 0.0, ahead = line.total, behind = 0.0).takeIf { it.off < 80 }?.along
    }

    /** The end: an "end" waypoint (its last match along the route), else the route's last point. */
    fun endAlong(line: NavLine, wpts: List<NavGpx.Wpt>): Double {
        val w = wpts.firstOrNull { isEnd(it) } ?: return line.total
        val f = line.locate(w.lat, w.lon, line.total, ahead = 0.0, behind = line.total * 0.4)
        return if (f.off < 80) f.along else line.total
    }

    /** "No sidewalk" waypoints start a stretch; it ends at the next "sidewalk again" waypoint, else after [defaultM]. */
    fun stretches(line: NavLine, wpts: List<NavGpx.Wpt>, defaultM: Double = 300.0): List<NavStretch> {
        val starts = wpts.filter { isNoSidewalk(it) }.map { it to line.locate(it.lat, it.lon, null) }.filter { it.second.off < 60 }
        val ends = wpts.filter { isWalkAgain(it) }.map { line.locate(it.lat, it.lon, null) }.filter { it.off < 60 }.map { it.along }
        return starts.map { (w, f) ->
            val e = ends.filter { it > f.along }.minOrNull() ?: (f.along + defaultM)
            NavStretch(f.along, min(e, line.total), w.name.ifBlank { "No sidewalk" })
        }.sortedBy { it.start }
    }
}

/** Every bit of text the navigation screen shows or says. Miles / feet first, metric in brackets. */
object NavText {
    private const val FT_PER_M = 3.28084

    /** "200 ft (60 m)" under 1,000 ft; else "0.4 mi (0.6 km)". */
    fun short(m: Double): String {
        val mm = max(0.0, m)
        val ft = mm * FT_PER_M
        if (ft < 1000) {
            val f = if (ft < 100) (ft / 10).roundToInt() * 10 else (ft / 50).roundToInt() * 50
            val mr = if (mm < 30) mm.roundToInt() else (mm / 10).roundToInt() * 10
            return "$f ft ($mr m)"
        }
        return RGeo.miKm(mm)
    }

    fun spokenDist(m: Double): String {
        val ft = m * FT_PER_M
        if (ft < 1000) { val f = if (ft < 100) (ft / 10).roundToInt() * 10 else (ft / 50).roundToInt() * 50; return "$f feet" }
        val mi = m / RGeo.M_PER_MI
        return String.format(Locale.US, "%.1f miles", mi).replace(".0 miles", " miles")
    }

    fun action(t: NavTurn): String {
        val a = abs(t.delta); val side = if (t.right) "right" else "left"
        return when {
            a >= 150 -> "U-turn"
            a >= 120 -> "Sharp $side"
            a >= 60 -> side.replaceFirstChar { it.uppercase() }
            else -> "Bear $side"
        }
    }

    fun glyph(t: NavTurn?): String {
        if (t == null) return "↑"
        val a = abs(t.delta)
        return when {
            a >= 150 -> "⤺"
            a >= 60 -> if (t.right) "↱" else "↰"
            else -> if (t.right) "↗" else "↖"
        }
    }

    fun turnLine(t: NavTurn): String = action(t) + (t.name?.let { " onto $it" } ?: "")

    /** What comes after the turn: a climb or a descent of 4% or more over 150 m+, else a turn soon after. Null when nothing to say. */
    fun thenLine(line: NavLine, t: NavTurn, next: NavTurn?): String? {
        val end = min(line.total, min(next?.along ?: Double.MAX_VALUE, t.along + 1000.0))
        val L = end - t.along
        if (line.hasEle && L >= 150) {
            val gain = line.upAt(end) - line.upAt(t.along)
            val loss = line.downAt(end) - line.downAt(t.along)
            val g = (gain / L * 100).roundToInt(); val l = (loss / L * 100).roundToInt()
            if (g >= 4 && gain >= loss) return "then ${RGeo.mi(L)} climb · $g%"
            if (l >= 4) return "then ${RGeo.mi(L)} downhill · $l%"
        }
        if (next != null && next.along - t.along < 150) return "then " + action(next).lowercase(Locale.US)
        return null
    }

    fun spokenThen(then: String?): String? = then?.replace(Regex("\\s*\\(.*?\\)"), "")?.replace(" · ", " at ")?.replace("%", " percent")?.replace(" mi ", " miles ")

    /** The banner: "In 200 ft (60 m)", "Left onto X", "then 0.4 mi climb · 9%". */
    fun banner(distM: Double, t: NavTurn, then: String?): Triple<String, String, String?> = Triple("In ${short(distM)}", turnLine(t), then)

    fun spokenAhead(distM: Double, t: NavTurn, then: String?): String =
        "In ${spokenDist(distM)}, ${turnLine(t).replaceFirstChar { it.lowercase() }}" + (spokenThen(then)?.let { ", $it" } ?: "") + "."

    fun spokenAt(t: NavTurn): String = action(t) + " now" + (t.name?.let { " onto $it" } ?: "") + "."

    /**
     * Off route: "Off route · 40 ft (12 m)" and where the path is. [rel] is the path's direction relative to the way you're heading
     * (+ right); null when your heading isn't known, then [compass] ("NE") is used.
     */
    fun offRoute(offM: Double, rel: Double?, compass: String): Pair<String, String> {
        val title = "Off route · ${short(offM)}"
        val body = when {
            rel == null -> "Path is ${short(offM)} to the $compass"
            abs(rel) <= 45 -> "Path is ahead of you"
            abs(rel) <= 135 -> "Path is on your ${if (rel > 0) "right" else "left"}"
            else -> "Turn around, path is behind you on the ${if (rel > 0) "right" else "left"}"
        }
        return title to body
    }

    fun spokenOff(body: String): String = "Off route. " + body.replace(Regex("\\(.*?\\)"), "").replace(" ft", " feet").replace(Regex("\\s+"), " ").trim() + "."

    fun noSidewalk(s: NavStretch, distM: Double): String {
        val len = RGeo.mi(s.end - s.start)
        val extra = if (s.label.contains("shoulder", true)) " · shoulder only" else ""
        return "In ${short(distM)}: $len no sidewalk$extra"
    }

    fun spokenNoSidewalk(s: NavStretch): String {
        val len = String.format(Locale.US, "%.1f", (s.end - s.start) / RGeo.M_PER_MI)
        return "Heads up, $len miles with no sidewalk ahead" + (if (s.label.contains("shoulder", true)) ", shoulder only" else "") + ". Keep to the left, facing traffic."
    }
}

/**
 * Time-based turnaround for an out-and-back: where to turn so you're back at the start on the planned time, from your pace so far
 * and the climb. A metre of climb costs [K_CLIMB] metres of flat; the way back climbs what the way out descended.
 */
object NavTime {
    const val K_CLIMB = 8.0

    /** Flat-equivalent speed (m/s) from progress so far; null until 2 minutes and 200 m are done. */
    fun flatSpeed(distM: Double, climbM: Double, elapsedS: Double): Double? =
        if (elapsedS < 120 || distM < 200) null else ((distM + K_CLIMB * climbM) / elapsedS).takeIf { it in 0.8..7.0 }

    class Plan(val turnAt: Double, val turnNow: Boolean, val backAtS: Double)

    /**
     * Where to turn ([turnAt], distance along the way out) so that elapsed + rest of the way out + way back ≤ [planS]. [speed] is the
     * flat-equivalent speed. Never past [maxAlong] (the route's own turnaround). [turnNow] when you're already at or past it.
     */
    fun plan(line: NavLine, alongNow: Double, elapsedS: Double, planS: Double, speed: Double, maxAlong: Double): Plan {
        val v = max(0.5, speed)
        fun out(x: Double) = ((x - alongNow) + K_CLIMB * max(0.0, line.upAt(x) - line.upAt(alongNow))) / v
        fun back(x: Double) = (x + K_CLIMB * line.downAt(x)) / v
        fun total(x: Double) = elapsedS + out(x) + back(x)
        val hiLimit = max(alongNow, min(maxAlong, line.total))
        if (total(alongNow) >= planS) return Plan(alongNow, true, total(alongNow))
        if (total(hiLimit) <= planS) return Plan(hiLimit, hiLimit - alongNow < 10, total(hiLimit))
        var lo = alongNow; var hi = hiLimit
        repeat(40) { val mid = (lo + hi) / 2; if (total(mid) <= planS) lo = mid else hi = mid }
        return Plan(lo, lo - alongNow < 10, total(lo))
    }
}

/** Before phone navigation: GPS quality and whether the battery lasts. */
object NavBattery {
    /** Phone navigation, screen mostly off: GPS once a second, a few spoken cues. A cautious figure (typical phones use 6–10%/h). */
    const val PCT_PER_HOUR = 12.0
    const val RESERVE_PCT = 10.0

    fun hoursLeft(pct: Int): Double = max(0.0, pct - RESERVE_PCT) / PCT_PER_HOUR

    fun gpsWord(accM: Float?): String = when {
        accM == null -> "GPS: no fix yet"
        accM <= 12f -> "GPS good"
        accM <= 30f -> "GPS fair"
        else -> "GPS weak"
    }

    /** ("GPS good · battery 64% · enough for 1h30", all good). */
    fun check(pct: Int?, accM: Float?, planMin: Int): Pair<String, Boolean> {
        val gps = gpsWord(accM)
        val gpsOk = accM != null && accM <= 30f
        if (pct == null) return "$gps · battery unknown" to gpsOk
        val leftMin = (hoursLeft(pct) * 60).toInt()
        val enough = leftMin >= planMin
        val bat = if (enough) "enough for ${Fmt.dur(planMin)}" else "only enough for about ${Fmt.dur(leftMin)}"
        return "$gps · battery $pct% · $bat" to (gpsOk && enough)
    }
}

/** "Share run": a text for a contact with a map link and when you expect to be back. */
object NavShare {
    /** Google Maps link through the start, the turnaround (if any) and the end, walking. */
    fun mapLink(start: LL, mid: LL?, end: LL): String {
        fun f(p: LL) = String.format(Locale.US, "%.5f,%.5f", p.lat, p.lon)
        val wp = mid?.let { "&waypoints=" + f(it) } ?: ""
        return "https://www.google.com/maps/dir/?api=1&origin=${f(start)}&destination=${f(end)}$wp&travelmode=walking"
    }

    fun text(title: String, distM: Double, finishClock: String, link: String, checkInClock: String?): String = buildString {
        append("Out for a run: ").append(title).append(", ").append(RGeo.miKm(distM)).append(". ")
        append("Back about ").append(finishClock).append(".\n")
        append("Route: ").append(link)
        if (checkInClock != null) append("\nIf I'm not back by ").append(checkInClock).append(", I'll get a reminder to check in.")
    }

    const val CHECK_IN_TEXT = "All OK, still out on my run. Back soon."
}
