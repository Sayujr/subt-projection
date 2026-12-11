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
    fun trend(
        todayPower: List<Double?>, todaySec: List<Int>, date: String, activityId: String, history: List<SubtRep>,
        seasonStart: String? = null, seasonName: String? = null, historyFrom: String = SubtWorkouts.SWITCH_MONTH,
    ): String? {
        val tp = todayPower.filterNotNull().filter { it > 0 }
        if (tp.isEmpty() || todaySec.isEmpty()) return null
        val d = runCatching { LocalDate.parse(date) }.getOrNull() ?: return null
        val key = todaySec.sorted().let { (it[(it.size - 1) / 2] + it[it.size / 2]) / 2 }
        val pool = history.filter { it.watts != null && it.activityId != activityId && it.date < date && it.date.take(7) >= historyFrom && abs(it.seconds - key) <= LEN_TOLERANCE }
        val m3 = pool.filter { it.date >= d.minusMonths(3).toString() }.map { it.watts!! }
        if (m3.size < MIN_SIMILAR) return null
        val bestToday = tp.max(); val avgToday = tp.average()
        val best3 = m3.max(); val avg3 = m3.average()
        fun longBest(label: String, from: String): String? {
            val b = pool.filter { it.date >= from }.maxOfOrNull { it.watts!! } ?: return null
            return if (bestToday.roundToInt() > b.roundToInt()) "a new best $label (was ${w(b)})" else "best $label ${w(b)}"
        }
        val season = seasonStart?.takeIf { it <= date }?.let { from ->
            longBest("this season" + (seasonName?.takeIf { it.isNotBlank() }?.let { " ($it)" } ?: ""), from)
        }
        val year = longBest("in 12 months", d.minusMonths(12).toString())
        val mins = key / 60.0
        val len = if (key % 60 == 0) "${key / 60}'" else "${(mins * 10).roundToInt() / 10.0}'"
        return "vs last 3 months ($len reps): best rep today ${w(bestToday)} vs best 3-month rep ${w(best3)} (${signed(bestToday.roundToInt() - best3.roundToInt())})" +
            " · today's avg ${w(avgToday)} vs 3-month avg ${w(avg3)} (${signed(avgToday.roundToInt() - avg3.roundToInt())})" +
            listOfNotNull(season, year).joinToString("") { " · $it" }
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
