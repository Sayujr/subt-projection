package dev.subt.trainingwidget

import org.json.JSONArray
import org.json.JSONObject
import java.time.DayOfWeek
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.ZoneId
import java.time.temporal.ChronoUnit
import java.time.temporal.TemporalAdjusters
import java.util.Locale
import kotlin.math.roundToInt

/**
 * Race week, the pure part (no Android): which cards the Race page shows on which day, what each card holds, and the numbers you typed
 * for one race ([State]). Fitness, Fatigue, Form and carbs are intervals.icu's; the carb target, start time, power plan and timeline are
 * only ever yours: nothing here suggests a number.
 */
object RaceWeek {
    /** The cards start this many days before the race and end with race day. */
    const val DAYS = 7
    /** The day before, from 17:00, the race-day cards come first; until then they are below the week's cards. */
    const val EVENING_MIN = 17 * 60

    /** LINK: a C race's single line "Show race week ›". WEEK: the days before. RACE: the evening before and race day. */
    enum class Show { NONE, LINK, WEEK, RACE }
    enum class Card { WEEK, MORNING, CARBS, WEATHER, PLAN, TIMELINE, BUTTONS, CHECKLIST }

    /** A and B races show their cards by default; any other race only once [opened]. After race day: nothing. */
    fun show(race: LocalDate, category: String, now: LocalDateTime, opened: Boolean): Show {
        val days = ChronoUnit.DAYS.between(now.toLocalDate(), race)
        return when {
            days < 0 || days > DAYS -> Show.NONE
            category != "RACE_A" && category != "RACE_B" && !opened -> Show.LINK
            days == 0L || (days == 1L && now.hour * 60 + now.minute >= EVENING_MIN) -> Show.RACE
            else -> Show.WEEK
        }
    }

    fun cards(s: Show): List<Card> = when (s) {
        Show.NONE, Show.LINK -> emptyList()
        Show.WEEK -> listOf(Card.WEEK, Card.MORNING, Card.CARBS, Card.CHECKLIST, Card.WEATHER, Card.PLAN, Card.TIMELINE)
        Show.RACE -> listOf(Card.WEATHER, Card.PLAN, Card.TIMELINE, Card.BUTTONS, Card.CHECKLIST)
    }

    /** What a race's entries are kept under: its intervals.icu event, so they follow the race when its date moves. */
    fun key(r: Race): String = r.eventId?.let { "e$it" }
        ?: ("d${r.date}_" + r.name.lowercase(Locale.US).replace(Regex("[^a-z0-9]+"), "-").trim('-').take(30))

    // ================================================================ this week

    /** The days listed: the six before the race (seven when the race is a week away), never race day itself. */
    fun days(race: LocalDate, today: LocalDate): List<LocalDate> {
        val from = minOf(race.minusDays(6), maxOf(today, race.minusDays(DAYS.toLong())))
        return generateSequence(from) { it.plusDays(1) }.takeWhile { it.isBefore(race) }.toList()
    }

    data class DayRow(val date: LocalDate, val sessions: List<Workout>, val done: Int, val past: Boolean) {
        val text: String get() = if (sessions.isEmpty()) "Rest" else sessions.joinToString(" + ") { sessionText(it) }
        val allDone: Boolean get() = sessions.isNotEmpty() && done == sessions.size
        val right: String get() = when { allDone -> "✓ done"; done > 0 -> "✓ $done of ${sessions.size}"; else -> "" }
    }

    private val HAS_LENGTH = Regex("""\d\s*(?:m|min|mins|h|hr|k|km|mi|miles?)\b|\d\s*['′’]|\dh\d""", RegexOption.IGNORE_CASE)

    /** "Easy run 45m"; a name that already says how long ("SubT 5 × 3 min", "5K TT") stays as it is. */
    fun sessionText(w: Workout): String {
        val secs = w.plannedSeconds.takeIf { it > 0 } ?: w.seconds
        return if (secs < 60 || HAS_LENGTH.containsMatchIn(w.name)) w.name else "${w.name} ${Fmt.durSec(secs)}"
    }

