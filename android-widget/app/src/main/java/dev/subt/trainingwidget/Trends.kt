package dev.subt.trainingwidget

import java.time.DayOfWeek
import java.time.LocalDate
import java.time.YearMonth
import java.time.temporal.TemporalAdjusters

/**
 * Trends (More › Trends): this week's load against the plan with pace lines to Sunday, steps against 20k, run miles per month, bests.
 * Loads and distances are intervals.icu's own numbers; a pace line only extends a past rate (it never adds load you haven't planned).
 */
object Trends {
    data class Pace(val label: String, val perDay: Double, val endsAt: Double)

    data class Week(
        val monday: LocalDate, val today: LocalDate,
        /** Cumulative load done at the end of each day Mon..today. */
        val cumulative: List<Double>,
        /** intervals.icu's planned week: done + planned load left. */
        val plan: Double?,
        val paces: List<Pace>,
    ) {
        val done: Double get() = cumulative.lastOrNull() ?: 0.0
        val daysLeft: Int get() = (6 - (today.dayOfWeek.value - 1)).coerceAtLeast(0)
    }

    private fun mondayOf(d: LocalDate) = d.with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY))

    /** Week so far plus pace lines: last 3 finished days, this week's finished days, the 4 weeks before this one. */
    /**
     * intervals.icu's figure for today already has today's planned sessions in it, so adding what is still planned counted them twice.
     * Today is what is done so far; the rest of today is in the second value, with the days after it. Both are weighted per sport as intervals.icu does.
     */
    fun split(loads: Map<LocalDate, Double>, week: List<Workout>, today: LocalDate): Pair<Map<LocalDate, Double>, Double> {
        val t = today.toString()
        val done = week.filter { it.date == t && it.status == WorkoutStatus.DONE }.sumOf { LoadFactors.fit(it) }
        val left = week.filter { it.status != WorkoutStatus.DONE && it.date >= t }.sumOf { LoadFactors.fit(it) }
        return (loads + (today to done)) to left
    }

    fun week(loads: Map<LocalDate, Double>, today: LocalDate, plannedLeft: Double?): Week {
        val mon = mondayOf(today)
        var c = 0.0
        val cum = generateSequence(mon) { it.plusDays(1) }.takeWhile { !it.isAfter(today) }.map { c += loads[it] ?: 0.0; c }.toList()
        val done = cum.lastOrNull() ?: 0.0
        val left = (6 - (today.dayOfWeek.value - 1)).coerceAtLeast(0)
        fun avg(from: LocalDate, to: LocalDate): Double? {
            val days = generateSequence(from) { it.plusDays(1) }.takeWhile { !it.isAfter(to) }.toList()
            if (days.isEmpty() || days.none { loads.containsKey(it) }) return null
            return days.sumOf { loads[it] ?: 0.0 } / days.size
        }
        val y = today.minusDays(1)
        val paces = listOfNotNull(
            avg(today.minusDays(3), y)?.let { Pace("Last 3 days", it, done + it * left) },
            if (today.isAfter(mon)) avg(mon, y)?.let { Pace("This week", it, done + it * left) } else null,
            avg(mon.minusDays(28), mon.minusDays(1))?.let { Pace("Last 4 weeks", it, done + it * left) },
        )
        return Week(mon, today, cum, plannedLeft?.let { done + it }, paces)
    }

    /** The first day a pace line passes [target] ("Fri"), or null when it doesn't by Sunday. */
    fun crossDay(w: Week, p: Pace, target: Double): LocalDate? {
        if (w.done >= target) return w.today
        if (p.perDay <= 0) return null
        for (k in 1..w.daysLeft) if (w.done + p.perDay * k >= target) return w.today.plusDays(k.toLong())
        return null
    }

    /** One line for the top of the page: the fastest pace line that reaches the plan, or how far the best one falls short. */
    fun verdict(w: Week): Pair<String, Boolean>? {
        val plan = w.plan ?: return null
        if (w.done >= plan) return "Plan reached: ${w.done.toInt()} of ${plan.toInt()} ✓" to true
        if (w.daysLeft == 0) return "${(plan - w.done).toInt()} short of the plan this week" to false
        val reach = w.paces.mapNotNull { p -> crossDay(w, p, plan)?.let { p to it } }.minByOrNull { it.second }
        if (reach != null) return "On pace: at your ${reach.first.label.lowercase()} rate you reach ${plan.toInt()} on ${day(reach.second)}" to true
        val best = w.paces.maxByOrNull { it.endsAt } ?: return null
        return "At your ${best.label.lowercase()} rate the week ends at ${best.endsAt.toInt()}, ${(plan - best.endsAt).toInt()} under the plan" to false
    }

    fun day(d: LocalDate) = d.dayOfWeek.name.take(3).lowercase().replaceFirstChar { it.uppercase() }

    data class Month(val ym: YearMonth, val meters: Double, val partial: Boolean)

    fun months(runs: Map<LocalDate, Double>, today: LocalDate, n: Int = 8): List<Month> = (n - 1 downTo 0).map { k ->
        val ym = YearMonth.from(today).minusMonths(k.toLong())
        Month(ym, runs.filterKeys { YearMonth.from(it) == ym }.values.sum(), k == 0)
    }

    /** This month at its pace so far (distance per elapsed day × days in the month). Null early in the month (first 5 days). */
    fun monthPace(m: Month, today: LocalDate): Double? {
        if (!m.partial || today.dayOfMonth < 5) return null
        return m.meters / today.dayOfMonth * m.ym.lengthOfMonth()
    }

    /** Mon–Sun weekly loads, oldest first, for whole weeks before this one. */
    fun weekTotals(loads: Map<LocalDate, Double>, today: LocalDate): List<Pair<LocalDate, Double>> {
        val first = loads.keys.minOrNull() ?: return emptyList()
        var mon = mondayOf(first).let { if (it.isBefore(first)) it.plusWeeks(1) else it }
        val out = ArrayList<Pair<LocalDate, Double>>()
        val thisMon = mondayOf(today)
        while (mon.isBefore(thisMon)) {
            out += mon to (0L..6L).sumOf { loads[mon.plusDays(it)] ?: 0.0 }
            mon = mon.plusWeeks(1)
        }
        return out
    }

    /** "best since Sep" lines: the latest finished week's load and the latest finished month's distance against the ones before. */
    fun bests(weeks: List<Pair<LocalDate, Double>>, months: List<Month>): List<String> {
        val out = ArrayList<String>()
        weeks.lastOrNull()?.let { (mon, v) ->
            val before = weeks.dropLast(1)
            val better = before.lastOrNull { it.second >= v }
            if (before.isNotEmpty() && v > 0) out += if (better == null) "★ Last week's load ${v.toInt()}: best in ${before.size + 1} weeks"
            else if (weeks.size - 1 - before.indexOf(better) >= 4) "★ Last week's load ${v.toInt()}: best since the week of ${better.first.dayOfMonth} ${better.first.month.name.take(3).lowercase().replaceFirstChar { it.uppercase() }}"
            else "Last week's load ${v.toInt()} (best ${before.maxOf { it.second }.toInt()} in ${before.size + 1} weeks)"
        }
        val full = months.filter { !it.partial }
        full.lastOrNull()?.let { m ->
            if (m.meters > 0 && full.size > 1 && m.meters >= full.dropLast(1).maxOf { it.meters })
                out += "★ ${m.ym.month.name.take(3).lowercase().replaceFirstChar { it.uppercase() }}: ${miKm(m.meters)}, your best month of the last ${full.size}"
        }
        return out
    }

    fun miKm(m: Double) = "${Fmt.mi(m / 1609.344)} mi (${Fmt.km(m / 1000)} km)"

    /** Mon–Sun steps average so far and what each day left needs for [target] (null when met or no days left). */
    fun stepsWeek(steps: Map<LocalDate, Int>, today: LocalDate, target: Int): Triple<Int, Int, Int?> {
        val mon = mondayOf(today)
        val days = generateSequence(mon) { it.plusDays(1) }.takeWhile { !it.isAfter(today) }.toList()
        val have = days.mapNotNull { steps[it] }
        val avg = if (have.isEmpty()) 0 else have.sum() / have.size
        val left = 7 - days.size
        val need = if (left <= 0) null else ((target * 7 - have.sum()) / left).takeIf { it > 0 && avg < target }
        return Triple(avg, left, need)
    }

    /** Rolling 7-day step averages for the last [n] days (needs a full 7 days behind each point). */
    fun stepsRolling(steps: Map<LocalDate, Int>, today: LocalDate, n: Int = 56): List<Pair<LocalDate, Int>> = (n - 1 downTo 0).mapNotNull { k ->
        val d = today.minusDays(k.toLong() + 1)
        val w = (0L..6L).mapNotNull { steps[d.minusDays(it)] }
        if (w.size < 7) null else d to w.sum() / 7
    }
}
