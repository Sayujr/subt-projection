package dev.subt.trainingwidget

import java.time.DayOfWeek
import java.time.LocalDate
import kotlin.math.floor

/**
 * "Plan ahead" while travelling, the pure part: each day in six sections (Early 05–08 … Night 21–23), each busy, free, run, gym or walk;
 * a small on-device parser for a typed summary ("Sat Disneyland 9 to 5, lots of walking. Sun beach after lunch, free morning");
 * suggestions for the free sections in priority order (long run, then SubT minutes, then any run, then gym); and the review numbers.
 *
 * Only easy runs (singles, doubles, the long run, all in your existing easy band) and walks are ever written to intervals.icu, and only when you
 * tap Save; SubT and gym picks are reminders (your own workouts and bands stay as they are). Loads are estimates, never overestimated.
 */
object TravelPlan {
    enum class Sec(val label: String, val from: Int, val to: Int) {
        EARLY("Early", 5, 8), MORNING("Morning", 8, 12), MIDDAY("Midday", 12, 14), AFTERNOON("Afternoon", 14, 17), EVENING("Evening", 17, 21), NIGHT("Night", 21, 23);
        val hours get() = to - from
        val range get() = String.format(java.util.Locale.US, "%02d–%02d", from, to)
        companion object { fun of(hour: Int): Sec? = entries.firstOrNull { hour >= it.from && hour < it.to } }
    }

    enum class Use(val label: String) { FREE("free"), BUSY("busy"), RUN("run"), GYM("gym"), WALK("walk / hike") }

    enum class Kind(val label: String) { PLANNED("planned"), LONG("long run"), SUBT("SubT"), RUN("easy run"), DOUBLE("easy double"), GYM("gym"), WALK("walk") }

    /** A workout in a section. [write]: Save adds it to intervals.icu (easy runs only); others are reminders. [subtMin]: SubT work minutes. */
    data class Pick(val kind: Kind, val title: String, val minutes: Int, val load: Double, val startMin: Int, val subtMin: Int = 0,
                    val write: Boolean = false, val type: String = "Run")

    data class Slot(val use: Use, val note: String = "", val walkMin: Int = 0, val hike: Boolean = false, val pick: Pick? = null)

    data class Day(val date: LocalDate, val slots: Map<Sec, Slot>) {
        fun slot(s: Sec): Slot = slots[s] ?: Slot(Use.FREE)
        val picks: List<Pick> get() = Sec.entries.mapNotNull { slots[it]?.pick }
        val walkMin: Int get() = slots.values.sumOf { if (it.use == Use.WALK) it.walkMin else 0 }
        /** Load the plan adds this day: new picks and walks (planned sessions are already in the week's plan). */
        val addedLoad: Double get() = picks.filter { it.kind != Kind.PLANNED }.sumOf { it.load } + walkLoad(walkMin)
        val load: Double get() = picks.sumOf { it.load } + walkLoad(walkMin)
    }

    /** What the suggestions need to know. Loads per minute are this week's own (never overestimated); [planned] the calendar's runs by day. */
    data class Ctx(
        val weekDone: Double, val weekPlanned: Double, val daysSinceLong: Int?, val subtDone: Int, val subtPlanned: Int,
        val easyPerMin: Double, val subtPerMin: Double, val planned: Map<LocalDate, List<Workout>> = emptyMap(),
        val gymOk: Boolean = true, val today: LocalDate = LocalDate.now(),
    ) {
        val floor: Double get() = weekPlanned / 2
    }

    const val LONG_MIN = 90
    const val LONG_CAP = 140
    /** Your existing SubT workouts (approved bands only), work minutes each. */
    val SUBT_WORKOUTS = listOf("3'x10 SubT @15KW" to 30, "6'x6 SubT @21KW'" to 36, "10'x4 SubT @30KW" to 40)
    val RUN_MINUTES = listOf(20, 30, 40)
    const val GYM_ISO_LOAD = 5.0

    fun walkLoad(min: Int): Double = floor(min * 6.0 / 40.0)