    /**
     * One row per day. [snapDay] is the day the app's data is from: it holds this Monday onwards, so earlier days are left out rather than
     * shown as rest. Unplanned walks are left out; any other session you did counts.
     */
    fun weekRows(race: LocalDate, today: LocalDate, snapDay: LocalDate, all: List<Workout>): List<DayRow> {
        val monday = snapDay.with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY))
        return days(race, today).filter { !it.isBefore(monday) }.map { d ->
            val list = all.filter { it.date == d.toString() && (it.eventId != null || (it.status == WorkoutStatus.DONE && !isWalk(it))) }
            DayRow(d, list, list.count { it.status == WorkoutStatus.DONE }, d.isBefore(today))
        }
    }

    private fun isWalk(w: Workout) = w.type.equals("Walk", true) || w.type.equals("Hike", true)

    // ================================================================ carbs

    /** Your target: grams a day, on the days that are [daysBefore] the race (1 = the day before). */
    data class Carbs(val grams: Int, val daysBefore: Set<Int>)

    /** The days ticked when you first set a target. */
    val DEFAULT_CARB_DAYS = setOf(1, 2)
    const val MAX_CARBS = 2000

    /** [grams]: intervals.icu's carbs field for the day, null when empty. [target]: the target when it applies that day. */
    data class Bar(val date: LocalDate, val grams: Double?, val target: Int?)

    fun daysBefore(race: LocalDate, d: LocalDate): Int = ChronoUnit.DAYS.between(d, race).toInt()

    fun bars(race: LocalDate, today: LocalDate, wellness: List<Day>, target: Carbs?): List<Bar> {
        val by = wellness.associateBy { it.date }
        return days(race, today).map { d -> Bar(d, by[d.toString()]?.carbs, target?.takeIf { daysBefore(race, d) in it.daysBefore }?.grams) }
    }

    /** The graph's top: the target, or the biggest day when that is more. */
    fun barTop(bars: List<Bar>, target: Carbs?): Double = maxOf(bars.maxOfOrNull { it.grams ?: 0.0 } ?: 0.0, target?.grams?.toDouble() ?: 0.0, 1.0)

    fun parseCarbs(s: String): Int? = s.trim().toIntOrNull()?.takeIf { it in 1..MAX_CARBS }

    // ================================================================ checklist

    enum class Kind { PLAIN, SHOES, COURSE }
    data class Item(val id: Int, val text: String, val done: Boolean = false, val kind: Kind = Kind.PLAIN, val gearId: String? = null, val gearName: String? = null) {
        val shown: String get() = if (kind == Kind.SHOES && gearName != null) "$text: $gearName" else text
    }

    fun startList(): List<Item> = listOf(
        Item(1, "Bib and pickup time"), Item(2, "Shoes", kind = Kind.SHOES), Item(3, "Gels"), Item(4, "Stryd and H10 charged"),
        Item(5, "Course on the watch", kind = Kind.COURSE), Item(6, "Alarm and ride"),
    )

    fun tick(l: List<Item>, id: Int) = l.map { if (it.id == id) it.copy(done = !it.done) else it }
    fun rename(l: List<Item>, id: Int, text: String) = l.map { if (it.id == id && text.isNotBlank()) it.copy(text = text.trim()) else it }
    fun remove(l: List<Item>, id: Int) = l.filter { it.id != id }
    fun add(l: List<Item>, text: String) = if (text.isBlank()) l else l + Item((l.maxOfOrNull { it.id } ?: 0) + 1, text.trim())

    /** One place up ([by] −1) or down (+1); at the end it stays. */
    fun move(l: List<Item>, id: Int, by: Int): List<Item> {
        val i = l.indexOfFirst { it.id == id }
        val j = i + by
        if (i < 0 || j !in l.indices) return l
        return l.toMutableList().apply { val x = this[i]; this[i] = this[j]; this[j] = x }
    }

    /** "38 mi (61 km)". */
    fun shoeMiles(km: Double): String = "${(km / Fmt.KM_PER_MI).roundToInt()} mi (${km.roundToInt()} km)"

    // ================================================================ start time and weather

    /** Minutes after midnight from the event's own local start; null when it has none (intervals.icu's midnight means "no time"). */
    fun eventStart(startLocal: String?): Int? {
        val t = runCatching { LocalDateTime.parse(startLocal ?: return null) }.getOrNull() ?: return null
        return (t.hour * 60 + t.minute).takeIf { it > 0 }
    }

    fun hhmm(min: Int): String = String.format(Locale.US, "%02d:%02d", (min / 60) % 24, min % 60)

    val WEATHER_AFTER = listOf(0, 90, 180)

    /** The forecast hour that holds a moment of the race; [hour] is null when the forecast doesn't reach it. */
    data class At(val label: String, val hour: Weather.Combined?)

    fun weather(hours: List<Weather.Combined>, date: LocalDate, startMin: Int, zone: ZoneId): List<At> {
        val start = date.atTime(LocalTime.of(startMin / 60, startMin % 60)).atZone(zone).toEpochSecond()
        return WEATHER_AFTER.map { m ->
            val at = start + m * 60L
            val h = hours.filter { it.t <= at && at - it.t < 3600 && it.temp != null }.maxByOrNull { it.t }
            At(Instant.ofEpochSecond(at).atZone(zone).let { hhmm(it.hour * 60 + it.minute) }, h)
        }
    }

    // ================================================================ power plan

    /** A part of the race in miles with your watts (null until you type them); [hrCap] and [note] are optional. */
    data class Segment(val fromMi: Double, val toMi: Double, val loW: Int?, val hiW: Int?, val hrCap: Int? = null, val note: String? = null) {
        val miles: String get() = "Mile ${num(fromMi)}–${num(toMi)}"
        val km: String get() = "(${num1(fromMi * Fmt.KM_PER_MI)}–${num1(toMi * Fmt.KM_PER_MI)} km)"
        val filled: Boolean get() = loW != null && hiW != null
        val watts: String get() = if (!filled) "Set watts ›" else if (loW == hiW) "$loW W" else "$loW–$hiW W"
    }

    /** Up to two decimals, no trailing zeros: 3, 26.2, 13.11. */
    fun num(v: Double): String = String.format(Locale.US, "%.2f", v).trimEnd('0').trimEnd('.')
    private fun num1(v: Double): String = String.format(Locale.US, "%.1f", v).removeSuffix(".0")

    /** A typed part, or why it can't be used. */
    data class Checked(val segment: Segment?, val error: String?)

    /** Reads the typed fields. An empty second watt field means one number. [others]: the plan's other parts (parts may touch, not overlap).
     * [emptyOk]: a part that had no watts yet may stay without. */
    fun check(from: String, to: String, lo: String, hi: String, hr: String, note: String, others: List<Segment>, emptyOk: Boolean = false): Checked {
        fun d(s: String) = s.trim().replace(',', '.').toDoubleOrNull()?.takeIf { it.isFinite() }
        fun bad(why: String) = Checked(null, why)
        val f = d(from) ?: return bad("Type the mile it starts at")
        val t = d(to) ?: return bad("Type the mile it ends at")
        if (f < 0 || t > 200) return bad("Miles go from 0 to 200")
        if (t - f < 0.01) return bad("The end mile must be after the start mile")
        var l: Int? = null; var h: Int? = null
        if (!emptyOk || lo.isNotBlank() || hi.isNotBlank()) {
            val lw = lo.trim().toIntOrNull() ?: return bad("Type your watts")
            val hw = if (hi.isBlank()) lw else hi.trim().toIntOrNull() ?: return bad("Type your watts")
            if (lw !in 50..2000 || hw !in 50..2000) return bad("Watts go from 50 to 2000")
            if (hw < lw) return bad("The higher watts go second")
            l = lw; h = hw
        }
        val cap = if (hr.isBlank()) null else hr.trim().toIntOrNull()?.takeIf { it in 60..240 } ?: return bad("The heart rate cap goes from 60 to 240")
        others.firstOrNull { f < it.toMi - 0.005 && t > it.fromMi + 0.005 }?.let { return bad("It overlaps ${it.miles.lowercase(Locale.US)}") }
        return Checked(Segment(f, t, l, h, cap, note.trim().ifBlank { null }), null)
    }

    // ================================================================ timeline

    data class TimeRow(val id: Int, val min: Int, val text: String)
    const val START_ID = -1

    /** Your rows in time order with "Start" at the start time ([START_ID]); without a start time it comes last, with no time. */
    fun timeline(rows: List<TimeRow>, startMin: Int?): List<TimeRow> {
        val sorted = rows.sortedBy { it.min }
        if (startMin == null) return sorted + TimeRow(START_ID, -1, "Start")
        return (sorted + TimeRow(START_ID, startMin, "Start")).sortedBy { it.min }
    }

    fun putTime(rows: List<TimeRow>, id: Int?, min: Int, text: String): List<TimeRow> =
        if (id == null) rows + TimeRow((rows.maxOfOrNull { it.id } ?: 0) + 1, min, text.trim())
        else rows.map { if (it.id == id) TimeRow(id, min, text.trim()) else it }

    // ================================================================ what is kept for one race

    /** [file]: the GPX, relative to the app's files folder. [climbM]: the total climb Strava lists for one of its routes. */
    data class Course(val title: String, val file: String, val climbM: Double? = null)

    /** Everything you entered for one race. [items] null: the start list, untouched. */
    data class State(
        val items: List<Item>? = null, val carbs: Carbs? = null, val startMin: Int? = null, val plan: List<Segment> = emptyList(),
        val times: List<TimeRow> = emptyList(), val course: Course? = null, val open: Boolean = false,
    ) {
        val list: List<Item> get() = items ?: startList()

        fun toJson(): String = JSONObject().apply {
            items?.let { l ->
                put("check", JSONArray().apply {
                    l.forEach { put(JSONObject().put("i", it.id).put("t", it.text).put("d", it.done).put("k", it.kind.name).putOpt("g", it.gearId).putOpt("gn", it.gearName)) }
                })
            }
            carbs?.let { put("carbs", JSONObject().put("g", it.grams).put("d", JSONArray().apply { it.daysBefore.sorted().forEach { d -> put(d) } })) }
            putOpt("start", startMin)
            if (plan.isNotEmpty()) put("plan", JSONArray().apply {
                plan.forEach { put(JSONObject().put("f", it.fromMi).put("t", it.toMi).putOpt("l", it.loW).putOpt("h", it.hiW).putOpt("hr", it.hrCap).putOpt("n", it.note)) }
            })
            if (times.isNotEmpty()) put("times", JSONArray().apply { times.forEach { put(JSONObject().put("i", it.id).put("m", it.min).put("t", it.text)) } })
            course?.let { put("course", JSONObject().put("t", it.title).put("f", it.file).putOpt("c", it.climbM)) }
            if (open) put("open", true)
        }.toString()

        companion object {
            private fun <T> list(a: JSONArray?, one: (JSONObject) -> T?): List<T> =
                (0 until (a?.length() ?: 0)).mapNotNull { i -> a!!.optJSONObject(i)?.let { o -> runCatching { one(o) }.getOrNull() } }
            private fun JSONObject.str(k: String): String? = if (has(k) && !isNull(k)) optString(k).ifBlank { null } else null
            private fun JSONObject.int(k: String): Int? = if (has(k) && !isNull(k)) getInt(k) else null

            /** Null, empty or unreadable text: an empty state (the start list). */
            fun fromJson(s: String?): State = if (s.isNullOrBlank()) State() else runCatching {
                val o = JSONObject(s)
                State(
                    items = if (!o.has("check")) null else list(o.optJSONArray("check")) { x ->
                        Item(x.getInt("i"), x.getString("t"), x.optBoolean("d"), Kind.entries.firstOrNull { it.name == x.optString("k") } ?: Kind.PLAIN, x.str("g"), x.str("gn"))
                    },
                    carbs = o.optJSONObject("carbs")?.let { c ->
                        val d = c.optJSONArray("d")
                        Carbs(c.getInt("g"), (0 until (d?.length() ?: 0)).map { d!!.getInt(it) }.toSet())
                    },
                    startMin = o.int("start")?.takeIf { it in 0 until 24 * 60 },
                    plan = list(o.optJSONArray("plan")) { x ->
                        val l = x.int("l")   // left out until you type the watts
                        Segment(x.getDouble("f"), x.getDouble("t"), l, if (l == null) null else x.getInt("h"), x.int("hr"), x.str("n"))
                    },
                    times = list(o.optJSONArray("times")) { x -> TimeRow(x.getInt("i"), x.getInt("m"), x.getString("t")) },
                    course = o.optJSONObject("course")?.let { Course(it.getString("t"), it.getString("f"), it.optDouble("c").takeIf { c -> c > 0 }) },
                    open = o.optBoolean("open"),
                )
            }.getOrDefault(State())
        }
    }
}
