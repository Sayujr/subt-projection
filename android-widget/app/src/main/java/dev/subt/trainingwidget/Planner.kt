package dev.subt.trainingwidget

import java.time.DayOfWeek
import java.time.LocalDate
import java.time.temporal.ChronoUnit
import java.time.temporal.TemporalAdjusters
import kotlin.math.pow
import kotlin.math.roundToInt

/**
 * "Plan ahead": try ways out of a dip (a trip, a bad patch) before touching the calendar. Pure maths, nothing here reads the
 * phone or writes anything. Every number starts from intervals.icu's own: its Fitness and Fatigue per day, the Fitness- and
 * Fatigue-weighted load it gives each day (its per-sport factors already in), and the load of each planned and library
 * workout. A tool changes some days' load; Fitness (42 days) and Fatigue (7 days) are then played forward day by day.
 * A load the planner had to scale itself (a longer easy run, a ride, a walk) is marked as an estimate.
 */
object Planner {
    private val KC = LoadModel.K_FITNESS

    /** Within this of the "no dip" line counts as level with it. */
    const val LEVEL_WITHIN = 0.25
    /** A dip is only looked for when Fitness sits at least this far under its best of the last weeks. */
    const val DIP_MIN = 1.5
    const val DIP_LOOKBACK_DAYS = 42L
    const val MAX_PICKED = 3
    const val DOUBLE_START_MIN = 18 * 60

    // ------------------------------------------------------------------ what intervals.icu gave us

    /** A planned calendar event. [load] is intervals.icu's own. */
    data class Ev(val id: Long, val date: LocalDate, val type: String, val name: String, val seconds: Int, val load: Double,
                  val description: String?, val paired: Boolean = false, val race: Boolean = false,
                  /** A race's priority in intervals.icu: "A", "B" or "C"; empty for a workout. */
                  val priority: String = "") {
        val minutes: Int get() = (seconds / 60.0).roundToInt()
        val isRun: Boolean get() = type.contains("Run", ignoreCase = true)
    }

    /** A library workout a tool can put on a day. [load] null: intervals.icu has not scored it. */
    data class Lib(val name: String, val type: String, val seconds: Int, val load: Double?, val description: String?)

    /** One day from intervals.icu: end-of-day Fitness and Fatigue, and the day's load as it goes into each. */
    data class Row(val date: LocalDate, val ctl: Double, val atl: Double, val fit: Double, val fat: Double)

    /** [notBefore]: the first day a tool may change (the day after a trip ends, so nothing is added while you are away). */
    class Data(val today: LocalDate, val rows: List<Row>, val events: List<Ev>, val lib: List<Lib>, val factors: Map<String, LoadFactors.F> = emptyMap(),
               val notBefore: LocalDate? = null) {
        val byDate: Map<LocalDate, Row> = rows.associateBy { it.date }
        val last: LocalDate get() = rows.maxOf { it.date }
        fun startingAfter(day: LocalDate?) = Data(today, rows, events, lib, factors, day?.plusDays(1))
    }

    // ------------------------------------------------------------------ the toolkit

    enum class Tool(val key: String, val label: String) {
        SUNDAY("sunday", "Long run rotation"),
        MIDWEEK("midweek", "Midweek long run"),
        EASY_LONG("easy_long", "Easy runs longer"),
        DOUBLE("double", "Evening double"),
        BIKE("bike", "Bike, weekdays"),
        BIKE_WEEKEND("bike_weekend", "Bike, weekends"),
        WALKS("walks", "Walks"),
        XFACTOR("xfactor", "Faster session (X-factor)");
        companion object { fun of(key: String) = values().firstOrNull { it.key == key } }
    }

