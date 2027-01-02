package dev.subt.trainingwidget

import java.util.Locale
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * The race's course beside your power plan, the pure part (no Android): its heights, its climbs, which of your parts each climb is in, and
 * splitting a part at a climb. A new part's watts are always empty: nothing here suggests a number.
 */
object RaceCourse {
    /** What counts as a climb. */
    const val MIN_LEN_M = 0.25 * RGeo.M_PER_MI
    const val MIN_GAIN_M = 40 * RGeo.M_PER_FT
    const val MIN_GRADE = 0.02
    /** Climbs with a flat or a dip this short between them count as one. */
    const val GAP_M = 0.2 * RGeo.M_PER_MI

    /** Uphill colours on the profile. */
    const val AMBER_GRADE = MIN_GRADE
    const val RED_GRADE = 0.04

    /** Longer than this isn't a course: a broken file whose points jump around the world. */
    const val MAX_LEN_M = 500_000.0

    enum class Heights { FILE, MAP, NONE }

    /** A sustained climb, in metres from the start. The miles are rounded to 0.1, as shown and as used for a split. */
    data class Climb(val fromM: Double, val toM: Double, val gainM: Double) {
        val fromMi: Double get() = tenth(fromM / RGeo.M_PER_MI)
        val toMi: Double get() = tenth(toM / RGeo.M_PER_MI)
        val grade: Double get() = if (toM > fromM) gainM / (toM - fromM) else 0.0
        /** "Mile 15.5–17". */
        val miles: String get() = "Mile ${RaceWeek.num(fromMi)}–${RaceWeek.num(toMi)}"
        /** "Mile 15.5–17: +210 ft (64 m)". */
        val text: String get() = "$miles: ${RouteProfile.upFtM(gainM)}"
        /** "Mile 15.5 to 17.0 (24.9 to 27.4 km)". */
        val where: String get() = String.format(Locale.US, "Mile %.1f to %.1f (%.1f to %.1f km)", fromMi, toMi, fromMi * Fmt.KM_PER_MI, toMi * Fmt.KM_PER_MI)
        val slope: String get() = String.format(Locale.US, "%.1f%%", grade * 100)
    }

    private fun tenth(v: Double) = Math.round(v * 10) / 10.0

    /** The course every 20 m. [upM]: the total climb worked out as the route map does. */
    class Profile(val pts: List<RPoint>, val grades: DoubleArray, val climbs: List<Climb>, val upM: Double?, val heights: Heights) {
        val totalM: Double get() = pts.last().d
        val totalMi: Double get() = totalM / RGeo.M_PER_MI
        fun indexAt(m: Double): Int {
            var lo = 0; var hi = pts.lastIndex
            while (lo < hi) { val mid = (lo + hi) / 2; if (pts[mid].d < m) lo = mid + 1 else hi = mid }
            return if (lo > 0 && m - pts[lo - 1].d < pts[lo].d - m) lo - 1 else lo
        }
        fun climbAt(m: Double): Climb? = climbs.firstOrNull { m >= it.fromM && m <= it.toM }
    }

    /**
     * The profile of a track. The file's own heights when nearly all points have one (a file with only zeros has none), else [terrain]'s;
     * the same steps as the route map, so both show the same total. Null when there is no usable track.
     */
    fun profile(src: List<LL>, ele: List<Double?>, terrain: (List<LL>) -> List<Double?>): Profile? {
        if (src.size < 2) return null
        val len = RouteProfile.length(src)
        if (len < 100 || len > MAX_LEN_M) return null
        val real = ele.any { it != null && it != 0.0 }
        val pts = RouteMatch.points(src, if (real) ele else null)
        if (pts.size < 2) return null
        var from = Heights.FILE
        var h: List<Double?> = pts.map { it.ele }
        if (h.count { it != null } >= pts.size * 0.8) h = RouteProfile.smooth(h, 1)
        else { h = RouteProfile.smooth(terrain(pts.map { LL(it.lat, it.lon) }), 2); from = Heights.MAP }
        if (h.size != pts.size || h.count { it != null } < pts.size * 0.8) return Profile(pts.onEach { it.ele = null }, DoubleArray(pts.size), emptyList(), null, Heights.NONE)
        val up = RouteProfile.climbDrop(h).first
        val full = fill(h)
        pts.forEachIndexed { i, p -> p.ele = full[i] }
        return Profile(pts, RouteProfile.grades(pts, 100.0), climbs(DoubleArray(pts.size) { pts[it].d }, full), up, from)
    }

