package dev.subt.trainingwidget

import java.time.LocalDate
import java.time.YearMonth
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * Mechanics extras (pure, no Android; unit-tested with made-up numbers): marked strides and hill sprints from the planned workout or the
 * activity's intervals, the steady long-run filter, ground time adjusted for power minute by minute, shoe names from intervals.icu gear,
 * the weekly stiffness × form power trail, runs per quadrant by month, and the short texts on the Mechanics page.
 */
object MechNext {
    // ======================================================================== steps: strides, hill sprints, interval sessions

    /**
     * One step of a planned workout (workout_doc) or one of the activity's intervals. [reps]: how many times it happens (a repeat block's
     * count). [work]: true / false when the source says work / recovery (intervals' type), null when it doesn't say (planned steps).
     */
    class Step(
        val secs: Int, val text: String, val work: Boolean? = null, val inRepeat: Boolean = false, val reps: Int = 1,
        val warm: Boolean = false, val cool: Boolean = false, val fromLaps: Boolean = false,
    )

    /** What a run's steps say: marked strides (count), hill sprints (count), and whether it was an interval session. */
    class Marks(val strides: Int, val hills: Int, val structured: Boolean)

    private val REC = Regex("\\b(rec|recovery|easy|jog|walk|rest|float|cool|warm)\\b", RegexOption.IGNORE_CASE)
    private val RECOVER = Regex("\\brecover", RegexOption.IGNORE_CASE)

    /** A step that counts as work: not warm-up / cool-down; intervals must say WORK; planned steps must not read as recovery. */
    private fun isWork(s: Step): Boolean {
        if (s.warm || s.cool) return false
        return if (s.fromLaps) s.work == true else s.work != false && !REC.containsMatchIn(s.text)
    }

    /** A stride: a marked work step of 30 s or less (your 20 s and 30 s strides; 5 s or more, so stray laps don't count). */
    fun isStrideStep(s: Step): Boolean = s.secs in 5..30 && isWork(s)

    /** A hill sprint: a work step of about 45–90 s named or labelled "hill" (or in a workout whose name says hill). */
    fun isHillStep(s: Step, nameSaysHill: Boolean): Boolean = s.secs in 45..90 && isWork(s) && (s.text.contains("hill", true) || nameSaysHill)

    /** An interval session by its plan: a repeat (2+) of work steps of a minute or more, or a recovery step of a minute or more. */
    fun structuredPlan(doc: List<Step>): Boolean =
        doc.any { it.inRepeat && it.reps >= 2 && it.secs >= 60 && !it.warm && !it.cool && !REC.containsMatchIn(it.text) } ||
            doc.any { it.secs >= 60 && RECOVER.containsMatchIn(it.text) }

    /** An interval session by its intervals: 3+ work intervals of 1–20 min and 2+ recoveries. */
    fun structuredLaps(laps: List<Step>): Boolean =
        laps.count { it.work == true && it.secs in 60..1200 } >= 3 && laps.count { it.work == false } >= 2

    /** Workout names that read as reps, tests or races ("3'x10", "6'x6", "5x1k", "repeats", "TT", "race", "CP"). */
    private val REPS_NAME = Regex("\\d+\\s*['′’]?\\s*[x×]\\s*\\d+|\\brepeats?\\b|\\breps\\b|\\bTT\\b|\\brace\\b|\\bCP\\b", RegexOption.IGNORE_CASE)

    fun nameLooksLikeReps(name: String): Boolean = REPS_NAME.containsMatchIn(name)

    fun marks(doc: List<Step>, laps: List<Step>, nameSaysHill: Boolean): Marks {
        val sd = doc.filter { isStrideStep(it) }.sumOf { it.reps }; val sl = laps.filter { isStrideStep(it) }.sumOf { it.reps }
        val hd = doc.filter { isHillStep(it, nameSaysHill) }.sumOf { it.reps }; val hl = laps.filter { isHillStep(it, nameSaysHill) }.sumOf { it.reps }
        return Marks(maxOf(sd, sl), maxOf(hd, hl), structuredPlan(doc) || structuredLaps(laps))
    }