    data class Scenario(
        val id: String, val name: String, val on: Set<Tool> = emptySet(), val weeks: Int = 8,
        /** Library workout names, used in turn. */
        val sunday: List<String> = emptyList(), val midweek: List<String> = emptyList(),
        val easyTo: Int = 90, val easyEvery: Int = 1,
        val doublesPerWeek: Int = 1, val doubleMin: Int = 40,
        val bikeMin: Int = 30, val bikeWeekendMin: Int = 10, val walkMin: Int = 20,
        /** Take off what usually gets missed: two easy runs a month (the next one made longer) and a ride a fortnight. */
        val realistic: Boolean = false,
        /** The faster session: library workouts in turn, one every [xEvery] weeks, from [xStart] ([XFactor.START_SIGNS], [XFactor.START_RACE] or a date). */
        val xWork: List<String> = emptyList(), val xEvery: Int = 2, val xStart: String = XFactor.START_SIGNS,
    )

    val EASY_DAYS = setOf(DayOfWeek.MONDAY, DayOfWeek.FRIDAY)
    val WALK_DAYS = setOf(DayOfWeek.MONDAY, DayOfWeek.WEDNESDAY, DayOfWeek.FRIDAY)
    val MIDWEEK_DAY: DayOfWeek = DayOfWeek.WEDNESDAY
    val LONG_DAY: DayOfWeek = DayOfWeek.SUNDAY

    sealed class Change {
        abstract val tool: Tool
        abstract val date: LocalDate
        abstract val type: String
        /** Load added (or taken off when negative), before the sport's factor. */
        abstract val loadDelta: Double
        abstract val minutesDelta: Int
        abstract val estimate: Boolean
        /** False: a guess at what gets missed, for the graph only. Never written. */
        open val writes: Boolean get() = true

        data class Swap(override val tool: Tool, val ev: Ev, val to: Lib, override val loadDelta: Double, override val estimate: Boolean) : Change() {
            override val date get() = ev.date
            override val type get() = ev.type
            override val minutesDelta get() = (to.seconds - ev.seconds) / 60
        }
        data class Resize(override val tool: Tool, val ev: Ev, val toMin: Int, val newName: String, val newDescription: String, override val loadDelta: Double) : Change() {
            override val date get() = ev.date
            override val type get() = ev.type
            override val minutesDelta get() = toMin - ev.minutes
            override val estimate get() = true
        }
        data class Add(override val tool: Tool, override val date: LocalDate, override val type: String, val name: String, val minutes: Int,
                       val description: String?, override val loadDelta: Double, val startMin: Int = 0) : Change() {
            override val minutesDelta get() = minutes
            override val estimate get() = true
        }
        /** Something the "allow for missed days" switch takes off or adds in the projection. */
        data class Slip(override val tool: Tool, override val date: LocalDate, override val type: String, override val loadDelta: Double, override val minutesDelta: Int) : Change() {
            override val estimate get() = true
            override val writes get() = false
        }
    }

    // ------------------------------------------------------------------ small helpers

    private val STEP = Regex("""^(\s*-\s*)((?:\d+h\s*)?\d+m(?:\s*\d+s)?|\d+h|\d+s)(\b.*)$""")
    private val REPEAT = Regex("""^.*?\b(\d+)x\s*$""")

    /** The target text of a workout's first timed step ("59-64% HR press lap"), to write a new step the same way. */
    fun stepTarget(desc: String?): String? = desc?.lines()?.firstNotNullOfOrNull { STEP.matchEntire(it)?.groupValues?.get(3)?.trim()?.takeIf { t -> t.isNotEmpty() } }

    /**
     * A run's steps after taking it from [fromMin] to [toMin] minutes. One timed step (also inside "2x") is resized when the
     * minutes divide evenly: "2x / - 30m" at 90 becomes "2x / - 45m". Otherwise the extra goes in as one last step with the
     * same target as the first. Null when it can't be done (no timed step, a step it can't read, or shorter than the steps allow), and
     * when the new steps don't add up to exactly [toMin] or to the change asked for.
     */
    fun resizeSteps(desc: String?, fromMin: Int, toMin: Int): String? {
        fun total(t: String?) = PowerBars.parseDescription(t).sumOf { it.seconds }
        return resized(desc, fromMin, toMin)?.takeIf { val now = total(it); now == toMin * 60 && now - total(desc) == (toMin - fromMin) * 60 }
    }