    /** Missing heights on the line between their neighbours. */
    private fun fill(h: List<Double?>): DoubleArray {
        val out = DoubleArray(h.size)
        var last = -1
        for (i in h.indices) {
            val v = h[i] ?: continue
            out[i] = v
            for (k in last + 1 until i) out[k] = if (last < 0) v else out[last] + (v - out[last]) * (k - last) / (i - last)
            last = i
        }
        if (last >= 0) for (k in last + 1 until h.size) out[k] = out[last]
        return out
    }

    // ================================================================ climbs

    private fun avg(e: DoubleArray, win: Int) = DoubleArray(e.size) { i ->
        val a = max(0, i - win); val b = min(e.size - 1, i + win)
        var s = 0.0
        for (k in a..b) s += e[k]
        s / (b - a + 1)
    }

    /** In "metres above a steady 2% line": how far that may fall before a climb is over, and the least rise worth looking at. */
    private const val DIP = GAP_M * MIN_GRADE
    private const val RISE = 1.5
    /** Points (20 m each) searched either side for a climb's foot and top. */
    private const val CORNER = 5

    /**
     * The sustained climbs of a course with a height every ~20 m. Heights are smoothed first (GPS and map noise). A climb is where the
     * ground rises faster than 2%: it starts where the height above a steady 2% line is lowest and ends where that is highest, so its average
     * is always 2% or more and flat ground before and after isn't part of it. Neighbours with a short dip between them are joined.
     */
    fun climbs(dist: DoubleArray, ele: DoubleArray): List<Climb> {
        val n = min(dist.size, ele.size)
        if (n < 3) return emptyList()
        val smooth = avg(avg(ele, 3), 3)
        val light = avg(ele, 2)
        val s = DoubleArray(n) { smooth[it] - MIN_GRADE * dist[it] }
        val found = ArrayList<IntArray>()
        fun close(lo: Int, hi: Int) {
            // smoothing rounds the foot and the top off: find both corners again nearby (measured from a 1% line, so flat ground stays out)
            fun h(k: Int) = light[k] - MIN_GRADE / 2 * dist[k]
            val a = (max(found.lastOrNull()?.get(1) ?: 0, lo - CORNER)..min(hi, lo + CORNER)).minByOrNull { h(it) } ?: lo
            val b = (max(a, hi - CORNER)..min(n - 1, hi + CORNER)).maxByOrNull { h(it) } ?: hi
            if (b > a) found += intArrayOf(a, b)
        }
        var lo = 0; var hi = -1
        for (i in 1 until n) {
            if (hi < 0) {
                if (s[i] <= s[lo]) lo = i else if (s[i] - s[lo] >= RISE) hi = i
            } else if (s[i] > s[hi]) hi = i
            else if (s[i] < s[lo] || s[hi] - s[i] >= DIP) { close(lo, hi); lo = i; hi = -1 }
        }
        if (hi >= 0) close(lo, hi)

        fun gain(a: Int, b: Int) = light[b] - light[a]
        var k = 0
        while (k < found.size - 1) {
            val x = found[k]; val y = found[k + 1]
            val drop = light[x[1]] - light[y[0]]
            val joined = gain(x[0], y[1])
            if (dist[y[0]] - dist[x[1]] <= GAP_M && drop <= min(gain(x[0], x[1]), gain(y[0], y[1])) / 3 && joined >= MIN_GRADE * (dist[y[1]] - dist[x[0]])) {
                found[k] = intArrayOf(x[0], y[1]); found.removeAt(k + 1)
                if (k > 0) k--
            } else k++
        }
        return found.map { Climb(dist[it[0]], dist[it[1]], gain(it[0], it[1])) }
            .filter { it.toM - it.fromM >= MIN_LEN_M && it.gainM >= MIN_GAIN_M && it.grade >= MIN_GRADE }
    }

    /** The climb called "the big one": clearly (a quarter) bigger than every other; null with one climb or none. */
    fun bigOne(l: List<Climb>): Climb? {
        val s = l.sortedByDescending { it.gainM }
        return s.firstOrNull()?.takeIf { s.size > 1 && it.gainM >= 1.25 * s[1].gainM }
    }

    // ================================================================ your plan

    private fun overlap(s: RaceWeek.Segment, c: Climb) = min(s.toMi, c.toMi) - max(s.fromMi, c.fromMi)

