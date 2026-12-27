package dev.subt.trainingwidget

import org.json.JSONArray
import org.json.JSONObject
import java.net.URLEncoder
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.format.TextStyle
import java.time.temporal.TemporalAdjusters
import java.util.Locale
import kotlin.math.roundToInt

/** One hike: from your "Hikes" note (ratings looked up on AllTrails) or a named hiking trail on OpenStreetMap (no rating). */
data class Hike(
    val name: String,
    /** The heading it stood under in the note: a town, or "Home". */
    val base: String,
    val rating: Double? = null, val reviews: Int? = null,
    val lengthM: Double? = null, val climbM: Double? = null, val minutes: Int? = null,
    val type: String? = null, val features: List<String> = emptyList(),
    /** Where it starts, in words ("Oak Park, Town A"), used to find it on the map when [start] isn't given. */
    val where: String? = null, val start: LL? = null, val link: String? = null, val closed: String? = null, val osm: Boolean = false,
    /** Where to eat after it, in the note's words: "Curry House A Old Town (Indian 4.5)". */
    val eat: String? = null,
    /** The note's lines under it: a checked start, where to meet, parking, hours, what it is like and why. */
    val info: HikeInfo? = null,
) {
    val id: String get() = (name.trim() + "|" + base.trim()).lowercase()
    val kids: Boolean get() = has("kid") || stroller
    val stroller: Boolean get() = has("stroller")
    val waterfall: Boolean get() = has("waterfall")
    val beach: Boolean get() = has("beach")
    val shade: Boolean get() = has("forest") || has("shad") || has("wood")
    /** An hour or less, or up to 2 miles when the time isn't known. */
    val short: Boolean get() = minutes?.let { it <= 60 } ?: lengthM?.let { it <= 2.05 * RGeo.M_PER_MI } ?: false
    val fullyClosed: Boolean get() = closed != null && !closed.contains("part", true)
    private fun has(w: String) = features.any { it.contains(w, true) }

    /** The time on the trail: AllTrails' average, else 30 min a mile plus 30 min per 1,000 ft of climb. */
    val timeMin: Int? get() = minutes ?: lengthM?.let { (it / RGeo.M_PER_MI * 30 + (climbM ?: 0.0) / 304.8 * 30).roundToInt() }

    fun toJson(): JSONObject = JSONObject().put("n", name).put("b", base).putOpt("r", rating).putOpt("v", reviews).putOpt("l", lengthM).putOpt("c", climbM).putOpt("m", minutes)
        .putOpt("t", type).put("f", JSONArray(features)).putOpt("w", where).putOpt("la", start?.lat).putOpt("lo", start?.lon).putOpt("u", link).putOpt("x", closed).put("o", osm).putOpt("e", eat).putOpt("i", info?.toJson())

    companion object {
        fun fromJson(o: JSONObject): Hike? = runCatching {
            fun s(k: String) = if (o.has(k) && !o.isNull(k)) o.getString(k) else null
            fun d(k: String) = if (o.has(k) && !o.isNull(k)) o.getDouble(k) else null
            val f = o.optJSONArray("f")
            val all = if (f == null) emptyList() else (0 until f.length()).map { f.getString(it) }
            val la = d("la"); val lo = d("lo")
            Hike(o.getString("n"), o.optString("b"), d("r"), d("v")?.toInt(), d("l"), d("c"), d("m")?.toInt(), s("t"),
                all.filter { !it.startsWith("eat:", true) }, s("w"), if (la != null && lo != null) LL(la, lo) else null, s("u"), s("x"), o.optBoolean("o"), s("e") ?: all.firstOrNull { it.startsWith("eat:", true) }?.drop(4)?.trim(), HikeInfo.fromJson(o.optJSONObject("i")))
        }.getOrNull()
    }
}

/** Getting to a hike by car. [about]: worked out from the straight line, not from a road map. */
data class HikeDrive(val meters: Double, val minutes: Int, val about: Boolean)

