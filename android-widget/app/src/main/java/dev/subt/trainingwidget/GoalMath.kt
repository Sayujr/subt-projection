package dev.subt.trainingwidget

import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.time.temporal.ChronoUnit
import java.util.Locale
import kotlin.math.abs
import kotlin.math.roundToInt

/** The sums behind the Goal page, the "Towards sub-3" card and their notices. Pure. */
object GoalMath {
    private const val MONTH = 30.44
    fun months(from: LocalDate, to: LocalDate): Double = ChronoUnit.DAYS.between(from, to) / MONTH
    fun after(today: LocalDate, months: Double): LocalDate = today.plusDays((months * MONTH).roundToInt().toLong())
    private val MY = DateTimeFormatter.ofPattern("MMM yyyy", Locale.ENGLISH)
    /** "Nov 2030". */
    fun my(d: LocalDate): String = d.format(MY)

    enum class State(val word: String) { THERE("✓ there"), ON("✓ on pace"), BEHIND("! behind"), STALLED("✕ stalled"), UNKNOWN("too few results") }

    /** One thing that has to improve. [rate] is improvement a month (above 0 = getting better), null when it can't be told yet. */
    class Signal(val name: String, val now: Double, val need: Double, private val lowerIsBetter: Boolean, val rate: Double?, val stalledSince: LocalDate? = null) {
        val gap: Double get() = if (lowerIsBetter) now - need else need - now
        /** Improvement a month needed to get there in [months]. */
        fun needed(months: Double): Double = if (gap <= 0) 0.0 else gap / months.coerceAtLeast(0.25)
        fun state(months: Double): State = when {
            gap <= 0 -> State.THERE
            stalledSince != null -> State.STALLED
            rate == null -> State.UNKNOWN
            rate >= needed(months) -> State.ON
            else -> State.BEHIND
        }
        /** Months until it is there at its own rate; null when it isn't moving that way, or only in 10 years. */
        fun arrives(): Double? = when { gap <= 0 -> 0.0; stalledSince != null || rate == null || rate <= 0 -> null; else -> (gap / rate).takeIf { it <= 120 } }
    }

    /** Change a month through [pts] (a straight line); null with fewer than 2 results or under 4 weeks between them. */
    fun slope(pts: List<Pair<LocalDate, Double>>): Double? {
        if (pts.size < 2 || ChronoUnit.DAYS.between(pts.minOf { it.first }, pts.maxOf { it.first }) < 28) return null
        val x = pts.map { it.first.toEpochDay() / MONTH }; val y = pts.map { it.second }; val mx = x.average(); val my = y.average()
        val den = x.sumOf { (it - mx) * (it - mx) }
        return if (den <= 0) null else x.indices.sumOf { (x[it] - mx) * (y[it] - my) } / den
    }

    /** The day CP last reached a new high, when that is 8 weeks ago or more; null while it still moves. */
    fun stalled(cp: List<Pair<LocalDate, Double>>, today: LocalDate): LocalDate? {
        val top = cp.maxOfOrNull { it.second } ?: return null
        val first = cp.filter { it.second >= top - 0.5 }.minOf { it.first }
        return first.takeIf { ChronoUnit.DAYS.between(it, today) >= 56 }
    }

    /** The straight line from where you started to what the goal date needs. Paces in min/km. */
    class Line(val from: LocalDate, val start: Double, val to: LocalDate, val need: Double) {
        fun at(d: LocalDate): Double {
            if (start <= need) return need
            val f = ChronoUnit.DAYS.between(from, d).toDouble() / ChronoUnit.DAYS.between(from, to).coerceAtLeast(1)
            return start + (need - start) * f.coerceIn(0.0, 1.0)
        }
    }

    /** One SubT run against the same rep length in the 4 weeks before. Paces in min/km, [share] = watts ÷ that day's CP. */
    class Side(val pace: Double, val share: Double?, val hr: Double?)
    class Session(val date: LocalDate, val minutes: Int, val run: Side, val before: Side?, /** This length's usual gap to your average SubT. */ val offset: Double) {
        /** Seconds per km ahead (+) or behind (−) [line]. */
        fun ahead(line: Line): Double = (line.at(date) + offset - run.pace) * 60
    }

