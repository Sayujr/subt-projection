package dev.subt.trainingwidget

import java.time.DayOfWeek
import java.time.LocalDate
import java.time.temporal.TemporalAdjusters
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

    /**
     * A workout in a section. [write]: Save adds it to intervals.icu (easy runs only); others are reminders. [subtMin]: SubT work minutes.
     * [chosen]: you set the start time yourself (its reminder may then go out before 06:00).
     */
    data class Pick(val kind: Kind, val title: String, val minutes: Int, val load: Double, val startMin: Int, val subtMin: Int = 0,
                    val write: Boolean = false, val type: String = "Run", val chosen: Boolean = false)

    data class Slot(val use: Use, val note: String = "", val walkMin: Int = 0, val hike: Boolean = false, val pick: Pick? = null)

    data class Day(val date: LocalDate, val slots: Map<Sec, Slot>) {
        fun slot(s: Sec): Slot = slots[s] ?: Slot(Use.FREE)
        val picks: List<Pick> get() = Sec.entries.mapNotNull { slots[it]?.pick }
        val walkMin: Int get() = slots.values.sumOf { if (it.use == Use.WALK) it.walkMin else 0 }
        /** Load the plan adds this day: new picks and walks (planned sessions are already in the week's plan). */
        val addedLoad: Double get() = picks.filter { it.kind != Kind.PLANNED }.sumOf { it.load } + walkLoad(walkMin)
        val load: Double get() = picks.sumOf { it.load } + walkLoad(walkMin)
    }

    /** An outdoor run window on a day, in minutes after midnight (local); [score] is the run-window engine's (lower is better). */
    data class Win(val start: Int, val end: Int, val score: Double = 0.0)

    /**
     * What the suggestions need to know. Loads per minute are this week's own (never overestimated); [planned] the calendar's sessions by day
     * (not done). [outdoor]: each day's runnable outdoor windows at that day's stop, in daylight (a day with a key has a forecast; an empty
     * list means no good window); [sunrise] in minutes. [gymByWeek]: gym sessions done or planned per week (Monday). [normal]: each week's
     * planned load from before travel changed it (the floor is half of it; the current planned load when there's none).
     */
    data class Ctx(
        val weekDone: Double, val weekPlanned: Double, val daysSinceLong: Int?, val subtDone: Int, val subtPlanned: Int,
        val easyPerMin: Double, val subtPerMin: Double, val planned: Map<LocalDate, List<Workout>> = emptyMap(),
        val gymOk: Boolean = true, val today: LocalDate = LocalDate.now(),
        val outdoor: Map<LocalDate, List<Win>> = emptyMap(), val sunrise: Map<LocalDate, Int> = emptyMap(),
        val gymByWeek: Map<LocalDate, Int> = emptyMap(), val normal: Map<LocalDate, Double> = emptyMap(),
        /** Planned load of the whole week (missed ones too, done ones at their plan), and of its days before today. */
        val weekPlan: Double = 0.0, val duePlan: Double = 0.0,
    ) {
        val thisMonday: LocalDate get() = TravelPlan.mondayOf(today)
        /** This week's floor. */
        val floor: Double get() = floorOf(thisMonday)
        /** Load done in the week of [mon] (only this week can have any: the plan is about days ahead). */
        fun doneOf(mon: LocalDate): Double = if (mon == thisMonday) weekDone else 0.0
        /** The calendar's sessions still to do in the week of [mon], from today on. */
        fun restPlanned(mon: LocalDate): Double = LoadFactors.sum(planned.filterKeys { !it.isBefore(today) && TravelPlan.mondayOf(it) == mon }.values.flatten()
            .filter { it.status == WorkoutStatus.PLANNED }).toDouble()   // weighted per sport, as intervals.icu's week and the Week page have it
        /** The week's planned load as it is now. */
        fun plannedOf(mon: LocalDate): Double = if (mon == thisMonday) weekPlanned else restPlanned(mon)
        /** The week's normal planned load: the one recorded before travel changes, else the current one. */
        fun normalOf(mon: LocalDate): Double = normal[mon] ?: plannedOf(mon)
        fun floorOf(mon: LocalDate): Double = normalOf(mon) / 2
    }

    fun mondayOf(d: LocalDate): LocalDate = d.with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY))

    /** Planned load per week (Monday → load) out of the calendar: done sessions at their planned load or more, the rest at theirs. */
    fun weekLoads(items: List<Workout>): Map<LocalDate, Double> = items.groupBy { runCatching { mondayOf(LocalDate.parse(it.date.take(10))) }.getOrNull() }
        .filterKeys { it != null }.map { (m, ws) -> m!! to LoadFactors.sum(ws) { if (it.status == WorkoutStatus.DONE) maxOf(it.plannedLoad, it.load) else it.load }.toDouble() }.toMap()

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
    internal val RANGE = Regex("\\b(\\d{1,2})(?::(\\d{2}))?\\s*(am|pm)?\\s*(?:to|-|–|until|till)\\s*(\\d{1,2})(?::(\\d{2}))?\\s*(am|pm)?\\b", RegexOption.IGNORE_CASE)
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

    private val PM_WORDS = Regex("\\b(dinner|supper|evening|tonight|night|after work|pm)\\b", RegexOption.IGNORE_CASE)
    private val AM_WORDS = Regex("\\b(breakfast|morning|sunrise|am)\\b", RegexOption.IGNORE_CASE)
    private val LUNCH_WORDS = Regex("\\b(lunch|midday|noon)\\b", RegexOption.IGNORE_CASE)

    /**
     * Hours of a typed range, read with the words around it ([context]): an explicit am / pm always wins; otherwise dinner / evening / night /
     * after work make it pm ("dinner 6 to 9" → 18–21), breakfast / morning am ("breakfast 7 to 8" → 7–8), lunch around noon ("lunch 12 to 1"
     * → 12–13, "lunch 1 to 2" → 13–14); with no such word "9 to 5" → 9–17, "2 to 5" → 14–17.
     */
    fun rangeHours(m: MatchResult, context: String = ""): Pair<Int, Int>? {
        var a = m.groupValues[1].toInt(); var b = m.groupValues[4].toInt()
        val ap = m.groupValues[3].lowercase(); val bp = m.groupValues[6].lowercase()
        if (a > 24 || b > 24) return null
        if (ap == "pm" && a < 12) a += 12
        if (bp == "pm" && b < 12) b += 12
        if (ap == "am" && a == 12) a = 0
        if (ap.isEmpty() && bp.isEmpty()) {
            val bare = context.replace(m.value, " ")
            when {
                PM_WORDS.containsMatchIn(bare) -> { if (a < 12) a += 12; if (b <= 12 && b + 12 <= 24) b += 12 }
                AM_WORDS.containsMatchIn(bare) -> Unit
                LUNCH_WORDS.containsMatchIn(bare) -> { if (a in 1..4) a += 12; if (b in 1..5) b += 12 }
                a in 1..4 -> { a += 12; b += 12 }
            }
        }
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
                val hours = RANGE.findAll(part).mapNotNull { rangeHours(it, part) }.toList().ifEmpty { wordHours(part) }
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

    /** Early sessions start at 06:00 at the soonest unless a forecast window says otherwise (never the old 05:30 default). */
    const val EARLY_FROM = 6 * 60
    /** Gym on at most this many days a week (done and planned sessions count). */
    const val GYM_MAX_WEEK = 3
    /** A plan reminder goes out this long before the session. */
    const val REMIND_BEFORE = 30

    private fun roundUp15(m: Int) = (m + 14) / 15 * 15

    /** The usual start in a section: 06:00 in Early, a quarter past the hour otherwise. */
    fun startOf(s: Sec) = if (s == Sec.EARLY) EARLY_FROM else s.from * 60 + 15

    /**
     * Where a run of [minutes] goes in [sec] on [date]: (start, outdoor), or null when it doesn't fit. First the best forecast window (the
     * run-window engine's score, at that day's stop, in daylight) that fits inside the section; with a forecast but no window that fits, the
     * treadmill at the section's usual time; with no forecast yet (more than a week out), outside from the usual time but not before sunrise.
     */
    fun placeRun(sec: Sec, minutes: Int, date: LocalDate, c: Ctx): Pair<Int, Boolean>? {
        val hi = sec.to * 60
        c.outdoor[date].orEmpty().sortedBy { it.score }.firstNotNullOfOrNull { w ->
            val st = roundUp15(maxOf(w.start, sec.from * 60)); val e = minOf(w.end, hi)
            if (e - st >= minutes) st else null
        }?.let { return it to true }
        val base = startOf(sec)
        if (!c.outdoor.containsKey(date)) {
            val st = c.sunrise[date]?.let { maxOf(base, roundUp15(it)) } ?: base
            if (st + minutes <= hi) return st to true
        }
        return if (base + minutes <= hi) base to false else null
    }

    private fun free(d: Day, s: Sec) = d.slot(s).use == Use.FREE && d.slot(s).pick == null

    /** Free sections with room for [minutes] (earliest first). */
    private fun freeFits(d: Day, minutes: Int, c: Ctx): List<Sec> = Sec.entries.filter { free(d, it) && placeRun(it, minutes, d.date, c) != null }

    /** The section for a run of [minutes]: the earliest free one with an outdoor window, else the earliest free one (treadmill). */
    private fun bestFit(d: Day, minutes: Int, c: Ctx): Sec? {
        val fits = freeFits(d, minutes, c)
        return fits.firstOrNull { placeRun(it, minutes, d.date, c)?.second == true } ?: fits.firstOrNull()
    }

    /** A run pick placed by [placeRun]; " · treadmill" when no outdoor window fits. */
    private fun runPick(kind: Kind, title: String, minutes: Int, load: Double, sec: Sec, date: LocalDate, c: Ctx, subtMin: Int = 0, write: Boolean = false): Pick? {
        val (st, out) = placeRun(sec, minutes, date, c) ?: return null
        return Pick(kind, if (out) title else "$title · treadmill", minutes, load, st, subtMin, write)
    }

    private fun isLong(w: Workout) = w.type.contains("Run", true) && (w.seconds >= 90 * 60 || Zones.isLong(w.name, w.date, w.seconds))

    /**
     * Fills free sections: the calendar's planned sessions first (they stay as they are), then in priority order a long run (no run of 90 min or
     * more in 5+ days; one per plan, capped at 2h20), SubT minutes still short this week (reminders, your own workouts), any run (20/30/40 min;
     * never a second run on a day), then gym in the evening on at most [GYM_MAX_WEEK] days a week. Runs go to the best outdoor
     * window at that day's stop (or the treadmill). Sections you set yourself (busy, walk, run, gym) are kept. Each Mon–Sun week is counted on
     * its own (its own done load, planned load and floor).
     */
    fun suggest(days: List<Day>, c: Ctx): List<Day> {
        var longDone = c.daysSinceLong != null && c.daysSinceLong < 5 ||
            days.any { d -> c.planned[d.date].orEmpty().any { isLong(it) } }
        var subtShort = (c.subtPlanned - c.subtDone - days.filter { mondayOf(it.date) == c.thisMonday }
            .sumOf { d -> c.planned[d.date].orEmpty().sumOf { subtMinutes(it.name) } }).coerceAtLeast(0)
        val proj = HashMap<LocalDate, Double>()
        fun projOf(m: LocalDate) = proj.getOrPut(m) { c.doneOf(m) + c.restPlanned(m) }
        fun addProj(m: LocalDate, l: Double) { proj[m] = projOf(m) + l }
        val gyms = HashMap<LocalDate, Int>()
        fun gymsOf(m: LocalDate) = gyms.getOrPut(m) { c.gymByWeek[m] ?: 0 }
        return days.map { d0 ->
            val mon = mondayOf(d0.date)
            val slots = LinkedHashMap(d0.slots)
            fun d() = Day(d0.date, slots)
            // 1. planned sessions sit in their own section (or the first free one)
            for (w in c.planned[d0.date].orEmpty().filter { it.status == WorkoutStatus.PLANNED && (it.type.contains("Run", true) || it.type.contains("Weight", true) || it.type.contains("Ride", true)) }) {
                val h = w.startLocal?.takeIf { it.length >= 13 }?.substring(11, 13)?.toIntOrNull()
                val pref = h?.let { Sec.of(it) }?.takeIf { free(d(), it) }
                val s = pref ?: Sec.entries.firstOrNull { free(d(), it) } ?: continue
                slots[s] = d().slot(s).copy(pick = Pick(Kind.PLANNED, w.name, w.seconds / 60, LoadImpact.loadOf(w) ?: 0.0, startOf(s), subtMinutes(w.name), false, w.type))
            }
            val hasRun = c.planned[d0.date].orEmpty().any { it.type.contains("Run", true) && it.status != WorkoutStatus.RACE } ||
                slots.values.any { it.use == Use.RUN }
            // sections you marked "run" get an easy run of their length
            for (s in Sec.entries) if (slots[s]?.use == Use.RUN && slots[s]?.pick == null) {
                val m = minOf(s.hours * 60 - 30, 60).coerceAtLeast(20)
                val p = runPick(Kind.RUN, "Easy run ${Fmt.dur(m)}", m, floor(m * c.easyPerMin), s, d0.date, c, write = true)
                    ?: Pick(Kind.RUN, "Easy run ${Fmt.dur(m)}", m, floor(m * c.easyPerMin), startOf(s), write = true)
                slots[s] = slots[s]!!.copy(pick = p)
                addProj(mon, p.load)
            }
            if (!hasRun) {
                val longSec = if (!longDone) bestFit(d(), LONG_MIN, c) else null
                val subtSec = if (mon == c.thisMonday && subtShort > 0) bestFit(d(), 70, c) else null
                if (longSec != null) {
                    val m = LONG_MIN.coerceAtMost(LONG_CAP)
                    runPick(Kind.LONG, "Long run ${Fmt.dur(m)} easy", m, floor(m * c.easyPerMin), longSec, d0.date, c, write = true)?.let { p ->
                        slots[longSec] = d().slot(longSec).copy(pick = p)
                        longDone = true; addProj(mon, p.load)
                    }
                } else if (subtSec != null) {
                    val (name, work) = SUBT_WORKOUTS.minByOrNull { Math.abs(it.second - subtShort) }!!
                    val m = work + 30
                    val p = runPick(Kind.SUBT, name, m, floor(m * c.subtPerMin), subtSec, d0.date, c, subtMin = work)
                    if (p != null) {
                        slots[subtSec] = d().slot(subtSec).copy(pick = p)
                        subtShort -= work; addProj(mon, p.load)
                    }
                } else {
                    val s = bestFit(d(), 40, c) ?: bestFit(d(), 20, c)
                    if (s != null) {
                        val m = RUN_MINUTES.last { placeRun(s, it, d0.date, c) != null }
                        runPick(Kind.RUN, "Easy run ${Fmt.dur(m)}", m, floor(m * c.easyPerMin), s, d0.date, c, write = true)?.let { p ->
                            slots[s] = d().slot(s).copy(pick = p)
                            addProj(mon, p.load)
                        }
                    }
                }
            }   // a day with a run gets no second one: no doubles on a trip, also when the week is under its floor
            // gym: an evening section that's still free, unless the calendar or you already have gym that day, at most 3 days a week
            val gymThere = c.planned[d0.date].orEmpty().any { it.type.contains("Weight", true) } || slots.values.any { it.use == Use.GYM }
            if (slots.values.any { it.use == Use.GYM } && !c.planned[d0.date].orEmpty().any { it.type.contains("Weight", true) }) gyms[mon] = gymsOf(mon) + 1
            if (c.gymOk && !gymThere && gymsOf(mon) < GYM_MAX_WEEK) {
                val s = listOf(Sec.EVENING, Sec.NIGHT, Sec.EARLY).firstOrNull { free(d(), it) }
                if (s != null) {
                    slots[s] = d().slot(s).copy(pick = Pick(Kind.GYM, "Gym · Isometric 20m", 20, GYM_ISO_LOAD, startOf(s), type = "WeightTraining"))
                    gyms[mon] = gymsOf(mon) + 1
                }
            }
            Day(d0.date, slots)
        }
    }

    /** Options for one section when you tap it, ranked by load (highest first), each placed by [placeRun] (best window, or treadmill). */
    fun options(sec: Sec, day: Day, all: List<Day>, c: Ctx): List<Pick> {
        val out = ArrayList<Pick>()
        val otherLong = all.any { d -> d.date != day.date && d.picks.any { it.kind == Kind.LONG } }
        fun add(p: Pick?) { if (p != null) out += p }
        // no doubles on a trip: a day that has a run (planned, or in another section) is offered no other
        val runKinds = setOf(Kind.LONG, Kind.SUBT, Kind.RUN, Kind.DOUBLE)
        if (c.planned[day.date].orEmpty().any { it.type.contains("Run", true) } || Sec.entries.any { it != sec && day.slot(it).let { x -> x.use == Use.RUN || x.pick?.kind in runKinds } }) {
            out += Pick(Kind.GYM, "Gym · Isometric 20m", 20, GYM_ISO_LOAD, startOf(sec), type = "WeightTraining")
            return out
        }
        if (!otherLong) for (m in listOf(90, 120, LONG_CAP)) add(runPick(Kind.LONG, "Long run ${Fmt.dur(m)} easy", m, floor(m * c.easyPerMin), sec, day.date, c, write = true))
        for ((n, w) in SUBT_WORKOUTS) add(runPick(Kind.SUBT, n, w + 30, floor((w + 30) * c.subtPerMin), sec, day.date, c, subtMin = w))
        for (m in RUN_MINUTES + 45 + 60) add(runPick(Kind.RUN, "Easy run ${Fmt.dur(m)}", m, floor(m * c.easyPerMin), sec, day.date, c, write = true))
        out += Pick(Kind.GYM, "Gym · Isometric 20m", 20, GYM_ISO_LOAD, startOf(sec), type = "WeightTraining")
        return out.sortedByDescending { it.load }
    }

    /** Where the week of [mon] lands with the plan: done so far + the rest of the calendar that week + what the plan adds that week. */
    fun weekLandsFor(c: Ctx, days: List<Day>, mon: LocalDate): Double =
        c.doneOf(mon) + c.restPlanned(mon) + days.filter { mondayOf(it.date) == mon }.sumOf { it.addedLoad }

    /** Where this week lands with the plan (see [weekLandsFor]). */
    fun weekLands(c: Ctx, days: List<Day>): Double = weekLandsFor(c, days, c.thisMonday)

    /** One week's landing: where it lands, its floor and its normal load. */
    data class Landing(val monday: LocalDate, val lands: Double, val floor: Double, val normal: Double)

    /** Each Mon–Sun week the plan touches, in order (this week when the plan is empty). */
    fun landings(c: Ctx, days: List<Day>): List<Landing> =
        (days.map { mondayOf(it.date) }.distinct().sorted().ifEmpty { listOf(c.thisMonday) })
            .map { m -> Landing(m, weekLandsFor(c, days, m), c.floorOf(m), c.normalOf(m)) }

    /** Text for the "where you are" line: "Week 186 so far · floor 223 · normal 446". */
    fun whereText(c: Ctx) = "Week ${c.weekDone.toInt()} so far · floor ${c.floor.toInt()} · normal ${c.normalOf(c.thisMonday).toInt()}"

    /**
     * When the reminder for a plan pick starting at [startMin] goes out (minutes after midnight), or null for none: [REMIND_BEFORE] minutes
     * before it. Quiet hours ([QuietHours], 23:00–06:00 unless you changed them) apply: a reminder that falls in them moves to their end if that's still before the start, else
     * none, unless you set the start time yourself ([chosen]): then 05:00–06:00 is allowed (never earlier than 05:00).
     */
    fun reminderAt(startMin: Int, chosen: Boolean): Int? {
        val r = (startMin - REMIND_BEFORE).coerceAtLeast(0)
        val quietTo = QuietHours.to
        if (!QuietHours.isQuiet(r)) return r
        if (QuietHours.overnight && r >= QuietHours.from) return null
        if (chosen && startMin >= 5 * 60) return maxOf(r, 5 * 60)
        return if (quietTo <= startMin) quietTo else null
    }
}
