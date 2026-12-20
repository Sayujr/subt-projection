package dev.subt.trainingwidget

import java.time.DayOfWeek
import java.time.LocalDate
import java.util.Locale
import kotlin.math.roundToInt

/**
 * Long-run boost, the pure part (tested, no Android): which evening asks about which run, the workout-text rewrite that adds minutes
 * to the two work blocks of an E-Steady run (warm-up and cool-down never change), the "load +N · fitness +X" figures and the running
 * average that tunes the load figure from what intervals.icu works out after each change.
 */
object LongBoost {
    /** Sunday's long run (asked Friday and Saturday) or Wednesday's midweek one (asked Tuesday). Kept apart for the learning. */
    enum class Kind { SUN, WED }

    /** The choices; the notification offers the first two (Android shows three buttons, the third is "Not this week"). */
    val CHOICES = listOf(10, 20, 30)

    // ---------------------------------------------------------------- which day asks

    /** The run [today] asks about, or null on the other days: Fri / Sat → that week's Sunday, Tue → Wednesday. */
    fun target(today: LocalDate): Pair<LocalDate, Kind>? = when (today.dayOfWeek) {
        DayOfWeek.FRIDAY -> today.plusDays(2) to Kind.SUN
        DayOfWeek.SATURDAY -> today.plusDays(1) to Kind.SUN
        DayOfWeek.TUESDAY -> today.plusDays(1) to Kind.WED
        else -> null
    }

    /**
     * Whether [today]'s evening notification goes out: only on an asking day, only when the run is planned, and never once you chose
     * (a boost or "Not this week") for that run. Saturday asks only when Friday's question wasn't answered.
     */
    fun shouldAsk(today: LocalDate, hasRun: Boolean, answered: Boolean): Boolean = target(today) != null && hasRun && !answered

    /** A planned long / E-Steady run: a Run event named like "120m E-Steady" (or with "long run" in its name). */
    fun isLongRun(name: String, type: String): Boolean =
        type.contains("Run", ignoreCase = true) && (name.contains("steady", ignoreCase = true) || name.contains("long run", ignoreCase = true))

    /** "Make Sunday longer?" / "Midweek long run tomorrow?". */
    fun question(kind: Kind): String = if (kind == Kind.SUN) "Make Sunday longer?" else "Midweek long run tomorrow?"

    /** "Tomorrow" when the run is the next day, else its weekday ("Sunday"). */
    fun whenLabel(today: LocalDate, run: LocalDate): String =
        if (run == today.plusDays(1)) "Tomorrow" else run.dayOfWeek.getDisplayName(java.time.format.TextStyle.FULL, Locale.ENGLISH)

    // ---------------------------------------------------------------- the workout text

    /** One step line's duration: "50m", "1h", "1h10m" or "50'" as its own word. */
    private val DUR = Regex("(?<!\\S)(?:(\\d+)h(?:(\\d+)m)?|(\\d+)m|(\\d+)')(?!\\S)")
    private val REPEAT = Regex("(?i)(?<!\\S)(\\d+)\\s?x(?!\\S)")
    private val HR = Regex("(\\d+-\\d+%)\\s*HR", RegexOption.IGNORE_CASE)

    class Step(val line: Int, val minutes: Int, val section: String?, val hr: String?)

    /** The text's steps; [work] are the indices (into [steps]) of the two work blocks. */
    class Parsed(val steps: List<Step>, val work: List<Int>) {
        val workMinutes: List<Int> get() = work.map { steps[it].minutes }
        val workTotal: Int get() = workMinutes.sum()
        val totalMinutes: Int get() = steps.sumOf { it.minutes }
    }

    private fun minutesOf(m: MatchResult): Int {
        val g = m.groupValues
        return when {
            g[1].isNotEmpty() -> g[1].toInt() * 60 + (g[2].toIntOrNull() ?: 0)
            g[3].isNotEmpty() -> g[3].toInt()
            else -> g[4].toInt()
        }
    }

    /**
     * Reads an intervals.icu workout text. A line starting with "-" is a step; any other non-blank line is a section heading
     * ("Warmup", "Cooldown", "3x") that holds the steps under it until the next blank line. The work blocks are the steps outside any
     * section. Null unless there are exactly two of them, each with a time, and no repeats (a "3x" section) anywhere.
     */
    fun parse(desc: String): Parsed? {
        val lines = desc.split("\n")
        var section: String? = null
        val steps = ArrayList<Step>()
        for ((i, raw) in lines.withIndex()) {
            val t = raw.trim()
            if (t.isEmpty()) { section = null; continue }
            if (!t.startsWith("-")) {
                if (REPEAT.containsMatchIn(t) && t.length <= 12) return null
                section = t; continue
            }
            val m = DUR.find(t) ?: if (section == null) return null else continue
            steps += Step(i, minutesOf(m), section, HR.find(t)?.groupValues?.get(1))
        }
        val work = steps.indices.filter { steps[it].section == null }
        if (work.size != 2) return null
        return Parsed(steps, work)
    }

