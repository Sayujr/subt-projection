package dev.subt.trainingwidget

import java.time.DayOfWeek
import java.time.LocalDate
import java.time.temporal.ChronoUnit
import java.time.temporal.TemporalAdjusters
import java.util.Locale
import kotlin.math.roundToInt

/**
 * Week-screen Time and Distance charts: per day (or per week for long ranges) the done time or distance split into
 * the load chart's four bands (easy, steady, SubT, other; see [Zones.EASY] ...), plus the planned amount. Pure; no Android.
 *
 * Time: runs only. A run with band data contributes its seconds in each band, and whatever moving time is left over
 * goes to Other; a run without band data is Other. Gym, bike and the rest are left out.
 * Distance: runs only. Same split by metres in each band; the rest of a run's distance, and runs without band data, is Other.
 * Planned distance is only what intervals.icu gives for the event: a bucket with a planned run that has none has no plan.
 */
object WeekMetrics {
    enum class Metric { TIME, DIST }

    class Agg(
        /** First day of each bar: every day for ranges up to 35 days, otherwise each Monday. */
        val starts: List<LocalDate>,
        val daily: Boolean,
        /** Done per bar and band (seconds or metres), indexed like [Zones.EASY] .. [Zones.OTHER]. */
        val parts: List<DoubleArray>,
        /** Planned but not done, before today / today or later. */
        val missed: DoubleArray,
        val todo: DoubleArray,
        /** Planned amount per bar (what you did the plan for plus what you skipped plus what is still to do). */
        val planned: DoubleArray,
        /** False when a planned run of the bar has no planned distance (distance only): no plan is shown for that bar. */
        val planKnown: BooleanArray,
        /** True when at least one done activity had band data (else the bars are plain, not split). */
        val anyZoned: Boolean,
        val done: Double,
        /** Planned amount and the amount done in the same bars, for days before today: the "Planned ... (x%)" header. */
        val planPast: Double,
        val donePast: Double,
    ) {
        fun doneAt(i: Int): Double = parts[i].sum()
    }

    private fun isRun(w: Workout) = w.type.contains("Run", ignoreCase = true)

    /** Done amount of [w] split into the four bands; [run] is its band data, when it has any. */
    internal fun doneParts(metric: Metric, w: Workout, run: Zones.Run?): DoubleArray {
        val out = DoubleArray(4)
        val total = when {
            !isRun(w) -> 0.0
            metric == Metric.TIME -> w.seconds.toDouble()
            else -> w.distanceM
        }
        val cat = when {
            run == null -> null
            metric == Metric.TIME -> run.catSec
            else -> run.catM
        }
        var sum = 0.0
        if (cat != null) for (k in 0 until 4) {
            val v = cat.getOrElse(k) { 0.0 }.coerceAtLeast(0.0)
            out[k] += v; sum += v
        }
        out[Zones.OTHER] += (total - sum).coerceAtLeast(0.0)
        return out
    }

    /**
     * SubT seconds and share of running time the week ends with when the rest of the plan is run: what is done ([subt] of [total]) and the
     * runs still planned from [today] on. null when no SubT is left in the plan.
     */
    fun subtBySunday(week: List<Workout>, subt: Double, total: Double, today: LocalDate): Pair<Double, Double>? {
        val left = week.filter { isRun(it) && it.status != WorkoutStatus.DONE && it.date >= today.toString() }
        val add = left.filter { SubtWorkouts.isSubtWorkout(it.name) }.sumOf { TravelPlan.subtMinutes(it.name) } * 60.0
        val all = total + left.sumOf { it.seconds }
        return if (add <= 0 || all <= 0) null else (subt + add) to (subt + add) / all * 100
    }

    /** Planned amount of [w], or null when unknown (distance of a run whose event has no distance). */
    internal fun plannedOf(metric: Metric, w: Workout, est: (Workout) -> Double? = { null }): Double? = when (metric) {
        Metric.TIME -> if (!isRun(w)) 0.0 else (if (w.status == WorkoutStatus.DONE) w.plannedSeconds else w.seconds).toDouble()
        Metric.DIST -> when {
            !isRun(w) -> 0.0
            w.status == WorkoutStatus.DONE -> if (w.eventId == null) 0.0 else w.plannedDistanceM?.takeIf { it > 0 }
            // intervals.icu's own distance, else the estimate from the steps' targets
            else -> (w.plannedDistanceM ?: w.distanceM).takeIf { it > 0 } ?: est(w)
        }
    }