    /** Your parts a climb is in (a part it only brushes doesn't count, unless it's the only one). */
    fun partsOf(plan: List<RaceWeek.Segment>, c: Climb): List<RaceWeek.Segment> {
        val on = plan.filter { overlap(it, c) > 0.005 }.sortedBy { it.fromMi }
        return on.filter { overlap(it, c) > 0.11 }.ifEmpty { listOfNotNull(on.maxByOrNull { overlap(it, c) }) }
    }

    fun climbsIn(plan: List<RaceWeek.Segment>, s: RaceWeek.Segment, l: List<Climb>): List<Climb> = l.filter { s in partsOf(plan, it) }
    fun climbsOutside(plan: List<RaceWeek.Segment>, l: List<Climb>): List<Climb> = l.filter { partsOf(plan, it).isEmpty() }

    fun planHere(plan: List<RaceWeek.Segment>, c: Climb): String =
        partsOf(plan, c).map { it.watts }.ifEmpty { listOf("Not in your plan") }.fold(ArrayList<String>()) { o, w -> if (o.lastOrNull() != w) o += w; o }.joinToString(", then ")

    /** Your part at a mile (the later one where two touch). */
    fun partAt(plan: List<RaceWeek.Segment>, mi: Double): RaceWeek.Segment? = plan.filter { mi >= it.fromMi && mi <= it.toMi }.maxByOrNull { it.fromMi }

    /** The miles your plan changes at, inside the course. */
    fun changes(plan: List<RaceWeek.Segment>, totalMi: Double): List<Double> {
        val out = ArrayList<Double>()
        for (m in plan.flatMap { listOf(it.fromMi, it.toMi) }.sorted()) if (m > 0.02 && m < totalMi - 0.02 && plan.any { abs(it.fromMi - m) < 0.005 } && (out.isEmpty() || m - out.last() > 0.005)) out += m
        return out
    }

    /**
     * Your plan with the climb as its own part, its watts empty. The parts it cuts keep their watts, heart rate cap and note on both sides,
     * and the cap carries over to the climb. A part wholly inside the climb stays as it is; gaps in the plan are filled only along the climb.
     * An edge within 0.1 mi of one of your boundaries uses that boundary. Null when there is nothing to split.
     */
    fun split(plan: List<RaceWeek.Segment>, c: Climb): List<RaceWeek.Segment>? {
        val edges = plan.flatMap { listOf(it.fromMi, it.toMi) } + 0.0
        fun snap(v: Double) = edges.minByOrNull { abs(it - v) }?.takeIf { abs(it - v) <= 0.1001 } ?: v
        var a = snap(c.fromMi); var b = snap(c.toMi)
        if (b - a < MIN_PART) { a = c.fromMi; b = c.toMi }   // a short climb across one boundary
        if (b - a < MIN_PART) return null
        val inside = plan.filter { it.fromMi >= a - EPS && it.toMi <= b + EPS }.sortedBy { it.fromMi }
        val cut = plan.filter { it !in inside && it.toMi > a + EPS && it.fromMi < b - EPS }
        val empty = ArrayList<RaceWeek.Segment>()
        fun put(from: Double, to: Double) {
            if (to - from < MIN_PART) return
            val cap = cut.filter { it.toMi > from + EPS && it.fromMi < to - EPS }.map { it.hrCap }.distinct().singleOrNull()
            empty += RaceWeek.Segment(from, to, null, null, cap)
        }
        var at = a
        for (s in inside) { put(at, s.fromMi); at = max(at, s.toMi) }
        put(at, b)
        if (empty.isEmpty()) return null
        val kept = cut.flatMap { s ->
            listOfNotNull(if (s.fromMi < a - EPS) s.copy(toMi = a) else null, if (s.toMi > b + EPS) s.copy(fromMi = b) else null)
        }
        return (plan.filter { it !in cut } + kept + empty).sortedBy { it.fromMi }
    }
    private const val EPS = 0.005
    private const val MIN_PART = 0.05

    /** The climb the button on the card splits: the biggest one that isn't its own part yet. */
    fun toSplit(plan: List<RaceWeek.Segment>, l: List<Climb>): Climb? = l.sortedByDescending { it.gainM }.firstOrNull { split(plan, it) != null }

    // ================================================================ words