    // ---------------------------------------------------------------- quick-start text

    private val DAY_WORDS = mapOf("mon" to DayOfWeek.MONDAY, "tue" to DayOfWeek.TUESDAY, "wed" to DayOfWeek.WEDNESDAY, "thu" to DayOfWeek.THURSDAY,
        "fri" to DayOfWeek.FRIDAY, "sat" to DayOfWeek.SATURDAY, "sun" to DayOfWeek.SUNDAY)
    private val DAY_RE = Regex("\\b(today|tomorrow|mon|monday|tue|tues|tuesday|wed|weds|wednesday|thu|thur|thurs|thursday|fri|friday|sat|saturday|sun|sunday)\\b", RegexOption.IGNORE_CASE)
    private val RANGE = Regex("\\b(\\d{1,2})(?::(\\d{2}))?\\s*(am|pm)?\\s*(?:to|-|–|until|till)\\s*(\\d{1,2})(?::(\\d{2}))?\\s*(am|pm)?\\b", RegexOption.IGNORE_CASE)
    private val WALK_RE = Regex("\\b(walk\\w*|disney\\w*|theme park|park|zoo|museum\\w*|sightseeing|tour\\w*|shopping|city|beach|hik\\w*|trek\\w*)\\b", RegexOption.IGNORE_CASE)
    private val HIKE_RE = Regex("\\b(hik\\w*|trek\\w*)\\b", RegexOption.IGNORE_CASE)
    private val RUN_RE = Regex("\\b(run|running|treadmill)\\b", RegexOption.IGNORE_CASE)
    private val GYM_RE = Regex("\\bgym\\b", RegexOption.IGNORE_CASE)
    private val FREE_RE = Regex("\\b(free|nothing|open)\\b", RegexOption.IGNORE_CASE)

    /** Hours named by words: "after lunch", "morning", "evening", "all day"… (start, end), or null. */
    private fun wordHours(t: String): List<Pair<Int, Int>> {
        val l = t.lowercase()
        val out = ArrayList<Pair<Int, Int>>()
        if ("all day" in l || "whole day" in l) out += 8 to 21
        if ("after lunch" in l) out += 13 to 17
        if (Regex("\\bearly\\b|before breakfast|sunrise").containsMatchIn(l)) out += 5 to 8
        if (Regex("\\bmorning\\b").containsMatchIn(l)) out += 8 to 12
        if (Regex("\\b(midday|noon|lunch)\\b").containsMatchIn(l) && "after lunch" !in l) out += 12 to 14
        if (Regex("\\bafternoon\\b").containsMatchIn(l)) out += 14 to 17
        if (Regex("\\b(evening|dinner)\\b").containsMatchIn(l)) out += 17 to 21
        if (Regex("\\b(night|late)\\b").containsMatchIn(l)) out += 21 to 23
        return out
    }

    /** "9 to 5" → 9–17; "2 to 5" → 14–17; "7am-10am" → 7–10. */
    fun rangeHours(m: MatchResult): Pair<Int, Int>? {
        var a = m.groupValues[1].toInt(); var b = m.groupValues[4].toInt()
        val ap = m.groupValues[3].lowercase(); val bp = m.groupValues[6].lowercase()
        if (a > 24 || b > 24) return null
        if (ap == "pm" && a < 12) a += 12
        if (bp == "pm" && b < 12) b += 12
        if (ap.isEmpty() && bp.isEmpty() && a in 1..4) { a += 12; b += 12 }
        if (bp.isEmpty() && b <= a && b + 12 <= 24) b += 12
        if (ap.isEmpty() && bp == "pm" && a + 12 < b) a += 12
        return if (b > a) a to b else null
    }

    /** Sections an hour range covers (more than half of a section's time). */
    fun sectionsOf(h: Pair<Int, Int>): List<Pair<Sec, Int>> = Sec.entries.mapNotNull { s ->
        val ov = minOf(h.second, s.to) - maxOf(h.first, s.from)
        if (ov * 2 > s.hours || (ov > 0 && ov >= 2)) s to ov else null
    }

