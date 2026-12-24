package dev.subt.trainingwidget

import java.util.Locale
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.roundToInt

/**
 * Which plates go on each side of a bar. Pure, and the same for pounds or kilos: the target, the bar and the plates only have to be in one
 * unit (the app uses pounds). A gym is taken to have enough of every plate it has.
 */
object Plates {
    val DEFAULT = listOf(45.0, 25.0, 10.0, 5.0, 2.5)
    /** The plates offered in Settings (any other one can be added there). */
    val COMMON = listOf(45.0, 35.0, 25.0, 10.0, 5.0, 2.5)
    const val DEFAULT_BAR = 45.0
    /** Plates are counted in quarters, so 1.25 and 0.5 work too. */
    private const val Q = 0.25
    private const val MAX_SIDE = 1000.0

    /** [target] and what can really be loaded: [total] with [side] on each side, heaviest first. [exact]: they are the same weight. */
    class Load(val target: Double, val total: Double, val side: List<Double>, val exact: Boolean)

    /** "45", "2.5", "1.25". */
    fun num(v: Double): String = if (abs(v - Math.rint(v)) < 0.005) Math.rint(v).toLong().toString() else String.format(Locale.US, "%.2f", v).trimEnd('0')

    /** The closest weight that can be loaded (the lighter one when two are as close), with the fewest plates, the heaviest nearest the bar. */
    fun load(target: Double, bar: Double, plates: Collection<Double>): Load {
        val units = plates.map { (it / Q).roundToInt() }.filter { it in 1..4000 }.distinct().sortedDescending()
        val need = ((target - bar) / 2).coerceIn(0.0, MAX_SIDE)
        if (units.isEmpty() || need <= 0.0) return Load(target, bar, emptyList(), abs(target - bar) < 0.3)
        val limit = ceil(need / Q).toInt() + units.last()
        // fewest plates for every weight a side can have up to the limit (-1: can't be made)
        val best = IntArray(limit + 1) { -1 }
        best[0] = 0
        for (t in 1..limit) for (u in units) if (u <= t && best[t - u] >= 0 && (best[t] < 0 || best[t - u] + 1 < best[t])) best[t] = best[t - u] + 1
        var at = 0
        for (t in 0..limit) if (best[t] >= 0 && abs(t * Q - need) < abs(at * Q - need) - 1e-9) at = t
        val side = ArrayList<Double>()
        var left = at
        while (left > 0) {
            val u = units.first { it <= left && best[left - it] == best[left] - 1 }
            side += u * Q
            left -= u
        }
        val total = bar + 2 * at * Q
        return Load(target, total, side, abs(target - total) < 0.3)
    }

    /** "45 + 10 + 10 + 2.5", or "bar only". */
    fun sideText(side: List<Double>): String = if (side.isEmpty()) "bar only" else side.joinToString(" + ") { num(it) }

    /** What to put on for [target] lb: "45 + 45", or "closest 182.5 lb: 45 + 10 + 10 + 2.5" when it can't be loaded exactly. */
    fun text(l: Load): String = if (l.exact) sideText(l.side) else "closest ${num(l.total)} lb: ${sideText(l.side)}"

    /** The weight as the app shows it (pounds to the nearest half), so a weight kept in kilos still reads as the plates it was. */
    fun shownLb(kg: Double): Double = (GymLogCalc.lb(kg) * 2).roundToInt() / 2.0

    /** The plates for a set of [kg], or null without a weight. */
    fun forKg(kg: Double?, bar: Double, plates: Collection<Double>): Load? =
        kg?.takeIf { it > 0.0 && !it.isNaN() }?.let { shownLb(it) }?.takeIf { it > 0 }?.let { load(it, bar, plates) }

    /** Plate weights as stored ("45,25,2.5"), heaviest first; anything that isn't a sensible weight is left out. */
    fun parse(s: String?): List<Double> = s.orEmpty().split(",").mapNotNull { it.trim().toDoubleOrNull() }.filter { it >= Q && it <= 200.0 }.distinct().sortedDescending()
    fun format(l: Collection<Double>): String = l.distinct().sortedDescending().joinToString(",") { num(it) }
}