/** The Hikes page's rules: the note, what is worth the drive, filters and order, the better day, the day's times. Pure. */
object Hikes {
    const val NOTE_NAME = "Hikes"
    const val HOME = "Home"
    const val MAX_DRIVE_MIN = 120
    const val PARK_MIN = 10

    // ================================================================ the note

    class Note(val hikes: List<Hike>, val today: List<Pair<LocalDate, LocalDate>>, val updated: LocalDate?, val unread: Int, val places: List<Eat> = emptyList())

    private val RATING = Regex("""^[★*]?\s*([0-5](?:\.\d)?)\s*[★*]?$""")
    private val REVIEWS = Regex("""^([\d,]+)\s*reviews?$""", RegexOption.IGNORE_CASE)
    private val LENGTH = Regex("""^([\d.]+)\s*(mi|miles?|km)\b.*$""", RegexOption.IGNORE_CASE)
    private val CLIMB = Regex("""^\+?([\d,]+)\s*(ft|feet|m)\b.*$""", RegexOption.IGNORE_CASE)
    private val HM = Regex("""^(\d{1,2})h\s*(\d{1,2})?m?$""", RegexOption.IGNORE_CASE)
    private val MIN = Regex("""^(\d{1,3})(?:\s*min|m)$""", RegexOption.IGNORE_CASE)
    private val START = Regex("""^start:?\s*(-?\d{1,2}(?:\.\d+)?)\s*,\s*(-?\d{1,3}(?:\.\d+)?)$""", RegexOption.IGNORE_CASE)
    private val DATES = Regex("""(\d{4}-\d{2}-\d{2})(?:\s*\.\.\s*(\d{4}-\d{2}-\d{2}))?""")
    private val TYPES = listOf("loop", "out & back", "out and back", "point to point", "one way")

    /**
     * "# Town" starts a town's list ("# Home" for home). A hike is one line with | between its parts: the name first, then in any order
     * ★ rating, "120 reviews", "3.1 mi", "420 ft", "1h30" or "90 min", loop / out & back, "start 34.123,-118.456", "at Park, Town",
     * a link, "closed: …", and a list of what it has (kids, stroller, waterfall, beach, forest). "today: 2030-01-05..2030-01-06"
     * puts hikes on Today for those days; "updated: 2030-01-02" is when the ratings were looked up. "eat: Curry House A (Indian 4.5)" on a
     * hike is where to eat after it. Lines right under a hike, without |, say more about it ([HikeInfo]). A line "Food" or "Gyms" starts a list of places for the town, one a line ([Eats.line]), up to an empty line.
     */
    fun parse(text: String): Note {
        var base = HOME; var updated: LocalDate? = null; var bad = 0
        var above = false           // the line above belongs to the last hike
        var gyms: Boolean? = null   // inside a list of places: true for gyms, false for food
        val eats = ArrayList<Eat>()
        val out = ArrayList<Hike>(); val days = ArrayList<Pair<LocalDate, LocalDate>>()
        for (raw in text.lines()) {
            val l = raw.trim()
            if (l.isEmpty()) { gyms = null; above = false; continue }
            if (l.startsWith("#")) { gyms = null; above = false; base = l.trimStart('#').trim().ifEmpty { HOME }; continue }
            val low = l.lowercase()
            val more = if (above && '|' !in l) (out.last().info ?: HikeInfo.NONE).with(l) else null
            if (more != null) { out[out.lastIndex] = out.last().copy(info = more.takeIf { !it.empty }); continue }
            above = false
            if (low.startsWith("today:")) {
                for (m in DATES.findAll(l)) runCatching { val a = LocalDate.parse(m.groupValues[1]); val b = m.groupValues[2].takeIf { it.isNotEmpty() }?.let { LocalDate.parse(it) } ?: a; if (!b.isBefore(a)) days += a to b }
                continue
            }
            if (low.startsWith("updated:")) { updated = runCatching { LocalDate.parse(DATES.find(l)!!.groupValues[1]) }.getOrNull(); continue }
            if ('|' !in l) {
                val g = Eats.heading(l)
                if (g != null) { gyms = g; continue }
                val e = gyms?.let { Eats.line(l, base, it) }
                if (e != null) { eats += e; continue }
            }
            if ('|' !in l) { if (low.startsWith("- ")) bad++; continue }
            gyms = null
            val h = line(l.removePrefix("- "), base)
            if (h == null) bad++ else { out += h; above = true }
        }
        return Note(out.distinctBy { it.id }, days, updated, bad, eats.distinctBy { it.id })
    }

