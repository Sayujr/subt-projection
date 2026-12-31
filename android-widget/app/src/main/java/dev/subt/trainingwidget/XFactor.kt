package dev.subt.trainingwidget

import java.time.DayOfWeek
import java.time.LocalDate
import java.time.temporal.ChronoUnit
import java.time.temporal.TemporalAdjusters
import java.util.Locale
import kotlin.math.roundToInt

/**
 * When a faster session (an "X-factor" day: hills or short fast reps) is worth adding to a SubT plan. Three signs, all needed:
 * SubT has felt controlled for three of the last four weeks (heart rate at the same power and your own ratings must agree), Form has
 * stopped falling, and there is a race to aim at. It then takes the place of Thursday's SubT every second week, from eight weeks
 * before the race until its taper starts. Pure: the numbers come from intervals.icu, nothing here reads or writes.
 */
object XFactor {
    const val WEEKS_BEFORE = 8L
    const val WEEKS_SEEN = 4
    const val WEEKS_NEEDED = 3
    /** Power per heartbeat may sit this far under your usual and still count as steady. */
    const val STEADY = 0.97
    /** On intervals.icu's 1 to 10 scale; 7 is "hard". */
    const val RPE_OK = 6.0
    const val BASE_DAYS = 42L
    /** Mean Form of a week may be this much lower than the week before and still count as level. */
    const val LEVEL = 2.0
    val DAY: DayOfWeek = DayOfWeek.THURSDAY

    /** A run: [ratio] is intervals.icu's power : heart rate, [rpe] your rating. */
    class Run(val date: LocalDate, val name: String, val ratio: Double?, val rpe: Int?)

    /** An upcoming race; [taperDays] by its priority, as everywhere else in the app. */
    class Aim(val date: LocalDate, val name: String, val priority: String) {
        val taperDays: Long get() = when (priority) { "A" -> 14; "B" -> 10; "C" -> 5; else -> 0 }
        val taperFrom: LocalDate get() = date.minusDays(taperDays)
        /** The weeks a faster session belongs in: null for a C race, which is a tune-up itself. */
        val from: LocalDate? get() = if (priority == "A" || priority == "B") date.minusWeeks(WEEKS_BEFORE) else null
        val to: LocalDate get() = taperFrom.minusDays(1)
    }

    /** One finished week. Null: nothing to judge it by. */
    class Week(val monday: LocalDate, val hr: Boolean?, val felt: Boolean?) {
        val ok get() = hr == true && felt == true
        val disagree get() = hr != null && felt != null && hr != felt
    }

    class Sign(val ok: Boolean, val title: String, val text: String, val note: String? = null)

    class State(val controlled: Sign, val form: Sign, val race: Sign, val aim: Aim?, val today: LocalDate) {
        val signs get() = listOf(controlled, form, race)
        val open: Boolean get() = aim?.from?.let { !today.isBefore(it) && !today.isAfter(aim.to) } == true
        val good: Boolean get() = signs.all { it.ok } && open
    }

