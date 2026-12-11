package dev.subt.trainingwidget

import java.time.LocalDate
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * Plain-text judgements of a workout's work reps for the coach draft and recap: did power hold across the
 * reps, how today's reps compare with earlier similar SubT reps, and how close HR stayed to 165.
 * Pure logic (no Android), tested in BatchRulesTest.
 */
object RepJudge {
    enum class Verdict { FADED, HELD, BUILT }
    data class Held(val verdict: Verdict, val text: String)

    /** A last rep this far under (over) the first half's best counts as faded (built). */
    const val TOLERANCE = 0.03

    private fun w(v: Double) = "${v.roundToInt()} W"
    private fun signed(v: Int) = if (v > 0) "+$v" else if (v < 0) "−${-v}" else "0"
    private fun spct(v: Double): String { val r = (v * 100).roundToInt(); return (if (r > 0) "+$r" else if (r < 0) "−${-r}" else "0") + "%" }

    /** "rep 2", "rep 2 and 4", "reps 2, 4 and 6". */
    private fun repList(noun: String, nums: List<Int>): String = when (nums.size) {
        1 -> "$noun ${nums[0]}"
        2 -> "$noun ${nums[0]} and ${nums[1]}"
        else -> "${noun}s " + nums.dropLast(1).joinToString(", ") + " and " + nums.last()
    }

    /**
     * Held power over all reps. [powers] = average power of each work rep in order (null = unknown, left out).
     * Verdict: each of the last two reps against the best rep of the first half (with n reps the first half is the
     * first n / 2; with two reps only the last one is judged). Faded if either is more than 3% under that best,
     * built if both are more than 3% over, else held. The halves' averages and the best rep are shown for information.
     * Null with fewer than two reps.
     */
    fun held(powers: List<Double?>, noun: String = "rep"): Held? {
        val reps = powers.mapIndexedNotNull { i, p -> if (p != null && p > 0) (i + 1) to p else null }
        val n = reps.size
        if (n < 2) return null
        val half = n / 2
        val first = reps.take(half).map { it.second }
        val second = reps.takeLast(half).map { it.second }
        val fa = first.average(); val sa = second.average()
        val fb = first.max()
        val judged = reps.takeLast(if (n >= 3) 2 else 1)
        val rel = judged.map { (it.second - fb) / fb }
        val verdict = when {
            rel.any { it < -TOLERANCE } -> Verdict.FADED
            rel.all { it > TOLERANCE } -> Verdict.BUILT
            else -> Verdict.HELD
        }
        val best = reps.maxOf { it.second }
        val bestNums = reps.filter { it.second.roundToInt() == best.roundToInt() }.map { it.first }
        val tail = "best $noun ${w(best)} (${repList(noun, bestNums)}) · second half avg ${w(sa)} vs first half ${w(fa)}"
        val text = when (verdict) {
            Verdict.FADED -> "Faded: " + judged.indices.filter { rel[it] < -TOLERANCE }.joinToString("; ") {
                "$noun ${judged[it].first} ${w(judged[it].second)}, ${(-rel[it] * 100).roundToInt()}% under first-half best ${w(fb)}"
            } + " · $tail"
            else -> (if (verdict == Verdict.BUILT) "Built power: " else "Held power: ") +
                "last ${if (judged.size == 2) "two" else noun} ${judged.joinToString("/") { it.second.roundToInt().toString() }} W vs best of first half ${w(fb)} " +
                "(${rel.joinToString("/") { spct(it) }}) · $tail"
        }
        return Held(verdict, text)
    }

    /** A history rep matches today's rep length when its actual time is within this many seconds of it (6' = 345–375 s). */
    const val LEN_TOLERANCE = 15