    private fun line(l: String, base: String): Hike? {
        val p = l.split('|').map { it.trim() }.filter { it.isNotEmpty() }
        val name = p.firstOrNull()?.takeIf { it.any { c -> c.isLetter() } } ?: return null
        var h = Hike(name.replace(Regex("""\s*\[closed]\s*""", RegexOption.IGNORE_CASE), " ").trim(), base, closed = if (name.contains("[closed]", true)) "Closed" else null)
        for (s in p.drop(1)) {
            val low = s.lowercase()
            val rat = RATING.find(s); val rev = REVIEWS.find(s); val len = LENGTH.find(s); val clb = CLIMB.find(s); val hm = HM.find(s); val mn = MIN.find(s); val st = START.find(s)
            h = when {
                low.startsWith("http://") || low.startsWith("https://") -> h.copy(link = s)
                low.startsWith("closed") || low.startsWith("partly closed") || low.startsWith("partial closure") -> h.copy(closed = s.replaceFirstChar { it.uppercase() })
                st != null -> { val la = st.groupValues[1].toDouble(); val lo = st.groupValues[2].toDouble(); if (la in -90.0..90.0 && lo in -180.0..180.0) h.copy(start = LL(la, lo)) else h }
                low.startsWith("at ") || low.startsWith("at:") || low.startsWith("start") -> h.copy(where = s.drop(if (low.startsWith("start")) 5 else 2).trim(' ', ':').ifEmpty { null })
                rat != null -> h.copy(rating = rat.groupValues[1].toDouble())
                rev != null -> h.copy(reviews = rev.groupValues[1].replace(",", "").toIntOrNull())
                len != null -> h.copy(lengthM = len.groupValues[1].toDoubleOrNull()?.let { if (len.groupValues[2].equals("km", true)) it * 1000 else it * RGeo.M_PER_MI })
                hm != null -> h.copy(minutes = hm.groupValues[1].toInt() * 60 + (hm.groupValues[2].toIntOrNull() ?: 0))
                mn != null -> h.copy(minutes = mn.groupValues[1].toInt())
                clb != null -> h.copy(climbM = clb.groupValues[1].replace(",", "").toDoubleOrNull()?.let { if (clb.groupValues[2].equals("m", true)) it else it * RGeo.M_PER_FT })
                low.startsWith("eat:") -> h.copy(eat = s.drop(4).trim().ifEmpty { null })
                low in TYPES -> h.copy(type = if (low == "out and back") "out & back" else low)
                else -> h.copy(features = (h.features + s.split(',').map { it.trim() }.filter { it.isNotEmpty() && it.length <= 40 }).distinct())
            }
        }
        return h
    }

    /** The hikes listed for [town] ("Town A" also finds "# Town A, CA"). */
    fun forBase(all: List<Hike>, town: String): List<Hike> {
        fun key(s: String) = s.substringBefore(',').trim().lowercase()
        return all.filter { key(it.base) == key(town) }
    }

    // ================================================================ the drive

    /** About how long, from the straight line: roads are a third longer; slow in town, faster the further you go. */
    fun about(from: LL, to: LL): HikeDrive {
        val road = RGeo.dist(from.lat, from.lon, to.lat, to.lon) * 1.33
        val km = road / 1000
        val min = if (km <= 15) km / 35 * 60 else 15.0 / 35 * 60 + if (km <= 60) (km - 15) / 65 * 60 else 45.0 / 65 * 60 + (km - 60) / 85 * 60
        return HikeDrive(road, (min + 2).roundToInt(), true)
    }