    private fun side(l: List<SubtRep>, cp: (String) -> Double?): Side {
        fun avg(v: List<Pair<Double, Int>>) = if (v.isEmpty()) null else v.sumOf { it.first * it.second } / v.sumOf { it.second }
        return Side(SubtWorkouts.avgPace(l), avg(l.mapNotNull { r -> val c = cp(r.activityId); val w = r.watts; if (c != null && w != null) w / c to r.seconds else null }), avg(l.filter { it.avgHr > 0 }.map { it.avgHr to it.seconds }))
    }

    /** The run [id] from all your SubT [reps]; null when it has none. Its most-run rep length is the one compared. [cp]: each run's own CP. */
    fun session(reps: List<SubtRep>, id: String, cp: (String) -> Double?): Session? {
        val mine = reps.filter { it.activityId == id }.groupBy { SubtWorkouts.kind(it.seconds) }.maxByOrNull { g -> g.value.sumOf { it.seconds } } ?: return null
        val d = runCatching { LocalDate.parse(mine.value.first().date.take(10)) }.getOrNull() ?: return null
        val old = reps.filter { it.activityId != id && it.date >= d.minusDays(28).toString() && it.date < d.toString() && SubtWorkouts.kind(it.seconds) == mine.key }
        val len = mine.value.map { it.seconds }.sorted().let { it[it.size / 2] }
        val off = SubtWorkouts.kindOffsets(reps.filter { it.date.take(7) >= SubtWorkouts.SWITCH_MONTH })[mine.key] ?: 0.0
        return Session(d, (len / 60.0).roundToInt(), side(mine.value, cp), old.takeIf { it.size >= 2 }?.let { side(it, cp) }, off)
    }

    /** "2 s/mi ahead of the Nov 2030 line"; within half a second a mile counts as on it. */
    fun aheadText(secPerKm: Double, to: LocalDate): String {
        val s = (secPerKm * Fmt.KM_PER_MI).roundToInt()
        return if (s == 0) "On the ${my(to)} line" else "${abs(s)} s/mi ${if (s > 0) "ahead of" else "behind"} the ${my(to)} line"
    }
    fun isAhead(secPerKm: Double): Boolean = (secPerKm * Fmt.KM_PER_MI).roundToInt() >= 0

    /** One sentence on the run against the 4 weeks before. */
    fun verdict(s: Session): String? {
        val b = s.before ?: return null
        val dp = (b.pace - s.run.pace) * 60 * Fmt.KM_PER_MI
        val dh = if (s.run.hr != null && b.hr != null) (s.run.hr - b.hr).roundToInt() else null
        val dw = if (s.run.share != null && b.share != null) ((s.run.share - b.share) * 100).roundToInt() else null
        return when {
            dp >= 1.5 && dw != null && dw > 1 -> "Faster, at a higher share of CP."
            dp >= 1.5 && dh != null && dh > 1 -> "Faster, with heart rate up $dh."
            dp >= 1.5 && dh != null && dw != null -> "Faster at the same effort, heart rate no higher: real progress."
            dp >= 1.5 -> "Faster than the 4 weeks before."
            dp > -1.5 && dh != null && dh < -1 -> "Same pace, heart rate ${-dh} lower: getting easier."
            dp > -1.5 && dh != null && dh > 1 -> "Same pace, heart rate $dh higher."
            dp > -1.5 -> "About the same as the 4 weeks before."
            dw != null && dw < -1 -> "Slower, at a lower share of CP."
            else -> "Slower than the 4 weeks before. Heat, hills, a treadmill or tired legs can do that in one run."
        }
    }

    /** Average a week over the last 4 full weeks (Monday to Sunday) before [today]. */
    fun weekly(days: Map<LocalDate, Double>, today: LocalDate): Double {
        val m = PlanData.mondayOf(today)
        return days.filterKeys { it < m && it >= m.minusWeeks(4) }.values.sum() / 4
    }

    /** "1 of 3 on pace". */
    fun score(l: List<State>): String = "${l.count { it == State.ON || it == State.THERE }} of ${l.size} on pace"
}
