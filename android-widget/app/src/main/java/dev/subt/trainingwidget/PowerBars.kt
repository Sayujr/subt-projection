package dev.subt.trainingwidget

import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Power for the step bars of runs whose plan is heart-rate only (pure, no Android). intervals.icu only uses the HR as the target, so the
 * planned power sits in bracketed step text: "- 30m 59-64.5% HR (61-65%FMP) press lap", "(Med Int 91-94%SSp)". The "a-b%" inside the
 * brackets, followed directly by a label, is read as a % of CP for that step; steps are matched to the planned steps in order (repeats such
 * as "2x" expand). A run with no such note falls back to the approved Easy band (under 75 % of CP). SubT / TT / CPT keep their own
 * planned power targets. The bars behind each step show only the app's approved power bands (Easy / Steady / SubT / Threshold / Above).
 */
object PowerBars {
    /** A power range for one step, in % of CP, with the label that followed it ("FMP", "SSp"). */
    data class Note(val lo: Double, val hi: Double, val label: String) {
        /** "61–65%FMP" */
        fun text(): String = "${pct(lo)}–${pct(hi)}%$label"
    }

    /** One step of the description text: its length in seconds (0 when not a time step) and its note. */
    data class DescStep(
        val seconds: Int, val note: Note?,
        /** The step line itself (lower case): its own label ("Med Int", "rep", "recovery", "rest") decides its role. */
        val label: String = "",
        /** The step sits under a Warmup / Cooldown header. */
        val warm: Boolean = false, val cool: Boolean = false,
    )

    private val RECOVERY_WORD = Regex("""\b(recover(y|ies)?|rest|jog|float)\b""")
    private val WORK_WORD = Regex("""\b(int|rep|reps|work|interval)\b""")

    /** The role a step's own label gives: true = work, false = recovery, null = the label says nothing. */
    fun labelRole(label: String): Boolean? {
        val l = label.lowercase()
        return when { RECOVERY_WORD.containsMatchIn(l) -> false; WORK_WORD.containsMatchIn(l) -> true; else -> null }
    }

    private fun pct(v: Double): String = if (Math.abs(v - Math.rint(v)) < 0.05) Math.rint(v).toInt().toString() else String.format(java.util.Locale.US, "%.1f", v)

    private val BRACKET = Regex("""\(([^)]*)\)""")
    private val NOTE = Regex("""(\d+(?:\.\d+)?)\s*-\s*(\d+(?:\.\d+)?)\s*%([A-Za-z][A-Za-z0-9]*)""")
    private val TIME_PREFIX = Regex("""^-\s*((?:\d+(?:\.\d+)?(?:h|m|s)(?![A-Za-z])\s*)+)""")
    private val TIME_PART = Regex("""(\d+(?:\.\d+)?)(h|m|s)(?![A-Za-z])""")
    private val REPEAT = Regex("""(?i)(?:^|\s)(\d+)\s*x(?:\s|$)""")

    /** The bracketed power note in a step line, or null. A bare "a-b% HR" outside brackets is not one (it has no label right after the %). */
    fun noteIn(line: String): Note? {
        for (b in BRACKET.findAll(line)) {
            val m = NOTE.find(b.groupValues[1]) ?: continue
            if (m.groupValues[3].equals("HRn", ignoreCase = true)) continue   // "(59-64.5%HRn)": the heart-rate note of Power mode, not power
            val lo = m.groupValues[1].toDouble(); val hi = m.groupValues[2].toDouble()
            return Note(min(lo, hi), max(lo, hi), m.groupValues[3])
        }
        return null
    }

    /** Seconds a step line asks for ("- 30m", "- 1h", "- 10m30s"), 0 when it has no time. */
    fun secondsIn(line: String): Int {
        val head = TIME_PREFIX.find(line.trim())?.groupValues?.get(1) ?: return 0
        return TIME_PART.findAll(head).sumOf { m ->
            val v = m.groupValues[1].toDouble()
            when (m.groupValues[2]) { "h" -> v * 3600; "m" -> v * 60; else -> v }
        }.roundToInt()
    }

    /**
     * The steps of an intervals.icu workout description in the order they run. Step lines start with "-"; a line such as "2x" or "Main set 3x"
     * repeats the step lines that follow it up to the next blank line. Section headers ("Warmup", "Cooldown") and other text are skipped.
     */
    fun parseDescription(desc: String?): List<DescStep> {
        if (desc.isNullOrBlank()) return emptyList()
        val lines = desc.lines()
        val out = ArrayList<DescStep>()
        var warm = false; var cool = false
        fun step(l: String) = DescStep(secondsIn(l), noteIn(l), l.lowercase(), warm, cool)
        var i = 0
        while (i < lines.size) {
            val t = lines[i].trim()
            i++
            if (t.isEmpty()) { warm = false; cool = false; continue }
            if (t.startsWith("-")) { out += step(t); continue }
            val reps = REPEAT.find(t)?.groupValues?.get(1)?.toIntOrNull()
            if (reps == null) {
                val lt = t.lowercase()
                warm = lt.contains("warm"); cool = lt.contains("cool")
                continue
            }
            warm = false; cool = false
            val group = ArrayList<DescStep>()
            while (i < lines.size && lines[i].trim().startsWith("-")) { group += step(lines[i].trim()); i++ }
            repeat(reps.coerceIn(1, 50)) { out += group }
        }
        return out
    }