    /** A steady long run: 75 min or more, not an interval session, not named like reps, a test or a race. */
    fun isSteadyLong(secs: Int, name: String, structured: Boolean): Boolean = secs >= 75 * 60 && !structured && !nameLooksLikeReps(name)

    /** The last [n] steady outdoor long runs with ground time on most minutes, oldest first. */
    fun lastLong(runs: List<MechMath.Run>, n: Int = 6): List<MechMath.Run> =
        runs.filter { !it.treadmill && it.isLong && it.gctMin.count { v -> v != null } >= 45 }.sortedBy { it.date }.takeLast(n)

    // ======================================================================== ground time adjusted for power

    /** Weighted least squares: (slope, intercept) of y on x, or null without spread in x. */
    fun fit(x: List<Double>, y: List<Double>, w: List<Double>): Pair<Double, Double>? {
        val sw = w.sum(); if (x.size < 2 || sw <= 0) return null
        val mx = x.indices.sumOf { x[it] * w[it] } / sw; val my = x.indices.sumOf { y[it] * w[it] } / sw
        val vx = x.indices.sumOf { w[it] * (x[it] - mx) * (x[it] - mx) } / sw
        if (vx < 25.0) return null   // under ±5 W of spread: power too steady to read a slope
        val b = x.indices.sumOf { w[it] * (x[it] - mx) * (y[it] - my) } / sw / vx
        return b to (my - b * mx)
    }

    /** Ground time ms per W allowed for the fit (outside this, the slope is noise). */
    const val SLOPE_LO = -1.5
    const val SLOPE_HI = 0.5
    /** Samples further than this from the run's reference power are left out (strides, stops). */
    const val ADJ_BAND = 0.30
    /** Gaps of up to this many minutes are filled in by a straight line. */
    const val GAP_MIN = 5

    /**
     * Ground time per minute, adjusted for power so the line has no gaps where power wandered: ground time ~ power is fitted on minutes
     * 10–40 (flat, moving); each sample becomes its ground time minus slope × (power − the run's reference power), the reference being the
     * median power of minutes 10–40. Flat ground only where the slope is known; samples beyond ±30% of the reference are left out; gaps of up
     * to 5 minutes are filled in. Returns (minutes, reference power, slope).
     */
    fun adjustedMinutes(s: MechMath.Streams, w: DoubleArray = MechMath.weights(s.time, s.size)): Triple<List<Double?>, Double?, Double> {
        class Smp(val m: Int, val p: Double, val g: Double?, val flat: Boolean, val w: Double)
        val smp = ArrayList<Smp>()
        var t = 0.0
        for (i in 0 until s.size) {
            if (!MechMath.isMoving(s, i)) continue
            val m = (t / 60).toInt(); t += w[i]
            smp += Smp(m, s.watts[i]!!, s.gct.getOrNull(i), MechMath.isFlat(s, i), w[i])
        }
        val last = (t / 60).toInt()
        val fitSet = smp.filter { it.m in 10..39 && it.flat && it.g != null }
        val refPool = fitSet.ifEmpty { smp }
        val ref = weightedMedian(refPool.map { it.p to it.w }) ?: return Triple(List(if (smp.isEmpty()) 0 else last + 1) { null }, null, 0.0)
        val near = fitSet.filter { abs(it.p / ref - 1) <= ADJ_BAND }
        val slope = (if (near.sumOf { it.w } >= 300) fit(near.map { it.p }, near.map { it.g!! }, near.map { it.w })?.first else null)
            ?.coerceIn(SLOPE_LO, SLOPE_HI) ?: 0.0
        val sum = HashMap<Int, Double>(); val n = HashMap<Int, Double>()
        for (q in smp) {
            val g = q.g ?: continue
            if (!q.flat || abs(q.p / ref - 1) > ADJ_BAND) continue
            sum[q.m] = (sum[q.m] ?: 0.0) + (g - slope * (q.p - ref)) * q.w; n[q.m] = (n[q.m] ?: 0.0) + q.w
        }
        val raw = (0..last).map { m -> val k = n[m] ?: 0.0; if (k >= 20) sum[m]!! / k else null }
        return Triple(fillGaps(raw, GAP_MIN), ref, slope)
    }