    /** "Course is 25.4 mi (40.9 km), race is 26.2 mi (42.2 km)" when they differ by more than 3%. */
    fun mismatch(courseM: Double, raceM: Double?): String? {
        if (raceM == null || raceM <= 0 || abs(courseM - raceM) / raceM <= 0.03) return null
        return "Course is ${Fmt.dist(courseM)}, race is ${Fmt.dist(raceM)}"
    }

    /** The race's distance: the event's own, else a standard one from its name. */
    fun raceM(r: Race): Double? = r.distanceM?.takeIf { it > 0 } ?: RaceDistance.of(null, r.name).metres.takeIf { it > 0 }

    /** "26.2 mi (42.2 km) · 900 ft (274 m) up". */
    fun sizeText(totalM: Double, upM: Double?): String = Fmt.dist(totalM) + (upM?.let { " · ${RouteProfile.ftM(it)} up" } ?: "")

    fun note(h: Heights): String = "A climb is at least 0.25 mi (0.4 km) long and 40 ft (12 m) up, at 2% or more on average. Climbs with only a short dip or flat " +
        "between them (up to 0.2 mi, 0.3 km) count as one. Heights are smoothed first, so GPS noise isn't counted as climbing. " +
        "Amber is 2% uphill or steeper, red is 4% or steeper. " +
        when (h) { Heights.FILE -> "Heights are the course file's own."; Heights.MAP -> "The course file has no heights, so these come from map terrain."; Heights.NONE -> "" }

    /** Miles between the marks under the profile. */
    fun tick(totalMi: Double): Double = when { totalMi > 60 -> 20.0; totalMi > 30 -> 10.0; totalMi > 12 -> 5.0; totalMi > 6 -> 2.0; totalMi > 2 -> 1.0; else -> 0.5 }

    /** The scrub label at point [i], and whether each line is about your watts. */
    fun scrub(p: Profile, plan: List<RaceWeek.Segment>, i: Int): List<Pair<String, Boolean>> {
        val pt = p.pts[i]
        val mi = pt.d / RGeo.M_PER_MI
        val out = arrayListOf(String.format(Locale.US, "Mile %.1f (%.1f km)", mi, pt.d / 1000) to false)
        pt.ele?.let { out += "${heightText(it)} · ${RouteProfile.gradeText(p.grades[i])}" to false }
        partAt(plan, mi)?.let { out += (if (it.filled) it.watts else "no watts yet") to true }
        return out
    }

    private fun heightText(m: Double): String = String.format(Locale.US, "%,d ft (%,d m)", (m / RGeo.M_PER_FT).roundToInt(), m.roundToInt())
}

/**
 * Reads a GPX file you picked (pure). A plain scan in one pass, so a huge or broken file can't hang it, and nothing in the file is ever
 * followed or expanded: a file with a DOCTYPE or entities is refused. What is kept is a clean copy with only the track and its heights.
 */
object RaceGpx {
    const val MAX_BYTES = 10_000_000
    const val TOO_BIG = "That file is over 10 MB. Pick a smaller GPX file."
    const val NOT_GPX = "That isn't a GPX file."
    const val BROKEN = "That GPX file is damaged or cut short. Export it again."
    const val NO_TRACK = "That GPX file has no route line in it."
    const val TOO_LONG = "That route is over 300 mi (500 km), so it can't be a race course."

    /** Its message is for the screen. */
    class Bad(message: String) : Exception(message)
    class Clean(val name: String?, val pts: List<NavGpx.Pt>) {
        fun gpx(title: String): String = NavGpx.course(title, pts, emptyList())
    }

    fun read(b: ByteArray): Clean {
        if (b.size > MAX_BYTES) throw Bad(TOO_BIG)
        fun at(i: Int) = if (i < b.size) b[i].toInt() and 0xFF else -1
        val utf16 = (at(0) == 0xFF && at(1) == 0xFE) || (at(0) == 0xFE && at(1) == 0xFF)
        return read(String(b, if (utf16) Charsets.UTF_16 else Charsets.UTF_8).removePrefix("\uFEFF"))
    }

    private val LAT = Regex("\\slat\\s*=\\s*[\"']([^\"']*)[\"']")
    private val LON = Regex("\\slon\\s*=\\s*[\"']([^\"']*)[\"']")