    /** "35 min drive · 19 mi (31 km)". */
    fun driveText(d: HikeDrive): String = "${if (d.about) "about " else ""}${dur(d.minutes)} drive · ${RouteProfile.miKm(d.meters)}"
    /** "35 min", "1h40". */
    fun dur(m: Int): String = if (m < 60) "$m min" else Fmt.dur(m)

    // ================================================================ how far is worth it

    /** What a hike needs to be worth a drive up to [miles] (null: up to 2 hours). */
    data class Tier(val miles: Int?, val rating: Double, val reviews: Int) {
        val need: String get() = if (rating > 5) "never" else "★ $rating" + if (reviews > 0) " and ${fmt(reviews)}+ reviews" else ""
        val label: String get() = if (miles == null) "Further, up to 2 hours" else "Up to $miles mi (${(miles * 1.609).roundToInt()} km)"
    }
    val TIERS = listOf(Tier(10, 4.3, 0), Tier(25, 4.5, 200), Tier(50, 4.7, 500), Tier(null, 4.8, 1000))
    /** What a tier can be set to. */
    val CHOICES = listOf(4.0 to 0, 4.3 to 0, 4.5 to 200, 4.6 to 200, 4.7 to 500, 4.8 to 500, 4.8 to 1000, 9.0 to 0)

    fun tierFor(d: HikeDrive, t: List<Tier> = TIERS): Tier = t.firstOrNull { it.miles != null && d.meters <= it.miles * RGeo.M_PER_MI } ?: t.last()
    fun worth(h: Hike, d: HikeDrive, t: List<Tier> = TIERS): Boolean {
        if (d.minutes > MAX_DRIVE_MIN || h.fullyClosed) return false
        val x = tierFor(d, t)
        return (h.rating ?: return false) >= x.rating - 1e-9 && (x.reviews == 0 || (h.reviews ?: 0) >= x.reviews)
    }

    fun tiersToText(t: List<Tier>): String = t.joinToString(";") { "${it.rating},${it.reviews}" }
    fun tiersFrom(s: String?): List<Tier> {
        val v = s?.split(';')?.mapNotNull { p -> p.split(',').let { a -> val r = a.getOrNull(0)?.toDoubleOrNull(); val n = a.getOrNull(1)?.toIntOrNull(); if (r != null && n != null) r to n else null } }
        return if (v == null || v.size != TIERS.size) TIERS else TIERS.mapIndexed { i, t -> t.copy(rating = v[i].first, reviews = v[i].second) }
    }

    // ================================================================ list

    /** A hike as listed: with its drive (null: its start couldn't be found on the map). */
    class Item(val hike: Hike, val start: LL?, val drive: HikeDrive?, val worth: Boolean, val approx: Boolean = false)

    enum class Filter(val label: String) {
        HOUR("≤ 1h drive"), KIDS("Kids"), STROLLER("Stroller"), SHORT("Short"), SHADE("Shade"), WATERFALL("Waterfall"), BEACH("Beach"), OPEN("No closures");
        fun ok(i: Item): Boolean = when (this) {
            HOUR -> i.drive != null && i.drive.minutes <= 60; KIDS -> i.hike.kids; STROLLER -> i.hike.stroller; SHORT -> i.hike.short; SHADE -> i.hike.shade
            WATERFALL -> i.hike.waterfall; BEACH -> i.hike.beach; OPEN -> i.hike.closed == null
        }
    }
    enum class Sort(val label: String) { WORTH("Worth the drive"), NEAR("Closest"), RATED("Best rated"), KIDS("Kids first"), SHADE("Shade first"), QUICK("Shortest hike") }

