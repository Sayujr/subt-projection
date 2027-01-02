package dev.subt.trainingwidget

import android.content.Context
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.temporal.TemporalAdjusters
import kotlin.math.roundToInt

/** What the Goal page shows, from what is already on the phone. Reads only; the two dates and their lines are the only things kept. */
object GoalData {
    /** A goal date is changed by tap; without one: the first Sunday of the next November, and of the April after it. */
    fun date1(ctx: Context, today: LocalDate = LocalDate.now()): LocalDate = parse(Prefs.marathonDate(ctx))
        ?: firstSunday(if (today.monthValue >= 11) today.year + 1 else today.year, 11)
    fun date2(ctx: Context, today: LocalDate = LocalDate.now()): LocalDate = parse(Prefs.marathonDate2(ctx))
        ?: date1(ctx, today).let { d -> firstSunday(if (d.monthValue >= 4) d.year + 1 else d.year, 4) }
    private fun firstSunday(y: Int, m: Int) = LocalDate.of(y, m, 1).with(TemporalAdjusters.firstInMonth(DayOfWeek.SUNDAY))
    private fun parse(s: String?) = s?.let { runCatching { LocalDate.parse(it.take(10)) }.getOrNull() }

    fun cp(ctx: Context): (String) -> Double? { val a = RunStore.acts(ctx); return { id -> a[id]?.ftp } }
    /** The CP set on each run of the last [days] days, oldest first (intervals.icu's). */
    fun cpHistory(ctx: Context, today: LocalDate, days: Long = 365): List<Pair<LocalDate, Double>> =
        RunStore.acts(ctx).values.filter { it.isRun && it.ftp != null && it.date >= today.minusDays(days).toString() }.sortedBy { it.start.ifEmpty { it.date } }.mapNotNull { a -> parse(a.date)?.let { it to a.ftp!! } }

    /** 5K races and time trials, as 5K times, newest first. */
    fun fiveKs(ctx: Context, today: LocalDate, days: Long = 183): List<Triple<LocalDate, Double, String>> =
        Tests.results(RunStore.acts(ctx).values, RunStore.laps(ctx), today.minusDays(days).toString(), today.toString()).mapNotNull { r ->
            val b = r.best?.takeIf { r.title.startsWith("5K") && it.metres in 4850.0..5250.0 } ?: return@mapNotNull null
            parse(r.date)?.let { Triple(it, b.sec * 5000.0 / b.metres, r.act.id) } }

    class Goal(
        val today: LocalDate, val dates: List<LocalDate>, /** The forecast page's realistic month; null beyond 6 years. */ val likely: LocalDate?,
        val subt: GoalMath.Signal, val cp: GoalMath.Signal?, val fiveK: GoalMath.Signal?,
        val cpLine: List<Pair<LocalDate, Double>>, /** CP change a month over the last 6 months. */ val cpSlope: Double?, val kg: Double?, val goalKg: Double?, val cpAtGoal: Double?,
        val lines: List<GoalMath.Line>,
    ) {
        val signals get() = listOfNotNull(subt, cp, fiveK)
        fun months(i: Int) = GoalMath.months(today, dates[i])
        fun states(i: Int) = signals.map { it.state(months(i)) }
    }

    fun of(ctx: Context, today: LocalDate = LocalDate.now()): Goal? {
        val cur = SubtModel.currentPace(ctx) ?: return null
        SubtModel.calibrate(ctx)
        val need = SubtModel.requiredSubt(3, SubtModel.SUB3)
        val subt = GoalMath.Signal("SubT pace", cur, need, true, SubtWorkouts.trendWithError(Prefs.subt(ctx)?.months.orEmpty())?.first?.let { -it })
        val hist = cpHistory(ctx, today); val half = today.minusDays(183)
        val slope = GoalMath.slope(hist.filter { it.first >= half })
        val p = PowerModel.now(ctx); val share = PowerModel.fmShare(ctx); val re = p?.re; val kg = p?.kg
        val cp = if (p != null && re != null && kg != null) GoalMath.Signal("Critical Power", p.cp, PowerModel.cpFor(SubtModel.SUB3, share, re, kg), false, slope, GoalMath.stalled(hist, today)) else null
        val goalKg = Prefs.goalWeight(ctx)?.takeIf { kg != null && it < kg - 0.5 }
        val b = SubtModel.BASIS; val tests = fiveKs(ctx, today)
        val own = (tests.map { it.first to it.second } + listOfNotNull(b?.date?.let { d -> parse(d)?.let { it to b.seconds } })).distinctBy { it.first }
        val five = b?.let { GoalMath.Signal("5K", it.seconds, Vdot.time(SubtModel.vdot(need), 5000.0), true, GoalMath.slope(own.filter { q -> q.first >= half })?.let { s -> -s }) }
        val dates = listOf(date1(ctx, today), date2(ctx, today))
        return Goal(today, dates, likely(ctx, cur, need, today), subt, cp, five, hist, slope, kg, goalKg, if (goalKg != null && re != null) PowerModel.cpFor(SubtModel.SUB3, share, re, goalKg) else null,
            dates.mapIndexed { i, d -> line(ctx, i, d, cur, need, today) })
    }