    /**
     * Today's reps against earlier SubT reps of the same length (within ±[LEN_TOLERANCE] s of today's rep length: the planned
     * step time when known, else the actual one), power in W as recorded (reps carry no CP, so changes of CP are not
     * adjusted for). History = reps from [historyFrom] ("yyyy-MM", the 3-6-10 switch month: earlier laps follow another
     * rule) before [date], excluding [activityId]. Needs at least [MIN_SIMILAR] such reps in the last 3 months, else null.
     * Long bests: this season ([seasonStart] "yyyy-MM-dd" with its [seasonName], the latest intervals.icu season start on or
     * before [date]) when there is one, and the last 12 months.
     */
    const val MIN_SIMILAR = 3

    /** The best earlier rep of a set: its power, day, workout and rep number within that workout (null when unknown). */
    data class Best(val watts: Double, val date: String, val activityId: String, val rep: Int?)

    private val DAY_FMT = java.time.format.DateTimeFormatter.ofPattern("EEE d MMM", java.util.Locale.ENGLISH)

    /** "Tue 18 Nov". */
    fun dayLabel(date: String): String = runCatching { LocalDate.parse(date).format(DAY_FMT) }.getOrDefault(date)

    /** "Tue 18 Nov, rep 4" (just the day when the rep number is unknown). */
    fun bestLabel(b: Best): String = dayLabel(b.date) + (b.rep?.let { ", rep $it" } ?: "")

    /** 1-based number of [r] among the reps [all] holds for its workout, in lap order; null when it is not in [all]. */
    fun repNumber(r: SubtRep, all: List<SubtRep>): Int? {
        val mine = all.filter { it.activityId == r.activityId }.sortedBy { it.index }
        val i = mine.indexOfFirst { it.index == r.index }
        return if (i < 0) null else i + 1
    }

    /**
     * The strongest rep of [pool] on or after [from] ("yyyy-MM-dd"), with its day and rep number (counted in [all]).
     * Equal watts (to the whole watt) go to the more recent rep. Null when there is none.
     */
    fun bestOf(pool: List<SubtRep>, from: String, all: List<SubtRep> = pool): Best? =
        pool.filter { it.watts != null && it.date >= from }
            .maxWithOrNull(compareBy<SubtRep>({ it.watts!!.roundToInt() }, { it.date }, { it.activityId }, { it.index }))
            ?.let { Best(it.watts!!, it.date, it.activityId, repNumber(it, all)) }

    private enum class Kind { EXISTING, NEW, TODAY }

    /**
     * One long-best clause for [label] ("this season (2026)", "in 12 months", or both joined by "and"):
     * "best in 12 months 326 W (Tue 18 Nov, rep 4)", "a new best in 12 months (was 326 W, Tue 18 Nov, rep 4)",
     * or, when nothing earlier is in the window, "best this season (2026) 320 W (today, rep 3)".
     */
    private fun longClause(out: LinkedBuilder, label: String, kind: Kind, b: Best?, today: Double, todayRep: Int?) {
        when (kind) {
            Kind.TODAY -> out.add("best $label ${w(today)} (today" + (todayRep?.let { ", rep $it" } ?: "") + ")")
            Kind.NEW -> { out.add("a new best $label (was ${w(b!!.watts)}, "); out.link(bestLabel(b), b.activityId); out.add(")") }
            Kind.EXISTING -> { out.add("best $label ${w(b!!.watts)} ("); out.link(bestLabel(b), b.activityId); out.add(")") }
        }
    }

    fun trend(
        todayPower: List<Double?>, todaySec: List<Int>, date: String, activityId: String, history: List<SubtRep>,
        seasonStart: String? = null, seasonName: String? = null, historyFrom: String = SubtWorkouts.SWITCH_MONTH,
    ): String? = trendLinked(todayPower, todaySec, date, activityId, history, seasonStart, seasonName, historyFrom)?.text

