package dev.subt.trainingwidget

import dev.subt.trainingwidget.Report.Kind
import dev.subt.trainingwidget.Report.M
import dev.subt.trainingwidget.Report.Span
import java.time.LocalDate
import kotlin.math.max

/**
 * What a report holds its period against, chosen once at the top: the plan (or the goal, for steps and sleep), the best, or the period
 * before. Pure. Planned load and the planned runs are intervals.icu's. Planned distance is the event's own, else the app's estimate
 * ([ExpDist]); planned Fitness plays the planned loads forward from the evening before, with intervals.icu's own formula.
 */
internal class ReportCompare(private val b: Report.Book, private val s: Span, private val plan: List<Report.Plan>?, private val laps: (LocalDate, LocalDate) -> List<ExpDist.Lap> = { _, _ -> emptyList() }) {
    enum class Mode { PLAN, BEST, BEFORE }
    companion object {
        const val STEPS_GOAL = 10_000.0; const val SLEEP_GOAL = 420.0
        /** A run counts as full from this share of its planned load (reports only). */
        const val FULL = 0.9
    }

    /** The last day the plan is held against: yesterday while the period runs, today too once you have run. */
    private val last: LocalDate = if (!b.open(s)) s.to else if ((b.days[b.today]?.runs ?: 0) > 0) b.today else b.today.minusDays(1)
    private val due = plan?.filter { it.date in s.from..last }
    private val runs = due?.filter { it.isRun }.orEmpty()
    private val known = HashMap<Pair<M, Mode>, Double?>()

    /** Periods of the same length, newest last, as far back as the phone knows (12 months, 8 quarters, 4 halves, 3 years). */
    val peers: List<Span> = if (s.kind == Kind.MONTH) b.year(s) else (when (s.kind) { Kind.QUARTER -> 7; Kind.HALF -> 3; else -> 2 } downTo 0).map { s.move(-it) }.filter { it.from >= b.first }
    val before: Report.Against = Report.against(b, s)

    fun value(m: M, mode: Mode): Double? = known.getOrPut(m to mode) { when (mode) {
        Mode.PLAN -> planned(m)
        Mode.BEST -> if (m == M.RHR) null else peers.mapNotNull { b.value(m, it) }.maxOrNull()?.takeIf { it > 0 }
        Mode.BEFORE -> b.value(m, before.from, before.to)
    } }

    private fun planned(m: M): Double? {
        if (m == M.STEPS) return STEPS_GOAL; if (m == M.SLEEP) return SLEEP_GOAL
        if (due == null || due.isEmpty()) return null
        return when (m) {
            M.LOAD -> due.sumOf { it.load }.toDouble(); M.RUNS -> runs.size.toDouble()
            M.GYM -> due.filter { it.type == "WeightTraining" }.map { it.date }.distinct().size.toDouble()
            M.SUBT -> runs.filter { SubtWorkouts.isSubtWorkout(it.name) }.sumOf { TravelPlan.subtMinutes(it.name) }.toDouble()
            M.LONG -> if (timed()) runs.count { it.sec >= Report.LONG_SEC }.toDouble() else null
            M.TIME -> if (timed()) runs.sumOf { it.sec } / 60.0 else null
            M.DIST -> metres()?.let { it / Fmt.M_PER_MI }
            M.CTL -> fitness()
            else -> null
        }
    }
    private fun timed() = runs.isNotEmpty() && runs.count { it.sec > 0 } * 10 >= runs.size * 9

    private fun metres(): Double? {
        if (!timed()) return null
        val own = b.list(s.from, last).filter { it.sec > 0 }; val speed = own.sumOf { it.sec }.takeIf { it > 3600 }?.let { own.sumOf { d -> d.metres } / it }
        var sum = 0.0; val by = HashMap<LocalDate, List<ExpDist.Lap>>(); val seen = HashMap<String, Double?>()
        for (r in runs) {
            val m0 = r.date.withDayOfMonth(1)
            sum += r.metres.takeIf { it > 0 }
                ?: r.steps?.let { t -> seen.getOrPut("$m0$t") { ExpDist.of(ExpDist.decode(t), by.getOrPut(m0) { laps(m0.minusDays(ExpDist.DAYS), m0.plusMonths(1).minusDays(1)) })?.metres } }
                ?: speed?.let { it * r.sec } ?: return null
        }
        return sum.takeIf { it > 0 }
    }

    private fun fitness(): Double? {
        var c = b.days[s.from.minusDays(1)]?.ctl ?: return null
        val load = due!!.groupBy { it.date }.mapValues { (_, l) -> l.sumOf { LoadFactors.fit(it.type, it.load.toDouble()) } }
        var d = s.from; while (!d.isAfter(last)) { c += ((load[d] ?: 0.0) - c) * LoadModel.K_FITNESS; d = d.plusDays(1) }
        return c
    }

    // ---------------------------------------------------------------- the wheel
    enum class Cell { NONE, FULL, SHORT, MISSED }
    /** One slice a day. [aim]: the run load it is held against. [steps], [sleep]: full ring. [mostLoad]: the tallest bar. */
    class Wheel(val cells: List<Cell>, val aim: List<Double?>, val steps: Double, val sleep: Double, val mostLoad: Double, val stepDays: Int, val sleepDays: Int, val run: Double?) {
        fun count(c: Cell) = cells.count { it == c }
    }
    fun wheel(mode: Mode): Wheel {
        val l = b.list(s.from, s.to); val by = if (mode == Mode.PLAN) runs.groupBy { it.date }.mapValues { (_, x) -> x.sumOf { it.load }.toDouble() } else emptyMap()
        fun avg(x: List<Double>) = x.takeIf { it.isNotEmpty() }?.average()
        val old = if (mode == Mode.BEFORE) b.list(before.from, before.to) else emptyList()
        val run = when (mode) { Mode.PLAN -> null; Mode.BEST -> l.maxOfOrNull { it.runLoad.toDouble() }?.takeIf { it > 0 }; Mode.BEFORE -> avg(old.filter { it.runLoad > 0 }.map { it.runLoad.toDouble() }) }
        val steps = when (mode) { Mode.PLAN -> STEPS_GOAL; Mode.BEST -> l.maxOfOrNull { it.steps?.toDouble() ?: 0.0 }; Mode.BEFORE -> value(M.STEPS, mode) }?.takeIf { it > 0 } ?: STEPS_GOAL
        val sleep = when (mode) { Mode.PLAN -> SLEEP_GOAL; Mode.BEST -> l.maxOfOrNull { it.sleep?.toDouble() ?: 0.0 }; Mode.BEFORE -> value(M.SLEEP, mode) }?.takeIf { it > 0 } ?: SLEEP_GOAL
        val aim = l.map { if (mode == Mode.PLAN) by[it.date] else run }
        val cells = l.mapIndexed { i, d -> val a = aim[i]
            if (d.runs > 0) (if (a == null || a <= 0 || d.runLoad >= FULL * a) Cell.FULL else Cell.SHORT) else if (mode == Mode.PLAN && a != null) Cell.MISSED else Cell.NONE }
        return Wheel(cells, aim, steps, sleep, max(1.0, max(l.maxOfOrNull { it.runLoad.toDouble() } ?: 0.0, by.values.maxOrNull() ?: 0.0)), l.count { (it.steps ?: 0) >= steps }, l.count { (it.sleep ?: 0) >= sleep - 0.5 }, run)
    }
}