    /** [f] all apply. Rated hikes come before unrated ones in every order. */
    fun list(all: List<Item>, f: Set<Filter>, s: Sort): List<Item> {
        val l = all.filter { i -> (i.drive == null || i.drive.minutes <= MAX_DRIVE_MIN) && f.all { it.ok(i) } }
        val byWorth = compareByDescending<Item> { it.worth }.thenByDescending { score(it) }
        val by = when (s) {
            Sort.WORTH -> byWorth
            Sort.NEAR -> compareBy<Item> { it.drive?.minutes ?: 9999 }
            Sort.RATED -> compareByDescending<Item> { it.hike.rating ?: 0.0 }.thenByDescending { it.hike.reviews ?: 0 }
            Sort.KIDS -> compareByDescending<Item> { (if (it.hike.kids) 2 else 0) + (if (it.hike.stroller) 1 else 0) }.then(byWorth)
            Sort.SHADE -> compareByDescending<Item> { it.hike.shade }.then(byWorth)
            Sort.QUICK -> compareBy<Item> { it.hike.timeMin ?: 9999 }
        }
        return l.sortedWith(compareByDescending<Item> { it.hike.rating != null }.then(by))
    }

    /** Rating against the drive: an hour more of driving has to bring 0.3 of a star. */
    internal fun score(i: Item): Double = (i.hike.rating ?: 0.0) - (i.drive?.minutes ?: 90) / 60.0 * 0.3 - (if (i.hike.closed != null) 0.3 else 0.0)

    /** Why it's here, in a few words. */
    fun why(i: Item, all: List<Item>): String? {
        val d = i.drive ?: return "Where it starts isn't on the map yet"
        if (i.hike.rating == null) return "No rating (from OpenStreetMap)"
        if (!i.worth) return if (i.hike.fullyClosed) null else "Below your rule for this distance"
        val top = all.filter { it.worth }.maxByOrNull { it.hike.rating ?: 0.0 }?.hike?.rating
        return when {
            d.minutes >= 60 && i.hike.rating == top -> "Far, but among the best rated within 2 hours"
            all.filter { it.worth && it.drive != null }.minByOrNull { it.drive!!.minutes } === i -> "Closest good one"
            i.hike.stroller -> "Works with a stroller"
            else -> "Worth the drive"
        }
    }

    fun fmt(n: Int): String = String.format(Locale.US, "%,d", n)
    /** "5.2 mi (8.4 km) · +1240 ft (378 m) · 2h30 · loop". */
    fun facts(h: Hike): String = listOfNotNull(h.lengthM?.let { RouteProfile.miKm(it) }, h.climbM?.let { Fmt.elev(it) }, h.timeMin?.let { (if (h.minutes == null) "about " else "") + dur(it) }, h.type).joinToString(" · ")
    fun ago(d: LocalDate, today: LocalDate): String = when (val n = java.time.temporal.ChronoUnit.DAYS.between(d, today)) { in Long.MIN_VALUE..0L -> "today"; 1L -> "yesterday"; in 2L..45L -> "$n days ago"; else -> "${n / 30} months ago" }

    // ================================================================ on the way between two towns

    /** A hike between two towns: how much longer the drive gets, and how far along it is (0 start … 1 end). */
    class Stop(val item: Item, val extraMin: Int, val along: Double)

    fun onTheWay(from: LL, to: LL, hikes: List<Pair<Hike, LL>>, maxExtra: Int = 45): List<Stop> {
        val direct = about(from, to)
        if (direct.minutes < 30) return emptyList()
        return hikes.filter { !it.first.fullyClosed }.mapNotNull { (h, at) ->
            val a = about(from, at); val b = about(at, to)
            // the extra road at 50 km/h, plus 5 min to turn off and back on
            val extra = ((a.meters + b.meters - direct.meters).coerceAtLeast(0.0) / 1000 / 50 * 60 + 5).roundToInt()
            // in one of the two towns: it is that town's own list
            if (extra > maxExtra || a.minutes < 15 || b.minutes < 15) null else Stop(Item(h, at, a, true), extra, a.meters / (a.meters + b.meters))
        }.sortedWith(compareByDescending<Stop> { (it.item.hike.rating ?: 0.0) - it.extraMin / 60.0 })
    }
    fun alongWord(f: Double): String = when { f < 0.35 -> "near the start"; f < 0.65 -> "about halfway"; else -> "near the end" }

    // ================================================================ which day