    fun aggregate(metric: Metric, items: List<Workout>, runs: List<Zones.Run>, start: LocalDate, end: LocalDate, today: LocalDate, est: (Workout) -> Double? = { null }): Agg {
        val nDays = (ChronoUnit.DAYS.between(start, end) + 1).toInt().coerceAtLeast(1)
        val daily = nDays <= 35
        val starts: List<LocalDate> = if (daily) {
            (0 until nDays).map { start.plusDays(it.toLong()) }
        } else {
            val first = start.with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY))
            generateSequence(first) { it.plusWeeks(1) }.takeWhile { !it.isAfter(end) }.toList()
        }
        val n = starts.size
        val first = starts[0]
        fun idx(date: String): Int {
            val d = runCatching { LocalDate.parse(date) }.getOrNull() ?: return -1
            val days = ChronoUnit.DAYS.between(first, d)
            if (days < 0) return -1
            val i = if (daily) days else days / 7
            return if (i < n) i.toInt() else -1
        }
        val byId = runs.associateBy { it.id }
        val parts = List(n) { DoubleArray(4) }
        val missed = DoubleArray(n); val todo = DoubleArray(n); val planned = DoubleArray(n)
        val known = BooleanArray(n) { true }
        var anyZoned = false
        val t = today.toString()

        class Row(val i: Int, val past: Boolean, val done: Double, val plan: Double?)
        val rows = mutableListOf<Row>()
        for (w in items) {
            val i = idx(w.date)
            if (i < 0) continue
            val plan = plannedOf(metric, w, est)
            if (plan == null) known[i] = false
            if (w.status == WorkoutStatus.DONE) {
                val run = w.activityId?.let { byId[it] }
                if (run != null) anyZoned = true
                val p = doneParts(metric, w, run)
                for (k in 0 until 4) parts[i][k] += p[k]
                if (plan != null) planned[i] += plan
                rows += Row(i, w.date < t, p.sum(), plan)
            } else if (plan != null && plan > 0) {
                if (w.date < t) missed[i] += plan else todo[i] += plan
                planned[i] += plan
                rows += Row(i, w.date < t, 0.0, plan)
            }
        }
        var planPast = 0.0; var donePast = 0.0
        for (r in rows) if (r.past && known[r.i]) { planPast += r.plan ?: 0.0; donePast += r.done }
        return Agg(starts, daily, parts, missed, todo, planned, known, anyZoned, parts.sumOf { it.sum() }, planPast, donePast)
    }

    /** Everything done in [items] (e.g. last week), counted like [aggregate]'s done. */
    fun doneTotal(metric: Metric, items: List<Workout>, runs: List<Zones.Run>): Double {
        val byId = runs.associateBy { it.id }
        return items.filter { it.status == WorkoutStatus.DONE }.sumOf { w -> doneParts(metric, w, w.activityId?.let { byId[it] }).sum() }
    }

    /** "1h58"; "45m" under an hour; "0m" for nothing. */
    fun timeText(sec: Double): String {
        return Fmt.dur((sec / 60.0).roundToInt())
    }

    /** Kilometres to one decimal ("52.3"). */
    fun kmText(m: Double, loc: Locale = Locale.getDefault()): String = String.format(loc, "%.1f", m / 1000.0)

    /** Miles to one decimal ("32.5"). */
    fun miText(m: Double, loc: Locale = Locale.getDefault()): String = String.format(loc, "%.1f", m / Fmt.M_PER_MI)

    /** Chart labels (tight): time, or distance in miles without the unit. */
    fun label(metric: Metric, v: Double): String = if (metric == Metric.TIME) timeText(v) else miText(v)

    /** Header text value: time as is, distance "32.5 mi (52.3 km)". */
    fun headerText(metric: Metric, v: Double): String = if (metric == Metric.TIME) timeText(v) else miText(v) + " mi (" + kmText(v) + " km)"
}