    /** Fills runs of up to [maxGap] nulls between two values with a straight line; leading and trailing nulls stay. */
    fun fillGaps(v: List<Double?>, maxGap: Int): List<Double?> {
        val out = v.toMutableList()
        var i = 0
        while (i < out.size) {
            if (out[i] != null) { i++; continue }
            val a = i - 1; var b = i
            while (b < out.size && out[b] == null) b++
            if (a >= 0 && b < out.size && b - a - 1 <= maxGap) {
                val va = out[a]!!; val vb = out[b]!!
                for (k in a + 1 until b) out[k] = va + (vb - va) * (k - a) / (b - a).toDouble()
            }
            i = b
        }
        return out
    }

    fun weightedMedian(v: List<Pair<Double, Double>>): Double? {
        val tot = v.sumOf { it.second }; if (v.isEmpty() || tot <= 0) return null
        var acc = 0.0
        for ((x, w) in v.sortedBy { it.first }) { acc += w; if (acc >= tot / 2) return x }
        return v.maxOf { it.first }
    }

    // ======================================================================== shoes

    /** One item of intervals.icu's gear list (GET /athlete/{id}/gear). */
    class Gear(val id: String, val name: String?, val type: String?, val distanceM: Double?, val retired: Boolean)

    /** A name, or null for empty or the text "null" (what a JSON null reads as). */
    fun cleanName(s: String?): String? = s?.trim()?.takeIf { it.isNotEmpty() && !it.equals("null", true) }

    /** Gear id → name, for items that have one. */
    fun gearNames(list: List<Gear>): Map<String, String> = list.mapNotNull { g -> cleanName(g.name)?.let { g.id to it } }.toMap()

    /** Gear id → km, from the gear list's distance (metres). */
    fun gearKm(list: List<Gear>): Map<String, Double> = list.mapNotNull { g -> g.distanceM?.takeIf { it > 0 }?.let { g.id to it / 1000 } }.toMap()

    const val UNNAMED_SHOE = "Unnamed shoe (Strava)"

    /** The shoe's name: the activity's own, else the gear list's, else "Unnamed shoe (Strava)". Never "null". */
    fun shoeName(gearId: String, fromRun: String?, names: Map<String, String>): String =
        cleanName(fromRun) ?: cleanName(names[gearId]) ?: UNNAMED_SHOE

    // ======================================================================== texts

    private val MONTH = DateTimeFormatter.ofPattern("MMMM", Locale.US)
    private val DAY = DateTimeFormatter.ofPattern("d MMM", Locale.US)

    /**
     * Watts lost to form, in words. At or under your best-quarter ratio: "Your best yet: 3 W less into form than in October" (the change since
     * the oldest of the 8 weekly averages × [p0]). Over it: "4 W more into form than your best runs". Never "0 W".
     */
    fun formWattsText(recent: Double, best: Double, p0: Double, oldestWeek: Pair<LocalDate, Double>?): String {
        if (recent <= best) {
            val w = oldestWeek?.let { ((it.second - recent) / 100 * p0).roundToInt() }
            return if (w != null && w >= 1) "Your best yet: $w W less into form than in ${oldestWeek!!.first.format(MONTH)}"
            else "Your best yet: right at your best runs' form power ratio"
        }
        val x = ((recent - best) / 100 * p0).roundToInt()
        return if (x >= 1) "$x W more into form than your best runs" else "Within 1 W of your best runs"
    }

    /** "Impact loading recording since 19 Dec · 1 of 6 runs needed" (or that it isn't recorded yet). */
    fun impactText(firstDay: LocalDate?, runs: Int, need: Int = MechMath.MIN_RUNS): String =
        if (firstDay == null) "Impact loading isn't recorded yet (Stryd's StrydImpactLoading stream on intervals.icu)."
        else "Impact loading recording since ${firstDay.format(DAY)} · ${minOf(runs, need)} of $need runs needed"