    /** A day's weather between 09:00 and 17:00, its sunset and the run planned that day. */
    class DayWx(val date: LocalDate, val hiC: Double?, val rainPct: Int?, val rainFrom: Int?, val sunset: Int?, val runMin: Int, val runName: String?)

    fun dayWx(date: LocalDate, hours: List<Weather.Combined>, zone: java.time.ZoneId, sunset: Int?, runMin: Int, runName: String?): DayWx {
        val h = hours.map { java.time.Instant.ofEpochSecond(it.t).atZone(zone) to it }.filter { it.first.toLocalDate() == date && it.first.hour in 9..16 }
        return DayWx(date, h.mapNotNull { it.second.temp }.maxOrNull(), if (h.isEmpty()) null else h.maxOf { it.second.rainPct }.roundToInt(),
            h.firstOrNull { it.second.rainPct >= 50 || it.second.rainMm >= 0.3 }?.first?.hour, sunset, runMin, runName)
    }

    /** Higher is worse: rain first, then a long or hard-to-fit run, then heat and cold. */
    internal fun cost(d: DayWx): Double = (d.rainPct ?: 30).toDouble() + (if (d.runMin >= 90) 35 else if (d.runMin > 0) 8 else 0) +
        (d.hiC?.let { if (it > 27) (it - 27) * 4 else if (it < 5) (5 - it) * 3 else 0.0 } ?: 0.0)

    /** The better of the days, or null when there's little in it or no forecast. */
    fun better(l: List<DayWx>): DayWx? {
        if (l.size < 2 || l.any { it.rainPct == null }) return null
        val s = l.sortedBy { cost(it) }
        return s[0].takeIf { cost(s[1]) - cost(s[0]) >= 8 }
    }

    fun dayName(d: LocalDate): String = d.dayOfWeek.getDisplayName(TextStyle.SHORT, Locale.US)
    fun dayText(d: DayWx): String = if (d.hiC == null) "no forecast yet" + (d.sunset?.let { " · sunset ${RGeo.hhmm(it)}" } ?: "") else
        listOfNotNull(Fmt.temp(d.hiC), d.rainFrom?.let { "rain from ${RGeo.hhmm(it * 60)}" } ?: if ((d.rainPct ?: 0) >= 20) "${d.rainPct}% rain" else "dry", d.sunset?.let { "sunset ${RGeo.hhmm(it)}" }).joinToString(" · ")

    /** The Saturday and Sunday of this weekend (today's, when it is one); [weeks] later for the next ones. */
    fun weekend(today: LocalDate, weeks: Int = 0): Pair<LocalDate, LocalDate> {
        val sat = if (today.dayOfWeek == DayOfWeek.SUNDAY) today.minusDays(1) else today.with(TemporalAdjusters.nextOrSame(DayOfWeek.SATURDAY))
        return sat.plusWeeks(weeks.toLong()) to sat.plusWeeks(weeks.toLong()).plusDays(1)
    }

    // ================================================================ on Today

    /** [once]: the weekends you switched on, by their Saturday. */
    class TodayRule(val trip: Boolean, val every: Boolean, val once: Set<LocalDate>, val note: List<Pair<LocalDate, LocalDate>>)

    fun onToday(r: TodayRule, today: LocalDate, travelling: Boolean): Boolean {
        val we = today.dayOfWeek == DayOfWeek.SATURDAY || today.dayOfWeek == DayOfWeek.SUNDAY
        return (r.trip && travelling) || (we && (r.every || weekend(today).first in r.once)) || r.note.any { !today.isBefore(it.first) && !today.isAfter(it.second) }
    }

    // ================================================================ the day

    /** A place to pair with the hike. */
    data class Fun(val name: String, val kind: String, val at: LL, val meters: Double)