    /**
     * [trend] with the dated bests as tappable links to their workouts. The season and 12-month bests count today's own
     * reps too, so a season that began after the last similar rep still shows (with today as its best); when both long
     * bests are the same rep they are one clause ("best this season (2026) and in 12 months 326 W (Tue 18 Nov, rep 4)").
     */
    fun trendLinked(
        todayPower: List<Double?>, todaySec: List<Int>, date: String, activityId: String, history: List<SubtRep>,
        seasonStart: String? = null, seasonName: String? = null, historyFrom: String = SubtWorkouts.SWITCH_MONTH,
    ): Linked? {
        val tp = todayPower.filterNotNull().filter { it > 0 }
        if (tp.isEmpty() || todaySec.isEmpty()) return null
        val d = runCatching { LocalDate.parse(date) }.getOrNull() ?: return null
        val key = todaySec.sorted().let { (it[(it.size - 1) / 2] + it[it.size / 2]) / 2 }
        val pool = history.filter { it.watts != null && it.activityId != activityId && it.date < date && it.date.take(7) >= historyFrom && abs(it.seconds - key) <= LEN_TOLERANCE }
        val from3 = d.minusMonths(3).toString()
        val m3 = pool.filter { it.date >= from3 }.map { it.watts!! }
        if (m3.size < MIN_SIMILAR) return null
        val bestToday = tp.max(); val avgToday = tp.average()
        val todayRep = todayPower.indexOfFirst { it != null && it > 0 && it.roundToInt() == bestToday.roundToInt() }.takeIf { it >= 0 }?.let { it + 1 }
        val best3 = bestOf(pool, from3, history)!!
        val avg3 = m3.average()
        val mins = key / 60.0
        val len = if (key % 60 == 0) "${key / 60}'" else "${(mins * 10).roundToInt() / 10.0}'"
        val out = LinkedBuilder()
        out.add("vs last 3 months ($len reps): best rep today ${w(bestToday)} vs best 3-month rep ${w(best3.watts)} (")
        out.link(bestLabel(best3), best3.activityId)
        out.add("; ${signed(bestToday.roundToInt() - best3.watts.roundToInt())})")
        out.add(" · today's avg ${w(avgToday)} vs 3-month avg ${w(avg3)} (${signed(avgToday.roundToInt() - avg3.roundToInt())})")

        fun kindOf(b: Best?) = when {
            b == null -> Kind.TODAY
            bestToday.roundToInt() > b.watts.roundToInt() -> Kind.NEW
            else -> Kind.EXISTING
        }
        val seasonLabel = "this season" + (seasonName?.takeIf { it.isNotBlank() }?.let { " ($it)" } ?: "")
        val yearB = bestOf(pool, d.minusMonths(12).toString(), history)
        val seasonFrom = seasonStart?.takeIf { it <= date }
        val seasonShown = seasonFrom != null
        val sb = seasonFrom?.let { bestOf(pool, it, history) }
        if (seasonShown && kindOf(sb) == kindOf(yearB) && sb == yearB) {
            out.add(" · "); longClause(out, "$seasonLabel and in 12 months", kindOf(yearB), yearB, bestToday, todayRep)
        } else {
            if (seasonShown) { out.add(" · "); longClause(out, seasonLabel, kindOf(sb), sb, bestToday, todayRep) }
            out.add(" · "); longClause(out, "in 12 months", kindOf(yearB), yearB, bestToday, todayRep)
        }
        return out.build()
    }

    /**
     * Work time against the 165 and 172 bpm lines: [bandSec] = seconds under 165, 165–168, 168–172 and 172 or over.
     * "HR vs 165: 62% under 165 · 30% 165–168 · 8% 168–172 · peak 169". Null without HR samples.
     */
    fun hrNear165(bandSec: List<Double>?, peak: Double?): String? {
        if (bandSec == null || bandSec.size != 4) return null
        val tot = bandSec.sum()
        if (tot <= 0) return null
        fun p(i: Int) = (bandSec[i] / tot * 100).roundToInt()
        val parts = mutableListOf("${p(0)}% under 165", "${p(1)}% 165–168", "${p(2)}% 168–172")
        if (p(3) >= 1) parts += "${p(3)}% over 172"
        peak?.let { parts += "peak ${it.roundToInt()}" }
        return "HR vs 165: " + parts.joinToString(" · ")
    }
}