    private fun resized(desc: String?, fromMin: Int, toMin: Int): String? {
        val lines = (desc ?: return null).lines()
        if (lines.any { !STEP.matches(it) && it.trim().startsWith("-") && it.trim().drop(1).trim().firstOrNull()?.isDigit() == true }) return null   // a distance step
        val idx = lines.indices.filter { STEP.matches(lines[it]) }
        if (idx.isEmpty() || toMin <= 0) return null
        if (idx.size == 1) {
            val i = idx[0]
            val reps = (i - 1 downTo 0).firstOrNull { lines[it].isNotBlank() }?.takeIf { it == i - 1 }?.let { REPEAT.matchEntire(lines[it])?.groupValues?.get(1)?.toIntOrNull() } ?: 1
            if (toMin % reps == 0) {
                val m = STEP.matchEntire(lines[i])!!
                return lines.mapIndexed { k, l -> if (k == i) m.groupValues[1] + stepTime(toMin / reps, 'h' in m.groupValues[2]) + m.groupValues[3] else l }.joinToString("\n")
            }
        }
        val delta = toMin - fromMin
        if (delta <= 0) return null
        val target = stepTarget(desc) ?: return null
        // after the block the last step sits in, so it is not repeated
        var at = idx.last() + 1
        while (at < lines.size && lines[at].isNotBlank()) at++
        return (lines.subList(0, at) + listOf("", "- ${delta}m $target") + lines.subList(at, lines.size)).joinToString("\n")
    }

    private fun stepTime(min: Int, hours: Boolean) = if (hours && min >= 60) "${min / 60}h" + (if (min % 60 > 0) "${min % 60}m" else "") else "${min}m"

    /** "60m Easy" at 90 minutes becomes "90m Easy"; a name without the minutes is kept. */
    fun resizedName(name: String, fromMin: Int, toMin: Int): String =
        if (name.startsWith("${fromMin}m")) "${toMin}m" + name.removePrefix("${fromMin}m") else name

    const val DOUBLE_NAME = "Easy run (double)"
    private fun isEasy(e: Ev) = e.isRun && e.name.contains("easy", ignoreCase = true) && e.name != DOUBLE_NAME

    /** Load per minute of your planned easy runs (the middle one), for a double. */
    fun easyRate(d: Data): Double {
        val r = d.events.filter { isEasy(it) && it.seconds > 0 && it.load > 0 }.map { it.load * 60.0 / it.seconds }.sorted()
        return if (r.isEmpty()) 0.45 else r[r.size / 2]
    }

    /**
     * Load per minute and the step target for an easy session of [type]: from your own planned sessions of that sport when
     * there are any (the middle one), else from the gentlest quarter of the library's ([word] in the name), else [fallback].
     */
    private fun rate(d: Data, type: String, word: String?, fallback: Double): Pair<Double, String?> {
        fun <T> mid(items: List<T>, at: Double, r: (T) -> Double): T? = items.sortedBy(r).let { if (it.isEmpty()) null else it[((it.size - 1) * at).roundToInt()] }
        mid(d.events.filter { it.type.contains(type, true) && !it.race && it.seconds > 0 && it.load > 0 }, 0.5) { it.load * 60.0 / it.seconds }
            ?.let { return (it.load * 60.0 / it.seconds) to stepTarget(it.description) }
        mid(d.lib.filter { it.type.contains(type, true) && it.seconds > 0 && (it.load ?: 0.0) > 0 && (word == null || it.name.contains(word, true)) }, 0.25) { it.load!! * 60.0 / it.seconds }
            ?.let { return (it.load!! * 60.0 / it.seconds) to stepTarget(it.description) }
        return fallback to null
    }

    fun rideRate(d: Data): Pair<Double, String?> = rate(d, "Ride", "easy", LoadImpact.rideLoad(60) / 60.0)
    fun walkRate(d: Data): Pair<Double, String?> = rate(d, "Walk", null, 0.1)