    private fun dateFor(word: String, days: List<LocalDate>, today: LocalDate): LocalDate? {
        val w = word.lowercase()
        if (w.startsWith("today")) return today.takeIf { it in days }
        if (w.startsWith("tomorrow")) return today.plusDays(1).takeIf { it in days }
        val dow = DAY_WORDS[w.take(3)] ?: return null
        return days.firstOrNull { it.dayOfWeek == dow }
    }

    /** Reads a typed summary into sections per day ([days] in order). Sentences without a day name go to the day before them (or the first day). */
    fun parseQuick(text: String, days: List<LocalDate>, today: LocalDate = LocalDate.now()): Map<LocalDate, Map<Sec, Slot>> {
        val out = LinkedHashMap<LocalDate, MutableMap<Sec, Slot>>()
        if (days.isEmpty()) return out
        var day = days.first()
        for (sentence in text.split(Regex("[.;\\n]+")).map { it.trim() }.filter { it.isNotEmpty() }) {
            DAY_RE.find(sentence)?.let { m -> dateFor(m.groupValues[1], days, today)?.let { day = it } }
            val map = out.getOrPut(day) { LinkedHashMap() }
            var lastSecs: List<Pair<Sec, Int>> = emptyList()
            for (part in sentence.split(',').map { it.trim() }.filter { it.isNotEmpty() }) {
                val hours = RANGE.findAll(part).mapNotNull { rangeHours(it) }.toList().ifEmpty { wordHours(part) }
                val secs = hours.flatMap { sectionsOf(it) }.groupBy { it.first }.map { (s, l) -> s to l.sumOf { it.second } }
                val walk = WALK_RE.containsMatchIn(part); val hike = HIKE_RE.containsMatchIn(part)
                val run = RUN_RE.containsMatchIn(part); val gym = GYM_RE.containsMatchIn(part)
                val free = FREE_RE.containsMatchIn(part)
                val target = secs.ifEmpty { if (walk || hike) lastSecs else emptyList() }
                val label = part.replace(RANGE, "").replace(DAY_RE, "").replace(Regex("\\s+"), " ").trim().take(28)
                for ((s, ovH) in target) {
                    val prev = map[s]
                    map[s] = when {
                        free && !walk && !run && !gym -> Slot(Use.FREE, label)
                        run -> Slot(Use.RUN, label)
                        gym && secs.isNotEmpty() -> Slot(Use.GYM, label)
                        walk || hike -> Slot(Use.WALK, prev?.note?.takeIf { it.isNotBlank() && secs.isEmpty() } ?: label,
                            walkMin = (ovH * 60 / 2 / 15) * 15, hike = hike)
                        else -> Slot(Use.BUSY, label)
                    }
                }
                if (secs.isNotEmpty()) lastSecs = secs
            }
        }
        return out
    }

    /** Whether the text says a gym (hotel gym, gym nearby) is available. */
    fun mentionsGym(text: String) = GYM_RE.containsMatchIn(text)

    // ---------------------------------------------------------------- suggestions

    /** "3'x10" → 30 SubT work minutes (reps × length); 0 when the name has no reps. */
    fun subtMinutes(name: String): Int {
        Regex("(\\d+(?:\\.\\d+)?)\\s*['’′]\\s*x\\s*(\\d+)", RegexOption.IGNORE_CASE).find(name)?.let { return (it.groupValues[1].toDouble() * it.groupValues[2].toInt()).toInt() }
        Regex("(\\d+)\\s*[x×]\\s*(\\d+(?:\\.\\d+)?)\\s*['’′]", RegexOption.IGNORE_CASE).find(name)?.let { return (it.groupValues[1].toInt() * it.groupValues[2].toDouble()).toInt() }
        return 0
    }

    private fun startOf(s: Sec) = s.from * 60 + (if (s == Sec.EARLY) 30 else 15)