    /** Minutes in the same style as the original word: "60m", "1h10m" when it was written in hours, "60'" for primes. */
    private fun durWord(old: MatchResult, minutes: Int): String = when {
        old.groupValues[1].isNotEmpty() -> if (minutes % 60 == 0) "${minutes / 60}h" else "${minutes / 60}h${minutes % 60}m"
        old.groupValues[4].isNotEmpty() -> "$minutes'"
        else -> "${minutes}m"
    }

    /**
     * The text with [addTotal] minutes split equally into the two work blocks (+5 / +10 / +15 each). Only the time word of those two
     * lines changes; every other character (heart-rate and FMP brackets, notes, the warm-up and cool-down) stays exactly as it was.
     * Null when the text has no two work blocks or [addTotal] is not a positive even number.
     */
    fun rewrite(desc: String, addTotal: Int): String? {
        if (addTotal <= 0 || addTotal % 2 != 0) return null
        val p = parse(desc) ?: return null
        val each = addTotal / 2
        val lines = desc.split("\n").toMutableList()
        for (wi in p.work) {
            val st = p.steps[wi]
            val line = lines[st.line]
            val m = DUR.find(line) ?: return null
            lines[st.line] = line.substring(0, m.range.first) + durWord(m, st.minutes + each) + line.substring(m.range.last + 1)
        }
        return lines.joinToString("\n")
    }

    /** "WU 10' · 50' @ 60-70% HR · 50' @ 67-73% HR · CD 10'" for the card. */
    fun summary(p: Parsed): String = p.steps.joinToString(" · ") { s ->
        val sec = s.section?.lowercase(Locale.US).orEmpty()
        when {
            sec.startsWith("warm") -> "WU ${s.minutes}'"
            sec.startsWith("cool") -> "CD ${s.minutes}'"
            s.section == null && s.hr != null -> "${s.minutes}' @ ${s.hr} HR"
            else -> "${s.minutes}'"
        }
    }

    /**
     * The event name with its minutes moved on by [added]: "120m E-Steady" → "140m E-Steady". Only a number that is the run's total
     * time or its work time is changed (the first "Nm" word); null when the name has no such number.
     */
    fun renamed(name: String, added: Int, totalMin: Int, workMin: Int): String? {
        val m = Regex("(?<![\\d.])(\\d+)\\s?(m|min)\\b").find(name) ?: return null
        val n = m.groupValues[1].toInt()
        if (n != totalMin && n != workMin) return null
        return name.substring(0, m.groups[1]!!.range.first) + (n + added) + name.substring(m.groups[1]!!.range.last + 1)
    }

    // ---------------------------------------------------------------- the figures

    /**
     * Load added by [added] minutes of work: the event's intervals.icu planned load per minute of work × the minutes, before tuning.
     * Zero when the event has no load or no work time.
     */
    fun rawLoad(plannedLoad: Double, workMin: Int, added: Int): Double =
        if (plannedLoad <= 0 || workMin <= 0) 0.0 else plannedLoad * added / workMin

    /** The load shown: the raw figure × the learned ratio, whole number. */
    fun shownLoad(raw: Double, ratio: Double): Int = (raw * ratio).roundToInt()

    /**
     * intervals.icu's Fitness (CTL) change by the end of the run's day: Δload × its Run ctl factor × (1 − e^(−1/42)) (≈ Δload / 42.5),
     * the one load model of the app ([LoadModel]).
     */
    fun fitnessDelta(load: Double, ctlFactor: Double = 1.0): Double = load * ctlFactor * LoadModel.K_FITNESS

    /** "+0.4". */
    fun f1(v: Double): String = (if (v >= 0) "+" else "−") + String.format(Locale.US, "%.1f", Math.abs(v))

    /** "load +18 · fitness +0.4". */
    fun figures(load: Int, fit: Double): String = "load +$load · fitness ${f1(fit)}"

    /** The toast after a change: "Load +18 (real +20) · Fitness +0.4 (real +0.4)"; a real value intervals.icu didn't give is left out. */
    fun learnLine(ourLoad: Int, realLoad: Int?, ourFit: Double, realFit: Double?): String =
        "Load +$ourLoad" + (realLoad?.let { " (real ${if (it >= 0) "+" else "−"}${Math.abs(it)})" } ?: "") +
            " · Fitness ${f1(ourFit)}" + (realFit?.let { " (real ${f1(it)})" } ?: "")

    // ---------------------------------------------------------------- learning

    /** How many recent changes the running average keeps. */
    const val KEEP = 8

    /** The ratio real / ours (the raw, untuned figure) of one change; null when either is too small to judge. Clamped to 0.5…2. */
    fun ratio(raw: Double, real: Double): Double? = if (raw < 2 || real <= 0) null else (real / raw).coerceIn(0.5, 2.0)

    /** The history with [r] added, newest last, at most [KEEP]. */
    fun addRatio(history: List<Double>, r: Double): List<Double> = (history + r).takeLast(KEEP)

    /** The multiplier for future figures: the average of the kept ratios (1 when there are none). */
    fun average(history: List<Double>): Double = if (history.isEmpty()) 1.0 else history.average()

    fun encode(history: List<Double>): String = history.joinToString(",") { String.format(Locale.US, "%.4f", it) }
    fun decode(s: String?): List<Double> = s.orEmpty().split(",").mapNotNull { it.trim().toDoubleOrNull() }.filter { it > 0 }
}