    private val TEST = Regex("""\bTT\b|time trial|\bCPT\b|\bCP ?test""", RegexOption.IGNORE_CASE)

    /** The days of a race or a test. */
    private fun tests(d: Data): Set<LocalDate> = d.events.filter { it.race || TEST.containsMatchIn(it.name) }.map { it.date }.toSet()

    /** The day of and the day before a race or a test: left alone. */
    private fun guarded(d: Data): Set<LocalDate> = tests(d).flatMap { listOf(it, it.minusDays(1)) }.toSet()

    /** Race and test days, and the day before each. */
    fun guardDays(d: Data): Set<LocalDate> = guarded(d)

    /** The race or test that makes [day] a day to leave alone: that day's or the next day's. */
    fun guardReason(d: Data, day: LocalDate): Ev? = d.events.filter { (it.race || TEST.containsMatchIn(it.name)) && (it.date == day || it.date == day.plusDays(1)) }.minByOrNull { it.date }

    /** Days that have a double in [events]. */
    fun doubled(events: List<Ev>, today: LocalDate): Set<LocalDate> =
        Doubles.days(events.filter { it.isRun && !it.race }.map { Doubles.Run(it.date, it.name, it.seconds, it.paired || !it.date.isBefore(today)) })

    /** The window a scenario works in: from tomorrow (or the day after a trip) to the Sunday that ends its [Scenario.weeks]th week, never past the plan. */
    fun window(d: Data, sc: Scenario): Pair<LocalDate, LocalDate> {
        val from = maxOf(d.today.plusDays(1), d.notBefore ?: d.today)
        val end = from.with(TemporalAdjusters.nextOrSame(DayOfWeek.SUNDAY)).plusWeeks(sc.weeks.toLong() - 1).let { if (it.isAfter(d.last)) d.last else it }
        return from to end
    }