    /** Free sections long enough for [minutes] (plus 15 min either side), earliest first. */
    private fun freeFits(d: Day, minutes: Int): List<Sec> = Sec.entries.filter { d.slot(it).use == Use.FREE && d.slot(it).pick == null && it.hours * 60 >= minutes + 15 }

    private fun isLong(w: Workout) = w.type.contains("Run", true) && (w.seconds >= 90 * 60 || Zones.isLong(w.name, w.date, w.seconds))

    /**
     * Fills free sections: the calendar's planned sessions first (they stay as they are), then in priority order a long run (no run of 90 min or
     * more in 5+ days; one per plan, capped at 2h20), SubT minutes still short this week (reminders, your own workouts), any run (20/30/40 min, or
     * a double when the week is under the floor), then gym in the evening. Sections you set yourself (busy, walk, run, gym) are kept.
     */
    fun suggest(days: List<Day>, c: Ctx): List<Day> {
        var longDone = c.daysSinceLong != null && c.daysSinceLong < 5 ||
            days.any { d -> c.planned[d.date].orEmpty().any { isLong(it) } }
        var subtShort = (c.subtPlanned - c.subtDone - days.sumOf { d -> c.planned[d.date].orEmpty().sumOf { subtMinutes(it.name) } }).coerceAtLeast(0)
        var weekProj = c.weekDone + c.planned.filterKeys { !it.isBefore(c.today) }.values.flatten().filter { it.status == WorkoutStatus.PLANNED }.sumOf { (it.load).toDouble() }
        return days.map { d0 ->
            val slots = LinkedHashMap(d0.slots)
            fun d() = Day(d0.date, slots)
            // 1. planned sessions sit in their own section (or the first free one)
            for (w in c.planned[d0.date].orEmpty().filter { it.status == WorkoutStatus.PLANNED && (it.type.contains("Run", true) || it.type.contains("Weight", true) || it.type.contains("Ride", true)) }) {
                val h = w.startLocal?.takeIf { it.length >= 13 }?.substring(11, 13)?.toIntOrNull()
                val pref = h?.let { Sec.of(it) }?.takeIf { d().slot(it).use == Use.FREE && d().slot(it).pick == null }
                val s = pref ?: Sec.entries.firstOrNull { d().slot(it).use == Use.FREE && d().slot(it).pick == null } ?: continue
                slots[s] = d().slot(s).copy(pick = Pick(Kind.PLANNED, w.name, w.seconds / 60, LoadImpact.loadOf(w) ?: 0.0, startOf(s), subtMinutes(w.name), false, w.type))
            }
            val hasRun = c.planned[d0.date].orEmpty().any { it.type.contains("Run", true) && it.status != WorkoutStatus.RACE } ||
                slots.values.any { it.use == Use.RUN }
            // sections you marked "run" get an easy run of their length
            for (s in Sec.entries) if (slots[s]?.use == Use.RUN && slots[s]?.pick == null) {
                val m = minOf(s.hours * 60 - 30, 60).coerceAtLeast(20)
                slots[s] = slots[s]!!.copy(pick = Pick(Kind.RUN, "Easy run ${Fmt.dur(m)}", m, floor(m * c.easyPerMin), startOf(s), write = true))
                weekProj += floor(m * c.easyPerMin)
            }
            if (!hasRun) {
                val longSec = if (!longDone) freeFits(d(), LONG_MIN).firstOrNull() else null
                if (longSec != null) {
                    val m = LONG_MIN.coerceAtMost(LONG_CAP)
                    slots[longSec] = d().slot(longSec).copy(pick = Pick(Kind.LONG, "Long run ${Fmt.dur(m)} easy", m, floor(m * c.easyPerMin), startOf(longSec), write = true))
                    longDone = true; weekProj += floor(m * c.easyPerMin)
                } else if (subtShort > 0 && freeFits(d(), 70).isNotEmpty()) {
                    val (name, work) = SUBT_WORKOUTS.minByOrNull { Math.abs(it.second - subtShort) }!!
                    val s = freeFits(d(), 70).first()
                    val m = work + 30
                    slots[s] = d().slot(s).copy(pick = Pick(Kind.SUBT, name, m, floor(m * c.subtPerMin), startOf(s), work))
                    subtShort -= work; weekProj += floor(m * c.subtPerMin)
                } else {
                    val s = freeFits(d(), 40).firstOrNull() ?: freeFits(d(), 20).firstOrNull()
                    if (s != null) {
                        val m = RUN_MINUTES.last { it + 15 <= s.hours * 60 }
                        slots[s] = d().slot(s).copy(pick = Pick(Kind.RUN, "Easy run ${Fmt.dur(m)}", m, floor(m * c.easyPerMin), startOf(s), write = true))
                        weekProj += floor(m * c.easyPerMin)
                    }
                }
            } else if (weekProj < c.floor) {
                // under the floor: a short easy double in a later free section
                val s = Sec.entries.filter { it.from >= 14 }.firstOrNull { d().slot(it).use == Use.FREE && d().slot(it).pick == null }
                if (s != null) {
                    slots[s] = d().slot(s).copy(pick = Pick(Kind.DOUBLE, "Easy double 30m", 30, floor(30 * c.easyPerMin), startOf(s), write = true))
                    weekProj += floor(30 * c.easyPerMin)
                }
            }
            // gym: an evening section that's still free, unless the calendar already has gym that day
            if (c.gymOk && c.planned[d0.date].orEmpty().none { it.type.contains("Weight", true) }) {
                val s = listOf(Sec.EVENING, Sec.NIGHT, Sec.EARLY).firstOrNull { d().slot(it).use == Use.FREE && d().slot(it).pick == null }
                if (s != null) slots[s] = d().slot(s).copy(pick = Pick(Kind.GYM, "Gym · Isometric 20m", 20, GYM_ISO_LOAD, startOf(s), type = "WeightTraining"))
            }
            Day(d0.date, slots)
        }
    }