    /**
     * The note for each planned step ([planSeconds] in the order the plan runs, repeats expanded). Same count: matched by position.
     * Otherwise each planned step takes the next description step of the same length.
     */
    fun matchNotes(planSeconds: List<Int>, steps: List<DescStep>): List<Note?> = matchSteps(planSeconds, steps).map { it?.note }

    /** The description step behind each planned step, matched like [matchNotes]. */
    fun matchSteps(planSeconds: List<Int>, steps: List<DescStep>): List<DescStep?> {
        if (steps.size == planSeconds.size) return steps
        var j = 0
        return planSeconds.map { s ->
            val k = (j until steps.size).firstOrNull { steps[it].seconds == s }
            if (k == null) null else { j = k + 1; steps[k] }
        }
    }

    /**
     * The standing rule: rewriting a scheduled workout's targets, notes or text never changes its length or its steps. True when both
     * descriptions have the same steps (same count, same length each, repeats expanded); only the text around the times may differ.
     */
    fun sameStepLengths(before: String?, after: String?): Boolean =
        parseDescription(before).map { it.seconds } == parseDescription(after).map { it.seconds }

    // ---------------------------------------------------------------- the approved power bands

    /** Easy under 75 % of CP, Steady 75 to under 88, SubT 88 to under 98, Threshold 98 to 105, Above CP over 105 (same as the Power bands card). */
    enum class Band(val label: String, val short: String, val lo: Double, val hi: Double) {
        EASY("Easy", "Easy", 0.0, 75.0), STEADY("Steady", "Steady", 75.0, 88.0), SUBT("SubT", "SubT", 88.0, 98.0),
        THRESHOLD("Threshold", "Thr", 98.0, 105.0), ABOVE("Above CP", "Above", 105.0, Double.POSITIVE_INFINITY)
    }

    /** The upper edge of the Easy band, % of CP: what an easy or long run is judged against when its plan has no power note. */
    const val EASY_TOP = 75.0

    fun bandOf(pctOfCp: Double): Band = when {
        pctOfCp < 75.0 -> Band.EASY
        pctOfCp < 88.0 -> Band.STEADY
        pctOfCp < 98.0 -> Band.SUBT
        pctOfCp <= 105.0 -> Band.THRESHOLD
        else -> Band.ABOVE
    }

    /**
     * The % of CP shown at the left and right edge of one step's bar: wide enough for the target and the average with a margin, at least
     * 50 points across so the neighbouring bands show, on 5-point steps. [easyBand]: the target is the whole Easy band (no lower edge).
     */
    fun scale(targetLo: Double, targetHi: Double, avg: Double?, easyBand: Boolean = false): Pair<Double, Double> {
        val low = if (easyBand) targetHi - 15 else targetLo
        val a = avg ?: low
        var lo = floor((min(low, a) - 12) / 5) * 5
        lo = max(lo, 0.0)
        val hi = max(lo + 50, ceil((max(targetHi, a) + 8) / 5) * 5)
        return lo to hi
    }

    /** Where [pct] falls on a bar from [lo] to [hi], 0..1 (clamped). */
    fun frac(pct: Double, lo: Double, hi: Double): Double = ((pct - lo) / (hi - lo)).coerceIn(0.0, 1.0)

    /** The bands visible on a scale, left to right, with the part of the bar each fills (0..1). */
    fun visibleBands(lo: Double, hi: Double): List<Triple<Band, Double, Double>> =
        Band.entries.mapNotNull { b ->
            val a = max(b.lo, lo); val z = min(b.hi, hi)
            if (z <= a) null else Triple(b, frac(a, lo, hi), frac(z, lo, hi))
        }

    // ---------------------------------------------------------------- the texts

    /** "61–65%FMP" for a note, "88–91%" for a planned power target, "Easy <75%" for the fallback. Percent of [cp]. */
    fun targetTitle(note: Note?, loW: Double?, hiW: Double?, cp: Double?, easyBand: Boolean): String = when {
        note != null -> note.text()
        easyBand -> "Easy <${pct(EASY_TOP)}%"
        loW != null && hiW != null && cp != null && cp > 0 -> "${(loW / cp * 100).roundToInt()}–${(hiW / cp * 100).roundToInt()}%"
        else -> ""
    }

    /**
     * The second line under a step's bar. [upperOnly]: the HR range only has a ceiling that matters (easy runs): "HR 127 · under 130 ✓" or
     * "HR 131 · 9% over 130". Otherwise the share of the step inside the range: "HR 164 · 91% in 155–172". [ok] is null without numbers.
     */
    fun hrLine(avg: Double?, lo: Double?, hi: Double?, inShare: Double?, overShare: Double?, upperOnly: Boolean): Pair<String, Boolean?> {
        if (avg == null) return "" to null
        val a = avg.roundToInt()
        if (hi == null) return "HR $a" to null
        val h = hi.roundToInt()
        if (upperOnly || lo == null) {
            val over = overShare ?: return "HR $a · under $h" to (avg <= hi + 0.5)
            return if (over <= 0.05) "HR $a · under $h ✓" to true else "HR $a · ${(over * 100).roundToInt()}% over $h" to false
        }
        val s = inShare ?: return "HR $a · ${lo.roundToInt()}–$h" to (avg >= lo - 0.5 && avg <= hi + 0.5)
        return "HR $a · ${(s * 100).roundToInt()}% in ${lo.roundToInt()}–$h" to (s >= 0.85)
    }
}