    private fun weekIndex(from: LocalDate, date: LocalDate): Int =
        (ChronoUnit.DAYS.between(from.with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY)), date) / 7).toInt()

    // ------------------------------------------------------------------ tools to changes

    fun changes(d: Data, sc: Scenario): List<Change> {
        val (from, end) = window(d, sc)
        val guard = guarded(d)
        val open = d.events.filter { !it.paired && !it.race && !it.date.isBefore(from) && !it.date.isAfter(end) }.sortedBy { it.date }
        val out = ArrayList<Change>()
        fun libBy(name: String) = d.lib.firstOrNull { it.name == name && it.type.contains("Run", true) } ?: d.lib.firstOrNull { it.name == name }

        fun rotate(tool: Tool, day: DayOfWeek, names: List<String>, skip: Set<LocalDate>) {
            val libs = names.mapNotNull { libBy(it) }
            if (libs.isEmpty()) return
            var n = 0
            for (date in generateSequence(from) { it.plusDays(1) }.takeWhile { !it.isAfter(end) }.filter { it.dayOfWeek == day }) {
                val ev = open.filter { it.date == date && it.isRun }.maxByOrNull { it.seconds } ?: continue
                if (date in skip) continue   // the rotation goes on with the same workout the week after
                val to = libs[n % libs.size]; n++
                if (to.name == ev.name && to.description == ev.description) continue
                val load = to.load ?: (if (ev.seconds > 0) ev.load * to.seconds / ev.seconds else ev.load)
                out += Change.Swap(tool, ev, to, load - ev.load, to.load == null)
            }
        }
        if (Tool.SUNDAY in sc.on) rotate(Tool.SUNDAY, LONG_DAY, sc.sunday, tests(d))
        if (Tool.MIDWEEK in sc.on) rotate(Tool.MIDWEEK, MIDWEEK_DAY, sc.midweek, guard)

        if (Tool.XFACTOR in sc.on) {
            val libs = sc.xWork.mapNotNull { libBy(it) }
            val start = XFactor.startOf(d, sc.xStart, from)
            if (libs.isNotEmpty() && start != null) XFactor.days(d, start, XFactor.endOf(d, sc.xStart, end), sc.xEvery.coerceAtLeast(2)).forEachIndexed { i, ev ->
                val to = libs[i % libs.size]
                out += Change.Swap(Tool.XFACTOR, ev, to, (to.load ?: (if (ev.seconds > 0) ev.load * to.seconds / ev.seconds else ev.load)) - ev.load, to.load == null)
            }
        }

        val easy = open.filter { isEasy(it) && it.date.dayOfWeek in EASY_DAYS && it.date !in guard }
        if (Tool.EASY_LONG in sc.on) for (ev in easy) {
            if (weekIndex(from, ev.date) % sc.easyEvery.coerceAtLeast(1) != 0 || ev.minutes >= sc.easyTo || ev.minutes <= 0) continue
            val text = resizeSteps(ev.description, ev.minutes, sc.easyTo) ?: continue
            out += Change.Resize(Tool.EASY_LONG, ev, sc.easyTo, resizedName(ev.name, ev.minutes, sc.easyTo), text, ev.load * (sc.easyTo - ev.minutes) / ev.minutes)
        }
        if (Tool.DOUBLE in sc.on && sc.doublesPerWeek > 0) {
            val rate = easyRate(d)
            val target = stepTarget(easy.firstOrNull()?.description ?: open.firstOrNull { isEasy(it) }?.description)
            // one a week, whatever an older scenario says, and none in a week that has one
            val has = doubled(d.events, d.today)
            for ((_, wk) in easy.groupBy { weekIndex(from, it.date) }) wk.firstOrNull()?.takeIf { !Doubles.weekTaken(it.date, has) }?.let { ev ->
                out += Change.Add(Tool.DOUBLE, ev.date, "Run", DOUBLE_NAME, sc.doubleMin, target?.let { "- ${sc.doubleMin}m $it" }, Math.floor(sc.doubleMin * rate), DOUBLE_START_MIN)
            }
        }
        fun blocks(min: Int, target: String?): String? = target?.let { if (min >= 20 && min % 10 == 0) "${min / 10}x\n- 10m $it" else "- ${min}m $it" }
        fun addDaily(tool: Tool, type: String, min: Int, rate: Pair<Double, String?>, name: String, days: (DayOfWeek) -> Boolean, block: Boolean) {
            if (min <= 0) return
            for (date in generateSequence(from) { it.plusDays(1) }.takeWhile { !it.isAfter(end) }.filter { days(it.dayOfWeek) }) {
                if (d.events.any { it.date == date && it.type.contains(type, true) }) continue
                val load = Math.round(min * rate.first * 10) / 10.0
                out += Change.Add(tool, date, type, name, min, if (block) blocks(min, rate.second) else rate.second?.let { "- ${min}m $it" }, load)
            }
        }
        if (Tool.BIKE in sc.on) addDaily(Tool.BIKE, "Ride", sc.bikeMin, rideRate(d), "${sc.bikeMin}m Easy Bike", { it.value <= 5 }, block = true)
        if (Tool.BIKE_WEEKEND in sc.on) addDaily(Tool.BIKE_WEEKEND, "Ride", sc.bikeWeekendMin, rideRate(d), "${sc.bikeWeekendMin}m Easy Bike", { it.value >= 6 }, block = true)
        if (Tool.WALKS in sc.on) addDaily(Tool.WALKS, "Walk", sc.walkMin, walkRate(d), "${sc.walkMin}m Walk", { it in WALK_DAYS }, block = false)

        if (sc.realistic) {
            // every fourth easy run is missed (about two a month) and the one after it runs half as long again
            val resized = out.filterIsInstance<Change.Resize>().associateBy { it.ev.id }
            easy.forEachIndexed { i, ev ->
                val planned = ev.load + (resized[ev.id]?.loadDelta ?: 0.0)
                val mins = resized[ev.id]?.toMin ?: ev.minutes
                if (i % 4 == 1) out += Change.Slip(Tool.EASY_LONG, ev.date, "Run", -planned, -mins)
                else if (i % 4 == 2 && resized[ev.id] == null) out += Change.Slip(Tool.EASY_LONG, ev.date, "Run", ev.load * 0.5, ev.minutes / 2)
            }
            // one ride in ten is missed (one a fortnight on weekdays)
            out.filterIsInstance<Change.Add>().filter { it.tool == Tool.BIKE }.forEachIndexed { i, a -> if (i % 10 == 6) out += Change.Slip(Tool.BIKE, a.date, "Ride", -a.loadDelta, -a.minutes) }
        }
        return out
    }

    // ------------------------------------------------------------------ projection

    class Series(val dates: List<LocalDate>, val ctl: List<Double>, val atl: List<Double>) {
        fun ctlOn(d: LocalDate): Double? = dates.indexOf(d).takeIf { it >= 0 }?.let { ctl[it] }
        fun formOn(d: LocalDate): Double? = dates.indexOf(d).takeIf { it >= 0 }?.let { FormCalc.of(ctl[it], atl[it]) }
        val lowestForm: Double? get() = dates.indices.minOfOrNull { FormCalc.of(ctl[it], atl[it]) }
    }

    /** Fitness and Fatigue from today to the last day intervals.icu gave, with [changes] added to its own loads. */
    fun project(d: Data, changes: List<Change> = emptyList()): Series? {
        val start = d.byDate[d.today.minusDays(1)] ?: return null
        val extraFit = HashMap<LocalDate, Double>(); val extraFat = HashMap<LocalDate, Double>()
        for (c in changes) {
            val f = LoadFactors.of(c.type, d.factors)
            extraFit[c.date] = (extraFit[c.date] ?: 0.0) + c.loadDelta * f.ctl
            extraFat[c.date] = (extraFat[c.date] ?: 0.0) + c.loadDelta * f.atl
        }
        var c = start.ctl; var a = start.atl
        val dates = ArrayList<LocalDate>(); val cs = ArrayList<Double>(); val asx = ArrayList<Double>()
        var day = d.today
        while (!day.isAfter(d.last)) {
            val r = d.byDate[day]
            val st = LoadModel.step(c, a, ((r?.fit ?: 0.0) + (extraFit[day] ?: 0.0)).coerceAtLeast(0.0), ((r?.fat ?: 0.0) + (extraFat[day] ?: 0.0)).coerceAtLeast(0.0))
            c = st.first; a = st.second
            dates += day; cs += c; asx += a
            day = day.plusDays(1)
        }
        return Series(dates, cs, asx)
    }

    /** What each tool adds to Fitness on [on], by itself. The tools' shares add up to the whole change. */
    fun shares(d: Data, changes: List<Change>, on: LocalDate): Map<Tool, Double> {
        val out = LinkedHashMap<Tool, Double>()
        for (c in changes) {
            val days = ChronoUnit.DAYS.between(c.date, on)
            if (days < 0 || c.date.isBefore(d.today)) continue
            out[c.tool] = (out[c.tool] ?: 0.0) + c.loadDelta * LoadFactors.of(c.type, d.factors).ctl * KC * (1 - KC).pow(days.toInt())
        }
        return out
    }

    /** Minutes a week each tool adds, averaged over the scenario's weeks. */
    fun minutesPerWeek(changes: List<Change>, weeks: Int): Map<Tool, Int> =
        changes.groupBy { it.tool }.mapValues { (_, cs) -> (cs.sumOf { it.minutesDelta }.toDouble() / weeks.coerceAtLeast(1)).roundToInt() }

    // ------------------------------------------------------------------ your limits, week by week

    /** What you want a week to stay under: Fitness gained in the week, and the lowest Form. They only warn. */
    data class Limits(val ramp: Double = 2.0, val form: Double = -30.0)

    /** A Monday to Sunday week of a projection. [gain] is Fitness on its Sunday less the Sunday before: intervals.icu's ramp rate on that day. */
    class Week(val end: LocalDate, val gain: Double, val load: Double, val lowForm: Double?, val overRamp: Boolean, val overForm: Boolean) {
        val over: Boolean get() = overRamp || overForm
    }

    /** Compared as shown (one decimal), so "+2.0" is not over a limit of +2.0. */
    fun overRamp(gain: Double?, l: Limits): Boolean = gain != null && Math.round(gain * 10) > Math.round(l.ramp * 10)
    fun overForm(form: Double?, l: Limits): Boolean = form != null && form.roundToInt() < l.form.roundToInt()

    /** Each week from this one to [until]. */
    fun weeks(d: Data, s: Series, changes: List<Change>, l: Limits, until: LocalDate): List<Week> {
        val extra = HashMap<LocalDate, Double>()
        for (c in changes) extra[c.date] = (extra[c.date] ?: 0.0) + c.loadDelta * LoadFactors.of(c.type, d.factors).ctl
        val out = ArrayList<Week>()
        var sun = d.today.with(TemporalAdjusters.nextOrSame(DayOfWeek.SUNDAY))
        while (!sun.isAfter(until)) {
            val end = s.ctlOn(sun) ?: break
            val before = s.ctlOn(sun.minusDays(7)) ?: d.byDate[sun.minusDays(7)]?.ctl
            if (before != null) {
                val days = (0L..6L).map { sun.minusDays(it) }
                val low = days.mapNotNull { s.formOn(it) }.minOrNull()
                out += Week(sun, end - before, days.sumOf { (d.byDate[it]?.fit ?: 0.0) + (extra[it] ?: 0.0) }, low, overRamp(end - before, l), overForm(low, l))
            }
            sun = sun.plusWeeks(1)
        }
        return out
    }

    /** Names one change, so a tick stays with it when the page is drawn again. */
    fun key(c: Change): String = c.tool.key + "|" + c.date + "|" + when (c) { is Change.Swap -> c.ev.id; is Change.Resize -> c.ev.id; is Change.Add -> c.name; is Change.Slip -> "slip" }

    // ------------------------------------------------------------------ the dip, and the line without it

    /** [before] is Fitness the day before the dip began. [line] is Fitness day by day had the dip not happened, from [start] on. */
    class Dip(val start: LocalDate, val end: LocalDate, val before: Double, val line: Map<LocalDate, Double>) {
        fun gapOn(d: LocalDate, ctl: Double): Double? = line[d]?.let { it - ctl }
    }

    /**
     * Where the dip began: the trip's first day when a trip ended in the last weeks (or is on), else the day Fitness was at its
     * best in the last [DIP_LOOKBACK_DAYS] days when it now sits [DIP_MIN] or more under that. Null: no dip to climb out of.
     */
    fun dipStart(d: Data, tripStart: LocalDate?, tripEnd: LocalDate?): Pair<LocalDate, LocalDate>? {
        val yesterday = d.today.minusDays(1)
        if (tripStart != null && tripEnd != null && !tripStart.isAfter(d.today) && !tripEnd.isBefore(d.today.minusDays(DIP_LOOKBACK_DAYS)) && d.byDate[tripStart.minusDays(1)] != null)
            return tripStart to tripEnd
        val now = d.byDate[yesterday] ?: return null
        val best = d.rows.filter { !it.date.isAfter(yesterday) && !it.date.isBefore(d.today.minusDays(DIP_LOOKBACK_DAYS)) }.maxByOrNull { it.ctl } ?: return null
        if (best.ctl - now.ctl < DIP_MIN || best.date == yesterday) return null
        return best.date.plusDays(1) to yesterday
    }

    const val NORMAL_WEEKS = 4L

    /**
     * The "no dip" line: Fitness had you kept training as before the dip. Each day from the dip's first on gets your usual load
     * for that weekday: the weekday pattern of the [NORMAL_WEEKS] weeks before, scaled to the higher of the last two or the
     * last four weeks' average, and never less than what holds Fitness where it was (so a recovery week before the dip doesn't
     * pull the line down). It uses only what you did, so it stays put when the plan changes. Null without that history.
     */
    fun dip(d: Data, tripStart: LocalDate? = null, tripEnd: LocalDate? = null): Dip? {
        val (start, end) = dipStart(d, tripStart, tripEnd) ?: return null
        val before = d.byDate[start.minusDays(1)] ?: return null
        val past = (1..NORMAL_WEEKS * 7).map { d.byDate[start.minusDays(it)] ?: return null }
        val avg4 = past.sumOf { it.fit } / past.size
        if (avg4 <= 0.0) return null
        val avg2 = past.take(14).sumOf { it.fit } / 14
        val scale = maxOf(avg4, avg2, before.ctl) / avg4
        val normal = past.groupBy { it.date.dayOfWeek }.mapValues { (_, r) -> r.sumOf { it.fit } / r.size * scale }
        var c = before.ctl
        val line = LinkedHashMap<LocalDate, Double>()
        var day = start
        while (!day.isAfter(d.last)) {
            c = LoadModel.stepFitness(c, normal[day.dayOfWeek] ?: 0.0)
            line[day] = c
            day = day.plusDays(1)
        }
        return Dip(start, end, before.ctl, line)
    }

    // ------------------------------------------------------------------ one scenario, worked out

    class Result(val scenario: Scenario?, val changes: List<Change>, val series: Series,
                 /** The first day Fitness is back to where it was before the dip. */
                 val back: LocalDate?,
                 /** The first day Fitness is level with the "no dip" line. */
                 val level: LocalDate?,
                 val lowestForm: Double?, val shares: Map<Tool, Double>, val minutes: Map<Tool, Int>, val horizon: LocalDate) {
        val writes: List<Change> get() = changes.filter { it.writes }
        val estimate: Boolean get() = changes.any { it.estimate }
    }

    /** [keep]: the changes to count (the ones ticked on the review page). */
    fun result(d: Data, sc: Scenario?, dip: Dip?, keep: (Change) -> Boolean = { true }): Result? {
        val ch = if (sc == null) emptyList() else changes(d, sc).filter(keep)
        val s = project(d, ch) ?: return null
        val horizon = if (sc == null) d.last else window(d, sc).second
        val back = dip?.let { dp -> s.dates.indices.firstOrNull { Math.round(s.ctl[it] * 10) / 10.0 >= Math.round(dp.before * 10) / 10.0 }?.let { s.dates[it] } }
        val level = dip?.let { dp -> s.dates.indices.firstOrNull { i -> dp.line[s.dates[i]]?.let { it - s.ctl[i] <= LEVEL_WITHIN } == true }?.let { s.dates[it] } }
        return Result(sc, ch, s, back, level, s.lowestForm, shares(d, ch, horizon), minutesPerWeek(ch, sc?.weeks ?: 1), horizon)
    }

    /** Planned minutes a week in the scenario's weeks, before any tool. */
    fun plannedMinutesPerWeek(d: Data, weeks: Int): Int {
        val from = d.today.plusDays(1); val end = from.plusWeeks(weeks.toLong())
        return (d.events.filter { !it.date.isBefore(from) && it.date.isBefore(end) }.sumOf { it.seconds } / 60.0 / weeks.coerceAtLeast(1)).roundToInt()
    }

    /** Scenarios offered the first time, built only from what your calendar and library hold. */
    fun starters(d: Data): List<Scenario> = listOf(
        Scenario("s1", "Longer easy runs", setOf(Tool.EASY_LONG), weeks = 5),
        Scenario("s2", "Easy runs + a double", setOf(Tool.EASY_LONG, Tool.DOUBLE), weeks = 5),
        Scenario("s3", "Bike on weekdays", setOf(Tool.BIKE), weeks = 8),
    )

    fun dur(min: Int): String = if (min >= 60) "${min / 60}h${"%02d".format(min % 60)}" else "$min min"
    fun signed1(v: Double): String = (if (v >= 0) "+" else "−") + String.format(java.util.Locale.US, "%.1f", Math.abs(v))
}
