package dev.subt.trainingwidget

import kotlin.math.roundToInt

/**
 * The load chooser's maths and text. intervals.icu works out three loads for a run (HR, power, pace); the one it uses is
 * icu_training_load, which follows the HR load until you set it by hand. "Typical" is fitted to your own past picks:
 * halfway between the middle of the three and their average, rounded, plus a small learned offset (the average of
 * your pick minus that formula over your last [WINDOW] hand-set runs, clipped to ±[CLIP]). Pure; no Android.
 */
object LoadPick {
    const val WINDOW = 30
    const val CLIP = 5.0
    /** A typed load outside this range is refused. */
    const val MAX_LOAD = 1000

    /** One run's three loads from intervals.icu and the one it uses ([current] = icu_training_load). */
    data class Loads(val hr: Int?, val power: Int?, val pace: Int?, val current: Int?) {
        val complete get() = hr != null && power != null && pace != null
    }

    /** (middle of the three + their average) / 2, not rounded. */
    fun raw(a: Int, b: Int, c: Int): Double {
        val s = listOf(a, b, c).sorted()
        return (s[1] + (a + b + c) / 3.0) / 2.0
    }

    /** The base formula: round((middle + average) / 2), half up. */
    fun formula(a: Int, b: Int, c: Int): Int = Math.round(raw(a, b, c)).toInt()

    /** Set by hand: all three loads exist and the load used isn't the HR load. */
    fun handEdited(l: Loads): Boolean = l.complete && l.current != null && l.current != l.hr

    /** Still intervals.icu's default: the load used equals the HR load. */
    fun untouched(l: Loads): Boolean = l.hr != null && l.current == l.hr

    /**
     * The learned offset and how many runs it came from: the average of (your pick − formula) over the newest [WINDOW] hand-set runs
     * in [newestFirst], clipped to ±[CLIP]. (0.0, 0) when there are none.
     */
    fun offset(newestFirst: List<Loads>): Pair<Double, Int> {
        val picks = newestFirst.filter { handEdited(it) }.take(WINDOW)
        if (picks.isEmpty()) return 0.0 to 0
        val avg = picks.map { it.current!! - formula(it.hr!!, it.power!!, it.pace!!) }.average()
        return avg.coerceIn(-CLIP, CLIP) to picks.size
    }

    /** Typical for a run: formula + offset, rounded. Null unless all three loads exist. */
    fun typical(l: Loads, offset: Double): Int? {
        if (!l.complete) return null
        return Math.round(formula(l.hr!!, l.power!!, l.pace!!) + offset).toInt()
    }

    /** A typed load: a whole number (a decimal is rounded) from 0 to [MAX_LOAD]; null for anything else. */
    fun parseLoad(s: CharSequence?): Int? {
        val t = s?.toString()?.trim()?.replace(',', '.') ?: return null
        val d = t.toDoubleOrNull() ?: return null
        if (d.isNaN() || d < 0 || d > MAX_LOAD) return null
        return d.roundToInt()
    }

    /** "now: 77 (HR)", or "now: 80 (yours)" when you set it by hand. */
    fun nowLabel(l: Loads): String {
        val c = l.current ?: return "now: –"
        return "now: $c " + if (l.hr != null && c == l.hr) "(HR)" else "(yours)"
    }

    /** The reminder's first line: "Tempo · HR 64 · Power 70 · Pace 61" (a missing load is left out). */
    fun noticeLine(name: String, l: Loads): String =
        (listOf(name) + listOfNotNull(l.hr?.let { "HR $it" }, l.power?.let { "Power $it" }, l.pace?.let { "Pace $it" })).joinToString(" · ")

    /** The reminder's text: the loads, then "Typical 65. Keeping 64 (HR) unless you choose." */
    fun noticeText(name: String, l: Loads, typical: Int?): String {
        val keep = "Keeping ${l.hr ?: l.current ?: "–"} (HR) unless you choose."
        return noticeLine(name, l) + "\n" + (if (typical != null) "Typical $typical. " else "") + keep
    }

    /** The card's note under the tiles. */
    fun typicalNote(picks: Int): String =
        "Typical = halfway between the middle one and the average of all three." +
            if (picks > 0) " Learned from your last $picks pick" + (if (picks == 1) "." else "s.") else " No hand-set loads found yet to learn from."
}