    /** "54°F (12°C)". */
    fun fC(c: Double): String = "${(c * 9 / 5 + 32).roundToInt()}°F (${c.roundToInt()}°C)"

    /** Minute 111 → "1:51". */
    fun hm(min: Int): String = "${min / 60}:${String.format(Locale.US, "%02d", min % 60)}"

    // ======================================================================== Add to Tuesday

    const val PLYO_MARK = "Plyo ideas (Mechanics"

    fun plyoNote(ideas: List<String>, springPct: Int): String = "$PLYO_MARK · Spring $springPct%):\n" + ideas.joinToString("\n") { it }

    fun hasPlyoNote(desc: String?): Boolean = desc?.contains(PLYO_MARK) == true

    /** The description with the note added at the end (the old text untouched). */
    fun withPlyoNote(desc: String?, note: String): String = if (desc.isNullOrBlank()) note else desc.trimEnd() + "\n\n" + note

    /** A planned gym session: a WORKOUT whose type is strength or whose name says gym. */
    fun isGymEvent(category: String, type: String, name: String): Boolean =
        category.equals("WORKOUT", true) && (type.contains("WeightTraining", true) || type.contains("Strength", true) || name.contains("gym", true))

    // ======================================================================== stiffness × form power

    /** Short quadrant names (as on the chart). */
    fun quadShort(q: MechMath.Quad): String = when (q) {
        MechMath.Quad.STIFF_LOW -> "Springy, smooth"; MechMath.Quad.STIFF_HIGH -> "Springy, costly"
        MechMath.Quad.SOFT_LOW -> "Soft, smooth"; MechMath.Quad.SOFT_HIGH -> "Soft, costly"
    }

    /** Weekly (Monday) averages of stiffness and form power ratio over [weeks] weeks; weeks without both are left out. */
    fun trail(runs: List<MechMath.Run>, p0: Double, today: LocalDate, weeks: Int = 8): List<Triple<LocalDate, Double, Double>> {
        val mon = MechMath.updateDay(today)
        return (weeks - 1 downTo 0).mapNotNull { k ->
            val s = mon.minusWeeks(k.toLong())
            val rs = MechMath.between(runs, s, s.plusDays(7))
            val l = rs.mapNotNull { it.at(MechMath.M.LSS, p0) }; val f = rs.mapNotNull { it.fpr(p0) }
            if (l.isEmpty() || f.isEmpty()) null else Triple(s, l.average(), f.average())
        }
    }

    /** Runs per quadrant in each of the last [months] calendar months (oldest first), from (day, quadrant) points. */
    fun quadMonths(pts: List<Pair<LocalDate, MechMath.Quad>>, today: LocalDate, months: Int = 3): List<Pair<YearMonth, Map<MechMath.Quad, Int>>> {
        val now = YearMonth.from(today)
        return (months - 1 downTo 0).map { k ->
            val ym = now.minusMonths(k.toLong())
            ym to MechMath.Quad.entries.associateWith { q -> pts.count { YearMonth.from(it.first) == ym && it.second == q } }
        }
    }

    /** "Springy, smooth: 25% → 35% since October" from the first to the last month with runs; null under 2 such months. */
    fun quadTakeaway(m: List<Pair<YearMonth, Map<MechMath.Quad, Int>>>, q: MechMath.Quad = MechMath.Quad.STIFF_LOW): String? {
        val full = m.filter { it.second.values.sum() > 0 }
        if (full.size < 2) return null
        fun share(x: Map<MechMath.Quad, Int>) = ((x[q] ?: 0) * 100.0 / x.values.sum()).roundToInt()
        val a = share(full.first().second); val b = share(full.last().second)
        return "${quadShort(q)}: $a% → $b% since ${full.first().first.month.name.lowercase().replaceFirstChar { it.uppercase() }}"
    }
}