    private fun monday(d: LocalDate) = d.with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY))
    private fun median(l: List<Double>): Double? = if (l.isEmpty()) null else l.sorted().let { s -> if (s.size % 2 == 1) s[s.size / 2] else (s[s.size / 2 - 1] + s[s.size / 2]) / 2 }
    private fun one(v: Double) = String.format(Locale.US, "%.0f", v).replace("-", "−").let { if (it == "−0") "0" else it }
    private fun day(d: LocalDate) = "${d.dayOfMonth} ${d.month.name.take(3).lowercase().replaceFirstChar { it.uppercase() }}"

    /** The last [WEEKS_SEEN] finished weeks, oldest first. */
    fun weeks(runs: List<Run>, today: LocalDate): List<Week> {
        val sub = runs.filter { SubtWorkouts.isSubtWorkout(it.name) }
        return (WEEKS_SEEN downTo 1).map { back ->
            val mon = monday(today).minusWeeks(back.toLong())
            val mine = sub.filter { !it.date.isBefore(mon) && it.date.isBefore(mon.plusWeeks(1)) }
            val base = sub.filter { it.date.isBefore(mon) && !it.date.isBefore(mon.minusDays(BASE_DAYS)) }.mapNotNull { it.ratio }
            val now = median(mine.mapNotNull { it.ratio }); val usual = if (base.size >= 3) median(base) else null
            Week(mon, if (now != null && usual != null) now >= usual * STEADY else null, median(mine.mapNotNull { it.rpe?.toDouble() })?.let { it <= RPE_OK })
        }
    }

    fun controlled(weeks: List<Week>): Sign {
        val n = weeks.count { it.ok }
        val last = weeks.lastOrNull()
        val ok = n >= WEEKS_NEEDED && last?.ok == true
        val why = when {
            ok -> "Heart rate at the same power and your ratings agree."
            last == null || (last.hr == null && last.felt == null) -> "No SubT with power, heart rate or a rating last week."
            last.felt == null -> "Last week's SubT runs have no rating yet. Rate them in intervals.icu or Garmin."
            last.hr == null -> "Not enough earlier SubT runs to compare last week's heart rate with."
            last.hr == false && last.felt == false -> "Last week heart rate was up for the same power, and you rated it hard."
            last.hr == false -> "Last week heart rate was up for the same power."
            last.felt == false -> "You rated last week's SubT hard."
            else -> "Last week was controlled. It takes $WEEKS_NEEDED of $WEEKS_SEEN."
        }
        return Sign(ok, "SubT feels controlled", "$n of the last $WEEKS_SEEN weeks. $why",
            if (last?.disagree == true) "Heart rate and your ratings disagree about last week. Both have to say yes." else null)
    }

    private fun mean(form: Map<LocalDate, Double>, last: LocalDate): Double? = (0L..6L).mapNotNull { form[last.minusDays(it)] }.takeIf { it.size == 7 }?.average()

    /** [form]: Form by day, done and planned. The week that has just gone against the one before, and the two weeks to come. */
    fun form(form: Map<LocalDate, Double>, today: LocalDate, unit: String): Sign {
        val t = "Form has stopped falling"
        val y = today.minusDays(1)
        val now = mean(form, y); val before = mean(form, y.minusWeeks(1))
        if (now == null || before == null) return Sign(false, t, "Not enough days from intervals.icu to tell yet.")
        val next = (1L..14L).mapNotNull { k -> mean(form, y.plusDays(k))?.let { y.plusDays(k) to it } }
        val low = form.filter { it.key.isAfter(y) }.keys.sorted().mapNotNull { d -> mean(form, d)?.let { d to it } }.minByOrNull { it.second }
        return when {
            now < before - LEVEL -> Sign(false, t, "Still falling: ${one(before)}$unit to ${one(now)}$unit, week on week." + (low?.let { " Your plan is lowest around ${day(it.first)}." } ?: ""))
            next.any { it.second < now - LEVEL } -> Sign(false, t, "Your plan takes it down again, to about ${one(next.minOf { it.second })}$unit in the next two weeks." + (low?.let { " Lowest around ${day(it.first)}." } ?: ""))
            else -> Sign(true, t, "Level at about ${one(now)}$unit, and your plan keeps it there for two weeks.")
        }
    }

    /** The next A or B race whose taper hasn't started. */
    fun aim(races: List<Aim>, today: LocalDate): Aim? = races.filter { it.from != null && it.taperFrom.isAfter(today) }.minByOrNull { it.date }

    fun race(aim: Aim?, today: LocalDate): Sign {
        val t = "A race to aim at"
        val from = aim?.from ?: return Sign(false, t, "No A or B race on your calendar.")
        val weeks = ChronoUnit.DAYS.between(today, aim.date) / 7
        return Sign(true, t, "${aim.name.take(34)}, ${day(aim.date)} (${aim.priority}) · $weeks weeks. X weeks: ${day(from)} to ${day(aim.to)}, then taper.")
    }

    fun state(runs: List<Run>, form: Map<LocalDate, Double>, races: List<Aim>, today: LocalDate, unit: String): State {
        val a = aim(races, today)
        return State(controlled(weeks(runs, today)), form(form, today, unit), race(a, today), a, today)
    }

    /** The line under "Not yet" or "Good time to add one". */
    fun line(s: State): String = when {
        s.good -> "One every second week, in place of a SubT day, never on top."
        s.signs.all { it.ok } -> "All three signs are there. The X weeks open on ${day(s.aim!!.from!!)}."
        !s.form.ok -> "Fitness still comes first: another fast day now adds fatigue, not speed."
        !s.controlled.ok -> "SubT is still doing the work. Let it settle first."
        else -> "It helps most in the ${WEEKS_BEFORE} weeks before a race. Without one, SubT alone builds more."
    }

    // ------------------------------------------------------------------ in the plan

    /** A session that is already a fast day. */
    private val FAST = Regex("""\bhills?\b|\b(200|300|400|600|800)\s*(m|s)?\b|45\s*/\s*15|\bstrides?\b|fartlek|\bVO2|\bTT\b|time trial|\bCPT\b|\bCP ?test""", RegexOption.IGNORE_CASE)
    fun isFast(name: String) = FAST.containsMatchIn(name)

    /** Library workouts that can be the faster session: runs up to 80 minutes that are fast and not SubT. */
    fun choices(lib: List<Planner.Lib>): List<Planner.Lib> = lib.filter { it.type.contains("Run", true) && it.seconds in 1..80 * 60 && isFast(it.name) && !SubtWorkouts.isSubtWorkout(it.name) }
    fun usual(lib: List<Planner.Lib>): String? = choices(lib).let { l -> l.firstOrNull { it.name.contains("hill", true) } ?: l.firstOrNull() }?.name

    const val START_SIGNS = "signs"
    const val START_RACE = "race"

    fun aims(d: Planner.Data): List<Aim> = d.events.filter { it.race && it.isRun }.map { Aim(it.date, it.name, it.priority) }

    /** The first Monday from [from] on around which planned Form is level: the part of the signs a plan can tell. */
    fun levelFrom(d: Planner.Data, from: LocalDate): LocalDate? {
        val s = Planner.project(d) ?: return null
        val form = HashMap<LocalDate, Double>()
        d.rows.filter { it.date.isBefore(d.today) }.forEach { form[it.date] = FormCalc.of(it.ctl, it.atl) }
        s.dates.forEach { x -> s.formOn(x)?.let { form[x] = it } }
        return generateSequence(from.with(TemporalAdjusters.nextOrSame(DayOfWeek.MONDAY))) { it.plusWeeks(1) }.takeWhile { !it.isAfter(d.last) }.firstOrNull { form(form, it, "").ok }
    }

    /** From when a scenario puts them in, or null when that isn't in the plan (no race, or Form never levels off). */
    fun startOf(d: Planner.Data, start: String, from: LocalDate): LocalDate? = when (start) {
        START_SIGNS -> levelFrom(d, from)
        START_RACE -> aim(aims(d), d.today)?.from
        else -> runCatching { LocalDate.parse(start) }.getOrNull()
    }?.let { maxOf(it, from) }

    /** Aimed at a race, they stop when its taper starts. */
    fun endOf(d: Planner.Data, start: String, end: LocalDate): LocalDate = if (start != START_RACE) end else aim(aims(d), d.today)?.to?.let { minOf(it, end) } ?: end

    /**
     * The SubT days a faster session replaces: Thursdays, at least [every] weeks from any other fast day, test or race, never in a
     * taper, nor on the day of or before a test or race.
     */
    fun days(d: Planner.Data, start: LocalDate, end: LocalDate, every: Int): List<Planner.Ev> {
        val guard = Planner.guardDays(d); val aims = aims(d)
        val fast = d.events.filter { it.isRun && (it.race || isFast(it.name)) }.map { monday(it.date) }.toMutableList()
        val out = ArrayList<Planner.Ev>()
        for (e in d.events.filter { it.isRun && !it.race && !it.paired && it.date.dayOfWeek == DAY && !it.date.isBefore(start) && !it.date.isAfter(end) && SubtWorkouts.isSubtWorkout(it.name) }.sortedBy { it.date }) {
            val m = monday(e.date)
            if (e.date in guard || aims.any { !e.date.isBefore(it.taperFrom) && !e.date.isAfter(it.date) }) continue
            if (out.any { monday(it.date) == m } || fast.any { Math.abs(ChronoUnit.WEEKS.between(it, m)) < every }) continue
            out += e; fast += m
        }
        return out
    }
}