    /** Options for one section when you tap it, ranked by load (highest first). */
    fun options(sec: Sec, day: Day, all: List<Day>, c: Ctx): List<Pick> {
        val start = startOf(sec)
        val room = sec.hours * 60 - 15
        val out = ArrayList<Pick>()
        val otherLong = all.any { d -> d.date != day.date && d.picks.any { it.kind == Kind.LONG } }
        if (!otherLong) for (m in listOf(90, 120, LONG_CAP)) if (m <= room) out += Pick(Kind.LONG, "Long run ${Fmt.dur(m)} easy", m, floor(m * c.easyPerMin), start, write = true)
        for ((n, w) in SUBT_WORKOUTS) if (w + 30 <= room) out += Pick(Kind.SUBT, n, w + 30, floor((w + 30) * c.subtPerMin), start, w)
        for (m in RUN_MINUTES + 45 + 60) if (m <= room) out += Pick(Kind.RUN, "Easy run ${Fmt.dur(m)}", m, floor(m * c.easyPerMin), start, write = true)
        out += Pick(Kind.GYM, "Gym · Isometric 20m", 20, GYM_ISO_LOAD, start, type = "WeightTraining")
        return out.sortedByDescending { it.load }
    }

    /** Where the week lands with the plan: done so far + the rest of the calendar this week + what the plan adds this week. */
    fun weekLands(c: Ctx, days: List<Day>): Double {
        val sunday = c.today.with(java.time.temporal.TemporalAdjusters.nextOrSame(DayOfWeek.SUNDAY))
        val rest = c.planned.filterKeys { !it.isBefore(c.today) && !it.isAfter(sunday) }.values.flatten().filter { it.status == WorkoutStatus.PLANNED }.sumOf { it.load.toDouble() }
        return c.weekDone + rest + days.filter { !it.date.isAfter(sunday) }.sumOf { it.addedLoad }
    }

    /** Text for the "where you are" line: "Week 186 so far · floor 223 · normal 446". */
    fun whereText(c: Ctx) = "Week ${c.weekDone.toInt()} so far · floor ${c.floor.toInt()} · normal ${c.weekPlanned.toInt()}"
}
