package dev.subt.trainingwidget

import android.content.Context
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.temporal.TemporalAdjusters
import kotlin.math.exp

/**
 * Will this week pass the load-balance streak, and if not, the smallest change that saves it.
 * Plays the rest of the week forward with the planned loads (CTL τ 42, ATL τ 7) and judges the result with the
 * same week rules as [Streaks]: average Form in Grey (−10..+5), average Fatigue ≥ fatigueMin × Fitness,
 * exit Fitness ≥ floor, exit Form in Grey, or the week run on plan (load within tolerance).
 */
object WeekOutlook {
    enum class State { ON_TRACK, AT_RISK, LOST }

    /** One remaining day: its date, planned load still to do, and whether it holds the long run or a race (no add-ons there). */
    data class Left(val date: LocalDate, val plannedLoad: Double, val noAdd: Boolean, val plannedEventLoads: List<Double> = emptyList())

    data class Fix(val text: String, val addDate: LocalDate? = null, val addMinutes: Int = 0)
    data class Result(val state: State, val why: String?, val fix: Fix?, val projForm: Double?)

    data class Rules(val floor: Double, val fatMin: Double, val tolPct: Int)

    private val KC = 1 - exp(-1.0 / 42)
    private val KA = 1 - exp(-1.0 / 7)

    /**
     * [done]: this week's days with data so far (Monday on), [startCtl]/[startAtl]: values at the end of the last day in
     * [done] (or the Sunday before when empty), [left]: the remaining days in order, [weekPlanned]/[weekDone]: loads for
     * the plan-adherence pass, [easyLoadPerMin]: load of one easy minute.
     */
    fun judge(done: List<Day>, startCtl: Double, startAtl: Double, left: List<Left>, weekPlanned: Int, weekDone: Int,
              rules: Rules, easyLoadPerMin: Double): Result? {
        if (left.isEmpty()) return null
        fun play(extra: Map<LocalDate, Double>, scale: Map<LocalDate, Double> = emptyMap()): Triple<List<Pair<Double, Double>>, Int, Pair<Double, Double>> {
            var c = startCtl; var a = startAtl
            val out = done.map { it.ctl to it.atl }.toMutableList()
            var load = weekDone
            for (l in left) {
                val ld = l.plannedLoad * (scale[l.date] ?: 1.0) + (extra[l.date] ?: 0.0)
                c += (ld - c) * KC; a += (ld - a) * KA
                out += c to a
                load += ld.toInt()
            }
            return Triple(out, load, c to a)
        }
        fun verdict(days: List<Pair<Double, Double>>, load: Int, exit: Pair<Double, Double>): String? {
            val forms = days.map { it.first - it.second }
            val avgForm = forms.average()
            val ratio = days.map { it.second }.average() / days.map { it.first }.average().coerceAtLeast(1e-6)
            val exitForm = exit.first - exit.second
            if (exit.first < rules.floor) return "Fitness would end at ${exit.first.toInt()}, below ${rules.floor.toInt()}"
            val onPlan = weekPlanned >= 50 && Charts.planMark(load, weekPlanned, rules.tolPct) == 0 && avgForm >= -30
            if (onPlan) return null
            if (exitForm !in -10.0..5.0) return "Form would end at ${exitForm.toInt()}" + if (exitForm > 5) ": too fresh" else ": too tired"
            if (days.size >= 3 && avgForm !in -10.0..5.0) return "Form would average ${avgForm.toInt()}" + if (avgForm > 5) ": too fresh" else ": too tired"
            if (days.size >= 3 && ratio < rules.fatMin) return "Fatigue would average ${(ratio * 100).toInt()}% of Fitness: too little load"
            return null
        }
        val base = play(emptyMap())
        val why = verdict(base.first, base.second, base.third)
        val projForm = base.third.first - base.third.second
        if (why == null) return Result(State.ON_TRACK, null, Fix("Do the rest of the week as planned"), projForm)

        val tooTired = why.contains("too tired")
        if (!tooTired) {
            // Add easy minutes: smallest amount that passes, earliest day on ties; never on the long-run or race day
            val mins = listOf(20, 30, 40, 50, 60, 75, 90)
            for (m in mins) for (l in left.filter { !it.noAdd }) {
                val r = play(mapOf(l.date to m * easyLoadPerMin))
                if (verdict(r.first, r.second, r.third) == null) {
                    val f = r.third.first - r.third.second
                    return Result(State.AT_RISK, why, Fix("Add $m min easy ${dayName(l.date)} → Form ${f.toInt()} ✓", l.date, m), projForm)
                }
            }
        } else {
            // Ease off: make one remaining day easy (60 % of its load), then rest it (0), earliest that passes
            for (s in listOf(0.6, 0.0)) for (l in left.filter { it.plannedLoad > 0 && !it.noAdd }) {
                val r = play(emptyMap(), mapOf(l.date to s))
                if (verdict(r.first, r.second, r.third) == null) {
                    val f = r.third.first - r.third.second
                    val what = if (s == 0.0) "Rest ${dayName(l.date)}" else "Keep ${dayName(l.date)} easy"
                    return Result(State.AT_RISK, why, Fix("$what → Form ${f.toInt()} ✓"), projForm)
                }
            }
        }
        return Result(State.LOST, why, null, projForm)
    }

