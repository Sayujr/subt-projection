package dev.subt.trainingwidget

import kotlin.math.roundToInt

/**
 * The load chooser's maths and text. intervals.icu works out three loads for a run (HR, power, pace); the one it uses is
 * icu_training_load, which follows the HR load until you set it by hand. "Typical" is your own way of choosing:
 * pace when it is the highest and close to the others; else HR when it is at or above power; else power, taken down a bit when HR is much
 * lower (less when pace backs power up). Only a suggestion; the numbers are intervals.icu's. Pure; no Android.
 */
object LoadPick {
    /** Within this share two loads count as close (and always within [CLOSE_POINTS] for pace, so short runs aren't ruled out by rounding). */
    const val CLOSE = 0.05
    const val CLOSE_POINTS = 2
    /** A typed load outside this range is refused. */
    const val MAX_LOAD = 1000

    /** One run's three loads from intervals.icu and the one it uses ([current] = icu_training_load). */
    data class Loads(val hr: Int?, val power: Int?, val pace: Int?, val current: Int?) {
        val complete get() = hr != null && power != null && pace != null
    }

    /** The suggested load and, in a few words, why. */
    data class Typical(val load: Int, val why: String)

    fun pick(hr: Int, power: Int, pace: Int): Typical {
        val top = maxOf(hr, power)
        if (pace > top && pace - top <= maxOf(CLOSE_POINTS.toDouble(), CLOSE * top)) return Typical(pace, "pace is highest and close to the others, so pace")
        val off = if (pace > top) "pace is too far above the others; " else ""
        if (hr >= power) return Typical(hr, off + (if (hr == power) "HR and power agree, so that" else "HR is higher than power, so HR"))
        val gap = power - hr
        if (gap <= CLOSE * power) return Typical(power, off + "HR is close to power, so power")
        return if (pace >= power * (1 - CLOSE)) Typical(Math.round(power - gap / 6.0).toInt(), off + "HR is much lower but pace is up with power, so just under power")
        else Typical(Math.round(power - gap / 3.0).toInt(), off + "HR is much lower than power, so power taken down a bit")
    }

    /** Set by hand: all three loads exist and the load used isn't the HR load. */
    fun handEdited(l: Loads): Boolean = l.complete && l.current != null && l.current != l.hr

    /** Still intervals.icu's default: the load used equals the HR load. */
    fun untouched(l: Loads): Boolean = l.hr != null && l.current == l.hr

    /** Typical for a run; null unless all three loads exist. */
    fun typical(l: Loads): Typical? = if (!l.complete) null else pick(l.hr!!, l.power!!, l.pace!!)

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

    /** The card's note under the tiles: which part of your rule gave the number. */
    fun typicalNote(t: Typical?): String = if (t == null) "Typical needs all three loads." else "Typical ${t.load}: ${t.why}."
}