    fun read(t: String): Clean {
        if (t.contains("<!DOCTYPE", ignoreCase = true) || t.contains("<!ENTITY", ignoreCase = true)) throw Bad(NOT_GPX)
        val trk = ArrayList<NavGpx.Pt>(); val rte = ArrayList<NavGpx.Pt>()
        var name: String? = null
        var root = false; var ended = false
        var inPoint: String? = null; var inWpt = false
        var lat: Double? = null; var lon: Double? = null; var ele: Double? = null
        var textFrom = -1
        fun endPoint() {
            val la = lat; val lo = lon
            if (la != null && lo != null && la in -90.0..90.0 && lo in -180.0..180.0) (if (inPoint == "trkpt") trk else rte) += NavGpx.Pt(la, lo, ele, null)
            inPoint = null
        }
        var i = 0
        while (!ended) {
            val lt = t.indexOf('<', i)
            if (lt < 0) break
            val skip = when { t.startsWith("<!--", lt) -> "-->"; t.startsWith("<![CDATA[", lt) -> "]]>"; t.startsWith("<?", lt) -> "?>"; else -> null }
            if (skip != null) {
                val e = t.indexOf(skip, lt + 2)
                if (e < 0) throw Bad(if (root) BROKEN else NOT_GPX)
                i = e + skip.length
                continue
            }
            // the tag's end, not counting a ">" inside quotes
            var gt = lt + 1; var quote = ' '
            while (gt < t.length) {
                val c = t[gt]
                if (quote != ' ') { if (c == quote) quote = ' ' } else if (c == '"' || c == '\'') quote = c else if (c == '>') break
                gt++
            }
            if (gt >= t.length) throw Bad(if (root) BROKEN else NOT_GPX)
            val closing = t[lt + 1] == '/'
            var n = if (closing) lt + 2 else lt + 1
            val n0 = n
            while (n < gt && !t[n].isWhitespace() && t[n] != '/') n++
            val tag = t.substring(n0, n).substringAfter(':')
            val alone = !closing && t[gt - 1] == '/'
            if (!root) { if (tag != "gpx" || closing) throw Bad(NOT_GPX); root = true }
            when (tag) {
                "gpx" -> if (closing || alone) ended = true
                "wpt" -> inWpt = !closing && !alone
                "trkpt", "rtept" -> if (closing) { if (inPoint != tag) throw Bad(BROKEN); endPoint() } else {
                    if (inPoint != null) throw Bad(BROKEN)
                    val attrs = t.substring(n, gt)
                    inPoint = tag; ele = null
                    lat = LAT.find(attrs)?.groupValues?.get(1)?.trim()?.toDoubleOrNull()
                    lon = LON.find(attrs)?.groupValues?.get(1)?.trim()?.toDoubleOrNull()
                    if (alone) endPoint()
                }
                "ele" -> if (closing && textFrom >= 0) { if (inPoint != null) ele = t.substring(textFrom, lt).trim().toDoubleOrNull()?.takeIf { it in -500.0..9000.0 } }
                "name" -> if (closing && textFrom >= 0 && name == null && inPoint == null && !inWpt) name = NavGpx.unescape(t.substring(textFrom, lt)).trim().take(80).ifBlank { null }
            }
            textFrom = if (!closing && !alone && (tag == "ele" || tag == "name")) gt + 1 else -1
            // a CDATA name is skipped above without losing where the text began
            i = gt + 1
        }
        if (!root) throw Bad(NOT_GPX)
        if (!ended) throw Bad(BROKEN)
        val pts = trk.ifEmpty { rte }
        var len = 0.0
        for (k in 1 until pts.size) len += RGeo.dist(pts[k - 1].lat, pts[k - 1].lon, pts[k].lat, pts[k].lon)
        if (len < 100) throw Bad(NO_TRACK)
        if (len > RaceCourse.MAX_LEN_M) throw Bad(TOO_LONG)
        return Clean(name, thin(pts, max(3.0, len / 20_000)))
    }

    /** Points at least [step] m apart, the last one kept: a one-second track gets small enough for the backup. */
    private fun thin(l: List<NavGpx.Pt>, step: Double): List<NavGpx.Pt> {
        val out = arrayListOf(l[0])
        for (k in 1 until l.size) {
            val a = out.last(); val b = l[k]
            if (RGeo.dist(a.lat, a.lon, b.lat, b.lon) >= step) out += b
        }
        if (out.last() !== l.last()) { if (out.size > 1) out[out.size - 1] = l.last() else out += l.last() }
        return out
    }
}