    /** What you set for a day: when the hike starts, when you want to be back, the extra time with kids, and one more stop. Minutes of the day. */
    data class Plan(val hikeId: String, val name: String, val date: LocalDate, val start: Int, val backBy: Int?, val extra: Int, val stop: Fun?, val stopMin: Int,
                    val driveMin: Int, val driveM: Double, val hikeMin: Int, val hikeM: Double, val at: LL?, val from: String, val about: Boolean) {
        fun toJson(): JSONObject = JSONObject().put("i", hikeId).put("n", name).put("d", date.toString()).put("s", start).putOpt("b", backBy).put("x", extra)
            .put("sm", stopMin).put("dm", driveMin).put("dd", driveM).put("hm", hikeMin).put("hd", hikeM).putOpt("la", at?.lat).putOpt("lo", at?.lon).put("f", from).put("ab", about).apply {
                stop?.let { put("p", JSONObject().put("n", it.name).put("k", it.kind).put("la", it.at.lat).put("lo", it.at.lon).put("m", it.meters)) }
            }
        companion object {
            fun fromJson(o: JSONObject): Plan? = runCatching {
                val p = o.optJSONObject("p")
                Plan(o.getString("i"), o.getString("n"), LocalDate.parse(o.getString("d")), o.getInt("s"), if (o.has("b")) o.getInt("b") else null, o.optInt("x"),
                    p?.let { Fun(it.getString("n"), it.optString("k"), LL(it.getDouble("la"), it.getDouble("lo")), it.optDouble("m", 0.0)) }, o.optInt("sm", 45),
                    o.getInt("dm"), o.getDouble("dd"), o.getInt("hm"), o.getDouble("hd"), if (o.has("la")) LL(o.getDouble("la"), o.getDouble("lo")) else null, o.optString("f"), o.optBoolean("ab"))
            }.getOrNull()
        }
    }

    class Step(val at: Int, val text: String, val main: Boolean)
    /** [back]: when you're back. [driveM]: all the driving, there and back. [spare]: minutes left before "back by" (negative: late). */
    class Day(val steps: List<Step>, val leave: Int, val hikeEnd: Int, val back: Int, val driveM: Double, val spare: Int?, val latestStart: Int?)

    /** The extra stop sits by the trail: its short drive is worked out, and the way home is taken as the way out. */
    fun day(p: Plan): Day {
        val leave = p.start - PARK_MIN - p.driveMin
        val steps = ArrayList<Step>()
        steps += Step(leave, "Leave · ${dur(p.driveMin)} drive, $PARK_MIN min to park", false)
        steps += Step(p.start, "Hike · ${dur(p.hikeMin)}", true)
        var t = p.start + p.hikeMin
        val end = t
        if (p.extra > 0) { steps += Step(t, "Extra time with kids · ${dur(p.extra)}", false); t += p.extra }
        var m = p.driveM * 2
        p.stop?.let { s ->
            val hop = p.at?.let { about(it, s.at) } ?: HikeDrive(s.meters, 5, true)
            t += hop.minutes
            steps += Step(t, "${s.name} · ${dur(hop.minutes)} drive, ${dur(p.stopMin)} there", true)
            t += p.stopMin; m += hop.meters
        }
        steps += Step(t, "Drive back · ${dur(p.driveMin)}", false)
        t += p.driveMin
        steps += Step(t, "Back", true)
        val spare = p.backBy?.let { it - t }
        return Day(steps, leave, end + p.extra, t, m, spare, p.backBy?.let { p.start + (it - t) })
    }

    /** Total miles of the saved plans: on foot, by car. */
    fun totals(l: List<Plan>): Pair<Double, Double> = l.sumOf { it.hikeM } to l.sumOf { day(it).driveM }

    /** Google Maps' documented directions link: the trail (by [name] when its exact start isn't known), then the extra stop, and back to [home] when it is known exactly. */
    fun mapsUrl(at: LL?, name: String, stop: LL?, home: LL?): String {
        fun c(l: LL) = String.format(Locale.US, "%.6f,%.6f", l.lat, l.lon)
        fun e(s: String) = URLEncoder.encode(s, "UTF-8")
        val pts = listOfNotNull(at?.let { c(it) } ?: name, stop?.let { c(it) }, home?.let { c(it) })
        val way = pts.dropLast(1)
        return "https://www.google.com/maps/dir/?api=1" + (home?.let { "&origin=" + e(c(it)) } ?: "") + "&destination=" + e(pts.last()) +
            (if (way.isNotEmpty()) "&waypoints=" + e(way.joinToString("|")) else "") + "&travelmode=driving"
    }