    /** The same month as the Sub-3 forecast page's "realistic". */
    private fun likely(ctx: Context, cur: Double, need: Double, today: LocalDate): LocalDate? {
        val w0 = Prefs.weightOverride(ctx) ?: Prefs.snapshot(ctx)?.weight
        val plan = SubtModel.WEIGHT_PLANS[Prefs.weightPlan(ctx).coerceIn(0, SubtModel.WEIGHT_PLANS.lastIndex)]
        val path = SubtModel.pathWithWeight(cur, SubtModel.REAL, 72, w0, plan.kgPerWeek, Prefs.goalWeight(ctx) ?: (w0?.minus(5) ?: 0.0))
        return SubtModel.arrival(path, need)?.let { today.withDayOfMonth(1).plusMonths(it.toLong()) }
    }

    /** The line to goal date [i]: kept from the day it was first drawn (starting 4 weeks before it), drawn again when the date changes. */
    private fun line(ctx: Context, i: Int, to: LocalDate, cur: Double, need: Double, today: LocalDate): GoalMath.Line {
        Prefs.goalLine(ctx, i)?.split("|")?.let { x ->
            val from = parse(x.getOrNull(1)); val start = x.getOrNull(2)?.toDoubleOrNull()
            if (x[0] == to.toString() && from != null && start != null) return GoalMath.Line(from, start, to, need)
        }
        val back = today.minusDays(28)
        val then = Prefs.subtReps(ctx)?.second?.let { SubtWorkouts.current(it, back)?.first }
        val from = if (then != null) back else today; val start = then ?: cur
        Prefs.setGoalLine(ctx, i, "$to|$from|$start")
        return GoalMath.Line(from, start, to, need)
    }

    // ---------------------------------------------------------------- the work

    class Work(val subt: Double, val subtPlan: Double?, val metres: Double, val metresPlan: Double?)
    /** Weekly averages of the last 4 full weeks, and of the next full weeks in the plan (up to 4). */
    fun work(ctx: Context, today: LocalDate): Work {
        val acts = RunStore.acts(ctx).values.filter { it.isRun }; val sub = RunStore.subtMinutes(ctx)
        fun by(f: (RunStore.Act) -> Double) = acts.mapNotNull { a -> parse(a.date)?.let { it to f(a) } }.groupBy({ it.first }, { it.second }).mapValues { it.value.sum() }
        val subt = GoalMath.weekly(by { sub[it.id] ?: 0.0 }, today); val metres = GoalMath.weekly(by { it.metres }, today)
        val from = PlanData.mondayOf(today).plusWeeks(1); val m0 = today.withDayOfMonth(1)
        val known = (0L..2L).map { m0.plusMonths(it) }.map { it to ReportData.month(ctx, it) }.takeWhile { it.second != null }
        val end = known.lastOrNull()?.first?.plusMonths(1)
        val plan = known.flatMap { it.second!!.plan }.filter { it.isRun }
        val weeks = if (end == null) 0 else (1..4).lastOrNull { from.plusWeeks(it.toLong()) <= end } ?: 0
        val next = plan.filter { it.date >= from && it.date < from.plusWeeks(weeks.toLong()) }
        if (weeks == 0 || next.isEmpty()) return Work(subt, null, metres, null)
        val laps = RunStore.recentLaps(ctx, today); val recent = acts.filter { it.date >= today.minusDays(42).toString() && it.sec > 0 }
        val speed = recent.sumOf { it.sec }.takeIf { it > 3600 }?.let { recent.sumOf { a -> a.metres } / it }
        var m = 0.0; var ok = true
        for (r in next) m += r.metres.takeIf { it > 0 } ?: r.steps?.let { t -> runCatching { ExpDist.of(ExpDist.decode(t), laps)?.metres }.getOrNull() } ?: speed?.let { it * r.sec }?.takeIf { it > 0 } ?: 0.0.also { ok = false }
        return Work(subt, next.filter { SubtWorkouts.isSubtWorkout(it.name) }.sumOf { TravelPlan.subtMinutes(it.name) }.toDouble() / weeks, metres, if (ok) m / weeks else null)
    }

    // ---------------------------------------------------------------- one SubT run

    class Run(val id: String, val session: GoalMath.Session, val lines: List<GoalMath.Line>, /** SubT minutes done in that week. */ val week: Int?, /** That week's planned minutes, for this week only. */ val weekPlan: Int?) {
        /** Lines that had started by the day of the run. */
        val live get() = lines.filter { it.from <= session.date }
    }
    fun run(ctx: Context, id: String, today: LocalDate = LocalDate.now()): Run? {
        val reps = Prefs.subtReps(ctx)?.second ?: return null
        val s = GoalMath.session(reps, id, cp(ctx)) ?: return null
        val g = of(ctx, today) ?: return null
        val mon = PlanData.mondayOf(s.date); val sub = RunStore.subtMinutes(ctx)
        val week = RunStore.acts(ctx).values.filter { it.isRun && it.date >= mon.toString() && it.date <= mon.plusDays(6).toString() }
        val done = week.mapNotNull { sub[it.id] }.sum().roundToInt()
        val plan = if (mon != PlanData.mondayOf(today)) null else Prefs.snapshot(ctx)?.week.orEmpty().filter { it.type.contains("Run", true) && SubtWorkouts.isSubtWorkout(it.name) }.sumOf { TravelPlan.subtMinutes(it.name) }.takeIf { it > 0 }
        return Run(id, s, g.lines, done.takeIf { it > 0 }, plan)
    }
}
