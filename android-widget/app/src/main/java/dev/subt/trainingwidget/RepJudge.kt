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

    /** Second half this far below / above the first half (as a share of the first half) counts as faded / built. */
    const val HALF_TOLERANCE = 0.02

    private fun w(v: Double) = "${v.roundToInt()} W"
    private fun signed(v: Int) = if (v > 0) "+$v" else if (v < 0) "−${-v}" else "0"

    /** "rep 2", "rep 2 and 4", "reps 2, 4 and 6". */
    private fun repList(noun: String, nums: List<Int>): String = when (nums.size) {
        1 -> "$noun ${nums[0]}"
        2 -> "$noun ${nums[0]} and ${nums[1]}"
        else -> "${noun}s " + nums.dropLast(1).joinToString(", ") + " and " + nums.last()
    }

    /**
     * Held power over all reps. [powers] = average power of each work rep in order (null = unknown, left out; rep
     * numbers still count the gaps). Halves: with n reps each half is n / 2 reps, the first and the last ones; with an
     * odd count the middle rep goes to neither half. Faded = second half more than 2% under the first, built = more than
     * 2% over, else held. Also the best rep (and the first half's best when the best came later) and the last two reps
     * against the best. Null with fewer than two reps.
     */
    fun held(powers: List<Double?>, noun: String = "rep"): Held? {
        val reps = powers.mapIndexedNotNull { i, p -> if (p != null && p > 0) (i + 1) to p else null }
        val n = reps.size
        if (n < 2) return null
        val half = n / 2
        val first = reps.take(half).map { it.second }
        val second = reps.takeLast(half).map { it.second }
        val fa = first.average(); val sa = second.average()
        val change = (sa - fa) / fa
        val verdict = when { change < -HALF_TOLERANCE -> Verdict.FADED; change > HALF_TOLERANCE -> Verdict.BUILT; else -> Verdict.HELD }
        val diff = sa.roundToInt() - fa.roundToInt()
        val best = reps.maxOf { it.second }
        val bestNums = reps.filter { it.second.roundToInt() == best.roundToInt() }.map { it.first }
        val firstBest = first.max()
        val parts = mutableListOf("second half ${w(sa)} vs first half ${w(fa)} (${signed(diff)} W)")
        parts += "best $noun ${w(best)} (${repList(noun, bestNums)})"
        if (best.roundToInt() - firstBest.roundToInt() >= 1) parts += "first-half best ${w(firstBest)}"
        if (n >= 3) {
            val last2 = reps.takeLast(2).map { it.second }
            val gap = best.roundToInt() - last2.min().roundToInt()
            parts += "last two ${last2.joinToString("/") { it.roundToInt().toString() }} W, " + if (gap <= 0) "at best" else "within $gap W of best"
        }
        val head = when (verdict) { Verdict.FADED -> "Faded: "; Verdict.HELD -> "Held power: "; Verdict.BUILT -> "Built power: " }
        return Held(verdict, head + parts.joinToString(" · "))
    }

    /** Similar reps: same duration within ±10%. */
    fun similar(sec: Int, ref: Double) = ref > 0 && abs(sec - ref) <= 0.10 * ref

    private fun monthName(month: String): String = runCatching {
        java.time.Month.of(month.substring(5, 7).toInt()).getDisplayName(java.time.format.TextStyle.FULL, java.util.Locale.ENGLISH)
    }.getOrDefault(month)

    /**
     * Today's reps against earlier SubT reps of similar length (±10% of today's median rep time), power in W as recorded
     * (reps carry no CP, so changes of CP are not adjusted for). History = reps from [seasonStart] ("yyyy-MM", the 3-6-10
     * switch month: earlier laps follow another rule and are not comparable) before [date], excluding [activityId].
     * Needs at least [MIN_SIMILAR] similar reps in the last 3 months, else null. The long best covers 12 months or, when the
     * season began later, since the season start ("best since May").
     */
    const val MIN_SIMILAR = 3
    fun trend(
        todayPower: List<Double?>, todaySec: List<Int>, date: String, activityId: String, history: List<SubtRep>, seasonStart: String = SubtWorkouts.SWITCH_MONTH,
    ): String? {
        val tp = todayPower.filterNotNull().filter { it > 0 }
        if (tp.isEmpty() || todaySec.isEmpty()) return null
        val d = runCatching { LocalDate.parse(date) }.getOrNull() ?: return null
        val ref = todaySec.sorted().let { (it[(it.size - 1) / 2] + it[it.size / 2]) / 2.0 }
        val pool = history.filter { it.watts != null && it.activityId != activityId && it.date < date && it.date.take(7) >= seasonStart && similar(it.seconds, ref) }
        val m3 = pool.filter { it.date >= d.minusMonths(3).toString() }.map { it.watts!! }
        if (m3.size < MIN_SIMILAR) return null
        val bestToday = tp.max(); val avgToday = tp.average()
        val best3 = m3.max(); val avg3 = m3.average()
        val yearStart = d.minusMonths(12).toString()
        val seasonFrom = "$seasonStart-01"
        val longFrom = if (seasonFrom > yearStart) seasonFrom else yearStart
        val longLabel = if (seasonFrom > yearStart) "since ${monthName(seasonStart)}" else "in 12 months"
        val bestLong = pool.filter { it.date >= longFrom }.maxOf { it.watts!! }
        val mins = (ref / 60).roundToInt()
        val longText = if (bestToday.roundToInt() > bestLong.roundToInt()) "a new best $longLabel (was ${w(bestLong)})" else "best $longLabel ${w(bestLong)}"
        return "vs last 3 months ($mins' reps): best rep today ${w(bestToday)} vs best 3-month rep ${w(best3)} (${signed(bestToday.roundToInt() - best3.roundToInt())})" +
            " · today's avg ${w(avgToday)} vs 3-month avg ${w(avg3)} (${signed(avgToday.roundToInt() - avg3.roundToInt())}) · $longText"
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