    // ================================================================ OpenStreetMap

    /** Named hiking routes within [radiusM]: names, lengths where given, and their middle. */
    fun trailsQuery(at: LL, radiusM: Int): String = around(at, radiusM).let { a ->
        "[out:json][timeout:${RouteReq.OVERPASS_TIMEOUT_S}];(relation[\"route\"=\"hiking\"][\"name\"]($a);way[\"highway\"=\"path\"][\"name\"][\"sac_scale\"]($a););out tags center 150;" }

    /** Places kids like near a trail. */
    fun funQuery(at: LL, radiusM: Int = 8000): String = around(at, radiusM).let { a ->
        "[out:json][timeout:${RouteReq.OVERPASS_TIMEOUT_S}];(nwr[\"leisure\"~\"^(playground|miniature_golf|water_park)$\"][\"name\"]($a);nwr[\"tourism\"~\"^(zoo|aquarium|theme_park)$\"][\"name\"]($a);" +
            "nwr[\"natural\"=\"beach\"][\"name\"]($a);nwr[\"railway\"=\"station\"][\"usage\"=\"tourism\"][\"name\"]($a);nwr[\"railway\"~\"^(miniature|narrow_gauge)$\"][\"name\"]($a);" +
            "nwr[\"amenity\"=\"ice_cream\"][\"name\"]($a);nwr[\"shop\"=\"ice_cream\"][\"name\"]($a););out tags center 120;" }

    private fun around(at: LL, r: Int) = "around:$r,${RGeo.fmt3(at.lat)},${RGeo.fmt3(at.lon)}"

    private class El(val name: String, val at: LL, val t: JSONObject)
    private fun elements(json: String): List<El> {
        val a = JSONObject(json).optJSONArray("elements") ?: return emptyList()
        return (0 until a.length()).mapNotNull { i ->
            val o = a.optJSONObject(i) ?: return@mapNotNull null
            val t = o.optJSONObject("tags") ?: return@mapNotNull null
            val c = o.optJSONObject("center") ?: o
            val n = t.optString("name").trim()
            if (n.isEmpty() || !c.has("lat") || !c.has("lon")) null else El(n, LL(c.getDouble("lat"), c.getDouble("lon")), t)
        }
    }

    fun parseTrails(json: String, base: String): List<Hike> = elements(json).distinctBy { it.name.lowercase() }.map { e ->
        val km = Regex("""^([\d.]+)\s*(km|mi)?$""").find(e.t.optString("distance").trim())
        Hike(e.name, base, lengthM = km?.groupValues?.get(1)?.toDoubleOrNull()?.let { if (km.groupValues[2] == "mi") it * RGeo.M_PER_MI else it * 1000 }?.takeIf { it in 300.0..40_000.0 }, start = e.at, osm = true)
    }

    fun parseFun(json: String, at: LL): List<Fun> {
        fun kind(t: JSONObject) = when {
            t.optString("leisure") == "playground" -> "Playground"; t.optString("leisure") == "miniature_golf" -> "Mini golf"; t.optString("leisure") == "water_park" -> "Water park"
            t.optString("tourism") == "zoo" -> "Zoo"; t.optString("tourism") == "aquarium" -> "Aquarium"; t.optString("tourism") == "theme_park" -> "Theme park"
            t.optString("natural") == "beach" -> "Beach"; t.has("railway") -> "Train ride"; else -> "Ice cream"
        }
        // the two nearest of each kind, nearest first
        return elements(json).map { Fun(it.name, kind(it.t), it.at, RGeo.dist(at.lat, at.lon, it.at.lat, it.at.lon)) }.sortedBy { it.meters }.distinctBy { it.name.lowercase() }
            .groupBy { it.kind }.flatMap { it.value.take(2) }.sortedBy { it.meters }.take(10)
    }
}