    private fun dayName(d: LocalDate) = if (d == LocalDate.now()) "today" else d.dayOfWeek.getDisplayName(java.time.format.TextStyle.FULL, java.util.Locale.getDefault())

    /** Builds the inputs from the snapshot and judges this week. Null when there's nothing to judge (taper weeks, no data). */
    fun compute(ctx: Context, st: Streaks.Summary): Result? {
        val s = Prefs.snapshot(ctx) ?: return null
        val tw = st.thisWeek ?: return null
        if (tw.kind.contains("taper")) return null
        val floor = tw.floor ?: return null
        val today = LocalDate.now()
        val mon = today.with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY))
        val sun = mon.plusDays(6)
        val byDate = s.days.associateBy { it.date }
        val evening = java.time.LocalTime.now().hour >= 20
        // Today is still open when something is planned and not done, unless it's late evening
        val todayOpen = !evening && s.week.any { it.date == today.toString() && it.status == WorkoutStatus.PLANNED }
        val lastDone = if (todayOpen) today.minusDays(1) else today
        val done = generateSequence(mon) { it.plusDays(1) }.takeWhile { !it.isAfter(lastDone) }.mapNotNull { byDate[it.toString()] }.toList()
        val start = byDate[lastDone.toString()] ?: s.days.filter { it.date <= lastDone.toString() }.maxByOrNull { it.date } ?: return null
        val left = generateSequence(lastDone.plusDays(1)) { it.plusDays(1) }.takeWhile { !it.isAfter(sun) }.map { d ->
            val items = s.week.filter { it.date == d.toString() && it.status != WorkoutStatus.DONE }
            val long = items.any { it.type.contains("Run", true) && it.seconds >= 75 * 60 }
            val race = items.any { it.status == WorkoutStatus.RACE }
            Left(d, items.sumOf { it.load }.toDouble(), long || race)
        }.toList()
        val weekDone = s.week.filter { it.status == WorkoutStatus.DONE }.sumOf { it.load }
        val weekPlanned = s.week.sumOf { if (it.status == WorkoutStatus.DONE) maxOf(it.plannedLoad, it.load) else it.load }
        // Easy-minute load from this week's done easy runs, else a typical 0.75 per minute
        val easy = s.week.filter { it.status == WorkoutStatus.DONE && it.type.contains("Run", true) && it.name.contains("easy", true) && it.seconds > 0 }
        val perMin = easy.takeIf { it.isNotEmpty() }?.let { e -> e.sumOf { it.load }.toDouble() / (e.sumOf { it.seconds } / 60.0) } ?: 0.75
        return judge(done, start.ctl, start.atl, left, weekPlanned, weekDone,
            Rules(floor, Prefs.fatigueMin(ctx) / 100.0, Prefs.planTolerance(ctx)), perMin)
    }
}
